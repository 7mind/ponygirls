package chronicle

import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*

/** What only PostgreSQL has of Search by clauses (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md,
  * section 6): the statements a request sends and their order, the bound of a clause's word leg, the texts of its
  * scores, its stop words. What the port fixes of the route, on both stores, is ArchiveClauseSearchContract's.
  *
  * The cases run once for each stored form of the configured embedding space, as ArchiveSearchCases' do
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): the form decides the statements of a
  * clause's vector leg. */
abstract class ArchiveClauseSearchCases(form: SpaceForm) extends munit.FunSuite with ClauseSearchFixtures {
  override val munitTimeout=2.minutes
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(run)
  private def search(s: PostgresStore,q: ArchiveQuery,reader: String="a",vectors: Map[String,List[Double]]=Map.empty): ArchiveSearchResult = searched(s.archiveIndex,q,reader,vectors)
  private def published(s: PostgresStore,session: UUID): ContentView = s.postgres.session("a",session).view

  /** The web's door on a pool of the store's database that keeps the text of every statement prepared on it, with
    * the numbers of the lexical candidates and the budget of a semantic leg that a case gives. */
  private final class Door(s: PostgresStore,lexical: LexicalRanking,budget: SemanticLegBudget) extends AutoCloseable {
    private val recorded=new RecordedStatements()
    private val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
    val index=new PostgresArchiveIndex(db,new PostgresArchive(db,s.config),s.config,budget,lexical)
    /** `read`'s answer and every statement it sent, in order. */
    def sent[A](read: => A): (A,List[String]) = { recorded.taken(); val result=read; (result,recorded.taken()) }
    def close(): Unit = db.close()
  }
  private def door[A](s: PostgresStore,lexical: LexicalRanking=LexicalRanking.production,budget: SemanticLegBudget=SemanticLegBudget.production)(run: Door => A): A = {
    val opened=new Door(s,lexical,budget); try run(opened) finally opened.close()
  }
  private def bounded(pieces: Int): LexicalRanking = LexicalRanking.production.copy(hybridPieces=pieces)

  // The parts of a statement's text by which a case tells what it is.
  /** The relation of the sessions that a clause admits: every statement of a clause's retrieval begins with it. */
  private val admitted="admitted AS MATERIALIZED("
  /** The vector leg of a clause's statement. */
  private val leg="ann AS MATERIALIZED("
  /** The admitted sessions' pieces, each session's by its id: the count of a clause with a field, and the leg that
    * ranks them exactly. */
  private val throughSessions=" FROM admitted c CROSS JOIN LATERAL(SELECT "
  private val counted="SELECT count(*) FROM (SELECT 1 FROM admitted c CROSS JOIN LATERAL("
  /** A statement that is ordered through a vector index: of the form `piece` by the index's own expression of a
    * search row's vector, of the form `text` over the entries of the space's vector table. */
  private def throughIndex(sql: String): Boolean = sql.contains("ORDER BY l2_normalize(ch.embedding)::halfvec(") || sql.contains(" v CROSS JOIN LATERAL(SELECT ch.* FROM ch_text_pieces_")
  /** The head's metadata lists (ch_revision_info.words), which the statement of the heads reads. */
  private val metadataLists="i.words"
  /** The statements of the clauses' retrievals among `sent`, each by its kind. */
  private def clauseStatements(sent: List[String]): List[String] = sent.filter(_.contains(admitted)).map { sql =>
    if(!sql.contains(leg)) { assert(sql.contains(counted),sql); "count" }
    else if(throughIndex(sql)) "index"
    else { assert(sql.contains(throughSessions),sql); "sessions" }
  }

  test("F2 (OR.R14), PostgreSQL's stop words: an excluded text whose words the store drops excludes nothing: `copper NOT the` is answered as `copper` is, also for a piece that holds `the`") { database { s =>
    val article=publish(s,"a",head("kettle notes",List("the copper kettle")),_ => east)
    val plain=publish(s,"a",head("pipe notes",List("a copper pipe")),_ => at(0.2))
    val found=search(s,card("copper NOT the"))
    assertEquals(ids(found).toSet,Set(article,plain))
    assertEquals(found,search(s,card("copper")))
  }}

