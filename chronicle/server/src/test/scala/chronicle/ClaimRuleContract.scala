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
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  override val munitTimeout=adapter.caseBound(5.minutes)
  private val lease=300
  private val lanes=Vector(ClaimLane.of(0,1,1),ClaimLane.of(1,1,1),ClaimLane.of(2,1,1),ClaimLane.of(3,1,1))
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

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("the waiting order: over a generated queue every lane's claim, of all owners or of one, ends and takes what the rule says of the queue as the store shows it, and changes nothing else; so again once every lease and hold has ended, and with an owner's indexing off") { withStore { s =>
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
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("today's order: over a generated queue every claim, with the large-job permit or without it, of all owners or of one, ends and takes what the rule says of the queue as the store shows it, and changes nothing else; so again once every lease and hold has ended, and with an owner disabled") { withStore { s =>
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
  private def today(s: ContractStore,large: LargeJobs): Option[UUID] = s.archive.claim(s.archive.knownProfiles,ClaimScope.AllOwners,lease,large).map(_.jobId)
  private def inLane(s: ContractStore,lane: ClaimLane): Option[Claim] = s.archive.claimInLane(s.archive.knownProfiles,ClaimScope.AllOwners,lease,lane) match {
    case ClaimOutcome.Claimed(claim) => Some(claim)
    case ClaimOutcome.Idle => None
    case ClaimOutcome.Contended => fail("a claim beside no other was contended")
  }
  private val (lane0,bulkLane,freshLane)=(lanes(0),lanes(1),lanes(2))

  on(StorePart.Content,StorePart.Jobs)("the order between two owners: today's order asks the owner of the lower id first and each owner's sources in the order of their ids, whatever the ages; the waiting order takes the job that waits longest, whatever its owner") { withStore { s =>
    import ClaimOrderFixtures.{job,source}
    // b's jobs wait longer than a's.
    val ofA=(0 until 4).map(i => job(s,"a",50+i,false)).toList; val ofB=(0 until 4).map(i => job(s,"b",10+i,false)).toList
    def bySource(jobs: List[UUID]): List[UUID] = jobs.sortBy(id => source(s,id).toString)
    assertEquals((1 to 6).toList.flatMap(_ => today(s,LargeJobs.Admitted)),bySource(ofA)++bySource(ofB).take(2))
    // Of b's two jobs left, the one that waits longer first; before them c's, which waits longest; a's, the youngest, last.
    val older=bySource(ofB).drop(2).sortBy(ofB.indexOf)
    val youngest=job(s,"a",60,false); val oldest=job(s,"c",1,false)
    assertEquals(List.fill(5)(freshLane).map(inLane(s,_).map(_.jobId)),List(Some(oldest),Some(older(0)),Some(older(1)),Some(youngest),None))
  }}
  on(StorePart.Content,StorePart.Jobs)("a held job and a leased one are claimed in neither order while the hold lasts and the lease is valid; the held one is taken once the store's clock has reached the hold's end, the leased one once it has passed the lease's end") { withStore { s =>
    import ClaimOrderFixtures.{job,Planted}
    val held=job(s,"a",1,false); val leased=job(s,"b",2,false)
    s.plant(held)(Planted.held(s)); s.plant(leased)(row => Planted.leased(s)(row).copy(until=Some(s.now.plusSeconds(7200))))
    def none(): Unit = { assertEquals(today(s,LargeJobs.Admitted),None); assertEquals(lanes.toList.map(inLane(s,_)),List.fill(4)(None)) }
    none()
    assertEquals(List(held,leased).map(id => (s.queueRow(id).state,s.queueRow(id).attempts,s.queueRow(id).fence)),List((JobState.Queued,0,0L),(JobState.Running,1,1L)))
    s.advance(1.hour)
    assertEquals(today(s,LargeJobs.Admitted),Some(held),"the hold's end is reached")
    assertEquals((s.queueRow(held).state,s.queueRow(held).attempts,s.queueRow(held).fence),(JobState.Running,1,1L))
    none()
    s.plant(held)(Planted.complete)
    s.advance(1.hour+1.second)
    val reclaimed=inLane(s,freshLane).getOrElse(fail("the lease's end is passed: the job is reclaimed"))
    assertEquals((reclaimed.jobId,reclaimed.facts.map(facts => (facts.preState,facts.reclaimed,facts.step)),s.queueRow(leased).attempts,s.queueRow(leased).fence),(leased,Some(("Running",true,ClaimStep.Preferred)),2,2L))
    none()
  }}
  on(StorePart.Content,StorePart.Jobs)("the large-job permit: today's claim without it passes by a sized job and a job with more than LargeJobs.windows windows recorded, and takes them with it; in the waiting order a class lane takes no sized job, reclaims a large one whose lease ended, and lane 0 takes the sized ones first") { withStore { s =>
    import ClaimOrderFixtures.{job,Planted}
    val sized=job(s,"a",1,false,Some(150)); val large=job(s,"a",2,false); val small=job(s,"b",3,false); val sizedSmall=job(s,"c",4,false,Some(40)); val later=job(s,"c",0,false)
    s.plant(large)(row => Planted.leaseEnded(s)(row).copy(total=Some(LargeJobs.windows+1)))
    s.plant(later)(Planted.held(s))
    assertEquals(today(s,LargeJobs.Skipped),Some(small),"without the permit: neither a's sized job nor a's large one, though a comes first")
    assertEquals(today(s,LargeJobs.Skipped),None)
    assertEquals(List(sized,sizedSmall).map(s.queueRow(_).total),List(Some(150),Some(40)),"a job passed by keeps its window count")
    val taken=inLane(s,freshLane).getOrElse(fail("a class lane reclaims a lease-ended job whatever its recorded count"))
    assertEquals((taken.jobId,taken.facts.map(_.step),s.queueRow(large).total),(large,Some(ClaimStep.Preferred),None))
    assertEquals(List(freshLane,bulkLane).map(inLane(s,_)),List(None,None),"no class lane takes a sized job")
    assertEquals(today(s,LargeJobs.Admitted),Some(sized),"with the permit")
    assertEquals(inLane(s,lane0).map(claim => (claim.jobId,claim.facts.map(_.step))),Some((sizedSmall,Some(ClaimStep.Preferred))),"sized whatever the count")
    assertEquals(inLane(s,lane0),None)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts,StorePart.UnchangedEpochCohort)("MR.R14: the jobs that an owner's mass retry queues, the renewed one and the re-queued one alike, are bulk work that waits from the apply's one time: in the waiting order the bulk lane takes one of them before a fresh job, a fresh lane takes the fresh job before the other, though that one waits longer, and takes it once no fresh job waits") { withStore { s =>
    val failed=List(UnmatchedDecision.code,"model-http").map { code =>
      val job=s.archive.ingest("a",Fixtures.snapshot()).jobId
      s.plant(job)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(code)))
      job
    }
    val earliest=s.now
    val applied=s.massRetry("a")
    assertEquals((applied.counts.renewed,applied.counts.requeued),(1L,1L))
    val rows=failed.map(s.queueRow)
    assertEquals((rows.map(_.state),rows.map(_.bulk),rows.map(_.waitingSince).distinct.size),(List.fill(2)(JobState.Queued),List.fill(2)(Option(true)),1))
    val since=rows.head.waitingSince.getOrElse(fail("the queued jobs wait since no time"))
    assert(!since.isBefore(earliest) && !since.isAfter(s.now),s"the jobs wait from the apply's time: $since")
    // A fresh job that began to wait a minute after them.
    val fresh=s.archive.ingest("b",Fixtures.snapshot()).jobId
    s.plant(fresh)(_.copy(waitingSince=Some(since.plusSeconds(60)),bulk=Some(false)))
    val first=inLane(s,bulkLane).map(_.jobId)
    assert(first.exists(failed.contains),s"the bulk lane takes bulk work first: $first")
    assertEquals(inLane(s,freshLane).map(_.jobId),Some(fresh),"a fresh lane takes the fresh job before the bulk one that waits longer")
    assertEquals(inLane(s,freshLane).map(_.jobId).toSet++first.toSet,failed.toSet,"with no fresh job left, a fresh lane takes the bulk one")
    assertEquals(List(bulkLane,freshLane).map(inLane(s,_)),List(None,None))
  }}
  on(StorePart.Content,StorePart.Jobs)("a claim's supersession is a unit of its own: it stays when the store refuses the claim's take, which ends no job lease-exhausted and takes none") { withStore { s =>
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
final class ClaimRuleClickHouseTest extends ClaimRuleContract(chronicle.storage.clickhouse.ClickHouseAdapter)
