package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.JobState
import java.util.UUID
import ponygirls.mongodb.WriteUnit
import scala.concurrent.duration.*

/** The authority of a claim on the MongoDB storage (Authority, Standing, ClaimUnits), over documents that the cases
  * write themselves: the four documents a claim's standing is read from, what each of them must say for the claim to
  * be current, the instant by which its lease is judged, the job of a claim that may write the ledger or accepted
  * work, and the supersession that a unit of a claim admits before it writes. What the operations of a claim do on
  * that authority is MongoJobsTest's and the contract suites'. */
final class MongoAuthorityTest extends munit.FunSuite {
  override val munitTimeout: Duration = 2.minutes
  private val config = Fixtures.config()
  private val profile = IndexProfileCatalog.current(config).preferred.profile
  private def started(fixture: MongoFixture, limits: Limits = Limits.production): MongoStorage = {
    val storage = fixture.storage(fixture.store(), config, limits, UnitSeam.none)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }
  /** A source of owner a at its second revision, its job Running under a lease of five minutes from the store's
    * clock, and the claim that holds the job, as a take hands it out. */
  private final case class Held(source: StoredSource, job: StoredJob, claim: Claim)
  private def held(storage: MongoStorage): Held = storage.writing { unit =>
    val source = StoredSource(UUID.randomUUID(), "a", Wire.hash(UUID.randomUUID().toString), 2, tombstone = false, "producer-session", None, None)
    val job = StoredJob(UUID.randomUUID(), source.id, "a", 2, profile, JobState.Running, 3L, UUID.randomUUID(), 1, Some(unit.now.plusSeconds(300)), None, None, 0, None, 0L, 0L,
      Some(unit.now), Some(false), 0, 0L)
    Sources.insert(unit, source)
    JobDocs.put(unit, job)
    val snapshot = Fixtures.snapshot(); val messages = ClaimedMessages.decoded(Nil)
    Held(source, job, Claim(job.id, source.id, 2, 3L, profile, snapshot, "a", 0L, job.run, RevisionBinding.captured(UUID.randomUUID(), source.id, 2, snapshot, messages), messages,
      new MongoAttempt(0L), 0L))
  }
  private def standing(storage: MongoStorage, claim: Claim): Standing = storage.reading(storage.standing(_, claim))
  /** What a standing says: targeted, admitted, the head, whether the job stands, is held and is leased, and whether
    * the claim is current. */
  private def said(standing: Standing): (Boolean, Boolean, Option[Int], Boolean, Boolean, Boolean, Boolean) =
    (standing.targeted, standing.admitted, standing.head, standing.standing.nonEmpty, standing.held.nonEmpty, standing.leased.nonEmpty, standing.current.nonEmpty)
  private val current = (true, true, Some(2), true, true, true, true)
  private def stale(body: => Any): Unit = assertEquals(intercept[DomainError](body), DomainError("stale-claim", "indexing claim is no longer current"))

  test("a claim's standing is its job, its source, its owner's user and its owner's target as one unit reads them, with the owners' indexing and whether the deployment executes the claim's profile; a claim as a take hands it out is current, with its job and its source's head") { MongoFixture { fixture =>
    val storage = started(fixture)
    val of = held(storage)
    val found = standing(storage, of.claim)
    assertEquals((found.job, found.source, found.user.map(user => (user.id, user.enabled)), found.target, found.indexing, found.executed),
      (Some(of.job), Some(of.source), Some(("a", true)), Some(OwnerTarget(profile, 0L)), Indexing(config.indexingPolicy.defaultEnabled, 0L), true))
    assertEquals(said(found), current)
    assertEquals(found.current, Some((of.job, 2)))
    assertEquals(found, storage.reading(unit => Authority.read(unit, of.claim, storage.ownerIndexing(unit, of.claim.owner, None), Set(profile))).copy(judged = found.judged))
  }}

  test("what a claim must be to be current: of its job's fence, run, revision, profile and indexing epoch, of its source and that source's owner, of its owner's target, and of the revision it was bound to; any other claim of the job is not current, and each says why") { MongoFixture { fixture =>
    val storage = started(fixture)
    val of = held(storage)
    val claim = of.claim
    def under(changed: Claim): (Boolean, Boolean, Option[Int], Boolean, Boolean, Boolean, Boolean) = said(standing(storage, changed))
    assertEquals(under(claim), current)
    assertEquals(under(claim.copy(targetEpoch = 1L)), (false, true, Some(2), true, true, true, false), "another target epoch")
    assertEquals(under(claim.copy(indexingEpoch = 1L)), (true, false, Some(2), false, false, false, false), "another indexing epoch")
    assertEquals(under(claim.copy(fence = 2L)), (true, true, Some(2), false, false, false, false), "an earlier fence")
    assertEquals(under(claim.copy(runId = UUID.randomUUID())), (true, true, Some(2), false, false, false, false), "another run")
    assertEquals(under(claim.copy(revision = 1)), (true, true, Some(2), false, false, false, false), "an older revision than the job's")
    assertEquals(under(claim.copy(revision = 3)), (true, true, None, false, false, false, false), "a revision the source does not have yet")
    assertEquals(under(claim.copy(profile = "another-profile")), (false, true, Some(2), false, false, false, false), "another profile")
    assertEquals(under(claim.copy(owner = "b")), (true, true, None, true, true, true, false), "another owner than the source's")
    assertEquals(under(claim.copy(owner = "nobody")), (false, true, None, true, true, true, false), "no user")
    assertEquals(under(claim.copy(jobId = UUID.randomUUID())), (true, true, Some(2), false, false, false, false), "no such job")
    assertEquals(under(claim.copy(sessionId = UUID.randomUUID())), (true, true, None, false, false, false, false), "no such source")
    // Everything the store keeps says the claim is current, but the claim is not of the revision it was bound to.
    assertEquals(under(claim.copy(snapshot = Fixtures.snapshot())), (true, true, Some(2), true, true, true, false), "another envelope than the binding's")
  }}