  test("F3 (OR.R8, OR.R12): more matches than the bound of a clause's word leg: with the bound 3, of five sessions of one piece that holds the word, one in the window and four outside it, the one in the window alone is found, by a word's place; with the bound 5 all five are; five more such pieces of an owner the reader may not read change neither") { database { s =>
    // 999 pieces nearer than any other, then the piece of `inside`: the window holds it and none of the other four.
    val window=filler(s,SearchPolicy.candidatesPerLeg-1)
    val inside=publish(s,"a",head("inside notes",List("copper inside")),_ => at(0.1))
    val outside=List("one","two","three","four").map(name => publish(s,"a",head(s"$name notes",List(s"copper $name")),_ => far))
    def found(pieces: Int): ArchiveSearchResult = door(s,bounded(pieces))(d => searched(d.index,card("copper")))
    def held(): Unit = {
      val above=found(3)
      assertEquals((ids(above),above.page.total),(List(inside,window),2L),"the piece in the window that holds the word scores above the nearest piece")
      assertEquals(places(above,inside),List(word(published(s,inside),"m0",0,6,"copper")),"the word's credit: a word's place")
      val within=found(5)
      assertEquals((ids(within).toSet,within.page.total),((inside::window::outside).toSet,6L))
    }
    held()
    List("five","six","seven","eight","nine").foreach(name => publish(s,"c",head(s"$name notes",List(s"copper $name")),_ => at(3.0)))
    held()
  }}

  test("F4 (OR.R4): under a field that leaves few pieces a clause sends the count of its admitted pieces first and then ranks them exactly through their sessions; no statement of the request is ordered through a vector index; by meaning and in the default mode, under the product's budget") { database { s =>
    filler(s,beyondWindow,project="other")
    val rare=List.tabulate(3)(n => publish(s,"a",head(s"rare $n",List.tabulate(10)(i => s"rare session $n passage $i"),project="rare"),i => at(0.3+0.01*(10*n+i))))
    door(s) { d =>
      for(mode <- List("","mode:semantic ")) {
        val (found,sent)=d.sent(searched(d.index,card(s"${mode}project:rare needle")))
        assertEquals(ids(found),rare,mode)
        assertEquals(clauseStatements(sent),List("count","sessions"),mode)
        assertEquals(sent.filter(throughIndex),Nil,mode)
      }
      // Without the field the same text walks the vector index: the control of what the case tells a walk by.
      val (_,walked)=d.sent(searched(d.index,card("needle")))
      assertEquals(clauseStatements(walked),List("index"))
    }
  }}

  test("F5, F9, H1 (OR.R48), PostgreSQL's scores: a session's score in a cursor is its best piece's of its best clause, the fused score as a decimal text: a piece that holds the word, third by the vector, 1/61 and 1/63; a piece that two clauses find, at the better of its two scores, 2/61") { database { s =>
    val long=publish(s,"a",head("long notes",List("the nearest passage","a second passage","a copper kettle","a fourth passage","a fifth passage")),List(at(0.05),at(0.5),at(0.3),at(0.6),at(0.7)))
    publish(s,"a",head("short notes",List("a passage between")),_ => at(0.2))
    val first=search(s,card("copper",limit=1))
    assertEquals(ids(first),List(long))
    assertEquals(position(first.page.nextCursor).score,"0.03226645849596669269")
  }}
  test("F9 (OR.R41, OR.R48), PostgreSQL's scores: a piece that two clauses find counts at the better of its two scores: 2/61 for the clause in which it is the nearest, where the other gives it 1/61 and 1/63") { database { s =>
    val three=publish(s,"a",head("alloy notes",List("copper and zinc","an iron gate","a tin roof")),List(at(0.9),at(0.3),at(0.5)))
    publish(s,"a",head("door notes",List("a wooden door")),_ => at(2.0))
    val vectors=Map("zinc" -> at(1.0))
    def score(expression: String): String = { val first=search(s,card(expression,limit=1),vectors=vectors); assertEquals(ids(first),List(three),expression); position(first.page.nextCursor).score }
    assertEquals((score("copper OR zinc"),score("zinc"),score("copper")),("0.03278688524590163934","0.03278688524590163934","0.03226645849596669269"))
  }}

  test("H8 (OR.R47): one pass over the heads a request: for `harbour OR granite OR (project:x AND slate)` exactly one statement reads the heads' metadata lists, and it follows the statements of the third clause") { database { s =>
    filler(s,beyondWindow)
    val titled=publish(s,"a",head("harbour notes",List("an unrelated passage"),time=Some("2026-02-01T00:00:00Z")),_ => far)
    door(s) { d =>
      val (found,sent)=d.sent(searched(d.index,card("harbour OR granite OR (project:x AND slate)")))
      assert(ids(found).contains(titled))
      // A clause a retrieval: the first two walk the index, the third, with its field, counts and ranks exactly.
      assertEquals(clauseStatements(sent),List("index","index","count","sessions"))
      val lists=sent.zipWithIndex.collect { case (sql,at) if sql.contains(metadataLists) => at }
      assertEquals(lists.size,1,sent.filter(_.contains(metadataLists)).mkString("\n"))
      assert(lists.head>sent.lastIndexWhere(_.contains(admitted)),"the statement of the heads follows the last clause's statements")
    }
  }}

