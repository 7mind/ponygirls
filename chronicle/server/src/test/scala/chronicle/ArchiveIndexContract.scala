package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock,ZoneOffset}
import java.util.{Base64,UUID}
import scala.collection.mutable.ListBuffer

/** What the [[ArchiveIndex]] port fixes, on both stores (slice F8 of the storage ports): the universe and its
  * authorization, the fields and text operands of an expression, the count and its scope, the column orders and their
  * cursors, the evidence of a source search and its budget, one state, and the owners' indexing choices.
  *
  * No case asserts what a backend defines (owner decision Q254): the order of two rows of a relevance-ordered page that a
  * text operand selected, or a score. Of such a page a case asserts what holds under any ranking: its rows, its count and
  * its evidence are the column-ordered page's, its pages repeat and skip nothing, and its cursor names the rule and is
  * refused by any other. PostgreSQL's ranking is held by ArchiveRelevanceTest, the in-memory one by MemorySearchRulesTest.
  *
  * Whole from the PostgreSQL-only suites, their SQL arrangement replaced by the store's hooks: from ArchiveIndexTest the
  * cases named "BG GoodCommunication ..."; from ArchiveSearchTest the seven after them (the last, of the Historian
  * capsules, reads the store's Activity index beside the archive: ContractStore.activity); from
  * ArchivePublishedFormatTest the two named "Blackbox GoodCommunication ...". Each of those suites says of the cases
  * it keeps why PostgreSQL alone has them. The last cases state the port's guarantees. */
