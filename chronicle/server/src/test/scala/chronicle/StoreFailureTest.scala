package chronicle

import chronicle.api.*
import cats.effect.{Deferred,IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.storage.{StorageFailure as CommonFailure,StorageFailureClass as CommonClass}
import scala.concurrent.duration.*

/** What the callers of the storage ports do when the store itself fails a unit with a class that only a second store
  * raises ([[StorageFailureClass]]: another writer committed first; the unit changes too much; and a unit that ran too
  * long, which is the class of PostgreSQL's own time bound), on both stores: the worker at each stage of a claimed job
  * (the claim, the lease's renewal, progress, the checkpoints, the publication, the failure records and holds), a
  * maintenance pass, and a start. Neither store of today raises the two new classes by itself, so the failure comes
  * from a store that fails where a case says, under which the store's real archive works ([[FailingArchive]] and its
  * like, [[ArmedFailures]]): refused, nothing of the unit exists, as each of these classes guarantees; an unknown
  * outcome also after the unit took effect, which that class allows. A failure is raised in both forms a store may
  * give it ([[RaisedAs]]). What the routes answer is StoreFailureHttpTest's. */
abstract class StoreFailureContract(adapter: StoreAdapter) extends munit.FunSuite {
  import PortOperation.*
  override val munitTimeout=adapter.caseBound(2.minutes)
  private def withStore(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). A case of a start
    * alone needs none. */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** Answers its n-th call (from 1) after `answer(n)`: one Problem part from the request's first fragment to its end,
    * or to the boundary of fragment `stop(n)`, where a stopped answer covers a prefix of its request that annotation
    * continuations keep. `fits`: whether the rest of a window after a kept prefix may be asked (tailRequestFits). */
  private final class Annotator(answer: Int => IO[Unit]=_ => IO.unit,stop: Int => Option[Int]=_ => None,fits: Boolean=true) extends ScriptedAnnotator {
  val calls=new AtomicInteger(0)
  def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
    IO(calls.incrementAndGet()).flatMap(call => answer(call).as(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),stop(call).fold(window.terminal)(ProblemPassages.Point(_,0)),previous.nonEmpty,"synthetic goal",Nil)))))
  override def tailRequestFits(window: ProblemPassages.Window,covered: Int,previous: Option[ProblemPassages.Carry]): Boolean = fits
}
  /** Answers its n-th call (from 1) after `answer(n)`. */
  private final class Embeddings(answer: Int => IO[Unit]=_ => IO.unit) extends Embedder {
    val calls=new AtomicInteger(0)
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO(calls.incrementAndGet()).flatMap(answer).as(text.map(_ => List(1.0,0.0,0.0)))
  }
  /** A refused unit is made again at most three times in these cases, after a millisecond: the production bound is
    * asserted by its own case. */
  private val repeats=StoreUnits.Repeats(1.millisecond,3)
  private val backoff=Worker.FailureBackoff(20.millis)
  private final class Lane(val store: ContractStore,config: Config,leases: Worker.Leases=Worker.Leases.production,answer: Int => IO[Unit]=_ => IO.unit,pause: Worker.FailureBackoff=backoff,
    stop: Int => Option[Int]=_ => None,fits: Boolean=true,embedding: Int => IO[Unit]=_ => IO.unit) {
    val failing=new FailingArchive(store.opened()); val log=new WorkerLog; val annotator=new Annotator(answer,stop,fits); val embedder=new Embeddings(embedding)
    def failures: ArmedFailures = failing.failures
    val worker=WorkerFixture(failing,annotator,embedder,config,IndexProfileCatalog.current(config),ModelAdmission.make(config.indexing).unsafeRunSync(),log.logger,pause,ModelFixtures.snapshots,leases,Worker.CoolDown.production,repeats)
    def once(): Boolean = worker.once.unsafeRunSync()
    /** One claim of `lane` in the waiting order. */
    def onceIn(lane: ClaimLane): Boolean = worker.onceInLane(lane).unsafeRunSync()
    def lines(prefix: String): List[String] = log.lines.filter(_.startsWith(prefix))
    def calls: (Int,Int) = (annotator.calls.get,embedder.calls.get)
  }
  private def conflict(as: RaisedAs): () => Throwable = () => as.failure(StorageFailureClass.ConflictWithWriter)
  private def tooLarge(as: RaisedAs): () => Throwable = () => as.failure(StorageFailureClass.UnitTooLarge)
  private def complete: JobRecord = JobRecord(JobState.Complete,1,None,None,0,None)
  /** The name of a unit in the worker's line of its repeat: the port's operation. */
  private def unitName(operation: PortOperation): String = operation match {
    case CheckpointWrite => "checkpoint"
    case other => other.toString.head.toLower.toString+other.toString.tail
  }
  private def repeated(lane: Lane,job: UUID,operation: PortOperation): List[String] = operation match {
    case Claim => lane.lines("job claim repeated")
    case _ => lane.lines(s"job unit repeated jobId=$job ").filter(_.contains(s" unit=${unitName(operation)} "))
  }
  private def repeatLines(job: UUID,operation: PortOperation,count: Int): List[String => Boolean] = (1 to count).toList.map { n => (line: String) => operation match {
    case Claim => line==s"job claim repeated repeat=$n code=conflict-with-writer"
    case _ => line.matches(s"job unit repeated jobId=$job fence=\\d+ unit=${unitName(operation)} repeat=$n code=conflict-with-writer")
  }}
  private def assertRepeats(lane: Lane,job: UUID,operation: PortOperation,count: Int)(using munit.Location): Unit = {
    val lines=repeated(lane,job,operation)
    assert(lines.size==count && lines.zip(repeatLines(job,operation,count)).forall((line,expected) => expected(line)),s"$operation: $count repeats, each with its line: $lines")
  }

  // The units of an attempt that every job makes, in the order the attempt first makes them. A refused read of a
  // checkpoint fails the publication that asked for it, which is the unit the worker makes again.
  private val attemptUnits: List[(PortOperation,PortOperation)] =
    List(Claim,PublicationParent,Progress,PublishedContent,WindowDecision,ReserveAnnotation,CheckpointWrite,WindowWork,AuthorizeModelDispatch,PublishProblems,Retire).map(unit => unit -> unit):+(CheckpointRead -> PublishProblems)
  RaisedAs.values.foreach { as => on(StorePart.Content,StorePart.Jobs,StorePart.Publications)(s"a unit of a claimed job that the store refuses for another writer, once and twice, is made again within the attempt: the job completes in its one attempt, charged once, never held, and no model is called again; each repeat has its line (raised $as)") { withStore { f =>
    attemptUnits.foreach { (refused,madeAgain) => List(1,2).foreach { times =>
      val lane=new Lane(f,f.config)
      val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
      lane.failures.refuse(refused,conflict(as),times)
      assert(lane.once(),s"$refused: a job was claimed")
      assertEquals((f.job(job),lane.failures.pending,lane.calls),(complete,0,(1,1)),s"$refused refused $times times")
      assertRepeats(lane,job,madeAgain,times)
      assertEquals(lane.log.lines.filter(line => line.startsWith("job held") || line.startsWith("job failed") || line.startsWith("job claim failed") || line.startsWith("job failure not recorded") || line.startsWith("retirement left")),Nil,refused.toString)
    }}
  }}}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("with annotation continuations the units of a window's chain are made again alike: the read of its partial, its reservation and the acceptance of its answer, the model called once") { withStore { f =>
    val config=ModelFixtures.continuations(f.config)
    List(LoadPartial,ReserveAnnotation,AcceptAnnotation).foreach { refused =>
      val lane=new Lane(f,config)
      val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
      lane.failures.refuse(refused,conflict(RaisedAs.Common),2)
      assert(lane.once())
      assertEquals((f.job(job),lane.failures.pending,lane.calls),(complete,0,(1,1)),refused.toString)
      assertRepeats(lane,job,refused,2)
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a rejected answer's record that the store refuses for another writer is made again: the rejection is recorded once and the window asked again in the same attempt") { withStore { f =>
    val lane=new Lane(f,f.config,answer=call => if(call==1) IO.raiseError(DomainError("model-output","synthetic: an answer that does not validate")) else IO.unit)
    val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
    lane.failures.refuse(RejectAnnotation,conflict(RaisedAs.Classified),2)
    assert(lane.once())
    assertEquals((f.job(job),lane.failures.pending,lane.calls,f.evidence(job)),(complete,0,(2,1),WorkerEvidence(1,2,1)))
    assertRepeats(lane,job,RejectAnnotation,2)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("the renewal of the lease beside a step in progress, refused for another writer, is made again: the step is not cut and the attempt goes on") { withStore { f =>
    // A renewal every 20 ms; the model answers once the lease was renewed after two refusals.
    val leases=Worker.Leases.production.copy(renewal=20.millis)
    lazy val lane: Lane=new Lane(f,f.config,leases,answer=_ => IO.interruptible { while(lane.failures.pending>0 || lane.failures.asked(Renew)<3) Thread.sleep(2) })
    val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
    lane.failures.refuse(Renew,conflict(RaisedAs.Common),2)
    assert(lane.once())
    assertEquals((f.job(job),lane.calls),(complete,(1,1)))
    assertEquals(repeated(lane,job,Renew).take(2).zip(repeatLines(job,Renew,2)).map((line,expected) => expected(line)),List(true,true),repeated(lane,job,Renew).toString)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a unit that the store goes on refusing for another writer is made again a bounded number of times; then the attempt ends and the job is held with back-off, its attempt not charged, and the next attempt completes it") { withStore { f =>
    List[(PortOperation,Option[IndexingStage])](PublishedContent -> None,WindowDecision -> None,ReserveAnnotation -> Some(IndexingStage.Annotation),CheckpointWrite -> None,Progress -> None,PublishProblems -> Some(IndexingStage.Publication)).foreach { (refused,stage) =>
      val lane=new Lane(f,f.config)
      val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
      val before=lane.failures.asked(refused)
      lane.failures.refuse(refused,conflict(RaisedAs.Common),repeats.limit+1)
      assert(lane.once(),s"$refused: a job was claimed")
      val held=f.job(job)
      // One more execution than the bound of the repeats, and not one beyond.
      assertEquals((lane.failures.asked(refused)-before,lane.failures.pending),(repeats.limit+1,0),refused.toString)
      assertEquals(held.copy(until=None),JobRecord(JobState.Queued,0,Some(Jobs.transientCode),stage,1,None),refused.toString)
      assert(held.until.exists(_.isAfter(f.now)),s"$refused: a hold with an end: $held")
      assertRepeats(lane,job,refused,repeats.limit)
      val stageName=stage.fold("none")(_.toString)
      assertEquals(lane.lines("job held").map(_.replaceAll("class=\\S+","class=C")),List(s"job held jobId=$job code=database-transient sqlState=none class=C stage=$stageName consecutive=1 nextAttemptAt=${held.until.get} storageCode=conflict-with-writer"),refused.toString)
      assertEquals(lane.lines("job failed"),Nil,refused.toString)
      f.advance(Jobs.transientBackoff.delay(1))
      assert(lane.once(),s"$refused: the held job is claimed when its hold has ended")
      assertEquals(f.job(job).copy(error=None,consecutive=0),complete,refused.toString)
    }
  }}

  RaisedAs.values.foreach { as => on(StorePart.Content,StorePart.Jobs,StorePart.Publications)(s"a unit of a claimed job that the store refuses as too large is not made again: the attempt ends and is charged, as for a fault (raised $as)") { withStore { f =>
    List[(PortOperation,Option[IndexingStage])](ReserveAnnotation -> Some(IndexingStage.Annotation),CheckpointWrite -> None,PublishProblems -> Some(IndexingStage.Publication)).foreach { (refused,stage) =>
      val lane=new Lane(f,f.config)
      val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
      val before=lane.failures.asked(refused)
      lane.failures.refuse(refused,tooLarge(as),1)
      assert(lane.once(),s"$refused: a job was claimed")
      assertEquals(lane.failures.asked(refused)-before,1,s"$refused is made once")
      assertEquals(f.job(job),JobRecord(JobState.Queued,1,Some("worker-fault"),stage,0,None),refused.toString)
      assertEquals((lane.lines("job unit repeated"),lane.lines("job held")),(Nil,Nil),refused.toString)
      assert(lane.lines("job failed").exists(_.startsWith(s"job failed jobId=$job code=worker-fault ")),lane.log.lines.toString)
      // The job is queued again at once: the next attempt completes it, a second attempt charged.
      assert(lane.once())
      assertEquals(f.job(job).copy(error=None),complete.copy(attempts=2),refused.toString)
    }
  }}}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a unit that ran too long, raised by a second store in the common vocabulary, is the class of PostgreSQL's own time bound: not made again, the job held and not charged") { withStore { f =>
    val lane=new Lane(f,f.config)
    val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
    val before=lane.failures.asked(ReserveAnnotation)
    lane.failures.refuse(ReserveAnnotation,() => CommonFailure(CommonClass.UnitTooLong,None),1)
    assert(lane.once())
    assertEquals(StorageFailure.classOf(CommonFailure(CommonClass.UnitTooLong,None)),Some(StorageFailureClass.DeadlineExceeded))
    assertEquals((f.job(job).copy(until=None),lane.failures.asked(ReserveAnnotation)-before,lane.lines("job unit repeated")),
      (JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(IndexingStage.Annotation),1,None),1,Nil))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a unit of a claimed job whose outcome the store could not tell, after it took effect, is not made again in place: the attempt ends and is charged as before, and the next attempt finds what the unit wrote, no model called again") { withStore { f =>
    val lane=new Lane(f,f.config)
    val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
    val before=lane.failures.asked(CheckpointWrite)
    // The write of the window's accepted answer takes effect, and the worker is told that its outcome is unknown.
    lane.failures.lose(CheckpointWrite,() => CommonFailure(CommonClass.OutcomeUnknown,None))
    assert(lane.once())
    assertEquals((f.job(job),lane.failures.asked(CheckpointWrite)-before,lane.failures.pending,lane.calls,f.acceptedParts(job,IndexingStage.Annotation),lane.lines("job unit repeated")),
      (JobRecord(JobState.Queued,1,Some("worker-fault"),None,0,None),1,0,(1,0),1,Nil))
    assert(lane.once())
    assertEquals((f.job(job).copy(error=None),lane.calls),(complete.copy(attempts=2),(1,1)))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a hold's record whose outcome the store could not tell, after it took effect, is tried again after the back-off, and the try is answered with the record: the job is held once") { withStore { f =>
    val lane=new Lane(f,f.config)
    val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
    lane.failures.refuse(WindowDecision,() => StorageFailure(StorageFailureClass.Unavailable,None,new StoreRefusal(StorageFailureClass.Unavailable)),1)
    lane.failures.lose(HoldTransient,() => CommonFailure(CommonClass.OutcomeUnknown,None))
    assert(lane.once())
    val held=f.job(job)
    assertEquals((held.copy(until=None),lane.failures.asked(HoldTransient),lane.failures.pending,lane.lines("job unit repeated"),lane.lines("job failure not recorded")),
      (JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,1,None),2,0,Nil,Nil))
    assertEquals(lane.lines("job held").map(_.replaceAll("class=\\S+","class=C")),List(s"job held jobId=$job code=database-transient sqlState=none class=C stage=none consecutive=1 nextAttemptAt=${held.until.get}"))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a claim that the store goes on refusing for another writer is made again a bounded number of times and then fails as a claim fails: nothing is charged to any job, and the next claim takes the job") { withStore { f =>
    val lane=new Lane(f,f.config)
    val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
    lane.failures.refuse(Claim,conflict(RaisedAs.Common),repeats.limit+1)
    assert(!lane.once(),"no job was processed")
    assertEquals((lane.failures.asked(Claim),lane.failures.pending,f.job(job)),(repeats.limit+1,0,JobRecord(JobState.Queued,0,None,None,0,None)))
    assertRepeats(lane,job,Claim,repeats.limit)
    assert(lane.lines("job claim failed").size==1 && lane.lines("job claim failed").head.startsWith("job claim failed code=worker-fault "),lane.log.lines.toString)
    assert(lane.once())
    assertEquals(f.job(job),complete)
  }}

  on(StorePart.Content,StorePart.Jobs)("an idle claim changes nothing a port answers: the queue and the epochs are as before it (a store may make it a unit of work that only reads)") { withStore { f =>
    val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
    val claim=f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300).getOrElse(fail("a claim"))
    val before=(f.queue.rows,f.epochs.security(),f.epochs.indexing(),f.written(job))
    // Nothing is claimable: the one job is Running under a valid lease.
    assertEquals(f.archive.claim(f.archive.knownProfiles,ClaimScope.AllOwners,300),None)
    assertEquals(f.archive.claimInLane(f.archive.knownProfiles,ClaimScope.AllOwners,300,ClaimLane.of(0,1,1)),ClaimOutcome.Idle)
    assertEquals((f.queue.rows,f.epochs.security(),f.epochs.indexing(),f.written(job)),before)
    assert(f.archive.renew(claim,300),"the claim is still current")
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a failure record that the store refuses for another writer is made again and written once; one it goes on refusing is not recorded, and the job keeps its lease") { withStore { f =>
    // The second attempt is of an owner whom a claim asks first: the first one's job is queued again by its record.
    def failing(owner: String,refusals: Int): (Lane,UUID) = {
      val lane=new Lane(f,f.config,answer=_ => IO.raiseError(new IllegalStateException("synthetic: an attempt's failure that is charged")))
      val job=f.archive.ingest(owner,Fixtures.snapshot()).jobId
      lane.failures.refuse(Fail,conflict(RaisedAs.Classified),refusals)
      assert(lane.once())
      (lane,job)
    }
    val (recorded,first)=failing("b",2)
    assertEquals((f.job(first),recorded.failures.asked(Fail),recorded.lines("job failure not recorded")),(JobRecord(JobState.Queued,1,Some("worker-fault"),Some(IndexingStage.Annotation),0,None),3,Nil))
    assertRepeats(recorded,first,Fail,2)
    val (unrecorded,second)=failing("a",repeats.limit+1)
    val kept=f.job(second)
    assertEquals((kept.copy(until=None),unrecorded.failures.asked(Fail),unrecorded.failures.pending),(JobRecord(JobState.Running,1,None,None,0,None),repeats.limit+1,0))
    assert(kept.until.exists(_.isAfter(f.now.plusSeconds(200))),kept.toString)
    assertRepeats(unrecorded,second,Fail,repeats.limit)
    assert(unrecorded.lines("job failure not recorded").exists(_.startsWith(s"job failure not recorded jobId=$second failureCode=worker-fault ")),unrecorded.log.lines.toString)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a hold's record that the store refuses for another writer is made again at once, not after the failure back-off; one it goes on refusing is tried again after the back-off, as while the store cannot take it") { withStore { f =>
    def holding(owner: String,refusals: Int): (Lane,UUID) = {
      val lane=new Lane(f,f.config)
      val job=f.archive.ingest(owner,Fixtures.snapshot()).jobId
      // The attempt fails transiently: the store cannot be reached when it asks for the window's work.
      lane.failures.refuse(WindowDecision,() => StorageFailure(StorageFailureClass.Unavailable,None,new StoreRefusal(StorageFailureClass.Unavailable)),1)
      lane.failures.refuse(HoldTransient,conflict(RaisedAs.Common),refusals)
      assert(lane.once())
      (lane,job)
    }
    val held=JobRecord(JobState.Queued,0,Some(Jobs.transientCode),None,1,None)
    val (quick,first)=holding("b",2)
    assertEquals((f.job(first).copy(until=None),quick.failures.asked(HoldTransient),quick.failures.pending),(held,3,0))
    assertRepeats(quick,first,HoldTransient,2)
    // One round of the bounded repeats is refused whole, and the first try of the next round; its repeat is taken.
    val (slow,second)=holding("a",repeats.limit+2)
    assertEquals((f.job(second).copy(until=None),slow.failures.asked(HoldTransient),slow.failures.pending),(held,repeats.limit+3,0))
    assertEquals(repeated(slow,second,HoldTransient).map(_.replaceAll("^.* repeat=(\\d+) .*$","$1")),((1 to repeats.limit).toList:+1).map(_.toString))
  }}

  // The sites at which the worker makes a refused unit again and which no case above reaches (the record of ports,
  // section 10.7). A case runs its arrangement twice in one store, on two jobs: as it is, and with the site's unit
  // refused once for another writer. What a run left is all that the case reads of it: the job as the store keeps
  // it, what its attempts wrote, how often each model was called, and the lines of the attempt but a repeat's own.
  /** What a run left of its job: the job's record, its first window's ledger (a rejection's reason, `continued` for a
    * kept answer, `accepted(n)` after n kept answers, `none` for a call without an outcome), how many partial answers
    * the store keeps, its accepted parts (annotation, embedding; of a Complete job its decisions alone: its run's
    * embedding parts go after its switch), and its claims, reservations and rejections. */
  private final case class Kept(job: JobRecord,ledger: List[String],partials: Int,accepted: (Int,Int),evidence: WorkerEvidence)
  private def kept(f: ContractStore,job: UUID): Kept = Kept(f.job(job),
    f.ledger(job,0).map(row => row.reason.map(reason => if(reason!=AnnotationAttempts.continuedReason) reason else if(row.kept) "continued" else "continued-unkept").orElse(row.accepted.map(n => s"accepted($n)")).getOrElse("none")),
    f.partials(job).size,(f.acceptedParts(job,IndexingStage.Annotation),f.acceptedParts(job,IndexingStage.Embedding)),f.evidence(job))
  /** The lines of a lane but a repeat's own, without what differs between two runs that did the same: the job, its
    * fence, the store's instants, elapsed seconds, and the place in this file that raised a scripted failure. */
  private def course(lane: Lane): List[String] = lane.log.lines.filterNot(line => line.startsWith("job unit repeated") || line.startsWith("job claim repeated"))
    .map(_.replaceAll("jobId=\\S+","jobId=J").replaceAll("fence=\\d+","fence=F").replaceAll("(nextAttemptAt|holdEnds)=\\S+","$1=T").replaceAll("(seconds|waitingSeconds|leaseEndedSeconds)=\\S+","$1=N").replaceAll("origin=\\S+","origin=O"))
  /** What a run left, with the lane of the attempt that met the site, and its job. */
  private final case class Ran[A](lane: Lane,job: UUID,left: A)
  /** The run without a refusal leaves `expected`. So does the run in which the store refused `operation` once: it
    * asked the store for the unit once more than the other, and logged the one line of its repeat. */
  private def madeAgain[A](operation: PortOperation,as: RaisedAs,expected: A)(run: (ArmedFailures => Unit) => Ran[A])(using munit.Location): Unit = {
    val plain=run(_ => ())
    val refused=run(_.refuse(operation,conflict(as),1))
    assertEquals(plain.left,expected,s"$operation: the run without a refusal")
    assertEquals(refused.left,expected,s"$operation refused once (raised $as): what the run without a refusal leaves")
    assertEquals((refused.lane.failures.asked(operation),refused.lane.failures.pending),(plain.lane.failures.asked(operation)+1,0),s"$operation: asked once more than without the refusal")
    assertRepeats(refused.lane,refused.job,operation,1); assertRepeats(plain.lane,plain.job,operation,0)
  }
  private val unavailable: () => Throwable = () => StorageFailure(StorageFailureClass.Unavailable,None,new StoreRefusal(StorageFailureClass.Unavailable))
  private def rejection: IO[Unit] = IO.raiseError(DomainError("model-output","synthetic: an answer that does not validate"))
  private val accepted="windows accepted jobId=J fence=F totalWindows=1 reusedDecisions=0"
  private val published=List("publication started jobId=J fence=F totalWindows=1 publication=root","publication switched jobId=J fence=F totalWindows=1 seconds=N")
  private def rejected(attempt: Int,rejections: Int): String =
    s"annotation attempt failed jobId=J fence=F windowOrdinal=0 totalWindows=1 attempt=$attempt rejected=$rejections rejectionLimit=5 reservationLimit=10 code=model-output reason=model-output-invalid structure={}"
  private val continued="annotation answer continued jobId=J fence=F windowOrdinal=0 totalWindows=1 attempt=1 coveredFragments=10 windowFragments=16"
  /** A source of one window of 16 fragments, which one part of the embedding model takes: an answer that stops at the
    * boundary of fragment 10 covers a prefix of it. */
  private def window: IngestRequest = ClaimOrderFixtures.messages(16)

  RaisedAs.values.foreach { as => on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.PartRetirement)(s"a lane's claim of the waiting order that the store refuses for another writer is made again as today's claim is: the job is claimed once and completes, the models called once (raised $as)") {
    adapter.store(ClaimOrderFixtures.waiting(Fixtures.config())) { f =>
      val claimed="job claimed jobId=J lane=2 laneKind=fresh class=fresh step=Preferred reclaimed=false invalidated=false leaseEndedSeconds=N waitingSeconds=N"
      madeAgain(Claim,as,(Kept(complete,List("none"),0,(1,0),WorkerEvidence(1,1,0)),(1,1),claimed::accepted::published)) { arm =>
        val lane=new Lane(f,f.config)
        val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
        arm(lane.failures)
        assert(lane.onceIn(ClaimOrderFixtures.freshLane),"a job was claimed")
        Ran(lane,job,(kept(f,job),lane.calls,course(lane)))
      }
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a large job's deferral that the store refuses for another writer is made again: the job is back in the queue with its window count, its attempt not charged and no hold, and no model was called") {
    adapter.store(ClaimOrderFixtures.waiting(Fixtures.config())) { f =>
      val total=LargeJobs.windows+1
      val lines=List("job claimed jobId=J lane=2 laneKind=fresh class=fresh step=Preferred reclaimed=false invalidated=false leaseEndedSeconds=N waitingSeconds=N",
        s"large job deferred jobId=J totalWindows=$total indexedWindows=$total largeJobWindows=${LargeJobs.windows} waitingSeconds=N")
      // Queued under its second fence, sized, with no attempt, no failure and no hold.
      val deferred: (JobState,Int,Long,Option[Int],Option[String],Int,Option[java.time.Instant]) = (JobState.Queued,0,2L,Some(total),None,0,None)
      madeAgain(Defer,RaisedAs.Common,(deferred,(0,0),lines)) { arm =>
        val lane=new Lane(f,f.config)
        val job=f.archive.ingest("a",ClaimOrderFixtures.windows(total)).jobId
        arm(lane.failures)
        // A class lane takes the job unsized, counts its windows and gives it back for lane 0.
        assert(lane.onceIn(ClaimOrderFixtures.freshLane),"a job was claimed")
        val row=f.queueRow(job)
        Ran(lane,job,((row.state,row.attempts,row.fence,row.total,row.error,row.consecutive,row.until),lane.calls,course(lane)))
      }
    }
  }

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.PartRetirement)("with annotation continuations a kept answer's write that the store refuses for another writer is made again: the answer is kept once and only the rest of the window is asked, as without the refusal") { withStore { f =>
    val config=ModelFixtures.continuations(f.config)
    val expected=(Kept(complete,List("continued","accepted(1)"),0,(1,0),WorkerEvidence(1,2,1)),(2,1),continued::s"$accepted continuedWindows=1 resumedWindows=0"::published)
    madeAgain(ContinueAnnotation,RaisedAs.Common,expected) { arm =>
      // The first answer stops at the boundary of fragment 10: it is kept, and the second call asks the rest.
      val lane=new Lane(f,config,stop=call => Option.when(call==1)(10))
      val job=f.archive.ingest("a",window).jobId
      arm(lane.failures)
      assert(lane.once(),"a job was claimed")
      Ran(lane,job,(kept(f,job),lane.calls,course(lane)))
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.PartRetirement)("with annotation continuations a rejection's record after a kept prefix that the store refuses for another writer is made again: the rejection is recorded once, the prefix stays, and the rest is asked again in the same attempt") { withStore { f =>
    val config=ModelFixtures.continuations(f.config)
    val expected=(Kept(complete,List("continued","model-output-invalid","accepted(1)"),0,(1,0),WorkerEvidence(1,3,2)),(3,1),List(continued,rejected(2,2),s"$accepted continuedWindows=1 resumedWindows=0"):::published)
    madeAgain(RejectAnnotation,RaisedAs.Classified,expected) { arm =>
      // A prefix kept at fragment 10; the answer to the rest does not validate; the rest is asked again and accepted.
      val lane=new Lane(f,config,stop=call => Option.when(call==1)(10),answer=call => if(call==2) rejection else IO.unit)
      val job=f.archive.ingest("a",window).jobId
      arm(lane.failures)
      assert(lane.once(),"a job was claimed")
      Ran(lane,job,(kept(f,job),lane.calls,course(lane)))
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.PartRetirement)("the renewal of the lease between two asks of a window, refused for another writer, is made again: after a rejection, after a kept answer and after a rejection in a window's chain the next ask follows in the same attempt") { withStore { f =>
    val chain=ModelFixtures.continuations(f.config)
    /** One window whose first ask is followed by a renewal and a second ask. The renewal beside the attempt, 30 s
      * after its start, has not come by then: the store is asked for the one renewal of the two asks. */
    def between(name: String,expected: (Kept,(Int,Int),List[String]))(lane: => Lane): Unit = {
      madeAgain(Renew,RaisedAs.Common,(expected,1)) { arm =>
        val asking=lane
        val job=f.archive.ingest("a",window).jobId
        val before=asking.failures.asked(Renew)
        arm(asking.failures)
        assert(asking.once(),s"$name: a job was claimed")
        // The renewals the store took, the refused one apart: one, between the two asks.
        Ran(asking,job,((kept(f,job),asking.calls,course(asking)),asking.failures.asked(Renew)-before-repeated(asking,job,Renew).size))
      }
    }
    between("after a rejection",(Kept(complete,List("model-output-invalid","none"),0,(1,0),WorkerEvidence(1,2,1)),(2,1),rejected(1,1)::accepted::published))(
      new Lane(f,f.config,answer=call => if(call==1) rejection else IO.unit))
    between("after a kept answer",(Kept(complete,List("continued","accepted(1)"),0,(1,0),WorkerEvidence(1,2,1)),(2,1),continued::s"$accepted continuedWindows=1 resumedWindows=0"::published))(
      new Lane(f,chain,stop=call => Option.when(call==1)(10)))
    between("after a rejection in a chain",(Kept(complete,List("model-output-invalid","accepted(0)"),0,(1,0),WorkerEvidence(1,2,1)),(2,1),rejected(1,1)::s"$accepted continuedWindows=0 resumedWindows=0"::published))(
      new Lane(f,chain,answer=call => if(call==1) rejection else IO.unit))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.PartRetirement)("with annotation continuations the discard of a stored partial answer that the store refuses for another writer is made again: the partial is discarded once and the whole window asked once, as without the refusal") { withStore { f =>
    val config=ModelFixtures.continuations(f.config)
    val discarded="annotation partial discarded jobId=J fence=F windowOrdinal=0 totalWindows=1 reason=carry"
    val expected=(Kept(complete,List("continued","none","accepted(0)"),0,(1,0),WorkerEvidence(1,3,1)),(1,1),discarded::s"$accepted continuedWindows=0 resumedWindows=0"::published)
    madeAgain(DiscardPartial,RaisedAs.Common,expected) { arm =>
      val job=f.archive.ingest("a",window).jobId
      // An attempt keeps a prefix and ends while the store cannot be reached: the job is held with its partial answer.
      val first=new Lane(f,config,stop=call => Option.when(call==1)(10),answer=call => if(call==2) IO.raiseError(unavailable()) else IO.unit)
      assert(first.once(),"a job was claimed")
      assertEquals((f.job(job).copy(until=None),f.partials(job).map(partial => (partial.covered,partial.continuations)),first.calls),(JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(IndexingStage.Annotation),1,None),List((10,1)),(2,0)))
      f.advance(Jobs.transientBackoff.delay(1))
      // The next attempt's request bounds have no room for the rest after the prefix: the partial is discarded.
      val lane=new Lane(f,config,fits=false)
      arm(lane.failures)
      assert(lane.once(),"the held job is claimed when its hold has ended")
      Ran(lane,job,(kept(f,job).copy(job=f.job(job).copy(error=None,consecutive=0)),lane.calls,course(lane)))
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.PartRetirement)("the discard of embedding parts accepted under another batch size that the store refuses for another writer is made again: the parts are discarded once and the window embedded once under the current size, the annotation not asked again") { withStore { f =>
    def configured(batch: Int): Config = f.config.copy(indexing=f.config.indexing.copy(embeddingBatchSize=batch))
    val discarded="accepted work discarded jobId=J fence=F windowOrdinal=0 totalWindows=1 stage=embedding discardedParts=2 currentParts=2 embeddingBatchSize=4"
    val expected=(Kept(complete.copy(attempts=2),List("none"),0,(1,0),WorkerEvidence(2,1,0)),(0,2),discarded::accepted::published)
    madeAgain(DiscardCheckpoints,RaisedAs.Common,expected) { arm =>
      val job=f.archive.ingest("a",ClaimOrderFixtures.messages(5)).jobId
      // Five pieces in parts of two: two parts are accepted, and the third call of the embedding model fails the attempt.
      val first=new Lane(f,configured(2),embedding=call => if(call==3) IO.raiseError(DomainError("model-timeout","synthetic: the embedding model does not answer")) else IO.unit)
      assert(first.once(),"a job was claimed")
      assertEquals((f.job(job),f.acceptedParts(job,IndexingStage.Embedding),first.calls),(JobRecord(JobState.Queued,1,Some("model-timeout"),Some(IndexingStage.Embedding),0,None),2,(1,3)))
      // Under parts of four the accepted parts address other pieces: they are discarded and the window embedded again.
      val lane=new Lane(f,configured(4))
      arm(lane.failures)
      assert(lane.once(),"the job is claimed again")
      Ran(lane,job,(kept(f,job).copy(job=f.job(job).copy(error=None)),lane.calls,course(lane)))
    }
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a provider hold's record that the store refuses for another writer is made again at once: the job is held once for the provider's refusal, its attempt refunded, and the model is asked again only when the hold has ended") { withStore { f =>
    val config=f.config.copy(indexing=f.config.indexing.copy(providerBackoff=true))
    val failed="window failed jobId=J fence=F windowOrdinal=0 totalWindows=1 stage=annotation annotationAttempt=1 annotationRejectionLimit=5 code=model-http exceptionClass=chronicle.ModelHttpStatus origin=O reason=http-status httpStatus=503 structure={}"
    val held="job held jobId=J code=model-http httpStatus=503 stage=Annotation class=refunded hold=1 holdEnds=T reservation=1"
    val expected=((JobRecord(JobState.Queued,0,Some("model-http"),Some(IndexingStage.Annotation),1,None),true,(1,0),List(failed,held)),(complete,(2,1)))
    madeAgain(HoldProvider,RaisedAs.Common,expected) { arm =>
      // The provider refuses the first call with HTTP 503: the job is held for it, and the attempt is given back.
      val lane=new Lane(f,config,answer=call => if(call==1) IO.raiseError(new ModelHttpStatus(503,"model returned HTTP 503")) else IO.unit)
      val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
      arm(lane.failures)
      assert(lane.once(),"a job was claimed")
      val record=f.job(job)
      val hold=(record.copy(until=None),record.until.exists(_.isAfter(f.now)),lane.calls,course(lane))
      f.advance(Jobs.transientBackoff.delay(1))
      assert(lane.once(),"the held job is claimed when its hold has ended")
      Ran(lane,job,(hold,(f.job(job).copy(error=None,consecutive=0),lane.calls)))
    }
  }}

  // What the worker's lines of a failure name (the record of ports, section 10.7): `job claim failed`, `job failed`,
  // `job held` and `job failure not recorded`.
  /** A failure a case's store raises, and how the worker's lines name it. `exceptionClass` and `state`: what the
    * lines named before the stores' common vocabulary and name still, the class of what the backend reported and
    * the backend's own code (StorageFailure.reported, StorageFailure.state). `storageCode`: the code of the
    * failure's class in the stores' common vocabulary, which the lines name in a last field of that name; None for
    * a failure whose lines have no such field. */
  private final case class Raised(name: String,raise: () => Throwable,exceptionClass: String,state: Option[String],storageCode: Option[String]) {
    val failureClass: StorageFailureClass = StorageFailure.classOf(raise()).getOrElse(fail(s"$name is no storage failure"))
    /** How often the store raises it for the unit to fail with it: a refusal for another writer is made again. */
    def times: Int = if(failureClass==StorageFailureClass.ConflictWithWriter) repeats.limit+1 else 1
    /** An attempt that it ends is not charged: the job is held. */
    def held: Boolean = Worker.transientClasses(failureClass) || Worker.repeatedClasses(failureClass)
    /** A hold's record that fails with it is not tried again. */
    def endsRecord: Boolean = !Worker.recordRetriedClasses(failureClass) && !Worker.repeatedClasses(failureClass)
    private val reported=s"exceptionClass=${java.util.regex.Pattern.quote(exceptionClass)} sqlState=${state.getOrElse("unavailable")}"
    private val recorded=s"sqlState=${state.getOrElse("none")} class=${exceptionClass.drop(exceptionClass.lastIndexOf('.')+1)}"
    private val field=storageCode.fold("")(code => s" storageCode=$code")
    /** The lines, whole: the first three as regular expressions (the origin is a place in the code). */
    def claimFailed: String = s"job claim failed code=worker-fault $reported origin=\\S+$field"
    def charged(job: UUID): String = s"job failed jobId=$job code=worker-fault $reported origin=\\S+ reason=unknown httpStatus=unavailable$field"
    def unrecorded(job: UUID,failureCode: String): String = s"job failure not recorded jobId=$job failureCode=$failureCode code=worker-fault $reported origin=\\S+$field"
    def hold(job: UUID,next: java.time.Instant): String = s"job held jobId=$job code=database-transient $recorded stage=Annotation consecutive=1 nextAttemptAt=$next$field"
    def last(job: UUID): String = s"job failed jobId=$job code=database-transient $recorded stage=Annotation consecutive=${Jobs.transientBackoff.limit} nextAttemptAt=none$field"
  }
  /** Every class PostgreSQL raises, each in a failure of the JDBC runtime as PostgreSQL's adapter classifies it
    * (PostgresFailures.failure): the lines name the runtime's failure and its SQLSTATE, and have no field more. */
  private val postgresFailures: List[Raised] = {
    import ponygirls.runtime.{JdbcFailure,RuntimeFailure}
    List[JdbcFailure | RuntimeFailure](JdbcFailure("database-unavailable",Some("08006")),RuntimeFailure("admission-timeout"),JdbcFailure("database-unavailable",Some("53300")),RuntimeFailure("runtime-closed"),
      JdbcFailure("database-unavailable",Some("57014")),JdbcFailure("database-unavailable",Some("55P03")),PostgresFailures.leftover(),JdbcFailure("deadline-expired",None),JdbcFailure("database-unavailable",Some("23505"))).map { error =>
      val state=error match { case jdbc: JdbcFailure => jdbc.sqlState; case _: RuntimeFailure => None }
      Raised(s"PostgreSQL's ${PostgresFailures.classify(error)} (${error.getMessage}, ${state.getOrElse("no SQLSTATE")})",() => PostgresFailures.failure(error),error.getClass.getName,state,None)
    }
  }
  /** The classes of the stores' common vocabulary as a second store raises them: the common type, bare and with what
    * its backend reported (then the line's other fields name that, and the class is in no other field), and for the
    * two classes that only a second store raises also the failure an adapter classified. */
  private val secondStoreFailures: List[Raised] = {
    val common="ponygirls.storage.StorageFailure"; val classified=classOf[StoreRefusal].getName
    val backend=new java.io.IOException("synthetic: what the backend reported")
    List(Raised("conflict-with-writer",conflict(RaisedAs.Common),common,None,Some("conflict-with-writer")),Raised("conflict-with-writer, classified",conflict(RaisedAs.Classified),classified,None,Some("conflict-with-writer")),
      Raised("unit-too-large",tooLarge(RaisedAs.Common),common,None,Some("unit-too-large")),Raised("unit-too-large, classified",tooLarge(RaisedAs.Classified),classified,None,Some("unit-too-large")),
      Raised("unit-too-large, with what the backend reported",() => CommonFailure(CommonClass.UnitTooLarge,Some(backend)),"java.io.IOException",None,Some("unit-too-large")),
      Raised("unit-too-long",() => CommonFailure(CommonClass.UnitTooLong,None),common,None,Some("unit-too-long")),Raised("outcome-unknown",() => CommonFailure(CommonClass.OutcomeUnknown,None),common,None,Some("outcome-unknown")))
  }
  private def matched(lines: List[String],expression: String,what: String)(using munit.Location): Unit = assert(lines.size==1 && lines.head.matches(expression),s"$what: one line $expression, found $lines")
  /** A claim that the store fails with `raised`: no job is processed, and the claim's line names the failure. */
  private def claimLine(f: ContractStore,raised: Raised)(using munit.Location): Unit = {
    val lane=new Lane(f,f.config)
    lane.failures.refuse(Claim,raised.raise,raised.times)
    assert(!lane.once(),s"${raised.name}: no job was processed")
    assertEquals(lane.failures.pending,0,raised.name)
    matched(lane.lines("job claim failed"),raised.claimFailed,raised.name)
  }
  /** An attempt whose reservation the store fails with `raised`, of a job held `before` times in a row: the job as
    * the attempt left it, and the lines `job held` and `job failed`. The job's source is purged afterwards. */
  private def attemptLines(f: ContractStore,raised: Raised,before: Int=0)(using munit.Location): (UUID,JobRecord,List[String],List[String]) = {
    val lane=new Lane(f,f.config)
    val receipt=f.archive.ingest("a",Fixtures.snapshot())
    if(before>0) f.plant(receipt.jobId)(_.copy(consecutive=before))
    lane.failures.refuse(ReserveAnnotation,raised.raise,raised.times)
    assert(lane.once(),s"${raised.name}: a job was claimed")
    assertEquals((lane.failures.pending,lane.calls),(0,(0,0)),raised.name)
    val left=(receipt.jobId,f.job(receipt.jobId),lane.lines("job held"),lane.lines("job failed"))
    f.purge(receipt.sessionId)
    left
  }
  /** A charged failure: the attempt's line names the failure, and the job is queued again with the attempt charged. */
  private def chargedLine(f: ContractStore,raised: Raised)(using munit.Location): Unit = {
    val (job,record,held,failed)=attemptLines(f,raised)
    assertEquals((record,held),(JobRecord(JobState.Queued,1,Some("worker-fault"),Some(IndexingStage.Annotation),0,None),Nil),raised.name)
    matched(failed,raised.charged(job),raised.name)
  }
  /** A failure that is not charged: the hold's line names it, and so does the line of the last hold in a row, which
    * ends the job Failed. */
  private def heldLines(f: ContractStore,raised: Raised)(using munit.Location): Unit = {
    val (job,record,held,failed)=attemptLines(f,raised)
    assertEquals((record.copy(until=None),failed),(JobRecord(JobState.Queued,0,Some(Jobs.transientCode),Some(IndexingStage.Annotation),1,None),Nil),raised.name)
    assertEquals(held,List(raised.hold(job,record.until.getOrElse(fail(s"${raised.name}: a hold with an end")))),raised.name)
    val (last,ended,none,terminal)=attemptLines(f,raised,Jobs.transientBackoff.limit-1)
    assertEquals((ended.state,ended.error,none),(JobState.Failed,Some(Jobs.transientCode),Nil),raised.name)
    assertEquals(terminal,List(raised.last(last)),raised.name)
  }
  /** A record that the store fails with `raised`: of a charged failure, and of a hold where the worker does not try
    * such a record again. The job keeps its lease, and the line names the failure of the record. */
  private def unrecordedLines(f: ContractStore,raised: Raised)(using munit.Location): Unit = {
    def unrecorded(failureCode: String,lane: Lane)(arm: ArmedFailures => Unit): Unit = {
      val receipt=f.archive.ingest("a",Fixtures.snapshot())
      arm(lane.failures)
      assert(lane.once(),s"${raised.name}: a job was claimed")
      assertEquals((f.job(receipt.jobId).copy(until=None),lane.failures.pending),(JobRecord(JobState.Running,1,None,None,0,None),0),raised.name)
      matched(lane.lines("job failure not recorded"),raised.unrecorded(receipt.jobId,failureCode),raised.name)
      f.purge(receipt.sessionId)
    }
    unrecorded("worker-fault",new Lane(f,f.config,answer=_ => IO.raiseError(new IllegalStateException("synthetic: an attempt's failure that is charged"))))(_.refuse(Fail,raised.raise,raised.times))
    if(raised.endsRecord) unrecorded(Jobs.transientCode,new Lane(f,f.config)) { failures => failures.refuse(WindowDecision,unavailable,1); failures.refuse(HoldTransient,raised.raise,1) }
  }

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("the worker's lines of a failure as PostgreSQL's adapter classifies it are what they were, for every class PostgreSQL raises: `job claim failed`, `job failed`, `job held` and `job failure not recorded` name the runtime's failure and its SQLSTATE, and no field more") { withStore { f =>
    assertEquals(postgresFailures.map(_.failureClass).toSet,StorageFailureClass.values.toSet--StorageFailureClass.beyondPostgres,"every class PostgreSQL raises")
    postgresFailures.foreach { raised =>
      claimLine(f,raised)
      if(raised.held) heldLines(f,raised) else chargedLine(f,raised)
      unrecordedLines(f,raised)
    }
  }}

  // A case of every store, whatever parts it has: a claim that the failing store fails is not asked of the store under it.
  test("`job claim failed` names the class's code of a claim's failure in the stores' common vocabulary, in a last field storageCode: a refusal beyond the repeats, a unit too large, too long, and an unknown outcome") { withStore { f =>
    secondStoreFailures.foreach(claimLine(f,_))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("`job failed` names the class's code of a charged failure in the stores' common vocabulary: a job that fails for a unit too large, or for an unknown outcome, is told from a fault") { withStore { f =>
    assertEquals(secondStoreFailures.filterNot(_.held).map(_.name),List("unit-too-large","unit-too-large, classified","unit-too-large, with what the backend reported","outcome-unknown"))
    secondStoreFailures.filterNot(_.held).foreach(chargedLine(f,_))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("`job held`, and `job failed` after the last hold in a row, name the class's code of the failure that is not charged: a refusal beyond the repeats and a unit that ran too long") { withStore { f =>
    assertEquals(secondStoreFailures.filter(_.held).map(_.name),List("conflict-with-writer","conflict-with-writer, classified","unit-too-long"))
    secondStoreFailures.filter(_.held).foreach(heldLines(f,_))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("`job failure not recorded` names the class's code of the record's failure: a record of a charged failure refused beyond the repeats, too large, too long or of an unknown outcome, and a hold's record refused as too large") { withStore { f =>
    assertEquals(secondStoreFailures.filter(_.endsRecord).map(_.name),List("unit-too-large","unit-too-large, classified","unit-too-large, with what the backend reported"))
    secondStoreFailures.foreach(unrecordedLines(f,_))
  }}

  // Every class a second store raises, as it raises it, and the classes it shares with PostgreSQL as an adapter classifies them.
  private val classes: List[(String,() => Throwable)] = List(
    "conflict-with-writer" -> conflict(RaisedAs.Common),"unit-too-large" -> tooLarge(RaisedAs.Common),
    "unit-too-long" -> (() => CommonFailure(CommonClass.UnitTooLong,None)),"outcome-unknown" -> (() => CommonFailure(CommonClass.OutcomeUnknown,None)),
    "conflict-with-writer, classified" -> conflict(RaisedAs.Classified),"unit-too-large, classified" -> tooLarge(RaisedAs.Classified))

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("a maintenance pass whose step the store fails, whatever the class, ends at that step with one line and leaves the steps after it undone; the next pass runs every step again and does the rest") { withStore { f =>
    val interval=7.seconds
    /** Two passes over a purged source's leftovers, the second step of the first one failed as `arm` says; `done`:
      * whether the failed step took effect all the same (an unknown outcome that followed it). */
    def passes(name: String,done: Boolean)(arm: ArmedFailures => Unit): Unit = {
      val purged=f.archive.ingest("a",Fixtures.snapshot()).sessionId
      f.purge(purged)
      assert(f.leftBehind(purged)>0,"a purge leaves content for the maintenance")
      val maintenance=new FailingMaintenance(f.maintenance); val log=new WorkerLog
      def asked: List[Int] = FailingMaintenance.steps.map(maintenance.failures.asked)
      arm(maintenance.failures)
      (for {
        sleeps <- Queue.unbounded[IO,Deferred[IO,Unit]]
        _ <- EpochMaintenance.resource(maintenance,log.logger,interval,_ => Deferred[IO,Unit].flatMap(gate => sleeps.offer(gate) *> gate.get)).use { _ =>
          for {
            first <- sleeps.take.timeout(10.seconds)
            _ <- first.complete(())
            // The loop asks for its next interval once the pass ended.
            second <- sleeps.take.timeout(60.seconds)
            _ <- IO {
              assertEquals((asked,f.leftBehind(purged)==0),(List(1,1,0,0,0,0),done),s"$name: the pass ended at the failed step")
              assertEquals(log.lines.count(_.startsWith(s"epoch maintenance pass failed, next pass in $interval: ")),1,s"$name: ${log.lines}")
            }
            _ <- second.complete(())
            _ <- sleeps.take.timeout(60.seconds)
            _ <- IO(assertEquals((asked,f.leftBehind(purged),log.lines.size),(List(2,2,1,1,1,1),0,1),s"$name: the next pass ran every step"))
          } yield ()
        }
      } yield ()).unsafeRunSync()
    }
    // The second step, which removes what the purge left, is refused once: nothing of it exists.
    classes.foreach((name,failure) => passes(name,done=false)(_.refuse(DeletePurged,failure,1)))
    // Its outcome unknown after it took effect: the pass ends alike, and the next pass finds the step's work done.
    passes("outcome-unknown after the step's effect",done=true)(_.lose(DeletePurged,() => CommonFailure(CommonClass.OutcomeUnknown,None)))
  }}

  on(StorePart.Content,StorePart.Jobs)("a start that the store refuses for another writer is made again and reports its lines once; one it goes on refusing ends with the line of its stage and the class's code, and the next start does the rest") { withStore { f =>
    val lifecycle=new FailingLifecycle(f.lifecycle); val declaration=f.declaration(f.config)
    def started(): (Either[Throwable,Unit],List[String]) = {
      val lines=new java.util.concurrent.ConcurrentLinkedQueue[String]()
      (Main.start(lifecycle,declaration,line => { lines.add(line); () },repeats).attempt.unsafeRunSync(),lines.toArray(Array.empty[String]).toList)
    }
    List(1,2).foreach { times =>
      val asked=lifecycle.failures.asked(Start)
      lifecycle.failures.refuse(Start,conflict(RaisedAs.Common),times)
      assertEquals((started(),lifecycle.failures.asked(Start)-asked),((Right(()),List(ArchiveLifecycle.startFillLine(0))),times+1))
    }
    RaisedAs.values.foreach { as =>
      val asked=lifecycle.failures.asked(Start)
      lifecycle.failures.refuse(Start,conflict(as),repeats.limit+1)
      val (outcome,lines)=started()
      assertEquals((outcome.left.map(Main.failureLine),lines,lifecycle.failures.asked(Start)-asked,lifecycle.failures.pending),
        (Left(s"""chronicle failure stage=migrate code=conflict-with-writer error=StorageFailure message="conflict-with-writer""""),Nil,repeats.limit+1,0),as.toString)
    }
    assertEquals(started(),(Right(()),List(ArchiveLifecycle.startFillLine(0))))
    // The operator's renewal of the claim order is one unit, made again alike.
    lifecycle.failures.refuse(ReseedClaimOrder,conflict(RaisedAs.Classified),2)
    assertEquals((Main.reseed(lifecycle,repeats).unsafeRunSync(),lifecycle.failures.asked(ReseedClaimOrder)),(ClaimOrderReseed(0,0),3))
  }}

  test("a start that the store fails as too large, as too long or with an unknown outcome is not made again: the process ends with the line of its stage and the class's code, PostgreSQL's own failures named as before") { withStore { f =>
    val lifecycle=new FailingLifecycle(f.lifecycle); val declaration=f.declaration(f.config)
    val timeout=PostgresFailures.failure(ponygirls.runtime.JdbcFailure("database-unavailable",Some("57014")))
    val expected=List[(() => Throwable,String)](
      tooLarge(RaisedAs.Common) -> """code=unit-too-large error=StorageFailure message="unit-too-large"""",
      tooLarge(RaisedAs.Classified) -> """code=unit-too-large error=StorageFailure message="unit-too-large"""",
      (() => CommonFailure(CommonClass.UnitTooLong,None)) -> """code=unit-too-long error=StorageFailure message="unit-too-long"""",
      (() => CommonFailure(CommonClass.OutcomeUnknown,None)) -> """code=outcome-unknown error=StorageFailure message="outcome-unknown"""",
      (() => timeout) -> """code=jdbc-57014 error=JdbcFailure message="database-unavailable"""")
    expected.foreach { (failure,named) =>
      val asked=lifecycle.failures.asked(Start)
      lifecycle.failures.refuse(Start,failure,1)
      val outcome=Main.start(lifecycle,declaration,_ => fail("a failed start reports no line"),repeats).attempt.unsafeRunSync()
      assertEquals((outcome.left.map(Main.failureLine),lifecycle.failures.asked(Start)-asked),(Left(s"chronicle failure stage=migrate $named"),1))
    }
  }}

  test("the production bound of the repeats: a refused unit is made again after 50 ms, at most 20 times") {
    assertEquals(StoreUnits.Repeats.production,StoreUnits.Repeats(50.millis,20))
    assertEquals(ponygirls.retrieval.IndexingWorker.Repeats.production,ponygirls.retrieval.IndexingWorker.Repeats(StoreUnits.Repeats.production.pause,StoreUnits.Repeats.production.limit))
  }
}
final class StoreFailureDummyTest extends StoreFailureContract(MemoryAdapter)
final class StoreFailurePostgresTest extends StoreFailureContract(PostgresAdapter)
final class StoreFailureClickHouseTest extends StoreFailureContract(chronicle.storage.clickhouse.ClickHouseAdapter)
