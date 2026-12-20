package chronicle

import chronicle.api.*
import cats.effect.{Deferred,IO,OutcomeIO}
import cats.effect.unsafe.IORuntime
import ponygirls.storage.Store
import io.circe.Json
import izumi.logstage.api.Log
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Worker log lines as the code interpolated them. */
final class WorkerLog {
  private val entries=new ConcurrentLinkedQueue[String]()
  private def render(entry: Log.Entry): String =
    entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)),"","").map(_+_).mkString
  val logger: logstage.IzLogger = logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink { def flush(entry: Log.Entry): Unit = { entries.add(render(entry)); () } }))
  def lines: List[String] = entries.asScala.toList
}
/** Delegates every archive call; tests override the calls they observe or fail. */
class ForwardingArchive(delegate: SessionArchive) extends SessionArchive {
  def knownProfiles: Set[String]=delegate.knownProfiles
  def ingest(owner: String,r: IngestRequest): IngestReceipt=delegate.ingest(owner,r)
  def session(reader: String,id: UUID): SessionInfo=delegate.session(reader,id)
  def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim]=delegate.claim(profiles,scope,lease,large)
  override def claimInLane(profiles: Set[String],scope: ClaimScope,lease: Int,lane: ClaimLane): ClaimOutcome=delegate.claimInLane(profiles,scope,lease,lane)
  def renew(c: Claim,lease: Int): Boolean=delegate.renew(c,lease)
  def authorizeModelDispatch(c: Claim): Unit=delegate.authorizeModelDispatch(c)
  def defer(c: Claim,total: Int): Boolean=delegate.defer(c,total)
  def handoff(c: Claim,next: IndexLane): Boolean=delegate.handoff(c,next)
  def offerPrefix(c: Claim,first: Int,ready: Int): Unit=delegate.offerPrefix(c,first,ready)
  def claimPrefix(profiles: Set[String],leaseSeconds: Int): Option[PrefixLease]=delegate.claimPrefix(profiles,leaseSeconds)
  def authorizePrefix(ticket: PrefixLease): Unit=delegate.authorizePrefix(ticket)
  def renewPrefix(ticket: PrefixLease,leaseSeconds: Int): Boolean=delegate.renewPrefix(ticket,leaseSeconds)
  def prefixCheckpoint(ticket: PrefixLease,key: CheckpointKey): Option[Json]=delegate.prefixCheckpoint(ticket,key)
  def savePrefix(ticket: PrefixLease,key: CheckpointKey,value: Json): Unit=delegate.savePrefix(ticket,key,value)
  def finishPrefix(ticket: PrefixLease,completed: Boolean,delaySeconds: Int): Boolean=delegate.finishPrefix(ticket,completed,delaySeconds)
  def progress(c: Claim,done: Int,total: Int): Boolean=delegate.progress(c,done,total)
  def publishProblems(c: Claim,p: ProblemRows): Boolean=delegate.publishProblems(c,p)
  def publicationParent(c: Claim): Option[PublicationParent]=delegate.publicationParent(c)
  def retire(c: Claim): Unit=delegate.retire(c)
  def fail(c: Claim,code: String): Unit=delegate.fail(c,code)
  def fail(c: Claim,code: String,stage: IndexingStage): Unit=delegate.fail(c,code,stage)
  def checkpoint(c: Claim,key: CheckpointKey): Option[Json]=delegate.checkpoint(c,key)
  def checkpoint(c: Claim,key: CheckpointKey,value: Json): Unit=delegate.checkpoint(c,key,value)
  def windowWork(c: Claim,key: CheckpointKey): Option[WindowWork]=delegate.windowWork(c,key)
  def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision=delegate.windowDecision(c,key,published)
  def publishedContent(c: Claim): Option[PublishedContent]=delegate.publishedContent(c)
  def discardCheckpoints(c: Claim,stage: IndexingStage,window: Int): Int=delegate.discardCheckpoints(c,stage,window)
  def reserveAnnotation(c: Claim,key: CheckpointKey): AnnotationReservation=delegate.reserveAnnotation(c,key)
  def rejectAnnotation(c: Claim,key: CheckpointKey,attempt: Int,reason: String): Int=delegate.rejectAnnotation(c,key,attempt,reason)
  def reserveAnnotation(c: Claim,key: CheckpointKey,prefix: Boolean): AnnotationReservation=delegate.reserveAnnotation(c,key,prefix)
  def rejectAnnotation(c: Claim,key: CheckpointKey,attempt: Int,reason: String,prefix: Boolean): Int=delegate.rejectAnnotation(c,key,attempt,reason,prefix)
  def loadPartial(c: Claim,key: CheckpointKey): PartialLoad=delegate.loadPartial(c,key)
  def discardPartial(c: Claim,key: CheckpointKey): Unit=delegate.discardPartial(c,key)
  def continueAnnotation(c: Claim,key: CheckpointKey,attempt: Int,partial: AnnotationPartial): Int=delegate.continueAnnotation(c,key,attempt,partial)
  def acceptAnnotation(c: Claim,key: CheckpointKey,attempt: Int,continuations: Int,value: Json): Unit=delegate.acceptAnnotation(c,key,attempt,continuations,value)
  def holdTransient(c: Claim,stage: Option[IndexingStage],deadline: Deadline): TransientOutcome=delegate.holdTransient(c,stage,deadline)
  def holdProvider(c: Claim,failure: ProviderFailure,deadline: Deadline): ProviderOutcome=delegate.holdProvider(c,failure,deadline)
}
/** The worker's recovery, on both stores. A case of a storage failure asks its store for the failure
  * (ContractStore.failing): a claim and a failure record the store refuses, a reservation and a rejection that took effect
  * and are reported failed, a reservation refused for a lock wait. The cases of a transient class (the job held with
  * back-off, its attempt not charged) are on both stores too: TransientRecordContract (the worker's record and its
  * tries), ProviderHoldContract (the provider back-off's), AnnotationContinuationContract (a failure beside a kept
  * answer), over the records and holds that JobHoldsContract states at the archive's port. */
