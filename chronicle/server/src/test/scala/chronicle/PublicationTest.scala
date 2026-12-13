package chronicle

import chronicle.api.*
import chronicle.ProblemPassages.{Decision,Part,Point}
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable
import scala.concurrent.duration.*

/** Sources, scripted models and reads of the publication's cases, for any store. */
object PublicationFixtures {
  def message(id: String,position: Int,text: String): Message = Message(id,None,"user",text,None,position)
  /** A revision of one raw file, a line per message: a new source, or revision `revision`+1 of `source`. Messages that
    * extend the previous revision's append to it; any other content replaces it. */
  def request(values: List[Message],source: Option[SourceIdentity]=None,revision: Int=0): IngestRequest = {
    val raw=values.map(m => Json.obj("id"->Json.fromString(m.id),"text"->Json.fromString(m.text)).noSpaces+"\n").mkString
    val base=Fixtures.snapshot()
    base.copy(source=source.getOrElse(base.source),expectedRevision=revision,messages=values,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  def context(position: Int): Message = message(s"c$position",position,s"context $position")
  private def finding(position: Int): String = s"shared finding ${position%5}"
  /** One passage whose summary and tags change in every window, until a passage whose metadata never changes follows it
    * from message `closing` on. Messages are one fragment each, 64 to a window. */
  def long(count: Int,closing: Int=Int.MaxValue): List[Message] = (0 until count).map { p =>
    if(p==0) message("n0-long",p,finding(p)) else if(p==closing) message(s"n$p-after",p,finding(p))
    else if(p%8==0) message(if(p<closing) s"w$p-long" else s"k$p-after",p,finding(p)) else context(p)
  }.toList
  /** One passage whose metadata never changes, among Context. */
  def steady(count: Int): List[Message] = (0 until count).map(p => if(p%8==0) message(s"k$p-tie",p,finding(p)) else context(p)).toList
  /** One passage, a piece per message. */
  def dense(count: Int): List[Message] = (0 until count).map(p => message(s"k$p-dense",p,s"dense finding $p")).toList
  /** A passage per message. */
  def passages(count: Int): List[Message] = (0 until count).map(p => message(s"n$p-each",p,s"single finding $p")).toList
  /** The windows of a revision of these messages. */
  def windows(values: List[Message]): Int = {
    val source=ProblemPassages.Source(values)
    Iterator.unfold(ProblemPassages.SourceCursor.start)(cursor => source.next(cursor).map(window => ((),window.next))).size
  }
  /** Per fragment a part directed by its message's id: `c` Context, `n` a new passage (continued by the message's later
    * fragments), `k` continues with the id's label as summary and tag, `w` continues with a summary and tag naming the
    * window (they change in every window). Counts its calls; `refusing`: any call is a failure of the case. */
  final class Scripted(refusing: Boolean=false) extends ScriptedAnnotator {
    val calls=new AtomicInteger(0)
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
      calls.incrementAndGet()
      if(refusing) throw new AssertionError("an annotation was asked for accepted work")
      var open=previous.nonEmpty
      val first=window.fragments.head.messagePosition
      val decision=Decision(window.fragments.zipWithIndex.map { (fragment,i) =>
        val (start,end)=(Point(i,0),Point(i+1,0)); val label=fragment.messageId.dropWhile(_!='-').drop(1)
        fragment.messageId.head match {
          case 'c' => Part.context(start,end)
          case kind =>
            val continued=open && (kind!='n' || fragment.byteStart>0); open=true
            if(kind=='w') Part(start,end,continued,s"$label w$first",List(label,s"w$first")) else Part(start,end,continued,label,List(label))
        }
      })
      ProblemPassages.validate(window,previous.nonEmpty,decision); decision
    }
  }
  /** The same vector for the same text; counts the texts it embedded. */
  final class Vectors extends Embedder {
    val texts=new AtomicInteger(0)
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
      texts.addAndGet(text.size)
      text.map { value => val h=Wire.hash(value); List(1.0,Integer.parseInt(h.take(4),16)/65536.0,Integer.parseInt(h.slice(4,8),16)/65536.0) }
    }
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker queried embedding"))
  }
  /** What a reader reads of an indexed view: its passages, each passage's source spans and its chunks, every page, with
    * the ids of rows replaced by their places (rows carry the ids of the runs that wrote them) and the session's by one
    * value (sources of the same content compare); and the chunks that a read of the session answers with the view. */
  final case class Content(passages: List[PassageInfo],spans: List[List[PassageSourceSpan]],chunks: List[Chunk],session: List[Chunk])
  private val page=100
  private def paged[A](read: Int => (List[A],Long)): List[A] = {
    val (first,total)=read(0)
    first++Iterator.iterate(page)(_+page).takeWhile(_<total).flatMap(offset => read(offset)._1)
  }
  def content(store: ContractStore,reader: String,session: UUID,view: ContentView): Content = {
    val passages=paged { offset => val result=store.reader.passages(reader,session,offset,page,Some(view)); (result.passages,result.total) }
    val spans=passages.map(passage => paged { offset => val result=store.reader.passageSpans(reader,session,passage.id,offset,page,Some(view)); (result.spans,result.total) })
    val chunks=paged { offset => val result=store.chunks(reader,session,view,offset,page); (result.chunks,result.total.toLong) }
    def placed(values: List[Chunk]): List[Chunk] = values.zipWithIndex.map((chunk,ordinal) => chunk.copy(id=new UUID(2,ordinal),sessionId=new UUID(0,0)))
    val read=store.archive.readSession(reader,session,Some(view))
    if(read.session.view!=view) throw new AssertionError(s"the session was read of ${read.session.view}, not of $view")
    Content(passages.map(passage => passage.copy(id=new UUID(1,passage.ordinal))),spans,placed(chunks),placed(read.chunks))
  }
}

