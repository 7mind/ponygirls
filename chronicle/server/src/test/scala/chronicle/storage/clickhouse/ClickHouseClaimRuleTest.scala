package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

/** The claim's rule against the ClickHouse storage, over generated queues: what `ClaimRule` says a claim does to the
  * queue as the store shows it whole (every job with its source, every owner) is what the storage's claim does to
  * it, which reads of the queue only what its statement selects: the jobs it ends, the job it takes, the charge, the
  * epochs and the facts of the take, and nothing else. The method is ClaimRuleContract's, whose generated cases set
  * an owner's indexing choice and so wait for the account plane on this store (slice A5); here every owner's indexing
  * is the configuration's, and the queues hold every other kind of row the rule tells apart. A case that the rule
  * and the statement's selection disagree on fails here: a candidate the statement left out is a job the rule's plan
  * takes and the store's claim does not. */
final class ClickHouseClaimRuleTest extends munit.FunSuite with ClickHouseContentFixtures {
  /** The leg's bound (`ClickHouseAdapter.LegBound`, 5 minutes): the two cases took 53.4 s and 46.8 s in the lane's run
    * of 0369f8f9e, at a 1-minute load of 41 at the lane's start. */
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val lease = 300
  private val lanes = Vector(ClaimLane.of(0, 1, 1), ClaimLane.of(1, 1, 1), ClaimLane.of(2, 1, 1), ClaimLane.of(3, 1, 1))
  private val owners = List("a", "b", "c")

  /** A queue of every kind of row the rule tells apart, for three owners, `b` in a target epoch of its own. */
  private def generated(s: ClickHouseStore, random: scala.util.Random, count: Int): Vector[UUID] = {
    s.targetEpoch("b", 7)
    val a = s.archive
    def hour(sign: Int) = Some(s.now.plusSeconds(sign * 3600L))
    def since(second: Int) = Some(java.time.Instant.parse("2026-01-01T00:00:00Z").plusSeconds(second.toLong))
    (0 until count).toVector.flatMap { i =>
      val owner = owners(i % 3)
      val request = Fixtures.snapshot(); val first = a.ingest(owner, request).jobId
      def ordered(row: QueueRow): QueueRow = row.copy(waitingSince = since(random.nextInt(6) * 10), bulk = Some(random.nextInt(10) < 3))
      def running(row: QueueRow, sign: Int, attempts: Int, indexingEpoch: Long): QueueRow =
        row.copy(state = JobState.Running, attempts = attempts, fence = row.fence + 1, until = hour(sign), indexingEpoch = indexingEpoch)
      /** The source's next revision over `first` as it stands; then `first` as `later` makes it. */
      def revised(later: QueueRow => QueueRow): List[UUID] = {
        val head = a.ingest(owner, request.copy(requestId = UUID.randomUUID(), expectedRevision = 1)).jobId
        s.plant(first)(later); s.plant(head)(ordered); List(first, head)
      }
      random.nextInt(16) match {
        case 0 => s.plant(first)(row => ordered(row).copy(total = Some(if (random.nextBoolean()) 150 else 40))); List(first)
        case 1 => s.plant(first)(row => ordered(row).copy(until = hour(1), error = Some(Jobs.transientCode), consecutive = 1)); List(first)
        case 2 => s.plant(first)(row => ordered(row).copy(until = hour(-1), error = Some(Jobs.transientCode), consecutive = 1)); List(first)
        case 3 => s.plant(first)(row => running(ordered(row), 1, 1 + random.nextInt(5), 0L)); List(first)
        case 4 => s.plant(first)(row => running(ordered(row), -1, 1 + random.nextInt(4), 0L).copy(total = Some(if (random.nextBoolean()) 150 else 40))); List(first)
        case 5 => s.plant(first)(row => running(ordered(row), -1, Jobs.attemptLimit, 0L)); List(first)
        case 6 => s.plant(first)(row => ordered(row).copy(attempts = Jobs.attemptLimit)); List(first)
        // A Running attempt of another indexing epoch than its owner's: inside its lease or past it, with attempts left or without.
        case 7 => s.plant(first)(row => running(ordered(row), if (random.nextBoolean()) 1 else -1, if (random.nextBoolean()) 2 else Jobs.attemptLimit, 1L)); List(first)
        case 8 => s.plant(first)(row => ordered(row).copy(state = if (random.nextBoolean()) JobState.Complete else JobState.Failed)); List(first)
        case 9 => s.plant(first)(row => ordered(row).copy(waitingSince = None, bulk = None)); List(first)
        // A head whose older revision is Running: with a valid lease, with one that ended after the switch, and with a
        // valid one of an attempt of another indexing epoch.
        case 10 => s.plant(first)(running(_, 1, 1, 0L)); revised(row => row)
        case 11 => s.plant(first)(running(_, 1, 1, 0L)); revised(_.copy(until = hour(-1)))
        case 12 => s.plant(first)(running(_, 1, 1, 0L)); revised(_.copy(indexingEpoch = 1L))
        case _ => s.plant(first)(ordered); List(first)
      }
    }
  }
  private final case class Asked(today: Option[LargeJobs], lane: Option[ClaimLane], scope: ClaimScope)
  /** One claim, and the rule's plan of it over the queue as it stood: both must describe the same change of the queue,
    * and a claim that the plan leaves idle has written no block. */
  private def claimed(fixture: ClickHouseFixture, s: ClickHouseStore, asked: Asked, what: String): Boolean = {
    val before = s.queue; val profiles = s.archive.knownProfiles; val pairs = before.pairs(profiles, asked.scope)
    val plan = asked.today.fold(ClaimRule.waiting(before.rule, pairs, asked.lane.get, _ => true))(large => ClaimRule.today(before.rule, pairs, large, _ => true))
    val changed = (plan.superseded ++ plan.exhausted ++ plan.taken.map(_.job)).map(_.id)
    val rows = changed.map(id => id -> s.queueRow(id)).toMap; val earliest = s.now; val blocks = slots(fixture)
    val taken = asked.today.fold(s.archive.claimInLane(profiles, asked.scope, lease, asked.lane.get) match {
      case ClaimOutcome.Claimed(claim) => Some(claim)
      case ClaimOutcome.Idle => None
      case ClaimOutcome.Contended => fail(s"$what: a claim of this storage was contended")
    })(large => s.archive.claim(profiles, asked.scope, lease, large))
    val latest = s.now; val after = s.queue
    assertEquals(taken.map(_.jobId), plan.taken.map(_.job.id), s"$what: the job taken")
    assertEquals(slots(fixture) - blocks, (if (plan.superseded.nonEmpty) 1L else 0L) + (if (plan.exhausted.nonEmpty || plan.taken.nonEmpty) 1L else 0L), s"$what: the claim's blocks")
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
    ended(plan.superseded, Jobs.supersededRevision); ended(plan.exhausted, "lease-exhausted")
    def others(queue: QueueSnapshot): Map[UUID, ClaimRule.Job] = queue.rows.map(_.job).filterNot(job => changed.contains(job.id)).map(job => job.id -> job).toMap
    assertEquals(others(after), others(before), s"$what: every other job as it was")
    // The queue's index holds a row for each unfinished job and no other.
    val indexed = s.storage.reading(view => Users.rest(view, ChronicleKinds.JobQ, view.range(ChronicleKinds.JobQ.page()(None, Users.PageRows))).map(_.key)).toSet
    assertEquals(indexed, after.rows.map(_.job).filter(job => job.state == JobState.Queued || job.state == JobState.Running).map(_.id.toString).toSet, s"$what: the queue's index")
    taken.nonEmpty
  }
  /** Claims in a generated sequence until twelve of them in a row took nothing; returns how many took a job. */
  private def drained(fixture: ClickHouseFixture, s: ClickHouseStore, round: String, next: () => Asked): Int = {
    var taken = 0; var idle = 0; var n = 0
    while (idle < 12) { n += 1; if (claimed(fixture, s, next(), s"$round claim $n")) { taken += 1; idle = 0 } else idle += 1 }
    taken
  }
  private def scope(random: scala.util.Random): ClaimScope = if (random.nextInt(4) == 0) ClaimScope.Owner(owners(random.nextInt(3))) else ClaimScope.AllOwners

