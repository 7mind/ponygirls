package chronicle

import chronicle.api.*
import io.circe.Json
import java.util.UUID
import ponygirls.retrieval.{CandidatePolicy,CandidateSql,RetrievalMode}
import scala.concurrent.duration.*
import scala.util.Try

/** Connections that keep the text of every statement prepared on them, in the order of the calls. */
private[chronicle] final class RecordedStatements extends ponygirls.runtime.JdbcConnectionFactory {
  private val texts=new java.util.concurrent.ConcurrentLinkedQueue[String]()
  def open(url: String,properties: java.util.Properties): java.sql.Connection = {
    val c=java.sql.DriverManager.getConnection(url,properties)
    java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[java.sql.Connection]),new java.lang.reflect.InvocationHandler {
      def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
        val args=Option(raw).getOrElse(Array.empty[AnyRef])
        if(method.getName=="prepareStatement") args.headOption.foreach { case sql: String => texts.add(sql); case _ => () }
        try method.invoke(c,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
      }
    }).asInstanceOf[java.sql.Connection]
  }
  /** The statements prepared since the last call. */
  def taken(): List[String] = Iterator.continually(texts.poll()).takeWhile(_!=null).toList
}

/** [[PostgresSearch]] with the product's numbers and with a case's ([[LexicalRanking]]), on a pool of the configured
  * database that records what a search sends. For the suites that hold the statement for many matches to today's
  * statement over their own fixtures: this one, GenerationLineageTest and IndexedSearchTest. */
private[chronicle] final class RankedSearches(config: Config) extends AutoCloseable {
  private val recorded=new RecordedStatements
  private val db=Database.withFactory(config,IndexProfileCatalog.current(config),recorded)
  private val archive=new PostgresArchive(db,config)
  def index(ranking: LexicalRanking,budget: SemanticLegBudget=SemanticLegBudget.production): PostgresSearch = new PostgresSearch(db,archive,config,budget,ranking)
  /** As the service is wired: on an archive of a test every text with an indexable part runs today's statement. */
  val product: PostgresSearch = index(LexicalRanking.production)
  /** Every search with a text runs the statement for many matches, which ranks every piece of any fixture; were its
    * count of the matching pieces not to decide, a session would be ranked by its first matching piece alone. */
  val always: PostgresSearch = index(LexicalRanking(Int.MaxValue,1,-1))
  /** `search`'s answer and what it sent of statements that read the word lists: the count that chooses the statement,
    * then the page statement of each pass. */
  def sent[A](search: => A): (A,List[String]) = { recorded.taken(); val result=search; (result,recorded.taken().filter(_.contains("ch_search_words"))) }
  /** What a page statement answers, run as a search runs it: the total, and the hits as (session, piece, score). */
  def answered(statement: SearchStatement): (Int,List[(UUID,UUID,Double)]) = db.transaction { c =>
    SemanticLeg.configure(c,SemanticLegBudget.production)
    val rows=Sql.rows(c,statement.sql,statement.args*)(r => (r.getInt("total"),Option(r.getObject("session_id",classOf[UUID])).map(session => (session,r.getObject("id",classOf[UUID]),r.getDouble("score")))))
    (rows.head._1,rows.flatMap(_._2))
  }
  def shown(result: SearchResult): (Int,List[(UUID,UUID,Double)]) = (result.total,result.hits.map(hit => (hit.session.id,hit.chunks.head.id,hit.score)))
  /** A search's answer or its refusal. */
  private def outcome(search: => SearchResult): Either[(String,String),SearchResult] = Try(search).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other }
  /** Holds the statement for many matches to today's for one search: [[always]] answers hit for hit what [[product]]
    * answers (sessions, pieces, scores, order, total, count scope and ranking limit, or the same refusal), the one by
    * the statement for many matches and the other by today's. Returns the answer. `unindexable`: a text that the
    * product too answers by the statement for many matches ([[PostgresSearch.unindexable]]); today's answer is then
    * that of today's page statement, run here (lexical mode without a scope). */
  def same(reader: String,q: SearchQuery,scope: SessionScope=SessionScope.none,vector: Option[List[Double]]=None,unindexable: Boolean=false): Either[(String,String),SearchResult] = {
    val clue=s"reader $reader, $q, $scope"
    val (many,manySent)=sent(outcome(always.search(reader,q,scope,vector,ReadBudget.unrestricted)))
    val ranksText=q.query.nonEmpty && q.mode!=SearchMode.Semantic
    if(unindexable) {
      Check(q.mode==SearchMode.Lexical && scope.isEmpty,"test","today's page statement is run here for a lexical search without a scope")
      munit.Assertions.assertEquals(many.map(shown),Right(answered(product.pageStatement(product.statement(reader,q,None),q))),clue)
    } else {
      val (today,todaySent)=sent(outcome(product.search(reader,q,scope,vector,ReadBudget.unrestricted)))
      munit.Assertions.assertEquals(many,today,clue)
      // A search that is refused before its statements sends none.
      if(ranksText && today.isRight) munit.Assertions.assert(todaySent.nonEmpty && !todaySent.exists(_.contains(RankedSearches.manyMatches)),s"$clue: today's statement was not the one sent\n${todaySent.mkString("\n")}")
    }
    if(ranksText && many.isRight) munit.Assertions.assert(manySent.exists(_.contains(RankedSearches.manyMatches)),s"$clue: the statement for many matches was not sent\n${manySent.mkString("\n")}")
    many
  }
  def close(): Unit = db.close()
}
private[chronicle] object RankedSearches {
  /** What only the statement for many matches holds. */
  val manyMatches = "matched AS MATERIALIZED"
  /** The nodes of an executed plan (EXPLAIN with FORMAT JSON), the root first. */
  def nodes(plan: String): List[Json] = {
    def below(node: Json): List[Json] = node :: node.hcursor.downField("Plans").values.toList.flatten.flatMap(below)
    below(Wire.parse(plan).asArray.get.head.hcursor.downField("Plan").focus.get)
  }
  /** The rows a node returned over all its executions. */
  def returned(node: Json): Long = math.round(node.hcursor.get[Double]("Actual Rows").toOption.get*node.hcursor.get[Double]("Actual Loops").toOption.get)
}

