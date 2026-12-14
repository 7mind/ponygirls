package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.{Base64,UUID}
import scala.concurrent.duration.*

/** What is typed together is one term (owner decisions Q111 and Q112), on PostgreSQL: one embedding request, one
  * window, one rank and, in the default mode, one word relation and one metadata relation a term; the term's word part
  * (every item in one passage or in one metadata value); its place of evidence; its score; and the size of the search
  * that was refused. What every store keeps of a term is ArchiveIndexContract's; what the parser makes of an expression
  * is ArchiveTermExpressionTest's.
  *
  * A case that asserts membership by words arranges, as ArchiveWordSearchTest does, that no window selects a session
  * under test: one session of the reader ([[filler]]) holds more pieces than a window, each nearer to every term's
  * vector than any piece under test.
  *
  * The cases run once for each stored form of the configured embedding space
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26 as its section 17 amends it, A21): the form
  * `text`, in which a start of this tree registers a space, and the form `piece`, on which the unit of these cases
  * was built and is deployed. */
abstract class ArchiveOneTermCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=5.minutes
  /** The vector of every term. */
  private val west=List(-1.0,0.0,0.0)
  /** The vector of the pieces under test of a membership case: the farthest from every term's. */
  private val east=List(1.0,0.0,0.0)
  private val beyondWindow=200
  private val absent="absentterm"
  /** The owner's search of 2026-12-07. */
  private val sentence="which sessions worked on code quality reviews through lenses and subagents"
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(run)
  private def snapshot(title: String,texts: List[String]): IngestRequest = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,None,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    base.copy(metadata=base.metadata.copy(title=title,tags=Nil),messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  private def claim(s: PostgresStore,owner: String,session: UUID): Claim = {
    val taken=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(taken.sessionId,session)
    taken
  }
  /** A session of `owner` with one piece a message, the piece of ordinal `n` with `vector(n)` and the summary "a passage". */
  private def publish(s: PostgresStore,owner: String,request: IngestRequest,vector: Int => List[Double]): UUID = {
    val session=s.postgres.ingest(owner,request).sessionId
    val pieces=Fragments.split(request.messages).zipWithIndex.map((chunk,ordinal) => IndexedChunk(chunk.copy(sessionId=session,summary="a passage"),vector(ordinal)))
    assertEquals(pieces.size,request.messages.size,"one piece a message")
    assert(s.postgres.publish(claim(s,owner,session),pieces))
    session
  }
  private def stored(s: PostgresStore,texts: String*): UUID = publish(s,"a",snapshot("stored",texts.toList),_ => east)
  /** A session of reader a with more pieces than a window holds, each within 0.00001 of every term's vector. */
  private def filler(s: PostgresStore): UUID = {
    val session=s.postgres.ingest("a",snapshot("filler",List("filler"))).sessionId
    s.storePublication(claim(s,"a",session),List.tabulate(SearchPolicy.candidatesPerLeg+beyondWindow)(index =>
      IndexedChunk(Chunk(UUID.randomUUID(),session,"filler","filler",Nil,Nil,0.0),List(-1.0,(index+1)*0.00001,0.0))))
    session
  }
  private def literal(item: String): String = Json.fromString(item).noSpaces
  private def query(expression: String,relevance: Boolean=false,limit: Int=100): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,relevance)
  private def vectors(parsed: ParsedArchiveExpression): List[ArchiveVector] = if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,west))
  private def browse(s: PostgresStore,q: ArchiveQuery): ArchiveResult = { val parsed=ArchiveExpression.parse(q.expression); s.archiveIndex.browse("a",q,parsed,vectors(parsed)) }
  private def search(s: PostgresStore,q: ArchiveQuery,budget: ReadBudget=ReadBudget.unrestricted): ArchiveSearchResult = { val parsed=ArchiveExpression.parse(q.expression); s.archiveIndex.sourceSearch("a",q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,west)),budget) }
  private def rows(s: PostgresStore,expression: String): List[ArchiveRow] = browse(s,query(expression)).rows
  /** The corpus of a membership case: the filler, which the window of every term selects and nothing else. */
  private final class Corpus(val s: PostgresStore) {
    val filler: UUID = ArchiveOneTermCases.this.filler(s)
    def windowAlone(): Unit = assertEquals(rows(s,absent).map(_.head.id),List(filler),"the window of a term selects the filler alone")
    /** The sessions an expression selects beside the filler. */
    def found(expression: String): Set[UUID] = rows(s,expression).map(_.head.id).toSet-filler
    def row(expression: String,session: UUID): ArchiveRow = rows(s,expression).find(_.head.id==session).getOrElse(fail(s"$expression does not select the session"))
  }
  private def statement(s: PostgresStore,expression: String,relevance: Boolean): ArchiveSql = {
    val parsed=ArchiveExpression.parse(expression)
    s.archiveIndex.statement("a",query(expression,relevance),parsed,vectors(parsed),None,Some(PostgresAdapter.stored(s.db,s.config)))
  }
  /** The relations of a page statement that are a text operand's, by their letter: `q` the word query, `w` the pieces
    * whose word list matches it, `v` the heads with a metadata value that does, `a` the window, `r` the ranks in it,
    * `l`, `g` and `e` the literal relations of mode:lexical. */
  private def relations(sql: ArchiveSql): Map[Char,Int] =
    "[, ]([qwvarlge])[0-9]+ AS MATERIALIZED\\(".r.findAllMatchIn(sql.text).map(_.group(1).head).toList.groupMapReduce(identity)(_ => 1)(_+_)
  private def count(s: PostgresStore,sql: String,args: Sql.Param*): Int = s.db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)
  /** Leaves no entry of the word index pending, as a vacuumed index has none. A fixture whose case reads which
    * relation the planner chose for the word lists ends with this. The index takes new entries into a pending list
    * first (`fastupdate`). An insert that grows the list past `gin_pending_list_limit` merges it into the index, and
    * so does an autovacuum worker when it visits the table; a manual `ANALYZE` does not. The planner charges a scan
    * of the index for every page of the list, so what a fixture's last merge left decides between the index and a
    * sequential scan of the lists, and an autovacuum pass while the fixture is written moves that merge. Measured on
    * 2026-12-08 (PostgreSQL 18.7) with the 5,000 passages of the case of the sentence: written undisturbed they
    * leave 222 pages pending and the index costs 1,050 against the sequential scan's 1,298; one merge more, after
    * the 8th to 14th or the 24th to 31st of the 40 publications, leaves 282 to 500 pages, and the planner takes the
    * sequential scan (index 1,301 to 2,228); with a pass every three seconds 8 of 14 runs of the case failed so.
    * With the list empty the index costs 103 to 107, whenever a merge or a vacuum came before. */
  private def settled(s: PostgresStore): Unit = s.db.transaction { c => Sql.exec(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex); () }
  private def text(s: PostgresStore,sql: String,args: Sql.Param*): String = s.db.transaction(c => Sql.one(c,sql,args*)(_.getString(1)).get)
  private def cursorJson(value: String): Json = Wire.parse(new String(Base64.getUrlDecoder.decode(value),UTF_8))
  private def changeCursor(value: String)(change: Json => Json): String = Base64.getUrlEncoder.withoutPadding.encodeToString(change(cursorJson(value)).noSpaces.getBytes(UTF_8))

  private final class CountingEmbedder extends Embedder {
    var queries=List.empty[String]
    def query(owner: String,text: String): IO[List[Double]] = IO { queries=queries:+text; west }
    def documents(owner: String,texts: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("an archive read must not embed documents"))
  }
  test("specified: a term is embedded once, with its text; terms that a written operator joins once each; mode:lexical never") { database { s =>
    val embedder=new CountingEmbedder; val db=s.db; val archive=s.postgres; val config=s.config
    val app=new Application(archive,archive,new PostgresSearch(db,archive,config),embedder,new Auth(db,config),new PostgresEpochs(db),new CollectorProgress(new PostgresCollectorProgressStore(db),Clock.systemUTC()),s.archiveIndex,new PostgresActivity(db,Clock.systemUTC()),new PostgresExpressionHintIndex(db,archive,Clock.systemUTC()),ModelFixtures.usage(config))
    stored(s,"lenses and subagents")
    val reader=Identity(UserInfo("a","a",List(Scope.Read)),false,"synthetic")
    // The list as the browser's operation, the search as the source read it is (its dispatch needs a browser session).
    def asked(expression: String,search: Boolean): List[String] = {
      embedder.queries=Nil
      val q=query(expression,relevance=true,limit=10)
      if(search) app.read(ReadAccess.current(reader),Operation.ArchiveSearch(q)).unsafeRunSync() else app.operation(reader,ClientEnvelope(UUID.randomUUID(),Operation.Archive(q))).unsafeRunSync()
      embedder.queries
    }
    for(operation <- List(false,true)) {
      assertEquals(asked(sentence,operation),List(sentence),"the default mode")
      assertEquals(asked("mode:semantic "+sentence,operation),List(sentence),"mode:semantic")
      assertEquals(asked(sentence+" mode:hybrid project:project",operation),List(sentence),"a directive and a field are not part of the text")
      // The list embeds each term; a search that is answered by clauses the one text of each clause, and no negated text.
      assertEquals(asked("alpha AND beta",operation),if(operation) List("alpha beta") else List("alpha","beta"))
      assertEquals(asked("alpha NOT beta",operation),if(operation) List("alpha") else List("alpha","beta"))
      assertEquals(asked("alpha beta OR gamma delta",operation),List("alpha beta","gamma delta"))
      assertEquals(asked("lenses "+literal("code quality")+" reviews",operation),List("lenses code quality reviews"),"a quoted item without its quotation marks")
      assertEquals(asked("(alpha beta) OR "+literal("alpha beta"),operation),List("alpha beta"),"two terms of one text are embedded once")
      assertEquals(asked("mode:lexical "+sentence,operation),Nil)
    }
    // A cursor of the other ranking is refused before anything is embedded: the list's by a search that is answered
    // by clauses, and that search's by the list.
    val q=query("alpha AND beta",relevance=true,limit=10)
    def positioned(ranking: ArchiveRanking): ArchiveQuery = q.copy(cursor=Some(ArchivePaging.relevanceCursor(q,"a",ranking,"0.01639344262295081967",None,UUID.randomUUID())))
    embedder.queries=Nil
    val refusals=List(
      intercept[DomainError](app.read(ReadAccess.current(reader),Operation.ArchiveSearch(positioned(PostgresArchiveIndex.ranking))).unsafeRunSync()),
      intercept[DomainError](app.operation(reader,ClientEnvelope(UUID.randomUUID(),Operation.Archive(positioned(ArchiveRanking.named("postgres-clauses-1",ArchiveRanking.unnamed.score))))).unsafeRunSync()))
    assertEquals((refusals.map(refused => (refused.code,refused.detail)),embedder.queries),(List.fill(2)(("invalid","invalid archive cursor")),Nil))
  }}

  /** An embedding service that fails: every request of a query's vector is counted and refused. */
  private final class FailingEmbedder extends Embedder {
    var queries=List.empty[String]
    def query(owner: String,text: String): IO[List[Double]] = IO { queries=queries:+text }.flatMap(_ => IO.raiseError(new RuntimeException("the embedding service is down")))
    def documents(owner: String,texts: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("an archive read must not embed documents"))
  }
  test("ruling 6 of unit D of the one retrieval (6.2, OR.R40): a search whose every clause is dropped asks for no embedding: `alpha AND NOT alpha` is answered through the application with no row and a total of zero and sends the embedding service no request, and with an embedding service that fails the answer is the same and not `unavailable`; the list of the same expression embeds its term, and the search of `alpha` is refused `unavailable` by that service") { database { s =>
    val db=s.db; val archive=s.postgres; val config=s.config
    def application(embedder: Embedder): Application = new Application(archive,archive,new PostgresSearch(db,archive,config),embedder,new Auth(db,config),new PostgresEpochs(db),new CollectorProgress(new PostgresCollectorProgressStore(db),Clock.systemUTC()),s.archiveIndex,new PostgresActivity(db,Clock.systemUTC()),new PostgresExpressionHintIndex(db,archive,Clock.systemUTC()),ModelFixtures.usage(config))
    stored(s,"alpha and beta")
    val reader=Identity(UserInfo("a","a",List(Scope.Read)),false,"synthetic")
    val q=query("alpha AND NOT alpha",relevance=true,limit=10)
    assertEquals(ArchiveClauses.route(q,ArchiveExpression.parse(q.expression)),ClauseRoute.Clauses(Nil))
    val empty=Result.ArchiveSearch(ArchiveSearchResult(ArchiveResult(Nil,0L,None,ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg),true),Nil))
    def searched(app: Application,asked: ArchiveQuery): Either[(String,String),Result] =
      try Right(app.read(ReadAccess.current(reader),Operation.ArchiveSearch(asked)).unsafeRunSync()) catch { case refused: DomainError => Left((refused.code,refused.detail)) }
    val counting=new CountingEmbedder; val failing=new FailingEmbedder
    assertEquals((searched(application(counting),q),counting.queries,searched(application(failing),q),failing.queries),(Right(empty),Nil,Right(empty),Nil))
    // The controls: the list of the same expression is not answered by clauses and embeds its term; a search with a
    // clause asks the failing service for the clause's text and is refused.
    application(counting).operation(reader,ClientEnvelope(UUID.randomUUID(),Operation.Archive(q))).unsafeRunSync()
    assertEquals(counting.queries,List("alpha"))
    assertEquals((searched(application(failing),query("alpha",relevance=true,limit=10)),failing.queries),(Left(("unavailable","query embedding unavailable")),List("alpha")))
  }}

  test("specified: the statement of a sentence has one window and one rank, and in the default mode one word relation and one metadata relation") { database { s =>
    assertEquals(relations(statement(s,sentence,true)),Map('q'->1,'w'->1,'v'->1,'a'->1,'r'->1),"hybrid, ordered by relevance")
    assertEquals(relations(statement(s,sentence,false)),Map('q'->1,'w'->1,'v'->1,'a'->1),"hybrid")
    assertEquals(relations(statement(s,"mode:semantic "+sentence,true)),Map('a'->1,'r'->1),"semantic")
    // One vector leg: the statement counts one window's rows for SemanticLeg, in both modes.
    def legs(expression: String): Int = "AS ann_rows_[0-9]+".r.findAllIn(statement(s,expression,true).text).size
    assertEquals((legs(sentence),legs("mode:semantic "+sentence),legs("alpha beta"),legs("mode:semantic alpha beta"),legs("alpha AND beta"),legs("mode:lexical alpha beta")),(1,1,1,1,2,0))
    assertEquals(relations(statement(s,sentence+" AND NOT (code review)",true)),Map('q'->2,'w'->2,'v'->2,'a'->2,'r'->1),"a second term, negated: its relations and no rank")
    // The sentence's words that the store reads: one query, the && of each item's own; the vector twice (the window's distance and its order).
    val hybrid=statement(s,sentence,true)
    val asked=sentence.split(' ').toList
    assertEquals(hybrid.args.collect { case word: String if asked.contains(word) => word },asked,"each item's words, in typed order")
    assertEquals("phraseto_tsquery\\('english',\\?\\)".r.findAllIn(hybrid.text).size,asked.size)
    assertEquals("\\(phraseto_tsquery\\('english',\\?\\)\\)&&".r.findAllIn(hybrid.text).size,asked.size-1)
    // Written operators keep making terms of their own.
    assertEquals(relations(statement(s,"alpha AND beta",true)),Map('q'->2,'w'->2,'v'->2,'a'->2,'r'->2))
    assertEquals(relations(statement(s,"alpha beta OR gamma",true)),Map('q'->2,'w'->2,'v'->2,'a'->2,'r'->2))
    // Two terms of one text and other items: each its own relations, each its own query.
    val twice=statement(s,"(alpha beta) OR "+literal("alpha beta"),true)
    assertEquals(relations(twice),Map('q'->2,'w'->2,'v'->2,'a'->2,'r'->2))
    assert(twice.text.contains("q0 AS MATERIALIZED(SELECT (phraseto_tsquery('english',?))&&(phraseto_tsquery('english',?)) AS query)"),twice.text)
    assert(twice.text.contains("q1 AS MATERIALIZED(SELECT phraseto_tsquery('english',?) AS query)"),twice.text)
    assertEquals(twice.args.collect { case word: String if word.contains("alpha") || word.contains("beta") => word },List("alpha","beta","alpha beta"))
    // mode:lexical: every item an operand, as before.
    assertEquals(relations(statement(s,"mode:lexical alpha beta",true)).view.filterKeys(Set('q','w','v','a','r')).toMap,Map.empty[Char,Int])
    assertEquals(statement(s,"mode:lexical alpha beta",true),statement(s,"mode:lexical alpha AND beta",true))
  }}

  test("specified: a term's words select a session that holds every item in one passage or in one metadata value; a quoted item as a phrase; a written AND asks for each word by itself") { database { s =>
    val corpus=new Corpus(s); import corpus.found
    val together=stored(s,"the beta stands before the alpha here")
    val apart=stored(s,"alpha in one passage","beta in another")
    val phrase=stored(s,"here is the alpha beta phrase")
    // Two sessions whose title holds the words and whose one passage does not.
    val value=publish(s,"a",snapshot("beta of the alpha",List("unrelated text")),_ => east)
    val valuePhrase=publish(s,"a",snapshot("alpha beta",List("unrelated text")),_ => east)
    val one=stored(s,"alpha alone")
    corpus.windowAlone()
    assertEquals(found("alpha beta"),Set(together,phrase,value,valuePhrase),"every item in one passage or one metadata value: not the session that holds them in two passages")
    assertEquals(found("beta alpha"),Set(together,phrase,value,valuePhrase),"in any order")
    assertEquals(found(literal("alpha beta")),Set(phrase,valuePhrase),"a phrase")
    assertEquals(found("alpha AND beta"),Set(together,apart,phrase,value,valuePhrase),"each word by itself")
    assertEquals(found("alpha"),Set(together,apart,phrase,value,valuePhrase,one))
    assertEquals(found("alpha beta OR alpha"),Set(together,apart,phrase,value,valuePhrase,one))
    assertEquals(found("NOT (alpha beta) AND alpha"),Set(apart,one))
    assertEquals(found("phrase "+literal("alpha beta")),Set(phrase),"a quoted item of a run is a phrase, the run's other items anywhere in the passage")
    assertEquals(found("phrase "+literal("beta alpha")),Set.empty[UUID])
    assertEquals(found("mode:lexical alpha beta"),Set(together,apart,phrase,value,valuePhrase),"mode:lexical as before: each item a substring of the head")
    // In mode:lexical too `or` in small letters is a word: three substrings, of which the title "stored" holds `or`.
    assertEquals(found("mode:lexical alpha or beta"),Set(together,apart,phrase))
    assertEquals(found("mode:lexical (alpha OR beta)"),Set(together,apart,phrase,value,valuePhrase,one))
    // The view a row was matched in: the published one for a passage, the head's for a metadata value.
    assertEquals(corpus.row("alpha beta",together).matchedView,corpus.row("alpha beta",together).publishedView)
    assertEquals(corpus.row("alpha beta",value).matchedView,Some(ContentView(1,None)))
    // That a session whose words stand in two passages is returned when a passage of it lies in the term's window is
    // the next case but one's, on a corpus smaller than a window.
  }}

  test("specified: an item without a word of its own, and one that the store drops as a stop word, add nothing to a term's word part; a term of such items only has none") { database { s =>
    // The store's rule that the term's query relies on: an empty query is dropped from an AND, and an empty query matches nothing.
    assertEquals(text(s,"SELECT (phraseto_tsquery('english','which')&&phraseto_tsquery('english','lenses')&&phraseto_tsquery('english','on'))::text"),"'lens'")
    assertEquals(count(s,"SELECT numnode(phraseto_tsquery('english','which')&&phraseto_tsquery('english','on'))"),0)
    assertEquals(count(s,"SELECT count(*) FROM (SELECT 1 WHERE to_tsvector('english','which lenses are on') @@ (phraseto_tsquery('english','which')&&phraseto_tsquery('english','on'))) found"),0)
    val corpus=new Corpus(s); import corpus.found
    val all=stored(s,"two sessions worked with new lenses and other things besides")
    val stemmed=stored(s,"a session is working through the lenses")
    val without=stored(s,"sessions worked without them")
    val arrow=stored(s,"lenses -> sessions")
    corpus.windowAlone()
    assertEquals(found("which sessions worked on lenses"),Set(all,stemmed),"the passages that hold sessions, worked and lenses as the store reads them, whatever else they hold")
    assertEquals(found("sessions AND worked AND lenses"),Set(all,stemmed))
    assertEquals(found("lenses -> sessions"),Set(all,stemmed,arrow),"an item without a word adds nothing")
    assertEquals(found("which on through"),Set.empty[UUID],"stop words only: no word part")
    assertEquals(found("-> !="),Set.empty[UUID],"no word at all: no word part")
    assertEquals(relations(statement(s,"-> !=",false)),Map('a'->1),"and no word relation")
    assertEquals(rows(s,"which on through").map(_.head.id),List(corpus.filler),"found by its window alone")
  }}

  test("specified: a search's places are the session's best passages: one that holds all the items of its clause is a word place, at the first item that stands there, any other a semantic piece; the operand shown is the clause's text") { database { s =>
    val request=snapshot("stored",List("alpha only","beta then alpha","alpha beta","one bridge and beta","bridge works"))
    // The piece of ordinal 2 is at every term's vector, the others farther from it in their order.
    val id=publish(s,"a",request,ordinal => if(ordinal==2) west else List(-1.0,0.1*(ordinal+1),0.0))
    val view=s.postgres.session("a",id).view
    // A session that holds the words of `alpha beta` in two passages; its pieces are farther from every term's vector.
    val apart=publish(s,"a",snapshot("stored",List("alpha in one passage","beta in another")),_ => List(-1.0,0.9,0.0))
    def whole(position: Int): Span = Span(s"m$position",0,request.messages(position).text.getBytes(UTF_8).length)
    def evidence(expression: String): List[ArchiveSourceMatch] = search(s,query(expression,relevance=true,limit=10)).evidence.head.matches
    def word(operand: String,position: Int,start: Int,end: Int): ArchiveSourceMatch = ArchiveSourceMatch(view,Span(s"m$position",start,end),ArchiveMatchKind.Literal,operand,None)
    def piece(operand: String,position: Int): ArchiveSourceMatch = ArchiveSourceMatch(view,whole(position),ArchiveMatchKind.Semantic,operand,Some("a passage"))
    // Two passages hold both words. The one at the vector is the first by the vector and, whichever of the two the
    // store ranks first by the words, the better of the two; the other, third by the vector, is the second best.
    assertEquals(evidence("alpha beta"),List(word("alpha beta",2,0,5),word("alpha beta",1,10,15)),"the two passages that hold both, the nearest first; in each the place of the first item")
    assertEquals(evidence("beta alpha"),List(word("beta alpha",2,6,10),word("beta alpha",1,0,4)),"the first item in typed order")
    assertEquals(evidence(literal("alpha beta")+" alpha"),List(word("alpha beta alpha",2,0,10),piece("alpha beta alpha",0)),"a quoted item's place is its phrase; one passage holds the phrase, and the next best is the next nearest")
    assertEquals(evidence("bridges beta"),List(word("bridges beta",3,15,19),piece("bridges beta",2)),"the first item stands there by its stem only: the place of the next; then the nearest piece")
    assertEquals(evidence("bridges working"),List(ArchiveSourceMatch(view,whole(4),ArchiveMatchKind.Literal,"bridges working",None),piece("bridges working",2)),"no item stands there as typed: the passage")
    // Two clauses: the passage at the vector that holds the first clause's words, then the nearer of the two that
    // hold the second's (first by the word, fourth by the vector), which scores above the first clause's second.
    assertEquals(evidence("alpha beta OR bridge"),List(word("alpha beta",2,0,5),word("bridge",3,4,10)),"the two best passages over the clauses, each with its clause's text")
    assertEquals(evidence("alpha AND beta"),evidence("alpha beta"),"a written AND between texts is the clause of both")
    assertEquals(evidence("mode:semantic alpha beta"),List(piece("alpha beta",2),piece("alpha beta",0)))
    // The session whose words stand in two passages is no word match of the clause: its pieces lie in the clause's
    // window (every piece of a corpus smaller than a window does), which returns it, with no word place.
    val both=search(s,query("alpha beta",relevance=true,limit=10))
    assertEquals(both.page.rows.map(_.head.id),List(id,apart))
    assertEquals(both.page.rows(1).matchedView,both.page.rows(1).publishedView)
    assertEquals(both.evidence(1).matches.map(_.kind).distinct,List(ArchiveMatchKind.Semantic))
    assertEquals(search(s,query("alpha AND beta",relevance=true,limit=10)).evidence(1).matches.map(found => (found.kind,found.operand)),List.fill(2)((ArchiveMatchKind.Semantic,"alpha beta")),"the written AND finds it as the two words typed together do")
  }}

  test("specified: a term's word place is that of the first item the word match asks for: not of an item without a word, and not of one whose words the store drops") { database { s =>
    val passages=List("ünïcödé — quince comes first and then, much later, a zebra stands","see which sessions worked on code quality reviews, through lenses and subagents","the bridge works")
    val request=snapshot("stored",passages)
    val id=publish(s,"a",request,_ => west)
    val view=s.postgres.session("a",id).view
    def place(expression: String): ArchiveSourceMatch = search(s,query(expression,relevance=true,limit=10)).evidence.find(_.sessionId==id).get.matches.head
    def marked(found: ArchiveSourceMatch): String = new String(passages(found.span.messageId.drop(1).toInt).getBytes(UTF_8).slice(found.span.start,found.span.end),UTF_8)
    def word(operand: String,position: Int,start: Int,end: Int): ArchiveSourceMatch = ArchiveSourceMatch(view,Span(s"m$position",start,end),ArchiveMatchKind.Literal,operand,None)
    // `a` and `and` are stop words of the store: the word match asks for zebra and quince, and zebra is typed first.
    assertEquals(place("a zebra and a quince"),word("a zebra and a quince",0,59,64)); assertEquals(marked(place("a zebra and a quince")),"zebra")
    assertEquals(place("then the zebra or quince"),word("then the zebra or quince",0,59,64),"not «then», which stands in the passage")
    assertEquals(place("quince and a zebra"),word("quince and a zebra",0,16,22),"the first asked-for item in typed order")
    assertEquals(place("-> a zebra"),word("-> a zebra",0,59,64),"an item without a word is not asked for")
    // The owner's sentence, on a passage that holds `which` before `sessions`.
    assertEquals(place(sentence),word(sentence,1,10,18)); assertEquals(marked(place(sentence)),"sessions")
    // The asked-for items are held by their stems only, and a stop word of the term stands in the passage as typed: the passage.
    assertEquals(place("the bridges working"),word("the bridges working",2,0,16)); assertEquals(marked(place("the bridges working")),"the bridge works")
    // A term of one item is asked for whole, as it was: its place, or its passage.
    assertEquals((place("zebra"),place("bridges")),(word("zebra",0,59,64),word("bridges",2,0,16)))
    assertEquals(place(literal("a zebra")),word("a zebra",0,57,64),"a quoted item is one item: its phrase as typed")
  }}
  test("specified: a metadata value that holds one item of a term and no other is no word match of the term") { database { s =>
    val corpus=new Corpus(s); import corpus.found
    // A title with the first item and nothing else of the term anywhere; a title with one item and a passage with the
    // other; a title with both.
    val titled=publish(s,"a",snapshot("alpha ledger",List("unrelated text")),_ => east)
    val split=publish(s,"a",snapshot("alpha notes",List("the beta inside")),_ => east)
    val whole=publish(s,"a",snapshot("beta beside alpha",List("unrelated text")),_ => east)
    corpus.windowAlone()
    assertEquals((found("alpha"),found("beta")),(Set(titled,split,whole),Set(split,whole)))
    assertEquals(found("alpha beta"),Set(whole),"one metadata value, or one passage, holds every item")
    assertEquals(found("beta alpha"),Set(whole))
    assertEquals(found("alpha AND beta"),Set(split,whole))
    assertEquals(found("alpha ledger"),Set(titled))
  }}
  test("specified: a session whose title holds one item of a term has no word part in its score: it is ranked by the term's window alone") { database { s =>
    // The nearest piece and a title with the first item only; the second nearest and no word; the third nearest and a
    // title with both items.
    val titled=publish(s,"a",snapshot("alpha ledger",List("unrelated text")),_ => west)
    val plain=publish(s,"a",snapshot("plain",List("something else")),_ => List(-1.0,0.1,0.0))
    val whole=publish(s,"a",snapshot("beta beside alpha",List("other text")),_ => List(-1.0,0.2,0.0))
    val q=query("alpha beta",relevance=true,limit=1)
    val first=browse(s,q); val second=browse(s,q.copy(cursor=first.nextCursor)); val third=browse(s,q.copy(cursor=second.nextCursor))
    assertEquals((first.rows.map(_.head.id),second.rows.map(_.head.id),third.rows.map(_.head.id)),(List(whole),List(titled),List(plain)))
    def score(cursor: Option[String]): String = cursorJson(cursor.get).hcursor.downField("last").as[List[Json]].toOption.get.head.asString.get
    assertEquals(score(first.nextCursor),text(s,"SELECT (0::numeric+1::numeric/(60+1)+1::numeric/(60+3))::text"),"the words in one value, and the third rank")
    assertEquals(score(second.nextCursor),text(s,"SELECT (0::numeric+0+1::numeric/(60+1))::text"),"the first rank, and nothing for a word")
    // Its row is matched in the published view, by the piece in the window; it has no word place.
    val found=search(s,query("alpha beta",relevance=true,limit=10))
    assertEquals(found.page.rows.find(_.head.id==titled).map(row => row.matchedView==row.publishedView),Some(true))
    assertEquals(found.evidence.find(_.sessionId==titled).map(_.matches.map(_.kind).distinct),Some(List(ArchiveMatchKind.Semantic)))
    assertEquals(found.page.rows.find(_.head.id==whole).map(_.matchedView),Some(found.page.rows.find(_.head.id==whole).get.publishedView),"a value and a piece in the window: the published view")
  }}

  test("specified: a term adds one constant for its word match and one reciprocal of its rank in its window; the rule is postgres-terms-1, and a cursor of the earlier rule is refused") { database { s =>
    val index=s.archiveIndex
    assertEquals((index.ranking.name,index.ranking.cursorVersion),(Some("postgres-terms-1"),ArchiveRanking.namedCursorVersion))
    // Three sessions of one passage: the term's words and its nearest piece; its second nearest piece and no word; its
    // words and its third nearest piece.
    val both=publish(s,"a",snapshot("both",List("alpha with beta")),_ => west)
    val nearOnly=publish(s,"a",snapshot("near",List("unrelated")),_ => List(-1.0,0.1,0.0))
    val wordsOnly=publish(s,"a",snapshot("words",List("beta with alpha")),_ => List(-1.0,0.2,0.0))
    val q=query("alpha beta",relevance=true,limit=1)
    val first=browse(s,q); val second=browse(s,q.copy(cursor=first.nextCursor)); val third=browse(s,q.copy(cursor=second.nextCursor))
    assertEquals((first.rows.map(_.head.id),second.rows.map(_.head.id),third.rows.map(_.head.id),third.nextCursor),(List(both),List(wordsOnly),List(nearOnly),None))
    assert(first.relevanceOrdered)
    def score(cursor: Option[String]): String = cursorJson(cursor.get).hcursor.downField("last").as[List[Json]].toOption.get.head.asString.get
    // One term: 1/61 for its words and 1/(60+rank) for its window, once each.
    assertEquals(score(first.nextCursor),text(s,"SELECT (0::numeric+1::numeric/(60+1)+1::numeric/(60+1))::text"))
    assertEquals(score(second.nextCursor),text(s,"SELECT (0::numeric+1::numeric/(60+1)+1::numeric/(60+3))::text"))
    val cursor=first.nextCursor.get
    assertEquals((cursorJson(cursor).hcursor.get[Int]("version"),cursorJson(cursor).hcursor.get[String]("ranking")),(Right(4),Right("postgres-terms-1")))
    // The cursor that the release before this rule issued for the same text names the earlier rule: refused, as the
    // cursor of the rule before that one is.
    val earlier=changeCursor(cursor)(_.mapObject(_.add("ranking",Json.fromString("postgres-words-1"))))
    val unnamed=changeCursor(cursor)(_.mapObject(_.remove("ranking").add("version",Json.fromInt(ArchiveRanking.unnamed.cursorVersion))))
    List(earlier,unnamed).foreach { stale =>
      val refused=intercept[DomainError](browse(s,q.copy(cursor=Some(stale))))
      assertEquals(refused.code,"invalid")
    }
    assertEquals(intercept[DomainError](browse(s,q.copy(cursor=Some(earlier)))).detail,intercept[DomainError](browse(s,q.copy(cursor=Some(unnamed)))).detail)
    // A column-ordered cursor names no rule and is not affected.
    val column=browse(s,q.copy(preferRelevance=false)).nextCursor.get
    assertEquals(cursorJson(column).hcursor.downField("ranking").focus,None)
    assertEquals(browse(s,q.copy(preferRelevance=false,cursor=Some(column))).rows.size,1)
  }}

  /** A pool on the case's database that records the text and the bound values of every statement prepared while it is
    * armed, in the order they are prepared. `budget`: the budget of the index whose statements it records. */
  private final class Recorded(s: PostgresStore,budget: SemanticLegBudget=SemanticLegBudget.production) extends ponygirls.runtime.JdbcConnectionFactory {
    import java.lang.reflect.{InvocationHandler,InvocationTargetException,Method,Proxy}
    import java.sql.{Connection,DriverManager,PreparedStatement}
    private val statements=scala.collection.mutable.ListBuffer.empty[(String,scala.collection.mutable.SortedMap[Int,String])]
    @volatile private var armed=false
    private def forward(target: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,(if(args==null) Array.empty[AnyRef] else args)*) catch { case e: InvocationTargetException => throw e.getCause }
    def open(url: String,properties: java.util.Properties): Connection = {
      val connection=DriverManager.getConnection(url,properties)
      Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),new InvocationHandler {
        def invoke(proxy: AnyRef,method: Method,args: Array[AnyRef]): AnyRef =
          if(armed && method.getName=="prepareStatement" && args!=null && args.length==1) {
            val bound=scala.collection.mutable.SortedMap.empty[Int,String]
            statements.synchronized { statements+=((args(0).asInstanceOf[String],bound)) }
            val inner=connection.prepareStatement(args(0).asInstanceOf[String])
            Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[PreparedStatement]),new InvocationHandler {
              def invoke(proxy: AnyRef,method: Method,args: Array[AnyRef]): AnyRef = {
                if(method.getName.startsWith("set") && args!=null && args.length==2 && args(0).isInstanceOf[Integer]) bound(args(0).asInstanceOf[Integer].intValue)=String.valueOf(args(1))
                forward(inner,method,args)
              }
            })
          } else forward(connection,method,args)
      }).asInstanceOf[Connection]
    }
    val db: Database = Database.withFactory(s.config,s.catalog,this)
    private val archive=new PostgresArchive(db,s.config)
    val index=new PostgresArchiveIndex(db,archive,s.config,budget)
    /** What `read` sent: each statement's text and bound values. */
    def sent(read: PostgresArchiveIndex => Unit): List[(String,List[String])] = {
      statements.clear(); armed=true
      try read(index) finally armed=false
      statements.toList.map((sql,bound) => sql -> bound.values.toList)
    }
  }
  private val uuid="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r
  private val pageColumns="matched AS MATERIALIZED(SELECT "
  private val pageKey=",c.last_timestamp_order AS sort_key,"
  private val pageCharge="SELECT coalesce(sum(octet_length(convert_to("
  /** The check of the configured space's descriptor as the tree before terms sent it (IndexProfiles.semantic at
    * `aff4db316`). On this tree the same read of the same row also answers the form in which the space's vectors are
    * stored ([[PieceSearchStatements.space]]): of the statements that a search of a space of the form `piece` sends,
    * the one that is not that tree's, by a ruling of the unit of the stored vectors
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, section 17, A1). In a digest it stands under
    * that tree's text, with its two bound values, which are the same. */
  private val spaceCheckBeforeTerms="SELECT 1 FROM ch_embedding_spaces WHERE id=? AND descriptor=?::jsonb"
  /** A sent statement without what is not this case's subject: the columns a page row carries of the corpus and the
    * statement that charges a page (what a row carries and is charged is ArchiveRows' and the page's own, and changes
    * with it); and every UUID, which a run makes. */
  private def subject(sql: String,bound: List[String]): String = {
    val text=if(sql==PieceSearchStatements.space) spaceCheckBeforeTerms else if(sql.startsWith(pageCharge)) pageCharge+"…" else sql.indexOf(pageColumns) match {
      case -1 => sql
      case at =>
        val from=at+pageColumns.length; val to=sql.indexOf(pageKey,from)
        assert(to>from && sql.indexOf(pageColumns,from)<0,"a page statement has one relation `matched`, ordered by the last timestamp")
        sql.substring(0,from)+"…"+sql.substring(to)
    }
    uuid.replaceAllIn(text+"\u0000"+bound.mkString("\u0000"),"<uuid>")
  }
  /** One SHA-256 over the texts and bound values of the statements `read` sends. */
  private def sentDigest(recorded: Recorded,expression: String)(read: PostgresArchiveIndex => Unit): String = {
    val sent=recorded.sent(read)
    assert(sent.exists(_._1.contains(pageColumns)),expression)
    Wire.hash(sent.map((sql,bound) => subject(sql,bound)).mkString("\u0001"))
  }
  /** The digest of every statement the archive index sends for the list of an expression: its page ordered by a
    * column and its page ordered by relevance. */
  private def listDigest(recorded: Recorded,expression: String): String = {
    val parsed=ArchiveExpression.parse(expression)
    sentDigest(recorded,expression) { index =>
      index.browse("a",query(expression,relevance=false),parsed,vectors(parsed))
      index.browse("a",query(expression,relevance=true),parsed,vectors(parsed))
    }
  }
  /** The digest of every statement the archive index sends for a search of an expression, its page with the
    * evidence; none for a search that is answered by clauses, whose statements are no statements of the list. */
  private def searchDigest(recorded: Recorded,expression: String): Option[String] = {
    val q=query(expression,relevance=true,limit=10); val parsed=ArchiveExpression.parse(expression)
    Option.when(ArchiveClauses.route(q,parsed)==ClauseRoute.Statements)(sentDigest(recorded,expression)(_.sourceSearch("a",q,parsed,vectors(parsed),ReadBudget.unrestricted)))
  }
  /** The budget of the index whose statements the digests of [[oneItemTerms]] are of: the product's, with the exact
    * bound and the gate at the 125,000 pieces under which those digests were taken. A digest holds the bound values
    * of a statement, and the cap of the count that follows a short leg is one of them (one piece past the exact
    * bound, SemanticLeg.visibleCap); the case states the bound here and does not follow the product's. */
  private val digestBudget=SemanticLegBudget.production.copy(exactScanChunks=125000,gatePieces=125000)
  /** Expressions whose every term has one item, with the digests of what this tree sends for each over this case's
    * corpus: for its list, and for its search where the search is not answered by clauses (ArchiveClauses.route).
    * They are the statements of the tree before terms (aff4db316), except that since unit D4 an expression that
    * neither filters by `tag:` nor is ordered by Tags builds the tag lists for the page's rows and not in `corpus`,
    * and that since unit NF of the campaign of the embedding models the count of a term's visible set asks for the
    * search rows of the admitted sessions, session by session (PostgresArchiveIndex.visibleRows). A read sends that
    * count for a leg of fewer rows than a window, as every leg is here: the digests of the eleven expressions with
    * a leg, for the list and of three for the search too, are of that unit's tree, and each is the digest that
    * stood here before it once the count's rows are written as they were. And since unit MF of the same campaign
    * (the medium filter) that count stops at the cap of an exact bound of 125,000 pieces, the product's bound on
    * that unit's tree, its last bound value, where it stopped at 20,001: the same fourteen digests are of that
    * unit's tree, and each is the digest
    * that stood here before it once the count's cap is 20,001 again. The product's bound is another since
    * (SemanticLegBudget.exactPieces), and no digest was taken again for it: the index whose statements are recorded
    * here has a budget that this suite states, the product's with the exact bound and the gate at those 125,000
    * pieces ([[digestBudget]]). The digests' subject is the statements' texts and their other bound values, which
    * the bound's change left as they were, and the fourteen that stand show that.
    * Until the search by clauses one digest held the three reads of an expression; the two that replace it were
    * taken on the tree before that search, where the one digest held too
    * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, OR.R25, OR.R36). A search that is answered by
    * clauses sends statements of its own, which are ArchiveClauseSearchTest's: it has no digest here. A digest that
    * differs is printed with its expression. That tree's statements are of vectors stored with each piece, so the
    * case's store states the stored form `piece`, in the class of either form: in a space of the form `text`, as a
    * new database's is on this tree, the window of a term is another statement
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R10, SV.R22).
    *
    * And since unit WR (the waiting rule, the owner's decision of 2026-12-09) one statement is not that tree's:
    * [[IndexProfiles.visible]], the read of what the index shows the reader of a change of the embedding space,
    * which a search by meaning sends before its pages (IndexProfiles.semantic). Its lateral `underway` has the
    * fragment ` AND g.revision=s.revision AND j.annotation_retry_epoch=0` (IndexProfiles.asItStands), and it differs
    * by nothing else. That unit was on this line before the search by clauses, unit NF and unit MF came onto it
    * (unit SD, the second deployment's line: its merges of units D, NF and MF), so the digests here were taken
    * again at each of the three merges, where the units meet: the fourteen of the eleven expressions that are
    * searched by meaning, in the default mode or in `mode:semantic` (each one's list, and the search of the three
    * among them that are not answered by clauses); the eight of the two of `mode:lexical` and of the two without
    * a text, which send no such statement, are those of the three units' own trees. With that fragment taken out
    * of that one statement each of the twenty-two is the digest of unit MF's tree, as it was that of unit NF's
    * tree and of unit D's before the next merge: every other statement is the one which that tree sends.
    *
    * And since unit LC of that campaign (the list counts first) fourteen expressions stand here, where fifteen
    * stood, and the numbers above are of the fifteen. The one that went is the one with a text under required
    * fields, `(needle OR "copper bridge") AND project:project AND NOT tag:absent`: its list now sends the lock
    * statement of its order, the count behind the gate and its page once with the legs exact, where it sent the
    * page through the index and then the count up to a bound. Its digest held that order; by the coordinator's
    * ruling on the unit no digest is taken again, and NarrowFilterLegTest's cases of unit LC execute the route.
    * Its search is answered by clauses and had no digest. */
  private val oneItemTerms: List[(String,(String,Option[String]))]=List(
    "needle" -> ("5bbb2c200f912db457794150fbd623f988bb114dad74aa3b7934e9533662259f",None),
    "\"copper bridge\"" -> ("f904e8218543a82efa0587bd6d26e4cb8e963b279a9c43ebeb32221719af8e56",None),
    "ArchiveIndex" -> ("9d113e33fcd6e81e3f06be29db8ad257da08112b89722425a251fc0f20995bb9",None),
    "needle AND amber" -> ("c93d8e0553235d184390d2792811682c1741f71ee8200d0abbb61a31b671520d",None),
    "needle OR NOT amber" -> ("0c99e761e16378f71eff63dda8a8a8d80d5230da0b9ee6d2cbbe888d373f4c9a",Some("d9dc5ed84864cd86a4c0c397e46abf4d84edcc49bb6a773875e6a112712cfead")),
    "NOT needle" -> ("a609df832aa4661ecb071a52151bd4bf116db98620e8d035d90f92f72537cbbd",Some("1e2774a63cc4eea16dbe29a0a80d7b7f9d906e46bc081d3f3cdc4e173adceccb")),
    "\"->\" OR needle" -> ("f478fdd4af17425748c9c064d57ae1c1fad7b9ceb0d8568f749f843b48a18f23",None),
    "which" -> ("71c8b9d3b315d10fec1f4bb4fc22c91245c8916a38658919d89ed6c51ae16ba8",None),
    "mode:semantic needle AND amber" -> ("f69ae3a8cce0599dc8edc99a7040aeebb73857c356a55b0e2fd75ddbe554a254",None),
    "mode:semantic NOT needle" -> ("4b44bae711cb72bb492ff04d6cf39e1f0fe3cdfafcb099f83d3dc3292e53cecb",Some("6f8affdab14513e153a678e749990b079bce65c0f905f9ef105bff6ff65db43e")),
    "mode:lexical needle AND amber" -> ("9a3fcc5a783305a5fd0e85cc3d9e4d7555893d0741e0cabdccdaed4a498c5466",Some("f6c21d934e2c093e353e89d58091d6ed326688a72ca140b022cf6d56fecf9f68")),
    "mode:lexical (ne OR \"copper bridge\")" -> ("7f1de402cf51b4f3142baf98ab0e162158c142117e1b5d50c7bf2c9fb7cb326e",Some("ec37a5b1cc3a1c6afbc61036dcc9bd832732a8bce03b040bc3cdbcfc15903cc7")),
    "project:project" -> ("3cbb4780b3583784ae51784b1f74a57eed80e834c8e9597ffefe29129c8cdfe4",Some("2a98fd8b14767d5558b6382a587902eb9042218647851fdb3b033a9b3adae731")),
    "" -> ("b367a85c432eba274644f9a1011e33354e94721ee3ce5c31823869eb69112b64",Some("74449cb12bda92ce0097a595acf33c6649d368b913f14cc03617a7580ac8ddf6")))
  test("specified: for an expression whose every term has one item every statement sent for its list, and for its search where that is not answered by clauses, is the one that was sent before terms") { PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece) { s =>
    val request=snapshot("needle ledger",List("a needle here","amber and a copper bridge","the ArchiveIndex of needles"))
    publish(s,"a",request,ordinal => List(-1.0,0.1*ordinal,0.0))
    val recorded=new Recorded(s,digestBudget)
    try {
      val digests=oneItemTerms.map((expression,_) => expression -> (listDigest(recorded,expression),searchDigest(recorded,expression)))
      assertEquals(digests.map(_._2),oneItemTerms.map(_._2),digests.map { case (expression,(list,search)) => s"${literal(expression)} -> (\"$list\",${search.fold("None")(value => s"Some(\"$value\")")})" }.mkString("\n","\n","\n"))
      // The same expression sends the same statements again: a digest is of the statements, not of a run.
      assertEquals(listDigest(recorded,"needle AND amber"),digests.toMap.apply("needle AND amber")._1)
      assertEquals(searchDigest(recorded,"needle OR NOT amber"),digests.toMap.apply("needle OR NOT amber")._2)
      // And an expression with a term of two items sends others than the same items with a written AND.
      assertNotEquals(listDigest(recorded,"needle amber"),digests.toMap.apply("needle AND amber")._1)
    } finally recorded.db.close()
  }}

  test("specified: which items the store drops is asked once a search, in one statement that reads no table, and only when the page has the word place of a clause of several items") { database { s =>
    (0 until 3).foreach(index => publish(s,"a",snapshot(s"stored $index",List("a zebra beside a quince")),_ => west))
    val recorded=new Recorded(s)
    try {
      // The statement that asks is told by its whole text: one Boolean an item, of no table. The statements of a
      // clause's retrieval ask the same of their own queries, among their relations.
      def asked(expression: String): List[String] = {
        val q=query(expression,relevance=true,limit=10); val parsed=ArchiveExpression.parse(expression)
        recorded.sent(_.sourceSearch("a",q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,west)),ReadBudget.unrestricted)).map(_._1).filter(sql => sql.startsWith("SELECT numnode(") && !sql.contains(" FROM "))
      }
      def one(items: Int): List[String] = List(List.fill(items)("numnode(phraseto_tsquery('english',?))>0").mkString("SELECT ",",",""))
      val several=asked("a zebra and a quince")
      // Three rows with a word place each, two distinct items with a word and a stop word typed twice: one statement.
      assertEquals(several,one(4))
      assertEquals(asked("zebra quince OR quince zebra"),one(2),"two clauses of several items, of the same two: still one statement")
      assertEquals(asked("zebra AND quince"),one(2),"a written AND between texts is one clause of both items")
      assertEquals((asked("zebra"),asked(literal("zebra beside")),asked("mode:semantic a zebra and a quince"),asked("mode:lexical zebra quince")),(Nil,Nil,Nil,Nil),"no clause of several items with a word place: nothing is asked")
      assertEquals(asked("absentterm otherabsent"),Nil,"a clause of several items without a word place on the page: nothing is asked")
    } finally recorded.db.close()
  }}

  test("specified: a sentence whose frequent words stand in nearly every passage reads the passages that hold all its items, and the search is answered within the default budgets") { database { s =>
    val sessions=40; val passagesEach=125
    val frequent=List("sessions","worked","code","quality","reviews","subagents")
    /** Passage `n` of the corpus: about a hundred words; the six frequent words of the sentence, without `code` in one
      * passage of fifty; `lenses` in one passage of four hundred, and in five that lack `code`. */
    def passage(n: Int): String = {
      val words=(if(n%50==7) frequent.filterNot(_=="code") else frequent)++(if(n%400==0 || n%1000==7) List("lenses") else Nil)
      (words++List.tabulate(90)(j => s"w${(n*31+j*17)%20000}")).mkString(" ")
    }
    val all=(0 until sessions*passagesEach).filter(n => n%400==0)
    assertEquals(all.size,13)
    val ids=(0 until sessions).map { k =>
      publish(s,"a",snapshot(s"bulk $k",List.tabulate(passagesEach)(i => passage(k*passagesEach+i))),i => List(1.0,(k*passagesEach+i+1)*0.0001,0.0))
    }.toList
    val holding=all.map(n => ids(n/passagesEach)).toSet
    assertEquals(holding.size,13)
    settled(s)
    // The fixture as the store reads it: each frequent word in nearly every passage, all items together in thirteen.
    def lists(word: String): Int = count(s,"SELECT count(*) FROM ch_search_words WHERE words @@ phraseto_tsquery('english',?)",word)
    assertEquals(count(s,"SELECT count(*) FROM ch_search_words"),sessions*passagesEach)
    assertEquals(frequent.map(lists),List(5000,5000,4900,5000,5000,5000)); assertEquals(lists("lenses"),18)
    val parsed=ArchiveExpression.parse(sentence)
    val page=s.archiveIndex.statement("a",query(sentence,relevance=true,limit=10),parsed,vectors(parsed),None,Some(PostgresAdapter.stored(s.db,s.config)))
    // The plan as executed: what reads the word lists, and how many rows each such node returned.
    val plan=s.db.transaction { c =>
      Sql.exec(c,"ANALYZE ch_search_words"); Sql.exec(c,"ANALYZE ch_search_chunks"); Sql.exec(c,"ANALYZE ch_sources")
      ArchiveSearchPolicy.configureLexical(c)
      Wire.parse(Sql.rows(c,"EXPLAIN (ANALYZE,FORMAT JSON) "+page.text,page.args*)(_.getString(1)).mkString)
    }
    def nodes(json: Json): List[Json] = json.asArray.map(_.toList.flatMap(nodes)).getOrElse(json.asObject.fold(Nil)(node => json::node.values.toList.flatMap(nodes)))
    def returned(node: Json): Long = node.hcursor.get[Double]("Actual Rows").toOption.get.toLong*node.hcursor.get[Double]("Actual Loops").toOption.get.toLong
    val scans=nodes(plan).filter(_.hcursor.get[String]("Relation Name").contains("ch_search_words"))
    val indexed=nodes(plan).filter(_.hcursor.get[String]("Index Name").contains("ch_search_words_fts"))
    assertEquals(scans.map(returned),List(all.size.toLong),s"one read of the word lists, of the passages that hold every item\n${plan.spaces2}")
    assertEquals(indexed.map(returned),List(all.size.toLong),s"through the lists' index, which returns those passages\n${plan.spaces2}")
    // The search itself, under the budgets of an archive search: ten rows, each session that holds the sentence's words
    // in one passage with the place of the first item that stands there.
    val result=search(s,query(sentence,relevance=true,limit=10))
    assertEquals(result.page.rows.size,10)
    assert(result.page.total>=holding.size,result.page.total.toString)
    val found=result.evidence.filter(evidence => holding(evidence.sessionId))
    assert(found.nonEmpty,"a session that holds every item in one passage is on the first page")
    found.foreach { evidence =>
      val place=evidence.matches.head
      assertEquals((place.kind,place.operand),(ArchiveMatchKind.Literal,sentence))
      val n=all.find(n => ids(n/passagesEach)==evidence.sessionId).get
      assertEquals((place.span.messageId,new String(passage(n).getBytes(UTF_8).slice(place.span.start,place.span.end),UTF_8)),(s"m${n%passagesEach}","sessions"))
      assert(evidence.matches.size<=ArchiveSearchPolicy.maximumMatches)
    }
  }}
}
class ArchiveOneTermTest extends ArchiveOneTermCases(SpaceForm.Text)
class ArchiveOneTermPieceTest extends ArchiveOneTermCases(SpaceForm.Piece)