  test("what the store must keep for a claim to be current: its owner enabled and under the claim's target, a profile the deployment executes, the owners' indexing on, its source alive, its owner's and at a head not older than the claim's revision, and its job Running under the claim's fence with a lease") { MongoFixture { fixture =>
    val storage = started(fixture)
    val of = held(storage)
    /** What the claim's standing says after `change`, which `restore` then undoes. */
    def after(change: WriteUnit => Unit)(restore: WriteUnit => Unit): (Boolean, Boolean, Option[Int], Boolean, Boolean, Boolean, Boolean) = {
      storage.writing(change)
      val found = said(standing(storage, of.claim))
      storage.writing(restore)
      assertEquals(said(standing(storage, of.claim)), current, "restored")
      found
    }
    def source(change: StoredSource => StoredSource): (Boolean, Boolean, Option[Int], Boolean, Boolean, Boolean, Boolean) =
      after(unit => Sources.collection.in(unit).put(Sources.document(change(of.source))))(unit => Sources.collection.in(unit).put(Sources.document(of.source)))
    def job(change: StoredJob => StoredJob): (Boolean, Boolean, Option[Int], Boolean, Boolean, Boolean, Boolean) = after(JobDocs.put(_, change(of.job)))(JobDocs.put(_, of.job))
    assertEquals(after(Users.enable(_, "a", false))(Users.enable(_, "a", true)), (false, true, Some(2), true, true, true, false), "the owner disabled")
    assertEquals(after(Targets.put(_, "a", OwnerTarget(profile, 1L)))(Targets.put(_, "a", OwnerTarget(profile, 0L))), (false, true, Some(2), true, true, true, false), "the target at its next epoch")
    assertEquals(after(Targets.put(_, "a", OwnerTarget("another-profile", 0L)))(Targets.put(_, "a", OwnerTarget(profile, 0L))), (false, true, Some(2), true, true, true, false), "another target")
    assertEquals(source(_.copy(head = 3)), (true, true, Some(3), true, true, true, true), "a newer head leaves the claim current")
    assertEquals(source(_.copy(head = 1)), (true, true, None, true, true, true, false), "a head older than the claim's revision")
    assertEquals(source(_.copy(tombstone = true)), (true, true, None, true, true, true, false), "a removed source")
    assertEquals(source(_.copy(owner = "b")), (true, true, None, true, true, true, false), "another owner's source")
    assertEquals(job(_.copy(fence = 4L)), (true, true, Some(2), false, false, false, false), "a later fence")
    assertEquals(job(_.copy(run = UUID.randomUUID())), (true, true, Some(2), false, false, false, false), "another run")
    assertEquals(job(_.copy(indexingEpoch = 1L)), (true, true, Some(2), false, false, false, false), "an attempt of another indexing epoch")
    // A record of the claim's attempt keeps the fence: the job stands, and is no longer held.
    assertEquals(job(kept => kept.copy(state = JobState.Queued, until = kept.until.map(_.plusSeconds(60)))), (true, true, Some(2), true, false, false, false), "held by a record")
    assertEquals(job(_.copy(state = JobState.Failed, until = None)), (true, true, Some(2), true, false, false, false), "Failed by a record")
    assertEquals(job(_.copy(until = None)), (true, true, Some(2), true, true, false, false), "Running without a lease")
    assertEquals(job(kept => kept.copy(until = kept.until.map(_.minusSeconds(301)))), (true, true, Some(2), true, true, false, false), "a lease that has ended")
    // The same store under other deployments: one that does not execute the claim's profile, and one whose owners'
    // indexing is off.
    val other = fixture.storage(fixture.store(), config.copy(embedding = config.embedding.copy(revision = "another-space")), Limits.production, UnitSeam.none)
    assertEquals((other.knownProfiles.contains(profile), said(standing(other, of.claim))), (false, (false, true, Some(2), true, true, true, false)))
    val off = fixture.storage(fixture.store(), config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false)), Limits.production, UnitSeam.none)
    assertEquals((off.reading(off.ownerIndexing(_, of.claim.owner, None)), said(standing(off, of.claim))), (Indexing(false, 0L), (true, false, Some(2), true, true, true, false)))
  }}

  test("a lease is judged once, at its unit's judging instant: valid while its end is after that instant, so a lease whose end is the unit's reading of the clock has ended, and one that ends a millisecond later has not") { MongoFixture { fixture =>
    val storage = started(fixture)
    val of = held(storage)
    val found = standing(storage, of.claim)
    val end = of.job.until.get
    assertEquals(List(end.minusNanos(1000L), end, end.plusNanos(1000L)).map(at => found.copy(judged = at).leased.nonEmpty), List(true, false, false))
    val (atReading, later) = storage.writing { unit =>
      JobDocs.put(unit, of.job.copy(until = Some(unit.now)))
      val ended = storage.standing(unit, of.claim)
      assertEquals(ended.judged, JobDocs.judged(unit))
      JobDocs.put(unit, of.job.copy(until = Some(unit.now.plusMillis(1))))
      (said(ended), said(storage.standing(unit, of.claim)))
    }
    assertEquals((atReading, later), ((true, true, Some(2), true, true, false, false), current))
  }}

  test("the job of a claim that may write the ledger or accepted work is the job of a current claim: stale-claim for any other, and with kept parts also for a claim whose revision is no longer its source's head; a claim whose attempt this storage did not hand out is internal, current or not, and so is a job in another budget epoch than the claim's attempt") { MongoFixture { fixture =>
    val storage = started(fixture)
    val of = held(storage)
    def authorized(claim: Claim, prefix: Boolean): StoredJob = storage.reading(unit => storage.authorized(storage.standing(unit, claim), prefix))
    assertEquals((authorized(of.claim, prefix = false), authorized(of.claim, prefix = true)), (of.job, of.job))
    stale(authorized(of.claim.copy(fence = 2L), prefix = false))
    storage.writing(Sources.advance(_, of.source.id, 3))
    assertEquals(authorized(of.claim, prefix = false), of.job, "under a newer head the claim keeps its other writes")
    stale(authorized(of.claim, prefix = true))
    storage.writing(Users.enable(_, "a", false))
    stale(authorized(of.claim, prefix = false))
    storage.writing(Users.enable(_, "a", true))
    // The attempt that the claim carries names the budget epoch of the ledger: the job's, for a claim made here.
    val attempt = MongoAttempt.of(of.claim)
    assertEquals((attempt.retryEpoch, MongoAttempt.epoch(of.claim), attempt.progressed, attempt.toString), (0L, 0L, false, "MongoAttempt"))
    attempt.advance()
    assert(attempt.progressed)
    // A claim of another kind of attempt is taken by nothing that reads the attempt, although its job is in epoch 0.
    val foreign = of.claim.copy(attempt = ClaimAttempt.unclaimed())
    val unknown = DomainError("internal", "the claim's attempt was not handed out by this archive")
    assertEquals(List[() => Any](() => MongoAttempt.of(foreign), () => MongoAttempt.epoch(foreign), () => authorized(foreign, prefix = false), () => authorized(foreign.copy(fence = 2L), prefix = false))
      .map(read => intercept[DomainError](read())), List.fill(4)(unknown))
    storage.writing(JobDocs.put(_, of.job.copy(retryEpoch = 2L)))
    assertEquals(intercept[DomainError](authorized(of.claim, prefix = false)), DomainError("internal", "the claim's attempt was not handed out by this archive"))
    assertEquals(authorized(of.claim.copy(attempt = new MongoAttempt(2L)), prefix = false).retryEpoch, 2L)
  }}

  test("a unit of a claim that ends jobs superseded counts what it writes and is refused beyond the bounds of a unit before its first write, unit-too-large; within them it writes each job") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (first, second) = (held(storage).job, held(storage).job)
    val narrow = fixture.storage(fixture.store(), config, Limits.production.copy(unit = UnitBounds(1, JobDocs.collection.entries)), UnitSeam.none)
    val before = storage.reading(_.head)
    val failure = intercept[StorageFailure](narrow.writing(narrow.supersede(_, List(first, second))))
    assertEquals((failure.failureClass, failure.state, failure.origin.getMessage), (StorageFailureClass.UnitTooLarge, Some("unit-bounds"),
      "a unit would write 2 documents and 10 index entries, and one unit of this store writes at most 1 and 5"))
    assertEquals(storage.reading(unit => (JobDocs.get(unit, first.id), JobDocs.get(unit, second.id), unit.head)), (Some(first), Some(second), before))
    narrow.writing(narrow.supersede(_, List(first)))
    assertEquals(storage.reading(unit => (JobDocs.get(unit, first.id), JobDocs.get(unit, second.id), unit.head)), (Some(first.superseded), Some(second), before + 1))
    assertEquals((first.superseded.state, first.superseded.error, first.superseded.fence, first.superseded.until), (JobState.Failed, Some(Jobs.supersededRevision), first.fence + 1, None))
  }}
}