/** [[PostgresSearch]] for a text that matches more pieces than it ranks ([[LexicalRanking]], owner decision Q83), with
  * small numbers given to the adapter as SemanticLegBudgetTest gives a small budget; the product's numbers are
  * TimingDefaultsTest's. PostgreSQL only: the rule is this store's (scores are a store's own, owner decision Q254).
  * The cases are named as SearchRulesPostgresTest names the cases of the lexical statements and arrange their stores
  * through the same ports; the plans are read as GenerationLineageTest reads them. */
final class SearchManyMatchesTest extends munit.FunSuite {
  override val munitTimeout=3.minutes
  private def database(run: (PostgresStore,RankedSearches) => Unit): Unit = PostgresAdapter.database(Fixtures.config()) { store =>
    val searches=new RankedSearches(store.config)
    try run(store,searches) finally searches.close()
  }
  private val plain=Metadata("synthetic",None,None,None,None,None,"pi",None,None,None,Nil)
  private val unfiltered=SearchFilter(None,None,None,None,Nil)
  private val east=ProblemPublicationFixtures.vector
  private def request(namespace: String,metadata: Metadata): IngestRequest = {
    val messages=List(Message("m0",None,"user","synthetic",None,0))
    val raw="{\"id\":\"m0\"}\n"
    val base=Fixtures.snapshot()
    base.copy(source=base.source.copy(collectorNamespace=namespace),digest=Wire.hash(raw),metadata=metadata,messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)))
  }
  /** A published session of `owner` (a source of its own, `namespace`) with a piece for each text, in their order,
    * each with the generated `tags` and the vector `vector` gives its place. */
  private def session(store: PostgresStore,owner: String,namespace: String,texts: List[String],metadata: Metadata=plain,tags: List[String]=Nil,vector: Int => List[Double]=_ => east,piece: Int => UUID=_ => UUID.randomUUID()): UUID = {
    val id=store.archive.ingest(owner,request(namespace,metadata)).sessionId
    val claim=store.archive.claim(Set(store.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(claim.sessionId,id)
    store.storePublication(claim,texts.zipWithIndex.map((text,place) => IndexedChunk(Chunk(piece(place),id,text,"synthetic",tags,Nil,0.0),vector(place))))
    id
  }
  private def lexical(text: String,filter: SearchFilter=unfiltered): SearchQuery = SearchQuery(text,SearchMode.Lexical,filter,100,0)
  private def hybrid(text: String,filter: SearchFilter=unfiltered): SearchQuery = SearchQuery(text,SearchMode.Hybrid,filter,100,0)
  /** The text of the piece that represents each session of an answer. */
  private def pieces(result: SearchResult): Map[UUID,String] = result.hits.map(hit => hit.session.id -> hit.chunks.head.text).toMap
  /** The score today's statement gives a piece for a typed text: the cover density of the rewritten text in the piece's list. */
  private def scored(store: PostgresStore,piece: UUID,text: String): Double =
    store.db.transaction(c => Sql.one(c,"SELECT ts_rank_cd(words,websearch_to_tsquery('english',?)) FROM ch_search_words WHERE id=?",WordRule.websearch(text),piece)(_.getDouble(1))).get
  private def lists(store: PostgresStore,condition: String,args: Sql.Param*): Int = store.db.transaction(c => Sql.one(c,s"SELECT count(*) FROM ch_search_words WHERE $condition",args*)(_.getInt(1))).get
  private def explained(store: PostgresStore,options: String,statement: SearchStatement,settings: String*): String = store.db.transaction { c =>
    SemanticLeg.configure(c,SemanticLegBudget.production)
    settings.foreach(Sql.exec(c,_))
    Sql.one(c,s"EXPLAIN ($options,FORMAT JSON) "+statement.sql,statement.args*)(_.getString(1)).get
  }

  private val word="manyword"
  /** A piece that holds the word `count` times: the more often, the higher today's score. */
  private def holding(count: Int,place: String): String = (List.fill(count)(word):+place).mkString(" ")
  /** Reader `a`'s sessions with the word: `late` and `inner` hold it most often in a piece after their first two
    * matching pieces (`inner`'s first two pieces do not match at all), `tied` equally often in its first two, `early`
    * has two matching pieces. 12 matching pieces in four sessions; `without` has none. */
  private final case class Sessions(late: UUID,early: UUID,inner: UUID,tied: UUID,without: UUID) {
    val matching=12
    val today=Map(late -> holding(3,"third"),early -> holding(2,"second"),inner -> holding(3,"fifth"),tied -> holding(3,"gamma"))
    /** By the first two matching pieces of each session. */
    val byTwo=Map(late -> holding(2,"second"),early -> holding(2,"second"),inner -> holding(2,"fourth"),tied -> holding(2,"alpha"))
  }
  private def sessions(store: PostgresStore): Sessions = Sessions(
    session(store,"a","many-late",List(holding(1,"first"),holding(2,"second"),holding(3,"third"),holding(1,"fourth"),"nothing here")),
    session(store,"a","many-early",List(holding(1,"first"),holding(2,"second"))),
    session(store,"a","many-inner",List("nothing first","nothing second",holding(1,"third"),holding(2,"fourth"),holding(3,"fifth"))),
    session(store,"a","many-tied",List(holding(2,"alpha"),holding(2,"beta"),holding(3,"gamma"))),
    session(store,"a","many-without",List("nothing at all")))

  test("specified: a search whose text matches more pieces than it ranks scores a session by its first matching pieces") { database { (store,searches) =>
    val s=sessions(store)
    val q=lexical(word)
    val today=searches.product.search("a",q,None)
    assertEquals(pieces(today),s.today)
    // 12 matching pieces, 6 ranked whole, 2 a session above that.
    val (ranked,sent)=searches.sent(searches.index(LexicalRanking(6,2,6)).search("a",q,None))
    assertEquals(pieces(ranked),s.byTwo)
    // Today's best piece of the three sessions is another piece, of a higher score; a session of two matching pieces is the hit it is today.
    assertEquals(s.byTwo.keySet.filter(session => s.byTwo(session)!=s.today(session)),Set(s.late,s.inner,s.tied))
    List(s.late,s.inner,s.tied).foreach(session => assert(ranked.hits.find(_.session.id==session).get.score<today.hits.find(_.session.id==session).get.score,session.toString))
    assertEquals(ranked.hits.find(_.session.id==s.early),today.hits.find(_.session.id==s.early))
    // The same score as today, of the piece: and the same order of the hits.
    ranked.hits.foreach(hit => assertEquals((hit.score,hit.chunks.head.score),(scored(store,hit.chunks.head.id,word),hit.score),hit.chunks.head.text))
    assertEquals(ranked.hits,ranked.hits.sorted(using SearchPolicy.hitOrder))
    // Every session with a matching piece is found and counted, exactly.
    assertEquals((ranked.total,ranked.countScope,ranked.rankingLimit),(4,SearchCountScope.ExactMatches,None))
    assertEquals((ranked.total,ranked.countScope,ranked.rankingLimit),(today.total,today.countScope,today.rankingLimit))
    val page=searches.index(LexicalRanking(6,2,6)).search("a",q.copy(limit=2,offset=1),None)
    assertEquals((page.hits,page.total),(ranked.hits.slice(1,3),4))
    assert(sent.exists(_.contains(RankedSearches.manyMatches)),sent.mkString("\n"))
  }}

  test("specified: a session's first matching pieces are the first by their place in the session, whatever their ids") { database { (store,searches) =>
    // The ids of the pieces in the reverse order of their places, as GenerationLineageTest sets ids against places.
    val reversed=session(store,"a","many-reversed",List(holding(1,"first"),holding(2,"second"),holding(3,"third")),piece=place => new UUID(0L,3L-place))
    session(store,"a","many-other",List(holding(1,"other")))
    val ranked=searches.index(LexicalRanking(3,2,3)).search("a",lexical(word),None)
    assertEquals((pieces(ranked)(reversed),ranked.hits.find(_.session.id==reversed).map(_.chunks.head.id)),(holding(2,"second"),Some(new UUID(0L,2L))))
    assertEquals(pieces(searches.product.search("a",lexical(word),None))(reversed),holding(3,"third"))
  }}

  test("specified: at the number of pieces a search ranks, every piece is ranked; one more and it is not") { database { (store,searches) =>
    val s=sessions(store)
    // A matching piece that reader `a` may not read: 13 lists match, 12 of them pieces `a` may read.
    session(store,"c","many-private",List(holding(4,"private")))
    assertEquals(lists(store,"words @@ websearch_to_tsquery('english',?)",WordRule.websearch(word)),s.matching+1)
    val q=lexical(word)
    val today=searches.product.search("a",q,None)
    // The count that chooses the statement as the product sets it (the number itself), and the statement for many matches forced.
    val rankings=List(LexicalRanking(s.matching,2,s.matching),LexicalRanking(s.matching,2,-1))
    rankings.foreach { ranking =>
      val (ranked,sent)=searches.sent(searches.index(ranking).search("a",q,None))
      assertEquals(ranked,today,ranking.toString)
      assert(sent.exists(_.contains(RankedSearches.manyMatches)),ranking.toString)
    }
    val one=session(store,"a","many-one-more",List(holding(1,"one more")))
    rankings.foreach { ranking =>
      val ranked=searches.index(ranking).search("a",q,None)
      assertEquals((pieces(ranked),ranked.total),(s.byTwo+(one -> holding(1,"one more")),5),ranking.toString)
    }
    assertEquals(pieces(searches.product.search("a",q,None)),s.today+(one -> holding(1,"one more")))
  }}

  test("specified: a reader who may read few of many matching pieces has every one of them ranked") { database { (store,searches) =>
    val s=sessions(store)
    val own=session(store,"b","many-few",List(holding(1,"first"),holding(2,"second"),holding(3,"third")))
    val q=lexical(word)
    val ranking=LexicalRanking(6,2,6)
    // More lists match than the search ranks, so the count sends it to the statement for many matches; three of them are the reader's.
    val (few,sent)=searches.sent(searches.index(ranking).search("b",q,None))
    assert(sent.exists(_.contains(RankedSearches.manyMatches)),sent.mkString("\n"))
    assertEquals(few,searches.product.search("b",q,None))
    assertEquals((pieces(few),few.total),(Map(own -> holding(3,"third")),1))
    // The reader of the twelve other pieces is ranked by two a session.
    assertEquals(pieces(searches.index(ranking).search("a",q,None)),s.byTwo)
  }}

  test("specified: Hybrid's lexical leg takes its candidates from a session's first matching pieces when the text matches more than a search ranks") { database { (store,searches) =>
    // As SearchRulesPostgresTest shows the leg: one session holds more pieces than a leg takes, each nearer the query
    // than the pieces of the other session, which the lexical leg alone brings. Under a scope the semantic leg ranks
    // exactly: its window is the crowd's nearest.
    def near(index: Int): List[Double] = { val angle=0.1+0.0005*index; List(math.cos(angle),math.sin(angle),0.0) }
    val crowd=session(store,"a","leg-crowd",List.tabulate(SearchPolicy.candidatesPerLeg+1)(index => s"crowd piece $index"),vector=near)
    val far=session(store,"a","leg-far",List("legword first","legword legword legword second"),vector=_ => List(0.0,0.0,1.0))
    val scope=SessionScope(List(crowd,far),Nil)
    def read(index: PostgresSearch): SearchResult = index.search("a",hybrid("legword"),scope,Some(east),ReadBudget.unrestricted)
    val today=read(searches.product)
    // Today both pieces are candidates of the leg, and the one that holds the word more often represents the session.
    assertEquals((today.hits.map(_.session.id).toSet,pieces(today)(far)),(Set(crowd,far),"legword legword legword second"))
    // Two pieces match, one is ranked whole: the leg takes the first matching piece of the session.
    val (ranked,sent)=searches.sent(read(searches.index(LexicalRanking(1,1,1))))
    assertEquals((ranked.hits.map(_.session.id).toSet,pieces(ranked)(far)),(Set(crowd,far),"legword first"))
    assert(sent.exists(_.contains(RankedSearches.manyMatches)),sent.mkString("\n"))
    // The piece is the first of the lexical rank and the first after the window of the vector rank.
    val constant=SearchPolicy.reciprocalRankConstant
    assertEqualsDouble(ranked.hits.find(_.session.id==far).get.score,1.0/(constant+1)+1.0/(constant+SearchPolicy.candidatesPerLeg+1),1e-12)
    // The window, its count and its bound are as today.
    assertEquals((ranked.total,ranked.countScope,ranked.rankingLimit),(today.total,today.countScope,today.rankingLimit))
    assertEquals((ranked.total,ranked.countScope,ranked.rankingLimit),(2,SearchCountScope.CandidateWindow,Some(SearchPolicy.rankingLimit(SearchMode.Hybrid))))
    assertEquals(ranked.hits.filter(_.session.id==crowd),today.hits.filter(_.session.id==crowd))
    // While the matching pieces are at most the number ranked, the leg is today's.
    assertEquals(read(searches.index(LexicalRanking(2,1,-1))),today)
  }}

  /** More pieces than a leg takes, each nearer the query than any other piece of a case: under a scope, where the
    * semantic leg ranks exactly, they are its whole window, and another session is found through the lexical leg alone. */
  private def crowd(store: PostgresStore,namespace: String): UUID =
    session(store,"a",namespace,List.tabulate(SearchPolicy.candidatesPerLeg+1)(index => s"crowd piece $index"),vector=index => { val angle=0.1+0.0005*index; List(math.cos(angle),math.sin(angle),0.0) })

  test("specified: a piece of a profile that is not compatible is no candidate of Hybrid's lexical leg in the statement for many matches, and is not counted among the matching pieces") { database { (store,searches) =>
    val near=crowd(store,"profile-crowd")
    // The session's first piece holds the word most often; the third more often than the second.
    val far=session(store,"a","profile-far",List("profword profword profword profword zero","profword one","profword profword two"),vector=_ => List(0.0,0.0,1.0),piece=place => new UUID(1L,place.toLong))
    // As OwnerProfilesTest arranges an incompatible profile: one registered for another embedding space of the same
    // dimensions. Here it labels one piece, its search row and its list row; the generation keeps its profile, so the
    // search is not refused for the publication.
    val incompatible=store.config.copy(embedding=store.config.embedding.copy(revision="different-space-same-dimensions"))
    store.db.transaction { c =>
      IndexProfileCatalog.current(incompatible).register(c)
      assertEquals((Sql.exec(c,"UPDATE ch_search_words SET profile=? WHERE id=?",incompatible.profile,new UUID(1L,0L)),Sql.exec(c,"UPDATE ch_search_chunks SET profile=? WHERE id=?",incompatible.profile,new UUID(1L,0L))),(1,1))
    }
    val scope=SessionScope(List(near,far),Nil)
    def read(index: PostgresSearch): SearchResult = index.search("a",hybrid("profword"),scope,Some(east),ReadBudget.unrestricted)
    // The statement that ranks every piece: the labelled piece is no candidate, the better of the other two represents the session.
    val every=read(searches.product)
    assertEquals((every.hits.map(_.session.id).toSet,pieces(every)(far)),(Set(near,far),"profword profword two"))
    // The statement for many matches while every matching piece is ranked: the same answer, whatever numbers send the search there.
    val (forced,sent)=searches.sent(read(searches.always))
    assert(sent.exists(_.contains(RankedSearches.manyMatches)),sent.mkString("\n"))
    assertEquals(forced,every)
    // Two compatible pieces match: with two ranked whole both are ranked. Were the labelled piece counted, three would
    // match and the session would be ranked by its first matching piece alone.
    assertEquals(read(searches.index(LexicalRanking(2,1,2))),every)
    // Above the number the session's first matching piece is its first compatible one.
    val above=read(searches.index(LexicalRanking(1,1,1)))
    assertEquals((above.hits.map(_.session.id).toSet,pieces(above)(far)),(Set(near,far),"profword one"))
  }}

  test("specified: above the number Hybrid's lexical leg takes the best of the picked pieces by their rank when more are picked than the leg takes") { database { (store,searches) =>
    val near=crowd(store,"best-crowd")
    // One session with two more matching pieces than a leg takes. All hold the word once but the piece at the place
    // of the leg's bound, which holds it three times and is the nearest of them to the query; the others are equally
    // far. One piece more than the leg takes is picked, the last of them the best by rank.
    val best=SearchPolicy.candidatesPerLeg
    val far=session(store,"a","best-far",List.tabulate(best+2)(place => if(place==best) s"bestword bestword bestword at $place" else s"bestword at $place"),
      vector=place => if(place==best) List(math.cos(1.2),0.0,math.sin(1.2)) else List(0.0,0.0,1.0))
    val scope=SessionScope(List(near,far),Nil)
    def read(index: PostgresSearch): SearchResult = index.search("a",hybrid("bestword"),scope,Some(east),ReadBudget.unrestricted)
    val (ranked,sent)=searches.sent(read(searches.index(LexicalRanking(best+1,best+1,best+1))))
    assert(sent.exists(_.contains(RankedSearches.manyMatches)),sent.mkString("\n"))
    // The leg's candidates are the best by rank: the piece is among them, first of the lexical rank and, as the
    // nearest piece outside the window, first after it of the vector rank. The first pieces by place would not hold it,
    // and the session's first piece would represent the session.
    assertEquals((ranked.hits.map(_.session.id).toSet,pieces(ranked)(far)),(Set(near,far),s"bestword bestword bestword at $best"))
    val constant=SearchPolicy.reciprocalRankConstant
    assertEqualsDouble(ranked.hits.find(_.session.id==far).get.score,1.0/(constant+1)+1.0/(constant+SearchPolicy.candidatesPerLeg+1),1e-12)
    assertEquals((ranked.total,ranked.countScope,ranked.rankingLimit),(2,SearchCountScope.CandidateWindow,Some(SearchPolicy.rankingLimit(SearchMode.Hybrid))))
  }}

  test("specified: the lists of pieces that are not picked are not ranked") { database { (store,searches) =>
    val s=sessions(store)
    val index=searches.index(LexicalRanking(6,2,6))
    /** The rows of the nodes that compute the rank of a list: a node that only hands the value on shows it in parentheses. */
    def ranked(statement: SearchStatement): Long = {
      val plan=explained(store,"ANALYZE,VERBOSE",statement)
      val computing=RankedSearches.nodes(plan).filter(_.hcursor.get[List[String]]("Output").toOption.exists(_.exists(_.startsWith("ts_rank_cd("))))
      assert(computing.nonEmpty,plan)
      computing.map(RankedSearches.returned).sum
    }
    val picked=s.byTwo.size*2
    assert(picked<s.matching)
    List(lexical(word) -> None,hybrid(word) -> Some(east)).foreach { (q,vector) =>
      // Today's statement ranks every matching piece; the statement for many matches two a matching session.
      assertEquals(ranked(index.pageStatement(index.statement("a",q,vector),q)),s.matching.toLong,q.mode.toString)
      assertEquals(ranked(index.pageStatement(index.statement("a",q,vector,LegPass.Index,None,true),q)),picked.toLong,q.mode.toString)
    }
  }}

  /** The statement of a search with a text as [[PostgresSearch]] built it before the statement for many matches
    * (commit b20a290ce), kept here as SearchRulesPostgresTest keeps the statement before the word lists: lexical mode,
    * and hybrid mode's pass through the vector index, with a filter by project and a scope where given. */
  private def before(store: PostgresStore,reader: String,q: SearchQuery,vector: Option[List[Double]],scope: Option[String]): SearchStatement = {
    val fs=q.filter.project.fold("")(_ => " AND r.metadata->>'project'=?"); val fp: List[Sql.Param]=q.filter.project.toList
    val (in,ids)=scope.fold(("",List.empty[Sql.Param]))(literal => (" AND ch.session_id=ANY(?::uuid[])",List(literal)))
    val authorized=s"(SELECT true FROM ch_sources s CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r WHERE s.id=ch.session_id AND ${store.postgres.indexVisible}$fs OFFSET 0)"
    val acl: List[Sql.Param]=List(reader,reader,reader)++fp
    val text=WordRule.websearch(q.query)
    val listed="ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal"
    if(q.mode==SearchMode.Lexical)
      SearchStatement(s"WITH candidates AS(SELECT $listed,ts_rank_cd(ch.words,websearch_to_tsquery('english',?)) AS lex FROM ch_search_words ch WHERE ch.words @@ websearch_to_tsquery('english',?) AND $authorized$in),scored AS(SELECT *,lex AS score FROM candidates),sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,${SearchPolicy.tieBreakSql("")})",List[Sql.Param](text,text)++acl++ids)
    else {
      val dimensions=SearchPolicy.dimensions(store.config); val queryVector=SearchPolicy.vector(vector.get,store.config); val space=EmbeddingSpaceDescriptor.from(store.config.embedding).id
      val nearest=s"SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.embedding FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND ${IndexProfiles.compatibleSql("ch.profile")} AND $authorized$in ORDER BY ${CandidateSql.annDistance(dimensions,"ch.embedding")} LIMIT ${SearchPolicy.candidatesPerLeg}"
      val ann=s"ann AS MATERIALIZED(SELECT near.id,near.generation,near.session_id,near.revision,list.ordinal,list.words AS document,near.embedding FROM ($nearest) near JOIN ch_search_words list ON list.id=near.id)"
      val leg=s",lexical AS MATERIALIZED(SELECT best.id,best.generation,best.session_id,best.revision,best.ordinal,best.words AS document,vectors.embedding FROM (SELECT $listed,ch.words FROM ch_search_words ch WHERE ${IndexProfiles.compatibleSql("ch.profile")} AND ch.words @@ websearch_to_tsquery('english',?) AND $authorized$in ORDER BY ts_rank_cd(ch.words,websearch_to_tsquery('english',?)) DESC,${SearchPolicy.tieBreakSql("ch.")} LIMIT ${SearchPolicy.candidatesPerLeg}) best JOIN ch_search_chunks vectors ON vectors.id=best.id AND vector_dims(vectors.embedding)=$dimensions),candidates AS(SELECT * FROM ann UNION SELECT * FROM lexical)"
      SearchStatement(s"WITH $ann$leg,"+CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id",SearchPolicy.tieBreak),
        (List[Sql.Param](space)++acl++ids++List(queryVector))++(List[Sql.Param](space,text)++acl++ids++List(text))++List[Sql.Param](text,text,queryVector),ann=true)
    }
  }

  test("specified: one count that stops one past the number chooses the statement, and a search within the number sends today's statement unchanged") { database { (store,searches) =>
    val s=sessions(store)
    val ranking=LexicalRanking(6,2,6)
    val index=searches.index(ranking)
    def counted(text: String): Option[Long] = { val bound=index.bound(lexical(text)); store.db.transaction(c => Sql.one(c,bound.sql,bound.args*)(r => Option(r.getObject(1)).map(_ => r.getLong(1)))).get }
    // Twelve lists hold the word: the count stops at seven. Fewer are counted exactly.
    assertEquals((counted(word),counted("fifth"),counted("second"),counted("neitherword")),(Some(7L),Some(1L),Some(3L),Some(0L)))
    val plan=explained(store,"ANALYZE",index.bound(lexical(word)))
    val limits=RankedSearches.nodes(plan).filter(_.hcursor.get[String]("Node Type").toOption.contains("Limit"))
    assertEquals(limits.map(RankedSearches.returned),List(7L),plan)
    // The product counts to one past the number of pieces it ranks.
    assertEquals(searches.product.bound(lexical(word)).args.collect { case limit: Long => limit },List(SearchPolicy.rankedPieces+1L))
    // Within the number: the count, then today's page statement, text and arguments, in lexical and in hybrid mode,
    // with a filter and under a scope.
    val scope=List(s.inner,s.tied).map(_.toString).sorted.mkString("{",",","}")
    val searched=List[(SearchQuery,Option[List[Double]],Option[String])]((lexical("fifth"),None,None),(hybrid("fifth"),Some(east),None),
      (lexical("fifth",unfiltered.copy(project=Some("none"))),None,None),(lexical("fifth"),None,Some(scope)),(hybrid("fifth"),Some(east),Some(scope)))
    searched.foreach { (q,vector,within) =>
      val pass=if(q.mode==SearchMode.Hybrid && within.isDefined) LegPass.Exact else LegPass.Index
      val built=index.statement("a",q,vector,pass,within)
      // The pass through the vector index is the one kept from before; the exact pass of a scope is compared as built.
      if(pass==LegPass.Index) assertEquals(built,before(store,"a",q,vector,within),s"$q $within")
      val (result,sent)=searches.sent(index.search("a",q,within.fold(SessionScope.none)(_ => SessionScope(List(s.inner,s.tied),Nil)),vector,ReadBudget.unrestricted))
      assertEquals(sent,List(index.bound(q).sql,index.pageStatement(built,q).sql),s"$q $within")
      assertEquals(result,searches.product.search("a",q,within.fold(SessionScope.none)(_ => SessionScope(List(s.inner,s.tied),Nil)),vector,ReadBudget.unrestricted),s"$q $within")
    }
    // Above it: the count, then the statement for many matches.
    val (_,above)=searches.sent(index.search("a",lexical(word),None))
    assertEquals(above,List(index.bound(lexical(word)).sql,index.pageStatement(index.statement("a",lexical(word),None,LegPass.Index,None,true),lexical(word)).sql))
    // The empty query and semantic mode count nothing and send what they sent.
    val (_,browse)=searches.sent(index.search("a",lexical(""),None))
    assertEquals(browse,Nil)
    val (_,semantic)=searches.sent(index.search("a",SearchQuery(word,SearchMode.Semantic,unfiltered,100,0),Some(east)))
    assertEquals(semantic,Nil)
    // The oracle ranks every piece, whatever the numbers.
    assertEquals(pieces(index.searchLegacy("a",lexical(word),None)),s.today)
  }}

  test("specified: the count is taken once a search and its choice holds for both passes of a hybrid search") { database { (store,searches) =>
    // SemanticLegBudgetTest's device: pieces of another owner nearest the query, more than a first pass of one tuple
    // meets, so that the semantic leg comes back short and is run again, exactly. As there, each of the two hidden
    // sessions has `CandidatePolicy.efSearch` pieces: with 200 each and the constant at 1,000 the first pass was whole.
    def turned(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
    val hidden=CandidatePolicy.efSearch
    (0 until 2).foreach(n => session(store,"c",s"passes-hidden-$n",List.tabulate(hidden)(index => s"hidden piece $index"),vector=index => turned(0.002+0.08*(n*hidden+index)/(2*hidden),index*2.399)))
    val own=session(store,"a","passes-own",List(holding(1,"first"),holding(2,"second"),holding(3,"third")),vector=index => turned(0.3+0.001*index,index*2.399))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val budget=SemanticLegBudget(1,50,10000,64,5000)
    val q=hybrid(word)
    List(LexicalRanking(2,1,2) -> true,LexicalRanking(3,1,3) -> false).foreach { (ranking,many) =>
      val index=searches.index(ranking,budget)
      val (result,sent)=searches.sent(index.search("a",q,Some(east)))
      assertEquals(sent.size,3,s"$ranking\n${sent.mkString("\n")}")
      assertEquals(sent.head,index.bound(q).sql)
      assertEquals(sent.tail,List(LegPass.Index,LegPass.Exact).map(pass => index.pageStatement(index.statement("a",q,Some(east),pass,None,many),q).sql),ranking.toString)
      assertEquals(sent.tail.map(_.contains(RankedSearches.manyMatches)),List(many,many))
      // The session's pieces are all among the nearest, where the rerank credits each for its own list: what the leg
      // takes does not show in the answer here, only in what was sent.
      assertEquals(result.hits.map(_.session.id),List(own),ranking.toString)
    }
  }}

  /** Pieces of reader `a` in which `copper` and `bridge` stand together, in two of them next to each other. */
  private def bridges(store: PostgresStore): (UUID,UUID) = {
    val apart=session(store,"a","bound-apart",List.tabulate(8)(index => s"copper narrow bridge number $index"))
    val adjacent=session(store,"a","bound-adjacent",List("the copper bridge","plain tunnel","a copper bridge twice, the copper bridge","copper alone","bridge alone"))
    (apart,adjacent)
  }

  test("specified: the count reads a phrase as its words together and negated parts not at all, touches no lexeme, and holds every list the text matches") { database { (store,searches) =>
    bridges(store)
    session(store,"a","bound-other",List("deck of a bridge","bridge deck","copper deck","nothing of the kind"))
    def text(sql: String,typed: String): String = store.db.transaction(c => Sql.one(c,sql,WordRule.websearch(typed))(r => r.getString(1))).get
    def tree(typed: String): String = text("SELECT querytree(websearch_to_tsquery('english',?))",typed)
    def together(typed: String): String = text(s"SELECT ${PostgresSearch.together("querytree(websearch_to_tsquery('english',?))")}::text",typed)
    // A phrase; a phrase with a distance, as stop words leave it; `or`; a negated term; a negated phrase; a term with
    // punctuation, which the rewrite makes a phrase.
    val indexable=List[(String,String,String)](
      ("\"copper bridge\"","'copper' <-> 'bridg'","'copper' & 'bridg'"),
      ("\"deck of a bridge\"","'deck' <3> 'bridg'","'deck' & 'bridg'"),
      ("copper OR bridge-deck","'copper' | 'bridg' <-> 'deck'","'copper' | 'bridg' & 'deck'"),
      ("copper -bridge","'copper'","'copper'"),
      ("copper -\"bridge deck\"","'copper'","'copper'"),
      ("copper_bridge.twice bridge","'copper' <-> 'bridg' <-> 'twice' & 'bridg'","'copper' & 'bridg' & 'twice' & 'bridg'"),
      // Stop words only: no lexeme, no list.
      ("the of","",""))
    assertEquals(indexable.map((typed,_,_) => (typed,tree(typed),together(typed))),indexable)
    // Every list the text matches is one the count's query matches; and the fixture has lists that only the latter matches.
    val matching=indexable.map { (typed,_,_) =>
      val original="words @@ websearch_to_tsquery('english',?)"; val bound=s"words @@ ${PostgresSearch.together("querytree(websearch_to_tsquery('english',?))")}"
      val rewritten=WordRule.websearch(typed)
      assertEquals(lists(store,s"$original AND NOT $bound",rewritten,rewritten),0,typed)
      (typed,lists(store,original,rewritten),lists(store,bound,rewritten))
    }
    assertEquals(matching,List(("\"copper bridge\"",2,10),("\"deck of a bridge\"",1,2),("copper OR bridge-deck",13,14),("copper -bridge",2,12),("copper -\"bridge deck\"",12,12),("copper_bridge.twice bridge",1,1),("the of",0,0)))
    // A negation only, and a negated term beside `or`: nothing the index can answer, and no count.
    val unindexable=List("-copper","-\"copper bridge\"","copper OR -bridge","-copper-bridge")
    assertEquals(unindexable.map(tree),unindexable.map(_ => PostgresSearch.unindexable))
    // A lexeme of a tree stands in quotes and holds no `<`, whatever is typed: the rewritten text holds words of
    // letters and digits alone. So the replacement meets operators only: the count's query holds the tree's lexemes
    // and no phrase operator.
    def lexemes(query: String): List[String] = "'((?:[^']|'')*)'".r.findAllMatchIn(query).map(_.group(1)).toList
    val hostile=List("a1<->b1","x1 <2> y1","'<->'","\"<3>\" z1","c1<->","<-> <2>","q1'<->'r1","\"k1 <-> k2\" OR m1<9>n1","-p1<->p2 s1","T","'T'","t <-> T")
    hostile.foreach { typed =>
      val (original,bound)=(tree(typed),together(typed))
      assert(lexemes(original).forall(lexeme => lexeme.nonEmpty && lexeme.forall(Character.isLetterOrDigit)),s"$typed: $original")
      assertEquals((lexemes(bound),bound.contains("<")),(lexemes(original),false),s"$typed: $original")
      assert(original!=PostgresSearch.unindexable,typed)
    }
    // Three of them are phrases after the rewrite: the replacement had operators to meet.
    assertEquals(hostile.map(tree).count(_.contains("<")),3)
  }}

  test("specified: a phrase whose words stand together in more lists than a search ranks, and which matches no more pieces than that, is answered as today, and its count reads no list") { database { (store,searches) =>
    val (apart,adjacent)=bridges(store)
    val ranking=LexicalRanking(4,1,4)
    val index=searches.index(ranking)
    List("\"copper bridge\"","copper-bridge").foreach { typed =>
      val q=lexical(typed)
      // Ten lists hold both words, two pieces hold the phrase: the statement for many matches, which ranks both.
      val (result,sent)=searches.sent(index.search("a",q,None))
      assertEquals(sent,List(index.bound(q).sql,index.pageStatement(index.statement("a",q,None,LegPass.Index,None,true),q).sql),typed)
      assertEquals(result,searches.product.search("a",q,None),typed)
      assertEquals((pieces(result),result.total),(Map(adjacent -> "a copper bridge twice, the copper bridge"),1),typed)
      // The count through the index of the lists, as on an archive of size: no list is read to compare a place.
      def rechecked(statement: SearchStatement): (Long,Long) = {
        val nodes=RankedSearches.nodes(explained(store,"ANALYZE",statement,"SET LOCAL enable_seqscan = off"))
        val scans=nodes.filter(node => node.hcursor.get[String]("Index Name").toOption.contains(Database.wordIndex)).map(RankedSearches.returned)
        assertEquals(scans.size,1,nodes.toString)
        (scans.head,nodes.flatMap(_.hcursor.get[Long]("Rows Removed by Index Recheck").toOption).sum)
      }
      assertEquals(rechecked(index.bound(q)),(10L,0L),typed)
      // The control: a count of the lists that match the text itself reads the eight lists that hold the words apart.
      val matching=SearchStatement("SELECT count(*) FROM (SELECT 1 FROM ch_search_words ch WHERE ch.words @@ websearch_to_tsquery('english',?) LIMIT ?) m",List(WordRule.websearch(typed),5))
      assertEquals(rechecked(matching),(10L,8L),typed)
    }
    // Hybrid's leg alike.
    val q=hybrid("\"copper bridge\"")
    val (mixed,sent)=searches.sent(index.search("a",q,Some(east)))
    assert(sent.exists(_.contains(RankedSearches.manyMatches)),sent.mkString("\n"))
    assertEquals(mixed,searches.product.search("a",q,Some(east)))
    assertEquals(mixed.hits.map(_.session.id).toSet,Set(apart,adjacent))
  }}

  test("specified: a text of a negation only takes the statement for many matches without a count and is answered as today") { database { (store,searches) =>
    val (apart,adjacent)=bridges(store)
    val other=session(store,"a","bound-negated",List("plain tunnel","plain tunnel again"))
    // The product's numbers: no archive of a test has that many lists, and the text is sent to the statement for many matches all the same.
    val index=searches.product
    List("-copper" -> Set(adjacent,other),"-\"copper bridge\"" -> Set(apart,adjacent,other),"-copper -bridge" -> Set(adjacent,other)).foreach { (typed,found) =>
      val q=lexical(typed)
      val bound=index.bound(q)
      assertEquals(store.db.transaction(c => Sql.one(c,bound.sql,bound.args*)(r => Option(r.getObject(1)))),Some(None),typed)
      // Nothing of the lists is read to learn that.
      val scans=RankedSearches.nodes(explained(store,"ANALYZE",bound)).filter(_.hcursor.get[String]("Relation Name").toOption.contains("ch_search_words"))
      assertEquals(scans.map(RankedSearches.returned),scans.map(_ => 0L),typed)
      assertEquals(scans.flatMap(_.hcursor.get[Double]("Actual Loops").toOption),scans.map(_ => 0.0),typed)
      val (result,sent)=searches.sent(index.search("a",q,None))
      assertEquals(sent,List(bound.sql,index.pageStatement(index.statement("a",q,None,LegPass.Index,None,true),q).sql),typed)
      assertEquals(searches.shown(result),searches.answered(index.pageStatement(index.statement("a",q,None),q)),typed)
      assertEquals(result.hits.map(_.session.id).toSet,found,typed)
      searches.same("a",q,unindexable=true)
    }
  }}

  /** Sessions in every state the corpus of a reader distinguishes, with `copper` and `bridge` in their pieces. */
  private final case class Corpus(first: UUID,second: UUID,bare: UUID,shared: UUID,other: UUID,pending: UUID)
  private def corpus(store: PostgresStore): Corpus = {
    val first=session(store,"a","same-first",List("copper bridge over the river","copper narrow bridge","copper tunnel and a copper tunnel"),
      plain.copy(project=Some("alpha"),gitBranch=Some("main"),startedAt=Some("2026-01-10T00:00:00Z"),tags=List("meta-tag")),tags=List("gen-tag"))
    val second=session(store,"a","same-second",List("plain bridge","the copper bridge deck","copper bridge, copper bridge"),plain.copy(project=Some("beta"),gitBranch=Some("dev"),startedAt=Some("2026-02-10T00:00:00Z")))
    val bare=session(store,"a","same-bare",List("copper"))
    val shared=session(store,"b","same-shared",List("copper bridge of another owner","bridge"),plain.copy(project=Some("alpha")),tags=List("gen-tag"))
    val other=session(store,"c","same-other",List("copper bridge of a third owner","copper"),plain.copy(project=Some("alpha")))
    // A published revision of project `old` under a head of project `new` that is not published.
    val pending=session(store,"a","same-pending",List("copper bridge of the old project"),plain.copy(project=Some("old")))
    val head=request("same-pending",plain.copy(project=Some("new")))
    assertEquals(store.archive.ingest("a",head.copy(source=store.headSnapshot("a",pending).source,expectedRevision=1)).revision,2)
    store.share("b","a")
    Corpus(first,second,bare,shared,other,pending)
  }

  test("specified: the statement for many matches returns what the statement of today returns while it ranks every piece") { database { (store,searches) =>
    val s=corpus(store)
    val texts=List("copper","bridge","copper bridge","\"copper bridge\"","copper-bridge","copper -bridge","bridge -\"copper bridge\"","copper OR plain","tunnel OR -\"plain bridge\" river","neitherword","the","->")
    val unindexable=List("-copper","-\"copper bridge\"","copper OR -bridge")
    val filters=List(unfiltered.copy(project=Some("alpha")),unfiltered.copy(project=Some("old")),unfiltered.copy(project=Some("new")),unfiltered.copy(gitBranch=Some("dev")),
      unfiltered.copy(tags=List("meta-tag")),unfiltered.copy(tags=List("gen-tag")),unfiltered.copy(project=Some("alpha"),tags=List("gen-tag")),
      unfiltered.copy(after=Some("2026-02-01T00:00:00Z")),unfiltered.copy(before=Some("2026-01-31T00:00:00Z")),unfiltered.copy(after=Some("2026-01-01T00:00:00Z"),before=Some("2026-03-01T00:00:00Z")))
    val scopes=List(SessionScope(List(s.first,s.shared,s.other),Nil),SessionScope(Nil,List("session")))
    var compared=0; var found=0
    /** Every comparison of one state of the archive; the sessions reader `a` finds for `copper`. */
    def state(name: String): Set[UUID] = {
      def same(reader: String,q: SearchQuery,scope: SessionScope=SessionScope.none): Either[(String,String),SearchResult] = {
        val result=searches.same(reader,q,scope,Option.when(q.mode==SearchMode.Hybrid)(east))
        compared+=1; if(result.exists(_.hits.nonEmpty)) found+=1
        result
      }
      for(reader <- List("a","b","c"); mode <- List(SearchMode.Lexical,SearchMode.Hybrid)) {
        texts.foreach(text => same(reader,SearchQuery(text,mode,unfiltered,100,0)))
        for(text <- List("copper","\"copper bridge\"","copper -bridge"); filter <- filters) same(reader,SearchQuery(text,mode,filter,100,0))
        for(text <- List("copper","\"copper bridge\"","copper -bridge"); scope <- scopes; filter <- List(unfiltered,filters.head)) same(reader,SearchQuery(text,mode,filter,100,0),scope)
        // A page inside the hits.
        same(reader,SearchQuery("copper",mode,unfiltered,2,1))
      }
      for(reader <- List("a","b","c"); text <- unindexable; filter <- unfiltered::filters.take(2)) { searches.same(reader,lexical(text,filter),unindexable=true); compared+=1 }
      same("a",lexical("copper")).toOption.get.hits.map(_.session.id).toSet
    }
    // Another owner's session that the reader may not read; a session shared through a group; a published revision under an unpublished head.
    assertEquals(state("as arranged"),Set(s.first,s.second,s.bare,s.shared,s.pending))
    assertEquals(searches.same("a",lexical("copper",unfiltered.copy(project=Some("old")))).map(_.hits.map(_.session.id)),Right(List(s.pending)))
    assertEquals(searches.same("a",lexical("copper",unfiltered.copy(project=Some("new")))).map(_.hits),Right(Nil))
    store.share("c","a")
    assertEquals(state("the third owner's session shared"),Set(s.first,s.second,s.bare,s.shared,s.other,s.pending))
    // An owner whose indexing is off: its session is in no reader's corpus, its own included.
    store.chooseIndexing("c",false)
    assertEquals(state("the third owner's indexing off"),Set(s.first,s.second,s.bare,s.shared,s.pending))
    assertEquals(searches.same("c",lexical("copper")).map(_.hits.map(_.session.id).toSet),Right(Set(s.first,s.second,s.bare,s.pending)))
    store.chooseIndexing("a",false)
    assertEquals(state("the reader's own indexing off"),Set(s.shared))
    assert(compared>1400 && found>300,s"$compared comparisons, $found with a hit")
  }}
}
