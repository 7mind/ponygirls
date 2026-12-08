package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.nio.file.{Files,Path}
import java.sql.{DriverManager,SQLException}
import java.util.UUID
import java.util.concurrent.{Callable,Executors,TimeUnit}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.util.Using

/** What the cases of an embedding part's retention arrange beside WindowReuseFixtures' sources and scripted models
  * (short messages, one piece each, 64 to a window). */
object EmbeddingPartFixtures {
  /** An archive whose worker stops after its switch: the retirement it asks for is not made (what a crash between the
    * two leaves, and what the release before this one left of every run), and the claims it asked it for are kept. */
  final class Unretired(delegate: SessionArchive) extends ForwardingArchive(delegate) {
    val switched=ListBuffer.empty[Claim]
    override def retire(c: Claim): Unit = { switched+=c; () }
  }
}
/** What is kept of embedding parts, on both stores (IndexCheckpoints, ''What is kept''; SessionArchive.retire;
  * StorageMaintenance.retire): a case for each situation of a job and its run, by the stored rows that decide it. A
  * part that is kept is found again after the worker's removal for the claim, where there is one, and a pass of the
  * maintenance's, and its job then finishes without an embedding request for it; a part that may go is gone after
  * them, and the decisions of its run are not. By what a store's hooks count of a job's accepted parts and of its
  * run's references (ContractStore.acceptedParts, references), what the models are asked and what a reader reads. The
  * sources: 202 messages are windows of 64, 64, 64 and 10 pieces, 13 embedding parts of at most 16; 272 are windows of
  * 64, 64, 64, 64 and 16, 17 parts. The rows of the release before this one (an embedding part taken by reference),
  * the locks, the bounds, the index and the operator's script are the PostgreSQL leg's own. */
