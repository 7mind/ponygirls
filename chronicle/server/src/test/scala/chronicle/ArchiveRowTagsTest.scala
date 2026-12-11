package chronicle

import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.*

/** The tags of a page row against the tag lists production stores (owner decision Q111: a row carries a bounded number
  * of its session's tags, and a search's page is charged for them once).
  *
  * The sizes, measured on production on 2026-12-07 over 17,257 published sessions: the eleven sessions with the largest
  * page rows have 2,761, 1,359, 1,066, 901, 822, 801, 765, 755, 726, 709 and 563 tags, generated ones of about 13
  * characters; a row that carried all of them twice was charged 23 to 86 KB, the eleven together about 386 KB, against
  * the 256 KiB of a search ([[ArchiveSearchPolicy.maximumSourceBytes]]): a search whose page they were was refused.
  *
  * The fixture is those eleven sessions for reader a, each published with a piece for every sixteen of its tags (what a
  * piece may carry, ProblemPassages.maximumTags), and for reader b the same eleven with pieces that carry no tag: a
  * row of b differs from the row of a in the tags alone, so what a page of a is charged for its rows' tags is what it
  * is charged more than the page of b. The fixture's sizes are not production's: its tags are all 13 characters, so on
  * the tree before the unit its rows were charged 20,850 to 95,584 bytes and 400,544 together (the reviewer's run of
  * this fixture), against production's 23 to 86 KB and about 386 KB.
  *
  * PostgreSQL only: the rows a page is charged for are the backend's ([[ArchiveIndex.sourceSearch]]). What a row
  * carries on both stores is ArchiveIndexContract's.
  *
  * The cases run once for each stored form of the configured embedding space
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26 as its section 17 amends it, A21): the form
  * `text`, in which a start of this tree registers a space, and the form `piece`, on which the unit of these cases
  * was built and is deployed. */
