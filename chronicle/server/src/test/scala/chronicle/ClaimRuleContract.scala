package chronicle

import chronicle.api.JobState
import java.util.UUID
import scala.concurrent.duration.*

/** The claim's rule against the stores (JobClaims, ClaimRule): over a generated queue, what the rule says a claim does to
  * the queue as its store shows it is what the store's claim does to it: the jobs it ends, the job it takes, the charge,
  * the epochs and the facts of the take, and nothing else. On PostgreSQL this holds the rule's Scala and the predicates
  * and orders inside the statements of the archive's claims together, row by row; in memory it holds the rule and the
  * archive that applies it together. Leases and holds end an hour away from the store's clock, or are passed by moving
  * the store's time; no case depends on what a clock reads meanwhile. A candidate that is not free has no place here
  * (ClaimRuleTest for the rule, the PostgreSQL concurrency suites for the archive). */
abstract class ClaimRuleContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=5.minutes
  private val lease=300
  private val lanes=Vector(ClaimLane.of(0,1),ClaimLane.of(1,1),ClaimLane.of(2,1),ClaimLane.of(3,1))
  private val owners=List("a","b","c")
  private def withStore(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)

  /** A queue of every kind of row the rule tells apart, for three owners: `b` in a target epoch and an indexing epoch of
    * its own. Returns the jobs in the order they were queued. */
  private def generated(s: ContractStore,random: scala.util.Random,count: Int): Vector[UUID] = {
    s.targetEpoch("b",7); s.indexing("b",true,3)
    val a=s.archive
    def hour(sign: Int) = Some(s.now.plusSeconds(sign*3600L))
    def since(second: Int) = Some(java.time.Instant.parse("2026-01-01T00:00:00Z").plusSeconds(second.toLong))
    (0 until count).toVector.flatMap { i =>
      val owner=owners(i%3); val epoch=s.queue.owners(owner).indexingEpoch
      val request=Fixtures.snapshot(); val first=a.ingest(owner,request).jobId
      def ordered(row: QueueRow): QueueRow = row.copy(waitingSince=since(random.nextInt(6)*10),bulk=Some(random.nextInt(10)<3))
      def running(row: QueueRow,sign: Int,attempts: Int,indexingEpoch: Long): QueueRow = row.copy(state=JobState.Running,attempts=attempts,fence=row.fence+1,until=hour(sign),indexingEpoch=indexingEpoch)
      /** The source's next revision over `first` as it stands; then `first` as `later` makes it. */
      def revised(later: QueueRow => QueueRow): List[UUID] = {
        val head=a.ingest(owner,request.copy(requestId=UUID.randomUUID(),expectedRevision=1)).jobId
        s.plant(first)(later); s.plant(head)(ordered); List(first,head)
      }
      random.nextInt(16) match {
        case 0 => s.plant(first)(row => ordered(row).copy(total=Some(if(random.nextBoolean()) 150 else 40))); List(first)
        case 1 => s.plant(first)(row => ordered(row).copy(until=hour(1),error=Some(Jobs.transientCode),consecutive=1)); List(first)
        case 2 => s.plant(first)(row => ordered(row).copy(until=hour(-1),error=Some(Jobs.transientCode),consecutive=1)); List(first)
        case 3 => s.plant(first)(row => running(ordered(row),1,1+random.nextInt(5),epoch)); List(first)
        case 4 => s.plant(first)(row => running(ordered(row),-1,1+random.nextInt(4),epoch).copy(total=Some(if(random.nextBoolean()) 150 else 40))); List(first)
        case 5 => s.plant(first)(row => running(ordered(row),-1,Jobs.attemptLimit,epoch)); List(first)
        case 6 => s.plant(first)(row => ordered(row).copy(attempts=Jobs.attemptLimit)); List(first)
        // A Running attempt of another indexing epoch (b's of the epoch before its own): inside its lease or past it, with
        // attempts left or without.
        case 7 => s.plant(first)(row => running(ordered(row),if(random.nextBoolean()) 1 else -1,if(random.nextBoolean()) 2 else Jobs.attemptLimit,if(epoch>0) epoch-1 else epoch+1)); List(first)
        case 8 => s.plant(first)(row => ordered(row).copy(state=if(random.nextBoolean()) JobState.Complete else JobState.Failed)); List(first)
        case 9 => s.plant(first)(row => ordered(row).copy(waitingSince=None,bulk=None)); List(first)
        // A head whose older revision is Running: with a valid lease, with one that ended after the switch, with a valid
        // one of an indexing epoch that the owner has left since (b's epoch 3: an attempt of epoch 2; the other owners
        // have left none).
        case 10 => s.plant(first)(running(_,1,1,epoch)); revised(identity)
        case 11 => s.plant(first)(running(_,1,1,epoch)); revised(_.copy(until=hour(-1)))
        case 12 => s.plant(first)(running(_,1,1,epoch)); revised(_.copy(indexingEpoch=math.max(0L,epoch-1)))
        case _ => s.plant(first)(ordered); List(first)
      }
    }
  }
  private final case class Asked(today: Option[LargeJobs],lane: Option[ClaimLane],scope: ClaimScope)
  /** One claim, and the rule's plan of it over the queue as it stood: both must describe the same change of the queue. */
  private def claimed(s: ContractStore,asked: Asked,what: String): Boolean = {
    val before=s.queue; val profiles=s.archive.knownProfiles; val pairs=before.pairs(profiles,asked.scope)
    val plan=asked.today.fold(ClaimRule.waiting(before.rule,pairs,asked.lane.get,_ => true))(large => ClaimRule.today(before.rule,pairs,large,_ => true))
    val changed=(plan.superseded++plan.exhausted++plan.taken.map(_.job)).map(_.id)
    val rows=changed.map(id => id -> s.queueRow(id)).toMap; val earliest=s.now
    val taken=asked.today.fold(s.archive.claimInLane(profiles,asked.scope,lease,asked.lane.get) match {
      case ClaimOutcome.Claimed(claim) => Some(claim)
      case ClaimOutcome.Idle => None
      case ClaimOutcome.Contended => fail(s"$what: a claim beside no other was contended")
    })(large => s.archive.claim(profiles,asked.scope,lease,large))
    val latest=s.now; val after=s.queue
    assertEquals(taken.map(_.jobId),plan.taken.map(_.job.id),s"$what: the job taken")
    plan.taken.zip(taken).foreach { (expected,claim) =>
      assertEquals((claim.sessionId,claim.revision,claim.profile,claim.owner,claim.targetEpoch,claim.indexingEpoch),
        (expected.job.source,expected.job.revision,expected.pair.profile,expected.pair.owner,expected.pair.targetEpoch,expected.pair.indexingEpoch),s"$what: the claim")
      assertEquals(claim.facts,expected.facts,s"$what: the facts of the take")
      val row=s.queueRow(claim.jobId); val was=rows(claim.jobId)
      assertEquals((row.state,row.attempts,row.fence,row.indexingEpoch,row.total,row.completed,row.waitingSince,row.bulk,row.error,row.consecutive),
        (JobState.Running,was.attempts+expected.charge,was.fence+1,expected.pair.indexingEpoch,None,0,was.waitingSince,was.bulk,was.error,was.consecutive),s"$what: the row of the take")
      assertEquals(claim.fence,row.fence,s"$what: the claim's fence")
      assert(row.until.exists(end => !end.isBefore(earliest.plusSeconds(lease.toLong)) && !end.isAfter(latest.plusSeconds(lease.toLong))),s"$what: the lease ${row.until} counted from the store's clock at the take")
    }
    def ended(jobs: List[ClaimRule.Job],code: String): Unit = jobs.foreach { job =>
      val row=s.queueRow(job.id); val was=rows(job.id)
      assertEquals((row.state,row.error,row.until,row.fence,row.attempts),(JobState.Failed,Some(code),None,was.fence+1,was.attempts),s"$what: ${job.id} ended $code")
    }
    ended(plan.superseded,Jobs.supersededRevision); ended(plan.exhausted,"lease-exhausted")
    def others(queue: QueueSnapshot): Map[UUID,ClaimRule.Job] = queue.rows.map(_.job).filterNot(job => changed.contains(job.id)).map(job => job.id -> job).toMap
    assertEquals(others(after),others(before),s"$what: every other job as it was")
    taken.nonEmpty
  }
  /** Claims in a generated sequence until twelve of them in a row took nothing; returns how many took a job. */
  private def drained(s: ContractStore,round: String,next: () => Asked): Int = {
    var taken=0; var idle=0; var n=0
    while(idle<12) { n+=1; if(claimed(s,next(),s"$round claim $n")) { taken+=1; idle=0 } else idle+=1 }
    taken
  }
  private def scope(random: scala.util.Random): ClaimScope = if(random.nextInt(4)==0) ClaimScope.Owner(owners(random.nextInt(3))) else ClaimScope.AllOwners

  test("the waiting order: over a generated queue every lane's claim, of all owners or of one, ends and takes what the rule says of the queue as the store shows it, and changes nothing else; so again once every lease and hold has ended, and with an owner's indexing off") { withStore { s =>
    val random=new scala.util.Random(20261130L)
    val jobs=generated(s,random,54)
    def next(): Asked = Asked(None,Some(lanes(random.nextInt(lanes.size))),scope(random))
    val first=drained(s,"first",next)
    s.chooseIndexing("c",false)
    s.advance(2.hours)
    val second=drained(s,"after two hours",next)
    s.chooseIndexing("c",true)
    val third=drained(s,"with c's indexing on again",next)
    assert(first>=10 && second>=5 && third>=1,s"the generated queue exercised the rule: $first, $second and $third claims of ${jobs.size} jobs")
  }}
  test("today's order: over a generated queue every claim, with the large-job permit or without it, of all owners or of one, ends and takes what the rule says of the queue as the store shows it, and changes nothing else; so again once every lease and hold has ended, and with an owner disabled") { withStore { s =>
    val random=new scala.util.Random(20261201L)
    val jobs=generated(s,random,54)
    def next(): Asked = Asked(Some(if(random.nextInt(3)==0) LargeJobs.Admitted else LargeJobs.Skipped),None,scope(random))
    val first=drained(s,"first",next)
    s.disable("a")
    s.advance(2.hours)
    val second=drained(s,"after two hours",next)
    s.enable("a")
    val third=drained(s,"with a enabled again",next)
    assert(first>=10 && second>=5 && third>=1,s"the generated queue exercised the rule: $first, $second and $third claims of ${jobs.size} jobs")
  }}
  test("a claim's supersession is a unit of its own: it stays when the store refuses the claim's take, which ends no job lease-exhausted and takes none") { withStore { s =>
    val a=s.archive; val request=Fixtures.snapshot()
    val older=a.ingest("a",request).jobId
    s.plant(older)(row => row.copy(state=JobState.Running,attempts=1,fence=row.fence+1,until=Some(s.now.plusSeconds(3600))))
    val head=a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1)).jobId
    s.plant(older)(_.copy(until=Some(s.now.minusSeconds(3600))))
    val spent=a.ingest("a",Fixtures.snapshot()).jobId
    s.plant(spent)(row => row.copy(state=JobState.Running,attempts=Jobs.attemptLimit,fence=row.fence+1,until=Some(s.now.minusSeconds(3600))))
    s.failing(StoreFault(StoreOperation.Claim,StorageFailureClass.Unavailable,FaultEffect.Refused,1))
    assertEquals(StorageFailure.classOf(intercept[Throwable](a.claim(a.knownProfiles,ClaimScope.AllOwners,lease))),Some(StorageFailureClass.Unavailable))
    assertEquals(List(older,head,spent).map(id => (s.queueRow(id).state,s.queueRow(id).error)),
      List((JobState.Failed,Some(Jobs.supersededRevision)),(JobState.Queued,None),(JobState.Running,None)))
    assertEquals(a.claim(a.knownProfiles,ClaimScope.AllOwners,lease).map(_.jobId),Some(head))
    assertEquals((s.queueRow(spent).state,s.queueRow(spent).error),(JobState.Failed,Some("lease-exhausted")))
  }}
}
final class ClaimRuleDummyTest extends ClaimRuleContract(MemoryAdapter)
final class ClaimRulePostgresTest extends ClaimRuleContract(PostgresAdapter)