abstract class EmbeddingPartRetirementContract(adapter: StoreAdapter) extends munit.FunSuite {
  import EmbeddingPartFixtures.*
  import WindowReuseFixtures.{Annotator,Vectors,messages,request}
  override val munitTimeout=adapter.caseBound(2.minutes)
  protected val (windows,parts)=(4,13)
  /** Full publications: a run of an appended revision walks every window (an incremental one starts at its parent's cut). */
  protected def whole: Config = { val base=Fixtures.config(); base.copy(indexing=base.indexing.copy(incrementalPublication=false)) }
  /** What a store keeps of decisions, as its hooks tell it: of every job its accepted decisions and its current run's
    * references to decisions. */
  protected def decisions(store: ContractStore): List[String] = store.queue.rows.map(_.job.id).sortBy(_.toString).map { job =>
    s"$job ${store.acceptedParts(job,IndexingStage.Annotation)} ${store.references(job).filter(_._1._1==IndexingStage.Annotation).toList.sortBy(_._1._2)}"
  }
  /** One store with its scripted models: a worker, and a worker that stops after its switch. */
  protected final class Scene(val store: ContractStore) {
    val archive: SessionArchive = store.archive
    val config: Config = store.config
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val unretired=new Unretired(archive)
    private val worker=ModelFixtures.worker(archive,annotator,vectors,config,new WorkerLog().logger)
    private val stopping=ModelFixtures.worker(unretired,annotator,vectors,config,new WorkerLog().logger)
    /** One attempt of the worker. */
    def once(): Unit = assert(worker.once.unsafeRunSync(),"no job to claim")
    /** One attempt of the worker that stops after its switch: its run's parts stay. Returns the claim it switched under. */
    def crashed(): Claim = { val before=unretired.switched.size; assert(stopping.once.unsafeRunSync(),"no job to claim"); assertEquals(unretired.switched.size,before+1,"the attempt switched"); unretired.switched.last }
    /** The model calls made by `body`: (annotation, embedding). */
    def calls(body: => Unit): (Int,Int) = { annotator.calls.set(0); vectors.calls.set(0); body; (annotator.calls.get,vectors.calls.get) }
    /** The job's accepted parts of every run: (decisions, embedding parts). */
    def accepted(job: UUID): (Int,Int) = (store.acceptedParts(job,IndexingStage.Annotation),store.acceptedParts(job,IndexingStage.Embedding))
    def state(job: UUID): JobState = store.job(job).state
    def claim(): Claim = archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).getOrElse(fail("no job to claim"))
    def ingested(values: List[Message]): IngestReceipt = archive.ingest("a",request(values))
    def appended(session: UUID,values: List[Message],revision: Int): IngestReceipt = archive.ingest("a",request(values,Some(store.headSnapshot("a",session).source),revision))
    /** The store's time moves to the end of the job's hold, or past the end of its lease. */
    def due(job: UUID): Unit = store.advance(store.job(job).until.fold(Duration.Zero)(end => java.time.Duration.between(store.now,end).toNanos.nanos.max(Duration.Zero))+1.second)
    /** An attempt that accepts every window and is stopped by the store in its publication, at the part that stages
      * the piece `piece` (a root's first one, unless said): the job is held, its staged generation and all its parts stay. */
    def stoppedInPublication(job: UUID,piece: Int=0): Unit = {
      store.failing(StoreFault(StoreOperation.StagePieces(piece),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
      once()
      val record=store.job(job)
      assertEquals((record.state,record.error,store.staged(job).nonEmpty),(JobState.Queued,Some(Jobs.transientCode),true))
    }
    /** An attempt that stops at its sixth embedding part: the first window's four parts and one of the second's are
      * accepted, and the job is queued again. */
    def stoppedAtSixthPart(job: UUID): Unit = { val before=accepted(job)._2; vectors.failAfter(5); once(); assertEquals((state(job),accepted(job)._2-before),(JobState.Queued,5)) }
    /** The job, Queued, is held for a day: no claim takes it, so the worker's next attempt is of another job. */
    def aside(job: UUID): Unit = store.plant(job)(row => row.copy(until=Some(store.now.plusSeconds(86400))))
    /** Every removal a store makes: the worker's for each of `claims`, then a pass of the maintenance's. Whatever it
      * removes, it changes no decision and no reference to one. */
    def removal(claims: Claim*): Unit = {
      val before=decisions(store)
      claims.foreach(archive.retire)
      store.maintenance.retire.unsafeRunSync()
      assertEquals(decisions(store),before,"a removal changes no decision and no reference to a decision")
    }
    def view(session: UUID): ContentView = archive.session("a",session).view
    def read(session: UUID): PublicationFixtures.Content = PublicationFixtures.content(store,"a",session,view(session))
  }
  protected def scene(config: Config)(run: Scene => Unit): Unit = adapter.store(config)(store => run(new Scene(store)))
  private def scene(run: Scene => Unit): Unit = scene(Fixtures.config())(run)

  test("after a start under another embedding space the job that it ended and the job that had failed at its source's head have another run: the removal takes the embedding parts of their earlier runs and none of their decisions") { scene { s => import s.*
    // Failed at its head with embedding parts, which are kept while its owner may retry it under the same run.
    val failed=ingested(messages(0,202)); stoppedAtSixthPart(failed.jobId)
    archive.fail(claim(),IndexingBudget.exceededCode)
    // Unfinished, with embedding parts of its run.
    val unfinished=ingested(messages(0,202)); stoppedAtSixthPart(unfinished.jobId)
    removal()
    assertEquals(List(failed,unfinished).map(receipt => (state(receipt.jobId),accepted(receipt.jobId))),List((JobState.Failed,(2,5)),(JobState.Queued,(2,5))))
    val runs=List(failed,unfinished).map(receipt => store.run(receipt.jobId))
    // The start (the specification of a change of the embedding space, U7.R4): no claim reads those runs again.
    val changed=store.under(EmbeddingSpaceCases.space(config,"space-2"))
    assertEquals(List(failed,unfinished).map(receipt => changed.job(receipt.jobId).error),List(Some(IndexingBudget.exceededCode),Some("embedding-space-superseded")))
    assert(List(failed,unfinished).map(receipt => changed.run(receipt.jobId)).zip(runs).forall(_!=_),"both jobs have another run")
    assertEquals(List(failed,unfinished).map(receipt => accepted(receipt.jobId)),List((2,5),(2,5)),"the start removes no accepted work itself")
    removal()
    assertEquals(List(failed,unfinished).map(receipt => accepted(receipt.jobId)),List((2,0),(2,0)))
    // U7.R14, U7.R30: the removal took the embedding parts of the run that the session's new job continues and none
    // of its decisions. That job takes the two decisions which the ended run had accepted, asks the annotation model
    // for the other two windows, and embeds every part itself.
    def taken(from: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = Map((IndexingStage.Annotation,0,0)->(from,0,0),(IndexingStage.Annotation,1,0)->(from,1,0))
    val next=ModelFixtures.worker(changed.archive,annotator,vectors,changed.config,new WorkerLog().logger)
    assertEquals(calls(assert(next.once.unsafeRunSync(),"no job to claim")),(2,13))
    val embedding=EmbeddingSpaceJobCases.job(changed,unfinished.sessionId)
    assertEquals((changed.job(embedding).state,changed.references(embedding)),(JobState.Complete,taken(unfinished.jobId)))
    // The failure that the start carried: once its owner retries it, it takes what the failed run had accepted alike.
    val carried=EmbeddingSpaceJobCases.job(changed,failed.sessionId)
    changed.retry(carried)
    assertEquals(calls(assert(next.once.unsafeRunSync(),"no job to claim")),(2,13))
    assertEquals((changed.job(carried).state,changed.references(carried)),(JobState.Complete,taken(failed.jobId)))
  }}

  test("N12: a job that embeds a session again under another embedding space reads no embedding part of the run that it continues: it embeds every piece itself and records no reference to a part, and that run's parts stay as they were until the removal takes them") { scene { s => import s.*
    val unfinished=ingested(messages(0,202)); stoppedAtSixthPart(unfinished.jobId)
    val changed=store.under(EmbeddingSpaceCases.space(config,"space-2"))
    assertEquals(accepted(unfinished.jobId),(2,5))
    val next=ModelFixtures.worker(changed.archive,annotator,vectors,changed.config,new WorkerLog().logger)
    assertEquals(calls(assert(next.once.unsafeRunSync(),"no job to claim")),(2,13),"the two windows that the ended run had not decided, and every embedding part")
    val embedding=EmbeddingSpaceJobCases.job(changed,unfinished.sessionId)
    assertEquals((changed.job(embedding).state,changed.references(embedding).keySet.map(_._1)),(JobState.Complete,Set(IndexingStage.Annotation)))
    assertEquals(accepted(unfinished.jobId),(2,5),"the parts of the ended run were not touched")
    removal()
    assertEquals(accepted(unfinished.jobId),(2,0))
  }}

  test("U7.R14, U7.R30: a session whose embedding space changed twice before a job of it finished: the removal takes the embedding parts of each run that its job continues, once that run has ended, and none of its decisions; the job of the third profile takes the decisions of the first profile's run, which the second profile's run held by reference, sends no request for them, and embeds every piece itself") { scene { s => import s.*
    val unfinished=ingested(messages(0,202)); stoppedAtSixthPart(unfinished.jobId)
    def taken(from: UUID): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] = Map((IndexingStage.Annotation,0,0)->(from,0,0),(IndexingStage.Annotation,1,0)->(from,1,0))
    // The job of the second profile stops at its sixth part too: it holds the two decisions by reference, and five
    // embedding parts of its own.
    val middle=store.under(EmbeddingSpaceCases.space(config,"space-2"))
    val second=EmbeddingSpaceJobCases.job(middle,unfinished.sessionId)
    val stopping=ModelFixtures.worker(middle.archive,annotator,vectors,middle.config,new WorkerLog().logger)
    vectors.failAfter(5)
    assertEquals(calls(assert(stopping.once.unsafeRunSync(),"no job to claim")),(0,5))
    assertEquals((middle.job(second).state,middle.references(second),accepted(unfinished.jobId),accepted(second)),(JobState.Queued,taken(unfinished.jobId),(2,5),(0,5)))
    val held=middle.run(second)
    removal()
    assertEquals((accepted(unfinished.jobId),accepted(second)),((2,0),(0,5)),"the first run has ended, and the second has not")
    val last=store.under(EmbeddingSpaceCases.space(config,"space-3"))
    removal()
    assertEquals((accepted(unfinished.jobId),accepted(second)),((2,0),(0,0)))
    // U7.R14: the run of the second profile's job ended at the second start, and the removal took its embedding
    // parts. Its references to the first run's decisions stay, as those decisions do: they are of a run that is no
    // job's any more, and the job of the third profile reads them through the run that it continues. The read of
    // each of the two windows under a claim of that job, as a worker makes it for a window that is not of published
    // content, takes the first run's decision.
    assert(last.run(second)!=held,"the job of the second profile has another run")
    assertEquals((last.references(second,held),last.references(second)),(taken(unfinished.jobId),Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)]))
    val reading=ArchiveStateFixtures.claim(last,"a")
    PublishedDecisionCases.inputs(messages(0,202),"goal").take(2).zipWithIndex.foreach { case ((_,input),index) =>
      last.archive.windowDecision(reading,IndexCheckpoints.annotation(reading,index,input),false) match {
        case WindowDecision.Reused(_) => ()
        case other => fail(s"the decision of window $index was to be taken through the runs that the job continues: $other")
      }
    }
    assertEquals(last.references(reading.jobId),taken(unfinished.jobId))
    // The claim's lease ends: the worker takes the job under the same run.
    last.advance(301.seconds)
    // The job of the third profile continues the second profile's run, which continues the first's.
    val next=ModelFixtures.worker(last.archive,annotator,vectors,last.config,new WorkerLog().logger)
    assertEquals(calls(assert(next.once.unsafeRunSync(),"no job to claim")),(2,13),"the two windows that no run had decided, and every embedding part")
    val third=EmbeddingSpaceJobCases.job(last,unfinished.sessionId)
    assertEquals((last.job(third).state,last.references(third)),(JobState.Complete,taken(unfinished.jobId)))
  }}

  for(stopped <- List("among its windows","in its publication, whose staged generation the maintenance removes meanwhile"))
  test(s"a job that failed at its source's head and may be retried with the same run keeps its embedding parts: stopped $stopped, its retry embeds nothing it had embedded") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    val kept=if(stopped.startsWith("among")) { stoppedAtSixthPart(receipt.jobId); (2,5) } else { stoppedInPublication(receipt.jobId); due(receipt.jobId); (windows,parts) }
    // A terminal failure of its next attempt: Failed at the head, under the same run.
    val failed=claim(); archive.fail(failed,IndexingBudget.exceededCode)
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Failed,kept))
    ArchiveStateFixtures.pass(store); removal(failed)
    assertEquals((accepted(receipt.jobId),store.staged(receipt.jobId)),(kept,None))
    store.retry(receipt.jobId)
    assertEquals(calls(once()),(windows-kept._1,parts-kept._2))
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Complete,(windows,0)))
  }}

  test("a job superseded by a newer revision loses its embedding parts at the maintenance's removal and keeps its decisions, which the newer revision's run takes") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    stoppedAtSixthPart(receipt.jobId)
    val newer=appended(receipt.sessionId,messages(0,203),1)
    assertEquals((store.job(receipt.jobId).error,accepted(receipt.jobId)),(Some(Jobs.supersededRevision),(2,5)),"nothing but a removal takes them")
    removal()
    assertEquals(accepted(receipt.jobId),(2,0))
    // Nothing of revision 1 was published: revision 2 is a root. It takes the two decisions and embeds every piece.
    assertEquals(calls(once()),(2,parts))
    assertEquals((state(newer.jobId),store.references(newer.jobId).keySet),(JobState.Complete,Set((IndexingStage.Annotation,0,0),(IndexingStage.Annotation,1,0))))
  }}

  test("a job that failed for another reason, after which its source got a newer revision, loses its embedding parts: kept while its revision is the head, removed once it is not") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    stoppedAtSixthPart(receipt.jobId)
    val failed=claim(); archive.fail(failed,IndexingBudget.exceededCode)
    removal(failed)
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Failed,(2,5)))
    appended(receipt.sessionId,messages(0,203),1)
    assertEquals((state(receipt.jobId),store.job(receipt.jobId).error),(JobState.Failed,Some(IndexingBudget.exceededCode)),"a Failed job is not written by a newer revision")
    removal(failed)
    assertEquals(accepted(receipt.jobId),(2,0))
  }}

  for(again <- List("the retry of its Complete job","a confirmed owner rebuild"))
  test(s"the earlier run of a job that $again gave another run loses its embedding parts") { scene(whole) { s => import s.*
    val receipt=ingested(messages(0,202))
    crashed()
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Complete,(windows,parts)))
    if(again.startsWith("the retry")) store.retry(receipt.jobId) else store.rebuild("a")
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Queued,(windows,parts)),"the job waits under its new run, and the earlier run's rows stay")
    removal()
    assertEquals(accepted(receipt.jobId),(windows,0))
  }}

  // Full publications: the new run of a retried job walks every window (an incremental one, only those from its cut on).
  for(again <- List("the retry of its Complete job","a confirmed owner rebuild"))
  test(s"the new run that $again gave a job, unfinished, keeps its embedding parts while the earlier run's go, and finishes from them") { scene(whole) { s => import s.*
    val receipt=ingested(messages(0,202))
    val earlier=crashed()
    val rebuilt= !again.startsWith("the retry")
    if(rebuilt) store.rebuild("a") else store.retry(receipt.jobId)
    // The new run stops at its sixth part. A retry's run takes the earlier run's decisions; a rebuild's asks again.
    stoppedAtSixthPart(receipt.jobId)
    val asked=if(rebuilt) 2 else 0
    assertEquals(accepted(receipt.jobId),(windows+asked,parts+5))
    removal(earlier)
    assertEquals(accepted(receipt.jobId),(windows+asked,5),"the earlier run's parts went, the new run's stay")
    assertEquals(calls(once()),(if(rebuilt) windows-asked else 0,parts-5))
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Complete,(if(rebuilt) 2*windows else windows,0)))
  }}

  test("a publication in its phases keeps every embedding part: its job Running under the run that staged its generation, its next attempt publishes without a model call") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    stoppedInPublication(receipt.jobId); due(receipt.jobId)
    val running=claim()
    assertEquals((state(receipt.jobId),store.staged(receipt.jobId).nonEmpty,accepted(receipt.jobId)),(JobState.Running,true,(windows,parts)))
    ArchiveStateFixtures.pass(store); removal(running)
    assertEquals((accepted(receipt.jobId),store.staged(receipt.jobId).nonEmpty),((windows,parts),true))
    // The claim taken here publishes nothing; once its lease has ended the worker's attempt resumes the publication.
    store.advance(301.seconds)
    assertEquals(calls(once()),(0,0))
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Complete,(windows,0)))
  }}

  test("a job that is Running under a valid lease when its source gets a newer revision keeps every embedding part, and publishes its own revision from them") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    // Where the publication starts, every part accepted: the source gets a newer revision, and the removals run. The job
    // is then below its source's head and not Failed: its run has not ended.
    var overtaken=Option.empty[(JobState,(Int,Int))]
    val publishing=new ForwardingArchive(archive) {
      override def publishProblems(c: Claim,p: ProblemRows): Boolean = {
        if(overtaken.isEmpty) {
          appended(receipt.sessionId,messages(0,203),1)
          removal(c)
          overtaken=Some((state(receipt.jobId),accepted(receipt.jobId)))
        }
        super.publishProblems(c,p)
      }
    }
    val worker=ModelFixtures.worker(publishing,annotator,vectors,config,new WorkerLog().logger)
    assertEquals(calls(assert(worker.once.unsafeRunSync())),(windows,parts))
    assertEquals(overtaken,Some((JobState.Running,(windows,parts))))
    assertEquals((state(receipt.jobId),accepted(receipt.jobId),archive.session("a",receipt.sessionId).indexedRevision),(JobState.Complete,(windows,0),Some(1)))
  }}

  for(left <- List("held after a failure of the store","Running with an ended lease after a crash","queued again by a failure record"))
  test(s"a publication stopped by a crash or a failure, to be resumed, keeps every embedding part: its job $left") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    stoppedInPublication(receipt.jobId)
    val claims=left match {
      case "held after a failure of the store" => Nil
      case "Running with an ended lease after a crash" => due(receipt.jobId); val lost=claim(); store.advance(301.seconds); List(lost)
      case _ => due(receipt.jobId); val failed=claim(); archive.fail(failed,"synthetic-failure",IndexingStage.Publication); List(failed)
    }
    ArchiveStateFixtures.pass(store); removal(claims*)
    assertEquals((accepted(receipt.jobId),store.staged(receipt.jobId).nonEmpty),((windows,parts),true))
    due(receipt.jobId)
    assertEquals(calls(once()),(0,0))
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Complete,(windows,0)))
  }}

  test("after the switch committed a run's embedding parts go: the worker's removal for its claim removes them and no decision, and a reader reads as before") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    val switched=crashed()
    assertEquals((state(receipt.jobId),store.staged(receipt.jobId),accepted(receipt.jobId)),(JobState.Complete,None,(windows,parts)))
    val (before,kept)=(read(receipt.sessionId),decisions(store))
    archive.retire(switched)
    assertEquals((accepted(receipt.jobId),read(receipt.sessionId),decisions(store)),((windows,0),before,kept))
    removal(switched)
    assertEquals(accepted(receipt.jobId),(windows,0),"a second removal finds nothing")
  }}

  test("a retirement that fails after the switch is the worker's to log and is left to the maintenance: the job is Complete, its embedding parts stay until the maintenance's removal") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    val log=new WorkerLog
    val refusing=new ForwardingArchive(archive) {
      override def retire(c: Claim): Unit = throw StorageFailure(StorageFailureClass.Unavailable,None,new StoreRefusal(StorageFailureClass.Unavailable))
    }
    assert(ModelFixtures.worker(refusing,annotator,vectors,config,log.logger).once.unsafeRunSync())
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Complete,(windows,parts)))
    assertEquals(log.lines.filter(_.contains("left to maintenance")),List(s"retirement left to maintenance jobId=${receipt.jobId} exceptionClass=${classOf[StoreRefusal].getName} sqlState=unavailable"))
    removal()
    assertEquals(accepted(receipt.jobId),(windows,0))
  }}

  test("the incremental publication of a later revision: its parent's run loses its embedding parts, its own run keeps the parts of the windows from the cut on until its switch") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    val parent=crashed()
    val next=appended(receipt.sessionId,messages(0,272),1)
    // The version's run indexes the windows from its parent's cut on: the parent's last window, now 64 messages, and
    // one of 16. Its pieces start at that window's first one, 192.
    stoppedInPublication(next.jobId,200)
    assertEquals((accepted(receipt.jobId),accepted(next.jobId)),((windows,parts),(2,5)))
    removal(parent)
    assertEquals((accepted(receipt.jobId),accepted(next.jobId)),((windows,0),(2,5)))
    due(next.jobId)
    assertEquals(calls(once()),(0,0))
    assertEquals((state(next.jobId),accepted(next.jobId),archive.session("a",receipt.sessionId).indexedRevision),(JobState.Complete,(2,0),Some(2)))
    // It reads as a root of the same content.
    val content=read(receipt.sessionId)
    val fresh=ingested(messages(0,272)); once()
    assertEquals(content,read(fresh.sessionId))
  }}

  for(queued <- List("held","deferred to the large lane","parked while its owner's indexing is off"))
  test(s"a job that is Queued keeps its embedding parts: $queued") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    stoppedInPublication(receipt.jobId)
    val claims=queued match {
      case "held" => Nil
      case "deferred to the large lane" => due(receipt.jobId); val deferred=claim(); assert(archive.defer(deferred,windows)); List(deferred)
      case _ => due(receipt.jobId); val parked=claim(); store.chooseIndexing("a",false); archive.fail(parked,"synthetic-failure"); List(parked)
    }
    assertEquals(state(receipt.jobId),JobState.Queued)
    removal(claims*)
    assertEquals(accepted(receipt.jobId),(windows,parts))
    if(queued.startsWith("parked")) store.chooseIndexing("a",true)
    due(receipt.jobId)
    assertEquals(calls(once()),(0,0))
    assertEquals((state(receipt.jobId),accepted(receipt.jobId)),(JobState.Complete,(windows,0)))
  }}

  test("a purged source: its jobs' embedding parts and decisions are gone with the jobs, and a removal afterwards finds nothing to do") { scene { s => import s.*
    val receipt=ingested(messages(0,202))
    val switched=crashed()
    val other=ingested(messages(0,202))
    stoppedAtSixthPart(other.jobId)
    assertEquals((accepted(receipt.jobId),accepted(other.jobId)),((windows,parts),(2,5)))
    store.purge(receipt.sessionId); store.purge(other.sessionId)
    assertEquals((accepted(receipt.jobId),accepted(other.jobId)),((0,0),(0,0)))
    removal(switched)
  }}

  test("no decision and no reference of a decision is removed: an ended run's decisions stay when its embedding parts go, also where a run that has not ended names them by reference at the coordinates of a part") { scene(whole) { s => import s.*
    val first=ingested(messages(0,202))
    val earlier=crashed()
    // The append's run takes the decisions of the windows it shares with the first run by reference, and stops.
    val second=appended(first.sessionId,messages(0,272),1)
    stoppedAtSixthPart(second.jobId)
    val taken=Map((IndexingStage.Annotation,0,0) -> (first.jobId,0,0),(IndexingStage.Annotation,1,0) -> (first.jobId,1,0))
    assertEquals((accepted(first.jobId),accepted(second.jobId),store.references(second.jobId)),((windows,parts),(0,5),taken))
    // The first run has ended: all its parts go, those of the windows whose decision the second run names too.
    removal(earlier)
    assertEquals((accepted(first.jobId),accepted(second.jobId),store.references(second.jobId)),((windows,0),(0,5),taken))
    // The second run finishes from the decisions it took and the parts it kept, and embeds the rest itself.
    assertEquals(calls(once()),(2,17-5))
    val all=taken+((IndexingStage.Annotation,2,0) -> (first.jobId,2,0))
    assertEquals((state(second.jobId),accepted(first.jobId),accepted(second.jobId),store.references(second.jobId)),(JobState.Complete,(windows,0),(2,0),all))
    removal(earlier)
    assertEquals((accepted(first.jobId),accepted(second.jobId),store.references(second.jobId)),((windows,0),(2,0),all))
  }}
}
/** The contract in memory, and the one case that only the in-memory archive has: its lookup still takes an embedding
  * part for a caller's key that carries a content hash (the port's general rule), so a reference to an embedding part
  * is made there through the port, where PostgreSQL has such references only from the release before. */
