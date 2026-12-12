package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.time.Instant
import java.util.UUID
import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue, CountDownLatch, ExecutionException, FutureTask, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.mongodb.WriteUnit
import scala.collection.mutable
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** A case's places around the named units of the storage (`UnitSeam`): `before` runs when an operation is about
  * to make a unit, after whatever it read first and on its caller's thread; `inside` when that unit has opened and
  * taken its state (it has read the store's head), before its work; `timed`, where a case sets it, after that and
  * once the unit has also read the store's clock, by which it judges every lease and hold: it is given the reading. */
private[mongodb] final class UnitGate extends UnitSeam {
  @volatile var before: String => Unit = _ => ()
  @volatile var inside: String => Unit = _ => ()
  @volatile var timed: Option[(String, Instant) => Unit] = None
  def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = { before(name); unit => { unit.head; inside(name); timed.foreach(_(name, unit.now)); work(unit) } }
  def left(name: String): Unit = ()
  def part(part: StagedPart): Unit = ()
}

/** What the suites of jobs on the MongoDB storage share: storages over one database, each a process of its own, and
  * sources with their jobs, which the storage's own ingest makes. */
private[mongodb] trait MongoJobFixtures { self: munit.FunSuite =>
  protected val config: Config = Fixtures.config()
  protected val profiles: Set[String] = IndexProfileCatalog.current(config).knownProfiles
  protected val profile: String = IndexProfileCatalog.current(config).preferred.profile
  protected def declared(of: Config = config): ArchiveDeclaration = ArchiveDeclaration.of(of, IndexProfileCatalog.current(of))
  /** A storage over a store of its own on the fixture's database, as a process has one; it starts nothing. */
  protected def beside(fixture: MongoFixture, limits: Limits = Limits.production, seam: UnitSeam = UnitSeam.none, of: Config = config): MongoStorage =
    fixture.storage(fixture.store(), of, limits, seam)
  /** A storage of a process of its own, on a store that a start of it prepared. */
  protected def started(fixture: MongoFixture, limits: Limits = Limits.production, seam: UnitSeam = UnitSeam.none, of: Config = config): MongoStorage = {
    val storage = beside(fixture, limits, seam, of)
    storage.start(declared(of), _ => ())
    storage
  }
  protected def gated(fixture: MongoFixture): (MongoStorage, UnitGate) = { val gate = new UnitGate; started(fixture, seam = gate) -> gate }
  /** The hooks of the contract suites over `of`. */
  protected def hooks(of: MongoStorage): MongoJobHooks = new MongoJobHooks { protected def storage: MongoStorage = of }
  protected def now(storage: MongoStorage): Instant = storage.reading(_.now)
  protected def head(storage: MongoStorage): Long = storage.reading(_.head)
  protected def jobOf(storage: MongoStorage, id: UUID): StoredJob = storage.reading(JobDocs.get(_, id)).getOrElse(fail(s"no job $id"))
  protected def disable(storage: MongoStorage, user: String): Unit = storage.writing(Users.enable(_, user, false))
  protected def enable(storage: MongoStorage, user: String): Unit = storage.writing(Users.enable(_, user, true))
  /** The class of the store's failure that `body` ends with, or its answer. */
  protected def tried[A](body: => A): Either[StorageFailureClass, A] = try Right(body) catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get) }
  /** `work` begun on a thread of its own. */
  protected def begun[A](work: => A): FutureTask[A] = {
    val task = new FutureTask[A](() => work)
    val thread = new Thread(task, "mongo-jobs-test"); thread.setDaemon(true); thread.start()
    task
  }
  /** What `task` answered, or what it failed with. */
  protected def outcome[A](task: FutureTask[A]): A = try task.get(2, TimeUnit.MINUTES) catch { case failed: ExecutionException => throw failed.getCause }
  protected def await(latch: CountDownLatch): Unit = assert(latch.await(1, TimeUnit.MINUTES), "a unit that a case holds was not reached or not let go")

  /** A source's head with its job. */
  protected final case class Queued(source: UUID, revision: Int, job: UUID)
  /** The owner and the request of each source that a case ingested, by which its next revision is ingested. */
  private val ingests = new ConcurrentHashMap[UUID, (String, IngestRequest)]
  /** A new source of `owner`, by an ingest: the source at its first revision, with that revision's job under the
    * owner's target profile, Queued as fresh work that waits from its unit's time. */
  protected def ingested(storage: MongoStorage, owner: String): Queued = {
    val request = Fixtures.snapshot()
    val receipt = storage.ingest(owner, request)
    ingests.put(receipt.sessionId, owner -> request)
    Queued(receipt.sessionId, receipt.revision, receipt.jobId)
  }
  /** The next revision of a source, by an ingest (`SessionArchive.ingest`, the head switch): the unfinished jobs of
    * the older revisions end superseded, but a Running one under a valid lease, which keeps its claim; the source's
    * head moves on; the head's job is queued with the time and the class that `Jobs.successorOrder` gives it. */
  protected def revised(storage: MongoStorage, of: Queued): Queued = {
    val (owner, request) = Option(ingests.get(of.source)).getOrElse(fail(s"no source ${of.source} of this case"))
    val head = storage.reading(Sources.get(_, of.source)).getOrElse(fail(s"no source ${of.source}")).head
    val receipt = storage.ingest(owner, request.copy(requestId = UUID.randomUUID(), expectedRevision = head))
    Queued(receipt.sessionId, receipt.revision, receipt.jobId)
  }
}

/** Jobs on the MongoDB storage: what stands in the place of PostgreSQL's row locks, and what only this store has. Two
  * storages over two stores of one database are two processes: of two claims at once one holds the job and the other
  * is refused for the other writer; a unit that another process overtook after it took its state is refused whole,
  * and a claim that read before another unit decides again in its own state, also where its take ends a job that a
  * head's job waited for; a try with a deadline is refused, or answered, or cut while its unit goes on, and the same
  * call made again answers the record it left, as the in-memory archive answers it; an operation of a claim writes
  * the job only while the claim's lease has not ended at the write itself; a hold is the store's state and is judged
  * by the store's clock, whichever process reads it; a lease of no seconds has ended for the next unit; a claim's
  * reads and its units keep their bounds, and every unit that ends a job keeps the storage's bound of what a
  * supersession removes; a start and the renewal of the claim order do
  * what the port says of them and keep the bounds of a unit. What every store has of these operations is the
  * contract suites', whose MongoDB legs run the cases this storage has the parts for; the rule of a claim over
  * generated queues is MongoClaimRuleTest's, and what the ledger and the accepted work add is unit C3b's suites'. */
final class MongoJobsTest extends munit.FunSuite with MongoJobFixtures {
  override val munitTimeout: Duration = 3.minutes
  private def owned(storage: MongoStorage, owner: String = "a", lease: Int = 300): Option[Claim] = storage.claim(profiles, ClaimScope.Owner(owner), lease)
  private def lane(storage: MongoStorage, index: Int, lease: Int = 300): Option[Claim] = storage.claimInLane(profiles, ClaimScope.AllOwners, lease, ClaimLane.of(index, 1, 1)) match {
    case ClaimOutcome.Claimed(claim) => Some(claim)
    case ClaimOutcome.Idle => None
    case ClaimOutcome.Contended => fail("a claim of this storage was contended")
  }
  private def facts(job: StoredJob): (JobState, Long, Int) = (job.state, job.fence, job.attempts)

