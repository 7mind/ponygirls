package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.transfer.{Backend, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Refusal, Reservation, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import com.mongodb.ExplainVerbosity
import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import io.circe.Json
import io.circe.parser.parse
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, BsonValue}
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoInventory, MongoStore, ServerSuite, WriteUnit}
import ponygirls.retrieval.{EmbeddingManifest, ManifestDetails, ManifestSource}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class MongoTransferRegistryTest extends munit.FunSuite {
  private val Wide = Bounds.Production
  private val One = Bounds(1, Wide.bytes)
  private val Reg = MongoTransferRegistry
  private val Ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
  private val At = Instant.parse("2026-12-05T10:00:00.000123Z")
  private val Detail = ManifestDetails("Controlled registry", "a" * 64, "controlled-runtime 1.0", "float32", "mean", 512, 8, List(8, 7, 4, 2))
  private val Kinds = Vector(Kind.Adoption, Kind.Space, Kind.Profile, Kind.OwnerTarget, Kind.SpaceChange)

  private class InstallationClock extends UnitSeam {
    var observed: Option[(Long, Instant)] = None
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
    override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = unit => {
      observed = Some(unit.head -> unit.now)
      work(unit)
    }
  }
  private def started(fixture: MongoFixture, config: Config, seam: UnitSeam = UnitSeam.none): MongoStorage = {
    val storage = fixture.storage(fixture.store(), config, Limits.production, seam)
    start(storage, config)
    storage
  }
  private def start(storage: MongoStorage, config: Config): Unit = storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
  private def current(config: Config): IndexProfile = IndexProfileCatalog.current(config).preferred
  private def profile(p: IndexProfile): Record.Profile = Record.Profile(p.profile, p.embedding.id, p.policy.toString, Value.SemanticJson(p.descriptor))
  private def space(p: IndexProfile): Record.Space = Record.Space(p.embedding.id, p.embedding.dimensions, Value.SemanticJson(p.embedding.json))
  private def change(id: Long, c: EmbeddingSpaceChange.Record): Record.SpaceChange =
    Record.SpaceChange(id, c.at, c.profile, c.space, c.earlierProfiles, c.owners, c.jobsEnded, c.jobsQueued, c.failuresCarried, c.runsContinued, c.chainsDropped)
  private def makeChange(in: Config, at: Instant): EmbeddingSpaceChange.Record =
    EmbeddingSpaceChange.Record(at, in.profile, current(in).embedding.id, 2, 4, 8, 11, 3, 10, 5)

  // There is no import control yet. Use an owned database's identity and actual head; the reservation is
  // just the dark reader's fixture and is never installed or used to start a transfer.
  private def witnessed(fixture: MongoFixture, store: MongoStore): ExportWitness.Target = {
    val identity = MongoInventory.read(fixture.db.endpoint, ServerSuite.Limits).runtime.flatMap(_.uuid).get
    val target = TargetId(identity, fixture.db.name, Backend.MongoDB)
    val freeze = UUID.randomUUID()
    val digest = Digest.hash(utf8("registry case"))
    val header = Header(Layout.Number, UUID.randomUUID(), freeze, At, Placement.Store, digest, digest, digest, digest)
    val reservation = Reservation(Frozen(FreezeRequest(FreezeId(freeze), target, Placement.Store), header), digest)
    ExportWitness.Target(reservation, NativeHead(target, store.read(_.head), digest.bytes))
  }
  private def seen(store: MongoStore, at: ExportWitness.Target, kind: Kind, bounds: Bounds): Vector[Record] = {
    def loop(next: Option[Cursor], acc: Vector[Record]): Vector[Record] = {
      val p = store.read(Reg.page(_, at, kind, next, bounds))
      p.next match {
        case None => acc ++ p.records
        case more => loop(more.map(c => decodeCursor(encodeCursor(c))), acc ++ p.records)
      }
    }
    loop(None, Vector.empty)
  }
  private def closed(store: MongoStore, at: ExportWitness.Target, rows: Vector[Record]): Unit = {
    rows.foreach(row => store.read(Reg.validateProduct(_, row)))
    def reverse(after: Option[Bytes]): Unit = store.read(Reg.checkProducts(_, at, after, One)).foreach(next => reverse(Some(next)))
    reverse(None)
  }
  private def frames(rows: Vector[Record]): Vector[Bytes] = rows.sortBy(key)(using keyOrder).map(encode)
  private def json(value: Value): Json = value match {
    case Value.SemanticJson(j) => parse(new String(canonicalJson(j).toArray, UTF_8)).toOption.get
    case _ => fail("expected inline JSON")
  }
  private def text(bytes: Bytes): String = new String(bytes.toArray, UTF_8)
  private def typed(code: Refusal, kind: Kind)(action: => Any): TransferFailure = {
    val failure = intercept[TransferFailure](action)
    assertEquals((failure.code, failure.kind), (code, Some(kind)))
    failure
  }
  private def native[A](fixture: MongoFixture)(f: com.mongodb.client.MongoDatabase => A): A =
    Using.resource(MongoClients.create(fixture.db.server.uri))(client => f(client.getDatabase(fixture.db.name)))
  private def report[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(f"registry $name%s ${(System.nanoTime() - start) / 1000000.0}%.1f ms at load $load%s")
  }

  test("ordinary startup and ledger writes survive canonical registry frames and the inverse product writes on another database") {
    report("registry inverse") { MongoFixture { original => MongoFixture { copy =>
      val base = Fixtures.config()
      val users = base.users ++ List(UserConfig("\uE000", "private", base.users.head.passwordHashFile, true, false),
        UserConfig("\uD800\uDC00", "supplementary", base.users.head.passwordHashFile, false, false))
      val first = base.copy(users = users)
      val second = EmbeddingSpaceCases.space(first, "transfer-width", 7)
      val one = current(first)
      val two = current(second)
      val spare = current(EmbeddingSpaceCases.space(first, "transfer-unused-width", 11)).embedding
      val unused = IndexProfileCatalog.contextAware(spare, parse("""{"unicode":"🪐", "scale":1.250e1,"a":[true,null]}""").toOption.get)
      val initial = started(original, first)
      initial.ingest("a", Fixtures.snapshot())
      Registry.register(initial, List(unused))
      val clock = new InstallationClock
      val moved = started(original, second, clock)
      val (before, changedAt) = clock.observed.get
      val store = original.store()
      val p = EmbeddingManifest(one.embedding, None)
      val q = EmbeddingManifest(two.embedding, Some(Detail))
      val steps = Vector((p, ManifestSource.Declared, At), (q, ManifestSource.Reported, At.minusSeconds(12)), (p, ManifestSource.Declared, At.minusSeconds(30)))
      MongoRetrieval.prepare(store)
      val neighbor = new MongoManifestLedger(EmbeddingLedger.namespace + "-elsewhere")
      store.write(neighbor.on(_).adopt(q, ManifestSource.Reported, At.plusSeconds(60)))
      steps.foreach((m, source, at) => store.write(Ledger.on(_).adopt(m, source, at)))
      val adoptions = steps.zipWithIndex.map { case ((m, source, at), i) =>
        Record.Adoption(Ledger.namespace, i.toLong + 1L, m.id, Value.Opaque(utf8(m.json.noSpaces)), source == ManifestSource.Reported, at)
      }
      val expected = adoptions ++ Vector(space(one), space(two), space(unused), profile(one), profile(two), profile(unused)) ++
        users.map(u => Record.OwnerTarget(u.id, two.profile, 1L)) ++ Vector(Record.SpaceChange(before + 1L, changedAt,
          two.profile, two.embedding.id, 1, users.size, 1, 1, 0, 1, 0))
      assertEquals(moved.reading(Users.get(_, "\uD800\uDC00").map(_.enabled)), Some(false))
      val at = witnessed(original, store)
      val reopened = original.store()
      val actual = Kinds.flatMap(k => seen(reopened, at, k, One))
      assertEquals(actual.map(encode), frames(expected))
      assertEquals(Kinds.flatMap(k => seen(store, at, k, Wide)).map(encode), frames(expected))
      closed(store, at, actual)

      val costs = Vector(Registry.spaces, Registry.profiles, Targets.collection, SpaceChanges.collection).map { collection =>
        val docs = original.db.rows(collection.name)
        (collection.name, docs.map(ContentRows.size).min, docs.map(ContentRows.size).max, collection.entries)
      }
      val ledgerBytes = original.db.rows(MongoRetrieval.Manifests).map(ContentRows.size).max
      println(s"registry product costs (min/max BSON, keys)=$costs ledgerMaximumBson=$ledgerBytes")
      val installed = copy.db.store()
      for (c <- Vector(Layout.collection, Users.collection, Targets.collection, Registry.spaces, Registry.profiles, SpaceChanges.collection))
        installed.direct.ensure(c.name, c.indexes)
      MongoRetrieval.prepare(installed)
      val heldUsers = moved.reading(Users.all)
      installed.write { unit =>
        heldUsers.foreach(Users.insert(unit, _))
        actual.foreach {
          case r: Record.Space => Registry.spaces.in(unit).insert(Registry.spaceDocument(r.id, json(r.descriptor)))
          case r: Record.Profile => Registry.profiles.in(unit).insert(Registry.profileDocument(StoredProfile(r.id, r.space, r.policy, json(r.descriptor))))
          case r: Record.OwnerTarget => Targets.insert(unit, r.owner, OwnerTarget(r.profile, r.epoch))
          case r: Record.SpaceChange => SpaceChanges.insert(unit, r.id, EmbeddingSpaceChange.Record(r.changedAt, r.profile, r.space,
            r.earlierProfiles, r.owners, r.jobsEnded, r.jobsQueued, r.failuresCarried, r.runsContinued, r.chainsDropped))
          case r: Record.Adoption =>
            val Value.Opaque(bytes) = r.document: @unchecked
            Ledger.on(unit).adopt(EmbeddingManifest.parse(text(bytes)), if (r.reported) ManifestSource.Reported else ManifestSource.Declared, r.adoptedAt)
          case _ => fail("not a registry row")
        }
      }
      val adopted = witnessed(copy, installed)
      val held = Kinds.flatMap(k => seen(copy.store(), adopted, k, Bounds(3, Wide.bytes)))
      assertEquals(held.map(encode), frames(expected))
      closed(installed, adopted, held)
      // Register is a serving writer: in this fixture alone, mark the inverse store laid out before entering it.
      // Its registry must still compare the imported canonical descriptor with the original declaration.
      installed.write(Layout.write)
      val oldHead = installed.read(_.head)
      Registry.register(copy.storage(first), List(unused))
      assertEquals(installed.read(_.head), oldHead)
    } } }
  }

  test("a real retarget below imported gapped ids follows the history even though its clock is earlier") { report("high change id") { MongoFixture { fixture =>
    val first = Fixtures.config()
    val second = EmbeddingSpaceCases.space(first, "change-after-transfer")
    val old = started(fixture, first)
    val now = old.reading(_.now)
    val imported = Vector(13000L -> makeChange(second, now.plusSeconds(86400L)), 19000L -> makeChange(first, now.minusNanos(12000)))
    old.writing(unit => imported.foreach((id, c) => SpaceChanges.insert(unit, id, c)))
    val clock = new InstallationClock
    val moved = started(fixture, second, clock)
    val (oldHead, at) = clock.observed.get
    assert(oldHead < imported.last._1)
    assert(at.isBefore(imported.head._2.at))
    val store = fixture.store()
    val got = seen(store, witnessed(fixture, store), Kind.SpaceChange, One).map(_.asInstanceOf[Record.SpaceChange])
    assertEquals(got.take(2).map(encode), imported.map((id, c) => encode(change(id, c))))
    assertEquals(got.size, 3)
    val latest = got.last
    assert(latest.id > imported.last._1)
    val expected = EmbeddingSpaceChange.Record(at, second.profile, current(second).embedding.id, 1, first.users.size, 0, 0, 0, 0, 0)
    assertEquals(encode(latest), encode(change(latest.id, expected)))
    assertEquals(moved.reading(SpaceChanges.latest), Some(expected))
    assertEquals(moved.reading(SpaceChanges.all), imported.map(_._2).toList :+ expected)
    val reopened = started(fixture, second)
    assertEquals(reopened.reading(SpaceChanges.latest), Some(expected))
    assertEquals(moved.reading(SpaceChanges.all).size, got.size)
  } } }

  test("an exhausted imported change key refuses a whole retarget without replacing its last record") { report("change exhaustion") { MongoFixture { fixture =>
    val first = Fixtures.config()
    val second = EmbeddingSpaceCases.space(first, "exhausted-change")
    val storage = started(fixture, first)
    val latest = makeChange(first, At)
    storage.writing(SpaceChanges.insert(_, Long.MaxValue, latest))
    def state = storage.reading(unit => (unit.head, Targets.all(unit), Registry.all(unit), SpaceChanges.all(unit)))
    val before = state
    assertEquals(intercept[DomainError](started(fixture, second)).code, "internal")
    assertEquals(state, before)
    assertEquals(storage.reading(SpaceChanges.latest), Some(latest))
  } } }

  test("pages resume after the last emitted key, refuse foreign cursors and heads, and read a same-count replacement") { report("strict pages") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val initial = started(fixture, config)
    val p = current(config)
    val expected = config.users.map(u => Record.OwnerTarget(u.id, p.profile, 0L)).toVector
    val first = encode(expected.head).size.toLong
    val next = encode(expected(1)).size.toLong
    val store = fixture.store()
    val at = witnessed(fixture, store)
    val bounded = store.read(Reg.page(_, at, Kind.OwnerTarget, None, Bounds(3, first + next - 1L)))
    assertEquals(bounded.records.map(encode), Vector(encode(expected.head)))
    val resumed = fixture.store().read(Reg.page(_, at, Kind.OwnerTarget, bounded.next, Bounds(3, next)))
    assertEquals(resumed.records.map(encode), Vector(encode(expected(1))))
    assertEquals(seen(store, at, Kind.OwnerTarget, Bounds(3, first + next)).map(encode), frames(expected))
    val small = typed(Refusal.Limit, Kind.OwnerTarget)(store.read(Reg.page(_, at, Kind.OwnerTarget, None, Bounds(3, first - 1L))))
    assertEquals(small.range, Some(rangeOf(key(expected.head))))
    typed(Refusal.InvalidCursor, Kind.Profile)(store.read(Reg.page(_, at, Kind.Profile, bounded.next, One)))
    val malformed = Cursor(Kind.OwnerTarget, at.snapshot, CursorPosition.Keyset(Key(Kind.OwnerTarget, Vector(Part.Num(1L)))))
    typed(Refusal.InvalidCursor, Kind.OwnerTarget)(store.read(Reg.page(_, at, Kind.OwnerTarget, Some(malformed), One)))
    // Same-count substitution, in a normal runtime writer so it changes the witnessed commit.
    val replacement: Record.OwnerTarget = Record.OwnerTarget("b", p.profile, 9L)
    initial.writing(Targets.put(_, replacement.owner, OwnerTarget(replacement.profile, replacement.epoch)))
    typed(Refusal.TargetChanged, Kind.OwnerTarget)(store.read(Reg.page(_, at, Kind.OwnerTarget, bounded.next, One)))
    val newAt = witnessed(fixture, store)
    typed(Refusal.InvalidCursor, Kind.OwnerTarget)(store.read(Reg.page(_, newAt, Kind.OwnerTarget, bounded.next, One)))
    val actual = seen(store, newAt, Kind.OwnerTarget, Wide)
    assertEquals(actual.map(encode), frames(expected.updated(1, replacement)))
    assertNotEquals(actual.map(encode), frames(expected))
    initial.writing(Targets.collection.in(_).delete("b"))
    val missingAt = witnessed(fixture, store)
    typed(Refusal.MissingLink, Kind.OwnerTarget)(store.read(Reg.checkProducts(_, missingAt, None, Wide)))
    initial.writing(Targets.insert(_, "no-product-user", OwnerTarget(p.profile, 0L)))
    val extra = Record.OwnerTarget("no-product-user", p.profile, 0L)
    val seenExtra = seen(store, witnessed(fixture, store), Kind.OwnerTarget, Wide).find(r => key(r) == key(extra)).get
    assertEquals(encode(seenExtra), encode(extra))
    typed(Refusal.MissingLink, Kind.OwnerTarget)(store.read(Reg.validateProduct(_, seenExtra)))
  } } }

  test("a corrupt key above BSON strings cannot disappear at a byte or row cut") { report("corrupt native row") { MongoFixture { fixture =>
    val storage = started(fixture, Fixtures.config())
    storage.writing(unit => Targets.collection.in(unit).insert(Doc("_id" -> Doc("notText" -> Doc.int(1)), "profile" -> Doc.text("unreadable"), "epoch" -> Doc.long(0L))))
    val store = fixture.store()
    val at = witnessed(fixture, store)
    typed(Refusal.InvalidRecord, Kind.OwnerTarget)(store.read(Reg.page(_, at, Kind.OwnerTarget, None, One)))
  } } }

  test("blocked descriptors hash actual canonical bytes at the same head, and hostile expansion is refused before render") {
    report("descriptor grid") { MongoFixture { fixture =>
      val config = Fixtures.config()
      val storage = started(fixture, config)
      val p = current(config)
      val admitted = IndexProfileCatalog.contextAware(p.embedding, Json.fromString("x" * (BlockBytes + 531)))
      Registry.register(storage, List(admitted))
      val store = fixture.store()
      val at = witnessed(fixture, store)
      val key0 = key(profile(admitted))
      val raw = utf8("\"" + ("x" * (BlockBytes + 531)) + "\"")
      val expected = ValueRef(raw.size.toLong, Digest.hash(raw))
      val heap = ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType == java.lang.management.MemoryType.HEAP)
      heap.foreach(_.resetPeakUsage())
      val heapBefore = heap.map(p => p.getName -> p.getUsage.getUsed).toMap
      val t0 = System.nanoTime()
      val s = store.read(Reg.measured(_, at, Kind.Profile, None, Wide))
      val peakAboveStart = heap.map(p => math.max(0L, p.getPeakUsage.getUsed - heapBefore(p.getName))).sum
      val elapsed = (System.nanoTime() - t0) / 1000000.0
      println(f"registry descriptor candidates=${s.candidates}%d examinedBson=${s.examinedBson}%d fetchedBson=${s.fetchedBson}%d canonicalPeak=${s.canonicalPeak}%d framed=${s.framed}%d charge=${s.allocationCharge}%d heapDeltaUpper=$peakAboveStart%d elapsed=$elapsed%.1f ms")
      val row = s.page.records.find(r => key(r) == key0).get
      assertEquals(row, profile(admitted).copy(descriptor = Value.Blocked(ValueForm.SemanticJson, expected)))
      val first = store.read(Reg.block(_, at, key0, ValueField.Descriptor, expected, 0L)).bytes
      val last = fixture.store().read(Reg.block(_, at, key0, ValueField.Descriptor, expected, BlockBytes.toLong)).bytes
      assertEquals(first ++ last, raw)
      MongoFixture { copy =>
        val installed = copy.db.store()
        for (c <- Vector(Registry.spaces, Registry.profiles)) installed.direct.ensure(c.name, c.indexes)
        installed.write { unit =>
          Registry.spaces.in(unit).insert(Registry.spaceDocument(p.embedding.id, p.embedding.json))
          val rebuilt = parse(text(first ++ last)).toOption.get
          Registry.profiles.in(unit).insert(Registry.profileDocument(StoredProfile(admitted.profile, p.embedding.id, p.policy.toString, rebuilt)))
        }
        val verified = witnessed(copy, installed)
        assertEquals(seen(installed, verified, Kind.Profile, One).map(encode), Vector(encode(row)))
        assertEquals(installed.read(Reg.block(_, verified, key0, ValueField.Descriptor, expected, BlockBytes.toLong)).bytes, last)
      }
      typed(Refusal.InvalidBytes, Kind.Profile)(store.read(Reg.block(_, at, key0, ValueField.Descriptor, expected, 1L)))
      val wrong = expected.copy(sha256 = Digest.hash(utf8("a different value")))
      typed(Refusal.InvalidBytes, Kind.Profile)(store.read(Reg.block(_, at, key0, ValueField.Descriptor, wrong, 0L)))
      val hostile = IndexProfileCatalog.contextAware(p.embedding, parse("[1e100000000]").toOption.get)
      Registry.register(storage, List(hostile))
      typed(Refusal.TargetChanged, Kind.Profile)(store.read(Reg.block(_, at, key0, ValueField.Descriptor, expected, 0L)))
      val denied = typed(Refusal.Limit, Kind.Profile)(seen(store, witnessed(fixture, store), Kind.Profile, One))
      assertEquals(denied.range, Some(rangeOf(key(profile(hostile)))))
    } }
  }

  test("a product descriptor over the native read allowance is refused at its indexed position") {
    report("native singleton") { MongoFixture { fixture =>
      val config = Fixtures.config()
      val storage = started(fixture, config)
      val original = current(config)
      val extra = original.copy(profile = "zz-large-profile", descriptor = Json.fromString("z" * Wide.bytes.toInt))
      Registry.register(storage, List(extra))
      val store = fixture.store()
      val at = witnessed(fixture, store)
      val prefix = store.read(Reg.measured(_, at, Kind.Profile, None, Wide))
      assertEquals(prefix.page.records.map(encode), Vector(encode(profile(original))))
      assert(prefix.examinedBson > Wide.bytes && prefix.fetchedBson < Wide.bytes)
      val rejected = typed(Refusal.Limit, Kind.Profile)(store.read(Reg.page(_, at, Kind.Profile, prefix.page.next, Wide)))
      assertEquals(rejected.range, Some(rangeOf(key(profile(extra)))))
      println(s"registry singleton candidates=${prefix.candidates} examinedBson=${prefix.examinedBson} fetchedBson=${prefix.fetchedBson}")
    } }
  }

  test("wide profile pages do not charge neighbors against the first individually admissible descriptor") {
    report("descriptor neighbors") { MongoFixture { fixture =>
      val config = Fixtures.config()
      val storage = started(fixture, config)
      val original = current(config)
      val descriptors = Vector.fill(3)(("/" * (BlockBytes / 2)) + ("x" * (BlockBytes / 2))) ++ Vector.fill(3)("x" * BlockBytes)
      val declarations = descriptors.zipWithIndex.map { (text, i) =>
        original.copy(profile = s"zz-neighbor-$i", descriptor = Json.fromString(text))
      }
      Registry.register(storage, declarations.toList)
      val expected = frames(Vector(profile(original)) ++ declarations.zip(descriptors).map { (p, text) =>
        val raw = utf8("\"" + text + "\"")
        Record.Profile(p.profile, p.embedding.id, p.policy.toString, Value.Blocked(ValueForm.SemanticJson, ValueRef(raw.size.toLong, Digest.hash(raw))))
      })
      val store = fixture.store()
      val at = witnessed(fixture, store)
      assertEquals(seen(store, at, Kind.Profile, One).map(encode), expected)
      val afterOriginal = Cursor(Kind.Profile, at.snapshot, CursorPosition.Keyset(key(profile(original))))
      val first = store.read(Reg.measured(_, at, Kind.Profile, Some(afterOriginal), Wide))
      assert(first.page.records.nonEmpty && first.page.next.nonEmpty)
      assertEquals(encode(first.page.records.head), expected(1))
      assert(first.fetchedBson < first.examinedBson)
      assertEquals(seen(store, at, Kind.Profile, Wide).map(encode), expected)
      println(s"registry descriptor neighbors candidates=${first.candidates} examinedBson=${first.examinedBson} fetchedBson=${first.fetchedBson} charge=${first.allocationCharge}")
    } }
  }

  test("an oversized numeric change is refused in its own range without a payload read") {
    report("change refusal range") { MongoFixture { fixture =>
      val config = Fixtures.config()
      val storage = started(fixture, config)
      val small = makeChange(config, At)
      val large = small.copy(profile = "x" * Wide.bytes.toInt)
      val later = 1L << 56
      storage.writing { unit =>
        SpaceChanges.insert(unit, 1L, small)
        SpaceChanges.insert(unit, later, large)
      }
      val store = fixture.store()
      val at = witnessed(fixture, store)
      val prefix = store.read(Reg.measured(_, at, Kind.SpaceChange, None, Wide))
      assertEquals(prefix.page.records.map(encode), Vector(encode(change(1L, small))))
      assert(prefix.examinedBson > Wide.bytes && prefix.fetchedBson < Wide.bytes)
      val end = Cursor(Kind.SpaceChange, at.snapshot, CursorPosition.Keyset(key(change(later, small))))
      def aggregates = fixture.db.ran("aggregate")
      val beforeEnd = aggregates
      assertEquals(store.read(Reg.page(_, at, Kind.SpaceChange, Some(end), Wide)), Page(Vector.empty, None))
      val endCost = aggregates - beforeEnd
      val beforeRefusal = aggregates
      val refused = typed(Refusal.Limit, Kind.SpaceChange)(store.read(Reg.page(_, at, Kind.SpaceChange, prefix.page.next, Wide)))
      assertEquals(aggregates - beforeRefusal, endCost)
      val range = rangeOf(key(change(later, small)))
      assertNotEquals(range, rangeOf(key(change(1L, small))))
      assertEquals(refused.range, Some(range))
    } }
  }

  test("reverse owner coverage charges projected keys rather than unrelated user data") {
    report("reverse key budget") { MongoFixture { fixture =>
      val base = Fixtures.config()
      val user = base.users.head.copy(login = "long-login-" + ("x" * 100))
      val config = base.copy(users = List(user))
      val storage = started(fixture, config)
      val store = fixture.store()
      val at = witnessed(fixture, store)
      val row = Record.OwnerTarget(user.id, config.profile, 0L)
      val projected = ContentRows.size(Doc("_id" -> Doc.text(user.id)))
      val bytes = math.max(projected, encode(row).size.toLong)
      assert(ContentRows.size(fixture.db.rows(Users.collection.name).head) > bytes)
      val compatible = Bounds(1, bytes)
      assertEquals(store.read(Reg.page(_, at, Kind.OwnerTarget, None, compatible)).records.map(encode), Vector(encode(row)))
      val next = store.read(Reg.checkProducts(_, at, None, compatible))
      assert(next.nonEmpty)
      assertEquals(store.read(Reg.checkProducts(_, at, next, compatible)), None)
      storage.writing(Targets.collection.in(_).delete(user.id))
      val missing = witnessed(fixture, store)
      typed(Refusal.MissingLink, Kind.OwnerTarget)(store.read(Reg.checkProducts(_, missing, None, compatible)))
    } }
  }

  test("the actual resumed BSON sizing and payload plans do not revisit an added long prefix") { report("late native seek") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val p = current(config)
    val storage = started(fixture, config)
    // Registry.register accepts independently named historical profiles of the same space.
    val tail = (0 until 8).map(n => p.copy(profile = f"z$n%03d")).toList
    Registry.register(storage, tail)
    val store = fixture.store()
    def tally(pipeline: Vector[Bson]): (Long, Long) = native(fixture) { db =>
      val answer = db.getCollection(Registry.profiles.name, classOf[BsonDocument]).aggregate(pipeline.asJava).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS)
      def stats(v: BsonValue): Iterator[BsonDocument] = if (v.isDocument) {
        val d = v.asDocument()
        Option(d.getDocument("executionStats", null)).iterator ++ d.values().iterator().asScala.flatMap(stats)
      } else if (v.isArray) v.asArray().iterator().asScala.flatMap(stats) else Iterator.empty
      val found = stats(answer).next()
      found.getNumber("totalKeysExamined").longValue() -> found.getNumber("totalDocsExamined").longValue()
    }
    val ask = Bounds(4, Wide.bytes)
    def seek(after: IndexProfile): Reg.Measured = {
      val at = witnessed(fixture, store)
      val cursor = Cursor(Kind.Profile, at.snapshot, CursorPosition.Keyset(key(profile(after))))
      store.read(Reg.measured(_, at, Kind.Profile, Some(cursor), ask))
    }
    def plans(after: IndexProfile, page: Page) = {
      val filter = Filters.gt("_id", after.profile)
      val starts = after.profile +: page.records.dropRight(1).map(_.asInstanceOf[Record.Profile].id)
      val payload = starts.map(id => tally(Reg.payload(Filters.gt("_id", id))))
      tally(Reg.ordered(filter, ask.records) :+ Reg.sizes) -> payload
    }
    val before = seek(tail.head)
    val small = plans(tail.head, before.page)
    val many = (0 until 320).map(n => p.copy(profile = f"prior-$n%04d")).toList
    Registry.register(storage, many)
    val after = seek(tail.head)
    val end = seek(tail.last)
    assertEquals(after.page.records.map(encode), tail.slice(1, 1 + ask.records).map(r => encode(profile(r))).toVector)
    assertEquals(end.page, Page(Vector.empty, None))
    val large = plans(tail.head, after.page)
    assertEquals(large, small)
    assert(large._1._1 < many.size && large._2.map(_._2).sum < many.size)
    val endPlan = tally(Reg.ordered(Filters.gt("_id", tail.last.profile), ask.records) :+ Reg.sizes)
    assert(endPlan._1 <= large._1._1 && endPlan._2 <= large._1._2)
    println(s"registry seeks sizing/payload=$large end=$endPlan candidates=${after.candidates} examinedBson=${after.examinedBson} framed=${after.framed}")
  } } }

  test("continuation access keeps the source and dead donor run through retirement, never serves it after purge, and drains it") {
    report("continuation lifecycle") { MongoFixture { fixture => MongoFixture { restored =>
      val config = Fixtures.config()
      val old = started(fixture, config)
      val ingested = old.ingest("a", Fixtures.snapshot())
      val donor = old.claim(old.knownProfiles, ClaimScope.Owner("a"), 300).get
      val answer = Json.fromString("from the earlier run")
      val input = Json.obj("question" -> Json.fromString("kept decision"))
      val donorKey = IndexCheckpoints.annotation(donor, 0, input).copy(contentHash = None)
      old.checkpoint(donor, donorKey, answer)
      val moved = started(fixture, EmbeddingSpaceCases.space(config, "registry-continuation"))
      val run = moved.claim(moved.knownProfiles, ClaimScope.Owner("a"), 300).get
      val nextKey = IndexCheckpoints.annotation(run, 0, input).copy(contentHash = None)
      assertEquals(moved.windowDecision(run, nextKey, false), WindowDecision.Reused(answer))
      val edge = ContinuedRuns.Edge(ingested.sessionId, run.jobId -> run.runId, donor.jobId -> donor.runId)
      def checkedNative = fixture.db.rows(ContinuedRuns.collection.name).map(ContinuedRuns.decode)
      assertEquals(checkedNative, Vector(edge))
      assert(!moved.reading(JobDocs.get(_, donor.jobId)).exists(_.run == donor.runId))
      val inverse = restored.db.store()
      inverse.direct.ensure(ContinuedRuns.collection.name, ContinuedRuns.collection.indexes)
      inverse.write(unit => ContinuedRuns.collection.in(unit).insert(ContinuedRuns.document(edge.source, edge.run, edge.donor)))
      assertEquals(inverse.read(ContinuedRuns.get(_, edge.source, edge.run)), Some(edge.donor))
      val pieces = Fragments.split(run.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId = run.sessionId, summary = "answer"), List.fill(config.embedding.dimensions)(1.0)))
      assert(moved.publish(run, pieces))
      moved.retire(run)
      moved.maintenance.retire.unsafeRunSync()
      assertEquals(checkedNative, Vector(edge))
      assert(moved.mutations.mutate("a")(_.purge(run.sessionId)))
      assertEquals(moved.reading(ContinuedRuns.live), Map.empty[ContinuedRuns.Run, ContinuedRuns.Run])
      assertEquals(checkedNative, Vector(edge))
      assertEquals(intercept[DomainError](moved.windowDecision(run, nextKey, false)).code, "stale-claim")
      moved.maintenance.deletePurged.unsafeRunSync()
      assertEquals(checkedNative, Vector.empty[ContinuedRuns.Edge])
    } } }
  }
}