/** The publication of a job's passages on both stores (slice F9 of the storage ports): what SessionArchive states under
  * ''Publications'', by what readers read and what a publication is asked for. A publication is the worker's: phase W's
  * accepted work replayed as rows (the Worker's own `ProblemRows`), published through the archive's port. A part of a
  * publication fails by the store's own fault (ContractStore.failing: a part that the store refuses whole), time is the
  * store's (ContractStore.advance), and what no port reads of a publication is ContractStore's (the generation a job's
  * run has staged). From StagedGenerationTest and GenerationLineageTest come the statements of what a reader sees
  * (a staged generation is no view; an incremental version reads as the whole content; earlier views read on); from
  * TransientPublicationTest what a hold keeps of a stopped publication (A3 and the leftover case, by the job's count of
  * consecutive failures); from IncrementalPublicationDifferentialTest the comparison of an incremental with a full
  * publication, through the ports. Their rows, statements, timeouts, locks and scripts stay in those suites. */
abstract class PublicationContract(adapter: StoreAdapter) extends munit.FunSuite {
  import PublicationFixtures.*
  /** The bound of the case whose body this thread is starting, where a leg declared one for it
    * ([[passagesRepeatBound]]). */
  private val startingBound=new ThreadLocal[Duration]
  /** The bound of a case of this suite: the suite's own, 5 minutes, or, for the one case that a leg gives a bound of
    * its own, that bound; either of them through the adapter, from which every contract class takes its bound
    * (`StoreAdapter.caseBound`, the leg's rule, which gives no shorter one than it is asked about).
    *
    * The mechanism is ClaimOrderLargeContract's, stated again here. munit (1.3.6) has a bound for a suite, not for a
    * case, but asks for it each time a case starts: `BaseFunSuite.test` puts a call of `munitTimeout` before a case's
    * body, on the thread that starts the body. The transform below sets [[startingBound]] around that start for the
    * tagged case alone, and only on a leg that declares a bound for it: every other case, and that case on every other
    * leg, is asked about with nothing set and has the suite's 5 minutes as its leg gives them. Were the bound asked
    * for on another thread, or the transform not applied, the case would have the suite's bound too: the mechanism can
    * fail only towards the shorter bound, and it cannot give the leg's bound to another case, since the thread's value
    * is removed when the case's start returns. Of these members only the tag is read while the class is constructed
    * (the cases are registered then): the thread's value, a leg's bound and the adapter's rule are read when a case
    * starts. */
  override def munitTimeout: Duration = adapter.caseBound(Option(startingBound.get).getOrElse(5.minutes))
  /** Marks the case of a repeat after a failed part of the passages ("a repeat continues and publishes once: after a
    * failed part of its passages …"): of the cases that one line registers, a case for each phase, that one alone. An
    * object, so that it is there when the case is registered, wherever the cases stand in this class. */
  private object PassagesRepeat extends munit.Tag("PassagesRepeat")
  /** The bound that a leg declares for that case in the place of the suite's (None: the suite's). A leg states it as a
    * named value, with what was measured and who decided it. */
  protected def passagesRepeatBound: Option[FiniteDuration] = None
  /** `test` under the bound a leg declares for it, read when the case starts. */
  private def bounded(test: Test,declared: => Option[FiniteDuration]): Test = test.withBody(() => declared match {
    case None => test.body()
    case Some(bound) => startingBound.set(bound); try test.body() finally startingBound.remove()
  })
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+ new TestTransform("a leg's own bound of a case",test =>
    if(test.tags(PassagesRepeat)) bounded(test,passagesRepeatBound) else test)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(options: munit.TestOptions)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(options)(body)
  /** The parts every case of a publication needs. */
  private val published=List(StorePart.Content,StorePart.Jobs,StorePart.Publications)
  /** A part of a publication that this store has: one of its last phase only on a store that has that phase. */
  private def staged(part: StoreOperation): Boolean = part match { case StoreOperation.SearchEntries(_) => adapter.lastPhase; case _ => true }
  private def worker(archive: SessionArchive,config: Config,annotator: ProblemPassageAnnotator,embedder: Embedder=new Vectors): Worker = ModelFixtures.worker(archive,annotator,embedder,config,new WorkerLog().logger)
  private def once(archive: SessionArchive,config: Config,annotator: ProblemPassageAnnotator): Boolean = worker(archive,config,annotator).once.unsafeRunSync()
  private def drain(archive: SessionArchive,config: Config,annotator: ProblemPassageAnnotator): Unit = while(once(archive,config,annotator)) {}
  /** The store's time moves to the end of the job's hold, or past the end of its lease. */
  private def due(store: ContractStore,job: UUID): Unit =
    store.advance(store.job(job).until.fold(Duration.Zero)(end => java.time.Duration.between(store.now,end).toNanos.nanos.max(Duration.Zero))+1.second)
  private val deadline=StorageFailureClass.DeadlineExceeded
  private def refusing(store: ContractStore,part: StoreOperation): Unit = { store.failing(StoreFault(part,deadline,FaultEffect.Refused,1)); () }
  private def held(store: ContractStore,job: UUID,consecutive: Int): Unit = {
    val record=store.job(job)
    assertEquals((record.state,record.error,record.attempts,record.consecutive),(JobState.Queued,Some(Jobs.transientCode),0,consecutive))
  }
  private def code(body: => Any): String = intercept[DomainError](body).code
  /** An archive that records what the worker's publications are asked and answer, and the parents it is given. */
  private final class Recorded(delegate: SessionArchive) extends ForwardingArchive(delegate) {
    final class Call(val claim: Claim,val rows: ProblemRows) {
      val asked=mutable.ListBuffer.empty[String]
      /** Per step handed out, its rows as a store counts them. */
      val passageRows=mutable.ListBuffer.empty[(Int,Int)]; val pieceRows=mutable.ListBuffer.empty[(Int,Int)]
      var result=Option.empty[Either[Throwable,Boolean]]
    }
    val calls=mutable.ListBuffer.empty[Call]
    val parents=mutable.ListBuffer.empty[Option[PublicationParent]]
    override def publicationParent(claim: Claim): Option[PublicationParent] = { val parent=delegate.publicationParent(claim); parents+=parent; parent }
    override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = {
      val call=new Call(claim,rows); calls+=call
      val recorded=new ProblemRows {
        def parent: Option[PublicationParent] = rows.parent
        def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
          call.asked+=s"passages from $from"
          rows.passages(from) { (step,value) => call.passageRows+=((step,value.opened.size+value.closed.size+value.spans.size+value.context.size)); write(step,value) }
        }
        def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit = {
          call.asked+=s"pieces from $from"
          rows.pieces(from,stored) { (step,values) => call.pieceRows+=((step,values.size)); write(step,values) }
        }
      }
      try { val result=delegate.publishProblems(claim,recorded); call.result=Some(Right(result)); result } catch { case error: Throwable => call.result=Some(Left(error)); throw error }
    }
  }
  /** The step a repeat starts at after one part of `rows` was written: the step of the row that filled the part. */
  private def stepOfFirstPart(rows: Iterable[(Int,Int)]): Int = {
    var written=0
    rows.find { (_,count) => written+=count; written>=PassageStorage.rowsPerBatch }.map(_._1).getOrElse(fail("the phase has less than one part of rows"))
  }
  private def view(store: ContractStore,session: UUID): ContentView = store.archive.session("a",session).view
  private def absent(store: ContractStore,session: UUID,pin: ContentView): Unit = {
    assertEquals(code(store.reader.passages("a",session,0,10,Some(pin))),"not-found")
    assertEquals(code(store.reader.passageSpans("a",session,new UUID(0,0),0,10,Some(pin))),"not-found")
    assertEquals(code(store.chunks("a",session,pin)),"not-found")
    assertEquals(code(store.archive.readSession("a",session,Some(pin))),"not-found")
    assertEquals(code(store.archive.messages("a",session,0,10,Some(pin))),"not-found")
  }

  for((name,part) <- List("its passages" -> StoreOperation.StagePassages(0),"its pieces" -> StoreOperation.StagePieces(200),"its search entries" -> StoreOperation.SearchEntries(200)) if staged(part))
  on(published*)(s"nothing of a generation is read before its switch: an incremental publication stopped in $name leaves every reader on the previous generation and its staged generation no view; its job's next attempt switches to that generation, whole, and the previous one reads on") { adapter.store(Fixtures.config()) { store =>
    val archive=store.archive; val config=store.config; val model=new Scripted
    val first=archive.ingest("a",request(dense(120))); drain(archive,config,model)
    val previous=view(store,first.sessionId); val before=content(store,"a",first.sessionId,previous)
    assertEquals((previous.revision,before.chunks.size),(1,120))
    val second=archive.ingest("a",request(dense(250),Some(store.headSnapshot("a",first.sessionId).source),1))
    refusing(store,part)
    assert(once(archive,config,model)); held(store,second.jobId,1)
    // Stopped: the reader of the session, of the previous generation and of the staged one.
    val staged=store.staged(second.jobId).getOrElse(fail("the stopped publication staged no generation"))
    val info=archive.session("a",first.sessionId)
    assertEquals((info.view,info.revision,info.indexedRevision),(previous,2,Some(1)))
    assertEquals(content(store,"a",first.sessionId,previous),before)
    assertEquals(store.reader.passages("a",first.sessionId,0,10,None).view,previous)
    assertEquals((store.archive.readSession("a",first.sessionId,None).session.view,store.archive.pageChunks("a",first.sessionId,0,10,None).view),(previous,previous))
    assertEquals(store.archive.statuses("a",0,100).jobs.map(job => (job.revision,job.state)).sortBy(_._1),List((1,JobState.Complete),(2,JobState.Queued)))
    assertEquals(store.chunks("a",first.sessionId,previous,100,100).total,120)
    absent(store,first.sessionId,ContentView(2,Some(staged)))
    val unindexed=store.reader.passages("a",first.sessionId,0,10,Some(ContentView(2,None)))
    assertEquals((unindexed.format,unindexed.passages,unindexed.total),(PassageFormat.Unindexed,Nil,0L))
    // The next attempt of the job's run switches to the generation it staged.
    due(store,second.jobId); assert(once(archive,config,model))
    assertEquals(store.job(second.jobId).state,JobState.Complete)
    val published=archive.session("a",first.sessionId)
    assertEquals((published.view,published.indexedRevision,store.staged(second.jobId)),(ContentView(2,Some(staged)),Some(2),None))
    val whole=archive.ingest("b",request(dense(250))); drain(archive,config,new Scripted)
    assertEquals(content(store,"a",first.sessionId,published.view),content(store,"b",whole.sessionId,store.archive.session("b",whole.sessionId).view))
    assertEquals(content(store,"a",first.sessionId,previous),before,"the replaced generation reads on after the switch and its retirement")
    // Phase W's work was accepted before the publication stopped: no window of the two revisions is asked twice.
    assertEquals(model.calls.get,windows(dense(120))+windows(dense(250))-(windows(dense(120))-1))
  }}

  /** A publication of more than one part in each phase, a part that fails after the phase's first part was written, what
    * the stopped attempt asked of its rows and what the repeat asks: the steps from the one that filled the first part. */
  private final case class Stop(name: String,values: List[Message],part: StoreOperation,asked: List[String],repeat: Recorded#Call => List[String])
  for(Stop(name,values,part,asked,repeat) <- List(
    Stop("passages",passages(640),StoreOperation.StagePassages(300),List("passages from 0"),stopped => List(s"passages from ${stepOfFirstPart(stopped.passageRows)}","pieces from 0")),
    Stop("pieces",dense(640),StoreOperation.StagePieces(600),List("passages from 0","pieces from 0"),stopped => List(s"pieces from ${stepOfFirstPart(stopped.pieceRows)}")),
    Stop("search entries",dense(640),StoreOperation.SearchEntries(600),List("passages from 0","pieces from 0"),_ => Nil)) if staged(part))
  on(published*)(s"a repeat continues and publishes once: after a failed part of its $name a publication's next attempt asks its rows from the step the store kept, writes no finished phase again, calls no model and switches to the staged generation; a further call of the claim publishes nothing".withTags(if(name=="passages") Set(PassagesRepeat) else Set.empty)) { adapter.store(Fixtures.config()) { store =>
    val config=store.config; val archive=new Recorded(store.archive); val model=new Scripted; val vectors=new Vectors
    val receipt=archive.ingest("a",request(values))
    refusing(store,part)
    assert(worker(archive,config,model,vectors).once.unsafeRunSync()); held(store,receipt.jobId,1)
    val stopped=archive.calls.toList match { case List(call) => call; case other => fail(s"one publication was expected, not ${other.size}") }
    assertEquals(stopped.asked.toList,asked)
    assertEquals(stopped.result.flatMap(_.left.toOption).flatMap(StorageFailure.classOf),Some(deadline))
    val staged=store.staged(receipt.jobId).getOrElse(fail("the stopped publication staged no generation"))
    assertEquals(archive.session("a",receipt.sessionId).indexedRevision,None)
    val (calls,texts)=(model.calls.get,vectors.texts.get)
    assertEquals(calls,windows(values))
    due(store,receipt.jobId); assert(worker(archive,config,model,vectors).once.unsafeRunSync())
    val repeated=archive.calls.toList.last
    assertEquals(repeated.asked.toList,repeat(stopped))
    assertEquals((repeated.result,model.calls.get,vectors.texts.get),(Some(Right(true)),calls,texts))
    assertEquals((view(store,receipt.sessionId),store.job(receipt.jobId).state,store.staged(receipt.jobId)),(ContentView(1,Some(staged)),JobState.Complete,None))
    val whole=archive.ingest("b",request(values)); drain(store.archive,config,new Scripted)
    assertEquals(content(store,"a",receipt.sessionId,ContentView(1,Some(staged))),content(store,"b",whole.sessionId,store.archive.session("b",whole.sessionId).view))
    // Published once: no job is left, and the claim that switched is no longer current.
    assert(!worker(archive,config,model,vectors).once.unsafeRunSync())
    assert(!store.archive.publishProblems(repeated.claim,repeated.rows))
    assertEquals((view(store,receipt.sessionId),archive.calls.size),(ContentView(1,Some(staged)),2))
  }}

  if(adapter.lastPhase) on(published*)("the resume hint: an attempt that writes the part of the search entries its job last stopped in has got past that failure, so the count of consecutive failures starts again; one that stops there again adds to it; an attempt that stops nowhere and commits nothing keeps the hint") { adapter.store(Fixtures.config()) { store =>
    val archive=store.archive; val config=store.config; val model=new Scripted
    val values=dense(1100); val receipt=archive.ingest("a",request(values)); val id=receipt.jobId
    // The first attempt staged every row (progress) and stopped in the first part of the search entries.
    refusing(store,StoreOperation.SearchEntries(0)); assert(once(archive,config,model)); held(store,id,1)
    // The second stopped there again and committed nothing.
    refusing(store,StoreOperation.SearchEntries(0)); due(store,id); assert(once(archive,config,model)); held(store,id,2)
    // The third wrote that part, first and alone, and stopped in a later one.
    refusing(store,StoreOperation.SearchEntries(500)); due(store,id); assert(once(archive,config,model)); held(store,id,1)
    // The fourth failed before its publication kept anything: no part to stop in, no progress.
    val outage=new ForwardingArchive(archive) {
      override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = throw StorageFailure(StorageFailureClass.Unavailable,None,new java.io.IOException("synthetic: the store cannot be reached"))
    }
    due(store,id); assert(once(outage,config,model)); held(store,id,2)
    // The fifth wrote the part the third stopped in (the hint outlived the fourth) and stopped in the last one.
    refusing(store,StoreOperation.SearchEntries(1000)); due(store,id); assert(once(archive,config,model)); held(store,id,1)
    assertEquals((archive.session("a",receipt.sessionId).indexedRevision,store.staged(id).nonEmpty),(None,true))
    due(store,id); assert(once(archive,config,model))
    assertEquals((store.job(id).state,archive.session("a",receipt.sessionId).indexedRevision,model.calls.get),(JobState.Complete,Some(1),windows(values)))
    assertEquals(content(store,"a",receipt.sessionId,view(store,receipt.sessionId)).chunks.size,1100)
  }}

  if(adapter.lastPhase) on(published*)("a staged step is progress: an attempt that writes a part of the pieces starts the count of consecutive failures again; one that resumes and writes none adds to it") { adapter.store(Fixtures.config()) { store =>
    val archive=store.archive; val config=store.config; val model=new Scripted
    val values=dense(640); val receipt=archive.ingest("a",request(values)); val id=receipt.jobId
    // The first attempt wrote the first part of the pieces and failed in the second.
    refusing(store,StoreOperation.StagePieces(600)); assert(once(archive,config,model)); held(store,id,1)
    // The second resumed in that part and failed in it again: nothing written.
    refusing(store,StoreOperation.StagePieces(600)); due(store,id); assert(once(archive,config,model)); held(store,id,2)
    // The third wrote it and stopped in the search entries.
    refusing(store,StoreOperation.SearchEntries(0)); due(store,id); assert(once(archive,config,model)); held(store,id,1)
    due(store,id); assert(once(archive,config,model))
    assertEquals((store.job(id).state,archive.session("a",receipt.sessionId).indexedRevision,model.calls.get),(JobState.Complete,Some(1),windows(values)))
  }}

  if(adapter.lastPhase) on(published*)("discarded embedding parts make a stopped publication write its staged pieces again: resumed by a worker that groups the embedding parts otherwise, it asks its pieces from the first step although every phase was staged, and switches to the staged generation") { adapter.store(Fixtures.config()) { store =>
    val config=store.config; val archive=new Recorded(store.archive); val model=new Scripted; val vectors=new Vectors
    val values=dense(100); val receipt=archive.ingest("a",request(values))
    refusing(store,StoreOperation.SearchEntries(0))
    assert(worker(archive,config,model,vectors).once.unsafeRunSync()); held(store,receipt.jobId,1)
    val staged=store.staged(receipt.jobId).getOrElse(fail("the stopped publication staged no generation"))
    val embedded=vectors.texts.get
    assertEquals((archive.calls.last.asked.toList,embedded),(List("passages from 0","pieces from 0"),values.size))
    // The same run under another embedding batch size: its accepted parts are of another grouping, so the worker
    // discards them and embeds its windows again; the staged pieces may hold the discarded parts' vectors.
    val regrouped=config.copy(indexing=config.indexing.copy(embeddingBatchSize=config.indexing.embeddingBatchSize/2))
    due(store,receipt.jobId); assert(worker(archive,regrouped,model,vectors).once.unsafeRunSync())
    assertEquals((archive.calls.last.asked.toList,archive.calls.last.result,vectors.texts.get-embedded,model.calls.get),(List("pieces from 0"),Some(Right(true)),values.size,windows(values)))
    assertEquals((view(store,receipt.sessionId),store.staged(receipt.jobId)),(ContentView(1,Some(staged)),None))
    val whole=archive.ingest("b",request(values)); drain(store.archive,config,new Scripted)
    assertEquals(content(store,"a",receipt.sessionId,view(store,receipt.sessionId)),content(store,"b",whole.sessionId,store.archive.session("b",whole.sessionId).view))
  }}

  for(horizon <- List(ProblemRows.metadataHorizonWindows,2))
  on(published:+StorePart.Accounts*)(s"an incremental generation reads as a full one (metadata horizon $horizon): each append's publication asks the models for the windows from its parent's cut on only and reads, through every page of passages, spans and chunks, as a root of the same revision does, from a root and from an incremental parent, where the open passage's metadata changes and after it closed; a root republication of the last revision from the accepted work reads the same; every earlier view reads as when it was published") { adapter.store(Fixtures.config().copy(indexing=Fixtures.config().indexing.copy(metadataHorizonWindows=horizon))) { store =>
    val config=store.config; val archive=store.archive; val model=new Scripted
    val revisions=List(long(150),long(260),long(300,270))
    val first=archive.ingest("a",request(revisions.head)); drain(archive,config,model)
    val source=store.headSnapshot("a",first.sessionId).source
    assertEquals(model.calls.get,windows(revisions.head))
    val views=mutable.ListBuffer(view(store,first.sessionId) -> content(store,"a",first.sessionId,view(store,first.sessionId)))
    var lastJob=first.jobId
    for((values,revision) <- revisions.zipWithIndex.drop(1)) {
      val asked=model.calls.get
      val job=archive.ingest("a",request(values,Some(source),revision)).jobId; drain(archive,config,model)
      lastJob=job
      assertEquals(model.calls.get-asked,windows(values)-(windows(revisions(revision-1))-1),"the windows from the parent's cut on")
      val published=view(store,first.sessionId); val incremental=content(store,"a",first.sessionId,published)
      assertEquals((published.revision,store.job(job).state),(revision+1,JobState.Complete))
      val whole=archive.ingest("b",request(values)); drain(archive,config,new Scripted)
      assertEquals(incremental,content(store,"b",whole.sessionId,store.archive.session("b",whole.sessionId).view),s"revision ${revision+1}")
      views+=(published -> incremental)
    }
    // The same revision again, as a root from the accepted work.
    val last=views.last._1
    val head=archive.session("a",first.sessionId)
    val rooted=new ForwardingArchive(archive) { override def publicationParent(claim: Claim): Option[PublicationParent] = None }
    store.retry(lastJob); val unasked=new Scripted(refusing=true); drain(rooted,config,unasked)
    val republished=view(store,first.sessionId)
    assertEquals((unasked.calls.get,republished.revision,republished==last,head.revision),(0,revisions.size,false,revisions.size))
    assertEquals(content(store,"a",first.sessionId,republished),views.last._2)
    views.foreach((pin,read) => assertEquals(content(store,"a",first.sessionId,pin),read,s"the view of revision ${pin.revision}"))
  }}

  on(published++List(StorePart.Accounts,StorePart.OwnerRebuild)*)("the parent of a publication: none for a source's first publication, a replacement, a rebuild's run, a published generation that is retired, in an old format or without a cut; the published generation, as the next version of its lineage, for an append") { adapter.store(Fixtures.config()) { store =>
    val config=store.config; val archive=new Recorded(store.archive); val model=new Scripted
    def publish(values: List[Message],source: Option[SourceIdentity],revision: Int): (UUID,Option[PublicationParent]) = {
      val asked=archive.parents.size
      val receipt=archive.ingest("a",request(values,source,revision)); drain(archive,config,model)
      assertEquals((store.job(receipt.jobId).state,archive.parents.size),(JobState.Complete,asked+1))
      (receipt.sessionId,archive.parents.last)
    }
    def generation(session: UUID): UUID = view(store,session).generationId.get
    def shape(parent: Option[PublicationParent]): Option[(UUID,UUID,Int,Int)] = parent.map(value => (value.generation,value.lineage,value.version,value.cut.window))
    val (session,none)=publish(steady(100),None,0); val source=Some(store.headSnapshot("a",session).source)
    assertEquals(none,None,"a first publication")
    val root=generation(session)
    assertEquals(shape(publish(steady(200),source,1)._2),Some((root,root,0,windows(steady(100))-1)),"an append to a root")
    val second=generation(session)
    assertEquals(shape(publish(steady(300),source,2)._2),Some((second,root,1,windows(steady(200))-1)),"an append to a version")
    // A replacement: the first message differs, so the revision does not continue the published one.
    val replaced=message("k0-tie",0,"another finding")::steady(300).tail
    assertEquals(publish(replaced,source,3)._2,None,"a replacement")
    val fresh=generation(session)
    assertEquals(shape(publish(replaced:+message("k300-tie",300,"an appended finding"),source,4)._2),Some((fresh,fresh,0,windows(replaced)-1)),"an append to the replacement's root")
    // A confirmed rebuild's run publishes a root; the next append continues it.
    val appended=replaced:+message("k300-tie",300,"an appended finding")
    store.rebuild("a"); val asked=archive.parents.size; drain(archive,config,model)
    assertEquals(archive.parents.drop(asked).toList,List(None),"a rebuild's run")
    val rebuilt=generation(session)
    assertEquals(shape(publish(appended:+context(301),source,5)._2),Some((rebuilt,rebuilt,0,windows(appended)-1)),"an append after the rebuild's publication")
    // A published generation that is retired, or in an old format, is no parent.
    val latest=generation(session)
    store.leftover(latest) { assertEquals(publish(appended++List(context(301),context(302)),source,6)._2,None,"a published generation in an old format") }
    store.retire(generation(session))
    assertEquals(publish(appended++List(context(301),context(302),context(303)),source,7)._2,None,"a retired published generation")
    // A generation published without a cut (no window's rows) is never a parent.
    val other=store.archive.ingest("a",request(steady(10))); val claim=store.archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).get
    assert(store.archive.publishProblems(claim,ProblemsPublication.rows(TestPublications.from(claim,Nil))))
    val next=store.archive.ingest("a",request(steady(20),Some(store.headSnapshot("a",other.sessionId).source),1))
    val continued=store.archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).get
    assertEquals((continued.jobId,store.archive.publicationParent(continued)),(next.jobId,None))
  }}
  on(published*)("with incremental publication off every publication is a root") { adapter.store(Fixtures.config().copy(indexing=Fixtures.config().indexing.copy(incrementalPublication=false))) { store =>
    val config=store.config; val archive=new Recorded(store.archive); val model=new Scripted
    val first=archive.ingest("a",request(steady(100))); drain(archive,config,model)
    archive.ingest("a",request(steady(200),Some(store.headSnapshot("a",first.sessionId).source),1)); drain(archive,config,model)
    // A root reads every window; the windows before the earlier revision's last one are that revision's accepted work.
    assertEquals((archive.parents.toList,model.calls.get,view(store,first.sessionId).revision),(List(None,None),windows(steady(100))+windows(steady(200))-(windows(steady(100))-1),2))
    assertEquals(content(store,"a",first.sessionId,view(store,first.sessionId)).chunks.size,25)
  }}

  if(adapter.lastPhase) on(published++List(StorePart.Accounts,StorePart.OwnerRebuild)*)("a claim that is no longer current publishes nothing: a publication whose lease ends while it stages answers false and no reader sees it; what it staged is continued by the next claim of its run, and abandoned, never a view, once the job publishes as another run") { adapter.store(Fixtures.config()) { store =>
    val config=store.config; val archive=new Recorded(store.archive); val model=new Scripted
    val receipt=archive.ingest("a",request(dense(120)))
    // The lease ends after the passages are staged and the last window's pieces are handed over, before the store
    // writes a part of the pieces (the rows read no accepted work after that step, so the store's own check is next).
    val last=windows(dense(120))-1
    val expiring=new ForwardingArchive(archive) {
      override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = archive.publishProblems(claim,new ProblemRows {
        def parent: Option[PublicationParent] = rows.parent
        def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = rows.passages(from)(write)
        def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit =
          rows.pieces(from,stored) { (step,values) => if(step==last) due(store,claim.jobId); write(step,values) }
      })
    }
    assert(once(expiring,config,model))
    val stale=archive.calls.toList match { case List(call) => call; case other => fail(s"one publication was expected, not ${other.size}") }
    assertEquals(stale.result,Some(Right(false)))
    val staged=store.staged(receipt.jobId).getOrElse(fail("the stale publication's staged generation is gone"))
    assertEquals((store.job(receipt.jobId).state,archive.session("a",receipt.sessionId).indexedRevision),(JobState.Running,None))
    absent(store,receipt.sessionId,ContentView(1,Some(staged)))
    assert(!store.archive.publishProblems(stale.claim,stale.rows),"the stale claim again")
    // The job's run, claimed again, continues: the passages are not asked again.
    assert(once(archive,config,model))
    assertEquals((archive.calls.last.asked.toList,archive.calls.last.result),(List("pieces from 0"),Some(Right(true))))
    assertEquals((view(store,receipt.sessionId),model.calls.get),(ContentView(1,Some(staged)),windows(dense(120))))
    // Another source's publication stops; a rebuild makes its job another run, whose publication starts from nothing.
    val second=archive.ingest("a",request(dense(100)))
    refusing(store,StoreOperation.SearchEntries(0)); assert(once(archive,config,model)); held(store,second.jobId,1)
    val left=store.staged(second.jobId).getOrElse(fail("the stopped publication staged no generation"))
    store.rebuild("a"); val published=archive.calls.size; drain(archive,config,model)
    val rebuilt=archive.calls.drop(published).toList.filter(_.claim.jobId==second.jobId)
    assertEquals(rebuilt.map(call => (call.asked.toList,call.result)),List((List("passages from 0","pieces from 0"),Some(Right(true)))))
    val now=view(store,second.sessionId)
    assertEquals((now.revision,now.generationId.contains(left),store.staged(second.jobId)),(1,false,None))
    absent(store,second.sessionId,ContentView(1,Some(left)))
  }}

  on(published++List(StorePart.Accounts,StorePart.OwnerRebuild)*)("an explicit rebuild's publication retires every earlier generation of the source at once, each version of a lineage: their views answer indexed-view-retired, the revisions' raw stays, and the rebuild's run asks the models for every window") { adapter.store(Fixtures.config()) { store =>
    val config=store.config; val archive=store.archive; val model=new Scripted
    val first=archive.ingest("a",request(long(150))); drain(archive,config,model)
    val root=view(store,first.sessionId)
    archive.ingest("a",request(long(260),Some(store.headSnapshot("a",first.sessionId).source),1)); drain(archive,config,model)
    val version=view(store,first.sessionId); val before=content(store,"a",first.sessionId,version)
    assertEquals((root.revision,version.revision),(1,2))
    store.rebuild("a"); val asked=model.calls.get; drain(archive,config,model)
    val rebuilt=view(store,first.sessionId)
    assertEquals((rebuilt.revision,rebuilt==version,model.calls.get-asked),(2,false,windows(long(260))))
    assertEquals(content(store,"a",first.sessionId,rebuilt),before)
    for(pin <- List(root,version)) {
      assertEquals(code(store.reader.passages("a",first.sessionId,0,10,Some(pin))),"indexed-view-retired")
      assertEquals(code(store.chunks("a",first.sessionId,pin)),"indexed-view-retired")
      assertEquals(store.raw("a",first.sessionId,pin.revision).revision,pin.revision)
    }
  }}
  // From OwnerIndexingJobsTest (a publication between batches cannot restage or switch after off-on), through the ports.
  on(published:+StorePart.Accounts*)("a claim that its owner's indexing no longer admits publishes nothing more: off and on again between two parts, the publication writes no further part and switches nothing; the next claim of the job's run continues what it staged") { adapter.store(Fixtures.config()) { store =>
    val archive=store.archive
    val receipt=archive.ingest("a",Fixtures.snapshot())
    val old=archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get
    val rows=ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(old))
    var staged=Option.empty[UUID]
    val switching=new ProblemRows {
      def parent: Option[PublicationParent] = rows.parent
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
        staged=store.staged(old.jobId)
        val result=rows.passages(from)(write)
        // The rows are handed over and their part is not written yet.
        store.chooseIndexing("a",false); store.chooseIndexing("a",true)
        result
      }
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit = fail("a publication that the indexing no longer admits went on to its pieces")
    }
    assert(!archive.publishProblems(old,switching))
    assert(staged.nonEmpty,"the publication had staged its generation before the choice changed")
    assertEquals(store.staged(old.jobId),staged)
    assertEquals(archive.session("a",receipt.sessionId).view,ContentView(1,None))
    assertEquals(store.job(receipt.jobId).state,JobState.Running,"the publication leaves the job as it is")
    assert(!archive.publishProblems(old,rows),"nor does the claim publish afterwards")
    val resumed=archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals((resumed.jobId,resumed.runId),(old.jobId,old.runId))
    assert(archive.publishProblems(resumed,rows))
    assertEquals(archive.session("a",receipt.sessionId).view,ContentView(1,staged))
  }}

  on(published:+StorePart.StoredForm*)("a refused text-vector batch keeps no piece or vector from its prefix") { adapter.store(Fixtures.config()) { store =>
    assertEquals(store.form,SpaceForm.Text)
    val archive=store.archive
    val messages=List(message("first",0,"synthetic accepted text"),message("second",1,"synthetic missing text"))
    val receipt=archive.ingest("a",request(messages))
    val claim=archive.claim(Set(store.config.profile),ClaimScope.Owner("a"),300).get
    val chunks=Fragments.split(messages).map(chunk => IndexedChunk(chunk.copy(sessionId=receipt.sessionId),List(1.0,0.0,0.0)))
    assertEquals(chunks.size,2)
    val complete=ProblemsPublication.rows(TestPublications.from(claim,chunks))
    var passageRuns=0
    var broken=true
    var generation=Option.empty[UUID]
    val missing=UUID.randomUUID()
    val rows=new ProblemRows {
      def parent: Option[PublicationParent] = complete.parent
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
        passageRuns+=1
        complete.passages(from)(write)
      }
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit = {
        if(broken) generation=store.staged(receipt.jobId)
        complete.pieces(from,stored) { (step,parts) =>
          write(step,parts.map(piece => if(broken && piece.ordinal==1) piece.copy(embedded=ProblemRows.Embedded.Rewritten(missing,None)) else piece))
        }
      }
    }
    val before=store.textVectors
    assertEquals(code(archive.publishProblems(claim,rows)),"internal")
    assertEquals(store.textVectors,before)
    assert(generation.nonEmpty,"the generation was staged before the refused batch")
    assertEquals(store.staged(receipt.jobId),generation)
    assertEquals(view(store,receipt.sessionId),ContentView(1,None))
    broken=false
    assert(archive.publishProblems(claim,rows))
    val publishedView=view(store,receipt.sessionId)
    assertEquals(publishedView,ContentView(1,generation))
    assertEquals(store.chunks("a",receipt.sessionId,publishedView).chunks.map(_.text),chunks.map(_.chunk.text))
    assertEquals(store.textVectors,before++chunks.map(chunk => "a" -> StoredVector.key(chunk.chunk.text)),
      "the retry must write both pieces, including the prefix of the failed batch")
    assertEquals(passageRuns,1,"the earlier completed phase was not rolled back")
  }}
}
final class PublicationDummyTest extends PublicationContract(MemoryAdapter)
final class PublicationPostgresTest extends PublicationContract(PostgresAdapter)
final class PublicationClickHouseTest extends PublicationContract(chronicle.storage.clickhouse.ClickHouseAdapter) {
  /** The bound of "a repeat continues and publishes once: after a failed part of its passages …" on this leg, and of
    * that case alone: 15 minutes, where the suite's bound is 5, by the owner's standing rule for a contract case that
    * does not fit this leg's bound (Q328: "that one case gets a declared bound there of three times its time measured
    * at a load of about 50, rounded up to a multiple of 5 minutes, stated beside it with the measurement"), which the
    * integrator applied to this case (slice H18).
    *
    * Measured on the engine of this tree at a load of about 50: 257.7 s. Three times 257.7 s is 773 s: 15 minutes.
    * The case in whole runs of this leg's lane (chronicle/scripts/test-clickhouse.sh), with the host's 1-minute load
    * over it. Under the suite's 5 minutes it passed, on the engine before this tree's, in 216.2, 218.7, 226.7 and
    * 228.1 s at loads of 38 to 79 (four lanes at a14946bf4) and, on the engine of this tree, in 228.9 s at 18 to 30
    * (median 22; 6c157075c) and in those 257.7 s at 40 to 74 (median 48; 6081211b2). The 5 minutes failed it at
    * 301.7 s on this engine, load 53 to 143 (median 127; 96b36e812), and at 311.9 s on the one before, in another
    * slice's tree in the same minutes. The case of the same repeat after a failed part of the pieces takes 30 to 36 s
    * here. Nothing of the case is changed for the bound; in memory and on PostgreSQL it keeps the suite's bound, as
    * every other case of the suite does on every leg. */
  private val passagesRepeatOnClickHouse: FiniteDuration=15.minutes
  override protected def passagesRepeatBound: Option[FiniteDuration] = Some(passagesRepeatOnClickHouse)
}
