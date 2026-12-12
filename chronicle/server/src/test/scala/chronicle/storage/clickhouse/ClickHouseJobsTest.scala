package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, Fault, FaultProxy, Wire, WireAnswer, WireRequest, WriteView}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** A case's two places around the units of a claimed job's operations (`UnitSeam`): `before` runs when an operation
  * is about to make its unit, after whatever it read or staged first; `inside` when that unit has opened, after its
  * opening read and before its work. */
private[clickhouse] final class UnitGate extends UnitSeam {
  @volatile var before: String => Unit = _ => ()
  @volatile var inside: String => Unit = _ => ()
  def unit[A](name: String, work: WriteView => A): WriteView => A = { before(name); view => { inside(name); work(view) } }
  def left(name: String): Unit = ()
}
/** A wire whose opening reads tell the server's clock `shift` milliseconds later than the server does: an engine over
  * it is a process that reads the store's clock at another instant, while this process's own clock stays where it is. */
private[clickhouse] final class ShiftedClock(inner: Wire, shift: AtomicLong) extends Wire {
  def send(request: WireRequest): WireAnswer = {
    val answer = inner.send(request)
    if (ClickHouseFixture.named(request) != "opening read" || answer.status != 200) answer else {
      val row = io.circe.parser.parse(new String(answer.body, java.nio.charset.StandardCharsets.UTF_8)).toOption.flatMap(_.asObject).getOrElse(throw new AssertionError("the opening read is one row"))
      val stamp = row("stamp").flatMap(value => value.asNumber.flatMap(_.toLong).orElse(value.asString.flatMap(_.toLongOption))).getOrElse(throw new AssertionError("the opening read tells a stamp"))
      answer.copy(body = (Json.fromJsonObject(row.add("stamp", Json.fromString((stamp + shift.get).toString))).noSpaces + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8))
    }
  }
}

/** Empty revisions, with the same live-head and unfinished-job rows as ingest, planted in batches. No content is
  * staged: these cases take a revision but do not index it. */
private[clickhouse] object ClaimPopulation {
  def plant(storage: ClickHouseStorage, request: IngestRequest, jobs: Vector[StoredJob]): Unit = {
    val envelope = Wire.parse(EpochWriter.envelope(request))
    val described = RevRow.described(request)
    jobs.grouped(512).foreach { batch => storage.writing { view =>
      batch.foreach { job =>
        val digest = Wire.hash(job.source.toString)
        view.put(SourceRow.row(job.owner, digest, job.source))
        view.put(SrcRow.row(StoredSource(job.source, job.owner, digest, job.revision, job.source, None, false)))
        view.put(SrcByRow.row(HeadDescription(job.owner, job.source, job.revision, 0, None, "")))
        view.put(RevRow.row(StoredRevision(job.source, job.revision, job.run, job.source, 0, 0, 0, 0, 0, Nil,
          java.util.HexFormat.of().formatHex(MessageChain.initial), None, None, described, envelope)))
        JobRows.queued(view, job)
      }
    }}
  }
  def job(id: Int, source: Int, owner: String, profile: String, waiting: Long): StoredJob =
    StoredJob(new UUID(0L, id.toLong), new UUID(1L, source.toLong), owner, 1, profile, JobState.Queued, 0L,
      new UUID(2L, id.toLong), 0, None, None, None, 0, None, 0L, 0L, Some(JobWait.fromMicros(waiting)), Some(false), 0)
}

/** Jobs on the ClickHouse storage (slice A2 of the design): what stands in the place of PostgreSQL's row locks, and
  * what only this store has. Two engines on one database are two processes: of two claims at once one holds the job
  * and the other is refused for the other writer; a unit that another writer overtook after its opening read is
  * refused whole, and a claim that read before another unit decides again at its own head; a unit whose outcome is
  * unknown is whole or absent, and the same call made again finds which; a value staged for a unit that never
  * committed is named by no row; a lease is judged at a unit's read and by the server at its commit; a hold is the
  * store's state and is judged by the store's clock, whichever process reads it; the ledger of a job's new run is its
  * own. What every store has of these operations is the contract suites', whose ClickHouse legs run the cases this
  * storage has the parts for; the rule of a claim over generated queues is ClickHouseClaimRuleTest's. */
