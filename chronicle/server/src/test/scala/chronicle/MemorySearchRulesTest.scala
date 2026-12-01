package chronicle

import chronicle.api.*
import java.util.UUID

/** What the in-memory indexes define for themselves, as the ports leave it to a backend (owner decision Q254): the
  * lexical language `words` and the scores of search, and the archive's ranking with the name its cursors carry
  * ([[MemorySearch]]); and what a time-filtered read does with a stored start that the port's time rule does not
  * place. Of that [[SearchIndex]] leaves one half to the backend (the start a session of the reader's corpus is
  * filtered by: this index refuses the read) and fixes the other (no read fails for any other stored start), which
  * is held here and not in a contract because PostgreSQL's `facets` and `tags` do not keep it (its known deviation,
  * the owner's pending question Q282: [[PostgresSearch]]). In memory only: PostgreSQL's language and ranking are
  * another rule, held by its own suites (McpSearchGuidanceTest, IndexedSearchTest, ArchiveRelevanceTest). What both
  * keep is SearchIndexContract's and ArchiveIndexContract's. */
final class MemorySearchRulesTest extends munit.FunSuite {
  private def withStore(f: ContractStore => Unit): Unit = MemoryAdapter.store(Fixtures.config())(f)
  private val none=SearchFilter(None,None,None,None,Nil)
  private def publish(s: ContractStore,texts: List[String],vectors: List[List[Double]],summary: String="synthetic summary",tags: List[String]=Nil,title: String="synthetic",time: Option[String]=None): UUID = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,time,index))
    val raw=messages.map(value => Wire.encode(Message.codecJson,value).noSpaces).mkString("","\n","\n")
    val receipt=s.archive.ingest("a",base.copy(metadata=base.metadata.copy(title=title,tags=Nil,startedAt=None),messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw)))
    val claim=s.archive.claim(Set(s.config.profile),ClaimScope.Owner("a"),300).get
    assert(s.archive.publish(claim,messages.zip(vectors).map((message,vector) => IndexedChunk(Fragments.split(List(message)).head.copy(sessionId=receipt.sessionId,summary=summary,tags=tags),vector))))
    receipt.sessionId
  }
  private def found(s: ContractStore,text: String): List[(UUID,Double)] = s.search.search("a",SearchQuery(text,SearchMode.Lexical,none,100,0),None).hits.map(hit => hit.session.id -> hit.score)

  test("words: a piece matches a text when every word of the text is a word of its text, summary or tags, folded, unstemmed and without syntax; its score is how many of its words are words of the text") { withStore { s =>
    val phrase=publish(s,List("Copper bridge"),List(List(1.0,0.0,0.0)))
    val separated=publish(s,List("copper narrow BRIDGE copper"),List(List(1.0,0.0,0.0)))
    val tunnel=publish(s,List("copper tunnel"),List(List(1.0,0.0,0.0)),summary="or else",tags=List("ΟΔΟΣ"))
    val plural=publish(s,List("bridges"),List(List(1.0,0.0,0.0)))
    def sessions(text: String): Set[UUID] = found(s,text).map(_._1).toSet
    assertEquals(sessions("copper bridge"),Set(phrase,separated)); assertEquals(sessions("BRIDGE  copper"),Set(phrase,separated),"words, in any order and case")
    assertEquals(sessions("\"copper bridge\""),Set(phrase,separated),"quotes are separators")
    assertEquals(sessions("copper OR tunnel"),Set(tunnel),"OR is the word `or`, which only the third piece's summary holds")
    assertEquals(sessions("copper -tunnel"),Set(tunnel),"a minus is a separator")
    assertEquals(sessions("bridge"),Set(phrase,separated),"no stemming: `bridges` is another word"); assertEquals(sessions("bridges"),Set(plural))
    assertEquals(sessions("οδος"),Set(tunnel),"a tag's words, under the port's fold (a final sigma)")
    assertEquals(sessions("synthetic"),Set(phrase,separated,plural),"a summary's words")
    assertEquals(sessions("!!! --"),Set.empty[UUID],"a text without a word matches nothing"); assertEquals(sessions("").size,4,"the empty text matches every piece")
    assertEquals(found(s,"copper"),List(separated -> 2.0)++List(phrase -> 1.0,tunnel -> 1.0).sortBy(_._1.toString))
    assertEquals(found(s,"").map(_._2).distinct,List(0.0))
  }}

  test("scores: semantic is one less the cosine distance; hybrid adds the reciprocal ranks by distance and, for a piece that matches the text, by lexical score") { withStore { s =>
    val near=publish(s,List("copper"),List(List(1.0,0.0,0.0))); val middle=publish(s,List("bridge bridge"),List(List(1.0,1.0,0.0))); val far=publish(s,List("bridge"),List(List(0.0,1.0,0.0)))
    def scored(mode: SearchMode,text: String): List[(UUID,Double)] = s.search.search("a",SearchQuery(text,mode,none,10,0),Some(List(1.0,0.0,0.0))).hits.map(hit => hit.session.id -> hit.score)
    val semantic=scored(SearchMode.Semantic,"bridge")
    assertEquals(semantic.map(_._1),List(near,middle,far))
    semantic.zip(List(1.0,math.sqrt(0.5),0.0)).foreach { case ((_,score),expected) => assertEqualsDouble(score,expected,1e-12) }
    val hybrid=scored(SearchMode.Hybrid,"bridge").toMap
    assertEqualsDouble(hybrid(near),1.0/61,1e-15); assertEqualsDouble(hybrid(middle),1.0/62+1.0/61,1e-15); assertEqualsDouble(hybrid(far),1.0/63+1.0/62,1e-15)
    assertEquals(scored(SearchMode.Hybrid,"bridge").map(_._1),List(middle,far,near))
  }}

  test("a stored start outside the domain of the port's time rule fails `projection` the time-filtered reads that compare it, those of its corpus whose project and branch it passes, and no other read") { withStore { s =>
    def stored(owner: String,started: String,project: String): UUID = {
      val base=Fixtures.snapshot(); val receipt=s.archive.ingest(owner,base.copy(metadata=base.metadata.copy(startedAt=Some(started),project=Some(project),tags=List("t"))))
      val claim=s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
      assert(s.archive.publish(claim,List(IndexedChunk(Fragments.split(claim.messages.decoded).head.copy(sessionId=receipt.sessionId),List(1.0,0.0,0.0)))))
      receipt.sessionId
    }
    val placed=stored("a","2026-02-03T00:00:00Z","p")
    // The year 0000, and the last instant the JVM has, whose microseconds no Long holds.
    stored("a","0000-01-01T00:00:00Z","q"); stored("a","+1000000000-12-31T23:59:59.999999999Z","q")
    val timed=none.copy(after=Some("2026-01-01T00:00:00Z"))
    def reads(reader: String,filter: SearchFilter): List[() => Any] = SearchMode.all.map(mode => () => s.search.search(reader,SearchQuery("",mode,filter,10,0),Option.when(mode!=SearchMode.Lexical)(List(1.0,0.0,0.0))))++
      List(() => s.search.facets(reader,filter),() => s.search.tags(reader,TagSearchQuery("",filter,None,10)))
    List(timed,none.copy(before=Some("2026-12-31T00:00:00Z")),timed.copy(tags=List("absent"))).foreach(filter => reads("a",filter).foreach(read => assertEquals(intercept[DomainError](read()).code,"projection",filter.toString)))
    // No time bound compares a start, and the filter's project is asked before its times.
    assertEquals(s.search.search("a",SearchQuery("",SearchMode.Lexical,none,10,0),None).total,3)
    assertEquals(s.search.search("a",SearchQuery("",SearchMode.Lexical,timed.copy(project=Some("p")),10,0),None).hits.map(_.session.id),List(placed))
    assertEquals(s.search.facets("a",timed.copy(project=Some("p"))).projects,List(Facet("p",1))); assertEquals(s.search.tags("a",TagSearchQuery("",timed.copy(project=Some("p")),None,10)),List(Facet("t",1)))
    // Another reader's corpus has no such start: its reads answer, as the port requires of every backend (PostgreSQL's
    // facets and tags fail for these too: its known deviation, Q282).
    val other=stored("b","2026-02-03T00:00:00Z","p")
    assertEquals(s.search.search("b",SearchQuery("",SearchMode.Lexical,timed,10,0),None).hits.map(_.session.id),List(other))
    assertEquals(s.search.facets("b",timed).projects,List(Facet("p",1))); assertEquals(s.search.tags("b",TagSearchQuery("",timed,None,10)),List(Facet("t",1)))
    // A bound of that last instant is refused as every bound outside the domain is.
    reads("b",none.copy(after=Some("+1000000000-12-31T23:59:59.999999999Z"))).foreach(read => assertEquals(intercept[DomainError](read()).code,"invalid"))
  }}

  test("a stored start outside the domain that is not of the reader's corpus fails no read: the reader's own unpublished head, a head newer than her publication, a revision her publication replaced, a purged session, another owner's unpublished head and a shared session whose owner's indexing is off") { withStore { s =>
    val outside="0000-01-01T00:00:00Z"; val placed="2026-02-03T00:00:00Z"; val east=List(1.0,0.0,0.0)
    /** A revision with that start: of a new session, or the next one of the session `of` (the session and its head). */
    def ingest(owner: String,started: String,of: Option[(UUID,Int)]=None): IngestReceipt = {
      val base=Fixtures.snapshot()
      s.archive.ingest(owner,base.copy(source=of.fold(base.source)((id,_) => s.headSnapshot(owner,id).source),expectedRevision=of.fold(0)(_._2),metadata=base.metadata.copy(startedAt=Some(started),tags=List("t"))))
    }
    /** Publishes the owner's one queued job, the revision of `receipt`. */
    def publish(owner: String,receipt: IngestReceipt): Unit = {
      val claim=s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
      assertEquals((claim.sessionId,claim.revision),(receipt.sessionId,receipt.revision))
      assert(s.archive.publish(claim,List(IndexedChunk(Fragments.split(claim.messages.decoded).head.copy(sessionId=receipt.sessionId),east))))
    }
    def published(owner: String,started: String,of: Option[(UUID,Int)]=None): UUID = { val receipt=ingest(owner,started,of); publish(owner,receipt); receipt.sessionId }
    val own=published("a",placed)
    val newerHead=published("a",placed)
    val replaced=published("a",outside); published("a",placed,Some((replaced,1)))
    val purged=published("a",outside); s.purge(purged)
    val shared=published("b",outside); ingest("b",outside); s.share("b","a")
    val timed=List(none.copy(after=Some("2026-01-01T00:00:00Z")),none.copy(before=Some("2026-12-31T00:00:00Z")),none.copy(after=Some("2026-01-01T00:00:00Z"),before=Some("2026-12-31T00:00:00Z")))
    def reads(reader: String,filter: SearchFilter): List[() => Any] = SearchMode.all.map(mode => () => s.search.search(reader,SearchQuery("",mode,filter,10,0),Option.when(mode!=SearchMode.Lexical)(east)))++
      List(() => s.search.facets(reader,filter),() => s.search.tags(reader,TagSearchQuery("",filter,None,10)))
    // While b's indexing is on, her published session is of a's corpus, and a's time-filtered reads have to compare its start.
    timed.foreach(filter => reads("a",filter).foreach(read => assertEquals(intercept[DomainError](read()).code,"projection",filter.toString)))
    s.chooseIndexing("b",false)
    ingest("a",outside,Some((newerHead,1))); ingest("a",outside)
    // Each such start is stored, and none is of a's corpus: every read answers, and with what the corpus holds.
    assertEquals(s.headSnapshot("a",newerHead).metadata.startedAt,Some(outside)); assertEquals(s.archive.session("a",shared).indexedRevision,None)
    for(filter <- none::timed) {
      SearchMode.all.foreach { mode =>
        val result=s.search.search("a",SearchQuery("",mode,filter,10,0),Option.when(mode!=SearchMode.Lexical)(east))
        assertEquals((result.hits.map(_.session.id).toSet,result.total),(Set(own,newerHead,replaced),3),s"$mode $filter")
      }
      assertEquals(s.search.facets("a",filter).tags,List(Facet("t",3)),filter.toString); assertEquals(s.search.tags("a",TagSearchQuery("",filter,None,10)),List(Facet("t",3)),filter.toString)
    }
    // b herself, whose indexing is off, and c, who has nothing, are answered too.
    for(reader <- List("b","c"); filter <- timed) {
      assertEquals(s.search.search(reader,SearchQuery("",SearchMode.Lexical,filter,10,0),None).total,0,s"$reader $filter")
      assertEquals(s.search.facets(reader,filter),FacetsResult(Nil,Nil,Nil),s"$reader $filter"); assertEquals(s.search.tags(reader,TagSearchQuery("",filter,None,10)),Nil,s"$reader $filter")
    }
  }}

  test("the archive's ranking: a row's score is the number of pairs of a text operand that is not negated and a leg that selected it, before recency; a relevance cursor carries the score under the rule's name") { withStore { s =>
    val older=publish(s,List("needle amber"),List(List(1.0,0.0,0.0)),title="older",time=Some("2026-01-01T00:00:00Z"))
    val newer=publish(s,List("needle"),List(List(0.0,1.0,0.0)),title="newer",time=Some("2026-02-01T00:00:00Z"))
    val newest=publish(s,List("amber"),List(List(0.0,1.0,0.0)),title="newest",time=Some("2026-03-01T00:00:00Z"))
    def rows(expression: String,limit: Int=100): ArchiveResult = {
      val q=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,true); val parsed=ArchiveExpression.parse(expression)
      s.archiveIndex.browse("a",q,parsed,if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,List(1.0,0.0,0.0))))
    }
    assertEquals(rows("mode:lexical (needle OR amber)").rows.map(_.head.id),List(older,newest,newer),"two operands held, then one each by recency")
    assertEquals(rows("mode:lexical (needle OR NOT amber)").rows.map(_.head.id),List(newer,older),"a negated operand adds nothing")
    assertEquals(rows("mode:hybrid needle").rows.map(_.head.id),List(newer,older,newest),"literal and window are two legs: 2, 2, 1, whatever the distance")
    val cursor=io.circe.parser.parse(new String(java.util.Base64.getUrlDecoder.decode(rows("mode:lexical (needle OR amber)",1).nextCursor.get),java.nio.charset.StandardCharsets.UTF_8)).toOption.get.hcursor
    assertEquals(cursor.get[Int]("version"),Right(4)); assertEquals(cursor.get[String]("ranking"),Right("chronicle-memory/operand-evidence-count/v1"))
    assertEquals(cursor.downField("last").downN(0).as[String],Right("2"))
    assertEquals(s.archiveIndex.ranking,MemorySearch.ranking); assertNotEquals(MemorySearch.ranking.name,PostgresArchiveIndex.ranking.name)
  }}
}