abstract class ArchiveRowTagsCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=2.minutes
  /** The tags of the eleven sessions with the largest page rows of production. */
  private val productionTags=List(2761,1359,1066,901,822,801,765,755,726,709,563)
  /** The tags a row carries ([[ArchiveRows.shownTags]], whose value ArchiveIndexContract holds). */
  private val carried=32
  private val word="quokka"
  private val east=List(1.0,0.0,0.0)

  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(run)
  /** The generated tags of a session, each of 13 characters: in the port's order they are in the order of their numbers. */
  private def generated(count: Int): List[String] = List.tabulate(count)(number => f"topic-$number%07d")
  /** A session of `owner` with `tags` generated tags (none: its pieces carry no tag) and as many messages as that
    * many tags need pieces, each message published as one piece; the first message holds the search's word. The
    * pieces carry the tags from the last to the first, so the order they are stored in is not the port's. */
  private def session(s: PostgresStore,owner: String,count: Int,tags: Boolean): UUID = {
    val groups=generated(count).reverse.grouped(ProblemPassages.maximumTags).toList
    val base=Fixtures.snapshot()
    val messages=groups.indices.toList.map(position => Message(s"m$position",None,"user",if(position==0) s"a note on the $word" else s"a further note, number $position",Some("2026-01-01T00:00:00Z"),position))
    val metadata=base.metadata.copy(title="A session of many passages",tags=Nil)
    // One record of the source file a message.
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces).mkString("","\n","\n")
    val request=base.copy(source=base.source.copy(producerSessionId=UUID.randomUUID().toString),metadata=metadata,messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val id=s.postgres.ingest(owner,request).sessionId
    val claim=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(claim.sessionId,id)
    val pieces=Fragments.split(messages)
    assertEquals(pieces.size,groups.size,"one piece a message")
    assert(s.postgres.publish(claim,pieces.zip(groups).map((chunk,group) => IndexedChunk(chunk.copy(sessionId=id,tags=if(tags) group else Nil),east))))
    id
  }
  /** The sessions of `owner`, by id with the tags a row of each carries: the first `carried` of its tags in the port's
    * order. */
  private def fixture(s: PostgresStore,owner: String,counts: List[Int],tags: Boolean): Map[UUID,List[String]] =
    counts.map(count => session(s,owner,count,tags) -> (if(tags) ArchiveRows.tags(generated(count)).take(carried) else Nil)).toMap
  private val parsed=ArchiveExpression.parse(word)
  /** The web client's default search: the newest first unless relevance orders, ten rows a page. `expression`: the
    * word, unless a case asks for another. */
  private def query(cursor: Option[String],expression: String=word): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,cursor,ArchiveSearchPolicy.maximumPageSize,true)
  private def search(s: PostgresStore,reader: String,cursor: Option[String],budget: ReadBudget,expression: String=word): ArchiveSearchResult = {
    val q=query(cursor,expression); val parsed=ArchiveExpression.parse(expression)
    s.archiveIndex.sourceSearch(reader,q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,east)),budget)
  }
  /** A read that is to be answered: a refusal fails the case in the refusal's own words. */
  private def answered[A](what: String)(read: => A): A = try read catch { case DomainError(code,detail) => fail(s"$what is refused: $code, \"$detail\"") }
  /** A page of the search for `reader`, the first unless a cursor is given, and what it was charged for its rows: the
    * first charge of the read ([[ArchiveIndex.sourceSearch]]: the rows of the page, then the evidence). */
  private def charged(s: PostgresStore,reader: String,expression: String=word,cursor: Option[String]=None): (ArchiveSearchResult,Long) = {
    val charges=List.newBuilder[Long]
    val result=answered(s"a page of $reader")(search(s,reader,cursor,ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charges+=bytes }),expression))
    (result,charges.result().headOption.getOrElse(fail("nothing was charged")))
  }
  /** The column of a page's row that a page is not charged for: the owner's indexing choice. Named here, not taken
    * from the store. */
  private val uncharged="indexing_allowed"
  /** The two columns by which the statement of a page's rows frames them: which row carries the measure, and the
    * measure, what the rows are charged. They are no columns of a page's row. */
  private val frame=Set("frame","page_bytes")
  /** The rows of the first page of the search for `reader`, as the store read them: the search is sent on a pool that
    * keeps what it sends, and the one statement of it that reads the list's relation of rows, the statement of the
    * page's rows, is run again in a transaction of the case's own with the values it was sent with, each row as
    * PostgreSQL's JSON of it. The rows of sessions without the framing columns, and the measure that the statement's
    * first row carries, which holds no session. */
  private def relation(s: PostgresStore,reader: String,expression: String=word): (List[Json],Long) = {
    val recorded=new SentStatements
    val db=Database.withFactory(s.config,s.catalog,recorded)
    val sent=try {
      val q=query(None,expression); val parsed=ArchiveExpression.parse(expression)
      new PostgresArchiveIndex(db,new PostgresArchive(db,s.config),s.config).sourceSearch(reader,q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,east)),ReadBudget.unrestricted)
      recorded.taken().filter(_.sql.contains("corpus AS MATERIALIZED("))
    } finally db.close()
    assertEquals(sent.size,1,"one statement of a search reads the list's relation of rows")
    val text=sent.head.sql.substring(sent.head.sql.indexOf("WITH corpus AS MATERIALIZED("))
    assertEquals(sent.head.bound.map(_.kind),List.fill(4)("text"),"the reader's three values and the page's ids")
    val rows=IndexedRead.transaction(s.db)(c => Sql.rows(c,s"SELECT to_jsonb(p)::text FROM ($text) p",sent.head.bound.map(_.value)*)(r => Wire.parse(r.getString(1))))
    val members=rows.map(row => row.asObject.getOrElse(fail(s"a row of the statement is no object: $row")))
    val (measure,sessions)=members.partition(_("id").exists(_.isNull))
    assertEquals(measure.size,1,"one row carries the measure")
    (sessions.map(row => Json.fromJsonObject(row.filterKeys(column => !frame(column)))),measure.head("page_bytes").flatMap(_.asNumber).flatMap(_.toLong).getOrElse(fail(s"the measure is no number: ${measure.head}")))
  }
  /** The port's measure of the rows of a page without the column that is not charged. */
  private def measured(rows: List[Json]): Long = rows.map { row =>
    val members=row.asObject.getOrElse(fail(s"a row is no object: $row"))
    assert(members.contains(uncharged),s"every row has the column that is not charged, $uncharged")
    ReadBudget.bytes(Json.fromJsonObject(members.remove(uncharged)))
  }.sum
  /** What a page is charged for the tags of its rows more than for rows without a tag: for each row the port's measure
    * ([[ReadBudget.bytes]]) of the list it carries, less that of the empty list. */
  private def tagBytes(rows: Iterable[List[String]]): Long = rows.map(tags => ReadBudget.bytes(Json.arr(tags.map(Json.fromString)*))-ReadBudget.bytes(Json.arr())).sum
  private def shown(rows: List[ArchiveRow]): Map[UUID,List[String]] = rows.map(row => row.head.id -> row.tags).toMap

  test("regression: a search whose page is the eleven sessions of production's largest rows (2,761 to 563 tags) is answered; every row carries the first 32 of its session's tags, and the page is charged for those once") { database { s =>
    assertEquals((parsed.mode,parsed.textOperands),(SearchMode.Hybrid,List(word)))
    val stored=fixture(s,"a",productionTags,true)
    val control=fixture(s,"b",productionTags,false)
    assertEquals(stored.values.map(_.size).toSet,Set(carried))
    val (page,bytes)=charged(s,"a")
    assertEquals((page.page.rows.size,page.page.total,page.page.nextCursor.nonEmpty),(ArchiveSearchPolicy.maximumPageSize,productionTags.size.toLong,true))
    val next=answered("the second page")(search(s,"a",page.page.nextCursor,ReadBudget.unrestricted))
    assertEquals((next.page.rows.size,next.page.nextCursor),(1,None))
    assertEquals((page.page.rows++next.page.rows).map(_.tags.size),List.fill(productionTags.size)(carried),"the tags a row carries")
    assertEquals(shown(page.page.rows++next.page.rows),stored,"every row carries the first 32 of its session's tags")
    assert(page.evidence.forall(_.matches.nonEmpty),"every row of the page shows a place")
    // The same eleven sessions without a tag are charged the rows alone; the pages with the tags that much and, for
    // each row, the list the row carries, once. A page is charged for its own rows and for no lookahead, so the two
    // pages of a reader charge each of the eleven rows once; which ten the first page holds is by the sessions' ids,
    // which differ between the two readers, so the two pages of each are compared together.
    val (untagged,rowsAlone)=charged(s,"b")
    assertEquals((untagged.page.rows.size,untagged.page.total,shown(untagged.page.rows).values.toSet),(ArchiveSearchPolicy.maximumPageSize,productionTags.size.toLong,Set(List.empty[String])))
    assertEquals(control.size,productionTags.size)
    val (_,rest)=charged(s,"a",cursor=page.page.nextCursor); val (_,restAlone)=charged(s,"b",cursor=untagged.page.nextCursor)
    // A list of 32 tags of 13 characters is 544 bytes as charged and the empty list 2: 542 a row, 5,962 for eleven.
    assertEquals(tagBytes(stored.values),5962L)
    assertEquals(bytes+rest-rowsAlone-restAlone,tagBytes(stored.values),s"the two pages are charged $bytes and $rest bytes, the pages of the same sessions without tags $rowsAlone and $restAlone")
    // The first page's whole charge: the port's measure of every row that the statement of the page's rows returns,
    // the ten of the page, without the column that is not charged; and it is the measure that the statement carries.
    // The difference above cannot see an error both readers' pages share.
    val (rows,measure)=relation(s,"a")
    assertEquals(rows.size,ArchiveSearchPolicy.maximumPageSize,"the rows of the page, and no lookahead")
    assertEquals((bytes,measure),(measured(rows),measured(rows)),s"the page's charge against the port's measure of the page's rows without $uncharged")
  }}
  test("regression: the list of the same eleven sessions shows 32 tags a row, and tag: of a session's last tag selects it") { database { s =>
    val stored=fixture(s,"a",productionTags,true)
    def list(expression: String): ArchiveResult = s.archiveIndex.browse("a",ArchiveQuery(expression,ArchiveSort.Tags,SortDirection.Asc,None,100,false),ArchiveExpression.parse(expression),Nil)
    val listed=list("")
    assertEquals((listed.rows.size,listed.total),(productionTags.size,productionTags.size.toLong))
    assertEquals(listed.rows.map(_.tags.size),List.fill(productionTags.size)(carried),"the tags a row carries")
    assertEquals(shown(listed.rows),stored,"every row carries the first 32 of its session's tags")
    // The last tag of the longest list is that session's alone; the last of the shortest is in all eleven.
    assertEquals(list(s"tag:${generated(productionTags.max).last}").rows.map(_.messageCount),List((productionTags.max+ProblemPassages.maximumTags-1)/ProblemPassages.maximumTags))
    assertEquals(list(s"tag:${generated(productionTags.min).last}").total,productionTags.size.toLong)
  }}
  test("specified: a page is charged for a row's tags once, and for no more of them than the row carries") { database { s =>
    // Three sessions a reader: of 5 tags, of 32 and of 40.
    val counts=List(5,32,40)
    val stored=fixture(s,"a",counts,true)
    fixture(s,"b",counts,false)
    assertEquals(stored.values.map(_.size).toList.sorted,List(5,32,32))
    val (page,bytes)=charged(s,"a")
    val (untagged,rowsAlone)=charged(s,"b")
    assertEquals(shown(untagged.page.rows).values.toSet,Set(List.empty[String]))
    // Lists of 5, 32 and 32 tags of 13 characters: 83, 542 and 542 bytes more than the empty list.
    assertEquals(tagBytes(stored.values),1167L)
    assertEquals(bytes-rowsAlone,tagBytes(stored.values),s"the page is charged $bytes bytes, the page of the same sessions without tags $rowsAlone")
    assertEquals(shown(page.page.rows),stored)
  }}
  test("specified: the page of a search by a clause of several items is charged for a row's tags once, and its whole charge is the port's measure of the rows that the statement of the page's rows returns, without the column that is not charged") { database { s =>
    // «note» and the word, typed together: one term of two items, which the first passage of every session holds.
    val term=s"note $word"
    val asked=ArchiveExpression.parse(term)
    assertEquals((asked.mode,asked.terms.map(_.items),asked.textOperands),(SearchMode.Hybrid,List(List("note",word)),List(term)))
    // Four sessions a reader: of 5 tags, of 32, of 40 and of 700.
    val counts=List(5,32,40,700)
    val stored=fixture(s,"a",counts,true)
    fixture(s,"b",counts,false)
    assertEquals(stored.values.map(_.size).toList.sorted,List(5,32,32,32))
    val (page,bytes)=charged(s,"a",term)
    val (untagged,rowsAlone)=charged(s,"b",term)
    assertEquals(shown(page.page.rows),stored,"every row carries the first 32 of its session's tags")
    assertEquals(shown(untagged.page.rows).values.toSet,Set(List.empty[String]))
    assertEquals(page.evidence.map(_.matches.headOption.map(found => (found.kind,found.operand))),List.fill(counts.size)(Some((ArchiveMatchKind.Literal,term))),"every row shows the clause's word place")
    // Once: the page of the same sessions without tags is charged the rows alone; this page that much and, for each of
    // its four rows, the list the row carries. Lists of 5, 32, 32 and 32 tags of 13 characters: 83 and three times 542.
    assertEquals(tagBytes(stored.values),1709L)
    assertEquals(bytes-rowsAlone,tagBytes(stored.values),s"the page is charged $bytes bytes, the page of the same sessions without tags $rowsAlone")
    // The whole charge, which the difference cannot see where both pages share an error.
    val (rows,measure)=relation(s,"a",term)
    assertEquals(rows.size,counts.size,"the rows of the page")
    assertEquals((bytes,measure),(measured(rows),measured(rows)),s"the page's charge against the port's measure of the page's rows without $uncharged")
  }}
}
class ArchiveRowTagsTest extends ArchiveRowTagsCases(SpaceForm.Text)
class ArchiveRowTagsPieceTest extends ArchiveRowTagsCases(SpaceForm.Piece)