final class EmbeddingPartRetirementDummyTest extends EmbeddingPartRetirementContract(MemoryAdapter) {
  import WindowReuseFixtures.{messages,request}
  test("in memory, an embedding part that a reference of a run that has not ended names is kept with the reference, and goes with it once that run has ended") { MemoryAdapter.store(Fixtures.config()) { store =>
    val archive=store.archive; val config=store.config
    def claim(): Claim = archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).getOrElse(fail("no job to claim"))
    def embedding(job: UUID): Int = store.acceptedParts(job,IndexingStage.Embedding)
    val value=CheckpointJson.vectors(List(List(1.0,0.5,0.25)))
    val content=Some(IndexCheckpoints.hash(Json.fromString("one batch of texts")))
    def key(of: Claim): CheckpointKey = IndexCheckpoints.key(of,IndexingStage.Embedding,0,0,"embedding-part-retirement",Json.fromString("one batch")).copy(contentHash=content)
    val first=archive.ingest("a",request(messages(0,3)))
    val published=claim()
    archive.checkpoint(published,key(published),value)
    assert(ArchiveStateFixtures.switched(store,published))
    val second=archive.ingest("a",request(messages(0,4),Some(store.headSnapshot("a",first.sessionId).source),1))
    val taking=claim()
    assertEquals(archive.windowWork(taking,key(taking)),Some(WindowWork.Reused(value)))
    val reference=Map((IndexingStage.Embedding,0,0) -> (first.jobId,0,0))
    assertEquals(store.references(second.jobId),reference)
    archive.retire(published); store.maintenance.retire.unsafeRunSync()
    assertEquals((embedding(first.jobId),store.references(second.jobId),archive.checkpoint(taking,key(taking))),(1,reference,Some(value)))
    assert(ArchiveStateFixtures.switched(store,taking))
    // The worker's removal for the second run's claim removes that run's own parts alone; the maintenance's the rest.
    archive.retire(taking)
    assertEquals((embedding(first.jobId),store.references(second.jobId)),(1,reference))
    store.maintenance.retire.unsafeRunSync()
    assertEquals((embedding(first.jobId),store.references(second.jobId)),(0,Map.empty))
  }}
}
/** The contract on PostgreSQL, and what only PostgreSQL has: the rows of the release before this one (an embedding part
  * with a content hash, an embedding part taken by reference), planted by SQL as that release wrote them; a job
  * without its source row; the removal unit's locks beside another transaction and beside a purge; its bounds, its
  * log line and its index; the operator's counting script. A removal unit is `IndexCheckpoints.removeEnded`, the
  * statement both callers execute. */
