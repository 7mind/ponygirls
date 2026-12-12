package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

/** The claim's rule against the MongoDB storage, over generated queues: what `ClaimRule` says a claim does to the
  * queue as the store shows it whole (every job with its source, every owner) is what the storage's claim does to
  * it, which reads of the queue only what its statements select: the jobs it ends, the job it takes, the charge, the
  * epochs and the facts of the take, and nothing else. The method is ClaimRuleContract's, whose generated cases set
  * an owner's indexing choice and so wait for the account plane on this store; here every owner's indexing is the
  * configuration's, and the queues hold every other kind of job the rule tells apart. A case that the rule and the
  * statements' selection disagree on fails here: a candidate that a statement left out is a job the rule's plan
  * takes and the store's claim does not. */
final class MongoClaimRuleTest extends munit.FunSuite with MongoJobFixtures {
  override val munitTimeout: Duration = 5.minutes
  private val lease = 300
  private val lanes = Vector(ClaimLane.of(0, 1, 1), ClaimLane.of(1, 1, 1), ClaimLane.of(2, 1, 1), ClaimLane.of(3, 1, 1))
  private val owners = List("a", "b", "c")

  /** A queue of every kind of job the rule tells apart, for three owners, `b` in a target epoch of its own. The
    * sources and their jobs are written through `planting`, a process beside the store's. */
  private def generated(s: MongoContractStore, planting: MongoStorage, random: scala.util.Random, count: Int): Vector[UUID] = {
    s.targetEpoch("b", 7)
    def hour(sign: Int) = Some(s.now.plusSeconds(sign * 3600L))
    def since(second: Int) = Some(java.time.Instant.parse("2026-01-01T00:00:00Z").plusSeconds(second.toLong))
    (0 until count).toVector.flatMap { i =>
      val owner = owners(i % 3)
      val first = ingested(planting, owner)
      def ordered(row: QueueRow): QueueRow = row.copy(waitingSince = since(random.nextInt(6) * 10), bulk = Some(random.nextInt(10) < 3))
      def running(row: QueueRow, sign: Int, attempts: Int, indexingEpoch: Long): QueueRow =
        row.copy(state = JobState.Running, attempts = attempts, fence = row.fence + 1, until = hour(sign), indexingEpoch = indexingEpoch)
      /** The source's next revision over the first job as it stands; then that job as `later` makes it. */
      def revisedThen(later: QueueRow => QueueRow): List[UUID] = {
        val next = revised(planting, first)
        s.plant(first.job)(later); s.plant(next.job)(ordered); List(first.job, next.job)
      }
      random.nextInt(16) match {
        case 0 => s.plant(first.job)(row => ordered(row).copy(total = Some(if (random.nextBoolean()) 150 else 40))); List(first.job)
        case 1 => s.plant(first.job)(row => ordered(row).copy(until = hour(1), error = Some(Jobs.transientCode), consecutive = 1)); List(first.job)
        case 2 => s.plant(first.job)(row => ordered(row).copy(until = hour(-1), error = Some(Jobs.transientCode), consecutive = 1)); List(first.job)
        case 3 => s.plant(first.job)(row => running(ordered(row), 1, 1 + random.nextInt(5), 0L)); List(first.job)
        case 4 => s.plant(first.job)(row => running(ordered(row), -1, 1 + random.nextInt(4), 0L).copy(total = Some(if (random.nextBoolean()) 150 else 40))); List(first.job)
        case 5 => s.plant(first.job)(row => running(ordered(row), -1, Jobs.attemptLimit, 0L)); List(first.job)
        case 6 => s.plant(first.job)(row => ordered(row).copy(attempts = Jobs.attemptLimit)); List(first.job)
        // A Running attempt of another indexing epoch than its owner's: inside its lease or past it, with attempts left or without.
        case 7 => s.plant(first.job)(row => running(ordered(row), if (random.nextBoolean()) 1 else -1, if (random.nextBoolean()) 2 else Jobs.attemptLimit, 1L)); List(first.job)
        case 8 => s.plant(first.job)(row => ordered(row).copy(state = if (random.nextBoolean()) JobState.Complete else JobState.Failed)); List(first.job)
        case 9 => s.plant(first.job)(row => ordered(row).copy(waitingSince = None, bulk = None)); List(first.job)
        // A head whose older revision is Running: with a valid lease, with one that ended after the switch, and with a
        // valid one of an attempt of another indexing epoch.
        case 10 => s.plant(first.job)(running(_, 1, 1, 0L)); revisedThen(row => row)
        case 11 => s.plant(first.job)(running(_, 1, 1, 0L)); revisedThen(_.copy(until = hour(-1)))
        case 12 => s.plant(first.job)(running(_, 1, 1, 0L)); revisedThen(_.copy(indexingEpoch = 1L))
        case _ => s.plant(first.job)(ordered); List(first.job)
      }
    }
  }
  private final case class Asked(today: Option[LargeJobs], lane: Option[ClaimLane], scope: ClaimScope)
  /** One claim, and the rule's plan of it over the queue as it stood: both must describe the same change of the
    * queue, and the claim has written a unit exactly where the plan changes a job: one where it ends jobs superseded
    * before it selects, and one where it ends jobs lease-exhausted or takes one. */
  private def claimed(s: MongoContractStore, observer: MongoStorage, asked: Asked, what: String): Boolean = {
    val before = s.queue; val profiles = s.archive.knownProfiles; val pairs = before.pairs(profiles, asked.scope)
    val plan = asked.today.fold(ClaimRule.waiting(before.rule, pairs, asked.lane.get, _ => true))(large => ClaimRule.today(before.rule, pairs, large, _ => true))
    val changed = (plan.superseded ++ plan.exhausted ++ plan.taken.map(_.job)).map(_.id)
    val rows = changed.map(id => id -> s.queueRow(id)).toMap; val earliest = s.now; val units = head(observer)
    val taken = asked.today.fold(s.archive.claimInLane(profiles, asked.scope, lease, asked.lane.get) match {
      case ClaimOutcome.Claimed(claim) => Some(claim)
      case ClaimOutcome.Idle => None
      case ClaimOutcome.Contended => fail(s"$what: a claim of this storage was contended")
    })(large => s.archive.claim(profiles, asked.scope, lease, large))
    val latest = s.now; val after = s.queue
    assertEquals(taken.map(_.jobId), plan.taken.map(_.job.id), s"$what: the job taken")
    assertEquals(head(observer) - units, (if (plan.superseded.nonEmpty) 1L else 0L) + (if (plan.exhausted.nonEmpty || plan.taken.nonEmpty) 1L else 0L), s"$what: the claim's units that wrote")
    plan.taken.zip(taken).foreach { (expected, claim) =>
      assertEquals((claim.sessionId, claim.revision, claim.profile, claim.owner, claim.targetEpoch, claim.indexingEpoch),
        (expected.job.source, expected.job.revision, expected.pair.profile, expected.pair.owner, expected.pair.targetEpoch, expected.pair.indexingEpoch), s"$what: the claim")
      assertEquals(claim.facts, expected.facts, s"$what: the facts of the take")
      val row = s.queueRow(claim.jobId); val was = rows(claim.jobId)
      assertEquals((row.state, row.attempts, row.fence, row.indexingEpoch, row.total, row.completed, row.waitingSince, row.bulk, row.error, row.consecutive),
        (JobState.Running, was.attempts + expected.charge, was.fence + 1, expected.pair.indexingEpoch, None, 0, was.waitingSince, was.bulk, was.error, was.consecutive), s"$what: the row of the take")
      assertEquals(claim.fence, row.fence, s"$what: the claim's fence")
      assert(row.until.exists(end => !end.isBefore(earliest.plusSeconds(lease.toLong)) && !end.isAfter(latest.plusSeconds(lease.toLong))), s"$what: the lease ${row.until} counted from the store's clock at the take")
    }
    def ended(jobs: List[ClaimRule.Job], code: String): Unit = jobs.foreach { job =>
      val row = s.queueRow(job.id); val was = rows(job.id)
      assertEquals((row.state, row.error, row.until, row.fence, row.attempts), (JobState.Failed, Some(code), None, was.fence + 1, was.attempts), s"$what: ${job.id} ended $code")
    }
    ended(plan.superseded, Jobs.supersededRevision); ended(plan.exhausted, Claims.LeaseExhausted)
    def others(queue: QueueSnapshot): Map[UUID, ClaimRule.Job] = queue.rows.map(_.job).filterNot(job => changed.contains(job.id)).map(job => job.id -> job).toMap
    assertEquals(others(after), others(before), s"$what: every other job as it was")
    // The queue's index names each unfinished job and no other.
    assertEquals(observer.reading(JobDocs.read(_, JobDocs.Unfinished)).map(_.id).toSet, after.rows.map(_.job).filter(job => job.state == JobState.Queued || job.state == JobState.Running).map(_.id).toSet,
      s"$what: the unfinished jobs by the queue's index")
    taken.nonEmpty
  }
  /** Claims in a generated sequence until twelve of them in a row took nothing; returns how many took a job. */
  private def drained(s: MongoContractStore, observer: MongoStorage, round: String, next: () => Asked): Int = {
    var taken = 0; var idle = 0; var n = 0
    while (idle < 12) { n += 1; if (claimed(s, observer, next(), s"$round claim $n")) { taken += 1; idle = 0 } else idle += 1 }
    taken
  }
  private def scope(random: scala.util.Random): ClaimScope = if (random.nextInt(4) == 0) ClaimScope.Owner(owners(random.nextInt(3))) else ClaimScope.AllOwners
  /** A started store of the contract suites with its hooks, and a process beside it. */
  private def store(fixture: MongoFixture): (MongoContractStore, MongoStorage) = {
    val s = new MongoContractStore(config, fixture)
    s.lifecycle.start(s.declaration(config), _ => ())
    s -> beside(fixture)
  }

