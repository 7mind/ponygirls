package chronicle

import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.util.{Base64,UUID}
import scala.concurrent.duration.*

/** The texts whose vectors a request of the Search view is given, as Application's plan of `ArchiveSearch` embeds
  * them: of a request that is answered by clauses each distinct clause's text, else each term's text; none in
  * `Lexical` mode. For the suites that hand [[ArchiveIndex.sourceSearch]] its vectors themselves. */
private[chronicle] object SearchTexts {
  def of(query: ArchiveQuery,parsed: ParsedArchiveExpression): List[String] = ArchiveClauses.route(query,parsed) match {
    case ClauseRoute.Clauses(clauses) => clauses.map(_.text).distinct
    case ClauseRoute.Statements => if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands
  }
}

/** What the cases of Search by clauses arrange and read alike, on any store: sessions of one piece a message with a
  * vector of the case's choice, the filler that takes a whole candidate window, a request with the vectors of its
  * route's texts, and what every page of the route is. */
private[chronicle] trait ClauseSearchFixtures { self: munit.FunSuite =>
  protected val east: List[Double]=List(1.0,0.0,0.0)
  /** The unit vector at the angle `theta` from [[east]]: of two pieces the one with the smaller angle is the nearer
    * to a query at `east`. */
  protected def at(theta: Double): List[Double] = List(math.cos(theta),math.sin(theta),0.0)
  /** Opposite to [[east]]: farther from it than every other vector. */
  protected val far: List[Double]=List(-1.0,0.0,0.0)
  protected val early="2026-01-01T00:00:00Z"
  protected val passage="a passage"
  /** A head of one message a text, each with the time `time`, which is then the head's last timestamp (none: the head
    * has no last timestamp), over a raw file of one record a message. Its metadata values are the title, the project
    * and what [[Fixtures.snapshot]] has beside them (`pi`, `session`, `main`): a case searches for words that none of
    * those holds unless it puts them there. */
  protected def head(title: String,texts: List[String],project: String="project",time: Option[String]=Some(early)): IngestRequest = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,time,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    base.copy(messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw),
      metadata=base.metadata.copy(title=title,project=Some(project),startedAt=time,endedAt=None,tags=Nil))
  }
  protected def claim(s: ContractStore,owner: String): Claim = s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
  /** Ingests `request` and publishes it: one piece a message, the piece of message `i` with the vector `vector(i)`,
    * the generated tags `tags(i)` and the summary [[passage]]. */
  protected def publish(s: ContractStore,owner: String,request: IngestRequest,vector: Int => List[Double],tags: Int => List[String]=_ => Nil): UUID = {
    val out=s.archive.ingest(owner,request); val taken=claim(s,owner)
    assertEquals(taken.sessionId,out.sessionId)
    val pieces=Fragments.split(request.messages)
    assertEquals(pieces.size,request.messages.size,"one piece a message")
    assert(s.archive.publish(taken,pieces.zipWithIndex.map((chunk,index) => IndexedChunk(chunk.copy(sessionId=out.sessionId,summary=passage,tags=tags(index)),vector(index)))))
    out.sessionId
  }
  /** A session of reader a with `pieces` pieces, each within 0.012 rad of [[east]] and so nearer to it than every
    * piece published [[at]] 0.05 or more: with a window's number of them and more, no piece of another session is
    * in the window of a query at `east`, and what a search returns beside this session was found by words or by a
    * metadata value. Each piece has one span, as a piece that a search shows as evidence has
    * (ArchiveIndexContract's filler, which is only browsed, has none). No piece and no metadata value of it holds a
    * word that a case searches for. It is published as a producer publishes: the pieces of one message are
    * consecutive, disjoint slices of its text, each inside one of its fragments (ProblemPassages.maximumFragmentBytes),
    * each with the text of its span; the bytes that a fragment has left after its last whole piece are Context. */
  protected def filler(s: ContractStore,pieces: Int,project: String="project",time: Option[String]=Some(early)): UUID = {
    val perFragment=ProblemPassages.maximumFragmentBytes/6; val remainder="\n"*(ProblemPassages.maximumFragmentBytes%6)
    def start(index: Int): Int = 6*index+remainder.length*(index/perFragment)
    val text=List.tabulate(pieces)(index => (if(index>0 && index%perFragment==0) remainder else "")+"filler").mkString
    val session=s.archive.ingest("a",head("filler",List(text),project,time)).sessionId
    val taken=claim(s,"a"); assertEquals(taken.sessionId,session)
    assert(s.archive.publish(taken,List.tabulate(pieces)(index => IndexedChunk(Chunk(UUID.randomUUID(),session,"filler","filler",Nil,List(Span("m0",start(index),start(index)+6)),0.0),List(1.0,(index+1)*0.00001,0.0)))))
    session
  }
  protected val beyondWindow: Int=SearchPolicy.candidatesPerLeg+200
  /** A request of Search: ordered by relevance, ten rows a page unless given. */
  protected def card(expression: String,limit: Int=ArchiveSearchPolicy.maximumPageSize,cursor: Option[String]=None): ArchiveQuery =
    ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,cursor,limit,true)
  /** The vectors that a request is given: for a request that is answered by clauses the vector of each distinct
    * clause's text, else that of each term's text; [[east]] unless `vectors` names another for the text. */
  protected def asked(q: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: Map[String,List[Double]]): List[ArchiveVector] =
    SearchTexts.of(q,parsed).map(text => ArchiveVector(text,vectors.getOrElse(text,east)))
  protected def searched(index: ArchiveIndex,q: ArchiveQuery,reader: String="a",vectors: Map[String,List[Double]]=Map.empty,budget: ReadBudget=ReadBudget.unrestricted): ArchiveSearchResult = {
    val parsed=ArchiveExpression.parse(q.expression)
    index.sourceSearch(reader,q,parsed,asked(q,parsed,vectors),budget)
  }
  /** The list's page of the same request, with the vectors of its terms' texts. */
  protected def listed(index: ArchiveIndex,q: ArchiveQuery,reader: String="a"): ArchiveResult = {
    val parsed=ArchiveExpression.parse(q.expression)
    index.browse(reader,q,parsed,if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,east)))
  }
  /** The page of a request that was answered by clauses, with what every such page is: ordered by relevance,
    * counted over candidate sets of a window a searched text, one entry of evidence a row in the rows' order, and
    * at most two places a row. */
  protected def page(result: ArchiveSearchResult): ArchiveResult = {
    assertEquals((result.page.relevanceOrdered,result.page.textScope,result.page.annChunkLimitPerOperand),(true,ArchiveTextScope.BoundedCandidateSets,Option(SearchPolicy.candidatesPerLeg)))
    assertEquals(result.evidence.map(_.sessionId),result.page.rows.map(_.head.id))
    assert(result.evidence.forall(_.matches.size<=ArchiveSearchPolicy.maximumMatches),result.evidence.toString)
    result.page
  }
  protected def ids(result: ArchiveSearchResult): List[UUID] = page(result).rows.map(_.head.id)
  /** What a request answered, or how it was refused: the page's sessions, its total and whether a page follows; or
    * the refusal's code and detail. A case that expects an answer without a hidden session compares this, so that
    * its failure says which of the two the hidden session came to: a row or a count, or a refusal. */
  protected type Answer=Either[(String,String),(List[UUID],Long,Boolean)]
  protected def answer(read: => ArchiveSearchResult): Answer =
    try { val result=read; Right((ids(result),result.page.total,result.page.nextCursor.nonEmpty)) } catch { case refused: DomainError => Left((refused.code,refused.detail)) }
  protected def row(result: ArchiveSearchResult,session: UUID): ArchiveRow = result.page.rows.find(_.head.id==session).getOrElse(fail(s"the session $session is no row"))
  protected def places(result: ArchiveSearchResult,session: UUID): List[ArchiveSourceMatch] = result.evidence.find(_.sessionId==session).getOrElse(fail(s"the session $session is no row")).matches
  protected def cursorJson(value: String): Json = Wire.parse(new String(Base64.getUrlDecoder.decode(value),UTF_8))
  /** Of a cursor: the rule it names, its score, its timestamp and its session. */
  protected final case class Position(ranking: Option[String],score: String,timestamp: Option[String],id: String)
  protected def position(cursor: Option[String]): Position = {
    val c=cursorJson(cursor.getOrElse(fail("the page has no next cursor"))).hcursor
    val last=c.get[List[Json]]("last").fold(error => fail(s"a relevance cursor carries a score and a timestamp: $error"),identity)
    assertEquals(last.size,2)
    Position(c.get[String]("ranking").toOption,last.head.asString.getOrElse(fail("a cursor's score is a text")),last(1).asString,c.get[String]("id").toOption.get)
  }
  protected def word(view: ContentView,message: String,start: Int,end: Int,operand: String): ArchiveSourceMatch = ArchiveSourceMatch(view,Span(message,start,end),ArchiveMatchKind.Literal,operand,None)
  protected def piece(view: ContentView,message: String,bytes: Int,operand: String): ArchiveSourceMatch = ArchiveSourceMatch(view,Span(message,0,bytes),ArchiveMatchKind.Semantic,operand,Some(passage))
}

