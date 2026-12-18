package chronicle

import chronicle.api.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Instant
import java.util.UUID
import java.util.concurrent.{ConcurrentLinkedQueue,CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger,AtomicReference}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The origin of a storage failure that a case raises in its store's place: what no backend reported. */
final class StoreOutage(what: String) extends RuntimeException(what)

/** The worker's record of a transient storage failure (restart-robustness spec §4), on both stores: which failures of an
  * attempt hold its job instead of charging it, the tries of the record (which errors are tried again, each try's
  * deadline, when the worker gives up or is cancelled and the job keeps its lease), what the worker reports of the
  * record's answer, in one line, and what it leaves in the store. A case's failure comes from a wrapper around the store's
  * archive (a StorageFailure the case builds: the class decides, the state and the origin are the case's own, so the lines
  * name it alike on both stores) or from the store itself (ContractStore.failing: the lines name it as FaultNames says).
  * Time is the store's for leases and holds (ContractStore.now, advance) and this process's for the worker's own view of
  * its lease and for its tries (Worker.Leases, Worker.FailureBackoff: real time, short where a case waits for them). What
  * the records decide and what a hold guarantees at the archive's port, without a worker, is JobHoldsContract's; how
  * PostgreSQL makes such failures and what a publication keeps of them is TransientPublicationTest's. */
