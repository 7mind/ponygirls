package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.time.Clock
import java.util.UUID
import scala.concurrent.duration.*

/** The owner's search of 2026-12-07, as the web's Search sent it: the sentence
  * `which sessions worked on code quality reviews through lenses and subagents`, default mode, ordered by relevance,
  * a page of ten. Production refused it after about 20 s, "archive search source byte budget exceeded".
  *
  * It had two causes, and this case holds what both corrections give together (owner decisions Q111 and Q112): a row
  * of the page carries the first 32 of its session's tags and is charged for them once (ArchiveRowTagsTest), and what
  * is typed together without a written operator is one term, embedded once (ArchiveOneTermTest).
  *
  * The fixture is the page that was refused, at production's sizes: eleven published sessions (a page and its
  * lookahead) with the tag counts of production's eleven sessions of the largest page rows (ArchiveRowTagsTest:
  * 2,761 down to 563 generated tags of 13 characters), each of whose first passage is the median stored piece of
  * production as the budget charges it, 2,659 bytes (ArchiveSearchSourceBudgetTest: a summary of 420 bytes and eight
  * tags), and holds the sentence's words. The other pieces carry sixteen tags each (ProblemPassages.maximumTags) and a
  * short text.
  *
  * Through `Application`, with a browser session: the embedding requests and the search's budgets are the product's.
  * PostgreSQL only: the rows a page is charged for are the backend's ([[ArchiveIndex.sourceSearch]]).
  *
  * The cases run once for each stored form of the configured embedding space
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26 as its section 17 amends it, A21): the form
  * `text`, in which a start of this tree registers a space, and the form `piece`, on which the unit of these cases
  * was built and is deployed. */
abstract class ArchiveSentenceSearchCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=5.minutes
  private val sentence="which sessions worked on code quality reviews through lenses and subagents"
  /** The tags of the eleven sessions with the largest page rows of production. */
  private val productionTags=List(2761,1359,1066,901,822,801,765,755,726,709,563)
  /** The tags a row carries (ArchiveIndexContract holds the number). */
  private val carried=32
  /** The median stored piece of production, as charged. */
  private val productionPieceBytes=2659
  /** The first piece of a session: with its ids and its span, a text of 1,885 bytes, a summary of 420 and eight tags
    * of 13 characters (136 bytes) are 2,659 bytes as charged. */
  private val firstTextBytes=1885
  private val firstSummaryBytes=420
  private val firstTags=8
  /** The vector of every piece, and the vector the embedder answers. */
  private val east=List(1.0,0.0,0.0)
  private val west=List(-1.0,0.0,0.0)
  private val filler="the collector reads a file and sends its revision to the archive before the indexing worker claims it; "
  private def prose(bytes: Int): String = (filler*(bytes/filler.length+1)).take(bytes)
  /** The sentence's words in a passage, not as the sentence: `which` stands before `sessions`, a comma after `reviews`. */
  private val holding="see which sessions worked on code quality reviews, through lenses and subagents"
  /** Where `holding` begins in the first passage, in bytes. */
  private val holdingAt=40
  private val passage=prose(holdingAt-1)+" "+holding+" "+prose(firstTextBytes-holdingAt-holding.length-1)
  /** The place of `sessions` in the first passage, the first item of the sentence that the word match asks for. */
  private val sessionsAt=holdingAt+holding.indexOf("sessions")

  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(run)
  /** The generated tags of a session, each of 13 characters: in the port's order they are in the order of their numbers. */
  private def generated(count: Int): List[String] = List.tabulate(count)(number => f"topic-$number%07d")
  private final case class Stored(id: UUID,view: ContentView,tags: List[String])
  /** A session of reader a with `count` generated tags, each message published as one piece: the first of production's
    * median size, with the sentence's words; the pieces carry the tags from the last to the first. */
  private def session(s: PostgresStore,count: Int): Stored = {
    val reversed=generated(count).reverse
    val groups=reversed.take(firstTags)::reversed.drop(firstTags).grouped(ProblemPassages.maximumTags).toList
    val base=Fixtures.snapshot()
    val messages=groups.indices.toList.map(position => Message(s"m$position",None,"user",if(position==0) passage else s"a further note, number $position",Some("2026-01-01T00:00:00Z"),position))
    val metadata=base.metadata.copy(title="A conversation of many passages",tags=Nil)
    // One record of the source file a message.
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces).mkString("","\n","\n")
    val request=base.copy(source=base.source.copy(producerSessionId=UUID.randomUUID().toString),metadata=metadata,messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val id=s.postgres.ingest("a",request).sessionId
    val claim=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(claim.sessionId,id)
    val pieces=Fragments.split(messages)
    assertEquals(pieces.size,groups.size,"one piece a message")
    assert(s.postgres.publish(claim,pieces.zip(groups).zipWithIndex.map { case ((chunk,group),ordinal) =>
      IndexedChunk(chunk.copy(sessionId=id,summary=if(ordinal==0) prose(firstSummaryBytes) else chunk.summary,tags=group),east)
    }))
    Stored(id,s.postgres.session("a",id).view,ArchiveRows.tags(generated(count)).take(carried))
  }
  private final class CountingEmbedder extends Embedder {
    var queries=List.empty[String]
    def query(owner: String,text: String): IO[List[Double]] = IO { queries=queries:+text; west }
    def documents(owner: String,texts: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("an archive read must not embed documents"))
  }
  /** What one search answered and cost: the reply of the browser's operation, the texts the embedder was asked for it,
    * the reply's size as the result budget measures it, and each charge of the same read's sources. */
  private final case class Asked(result: ArchiveSearchResult,requests: List[String],replyBytes: Long,charges: List[Long]) {
    def sourceBytes: Long = charges.sum
  }

  test("regression: the owner's sentence, as the web's Search sends it, over a page of the tag lists of production's largest rows and median first passages is answered: one embedding request, ten rows of 32 tags with the place of the term, within the source and the result budgets; in mode:semantic and mode:lexical too") { database { s =>
    val embedder=new CountingEmbedder; val db=s.db; val archive=s.postgres; val config=s.config
    val auth=new Auth(db,config)
    val app=TestApplication(archive,archive,new PostgresSearch(db,archive,config),embedder,auth,new PostgresEpochs(db),TestCollectorProgress(new PostgresCollectorProgressStore(db),Clock.systemUTC()),s.archiveIndex,new PostgresActivity(db,Clock.systemUTC()),new PostgresExpressionHintIndex(db,archive,Clock.systemUTC()),ModelFixtures.usage(config))
    val stored=productionTags.map(session(s,_)).map(session => session.id -> session).toMap
    assertEquals(stored.values.map(_.tags.size).toSet,Set(carried))
    val browser=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
    /** The web client's search: the newest first unless relevance orders, ten rows a page. */
    def query(expression: String,cursor: Option[String]): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,cursor,ArchiveSearchPolicy.maximumPageSize,true)
    /** A read that is to be answered: a refusal fails the case in the refusal's own words. */
    def answered[A](what: String)(read: => A): A = try read catch { case DomainError(code,detail) => fail(s"$what is refused: $code, \"$detail\"") }
    /** The search through the browser's dispatch, and the same read once more under a caller's budget that admits
      * everything and records each charge (the dispatch's own budget is unrestricted and shows none). */
    def ask(expression: String,cursor: Option[String]=None): Asked = {
      val operation=Operation.ArchiveSearch(query(expression,cursor))
      embedder.queries=Nil
      val reply=answered(s"the search for «$expression»")(app.operation(browser,ClientEnvelope(UUID.randomUUID(),operation)).unsafeRunSync())
      val requests=embedder.queries
      val result=reply match { case Result.ArchiveSearch(value) => value; case other => fail(s"the search for «$expression» is answered $other") }
      val charges=List.newBuilder[Long]
      val recorded=answered(s"the read of «$expression» under a recording budget")(app.read(ArchiveIO.access(IO.pure(browser),ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charges+=bytes })),operation).unsafeRunSync())
      assertEquals(recorded,reply,"the same read under a recording budget")
      Asked(result,requests,JsonUtf8Size(Wire.encode(Result.codecJson,reply)),charges.result())
    }
    /** The two budgets of an archive search, as numbers. */
    def withinBudgets(what: String,asked: Asked): Unit = {
      val numbers=s"$what: the sources charged ${asked.sourceBytes} bytes (the page relation ${asked.charges.headOption.getOrElse(0L)}) against ${ArchiveSearchPolicy.maximumSourceBytes}; the reply is ${asked.replyBytes} bytes against ${ArchiveSearchPolicy.maximumResultBytes}"
      println(s"SENTENCE SEARCH $numbers")
      assert(asked.charges.nonEmpty,s"$what: nothing was charged")
      assert(asked.sourceBytes<=ArchiveSearchPolicy.maximumSourceBytes,numbers)
      assert(asked.replyBytes<=ArchiveSearchPolicy.maximumResultBytes,numbers)
    }
    /** Ten rows and a next page of the eleven sessions; every row carries the first 32 of its session's tags; the
      * evidence is of the rows, in their order. */
    def page(what: String,asked: Asked): List[(ArchiveRow,List[ArchiveSourceMatch])] = {
      val result=asked.result.page
      assertEquals((result.rows.size,result.total,result.nextCursor.nonEmpty,result.relevanceOrdered),(ArchiveSearchPolicy.maximumPageSize,productionTags.size.toLong,true,true),what)
      assertEquals(result.rows.map(_.tags.size),List.fill(ArchiveSearchPolicy.maximumPageSize)(carried),s"$what: the tags a row carries")
      assertEquals(result.rows.map(row => row.head.id -> row.tags).toMap,result.rows.map(row => row.head.id -> stored(row.head.id).tags).toMap,s"$what: every row carries the first 32 of its session's tags")
      assertEquals(asked.result.evidence.map(_.sessionId),result.rows.map(_.head.id),s"$what: the evidence is of the rows, in their order")
      result.rows.zip(asked.result.evidence.map(_.matches))
    }

    // The default mode: one term.
    val hybrid=ask(sentence)
    assertEquals(hybrid.requests,List(sentence),"the embedder is asked once, with the sentence's text")
    withinBudgets("the default mode",hybrid)
    page("the default mode",hybrid).foreach { (row,matches) =>
      // The term's place: in the first passage, the bytes of `sessions` (`which` is no word the store asks for); then a
      // piece of the term's window. The operand shown is the sentence's text.
      assertEquals(matches.headOption,Some(ArchiveSourceMatch(stored(row.head.id).view,Span("m0",sessionsAt,sessionsAt+"sessions".length),ArchiveMatchKind.Literal,sentence,None)))
      assertEquals(matches.map(_.operand).distinct,List(sentence))
    }
    // For each of the ten rows the first passage is read whole for its place: production's median piece.
    assertEquals(hybrid.charges.count(_==productionPieceBytes),ArchiveSearchPolicy.maximumPageSize,s"the charges of the default mode: ${hybrid.charges}")
    val next=ask(sentence,hybrid.result.page.nextCursor)
    assertEquals((next.result.page.rows.size,next.result.page.nextCursor,next.requests),(1,None,List(sentence)),"the next page is the eleventh session")
    assertEquals(next.result.page.rows.map(_.tags.size),List(carried))

    // mode:semantic: the same one term, one request; the places are pieces of its window.
    val semantic=ask("mode:semantic "+sentence)
    assertEquals(semantic.requests,List(sentence),"mode:semantic: one request")
    withinBudgets("mode:semantic",semantic)
    page("mode:semantic",semantic).foreach { (_,matches) =>
      assert(matches.nonEmpty,"mode:semantic: every row shows a place")
      assertEquals(matches.map(found => (found.kind,found.operand)).distinct,List((ArchiveMatchKind.Semantic,sentence)))
    }

    // mode:lexical: every item is an operand of its own, eleven of them; nothing is embedded.
    val items=sentence.split(' ').toList
    assertEquals(items.size,11)
    assertEquals(ArchiveExpression.parse("mode:lexical "+sentence).textOperands,items,"mode:lexical: eleven operands")
    val lexical=ask("mode:lexical "+sentence)
    assertEquals(lexical.requests,Nil,"mode:lexical: no request")
    withinBudgets("mode:lexical",lexical)
    page("mode:lexical",lexical).foreach { (_,matches) =>
      // The first two operands, each where it stands in the first message.
      assertEquals(matches.map(found => (found.kind,found.operand,found.span.messageId)),items.take(ArchiveSearchPolicy.maximumMatches).map(item => (ArchiveMatchKind.Literal,item,"m0")))
    }
  }}
}
class ArchiveSentenceSearchTest extends ArchiveSentenceSearchCases(SpaceForm.Text)
class ArchiveSentenceSearchPieceTest extends ArchiveSentenceSearchCases(SpaceForm.Piece)
