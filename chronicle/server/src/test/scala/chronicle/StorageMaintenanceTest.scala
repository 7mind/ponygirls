package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import scala.concurrent.duration.*

/** What the suites of the maintenance, the epochs and the lifecycle (slice F4 of the storage ports) arrange alike. */
object ArchiveStateFixtures {
  import UploadFixtures.{Content,header,pi}
  /** A session of one question, and the same session with an answer appended. */
  val question: Content = header(3)++pi("u1","s","user","question",1)
  val answered: Content = question++pi("a1","u1","assistant","answer",2)
  /** A session that does not continue `question`: its ingest as a later revision replaces the head's content. */
  val rewritten: Content = header(3)++pi("u9","s","user","another question",1)
  def source(): SourceIdentity = UploadFixtures.source()
  def revision(identity: SourceIdentity,expected: Int,content: Content): IngestRequest = UploadFixtures.request(identity,expected,content)
  def claim(store: ContractStore,owner: String,lease: Int=300): Claim =
    store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),lease).getOrElse(throw new AssertionError(s"no job of $owner to claim"))
  private def rows(claim: Claim): ProblemRows = ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))
  /** The claim's revision published by the port alone: staged and switched, and no retirement after the switch. */
  def switched(store: ContractStore,claim: Claim): Boolean = store.archive.publishProblems(claim,rows(claim))
  /** The claim's revision published as the worker publishes it: the switch, then the retirement of what it replaced. */
  def published(store: ContractStore,claim: Claim): ContentView = {
    assert(switched(store,claim)); store.archive.retire(claim)
    store.archive.session(claim.owner,claim.sessionId).view
  }
  /** A publication of the claim that the store stops at its pieces: its passages stay staged, and nothing is published. */
  def stopped(store: ContractStore,claim: Claim): UUID = {
    store.failing(StoreFault(StoreOperation.StagePieces(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    val failure=try { store.archive.publishProblems(claim,rows(claim)); None } catch { case failed: StorageFailure => Some(failed.failureClass) }
    assert(failure.contains(StorageFailureClass.DeadlineExceeded),s"the publication was to stop at its pieces: $failure")
    store.staged(claim.jobId).getOrElse(throw new AssertionError("the stopped publication staged nothing"))
  }
  /** One pass, step by step in the loop's order (EpochMaintenance), each step's failure raised. */
  def pass(store: ContractStore): Unit = {
    val steps=store.maintenance
    (steps.pruneCandidates *> steps.deletePurged *> steps.sweepUploads *> steps.tune *> steps.sweepStaged *> steps.retire).unsafeRunSync()
  }
  /** What `reader` reads of the session through the ports, by its default view and by each of `views`, and of the jobs
    * it may see: every answer as text, a refusal as its code. A case compares what it read at two moments. */
  def reads(store: ContractStore,reader: String,id: UUID,views: List[ContentView]): List[String] = {
    val archive=store.reader
    def read(name: String)(body: => Any): String = name+" "+(try body.toString catch { case refused: DomainError => s"refused ${refused.code}" })
    (None::views.map(Some(_))).flatMap { view =>
      List(read(s"readSession $view")(archive.readSession(reader,id,view)),read(s"messages $view")(archive.messages(reader,id,0,100,view)),read(s"chunks $view")(archive.pageChunks(reader,id,0,100,view)),
        read(s"passages $view")(archive.passages(reader,id,0,100,view)))++view.toList.flatMap { pinned =>
        List(read(s"find $pinned")(archive.searchSessionMessages(reader,id,pinned,"question",None,10,ReadBudget.unrestricted)),read(s"raw $pinned")(store.raw(reader,id,pinned.revision)),
          read(s"context $pinned")(archive.readMessageContext(reader,id,pinned,Span("u1",0,8),0,64,ReadBudget.unrestricted)))
      }
    }++List(read("session")(archive.session(reader,id)),read("statuses")(archive.statuses(reader,0,100)))
  }
}

/** The store's maintenance on both stores (StorageMaintenance; slice F4 of the storage ports): what a port can tell of
  * its steps. A pass changes no answer of a read of content, and the security epoch alone tells of it, by the staged
  * generations it removed (AccessEpochs); a second pass changes nothing at all; what a purge left is removed and the
  * source stays purged; a staged generation without a run goes and one with a run stays; a retirement that nothing
  * ran is completed, and the embedding parts of ended runs go with it while their decisions stay (the situations of a
  * job and its run are EmbeddingPartRetirementContract's). In memory two steps find nothing to do (no literal-search aids, nothing to tune): there the cases
  * hold that they change nothing. Part uploads (UploadStore; slice F6): once `sweepUploads` has run nothing is left
  * of what an ended attempt received, while the attempt's state answers as before, its head reads as before and
  * takes its next append, also when another attempt took the place after the head, and no other step changes any of
  * these answers; an attempt whose lease ended is recorded Expired at the pass and not before; an ended attempt that
  * did not commit is forgotten after the retention and not before, and a committed one is kept. Not here: whether
  * what an ended attempt received is still there before the sweep. The port promises its removal by the maintenance
  * at the latest and lets a store remove it at any earlier moment (UploadStore, ''What is kept''), and nothing that
  * a port answers tells which. That PostgreSQL keeps it until `sweepUploads`, or until the next writer after the
  * head, is UploadBoundaryTest's; that the in-memory archive keeps it until its sweep is that archive's own way,
  * which nothing asserts. Nor here: how a step is bounded and how it passes a writer by (rows per statement, skipped
  * rows, the try of a source's lock), which stay in the PostgreSQL-only suites that read the tables
  * (EpochIngestTest, UploadBoundaryTest, StagedGenerationTest). */
abstract class StorageMaintenanceContract(adapter: StoreAdapter) extends munit.FunSuite {
  import ArchiveStateFixtures.*
  override val munitTimeout=adapter.caseBound(2.minutes)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** The parts every case here needs: it drives a worker, whose job is claimed and published. */
  private val worked=List(StorePart.Content,StorePart.Jobs,StorePart.Publications)
  private def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  private def code(body: => Any): String = intercept[DomainError](body).code
  /** Everything a pass has work on, each of one kind: a's session with a replaced head and a publication of each
    * revision, the first replaced and its retirement not run; a's purged session; b's session, shared with c, whose
    * job ended with a staged generation. Returns the readers' sessions with the views pinned on them. */
  private def arranged(s: ContractStore): (List[(String,UUID,List[ContentView])],UUID,UUID,UUID) = {
    val archive=s.archive
    val kept=source(); val first=archive.ingest("a",revision(kept,0,question))
    val older=published(s,claim(s,"a"))
    archive.ingest("a",revision(kept,1,rewritten))
    val replacing=claim(s,"a"); assert(switched(s,replacing))
    val newer=archive.session("a",first.sessionId).view
    val purged=archive.ingest("a",revision(source(),0,question)).sessionId
    s.purge(purged)
    val shared=source(); val stale=archive.ingest("b",revision(shared,0,question))
    s.share("b","c")
    val attempt=claim(s,"b"); val staged=stopped(s,attempt)
    // The attempt's failure queues the job again; the newer head then ends it superseded, its run without a claim.
    archive.fail(attempt,"synthetic-failure")
    archive.ingest("b",revision(shared,1,answered))
    assertEquals(s.job(stale.jobId).error,Some(Jobs.supersededRevision))
    val views=List(("a",first.sessionId,List(older,newer,ContentView(1,None),ContentView(2,None))),("a",purged,List(ContentView(1,None))),
      ("b",stale.sessionId,List(ContentView(1,None),ContentView(2,None))),("c",stale.sessionId,List(ContentView(1,None),ContentView(2,None))),("c",first.sessionId,List(older)))
    (views,purged,stale.jobId,staged)
  }
  private def answers(s: ContractStore,views: List[(String,UUID,List[ContentView])]): List[String] = views.flatMap((reader,id,pinned) => reads(s,reader,id,pinned).map(line => s"$reader $id $line"))
  /** What the hooks tell of the work a pass has. */
  private def work(s: ContractStore,purged: UUID,job: UUID): (Int,Option[UUID],Int) = (s.leftBehind(purged),s.staged(job),s.retirements)

  // The answers compared are the reads of the archive's content. The epochs are no part of them: the pass removes a
  // staged generation, and the deletion of a generation advances the security epoch (AccessEpochs), which the case
  // states for itself.
  on(worked++List(StorePart.Accounts,StorePart.Find,StorePart.Context)*)("a pass changes no answer of a read of content: of a replaced head, of a replaced generation, of a purged source, of a session whose job's staged work it removes; the security epoch alone tells of it, by the staged generation it removed") { store { s =>
    val (views,purged,job,staged)=arranged(s)
    val before=answers(s,views)
    val due=work(s,purged,job)
    assert(due._1>0 && due._2.contains(staged) && due._3>0,s"the pass has work of every kind: $due")
    val (security,indexing)=(s.epochs.security(),s.epochs.indexing())
    pass(s)
    assertEquals(work(s,purged,job),(0,None,0),"the pass did its work")
    assertEquals(answers(s,views),before)
    assert(before.exists(_.contains("refused not-found")) && before.exists(_.contains("question")),"the answers compared hold content and refusals")
    assert(s.epochs.security()>security,"the removal of the staged generation advances the security epoch: a reading held across the pass is asked again")
    assertEquals(s.epochs.indexing(),indexing)
  }}
  on(worked++List(StorePart.Accounts,StorePart.Find,StorePart.Context)*)("a second pass right after a pass changes nothing: no answer, no job, no epoch, nothing left to do") { store { s =>
    val (views,purged,job,_)=arranged(s)
    pass(s)
    def all()=(answers(s,views),s.queue.rows.map(row => row.job.id -> s.queueRow(row.job.id)).toMap,s.epochs.security(),s.epochs.indexing(),work(s,purged,job))
    val after=all()
    pass(s)
    assertEquals(all(),after)
  }}
  on(worked++List(StorePart.Find,StorePart.Context)*)("every step of a store without work succeeds and changes nothing, alone and through the loop") { store { s =>
    val id=s.archive.ingest("a",revision(source(),0,question)).sessionId
    val view=published(s,claim(s,"a"))
    val before=(reads(s,"a",id,List(view)),s.epochs.security(),s.epochs.indexing())
    val steps=s.maintenance
    List(steps.tune,steps.retire,steps.sweepStaged,steps.sweepUploads,steps.deletePurged,steps.pruneCandidates).foreach(_.unsafeRunSync())
    pass(s)
    assertEquals((reads(s,"a",id,List(view)),s.epochs.security(),s.epochs.indexing()),before)
  }}
  on(worked++List(StorePart.Accounts)*)("the loop runs the store's steps an interval after it started, and not before") { store { s =>
    val purged=s.archive.ingest("a",revision(source(),0,question)).sessionId
    s.purge(purged)
    val interval=7.seconds
    (for {
      sleeps <- Queue.unbounded[IO,(FiniteDuration,Deferred[IO,Unit])]
      _ <- EpochMaintenance.resource(s.maintenance,logstage.IzLogger(),interval,duration => Deferred[IO,Unit].flatMap(gate => sleeps.offer(duration -> gate) *> gate.get)).use { _ =>
        for {
          (waited,elapsed) <- sleeps.take.timeout(10.seconds)
          _ <- IO { assertEquals(waited,interval); assert(s.leftBehind(purged)>0,"nothing before the interval") }
          _ <- elapsed.complete(())
          // The loop asks for its next interval once the pass ended.
          _ <- sleeps.take.timeout(60.seconds)
          _ <- IO(assertEquals(s.leftBehind(purged),0))
        } yield ()
      }
    } yield ()).unsafeRunSync()
  }}
  on(worked++List(StorePart.Accounts)*)("a failed pass reports the original cause, including defects, then resumes only at the next tick") { store { s =>
    import izumi.logstage.api.Log
    import scala.jdk.CollectionConverters.*
    val purged=s.archive.ingest("a",revision(source(),0,question)).sessionId
    s.purge(purged)
    val steps=new FailingMaintenance(s.maintenance)
    val classified=new IllegalArgumentException("classified")
    val common=new IllegalStateException("common")
    val defect=new RuntimeException("unexpected")
    steps.failures.refuse(PortOperation.DeletePurged,() => StorageFailure(StorageFailureClass.Fault,None,classified))
    steps.failures.refuse(PortOperation.DeletePurged,() => ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.UnitTooLong,Some(common)))
    steps.failures.refuse(PortOperation.DeletePurged,() => defect)
    val warnings=new java.util.concurrent.ConcurrentLinkedQueue[Log.Entry]()
    val logger=logstage.IzLogger(Log.Level.Warn,List(new izumi.logstage.api.logger.LogSink {
      def flush(entry: Log.Entry): Unit = { warnings.add(entry); () }
    }))
    val origins=List(classified,common,defect)
    Queue.unbounded[IO,Deferred[IO,Unit]].flatMap { ticks =>
      EpochMaintenance.resource(steps,logger,EpochMaintenance.interval,_ => Deferred[IO,Unit].flatMap(tick => ticks.offer(tick) *> tick.get)).use { _ =>
        val tick=ticks.take.timeout(60.seconds)
        tick.flatMap(_.complete(())).replicateA_(origins.size) *> tick.flatMap { next =>
          IO {
            assert(s.leftBehind(purged)>0)
            assertEquals(warnings.asScala.toList.flatMap(_.message.args.map(_.value).collect { case error: Throwable => error }),origins)
          } *> next.complete(()) *> tick.void
        }
      }
    }.unsafeRunSync()
    assertEquals(s.leftBehind(purged),0)
  }}
  on(worked++List(StorePart.Accounts)*)("release cancels a running pass and waits for its step's cleanup without reporting a failure") { store { s =>
    val purged=s.archive.ingest("a",revision(source(),0,question)).sessionId
    s.purge(purged)
    val steps=s.maintenance
    val log=new WorkerLog
    val cancelled=(for {
      started <- Deferred[IO,Unit]
      stopped <- Deferred[IO,Unit]
      held = new StorageMaintenance {
        export steps.{pruneCandidates,sweepUploads,tune,sweepStaged,retire,collectIndex}
        def deletePurged: IO[Unit] = (started.complete(()) *> IO.never[Unit]).onCancel(stopped.complete(()).void) *> steps.deletePurged
      }
      _ <- EpochMaintenance.resource(held,log.logger,EpochMaintenance.interval,_ => IO.unit).use(_ => started.get.timeout(60.seconds))
      released <- stopped.tryGet
    } yield released).unsafeRunSync()
    assertEquals(cancelled,Some(()))
    assertEquals(log.lines,Nil)
    assert(s.leftBehind(purged)>0)
  }}
  on(worked++List(StorePart.Accounts)*)("what a purge left of a source is removed by deletePurged alone; the source stays purged and another source of its owner stays whole") { store { s =>
    val archive=s.archive
    val gone=source(); val purged=archive.ingest("a",revision(gone,0,question))
    archive.ingest("a",revision(gone,1,answered))
    val kept=source(); val other=archive.ingest("a",revision(kept,0,question)).sessionId
    s.purge(purged.sessionId)
    assert(s.leftBehind(purged.sessionId)>0,"the purge leaves the revisions' stored content for the maintenance")
    val epochs=(s.epochs.security(),s.epochs.indexing())
    val steps=s.maintenance
    List(steps.pruneCandidates,steps.sweepUploads,steps.tune,steps.sweepStaged,steps.retire).foreach(_.unsafeRunSync())
    assert(s.leftBehind(purged.sessionId)>0,"no other step removes it")
    steps.deletePurged.unsafeRunSync()
    assertEquals(s.leftBehind(purged.sessionId),0)
    assertEquals((s.epochs.security(),s.epochs.indexing()),epochs,"removing what a purge left advances no epoch")
    // The tombstone stays: the source is not readable and its identity takes no new revision.
    assertEquals(code(archive.session("a",purged.sessionId)),"not-found")
    assertEquals(code(archive.ingest("a",revision(gone,2,answered))),"gone")
    assertEquals(code(archive.ingest("a",revision(gone,0,question))),"gone")
    assertEquals(archive.messages("a",other,0,100,None).messages.map(_.text),List("question"))
    assertEquals(s.raw("a",other,1).files.map(_.content),List(question.raw))
    assertEquals(archive.ingest("a",revision(kept,1,answered)).revision,2)
  }}
  on(worked++List(StorePart.Accounts)*)("a staged generation whose job ended is removed by sweepStaged, and the job's retry publishes afresh") { store { s =>
    val archive=s.archive
    val receipt=archive.ingest("a",revision(source(),0,question))
    val attempt=claim(s,"a")
    val staged=stopped(s,attempt)
    // A terminal failure ends the job; its run keeps the staged generation until the sweep.
    archive.fail(attempt,IndexingBudget.exceededCode)
    assertEquals(s.job(receipt.jobId).state,JobState.Failed)
    assertEquals(s.staged(receipt.jobId),Some(staged))
    val (security,indexing)=(s.epochs.security(),s.epochs.indexing())
    s.maintenance.sweepStaged.unsafeRunSync()
    assertEquals(s.staged(receipt.jobId),None)
    assert(s.epochs.security()>security,"the removal is the deletion of a generation"); assertEquals(s.epochs.indexing(),indexing)
    assertEquals(archive.session("a",receipt.sessionId).view,ContentView(1,None))
    s.retry(receipt.jobId)
    val view=published(s,claim(s,"a"))
    assert(view.generationId.exists(_!=staged),s"the retried run stages a generation of its own: $view")
    assertEquals(code(archive.pageChunks("a",receipt.sessionId,0,100,Some(ContentView(1,Some(staged))))),"not-found")
    assert(archive.pageChunks("a",receipt.sessionId,0,100,Some(view)).total>0)
  }}
  on(worked*)("sweepStaged leaves the staged generation of a run that continues: queued again, the job resumes and publishes it") { store { s =>
    val archive=s.archive
    val receipt=archive.ingest("a",revision(source(),0,question))
    val attempt=claim(s,"a")
    val staged=stopped(s,attempt)
    archive.fail(attempt,"synthetic-failure")
    assertEquals(s.job(receipt.jobId).state,JobState.Queued)
    val epochs=(s.epochs.security(),s.epochs.indexing())
    pass(s)
    assertEquals(s.staged(receipt.jobId),Some(staged))
    assertEquals((s.epochs.security(),s.epochs.indexing()),epochs,"a pass that removes no generation advances no epoch")
    assertEquals(published(s,claim(s,"a")),ContentView(1,Some(staged)))
  }}
  on(worked++List(StorePart.Find,StorePart.Context)*)("a retirement that nothing ran after the switch is completed by retire, and the replaced generation's view reads as before") { store { s =>
    val archive=s.archive
    val identity=source(); val receipt=archive.ingest("a",revision(identity,0,question))
    val first=published(s,claim(s,"a"))
    assertEquals(s.retirements,0)
    archive.ingest("a",revision(identity,1,rewritten))
    assert(switched(s,claim(s,"a")))
    val second=archive.session("a",receipt.sessionId).view
    assert(s.retirements>0,"the switch leaves the replaced generation's retirement")
    val before=reads(s,"a",receipt.sessionId,List(first,second))
    val epochs=(s.epochs.security(),s.epochs.indexing())
    val steps=s.maintenance
    List(steps.pruneCandidates,steps.deletePurged,steps.sweepUploads,steps.tune,steps.sweepStaged).foreach(_.unsafeRunSync())
    assert(s.retirements>0,"no other step completes it")
    steps.retire.unsafeRunSync()
    assertEquals(s.retirements,0)
    assertEquals(reads(s,"a",receipt.sessionId,List(first,second)),before)
    assertEquals((s.epochs.security(),s.epochs.indexing()),epochs,"a retirement deletes no generation and advances no epoch")
    assert(archive.pageChunks("a",receipt.sessionId,0,100,Some(first)).total>0,"the replaced generation is still a view")
  }}
  on(worked++List(StorePart.Find,StorePart.Context,StorePart.PartRetirement)*)("the embedding parts of a published run that nothing removed after the switch are removed by retire; the decisions stay; a second pass changes nothing") { store { s =>
    val archive=s.archive
    val receipt=archive.ingest("a",revision(source(),0,question))
    // A worker that stops after its switch: its run's one decision and one embedding part stay.
    val stopping=ModelFixtures.worker(new EmbeddingPartFixtures.Unretired(archive),new WindowReuseFixtures.Annotator("goal"),new WindowReuseFixtures.Vectors,s.config,new WorkerLog().logger)
    assert(stopping.once.unsafeRunSync())
    def accepted: (Int,Int) = (s.acceptedParts(receipt.jobId,IndexingStage.Annotation),s.acceptedParts(receipt.jobId,IndexingStage.Embedding))
    assertEquals((s.job(receipt.jobId).state,accepted),(JobState.Complete,(1,1)))
    val view=archive.session("a",receipt.sessionId).view
    def told()=(reads(s,"a",receipt.sessionId,List(view)),s.epochs.security(),s.epochs.indexing())
    val before=told()
    val steps=s.maintenance
    List(steps.pruneCandidates,steps.deletePurged,steps.sweepUploads,steps.tune,steps.sweepStaged).foreach(_.unsafeRunSync())
    assertEquals(accepted,(1,1),"no other step removes them")
    steps.retire.unsafeRunSync()
    assertEquals(accepted,(1,0))
    assertEquals(told(),before,"the removal changes no answer of a read and advances no epoch")
    val after=(accepted,s.written(receipt.jobId),told())
    pass(s)
    assertEquals((accepted,s.written(receipt.jobId),told()),after)
  }}
  on(worked++List(StorePart.PartRetirement)*)("the worker's retirement completes its own source's alone and removes its own run's embedding parts alone; the maintenance's the others'") { store { s =>
    val archive=s.archive
    val (annotator,vectors)=(new WindowReuseFixtures.Annotator("goal"),new WindowReuseFixtures.Vectors)
    def lane(of: SessionArchive): Worker = ModelFixtures.worker(of,annotator,vectors,s.config,new WorkerLog().logger)
    def accepted(job: UUID): (Int,Int) = (s.acceptedParts(job,IndexingStage.Annotation),s.acceptedParts(job,IndexingStage.Embedding))
    // A worker that stops after its switch, and one whose retirement is observed where it begins.
    val stopping=lane(new EmbeddingPartFixtures.Unretired(archive))
    var pending=Option.empty[Int]
    val worker=lane(new ForwardingArchive(archive) { override def retire(c: Claim): Unit = { pending=Some(s.retirements); super.retire(c) } })
    /** A source of `owner` with two revisions, each published, the second by `last`: it replaces the first's
      * generation. Each run accepted one decision and one embedding part. Returns the two jobs. */
    def replaced(owner: String,last: Worker): (UUID,UUID) = {
      val identity=source(); val first=archive.ingest(owner,revision(identity,0,question)).jobId
      assert(stopping.once.unsafeRunSync())
      val second=archive.ingest(owner,revision(identity,1,rewritten)).jobId
      assert(last.once.unsafeRunSync())
      (first,second)
    }
    // Another owner's source, whose two runs have ended without a retirement; then the worker's own.
    val (otherFirst,otherSecond)=replaced("b",stopping)
    val (first,own)=replaced("a",worker)
    val both=pending.getOrElse(fail("the worker did not retire after its switch"))
    val left=s.retirements
    assert(left>0 && left<both,s"one source's retirement is left: $both, then $left")
    // Of the embedding parts the worker removed its own run's: its decision stays, and so do the parts of the ended
    // runs of its source's earlier job and of the other source's jobs.
    val jobs=List(own,first,otherFirst,otherSecond)
    assertEquals(jobs.map(accepted),List((1,0),(1,1),(1,1),(1,1)))
    s.maintenance.retire.unsafeRunSync()
    assertEquals(s.retirements,0)
    assertEquals(jobs.map(accepted),List.fill(4)((1,0)))
  }}

  // Part uploads (UploadStore). What an attempt received and no revision holds is read through the store's hooks
  // (ContractStore.stagedMessages, uploadRecord): no port reads it, which is what the cases hold beside them. Of an
  // attempt that has ended the cases read it once a sweep has run, when the port says what is left (nothing, and the
  // attempt cleaned), and not before, when it says nothing.
  private val answer=UploadFixtures.pi("a1","u1","assistant","answer",2)
  private def attempt(uploads: UploadStore,owner: String,identity: SourceIdentity,expected: Int,whole: UploadFixtures.Content,base: Option[UploadFixtures.Content],sent: UploadFixtures.Content): UUID = {
    val id=uploads.open(owner,UploadFixtures.declaration(identity,expected,whole,base)).uploadId
    UploadFixtures.send(uploads,owner,id,UploadFixtures.part(0,sent))
    id
  }
  on(worked++List(StorePart.Uploads,StorePart.Find,StorePart.Context)*)("what ended upload attempts received is gone once sweepUploads has run, after a head and of a source that never was; no step changes what a port answers of them or of their heads, which take their next append; no epoch moves, and a second pass changes nothing") { store { s =>
    val archive=s.archive; val uploads=s.uploads(s.config,UploadPolicy.production)
    val (kept,other)=(source(),source())
    val first=archive.ingest("a",revision(kept,0,question)).sessionId
    val second=archive.ingest("a",revision(other,0,question)).sessionId
    // An aborted append, an append whose commit failed, and an aborted upload of a new source.
    val another=UploadFixtures.pi("a1","u1","assistant","another answer",2)
    val aborted=attempt(uploads,"a",kept,1,answered,Some(question),answer)
    uploads.abort("a",aborted)
    val failed=attempt(uploads,"a",other,1,answered,Some(question),another)
    assertEquals(code(uploads.commit("a",failed)),"content-mismatch")
    val unborn=attempt(uploads,"a",source(),0,question,None,question)
    uploads.abort("a",unborn)
    val attempts=List(aborted,failed,unborn)
    // What the port answers of an ended attempt, whatever its store has done with what it received: how it ended,
    // and what its parts brought, by their counts and the last one's digest.
    def states(): List[UploadState] = attempts.map(uploads.status("a",_))
    assertEquals(states().map(state => (state.phase,state.failure,state.receivedParts,state.receivedMessages,state.receivedRawBytes,state.lastPartSha256)),
      List((UploadPhase.Aborted,None,answer),(UploadPhase.Failed,Some("content-mismatch"),another),(UploadPhase.Aborted,None,question)).map { (phase,failure,sent) =>
        (phase,failure,1,sent.messages.size,sent.raw.getBytes(UTF_8).length.toLong,Some(UploadFixtures.part(0,sent).sha256))
      })
    val views=List(ContentView(1,None),ContentView(2,None))
    def answers(): List[String] = reads(s,"a",first,views)++reads(s,"a",second,views)
    /** Everything a port answers here: the attempts' states, the reads of the two heads, the epochs. */
    def told()=(states(),answers(),s.epochs.security(),s.epochs.indexing())
    val before=told()
    val steps=s.maintenance
    // Whether a step, or the attempt's own end, has removed what the attempts received no port tells before the sweep
    // (UploadStore, ''What is kept''): the case asserts what is answered, and after the sweep what is left.
    List(steps.pruneCandidates,steps.deletePurged,steps.tune,steps.sweepStaged,steps.retire).foreach(_.unsafeRunSync())
    assertEquals(told(),before,"no other step changes what a port answers of an ended attempt")
    steps.sweepUploads.unsafeRunSync()
    def left(): (List[Int],List[Option[UploadRecord]]) = (attempts.map(s.stagedMessages),attempts.map(s.uploadRecord))
    val swept=(List(0,0,0),List(UploadPhase.Aborted,UploadPhase.Failed,UploadPhase.Aborted).map(phase => Option(UploadRecord(1,phase,true))))
    assertEquals(left(),swept,"after sweepUploads nothing is left of what an ended attempt received, and the attempt is kept")
    assertEquals(told(),before,"and it answers as before")
    pass(s)
    assertEquals((left(),told()),(swept,before),"a second pass")
    // The heads take their next append, by upload and by ingest, where the ended attempts had received theirs.
    val next=attempt(uploads,"a",kept,1,answered,Some(question),answer)
    assertEquals(uploads.commit("a",next).revision,2)
    assertEquals(archive.ingest("a",revision(other,1,answered)).revision,2)
    List(first,second).foreach { id =>
      assertEquals((archive.messages("a",id,0,100,None).messages.map(_.text),s.raw("a",id,2).files.map(_.content)),(List("question","answer"),List(answered.raw)))
    }
  }}
  on(worked++List(StorePart.Uploads)*)("an upload attempt whose lease has ended is recorded Expired at the pass, and not before; one whose lease has not ended is left Open with what it received") { store { s =>
    val lease=10.minutes
    val uploads=s.uploads(s.config,UploadPolicy(lease,UploadPolicy.production.liveAttemptsPerOwner))
    val identity=source(); s.archive.ingest("a",revision(identity,0,question))
    val ending=attempt(uploads,"a",identity,1,answered,Some(question),answer)
    val renewed=source()
    val lasting=uploads.open("a",UploadFixtures.declaration(renewed,0,answered,None)).uploadId
    s.advance(lease-1.minute)
    pass(s)
    assertEquals(List(ending,lasting).map(id => (s.uploadRecord(id).map(_.phase),s.stagedMessages(id))),List((Some(UploadPhase.Open),1),(Some(UploadPhase.Open),0)),"no lease has ended")
    // A part renews the second attempt's lease; then the first one's ends.
    UploadFixtures.send(uploads,"a",lasting,UploadFixtures.part(0,question))
    s.advance(2.minutes)
    assertEquals(s.uploadRecord(ending),Some(UploadRecord(1,UploadPhase.Open,false)),"an ended lease that nothing has recorded")
    s.maintenance.sweepUploads.unsafeRunSync()
    assertEquals((s.uploadRecord(ending),s.stagedMessages(ending)),(Some(UploadRecord(1,UploadPhase.Expired,true)),0),"recorded and removed by the pass")
    assertEquals((s.uploadRecord(lasting),s.stagedMessages(lasting)),(Some(UploadRecord(1,UploadPhase.Open,false)),1))
    assertEquals((uploads.status("a",ending).phase,code(UploadFixtures.send(uploads,"a",ending,UploadFixtures.part(1,answer)))),(UploadPhase.Expired,"upload-expired"))
    UploadFixtures.send(uploads,"a",lasting,UploadFixtures.part(1,answer))
    assertEquals(uploads.commit("a",lasting).revision,1)
  }}
  on(worked++List(StorePart.Uploads)*)("the sweep of an ended upload attempt leaves what the attempt that took its place has received: abort A, open B, B receives, sweep, commit B") { store { s =>
    val archive=s.archive; val uploads=s.uploads(s.config,UploadPolicy.production)
    val identity=source()
    val id=archive.ingest("a",revision(identity,0,question)).sessionId
    val a=attempt(uploads,"a",identity,1,question++UploadFixtures.pi("a1","u1","assistant","abandoned answer",2),Some(question),UploadFixtures.pi("a1","u1","assistant","abandoned answer",2))
    uploads.abort("a",a)
    val delta=answer++UploadFixtures.pi("u2","a1","user","next question",3)
    val b=attempt(uploads,"a",identity,1,question++delta,Some(question),delta)
    pass(s)
    assertEquals((s.stagedMessages(a),s.stagedMessages(b)),(0,2))
    assertEquals(uploads.commit("a",b).revision,2)
    assertEquals(archive.messages("a",id,0,100,None).messages.map(_.text),List("question","answer","next question"))
    assertEquals(s.raw("a",id,2).files.head.content,(question++delta).raw)
    assertEquals(List(a,b).map(s.uploadRecord).toSet,Set(Option(UploadRecord(1,UploadPhase.Aborted,true)),Option(UploadRecord(1,UploadPhase.Committed,true))))
  }}
  on(worked++List(StorePart.Uploads)*)("an ended upload attempt that did not commit is forgotten after the retention, and not before, and its intent with it; a committed attempt is kept") { store { s =>
    val uploads=s.uploads(s.config,UploadPolicy.production)
    val open=UploadFixtures.declaration(source(),0,question,None)
    val aborted=uploads.open("a",open).uploadId
    UploadFixtures.send(uploads,"a",aborted,UploadFixtures.part(0,question))
    uploads.abort("a",aborted)
    val kept=UploadFixtures.declaration(source(),0,question,None)
    val committed=uploads.open("a",kept).uploadId
    UploadFixtures.send(uploads,"a",committed,UploadFixtures.part(0,question))
    val receipt=uploads.commit("a",committed)
    val other=open.copy(metadata=open.metadata.copy(title="another declaration"))
    // Not before the retention: an hour short of it the attempt is kept, with nothing left of what it received, and
    // binds its intent.
    s.advance(Uploads.retention-1.hour)
    pass(s)
    assertEquals((s.uploadRecord(aborted),code(uploads.open("a",other))),(Some(UploadRecord(1,UploadPhase.Aborted,true)),"conflict"))
    assertEquals(uploads.status("a",aborted).phase,UploadPhase.Aborted)
    s.advance(2.hours)
    pass(s)
    assertEquals(s.uploadRecord(aborted),None)
    assertEquals(List(code(uploads.status("a",aborted)),code(UploadFixtures.send(uploads,"a",aborted,UploadFixtures.part(1,answer))),code(uploads.commit("a",aborted)),code(uploads.abort("a",aborted))),List.fill(4)("not-found"))
    assertEquals((uploads.status("a",committed).phase,uploads.open("a",kept).receipt,s.uploadRecord(committed)),(UploadPhase.Committed,Some(receipt),Some(UploadRecord(1,UploadPhase.Committed,true))))
    // The forgotten attempt was its intent's last: another declaration opens the intent anew.
    val again=uploads.open("a",other)
    assertEquals((again.phase,s.uploadRecord(again.uploadId).map(_.attempt)),(UploadPhase.Open,Some(1)))
  }}

  // The stored vectors of a space of the form `text` and their erasure
  // (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R17, SV.R19, SV.R20, SV.R24): a vector belongs
  // to an owner's text, and a pass erases it once no piece of that owner refers to it, in `deletePurged` and in
  // `retire`. The cases state both forms (ContractStore.form): a space of the form `piece` has no such vector at any
  // moment, and each piece its own.
  private val (east,north,up)=(List(1.0,0.0,0.0),List(0.0,1.0,0.0),List(0.0,0.0,1.0))
  private val everything=SearchFilter(None,None,None,None,Nil)
  private def pair(owner: String,text: String): (String,String) = (owner,StoredVector.key(text))
  /** The owners' texts that have a stored vector are `pairs`, in a space of the form `text`; none in one of the form `piece`. */
  private def assertStored(s: ContractStore,clue: String,pairs: (String,String)*): Unit = assertEquals(s.textVectors,if(s.form==SpaceForm.Text) pairs.toSet else Set.empty[(String,String)],clue)
  private def fresh(): SourceIdentity = Fixtures.snapshot().source.copy(producerSessionId=UUID.randomUUID().toString)
  /** The revision after `expected` of the source `identity`: one message a piece, each published with its vector. */
  private def embedded(s: ContractStore,owner: String,identity: SourceIdentity,expected: Int,pieces: List[(String,List[Double])]): UUID = {
    val base=Fixtures.snapshot()
    val messages=pieces.zipWithIndex.map { case ((text,_),index) => Message(s"m$index",None,"user",text,None,index) }
    val raw=messages.map(value => Wire.encode(Message.codecJson,value).noSpaces).mkString("","\n","\n")
    val receipt=s.archive.ingest(owner,base.copy(source=identity,expectedRevision=expected,messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw)))
    val taken=claim(s,owner)
    assertEquals(taken.sessionId,receipt.sessionId)
    val chunks=messages.map(message => Fragments.split(List(message)).head.copy(sessionId=receipt.sessionId,summary="synthetic summary"))
    assert(s.archive.publish(taken,chunks.zip(pieces.map(_._2)).map(IndexedChunk.apply)))
    receipt.sessionId
  }
  /** The sessions that a search by meaning returns for `reader` at `vector`, each with its score to a millionth. */
  private def nearest(s: ContractStore,reader: String,vector: List[Double]): List[(UUID,Double)] =
    s.search.search(reader,SearchQuery("",SearchMode.Semantic,everything,100,0),Some(vector)).hits.map(hit => hit.session.id -> math.rint(hit.score*1e6)/1e6)

  on(worked++List(StorePart.Accounts,StorePart.Search,StorePart.StoredForm)*)("SV.R20, N4, N18: an owner's purge leaves, after one pass, no vector of the texts that only the purged session had among that owner's, and leaves the vector of a text that another session of the owner has and another owner's vector of the same text; the purge itself and the steps between erase nothing, and deletePurged and retire each do") { store { s =>
    val one=embedded(s,"a",fresh(),0,List("a text of both sessions" -> east,"a text of the first alone" -> north))
    val two=embedded(s,"a",fresh(),0,List("a text of both sessions" -> north,"a text of the second alone" -> up))
    val other=embedded(s,"b",fresh(),0,List("a text of both sessions" -> up))
    val all=List(pair("a","a text of both sessions"),pair("a","a text of the first alone"),pair("a","a text of the second alone"),pair("b","a text of both sessions"))
    assertStored(s,"published",all*)
    s.purge(one)
    assertStored(s,"a purge erases nothing",all*)
    val steps=s.maintenance
    List(steps.pruneCandidates,steps.sweepUploads,steps.tune,steps.sweepStaged).foreach(_.unsafeRunSync())
    assertStored(s,"no other step erases",all*)
    steps.deletePurged.unsafeRunSync()
    assertStored(s,"after deletePurged",pair("a","a text of both sessions"),pair("a","a text of the second alone"),pair("b","a text of both sessions"))
    // The text that both sessions had keeps the vector that the purged one stored first (SV.R6): the second session's
    // piece of it is ranked by that, where in a space of the form `piece` it has its own.
    assertEquals(nearest(s,"a",east),List(two -> (if(s.form==SpaceForm.Text) 1.0 else 0.0)))
    assertEquals(nearest(s,"b",up),List(other -> 1.0))
    // The pass's other place: what the second purge left goes with `retire`. The other owner's vector stays.
    s.purge(two)
    steps.retire.unsafeRunSync()
    assertStored(s,"after retire",pair("b","a text of both sessions"))
    assertEquals((nearest(s,"a",east),nearest(s,"b",up)),(Nil,List(other -> 1.0)))
    // A second pass finds nothing to erase and changes nothing.
    pass(s)
    assertStored(s,"after a second pass",pair("b","a text of both sessions"))
  }}

  on(worked++List(StorePart.Accounts,StorePart.Search,StorePart.StoredForm)*)("N4, SV.R20: a text whose last piece is purged and which the same owner publishes again before the pass keeps its vector, and the new piece is ranked by it; purged in turn, the next pass erases it") { store { s =>
    val first=embedded(s,"a",fresh(),0,List("a text published twice" -> east))
    s.purge(first)
    val again=embedded(s,"a",fresh(),0,List("a text published twice" -> north))
    assertStored(s,"published again before the pass",pair("a","a text published twice"))
    pass(s)
    assertStored(s,"after the pass",pair("a","a text published twice"))
    // The owner's earlier vector of the text ranks the new piece (SV.R6); of the form `piece` the piece's own does.
    assertEquals((nearest(s,"a",east),nearest(s,"a",north)),if(s.form==SpaceForm.Text) (List(again -> 1.0),List(again -> 0.0)) else (List(again -> 0.0),List(again -> 1.0)))
    s.purge(again)
    pass(s)
    assertStored(s,"after the second purge and a pass")
    // The text published a third time has the vector that it is then given.
    val third=embedded(s,"a",fresh(),0,List("a text published twice" -> up))
    assertEquals(nearest(s,"a",up),List(third -> 1.0))
  }}

  on(worked++List(StorePart.Accounts,StorePart.Search,StorePart.Archive,StorePart.StoredForm)*)("SV.R17: between a purge's commit and the next pass no search of any mode and no Archive read by a reader who could read the session has a hit of it, and an exact ranking over a scope that held it neither ranks nor counts its pieces") { store { s =>
    s.share("a","c")
    val purged=embedded(s,"a",fresh(),0,List("a purged finding" -> east))
    val kept=embedded(s,"a",fresh(),0,List("a kept finding" -> north))
    s.purge(purged)
    assertStored(s,"before the pass",pair("a","a purged finding"),pair("a","a kept finding"))
    for(reader <- List("a","c")) {
      for(mode <- List(SearchMode.Lexical,SearchMode.Semantic,SearchMode.Hybrid)) {
        val found=s.search.search(reader,SearchQuery(if(mode==SearchMode.Semantic) "" else "finding",mode,everything,100,0),Option.when(mode!=SearchMode.Lexical)(east))
        assertEquals((found.hits.map(_.session.id),found.total),(List(kept),1),s"$reader $mode")
      }
      val scoped=s.search.search(reader,SearchQuery("",SearchMode.Semantic,everything,100,0),SessionScope(List(purged,kept),Nil),Some(east),ReadBudget.unrestricted)
      assertEquals((scoped.hits.map(_.session.id),scoped.total),(List(kept),1),s"$reader under a scope")
      for(expression <- List("mode:semantic finding","finding","mode:lexical finding")) {
        val parsed=ArchiveExpression.parse(expression)
        val rows=s.archiveIndex.browse(reader,ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true),parsed,if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,east)))
        assertEquals(rows.rows.map(_.head.id),List(kept),s"$reader, the Archive, $expression")
      }
    }
    pass(s)
    assertStored(s,"after the pass",pair("a","a kept finding"))
    assertEquals(nearest(s,"c",north),List(kept -> 1.0))
  }}

  if(adapter.lastPhase) on(worked++List(StorePart.Search,StorePart.StoredForm)*)("SV.R20: a replaced generation's retirement and the removal of an abandoned staged generation leave, after the pass that makes them, no vector of the texts that only they had, and every vector that a served piece of the owner refers to") { store { s =>
    val replacedSource=fresh()
    val session=embedded(s,"a",replacedSource,0,List("a replaced text" -> east,"a text of both revisions" -> north))
    // The next revision replaces the content; its publication switches, and nothing retires what it replaced.
    val base=Fixtures.snapshot()
    val messages=List("a text of both revisions","a new text").zipWithIndex.map((text,index) => Message(s"r$index",None,"user",text,None,index))
    val raw=messages.map(value => Wire.encode(Message.codecJson,value).noSpaces).mkString("","\n","\n")
    s.archive.ingest("a",base.copy(source=replacedSource,expectedRevision=1,messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw)))
    val replacing=claim(s,"a")
    assert(s.archive.publish(replacing,messages.zip(List(up,east)).map((message,vector) => IndexedChunk(Fragments.split(List(message)).head.copy(sessionId=session,summary="synthetic summary"),vector))))
    // A second owner's publication is stopped after its pieces: staged, with their vectors, and no search row.
    val staging=s.archive.ingest("b",revision(ArchiveStateFixtures.source(),0,question))
    val attempt=claim(s,"b")
    s.failing(StoreFault(StoreOperation.SearchEntries(0),StorageFailureClass.DeadlineExceeded,FaultEffect.Refused,1))
    assertEquals(try { s.archive.publishProblems(attempt,ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(attempt))); None } catch { case failed: StorageFailure => Some(failed.failureClass) },Some(StorageFailureClass.DeadlineExceeded))
    val staged=s.staged(staging.jobId).getOrElse(fail("the stopped publication staged nothing"))
    val ofStaged=s.textVectors.filter(_._1=="b")
    assertEquals(ofStaged.nonEmpty,s.form==SpaceForm.Text,"the staged pieces have their vectors")
    val ofSession=List(pair("a","a replaced text"),pair("a","a text of both revisions"),pair("a","a new text"))
    assertStored(s,"before the pass",(ofSession++ofStaged)*)
    // A pass while the staged generation's run may continue it: the replaced generation's text goes with `retire`, and
    // the staged pieces' vectors stay, each named by a staged piece's reference (N13).
    pass(s)
    assertStored(s,"after a pass",(ofSession.tail++ofStaged)*)
    assertEquals(s.staged(staging.jobId),Some(staged))
    // The text of both revisions keeps the vector of the first (SV.R6).
    assertEquals(nearest(s,"a",north).headOption,Some(session -> (if(s.form==SpaceForm.Text) 1.0 else 0.0)))
    // The staged generation's job ends; the sweep removes the generation, and the retirement after it in the same
    // pass erases the vectors that only its pieces referred to.
    s.archive.fail(attempt,IndexingBudget.exceededCode)
    pass(s)
    assertEquals(s.staged(staging.jobId),None)
    assertStored(s,"after the pass that removed the staged generation",ofSession.tail*)
  }}
}
final class StorageMaintenanceDummyTest extends StorageMaintenanceContract(MemoryAdapter) {
  test("the tick choice routes waits to the supplied callback only when selected, and serving still accepts a transport override") {
    import chronicle.plugins.StoreModules
    import distage.{Activation,ModuleDef}
    val called=new java.util.concurrent.atomic.AtomicBoolean(false)
    val manual=EpochMaintenance.Schedule(7.seconds,_ => IO(called.set(true)))
    val choices=EpochTicks.withManual(manual)
    val overridden=StoreModules.production.overriddenBy(new ModuleDef { make[EpochMaintenance.Schedule].fromValue(manual) })
    val injector=ChronicleInjector()
    def probe(schedule: EpochMaintenance.Schedule): IO[Boolean] = schedule.sleep(Duration.Zero) *> IO(called.getAndSet(false))
    val selected=(for {
      real <- injector.produceGet[EpochMaintenance.Schedule](choices,Activation(EpochTicks -> EpochTicks.Real)).use(probe)
      driven <- injector.produceGet[EpochMaintenance.Schedule](choices,Activation(EpochTicks -> EpochTicks.Manual)).use(probe)
      supplied <- injector.produceGet[EpochMaintenance.Schedule](overridden).use(probe)
    } yield (real,driven,supplied)).unsafeRunSync()
    assertEquals(selected,(false,true,true))
  }
}
final class StorageMaintenancePostgresTest extends StorageMaintenanceContract(PostgresAdapter)
final class StorageMaintenanceClickHouseTest extends StorageMaintenanceContract(chronicle.storage.clickhouse.ClickHouseAdapter)
/** The same on stores whose configured embedding space is of the form `text`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24, SV.R26). */
final class StorageMaintenanceDummyPieceTest extends StorageMaintenanceContract(new MemoryFormAdapter(SpaceForm.Piece))
final class StorageMaintenancePostgresPieceTest extends StorageMaintenanceContract(new PostgresFormAdapter(SpaceForm.Piece))