/** Search by clauses as the [[ArchiveIndex]] port fixes it, on the in-memory index and on PostgreSQL
  * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, section 6; its cases of 10.3, frozen before the code:
  * F1, F2, F4 to F9 and H1 to H7, and the requirements OR.R14, OR.R26 to OR.R35, OR.R39 to OR.R41, OR.R43, OR.R45,
  * OR.R46 and OR.R48). What only PostgreSQL has of the route (its statements, its settings, the bound of a clause's
  * word leg, its scores' texts, its stop words) is ArchiveClauseSearchTest's.
  *
  * A case asserts what the port fixes of the route: which sessions are found and counted, the views, the places of
  * evidence and their operands, and the order where the port's rule decides it: a score is the backend's, but that
  * a nearer piece scores higher by meaning, that a piece that holds the words scores above one that does not at
  * the same distance, and that a session found by a metadata value alone has one flat score, which a nearest piece
  * without the words has too, hold of both backends. The words of the cases are single words in small letters that
  * no stemmer changes and no stop list holds.
  *
  * `flat`: the score of a session that only a metadata value of its head selected, as the backend's cursor carries
  * it. */
abstract class ArchiveClauseSearchContract(adapter: StoreAdapter,flat: String) extends munit.FunSuite with ClauseSearchFixtures {
  override val munitTimeout=adapter.caseBound(2.minutes)
  private def withStore(f: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(f)
  /** The name by which the backend's cursors of the route name their rule, as the port gives it
    * (ArchiveIndex.searchRanking). */
  private def ranking(s: ContractStore): String = s.archiveIndex.searchRanking.name.getOrElse(fail("the ranking of a search by clauses has no name"))
  private def search(s: ContractStore,q: ArchiveQuery,reader: String="a",vectors: Map[String,List[Double]]=Map.empty,budget: ReadBudget=ReadBudget.unrestricted): ArchiveSearchResult =
    searched(s.archiveIndex,q,reader,vectors,budget)
  private def list(s: ContractStore,q: ArchiveQuery,reader: String="a"): ArchiveResult = listed(s.archiveIndex,q,reader)
  private def published(s: ContractStore,session: UUID,reader: String="a"): ContentView = s.archive.session(reader,session).view
  private val headView=ContentView(1,None)

  /** F1's sessions beside a filler: both words in one piece; a word in each of two pieces; one word. Every piece
    * outside the window. */
  private final case class Metals(window: UUID,both: UUID,split: UUID,one: UUID)
  private def metals(s: ContractStore): Metals = {
    val window=filler(s,beyondWindow)
    Metals(window,publish(s,"a",head("alloy notes",List("copper and zinc alloy")),_ => far),publish(s,"a",head("pipe notes",List("copper pipe","zinc plate")),_ => far),
      publish(s,"a",head("lone notes",List("copper alone")),_ => far))
  }

  test("F1 (OR.R26, OR.R32): a written AND between two texts asks for one passage that holds both: `copper AND zinc` and `copper zinc` are one clause, answered with one vector, that of `copper zinc`, to the same result; of a session with both words in one piece, one with a word in each of two pieces and one with one word the first alone is found, with the place of the first word as its evidence and the clause's text as its operand; the list still finds the first two") { withStore { s =>
    val m=metals(s)
    val written=search(s,card("copper AND zinc")); val typed=search(s,card("copper zinc"))
    assertEquals(written,typed)
    // The piece that holds the words scores above the nearest piece, which does not.
    assertEquals((ids(written),written.page.total),(List(m.both,m.window),2L))
    val view=published(s,m.both)
    assertEquals(row(written,m.both).matchedView,Some(view))
    assertEquals(places(written,m.both),List(word(view,"m0",0,6,"copper zinc")))
    // One vector, of the clause's text: the terms' vectors do not answer the request, and that one alone does.
    val q=card("copper AND zinc"); val parsed=ArchiveExpression.parse(q.expression)
    assertEquals(intercept[DomainError](s.archiveIndex.sourceSearch("a",q,parsed,List(ArchiveVector("copper",east),ArchiveVector("zinc",east)),ReadBudget.unrestricted)).code,"unavailable")
    assertEquals(s.archiveIndex.sourceSearch("a",q,parsed,List(ArchiveVector("copper zinc",east)),ReadBudget.unrestricted),written)
    // The list is not answered by clauses: each term by itself, as before.
    assertEquals(list(s,card("copper AND zinc")).rows.map(_.head.id).toSet-m.window,Set(m.both,m.split))
  }}

  test("F2 (OR.R13, OR.R14): a NOT word is not embedded and drops the found passages that hold it, in their text or in their tags: `copper NOT zinc` finds the session with `copper` in a piece without `zinc` and the one with `copper` alone, not the one whose only piece holds both and not the one whose piece is tagged `zinc`; an excluded text without a word excludes nothing") { withStore { s =>
    val m=metals(s)
    val tagged=publish(s,"a",head("sheet notes",List("copper sheet")),_ => far,_ => List("zinc"))
    val found=search(s,card("copper NOT zinc"))
    // The two pieces that hold the word score above the nearest piece; which of the two is first is the backend's.
    assertEquals((ids(found).take(2).toSet,ids(found).drop(2),found.page.total),(Set(m.split,m.one),List(m.window),3L))
    assertEquals(places(found,m.split),List(word(published(s,m.split),"m0",0,6,"copper")))
    assertEquals(places(found,m.one),List(word(published(s,m.one),"m0",0,6,"copper")))
    // An item without a word has nothing to exclude by: the request is answered as `copper` is.
    val plain=search(s,card("copper")); val wordless=search(s,card("copper NOT \"->\""))
    assertEquals(ids(plain).toSet,Set(m.window,m.both,m.split,m.one,tagged))
    assertEquals(wordless,plain)
  }}

  test("F2 (OR.R13), by meaning: `mode:semantic copper NOT zinc` finds every session with a piece that does not hold `zinc`, each by those pieces alone") { withStore { s =>
    val both=publish(s,"a",head("alloy notes",List("copper and zinc alloy")),_ => at(0.1))
    val split=publish(s,"a",head("pipe notes",List("copper pipe","zinc plate")),index => at(0.2+0.1*index))
    val one=publish(s,"a",head("lone notes",List("copper alone")),_ => at(0.4))
    val tagged=publish(s,"a",head("sheet notes",List("copper sheet")),_ => at(0.5),_ => List("zinc"))
    assertEquals(ids(search(s,card("mode:semantic copper"))),List(both,split,one,tagged),"without the exclusion: every session, the nearest first")
    val found=search(s,card("mode:semantic copper NOT zinc"))
    assertEquals((ids(found),found.page.total),(List(split,one),2L))
    assertEquals(places(found,split),List(piece(published(s,split),"m0",11,"copper")),"by its first piece alone: the second holds the word")
    assertEquals(places(found,one),List(piece(published(s,one),"m0",12,"copper")))
  }}

  test("ruling 6 of the unit, an excluded term of two words (4.6, OR.R13): `copper NOT (zinc tin)` is one clause whose one excluded term has the two items, and a found passage is left out when it holds every word of that term: of four sessions of one piece that holds `copper`, with neither of the two words, with `zinc` alone, with `tin` alone and with both, the first three are rows and are counted and the fourth is neither, in the default mode and by meaning; two excluded terms of one word each, `copper NOT zinc NOT tin`, leave the first alone") { withStore { s =>
    val List(neither,zinc,tin,both)=List("wire" -> "a copper wire","sheet" -> "copper and zinc","plate" -> "copper and tin","alloy" -> "copper with zinc and tin").zipWithIndex.map { case ((title,text),n) => publish(s,"a",head(s"$title notes",List(text)),_ => at(0.1*(n+1))) }: @unchecked
    val q=card("copper NOT (zinc tin)")
    ArchiveClauses.route(q,ArchiveExpression.parse(q.expression)) match {
      case ClauseRoute.Clauses(List(clause)) => assertEquals((clause.text,clause.excluded.map(_.items),clause.filter),("copper",Set(List("zinc","tin")),ArchiveExpression.True))
      case other => fail(s"not one clause: $other")
    }
    // Without the exclusion every one of the four is found: what is left out below is left out by the excluded term.
    assertEquals(answer(search(s,card("copper"))).map((found,total,more) => (found.toSet,total,more)),Right((Set(neither,zinc,tin,both),4L,false)))
    assertEquals((answer(search(s,q)).map((found,total,more) => (found.toSet,total,more)),answer(search(s,card("mode:semantic copper NOT (zinc tin)")))),
      (Right((Set(neither,zinc,tin),3L,false)),Right((List(neither,zinc,tin),3L,false))))
    // The other expression: two excluded terms, each of one word, and a passage is left out when it holds either.
    assertEquals((answer(search(s,card("copper NOT zinc NOT tin"))),answer(search(s,card("mode:semantic copper NOT zinc NOT tin")))),(Right((List(neither),1L,false)),Right((List(neither),1L,false))): (Answer,Answer))
  }}

  test("F4 (OR.R28): under a field that leaves few pieces the window is of the sessions that pass it: `project:rare needle` finds the three sessions of the project in the order of their nearest pieces, each with its two nearest pieces as evidence, where more pieces than a window of another project are nearer") { withStore { s =>
    filler(s,beyondWindow,project="other")
    val rare=List.tabulate(3)(n => publish(s,"a",head(s"rare $n",List.tabulate(10)(i => s"rare session $n passage $i"),project="rare"),i => at(0.3+0.01*(10*n+i))))
    for(mode <- List("","mode:semantic ")) {
      val found=search(s,card(s"${mode}project:rare needle"))
      assertEquals((ids(found),found.page.total),(rare,3L),mode)
      rare.foreach(session => assertEquals(places(found,session).map(place => (place.kind,place.span.messageId,place.operand,place.view)),
        List("m0","m1").map(message => (ArchiveMatchKind.Semantic,message,"needle",published(s,session))),mode))
    }
  }}

  test("F5 (OR.R29, OR.R32, OR.R39): a conversation of several passages is one row, ranked by its best piece: of a session with the nearest piece of all and another piece that holds the word, and a session of one piece between them, the first is the first row, with the word's place and then its nearest piece as its two places; a page of one row names the route's ranking in its cursor") { withStore { s =>
    val long=publish(s,"a",head("long notes",List("the nearest passage","a second passage","a copper kettle","a fourth passage","a fifth passage")),List(at(0.05),at(0.5),at(0.3),at(0.6),at(0.7)))
    val short=publish(s,"a",head("short notes",List("a passage between")),_ => at(0.2))
    val found=search(s,card("copper"))
    assertEquals((ids(found),found.page.total),(List(long,short),2L))
    val view=published(s,long)
    assertEquals(row(found,long).matchedView,Some(view))
    assertEquals(places(found,long),List(word(view,"m2",2,8,"copper"),piece(view,"m0",19,"copper")))
    assertEquals(places(found,short),List(piece(published(s,short),"m0",17,"copper")))
    val first=search(s,card("copper",limit=1))
    assertEquals((ids(first),first.page.total),(List(long),2L))
    assertEquals((position(first.page.nextCursor).ranking,position(first.page.nextCursor).id),(Some(ranking(s)),long.toString))
    assertEquals(ids(search(s,card("copper",limit=1,cursor=first.page.nextCursor))),List(short))
  }}

  test("ruling 6 of the unit, the order of a row's places (6.5, A7): a row's places stand in the order of its pieces' scores, the better first, also where the better piece does not hold the word and the other does: of a session whose nearest piece of all is without the word and whose other piece holds it, the last by the vector and the last by the words behind seventy pieces of another session, the first place is the nearest piece, a place by meaning, and the second the word's place; the session's score is its nearest piece's") { withStore { s =>
    // The scores, with k=60 (a piece's score in the default mode: 1/(k+its rank by the vector), and for a piece that
    // holds the words 1/(k+its rank by the words) more). `rowed`, piece m0: the nearest of all, without the word:
    // 1/61. `crowd`: seventy pieces that hold the word twice each, at the vector ranks 2 to 71 and the word ranks 1
    // to 70 (both backends rank a piece that holds the word more often higher). `rowed`, piece m1: holds the word
    // once and is the farthest but one: 1/(60+71)+1/(60+72), about 0.01521, less than 1/61, about 0.01639. (A piece
    // of both ranks scores below one of the first vector rank alone only from the ranks 62 and 63 on: so the crowd.)
    // `behind`: one piece without the word, the farthest, so that the row of `rowed` has a cursor behind it.
    val rowed=publish(s,"a",head("gate notes",List("the nearest passage","a copper latch")),List(at(0.05),at(0.9)))
    val crowd=publish(s,"a",head("crowd notes",List.tabulate(70)(n => s"copper copper crowd $n")),n => at(0.2+0.005*n))
    val behind=publish(s,"a",head("door notes",List("a wooden door")),_ => at(1.5))
    val found=search(s,card("copper"))
    assertEquals((ids(found),found.page.total),(List(crowd,rowed,behind),3L))
    val view=published(s,rowed)
    assertEquals(places(found,rowed),List(piece(view,"m0",19,"copper"),word(view,"m1",2,8,"copper")))
    // The row's score is its nearest piece's, 1/61, which is the flat score's number: the piece with the word scores no higher.
    val second=search(s,card("copper",limit=1,cursor=search(s,card("copper",limit=1)).page.nextCursor))
    assertEquals((ids(second),position(second.page.nextCursor).score),(List(rowed),flat))
  }}

  test("F6 (OR.R28): a field under OR restricts the window of its own clause and of no other: `(project:x AND amber) OR (project:y AND basalt)` finds the session of x by `amber` and the two of y by `basalt`, where more pieces than a window of a third project are nearer to both; `(project:x OR project:y) amber` is one clause, which finds the three by `amber`") { withStore { s =>
    filler(s,beyondWindow,project="v")
    val x=publish(s,"a",head("first notes",List("a passage of the first"),project="x",time=Some("2026-03-01T00:00:00Z")),_ => at(0.2))
    val y=publish(s,"a",head("second notes",List("a passage of the second"),project="y",time=Some("2026-02-01T00:00:00Z")),_ => at(0.3))
    val z=publish(s,"a",head("third notes",List("a passage of the third"),project="y",time=Some("2026-01-01T00:00:00Z")),_ => at(0.4))
    def operands(result: ArchiveSearchResult): List[(UUID,List[(ArchiveMatchKind,String)])] = result.evidence.map(evidence => evidence.sessionId -> evidence.matches.map(place => (place.kind,place.operand)))
    val either=search(s,card("(project:x AND amber) OR (project:y AND basalt)"))
    // Each clause's nearest piece has one score: the newer of the two sessions first; then the second nearest of y.
    assertEquals((ids(either),either.page.total),(List(x,y,z),3L))
    assertEquals(operands(either),List(x -> List((ArchiveMatchKind.Semantic,"amber")),y -> List((ArchiveMatchKind.Semantic,"basalt")),z -> List((ArchiveMatchKind.Semantic,"basalt"))))
    val one=search(s,card("(project:x OR project:y) amber"))
    assertEquals((ids(one),one.page.total),(List(x,y,z),3L))
    assertEquals(operands(one),List(x,y,z).map(_ -> List((ArchiveMatchKind.Semantic,"amber"))))
  }}

  test("F7 (OR.R29, OR.R39): pages and cursors: twelve sessions of which two have one score are two pages of ten and of two, each session once, in the order of the scores and the equal two by their last timestamps, the newer first; the total is twelve on both; the cursor is of version 4, names the route's ranking, binds the reader, the expression, the column and the direction and carries the last row's score as a plain decimal text, its timestamp and its id; a cursor of the list's ranking is refused before a vector is asked for, and the list and a request that is not answered by clauses refuse this one") { withStore { s =>
    // The piece of session n at the angle 0.1*(n+1) from the query's vector, but the eleventh at the tenth's; the
    // later a session, the newer: of the two at one vector the eleventh is the newer.
    def angle(n: Int): Double = if(n==10) 1.0 else 0.1*(n+1)
    val sessions=List.tabulate(12)(n => publish(s,"a",head(s"notes $n",List(s"passage $n"),time=Some(f"2026-01-${n+1}%02dT00:00:00Z")),_ => at(angle(n))))
    val expected=sessions.take(9)++List(sessions(10),sessions(9),sessions(11))
    val q=card("mode:semantic anything")
    val first=search(s,q); val second=search(s,q.copy(cursor=first.page.nextCursor))
    assertEquals((ids(first),ids(second)),(expected.take(10),expected.drop(10)))
    assertEquals((first.page.total,second.page.total,second.page.nextCursor),(12L,12L,None))
    val cursor=cursorJson(first.page.nextCursor.getOrElse(fail("the first page has a next"))).hcursor
    assertEquals((cursor.get[Int]("version"),cursor.get[String]("ranking")),(Right(ArchiveRanking.namedCursorVersion),Right(ranking(s))))
    assertEquals((cursor.get[String]("query"),cursor.get[String]("owner"),cursor.get[String]("sort"),cursor.get[String]("direction")),
      (Right(Wire.hash(q.expression)),Right(Wire.hash("a")),Right(ArchiveSort.LastTimestamp.toString),Right(SortDirection.Desc.toString)))
    val last=position(first.page.nextCursor)
    assert(last.score.matches("-?[0-9]+(\\.[0-9]+)?"),s"a plain decimal text: ${last.score}")
    assertEquals((last.timestamp,last.id),(ArchiveRows.key(ArchiveSort.LastTimestamp,first.page.rows.last).map(_.text),sessions(10).toString))
    // A cursor of the list's ranking, with no vector given: refused for the cursor, before a vector is missed.
    val ofList=list(s,q.copy(limit=1)).nextCursor.getOrElse(fail("the list's page of one row has a next"))
    val parsed=ArchiveExpression.parse(q.expression)
    assertEquals(intercept[DomainError](s.archiveIndex.sourceSearch("a",q.copy(cursor=Some(ofList)),parsed,Nil,ReadBudget.unrestricted)).code,"invalid")
    // This route's cursor: the list, a request in another mode, another expression and another reader refuse it.
    assertEquals(intercept[DomainError](list(s,q.copy(cursor=first.page.nextCursor))).code,"invalid")
    assertEquals(intercept[DomainError](search(s,card("mode:lexical anything",cursor=first.page.nextCursor))).code,"invalid")
    assertEquals(intercept[DomainError](search(s,card("mode:semantic something",cursor=first.page.nextCursor))).code,"invalid")
    assertEquals(intercept[DomainError](search(s,q.copy(cursor=first.page.nextCursor),reader="b")).code,"invalid")
  }}

  if(adapter.has(StorePart.SecondSpace))
  test("F8 (OR.R34, OR.R45, OR.R52; the owner's answer Q142): a session published under another embedding space stays found by a word of its pieces, in its published view with the word's place as its evidence, and by a word of its title, in the head's view without evidence; by meaning it is not found; an excluded word drops its piece as any other; such a session of an owner the reader may not read is no row and is not counted") { withStore { first =>
    val embedded=publish(first,"a",head("bridge notes",List("a copper bridge")),_ => east)
    val waiting=publish(first,"a",head("kettle notes",List("a copper kettle")),_ => east)
    val titled=publish(first,"a",head("copper notes",List("an iron gate")),_ => east)
    val unworded=publish(first,"a",head("gate notes",List("a wooden gate")),_ => east)
    val shared=publish(first,"b",head("lamp notes",List("a copper lamp")),_ => east)
    val unread=publish(first,"c",head("coin notes",List("copper copper copper coin")),_ => east)
    first.share("b","a")
    // The start under another embedding space queues every session again; one is embedded again, the others fail and wait.
    val s=first.under(EmbeddingSpaceCases.space(first.config,"space-2"))
    for(owner <- List("a","b","c")) Iterator.continually(s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300)).takeWhile(_.nonEmpty).flatten.foreach { taken =>
      if(taken.sessionId==embedded) assert(s.archive.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=embedded,summary=passage),east))))
      else s.archive.fail(taken,"annotation-decision-unmatched",IndexingStage.Annotation)
    }
    assertEquals((s.search.embeddingProgress("a"),s.search.embeddingProgress("c")),(EmbeddingProgress(1,0,4),EmbeddingProgress(0,0,1)))
    val found=search(s,card("copper"))
    assertEquals((ids(found).toSet,found.page.total),(Set(embedded,waiting,titled,shared),4L))
    val view=published(s,waiting)
    assertEquals((row(found,waiting).matchedView,places(found,waiting)),(Option(view),List(word(view,"m0",2,8,"copper"))))
    assertEquals((row(found,shared).matchedView,places(found,shared)),(Option(published(s,shared)),List(word(published(s,shared),"m0",2,8,"copper"))))
    assertEquals((row(found,titled).matchedView,places(found,titled)),(Option(headView),Nil))
    assert(row(found,titled).publishedView.nonEmpty)
    // The list finds them too, as before.
    assertEquals(list(s,card("copper")).rows.map(_.head.id).toSet,Set(embedded,waiting,titled,shared))
    val excluded=search(s,card("copper NOT kettle"))
    assertEquals((ids(excluded).toSet,excluded.page.total),(Set(embedded,titled,shared),3L))
    val meant=search(s,card("mode:semantic copper"))
    assertEquals((ids(meant),meant.page.total),(List(embedded),1L))
    // The owner of the session that reader a may not read finds it, by its words: it is hidden from a, not lost.
    assertEquals(ids(search(s,card("copper"),reader="c")),List(unread))
    assert(!ids(found).contains(unworded))
  }}

  test("F9 (OR.R41, OR.R48): a piece that two clauses find is one of its session's pieces once, at the better of its two scores, and fills one place: for `copper OR zinc` a session with the two words in one piece has that piece as its first place, with the operand of the clause in which it scores better, and another piece as its second; the session's score is the score it has for that clause alone") { withStore { s =>
    // By the vector of `copper` the piece with the words is the third nearest of its session; by that of `zinc` the nearest.
    val three=publish(s,"a",head("alloy notes",List("copper and zinc","an iron gate","a tin roof")),List(at(0.9),at(0.3),at(0.5)))
    val behind=publish(s,"a",head("door notes",List("a wooden door")),_ => at(2.0))
    val vectors=Map("zinc" -> at(1.0))
    val found=search(s,card("copper OR zinc"),vectors=vectors)
    assertEquals((ids(found),found.page.total),(List(three,behind),2L))
    val view=published(s,three)
    assertEquals(places(found,three),List(word(view,"m0",11,15,"zinc"),piece(view,"m1",12,"copper")))
    def score(expression: String): BigDecimal = {
      val first=search(s,card(expression,limit=1),vectors=vectors)
      assertEquals(ids(first),List(three),expression)
      BigDecimal(position(first.page.nextCursor).score)
    }
    assertEquals(score("copper OR zinc"),score("zinc"))
    assert(score("zinc")>score("copper"),"by the vector of `zinc` the piece is nearer: its score is the better one")
  }}

  test("H1 (OR.R31, OR.R32, OR.R34, OR.R48): a title alone finds a session: a published session whose title holds the word and whose pieces are outside the window is a row in the head's view, without evidence, with the flat score, which the nearest piece without the word has too: the newer of the two rows is the first") { withStore { s =>
    val window=filler(s,beyondWindow,time=Some("2025-01-01T00:00:00Z"))
    val titled=publish(s,"a",head("harbour notes",List("an unrelated passage"),time=Some("2026-02-01T00:00:00Z")),_ => far)
    val found=search(s,card("harbour"))
    assertEquals((ids(found),found.page.total),(List(titled,window),2L))
    assertEquals((row(found,titled).matchedView,places(found,titled)),(Option(headView),Nil))
    assert(row(found,titled).publishedView.nonEmpty)
    // Its score, from the cursor of a page of one row with a second session of a title behind it.
    val second=publish(s,"a",head("harbour log",List("another unrelated passage"),time=Some("2026-01-15T00:00:00Z")),_ => far)
    val one=search(s,card("harbour",limit=1))
    assertEquals((ids(one),one.page.total),(List(titled),3L))
    assertEquals(position(one.page.nextCursor),Position(Some(ranking(s)),flat,ArchiveRows.key(ArchiveSort.LastTimestamp,one.page.rows.head).map(_.text),titled.toString))
    assertEquals(ids(search(s,card("harbour",limit=1,cursor=one.page.nextCursor))),List(second))
  }}

  test("H2 (OR.R13, OR.R45): an excluded word in another metadata value of the head unmakes the match by the title: `harbour NOT zinc` does not find the session of the project `zinc`, and finds the one of the project `tin`") { withStore { s =>
    val window=filler(s,beyondWindow)
    publish(s,"a",head("harbour notes",List("an unrelated passage"),project="zinc"),_ => far)
    val tin=publish(s,"a",head("harbour notes",List("another unrelated passage"),project="tin"),_ => far)
    val found=search(s,card("harbour NOT zinc"))
    assertEquals((ids(found).toSet,found.page.total),(Set(window,tin),2L))
    assertEquals((row(found,tin).matchedView,places(found,tin)),(Option(headView),Nil))
  }}

  test("H3 (OR.R31, OR.R34): a head that is not published is found by a word of its title: a row in the head's view, without a published view and without evidence") { withStore { s =>
    val never=s.archive.ingest("a",head("harbour log",List("never indexed"))).sessionId
    val found=search(s,card("harbour"))
    assertEquals((ids(found),found.page.total),(List(never),1L))
    assertEquals((row(found,never).matchedView,row(found,never).publishedView,places(found,never)),(Option(headView),None,Nil))
  }}

  test("H4 (OR.R29, OR.R39): sessions of one score are ordered by their last timestamps, the newer first, one without a timestamp last, and two of one timestamp by their ids: five sessions found by their titles alone, in a page of ten and in a chain of pages of one, each once, with a total of five on every page") { withStore { s =>
    def titled(title: String,time: Option[String]): UUID = s.archive.ingest("a",head(title,List("never indexed"),time=time)).sessionId
    val newer=titled("harbour one",Some("2026-03-01T00:00:00Z")); val older=titled("harbour two",Some("2026-02-01T00:00:00Z")); val timeless=titled("harbour three",None)
    val pair=List(titled("harbour four",Some("2026-01-15T00:00:00Z")),titled("harbour five",Some("2026-01-15T00:00:00Z"))).sortBy(_.toString)
    val expected=List(newer,older)++pair:+timeless
    val whole=search(s,card("harbour"))
    assertEquals((ids(whole),whole.page.total,whole.page.nextCursor),(expected,5L,None))
    var cursor=Option.empty[String]; var chain=List.empty[UUID]; var more=true
    while(more) {
      assert(chain.size<expected.size,"the chain ends with the last session")
      val one=search(s,card("harbour",limit=1,cursor=cursor))
      assertEquals(one.page.total,5L); chain++=ids(one); cursor=one.page.nextCursor; more=cursor.nonEmpty
      if(more) assertEquals((position(cursor).ranking,position(cursor).score,position(cursor).id),(Some(ranking(s)),flat,chain.last.toString))
    }
    assertEquals(chain,expected)
  }}

  test("H5 (OR.R31, OR.R48): a session takes the larger of its best piece's score and the flat one, and a title adds nothing to a piece: a session of a title with the word and of a piece without it, the 900th nearest, has the flat score: it stands between a newer and an older session of a title alone, before the session of the nearest piece, which is older still; its row is matched in the published view, with its piece as its evidence") { withStore { s =>
    val window=filler(s,899,time=Some("2025-01-01T00:00:00Z"))
    val planned=publish(s,"a",head("harbour plan",List("a passage without the word"),time=Some("2026-02-01T00:00:00Z")),_ => at(0.3))
    val later=s.archive.ingest("a",head("harbour later",List("never indexed"),time=Some("2026-03-01T00:00:00Z"))).sessionId
    val earlier=s.archive.ingest("a",head("harbour earlier",List("never indexed either"),time=Some("2026-01-01T00:00:00Z"))).sessionId
    val found=search(s,card("harbour"))
    assertEquals((ids(found),found.page.total),(List(later,planned,earlier,window),4L))
    val view=published(s,planned)
    assertEquals((row(found,planned).matchedView,places(found,planned)),(Option(view),List(piece(view,"m0",26,"harbour"))))
  }}

  test("H6 (OR.R46): by meaning no session is found by a metadata value: `mode:semantic harbour` finds the session of the title while its piece is in the window, and not when more pieces than a window of another session are nearer") { withStore { s =>
    val titled=publish(s,"a",head("harbour notes",List("an unrelated passage")),_ => at(0.3))
    val near=search(s,card("mode:semantic harbour"))
    assertEquals((ids(near),near.page.total),(List(titled),1L))
    assertEquals((row(near,titled).matchedView,places(near,titled)),(Option(published(s,titled)),List(piece(published(s,titled),"m0",20,"harbour"))))
    val window=filler(s,beyondWindow)
    val crowded=search(s,card("mode:semantic harbour"))
    assertEquals((ids(crowded),crowded.page.total),(List(window),1L))
  }}

  test("H7 (D1 for a head's metadata): for a written AND one metadata value has to hold both texts: `harbour AND granite` finds the session with both words in its title and not the one with a word in its title and the other in its project; the list finds both") { withStore { s =>
    val apart=s.archive.ingest("a",head("harbour",List("never indexed"),project="granite")).sessionId
    val together=s.archive.ingest("a",head("harbour granite",List("never indexed either"))).sessionId
    val found=search(s,card("harbour AND granite"))
    assertEquals((ids(found),found.page.total),(List(together),1L))
    assertEquals((row(found,together).matchedView,places(found,together)),(Option(headView),Nil))
    assertEquals(list(s,card("harbour AND granite")).rows.map(_.head.id).toSet,Set(apart,together))
  }}

  test("OR.R45: a head is found by a metadata value only where the reader may read it, its owner's indexing is on and it passes the clause's fields; it is counted so too") { withStore { s =>
    val own=s.archive.ingest("a",head("harbour own",List("never indexed"))).sessionId
    val elsewhere=s.archive.ingest("a",head("harbour elsewhere",List("never indexed"),project="elsewhere")).sessionId
    val shared=s.archive.ingest("b",head("harbour shared",List("never indexed"))).sessionId
    s.archive.ingest("c",head("harbour unread",List("never indexed")))
    s.share("b","a")
    def found(expression: String): (Set[UUID],Long) = { val result=search(s,card(expression)); (ids(result).toSet,result.page.total) }
    assertEquals(found("harbour"),(Set(own,elsewhere,shared),3L))
    assertEquals(found("project:project harbour"),(Set(own,shared),2L),"the clause's field")
    assertEquals(found("harbour OR (project:elsewhere AND absent)"),(Set(own,elsewhere,shared),3L),"a field of another clause does not restrict this one")
    s.chooseIndexing("b",false)
    assertEquals(found("harbour"),(Set(own,elsewhere),2L),"an owner whose indexing is off")
  }}

  test("ruling 6 of the unit (who may be found): a member of one group finds nothing of an owner who is a member of another group alone: reader a, in a group with owner b, finds b's session by a word and by meaning, and neither the session of owner c with the word in a piece nor the one with the word in its title alone, as a row or in a count, where c is in a group with d and a is not; d finds both of c's") { adapter.store(ClaimOrderFixtures.withUsers(Fixtures.config(),"d")) { s =>
    // On PostgreSQL `share` makes a group of the two: a and b are the members of one, c and d of another, and no
    // group holds a and c. (The in-memory archive's `share` is a relation of pairs: there d reads c's and a reads b's.)
    s.share("b","a"); s.share("c","d")
    val shared=publish(s,"b",head("lamp notes",List("a copper lamp")),_ => east)
    val pieced=publish(s,"c",head("coin notes",List("a copper coin")),_ => at(0.1))
    val titled=publish(s,"c",head("copper ledger",List("an iron gate")),_ => at(0.2))
    // Reader a: b's session alone, in a page of one row (which a count of a hidden session would give a next page),
    // in a whole page and by meaning.
    assertEquals((answer(search(s,card("copper",limit=1))),answer(search(s,card("copper"))),answer(search(s,card("mode:semantic copper")))),
      (Right((List(shared),1L,false)),Right((List(shared),1L,false)),Right((List(shared),1L,false))): (Answer,Answer,Answer))
    // The control, and the same rule from the other group: the member of c's group finds both of c's, in the default
    // mode (the one by its piece, the other by its title and by its piece in the window) and by meaning, and
    // nothing of b's.
    for(mode <- List("","mode:semantic ")) assertEquals(answer(search(s,card(s"${mode}copper"),reader="d")).map((found,total,more) => (found.toSet,total,more)),Right((Set(pieced,titled),2L,false)),mode)
  }}

  test("OR.R40: an expression whose every clause is dropped is answered with no row and a total of zero, by relevance and over candidate sets, and asks for no vector") { withStore { s =>
    publish(s,"a",head("copper notes",List("a copper kettle")),_ => east)
    val q=card("copper AND NOT copper"); val parsed=ArchiveExpression.parse(q.expression)
    assertEquals(ArchiveClauses.route(q,parsed),ClauseRoute.Clauses(Nil))
    assertEquals(s.archiveIndex.sourceSearch("a",q,parsed,Nil,ReadBudget.unrestricted),
      ArchiveSearchResult(ArchiveResult(Nil,0L,None,ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg),true),Nil))
  }}

  test("OR.R43, OR.R33: a request that is answered by clauses is refused as a search is refused today: without the vector of a clause's text, for a retired view of a place, for a budget of one byte less than it charges, for a result beyond the read's own bound, and when an owner's indexing is switched during the read") { withStore { s =>
    val session=publish(s,"a",head("kettle notes",List("a copper kettle","an iron gate")),index => at(0.1*(index+1)))
    val q=card("copper"); val parsed=ArchiveExpression.parse(q.expression)
    assertEquals(intercept[DomainError](s.archiveIndex.sourceSearch("a",q,parsed,Nil,ReadBudget.unrestricted)).code,"unavailable")
    // Every charge reaches the caller; the same search of the same state charges the same; one byte less returns nothing.
    for(expression <- List("copper","mode:semantic copper","copper OR iron")) {
      var charges=List.empty[Long]
      val result=search(s,card(expression),budget=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charges:+=bytes }))
      assertEquals((result,ids(result)),(search(s,card(expression)),List(session)),expression)
      assert(charges.sum>0 && charges.sum<=ArchiveSearchPolicy.maximumSourceBytes,expression)
      def limited(bytes: Long): ReadBudget = ReadBudget.admitted(ReadAdmission.limited(bytes).unsafeRunSync()(using cats.effect.unsafe.implicits.global))
      assertEquals(search(s,card(expression),budget=limited(charges.sum)),result,expression)
      assertEquals(intercept[DomainError](search(s,card(expression),budget=limited(charges.sum-1))).code,"read-budget",expression)
    }
    assertEquals(intercept[DomainError](search(s,card("copper",limit=ArchiveSearchPolicy.maximumPageSize+1))).code,"invalid")
    var change=Option.empty[() => Unit]
    val switching=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { change.foreach(_()); change=None } })
    change=Some(() => s.chooseIndexing("c",false))
    assertEquals(intercept[DomainError](search(s,card("copper"),budget=switching)).code,"unavailable")
    s.retire(published(s,session).generationId.get)
    assertEquals(intercept[DomainError](search(s,card("copper"))).code,"indexed-view-retired")
  }}
}
final class ArchiveClauseSearchDummyTest extends ArchiveClauseSearchContract(MemoryAdapter,"0.01639344262295082")
final class ArchiveClauseSearchPostgresTest extends ArchiveClauseSearchContract(PostgresAdapter,"0.01639344262295081967")
// The same cases with the configured embedding space in the form `piece`
// (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26), as ArchiveIndexContract has them.
final class ArchiveClauseSearchDummyPieceTest extends ArchiveClauseSearchContract(new MemoryFormAdapter(SpaceForm.Piece),"0.01639344262295082")
final class ArchiveClauseSearchPostgresPieceTest extends ArchiveClauseSearchContract(new PostgresFormAdapter(SpaceForm.Piece),"0.01639344262295081967")
