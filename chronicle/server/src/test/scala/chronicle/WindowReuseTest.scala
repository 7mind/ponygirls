package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*
import ProblemPassages.{Decision,Part,Point}

/** Sources and scripted models of the window-reuse cases, for any store. */
object WindowReuseFixtures {
  def message(id: String,position: Int,text: String): Message = Message(id,None,"user",text,None,position)
  /** Short distinct messages from position `from`: one fragment each, 64 to a window. */
  def messages(from: Int,until: Int): List[Message] = (from until until).map(i => message(s"s$i",i,s"message $i about topic ${i%7}")).toList
  def request(values: List[Message],source: Option[SourceIdentity]=None,revision: Int=0): IngestRequest = {
    val raw=values.map(m => Json.obj("id"->Json.fromString(m.id),"text"->Json.fromString(m.text)).noSpaces+"\n").mkString
    val base=Fixtures.snapshot()
    base.copy(source=source.getOrElse(base.source),expectedRevision=revision,messages=values,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** A filler message ('x's, id `fill…`) placed after `before` that ends a window exactly: `following` no longer fits. */
  def filler(id: String,before: List[Message],following: Message): Message =
    (62*ProblemPassages.maximumFragmentBytes to 58*ProblemPassages.maximumFragmentBytes by -16).iterator.map(n => message(id,before.size,"x"*n)).find { candidate =>
      val source=ProblemPassages.Source(before:+candidate:+following)
      Iterator.iterate(source.next(ProblemPassages.SourceCursor.start))(_.flatMap(window => source.next(window.next))).takeWhile(_.nonEmpty).flatten
        .exists(window => window.next.messagePosition==before.size+1 && window.next.utf16Offset==0)
    }.getOrElse(throw new AssertionError("no filler length ends a window"))
  /** A window that starts with a filler message is Context; any other is a new problem named by the label and its first
    * message. Counts its calls. */
  final class Annotator(@volatile var label: String) extends ScriptedAnnotator {
    val calls=new AtomicInteger(0)
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[Decision] = IO {
      calls.incrementAndGet()
      val first=window.fragments.head.messageId
      Decision(Vector(if(first.startsWith("fill")) Part.context(Point(0,0),window.terminal) else Part(Point(0,0),window.terminal,false,s"$label $first",List(label))))
    }
  }
  /** The same vector for the same text; counts its calls; `failing` fails the next call, `failAfter(n)` the call after
    * the next `n`. */
  final class Vectors extends Embedder {
    val calls=new AtomicInteger(0)
    @volatile var failing=false
    private val left=new AtomicInteger(-1)
    def failAfter(accepted: Int): Unit = left.set(accepted)
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
      if(failing || left.getAndDecrement()==0) { failing=false; throw DomainError("model-timeout","synthetic embedding deadline") }
      calls.incrementAndGet()
      text.map { value => val h=Wire.hash(value); List(1.0,Integer.parseInt(h.take(4),16)/65536.0,Integer.parseInt(h.slice(4,8),16)/65536.0) }
    }
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker queried embedding"))
  }
  /** Model calls made by `body`: (annotation, embedding). */
  def calls(annotator: Annotator,vectors: Vectors)(body: => Unit): (Int,Int) = {
    annotator.calls.set(0); vectors.calls.set(0); body; (annotator.calls.get,vectors.calls.get)
  }
}
/** Window reuse for append-only growth, I2 (ingest-limits spec §5.4, migration 027), on both stores: what
  * IndexCheckpoints.windowWork states. A run's window whose input (source and carry) an earlier run of the source
  * accepted takes that decision by a reference to the exact checkpoint instead of an annotation call; the publication
  * and a resumed run read the reference. A run takes no embedding part of another run: it embeds every piece it
  * publishes, and a reference of its run names a decision. By what the models are asked, what a reader reads
  * (PublicationFixtures.content) and the references of a job's run (ContractStore.references). Full publications: an
  * incremental one reads no window before its parent's cut (PublicationContract has those). */
abstract class WindowReuseContract(adapter: StoreAdapter) extends munit.FunSuite {
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  import WindowReuseFixtures.*
  override val munitTimeout=adapter.caseBound(2.minutes)
  private def withStore(run: (ContractStore,SessionArchive,Config) => Unit): Unit = {
    val base=Fixtures.config()
    adapter.store(base.copy(indexing=base.indexing.copy(incrementalPublication=false)))(store => run(store,store.archive,store.config))
  }
  private def lane(archive: SessionArchive,config: Config,annotator: Annotator,vectors: Vectors): Worker = ModelFixtures.worker(archive,annotator,vectors,config,new WorkerLog().logger)
  private def appended(store: ContractStore,id: UUID,values: List[Message],revision: Int): IngestReceipt =
    store.archive.ingest("a",request(values,Some(store.headSnapshot("a",id).source),revision))
  private def view(store: ContractStore,id: UUID): ContentView = store.archive.session("a",id).view
  private def read(store: ContractStore,id: UUID): PublicationFixtures.Content = PublicationFixtures.content(store,"a",id,view(store,id))
  /** The references of a run that took the decisions of these windows from the checkpoint of that job at the same window. */
  private def taken(decisions: Seq[(Int,UUID)]): Map[(IndexingStage,Int,Int),(UUID,Int,Int)] =
    decisions.map((window,job) => (IndexingStage.Annotation,window,0) -> (job,window,0)).toMap

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("an append asks the annotation model only for the windows from the previous revision's last one on and takes the earlier windows' decisions by reference to the first run's checkpoints at the same coordinates, and embeds every piece itself; it reads as a fresh run's publication; a retry of the Complete job republishes with every decision by reference, no annotation call, every piece embedded again, as a new generation that reads the same") { withStore { (store,archive,config) =>
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val worker=lane(archive,config,annotator,vectors)
    // Revision 1: windows of 64, 64, 64 and 10 messages (13 embedding parts of at most 16 pieces).
    val first=archive.ingest("a",request(messages(0,202)))
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(4,13))
    // Revision 2 appends 70: windows 0-2 are revision 1's; window 3 (now 64 messages) and window 4 (16) are new. Its
    // run takes three decisions and embeds all of its 17 parts.
    val second=appended(store,first.sessionId,messages(0,272),1)
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(2,17))
    assertEquals(store.references(second.jobId),taken((0 until 3).map(window => (window,first.jobId))))
    val reused=view(store,first.sessionId); val content=read(store,first.sessionId)
    val fresh=archive.ingest("a",request(messages(0,272)))
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(5,17))
    assertEquals(content,read(store,fresh.sessionId))
    // A new run of the same revision: every decision by reference, to the checkpoint that holds it (the first job's
    // for windows 0-2, the job's own earlier run's for windows 3 and 4), and every piece embedded again; a new generation.
    store.retry(second.jobId)
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(0,17))
    assertEquals(store.job(second.jobId).state,JobState.Complete)
    assertEquals(store.references(second.jobId),taken((0 until 3).map(window => (window,first.jobId))++List((3,second.jobId),(4,second.jobId))))
    assert(view(store,first.sessionId)!=reused)
    assertEquals(read(store,first.sessionId),content)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts,StorePart.OwnerRebuild)("a confirmed rebuild's run takes no other run's work: it asks the models for every window, also across its own resume; a retry of its Complete job asks the annotation model for none and embeds every piece again") { withStore { (store,archive,config) =>
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val worker=lane(archive,config,annotator,vectors)
    val receipt=archive.ingest("a",request(messages(0,202)))
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(4,13))
    assertEquals(store.rebuild("a").targetProfile,config.profile)
    // The rebuild's run stops at its first embedding part and resumes from its own window 0.
    vectors.failing=true
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(1,0))
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(3,13))
    assertEquals((store.job(receipt.jobId).state,store.references(receipt.jobId)),(JobState.Complete,Map.empty))
    store.retry(receipt.jobId)
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(0,13))
    assertEquals((store.job(receipt.jobId).state,store.references(receipt.jobId)),(JobState.Complete,taken((0 until 4).map(window => (window,receipt.jobId)))))
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("a replacement reuses each decision whose source and positions are unchanged, from the older run's checkpoint at another window, and none where positions moved; it embeds its pieces itself") { withStore { (store,archive,config) =>
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val worker=lane(archive,config,annotator,vectors)
    val tail=messages(2,101)
    // Revision 1: two filler windows (Context), then windows from position 2 and 66.
    val fill1=filler("fill1",List(filler("fill0",Nil,message("fill1",1,"x"))),tail.head)
    val fill0=filler("fill0",Nil,fill1)
    val first=archive.ingest("a",request(fill0::fill1::tail))
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync()))._1,4)
    // Revision 2 replaces the fillers by one filler window of two messages: the windows from position 2 are revision 1's
    // windows 2 and 3, now windows 1 and 2, with the same carry. Their 99 pieces are embedded again, in 7 parts.
    val short=message("fill-short",0,"short")
    val replaced=appended(store,first.sessionId,short::filler("fill-long",List(short),tail.head)::tail,1)
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(1,7))
    assertEquals(store.references(replaced.jobId),Map((IndexingStage.Annotation,1,0)->(first.jobId,2,0),(IndexingStage.Annotation,2,0)->(first.jobId,3,0)))
    val published=read(store,first.sessionId)
    assertEquals((published.passages.map(_.summary),published.spans.map(_.head.messagePosition)),(List("goal s2","goal s66"),List(2,66)))
    // Revision 3 inserts a message in front: every position moved, every window is annotated.
    val moved=(message("fill-new",0,"new")::short::filler("fill-long",List(short),tail.head)::tail).zipWithIndex.map((m,i) => m.copy(recordIndex=i))
    var third=Option.empty[IngestReceipt]
    val (annotated,_)=calls(annotator,vectors) { third=Some(appended(store,first.sessionId,moved,2)); assert(worker.once.unsafeRunSync()) }
    assertEquals((store.job(third.get.jobId).state,annotated,store.references(third.get.jobId).count(_._1._1==IndexingStage.Annotation)),(JobState.Complete,PublicationFixtures.windows(moved),0))
  }}

  for(published <- List(true,false))
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts,StorePart.OwnerRebuild)(s"two runs hold different outputs for one window input: ${if(published) "the published generation's is taken first, before a newer revision's" else "where neither run published, the newest revision's is taken"}") { withStore { (store,archive,config) =>
    val (annotator,vectors)=(new Annotator("first"),new Vectors)
    val worker=lane(archive,config,annotator,vectors)
    // Revision 1 (windows of 64 and 6 messages): its run accepts window 0 as "first", and publishes or fails at its first
    // embedding part.
    val first=archive.ingest("a",request(messages(0,70)))
    vectors.failing= !published
    assert(worker.once.unsafeRunSync())
    assertEquals(archive.session("a",first.sessionId).indexedRevision,if(published) Some(1) else None)
    // Revision 2 is the head when the owner rebuilds: its job's run is the rebuild's, which takes no other run's work. It
    // accepts window 0 as "second" and fails at its first embedding part: nothing of it is published.
    val second=appended(store,first.sessionId,messages(0,80),1)
    store.rebuild("a")
    annotator.label="second"; vectors.failing=true
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync())),(1,0))
    assertEquals(store.job(second.jobId).state,JobState.Queued)
    // Revision 3's run finds both outputs for window 0's input and asks the model for window 1 alone.
    val third=appended(store,first.sessionId,messages(0,90),2)
    annotator.label="third"
    assertEquals(calls(annotator,vectors)(assert(worker.once.unsafeRunSync()))._1,1)
    assertEquals(store.job(third.jobId).state,JobState.Complete)
    assertEquals(store.references(third.jobId).get((IndexingStage.Annotation,0,0)),Some((if(published) first.jobId else second.jobId,0,0)))
    assertEquals(read(store,first.sessionId).passages.map(_.summary),List(if(published) "first s0" else "second s0","third s64"))
  }}

  on(StorePart.Content,StorePart.Jobs)("the first write of a checkpoint decides whether it can be reused: one first stored without a content hash is never taken by another run, whatever a later write of the same coordinates names; one first stored with it is") { withStore { (store,archive,config) =>
    val first=archive.ingest("a",request(messages(0,3)))
    val claim=archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).get
    val value=Json.obj("accepted"->Json.fromString("work"))
    def key(of: Claim,window: Int): CheckpointKey = IndexCheckpoints.key(of,IndexingStage.Annotation,window,0,"window-reuse-contract",Json.fromInt(window))
    def content(window: Int): Option[String] = Some(IndexCheckpoints.hash(Json.arr(Json.fromString("one input"),Json.fromInt(window))))
    // Window 0: stored without a content hash, then written again with one. Window 1: stored with one.
    archive.checkpoint(claim,key(claim,0),value); archive.checkpoint(claim,key(claim,0).copy(contentHash=content(0)),value)
    archive.checkpoint(claim,key(claim,1).copy(contentHash=content(1)),value)
    // The next revision's job is another run of the source, claimed once the first job's lease has ended.
    store.advance(301.seconds)
    val second=appended(store,first.sessionId,messages(0,4),1)
    val next=archive.claim(Set(config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(next.jobId,second.jobId)
    assertEquals(archive.windowWork(next,key(next,0).copy(contentHash=content(0))),None)
    assertEquals(archive.windowWork(next,key(next,1).copy(contentHash=content(1))),Some(WindowWork.Reused(value)))
    assertEquals(store.references(next.jobId),Map((IndexingStage.Annotation,1,0)->(first.jobId,1,0)))
  }}
}
final class WindowReuseDummyTest extends WindowReuseContract(MemoryAdapter)
/** The contract on PostgreSQL, and the cases only PostgreSQL has. The first three state what the contract's three state
  * and are kept whole for what they read by SQL beside it: the rows of the generations (vectors, documents, Context
  * spans, tags), the runs the references name, a job's stored window count and the rows a purge removes; the second
  * also applies the rebuild as the dashboard does (Auth.mutate), which no port of a contract store does. The fourth and
  * fifth arrange two competing outputs for one input by SQL (content hashes hidden and restored, the published pointer
  * moved back), which no port does; the sixth runs the down-script of 027 through psql, on a database that this release
  * has served: the embedding parts of ended runs removed, and one left that a reference of the release before names. */