  test("the waiting order: over a generated queue every lane's claim, of all owners or of one, ends and takes what the rule says of the whole queue, writes a unit only where the rule changes a job, and changes nothing else; so again once every lease and hold has ended, and with an owner disabled") { MongoFixture { fixture =>
    val (s, beside) = store(fixture)
    val random = new scala.util.Random(20261202L)
    val jobs = generated(s, beside, random, 54)
    def next(): Asked = Asked(None, Some(lanes(random.nextInt(lanes.size))), scope(random))
    val first = drained(s, beside, "first", next)
    s.disable("c")
    s.advance(2.hours)
    val second = drained(s, beside, "after two hours", next)
    s.enable("c")
    val third = drained(s, beside, "with c enabled again", next)
    assert(first >= 10 && second >= 5 && third >= 1, s"the generated queue exercised the rule: $first, $second and $third claims of ${jobs.size} jobs")
  }}
  test("today's order: over a generated queue every claim, with the large-job permit or without it, of all owners or of one, ends and takes what the rule says of the whole queue, writes a unit only where the rule changes a job, and changes nothing else; so again once every lease and hold has ended, and with an owner disabled") { MongoFixture { fixture =>
    val (s, beside) = store(fixture)
    val random = new scala.util.Random(20261203L)
    val jobs = generated(s, beside, random, 54)
    def next(): Asked = Asked(Some(if (random.nextInt(3) == 0) LargeJobs.Admitted else LargeJobs.Skipped), None, scope(random))
    val first = drained(s, beside, "first", next)
    s.disable("a")
    s.advance(2.hours)
    val second = drained(s, beside, "after two hours", next)
    s.enable("a")
    val third = drained(s, beside, "with a enabled again", next)
    assert(first >= 10 && second >= 5 && third >= 1, s"the generated queue exercised the rule: $first, $second and $third claims of ${jobs.size} jobs")
  }}
}