  /** After a change of the embedding space: `embedded` is embedded again, with the word four times in its piece;
    * `both` waits, with the word three times in its piece and in its title; `waiting` waits, with the word twice in
    * its piece; `last` waits, with the word once. PostgreSQL ranks a piece's words by their number here, so the
    * lexical ranks of the four pieces are 1 to 4 in that order. */
  private final case class Waiting(store: PostgresStore,embedded: UUID,both: UUID,waiting: UUID,last: UUID)
  private def waiting(first: PostgresStore): Waiting = {
    val embedded=publish(first,"a",head("bridge notes",List("copper copper copper copper bridge")),_ => east)
    val both=publish(first,"a",head("copper works",List("copper copper copper wire")),_ => east)
    val waiting=publish(first,"a",head("kettle notes",List("a copper copper kettle")),_ => east)
    val last=publish(first,"a",head("lamp notes",List("a copper lamp")),_ => east)
    val s=first.under(EmbeddingSpaceCases.space(first.config,"space-2"))
    Iterator.continually(s.postgres.claim(Set(s.config.profile),ClaimScope.Owner("a"),300)).takeWhile(_.nonEmpty).flatten.foreach { taken =>
      if(taken.sessionId==embedded) assert(s.postgres.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=embedded,summary=passage),east))))
      else s.postgres.fail(taken,"annotation-decision-unmatched",IndexingStage.Annotation)
    }
    assertEquals(s.search.embeddingProgress("a"),EmbeddingProgress(1,0,3))
    Waiting(s,embedded,both,waiting,last)
  }
  test("OR.R52, OR.R48 (the owner's answer Q142): a waiting session is scored by the words of its piece alone: the reciprocal of 60 and its lexical rank among all candidates, and not the flat score; one whose title holds the word too has the flat score where that is the larger; the embedded piece that holds the word most has both parts") { PostgresAdapter.database(Fixtures.config(),form) { first =>
    val w=waiting(first); val s=w.store
    val whole=search(s,card("copper"))
    assertEquals((ids(whole),whole.page.total),(List(w.embedded,w.both,w.waiting,w.last),4L))
    val view=published(s,w.waiting)
    assertEquals((row(whole,w.waiting).matchedView,places(whole,w.waiting)),(Option(view),List(word(view,"m0",2,8,"copper"))))
    assertEquals((row(whole,w.both).matchedView,places(whole,w.both)),(Option(published(s,w.both)),List(word(published(s,w.both),"m0",0,6,"copper"))),"a piece and a title: the published view and the piece's place")
    // The scores, from the cursors of the chain of pages of one row: 2/61; the larger of 1/62 and the flat 1/61; 1/63.
    var cursor=Option.empty[String]; var scores=List.empty[(UUID,String)]
    for(_ <- 0 until 3) { val one=search(s,card("copper",limit=1,cursor=cursor)); cursor=one.page.nextCursor; scores:+=(ids(one).head -> position(cursor).score) }
    assertEquals(scores,List(w.embedded -> "0.03278688524590163934",w.both -> "0.01639344262295081967",w.waiting -> "0.01587301587301587302"))
  }}
  test("OR.R52, OR.R8 (the owner's answer Q142): above the bound of a clause's word leg no piece is found by its words alone, a waiting one included: with the bound 2 and four pieces that hold the word, the embedded session is found by its piece in the window, the waiting session with the word in its title by its title alone, in the head's view without evidence, and the other waiting sessions are not found") { PostgresAdapter.database(Fixtures.config(),form) { first =>
    val w=waiting(first); val s=w.store
    val found=door(s,bounded(2))(d => searched(d.index,card("copper")))
    assertEquals((ids(found).toSet,found.page.total),(Set(w.embedded,w.both),2L))
    assertEquals((row(found,w.both).matchedView,places(found,w.both)),(Option(ContentView(1,None)),Nil))
    assertEquals(places(found,w.embedded),List(word(published(s,w.embedded),"m0",0,6,"copper")))
    val within=door(s,bounded(4))(d => searched(d.index,card("copper")))
    assertEquals((ids(within).toSet,within.page.total),(Set(w.embedded,w.both,w.waiting,w.last),4L),"at the bound every one is found")
  }}
}
class ArchiveClauseSearchTest extends ArchiveClauseSearchCases(SpaceForm.Text)
class ArchiveClauseSearchPieceTest extends ArchiveClauseSearchCases(SpaceForm.Piece)
