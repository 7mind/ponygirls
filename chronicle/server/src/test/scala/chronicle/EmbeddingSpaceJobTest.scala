package chronicle

import cats.effect.{Deferred,IO,Resource}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** What the cases of a job that embeds a session again share
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, 4.6 to 5.3): a worker's lane of the process
  * of a store, which keeps what its models were asked and what the worker said of each window, and what a case reads
  * of a job that failed at an expected window. */
object EmbeddingSpaceJobCases extends munit.Assertions {
  import WindowReuseFixtures.{Annotator,Vectors}
  /** The code of a job that failed at an expected window without a decision. */
  val unmatchedCode="annotation-decision-unmatched"
  /** The value of every component that a lane's embedder answers beyond the three of WindowReuseFixtures.Vectors. */
  val furtherComponent=0.5
  /** A worker of the process of `s`. Its annotation model decides as WindowReuseFixtures.Annotator does under
    * `label`, and the lane keeps the first message of every window that the model was asked for; its embedder counts
    * its requests and answers vectors of the dimensions of the process's embedding space, as that process's
    * embedding service does (the three components of WindowReuseFixtures.Vectors, and `furtherComponent` for each
    * dimension beyond them); its archive keeps, for every window whose decision the worker read, the claim and
    * whether the worker said that the window is of published content. */
  final class Lane(s: ContractStore,label: String) {
    private val (annotator,asked)=(new Annotator(label),new ConcurrentLinkedQueue[String]())
    private val said=new ConcurrentLinkedQueue[(UUID,Int,Boolean)]()
    private val claims=new java.util.concurrent.ConcurrentHashMap[UUID,Claim]()
    val vectors=new Vectors
    val log=new WorkerLog
    /** The first messages of the windows for which every answer of the lane's annotation model is one that the
      * worker rejects (`model-output/truncated`), while a case names them: none unless it does. */
    @volatile var rejected: Set[String] = Set.empty
    private val recording=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = {
        val first=window.fragments.head.messageId
        IO(asked.add(first)) *> (if(rejected(first)) IO.raiseError(DomainError("model-output/truncated","a synthetic truncated answer")) else annotator.annotate(owner,window,previous))
      }
    }
    private val archive=new ForwardingArchive(s.archive) {
      override def windowDecision(c: Claim,key: CheckpointKey,published: Boolean): WindowDecision = { claims.put(c.jobId,c); said.add((c.jobId,key.window,published)); super.windowDecision(c,key,published) }
    }
    private val embedder=new Embedder {
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = vectors.documents(owner,text).map(_.map(_.padTo(s.config.embedding.dimensions,furtherComponent)))
      def query(owner: String,text: String): IO[List[Double]] = vectors.query(owner,text)
    }
    private val worker=ModelFixtures.worker(archive,recording,embedder,s.config,log.logger)
    private def counted(body: => Unit): (List[String],Int) = { asked.clear(); vectors.calls.set(0); body; (asked.asScala.toList,vectors.calls.get) }
    /** One job, claimed and run to the end of its attempt: the first message of each window that the annotation
      * model was asked for, in the order of the requests, and the number of embedding requests. */
    def once(): (List[String],Int) = counted(assert(worker.once.unsafeRunSync(),"no job to claim"))
    /** The same over every job that the lane can claim, one after another, until none is left. */
    def drained(): (List[String],Int) = counted(while(worker.once.unsafeRunSync()) ())
    /** For each window of the job whose decision the worker read: whether it said, at its last read of it, that the
      * window is of published content. */
    def published(job: UUID): List[(Int,Boolean)] = said.asScala.toList.collect { case (`job`,window,flag) => window->flag }.toMap.toList.sortBy(_._1)
    /** The claim under which the worker last read a window's decision for the job. */
    def claim(job: UUID): Claim = Option(claims.get(job)).getOrElse(fail(s"the worker read no window's decision for $job"))
    /** The worker's lines that name the job, in their order. */
    def lines(job: UUID): List[String] = log.lines.filter(_.contains(s"jobId=$job"))
  }
  /** What a reader reads of the session's publication. */
  def read(s: ContractStore,owner: String,session: UUID): PublicationFixtures.Content = PublicationFixtures.content(s,owner,session,s.archive.session(owner,session).view)
  /** The summaries of the passages that the session publishes, in their order. */
  def summaries(s: ContractStore,owner: String,session: UUID): List[String] = read(s,owner,session).passages.map(_.summary)
  /** The job of the session's head under the profile of the process of `s`. */
  def job(s: ContractStore,session: UUID): UUID = EmbeddingSpaceCases.headJob(s,session,s.config.profile).getOrElse(fail(s"no job of the head of $session under the deployment's profile"))
  /** The job failed at its window `window` of `total` as an expected window without a decision fails (U7.R13): Failed
    * at once with the code, in the stage Annotation, its one attempt charged and no hold; and the worker said, in
    * this order, what stood in the decision's place (`compared`: the line's fields from the published generation on),
    * that the window failed, and that the job did. */
  def failedUnmatched(s: ContractStore,lane: Lane,job: UUID,window: Int,total: Int,compared: String,clue: String)(using munit.Location): Unit = {
    assertEquals(s.job(job),JobRecord(JobState.Failed,1,Some(unmatchedCode),Some(IndexingStage.Annotation),0,None),clue)
    val lines=lane.lines(job).filter(line => List("window decision unmatched","window failed","job failed").exists(line.startsWith))
    assertEquals(lines.size,3,s"$clue: $lines")
    assertEquals(lines(0).replaceFirst(" fence=\\d+ "," "),s"window decision unmatched jobId=$job windowOrdinal=$window totalWindows=$total $compared",clue)
    assert(lines(1).matches(s"window failed jobId=$job fence=\\d+ windowOrdinal=$window totalWindows=$total stage=annotation annotationAttempt=checkpoint .* code=$unmatchedCode .*"),s"$clue: ${lines(1)}")
    assert(lines(2).startsWith(s"job failed jobId=$job code=$unmatchedCode "),s"$clue: ${lines(2)}")
  }
}

/** The job that embeds a session again, on the stores with publications
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md: U7.R13, reuse or fail; U7.R14 and U7.R16,
  * what it reads of the earlier publication and what it publishes; U7.R18, a later revision; U7.R30, the run that it
  * continues). A case publishes under the fixture's profile, with a worker or by the ports, starts the store under
  * another embedding space (ContractStore.under), and runs a worker of that process: by what the annotation model
  * and the embedder were asked, what the worker said of each window and of a failure, the job as the store keeps
  * it, its run's references and what a reader then reads. The states that no port writes are
  * EmbeddingSpaceJobTest's, by SQL. What the read of one window answers in each state is
  * PublishedDecisionContract's. Two cases go through a sequence of spaces (U7.R24: a third space while the archive is
  * embedded again, and a return to the earlier one), with what each reader is answered after each start; a third
  * goes to a space of other dimensions and back, from the start to the answers ([[resized]]). */
abstract class EmbeddingSpaceJobContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(2.minutes)
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceCases.{annotated,kept,space}
  import EmbeddingSpaceJobCases.*
  import PublishedDecisionCases.{Session,decisionOf,inputs,lease,lineage,plain,published}
  import WindowReuseFixtures.{message,messages,request}
  import IndexCheckpoints.annotation
  protected def store(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  /** The case of a change to an embedding space of `dimensions` dimensions, which the fixture's space does not have,
    * on a store of this suite: `run` is given the store, and what the case calls with the store's process under the
    * other space once that start is made. A store's suite frames the case with what only that store keeps for vectors
    * of one width, and asserts there what only it can read of the start (U7.R7). */
  protected def resized(dimensions: Int)(run: (ContractStore,ContractStore => Unit) => Unit): Unit
  private val decision=IndexingStage.Annotation
  private val none=Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)]
  private def appended(s: ContractStore,owner: String,session: UUID,values: List[Message],revision: Int): IngestReceipt =
    s.archive.ingest(owner,request(values,Some(s.headSnapshot(owner,session).source),revision))
  private def root(lane: Lane,job: UUID,windows: Int): Boolean = lane.lines(job).exists(_.matches(s"publication started jobId=$job fence=\\d+ totalWindows=$windows publication=root"))
  /** What `reader` is answered at one moment of a sequence of embedding spaces: the three counts, of which no session
    * waits, and by a semantic search the sessions `embedded`, or the refusal with the moment's two numbers while
    * `pending` of its sessions are still to be embedded again. */
  private def moment(s: ContractStore,reader: String,embedded: Set[UUID],pending: Int,clue: String)(using munit.Location): Unit = {
    import EmbeddingSpaceSearchCases.{answered,asking,hits,near,refusal}
    assertEquals(s.search.embeddingProgress(reader),EmbeddingProgress(embedded.size,pending,0),s"$clue: the three counts of $reader")
    assertEquals(answered(hits(s.search.search(reader,asking(SearchMode.Semantic),Some(near)))),if(pending>0) refusal(embedded.size,pending) else Right(embedded),s"$clue: the semantic search of $reader")
  }
  /** The read of the decision of the claim's window `index` for `input`, as a worker makes it for a window that is
    * not of published content, which was to take a decision of another run. */
  private def taken(s: ContractStore,of: Claim,index: Int,input: Json): Unit = s.archive.windowDecision(of,annotation(of,index,input),false) match {
    case WindowDecision.Reused(_) => ()
    case other => fail(s"the decision of window $index was to be taken from a run that the job continues: $other")
  }

  test("U7.R13, U7.R14, U7.R16, N3: a job at the published revision takes every window's decision from the run of the published version that governs it, sends no annotation request, embeds every piece itself and publishes a root that reads as the publication did; after its switch its embedding parts are gone and its references to the decisions of the earlier profile's runs stay") { store { s =>
    val made=lineage(s)
    val before=read(s,"a",made.session); val replaced=published(s,made.session)
    val changed=s.under(space(s.config,"space-2"))
    val embedding=job(changed,made.session)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(Nil,13),"no annotation request, and the 13 embedding parts of the 202 pieces")
    assertEquals(changed.job(embedding),JobRecord(JobState.Complete,1,None,None,0,None))
    assertEquals(changed.evidence(embedding).reservations,0,"no annotation attempt reserved")
    assertEquals(lane.published(embedding),List(0->true,1->true,2->true,3->true))
    assert(root(lane,embedding,4),lane.lines(embedding).toString)
    assertEquals(changed.references(embedding),Map((decision,0,0)->(made.jobs(0),0,0),(decision,1,0)->(made.jobs(0),1,0),(decision,2,0)->(made.jobs(2),2,0),(decision,3,0)->(made.jobs(2),3,0)))
    assertEquals((changed.acceptedParts(embedding,decision),changed.acceptedParts(embedding,IndexingStage.Embedding)),(0,0),"it decided nothing itself, and its embedding parts went after its switch")
    val after=read(changed,"a",made.session)
    assertEquals(after.passages.map(_.summary),List("goal s0","goal s64","goal s128","goal s192"))
    assertEquals(after,before,"the passages, summaries and tags of what was published stay")
    assert(published(changed,made.session)!=replaced)
  }}

  test("a published backfill can finish while the only annotation slot is blocked") { store { s =>
    val source=s.archive.ingest("b",Fixtures.snapshot())
    new Lane(s,"before").once()
    val config=space(s.config,"space-2").copy(indexing=s.config.indexing.copy(annotationSessions=1,embeddingSessions=1))
    val changed=s.under(config)
    val backfill=job(changed,source.sessionId)
    val heldUntil=changed.now.plusSeconds(600)
    changed.plant(backfill)(_.copy(until=Some(heldUntil)))
    val fresh=changed.archive.ingest("a",Fixtures.snapshot())
    // Whether the backfill waits is read from what the worker does with it, not from a time: a publication takes as
    // long as the store needs (on ClickHouse 4.9 to 5.1 s from the release at a host load of 17 to 26, of which the
    // embedding lane's idle second and 2.9 to 3.3 s in publishProblems). Once the backfill is released the embedding
    // lane is its only taker: a claim that this lane begins then and that answers nothing while the backfill was
    // never taken, or the backfill handed to the annotation lane, is the wait. So is a lane that asks for an
    // annotation permit while another has asked and not given it back: the annotation lane is the only one to ask,
    // one request after the other, and a lane that waits there claims nothing and hands nothing over. A worker that
    // does none of these and publishes nothing (no embedding lane runs) gives no event: `silent` ends the case then,
    // because munit's bound does not stop a body that blocks its thread. It is half the case's bound, and no measure
    // of the wait: the events above are.
    val silent=FiniteDuration(munitTimeout.toMillis/2,MILLISECONDS)
    val released=new java.util.concurrent.atomic.AtomicBoolean(false)
    val taken=new java.util.concurrent.atomic.AtomicBoolean(false)
    (for {
      annotationStarted <- Deferred[IO,Unit]
      backfillEnded <- Deferred[IO,Either[String,Unit]]
      archive=new ForwardingArchive(changed.archive) {
        override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = {
          val due=released.get && scope==ClaimScope.ForStage(IndexLane.Embedding)
          val claimed=super.claim(profiles,scope,lease,large)
          if(claimed.exists(_.jobId==backfill)) taken.set(true)
          else if(due && claimed.isEmpty && !taken.get) backfillEnded.complete(Left("the embedding lane asked for a job after the release and was given none")).unsafeRunSync()
          claimed
        }
        override def handoff(c: Claim,next: IndexLane): Boolean = {
          if(c.jobId==backfill && next==IndexLane.Annotation) backfillEnded.complete(Left("the embedding lane handed it to the annotation lane")).unsafeRunSync()
          super.handoff(c,next)
        }
        override def publishProblems(c: Claim,p: ProblemRows): Boolean = {
          val published=super.publishProblems(c,p)
          if(published && c.jobId==backfill) backfillEnded.complete(Right(())).unsafeRunSync()
          published
        }
      }
      permits <- ModelAdmission.make(config.indexing)
      admission=new ModelAdmission {
        private def alone(what: String,asked: java.util.concurrent.atomic.AtomicInteger,permit: Resource[IO,Unit]): Resource[IO,Unit] =
          Resource.make(IO(asked.incrementAndGet()).flatMap(asking => if(asking>1) backfillEnded.complete(Left(s"a second lane asked for $what while the first held it")).void else IO.unit))(_ => IO(asked.decrementAndGet()).void).flatMap(_ => permit)
        private val (sessions,requests)=(new java.util.concurrent.atomic.AtomicInteger,new java.util.concurrent.atomic.AtomicInteger)
        def annotationSession: Resource[IO,Unit] = alone("the annotation session",sessions,permits.annotationSession)
        def largeJob: Resource[IO,Boolean] = permits.largeJob
        def largeJobOwned: Resource[IO,Unit] = permits.largeJobOwned
        def request(purpose: ModelWorkload): Resource[IO,Unit] =
          if(purpose==ModelWorkload.IndexAnnotation) alone("an annotation request",requests,permits.request(purpose)) else permits.request(purpose)
      }
      model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          if(owner=="a") annotationStarted.complete(()).void *> IO.never
          else IO.raiseError(new AssertionError("published backfill called the annotation provider"))
      }
      embedder=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure {
          text.map(_ => List(1.0).padTo(config.embedding.dimensions,0.0))
        }
      }
      worker=WorkerFixture(archive,model,embedder,config,IndexProfileCatalog.current(config),admission,new WorkerLog().logger,ModelFixtures.failureBackoff,ModelFixtures.snapshots)
      _ <- worker.run.background.use { _ =>
        IO.race(backfillEnded.get,annotationStarted.get).flatMap {
          case Left(ended) => IO.pure(ended)
          case Right(()) => IO { changed.plant(backfill)(_.copy(until=None)); released.set(true) } *> backfillEnded.get
        }.timeoutTo(silent,IO.raiseError(new AssertionError(s"the backfill was neither published nor seen to wait in $silent"))).flatMap {
            case Left(waited) => IO.raiseError(new AssertionError(s"backfill waited behind the only annotation slot: $waited"))
            case Right(()) => IO {
              assertEquals(changed.job(backfill).state,JobState.Complete)
              assertEquals(changed.evidence(backfill).reservations,0)
              assertEquals(changed.archive.session("a",fresh.sessionId).indexedRevision,None)
            }
          }
      }
    } yield ()).unsafeRunSync()
  }}

  test("N1, N2, N4, N5, N6, N9, N27, N29: a job at the published revision whose window has no published decision that is verified for its input fails at once with annotation-decision-unmatched in the stage Annotation, whatever its attempts, and says what stood in the decision's place; no annotation request is sent, also where a run of a replaced generation, a superseded job, the run that the job continues or another source holds a decision for the same input; the worker goes on, the session stays published as it was, and a retry fails again without a request") { store { s =>
    val (window,x)=inputs(Fixtures.snapshot().messages,"goal").head
    val good=decisionOf(window,"goal")
    val otherSource=inputs(Fixtures.snapshot().messages.map(m => m.copy(text=m.text.dropRight(1)+"f")),"goal").head._2
    val otherCarry=Json.arr(window.sourceJson,Json.fromString("another carried passage"))
    assert(x!=otherSource && x!=otherCarry)
    def content(label: String): Option[String] = Some(IndexCheckpoints.hash(Json.fromString(label)))
    /** A session whose published run holds what `held` writes under its claim. */
    def scene(held: Claim => Unit): UUID = { val session=new Session; val q=session.next(s); held(q); s.storePublication(q,Nil); session.id }
    /** The same, after an earlier revision whose job holds what `earlier` writes and then is published and replaced
      * (`replaced`), or superseded. */
    def later(replaced: Boolean,earlier: Claim => Unit)(held: Claim => Unit): UUID = {
      val session=new Session; val a=session.next(s); earlier(a); if(replaced) s.storePublication(a,Nil)
      val q=session.next(s); held(q); s.storePublication(q,Nil); session.id
    }
    def referred(label: String,recordedFor: Json): UUID = later(true,a => s.archive.checkpoint(a,plain(a,0,x).copy(contentHash=content(label)),good)) { q =>
      assertEquals(s.archive.windowWork(q,plain(q,0,recordedFor).copy(contentHash=content(label))),Some(WindowWork.Reused(good)))
    }
    // Another source with the same text at the same position, whose unfinished job holds a decision for the input.
    s.archive.ingest("b",Fixtures.snapshot()); val elsewhere=claim(s,"b",lease)
    s.archive.checkpoint(elsewhere,annotation(elsewhere,0,x),good)
    val states=List[(String,UUID,String)](
      ("N1, a decision for a source that differs in one byte",scene(q => s.archive.checkpoint(q,annotation(q,0,otherSource),good)),"stored=own verified=none contentKey=true"),
      ("N2, a decision for another carried passage",scene(q => s.archive.checkpoint(q,annotation(q,0,otherCarry),good)),"stored=own verified=none contentKey=true"),
      ("N1, a reference recorded for that other source",referred("n1",otherSource),"stored=reference verified=none contentKey=true"),
      ("N2, a reference recorded for that other carried passage",referred("n2",otherCarry),"stored=reference verified=none contentKey=true"),
      ("N6, a decision whose input hash was made with another profile id",scene(q => s.archive.checkpoint(q,annotation(q,0,x).copy(inputHash=IndexCheckpoints.key(q.runId,"another-profile-id",q.revisionBinding.id,q.snapshot.digest,decision,0,0,ProblemPassages.identity,x).inputHash),good)),
        "stored=own verified=none contentKey=true"),
      ("N9 and N5, nothing at the window's coordinates",scene(_ => ()),"stored=none verified=none contentKey=false"),
      ("N4, a decision of the run of a generation that the published one replaced",later(true,a => s.archive.checkpoint(a,annotation(a,0,x),good))(_ => ()),"stored=none verified=none contentKey=false"),
      ("N27, a decision of a superseded job's run under a content hash",later(false,a => s.archive.checkpoint(a,annotation(a,0,x),good))(_ => ()),"stored=none verified=none contentKey=false"))
    // N29: the published decision is for another input, and the job that is unfinished at the change, whose run the
    // new job continues, holds a decision for the input.
    val kept=new Session
    val first=kept.next(s); s.archive.checkpoint(first,annotation(first,0,otherSource),good); s.storePublication(first,Nil)
    val unfinished=kept.next(s); s.archive.checkpoint(unfinished,annotation(unfinished,0,x),decisionOf(window,"continued"))
    val all=states:+(("N29, the run that the job continues holds a decision for the input",kept.id,"stored=own verified=none contentKey=true"))
    val generations=all.map((_,session,_) => published(s,session))
    val changed=s.under(space(s.config,"space-2"))
    assertEquals(changed.continuations.get((job(changed,kept.id),changed.run(job(changed,kept.id)))),Some((unfinished.jobId,unfinished.runId)))
    val lane=new Lane(changed,"asked")
    assertEquals(lane.drained(),(Nil,1),"no annotation request; a job that fails at its first window has embedded nothing, and the other source's job embeds its one part")
    // What the owner sees of each: the job Failed with the code and the stage, in the status read.
    val statuses=changed.reader.statuses("a",0,100).jobs.map(info => info.id->(info.state,info.error,info.failureStage)).toMap
    for(((name,session,compared),generation) <- all.zip(generations)) {
      val failed=job(changed,session)
      failedUnmatched(changed,lane,failed,0,1,s"publishedGeneration=$generation governingVersion=0 $compared",name)
      assertEquals(changed.evidence(failed).reservations,0,s"$name: no annotation attempt reserved")
      assertEquals((published(changed,session),changed.references(failed),lane.published(failed)),(generation,none,List(0->true)),name)
      assertEquals(statuses.get(failed),Some((JobState.Failed,Some(unmatchedCode),Some(IndexingFailureStage.Annotation))),name)
    }
    // The other source was never published: its job takes the decision of the run that it continues.
    assertEquals((changed.job(job(changed,elsewhere.sessionId)).state,summaries(changed,"b",elsewhere.sessionId)),(JobState.Complete,List("goal u")))
    // The owner's retry: the same window, the same failure, no request.
    val again=job(changed,all(5)._2)
    changed.retry(again)
    assertEquals(lane.once(),(Nil,0))
    val record=changed.job(again)
    assertEquals((record.state,record.error,record.stage),(JobState.Failed,Some(unmatchedCode),Some(IndexingStage.Annotation)))
    assertEquals(changed.evidence(again).reservations,0,"the retry reserved no annotation attempt")
    assertEquals(lane.lines(again).count(_.startsWith("window decision unmatched")),2)
  }}

  test("U7.R13, U7.R30: a job at a head ahead of its publication takes the windows of published content from the publication, takes from the run that it continues every window which that run had decided, under a content hash and without one, and sends requests only for the windows that no run of the session decided") { store { s =>
    val earlier=new Lane(s,"goal")
    val first=s.archive.ingest("a",request(messages(0,64)))
    assertEquals(earlier.once(),(List("s0"),4))
    appended(s,"a",first.sessionId,messages(0,266),1)
    val unfinished=claim(s,"a",lease)
    val windows=inputs(messages(0,266),"goal")
    assertEquals(windows.size,5)
    s.archive.checkpoint(unfinished,annotation(unfinished,1,windows(1)._2),decisionOf(windows(1)._1,"goal"))
    s.archive.checkpoint(unfinished,plain(unfinished,2,windows(2)._2),decisionOf(windows(2)._1,"goal"))
    val changed=s.under(space(s.config,"space-2"))
    val embedding=job(changed,first.sessionId)
    assertEquals(changed.continuations.get((embedding,changed.run(embedding))),Some((unfinished.jobId,unfinished.runId)))
    val lane=new Lane(changed,"goal")
    assertEquals(lane.once(),(List("s192","s256"),17),"requests for the two windows that no run decided, and every embedding part of the 266 pieces")
    assertEquals(changed.job(embedding).state,JobState.Complete)
    assertEquals(lane.published(embedding),List(0->true,1->false,2->false,3->false,4->false))
    assertEquals(changed.references(embedding),Map((decision,0,0)->(first.jobId,0,0),(decision,1,0)->(unfinished.jobId,1,0),(decision,2,0)->(unfinished.jobId,2,0)))
    assert(root(lane,embedding,5),lane.lines(embedding).toString)
    assertEquals(summaries(changed,"a",first.sessionId),List("goal s0","goal s64","goal s128","goal s192","goal s256"))
  }}

  test("U7.R11's step 1 after a worker stopped in the middle of phase W: a run of a job of another space that recorded its reference to the published decision of window 0 and went no further is claimed again; the next worker reads that reference as the run's accepted work, takes the other window from the publication, and sends no annotation request") { store { s =>
    val earlier=new Lane(s,"goal")
    val first=s.archive.ingest("a",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    val before=read(s,"a",first.sessionId)
    val changed=s.under(space(s.config,"space-2"))
    val embedding=job(changed,first.sessionId)
    // The attempt that stopped: the read of the publication and of the decision of window 0, as a worker makes them.
    val stopped=claim(changed,"a",lease)
    val (window,x)=inputs(messages(0,128),"goal").head
    val content=changed.archive.publishedContent(stopped).getOrElse(fail("the job reads its source's publication"))
    changed.archive.windowDecision(stopped,annotation(stopped,0,x),content.covers(window)) match {
      case WindowDecision.Reused(_) => ()
      case other => fail(s"the published decision of window 0 was to be taken: $other")
    }
    assertEquals((stopped.jobId,changed.references(embedding)),(embedding,Map((decision,0,0)->(first.jobId,0,0))))
    changed.advance((lease+1).seconds)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(Nil,8),"no annotation request, and the 8 embedding parts of the 128 pieces")
    assertEquals((lane.claim(embedding).runId,changed.job(embedding).state,changed.evidence(embedding).reservations),(stopped.runId,JobState.Complete,0),"the same run, and no annotation attempt reserved")
    assertEquals(lane.published(embedding),List(0->true,1->true))
    // Window 0 was the run's own accepted work; window 1 was taken from the publication.
    assert(lane.lines(embedding).exists(_.matches(s"windows accepted jobId=$embedding fence=\\d+ totalWindows=2 reusedDecisions=1")),lane.lines(embedding).toString)
    assertEquals(changed.references(embedding),Map((decision,0,0)->(first.jobId,0,0),(decision,1,0)->(first.jobId,1,0)))
    assertEquals(read(changed,"a",first.sessionId),before,"the passages, summaries and tags of what was published stay")
  }}

  test("N29, and the two windows at the end of the published revision: published content keeps its published decisions where the owner's retry had decided every window again, where the unfinished job of a head ahead had decided the published last window again, and where a superseded job holds another decision under a content hash while the published one has none; the window whose last fragment is of the last published message is expected, and the one with a fragment of the next message is not") { store { s =>
    val earlier=new Lane(s,"goal")
    // Owner a: the published decision has no content hash; a superseded job decided the window again under one; the
    // head's job is unfinished and holds nothing.
    val (window,x)=inputs(Fixtures.snapshot().messages,"goal").head
    val third=new Session
    val plainly=third.next(s); s.archive.checkpoint(plainly,plain(plainly,0,x),decisionOf(window,"goal")); s.storePublication(plainly,Nil)
    val superseded=third.next(s); s.archive.checkpoint(superseded,annotation(superseded,0,x),decisionOf(window,"another"))
    third.next(s)
    // Owner b: published at its head, and the owner's retry decided both windows again, for the published inputs.
    val retried=s.archive.ingest("b",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    s.retry(retried.jobId)
    val again=claim(s,"b",lease)
    val two=inputs(messages(0,128),"goal")
    two.indices.foreach(index => s.archive.checkpoint(again,annotation(again,index,two(index)._2),decisionOf(two(index)._1,"another")))
    // Owner c: the head is one message ahead. Its unfinished job decided the published last window again, for the
    // published input, and then the window beyond, whose input follows that decision.
    val ahead=s.archive.ingest("c",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    appended(s,"c",ahead.sessionId,messages(0,129),1)
    val unfinished=claim(s,"c",lease)
    val (three,decidedAgain)=(inputs(messages(0,129),"goal"),inputs(messages(0,129),index => if(index==0) "goal" else "another"))
    assertEquals((three.size,decidedAgain(1)._2,decidedAgain(2)._2==three(2)._2,three(2)._1.fragments.map(_.messagePosition)),(3,three(1)._2,false,Vector(128)))
    List(1,2).foreach(index => s.archive.checkpoint(unfinished,annotation(unfinished,index,decidedAgain(index)._2),decisionOf(decidedAgain(index)._1,"another")))
    val changed=s.under(space(s.config,"space-2"))
    val (a,b,c)=(job(changed,third.id),job(changed,retried.sessionId),job(changed,ahead.sessionId))
    assertEquals((changed.continuations.get((b,changed.run(b))),changed.continuations.get((c,changed.run(c)))),(Some((retried.jobId,again.runId)),Some((unfinished.jobId,unfinished.runId))))
    val lane=new Lane(changed,"asked")
    assertEquals(lane.drained(),(List("s128"),1+8+9),"one request, for the window beyond the publication")
    assertEquals(List(a,b,c).map(changed.job(_).state),List.fill(3)(JobState.Complete))
    assertEquals((summaries(changed,"a",third.id),changed.references(a),lane.published(a)),(List("goal u"),Map((decision,0,0)->(plainly.jobId,0,0)),List(0->true)))
    assertEquals((summaries(changed,"b",retried.sessionId),lane.published(b)),(List("goal s0","goal s64"),List(0->true,1->true)))
    assertEquals((summaries(changed,"c",ahead.sessionId),changed.references(c),lane.published(c)),
      (List("goal s0","goal s64","asked s128"),Map((decision,0,0)->(ahead.jobId,0,0),(decision,1,0)->(ahead.jobId,1,0)),List(0->true,1->true,2->false)))
  }}

  test("U7.R13: a job of a revision that does not continue the published one has no expected window: the annotation model decides every window, and nothing of the publication is taken") { store { s =>
    val earlier=new Lane(s,"goal")
    val first=s.archive.ingest("a",request(messages(0,64)))
    assertEquals(earlier.once()._1,List("s0"))
    appended(s,"a",first.sessionId,List(message("z0",0,"another session")),1)
    val changed=s.under(space(s.config,"space-2"))
    val embedding=job(changed,first.sessionId)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(List("z0"),1))
    assertEquals((changed.job(embedding).state,lane.published(embedding),changed.references(embedding)),(JobState.Complete,List(0->false),none))
    assertEquals(summaries(changed,"a",first.sessionId),List("asked z0"))
  }}

  test("U7.R13: a job of a revision of another epoch that holds as many messages as the published revision, or more, has no expected window either: the annotation model decides every window, nothing of the publication is taken, and the job publishes, where it would fail annotation-decision-unmatched if its windows were of published content") { store { s =>
    /** `count` short messages of a content of its own, one fragment each and 64 to a window: no message of it is a
      * message of another content. */
    def content(name: String,count: Int): List[Message] = List.tabulate(count)(position => message(s"$name$position",position,s"another message $position of the $name content"))
    val earlier=new Lane(s,"goal")
    // Owner a: 64 messages published, replaced by 64 others. Owner b: 64 published, replaced by 70 others.
    val equal=s.archive.ingest("a",request(messages(0,64)))
    assertEquals(earlier.once()._1,List("s0"))
    val longer=s.archive.ingest("b",request(messages(0,64)))
    assertEquals(earlier.once()._1,List("s0"))
    appended(s,"a",equal.sessionId,content("y",64),1)
    appended(s,"b",longer.sessionId,content("z",70),1)
    val changed=s.under(space(s.config,"space-2"))
    val lane=new Lane(changed,"asked")
    val (requests,embedded)=lane.drained()
    val jobs=List(equal,longer).map(receipt => job(changed,receipt.sessionId))
    assertEquals(jobs.map(changed.job),List.fill(2)(JobRecord(JobState.Complete,1,None,None,0,None)))
    assertEquals((requests.sorted,embedded),(List("y0","z0","z64"),4+5),"a request for every window, and every embedding part of the 64 and the 70 pieces")
    List(("a",equal,List("asked y0")),("b",longer,List("asked z0","asked z64"))).zip(jobs).foreach { case ((owner,receipt,passages),embedding) =>
      assertEquals((lane.published(embedding),changed.references(embedding),lane.lines(embedding).count(_.startsWith("window decision unmatched"))),(passages.indices.toList.map(_ -> false),none,0),owner)
      assert(lane.lines(embedding).exists(_.matches(s"windows accepted jobId=$embedding fence=\\d+ totalWindows=${passages.size} reusedDecisions=0")),lane.lines(embedding).toString)
      assertEquals(summaries(changed,owner,receipt.sessionId),passages,owner)
    }
  }}

  test("N7: a session published under another annotation identity has no earlier publication for the job: it is no job of another space, has no expected window, takes no decision of that identity's job, and the annotation model is called") { store { s =>
    val (window,x)=inputs(Fixtures.snapshot().messages,"goal").head
    val first=s.config; val other=annotated(first,"another-annotation-model")
    val session=new Session
    s.storePublication(session.next(s),Nil)
    // Rebuilt under another annotation identity, whose run decides the window for the input and publishes.
    val rebuilding=s.under(other)
    rebuilding.rebuild("a")
    val rebuilt=claim(rebuilding,"a",lease)
    rebuilding.archive.checkpoint(rebuilt,annotation(rebuilt,0,x),decisionOf(window,"another annotation identity"))
    rebuilding.storePublication(rebuilt,Nil)
    // The owner is back on the first profile without a backfill, and the session has a later revision under it.
    val back=s.under(first)
    back.retarget("a",first.profile)
    session.next(back)
    val changed=back.under(space(first,"space-2"))
    val embedding=job(changed,session.id)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(List("u"),1))
    assertEquals((changed.job(embedding).state,lane.published(embedding),changed.references(embedding)),(JobState.Complete,List(0->false),none))
    assertEquals(summaries(changed,"a",session.id),List("asked u"))
  }}

  test("U7.R30: a failure that the start carried is taken by no claim; once its owner retries it, the job takes what the failed run had accepted and sends requests only for the windows that run had not decided") { store { s =>
    val receipt=s.archive.ingest("a",request(messages(0,138)))
    s.plant(receipt.jobId)(_.copy(attempts=Jobs.attemptLimit-1))
    val failing=claim(s,"a",lease)
    val windows=inputs(messages(0,138),"goal")
    s.archive.checkpoint(failing,annotation(failing,0,windows(0)._2),decisionOf(windows(0)._1,"goal"))
    s.archive.checkpoint(failing,plain(failing,1,windows(1)._2),decisionOf(windows(1)._1,"goal"))
    s.archive.fail(failing,"model-timeout",IndexingStage.Annotation)
    assertEquals(s.job(receipt.jobId).state,JobState.Failed)
    val changed=s.under(space(s.config,"space-2"))
    val carried=job(changed,receipt.sessionId)
    val run=changed.run(carried)
    assertEquals((changed.job(carried),changed.continuations.get((carried,run))),(JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-timeout"),Some(IndexingStage.Annotation),0,None),Some((receipt.jobId,failing.runId))))
    assertEquals(changed.archive.claim(Set(changed.config.profile),ClaimScope.AllOwners,lease),None)
    assertEquals(changed.retryFailed("a"),1L)
    assertEquals(changed.run(carried),run,"the retry keeps the run, which the row of the continued run names")
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(List("s128"),9))
    assertEquals((changed.job(carried).state,lane.published(carried)),(JobState.Complete,List(0->false,1->false,2->false)))
    assertEquals(changed.references(carried),Map((decision,0,0)->(receipt.jobId,0,0),(decision,1,0)->(receipt.jobId,1,0)))
    assertEquals(summaries(changed,"a",receipt.sessionId),List("goal s0","goal s64","asked s128"))
  }}

  test("U7.R18: an append after the change publishes the next version of the new lineage; where the append left the input of its parent's last window as it was, the window's decision is taken by its content hash and no request is sent for it, from the decision of the earlier profile that the root holds by reference and from a decision of the claim's own profile; where the decision behind that window has no content hash the annotation model decides it again; and it decides a window whose input the append changed") { store { s =>
    val earlier=new Lane(s,"goal")
    // Owner a: published by a worker, every decision under a content hash.
    val keyed=s.archive.ingest("a",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    // Owner b: the same content, published with decisions that carry no content hash.
    val unkeyed=s.archive.ingest("b",request(messages(0,128)))
    val before=claim(s,"b",lease)
    val two=inputs(messages(0,128),"goal")
    two.indices.foreach(index => s.archive.checkpoint(before,plain(before,index,two(index)._2),decisionOf(two(index)._1,"goal")))
    s.storePublication(before,Nil)
    val changed=s.under(space(s.config,"space-2"))
    val lane=new Lane(changed,"asked")
    val (rootA,rootB)=(job(changed,keyed.sessionId),job(changed,unkeyed.sessionId))
    assertEquals(lane.drained(),(Nil,16))
    assertEquals((root(lane,rootA,2),root(lane,rootB,2),changed.references(rootB)),(true,true,Map((decision,0,0)->(unkeyed.jobId,0,0),(decision,1,0)->(unkeyed.jobId,1,0))))
    def incremental(of: UUID,windows: Int,version: Int,cut: Int): Boolean =
      lane.lines(of).exists(_.matches(s"publication started jobId=$of fence=\\d+ totalWindows=$windows publication=incremental parent=[0-9a-f-]+ parentVersion=$version cutWindow=$cut"))
    // Owner a, 64 messages more: the root's last window is as it was, and the decision behind it is the earlier
    // profile's, under that profile's content hash.
    val second=appended(changed,"a",keyed.sessionId,messages(0,192),1)
    assertEquals(lane.once()._1,List("s128"))
    assertEquals((changed.references(second.jobId),incremental(second.jobId,3,0,1)),(Map((decision,1,0)->(keyed.jobId,1,0)),true))
    // 10 more: the parent's last window is as it was, and the decision behind it is of the claim's own profile.
    val third=appended(changed,"a",keyed.sessionId,messages(0,202),2)
    assertEquals(lane.once()._1,List("s192"))
    assertEquals((changed.references(third.jobId),incremental(third.jobId,4,1,2)),(Map((decision,2,0)->(second.jobId,2,0)),true))
    // 10 more: the append changed the input of the parent's last window.
    val fourth=appended(changed,"a",keyed.sessionId,messages(0,212),3)
    assertEquals(lane.once()._1,List("s192"))
    assertEquals((changed.references(fourth.jobId),incremental(fourth.jobId,4,2,3)),(none,true))
    assertEquals(summaries(changed,"a",keyed.sessionId),List("goal s0","goal s64","asked s128","asked s192"))
    // Owner b, 10 messages more: the decision behind the root's last window has no content hash.
    val appendedB=appended(changed,"b",unkeyed.sessionId,messages(0,138),1)
    assertEquals(lane.once()._1,List("s64","s128"))
    assertEquals((changed.references(appendedB.jobId),incremental(appendedB.jobId,3,0,1)),(none,true))
    assertEquals(summaries(changed,"b",unkeyed.sessionId),List("goal s0","asked s64","asked s128"))
  }}

  test("U7.R24, U7.R30, a third space while the archive is embedded again: a session that was embedded again under the second space is embedded again from the references of that root's run, each followed to the decision of the first profile that it names; a session still published under the first space, whose job of the second profile was unfinished, takes the published decisions; a session that was never published takes through two links what the first profile's run had decided, by the reference of the second profile's run where that run had taken it and from the first run itself where it had not, under a content hash and without one; the annotation model is asked only for the windows that no run decided") { store { s =>
    val first=s.config; val second=space(first,"space-2"); val third=space(first,"space-3")
    val earlier=new Lane(s,"goal")
    // Owner a: published under the first space, and embedded again under the second before the third comes.
    val twice=s.archive.ingest("a",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    // Owner b: published under the first space; its job of the second profile is unfinished when the third comes.
    val stale=s.archive.ingest("b",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    val before=List("a"->twice,"b"->stale).map((owner,receipt) => read(s,owner,receipt.sessionId))
    // Owner c: never published. Its unfinished job decided three of its five windows, the first under a content hash.
    val unpublished=s.archive.ingest("c",request(messages(0,266)))
    val unfinished=claim(s,"c",lease)
    val windows=inputs(messages(0,266),"goal")
    assertEquals(windows.size,5)
    s.archive.checkpoint(unfinished,annotation(unfinished,0,windows(0)._2),decisionOf(windows(0)._1,"goal"))
    List(1,2).foreach(index => s.archive.checkpoint(unfinished,plain(unfinished,index,windows(index)._2),decisionOf(windows(index)._1,"goal")))

    val middle=s.under(second)
    List("a"->1,"b"->1,"c"->0).foreach((reader,pending) => moment(middle,reader,Set.empty,pending,"after the start under the second space"))
    val (twice2,stale2,unpublished2)=(job(middle,twice.sessionId),job(middle,stale.sessionId),job(middle,unpublished.sessionId))
    // The job of c under the second profile: an attempt that stopped after it had read the decisions of windows 0 and
    // 1, which it took from the run that it continues.
    val stopped=claim(middle,"c",lease)
    List(0,1).foreach(index => taken(middle,stopped,index,windows(index)._2))
    assertEquals((stopped.jobId,middle.references(unpublished2)),(unpublished2,Map((decision,0,0)->(unpublished.jobId,0,0),(decision,1,0)->(unpublished.jobId,1,0))))
    // The job of b under the second profile runs under a lease, so the one job that a lane can claim is a's.
    assertEquals(claim(middle,"b",lease).jobId,stale2)
    assertEquals(new Lane(middle,"asked").once(),(Nil,8))
    assertEquals(middle.references(twice2),Map((decision,0,0)->(twice.jobId,0,0),(decision,1,0)->(twice.jobId,1,0)))
    moment(middle,"a",Set(twice.sessionId),0,"embedded again under the second space")
    val runs=List(stale2,unpublished2).map(found => found->middle.run(found)).toMap
    val links=middle.continuations
    assertEquals(links,Map((unpublished2,runs(unpublished2))->(unpublished.jobId,unfinished.runId)))

    val last=s.under(third)
    val (twice3,stale3,unpublished3)=(job(last,twice.sessionId),job(last,stale.sessionId),job(last,unpublished.sessionId))
    // U7.R30 after two changes: one link more for each job that stands in the place of an unfinished one, and none for
    // the job in the place of a Complete one.
    assertEquals(last.continuations,links++Map((stale3,last.run(stale3))->(stale2,runs(stale2)),(unpublished3,last.run(unpublished3))->(unpublished2,runs(unpublished2))))
    List("a"->1,"b"->1,"c"->0).foreach((reader,pending) => moment(last,reader,Set.empty,pending,"after the start under the third space"))
    val lane=new Lane(last,"asked")
    assertEquals(lane.drained(),(List("s192","s256"),8+8+17),"requests for the two windows that no run of the session decided, and every embedding part of the three sessions")
    assertEquals(List(twice3,stale3,unpublished3).map(last.job(_).state),List.fill(3)(JobState.Complete))
    // Published under the second space: every window is of published content, and the reference that the run of that
    // root holds is followed to the decision of the first profile's run.
    assertEquals((last.references(twice3),lane.published(twice3),root(lane,twice3,2)),(Map((decision,0,0)->(twice.jobId,0,0),(decision,1,0)->(twice.jobId,1,0)),List(0->true,1->true),true))
    // Still published under the first space: the published decisions themselves.
    assertEquals((last.references(stale3),lane.published(stale3),root(lane,stale3,2)),(Map((decision,0,0)->(stale.jobId,0,0),(decision,1,0)->(stale.jobId,1,0)),List(0->true,1->true),true))
    assertEquals(List(twice3,stale3).map(last.evidence(_).reservations),List(0,0),"no annotation attempt reserved")
    assertEquals(List("a"->twice,"b"->stale).map((owner,receipt) => read(last,owner,receipt.sessionId)),before,"the passages, summaries and tags of what was published stay")
    // Never published: windows 0 and 1 through the references of the second profile's run, window 2 from the first
    // profile's run, two links back; each recorded as a reference to the decision itself.
    assertEquals((last.references(unpublished3),lane.published(unpublished3)),
      (Map((decision,0,0)->(unpublished.jobId,0,0),(decision,1,0)->(unpublished.jobId,1,0),(decision,2,0)->(unpublished.jobId,2,0)),List(0->false,1->false,2->false,3->false,4->false)))
    assertEquals(summaries(last,"c",unpublished.sessionId),List("goal s0","goal s64","goal s128","asked s192","asked s256"))
    List("a"->twice,"b"->stale,"c"->unpublished).foreach((reader,receipt) => moment(last,reader,Set(receipt.sessionId),0,"embedded under the third space"))
  }}

  test("U7.R24, U7.R30, a return to the earlier space: a session that the change had not replaced gets no job and is searched from the start on; a replaced one is embedded again from the references of the later generation's run with no annotation request, by its job of the earlier profile under another run; a session whose head moved during the change gets the job of its head under the earlier profile, which publishes the next version of the lineage that was never replaced; and the job of a session that was never published, written again in the place of the later profile's, continues that job's run, which continues the run that the same job had before the change: it takes what that run had decided through the later run's reference and, two links back, from the run itself, and the read ends") { store { s =>
    val first=s.config; val second=space(first,"space-2")
    val earlier=new Lane(s,"goal")
    // Owner a: two sessions published under the first space, neither replaced before the return; the head of one
    // moves during the change.
    val untouched=s.archive.ingest("a",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    val moved=s.archive.ingest("a",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    // Owner b: published under the first space, and embedded again under the second before the return.
    val replaced=s.archive.ingest("b",request(messages(0,128)))
    assertEquals(earlier.once()._1,List("s0","s64"))
    val before=List("a"->untouched,"b"->replaced).map((owner,receipt) => read(s,owner,receipt.sessionId))
    // Owner c: never published. Its unfinished job decided two of its three windows, the first under a content hash.
    val unpublished=s.archive.ingest("c",request(messages(0,138)))
    val unfinished=claim(s,"c",lease)
    val windows=inputs(messages(0,138),"goal")
    assertEquals(windows.size,3)
    s.archive.checkpoint(unfinished,annotation(unfinished,0,windows(0)._2),decisionOf(windows(0)._1,"goal"))
    s.archive.checkpoint(unfinished,plain(unfinished,1,windows(1)._2),decisionOf(windows(1)._1,"goal"))

    val middle=s.under(second)
    List("a"->2,"b"->1,"c"->0).foreach((reader,pending) => moment(middle,reader,Set.empty,pending,"after the start under the later space"))
    val (untouched2,replaced2,unpublished2)=(job(middle,untouched.sessionId),job(middle,replaced.sessionId),job(middle,unpublished.sessionId))
    // The head of one session of a moves during the change: ten messages more.
    val later=appended(middle,"a",moved.sessionId,messages(0,138),1)
    // The job of c under the later profile: an attempt that stopped after it had read the decision of window 0, which
    // it took from the run that it continues.
    val stopped=claim(middle,"c",lease)
    taken(middle,stopped,0,windows(0)._2)
    assertEquals((stopped.jobId,middle.references(unpublished2)),(unpublished2,Map((decision,0,0)->(unpublished.jobId,0,0))))
    // The jobs of a under the later profile run under leases, so the one job that a lane can claim is b's.
    assertEquals(List.fill(2)(claim(middle,"a",lease).jobId).toSet,Set(untouched2,later.jobId))
    assertEquals(new Lane(middle,"asked").once(),(Nil,8))
    assertEquals(middle.references(replaced2),Map((decision,0,0)->(replaced.jobId,0,0),(decision,1,0)->(replaced.jobId,1,0)))
    moment(middle,"b",Set(replaced.sessionId),0,"embedded again under the later space")
    val runs=List(later.jobId,unpublished2).map(found => found->middle.run(found)).toMap
    val (unreplaced,rewritten)=(kept(middle,untouched.jobId),middle.run(replaced.jobId))

    val back=s.under(first)
    // Not replaced: published under the earlier profile at its head. No job is written for it, and its owner's
    // searches by meaning are answered from the start on, with it.
    assertEquals((kept(back,untouched.jobId),EmbeddingSpaceCases.jobs(back,untouched.sessionId).keySet),(unreplaced,Set((1,first.profile),(1,second.profile))))
    moment(back,"a",Set(untouched.sessionId,moved.sessionId),0,"after the return's start")
    List("b"->1,"c"->0).foreach((reader,pending) => moment(back,reader,Set.empty,pending,"after the return's start"))
    // The runs. The job of the session that was never published is the row it was before the change, under another
    // run: the chain passes through that job twice. The job of the head that moved continues the later profile's.
    val headMoved=job(back,moved.sessionId)
    assertEquals(back.continuations,Map(
      (unpublished2,runs(unpublished2))->(unpublished.jobId,unfinished.runId),
      (unpublished.jobId,back.run(unpublished.jobId))->(unpublished2,runs(unpublished2)),
      (headMoved,back.run(headMoved))->(later.jobId,runs(later.jobId))))
    assert(back.run(replaced.jobId)!=rewritten,"the job of the replaced session is written again with another run")
    val lane=new Lane(back,"asked")
    val (requests,embedded)=lane.drained()
    assertEquals((requests.sorted,embedded),(List("s128","s128"),8+9+5),"a request for the window that the head's move added and one for the window that no run decided; no embedding part for the session that was not replaced")
    assertEquals(List(replaced.jobId,unpublished.jobId,headMoved).map(back.job(_).state),List.fill(3)(JobState.Complete))
    assertEquals(kept(back,untouched.jobId),unreplaced)
    // Replaced: every window from the references of the later generation's run, which name the decisions that this
    // job's own run had accepted before the change.
    assertEquals((back.references(replaced.jobId),lane.published(replaced.jobId),root(lane,replaced.jobId,2)),
      (Map((decision,0,0)->(replaced.jobId,0,0),(decision,1,0)->(replaced.jobId,1,0)),List(0->true,1->true),true))
    assertEquals(List("a"->untouched,"b"->replaced).map((owner,receipt) => read(back,owner,receipt.sessionId)),before,"the passages, summaries and tags of what was published stay")
    // Never published: window 0 through the reference of the later profile's run, window 1 from the run that this job
    // had before the change, two links back.
    assertEquals((back.references(unpublished.jobId),lane.published(unpublished.jobId)),(Map((decision,0,0)->(unpublished.jobId,0,0),(decision,1,0)->(unpublished.jobId,1,0)),List(0->false,1->false,2->false)))
    assertEquals(summaries(back,"c",unpublished.sessionId),List("goal s0","goal s64","asked s128"))
    // The head that moved: the next version of the lineage of the earlier space, from its parent's last window on.
    assert(lane.lines(headMoved).exists(_.matches(s"publication started jobId=$headMoved fence=\\d+ totalWindows=3 publication=incremental parent=[0-9a-f-]+ parentVersion=0 cutWindow=1")),lane.lines(headMoved).toString)
    assertEquals((back.references(headMoved),summaries(back,"a",moved.sessionId)),(Map((decision,1,0)->(moved.jobId,1,0)),List("goal s0","goal s64","asked s128")))
    moment(back,"a",Set(untouched.sessionId,moved.sessionId),0,"at the end")
    List("b"->replaced,"c"->unpublished).foreach((reader,receipt) => moment(back,reader,Set(receipt.sessionId),0,"at the end"))
  }}

  test("U7.R7, U7.R19 to U7.R22, U7.R24, U7.R27, a change to an embedding space of other dimensions, from the start to the answers: the start retargets every owner and queues a job for each published head; before a publication a reader is refused semantic and hybrid search with the two numbers and word search answers; the worker embeds a session again with vectors of its process's dimensions, and a query of those dimensions finds it; a session whose job fails for good waits, is found by no query by meaning and refuses nobody; a query of the earlier dimensions is refused invalid; and after a return to the earlier space the session that was not replaced is found by a query of its dimensions from the start on, and the replaced one once its job has embedded it again") { resized(4) { (s,started) =>
    import EmbeddingSpaceSearchCases.{answered,asking,hits,near,refusal,rows,word}
    val first=s.config; val wider=space(first,"space-of-four",4)
    val (three,four)=(near,near:+0.0)
    assertEquals((first.embedding.dimensions,wider.embedding.dimensions),(three.size,four.size))
    /** What `reader` is answered at one moment by a query of `vector`: by the search in its semantic and its hybrid
      * mode and by the archive in its Semantic mode the sessions `embedded`, or the refusal with the moment's two
      * numbers while a session is pending; by word search every published session; and the three counts. */
    def asked(of: ContractStore,reader: String,vector: List[Double],embedded: Set[UUID],pending: Set[UUID],left: Set[UUID],clue: String): Unit = {
      val expected=if(pending.nonEmpty) refusal(embedded.size,pending.size) else Right(embedded)
      List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(answered(hits(of.search.search(reader,asking(mode),Some(vector)))),expected,s"$clue: the search of $reader, $mode"))
      assertEquals(answered(rows(of.archiveIndex,reader,s"mode:semantic $word",vector)),expected,s"$clue: the archive of $reader, mode:semantic")
      assertEquals(answered(hits(of.search.search(reader,asking(SearchMode.Lexical),None))),Right(embedded++pending++left),s"$clue: the word search of $reader")
      assertEquals(of.search.embeddingProgress(reader),EmbeddingProgress(embedded.size,pending.size,left.size),s"$clue: the three counts of $reader")
    }
    /** A query of `vector`, whose dimensions are not those of the space of the process of `of`, is refused as no
      * query of that process, where nothing else refuses `reader` first. */
    def unasked(of: ContractStore,reader: String,vector: List[Double],clue: String): Unit = {
      val invalid: Either[(String,String),Set[UUID]]=Left(("invalid","invalid search vector dimension/value"))
      List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(answered(hits(of.search.search(reader,asking(mode),Some(vector)))),invalid,s"$clue: the search of $reader, $mode"))
      assertEquals(answered(rows(of.archiveIndex,reader,s"mode:semantic $word",vector)),invalid,s"$clue: the archive of $reader, mode:semantic")
    }
    val queued=JobRecord(JobState.Queued,0,None,None,0,None)
    val earlier=new Lane(s,"goal")
    // Owner a: a session that a worker published under the space of three dimensions. Owner b: one that the port
    // published, which stores no decision: its job under another space finds none to take. a reads its own session,
    // b its own, and c both.
    val republished=s.archive.ingest("a",request(messages(0,64)))
    assertEquals(earlier.once(),(List("s0"),4))
    val stranded=s.archive.ingest("b",request(List(message("m0",0,s"a session about the $word that is left waiting"))))
    val port=claim(s,"b",lease)
    assertEquals(port.jobId,stranded.jobId)
    assert(s.archive.publish(port,Fragments.split(port.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=port.sessionId),three))))
    s.share("a","c"); s.share("b","c")
    val (ofA,ofB)=(republished.sessionId,stranded.sessionId)
    assertEquals(List(ofA,ofB).map(s.vectorWidths),List(Set(3),Set(3)))
    asked(s,"a",three,Set(ofA),Set.empty,Set.empty,"before the change"); asked(s,"b",three,Set(ofB),Set.empty,Set.empty,"before the change")
    asked(s,"c",three,Set(ofA,ofB),Set.empty,Set.empty,"before the change")
    unasked(s,"c",four,"before the change")

    val changed=s.under(wider)
    started(changed)
    // U7.R1, U7.R3, U7.R5, U7.R8: every owner at its next epoch under the profile of the other space, a job for each
    // published head, queued with no attempt charged, and the record.
    assertEquals(List("a","b","c").map(EmbeddingSpaceCases.target(changed,_)),List.fill(3)((wider.profile,1L)))
    val (embedding,failing)=(job(changed,ofA),job(changed,ofB))
    assertEquals(List(embedding,failing).map(changed.job),List(queued,queued))
    assertEquals(changed.spaceChanges.map(record => (record.profile,record.space,record.earlierProfiles,record.owners,record.jobsEnded,record.jobsQueued,record.failuresCarried,record.runsContinued)),
      List((wider.profile,EmbeddingSpaceDescriptor.from(wider.embedding).id,1,3,0,2,0,0)))
    // U7.R19, U7.R22: before a publication.
    asked(changed,"a",four,Set.empty,Set(ofA),Set.empty,"before a publication"); asked(changed,"c",four,Set.empty,Set(ofA,ofB),Set.empty,"before a publication")
    // The job of b's session runs under a lease, so the one job that the lane can claim is a's. It takes the
    // published decision, embeds every piece with the four components of its process's space and publishes a root.
    assertEquals(claim(changed,"b",lease).jobId,failing)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(Nil,4),"no annotation request, and the 4 embedding parts of the 64 pieces")
    assertEquals((changed.job(embedding),root(lane,embedding,1)),(JobRecord(JobState.Complete,1,None,None,0,None),true))
    assertEquals(List(ofA,ofB).map(changed.vectorWidths),List(Set(4),Set(3)),"every piece of the new generation has the dimensions of its process's space, and the other session's pieces are as they were")
    asked(changed,"a",four,Set(ofA),Set.empty,Set.empty,"the session of a is embedded again"); asked(changed,"c",four,Set(ofA),Set(ofB),Set.empty,"the session of a is embedded again")
    // U7.R20: the lease ends, and the worker finds no decision to take for the one window of b's session, which is of
    // published content: the job fails for good, the session stays published as it was and waits.
    val generation=changed.archive.session("b",ofB).view.generationId
    changed.advance((lease+1).seconds)
    assertEquals(lane.once(),(Nil,0),"no annotation request, and nothing embedded")
    val failed=changed.job(failing)
    assertEquals((failed.state,failed.error,failed.stage,lane.lines(failing).count(_.startsWith("window decision unmatched"))),(JobState.Failed,Some(unmatchedCode),Some(IndexingStage.Annotation),1))
    assertEquals((changed.archive.session("b",ofB).view.generationId,changed.vectorWidths(ofB)),(generation,Set(3)))
    asked(changed,"b",four,Set.empty,Set.empty,Set(ofB),"the job of b's session has failed"); asked(changed,"c",four,Set(ofA),Set.empty,Set(ofB),"the job of b's session has failed")
    asked(changed,"a",four,Set(ofA),Set.empty,Set.empty,"the job of b's session has failed")
    unasked(changed,"c",three,"after the change")

    // U7.R24, the return to the space of three dimensions. b's session was not replaced: it is published under the
    // earlier profile at its head, gets no job, and is found from the start on. a's was: its job of the earlier
    // profile is queued again, and embeds it with three components.
    val back=s.under(first)
    assertEquals(List("a","b","c").map(EmbeddingSpaceCases.target(back,_)),List.fill(3)((first.profile,2L)))
    assertEquals((back.job(republished.jobId),EmbeddingSpaceCases.jobs(back,ofB).keySet),(queued,Set((1,first.profile),(1,wider.profile))))
    asked(back,"b",three,Set(ofB),Set.empty,Set.empty,"after the return's start"); asked(back,"a",three,Set.empty,Set(ofA),Set.empty,"after the return's start")
    asked(back,"c",three,Set(ofB),Set(ofA),Set.empty,"after the return's start")
    unasked(back,"b",four,"after the return's start")
    assertEquals(new Lane(back,"asked").once(),(Nil,4),"no annotation request, and the 4 embedding parts of the 64 pieces")
    assertEquals((back.job(republished.jobId).state,List(ofA,ofB).map(back.vectorWidths)),(JobState.Complete,List(Set(3),Set(3))))
    asked(back,"a",three,Set(ofA),Set.empty,Set.empty,"embedded again under the earlier space"); asked(back,"c",three,Set(ofA,ofB),Set.empty,Set.empty,"embedded again under the earlier space")
  }}

  // ---- The owner's mass retry (OwnerUnit.massRetry), by what a worker then does ----
  // A selected job whose recorded failure is annotation-decision-unmatched is renewed: another run, a member of the
  // request's cohort, for which the annotation model decides every window again. Every other selected job is queued
  // as Retry failed queues it, and the rule of reuse or fail holds for it as it held. Each case reads the session
  // that the mass retry was built for (MassRetryCases.relabelled), whose decisions verify up to one window.
  import MassRetryCases.{answered,compared,noCohort,refused,relabelled,status}
  import EmbeddingSpaceSearchCases.near
  private val exhausted=AnnotationAttempts.exhaustedCode
  /** The windows of a session of `count` full windows, by the first message of each. */
  private def firsts(count: Int): List[String] = List.tabulate(count)(index => s"s${64*index}")

  test("K1, MR.R5, MR.R13: a session of three windows whose job of the current target took two published decisions, embedded their pieces and failed at the third window, annotation-decision-unmatched, is renewed by a mass retry: its job has another run and is a member of the request's cohort; that run sends one annotation request for every window and one embedding request for every part of every piece, takes nothing of the failed run or of the publication, and publishes a root; the request's status counts it complete, a search by meaning finds the session, and the pin of the earlier generation answers indexed-view-retired; a later run of the same job, which is no member's, sends no annotation request") { store { s =>
    val made=relabelled(s,"a",3,2,near,0)
    val changed=s.under(space(s.config,"space-2"))
    val embedding=job(changed,made.session)
    val lane=new Lane(changed,"asked")
    // The failed run under the current target: the first two windows from the publication, their 8 embedding parts,
    // and the third window unmatched.
    assertEquals(lane.once(),(Nil,8))
    failedUnmatched(changed,lane,embedding,2,3,compared(made.generation),"the failed run")
    val failedRun=changed.run(embedding)
    assertEquals((changed.references(embedding),changed.acceptedParts(embedding,IndexingStage.Embedding)),(Map((decision,0,0)->(made.job,0,0),(decision,1,0)->(made.job,1,0)),8),"what the failed run accepted")
    answered(changed,"a",Set.empty,Set(made.session),"before the mass retry")
    val applied=changed.massRetry("a")
    assertEquals((applied.targetProfile,applied.counts),(changed.config.profile,MassRetryCounts(0L,1L,3L,0L,RetryFailedCounts(1L,0L,0L,0L,0L,0L,0L))))
    assertEquals(changed.job(embedding),JobRecord(JobState.Queued,0,None,None,0,None),"the renewed job has no recorded failure")
    assert(changed.run(embedding)!=failedRun,"the renewed job has another run")
    assertEquals(changed.reindex.status("a",applied.requestId),status(applied.requestId,changed.config.profile,1,0,0,0,1))
    answered(changed,"a",Set.empty,Set(made.session),"renewed, its job queued")
    // The renewed run.
    assertEquals(lane.once(),(firsts(3),12),"a request for every window, and every piece embedded anew: the 12 parts of the 192 pieces")
    assertEquals(changed.job(embedding),JobRecord(JobState.Complete,1,None,None,0,None))
    assertEquals((changed.references(embedding),lane.published(embedding),root(lane,embedding,3),lane.lines(embedding).count(_.startsWith("window decision unmatched")),changed.evidence(embedding).reservations),
      (none,List(0->false,1->false,2->false),true,1,3),"no window was expected, nothing of another run was taken, and three annotation attempts were reserved")
    assertEquals(summaries(changed,"a",made.session),firsts(3).map(first => s"asked $first"))
    assertEquals(changed.reindex.status("a",applied.requestId),status(applied.requestId,changed.config.profile,1,1,0,0,0))
    answered(changed,"a",Set(made.session),Set.empty,"published by the renewed run")
    assertEquals(refused(changed.chunks("a",made.session,made.view)),Some("indexed-view-retired"),"the pin of the earlier generation")
    // A run that a retry of the Complete job begins is no member of the cohort: it takes the renewed run's decisions.
    changed.retry(embedding)
    assertEquals((lane.once()._1,changed.job(embedding).state,changed.reindex.status("a",applied.requestId)),(Nil,JobState.Complete,status(applied.requestId,changed.config.profile,1,1,0,0,0)))
  }}

  test("K2, MR.R6: Retry indexing job and Retry failed leave the rule as it was, also after a mass retry renewed another session of the same owner: the retried job keeps its run, fails again at the same window with annotation-decision-unmatched and sends no request, while the renewed session is annotated again and published") { store { s =>
    val (kept,taken)=(relabelled(s,"a",3,2,near,0),relabelled(s,"a",3,2,near,0))
    val changed=s.under(space(s.config,"space-2"))
    val (plainly,renewed)=(job(changed,kept.session),job(changed,taken.session))
    val lane=new Lane(changed,"asked")
    assertEquals(lane.drained(),(Nil,16))
    failedUnmatched(changed,lane,plainly,2,3,compared(kept.generation),"the one, at first"); failedUnmatched(changed,lane,renewed,2,3,compared(taken.generation),"the other, at first")
    val run=changed.run(plainly)
    def again(clue: String,lines: Int): Unit =
      assertEquals((changed.job(plainly),changed.run(plainly),changed.evidence(plainly).reservations,lane.lines(plainly).filter(_.startsWith("window decision unmatched")).map(_.contains(" windowOrdinal=2 ")),published(changed,kept.session)),
        (JobRecord(JobState.Failed,1,Some(unmatchedCode),Some(IndexingStage.Annotation),0,None),run,0,List.fill(lines)(true),kept.generation),clue)
    // Retry indexing job of the one; then the mass retry, whose selection is the other alone.
    changed.retry(plainly)
    val applied=changed.massRetry("a")
    assertEquals(applied.counts,MassRetryCounts(0L,1L,3L,0L,RetryFailedCounts(1L,0L,0L,0L,1L,0L,0L)))
    assertEquals(lane.drained(),(firsts(3),12),"requests for the windows of the renewed session alone, and its embedding parts")
    again("Retry indexing job",2)
    assertEquals((changed.job(renewed).state,summaries(changed,"a",taken.session)),(JobState.Complete,firsts(3).map(first => s"asked $first")))
    // Retry failed.
    assertEquals(changed.retryFailed("a"),1L)
    assertEquals(lane.once(),(Nil,0))
    again("Retry failed",3)
  }}

  test("K3, MR.R6, MR.R16: after a mass retry renewed a session and before its job is claimed, a start under a third embedding space ends that job; the request's status counts its member superseded; the session's job under the third profile is no member: it takes the published decisions that verify, fails at the same window with annotation-decision-unmatched and sends no request") { store { s =>
    val first=s.config; val second=space(first,"space-2"); val third=space(first,"space-3")
    val made=relabelled(s,"a",3,2,near,0)
    val middle=s.under(second)
    val renewed=job(middle,made.session)
    assertEquals(new Lane(middle,"asked").once(),(Nil,8))
    val applied=middle.massRetry("a")
    assertEquals((applied.counts.renewed,middle.reindex.status("a",applied.requestId)),(1L,status(applied.requestId,second.profile,1,0,0,0,1)))
    val last=s.under(third)
    assertEquals((last.job(renewed).state,last.reindex.status("a",applied.requestId)),(JobState.Failed,status(applied.requestId,second.profile,1,0,1,0,0)),"the member that the start ended is superseded")
    val embedding=job(last,made.session)
    val lane=new Lane(last,"asked")
    assertEquals(lane.once(),(Nil,8),"no annotation request")
    failedUnmatched(last,lane,embedding,2,3,compared(made.generation),"the job of the third profile")
    assertEquals((last.evidence(embedding).reservations,last.references(embedding),last.reindex.status("a",applied.requestId)),
      (0,Map((decision,0,0)->(made.job,0,0),(decision,1,0)->(made.job,1,0)),status(applied.requestId,second.profile,1,0,1,0,0)))
  }}

  test("K4, MR.R6, MR.R16: after a mass retry renewed a session, an append in the same content epoch gives the session a new head: the member of the earlier revision is superseded, and the head's job is no member: the published windows that verify are taken, the published window that does not fails the job with annotation-decision-unmatched as before, and no request is sent") { store { s =>
    val made=relabelled(s,"a",3,2,near,0)
    val changed=s.under(space(s.config,"space-2"))
    val renewed=job(changed,made.session)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(Nil,8))
    val applied=changed.massRetry("a")
    assertEquals(applied.counts.renewed,1L)
    // Ten messages more: the three published windows are as they were, and a fourth follows them.
    val head=appended(changed,"a",made.session,messages(0,202),1)
    assertEquals((changed.job(renewed).state,changed.reindex.status("a",applied.requestId)),(JobState.Failed,status(applied.requestId,changed.config.profile,1,0,1,0,0)),"the member of the earlier revision is superseded")
    assertEquals(lane.once(),(Nil,8),"no annotation request")
    failedUnmatched(changed,lane,head.jobId,2,4,compared(made.generation),"the job of the new head")
    assertEquals((changed.evidence(head.jobId).reservations,published(changed,made.session)),(0,made.generation))
  }}

  test("K5: a published session whose every decision verifies and whose job of the current target failed model-http is queued by a mass retry as Retry failed queues it: the job keeps its run and is no member of a cohort, takes every published decision, sends no annotation request, and publishes what was published") { store { s =>
    val earlier=new Lane(s,"goal")
    val first=s.archive.ingest("a",request(messages(0,128)))
    assertEquals(earlier.once(),(List("s0","s64"),8))
    val before=read(s,"a",first.sessionId)
    val changed=s.under(space(s.config,"space-2"))
    val embedding=job(changed,first.sessionId)
    EmbeddingSpaceCases.failed(changed,"a",embedding,"model-http")
    val run=changed.run(embedding)
    val applied=changed.massRetry("a")
    assertEquals(applied.counts,MassRetryCounts(1L,0L,0L,0L,RetryFailedCounts(1L,0L,0L,0L,0L,0L,0L)))
    assertEquals((changed.job(embedding),changed.run(embedding),refused(changed.reindex.status("a",applied.requestId))),
      (JobRecord(JobState.Queued,0,Some("model-http"),Some(IndexingStage.Annotation),0,None),run,noCohort.map(_.code)),"the job keeps its run and its recorded failure, and no cohort began")
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(Nil,8),"no annotation request, and the 8 embedding parts of the 128 pieces")
    assertEquals((changed.job(embedding).state,changed.evidence(embedding).reservations,lane.published(embedding)),(JobState.Complete,0,List(0->true,1->true)))
    assertEquals(changed.references(embedding),Map((decision,0,0)->(first.jobId,0,0),(decision,1,0)->(first.jobId,1,0)))
    assertEquals(read(changed,"a",first.sessionId),before,"the passages, summaries and tags of what was published stay")
  }}

  test("K6: a failure that the start carried, of a session that was never published, is queued by a mass retry as Retry failed queues it: the job keeps its run, takes what the failed run had accepted and sends requests only for the windows that no run decided") { store { s =>
    val receipt=s.archive.ingest("a",request(messages(0,138)))
    s.plant(receipt.jobId)(_.copy(attempts=Jobs.attemptLimit-1))
    val failing=claim(s,"a",lease)
    val windows=inputs(messages(0,138),"goal")
    s.archive.checkpoint(failing,annotation(failing,0,windows(0)._2),decisionOf(windows(0)._1,"goal"))
    s.archive.checkpoint(failing,plain(failing,1,windows(1)._2),decisionOf(windows(1)._1,"goal"))
    s.archive.fail(failing,"model-timeout",IndexingStage.Annotation)
    val changed=s.under(space(s.config,"space-2"))
    val carried=job(changed,receipt.sessionId)
    val run=changed.run(carried)
    assertEquals(changed.job(carried),JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-timeout"),Some(IndexingStage.Annotation),0,None))
    val applied=changed.massRetry("a")
    assertEquals(applied.counts,MassRetryCounts(1L,0L,0L,0L,RetryFailedCounts(1L,0L,1L,0L,0L,0L,0L)),"the carried failure is re-queued; the failed job of the earlier profile is no job of the target")
    assertEquals((changed.run(carried),refused(changed.reindex.status("a",applied.requestId))),(run,noCohort.map(_.code)))
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(List("s128"),9))
    assertEquals((changed.job(carried).state,lane.published(carried)),(JobState.Complete,List(0->false,1->false,2->false)))
    assertEquals(changed.references(carried),Map((decision,0,0)->(receipt.jobId,0,0),(decision,1,0)->(receipt.jobId,1,0)))
    assertEquals(summaries(changed,"a",receipt.sessionId),List("goal s0","goal s64","asked s128"))
  }}

  test("K7: a failure that the start carried, of a session that is published below its head and whose published window does not verify, takes two mass retries: the first queues it as Retry failed does, and its job fails at that window with annotation-decision-unmatched and no request; the second renews it, the annotation model decides every window, and the head is published") { store { s =>
    val made=relabelled(s,"a",2,0,near,0)
    // The head moves by ten messages, and its job fails for good before the change.
    val head=appended(s,"a",made.session,messages(0,138),1)
    EmbeddingSpaceCases.failed(s,"a",head.jobId,"model-http")
    val changed=s.under(space(s.config,"space-2"))
    val carried=job(changed,made.session)
    assertEquals(changed.job(carried),JobRecord(JobState.Failed,Jobs.attemptLimit,Some("model-http"),Some(IndexingStage.Annotation),0,None))
    val populations=RetryFailedCounts(1L,0L,1L,0L,0L,0L,0L)
    val once=changed.massRetry("a")
    assertEquals((once.counts,refused(changed.reindex.status("a",once.requestId))),(MassRetryCounts(1L,0L,0L,0L,populations),noCohort.map(_.code)))
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(Nil,0),"the first window is of published content, and its published decision does not verify")
    failedUnmatched(changed,lane,carried,0,3,compared(made.generation),"after the first mass retry")
    val run=changed.run(carried)
    val twice=changed.massRetry("a")
    assertEquals(twice.counts,MassRetryCounts(0L,1L,3L,0L,populations),"the failed attempt recorded the job's three windows")
    assert(changed.run(carried)!=run)
    assertEquals(lane.once(),(firsts(3),9),"a request for every window, and the 9 embedding parts of the 138 pieces")
    assertEquals((changed.job(carried).state,root(lane,carried,3),summaries(changed,"a",made.session),changed.reindex.status("a",twice.requestId)),
      (JobState.Complete,true,firsts(3).map(first => s"asked $first"),status(twice.requestId,changed.config.profile,1,1,0,0,0)))
    assertEquals(refused(changed.chunks("a",made.session,made.view)),Some("indexed-view-retired"))
  }}

  test("K8, MR.R7, MR.R13, MR.R22: a member whose run fails at its second window, annotation-attempts-exhausted, leaves the published generation, its search rows and its pin as they were, and the request's status counts it failed; each of a later mass retry, Retry failed and Retry indexing job then queues the job with the same run and adds no member: the run takes its own accepted window with its embedding parts and sends requests from the failed window on; before, between and after them the session waits, its reader is refused nothing, and no search by meaning finds it; once the run publishes, the member is complete") { store { s =>
    val made=relabelled(s,"a",3,2,near,0)
    val changed=s.under(space(s.config,"space-2"))
    val embedding=job(changed,made.session)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(Nil,8))
    val applied=changed.massRetry("a")
    val run=changed.run(embedding)
    val rows=changed.searchRows
    def unchanged(clue: String): Unit = {
      assertEquals((changed.archive.session("a",made.session).view,changed.chunks("a",made.session,made.view).total,changed.searchRows,changed.retirements,changed.run(embedding)),(made.view,192,rows,0,run),clue)
      answered(changed,"a",Set.empty,Set(made.session),clue)
    }
    def member(failed: Long,pending: Long): ReindexStatusResult = status(applied.requestId,changed.config.profile,1,0,0,failed,pending)
    unchanged("renewed, its job queued")
    // The member's run accepts its first window and fails at its second: every answer for that window is rejected.
    lane.rejected=Set("s64")
    val refusedFive=List.fill(AnnotationAttempts.rejectionLimit)("s64")
    assertEquals(lane.once(),("s0"::refusedFive,4),"the first window decided and embedded, then five rejected answers for the second")
    def failedAgain(clue: String): Unit = {
      val record=changed.job(embedding)
      assertEquals((record.state,record.error,record.stage,changed.reindex.status("a",applied.requestId)),(JobState.Failed,Some(exhausted),Some(IndexingStage.Annotation),member(1,0)),clue)
      unchanged(clue)
    }
    failedAgain("the member failed")
    // A later mass retry: the job's failure is of another code now, so it is queued as Retry failed queues it.
    val later=changed.massRetry("a")
    assertEquals((later.counts.requeued,later.counts.renewed,refused(changed.reindex.status("a",later.requestId)),changed.reindex.status("a",applied.requestId)),(1L,0L,noCohort.map(_.code),member(0,1)),"no member is added, and the member counts pending again")
    unchanged("queued by a later mass retry")
    assertEquals(lane.once(),(refusedFive,0),"requests for the second window alone: the first is the run's own accepted work, its decision and its embedding parts")
    failedAgain("failed again after the later mass retry")
    // Retry failed.
    assertEquals(changed.retryFailed("a"),1L)
    assertEquals(changed.reindex.status("a",applied.requestId),member(0,1))
    unchanged("queued by Retry failed")
    assertEquals(lane.once(),(refusedFive,0))
    failedAgain("failed again after Retry failed")
    // Retry indexing job, and this time the annotation model's answers are accepted.
    changed.retry(embedding)
    unchanged("queued by Retry indexing job")
    lane.rejected=Set.empty
    assertEquals(lane.once(),(List("s64","s128"),8),"requests from the failed window on, and the embedding parts of those two windows")
    assertEquals((changed.job(embedding).state,changed.run(embedding),root(lane,embedding,3),summaries(changed,"a",made.session),changed.reindex.status("a",applied.requestId)),
      (JobState.Complete,run,true,firsts(3).map(first => s"asked $first"),status(applied.requestId,changed.config.profile,1,1,0,0,0)))
    answered(changed,"a",Set(made.session),Set.empty,"published by the member's run")
    assertEquals(refused(changed.chunks("a",made.session,made.view)),Some("indexed-view-retired"))
  }}

  /** A revision that replaces the content of a session of [[MassRetryCases.relabelled]] and is of another content
    * epoch: its first window is the session's first window, message for message, and its second is of 64 other
    * messages (`r64` and on). */
  private def replacement: List[Message] = messages(0,64)++(64 until 128).map(position => message(s"r$position",position,s"another message $position about topic ${position%7}"))
  /** Another session of owner `a`, which a worker published under the profile of the process of `s`, with the exact
    * view of that generation: a session that no case renews. */
  private def aside(s: ContractStore): (UUID,ContentView) = {
    val receipt=s.archive.ingest("a",request(messages(0,64)))
    assertEquals(new Lane(s,"goal").once(),(List("s0"),4))
    (receipt.sessionId,s.archive.session("a",receipt.sessionId).view)
  }
  /** Whether the exact view reads: its chunks, or the refusal's code. */
  private def pin(s: ContractStore,session: UUID,view: ContentView): Either[String,Boolean] = refused(s.chunks("a",session,view)).toLeft(true)

  for((name,failing) <- List("K11, the member still queued" -> false,"K12, the member failed" -> true))
  test(s"$name, MR.R7 (A3.1, A4.1, A4.7), and K13's first part: after a mass retry renewed a session that has two earlier generations, the session's content is replaced by a revision of another content epoch whose first window is unchanged; the new head's job is no member: it takes the published decision of the unchanged window, asks the annotation model for the other one, and publishes a root; that publication retires every earlier generation of the session, whose pins answer indexed-view-retired, and none of another session of the owner, whose pins read; the request's status counts the member superseded; a further publication of the session retires nothing more: the pin of the publication that fulfilled the retirement reads") { store { s =>
    val (other,otherEarlier)=aside(s)
    val made=relabelled(s,"a",3,2,near,1)
    val changed=s.under(space(s.config,"space-2"))
    val renewed=job(changed,made.session)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.drained(),(Nil,4+8),"the other session is embedded again from its published decision; the renewed one fails at its third window")
    val otherNow=changed.archive.session("a",other).view
    assertEquals((changed.job(job(changed,other)).state,otherNow==otherEarlier),(JobState.Complete,false))
    val applied=changed.massRetry("a")
    assertEquals((applied.counts.renewed,applied.counts.requeued),(1L,0L))
    if(failing) EmbeddingSpaceCases.failed(changed,"a",renewed,"model-http")
    val earlier=made.replaced:+made.view
    assertEquals((earlier.size,earlier.map(pin(changed,made.session,_))),(2,List.fill(2)(Right(true))),"nothing of a published generation changes at the apply, while the member waits, or when it fails")
    assertEquals(changed.reindex.status("a",applied.requestId),if(failing) status(applied.requestId,changed.config.profile,1,0,0,1,0) else status(applied.requestId,changed.config.profile,1,0,0,0,1))
    // The replacement, and the ordinary job of the new head.
    val head=appended(changed,"a",made.session,replacement,1)
    assertEquals(changed.reindex.status("a",applied.requestId),status(applied.requestId,changed.config.profile,1,0,1,0,0),"the member of the replaced revision is superseded")
    assertEquals(lane.once(),(List("r64"),8),"a request for the window of other content alone, and the 8 embedding parts of the 128 pieces")
    assertEquals((changed.job(head.jobId).state,changed.references(head.jobId),lane.published(head.jobId),root(lane,head.jobId,2),summaries(changed,"a",made.session)),
      (JobState.Complete,Map((decision,0,0)->(made.job,0,0)),List(0->false,1->false),true,List("goal s0","asked r64")),"the unchanged first window took the published decision; no window was expected")
    val fulfilling=changed.archive.session("a",made.session).view
    assertEquals(earlier.map(pin(changed,made.session,_)),List.fill(2)(Left("indexed-view-retired")),"every earlier generation of the renewed session is retired")
    assertEquals((List(otherEarlier,otherNow).map(pin(changed,other,_)),pin(changed,made.session,fulfilling)),(List.fill(2)(Right(true)),Right(true)),"the other session's pins read")
    assertEquals(changed.reindex.status("a",applied.requestId),status(applied.requestId,changed.config.profile,1,0,1,0,0),"the member is superseded, not complete")
    // K13: a further publication of the session. The retirement was fulfilled once and retires nothing more.
    val further=appended(changed,"a",made.session,replacement++messages(128,138),2)
    assertEquals(lane.once()._1,List("s128"))
    assertEquals((changed.job(further.jobId).state,changed.archive.session("a",made.session).view==fulfilling,pin(changed,made.session,fulfilling)),(JobState.Complete,false,Right(true)),"the pin of the publication that fulfilled the retirement reads")
    assertEquals(changed.reindex.status("a",applied.requestId),status(applied.requestId,changed.config.profile,1,0,1,0,0))
  }}

  test("K13, the start's arm: after a mass retry renewed a session, a start under a third embedding space moves the owner's target; a publication of the session under the new target fulfils no retirement of the mass retry's member: the pins of the session's earlier generations read, and the request's status counts the member superseded") { store { s =>
    val first=s.config; val second=space(first,"space-2"); val third=space(first,"space-3")
    val made=relabelled(s,"a",3,2,near,1)
    val middle=s.under(second)
    assertEquals(new Lane(middle,"asked").once(),(Nil,8))
    val applied=middle.massRetry("a")
    assertEquals(applied.counts.renewed,1L)
    val last=s.under(third)
    // Under the third profile the session's head as it stands fails as K3 has it. Its content is replaced, so that
    // a job of the new target publishes.
    val head=appended(last,"a",made.session,replacement,1)
    val lane=new Lane(last,"asked")
    assertEquals(lane.once(),(List("r64"),8))
    assertEquals((last.job(head.jobId).state,root(lane,head.jobId,2)),(JobState.Complete,true))
    val earlier=made.replaced:+made.view
    assertEquals(earlier.map(pin(last,made.session,_)),List.fill(2)(Right(true)),"a publication under another target retires nothing by the mass retry's member")
    assertEquals(last.reindex.status("a",applied.requestId),status(applied.requestId,second.profile,1,0,1,0,0))
  }}

  test("K13, the rebuild's arm: after a mass retry renewed a session, the owner's rebuild moves the target to its next epoch and makes every head a member of its own cohort; the mass retry's member is superseded and stays so when the rebuild's member publishes, which retires the session's earlier generations by the rebuild's own member") { store { s =>
    val made=relabelled(s,"a",3,2,near,1)
    val changed=s.under(space(s.config,"space-2"))
    val lane=new Lane(changed,"asked")
    assertEquals(lane.once(),(Nil,8))
    val applied=changed.massRetry("a")
    val renewedRun=changed.run(job(changed,made.session))
    val rebuilt=changed.rebuild("a")
    assertEquals((rebuilt.queued,changed.run(job(changed,made.session))==renewedRun),(1L,false))
    assertEquals((changed.reindex.status("a",applied.requestId),changed.reindex.status("a",rebuilt.requestId)),
      (status(applied.requestId,changed.config.profile,1,0,1,0,0),status(rebuilt.requestId,changed.config.profile,1,0,0,0,1)),"the mass retry's member is superseded by the rebuild's")
    assertEquals(lane.once(),(firsts(3),12))
    assertEquals((changed.reindex.status("a",applied.requestId),changed.reindex.status("a",rebuilt.requestId)),
      (status(applied.requestId,changed.config.profile,1,0,1,0,0),status(rebuilt.requestId,changed.config.profile,1,1,0,0,0)))
    assertEquals((made.replaced:+made.view).map(pin(changed,made.session,_)),List.fill(2)(Left("indexed-view-retired")),"retired by the rebuild's member")
  }}
}
final class EmbeddingSpaceJobDummyTest extends EmbeddingSpaceJobContract(MemoryAdapter) {
  /** The memory search compares every piece with a query: it keeps no vector index, and a start builds none. */
  protected def resized(dimensions: Int)(run: (ContractStore,ContractStore => Unit) => Unit): Unit = store(s => run(s,_ => ()))
}

