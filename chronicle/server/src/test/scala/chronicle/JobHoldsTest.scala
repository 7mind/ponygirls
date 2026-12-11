package chronicle

import chronicle.api.*
import io.circe.Json
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.*

/** The failure records of the archive's port (SessionArchive `fail`, `holdTransient`, `holdProvider`) and the holds they
  * leave, on both stores: what a record decides and writes, what it leaves as it was, and when a claim takes the job again.
  * Time is the store's: a case reads the store's clock and moves it forward (ContractStore.now, advance). Every case has one
  * claimer whose claims come one after another, so a claim that answers None says that no job of the owner is claimable (a
  * claim beside another claim may miss a claimable job: docs/drafts/20261130-1630-annotation-pool-p4-intermittent.md). The
  * parking of a claim that its owner's indexing no longer admits is ProviderHoldContract's, on both stores (the owner's
  * choice turned off while a call runs: the worker's record parks the job), beside PostgreSQL's OwnerIndexingJobsTest. */
abstract class JobHoldsContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  private val lease=300
  /** What a case leaves of a hold when it states that the job is not claimable yet: PostgreSQL's clock runs on while the
    * case's statements run. */
  private val margin=30.seconds
  private val stage=IndexingStage.Publication
  private val refused=ProviderFailure("model-http",IndexingStage.Annotation,ProviderFailureClass.Refunded,Some(1))
  private val charged=ProviderFailure("model-timeout",IndexingStage.Embedding,ProviderFailureClass.Charged,None)
  private val accepted=Json.obj("accepted"->Json.True)
  private def withStore(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def ingest(f: ContractStore): UUID = f.archive.ingest("a",Fixtures.snapshot()).jobId
  private def claim(f: ContractStore): Option[Claim] = f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),lease)
  private def deadline: Deadline = Deadline.now+30.seconds
  private def delay(count: Int): FiniteDuration = Jobs.transientBackoff.delay(count)
  private def key(c: Claim,window: Int): CheckpointKey = IndexCheckpoints.key(c,IndexingStage.Annotation,window,0,"synthetic-policy",Json.fromInt(window))
  /** The count and the end of a hold, of either kind. */
  private def held(outcome: TransientOutcome | ProviderOutcome)(using munit.Location): (Int,Instant) = outcome match {
    case TransientOutcome.Held(count,end) => (count,end)
    case ProviderOutcome.Held(count,end) => (count,end)
    case other => fail(s"not held: $other")
  }
  /** `end` is `interval` after the store's clock at the record, which was read `before` and `after` it. */
  private def assertEnds(end: Instant,before: Instant,after: Instant,interval: FiniteDuration)(using munit.Location): Unit =
    assert(!end.isBefore(before.plusNanos(interval.toNanos)) && !end.isAfter(after.plusNanos(interval.toNanos)),s"a hold of $interval recorded between $before and $after ends $end")
  /** The owner's job after `attempts` charged failures: Queued, without a hold. */
  private def charge(f: ContractStore,attempts: Int): Unit = (1 to attempts).foreach(_ => f.archive.fail(claim(f).get,"model-timeout",IndexingStage.Annotation))
  /** The owner's job after `count` transient failures in a row, each hold's end passed. */
  private def failTransiently(f: ContractStore,count: Int): Unit = (1 to count).foreach { n =>
    assertEquals(held(f.archive.holdTransient(claim(f).get,None,deadline))._1,n); f.advance(delay(n))
  }

  on(StorePart.Content,StorePart.Jobs)("a transient failure holds its job: Queued with the transient code and its stage, the attempt refunded, the count 1, the hold's end the first delay after the store's clock; no claim takes the job before that end, and the first claim after it does, with a new fence and an attempt charged") { withStore { f =>
    val id=ingest(f); val first=claim(f).get
    assertEquals(f.job(id).copy(until=None),JobRecord(JobState.Running,1,None,None,0,None))
    val before=f.now; val (count,end)=held(f.archive.holdTransient(first,Some(stage),deadline)); val after=f.now
    assertEquals(count,1); assertEnds(end,before,after,delay(1))
    assertEquals(f.job(id),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(stage),1,Some(end)))
    assertEquals(claim(f),None,"held")
    f.advance(delay(1)-margin); assertEquals(claim(f),None,"held until its end")
    f.advance(margin)
    val next=claim(f).get
    assertEquals((next.jobId,next.fence,next.runId),(id,first.fence+1,first.runId))
    assertEquals(f.job(id).copy(until=None),JobRecord(JobState.Running,1,Some(Jobs.transientCode),Some(stage),1,None),"the claim charges its attempt and keeps the job's last failure and count")
  }}
  on(StorePart.Content,StorePart.Jobs)("a claim passes a held job by: it takes the owner's other job, nothing while that one is held too, and each at its hold's end") { withStore { f =>
    val first=ingest(f); val second=ingest(f)
    val one=claim(f).get; held(f.archive.holdTransient(one,None,deadline))
    val other=claim(f).get; assertEquals(Set(one.jobId,other.jobId),Set(first,second),"the held job is passed by")
    assertEquals(held(f.archive.holdProvider(other,charged,deadline))._1,1,"a count is its job's")
    assertEquals(claim(f),None)
    f.advance(delay(1))
    assertEquals(Set(claim(f).get.jobId,claim(f).get.jobId),Set(first,second)); assertEquals(claim(f),None)
  }}
  on(StorePart.Content,StorePart.Jobs)("each further failure in a row is held longer (1, 2, 4, 8, then 15 minutes), a transient and a provider failure counting alike; a failure of an attempt that committed progress starts the count again at 1, and a renewal of such an attempt returns it to 0") { withStore { f =>
    val id=ingest(f)
    (1 to 6).foreach { n =>
      val current=claim(f).get; val before=f.now
      val (count,end)=held(if(n%2==1) f.archive.holdTransient(current,Some(stage),deadline) else f.archive.holdProvider(current,refused,deadline))
      assertEquals(count,n); assertEnds(end,before,f.now,delay(n)); assertEquals((f.job(id).consecutive,f.job(id).attempts),(n,0))
      f.advance(delay(n))
    }
    assertEquals((1 to 6).map(delay(_).toMinutes).toList,List(1L,2L,4L,8L,15L,15L))
    val progressing=claim(f).get; f.archive.checkpoint(progressing,key(progressing,0),accepted)
    assertEquals(held(f.archive.holdTransient(progressing,Some(stage),deadline))._1,1)
    f.advance(delay(1))
    val renewing=claim(f).get
    assert(f.archive.renew(renewing,lease)); assertEquals(f.job(id).consecutive,1,"a renewal without progress keeps the count")
    f.archive.checkpoint(renewing,key(renewing,1),accepted)
    assert(f.archive.renew(renewing,lease)); assertEquals(f.job(id).consecutive,0)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("the tenth transient failure in a row fails the job with the transient code, its attempt refunded like the nine before it; no claim takes the job, and the owner's retry queues it anew with the count 0") { withStore { f =>
    val id=ingest(f); failTransiently(f,Jobs.transientBackoff.limit-1)
    assertEquals(f.archive.holdTransient(claim(f).get,None,deadline),TransientOutcome.Exhausted(Jobs.transientBackoff.limit))
    assertEquals(f.job(id),JobRecord(JobState.Failed,0,Some(Jobs.transientCode),None,Jobs.transientBackoff.limit,None))
    assertEquals(claim(f),None); f.advance(1.hour); assertEquals(claim(f),None)
    f.retry(id)
    assertEquals(f.job(id),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,0,None))
    assert(claim(f).nonEmpty)
  }}
  /** Every record of `stale`: none is held, parked or failed. */
  private def records(f: ContractStore,stale: Claim)(using munit.Location): Unit = {
    assertEquals(f.archive.holdTransient(stale,Some(stage),deadline),TransientOutcome.Ended)
    assertEquals(f.archive.holdProvider(stale,refused,deadline),ProviderOutcome.Ended)
    assertEquals(f.archive.holdProvider(stale,charged.copy(reservation=Some(AnnotationAttempts.reservationLimit)),deadline),ProviderOutcome.Ended)
    f.archive.fail(stale,"model-timeout",IndexingStage.Annotation); f.archive.fail(stale,AnnotationAttempts.exhaustedCode)
  }
  on(StorePart.Content,StorePart.Jobs)("a record of a claim whose lease ended changes nothing, and neither does it once another claim has the job under a new fence") { withStore { f =>
    val id=ingest(f); val first=claim(f).get
    f.advance((lease+1).seconds)
    val ended=f.job(id); assertEquals(ended.copy(until=None),JobRecord(JobState.Running,1,None,None,0,None))
    records(f,first); assertEquals(f.job(id),ended,"the lease ended")
    val second=claim(f).get; assertEquals(second.fence,first.fence+1)
    val taken=f.job(id); assertEquals(taken.copy(until=None),JobRecord(JobState.Running,2,None,None,0,None))
    records(f,first); assertEquals(f.job(id),taken,"another claim's fence")
    assertEquals(held(f.archive.holdTransient(second,Some(stage),deadline))._1,1,"the current claim's record is taken")
  }}
  on(StorePart.Content,StorePart.Jobs)("a record of a claim changes nothing once its owner's target moved") { withStore { f =>
    val id=ingest(f); val first=claim(f).get; val running=f.job(id)
    f.retarget("a",f.config.profile)
    records(f,first); assertEquals(f.job(id),running)
  }}
  on(StorePart.Content,StorePart.Jobs)("a record of a claim changes nothing once its owner is disabled") { withStore { f =>
    val id=ingest(f); val first=claim(f).get; val running=f.job(id)
    f.disable("a")
    records(f,first); assertEquals(f.job(id),running)
  }}
  on(StorePart.Content,StorePart.Jobs)("a record repeated with its claim is answered with the record and not written again; a record of another kind finds none of its own") { withStore { f =>
    val id=ingest(f)
    val first=claim(f).get; val transient=f.archive.holdTransient(first,Some(stage),deadline); val left=f.job(id)
    assertEquals(transient,TransientOutcome.Held(1,left.until.get))
    assertEquals(f.archive.holdTransient(first,None,deadline),transient); assertEquals(f.archive.holdProvider(first,refused,deadline),ProviderOutcome.Ended)
    f.archive.fail(first,"model-timeout"); assertEquals(f.job(id),left)
    f.advance(delay(1))
    val second=claim(f).get; val provider=f.archive.holdProvider(second,charged,deadline); val again=f.job(id)
    assertEquals(provider,ProviderOutcome.Held(2,again.until.get))
    assertEquals(f.archive.holdProvider(second,charged,deadline),provider); assertEquals(f.archive.holdProvider(second,refused,deadline),ProviderOutcome.Ended,"another code")
    assertEquals(f.archive.holdTransient(second,Some(stage),deadline),TransientOutcome.Ended); assertEquals(f.job(id),again)
    f.advance(delay(2))
    val third=claim(f).get; val last=refused.copy(reservation=Some(AnnotationAttempts.reservationLimit))
    assertEquals(f.archive.holdProvider(third,last,deadline),ProviderOutcome.Failed(3,Some(ProviderTerminal.ReservationLimit)))
    val failed=f.job(id); assertEquals(failed,JobRecord(JobState.Failed,1,Some("model-http"),Some(IndexingStage.Annotation),3,None))
    assertEquals(f.archive.holdProvider(third,last,deadline),ProviderOutcome.Failed(3,None)); assertEquals(f.job(id),failed)
  }}
  on(StorePart.Content,StorePart.Jobs)("the terminal transient record repeated with its claim is answered Exhausted again") { withStore { f =>
    val id=ingest(f); failTransiently(f,Jobs.transientBackoff.limit-1)
    val last=claim(f).get; val exhausted=TransientOutcome.Exhausted(Jobs.transientBackoff.limit)
    assertEquals(f.archive.holdTransient(last,Some(stage),deadline),exhausted); val failed=f.job(id)
    assertEquals(f.archive.holdTransient(last,Some(stage),deadline),exhausted); assertEquals(f.job(id),failed)
  }}
  // A job of an older revision whose claim keeps its lease: what each record makes of it, at the job's first attempt and at
  // its last (`attempts`: the attempts charged when the failure is recorded). The rule of `fail` is stated twice, in the
  // statements of PostgresArchive.failAt and in FailureRecord.failure for the stores that read the facts out: the rows of
  // the last attempt are where the two could part unnoticed.
  private def superseded(attempts: Int): JobRecord = JobRecord(JobState.Failed,attempts,Some(Jobs.supersededRevision),None,0,None)
  List[(String,Int,(SessionArchive,Claim) => Any,Any,JobRecord)](
    ("a transient failure ends it superseded",1,(a,c) => a.holdTransient(c,Some(stage),deadline),TransientOutcome.Ended,superseded(1)),
    ("a provider failure that would be held ends it superseded",1,(a,c) => a.holdProvider(c,charged,deadline),ProviderOutcome.Ended,superseded(1)),
    ("a charged failure that would be queued again ends it superseded",1,(a,c) => a.fail(c,"model-timeout",IndexingStage.Annotation),(),superseded(1)),
    ("a provider failure at its window's last reservation fails it with the failure's code",1,(a,c) => a.holdProvider(c,refused.copy(reservation=Some(AnnotationAttempts.reservationLimit)),deadline),
      ProviderOutcome.Failed(1,Some(ProviderTerminal.ReservationLimit)),JobRecord(JobState.Failed,0,Some("model-http"),Some(IndexingStage.Annotation),1,None)),
    ("a failure with a terminal code fails it with that code",1,(a,c) => a.fail(c,AnnotationAttempts.exhaustedCode,IndexingStage.Annotation),(),
      JobRecord(JobState.Failed,1,Some(AnnotationAttempts.exhaustedCode),Some(IndexingStage.Annotation),0,None)),
    ("a charged failure of its last attempt fails it with the failure's code, the attempts kept, and does not end it superseded",Jobs.attemptLimit,(a,c) => a.fail(c,"worker-fault",IndexingStage.Embedding),(),
      JobRecord(JobState.Failed,Jobs.attemptLimit,Some("worker-fault"),Some(IndexingStage.Embedding),0,None)),
    ("a charged provider failure of its last attempt fails it with the failure's code, the attempts kept",Jobs.attemptLimit,(a,c) => a.holdProvider(c,charged,deadline),
      ProviderOutcome.Failed(1,Some(ProviderTerminal.AttemptLimit)),JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-timeout"),Some(IndexingStage.Embedding),1,None)),
    ("a provider's refusal of its last attempt, which would be held, ends it superseded",Jobs.attemptLimit,(a,c) => a.holdProvider(c,refused,deadline),ProviderOutcome.Ended,superseded(Jobs.attemptLimit)),
    ("a transient failure of its last attempt ends it superseded",Jobs.attemptLimit,(a,c) => a.holdTransient(c,Some(stage),deadline),TransientOutcome.Ended,superseded(Jobs.attemptLimit))
  ).foreach { (name,attempts,record,outcome,left) =>
    on(StorePart.Content,StorePart.Jobs)(s"a job of an older revision is never held nor queued again: $name, and the head's job is claimed next") { withStore { f =>
      val request=Fixtures.snapshot(); val older=f.archive.ingest("a",request); charge(f,attempts-1); val first=claim(f).get
      val head=f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
      assertEquals((f.job(older.jobId).state,f.job(older.jobId).attempts),(JobState.Running,attempts),"a Running job with a valid lease keeps its claim under a newer head")
      assertEquals(record(f.archive,first),outcome)
      assertEquals(f.job(older.jobId),left)
      assertEquals(claim(f).map(_.jobId),Some(head.jobId))
    }}
  }
  on(StorePart.Content,StorePart.Jobs)("a provider's refusal gives the claim's attempt back and a charged failure keeps it; either holds the job with the failure's code and stage") { withStore { f =>
    val id=ingest(f)
    val (_,first)=held(f.archive.holdProvider(claim(f).get,refused,deadline))
    assertEquals(f.job(id),JobRecord(JobState.Queued,0,Some("model-http"),Some(IndexingStage.Annotation),1,Some(first)))
    assertEquals(claim(f),None); f.advance(delay(1))
    val (_,second)=held(f.archive.holdProvider(claim(f).get,charged,deadline))
    assertEquals(f.job(id),JobRecord(JobState.Queued,1,Some("model-timeout"),Some(IndexingStage.Embedding),2,Some(second)))
    assertEquals(claim(f),None); f.advance(delay(2)-margin); assertEquals(claim(f),None,"held until its end")
    f.advance(margin); assertEquals(f.job(claim(f).get.jobId).attempts,2)
  }}
  on(StorePart.Content,StorePart.Jobs)("a provider failure of the job's last attempt fails the job with the failure's code when it is charged, and is held, the attempt refunded, when it is a refusal") {
    withStore { f =>
      val id=ingest(f); charge(f,Jobs.attemptLimit-1)
      assertEquals(f.archive.holdProvider(claim(f).get,charged,deadline),ProviderOutcome.Failed(1,Some(ProviderTerminal.AttemptLimit)))
      assertEquals(f.job(id),JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-timeout"),Some(IndexingStage.Embedding),1,None)); assertEquals(claim(f),None)
    }
    withStore { f =>
      val id=ingest(f); charge(f,Jobs.attemptLimit-1)
      val (count,end)=held(f.archive.holdProvider(claim(f).get,refused,deadline))
      assertEquals(f.job(id),JobRecord(JobState.Queued,Jobs.attemptLimit-1,Some("model-http"),Some(IndexingStage.Annotation),count,Some(end)))
    }
  }
  on(StorePart.Content,StorePart.Jobs)("the tenth failure in a row fails the job with a provider failure's code as well, and a refusal's attempt is given back all the same") { withStore { f =>
    val id=ingest(f); failTransiently(f,Jobs.transientBackoff.limit-1)
    assertEquals(f.archive.holdProvider(claim(f).get,refused,deadline),ProviderOutcome.Failed(Jobs.transientBackoff.limit,Some(ProviderTerminal.ConsecutiveLimit)))
    assertEquals(f.job(id),JobRecord(JobState.Failed,0,Some("model-http"),Some(IndexingStage.Annotation),Jobs.transientBackoff.limit,None)); assertEquals(claim(f),None)
  }}
  on(StorePart.Content,StorePart.Jobs)("a charged failure queues the job again at once with its code and stage, the attempt kept and the count of consecutive failures back at 0; the failure of the fifth attempt fails the job") { withStore { f =>
    val id=ingest(f); failTransiently(f,1)
    f.archive.fail(claim(f).get,"model-timeout",IndexingStage.Embedding)
    assertEquals(f.job(id),JobRecord(JobState.Queued,1,Some("model-timeout"),Some(IndexingStage.Embedding),0,None))
    (2 until Jobs.attemptLimit).foreach { attempts =>
      f.archive.fail(claim(f).get,"worker-fault")
      assertEquals(f.job(id),JobRecord(JobState.Queued,attempts,Some("worker-fault"),None,0,None))
    }
    f.archive.fail(claim(f).get,"model-timeout",IndexingStage.Annotation)
    assertEquals(f.job(id),JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-timeout"),Some(IndexingStage.Annotation),0,None)); assertEquals(claim(f),None)
  }}
  List(AnnotationAttempts.exhaustedCode,AnnotationAttempts.reservationExhaustedCode,AnnotationAttempts.inputChangedCode,IndexingBudget.exceededCode).foreach { code =>
    on(StorePart.Content,StorePart.Jobs)(s"a failure with the terminal code $code fails the job at its first attempt") { withStore { f =>
      val id=ingest(f); f.archive.fail(claim(f).get,code,IndexingStage.Annotation)
      assertEquals(f.job(id),JobRecord(JobState.Failed,1,Some(code),Some(IndexingStage.Annotation),0,None)); assertEquals(claim(f),None)
    }}
  }
  on(StorePart.Content,StorePart.Jobs)("a hold is the store's: an archive opened on the store afterwards takes the held job at its end and not before") { withStore { f =>
    val id=ingest(f); held(f.archive.holdTransient(claim(f).get,Some(stage),deadline))
    val opened=f.opened()
    def taken: Option[UUID] = opened.claim(opened.knownProfiles,ClaimScope.Owner("a"),lease).map(_.jobId)
    assertEquals(taken,None); f.advance(delay(1)-margin); assertEquals(taken,None)
    f.advance(margin); assertEquals(taken,Some(id))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts,StorePart.OwnerRebuild)("before its end a hold ends with the owner's retry and with a rebuild, which queue the job anew at once with the count 0, and with a newer revision of the source, which ends the held job superseded") {
    withStore { f =>
      val id=ingest(f); held(f.archive.holdTransient(claim(f).get,Some(stage),deadline))
      f.retry(id)
      assertEquals(f.job(id),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(stage),0,None)); assertEquals(claim(f).map(_.jobId),Some(id))
    }
    withStore { f =>
      val id=ingest(f); held(f.archive.holdProvider(claim(f).get,charged,deadline))
      f.rebuild("a")
      assertEquals(f.job(id),JobRecord(JobState.Queued,0,None,None,0,None)); assertEquals(claim(f).map(_.jobId),Some(id))
    }
    withStore { f =>
      val request=Fixtures.snapshot(); val older=f.archive.ingest("a",request)
      held(f.archive.holdTransient(claim(f).get,Some(stage),deadline))
      val head=f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
      assertEquals(f.job(older.jobId),JobRecord(JobState.Failed,0,Some(Jobs.supersededRevision),None,1,None))
      assertEquals(claim(f).map(_.jobId),Some(head.jobId)); f.advance(delay(1)); assertEquals(claim(f),None)
    }
  }
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("both holds return at their deadline while a conflicting purge is still in flight") { withStore { f =>
    val id=ingest(f); val current=claim(f).get; val running=f.job(id)
    val locked=new java.util.concurrent.CountDownLatch(1)
    val release=new java.util.concurrent.CountDownLatch(1)
    val threads=java.util.concurrent.Executors.newFixedThreadPool(3)
    val tryFor=250.millis
    val clockTolerance=25.millis
    val guard=5.seconds
    val archive=f.archive
    final class Rollback extends RuntimeException
    val purge=threads.submit(new java.util.concurrent.Callable[Unit] {
      def call(): Unit = try {
        f.mutations.mutate("a") { unit =>
          if(!unit.purge(current.sessionId)) throw new AssertionError("the purge did not find the claimed source")
          locked.countDown()
          if(!release.await(2*guard.toNanos,java.util.concurrent.TimeUnit.NANOSECONDS)) throw new AssertionError("the purge was never released")
          throw new Rollback
        }
      } catch { case _: Rollback => () }
    })
    var knownAbsent=true
    try {
      if(!locked.await(guard.toNanos,java.util.concurrent.TimeUnit.NANOSECONDS)) {
        if(purge.isDone) purge.get()
        fail("the purge did not reach its callback")
      }
      val records=List[Deadline => Any](until => archive.holdTransient(current,Some(stage),until),until => archive.holdProvider(current,refused,until))
      val ends=records.map(record => threads.submit(new java.util.concurrent.Callable[(StorageFailureClass,Deadline,Deadline)] {
        def call(): (StorageFailureClass,Deadline,Deadline) = {
          val until=Deadline.now+tryFor
          try { record(until); throw new AssertionError("the hold took effect with the conflicting purge still open") }
          catch { case scala.util.control.NonFatal(failure) => (StorageFailure.classOf(failure).getOrElse(throw failure),until,Deadline.now) }
        }
      }))
      ends.foreach { result =>
        val (failure,until,ended)=result.get(guard.toNanos,java.util.concurrent.TimeUnit.NANOSECONDS)
        assert(Set(StorageFailureClass.Unavailable,StorageFailureClass.LockTimeout,StorageFailureClass.DeadlineExceeded,StorageFailureClass.OutcomeUnknown,StorageFailureClass.ConflictWithWriter)(failure))
        if(failure==StorageFailureClass.OutcomeUnknown) knownAbsent=false
        if(failure!=StorageFailureClass.ConflictWithWriter) assert(ended+clockTolerance>=until,"the request was cut before its deadline")
      }
    } finally { release.countDown(); threads.shutdown() }
    purge.get(guard.toNanos,java.util.concurrent.TimeUnit.NANOSECONDS)
    if(knownAbsent) assertEquals(f.job(id),running)
  }}

  on(StorePart.Content,StorePart.Jobs)("a record whose deadline has passed is not tried: it fails Unavailable and writes nothing, and the same record is taken afterwards") { withStore { f =>
    val id=ingest(f); val current=claim(f).get; val running=f.job(id)
    def passed: Deadline = Deadline.now-1.second
    assertEquals(intercept[StorageFailure](f.archive.holdTransient(current,Some(stage),passed)).failureClass,StorageFailureClass.Unavailable)
    assertEquals(intercept[StorageFailure](f.archive.holdProvider(current,refused,passed)).failureClass,StorageFailureClass.Unavailable)
    assertEquals(f.job(id),running)
    assertEquals(held(f.archive.holdTransient(current,Some(stage),deadline))._1,1)
  }}
  List[(String,StoreOperation,(SessionArchive,Claim) => TransientOutcome | ProviderOutcome)](
    ("transient",StoreOperation.HoldTransient,(a,c) => a.holdTransient(c,Some(stage),deadline)),
    ("provider",StoreOperation.HoldProvider,(a,c) => a.holdProvider(c,refused,deadline))
  ).foreach { (kind,operation,record) =>
    on(StorePart.Content,StorePart.Jobs)(s"a $kind record that the store refuses leaves the job with its claim, and the same record is taken afterwards") { withStore { f =>
      val id=ingest(f); val current=claim(f).get; val running=f.job(id)
      f.failing(StoreFault(operation,StorageFailureClass.LockTimeout,FaultEffect.Refused,1)); val archive=f.opened()
      assertEquals(intercept[StorageFailure](record(archive,current)).failureClass,StorageFailureClass.LockTimeout)
      assertEquals(f.job(id),running)
      val (count,end)=held(record(archive,current))
      assertEquals((count,f.job(id).state,f.job(id).until),(1,JobState.Queued,Some(end)))
    }}
    on(StorePart.Content,StorePart.Jobs)(s"a $kind record that took effect although its caller was told that it failed is answered by the same call and not written again") { withStore { f =>
      val id=ingest(f); val current=claim(f).get
      f.failing(StoreFault(operation,StorageFailureClass.Unavailable,FaultEffect.Lost,1)); val archive=f.opened()
      assertEquals(intercept[StorageFailure](record(archive,current)).failureClass,StorageFailureClass.Unavailable)
      val left=f.job(id); assertEquals((left.state,left.attempts,left.consecutive),(JobState.Queued,0,1))
      assertEquals(held(record(archive,current)),(1,left.until.get)); assertEquals(f.job(id),left)
    }}
  }
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("a claim that its owner's indexing no longer admits is parked by `fail` and by a provider's record, whatever its lease: Queued at once under a new fence with the attempt given back, or ended superseded under a newer head; a transient record writes nothing for it; an owner whose indexing is off is claimed for by no one") { withStore { f =>
    def row(id: UUID) = { val r=f.queueRow(id); (r.state,r.attempts,r.fence,r.until.nonEmpty,r.error) }
    val request=Fixtures.snapshot(); val first=f.archive.ingest("a",request).jobId
    val failed=claim(f).get
    f.chooseIndexing("a",false)
    f.archive.fail(failed,"model-timeout",IndexingStage.Annotation)
    assertEquals(row(first),(JobState.Queued,0,failed.fence+1,false,None),"parked by fail: no failure is recorded")
    assertEquals(claim(f),None)
    f.chooseIndexing("a",true)
    val refusedClaim=claim(f).get
    assertEquals((refusedClaim.jobId,row(first)),(first,(JobState.Running,1,failed.fence+2,true,None)))
    // The lease ends before the record: a parking needs none.
    f.chooseIndexing("a",false); f.advance((lease+1).seconds)
    assertEquals(f.archive.holdProvider(refusedClaim,refused,deadline),ProviderOutcome.Parked)
    assertEquals(row(first),(JobState.Queued,0,refusedClaim.fence+1,false,None))
    // The claim no longer holds the job: nothing is left to park.
    assertEquals(f.archive.holdProvider(refusedClaim,charged,deadline),ProviderOutcome.Ended); f.archive.fail(refusedClaim,"model-timeout")
    assertEquals(row(first),(JobState.Queued,0,refusedClaim.fence+1,false,None))
    f.chooseIndexing("a",true)
    val kept=claim(f).get
    f.chooseIndexing("a",false)
    assertEquals(f.archive.holdTransient(kept,Some(stage),deadline),TransientOutcome.Ended)
    assertEquals(row(first),(JobState.Running,1,kept.fence,true,None),"a transient record writes nothing for a claim that is not admitted")
    // A newer head: the parked job is of an older revision and is never queued again.
    val head=f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1)).jobId
    f.archive.fail(kept,"model-timeout")
    assertEquals(row(first),(JobState.Failed,0,kept.fence+1,false,Some(Jobs.supersededRevision)))
    assertEquals(claim(f),None)
    f.chooseIndexing("a",true)
    assertEquals(claim(f).map(_.jobId),Some(head))
  }}
}
final class JobHoldsDummyTest extends JobHoldsContract(MemoryAdapter) {
  import java.time.{Clock,ZoneId,ZoneOffset}

  for (provider <- List(false,true)) {
    val kind=if(provider) "provider" else "transient"
    test(s"a $kind hold that expires after admission leaves the running job unchanged") {
      var beforeLeaseEnd=Option.empty[Deadline]
      var clockReads=0
      val clock=new Clock {
        def getZone(): ZoneId = ZoneOffset.UTC
        override def withZone(zone: ZoneId): Clock = Clock.fixed(MemoryStore.start,zone)
        def instant(): Instant = {
          beforeLeaseEnd.foreach { deadline =>
            clockReads+=1
            // Allow the lease check, then stop in the calculation of the hold end until the try has expired.
            if(clockReads==2) while(deadline.hasTimeLeft()) java.util.concurrent.locks.LockSupport.parkNanos(deadline.timeLeft.toNanos)
          }
          MemoryStore.start
        }
      }
      val config=Fixtures.config(); val catalog=IndexProfileCatalog.current(config)
      val archive=new DummyArchive(config,catalog,clock,SpaceForm.registered(config))
      val receipt=archive.ingest("a",Fixtures.snapshot())
      val claim=archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).get
      val before=archive.queueRow(receipt.jobId)
      val deadline=Deadline.now+250.millis
      beforeLeaseEnd=Some(deadline)
      val failure=intercept[StorageFailure] {
        if(provider) archive.holdProvider(claim,ProviderFailure("model-http",IndexingStage.Annotation,ProviderFailureClass.Refunded,Some(1)),deadline)
        else archive.holdTransient(claim,Some(IndexingStage.Annotation),deadline)
      }
      assertEquals(failure.failureClass,StorageFailureClass.DeadlineExceeded)
      assertEquals(clockReads,2)
      assert(deadline.isOverdue())
      assertEquals(archive.queueRow(receipt.jobId),before)
    }
  }

  test("a failed claim take restores the head job but keeps the earlier supersession") {
    final class ClockFailed extends RuntimeException
    val reading=new StoreClock(MemoryStore.start)
    var untilFailure=Option.empty[Int]
    val clock=new Clock {
      def getZone(): ZoneId = ZoneOffset.UTC
      override def withZone(zone: ZoneId): Clock = reading.withZone(zone)
      def instant(): Instant = {
        if(untilFailure.contains(0)) throw new ClockFailed
        untilFailure=untilFailure.map(_-1)
        reading.instant()
      }
    }
    val config=Fixtures.config(); val catalog=IndexProfileCatalog.current(config)
    val archive=new DummyArchive(config,catalog,clock,SpaceForm.registered(config))
    val original=Fixtures.snapshot()
    val old=archive.ingest("a",original)
    val taken=archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(taken.jobId,old.jobId)
    val head=archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    val before=archive.queueRow(head.jobId)
    assertEquals(archive.queueRow(old.jobId).state,JobState.Running)
    reading.advance(301.seconds)
    // The selection's clock read succeeds; the lease's read in the second unit throws.
    untilFailure=Some(1)
    intercept[ClockFailed](archive.claim(Set(config.profile),ClaimScope.Owner("a"),300))
    untilFailure=None
    assertEquals(archive.queueRow(old.jobId).error,Some(Jobs.supersededRevision))
    assertEquals(archive.queueRow(head.jobId),before)
  }
}
final class JobHoldsPostgresTest extends JobHoldsContract(PostgresAdapter)
final class JobHoldsClickHouseTest extends JobHoldsContract(chronicle.storage.clickhouse.ClickHouseAdapter)
