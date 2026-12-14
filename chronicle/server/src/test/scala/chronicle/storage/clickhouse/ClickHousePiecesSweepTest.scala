package chronicle.storage.clickhouse

import chronicle.*
import chronicle.PiecesPreparationJournal.*
import chronicle.PublicationFixtures.{dense, request}
import chronicle.api.JobState
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.clickhouse.{Columns, Engines, Fault, FaultProxy, Row, Sent}
import ponygirls.retrieval.*
import scala.concurrent.duration.*

final class ClickHousePiecesSweepTest extends munit.FunSuite with ShortUnitsClocked {
  // Limit from the suite's first measurements (owner decision Q600: a case newly registered on ClickHouse; set by the
  // coordinator, not by a unit). Largest completed case, of 15 completed case runs kept: 11.6 s on 13 December 10:57 UTC, host load about 45.
  // Three times that, rounded up to 15 s: 45 s (before: munit's 30 seconds).
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.FiniteDuration(45, java.util.concurrent.TimeUnit.SECONDS)
  import ClickHouseSweepFixture.*
  import ChronicleKinds.{Job, SGen, Src}

  // Ruling G: the unknown-answer case's short duration is a measured value, three times the largest honest unit that
  // ran under it, rounded up to a whole second. Measured 14 December 2026, 10:47-11:40 UTC, ten runs (.local/ch-repeat-measure, UnitClock): largest 862 ms of 28 honest units at load 71.3 (host load 12.9 to 71.3); 3 x 0.862 s rounded up: 3 s.
  private val short = Engines.Units.copy(duration = 3.seconds)
  protected def shortUnits: FiniteDuration = short.duration
  private def key(n: Long): Key = Key(new UUID(0L, n), new UUID(1L, n))
  private def sweep(s: ClickHouseStorage): ClickHousePiecesSweep = new ClickHousePiecesSweep(s, s.searchUnits.get)
  private def typed(work: => Unit): Either[StorageFailureClass, Unit] =
    try Right(work) catch { case e: RuntimeException if StorageFailure.classOf(e).nonEmpty => Left(StorageFailure.classOf(e).get) }
  private def measured[A](work: => A): (A, Long) = {
    val start = System.nanoTime()
    val result = work
    result -> (System.nanoTime() - start).nanos.toMillis
  }
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def slot(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT max(seq) AS slot FROM control WHERE kind='commit'").head.whole("slot")
  private def queue(s: ClickHouseStorage): CollectionBacklog = readPieces(s)(_.collectionBacklog)
  private def status(s: ClickHouseStorage, a: Attempt): StageStatus = readPieces(s)(_.stageStatus(a.stage.get))

  test("a reopened sweep crosses a page of live opens, excludes replacement pointers, and wraps to a new lower key") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val store = opened(fixture, engine, UnitSeam.none)
    initialize(store, engine)
    val budget = PiecesSweep.attemptsPerPass
    val live = (1 to budget + 1).map(n => pendingFill(key(n.toLong), 1)).toVector
    val high = pendingFill(key(budget + 2L), 1)
    // Put real replacement anchors among the open keys, without spending any open-ordinal places on anchors.
    val held = live.take(2).map(a => sealedAttempt(store, a.key, 1, i => a.binding.copy(count = 1, indexed = Some(i)), None))
    store.searchUnits.get.writeJoined { (view, _, _, _) =>
      val journal = ClickHousePiecesJournal.write(view)
      live.foreach(a => view.put(source(a.key, Some(a.key.candidate))))
      live.drop(held.size).foreach(journal.record(_, None))
      journal.record(high, None)
    }
    val exams = new AtomicInteger(0)
    val seam = new Gate
    seam.before = name => if (name == ClickHousePiecesSweep.SettleUnit) { exams.incrementAndGet(); () }
    val reopened = opened(fixture, fixture.engine(), seam)
    val work = sweep(reopened)
    val (_, elapsed) = measured(work.pass())
    assertEquals(exams.get(), budget)
    assertEquals(latest(reopened, high.key), Some(high))
    held.foreach(a => assertEquals(latest(reopened, a.key), Some(a)))
    val lower = pendingFill(key(0L), 1)
    seed(store, lower)
    work.pass()
    assertEquals(latest(reopened, high.key), Some(high.retired(false)))
    assertEquals(latest(reopened, lower.key), Some(lower.retired(false)))
    assertEquals(latest(reopened, live.last.key), Some(live.last))
    assertEquals(latest(reopened, held.head.key), Some(held.head))
    println(s"ClickHouse pieces sweep page: $budget examinations in $elapsed ms (load $load)")
  }}

  test("lease expiry and a newer ingest head do not end a terminal claim, but a staging rewrite after seek does") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val seam = new Gate
    val store = opened(fixture, engine, seam)
    initialize(store, engine)
    val req = request(dense(2), None, 0)
    store.ingest(owner, req)
    val claim = store.claim(catalog.knownProfiles, ClaimScope.Owner(owner), 300).get
    val cut = new IllegalStateException("before the native switch")
    seam.before = name => if (name == Units.PublishSwitch) throw cut
    assert(intercept[IllegalStateException](store.publishProblems(claim, new SyntheticRows(claim, 1, 1, config.embedding.dimensions))) eq cut)
    seam.before = _ => ()
    val staged = store.reading(view => SGenRow.value(view.get(SGen.name, SGenRow.key(claim.jobId, claim.runId)).get))
    val k = Key(claim.sessionId, staged.generation)
    val before = sealedAttempt(store, k, 1, i => claimed(claim, ClickHousePiecesSwitch.basis(None, staged), 1, Some(i)), None)
    val initial = status(store, before)
    store.ingest(owner, request(dense(3), Some(req.source), 1))
    def move(f: (StoredJob, Long) => StoredJob): Unit = store.writing { view =>
      val j = JobRows.value(Job, view.get(Job.name, Job.key(claim.jobId)).get.body)
      assertEquals(j.state, JobState.Running)
      JobRows.put(view, f(j, view.stamp))
    }
    move((j, stamp) => j.copy(until = Some(ClickHouseJobTimes.fromMillis(stamp - 1L))))
    assert(store.reading(view => SrcRow.value(view.get(Src.name, Src.key(k.session)).get).head) > claim.revision)
    val work = sweep(store)
    work.pass()
    assertEquals(latest(store, k), Some(before))
    assertEquals(status(store, before), initial)
    seam.before = name => if (name == ClickHousePiecesSweep.SettleUnit) {
      seam.before = _ => ()
      store.writing(_.put(SGenRow.row(staged.copy(invalidations = Math.incrementExact(staged.invalidations)))))
    }
    work.pass()
    assertEquals(latest(store, k), Some(before.retired(true)))
    assertEquals(intercept[RetrievalError](status(store, before)).code, "stale-claim")
    assertEquals(queue(store).items, 2L)
  }}

  test("detach and recreate leaves the new life and installed receipt intact; a retired incumbent anchor can be reused") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val seam = new Gate
    val store = opened(fixture, engine, seam)
    initialize(store, engine)
    val k = key(1)
    val base = pendingFill(k, 1).binding.copy(count = 1)
    val old = sealedAttempt(store, k, 1, i => base.copy(indexed = Some(i)), None)
    store.searchUnits.get.write((_, pieces, _) => pieces.purgeManifest(k.session.toString, old.stage.get.incarnation))
    val fresh = sealedAttempt(store, k, 2, i => base.copy(indexed = Some(i)), None)
    store.writing(_.put(source(k, Some(k.candidate))))
    val goodKey = key(2)
    val good = sealedFill(store, goodKey)
    val installed = store.searchUnits.get.writeJoined { (view, _, pieces, _) =>
      val receipt = Receipt.Installed(pieces.installStage(good.stage.get)(Some(good.authority)))
      ClickHousePiecesJournal.write(view).switched(good, receipt)
      good.copy(receipt = Some(receipt))
    }
    val goodHead = readPieces(store)(_.manifestHead(goodKey.session.toString))
    val freshStage = status(store, fresh)
    val before = queue(store)
    val work = sweep(store)
    work.pass()
    assertEquals(queue(store), before)
    assertEquals(status(store, fresh), freshStage)
    assertEquals(store.reading(ClickHousePiecesJournal.read(_).history(k)), Vector(fresh))
    assertEquals(latest(store, goodKey), Some(installed))
    assertEquals(readPieces(store)(_.manifestHead(goodKey.session.toString)), goodHead)
    seam.before = name => if (name == ClickHousePiecesSweep.SettleUnit) {
      seam.before = _ => ()
      store.writing(_.put(source(k, Some(UUID.randomUUID()))))
    }
    work.pass()
    val anchor = fresh.retired(true)
    assertEquals(latest(store, k), Some(anchor))
    val replacement = sealedAttempt(store, k, 3, i => base.copy(indexed = Some(i)), Some(anchor))
    assertEquals(store.reading(ClickHousePiecesJournal.read(_).history(k)), Vector(replacement))
    assertEquals(status(store, replacement), freshStage)
  }}

  test("the complete retirement block fits at its measured size and refuses whole at one fewer row") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val store = opened(fixture, engine, UnitSeam.none)
    initialize(store, engine)
    val a = sealedFill(store, key(1))
    val start = wire.requests.size
    val (_, elapsed) = measured(sweep(store).pass())
    val blocks = wire.requests.drop(start).map(Sent.of).collect { case c: Sent.Commit => c }
    assertEquals(blocks.size, 1)
    val block = blocks.head
    assertEquals(latest(store, a.key), Some(a.retired(true)))
    assertEquals(queue(store).items, 2L)
    val bound = block.rows.size - 1
    val b = sealedFill(store, key(2))
    val initial = (slot(fixture), latest(store, b.key), status(store, b), queue(store))
    val (smallEngine, smallLimits) = fixture.configured(c => c.copy(units = c.units.copy(rows = bound)))
    val small = opened(smallEngine, UnitSeam.none, smallLimits)
    val (refusal, refusedIn) = measured(typed(sweep(small).pass()))
    assertEquals(refusal, Left(StorageFailureClass.UnitTooLarge))
    val reopened = opened(fixture, fixture.engine(), UnitSeam.none)
    assertEquals((slot(fixture), latest(reopened, b.key), status(reopened, b), queue(reopened)), initial)
    sweep(reopened).pass()
    assertEquals(latest(reopened, b.key), Some(b.retired(true)))
    assertEquals(queue(reopened).items, 4L)
    val bytes = Measure.HeaderBytes + block.rows.tail.map { json =>
      val row = json.hcursor
      def text(field: String): String = row.get[String](field).toOption.get
      def strings(field: String): Vector[String] = row.get[Vector[String]](field).toOption.get
      Measure.of(Row(text("kind"), text("key"), text("body"),
        Columns.empty.copy(s1 = text("s1"), s2 = text("s2"), a1 = strings("a1"), a2 = strings("a2"))))
    }.sum
    println(s"ClickHouse pieces retirement: ${block.rows.size} row versions including header, $bytes measured bytes, ${block.request.body.length} wire bytes in $elapsed ms; refused at $bound rows in $refusedIn ms (load $load)")
  }}

  test("an unknown answer is surfaced whether the block landed or not; a later pass observes exactly one retirement") { ClickHouseFixture { fixture =>
    val engine = fixture.over(clock.wrap(subject = false), short)
    val store = opened(fixture, engine, UnitSeam.none)
    initialize(store, engine)
    val (other, proxy) = clockedProxy(fixture, short, subject = true)
    val settling = new Gate
    // A held pass is one whose proxy holds an armed fault.
    settling.before = name => if (name == ClickHousePiecesSweep.SettleUnit && proxy.unused > 0) clock.held()
    val troubled = opened(fixture, other, settling)
    val work = sweep(troubled)
    val a = sealedFill(store, key(1))
    val b = pendingFill(key(2), 1)
    val landed = new CountDownLatch(1)
    val now = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => landed.countDown()))
    proxy.arm(FaultProxy.commit, Fault.Pause(now, release))
    val (_, first) = UploadHooks.started("lost-sweep-reply")(typed(work.pass()))
    try {
      ClickHouseFixture.arriving(landed, first, munitTimeout)
      assertEquals(ClickHouseFixture.ended(first, munitTimeout), Left(StorageFailureClass.OutcomeUnknown))
      assertEquals(latest(store, a.key), Some(a.retired(true)))
      assertEquals(queue(store).items, 2L)
    } finally release.countDown()
    val previous = slot(fixture)
    work.pass()
    assertEquals(slot(fixture), previous)
    assertEquals(queue(store).items, 2L)

    seed(store, b)
    val parked = new CountDownLatch(1)
    val deliver = new CountDownLatch(1)
    proxy.arm(FaultProxy.commit, Fault.Pause(parked, deliver))
    val (_, second) = UploadHooks.started("sweep-in-flight")(typed(work.pass()))
    try {
      ClickHouseFixture.arriving(parked, second, munitTimeout)
      assertEquals(ClickHouseFixture.ended(second, munitTimeout), Left(StorageFailureClass.OutcomeUnknown))
      assertEquals(latest(store, b.key), Some(b))
    } finally deliver.countDown()
    work.pass()
    assertEquals(latest(store, b.key), Some(b.retired(false)))
    assertEquals(queue(store).items, 2L)
  }}
}