final class ClickHouseJobsTest extends munit.FunSuite with SessionReadsFixtures with ClickHouseContentFixtures {
  protected def adapter: StoreAdapter = ClickHouseAdapter
  override val munitTimeout: Duration = 3.minutes
  private val profiles: Set[String] = IndexProfileCatalog.current(config).knownProfiles
  private def owned(storage: ClickHouseStorage, owner: String = "a", lease: Int = 300): Option[Claim] = storage.claim(profiles, ClaimScope.Owner(owner), lease)
  private def gated(fixture: ClickHouseFixture, engine: ClickHouseEngine): (ClickHouseStorage, UnitGate) = { val gate = new UnitGate; fixture.storage(engine, config, fixture.limits, gate) -> gate }
  private def key(claim: Claim, window: Int, content: Boolean = false): CheckpointKey = {
    val of = IndexCheckpoints.key(claim, IndexingStage.Annotation, window, 0, "synthetic-policy", Json.fromInt(window))
    if (content) of.copy(contentHash = Some(IndexCheckpoints.hash(Json.arr(Json.fromString("synthetic content"), Json.fromInt(window))))) else of
  }
  private val value = Json.obj("accepted" -> Json.fromString("synthetic"))
  /** The class of the store's failure that `body` ends with, or its answer. */
  private def tried[A](body: => A): Either[StorageFailureClass, A] = try Right(body) catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get) }
  /** The rows of `ch_values` under stages that a row of `control` names, and under stages that none names. */
  private def values(fixture: ClickHouseFixture): (Long, Long) = {
    val named = fixture.db.rows("SELECT s1 AS stage FROM control WHERE kind IN ('ch.ckpt', 'ch.partial') AND s1 != ''").map(_.text("stage")).toSet
    val staged = fixture.db.rows("SELECT stage, count() AS rows FROM ch_values GROUP BY stage").map(row => row.text("stage") -> row.whole("rows"))
    (staged.filter(found => named(found._1)).map(_._2).sum, staged.filterNot(found => named(found._1)).map(_._2).sum)
  }

  test("two workers of one process never hold one job: claims of both orders made at once take each job once, and every claim holds its job") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val jobs = (0 until 18).map(index => storage.ingest(List("a", "b", "c")(index % 3), Fixtures.snapshot()).jobId).toList
    val claims = new ConcurrentLinkedQueue[Claim]
    val workers = (0 until 6).map { worker =>
      UploadHooks.started(s"worker-$worker") {
        var idle = 0
        while (idle < 2) {
          val taken = if (worker % 2 == 0) storage.claim(profiles, ClaimScope.AllOwners, 300) else storage.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(worker / 2, 1, 1)) match {
            case ClaimOutcome.Claimed(claim) => Some(claim)
            case ClaimOutcome.Idle => None
            case ClaimOutcome.Contended => throw new AssertionError("a claim of this storage was contended")
          }
          taken.fold(idle += 1) { claim => claims.add(claim); idle = 0 }
        }
      }
    }
    workers.foreach((_, task) => task.get(2, TimeUnit.MINUTES))
    val taken = claims.asScala.toList
    assertEquals(taken.map(_.jobId).sortBy(_.toString), jobs.sortBy(_.toString), "each job once")
    assertEquals(taken.map(claim => (claim.fence, jobOf(storage, claim.jobId).attempts)).distinct, List((1L, 1)))
    assert(taken.forall(claim => storage.renew(claim, 300)), "every claim is current")
  }}

  test("two engines claiming at once never hold one job: each job has one holder, the claim whose block came second was refused for the other writer and took nothing, and made again it takes another job or none") { ClickHouseFixture { fixture =>
    val storages = List(started(fixture), fixture.storage(fixture.engine(), config))
    val jobs = (0 until 12).map(index => storages.head.ingest(List("a", "b", "c")(index % 3), Fixtures.snapshot()).jobId).toList
    val claims = new ConcurrentLinkedQueue[(Int, Claim)]; val refused = new AtomicInteger(0)
    val workers = storages.zipWithIndex.map { (storage, process) =>
      UploadHooks.started(s"process-$process") {
        var idle = 0
        while (idle < 2) tried(storage.claim(profiles, ClaimScope.AllOwners, 300)) match {
          case Left(StorageFailureClass.ConflictWithWriter) => refused.incrementAndGet()
          case Left(other) => throw new AssertionError(s"a claim failed $other")
          case Right(Some(claim)) => claims.add(process -> claim); idle = 0
          case Right(None) => idle += 1
        }
      }
    }
    workers.foreach((_, task) => task.get(2, TimeUnit.MINUTES))
    val taken = claims.asScala.toList
    assertEquals(taken.map(_._2.jobId).sortBy(_.toString), jobs.sortBy(_.toString), s"each job once (${refused.get} claims refused for the other writer)")
    assertEquals(jobs.map(id => { val job = jobOf(storages.head, id); (job.state, job.fence, job.attempts) }).distinct, List((JobState.Running, 1L, 1)))
    assert(taken.forall((process, claim) => storages(1 - process).renew(claim, 300)), "every claim is current, whichever engine asks")
  }}

  /** `storage`'s claim for owner a, the unit of its take held after its opening read while `meanwhile` runs. */
  private def overtaken(storage: ClickHouseStorage, gate: UnitGate)(meanwhile: => Unit): Either[StorageFailureClass, Option[Claim]] = {
    val (reached, release) = (new CountDownLatch(1), new CountDownLatch(1))
    gate.inside = name => if (name == Units.Claim) { reached.countDown(); Engines.await(release) }
    val (_, pending) = UploadHooks.started("held-claim")(tried(owned(storage)))
    try { Engines.await(reached); gate.inside = _ => (); meanwhile } finally release.countDown()
    UploadHooks.outcome(pending)
  }
  test("a claim's unit held after its opening read while another engine claims the job is refused for the other writer and has taken nothing; made again it finds the job taken") { ClickHouseFixture { fixture =>
    val other = started(fixture); val (storage, gate) = gated(fixture, fixture.engine())
    val receipt = other.ingest("a", Fixtures.snapshot())
    var winner = Option.empty[Claim]
    assertEquals(overtaken(storage, gate) { winner = owned(other) }, Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(winner.map(claim => (claim.jobId, claim.fence)), Some((receipt.jobId, 1L)))
    assertEquals({ val job = jobOf(other, receipt.jobId); (job.state, job.fence, job.attempts) }, (JobState.Running, 1L, 1), "one take, the first")
    assertEquals(owned(storage), None)
    assert(storage.renew(winner.get, 300) && other.renew(winner.get, 300))
  }}
  test("a claim's unit held after its opening read while another engine stores the source's next revision is refused and has taken nothing; made again it takes the head's job, and the older one has ended superseded") { ClickHouseFixture { fixture =>
    val other = started(fixture); val (storage, gate) = gated(fixture, fixture.engine())
    val request = Fixtures.snapshot(); val older = other.ingest("a", request)
    var head = Option.empty[IngestReceipt]
    assertEquals(overtaken(storage, gate) { head = Some(other.ingest("a", again(request, 1))) }, Left(StorageFailureClass.ConflictWithWriter))
    assertEquals({ val job = jobOf(other, older.jobId); (job.state, job.error, job.attempts) }, (JobState.Failed, Some(Jobs.supersededRevision), 0))
    assertEquals(owned(storage).map(claim => (claim.jobId, claim.revision)), head.map(receipt => (receipt.jobId, 2)))
  }}
  test("a claim's unit held after its opening read while another engine disables the owner is refused and has taken nothing; made again it asks no one, and the job waits as it was") { ClickHouseFixture { fixture =>
    val other = started(fixture); val (storage, gate) = gated(fixture, fixture.engine())
    val receipt = other.ingest("a", Fixtures.snapshot()); val queued = jobOf(other, receipt.jobId)
    assertEquals(overtaken(storage, gate)(store(other).disable("a")), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(owned(storage), None)
    assertEquals(jobOf(other, receipt.jobId), queued)
    store(other).enable("a")
    assertEquals(owned(storage).map(_.jobId), Some(receipt.jobId))
  }}
  test("a claim whose read found a job decides again in its unit: when, between the two, another worker of the process takes the job, a newer revision supersedes it, or its owner is disabled, the unit takes nothing of what the read found") { ClickHouseFixture { fixture =>
    val (storage, gate) = gated(fixture, fixture.engine()); storage.start(declared(), _ => ())
    /** A claim for owner a whose take waits, after the claim's read, until `meanwhile` ran on the same engine. */
    def between(meanwhile: => Unit): Option[Claim] = {
      val once = new AtomicBoolean(true)
      gate.before = name => if (name == Units.Claim && once.getAndSet(false)) meanwhile
      try owned(storage) finally gate.before = _ => ()
    }
    val first = storage.ingest("a", Fixtures.snapshot())
    var winner = Option.empty[Claim]
    assertEquals(between { winner = owned(storage) }, None, "the job is another worker's")
    assertEquals((winner.map(_.jobId), jobOf(storage, first.jobId).fence), (Some(first.jobId), 1L))
    storage.fail(winner.get, AnnotationAttempts.exhaustedCode)
    val request = Fixtures.snapshot(); val older = storage.ingest("a", request)
    var head = Option.empty[IngestReceipt]
    assertEquals(between { head = Some(storage.ingest("a", again(request, 1))) }.map(_.jobId), head.map(_.jobId), "the head's job, not the one the read found")
    assertEquals(jobOf(storage, older.jobId).state, JobState.Failed)
    val last = storage.ingest("b", Fixtures.snapshot())
    val once = new AtomicBoolean(true)
    gate.before = name => if (name == Units.Claim && once.getAndSet(false)) store(storage).disable("b")
    assertEquals(owned(storage, "b"), None, "its owner is no longer asked")
    assertEquals(jobOf(storage, last.jobId).state, JobState.Queued)
  }}

  test("a claim whose block landed while its answer was lost, the server away beyond the unit's deadline, is told an unknown outcome: the job is taken once, under a fence no caller holds; the claim made again takes nothing while that lease lasts, and takes the job with a second attempt once it has ended") { ClickHouseFixture { fixture =>
    val steady = started(fixture)
    val (engine, proxy) = fixture.proxied(Engines.Units.copy(duration = 2.seconds))
    val storage = fixture.storage(engine, config)
    val receipt = steady.ingest("a", Fixtures.snapshot()); val before = slots(fixture)
    val killed = new CountDownLatch(1)
    proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { fixture.db.server.kill(); killed.countDown() }))
    val (_, pending) = UploadHooks.started("claim-in-doubt")(tried(owned(storage)))
    Engines.await(killed)
    assertEquals(UploadHooks.outcome(pending), Left(StorageFailureClass.OutcomeUnknown))
    fixture.db.server.start()
    assertEquals({ val job = jobOf(steady, receipt.jobId); (job.state, job.fence, job.attempts, slots(fixture)) }, (JobState.Running, 1L, 1, before + 1))
    assertEquals((owned(storage), owned(steady), slots(fixture), proxy.unused), (None, None, before + 1, 0))
    // Through the engine that the restart found with a commit in doubt: it registered anew when it resolved it.
    store(storage).advance(301.seconds)
    assertEquals(owned(storage).map(claim => (claim.jobId, claim.fence, jobOf(steady, claim.jobId).attempts)), Some((receipt.jobId, 2L, 2)))
  }}
  test("an acceptance whose block landed while its answer was lost is told an unknown outcome; the same acceptance made again finds the work accepted and writes nothing more, and the run reads the decision") { ClickHouseFixture { fixture =>
    val steady = started(fixture)
    val (engine, proxy) = fixture.proxied(Engines.Units.copy(duration = 2.seconds))
    val storage = fixture.storage(engine, config)
    val receipt = steady.ingest("a", Fixtures.snapshot()); val claim = owned(steady).get; val selected = key(claim, 0, content = true)
    assertEquals(steady.reserveAnnotation(claim, selected), AnnotationReservation.Reserved(1))
    val before = slots(fixture)
    val killed = new CountDownLatch(1)
    proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { fixture.db.server.kill(); killed.countDown() }))
    val (_, pending) = UploadHooks.started("acceptance-in-doubt")(tried(storage.acceptAnnotation(claim, selected, 1, 0, value)))
    Engines.await(killed)
    assertEquals(UploadHooks.outcome(pending), Left(StorageFailureClass.OutcomeUnknown))
    fixture.db.server.start()
    val left = store(steady).written(receipt.jobId)
    assertEquals((slots(fixture), store(steady).ledger(receipt.jobId, 0), store(steady).acceptedParts(receipt.jobId, IndexingStage.Annotation)), (before + 1, List(LedgerRecord(None, false, Some(0))), 1))
    storage.acceptAnnotation(claim, selected, 1, 0, value)
    assertEquals((slots(fixture), store(steady).written(receipt.jobId), proxy.unused), (before + 1, left, 0), "the repeat compares and writes no block")
    assertEquals((steady.windowWork(claim, selected), steady.checkpoint(claim, selected)), (Some(WindowWork.Accepted(value)), Some(value)))
    // The value staged for the repeat is named by no row; the first one's is the checkpoint's.
    assertEquals(values(fixture), (1L, 1L))
    assertEquals(intercept[DomainError](storage.acceptAnnotation(claim, selected, 1, 0, Json.obj("accepted" -> Json.fromString("another")))).code, "internal", "accepted work is immutable")
  }}
  test("the server is killed after an accepted value was staged and before its unit: the store is unavailable to the acceptance and nothing names the staged value; once the server is back the acceptance made again keeps the decision") { ClickHouseFixture { fixture =>
    val steady = started(fixture); val (storage, gate) = gated(fixture, fixture.engine())
    val receipt = steady.ingest("a", Fixtures.snapshot()); val claim = owned(steady).get; val selected = key(claim, 0)
    assertEquals(steady.reserveAnnotation(claim, selected), AnnotationReservation.Reserved(1))
    val before = (slots(fixture), store(steady).written(receipt.jobId))
    val once = new AtomicBoolean(true)
    // The value's rows were acknowledged before the unit is made: the server goes away between the two.
    gate.before = name => if (name == Units.AcceptAnnotation && once.getAndSet(false)) { assertEquals(values(fixture), (0L, 1L)); fixture.db.server.kill() }
    assertEquals(tried(storage.acceptAnnotation(claim, selected, 1, 0, value)), Left(StorageFailureClass.Unavailable))
    fixture.db.server.start()
    assertEquals((slots(fixture), store(steady).written(receipt.jobId), values(fixture)), (before._1, before._2, (0L, 1L)))
    assertEquals(steady.windowWork(claim, selected), None)
    // This engine had written nothing before: it registers with the server that is there now. (An engine whose
    // registration went with the server is refused its next block once, and nothing of that unit exists either.)
    storage.acceptAnnotation(claim, selected, 1, 0, value)
    assertEquals((slots(fixture), steady.checkpoint(claim, selected), values(fixture)), (before._1 + 1, Some(value), (1L, 1L)))
  }}

  test("a hold is the store's state, judged by the store's clock of the unit that reads it: an engine whose opening reads tell a later time takes a held job that an engine at the server's time passes by, and a hold recorded through it ends that much later; no process's clock is asked") { ClickHouseFixture { fixture =>
    val steady = started(fixture)
    val shift = new AtomicLong(0L)
    val later = fixture.storage(fixture.over(new ShiftedClock(_, shift)), config)
    val receipt = steady.ingest("a", Fixtures.snapshot())
    val first = owned(steady).get
    val delay = Jobs.transientBackoff.delay(1)
    val before = store(steady).now
    val TransientOutcome.Held(1, end) = steady.holdTransient(first, None, Deadline.now + 30.seconds): @unchecked
    val after = store(steady).now
    assert(!end.isBefore(before.plusMillis(delay.toMillis)) && !end.isAfter(after.plusMillis(delay.toMillis)), s"a hold of $delay recorded between $before and $after ends $end")
    // Another engine, another process: the hold is there for it, and its end is judged by the clock its unit read.
    assertEquals((owned(later), owned(steady)), (None, None), "held for every engine")
    shift.set(delay.toMillis + 1000L)
    assertEquals(owned(steady), None, "an engine at the server's time passes the held job by")
    val taken = owned(later).getOrElse(fail("an engine whose unit reads a time after the hold's end takes the job"))
    assertEquals((taken.jobId, taken.fence), (receipt.jobId, first.fence + 1))
    // A hold recorded by that engine is counted from the time its unit read, not from this process's clock.
    val moment = store(steady).now
    val TransientOutcome.Held(2, next) = later.holdTransient(taken, None, Deadline.now + 30.seconds): @unchecked
    val expected = moment.plusMillis(shift.get + Jobs.transientBackoff.delay(2).toMillis)
    assert(!next.isBefore(expected) && !next.isAfter(expected.plusSeconds(30)), s"a hold recorded at a store's time ${shift.get} ms ahead ends $next, expected from $expected")
    assertEquals(jobOf(steady, receipt.jobId).until, Some(ClickHouseJobTimes.micros(next)))
  }}

  test("a lease is judged at a unit's read and by the server at its commit: a renewal, a progress report and an accepted value whose claim's lease ends inside their unit leave nothing, and say what they say to a claim that is no longer current") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val (storage, gate) = gated(fixture, engine); storage.start(declared(), _ => ())
    val view = store(storage)
    def expiring(operation: String)(run: Claim => Any): (Any, StoredJob, StoredJob) = {
      val receipt = storage.ingest("a", Fixtures.snapshot())
      val claim = owned(storage, lease = 6).get
      val leased = jobOf(storage, receipt.jobId)
      val entered = new AtomicBoolean(false)
      // The unit has read: the lease was valid at its stamp. It goes on once the store's clock has passed the lease's end.
      gate.inside = name => if (name == operation && entered.compareAndSet(false, true)) while (!view.now.isAfter(ClickHouseJobTimes.instant(leased.until.get))) Thread.sleep(50)
      val blocks = slots(fixture)
      var answer: Any = null
      val statements = sent(wire) { answer = try run(claim) catch { case refused: DomainError => refused.code } finally gate.inside = _ => () }
      assert(entered.get, s"the unit of $operation ran")
      // The unit found the lease valid and sent its block, which the server refused: no slot was written.
      assertEquals((statements.count(_ == "block"), slots(fixture)), (1, blocks), s"$operation: $statements")
      val left = jobOf(storage, receipt.jobId)
      // The same call once a unit's read finds the lease ended: the same answer, and no block is sent.
      val late = sent(wire) { assertEquals(try run(claim) catch { case refused: DomainError => refused.code }, answer, s"$operation after the lease's end") }
      assert(!late.contains("block") && jobOf(storage, receipt.jobId) == left, s"$operation after the lease's end: $late")
      storage.fail(owned(storage).getOrElse(fail("the lease has ended: the job is claimable")), AnnotationAttempts.exhaustedCode)
      (answer, leased, left)
    }
    val before = slots(fixture)
    val (renewed, leased, left) = expiring(Units.Renew)(storage.renew(_, 300))
    assertEquals((renewed, left), (false, leased), "a renewal that lost its claim says so")
    val (reported, _, unreported) = expiring(Units.Progress)(storage.progress(_, 1, 3))
    assertEquals((reported, unreported.completed, unreported.total), (false, 0, None))
    val (accepted, _, _) = expiring(Units.Checkpoint)(claim => storage.checkpoint(claim, key(claim, 0), value))
    assertEquals(accepted, "stale-claim")
    assertEquals(values(fixture), (0L, 2L), "the values staged for the refused unit and for the call after it are named by no row")
    // Each of the three jobs: an ingest, a claim, the reclaim and its failure record; nothing of the refused units.
    assertEquals(slots(fixture), before + 3 * 4)
  }}

  test("the ledger and the kept parts of a window are a run's own: after a rebuild has queued a job again under a new run without advancing its retry epoch, the new run's window starts an empty ledger and loads no partial, and the old run's rows are as they were") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    val receipt = storage.ingest("a", Fixtures.snapshot())
    val first = owned(storage).get; val selected = key(first, 0, content = true)
    assertEquals(storage.reserveAnnotation(first, selected, false), AnnotationReservation.Reserved(1))
    val kept = ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "synthetic goal", Nil)))
    val partial = AnnotationPartial(kept, 4, 2, 1, Vector(2), UUID.randomUUID())
    assertEquals(storage.continueAnnotation(first, selected, 1, partial), 1)
    assertEquals(storage.reserveAnnotation(first, selected, true), AnnotationReservation.Reserved(2))
    assertEquals(storage.rejectAnnotation(first, selected, 2, "annotation-partition-incomplete", true), 2)
    storage.loadPartial(first, selected) match {
      case PartialLoad.Found(stored, ledger, active) =>
        assertEquals((stored.kept.map(Wire.parse), stored.keptHash, stored.coveredFragments, stored.stops, ledger.map(_.attempt), active), (Some(partial.keptJson), Some(partial.keptHash), Some("2"), Some("{2}"), Vector(1, 2), Some(partial.chain)))
      case other => fail(s"the run's partial is found: $other")
    }
    storage.fail(first, AnnotationAttempts.exhaustedCode, IndexingStage.Annotation)
    val old = (view.ledger(receipt.jobId, 0), view.partials(receipt.jobId), view.chainMarkers(receipt.jobId))
    assertEquals(old, (List(LedgerRecord(Some(AnnotationAttempts.continuedReason), true, None), LedgerRecord(Some("annotation-partition-incomplete"), false, None)),
      List(PartialRecord(0, 2, 1, List(2), partial.chain, 1)), List(Some(partial.chain))))
    // The rebuild's write of an existing job (ReindexCohort): a new run under a new fence, queued anew; the retry epoch stays.
    val rebuilt = UUID.randomUUID()
    storage.writing { rows =>
      val job = JobRows.value(JobRows.kind, rows.get(JobRows.kind.name, JobRows.kind.key(receipt.jobId)).get.body)
      JobRows.put(rows, job.copy(state = JobState.Queued, attempts = 0, fence = job.fence + 1, run = rebuilt, until = None, consecutive = 0, error = None, failureStage = None, completed = 0, total = None,
        waitingSince = Some(JobWait.fromMillis(rows.stamp)), bulk = Some(true)))
    }
    val next = owned(storage).get
    assertEquals((next.jobId, next.runId, jobOf(storage, receipt.jobId).retryEpoch), (receipt.jobId, rebuilt, 0L))
    val other = key(next, 0, content = true).copy(inputHash = Wire.hash("the window's input under the new run"))
    assertEquals(storage.loadPartial(next, other), PartialLoad.Missing(0))
    assertEquals(storage.reserveAnnotation(next, other, false), AnnotationReservation.Reserved(1))
    assertEquals(storage.rejectAnnotation(next, other, 1, "annotation-partition-range", false), 1)
    assertEquals(view.ledger(receipt.jobId, 0).size, 3)
    assertEquals((view.partials(receipt.jobId), view.chainMarkers(receipt.jobId)), (old._2, old._3), "the old run's rows are as they were")
  }}

  for (waiting <- List(false, true)) test(s"a worker reclaims more than 4,096 expired heads without a job-key ceiling (waiting=$waiting)") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val scope = ClaimScope.Owner("a")
    val lane = ClaimLane.of(2, 1, 1)
    val now = store(storage).now
    val count = 4097
    val jobs = (1 to count).toVector.map { i =>
      val source = if (i == count) 1 else if (i == count - 1) count else i + 1
      val age = ClickHouseJobTimes.micros(now.minusSeconds(if (i == count) 20L else if (i == count - 1) 30L else 10L))
      ClaimPopulation.job(if (waiting && i >= count - 1) 2 * count - 1 - i else i, source, "a", config.profile, age).copy(state = JobState.Running, fence = 3, attempts = 1,
        until = Some(ClickHouseJobTimes.micros(now.minusSeconds(60))), completed = 1, total = Some(2))
    }
    ClaimPopulation.plant(storage, Fixtures.snapshot().copy(messages = Nil, files = Nil), jobs)
    val sources = jobs.map(job => job.source -> ClaimRule.Source(job.source, job.owner, job.revision, true)).toMap
    val pair = List(ClaimRule.Pair("a", config.profile, 0L, 0L))
    var queue = ClaimRule.Queue(sources, jobs.map(_.ruled).toList, now)
    for (i <- 0 until 3) {
      val expected = (if (waiting) ClaimRule.waiting(queue, pair, lane, _ => true) else ClaimRule.today(queue, pair, LargeJobs.Admitted, _ => true)).taken.get
      if (i == 0) assertEquals(expected.job.id, jobs(if (waiting) count - 2 else count - 1).id)
      val actual = if (!waiting) storage.claim(profiles, scope, 300) else storage.claimInLane(profiles, scope, 300, lane) match {
        case ClaimOutcome.Claimed(claim) => Some(claim)
        case other => fail(s"the expired queue did not make progress: $other")
      }
      val claim = actual.getOrElse(fail("the expired queue did not make progress"))
      val old = jobs.find(_.id == expected.job.id).get
      assertEquals((claim.jobId, claim.runId, claim.fence, claim.facts), (old.id, old.run, old.fence + 1, expected.facts))
      val after = jobOf(storage, old.id)
      assertEquals(after, old.copy(fence = old.fence + 1, attempts = old.attempts + expected.charge, completed = 0, total = None, until = after.until))
      assert(after.until.exists(_ > ClickHouseJobTimes.micros(now)))
      queue = queue.without(List(expected.job))
    }
    val changed = jobs.map(job => job.id).toSet -- queue.jobs.map(_.id)
    val current = fixture.db.rows("SELECT argMax(body, seq) AS body FROM control WHERE kind = 'ch.job' GROUP BY key")
      .map(row => JobRows.value(JobRows.kind, row.text("body"))).filterNot(job => changed(job.id)).map(job => job.id -> job).toMap
    assertEquals(current, jobs.filterNot(job => changed(job.id)).map(job => job.id -> job).toMap)
  }}

  test("both claim orders distinguish an epoch-zero lease from an absent lease before selecting or exhausting") {
    for (waiting <- List(false, true)) ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val now = store(storage).now
      val lane = ClaimLane.of(2, 1, 1)
      val scope = ClaimScope.Owner("a")
      def job(i: Int): StoredJob = ClaimPopulation.job(i, i, "a", config.profile, ClickHouseJobTimes.micros(now.minusSeconds(60 - i)))
      def running(i: Int, attempts: Int, until: Option[Long]): StoredJob = job(i).copy(state = JobState.Running, fence = 3, attempts = attempts, until = until)
      val missing = running(1, 1, None)
      val epoch = running(2, 1, Some(0L))
      val spent = running(3, Jobs.attemptLimit, Some(0L))
      val missingSpent = running(4, Jobs.attemptLimit, None)
      val queued = job(5)
      val jobs = Vector(missing, epoch, spent, missingSpent, queued)
      ClaimPopulation.plant(storage, Fixtures.snapshot().copy(messages = Nil, files = Nil), jobs)
      val heads = jobs.map(job => job.source -> ClaimRule.Source(job.source, job.owner, job.revision, true)).toMap
      val pairs = List(ClaimRule.Pair("a", config.profile, 0L, 0L))
      val queue = ClaimRule.Queue(heads, jobs.map(_.ruled).toList, now)
      val plan = if (waiting) ClaimRule.waiting(queue, pairs, lane, _ => true) else ClaimRule.today(queue, pairs, LargeJobs.Admitted, _ => true)
      assertEquals((plan.taken.map(_.job.id), plan.exhausted.map(_.id)), (Some(epoch.id), List(spent.id)))
      val take = if (!waiting) storage.claim(profiles, scope, 300) else storage.claimInLane(profiles, scope, 300, lane) match {
        case ClaimOutcome.Claimed(claim) => Some(claim)
        case other => fail(s"the epoch-zero lease was not reclaimed: $other")
      }
      assertEquals(take.map(c => (c.jobId, c.fence, c.facts)), plan.taken.map(t => (t.job.id, epoch.fence + 1L, t.facts)))
      val current = jobOf(storage, epoch.id)
      assertEquals(current, epoch.copy(attempts = epoch.attempts + plan.taken.get.charge, fence = epoch.fence + 1L, until = current.until))
      assert(current.until.exists(_ > ClickHouseJobTimes.micros(now)))
      assertEquals(jobOf(storage, spent.id), spent.copy(state = JobState.Failed, fence = spent.fence + 1L, until = None, error = Some("lease-exhausted")))
      Vector(missing, missingSpent, queued).foreach(job => assertEquals(jobOf(storage, job.id), job))
    }
  }

  test("supersession deletes a combined window answer too large to read in one batch, in one block") { ClickHouseFixture { fixture =>
    val ready = started(fixture)
    val now = store(ready).now.toEpochMilli
    val jobs = (1 to 128).toVector.map { i =>
      val owner = if (i % 2 == 0) "a" else "b"
      ClaimPopulation.job(i, i, owner, config.profile, ClickHouseJobTimes.fromMillis(now)).copy(state = JobState.Running, fence = 3, attempts = 1,
        until = Some(ClickHouseJobTimes.fromMillis(now - 60000L)), kept = true)
    }
    val request = Fixtures.snapshot().copy(messages = Nil, files = Nil)
    ClaimPopulation.plant(ready, request, jobs)
    val heads = jobs.map(job => ClaimPopulation.job(128 + job.id.getLeastSignificantBits.toInt, job.source.getLeastSignificantBits.toInt,
      job.owner, job.profile, ClickHouseJobTimes.fromMillis(now)).copy(revision = 2, until = Some(ClickHouseJobTimes.fromMillis(now + 3600000L))))
    ClaimPopulation.plant(ready, request.copy(expectedRevision = 1), heads)
    val windows = jobs.flatMap { job =>
      val count = if (job.id.getLeastSignificantBits <= 64L) 3 else 1
      (0 until count).map(i => PartialRow.row(StoredWindow(job.id, job.run, job.retryEpoch, i, None, None)))
    }
    ready.writing(view => windows.foreach(view.put))
    val bytes = 512L * 1024
    val (engine, limits) = fixture.configured(_.copy(maxAnswerBytes = bytes))
    val storage = fixture.storage(engine, config, limits)
    val before = slots(fixture)
    assert(windows.take(192).map(Measure.of).sum > ponygirls.clickhouse.ReadLimits.of(bytes).answerBytes)
    assertEquals(storage.claim(profiles, ClaimScope.AllOwners, 300), None)
    assertEquals(slots(fixture), before + 1L)
    val written = block(fixture, before + 1L)
    assertEquals(written(PartialRow.kind.name).toSet, windows.map(_.key).toSet)
    assertEquals(written.valuesIterator.map(_.size).sum, windows.size + jobs.size * 4)
    val current = fixture.db.rows("SELECT argMax(body, seq) AS body FROM control WHERE kind = 'ch.job' GROUP BY key")
      .map(row => JobRows.value(JobRows.kind, row.text("body"))).map(job => job.id -> job).toMap
    assertEquals(current, (jobs.map(_.superseded.copy(kept = false)) ++ heads).map(job => job.id -> job).toMap)
  }}

  test("owner groups merge by the rule's step and unsigned source order, not by the first group's minimum") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val early = "0/%"; val late = "zz/%"
    val owners = early :: late :: (1 to 1201).map(i => s"filler-$i").toList
    owners.grouped(256).foreach { batch => storage.writing { rows =>
      batch.foreach { owner =>
        rows.put(UserRow.row(StoredUser(owner, owner, enabled = true, admin = false, credential = "")))
        rows.put(TargetRow.row(owner -> OwnerTarget(config.profile, 7L)))
      }
    }}
    val now = store(storage).now
    def job(id: Int, source: Int, owner: String, age: Long): StoredJob =
      ClaimPopulation.job(id, source, owner, config.profile, ClickHouseJobTimes.micros(now.minusSeconds(age)))
    val tied = job(1, 1, late, 10)
    val unclassified = job(2, 2, early, 100).copy(bulk = None)
    val jobs = Vector(tied, unclassified, job(3, 3, early, 20).copy(waitingSince = None),
      job(4, 4, late, 70).copy(bulk = Some(true)), job(5, 5, late, 80).copy(total = Some(2)), job(6, 6, early, 10))
    ClaimPopulation.plant(storage, Fixtures.snapshot().copy(messages = Nil, files = Nil), jobs)
    val heads = jobs.map(job => job.source -> ClaimRule.Source(job.source, job.owner, job.revision, true)).toMap
    val queue = ClaimRule.Queue(heads, jobs.map(_.ruled).toList, now)
    val asking = owners.sorted(using Claims.textOrder).map(ClaimRule.Pair(_, config.profile, 7L, 0L))
    val today = ClaimRule.today(queue, asking, LargeJobs.Admitted, _ => true).taken.get
    assertEquals(today.job.id, unclassified.id)
    assertEquals(storage.claim(profiles, ClaimScope.AllOwners, 300).map(c => (c.jobId, c.targetEpoch)), Some((today.job.id, today.pair.targetEpoch)))
    storage.writing(view => JobRows.put(view, unclassified))
    val lane = ClaimLane.of(2, 1, 1)
    val waiting = ClaimRule.waiting(queue, asking, lane, _ => true).taken.get
    assertEquals(waiting.job.id, tied.id)
    val taken = storage.claimInLane(profiles, ClaimScope.AllOwners, 300, lane)
    assertEquals(Some(taken).collect { case ClaimOutcome.Claimed(c) => (c.jobId, c.targetEpoch, c.facts) },
      Some((waiting.job.id, waiting.pair.targetEpoch, waiting.facts)))
  }}

  test("multi-page exhaustion and take refuse whole after a separate supersession; today leaves later owners alone") { ClickHouseFixture { fixture =>
    val ready = started(fixture)
    val view = store(ready)
    val request = Fixtures.snapshot()
    val older = ready.ingest("c", request)
    val claim = owned(ready, "c").get
    val window = key(claim, 0, content = true)
    assertEquals(ready.reserveAnnotation(claim, window, false), AnnotationReservation.Reserved(1))
    val partial = AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "synthetic goal", Nil))),
      4, 2, 1, Vector(2), UUID.randomUUID())
    assertEquals(ready.continueAnnotation(claim, window, 1, partial), 1)
    val head = ready.ingest("c", again(request, 1))
    val now = view.now
    view.plant(older.jobId)(_.copy(until = Some(now.minusSeconds(60))))
    view.plant(head.jobId)(_.copy(until = Some(now.plusSeconds(3600))))
    def initial(id: Int, owner: String): StoredJob = ClaimPopulation.job(id, id, owner, config.profile, ClickHouseJobTimes.micros(now))
    def spent(id: Int, owner: String): StoredJob = initial(id, owner).copy(state = JobState.Running, fence = 3,
      attempts = Jobs.attemptLimit, until = Some(ClickHouseJobTimes.micros(now.minusSeconds(60))))
    val exhaustion = (1 to Claims.RepairPage + 1).toVector.map(i => spent(i, "a"))
    val winner = initial(exhaustion.size + 1, "b")
    val later = spent(exhaustion.size + 2, "c")
    ClaimPopulation.plant(ready, request.copy(messages = Nil, files = Nil), exhaustion ++ Vector(winner, later))
    val former = jobOf(ready, older.jobId)
    val headJob = jobOf(ready, head.jobId)
    val before = (exhaustion ++ Vector(winner, later, former, headJob)).map(job => job.id -> job).toMap
    val heads = before.valuesIterator.filter(_.id != former.id).map(job => job.source -> ClaimRule.Source(job.source, job.owner, job.revision, true)).toMap
    val queue = ClaimRule.Queue(heads, before.valuesIterator.map(_.ruled).toList, now)
    val pairs = List("a", "b", "c").map(ClaimRule.Pair(_, config.profile, 0L, 0L))
    val expected = ClaimRule.today(queue, pairs, LargeJobs.Admitted, _ => true)
    assertEquals((expected.superseded.map(_.id), expected.exhausted.map(_.id).toSet, expected.taken.map(_.job.id)),
      (List(former.id), exhaustion.map(_.id).toSet, Some(winner.id)))

    val wire = new ConcurrentLinkedQueue[Int]
    // Exactly enough room for both exhaustion pages alone, but not the take in that same block.
    val scaled = fixture.over(inner => new Wire {
      def send(request: WireRequest): WireAnswer = {
        val answer = inner.send(request)
        if (ClickHouseFixture.named(request) == "statement: claim repairs" && answer.status == 200)
          wire.add(new String(answer.body, java.nio.charset.StandardCharsets.UTF_8).linesIterator.count(_.nonEmpty))
        answer
      }
    }, Engines.Units.copy(rows = 1 + 4 * exhaustion.size))
    val storage = fixture.storage(scaled, config)
    val blocks = slots(fixture)
    def current = fixture.db.rows("SELECT argMax(body, seq) AS body FROM control WHERE kind = 'ch.job' GROUP BY key")
      .map(row => JobRows.value(JobRows.kind, row.text("body"))).map(job => job.id -> job).toMap
    def poll() = storage.claim(profiles, ClaimScope.AllOwners, 300)
    assertEquals(tried(poll()), Left(StorageFailureClass.UnitTooLarge))
    assertEquals(wire.asScala.toList, List(1, Claims.RepairPage, 1), "one supersession, then two exhaustion pages")
    val superseded = before.updated(former.id, former.superseded.copy(kept = false))
    assertEquals((slots(fixture), current), (blocks + 1, superseded))
    assertEquals((view.partials(former.id), view.chainMarkers(former.id)), (Nil, Nil))
    val taken = ready.claim(profiles, ClaimScope.AllOwners, 300).get
    assertEquals((taken.jobId, taken.fence), (winner.id, winner.fence + 1))
    val after = current
    val relieved = expected.exhausted.foldLeft(superseded) { (jobs, ruled) =>
      val old = jobs(ruled.id)
      jobs.updated(old.id, old.copy(state = JobState.Failed, error = Some("lease-exhausted"), failureStage = None, until = None, fence = old.fence + 1))
    }
    assertEquals((slots(fixture), after), (blocks + 2, relieved.updated(winner.id, winner.copy(state = JobState.Running,
      attempts = expected.taken.get.charge, fence = taken.fence, until = after(winner.id).until))))
    assertEquals(ready.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(2, 1, 1)), ClaimOutcome.Idle)
    assertEquals((slots(fixture), current), (blocks + 3, after.updated(later.id, later.copy(state = JobState.Failed,
      error = Some("lease-exhausted"), until = None, fence = later.fence + 1))))
  }}

  test("a claim offers one ordered minimum of both Queued and reclaimable Running jobs, not jobs under a valid lease") { ClickHouseFixture { fixture =>
    val offered = new ConcurrentLinkedQueue[Int]
    val engine = fixture.over(inner => new Wire {
      def send(request: WireRequest): WireAnswer = {
        val answer = inner.send(request)
        if (ClickHouseFixture.named(request) == "statement: candidates" && answer.status == 200) offered.add(new String(answer.body, java.nio.charset.StandardCharsets.UTF_8).linesIterator.count(_.nonEmpty))
        answer
      }
    })
    val storage = started(fixture, engine); val view = store(storage)
    val receipts = (0 until 3 * ClaimRule.maxProbes).map(_ => storage.ingest("a", Fixtures.snapshot())).toList.sortBy(_.sessionId.toString)
    // The owner's first source holds the job that has waited least, and its last source the one that has waited longest:
    // neither order's first job is among the first of the other order.
    val since = receipts.map(receipt => view.queueRow(receipt.jobId).waitingSince.get)
    view.plant(receipts.head.jobId)(_.copy(waitingSince = Some(since.max.plusSeconds(3600))))
    view.plant(receipts.last.jobId)(_.copy(waitingSince = Some(since.min.minusSeconds(3600))))
    def rows(claim: => Any): List[Int] = { offered.clear(); claim; offered.asScala.toList }
    // Today's order: the read and the writer independently return one minimum.
    var first = Option.empty[Claim]
    assertEquals(rows { first = storage.claim(profiles, ClaimScope.AllOwners, 300) }, List(1, 1))
    assertEquals(first.map(_.jobId), Some(receipts.head.jobId), "the owner's first source, whatever its job's age")
    // A lane: its two steps, of which the fresh one has candidates. The job just taken is Running under a valid lease,
    // its source has no other unfinished job: no claim reads it.
    var second = Option.empty[ClaimOutcome]
    assertEquals(rows { second = Some(storage.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(2, 1, 1))) }, List(1, 1))
    assertEquals(second.collect { case ClaimOutcome.Claimed(claim) => claim.jobId }, Some(receipts.last.jobId), "the job that waits longest, whatever its source's place")
    // Lane 0: there is no sized winner. An expired Running job competes with the Queued jobs. Its source comes
    // first in today's order, which takes it again.
    view.plant(first.get.jobId)(row => row.copy(until = Some(view.now.minusSeconds(60))))
    assertEquals(rows(storage.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(0, 1, 1))), List(1, 1))
    var again = Option.empty[Claim]
    assertEquals(rows { again = storage.claim(profiles, ClaimScope.AllOwners, 300) }, List(1, 1))
    assertEquals(again.map(claim => (claim.jobId, claim.fence)), first.map(claim => (claim.jobId, claim.fence + 1)))
  }}

  test("what a claim receives on the wire does not grow with the jobs that are being worked on: of 100 jobs taken one after another, each then Running under a valid lease, every fourth with a newer revision of its source waiting for it, every claim of either order sends the same statements, is offered the same rows by its statement and reads the same rows by key as the first claim of its order, made when none or one was Running") { ClickHouseFixture { fixture =>
    /** What one claim read: its statements in order, the rows that its own statement returned (the read's and the
      * unit's together) and the rows that its reads by key returned. */
    final case class Read(statements: List[String], offered: Int, byKey: Int)
    val sent = new ConcurrentLinkedQueue[(String, Int)]
    /** The rows of an answer: its lines, but for the engine's several reads, whose answer is one row that carries the
      * rows it found as arrays of one length. */
    def rows(name: String, answer: WireAnswer): Int = if (answer.status != 200) -1 else {
      val text = new String(answer.body, java.nio.charset.StandardCharsets.UTF_8)
      if (name != "several reads") text.linesIterator.count(_.nonEmpty)
      else io.circe.parser.parse(text).toOption.flatMap(_.hcursor.downField("keys").focus).flatMap(_.asArray).map(_.size).getOrElse(throw new AssertionError("an answer of several reads tells the keys it found"))
    }
    val engine = fixture.over(inner => new Wire {
      def send(request: WireRequest): WireAnswer = { val answer = inner.send(request); val name = ClickHouseFixture.named(request); sent.add(name -> rows(name, answer)); answer }
    })
    val storage = started(fixture, engine); val view = store(storage)
    val working = 100
    // Sources enough that the last claim's statement, too, finds ClaimRule.maxProbes Queued jobs to offer.
    val requests = (0 until working + ClaimRule.maxProbes).map { _ => val request = Fixtures.snapshot(); storage.ingest("a", request).jobId -> request }.toMap
    def read(claim: => Option[Claim]): (UUID, Read) = {
      sent.clear(); val job = claim.getOrElse(fail("a claim took no job")).jobId; val all = sent.asScala.toList
      job -> Read(all.map(_._1), all.collect { case ("statement: candidates", rows) => rows }.sum, all.collect { case (name, rows) if name == "several reads" || name.startsWith("key of ") => rows }.sum)
    }
    // A lease that cannot end within the case: every job taken here is being worked on at every later claim.
    val lease = 3600
    var waiting = Set.empty[UUID]
    val claims = (0 until working).toList.map { running =>
      val taken =
        if (running % 2 == 0) (running, true, read(storage.claim(profiles, ClaimScope.AllOwners, lease)))
        else (running, false, read(Some(storage.claimInLane(profiles, ClaimScope.AllOwners, lease, ClaimLane.of(2, 1, 1))).collect { case ClaimOutcome.Claimed(claim) => claim }))
      // The source of every fourth job gets its next revision while the job is being worked on: the head's job waits
      // for the Running one, which stays as it is.
      if (running % 4 == 0) waiting += storage.ingest("a", again(requests(taken._3._1), 1)).jobId
      taken
    }
    assertEquals(claims.map(_._3._1).distinct.size, working, "every claim took a job of its own")
    assertEquals(claims.map(_._3._1).toSet & waiting, Set.empty[UUID], "no claim took a job that waits for a Running one")
    val now = view.now
    claims.foreach { case (_, _, (job, _)) => val row = view.queueRow(job); assert(row.state == JobState.Running && row.until.exists(_.isAfter(now)), s"job $job is not Running under a valid lease: $row") }
    waiting.foreach(job => assertEquals(view.queueRow(job).state, JobState.Queued))
    for (today <- List(true, false)) {
      val reads = claims.collect { case (running, `today`, (_, read)) => running -> read }
      val first = reads.head._2
      // The read and the writer are offered only the winner, a Queued head.
      assertEquals(first.offered, 2)
      // Each reads three users and three targets by range (the answers include their keys), plus the winning job
      // and its source by key. The immutable revision is fetched once.
      assertEquals(first.byKey, 2 * (3 + 3 + 2) + 1)
      reads.foreach { case (running, read) => assertEquals(read, first, s"the claim of ${if (today) "today's order" else "the waiting order"} made while $running jobs were being worked on") }
    }
  }}

  test("a head's job waits for a Running job of an older revision of its source whatever that job's lease, also where the head's job is itself Running with its lease ended, which only a planted queue has: a claim of either order reads the job it waits for although that job is being worked on, takes nothing and sends no block; once the older job's lease has ended a claim ends it superseded and takes the head's job") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    val request = Fixtures.snapshot(); val older = storage.ingest("a", request)
    assertEquals(owned(storage).map(_.jobId), Some(older.jobId))
    val head = storage.ingest("a", again(request, 1))
    assertEquals((view.job(older.jobId).state, view.job(head.jobId).state), (JobState.Running, JobState.Queued))
    // The store's own units take no job that waits: the head's job is planted Running, its lease ended.
    val past = view.now.minusSeconds(60)
    view.plant(head.jobId)(row => row.copy(state = JobState.Running, attempts = 1, fence = row.fence + 1, until = Some(past)))
    val planted = view.queueRow(head.jobId); val blocks = slots(fixture)
    assertEquals(storage.claim(profiles, ClaimScope.AllOwners, 300), None)
    assertEquals(storage.claim(profiles, ClaimScope.Owner("a"), 300, LargeJobs.Skipped), None)
    assertEquals(storage.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(0, 1, 1)), ClaimOutcome.Idle)
    assertEquals(storage.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(2, 1, 1)), ClaimOutcome.Idle)
    assertEquals(slots(fixture), blocks, "a claim that takes nothing sends no block")
    assertEquals((view.queueRow(older.jobId).state, view.queueRow(head.jobId)), (JobState.Running, planted))
    // The older job's lease ends: a claim ends it superseded, in a unit of its own, and takes the head's job.
    view.plant(older.jobId)(row => row.copy(until = Some(past)))
    val taken = storage.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(2, 1, 1))
    assertEquals(Some(taken).collect { case ClaimOutcome.Claimed(claim) => claim.jobId }, Some(head.jobId))
    assertEquals(slots(fixture), blocks + 3, "the plant, the unit that ends the older job, the take")
    assertEquals((view.job(older.jobId).state, view.job(older.jobId).error), (JobState.Failed, Some(Jobs.supersededRevision)))
    assertEquals((view.queueRow(head.jobId).state, view.queueRow(head.jobId).attempts), (JobState.Running, 2))
  }}

  test("a status page shows a Running job that its owner's indexing no longer admits as the record of its attempt will park it, charges what it shows before it fetches a job, and leaves the job as it is kept") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    val receipt = storage.ingest("a", Fixtures.snapshot()); val claim = owned(storage).get
    assert(storage.progress(claim, 2, 7))
    def shown(of: ClickHouseStorage): (StatusResult, List[Long]) = { val charged = new Charged; val page = of.statuses("a", 0, 100, charged.budget); assertEquals(of.statuses("a", 0, 100), page); page -> charged.taken }
    def facts(page: StatusResult) = page.jobs.map(job => (job.id, job.state, job.attempts, job.completedWindows, job.totalWindows))
    val (running, charge) = shown(storage)
    assertEquals(facts(running), List((receipt.jobId, JobState.Running, 1, 2, Some(7))))
    assertEquals(charge, List(countCharge("count", 1) + jobRow(running.jobs.head)))
    // The attempt was made in another indexing epoch than its owner's (an owner's choice comes with the account plane:
    // the job's row is planted): shown Queued, the attempt given back, the window counts cleared.
    view.plant(receipt.jobId)(_.copy(indexingEpoch = 1L))
    val (parked, parkedCharge) = shown(storage)
    assertEquals(facts(parked), List((receipt.jobId, JobState.Queued, 0, 0, None)))
    assertEquals(parkedCharge, List(countCharge("count", 1) + jobRow(parked.jobs.head)))
    assert(jobRow(parked.jobs.head) != jobRow(running.jobs.head), "the parked row costs another number than the kept one")
    assertEquals({ val job = jobOf(storage, receipt.jobId); (job.state, job.attempts, job.completed, job.total) }, (JobState.Running, 1, 2, Some(7)), "the store keeps the job as it was")
    view.plant(receipt.jobId)(_.copy(indexingEpoch = 0L))
    assertEquals(shown(storage), (running, charge))
    // A deployment whose owners' indexing is off by default: every Running job is shown parked.
    val off = fixture.storage(fixture.engine(), config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false)))
    assertEquals(shown(off), (parked, parkedCharge))
  }}

  test("a claim that its owner's indexing no longer admits is parked by `fail` and by a provider's record, whatever its lease, and a transient record writes nothing for it; where the owners' indexing is off no claim asks anyone") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    // The same store under a configuration whose owners' indexing is off: the account plane's choice comes with slice A5.
    val off = fixture.storage(fixture.engine(), config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false)))
    val refused = ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1))
    def row(id: UUID) = { val job = jobOf(storage, id); (job.state, job.attempts, job.fence, job.until.nonEmpty, job.error) }
    val request = Fixtures.snapshot(); val first = storage.ingest("a", request).jobId
    val failed = owned(storage).get
    assertEquals(off.holdTransient(failed, None, Deadline.now + 30.seconds), TransientOutcome.Ended)
    assertEquals(row(first), (JobState.Running, 1, failed.fence, true, None), "a transient record writes nothing for a claim that is not admitted")
    off.fail(failed, "model-timeout", IndexingStage.Annotation)
    assertEquals(row(first), (JobState.Queued, 0, failed.fence + 1, false, None), "parked by fail: no failure is recorded")
    assertEquals((owned(off), off.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(0, 1, 1))), (None, ClaimOutcome.Idle))
    val next = owned(storage).get
    // The lease ends before the record: a parking needs none.
    view.advance(301.seconds)
    assertEquals(off.holdProvider(next, refused, Deadline.now + 30.seconds), ProviderOutcome.Parked)
    assertEquals(row(first), (JobState.Queued, 0, next.fence + 1, false, None))
    assertEquals(off.holdProvider(next, refused, Deadline.now + 30.seconds), ProviderOutcome.Ended, "the claim no longer holds the job")
    // Under a newer head the parked job is of an older revision and is never queued again.
    val kept = owned(storage).get
    val head = storage.ingest("a", again(request, 1)).jobId
    off.fail(kept, "model-timeout")
    assertEquals(row(first), (JobState.Failed, 0, kept.fence + 1, false, Some(Jobs.supersededRevision)))
    assertEquals(owned(storage).map(_.jobId), Some(head))
  }}

  test("a job that ends superseded loses the partial answers and chain markers of its windows in the unit that ends it: at a head switch, which reads them by one statement more, and at a start; its ledger and its accepted work stay") { ClickHouseFixture { fixture =>
    val (storage, wire) = recorded(fixture); val view = store(storage)
    val kept = ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "synthetic goal", Nil)))
    def partial(): AnnotationPartial = AnnotationPartial(kept, 4, 2, 1, Vector(2), UUID.randomUUID())
    /** A job of a new source of `owner`, its only unfinished one, whose claim kept a window's parts; the request, the
      * receipt and the claim. */
    def keeping(owner: String): (IngestRequest, IngestReceipt, Claim) = {
      val request = Fixtures.snapshot(); val receipt = storage.ingest(owner, request); val claim = owned(storage, owner).get
      assertEquals(claim.jobId, receipt.jobId)
      assertEquals(storage.reserveAnnotation(claim, key(claim, 0, content = true), false), AnnotationReservation.Reserved(1))
      assertEquals(storage.continueAnnotation(claim, key(claim, 0, content = true), 1, partial()), 1)
      storage.checkpoint(claim, IndexCheckpoints.key(claim, IndexingStage.Embedding, 0, 0, "synthetic-embedding", Json.fromString("a slice")), value)
      assertEquals((view.partials(receipt.jobId).size, view.chainMarkers(receipt.jobId).size, jobOf(storage, receipt.jobId).kept), (1, 1, true))
      (request, receipt, claim)
    }
    def left(job: UUID) = (view.job(job).state, view.job(job).error, view.partials(job), view.chainMarkers(job), view.ledger(job, 0).size, view.acceptedParts(job, IndexingStage.Embedding), jobOf(storage, job).kept)
    val ended = (JobState.Failed, Some(Jobs.supersededRevision), Nil, Nil, 1, 1, false)
    // A head switch: the Queued job of the older revision (its claim's hold recorded) ends superseded.
    val (request, older, claim) = keeping("a")
    assert(storage.holdTransient(claim, None, Deadline.now + 30.seconds).isInstanceOf[TransientOutcome.Held])
    val switching = sent(wire) { storage.ingest("a", again(request, 1)); () }
    assertEquals(left(older.jobId), ended)
    val plain = { val other = Fixtures.snapshot(); storage.ingest("b", other); sent(wire) { storage.ingest("b", again(other, 1)); () } }
    assertEquals(switching.count(_ == "several reads"), plain.count(_ == "several reads") + 1, "the rows of the windows are read by one statement, only where the job kept a part")
    assertEquals(switching.filterNot(_ == "several reads"), plain.filterNot(_ == "several reads"))
    // A start: a job of an older revision that a valid lease kept through the head switch ends superseded, whatever its lease.
    val (leasedRequest, leased, _) = keeping("c")
    storage.ingest("c", again(leasedRequest, 1))
    assertEquals((view.job(leased.jobId).state, view.partials(leased.jobId).size), (JobState.Running, 1), "a valid lease keeps its claim and its kept parts")
    storage.start(declared(), _ => ())
    assertEquals(left(leased.jobId), ended)
  }}

  test("reseedClaimOrder gives every unfinished job one time, the unit's, and files it as fresh work unless it was retried; finished jobs stay; a store that no start laid out is refused") { ClickHouseFixture { fixture =>
    val storage = started(fixture); val view = store(storage)
    val jobs = (0 until 3).map(_ => storage.ingest("a", Fixtures.snapshot()).jobId).toList
    view.plant(jobs(0))(_.copy(waitingSince = None, bulk = None)); view.plant(jobs(1))(_.copy(bulk = Some(true)))
    view.plant(jobs(2))(_.copy(state = JobState.Failed, error = Some("synthetic-failure"), bulk = Some(true)))
    val finished = view.queueRow(jobs(2)); val before = view.now
    assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(2, 0))
    val seeded = jobs.take(2).map(view.queueRow)
    assertEquals(seeded.map(_.bulk), List(Some(false), Some(false)))
    assert(seeded.map(_.waitingSince).distinct.size == 1 && seeded.head.waitingSince.exists(!_.isBefore(before)), seeded.toString)
    assertEquals(view.queueRow(jobs(2)), finished)
    assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(2, 0))
    // A database with the engine's tables that no start laid out.
    assertEquals(ClickHouseFixture(bare => intercept[DomainError](bare.storage(bare.recorded()._1).reseedClaimOrder()).code), "migration-required")
  }}
}