/** The contract on PostgreSQL, and the jobs of the states that no port writes
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, 10.1: N8, N10, N20, N21), each written by
  * SQL over rows that the ports made, as PublishedDecisionPostgresTest writes them for the read of one window. */
abstract class EmbeddingSpaceJobPostgresCases(adapter: StoreAdapter,form: SpaceForm) extends EmbeddingSpaceJobContract(adapter) {
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceCases.{annotated,space}
  import EmbeddingSpaceJobCases.*
  import PublishedDecisionCases.{Lineage,Session,decisionOf,inputs,lease,lineage,plain,published}
  import IndexCheckpoints.annotation
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(run)
  /** Of a change to a space of the form `text`, which a start registers a new space in
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R21): the start makes the space's two
    * tables and asks for no index over the search rows of its dimensions. Of the form `piece`, as before the unit:
    * U7.R7 and section 3.5 of the specification: over search rows within its bound a start builds the vector index
    * of the configured dimensions itself, and it drops none: the index of the earlier dimensions stays the relation
    * that it was. The index of the other dimensions is the case's own: absent when the case begins, so that the start
    * is seen to build it, and dropped when it ends, in whatever state the case left it. */
  protected def resized(dimensions: Int)(run: (ContractStore,ContractStore => Unit) => Unit): Unit = form match {
    case SpaceForm.Piece => resizedPiece(dimensions)(run)
    case SpaceForm.Text => database { s =>
      def indexed(): Option[Boolean] = s.db.transaction(c => Sql.one(c,"SELECT to_regclass(?) IS NOT NULL",StoredVector.Piece.index(dimensions))(_.getBoolean(1)))
      val before=indexed()
      run(s,changed => {
        val made=s.db.transaction(c => StoredVector.of(c,EmbeddingSpaceDescriptor.from(changed.config.embedding).id))
        made match {
          case Some(text: StoredVector.Text) =>
            assertEquals((text.dimensions,s.db.transaction(TextVectorInvariant.established(_,text)),indexed()),(dimensions,true,before),"the start made the space's tables, and no index over the search rows")
          case other => fail(s"the changed space is registered as $other")
        }
      })
    }
  }
  private def resizedPiece(dimensions: Int)(run: (ContractStore,ContractStore => Unit) => Unit): Unit = database { s =>
    /** The index of the search rows of `width` dimensions as the catalog has it: the relation, its definition and
      * whether it is valid. */
    def index(width: Int): Option[(Long,String,Boolean)] =
      s.db.transaction(c => Sql.one(c,"SELECT i.indexrelid::bigint,pg_get_indexdef(i.indexrelid),i.indisvalid FROM pg_index i WHERE i.indexrelid=to_regclass(?)",StoredVector.Piece.index(width))(r => (r.getLong(1),r.getString(2),r.getBoolean(3))))
    def dropped(): Unit = s.db.transaction { c => Sql.exec(c,s"DROP INDEX IF EXISTS ${StoredVector.Piece.index(dimensions)}"); () }
    val earlier=s.config.embedding.dimensions
    dropped()
    val before=index(earlier)
    assert(before.exists(_._3) && index(dimensions).isEmpty,s"the index of the fixture's $earlier dimensions, and none of $dimensions: $before")
    try run(s,_ => {
      // As PostgreSQL states the index that StoredVector.Piece.indexDefinition builds.
      val built=s"CREATE INDEX ${StoredVector.Piece.index(dimensions)} ON public.ch_search_chunks USING hnsw (((l2_normalize(embedding))::halfvec($dimensions)) halfvec_cosine_ops) WHERE (vector_dims(embedding) = $dimensions)"
      assertEquals(index(dimensions).map(found => (found._2,found._3)),Some((built,true)),"the start built the index of the configured dimensions")
      assertEquals(index(earlier),before,"the index of the earlier dimensions stays the relation that it was")
    }) finally dropped()
  }
  /** A reference of `holder`'s run at window 0, as that run records one for `input`: its own input hash for the
    * input, and the coordinates of the decision of `named`'s run at window 0, with the output hash that this decision
    * holds, or with `output` in its place. */
  private def refer(db: Database,holder: Claim,input: Json,named: Claim,output: Option[String]): Unit = db.transaction { c =>
    assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT ?,?,'Annotation',0,0,?,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,coalesce(NULLIF(?,''),k.output_hash) FROM ch_index_checkpoints k
      WHERE k.job_id=? AND k.run_id=? AND k.stage='Annotation' AND k.window_ordinal=0 AND k.part=0""",holder.jobId,holder.runId,annotation(holder,0,input).inputHash,output.getOrElse(""),named.jobId,named.runId),1)
  }

  test("N8, N21: a job whose published run holds its window by a reference that it recorded for the input fails where the reference names a decision that holds another output than it recorded, a decision for the same input of a job of another annotation identity, or one of another session; no annotation request is sent") { database { s =>
    val (window,x)=inputs(Fixtures.snapshot().messages,"goal").head
    val good=decisionOf(window,"goal")
    val other=annotated(s.config,"another-annotation-model")
    // N21: the decision is of a job of the session under another annotation identity.
    val foreignly=new Session
    val identity=s.under(other)
    identity.retarget("a",other.profile)
    val foreign=foreignly.next(identity)
    identity.archive.checkpoint(foreign,plain(foreign,0,x),good)
    s.retarget("a",s.config.profile)
    val q1=foreignly.next(s); refer(s.db,q1,x,foreign,None); s.storePublication(q1,Nil)
    // N8: the decision holds another output than the reference recorded.
    val outputs=new Session
    val own=outputs.next(s); s.archive.checkpoint(own,plain(own,0,x),good)
    val q2=outputs.next(s); refer(s.db,q2,x,own,Some(IndexCheckpoints.hash(Json.fromString("another output")))); s.storePublication(q2,Nil)
    // N21: the decision is of another session with the same text.
    s.archive.ingest("b",Fixtures.snapshot()); val elsewhere=claim(s,"b",lease)
    s.archive.checkpoint(elsewhere,plain(elsewhere,0,x),good)
    val sessions=new Session
    val q3=sessions.next(s); refer(s.db,q3,x,elsewhere,None); s.storePublication(q3,Nil)
    val states=List(("N21, another annotation identity",foreignly.id,"stored=reference verified=input contentKey=false"),("N8, another output",outputs.id,"stored=reference verified=named contentKey=false"),
      ("N21, another session",sessions.id,"stored=reference verified=input contentKey=false"))
    val generations=states.map((_,session,_) => published(s,session))
    val changed=s.under(space(s.config,"space-2"))
    val lane=new Lane(changed,"asked")
    assertEquals(lane.drained(),(Nil,1))
    for(((name,session,compared),generation) <- states.zip(generations)) {
      val failed=job(changed,session)
      failedUnmatched(changed,lane,failed,0,1,s"publishedGeneration=$generation governingVersion=0 $compared",name)
      assertEquals(changed.references(failed),Map.empty[(IndexingStage,Int,Int),(UUID,Int,Int)],name)
    }
  }}

  test("N20: a job whose published run holds its window by a reference that carries the genuine input hash of the window's input and names a genuine decision of another input with the same fragment geometry fails, although that decision passes the publication's validation for the window; no annotation request is sent") { database { s =>
    import ProblemPassages.{Decision,Part,Point}
    import WindowReuseFixtures.{message,request}
    def texts(word: String): List[Message] = (0 until 3).map(position => message(s"s$position",position,s"$word $position about topic $position")).toList
    val (one,another)=(texts("message"),texts("massage"))
    val ((window,x),(_,y))=(inputs(one,"goal").head,inputs(another,"goal").head)
    assert(x!=y)
    // The earlier revision holds the other text, and its job decided it.
    val receipt=s.archive.ingest("a",request(another))
    val earlier=claim(s,"a",lease)
    val decided=CheckpointJson.decision(Decision(Vector(Part(Point(0,0),Point(1,0),false,"the first message",List("first")),Part.context(Point(1,0),window.terminal))))
    s.archive.checkpoint(earlier,annotation(earlier,0,y),decided)
    // The published revision holds this text. Its run holds window 0 by a reference with its own hash for this
    // window's input, to the decision of the other text.
    s.advance((lease+1).seconds)
    s.archive.ingest("a",request(one,Some(s.headSnapshot("a",receipt.sessionId).source),1))
    val q=claim(s,"a",lease)
    refer(s.db,q,x,earlier,None)
    s.storePublication(q,Nil)
    ProblemPassages.validate(window,false,ProblemPassages.decode(window,false,decided))
    val generation=published(s,receipt.sessionId)
    val changed=s.under(space(s.config,"space-2"))
    val lane=new Lane(changed,"asked")
    assertEquals(lane.drained(),(Nil,0))
    failedUnmatched(changed,lane,job(changed,receipt.sessionId),0,1,s"publishedGeneration=$generation governingVersion=0 stored=reference verified=input contentKey=true","N20")
  }}

  test("CC.N13 (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, CC.R17): the statements that one attempt of a job of another space sends, each with its bound parameters, are the pinned list in its order, which was written once from the tree before the count's unit changed the read of a published decision: an attempt that reads its run's own reference at one window, takes a published decision that the published run holds as its own and one that it holds by a reference, and fails at a window whose published decision is not verified") { database { s =>
    import ProblemPassages.{Decision,Part,Point}
    import WindowReuseFixtures.{messages,request}
    val values=messages(0,202)
    val source=ProblemPassages.Source(values)
    val windows=Iterator.unfold(ProblemPassages.SourceCursor.start)(cursor => source.next(cursor).map(window => window -> window.next)).toVector
    assertEquals(windows.map(_.fragments.size),Vector(64,64,64,10))
    // Every decision of the fixture is Context alone: no passage is open after a window, so a window's input is its
    // source with nothing carried, and no window has a piece to embed. The attempt is its reads of decisions.
    def context(window: ProblemPassages.Window): Json = CheckpointJson.decision(Decision(Vector(Part.context(Point(0,0),window.terminal))))
    val inputOf=windows.map(window => Json.arr(window.sourceJson,Json.Null))
    // The earlier revision's job decided window 1.
    val first=s.archive.ingest("a",request(values))
    val earlier=claim(s,"a",lease)
    s.archive.checkpoint(earlier,annotation(earlier,1,inputOf(1)),context(windows(1)))
    // The published revision holds the same content. Its run holds windows 0 and 2 as decisions of its own, window 1
    // by a reference to the earlier job's decision, and at window 3 a decision of its own for another input.
    s.advance((lease+1).seconds)
    val second=s.archive.ingest("a",request(values,Some(s.headSnapshot("a",first.sessionId).source),1))
    val q=claim(s,"a",lease)
    assertEquals((q.jobId,q.revision),(second.jobId,2))
    List(0,2).foreach(index => s.archive.checkpoint(q,annotation(q,index,inputOf(index)),context(windows(index))))
    assertEquals(s.archive.windowWork(q,annotation(q,1,inputOf(1))),Some(WindowWork.Reused(context(windows(1)))))
    s.archive.checkpoint(q,annotation(q,3,Json.arr(windows(3).sourceJson,Json.fromString("another carried passage"))),context(windows(3)))
    s.storePublication(q,Nil)
    assertEquals(s.references(q.jobId),Map((IndexingStage.Annotation,1,0)->(earlier.jobId,1,0)))
    val generation=published(s,first.sessionId)
    val changed=s.under(space(s.config,"space-2"))
    val embedding=job(changed,first.sessionId)
    // An attempt that stopped after it had read the decision of window 0: the run holds its reference to it.
    val stopped=claim(changed,"a",lease)
    assertEquals(stopped.jobId,embedding)
    assertEquals(changed.archive.publishedContent(stopped),Some(PublishedContent(generation,2,202)))
    changed.archive.windowDecision(stopped,annotation(stopped,0,inputOf(0)),true) match {
      case WindowDecision.Reused(_) => ()
      case other => fail(s"the published decision of window 0 was to be taken: $other")
    }
    changed.advance((lease+1).seconds)
    // The attempt, by a worker whose archive is on a pool that keeps what it sends. The archive is the worker's one
    // port of the store, and every unit of it, the reads of the claimed messages among them, is on that pool.
    val recorder=new SentStatements
    val log=new WorkerLog
    val unasked=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[Decision] = IO.raiseError(new AssertionError("the annotation model was asked"))
    }
    val unembedded=new Embedder {
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("the embedder was asked"))
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("the embedder was asked"))
    }
    val pool=Database.withFactory(changed.config,changed.catalog,recorder)
    val sent=try {
      val worker=ModelFixtures.worker(new PostgresArchive(pool,changed.config),unasked,unembedded,changed.config,log.logger)
      recorder.taken()
      assert(worker.once.unsafeRunSync(),"no job to claim")
      recorder.taken()
    } finally pool.close()
    // The attempt was the one that the list is of: windows 0 to 2 took their decisions and window 3 failed the job.
    assertEquals(changed.job(embedding),JobRecord(JobState.Failed,2,Some(unmatchedCode),Some(IndexingStage.Annotation),0,None))
    assertEquals(changed.references(embedding),Map((IndexingStage.Annotation,0,0)->(q.jobId,0,0),(IndexingStage.Annotation,1,0)->(earlier.jobId,1,0),(IndexingStage.Annotation,2,0)->(q.jobId,2,0)))
    val unmatched=log.lines.filter(_.startsWith("window decision unmatched"))
    assertEquals(unmatched.map(_.replaceFirst(" fence=\\d+ "," ")),List(s"window decision unmatched jobId=$embedding windowOrdinal=3 totalWindows=4 publishedGeneration=$generation governingVersion=0 stored=own verified=none contentKey=true"))
    // Each value that a run of this fixture makes anew, by its role.
    val epoch=changed.db.transaction(c => Sql.one(c,"SELECT epoch FROM ch_revisions WHERE session_id=? AND revision=2",first.sessionId)(_.getObject(1,classOf[UUID])).get)
    val roles=Map(
      first.sessionId.toString->"session",epoch.toString->"epoch of the session",generation.toString->"published generation",
      s.config.profile->"earlier profile",changed.config.profile->"destination's profile",
      earlier.jobId.toString->"job of the earlier revision",earlier.runId.toString->"run of the earlier revision's job",
      q.jobId.toString->"job that published",q.runId.toString->"run that published",
      embedding.toString->"job of another space",stopped.runId.toString->"run of the job of another space",
      stopped.revisionBinding.id.toString->"binding of the head revision",
      IndexCheckpoints.hash(context(windows(0)))->"output hash of a decision of a window of 64 fragments")++
      inputOf.indices.map(index => annotation(stopped,index,inputOf(index)).inputHash->s"input hash of window $index for the job of another space")
    SentStatements.same(SentStatements.byRole(sent,roles),SentStatements.pinned(java.nio.file.Path.of("server/src/test/pinned/embedding-change/job-attempt.json")))
  }}

  for((name,damage) <- List[(String,(Database,Lineage) => Unit)](
    "a version without its lineage row" -> ((db,made) => db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ch_generation_lineage l USING ch_generations g,ch_jobs j WHERE g.id=l.generation AND j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile AND j.id=?",made.jobs(1)),1))),
    "a version without its job" -> ((db,made) => db.transaction(c => assertEquals(Sql.exec(c,"DELETE FROM ch_jobs WHERE id=?",made.jobs(1)),1))),
    "a gap in the versions" -> ((db,made) => db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_generations g SET lineage_version=5 FROM ch_sources s WHERE s.published=g.id AND s.id=?",made.session),1)))))
  test(s"N10: a job whose source publishes a chain that is not whole fails at its first window and says that no version governs it and that nothing was compared: $name") { database { s =>
    val made=lineage(s)
    val changed=s.under(space(s.config,"space-2"))
    damage(changed.db,made)
    val generation=published(changed,made.session)
    val lane=new Lane(changed,"asked")
    assertEquals(lane.drained(),(Nil,0))
    failedUnmatched(changed,lane,job(changed,made.session),0,4,s"publishedGeneration=$generation governingVersion=none stored=none verified=none contentKey=false",name)
  }}
}
final class EmbeddingSpaceJobTest extends EmbeddingSpaceJobPostgresCases(PostgresAdapter,SpaceForm.Text)
final class EmbeddingSpaceJobPieceTest extends EmbeddingSpaceJobPostgresCases(new PostgresFormAdapter(SpaceForm.Piece),SpaceForm.Piece)
