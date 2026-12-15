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

  /** The web's door on a pool of the store's database that keeps every statement the pool sends, with its bound
    * values, with the numbers of the lexical candidates and the budget of a semantic leg that a case gives, under
    * the configuration `config` (the store's, or the store's with a case's statement timeout). */
  private final class Door(s: PostgresStore,lexical: LexicalRanking,budget: SemanticLegBudget,config: Config,connections: ponygirls.runtime.JdbcConnectionFactory => ponygirls.runtime.JdbcConnectionFactory) extends AutoCloseable {
    private val recorded=new SentStatements
    private val db=Database.withFactory(config,IndexProfileCatalog.current(config),connections(recorded))
    val index=new PostgresArchiveIndex(db,new PostgresArchive(db,config),config,budget,lexical)
    /** `read`'s answer and every statement it sent, in order, each with its bound values. */
    def executed[A](read: => A): (A,List[SentStatements.Sent]) = { recorded.taken(); val result=read; (result,recorded.taken()) }
    /** `read`'s answer and the text of every statement it sent, in order. */
    def sent[A](read: => A): (A,List[String]) = { val (result,statements)=executed(read); (result,statements.map(_.sql)) }
    def close(): Unit = db.close()
  }
  private def door[A](s: PostgresStore,lexical: LexicalRanking=LexicalRanking.production,budget: SemanticLegBudget=SemanticLegBudget.production,config: PostgresStore => Config=_.config,
    connections: ponygirls.runtime.JdbcConnectionFactory => ponygirls.runtime.JdbcConnectionFactory=identity)(run: Door => A): A = {
    val opened=new Door(s,lexical,budget,config(s),connections); try run(opened) finally opened.close()
  }
  private def bounded(pieces: Int): LexicalRanking = LexicalRanking.production.copy(hybridPieces=pieces)

  // The parts of a statement's text by which a case tells what it is.
  /** The relation of the sessions that a clause admits. The count of a clause with a field and the statement that
    * ranks its pieces exactly begin with it, and so does a walk whose word leg may read it; a walk by meaning
    * under a field whose rows the clause's select for one session tests holds none (unit WW, the web's wide
    * field). */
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
  /** The statements of the clauses' retrievals among `sent`, each by its kind. Unit WW (the web's wide field) edits
    * how one is told: until that unit by the relation's text, with which every statement of a clause began; since
    * it a walk by meaning under a field holds no relation, and this recognizer left it out. A clause's statement is
    * told by what it is itself: the count of the admitted sessions' pieces, or a statement with a vector leg. */
  private def clauseStatements(sent: List[String]): List[String] = sent.filter(sql => sql.contains(counted) || sql.contains(leg)).map { sql =>
    if(!sql.contains(leg)) "count"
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
      assertEquals(clauseStatements(walked).head,"index")
    }
  }}

  test("unit MF (the medium filter), B2, through the web's door: two fields joined by OR over one text are one clause, which is counted first and then ranked exactly through its sessions, once; so is a clause under a branch; no statement of either request is ordered through a vector index, and the rows are the sessions that the fields admit, nearest first, without the nearer session that neither field admits and without a nearer session of another owner in one of the fields' projects, which is its owner's only row; a reader of no session has no row; once the reader may read that owner's sessions the nearer session is the first row, and with that owner's indexing off it is no row and in no count; by meaning and in the default mode, under the product's budget") { database { s =>
    val aside=publish(s,"a",head("aside",List.tabulate(5)(i => s"aside passage $i"),project="aside"),i => at(0.05+0.01*i))
    val one=List.tabulate(2)(n => publish(s,"a",head(s"one $n",List.tabulate(5)(i => s"one session $n passage $i"),project="one"),i => at(0.3+0.01*(5*n+i))))
    val two=List.tabulate(2)(n => publish(s,"a",head(s"two $n",List.tabulate(5)(i => s"two session $n passage $i"),project="two"),i => at(0.5+0.01*(5*n+i))))
    // Who may be found: a session of an owner that the reader may not read, in one of the fields' projects and
    // nearer the query than every other.
    val foreign=publish(s,"c",head("foreign",List.tabulate(5)(i => s"foreign passage $i"),project="one"),i => at(0.01+0.001*i))
    door(s) { d =>
      for(mode <- List("","mode:semantic ")) {
        val (found,sent)=d.sent(searched(d.index,card(s"$mode(project:one OR project:two) needle")))
        assertEquals((ids(found),clauseStatements(sent),sent.filter(throughIndex)),(one++two,List("count","sessions"),Nil),s"${mode}two fields")
        val (every,under)=d.sent(searched(d.index,card(s"${mode}branch:main needle")))
        assertEquals((ids(every),clauseStatements(under),under.filter(throughIndex)),(aside::one++two,List("count","sessions"),Nil),s"${mode}a branch")
        // The other owner reads its own session alone; a reader of no session reads none.
        assertEquals((answer(searched(d.index,card(s"$mode(project:one OR project:two) needle"),reader="c")),answer(searched(d.index,card(s"${mode}branch:main needle"),reader="b"))),
          (Right((List(foreign),1L,false)),Right((Nil,0L,false))),s"${mode}the other readers")
      }
      // Once the reader may read that owner's sessions, the nearer session is the first row; and with that owner's
      // indexing off it is no row and in no count again.
      s.share("c","a")
      for(mode <- List("","mode:semantic ")) {
        val (shared,sent)=d.sent(answer(searched(d.index,card(s"$mode(project:one OR project:two) needle"))))
        assertEquals((shared,clauseStatements(sent)),(Right((foreign::one++two,5L,false)),List("count","sessions")),s"${mode}shared")
      }
      s.chooseIndexing("c",false)
      for(mode <- List("","mode:semantic ")) {
        val (off,sent)=d.sent(answer(searched(d.index,card(s"$mode(project:one OR project:two) needle"))))
        assertEquals((off,clauseStatements(sent)),(Right((one++two,4L,false)),List("count","sessions")),s"${mode}the owner's indexing off")
      }
    }
  }}

  test("unit MF (the medium filter), B2 at the product's bounds, through the web's door: a field that leaves 20,006 pieces, more than the 20,000 up to which alone a counted set was ranked exactly before the unit, is counted and then ranked exactly through its sessions under the product's budget, and so is the one clause of that field and another joined by OR; no statement of either request is ordered through a vector index, and the row is the session that holds the window's pieces; under an exact bound of 20,000 pieces each of the requests sends the count and then walks the index; by meaning and in the default mode") { database { s =>
    // One session of 20,001 pieces, each nearer the query than every other piece, and one of five pieces beside it
    // in its project; a session of another project.
    val wide=filler(s,ponygirls.retrieval.postgres.PostgresCandidatePolicy.exactScanChunks+1,project="wide")
    publish(s,"a",head("beside",List.tabulate(5)(i => s"beside passage $i"),project="wide"),i => at(0.5+0.01*i))
    publish(s,"a",head("aside",List.tabulate(5)(i => s"aside passage $i"),project="aside"),i => at(0.6+0.01*i))
    s.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val requests=for(mode <- List("","mode:semantic "); fields <- List("project:wide","(project:wide OR project:aside)")) yield s"$mode$fields needle"
    /** Each request with its rows and the statements of its clause, by their kinds. */
    def routes(budget: SemanticLegBudget): List[(String,List[UUID],List[String])] = door(s,budget=budget) { d =>
      requests.map { request => val (found,sent)=d.sent(searched(d.index,card(request))); (request,ids(found),clauseStatements(sent)) }
    }
    assertEquals(routes(SemanticLegBudget.production),requests.map(request => (request,List(wide),List("count","sessions"))))
    // The bound of before the unit: the count stops one piece above it, and what follows it is the walk. Whether
    // that walk fills its window is the index's: the pieces of the wide session stand at few distinct vectors.
    assertEquals(routes(SemanticLegBudget.production.copy(exactScanChunks=ponygirls.retrieval.postgres.PostgresCandidatePolicy.exactScanChunks)).map((request,rows,kinds) => (request,rows,kinds.take(2))),
      requests.map(request => (request,List(wide),List("count","index"))))
  }}

  test("unit MF (the medium filter), B3, through the web's door: a clause under a field whose walk comes back short, and short again under the second pass's budget, is counted once more and then ranked exactly, where the request was refused: the count, the walk, the walk again, the count and the pieces of the admitted sessions; the rows are the field's sessions, nearest first, and none of another owner's pieces, which lie nearest the query in the same project; a reader of no session has no row, by the count and the ranking of the empty set; by meaning and in the default mode") { database { s =>
    // Twice a batch of the vector index's scan of pieces that the reader may not read, each of a text of its own,
    // nearest the query (SemanticLegBudgetTest's device): a walk that ends after one batch reaches none of the
    // reader's pieces. The budget's exact bound is below the 30 pieces of the reader's three sessions.
    val batch=ponygirls.retrieval.postgres.PostgresCandidatePolicy.efSearch
    (0 until 2).foreach(n => publish(s,"c",head(s"hidden $n",List.tabulate(batch)(i => s"hidden session $n passage $i"),project="rare"),i => at(0.002+0.1*(n*batch+i)/(2*batch))))
    val rare=List.tabulate(3)(n => publish(s,"a",head(s"rare $n",List.tabulate(10)(i => s"rare session $n passage $i"),project="rare"),i => at(0.3+0.01*(10*n+i))))
    s.db.transaction(c => Sql.exec(c,"ANALYZE"))
    door(s,budget=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=20)) { d =>
      for(mode <- List("","mode:semantic ")) {
        val (found,sent)=d.sent(answer(searched(d.index,card(s"${mode}project:rare needle"))))
        assertEquals((found,clauseStatements(sent)),(Right((rare,3L,false)),List("count","index","index","count","sessions")),mode)
        // Who may be found: a reader of no session reads none, by the count alone and the empty set's ranking.
        val (none,counted)=d.sent(answer(searched(d.index,card(s"${mode}project:rare needle"),reader="b")))
        assertEquals((none,clauseStatements(counted)),(Right((Nil,0L,false)),List("count","sessions")),s"${mode}a reader of no session")
      }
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

  test("H8 (OR.R47): one pass over the heads a request: for `harbour OR granite OR (project:x AND slate)` exactly one statement reads the heads' metadata lists, and it follows the statements of the third clause; for the one clause of `harbour` one too") { database { s =>
    filler(s,beyondWindow)
    val titled=publish(s,"a",head("harbour notes",List("an unrelated passage"),time=Some("2026-02-01T00:00:00Z")),_ => far)
    door(s) { d =>
      val (found,sent)=d.sent(searched(d.index,card("harbour OR granite OR (project:x AND slate)")))
      assert(ids(found).contains(titled))
      // A clause a retrieval, in the clauses' order. The first two, without a field, walk the index, and each sends
      // a count and a second pass only where its walk came back short (SemanticLeg.complete); the third, with its
      // field, counts first and ranks exactly.
      val (fielded,plain)=sent.filter(_.contains(admitted)).partition(_.contains("c.metadata->>'project'"))
      assertEquals(clauseStatements(fielded),List("count","sessions"))
      val walk="index( count (sessions|index))?"
      assert(clauseStatements(plain).mkString(" ").matches(s"$walk $walk"),clauseStatements(plain).toString)
      assertEquals(sent.filter(_.contains(admitted)),plain++fielded,"the clauses' statements in the clauses' order")
      val lists=sent.zipWithIndex.collect { case (sql,at) if sql.contains(metadataLists) => at }
      assertEquals(lists.size,1,sent.filter(_.contains(metadataLists)).mkString("\n"))
      assert(lists.head>sent.lastIndexWhere(_.contains(admitted)),"the statement of the heads follows the last clause's statements")
      // A request of one clause: one such statement too, after the clause's statements.
      val (alone,one)=d.sent(searched(d.index,card("harbour")))
      assert(ids(alone).contains(titled))
      assertEquals(one.count(_.contains(metadataLists)),1,one.filter(_.contains(metadataLists)).mkString("\n"))
      assert(one.indexWhere(_.contains(metadataLists))>one.lastIndexWhere(_.contains(admitted)),"the statement of the heads follows the clause's statements")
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
  /** F8's state. Published under the first space, each of one piece that holds the word, in one project: two
    * sessions of the reader's own, `own` and `mine`, and one of an owner whom the reader may not read, `hidden`.
    * The start under another embedding space queues every session again: `own` is embedded again, and the other
    * two sessions fail and wait. `store` is the store under that space. */
  private final case class HiddenWaiting(store: PostgresStore,own: UUID,mine: UUID,hidden: UUID)
  private def hiddenWaiting(first: PostgresStore): HiddenWaiting = {
    val own=publish(first,"a",head("kettle notes",List("a copper kettle"),project="rare"),_ => east)
    val mine=publish(first,"a",head("lamp notes",List("a copper lamp"),project="rare"),_ => east)
    val hidden=publish(first,"c",head("coin notes",List("a copper coin"),project="rare"),_ => east)
    val s=first.under(EmbeddingSpaceCases.space(first.config,"space-2"))
    for(owner <- List("a","c")) Iterator.continually(s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),300)).takeWhile(_.nonEmpty).flatten.foreach { taken =>
      if(taken.sessionId==own) assert(s.postgres.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=own,summary=passage),at(0.3)))))
      else s.postgres.fail(taken,"annotation-decision-unmatched",IndexingStage.Annotation)
    }
    assertEquals((s.search.embeddingProgress("a"),s.search.embeddingProgress("c")),(EmbeddingProgress(1,0,1),EmbeddingProgress(0,0,1)))
    HiddenWaiting(s,own,mine,hidden)
  }
  test("F8 (OR.R52; the owner's answer Q142), who may be found where a clause's statement reads the relation of the admitted sessions: a session that waits after a change of the embedding space, of an owner whom the reader may not read, is no row and is not counted, although its piece holds the word and its head has the field's project: the request, under a project, where the clause is counted and then ranked exactly through its sessions, is answered with the reader's own two sessions, the one that is embedded again and the one that waits and is found by its words; the owner of the hidden session finds it under the project, and neither of the reader's; in the default mode") { PostgresAdapter.database(Fixtures.config(),form) { first =>
    val state=hiddenWaiting(first); val s=state.store
    val (own,mine,hidden)=(state.own,state.mine,state.hidden)
    // Under the project the clause is counted and ranked exactly, under the product's budget: it does not walk.
    // A clause without a field walks first and is ranked exactly only where its walk came back short, and what a
    // walk reaches is the vector index's to say: that route is not asked here.
    val (fielded,sentFielded)=door(s)(d => d.sent(answer(searched(d.index,card("project:rare copper")))))
    // The answer, before anything of the statements.
    val due: Answer=Right((List(own,mine),2L,false))
    assertEquals(fielded,due,s"`project:rare copper`: the reader's own two sessions, the embedded one first, and a total of 2; not the session that the reader may not read, $hidden")
    assertEquals(clauseStatements(sentFielded),List("count","sessions"),"`project:rare copper`: the count and the exact ranking")
    // The owner of the session that reader a may not read finds it, by its words: it is hidden from a, not lost.
    assertEquals(answer(search(s,card("project:rare copper"),reader="c")),Right((List(hidden),1L,false)),"the owner of the hidden session, under the project")
  }}
  test("F8, the clause without a field (OR.R52; the owner's answer Q142), who may be found where a clause without a field is ranked exactly, as it is after a walk that came back short: on F8's state the clause's admission and its text, built as the door builds them, are executed directly: the count of its admitted pieces has the one piece of the reader's that is embedded under the space, and the statement that ranks its pieces exactly through its sessions has as its candidates a piece of each of the reader's own two sessions, the embedded one with its distance and the waiting one by its words alone; nothing is of the session that waits and that the reader may not read, whose list holds the word as theirs do; no vector index is read") { PostgresAdapter.database(Fixtures.config(),form) { first =>
    val state=hiddenWaiting(first); val s=state.store
    // The clause without a field as the door gives it to the retrieval of pieces: its admission, and its text in
    // the default mode, the clause's word query under the web's reach of the word leg (PostgresArchiveIndex,
    // searchByClauses).
    val typed="copper"
    val clause=ArchiveClauses.route(card(typed),ArchiveExpression.parse(typed)) match { case ClauseRoute.Clauses(List(one)) => one; case other => fail(s"`$typed`: not one clause: $other") }
    val built=s.archiveIndex.admitted("a",clause.filter)
    assertEquals((built.filtered,built.scope.isDefined,built.session.isDefined),(false,false,false),s"`$typed`: a clause without a field has no filter, no scope and no select for one session")
    val asked=OperandWords.query(TextTerm(clause.items)).getOrElse(fail(s"`$typed`: a clause without a word"))
    val text=PieceText(SearchMode.Hybrid,east,Some(WordQuery(asked.text,asked.args)),WordReach.Every,Nil)
    val module=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production)
    val vectors=PostgresAdapter.stored(s.db,s.config)
    // The fixture: the list of each session's piece holds the clause's word, the hidden session's as the reader's.
    def holding(session: UUID): Int = s.db.transaction(c => Sql.one(c,s"SELECT count(*) FROM ch_search_words w WHERE w.session_id=? AND w.words @@ ${asked.text}",(List[Sql.Param](session)++asked.args)*)(_.getInt(1)).get)
    assertEquals((holding(state.own),holding(state.mine),holding(state.hidden)),(1,1,1),"the lists that hold the word, of each session")
    // The count of the clause's admitted pieces: the one piece that is embedded under the space, of sessions whose
    // recorded pieces are within the gate.
    val count=module.count(built,vectors)
    assertEquals(s.db.transaction(c => Sql.one(c,count.sql,count.args*)(r => (r.getLong(1),r.getBoolean(2)))),Some((1L,true)),s"`$typed`: the count of the admitted pieces, and whether the recorded pieces are within the gate")
    // The exact ranking through the clause's sessions: its candidates, the best first, each with whether it has no
    // distance.
    val ranked=module.candidates(built,text,vectors,VectorWay.Sessions)
    val candidates=IndexedRead.transaction(s.db) { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      Sql.rows(c,ranked.sql+" SELECT session_id,distance IS NULL FROM scored ORDER BY score DESC",ranked.args*)(r => (r.getObject(1,classOf[UUID]),r.getBoolean(2)))
    }
    assertEquals(candidates,List((state.own,false),(state.mine,true)),
      s"`$typed`: the candidates of the exact ranking are a piece of each of the reader's own two sessions, the embedded one first and with its distance, the waiting one without; none is of the session that the reader may not read, ${state.hidden}")
  }}

  // ---- What a request sends beside its clauses' statements ----

  /** The statement that sets the floor of the lists' working memory (ArchiveSearchPolicy.configureLexical). */
  private val memoryFloor="set_config('work_mem'"
  /** A statement that reads a word list. */
  private val lists="ch_search_words"
  /** How a request's lock statement begins. The statement of each mode is the product's
    * (PostgresArchiveIndex.hybridLocks, PostgresArchiveIndex.semanticLocks): what a request sends is compared with
    * it by name, and what it asks for is read where it is executed ([[lockedTables]]). In which order it names its
    * tables is StartLockOrderTest's, which reads the tables that a search's transaction asks for, in their order. */
  private val locks="LOCK TABLE "
  /** The three tables that a request's lock statement names in ACCESS SHARE mode
    * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 4.9: the mode of a read, which a role that may
    * only select is granted and which waits behind no lock that a read does not wait behind), in the order of
    * their names. */
  private val lockedTables=List("ch_lineage_segments","ch_revision_info","ch_search_chunks")
  /** The statement of a page's rows: the one statement of a request that sends the list's relation of rows. */
  private val corpus="corpus AS MATERIALIZED("
  private val rowsOfNamed=" AND s.id=ANY(?::uuid[]))"
  private def bound(statement: SentStatements.Sent): List[Sql.Param] = statement.bound.map { value =>
    value.kind match {
      case "text" => value.value
      case "int" => value.value.toInt
      case "long" => value.value.toLong
      case "boolean" => value.value.toBoolean
      case "uuid" => UUID.fromString(value.value)
      case other => fail(s"a bound value of a kind that Sql.bind does not send: $other")
    }
  }

  test("OR.R40: a request whose every clause is dropped sends no statement of a leg: no lock statement, no clause's statement, no statement of the heads and none of rows") { database { s =>
    publish(s,"a",head("copper notes",List("a copper kettle")),_ => east)
    door(s) { d =>
      val q=card("copper AND NOT copper"); val parsed=ArchiveExpression.parse(q.expression)
      assertEquals(ArchiveClauses.route(q,parsed),ClauseRoute.Clauses(Nil))
      val (found,sent)=d.sent(d.index.sourceSearch("a",q,parsed,Nil,ReadBudget.unrestricted))
      assertEquals(found,ArchiveSearchResult(ArchiveResult(Nil,0L,None,ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg),true),Nil))
      assertEquals(sent.filter(sql => sql.startsWith(locks) || sql.contains(admitted) || sql.contains(leg) || sql.contains(metadataLists) || sql.contains(corpus) || sql.contains(lists) || sql.contains("ch_search_chunks")),Nil)
      // The control: the same door sends them for a request with a clause.
      val (_,asked)=d.sent(searched(d.index,card("copper")))
      assert(asked.exists(_.startsWith(locks)) && asked.exists(_.contains(leg)) && asked.exists(_.contains(metadataLists)) && asked.exists(_.contains(corpus)),asked.mkString("\n"))
    }
  }}

  test("OR.R42, OR.R16: in the default mode a request gives its transaction the floor of 16 MB of working memory before its first statement that reads a list, and by meaning it sets none for a clause that walks the index; each sends one lock statement, its mode's, before its first clause's statement") { database { s =>
    publish(s,"a",head("kettle notes",List("a copper kettle")),_ => east)
    door(s) { d =>
      val (_,hybrid)=d.executed(searched(d.index,card("copper NOT iron")))
      val floors=hybrid.zipWithIndex.collect { case (statement,at) if statement.sql.contains(memoryFloor) => at -> bound(statement) }
      assertEquals(floors.map(_._2),List(List[Sql.Param](ArchiveSearchPolicy.minimumLexicalWorkMemory)))
      assert(floors.head._1<hybrid.indexWhere(_.sql.contains(lists)),"the floor is set before the first statement that reads a list")
      assertEquals(hybrid.map(_.sql).filter(_.startsWith(locks)),List(PostgresArchiveIndex.hybridLocks))
      assert(hybrid.indexWhere(_.sql.startsWith(locks))<hybrid.indexWhere(_.sql.contains(admitted)),"the lock statement precedes the first clause's statement")
      // By meaning an excluded word still reads the candidates' lists, and the request sets no working memory.
      val (_,semantic)=d.executed(searched(d.index,card("mode:semantic copper NOT iron")))
      assert(semantic.exists(_.sql.contains(lists)),"an exclusion reads the candidates' lists")
      assertEquals(semantic.map(_.sql).filter(_.contains("work_mem")),Nil)
      assertEquals(semantic.map(_.sql).filter(_.startsWith(locks)),List(PostgresArchiveIndex.semanticLocks))
      assert(semantic.indexWhere(_.sql.startsWith(locks))<semantic.indexWhere(_.sql.contains(admitted)))
    }
  }}
  test("OR.R16: the lock statement of each mode asks for the lock of a read on its three tables and for no other lock: executed in a transaction of the case's own, it leaves its backend holding ACCESS SHARE on ch_revision_info, on ch_search_chunks and on ch_lineage_segments, no other mode on any of the three, and no lock on any other relation") { database { s =>
    /** Every lock that this backend holds on a relation outside the system schemas, as `relation mode`, in the
      * order of the relations' names: no relation is left out by its name. */
    def held(c: java.sql.Connection): List[String] = Sql.rows(c,"""SELECT t.relname||' '||l.mode FROM pg_locks l JOIN pg_class t ON t.oid=l.relation
      WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND l.granted AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database())
        AND t.relnamespace NOT IN ('pg_catalog'::regnamespace,'pg_toast'::regnamespace) ORDER BY 1""")(_.getString(1))
    for((mode,statement) <- List("the default mode" -> PostgresArchiveIndex.hybridLocks,"by meaning" -> PostgresArchiveIndex.semanticLocks)) {
      // The transaction holds no such lock before the statement. What it holds after the statement and did not
      // hold before it is the statement's: the three tables, each in the mode of a read, and nothing else.
      val (before,after)=s.db.transaction { c => val first=held(c); Sql.exec(c,statement); (first,held(c)) }
      assertEquals((before,after.diff(before)),(Nil,lockedTables.map(_+" AccessShareLock")),mode)
    }
  }}

  // ---- Values are bound (the brief's rule; OneRetrievalTest's "ruling 3" holds it of the agents' door) ----

  test("every typed value of a request that is answered by clauses is a bound parameter: no item of a clause, no excluded word, no value of a field and no id of a candidate or of the page stands in the text of a statement that the request sends, in the default mode and by meaning, without a field and with fields; each request answers, and each value that the store is to have is the value of a parameter") { database { s =>
    val (project,tag,branch)=("projectw3x8m","tagj6n4c","branchk2v5t")
    val request={ val base=head("tokens",List("needle thread token5y2b here"),project=project); base.copy(metadata=base.metadata.copy(gitBranch=Some(branch))) }
    val session=publish(s,"a",request,_ => east,_ => List(tag))
    val other=publish(s,"a",head("others",List("needle thread plain")),_ => at(0.2))
    val tokens=List("token5y2b","vetoq4r7",project,tag,branch,session.toString,other.toString)
    door(s) { d =>
      for(mode <- List("","mode:semantic "); fields <- List("",s"project:$project tag:$tag branch:$branch ")) {
        val expression=s"$mode${fields}needle token5y2b NOT vetoq4r7"
        val (found,sent)=d.executed(searched(d.index,card(expression)))
        assert(ids(found).contains(session),expression)
        assert(sent.exists(_.sql.contains(admitted)) && sent.exists(_.sql.contains(corpus)),s"$expression: a clause's statements and the statement of rows were recorded")
        for(statement <- sent; token <- tokens) assert(!statement.sql.toLowerCase.contains(token),s"$expression: the typed value $token stands in a statement's text:\n${statement.sql}")
        // What the store is to have of them: the excluded word and the ids in both modes, the clause's item where
        // the words are asked for, the fields' values where the request has fields.
        val values=sent.flatMap(_.bound.map(_.value.toLowerCase))
        val sentTo=List("vetoq4r7",session.toString)++(if(mode.isEmpty) List("token5y2b") else Nil)++(if(fields.isEmpty) Nil else List(project,tag,branch))
        for(token <- sentTo) assert(values.exists(_.contains(token)),s"$expression: $token is the value of no parameter")
      }
    }
  }}

  // ---- The deadline (OR.R33): a table lock and the statement timeout, as ArchiveSearchTest has them for mode:lexical ----

  /** A request that waits for `table`, which another transaction holds, fails `deadline` when the pool's statement
    * timeout ends the statement that waits, and not before; nothing of a page is answered. `waited`: what the
    * statement that waited is, the last that the request sent. */
  private def deadline(s: PostgresStore,table: String,expression: String,waited: String => Boolean): Unit = {
    val budget=1.second; val slack=5.seconds
    door(s,config=store => store.config.copy(databaseLimits=store.config.databaseLimits.copy(statementTimeout=budget))) { bounded =>
      assertEquals(ids(searched(bounded.index,card(expression))).size,1,"the request is answered while nothing is held")
      s.db.transaction { c =>
        Sql.exec(c,s"LOCK TABLE $table IN ACCESS EXCLUSIVE MODE")
        val start=System.nanoTime()
        val waiting=java.util.concurrent.CompletableFuture.supplyAsync[(Either[String,ArchiveSearchResult],List[String])](() => bounded.sent(try Right(searched(bounded.index,card(expression))) catch { case error: DomainError => Left(error.code) }))
        val (outcome,sent)=waiting.get((budget+slack).toSeconds,java.util.concurrent.TimeUnit.SECONDS)
        val elapsed=(System.nanoTime()-start)/1000000
        assertEquals(outcome,Left("deadline"))
        assert(elapsed>=budget.toMillis && elapsed<(budget+slack).toMillis,s"unexpected statement deadline: $elapsed ms")
        assert(waited(sent.last),s"the statement that waited: ${sent.last}")
      }
    }
  }
  test("OR.R33: a clause's statement that the statement timeout ends while it waits for the word lists fails the request `deadline`, at the configured time and with no page") { database { s =>
    publish(s,"a",head("kettle notes",List("a copper kettle")),_ => east)
    deadline(s,"ch_search_words","copper",sql => sql.contains(admitted) && sql.contains(leg) && sql.contains(lists))
  }}
  test("OR.R33, OR.R16: the request's lock statement that the statement timeout ends while it waits fails the request `deadline`, at the configured time and with no page") { database { s =>
    publish(s,"a",head("kettle notes",List("a copper kettle")),_ => east)
    deadline(s,"ch_lineage_segments","mode:semantic copper",_==PostgresArchiveIndex.semanticLocks)
  }}

  // ---- A score that is no number (OR.R44) ----

  if(form==SpaceForm.Piece)
  test("OR.R44: a candidate whose stored vector has the length zero has a score that is no finite number: the request fails `projection`, and the refusal names the session and the chunk, with and without a field; before the vector was made so the request was answered") { database { s =>
    val sound=publish(s,"a",head("kettle notes",List("a copper kettle")),_ => east)
    val broken=publish(s,"a",head("gate notes",List("an iron gate")),_ => at(0.2))
    assertEquals(ids(search(s,card("mode:semantic copper"))),List(sound,broken))
    val chunk=s.db.transaction { c =>
      val id=Sql.one(c,"SELECT id FROM ch_search_chunks WHERE session_id=?",broken)(_.getObject(1,classOf[UUID])).get
      assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET embedding='[0,0,0]' WHERE id=?",id),1)
      id
    }
    for(expression <- List("mode:semantic copper","mode:semantic project:project copper")) {
      val refused=intercept[DomainError](search(s,card(expression)))
      assertEquals(refused.code,"projection",expression)
      assert(refused.detail.contains(broken.toString) && refused.detail.contains(chunk.toString),refused.detail)
    }
  }}

  // ---- A word's place and the stored piece: the check is of the length (rulings 3, 4 and 5 of the unit) ----

  /** What this statement measures of the stored pieces: it counts a piece whose `text` or `spans` is absent or of
    * another kind, that has not exactly one span, whose offsets are no numbers in order within the bound (a whole
    * start that is not negative, an end after it and within 32 bits), or whose text has another length in bytes than
    * its span. A search that shows such a piece as a word's place refuses it: by the place's check
    * ([[ArchiveSearchWitnesses.places]], today's check of a word witness) or, where the `text` or the `spans` cannot
    * be read, by the read before it. It is not a count of every value that the read refuses: a value that lacks
    * another member that the codec requires (`summary`; a span's `messageId`) is refused `invalid` and is not
    * counted (ruling 5 of the unit). Nor does it compare the text's bytes, which are no part of the check. It raises
    * for no value, and is the statement that is counted on production before a deployment, to the character. A
    * piece's value is a row of `ch_chunks` in both stored forms. */
  private val refusedAsWordPlace=
    """SELECT count(*) FROM ch_chunks ch
      |WHERE (CASE WHEN jsonb_typeof(ch.value->'text') = 'string' AND jsonb_typeof(ch.value->'spans') = 'array' THEN
      |  CASE WHEN jsonb_array_length(ch.value->'spans') = 1
      |        AND jsonb_typeof(ch.value#>'{spans,0,start}') = 'number' AND jsonb_typeof(ch.value#>'{spans,0,end}') = 'number' THEN
      |    (ch.value#>>'{spans,0,start}')::numeric >= 0 AND (ch.value#>>'{spans,0,end}')::numeric <= 2147483647
      |    AND (ch.value#>>'{spans,0,start}')::numeric = trunc((ch.value#>>'{spans,0,start}')::numeric)
      |    AND (ch.value#>>'{spans,0,end}')::numeric > (ch.value#>>'{spans,0,start}')::numeric
      |    AND octet_length(ch.value->>'text') = (ch.value#>>'{spans,0,end}')::numeric - (ch.value#>>'{spans,0,start}')::numeric
      |  END END) IS NOT TRUE""".stripMargin
  test("rulings 3 and 4 of the unit: each of a session's two best pieces that holds the clause's words is shown as a word's place and passes that place's check, today's, which is of the length: exactly one span, and a text of that span's length in bytes. Where one of the two has another length the whole request is refused `projection`; a third piece of the session that is so is not read, and the request is answered; by meaning the piece is a place of its span as stored. The text's bytes are not compared with the source's: a stored text of the span's length and other bytes is answered, and its place is where the item stands in the stored text. A value without its spans or without its text is refused by the read, before the check. The statement that is counted on production measures the stored value: a piece whose `text` or `spans` is absent or of another kind, that has not exactly one span, whose offsets are no numbers in order within the bound, or whose text has another length in bytes than its span; it counts each piece of this case while it is so, and not the text of other bytes. It is not a count of every value that the read refuses") { database { s =>
    // `gate`: three pieces, which hold the word three times, twice and once, the nearer the more often: its two best
    // pieces are the first two, in both modes. `kettle`: one piece, farther than all of them.
    val kettle=publish(s,"a",head("kettle notes",List("a copper kettle")),_ => at(0.3))
    val gate=publish(s,"a",head("gate notes",List("copper copper copper gate","copper copper hinge","a copper latch")),index => at(0.05*(index+1)))
    val view=published(s,gate)
    def stored(ordinal: Int): UUID = s.db.transaction(c => Sql.one(c,"SELECT id FROM ch_search_chunks WHERE session_id=? AND ordinal=?",gate,ordinal)(_.getObject(1,classOf[UUID])).get)
    /** Moves the end of the piece's one span by `bytes`, its text left as it is. */
    def moved(id: UUID,bytes: Int): Unit = s.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_chunks SET value=jsonb_set(value,'{spans,0,end}',to_jsonb((value#>>'{spans,0,end}')::integer+?)) WHERE id=?",bytes,id),1))
    /** `look` while the piece's stored value is `changed`, an SQL expression of the value; the value is put back. */
    def during[A](id: UUID,changed: String,args: Sql.Param*)(look: => A): A = {
      val kept=s.db.transaction(c => Sql.one(c,"SELECT value::text FROM ch_chunks WHERE id=?",id)(_.getString(1)).get)
      s.db.transaction(c => assertEquals(Sql.exec(c,s"UPDATE ch_chunks SET value=$changed WHERE id=?",(args:+(id: Sql.Param))*),1))
      try look finally s.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_chunks SET value=?::jsonb WHERE id=?",kept,id),1))
    }
    def refusable: Long = s.db.transaction(c => Sql.one(c,refusedAsWordPlace)(_.getLong(1)).get)
    val whole=search(s,card("copper"))
    assertEquals((ids(whole),places(whole,gate),refusable),(List(gate,kettle),List(word(view,"m0",0,6,"copper"),word(view,"m1",0,6,"copper")),0L))
    // The third piece of the session is no place of its row: it is not read.
    moved(stored(2),1)
    try assertEquals((refusable,search(s,card("copper"))),(1L,whole)) finally moved(stored(2),-1)
    // The second piece is: a word's place in the default mode, and by meaning a place of its span as stored.
    moved(stored(1),1)
    try {
      assertEquals(refusable,1L)
      val refused=intercept[DomainError](search(s,card("copper")))
      assertEquals((refused.code,refused.detail),("projection","invalid archive word span"))
      assertEquals(places(search(s,card("mode:semantic copper")),gate),List(piece(view,"m0",25,"copper"),piece(view,"m1",20,"copper")))
    } finally moved(stored(1),-1)
    // Ruling 4: the check is of the length, and the text's bytes are not compared with the source's. The second
    // piece's stored text is replaced by another of as many bytes, in which the word stands elsewhere: the request
    // is answered, the statement counts nothing, and the piece's place is where the word stands in the stored text
    // (bytes 6 to 12 of the message, which there holds " coppe").
    val (written,other)=("copper copper hinge","hinge copper copper")
    assertEquals(other.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,written.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
    during(stored(1),"jsonb_set(value,'{text}',to_jsonb(?::text))",other) {
      val answered=search(s,card("copper"))
      assertEquals((refusable,ids(answered),places(answered,gate)),(0L,List(gate,kettle),List(word(view,"m0",0,6,"copper"),word(view,"m1",6,12,"copper"))))
    }
    // Two values that the read refuses before the check and that the statement counts: one without its spans, one
    // without its text. (Not every value that the read refuses is counted: the comment at the statement.)
    for(member <- List("spans","text")) during(stored(1),s"value-'$member'") {
      assertEquals(refusable,1L,member)
      val refused=intercept[DomainError](search(s,card("copper")))
      assertEquals((refused.code,refused.detail),("invalid","invalid payload"),member)
    }
    assertEquals((refusable,search(s,card("copper"))),(0L,whole))
  }}

  // ---- A candidate without a head (OR.R49) ----

  /** Connections on which the statement of the heads returns no row for a candidate: its last condition, the
    * candidates' ids, never holds. The rows of a metadata match stay. */
  private def headless(inner: ponygirls.runtime.JdbcConnectionFactory): ponygirls.runtime.JdbcConnectionFactory = new ponygirls.runtime.JdbcConnectionFactory {
    def open(url: String,properties: java.util.Properties): java.sql.Connection = {
      val connection=inner.open(url,properties)
      java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[java.sql.Connection]),(_,method,raw) => {
        val args=Option(raw).getOrElse(Array.empty[AnyRef])
        val sent=(method.getName,args.toList) match {
          case ("prepareStatement",(sql: String)::Nil) if sql.contains(headsOfCandidates) || sql.contains(headsByKeys) => Array[AnyRef](sql+" AND false")
          case _ => args
        }
        try method.invoke(connection,sent*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
      }).asInstanceOf[java.sql.Connection]
    }
  }
  /** The last condition of the statement of the heads in its two forms: the candidates' ids. */
  private val headsOfCandidates=" OR r.id IN (SELECT x.id FROM unnest(?::uuid[]) x(id))"
  private val headsByKeys="WHERE s.id=ANY(?::uuid[]) AND EXISTS(SELECT 1 FROM ch_users ou"
  test("OR.R49: a candidate session for which the statement of the heads gives no row fails the request `projection`, naming the session, in the default mode and by meaning; a session that only its title selected, which is no candidate, is still answered") { database { s =>
    val titled=s.postgres.ingest("a",head("harbour log",List("never indexed"))).sessionId
    door(s,connections=headless) { d =>
      // No session has a piece yet: the request has no candidate, and the changed statement still gives the title's row.
      val (byTitle,first)=d.sent(searched(d.index,card("harbour")))
      assertEquals((ids(byTitle),first.count(_.endsWith(" AND false"))),(List(titled),1))
    }
    // The session of the piece is another owner's, shared with the reader: its job is that owner's only one to claim.
    s.share("b","a")
    val found=publish(s,"b",head("kettle notes",List("a copper kettle")),_ => east)
    door(s,connections=headless) { d =>
      for(mode <- List("","mode:semantic ")) {
        val (refused,sent)=d.sent(intercept[DomainError](searched(d.index,card(s"${mode}copper"))))
        assertEquals(refused.code,"projection",mode)
        assert(refused.detail.contains(found.toString),refused.detail)
        assertEquals(sent.count(_.endsWith(" AND false")),1,s"${mode}: the statement of the heads was the one changed")
      }
    }
    assertEquals(ids(search(s,card("copper"))),List(found),"the same request on the store's own connections")
  }}

  // ---- Who may be found: a deleted session (ruling 6 of the unit) ----

  test("ruling 6 of the unit (who may be found): a deleted session is not found by a word of its head's metadata: a session whose title alone holds a word is found by it and counted; once it is a tombstone, with its head's row and its publication as they were, its owner's search of the word has no row and a total of zero, a page of another session that the same title word selects does not count it, and by meaning it is no row") { database { s =>
    // `gone`: published, its one piece without the words, the word `quarry` in its title alone. `kept`: a head that
    // is not published, the newer of the two, which shares the title word `harbour` with it. No other piece exists,
    // so nothing is a row of these requests but by `gone`'s piece or by a title.
    val gone=publish(s,"a",head("harbour quarry notes",List("an unrelated passage"),time=Some("2026-01-01T00:00:00Z")),_ => far)
    val kept=s.postgres.ingest("a",head("harbour pier notes",List("never indexed"),time=Some("2026-02-01T00:00:00Z"))).sessionId
    def asked(): (Answer,Answer,Answer) =
      (answer(search(s,card("harbour",limit=1))),answer(search(s,card("quarry"))),answer(search(s,card("mode:semantic quarry"))))
    // While it lives it is found: counted behind the newer session of the shared word, the one row of its own word,
    // and by meaning the row of its piece.
    assertEquals(asked(),(Right((List(kept),2L,true)),Right((List(gone),1L,false)),Right((List(gone),1L,false))))
    s.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",gone),1))
    // What the case rests on: the head's row and the publication are still there, so the tombstone alone hides it.
    assertEquals(s.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision WHERE s.id=? AND s.tombstone AND s.published IS NOT NULL AND cardinality(i.words)>0",gone)(_.getLong(1)).get),1L)
    assertEquals(asked(),(Right((List(kept),1L,false)),Right((Nil,0L,false)),Right((Nil,0L,false))))
  }}

  // ---- The plans of the statement of the heads and of the statement of rows (OR.R30, OR.R47) ----

  private def str(node: io.circe.Json,field: String): String = node.hcursor.get[String](field).getOrElse("")
  private def num(node: io.circe.Json,field: String): Long = node.hcursor.get[Double](field).toOption.fold(0L)(value => math.round(value))
  private def nodes(json: io.circe.Json): List[io.circe.Json] = json.asArray.map(_.toList.flatMap(nodes)).getOrElse(json.asObject.fold(Nil)(node => json::node.values.toList.flatMap(nodes)))
  private def loops(node: io.circe.Json): Long = num(node,"Actual Loops")
  private def returned(node: io.circe.Json): Long = num(node,"Actual Rows")*loops(node)
  private def reads(plan: io.circe.Json,relation: String): List[io.circe.Json] = nodes(plan).filter(node => str(node,"Relation Name")==relation)
  /** Of a scan of the sources: whether the sessions' ids that the statement names are a condition of the scan itself
    * (of its index, or of its filter: on an archive of a few hundred sessions the planner may take either), and the
    * rows it returns. */
  private def named(scan: io.circe.Json): (Boolean,Long) = (List("Index Cond","Recheck Cond","Filter").exists(field => str(scan,field).contains("(id = ANY (")),returned(scan))
  /** The indexes through which a plan reads `relation`, one for each of its scans; none for a scan that is no scan of
    * an index. */
  private def through(plan: io.circe.Json,relation: String): List[Option[String]] = reads(plan,relation).map { scan =>
    str(scan,"Node Type") match {
      case "Index Scan" | "Index Only Scan" => Some(str(scan,"Index Name"))
      case "Bitmap Heap Scan" => nodes(scan).find(node => str(node,"Node Type")=="Bitmap Index Scan").map(str(_,"Index Name"))
      case _ => None
    }
  }
  /** The planner's choice between a scan of a table and its index is of costs, and on an archive of a few hundred
    * sessions a scan of the whole table is the cheaper one for some statements and statistics. A plan under this
    * setting shows the way by keys that the statement's form gives the planner, which is the cheaper one on an
    * archive of a size. */
  private val withoutTableScans=List("SET LOCAL enable_seqscan = off")
  /** The executed plan of a statement as it was sent, in a transaction of a read: planned with its values, or
    * (`generic`) prepared and executed under `plan_cache_mode = force_generic_plan`, the plan that serves every
    * execution of a cached statement (PieceRetrievalTest's `plan`). */
  private def plan(s: PostgresStore,sql: String,args: List[Sql.Param],generic: Boolean,settings: List[String]=Nil): io.circe.Json = IndexedRead.transaction(s.db) { c =>
    settings.foreach(Sql.exec(c,_))
    val text=if(!generic) Sql.one(c,"EXPLAIN (ANALYZE,FORMAT JSON) "+sql,args*)(_.getString(1)).get else {
      val parts=sql.split("\\?",-1)
      assertEquals(parts.size-1,args.size,"one bound value a parameter")
      def constant(value: Sql.Param): String = value match { case text: String => "'"+text.replace("'","''")+"'"; case id: UUID => s"'$id'"; case other => other.toString }
      Sql.exec(c,"PREPARE archive_clause_case AS "+parts.head+parts.tail.zipWithIndex.map((part,index) => s"$$${index+1}$part").mkString)
      try {
        Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
        Sql.one(c,s"EXPLAIN (ANALYZE,FORMAT JSON) EXECUTE archive_clause_case(${args.map(constant).mkString(",")})")(_.getString(1)).get
      } finally Sql.exec(c,"DEALLOCATE archive_clause_case")
    }
    Wire.parse(text)
  }
  /** An archive of a size for the plans: of reader a 12 published sessions of one piece with the word `copper`, each
    * with two generated tags, and 300 heads that are not published, 30 of them with `harbour` in their titles; 20
    * heads of an owner that reader a may not read, with `harbour` in their titles too. The word index's pending
    * list is merged and the tables are analysed. Returns the published sessions. */
  private def sized(s: PostgresStore): List[UUID] = {
    val published=List.tabulate(12)(n => publish(s,"a",head(f"metal notes $n%02d",List(s"copper number $n"),time=Some(f"2026-02-${n+1}%02dT00:00:00Z")),_ => at(0.05*(n+1)),_ => List(s"topic-$n","metal")))
    List.tabulate(300)(n => s.postgres.ingest("a",head(if(n%10==0) s"harbour log $n" else s"plain log $n",List(s"never indexed $n"),time=Some(f"2026-01-${n%28+1}%02dT00:${n%60}%02d:00Z"))))
    List.tabulate(20)(n => s.postgres.ingest("c",head(s"harbour hidden $n",List(s"never indexed $n"))))
    s.db.transaction { c =>
      Sql.exec(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)
      List("ch_sources","ch_revision_info","ch_generations","ch_lineage_tags","ch_generation_tags","ch_search_chunks","ch_search_words").foreach(table => Sql.exec(c,s"ANALYZE $table"))
    }
    published
  }
  private val visibleHeads=312L
  private val tagTables=List("ch_lineage_tags","ch_generation_tags")

  test("OR.R47, the plan of the statement of the heads: one pass a request, which reads the reader's sources once and each head's row of the revisions once, by its key, and tests the candidates' ids by one hashed set; by meaning the statement names the candidates' ids alone and reads no other head's row") { database { s =>
    val published=sized(s)
    door(s) { d =>
      val (found,sent)=d.executed(searched(d.index,card("harbour OR copper")))
      assertEquals(found.page.total,42L,"30 heads by their titles and 12 sessions by their pieces")
      val heads=sent.filter(_.sql.contains(metadataLists))
      assertEquals(heads.size,1)
      assert(sent.indexOf(heads.head)>sent.lastIndexWhere(_.sql.contains(admitted)))
      for(generic <- List(false,true)) {
        val executed=plan(s,heads.head.sql,bound(heads.head),generic); val described=s"generic $generic\n${executed.spaces2}"
        assertEquals(reads(executed,"ch_sources").map(loops),List(1L),s"the sources are read once: $described")
        val rows=reads(executed,"ch_revision_info")
        assertEquals(rows.map(node => (str(node,"Node Type"),str(node,"Index Name"),loops(node),returned(node))),List(("Index Scan","ch_revision_info_pkey",visibleHeads,visibleHeads)),s"each head's row once, by its key: $described")
        assert(nodes(executed).exists(node => str(node,"Filter").contains("hashed SubPlan") && loops(node)>0),s"the candidates' ids are one hashed set: $described")
      }
      // By meaning: the candidates' heads by their keys.
      val (meant,asked)=d.executed(searched(d.index,card("mode:semantic copper")))
      assertEquals(meant.page.total,12L)
      assertEquals(asked.count(_.sql.contains(metadataLists)),0)
      val byKeys=asked.filter(_.sql.contains(headsByKeys))
      assertEquals(byKeys.size,1)
      assert(asked.indexOf(byKeys.head)>asked.lastIndexWhere(_.sql.contains(admitted)))
      for(generic <- List(false,true)) {
        val executed=plan(s,byKeys.head.sql,bound(byKeys.head),generic); val described=s"generic $generic\n${executed.spaces2}"
        assertEquals(reads(executed,"ch_sources").map(named),List((true,published.size.toLong)),s"one scan of the sources, given the candidates' ids, returns theirs alone: $described")
        val keyed=plan(s,byKeys.head.sql,bound(byKeys.head),generic,withoutTableScans); val shown=s"generic $generic\n${keyed.spaces2}"
        assertEquals((through(keyed,"ch_sources"),reads(keyed,"ch_sources").map(named)),(List(Option("ch_sources_pkey")),List((true,published.size.toLong))),s"the candidates' sources by their keys: $shown")
        assertEquals((through(keyed,"ch_revision_info"),reads(keyed,"ch_revision_info").map(returned).sum),(List(Option("ch_revision_info_pkey")),published.size.toLong),s"their heads' rows by their keys, and no other head's: $shown")
      }
    }
  }}

  test("OR.R30, the plan of the statement of a page's rows: one statement a request sends the relation of the list's rows, it names the page's ids, reads as many sources as the page has rows, by their keys, and builds a tag list for each of them and for no other session; on 312 visible sessions") { database { s =>
    sized(s)
    door(s) { d =>
      for(expression <- List("harbour OR copper","mode:semantic copper")) {
        val (found,sent)=d.executed(searched(d.index,card(expression)))
        assertEquals(found.page.rows.size,ArchiveSearchPolicy.maximumPageSize,expression)
        val rows=sent.filter(_.sql.contains(corpus))
        assertEquals(rows.size,1,s"$expression: one statement sends the relation of rows")
        assert(rows.head.sql.contains(rowsOfNamed),rows.head.sql)
        assertEquals(bound(rows.head).last,found.page.rows.map(_.head.id.toString).mkString("{",",","}"),s"$expression: the page's ids")
        val select=rows.head.sql.substring(rows.head.sql.indexOf("WITH "+corpus))
        for(generic <- List(false,true)) {
          val executed=plan(s,select,bound(rows.head),generic); val described=s"$expression, generic $generic\n${executed.spaces2}"
          assertEquals(reads(executed,"ch_sources").map(named),List((true,found.page.rows.size.toLong)),s"one scan of the sources, given the page's ids, returns the page's alone: $described")
          val keyed=plan(s,select,bound(rows.head),generic,withoutTableScans)
          assertEquals((through(keyed,"ch_sources"),reads(keyed,"ch_sources").map(named)),(List(Option("ch_sources_pkey")),List((true,found.page.rows.size.toLong))),s"the page's sources by their keys: $expression, generic $generic\n${keyed.spaces2}")
          val tags=nodes(executed).filter(node => tagTables.contains(str(node,"Relation Name")))
          assert(tags.nonEmpty,described)
          assertEquals(tags.map(loops).sum,found.page.rows.size.toLong,s"a tag list for each row of the page: $described")
        }
      }
    }
  }}

  test("unit SD (the second deployment's line), who may be found under a field whose leg walks the index: where the pieces under a clause's field are more than the exact bound the clause is counted and then walked through the vector index, and its rows are those of the same request ranked exactly through its sessions: the field's sessions and no other, each counted once. A session of the reader's own outside the field is no row and is not counted, although each of its pieces holds the word and lies nearer the query than every piece under the field, and although the same text without the field finds it, by meaning first; under a project, under a user and under a negated project, by meaning and in the default mode") { database { s =>
    // The case's pieces lie on a spiral around the query's vector, evenly over a cap of 1.3 rad, in the order of
    // their places (PieceArchive's arrangement, on which a walk of either stored form returns its window): the
    // piece of a smaller place is the nearer.
    val places=beyondWindow+5+2*SearchPolicy.candidatesPerLeg
    def placed(place: Int): List[Double] = {
      val theta=1.3/math.sqrt(places.toDouble)*math.sqrt(place.toDouble); val turn=place*2.399
      List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
    }
    /** A session of `owner` in `project`, of one message, with `pieces` pieces at the places from `first` on. Each
      * piece holds the word, and each has a text of its own: in a space of the form `text` an owner's pieces of
      * one text share one vector. No metadata value of the head holds the word. */
    def worded(owner: String,title: String,project: String,first: Int,pieces: Int): UUID = {
      val session=s.archive.ingest(owner,head(title,List(s"needle, the one message of the session $title of this case"),project)).sessionId
      val taken=claim(s,owner); assertEquals(taken.sessionId,session)
      s.storePublication(taken,List.tabulate(pieces) { index =>
        val text=s"needle $title $index"
        IndexedChunk(Chunk(UUID.randomUUID(),session,text,passage,Nil,List(Span("m0",0,text.length)),0.0),placed(first+index))
      })
      session
    }
    // Outside every field of the case: the reader's own, in another project, more pieces than a window, the nearest.
    val outside=worded("a","outside","other",1,beyondWindow)
    // Under `project:rare`: a few pieces of the reader's own, and twice a window of an owner whom the reader may
    // read. Under `user:b` the second alone, so that the first is outside that field and nearer than all of it.
    val own=worded("a","own","rare",beyondWindow+1,5)
    s.share("b","a")
    val theirs=worded("b","their","rare",beyondWindow+6,2*SearchPolicy.candidatesPerLeg)
    // The exact bound of the walking door is below the pieces under each field; the product's is above them.
    val walking=SemanticLegBudget.production.copy(exactScanChunks=100)
    door(s,budget=walking) { walked => door(s) { ranked =>
      for(mode <- List("","mode:semantic ")) {
        // Without a field the same text finds the session outside: it is the reader's, and by meaning the first.
        val unfielded=ids(searched(walked.index,card(s"${mode}needle")))
        assert(unfielded.contains(outside) && (mode.isEmpty || unfielded.headOption.contains(outside)),s"`${mode}needle`: the session outside the fields is found, by meaning first: $unfielded")
        for((field,under) <- List("project:rare" -> List(own,theirs),"user:b" -> List(theirs),"NOT project:other" -> List(own,theirs))) {
          val typed=s"$mode$field needle"
          val (found,sent)=walked.sent(searched(walked.index,card(typed)))
          assertEquals(clauseStatements(sent),List("count","index"),s"`$typed`: the count, and then the walk through the vector index, whole in its first pass")
          val (exact,exactly)=ranked.sent(searched(ranked.index,card(typed)))
          assertEquals(clauseStatements(exactly),List("count","sessions"),s"`$typed`, under the product's budget: the count, and then the exact ranking")
          assertEquals((ids(found).toSet,found.page.total),(under.toSet,under.size.toLong),s"`$typed`: the sessions under the field and no other, each counted once")
          assertEquals((ids(found).toSet,found.page.total),(ids(exact).toSet,exact.page.total),s"`$typed`: the walk's rows and total are the exact ranking's")
          // By meaning a session's score is its nearest piece's, which a full window of either way holds: one order.
          if(mode.nonEmpty) assertEquals(ids(found),ids(exact),s"`$typed`: the walk's rows in the exact ranking's order")
          assert(!ids(found).contains(outside),s"`$typed`: the session outside the field is no row")
        }
      }
    }}
  }}

  test("unit SD (the second deployment's line), who may be found under a user where the word leg of a walked clause does not take its bounded read: with the bound 3 of a clause's word leg and four lists of the archive that hold the word, a clause under a user that is counted and then walked through the vector index finds that user's session alone, counted once, which is the row and the total of the same request ranked exactly through its sessions. A session of the reader's own is no row and is not counted, although its piece holds the word and lies nearer the query than every piece of the user's, and although the same text without the field finds it; nor is the session of an owner whom the reader may not read, whose two pieces hold the word and lie nearer too; the walk is whole in its first pass; in the default mode") { database { s =>
    // The case's pieces lie on a spiral around the query's vector, as those of the case above: the piece of a
    // smaller place is the nearer.
    val places=3+beyondWindow
    def placed(place: Int): List[Double] = {
      val theta=1.3/math.sqrt(places.toDouble)*math.sqrt(place.toDouble); val turn=place*2.399
      List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
    }
    /** A session of `owner`, of one message, with a piece for each of `texts` at the places from `first` on. No
      * metadata value of the head holds the word. */
    def planted(owner: String,title: String,first: Int,texts: List[String]): UUID = {
      val session=s.archive.ingest(owner,head(title,List(s"needle, the one message of the session $title of this case"))).sessionId
      val taken=claim(s,owner); assertEquals(taken.sessionId,session)
      s.storePublication(taken,texts.zipWithIndex.map((text,index) => IndexedChunk(Chunk(UUID.randomUUID(),session,text,passage,Nil,List(Span("m0",0,text.length)),0.0),placed(first+index))))
      session
    }
    // The reader's own session: one piece, which holds the word, the nearest of all. The session of an owner whom
    // the reader may not read: two pieces that hold the word, the next nearest. The user's session, which the
    // reader may read: more pieces than a window, each with a text of its own, of which the first holds the word.
    val own=planted("a","own",1,List("needle own 0"))
    val hidden=planted("c","hidden",2,List("needle hidden 0","needle hidden 1"))
    s.share("b","a")
    val theirs=planted("b","their",4,List.tabulate(beyondWindow)(index => if(index==0) "needle their 0" else s"kettle their $index"))
    // The bound of the word leg is 3. Four lists of the archive hold the word, so the leg's bounded read, which
    // reads the lists of every session, whoever may read it, finds more than the bound, and the leg reads the
    // pieces of the clause's admitted sessions that hold the word: one. Of the sessions that the reader may read
    // two pieces hold it, within the bound: a leg that read those would give the reader's own piece as a candidate.
    assertEquals(s.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_search_words WHERE words @@ to_tsquery('english','needle')")(_.getLong(1))),Some(4L),"the state: the lists of the archive that hold the word")
    // The exact bound of the walking door is below the user's pieces; the product's is above them.
    val walking=SemanticLegBudget.production.copy(exactScanChunks=100)
    door(s,bounded(3),walking) { walked => door(s,bounded(3)) { ranked =>
      val typed="user:b needle"
      val (found,sent)=walked.sent(searched(walked.index,card(typed)))
      val (exact,exactly)=ranked.sent(searched(ranked.index,card(typed)))
      // The answers, before anything of the statements.
      assertEquals((ids(found).toSet,found.page.total),(Set(theirs),1L),s"`$typed`: the user's session and no other, counted once; not the reader's own, $own, nor the one that the reader may not read, $hidden")
      assertEquals((ids(found).toSet,found.page.total),(ids(exact).toSet,exact.page.total),s"`$typed`: the walk's rows and total are the exact ranking's")
      // Without the field the same text finds the reader's own session too, and not the one that the reader may not read.
      val unfielded=searched(walked.index,card("needle"))
      assertEquals((ids(unfielded).toSet,unfielded.page.total),(Set(own,theirs),2L),"`needle`: the sessions that the reader may read and that hold the word")
      assertEquals((clauseStatements(sent),clauseStatements(exactly)),(List("count","index"),List("count","sessions")),s"`$typed`: the count and the walk, whole in its first pass; under the product's budget the count and the exact ranking")
    }}
  }}

  // ---- Unit WW (the web's wide field): under a field a walk tests each row by the clause's select for one session ----

  test("unit WW (the web's wide field), WW.R4, WW.R5, WW.R7, WW.R12 and WW.R14, a walk under a field of each kind: where the pieces under a clause's field are more than the exact bound the clause is counted and then walked through the vector index, and its rows, its total and by meaning its order are those of the same request ranked exactly through its sessions, the sessions that the field admits and no other; under a field of each kind that reads a session's source, its head's row or its head's job, under a negated field, under fields joined by AND and by OR, and under the kind that is given no select, `tag:`, alone, negated and joined with another field. A field is of the head: a session of the reader's own that is published at its first revision, with a later head that is not published and differs from that revision in its project, its branch, its producer, its model and its last timestamp, and whose job waits where the published revision's is complete, and whose pieces lie nearer the query than every other, is a row under the head's values and none under the published revision's. The answers are compared before anything of the statements; then: under a field without `tag:` the clause's admission has the select for one session, each walk tests a row by it and by meaning holds no relation of the admitted sessions, and under `tag:` the admission has none and each walk holds the relation; the lock statement goes before the count and the count before the walk; no statement of either request names a column `superseded`; by meaning and in the default mode") { database { s =>
    // The case's pieces lie on a spiral around the query's vector, as those of the case above: the piece of a
    // smaller place is the nearer.
    val places=beyondWindow+10+2*SearchPolicy.candidatesPerLeg
    def placed(place: Double): List[Double] = {
      val theta=1.3/math.sqrt(places.toDouble)*math.sqrt(place); val turn=place*2.399
      List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
    }
    val (later,between)=("2026-06-01T00:00:00Z","2026-03-01T00:00:00Z")
    def message(title: String): List[String] = List(s"needle, the one message of the session $title of this case")
    /** `request` with the values of the case's fields that a head's metadata holds: beside the project `rare` and a
      * last timestamp after `between`, which its maker gives it. */
    def within(request: IngestRequest): IngestRequest = request.copy(metadata=request.metadata.copy(gitBranch=Some("wide"),producer="wwproducer",model=Some("wwmodel")))
    /** The head of a session inside every field of the case: those values, and a source of another format, of a
      * subagent, found under a recorded profile. */
    def inside(title: String): IngestRequest = {
      val base=within(head(title,message(title),"rare",Some(later)))
      base.copy(source=base.source.copy(discoveryRootId="yolo:wwprofile",format=SourceFormat.Claude,subagentId=Some("wwsub")))
    }
    /** The publication of `request` of `owner`, whose one job is claimed: `pieces` pieces at the places `at`, each
      * holding the word, with a text of its own and the generated tags `tags`. */
    def storedAt(owner: String,request: IngestRequest,title: String,tags: List[String],pieces: Int,at: Int => Double): UUID = {
      val session=s.archive.ingest(owner,request).sessionId
      val taken=claim(s,owner); assertEquals(taken.sessionId,session)
      s.storePublication(taken,List.tabulate(pieces) { index =>
        val text=s"needle $title $index"
        IndexedChunk(Chunk(UUID.randomUUID(),session,text,passage,tags,List(Span("m0",0,text.length)),0.0),placed(at(index)))
      })
      session
    }
    // Outside the fields: the reader's own, with what a head has unless a case gives it more (the project `other`,
    // the branch `main`, the producer `pi`, no model, the format `pi`, a main session, the earlier time), more
    // pieces than a window. Inside them: a few pieces of the reader's own and twice a window of an owner whom the
    // reader may read.
    val outer=head("outside",message("outside"),"other")
    val outside=storedAt("a",outer,"outside",List("wwother"),beyondWindow,index => 1.0+index)
    val own=storedAt("a",inside("own"),"own",List("wwtag"),5,index => beyondWindow+1.0+index)
    s.share("b","a")
    val theirs=storedAt("b",inside("their"),"their",List("wwtag"),2*SearchPolicy.candidatesPerLeg,index => beyondWindow+6.0+index)
    // The session whose head is ahead of its publication: published at its first revision with the values of
    // `outside`, five pieces nearer the query than every other piece of the case, no tag; its head, a second
    // revision with the values of a head inside the fields, is not published, and its job waits. The session
    // outside gets a second revision too, with the values of its first, so that its head's job waits as well: a
    // field of the job's state then admits the two sessions inside the fields or the two whose heads wait, and
    // either pair has pieces in the walk's window. Both are made last, so that no later claim of their owner meets
    // those jobs.
    val first=head("ahead",message("ahead"),"other")
    val ahead=storedAt("a",first,"ahead",Nil,5,index => 0.5+index)
    assertEquals(s.archive.ingest("a",within(head("ahead later",message("ahead later"),"rare",Some(later))).copy(source=first.source,expectedRevision=1)).sessionId,ahead)
    assertEquals(s.archive.ingest("a",head("outside later",message("outside later"),"other").copy(source=outer.source,expectedRevision=1)).sessionId,outside)
    assertEquals(s.db.transaction(c => Sql.one(c,"""SELECT s.revision,g.revision,h.metadata->>'project',p.metadata->>'project',(SELECT j.state FROM ch_jobs j WHERE j.session_id=s.id AND j.revision=s.revision)
      FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info h ON h.session_id=s.id AND h.revision=s.revision JOIN ch_revision_info p ON p.session_id=s.id AND p.revision=g.revision WHERE s.id=?""",ahead)(r => (r.getInt(1),r.getInt(2),r.getString(3),r.getString(4),r.getString(5)))),
      Some((2,1,"rare","other","Queued")),"the state: the head is the second revision, of the project rare, and its job waits; the publication is of the first, of the project other")
    // The fields that are given the select, each with the sessions that it admits; and those that are not.
    val fielded=List("project:rare" -> List(own,theirs,ahead),"project:other" -> List(outside),"branch:wide" -> List(own,theirs,ahead),"branch:main" -> List(outside),"producer:wwproducer" -> List(own,theirs,ahead),"producer:pi" -> List(outside),
      "model:wwmodel" -> List(own,theirs,ahead),s"after:$between" -> List(own,theirs,ahead),s"before:$between" -> List(outside),"status:complete" -> List(own,theirs),"status:queued" -> List(outside,ahead),
      "format:claude" -> List(own,theirs),"agent:subagent" -> List(own,theirs),"yolo-profile:wwprofile" -> List(own,theirs),"user:b" -> List(theirs),
      "NOT project:other" -> List(own,theirs,ahead),"NOT model:wwmodel" -> List(outside),"(project:rare OR user:b)" -> List(own,theirs,ahead),"project:rare user:b" -> List(theirs))
    val tagged=List("tag:wwtag" -> List(own,theirs),"NOT tag:wwother" -> List(own,theirs,ahead),"project:rare tag:wwtag" -> List(own,theirs),"(user:b OR tag:wwtag)" -> List(own,theirs))
    // The exact bound of the walking door is below the pieces under each field; the product's is above them.
    val walking=SemanticLegBudget.production.copy(exactScanChunks=100)
    door(s,budget=walking) { walked => door(s) { ranked =>
      /** How a walk tests a row by the select for one session of the admission of the one clause of `typed`, as
        * the retrieval builds the test from the select; none where the admission has no select. */
      def tested(typed: String): Option[String] = {
        val q=card(typed)
        ArchiveClauses.route(q,ArchiveExpression.parse(q.expression)) match {
          case ClauseRoute.Clauses(List(one)) => walked.index.admitted("a",one.filter).session.map(select => s"(${select("ch.session_id").sql} AND ")
          case other => fail(s"`$typed`: not one clause: $other")
        }
      }
      for(mode <- List("","mode:semantic ")) {
        // Without a field the same text finds the session ahead and the session outside: by meaning the first two.
        val unfielded=ids(searched(walked.index,card(s"${mode}needle")))
        assert(Set(ahead,outside).subsetOf(unfielded.toSet) && (mode.isEmpty || unfielded.take(2)==List(ahead,outside)),s"`${mode}needle`: the session ahead and the session outside are found, by meaning first: $unfielded")
        for(((field,under),selected) <- tagged.map(_ -> false)++fielded.map(_ -> true)) {
          val typed=s"$mode$field needle"
          val (found,sent)=walked.sent(searched(walked.index,card(typed)))
          val (exact,exactly)=ranked.sent(searched(ranked.index,card(typed)))
          // The answers, before anything of the statements.
          assertEquals((ids(found).toSet,found.page.total),(under.toSet,under.size.toLong),s"`$typed`: the sessions under the field and no other, each counted once")
          assertEquals((ids(found).toSet,found.page.total),(ids(exact).toSet,exact.page.total),s"`$typed`: the walk's rows and total are the exact ranking's")
          if(mode.nonEmpty) assertEquals(ids(found),ids(exact),s"`$typed`: by meaning, the walk's rows in the exact ranking's order")
          assertEquals((sent++exactly).filter(_.contains("superseded")),Nil,s"`$typed`: a statement of the request names a column superseded")
          // How the request is sent: a walk, which tests a row by the select or asks the relation; the sequence.
          val walks=sent.filter(throughIndex)
          assert(walks.nonEmpty && !exactly.exists(throughIndex),s"`$typed`: the walking door sends a statement that is ordered through the vector index, and the product's door none")
          val select=tested(typed)
          assertEquals((select.isDefined,walks.forall(sql => select.exists(sql.contains)),walks.forall(_.contains(admitted))),(selected,selected,!selected || mode.isEmpty),
            s"`$typed`: whether the clause's admission has the select for one session; whether each walk tests a row by it; whether each walk holds the relation of the admitted sessions")
          val (lock,count,walk)=(sent.indexWhere(_.startsWith("LOCK TABLE ")),sent.indexWhere(_.contains(counted)),sent.indexWhere(throughIndex))
          assert(0<=lock && lock<count && count<walk,s"`$typed`: the lock statement, then the count, then the walk: at $lock, $count and $walk of the request's statements")
          assertEquals((clauseStatements(sent),clauseStatements(exactly)),(List("count","index"),List("count","sessions")),s"`$typed`: the count and the walk, whole in its first pass; under the product's budget the count and the exact ranking")
        }
      }
    }}
  }}

  test("unit WW (the web's wide field), a walk under a project that is typed in another letter case than a session's head has it: of two sessions of the reader's own whose heads have one project in two letter cases, one of more pieces than a window and one of five pieces that lie nearer the query than every piece of the first, a clause under that project that is counted and then walked through the vector index finds both, each counted once, which are the rows and the total of the same request ranked exactly through its sessions; by meaning in that ranking's order, the session of the nearest pieces first; with the project typed as the larger session's head has it, as the smaller one's has it and as neither has it; each walk is whole in its first pass; by meaning and in the default mode") { database { s =>
    // The case's pieces lie on a spiral around the query's vector, as those of the cases above: the piece of a
    // smaller place is the nearer.
    val places=5+beyondWindow
    def placed(place: Int): List[Double] = {
      val theta=1.3/math.sqrt(places.toDouble)*math.sqrt(place.toDouble); val turn=place*2.399
      List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
    }
    /** A session of reader a whose head has the project as `project` writes it, of one message, with `pieces`
      * pieces at the places from `first` on. Each piece holds the word and has a text of its own. */
    def worded(title: String,project: String,first: Int,pieces: Int): UUID = {
      val session=s.archive.ingest("a",head(title,List(s"needle, the one message of the session $title of this case"),project)).sessionId
      val taken=claim(s,"a"); assertEquals(taken.sessionId,session)
      s.storePublication(taken,List.tabulate(pieces) { index =>
        val text=s"needle $title $index"
        IndexedChunk(Chunk(UUID.randomUUID(),session,text,passage,Nil,List(Span("m0",0,text.length)),0.0),placed(first+index))
      })
      session
    }
    // The smaller session's five pieces are the nearest of all, and the larger session has more pieces than a
    // window. The first typing is the one that tells by its rows: a walk that passed the pieces of a session whose
    // project is written as it is typed, and no other, would come back full of the larger session's pieces, and
    // nothing completes a full walk. Under the other two typings such a walk would come back short and be
    // completed by the exact ranking: the same rows, after a second pass, which the last comparison tells.
    val (small,large)=(worded("small","Rare",1,5),worded("large","rare",6,beyondWindow))
    // The exact bound of the walking door is below the pieces under the project; the product's is above them.
    val walking=SemanticLegBudget.production.copy(exactScanChunks=100)
    door(s,budget=walking) { walked => door(s) { ranked =>
      for(mode <- List("","mode:semantic "); project <- List("rare","Rare","RARE")) {
        val typed=s"${mode}project:$project needle"
        val (found,sent)=walked.sent(searched(walked.index,card(typed)))
        val (exact,exactly)=ranked.sent(searched(ranked.index,card(typed)))
        // The answers, before anything of the statements.
        assertEquals((ids(found).toSet,found.page.total),(Set(small,large),2L),s"`$typed`: both sessions of the project, each counted once")
        assertEquals((ids(found).toSet,found.page.total),(ids(exact).toSet,exact.page.total),s"`$typed`: the walk's rows and total are the exact ranking's")
        if(mode.nonEmpty) assertEquals((ids(found),ids(exact)),(List(small,large),List(small,large)),s"`$typed`: by meaning, the session of the nearest pieces first, by the walk and by the exact ranking")
        assertEquals((clauseStatements(sent),clauseStatements(exactly)),(List("count","index"),List("count","sessions")),s"`$typed`: the count and the walk, whole in its first pass; under the product's budget the count and the exact ranking")
      }
    }}
  }}

  test("unit WW (the web's wide field), WW.R13, one snapshot for a walk under a field: a publication and a tombstone that are committed after the count of a clause under a field and before its walk change nothing of the answer: the session that is published meanwhile, whose piece is the nearest of all and holds the word, is no row, and the session that is a tombstone meanwhile stays the row that it was; the next search has the first and not the second; by meaning and in the default mode") { database { s =>
    // Under the field: more pieces than the walking door's exact bound, each with a text of its own.
    publish(s,"a",head("kept",List.tabulate(150)(index => s"needle kept passage $index"),project="rare"),index => at(0.3+0.001*index))
    val walking=SemanticLegBudget.production.copy(exactScanChunks=100)
    for((mode,turn) <- List("","mode:semantic ").zipWithIndex) {
      val q=card(s"${mode}project:rare needle")
      val doomed=publish(s,"a",head(s"doomed $turn",List(s"needle doomed $turn"),project="rare"),_ => at(0.01+0.001*turn))
      val (steady,sent)=door(s,budget=walking)(d => d.sent(searched(d.index,q)))
      assertEquals((ids(steady).contains(doomed),clauseStatements(sent)),(true,List("count","index")),s"${mode}the steady answer: the session is a row, by the count and the walk")
      var late=Option.empty[UUID]
      val acting=new ActingOnce(_.contains(counted),() => {
        late=Some(publish(s,"a",head(s"late $turn",List(s"needle needle needle late $turn"),project="rare"),_ => at(0.001+0.0001*turn)))
        s.db.transaction(c => Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",doomed))
        ()
      })
      val result=door(s,budget=walking,connections=_ => acting)(d => searched(d.index,q))
      assertEquals((acting.acted.get()>=1,late.isDefined),(true,true),s"${mode}the count was sent, and the publication and the tombstone were made after it")
      assertEquals(result,steady,s"${mode}the answer of the snapshot")
      val next=ids(door(s,budget=walking)(d => searched(d.index,q)))
      assertEquals((next.contains(doomed),late.exists(next.contains)),(false,true),s"${mode}the next search: $next")
    }
  }}

  test("unit WW (the web's wide field), WW.R15, the values of a walk under fields: no typed value of a field, of the clause's item or of an excluded word stands in the text of a statement of a request whose clause is walked under fields, and in the walk's own statement each field's value is the value of a parameter once for each place that tests a session by it: the select of the walk's test by meaning; in the default mode that, the select of the bounded read's test and the clause's relation; by meaning and in the default mode") { database { s =>
    val (project,branch,producer)=("projectq7w3z","branchh4k9d","producerm2x8c")
    val request={ val base=head("tokens",List.tabulate(150)(index => s"needle thread token5y2b passage $index"),project=project); base.copy(metadata=base.metadata.copy(gitBranch=Some(branch),producer=producer)) }
    val session=publish(s,"a",request,index => at(0.001*index))
    val other=publish(s,"a",head("others",List("needle thread plain")),_ => at(0.2))
    val tokens=List("token5y2b","vetoq4r7",project,branch,producer,session.toString,other.toString)
    door(s,budget=SemanticLegBudget.production.copy(exactScanChunks=100)) { d =>
      for(mode <- List("","mode:semantic ")) {
        val expression=s"${mode}project:$project branch:$branch producer:$producer needle token5y2b NOT vetoq4r7"
        val (found,sent)=d.executed(searched(d.index,card(expression)))
        assertEquals(ids(found),List(session),expression)
        for(statement <- sent; token <- tokens) assert(!statement.sql.toLowerCase.contains(token),s"$expression: the typed value $token stands in a statement's text:\n${statement.sql}")
        val walks=sent.filter(statement => throughIndex(statement.sql))
        assert(walks.nonEmpty,s"$expression: the clause is walked")
        for(walk <- walks; token <- List(project,branch,producer))
          assertEquals(walk.bound.count(_.value.toLowerCase.contains(token)),if(mode.isEmpty) 3 else 1,s"$expression: the places of the walk's statement that have the field's value $token as a parameter's value")
        val values=sent.flatMap(_.bound.map(_.value.toLowerCase))
        for(token <- List("vetoq4r7",session.toString,project,branch,producer)++(if(mode.isEmpty) List("token5y2b") else Nil)) assert(values.exists(_.contains(token)),s"$expression: $token is the value of no parameter")
      }
    }
  }}
}
class ArchiveClauseSearchTest extends ArchiveClauseSearchCases(SpaceForm.Text)
class ArchiveClauseSearchPieceTest extends ArchiveClauseSearchCases(SpaceForm.Piece)