final class EmbeddingPartRetirementTest extends EmbeddingPartRetirementContract(PostgresAdapter) {
  import EmbeddingPartFixtures.*
  import WindowReuseFixtures.{messages,request}
  /** Every row of a decision and of a reference to one, as stored. */
  override protected def decisions(store: ContractStore): List[String] = store match {
    case postgres: PostgresStore => postgres.db.transaction { c =>
      Sql.rows(c,"SELECT 'checkpoint '||md5(to_jsonb(k)::text) FROM ch_index_checkpoints k WHERE k.stage='Annotation' ORDER BY 1")(_.getString(1))++
        Sql.rows(c,"SELECT 'reference '||md5(to_jsonb(r)::text) FROM ch_index_checkpoint_refs r WHERE r.stage='Annotation' ORDER BY 1")(_.getString(1))
    }
    case other => super.decisions(other)
  }
  private def database(config: Config)(run: (Scene,Database) => Unit): Unit = PostgresAdapter.database(config)(store => run(new Scene(store),store.db))
  private def count(db: Database,sql: String,args: Sql.Param*): Int = db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)
  /** The embedding parts of every job, and the references to embedding parts of every run. */
  private def stored(db: Database): (Int,Int) = (count(db,"SELECT count(*) FROM ch_index_checkpoints WHERE stage='Embedding'"),count(db,"SELECT count(*) FROM ch_index_checkpoint_refs WHERE stage='Embedding'"))
  private def run(db: Database,job: UUID): UUID = db.transaction(c => Sql.one(c,"SELECT run_id FROM ch_jobs WHERE id=?",job)(_.getObject(1,classOf[UUID])).get)
  /** Every embedding part with a content hash, as the release before this one stored each. */
  private def hashed(db: Database): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_index_checkpoints SET content_hash=encode(sha256(convert_to(output_hash,'UTF8')),'hex') WHERE stage='Embedding'"); () }
  /** As the release before this one left a run that took embedding parts of another run: the job's own parts of the
    * windows below `until` that hold what `from`'s part at the same coordinates holds become references to those
    * parts. Returns their number. */
  private def referenced(db: Database,job: UUID,from: UUID,until: Int): Int = db.transaction { c =>
    val taken=Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.input_hash,o.job_id,o.run_id,o.stage,o.window_ordinal,o.part,o.output_hash
      FROM ch_index_checkpoints k JOIN ch_index_checkpoints o ON o.job_id=? AND o.stage=k.stage AND o.window_ordinal=k.window_ordinal AND o.part=k.part AND o.output_hash=k.output_hash
      WHERE k.job_id=? AND k.stage='Embedding' AND k.window_ordinal<?""",from,job,until)
    val own=Sql.exec(c,"""DELETE FROM ch_index_checkpoints k USING ch_index_checkpoint_refs r
      WHERE k.job_id=r.job_id AND k.run_id=r.run_id AND k.stage=r.stage AND k.window_ordinal=r.window_ordinal AND k.part=r.part AND k.job_id=? AND k.stage='Embedding'""",job)
    assertEquals(own,taken); taken
  }
  /** One removal unit over every job in a transaction of its own, under a lock timeout: a unit that had waited for a
    * lock would have failed. */
  private def unit(db: Database,bound: Int=PostgresMaintenance.partsPerStatement): IndexCheckpoints.Removed = db.maintenance.transaction { c =>
    Sql.exec(c,"SET LOCAL lock_timeout='500ms'"); IndexCheckpoints.removeEnded(c,None,bound)
  }
  /** Two jobs of one source whose runs have both ended: the first holds 13 parts; the second, of an appended revision,
    * holds 5 and names 12 of the first's by reference, as the release before this one left them. */
  private def referencedByAnEndedRun(s: Scene,db: Database): (IngestReceipt,IngestReceipt) = { import s.*
    val first=ingested(messages(0,202)); crashed()
    val second=appended(first.sessionId,messages(0,272),1); crashed()
    hashed(db); assertEquals(referenced(db,second.jobId,first.jobId,3),12)
    assertEquals((state(first.jobId),state(second.jobId),stored(db)),(JobState.Complete,JobState.Complete,(parts+5,12)))
    (first,second)
  }

  test("a run stopped under the previous release's rows resumes: it reads its own parts and its references and asks the embedding model for nothing") { database(whole) { (s,db) => import s.*
    val first=ingested(messages(0,202)); val earlier=crashed()
    val second=appended(first.sessionId,messages(0,272),1)
    stoppedInPublication(second.jobId)
    assertEquals((accepted(second.jobId),store.references(second.jobId).size),((2,17),3))
    // As that release left them: every part with a content hash, and the windows that equal the first run's by reference.
    hashed(db); assertEquals(referenced(db,second.jobId,first.jobId,3),12)
    assertEquals((accepted(second.jobId),store.references(second.jobId).size),((2,5),3+12))
    // This release's removals beside them: the first run has ended, and its parts that the stopped run names stay.
    removal(earlier)
    assertEquals((accepted(first.jobId),accepted(second.jobId),store.references(second.jobId).size),((windows,12),(2,5),3+12))
    due(second.jobId)
    assertEquals(calls(once()),(0,0))
    assertEquals(state(second.jobId),JobState.Complete)
    val content=read(first.sessionId)
    val fresh=ingested(messages(0,272)); once()
    assertEquals(content,read(fresh.sessionId))
  }}

  test("a run of another job that holds a reference to a part and has not ended keeps the part, with the reference, and finishes from it") { database(whole) { (s,db) => import s.*
    val first=ingested(messages(0,202)); val earlier=crashed()
    val second=appended(first.sessionId,messages(0,272),1)
    stoppedAtSixthPart(second.jobId)
    hashed(db); assertEquals(referenced(db,second.jobId,first.jobId,1),4)
    assertEquals((accepted(first.jobId),accepted(second.jobId),stored(db)),((windows,parts),(0,1),(parts+1,4)))
    removal(earlier)
    assertEquals((accepted(first.jobId),accepted(second.jobId),stored(db)),((windows,4),(0,1),(4+1,4)),"the four parts that the unfinished run names stay with their references; the first run's nine others went")
    // Of its 17 parts the second run embeds the 12 it had neither stored nor taken.
    assertEquals(calls(once()),(2,12))
    assertEquals(state(second.jobId),JobState.Complete)
  }}

  test("a part named by a reference goes with the reference once the run that holds the reference has ended, and not before the maintenance's removal") { database(whole) { (s,db) => import s.*
    val first=ingested(messages(0,202)); val earlier=crashed()
    val second=appended(first.sessionId,messages(0,272),1)
    stoppedAtSixthPart(second.jobId)
    hashed(db); assertEquals(referenced(db,second.jobId,first.jobId,1),4)
    removal(earlier)
    // The worker's removal after the second run's switch is of that run's own parts: the parts it named stay.
    once()
    assertEquals((state(second.jobId),accepted(first.jobId),accepted(second.jobId),stored(db)),(JobState.Complete,(windows,4),(2,0),(4,4)))
    removal()
    assertEquals((accepted(first.jobId),accepted(second.jobId),stored(db)),((windows,0),(2,0),(0,0)))
  }}

  test("a reference goes only with the part it names: a run that has not ended keeps its reference to a part where it also names, at the reference's coordinates, the decision of a run whose part there goes") { database(whole) { (s,db) => import s.*
    val first=ingested(messages(0,202)); val earlier=crashed()
    val second=appended(first.sessionId,messages(0,272),1)
    stoppedAtSixthPart(second.jobId)
    // The second run names the first's decisions of windows 0 and 1. As the release before this one could leave it:
    // its part of window 1 is a reference to a part that the first run holds at other coordinates (window 0, part 1).
    db.transaction { c =>
      assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
        SELECT k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.input_hash,o.job_id,o.run_id,o.stage,o.window_ordinal,o.part,o.output_hash FROM ch_index_checkpoints k,ch_index_checkpoints o
        WHERE k.job_id=? AND k.stage='Embedding' AND k.window_ordinal=1 AND k.part=0 AND o.job_id=? AND o.stage='Embedding' AND o.window_ordinal=0 AND o.part=1""",second.jobId,first.jobId),1)
      assertEquals(Sql.exec(c,"DELETE FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding' AND window_ordinal=1 AND part=0",second.jobId),1)
    }
    def left: List[(Int,Int)] = db.transaction(c => Sql.rows(c,"SELECT window_ordinal,part FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding' ORDER BY 1,2",first.jobId)(r => (r.getInt(1),r.getInt(2))))
    val references=store.references(second.jobId)
    assertEquals((references.keySet,accepted(second.jobId),stored(db)),(Set((IndexingStage.Annotation,0,0),(IndexingStage.Annotation,1,0),(IndexingStage.Embedding,1,0)),(0,4),(parts+4,1)))
    // The first run has ended: its part of window 1 goes, whose decision the second run names at (1,0); the part that
    // the second run's reference at (1,0) names stays, and so does that reference.
    // A unit locks the parts it selects and the references that name them, and no row of a run that has not ended:
    // while its transaction is open, another session locks the second run's references and parts, and the part that
    // run names, without waiting.
    db.maintenance.transaction { c =>
      assertEquals(IndexCheckpoints.removeEnded(c,None,PostgresMaintenance.partsPerStatement),IndexCheckpoints.Removed(parts-1,0,0))
      assertEquals(db.transaction { other =>
        (Sql.rows(other,"SELECT 1 FROM ch_index_checkpoint_refs WHERE job_id=? FOR UPDATE NOWAIT",second.jobId)(_ => ()).size,
          Sql.rows(other,"SELECT 1 FROM ch_index_checkpoints WHERE job_id=? OR (job_id=? AND stage='Embedding' AND window_ordinal=0 AND part=1) FOR UPDATE NOWAIT",second.jobId,first.jobId)(_ => ()).size)
      },(3,4+1))
    }
    assertEquals((left,store.references(second.jobId),stored(db)),(List((0,1)),references,(1+4,1)))
    removal(earlier)
    assertEquals((left,store.references(second.jobId),stored(db)),(List((0,1)),references,(1+4,1)))
  }}

  test("a part named only by references of ended runs goes with them in one transaction") { database(whole) { (s,db) => import s.*
    referencedByAnEndedRun(s,db)
    val before=decisions(store)
    assertEquals(unit(db),IndexCheckpoints.Removed(parts+5,12,0))
    assertEquals((stored(db),decisions(store)),((0,0),before))
    assertEquals(unit(db),IndexCheckpoints.Removed(0,0,0))
  }}

  test("a part whose row another transaction holds locked is passed over and removed by a later statement") { database(whole) { (s,db) => import s.*
    val receipt=ingested(messages(0,202)); crashed()
    db.transaction { holder =>
      assertEquals(Sql.rows(holder,"SELECT 1 FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding' AND window_ordinal=1 AND part=2 FOR UPDATE",receipt.jobId)(_ => ()).size,1)
      assertEquals(unit(db),IndexCheckpoints.Removed(parts-1,0,0))
      assertEquals(accepted(receipt.jobId),(windows,1))
    }
    assertEquals(unit(db),IndexCheckpoints.Removed(1,0,0))
    assertEquals(accepted(receipt.jobId),(windows,0))
  }}

  test("a part one of whose references another transaction holds locked is passed over with all its references, and a later statement removes it with them") { database(whole) { (s,db) => import s.*
    val (first,second)=referencedByAnEndedRun(s,db)
    // A second reference of the ended run to the first run's part of window 0, part 0, at coordinates of its own.
    db.transaction { c => assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT r.job_id,r.run_id,r.stage,100000,0,r.input_hash,r.source_job,r.source_run,r.source_stage,r.source_window,r.source_part,r.output_hash FROM ch_index_checkpoint_refs r
      WHERE r.job_id=? AND r.stage='Embedding' AND r.window_ordinal=0 AND r.part=0""",second.jobId),1) }
    def named: (Int,Int) = (count(db,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding' AND window_ordinal=0 AND part=0",first.jobId),
      count(db,"SELECT count(*) FROM ch_index_checkpoint_refs WHERE source_job=? AND source_stage='Embedding' AND source_window=0 AND source_part=0",first.jobId))
    db.transaction { holder =>
      assertEquals(Sql.rows(holder,"SELECT 1 FROM ch_index_checkpoint_refs WHERE job_id=? AND stage='Embedding' AND window_ordinal=100000 FOR UPDATE",second.jobId)(_ => ()).size,1)
      assertEquals(unit(db),IndexCheckpoints.Removed(parts+5-1,11,1))
      assertEquals((named,stored(db)),((1,2),(1,2)))
    }
    assertEquals(unit(db),IndexCheckpoints.Removed(1,2,0))
    assertEquals(stored(db),(0,0))
  }}

  test("a part of a job without a source row is kept, and so is a part named by a reference of such a job: for a job that is Complete, one that holds another run, and one that is Failed") { database(Fixtures.config()) { (s,db) => import s.*
    // A job with its source, Complete: it holds 13 parts. Another one, Complete, of another source: it holds none.
    val held=ingested(messages(0,202)); crashed()
    val other=ingested(messages(0,3)); once()
    assertEquals((accepted(held.jobId),accepted(other.jobId)),((windows,parts),(1,0)))
    val heldRun=run(db,held.jobId)
    // Six jobs without a source row (ch_jobs.session_id is nullable): three hold a reference each to a part of the
    // first job, three hold a part each. Of each three one is Complete, one holds another run than its rows', one is Failed.
    val states=List("Complete","Queued","Failed")
    val (referrers,holders)=(states.map(_ => (UUID.randomUUID(),UUID.randomUUID())),states.map(_ => (UUID.randomUUID(),UUID.randomUUID())))
    db.transaction { c =>
      def job(id: UUID,rows: UUID,state: String,label: String): Unit =
        assertEquals(Sql.exec(c,"INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id) VALUES(?,NULL,1,?,?,?)",id,label,state,if(state=="Queued") UUID.randomUUID() else rows),1)
      def reference(job: UUID,of: UUID,part: Int): Unit = assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
        SELECT ?,?,'Embedding',0,0,k.input_hash,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.output_hash FROM ch_index_checkpoints k WHERE k.job_id=? AND k.run_id=? AND k.stage='Embedding' AND k.window_ordinal=0 AND k.part=?""",job,of,held.jobId,heldRun,part),1)
      states.zip(referrers).zipWithIndex.foreach { case ((state,(id,rows)),part) => job(id,rows,state,s"referrer-$state"); reference(id,rows,part) }
      // A fourth reference, to part 3, of the Complete job that has its source: that run has ended.
      reference(other.jobId,run(db,other.jobId),3)
      states.zip(holders).foreach { case (state,(id,rows)) =>
        job(id,rows,state,s"holder-$state")
        assertEquals(Sql.exec(c,"INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value) VALUES(?,?,'Embedding',0,0,repeat('0',64),repeat('0',64),'[[1.0]]')",id,rows),1)
      }
    }
    def left: (List[Int],List[Int],Int) = db.transaction { c =>
      (Sql.rows(c,"SELECT part FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding' ORDER BY window_ordinal,part",held.jobId)(_.getInt(1)),
        holders.map((id,_) => Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=?",id)(_.getInt(1)).get),
        Sql.one(c,"SELECT count(*) FROM ch_index_checkpoint_refs WHERE stage='Embedding'")(_.getInt(1)).get)
    }
    // Only what can be decided goes: the first job's parts but the three that the jobs without a source name, with
    // the one reference of the job that has its source.
    assertEquals(unit(db),IndexCheckpoints.Removed(parts-3,1,0))
    assertEquals(left,(List(0,1,2),List(1,1,1),3))
    assertEquals(unit(db),IndexCheckpoints.Removed(0,0,0))
    store.maintenance.retire.unsafeRunSync(); archive.retire(unretired.switched.head)
    assertEquals(left,(List(0,1,2),List(1,1,1),3))
  }}

  test("the foreign key from a reference to its part is in force and not deferrable after a start and after removals") { database(whole) { (s,db) => import s.*
    def constraint: List[String] = db.transaction(c => Sql.rows(c,"""SELECT concat_ws(' ',pg_get_constraintdef(k.oid),k.convalidated,k.conenforced,k.condeferrable,k.condeferred,
        (SELECT string_agg(t.tgenabled::text,'' ORDER BY t.oid) FROM pg_trigger t WHERE t.tgconstraint=k.oid))
      FROM pg_constraint k WHERE k.conrelid='ch_index_checkpoint_refs'::regclass AND k.confrelid='ch_index_checkpoints'::regclass AND k.contype='f'""")(_.getString(1)))
    val enforced=List("FOREIGN KEY (source_job, source_run, source_stage, source_window, source_part) REFERENCES ch_index_checkpoints(job_id, run_id, stage, window_ordinal, part) t t f f OOOO")
    assertEquals(constraint,enforced)
    val (first,_)=referencedByAnEndedRun(s,db)
    // In force: a part that a reference names is not deleted alone.
    val refused=intercept[StorageFailure](db.transaction(c => Sql.exec(c,"DELETE FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding' AND window_ordinal=0 AND part=0",first.jobId)))
    assertEquals(StorageFailure.state(refused),Some("23503"))
    removal()
    assertEquals(stored(db),(0,0))
    db.initialize()
    assertEquals(constraint,enforced)
  }}

  /** The sessions of this database that wait for a lock in a statement that starts with `statement`. */
  private def waiting(db: Database,statement: String): Boolean =
    count(db,"SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE ?",statement+"%")>0
  test("a unit beside a purge that holds a reference waits for nothing") { database(Fixtures.config()) { (s,db) => import s.*
    // The first source's Complete job holds 13 parts. The second source's Complete job holds a reference to one of
    // them: the server never writes one across sources (its lookup is of the claim's source); it arranges the locks.
    val first=ingested(messages(0,202)); crashed()
    val second=ingested(messages(0,3)); once()
    db.transaction { c => assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT ?,?,'Embedding',0,0,k.input_hash,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.output_hash FROM ch_index_checkpoints k WHERE k.job_id=? AND k.stage='Embedding' AND k.window_ordinal=0 AND k.part=0""",
      second.jobId,run(db,second.jobId),first.jobId),1) }
    def named: Int = count(db,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding' AND window_ordinal=0 AND part=0",first.jobId)
    val purge=db.transaction { holder =>
      // The purge deletes the second source's jobs, the reference with them, and then waits at its last statement.
      assertEquals(Sql.rows(holder,"SELECT 1 FROM ch_revisions WHERE session_id=? FOR UPDATE",second.sessionId)(_ => ()).size,1)
      val (_,purging)=UploadHooks.started("purge-beside-a-unit")(store.purge(second.sessionId))
      assert(UploadHooks.await(waiting(db,"DELETE FROM ch_revisions") || purging.isDone) && !purging.isDone,"the purge waits at its deletion of the revisions")
      val (_,retiring)=UploadHooks.started("unit-beside-a-purge")(store.maintenance.retire.unsafeRunSync())
      UploadHooks.outcome(retiring)
      assert(!purging.isDone && waiting(db,"DELETE FROM ch_revisions"),"the purge still waits")
      assertEquals((named,stored(db)),(1,(1,1)),"the part that the purge's reference names is passed over, and the reference is in place")
      purging
    }
    UploadHooks.outcome(purge)
    assertEquals(count(db,"SELECT count(*) FROM ch_jobs WHERE session_id=?",second.sessionId),0)
    assertEquals((named,stored(db)),(1,(1,0)))
    store.maintenance.retire.unsafeRunSync()
    assertEquals(stored(db),(0,0))
  }}

  test("a purge beside a unit waits for it and completes") { database(whole) { (s,db) => import s.*
    val (first,_)=referencedByAnEndedRun(s,db)
    val purge=db.maintenance.transaction { c =>
      assertEquals(IndexCheckpoints.removeEnded(c,None,PostgresMaintenance.partsPerStatement),IndexCheckpoints.Removed(parts+5,12,0))
      val (_,purging)=UploadHooks.started("purge-beside-a-unit")(store.purge(first.sessionId))
      assert(UploadHooks.await(waiting(db,"DELETE FROM ch_jobs") || purging.isDone) && !purging.isDone,"the purge waits for the unit's transaction")
      purging
    }
    UploadHooks.outcome(purge)
    assertEquals((count(db,"SELECT count(*) FROM ch_jobs WHERE session_id=?",first.sessionId),count(db,"SELECT count(*) FROM ch_index_checkpoints"),count(db,"SELECT count(*) FROM ch_index_checkpoint_refs")),(0,0,0))
  }}

  /** A Complete job's ended run with `planted` more embedding parts than its own 13, each of one small value. */
  private def ended(s: Scene,db: Database,planted: Int): UUID = { import s.*
    val receipt=ingested(messages(0,202)); crashed()
    db.transaction { c => assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value)
      SELECT ?,?,'Embedding',1000+i,0,repeat('0',64),repeat('0',64),'[[1.0]]' FROM generate_series(1,?) i""",receipt.jobId,run(db,receipt.jobId),planted),planted) }
    receipt.jobId
  }
  /** The statements that deleted from ch_index_checkpoints while `body` ran, counted where each ends. */
  private def deletions(db: Database)(body: => Unit): Int = {
    db.transaction { c =>
      Sql.exec(c,"CREATE SEQUENCE ch_test_statements")
      Sql.exec(c,"CREATE FUNCTION ch_test_count() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN PERFORM nextval('ch_test_statements'); RETURN NULL; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_count AFTER DELETE ON ch_index_checkpoints FOR EACH STATEMENT EXECUTE FUNCTION ch_test_count()")
    }
    try { body; count(db,"SELECT CASE WHEN is_called THEN last_value ELSE 0 END FROM ch_test_statements") }
    finally db.transaction { c => Sql.exec(c,"DROP FUNCTION ch_test_count() CASCADE"); Sql.exec(c,"DROP SEQUENCE ch_test_statements") }
  }
  test("a pass removes at most statementsPerPass statements of at most partsPerStatement parts and later passes remove the rest") { database(Fixtures.config()) { (s,db) => import s.*
    val job=ended(s,db,0)
    val maintenance=new PostgresMaintenance(db.maintenance,logstage.IzLogger(),3,2,TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait)
    /** One pass: the parts left after it, and the removal statements it made. */
    def pass(): (Int,Int) = { val statements=deletions(db)(maintenance.retire.unsafeRunSync()); (accepted(job)._2,statements) }
    // Two statements of three parts a pass. The third pass's first statement removes the last part, fewer than its
    // bound, and ends the pass; the fourth's first removes none and ends it.
    assertEquals(List(pass(),pass(),pass(),pass()),List((parts-6,2),(parts-12,2),(0,1),(0,1)))
    assertEquals(accepted(job),(windows,0))
  }}

  test("the production bounds: a statement of 256 parts and 8 statements a pass, so a pass removes 2,048 parts and the next one the rest") { database(Fixtures.config()) { (s,db) => import s.*
    assertEquals((PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass),(256,8))
    val job=ended(s,db,256*8+1-parts)
    assertEquals(accepted(job)._2,256*8+1)
    // The store's maintenance is made as the server makes it.
    store.maintenance.retire.unsafeRunSync()
    assertEquals(accepted(job)._2,1)
    store.maintenance.retire.unsafeRunSync()
    assertEquals(accepted(job),(windows,0))
  }}

  test("the worker's removal goes on statement after statement, each of at most partsPerStatement parts: a run of more parts than one statement removes has none left after its switch") { database { val base=Fixtures.config(); base.copy(indexing=base.indexing.copy(embeddingBatchSize=1)) } { (s,db) => import s.*
    val receipt=ingested(messages(0,272))
    val switched=crashed()
    assertEquals(accepted(receipt.jobId),(5,272))
    assertEquals(272-PostgresMaintenance.partsPerStatement,16)
    // A unit of the claim's run with a bound of its own removes no more than the bound.
    assertEquals(db.maintenance.transaction(IndexCheckpoints.removeEnded(_,Some((switched.jobId,switched.runId)),3)),IndexCheckpoints.Removed(3,0,0))
    assertEquals(db.maintenance.transaction(IndexCheckpoints.removeEnded(_,Some((switched.jobId,UUID.randomUUID())),3)),IndexCheckpoints.Removed(0,0,0),"of another run, nothing")
    assertEquals(accepted(receipt.jobId),(5,272-3))
    // Of the 269 parts left a statement removes 256, its bound, and the next one the other 13, which ends the removal.
    assertEquals(deletions(db) { archive.retire(switched); assertEquals(accepted(receipt.jobId),(5,0)) },2)
  }}

  test("a pass that removed parts logs their number once, a pass that removed none logs nothing; a statement that fails changes nothing, fails the pass after what it removed is logged, and is not made again in that pass") { database(whole) { (s,db) => import s.*
    referencedByAnEndedRun(s,db)
    // The second run's own parts go by its worker's removal: the first run's 13 are left, 12 of them named by the
    // second run's references, so that the order of the statements is that of one run's parts.
    archive.retire(unretired.switched.last)
    assertEquals(stored(db),(parts,12))
    val log=new WorkerLog
    def lines: List[String] = log.lines.filter(_.startsWith("embedding parts removed"))
    val maintenance=new PostgresMaintenance(db.maintenance,log.logger,2,8,TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait)
    // The second part of the third statement cannot be deleted.
    db.transaction { c =>
      Sql.exec(c,"CREATE SEQUENCE ch_test_refusals")
      Sql.exec(c,"""CREATE FUNCTION ch_test_refuse() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN
        IF OLD.stage='Embedding' AND OLD.window_ordinal=1 AND OLD.part=1 THEN PERFORM nextval('ch_test_refusals'); RAISE EXCEPTION 'refused'; END IF; RETURN OLD; END $$""")
      Sql.exec(c,"CREATE TRIGGER ch_test_refuse BEFORE DELETE ON ch_index_checkpoints FOR EACH ROW EXECUTE FUNCTION ch_test_refuse()")
    }
    try {
      intercept[StorageFailure](maintenance.retire.unsafeRunSync())
      assertEquals((lines,stored(db)),(List("embedding parts removed parts=4 references=4"),(parts-4,12-4)))
      assertEquals(count(db,"SELECT last_value FROM ch_test_refusals"),1)
    } finally db.transaction { c => Sql.exec(c,"DROP FUNCTION ch_test_refuse() CASCADE"); Sql.exec(c,"DROP SEQUENCE ch_test_refusals") }
    new PostgresMaintenance(db.maintenance,log.logger).retire.unsafeRunSync()
    assertEquals((lines,stored(db)),(List("embedding parts removed parts=4 references=4",s"embedding parts removed parts=${parts-4} references=8"),(0,0)))
    new PostgresMaintenance(db.maintenance,log.logger).retire.unsafeRunSync()
    assertEquals(lines.size,2)
  }}

  private def index(db: Database): Option[String] = db.transaction(c => Sql.one(c,"SELECT concat_ws(' ',pg_get_indexdef(i.indexrelid),i.indisvalid) FROM pg_index i WHERE i.indexrelid=to_regclass(?)",Database.embeddingPartIndex)(_.getString(1)))
  private val built="CREATE INDEX ch_index_checkpoints_embedding ON public.ch_index_checkpoints USING btree (job_id, run_id, window_ordinal, part) WHERE (stage = 'Embedding'::text) t"
  test("a start creates the index and a second start changes nothing") { database(Fixtures.config()) { (s,db) =>
    def state: (Option[String],Int,Int) = (index(db),count(db,"SELECT coalesce(to_regclass(?)::oid::int,0)",Database.embeddingPartIndex),count(db,"SELECT count(*) FROM ch_schema_migrations WHERE version=38"))
    db.transaction { c => Sql.exec(c,s"DROP INDEX ${Database.embeddingPartIndex}"); Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=38") }
    assertEquals(state,(None,0,0))
    db.initialize()
    val created=state
    assertEquals((created._1,created._3),(Some(built),1))
    db.initialize()
    assertEquals(state,created)
  }}

  test("a start refuses a missing index above the bound and an invalid one, naming the command") { database(Fixtures.config()) { (s,db) => import s.*
    assertEquals(Database.startupEmbeddingPartIndexBytes,1024L*1024*1024)
    assertEquals(Database.embeddingPartIndexBuild,"CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_index_checkpoints_embedding ON ch_index_checkpoints(job_id,run_id,window_ordinal,part) WHERE stage='Embedding'")
    val receipt=ingested(messages(0,202)); crashed()
    def started(bound: Long): Unit = new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => (),Database.startupCandidateIndexBytes,Database.startupWordRows,Database.startupWordHeads,bound).start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),_ => ())
    def refused(bound: Long,remedy: String): Unit = {
      val error=intercept[DomainError](started(bound))
      assertEquals(error.code,"migration-required"); assert(error.detail.contains(remedy),error.detail)
    }
    /** The operator's psql session: autocommit, as CREATE INDEX CONCURRENTLY requires. */
    def operator(statements: String*): Unit = Using.resource(DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Fixtures.databasePassword))(c => statements.foreach(Sql.exec(c,_)))
    db.transaction { c => Sql.exec(c,s"DROP INDEX ${Database.embeddingPartIndex}"); () }
    try {
      // The table's pages are above a bound of none.
      refused(0L,Database.embeddingPartIndexBuild)
      assertEquals(index(db),None)
      // The production bound is above them: the start builds the index.
      db.initialize()
      assertEquals(index(db),Some(built))
      // An interrupted operator build: it waits for this open writer until its lock timeout ends it.
      operator(s"DROP INDEX CONCURRENTLY ${Database.embeddingPartIndex}")
      db.transaction { writer =>
        Sql.exec(writer,"UPDATE ch_index_checkpoints SET output_hash=output_hash WHERE job_id=?",receipt.jobId)
        intercept[SQLException](operator("SET lock_timeout='100ms'",Database.embeddingPartIndexBuild))
      }
      assertEquals(index(db).map(_.takeRight(1)),Some("f"))
      refused(Database.startupEmbeddingPartIndexBytes,s"DROP INDEX CONCURRENTLY ${Database.embeddingPartIndex}; ${Database.embeddingPartIndexBuild}")
      assertEquals(index(db).map(_.takeRight(1)),Some("f"))
      // The operator's commands, then a start above the bound finds the index.
      operator(s"DROP INDEX CONCURRENTLY ${Database.embeddingPartIndex}",Database.embeddingPartIndexBuild)
      started(0L)
      assertEquals(index(db),Some(built))
    } finally if(!index(db).contains(built)) { operator(s"DROP INDEX CONCURRENTLY IF EXISTS ${Database.embeddingPartIndex}"); db.initialize() }
  }}

  /** A start of `db` with `bound` for the index of the embedding parts and the production's other bounds. */
  private def started(db: Database,config: Config,bound: Long): Unit = new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => (),Database.startupCandidateIndexBytes,Database.startupWordRows,Database.startupWordHeads,bound).start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),_ => ())
  /** The index of the embedding parts in the schema where the connections of `db` make their relations: whether it is
    * valid, and none where that schema has none. */
  private def own(db: Database): Option[Boolean] = db.transaction(c => Sql.one(c,"SELECT i.indisvalid FROM pg_index i JOIN pg_class r ON r.oid=i.indexrelid JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname=? AND n.nspname=current_schema()",Database.embeddingPartIndex)(_.getBoolean(1)))

  test("N12: where a second embedding space is registered the lookup still refuses an embedding key that carries a content hash, and the read of a window's decision refuses an embedding key") { database(Fixtures.config()) { (s,db) => import s.*
    val changed=store.under(EmbeddingSpaceCases.space(config,"space-2"))
    changed.archive.ingest("a",request(messages(0,3)))
    val taken=ArchiveStateFixtures.claim(changed,"a")
    val key=IndexCheckpoints.key(taken,IndexingStage.Embedding,0,0,"embedding-part-retirement",Json.fromString("one batch"))
    assertEquals(intercept[DomainError](changed.archive.windowWork(taken,key.copy(contentHash=Some(IndexCheckpoints.hash(Json.fromString("one batch of texts")))))).code,"internal")
    assertEquals(intercept[DomainError](changed.archive.windowDecision(taken,key,false)).code,"internal")
  }}

  test("the gate looks where the start builds: an own table above the bound without its index refuses the start, naming its size, although the search path has another archive's valid index of the name behind it") { database(Fixtures.config()) { (s,db) => import s.*
    assertEquals((index(db),count(db,"SELECT pg_relation_size('public.ch_index_checkpoints')::int")),(Some(built),0),"the other archive: its index valid, its table empty")
    Fixtures.ownSchema(config,IndexProfileCatalog.current(config)) { (schema,scoped) =>
      scoped.initialize()
      // An embedding part of a job of the own archive, and the own index gone.
      val job=new PostgresArchive(scoped,config).ingest("a",request(messages(0,1))).jobId
      scoped.transaction { c =>
        assertEquals(Sql.exec(c,"INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value) SELECT id,run_id,'Embedding',0,0,repeat('0',64),repeat('0',64),'[[1.0]]' FROM ch_jobs WHERE id=?",job),1)
        Sql.exec(c,s"DROP INDEX $schema.${Database.embeddingPartIndex}"); ()
      }
      val bytes=count(scoped,s"SELECT pg_relation_size('$schema.ch_index_checkpoints')::int")
      assert(bytes>0)
      assertEquals((own(scoped),index(scoped)),(None,Some(built)),"the name resolves to the other archive's index along the path")
      val error=intercept[DomainError](started(scoped,config,0L))
      assertEquals(error.code,"migration-required")
      assert(error.detail.contains(s"ch_index_checkpoints has $bytes bytes") && error.detail.contains(Database.embeddingPartIndexBuild),error.detail)
      assertEquals(own(scoped),None,"the refused start built nothing")
    }
  }}

  test("the gate looks where the start builds: a fresh schema of its own starts and gets its index, although the other archive behind it on the search path has a table above the bound without its index") { database(Fixtures.config()) { (s,db) => import s.*
    ingested(messages(0,202)); crashed()
    db.transaction { c => Sql.exec(c,s"DROP INDEX ${Database.embeddingPartIndex}"); () }
    try {
      assert(count(db,"SELECT pg_relation_size('public.ch_index_checkpoints')::int")>0)
      Fixtures.ownSchema(config,IndexProfileCatalog.current(config)) { (_,scoped) =>
        assertEquals(count(scoped,"SELECT (to_regclass('ch_index_checkpoints')='public.ch_index_checkpoints'::regclass)::int"),1,"the name resolves to the other archive's table along the path")
        started(scoped,config,0L)
        assertEquals(own(scoped),Some(true))
      }
      assertEquals(index(db),None,"the other archive's table got no index")
    } finally db.initialize()
  }}

  test("the gate is asked again before the build: an index dropped after the start's first ask refuses the start, which builds none") { database(Fixtures.config()) { (s,db) => import s.*
    ingested(messages(0,202)); crashed()
    assertEquals(index(db),Some(built))
    /** The operator's psql session: autocommit, as DROP INDEX CONCURRENTLY requires. */
    def operator(statement: String): Unit = Using.resource(DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Fixtures.databasePassword))(c => { Sql.exec(c,statement); () })
    val pool=Executors.newSingleThreadExecutor()
    try {
      val starting=db.transaction { held =>
        // Migration 001 asks for ch_jobs (the SHARE lock of its index) after the gate's first ask and before a
        // migration takes ch_index_checkpoints (010): the start waits there, holding nothing of the table.
        Sql.exec(held,"LOCK TABLE ch_jobs IN ACCESS EXCLUSIVE MODE")
        val starting=pool.submit(new Callable[Either[DomainError,Unit]] { def call(): Either[DomainError,Unit] = try Right(started(db,config,0L)) catch { case refused: DomainError => Left(refused) } })
        def waiting: Boolean = count(db,"SELECT count(*)::int FROM pg_locks WHERE relation='ch_jobs'::regclass AND NOT granted")>0
        val guard=Deadline.now+2.minutes
        var blocked=false
        while(!starting.isDone && !blocked && guard.hasTimeLeft()) blocked=waiting
        assert(blocked,"the start did not wait for ch_jobs")
        operator(s"DROP INDEX CONCURRENTLY ${Database.embeddingPartIndex}")
        assertEquals(index(db),None,"the drop completed while the start waited")
        starting
      }
      val refused=starting.get().left.toOption.getOrElse(fail("the start built the index inside its transaction, above the bound"))
      assertEquals(refused.code,"migration-required")
      assert(refused.detail.contains(Database.embeddingPartIndexBuild),refused.detail)
      assertEquals(index(db),None,"the refused start built nothing")
    } finally { pool.shutdownNow(); assert(pool.awaitTermination(30,TimeUnit.SECONDS)); db.initialize() }
  }}

  test("a statement that removes nothing examines no more rows of ch_index_checkpoints than there are embedding parts and none of its out-of-line values, where the embedding parts are few among the checkpoints and the planner reads them by their index") { database(Fixtures.config()) { (s,db) => import s.*
    // What this case holds, and of which table: an unfinished run's 200 parts, which no removal selects, among 5,000
    // decisions; a part's value is stored out of line. On this table the planner reads the parts by their index for the
    // selection, and the deletion's own scan is never started, so every row the statement examines is an embedding
    // part. The index is promised for the selection only (Database.embeddingPartIndex): which rows of the heap each
    // scan reads (the selection, the joins of the references, the deletion's own scan) is the planner's choice. On
    // other tables the selection read the heap in sequence (two rows), and the deletion's scan read the heap in
    // sequence and met a decision while the selection used the index (9,000 rows, nothing removed): this case does not
    // say otherwise. No plan reads a value.
    val receipt=ingested(messages(0,202)); stoppedAtSixthPart(receipt.jobId)
    val runId=run(db,receipt.jobId)
    db.transaction { c =>
      Sql.exec(c,"""INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value)
        SELECT ?,?,'Embedding',1000+i,0,repeat('0',64),repeat('0',64),(SELECT string_agg(md5(i::text||':'||n::text),'') FROM generate_series(1,200) n) FROM generate_series(1,195) i""",receipt.jobId,runId)
      Sql.exec(c,"""INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value)
        SELECT ?,?,'Annotation',1000+i,0,repeat('0',64),repeat('0',64),'{}' FROM generate_series(1,5000) i""",receipt.jobId,runId)
      Sql.exec(c,"ANALYZE ch_index_checkpoints")
    }
    val embedding=accepted(receipt.jobId)._2
    assertEquals(embedding,200)
    /** What `body` answers on `c`, and the blocks of the table's out-of-line values that its session read meanwhile. */
    def reading[A](c: java.sql.Connection)(body: => A): (A,Long) = {
      def blocks: Long = Sql.one(c,"SELECT pg_stat_get_xact_blocks_fetched(reltoastrelid) FROM pg_class WHERE oid='ch_index_checkpoints'::regclass")(_.getLong(1)).get
      val before=blocks; val answer=body; (answer,blocks-before)
    }
    // The instrument tells of a value that is read.
    assert(db.transaction(c => reading(c)(Sql.rows(c,"SELECT md5(value) FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding' AND window_ordinal=1001",receipt.jobId)(_ => ())))._2>0L)
    assertEquals(db.maintenance.transaction(c => reading(c)(IndexCheckpoints.removeEnded(c,None,PostgresMaintenance.partsPerStatement))),(IndexCheckpoints.Removed(0,0,0),0L))
    // The rows the statement's plan read of the table: returned and filtered out, per loop.
    val statement=IndexCheckpoints.removalQuery(None,PostgresMaintenance.partsPerStatement)
    val plan=db.maintenance.transaction(c => Sql.one(c,"EXPLAIN (ANALYZE, FORMAT JSON) "+statement.sql,statement.args*)(_.getString(1)).get)
    def nodes(node: Json): List[Json] = node :: node.hcursor.downField("Plans").values.toList.flatten.flatMap(nodes)
    val examined=nodes(Wire.parse(plan).asArray.get.head.hcursor.downField("Plan").focus.get).filter(_.hcursor.get[String]("Relation Name").toOption.contains("ch_index_checkpoints")).map { node =>
      def value(field: String): Long = node.hcursor.get[Double](field).toOption.fold(0L)(_.toLong)
      (value("Actual Rows")+value("Rows Removed by Filter")+value("Rows Removed by Index Recheck"))*math.max(value("Actual Loops"),1L)
    }.sum
    assert(examined>0L && examined<=embedding,s"$examined rows of ch_index_checkpoints examined, of $embedding embedding parts and 5,002 decisions: $plan")
  }}

  private val script=Path.of("scripts","embedding-part-counts.sql")
  private final case class Counted(exit: Int,lines: List[String],err: String) {
    def counters: Map[String,Long] = lines.map { line => val separator=line.indexOf('|'); line.take(separator) -> line.drop(separator+1) }.collect { case (key,value) if value.matches("[0-9]+") => key.stripPrefix("EMBPARTS.") -> value.toLong }.toMap
  }
  /** The script as the operator runs it, with a search path that does not reach the service's tables. */
  private def counted(config: Config): Counted = {
    Check(Files.isRegularFile(script),"test",s"missing script $script")
    val psql=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,
      "PGDATABASE"->config.jdbcUrl.drop(config.jdbcUrl.lastIndexOf('/')+1),"PGOPTIONS"->"-c search_path=embparts_nowhere")
    val ran=CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1","-f",script.toString),sys.env,connection,CheckChild.limit)
    Counted(ran.exit,ran.out.linesIterator.toList,ran.err)
  }
  private val classes=List("parts","removable","removable.earlier_run","removable.published","removable.superseded","pinned","open","failed_at_head","no_source")
  private val keys="EMBPARTS.database"::classes.flatMap(name => List(s"EMBPARTS.$name",s"EMBPARTS.$name.bytes")):::List("EMBPARTS.references.ended","EMBPARTS.references.other","EMBPARTS.result")
  // The fixture holds, for every predicate of the script, a part or a reference whose class is another one when that
  // predicate is removed or inverted; the expected numbers are written out, so that the script is held to them and the
  // server's removals to the script. Rows the server never writes are planted by SQL where only they tell a predicate:
  // the references to embedding parts (as the release before this one wrote them, and at coordinates of their own),
  // the jobs without a source row, and a job that carries another job's run.
  test("the script's classes are the server's: what it counts removable is what the removals then remove, and every other class is as it was") { database(whole) { (s,db) => import s.*
    type Part=(UUID,UUID,Int,Int)
    // `first`: Complete under its one run, 13 parts. The other rows name them.
    val first=ingested(messages(0,202)); val earlier=crashed()
    // `retried`: Complete under its second run; both runs hold their 13 parts.
    val retried=ingested(messages(0,202)); val retriedA=crashed().runId; store.retry(retried.jobId); val retriedB=crashed().runId
    // `again`: its first run published, 13 parts; its second run stopped at its sixth part, 5 parts. It waits aside, as
    // every unfinished job below does, so that the worker's next attempt is of the next job.
    val again=ingested(messages(0,202)); val againA=crashed().runId; store.retry(again.jobId)
    stoppedAtSixthPart(again.jobId); aside(again.jobId)
    // `second`: the first source's next revision, stopped at its sixth part. As the release before this one left it:
    // the four parts of its first window are references to the first run's, and it holds its fifth part itself. Its
    // run names the decisions of windows 0 and 1 of the first run.
    val second=appended(first.sessionId,messages(0,272),1); stoppedAtSixthPart(second.jobId); aside(second.jobId)
    hashed(db); assertEquals(referenced(db,second.jobId,first.jobId,1),4)
    val secondRun=run(db,second.jobId)
    assertEquals(store.references(second.jobId).keySet.filter(_._1==IndexingStage.Annotation),Set((IndexingStage.Annotation,0,0),(IndexingStage.Annotation,1,0)))
    // `superseded`: stopped at its sixth part and Failed for good; then its source got a newer revision.
    val superseded=ingested(messages(0,202)); stoppedAtSixthPart(superseded.jobId)
    val failing=claim(); assertEquals(failing.jobId,superseded.jobId); archive.fail(failing,IndexingBudget.exceededCode)
    aside(appended(superseded.sessionId,messages(0,203),1).jobId)
    // `failed`: stopped likewise and Failed for good at its source's head.
    val failed=ingested(messages(0,202)); stoppedAtSixthPart(failed.jobId)
    val terminal=claim(); assertEquals(terminal.jobId,failed.jobId); archive.fail(terminal,IndexingBudget.exceededCode)
    // `running`: stopped likewise, claimed again, and Running under that lease when its source gets a newer revision:
    // below its source's head and not Failed.
    val running=ingested(messages(0,202)); stoppedAtSixthPart(running.jobId)
    val lease=claim(); assertEquals(lease.jobId,running.jobId)
    aside(appended(running.sessionId,messages(0,203),1).jobId)
    assertEquals(List(first,retried,again,second,superseded,failed,running).map(receipt => state(receipt.jobId)),
      List(JobState.Complete,JobState.Complete,JobState.Queued,JobState.Queued,JobState.Failed,JobState.Failed,JobState.Running))
    val states=List("Complete","Queued","Failed")
    /** A job without a source row and the run of its rows: its own run, or for "Queued" a run it no longer holds. */
    def sourceless(c: java.sql.Connection,state: String,label: String,rows: UUID): (UUID,UUID) = {
      val id=UUID.randomUUID()
      assertEquals(Sql.exec(c,"INSERT INTO ch_jobs(id,session_id,revision,profile,state,run_id) VALUES(?,NULL,1,?,?,?)",id,label,state,if(state=="Queued") UUID.randomUUID() else rows),1)
      (id,rows)
    }
    def holds(c: java.sql.Connection,job: UUID,rows: UUID,window: Int): Unit =
      assertEquals(Sql.exec(c,"INSERT INTO ch_index_checkpoints(job_id,run_id,stage,window_ordinal,part,input_hash,output_hash,value) VALUES(?,?,'Embedding',?,0,repeat('0',64),repeat('0',64),'[[1.0]]')",job,rows,window),1)
    /** A reference of the run (`job`, `rows`), at coordinates no part of it has, to the embedding part `named`. */
    def names(c: java.sql.Connection,job: UUID,rows: UUID,at: Int,named: Part): Unit =
      assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
        SELECT ?,?,'Embedding',?,0,k.input_hash,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.output_hash FROM ch_index_checkpoints k
        WHERE k.job_id=? AND k.run_id=? AND k.stage='Embedding' AND k.window_ordinal=? AND k.part=?""",job,rows,at,named._1,named._2,named._3,named._4),1)
    def of(window: Int,part: Int): Part = (first.jobId,earlier.runId,window,part)
    val (holders,twin)=db.transaction { c =>
      // References of runs that have ended, each by one clause alone: `again`'s first run (its job holds another run),
      // `retried`'s second run (Complete), `superseded`'s run (Failed below its source's head). Each names a part of
      // `first` that nothing else names, and goes with it; `again`'s first run also names one that `second` names.
      names(c,again.jobId,againA,100000,of(0,0)); names(c,again.jobId,againA,100001,of(1,0))
      names(c,retried.jobId,retriedB,100000,of(1,1))
      names(c,superseded.jobId,failing.runId,100000,of(1,2))
      // References of runs that have not ended, each to a part of `first` that nothing else names: `failed`'s (Failed
      // at its source's head), `running`'s (Running below its source's head), and of three jobs without a source row,
      // one Complete, one that holds another run, one Failed.
      names(c,failed.jobId,terminal.runId,100000,of(1,3))
      names(c,running.jobId,lease.runId,100000,of(2,0))
      states.zipWithIndex.foreach { (state,index) => val (id,rows)=sourceless(c,state,s"referrer-$state",UUID.randomUUID()); names(c,id,rows,0,of(2,1+index)) }
      // `second`'s run also names a part of `retried`'s first run: the second run's part at those coordinates is not named.
      names(c,second.jobId,secondRun,100000,(retried.jobId,retriedA,2,0))
      // Three jobs without a source row that hold a part each, in the same three states.
      val holders=states.map { state => val (id,rows)=sourceless(c,state,s"holder-$state",UUID.randomUUID()); holds(c,id,rows,0); id }
      // No server gives two jobs one run: a job without a source row that carries `first`'s run and holds a part at the
      // coordinates of `first`'s last one, which `second`'s run names. `first`'s part there is not named.
      val (twin,_)=sourceless(c,"Complete","holder-twin",earlier.runId); holds(c,twin,earlier.runId,3)
      names(c,second.jobId,secondRun,100001,(twin,earlier.runId,3,0))
      (holders,twin)
    }
    // What each class holds, by the rows above.
    def in(job: UUID,rows: UUID): String = s"(k.job_id='$job' AND k.run_id='$rows')"
    val named=s"(${in(first.jobId,earlier.runId)} AND (k.window_ordinal=0 OR (k.window_ordinal,k.part) IN((1,3),(2,0),(2,1),(2,2),(2,3))))"
    val pinned=s"($named OR (${in(retried.jobId,retriedA)} AND (k.window_ordinal,k.part)=(2,0)))"
    val expected=List(
      "removable.earlier_run" -> (s"((${in(retried.jobId,retriedA)} OR ${in(again.jobId,againA)}) AND NOT $pinned)",2*parts-1),
      "removable.published" -> (s"((${in(first.jobId,earlier.runId)} OR ${in(retried.jobId,retriedB)}) AND NOT $pinned)",(parts-9)+parts),
      "removable.superseded" -> (s"k.job_id='${superseded.jobId}'",5),
      "pinned" -> (pinned,9+1),
      "open" -> (s"(k.job_id IN('${second.jobId}','${running.jobId}') OR (k.job_id='${again.jobId}' AND k.run_id<>'$againA'))",1+5+5),
      "failed_at_head" -> (s"k.job_id='${failed.jobId}'",5),
      "no_source" -> (s"k.job_id IN(${(twin::holders).map(id => s"'$id'").mkString(",")})",3+1))
    def weighed(where: String): (Long,Long) = db.transaction(c => Sql.one(c,s"SELECT count(*),coalesce(sum(pg_column_size(k.value)),0) FROM ch_index_checkpoints k WHERE k.stage='Embedding' AND $where")(r => (r.getLong(1),r.getLong(2))).get)
    val before=counted(config)
    assertEquals((before.exit,before.lines.map(_.takeWhile(_!='|')),before.lines.last),(0,keys,"EMBPARTS.result|complete"),before.err)
    val counts=before.counters
    val all=weighed("TRUE")
    assertEquals(all._1,(4*parts+4*5+1+3+1).toLong)
    // Every class: its parts as written out here, and its parts and their stored bytes as the table holds them.
    expected.foreach { case (name,(where,size)) => assertEquals(((counts(name),counts(s"$name.bytes")),counts(name)),(weighed(where),size.toLong),name) }
    val removable=expected.take(3).map((name,_) => (counts(name),counts(s"$name.bytes")))
    assertEquals(((counts("parts"),counts("parts.bytes")),(counts("removable"),counts("removable.bytes"))),(all,(removable.map(_._1).sum,removable.map(_._2).sum)))
    assertEquals(expected.map((name,_) => counts(name)).sum,all._1,"every part is in one class")
    // The references to embedding parts: four of runs that have ended; of the others `second`'s six, and one each of
    // `failed`, `running` and the three jobs without a source row.
    assertEquals((counts("references.ended"),counts("references.other"),stored(db)),(4L,6L+1+1+3,(all._1.toInt,15)))
    // Counts only: no id and no stored value.
    assert(!"[0-9a-f]{8}-[0-9a-f]{4}-".r.findFirstIn(before.lines.mkString("\n")).isDefined,before.lines.toString)
    assertEquals(before.lines.filterNot(_.startsWith("EMBPARTS.database|")).map(_.dropWhile(_!='|').drop(1)).filterNot(value => value.matches("[0-9]+") || value=="complete"),Nil)
    // The removals: the worker's for every claim that switched, and passes of the maintenance until one removes nothing.
    unretired.switched.foreach(archive.retire)
    Iterator.continually { val left=stored(db)._1; store.maintenance.retire.unsafeRunSync(); left-stored(db)._1 }.takeWhile(_>0).foreach(_ => ())
    val left=weighed("TRUE")
    assertEquals((all._1-left._1,all._2-left._2),(counts("removable"),counts("removable.bytes")))
    // Three of the ended runs' references went with the parts they named; the fourth names a part that stays.
    assertEquals(stored(db),(left._1.toInt,15-3))
    val after=counted(config).counters
    val kept=List("pinned","open","failed_at_head","no_source")
    assertEquals(List("removable","removable.earlier_run","removable.published","removable.superseded").map(after),List(0L,0L,0L,0L))
    assertEquals((kept.map(after),kept.map(name => after(s"$name.bytes"))),(kept.map(counts),kept.map(name => counts(s"$name.bytes"))))
    assertEquals((after("parts"),after("references.ended"),after("references.other")),(kept.map(counts).sum,1L,11L))
    expected.drop(3).foreach { case (name,(where,size)) => assertEquals((after(name),after(s"$name.bytes")),weighed(where),name) }
  }}

  test("a database without the service's tables is refused, and nothing is counted: EMBPARTS.result|refused-missing-objects, exit 3") {
    PostgresAdapter.required()
    val config=Fixtures.config()
    val ran=counted(config.copy(jdbcUrl=config.jdbcUrl.take(config.jdbcUrl.lastIndexOf('/')+1)+"postgres"))
    assertEquals((ran.exit,ran.lines.last),(3,"EMBPARTS.result|refused-missing-objects"),ran.err)
    assert(ran.lines.head.startsWith("EMBPARTS.missing|") && ran.lines.size==2,ran.lines.toString)
  }
}
