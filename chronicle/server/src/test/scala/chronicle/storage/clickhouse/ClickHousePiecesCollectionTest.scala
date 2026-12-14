package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import chronicle.PiecesPreparationJournal.{Key, Receipt}
import chronicle.api.{ClientEnvelope, MutationReceipt, Operation, Result, SourceIdentity}
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock, Instant, ZoneOffset}
import java.util.UUID
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RecordingWire, Wire as NativeWire, WireAnswer, WireRequest, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.jdk.CollectionConverters.*

final class ClickHousePiecesCollectionTest extends munit.FunSuite with ClickHouseContentFixtures {
  // A limit of this new ClickHouse suite (owner decisions Q600 and Q604): its case "one turn per namespace follows
  // queue order; ..." completed in 25.541 s at a host load of 34.9 and, in an earlier run, in 28.88 s at 41.0, within
  // a tenth of the 30 seconds it had. About three times the largest: 90 seconds. Set by the coordinator, not by the unit.
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(90, java.util.concurrent.TimeUnit.SECONDS)
  private val settings = PiecesCarryFixture.config
  private val catalog = IndexProfileCatalog.current(settings)
  private val owner = "a"
  private val wall = Clock.systemUTC()
  private val quiet = logstage.IzLogger(Log.Level.Info, Nil)
  private val idle = CollectionBacklog(0L, None, None)
  private val one = 1
  private val piecesStep = ClickHousePiecesCollection.stepName(Pieces)
  private val headsStep = ClickHousePiecesCollection.stepName(Heads)
  private val piecesReplay = ClickHousePiecesCollection.replayName(Pieces)
  private val queueKind = "retrieval.stage-queue"
  private val stageKind = "retrieval.stage-attempt"
  private val pairKind = "retrieval.stage-pair-page"
  private val rangeKind = "retrieval.stage-range"
  private val pieceIdKind = "retrieval.stage-piece-id"

