package chronicle

import chronicle.api.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import scala.collection.mutable
import scala.concurrent.duration.*

/** What a suite of [[SessionReads]] arranges and reads, the same for every store. */
private[chronicle] trait SessionReadsFixtures { self: munit.FunSuite =>
  protected def adapter: StoreAdapter
  def withStore(f: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(f)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  protected def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** A refusal as the reader is answered: its code and its text. */
  protected def refused(read: => Any): (String,String) = { val error=intercept[DomainError](read); (error.code,error.detail) }
  protected val noSession=("not-found","session not found")
  protected val noView=("not-found","content view not found")
  /** A source whose messages m0, m1, ... carry `texts`. */
  protected def request(texts: List[String]): IngestRequest =
    Fixtures.snapshot().copy(messages=texts.zipWithIndex.map((text,i) => Message(s"m$i",None,if(i%2==0) "user" else "assistant",text,None,2)))
  /** The next revision of `previous`'s source, with `change` applied to it. */
  protected def revised(previous: IngestRequest,head: Int)(change: IngestRequest => IngestRequest): IngestRequest =
    change(previous).copy(requestId=UUID.randomUUID(),expectedRevision=head)
  protected def claim(s: ContractStore): Claim = s.archive.claim(Set(s.config.profile),ClaimScope.AllOwners,300).get
  /** Publishes the claimed revision with one chunk for every fragment of its messages and answers the session's view. */
  protected def publish(s: ContractStore,claimed: Claim): ContentView = {
    assert(s.archive.publish(claimed,Fragments.split(claimed.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=claimed.sessionId),List(1.0,0.0,0.0)))))
    s.archive.session(claimed.owner,claimed.sessionId).view
  }
  protected def job(s: ContractStore,reader: String,id: UUID): JobInfo = s.reader.statuses(reader,0,100).jobs.find(_.id==id).get
  protected def verdict(s: ContractStore,id: UUID): (JobState,Option[String]) = { val found=job(s,"a",id); (found.state,found.error) }
  protected def counters(s: ContractStore,id: UUID): (Int,Option[Int]) = { val found=job(s,"a",id); (found.completedWindows,found.totalWindows) }
  /** A budget that admits everything and keeps what it was charged, in order. */
  protected final class Charged {
    private val charges=mutable.ListBuffer.empty[Long]
    val budget: ReadBudget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charges+=bytes; () } })
    def taken: List[Long] = charges.toList
  }
  protected def limited(bytes: Long): ReadBudget = ReadBudget.admitted(ReadAdmission.limited(bytes).unsafeRunSync())
  private def number(value: Option[Int]): Json = value.fold(Json.Null)(Json.fromInt)
  private def text(value: Option[String]): Json = value.fold(Json.Null)(Json.fromString)
  // What the port says each read charges: a derived value by JsonUtf8Size, a selected row by ReadBudget.bytes.
  /** The session's view: the head revision and the published view. */
  protected def viewCharge(head: Int,published: Option[ContentView]): Long =
    JsonUtf8Size(Json.obj("revision"->Json.fromInt(head),"published"->text(published.flatMap(_.generationId).map(_.toString)),"indexed"->number(published.map(_.revision))))
  protected def countCharge(name: String,value: Int): Long = JsonUtf8Size(Json.obj(name->Json.fromInt(value)))
  protected def messageRow(message: Message): Long = ReadBudget.bytes(Json.obj("value"->Wire.encode(Message.codecJson,message)))
  protected def chunkRow(chunk: Chunk): Long = ReadBudget.bytes(Json.obj("value"->Wire.encode(Chunk.codecJson,chunk)))
  protected def descriptionRow(info: SessionInfo): Long = ReadBudget.bytes(Json.obj("owner"->Json.fromString(info.ownerId),"revision"->Json.fromInt(info.revision),"indexed"->number(info.indexedRevision),
    "metadata"->Wire.encode(Metadata.codecJson,info.metadata),"source"->Wire.encode(SourceIdentity.codecJson,info.source),"completion"->Json.fromString(info.completion.toString),"redacted"->Json.fromBoolean(info.redacted)))
  protected def jobRow(job: JobInfo): Long = ReadBudget.bytes(Json.obj("id"->Json.fromString(job.id.toString),"session_id"->Json.fromString(job.sessionId.toString),"revision"->Json.fromInt(job.revision),
    "state"->Json.fromString(job.state.toString),"attempts"->Json.fromInt(job.attempts),"error"->text(job.error),"failure_stage"->text(job.failureStage.map(_.toString)),
    "completed_windows"->Json.fromInt(job.completedWindows),"total_windows"->number(job.totalWindows)))
}

/** What [[SessionReads]] answers, stated once for every store: the port's guarantees (visibility, views, budget, pages)
  * and what its reads show of a session and of its jobs after the archive's writes. The cases that came from the
  * PostgreSQL-only suites keep their titles. */
