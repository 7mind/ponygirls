package chronicle

import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

/** An archive search's source budget ([[ArchiveSearchPolicy.budget]]) against a page of the sizes production stores.
  *
  * The sizes, as the budget charges them (bytes of the JSON text PostgreSQL makes of a selected row), measured on
  * production on 2026-12-05:
  *
  *  - a stored piece, of a sample of 9,851: mean 2,265, median 2,659, p90 3,079, p99 3,514, largest 3,986. Of it the
  *    text is 1,477 in the mean and at most 2,048 ([[Fragments.maxBytes]]), the summary 420 (largest 1,018), the tags
  *    146 (largest 320), the spans 54 and each of the two ids 38;
  *  - a page row: median 2,200, p90 2,900. Of it the metadata is 462 in the mean and the source 228; a row has a median
  *    of 12 tags, which stood in it twice then, 376 bytes for both copies. A row carries its tags once since owner
  *    decision Q111 (the first [[ArchiveRows.shownTags]], ArchiveRowTagsTest): the median row less one copy of twelve
  *    tags, 198 bytes with its key as this fixture has them, is charged about 2,000.
  *
  * In the default mode a row shows the place of each of up to two typed words, and each place is computed from the
  * whole stored piece ([[WordRule.place]]), so a page of ten rows that each show two places reads twenty pieces. The
  * fixture is eleven sessions (a page and its lookahead) of these sizes, each of which holds each of two words in a
  * piece of its own; [[short]] is the same eleven sessions with pieces as the other suites have them.
  *
  * PostgreSQL only: the rows a page is charged for are the backend's ([[ArchiveIndex.sourceSearch]]), and the sizes
  * above are of this store's rows. */
final class ArchiveSearchSourceBudgetTest extends munit.FunSuite {
  override val munitTimeout=2.minutes
  /** The median stored piece of production, as charged. */
  private val productionPieceBytes=2659
  /** The median page row of production, as charged: the 2,200 measured with the tags twice, less one copy of 198. */
  private val productionRowBytes=2002
  /** The tags of the median row of production. */
  private val productionRowTags=12
  /** What a fixture's piece or row may differ by from production's median and still be called of its size. */
  private val tolerance=0.05

  private val first="quokka"
  private val second="zephyr"
  private val sessions=ArchiveSearchPolicy.maximumPageSize+1
  private val east=List(1.0,0.0,0.0)

  /** What a session's two pieces hold: the bytes of each one's text and summary, and the number of each one's tags. */
  private final case class Sizes(pieceTextBytes: Int,summaryBytes: Int,pieceTags: Int)
  /** The median stored piece: with its ids and its span, a text of 1,877 bytes, a summary of 420 and eight tags of 144
    * are 2,659 bytes as charged. */
  private val production=Sizes(pieceTextBytes=1877,summaryBytes=420,pieceTags=8)
  /** Pieces of a sentence without a summary, as the other suites publish them; the rows stay production's. */
  private val short=production.copy(pieceTextBytes=64,summaryBytes=0)
  /** The tags of a session's metadata; with the eight of its pieces they are the row's twelve, 188 bytes as the row
    * carries them. A row is charged 2,085 bytes: beside the tags a source of 231, a metadata of 356 with a title of 40, the
    * references of the session's semantic pieces (every piece of this small corpus is in every operand's window), and
    * the columns every row has. The metadata is shorter than production's mean, so that the row is the median row. */
  private val sessionTags=List.tabulate(productionRowTags-production.pieceTags)(tag => s"topic-$tag")
  private val title="Fix the archive search of the web client"
  private val sentence="the collector reads a session file and sends its revision to the archive before the indexing worker claims it; "
  private def prose(bytes: Int): String = (sentence*(bytes/sentence.length+1)).take(bytes)
  // One admitted NUL costs seven bytes inside the JSON title after display projection and JSON escaping.
  private val encodedNulBytes=7
  private def wideTitle(bytes: Int): String = "\u0000"*(bytes/encodedNulBytes)+prose(bytes%encodedNulBytes)
  /** A text of `bytes` bytes that holds `word` once, after `at` bytes. */
  private def passage(word: String,at: Int,bytes: Int): String = prose(at-1)+" "+word+" "+prose(bytes-at-word.length-1)
  /** Where each word stands in the piece that holds it: not at the start of a piece of either size. */
  private val firstAt=40
  private val secondAt=23