  test("two workers of one process never hold one job: claims of both orders made at once take each job once, and every claim holds its job") { MongoFixture { fixture =>
    val storage = started(fixture)
    val jobs = (0 until 18).map(index => ingested(storage, List("a", "b", "c")(index % 3)).job).toList
    val claims = new ConcurrentLinkedQueue[Claim]
    val workers = (0 until 6).map { worker =>
      begun {
        var idle = 0
        while (idle < 2) (if (worker % 2 == 0) storage.claim(profiles, ClaimScope.AllOwners, 300) else lane(storage, worker / 2)).fold(idle += 1) { claim => claims.add(claim); idle = 0 }
      }
    }
    workers.foreach(outcome)
    val taken = claims.asScala.toList
    assertEquals(taken.map(_.jobId).sortBy(_.toString), jobs.sortBy(_.toString), "each job once")
    assertEquals(taken.map(claim => (claim.fence, jobOf(storage, claim.jobId).attempts)).distinct, List((1L, 1)))
    assert(taken.forall(claim => storage.renew(claim, 300)), "every claim is current")
  }}

  test("two processes claiming at once never hold one job: each job has one holder, a claim whose unit ended after the other process's was refused for the other writer and took nothing, and made again it takes another job or none") { MongoFixture { fixture =>
    val storages = List(started(fixture), beside(fixture))
    val jobs = (0 until 24).map(index => ingested(storages.head, List("a", "b", "c")(index % 3)).job).toList
    val claims = new ConcurrentLinkedQueue[(Int, Claim)]; val refused = new AtomicInteger(0)
    val workers = storages.zipWithIndex.map { (storage, process) =>
      begun {
        var idle = 0
        while (idle < 2) tried(storage.claim(profiles, ClaimScope.AllOwners, 300)) match {
          case Left(StorageFailureClass.ConflictWithWriter) => refused.incrementAndGet()
          case Left(other) => throw new AssertionError(s"a claim failed $other")
          case Right(Some(claim)) => claims.add(process -> claim); idle = 0
          case Right(None) => idle += 1
        }
      }
    }
    workers.foreach(outcome)
    val taken = claims.asScala.toList
    assertEquals(taken.map(_._2.jobId).sortBy(_.toString), jobs.sortBy(_.toString), s"each job once (${refused.get} claims refused for the other writer)")
    assertEquals(jobs.map(id => facts(jobOf(storages.head, id))).distinct, List((JobState.Running, 1L, 1)))
    assert(taken.forall((process, claim) => storages(1 - process).renew(claim, 300)), "every claim is current, whichever process asks")
  }}