abstract class SessionReadsContract(protected val adapter: StoreAdapter) extends munit.FunSuite with SessionReadsFixtures {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A session of owner a with three messages, published, and its view. */
  private def published(s: ContractStore): (UUID,ContentView,IngestRequest) = {
    val original=request(List("first source text","second source text","third source text")); val id=s.archive.ingest("a",original).sessionId
    (id,publish(s,claim(s)),original)
  }
  /** Every read of one session, by its name: for a reader, of an id, under a budget where the read takes one. `view` is
    * a published view of the session the cases read, whose first passage the passage read takes. */
  private def reads(s: ContractStore,owner: String,session: UUID,view: ContentView): List[(String,(String,UUID,ReadBudget) => Any)] = {
    val passage=s.reader.passages(owner,session,0,1,Some(view)).passages.head.id
    List(
      ("session",(reader,id,_) => s.reader.session(reader,id)),
      ("readSession",(reader,id,budget) => s.reader.readSession(reader,id,None,budget)),
      ("readSession of a view",(reader,id,budget) => s.reader.readSession(reader,id,Some(view),budget)),
      ("messages",(reader,id,budget) => s.reader.messages(reader,id,0,100,None,budget)),
      ("messages of a view",(reader,id,budget) => s.reader.messages(reader,id,0,100,Some(view),budget)),
      ("pageChunks",(reader,id,budget) => s.reader.pageChunks(reader,id,0,100,None,budget)),
      ("pageChunks of a view",(reader,id,budget) => s.reader.pageChunks(reader,id,0,100,Some(view),budget)),
      ("locateMessage",(reader,id,_) => s.reader.locateMessage(reader,id,view,"m1")),
      ("passages",(reader,id,_) => s.reader.passages(reader,id,0,100,Some(view))),
      ("passageSpans",(reader,id,_) => s.reader.passageSpans(reader,id,passage,0,100,Some(view))),
      ("searchSessionMessages",(reader,id,budget) => s.reader.searchSessionMessages(reader,id,view,"source",None,10,budget)),
      ("readMessageContext",(reader,id,budget) => s.reader.readMessageContext(reader,id,view,Span("m1",0,6),8,8,budget)))
  }

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Find,StorePart.Context)("Blackbox Atomic/GoodCommunication: an id the reader may not read is answered as an id that names no session, by every read, and nothing is charged for it") { withStore { s =>
    val (id,view,_)=published(s); val missing=UUID.randomUUID()
    reads(s,"a",id,view).foreach { (name,read) =>
      read("a",id,ReadBudget.unrestricted)
      List("unrestricted"->(() => ReadBudget.unrestricted),"without a byte"->(() => limited(0))).foreach { (budgeted,budget) =>
        assertEquals(refused(read("c",id,budget())),noSession,s"$name $budgeted: an id of another owner")
        assertEquals(refused(read("a",missing,budget())),noSession,s"$name $budgeted: an id of no session")
        assertEquals(refused(read("unknown-user",id,budget())),noSession,s"$name $budgeted: a reader that is no user")
      }
      val charged=new Charged
      assertEquals(refused(read("c",id,charged.budget)),noSession,name); assertEquals(charged.taken,Nil,s"$name charged an unreadable id")
    }
    assertEquals(s.reader.statuses("c",0,100),StatusResult(Nil,0)); assertEquals(s.reader.statuses("unknown-user",0,100),StatusResult(Nil,0))
    // The reader's own budget, not the session's existence, is what a read of a readable session refuses first.
    assertEquals(refused(s.reader.readSession("a",id,None,limited(0)))._1,"read-budget")
  }}
  on(StorePart.Content)("Blackbox Atomic/GoodCommunication: while revisions and sessions arrive every answer is of one state: a description's view is of its head, a status page's count is the count of its jobs") { withStore { s =>
    val original=Fixtures.snapshot(); val id=s.archive.ingest("a",original).sessionId
    val writer=IO.blocking((1 to 30).foreach { head => s.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=head)); s.archive.ingest("a",Fixtures.snapshot()) })
    val reader=IO.blocking((1 to 100).foreach { _ =>
      // Nothing is published: the default view is the head revision, read in the same state as the head the description names.
      val read=s.reader.readSession("a",id,None)
      assertEquals(read.session.view,ContentView(read.session.revision,None),"the view and the description must come from one state")
      val page=s.reader.statuses("a",0,100)
      assertEquals(page.jobs.size,page.total,"the count and the page must come from one state")
    })
    IO.both(writer,reader).unsafeRunSync()
    assertEquals(s.reader.readSession("a",id,None).session.view,ContentView(31,None)); assertEquals(s.reader.statuses("a",0,100).total,61)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts,StorePart.Find,StorePart.Context)("Blackbox Atomic/GoodCommunication: sharing gives a reader every read of the owner's sessions and its revocation takes them all back; sharing is not transitive") { withStore { s =>
    val (id,view,_)=published(s)
    s.share("a","b"); s.share("b","c")
    val every=reads(s,"a",id,view)
    every.foreach { (name,read) => assertEquals(read("b",id,ReadBudget.unrestricted),read("a",id,ReadBudget.unrestricted),name) }
    assertEquals(s.reader.statuses("b",0,100),s.reader.statuses("a",0,100)); assertEquals(s.reader.statuses("b",0,100).total,1)
    every.foreach { (name,read) => assertEquals(refused(read("c",id,ReadBudget.unrestricted)),noSession,s"$name: c shares a group with b, not with a") }
    assertEquals(s.reader.statuses("c",0,100).total,0)
    s.revokeSharing("a","b")
    every.foreach { (name,read) => assertEquals(refused(read("b",id,ReadBudget.unrestricted)),noSession,name) }
    assertEquals(s.reader.statuses("b",0,100),StatusResult(Nil,0))
    assertEquals(s.reader.session("a",id).view,view)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts,StorePart.Find,StorePart.Context)("Blackbox Atomic/GoodCommunication: a disabled reader reads nothing, a disabled owner's sessions are read by nobody, and a purged source is no session") { withStore { s =>
    val (id,view,_)=published(s); val (other,otherView,_)=published(s)
    val every=reads(s,"a",id,view); val others=reads(s,"a",other,otherView)
    s.share("a","b"); s.reader.session("b",id)
    s.disable("b")
    every.foreach { (name,read) => assertEquals(refused(read("b",id,ReadBudget.unrestricted)),noSession,s"$name: a disabled reader") }
    assertEquals(s.reader.statuses("b",0,100),StatusResult(Nil,0)); assertEquals(s.reader.statuses("a",0,100).total,2)
    s.purge(other)
    others.foreach { (name,read) => assertEquals(refused(read("a",other,ReadBudget.unrestricted)),noSession,s"$name: a purged source") }
    every.foreach { (_,read) => read("a",id,ReadBudget.unrestricted) }
    assertEquals(s.reader.statuses("a",0,100).jobs.map(_.sessionId),List(id)); assertEquals(s.reader.statuses("a",0,100).total,1)
    s.disable("a")
    every.foreach { (name,read) => assertEquals(refused(read("a",id,ReadBudget.unrestricted)),noSession,s"$name: a disabled owner, who reads as a disabled reader") }
    assertEquals(s.reader.statuses("a",0,100),StatusResult(Nil,0))
  }}
  // From PostgresBehaviorTest: what the reads answer in its case of groups, with the sharing the store arranges.
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("BG-GoodCommunication: direct groups never confer transitive ACL; status honors removal") { withStore { s =>
    val out=s.archive.ingest("a",Fixtures.snapshot()); val claimed=claim(s)
    assert(s.archive.publish(claimed,List(IndexedChunk(Fragments.split(claimed.messages.decoded).head.copy(sessionId=out.sessionId,summary="synthetic archive"),List(1.0,0.0,0.0)))))
    s.share("a","b"); s.share("b","c")
    assertEquals(s.headSnapshot("b",out.sessionId).messages.head.id,"u")
    assertEquals(intercept[DomainError](s.headSnapshot("c",out.sessionId)).code,"not-found")
    assertEquals(s.reader.messages("b",out.sessionId,0,100,None).messages.map(_.id),List("u"))
    assertEquals(refused(s.reader.messages("c",out.sessionId,0,100,None)),noSession)
    assertEquals(s.reader.statuses("b",0,100).total,1); assertEquals(s.reader.statuses("c",0,100).total,0)
    s.revokeSharing("a","b")
    assertEquals(s.reader.statuses("b",0,100).total,0)
    assertEquals(intercept[DomainError](s.headSnapshot("b",out.sessionId)).code,"not-found")
    assertEquals(refused(s.reader.readSession("b",out.sessionId,None)),noSession)
    s.disable("a")
    assertEquals(s.reader.statuses("a",0,100).total,0); assertEquals(refused(s.reader.readSession("a",out.sessionId,None)),noSession)
  }}

  // From PostgresBehaviorTest: the reads of its two cases of a pending revision, made of the port.
  /** A published first revision ("message-old", project-old) under a head that is not published yet ("new", project-new). */
  private def pendingRevision(s: ContractStore): (IngestReceipt,IngestRequest) = {
    val original=Fixtures.snapshot()
    val oldRaw=original.files.head.content.replace("synthetic PostgreSQL archive","message-old")
    val first=original.copy(metadata=original.metadata.copy(project=Some("project-old")),messages=original.messages.map(_.copy(text="message-old")),files=List(original.files.head.copy(content=oldRaw,sha256=Wire.hash(oldRaw))),digest=Wire.hash(oldRaw))
    val out=s.archive.ingest("a",first); val claimed=claim(s)
    assert(s.archive.publish(claimed,List(IndexedChunk(Fragments.split(first.messages).head.copy(sessionId=out.sessionId),List(1.0,0.0,0.0)))))
    val newRaw=oldRaw.replace("message-old","new")
    s.archive.ingest("a",first.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=first.metadata.copy(project=Some("project-new")),messages=first.messages.map(_.copy(text="new")),files=List(first.files.head.copy(content=newRaw,sha256=Wire.hash(newRaw))),digest=Wire.hash(newRaw)))
    (out,first)
  }
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG-GoodCommunication regression: default annotated transcript retains producing message bytes during indexing lag") { withStore { s =>
    val (out,_)=pendingRevision(s)
    val result=s.reader.messages("a",out.sessionId,0,100,None)
    assertEquals(result.messages.head.text,"message-old"); assertEquals(result.view.revision,1); assert(result.view.generationId.isDefined)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG-GoodCommunication regression: immutable view pins survive later publication for transcript chunks metadata and raw") { withStore { s =>
    val (out,first)=pendingRevision(s); val id=out.sessionId
    val original=s.reader.readSession("a",id,None)
    val pin=original.session.view
    assertEquals(pin.revision,1); assert(pin.generationId.isDefined)
    val originalChunk=original.chunks.head
    assertEquals(originalChunk.spans.head.end,"message-old".getBytes(UTF_8).length)
    val newestRaw=s.raw("a",id,2)
    assertEquals(newestRaw.revision,2); assert(newestRaw.files.head.content.contains("new"))
    val pending=s.reader.messages("a",id,0,100,Some(ContentView(2,None)))
    assertEquals(pending.view,ContentView(2,None)); assertEquals(pending.messages.head.text,"new")
    val latest=claim(s)
    assert(s.archive.publish(latest,List(IndexedChunk(Fragments.split(latest.messages.decoded).head.copy(sessionId=id),List(0.0,1.0,0.0)))))
    val pinnedSession=s.reader.readSession("a",id,Some(pin))
    assertEquals(pinnedSession.session.view,pin); assertEquals(pinnedSession.session.revision,2); assertEquals(pinnedSession.session.indexedRevision,Some(2)); assertEquals(pinnedSession.session.metadata.project,Some("project-old"))
    assertEquals(pinnedSession.chunks,List(originalChunk))
    val pinnedMessages=s.reader.messages("a",id,0,100,Some(pin))
    assertEquals(pinnedMessages.view,pin); assertEquals(pinnedMessages.messages.head.text,"message-old")
    val pinnedChunks=s.reader.pageChunks("a",id,0,100,Some(pin))
    assertEquals(pinnedChunks.view,pin); assertEquals(pinnedChunks.chunks,List(originalChunk))
    assertEquals(s.reader.locateMessage("a",id,pin,"u"),MessageLocation(pin,0,1))
    val pinnedRaw=s.raw("a",id,pin.revision)
    assertEquals(pinnedRaw.revision,1); assertEquals(pinnedRaw.files,first.files)
    val newDefault=s.reader.messages("a",id,0,100,None)
    assertEquals(newDefault.view.revision,2); assertEquals(newDefault.messages.head.text,"new")
    val current=s.reader.readSession("a",id,None)
    assertEquals(current.session.view,newDefault.view); assertEquals(current.session.metadata.project,Some("project-new")); assertNotEquals(current.chunks,List(originalChunk))
    assertEquals(refused(s.reader.messages("a",id,0,100,Some(pin.copy(revision=2)))),noView)
    List[(String,() => Any)]("readSession" -> (() => s.reader.readSession("c",id,Some(pin))),"messages" -> (() => s.reader.messages("c",id,0,100,Some(pin))),
      "pageChunks" -> (() => s.reader.pageChunks("c",id,0,100,Some(pin))),"raw" -> (() => s.raw("c",id,1))).foreach((name,read) => assertEquals(refused(read()),noSession,name))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("Blackbox Atomic/GoodCommunication: a read given a view answers of that view while the head and the publication move on, and the default view follows the publication, not the head") { withStore { s =>
    val first=request(List("one","two","three")); val id=s.archive.ingest("a",first).sessionId
    val source1=ContentView(1,None)
    assertEquals(s.reader.session("a",id).view,source1,"nothing is published: the head revision without a generation")
    // The second revision puts a message before the others: every position moves.
    val second=revised(first,1)(r => r.copy(messages=Message("m9",None,"user","zero",None,2)::r.messages,metadata=r.metadata.copy(title="second title")))
    s.archive.ingest("a",second); val source2=ContentView(2,None)
    assertEquals(s.reader.session("a",id).view,source2,"still nothing is published: the new head")
    def texts(view: Option[ContentView]): List[String] = s.reader.messages("a",id,0,100,view).messages.map(_.text)
    assertEquals(texts(None),List("zero","one","two","three")); assertEquals(texts(Some(source1)),List("one","two","three"))
    assertEquals(s.reader.locateMessage("a",id,source1,"m1"),MessageLocation(source1,1,3)); assertEquals(s.reader.locateMessage("a",id,source2,"m1"),MessageLocation(source2,2,4))
    assertEquals(refused(s.reader.locateMessage("a",id,source1,"m9")),("not-found","message not found"))
    val published2=publish(s,claim(s))
    assertEquals(published2.revision,2); assertEquals(s.reader.session("a",id).view,published2)
    val third=revised(second,2)(r => r.copy(messages=r.messages.take(1),metadata=r.metadata.copy(title="third title")))
    s.archive.ingest("a",third); val source3=ContentView(3,None)
    // The default view stays with the publication while the head is not published.
    assertEquals(s.reader.session("a",id).view,published2); assertEquals(s.reader.session("a",id).revision,3); assertEquals(s.reader.session("a",id).indexedRevision,Some(2))
    assertEquals(texts(None),List("zero","one","two","three")); assertEquals(s.reader.readSession("a",id,None).session.metadata.title,"second title")
    assertEquals(s.reader.messages("a",id,0,100,None).view,published2); assertEquals(s.reader.pageChunks("a",id,0,100,None).view,published2)
    // Every view answers of its own revision: its messages, its description, its chunks.
    List(source1->(first,3),source2->(second,4),published2->(second,4),source3->(third,1)).foreach { case (view,(stored,count)) =>
      val page=s.reader.messages("a",id,0,100,Some(view))
      assertEquals((page.view,page.total,page.messages),(view,count,SnapshotProjection(stored).messages),view.toString)
      val read=s.reader.readSession("a",id,Some(view))
      assertEquals((read.session.view,read.session.revision,read.session.indexedRevision,read.session.metadata),(view,3,Some(2),stored.metadata),view.toString)
      val chunks=s.reader.pageChunks("a",id,0,100,Some(view))
      assertEquals((chunks.view,chunks.offset),(view,0),view.toString); assertEquals(chunks.chunks,read.chunks,view.toString)
      assertEquals(chunks.total,if(view.generationId.isDefined) 4 else 0,view.toString)
      assertEquals(s.reader.locateMessage("a",id,view,stored.messages.last.id),MessageLocation(view,count-1,count),view.toString)
    }
    assertEquals(s.reader.pageChunks("a",id,0,100,Some(published2)).chunks.map(_.text),List("zero","one","two","three"))
    val published3=publish(s,claim(s))
    assertEquals(published3.revision,3); assertEquals(s.reader.session("a",id).view,published3); assertEquals(texts(None),List("zero"))
    // The view published before is still a view of its revision; the new publication took nothing of it.
    assertEquals(texts(Some(published2)),List("zero","one","two","three")); assertEquals(s.reader.readSession("a",id,Some(published2)).session.view,published2)
    assertEquals(s.reader.pageChunks("a",id,0,100,Some(published2)).chunks.map(_.text),List("zero","one","two","three"))
    assertEquals(s.reader.readSession("a",id,Some(published2)).session.metadata.title,"second title"); assertEquals(s.reader.readSession("a",id,Some(published2)).session.indexedRevision,Some(3))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("Blackbox Atomic/GoodCommunication: a view the session does not have is refused, never answered of another: by its revision, by its generation, retired, in another format") { withStore { s =>
    val (id,view,original)=published(s); val (other,otherView,_)=published(s)
    val source=ContentView(1,None)
    /** The reads that take a view, by name. */
    def pinned(of: ContentView): List[(String,() => Any)] = List("readSession" -> (() => s.reader.readSession("a",id,Some(of))),"messages" -> (() => s.reader.messages("a",id,0,100,Some(of))),
      "pageChunks" -> (() => s.reader.pageChunks("a",id,0,100,Some(of))),"locateMessage" -> (() => s.reader.locateMessage("a",id,of,"m1")))
    def all(of: ContentView,expected: (String,String),why: String): Unit = pinned(of).foreach((name,read) => assertEquals(refused(read()),expected,s"$name: $why"))
    all(ContentView(0,None),("invalid","content revision must be positive"),"revision 0")
    all(ContentView(-1,view.generationId),("invalid","content revision must be positive"),"a negative revision, whatever its generation")
    all(ContentView(2,None),noView,"a revision the source does not have")
    all(ContentView(1,Some(UUID.randomUUID())),noView,"a generation that does not exist")
    all(otherView,noView,"the generation of another session")
    all(view.copy(revision=2),noView,"the generation with a revision the source does not have")
    // A newer revision does not make the first generation a view of it.
    s.archive.ingest("a",revised(original,1)(identity))
    pinned(ContentView(2,None)).foreach((_,read) => read())
    all(view.copy(revision=2),noView,"the generation with another revision than its own")
    all(ContentView(2,Some(UUID.randomUUID())),noView,"a generation that does not exist, of a revision that does")
    all(ContentView(3,None),noView,"a revision past the head")
    pinned(view).foreach((_,read) => read()); pinned(source).foreach((_,read) => read())
    s.leftover(view.generationId.get) {
      all(view,("unavailable","indexed content view is not in the current passage format"),"a generation in an old format")
      pinned(source).foreach((_,read) => read())
    }
    pinned(view).foreach((_,read) => read())
    s.retire(view.generationId.get)
    all(view,("indexed-view-retired","indexed content view was retired by an explicit rebuild"),"a retired generation")
    // The revision of a retired generation stays readable without it, and the other session is as it was.
    assertEquals(s.reader.messages("a",id,0,100,Some(source)).messages.map(_.id),List("m0","m1","m2")); assertEquals(s.reader.pageChunks("a",id,0,100,Some(source)),ChunksResult(Nil,0,0,source))
    assertEquals(s.reader.readSession("a",other,Some(otherView)).session.view,otherView)
  }}

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("Blackbox Atomic/GoodCommunication: a read over its budget returns nothing and one within it returns what an unrestricted read returns; each read charges what the port states, in its order") { withStore { s =>
    val (id,view,original)=published(s)
    val messages=SnapshotProjection(original).messages
    val jobs=s.reader.statuses("a",0,100).jobs
    val described=s.reader.readSession("a",id,None); val chunks=described.chunks
    assertEquals(chunks.size,3)
    val sessionView=viewCharge(1,Some(view))
    assertEquals(sessionView,77L)
    /** One read under budgets: what it charges, that exactly that much admits it, and that a byte less refuses it. */
    def budgeted[A](name: String,expected: List[Long])(read: ReadBudget => A): Unit = {
      val charged=new Charged; val open=read(ReadBudget.unrestricted)
      assertEquals(read(charged.budget),open,name); assertEquals(charged.taken,expected,s"$name: its charges")
      assertEquals(read(limited(expected.sum)),open,s"$name: a budget of exactly its charges")
      assertEquals(refused(read(limited(expected.sum-1))),("read-budget","source read limit exceeded"),s"$name: a byte short")
      expected.scanLeft(0L)(_+_).dropRight(1).foreach(bytes => assertEquals(refused(read(limited(bytes)))._1,"read-budget",s"$name: $bytes bytes"))
      // One admission is shared by the reads of an invocation: the second read finds what the first left.
      val shared=limited(2*expected.sum-1)
      assertEquals(read(shared),open,name); assertEquals(refused(read(shared))._1,"read-budget",s"$name: a shared admission")
    }
    budgeted("readSession",List(sessionView,descriptionRow(described.session)+chunks.map(chunkRow).sum+countCharge("count",3)))(s.reader.readSession("a",id,None,_))
    budgeted("readSession of the source view",List(sessionView,descriptionRow(described.session)))(s.reader.readSession("a",id,Some(ContentView(1,None)),_))
    budgeted("messages",List(sessionView,countCharge("message_count",3)+messages.map(messageRow).sum))(s.reader.messages("a",id,0,100,None,_))
    budgeted("messages from the second, one",List(sessionView,countCharge("message_count",3)+messageRow(messages(1))))(s.reader.messages("a",id,1,1,Some(view),_))
    budgeted("messages past the last",List(sessionView,countCharge("message_count",3)))(s.reader.messages("a",id,3,100,None,_))
    budgeted("pageChunks",List(sessionView,chunks.map(chunkRow).sum+countCharge("count",3)))(s.reader.pageChunks("a",id,0,100,None,_))
    budgeted("pageChunks from the third",List(sessionView,chunkRow(chunks(2))+countCharge("count",3)))(s.reader.pageChunks("a",id,2,100,Some(view),_))
    budgeted("statuses",List(countCharge("count",1)+jobs.map(jobRow).sum))(s.reader.statuses("a",0,100,_))
    budgeted("statuses past the last",List(countCharge("count",1)))(s.reader.statuses("a",1,100,_))
    // A view without a generation has no chunks to charge; the charge is made all the same.
    val sourceView=new Charged
    assertEquals(s.reader.pageChunks("a",id,0,100,Some(ContentView(1,None)),sourceView.budget),ChunksResult(Nil,0,0,ContentView(1,None))); assertEquals(sourceView.taken,List(sessionView,0L))
    // The numbers themselves, the same on every store.
    val numbers=List[(String,ReadBudget => Any)](("readSession",s.reader.readSession("a",id,None,_)),("messages",s.reader.messages("a",id,0,100,None,_)),
      ("pageChunks",s.reader.pageChunks("a",id,0,100,None,_)),("statuses",s.reader.statuses("a",0,100,_))).map { (name,read) => val charged=new Charged; read(charged.budget); name -> charged.taken }
    assertEquals(numbers,List("readSession" -> List(77L,1272L),"messages" -> List(77L,394L),"pageChunks" -> List(77L,768L),"statuses" -> List(247L)))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("Blackbox Atomic/GoodCommunication: a refused view has charged the session's view and nothing else; a read without a budget charges nothing") { withStore { s =>
    val (id,view,_)=published(s)
    List[(String,ReadBudget => Any)](("readSession",s.reader.readSession("a",id,Some(ContentView(2,None)),_)),("messages",s.reader.messages("a",id,0,100,Some(ContentView(2,None)),_)),
      ("pageChunks",s.reader.pageChunks("a",id,0,100,Some(view.copy(revision=2)),_))).foreach { (name,read) =>
      val charged=new Charged
      assertEquals(refused(read(charged.budget)),noView,name); assertEquals(charged.taken,List(viewCharge(1,Some(view))),name)
    }
    // What a read refuses of its own arguments it refuses before it charges anything.
    val charged=new Charged
    assertEquals(refused(s.reader.messages("a",id,-1,100,None,charged.budget))._1,"invalid"); assertEquals(refused(s.reader.pageChunks("a",id,0,0,None,charged.budget))._1,"invalid")
    assertEquals(refused(s.reader.statuses("a",0,0,charged.budget))._1,"invalid"); assertEquals(charged.taken,Nil)
  }}

  on(StorePart.Content)("Blackbox Atomic/GoodCommunication: a message page is its positions in order, as many as asked for and no further than the revision; its bounds are a content page's, whatever the id") { withStore { s =>
    val original=request((0 until 7).map(i => s"text $i").toList); val id=s.archive.ingest("a",original).sessionId; val view=ContentView(1,None)
    def page(offset: Int,limit: Int): MessagesResult = s.reader.messages("a",id,offset,limit,None)
    def ids(from: Int,until: Int): List[String] = (from until until).map(i => s"m$i").toList
    assertEquals(page(0,100),MessagesResult(SnapshotProjection(original).messages,7,0,view))
    assertEquals((page(2,3).messages.map(_.id),page(2,3).total,page(2,3).offset,page(2,3).view),(ids(2,5),7,2,view))
    assertEquals(page(0,1).messages.map(_.id),ids(0,1)); assertEquals(page(6,100).messages.map(_.id),ids(6,7)); assertEquals(page(5,1).messages.map(_.id),ids(5,6))
    assertEquals(page(7,100),MessagesResult(Nil,7,7,view)); assertEquals(page(Int.MaxValue,100),MessagesResult(Nil,7,Int.MaxValue,view))
    // Pages read on from the offset plus the count of the page before: every message once, in order.
    assertEquals(Iterator.iterate(page(0,3))(last => page(last.offset+last.messages.size,3)).takeWhile(_.messages.nonEmpty).flatMap(_.messages.map(_.id)).toList,ids(0,7))
    val bounds=("invalid","invalid content page bounds")
    List((-1,100),(0,0),(0,101),(0,-1),(Int.MinValue,1)).foreach { (offset,limit) =>
      List("a"->id,"c"->id,"a"->UUID.randomUUID()).foreach { (reader,session) =>
        assertEquals(refused(s.reader.messages(reader,session,offset,limit,None)),bounds,s"messages $offset+$limit"); assertEquals(refused(s.reader.pageChunks(reader,session,offset,limit,None)),bounds,s"pageChunks $offset+$limit")
      }
    }
    assertEquals(Check.maximumContentPageSize,100)
  }}
  on(StorePart.Content)("Blackbox Atomic/GoodCommunication: a message page holds the longest run of its messages whose rows fit the page's bound, and at least one; the port's bound is 64 MiB") { withStore { s =>
    val original=request(List.fill(5)("x"*3000):+("y"*20000)); val id=s.archive.ingest("a",original).sessionId; val view=ContentView(1,None)
    val rows=SnapshotProjection(original).messages.map(messageRow)
    assertEquals(rows,List(3106L,3111L,3106L,3111L,3106L,20111L))
    def within(offset: Int,bytes: Long): MessagesResult = s.messagesWithin("a",id,offset,100,view,bytes)
    def ids(page: MessagesResult): List[String] = page.messages.map(_.id)
    assertEquals((ids(within(0,10000)),within(0,10000).total,within(0,10000).offset,within(0,10000).view),(List("m0","m1","m2"),6,0,view))
    // The bound is the rows' cost by the read budget's measure: three rows fit their own sum, and not a byte less.
    assertEquals(ids(within(0,rows.take(3).sum)),List("m0","m1","m2")); assertEquals(ids(within(0,rows.take(3).sum-1)),List("m0","m1"))
    assertEquals(ids(within(3,10000)),List("m3","m4"),"the run starts at the page's first message")
    assertEquals(ids(within(5,10000)),List("m5"),"a message above the bound is a page of its own")
    assertEquals(ids(within(0,1)),List("m0")); assertEquals(ids(within(0,0)),List("m0")); assertEquals(within(6,10000),MessagesResult(Nil,6,6,view))
    assertEquals(ids(within(0,rows.sum)),List("m0","m1","m2","m3","m4","m5")); assertEquals(ids(within(0,rows.sum-1)),List("m0","m1","m2","m3","m4"))
    assertEquals(SessionReads.messagePageBytes,64L*1024*1024)
    assertEquals(ids(s.reader.messages("a",id,0,100,Some(view))),List("m0","m1","m2","m3","m4","m5"))
  }}
  // From PostgresBehaviorTest, whole.
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG-GoodCommunication: chunk pages exceed100 without omissions and retain source order ACL") { withStore { s =>
    val base=Fixtures.snapshot(); val messages=(0 until 201).map(index => Message(s"m$index",None,"user",s"source-$index",None,index)).toList
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    val original=base.copy(messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val out=s.archive.ingest("a",original); val claimed=claim(s)
    val chunks=messages.zipWithIndex.map { (message,index) => IndexedChunk(Chunk(new UUID(0,201-index),out.sessionId,message.text,"summary",Nil,List(Span(message.id,0,message.text.length)),0.0),List(1.0,0.0,0.0)) }
    assert(s.archive.publish(claimed,chunks))
    val first=s.reader.pageChunks("a",out.sessionId,0,100,None); val second=s.reader.pageChunks("a",out.sessionId,100,100,None); val third=s.reader.pageChunks("a",out.sessionId,200,100,None)
    assertEquals(first.total,201); assertEquals(second.total,201)
    assertEquals((first.chunks++second.chunks++third.chunks).map(_.text),(0 until 201).map(i => s"source-$i").toList)
    assertEquals(s.reader.pageChunks("a",out.sessionId,201,100,None).chunks,Nil)
    assertEquals(intercept[DomainError](s.reader.pageChunks("c",out.sessionId,100,100,None)).code,"not-found")
    // The session's description carries the first page of these chunks, and a page is the ordinals it names.
    assertEquals(s.reader.readSession("a",out.sessionId,None).chunks,first.chunks)
    assertEquals((second.offset,third.offset,third.chunks.size),(100,200,1)); assertEquals(s.reader.pageChunks("a",out.sessionId,199,2,None).chunks.map(_.text),List("source-199","source-200"))
    assertEquals(s.reader.pageChunks("a",out.sessionId,Int.MaxValue,100,None),ChunksResult(Nil,201,Int.MaxValue,first.view))
  }}
  on(StorePart.Content,StorePart.Accounts)("Blackbox Atomic/GoodCommunication: a status page is the jobs of the sessions the reader may read, in the order of their ids; its bounds are a page's") { withStore { s =>
    val original=Fixtures.snapshot()
    val receipts=s.archive.ingest("a",original)::List.fill(4)(s.archive.ingest("a",Fixtures.snapshot())); val foreign=s.archive.ingest("b",Fixtures.snapshot())
    val expected=receipts.map(_.jobId).sortBy(_.toString)
    val all=s.reader.statuses("a",0,100)
    assertEquals((all.jobs.map(_.id),all.total),(expected,5))
    assertEquals(all.jobs.map(found => (found.sessionId,found.revision,found.state,found.attempts,found.error,found.completedWindows,found.totalWindows,found.failureStage)).toSet,
      receipts.map(receipt => (receipt.sessionId,1,JobState.Queued,0,Option.empty[String],0,Option.empty[Int],Option.empty[IndexingFailureStage])).toSet)
    assertEquals((s.reader.statuses("a",0,2).jobs.map(_.id),s.reader.statuses("a",0,2).total),(expected.take(2),5))
    assertEquals(s.reader.statuses("a",2,2).jobs.map(_.id),expected.slice(2,4)); assertEquals(s.reader.statuses("a",4,100).jobs.map(_.id),expected.drop(4))
    assertEquals(s.reader.statuses("a",5,100),StatusResult(Nil,5)); assertEquals(s.reader.statuses("a",100000,100),StatusResult(Nil,5))
    assertEquals(s.reader.statuses("b",0,100).jobs.map(_.id),List(foreign.jobId)); assertEquals(s.reader.statuses("c",0,100),StatusResult(Nil,0))
    s.share("a","c")
    assertEquals(s.reader.statuses("c",0,100),all,"the jobs of every session shared with the reader"); assertEquals(s.reader.statuses("c",1,3).jobs.map(_.id),expected.slice(1,4))
    // Every revision's job of a session is listed, not only the head's.
    val next=s.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assertEquals(next.sessionId,receipts.head.sessionId)
    assertEquals((s.reader.statuses("a",0,100).jobs.map(_.id),s.reader.statuses("a",0,100).total),((next.jobId::expected).sortBy(_.toString),6))
    assertEquals(s.reader.statuses("a",0,100).jobs.filter(_.sessionId==next.sessionId).map(found => (found.revision,found.state,found.error)).sortBy(_._1),
      List((1,JobState.Failed,Some(Jobs.supersededRevision)),(2,JobState.Queued,None)))
    val bounds=("invalid","invalid page bounds")
    List((-1,100),(100001,1),(0,0),(0,101)).foreach((offset,limit) => List("a","c","unknown-user").foreach(reader => assertEquals(refused(s.reader.statuses(reader,offset,limit)),bounds,s"$reader $offset+$limit")))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("Blackbox Atomic/GoodCommunication: a message is located by its id in the revision of the view it is asked of; an id of no message and an id that is no id are refused") { withStore { s =>
    val (id,view,_)=published(s); val source=ContentView(1,None)
    List(view,source).foreach { of =>
      List("m0"->0,"m1"->1,"m2"->2).foreach((message,position) => assertEquals(s.reader.locateMessage("a",id,of,message),MessageLocation(of,position,3)))
      assertEquals(refused(s.reader.locateMessage("a",id,of,"absent")),("not-found","message not found"))
      assertEquals(refused(s.reader.locateMessage("a",id,of,"M0")),("not-found","message not found"),"an id is matched as it is written")
    }
    List("","m"*257).foreach(message => List("a"->id,"c"->id,"a"->UUID.randomUUID()).foreach((reader,session) => assertEquals(refused(s.reader.locateMessage(reader,session,view,message)),("invalid","invalid text length"))))
    assertEquals(refused(s.reader.locateMessage("a",id,view,"m"*256)),("not-found","message not found"))
  }}

  // From PostgresBehaviorTest: five more cases whole, and the verdicts of its case of a revision switch.
  private def revise(s: ContractStore,original: IngestRequest,head: Int): IngestReceipt = s.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=head))
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG-GoodCommunication regression: resumed heads terminalize superseded Queued jobs") { withStore { s =>
    val a=s.archive; val c=s.config
    val original=Fixtures.snapshot(); val old=a.ingest("a",original)
    revise(s,original,1)
    val current=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assertEquals(current.revision,2); assert(a.publish(current,Nil))
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,300),None)
    assertEquals(verdict(s,old.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    assertEquals(verdict(s,current.jobId),(JobState.Complete,None))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG-GoodCommunication regression: a Running job with a valid lease survives newer heads and publishes its revision; the head job waits for it") { withStore { s =>
    val a=s.archive; val c=s.config
    val original=Fixtures.snapshot(); val first=a.ingest("a",original)
    val running=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    val second=revise(s,original,1); val third=revise(s,original,2)
    assertEquals(verdict(s,second.jobId),(JobState.Failed,Some(Jobs.supersededRevision)),"the next ingest supersedes a queued head job")
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,300),None,"the head job waits while a job of its source is Running")
    val key=IndexCheckpoints.key(running,IndexingStage.Annotation,0,0,ProblemPassages.identity,Json.fromString("window"))
    assert(a.renew(running,300)); assert(a.progress(running,1,1))
    a.checkpoint(running,key,Json.fromString("accepted")); assertEquals(a.checkpoint(running,key),Some(Json.fromString("accepted")))
    assert(a.publish(running,Nil))
    assertEquals(verdict(s,first.jobId),(JobState.Complete,None)); assertEquals(a.session("a",first.sessionId).indexedRevision,Some(1))
    val head=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assertEquals(head.jobId,third.jobId)
    assert(a.publish(head,Nil)); assertEquals(a.session("a",first.sessionId).indexedRevision,Some(3))
  }}
  on(StorePart.Content,StorePart.Jobs)("BG-GoodCommunication regression: a revision switch supersedes only unfinished older jobs; Failed ones keep their verdict") { withStore { s =>
    val a=s.archive; val c=s.config
    val original=Fixtures.snapshot(); val budget=a.ingest("a",original)
    a.fail(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,IndexingBudget.exceededCode,IndexingStage.Embedding)
    val worker=revise(s,original,1)
    a.fail(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,AnnotationAttempts.exhaustedCode,IndexingStage.Annotation)
    val queued=revise(s,original,2)
    def terminal: List[(JobInfo,List[String])] = List(budget.jobId,worker.jobId).map(id => (job(s,"a",id),s.written(id)))
    val before=terminal
    assertEquals(before.map((found,_) => (found.state,found.error,found.failureStage)),List((JobState.Failed,Some(IndexingBudget.exceededCode),Some(IndexingFailureStage.Embedding)),(JobState.Failed,Some(AnnotationAttempts.exhaustedCode),Some(IndexingFailureStage.Annotation))))
    revise(s,original,3)
    assertEquals(terminal,before,"the switch writes nothing of a terminal job")
    assertEquals(verdict(s,queued.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    assertEquals(job(s,"a",queued.jobId).failureStage,None)
  }}
  on(StorePart.Content,StorePart.Jobs)("BG-GoodCommunication regression: a retryable failure or a large-job deferral of a job of an older revision ends it superseded, never queued") { withStore { s =>
    val a=s.archive; val c=s.config
    val original=Fixtures.snapshot(); val first=a.ingest("a",original)
    val failing=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    revise(s,original,1); assert(a.renew(failing,300)); a.fail(failing,"model-http")
    assertEquals(verdict(s,first.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    val deferred=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assertEquals(deferred.revision,2)
    val third=revise(s,original,2); assert(a.renew(deferred,300)); assert(!a.defer(deferred,LargeJobs.windows+1))
    assertEquals(verdict(s,deferred.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,300).map(_.jobId),Some(third.jobId))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("BG-GoodCommunication: expired leases fence old workers; final crashed attempt becomes visible failure") { withStore { s =>
    val a=s.archive; val c=s.config
    val out=a.ingest("a",Fixtures.snapshot())
    val old=a.claim(Set(c.profile),ClaimScope.AllOwners,0).get
    val fresh=a.claim(Set(c.profile),ClaimScope.AllOwners,0).get
    assert(fresh.fence>old.fence); assert(!a.publish(old,Nil))
    (1 to 3).foreach(_ => assert(a.claim(Set(c.profile),ClaimScope.AllOwners,0).isDefined))
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,0),None)
    assertEquals(s.reader.statuses("a",0,100).jobs.head.state,JobState.Failed)
    s.retry(out.jobId); assert(a.claim(Set(c.profile),ClaimScope.AllOwners,300).isDefined)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("BG-GoodCommunication regression: repeated same-revision explicit rebuilds rotate work, preserve raw bytes, and retire only accepted obsolete pins") { withStore { s =>
    val a=s.archive; val c=s.config
    val original=Fixtures.snapshot(); val out=a.ingest("a",original)
    assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil)); val first=a.session("a",out.sessionId).view
    s.rebuild("a"); assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil))
    val middle=a.session("a",out.sessionId).view
    s.rebuild("a"); assert(!s.reindex.completed("a"))
    val rebuilding=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    s.rebuild("a"); assert(!a.publish(rebuilding,Nil))
    assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil)); assert(s.reindex.completed("a"))
    List(first,middle).foreach(pin => assertEquals(intercept[DomainError](s.reader.readSession("a",out.sessionId,Some(pin))).code,"indexed-view-retired"))
    assertEquals(s.raw("a",out.sessionId,1).files,original.files)
    assertEquals(a.session("a",out.sessionId).revision,1)
  }}
  // From IndexProgressTest: four cases whole, and its case of a superseded lease with a target the store moves.
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("index progress is fenced monotonic and reset by automatic/manual retries and claims") { withStore { s =>
    val a=s.archive; val c=s.config
    val out=a.ingest("a",Fixtures.snapshot())
    assertEquals(counters(s,out.jobId),(0,None))
    val first=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assert(a.progress(first,0,3)); assert(a.progress(first,2,3))
    assertEquals(counters(s,out.jobId),(2,Some(3)))
    assert(!a.progress(first,1,3)); assert(!a.progress(first,2,4))
    s.advance(301.seconds)
    assert(!a.progress(first,3,3))
    val second=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assertEquals(counters(s,out.jobId),(0,None))
    assert(!a.progress(first,3,3)); assert(a.progress(second,1,2))
    a.fail(first,"late-failure")
    assertEquals(counters(s,out.jobId),(1,Some(2)))
    a.fail(second,"model-http")
    assertEquals(counters(s,out.jobId),(0,None))
    val third=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assert(a.progress(third,1,2)); s.retry(out.jobId)
    assertEquals(counters(s,out.jobId),(0,None))
    assert(!a.progress(third,2,2))
    val fresh=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assert(a.progress(fresh,2,2)); assert(a.publish(fresh,Nil))
    assert(!a.progress(fresh,2,2))
    assertEquals(counters(s,out.jobId),(2,Some(2)))
    assertEquals(s.reader.statuses("c",0,100).jobs,Nil)
  }}
  on(StorePart.Content,StorePart.Jobs)("an older job whose lease expired is superseded by the next claim and does not block the head job; a moved target rejects progress") { withStore { s =>
    val a=s.archive; val c=s.config
    val original=Fixtures.snapshot(); val out=a.ingest("a",original)
    val first=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assert(a.progress(first,1,2))
    a.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assert(a.renew(first,300))
    s.advance(301.seconds)
    assert(!a.progress(first,2,2))
    val current=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assertEquals(current.revision,2); assert(a.progress(current,1,2))
    assertEquals(verdict(s,out.jobId),(JobState.Failed,Some(Jobs.supersededRevision))); assertEquals(counters(s,out.jobId),(1,Some(2)))
    s.retarget("a",c.profile)
    assert(!a.progress(current,2,2)); a.fail(current,"stale-claim")
    assertEquals(counters(s,current.jobId),(1,Some(2)))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("worker counts completed source windows after annotation AND embedding, not output chunks") { withStore { s =>
    val a=s.archive; val c=s.config
    val original=Fixtures.snapshot()
    val text="a" * (ProblemPassages.maximumFragmentBytes*140)
    val raw=Json.obj("id"->Json.fromString("u"),"text"->Json.fromString(text)).noSpaces+"\n"
    val out=a.ingest("a",original.copy(messages=List(Message("u",None,"user",text,None,0)),files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw)))
    var annotationCalls=0; var embeddingCalls=0
    val annotator=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        assertEquals(counters(s,out.jobId),(annotationCalls,Some(3)))
        annotationCalls+=1
        ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),window.terminal,previous.nonEmpty,"synthetic goal",Nil)))
      }
    }
    val embedder=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.pure(List(1.0,0.0,0.0))
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO {
        assertEquals(counters(s,out.jobId),(annotationCalls-1,Some(3)))
        embeddingCalls+=1
        text.map(_ => List(1.0,0.0,0.0))
      }
    }
    assert(ModelFixtures.worker(a,annotator,embedder,c,logstage.IzLogger()).once.unsafeRunSync())
    assertEquals(annotationCalls,3); assert(embeddingCalls>annotationCalls)
    assertEquals(counters(s,out.jobId),(3,Some(3)))
    assertEquals(s.reader.statuses("a",0,100).jobs.head.state,JobState.Complete)
    assertEquals(s.reader.pageChunks("a",out.sessionId,0,100,None).total,140)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("worker annotation retry cannot publish after manual retry fences the claim") { withStore { s =>
    val a=s.archive; val c=s.config
    val messages=(0 until 160).map(i => Message(s"m$i",None,"user",s"${if(i<64) 'a' else if(i<128) 'b' else 'c'}$i",None,i)).toList
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    val out=a.ingest("a",Fixtures.snapshot().copy(messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw)))
    val calls=mutable.ListBuffer.empty[Char]; var embeddings=0
    val annotator=new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO {
        calls += window.fragments.head.text.head
        if(calls.size==2) throw DomainError("model-output/truncated","synthetic")
        if(calls.size==3) s.retry(out.jobId)
        ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0,0),window.terminal,previous.nonEmpty,"synthetic goal",Nil)))
      }
    }
    val embedder=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.pure(Nil)
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO { embeddings+=1; text.map(_ => List(1.0,0.0,0.0)) }
    }
    assert(ModelFixtures.worker(a,annotator,embedder,c,logstage.IzLogger()).once.unsafeRunSync())
    assertEquals(calls.toList,List('a','b','b')); assertEquals(embeddings,4)
    val found=job(s,"a",out.jobId)
    assertEquals(found.state,JobState.Queued); assertEquals(found.attempts,0); assertEquals(found.error,None)
    assertEquals(counters(s,out.jobId),(0,None))
    assertEquals(a.session("a",out.sessionId).indexedRevision,None)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("worker records a known zero total for an empty source") { withStore { s =>
    val a=s.archive; val c=s.config
    val out=a.ingest("a",Fixtures.snapshot().copy(messages=Nil))
    val annotator=new ScriptedAnnotator { def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO.raiseError(new Exception("unexpected annotation")) }
    val embedder=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = IO.pure(Nil)
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new Exception("unexpected embedding"))
    }
    assert(ModelFixtures.worker(a,annotator,embedder,c,logstage.IzLogger()).once.unsafeRunSync())
    assertEquals(counters(s,out.jobId),(0,Some(0)))
    assertEquals(s.reader.statuses("a",0,100).jobs.head.state,JobState.Complete)
  }}
  // From OwnerDisabledTest, whole.
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("Blackbox GoodCommunication: accepted empty owner IDs retain indexing and owner-transition semantics") {
    val c=Fixtures.config()
    // The store is started again with the default declaration afterwards: the next case's users are its own.
    try adapter.store(c.copy(users=c.users:+c.users.head.copy(id="",login="synthetic-empty-owner"))) { s =>
      val archive=s.archive; val catalog=s.catalog; val out=archive.ingest("",Fixtures.snapshot())
      val claimed=archive.claim(catalog.knownProfiles,ClaimScope.Owner(""),300).get
      assertEquals(claimed.owner,""); assert(archive.progress(claimed,1,1)); assert(archive.renew(claimed,300)); assert(ProblemPublicationFixtures.publish(archive,claimed,catalog))
      val service=s.reindex; val plan=service.preview("")
      val result=service("",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true)
      assertEquals(result.heads,1L); assertEquals(result.alreadyCurrent,plan.alreadyCurrent); assertEquals(result.queued,plan.replacements)
      val replacement=archive.claim(catalog.knownProfiles,ClaimScope.Owner(""),300)
      assertEquals(replacement.nonEmpty,plan.replacements==1L); replacement.foreach(claim => assert(ProblemPublicationFixtures.publish(archive,claim,catalog)))
      assert(service.completed(""))
      assertEquals(archive.session("",out.sessionId).ownerId,"")
      assertEquals(s.reader.readSession("",out.sessionId,None).session.ownerId,""); assertEquals(s.reader.statuses("",0,100).jobs.map(_.sessionId).distinct,List(out.sessionId))
      assertEquals(refused(s.reader.readSession("a",out.sessionId,None)),noSession)
    } finally adapter.store(c)(_ => ())
  }
  // From OwnerLeaseBoundaryTest: what its case of an append held in its transaction reads once the revision is there, then
  // two of its cases whole.
  on(StorePart.Content,StorePart.Find)("Blackbox Atomic/GoodCommunication: a newer revision is read whole as the new head, by its pages, by Find and by its raw files; the pinned old revision is unchanged") { withStore { s =>
    val a=s.archive
    val original=Fixtures.snapshot(); val id=a.ingest("a",original).sessionId
    val raw=original.files.head.content+"""{"type":"message","id":"appended","parentId":"u","message":{"role":"assistant","content":[{"type":"text","text":"appended answer"}]}}"""+"\n"
    val next=original.copy(requestId=UUID.randomUUID(),expectedRevision=1,digest=Wire.hash(raw),messages=original.messages:+Message("appended",Some("u"),"assistant","appended answer",None,3),files=List(original.files.head.copy(content=raw,sha256=Wire.hash(raw))))
    def read(): (Int,List[String],List[Int]) = {
      val head=a.session("a",id).revision
      (head,s.reader.messages("a",id,0,100,None).messages.map(_.id),s.reader.searchSessionMessages("a",id,ContentView(head,None),"appended answer",None,10).hits.map(_.position))
    }
    assertEquals(read(),(1,List("u"),Nil))
    assertEquals(a.ingest("a",next).revision,2)
    assertEquals(read(),(2,List("u","appended"),List(1)))
    assertEquals(s.reader.messages("a",id,0,100,Some(ContentView(1,None))).messages.map(_.id),List("u"),"the pinned old revision is unchanged")
    assertEquals(s.reader.searchSessionMessages("a",id,ContentView(1,None),"appended answer",None,10).hits,Nil)
    assertEquals(s.raw("a",id,1).files,original.files); assertEquals(s.raw("a",id,2).files,next.files)
  }}
  private def messages(original: IngestRequest,count: Int): IngestRequest = {
    val values=(0 until count).map(i => Message(s"m$i",None,"user",s"synthetic message $i",None,i)).toList
    val raw=values.map(m => Json.obj("id"->Json.fromString(m.id),"text"->Json.fromString(m.text)).noSpaces+"\n").mkString
    original.copy(messages=values,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  on(StorePart.Content,StorePart.Jobs)("Effectual GoodCommunication: a claim carries the stored revision's envelope and digest, not its messages or raw files, and reads its messages in order") { withStore { s =>
    val receipt=s.archive.ingest("a",messages(Fixtures.snapshot(),3*StoredMessages.sizeBatch+1))
    val claimed=s.archive.claim(s.catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    val head=s.headSnapshot("a",receipt.sessionId)
    assertEquals((claimed.snapshot,claimed.messages.decoded),(head.copy(messages=Nil,files=Nil),head.messages))
    // The reader's pages are the same messages at the same positions.
    assertEquals(Iterator.iterate(s.reader.messages("a",receipt.sessionId,0,100,None))(last => s.reader.messages("a",receipt.sessionId,last.offset+last.messages.size,100,None)).takeWhile(_.messages.nonEmpty).flatMap(_.messages).toList,head.messages)
  }}
  on(StorePart.Content,StorePart.Jobs)("Effectual GoodCommunication: a deferred large job returns to the queue without its attempt and only claims that admit large jobs take it") { withStore { s =>
    val a=s.archive; val catalog=s.catalog
    val large=a.ingest("a",Fixtures.snapshot()); val small=a.ingest("b",Fixtures.snapshot())
    val claimed=a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300,LargeJobs.Skipped).get
    assert(a.defer(claimed,LargeJobs.windows+1))
    val deferred=job(s,"a",large.jobId)
    assertEquals((deferred.state,deferred.attempts,deferred.totalWindows,deferred.completedWindows,s.job(large.jobId).until),(JobState.Queued,0,Some(LargeJobs.windows+1),0,None))
    assert(!a.defer(claimed,LargeJobs.windows+1),"the deferred claim is stale")
    assertEquals(a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300,LargeJobs.Skipped),None)
    assertEquals(a.claim(catalog.knownProfiles,ClaimScope.AllOwners,300,LargeJobs.Skipped).map(_.jobId),Some(small.jobId))
    assertEquals(a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300,LargeJobs.Admitted).map(_.jobId),Some(large.jobId))
  }}
  // From OwnerProfilePostgresTest: its case of the same title, without the stored rows' bytes.
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("Blackbox Atomic/GoodCommunication: owner scope includes exhausted-lease cleanup and leaves the other owner's job as it is") { withStore { s =>
    val a=s.archive; val catalog=s.catalog
    a.ingest("a",Fixtures.snapshot()); val other=a.ingest("b",Fixtures.snapshot())
    (1 to 5).foreach(_ => assert(a.claim(catalog.knownProfiles,ClaimScope.Owner("b"),0).isDefined))
    def kept: (JobInfo,List[String],SessionInfo) = (job(s,"b",other.jobId),s.written(other.jobId),a.session("b",other.sessionId))
    val before=kept
    assertEquals((before._1.state,before._1.attempts,before._1.error),(JobState.Running,5,None))
    s.rebuild("a")
    a.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300)
    assertEquals(kept,before)
    assertEquals(a.claim(catalog.knownProfiles,ClaimScope.Owner("b"),300),None)
    assertNotEquals(kept,before)
    assertEquals(s.reader.statuses("b",0,100).jobs.head.error,Some("lease-exhausted")); assertEquals(s.reader.statuses("b",0,100).jobs.head.state,JobState.Failed)
  }}
  // The owner's indexing choice in the reads (slice F4: the in-memory archive answers of it as the port states it).
  private val indexingOff=("indexed-view-disabled","indexing is off for this session")
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts,StorePart.Find)("while its owner's indexing is off a session is read by its head: the default view has no generation and tells no published revision, a view with a generation is indexed-view-disabled, a view without one reads on; switched on again, the published view is the default again") { withStore { s =>
    val (id,view,original)=published(s)
    s.share("a","b")
    val head=ContentView(1,None)
    s.chooseIndexing("a",false)
    List("a","b").foreach { reader =>
      val info=s.reader.session(reader,id)
      assertEquals((info.view,info.revision,info.indexedRevision),(head,1,None))
      val read=s.reader.readSession(reader,id,None)
      assertEquals((read.session.view,read.session.indexedRevision,read.chunks),(head,None,Nil))
      assertEquals(s.reader.pageChunks(reader,id,0,100,None),ChunksResult(Nil,0,0,head))
      assertEquals(s.reader.messages(reader,id,0,100,None).view,head)
      assertEquals(s.reader.passages(reader,id,0,100,None).view,head)
      List[() => Any](() => s.reader.readSession(reader,id,Some(view)),() => s.reader.pageChunks(reader,id,0,100,Some(view)),() => s.reader.messages(reader,id,0,100,Some(view)),
        () => s.reader.passages(reader,id,0,100,Some(view)),() => s.reader.locateMessage(reader,id,view,"m1"),() => s.reader.searchSessionMessages(reader,id,view,"source",None,10,ReadBudget.unrestricted))
        .foreach(read => assertEquals(refused(read()),indexingOff))
      assertEquals(s.reader.messages(reader,id,0,100,Some(head)).messages.map(_.text),original.messages.map(_.text))
      assertEquals(s.reader.locateMessage(reader,id,head,"m1").position,1)
    }
    // Another owner's choice changes nothing of this session; the owner's own, on again, returns the published view.
    s.chooseIndexing("b",false)
    assertEquals(s.reader.session("b",id).view,head)
    s.chooseIndexing("a",true)
    List("a","b").foreach { reader =>
      val info=s.reader.session(reader,id)
      assertEquals((info.view,info.indexedRevision),(view,Some(1)))
      assert(s.reader.pageChunks(reader,id,0,100,Some(view)).total>0)
    }
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Accounts)("a Running job whose attempt its owner's indexing no longer admits is shown as its parking would leave it, Queued, the attempt not counted, without progress: while the indexing is off, and on again in another indexing epoch; a choice that switches nothing shows it as it is kept") { withStore { s =>
    val receipt=s.archive.ingest("a",request(List("first source text")))
    val claimed=claim(s); assert(s.archive.progress(claimed,1,3))
    def shown: (JobState,Int,Int,Option[Int]) = { val found=job(s,"a",receipt.jobId); (found.state,found.attempts,found.completedWindows,found.totalWindows) }
    val kept=(JobState.Running,1,1,Some(3)); val parked=(JobState.Queued,0,0,None)
    assertEquals(shown,kept)
    s.chooseIndexing("a",true)
    assertEquals(shown,kept)
    s.chooseIndexing("a",false)
    assertEquals(shown,parked)
    s.chooseIndexing("a",true)
    assertEquals(shown,parked)
    assertEquals(s.job(receipt.jobId).state,JobState.Running,"the store keeps the job as the claim left it")
    // The next claim takes the job in the owner's indexing epoch, the replaced attempt not charged.
    assertEquals(claim(s).jobId,receipt.jobId)
    assertEquals(shown,(JobState.Running,1,0,None))
  }}
}
final class SessionReadsDummyTest extends SessionReadsContract(MemoryAdapter)
final class SessionReadsClickHouseTest extends SessionReadsContract(chronicle.storage.clickhouse.ClickHouseAdapter)
final class SessionReadsPostgresTest extends SessionReadsContract(PostgresAdapter) {
  import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}
  // PostgreSQL-only: the in-memory archive runs one operation at a time, so no owner's choice changes under one of its reads.
  test("Blackbox GoodCommunication: a read that can return indexed content is unavailable when an owner's indexing is switched off or on while it runs, any owner's; a read of a view without a generation is answered, and so is any read across a choice that switches nothing") {
    PostgresAdapter.database(Fixtures.config()) { s =>
      val id=s.archive.ingest("a",request(List("first source text","second source text"))).sessionId
      val view=publish(s,claim(s)); val source=ContentView(1,None)
      var next=IndexingChoice.Disable; var changes=0
      /** A budget whose first charge, made inside the read, changes the indexing choice of owner b, who owns nothing here. */
      def changing: ReadBudget = {
        var fired=false
        ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = if(!fired) {
          fired=true; changes+=1
          s.db.transaction { c => IndexingPreferenceSql.store(c,IndexingService.Chronicle,s.config.indexingPolicy).setChoice("b",next); () }
          next=if(next==IndexingChoice.Disable) IndexingChoice.Enable else IndexingChoice.Disable
        } })
      }
      val changed=("unavailable","indexing policy changed during read; retry the request")
      val indexed=List[(String,ReadBudget => Any)](("readSession",s.reader.readSession("a",id,None,_)),("readSession of the published view",s.reader.readSession("a",id,Some(view),_)),
        ("readSession of the source view",s.reader.readSession("a",id,Some(source),_)),("messages",s.reader.messages("a",id,0,100,None,_)),("messages of the published view",s.reader.messages("a",id,0,100,Some(view),_)),
        ("pageChunks",s.reader.pageChunks("a",id,0,100,None,_)),("pageChunks of the published view",s.reader.pageChunks("a",id,0,100,Some(view),_)),("statuses",s.reader.statuses("a",0,100,_)),
        ("searchSessionMessages of the published view",s.reader.searchSessionMessages("a",id,view,"source",None,10,_)),("readMessageContext of the published view",s.reader.readMessageContext("a",id,view,Span("m1",0,6),8,8,_)))
      indexed.foreach { (name,read) =>
        val open=read(ReadBudget.unrestricted)
        assertEquals(refused(read(changing)),changed,name)
        assertEquals(read(ReadBudget.unrestricted),open,s"$name: the read made again")
      }
      val unindexed=List[(String,ReadBudget => Any)](("messages of the source view",s.reader.messages("a",id,0,100,Some(source),_)),("pageChunks of the source view",s.reader.pageChunks("a",id,0,100,Some(source),_)),
        ("searchSessionMessages of the source view",s.reader.searchSessionMessages("a",id,source,"source",None,10,_)),("readMessageContext of the source view",s.reader.readMessageContext("a",id,source,Span("m1",0,6),8,8,_)))
      unindexed.foreach { (name,read) => assertEquals(read(changing),read(ReadBudget.unrestricted),name) }
      assertEquals(changes,indexed.size+unindexed.size,"every read charged its budget, and so every read ran across a change")
      // Owner c chooses what the policy gives it anyway, then leaves the choice to the policy again, and so on: every
      // charge changes c's choice, c's indexing stays as it was, and no read is refused for it.
      def preferences(c: java.sql.Connection) = IndexingPreferenceSql.store(c,IndexingService.Chronicle,s.config.indexingPolicy)
      val same=if(s.db.transaction(c => preferences(c).get("c").enabled(s.config.indexingPolicy))) IndexingChoice.Enable else IndexingChoice.Disable
      var choice=same; var choices=0
      def choosing: ReadBudget = {
        var fired=false
        ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = if(!fired) {
          fired=true; choices+=1
          s.db.transaction { c => assertNotEquals(preferences(c).get("c").choice,choice); preferences(c).setChoice("c",choice); () }
          choice=if(choice==same) IndexingChoice.Inherit else same
        } })
      }
      indexed.foreach { (name,read) => assertEquals(read(choosing),read(ReadBudget.unrestricted),s"$name: a choice that switches nothing") }
      assertEquals(choices,indexed.size)
    }
  }
}

