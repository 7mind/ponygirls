package chronicle.storage.clickhouse

import cats.effect.{Deferred, IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.*
import chronicle.PiecesCollection.Namespace
import chronicle.api.{ClientEnvelope, MutationReceipt, Operation, Result, Scope, SourceIdentity, UserInfo}
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{ClickHouseEngine, WriteView}
import ponygirls.clickhouse.{Engines, KeyRange, ReadView, UnitLimits, Wire as NativeWire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

final class ClickHouseScheduledPiecesSweepTest extends munit.FunSuite {
  import ClickHouseSweepFixture.*
  private val interval = 7.seconds
  private final case class Tick(elapsed: Deferred[IO, Unit], cancelled: Deferred[IO, Unit])

  private def waitForTick(sleeps: Queue[IO, Tick])(delay: FiniteDuration): IO[Unit] =
    IO.uncancelable { poll =>
      for {
        _ <- IO(assertEquals(delay, interval))
        elapsed <- Deferred[IO, Unit]
        cancelled <- Deferred[IO, Unit]
        _ <- sleeps.offer(Tick(elapsed, cancelled))
        _ <- poll(elapsed.get).onCancel(cancelled.complete(()).void)
      } yield ()
    }

  test("joined epoch maintenance advances the durable heads checkpoint") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val store = opened(fixture, engine, UnitSeam.none)
    initialize(store, engine)
    val first = PiecesPreparationContract.request(1, None, 0)
    store.ingest(owner, first)
    store.ingest(owner, PiecesPreparationContract.request(2, Some(first.source), 1))
    def checkpoint = store.searchUnits.get.readSnapshot((_, _, _, heads) => heads.collectionCheckpoint)
    val before = checkpoint
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      _ <- EpochMaintenance.resource(store.maintenance, silent, interval, waitForTick(sleeps)).use { _ =>
        for {
          tick <- sleeps.take
          _ <- IO.blocking(assertEquals(checkpoint, before))
          _ <- tick.elapsed.complete(())
          _ <- sleeps.take
          _ <- IO.blocking(assert(checkpoint > before, "the joined tick did not advance the queued head"))
        } yield ()
      }
    } yield ()).unsafeRunSync()
  }}

  test("dark maintenance settles only on a tick and stops on release") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val store = opened(fixture, engine, UnitSeam.none)
    initialize(store, engine)
    val plain = fixture.storage(engine, config)
    val first = pendingFill(Key(UUID.randomUUID(), UUID.randomUUID()), 1)
    val next = pendingFill(Key(UUID.randomUUID(), UUID.randomUUID()), 1)
    seed(store, first)
    plain.maintenance.collectIndex.unsafeRunSync()
    assertEquals(latest(store, first.key), Some(first))
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      waiting <- EpochMaintenance.resource(store.maintenance, silent, interval, waitForTick(sleeps)).use { _ =>
        for {
          tick <- sleeps.take
          _ <- IO.blocking(assertEquals(latest(store, first.key), Some(first)))
          _ <- tick.elapsed.complete(())
          waiting <- sleeps.take
          _ <- IO.blocking {
            assertEquals(latest(store, first.key), Some(first.retired(false)))
            seed(store, next)
          }
        } yield waiting
      }
      cancelled <- waiting.cancelled.tryGet
      _ <- waiting.elapsed.complete(())
      extra <- sleeps.tryTake
      _ <- IO.blocking {
        assertEquals(cancelled, Some(()))
        assert(extra.isEmpty)
        assertEquals(latest(store, next.key), Some(next))
      }
    } yield ()).unsafeRunSync()
  }}

  test("a refused sweep row is logged, does not suppress deferred collection, and does not pin the next tick") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val gate = new Gate
    val store = opened(fixture, engine, gate)
    initialize(store, engine)
    val one = sealedFill(store, Key(new UUID(0L, 1L), UUID.randomUUID()))
    val two = sealedFill(store, Key(new UUID(0L, 2L), UUID.randomUUID()))
    val refusal = new IllegalStateException("injected before the sweep writes")
    val armed = new AtomicBoolean(true)
    gate.before = name => if (name == ClickHousePiecesSweep.SettleUnit && armed.getAndSet(false))
      throw StorageFailure(StorageFailureClass.UnitTooLarge, None, refusal)
    val reported = new ConcurrentLinkedQueue[Throwable]()
    val logger = logstage.IzLogger(Log.Level.Warn, List(new LogSink {
      def flush(entry: Log.Entry): Unit = entry.message.args.foreach { arg => arg.value match {
        case error: Throwable => reported.add(error); ()
        case _ => ()
      }}
    }))
    val observations = new ConcurrentLinkedQueue[(Option[Attempt], Option[Attempt])]()
    val sweep = new ClickHousePiecesSweep(store, store.searchUnits.get)
    val purged = new PurgedSources(fixture.limits, step => store.unit(Units.DeletePurged)(step), None)
    val maintenance = new ClickHouseMaintenance(store.retiring, purged, sweep.run, () => IO.blocking {
      observations.add(latest(store, one.key) -> latest(store, two.key)); ()
    }).withUploadSweep(ClickHouseUploadMaintenance.sweep(store))
    val stage = readPieces(store)(_.stageStatus(one.stage.get))
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      _ <- EpochMaintenance.resource(maintenance, logger, interval, waitForTick(sleeps)).use { _ =>
        for {
          first <- sleeps.take
          _ <- IO(assert(observations.isEmpty))
          _ <- first.elapsed.complete(())
          second <- sleeps.take
          _ <- IO.blocking {
            assert(reported.contains(refusal))
            assertEquals(Option(observations.poll()), Some(Some(one) -> Some(two)))
            assertEquals(readPieces(store)(_.stageStatus(one.stage.get)), stage)
          }
          _ <- second.elapsed.complete(())
          _ <- sleeps.take
          _ <- IO {
            assertEquals(Option(observations.poll()), Some(Some(one.retired(true)) -> Some(two.retired(true))))
            assert(observations.isEmpty)
          }
        } yield ()
      }
    } yield ()).unsafeRunSync()
  }}

  private final class UpkeepSeam extends UnitSeam {
    @volatile var before: String => Unit = _ => ()
    @volatile var beforeCommit: String => Unit = _ => ()
    @volatile var after: String => Unit = _ => ()
    def unit[A](name: String, work: WriteView => A): WriteView => A = {
      before(name)
      view => { val answer = work(view); beforeCommit(name); answer }
    }
    def left(name: String): Unit = after(name)
  }
  private final class UpkeepLog extends LogSink {
    val errors = new ConcurrentLinkedQueue[Throwable]()
    private val summaries = new ConcurrentLinkedQueue[String]()
    val logger = logstage.IzLogger(Log.Level.Info, List(this))
    def lines: List[String] = {
      import scala.jdk.CollectionConverters.*
      summaries.iterator().asScala.toList
    }
    def flush(entry: Log.Entry): Unit = {
      entry.message.args.foreach { arg => arg.value match {
        case error: Throwable => errors.add(error); ()
        case _ => ()
      }}
      val text = entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)), "", "").map(_ + _).mkString
      if (text.startsWith("index collection: ")) summaries.add(text)
      ()
    }
  }
  private final class MeasuredWire(inner: NativeWire) extends NativeWire {
    private val recorded = new ConcurrentLinkedQueue[(WireRequest, WireAnswer)]()
    def entries: List[(WireRequest, WireAnswer)] = {
      import scala.jdk.CollectionConverters.*
      recorded.iterator().asScala.toList
    }
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      recorded.add(request -> answer)
      answer
    }
  }
  private val oneStep = 1
  private val settings = PiecesCarryFixture.config
  private val activeCatalog = IndexProfileCatalog.current(settings)
  private def open(engine: ClickHouseEngine, limits: StorageLimits, seam: UnitSeam, log: UpkeepLog): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(engine, settings, activeCatalog, global, limits, seam, None, () => (),
      ClickHousePiecesUpkeep.Settings(log.logger, java.time.Clock.systemUTC(), oneStep))

  private def own[A](fixture: ClickHouseFixture, caps: UnitLimits, wire: NativeWire)(run: (ClickHouseEngine, StorageLimits) => A): A =
    Engines.over(fixture.db, caps, wire).use(engine => IO.blocking(run(engine, StorageLimits.of(Engines.config(fixture.db, caps))))).unsafeRunSync()

  private def provision(store: ClickHouseStorage): Unit = {
    store.start(ArchiveDeclaration.of(settings, activeCatalog), _ => ())
    store.writing(store.searchUnits.get.initialize)
  }

  private def queues(store: ClickHouseStorage): ((Long, CollectionBacklog), (Long, CollectionBacklog)) =
    store.searchUnits.get.readSnapshot { (_, _, pieces, heads) =>
      def at(index: RetrievalReads) = index.collectionCheckpoint -> index.collectionBacklog
      at(pieces) -> at(heads)
    }

  private def request(size: Int, source: Option[SourceIdentity], previous: Int) = PiecesPreparationContract.request(size, source, previous)
  private def claim(store: ClickHouseStorage): Claim = store.claim(store.knownProfiles, ClaimScope.Owner(owner), 300).get
  private def victim(store: ClickHouseStorage): UUID = {
    val id = store.ingest(owner, request(1, None, 0)).sessionId
    val c = claim(store)
    assertEquals(c.sessionId, id)
    assert(store.publishWithPieces(c, PiecesPreparationContract.rows(c, 1, PiecesCarryFixture.OrdinaryVector)))
    purge(store, settings, id)
    id
  }

  private def tick(maintenance: StorageMaintenance, log: UpkeepLog): Unit = (for {
    sleeps <- Queue.unbounded[IO, Tick]
    _ <- EpochMaintenance.resource(maintenance, log.logger, interval, waitForTick(sleeps)).use { _ =>
      sleeps.take.flatMap(_.elapsed.complete(())) *> sleeps.take.void
    }
  } yield ()).unsafeRunSync()

  private def load: Double = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse scheduled collection start (load $load%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = {
    println(f"ClickHouse scheduled collection end (load $load%.2f): ${context.test.name}")
    super.afterEach(context)
  }

  test("a real joined tick continues both queues after a sweep refusal, then settles the attempt and stops on release") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val seam = new UpkeepSeam
    val log = new UpkeepLog
    val plain = fixture.storage(engine, settings)
    plain.start(ArchiveDeclaration.of(settings, activeCatalog), _ => ())
    def manifestMarkers = plain.reading { view =>
      Namespace.values.toList.map(ns => view.get("retrieval.lex-rule", encodedKey(ns.label)))
    }
    tick(plain.maintenance, log)
    assert(manifestMarkers.forall(_.isEmpty))
    val store = open(engine, fixture.limits, seam, log)
    provision(store)
    victim(store)
    val ended = sealedFill(store, Key(UUID.randomUUID(), UUID.randomUUID()))
    val stage = readPieces(store)(_.stageStatus(ended.stage.get))
    val before = queues(store)
    assert(before._1._2.items > 0L && before._2._2.items > 0L)
    val original = new IllegalStateException("before sweep settlement")
    val refusal = StorageFailure(StorageFailureClass.UnitTooLarge, None, original)
    val refusedOnce = new AtomicBoolean(false)
    seam.before = name => if (name == ClickHousePiecesSweep.SettleUnit && refusedOnce.compareAndSet(false, true)) throw refusal
    tick(plain.maintenance, log)
    assertEquals(queues(store), before)
    assertEquals(latest(store, ended.key), Some(ended))

    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      waiting <- EpochMaintenance.resource(store.maintenance, log.logger, interval, waitForTick(sleeps)).use { _ =>
        for {
          first <- sleeps.take
          _ <- first.elapsed.complete(())
          second <- sleeps.take
          _ <- IO.blocking {
            assert(log.errors.contains(original))
            assertEquals(latest(store, ended.key), Some(ended))
            assertEquals(readPieces(store)(_.stageStatus(ended.stage.get)), stage)
            val after = queues(store)
            assertEquals(after._1._1 -> after._2._1, (before._1._1 + 1L) -> (before._2._1 + 1L))
          }
          _ <- second.elapsed.complete(())
          waiting <- sleeps.take
          stopped <- IO.blocking {
            assertEquals(latest(store, ended.key), Some(ended.retired(true)))
            val after = queues(store)
            assertEquals(after._1._1 -> after._2._1, (before._1._1 + 2L) -> (before._2._1 + 2L))
            assertEquals(log.lines.size, 2)
            waiting -> after
          }
        } yield stopped
      }
      cancelled <- waiting._1.cancelled.tryGet
      _ <- IO(assertEquals(cancelled, Some(())))
      _ <- waiting._1.elapsed.complete(())
      extra <- sleeps.tryTake
      _ <- IO.blocking { assert(extra.isEmpty); assertEquals(queues(store), waiting._2) }
    } yield ()).unsafeRunSync()
  }}

  test("one joined turn fits the settlement envelope; one fewer row refuses that block but does not stop either queue") { ClickHouseFixture { fixture =>
    val cap = 8 // The measured native settlement block, including its commit header.
    val ended = own(fixture, Engines.Units, fixture.db.wire()) { (engine, limits) =>
      val store = open(engine, limits, UnitSeam.none, new UpkeepLog)
      provision(store)
      victim(store)
      sealedFill(store, Key(UUID.randomUUID(), UUID.randomUUID()))
    }
    val narrow = Engines.Units.copy(rows = cap - 1)
    val refusedWire = new ponygirls.clickhouse.RecordingWire(fixture.db.wire())
    own(fixture, narrow, refusedWire) { (engine, limits) =>
      val log = new UpkeepLog
      val store = open(engine, limits, UnitSeam.none, log)
      engine.createTables(store.searchUnits.get.tables).unsafeRunSync()
      val stage = readPieces(store)(_.stageStatus(ended.stage.get))
      val before = queues(store)
      val commits = refusedWire.commits.size
      val start = System.nanoTime()
      val thrown = intercept[RuntimeException](store.maintenance.collectIndex.unsafeRunSync())
      val elapsed = (System.nanoTime() - start).nanos.toMillis
      assertEquals(StorageFailure.classOf(thrown), Some(StorageFailureClass.UnitTooLarge))
      val after = queues(store)
      assertEquals(latest(store, ended.key), Some(ended))
      assertEquals(readPieces(store)(_.stageStatus(ended.stage.get)), stage)
      val tick = refusedWire.commits.drop(commits).map(r => ponygirls.clickhouse.Sent.of(r).asInstanceOf[ponygirls.clickhouse.Sent.Commit].rows.tail.map { row =>
        (row.hcursor.get[String]("kind").toOption.get, row.hcursor.get[String]("key").toOption.get) })
      val (collectors, notices) = tick.partition(_.exists(_._1 == "retrieval.stage-checkpoint"))
      val journal = ClickHousePiecesJournalRows
      val settlement = journal.lookup(ended) + journal.key(ended.key, ended.number)
      val subject = namespaceKey(Namespace.Pieces) + encodedKey(ended.key.session.toString) + "/"
      assertEquals(collectors.size -> collectors.flatten.collect { case ("retrieval.stage-checkpoint", key) => key }.sorted, Namespace.values.length -> Namespace.values.map(namespaceKey).sorted.toList)
      assert(!tick.flatten.exists((kind, key) => key.startsWith(subject) || ((kind == journal.kind.name || kind == journal.seek.name) && settlement(key))))
      assert(notices.forall(b => b.forall((kind, _) => kind == journal.kind.name || kind == journal.seek.name) && b.exists((kind, key) => kind == journal.seek.name && key == ClickHousePiecesSweepNotices.Subject.Source(UUID.fromString(key.takeWhile(_ != '/'))).key)))
      assertEquals(after._1._1 -> after._2._1, (before._1._1 + 1L) -> (before._2._1 + 1L))
      println(s"ClickHouse joined upkeep refused at ${narrow.rows} rows, ${elapsed}ms: $before -> $after")
    }
    val wire = new MeasuredWire(fixture.db.wire())
    own(fixture, Engines.Units.copy(rows = cap), wire) { (engine, limits) =>
      val log = new UpkeepLog
      val store = open(engine, limits, UnitSeam.none, log)
      engine.createTables(store.searchUnits.get.tables).unsafeRunSync()
      val before = queues(store)
      def marks: Long = fixture.db.rows("SELECT value FROM system.events WHERE event = 'SelectedMarks'").head.whole("value")
      val offset = wire.entries.size
      val beforeMarks = marks
      val start = System.nanoTime()
      store.maintenance.collectIndex.unsafeRunSync()
      val elapsed = (System.nanoTime() - start).nanos.toMillis
      val selected = marks - beforeMarks
      val sent = wire.entries.drop(offset)
      val blocks = sent.collect { case (request, _) if ClickHouseFixture.named(request) == "block" => ponygirls.clickhouse.Sent.of(request) }
        .collect { case commit: ponygirls.clickhouse.Sent.Commit => commit }
      val settlement = blocks.head
      assertEquals(settlement.rows.size, cap)
      assertEquals(latest(store, ended.key), Some(ended.retired(true)))
      val after = queues(store)
      assertEquals(after._1._1 -> after._2._1, (before._1._1 + 1L) -> (before._2._1 + 1L))
      def metric(name: String): Long = sent.flatMap(_._2.summary).flatMap(io.circe.parser.parse(_).toOption)
        .flatMap(_.hcursor.get[String](name).toOption.flatMap(_.toLongOption)).sum
      println(s"ClickHouse joined upkeep: ${settlement.rows.size} settlement rows including header; ${settlement.request.body.length} wire bytes; " +
        s"${sent.size} statements, ${metric("read_rows")} rows, ${metric("read_bytes")} bytes, $selected marks, ${elapsed}ms: $before -> $after")
    }
  }}

  private val overlapCase = "an overlapping upkeep call cannot sweep or count a committed collector step during its lost-reply readback"
  // Q600, coordinator: 36.019 s completed at gate load 31.50 (case load 30.89–39.88).
  // Three times that completed measurement, rounded up to 15 seconds; the other cases keep their bounds.
  private val overlapBound = 120.seconds
  private var runningOverlap = false
  override def munitTimeout: Duration = if (runningOverlap) overlapBound else super.munitTimeout
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("the bound of the joined recovery case", test =>
      if (test.name != overlapCase) test
      else test.withBody { () => runningOverlap = true; try test.body() finally runningOverlap = false })

  test(overlapCase) { ClickHouseFixture { fixture =>
    val piecesStep = ClickHousePiecesCollection.stepName(Namespace.Pieces)
    val replay = ClickHousePiecesCollection.replayName(Namespace.Pieces)
    val log = new UpkeepLog
    val wire = new MeasuredWire(fixture.db.wire())
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new java.io.IOException("committed collector reply lost"))
    val late = pendingFill(Key(UUID.randomUUID(), UUID.randomUUID()), 1)
    def originPrefix(source: String): String = namespaceKey(Namespace.Pieces) + encodedKey(source) + "/"
    def origins(view: ReadView, source: String, life: Incarnation, pin: ManifestPin): Set[String] = {
      val epoch = "%019d".formatLocal(java.util.Locale.ROOT, life.epoch)
      val prefix = s"${originPrefix(source)}$epoch/${encodedKey(pin.id)}/"
      view.range(KeyRange("retrieval.stage-range", prefix, None, 100, reverse = false)).map(_.columns.s1).toSet
    }
    def image(store: ClickHouseStorage, id: UUID) = store.searchUnits.get.readSnapshot { (view, _, pieces, _) =>
      val source = id.toString
      val life = pieces.incarnation(source)
      val head = pieces.manifestHead(source).get
      (head.pin, life, pieces.manifestPieces(source, head.pin, 0, 4), origins(view, source, life, head.pin))
    }
    val (id, retained, durable) = own(fixture, Engines.Units, wire) { (engine, limits) =>
      val seam = new UpkeepSeam
      val store = open(engine, limits, seam, log)
      provision(store)
      val first = PublicationFixtures.request(PublicationFixtures.dense(3))
      val id = store.ingest(owner, first).sessionId
      def publish(c: Claim, parent: Option[PublicationParent], count: Int, cut: Vector[Int], from: Int): Unit = {
        val content = new PiecesCarryFixture.Rows(c, parent, count, cut, Vector(from until count), PiecesCarryFixture.OrdinaryVector,
          PiecesCarryFixture.Horizon, faithful = true)
        assert(store.publishWithPieces(c, new ProblemRows {
          def parent: Option[PublicationParent] = content.parent
          def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = content.passages(from)((_, part) => write(0, part))
          def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = content.pieces(from, stored)(write)
        }))
      }
      val root = claim(store)
      publish(root, None, 3, Vector(0, 2), 0)
      val inherited = store.searchUnits.get.readSnapshot { (view, _, pieces, _) =>
        val source = id.toString
        origins(view, source, pieces.incarnation(source), pieces.manifestHead(source).get.pin)
      }
      store.ingest(owner, PublicationFixtures.request(PublicationFixtures.dense(4), Some(first.source), 1))
      val child = claim(store)
      publish(child, Some(store.publicationParent(child).get), 4, Vector(0, 2, 3), 2)
      val retained = image(store, id)
      assert((retained._4 intersect inherited).nonEmpty)
      val removed = victim(store)
      val key = namespaceKey(Namespace.Pieces)
      def reclaimable: Boolean = store.searchUnits.get.readSnapshot { (view, _, _, _) =>
        view.range(KeyRange("retrieval.stage-queue", key, None, 1, reverse = false)).headOption.exists { row =>
          row.columns.s1 == "retrieval.stage-attempt" && row.columns.s2.startsWith(originPrefix(removed.toString)) &&
          view.range(KeyRange("retrieval.stage-range", row.columns.s2 + "/", None, 1, reverse = false)).nonEmpty
        }
      }
      val maxTurns = 32
      var turns = 0
      while (!reclaimable && turns < maxTurns) {
        val cursor = queues(store)._1._1
        store.maintenance.collectIndex.unsafeRunSync()
        assertEquals(queues(store)._1._1, cursor + 1L)
        turns += 1
      }
      assert(reclaimable)
      val head = request(1, None, 0)
      store.ingest(owner, head)
      store.ingest(owner, request(2, Some(head.source), 1))
      val unproved = queues(store)
      val commits = wire.entries.count((req, _) => ClickHouseFixture.named(req) == "block")
      val attempted = new java.util.concurrent.atomic.AtomicInteger
      seam.beforeCommit = name => if (name == piecesStep) { attempted.incrementAndGet(); throw lost }
      val seen = intercept[RuntimeException](store.maintenance.collectIndex.unsafeRunSync())
      seam.beforeCommit = _ => ()
      assert(seen eq lost)
      assertEquals(StorageFailure.classOf(seen), Some(StorageFailureClass.OutcomeUnknown))
      assertEquals(attempted.get(), 1)
      val before = queues(store)
      assertEquals(before._1, unproved._1)
      assertEquals(before._2._1, unproved._2._1 + 1L)
      assertEquals(wire.entries.count((req, _) => ClickHouseFixture.named(req) == "block"), commits + 1)
      assert(reclaimable)

      val reported = log.lines.size
      val reading = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      seam.after = name => if (name == piecesStep) throw lost
      seam.before = name => if (name == replay) { reading.countDown(); Engines.await(release) }
      val sleep = Queue.unbounded[IO, Tick].unsafeRunSync()
      val (_, stop) = EpochMaintenance.resource(store.maintenance, log.logger, interval, waitForTick(sleep)).allocated.unsafeRunSync()
      try {
        val waiting = sleep.take.unsafeRunSync()
        waiting.elapsed.complete(()).unsafeRunSync()
        Engines.await(reading)
        val committed = queues(store)
        assertEquals(committed._1._1, before._1._1 + 1L)
        assertEquals(committed._2, before._2)
        seed(store, late)
        val sent = wire.entries.count((req, _) => ClickHouseFixture.named(req) == "block")
        store.maintenance.collectIndex.unsafeRunSync()
        assertEquals(latest(store, late.key), Some(late))
        assertEquals(queues(store), committed)
        assertEquals(wire.entries.count((req, _) => ClickHouseFixture.named(req) == "block"), sent)
        assertEquals(log.lines.size, reported)
        release.countDown()
        sleep.take.unsafeRunSync()
      } finally { release.countDown(); stop.unsafeRunSync() }
      val durable = queues(store)
      assertEquals(durable._1._1 -> durable._2._1, (before._1._1 + 1L) -> (before._2._1 + 1L))
      assertEquals(log.lines.size, reported + 1)
      val summary = log.lines.last.stripPrefix("index collection: ").split("; ").head.split(" ").toSet
      assert(summary.contains("steps=1") && summary.contains("reclaimedParts=1"))
      assert(log.errors.isEmpty)
      assertEquals(image(store, id), retained)
      (id, retained, durable)
    }
    own(fixture, Engines.Units, fixture.db.wire()) { (engine, limits) =>
      val store = open(engine, limits, UnitSeam.none, log)
      engine.createTables(store.searchUnits.get.tables).unsafeRunSync()
      assertEquals(queues(store), durable)
      assertEquals(image(store, id), retained)
      tick(store.maintenance, log)
      assertEquals(latest(store, late.key), Some(late.retired(false)))
      assertEquals(queues(store)._1._1, durable._1._1 + 1L)
      assertEquals(image(store, id), retained)
    }
  }}
}

