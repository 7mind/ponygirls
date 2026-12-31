package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import org.http4s.{Header, Method, Request, Status, Uri}
import org.http4s.implicits.*
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.clickhouse.{Collected, CollectionLimits, CollectionNotPermitted, EngineConfig, Engines, Payload, ServerSuite, StagedRow, StagedValue, Statement, Wire, WireAnswer, WireRequest, execute}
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

  private def clock(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp")
  private def stampOf(staged: String): Long = staged.takeWhile(_ != '-').toLong
  private def messagesStage(view: ponygirls.clickhouse.ReadView, id: UUID): String =
    SegRow.value(view.range(ChronicleKinds.Seg.page(id)(None, 1)).head).stages.head
  // Backdate only an unnamed stage, to exercise failure paths without waiting for production's two hours.
  private def orphan(fixture: ClickHouseFixture, table: String, stamp: Long, columns: String, values: String): String = {
    val stage = f"$stamp%013d-${UUID.randomUUID()}"
    fixture.db.command(s"INSERT INTO $table (namespace, source, stage, ordinal, $columns) VALUES ('fixture', 'orphan', '$stage', 0, $values)")
    stage
  }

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

  private def transferReservation(fixture: ClickHouseFixture): chronicle.storage.transfer.Reservation = {
    import chronicle.storage.transfer.*
    import Manifest.*
    val id = FreezeId(UUID.randomUUID())
    val instance = UUID.fromString(fixture.db.rows("SELECT toString(uuid) AS id FROM system.databases WHERE name = currentDatabase()").head.text("id"))
    val target = TargetId(instance, fixture.db.name, Backend.ClickHouse)
    val proof = Digest.hash(utf8("synthetic collection fixture"))
    val header = Manifest.Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), id.value, java.time.Instant.EPOCH, Placement.Store, proof, proof, proof, proof)
    Reservation(Frozen(FreezeRequest(id, target, Placement.Store), header), proof)
  }

  test("physical collection refuses a reserved target without moving its floor or removing its unnamed data") { ClickHouseFixture { fixture =>
    import chronicle.storage.transfer.{Refusal, TransferFailure}
    val engine = fixture.engine()
    val table = ClickHouseTransferRows.AuthorityTable
    engine.createTables(List(table)).unsafeRunSync()
    val r = transferReservation(fixture)
    engine.write(_.put(ClickHouseTransferRows.state(r, serving = false))).unsafeRunSync()
    val stamp = clock(fixture) - (CollectionLimits.production.stagingHorizon * 3).toMillis
    val abandoned = orphan(fixture, table.name, stamp, "record", "'test'")
    val before = head(fixture)
    assertEquals(intercept[TransferFailure](pass(fixture.storage(engine))).code, Refusal.NotReady)
    assertEquals(head(fixture), before)
    assertEquals(fixture.db.rows(s"SELECT stage FROM ${table.name}").map(_.text("stage")), Vector(abandoned))
  }}

  test("a serving successor collects abandoned attempts but preserves the stage named by its committed transfer row") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    fixture.storage(engine).start(declared(), _ => ())
    val table = ClickHouseTransferRows.AuthorityTable
    engine.createTables(List(table, ClickHouseTransferRows.FamilyTable)).unsafeRunSync()
    val stamp = clock(fixture) - (CollectionLimits.production.stagingHorizon * 3).toMillis
    val accepted = orphan(fixture, table.name, stamp, "record", "'kept'")
    orphan(fixture, table.name, stamp, "record", "'abandoned'")
    val r = transferReservation(fixture)
    engine.write { view =>
      import ClickHouseTransferRows.*
      view.put(ClickHouseTransferRows.state(r, serving = true))
      view.put(ponygirls.clickhouse.Row(Named, slot(chronicle.storage.transfer.Sequence(0L)), "", ponygirls.clickhouse.Columns.empty.copy(s1 = accepted)))
    }.unsafeRunSync()
    val result = pass(fixture.storage())
    assert(result.ended.isEmpty && result.unfinished.isEmpty)
    assertEquals(fixture.db.rows(s"SELECT stage FROM ${table.name}").map(_.text("stage")), Vector(accepted))
  }}

  test("a purge and its cleanup leave physical rows until eligible; collection removes every source payload but keeps the receipt and tombstone") { ClickHouseFixture { fixture =>
    import ChronicleKinds.*
    val storage = collecting(fixture)
    // Register a second dimension, as a preceding deployment could have.
    val oldDimension = config.embedding.dimensions + 1
    // A start retargets owners to a preferred profile that differs from theirs in the embedding space ONLY
    // ([[ClickHouseSpaceRetarget]]). This start registers the second dimension and must leave the owner where the
    // current deployment serves it: its profile therefore also has another annotation identity.
    val oldConfig = config.copy(embedding = config.embedding.copy(dimensions = oldDimension),
      annotation = config.annotation.copy(model = "a preceding annotation model"))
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
      val stage = messagesStage(view, id)
      def messages = view.staged(ChronicleTables.Messages, owner, id.toString, stage, 0L, 10)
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

  test("a control delete can be eligible while an unnamed stage older than one horizon still needs its second horizon") { ClickHouseFixture { fixture =>
    val storage = collecting(fixture)
    val receipt = storage.ingest(owner, revision(identity(), 0, List("m0" -> "control row to delete")))
    assert(storage.mutations.mutate(owner)(_.purge(receipt.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    val lastDelete = head(fixture)
    val orphan = storage.staging { staging =>
      val stage = staging.open(ChronicleTables.Values, owner, receipt.sessionId.toString)
      stage.insert(List(StagedRow(0L, List(StagedValue.Text("unnamed")))))
      stage.id
    }
    def rows = staged(fixture, ChronicleTables.Values.name, orphan).size
    def revisionRows = count(fixture, s"control WHERE kind = 'ch.rev' AND startsWith(key, '${receipt.sessionId}/')")
    assert(revisionRows > 0)
    assertEquals(rows, 1)

    IO.sleep(horizon + 1.second).unsafeRunSync()
    val tooEarly = pass(storage)
    assert(tooEarly.floorAfter >= lastDelete)
    assertEquals(revisionRows, 0L)
    assert(tooEarly.stageFloor <= stampOf(orphan) && stampOf(orphan) < tooEarly.stageFloor + horizon.toMillis,
      "the unnamed stage is between one and two horizons old")
    assertEquals(rows, 1)

    IO.sleep(horizon + 1.second).unsafeRunSync()
    val eligible = pass(storage)
    assert(eligible.stageFloor > stampOf(orphan))
    assertEquals(eligible.staged.get(ChronicleTables.Values.name), Some(1L))
    assertEquals(rows, 0)
  }}

  test("collection restores the job indexes to live size without changing reads, search hits or a poll's answer") { ClickHouseFixture { fixture =>
    import ChronicleKinds.*
    val storage = collecting(fixture)
    val published = storage.ingest(owner, revision(identity(), 0, List("m0" -> "copper bridge")))
    def raw = store(storage).raw(owner, published.sessionId, published.revision)
    val rawBefore = raw
    assert(rawBefore.files.nonEmpty)
    publish(store(storage), take(storage).get)
    val pending = storage.ingest(owner, revision(identity(), 0, List("m0" -> "being indexed")))
    val claim = take(storage).get
    assertEquals(claim.jobId, pending.jobId)
    val queuedOwner = "b"
    val queued = storage.ingest(queuedOwner, revision(identity(), 0, List("m0" -> "still claimable")))
    def queuedJobs = storage.statuses(queuedOwner, 0, 10, ReadBudget.unrestricted).jobs.map(job => job.id -> job.state)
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
    def answers = (storage.session(owner, published.sessionId), storage.search(owner, query, None),
      storage.search(owner, query.copy(mode = SearchMode.Semantic), Some(List(1.0, 0.0, 0.0))),
      storage.messages(owner, published.sessionId, 0, 10, None, ReadBudget.unrestricted),
      storage.statuses(owner, 0, 10, ReadBudget.unrestricted), storage.security(), storage.indexing())
    def queue = List(queued.jobId -> JobState.Queued)
    assertEquals(queuedJobs, queue)
    val before = answers
    assertEquals(before._2.total, 1)
    val (beforePoll, beforeRows) = poll()
    assertEquals(beforePoll, None)
    assertEquals(versions, keys.map(key => key -> (renewals + 2L)).toMap)

    val orphan = storage.staging { staging =>
      val stage = staging.open(ChronicleTables.Messages, owner, published.sessionId.toString)
      stage.insert(List(StagedRow(0L, List.fill(5)(StagedValue.Text("not a committed message")))))
      stage.id
    }
    assertEquals(staged(fixture, ChronicleTables.Messages.name, orphan).size, 1)
    IO.sleep(horizon * 2 + 1.second).unsafeRunSync()
    storage.reading { view =>
      val live = messagesStage(view, published.sessionId)
      def readLive = view.staged(ChronicleTables.Messages, owner, published.sessionId.toString, live, 0L, 10)
      val held = readLive
      assert(held.nonEmpty)
      val collected = pass(storage)
      assert(collected.floorAfter >= lastRenewal && collected.floorAfter <= view.head)
      assert(collected.stageFloor > stampOf(live) && collected.stageFloor > stampOf(orphan))
      assertEquals(collected.staged.get(ChronicleTables.Messages.name), Some(1L))
      assertEquals(readLive, held)
    }
    assertEquals(staged(fixture, ChronicleTables.Messages.name, orphan).size, 0)
    assertEquals(versions, keys.map(key => key -> 1L).toMap)
    assertEquals(answers, before)
    assertEquals(raw, rawBefore)
    val (afterPoll, afterRows) = poll()
    assertEquals(afterPoll, beforePoll)
    assert(afterRows > 0 && afterRows < beforeRows, s"candidate scan: $beforeRows -> $afterRows rows read")
    assertEquals(queuedJobs, queue)
    assertEquals(storage.claim(storage.knownProfiles, ClaimScope.Owner(queuedOwner), lease).map(_.jobId), Some(queued.jobId))
  }}

  private def opposing(fixture: ClickHouseFixture, gate: UnitGate)(beforeBlock: => Unit): ClickHouseStorage =
    fixture.storage(fixture.over { inner => new Wire {
      def send(request: WireRequest): WireAnswer = {
        if (ClickHouseFixture.named(request) == "block") beforeBlock
        inner.send(request)
      }
    }}, config, fixture.limits, gate)

  private val embeddings = new Embedder {
    def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
    def documents(owner: String, texts: List[String]): IO[List[List[Double]]] = IO.pure(texts.map(_ => List(1.0, 0.0, 0.0)))
  }

  test("one worker iteration retries both a claim and a publication that lose their slots to collection") { ClickHouseFixture { fixture =>
    val collector = started(fixture)
    val gate = new UnitGate
    val armed = new AtomicBoolean(false)
    val claimEntries = new AtomicInteger(0)
    val switchEntries = new AtomicInteger(0)
    val conflicts = new AtomicInteger(0)
    gate.inside = name => {
      if (name == Units.Claim && claimEntries.getAndIncrement() == 0) armed.set(true)
      if (name == Units.PublishSwitch && switchEntries.getAndIncrement() == 0) armed.set(true)
    }
    val writer = opposing(fixture, gate) {
      if (armed.compareAndSet(true, false)) { pass(collector); conflicts.incrementAndGet(); () }
    }
    val receipt = collector.ingest(owner, revision(identity(), 0, List("m0" -> "copper bridge")))
    val annotations = new AtomicInteger(0)
    val annotator = new ScriptedAnnotator {
      def annotate(owner: String, window: ProblemPassages.Window, previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        annotations.incrementAndGet()
        ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), window.terminal, previous.nonEmpty, "synthetic goal", Nil)))
      }
    }
    val logs = new Lines
    val worker = ModelFixtures.worker(writer, annotator, embeddings, config, logs.logger)
    assert(worker.once.unsafeRunSync())
    val lines = logs.entries.map(_._2)
    assertEquals(lines.filter(_.startsWith("job claim repeated")), List("job claim repeated repeat=1 code=conflict-with-writer"))
    val retried = lines.filter(_.startsWith("job unit repeated"))
    assertEquals(retried.size, 1)
    assert(retried.head.contains(s"jobId=${receipt.jobId}") && retried.head.endsWith("unit=publishProblems repeat=1 code=conflict-with-writer"))
    assertEquals((claimEntries.get(), switchEntries.get(), conflicts.get(), annotations.get()), (2, 2, 2, 1))
    val job = store(writer).job(receipt.jobId)
    assertEquals((job.state, job.attempts), (JobState.Complete, 1))
    assert(writer.session(owner, receipt.sessionId).view.generationId.nonEmpty)
  }}

  test("one HTTP ingest request retries its refused ClickHouse unit after collection took its slot") { ClickHouseFixture { fixture =>
    val collector = started(fixture)
    val armed = new AtomicBoolean(false)
    val blocks = new AtomicInteger(0)
    val writer = opposing(fixture, new UnitGate) {
      blocks.incrementAndGet()
      if (armed.compareAndSet(true, false)) pass(collector)
    }
    val now = Clock.systemUTC()
    val auth = Auth.over(writer.accounts, writer.mutations, config, new JobBudget(JobLimits.production, now), now)
    val (_, cookie) = Fixtures.signIn(auth, LoginRequest(owner, "synthetic"))
    val token = auth.mutate(auth.browser(cookie), ClientEnvelope(UUID.randomUUID(), Operation.MintToken("collection retry", List(Scope.Ingest))))
      .asInstanceOf[Result.Token].result.secret.get
    // Only the ingest and account ports are exercised; the unwired auxiliary routes use the in-memory fixture.
    val unused = new MemoryStore(config)
    val raw = unused.raws(RawStream.Policy.production.epochWindowBytes)
    val activity = new ClickHouseActivity(writer, unused.catalog, ActivityClaimOrderView.of(config), now)
    val hints = new CorpusExpressionHintIndex(new ClickHouseExpressionHints(writer, activity, now))
    val app = TestApplication(writer, raw, writer, embeddings, auth, writer, TestCollectorProgress(unused.collectors, now),
      unused.archiveIndex, activity, hints, ModelFixtures.usage(config))
    val protocol = new VersionedWire
    val wire = new McpTestWire(protocol)
    val record = new OperationRecord(quiet, cats.effect.Clock[IO])
    val request = revision(identity(), 0, List("m0" -> "arrives beside a collection pass"))
    val post = Request[IO](Method.POST, Uri.unsafeFromString("/api/ingest")).withEntity(ponygirls.wire.Ueba.encode(IngestRequest.codecUeba, request))
      .putHeaders(chronicle.UebaClient.accept,chronicle.UebaClient.content,Header.Raw(CIString("Authorization"), s"Bearer $token"))
    val before = blocks.get()
    val receipt = (for {
      tools <- Resource.eval(McpTestFixtures.ordinaryTools)
      model <- Resource.eval(McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("unused by ingest"))))
      runs <- McpTestRuns.resource(tools, model, writer.authorization(auth), new SystemMcpRunClock(now, cats.effect.Clock[IO]), wire, IO(UUID.randomUUID()))
      controls <- BrowserControlAdmission.resource
      snapshots <- SnapshotAdmission.resource(quiet, SnapshotAdmission.ingestWait)
      http = new Http(config, auth, app, writer, new Mcp(app, record), quiet, Http.WebRoot(None), protocol, TestApplication.browser(app, runs, wire), controls,
        Http.SocketLiveness.production, snapshots, unused.uploads(config, UploadPolicy.production), new RawStream(raw, auth, quiet, RawStream.Policy.production), record,
        ModelFixtures.noModels)
      plane <- http.accountPlane
      ws <- Resource.eval(WebSocketBuilder2[IO])
    } yield http.routes(ws, plane).orNotFound).use { routes =>
      IO(armed.set(true)) *> routes(post).flatMap { response =>
        assertEquals(response.status, Status.Ok)
        response.body.compile.to(Array).map(chronicle.UebaClient.decode(IngestReceipt.codecUeba,_))
      }
    }.unsafeRunSync()
    assert(!armed.get())
    assertEquals(blocks.get() - before, 2, "one refused block and the HTTP route's repeat")
    assertEquals((receipt.revision, writer.session(owner, receipt.sessionId).view.revision), (1, 1))
    assertEquals(writer.statuses(owner, 0, 10, ReadBudget.unrestricted).jobs.map(_.id), List(receipt.jobId))
  }}

  test("exhausting floor attempts reuses the recorded floor and still collects at it") { ClickHouseFixture { fixture =>
    val steady = collecting(fixture)
    IO.sleep(horizon + 1.second).unsafeRunSync()
    val recorded = pass(steady)
    assert(recorded.floorAfter > 0)
    val unclaimed = orphan(fixture, "ch_values", recorded.stageFloor - 1L, "value", "'old unnamed value'")
    val limit = CollectionLimits.production.floorAttempts
    val writes = new AtomicInteger(0)
    val collector = fixture.storage(fixture.over(inner => new Wire {
      def send(request: WireRequest): WireAnswer = {
        if (ClickHouseFixture.named(request) == "block" && writes.get() < limit) {
          val key = writes.incrementAndGet().toString
          steady.writing(_.put(Engines.row("fixture.floor", key, "take the next slot")))
        }
        inner.send(request)
      }
    }, shortUnits))
    val logs = new Lines
    val before = head(fixture)
    val result = collector.collect(logs.logger).unsafeRunSync()
    assertEquals(writes.get(), limit)
    assertEquals((result.floorBefore, result.floorAfter, result.stageFloor, result.floorConflicts),
      (recorded.floorAfter, recorded.floorAfter, recorded.stageFloor, limit))
    assertEquals(head(fixture), before + limit)
    assertEquals(result.staged.get("ch_values"), Some(1L))
    assertEquals(staged(fixture, "ch_values", unclaimed).size, 0)
    assertEquals(logs.entries, List(Log.Level.Info -> s"ClickHouse collection: ${result.line}"))
    assertEquals(pass(collector).floorConflicts, 0)
    assertEquals(head(fixture), before + limit + 1L)
  }}

  test("an ended mutation skips its table, reports a warning and leaves subsequent tables collectible") { ClickHouseFixture { fixture =>
    val storage = collecting(fixture)
    val old = clock(fixture) - (horizon * 3).toMillis
    val messages = orphan(fixture, "ch_messages", old, "message_id, value, fold, cost, size", "'m', 'uncommitted', '', '0', '0'")
    val values = orphan(fixture, "ch_values", old, "value", "'after messages'")
    val attempt = Statement("ALTER TABLE ch_messages DELETE WHERE ordinal = 0 AND throwIf(value = 'uncommitted', 'synthetic mutation failure') = 0", Nil,
      List("mutations_sync" -> "0"), Payload.Alone)
    ServerSuite.done(fixture.db.direct.execute(attempt))
    val failing = "system.mutations WHERE database = currentDatabase() AND table = 'ch_messages' AND NOT is_done AND latest_fail_reason != ''"
    (IO.blocking(count(fixture, failing)).flatMap(n => (if (n == 0L) IO.sleep(100.millis) else IO.unit).as(n))).iterateUntil(_ > 0L).timeout(20.seconds).unsafeRunSync()
    val logs = new Lines
    val partial = storage.collect(logs.logger).unsafeRunSync()
    assertEquals(partial.ended, List(Collected.Ended("ch_messages", Some(395))))
    assertEquals(partial.unfinished, Nil)
    assertEquals(count(fixture, failing), 0L)
    assertEquals(staged(fixture, "ch_messages", messages).size, 1, "no more deletes of this table in this pass")
    assertEquals(staged(fixture, "ch_values", values).size, 0)
    assertEquals(logs.entries, List(Log.Level.Warn -> s"ClickHouse collection incomplete: ${partial.line}"))
    val next = pass(storage)
    assertEquals((next.ended, next.staged.get("ch_messages")), (Nil, Some(1L)))
    assertEquals(staged(fixture, "ch_messages", messages).size, 0)
  }}

  test("a failed removal statement stops the pass, logs only its class, and the next pass resumes") { ClickHouseFixture { fixture =>
    val failOnce = new AtomicBoolean(true)
    val storage = started(fixture, fixture.over { inner => new Wire {
      def send(request: WireRequest): WireAnswer =
        if (ClickHouseFixture.text(request).startsWith("ALTER TABLE ch_messages DELETE") && failOnce.compareAndSet(true, false)) {
          val queryId = request.query.toMap.get("query_id")
          WireAnswer(500, Some("241"), None, queryId, "private server diagnostic".getBytes(UTF_8))
        } else inner.send(request)
    }})
    val old = clock(fixture) - (CollectionLimits.production.stagingHorizon * 3).toMillis
    val messages = orphan(fixture, "ch_messages", old, "message_id, value, fold, cost, size", "'m', 'uncommitted', '', '0', '0'")
    val values = orphan(fixture, "ch_values", old, "value", "'later table'")
    val logs = new Lines
    assertEquals(failure(storage.collect(logs.logger).unsafeRunSync())._1, Some(StorageFailureClass.Unavailable))
    assert(!failOnce.get())
    assertEquals(logs.entries, List(Log.Level.Error -> "ClickHouse collection failed: class=Unavailable"))
    assertEquals(staged(fixture, "ch_messages", messages).size, 1)
    assertEquals(staged(fixture, "ch_values", values).size, 1, "the later table was not reached")
    assertEquals(pass(storage).staged.filter(_._2 > 0L), Map("ch_messages" -> 1L, "ch_values" -> 1L))
    assertEquals(staged(fixture, "ch_messages", messages).size, 0)
    assertEquals(staged(fixture, "ch_values", values).size, 0)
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

  test("collection removes eligible rows from a vector table created without registering its space, not from a noncanonical lookalike") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val width = config.embedding.dimensions + 1
    val table = ChronicleTables.vectors(width)
    val lookalike = table.copy(name = table.name.stripSuffix(width.toString) + s"0$width")
    fixture.db.command(table.create)
    fixture.db.command(lookalike.create)
    val stamp = clock(fixture) - (CollectionLimits.production.stagingHorizon * 3).toMillis
    val vector = s"arrayWithConstant($width, toFloat32(1))"
    val eligible = orphan(fixture, table.name, stamp, "embedding", vector)
    val unrelated = orphan(fixture, lookalike.name, stamp, "embedding", vector)
    def rows = staged(fixture, table.name, eligible).size
    def unrelatedRows = staged(fixture, lookalike.name, unrelated).size
    assertEquals((rows, unrelatedRows), (1, 1))

    val collected = pass(storage)
    assert(collected.stageFloor > stampOf(eligible))
    assertEquals(rows, 0)
    assertEquals(unrelatedRows, 1)
  }}

  test("a missing delete grant on an unregistered vector table refuses collection before a floor write or delete submission") { ClickHouseFixture { fixture =>
    import ponygirls.clickhouse.{HttpWire, RecordingWire}
    started(fixture)
    val db = fixture.db
    val user = "collection_test_" + UUID.randomUUID().toString.replace("-", "")
    val width = config.embedding.dimensions + 1
    val table = ChronicleTables.vectors(width)
    db.command(s"CREATE USER $user IDENTIFIED WITH no_password")
    try {
      db.command(s"GRANT SELECT, INSERT, CREATE TABLE ON ${db.name}.*, TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO $user")
      val engineConfig = Engines.config(db, Engines.Units)
      val wire = HttpWire(engineConfig.endpoint.copy(user = user, passwordFile = None), engineConfig.connectTimeout, engineConfig.maxAnswerBytes)
      try {
        val recorded = new RecordingWire(wire)
        val engine = fixture.over(_ => recorded)
        // The service's ordinary role creates and verifies the table before any collection grants are supplied.
        engine.createTables(List(table)).unsafeRunSync()
        val registered = ChronicleTables.all(List(config.embedding.dimensions)).map(_.name)
        val grants = ("control" :: registered).map(name => s"ALTER DELETE ON ${db.name}.$name") :+ "SELECT ON system.mutations"
        db.command(s"GRANT ${grants.mkString(", ")} TO $user")
        val stamp = clock(fixture) - (CollectionLimits.production.stagingHorizon * 3).toMillis
        val sentinel = orphan(fixture, table.name, stamp, "embedding", s"arrayWithConstant($width, toFloat32(1))")
        def rows = staged(fixture, table.name, sentinel).size
        assertEquals(rows, 1)
        val before = head(fixture)
        val sent = recorded.requests.size

        val denied = intercept[CollectionNotPermitted](pass(fixture.storage(engine)))
        assertEquals(denied.missing, List(s"ALTER DELETE ON ${db.name}.${table.name}"))
        assertEquals(head(fixture), before)
        assertEquals(rows, 1)
        assert(!recorded.requests.drop(sent).exists(request => ClickHouseFixture.text(request).startsWith("ALTER TABLE ")))
      } finally wire.close()
    } finally db.command(s"DROP USER $user")
  }}
}
