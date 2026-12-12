package chronicle

import chronicle.api.JobState
import java.time.Instant
import java.util.UUID

/** The claim's rule without a store (ClaimRule): its predicates at and around the ends of holds and leases, its two
  * orders, the steps of the lanes, what a claim ends on its way, and what it makes of a candidate that is not free,
  * which no in-memory archive can arrange (nothing else holds its jobs). ClaimRuleContract holds the rule and the
  * statements of the PostgreSQL archive together. */
final class ClaimRuleTest extends munit.FunSuite {
  import ClaimRule.*
  private val now=Instant.parse("2026-01-01T00:00:00Z")
  private val tick=java.time.Duration.ofNanos(1000)
  private val profile="p"
  private def id(n: Int): UUID = new UUID(0L,n.toLong)
  private def job(n: Int,state: JobState=JobState.Queued,attempts: Int=0,until: Option[Instant]=None,epoch: Long=0L,total: Option[Int]=None,since: Option[Int]=Some(0),bulk: Option[Boolean]=Some(false),
    source: Option[UUID]=None,revision: Int=1): Job = Job(id(n),source.getOrElse(id(1000+n)),revision,profile,state,attempts,until,epoch,total,since.map(second => now.plusSeconds(second.toLong)),bulk)
  private def queue(owners: Map[Int,String],jobs: Job*): Queue =
    Queue(jobs.groupBy(_.source).map((source,of) => source -> Source(source,owners.getOrElse(of.head.id.getLeastSignificantBits.toInt,"a"),of.map(_.revision).max,true)),jobs.toList,now)
  private def queue(jobs: Job*): Queue = queue(Map.empty[Int,String],jobs*)
  private val a=Pair("a",profile,0L,0L)
  private val lane0=ClaimLane.of(0,1,1); private val bulkLane=ClaimLane.of(1,1,1); private val freshLane=ClaimLane.of(2,1,1)

