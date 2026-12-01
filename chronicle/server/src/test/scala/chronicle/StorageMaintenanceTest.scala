package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.api.*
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
  * ran is completed. In memory three steps find nothing to do (no literal-search aids, no uploads, nothing to tune):
  * there the cases hold that they change nothing. Not here: how a step is bounded and how it passes a writer by (rows
  * per statement, skipped rows, the try of a source's lock), which stay in the PostgreSQL-only suites that read the
  * tables (EpochIngestTest, UploadBoundaryTest, StagedGenerationTest); and the upload cases (an ended attempt's staging
  * swept while the head stays whole, an attempt Expired at the pass and not before), which wait for the uploads'
  * port (slice F6). */
abstract class StorageMaintenanceContract(adapter: StoreAdapter) extends munit.FunSuite {
  import ArchiveStateFixtures.*
  override val munitTimeout=2.minutes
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
  test("a pass changes no answer of a read of content: of a replaced head, of a replaced generation, of a purged source, of a session whose job's staged work it removes; the security epoch alone tells of it, by the staged generation it removed") { store { s =>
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
  test("a second pass right after a pass changes nothing: no answer, no job, no epoch, nothing left to do") { store { s =>
    val (views,purged,job,_)=arranged(s)
    pass(s)
    def all()=(answers(s,views),s.queue.rows.map(row => row.job.id -> s.queueRow(row.job.id)).toMap,s.epochs.security(),s.epochs.indexing(),work(s,purged,job))
    val after=all()
    pass(s)
    assertEquals(all(),after)
  }}
  test("every step of a store without work succeeds and changes nothing, alone and through the loop") { store { s =>
    val id=s.archive.ingest("a",revision(source(),0,question)).sessionId
    val view=published(s,claim(s,"a"))
    val before=(reads(s,"a",id,List(view)),s.epochs.security(),s.epochs.indexing())
    val steps=s.maintenance
    List(steps.tune,steps.retire,steps.sweepStaged,steps.sweepUploads,steps.deletePurged,steps.pruneCandidates).foreach(_.unsafeRunSync())
    pass(s)
    assertEquals((reads(s,"a",id,List(view)),s.epochs.security(),s.epochs.indexing()),before)
  }}
  test("the loop runs the store's steps an interval after it started, and not before") { store { s =>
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
  test("what a purge left of a source is removed by deletePurged alone; the source stays purged and another source of its owner stays whole") { store { s =>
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
  test("a staged generation whose job ended is removed by sweepStaged, and the job's retry publishes afresh") { store { s =>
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
  test("sweepStaged leaves the staged generation of a run that continues: queued again, the job resumes and publishes it") { store { s =>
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
  test("a retirement that nothing ran after the switch is completed by retire, and the replaced generation's view reads as before") { store { s =>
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
  test("the worker's retirement completes its own source's alone; the maintenance's the others'") { store { s =>
    val archive=s.archive
    def replaced(owner: String): Claim = {
      val identity=source(); archive.ingest(owner,revision(identity,0,question))
      published(s,claim(s,owner))
      archive.ingest(owner,revision(identity,1,rewritten))
      val replacing=claim(s,owner); assert(switched(s,replacing)); replacing
    }
    val own=replaced("a"); replaced("b")
    val both=s.retirements
    archive.retire(own)
    val left=s.retirements
    assert(left>0 && left<both,s"one source's retirement is left: $both, then $left")
    s.maintenance.retire.unsafeRunSync()
    assertEquals(s.retirements,0)
  }}
}
final class StorageMaintenanceDummyTest extends StorageMaintenanceContract(MemoryAdapter)
final class StorageMaintenancePostgresTest extends StorageMaintenanceContract(PostgresAdapter)
