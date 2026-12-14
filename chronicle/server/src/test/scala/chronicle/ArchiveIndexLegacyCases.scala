package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Clock,ZoneOffset}
import java.util.UUID

/** Adds the cases that need legacy lexical behavior: literal matching or evidence from unpublished HEAD text. */
abstract class ArchiveIndexContract(adapter: StoreAdapter) extends ArchiveIndexCommonContract(adapter) with WorstCaseEscapedMetadata {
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

  test("of two clauses of one text, the legacy readers place the piece by the first clause") { withStore { s =>
    val id=publish(s,"a",source(List("copper bridge","zinc then copper","copper zinc")))
    val published=s.archive.session("a",id).view
    val twice=cards(s,"a",card("(copper zinc) OR \"copper zinc\"")).evidence.find(_.sessionId==id).get.matches
    def place(position: Int,start: Int,end: Int): ArchiveSourceMatch = ArchiveSourceMatch(published,Span(s"m$position",start,end),ArchiveMatchKind.Literal,"copper zinc",None)
    assertEquals(twice.toSet,Set(place(1,10,16),place(2,0,6)))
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

  // Legacy readers only: the hit is in the text of a session that was never published (owner decision Q633; D8).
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
}