abstract class ArchiveIndexContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  private def withStore(f: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(f)
  private val east=List(1.0,0.0,0.0)
  private def snapshot(texts: List[String]): IngestRequest = {
    val original=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map { case (text,index) => Message(s"m$index",None,"user",text,None,index) }
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces).mkString("","\n","\n")
    original.copy(metadata=original.metadata.copy(title="archive row",tags=Nil),messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  private def query(expression: String,sort: ArchiveSort,direction: SortDirection,cursor: Option[String],limit: Int): ArchiveQuery = ArchiveQuery(expression,sort,direction,cursor,limit,false)
  private def vectors(parsed: ParsedArchiveExpression): List[ArchiveVector] = if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(text => ArchiveVector(text,if(text=="west") List(0.0,1.0,0.0) else east))
  private def browse(s: ContractStore,reader: String,q: ArchiveQuery): ArchiveResult = { val parsed=ArchiveExpression.parse(q.expression); s.archiveIndex.browse(reader,q,parsed,vectors(parsed)) }
  /** The vectors a search is given: of the texts its route asks for ([[SearchTexts]]). */
  private def searchVectors(q: ArchiveQuery,parsed: ParsedArchiveExpression): List[ArchiveVector] = SearchTexts.of(q,parsed).map(text => ArchiveVector(text,if(text=="west") List(0.0,1.0,0.0) else east))
  private def cards(s: ContractStore,reader: String,q: ArchiveQuery,budget: ReadBudget=ReadBudget.unrestricted): ArchiveSearchResult = { val parsed=ArchiveExpression.parse(q.expression); s.archiveIndex.sourceSearch(reader,q,parsed,searchVectors(q,parsed),budget) }
  /** Every page of a query from its first, for reader a. */
  private def paged(s: ContractStore,q: ArchiveQuery): List[ArchiveRow] = {
    var cursor=Option.empty[String]; val values=List.newBuilder[ArchiveRow]; var more=true
    while(more) { val page=browse(s,"a",q.copy(cursor=cursor)); values++=page.rows; cursor=page.nextCursor; more=cursor.nonEmpty }
    values.result()
  }
  private def all(s: ContractStore,expression: String,sort: ArchiveSort,direction: SortDirection,limit: Int): List[ArchiveRow] = paged(s,query(expression,sort,direction,None,limit))
  private def claim(s: ContractStore,owner: String): Claim = s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
  /** ArchiveSearchTest's source and publication: one piece a fragment, every vector east unless given. */
  private def source(texts: List[String]): IngestRequest = {
    val base=Fixtures.snapshot()
    base.copy(messages=texts.zipWithIndex.map { (text,index) => Message(s"m$index",None,"user",text,Some("2026-01-01T00:00:00Z"),index) },metadata=base.metadata.copy(title="metadata-only-token",model=Some("model")))
  }
  private def card(expression: String): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
  private def publish(s: ContractStore,owner: String,request: IngestRequest,vector: Int => List[Double]=_ => east,generated: List[String]=Nil): UUID = {
    val out=s.archive.ingest(owner,request); val taken=claim(s,owner)
    assertEquals(taken.sessionId,out.sessionId)
    assert(s.archive.publish(taken,Fragments.split(request.messages).zipWithIndex.map((chunk,index) => IndexedChunk(chunk.copy(sessionId=out.sessionId,tags=generated),vector(index)))))
    out.sessionId
  }
  private def cursorJson(value: String): Json = Wire.parse(new String(Base64.getUrlDecoder.decode(value),UTF_8))
  private def encoded(json: Json): String = Base64.getUrlEncoder.withoutPadding.encodeToString(json.noSpaces.getBytes(UTF_8))
  private def changeCursor(cursor: String)(f: Json => Json): String = encoded(f(cursorJson(cursor)))

  test("a refused first ingest leaves no row in archive browse") { withStore { s =>
    val request=snapshot(List("refused payload"))
    assertEquals(intercept[DomainError](s.archive.ingest("a",request.copy(expectedRevision=1))).code,"conflict")
    assertEquals(browse(s,"a",query("",ArchiveSort.Title,SortDirection.Asc,None,10)).total,0L)
    assertEquals(s.archive.ingest("a",request).revision,1)
  }}

  test("BG GoodCommunication specified: all raw HEAD rows browse by actual message time without publication/profile availability") { withStore { s =>
    val first=snapshot(List("older conversation")); val older=first.copy(messages=first.messages.map(_.copy(timestamp=Some("2026-01-01T00:00:00Z"))),metadata=first.metadata.copy(endedAt=Some("2026-10-26T00:00:00Z")))
    val newer=snapshot(List("newer conversation")).copy(messages=List(Message("m0",None,"user","newer conversation",Some("2026-02-01T00:00:00Z"),0)))
    val newest=s.archive.ingest("a",newer); val oldest=s.archive.ingest("a",older)
    val page=browse(s,"a",query("",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100))
    assertEquals(page.total,2L); assertEquals(page.rows.map(_.head.id),List(newest.sessionId,oldest.sessionId))
    assertEquals(page.rows.map(_.publishedView),List(None,None)); assert(page.rows.forall(_.head.view.generationId.isEmpty))
    assertEquals(page.textScope,ArchiveTextScope.ExactLexical); assertEquals(page.annChunkLimitPerOperand,None)
    assertEquals(page.rows.last.lastTimestamp,Some("2026-01-01T00:00:00Z"))
  }}
  test("BG GoodCommunication specified: exact literals preserve phrase/message boundaries, long words, wildcard characters and Unicode overlap") { withStore { s =>
    val request=snapshot(List("alpha","beta","x"*4090+"Needle Boundary"+"z"*5000,"j"*20000+"longwordneedle"+"j"*1000,"literal %_\\.*","x"*3500+"K"*512+"z"*4000))
    val out=s.archive.ingest("a",request)
    def matches(expression: String): Long = browse(s,"a",query("mode:lexical "+expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,100)).total
    assertEquals(matches("alpha AND beta"),1L)
    assertEquals(matches("\"alpha beta\""),0L)
    assertEquals(matches("\"needle boundary\""),1L)
    assertEquals(matches("longwordneedle"),1L)
    assertEquals(matches(Json.fromString("%_\\.*").noSpaces),1L)
    assertEquals(matches(Json.fromString("k"*512).noSpaces),1L)
    val literal=matches("%_")
    assertEquals(literal,1L)
    assertEquals(browse(s,"b",query("mode:lexical (alpha OR NOT alpha)",ArchiveSort.Title,SortDirection.Asc,None,100)).total,0L)
    assertEquals(s.archive.locateMessage("a",out.sessionId,ContentView(1,None),"m5").position,5)
  }}
  test("BG GoodCommunication specified: full Boolean metadata predicates and user filters never broaden live ACL") { withStore { s =>
    val first=snapshot(List("needlealpha")).copy(metadata=snapshot(List("unused")).metadata.copy(project=Some("ProjectA"),gitBranch=Some("Main"),model=Some("ModelA"),tags=List("work")))
    val visible=s.archive.ingest("a",first)
    s.archive.ingest("b",snapshot(List("needlebeta")))
    def count(expression: String): Long = browse(s,"a",query(expression,ArchiveSort.Title,SortDirection.Asc,None,100)).total
    assertEquals(count("mode:lexical (user:b OR user:a) project:projecta branch:main model:modela tag:WORK"),1L)
    assertEquals(count("mode:lexical (user:b OR needlebeta)"),0L)
    assertEquals(count("mode:lexical NOT (project:other AND needlealpha)"),1L)
    assertEquals(count("mode:lexical NOT project:ProjectA"),0L)
    assertEquals(count("mode:lexical (needlealpha OR NOT needlealpha)"),1L)
    assertEquals(count("mode:lexical needlealpha AND NOT needlealpha"),0L)
    s.share("b","a")
    assertEquals(count("mode:lexical (user:b OR needlealpha)"),2L)
    s.disable("b")
    assertEquals(count("mode:lexical (user:b OR needlealpha)"),1L)
    assertEquals(browse(s,"a",query("user:a",ArchiveSort.Title,SortDirection.Asc,None,100)).rows.head.head.id,visible.sessionId)
  }}
  test("BG GoodCommunication specified: agent predicates partition visible HEADs by identity, including absent subagent IDs") { withStore { s =>
    def ingest(owner: String,subagent: Option[String],title: String,format: SourceFormat) = {
      val base=snapshot(List("agent needle"))
      val raw=Json.obj("parentSession"->Json.fromString("parent"),"title"->Json.fromString(title)).noSpaces+"\n"
      s.archive.ingest(owner,base.copy(source=base.source.copy(format=format,subagentId=subagent),metadata=base.metadata.copy(title=title),files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw)))
    }
    val missing=ingest("a",None,"subagent worker",SourceFormat.Claude)
    val main=ingest("a",None,"subagent helper",SourceFormat.Pi)
    val child=ingest("a",Some("child"),"main session",SourceFormat.Codex)
    ingest("b",Some("private-child"),"main private",SourceFormat.Pi)
    def ids(expression: String): Set[UUID] = all(s,expression,ArchiveSort.Title,SortDirection.Asc,1).map(_.head.id).toSet
    assertEquals(ids("agent:MAIN"),Set(missing.sessionId,main.sessionId))
    assertEquals(ids("agent:subagent"),Set(child.sessionId))
    assertEquals(ids("NOT agent:main"),ids("agent:subagent"))
    assertEquals(ids("NOT agent:subagent"),ids("agent:main"))
    assertEquals(ids("agent:main AND agent:subagent"),Set.empty[UUID])
    assertEquals(ids("agent:main OR agent:subagent"),Set(missing.sessionId,main.sessionId,child.sessionId))
    assertEquals(ids("mode:lexical agent:subagent needle"),Set(child.sessionId))
    assertEquals(ids("agent:main format:claude"),Set(missing.sessionId))
  }}
  test("BG GoodCommunication specified: recorded yolo profiles match exact authorized root claims without relabeling archives") { withStore { s =>
    def ingest(owner: String,root: String) = {
      val base=snapshot(List("profile needle"))
      s.archive.ingest(owner,base.copy(source=base.source.copy(discoveryRootId=root),metadata=base.metadata.copy(title="yolo:Foo",tags=List("yolo-profile:Foo"))))
    }
    val upper=ingest("a","yolo:Foo"); val lower=ingest("a","yolo:foo"); val native=ingest("a","native")
    ingest("b","yolo:Foo")
    def ids(expression: String): Set[UUID] = all(s,expression,ArchiveSort.Title,SortDirection.Asc,1).map(_.head.id).toSet
    assertEquals(ids("yolo-profile:Foo"),Set(upper.sessionId))
    assertEquals(ids("yolo-profile:foo"),Set(lower.sessionId))
    assertEquals(ids("yolo-profile:FOO"),Set.empty[UUID])
    assertEquals(ids("NOT (yolo-profile:Foo OR yolo-profile:foo)"),Set(native.sessionId))
    assertEquals(ids("mode:lexical yolo-profile:Foo needle"),Set(upper.sessionId))
    assertEquals(ids("user:b yolo-profile:Foo"),Set.empty[UUID])
  }}
  test("BG GoodCommunication specified: every global header sort pages with stable UUID ties and nulls last") { withStore { s =>
    (0 until 7).foreach { number =>
      val base=snapshot(List.fill(number+1)("message"))
      s.archive.ingest("a",base.copy(metadata=base.metadata.copy(title=if(number<3) "tie" else s"title-$number",project=if(number%2==0) Some(s"project-$number") else None,gitBranch=Some(s"branch-${7-number}"),model=if(number%3==0) None else Some(s"model-$number"),tags=if(number%3==0) Nil else List(s"tag-$number"))))
    }
    ArchiveSort.all.foreach { sort => List(SortDirection.Asc,SortDirection.Desc).foreach { direction =>
      val complete=browse(s,"a",query("",sort,direction,None,100)).rows
      val pages=all(s,"",sort,direction,2)
      assertEquals(pages.map(_.head.id),complete.map(_.head.id),s"sort=$sort direction=$direction")
      assertEquals(pages.map(_.head.id).distinct.size,7)
    }}
    val first=browse(s,"a",query("",ArchiveSort.Title,SortDirection.Asc,None,2))
    assertEquals(intercept[DomainError](browse(s,"a",query("project:p",ArchiveSort.Title,SortDirection.Asc,first.nextCursor,2))).code,"invalid")
  }}
  // The display projection expands each admitted NUL from one byte to six.
  private val wideMetadataField="\u0000"*8192
  List(ArchiveSort.Title,ArchiveSort.Project,ArchiveSort.Branch,ArchiveSort.Producer,ArchiveSort.Model).foreach { sort =>
    test(s"BG GoodCommunication regression: large stored $sort keys page in transport-sized envelopes in both directions") { withStore { s =>
      val longKey=wideMetadataField
      def metadata(base: Metadata,value: String): Metadata = sort match {
        case ArchiveSort.Title => base.copy(title=value)
        case ArchiveSort.Project => base.copy(project=Some(value))
        case ArchiveSort.Branch => base.copy(gitBranch=Some(value))
        case ArchiveSort.Producer => base.copy(producer=value)
        case ArchiveSort.Model => base.copy(model=Some(value))
        case _ => throw new AssertionError("metadata sort required")
      }
      (0 until 2).foreach { _ =>
        val request=snapshot(List("small message"))
        s.archive.ingest("a",request.copy(metadata=metadata(request.metadata,longKey)))
      }
      List(SortDirection.Asc,SortDirection.Desc).foreach { direction =>
        val first=query("",sort,direction,None,1)
        val page=browse(s,"a",first)
        assert(page.nextCursor.nonEmpty)
        val next=first.copy(cursor=page.nextCursor)
        val envelope=Wire.encode(ClientEnvelope.codecJson,ClientEnvelope(UUID.randomUUID(),Operation.Archive(next))).noSpaces.getBytes(UTF_8)
        assert(envelope.length<=Http.socketFrameBytes,s"sort=$sort direction=$direction envelope=${envelope.length} frame=${Http.socketFrameBytes}")
        assertEquals(all(s,"",sort,direction,1).map(_.head.id),browse(s,"a",first.copy(limit=100)).rows.map(_.head.id))
      }
    }}
  }
  test("BG GoodCommunication specified: referenced archive keys retain their original revision and reject drift, missing anchors and foreign rows") { withStore { s =>
    val original=snapshot(List("first")).copy(metadata=Fixtures.snapshot().metadata.copy(title="a"))
    val first=s.archive.ingest("a",original)
    val secondRequest=snapshot(List("second")); val second=s.archive.ingest("a",secondRequest.copy(metadata=secondRequest.metadata.copy(title="b")))
    val q=query("",ArchiveSort.Title,SortDirection.Asc,None,1)
    val cursor=browse(s,"a",q).nextCursor.get
    s.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=original.metadata.copy(title="z")))
    assertEquals(browse(s,"a",q.copy(cursor=Some(cursor))).rows.head.head.id,second.sessionId)
    def altered(revision: Int,hash: String): String = changeCursor(cursor)(_.mapObject(_.add("last",Json.arr(Json.fromInt(revision),Json.fromString(hash)))))
    val hash=cursorJson(cursor).hcursor.downField("last").as[List[Json]].toOption.get(1).asString.get
    assertEquals(intercept[DomainError](browse(s,"a",q.copy(cursor=Some(altered(2,hash))))).code,"conflict")
    assertEquals(intercept[DomainError](browse(s,"a",q.copy(cursor=Some(altered(99,hash))))).code,"conflict")
    assertEquals(intercept[DomainError](browse(s,"a",q.copy(cursor=Some(altered(1,"0"*64))))).code,"conflict")
    val foreign=s.archive.ingest("b",original.copy(requestId=UUID.randomUUID()))
    val forged=changeCursor(cursor)(_.mapObject(_.add("id",Json.fromString(foreign.sessionId.toString))))
    assertEquals(intercept[DomainError](browse(s,"a",q.copy(cursor=Some(forged)))).code,"conflict")
    s.purge(first.sessionId)
    assertEquals(intercept[DomainError](browse(s,"a",q.copy(cursor=Some(cursor)))).code,"conflict")
  }}
  test("BG GoodCommunication specified: referenced cursor resolution rechecks live group visibility") { withStore { s =>
    val request=snapshot(List("shared"))
    s.archive.ingest("b",request.copy(metadata=request.metadata.copy(title="a")))
    s.archive.ingest("a",snapshot(List("owned")).copy(metadata=request.metadata.copy(title="b")))
    s.share("b","a")
    val q=query("",ArchiveSort.Title,SortDirection.Asc,None,1)
    val cursor=browse(s,"a",q).nextCursor.get
    s.revokeSharing("b","a")
    assertEquals(intercept[DomainError](browse(s,"a",q.copy(cursor=Some(cursor)))).code,"conflict")
  }}
  test("BG GoodCommunication regression: oversized numeric cursor positions are rejected") { withStore { s =>
    (1 to 2).foreach { _ =>
      val request=snapshot(List("timestamp"))
      s.archive.ingest("a",request.copy(metadata=request.metadata.copy(startedAt=Some("2026-01-01T00:00:00Z"))))
    }
    val q=query("",ArchiveSort.LastTimestamp,SortDirection.Asc,None,1)
    val cursor=browse(s,"a",q).nextCursor.get
    val oversized=changeCursor(cursor)(_.mapObject(_.add("last",Json.fromString("1e1000000"))))
    assertEquals(intercept[DomainError](browse(s,"a",q.copy(cursor=Some(oversized)))).code,"invalid")
  }}
  test("BG GoodCommunication specified: stale published ANN and current literal provenance stay separate and immutable") { withStore { s =>
    val original=snapshot(List("antecedent")); val out=s.archive.ingest("a",original)
    val taken=claim(s,"a")
    val chunk=Fragments.split(original.messages).head.copy(sessionId=out.sessionId,tags=List("annotation-work"))
    assert(s.archive.publish(taken,List(IndexedChunk(chunk,List(1.0,0.0,0.0)))))
    val published=s.archive.session("a",out.sessionId).view
    val next=snapshot(List("successor")).copy(source=original.source,expectedRevision=1)
    s.archive.ingest("a",next)
    val semantic=browse(s,"a",query("mode:semantic unrelated",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100)).rows.head
    assertEquals(semantic.head.revision,2); assertEquals(semantic.head.metadata,next.metadata)
    assertEquals(semantic.head.view,ContentView(2,None)); assertEquals(semantic.publishedView,Some(published)); assertEquals(semantic.matchedView,Some(published))
    assertEquals(Wire.encode(ArchiveRow.codecJson,semantic).hcursor.get[Option[String]]("publishedFormat"),Right(Some("ContextAwareProblems")))
    assert(semantic.tags.contains("annotation-work"))
    val hybrid=browse(s,"a",query("successor",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100)).rows.head
    assertEquals(hybrid.matchedView,Some(published))
    assertEquals(browse(s,"a",query("mode:lexical successor",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100)).rows.head.matchedView,Some(ContentView(2,None)))
    assertEquals(s.archive.messages("a",out.sessionId,0,100,semantic.matchedView).messages.head.text,"antecedent")
    assertEquals(s.archive.messages("a",out.sessionId,0,100,hybrid.matchedView).messages.head.text,"antecedent")
  }}

  test("same Archive kernel preserves every field, Boolean mode, order, exact cursor and all-HEAD count scope") { withStore { s =>
    publish(s,"a",source(List("needle amber")))
    s.archive.ingest("a",source(List("amber unindexed")))
    publish(s,"b",source(List("needle private")))
    val bodies=List("","needle","needle AND amber","needle OR amber","NOT needle","NOT NOT needle","NOT (needle OR absent)","needle OR NOT absent","(needle AND project:project) OR amber","user:a tag:synthetic project:project branch:main producer:pi model:model format:pi agent:main status:Complete after:2025-01-01T00:00:00Z before:2027-01-01T00:00:00Z","yolo-profile:missing OR status:Queued","metadata-only-token")
    for(mode <- List("lexical","semantic","hybrid"); body <- bodies; relevance <- List(false,true)) {
      val q=card(s"mode:$mode ($body)".replace("()", "")).copy(limit=1,preferRelevance=relevance)
      val clue=s"$mode $body relevance=$relevance"
      // A search that is not answered by clauses returns the list's page. One that is answered by clauses ranks by
      // another rule, and its pages are ArchiveClauseSearchContract's: on this corpus, where every window holds every
      // piece, it finds the sessions that the list finds and counts as many, in an order of its own (a session that
      // its title and its window both select scores as one that the title alone selects).
      val byClauses=ArchiveClauses.route(q,ArchiveExpression.parse(q.expression))!=ClauseRoute.Statements
      var cursor=Option.empty[String]; var more=true; var seen=List.empty[UUID]
      while(more) {
        val current=q.copy(cursor=cursor)
        val actual=cards(s,"a",current)
        if(byClauses) assertEquals(actual.page.total,browse(s,"a",q).total,clue) else assertEquals(actual.page,browse(s,"a",current),clue)
        assertEquals(actual.evidence.map(_.sessionId),actual.page.rows.map(_.head.id))
        assert(actual.evidence.forall(_.matches.size<=ArchiveSearchPolicy.maximumMatches))
        seen++=actual.page.rows.map(_.head.id); cursor=actual.page.nextCursor; more=cursor.nonEmpty
      }
      assertEquals(seen.distinct,seen)
      if(byClauses) assertEquals(seen.toSet,paged(s,q).map(_.head.id).toSet,clue)
    }
    for(sort <- ArchiveSort.all; direction <- List(SortDirection.Asc,SortDirection.Desc)) {
      val q=card("mode:lexical (needle OR amber)").copy(sort=sort,direction=direction,preferRelevance=false,limit=1)
      val first=cards(s,"a",q); assertEquals(first.page,browse(s,"a",q))
      assertEquals(cards(s,"a",q.copy(cursor=first.page.nextCursor)).page,browse(s,"a",q.copy(cursor=first.page.nextCursor)))
    }
  }}
  test("positive literal evidence is query-local exact original UTF8, including expansion, contextual sigma and huge late matches") { withStore { s =>
    val text="x"*(2*ArchiveProjection.fragmentBytes)+"🙂İΣΑ ΟΣ K e\u0301 late-needle %_\\ end"
    val out=s.archive.ingest("a",source(List(text)))
    val suffix=text.indexOf("🙂")
    val cases=List("i"->"İ","\u0307"->"İ","i\u0307"->"İ","σ"->"Σ","ος"->"ΟΣ","ς"->"Σ","k"->"K","🙂"->"🙂","e\u0301"->"e\u0301","late-needle"->"late-needle","%_\\"->"%_\\")
    cases.foreach { (literal,expected) =>
      val result=cards(s,"a",card("mode:lexical "+Json.fromString(literal).noSpaces))
      assertEquals(result.page.total,1L,literal)
      val evidence=result.evidence.head.matches.head
      assertEquals(evidence.kind,ArchiveMatchKind.Literal); assertEquals(evidence.view,ContentView(1,None))
      assert(evidence.span.start>=text.take(suffix).getBytes(UTF_8).length)
      val bytes=text.getBytes(UTF_8)
      assertEquals(new String(bytes.slice(evidence.span.start,evidence.span.end),UTF_8),expected,literal)
      val context=s.archive.readMessageContext("a",out.sessionId,evidence.view,evidence.span,4,4)
      assertEquals(context.anchor.start,evidence.span.start)
    }
  }}
  test("metadata-only, metadata-text-only and negative-only branches never fabricate first-chunk evidence") { withStore { s =>
    publish(s,"a",source(List("unrelated source")))
    List("project:project","mode:lexical metadata-only-token","mode:lexical NOT absent","mode:semantic (project:project OR NOT absent)").foreach { expression =>
      val result=cards(s,"a",card(expression))
      assertEquals(result.page.total,1L); assertEquals(result.evidence.head.matches,Nil)
    }
    val double=cards(s,"a",card("mode:lexical NOT NOT unrelated"))
    assertEquals(double.evidence.head.matches.head.operand,"unrelated")
  }}
  test("semantic witnesses come from exact retained candidates, not first chunks, and coexist with a newer HEAD pin") { withStore { s =>
    val original=source(List("first irrelevant chunk","selected semantic chunk"))
    // The first piece far from every query vector, the second at it.
    val id=publish(s,"a",original,index => if(index==0) List(-1.0,0.0,0.0) else east)
    val published=s.archive.session("a",id).view
    s.archive.ingest("a",source(List("new HEAD needle")).copy(source=original.source,expectedRevision=1))
    val result=cards(s,"a",card("needle"))
    assertEquals(result.page.rows.head.matchedView,Some(published))
    val matches=result.evidence.head.matches
    assert(matches.nonEmpty); assert(matches.forall(_.kind==ArchiveMatchKind.Semantic)); assert(matches.forall(_.view==published))
    assertEquals(matches.head.span.messageId,"m1")
    assertEquals(s.archive.messages("a",id,0,10,Some(matches.head.view)).messages(1).text,"selected semantic chunk")
    val literal=cards(s,"a",card("mode:lexical needle"))
    assertEquals((literal.page.rows.head.matchedView,literal.evidence.head.matches.head.kind,literal.evidence.head.matches.head.view),(Some(ContentView(2,None)),ArchiveMatchKind.Literal,ContentView(2,None)))
    s.retire(published.generationId.get)
    assertEquals(intercept[DomainError](cards(s,"a",card("mode:semantic needle"))).code,"indexed-view-retired")
  }}
  test("same-session candidate ACL is applied before LIMIT, and source delivery rechecks live sharing and enabled owners") { withStore { s =>
    publish(s,"b",source(List("private vector")))
    assertEquals(cards(s,"a",card("mode:semantic needle")).page.total,0L)
    s.share("b","a")
    assertEquals(cards(s,"a",card("mode:semantic needle")).page.total,1L)
    s.revokeSharing("b","a")
    assertEquals(cards(s,"a",card("mode:semantic needle")).page.total,0L)
    s.disable("b")
    assertEquals(intercept[DomainError](cards(s,"b",card("mode:semantic needle"))).code,"unauthorized")
  }}
  test("page and semantic witness remain in one state across a publication made while the read is charged") { withStore { s =>
    val original=source(List("old immutable evidence"))
    val id=publish(s,"a",original)
    val pinned=s.archive.session("a",id).view
    var switched=false
    val caller=ReadBudget.admitted(new ReadAdmission {
      def consume(bytes: Long): Unit = {
        assert(bytes>=0)
        if(!switched) {
          switched=true
          val updated=source(List("new publication")).copy(source=original.source,expectedRevision=1)
          publish(s,"a",updated)
        }
      }
    })
    val result=cards(s,"a",card("mode:semantic needle"),caller)
    assert(switched)
    assertEquals(result.page.rows.head.head.view,ContentView(1,None))
    assertEquals(result.evidence.head.matches.head.view,pinned)
    assertEquals(s.archive.session("a",id).view.revision,2)
    assertEquals(s.archive.messages("a",id,0,10,Some(pinned)).messages.head.text,"old immutable evidence")
  }}
  test("Historian capsules use generic HEAD search, current publication, activity metadata and live ACL filtering") { withStore { s =>
    val original=HistorianFixtures.snapshot(); val out=s.archive.ingest("a",original)
    val privateSource=s.archive.ingest("b",original.copy(requestId=UUID.randomUUID()))
    val expression="mode:lexical format:HiStOrIaN producer:Historian capsule"
    val initial=cards(s,"a",card(expression))
    assertEquals(initial.page.rows.map(_.head.id),List(out.sessionId)); assertEquals(initial.page.total,1L)
    assertEquals(initial.page.rows.head.head.source,original.source)
    assertEquals(initial.evidence.head.matches.head.span.messageId,"episode")
    assertEquals(s.archive.messages("a",out.sessionId,0,100,Some(ContentView(1,None))).messages,original.messages)
    val taken=claim(s,"a")
    assert(s.archive.publishProblems(taken,ProblemPublicationFixtures.oneProblem(taken)))
    val published=cards(s,"a",card("mode:semantic format:historian capsule"))
    assertEquals(published.page.rows.map(_.head.id),List(out.sessionId))
    assertEquals(published.evidence.head.matches.head.kind,ArchiveMatchKind.Semantic)
    val revised=HistorianFixtures.next(original); val updated=s.archive.ingest("a",revised)
    assertEquals(updated.sessionId,out.sessionId)
    val head=cards(s,"a",card(expression+" succeeded"))
    assertEquals(head.page.rows.map(_.head.id),List(out.sessionId)); assertEquals(head.page.rows.head.head.revision,2)
    // The store's Activity index, its reads judged at the store's present.
    val activity=s.activity(ActivityClaimOrderView.default,Clock.fixed(s.now,ZoneOffset.UTC))
    val jobs=ActivityJobsQuery(None,ActivityJobScope.Current,"format:historian",ActivityJobSort.JobId,SortDirection.Asc,None,100)
    assertEquals(activity.jobs("a",jobs).jobs.map(_.job.id),List(updated.jobId))
    assertEquals(activity.jobs("b",jobs).jobs.map(_.job.id),List(privateSource.jobId))
    s.share("b","a")
    assertEquals(cards(s,"a",card(expression)).page.total,2L)
    assertEquals(activity.jobs("a",jobs).jobs.map(_.job.id),List(updated.jobId))
    s.revokeSharing("b","a")
    assertEquals(cards(s,"a",card(expression)).page.total,1L)
  }}

  test("Antigravity CLI revisions share one source and the format filter separates it from another producer") { withStore { s =>
    val initial=snapshot(List("common synthetic agy prompt"))
    val agy=initial.copy(source=initial.source.copy(format=SourceFormat.AntigravityCli))
    val first=s.archive.ingest("a",agy)
    val other=s.archive.ingest("a",initial.copy(requestId=UUID.randomUUID()))
    assertNotEquals(first.sessionId,other.sessionId)
    val revised=snapshot(List("revised synthetic agy prompt")).copy(source=agy.source,expectedRevision=1)
    val update=s.archive.ingest("a",revised)
    assertEquals(update.sessionId,first.sessionId)
    val found=cards(s,"a",card("mode:lexical format:antigravitycli revised"))
    assertEquals(found.page.rows.map(row => (row.head.id,row.head.revision,row.head.source)),List((first.sessionId,2,agy.source)))
    assertEquals(found.evidence.flatMap(_.matches).map(_.span.messageId),revised.messages.map(_.id))
    assertEquals(browse(s,"a",query("format:pi",ArchiveSort.Title,SortDirection.Asc,None,10)).rows.map(_.head.id),List(other.sessionId))
  }}

  private def format(s: ContractStore,reader: String): ArchiveResult = s.archiveIndex.browse(reader,ArchiveQuery("",ArchiveSort.Title,SortDirection.Asc,None,10,false),ArchiveExpression.parse(""),Nil)
  test("Blackbox GoodCommunication: published format survives queued running and failed same-revision replacement independently of job state") { withStore { s =>
    val archive=s.archive; val catalog=s.catalog
    val original=Fixtures.snapshot(); val receipt=archive.ingest("a",original)
    val initial=archive.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(archive.publish(initial,Nil))
    def row: ArchiveRow = format(s,"a").rows.head
    val published=row.publishedView.get
    assertEquals(published.revision,row.head.revision)
    assertEquals(row.publishedFormat,Some(PassageFormat.ContextAwareProblems)); assertEquals(row.headJob.map(_.state),Some(JobState.Complete))
    s.rebuild("a")
    assertEquals(row.publishedView,Some(published)); assertEquals(row.publishedFormat,Some(PassageFormat.ContextAwareProblems))
    assertEquals(row.headJob.map(_.state),Some(JobState.Queued))
    (1 to 5).foreach { _ =>
      val taken=archive.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
      assertEquals(taken.profile,catalog.preferred.profile)
      assertEquals(row.headJob.map(_.state),Some(JobState.Running)); assertEquals(row.publishedFormat,Some(PassageFormat.ContextAwareProblems))
      archive.fail(taken,"synthetic-model-failure")
    }
    assertEquals(row.headJob.map(_.state),Some(JobState.Failed)); assertEquals(row.publishedView,Some(published))
    assertEquals(row.publishedFormat,Some(PassageFormat.ContextAwareProblems))
    s.rebuild("a")
    val replacement=archive.claim(catalog.knownProfiles,ClaimScope.Owner("a"),300).get
    assert(archive.publishProblems(replacement,ProblemPublicationFixtures.oneProblem(replacement)))
    assertEquals(row.headJob.map(_.state),Some(JobState.Complete)); assertEquals(row.publishedFormat,Some(PassageFormat.ContextAwareProblems))
    assertNotEquals(row.publishedView,Some(published))
    assertEquals(intercept[DomainError](archive.passages("a",receipt.sessionId,0,100,Some(published))).code,"indexed-view-retired")
    assertEquals(s.headSnapshot("a",receipt.sessionId),original)
  }}
  test("Blackbox GoodCommunication: the published format is read from the stored generation, a leftover old-format label fails the projection, and live ACL controls its visibility") { withStore { s =>
    val archive=s.archive
    val request=Fixtures.snapshot(); val receipt=archive.ingest("a",request)
    val unindexed=format(s,"a").rows.head
    assertEquals(unindexed.publishedView,None); assertEquals(unindexed.publishedFormat,None)
    assert(archive.publish(claim(s,"a"),Nil))
    val published=format(s,"a").rows.head.publishedView.get
    s.share("a","b")
    assertEquals(format(s,"b").rows.head.publishedFormat,Some(PassageFormat.ContextAwareProblems))
    s.leftover(published.generationId.get)(assertEquals(intercept[DomainError](format(s,"a")).code,"projection"))
    archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    val pending=format(s,"a").rows.head
    assertEquals(pending.publishedView,Some(published)); assertEquals(pending.publishedFormat,Some(PassageFormat.ContextAwareProblems))
    s.revokeSharing("a","b")
    assertEquals(format(s,"b").total,0L)
    s.share("a","b"); s.disable("b")
    assertEquals(format(s,"b").total,0L)
    assertEquals(archive.messages("a",receipt.sessionId,0,100,Some(published)).view,published)
  }}

  // The port's guarantees.
  test("every column orders a page as the port says, a row's tags are in the port's order, and a field means what the port says of the row") { withStore { s =>
    val titles=List("Zeta","alpha","Alpha","\ufffd high","\ud800\udc00 beyond","ΟΔΟΣ","οδος","éclair","e\u0301clair")
    titles.zipWithIndex.foreach { (title,index) =>
      val base=snapshot(List.fill(index%3+1)("message"))
      val metadata=base.metadata.copy(title=title,project=Option.when(index%2==0)(s"Pro${title.take(2)}"),gitBranch=Option.when(index%3!=0)(new java.lang.StringBuilder(title).reverse.toString),model=Option.when(index%4!=1)(s"M$index"),
        producer=if(index%2==0) "Pi" else "pi",tags=if(index%3==0) Nil else List("Tag","tag","TAG","\ud800\udc00","\ufffd",s"t$index"))
      s.archive.ingest("a",base.copy(metadata=metadata,messages=base.messages.map(_.copy(timestamp=Option.when(index%4!=0)(f"2026-01-0${index+1}T00:00:00Z")))))
    }
    val everything=browse(s,"a",query("",ArchiveSort.Title,SortDirection.Asc,None,100)).rows
    assertEquals(everything.size,titles.size)
    everything.foreach(row => assertEquals(row.tags,ArchiveRows.tags(row.tags),row.head.metadata.title))
    assertEquals(everything.find(_.head.metadata.title=="alpha").get.tags,List("t1","TAG","Tag","tag","\ufffd","\ud800\udc00"),"by fold, then by tag, both by code point")
    for(sort <- ArchiveSort.all; direction <- List(SortDirection.Asc,SortDirection.Desc)) {
      val page=browse(s,"a",query("",sort,direction,None,100)).rows
      assertEquals(page.map(_.head.id),everything.sorted(using ArchiveRows.ordering(sort,direction)).map(_.head.id),s"$sort $direction")
      assertEquals(all(s,"",sort,direction,2).map(_.head.id),page.map(_.head.id),s"$sort $direction paged")
    }
    assertEquals(everything.map(row => TextFold.fold(row.head.metadata.title)),List("alpha","alpha","e\u0301clair","zeta","éclair","οδος","οδος","\ufffd high","\ud800\udc00 beyond"),"titles by the code points of their folds")
    List("tag:TAG","tag:t4","project:proze","project:PROΟΔ","branch:ΣΟΔΟ","producer:PI","model:m3","format:PI","agent:main","status:queued","status:unscheduled","after:2026-01-03T00:00:00Z","before:2026-01-03T00:00:00Z",
      "NOT tag:tag","tag:tag AND NOT project:proal","user:a OR user:b","producer:pi AND (model:m0 OR NOT after:2026-01-05T00:00:00Z)").foreach { expression =>
      val parsed=ArchiveExpression.parse(expression).expression
      val result=browse(s,"a",query(expression,ArchiveSort.Title,SortDirection.Asc,None,100))
      val expected=everything.filter(row => parsed.evaluate(_ => false,ArchiveRows.holds(_,row)))
      assertEquals(result.rows.map(_.head.id),expected.map(_.head.id),expression); assertEquals(result.total,expected.size.toLong,expression)
    }
    assertEquals(browse(s,"a",query("tag:TAG",ArchiveSort.Title,SortDirection.Asc,None,100)).total,6L)
    def total(expression: String): Long = browse(s,"a",query(expression,ArchiveSort.Title,SortDirection.Asc,None,100)).total
    // In the cases' own values: a row without a key is last in both directions, and rows of one key are in the order of their ids in both.
    for(direction <- List(SortDirection.Asc,SortDirection.Desc)) {
      val byProject=browse(s,"a",query("",ArchiveSort.Project,direction,None,100)).rows
      assertEquals(byProject.map(_.head.metadata.project.nonEmpty),List.fill(5)(true)++List.fill(4)(false),direction.toString)
      assertEquals(byProject.drop(5).map(_.head.id.toString),byProject.drop(5).map(_.head.id.toString).sorted,direction.toString)
      val alphas=browse(s,"a",query("",ArchiveSort.Title,direction,None,100)).rows.filter(row => TextFold.fold(row.head.metadata.title)=="alpha").map(_.head.id.toString)
      assertEquals(alphas,alphas.sorted,direction.toString); assertEquals(alphas.size,2)
    }
    // An operand is folded as the stored text is, nothing in it is a wildcard, and the owner is compared exactly.
    assertEquals(total("mode:lexical MESSAGE"),9L); assertEquals(total("mode:lexical ΟΔΟΣ"),2L)
    assertEquals(total("mode:lexical \"m_ssage\""),0L); assertEquals(total("mode:lexical \"mes%\""),0L)
    assertEquals(total("user:a"),9L); assertEquals(total("user:A"),0L)
    // A purged session leaves the archive.
    s.purge(everything.head.head.id)
    assertEquals(browse(s,"a",query("",ArchiveSort.Title,SortDirection.Asc,None,100)).rows.map(_.head.id),everything.drop(1).map(_.head.id))
  }}
  /** A session of reader a with the tags `own` in its metadata, published with one piece a message: the pieces carry
    * `generated` between them, in the order given, each at most as many as a piece may (ProblemPassages.maximumTags). */
  private def tagged(s: ContractStore,title: String,own: List[String],generated: List[String]): UUID = {
    val groups=generated.grouped(ProblemPassages.maximumTags).toList
    val base=source(List.tabulate(groups.size.max(1))(piece => s"needle $title piece $piece"))
    val request=base.copy(metadata=base.metadata.copy(title=title,tags=own))
    val out=s.archive.ingest("a",request); val taken=claim(s,"a")
    assertEquals(taken.sessionId,out.sessionId)
    val pieces=Fragments.split(request.messages)
    assertEquals(pieces.size,groups.size.max(1),"one piece a message")
    assert(s.archive.publish(taken,pieces.zipWithIndex.map((chunk,piece) => IndexedChunk(chunk.copy(sessionId=out.sessionId,tags=groups.lift(piece).getOrElse(Nil)),east))))
    out.sessionId
  }
  test("a row carries the first 32 of its session's tags in the port's order, on a page of the list and of a search; tag: selects a session by any of its tags, also one its row does not show, and the order by Tags is by the session's first tag") { withStore { s =>
    assertEquals(ArchiveRows.shownTags,32,"the port's number, of every store")
    // The web's bound (web/src/row-tags.ts) is held to the same file by web/tests/row-tags.test.ts.
    assertEquals(Wire.parse(java.nio.file.Files.readString(java.nio.file.Path.of("tests/archive-row-tags.json"))).hcursor.get[Int]("shownTags"),Right(ArchiveRows.shownTags),"the bound the web is held to")
    def numbered(name: String,numbers: Range): List[String] = numbers.map(number => f"$name-$number%02d").toList
    // Forty tags: three of the metadata and thirty-seven generated ones, given to the pieces from the last to the first.
    // In the port's order: Kiwi-00, kiwi-00, kiwi-01 to kiwi-37, zulu. The row shows the first 32, up to kiwi-30.
    // A fourth tag of the metadata, kiwi-05, is a generated one too: among the first 32, and in the list once.
    val ownOfLong=List("zulu","kiwi-00","Kiwi-00","kiwi-05"); val generatedOfLong=numbered("kiwi",1 to 37).reverse
    val long=tagged(s,"long",ownOfLong,generatedOfLong)
    val shownOfLong=List("Kiwi-00","kiwi-00")++numbered("kiwi",1 to 30)
    val hiddenOfLong=numbered("kiwi",31 to 37):+"zulu"
    assertEquals(ArchiveRows.tags(ownOfLong++generatedOfLong),shownOfLong++hiddenOfLong,"the case's own values, in the port's order")
    val apple=tagged(s,"apple",List("apple"),Nil)
    val between=tagged(s,"between",Nil,List("kiwi-15"))
    val exact=tagged(s,"exact",Nil,numbered("melon",0 to 31).reverse)
    val over=tagged(s,"over",List("nectar-32"),numbered("nectar",0 to 31))
    val untagged=tagged(s,"untagged",Nil,Nil)
    val shown=Map(long -> shownOfLong,apple -> List("apple"),between -> List("kiwi-15"),exact -> numbered("melon",0 to 31),over -> numbered("nectar",0 to 31),untagged -> Nil)
    assertEquals(shown.values.map(_.size).max,32)
    def list(expression: String,sort: ArchiveSort=ArchiveSort.Tags,direction: SortDirection=SortDirection.Asc): ArchiveResult = browse(s,"a",query(expression,sort,direction,None,100))
    // What a row carries, on a page of the list and on a page of a search.
    val listed=list("")
    // Each tag once, also the one that the metadata and a piece both carry: the row is the first 32 of the session's
    // list, not what is left of the first 32 stored values.
    val tagsOfLong=listed.rows.find(_.head.id==long).map(_.tags).getOrElse(Nil)
    assertEquals((tagsOfLong.size,tagsOfLong.distinct.size,tagsOfLong.count(_=="kiwi-05")),(32,32,1),s"the row of the session whose metadata and pieces both carry kiwi-05: $tagsOfLong")
    assertEquals(listed.rows.map(row => row.head.metadata.title -> row.tags),listed.rows.map(row => row.head.metadata.title -> shown(row.head.id)),"the list")
    assertEquals(listed.rows.size,shown.size)
    val searched=cards(s,"a",ArchiveQuery("",ArchiveSort.Tags,SortDirection.Asc,None,10,false))
    assertEquals(searched.page,listed,"a search's page is the list's")
    // The head keeps its metadata's tags, all of them as they are stored, also the one the row does not show.
    assert(ownOfLong.contains("zulu") && !tagsOfLong.contains("zulu"))
    for((page,where) <- List(listed -> "the list",searched.page -> "a search"))
      assertEquals(page.rows.find(_.head.id==long).map(_.head.metadata.tags),Some(ownOfLong),s"the head's metadata keeps its tags, $where")
    // With a text operand, in every mode: each statement of a store carries the same list.
    List("needle","mode:semantic needle","mode:lexical needle","needle AND tag:zulu").foreach { expression =>
      val rows=list(expression).rows
      assertEquals(rows.find(_.head.id==long).map(_.tags),Some(shownOfLong),expression)
      assertEquals(cards(s,"a",card(expression)).page.rows.find(_.head.id==long).map(_.tags),Some(shownOfLong),s"$expression, searched")
    }
    // tag: reads all of a session's tags: a tag beyond the 32nd selects the session, whose row does not show it.
    (hiddenOfLong.map(_ -> long)++List("KIWI-37" -> long,"Zulu" -> long,"nectar-32" -> over)).foreach { (tag,session) =>
      val found=list(s"tag:$tag")
      assertEquals((found.rows.map(_.head.id),found.total),(List(session),1L),tag)
      assert(!found.rows.head.tags.exists(TextFold.same(_,tag)),s"the row shows $tag")
      assertEquals(cards(s,"a",card(s"tag:$tag")).page.rows.map(_.head.id),List(session),s"$tag, searched")
      assertEquals(list(s"NOT tag:$tag").rows.map(_.head.id).toSet,shown.keySet-session,s"NOT $tag")
    }
    assertEquals(list("tag:kiwi-15").rows.map(_.head.id),List(long,between),"a tag that one row shows and that is another's only one")
    // The port's rule of the field is of the session's whole list, of which the row is the start.
    val rowOfLong=listed.rows.find(_.head.id==long).get
    assert(!ArchiveRows.holds(ArchivePredicate.Tag("zulu"),rowOfLong) && ArchiveRows.holds(ArchivePredicate.Tag("zulu"),rowOfLong.copy(tags=shownOfLong++hiddenOfLong)))
    // The order by Tags is by the session's first tag, which its row shows: a session with more tags than a row
    // carries stands where its first tag does, and one without a tag last in both directions.
    val ascending=List(apple,long,between,exact,over,untagged)
    assertEquals(listed.rows.map(_.head.id),ascending,"ascending")
    assertEquals(list("",ArchiveSort.Tags,SortDirection.Desc).rows.map(_.head.id),ascending.init.reverse:+untagged,"descending")
    for(direction <- List(SortDirection.Asc,SortDirection.Desc)) {
      val page=list("",ArchiveSort.Tags,direction).rows
      assertEquals(page.map(_.head.id),page.sorted(using ArchiveRows.ordering(ArchiveSort.Tags,direction)).map(_.head.id),s"$direction, by the port's ordering of the rows returned")
      assertEquals(all(s,"",ArchiveSort.Tags,direction,1).map(row => row.head.id -> row.tags),page.map(row => row.head.id -> row.tags),s"$direction, a row a page")
    }
    assertEquals(ArchiveRows.key(ArchiveSort.Tags,rowOfLong),Some(ArchiveRows.Key.Text("kiwi-00")))
  }}
  test("beside a term of several items, tag: selects a session by a tag its row does not show and NOT tag: leaves it out, in every mode; the rows carry the first 32 of their sessions' tags") { withStore { s =>
    def numbered(name: String,numbers: Range): List[String] = numbers.map(number => f"$name-$number%02d").toList
    // Every piece of `tagged` holds «needle» and «piece»: typed together they are one term of two items, which every
    // session here holds in one piece.
    val term="needle piece"
    assertEquals(ArchiveExpression.parse(term).terms.map(_.items),List(List("needle","piece")))
    // Forty tags, of which the row shows kiwi-01 to kiwi-32; thirty-three; exactly thirty-two; one.
    val ownOfLong=List("zulu","yam"); val generatedOfLong=numbered("kiwi",1 to 38).reverse
    val long=tagged(s,"long",ownOfLong,generatedOfLong)
    val over=tagged(s,"over",List("nectar-32"),numbered("nectar",0 to 31))
    val exact=tagged(s,"exact",Nil,numbered("melon",0 to 31).reverse)
    val few=tagged(s,"few",List("apple"),Nil)
    val whole=Map(long -> ArchiveRows.tags(ownOfLong++generatedOfLong),over -> ArchiveRows.tags("nectar-32"::numbered("nectar",0 to 31)),exact -> numbered("melon",0 to 31),few -> List("apple"))
    val shown=whole.view.mapValues(ArchiveRows.shown).toMap
    assertEquals((whole(long).size,shown(long),whole(over).size,shown(over).size),(40,numbered("kiwi",1 to 32),33,32))
    val hidden=List("zulu" -> long,"yam" -> long,"kiwi-33" -> long,"KIWI-38" -> long,"nectar-32" -> over)
    for((tag,session) <- hidden) assert(!shown(session).exists(TextFold.same(_,tag)) && whole(session).exists(TextFold.same(_,tag)),s"$tag is a tag of its session that the row does not show")
    def list(expression: String): ArchiveResult = browse(s,"a",query(expression,ArchiveSort.Tags,SortDirection.Asc,None,100))
    def tagsOf(rows: List[ArchiveRow]): List[(UUID,List[String])] = rows.map(row => row.head.id -> row.tags)
    // The term alone selects the four sessions in every mode, each row with the first 32 of its tags.
    val modes=List("","mode:semantic ","mode:lexical ")
    for(mode <- modes) {
      val rows=list(mode+term).rows
      assertEquals(rows.map(_.head.id).toSet,whole.keySet,mode+term)
      assertEquals(tagsOf(rows),rows.map(row => row.head.id -> shown(row.head.id)),mode+term)
    }
    // tag: beside the term, before it, inside its run and after a written AND: the session's whole list decides.
    val forms=List[String => String](tag => s"$term tag:$tag",tag => s"tag:$tag $term",tag => s"needle tag:$tag piece",tag => s"$term AND tag:$tag")
    for((tag,session) <- hidden; mode <- modes; form <- forms) {
      val expression=mode+form(tag)
      val found=list(expression)
      assertEquals((tagsOf(found.rows),found.total),(List(session -> shown(session)),1L),expression)
      assertEquals(tagsOf(cards(s,"a",card(expression)).page.rows),List(session -> shown(session)),s"$expression, searched")
    }
    // NOT tag: leaves that session out and no other.
    for((tag,session) <- hidden; mode <- modes) {
      val expression=s"$mode$term NOT tag:$tag"
      val rest=list(expression).rows
      assertEquals(rest.map(_.head.id).toSet,whole.keySet-session,expression)
      assertEquals(tagsOf(rest),rest.map(row => row.head.id -> shown(row.head.id)),expression)
      assertEquals(cards(s,"a",card(expression)).page.rows.map(_.head.id).toSet,whole.keySet-session,s"$expression, searched")
    }
  }}
  test("a stored start that the time rule of search does not place is to the archive the instant the JVM reads of it: a head whose last timestamp it is is listed, ordered and bounded by that instant, for its owner, for a reader it is shared with and beside a reader of another corpus, and no page fails") { withStore { s =>
    // The year 0000 and a year with a sign, an offset of 16 hours or more, a second 60 with a fraction, the last instant of
    // the JVM: starts that a release before the start's domain stored (ContractStore.ingestLegacy).
    val unplaced=List("0000-01-01T00:00:00Z","+10000-01-01T00:00:00Z","-0001-01-01T00:00:00Z","2026-01-01T00:00:00+17:00","2026-01-01T00:00:00-16:00","2026-02-03T23:59:60.5Z","+1000000000-12-31T23:59:59.999999999Z")
    def head(started: Option[String],title: String,ended: Option[String]=None,time: Option[String]=None): IngestRequest = {
      val base=snapshot(List("legacy start"))
      base.copy(metadata=base.metadata.copy(title=title,startedAt=started,endedAt=ended),messages=base.messages.map(_.copy(timestamp=time)))
    }
    // Heads whose last timestamp is such a start (no message has a time, the metadata no end), the first of them published.
    val legacy=unplaced.zipWithIndex.map { (text,index) =>
      val request=head(Some(text),s"legacy $index"); val id=s.ingestLegacy("a",request).sessionId
      if(index==0) { val taken=claim(s,"a"); assertEquals(taken.sessionId,id); assert(s.archive.publish(taken,Fragments.split(request.messages).map(chunk => IndexedChunk(chunk.copy(sessionId=id),east)))) }
      id -> text
    }
    // Such a start under a message's time and under an end: the last timestamp is the message's, and the end's.
    val messaged=s.ingestLegacy("a",head(Some(unplaced.head),"messaged",time=Some("2026-03-01T00:00:00Z"))).sessionId
    val ended=s.ingestLegacy("a",head(Some(unplaced.head),"ended",ended=Some("2026-04-01T00:00:00Z"))).sessionId
    val placed=s.archive.ingest("a",head(Some("2026-02-03T00:00:00Z"),"placed")).sessionId
    val untimed=s.archive.ingest("a",head(None,"untimed")).sessionId
    val other=s.archive.ingest("b",head(Some("2026-05-01T00:00:00Z"),"other")).sessionId
    s.ingestLegacy("b",head(Some(unplaced(3)),"other legacy"))
    s.share("a","c")
    val everything=browse(s,"a",query("",ArchiveSort.Title,SortDirection.Asc,None,100)).rows
    assertEquals(everything.map(_.head.id).toSet,legacy.map(_._1).toSet++Set(messaged,ended,placed,untimed))
    def last(id: UUID): Option[String] = everything.find(_.head.id==id).get.lastTimestamp
    legacy.foreach((id,text) => assertEquals(last(id),Some(java.time.Instant.parse(text).toString),text))
    assertEquals((last(messaged),last(ended),last(placed),last(untimed)),(Some("2026-03-01T00:00:00Z"),Some("2026-04-01T00:00:00Z"),Some("2026-02-03T00:00:00Z"),None))
    everything.filter(row => legacy.exists(_._1==row.head.id)).foreach(row => assertEquals(row.head.metadata.startedAt,legacy.toMap.get(row.head.id),"the start as it is stored"))
    // Ordered by the last timestamp in both directions, whole and in pages of two; the same rows for the reader a's sessions are shared with.
    for(direction <- List(SortDirection.Asc,SortDirection.Desc)) {
      val page=browse(s,"a",query("",ArchiveSort.LastTimestamp,direction,None,100))
      assertEquals(page.rows.map(_.head.id),everything.sorted(using ArchiveRows.ordering(ArchiveSort.LastTimestamp,direction)).map(_.head.id),direction.toString); assertEquals(page.total,everything.size.toLong)
      assertEquals(all(s,"",ArchiveSort.LastTimestamp,direction,2).map(_.head.id),page.rows.map(_.head.id),s"$direction paged")
      assertEquals(browse(s,"c",query("",ArchiveSort.LastTimestamp,direction,None,100)).rows.map(_.head.id),page.rows.map(_.head.id),s"$direction for c")
    }
    val ascending=browse(s,"a",query("",ArchiveSort.LastTimestamp,SortDirection.Asc,None,100)).rows.map(_.head.id)
    assertEquals((ascending.head,ascending.init.last,ascending.last),(legacy(2)._1,legacy(6)._1,untimed),"from the year before 0000 to the last instant of the JVM; a head without a time last")
    // A bound is an instant of the JVM as well, inside the domain of search's rule or outside it, and a date.
    List("after:2026-01-01T00:00:00Z","before:2026-01-01T00:00:00Z","after:2026-02-03T23:59:59.5Z","before:2026-02-03T23:59:59.5Z","after:0000-01-01T00:00:00Z","before:0000-01-01T00:00:00Z",
      "after:2025-12-31T07:00:00Z AND before:2025-12-31T07:00:01Z","after:2026-01-01T00:00:00+17:00","before:2026-01-01T00:00:00-16:00","after:2026-01-01","NOT after:2026-01-01","NOT before:2026-01-01",
      "after:\"+10000-01-01T00:00:00Z\"","before:\"-0001-01-01T00:00:01Z\"","mode:lexical legacy AND before:2026-01-01T00:00:00Z").foreach { expression =>
      val parsed=ArchiveExpression.parse(expression)
      val expected=everything.filter(row => parsed.expression.evaluate(_ => true,ArchiveRows.holds(_,row)))
      for(reader <- List("a","c")) {
        val result=browse(s,reader,query(expression,ArchiveSort.Title,SortDirection.Asc,None,100))
        assertEquals(result.rows.map(_.head.id),expected.map(_.head.id),s"$expression for $reader"); assertEquals(result.total,expected.size.toLong,s"$expression for $reader")
      }
    }
    def total(expression: String): Long = browse(s,"a",query(expression,ArchiveSort.Title,SortDirection.Asc,None,100)).total
    assertEquals((total("before:2026-01-01T00:00:00Z"),total("after:2026-01-01T00:00:00Z"),total("NOT after:2026-01-01T00:00:00Z")),(3L,7L,4L),"before: the year 0000, the year before it and 2025-12-31T07:00:00Z; a head without a time passes neither bound")
    // The evidence of a source search over these heads, and the published one's view.
    val searched=cards(s,"a",card("mode:lexical \"legacy start\""))
    assertEquals((searched.page.total,searched.page.rows.size,searched.evidence.size),(everything.size.toLong,10,10))
    assert(everything.find(_.head.id==legacy.head._1).get.publishedView.flatMap(_.generationId).nonEmpty)
    // A reader of another corpus has her own heads, the legacy one among them.
    val theirs=browse(s,"b",query("",ArchiveSort.LastTimestamp,SortDirection.Asc,None,100))
    assertEquals((theirs.rows.map(_.head.metadata.title),theirs.rows.map(_.lastTimestamp),theirs.rows.last.head.id),(List("other legacy","other"),List(Some("2025-12-31T07:00:00Z"),Some("2026-05-01T00:00:00Z")),other))
  }}

  test("a relevance-ordered page has the rows, the count and the provenance of the column-ordered one in every mode, pages without repeating or skipping, and names its ranking in a cursor no other order or rule accepts") { withStore { s =>
    val first=publish(s,"a",source(List("needle first")).copy(metadata=Fixtures.snapshot().metadata.copy(title="first")))
    publish(s,"a",source(List("amber second")),_ => List(0.0,1.0,0.0))
    publish(s,"b",source(List("needle amber private")))
    (0 until 5).foreach(index => s.archive.ingest("a",source(List(if(index%2==0) "needle unindexed" else "opaque")).copy(messages=List(Message("m0",None,"user",if(index%2==0) "needle unindexed" else "opaque",Option.when(index>1)("2026-03-01T00:00:00Z"),0)))))
    s.archive.ingest("a",source(List("successor")).copy(source=s.headSnapshot("a",first).source,expectedRevision=1))
    for(mode <- List("lexical","semantic","hybrid"); body <- List("needle OR amber","needle AND NOT amber","NOT (needle OR amber)","NOT NOT needle","needle OR project:project","(needle AND project:project) OR amber","successor","west OR needle")) {
      val q=ArchiveQuery(s"mode:$mode ($body)",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100,true)
      val ranked=browse(s,"a",q); val columns=browse(s,"a",q.copy(preferRelevance=false))
      assertEquals(ranked.relevanceOrdered,ArchiveExpression.positiveTextOperands(ArchiveExpression.parse(q.expression)).nonEmpty,s"$mode $body"); assert(!columns.relevanceOrdered)
      assertEquals(ranked.total,columns.total,s"$mode $body"); assertEquals(ranked.textScope,columns.textScope)
      assertEquals(ranked.rows.map(row => row.head.id->row.matchedView).toMap,columns.rows.map(row => row.head.id->row.matchedView).toMap,s"$mode $body")
      assertEquals(columns.rows,columns.rows.sorted(using ArchiveRows.ordering(q.sort,q.direction)),s"$mode $body")
      List(1,3).foreach(limit => assertEquals(paged(s,q.copy(limit=limit)).map(_.head.id),ranked.rows.map(_.head.id),s"$mode $body limit=$limit"))
    }
    // Without a text operand that is not negated, the preference changes nothing.
    List("","mode:semantic","project:project","NOT project:missing","mode:lexical NOT missing").foreach { expression =>
      val q=ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Desc,None,100,true)
      val result=browse(s,"a",q)
      assert(!result.relevanceOrdered,expression); assertEquals(result.rows,browse(s,"a",q.copy(preferRelevance=false)).rows,expression)
    }
    val q=ArchiveQuery("mode:lexical needle",ArchiveSort.LastTimestamp,SortDirection.Desc,None,1,true)
    val cursor=browse(s,"a",q).nextCursor.get; val column=browse(s,"a",q.copy(preferRelevance=false)).nextCursor.get
    val ranking=s.archiveIndex.ranking; val own=cursorJson(cursor)
    assertEquals(own.hcursor.get[Int]("version"),Right(ranking.cursorVersion)); assertEquals(own.hcursor.get[Option[String]]("ranking"),Right(ranking.name),"a relevance cursor names the rule of its score")
    assertEquals(cursorJson(column).hcursor.get[Int]("version"),Right(2)); assertEquals(cursorJson(column).hcursor.downField("ranking").focus,None)
    val score=own.hcursor.downField("last").downN(0).as[String].toOption.get; assert(ranking.validScore(score))
    def refused(q: ArchiveQuery,cursor: String): Unit = assertEquals(intercept[DomainError](browse(s,"a",q.copy(cursor=Some(cursor)))).code,"invalid")
    refused(q,column); refused(q.copy(preferRelevance=false),cursor)
    // The cursor of any other rule: the format without a name, and another name.
    val unnamed=own.mapObject(_.remove("ranking").add("version",Json.fromInt(ArchiveRanking.unnamed.cursorVersion)))
    val another=own.mapObject(_.add("version",Json.fromInt(ArchiveRanking.namedCursorVersion)).add("ranking",Json.fromString("another-backend/ranking/v1")))
    List(unnamed,another).filter(_!=own).foreach(foreign => refused(q,encoded(foreign)))
    assert(List(unnamed,another).exists(_!=own))
    List("NaN","1e3","-0.1","x").foreach(bad => refused(q,changeCursor(cursor)(_.mapObject(_.add("last",Json.arr(Json.fromString(bad),Json.Null))))))
    refused(q,changeCursor(cursor)(_.mapObject(_.add("last",Json.arr(Json.fromString(score),Json.fromString("1e1000000"))))))
    refused(q,changeCursor(cursor)(_.mapObject(_.add("sort",Json.fromString("Title")))))
    refused(q.copy(expression="mode:lexical amber"),cursor)
    assertEquals(intercept[DomainError](browse(s,"b",q.copy(cursor=Some(cursor)))).code,"invalid","another reader's cursor")
  }}
  test("an owner whose indexing is off keeps its heads in the archive by their metadata; its text, its publication, its generated tags and its evidence are suppressed, and its running job reads as parked") { withStore { s =>
    val eligible=publish(s,"a",source(List("needle eligible")).copy(metadata=Fixtures.snapshot().metadata.copy(tags=List("source-common","source-eligible"))),generated=List("generated-eligible"))
    val other=publish(s,"b",source(List("needle other")).copy(metadata=Fixtures.snapshot().metadata.copy(tags=List("source-common","source-other"))),generated=List("generated-other"))
    val flying=s.archive.ingest("b",source(List("needle in flight")))
    s.share("b","a")
    val running=claim(s,"b"); assertEquals(running.sessionId,flying.sessionId); assert(s.archive.progress(running,1,2))
    def ids(result: ArchiveSearchResult): Set[UUID] = result.page.rows.map(_.head.id).toSet
    def found(expression: String): ArchiveSearchResult = { val q=card(expression); val result=cards(s,"a",q); assertEquals(browse(s,"a",q),result.page); result }
    def job(state: String): List[JobInfo] = found(s"status:$state").page.rows.flatMap(_.headJob).filter(_.sessionId==flying.sessionId)
    assertEquals(ids(found("mode:lexical needle")),Set(eligible,other,flying.sessionId))
    val shown=job("running").head
    assertEquals((shown.state,shown.attempts,shown.completedWindows,shown.totalWindows),(JobState.Running,1,1,Some(2)))
    s.chooseIndexing("b",false)
    List("mode:lexical needle","mode:lexical le","mode:semantic needle","mode:hybrid needle").foreach(expression => assertEquals(ids(found(expression)),Set(eligible),expression))
    val mixed=found("mode:hybrid (user:b OR needle)")
    assertEquals(ids(mixed),Set(eligible,other,flying.sessionId))
    for(row <- mixed.page.rows if row.head.ownerId=="b") {
      assertEquals(row.head.indexedRevision,None)
      assertEquals(row.publishedView,None); assertEquals(row.publishedFormat,None); assertEquals(row.matchedView,None)
      assert(!row.tags.exists(_.startsWith("generated-")))
      assertEquals(mixed.evidence.find(_.sessionId==row.head.id).get.matches,Nil)
    }
    assert(mixed.page.rows.find(_.head.id==other).get.tags.contains("source-common"))
    val negated=found("mode:lexical project:project AND NOT needle")
    assertEquals(ids(negated),Set(other,flying.sessionId)); assert(negated.evidence.forall(_.matches.isEmpty))
    assertEquals(ids(found("tag:generated-other")),Set.empty[UUID]); assertEquals(ids(found("tag:source-other")),Set(other)); assertEquals(ids(found("tag:generated-eligible")),Set(eligible))
    val pending=shown.copy(state=JobState.Queued,attempts=0,completedWindows=0,totalWindows=None)
    assertEquals((job("queued"),job("running")),(List(pending),Nil))
    s.chooseIndexing("b",true)
    assertEquals((job("queued"),job("running")),(List(pending),Nil),"switching on again does not revive the attempt of the earlier epoch")
    assertEquals(ids(found("mode:lexical needle")),Set(eligible,other,flying.sessionId))
    assertEquals(found("mode:semantic needle").page.rows.find(_.head.id==other).flatMap(_.publishedView),Some(s.archive.session("a",other).view))
  }}
  test("a source search charges a budget of its own and its caller's alike: the same search of the same state the same, one byte less nothing; its page is bounded whatever the caller, and an indexing switch during it fails it") { withStore { s =>
    publish(s,"a",source(List("needle one","second needle")),index => if(index==0) east else List(0.0,1.0,0.0))
    s.archive.ingest("a",source(List("needle two")))
    List("mode:lexical needle","mode:semantic needle","needle","project:project").foreach { expression =>
      val q=card(expression); val charges=ListBuffer.empty[Long]
      val result=cards(s,"a",q,ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charges+=bytes; () } }))
      assertEquals(result,cards(s,"a",q),expression); assert(result.page.rows.nonEmpty,expression)
      assert(charges.sum>0 && charges.sum<=ArchiveSearchPolicy.maximumSourceBytes,expression)
      def limited(bytes: Long): ReadBudget = ReadBudget.admitted(ReadAdmission.limited(bytes).unsafeRunSync()(using cats.effect.unsafe.implicits.global))
      assertEquals(cards(s,"a",q,limited(charges.sum)),result,expression)
      assertEquals(intercept[DomainError](cards(s,"a",q,limited(charges.sum-1))).code,"read-budget",expression)
    }
    assertEquals(intercept[DomainError](cards(s,"a",card("").copy(limit=11))).code,"invalid")
    assertEquals(intercept[DomainError](browse(s,"a",card("").copy(limit=101))).code,"invalid")
    var change=Option.empty[() => Unit]
    val switching=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { change.foreach(_()); change=None } })
    change=Some(() => s.chooseIndexing("c",false))
    assertEquals(intercept[DomainError](cards(s,"a",card("mode:lexical needle"),switching)).code,"unavailable")
    // A page whose selected rows are beyond the search's own bound is refused for an unrestricted caller too, in that
    // bound's words: the result of this page is beyond the result's bound as well, which refuses with the same code.
    val heavy=snapshot(List("needle heavy")); val wide=Some(wideMetadataField)
    s.archive.ingest("c",heavy.copy(metadata=heavy.metadata.copy(title=wideMetadataField,producer=wideMetadataField,
      project=wide,gitBranch=wide,gitCommit=wide,gitRemote=wide,model=wide)))
    val refused=intercept[DomainError](cards(s,"c",card("")))
    assertEquals((refused.code,refused.detail),("read-budget","archive search source byte budget exceeded"))
    assertEquals(browse(s,"c",card("")).total,1L)
  }}
  test("authorization precedes a text operand's candidate bound: more pieces than the bound, of an owner the reader may not read and all nearer to the operand's vector, take no place in the reader's window") { withStore { s =>
    // The reader's one piece is far from the operand's vector (a cosine distance of 0.29); each of the other owner's is within 0.006 of it.
    val own=publish(s,"a",source(List("own distant piece")),_ => List(1.0,1.0,0.0))
    val foreign=s.archive.ingest("b",source(List("private pieces"))).sessionId
    s.storePublication(claim(s,"b"),List.tabulate(SearchPolicy.candidatesPerLeg+1)(index => IndexedChunk(Chunk(UUID.randomUUID(),foreign,"synthetic piece","synthetic",Nil,Nil,0.0),List(1.0,(index+1)*0.0001,0.0))))
    // Safe under an approximate vector index: one piece qualifies for the reader, fewer than the bound, and of such a
    // set the port has all in the window, or the read failed. No head of the reader holds the operand literally.
    for(mode <- List("semantic","hybrid")) {
      val q=card(s"mode:$mode needle"); val page=browse(s,"a",q)
      assertEquals((page.rows.map(_.head.id),page.total),(List(own),1L),mode)
      assertEquals((page.textScope,page.annChunkLimitPerOperand),(ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg)),mode)
      assertEquals(page.rows.head.matchedView,page.rows.head.publishedView,mode); assert(page.rows.head.matchedView.nonEmpty,mode)
      val found=cards(s,"a",q)
      assertEquals(found.page,page,mode); assertEquals(found.evidence.map(evidence => evidence.sessionId -> evidence.matches.map(_.kind)),List(own -> List(ArchiveMatchKind.Semantic)),mode)
    }
    // The other owner's pieces are in that owner's window, which they more than fill. Safe: whichever of them it
    // holds, they are pieces of one session, and a window that came short would fail the read.
    val theirs=browse(s,"b",card("mode:semantic needle"))
    assertEquals((theirs.rows.map(_.head.id),theirs.total),(List(foreign),1L))
  }}

  test("a restriction precedes a text operand's candidate bound: more pieces than the bound, of a session of the reader's own that the expression's required field leaves out and all nearer to the operand's vector, take no place in the window: the list's rows and its count are of the sessions that the field admits") { withStore { s =>
    // The admitted session's one piece is far from the operand's vector (a cosine distance of 0.29); each piece of the
    // reader's other session, of another project, is within 0.006 of it.
    val distant=source(List("own distant piece"))
    val admitted=publish(s,"a",distant.copy(metadata=distant.metadata.copy(project=Some("rare"))),_ => List(1.0,1.0,0.0))
    val crowd=s.archive.ingest("a",source(List("nearer pieces"))).sessionId
    s.storePublication(claim(s,"a"),List.tabulate(SearchPolicy.candidatesPerLeg+1)(index => IndexedChunk(Chunk(UUID.randomUUID(),crowd,"synthetic piece","synthetic",Nil,Nil,0.0),List(1.0,(index+1)*0.0001,0.0))))
    // Safe under an approximate vector index: one piece qualifies under the restriction, fewer than the bound, and of
    // such a set the port has all in the window, or the read failed. No head of the reader holds the operand literally.
    for(mode <- List("semantic","hybrid"); relevance <- List(true,false)) {
      val q=card(s"mode:$mode project:rare needle").copy(preferRelevance=relevance); val page=browse(s,"a",q)
      assertEquals((page.rows.map(_.head.id),page.total),(List(admitted),1L),s"$mode, by relevance $relevance")
      assertEquals((page.textScope,page.annChunkLimitPerOperand),(ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg)),mode)
      assertEquals(page.rows.head.matchedView,page.rows.head.publishedView,mode); assert(page.rows.head.matchedView.nonEmpty,mode)
      val found=cards(s,"a",q)
      assertEquals((found.page.rows.map(_.head.id),found.page.total),(List(admitted),1L),s"$mode, by relevance $relevance")
      assertEquals(found.evidence.map(evidence => evidence.sessionId -> evidence.matches.map(_.kind)),List(admitted -> List(ArchiveMatchKind.Semantic)),s"$mode, by relevance $relevance")
    }
    // Without the field the other session's pieces are in the window, which they more than fill.
    assert(browse(s,"a",card("mode:semantic needle")).rows.map(_.head.id).contains(crowd))
  }}

  test("under a required field that leaves more pieces than a window holds, a text operand's window is the nearest of them: a session is a row by its nearest pieces though its others lie outside the window, and a session all of whose pieces lie behind a window's number of nearer admitted pieces is no row, while for an operand that its pieces are nearest to it is one; the list's rows and count and a search's are of those sessions, in semantic and in hybrid mode") { withStore { s =>
    val window=SearchPolicy.candidatesPerLeg
    /** A session of reader a in the project `rare`, published with `count` pieces, each with a text of its own and
      * farther from the vector `east` than the piece before it: the second component of the piece `index` is
      * `from` and `index` steps. No piece and no head holds an operand's word. Each piece is at the place of the
      * session's one message, which a search shows as the piece's evidence. */
    def published(label: String,count: Int,from: Double,step: Double): UUID = {
      val request=source(List(s"$label head"))
      val session=s.archive.ingest("a",request.copy(metadata=request.metadata.copy(project=Some("rare")))).sessionId
      val place=Fragments.split(request.messages).head.spans
      s.storePublication(claim(s,"a"),List.tabulate(count)(index => IndexedChunk(Chunk(UUID.randomUUID(),session,s"$label piece $index","synthetic",Nil,place,0.0),List(1.0,from+step*index,0.0))))
      session
    }
    // Seven tenths of a window in each of two sessions, the second's pieces all farther than the first's; and ten
    // pieces of a third, farther than both: for `needle`, whose vector is `east`, the window is the first
    // session's pieces and the nearest three tenths of a window of the second's. Exact on both stores, and no
    // matter of what an approximate index returns: the in-memory index ranks every qualifying piece, and
    // PostgreSQL counts the pieces that a required field leaves before it ranks any, and ranks a set within its
    // exact bound exactly, with no pass through its vector index (unit LC of the campaign of the embedding models).
    val part=window*7/10
    val near=published("near",part,0.0001,0.0001)
    val middle=published("middle",part,0.2,0.0001)
    val far=published("far",10,1.0,0.01)
    // For `west`, whose vector the third session's pieces are nearest to, the window is that session's pieces, the
    // second's, and the farthest of the first's from `east`.
    for(mode <- List("semantic","hybrid"); relevance <- List(true,false); (operand,sessions) <- List("needle" -> Set(near,middle),"west" -> Set(near,middle,far))) {
      val q=card(s"mode:$mode project:rare $operand").copy(preferRelevance=relevance); val page=browse(s,"a",q)
      assertEquals((page.rows.map(_.head.id).toSet,page.total),(sessions,sessions.size.toLong),s"$mode, by relevance $relevance, $operand: the list")
      val found=cards(s,"a",q)
      assertEquals((found.page.rows.map(_.head.id).toSet,found.page.total),(sessions,sessions.size.toLong),s"$mode, by relevance $relevance, $operand: a search")
    }
  }}

  /** A session of reader a with more pieces than a window holds, each within 0.00001 of the vector `east`: of a piece
    * published with `far`, no operand's window holds any, so what a hybrid search returns beside this session was
    * selected by the operand's words. Safe under an approximate vector index: each case that relies on it first asserts
    * that an operand no text holds returns this session alone. */
  private def filler(s: ContractStore): UUID = {
    val session=s.archive.ingest("a",source(List("filler"))).sessionId
    s.storePublication(claim(s,"a"),List.tabulate(SearchPolicy.candidatesPerLeg+200)(index => IndexedChunk(Chunk(UUID.randomUUID(),session,"synthetic piece","synthetic",Nil,Nil,0.0),List(1.0,(index+1)*0.00001,0.0))))
    session
  }
  private val far=List(-1.0,0.0,0.0)
  /** By session, the matched view of each row a hybrid or lexical expression selects for reader a beside `filler`. */
  private def selected(s: ContractStore,filler: UUID,expression: String): Map[UUID,Option[ContentView]] = browse(s,"a",card(expression)).rows.map(row => row.head.id -> row.matchedView).toMap-filler
  // The operands of the three cases below are single words in small letters that no stemmer changes and no stop list
  // holds, stored between spaces: what they assert holds under any store's rule of words.
  test("specified: hybrid finds a word of a published piece and of a head's metadata, and not a part of a word") { withStore { s =>
    val window=filler(s)
    val piece=publish(s,"a",source(List("a copper bridge","no amberlight here")),_ => far)
    val published=s.archive.session("a",piece).view
    val titled=s.archive.ingest("a",source(List("unrelated")).copy(metadata=Fixtures.snapshot().metadata.copy(title="quartz ledgerbook"))).sessionId
    assertEquals(selected(s,window,"absent"),Map.empty[UUID,Option[ContentView]],"the window selects the filler alone")
    assertEquals(selected(s,window,"copper"),Map(piece -> Option(published)),"a piece: the published view")
    assertEquals(selected(s,window,"quartz"),Map(titled -> Option(ContentView(1,None))),"a metadata value: the head's view")
    assertEquals((selected(s,window,"amberlight").keySet,selected(s,window,"ledgerbook").keySet),(Set(piece),Set(titled)))
    assertEquals((selected(s,window,"amber"),selected(s,window,"ledger")),(Map.empty[UUID,Option[ContentView]],Map.empty[UUID,Option[ContentView]]),"a part of a word is no word")
    val page=browse(s,"a",card("copper"))
    assertEquals((page.total,page.textScope,page.annChunkLimitPerOperand),(2L,ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg)))
  }}
  test("specified: hybrid does not find text that is not published; lexical does") { withStore { s =>
    // A head without a publication, of a reader whose corpus has no piece at all.
    val unpublished=s.archive.ingest("b",source(List("a granite memo"))).sessionId
    assertEquals(browse(s,"b",card("granite")).total,0L)
    assertEquals(browse(s,"b",card("mode:lexical granite")).rows.map(_.head.id),List(unpublished))
    // Text newer than a publication, where no window selects the session.
    val window=filler(s)
    val original=source(List("an obsidian memo"))
    val id=publish(s,"a",original,_ => far)
    val published=s.archive.session("a",id).view
    s.archive.ingest("a",source(List("a pumice memo")).copy(source=original.source,expectedRevision=1))
    assertEquals(selected(s,window,"absent"),Map.empty[UUID,Option[ContentView]],"the window selects the filler alone")
    assertEquals((selected(s,window,"obsidian"),selected(s,window,"pumice")),(Map(id -> Option(published)),Map.empty[UUID,Option[ContentView]]))
    assertEquals((selected(s,window,"mode:lexical pumice"),selected(s,window,"mode:lexical obsidian")),(Map(id -> Option(ContentView(2,None))),Map.empty[UUID,Option[ContentView]]))
  }}
  test("specified: hybrid evidence of a word is a place in a published piece") { withStore { s =>
    val id=publish(s,"a",source(List("alpha copper","second copper bridge","third")))
    val published=s.archive.session("a",id).view
    val result=cards(s,"a",card("copper"))
    assertEquals(result.page.rows.map(row => row.head.id -> row.matchedView),List(id -> Option(published)))
    val matches=result.evidence.head.matches
    // The session's two best pieces, each with the bytes of the word in its text. Both hold the word once and lie at
    // one distance, so the one of the lower ordinal is the better by both of its ranks.
    assertEquals(matches.head,ArchiveSourceMatch(published,Span("m0",6,12),ArchiveMatchKind.Literal,"copper",None))
    assertEquals(s.archive.readMessageContext("a",id,matches.head.view,matches.head.span,4,4).anchor.start,6)
    // The second best holds the word too: a word's place, not a semantic piece.
    assertEquals(matches.tail,List(ArchiveSourceMatch(published,Span("m1",7,13),ArchiveMatchKind.Literal,"copper",None)))
    // A piece that begins inside its message: the place is in the message's bytes, moved by the piece's span start.
    val long="filler "*300+"then a zinc alloy"
    val second=publish(s,"a",source(List(long)))
    val place=cards(s,"a",card("zinc")).evidence.find(_.sessionId==second).get.matches.head
    assertEquals((place.kind,place.span.messageId,new String(long.getBytes(UTF_8).slice(place.span.start,place.span.end),UTF_8)),(ArchiveMatchKind.Literal,"m0","zinc"))
    assert(place.span.start>Fragments.maxBytes,place.toString)
    // A published session whose title holds a word that no piece of it holds: the word of the title gives it no place.
    // Its one piece is in the operand's window, as every piece of a corpus smaller than a window is: a semantic piece.
    val noted=publish(s,"a",source(List("an unrelated note")).copy(metadata=Fixtures.snapshot().metadata.copy(title="pulsar notes")))
    assertEquals(cards(s,"a",card("pulsar")).evidence.find(_.sessionId==noted).map(_.matches.map(found => (found.kind,found.view))),Some(List((ArchiveMatchKind.Semantic,s.archive.session("a",noted).view))))
    // A head that only a metadata value selects has no evidence.
    val titled=s.archive.ingest("a",source(List("unrelated")).copy(metadata=Fixtures.snapshot().metadata.copy(title="quartz ledgerbook"))).sessionId
    val byTitle=cards(s,"a",card("quartz"))
    assertEquals(byTitle.evidence.find(_.sessionId==titled).map(_.matches),Some(Nil))
  }}

  // The two cases below hold what every store keeps of a term (owner decisions Q111 and Q112): the items that are typed
  // together without a written operator are one text operand, whose words select a session only where one piece or one
  // metadata value holds every item. Their words are in small letters, no stemmer changes them and no stop list holds
  // them. What a quoted item asks beyond its words (a phrase) is a backend's.
  test("specified: the words of a term select a session that holds every item in one piece or one metadata value, and a written AND asks for each word by itself") { withStore { s =>
    val window=filler(s)
    val together=publish(s,"a",source(List("the zinc stands before the copper")),_ => far)
    val apart=publish(s,"a",source(List("copper in one piece","zinc in another")),_ => far)
    val phrase=publish(s,"a",source(List("a copper zinc alloy")),_ => far)
    val titled=publish(s,"a",source(List("unrelated")).copy(metadata=Fixtures.snapshot().metadata.copy(title="zinc beside copper")),_ => far)
    val one=publish(s,"a",source(List("copper alone")),_ => far)
    assertEquals(selected(s,window,"absent"),Map.empty[UUID,Option[ContentView]],"the window selects the filler alone")
    def view(id: UUID): Option[ContentView] = Option(s.archive.session("a",id).view)
    assertEquals(selected(s,window,"copper zinc"),Map(together -> view(together),phrase -> view(phrase),titled -> Option(ContentView(1,None))),"every item in one piece, or in one metadata value: not the session that holds them in two pieces")
    assertEquals(selected(s,window,"zinc copper").keySet,Set(together,phrase,titled),"in any order")
    assertEquals(selected(s,window,"copper AND zinc").keySet,Set(together,apart,phrase,titled),"each word by itself")
    assertEquals(selected(s,window,"copper zinc OR copper").keySet,Set(together,apart,phrase,titled,one))
    assertEquals(selected(s,window,"copper AND NOT (copper zinc)").keySet,Set(apart,one))
    val quoted=selected(s,window,"\"copper zinc\"").keySet
    assert(quoted(phrase) && !quoted(apart) && !quoted(one),quoted.toString)
    assertEquals(selected(s,window,"mode:lexical copper zinc").keySet,Set(together,apart,phrase,titled),"mode:lexical: every item an operand, as before")
    val page=browse(s,"a",card("copper zinc"))
    assertEquals((page.total,page.textScope,page.annChunkLimitPerOperand,page.relevanceOrdered),(4L,ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg),true))
    // One vector a term, found by the term's text: the read fails without it, and needs no vector of an item.
    val q=card("copper zinc"); val parsed=ArchiveExpression.parse(q.expression)
    assertEquals(parsed.textOperands,List("copper zinc"))
    assertEquals(intercept[DomainError](s.archiveIndex.browse("a",q,parsed,List(ArchiveVector("copper",east),ArchiveVector("zinc",east)))).code,"unavailable")
    assertEquals(s.archiveIndex.browse("a",q,parsed,List(ArchiveVector("copper zinc",east))).total,4L)
  }}
  test("specified: a metadata value that holds one item of a term and no other is no word match of the term") { withStore { s =>
    val window=filler(s)
    def titled(title: String,text: String): UUID = publish(s,"a",source(List(text)).copy(metadata=Fixtures.snapshot().metadata.copy(title=title)),_ => far)
    // A title with the first item and nothing else of the term anywhere; a title with one item and a piece with the
    // other; a title with both.
    val one=titled("copper ledger","unrelated"); val split=titled("copper notes","the zinc inside"); val whole=titled("zinc beside copper","unrelated")
    assertEquals(selected(s,window,"absent"),Map.empty[UUID,Option[ContentView]],"the window selects the filler alone")
    assertEquals((selected(s,window,"copper").keySet,selected(s,window,"zinc").keySet),(Set(one,split,whole),Set(split,whole)))
    assertEquals(selected(s,window,"copper zinc"),Map(whole -> Option(ContentView(1,None))),"one metadata value, or one piece, holds every item")
    assertEquals(selected(s,window,"zinc copper").keySet,Set(whole))
    assertEquals(selected(s,window,"copper AND zinc").keySet,Set(split,whole))
  }}
  test("specified: the places of a search by clauses are of the session's best pieces: a piece that holds all the items of its clause is a word's place, at the first item, in typed order, that stands there; a written AND joins its texts into one clause; the operand shown is the clause's text") { withStore { s =>
    val request=source(List("copper bridge","zinc then copper","copper zinc"))
    val id=publish(s,"a",request)
    val published=s.archive.session("a",id).view
    def matches(expression: String): List[ArchiveSourceMatch] = cards(s,"a",card(expression)).evidence.find(_.sessionId==id).get.matches
    def place(operand: String,position: Int,start: Int,end: Int): ArchiveSourceMatch = ArchiveSourceMatch(published,Span(s"m$position",start,end),ArchiveMatchKind.Literal,operand,None)
    // The two pieces that hold both words are the session's best: each a word's place, at the first item. Which of
    // the two is the better is the backend's (its rank of the words: the piece in which they stand nearer, or the
    // one of the lower ordinal).
    val both=Set(place("copper zinc",1,10,16),place("copper zinc",2,0,6))
    val term=matches("copper zinc")
    assertEquals((term.size,term.toSet),(ArchiveSearchPolicy.maximumMatches,both),"the pieces that hold both words, and the first item's place in each")
    assertEquals(matches("zinc copper").toSet,Set(place("zinc copper",1,0,4),place("zinc copper",2,7,11)),"the first item in typed order")
    assertEquals(matches("copper AND zinc"),term,"a written AND between texts is the clause of both")
    // Two clauses: the piece that holds `bridge` is the nearest and the first by that word, so it is the session's
    // best piece, by its clause; then the better of the two pieces of the other clause.
    val either=matches("copper zinc OR bridge")
    assertEquals((either.head,either.size),(place("bridge",0,7,13),ArchiveSearchPolicy.maximumMatches),"the best piece first, with its clause's text")
    assert(both(either(1)),either.toString)
    val semantic=matches("mode:semantic copper zinc")
    assert(semantic.nonEmpty && semantic.forall(found => found.kind==ArchiveMatchKind.Semantic && found.operand=="copper zinc"),semantic.toString)
    // Two clauses of one text and other items: a piece that both find is one place, under the text they share.
    val twice=matches("(copper zinc) OR \"copper zinc\"")
    assertEquals(twice.toSet,both)
    // A session that holds the words in two pieces is no word match of the term. Its pieces lie in the term's window, as
    // every piece of a corpus smaller than a window does: the window selects it, and it has no word place.
    val apart=publish(s,"a",source(List("copper in one piece","zinc in another")))
    val found=cards(s,"a",card("copper zinc"))
    assertEquals(found.page.rows.map(_.head.id).toSet,Set(id,apart))
    assertEquals(found.page.rows.find(_.head.id==apart).map(row => row.matchedView==row.publishedView),Some(true))
    assertEquals(found.evidence.find(_.sessionId==apart).map(_.matches.map(_.kind).distinct),Some(List(ArchiveMatchKind.Semantic)))
    assertEquals(cards(s,"a",card("copper AND zinc")).evidence.find(_.sessionId==apart).map(_.matches.map(match_ => (match_.kind,match_.operand))),Some(List.fill(2)((ArchiveMatchKind.Semantic,"copper zinc"))),"the written AND finds it as the two words typed together do: by its window, with no word's place")
  }}

  test("producerSessions: the sessions a producer's session id names for a reader, heads published or not: the reader's own, the shared ones only when the reader owns none, and none for an id that only sessions the reader may not read carry") { withStore { s =>
    def head(owner: String,producer: String,subagent: Option[String]): UUID = { val base=snapshot(List("needle")); s.archive.ingest(owner,base.copy(source=base.source.copy(producerSessionId=producer,subagentId=subagent))).sessionId }
    def named(reader: String,producer: String): List[ProducerSession] = s.archiveIndex.producerSessions(reader,producer,ReadBudget.unrestricted)
    val main=head("a","p-main",None); val sub=head("a","p-main",Some("agent-1")); val planted=head("b","p-main",None); val theirs=head("b","p-theirs",None); val both=List(head("b","p-two",None),head("b","p-two",None))
    val gone=head("a","p-gone",None); s.purge(gone)
    assertEquals(named("a","p-main"),List(ProducerSession(main,"a",None),ProducerSession(sub,"a",Some("agent-1"))).sortBy(_.id.toString))
    assertEquals(SessionScopePolicy.single(named("a","p-main")),main,"of a session and its subagent the read takes the session")
    assertEquals(List("p-theirs","p-gone","p-none").map(named("a",_)),List(Nil,Nil,Nil),"not readable, purged and unknown are one answer")
    val none=intercept[DomainError](SessionScopePolicy.single(named("a","p-theirs")))
    assertEquals((none.code,none.detail),("not-found","session not found"))
    s.share("b","a")
    assertEquals(named("a","p-main").map(_.id).toSet,Set(main,sub),"a shared session that carries the id of one of the reader's own is not named")
    assertEquals(named("a","p-theirs"),List(ProducerSession(theirs,"b",None)),"none of the reader's own: the shared ones")
    assertEquals(SessionScopePolicy.single(named("a","p-theirs")),theirs)
    assertEquals(named("a","p-two").map(_.id),both.map(_.toString).sorted.map(UUID.fromString))
    val conflict=intercept[DomainError](SessionScopePolicy.single(named("a","p-two")))
    assertEquals((conflict.code,conflict.detail),("conflict",s"producer session id names 2 sessions; read one by sessionId: ${both.map(_.toString).sorted.mkString(", ")}"))
    assertEquals(named("b","p-main"),List(ProducerSession(planted,"b",None)))
    List("","x"*257,"nul\u0000").foreach(id => assertEquals(intercept[DomainError](named("a",id)).code,"invalid"))
  }}

  test("N21, SV.R15: an operand's vector with a component of 100,000 is answered as the unit vector of its direction is, and in a space of the form text so is one whose components are all far below the smallest 2-byte float: the session's nearest piece is its first evidence; a vector that is not finite or is all zero as 4-byte floats is refused invalid") { withStore { s =>
    // The first piece along the first axis, the second along the second: the nearer to an operand's vector is the
    // first witness of the session.
    val id=publish(s,"a",source(List("a piece along the first axis","a piece along the second axis")),index => if(index==0) List(1.0,0.0,0.0) else List(0.0,1.0,0.0))
    def first(vector: List[Double]): String = {
      val q=card("mode:semantic needle"); val parsed=ArchiveExpression.parse(q.expression)
      val found=s.archiveIndex.sourceSearch("a",q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,vector)),ReadBudget.unrestricted)
      assertEquals(found.page.rows.map(_.head.id),List(id),vector.toString)
      found.evidence.head.matches.head.span.messageId
    }
    assertEquals((first(List(100000.0,33333.0,0.0)),first(List(33333.0,100000.0,0.0))),("m0","m1"))
    if(s.form==SpaceForm.Text) assertEquals((first(List(3e-30,1e-30,0.0)),first(List(1e-30,3e-30,0.0))),("m0","m1"))
    List(List(Double.NaN,0.0,0.0),List(1e39,0.0,0.0),List(1e-46,0.0,0.0),List(0.0,0.0,0.0),List(1.0,0.0)).foreach { refused =>
      val q=card("mode:semantic needle"); val parsed=ArchiveExpression.parse(q.expression)
      val error=intercept[DomainError](s.archiveIndex.browse("a",q,parsed,parsed.textOperands.map(ArchiveVector(_,refused))))
      assertEquals((error.code,error.detail),("invalid","invalid search vector dimension/value"),refused.toString)
    }
  }}
}
final class ArchiveIndexDummyTest extends ArchiveIndexContract(MemoryAdapter)
final class ArchiveIndexPostgresTest extends ArchiveIndexContract(PostgresAdapter)
/** The contract on stores whose spaces are of the form `text`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24, SV.R26). */
final class ArchiveIndexDummyPieceTest extends ArchiveIndexContract(new MemoryFormAdapter(SpaceForm.Piece))
final class ArchiveIndexPostgresPieceTest extends ArchiveIndexContract(new PostgresFormAdapter(SpaceForm.Piece))
