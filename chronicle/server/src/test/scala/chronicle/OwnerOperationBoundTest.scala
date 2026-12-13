package chronicle

import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

/** Sizes for the inputs this contract constructs, not ceilings for arbitrary mixes of work. */
final case class OwnerOperationSizes(rebuild: Int,switch: Int,bulkRetry: Int,massRetry: Int,sessionRevocation: Int,groupMembers: Int,retryWindows: Int,retirement: Int)
final case class BoundedOwnerStore(seed: ContractStore,limited: ContractStore,checkpoints: IndexCheckpoints)
trait OwnerOperationBound {
  def sizes: OwnerOperationSizes
  /** Some stores need a larger unit to isolate the retirement bound from acceptance and publication. */
  def forRetirement: OwnerOperationBound = this
  /** The ports of the same archive with normal limits for setup and scaled limits for the operations under test. */
  def store(initial: Config,deployed: Config)(run: BoundedOwnerStore => Unit): Unit
}

abstract class OwnerOperationBoundContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout = adapter.caseBound(3.minutes)
  private val config = Fixtures.config()
  private val lease = 300
  private def claimed(s: ContractStore,owner: String): Claim = s.archive.claim(s.catalog.knownProfiles,ClaimScope.Owner(owner),lease).get
  private def added(s: ContractStore,owner: String,count: Int): List[IngestReceipt] = List.fill(count)(s.archive.ingest(owner,Fixtures.snapshot()))
  private def signed(s: ContractStore,owner: String): (Auth,Identity) = {
    val auth = s.auth(s.config)
    (auth,auth.browser(Fixtures.signIn(auth,LoginRequest(owner,"synthetic"))._2))
  }
  private def refuses(work: => Any): Unit = {
    val failure=intercept[RuntimeException](work)
    assertEquals(StorageFailure.classOf(failure).flatMap(_.common),Some(ponygirls.storage.StorageFailureClass.UnitTooLarge))
  }
  private def snapshot(s: ContractStore,owner: String,sources: List[IngestReceipt]): Any =
    (s.queue.owners,sources.map(row => (s.queueRow(row.jobId),s.archive.session(owner,row.sessionId))),
      s.receipts(owner),s.epochs.security(),s.searchRows,s.retirements)
  private def small(auth: Auth,owner: Identity): Unit = {
    val request=ClientEnvelope(UUID.randomUUID(),Operation.CreateGroup("still writable"))
    val result=auth.mutate(owner,request)
    assert(result.isInstanceOf[Result.Mutation])
    assertEquals(auth.receipt(owner,request.requestId),result)
  }

  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)

  adapter.ownerOperationBound.foreach { bound =>
    on(StorePart.Accounts,StorePart.OwnerRebuild)("a rebuild at the store's bound succeeds; one beyond it changes no target, source, job, publication or receipt") {
      bound.store(config,config) { case BoundedOwnerStore(seed,s,_) =>
        val tooMany=added(seed,"a",bound.sizes.rebuild+1)
        added(seed,"b",bound.sizes.rebuild)
        def apply(auth: Auth,owner: Identity): Result = {
          val plan=auth.previewOwnerReindex(owner)
          auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true)))
        }
        val (auth,a)=signed(s,"a")
        val before=snapshot(s,"a",tooMany)
        refuses(apply(auth,a))
        assertEquals(snapshot(s,"a",tooMany),before)
        small(auth,a)
        val (other,b)=signed(s,"b")
        val result=apply(other,b).asInstanceOf[Result.OwnerReindexed].result
        assertEquals((result.queued,s.receipts("b")),(bound.sizes.rebuild.toLong,1))
      }
    }

    on(StorePart.Accounts,StorePart.OwnerProfileSwitch)("a same-space profile switch at the store's bound succeeds; one beyond it preserves all owner state") {
      val next=config.copy(annotation=config.annotation.copy(model="owner-bound-next-model"))
      bound.store(config,next) { case BoundedOwnerStore(seed,s,_) =>
        val tooMany=added(seed,"a",bound.sizes.switch+1)
        val within=added(seed,"b",bound.sizes.switch)
        def apply(auth: Auth,owner: Identity): Unit = {
          val plan=auth.previewOwnerProfileSwitch(owner)
          auth.applyOwnerProfileSwitch(owner,OwnerProfileSwitch.Apply(UUID.randomUUID(),plan.targetProfile,plan.selectionHash),
            Vector(ponygirls.auth.AccountJson.actor(owner.user.id)))
        }
        val (auth,a)=signed(s,"a")
        val before=snapshot(s,"a",tooMany)
        refuses(apply(auth,a))
        assertEquals(snapshot(s,"a",tooMany),before)
        small(auth,a)
        val (other,b)=signed(s,"b")
        apply(other,b)
        assertEquals((s.queue.owners("b").profile,s.receipts("b")),(next.profile,1))
        assert(within.forall(row => s.queueRow(row.jobId).state==JobState.Failed))
      }
    }

    on(StorePart.Accounts,StorePart.BulkRetry)("a bulk retry at the store's bound succeeds; one beyond it leaves failed jobs and receipts as they were") {
      bound.store(config,config) { case BoundedOwnerStore(seed,s,_) =>
        def failed(owner: String,count: Int): List[IngestReceipt] = {
          val jobs=added(seed,owner,count)
          jobs.foreach(row => seed.plant(row.jobId)(_.copy(state=JobState.Failed,attempts=Jobs.attemptLimit,error=Some("model-http"))))
          jobs
        }
        val tooMany=failed("a",bound.sizes.bulkRetry+1)
        val within=failed("b",bound.sizes.bulkRetry)
        def apply(auth: Auth,owner: Identity): Result = {
          val plan=auth.previewRetryFailed(owner)
          auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.ApplyRetryFailed(plan.targetProfile,plan.selectionHash,true)))
        }
        val (auth,a)=signed(s,"a")
        val before=snapshot(s,"a",tooMany)
        refuses(apply(auth,a))
        assertEquals(snapshot(s,"a",tooMany),before)
        small(auth,a)
        val (other,b)=signed(s,"b")
        assertEquals(apply(other,b).asInstanceOf[Result.RetryFailed].result.retried,bound.sizes.bulkRetry.toLong)
        assertEquals(s.receipts("b"),1)
        assert(within.forall(row => s.queueRow(row.jobId).state==JobState.Queued))
      }
    }

    on(StorePart.Accounts,StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("a mass retry at the store's bound succeeds, every job of it renewed; one beyond it leaves the failed jobs, their runs and the receipts as they were and begins no cohort") {
      bound.store(config,config) { case BoundedOwnerStore(seed,s,_) =>
        // Every selected job is of the kind that a mass retry renews: the most that it writes for a job.
        def failed(owner: String,count: Int): List[IngestReceipt] = {
          val jobs=added(seed,owner,count)
          jobs.foreach(row => seed.plant(row.jobId)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(UnmatchedDecision.code))))
          jobs
        }
        val tooMany=failed("a",bound.sizes.massRetry+1)
        val within=failed("b",bound.sizes.massRetry)
        def confirmed(auth: Auth,owner: Identity): ClientEnvelope = {
          val plan=auth.previewMassRetry(owner)
          ClientEnvelope(UUID.randomUUID(),Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,true))
        }
        val (auth,a)=signed(s,"a")
        val request=confirmed(auth,a)
        def observed=(snapshot(s,"a",tooMany),tooMany.map(row => s.run(row.jobId)))
        val before=observed
        refuses(auth.mutate(a,request))
        assertEquals(observed,before)
        assertEquals(intercept[DomainError](auth.reindexStatus(a,request.requestId)).code,"not-found")
        assertEquals(intercept[DomainError](auth.receipt(a,request.requestId)).code,"not-found")
        small(auth,a)
        val (other,b)=signed(s,"b")
        val applying=confirmed(other,b)
        val runs=within.map(row => s.run(row.jobId))
        assertEquals(other.mutate(b,applying).asInstanceOf[Result.MassRetried].result.counts.renewed,bound.sizes.massRetry.toLong)
        assertEquals((s.receipts("b"),other.reindexStatus(b,applying.requestId).pending),(1,bound.sizes.massRetry.toLong))
        assert(within.forall(row => s.queueRow(row.jobId).state==JobState.Queued))
        assert(within.map(row => s.run(row.jobId)).zip(runs).forall(_!=_),"every renewed job has another run")
      }
    }

    on(StorePart.Accounts)("revoking an oversized set of sessions ends none; ending one session leaves a set the store can revoke together") {
      bound.store(config,config) { case BoundedOwnerStore(seed,s,_) =>
        val auth=s.auth(s.config)
        val all=seed.accounts.read(_.accounts.directory(None,auth.declared))
        val user=all.find(_.id=="a").get
        val sessions=List.fill(bound.sizes.sessionRevocation+1) {
          seed.accounts.write(_.accounts.sessions(() => all).establish(user,None)).secret
        }
        def live = sessions.map(secret => auth.accountSession(secret).nonEmpty)
        def revoke() = s.accounts.write(_.accounts.sessions(() => all).revokeSessions("a",None))
        val before=(live,s.epochs.security(),s.receipts("a"))
        refuses(revoke())
        assertEquals((live,s.epochs.security(),s.receipts("a")),before)
        auth.logout(auth.browser(sessions.head))
        revoke()
        assert(live.forall(!_))
        assertEquals((s.epochs.security(),s.receipts("a")),(before._2+sessions.size,0))
      }
    }

    on(StorePart.Accounts)("deleting a group with too many members leaves its memberships, invitations and receipts; after one leaves it can be deleted") {
      val extra=List.tabulate(bound.sizes.groupMembers)(n => config.users.head.copy(id=s"extra$n",login=s"extra$n"))
      val declared=config.copy(users=config.users++extra)
      bound.store(declared,declared) { case BoundedOwnerStore(seed,s,_) =>
        val group=UUID.randomUUID()
        seed.mutations.mutate("a")(_.created(group,"readers"))
        extra.foreach { user =>
          val invitation=UUID.randomUUID()
          seed.mutations.mutate("a")(_.invited(invitation,group,user.id))
          seed.mutations.mutate(user.id)(_.accepted(invitation,group))
        }
        val open=UUID.randomUUID()
        seed.mutations.mutate("a")(_.invited(open,group,"b"))
        val (auth,a)=signed(s,"a")
        def read=(s.mutations.groups("a"),s.mutations.groups("b"),s.epochs.security(),s.receipts("a"))
        val before=read
        val request=ClientEnvelope(UUID.randomUUID(),Operation.DeleteGroup(group))
        refuses(auth.mutate(a,request))
        assertEquals(read,before)
        s.mutations.mutate(extra.head.id)(_.removed(group,extra.head.id))
        assert(auth.mutate(a,request).isInstanceOf[Result.Mutation])
        assertEquals((s.mutations.groups("a").groups,s.mutations.groups("b").invitations,s.receipts("a")),(Nil,Nil,1))
      }
    }

    on(StorePart.Accounts)("retry of a job with too many kept partials leaves them and its receipt unchanged; a job just within the bound can be retried") {
      bound.store(config,config) { case BoundedOwnerStore(seed,s,checkpoints) =>
        def withKept(owner: String,count: Int): IngestReceipt = {
          val row=added(seed,owner,1).head
          val claim=claimed(seed,owner)
          assertEquals(row.jobId,claim.jobId)
          (0 until count).foreach { w =>
            val key=IndexCheckpoints.annotation(claim,w,io.circe.Json.fromInt(w))
            val part=ProblemPassages.Part(ProblemPassages.Point(0,0),ProblemPassages.Point(2,0),false,"kept",Nil)
            val kept=AnnotationPartial(ProblemPassages.Decision(Vector(part)),8,2,1,Vector(2),UUID.randomUUID())
            assertEquals(checkpoints.reserveAnnotation(claim,key,false),AnnotationReservation.Reserved(1))
            assertEquals(checkpoints.continueAnnotation(claim,key,1,kept),1)
          }
          row
        }
        val tooMany=withKept("a",bound.sizes.retryWindows+1)
        val within=withKept("b",bound.sizes.retryWindows)
        val (auth,a)=signed(s,"a")
        val before=(snapshot(s,"a",List(tooMany)),s.written(tooMany.jobId))
        refuses(auth.mutate(a,ClientEnvelope(UUID.randomUUID(),Operation.RetryJob(tooMany.jobId))))
        assertEquals((snapshot(s,"a",List(tooMany)),s.written(tooMany.jobId)),before)
        small(auth,a)
        val (other,b)=signed(s,"b")
        assert(other.mutate(b,ClientEnvelope(UUID.randomUUID(),Operation.RetryJob(within.jobId))).isInstanceOf[Result.Mutation])
        assertEquals((s.partials(within.jobId),s.queueRow(within.jobId).state,s.receipts("b")),(Nil,JobState.Queued,1))
      }
    }

    on(StorePart.Accounts,StorePart.OwnerRebuild)("an oversized retirement refuses the whole mixed rebuild cohort; at the retirement bound the rebuild publishes and retires its pins") {
      val retirement=bound.forRetirement
      retirement.store(config,config) { case BoundedOwnerStore(seed,s,_) =>
        def published(owner: String,count: Int): (IngestReceipt,List[ContentView]) = {
          val row=added(seed,owner,1).head
          val pins=(0 until count).toList.map { n =>
            if(n!=0) seed.retry(row.jobId)
            val claim=claimed(seed,owner)
            assertEquals(claim.jobId,row.jobId)
            assert(seed.archive.publishProblems(claim,ProblemPublicationFixtures.oneProblem(claim)))
            seed.archive.session(owner,row.sessionId).view
          }
          (row,pins)
        }
        def confirmed(auth: Auth,owner: Identity): ClientEnvelope = {
          val plan=auth.previewOwnerReindex(owner)
          ClientEnvelope(UUID.randomUUID(),Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true))
        }
        val (large,largePins)=published("a",retirement.sizes.retirement+1)
        val (smallSource,smallPins)=published("a",1)
        val cohort=List(large -> largePins,smallSource -> smallPins)
        def observed = (snapshot(s,"a",cohort.map(_._1)),cohort.map { (row,pins) =>
          (s.staged(row.jobId),pins.map(pin => s.chunks("a",row.sessionId,pin,0,10)))
        })
        val (auth,a)=signed(s,"a")
        val request=confirmed(auth,a)
        val before=observed
        refuses(auth.mutate(a,request))
        assertEquals(observed,before)
        assertEquals(intercept[DomainError](auth.reindexStatus(a,request.requestId)).code,"not-found")
        assertEquals(intercept[DomainError](auth.receipt(a,request.requestId)).code,"not-found")
        small(auth,a)

        // A claim accepted by another writer with a larger unit limit is still checked before it starts a stage.
        seed.rebuild("a")
        val first=claimed(seed,"a")
        val claim=if(first.jobId==large.jobId) first else claimed(seed,"a")
        assertEquals(claim.jobId,large.jobId)
        val start=observed
        refuses(s.archive.publishProblems(claim,ProblemPublicationFixtures.oneProblem(claim)))
        assertEquals(observed,start)

        val (within,old)=published("b",retirement.sizes.retirement)
        val (other,b)=signed(s,"b")
        assert(other.mutate(b,confirmed(other,b)).isInstanceOf[Result.OwnerReindexed])
        val rebuilding=claimed(seed,"b")
        assert(s.archive.publishProblems(rebuilding,ProblemPublicationFixtures.oneProblem(rebuilding)))
        assertNotEquals(s.archive.session("b",within.sessionId).view,old.last)
        old.foreach(pin => assertEquals(intercept[DomainError](s.chunks("b",within.sessionId,pin,0,10)).code,"indexed-view-retired"))
      }
    }

    on(StorePart.Accounts,StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("an oversized retirement refuses the whole mixed mass retry; at the retirement bound the mass retry is applied, and its renewed job publishes and retires its pins") {
      val retirement=bound.forRetirement
      retirement.store(config,config) { case BoundedOwnerStore(seed,s,_) =>
        /** A source of the owner that has published `count` times, each time by a run of its own, with the pins of
          * its publications; its job then failed as the kind that a mass retry renews. */
        def renewable(owner: String,count: Int): (IngestReceipt,List[ContentView]) = {
          val row=added(seed,owner,1).head
          val pins=(0 until count).toList.map { n =>
            if(n!=0) seed.retry(row.jobId)
            val claim=claimed(seed,owner)
            assertEquals(claim.jobId,row.jobId)
            assert(seed.archive.publishProblems(claim,ProblemPublicationFixtures.oneProblem(claim)))
            seed.archive.session(owner,row.sessionId).view
          }
          seed.plant(row.jobId)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(UnmatchedDecision.code)))
          (row,pins)
        }
        def confirmed(auth: Auth,owner: Identity): ClientEnvelope = {
          val plan=auth.previewMassRetry(owner)
          ClientEnvelope(UUID.randomUUID(),Operation.ApplyMassRetry(plan.targetProfile,plan.selectionHash,true))
        }
        val (large,largePins)=renewable("a",retirement.sizes.retirement+1)
        val (smallSource,smallPins)=renewable("a",1)
        val cohort=List(large -> largePins,smallSource -> smallPins)
        def observed = (snapshot(s,"a",cohort.map(_._1)),cohort.map { (row,pins) =>
          (s.run(row.jobId),s.staged(row.jobId),pins.map(pin => s.chunks("a",row.sessionId,pin,0,10)))
        })
        val (auth,a)=signed(s,"a")
        val request=confirmed(auth,a)
        val before=observed
        refuses(auth.mutate(a,request))
        assertEquals(observed,before)
        assertEquals(intercept[DomainError](auth.reindexStatus(a,request.requestId)).code,"not-found")
        assertEquals(intercept[DomainError](auth.receipt(a,request.requestId)).code,"not-found")
        small(auth,a)

        // A job that another writer renewed under a larger unit limit is still checked before it starts a stage.
        assertEquals(seed.massRetry("a").counts.renewed,2L)
        val first=claimed(seed,"a")
        val claim=if(first.jobId==large.jobId) first else claimed(seed,"a")
        assertEquals(claim.jobId,large.jobId)
        val start=observed
        refuses(s.archive.publishProblems(claim,ProblemPublicationFixtures.oneProblem(claim)))
        assertEquals(observed,start)

        val (within,old)=renewable("b",retirement.sizes.retirement)
        val (other,b)=signed(s,"b")
        val applying=confirmed(other,b)
        assert(other.mutate(b,applying).isInstanceOf[Result.MassRetried])
        val renewing=claimed(seed,"b")
        assert(s.archive.publishProblems(renewing,ProblemPublicationFixtures.oneProblem(renewing)))
        assertNotEquals(s.archive.session("b",within.sessionId).view,old.last)
        old.foreach(pin => assertEquals(intercept[DomainError](s.chunks("b",within.sessionId,pin,0,10)).code,"indexed-view-retired"))
        assertEquals(other.reindexStatus(b,applying.requestId).complete,1L)
      }
    }
  }
}