abstract class TransientRecordContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** The parts every case here needs: it drives a worker, whose job is claimed and published. */
  private val worked=List(StorePart.Content,StorePart.Jobs,StorePart.Publications)
  private final class Annotator extends ScriptedAnnotator {
    val calls=new AtomicInteger(0)
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
      IO(calls.incrementAndGet()).as(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),window.terminal,previous.nonEmpty,"synthetic goal",Nil))))
  }
  private val embedder=new Embedder {
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
  }
  /** The interval of a record's tries, and a lane's pause after a record, where a case gives no other. */
  private val backoff=Worker.FailureBackoff(50.millis)
  private def lane(archive: SessionArchive,config: Config,logger: logstage.IzLogger,leases: Worker.Leases,annotator: ProblemPassageAnnotator=new Annotator,pause: Worker.FailureBackoff=backoff): Worker =
    WorkerFixture(archive,annotator,embedder,config,IndexProfileCatalog.current(config),ModelAdmission.make(config.indexing).unsafeRunSync(),logger,pause,ModelFixtures.snapshots,leases)
  protected def withStore(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  /** The lease of a worker with the production leases, the store's as well as the one it tracks. */
  private val lease=Worker.Leases.production.lease
  private val limit=Jobs.transientBackoff.limit
  private def delay(count: Int): FiniteDuration = Jobs.transientBackoff.delay(count)
  /** A storage failure that a case's wrapper raises in its store's place: of `failureClass`, with the case's own state. */
  private def outage(failureClass: StorageFailureClass,state: Option[String]): StorageFailure = StorageFailure(failureClass,state,new StoreOutage(s"synthetic $failureClass"))
  /** The store cannot be reached, and the connection to it was lost: one class, told apart by their states. */
  private val unavailable=outage(StorageFailureClass.Unavailable,Some("unreachable"))
  private val connectionLost=outage(StorageFailureClass.Unavailable,Some("connection-lost"))
  /** How the worker's lines name a failure a case built: as they name one its store raised (FaultNames). */
  private def names(failure: StorageFailure): FaultNames = FaultNames(failure.origin.getClass.getName,failure.state)
  /** A failure as a line of its transient record names it: the backend's code (without one: `none`) and the simple class
    * of what the backend reported. The other lines carry FaultNames.pattern. */
  private def named(names: FaultNames): String = s"sqlState=${names.state.getOrElse("none")} class=${names.exceptionClass.drop(names.exceptionClass.lastIndexOf('.')+1)}"
  private def named(failure: StorageFailure): String = named(names(failure))
  private def jobLines(log: WorkerLog): List[String] = log.lines.filter(_.startsWith("job "))
  private def claim(f: ContractStore): Option[Claim] = f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300)
  /** `end` is `interval` after the store's clock at the record, which was read `before` and `after` it. */
  private def assertEnds(end: Instant,before: Instant,after: Instant,interval: FiniteDuration)(using munit.Location): Unit =
    assert(!end.isBefore(before.plusNanos(interval.toNanos)) && !end.isAfter(after.plusNanos(interval.toNanos)),s"a hold of $interval recorded between $before and $after ends $end")
  /** The owner's job after `count` transient failures in a row of attempts that committed nothing, each hold's end passed:
    * recorded at the port, as no worker of the case saw them. */
  private def failTransiently(f: ContractStore,count: Int)(using munit.Location): Unit = (1 to count).foreach { n =>
    f.archive.holdTransient(claim(f).getOrElse(fail(s"no claim for failure $n")),None,Deadline.now+30.seconds) match {
      case TransientOutcome.Held(`n`,_) => f.advance(delay(n))
      case other => fail(s"failure $n was not held: $other")
    }
  }

  // The answer's write: the checkpoint with annotation continuations off, acceptAnnotation with them on (ANNOT2).
  List(false,true).foreach { on => this.on(worked*)(s"record: refused while the store is unavailable, tried again until it is taken before the lease end: held once, attempts unchanged, no model call repeated (annotationContinuations=$on)") { withStore { f =>
    val config=ModelFixtures.continuations(f.config,on)
    val log=new WorkerLog; val annotator=new Annotator
    val tries=new AtomicInteger(0); val answerLost=new AtomicBoolean(true)
    val wrapper=new ForwardingArchive(f.archive) {
      // The model's answer is written while the store goes away.
      override def checkpoint(c: Claim,key: CheckpointKey,value: io.circe.Json): Unit =
        if(!on && key.stage==IndexingStage.Annotation && answerLost.getAndSet(false)) throw connectionLost else super.checkpoint(c,key,value)
      override def acceptAnnotation(c: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: io.circe.Json): Unit =
        if(on && answerLost.getAndSet(false)) throw connectionLost else super.acceptAnnotation(c,key,attempt,continuations,value)
      // Refused twice; the third try takes effect but its caller is told that it failed; the fourth finds it recorded.
      override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = tries.incrementAndGet() match {
        case 1 | 2 => throw unavailable
        case 3 => super.holdTransient(c,stage,deadline); throw connectionLost
        case _ => super.holdTransient(c,stage,deadline)
      }
    }
    val receipt=f.archive.ingest("a",Fixtures.snapshot())
    assert(lane(wrapper,config,log.logger,Worker.Leases.production,annotator).once.unsafeRunSync())
    val held=f.job(receipt.jobId)
    assertEquals(held.copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,1,None))
    assertEquals((tries.get,annotator.calls.get),(4,1))
    assertEquals(jobLines(log),List(s"job held jobId=${receipt.jobId} code=database-transient ${named(connectionLost)} stage=none consecutive=1 nextAttemptAt=${held.until.get}"))
  }}}

  on(worked*)("record: a claim taken over between tries writes nothing") { withStore { f =>
    val log=new WorkerLog; val tries=new AtomicInteger(0)
    val wrapper=new ForwardingArchive(f.archive) {
      override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
      override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
      override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
      override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = {
        if(tries.incrementAndGet()==1) {
          // Meanwhile the lease ended and another lane claimed the job.
          f.advance(lease+1.second)
          // Not munit's assert: the test thread holds its lock while the lane runs.
          require(f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300).nonEmpty,"the other lane's claim")
          throw unavailable
        }
        super.holdTransient(c,stage,deadline)
      }
    }
    val receipt=f.archive.ingest("a",Fixtures.snapshot())
    assert(lane(wrapper,f.config,log.logger,Worker.Leases.production).once.unsafeRunSync())
    val taken=f.job(receipt.jobId)
    assertEquals(taken.copy(until=None),JobRecord(JobState.Running,2,None,None,0,None))
    assert(taken.until.exists(_.isAfter(f.now.plusSeconds(290))),taken.toString)
    assertEquals(tries.get,2)
    assertEquals(jobLines(log),List(s"job not held jobId=${receipt.jobId} code=database-transient ${named(unavailable)} stage=none: the claim ended"))
  }}

  on(worked*)("record: a store back at least the skew margin plus a try's bound before the lease end is held; one back inside the last margin is charged as today, through reclaim") {
    withStore { f =>
      // A lease of 3 s tracked less 1 s, tries bounded at 1 s: the store must be back 2 s before the lease end.
      val leases=Worker.Leases(3.seconds,30.seconds,1.second,1.second,Worker.Leases.production.minimumTry)
      def attempt(owner: String,backAfter: FiniteDuration): (UUID,List[Deadline],Deadline,Deadline,WorkerLog) = {
        val log=new WorkerLog
        val tries=new ConcurrentLinkedQueue[Deadline]; val claimed=new AtomicReference[Deadline]
        val wrapper=new ForwardingArchive(f.archive) {
          override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = { claimed.compareAndSet(null,Deadline.now); super.claim(profiles,scope,lease,large) }
          override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
          override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
          override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
          override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = {
            tries.add(Deadline.now)
            if(Deadline.now<claimed.get+backAfter) throw unavailable else super.holdTransient(c,stage,deadline)
          }
        }
        val receipt=f.archive.ingest(owner,Fixtures.snapshot())
        val started=Deadline.now
        assert(lane(wrapper,f.config,log.logger,leases).once.unsafeRunSync())
        (receipt.jobId,tries.asScala.toList,claimed.get,started,log)
      }
      // Back 0.7 s after the claim, 2.3 s before the lease end: held, not charged.
      val (held,_,_,_,heldLog)=attempt("a",700.millis)
      assertEquals(f.job(held).copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,1,None))
      assert(heldLog.lines.exists(_.startsWith(s"job held jobId=$held ")),heldLog.lines.mkString("\n"))
      // Back 2.5 s after the claim, inside the last 0.5 s: no try after the tracked end (2 s) nor with less than minimumTry left
      // to it (R-a2 M1), the job keeps its lease.
      val (charged,tries,claimed,started,log)=attempt("b",2500.millis)
      val ended=Deadline.now; val trackedEnd=claimed+leases.lease-leases.skewMargin
      assert(tries.size>=2 && tries.forall(_<trackedEnd),tries.map(trackedEnd-_).toString)
      assert(ended-started>=leases.lease-leases.skewMargin-leases.minimumTry,s"gave up ${leases.lease-leases.skewMargin-(ended-started)} before the tracked lease end")
      assert(log.lines.exists(_.startsWith(s"job failure not recorded jobId=$charged failureCode=database-transient")),log.lines.mkString("\n"))
      assertEquals(f.job(charged).copy(until=None),JobRecord(JobState.Running,1,None,None,0,None))
      f.advance(leases.lease+1.second)
      assert(f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("b"),300).nonEmpty)
      assertEquals(f.job(charged).attempts,2)
    }
    assertEquals((Worker.Leases.production,Worker.FailureBackoff.production.delay),(Worker.Leases(300.seconds,30.seconds,5.seconds,4500.millis,100.millis),2.seconds))
  }

  on(worked++List(StorePart.Accounts)*)("a transient failure of the publication holds the job with back-off, visibly in the worker's line; each further one of an attempt that commits nothing new counts on, until the consecutive limit fails the job; the owner's retry starts again and the job completes") { withStore { f =>
    val timedOut=outage(StorageFailureClass.DeadlineExceeded,Some("time-limit"))
    val log=new WorkerLog; val annotator=new Annotator; val refusing=new AtomicBoolean(true)
    val wrapper=new ForwardingArchive(f.archive) {
      // The store ends the publication at its time limit, before it keeps anything of it.
      override def publishProblems(c: Claim,p: ProblemRows): Boolean = if(refusing.get) throw timedOut else super.publishProblems(c,p)
    }
    val worker=lane(wrapper,f.config,log.logger,Worker.Leases.production,annotator)
    val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
    def held(n: Int): JobRecord = JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(IndexingStage.Publication),n,None)
    val before=f.now; assert(worker.once.unsafeRunSync()); val after=f.now
    val first=f.job(id)
    assertEquals(first.copy(until=None),held(1)); assertEnds(first.until.get,before,after,delay(1))
    assertEquals(claim(f),None,"a claim refuses a held job"); assert(!worker.once.unsafeRunSync(),"the worker's claim too")
    // Its time come, a claim takes it again; its answers are accepted already, so each attempt adds to the count.
    val ends=first.until.get::(2 until limit).toList.map { n =>
      f.advance(delay(n-1)); assert(worker.once.unsafeRunSync())
      val again=f.job(id); assertEquals(again.copy(until=None),held(n)); again.until.get
    }
    assertEquals(jobLines(log),ends.zipWithIndex.map((end,i) => s"job held jobId=$id code=database-transient ${named(timedOut)} stage=Publication consecutive=${i+1} nextAttemptAt=$end"))
    // At the consecutive limit it fails.
    f.advance(delay(limit-1)); assert(worker.once.unsafeRunSync())
    assertEquals(f.job(id),JobRecord(JobState.Failed,0,Some(Jobs.transientCode),Some(IndexingStage.Publication),limit,None))
    assertEquals(jobLines(log).drop(ends.size),List(s"job failed jobId=$id code=database-transient ${named(timedOut)} stage=Publication consecutive=$limit nextAttemptAt=none"))
    assert(!worker.once.unsafeRunSync(),"a failed job is not claimed")
    f.retry(id)
    assertEquals(f.job(id),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(IndexingStage.Publication),0,None))
    refusing.set(false)
    assert(worker.once.unsafeRunSync())
    assertEquals((f.job(id).state,annotator.calls.get),(JobState.Complete,1))
  }}

  on(worked*)("the count of consecutive failures is 1 again, not 2, when the attempt committed its model answers before the publication failed; the next attempt, which commits nothing new, counts 2") { withStore { f =>
    val leftover=outage(StorageFailureClass.LeftoverStaging,Some("leftover"))
    val log=new WorkerLog; val annotator=new Annotator
    val wrapper=new ForwardingArchive(f.archive) {
      // The publication meets an earlier attempt of its job still writing in the store.
      override def publishProblems(c: Claim,p: ProblemRows): Boolean = throw leftover
    }
    val worker=lane(wrapper,f.config,log.logger,Worker.Leases.production,annotator)
    val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
    // The failure of an earlier attempt, which had committed nothing.
    failTransiently(f,1)
    assert(worker.once.unsafeRunSync())
    val first=f.job(id); assertEquals(first.copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(IndexingStage.Publication),1,None))
    f.advance(delay(1)); assert(worker.once.unsafeRunSync())
    val second=f.job(id); assertEquals(second.copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(IndexingStage.Publication),2,None))
    assertEquals(jobLines(log),List(1->first,2->second).map((n,job) => s"job held jobId=$id code=database-transient ${named(leftover)} stage=Publication consecutive=$n nextAttemptAt=${job.until.get}"))
    assertEquals(annotator.calls.get,1)
  }}

  on(worked*)("a failure of the publication that is not transient (a fault of the store, a lock wait that ran out) is charged and recorded as any failure, and ends a run of transient failures") { withStore { f =>
    val charged=List(outage(StorageFailureClass.Fault,Some("refused")),outage(StorageFailureClass.LockTimeout,Some("lock-wait")))
    val log=new WorkerLog; val failures=new ConcurrentLinkedQueue[StorageFailure](charged.asJava)
    val wrapper=new ForwardingArchive(f.archive) {
      override def publishProblems(c: Claim,p: ProblemRows): Boolean = Option(failures.poll()) match { case Some(failure) => throw failure; case None => super.publishProblems(c,p) }
    }
    val worker=lane(wrapper,f.config,log.logger,Worker.Leases.production)
    val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
    failTransiently(f,4); assertEquals(f.job(id).copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,4,None))
    (1 to charged.size).foreach { attempts =>
      assert(worker.once.unsafeRunSync())
      assertEquals(f.job(id),JobRecord(JobState.Queued,attempts,Some("worker-fault"),Some(IndexingStage.Publication),0,None))
    }
    val lines=jobLines(log); assertEquals(lines.size,charged.size)
    charged.zip(lines).foreach { (failure,line) => assert(line.matches(s"job failed jobId=$id code=worker-fault ${names(failure).pattern} origin=\\S+ reason=unknown httpStatus=unavailable"),line) }
    assert(worker.once.unsafeRunSync())
    assertEquals(f.job(id).state,JobState.Complete)
  }}

  on(worked*)("a storage failure without a backend state is transient by its class: the failure and a refused record try, then a hold and one refund; its line says sqlState=none") { withStore { f =>
    val stateless=outage(StorageFailureClass.Unavailable,None)
    val log=new WorkerLog; val tries=new AtomicInteger(0)
    val wrapper=new ForwardingArchive(f.archive) {
      override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw stateless
      override def publishedContent(c: Claim): Option[PublishedContent] = throw stateless
      override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw stateless
      override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome =
        if(tries.incrementAndGet()==1) throw stateless else super.holdTransient(c,stage,deadline)
    }
    val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
    assert(lane(wrapper,f.config,log.logger,Worker.Leases.production).once.unsafeRunSync())
    val held=f.job(id)
    assertEquals((held.state,held.attempts,held.error,held.consecutive,tries.get),(JobState.Queued,0,Some(Jobs.transientCode),1,2))
    assert(held.until.exists(_.isAfter(f.now)),held.toString)
    assertEquals(jobLines(log),List(s"job held jobId=$id code=database-transient sqlState=none class=StoreOutage stage=none consecutive=1 nextAttemptAt=${held.until.get}"))
  }}

  /** One attempt of the owner's job, after `previous` transient failures in a row, that fails transiently and whose
    * record's first try takes effect in the store although its caller is told that it failed (the store's own failure);
    * `second` runs before the second try. The worker's claim, the job as the store kept it when the second try began,
    * and the worker's lines. */
  private def lostReply(f: ContractStore,previous: Int,second: Claim => Unit): (Claim,JobRecord,List[String]) = {
    f.archive.ingest("a",Fixtures.snapshot()); failTransiently(f,previous)
    f.failing(StoreFault(StoreOperation.HoldTransient,StorageFailureClass.Unavailable,FaultEffect.Lost,1))
    val log=new WorkerLog; val tries=new AtomicInteger(0); val claimed=new AtomicReference[Claim]; val left=new AtomicReference[JobRecord]
    val wrapper=new ForwardingArchive(f.opened()) {
      override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
      override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
      override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
      override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = {
        if(tries.incrementAndGet()==2) { claimed.set(c); second(c); left.set(f.job(c.jobId)) }
        super.holdTransient(c,stage,deadline)
      }
    }
    assert(lane(wrapper,f.config,log.logger,Worker.Leases.production).once.unsafeRunSync())
    assertEquals(tries.get,2)
    (claimed.get,left.get,jobLines(log))
  }
  on(worked*)("record: a try that took effect although its caller was told that it failed is read again under the fence: the hold is reported once and written once") { withStore { f =>
    // Store time passes between the tries: a record written again would end later.
    val (claim,left,lines)=lostReply(f,0,_ => f.advance(1.second))
    assertEquals(left.copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,1,None))
    assertEquals(f.job(claim.jobId),left)
    assertEquals(lines,List(s"job held jobId=${claim.jobId} code=database-transient ${named(unavailable)} stage=none consecutive=1 nextAttemptAt=${left.until.get}"))
  }}
  on(worked*)("record: the terminal record that took effect although its caller was told that it failed is read again under the fence: the job is reported failed at the limit once and written once") { withStore { f =>
    val (claim,left,lines)=lostReply(f,limit-1,_ => ())
    assertEquals(left,JobRecord(JobState.Failed,0,Some(Jobs.transientCode),None,limit,None))
    assertEquals(f.job(claim.jobId),left)
    assertEquals(lines,List(s"job failed jobId=${claim.jobId} code=database-transient ${named(unavailable)} stage=none consecutive=$limit nextAttemptAt=none"))
  }}
  on(worked*)("record: a try that took effect although its caller was told that it failed, whose hold ended and whose job another claim took before the next try, is reported ended, and that claim's job is untouched") { withStore { f =>
    val other=new AtomicReference[Option[Claim]](None)
    // Before the second try the hold becomes claimable and another claim takes the job.
    val (claim,left,lines)=lostReply(f,0,_ => { f.advance(delay(1)); other.set(f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300)) })
    assertEquals(other.get.map(taken => (taken.jobId,taken.fence)),Some((claim.jobId,claim.fence+1)),"a claim moves the fence")
    assertEquals(left.copy(until=None),JobRecord(JobState.Running,1,Some(Jobs.transientCode),None,1,None))
    assertEquals(f.job(claim.jobId),left)
    assertEquals(lines,List(s"job not held jobId=${claim.jobId} code=database-transient ${named(unavailable)} stage=none: the claim ended"))
  }}
  on(worked*)("record: a try cut at its deadline may have taken effect, its outcome unknown: it is tried again, and the record it left is reported once and not written again") { withStore { f =>
    val cut=outage(StorageFailureClass.OutcomeUnknown,None)
    val log=new WorkerLog; val tries=new AtomicInteger(0); val left=new AtomicReference[JobRecord]
    val wrapper=new ForwardingArchive(f.archive) {
      override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
      override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
      override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
      override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = tries.incrementAndGet() match {
        case 1 => super.holdTransient(c,stage,deadline); throw cut
        case _ => f.advance(1.second); left.set(f.job(c.jobId)); super.holdTransient(c,stage,deadline)
      }
    }
    val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
    assert(lane(wrapper,f.config,log.logger,Worker.Leases.production).once.unsafeRunSync())
    assertEquals(tries.get,2)
    assertEquals(left.get.copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,1,None))
    assertEquals(f.job(id),left.get)
    assertEquals(jobLines(log),List(s"job held jobId=$id code=database-transient ${named(unavailable)} stage=none consecutive=1 nextAttemptAt=${left.get.until.get}"))
  }}

  on(worked*)("record: each try's deadline is min(its start + recordTry, the tracked lease end), no try starts with less than minimumTry left, then the failure is not recorded and the job keeps its lease") { withStore { f =>
    val leases=Worker.Leases(2.seconds,30.seconds,Duration.Zero,1.second,Worker.Leases.production.minimumTry)
    // Tries this far apart: after five of them a sixth would start with a little less than minimumTry of the lease left.
    val pause=Worker.FailureBackoff((leases.lease-leases.minimumTry+5.millis)/5)
    val log=new WorkerLog; val tries=new ConcurrentLinkedQueue[(Deadline,Deadline)]; val claimed=new AtomicReference[Deadline]
    val wrapper=new ForwardingArchive(f.archive) {
      override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = { claimed.compareAndSet(null,Deadline.now); super.claim(profiles,scope,lease,large) }
      override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
      override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
      override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
      // The store takes no record: every try is refused at once.
      override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = { tries.add((Deadline.now,deadline)); throw connectionLost }
    }
    val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
    val started=Deadline.now
    assert(lane(wrapper,f.config,log.logger,leases,pause=pause).once.unsafeRunSync())
    // The tracked end T lies between the lane's start and the claim's call (each + the lease, skew 0).
    val (lower,upper)=(started+leases.lease,claimed.get+leases.lease)
    val lines=jobLines(log); assertEquals(lines.size,1,lines.mkString("\n"))
    assert(lines.head.matches(s"job failure not recorded jobId=$id failureCode=database-transient code=worker-fault ${names(connectionLost).pattern} origin=\\S+"),lines.head)
    val recorded=tries.asScala.toList
    assert(recorded.size>=2 && recorded.size<=5,recorded.toString)
    // A try starts between the earliest time it may (the lane's start, then a pause after the try before it began) and
    // its arrival here: its deadline is recordTry after its start, or the tracked end where that comes first.
    recorded.zip(started::recorded.map(_._1+pause.delay)).foreach { case ((entry,deadline),earliest) =>
      val least=if(earliest+leases.recordTry<lower) earliest+leases.recordTry else lower
      assert(deadline>=least && deadline<=entry+leases.recordTry && deadline<=upper && deadline-entry>=leases.minimumTry && entry<upper,(entry,deadline,earliest,lower,upper).toString)
    }
    assert(Deadline.now>=lower-leases.minimumTry,s"gave up ${lower-Deadline.now} before the tracked end")
    assertEquals(f.job(id).copy(until=None),JobRecord(JobState.Running,1,None,None,0,None))
  }}

  // A cancelled lane: while a try of its record is in flight, and in the back-off after a refused one.
  List(true,false).foreach { inFlight =>
    on(worked*)(s"record: a lane cancelled ${if(inFlight) "while a try is in flight" else "between two tries"} starts no other try and refunds nothing: the job keeps its lease") { withStore { f =>
      // The production back-off between tries, in which the cancellation reaches the lane; a lease that leaves time for a second try.
      val leases=Worker.Leases(3.seconds,30.seconds,Duration.Zero,1.second,Worker.Leases.production.minimumTry)
      val log=new WorkerLog; val entered=new CountDownLatch(1); val release=new CountDownLatch(1); val tries=new AtomicInteger(0)
      val wrapper=new ForwardingArchive(f.archive) {
        override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
        override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
        override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
        // A try is refused by a failure after which a record is tried again; the one in flight once the cancellation is asked for.
        override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = { tries.incrementAndGet(); entered.countDown(); if(inFlight) release.await(); throw unavailable }
      }
      val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
      val running=lane(wrapper,f.config,log.logger,leases,pause=Worker.FailureBackoff.production).once.start.unsafeRunSync()
      try {
        assert(entered.await(30,TimeUnit.SECONDS),"the record's try")
        val cancelled=running.cancel.unsafeToFuture()
        release.countDown()
        scala.concurrent.Await.result(cancelled,30.seconds)
        assert(running.join.unsafeRunSync().isCanceled)
        assertEquals((tries.get,jobLines(log)),(1,Nil))
        assertEquals(f.job(id).copy(until=None),JobRecord(JobState.Running,1,None,None,0,None))
      } finally { release.countDown(); running.cancel.unsafeRunSync() }
    }}
  }

  List(0,limit-1).foreach { previous =>
    on(worked*)(s"record: after the lease's end on the store's clock the record changes nothing, where it would have ${if(previous==0) "held the job" else "failed it at the limit"} (count $previous), and the worker reports that the claim ended") { withStore { f =>
      val id=f.archive.ingest("a",Fixtures.snapshot()).jobId; failTransiently(f,previous)
      val log=new WorkerLog; val tries=new AtomicInteger(0); val ended=new AtomicReference[JobRecord]
      val wrapper=new ForwardingArchive(f.archive) {
        override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
        override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
        override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
        override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = {
          // The store's clock passes the lease's end while the worker, by its own, has most of the lease left.
          if(tries.incrementAndGet()==1) { f.advance(lease+1.second); ended.set(f.job(c.jobId)) }
          super.holdTransient(c,stage,deadline)
        }
      }
      assert(lane(wrapper,f.config,log.logger,Worker.Leases.production).once.unsafeRunSync())
      assertEquals(tries.get,1)
      assertEquals(ended.get.copy(until=None),JobRecord(JobState.Running,1,Option.when(previous>0)(Jobs.transientCode),None,previous,None))
      assert(ended.get.until.exists(_.isBefore(f.now)),ended.get.toString)
      assertEquals(f.job(id),ended.get)
      assertEquals(jobLines(log),List(s"job not held jobId=$id code=database-transient ${named(unavailable)} stage=none: the claim ended"))
    }}
  }

  // The classes with which a store ends a record's statement and after which the worker tries the record again.
  List(StorageFailureClass.Unavailable,StorageFailureClass.Overloaded,StorageFailureClass.DeadlineExceeded,StorageFailureClass.LockTimeout).foreach { failureClass =>
    on(worked*)(s"record: a try the store refuses with $failureClass is tried again, and the next is taken: held once, one refund") { withStore { f =>
      val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
      f.failing(StoreFault(StoreOperation.HoldTransient,failureClass,FaultEffect.Refused,1))
      val log=new WorkerLog; val refusals=new ConcurrentLinkedQueue[Option[StorageFailureClass]]
      val wrapper=new ForwardingArchive(f.opened()) {
        override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
        override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
        override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
        override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome =
          try { val outcome=super.holdTransient(c,stage,deadline); refusals.add(None); outcome } catch { case error: Throwable => refusals.add(StorageFailure.classOf(error)); throw error }
      }
      assert(lane(wrapper,f.config,log.logger,Worker.Leases.production).once.unsafeRunSync())
      assertEquals(refusals.asScala.toList,List(Some(failureClass),None))
      val held=f.job(id)
      assertEquals(held.copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,1,None))
      assertEquals(jobLines(log),List(s"job held jobId=$id code=database-transient ${named(unavailable)} stage=none consecutive=1 nextAttemptAt=${held.until.get}"))
    }}
  }
  on(worked*)("record: an error of a class that is not tried again, the store's own fault, ends the record at once: one try, one line, and the job keeps its lease") { withStore { f =>
    val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
    val refused=f.failing(StoreFault(StoreOperation.HoldTransient,StorageFailureClass.Fault,FaultEffect.Refused,1))
    val log=new WorkerLog; val tries=new AtomicInteger(0)
    val wrapper=new ForwardingArchive(f.opened()) {
      override def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork] = throw unavailable
      override def publishedContent(c: Claim): Option[PublishedContent] = throw unavailable
      override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = throw unavailable
      override def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome = { tries.incrementAndGet(); super.holdTransient(c,stage,deadline) }
    }
    assert(lane(wrapper,f.config,log.logger,Worker.Leases.production).once.unsafeRunSync())
    assertEquals(tries.get,1)
    val lines=jobLines(log); assertEquals(lines.size,1,lines.mkString("\n"))
    assert(lines.head.matches(s"job failure not recorded jobId=$id failureCode=database-transient code=worker-fault ${refused.pattern} origin=\\S+"),lines.head)
    val kept=f.job(id)
    assertEquals(kept.copy(until=None),JobRecord(JobState.Running,1,None,None,0,None))
    assert(kept.until.exists(_.isAfter(f.now.plusSeconds(290))),kept.toString)
  }}

  // The transient classes with which a store ends a statement of an attempt (the others charge it: ContextWorkerRecoveryContract).
  List(StorageFailureClass.Unavailable,StorageFailureClass.Overloaded,StorageFailureClass.DeadlineExceeded).foreach { failureClass =>
    on(worked*)(s"an attempt that the store itself fails with $failureClass, its reservation refused, is held and not charged: the line names the store's failure, and the next attempt completes") { withStore { f =>
      val id=f.archive.ingest("a",Fixtures.snapshot()).jobId
      val refused=f.failing(StoreFault(StoreOperation.ReserveAnnotation,failureClass,FaultEffect.Refused,1))
      val log=new WorkerLog; val annotator=new Annotator
      val worker=lane(f.opened(),f.config,log.logger,Worker.Leases.production,annotator)
      assert(worker.once.unsafeRunSync())
      val held=f.job(id)
      assertEquals(held.copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(IndexingStage.Annotation),1,None))
      assertEquals((annotator.calls.get,f.evidence(id)),(0,WorkerEvidence(0,0,0)),"no call without its authorization, and the refused reservation left nothing")
      assertEquals(jobLines(log),List(s"job held jobId=$id code=database-transient ${named(refused)} stage=Annotation consecutive=1 nextAttemptAt=${held.until.get}"))
      f.advance(delay(1)); assert(worker.once.unsafeRunSync())
      assertEquals((f.job(id).state,f.job(id).attempts,annotator.calls.get),(JobState.Complete,1,1))
    }}
  }
}
final class TransientRecordDummyTest extends TransientRecordContract(MemoryAdapter)
final class TransientRecordPostgresTest extends TransientRecordContract(PostgresAdapter) {
  /** What the cases that came from TransientPublicationTest read of their jobs beside ContractStore.job: none names a
    * search-row range (`transient_range`, PostgreSQL's own), as no failure of this contract stops a publication statement. */
  override protected def withStore(run: ContractStore => Unit): Unit = PostgresAdapter.database(Fixtures.config()) { store =>
    run(store)
    assertEquals(store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_jobs WHERE transient_range IS NOT NULL")(_.getInt(1))),Some(0),"a job names a search-row range")
  }
}
final class TransientRecordClickHouseTest extends TransientRecordContract(chronicle.storage.clickhouse.ClickHouseAdapter)