private[clickhouse] object ClickHouseSweepFixture {
  val config = Fixtures.config()
  val catalog = IndexProfileCatalog.current(config)
  val owner = "a"
  val silent = logstage.IzLogger(Log.Level.Warn, List(new LogSink { def flush(entry: Log.Entry): Unit = () }))
  def encodedKey(text: String): String =
    java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
  def namespaceKey(ns: Namespace): String = encodedKey(ns.label) + "/"

  def purge(store: ClickHouseStorage, config: Config, id: UUID): Unit = {
    val wall = java.time.Clock.systemUTC()
    val request = ClientEnvelope(UUID.randomUUID(), Operation.Purge(id))
    val auth = Auth.over(store.accounts, store.mutations, config, new JobBudget(JobLimits.production, wall), wall)
    munit.Assertions.assertEquals(auth.mutate(Identity(UserInfo(owner, owner, List(Scope.Read)), true, ""), request),
      Result.Mutation(MutationReceipt(request.requestId, "Purge", Some(id))): Result)
  }
  def opened(fixture: ClickHouseFixture, engine: ClickHouseEngine, seam: UnitSeam): ClickHouseStorage =
    opened(engine, seam, fixture.limits)
  def opened(engine: ClickHouseEngine, seam: UnitSeam, limits: StorageLimits): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(engine, config, catalog, global, limits, seam, None, () => ())
  def initialize(store: ClickHouseStorage, engine: ClickHouseEngine): Unit = {
    store.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val units = store.searchUnits.get
    engine.createTables(units.tables).unsafeRunSync()
    store.writing(units.initialize)
  }
  def pendingFill(key: Key, number: Int): Attempt = pending(key, number,
    Binding(Origin.PublishedFill, owner, 0L, 0L, config.profile, 1, UUID.randomUUID(), Some(key.candidate), 0, None))
  def seed(store: ClickHouseStorage, a: Attempt): Unit =
    store.searchUnits.get.writeJoined((view, _, _, _) => ClickHousePiecesJournal.write(view).record(a, None))
  def latest(store: ClickHouseStorage, key: Key): Option[Attempt] = store.reading(ClickHousePiecesJournal.read(_).latest(key))

  def readPieces[A](store: ClickHouseStorage)(read: RetrievalReads => A): A =
    store.searchUnits.get.readSnapshot((_, _, pieces, _) => read(pieces))

  def source(k: Key, publication: Option[UUID]): ponygirls.clickhouse.Row =
    SrcRow.row(StoredSource(k.session, owner, k.session.toString, 1, k.session, publication.map(PublishedGeneration.Flat(_, 1)), false))

  def sealedFill(store: ClickHouseStorage, k: Key): Attempt = {
    val a = pendingFill(k, 1)
    sealedAttempt(store, k, 1, i => a.binding.copy(count = 1, indexed = Some(i)), None)
  }

  def sealedAttempt(store: ClickHouseStorage, k: Key, number: Int, binding: Indexed => Binding, replaces: Option[Attempt]): Attempt = {
    val chunk = InputChunk("p", "pineapple", ChunkProvenance("text", None, None, None))
    val progress = StageProgress.append(StageProgress.Empty, chunk, None)
    val first = store.searchUnits.get.writeJoined { (view, _, pieces, _) =>
      val source = k.session.toString
      val current = pieces.incarnation(source)
      val life = if (current.live) current else pieces.createIncarnation(source, current)(true)
      val expected = pieces.manifestHead(source)
      val i = Indexed(life, expected, ManifestVectorForm.Float32, progress.digest, 0, Wire.hash(""), None)
      val a = pending(k, number, binding(i))
      val version = a.version.get
      val owners = Set(owner)
      val description = pieces.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(version, expected, owners), a.request,
        ManifestDescription(Vector.empty, Set.empty, true, false, None), 0))
      val stage = pieces.beginStage(StageSpec(source, life, version, expected, a.authority, LexicalRule.id, ManifestMode.WordsOnly, 1,
        description, owners, Some(owner), None, progress.digest, replaces.flatMap(_.stage)))(Some(a.authority))
      val saved = a.copy(description = Some(description), stage = Some(stage))
      ClickHousePiecesJournal.write(view).record(saved, replaces)
      saved
    }
    store.searchUnits.get.writeJoined { (view, _, pieces, _) =>
      val t = first.stage.get
      val appended = pieces.stagePart(t, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(first.authority))
      val sealedVersion = pieces.sealStage(t, appended, 0)(Some(first.authority))
      require(sealedVersion.sealedVersion)
      val saved = first.copy(state = State.Sealed, appended = appended, checked = sealedVersion.checked)
      ClickHousePiecesJournal.write(view).record(saved, None)
      saved
    }
  }

  final class Gate extends UnitSeam {
    var before: String => Unit = _ => ()
    def unit[A](name: String, work: WriteView => A): WriteView => A = { before(name); work }
    def left(name: String): Unit = ()
  }
}