  private final class Seam extends UnitSeam {
    @volatile var before: String => Unit = _ => ()
    @volatile var afterWork: (String, WriteView) => Unit = (_, _) => ()
    @volatile var committed: String => Unit = _ => ()
    def unit[A](name: String, work: WriteView => A): WriteView => A = {
      before(name)
      view => { val answer = work(view); afterWork(name, view); answer }
    }
    def left(name: String): Unit = committed(name)
  }
  private final class Report extends LogSink {
    private val lines = new ConcurrentLinkedQueue[String]
    val logger = logstage.IzLogger(Log.Level.Info, List(this))
    def flush(entry: Log.Entry): Unit = {
      val text = entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)), "", "").map(_ + _).mkString
      lines.add(text)
      ()
    }
    def size: Int = lines.size()
    def fields(namespace: Namespace): Map[String, String] = lines.iterator().asScala.flatMap(_.split("; ")).find(_.contains(namespace.label))
      .iterator.flatMap(_.split(" ")).filter(_.contains("=")).map { word =>
        val index = word.indexOf('=')
        word.take(index) -> word.drop(index + 1)
      }.toMap
  }
  private final case class Queue(cursor: Long, backlog: CollectionBacklog)
  private final case class Task(key: String, next: String, phase: Long, targetKind: String, target: String, origin: Instant)
  private final case class Publication(key: Key, pin: ManifestPin, receipt: Receipt)
  private final case class Image(pieces: ManifestHead, heads: ManifestHead, payload: Vector[ManifestPiece], receipt: Receipt)

  private def open(engine: ClickHouseEngine, limits: StorageLimits, seam: UnitSeam): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(engine, settings, catalog, global, limits, seam, None, () => ())

  private final class World(val fixture: ClickHouseFixture, engine: ClickHouseEngine) {
    val seam = new Seam
    val archive = open(engine, fixture.limits, seam)
    archive.start(declared(settings), _ => ())
    val index = archive.searchUnits.get
    engine.createTables(index.tables).unsafeRunSync()
    archive.writing(index.initialize)
    val lane = new ClickHousePiecesCollection(archive)
    def reopen(): ClickHouseStorage = open(fixture.engine(), fixture.limits, UnitSeam.none)
    def physicalRows: Long = index.tables.map(table => count(fixture, table.name)).sum

    def claim(source: SourceIdentity, expected: Int, size: Int): Claim = {
      val id = archive.ingest(owner, PublicationFixtures.request(PublicationFixtures.dense(size), Some(source), expected)).sessionId
      val claim = archive.claim(archive.knownProfiles, ClaimScope.Owner(owner), Worker.Leases.production.lease.toSeconds.toInt).get
      assertEquals(claim.sessionId, id)
      claim
    }
    def publish(claim: Claim, rows: ProblemRows): Publication = {
      assert(archive.publishWithPieces(claim, rows))
      val key = Key(claim.sessionId, source(archive, claim.sessionId).published.get.generation)
      index.readSnapshot { (view, _, pieces, heads) =>
        val id = claim.sessionId.toString
        val pin = pieces.manifestHead(id).get.pin
        val receipt = ClickHousePiecesJournal.read(view).latest(key).flatMap(_.receipt).get
        assertEquals(receipt, Receipt.Installed(pin))
        assert(heads.manifestHead(id).nonEmpty)
        Publication(key, pin, receipt)
      }
    }
    def fresh(size: Int): Publication = {
      val c = claim(identity(), 0, size)
      publish(c, new SyntheticRows(c, 1, size, settings.embedding.dimensions))
    }
    def purge(id: UUID): (ClientEnvelope, Result) = {
      val request = ClientEnvelope(UUID.randomUUID(), Operation.Purge(id))
      val auth = Auth.over(archive.accounts, archive.mutations, settings, new JobBudget(JobLimits.production, wall), wall)
      val expected = Result.Mutation(MutationReceipt(request.requestId, "Purge", Some(id)))
      assertEquals(auth.mutate(Identity(chronicle.api.UserInfo(owner, owner, List(chronicle.api.Scope.Read)), true, ""), request), expected)
      request -> expected
    }
    def runOne(logger: logstage.IzLogger = quiet, clock: Clock = wall): Unit = lane.run(one, logger, clock).unsafeRunSync()

    /** Reach a single pending stage task without changing the heads queue. The seek uses only its own namespace. */
    def beforeRangeDeletion(): Task = {
      val busy = ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.ConflictWithWriter, None)
      seam.before = name => if (name == headsStep) throw busy
      try {
        val found = Iterator.continually(task(fixture, Pieces)).take(20).find { pending =>
          val ready = pending.exists(_.targetKind == stageKind)
          if (!ready) runOne()
          ready
        }.flatten
        found.getOrElse(fail("no stage task after the detach"))
      } finally seam.before = _ => ()
    }
  }

  private def queues(storage: ClickHouseStorage): (Queue, Queue) = storage.searchUnits.get.readSnapshot { (_, _, pieces, heads) =>
    def q(u: RetrievalReads) = Queue(u.collectionCheckpoint, u.collectionBacklog)
    q(pieces) -> q(heads)
  }
  private def image(storage: ClickHouseStorage, published: Publication, size: Int): Image = storage.searchUnits.get.readSnapshot { (view, _, pieces, heads) =>
    val id = published.key.session.toString
    Image(pieces.manifestHead(id).get, heads.manifestHead(id).get, pieces.manifestPieces(id, published.pin, 0, size),
      ClickHousePiecesJournal.read(view).latest(published.key).flatMap(_.receipt).get)
  }
  private def hidden(storage: ClickHouseStorage, published: Publication): Unit = {
    val session = published.key.session
    assertEquals(intercept[DomainError](storage.session(owner, session)).code, "not-found")
    storage.searchUnits.get.readSnapshot { (view, _, pieces, heads) =>
      assertEquals(pieces.manifestHead(session.toString) -> heads.manifestHead(session.toString), None -> None)
      assertEquals(ClickHousePiecesJournal.read(view).latest(published.key).flatMap(_.receipt), Some(published.receipt))
    }
  }
  private def encodedKey(text: String): String = java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(text.getBytes(UTF_8))

  private def tasks(fixture: ClickHouseFixture, namespace: Namespace): Vector[Task] =
    fixture.db.rows(s"SELECT key, argMax(body, seq) AS next, argMax(n1, seq) AS phase, argMax(s1, seq) AS target_kind, " +
      s"argMax(s2, seq) AS target, toUnixTimestamp64Micro(argMax(t1, seq)) AS origin FROM control WHERE kind = '$queueKind' " +
      s"AND startsWith(key, '${encodedKey(namespace.label)}/') GROUP BY key HAVING argMax(deleted, seq) = 0 ORDER BY key")
      .map(r => Task(r.text("key"), r.text("next"), r.whole("phase"), r.text("target_kind"), r.text("target"), Instant.ofEpochMilli(r.whole("origin") / 1000L)))

  private def task(fixture: ClickHouseFixture, namespace: Namespace): Option[Task] = tasks(fixture, namespace).headOption

  private def liveKeys(fixture: ClickHouseFixture, kind: String, prefix: String): Vector[String] = {
    // The test only passes a key read from a real queue row (namespace/encoded ids/ordinal), never general text.
    require(prefix.forall(c => c.isLetterOrDigit || "/-_.".contains(c)))
    fixture.db.rows(s"SELECT key FROM control WHERE kind = '$kind' AND startsWith(key, '$prefix') GROUP BY key " +
      "HAVING argMax(deleted, seq) = 0 ORDER BY key").map(_.text("key"))
  }
  private def origins(fixture: ClickHouseFixture, pin: ManifestPin): Set[(String, String)] = {
    val encoded = encodedKey(pin.id)
    fixture.db.rows(s"SELECT argMax(s1, seq) AS chunks, argMax(s2, seq) AS vectors FROM control WHERE kind = '$rangeKind' " +
      s"AND splitByChar('/', key)[-2] = '$encoded' GROUP BY key HAVING argMax(deleted, seq) = 0")
      .map(row => row.text("chunks") -> row.text("vectors")).toSet
  }

  private def owned(name: String)(run: ClickHouseFixture => Unit): Unit = {
    val first = load
    val from = System.nanoTime()
    try ClickHouseFixture(run) finally println(s"ClickHouse pieces collection $name: ${(System.nanoTime() - from) / 1000000L} ms, load $first to $load")
  }

  test("one turn per namespace follows queue order; derived purge age survives, and a reopened lane preserves live and recreated content") { owned("product path") { fixture =>
    val w = new World(fixture, fixture.engine())
    val line = identity()
    val root = w.claim(line, 0, 3)
    def replay(claim: Claim, predecessor: Option[PublicationParent], size: Int, cut: Vector[Int], first: Int): ProblemRows = new ProblemRows {
      private val content = new PiecesCarryFixture.Rows(claim, predecessor, size, cut, Vector(first until size), PiecesCarryFixture.OrdinaryVector, PiecesCarryFixture.Horizon, faithful = true)
      def parent: Option[PublicationParent] = predecessor
      def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = content.passages(from)((_, part) => write(0, part))
      def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = content.pieces(from, stored)(write)
    }
    val parent = w.publish(root, replay(root, None, 3, Vector(0, 2), 0))
    val child = w.claim(line, 1, 4)
    val survivor = w.publish(child, replay(child, Some(w.archive.publicationParent(child).get), 4, Vector(0, 2, 3), 2))
    val shared = origins(fixture, parent.pin) intersect origins(fixture, survivor.pin)
    assert(shared.nonEmpty, "the survivor actually names a carried origin")
    val live = image(w.archive, survivor, 4)
    val victim = w.fresh(2)
    val ordinary = task(fixture, Pieces).get
    val olderPages = liveKeys(fixture, pairKind, ordinary.target + "/")
    val (request, receipt) = w.purge(victim.key.session)
    hidden(w.archive, victim)
    assertEquals(task(fixture, Pieces), Some(ordinary))
    val before = queues(w.archive)
    def purgeOrigin(ns: Namespace): Instant = tasks(fixture, ns).find(_.targetKind == "detach").get.origin
    val (leftOrigin, rightOrigin) = (purgeOrigin(Pieces), purgeOrigin(Heads))
    assertEquals(before._1.backlog.oldestPurge -> before._2.backlog.oldestPurge, Some(leftOrigin) -> Some(rightOrigin))
    assertEquals(leftOrigin, rightOrigin)
    val report = new Report
    val at = leftOrigin.plusSeconds(173)
    var writerTurn = Option.empty[UUID]
    w.seam.committed = name => if (name == piecesStep && writerTurn.isEmpty) {
      writerTurn = Some(w.archive.ingest(owner, revision(identity(), 0, List("m" -> "ordinary writer between turns"))).sessionId)
    }
    w.runOne(report.logger, Clock.fixed(at, ZoneOffset.UTC))
    w.seam.committed = _ => ()
    assert(writerTurn.exists(id => w.archive.session(owner, id).id == id))
    val after = queues(w.archive)
    assertEquals(after._1.cursor -> after._2.cursor, (before._1.cursor + 1L) -> (before._2.cursor + 1L))
    assert(task(fixture, Pieces) != Some(ordinary) || liveKeys(fixture, pairKind, ordinary.target + "/").size < olderPages.size,
      "the older ordinary task ran ahead of the purge")
    for ((ns, observed) <- List(Pieces -> after._1.backlog, Heads -> after._2.backlog)) {
      val fields = report.fields(ns)
      val stored = tasks(fixture, ns)
      val oldest = stored.map(_.origin).minBy(_.toEpochMilli)
      assertEquals(observed.items, stored.size.toLong)
      assertEquals(observed.oldest, Some(oldest))
      assertEquals(fields("backlogItems").toLong, stored.size.toLong)
      assertEquals(fields("oldestSeconds").toLong, java.time.Duration.between(oldest, at).getSeconds)
      assertEquals(fields("oldestPurgeSeconds").toLong, 173L)
    }
    val id = victim.key.session.toString
    // Recreate the same logical source in both Manifest namespaces, not Chronicle's tombstoned UUID.
    val recreated = w.index.write { (_, pieces, heads) =>
      def install(index: RetrievalUnit): (Incarnation, ManifestPin) = {
        val life = index.createIncarnation(id, index.incarnation(id))(true)
        val version = UUID.randomUUID().toString
        val owners = Set(owner)
        val description = ManifestDescription(Vector.empty, Set.empty, true, false, None)
        val draft = index.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install(version, None, owners), version, description, 0))
        val proof = ManifestAuthority("recreated", None)
        val chunk = InputChunk("new", "later life", ChunkProvenance("text", None, None, None))
        val expected = StageProgress.append(StageProgress.Empty, chunk, None)
        val token = index.beginStage(StageSpec(id, life, version, None, proof, LexicalRule.id, ManifestMode.WordsOnly, 1,
          draft, owners, Some(owner), None, expected.digest, None))(Some(proof))
        val appended = index.stagePart(token, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(proof))
        assert(index.sealStage(token, appended, 0)(Some(proof)).sealedVersion)
        life -> index.installStage(token)(Some(proof))
      }
      install(pieces) -> install(heads)
    }
    val reopened = w.reopen()
    val lane = new ClickHousePiecesCollection(reopened)
    def readRecreated() = reopened.searchUnits.get.readSnapshot { (_, _, pieces, heads) =>
      def read(u: RetrievalReads, pin: ManifestPin) = (u.incarnation(id), u.manifestHead(id).get.pin, u.manifestPieces(id, pin, 0, 1))
      read(pieces, recreated._1._2) -> read(heads, recreated._2._2)
    }
    val replanted = readRecreated()
    assertEquals(replanted._1._1 -> replanted._2._1, recreated._1._1 -> recreated._2._1)
    assertEquals(replanted._1._3.map(_.chunkId) -> replanted._2._3.map(_.chunkId), Vector("new") -> Vector("new"))
    val physical = w.physicalRows
    var derived = Set.empty[Namespace]
    for (_ <- 0 until 30 if derived.size < 2) {
      val report = new Report
      lane.run(one, report.logger, Clock.fixed(at, ZoneOffset.UTC)).unsafeRunSync()
      for ((ns, origin) <- List(Pieces -> leftOrigin, Heads -> rightOrigin);
           t <- task(fixture, ns) if t.targetKind != "detach" && t.origin == origin) {
        assertEquals(report.fields(ns)("oldestPurgeSeconds").toLong, 173L)
        derived += ns
      }
    }
    assertEquals(derived, Set[Namespace](Pieces, Heads), "both detach tasks yielded work with the original purge stamp")
    lane.run(quiet, wall).unsafeRunSync()
    val end = queues(reopened)
    assertEquals(end._1.backlog -> end._2.backlog, idle -> idle)
    lane.run(one, quiet, wall).unsafeRunSync()
    assertEquals(queues(reopened), end)
    assertEquals(image(reopened, survivor, 4), live)
    assertEquals(reopened.mutations.receipt(owner, request.requestId), receipt)
    assertEquals(readRecreated(), replanted)
    assertEquals(intercept[DomainError](reopened.session(owner, victim.key.session)).code, "not-found")
    assert(origins(fixture, parent.pin).isEmpty)
    assert(shared.subsetOf(origins(fixture, survivor.pin)))
    assertEquals(w.physicalRows, physical)
  }}

  private final class Measured(inner: NativeWire) extends NativeWire {
    private val entries = new ConcurrentLinkedQueue[(WireRequest, WireAnswer)]
    def sent: List[(WireRequest, WireAnswer)] = entries.iterator().asScala.toList
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      entries.add(request -> answer)
      answer
    }
  }
  private def sum(replies: List[WireAnswer], metric: String): Long = replies.flatMap(_.summary)
    .flatMap(io.circe.parser.parse(_).toOption).flatMap(_.hcursor.get[String](metric).toOption.flatMap(_.toLongOption)).sum

  test("a piece-id page fits in its measured row envelope; one row less leaves the task intact while heads advance") { owned("envelope") { fixture =>
    val w = new World(fixture, fixture.engine())
    val pieces = 256
    val victim = w.fresh(pieces)
    w.purge(victim.key.session)
    val pending = w.beforeRangeDeletion()
    val ranges = liveKeys(fixture, rangeKind, pending.target + "/")
    assert(ranges.nonEmpty)
    ranges.foreach(_ => w.runOne())
    assert(liveKeys(fixture, rangeKind, pending.target + "/").isEmpty)
    val ids = liveKeys(fixture, pieceIdKind, pending.target + "/")
    assertEquals(ids.size, pieces)
    val before = queues(w.archive)
    assert(before._2.backlog.items > 0L)
    val physical = w.physicalRows
    val rowCap = ids.size + 2 // The piece-id tombstones, checkpoint and the commit header.
    val limitedWire = new RecordingWire(fixture.db.wire())
    val limitedUnits = Engines.Units.copy(rows = rowCap - 1)
    val limited = open(fixture.over(_ => limitedWire, limitedUnits), StorageLimits.of(Engines.config(fixture.db, limitedUnits)), UnitSeam.none)
    val limitedLane = new ClickHousePiecesCollection(limited)
    val (error, refusedIn) = timed(raised(limitedLane.run(one, quiet, wall).unsafeRunSync()))
    assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(queues(w.archive)._1, before._1)
    assertEquals(queues(w.archive)._2.cursor, before._2.cursor + 1L)
    assertEquals(task(fixture, Pieces), Some(pending))
    assertEquals(liveKeys(fixture, pieceIdKind, pending.target + "/"), ids)
    assertEquals(limitedWire.commits.size, 1, "only the other namespace committed")

    val measured = new Measured(fixture.db.wire())
    val units = Engines.Units.copy(rows = rowCap)
    val accepted = open(fixture.over(_ => measured, units), StorageLimits.of(Engines.config(fixture.db, units)), UnitSeam.none)
    // SelectedMarks is the delta on this owned server over the pass alone. Rows and bytes are the
    // per-statement HTTP summaries, independent of global counters.
    def selectedMarks(): Long = fixture.db.rows("SELECT value FROM system.events WHERE event = 'SelectedMarks'").head.whole("value")
    val start = measured.sent.size
    val marksBefore = selectedMarks()
    val (_, elapsed) = timed(new ClickHousePiecesCollection(accepted).run(one, quiet, wall).unsafeRunSync())
    val marks = selectedMarks() - marksBefore
    val statements = measured.sent.drop(start)
    val requests = statements.map(_._1)
    val replies = statements.map(_._2)
    val block = requests.filter(ClickHouseFixture.named(_) == "block").head.body
    assertEquals(new String(block, UTF_8).linesIterator.size, rowCap)
    assertEquals(queues(accepted)._1.cursor, before._1.cursor + 1L)
    assert(liveKeys(fixture, pieceIdKind, pending.target + "/").isEmpty)
    assertEquals(w.physicalRows, physical)
    val readRows = sum(replies, "read_rows")
    val readBytes = sum(replies, "read_bytes")
    assert(marks > 0L && readRows > 0L && readBytes > 0L)
    println(s"ClickHouse pieces collection envelope: $pieces piece ids, $rowCap block rows, ${block.length} block bytes; " +
      s"one-turn pass ${statements.size} statements, $readRows read_rows, $readBytes read_bytes, $marks selected marks, $elapsed ms; " +
      s"refused at ${rowCap - 1} rows in $refusedIn ms, load $load")
    new ClickHousePiecesCollection(w.reopen()).run(quiet, wall).unsafeRunSync()
    assertEquals(queues(w.archive)._1.backlog, idle)
  }}

  private def lostAnswer: StorageFailure = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new java.io.IOException("test lost reply"))

  test("a lost committed answer is replayed without a new block while an overlapping tick is coalesced") { owned("landed answer") { fixture =>
    val (engine, wire) = fixture.recorded()
    val w = new World(fixture, engine)
    val victim = w.fresh(1)
    w.purge(victim.key.session)
    val pending = w.beforeRangeDeletion()
    val before = queues(w.archive)
    val original = lostAnswer
    val report = new Report
    val replaying = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    w.seam.committed = name => if (name == piecesStep) throw original
    w.seam.before = name => if (name == piecesReplay) { replaying.countDown(); Engines.await(release) }
    val writes = wire.commits.size
    val (_, collecting) = UploadHooks.started("lost-collection-answer")(w.runOne(report.logger))
    try {
      Engines.await(replaying)
      assertEquals(queues(w.archive)._1.cursor, before._1.cursor + 1L)
      assert(liveKeys(fixture, rangeKind, pending.target + "/").isEmpty)
      w.runOne(report.logger)
      assertEquals(report.size, 0)
      assertEquals(wire.commits.size, writes + 1)
      assertEquals(queues(w.archive)._2, before._2)
    } finally { release.countDown(); UploadHooks.outcome(collecting) }
    assertEquals(wire.commits.size, writes + 2)
    assertEquals(queues(w.archive)._1.cursor, before._1.cursor + 1L)
    assertEquals(queues(w.archive)._2.cursor, before._2.cursor + 1L)
    assertEquals(report.size, 1)
    assertEquals(report.fields(Pieces)("reclaimedParts").toInt, 1)
    assertEquals(report.fields(Pieces)("steps").toInt, 1)
  }}

  test("an unproved lost answer is not retried or counted; the next owner resumes from storage") { owned("unproved answer") { fixture =>
    val (engine, wire) = fixture.recorded()
    val w = new World(fixture, engine)
    val victim = w.fresh(1)
    w.purge(victim.key.session)
    val pending = w.beforeRangeDeletion()
    val before = queues(w.archive)
    val beforeRanges = liveKeys(fixture, rangeKind, pending.target + "/")
    val at = wire.commits.size
    val original = lostAnswer
    val attempted = new ConcurrentLinkedQueue[String]
    w.seam.before = name => { attempted.add(name); () }
    w.seam.afterWork = (name, _) => if (name == piecesStep) throw original
    val report = new Report
    val seen = raised(w.runOne(report.logger))
    assert(seen eq original)
    assertEquals(StorageFailure.classOf(seen), Some(StorageFailureClass.OutcomeUnknown))
    assertEquals(attempted.iterator().asScala.toList, List(piecesStep, headsStep))
    assertEquals(wire.commits.size, at + 1)
    assertEquals(queues(w.archive)._1, before._1)
    assertEquals(task(fixture, Pieces), Some(pending))
    assertEquals(liveKeys(fixture, rangeKind, pending.target + "/"), beforeRanges)
    assertEquals(queues(w.archive)._2.cursor, before._2.cursor + 1L)
    assertEquals(report.fields(Pieces)("reclaimedParts").toInt, 0)
    val reopened = w.reopen()
    val lane = new ClickHousePiecesCollection(reopened)
    val resumed = new Report
    lane.run(one, resumed.logger, wall).unsafeRunSync()
    assertEquals(queues(reopened)._1.cursor, before._1.cursor + 1L)
    assertEquals(resumed.fields(Pieces)("reclaimedParts").toInt, 1)
    lane.run(quiet, wall).unsafeRunSync()
    assertEquals(queues(reopened)._1.backlog -> queues(reopened)._2.backlog, idle -> idle)
    hidden(reopened, victim)
  }}
}
