package chronicle

import chronicle.api.*
import cats.effect.unsafe.implicits.global
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}

// Specified-origin: one behavioral blackbox contract, dummy and controllable PostgreSQL legs.
abstract class SessionMessageSearchContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  def withFixture(f: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(f)
  private def request(texts: List[String]): IngestRequest = Fixtures.snapshot().copy(messages=texts.zipWithIndex.map { (text,i) => Message(s"m$i",None,"user",text,None,2) })
  private def find(f: ContractStore,id: UUID,view: ContentView,q: String,cursor: Option[String],reader: String,limit: Int): SessionMessageSearchResult =
    f.reader.searchSessionMessages(reader,id,view,q,cursor,limit)
  private val sourceViewBytes=JsonUtf8Size(io.circe.Json.obj("revision"->io.circe.Json.fromInt(1),"published"->io.circe.Json.Null,"indexed"->io.circe.Json.Null))
  // A selected locator costs the read budget's measure of its row: `{"messageId": "m0", "position": 0}` is 34 bytes.
  private def locatorSourceBytes(hit: MessageSearchHit): Long = ReadBudget.bytes(Wire.encode(MessageSearchHit.codecJson,hit))

  // Regression-origin: dummy previously omitted the metadata charge on no-match reads.
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: no-match reads still consume the caller view metadata budget") { withFixture { f =>
    val out=f.archive.ingest("a",request(List("source text")))
    val budget=ReadBudget.admitted(ReadAdmission.limited(0).unsafeRunSync())
    assertEquals(intercept[DomainError](f.reader.searchSessionMessages("a",out.sessionId,ContentView(1,None),"absent",None,1,budget)).code,"read-budget")
  }}
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: caller budget admits metadata then fails on the separate selected locator charge") { withFixture { f =>
    val out=f.archive.ingest("a",request(List("source text")))
    val limit=ReadAdmission.limited(sourceViewBytes).unsafeRunSync()
    val charges=scala.collection.mutable.ListBuffer.empty[Long]
    val admission=new ReadAdmission { def consume(bytes: Long): Unit = { charges+=bytes; limit.consume(bytes) } }
    assertEquals(intercept[DomainError](f.reader.searchSessionMessages("a",out.sessionId,ContentView(1,None),"source",None,1,ReadBudget.admitted(admission))).code,"read-budget")
    assertEquals(charges.toList,List(sourceViewBytes,locatorSourceBytes(MessageSearchHit("m0",0))))
    assertEquals(charges.toList,List(46L,34L))
  }}
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: caller admission accumulates metadata and exact locator framing across reads") { withFixture { f =>
    val out=f.archive.ingest("a",request(List("source text"))); val view=ContentView(1,None)
    val oneRead=sourceViewBytes+locatorSourceBytes(MessageSearchHit("m0",0))
    val exact=ReadBudget.admitted(ReadAdmission.limited(oneRead).unsafeRunSync())
    assertEquals(f.reader.searchSessionMessages("a",out.sessionId,view,"source",None,1,exact).hits,List(MessageSearchHit("m0",0)))
    val shared=ReadBudget.admitted(ReadAdmission.limited(2*oneRead-1).unsafeRunSync())
    assertEquals(f.reader.searchSessionMessages("a",out.sessionId,view,"source",None,1,shared).hits,List(MessageSearchHit("m0",0)))
    assertEquals(intercept[DomainError](f.reader.searchSessionMessages("a",out.sessionId,view,"source",None,1,shared)).code,"read-budget")
    val noMatch=ReadBudget.admitted(ReadAdmission.limited(sourceViewBytes).unsafeRunSync())
    assertEquals(f.reader.searchSessionMessages("a",out.sessionId,view,"absent",None,1,noMatch).hits,Nil)
    assertEquals(intercept[DomainError](f.reader.searchSessionMessages("a",out.sessionId,view,"absent",None,1,noMatch)).code,"read-budget")
  }}
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: locator source accounting preserves PostgreSQL JSON escaping for opaque IDs") { withFixture { f =>
    val original=request(List("source text"))
    val messageId="α🙂\"\t\\\u007f\u0085"
    val out=f.archive.ingest("a",original.copy(messages=original.messages.map(_.copy(id=messageId))))
    val charges=scala.collection.mutable.ListBuffer.empty[Long]
    val admission=new ReadAdmission { def consume(bytes: Long): Unit = { charges+=bytes; () } }
    val hits=f.reader.searchSessionMessages("a",out.sessionId,ContentView(1,None),"source",None,1,ReadBudget.admitted(admission)).hits
    assertEquals(hits,List(MessageSearchHit(messageId,0)))
    // The measure leaves DEL and the C1 controls literal (1 and 2 bytes); the wire's compact form escapes them (6 each).
    assertEquals(charges.toList,List(sourceViewBytes,locatorSourceBytes(hits.head)))
    assertEquals(charges.toList,List(46L,47L))
    assertEquals(JsonUtf8Size(Wire.encode(MessageSearchHit.codecJson,hits.head)),53L)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Find)("BG/GoodCommunication: historical text pin charges current view metadata without following HEAD") { withFixture { f =>
    val original=request(List("source text")); val out=f.archive.ingest("a",original)
    val claim=f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(f.archive.publish(claim,Nil)); val published=f.archive.session("a",out.sessionId).view
    f.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    val charges=scala.collection.mutable.ListBuffer.empty[Long]
    val admission=new ReadAdmission { def consume(bytes: Long): Unit = { charges+=bytes; () } }
    val result=f.reader.searchSessionMessages("a",out.sessionId,ContentView(1,None),"absent",None,1,ReadBudget.admitted(admission))
    val expected=JsonUtf8Size(io.circe.Json.obj("revision"->io.circe.Json.fromInt(2),"published"->io.circe.Json.fromString(published.generationId.get.toString),"indexed"->io.circe.Json.fromInt(1)))
    assertEquals(result.view,ContentView(1,None)); assertEquals(result.hits,Nil)
    assertEquals(charges.toList,List(expected,0L))
  }}
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: lookahead-only locator excess counts PostgreSQL JSON spacing before any partial page") { withFixture { f =>
    def largeRequest(count: Int): IngestRequest = {
      val original=request(List.fill(count)("echo"))
      original.copy(messages=original.messages.zipWithIndex.map { (message,i) => message.copy(id="界"*249+f"$i%02d") })
    }
    val values=largeRequest(84)
    val selected=values.messages.zipWithIndex.map { (message,i) => MessageSearchHit(message.id,i) }
    assert(selected.map(hit => JsonUtf8Size(Wire.encode(MessageSearchHit.codecJson,hit))).sum<=SessionMessageSearchPolicy.maximumLocatorBytes)
    assert(selected.take(83).map(locatorSourceBytes).sum<=SessionMessageSearchPolicy.maximumLocatorBytes)
    assert(selected.map(locatorSourceBytes).sum>SessionMessageSearchPolicy.maximumLocatorBytes)
    val out=f.archive.ingest("a",values); val view=ContentView(1,None)
    assertEquals(find(f,out.sessionId,view,"echo",None,"a",82).hits.size,82)
    assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",None,"a",83)).code,"read-budget")
    val withoutLookahead=f.archive.ingest("a",largeRequest(83))
    assertEquals(find(f,withoutLookahead.sessionId,view,"echo",None,"a",83).hits.size,83)
  }}
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: all normalized text in an unindexed exact revision, beyond first 100 and fragment boundaries") { withFixture { f =>
    val texts=List.fill(110)("nothing")++List("a"*(ArchiveProjection.fragmentBytes-2)+"BoundaryNeedle", "NEEDLE needle", "literal %_\\ α🙂\u0001", "A\u0000B")
    val original=request(texts); val out=f.archive.ingest("a",original); val view=ContentView(1,None)
    assertEquals(find(f,out.sessionId,view,"boundaryneedle",None,"a",100).hits,List(MessageSearchHit("m110",110)))
    assertEquals(find(f,out.sessionId,view,"Needle",None,"a",100).hits.map(_.position),List(110,111))
    assertEquals(find(f,out.sessionId,view,"%_\\ α🙂\u0001",None,"a",100).hits.map(_.position),List(112))
    assertEquals(find(f,out.sessionId,view,"\\u0000",None,"a",100).hits.map(_.position),List(113))
    assertEquals(find(f,out.sessionId,view,"\u0000",None,"a",100).hits.map(_.position),List(113))
    List("synthetic","PostgreSQL","project","model_change").foreach(q => assertEquals(find(f,out.sessionId,view,q,None,"a",100).hits,Nil))
    assertEquals(find(f,out.sessionId,view,"%_",None,"a",100).hits.map(_.position),List(112))
    assertEquals(find(f,out.sessionId,view,"absent",None,"a",100).nextCursor,None)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Find)("BG/GoodCommunication: published annotations and generated tags are excluded from selected text find") { withFixture { f =>
    val out=f.archive.ingest("a",request(List("source text")))
    val claim=f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300).get
    val chunk=Fragments.split(claim.messages.decoded).head.copy(sessionId=out.sessionId,summary="annotationonly",tags=List("tagonly"))
    assert(f.archive.publish(claim,List(IndexedChunk(chunk,List(1.0,0.0,0.0)))))
    val view=f.archive.session("a",out.sessionId).view
    List("annotationonly","tagonly").foreach { query => assertEquals(find(f,out.sessionId,view,query,None,"a",100).hits,Nil) }
    assertEquals(find(f,out.sessionId,view,"SOURCE",None,"a",100).hits,List(MessageSearchHit("m0",0)))
  }}
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: database lower semantics for Greek sigma, dotted I and accented capitals") { withFixture { f =>
    val out=f.archive.ingest("a",request(List("ΟΣ","οσ","ος","İ","i","i\u0307","ÉCOLE"))); val view=ContentView(1,None)
    List(("οσ",List(1)),("ος",List(0,2)),("i",List(3,4,5)),("i\u0307",List(3,5)),("école",List(6))).foreach { (query,positions) =>
      assertEquals(find(f,out.sessionId,view,query,None,"a",100).hits.map(_.position),positions,s"query=$query")
    }
  }}
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: a sigma's form is the fold's in a text and in a literal, also where the JVM's lower case gives the other") { withFixture { f =>
    // The JVM reads a sigma's word; the fold reads the code points beside it (TextFold.fold). The two differ on each text.
    val out=f.archive.ingest("a",request(List("Α1Σ","ΟΣ_ΑΒ","\u02b0Σ","ΑΣ\u02b0","A\ud801\udc00Σ"))); val view=ContentView(1,None)
    List(("σ",List(0,2)),("ς",List(1,3,4)),("Σ",List(0,2)),("1Σ",List(0)),("ΟΣ_",List(1)),("\ud801\udc00Σ",List(4))).foreach { (query,positions) =>
      assertEquals(find(f,out.sessionId,view,query,None,"a",100).hits.map(_.position),positions,s"query=$query")
    }
  }}
  on(StorePart.Content,StorePart.Find,StorePart.Accounts)("BG/GoodCommunication: one locator per matching message, stable keyset pages and bound authenticated cursor") { withFixture { f =>
    val out=f.archive.ingest("a",request(List.fill(105)("Echo echo"))); val view=ContentView(1,None)
    val first=find(f,out.sessionId,view,"echo",None,"a",100); assertEquals(first.view,view)
    assertEquals(first.hits.map(_.position),(0 until 100).toList); assert(first.nextCursor.nonEmpty)
    val next=find(f,out.sessionId,view,"echo",first.nextCursor,"a",100)
    assertEquals(next.hits.map(_.position),(100 until 105).toList); assertEquals(next.nextCursor,None)
    assertEquals(find(f,out.sessionId,view,"echo",first.nextCursor,"a",100),next)
    assertEquals(intercept[DomainError](find(f,out.sessionId,view,"other",first.nextCursor,"a",100)).code,"invalid")
    f.share("a","b")
    assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",first.nextCursor,"b",100)).code,"invalid")
    val token=first.nextCursor.get
    assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",Some(token.dropRight(5)+"AAAAA"),"a",100)).code,"invalid")
    val foreign=f.archive.ingest("a",request(List("echo")))
    assertEquals(intercept[DomainError](find(f,foreign.sessionId,view,"echo",first.nextCursor,"a",100)).code,"invalid")
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Find)("BG/GoodCommunication: full generation pin echoed, old source and indexed pins survive append and replacement") { withFixture { f =>
    val original=request(List("old needle","needle")); val out=f.archive.ingest("a",original); val source=ContentView(1,None)
    val first=find(f,out.sessionId,source,"needle",None,"a",1)
    val claim=f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300).get; assert(f.archive.publish(claim,Nil))
    val published=f.archive.session("a",out.sessionId).view
    assertEquals(find(f,out.sessionId,published,"old",None,"a",100).view,published)
    assertEquals(intercept[DomainError](find(f,out.sessionId,published,"needle",first.nextCursor,"a",100)).code,"invalid")
    val updated=request(List("new replacement")).copy(source=original.source,expectedRevision=1)
    f.archive.ingest("a",updated)
    assertEquals(intercept[DomainError](find(f,out.sessionId,ContentView(2,None),"needle",first.nextCursor,"a",100)).code,"invalid")
    assertEquals(find(f,out.sessionId,source,"old",None,"a",100).hits,List(MessageSearchHit("m0",0)))
    assertEquals(find(f,out.sessionId,source,"needle",first.nextCursor,"a",100).hits,List(MessageSearchHit("m1",1)))
    val fresh=f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300).get; assert(f.archive.publish(fresh,Nil))
    assertEquals(find(f,out.sessionId,published,"old",None,"a",100).hits,List(MessageSearchHit("m0",0)))
    assertEquals(find(f,out.sessionId,source,"new",None,"a",100).hits,Nil)
    List(ContentView(2,published.generationId),ContentView(99,None),ContentView(1,Some(UUID.randomUUID()))).foreach { bad =>
      assertEquals(intercept[DomainError](find(f,out.sessionId,bad,"old",None,"a",100)).code,"not-found")
    }
    val other=f.archive.ingest("a",request(List("old")))
    assertEquals(intercept[DomainError](find(f,other.sessionId,published,"old",None,"a",100)).code,"not-found")
  }}
  on(StorePart.Content,StorePart.Find,StorePart.Accounts)("BG/GoodCommunication: fresh authorization on later pages after revocation, reader disable, owner disable and purge") { withFixture { f =>
    val out=f.archive.ingest("a",request(List.fill(3)("echo"))); val view=ContentView(1,None)
    f.share("a","b"); val page=find(f,out.sessionId,view,"echo",None,"b",1)
    f.revokeSharing("a","b"); assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",page.nextCursor,"b",100)).code,"not-found")
    f.share("a","b"); f.disable("b"); assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",page.nextCursor,"b",100)).code,"not-found")
    f.disable("a"); assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",None,"a",100)).code,"not-found")
  }}
  on(StorePart.Content,StorePart.Find,StorePart.Accounts)("BG/GoodCommunication: a cursor grants no access to a purged source") { withFixture { f =>
    val out=f.archive.ingest("a",request(List.fill(3)("echo"))); val view=ContentView(1,None)
    val page=find(f,out.sessionId,view,"echo",None,"a",1); f.purge(out.sessionId)
    assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",page.nextCursor,"a",100)).code,"not-found")
  }}
  on(StorePart.Content,StorePart.Find)("BG/GoodCommunication: named UTF8 query/cursor/page bounds and unconditional locator byte budget") { withFixture { f =>
    val original=request(List.fill(100)("echo")); val huge=original.copy(messages=original.messages.zipWithIndex.map { (m,i) => m.copy(id="界"*250+i) })
    val out=f.archive.ingest("a",huge); val view=ContentView(1,None)
    assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",None,"a",100)).code,"read-budget")
    assertEquals(find(f,out.sessionId,view,"echo",None,"a",1).hits.size,1)
    List("", "🙂"*513,"x"*2049,"\ud800").foreach { q => assertEquals(intercept[DomainError](find(f,out.sessionId,view,q,None,"a",100)).code,"invalid") }
    List(0,101,Int.MaxValue).foreach { n => assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",None,"a",n)).code,"invalid") }
    assertEquals(intercept[DomainError](find(f,out.sessionId,view,"echo",Some("x"*4097),"a",100)).code,"invalid")
    assertEquals(find(f,out.sessionId,view,"x"*2048,None,"a",100).hits,Nil)
  }}
}
final class SessionMessageSearchDummyTest extends SessionMessageSearchContract(MemoryAdapter)
final class SessionMessageSearchPostgresTest extends SessionMessageSearchContract(PostgresAdapter) {
  // Specified-origin: exact database resource/isolation behavior is intentionally not simulated by the dummy.
  test("GoodCommunication: restarting the archive reader instance invalidates its old search cursor") { OwnerProfilePostgres.withDatabase { (config,db,a,_) =>
    val original=Fixtures.snapshot()
    val request=original.copy(messages=original.messages++original.messages.map(_.copy(id="second")))
    val out=a.ingest("a",request); val view=ContentView(1,None)
    val first=a.searchSessionMessages("a",out.sessionId,view,"archive",None,1)
    assert(first.nextCursor.nonEmpty)
    val restarted=new PostgresArchive(db,config)
    assertEquals(intercept[DomainError](restarted.searchSessionMessages("a",out.sessionId,view,"archive",first.nextCursor,1)).code,"invalid")
    assertEquals(restarted.searchSessionMessages("a",out.sessionId,view,"archive",None,1).hits,first.hits)
  }}
  test("GoodCommunication: unrestricted browser materialization still preflights huge locator IDs") { OwnerProfilePostgres.withDatabase { (c,db,a,_) =>
    // Corrupts a legacy message row: pinned to the legacy layout.
    val out=new PostgresArchive(db,c,RevisionLayoutPolicy.Legacy).ingest("a",Fixtures.snapshot())
    db.transaction(c => Sql.exec(c,"UPDATE ch_messages SET message_id=repeat('x',100000) WHERE session_id=?",out.sessionId))
    assertEquals(intercept[DomainError](a.searchSessionMessages("a",out.sessionId,ContentView(1,None),"archive",None,1)).code,"read-budget")
  }}
  test("GoodCommunication: zero-budget caller is denied on view metadata before locator retrieval") { OwnerProfilePostgres.withDatabase { (_,_,a,_) =>
    val out=a.ingest("a",Fixtures.snapshot()); val view=ContentView(1,None)
    val admission=ReadAdmission.limited(0).unsafeRunSync()
    assertEquals(intercept[DomainError](a.searchSessionMessages("a",out.sessionId,view,"archive",None,1,ReadBudget.admitted(admission))).code,"read-budget")
  }}
  test("GoodCommunication: lock wait hits explicit five second database deadline, never empty or partial hits") { OwnerProfilePostgres.withDatabase { (c,db,a,_) =>
    // Locks the legacy message table: pinned to the legacy layout.
    val out=new PostgresArchive(db,c,RevisionLayoutPolicy.Legacy).ingest("a",Fixtures.snapshot()); val acquired=new CountDownLatch(1); val release=new CountDownLatch(1)
    val blocker=new Thread(() => db.transaction { c =>
      Sql.exec(c,"LOCK TABLE ch_messages IN ACCESS EXCLUSIVE MODE")
      acquired.countDown(); release.await(20,TimeUnit.SECONDS); ()
    })
    blocker.start()
    try {
      assert(acquired.await(5,TimeUnit.SECONDS))
      val started=System.nanoTime()
      assertEquals(intercept[DomainError](a.searchSessionMessages("a",out.sessionId,ContentView(1,None),"archive",None,100)).code,"deadline")
      val millis=(System.nanoTime()-started)/1000000
      assert(millis>=4000 && millis<15000,s"deadline elapsed=$millis ms")
    } finally { release.countDown(); blocker.join(5000); assert(!blocker.isAlive) }
  }}
  test("GoodCommunication: a caller's stricter statement deadline is not weakened") { OwnerProfilePostgres.withDatabase { (c,db,a,_) =>
    // Locks the legacy message table: pinned to the legacy layout.
    val out=new PostgresArchive(db,c,RevisionLayoutPolicy.Legacy).ingest("a",Fixtures.snapshot()); val acquired=new CountDownLatch(1); val release=new CountDownLatch(1)
    val blocker=new Thread(() => db.transaction { c => Sql.exec(c,"LOCK TABLE ch_messages IN ACCESS EXCLUSIVE MODE"); acquired.countDown(); release.await(15,TimeUnit.SECONDS); () })
    // The database session default is a controllable fixture only, restored in finally.
    db.transaction(c => Sql.exec(c,"ALTER ROLE postgres SET statement_timeout='100ms'"))
    blocker.start()
    try {
      assert(acquired.await(5,TimeUnit.SECONDS))
      val started=System.nanoTime()
      assertEquals(intercept[DomainError](a.searchSessionMessages("a",out.sessionId,ContentView(1,None),"archive",None,1)).code,"deadline")
      assert((System.nanoTime()-started)/1000000<3000)
    } finally {
      release.countDown(); blocker.join(5000)
      db.transaction(c => Sql.exec(c,"ALTER ROLE postgres RESET statement_timeout"))
    }
  }}
}
/** The ClickHouse leg: the cases whose parts that storage has (Find within a session; the cases that publish or share wait for slices A3 and A5). */
final class SessionMessageSearchClickHouseTest extends SessionMessageSearchContract(chronicle.storage.clickhouse.ClickHouseAdapter)
