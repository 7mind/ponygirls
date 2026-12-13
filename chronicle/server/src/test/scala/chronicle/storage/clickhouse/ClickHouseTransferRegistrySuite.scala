package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, EmbeddingLedger, Fixtures, IndexProfile, IndexProfileCatalog, OwnerProfileSwitch, OwnerTarget, PostgresLifecycle}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.BlockObligation
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import chronicle.storage.transfer.Fixtures as SourceFixture
import io.circe.Json
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, Row, RuntimeInventory, UnitLimits}
import ponygirls.retrieval.{EmbeddingManifest, ManifestDetails, ManifestSource}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestHistory, ClickHouseManifestLedger}
import scala.concurrent.duration.Duration

final class ClickHouseTransferRegistrySuite extends munit.FunSuite {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHouseTransferRegistry as RegistryRead
  import ClickHouseTransferRegistryBlocks as Blocks

  private val current = Fixtures.config()
  private val base = IndexProfileCatalog.current(current).preferred
  private val namespace = EmbeddingLedger.namespace
  private val epoch = Instant.parse("2026-01-01T04:05:06.010011Z")
  private def run[A](body: IO[A]): A = body.unsafeRunSync()
  private def launch(f: ClickHouseFixture, engine: ClickHouseEngine, config: Config): ClickHouseStorage = {
    val out = f.storage(engine, config)
    out.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    out
  }
  private def native(f: ClickHouseFixture): RuntimeInventory = new RuntimeInventory(f.db.direct, f.db.name, Engines.Units)
  private def witness(f: ClickHouseFixture, held: Option[Reservation] = None): ExportWitness.Target = {
    val db = native(f)
    val id = TargetId(db.identity(), f.db.name, Backend.ClickHouse)
    val commit = db.current().get
    val freeze = FreezeId(UUID.randomUUID())
    val digest = SourceFixture.hash
    val header = Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value, epoch, Placement.Store, digest, digest, digest, digest)
    val reservation = held.getOrElse(Reservation(Frozen(FreezeRequest(freeze, id, Placement.Store), header), digest))
    ExportWitness.Target(reservation, NativeHead(id, commit.sequence, utf8(commit.id)))
  }
  private def page(e: ClickHouseEngine, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], b: Bounds): Page =
    run(e.read(RegistryRead.page(_, at, kind, after, b)))
  private def all(e: ClickHouseEngine, at: ExportWitness.Target, kind: Logical, bounds: Bounds): Vector[Record] = {
    var next = Option.empty[Cursor]
    val result = Vector.newBuilder[Record]
    var pages = 0
    while (pages == 0 || next.nonEmpty) {
      val p = page(e, at, kind, next, bounds)
      result ++= p.records; next = p.next; pages += 1
      assert(pages <= RegistryRead.CensusRows + 1)
    }
    result.result()
  }
  private def closure(e: ClickHouseEngine, at: ExportWitness.Target): Unit = {
    var next = Option.empty[Bytes]
    var steps = 0
    while (steps == 0 || next.nonEmpty) {
      next = run(e.read(RegistryRead.checkProducts(_, at, next, Bounds(4, Bounds.Production.bytes))))
      steps += 1
      assert(steps <= RegistryRead.CensusRows + 4)
    }
  }
  private def refusal(code: Refusal, k: Key)(body: => Any): Unit = {
    val e = intercept[TransferFailure](body)
    assertEquals((e.code, e.kind, e.range), (code, Some(k.kind), Some(rangeOf(k))))
  }
  private def record(p: IndexProfile): Record.Profile = Record.Profile(p.profile, p.embedding.id, p.policy.toString, Value.SemanticJson(p.descriptor))
  private def embedded(p: IndexProfile): Record.Space = Record.Space(p.embedding.id, p.embedding.dimensions, Value.SemanticJson(p.embedding.json))
  private def logical[A <: Record](r: A): Value.SemanticJson = values(r).head._2.asInstanceOf[Value.SemanticJson]
  private def boundary(row: Record, bytes: Bytes): ClickHouseTransferKindSeam.FrozenRecord = new ClickHouseTransferKindSeam.FrozenRecord {
    def source: ExportView = fail("this record has no cross-family source probe")
    def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO(Record.ValueBlock(key(row), field, offset,
      bytes.slice(offset.toInt, math.min(bytes.size, offset.toInt + BlockBytes))))
  }

  test("live starts and a switch leave immutable registrations and a disabled owner's epoch that survive both inverses") {
    ClickHouseFixture { source => ClickHouseFixture { destination =>
      val a = source.engine()
      val active = current.copy(annotation = current.annotation.copy(model = "another annotation model"))
      // A start retargets owners to a preferred profile that differs from theirs in the embedding space ONLY
      // ([[ClickHouseSpaceRetarget]]). This start is here to register a second space and profile, not to move
      // owners: its profile therefore also has another annotation identity, as the third start's has.
      val historical = current.copy(embedding = current.embedding.copy(dimensions = base.embedding.dimensions + 2, revision = "retained-width"),
        annotation = current.annotation.copy(model = "a retired annotation model"))
      val now = IndexProfileCatalog.current(active).preferred
      val old = IndexProfileCatalog.current(historical).preferred
      val product = launch(source, a, current)
      launch(source, a, historical)
      launch(source, a, active)
      val handler = new ClickHouseProfileSwitch(IndexProfileCatalog.current(active))
      val preview = product.reading(handler.plan(_, "a"))
      product.writing(handler.apply(_, "a", OwnerProfileSwitch.Apply(UUID.randomUUID(), preview.targetProfile, preview.selectionHash)))
      product.writing(Users.enable(_, "a", false))
      // An older executable policy label does not reconstruct the declaration of a modern deployment.
      val retained: Record.Profile = Record.Profile("retired/é", old.embedding.id, "predecessor policy", Value.SemanticJson(old.descriptor))
      product.writing(_.put(Row(ProfileRow.kind.name, ProfileRow.kind.key(retained.id), Json.obj(
        "space" -> Json.fromString(retained.space), "policy" -> Json.fromString(retained.policy), "descriptor" -> old.descriptor).noSpaces, Columns.empty)))
      val b = source.engine()
      val at = witness(source)
      val expected = Vector(embedded(base), embedded(old), record(base), record(now), record(old), retained,
        Record.OwnerTarget("a", now.profile, 1L), Record.OwnerTarget("b", base.profile, 0L), Record.OwnerTarget("c", base.profile, 0L))
      val before = expected.groupBy(_.kind).toVector.flatMap { (kind, rows) =>
        val observed = all(b, at, kind, Bounds(1, Bounds.Production.bytes))
        assertEquals(observed.map(encode), rows.sortBy(key)(using keyOrder).map(encode))
        observed
      }
      closure(b, at)
      val inputs = before.collect { case s: Record.Space =>
        val value = io.circe.parser.parse(new String(canonicalJson(logical(s).json).toArray, java.nio.charset.StandardCharsets.UTF_8)).toOption.get
        RegistryRead.space(s, value)
      }
      val tables = RegistryRead.requiredVectorTables(inputs, Seq(now))
      assert(tables.contains(ChronicleTables.vectors(old.embedding.dimensions)))
      assert(!tables.contains(ChronicleTables.vectors(old.embedding.dimensions + 1)))
      val dst = destination.engine()
      run(dst.createTables(tables))
      val heldUsers = run(b.read { view => current.users.map { u => view.get(UserRow.kind.name, UserRow.kind.key(u.id)).get } })
      run(dst.write { view =>
        inputs.foreach(s => view.put(SpaceRow.row(s)))
        before.foreach {
          case p: Record.Profile => view.put(ProfileRow.row(RegistryRead.profile(p, logical(p).json)))
          case t: Record.OwnerTarget => view.put(TargetRow.row(RegistryRead.ownerTarget(t)))
          case _ => ()
        }
        heldUsers.foreach(view.put)
      })
      val reopened = destination.engine()
      val restored = launch(destination, reopened, active.copy(users = active.users.map(u => if (u.id == "a") u.copy(enabled = false) else u)))
      restored.reading { view =>
        assert(!UserRow.value(view.get(UserRow.kind.name, UserRow.kind.key("a")).get).enabled)
        assertEquals(TargetRow.value(view.get(TargetRow.kind.name, TargetRow.kind.key("a")).get)._2, OwnerTarget(now.profile, 1L))
        assertEquals(SpaceRow.dimensions(view.get(SpaceRow.kind.name, SpaceRow.kind.key(old.embedding.id)).get), old.embedding.dimensions)
        assert(ProfileRow.same(view.get(ProfileRow.kind.name, ProfileRow.kind.key(now.profile)).get, now))
      }
      val after = witness(destination)
      expected.groupBy(_.kind).foreach { (kind, rows) =>
        assertEquals(all(reopened, after, kind, Bounds.Production).map(encode), rows.sortBy(key)(using keyOrder).map(encode))
      }
      closure(reopened, after)
    }}
  }

  test("adoption inversion retains its places; gaps, suppression, wrong namespace, bytes and time refuse in the census") {
    ClickHouseFixture { source => ClickHouseFixture { destination =>
      val first = EmbeddingManifest(base.embedding, None)
      val second = first.copy(space = first.space.copy(revision = "other"), details = Some(
        ManifestDetails("another model", "a" * 64, "controlled", "float32", "mean", 512, base.embedding.dimensions, Nil)))
      val logical = Vector((first, false, epoch.plusSeconds(5L)), (second, true, epoch.plusNanos(1000L)), (first, false, epoch)).zipWithIndex.map {
        case ((manifest, reported, time), i) =>
          Record.Adoption(namespace, i + 1L, manifest.id, Value.Opaque(utf8(manifest.json.noSpaces)), reported, time): Record.Adoption
      }
      val a = source.recorded()._1
      val ledger = new ClickHouseManifestLedger(namespace)
      run(a.write { view => logical.foreach { row =>
        val manifest = if (row.id == first.id) first else second
        ledger.on(view).adopt(manifest, if (row.reported) ManifestSource.Reported else ManifestSource.Declared, row.adoptedAt)
      }})
      val observed = all(a, witness(source), Logical.Adoption, Bounds(1, Bounds.Production.bytes))
      assertEquals(observed.map(encode), logical.map(encode))
      val b = destination.recorded()._1
      var last = Option.empty[RegistryRead.AdoptionTail]
      observed.foreach { record =>
        val row = record.asInstanceOf[Record.Adoption]
        last = Some(RegistryRead.nextAdoption(last, row))
        val input = RegistryRead.adoption(row)
        run(b.write(view => ledger.on(view).adopt(input.manifest, input.source, input.at)))
      }
      val reopened = destination.engine()
      val nativeOrder = run(reopened.read(view => ledger.history(view, logical.size)))
      assertEquals(nativeOrder.map(_.manifest.id), logical.reverse.map(_.id).toList)
      assertEquals(all(reopened, witness(destination), Logical.Adoption, Bounds.Production).map(encode), logical.map(encode))
      val prior = Some(RegistryRead.nextAdoption(None, logical.head))
      val duplicate = logical.head.copy(position = 2L)
      refusal(Refusal.InvalidDensity, key(duplicate))(RegistryRead.nextAdoption(prior, duplicate))
      refusal(Refusal.InvalidDensity, key(logical.last))(RegistryRead.nextAdoption(prior, logical.last))
      val changed = logical.head.copy(namespace = "unrelated")
      refusal(Refusal.InvalidRecord, key(changed))(RegistryRead.nextAdoption(None, changed))
      val precision = logical.head.copy(adoptedAt = epoch.plusNanos(1L))
      refusal(Refusal.InvalidRecord, key(precision))(RegistryRead.adoption(precision))
      val text = logical.head.copy(document = Value.Opaque(utf8(" " + first.json.noSpaces)))
      refusal(Refusal.InvalidRecord, key(text))(RegistryRead.adoption(text))
      run(a.write(_.delete(ClickHouseManifestLedger.Kind, ClickHouseManifestHistory.nativeKey(namespace, 2L))))
      val broken = witness(source)
      val cursor = Cursor(Logical.Adoption, broken.snapshot, CursorPosition.Keyset(key(logical.head)))
      refusal(Refusal.InvalidDensity, key(logical.last))(page(a, broken, Logical.Adoption, None, Bounds(1, Bounds.Production.bytes)))
      refusal(Refusal.InvalidDensity, key(logical.last))(page(a, broken, Logical.Adoption, Some(cursor), Bounds.Production))
    }}
  }

  test("canonical seek across escapes uses the last emitted key; reopen, byte cut, EOF and same-count replacement") {
    ClickHouseFixture { f =>
      val (e, wire) = f.recorded()
      val storage = launch(f, e, current)
      val names = Vector("!", "%", "%2F", "/", "0", "zé", "z𐀀")
      val expected = (names.map(id => record(base.copy(profile = id))) :+ record(base)).sortBy(key)(using keyOrder)
      storage.writing { view => names.reverse.foreach(id => view.put(ProfileRow.row(base.copy(profile = id)))) }
      val at = witness(f)
      val first = page(e, at, Logical.Profile, None, Bounds(16, encode(expected.head).size.toLong))
      assertEquals(first.records.map(encode), Vector(encode(expected.head)))
      assertEquals(first.next.map(_.position), Some(CursorPosition.Keyset(key(expected.head))))
      refusal(Refusal.Limit, key(expected.head))(page(e, at, Logical.Profile, None, Bounds(1, encode(expected.head).size.toLong - 1L)))
      val reopened = f.engine()
      assertEquals(page(reopened, at, Logical.Profile, first.next, Bounds.Production).records.map(encode), expected.tail.map(encode))
      val before = wire.requests.size
      val eof = Cursor(Logical.Profile, at.snapshot, CursorPosition.Keyset(key(expected.last)))
      assertEquals(page(e, at, Logical.Profile, Some(eof), Bounds.Production), Page(Vector.empty, None))
      val sent = wire.requests.drop(before).map(ClickHouseFixture.text)
      assertEquals(sent.count(_.contains("AS native_key")), 1)
      assertEquals(sent.count(_.contains("SELECT key, body, s1, s2")), 0)
      def profileSeal(rs: Vector[Record]): SealedManifest = seal(at.reservation.frozen.header, Logical.values.toVector.map { k =>
        val acc = new KindAccumulator(k)
        if (k == Logical.Profile) rs.foreach(acc.add)
        acc.finish()
      })
      val planned = profileSeal(expected)
      planned.requireSame(profileSeal(all(reopened, at, Logical.Profile, Bounds.Production)))
      val replacement = base.copy(profile = expected.last.id, descriptor = Json.obj("later" -> Json.fromString("replacement")))
      run(e.write(_.put(ProfileRow.row(replacement))))
      assertEquals(intercept[TransferFailure](page(reopened, at, Logical.Profile, first.next, Bounds.Production)).code, Refusal.TargetChanged)
      val changed = witness(f, Some(at.reservation))
      assertEquals(intercept[TransferFailure](page(reopened, changed, Logical.Profile, first.next, Bounds.Production)).code, Refusal.InvalidCursor)
      val actual = all(reopened, changed, Logical.Profile, Bounds.Production)
      assertEquals(actual.map(encode), (expected.init :+ record(replacement)).map(encode))
      assertEquals(actual.size, expected.size)
      refusal(Refusal.ManifestMismatch, key(expected.last))(planned.requireSame(profileSeal(actual)))
    }
  }

  test("blocked product descriptors are resolved by typed parent and grid across reopen, with admission before expansion") {
    ClickHouseFixture { f => ClickHouseFixture { destination =>
      val e = f.recorded()._1
      val large = base.copy(descriptor = Json.obj("f" -> Json.fromString("é" * ((Blocks.ValueBytes - 8) / 2))))
      run(e.write { v => v.put(SpaceRow.row(base)); v.put(ProfileRow.row(large)) })
      val at = witness(f)
      val canonical = canonicalJson(large.descriptor)
      val expected = record(large).copy(descriptor = Value.Blocked(ValueForm.SemanticJson, ValueRef(canonical.size.toLong, Digest.hash(canonical))))
      val observed = page(e, at, Logical.Profile, None, Bounds.Production).records
      assertEquals(observed.map(encode), Vector(encode(expected)))
      val wireProfile = observed.head.asInstanceOf[Record.Profile]
      val o = ImportClosure.obligations(at.reservation.binding, wireProfile).head
      def window(target: BlockObligation, offset: Long): Bytes = {
        val reopened = f.engine()
        run(reopened.read(RegistryRead.productBlock(_, at, target, offset)))
      }
      val wireBytes = window(o, 0L) ++ window(o, BlockBytes.toLong)
      assertEquals(wireBytes, canonical)
      refusal(Refusal.InvalidBytes, o.parent)(window(o, 1L))
      refusal(Refusal.InvalidBytes, o.parent)(window(o.copy(field = ValueField.Document), 0L))
      refusal(Refusal.InvalidBytes, o.parent)(window(o.copy(binding = Digest.hash(Vector.empty)), 0L))
      refusal(Refusal.InvalidBytes, o.parent)(window(o.copy(ref = o.ref.copy(length = o.ref.length - 1L)), 0L))
      val spaceKey = key(embedded(base))
      refusal(Refusal.InvalidBytes, spaceKey)(window(o.copy(parent = spaceKey), 0L))
      val config = UnitLimits.production
      val admitted = run(RegistryRead.cost(expected, boundary(expected, canonical), Nil, config, ServerAnswer))
      val fit = config.copy(bytes = admitted.bytes + Measure.HeaderBytes)
      assertEquals(run(RegistryRead.cost(expected, boundary(expected, canonical), Nil, fit, ServerAnswer)), admitted)
      val short = fit.copy(bytes = fit.bytes - 1L)
      refusal(Refusal.Limit, key(expected))(run(RegistryRead.cost(expected, boundary(expected, canonical), Nil, short, ServerAnswer)))
      var reads = Vector.empty[Long]
      val frozen = new ClickHouseTransferKindSeam.FrozenRecord {
        def source: ExportView = fail("this profile needs only its wire windows")
        def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO { reads :+= offset } *> boundary(wireProfile, wireBytes).block(field, offset)
      }
      Vector((config.copy(bytes = BlockBytes), ServerAnswer), (config.copy(rowJson = BlockBytes), ServerAnswer),
        (config, 3L * BlockBytes)).foreach { (limits, answer) =>
        refusal(Refusal.Limit, key(expected))(run(RegistryRead.cost(wireProfile, frozen, Nil, limits, answer)))
      }
      assertEquals(reads, Vector.empty)
      val (decoded, _) = run(Blocks.descriptor(wireProfile, frozen, Blocks.ValueBytes.toLong))
      assertEquals(reads, Vector(0L, BlockBytes.toLong))
      val restored = ProfileRow.row(RegistryRead.profile(wireProfile, decoded))
      val other = destination.engine(fit)
      run(other.createTables(Nil))
      run(other.write(_.put(SpaceRow.row(base))))
      run(other.write(_.put(restored)))
      val reopened = destination.engine()
      val native = run(reopened.read(_.get(ProfileRow.kind.name, ProfileRow.kind.key(large.profile)).get))
      assert(ProfileRow.same(native, large))
      assertEquals(canonicalJson(ProfileRow.value(native).descriptor), canonical)
      assertEquals(page(reopened, witness(destination), Logical.Profile, None, Bounds.Production).records.map(encode), Vector(encode(expected)))
      val refused = intercept[ponygirls.storage.StorageFailure](run(destination.engine(short).write(_.put(restored))))
      assertEquals(refused.failureClass, ponygirls.storage.StorageFailureClass.UnitTooLarge)
      println(s"registry largest descriptor: ${canonical.size} canonical bytes, ${admitted.bytes} native charge, ${admitted.largestRow} JSON line bound")
      val tooLong = expected.copy(descriptor = Value.Blocked(ValueForm.SemanticJson, ValueRef(Blocks.ValueBytes.toLong + 1L, Digest.hash(Vector.empty))))
      refusal(Refusal.Limit, key(tooLong))(run(RegistryRead.cost(tooLong, boundary(tooLong, Vector.empty), Nil, config, ServerAnswer)))
      val explosive = large.copy(descriptor = io.circe.parser.parse("[1e2000000000]").toOption.get)
      run(e.write(_.put(ProfileRow.row(explosive))))
      refusal(Refusal.Limit, key(expected))(page(e, witness(f), Logical.Profile, None, Bounds.Production))
    }}
  }

  test("a page cuts before rendering the third decimal expansion and resumes at its last emitted profile") {
    ClickHouseFixture { f =>
      val e = f.recorded()._1
      val count = 7000
      val packed = io.circe.parser.parse(Vector.fill(count)("1e250").mkString("[", ",", "]")).toOption.get
      val plain = utf8(Vector.fill(count)("1" + "0" * 250).mkString("[", ",", "]"))
      val descriptor = Value.Blocked(ValueForm.SemanticJson, ValueRef(plain.size.toLong, Digest.hash(plain)))
      val profiles = Vector("a", "b", "c").map(id => base.copy(profile = id, descriptor = packed))
      val expected = profiles.map(p => record(p).copy(descriptor = descriptor))
      run(e.write(v => profiles.foreach(p => v.put(ProfileRow.row(p)))))
      val at = witness(f)
      val first = run(e.read(RegistryRead.readPage(_, at, Logical.Profile, None, Bounds.Production)))
      assertEquals(first.page.records.map(encode), expected.take(2).map(encode))
      assertEquals(first.expandedBytes, plain.size.toLong * 2L)
      assertEquals(first.page.next.map(_.position), Some(CursorPosition.Keyset(key(expected(1)))))
      assertEquals(page(e, at, Logical.Profile, first.page.next, Bounds.Production).records.map(encode), expected.drop(2).map(encode))
    }
  }

  test("a page charges every rendering of an inline descriptor and cuts before the record that would exceed its work budget") {
    ClickHouseFixture { f =>
      val e = f.recorded()._1
      val count = 2000
      // Each descriptor stays inline: count * (1 + 250 digits) + (count - 1) commas + 2 brackets bytes, rendered three
      // times on the way to a checked page (the reader's own, its frame, the contract's page check).
      val size = count.toLong * 251L + (count - 1).toLong + 2L
      val renderings = 3L
      val budget = 4L * BlockBytes
      assert(size < BlockBytes && 2L * renderings * size <= budget && 3L * renderings * size > budget)
      val packed = io.circe.parser.parse(Vector.fill(count)("1e250").mkString("[", ",", "]")).toOption.get
      assertEquals(canonicalJson(packed).size.toLong, size)
      val profiles = Vector("a", "b", "c").map(id => base.copy(profile = id, descriptor = packed))
      val expected = profiles.map(record)
      run(e.write(v => profiles.foreach(p => v.put(ProfileRow.row(p)))))
      val at = witness(f)
      val first = run(e.read(RegistryRead.readPage(_, at, Logical.Profile, None, Bounds.Production)))
      assertEquals(first.page.records.map(encode), expected.take(2).map(encode))
      assertEquals(first.expandedBytes, 2L * renderings * size)
      assert(first.expandedBytes <= budget)
      assertEquals(first.page.next.map(_.position), Some(CursorPosition.Keyset(key(expected(1)))))
      val second = run(e.read(RegistryRead.readPage(_, at, Logical.Profile, first.page.next, Bounds.Production)))
      assertEquals(second.page.records.map(encode), expected.drop(2).map(encode))
      assertEquals(second.expandedBytes, renderings * size)
      assertEquals(second.page.next, None)
      assertEquals((first.page.records ++ second.page.records).map(encode), expected.map(encode))
    }
  }

  test("preflight and readback agree about a narrow locator answer, including an empty kind") {
    ClickHouseFixture { f =>
      val (e, _) = f.configured(_.copy(maxAnswerBytes = BlockBytes.toLong))
      run(e.createTables(Nil))
      run(e.write(_.put(SpaceRow.row(base))))
      val at = witness(f)
      val r = embedded(base)
      val units = UnitLimits.production
      run(RegistryRead.cost(r, boundary(r, Vector.empty), Nil, units, ServerAnswer))
      refusal(Refusal.Limit, key(r))(run(RegistryRead.cost(r, boundary(r, Vector.empty), Nil, units, BlockBytes)))
      Vector(Logical.Space, Logical.Profile).foreach { kind =>
        val admission = intercept[TransferFailure](RegistryRead.startCensus(kind, BlockBytes))
        val observed = intercept[TransferFailure](page(e, at, kind, None, Bounds.Production))
        assertEquals((admission.code, admission.kind), (Refusal.Limit, Some(kind)))
        assertEquals((observed.code, observed.kind), (admission.code, admission.kind))
      }
    }
  }

  private val ServerAnswer = ponygirls.clickhouse.ServerSuite.AnswerBytes

  test("coverage checks both missing dependencies and an empty owner family; inconsistent projections are not echoed") {
    ClickHouseFixture { f =>
      val e = f.recorded()._1
      run(e.write(_.put(ProfileRow.row(base))))
      refusal(Refusal.MissingLink, key(record(base)))(closure(e, witness(f)))
      val owner = "retained/owner"
      val t: Record.OwnerTarget = Record.OwnerTarget(owner, base.profile, Long.MaxValue)
      run(e.write { view =>
        view.put(SpaceRow.row(base))
        view.put(UserRow.row(StoredUser(owner, owner, false, false, SourceFixture.testCredential)))
      })
      refusal(Refusal.MissingLink, key(t))(closure(e, witness(f)))
      val row = TargetRow.row(RegistryRead.ownerTarget(t))
      run(e.write(_.put(row)))
      closure(e, witness(f))
      assertEquals(page(e, witness(f), Logical.OwnerTarget, None, Bounds.Production).records.map(encode), Vector(encode(t)))
      run(e.write(_.put(row.copy(columns = row.columns.copy(n1 = 0L)))))
      refusal(Refusal.InvalidRecord, key(t))(page(e, witness(f), Logical.OwnerTarget, None, Bounds.Production))
      val s = embedded(base)
      refusal(Refusal.InvalidRecord, key(s))(RegistryRead.space(s.copy(width = s.width + 1), base.embedding.json))
      refusal(Refusal.Deployment, key(record(base)))(RegistryRead.checkDeclaration(record(base).copy(policy = "historical"), base.descriptor, Seq(base)))
    }
  }
  test("the measured locator census admits a complete bounded family, including a late seek, and refuses it whole one over") {
    ClickHouseFixture { f =>
      val (e, wire) = f.recorded()
      val cap = RegistryRead.CensusRows
      val storage = launch(f, e, current)
      val retained = Vector.tabulate(cap - 1)(n => base.copy(profile = f"retained/$n%04d", descriptor = Json.obj("revision" -> Json.fromInt(n))))
      val profiles = (base +: retained).sortBy(_.profile)(using textOrder)
      val wanted = profiles.map(record)
      val rows = profiles.map(p => ProfileRow.row(p))
      val before = wire.requests.size
      storage.writing { v => retained.foreach(p => v.put(ProfileRow.row(p))) }
      assertEquals(wire.requests.drop(before).count(r => ClickHouseFixture.named(r) == "block"), 1)
      val at = witness(f)
      val began = System.nanoTime()
      val observed = all(e, at, Logical.Profile, Bounds.Production)
      val elapsed = (System.nanoTime() - began).toDouble / 1e9
      assertEquals(observed.map(encode), wanted.map(encode))
      val late = Cursor(Logical.Profile, at.snapshot, CursorPosition.Keyset(key(wanted(cap - 2))))
      val tail = page(e, at, Logical.Profile, Some(late), Bounds.Production)
      assertEquals(tail.records.map(encode), Vector(encode(wanted.last)))
      val census = wanted.zip(rows).foldLeft(RegistryRead.startCensus(Logical.Profile, ServerAnswer)) { case (c, (r, stored)) => c.add(key(r), Measure.of(stored)) }
      val over = record(base.copy(profile = "unadmitted"))
      refusal(Refusal.Limit, key(over))(census.add(key(over), Measure.of(ProfileRow.row(base.copy(profile = over.id)))))
      val plan = f.db.rows(s"EXPLAIN indexes=1 SELECT key, argMax(body, seq) FROM control WHERE kind = '${ProfileRow.kind.name}' AND seq <= ${at.head.generation} GROUP BY key ORDER BY key LIMIT ${cap + 1}")
      println(f"registry census: $cap rows at ${cap / elapsed}%.1f rows/s; ${census.keyBytes} locator bytes; ${census.nativeBytes} charged row bytes")
      println(plan.map(_.text("explain")).mkString("registry census EXPLAIN:\n", "\n", ""))
      run(e.write(_.put(ProfileRow.row(base.copy(profile = over.id)))))
      val overrun = intercept[TransferFailure](page(e, witness(f), Logical.Profile, None, Bounds.Production))
      assertEquals((overrun.code, overrun.kind), (Refusal.Limit, Some(Logical.Profile)))
    }
  }

}
