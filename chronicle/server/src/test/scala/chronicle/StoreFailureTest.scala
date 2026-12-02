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
  private final class Annotator(answer: Int => IO[Unit]=_ => IO.unit) extends ScriptedAnnotator {
    val calls=new AtomicInteger(0)
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
      IO(calls.incrementAndGet()).flatMap(answer).as(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),window.terminal,previous.nonEmpty,"synthetic goal",Nil))))
  }
  private final class Embeddings extends Embedder {
    val calls=new AtomicInteger(0)
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO(calls.incrementAndGet()).as(text.map(_ => List(1.0,0.0,0.0)))
  }
  /** A refused unit is made again at most three times in these cases, after a millisecond: the production bound is
    * asserted by its own case. */
  private val repeats=StoreUnits.Repeats(1.millisecond,3)
  private val backoff=Worker.FailureBackoff(20.millis)
  private final class Lane(val store: ContractStore,config: Config,leases: Worker.Leases=Worker.Leases.production,answer: Int => IO[Unit]=_ => IO.unit,pause: Worker.FailureBackoff=backoff) {
    val failing=new FailingArchive(store.opened()); val log=new WorkerLog; val annotator=new Annotator(answer); val embedder=new Embeddings
    def failures: ArmedFailures = failing.failures
    val worker=new Worker(failing,annotator,embedder,config,IndexProfileCatalog.current(config),ModelAdmission.make(config.indexing).unsafeRunSync(),log.logger,pause,ModelFixtures.snapshots,leases,Worker.CoolDown.production,repeats)
    def once(): Boolean = worker.once.unsafeRunSync()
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
    List(Claim,PublicationParent,Progress,WindowWork,ReserveAnnotation,CheckpointWrite,AuthorizeModelDispatch,PublishProblems,Retire).map(unit => unit -> unit):+(CheckpointRead -> PublishProblems)
  RaisedAs.values.foreach { as => on(StorePart.Content,StorePart.Jobs,StorePart.Publications)(s"a unit of a claimed job that the store refuses for another writer, once and twice, is made again within the attempt: the job completes in its one attempt, charged once, never held, and no model is called again; each repeat has its line (raised $as)") { withStore { f =>
    attemptUnits.foreach { (refused,madeAgain) => List(1,2).foreach { times =>
      val lane=new Lane(f,f.config)
      val job=f.archive.ingest("a",Fixtures.snapshot()).jobId
      lane.failures.refuse(refused,conflict(as),times)
      assert(lane.once(),s"$refused: a job was claimed")
      assertEquals((f.job(job),lane.failures.pending,lane.calls),(complete,0,(1,1)),s"$refused refused $times times")
      assertRepeats(lane,job,madeAgain,times)
      assertEquals(lane.log.lines.filter(line => line.startsWith("job held") || line.startsWith("job failed") || line.startsWith("job claim failed") || line.startsWith("job failure not recorded") || line.startsWith("search row retirement left")),Nil,refused.toString)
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
    List[(PortOperation,Option[IndexingStage])](WindowWork -> None,ReserveAnnotation -> Some(IndexingStage.Annotation),CheckpointWrite -> None,Progress -> None,PublishProblems -> Some(IndexingStage.Publication)).foreach { (refused,stage) =>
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
      assertEquals(lane.lines("job held").map(_.replaceAll("class=\\S+","class=C")),List(s"job held jobId=$job code=database-transient sqlState=none class=C stage=$stageName consecutive=1 nextAttemptAt=${held.until.get}"),refused.toString)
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
    lane.failures.refuse(WindowWork,() => StorageFailure(StorageFailureClass.Unavailable,None,new StoreRefusal(StorageFailureClass.Unavailable)),1)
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
    assertEquals(f.archive.claimInLane(f.archive.knownProfiles,ClaimScope.AllOwners,300,ClaimLane.of(0,1)),ClaimOutcome.Idle)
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
      lane.failures.refuse(WindowWork,() => StorageFailure(StorageFailureClass.Unavailable,None,new StoreRefusal(StorageFailureClass.Unavailable)),1)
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

  // Every class a second store raises, as it raises it, and the classes it shares with PostgreSQL as an adapter classifies them.
  private val classes: List[(String,() => Throwable)] = List(
    "conflict-with-writer" -> conflict(RaisedAs.Common),"unit-too-large" -> tooLarge(RaisedAs.Common),
    "unit-too-long" -> (() => CommonFailure(CommonClass.UnitTooLong,None)),"outcome-unknown" -> (() => CommonFailure(CommonClass.OutcomeUnknown,None)),
    "conflict-with-writer, classified" -> conflict(RaisedAs.Classified),"unit-too-large, classified" -> tooLarge(RaisedAs.Classified))

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a maintenance pass whose step the store fails, whatever the class, ends at that step with one line and leaves the steps after it undone; the next pass runs every step again and does the rest") { withStore { f =>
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