  test("claimable: a Queued job without a hold, or with a hold whose end the clock has reached; not before the end") {
    assert(claimable(job(1),0,now))
    assert(!claimable(job(1,until=Some(now.plus(tick))),0,now),"held")
    assert(claimable(job(1,until=Some(now)),0,now),"the hold ends at its end")
    assert(claimable(job(1,until=Some(now.minus(tick))),0,now))
  }
  test("claimable and leased: a Running job is leased before its lease's end, claimable only once the clock is past it, and neither at the end itself; without a lease it is neither") {
    val before=job(1,JobState.Running,1,Some(now.plus(tick))); val at=job(1,JobState.Running,1,Some(now)); val after=job(1,JobState.Running,1,Some(now.minus(tick))); val none=job(1,JobState.Running,1)
    assertEquals(List(before,at,after,none).map(leased(_,now)),List(true,false,false,false))
    assertEquals(List(before,at,after,none).map(claimable(_,0,now)),List(false,false,true,false))
  }
  test("claimable: no attempt left ends it for a Queued job and for an ended lease, not for an attempt of another indexing epoch, which is claimable inside its lease too") {
    assertEquals(Jobs.attemptLimit,5)
    assert(claimable(job(1,attempts=4),0,now)); assert(!claimable(job(1,attempts=5),0,now))
    assert(!claimable(job(1,JobState.Running,5,Some(now.minus(tick))),0,now))
    val leasedElsewhere=job(1,JobState.Running,5,Some(now.plusSeconds(3600)),epoch=4)
    assert(invalidated(leasedElsewhere,5) && claimable(leasedElsewhere,5,now)); assert(!invalidated(leasedElsewhere,4) && !claimable(leasedElsewhere,4,now))
    assert(!invalidated(job(1,epoch=4),5),"only a Running attempt is invalidated")
    assertEquals(List(JobState.Complete,JobState.Failed).map(state => claimable(job(1,state),0,now)),List(false,false))
  }
  test("sized and permitOnly: a Queued job with a window count is sized whatever the count; without the permit a claim also passes by any job with more than LargeJobs.windows windows") {
    assertEquals(LargeJobs.windows,100)
    assert(sized(job(1,total=Some(40)))); assert(!sized(job(1))); assert(!sized(job(1,JobState.Running,1,Some(now),total=Some(150))))
    assertEquals(List(job(1,total=Some(40)),job(1,JobState.Running,1,Some(now.minus(tick)),total=Some(101)),job(1,JobState.Running,1,Some(now.minus(tick)),total=Some(100)),job(1)).map(permitOnly),List(true,true,false,false))
  }
  test("the order of source ids is the order of their bytes, not java.util.UUID's") {
    val low=new UUID(1L,0L); val high=new UUID(0x8000000000000000L,0L)
    assert(low.compareTo(high)>0,"java.util.UUID compares signed halves"); assert(sourceOrder.lt(low,high))
    assertEquals(List(high,low).map(_.toString).sorted,List(low,high).map(_.toString))
    val ids=List.fill(200)(UUID.randomUUID())
    assertEquals(ids.sorted(using sourceOrder),ids.sortBy(_.toString))
  }
  test("the waiting order: by the time since which a job waits, a job without one last, ties by source id") {
    val jobs=List(job(1,since=Some(5),source=Some(id(9))),job(2,since=Some(5),source=Some(id(3))),job(3,since=None,source=Some(id(1))),job(4,since=Some(1),source=Some(id(8))))
    assertEquals(jobs.sorted(using waitingOrder).map(_.id),List(4,2,1,3).map(id))
  }
  test("the steps: lane 0 sized jobs then any; a bulk lane unsized bulk then unsized fresh; a fresh lane the reverse; a job without a class only in lane 0's second step") {
    assertEquals(steps(lane0),List(Step(None,Some(true),ClaimStep.Preferred),Step(None,None,ClaimStep.Borrowed)))
    assertEquals(steps(bulkLane),List(Step(Some(true),Some(false),ClaimStep.Preferred),Step(Some(false),Some(false),ClaimStep.Borrowed)))
    assertEquals(steps(freshLane),List(Step(Some(false),Some(false),ClaimStep.Preferred),Step(Some(true),Some(false),ClaimStep.Borrowed)))
    val unclassified=job(1,bulk=None)
    assertEquals((steps(lane0)++steps(bulkLane)++steps(freshLane)).map(_.admits(unclassified)),List(false,true,false,false,false,false))
    assertEquals(steps(freshLane).map(_.admits(job(1,total=Some(150)))),List(false,false),"a class lane takes no sized job")
  }
  test("the statements of the waiting order ask the rule's steps: the predicates of ClaimOrder.steps are these texts") {
    val sizedSql="(j.state='Queued' AND j.total_windows IS NOT NULL)"
    assertEquals(ClaimOrder.steps(lane0),List(ClaimOrder.Step(sizedSql,ClaimStep.Preferred),ClaimOrder.Step("true",ClaimStep.Borrowed)))
    assertEquals(ClaimOrder.steps(bulkLane),List(ClaimOrder.Step(s"j.bulk=true AND NOT $sizedSql",ClaimStep.Preferred),ClaimOrder.Step(s"j.bulk=false AND NOT $sizedSql",ClaimStep.Borrowed)))
    assertEquals(ClaimOrder.steps(freshLane),List(ClaimOrder.Step(s"j.bulk=false AND NOT $sizedSql",ClaimStep.Preferred),ClaimOrder.Step(s"j.bulk=true AND NOT $sizedSql",ClaimStep.Borrowed)))
    assertEquals(ClaimOrder.maxProbes,8)
  }
  test("a candidate: the head job of the owner's target profile of a live source, claimable, with no older revision's job Running, whatever that one's lease") {
    val source=id(77)
    val older=job(1,JobState.Running,1,Some(now.minusSeconds(60)),source=Some(source),revision=1); val head=job(2,source=Some(source),revision=2)
    val blocking=queue(older,head)
    assert(blocking.blocked(head)); assertEquals(headCandidates(blocking,a,LargeJobs.Admitted),Nil)
    assertEquals(superseded(blocking,List(a)).map(_.id),List(older.id),"an older Running job without a valid lease ends superseded first")
    assertEquals(today(blocking,List(a),LargeJobs.Admitted,_ => true).taken.map(_.job.id),Some(head.id))
    val leasedOlder=older.copy(until=Some(now.plusSeconds(60)))
    assertEquals(today(queue(leasedOlder,head),List(a),LargeJobs.Admitted,_ => true),Plan(Nil,Nil,None,false),"a validly leased older run holds up its head")
    assertEquals(superseded(queue(leasedOlder.copy(indexingEpoch=0),head),List(a.copy(indexingEpoch=1))).map(_.id),List(older.id),"a lease under an older indexing epoch does not")
    assertEquals(headCandidates(queue(older),a,LargeJobs.Admitted).map(_.id),List(older.id),"alone it is its source's head, reclaimed")
    val purged=queue(job(3)); assertEquals(headCandidates(purged.copy(sources=purged.sources.view.mapValues(_.copy(live=false)).toMap),a,LargeJobs.Admitted),Nil)
    assertEquals(headCandidates(queue(job(3)),a.copy(profile="other"),LargeJobs.Admitted),Nil); assertEquals(headCandidates(queue(job(3)),a.copy(owner="b"),LargeJobs.Admitted),Nil)
  }
  test("today's order: the owners in turn, each owner's candidates by source id; an owner's lease-exhausted head ends before the owner is asked, a later owner's is not reached") {
    val owners=Map(1 -> "b",2 -> "a",3 -> "a",4 -> "c",5 -> "a")
    val spent=job(5,JobState.Running,5,Some(now.minusSeconds(1)),source=Some(id(1)))
    val later=job(4,JobState.Running,5,Some(now.minusSeconds(1)))
    val jobs=queue(owners,job(1),job(2,source=Some(id(30))),job(3,source=Some(id(20))),later,spent)
    val pairs=List(a,a.copy(owner="b"),a.copy(owner="c"))
    val first=today(jobs,pairs,LargeJobs.Admitted,_ => true)
    assertEquals((first.superseded,first.exhausted.map(_.id),first.taken.map(taken => (taken.job.id,taken.pair.owner,taken.charge,taken.facts))),(Nil,List(spent.id),Some((id(3),"a",1,None))))
    val none=today(queue(owners,later,spent),pairs,LargeJobs.Admitted,_ => true)
    assertEquals((none.exhausted.map(_.id).toSet,none.taken),(Set(spent.id,later.id),None),"a claim that takes nothing reached every owner")
  }
  test("today's order without the permit leaves out sized and large jobs; with it they are candidates in their place") {
    val jobs=queue(job(1,total=Some(150),source=Some(id(10))),job(2,source=Some(id(20))),job(3,JobState.Running,1,Some(now.minusSeconds(1)),total=Some(150),source=Some(id(5))))
    assertEquals(headCandidates(jobs,a,LargeJobs.Skipped).map(_.id),List(id(2)))
    assertEquals(headCandidates(jobs,a,LargeJobs.Admitted).map(_.id),List(id(3),id(1),id(2)))
  }
  test("today's order passes a candidate that is not free for the owner's next one, and leaves the owner after ClaimRule.maxProbes passed ones, although a further candidate is free") {
    assertEquals(maxProbes,8)
    val jobs=queue(Map(10 -> "b"),((1 to 9).map(n => job(n,source=Some(id(n)))):+job(10))*)
    val pairs=List(a,a.copy(owner="b"))
    def taken(held: Set[Int]): Option[(UUID,String)] = today(jobs,pairs,LargeJobs.Admitted,candidate => !held.map(id)(candidate.id)).taken.map(t => (t.job.id,t.pair.owner))
    assertEquals(taken(Set(1)),Some((id(2),"a")))
    assertEquals(taken((1 to 7).toSet),Some((id(8),"a")),"seven passed: the eighth is still asked")
    assertEquals(taken((1 to 8).toSet),Some((id(10),"b")),"eight passed: the owner's ninth, free, is not asked")
  }
  test("the waiting order: each lane's first step with a candidate takes its oldest; a passed candidate gives way to the next of the same step, not to the other class; ClaimRule.maxProbes passed end the claim Contended") {
    val bulk=(1 to 3).map(n => job(n,since=Some(n),bulk=Some(true))); val fresh=(11 to 20).map(n => job(n,since=Some(n-10))); val large=job(30,since=Some(9),total=Some(150))
    val jobs=queue((bulk++fresh:+large)*)
    def taken(lane: ClaimLane,held: Set[Int]): (Option[(UUID,Option[ClaimStep])],Boolean) = { val plan=waiting(jobs,List(a),lane,candidate => !held.map(id)(candidate.id)); (plan.taken.map(t => (t.job.id,t.facts.map(_.step))),plan.contended) }
    assertEquals(taken(lane0,Set.empty),(Some((id(30),Some(ClaimStep.Preferred))),false))
    assertEquals(taken(lane0,Set(30)),(Some((id(1),Some(ClaimStep.Borrowed))),false),"lane 0 without a free sized job takes the oldest of any class")
    assertEquals(taken(bulkLane,Set.empty),(Some((id(1),Some(ClaimStep.Preferred))),false))
    assertEquals(taken(bulkLane,Set(1)),(Some((id(2),Some(ClaimStep.Preferred))),false))
    assertEquals(taken(bulkLane,Set(1,2,3)),(Some((id(11),Some(ClaimStep.Borrowed))),false),"the step is left only when it has no candidate that was not passed")
    assertEquals(taken(freshLane,(11 to 17).toSet),(Some((id(18),Some(ClaimStep.Preferred))),false),"seven passed")
    assertEquals(taken(freshLane,(11 to 18).toSet),(None,true),"eight passed")
    assertEquals(taken(freshLane,(11 to 20).toSet++Set(1,2,3)),(None,true))
    assertEquals(taken(bulkLane,Set(1,2,3)++(11 to 14).toSet),(Some((id(15),Some(ClaimStep.Borrowed))),false),"the bound counts across the steps")
    assertEquals(taken(bulkLane,Set(1,2,3)++(11 to 15).toSet),(None,true))
    val noOwner=waiting(jobs,Nil,freshLane,_ => true); assertEquals((noOwner.taken,noOwner.contended),(None,false))
  }
  test("the take: one attempt charged, none for an invalidated Running attempt; the facts are the job as it was") {
    val reclaimed=job(1,JobState.Running,2,Some(now.plusSeconds(3600)),epoch=4,since=Some(7),bulk=Some(true))
    val plan=waiting(queue(reclaimed),List(a.copy(targetEpoch=3,indexingEpoch=5)),bulkLane,_ => true)
    assertEquals(plan.taken,Some(Take(reclaimed,a.copy(targetEpoch=3,indexingEpoch=5),0,Some(ClaimFacts(1,ClaimStep.Preferred,"Running",reclaimed.until,reclaimed.waitingSince,Some(true),true)))))
    val ended=reclaimed.copy(indexingEpoch=5,until=Some(now.minusSeconds(1)))
    assertEquals(waiting(queue(ended),List(a.copy(indexingEpoch=5)),bulkLane,_ => true).taken.map(taken => (taken.charge,taken.facts.map(_.invalidated))),Some((1,Some(false))))
  }
}