  test("the waiting order: over a generated queue every lane's claim, of all owners or of one, ends and takes what the rule says of the whole queue, writes a block only where the rule changes a job, and changes nothing else; so again once every lease and hold has ended, and with an owner disabled") { ClickHouseFixture { fixture =>
    val s = store(started(fixture))
    val random = new scala.util.Random(20261202L)
    val jobs = generated(s, random, 54)
    def next(): Asked = Asked(None, Some(lanes(random.nextInt(lanes.size))), scope(random))
    val first = drained(fixture, s, "first", next)
    s.disable("c")
    s.advance(2.hours)
    val second = drained(fixture, s, "after two hours", next)
    s.enable("c")
    val third = drained(fixture, s, "with c enabled again", next)
    assert(first >= 10 && second >= 5 && third >= 1, s"the generated queue exercised the rule: $first, $second and $third claims of ${jobs.size} jobs")
    println(s"ClickHouseClaimRuleTest waiting: $first, $second and $third claims of ${jobs.size} jobs; load $load")
  }}
  test("today's order: over a generated queue every claim, with the large-job permit or without it, of all owners or of one, ends and takes what the rule says of the whole queue, writes a block only where the rule changes a job, and changes nothing else; so again once every lease and hold has ended, and with an owner disabled") { ClickHouseFixture { fixture =>
    val s = store(started(fixture))
    val random = new scala.util.Random(20261203L)
    val jobs = generated(s, random, 54)
    def next(): Asked = Asked(Some(if (random.nextInt(3) == 0) LargeJobs.Admitted else LargeJobs.Skipped), None, scope(random))
    val first = drained(fixture, s, "first", next)
    s.disable("a")
    s.advance(2.hours)
    val second = drained(fixture, s, "after two hours", next)
    s.enable("a")
    val third = drained(fixture, s, "with a enabled again", next)
    assert(first >= 10 && second >= 5 && third >= 1, s"the generated queue exercised the rule: $first, $second and $third claims of ${jobs.size} jobs")
    println(s"ClickHouseClaimRuleTest today: $first, $second and $third claims of ${jobs.size} jobs; load $load")
  }}
}
