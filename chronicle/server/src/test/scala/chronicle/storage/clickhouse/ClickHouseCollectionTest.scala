package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{Collected, CollectionLimits, CollectionNotPermitted, EngineConfig, Engines, Payload, ServerSuite, StagedRow, StagedValue, Statement, Wire, WireRequest, execute}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

final class ClickHouseCollectionTest extends munit.FunSuite with SessionReadsFixtures with ClickHouseContentFixtures {
  protected def adapter: StoreAdapter = ClickHouseAdapter
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val horizon = 16.seconds
  private val shortUnits = Engines.Units.copy(duration = horizon / 2)
  private val owner = "a"
  private val lease = 300
  private val quiet = logstage.IzLogger(Log.Level.Info, Nil)

  private final class Lines extends LogSink {
    private val lines = new ConcurrentLinkedQueue[(Log.Level, String)]
    val logger = logstage.IzLogger(Log.Level.Info, List(this))
    def flush(entry: Log.Entry): Unit = {
      val text = entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)), "", "").map(_ + _).mkString
      lines.add(entry.context.dynamic.level -> text)
      ()
    }
    def entries: List[(Log.Level, String)] = lines.iterator().asScala.toList
  }
  private def shortened(base: EngineConfig): EngineConfig = base.copy(units = shortUnits,
    collection = base.collection.copy(horizon = horizon, stagingHorizon = horizon, buckets = 1))
  private def collecting(fixture: ClickHouseFixture): ClickHouseStorage = {
    val (engine, limits) = fixture.configured(shortened)
    val storage = fixture.storage(engine, config, limits)
    storage.start(declared(), _ => ())
    storage
  }
  private def pass(storage: ClickHouseStorage): Collected = storage.collect(quiet).unsafeRunSync()
  private def take(storage: ClickHouseStorage): Option[Claim] = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), lease)
  private def head(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT max(seq) AS head FROM control").head.whole("head")
  private def physical(fixture: ClickHouseFixture): Map[(String, String), Long] =
    fixture.db.rows("SELECT kind, key, count() AS versions FROM control WHERE startsWith(kind, 'ch.') GROUP BY kind, key")
      .map(row => (row.text("kind") -> row.text("key")) -> row.whole("versions")).toMap

  test("production retains control for ten minutes and unnamed stages for two hours, with collection every ten maintenance ticks") {
    assertEquals(CollectionLimits.production.horizon, 10.minutes)
    assertEquals(CollectionLimits.production.stagingHorizon, 1.hour)
    assertEquals(ClickHouseStorage.collectionInterval, EpochMaintenance.interval * 10)
    assertEquals(ClickHouseStorage.collectionInterval, CollectionLimits.production.horizon)
  }

  test("the owned user's grants permit physical collection") { ClickHouseFixture { fixture =>
    val check = Statement(s"CHECK GRANT ALTER DELETE ON ${fixture.db.name}.*, SELECT ON system.mutations", Nil,
      List("default_format" -> "JSONEachRow"), Payload.Alone)
    assertEquals(ServerSuite.done(fixture.db.direct.execute(check)).map(_.whole("result")), Vector(1L))
  }}

  test("a purge and its cleanup leave physical rows until eligible; collection removes every source payload but keeps the receipt and tombstone") { ClickHouseFixture { fixture =>
    import ChronicleKinds.*
    val storage = collecting(fixture)
    // Register a second dimension, as a preceding deployment could have.
    val oldDimension = config.embedding.dimensions + 1
    val oldConfig = config.copy(embedding = config.embedding.copy(dimensions = oldDimension))
    val (oldEngine, oldLimits) = fixture.configured(shortened)
    val old = fixture.storage(oldEngine, oldConfig, oldLimits)
    old.start(declared(oldConfig), _ => ())
    val baseline = physical(fixture).keySet
    val request = revision(identity(), 0, List("m0" -> "copper bridge", "m1" -> "copper elsewhere"))
    val receipt = storage.ingest(owner, request)
    val id = receipt.sessionId
    val claimed = take(storage).get
    val checkpoint = IndexCheckpoints.key(claimed, IndexingStage.Annotation, 0, 0, "collection-case", Json.obj())
    storage.checkpoint(claimed, checkpoint, Json.fromString("accepted"))
    val pieces = Fragments.split(claimed.messages.decoded.take(1)).map(chunk => IndexedChunk(chunk.copy(sessionId = id), List(1.0, 0.0, 0.0)))
    assert(storage.publish(claimed, pieces)) // the other message contributes Context spans

    // A stage that a writer of the older configuration never named.
    val oldVectors = ChronicleTables.vectors(oldDimension)
    old.staging(_.open(oldVectors, owner, id.toString).insert(List(StagedRow(0L,
      List(StagedValue.Vector(Vector.tabulate(oldDimension)(i => if (i == 0) 1.0f else 0.0f)))))))

    val tables = ChronicleTables.all(List(config.embedding.dimensions, oldDimension))
    def stagedCounts = tables.map(table => table.name -> count(fixture, s"${table.name} WHERE namespace = '$owner' AND source = '$id'")).toMap
    val original = stagedCounts
    original.foreach((table, rows) => assert(rows > 0, s"fixture staged no rows in $table"))
    val retiredContent = physical(fixture).keySet -- baseline

    // The slot and stage floors leave a snapshot admitted before the purge readable, including its staged messages.
    storage.reading { view =>
      val key = Src.key(id)
      val row = view.get(Src.name, key)
      assert(row.nonEmpty)
      val segment = SegRow.value(view.range(Seg.page(id)(None, 1)).head)
      def messages = view.staged(ChronicleTables.Messages, owner, id.toString, segment.stages.head, 0L, 10)
      val before = messages
      assert(before.nonEmpty)
      assert(storage.mutations.mutate(owner)(_.purge(id)))
      val collected = pass(storage)
      assert(collected.floorAfter <= view.head)
      assertEquals(view.get(Src.name, key), row)
      assertEquals(messages, before)
    }
    storage.maintenance.deletePurged.unsafeRunSync()
    val lastDelete = head(fixture)
    val erased = retiredContent + (PurgeQ.name -> PurgeQ.key(id))
    val retained = erased.filter((kind, _) => kind == Source.name || kind == Receipt.name) + (Tombstone.name -> Tombstone.key(id))
    def purgedVersions = physical(fixture).filter((key, _) => erased(key) || retained(key))
    assert((erased -- retained).forall(purgedVersions.contains))
    assertEquals(stagedCounts, original)
    assert(pass(storage).floorAfter < lastDelete, "the cleanup's last delete is still above the slot floor")
    assert(purgedVersions.contains(PurgeQ.name -> PurgeQ.key(id)))
    assertEquals(stagedCounts, original)

    IO.sleep(horizon * 2 + 1.second).unsafeRunSync()
    val logs = new Lines
    val collected = storage.collect(logs.logger).unsafeRunSync()
    assert(collected.floorAfter >= lastDelete)
    assertEquals(collected.staged.filter(_._2 != 0L), original)
    assertEquals(stagedCounts, original.map((table, _) => table -> 0L))
    assertEquals(purgedVersions, retained.map(key => key -> 1L).toMap)
    assertEquals(storage.ingest(owner, request), receipt)
    assertEquals(logs.entries, List(Log.Level.Info -> s"ClickHouse collection: ${collected.line}"))
  }}

  test("collection restores the job indexes to live size without changing reads, search hits or a poll's answer") { ClickHouseFixture { fixture =>
    import ChronicleKinds.*
    val storage = collecting(fixture)
    val published = storage.ingest(owner, revision(identity(), 0, List("m0" -> "copper bridge")))
    publish(store(storage), take(storage).get)
    val pending = storage.ingest(owner, revision(identity(), 0, List("m0" -> "being indexed")))
    val claim = take(storage).get
    assertEquals(claim.jobId, pending.jobId)
    val renewals = 8
    // Vary the lease so each renewal rewrites the row even if it reads the same server millisecond.
    (1 to renewals).foreach(i => assert(storage.renew(claim, lease + i)))
    val lastRenewal = head(fixture)
    val keys = Set(Job.name -> Job.key(claim.jobId), JobQ.name -> JobQ.key(claim.jobId),
      JobBy.name -> JobBy.key(owner, claim.jobId), JobSrc.name -> JobSrc.key(pending.sessionId, claim.jobId))
    def versions = physical(fixture).filter((key, _) => keys(key))

    var wire = Option.empty[CostedWire]
    val monitor = fixture.storage(fixture.over(inner => { val costed = new CostedWire(inner); wire = Some(costed); costed }, shortUnits))
    val measured = wire.get.sent
    def poll(): (Option[UUID], Long) = {
      measured.clear()
      val answer = take(monitor).map(_.jobId)
      val scans = measured.asScala.collect { case ("statement: candidates", rows, _) => rows }.toVector
      assertEquals(scans.size, 1)
      answer -> scans.head
    }
    val query = SearchQuery("copper", SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0)
    def answers = (storage.session(owner, published.sessionId), storage.search(owner, query, None), storage.statuses(owner, 0, 10, ReadBudget.unrestricted),
      storage.security(), storage.indexing())
    val before = answers
    assertEquals(before._2.total, 1)
    val (beforePoll, beforeRows) = poll()
    assertEquals(beforePoll, None)
    assertEquals(versions, keys.map(key => key -> (renewals + 2L)).toMap)

    IO.sleep(horizon + 1.second).unsafeRunSync()
    assert(pass(storage).floorAfter >= lastRenewal)
    assertEquals(versions, keys.map(key => key -> 1L).toMap)
    assertEquals(answers, before)
    val (afterPoll, afterRows) = poll()
    assertEquals(afterPoll, beforePoll)
    assert(afterRows > 0 && afterRows < beforeRows, s"candidate scan: $beforeRows -> $afterRows rows read")
  }}

  test("a writer who loses its slot to the floor unit receives the refusal handled by workers and ingest requests") { ClickHouseFixture { fixture =>
    val collector = started(fixture)
    val gate = new UnitGate
    val armed = new AtomicBoolean(false)
    val writer = fixture.storage(fixture.over { inner => new Wire {
      def send(request: WireRequest) = {
        if (ClickHouseFixture.named(request) == "block" && armed.compareAndSet(true, false)) pass(collector)
        inner.send(request)
      }
    }}, config, fixture.limits, gate)
    def refused(action: => Any): Unit = {
      val error = raised(action)
      assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.ConflictWithWriter))
      assert(StoreUnits.refused(error))
      assert(Worker.repeatedClasses(StorageFailureClass.ConflictWithWriter))
      assert(!armed.get(), "the floor's unit did not compete with the writer")
    }
    val receipt = collector.ingest(owner, revision(identity(), 0, List("m0" -> "copper bridge")))
    armed.set(true)
    refused(take(writer))
    val claim = take(writer).get
    assertEquals(claim.jobId, receipt.jobId)

    val rows = ProblemsPublication.rows(TestPublications.from(claim, Nil))
    gate.inside = name => if (name == Units.PublishSwitch) armed.set(true)
    refused(writer.publishProblems(claim, rows))
    gate.inside = _ => ()
    assertEquals(writer.session(owner, claim.sessionId).view.generationId, None)
    assert(writer.publishProblems(claim, rows))

    val request = revision(identity(), 0, List("m0" -> "arrives beside a collection pass"))
    armed.set(true)
    refused(writer.ingest(owner, request))
    val ingested = writer.ingest(owner, request)
    assertEquals(ingested.revision, 1)
    assertEquals(writer.ingest(owner, request), ingested)
  }}

  test("missing grants are named together, without data or any floor write") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val id = storage.ingest(owner, revision(identity(), 0, List("m0" -> "private message"))).sessionId
    val db = fixture.db
    val user = "collection_test_" + UUID.randomUUID().toString.replace("-", "")
    db.command(s"CREATE USER $user IDENTIFIED WITH no_password")
    try {
      db.command(s"GRANT SELECT ON ${db.name}.* TO $user")
      val (engine, limits) = fixture.configured(base => base.copy(endpoint = base.endpoint.copy(user = user, passwordFile = None)))
      val restricted = fixture.storage(engine, config, limits)
      val before = head(fixture)
      val logs = new Lines
      val denied = intercept[CollectionNotPermitted](restricted.collect(logs.logger).unsafeRunSync())
      val expected = ("control" :: ChronicleTables.all(List(config.embedding.dimensions)).map(_.name)).map(table => s"ALTER DELETE ON ${db.name}.$table") :+
        "SELECT ON system.mutations"
      assertEquals(denied.missing, expected)
      assertEquals(logs.entries, List(Log.Level.Error -> s"ClickHouse collection failed: class=CollectionNotPermitted missing=${expected.mkString(", ")}"))
      assertEquals(head(fixture), before)
      assertEquals(storage.session(owner, id).view.generationId, None)
    } finally db.command(s"DROP USER $user")
  }}

  test("the first pass on a registered writer after restart is logged as unavailable and the next pass runs") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val before = head(fixture)
    val logs = new Lines
    fixture.db.server.kill()
    fixture.db.server.start()
    assertEquals(failure(storage.collect(logs.logger).unsafeRunSync())._1, Some(StorageFailureClass.Unavailable))
    assertEquals(head(fixture), before)
    assertEquals(logs.entries, List(Log.Level.Error -> "ClickHouse collection failed: class=Unavailable"))
    assertEquals(pass(storage).head, before)
    assertEquals(head(fixture), before + 1L)
  }}
}