final class WindowReuseTest extends WindowReuseContract(PostgresAdapter) {
  import WindowReuseFixtures.*
  private def database(f: (Config,Database,PostgresArchive) => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    // Window reuse of full publications (an incremental one reads no window before its parent's cut).
    val base=Fixtures.config(); val config=base.copy(indexing=base.indexing.copy(incrementalPublication=false))
    val db=new Database(config,IndexProfileCatalog.current(config)); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_epochs,ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    try f(config,db,new PostgresArchive(db,config)) finally db.close()
  }
  private def next(archive: PostgresArchive,id: UUID,values: List[Message],revision: Int): IngestReceipt =
    archive.ingest("a",request(values,Some(archive.headSnapshot("a",id).source),revision))
  private def worker(archive: SessionArchive,config: Config,annotator: Annotator,vectors: Vectors): Worker = ModelFixtures.worker(archive,annotator,vectors,config,logstage.IzLogger())
  /** A generation's rows without the ids its run names (chunks, passages) and its session. */
  private def content(db: Database,generation: UUID): Map[String,List[String]] = db.transaction { c => Map(
    "chunks"->"SELECT concat_ws('|',(value-'id'-'sessionId')::text,document::text,embedding::text,ordinal) FROM ch_chunks WHERE generation=? ORDER BY ordinal",
    "passages"->"SELECT concat_ws('|',ordinal,initial_summary,(value-'id')::text,span_count) FROM ch_problem_passages WHERE generation=? ORDER BY ordinal",
    "spans"->"SELECT concat_ws('|',p.ordinal,s.ordinal,s.message_id,s.message_position,s.start_byte,s.end_byte) FROM ch_problem_spans s JOIN ch_problem_passages p ON p.generation=s.generation AND p.id=s.passage_id WHERE s.generation=? ORDER BY p.ordinal,s.ordinal",
    "context"->"SELECT concat_ws('|',ordinal,message_id,message_position,start_byte,end_byte) FROM ch_context_spans WHERE generation=? ORDER BY ordinal",
    "tags"->"SELECT tag FROM ch_generation_tags WHERE generation=? ORDER BY tag"
  ).map((table,sql) => table->Sql.rows(c,sql,generation)(_.getString(1))) }
  private def published(archive: PostgresArchive,id: UUID): UUID = archive.session("a",id).view.generationId.getOrElse(fail("not published"))
  private def job(db: Database,id: UUID,revision: Int): (UUID,UUID,String) =
    db.transaction(c => Sql.one(c,"SELECT id,run_id,state FROM ch_jobs WHERE session_id=? AND revision=?",id,revision)(r => (r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]),r.getString(3)))).get
  /** A run's references: (stage, window, part) -> (source job, source run, source window, source part). */
  private def references(db: Database,jobId: UUID,runId: UUID): Map[(String,Int,Int),(UUID,UUID,Int,Int)] = db.transaction(c => Sql.rows(c,
    "SELECT stage,window_ordinal,part,source_job,source_run,source_window,source_part FROM ch_index_checkpoint_refs WHERE job_id=? AND run_id=?",jobId,runId)(r =>
    (r.getString(1),r.getInt(2),r.getInt(3))->(r.getObject(4,classOf[UUID]),r.getObject(5,classOf[UUID]),r.getInt(6),r.getInt(7)))).toMap
  private def summaries(db: Database,generation: UUID): List[String] =
    db.transaction(c => Sql.rows(c,"SELECT value->>'summary' FROM ch_problem_passages WHERE generation=? ORDER BY ordinal",generation)(_.getString(1)))

  test("an append re-annotates only the windows from the previous revision's last one on, embeds every piece and publishes what a fresh run does; RetryJob of the Complete job republishes with every decision reused, no annotation call, every piece embedded again; purge removes every job, checkpoint and reference") { database { (config,db,archive) =>
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val lane=worker(archive,config,annotator,vectors)
    // Revision 1: windows of 64, 64, 64 and 10 messages (13 embedding parts of at most 16 pieces).
    val first=archive.ingest("a",request(messages(0,202)))
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(4,13))
    // Revision 2 appends 70: windows 0-2 are revision 1's; window 3 (now 64 messages) and window 4 (16) are new.
    next(archive,first.sessionId,messages(0,272),1)
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(2,17))
    val appended=job(db,first.sessionId,2)
    val firstJob=job(db,first.sessionId,1)
    assertEquals(references(db,appended._1,appended._2).toList.map { case ((stage,window,part),(source,run,sourceWindow,sourcePart)) => (stage,window,part,source,run,sourceWindow,sourcePart) }.sortBy(_._2),
      (0 until 3).toList.map(w => ("Annotation",w,0,firstJob._1,firstJob._2,w,0)))
    val reused=published(archive,first.sessionId)
    // Read while search serves it: once the retry's generation replaces it, its retirement takes its chunks' vectors.
    val reusedContent=content(db,reused)
    val fresh=archive.ingest("a",request(messages(0,272)))
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(5,17))
    assertEquals(reusedContent,content(db,published(archive,fresh.sessionId)))
    // A new run of the same revision: every decision by reference to the run that accepted it, every piece embedded
    // A new run of the same revision: every decision and part by reference to the previous run, a new generation.
    archive.retry("a",appended._1)
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(0,17))
    val retried=job(db,first.sessionId,2)
    assertEquals((retried._3,references(db,retried._1,retried._2).keySet),("Complete",(0 until 5).map(w => ("Annotation",w,0)).toSet))
    assert(published(archive,first.sessionId)!=reused)
    assertEquals(content(db,published(archive,first.sessionId)),reusedContent)
    val jobs=List(firstJob._1,appended._1)
    def remaining: List[Int] = db.transaction(c => List("ch_jobs WHERE id","ch_index_checkpoints WHERE job_id","ch_index_checkpoint_refs WHERE job_id","ch_index_checkpoint_refs WHERE source_job").map(where =>
      Sql.one(c,s"SELECT count(*) FROM $where IN(?,?)",jobs.head,jobs(1))(_.getInt(1)).get))
    assert(remaining.forall(_>0),remaining)
    val auth=new Auth(db,config)
    auth.mutate(auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2),ClientEnvelope(UUID.randomUUID(),Operation.Purge(first.sessionId)))
    assertEquals(remaining,List(0,0,0,0))
  }}

  test("a confirmed rebuild into the same profile calls the models for every window, also across its own resume; a retry of its Complete job calls no annotation model and embeds every piece again") { database { (config,db,archive) =>
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val lane=worker(archive,config,annotator,vectors)
    val receipt=archive.ingest("a",request(messages(0,202)))
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(4,13))
    val auth=new Auth(db,config); val owner=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
    val plan=auth.previewOwnerReindex(owner)
    assertEquals(plan.targetProfile,config.profile)
    auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.ApplyOwnerReindex(plan.targetProfile,plan.selectionHash,true)))
    // The rebuild's run stops at its first embedding part and resumes from its own window 0.
    vectors.failing=true
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(1,0))
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(3,13))
    val (rebuilt,run,state)=job(db,receipt.sessionId,1)
    assertEquals((state,references(db,rebuilt,run)),("Complete",Map.empty))
    archive.retry("a",rebuilt)
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(0,13))
    val retried=job(db,receipt.sessionId,1)
    assertEquals((retried._3,references(db,retried._1,retried._2).keySet),("Complete",(0 until 4).map(w => ("Annotation",w,0)).toSet))
  }}

  test("a replacement into a new epoch reuses each decision whose source and positions are unchanged, from its full source key at another window ordinal of the older run, and none where positions moved; it embeds its pieces itself") { database { (config,db,archive) =>
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val lane=worker(archive,config,annotator,vectors)
    val tail=messages(2,101)
    // Revision 1: two filler windows (Context), then windows from position 2 and 66.
    val fill1=filler("fill1",List(filler("fill0",Nil,message("fill1",1,"x"))),tail.head)
    val fill0=filler("fill0",Nil,fill1)
    val first=archive.ingest("a",request(fill0::fill1::tail))
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync()))._1,4)
    // Revision 2 replaces the fillers by one filler window of two messages: the windows from position 2 are revision 1's
    // windows 2 and 3, now windows 1 and 2, with the same carry.
    val short=message("fill-short",0,"short")
    next(archive,first.sessionId,short::filler("fill-long",List(short),tail.head)::tail,1)
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(1,7))
    val (firstJob,firstRun,_)=job(db,first.sessionId,1); val (replaced,run,_)=job(db,first.sessionId,2)
    assertEquals(references(db,replaced,run),Map(("Annotation",1,0)->(firstJob,firstRun,2,0),("Annotation",2,0)->(firstJob,firstRun,3,0)))
    val generation=published(archive,first.sessionId)
    assertEquals(summaries(db,generation),List("goal s2","goal s66"))
    assertEquals(db.transaction(c => Sql.rows(c,"SELECT message_position FROM ch_problem_spans WHERE generation=? AND ordinal=0 ORDER BY message_position",generation)(_.getInt(1))),List(2,66))
    // Revision 3 inserts a message in front: every position moved, every window is annotated.
    val moved=(message("fill-new",0,"new")::short::filler("fill-long",List(short),tail.head)::tail).zipWithIndex.map((m,i) => m.copy(recordIndex=i))
    val (annotated,_)=calls(annotator,vectors) { next(archive,first.sessionId,moved,2); assert(lane.once.unsafeRunSync()) }
    val (third,thirdRun,state)=job(db,first.sessionId,3)
    assertEquals((state,annotated,references(db,third,thirdRun).count(_._1._1=="Annotation")),("Complete",db.transaction(c => Sql.one(c,"SELECT total_windows FROM ch_jobs WHERE id=?",third)(_.getInt(1)).get),0))
  }}

  test("two earlier runs hold different outputs for one window input: the published generation's run is taken first; run 3 reuses one, crashes, resumes and publishes exactly the referenced output") { database { (config,db,archive) =>
    val (annotator,vectors)=(new Annotator("first"),new Vectors)
    val lane=worker(archive,config,annotator,vectors)
    val receipt=archive.ingest("a",request(messages(0,138)))
    assert(lane.once.unsafeRunSync())
    val (jobId,run1,_)=job(db,receipt.sessionId,1); val generation1=published(archive,receipt.sessionId)
    // Run 2 of the same revision annotates again (run 1's work hidden from it, as an earlier release's), with another output.
    db.transaction(c => Sql.exec(c,"UPDATE ch_index_checkpoints SET content_hash='hidden:'||content_hash WHERE run_id=?",run1))
    archive.retry("a",jobId); annotator.label="second"
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync()))._1,3)
    db.transaction(c => Sql.exec(c,"UPDATE ch_index_checkpoints SET content_hash=substr(content_hash,8) WHERE run_id=?",run1))
    val run2=job(db,receipt.sessionId,1)._2; val generation2=published(archive,receipt.sessionId)
    // Window 0's input (no carry) has both outputs; the lookup takes the published generation's run.
    val content=db.transaction(c => Sql.one(c,"SELECT content_hash FROM ch_index_checkpoints WHERE run_id=? AND stage='Annotation' AND window_ordinal=0",run1)(_.getString(1)).get)
    def taken(generation: UUID): UUID = db.transaction { c =>
      Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",generation,receipt.sessionId)
      IndexCheckpoints.reusable(c,receipt.sessionId,config.profile,(UUID.randomUUID(),UUID.randomUUID()),IndexingStage.Annotation,content).get.run
    }
    assertEquals((taken(generation1),taken(generation2)),(run1,run2))
    // Revision 2: the decisions of windows 0 and 1 reused from run 2; run 3 embeds their eight parts and stops at
    // window 2's embedding; then run 1's generation is published, so a lookup now would take run 1's output.
    next(archive,receipt.sessionId,messages(0,208),1)
    annotator.label="third"; vectors.failAfter(8)
    assert(lane.once.unsafeRunSync())
    val (job3,run3,state)=job(db,receipt.sessionId,2)
    assertEquals((state,references(db,job3,run3).filter(_._1._1=="Annotation").values.map(_._2).toList),("Queued",List(run2,run2)))
    db.transaction(c => Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",generation1,receipt.sessionId))
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync()))._1,1)
    assertEquals(summaries(db,published(archive,receipt.sessionId)),List("second s0","second s64","third s128","third s192"))
  }}

  test("the published run's references count as its accepted work: an earlier output it references is reused before a competing output of a newer revision's run, also across a resume") { database { (config,db,archive) =>
    val (annotator,vectors)=(new Annotator("first"),new Vectors)
    val lane=worker(archive,config,annotator,vectors)
    // Run 1 accepts output A; the append's run 2 references it for windows 0 and 1 and is published.
    val receipt=archive.ingest("a",request(messages(0,138)))
    assert(lane.once.unsafeRunSync())
    val run1=job(db,receipt.sessionId,1)._2
    next(archive,receipt.sessionId,messages(0,208),1)
    assert(lane.once.unsafeRunSync())
    val (job2,run2,_)=job(db,receipt.sessionId,2)
    assertEquals(references(db,job2,run2).filter(_._1._1=="Annotation").map((key,source) => key._2->source._2),Map(0->run1,1->run1))
    // Run 3 of the same revision (run 1's work hidden from it, as an earlier release's) accepts output B for window 0
    // and stops; its job ranks before run 1's by revision. Run 2 stays published.
    db.transaction(c => Sql.exec(c,"UPDATE ch_index_checkpoints SET content_hash='hidden:'||content_hash WHERE run_id=?",run1))
    archive.retry("a",job2); annotator.label="second"; vectors.failing=true
    assert(lane.once.unsafeRunSync())
    db.transaction(c => Sql.exec(c,"UPDATE ch_index_checkpoints SET content_hash=substr(content_hash,8) WHERE run_id=?",run1))
    assertEquals(summaries(db,published(archive,receipt.sessionId)),List("first s0","first s64","first s128","first s192"))
    // Revision 3: run 4 takes the published prefix (A, through run 2's references), embeds its twelve parts, stops at
    // the embedding of the first window it annotates, resumes and publishes it.
    next(archive,receipt.sessionId,messages(0,272),2)
    annotator.label="third"; vectors.failAfter(12)
    assert(lane.once.unsafeRunSync())
    val (job4,run4,state)=job(db,receipt.sessionId,3)
    assertEquals((state,references(db,job4,run4).filter(_._1._1=="Annotation").map((key,source) => key._2->source._2)),("Queued",Map(0->run1,1->run1,2->run2)))
    assert(lane.once.unsafeRunSync())
    assertEquals(summaries(db,published(archive,receipt.sessionId)),List("first s0","first s64","first s128","third s192","third s256"))
  }}

  test("down-027 copies the references of unfinished jobs into their own checkpoints and drops the references and content hashes, on a database that this release has served: the embedding parts of ended runs are gone, and the one that a reference of the release before names is there; such a run resumes from the copies") { database { (config,db,archive) =>
    val (annotator,vectors)=(new Annotator("goal"),new Vectors)
    val lane=worker(archive,config,annotator,vectors)
    // A Complete job with references to decisions.
    val complete=archive.ingest("a",request(messages(0,202)))
    assert(lane.once.unsafeRunSync()); next(archive,complete.sessionId,messages(0,272),1); assert(lane.once.unsafeRunSync())
    // A job that stopped after it took the decisions of windows 0-2 and embedded their twelve parts. Its source's first
    // run keeps its parts for now, as the release before this one left every run's.
    val stopped=archive.ingest("a",request(messages(0,202)))
    assert(worker(new EmbeddingPartFixtures.Unretired(archive),config,annotator,vectors).once.unsafeRunSync()); next(archive,stopped.sessionId,messages(0,272),1)
    vectors.failAfter(12); assert(lane.once.unsafeRunSync())
    val (earlier,_,_)=job(db,stopped.sessionId,1)
    val (jobId,runId,state)=job(db,stopped.sessionId,2)
    assertEquals((state,references(db,jobId,runId).keySet),("Queued",(0 until 3).map(w => ("Annotation",w,0)).toSet))
    def embedding(of: UUID): Int = db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=? AND stage='Embedding'",of)(_.getInt(1)).get)
    assertEquals((embedding(earlier),embedding(jobId)),(13,12))
    // One embedding part taken by reference, as the release before this one wrote it: the stopped run's part of window
    // 0, part 0, is a reference to the first run's.
    db.transaction { c =>
      assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
        SELECT k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.input_hash,o.job_id,o.run_id,o.stage,o.window_ordinal,o.part,o.output_hash
        FROM ch_index_checkpoints k JOIN ch_index_checkpoints o ON o.job_id=? AND o.stage=k.stage AND o.window_ordinal=k.window_ordinal AND o.part=k.part AND o.output_hash=k.output_hash
        WHERE k.job_id=? AND k.stage='Embedding' AND k.window_ordinal=0 AND k.part=0""",earlier,jobId),1)
      assertEquals(Sql.exec(c,"DELETE FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage='Embedding' AND window_ordinal=0 AND part=0",jobId,runId),1)
    }
    // This release's maintenance: the first run has ended, and of its parts the one that the stopped run names stays.
    new PostgresMaintenance(db.maintenance,logstage.IzLogger()).retire.unsafeRunSync()
    assertEquals((embedding(earlier),embedding(jobId),db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id WHERE j.state='Complete' AND k.stage='Embedding'")(_.getInt(1)).get)),(1,11,1))
    val accepted=db.transaction(c => Sql.rows(c,"""SELECT concat_ws('|',r.stage,r.window_ordinal,r.part,r.input_hash,k.output_hash,k.value) FROM ch_index_checkpoint_refs r
      JOIN ch_index_checkpoints k ON (k.job_id,k.run_id,k.stage,k.window_ordinal,k.part)=(r.source_job,r.source_run,r.source_stage,r.source_window,r.source_part) WHERE r.job_id=? ORDER BY 1""",jobId)(_.getString(1)))
    assertEquals(accepted.size,3+1)
    val name=config.jdbcUrl.drop(config.jdbcUrl.lastIndexOf('/')+1)
    def run(variables: (String,String)*): (Int,List[String]) = {
      val psql=java.nio.file.Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
      val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
      val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,"PGDATABASE"->name)
      val ran=CheckChild.run(List(psql,"-X","-q","-v","ON_ERROR_STOP=1")++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",java.nio.file.Path.of("scripts","down-027-window-reuse.sql").toString),sys.env,connection,CheckChild.limit)
      (ran.exit,ran.out.linesIterator.toList)
    }
    try {
      val (preflightExit,preflight)=run()
      assertEquals((preflightExit,preflight.last),(0,"DOWN027.result|preflight-complete"),preflight.mkString("\n"))
      val printed=preflight.map(_.split('|')).collect { case Array(key,value) => key->value }.toMap
      // The Complete job's three references to decisions, and the stopped job's three and its one to an embedding part.
      assertEquals(List("references","references.copied").map(key => printed(s"DOWN027.$key")),List((3+3+1).toString,(3+1).toString))
      val (refusedExit,refused)=run("mode"->"apply","apply_irreversible"->"yes","confirm_database"->name,"expect_plan"->"stale")
      assertEquals((refusedExit,refused.last),(3,"DOWN027.result|refused-unconfirmed"))
      val (appliedExit,applied)=run("mode"->"apply","apply_irreversible"->"yes","confirm_database"->name,"expect_plan"->printed("DOWN027.plan"))
      assertEquals((appliedExit,applied.last),(0,"DOWN027.result|applied"),applied.mkString("\n"))
      db.transaction { c =>
        assertEquals(Sql.one(c,"SELECT to_regclass('ch_index_checkpoint_refs') IS NULL AND to_regclass('ch_index_checkpoints_content') IS NULL AND NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_name='ch_index_checkpoints' AND column_name='content_hash')")(_.getBoolean(1)),Some(true))
        // The previous release reads a run's own checkpoints only: the stopped run's now hold what it referenced, every
        // reference the script found, beside the eleven parts it had embedded itself.
        assertEquals(Sql.rows(c,"SELECT concat_ws('|',stage,window_ordinal,part,input_hash,output_hash,value) FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND (stage='Annotation' AND window_ordinal<3 OR stage='Embedding' AND window_ordinal=0 AND part=0) ORDER BY 1",jobId,runId)(_.getString(1)),accepted)
        assertEquals(Sql.one(c,"SELECT count(*) FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage='Embedding'",jobId,runId)(_.getInt(1)),Some(12))
      }
    } finally db.initialize()
    assertEquals(calls(annotator,vectors)(assert(lane.once.unsafeRunSync())),(1,5))
    assertEquals(job(db,stopped.sessionId,2)._3,"Complete")
    assertEquals(content(db,published(archive,stopped.sessionId)),content(db,published(archive,complete.sessionId)))
  }}

  // The rollback's claim (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R31), at the port:
  // where one embedding space is registered, the read of a window's decision takes and records what the release
  // before that unit selects on the same rows. That release's lookup and its check of a reference are kept here as
  // they were (IndexCheckpoints.reusable and IndexCheckpoints.referenced at 823ba911f), and evaluated by the case.
  private val releaseLookup="""WITH published AS (SELECT p.id,p.lineage,p.lineage_version,root.run_id AS root_run FROM ch_sources s JOIN ch_generations p ON p.id=s.published
        JOIN ch_generations root ON root.id=CASE WHEN p.lineage_version IS NULL THEN p.id ELSE p.lineage END WHERE s.id=?)
      SELECT k.job_id,k.run_id,k.window_ordinal,k.part,k.output_hash,k.value FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id
      WHERE k.content_hash=? AND k.stage=? AND j.session_id=? AND j.profile=? AND (k.job_id,k.run_id)<>(?,?)
      ORDER BY (EXISTS(SELECT 1 FROM published p JOIN ch_generations g ON g.run_id=k.run_id AND (g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)))
        OR EXISTS(SELECT 1 FROM published p JOIN ch_index_checkpoint_refs r ON r.run_id=p.root_run AND r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
          AND r.source_window=k.window_ordinal AND r.source_part=k.part)) DESC,
        j.revision DESC,k.job_id,k.run_id,k.window_ordinal,k.part LIMIT 1"""
  private val releaseCheck="""SELECT r.input_hash=? AND coalesce(k.output_hash=r.output_hash AND k.content_hash=?,false) FROM ch_index_checkpoint_refs r
      LEFT JOIN ch_index_checkpoints k ON k.job_id=r.source_job AND k.run_id=r.source_run AND k.stage=r.source_stage AND k.window_ordinal=r.source_window AND k.part=r.source_part
      WHERE r.job_id=? AND r.run_id=? AND r.stage=? AND r.window_ordinal=? AND r.part=?"""
  for(second <- List(false,true))
  test(s"U7.R31: with one embedding space registered${if(second) ", and a second profile of the same policy and descriptor on it under which a job of the session holds a verified decision with a content hash" else ""}, a job of its publication's own profile takes and records, for a window that its publication holds as a decision with a content hash, as one without, by reference to a decision with a content hash and by reference to one without, the checkpoint that the lookup of the release before selects on the same rows, coordinate for coordinate, and nothing where that lookup selects none; every reference it records passes that release's check") { PostgresAdapter.database(Fixtures.config()) { s =>
    import PublishedDecisionCases.{Session,input,lease,plain,value}
    val session=new Session; val x=Vector.tabulate(4)(window => input(s"source $window","carry"))
    val beside="a-second-profile-of-the-space"
    // A job of the session whose run holds, for the input of window 1, a decision made as a job of the second profile
    // makes one: its input hash and its content hash hold that profile.
    val moved=session.next(s)
    val under=IndexCheckpoints.key(moved.runId,beside,moved.revisionBinding.id,moved.snapshot.digest,IndexingStage.Annotation,1,0,ProblemPassages.identity,x(1)).copy(contentHash=Some(IndexCheckpoints.content(beside,x(1))))
    s.archive.checkpoint(moved,under,value("of the second profile"))
    // The decisions that the published run names.
    val named=session.next(s)
    s.archive.checkpoint(named,IndexCheckpoints.annotation(named,2,x(2)),value("named, with a content hash"))
    s.archive.checkpoint(named,plain(named,3,x(3)),value("named, without a content hash"))
    // The published run: window 0 a decision with a content hash, window 1 one without, window 2 by the reference
    // that its lookup recorded, window 3 by a reference to a decision of its profile without a content hash, which
    // the schema permits and no writer makes.
    val q=session.next(s)
    s.archive.checkpoint(q,IndexCheckpoints.annotation(q,0,x(0)),value("own, with a content hash"))
    s.archive.checkpoint(q,plain(q,1,x(1)),value("own, without a content hash"))
    assertEquals(s.archive.windowWork(q,IndexCheckpoints.annotation(q,2,x(2))),Some(WindowWork.Reused(value("named, with a content hash"))))
    s.db.transaction(c => assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT ?,?,'Annotation',3,0,?,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.output_hash FROM ch_index_checkpoints k WHERE k.job_id=? AND k.run_id=? AND k.stage='Annotation' AND k.window_ordinal=3 AND k.part=0""",
      q.jobId,q.runId,IndexCheckpoints.annotation(q,3,x(3)).inputHash,named.jobId,named.runId),1))
    s.storePublication(q,Nil)
    val later=session.next(s)
    if(second) s.db.transaction { c =>
      assertEquals(Sql.exec(c,"INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) SELECT ?,embedding_space,policy,descriptor FROM ch_index_profiles WHERE profile=?",beside,later.profile),1)
      assertEquals(Sql.exec(c,"UPDATE ch_jobs SET profile=? WHERE id=?",beside,moved.jobId),1)
      assert(PublishedDecisions.verified(PublishedDecisions.asking(c),later.sessionId,later.profile,PublishedDecisions.noCandidates,PublishedDecisions.Stored(moved.jobId,moved.runId,1,under.inputHash),x(1)))
    }
    assert(!s.db.transaction(PublishedDecisions.secondSpace(_,later.profile)))
    val keys=x.indices.map(window => IndexCheckpoints.annotation(later,window,x(window))).toList
    def selected(key: CheckpointKey): Option[(UUID,UUID,Int,Int)] = s.db.transaction(c => Sql.one(c,releaseLookup,session.id,key.contentHash.get,key.stage.toString,session.id,later.profile,later.jobId,later.runId)(r =>
      (r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]),r.getInt(3),r.getInt(4))))
    val lookups=keys.map(selected)
    assertEquals(lookups,List(Some((q.jobId,q.runId,0,0)),None,Some((named.jobId,named.runId,2,0)),None))
    assertEquals(keys.map(s.archive.windowDecision(later,_,true)),List(WindowDecision.Reused(value("own, with a content hash")),WindowDecision.Undecided,WindowDecision.Reused(value("named, with a content hash")),WindowDecision.Undecided))
    assertEquals(references(s.db,later.jobId,later.runId),keys.zip(lookups).collect { case (key,Some(found)) => ("Annotation",key.window,0)->found }.toMap)
    assertEquals(keys.map(selected),lookups,"the lookup of the release before selects the same once the references are recorded")
    def passes(of: Claim,window: Int): Option[Boolean] = { val key=IndexCheckpoints.annotation(of,window,x(window)); s.db.transaction(c => Sql.one(c,releaseCheck,key.inputHash,key.contentHash.get,of.jobId,of.runId,"Annotation",window,0)(_.getBoolean(1))) }
    assertEquals(x.indices.map(passes(later,_)).toList,List(Some(true),None,Some(true),None))
    assertEquals(List(passes(q,2),passes(q,3)),List(Some(true),Some(false)),"the published run's own reference passes, and the one that the fixture wrote does not")
    assertEquals(List(0,2).map(window => s.archive.checkpoint(later,keys(window))),List("own, with a content hash","named, with a content hash").map(label => Some(value(label))))
  }}

  for(second <- List(false,true))
  test(s"U7.R31, at the worker: with one embedding space registered${if(second) ", and a second profile of the same policy and descriptor on it under which a job of the session holds a verified decision with a content hash" else ""}, a job of its publication's own profile takes by reference, for each window, the checkpoint that the lookup of the release before selects on the same rows, and where that lookup selects none the annotation model is asked and no reference is recorded; every reference of its run then passes the check of the release before") { PostgresAdapter.database(Fixtures.config()) { s =>
    import PublishedDecisionCases.{decisionOf,inputs,lease,plain}
    val values=messages(0,202)
    val windows=inputs(values,"goal"); val x=windows.map(_._2)
    def good(window: Int): Json = decisionOf(windows(window)._1,"goal")
    var head=Option.empty[IngestReceipt]
    /** The session's next revision, of the same content. */
    def revised(): IngestReceipt = {
      s.advance((lease+1).seconds)
      val receipt=head.fold(s.archive.ingest("a",request(values)))(earlier => s.archive.ingest("a",request(values,Some(s.headSnapshot("a",earlier.sessionId).source),earlier.revision)))
      head=Some(receipt); receipt
    }
    def next(): Claim = { revised(); ArchiveStateFixtures.claim(s,"a",lease) }
    val beside="a-second-profile-of-the-space"
    // A job of the session whose run holds, for the input of window 1, a decision made as a job of the second profile
    // makes one.
    val moved=next()
    val under=IndexCheckpoints.key(moved.runId,beside,moved.revisionBinding.id,moved.snapshot.digest,IndexingStage.Annotation,1,0,ProblemPassages.identity,x(1)).copy(contentHash=Some(IndexCheckpoints.content(beside,x(1))))
    s.archive.checkpoint(moved,under,decisionOf(windows(1)._1,"of the second profile"))
    // The decisions that the published run names.
    val named=next()
    s.archive.checkpoint(named,IndexCheckpoints.annotation(named,2,x(2)),good(2))
    s.archive.checkpoint(named,plain(named,3,x(3)),good(3))
    // The published run: window 0 a decision with a content hash, window 1 one without, window 2 by the reference
    // that its lookup recorded, window 3 by a reference to a decision of its profile without a content hash.
    val q=next()
    s.archive.checkpoint(q,IndexCheckpoints.annotation(q,0,x(0)),good(0))
    s.archive.checkpoint(q,plain(q,1,x(1)),good(1))
    assertEquals(s.archive.windowWork(q,IndexCheckpoints.annotation(q,2,x(2))),Some(WindowWork.Reused(good(2))))
    s.db.transaction(c => assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT ?,?,'Annotation',3,0,?,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.output_hash FROM ch_index_checkpoints k WHERE k.job_id=? AND k.run_id=? AND k.stage='Annotation' AND k.window_ordinal=3 AND k.part=0""",
      q.jobId,q.runId,IndexCheckpoints.annotation(q,3,x(3)).inputHash,named.jobId,named.runId),1))
    s.storePublication(q,Nil)
    // The next revision's job, which a worker runs.
    val later=revised()
    if(second) s.db.transaction { c =>
      assertEquals(Sql.exec(c,"INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) SELECT ?,embedding_space,policy,descriptor FROM ch_index_profiles WHERE profile=?",beside,s.config.profile),1)
      assertEquals(Sql.exec(c,"UPDATE ch_jobs SET profile=? WHERE id=?",beside,moved.jobId),1)
    }
    assert(!s.db.transaction(PublishedDecisions.secondSpace(_,s.config.profile)))
    val run=s.run(later.jobId)
    def selected(window: Int): Option[(UUID,UUID,Int,Int)] = s.db.transaction(c => Sql.one(c,releaseLookup,later.sessionId,IndexCheckpoints.content(s.config.profile,x(window)),"Annotation",later.sessionId,s.config.profile,later.jobId,run)(r =>
      (r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]),r.getInt(3),r.getInt(4))))
    val lookups=x.indices.toList.map(selected)
    assertEquals(lookups,List(Some((q.jobId,q.runId,0,0)),None,Some((named.jobId,named.runId,2,0)),None))
    val lane=new EmbeddingSpaceJobCases.Lane(s,"goal")
    assertEquals(lane.once()._1,List("s64","s192"),"the annotation model is asked exactly where the lookup of the release before selects none")
    assertEquals((s.job(later.jobId).state,s.run(later.jobId)),(JobState.Complete,run))
    assertEquals(references(s.db,later.jobId,run),x.indices.toList.zip(lookups).collect { case (window,Some(found)) => ("Annotation",window,0)->found }.toMap)
    val taken=lane.claim(later.jobId)
    if(second) assert(s.db.transaction(c => PublishedDecisions.verified(PublishedDecisions.asking(c),taken.sessionId,taken.profile,PublishedDecisions.noCandidates,PublishedDecisions.Stored(moved.jobId,moved.runId,1,under.inputHash),x(1))),"the decision under the second profile is one that the rule verifies, and it was not taken")
    def passes(window: Int): Option[Boolean] = { val key=IndexCheckpoints.annotation(taken,window,x(window)); s.db.transaction(c => Sql.one(c,releaseCheck,key.inputHash,key.contentHash.get,later.jobId,run,"Annotation",window,0)(_.getBoolean(1))) }
    assertEquals(x.indices.toList.map(passes),List(Some(true),None,Some(true),None))
    assertEquals(EmbeddingSpaceJobCases.summaries(s,"a",later.sessionId),List("goal s0","goal s64","goal s128","goal s192"))
  }}
}
final class WindowReuseClickHouseTest extends WindowReuseContract(chronicle.storage.clickhouse.ClickHouseAdapter)
