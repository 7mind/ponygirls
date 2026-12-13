package ponygirls.retrieval.mongodb

import com.mongodb.ConnectionString
import com.mongodb.client.MongoClients
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import org.bson.{BsonDocument, BsonNull, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.{CutProxy, Doc, MongoEndpoint, MongoFailure, MongoStore, ServerSuite, TestDatabase}
import ponygirls.retrieval.mongodb.MongoManifestReverse.*
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.provenance
import ponygirls.retrieval.lexical.LexicalRule

final class MongoManifestReverseSuite extends ServerSuite {
  private val Staged = MongoRetrieval.Staged
  private val Layouts = MongoRetrieval.Layouts
  private val WholeBytes = 2L * 1024 * 1024
  private def ask(rows: Int, bytes: Long = WholeBytes, time: ReadDeadline = ReadDeadline.StoreDefault): PageRequest =
    PageRequest(RowLimit(rows), ByteBudget(bytes), time)
  private def bsonBytes(row: BsonDocument): Long =
    new RawBsonDocument(row, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
  private val Authority = ManifestAuthority("writer", None)
  private val Description = ManifestDescription(Vector.empty, Set("reader"), true, false, None)

  private def fixtureTest(name: String)(run: TestDatabase => Unit): Unit = database.test(name) { db =>
    timed(s"case '$name'")(run(db))
  }
  private def timed[A](name: String)(run: => A): A = {
    val load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val start = System.nanoTime()
    val result = run
    println(f"mgr $name%s ${(System.nanoTime() - start) / 1e9}%.3f s at load $load%s")
    result
  }

  private final class Fixture(db: TestDatabase, namespace: String = "reverse") {
    val store = db.store()
    def indexFor(name: String): MongoRetrieval = new MongoRetrieval(name, None, CandidatePolicy.candidatesPerLeg,
      None, RetrievalLimits.production, RetrievalLayout.Manifest)
    val index = indexFor(namespace)
    val keys = new StagedKeys(index.ns)
    MongoRetrieval.prepare(store)
    store.write(unit => MongoManifestNamespaceBinding.checkOrBind(unit, Vector(index)))

    def write[A](run: RetrievalUnit => A): A = store.write(unit => run(index.on(unit)))
    def forward[A](run: RetrievalReads => A): A = store.read(unit => run(index.reads(unit)))
    def raw(key: String): BsonDocument = store.read(_.in(Staged).get(key)).get
    def put(rows: BsonDocument*): Unit = store.write(unit => rows.foreach(unit.in(Staged).put))
    def insert(rows: Vector[BsonDocument]): Unit = store.write(_.in(Staged).insertAll(rows))
    def drop(key: String): Unit = { store.write(_.in(Staged).delete(key)); () }
    def heads(after: Option[HeadPosition], page: PageRequest): Vector[Head] =
      store.read(reader.heads(_, index, after, page))
    def ranges(token: StageToken, after: Option[RangePosition], page: PageRequest): Vector[StoredRange] =
      store.read(reader.ranges(_, index, token, after, page))
    def range(token: StageToken, first: Int, count: Int): BsonDocument =
      StagedDocuments.row(keys.range(token.id, first), "first" -> Doc.int(first), "count" -> Doc.int(count))

    def install(source: String, version: String, sizes: Vector[Int] = Vector.empty, carry: Boolean = false): StageToken = {
      val current = forward(_.manifestHead(source))
      val incarnation = forward(_.incarnation(source)) match {
        case found if found.live => found
        case retired => write(_.createIncarnation(source, retired)(true))
      }
      val desc = write(_.beginDescription(DescriptionSpec(source, incarnation, DescriptionTarget.Install(version, current, Set.empty),
        version, Description, 0)))
      val chunks = Vector.tabulate(sizes.sum)(i => InputChunk(s"chunk-$i", "alpha", provenance))
      val content = chunks.foldLeft(StageProgress.Empty)(StageProgress.append(_, _, None))
      val spec = StageSpec(source, incarnation, version, current, Authority, LexicalRule.id, ManifestMode.WordsOnly,
        content.next, desc, Set.empty, None, Option.when(carry)(current.get.pin), content.digest, None)
      val token = write(_.beginStage(spec)(Some(Authority)))
      var first = 0
      sizes.foreach { count =>
        val next = first + count
        val part = if (carry) StagePart.Carried(first, count, first)
          else StagePart.Chunks(first, chunks.slice(first, next), Vector.fill(count)(None))
        write(_.stagePart(token, part)(Some(Authority)))
        first = next
      }
      var seal = SealProgress(0, false)
      (0 until math.max(1, sizes.size)).iterator.takeWhile(_ => !seal.sealedVersion).foreach { _ =>
        seal = write(_.sealStage(token, content, seal.checked)(Some(Authority)))
      }
      assert(seal.sealedVersion)
      assertEquals(write(_.installStage(token)(Some(Authority))), ManifestPin(version, token.id))
      token
    }
  }

  private def refused(reason: UnavailableReason)(run: => Any): Unit =
    assertEquals(intercept[RetrievalError](run).reason, Some(reason))

  private val Incomplete = UnavailableReason.Incomplete
  private val Capacity = UnavailableReason.CapacityExceeded
  private def coordinates(found: Vector[StoredRange]): Vector[(Int, Int)] = found.map(r => r.first.value -> r.count.value)

  fixtureTest("head pages match physical order across UTF-8 keys, prefix-related sources and namespaces") { db =>
    val f = new Fixture(db)
    assertEquals(f.heads(None, ask(2)), Vector.empty[Head])
    refused(Incomplete)(f.store.read(reader.heads(_, f.indexFor("unbound"), None, ask(2))))
    val names = Vector("á", "a", "𐐷", "aa", "中")
    val tokens = names.map(f.install(_, "v1"))
    val adjacent = new Fixture(db, "reverse-elsewhere")
    adjacent.install("b", "v1")
    val physical = db.rows(Staged).filter(row => row.getString("_id").getValue.startsWith(f.keys.headPrefix))
    val opening = f.heads(None, ask(2))
    val middle = f.heads(Some(opening.last.position), ask(2))
    val last = f.heads(Some(middle.last.position), ask(2))
    assertEquals(last.size, 1)
    val walked = opening ++ middle ++ last
    assertEquals(walked.map(h => f.keys.head(h.installed.source)), physical.map(_.getString("_id").getValue))
    assertEquals(walked.map(_.installed).toSet, tokens.toSet)
    assertEquals(walked.map(_.head), physical.map(p => StagedDocuments.head(ponygirls.mongodb.Stored(Staged, p).nested("head"))))
    assertEquals(f.heads(Some(last.last.position), ask(2)), Vector.empty[Head])
    refused(Incomplete)(adjacent.heads(Some(opening.last.position), ask(1)))
  }

  fixtureTest("a physical head claiming the previous source cannot be skipped or become EOF") { db =>
    val f = new Fixture(db)
    Vector("a", "b", "c").foreach(f.install(_, "v1"))
    val opening = f.heads(None, ask(1)).head
    val original = f.raw(f.keys.head("b"))
    f.put(original.clone().append("source", Doc.text("a")).append("encoded", Doc.text(Keys.base64("a"))))
    assertEquals(f.forward(_.manifestRecords(Some(opening.installed.source), 1)).map(_.source), List("a"))
    refused(Incomplete)(f.heads(Some(opening.position), ask(1)))
    refused(Incomplete)(f.heads(None, ask(3)))
    f.put(original)
    assertEquals(f.heads(Some(opening.position), ask(2)).map(_.installed.source), Vector("b", "c"))
    val a = f.raw(f.keys.head("a"))
    f.put(a.clone().append("root", Doc.text(UUID.randomUUID().toString)))
    refused(Incomplete)(f.heads(None, ask(1)))
    f.put(a.clone().append("encoded", Doc.text(Keys.base64("b"))))
    refused(Incomplete)(f.heads(None, ask(1)))
  }

  fixtureTest("an epoch-only head corruption fails the whole page despite the forward record agreeing") { db =>
    val f = new Fixture(db)
    f.install("a", "v1")
    val token = f.install("b", "v1")
    val head = f.raw(f.keys.head(token.source))
    val altered = head.clone().append("incarnation", StagedDocuments.life(token.incarnation.copy(epoch = token.incarnation.epoch + 1L)))
    f.put(altered)
    assertEquals(f.forward(_.manifestRecords(Some("a"), 1)).head.incarnation.epoch, token.incarnation.epoch + 1L)
    assertEquals(f.forward(_.incarnation(token.source)), token.incarnation)
    refused(Incomplete)(f.heads(None, ask(2)))
    f.put(head)
    val registered = f.raw(f.keys.version(token))
    f.put(registered.clone().append("installed", Doc.flag(false)))
    refused(Incomplete)(f.heads(None, ask(2)))
  }

  fixtureTest("short and full range pages show surplus, gaps and overlap without consulting the declaration") { db =>
    val f = new Fixture(db)
    val token = f.install("sample", "v1", Vector(2, 1))
    val zero = f.install("empty", "v0")
    assertEquals(f.ranges(zero, None, ask(1)), Vector.empty[StoredRange])
    f.put(f.range(zero, 0, 1))
    val noSlots = f.ranges(zero, None, ask(3))
    assertEquals(coordinates(noSlots), Vector(0 -> 1))
    assertEquals(f.ranges(zero, Some(noSlots.last.position), ask(3)), Vector.empty[StoredRange])

    val pin = ManifestPin(token.version, token.id)
    val before = f.forward(_.manifestPieces(token.source, pin, 0, 3))
    f.put(f.range(token, 3, 1))
    assertEquals(f.forward(_.manifestPieces(token.source, pin, 0, 3)), before)
    val first = f.ranges(token, None, ask(2))
    assertEquals(coordinates(first), Vector(0 -> 2, 2 -> 1))
    val tail = f.ranges(token, Some(first.last.position), ask(2))
    assertEquals(coordinates(tail), Vector(3 -> 1))
    assertEquals(f.ranges(token, Some(tail.last.position), ask(2)), Vector.empty[StoredRange])

    f.drop(f.keys.range(token.id, 2))
    val prior = f.ranges(token, None, ask(1)).head
    assertEquals(coordinates(f.ranges(token, Some(prior.position), ask(1))), Vector(3 -> 1)) // gap at 2
    f.put(f.range(token, 1, 2))
    assertEquals(coordinates(f.ranges(token, Some(prior.position), ask(2))), Vector(1 -> 2, 3 -> 1)) // overlap at 1
  }

  fixtureTest("range cursors stay with their installation and an open snapshot survives replacement") { db =>
    val f = new Fixture(db)
    val donor = f.install("shared", "donor", Vector(2, 1))
    val token = f.install("shared", "carried", Vector(2), carry = true)
    val unrelated = f.install("other", "another", Vector(1))
    val adjacent = new Fixture(db, "reverse-elsewhere")
    val foreign = adjacent.install("shared", "foreign", Vector(1))
    // Directory- and namespace-adjacent rows must not be interpreted as malformed rows of this root.
    f.put(f.range(token.copy(id = token.id + "0"), 2, 1), adjacent.range(token, 2, 1))
    val secondReader = db.store()
    val old = secondReader.read { unit =>
      val pos = reader.ranges(unit, f.index, token, None, ask(1)).head
      assertEquals(pos.count, SlotCount(2))
      f.install("shared", "replacement", Vector(1, 1))
      assertEquals(reader.ranges(unit, f.index, token, Some(pos.position), ask(1)), Vector.empty[StoredRange])
      pos
    }
    refused(Incomplete)(f.ranges(token, Some(old.position), ask(1)))
    refused(Incomplete)(f.ranges(donor, None, ask(1)))
    refused(Incomplete)(f.ranges(unrelated, Some(old.position), ask(1)))
    refused(Incomplete)(adjacent.ranges(foreign, Some(old.position), ask(1)))
  }

  fixtureTest("range evidence rejects malformed keys (even after a valid tail), lengths and slot arithmetic") { db =>
    val f = new Fixture(db)
    val token = f.install("sample", "v1", Vector(1))
    val next = f.ranges(token, None, ask(1)).head.position
    val prefix = f.keys.ranges(token.id)
    val valid = f.range(token, 1, 1)
    val malformed = Vector(
      valid.clone().append("first", Doc.int(2)),
      valid.clone().append("count", Doc.int(0)),
      f.range(token, Int.MaxValue, 1),
      valid.clone().append("_id", Doc.text(prefix + "~")),
      valid.clone().append("_id", Doc.text(prefix + "雪")))
    malformed.foreach { row =>
      f.put(row)
      refused(Incomplete)(f.ranges(token, Some(next), ask(2)))
      f.drop(row.getString("_id").getValue)
    }
    f.put(valid.clone().append("_id", Doc.text(prefix)))
    refused(Incomplete)(f.ranges(token, None, ask(2)))
    f.drop(prefix)
    val stage = f.raw(f.keys.stage(token))
    f.put(stage.clone().append("token", StagedDocuments.stageToken(token.copy(version = "wrong"))))
    refused(Incomplete)(f.ranges(token, Some(next), ask(2)))
  }

  fixtureTest("maximum seeks bound BSON, documents and index entries, and deny one more whole") { db =>
    val f = new Fixture(db)
    val maximum = StagedView.PageRows
    val token = f.install("z", "v1")
    def smallInstall(source: String): (BsonDocument, Vector[BsonDocument]) = {
      val stage = StageToken(f.index.namespace, source, token.incarnation, "v", UUID.randomUUID().toString)
      val head = StagedDocuments.row(f.keys.head(source), "source" -> Doc.text(source), "encoded" -> Doc.text(Keys.base64(source)),
        "incarnation" -> StagedDocuments.life(stage.incarnation), "root" -> Doc.text(stage.id),
        "head" -> StagedDocuments.head(ManifestHead(ManifestPin(stage.version, stage.id), "metadata")))
      val fence = StagedDocuments.life(stage.incarnation).append("_id", Doc.text(f.keys.life(source)))
      val witness = StagedDocuments.row(f.keys.stage(stage), "token" -> StagedDocuments.stageToken(stage),
        "retired" -> Doc.flag(false), "verified" -> Doc("sealed" -> Doc.flag(true)))
      val version = StagedDocuments.row(f.keys.version(stage), "latest" -> StagedDocuments.stageToken(stage), "installed" -> Doc.flag(true))
      head -> Vector(fence, witness, version)
    }
    val earlier = Vector.tabulate(maximum)(i => smallInstall(f"a$i%04d"))
    val wide = Vector.tabulate(maximum)(i => smallInstall(f"b$i%04d"))
    // Serialized independently: two layout documents, heads, three sets of anchors, one summary per seek,
    // and one summary for a possible replay of the first probe.
    val summary = bsonBytes(Doc("_id" -> BsonNull.VALUE, "rows" -> Doc.int(0), "bytes" -> Doc.long(0L)))
    def physical(page: Vector[(BsonDocument, Vector[BsonDocument])]): Vector[BsonDocument] =
      page.flatMap((head, anchors) => head +: anchors)
    val padding = WholeBytes - db.rows(Layouts).map(bsonBytes).sum - physical(wide).map(bsonBytes).sum - 7L * summary
    assert(padding > maximum)
    wide.zipWithIndex.foreach { case ((raw, _), i) =>
      val extra = padding / maximum + (if (i < padding % maximum) 1L else 0L)
      raw.getDocument("head").append("revision", Doc.text("metadata" + "x" * extra.toInt))
      // This BSON is not witness evidence and must not consume the page's projected byte allowance.
      if (i == maximum - 1) raw.append("header", Doc.text("not projected" * 1024))
    }
    f.insert(physical(earlier) ++ physical(wide) ++ Vector.tabulate(maximum + 1)(i => f.range(token, i, 1)))
    val after = f.heads(None, ask(maximum)).last.position
    val before = f.store.read(_.head)
    val unchanged = db.rows(Staged)
    Using.resource(MongoClients.create(db.server.uri)) { client =>
      val owned = client.getDatabase(db.name)
      val profile = owned.getCollection("system.profile", classOf[BsonDocument])
      def measure[A](name: String, ceilingDocs: Long, ceilingKeys: Long, floorDocs: Long = 0L)(run: => A): A = {
        // Large $in commands occupy the capped profile quickly. Start each measured operation in a fresh profile.
        profile.drop()
        owned.runCommand(Doc("profile" -> Doc.int(2)))
        val result = try timed(name)(run) finally owned.runCommand(Doc("profile" -> Doc.int(0)))
        val all = profile.find().iterator()
        val records = try all.asScala.toVector finally all.close()
        val ours = Set(s"${db.name}.$Staged", s"${db.name}.$Layouts")
        val scans = records.filter(p => Option(p.get("ns")).exists(v => ours(v.asString().getValue)))
        def sum(field: String): Long = scans.flatMap(p => Option(p.get(field))).map(_.asNumber().longValue()).sum
        val docs = sum("docsExamined")
        val keys = sum("keysExamined")
        assert(floorDocs <= docs && docs <= ceilingDocs && keys <= ceilingKeys, s"$name examined $docs documents and $keys keys")
        val plans = scans.flatMap(p => Option(p.get("planSummary"))).map(_.asString().getValue).toSet
        if (ceilingDocs > 0) assert(docs > 0 && keys > 0 && plans.nonEmpty, s"missing execution evidence for $name")
        assert(plans.forall(plan => plan.contains("IXSCAN { _id: 1 }") || plan == "IDHACK"), s"$name plans: $plans")
        println(s"mgr $name examined docs=$docs keys=$keys plans=$plans")
        result
      }
      val heads = measure("heads at 1024 rows and 2097152 bytes including anchors", 8197, 14354, floorDocs = 8196) {
        f.heads(Some(after), ask(maximum))
      }
      assertEquals(heads.map(_.installed.source), wide.map(_._1.getString("source").getValue))
      println(s"mgr head BSON bytes reserved=$WholeBytes observedOrdinary=${WholeBytes - summary} replay=$summary")
      measure("heads with one byte too little", 7173, 12305, floorDocs = 7172) {
        refused(Capacity)(f.heads(Some(after), ask(maximum, WholeBytes - 1L)))
      }
      measure("initial probe with one byte too little for both summaries", 0, 0) {
        refused(Capacity)(f.heads(Some(after), ask(maximum, 2L * summary - 1L)))
      }
      measure("heads with one over the byte limit", 0, 0) {
        refused(Capacity)(f.heads(Some(after), ask(maximum, WholeBytes + 1L)))
      }
      measure("heads with one over the row limit", 0, 0) {
        refused(Capacity)(f.heads(Some(after), ask(maximum + 1)))
      }
      val ranges = measure("ranges at 1024 rows", 2061, 2076, floorDocs = 2060) {
        f.ranges(token, None, ask(maximum))
      }
      assertEquals(coordinates(ranges), Vector.tabulate(maximum)(_ -> 1))
      measure("ranges with one over the row limit", 0, 0) {
        refused(Capacity)(f.ranges(token, None, ask(maximum + 1)))
      }
      assertEquals(coordinates(f.ranges(token, Some(ranges.last.position), ask(maximum))), Vector(maximum -> 1))
    }
    assertEquals(f.store.read(_.head), before)
    assertEquals(db.rows(Staged), unchanged)
  }

  fixtureTest("the next reverse page cannot spend the same borrowed unit's document allowance again") { db =>
    val f = new Fixture(db)
    val token = f.install("ranges", "v1")
    val rows = StagedView.PageRows
    f.insert(Vector.tabulate(rows + 1)(i => f.range(token, i, 1)))
    def afterEleven(run: ponygirls.mongodb.ReadUnit => Unit): Unit = f.store.read { unit =>
      (1 to 11).foreach(_ => assertEquals(reader.ranges(unit, f.index, token, None, ask(rows)).size, rows))
      run(unit)
    }
    afterEleven { unit =>
      def read(): Vector[StoredRange] = reader.ranges(unit, f.index, token, None, ask(rows))
      assertEquals(timed("twelfth page admitted in one borrow")(read()).size, rows)
      timed("thirteenth page denied in one borrow")(refused(Capacity)(read()))
    }
    // Twelve full pages and a 134-row page would reserve exactly 25,000 ordinary document reads.
    // Leave room for the first binding probe's replay, even when the ordinary fixture doesn't replay it.
    def remainder(count: Int)(check: (() => Vector[StoredRange]) => Unit): Unit = afterEleven { unit =>
      assertEquals(reader.ranges(unit, f.index, token, None, ask(rows)).size, rows)
      check(() => reader.ranges(unit, f.index, token, None, ask(count)))
    }
    remainder(133)(page => assertEquals(timed("133-row remainder admitted with replay reservation")(page()).size, 133))
    remainder(134)(page => timed("134-row remainder crosses replay-inclusive document bound")(refused(Capacity)(page())))
    assertEquals(f.ranges(token, None, ask(rows)).size, rows)
  }

  fixtureTest("an expired caller deadline survives a failed statement but does not replace an earlier failure") { db =>
    val f = new Fixture(db)
    f.install("a", "v1")
    val connection = new ConnectionString(db.server.uri)
    val serverPort = connection.getHosts.get(0).split(":")(1).toInt
    Using.resource(new CutProxy(serverPort)) { proxy =>
      val uri = s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${connection.getRequiredReplicaSetName}&directConnection=true"
      val bound = 3.seconds
      val limits = ServerSuite.Limits.copy(statement = bound)
      Using.resource(MongoStore.open(MongoEndpoint(uri, db.name, None), limits, "reverse-timeout")) { store =>
        val elapsed = new AtomicLong(0L)
        def read(): Vector[Head] = {
          val clock = ReadDeadline.within(bound, () => elapsed.get())
          store.read(reader.heads(_, f.index, None, ask(1, time = clock)))
        }
        assertEquals(read().size, 1)
        proxy.onReply("aggregate")(throw new java.io.IOException("fixture lost the sizing reply"))
        assertEquals(intercept[MongoFailure](read()).kind, MongoFailure.Kind.Unavailable)
        proxy.onReply("aggregate") {
          elapsed.set(bound.toNanos + 1L)
          throw new java.io.IOException("fixture lost the sizing reply after the caller deadline")
        }
        refused(UnavailableReason.DeadlineExceeded)(read())

        val storeElapsed = new AtomicLong(0L)
        val byStoreClock = readerWithClock(() => storeElapsed.get())
        def readWithStoreDefault(): Vector[Head] = store.read(byStoreClock.heads(_, f.index, None, ask(1)))
        assertEquals(readWithStoreDefault().size, 1)
        proxy.onReply("aggregate")(throw new java.io.IOException("fixture lost the sizing reply before the store deadline"))
        timed("failed reply before the store deadline") {
          assertEquals(intercept[MongoFailure](readWithStoreDefault()).kind, MongoFailure.Kind.Unavailable)
        }
        proxy.onReply("aggregate") {
          storeElapsed.set(bound.toNanos + 1L)
          throw new java.io.IOException("fixture lost the sizing reply after the store deadline")
        }
        timed("failed reply after the store deadline") {
          refused(UnavailableReason.DeadlineExceeded)(readWithStoreDefault())
        }
      }
    }
  }

  fixtureTest("a shorter caller deadline fails the whole read with a typed timeout") { db =>
    val f = new Fixture(db)
    f.install("a", "v1")
    f.install("b", "v1")
    val time = 3.seconds
    val room = ReadDeadline.within(time, () => 0L)
    assertEquals(f.heads(None, ask(2, time = room)).size, 2)
    var observed = 0L
    val expired = ReadDeadline.within(time, () => { val at = observed; observed += 500.millis.toNanos; at })
    timed("controlled caller expiry") {
      refused(UnavailableReason.DeadlineExceeded)(f.heads(None, ask(2, time = expired)))
    }
    assert(observed > time.toNanos)
  }
}