  private final case class Session(id: UUID,view: ContentView)
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
  /** Eleven sessions of reader a. Each has two messages, the first with `first` and the second with `second`, each
    * published as one piece. */
  private def fixture(s: PostgresStore,sizes: Sizes,title: String=title): List[Session] = List.fill(sessions) {
    val base=Fixtures.snapshot()
    val texts=List(passage(first,firstAt,sizes.pieceTextBytes),passage(second,secondAt,sizes.pieceTextBytes))
    val messages=texts.zipWithIndex.map((text,position) => Message(s"m$position",None,"user",text,Some("2026-01-01T00:00:00Z"),position))
    val metadata=Metadata(title,Some("ponygirls-infra"),None,None,Some("agent/chronicle-archive-search"),None,"pi",Some("model-large-v4"),Some("2026-01-01T00:00:00Z"),Some("2026-01-01T01:00:00Z"),sessionTags)
    val source=base.source.copy(discoveryRootId="/home/developer/.pi/agent/sessions/work-ponygirls",producerSessionId=UUID.randomUUID().toString)
    val request=base.copy(source=source,metadata=metadata,messages=messages)
    val id=s.postgres.ingest("a",request).sessionId
    val claim=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(claim.sessionId,id)
    val pieces=Fragments.split(messages).map(chunk => IndexedChunk(chunk.copy(sessionId=id,summary=prose(sizes.summaryBytes),tags=List.tabulate(sizes.pieceTags)(tag => s"generated-tag$tag")),east))
    assertEquals(pieces.size,2,"one piece a message")
    assert(s.postgres.publish(claim,pieces))
    Session(id,s.postgres.session("a",id).view)
  }
  private val expression=s"$first AND $second"
  private val parsed=ArchiveExpression.parse(expression)
  /** The web client's default search: the newest first unless relevance orders, ten rows a page. */
  private def query(cursor: Option[String]): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,cursor,ArchiveSearchPolicy.maximumPageSize,true)
  /** The search as the browser's operation asks it of the store, every operand's vector that of every piece. */
  private def search(s: PostgresStore,cursor: Option[String],budget: ReadBudget): ArchiveSearchResult =
    s.archiveIndex.sourceSearch("a",query(cursor),parsed,parsed.textOperands.map(ArchiveVector(_,east)),budget)
  /** The code and the words of the refusal of the first page. */
  private def refusal(s: PostgresStore,budget: ReadBudget): (String,String) = { val error=intercept[DomainError](search(s,None,budget)); (error.code,error.detail) }
  /** A read that is to be answered: a refusal fails the case in the refusal's own words. */
  private def answered[A](what: String)(read: => A): A = try read catch { case DomainError(code,detail) => fail(s"$what is refused: $code, \"$detail\"") }
  /** The two places a row of the fixture shows: each word where it stands in its message, in the published view. */
  private def places(session: Session): List[ArchiveSourceMatch] = List(
    ArchiveSourceMatch(session.view,Span("m0",firstAt,firstAt+first.length),ArchiveMatchKind.Literal,first,None),
    ArchiveSourceMatch(session.view,Span("m1",secondAt,secondAt+second.length),ArchiveMatchKind.Literal,second,None))
  /** The first page is ten rows and names a next one, which is the eleventh; every row shows its two word places. */
  private def assertAnswered(s: PostgresStore,stored: List[Session]): Unit = {
    assertEquals((parsed.mode,parsed.textOperands),(SearchMode.Hybrid,List(first,second)))
    val page=answered("the first page")(search(s,None,ReadBudget.unrestricted))
    assertEquals((page.page.rows.size,page.page.total,page.page.nextCursor.nonEmpty),(ArchiveSearchPolicy.maximumPageSize,sessions.toLong,true))
    val next=answered("the second page")(search(s,page.page.nextCursor,ReadBudget.unrestricted))
    assertEquals((next.page.rows.size,next.page.nextCursor),(1,None))
    val shown=(page.evidence++next.evidence).map(evidence => evidence.sessionId -> evidence.matches)
    assertEquals(shown.map(_._1),(page.page.rows++next.page.rows).map(_.head.id),"the evidence is of the rows, in their order")
    assertEquals(shown.toMap,stored.map(session => session.id -> places(session)).toMap)
    assertEquals(shown.size,sessions)
  }

  test("regression: a default search for two words over sessions of production's piece and row sizes is answered: ten rows, a next page, and in every row the place of each word") { database { s =>
    assertAnswered(s,fixture(s,production))
  }}
  test("control: the same search over the same sessions with short pieces is answered") { database { s =>
    assertAnswered(s,fixture(s,short))
  }}
  test("regression: the page of production's sizes charges eleven rows, and for each of ten rows two views and two whole pieces: more than 64 KiB") { database { s =>
    fixture(s,production)
    val charges=List.newBuilder[Long]
    val result=answered("the first page")(search(s,None,ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charges+=bytes })))
    assertEquals(result.page.rows.size,ArchiveSearchPolicy.maximumPageSize)
    // The page relation with its lookahead, then for each returned row and each of its two words the view the piece is
    // read through and the piece.
    val (page,evidence)=charges.result() match { case head::tail => (head,tail); case Nil => fail("nothing was charged") }
    val (views,pieces)=evidence.zipWithIndex.partition(_._2%2==0) match { case (even,odd) => (even.map(_._1),odd.map(_._1)) }
    assertEquals((views.size,pieces.size),(2*ArchiveSearchPolicy.maximumPageSize,2*ArchiveSearchPolicy.maximumPageSize))
    def near(bytes: Long,median: Int): Boolean = math.abs(bytes-median)<=median*tolerance
    assert(near(page/sessions,productionRowBytes),s"a row of the page is charged ${page/sessions} bytes")
    assert(pieces.forall(near(_,productionPieceBytes)),s"the pieces are charged $pieces")
    assert(views.forall(bytes => bytes>=70 && bytes<=90),s"the views are charged $views")
    // Observed: 11 rows of 2,085 are 22,935; 20 views of 77 are 1,540; 20 pieces of 2,659 are 53,180: 77,655 in all, of
    // which the pieces are two thirds. The rows and the views alone are 24,475.
    val total=charges.result().sum
    assert(total>=76800 && total<=78400,s"the page charges $total bytes")
    assert(total>64L*1024 && total<=ArchiveSearchPolicy.maximumSourceBytes,s"the page charges $total bytes")
  }}
  test("specified: a page whose rows are over the source budget is refused in the source budget's words") { database { s =>
    // Titles that together are the source budget: with the rest of their rows they are over it.
    fixture(s,short,wideTitle((ArchiveSearchPolicy.maximumSourceBytes/sessions).toInt))
    assertEquals(refusal(s,ReadBudget.unrestricted),("read-budget","archive search source byte budget exceeded"))
  }}
  test("specified: a page that the source budget admits and whose result is over the result budget is refused in the result budget's words") { database { s =>
    // Titles that together are the result budget in the ten rows of a page, so the result is over it; the sources, with
    // the eleventh row and the pieces, are within theirs.
    fixture(s,short,wideTitle((ArchiveSearchPolicy.maximumResultBytes/ArchiveSearchPolicy.maximumPageSize).toInt))
    var charged=0L
    assertEquals(refusal(s,ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charged+=bytes })),("read-budget","archive search result byte budget exceeded"))
    assert(charged>ArchiveSearchPolicy.maximumResultBytes && charged<=ArchiveSearchPolicy.maximumSourceBytes,s"the sources charged $charged bytes")
  }}
}