  /** `storage`'s claim for owner a, the unit of its take held once it has taken its state while `meanwhile` runs. */
  private def overtaken(storage: MongoStorage, gate: UnitGate)(meanwhile: => Unit): Either[StorageFailureClass, Option[Claim]] = {
    val (reached, release) = (new CountDownLatch(1), new CountDownLatch(1))
    gate.inside = name => if (name == Units.Claim) { reached.countDown(); await(release) }
    val pending = begun(tried(owned(storage)))
    try { await(reached); gate.inside = _ => (); meanwhile } finally release.countDown()
    outcome(pending)
  }
  test("a claim's unit held after it took its state while another process claims the job is refused for the other writer and has taken nothing; made again it finds the job taken") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture); val other = beside(fixture)
    val queued = ingested(other, "a")
    var winner = Option.empty[Claim]
    assertEquals(overtaken(storage, gate) { winner = owned(other) }, Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(winner.map(claim => (claim.jobId, claim.fence)), Some((queued.job, 1L)))
    assertEquals(facts(jobOf(other, queued.job)), (JobState.Running, 1L, 1), "one take, the first")
    assertEquals(owned(storage), None)
    assert(storage.renew(winner.get, 300) && other.renew(winner.get, 300))
  }}
  test("a claim's unit held after it took its state while another process stores the source's next revision is refused and has taken nothing; made again it takes the head's job, and the older one has ended superseded") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture); val other = beside(fixture)
    val older = ingested(other, "a")
    var head = Option.empty[Queued]
    assertEquals(overtaken(storage, gate) { head = Some(revised(other, older)) }, Left(StorageFailureClass.ConflictWithWriter))
    assertEquals({ val job = jobOf(other, older.job); (job.state, job.error, job.attempts) }, (JobState.Failed, Some(Jobs.supersededRevision), 0))
    assertEquals(owned(storage).map(claim => (claim.jobId, claim.revision)), head.map(queued => (queued.job, 2)))
  }}
  test("a claim's unit held after it took its state while another process disables the owner is refused and has taken nothing, although the two wrote no document in common; made again it asks no one, and the job waits as it was") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture); val other = beside(fixture)
    val queued = ingested(other, "a"); val waiting = jobOf(other, queued.job)
    assertEquals(overtaken(storage, gate)(disable(other, "a")), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(owned(storage), None)
    assertEquals(jobOf(other, queued.job), waiting)
    enable(other, "a")
    assertEquals(owned(storage).map(_.jobId), Some(queued.job))
  }}
  test("a claim whose read found a job decides again in its unit: when, between the two, another worker of the process takes the job, a newer revision supersedes it, or its owner is disabled, the unit takes nothing of what the read found") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture)
    /** A claim for `owner` whose take waits, after the claim's read, until `meanwhile` ran in the same process. */
    def between(owner: String)(meanwhile: => Unit): Option[Claim] = {
      val once = new AtomicBoolean(true)
      gate.before = name => if (name == Units.Claim && once.getAndSet(false)) meanwhile
      try owned(storage, owner) finally gate.before = _ => ()
    }
    val first = ingested(storage, "a")
    var winner = Option.empty[Claim]
    assertEquals(between("a") { winner = owned(storage) }, None, "the job is another worker's")
    assertEquals((winner.map(_.jobId), facts(jobOf(storage, first.job))), (Some(first.job), (JobState.Running, 1L, 1)))
    storage.fail(winner.get, AnnotationAttempts.exhaustedCode)
    val older = ingested(storage, "a")
    var next = Option.empty[Queued]
    assertEquals(between("a") { next = Some(revised(storage, older)) }.map(_.jobId), next.map(_.job), "the head's job, not the one the read found")
    assertEquals(jobOf(storage, older.job).state, JobState.Failed)
    val last = ingested(storage, "b")
    assertEquals(between("b")(disable(storage, "b")), None, "its owner is no longer asked")
    assertEquals(facts(jobOf(storage, last.job)), (JobState.Queued, 0L, 0))
  }}

  test("a record with a deadline: a try whose deadline has passed is refused Unavailable and nothing of it exists; a try that is cut at its deadline is told an unknown outcome while its unit goes on to its end, and the same call made again runs after it and answers the record it left, which was written once; so for a transient record and for a provider's") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture)
    val refused = ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1))
    def classed(body: => Any): (StorageFailureClass, Option[String]) = { val failure = intercept[StorageFailure](body); (failure.failureClass, failure.state) }
    /** `record`, the unit of `name` made to last beyond the deadline of its first try. */
    def cut[A](name: String)(record: Deadline => A): (StorageFailureClass, Option[String]) = {
      val once = new AtomicBoolean(true)
      gate.inside = unit => if (unit == name && once.getAndSet(false)) Thread.sleep(1500)
      try classed(record(Deadline.now + 300.millis)) finally gate.inside = _ => ()
    }
    val queued = ingested(storage, "a"); val claim = owned(storage).get
    val taken = (jobOf(storage, queued.job), head(storage))
    assertEquals(classed(storage.holdTransient(claim, None, Deadline.now - 1.second)), (StorageFailureClass.Unavailable, Some("deadline")))
    assertEquals(classed(storage.holdProvider(claim, refused, Deadline.now - 1.second)), (StorageFailureClass.Unavailable, Some("deadline")))
    assertEquals((jobOf(storage, queued.job), head(storage)), taken, "a refused try wrote nothing")
    assertEquals(cut(Units.HoldTransient)(storage.holdTransient(claim, Some(IndexingStage.Embedding), _)), (StorageFailureClass.OutcomeUnknown, Some("deadline")))
    // The same call: it waits for the unit of the try that was cut, and finds the job as that unit left it.
    val TransientOutcome.Held(1, end) = storage.holdTransient(claim, Some(IndexingStage.Embedding), Deadline.now + 30.seconds): @unchecked
    val held = jobOf(storage, queued.job)
    assertEquals((held.state, held.attempts, held.fence, held.consecutive, held.until, held.error, held.failureStage),
      (JobState.Queued, 0, claim.fence, 1, Some(end), Some(Jobs.transientCode), Some(IndexingStage.Embedding)))
    assertEquals(head(storage), taken._2 + 1, "the record was written once")
    assertEquals(storage.holdTransient(claim, Some(IndexingStage.Embedding), Deadline.now + 30.seconds), TransientOutcome.Held(1, end))
    assertEquals(head(storage), taken._2 + 1)
    // A provider's record, cut the same way, on the job's next claim.
    hooks(storage).advance(Jobs.transientBackoff.delay(1))
    val next = owned(storage).get
    val before = head(storage)
    assertEquals(cut(Units.HoldProvider)(storage.holdProvider(next, refused, _)), (StorageFailureClass.OutcomeUnknown, Some("deadline")))
    val ProviderOutcome.Held(2, later) = storage.holdProvider(next, refused, Deadline.now + 30.seconds): @unchecked
    val again = jobOf(storage, queued.job)
    assertEquals((again.state, again.attempts, again.fence, again.consecutive, again.until, again.error, head(storage)), (JobState.Queued, 0, next.fence, 2, Some(later), Some("model-http"), before + 1))
  }}

  test("a hold is the store's state, counted from the store's clock at its record and judged by the store's clock of the unit that reads it: every process passes the held job by until that clock has reached the hold's end, and then the first that asks takes it under a new fence") { MongoFixture { fixture =>
    val storage = started(fixture); val other = beside(fixture)
    val queued = ingested(storage, "a")
    val first = owned(storage).get
    val delay = Jobs.transientBackoff.delay(1)
    val before = now(storage)
    val TransientOutcome.Held(1, end) = storage.holdTransient(first, None, Deadline.now + 30.seconds): @unchecked
    val after = now(storage)
    assert(!end.isBefore(before.plusMillis(delay.toMillis)) && !end.isAfter(after.plusMillis(delay.toMillis)), s"a hold of $delay recorded between $before and $after ends $end")
    assertEquals(jobOf(other, queued.job).until, Some(end))
    assertEquals((owned(other), owned(storage), lane(other, 0), lane(storage, 2)), (None, None, None, None), "held for every process and in both orders")
    // The store's time moves to half a minute before the hold's end, and then past it.
    hooks(storage).advance(FiniteDuration(java.time.Duration.between(now(storage), end).toMillis, MILLISECONDS) - 30.seconds)
    assertEquals((owned(other), owned(storage)), (None, None), "not yet due")
    hooks(storage).advance(31.seconds)
    val taken = owned(other).getOrElse(fail("the hold's end has been reached: the job is free"))
    assertEquals((taken.jobId, taken.fence, jobOf(storage, queued.job).attempts), (queued.job, first.fence + 1, 1))
    assert(!storage.renew(first, 300), "the claim that the record ended is no longer current")
  }}

  test("a lease of no seconds has ended for the next unit, whether or not the store's clock has moved on: the claim is no longer current, and a claim made at once takes the job again with another attempt, in either order") { MongoFixture { fixture =>
    val storage = started(fixture)
    val queued = ingested(storage, "a")
    val first = storage.claim(profiles, ClaimScope.Owner("a"), 0).getOrElse(fail("a queued job is free"))
    assertEquals(jobOf(storage, queued.job).until.map(end => !end.isAfter(now(storage))), Some(true))
    assert(!storage.renew(first, 300), "its lease has ended")
    val second = storage.claim(profiles, ClaimScope.Owner("a"), 0).getOrElse(fail("a job whose lease has ended is free"))
    assertEquals((second.jobId, second.fence, jobOf(storage, queued.job).attempts), (queued.job, first.fence + 1, 2))
    val third = storage.claimInLane(profiles, ClaimScope.AllOwners, 0, ClaimLane.of(2, 1, 1)) match { case ClaimOutcome.Claimed(claim) => claim; case other => fail(s"a job whose lease has ended is free: $other") }
    assertEquals((third.jobId, third.fence, third.facts.map(facts => (facts.reclaimed, facts.invalidated))), (queued.job, second.fence + 1, Some((true, false))))
    assertEquals(jobOf(storage, queued.job).attempts, 3)
  }}

  test("a head's job waits for a Running job of an older revision of its source whatever that job's lease, also where the head's job is itself Running with its lease ended, which only a planted queue has: a claim of either order takes nothing and writes nothing; once the older job's lease has ended a claim ends it superseded in a unit of its own and takes the head's job") { MongoFixture { fixture =>
    val storage = started(fixture); val view = hooks(storage)
    val older = ingested(storage, "a")
    assertEquals(owned(storage).map(_.jobId), Some(older.job))
    val next = revised(storage, older)
    assertEquals((jobOf(storage, older.job).state, jobOf(storage, next.job).state), (JobState.Running, JobState.Queued), "a valid lease keeps its claim through the switch")
    // The store's own units take no job that waits: the head's job is planted Running, its lease ended.
    val past = now(storage).minusSeconds(60)
    view.plant(next.job)(row => row.copy(state = JobState.Running, attempts = 1, fence = row.fence + 1, until = Some(past)))
    val planted = (jobOf(storage, next.job), head(storage))
    assertEquals(storage.claim(profiles, ClaimScope.AllOwners, 300), None)
    assertEquals(storage.claim(profiles, ClaimScope.Owner("a"), 300, LargeJobs.Skipped), None)
    assertEquals((lane(storage, 0), lane(storage, 2)), (None, None))
    assertEquals((jobOf(storage, older.job).state, jobOf(storage, next.job), head(storage)), (JobState.Running, planted._1, planted._2), "a claim that takes nothing writes nothing")
    // The older job's lease ends: a claim ends it superseded, in a unit of its own, and takes the head's job.
    view.plant(older.job)(row => row.copy(until = Some(past)))
    assertEquals(lane(storage, 2).map(_.jobId), Some(next.job))
    assertEquals(head(storage), planted._2 + 3, "the plant, the unit that ends the older job, the take")
    assertEquals({ val job = jobOf(storage, older.job); (job.state, job.error, job.until) }, (JobState.Failed, Some(Jobs.supersededRevision), None))
    assertEquals(facts(jobOf(storage, next.job)), (JobState.Running, planted._1.fence + 1, 2))
  }}

  test("a claim that its owner's indexing no longer admits is parked by `fail` and by a provider's record, whatever its lease, and a transient record writes nothing for it; where the owners' indexing is off no claim asks anyone") { MongoFixture { fixture =>
    val storage = started(fixture); val view = hooks(storage)
    // The same store under a configuration whose owners' indexing is off: an owner's own choice is the account plane's.
    val off = beside(fixture, of = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false)))
    val refused = ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1))
    def row(id: UUID) = { val job = jobOf(storage, id); (job.state, job.attempts, job.fence, job.until.nonEmpty, job.error) }
    val first = ingested(storage, "a")
    val failed = owned(storage).get
    val unparked = head(storage)
    assertEquals(off.holdTransient(failed, None, Deadline.now + 30.seconds), TransientOutcome.Ended)
    assertEquals((row(first.job), head(storage)), ((JobState.Running, 1, failed.fence, true, None), unparked), "a transient record writes nothing for a claim that is not admitted")
    off.fail(failed, "model-timeout", IndexingStage.Annotation)
    assertEquals(row(first.job), (JobState.Queued, 0, failed.fence + 1, false, None), "parked by fail: no failure is recorded")
    assertEquals((owned(off), off.claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(0, 1, 1)), head(storage)), (None, ClaimOutcome.Idle, unparked + 1))
    val next = owned(storage).get
    // The lease ends before the record: a parking needs none.
    view.advance(301.seconds)
    assertEquals(off.holdProvider(next, refused, Deadline.now + 30.seconds), ProviderOutcome.Parked)
    assertEquals(row(first.job), (JobState.Queued, 0, next.fence + 1, false, None))
    assertEquals(off.holdProvider(next, refused, Deadline.now + 30.seconds), ProviderOutcome.Ended, "the claim no longer holds the job")
    // Under a newer head the parked job is of an older revision and is never queued again.
    val kept = owned(storage).get
    val moved = revised(storage, first)
    off.fail(kept, "model-timeout")
    assertEquals(row(first.job), (JobState.Failed, 0, kept.fence + 1, false, Some(Jobs.supersededRevision)))
    assertEquals(owned(storage).map(_.jobId), Some(moved.job))
  }}

  test("an operation of a claim that finds its claim no longer current, or nothing to change, writes nothing and moves no head: a renewal, a progress report, a deferral and a failure's record of a claim that lost its job, and a progress report that repeats the counts") { MongoFixture { fixture =>
    val storage = started(fixture)
    val queued = ingested(storage, "a")
    val claim = owned(storage).get
    assert(storage.progress(claim, 2, 7))
    val reported = (jobOf(storage, queued.job), head(storage))
    assert(storage.progress(claim, 2, 7), "the same counts again")
    assert(!storage.progress(claim, 1, 7) && !storage.progress(claim, 3, 8), "never backwards, never another total")
    storage.authorizeModelDispatch(claim)
    assertEquals((jobOf(storage, queued.job), head(storage)), reported)
    val stale = claim.copy(fence = claim.fence - 1)
    assertEquals((storage.renew(stale, 300), storage.progress(stale, 3, 7), storage.defer(stale, 150)), (false, false, false))
    storage.fail(stale, "model-timeout")
    assertEquals(storage.holdTransient(stale, None, Deadline.now + 30.seconds), TransientOutcome.Ended)
    assertEquals(storage.holdProvider(stale, ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1)), Deadline.now + 30.seconds), ProviderOutcome.Ended)
    assertEquals(intercept[DomainError](storage.authorizeModelDispatch(stale)).code, "stale-claim")
    assertEquals((jobOf(storage, queued.job), head(storage)), reported)
    // The refusals of the calls themselves, before any unit.
    List[() => Any](() => storage.renew(claim, 0), () => storage.progress(claim, -1, 7), () => storage.progress(claim, 8, 7), () => storage.defer(claim, -1),
      () => storage.claim(Set.empty, ClaimScope.AllOwners, 300), () => storage.claim(profiles, ClaimScope.AllOwners, -1), () => storage.claimInLane(profiles, ClaimScope.AllOwners, -1, ClaimLane.of(0, 1, 1)))
      .foreach(call => assertEquals(intercept[DomainError](call()).code, "invalid"))
    assertEquals(intercept[DomainError](storage.claim(profiles + "a-profile-of-no-deployment", ClaimScope.AllOwners, 300)).code, "unavailable")
    assertEquals(head(storage), reported._2)
    // A renewal counts the lease from the store's clock, and one by an attempt that committed progress ends the
    // job's run of consecutive failures.
    hooks(storage).plant(queued.job)(_.copy(consecutive = 3))
    val (earliest, renewed, latest) = (now(storage), storage.renew(claim, 600), now(storage))
    val lease = jobOf(storage, queued.job)
    assert(renewed && lease.until.exists(end => !end.isBefore(earliest.plusSeconds(600)) && !end.isAfter(latest.plusSeconds(600))) && lease.consecutive == 3, lease.toString)
    MongoAttempt.of(claim).advance()
    assert(storage.renew(claim, 600))
    assertEquals(jobOf(storage, queued.job).consecutive, 0)
  }}

  /** `run` with the claim of a new job of `owner` whose lease ends inside the unit `operation` that `run` makes:
    * after the unit read the store's clock, by which it judges the lease, and before its work. Nobody writes
    * meanwhile: the unit goes on once the store's clock, as another process (`other`) reads it, has passed the
    * lease's end. What `run` answered, the claim, the job as it was leased, and the unit's reading of the clock. */
  private def expiring(storage: MongoStorage, gate: UnitGate, other: MongoStorage, owner: String, operation: String)(run: Claim => Any): (Any, Claim, StoredJob, Instant) = {
    val queued = ingested(storage, owner)
    val claim = owned(storage, owner, lease = 4).getOrElse(fail(s"the job of $owner is claimable"))
    val leased = jobOf(storage, queued.job)
    val judged = new AtomicReference(Option.empty[Instant])
    gate.timed = Some((name, read) => if (name == operation && judged.compareAndSet(None, Some(read))) while (!now(other).isAfter(leased.until.get)) Thread.sleep(50))
    val answer = try run(claim) finally gate.timed = None
    val read = judged.get.getOrElse(fail(s"the unit of $operation ran"))
    assert(read.isBefore(leased.until.get), s"the unit of $operation read the store's clock, $read, before the lease's end, ${leased.until}")
    (answer, claim, leased, read)
  }

  test("a record of a failure is written only while the claim's lease has not ended at the write itself: `fail`, a transient record and a provider's record whose unit judged the lease valid and came to its write after the lease's end leave the job as it was and answer what they answer a claim that is no longer current; so does the same call once a unit's read finds the lease ended") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture); val other = beside(fixture)
    val refused = ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1))
    List[(String, String, Claim => Any, Any)](
      ("a", Units.Fail, storage.fail(_, "model-timeout", IndexingStage.Annotation), ()),
      ("b", Units.HoldTransient, storage.holdTransient(_, Some(IndexingStage.Publication), Deadline.now + 1.minute), TransientOutcome.Ended),
      ("c", Units.HoldProvider, storage.holdProvider(_, refused, Deadline.now + 1.minute), ProviderOutcome.Ended)
    ).foreach { (owner, operation, record, ended) =>
      val (answer, claim, leased, _) = expiring(storage, gate, other, owner, operation)(record)
      assertEquals((answer, jobOf(storage, claim.jobId)), (ended, leased), operation)
      assertEquals((record(claim), jobOf(storage, claim.jobId)), (ended, leased), s"$operation once a unit's read finds the lease ended")
    }
  }}

  test("a renewal, a progress report and a deferral write the job only while the claim's lease has not ended at the write itself, as a record does: one whose unit judged the lease valid and came to its write after the lease's end leaves the job as it was and answers false, as it does once a unit's read finds the lease ended") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture); val other = beside(fixture)
    List[(String, String, Claim => Boolean)](("a", Units.Renew, storage.renew(_, 300)), ("b", Units.Progress, storage.progress(_, 1, 3)), ("c", Units.Defer, storage.defer(_, 150))).foreach { (owner, operation, run) =>
      val (answer, claim, leased, _) = expiring(storage, gate, other, owner, operation)(run)
      assertEquals((answer, jobOf(storage, claim.jobId)), (false, leased), operation)
      assertEquals((run(claim), jobOf(storage, claim.jobId)), (false, leased), s"$operation once a unit's read finds the lease ended")
    }
  }}

  test("a claim's take offers the rule the head's job of a source whose Running job it ends: where the lease of an older revision's job ends between a claim's read and its take, the take ends that job superseded and takes the head's job that waited for it, as the rule says of that state, and not the job that the read found; so in a lane and in today's order") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture)
    /** `owner` has two sources. The job of the one that today's order asks first is taken under a short lease and
      * its source gets its next revision, whose job waits for the taken one and, in the waiting order, longer than
      * the other source's job. `claimed`, a claim for the owner, reads while the lease is valid and makes its take
      * once the lease has ended. */
    def overtaken(owner: String)(claimed: => Option[Claim]): Unit = {
      val List(older, beside) = List(ingested(storage, owner), ingested(storage, owner)).sortBy(_.source)(using ClaimRule.sourceOrder): @unchecked
      val first = owned(storage, owner, lease = 4).getOrElse(fail("the owner's first job is claimable"))
      assertEquals(first.jobId, older.job)
      val next = revised(storage, older)
      hooks(storage).plant(beside.job)(_.copy(waitingSince = jobOf(storage, next.job).waitingSince.map(_.plusSeconds(60))))
      val leased = jobOf(storage, older.job)
      val units = new ConcurrentLinkedQueue[String]
      gate.before = name => { units.add(name); if (name == Units.Claim) while (!now(storage).isAfter(leased.until.get)) Thread.sleep(50) }
      val taken = try claimed finally gate.before = _ => ()
      assertEquals(units.asScala.toList, List(Units.Claim), "the claim's read found the older job under its lease: nothing to end, and the other source's job to take")
      assertEquals((taken.map(_.jobId), jobOf(storage, older.job).error, jobOf(storage, beside.job).state), (Some(next.job), Some(Jobs.supersededRevision), JobState.Queued), owner)
    }
    overtaken("a")(storage.claimInLane(profiles, ClaimScope.Owner("a"), 300, ClaimLane.of(2, 1, 1)) match { case ClaimOutcome.Claimed(claim) => Some(claim); case _ => None })
    overtaken("b")(owned(storage, "b"))
  }}

  test("a job of an older revision that a claim finds endable when it begins is ended before the claim's take and stays ended whatever becomes of the take: a claim that fails where it reads the revision it would take, of the head's job that waited for the ended one, has ended the older job; made again once the revision reads, it takes the head's job") { MongoFixture { fixture =>
    val storage = started(fixture)
    val older = ingested(storage, "a")
    assertEquals(owned(storage).map(_.jobId), Some(older.job))
    val next = revised(storage, older)
    assertEquals(jobOf(storage, older.job).state, JobState.Running, "a valid lease keeps its claim under a newer head")
    hooks(storage).advance(301.seconds)
    // The document of the head's revision cannot be read: it lacks a field.
    val revisions = Revisions.collection.name
    val whole = storage.reading(_.in(revisions).get(Revisions.key(next.source, next.revision))).getOrElse(fail("the document of the head's revision"))
    val broken = whole.clone(); broken.remove("binding")
    storage.writing(_.in(revisions).put(broken))
    val failure = intercept[StorageFailure](owned(storage))
    assertEquals((failure.failureClass, failure.state), (StorageFailureClass.Fault, Some("stored-row")))
    assertEquals({ val job = jobOf(storage, older.job); (job.state, job.error, job.until) }, (JobState.Failed, Some(Jobs.supersededRevision), None), "ended before the take, whatever became of it")
    assertEquals(facts(jobOf(storage, next.job)), (JobState.Queued, 0L, 0))
    storage.writing(_.in(revisions).put(whole))
    assertEquals(owned(storage).map(_.jobId), Some(next.job))
  }}

  test("a record that is repeated for a claim that is no longer current is answered as the in-memory archive answers it: a provider's record with the record that the job stands as, also where the claim's owner is disabled, whatever the owner's indexing, and `Ended` where the indexing no longer admits the claim of an enabled owner; a transient record with its record in each of these states") { MongoFixture { fixture =>
    val storage = started(fixture)
    // The same store under a configuration whose owners' indexing is off: an owner's own choice is the account plane's.
    val off = beside(fixture, of = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false)))
    val refused = ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1))
    def deadline: Deadline = Deadline.now + 30.seconds
    /** A record, and whether each repetition of it answers that record: with the owner as it was; with the owner
      * disabled; with the owner disabled and its indexing off; with the owner enabled again, its indexing off. */
    def repeated(record: () => Any, disable: () => Unit, indexingOff: () => Unit, enable: () => Unit): (Any, List[Boolean]) = {
      val first = record()
      val asItWas = record() == first
      disable()
      val disabled = record() == first
      indexingOff()
      val disabledAndOff = record() == first
      enable()
      (first, List(asItWas, disabled, disabledAndOff, record() == first))
    }
    /** The same on the in-memory archive, where the owner chooses its indexing. */
    def reference(record: (SessionArchive, Claim) => Any): List[Boolean] = {
      var answers = List.empty[Boolean]
      MemoryAdapter.store(config) { memory =>
        memory.archive.ingest("a", Fixtures.snapshot())
        val claim = memory.archive.claim(memory.archive.knownProfiles, ClaimScope.Owner("a"), 300).getOrElse(fail("the reference's job is claimable"))
        answers = repeated(() => record(memory.archive, claim), () => memory.disable("a"), () => memory.chooseIndexing("a", false), () => memory.enable("a"))._2
      }
      answers
    }
    def here(owner: String)(record: (SessionArchive, Claim) => Any): (Any, List[Boolean], StoredJob) = {
      val queued = ingested(storage, owner)
      val claim = owned(storage, owner).getOrElse(fail(s"the job of $owner is claimable"))
      var archive: SessionArchive = storage
      val (first, answers) = repeated(() => record(archive, claim), () => disable(storage, owner), () => archive = off, () => enable(storage, owner))
      (first, answers, jobOf(storage, queued.job))
    }
    val provider: (SessionArchive, Claim) => Any = (archive, claim) => archive.holdProvider(claim, refused, deadline)
    val (held, repeatedProvider, left) = here("a")(provider)
    assertEquals(held, ProviderOutcome.Held(1, left.until.getOrElse(fail("the job is held"))), "the repetitions wrote nothing")
    // The port's sentence of `holdProvider` reads otherwise for the third state (`Ended` while the indexing no longer
    // admits the claim). The stores ask the owner's indexing of an enabled owner with the claim's target alone, and
    // answer the record: DummyArchive.holdProvider, PostgresArchive.holdProvider, Records.holdProvider on ClickHouse.
    assertEquals((repeatedProvider, reference(provider)), (List(true, true, true, false), List(true, true, true, false)))
    val transient: (SessionArchive, Claim) => Any = (archive, claim) => archive.holdTransient(claim, Some(IndexingStage.Publication), deadline)
    val (kept, repeatedTransient, stands) = here("b")(transient)
    assertEquals(kept, TransientOutcome.Held(1, stands.until.getOrElse(fail("the job is held"))), "the repetitions wrote nothing")
    assertEquals((repeatedTransient, reference(transient)), (List(true, true, true, true), List(true, true, true, true)))
  }}

  test("an operation that reads a claim's attempt takes no claim whose attempt this storage did not hand out: the authorization of a model dispatch, a renewal, a transient record and a provider's record refuse it, internal, and the job is as it was") { MongoFixture { fixture =>
    val storage = started(fixture)
    val queued = ingested(storage, "a")
    val claim = owned(storage).get
    val foreign = claim.copy(attempt = ClaimAttempt.unclaimed())
    val before = (jobOf(storage, queued.job), head(storage))
    def deadline: Deadline = Deadline.now + 30.seconds
    List[(String, () => Any)](
      "authorizeModelDispatch" -> (() => storage.authorizeModelDispatch(foreign)),
      "renew" -> (() => storage.renew(foreign, 300)),
      "holdTransient" -> (() => storage.holdTransient(foreign, None, deadline)),
      "holdProvider" -> (() => storage.holdProvider(foreign, ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1)), deadline))
    ).foreach { (operation, call) =>
      assertEquals(try { call(); "admitted" } catch { case refused: DomainError => refused.code }, "internal", operation)
      assertEquals((jobOf(storage, queued.job), head(storage)), before, operation)
    }
    // So for a claim that is no longer current.
    val stale = foreign.copy(fence = foreign.fence - 1)
    List[() => Any](() => storage.authorizeModelDispatch(stale), () => storage.renew(stale, 300), () => storage.holdTransient(stale, None, deadline)).foreach(call => assertEquals(intercept[DomainError](call()).code, "internal"))
    storage.authorizeModelDispatch(claim)
    assert(storage.renew(claim, 300), "the claim with its own attempt is current")
  }}

  test("a claim judges at most so many Running jobs as its bound says: with one more Running among the owners it asks it is refused, internal, and takes nothing; and it names at most so many owners in a statement: asking more, it reads them in groups and still takes the first job of its order") { MongoFixture { fixture =>
    val storage = started(fixture)
    def bounded(running: Int, asked: Int): MongoStorage = beside(fixture, Limits.production.copy(jobs = Limits.production.jobs.copy(running = running, asked = asked)))
    assertEquals((Limits.production.jobs.running, Limits.production.jobs.asked), (4096, 1000))
    // Owners a, b and c with two jobs each; both of c and one of b are in work.
    val queued = List("a", "a", "b", "b", "c", "c").map(owner => owner -> ingested(storage, owner))
    val working = List("c", "c", "b").map(owner => owned(storage, owner).getOrElse(fail("a queued job is free")).jobId)
    val before = head(storage)
    val refusal = intercept[DomainError](bounded(running = 2, asked = 1000).claim(profiles, ClaimScope.AllOwners, 300))
    assertEquals((refusal.code, refusal.detail), ("internal", "more than 2 jobs of the asked owners are Running"))
    assertEquals(intercept[DomainError](bounded(running = 2, asked = 1).claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(2, 1, 1))).code, "internal", "the Running jobs of every group count")
    assertEquals(head(storage), before, "a refused claim took nothing")
    // The Running jobs of one owner are within that bound.
    assertEquals(bounded(running = 2, asked = 1000).claim(profiles, ClaimScope.Owner("c"), 300), None)
    // Groups of one owner. The waiting order takes the job that waits longest, whichever group its owner is in;
    // today's order asks the owners in the order of their ids.
    val grouped = bounded(running = 6, asked = 1)
    val free = queued.filterNot((_, of) => working.contains(of.job))
    val oldest = free.collectFirst { case ("b", of) => of }.getOrElse(fail("b has a job left"))
    hooks(storage).plant(oldest.job)(row => row.copy(waitingSince = row.waitingSince.map(_.minusSeconds(3600))))
    assertEquals(lane(grouped, 2).map(_.jobId), Some(oldest.job))
    val ofA = free.collect { case ("a", of) => of }.sortBy(_.source)(using ClaimRule.sourceOrder)
    assertEquals(grouped.claim(profiles, ClaimScope.AllOwners, 300).map(_.jobId), Some(ofA(0).job))
    assertEquals(grouped.claim(profiles, ClaimScope.AllOwners, 300).map(_.jobId), Some(ofA(1).job))
    assertEquals((grouped.claim(profiles, ClaimScope.AllOwners, 300), lane(grouped, 0)), (None, None), "every job is in work")
  }}

  test("a claim's unit counts what it writes and is refused beyond the bounds of a unit before its first write, unit-too-large: a claim that would end three jobs superseded under a bound of two documents ends none and takes nothing; under the bound that holds them it ends them in a unit of its own and takes the head's job") { MongoFixture { fixture =>
    val storage = started(fixture); val view = hooks(storage)
    // Three sources of owner a, each with a Running job of its first revision whose lease has ended under a newer head.
    val olders = (0 until 3).map { _ =>
      val older = ingested(storage, "a"); val claim = owned(storage).get
      assertEquals(claim.jobId, older.job)
      older -> revised(storage, older)
    }.toList
    val past = now(storage).minusSeconds(60)
    olders.foreach((older, _) => view.plant(older.job)(_.copy(until = Some(past))))
    val before = (olders.map((older, next) => (jobOf(storage, older.job), jobOf(storage, next.job))), head(storage))
    def under(documents: Int, entries: Int): MongoStorage = beside(fixture, Limits.production.copy(unit = UnitBounds(documents, entries)))
    def refused(claim: => Any): String = {
      val failure = intercept[StorageFailure](claim)
      assertEquals((failure.failureClass, failure.state), (StorageFailureClass.UnitTooLarge, Some("unit-bounds")))
      failure.origin.getMessage
    }
    assertEquals(refused(under(2, 100).claim(profiles, ClaimScope.Owner("a"), 300)), "a unit would write 3 documents and 15 index entries, and one unit of this store writes at most 2 and 100")
    assertEquals(refused(under(100, 14).claimInLane(profiles, ClaimScope.AllOwners, 300, ClaimLane.of(2, 1, 1))), "a unit would write 3 documents and 15 index entries, and one unit of this store writes at most 100 and 14")
    assertEquals((olders.map((older, next) => (jobOf(storage, older.job), jobOf(storage, next.job))), head(storage)), before, "a refused claim ended nothing and took nothing")
    val taken = under(3, 15).claim(profiles, ClaimScope.Owner("a"), 300).getOrElse(fail("the heads' jobs are free once the older ones are ended"))
    assertEquals(olders.map((older, _) => jobOf(storage, older.job).error).distinct, List(Some(Jobs.supersededRevision)))
    assertEquals((olders.map(_._2.job).contains(taken.jobId), head(storage)), (true, before._2 + 2), "the unit that ended the three, and the take")
  }}

  test("every unit of jobs that ends a job superseded removes what the job kept for its windows within the storage's own bound of a supersession, and beyond it lists the job for the later removal: a claim's unit of its own, a take, a parking, a record and a deferral under a newer head, and a start; under production's bound the same end removes what the job kept") { MongoFixture { fixture =>
    // A window keeps its document and a chunk of its kept parts: the two windows of a job are beyond three documents.
    val narrow = Limits.production.copy(jobs = Limits.production.jobs.copy(checkpoints = CheckpointLimits.production.copy(valueChunks = 2, superseded = 3)))
    val gate = new UnitGate
    val storage = started(fixture, narrow, gate)
    val off = beside(fixture, narrow, of = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false)))
    val view = hooks(storage)
    /** A source of owner a whose job is taken and has kept the answers of two windows, and then is of an older
      * revision than its source's head, still Running under its lease: the claim, and the head's job. */
    def keeping(): (Claim, Queued) = {
      val older = ingested(storage, "a")
      val claim = owned(storage).getOrElse(fail("the job is claimable"))
      assertEquals(claim.jobId, older.job)
      (0 to 1).foreach { window =>
        val key = IndexCheckpoints.annotation(claim, window, Json.fromString(s"the input of window $window"))
        val partial = AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(2, 0), false, "synthetic goal", Nil))), 8, 2, 1, Vector(2), UUID.randomUUID())
        storage.reserveAnnotation(claim, key, false) match {
          case AnnotationReservation.Reserved(attempt) => storage.continueAnnotation(claim, key, attempt, partial)
          case other => fail(s"a reservation was to be made: $other")
        }
      }
      claim -> revised(storage, older)
    }
    def windows(job: UUID): Int = fixture.db.rows(Windows.collection.name).count(_.getString("_id").getValue.startsWith(job.toString))
    def listed: Set[UUID] = storage.reading(WindowLeftovers.first(_, 100)).flatMap(_.jobs).toSet
    /** `job` ended superseded, and what it kept: listed and still there, or removed. */
    def ended(job: UUID, left: Boolean, what: String): Unit =
      assertEquals((jobOf(storage, job).error, listed(job), windows(job)), (Some(Jobs.supersededRevision), left, if (left) 2 else 0), what)
    /** No job of owner a is claimable afterwards: each is taken and failed for good. */
    def drained(): Unit = while (owned(storage).map(storage.fail(_, AnnotationAttempts.exhaustedCode)).nonEmpty) {}
    // A claim's unit of its own: the older job's lease has ended when the claim reads.
    val (first, _) = keeping()
    view.advance(301.seconds)
    assert(owned(storage).nonEmpty)
    ended(first.jobId, left = true, "a claim's unit of its own")
    drained()
    // A take: the older job's lease ends between the claim's read, which found another source's job, and its take.
    val (second, _) = keeping()
    ingested(storage, "a")
    val units = new ConcurrentLinkedQueue[String]
    gate.before = name => { units.add(name); if (name == Units.Claim) view.advance(301.seconds) }
    try assert(owned(storage).nonEmpty) finally gate.before = _ => ()
    assertEquals(units.asScala.toList, List(Units.Claim), "the claim's read found nothing to end")
    ended(second.jobId, left = true, "a take")
    drained()
    // A parking, a record and a deferral, each under a newer head.
    val (parked, _) = keeping()
    off.fail(parked, "model-timeout")
    ended(parked.jobId, left = true, "a parking")
    drained()
    val (failed, _) = keeping()
    storage.fail(failed, "model-timeout")
    ended(failed.jobId, left = true, "a record")
    drained()
    val (deferred, _) = keeping()
    assert(!storage.defer(deferred, 150))
    ended(deferred.jobId, left = true, "a deferral")
    drained()
    // A start, of another process under the same bounds.
    val (running, _) = keeping()
    beside(fixture, narrow).start(declared(), _ => ())
    ended(running.jobId, left = true, "a start")
    drained()
    // Production's bound holds what a job kept: the same end removes it.
    val (removed, _) = keeping()
    beside(fixture).fail(removed, "model-timeout")
    ended(removed.jobId, left = false, "under production's bound")
    assertEquals(listed, Set(first, second, parked, failed, deferred, running).map(_.jobId))
  }}

  test("a start ends the unfinished jobs of revisions older than their source's head superseded, whatever their lease, and gives every other unfinished job that lacks them the time since which it waits, the phase's one time, and its class; a job that has both, and a finished job, stay as they are; it reports how many it filled, and a second start finds nothing to do and writes nothing") { MongoFixture { fixture =>
    val storage = started(fixture); val view = hooks(storage)
    def start(of: MongoStorage = storage): List[String] = { val lines = mutable.ListBuffer.empty[String]; of.start(declared(), line => { lines += line; () }); lines.toList }
    // a: revision 1 Running under a valid lease, which the switch to revision 2 left to its claim.
    val leased = ingested(storage, "a"); val attempt = owned(storage).get
    val waiting = revised(storage, leased)
    assertEquals((attempt.jobId, jobOf(storage, leased.job).state), (leased.job, JobState.Running))
    // b: jobs as an older release queued them, without their claim-order values: one of them retried, one with a time.
    val bare = ingested(storage, "b"); val retried = ingested(storage, "b"); val timed = ingested(storage, "b")
    view.plant(bare.job)(_.copy(waitingSince = None, bulk = None))
    storage.writing(unit => JobDocs.put(unit, JobDocs.get(unit, retried.job).get.copy(waitingSince = None, bulk = None, retryEpoch = 1L)))
    val since = now(storage).minusSeconds(7200)
    view.plant(timed.job)(_.copy(waitingSince = Some(since), bulk = None))
    // c: a job that has both values, a Failed one and a Complete one without them.
    val whole = ingested(storage, "c"); val failed = ingested(storage, "c"); val complete = ingested(storage, "c")
    view.plant(failed.job)(_.copy(state = JobState.Failed, error = Some("synthetic-failure"), waitingSince = None, bulk = None))
    view.plant(complete.job)(_.copy(state = JobState.Complete, waitingSince = None, bulk = None))
    val untouched = List(waiting.job, whole.job, failed.job, complete.job).map(id => id -> jobOf(storage, id))
    val (before, earliest) = (head(storage), now(storage))
    assertEquals(start(), List("claim order start fill rows=3"))
    val latest = now(storage)
    assertEquals(head(storage), before + 1, "one unit")
    val ended = jobOf(storage, leased.job)
    assertEquals((ended.state, ended.error, ended.failureStage, ended.until, ended.fence, ended.attempts), (JobState.Failed, Some(Jobs.supersededRevision), None, None, attempt.fence + 1, 1))
    assert(!storage.renew(attempt, 300), "the claim that the start ended is no longer current")
    val filled = List(bare.job, retried.job, timed.job).map(id => jobOf(storage, id))
    assertEquals(filled.map(_.bulk), List(Some(false), Some(true), Some(false)))
    assertEquals(filled(2).waitingSince, Some(since), "a value a job has is not changed")
    assert(filled(0).waitingSince == filled(1).waitingSince && filled(0).waitingSince.exists(at => !at.isBefore(earliest) && !at.isAfter(latest)), s"one time, the phase's: ${filled.map(_.waitingSince)}")
    assertEquals(untouched.map((id, _) => id -> jobOf(storage, id)), untouched)
    assertEquals((start(), start(beside(fixture)), head(storage)), (List("claim order start fill rows=0"), List("claim order start fill rows=0"), before + 1))
    assertEquals(owned(storage).map(_.jobId), Some(waiting.job), "the head that the older job held up is claimed now")
  }}

  test("a start whose jobs' step would write more than a unit may write is refused unit-too-large before it writes, and the start made under bounds that hold it does all of it") { MongoFixture { fixture =>
    val storage = started(fixture); val view = hooks(storage)
    val jobs = (0 until 4).map(_ => ingested(storage, "a").job).toList
    jobs.foreach(job => view.plant(job)(_.copy(waitingSince = None, bulk = None)))
    val before = (jobs.map(jobOf(storage, _)), head(storage))
    val failure = intercept[StorageFailure](beside(fixture, Limits.production.copy(unit = UnitBounds(3, 100))).start(declared(), line => fail(s"a refused start reported $line")))
    assertEquals((failure.failureClass, failure.state, failure.origin.getMessage), (StorageFailureClass.UnitTooLarge, Some("unit-bounds"),
      "a unit would write 4 documents and 20 index entries, and one unit of this store writes at most 3 and 100"))
    assertEquals((jobs.map(jobOf(storage, _)), head(storage)), before)
    val lines = mutable.ListBuffer.empty[String]
    beside(fixture, Limits.production.copy(unit = UnitBounds(4, 20))).start(declared(), line => { lines += line; () })
    assertEquals((lines.toList, jobs.map(jobOf(storage, _).bulk).distinct, head(storage)), (List("claim order start fill rows=4"), List(Some(false)), before._2 + 1))
  }}

  test("reseedClaimOrder gives every unfinished job one time, the unit's, and files it as fresh work unless it was retried; it changes no state, fence, run or attempt, finished jobs stay, and a second call changes the time alone; beyond the bounds of a unit it is refused before it writes; an unfinished job whose document the storage did not write so fails it, stored-row, before it writes; a store that no start laid out is refused") { MongoFixture { fixture =>
    val storage = started(fixture); val view = hooks(storage)
    val jobs = (0 until 4).map(_ => ingested(storage, "a").job).toList
    view.plant(jobs(0))(_.copy(waitingSince = None, bulk = None)); view.plant(jobs(1))(_.copy(bulk = Some(true)))
    view.plant(jobs(2))(_.copy(state = JobState.Failed, error = Some("synthetic-failure"), bulk = Some(true)))
    storage.writing(unit => JobDocs.put(unit, JobDocs.get(unit, jobs(3)).get.copy(retryEpoch = 1L)))
    val claim = owned(storage).get
    val kept = jobs.map(jobOf(storage, _)); val (before, earliest) = (head(storage), now(storage))
    assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(3, 1))
    val seeded = jobs.map(jobOf(storage, _))
    val times = List(0, 1, 3).map(seeded(_).waitingSince).distinct
    assert(times.size == 1 && times.head.exists(at => !at.isBefore(earliest) && !at.isAfter(now(storage))), s"one time, the unit's: $times")
    assertEquals(List(0, 1, 3).map(seeded(_).bulk), List(Some(false), Some(false), Some(true)))
    assertEquals(seeded.zip(kept).map((now, was) => now.copy(waitingSince = was.waitingSince, bulk = was.bulk)), kept, "nothing else of a job changes")
    assertEquals((seeded(2), head(storage)), (kept(2), before + 1))
    assert(storage.renew(claim, 300), "a claim taken before the renewal is current")
    assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(3, 1))
    assertEquals(jobs.map(jobOf(storage, _)).map(_.bulk), seeded.map(_.bulk))
    // Three unfinished jobs are three documents and fifteen index entries.
    val narrow = beside(fixture, Limits.production.copy(unit = UnitBounds(2, 100)))
    val unchanged = (jobs.map(jobOf(storage, _)), head(storage))
    val failure = intercept[StorageFailure](narrow.reseedClaimOrder())
    assertEquals((failure.failureClass, failure.state, failure.origin.getMessage), (StorageFailureClass.UnitTooLarge, Some("unit-bounds"),
      "a unit would write 3 documents and 15 index entries, and one unit of this store writes at most 2 and 100"))
    assertEquals((jobs.map(jobOf(storage, _)), head(storage)), unchanged)
    assertEquals(beside(fixture, Limits.production.copy(unit = UnitBounds(3, 15))).reseedClaimOrder(), ClaimOrderReseed(3, 1))
    // A job whose document lacks the field that the renewal's updates select by: they would pass it over.
    val whole = fixture.db.rows(JobDocs.collection.name).find(_.getString("_id").getValue == jobs(1).toString).getOrElse(fail("the job's document"))
    val without = whole.clone(); without.remove("retryEpoch")
    storage.writing(_.in(JobDocs.collection.name).put(without))
    val planted = (List(0, 3).map(index => jobOf(storage, jobs(index))), head(storage))
    val broken = intercept[StorageFailure](storage.reseedClaimOrder())
    assertEquals((broken.failureClass, broken.state), (StorageFailureClass.Fault, Some("stored-row")))
    assertEquals((List(0, 3).map(index => jobOf(storage, jobs(index))), head(storage)), planted, "nothing was written")
    storage.writing(_.in(JobDocs.collection.name).put(whole))
    // A database that no start laid out.
    assertEquals(MongoFixture { bare => val unprepared = beside(bare); unprepared.direct(_.prepare()); intercept[DomainError](unprepared.reseedClaimOrder()).code }, "migration-required")
  }}
}
