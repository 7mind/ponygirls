package chronicle

import cats.effect.{Deferred,IO,Ref}
import cats.effect.unsafe.implicits.global
import chronicle.api.JobState
import java.util.UUID
import scala.concurrent.duration.*

/** T1 and T2 (claim-order DESIGN §9; spec R1, R2, D-a): each lane kind claims the minimum of its order, ties by session_id,
  * across owners with their own epochs; no eligible owner → no claim; an older Running revision blocks its head; flag off →
  * today's order through the worker. Orders come from stored `waiting_since`/`bulk` values; the expected job of every claim
  * comes from the independent model of ClaimOrderFixtures.
  *
  * On both stores (slice F7): every case arranges and reads the queue through the store's hooks (QueueHooks) and claims
  * through the archive's port, so the model is held against the PostgreSQL archive's statements and against the
  * in-memory archive's use of the rule (ClaimRule) alike. No case of this suite needs a lock, a statement or a column. */
abstract class ClaimOrderQueueContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  import ClaimOrderFixtures.*
  /** The step the model says `lane` takes `job` by: Preferred when the lane's first step has a candidate. */
  private def step(lane: ClaimLane,s: Snapshot,job: UUID): ClaimStep = {
    val first: Row => Boolean=lane.kind match {
      case ClaimLane.Kind.Large => sized
      case ClaimLane.Kind.Bulk => r => r.bulk.contains(true) && !sized(r)
      case ClaimLane.Kind.Fresh => r => r.bulk.contains(false) && !sized(r)
    }
    if(eligible(s).filter(first).minOption.exists(_.job==job)) ClaimStep.Preferred else ClaimStep.Borrowed
  }

  on(StorePart.Content,StorePart.Jobs)("T1: over a generated queue (three owners, tied ages, both classes, sized, held, leased, lease-ended, exhausted, blocked heads) every claim of every lane kind takes the minimum of its lane's order, by the preferred step first") { store(adapter) { s =>
    val a=s.archive
    val random=new scala.util.Random(20261125L)
    for(i <- 0 until 42) {
      val owner=owners(i%3); val second=random.nextInt(7)*10; val bulk=random.nextInt(10)<3
      random.nextInt(10) match {
        case 0 => job(s,owner,second,bulk,Some(150+i))
        case 1 => s.plant(job(s,owner,second,bulk))(Planted.held(s))
        case 2 => s.plant(job(s,owner,second,bulk))(Planted.leased(s))
        case 3 => val id=job(s,owner,second,bulk); s.plant(id)(row => Planted.leaseEnded(s)(row).copy(total=Some(if(i%2==0) 150 else 40)))
        case 4 => s.plant(job(s,owner,second,bulk))(_.copy(attempts=5))
        case kind @ (5 | 6) =>
          // A head whose older revision is Running: with a valid lease it blocks the head, with an ended one the claim's
          // first transaction supersedes it and the head is a candidate.
          val request=Fixtures.snapshot(); val first=a.ingest(owner,request)
          s.plant(first.jobId)(if(kind==5) Planted.leased(s) else Planted.leaseEnded(s))
          val next=a.ingest(owner,request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
          order(s,next.jobId,second,bulk)
        case _ => job(s,owner,second,bulk)
      }
    }
    val lanes=Vector(lane0,bulkLane,freshLane,freshLane2)
    var idle=Set.empty[ClaimLane]; var claims=0; var borrowed=0
    while(idle.size<lanes.size) {
      val lane=lanes(random.nextInt(lanes.size))
      val before=snapshot(s)
      val wanted=expected(lane,before)
      claim(a,lane) match {
        case ClaimOutcome.Claimed(taken) =>
          assertEquals(Some(taken.jobId),wanted,s"claim $claims of lane ${lane.index}")
          assertEquals(taken.facts.map(f => (f.lane,f.step)),Some((lane.index,step(lane,before,taken.jobId))))
          if(step(lane,before,taken.jobId)==ClaimStep.Borrowed) borrowed+=1
          claims+=1; idle=Set.empty
        case ClaimOutcome.Idle => assertEquals(wanted,None,s"lane ${lane.index} idle with a candidate"); idle+=lane
        case ClaimOutcome.Contended => fail("a claim without a concurrent claim was contended")
      }
    }
    assert(claims>=20 && borrowed>0,s"the generated queue exercised the lanes: $claims claims, $borrowed borrowed")
    assertEquals(eligible(snapshot(s)),Nil,"no candidate is left that no lane takes")
  }}

  on(StorePart.Content,StorePart.Jobs)("a committed prefix has independent, range-limited authority; extending, expiring and finishing do not consume the job") { store(adapter) { s =>
    val a=s.archive
    val input=WindowReuseFixtures.request(WindowReuseFixtures.messages(0,ProblemPassages.maximumWindowFragments*2+1))
    val id=a.ingest("a",input).jobId
    val producer=a.claim(a.knownProfiles,ClaimScope.ForStage(IndexLane.Annotation),300).get
    val initial=s.queueRow(id)
    def key(stage: IndexingStage,window: Int) = IndexCheckpoints.key(producer,stage,window,0,"synthetic",io.circe.Json.fromInt(window))
    val decision=key(IndexingStage.Annotation,0)
    val part=key(IndexingStage.Embedding,0)
    val vector=CheckpointJson.vectors(List(List(0.0,1.0,0.0)))
    val accepted=io.circe.Json.obj("decision" -> io.circe.Json.True)
    a.checkpoint(producer,decision,accepted)
    a.offerPrefix(producer,0,1)
    val lost=a.claimPrefix(a.knownProfiles,0).get
    assert(!a.renewPrefix(lost,300))
    assert(!a.finishPrefix(lost,true,0))
    val ticket=a.claimPrefix(a.knownProfiles,300).get
    assert(ticket.token!=lost.token)
    assertEquals(a.claimPrefix(a.knownProfiles,300),None)
    assertEquals(intercept[DomainError](a.savePrefix(lost,part,vector)).code,"stale-claim")
    assertEquals(intercept[DomainError](a.authorizeModelDispatch(ticket.claim)).code,"stale-claim")
    assert(!a.handoff(ticket.claim,IndexLane.Embedding))
    assertEquals(a.prefixCheckpoint(ticket,decision),Some(accepted))
    assertEquals(intercept[DomainError](a.savePrefix(ticket,decision,accepted)).code,"invalid")
    a.checkpoint(producer,key(IndexingStage.Annotation,1),accepted)
    a.offerPrefix(producer,0,2)
    assertEquals(intercept[DomainError](a.authorizePrefix(ticket.copy(ready=2))).code,"stale-claim")
    assertEquals(intercept[DomainError](a.savePrefix(ticket,key(IndexingStage.Embedding,1),vector)).code,"invalid")
    a.authorizePrefix(ticket)
    assert(a.renewPrefix(ticket,600))
    a.savePrefix(ticket,part,vector)
    assertEquals(a.checkpoint(producer,part),Some(vector))
    assert(a.finishPrefix(ticket,true,0))
    assert(!a.finishPrefix(ticket,false,0))
    val extended=a.claimPrefix(a.knownProfiles,300).get
    assertEquals((extended.first,extended.ready),(0,2))
    assertEquals(a.prefixCheckpoint(extended,part),Some(vector))
    assertEquals(s.queueRow(id),initial)
    assert(a.handoff(producer,IndexLane.Embedding))
    assert(!a.renewPrefix(extended,300))
    assertEquals(intercept[DomainError](a.authorizePrefix(extended)).code,"stale-claim")
    assertEquals(intercept[DomainError](a.savePrefix(extended,key(IndexingStage.Embedding,1),vector)).code,"stale-claim")
    assertEquals(a.claimPrefix(a.knownProfiles,300),None)
    val finalClaim=a.claim(a.knownProfiles,ClaimScope.ForStage(IndexLane.Embedding),300).get
    assertEquals(a.checkpoint(finalClaim,part),Some(vector))
    assertEquals(s.queueRow(id).attempts,1)
  }}
  on(StorePart.Content,StorePart.Jobs)("a prefix cannot bypass owner retry or a change of head, even while its own lease is live") { store(adapter) { s =>
    val a=s.archive
    val request=Fixtures.snapshot()
    val id=a.ingest("a",request).jobId
    def issue(): PrefixLease = {
      val producer=a.claim(a.knownProfiles,ClaimScope.ForStage(IndexLane.Annotation),300).get
      a.offerPrefix(producer,0,1)
      a.claimPrefix(a.knownProfiles,300).get
    }
    val old=issue()
    s.retry(id)
    assert(!a.finishPrefix(old,true,0))
    assertEquals(a.claimPrefix(a.knownProfiles,300),None)
    val replaced=issue()
    a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assertEquals(intercept[DomainError](a.authorizePrefix(replaced)).code,"stale-claim")
    assert(!a.finishPrefix(replaced,true,0))
    assertEquals(a.claimPrefix(a.knownProfiles,300),None)
  }}
  for(order <- ClaimOrderSetting.values) {
    on(StorePart.Content,StorePart.Jobs)(s"$order: a combined takeover revokes outstanding prefix authority and prevents a second writer") { store(adapter) { s =>
      val a=s.archive
      val id=job(s,"a",1,false)
      val original=claimIn(order,a,a.knownProfiles,ClaimScope.ForStage(IndexLane.Annotation),300).get
      a.offerPrefix(original,0,1)
      val ticket=a.claimPrefix(a.knownProfiles,300).get
      a.fail(original,"model-transport",IndexingStage.Annotation)
      a.authorizePrefix(ticket)
      val resumed=claimIn(order,a,a.knownProfiles,ClaimScope.ForStage(IndexLane.Annotation),300).get
      a.authorizePrefix(ticket)
      a.fail(resumed,"model-transport",IndexingStage.Annotation)
      val combined=claimIn(order,a,a.knownProfiles,ClaimScope.AllOwners,300).get
      assertEquals((combined.jobId,combined.runId),(id,original.runId))
      assertEquals(intercept[DomainError](a.authorizePrefix(ticket)).code,"stale-claim")
      assertEquals(a.claimPrefix(a.knownProfiles,300),None)
    }}
    on(StorePart.Content,StorePart.Jobs)(s"$order: a stage handoff fences the old writer and routes the same run without charging an attempt") { store(adapter) { s =>
      val a=s.archive
      def take(stage: IndexLane) = claimIn(order,a,a.knownProfiles,ClaimScope.ForStage(stage),300)
      val id=job(s,"a",1,false)
      val original=s.queueRow(id)
      val first=take(IndexLane.Annotation).get
      assert(a.progress(first,1,2))
      val altered=first.copy(snapshot=first.snapshot.copy(requestId=UUID.randomUUID()))
      assert(!a.handoff(altered,IndexLane.Embedding),"a different immutable input must not fence the legitimate claim")
      assert(a.handoff(first,IndexLane.Embedding))
      val queued=s.queueRow(id)
      assertEquals(queued,original.copy(fence=first.fence+1,indexingEpoch=first.indexingEpoch))
      assertEquals(take(IndexLane.Annotation),None)
      assert(!a.handoff(first,IndexLane.Annotation))
      assert(!a.renew(first,300))
      assertEquals(intercept[DomainError](a.authorizeModelDispatch(first)).code,"stale-claim")
      val second=take(IndexLane.Embedding).get
      assertEquals((second.jobId,second.runId),(first.jobId,first.runId))
      assert(second.fence>queued.fence)
      assert(!a.handoff(first,IndexLane.Embedding))
      assert(a.handoff(second,IndexLane.Annotation))
      assertEquals(take(IndexLane.Embedding),None)
      assertEquals(take(IndexLane.Annotation).map(_.jobId),Some(id))
      assertEquals(s.queueRow(id).attempts,1)
    }}
    on(StorePart.Content,StorePart.Jobs)(s"$order: stage-ineligible work never consumes the claim probe limit; ordinary claims ignore routing") { store(adapter) { s =>
      val a=s.archive
      def take(scope: ClaimScope) = claimIn(order,a,a.knownProfiles,scope,300)
      val jobs=List.fill(ClaimRule.maxProbes+2)(job(s,"a",1,false)).sortBy(id => source(s,id).toString)
      for(id <- jobs.init) {
        val claim=take(ClaimScope.ForStage(IndexLane.Embedding)).get
        assertEquals(claim.jobId,id)
        assert(a.handoff(claim,IndexLane.Annotation))
      }
      assertEquals(take(ClaimScope.ForStage(IndexLane.Embedding)).map(_.jobId),Some(jobs.last))
      assertEquals(take(ClaimScope.AllOwners).map(_.jobId),Some(jobs.head))
    }}
    on(StorePart.Content,StorePart.Jobs)(s"$order: a stage handoff never strands a superseded revision or revives an expired claim") { store(adapter) { s =>
      val a=s.archive
      def take(lease: Int) = claimIn(order,a,a.knownProfiles,ClaimScope.ForStage(IndexLane.Annotation),lease).get
      val request=Fixtures.snapshot()
      val first=a.ingest("a",request)
      val expired=take(0)
      assert(!a.handoff(expired,IndexLane.Embedding))
      val running=take(300)
      val second=a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
      assert(!a.handoff(running,IndexLane.Embedding))
      assertEquals(s.queueRow(first.jobId).error,Some(Jobs.supersededRevision))
      assertEquals(take(300).jobId,second.jobId)
    }}
  }

  on(StorePart.Content,StorePart.Jobs)("T1: jobs of one age are claimed in session_id order whatever their owners") { store(adapter) { s =>
    val a=s.archive
    val jobs=(0 until 12).map(i => job(s,owners(i%3),5,false))
    val bySource=jobs.sortBy(id => source(s,id).toString)
    assertEquals((0 until 12).map(i => taken(a,if(i%2==0) freshLane else freshLane2)).toList,bySource.toList)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("T1: each owner's distinct nonzero target and indexing epochs go with its claims; a Running attempt of an older indexing epoch is reclaimed without an attempt charge") { store(adapter) { s =>
    val a=s.archive
    val epochs=Map("a" -> (3L,2L),"b" -> (7L,5L),"c" -> (11L,13L))
    epochs.foreach { case (owner,(target,indexing)) => s.targetEpoch(owner,target); s.indexing(owner,true,indexing) }
    val ja=job(s,"a",1,false); val jb=job(s,"b",2,true); val jc=job(s,"c",3,false,Some(150))
    // b's Running attempt was claimed under indexing epoch 4: invalidated, claimable at once.
    s.plant(jb)(row => row.copy(state=JobState.Running,attempts=2,fence=row.fence+1,indexingEpoch=4,until=Some(s.now.plusSeconds(3600))))
    val claims=List(lane0 -> jc,bulkLane -> jb,freshLane -> ja).map { (lane,id) =>
      val value=claimed(claim(a,lane)); assertEquals(value.jobId,id); value
    }
    for(value <- claims) {
      val (target,indexing)=epochs(value.owner)
      assertEquals((value.targetEpoch,value.indexingEpoch,s.queueRow(value.jobId).indexingEpoch),(target,indexing,indexing),value.owner)
      assert(a.renew(value,300),s"${value.owner}'s claim holds its job under its epochs")
    }
    assertEquals(claims.find(_.jobId==jb).flatMap(_.facts).map(_.invalidated),Some(true))
    assertEquals(s.queueRow(jb).attempts,2,"a policy-invalidated attempt is replaced without a charge")
    assertEquals(List(ja,jc).map(s.queueRow(_).attempts),List(1,1))
    assert(a.publish(claims.head,Nil))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("T1: with every owner opted out (or disabled) no lane claims and no claim fails; the jobs stay as they were") { store(adapter) { s =>
    val a=s.archive
    val jobs=List(job(s,"a",1,false),job(s,"b",2,true),job(s,"c",3,false,Some(150)))
    // The account's own write of the choice for a and b (IndexingPreferences.setChoice on PostgreSQL); c is disabled.
    List("a","b").foreach(owner => s.chooseIndexing(owner,false)); s.disable("c")
    try {
      for(lane <- List(lane0,bulkLane,freshLane); scope <- ClaimScope.AllOwners::owners.map(ClaimScope.Owner(_))) assertEquals(claim(a,lane,scope),ClaimOutcome.Idle)
      assertEquals(jobs.map(id => (s.queueRow(id).state,s.queueRow(id).attempts,s.queueRow(id).fence)),List.fill(3)((JobState.Queued,0,0L)))
    } finally s.enable("c")
  }}

  on(StorePart.Content,StorePart.Jobs)("T1: a head whose older revision is Running with a valid lease is passed by every lane until that run ends; then it is the oldest candidate again") { store(adapter) { s =>
    val a=s.archive
    val request=Fixtures.snapshot(); val first=a.ingest("a",request)
    s.plant(first.jobId)(Planted.leased(s))
    val head=a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1)).jobId
    order(s,head,0,false,Some(150))
    val others=List(job(s,"b",5,false,Some(150)),job(s,"b",6,true),job(s,"c",7,false))
    assertEquals(List(lane0,bulkLane,freshLane).map(taken(a,_)),others)
    assertEquals(List(lane0,bulkLane,freshLane).map(claim(a,_)),List.fill(3)(ClaimOutcome.Idle))
    // The older run's lease ends: the claim's first transaction supersedes it, and the sized head goes to lane 0.
    s.plant(first.jobId)(Planted.ended(s))
    assertEquals(List(bulkLane,freshLane).map(claim(a,_)),List.fill(2)(ClaimOutcome.Idle))
    assertEquals(s.queueRow(first.jobId).state,JobState.Failed)
    assertEquals(taken(a,lane0),head)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("T1: flag off (claimOrder source-id, the default) the worker claims in today's order, owner then source id, whatever the stored ages, and never through the waiting order") { store(adapter,Fixtures.config().copy(indexing=IndexingCapacity.defaults.copy(annotationSessions=1))) { s =>
    val c=s.config; val a=s.archive
    assertEquals(ClaimOrderMode.of(c),ClaimOrderMode.SourceId)
    val jobs=(0 until 6).map(i => job(s,owners(2-i%3),100-i,i%2==0))
    val legacy=jobs.sortBy(id => (owner(s,id),source(s,id).toString))
    val log=new WorkerLog; val admission=ModelAdmission.make(c.indexing).unsafeRunSync()
    (for {
      published <- Ref.of[IO,List[UUID]](Nil)
      done <- Deferred[IO,Unit]
      inLane <- Ref.of[IO,Int](0)
      archive=new ForwardingArchive(a) {
        override def claimInLane(profiles: Set[String],scope: ClaimScope,lease: Int,lane: ClaimLane): ClaimOutcome = { inLane.update(_+1).unsafeRunSync(); super.claimInLane(profiles,scope,lease,lane) }
        override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = {
          val result=super.publishProblems(claim,rows)
          if(published.updateAndGet(_:+claim.jobId).unsafeRunSync().size==jobs.size) done.complete(()).unsafeRunSync()
          result
        }
      }
      // The worker runs only while the wait does: cancelled when it ends, also by its guard's timeout.
      _ <- worker(archive,c,admission,log).run.background.use(_ => done.get.timeout(60.seconds))
      order <- published.get
      lanes <- inLane.get
    } yield (order,lanes)).unsafeRunSync() match { case (order,lanes) =>
      assertEquals(order,legacy.toList)
      assertEquals(lanes,0)
    }
    assert(!log.lines.exists(_.startsWith("job claimed")),"today's order logs no waiting-order claim")
  }}

  on(StorePart.Content,StorePart.Jobs)("T2: four owners, four lanes: owner d's oldest fresh job behind three other owners' Running fresh jobs is taken at the next fresh-lane claim, before every younger fresh job") { store(adapter,withUsers(waiting(Fixtures.config()),"d")) { s =>
    val a=s.archive
    val running=List(job(s,"a",1,false),job(s,"b",2,false),job(s,"c",3,false))
    assertEquals(List(lane0,bulkLane,freshLane).map(taken(a,_)),running)
    val j=job(s,"d",10,false)
    val younger=List(job(s,"a",11,false),job(s,"b",12,false),job(s,"c",13,false),job(s,"d",14,false))
    val next=claimed(claim(a,freshLane2))
    assertEquals((next.jobId,next.owner,next.facts.map(_.step)),(j,"d",Some(ClaimStep.Preferred)))
    // The three lanes finish their jobs and claim again: the younger fresh jobs follow in age order, whatever the owner.
    running.zip(List(lane0,bulkLane,freshLane)).foreach { (id,_) => s.plant(id)(Planted.complete) }
    assertEquals(List(freshLane,lane0,bulkLane,freshLane).map(taken(a,_)),younger)
  }}
}
final class ClaimOrderDummyTest extends ClaimOrderQueueContract(MemoryAdapter)
/** The PostgreSQL leg; without the owned database of scripts/test-postgres.sh every case fails, as before the contract. */
final class ClaimOrderTest extends ClaimOrderQueueContract(PostgresAdapter) with ClaimOrderRequiresPostgres
final class ClaimOrderClickHouseTest extends ClaimOrderQueueContract(chronicle.storage.clickhouse.ClickHouseAdapter)