abstract class ContextWorkerRecoveryContract(choice: Store.AxisChoiceDef) extends StoreAdapterSpec(choice) {
  protected def request(values: List[(String,String)]): IngestRequest = {
    val original=Fixtures.snapshot(); val messages=values.zipWithIndex.map { case ((role,text),i) => Message(s"m$i",None,role,text,None,i) }
    val content=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    val raw=if(content.isEmpty) "{}\n" else content
    original.copy(messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  private def worker(f: ContractStore,model: ProblemPassageAnnotator,embedding: Embedder)(using IORuntime): Worker = worker(f.opened(),f.config,model,embedding)
  protected def worker(archive: SessionArchive,config: Config,model: ProblemPassageAnnotator,embedding: Embedder)(using IORuntime): Worker = worker(archive,config,model,embedding,ModelFixtures.failureBackoff)
  private def worker(archive: SessionArchive,config: Config,model: ProblemPassageAnnotator,embedding: Embedder,backoff: Worker.FailureBackoff)(using IORuntime): Worker =
    worker(archive,config,model,embedding,backoff,logstage.IzLogger())
  private def worker(archive: SessionArchive,config: Config,model: ProblemPassageAnnotator,embedding: Embedder,backoff: Worker.FailureBackoff,logger: logstage.IzLogger)(using IORuntime): Worker =
    WorkerFixture(archive,model,embedding,config,IndexProfileCatalog.current(config),ModelAdmission.make(config.indexing).unsafeRunSync(),logger,backoff,ModelFixtures.snapshots)
  protected def one(window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): ProblemPassages.Decision =
    ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),window.terminal,previous.nonEmpty,"synthetic goal",Nil)))
  onStore("BG/GoodCommunication: a worker lane stays idle for the failure back-off after the failed job is recorded, and not shorter") { f =>
    val backoff=Worker.FailureBackoff(300.millis)
    @volatile var recordedAt=0L
    val recording=new ForwardingArchive(f.opened()) {
      override def fail(c: Claim,code: String,stage: IndexingStage): Unit = { super.fail(c,code,stage); recordedAt=System.nanoTime() }
    }
    val receipt=recording.ingest("a",request(List("user"->"synthetic task")))
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO.raiseError(DomainError("model-timeout","model deadline exceeded"))
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("unexpected embedding"))
    }
    assert(worker(recording,f.config,model,embedding,backoff).once.unsafeRunSync())
    val idle=(System.nanoTime()-recordedAt).nanos
    assertEquals(f.failureStage(receipt.jobId),Some(IndexingStage.Annotation))
    assert(idle>=backoff.delay,s"worker lane resumed $idle after the failure was recorded")
  }
  List(IndexingStage.Annotation,IndexingStage.Embedding).foreach { failureStage =>
    onStore(s"BG/GoodCommunication: durable current-policy prefix survives later $failureStage failure and a fresh worker/archive connection") { f =>
      val archive=f.opened()
      val values=(0 until 160).map(i => "user"->s"${if(i<64) 'a' else if(i<128) 'b' else 'c'}$i").toList
      val receipt=archive.ingest("a",request(values)); val annotations=ListBuffer.empty[Char]; val embedded=ListBuffer.empty[String]; var failed=false
      val model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
          val label=window.fragments.head.text.head; annotations+=label
          if(failureStage==IndexingStage.Annotation && label=='b' && !failed) { failed=true; throw DomainError("model-timeout","model deadline exceeded") }
          one(window,previous)
        }
      }
      val embedding=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
          embedded++=text
          if(failureStage==IndexingStage.Embedding && text.head=="b64" && !failed) { failed=true; throw DomainError("model-timeout","model deadline exceeded") }
          text.map(_ => List(1e-10,-0.0,1.25))
        }
      }
      assert(worker(f,model,embedding).once.unsafeRunSync()); assert(failed)
      assertEquals(archive.session("a",receipt.sessionId).indexedRevision,None)
      assertEquals(f.failureStage(receipt.jobId),Some(failureStage))
      assertEquals(f.evidence(receipt.jobId),WorkerEvidence(1,2,0),"transport failure must not consume a validation rejection")
      assert(worker(f,model,embedding).once.unsafeRunSync())
      assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(1))
      assertEquals(annotations.count(_=='a'),1); assertEquals(embedded.count(_=="a0"),1)
      assertEquals(annotations.count(_=='b'),if(failureStage==IndexingStage.Annotation) 2 else 1)
      assertEquals(embedded.count(_=="b64"),if(failureStage==IndexingStage.Embedding) 2 else 1)
      assertEquals(f.failureStage(receipt.jobId),None)
      assertEquals(f.evidence(receipt.jobId),WorkerEvidence(2,if(failureStage==IndexingStage.Annotation) 4 else 3,0))
    }
  }
  List(16->4,4->16).foreach { (stored,current) =>
    onStore(s"BG/GoodCommunication regression: embedding parts accepted under batch size $stored are discarded and the window is embedded again under $current") { f =>
      val texts=(0 until 40).map(i => s"source-$i").toList; val failedText="source-32"
      def configured(batchSize: Int): Config = f.config.copy(indexing=f.config.indexing.copy(embeddingBatchSize=batchSize))
      val published=ListBuffer.empty[ProblemsPublication]
      // The job's embedding parts where its publication starts: once it has switched, its run's parts are removed.
      val grouped=ListBuffer.empty[Int]
      val archive=new ForwardingArchive(f.opened()) {
        override def publishProblems(c: Claim,p: ProblemRows): Boolean = { grouped+=f.acceptedParts(c.jobId,IndexingStage.Embedding); published+=ProblemsPublication.collect(p); super.publishProblems(c,p) }
      }
      var annotations=0; var failed=false; val batches=ListBuffer.empty[List[String]]
      val model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO { annotations+=1; one(window,previous) }
      }
      val embedding=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
          batches+=text
          if(text.head==failedText && !failed) { failed=true; throw DomainError("model-timeout","model deadline exceeded") }
          text.map(value => List(1.0,value.stripPrefix("source-").toDouble,0.0))
        }
      }
      val receipt=archive.ingest("a",request(texts.map("assistant"->_)))
      assert(worker(archive,configured(stored),model,embedding).once.unsafeRunSync()); assert(failed)
      assertEquals(f.acceptedParts(receipt.jobId,IndexingStage.Embedding),texts.indexOf(failedText)/stored)
      batches.clear(); val log=new WorkerLog
      // Within a budget of exactly the window's pieces: they count once, also when the parts accepted under the other
      // grouping are discarded and the window is embedded again.
      val tight=configured(current).copy(maxIndexingBudgetBytes=IndexingBudget.window(texts.size,0,f.config.embedding.dimensions).toLong)
      assert(worker(archive,tight,model,embedding,ModelFixtures.failureBackoff,log.logger).once.unsafeRunSync())
      assertEquals(batches.toList,texts.grouped(current).toList,"the window is embedded again, under the current batch size")
      assertEquals(grouped.toList,List(texts.grouped(current).size),"no part of the other grouping remains where the publication starts")
      assertEquals(f.acceptedParts(receipt.jobId,IndexingStage.Embedding),0,"the published run's embedding parts are removed after its switch")
      assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(1)); assertEquals(annotations,1)
      val audit=log.lines.filter(_.startsWith("accepted work discarded")); assertEquals(audit.size,1)
      assert(audit.head.matches(s"accepted work discarded jobId=${receipt.jobId} fence=[0-9]+ windowOrdinal=0 totalWindows=1 stage=embedding discardedParts=${texts.indexOf(failedText)/stored} currentParts=${texts.grouped(current).size} embeddingBatchSize=$current"),audit.head)
      archive.ingest("b",request(texts.map("assistant"->_)))
      assert(worker(archive,configured(current),model,embedding).once.unsafeRunSync())
      assertEquals(published.size,2)
      assertEquals(published(0).chunks.map(c => (c.chunk.text,c.vector)),published(1).chunks.map(c => (c.chunk.text,c.vector)),"the clean run under the current batch size publishes the same vectors")
    }
  }
  // A claim the store fails, whatever the class of its failure: every class with which a store ends a claim's statement.
  List(StorageFailureClass.DeadlineExceeded,StorageFailureClass.Unavailable,StorageFailureClass.Overloaded,StorageFailureClass.LockTimeout,StorageFailureClass.Fault).foreach { failureClass =>
  onStore(s"BG/GoodCommunication regression: a failed claim is logged and the lane claims again after the failure back-off instead of ending the worker (the store's failure: $failureClass)") { f =>
    val config=f.config.copy(indexing=f.config.indexing.copy(annotationSessions=1)); val log=new WorkerLog
    val receipt=f.opened().ingest("a",request(List("user"->"synthetic task")))
    val names=f.failing(StoreFault(StoreOperation.Claim,failureClass,FaultEffect.Refused,1))
    @volatile var claims=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO(one(window,previous))
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
    }
    val outcome=(for {
      published <- Deferred[IO,Unit]
      terminated <- Deferred[IO,OutcomeIO[Nothing]]
      archive=new ForwardingArchive(f.opened()) {
        override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = { claims+=1; super.claim(profiles,scope,lease,large) }
        override def publishProblems(c: Claim,p: ProblemRows): Boolean = { val result=super.publishProblems(c,p); published.complete(()).unsafeRunSync(); result }
      }
      fiber <- worker(archive,config,model,embedding,ModelFixtures.failureBackoff,log.logger).run.guaranteeCase(outcome => terminated.complete(outcome).void).start
      first <- IO.race(terminated.get,published.get).timeout(10.seconds)
      _ <- IO(first.left.foreach(outcome => fail(s"the worker run ended: $outcome")))
      _ <- fiber.cancel.timeout(5.seconds)
      outcome <- terminated.get
    } yield outcome).unsafeRunSync()
    assert(outcome.isCanceled,s"cancellation stops the lane: $outcome")
    assert(claims>=2); assertEquals(f.opened().session("a",receipt.sessionId).indexedRevision,Some(1))
    val failures=log.lines.filter(_.startsWith("job claim failed")); assertEquals(failures.size,1)
    assert(failures.head.matches(s"job claim failed code=worker-fault ${names.pattern} origin=\\S+"),failures.head)
  }}
  onStore("BG/GoodCommunication regression: a job failure that cannot be recorded is logged and the lane keeps indexing instead of ending the worker") { f =>
    val config=f.config.copy(indexing=f.config.indexing.copy(annotationSessions=1)); val log=new WorkerLog
    val failing=f.opened().ingest("a",request(List("user"->"synthetic failing task")))
    val healthy=f.opened().ingest("b",request(List("user"->"synthetic task")))
    val names=f.failing(StoreFault(StoreOperation.Fail,StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    @volatile var records=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
        if(owner=="a") IO.raiseError(DomainError("model-timeout","model deadline exceeded")) else IO(one(window,previous))
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
    }
    val outcome=(for {
      published <- Deferred[IO,Unit]
      terminated <- Deferred[IO,OutcomeIO[Nothing]]
      archive=new ForwardingArchive(f.opened()) {
        override def fail(c: Claim,code: String,stage: IndexingStage): Unit = { records+=1; super.fail(c,code,stage) }
        override def publishProblems(c: Claim,p: ProblemRows): Boolean = { val result=super.publishProblems(c,p); published.complete(()).unsafeRunSync(); result }
      }
      fiber <- worker(archive,config,model,embedding,ModelFixtures.failureBackoff,log.logger).run.guaranteeCase(outcome => terminated.complete(outcome).void).start
      first <- IO.race(terminated.get,published.get).timeout(10.seconds)
      _ <- IO(first.left.foreach(outcome => fail(s"the worker run ended: $outcome")))
      _ <- fiber.cancel.timeout(5.seconds)
      outcome <- terminated.get
    } yield outcome).unsafeRunSync()
    assert(outcome.isCanceled,s"cancellation stops the lane: $outcome")
    assertEquals(records,1); assertEquals(f.opened().session("b",healthy.sessionId).indexedRevision,Some(1))
    assertEquals(f.failureStage(failing.jobId),None,"nothing was recorded for the failed job: it keeps its lease until it expires")
    val unrecorded=log.lines.filter(_.startsWith("job failure not recorded")); assertEquals(unrecorded.size,1)
    assert(unrecorded.head.matches(s"job failure not recorded jobId=${failing.jobId} failureCode=model-timeout code=worker-fault ${names.pattern} origin=\\S+"),unrecorded.head)
  }
  onStore("BG/GoodCommunication regression: a model-telemetry invariant still ends the worker run instead of being contained") { f =>
    val config=f.config.copy(indexing=f.config.indexing.copy(annotationSessions=1))
    val receipt=f.opened().ingest("a",request(List("user"->"synthetic task")))
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO.raiseError(DomainError("model-telemetry-invariant","synthetic telemetry invariant"))
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("no embedding"))
    }
    val ended=worker(f.opened(),config,model,embedding).run.attempt.timeout(10.seconds).unsafeRunSync()
    assertEquals(ended.left.map { case error: DomainError => error.code; case error => error.toString },Left("model-telemetry-invariant"))
    assertEquals(f.failureStage(receipt.jobId),None,"nothing is recorded for the job")
  }
  onStore("a fatal failure stops every lane, joins the other dispatch's cancellation and leaves both attempts leased") { f =>
    val config=f.config.copy(indexing=f.config.indexing.copy(annotationSessions=2))
    val archive=f.opened()
    val jobs=List("a","b").map(owner => archive.ingest(owner,request(List("user"->s"task $owner"))).jobId)
    val fatal=DomainError("model-telemetry-invariant","synthetic invariant")
    val (ended,joined)=(for {
      entered <- Deferred[IO,Unit]
      cancelled <- Deferred[IO,Unit]
      model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          if(owner=="a") (entered.complete(()) *> IO.never[ProblemPassages.Decision]).onCancel(cancelled.complete(()).void)
          else entered.get *> IO.raiseError(fatal)
      }
      stopped <- worker(archive,config,model,ClaimOrderFixtures.embedder).run.attempt.timeout(10.seconds)
      joined <- cancelled.tryGet
    } yield (stopped,joined)).unsafeRunSync()
    assert(ended.left.exists(_ eq fatal),s"the lane's fatal error, unchanged: $ended")
    assertEquals(joined,Some(()))
    jobs.foreach { job =>
      assertEquals(f.evidence(job),WorkerEvidence(1,1,0))
      assertEquals(f.job(job).state,JobState.Running)
      assertEquals(f.failureStage(job),None)
    }
  }
  onStore("a refused reservation stops the guarded HTTP call and finishes its telemetry as failed; the next claim dispatches normally") { f =>
    val config=f.config
    val id=f.archive.ingest("a",request(List("user"->"synthetic task"))).jobId
    f.failing(StoreFault(StoreOperation.ReserveAnnotation,StorageFailureClass.LockTimeout,FaultEffect.Refused,1))
    val archive=f.opened()
    val decision=ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),ProblemPassages.Point(1,0))))
    val reply=ProblemPassageFixtures.envelope(CheckpointJson.decision(decision).noSpaces,"stop")
    val clock=new ModelTelemetryClock { def read: IO[ModelTelemetryTime] = IO.pure(ModelTelemetryTime(0L,java.time.Instant.EPOCH)) }
    val (before,after)=(for {
      dispatched <- cats.effect.Ref.of[IO,Int](0)
      telemetry <- ModelTelemetry.make(clock)
      admission <- ModelAdmission.make(config.indexing)
      app: org.http4s.HttpApp[IO]=cats.data.Kleisli(_ => dispatched.update(_+1).as(org.http4s.Response[IO](org.http4s.Status.Ok).withEntity(reply.noSpaces)))
      http=new ModelHttp(org.http4s.client.Client.fromHttpApp(app),telemetry,admission,ModelFixtures.marks)
      lane=WorkerFixture(archive,new OpenAIProblemPassageAnnotator(http,config),ModelFixtures.embedder(http,config),config,
        IndexProfileCatalog.current(config),admission,new WorkerLog().logger,ModelFixtures.failureBackoff,ModelFixtures.snapshots)
      once=for {
        claimed <- lane.once
        count <- dispatched.get
        usage <- telemetry.snapshot("a").map(_.samples.find(_.purpose==ModelWorkload.IndexAnnotation).get)
        spent <- IO.blocking(f.evidence(id))
      } yield (claimed,count,usage.inFlight,usage.finishedCalls,usage.failedCalls,spent)
      first <- once
      second <- once
    } yield (first,second)).unsafeRunSync()
    assertEquals(before,(true,0,0,1L,1L,WorkerEvidence(1,0,0)))
    assertEquals(after,(true,1,0,2L,1L,WorkerEvidence(2,1,0)))
    assertEquals(f.job(id).state,JobState.Complete)
  }
  onStore("BG/GoodCommunication regression: a fatal domain error raised while recording a job failure still ends the worker run") { f =>
    val config=f.config.copy(indexing=f.config.indexing.copy(annotationSessions=1))
    f.opened().ingest("a",request(List("user"->"synthetic task")))
    val archive=new ForwardingArchive(f.opened()) {
      override def fail(c: Claim,code: String,stage: IndexingStage): Unit = throw DomainError("internal","synthetic invariant while recording")
    }
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO.raiseError(DomainError("model-timeout","model deadline exceeded"))
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("no embedding"))
    }
    val ended=worker(archive,config,model,embedding).run.attempt.timeout(10.seconds).unsafeRunSync()
    assertEquals(ended.left.map { case error: DomainError => error.code; case error => error.toString },Left("internal"))
  }
  onStore("BG/GoodCommunication: partial embedding batches commit individually and only the failed batch is recomputed") { f =>
    val archive=f.opened(); val receipt=archive.ingest("a",request((0 until 40).map(i => "assistant"->s"source-$i").toList))
    var annotations=0; var failed=false; val embedded=ListBuffer.empty[String]
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO { annotations+=1; one(window,previous) }
    }
    val failedText=s"source-${f.config.indexing.embeddingBatchSize}"
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
        embedded++=text
        if(text.head==failedText && !failed) { failed=true; throw DomainError("model-timeout","model deadline exceeded") }
        text.map(_ => List(1e-10,-0.0,1.25))
      }
    }
    assert(worker(f,model,embedding).once.unsafeRunSync()); assert(failed)
    assert(worker(f,model,embedding).once.unsafeRunSync())
    assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(1)); assertEquals(annotations,1)
    assertEquals(embedded.count(_=="source-0"),1); assertEquals(embedded.count(_==failedText),2)
  }
  // Each window's first answer stops short: at a fragment boundary with annotation continuations off (rejected as before
  // ANNOT2), inside its first fragment with them on (a boundary stop would be kept).
  List(false,true).foreach { continuations => onStore(s"BG/GoodCommunication regression: independent invalid windows do not spend a session-wide five-failure budget (annotationContinuations=$continuations)") { f =>
    val archive=f.opened(); val windows=7; val config=ModelFixtures.continuations(f.config,continuations)
    val stop=if(continuations) ProblemPassages.Point(0,1) else ProblemPassages.Point(1,0)
    val receipt=archive.ingest("a",request((0 until windows*ProblemPassages.maximumWindowFragments).map(i => "user"->s"synthetic source $i").toList))
    val calls=scala.collection.mutable.Map.empty[Int,Int]
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        val ordinal=window.fragments.head.messagePosition/ProblemPassages.maximumWindowFragments
        val count=calls.getOrElse(ordinal,0)+1; calls(ordinal)=count
        if(count==1) ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),stop)))
        else one(window,previous)
      }
    }
    val embedded=ListBuffer.empty[String]
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO { embedded++=text; text.map(_ => List(1.0,0.0,0.0)) }
    }
    (0 until windows+1).foreach(_ => worker(f.opened(),config,model,embedding).once.unsafeRunSync())
    assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(1),"a progressing source must not fail after five independent invalid windows")
    assertEquals(calls.values.toList.sorted,List.fill(windows)(2))
    assertEquals(f.evidence(receipt.jobId),WorkerEvidence(1,windows*2,windows))
    assertEquals(embedded.toList.distinct.size,windows*ProblemPassages.maximumWindowFragments)
    assertEquals(embedded.size,embedded.distinct.size,"accepted prefix embeddings must not be repeated")
  }}
  onStore("BG/GoodCommunication regression: annotation attempts are bounded across fresh workers, not multiplied by job claims") { f =>
    val archive=f.opened(); val receipt=archive.ingest("a",request(List("user"->"synthetic task"))); var calls=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO { calls+=1; throw DomainError("model-output/truncated","synthetic truncation") }
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("invalid annotation must not embed"))
    }
    assert(worker(f,model,embedding).once.unsafeRunSync())
    assertEquals(archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300),None,"exhaustion must be terminal, not another queued claim")
    (0 until 5).foreach(_ => assert(!worker(f,model,embedding).once.unsafeRunSync()))
    assertEquals(f.evidence(receipt.jobId),WorkerEvidence(1,5,5))
    assertEquals(calls,5,"reclaiming the job must not multiply the per-window provider-call bound")
    assertEquals(archive.session("a",receipt.sessionId).indexedRevision,None)
    assertEquals(f.failureStage(receipt.jobId),Some(IndexingStage.Annotation))
  }
  onStore("BG/GoodCommunication regression: supersession during invalid output prevents another authorization or provider call") { f =>
    val archive=f.opened(); val original=request(List("user"->"synthetic task")); val receipt=archive.ingest("a",original); var calls=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        calls+=1; f.rebuild("a")
        ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),ProblemPassages.Point(0,1))))
      }
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("stale output must not embed"))
    }
    assert(worker(f,model,embedding).once.unsafeRunSync()); assertEquals(calls,1)
    assertEquals(archive.session("a",receipt.sessionId).indexedRevision,None)
    assertEquals(f.failureStage(receipt.jobId),None)
  }
  onStore("BG/GoodCommunication regression: corrupt accepted annotation fails internally instead of entering a provider retry loop") { f =>
    val archive=f.opened(); archive.ingest("a",request(List("user"->"synthetic task")))
    val claim=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    val window=ProblemPassages.Source(claim.messages.decoded).next(ProblemPassages.SourceCursor.start).get
    val key=IndexCheckpoints.key(claim,IndexingStage.Annotation,0,0,ProblemPassages.identity,Json.arr(window.sourceJson,Json.Null))
    val corrupt=ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),ProblemPassages.Point(0,1))))
    archive.checkpoint(claim,key,CheckpointJson.decision(corrupt)); archive.fail(claim,"model-timeout",IndexingStage.Annotation)
    var calls=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO { calls+=1; one(window,previous) }
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("corrupt accepted output must not embed"))
    }
    assertEquals(intercept[DomainError](worker(f,model,embedding).once.unsafeRunSync()).code,"internal")
    assertEquals(calls,0)
    assertEquals(f.evidence(claim.jobId),WorkerEvidence(2,0,0))
  }
  List(false,true).foreach { reservationFailure =>
    onStore(s"BG/GoodCommunication regression: an unknown ${if(reservationFailure) "reservation" else "rejection"} commit outcome releases the claim instead of locally replaying") { f =>
      val archive=f.opened(); val receipt=archive.ingest("a",request(List("user"->"synthetic task"))); var calls=0; val log=new WorkerLog
      // The store's first reservation (rejection) takes effect and is reported failed, in a class that is not transient.
      val names=f.failing(StoreFault(if(reservationFailure) StoreOperation.ReserveAnnotation else StoreOperation.RejectAnnotation,StorageFailureClass.Fault,FaultEffect.Lost,1))
      val model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
          calls+=1
          if(!reservationFailure && calls==1) ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),ProblemPassages.Point(0,1))))
          else one(window,previous)
        }
      }
      val embedding=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
      }
      assert(worker(f.opened(),f.config,model,embedding,ModelFixtures.failureBackoff,log.logger).once.unsafeRunSync())
      val interrupted=log.lines.filter(_.startsWith("job failed")); assertEquals(interrupted.size,1)
      assert(interrupted.head.matches(s"job failed jobId=${receipt.jobId} code=worker-fault ${names.pattern} origin=\\S+ reason=unknown httpStatus=unavailable"),interrupted.head)
      assertEquals(calls,if(reservationFailure) 0 else 1,"uncertain commit must not enter a local provider retry")
      assertEquals(f.evidence(receipt.jobId),WorkerEvidence(1,1,if(reservationFailure) 0 else 1))
      assertEquals(archive.session("a",receipt.sessionId).indexedRevision,None)
      assert(worker(f,model,embedding).once.unsafeRunSync())
      assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(1))
      assertEquals(f.evidence(receipt.jobId),WorkerEvidence(2,2,if(reservationFailure) 0 else 1))
    }
  }
  onStore("a storage failure in an attempt that is not transient, a lock wait that ran out, is recorded as any failure: the attempt stays charged and the next claim completes") { f =>
    val archive=f.opened(); val receipt=archive.ingest("a",request(List("user"->"synthetic task"))); var calls=0; val log=new WorkerLog
    val names=f.failing(StoreFault(StoreOperation.ReserveAnnotation,StorageFailureClass.LockTimeout,FaultEffect.Refused,1))
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO { calls+=1; one(window,previous) }
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
    }
    assert(worker(f.opened(),f.config,model,embedding,ModelFixtures.failureBackoff,log.logger).once.unsafeRunSync())
    assertEquals(calls,0,"no call without its authorization")
    assertEquals(f.evidence(receipt.jobId),WorkerEvidence(1,0,0),"the refused reservation left nothing")
    assertEquals(f.failureStage(receipt.jobId),Some(IndexingStage.Annotation)); assertEquals(archive.session("a",receipt.sessionId).indexedRevision,None)
    val failed=log.lines.filter(_.startsWith("job failed")); assertEquals(failed.size,1)
    assert(failed.head.matches(s"job failed jobId=${receipt.jobId} code=worker-fault ${names.pattern} origin=\\S+ reason=unknown httpStatus=unavailable"),failed.head)
    assert(worker(f,model,embedding).once.unsafeRunSync())
    assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(1)); assertEquals(calls,1)
    assertEquals(f.evidence(receipt.jobId),WorkerEvidence(2,1,0))
  }
  onStore("BG/GoodCommunication specified: Historian role and normalized summary reach the unchanged annotation and embedding pipeline") { f =>
    val archive=f.opened(); val original=HistorianFixtures.snapshot(); val receipt=archive.ingest("a",original)
    var annotations=0; val embedded=ListBuffer.empty[String]
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        annotations+=1; assertEquals(window.fragments.map(_.role).distinct,Vector("historian"))
        assertEquals(window.fragments.map(_.text).mkString,original.messages.head.text)
        one(window,previous)
      }
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO { embedded++=text; text.map(_ => List(1.0,0.0,0.0)) }
    }
    assert(worker(f,model,embedding).once.unsafeRunSync()); assertEquals(annotations,1)
    assertEquals(embedded.mkString,original.messages.head.text)
    assertEquals(archive.session("a",receipt.sessionId).indexedRevision,Some(1))
  }
  onStore("BG/GoodCommunication: long bootstrap and context-only source publish truthfully without any embedding call") { f =>
    val archive=f.opened(); val receipt=archive.ingest("a",request(List.fill(130)("system"->"synthetic runtime context")))
    var annotations=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        annotations+=1; assertEquals(previous,None)
        ProblemPassages.Decision(Vector(ProblemPassages.Part.context(ProblemPassages.Point(0,0),window.terminal)))
      }
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("context must not embed"))
    }
    assert(worker(f,model,embedding).once.unsafeRunSync()); assertEquals(annotations,3)
    val info=archive.session("a",receipt.sessionId); assertEquals(info.indexedRevision,Some(1)); assert(info.view.generationId.nonEmpty)
  }
  onStore("BG/GoodCommunication: five exact truncations remain local attempts and the persisted failure stage is annotation") { f =>
    val archive=f.opened(); val receipt=archive.ingest("a",request(List("developer"->"genuine task"))); var calls=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO { calls+=1; throw DomainError("model-output/truncated","synthetic truncation") }
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("unexpected embedding"))
    }
    assert(worker(f,model,embedding).once.unsafeRunSync()); assertEquals(calls,5)
    assertEquals(archive.session("a",receipt.sessionId).indexedRevision,None); assertEquals(f.failureStage(receipt.jobId),Some(IndexingStage.Annotation))
  }
}
final class DummyContextWorkerRecoveryTest extends ContextWorkerRecoveryContract(Store.Memory) {
  onStore("BG/GoodCommunication regression: one large job runs at a time; another large job stays queued while lanes take small ones") { f =>
    val config=f.config.copy(indexing=f.config.indexing.copy(annotationSessions=2))
    def large(owner: String): IngestRequest = request((0 to LargeJobs.windows*ProblemPassages.maximumWindowFragments).map(i => "user"->s"$owner message $i").toList)
    val first=f.opened().ingest("a",large("a")); val second=f.opened().ingest("b",large("b"))
    (for {
      blocked <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      skipped <- Deferred[IO,Unit]
      published <- cats.effect.Ref.of[IO,Int](0)
      both <- Deferred[IO,Unit]
      archive=new ForwardingArchive(f.opened()) {
        override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = {
          if(large==LargeJobs.Skipped && blocked.tryGet.unsafeRunSync().nonEmpty) skipped.complete(()).unsafeRunSync()
          super.claim(profiles,scope,lease,large)
        }
        override def publishProblems(c: Claim,p: ProblemRows): Boolean = {
          val result=super.publishProblems(c,p)
          if(published.updateAndGet(_+1).unsafeRunSync()==2) both.complete(()).unsafeRunSync()
          result
        }
      }
      model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          (if(previous.isEmpty) blocked.complete(()) *> release.get else IO.unit).as(one(window,previous))
      }
      embedding=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
      }
      fiber <- worker(archive,config,model,embedding).run.start
      _ <- blocked.get.timeout(10.seconds)
      _ <- skipped.get.timeout(10.seconds)
      _ <- IO(assertEquals(List(first,second).map(receipt => f.evidence(receipt.jobId).claims).sorted,List(0,1),"the other large job is deferred without an attempt and then passed by"))
      _ <- release.complete(())
      _ <- both.get.timeout(30.seconds)
      _ <- fiber.cancel
    } yield ()).unsafeRunSync()
    assertEquals(f.opened().session("a",first.sessionId).indexedRevision,Some(1)); assertEquals(f.opened().session("b",second.sessionId).indexedRevision,Some(1))
  }
  onStore("large lanes under claimOrder source-id: with indexing.largeLanes 2 two large jobs stand in their first windows at once; the third is deferred without an attempt and passed by while they stand; released, all three are published") { f =>
    val config=f.config.copy(indexing=f.config.indexing.copy(annotationSessions=3,largeLanes=2))
    def large(owner: String): IngestRequest = request((0 to LargeJobs.windows*ProblemPassages.maximumWindowFragments).map(i => "user"->s"$owner message $i").toList)
    val owners=List("a","b","c")
    val receipts=owners.map(owner => owner -> f.opened().ingest(owner,large(owner))).toMap
    def attempts: Map[String,Int] = receipts.map((owner,receipt) => owner -> f.evidence(receipt.jobId).claims)
    (for {
      standing <- cats.effect.Ref.of[IO,Set[String]](Set.empty)
      deferred <- cats.effect.Ref.of[IO,Set[UUID]](Set.empty)
      passed <- cats.effect.Ref.of[IO,Int](0)
      release <- Deferred[IO,Unit]
      published <- cats.effect.Ref.of[IO,Int](0)
      all <- Deferred[IO,Unit]
      archive=new ForwardingArchive(f.opened()) {
        override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = {
          val claimed=super.claim(profiles,scope,lease,large)
          if(large==LargeJobs.Skipped && claimed.isEmpty) passed.update(_+1).unsafeRunSync()
          claimed
        }
        override def defer(claim: Claim,total: Int): Boolean = { val result=super.defer(claim,total); deferred.update(_+claim.jobId).unsafeRunSync(); result }
        override def publishProblems(c: Claim,p: ProblemRows): Boolean = {
          val result=super.publishProblems(c,p)
          if(published.updateAndGet(_+1).unsafeRunSync()==owners.size) all.complete(()).unsafeRunSync()
          result
        }
      }
      // Every job stops in its first window until the release.
      model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          (if(previous.isEmpty) standing.update(_+owner) *> release.get else IO.unit).as(one(window,previous))
      }
      embedding=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
      }
      fiber <- worker(archive,config,model,embedding).run.start
      // Each wait is shorter than the suite's bound of a case (30 s), so that a wait that ends by its time says what
      // did not happen; none is the case's subject.
      // Until two jobs stand and the remaining one was deferred, or all three stand (which the assertion below refuses).
      settled=for { stood <- standing.get; gave <- deferred.get } yield (stood,owners.filterNot(stood).map(receipts(_).jobId).forall(gave))
      state <- (IO.sleep(20.millis) *> settled).iterateUntil((stood,rest) => stood.size==owners.size || (stood.size==2 && rest))
        .timeoutTo(10.seconds,settled.flatMap((stood,_) => IO.raiseError(new AssertionError(s"two large jobs did not come to stand in their first windows with the third deferred: standing $stood, attempts $attempts"))))
      stood=state._1
      _ <- IO(assertEquals(stood.size,2,s"no more than indexing.largeLanes large jobs run at once: $stood"))
      // A lane without a permit claims again and passes the deferred job by.
      seen <- passed.get
      _ <- (IO.sleep(20.millis) *> passed.get).iterateUntil(_>seen).timeoutTo(10.seconds,IO.raiseError(new AssertionError("no lane without a permit claimed again while two large jobs stood")))
      _ <- IO(assertEquals(owners.map(owner => (stood(owner),attempts(owner))).sorted,List((false,0),(true,1),(true,1)),"the two that stand are charged one attempt each; the third was deferred without one and is passed by"))
      _ <- standing.get.map(now => assertEquals(now,stood,"the third has not reached a window"))
      _ <- release.complete(())
      _ <- all.get.timeoutTo(20.seconds,published.get.flatMap(count => IO.raiseError(new AssertionError(s"released, $count of ${owners.size} large jobs were published"))))
      _ <- fiber.cancel
    } yield ()).unsafeRunSync()
    owners.foreach(owner => assertEquals(f.opened().session(owner,receipts(owner).sessionId).indexedRevision,Some(1),owner))
  }
}
final class PostgresContextWorkerRecoveryTest extends ContextWorkerRecoveryContract(Store.Postgres) {
  private def onDatabase(name: String)(body: IORuntime ?=> (Config,Database,PostgresArchive) => Unit): Unit = name in {
    (adapter: StoreAdapter,runtime: IORuntime) => scoped(adapter.caseBound(defaultBound)) {
      CurrentIndexDatabase.withDatabase(body(using runtime))
    }
  }
  onDatabase("BG/GoodCommunication regression: a corrupt accepted embedding part stays an internal fault that ends the worker run and is never discarded with its window") { (config,db,archive) =>
    val texts=(0 until 40).map(i => s"source-$i").toList; var failed=false; var calls=0
    val model=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO(one(window,previous))
    }
    val embedding=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
        calls+=1
        if(text.head=="source-32" && !failed) { failed=true; throw DomainError("model-timeout","model deadline exceeded") }
        text.map(_ => List(1.0,0.0,0.0))
      }
    }
    val receipt=archive.ingest("a",request(texts.map("assistant"->_)))
    assert(worker(archive,config,model,embedding).once.unsafeRunSync()); assert(failed)
    def parts: Int = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding'",receipt.jobId)(_.getInt(1)).get)
    assertEquals(parts,32/config.indexing.embeddingBatchSize)
    db.transaction(c => Sql.exec(c,"UPDATE ch_index_checkpoints SET value='[[1.0,2.0,3.0]]' WHERE job_id=? AND stage='Embedding' AND part=1",receipt.jobId)); calls=0
    val regrouped=config.copy(indexing=config.indexing.copy(embeddingBatchSize=4))
    val ended=worker(archive,regrouped,model,embedding).run.attempt.timeout(10.seconds).unsafeRunSync()
    assertEquals(ended.left.map { case error: DomainError => error.code; case error => error.toString },Left("internal"))
    assertEquals(parts,32/config.indexing.embeddingBatchSize,"the corrupt part and its window are kept for inspection"); assertEquals(calls,0)
    assertEquals(db.transaction(c => Sql.one(c,"SELECT state FROM ch_jobs WHERE id=?",receipt.jobId)(_.getString(1))),Some("Running"),"the job keeps its lease until it expires")
  }
}