/** The reads of [[SessionReads]] at the far end of a large revision, on every store; a suite of its own for the time
  * the 100101 messages of its first case take to store. */
abstract class SessionReadsBoundaryContract(protected val adapter: StoreAdapter) extends munit.FunSuite with SessionReadsFixtures {
  override val munitTimeout=adapter.caseBound(2.minutes)
  // From ArchiveContentBoundaryTest: the reads of its case of the 100101 messages, and its case of the chunk pages whole.
  on(StorePart.Content)("BG GoodCommunication regression: locator and normalized messages reach every supported100101-message position") {
    val size=100101; val original=Fixtures.snapshot()
    adapter.store(Fixtures.config().copy(maxMessages=size,maxBodyBytes=32*1024*1024)) { s =>
      val values=List.tabulate(size)(position => Message(s"m$position",None,"user","",None,position))
      val raw=values.iterator.map(message => s"{\"id\":\"${message.id}\"}\n").mkString
      val receipt=s.archive.ingest("a",original.copy(messages=values,files=List(RawFile("messages.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))); val view=ContentView(1,None)
      val located=s.reader.locateMessage("a",receipt.sessionId,view,"m100100")
      assertEquals(located.position,100100); assertEquals(located.total,size)
      val page=s.reader.messages("a",receipt.sessionId,located.position,100,Some(view))
      assertEquals(page.total,size); assertEquals(page.messages.map(_.id),List("m100100"))
      assertEquals(s.reader.messages("a",receipt.sessionId,Int.MaxValue,100,Some(view)).messages,Nil)
      assertEquals(intercept[DomainError](s.reader.messages("a",receipt.sessionId,-1,100,Some(view))).code,"invalid")
      assertEquals(s.reader.messages("a",receipt.sessionId,100000,100,Some(view)).messages.map(_.id),(100000 until 100100).map(i => s"m$i").toList,"a page past the 100000th position, whole")
      assertEquals(s.reader.locateMessage("a",receipt.sessionId,view,"m0"),MessageLocation(view,0,size))
    }
  }
  on(StorePart.Content)("BG GoodCommunication regression: annotation content pages have no unrelated100000 offset ceiling") { withStore { s =>
    val receipt=s.archive.ingest("a",Fixtures.snapshot()); val view=ContentView(1,None)
    val page=s.reader.pageChunks("a",receipt.sessionId,100100,100,Some(view))
    assertEquals(page,ChunksResult(Nil,0,100100,view))
  }}
}
final class SessionReadsBoundaryDummyTest extends SessionReadsBoundaryContract(MemoryAdapter)
final class SessionReadsBoundaryPostgresTest extends SessionReadsBoundaryContract(PostgresAdapter)
final class SessionReadsBoundaryClickHouseTest extends SessionReadsBoundaryContract(chronicle.storage.clickhouse.ClickHouseAdapter)
