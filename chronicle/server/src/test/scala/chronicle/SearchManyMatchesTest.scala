package chronicle

import chronicle.api.*
import io.circe.Json
import java.util.UUID
import ponygirls.retrieval.{CandidatePolicy,CandidateSql,RetrievalMode}
import scala.concurrent.duration.*
import scala.util.Try

/** Connections that keep the text of every statement prepared on them, in the order of the calls. `options`: the
  * startup options of their sessions (none: the cluster's settings). */
private[chronicle] final class RecordedStatements(options: Option[String]=None) extends ponygirls.runtime.JdbcConnectionFactory {
  private val texts=new java.util.concurrent.ConcurrentLinkedQueue[String]()
  def open(url: String,properties: java.util.Properties): java.sql.Connection = {
    val own=new java.util.Properties(); own.putAll(properties); options.foreach(own.setProperty("options",_))
    val c=java.sql.DriverManager.getConnection(url,own)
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
  * statement over their own fixtures: this one, GenerationLineageTest and IndexedSearchTest. `memory`: the `work_mem`
  * of the pool's sessions, 64 MB unless a case gives another: what the role of the deployment measured has, and what
  * a hybrid search needs of its session to be sent a form through the index of a list's place (unit U10). */
private[chronicle] final class RankedSearches(config: Config,memory: String="64MB") extends AutoCloseable {
  private val recorded=new RecordedStatements(Some(s"-c work_mem=$memory"))
  private val db=Database.withFactory(config,IndexProfileCatalog.current(config),recorded)
  private val archive=new PostgresArchive(db,config)
  def index(ranking: LexicalRanking,budget: SemanticLegBudget=SemanticLegBudget.production): PostgresSearch = new PostgresSearch(db,archive,config,budget,ranking)
  /** As the service is wired: on an archive of a test every text with an indexable part runs today's statement. */
  val product: PostgresSearch = index(LexicalRanking.production)
  /** Every search with a text runs the statement for many matches, which ranks every piece of any fixture; were its
    * count of the matching pieces not to decide, a session would be ranked by its first matching piece alone. */
  val always: PostgresSearch = index(LexicalRanking(Int.MaxValue,1,-1,RankedSearches.wide))
  /** The stored form of the vectors of the configured space, by which the statement of `q` is built where its mode
    * ranks by meaning; none in lexical mode, whose statements read no vector. */
  def stored(q: SearchQuery): Option[StoredVector] = Option.when(q.mode!=SearchMode.Lexical)(PostgresAdapter.stored(db,config))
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
      munit.Assertions.assertEquals(many.map(shown),Right(answered(product.pageStatement(product.statement(reader,q,None,None),q))),clue)
    } else {
      val (today,todaySent)=sent(outcome(product.search(reader,q,scope,vector,ReadBudget.unrestricted)))
      munit.Assertions.assertEquals(many,today,clue)
      // A search that is refused before its statements sends none.
      if(ranksText && today.isRight) munit.Assertions.assert(todaySent.nonEmpty && !todaySent.exists(_.contains(RankedSearches.manyMatches)),s"$clue: today's statement was not the one sent\n${todaySent.mkString("\n")}")
    }
    if(ranksText && many.isRight) munit.Assertions.assert(manySent.exists(_.contains(RankedSearches.manyMatches)),s"$clue: the statement for many matches was not sent\n${manySent.mkString("\n")}")
    many
  }
  /** The statement for many matches as [[PostgresSearch]] built it before it picked in two steps (commit be5397b31),
    * kept here as SearchManyMatchesTest keeps the statement before the statement for many matches: every matching
    * piece tested, sorted and numbered a session. Lexical mode, and hybrid mode's pass through the vector index;
    * with a filter by project and a scope where given, and the two numbers of `ranking` (it knew no window). */
  def manyBefore(reader: String,q: SearchQuery,vector: Option[List[Double]],scope: Option[String],ranking: LexicalRanking): SearchStatement = {
    Check(q.filter.copy(project=None)==SearchFilter(None,None,None,None,Nil) && q.query.nonEmpty && q.mode!=SearchMode.Semantic,"test","the statement kept here is of a text, with a filter by project alone")
    val fs=q.filter.project.fold("")(_ => " AND r.metadata->>'project'=?"); val fp: List[Sql.Param]=q.filter.project.toList
    def within(column: String): (String,List[Sql.Param]) = scope.fold(("",List.empty[Sql.Param]))(literal => (s" AND $column=ANY(?::uuid[])",List(literal)))
    val acl: List[Sql.Param]=List(reader,reader,reader)++fp
    val text=WordRule.websearch(q.query)
    val listed="ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal"
    def picked(compatible: String,space: List[Sql.Param]): SearchStatement = {
      val (in,ids)=within("s.id")
      SearchStatement(s"corpus AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version,r.metadata FROM ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision WHERE ${archive.indexVisible}$fs$in),"+
        s"matched AS MATERIALIZED(SELECT $listed FROM ch_search_words ch JOIN corpus c ON c.id=ch.session_id WHERE ${compatible}ch.words @@ websearch_to_tsquery('english',?) AND ${GenerationRows.piece("c.published","c.lineage","c.lineage_version","ch")}),"+
        s"picked AS MATERIALIZED(SELECT x.id,x.generation,x.session_id,x.revision,x.ordinal FROM (SELECT m.*,row_number() OVER(PARTITION BY m.session_id ORDER BY ${SearchPolicy.tieBreakSql("m.")}) AS place FROM matched m) x WHERE (SELECT count(*) FROM matched)<=? OR x.place<=?)",
        acl++ids++space++List[Sql.Param](text,ranking.rankedPieces,ranking.sessionPieces))
    }
    if(q.mode==SearchMode.Lexical) {
      val chosen=picked("",Nil)
      SearchStatement(s"WITH ${chosen.sql},candidates AS(SELECT p.id,p.generation,p.session_id,p.revision,p.ordinal,ts_rank_cd(list.words,websearch_to_tsquery('english',?)) AS lex FROM picked p JOIN ch_search_words list ON list.id=p.id),scored AS(SELECT *,lex AS score FROM candidates),sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,${SearchPolicy.tieBreakSql("")})",chosen.args++List[Sql.Param](text))
    } else {
      val (in,ids)=within("ch.session_id")
      val authorized=s"(SELECT true FROM ch_sources s CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r WHERE s.id=ch.session_id AND ${archive.indexVisible}$fs OFFSET 0)"
      val dimensions=SearchPolicy.dimensions(config); val form=PostgresAdapter.stored(db,config); val queryVector=PostgresSearch.queryVector(form,vector.get,config); val space=EmbeddingSpaceDescriptor.from(config.embedding).id
      // The leg through the vector index, and the join by which the lexical leg reaches a candidate's vector, as the form
      // of the configured space stores vectors (SV.R10, SV.R11, SV.R26): the statement kept here is of the form `piece`,
      // and of the form `text` it differs from it in these two alone.
      val (nearest,bestVector,bestJoin)=form match {
        case StoredVector.Piece => (s"SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.embedding FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND ${IndexProfiles.compatibleSql("ch.profile")} AND $authorized$in ORDER BY ${CandidateSql.annDistance(dimensions,"ch.embedding")} LIMIT ${SearchPolicy.candidatesPerLeg}","vectors.embedding",s"JOIN ch_search_chunks vectors ON vectors.id=best.id AND vector_dims(vectors.embedding)=$dimensions")
        case kept: StoredVector.Text => (s"SELECT ch.id,ch.generation,ch.session_id,ch.revision,v.embedding FROM ${kept.nearest(s"${IndexProfiles.compatibleSql("ch.profile")} AND $authorized$in",SearchPolicy.tieBreakSql("ch."),SearchPolicy.candidatesPerLeg)}","v.embedding",kept.referred("best.id").trim)
      }
      val ann=s"ann AS MATERIALIZED(SELECT near.id,near.generation,near.session_id,near.revision,list.ordinal,list.words AS document,near.embedding FROM ($nearest) near JOIN ch_search_words list ON list.id=near.id)"
      val chosen=picked(IndexProfiles.compatibleSql("ch.profile")+" AND ",List(space))
      val leg=s",${chosen.sql},lexical AS MATERIALIZED(SELECT best.id,best.generation,best.session_id,best.revision,best.ordinal,best.words AS document,$bestVector FROM (SELECT p.id,p.generation,p.session_id,p.revision,p.ordinal,list.words FROM picked p JOIN ch_search_words list ON list.id=p.id ORDER BY ts_rank_cd(list.words,websearch_to_tsquery('english',?)) DESC,${SearchPolicy.tieBreakSql("p.")} LIMIT ${SearchPolicy.candidatesPerLeg}) best $bestJoin),candidates AS(SELECT * FROM ann UNION SELECT * FROM lexical)"
      SearchStatement(s"WITH $ann$leg,"+CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id",PostgresSearch.vectorType(form),SearchPolicy.tieBreak),
        (List[Sql.Param](space)++acl++ids++List(queryVector))++chosen.args++List[Sql.Param](text)++List[Sql.Param](text,text,queryVector),ann=true)
    }
  }
  /** Holds the statement for many matches to the one before the two steps ([[manyBefore]]) for one search, whatever
    * the window. For each pair of `numbers` (the pieces ranked whole, the pieces a session), with every search sent
    * to the statement for many matches: the page statement built with each of `windows` answers what the statement
    * kept here answers (the total and, hit for hit, session, piece and score), and the search itself returns one
    * and the same result under every window, which in lexical mode is that answer. `sessions`: a scope of these
    * sessions (none: no scope). Returns the answer of each pair. */
  def unchanged(reader: String,q: SearchQuery,sessions: List[UUID]=Nil,vector: Option[List[Double]]=None)(numbers: List[(Int,Int)],windows: List[Int],clue: String=""): Map[(Int,Int),(Int,List[(UUID,UUID,Double)])] = {
    val literal=Option.when(sessions.nonEmpty)(sessions.map(_.toString).distinct.sorted.mkString("{",",","}"))
    val scope=if(sessions.isEmpty) SessionScope.none else SessionScope(sessions,Nil)
    numbers.map { (ranked,session) =>
      def said(window: Int): String = s"$clue: reader $reader, $q, scope $sessions, $ranked pieces ranked whole, $session a session, window $window"
      val before=answered(product.pageStatement(manyBefore(reader,q,vector,literal,LexicalRanking(ranked,session,-1,RankedSearches.wide)),q))
      val results=windows.map { window =>
        val two=index(LexicalRanking(ranked,session,-1,window))
        munit.Assertions.assertEquals(answered(two.pageStatement(two.statement(reader,q,vector,stored(q),LegPass.Index,literal,true),q)),before,said(window))
        val (result,sent)=this.sent(outcome(two.search(reader,q,scope,vector,ReadBudget.unrestricted)))
        munit.Assertions.assert(sent.exists(_.contains(RankedSearches.manyMatches)),s"${said(window)}: the statement for many matches was not sent")
        window -> result
      }
      results.foreach((window,result) => munit.Assertions.assertEquals(result,results.head._2,said(window)))
      if(q.mode==SearchMode.Lexical) munit.Assertions.assertEquals(results.head._2.map(shown),Right(before),said(windows.head))
      (ranked,session) -> before
    }.toMap
  }
  /** Holds the forms of the statement for many matches that read through the index of a list's place to the
    * statement that reads every matching row, for one search under `ranking`, which sends every text with an
    * indexable part to the statement for many matches: the search answers one and the same (hits, chunks, scores,
    * order, total, count scope and ranking limit, or the same refusal) whether the forms are sent or withheld
    * ([[PlaceForms]]). `placed`: whether the product sends this search a form through the index (a text without a
    * phrase, or a scope); held of what was sent. The search withheld sends the other statement. Returns the answer.
    * The pool's sessions have the working memory with which a hybrid search is sent such a form. */
  def through(reader: String,q: SearchQuery,scope: SessionScope=SessionScope.none,vector: Option[List[Double]]=None,placed: Boolean=true)(ranking: LexicalRanking,clue: String="",densities: List[Int]=Nil): Either[(String,String),SearchResult] = {
    Check(ranking.place==PlaceForms.Sent && ranking.manyAbove== -1 && q.query.nonEmpty && q.mode!=SearchMode.Semantic,"test","a ranking that sends every text to the statement for many matches, and a text")
    val (withheld,withheldSent)=sent(outcome(index(ranking.copy(place=PlaceForms.Withheld)).search(reader,q,scope,vector,ReadBudget.unrestricted)))
    // A search that is refused before its statements sends none.
    if(withheld.isRight) munit.Assertions.assert(withheldSent.exists(_.contains(RankedSearches.manyMatches)) && !withheldSent.exists(_.contains(RankedSearches.throughPlace)),s"$clue: reader $reader, $q, $scope, $ranking: withheld, the statement that reads every matching row was not the one sent\n${withheldSent.mkString("\n")}")
    // `densities`: the same with each of these in the place of the ranking's `dense` (none: the ranking's own).
    (if(densities.isEmpty) List(ranking.dense) else densities).map { dense =>
      val said=s"$clue: reader $reader, $q, $scope, ${ranking.copy(dense=dense)}"
      val (sentForms,formsSent)=sent(outcome(index(ranking.copy(dense=dense)).search(reader,q,scope,vector,ReadBudget.unrestricted)))
      munit.Assertions.assertEquals(sentForms,withheld,said)
      if(withheld.isRight) {
        munit.Assertions.assertEquals(formsSent.tail.map(_.contains(RankedSearches.throughPlace)),formsSent.tail.map(_ => placed),s"$said\n${formsSent.mkString("\n")}")
        munit.Assertions.assert(formsSent.size>=2 && formsSent.tail.forall(_.contains(RankedSearches.manyMatches)),s"$said\n${formsSent.mkString("\n")}")
      }
      sentForms
    }.head
  }
  def close(): Unit = db.close()
}
private[chronicle] object RankedSearches {
  /** What only the statement for many matches holds. */
  val manyMatches = "matched AS MATERIALIZED"
  /** What only the forms of the statement for many matches hold that read through the index of a list's place. */
  val throughPlace = "asked AS MATERIALIZED"
  /** A window above every ordinal of every fixture ([[LexicalRanking]]): the statement for many matches finds a
    * session's first matching pieces in its first step alone, and its second step has no piece to take. */
  val wide = Int.MaxValue
  /** The windows a case tries where the window must change no answer, around `middle`, an ordinal in the middle of
    * the fixture's: the least ones, that one, the product's and the wide one. */
  def windows(middle: Int): List[Int] = List(1,2,3,middle,SearchPolicy.rankedWindow,wide).distinct
  /** The nodes of an executed plan, each with the name of the WITH relation whose plan it stands in (the empty name
    * outside every one). A relation that is not materialized has no plan of its own: its nodes stand in the plan of
    * the relation that reads it (`win` in `head`, `rest` in `picked`). */
  def placed(plan: String): List[(String,Json)] = {
    def below(node: Json,relation: String): List[(String,Json)] = {
      val here=node.hcursor.get[String]("Subplan Name").toOption.filter(_.startsWith("CTE ")).fold(relation)(_.stripPrefix("CTE "))
      (here,node) :: node.hcursor.downField("Plans").values.toList.flatten.flatMap(below(_,here))
    }
    below(Wire.parse(plan).asArray.get.head.hcursor.downField("Plan").focus.get,"")
  }
  /** How often an executed plan probed the lineage's segments, by the WITH relation in whose plan the probe stands
    * (a relation whose plan has a probe that never ran: 0). */
  def probes(plan: String): Map[String,Long] = placed(plan).filter(_._2.hcursor.get[String]("Relation Name").toOption.contains("ch_lineage_segments"))
    .groupMapReduce(_._1)((_,node) => math.round(node.hcursor.get[Double]("Actual Loops").toOption.get))(_+_)
  /** The rows an executed plan sorted to number them, by the WITH relation in whose plan the numbering stands: what
    * went into the sort below each window aggregate (into the aggregate itself where no sort stands below it). */
  def numbered(plan: String): Map[String,Long] = placed(plan).filter(_._2.hcursor.get[String]("Node Type").toOption.contains("WindowAgg")).groupMapReduce(_._1) { (_,node) =>
    def inputs(of: Json): List[Json] = of.hcursor.downField("Plans").values.toList.flatten.filterNot(_.hcursor.get[String]("Parent Relationship").toOption.exists(Set("InitPlan","SubPlan")))
    inputs(node).flatMap(input => if(input.hcursor.get[String]("Node Type").toOption.exists(_.contains("Sort"))) inputs(input) else List(input)).map(returned).sum
  }(_+_)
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
/** The cases of the statement for many matches, on a store whose configured embedding space is registered in `form`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): once for each form. */
abstract class SearchManyMatchesCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=3.minutes
  private def database(run: (PostgresStore,RankedSearches) => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form) { store =>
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

  /** Leaves no entry of the word index pending. A fixture whose cases compare the rows that a scan of the word
    * index returned ends with this. The index takes new entries into a pending list first (`fastupdate`), which a
    * manual `ANALYZE` leaves and an autovacuum worker moves into the index when it next visits the table. A scan
    * that has read an entry in the list and meets it again in the index, moved there meanwhile, counts it twice
    * (the bitmap holds it once): the plan's rows of the index scan are then more than the lists that match, by
    * the worker's timing. Reproduced outside the suite on 2026-12-06 (PostgreSQL 18.7): with the list flushed
    * while the scans ran, an index scan returned 9,000 rows for 8,760 lists in 26 of 30 rounds; with the list left
    * alone, or flushed before, never. The second flush finds nothing to remove. */
  private def settled(store: PostgresStore): Unit = store.db.transaction { c =>
    Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1))
    assertEquals(Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)),Some(0L),"the word index's pending list was flushed and is not empty")
  }
  private val word="manyword"
  /** Two further words that the rows of a generated archive may hold beside the word ([[worded]]). */
  private val alsoWord="alsoword"
  private val thirdWord="thirdword"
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
    val (ranked,sent)=searches.sent(searches.index(LexicalRanking(6,2,6,RankedSearches.wide)).search("a",q,None))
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
    val page=searches.index(LexicalRanking(6,2,6,RankedSearches.wide)).search("a",q.copy(limit=2,offset=1),None)
    assertEquals((page.hits,page.total),(ranked.hits.slice(1,3),4))
    assert(sent.exists(_.contains(RankedSearches.manyMatches)),sent.mkString("\n"))
  }}

  test("specified: a session's first matching pieces are the first by their place in the session, whatever their ids") { database { (store,searches) =>
    // The ids of the pieces in the reverse order of their places, as GenerationLineageTest sets ids against places.
    val reversed=session(store,"a","many-reversed",List(holding(1,"first"),holding(2,"second"),holding(3,"third")),piece=place => new UUID(0L,3L-place))
    session(store,"a","many-other",List(holding(1,"other")))
    val ranked=searches.index(LexicalRanking(3,2,3,RankedSearches.wide)).search("a",lexical(word),None)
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
    val rankings=List(LexicalRanking(s.matching,2,s.matching,RankedSearches.wide),LexicalRanking(s.matching,2,-1,RankedSearches.wide))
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
    val ranking=LexicalRanking(6,2,6,RankedSearches.wide)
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
    val (ranked,sent)=searches.sent(read(searches.index(LexicalRanking(1,1,1,RankedSearches.wide))))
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
    assertEquals(read(searches.index(LexicalRanking(2,1,-1,RankedSearches.wide))),today)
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
      PostgresAdapter.registered(c,IndexProfileCatalog.current(incompatible),form)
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
    assertEquals(read(searches.index(LexicalRanking(2,1,2,RankedSearches.wide))),every)
    // Above the number the session's first matching piece is its first compatible one.
    val above=read(searches.index(LexicalRanking(1,1,1,RankedSearches.wide)))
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
    val (ranked,sent)=searches.sent(read(searches.index(LexicalRanking(best+1,best+1,best+1,RankedSearches.wide))))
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
    val index=searches.index(LexicalRanking(6,2,6,RankedSearches.wide))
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
      assertEquals(ranked(index.pageStatement(index.statement("a",q,vector,searches.stored(q)),q)),s.matching.toLong,q.mode.toString)
      assertEquals(ranked(index.pageStatement(index.statement("a",q,vector,searches.stored(q),LegPass.Index,None,true),q)),picked.toLong,q.mode.toString)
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
      val dimensions=SearchPolicy.dimensions(store.config); val form=PostgresAdapter.stored(store.db,store.config); val queryVector=PostgresSearch.queryVector(form,vector.get,store.config); val space=EmbeddingSpaceDescriptor.from(store.config.embedding).id
      // The leg through the vector index, and the join by which the lexical leg reaches a candidate's vector, as the form
      // of the configured space stores vectors (SV.R10, SV.R11, SV.R26): the statement kept here is of the form `piece`,
      // and of the form `text` it differs from it in these two alone.
      val (nearest,bestVector,bestJoin)=form match {
        case StoredVector.Piece => (s"SELECT ch.id,ch.generation,ch.session_id,ch.revision,ch.embedding FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND ${IndexProfiles.compatibleSql("ch.profile")} AND $authorized$in ORDER BY ${CandidateSql.annDistance(dimensions,"ch.embedding")} LIMIT ${SearchPolicy.candidatesPerLeg}","vectors.embedding",s"JOIN ch_search_chunks vectors ON vectors.id=best.id AND vector_dims(vectors.embedding)=$dimensions")
        case kept: StoredVector.Text => (s"SELECT ch.id,ch.generation,ch.session_id,ch.revision,v.embedding FROM ${kept.nearest(s"${IndexProfiles.compatibleSql("ch.profile")} AND $authorized$in",SearchPolicy.tieBreakSql("ch."),SearchPolicy.candidatesPerLeg)}","v.embedding",kept.referred("best.id").trim)
      }
      val ann=s"ann AS MATERIALIZED(SELECT near.id,near.generation,near.session_id,near.revision,list.ordinal,list.words AS document,near.embedding FROM ($nearest) near JOIN ch_search_words list ON list.id=near.id)"
      val leg=s",lexical AS MATERIALIZED(SELECT best.id,best.generation,best.session_id,best.revision,best.ordinal,best.words AS document,$bestVector FROM (SELECT $listed,ch.words FROM ch_search_words ch WHERE ${IndexProfiles.compatibleSql("ch.profile")} AND ch.words @@ websearch_to_tsquery('english',?) AND $authorized$in ORDER BY ts_rank_cd(ch.words,websearch_to_tsquery('english',?)) DESC,${SearchPolicy.tieBreakSql("ch.")} LIMIT ${SearchPolicy.candidatesPerLeg}) best $bestJoin),candidates AS(SELECT * FROM ann UNION SELECT * FROM lexical)"
      SearchStatement(s"WITH $ann$leg,"+CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id",PostgresSearch.vectorType(form),SearchPolicy.tieBreak),
        (List[Sql.Param](space)++acl++ids++List(queryVector))++(List[Sql.Param](space,text)++acl++ids++List(text))++List[Sql.Param](text,text,queryVector),ann=true)
    }
  }

  test("specified: one count that stops one past the number chooses the statement, and a search within the number sends today's statement unchanged") { database { (store,searches) =>
    val s=sessions(store)
    val ranking=LexicalRanking(6,2,6,RankedSearches.wide)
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
      val built=index.statement("a",q,vector,searches.stored(q),pass,within)
      // The pass through the vector index is the one kept from before; the exact pass of a scope is compared as built.
      if(pass==LegPass.Index && within.isEmpty) assertEquals(built,before(store,"a",q,vector,within),s"$q $within")
      // Under a scope the statement for few matches asks a hashed set for a list row's session (unit U10): its text
      // is the one kept from before with that clause in the place of the earlier one, which stands there once, its
      // arguments are the same, and the two return the same rows.
      if(pass==LegPass.Index && within.isDefined) {
        val earlier=before(store,"a",q,vector,within)
        assertEquals(earlier.sql.sliding(scopeBefore.length).count(_==scopeBefore),1,s"$q $within")
        assertEquals(built,earlier.copy(sql=earlier.sql.replace(scopeBefore,scopeNow)),s"$q $within")
        assertEquals(searches.answered(index.pageStatement(built,q)),searches.answered(index.pageStatement(earlier,q)),s"$q $within")
        assertEquals(searches.answered(index.pageStatement(built,q))._1,1,s"$q $within")
      }
      val (result,sent)=searches.sent(index.search("a",q,within.fold(SessionScope.none)(_ => SessionScope(List(s.inner,s.tied),Nil)),vector,ReadBudget.unrestricted))
      assertEquals(sent,List(index.bound(q).sql,index.pageStatement(built,q).sql),s"$q $within")
      assertEquals(result,searches.product.search("a",q,within.fold(SessionScope.none)(_ => SessionScope(List(s.inner,s.tied),Nil)),vector,ReadBudget.unrestricted),s"$q $within")
    }
    // Above it: the count, then the statement for many matches.
    val (_,above)=searches.sent(index.search("a",lexical(word),None))
    assertEquals(above,List(index.bound(lexical(word)).sql,index.pageStatement(index.statement("a",lexical(word),None,None,LegPass.Index,None,Ranked.Placed),lexical(word)).sql))
    // A text with a phrase, and a text without an indexable part: the statement that reads every matching row, as before the index (unit U10).
    for(typed <- List(s"\"$word $word\"",s"-$word")) {
      val (_,kept)=searches.sent(index.search("a",lexical(typed),None))
      assertEquals(kept,List(index.bound(lexical(typed)).sql,index.pageStatement(index.statement("a",lexical(typed),None,None,LegPass.Index,None,true),lexical(typed)).sql),typed)
    }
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
    // In a space of the form `text` an owner's pieces of one text are one entry of the index (SV.R9): there the two
    // hidden sessions hold texts of their own, so that their pieces are twice a batch of entries as they are of rows.
    def hiddenText(n: Int,index: Int): String = form match { case SpaceForm.Piece => s"hidden piece $index"; case SpaceForm.Text => s"hidden piece $n-$index" }
    (0 until 2).foreach(n => session(store,"c",s"passes-hidden-$n",List.tabulate(hidden)(index => hiddenText(n,index)),vector=index => turned(0.002+0.08*(n*hidden+index)/(2*hidden),index*2.399)))
    val own=session(store,"a","passes-own",List(holding(1,"first"),holding(2,"second"),holding(3,"third")),vector=index => turned(0.3+0.001*index,index*2.399))
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val budget=SemanticLegBudget(1,50,10000,64,5000)
    val q=hybrid(word)
    List(LexicalRanking(2,1,2,RankedSearches.wide) -> true,LexicalRanking(3,1,3,RankedSearches.wide) -> false).foreach { (ranking,many) =>
      val index=searches.index(ranking,budget)
      val (result,sent)=searches.sent(index.search("a",q,Some(east)))
      assertEquals(sent.size,3,s"$ranking\n${sent.mkString("\n")}")
      assertEquals(sent.head,index.bound(q).sql)
      assertEquals(sent.tail,List(LegPass.Index,LegPass.Exact).map(pass => index.pageStatement(index.statement("a",q,Some(east),searches.stored(q),pass,None,if(many) Ranked.Placed else Ranked.Every),q).sql),ranking.toString)
      // A text with a phrase above the number: the statement that reads every matching row, as before the index, in both passes (unit U10).
      if(many) {
        val phrase=hybrid(s"\"$word $word\"")
        val (_,kept)=searches.sent(index.search("a",phrase,Some(east)))
        assertEquals(kept.tail,List(LegPass.Index,LegPass.Exact).map(pass => index.pageStatement(index.statement("a",phrase,Some(east),searches.stored(phrase),pass,None,true),phrase).sql),ranking.toString)
      }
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
    // A case of this fixture compares the rows a scan of the word index returned.
    settled(store)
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
    val ranking=LexicalRanking(4,1,4,RankedSearches.wide)
    val index=searches.index(ranking)
    List("\"copper bridge\"","copper-bridge").foreach { typed =>
      val q=lexical(typed)
      // Ten lists hold both words, two pieces hold the phrase: the statement for many matches, which ranks both.
      val (result,sent)=searches.sent(index.search("a",q,None))
      assertEquals(sent,List(index.bound(q).sql,index.pageStatement(index.statement("a",q,None,None,LegPass.Index,None,true),q).sql),typed)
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
      assertEquals(sent,List(bound.sql,index.pageStatement(index.statement("a",q,None,None,LegPass.Index,None,true),q).sql),typed)
      assertEquals(searches.shown(result),searches.answered(index.pageStatement(index.statement("a",q,None,None),q)),typed)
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

  // The two steps of the statement for many matches (owner decision Q89): LexicalRanking's window.

  /** The rows a published session holds of an earlier origin, arranged by hand as an incremental publication leaves
    * them (GenerationLineageTest writes whole lineages; here only what the piece test reads). The session's published
    * generation becomes version 1 of the lineage of an earlier origin, a generation of the session that is not
    * published. The pieces at the ordinals `held` become rows of that origin, held by the version through a piece
    * segment over each run of them; the other pieces stay the published generation's own. Each of `stray` (ordinal,
    * text, id) is one more row of the origin, with a search row and a list, at an ordinal outside `held` that only a
    * segment closed before the version covers: no piece of the version. */
  private def lineage(store: PostgresStore,session: UUID,held: Set[Int],stray: List[(Int,String,UUID)]=Nil): Unit = store.db.transaction { c =>
    Check(stray.forall((ordinal,_,_) => !held(ordinal)),"test","a stray row stands outside the held ordinals")
    val (published,revision,profile)=Sql.one(c,"SELECT g.id,g.revision,g.profile FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",session)(r => (r.getObject(1,classOf[UUID]),r.getInt(2),r.getString(3))).get
    val origin=UUID.randomUUID()
    Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id,lineage,lineage_version) VALUES(?,?,?,?,'ContextAwareProblems',0,?,?,0)",origin,session,revision,profile,UUID.randomUUID(),origin)
    Sql.exec(c,"UPDATE ch_generations SET lineage=?,lineage_version=1,passage_format=? WHERE id=?",origin,GenerationRows.lineageFormat,published)
    val ordinals=Sql.rows(c,"SELECT ordinal FROM ch_chunks WHERE generation=? ORDER BY ordinal",published)(_.getInt(1)).toList
    Check(held.subsetOf(ordinals.toSet),"test","the held ordinals are the session's")
    strays(c,origin,stray)
    assertEquals(Sql.exec(c,"UPDATE ch_chunks SET generation=? WHERE generation=? AND ordinal=ANY(?::int[])",origin,published,held.mkString("{",",","}")),held.size)
    // A search row and its list are labeled as their chunk; the semantic leg tests a search row by its own ordinal.
    Sql.exec(c,"UPDATE ch_search_chunks sc SET generation=ch.generation,ordinal=ch.ordinal FROM ch_chunks ch WHERE ch.id=sc.id AND sc.session_id=?",session)
    Sql.exec(c,"UPDATE ch_search_words w SET generation=sc.generation FROM ch_search_chunks sc WHERE sc.id=w.id AND w.session_id=?",session)
    def segment(from: UUID,since: Int,until: Option[Int],lo: Int,hi: Int): Unit =
      Sql.exec(c,s"INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi) VALUES(?,?,'piece',?,${until.fold("NULL")(_.toString)},0,?,0,?)",origin,from,since,lo.toLong,hi.toLong)
    /** The runs of consecutive ordinals, each as its first and the one past its last. */
    def runs(of: List[Int]): List[(Int,Int)] = of.sorted.foldLeft(List.empty[(Int,Int)]) { case ((lo,hi)::earlier,ordinal) if hi==ordinal => (lo,ordinal+1)::earlier; case (earlier,ordinal) => (ordinal,ordinal+1)::earlier }
    runs(held.toList).foreach((lo,hi) => segment(origin,0,None,lo,hi))
    runs(ordinals.filterNot(held)).foreach((lo,hi) => segment(published,1,None,lo,hi))
    runs(stray.map(_._1).distinct).foreach((lo,hi) => segment(origin,0,Some(1),lo,hi))
  }
  /** Rows of `generation` with a search row and a list each: (ordinal, text, id). */
  private def strays(c: java.sql.Connection,generation: UUID,rows: List[(Int,String,UUID)]): Unit = rows.foreach { (ordinal,text,id) =>
    val session=Sql.one(c,"SELECT session_id FROM ch_generations WHERE id=?",generation)(_.getObject(1,classOf[UUID])).get
    Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(?,?,?::jsonb,to_tsvector('english',?),?::vector,?)",id,generation,Wire.encode(Chunk.codecJson,Chunk(id,session,text,"synthetic",Nil,Nil,0.0)).noSpaces,text,east.mkString("[",",","]"),ordinal)
    assertEquals(Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE ch.id=?",id),1)
    PostgresAdapter.settled(c,Fixtures.config())
  }
  /** Rows that a session without a lineage keeps of a generation that is not its published one (a replaced
    * publication's, not yet removed), each with a search row and a list: no piece of the published generation. */
  private def replaced(store: PostgresStore,session: UUID,stray: List[(Int,String,UUID)]): Unit = store.db.transaction { c =>
    val (revision,profile)=Sql.one(c,"SELECT g.revision,g.profile FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",session)(r => (r.getInt(1),r.getString(2))).get
    val earlier=UUID.randomUUID()
    Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,'ContextAwareProblems',0,?)",earlier,session,revision,profile,UUID.randomUUID())
    strays(c,earlier,stray)
  }
  /** Labels the pieces `ids`, their search rows and their lists, with a profile of another embedding space of the
    * same dimensions, as the case of the profile test above does: the generation keeps its profile. */
  private def incompatible(store: PostgresStore,ids: List[UUID]): Unit = if(ids.nonEmpty) {
    val other=store.config.copy(embedding=store.config.embedding.copy(revision="different-space-same-dimensions"))
    store.db.transaction { c =>
      PostgresAdapter.registered(c,IndexProfileCatalog.current(other),form)
      ids.foreach(id => assertEquals((Sql.exec(c,"UPDATE ch_search_words SET profile=? WHERE id=?",other.profile,id),Sql.exec(c,"UPDATE ch_search_chunks SET profile=? WHERE id=?",other.profile,id)),(1,1)))
    }
  }
  /** The plan a statement ran by, as a search binds it (a plan made for the bound values) or as the plan PostgreSQL
    * keeps for a prepared statement once it stops planning for the values (`generic`: no value known to the planner). */
  private def ran(store: PostgresStore,statement: SearchStatement,generic: Boolean,settings: String*): String = if(!generic) explained(store,"ANALYZE",statement,settings*) else store.db.transaction { c =>
    SemanticLeg.configure(c,SemanticLegBudget.production)
    settings.foreach(Sql.exec(c,_))
    val pieces=statement.sql.split("\\?",-1)
    assertEquals(pieces.size-1,statement.args.size,"one bound value a parameter")
    def constant(value: Sql.Param): String = value match {
      case text: String => "'"+text.replace("'","''")+"'"
      case id: UUID => s"'$id'"
      case other => other.toString
    }
    Sql.exec(c,"PREPARE ch_test_many AS "+pieces.head+pieces.tail.zipWithIndex.map((piece,index) => s"$$${index+1}$piece").mkString)
    try {
      Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
      Sql.one(c,s"EXPLAIN (ANALYZE,FORMAT JSON) EXECUTE ch_test_many(${statement.args.map(constant).mkString(",")})")(_.getString(1)).get
    } finally Sql.exec(c,"DEALLOCATE ch_test_many")
  }
  /** The page statement for many matches of a search without a scope, in the pass through the vector index. */
  private def many(index: PostgresSearch,reader: String,q: SearchQuery,stored: Option[StoredVector]): SearchStatement = index.pageStatement(index.statement(reader,q,Option.when(q.mode==SearchMode.Hybrid)(east),stored,LegPass.Index,None,true),q)
  /** What `ts_rank_cd` gives a piece that holds the word `count` times and nothing else of the text: a list holds
    * every word of its text twice (as written, and as a part), and each occurrence is a cover of the weight 0.1. */
  private def density(count: Int): Double = 2*count/10.0

  test("specified: a window below 1 is refused as a configuration error") {
    List(0,-1,Int.MinValue).foreach(window => assertEquals(intercept[DomainError](LexicalRanking(1,1,1,window)).code,"config",window.toString))
    assertEquals(LexicalRanking(1,1,1,1).window,1)
  }

  /** Sessions of reader `a` for the two steps with two pieces a session and a window of three ordinals. The texts
    * name their places; a piece holds the word as often as its text says.
    *  - `finished`: three matching pieces below the window and a better one from it on.
    *  - `unfinished`: one below, the next three from the window on.
    *  - `beyond`: none below, three from the ordinal after the window's on.
    *  - `edge`: one at the last ordinal below the window, one at the window's own and one after.
    *  - `first`: its first matching piece at the window's own ordinal.
    *  - `few`: one matching piece in all.
    *  - `strayed`: at its first ordinal, beside its own piece that does not match, a matching row of an earlier
    *    origin that the published version does not hold; one own matching piece below the window, two from it on.
    *  - `kept`: one own matching piece below the window; from the window on its pieces are an earlier origin's,
    *    held by the published version. */
  private final case class Steps(finished: UUID,unfinished: UUID,beyond: UUID,edge: UUID,first: UUID,few: UUID,strayed: UUID,kept: UUID)
  private def steps(store: PostgresStore): Steps = {
    val finished=session(store,"a","steps-finished",List(holding(1,"finished 0"),holding(2,"finished 1"),holding(4,"finished 2"),holding(5,"finished 3")))
    val unfinished=session(store,"a","steps-unfinished",List("nothing 0",holding(1,"unfinished 1"),"nothing 2",holding(3,"unfinished 3"),holding(4,"unfinished 4"),holding(5,"unfinished 5")))
    val beyond=session(store,"a","steps-beyond",List("nothing 0","nothing 1","nothing 2","nothing 3",holding(1,"beyond 4"),holding(2,"beyond 5"),holding(3,"beyond 6")))
    val edge=session(store,"a","steps-edge",List("nothing 0","nothing 1",holding(1,"edge 2"),holding(2,"edge 3"),holding(3,"edge 4")))
    val first=session(store,"a","steps-first",List("nothing 0","nothing 1","nothing 2",holding(1,"first 3"),holding(3,"first 4"),holding(5,"first 5")))
    val few=session(store,"a","steps-few",List("nothing 0",holding(2,"few 1")))
    val strayed=session(store,"a","steps-strayed",List("nothing 0",holding(1,"strayed 1"),"nothing 2",holding(2,"strayed 3"),holding(3,"strayed 4")))
    lineage(store,strayed,Set.empty,List((0,holding(6,"strayed stray 0"),UUID.randomUUID())))
    val kept=session(store,"a","steps-kept",List("nothing 0","nothing 1",holding(1,"kept 2"),holding(3,"kept 3"),holding(4,"kept 4")))
    lineage(store,kept,Set(3,4))
    Steps(finished,unfinished,beyond,edge,first,few,strayed,kept)
  }

  test("specified: a session is finished by its matches below the window, and only an unfinished session is read beyond it") { database { (store,searches) =>
    val s=steps(store)
    /** The piece that represents each session and its score. */
    def represented(result: SearchResult): Map[UUID,(String,Double)] = result.hits.map(hit => hit.session.id -> (hit.chunks.head.text,hit.score)).toMap
    def answer(pieces: Int,window: Int): Map[UUID,(String,Double)] = {
      val result=searches.index(LexicalRanking(0,pieces,-1,window)).search("a",lexical(word),None)
      assertEquals((result.total,result.hits.size),(8,8),s"$pieces a session, window $window")
      represented(result)
    }
    def piece(count: Int,place: String): (String,Double) = (holding(count,place),density(count))
    // Two pieces a session, a window of three ordinals.
    val two=Map(
      // Finished by its first two below the window: neither its third there nor its better piece beyond is one of its first two.
      s.finished -> piece(2,"finished 1"),
      // One below the window, then the first one from the window on, and none after it.
      s.unfinished -> piece(3,"unfinished 3"),
      // None below: its first two from the window on.
      s.beyond -> piece(2,"beyond 5"),
      // The last ordinal below the window is of the first step and the window's own of the second: each once.
      s.edge -> piece(2,"edge 3"),
      // The window's own ordinal is taken once, by the second step, and the piece after it is the second.
      s.first -> piece(3,"first 4"),
      // Fewer than two in all: all of them.
      s.few -> piece(2,"few 1"),
      // The row that the published version does not hold is none of the first two, below the window or not.
      s.strayed -> piece(2,"strayed 3"),
      // A piece from the window on that an earlier origin holds is a piece as any other.
      s.kept -> piece(3,"kept 3"))
    assertEquals(answer(2,3),two)
    // The same sessions under every other window: what is below it changes, the first two do not.
    (List(1,2,4,5,6,7,8)++List(SearchPolicy.rankedWindow,RankedSearches.wide)).foreach(window => assertEquals(answer(2,window),two,s"window $window"))
    // One piece a session, and three: the first, and the best of the first three.
    val one=Map(s.finished -> piece(1,"finished 0"),s.unfinished -> piece(1,"unfinished 1"),s.beyond -> piece(1,"beyond 4"),s.edge -> piece(1,"edge 2"),s.first -> piece(1,"first 3"),
      s.few -> piece(2,"few 1"),s.strayed -> piece(1,"strayed 1"),s.kept -> piece(1,"kept 2"))
    val three=Map(s.finished -> piece(4,"finished 2"),s.unfinished -> piece(4,"unfinished 4"),s.beyond -> piece(3,"beyond 6"),s.edge -> piece(3,"edge 4"),s.first -> piece(5,"first 5"),
      s.few -> piece(2,"few 1"),s.strayed -> piece(3,"strayed 4"),s.kept -> piece(4,"kept 4"))
    List(1,2,3,4,5,RankedSearches.wide).foreach { window =>
      assertEquals(answer(1,window),one,s"one a session, window $window")
      assertEquals(answer(3,window),three,s"three a session, window $window")
    }
    // 24 pieces match; the stray row, a twenty-fifth matching row, is none of them. With 24 ranked whole a session
    // is represented by its best piece, with 23 by the best of its first two.
    val whole=represented(searches.index(LexicalRanking(24,2,-1,3)).search("a",lexical(word),None))
    assertEquals(whole,Map(s.finished -> piece(5,"finished 3"),s.unfinished -> piece(5,"unfinished 5"),s.beyond -> piece(3,"beyond 6"),s.edge -> piece(3,"edge 4"),s.first -> piece(5,"first 5"),
      s.few -> piece(2,"few 1"),s.strayed -> piece(3,"strayed 4"),s.kept -> piece(4,"kept 4")))
    assertEquals(represented(searches.index(LexicalRanking(23,2,-1,3)).search("a",lexical(word),None)),two)
    assertEquals(represented(searches.product.search("a",lexical(word),None)),whole)
  }}

  /** Reader `a`'s matching rows for the count of the pieces: `plain` has three own pieces; `grown` two own pieces,
    * then three pieces that its published version holds of an earlier origin, and two rows of that origin at its
    * first two ordinals that the version does not hold. 5 own rows, 5 of another generation, 10 in all, 8 of them
    * pieces. Another owner's session has four more matching rows, which reader `a` may not read. */
  private final case class Counted(plain: UUID,grown: UUID) {
    val (own,other,pieces)=(5,5,8)
    /** By every piece, and by the first two pieces of each session (two below a window of two ordinals). */
    val whole=Map(plain -> holding(3,"plain 2"),grown -> holding(5,"grown 4"))
    val byTwo=Map(plain -> holding(2,"plain 1"),grown -> holding(2,"grown 1"))
  }
  private def counted(store: PostgresStore): Counted = {
    val plain=session(store,"a","count-plain",List(holding(1,"plain 0"),holding(2,"plain 1"),holding(3,"plain 2")))
    val grown=session(store,"a","count-grown",List(holding(1,"grown 0"),holding(2,"grown 1"),holding(3,"grown 2"),holding(4,"grown 3"),holding(5,"grown 4")))
    lineage(store,grown,Set(2,3,4),List((0,holding(6,"grown stray 0"),UUID.randomUUID()),(1,holding(6,"grown stray 1"),UUID.randomUUID())))
    session(store,"c","count-private",List.tabulate(4)(place => holding(6,s"private $place")))
    Counted(plain,grown)
  }
  /** Of an executed plan of the statement for many matches: how often the lineage's segments were probed, by the
    * relation of the probe (`whole`: every row of another generation, for the count or for a search that ranks
    * every piece; `head` and `picked`: the rows the first and the second step take), and how often the pieces were
    * counted (the scan of `whole` in `many`). */
  private def work(plan: String): (Map[String,Long],Long) =
    (RankedSearches.probes(plan).view.filterKeys(Set("whole","head","picked")).toMap,RankedSearches.placed(plan).collect { case ("many",node) if node.hcursor.get[String]("CTE Name").toOption.contains("whole") => math.round(node.hcursor.get[Double]("Actual Loops").toOption.get) }.sum)
  private val plans=List(false,true)

  test("specified: more own rows than a search ranks: the pieces are not counted, and no row is tested for the count") { database { (store,searches) =>
    val s=counted(store)
    // 5 own rows, 4 ranked whole: two a session, a window of two ordinals. Each session has two own pieces below the
    // window and is finished there. A statement that counted the pieces would probe the segments for all 5 rows of
    // another generation; the first step probes for the two below the window, and the second step has no session.
    val index=searches.index(LexicalRanking(s.own-1,2,-1,2))
    val result=index.search("a",lexical(word),None)
    assertEquals((pieces(result),result.total),(s.byTwo,2))
    for(q <- List(lexical(word),hybrid(word)); generic <- plans)
      assertEquals(work(ran(store,many(index,"a",q,searches.stored(q)),generic)),(Map("whole" -> 0L,"head" -> 2L,"picked" -> 0L),0L),s"${q.mode}, generic plan $generic")
    assertEquals(searches.answered(many(index,"a",hybrid(word),searches.stored(hybrid(word)))),searches.answered(searches.product.pageStatement(searches.manyBefore("a",hybrid(word),Some(east),None,LexicalRanking(s.own-1,2,-1,RankedSearches.wide)),hybrid(word))))
  }}

  test("specified: no more rows of both kinds than a search ranks: every piece is ranked, the pieces are not counted, and a row of another generation is tested once") { database { (store,searches) =>
    val s=counted(store)
    val today=searches.product.search("a",lexical(word),None)
    assertEquals(pieces(today),s.whole)
    // 10 rows of both kinds: with 10 ranked whole, and with more, the pieces number no more whatever a test says.
    List(s.own+s.other,s.own+s.other+1,SearchPolicy.rankedPieces).foreach { ranked =>
      val index=searches.index(LexicalRanking(ranked,2,-1,2))
      assertEquals(index.search("a",lexical(word),None),today,s"$ranked ranked whole")
      for(q <- List(lexical(word),hybrid(word)); generic <- plans)
        assertEquals(work(ran(store,many(index,"a",q,searches.stored(q)),generic)),(Map("whole" -> s.other.toLong,"head" -> 0L,"picked" -> 0L),0L),s"$ranked ranked whole, ${q.mode}, generic plan $generic")
      assertEquals(index.search("a",hybrid(word),Some(east)),searches.product.search("a",hybrid(word),Some(east)),s"$ranked ranked whole")
    }
  }}

  test("specified: between the two the pieces are counted exactly, each row of another generation tested once: rows that a version holds count, rows that no version holds do not") { database { (store,searches) =>
    val s=counted(store)
    val today=searches.product.search("a",lexical(word),None)
    // 5 own rows and 10 in all: from 5 to 9 ranked whole only the count of the pieces decides. They are 8: the three
    // rows that the version holds are pieces, the two that it does not hold are none.
    List(s.own -> s.byTwo,s.pieces-2 -> s.byTwo,s.pieces-1 -> s.byTwo,s.pieces -> s.whole,s.pieces+1 -> s.whole).foreach { (ranked,represented) =>
      val index=searches.index(LexicalRanking(ranked,2,-1,2))
      val result=index.search("a",lexical(word),None)
      assertEquals((pieces(result),result.total),(represented,2),s"$ranked ranked whole")
      if(represented==s.whole) assertEquals(result,today,s"$ranked ranked whole")
      // The count probes the segments for the 5 rows of another generation, once each; neither step, which take the
      // pieces from the counted ones, nor the ranking of every piece probes for a row again.
      for(q <- List(lexical(word),hybrid(word)); generic <- plans)
        assertEquals(work(ran(store,many(index,"a",q,searches.stored(q)),generic)),(Map("whole" -> s.other.toLong,"head" -> 0L,"picked" -> 0L),1L),s"$ranked ranked whole, ${q.mode}, generic plan $generic")
      assertEquals(searches.answered(many(index,"a",hybrid(word),searches.stored(hybrid(word)))),searches.answered(searches.product.pageStatement(searches.manyBefore("a",hybrid(word),Some(east),None,LexicalRanking(ranked,2,-1,RankedSearches.wide)),hybrid(word))),s"$ranked ranked whole")
    }
  }}

  /** Reader `a`'s sessions for what the two steps must not read, with two pieces a session and a window of three
    * ordinals. `done` has three own matching pieces below the window and five from it on that its version holds of
    * an earlier origin; `open` one own below and three held from the window on; `mixed` two own below, beside them a
    * matching row that its version does not hold, and two held from the window on; `late` three own from the window
    * on. 20 matching rows: 9 own, 11 of another generation; 19 pieces. */
  private final case class Probed(done: UUID,open: UUID,mixed: UUID,late: UUID) {
    val (matching,own,pieces)=(20,9,19)
    /** The pieces below the window (`done` 3, `open` 1, `mixed` 2), and from it on those of the sessions with fewer
      * than two below it (`open` 3, `late` 3). */
    val (below,beyond)=(6,6)
    /** What the first step picks of the pieces below the window, two a session (`done` 2, `open` 1, `mixed` 2):
      * numbered again with the second step's rows, for each session's first two of both. */
    val first=5
    /** The rows of another generation that a step takes: `mixed`'s stray row below the window, and `open`'s three
      * from it on. The 7 others are rows from the window on of the two sessions that the first step finished. */
    val (probedBelow,probedBeyond)=(1,3)
    val byTwo=Map(done -> holding(2,"done 1"),open -> holding(3,"open 3"),mixed -> holding(2,"mixed 1"),late -> holding(2,"late 4"))
    /** By every piece of a session. */
    val whole=Map(done -> holding(8,"done 7"),open -> holding(5,"open 5"),mixed -> holding(5,"mixed 4"),late -> holding(3,"late 5"))
  }
  private def probed(store: PostgresStore): Probed = {
    val done=session(store,"a","probe-done",List.tabulate(8)(place => holding(place+1,s"done $place")))
    lineage(store,done,Set(3,4,5,6,7))
    val open=session(store,"a","probe-open",List(holding(1,"open 0"),"nothing 1","nothing 2",holding(3,"open 3"),holding(4,"open 4"),holding(5,"open 5")))
    lineage(store,open,Set(3,4,5))
    val mixed=session(store,"a","probe-mixed",List(holding(1,"mixed 0"),holding(2,"mixed 1"),"nothing 2",holding(4,"mixed 3"),holding(5,"mixed 4")))
    lineage(store,mixed,Set(3,4),List((2,holding(6,"mixed stray 2"),UUID.randomUUID())))
    val late=session(store,"a","probe-late",List("nothing 0","nothing 1","nothing 2",holding(1,"late 3"),holding(2,"late 4"),holding(3,"late 5")))
    // The cases that take this fixture read plans whose shape follows from the planner's estimates of these few rows:
    // which side of the one join inside `matched` is read once. The estimates are to be of these rows. Without this
    // they are of an earlier case's rows (the ANALYZE of the case of the two passes; TRUNCATE keeps the column
    // statistics) until autovacuum analyzes again, once a minute, and a case passed or failed by that timing.
    // And a case of this fixture compares the rows a scan of the word index returned.
    settled(store)
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    Probed(done,open,mixed,late)
  }

  test("specified: the statement for many matches asks the word index once, whatever it then takes of the answer") { database { (store,searches) =>
    val s=probed(store)
    assertEquals(lists(store,"words @@ websearch_to_tsquery('english',?)",WordRule.websearch(word)),s.matching)
    // Meant to catch a statement whose steps each match the text themselves (a scan of the index for the rows
    // below the window, one for those from it on, one for the count). In each of the ways the pieces are counted:
    // by the own rows, exactly, and not at all.
    for(ranked <- List(0,s.own,s.matching); window <- List(3,RankedSearches.wide); q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val index=searches.index(LexicalRanking(ranked,2,-1,window))
      val clue=s"$ranked ranked whole, window $window, ${q.mode}, generic plan $generic"
      // As on an archive of size, where the lists are not read whole.
      val nodes=RankedSearches.nodes(ran(store,many(index,"a",q,searches.stored(q)),generic,"SET LOCAL enable_seqscan = off"))
      val asked=nodes.filter(_.hcursor.get[String]("Index Name").toOption.contains(Database.wordIndex))
      assertEquals(asked.map(node => (node.hcursor.get[String]("Node Type").toOption,node.hcursor.get[Double]("Actual Loops").toOption,RankedSearches.returned(node))),List((Some("Bitmap Index Scan"),Some(1.0),s.matching.toLong)),clue)
      // Every other read of the lists is of one list by its key: a picked piece's, or a nearest piece's in hybrid.
      val (keyed,other)=nodes.filter(_.hcursor.get[String]("Relation Name").toOption.contains("ch_search_words")).partition(_.hcursor.get[String]("Index Name").toOption.contains("ch_search_words_pkey"))
      assert(keyed.nonEmpty,clue)
      assertEquals(other.map(node => (node.hcursor.get[String]("Node Type").toOption,RankedSearches.returned(node))),List((Some("Bitmap Heap Scan"),s.matching.toLong)),clue)
      // Hybrid's profile test: the profiles of the configured space are selected once a statement, not once a row.
      val profiles=RankedSearches.placed(ran(store,many(index,"a",q,searches.stored(q)),generic)).collect { case ("matched",node) if node.hcursor.get[String]("Alias").toOption.contains("known") => node.hcursor.get[Double]("Actual Loops").toOption.get }
      assertEquals(profiles,if(q.mode==SearchMode.Hybrid) List(1.0) else Nil,clue)
    }
  }}

  test("specified: the statement for many matches sorts and numbers the pieces below the window and those of the unfinished sessions from it on, not every matching piece") { database { (store,searches) =>
    val s=probed(store)
    assert(s.below+s.beyond<s.pieces && s.first+s.beyond<s.pieces)
    // Meant to catch a statement that numbers every matching piece (the one before the two steps: 19 rows in one
    // sort), and a second step that takes the rows from the window on of every session (13 of them in its sort).
    // The second numbering holds what the first step picked beside the second step's rows (corrections 1 of the
    // unit: a session's first two of both together; before them it held the second step's rows alone).
    // By the own rows (no piece counted), and with the pieces counted (9 own rows, 19 pieces).
    for(ranked <- List(0,s.own,s.pieces-1); q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val index=searches.index(LexicalRanking(ranked,2,-1,3))
      val sorted=RankedSearches.numbered(ran(store,many(index,"a",q,searches.stored(q)),generic))
      assertEquals((sorted.get("head"),sorted.get("picked")),(Some(s.below.toLong),Some(s.first.toLong+s.beyond)),s"$ranked ranked whole, ${q.mode}, generic plan $generic")
      // No other relation of a lexical statement numbers anything; hybrid numbers its candidates for the two ranks.
      if(q.mode==SearchMode.Lexical) assertEquals(sorted.keySet,Set("head","picked"),s"$ranked ranked whole, generic plan $generic")
    }
    val result=searches.index(LexicalRanking(0,2,-1,3)).search("a",lexical(word),None)
    assertEquals((pieces(result),result.total),(s.byTwo,4))
    // Every piece ranked: nothing is numbered.
    val whole=RankedSearches.numbered(ran(store,many(searches.index(LexicalRanking(s.pieces,2,-1,3)),"a",lexical(word),None),false))
    assertEquals((whole.get("head"),whole.get("picked")),(Some(0L),Some(0L)))
  }}

  test("specified: the statement for many matches tests no row from the window on of a session that its first step finished") { database { (store,searches) =>
    val s=probed(store)
    // Meant to catch a second step that tests a row before it knows the row's session unfinished (10 probes from
    // the window on), and a count of the pieces that is made although the own rows decide (11 probes for it).
    for(q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val index=searches.index(LexicalRanking(s.own-1,2,-1,3))
      assertEquals(work(ran(store,many(index,"a",q,searches.stored(q)),generic)),(Map("whole" -> 0L,"head" -> s.probedBelow.toLong,"picked" -> s.probedBeyond.toLong),0L),s"${q.mode}, generic plan $generic")
    }
    val result=searches.index(LexicalRanking(s.own-1,2,-1,3)).search("a",lexical(word),None)
    assertEquals((pieces(result),result.total),(s.byTwo,4))
    // The window above every ordinal: the first step takes every row and tests the 11 of another generation, as the
    // statement before the two steps did.
    val index=searches.index(LexicalRanking(s.own-1,2,-1,RankedSearches.wide))
    assertEquals(work(ran(store,many(index,"a",lexical(word),None),false)),(Map("whole" -> 0L,"head" -> (s.matching-s.own).toLong,"picked" -> 0L),0L))
    assertEquals(pieces(index.search("a",lexical(word),None)),s.byTwo)
  }}

  test("specified: after its one read of the lists the statement for many matches joins nothing, and asks a hashed set whether a session is unfinished") { database { (store,searches) =>
    val s=probed(store)
    // Meant to catch a step that joins the matching rows with the corpus or with the unfinished sessions, and a
    // membership that the planner may make a join. The planner knows no word's frequency and estimates a few rows
    // where millions match: a join's method would be chosen by that estimate, and nothing here is to depend on it.
    // In each of the ways the pieces are counted, and with every piece ranked.
    val steps=Set("whole","many","head","unfinished","picked")
    val member="""ANY \(\(*[\w.]+ = \((hashed )?SubPlan""".r
    // The planner hashes the set while its estimate of the unfinished sessions, 40 bytes each, fits the hash memory
    // (`work_mem` times `hash_mem_multiplier`): pinned here to a `work_mem` of 64 MB, under which it hashes up to
    // an estimate of 3,355,443 sessions, and to PostgreSQL's default, 209,715 (measured on PostgreSQL 18.7).
    val memory=List("64 MB of" -> List("SET LOCAL work_mem = '64MB'","SET LOCAL hash_mem_multiplier = 2"),"the default" -> List("SET LOCAL work_mem = '4MB'","SET LOCAL hash_mem_multiplier = 2"))
    for((budget,settings) <- memory; ranked <- List(0,s.own,s.pieces,s.matching); window <- List(3,RankedSearches.wide); q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val clue=s"$budget memory, $ranked ranked whole, window $window, ${q.mode}, generic plan $generic"
      val nodes=RankedSearches.placed(ran(store,many(searches.index(LexicalRanking(ranked,2,-1,window)),"a",q,searches.stored(q)),generic,settings*)).collect { case (relation,node) if steps(relation) => node }
      assertEquals(nodes.flatMap(_.hcursor.get[String]("Node Type").toOption).filter(kind => kind.contains("Join") || kind.contains("Nested Loop")),Nil,clue)
      // The second step's two sources ask for the session, each of a hashed set; nothing else is asked of a set.
      val asked=nodes.flatMap(_.hcursor.get[String]("Filter").toOption).flatMap(member.findAllMatchIn)
      assertEquals(asked.map(_.group(1)),List.fill(2)("hashed "),clue)
    }
  }}

  test("specified: what the statement for many matches builds does not grow with the number of pieces a session: with 100,000 a session no node of its steps returns more rows than the reader has matching rows and sessions") { database { (store,searches) =>
    val s=probed(store)
    session(store,"a","probe-bare",List("nothing 0","nothing 1"))
    // Meant to catch a relation whose size is the number itself (a set of the places a session has left, a row a
    // place: 100,000 rows a session, also for the session without a match). The bound: the reader's 20 matching
    // rows and 5 sessions together; a step reads matching rows, and sessions to know the unfinished ones.
    val bound=s.matching+5L
    val steps=Set("whole","many","head","unfinished","picked")
    for(window <- List(1,3); q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val index=searches.index(LexicalRanking(0,100000,-1,window))
      val returned=RankedSearches.placed(ran(store,many(index,"a",q,searches.stored(q)),generic)).collect { case (relation,node) if steps(relation) => RankedSearches.returned(node) }
      assert(returned.nonEmpty && returned.max<=bound,s"window $window, ${q.mode}, generic plan $generic: a node returned ${returned.max} rows, more than $bound")
    }
    // No session has that many pieces: each is ranked by all it has.
    List(1,3,RankedSearches.wide).foreach { window =>
      val result=searches.index(LexicalRanking(0,100000,-1,window)).search("a",lexical(word),None)
      assertEquals((pieces(result),result.total),(s.whole,4),s"window $window")
    }
  }}

  test("specified: with the largest number of pieces a session the statement for many matches answers as the statement before the two steps, under every window") { database { (store,searches) =>
    // The reader's one session with the word, at the ordinals 0 and 1; a session without it; another owner's.
    val two=session(store,"a","largest-two",List(holding(1,"two 0"),holding(3,"two 1"),"nothing 2"))
    session(store,"a","largest-bare",List("nothing 0"))
    session(store,"c","largest-private",List(holding(4,"private 0")))
    val q=lexical(word)
    // Every piece is among a session's first 2,147,483,647: the session is represented by its best piece.
    val before=searches.answered(searches.product.pageStatement(searches.manyBefore("a",q,None,None,LexicalRanking(0,Int.MaxValue,-1,RankedSearches.wide)),q))
    assertEquals(before._1,1)
    (RankedSearches.windows(1):+Int.MaxValue-1).foreach { window =>
      val result=searches.index(LexicalRanking(0,Int.MaxValue,-1,window)).search("a",q,None)
      assertEquals(searches.shown(result),before,s"window $window")
      assertEquals((pieces(result),result.hits.map(_.score),result.total),(Map(two -> holding(3,"two 1")),List(density(3)),1),s"window $window")
    }
    assertEquals(searches.index(LexicalRanking(0,Int.MaxValue,-1,1)).search("a",q,None),searches.product.search("a",q,None))
    // Hybrid's leg alike, and the sessions of the two steps with their strayed and kept rows.
    searches.unchanged("a",hybrid(word),Nil,Some(east))(List((0,Int.MaxValue)),RankedSearches.windows(1))
    val s=steps(store)
    for(mode <- List(SearchMode.Lexical,SearchMode.Hybrid))
      searches.unchanged("a",SearchQuery(word,mode,unfiltered,100,0),Nil,Option.when(mode==SearchMode.Hybrid)(east))(List((0,Int.MaxValue),(0,Int.MaxValue-1),(23,Int.MaxValue),(24,Int.MaxValue)),RankedSearches.windows(3))
    val whole=searches.index(LexicalRanking(0,Int.MaxValue,-1,3)).search("a",q,None)
    assertEquals((pieces(whole)(s.finished),pieces(whole)(s.strayed),pieces(whole)(s.kept),whole.total),(holding(5,"finished 3"),holding(3,"strayed 4"),holding(4,"kept 4"),9))
  }}

  test("specified: with two steps the lists of the pieces that neither step picks are not ranked") { database { (store,searches) =>
    val s=probed(store)
    val index=searches.index(LexicalRanking(0,2,-1,3))
    // Meant to catch a statement that carries or reads the lists of the rows it sorts (12 of them), or of every
    // matching row (20): two pieces of each of the four sessions are picked.
    List(lexical(word) -> None,hybrid(word) -> Some(east)).foreach { (q,vector) =>
      val plan=explained(store,"ANALYZE,VERBOSE",index.pageStatement(index.statement("a",q,vector,searches.stored(q),LegPass.Index,None,true),q))
      val computing=RankedSearches.nodes(plan).filter(_.hcursor.get[List[String]]("Output").toOption.exists(_.exists(_.startsWith("ts_rank_cd("))))
      assert(computing.nonEmpty,plan)
      assertEquals(computing.map(RankedSearches.returned).sum,2L*s.byTwo.size,q.mode.toString)
    }
  }}

  /** A list row of a generated session: its place, how often it holds the word (0: it does not match), how the
    * session keeps it (`Own`: a row of the published generation; `Held`: a row of an earlier origin that the published
    * version holds; `Stray`: a row of another generation that the published one does not hold, no piece), and whether
    * its profile is of the configured space. */
  private enum Kept { case Own,Held,Stray }
  private final case class Listed(id: UUID,ordinal: Int,count: Int,kept: Kept,compatible: Boolean=true,also: Boolean=false,third: Boolean=false)
  /** A generated session: `lineage`, its published generation is a version of a lineage ([[lineage]]); else a
    * stray row is a replaced generation's ([[replaced]]). */
  private final case class Planned(name: String,owner: String,project: Option[String],lineage: Boolean,rows: List[Listed]) {
    def text(row: Listed): String = (if(row.count>0) holding(row.count,s"$name at ${row.ordinal}") else s"nothing $name at ${row.ordinal}")+(if(row.also) s" $alsoWord" else "")+(if(row.third) s" $thirdWord" else "")
    /** The matching pieces a search can return, in the order of their places (`profiles`: those of a compatible profile, as hybrid's leg takes them). */
    def matching(profiles: Boolean): List[Listed] = rows.filter(row => row.kept!=Kept.Stray && row.count>0 && (row.compatible || !profiles)).sortBy(_.ordinal)
  }
  /** A generated archive for `pieces` a session and a window of `window` ordinals: by name, a session for each
    * sentence of the two steps, and sessions of any shape. */
  private final case class Archive(seed: Long,pieces: Int,window: Int,planned: List[Planned]) {
    def apply(name: String): Planned = planned.find(_.name==name).get
  }
  private def generated(seed: Long): Archive = {
    val random=new scala.util.Random(seed)
    val pieces=2+random.nextInt(2); val window=4+random.nextInt(3)
    def id(): UUID = new UUID(random.nextLong(),random.nextLong())
    def some(): Int = 1+random.nextInt(4)
    /** `count` different ordinals from `from` to below `until`, each with the word some times. */
    def below(count: Int,from: Int=0,until: Int=window): Map[Int,Int] = random.shuffle((from until until).toList).take(count).map(_ -> some()).toMap
    def rows(length: Int,counts: Map[Int,Int],kept: Int => Kept=_ => Kept.Own): List[Listed] = List.tabulate(length)(ordinal => Listed(id(),ordinal,counts.getOrElse(ordinal,0),kept(ordinal)))
    def stray(ordinal: Int,count: Int): Listed = Listed(id(),ordinal,count,Kept.Stray)
    val alpha=Some("alpha")
    val designed=List(
      // Exactly `pieces` matches below the window, and better ones from it on.
      Planned("exact","a",alpha,false,rows(window+4,below(pieces)++Map(window+1 -> 5,window+3 -> 6))),
      // One fewer below it, the last of them at the last ordinal below the window; then one at the window's own ordinal and more after.
      Planned("short","a",alpha,false,rows(window+5,below(pieces-2,0,window-1)++Map(window-1 -> some(),window -> 5,window+2 -> 6,window+3 -> some()))),
      // None below it.
      Planned("beyond","a",alpha,false,rows(window+6,Map(window+1 -> some(),window+2 -> some(),window+3 -> 5,window+5 -> 6))),
      // Fewer than `pieces` in all.
      Planned("few","a",None,false,rows(window+3,(if(pieces>2) below(pieces-2) else Map.empty[Int,Int])++Map(window+2 -> some()))),
      // Own pieces below the window, an earlier origin's from it on; and the reverse.
      Planned("held beyond","a",alpha,true,rows(window+4,below(pieces-1)++Map(window -> some(),window+1 -> 5,window+2 -> 6),ordinal => if(ordinal<window) Kept.Own else Kept.Held)),
      Planned("held below","a",alpha,true,rows(window+4,below(pieces-1)++Map(window+1 -> 5,window+2 -> 6),ordinal => if(ordinal<window) Kept.Held else Kept.Own)),
      // Rows that the published version does not hold, with the word most often: before the session's first matching
      // piece, and at the window's own ordinal before its first matching piece from the window on.
      Planned("stray","a",alpha,true,rows(window+4,below(pieces-1,1)++Map(window+1 -> some(),window+2 -> some())):+stray(0,6):+stray(window,6)),
      // The same below the window in a session without a lineage.
      Planned("replaced","a",None,false,rows(window+2,below(pieces-1,1)++Map(window+1 -> some())):+stray(0,6)),
      // Another owner's, which reader `a` may not read.
      Planned("private","c",alpha,false,rows(3,Map(0 -> 6,1 -> 6,2 -> 6))),
      // A matching piece of a profile of another space below the window, with the word most often: lexical mode
      // ranks it as any piece, hybrid's leg does not take it and the session is one short below the window.
      Planned("profile","a",alpha,false,rows(window+4,below(pieces-1,1)++Map(window+1 -> 5,window+2 -> some())).map(row => if(row.ordinal==0) row.copy(count=6,compatible=false) else row)),
      // Of another project.
      Planned("elsewhere","a",Some("beta"),false,rows(4,Map(0 -> some(),2 -> some(),3 -> some()))),
      // Longer than the product's window, with matches on both sides of it.
      Planned("long","a",alpha,false,rows(SearchPolicy.rankedWindow+6,Map(1 -> some(),SearchPolicy.rankedWindow-1 -> some(),SearchPolicy.rankedWindow -> 5,SearchPolicy.rankedWindow+2 -> 6,SearchPolicy.rankedWindow+5 -> some()))))
    val any=List.tabulate(5) { index =>
      val length=1+random.nextInt(2*window)
      val counts=(0 until length).filter(_ => random.nextBoolean()).map(_ -> some()).toMap
      val lineage=random.nextBoolean()
      val (from,until)={ val a=random.nextInt(length+1); val b=random.nextInt(length+1); (math.min(a,b),math.max(a,b)) }
      val own=rows(length,counts,ordinal => if(lineage && ordinal>=from && ordinal<until) Kept.Held else Kept.Own)
      val free=(0 until length).filterNot(ordinal => lineage && ordinal>=from && ordinal<until).toList
      Planned(s"any $index","a",List(alpha,alpha,None)(random.nextInt(3)),lineage,own++random.shuffle(free).take(random.nextInt(3)).map(stray(_,some())))
    }
    Archive(seed,pieces,window,designed++any)
  }
  /** Stores a generated archive; the sessions' ids by their names. */
  private def stored(store: PostgresStore,archive: Archive): Map[String,UUID] = archive.planned.map { planned =>
    val own=planned.rows.filter(_.kept!=Kept.Stray).sortBy(_.ordinal)
    assertEquals(own.map(_.ordinal),own.indices.toList,planned.name)
    val id=session(store,planned.owner,s"generated-${planned.name.replace(' ','-')}",own.map(planned.text),plain.copy(project=planned.project),piece=place => own(place).id)
    val stray=planned.rows.filter(_.kept==Kept.Stray).map(row => (row.ordinal,planned.text(row),row.id))
    if(planned.lineage) lineage(store,id,own.filter(_.kept==Kept.Held).map(_.ordinal).toSet,stray) else if(stray.nonEmpty) replaced(store,id,stray)
    incompatible(store,planned.rows.filterNot(_.compatible).map(_.id))
    planned.name -> id
  }.toMap

  List(20261206L,89L,7L).foreach { seed =>
    test(s"specified: the window changes no answer: a generated archive (seed $seed)") { database { (store,searches) =>
      val archive=generated(seed)
      val (pieces,window)=(archive.pieces,archive.window)
      val clue=s"seed $seed, $pieces a session, a window of $window"
      // What the archive holds by construction, for these two numbers.
      def below(name: String): Int = archive(name).matching(false).count(_.ordinal<window)
      def beyond(name: String): Int = archive(name).matching(false).count(_.ordinal>=window)
      def matches(name: String,ordinal: Int,kept: Kept): Boolean = archive(name).rows.exists(row => row.ordinal==ordinal && row.count>0 && row.kept==kept)
      assert(below("exact")==pieces && beyond("exact")>=1,clue)
      assert(below("short")==pieces-1 && beyond("short")>=2 && matches("short",window-1,Kept.Own) && matches("short",window,Kept.Own),clue)
      assert(below("beyond")==0 && beyond("beyond")>pieces,clue)
      assert(below("few")+beyond("few")>=1 && below("few")+beyond("few")<pieces,clue)
      assert(below("held beyond")==pieces-1 && beyond("held beyond")>=2 && archive("held beyond").rows.forall(row => row.kept==(if(row.ordinal<window) Kept.Own else Kept.Held)),clue)
      assert(below("held below")==pieces-1 && beyond("held below")>=2 && archive("held below").rows.forall(row => row.kept==(if(row.ordinal<window) Kept.Held else Kept.Own)),clue)
      assert(matches("stray",0,Kept.Stray) && matches("stray",window,Kept.Stray) && below("stray")==pieces-1 && beyond("stray")>=2 && archive("stray").lineage,clue)
      assert(matches("replaced",0,Kept.Stray) && below("replaced")==pieces-1 && !archive("replaced").lineage,clue)
      assert(archive("private").owner=="c" && archive("private").matching(false).nonEmpty,clue)
      assert(archive("profile").rows.exists(row => !row.compatible && row.count>0 && row.ordinal<window) && archive("profile").matching(false).count(_.ordinal<window)==pieces && archive("profile").matching(true).count(_.ordinal<window)==pieces-1,clue)
      assert(matches("long",SearchPolicy.rankedWindow-1,Kept.Own) && matches("long",SearchPolicy.rankedWindow,Kept.Own),clue)
      val ids=stored(store,archive)
      val named=ids.map((name,id) => id -> archive(name))
      // The archive as stored: a list a row, each a piece of its session's published generation or not as planned.
      val kept=store.db.transaction(c => Sql.rows(c,s"SELECT w.id,w.ordinal,s.published=w.generation,coalesce(${GenerationRows.piece("s.published","g.lineage","g.lineage_version","w")},false) FROM ch_search_words w JOIN ch_sources s ON s.id=w.session_id JOIN ch_generations g ON g.id=s.published")(r =>
        r.getObject(1,classOf[UUID]) -> (r.getInt(2),r.getBoolean(3),r.getBoolean(4)))).toMap
      assertEquals(kept,archive.planned.flatMap(_.rows).map(row => row.id -> (row.ordinal,row.kept==Kept.Own,row.kept!=Kept.Stray)).toMap,clue)
      val scores=scala.collection.mutable.Map.empty[UUID,Double]
      /** What a lexical search answers by the rule, from the plan of the archive alone: the total, and the hits as
        * (session, piece) in their order. */
      def ruled(corpus: List[Planned],ranked: Int,session: Int): (Int,List[(UUID,UUID)]) = {
        val whole=corpus.map(_.matching(false).size).sum<=ranked
        val hits=corpus.flatMap { planned =>
          val picked=if(whole) planned.matching(false) else planned.matching(false).take(session)
          // The best of the picked, of equal ones the first by place.
          picked.sortBy(row => (-row.count,row.ordinal)).headOption.map(best => (ids(planned.name),best))
        }.sortBy((id,best) => (-best.count,id.toString))
        (hits.size,hits.map((id,best) => (id,best.id)))
      }
      val alphaOnly=unfiltered.copy(project=Some("alpha"))
      val scope=List("exact","short","held beyond","stray","private","long","any 0","any 3").map(ids)
      // A filter and a scope that each leave out sessions with matching pieces.
      assert(archive.planned.exists(planned => planned.owner=="a" && planned.project!=Some("alpha") && planned.matching(false).nonEmpty),clue)
      assert(archive.planned.exists(planned => planned.owner=="a" && !scope.contains(ids(planned.name)) && planned.matching(false).nonEmpty),clue)
      var compared=0
      for((reader,mode,filter,within) <- List[(String,SearchMode,SearchFilter,List[UUID])](
        ("a",SearchMode.Lexical,unfiltered,Nil),("a",SearchMode.Lexical,alphaOnly,Nil),("a",SearchMode.Lexical,unfiltered,scope),("a",SearchMode.Lexical,alphaOnly,scope),("c",SearchMode.Lexical,unfiltered,Nil),
        ("a",SearchMode.Hybrid,unfiltered,Nil),("a",SearchMode.Hybrid,alphaOnly,scope),("a",SearchMode.Hybrid,unfiltered,scope))) {
        val hybridMode=mode==SearchMode.Hybrid
        val corpus=archive.planned.filter(planned => planned.owner==reader && filter.project.forall(planned.project.contains) && (within.isEmpty || within.contains(ids(planned.name))))
        val matching=corpus.map(_.matching(hybridMode).size).sum
        val own=corpus.map(_.matching(hybridMode).count(_.kept==Kept.Own)).sum
        // On both sides of the number of the pieces, and of the number of the own rows, where the pieces are counted.
        // And a number of pieces a session that is larger than any session.
        val numbers=(List(0,own-1,own,matching-1,matching).filter(_>=0).map(_ -> pieces)++List((0,1),(0,pieces+1),(own,1),(0,SearchPolicy.rankedSessionPieces),(0,Int.MaxValue),(own,Int.MaxValue))).distinct
        val q=SearchQuery(word,mode,filter,100,0)
        val answers=searches.unchanged(reader,q,within,Option.when(hybridMode)(east))(numbers,RankedSearches.windows(window),clue)
        compared+=numbers.size
        if(!hybridMode) numbers.foreach { (ranked,session) =>
          val (total,hits)=answers((ranked,session))
          assertEquals((total,hits.map((id,piece,_) => (id,piece))),ruled(corpus,ranked,session),s"$clue: reader $reader, $filter, scope $within, $ranked ranked whole, $session a session")
          hits.foreach((_,piece,score) => assertEquals(score,scores.getOrElseUpdate(piece,scored(store,piece,word)),clue))
        } else assert(answers.values.forall(_._1>0),clue)
      }
      assert(compared>=40,s"$clue: $compared pairs of numbers")
    }}
  }

  test("specified: the window changes no answer: the sessions of the cases above, and sessions in every state the corpus of a reader distinguishes") { database { (store,searches) =>
    val s=sessions(store)
    val t=steps(store)
    val p=probed(store)
    val state=corpus(store)
    val windows=RankedSearches.windows(4)
    // Reader `a`'s rows with the word: 12 pieces of `sessions`, all own; 24 of `steps`, 22 of them own; 19 of `probed`, 9 own.
    val (matching,own)=(s.matching+24+p.pieces,s.matching+22+p.own)
    // On both sides of the number of the pieces, and at the number of the own rows, from where the pieces are counted.
    // And a number of pieces a session that is larger than any session.
    val numbers=List((0,1),(0,2),(0,3),(own-1,2),(own,2),(matching-1,2),(matching,2),(0,SearchPolicy.rankedSessionPieces),(0,Int.MaxValue),(own,Int.MaxValue))
    for((reader,mode) <- List(("a",SearchMode.Lexical),("a",SearchMode.Hybrid),("b",SearchMode.Lexical),("c",SearchMode.Hybrid))) {
      val vector=Option.when(mode==SearchMode.Hybrid)(east)
      searches.unchanged(reader,SearchQuery(word,mode,unfiltered,100,0),Nil,vector)(numbers,windows)
      for(text <- List("copper","\"copper bridge\"","-copper"); filter <- List(unfiltered,unfiltered.copy(project=Some("alpha"))))
        if(mode==SearchMode.Lexical || text!="-copper") searches.unchanged(reader,SearchQuery(text,mode,filter,100,0),Nil,vector)(List((0,1),(3,1),(100,1)),windows)
      searches.unchanged(reader,SearchQuery("copper",mode,unfiltered,2,1),List(state.first,state.shared,state.other,t.finished),vector)(List((0,1),(0,2)),windows)
      searches.unchanged(reader,SearchQuery(word,mode,unfiltered,3,2),List(t.finished,t.unfinished,t.kept,t.strayed,p.done,p.open,s.late,state.first),vector)(List((0,2),(9,2),(100,2)),windows)
    }
    // Reader `a` finds the word in the 4 sessions of `sessions`, the 8 of `steps` and the 4 of `probed`.
    assertEquals(searches.unchanged("a",lexical(word))(List((0,2)),windows)((0,2))._1,16)
  }}

  // The index on a list's place (owner decision Q93; migration 042): the forms of the statement for many matches
  // that read the lists through it ([[Ranked.Placed]]), the scoped statement for few matches, the working memory.

  /** A generated archive whose matching rows hold further words, for texts of two and of three words: every
    * matching row of `exact`, `long` and `private` holds both (so that for each text `exact` is finished below the
    * window and has matches beyond it), three of four of the others the second word, and half of those the third.
    * And `beyond`, which the first step does not finish, has a matching piece of a profile of another space from
    * the window on, the one that holds the word most often but one. */
  private def worded(archive: Archive): Archive = {
    val random=new scala.util.Random(archive.seed+1)
    archive.copy(planned=archive.planned.map { planned =>
      val every=Set("exact","long","private")(planned.name)
      planned.copy(rows=planned.rows.map { row =>
        if(row.count==0) row else { val also=every || random.nextInt(4)>0; row.copy(also=also,third=also && (every || random.nextBoolean())) }
      // `beyond` has no match below the window: the second step reads it. Its best piece is of another space.
      }.map(row => if(planned.name=="beyond" && row.ordinal==archive.window+3) row.copy(compatible=false) else row))
    })
  }
  /** The texts of one, two and three words, each with the number of its words. */
  private val wordTexts=List(1 -> word,2 -> s"$word $alsoWord",3 -> s"$word $alsoWord $thirdWord")
  /** Whether a generated row holds the first `words` words. */
  private def holds(row: Listed,words: Int): Boolean = row.count>0 && (words<2 || row.also) && (words<3 || row.third)
  /** Of a corpus, for a text of `words` words: the pieces the two steps find with `session` pieces a session and a
    * window of `window` ordinals (those below the window of every session, and from it on those of the sessions
    * with fewer than `session` below it), and the pieces in all. */
  private def stepped(corpus: List[Planned],words: Int,profiles: Boolean,session: Int,window: Int): (Int,Int) = {
    val pieces=corpus.map(_.matching(profiles).filter(holds(_,words)))
    (pieces.map { rows => val below=rows.count(_.ordinal<window); below+(if(below<session) rows.count(_.ordinal>=window) else 0) }.sum,pieces.map(_.size).sum)
  }

  List(20261206L,89L,7L).foreach { seed =>
    test(s"specified: the statement through the index answers as the statement without it: a generated archive (seed $seed)") { database { (store,searches) =>
      val archive=worded(generated(seed))
      val (pieces,window)=(archive.pieces,archive.window)
      val clue=s"seed $seed, $pieces a session, a window of $window"
      // What the archive holds by construction: everything the case of the window lists.
      def below(name: String): Int = archive(name).matching(false).count(_.ordinal<window)
      def beyond(name: String): Int = archive(name).matching(false).count(_.ordinal>=window)
      def matches(name: String,ordinal: Int,kept: Kept): Boolean = archive(name).rows.exists(row => row.ordinal==ordinal && row.count>0 && row.kept==kept)
      assert(below("exact")==pieces && beyond("exact")>=1,clue)
      assert(below("short")==pieces-1 && beyond("short")>=2 && matches("short",window-1,Kept.Own) && matches("short",window,Kept.Own),clue)
      assert(below("beyond")==0 && beyond("beyond")>pieces,clue)
      assert(below("few")+beyond("few")>=1 && below("few")+beyond("few")<pieces,clue)
      assert(below("held beyond")==pieces-1 && beyond("held beyond")>=2 && archive("held beyond").rows.forall(row => row.kept==(if(row.ordinal<window) Kept.Own else Kept.Held)),clue)
      assert(below("held below")==pieces-1 && beyond("held below")>=2 && archive("held below").rows.forall(row => row.kept==(if(row.ordinal<window) Kept.Held else Kept.Own)),clue)
      assert(matches("stray",0,Kept.Stray) && matches("stray",window,Kept.Stray) && below("stray")==pieces-1 && beyond("stray")>=2 && archive("stray").lineage,clue)
      assert(matches("replaced",0,Kept.Stray) && below("replaced")==pieces-1 && !archive("replaced").lineage,clue)
      assert(archive("private").owner=="c" && archive("private").matching(false).nonEmpty,clue)
      assert(archive("profile").rows.exists(row => !row.compatible && row.count>0 && row.ordinal<window) && archive("profile").matching(false).count(_.ordinal<window)==pieces && archive("profile").matching(true).count(_.ordinal<window)==pieces-1,clue)
      assert(matches("long",SearchPolicy.rankedWindow-1,Kept.Own) && matches("long",SearchPolicy.rankedWindow,Kept.Own),clue)
      // A matching piece of a profile of another space from the window on, in a session without a match below it.
      assert(below("beyond")==0 && archive("beyond").rows.exists(row => !row.compatible && row.count>0 && row.ordinal>=window) && archive("beyond").matching(true).size<archive("beyond").matching(false).size,clue)
      // And for the texts of two and three words: rows that hold the word without the second, and the second without
      // the third; `exact` finished below the window with matches beyond it, for each text.
      val every=archive.planned.flatMap(_.rows)
      assert(every.exists(row => holds(row,1) && !holds(row,2)) && every.exists(row => holds(row,2) && !holds(row,3)) && every.exists(holds(_,3)),clue)
      wordTexts.foreach((words,_) => assert(archive("exact").matching(false).filter(holds(_,words)).count(_.ordinal<window)==pieces && archive("exact").matching(false).filter(holds(_,words)).exists(_.ordinal>=window),s"$clue: $words words"))
      val ids=stored(store,archive)
      // As stored: the lists that each text matches are the rows planned to hold its words.
      wordTexts.foreach((words,text) => assertEquals(lists(store,"words @@ websearch_to_tsquery('english',?)",WordRule.websearch(text)),every.count(holds(_,words)),s"$clue: $text"))
      val alphaOnly=unfiltered.copy(project=Some("alpha"))
      val scope=List("exact","short","held beyond","stray","private","long","any 0","any 3").map(ids)
      val scores=scala.collection.mutable.Map.empty[UUID,Double]
      /** What a lexical search for the word answers by the rule, from the plan of the archive alone (the case of the window). */
      def ruled(corpus: List[Planned],ranked: Int,session: Int): (Int,List[(UUID,UUID)]) = {
        val whole=corpus.map(_.matching(false).size).sum<=ranked
        val hits=corpus.flatMap { planned =>
          val picked=if(whole) planned.matching(false) else planned.matching(false).take(session)
          picked.sortBy(row => (-row.count,row.ordinal)).headOption.map(best => (ids(planned.name),best))
        }.sortBy((id,best) => (-best.count,id.toString))
        (hits.size,hits.map((id,best) => (id,best.id)))
      }
      // How the count was decided, by the number of the text's words, in the searches without a scope: by the two
      // steps' pieces; by the count of every piece although the two steps found no more than are ranked ("more");
      // every piece ranked.
      val decided=scala.collection.mutable.Map.empty[(SearchMode,Int,String),Int].withDefaultValue(0)
      // The gate after the first step, both ways and as the product has it: with 0 every text with a row below
      // the window is dense and takes the second step; with the largest number none is.
      val densities=List(0,SearchPolicy.rankedDensity,Int.MaxValue)
      // The corpora met under and over the line of their size, by mode and by whether a filter stood.
      val sized=scala.collection.mutable.Map.empty[(SearchMode,Boolean,Boolean),Int].withDefaultValue(0)
      var compared=0
      for((reader,mode,filter,within) <- List[(String,SearchMode,SearchFilter,List[UUID])](
        ("a",SearchMode.Lexical,unfiltered,Nil),("a",SearchMode.Lexical,alphaOnly,Nil),("a",SearchMode.Lexical,unfiltered,scope),("a",SearchMode.Lexical,alphaOnly,scope),("c",SearchMode.Lexical,unfiltered,Nil),
        ("a",SearchMode.Hybrid,unfiltered,Nil),("a",SearchMode.Hybrid,alphaOnly,Nil),("a",SearchMode.Hybrid,alphaOnly,scope),("a",SearchMode.Hybrid,unfiltered,scope)); (words,text) <- wordTexts) {
        val hybridMode=mode==SearchMode.Hybrid
        val corpus=archive.planned.filter(planned => planned.owner==reader && filter.project.forall(planned.project.contains) && (within.isEmpty || within.contains(ids(planned.name))))
        val q=SearchQuery(text,mode,filter,100,0)
        val vector=Option.when(hybridMode)(east)
        val sessionScope=if(within.isEmpty) SessionScope.none else SessionScope(within,Nil)
        // The case's numbers; one piece a session and a window of one ordinal; the product's window; no bound on a
        // session's pieces; a window above every ordinal.
        for((session,ordinals) <- List((pieces,window),(1,1),(pieces,SearchPolicy.rankedWindow),(Int.MaxValue,window),(pieces+1,RankedSearches.wide))) {
          val (lower,all)=stepped(corpus,words,hybridMode,session,ordinals)
          // The line under which a corpus makes no step through the index: its sessions times the window are no
          // more than the pieces ranked whole.
          val line=corpus.size.toLong*ordinals
          // On both sides of what the two steps find, and of the pieces; and on both sides of that line: at it the
          // corpus is under it, with one piece fewer ranked whole it is over it.
          for(ranked <- (List(0,lower-1,lower,all-1,all)++(if(line>=1 && line<=Int.MaxValue) List(line.toInt,line.toInt-1) else Nil)).filter(_>=0).distinct) {
            val said=s"$clue: $words words, $ranked ranked whole, $session a session, a window of $ordinals"
            val result=searches.through(reader,q,sessionScope,vector)(LexicalRanking(ranked,session,-1,ordinals),said,densities).toOption.get
            compared+=1
            // With the gate at 0 a text with a row below the window is dense, and the two steps are made.
            val dense=corpus.flatMap(_.rows).exists(row => holds(row,words) && row.ordinal<ordinals && (row.compatible || !hybridMode))
            if(within.isEmpty && dense && line>ranked) decided((mode,words,if(ranked<lower) "the two steps" else if(ranked<all) "counted, more" else "every piece"))+=1
            if(within.isEmpty) sized((mode,filter.project.isDefined,line>ranked))+=1
            if(!hybridMode && words==1) {
              val (total,hits)=searches.shown(result)
              assertEquals((total,hits.map((id,piece,_) => (id,piece))),ruled(corpus,ranked,session),said)
              hits.foreach((_,piece,score) => assertEquals(score,scores.getOrElseUpdate(piece,scored(store,piece,word)),said))
            }
          }
        }
        // Below the number the search ranks every piece by the other statement. Under a scope that statement asks
        // a hashed set for a row's session: it returns the rows of the statement of the release before, which
        // tests the bound scope on every row and which this case runs itself.
        if(within.nonEmpty) {
          val literal=within.map(_.toString).distinct.sorted.mkString("{",",","}")
          val built=searches.product.statement(reader,q,vector,searches.stored(q),LegPass.Index,Some(literal))
          val earlier=before(store,reader,q,vector,Some(literal))
          assert(built.sql!=earlier.sql && built.args==earlier.args,s"$clue: $q")
          assertEquals(searches.answered(searches.product.pageStatement(built,q)),searches.answered(searches.product.pageStatement(earlier,q)),s"$clue: $q under the scope, below the number")
          if(!hybridMode) assertEquals(searches.shown(searches.product.search(reader,q,sessionScope,vector,ReadBudget.unrestricted)),searches.answered(searches.product.pageStatement(earlier,q)),s"$clue: $q under the scope, below the number")
          compared+=1
        }
      }
      // Each way of deciding was met for each text, in lexical and in hybrid mode (with the gate at 0, where a text
      // with a piece below the window takes both steps), for a corpus over the line of its size.
      for(mode <- List(SearchMode.Lexical,SearchMode.Hybrid); (words,_) <- wordTexts; way <- List("the two steps","counted, more","every piece")) assert(decided((mode,words,way))>0,s"$clue: $mode, $words words, $way: $decided")
      // A corpus under the line and one over it were met in each mode, with a filter and without.
      for(mode <- List(SearchMode.Lexical,SearchMode.Hybrid); filtered <- List(false,true); over <- List(false,true)) assert(sized((mode,filtered,over))>0,s"$clue: $mode, a filter $filtered, over the line $over: $sized")
      assert(compared>=400,s"$clue: $compared searches")
    }}
  }

  test("specified: the statement through the index answers as the statement without it: the sessions of the cases above, and sessions in every state the corpus of a reader distinguishes") { database { (store,searches) =>
    val s=sessions(store)
    val t=steps(store)
    val p=probed(store)
    val state=corpus(store)
    // Reader `a`'s rows with the word: 12 pieces of `sessions`, all own; 24 of `steps`, 22 of them own; 19 of `probed`, 9 own.
    val (matching,own)=(s.matching+24+p.pieces,s.matching+22+p.own)
    val numbers=List((0,1),(0,2),(0,3),(own-1,2),(own,2),(matching-1,2),(matching,2),(0,SearchPolicy.rankedSessionPieces),(0,Int.MaxValue),(own,Int.MaxValue))
    val windows=List(1,3,RankedSearches.wide)
    var compared=0
    def held(reader: String,q: SearchQuery,scope: SessionScope,placed: Boolean)(ranking: LexicalRanking): Either[(String,String),SearchResult] = {
      compared+=1
      searches.through(reader,q,scope,Option.when(q.mode==SearchMode.Hybrid)(east),placed)(ranking,"",List(0,SearchPolicy.rankedDensity))
    }
    // Texts without a phrase: words together, a negated word, `or`, a word that nothing holds, a quoted term that
    // is one lexeme. With a phrase: sent the forms through the index under a scope alone.
    val texts=List("copper" -> false,"copper bridge" -> false,"copper -bridge" -> false,"copper OR plain" -> false,"bridge -copper tunnel" -> false,"neitherword" -> false,"\"bridges\"" -> false,
      "\"copper bridge\"" -> true,"copper-bridge" -> true,"bridge -\"copper bridge\"" -> true,"tunnel OR \"plain bridge\"" -> true)
    val scopes=List(SessionScope(List(state.first,state.shared,state.other,t.finished),Nil),SessionScope(Nil,List("session")))
    /** Every comparison of one state of the archive; the sessions reader `a` finds for `copper`. */
    def compare(readers: List[(String,SearchMode)]): Set[UUID] = {
      for((reader,mode) <- readers) {
        for((ranked,session) <- numbers; window <- windows) held(reader,SearchQuery(word,mode,unfiltered,100,0),SessionScope.none,true)(LexicalRanking(ranked,session,-1,window))
        for((text,phrase) <- texts; filter <- List(unfiltered,unfiltered.copy(project=Some("alpha"))); (ranked,session,window) <- List((0,1,1),(3,1,3))) {
          val q=SearchQuery(text,mode,filter,100,0)
          held(reader,q,SessionScope.none,!phrase)(LexicalRanking(ranked,session,-1,window))
          scopes.foreach(scope => held(reader,q,scope,true)(LexicalRanking(ranked,session,-1,window)))
        }
        // The filters by a tag of a generation and by time.
        for(filter <- List(unfiltered.copy(tags=List("gen-tag")),unfiltered.copy(after=Some("2026-02-01T00:00:00Z"))); scope <- SessionScope.none::scopes.take(1)) held(reader,SearchQuery("copper",mode,filter,100,0),scope,true)(LexicalRanking(1,2,-1,2))
        // A page inside the hits, under a scope and without one.
        held(reader,SearchQuery(word,mode,unfiltered,3,2),SessionScope(List(t.finished,t.unfinished,t.kept,t.strayed,p.done,p.open,s.late,state.first),Nil),true)(LexicalRanking(9,2,-1,3))
        held(reader,SearchQuery(word,mode,unfiltered,3,2),SessionScope.none,true)(LexicalRanking(9,2,-1,3))
      }
      // A text without an indexable part is sent the other statement, with a scope and without.
      for(text <- List("-copper","copper OR -bridge"); scope <- List(SessionScope.none,SessionScope(List(state.first,state.shared),Nil))) held("a",lexical(text),scope,false)(LexicalRanking(0,1,-1,3))
      held("a",lexical("copper"),SessionScope.none,true)(LexicalRanking(0,1,-1,3)).toOption.get.hits.map(_.session.id).toSet
    }
    assertEquals(compare(List(("a",SearchMode.Lexical),("a",SearchMode.Hybrid),("b",SearchMode.Lexical),("c",SearchMode.Hybrid))),Set(state.first,state.second,state.bare,state.shared,state.pending))
    // A malformed filter is refused alike.
    assertEquals(held("a",lexical(word,unfiltered.copy(after=Some("yesterday"))),SessionScope.none,true)(LexicalRanking(0,1,-1,3)).left.map(_._1),Left("invalid"))
    // The third owner's session shared; then an owner whose indexing is off: its sessions are in no reader's corpus.
    store.share("c","a")
    assertEquals(compare(List(("a",SearchMode.Lexical))),Set(state.first,state.second,state.bare,state.shared,state.other,state.pending))
    store.chooseIndexing("a",false)
    assertEquals(compare(List(("a",SearchMode.Hybrid))),Set(state.shared,state.other))
    assert(compared>900,s"$compared comparisons")
  }}

  /** The plan a statement ran by: planned for its bound values, as a search sends it, or (`generic`) as PostgreSQL
    * plans a statement that the driver prepared by name once it stops planning for the values: prepared with the
    * types the driver declares for the bound values (a string is `varchar`), under `force_generic_plan`. */
  private def executed(store: PostgresStore,statement: SearchStatement,generic: Boolean,settings: String*): String = if(!generic) explained(store,"ANALYZE",statement,settings*) else store.db.transaction { c =>
    SemanticLeg.configure(c,SemanticLegBudget.production)
    settings.foreach(Sql.exec(c,_))
    val pieces=statement.sql.split("\\?",-1)
    assertEquals(pieces.size-1,statement.args.size,"one bound value a parameter")
    def declared(value: Sql.Param): String = value match { case _: String => "varchar"; case _: Int => "int4"; case _: Long => "int8"; case _: Boolean => "bool"; case _: UUID => "uuid" }
    def constant(value: Sql.Param): String = value match {
      case text: String => "'"+text.replace("'","''")+"'"
      case id: UUID => s"'$id'"
      case other => other.toString
    }
    Sql.exec(c,s"PREPARE ch_test_placed(${statement.args.map(declared).mkString(",")}) AS "+pieces.head+pieces.tail.zipWithIndex.map((piece,index) => s"$$${index+1}$piece").mkString)
    try {
      Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
      Sql.one(c,s"EXPLAIN (ANALYZE,FORMAT JSON) EXECUTE ch_test_placed(${statement.args.map(constant).mkString(",")})")(_.getString(1)).get
    } finally Sql.exec(c,"DEALLOCATE ch_test_placed")
  }
  private def kind(node: Json): String = node.hcursor.get[String]("Node Type").toOption.get
  /** A node's inputs: the nodes below it that are no subplan of an expression of it. */
  private def inputs(node: Json): List[Json] = node.hcursor.downField("Plans").values.toList.flatten.filterNot(_.hcursor.get[String]("Parent Relationship").toOption.exists(Set("InitPlan","SubPlan")))
  private def under(node: Json): List[Json] = inputs(node).flatMap(input => input :: under(input))
  /** Whether a node reads rows of the lists otherwise than one list by its key. */
  private def readsLists(node: Json): Boolean = node.hcursor.get[String]("Relation Name").toOption.contains("ch_search_words") && !node.hcursor.get[String]("Index Name").toOption.contains("ch_search_words_pkey")
  /** How a plan reads the lists in the plan of the WITH relation `relation` (the empty name: outside every one): for
    * each scan of the lists there (but of one list by its key) the scan's kind, the indexes it and the nodes below
    * it ask, sorted, with how often each was executed (none: a plan that was not executed), and the rows the scan
    * returned. */
  private def reads(plan: String,relation: String): List[(String,List[(String,Option[Double])],Option[Long])] = RankedSearches.placed(plan).collect { case (`relation`,node) if readsLists(node) =>
    (kind(node),(node :: under(node)).flatMap(asked => asked.hcursor.get[String]("Index Name").toOption.map(_ -> asked.hcursor.get[Double]("Actual Loops").toOption)).sorted,
      node.hcursor.get[Double]("Actual Rows").toOption.map(_ => RankedSearches.returned(node)))
  }
  /** One intersection of the index of a list's place with the word index, each asked once, that returned `rows`. */
  private def intersection(rows: Long): List[(String,List[(String,Option[Double])],Option[Long])] = List(("Bitmap Heap Scan",List(Database.wordIndex -> Some(1.0),Database.placeIndex -> Some(1.0)),Some(rows)))
  /** The joins of a plan, in the plan of the WITH relation `relation`, that have rows of the lists below them: kind and type. */
  private def joined(plan: String,relation: String): List[(String,String)] = RankedSearches.placed(plan).collect {
    case (`relation`,node) if (kind(node).contains("Join") || kind(node)=="Nested Loop") && under(node).exists(readsLists) => (kind(node),node.hcursor.get[String]("Join Type").toOption.getOrElse(""))
  }
  /** Every index a plan asks, wherever. */
  private def indexes(plan: String): Set[String] = RankedSearches.nodes(plan).flatMap(_.hcursor.get[String]("Index Name").toOption).toSet

  test("specified: the pieces that the two steps through the index find decide the count where they number more than a search ranks; else every matching row is read and decides as before; the steps' pieces are picked whenever there are more") { database { (store,searches) =>
    val s=probed(store)
    // Three sessions without the word beside the fixture's four: 7 sessions times a window of three ordinals are
    // more than the 20 pieces ranked whole below, so that the corpus makes its steps through the index.
    List.tabulate(3)(n => session(store,"a",s"probe-bare-$n",List("nothing 0","nothing 1")))
    // Two pieces a session and a window of three ordinals. The reader's 19 pieces: 6 below the window, and from it
    // on the 6 of the two sessions with fewer than two below it. The two steps find 12.
    assertEquals((s.below+s.beyond,s.pieces),(12,19))
    def piece(count: Int,place: String): (String,Double) = (holding(count,place),density(count))
    val byTwo=Map(s.done -> piece(2,"done 1"),s.open -> piece(3,"open 3"),s.mixed -> piece(2,"mixed 1"),s.late -> piece(2,"late 4"))
    val whole=Map(s.done -> piece(8,"done 7"),s.open -> piece(5,"open 5"),s.mixed -> piece(5,"mixed 4"),s.late -> piece(3,"late 5"))
    /** The piece that represents each session, with its score; how often the plan read the rows of `matched`
      * through the lists, and probed the lineage's segments, by relation. */
    def read(ranked: Int,q: SearchQuery,generic: Boolean): (Map[UUID,(String,Double)],List[Double],Map[String,Long]) = {
      // The gate at 0: the fixture's 7 rows below the window in 4 sessions are a dense text, and both steps are made.
      val index=searches.index(LexicalRanking(ranked,2,-1,3,dense=0))
      val (result,sent)=searches.sent(index.search("a",q,Option.when(q.mode==SearchMode.Hybrid)(east)))
      val statement=index.pageStatement(index.statement("a",q,Option.when(q.mode==SearchMode.Hybrid)(east),searches.stored(q),LegPass.Index,None,Ranked.Placed),q)
      assertEquals(sent.tail.head,statement.sql,s"$ranked ranked whole")
      val plan=executed(store,statement,generic)
      val matched=RankedSearches.placed(plan).collect { case ("matched",node) if readsLists(node) => node.hcursor.get[Double]("Actual Loops").toOption.get }
      (result.hits.map(hit => hit.session.id -> (hit.chunks.head.text,hit.score)).toMap,matched,RankedSearches.probes(plan).view.filterKeys(Set("win","rest","whole")).toMap)
    }
    for(generic <- plans) {
      // Fewer ranked whole than the two steps find: they decide, and no row of `matched` is read. The rows of
      // another generation are tested where a step takes them: `mixed`'s stray row below the window, `open`'s
      // three from it on.
      List(0,11).foreach(ranked => assertEquals(read(ranked,lexical(word),generic),(byTwo,List(0.0),Map("win" -> 1L,"rest" -> 3L,"whole" -> 0L)),s"$ranked ranked whole, generic plan $generic"))
      // From 12 to 18 the two steps do not decide: every matching row is read, once, and its 11 rows of another
      // generation are tested for the count of the 19 pieces. More than are ranked: the two steps' pieces are picked.
      List(12,18).foreach(ranked => assertEquals(read(ranked,lexical(word),generic),(byTwo,List(1.0),Map("win" -> 1L,"rest" -> 3L,"whole" -> 11L)),s"$ranked ranked whole, generic plan $generic"))
      // 19 and more: every piece is ranked.
      List(19,20).foreach(ranked => assertEquals(read(ranked,lexical(word),generic),(whole,List(1.0),Map("win" -> 1L,"rest" -> 3L,"whole" -> 11L)),s"$ranked ranked whole, generic plan $generic"))
      // With the product's number the corpus is under the line of its size: no step through the index is made and
      // nothing of one is tested; every matching row is read, and every piece ranked.
      assertEquals(read(SearchPolicy.rankedPieces,lexical(word),generic),(whole,List(1.0),Map("win" -> 0L,"rest" -> 0L,"whole" -> 11L)),s"the product's number, generic plan $generic")
      // Hybrid's leg alike: what is read and tested.
      assertEquals(read(11,hybrid(word),generic) match { case (_,matched,probes) => (matched,probes) },(List(0.0),Map("win" -> 1L,"rest" -> 3L,"whole" -> 0L)),s"hybrid, generic plan $generic")
      assertEquals(read(12,hybrid(word),generic) match { case (_,matched,probes) => (matched,probes) },(List(1.0),Map("win" -> 1L,"rest" -> 3L,"whole" -> 11L)),s"hybrid, generic plan $generic")
    }
    // Hybrid's answers are those of the statement before the two steps, which this suite keeps.
    List(0,11,12,18,19).foreach { ranked =>
      val index=searches.index(LexicalRanking(ranked,2,-1,3,dense=0))
      assertEquals(searches.answered(index.pageStatement(index.statement("a",hybrid(word),Some(east),searches.stored(hybrid(word)),LegPass.Index,None,Ranked.Placed),hybrid(word))),
        searches.answered(searches.product.pageStatement(searches.manyBefore("a",hybrid(word),Some(east),None,LexicalRanking(ranked,2,-1,RankedSearches.wide)),hybrid(word))),s"$ranked ranked whole")
    }
    // A window of one ordinal, and a window above every ordinal: there the two steps find all 19 pieces (no session
    // has two below ordinal 1; every piece is below the wide window) and decide up to 18.
    for(window <- List(1,RankedSearches.wide); (ranked,represented) <- List(18 -> byTwo,19 -> whole)) {
      val result=searches.index(LexicalRanking(ranked,2,-1,window,dense=0)).search("a",lexical(word),None)
      assertEquals(result.hits.map(hit => hit.session.id -> (hit.chunks.head.text,hit.score)).toMap,represented,s"$ranked ranked whole, window $window")
    }
  }}

  test("specified: under a scope the statement for many matches reads the matching rows of the scope's sessions through the index and counts and picks as before") { database { (store,searches) =>
    val s=probed(store)
    val other=session(store,"c","probe-private",List(holding(9,"private 0")))
    // `done`, `open` and `late`, and a session the reader may not read: 15 matching rows of the reader, 7 of them
    // own, 15 pieces. `mixed` is outside the scope.
    val scope=SessionScope(List(s.done,s.open,s.late,other),Nil)
    val literal=List(s.done,s.open,s.late,other).map(_.toString).sorted.mkString("{",",","}")
    def piece(count: Int,place: String): (String,Double) = (holding(count,place),density(count))
    val byTwo=Map(s.done -> piece(2,"done 1"),s.open -> piece(3,"open 3"),s.late -> piece(2,"late 4"))
    val whole=Map(s.done -> piece(8,"done 7"),s.open -> piece(5,"open 5"),s.late -> piece(3,"late 5"))
    def read(ranked: Int): (Map[UUID,(String,Double)],Int) = {
      val index=searches.index(LexicalRanking(ranked,2,-1,3))
      val (result,sent)=searches.sent(index.search("a",lexical(word),scope,None,ReadBudget.unrestricted))
      assertEquals(sent.tail,List(index.pageStatement(index.statement("a",lexical(word),None,None,LegPass.Index,Some(literal),Ranked.Placed),lexical(word)).sql),s"$ranked ranked whole")
      assert(sent.tail.head.contains(RankedSearches.throughPlace) && sent.tail.head.contains("uuid_send(ch.session_id)=ANY(ARRAY(SELECT uuid_send(x.id) FROM corpus x)) AND ch.words @@ (SELECT together FROM asked)"),sent.tail.head)
      (result.hits.map(hit => hit.session.id -> (hit.chunks.head.text,hit.score)).toMap,result.total)
    }
    // More own rows than are ranked; the pieces counted, more than are ranked; no more rows than are ranked.
    List(0,6).foreach(ranked => assertEquals(read(ranked),(byTwo,3),s"$ranked ranked whole"))
    List(7,14).foreach(ranked => assertEquals(read(ranked),(byTwo,3),s"$ranked ranked whole"))
    List(15,16).foreach(ranked => assertEquals(read(ranked),(whole,3),s"$ranked ranked whole"))
    // A phrase under a scope takes the same form: the index is asked for its words together, and the lists it
    // returns are tested against the phrase. `done`'s pieces hold "manyword done": the phrase of the word and the
    // place's first word stands in `done` alone, and in every piece of it.
    val phrase=lexical(s"\"$word done\"")
    List(0,7,100).foreach { ranked =>
      val index=searches.index(LexicalRanking(ranked,2,-1,3))
      val (result,sent)=searches.sent(index.search("a",phrase,scope,None,ReadBudget.unrestricted))
      assertEquals(sent.tail,List(index.pageStatement(index.statement("a",phrase,None,None,LegPass.Index,Some(literal),Ranked.Placed),phrase).sql),s"$ranked ranked whole")
      assertEquals((result.hits.map(_.session.id),result.total),(List(s.done),1),s"$ranked ranked whole")
      assertEquals(result,searches.index(LexicalRanking(ranked,2,-1,3,PlaceForms.Withheld)).search("a",phrase,scope,None,ReadBudget.unrestricted),s"$ranked ranked whole")
    }
  }}

  private def sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)).map(byte => f"${byte&0xff}%02x").mkString

  test("specified: a text with a phrase, and a text without an indexable part, take the statement that reads every matching row, which is the statement before the index to the character; a text without a phrase takes the two steps") { database { (store,searches) =>
    val (apart,adjacent)=bridges(store)
    session(store,"a","phrase-other",List("deck of a bridge","the bridge deck","copper deck","two bridges"))
    // Every text with an indexable part goes to the statement for many matches.
    val index=searches.index(LexicalRanking(0,1,-1,3))
    val scope=SessionScope(List(apart,adjacent),Nil)
    val literal=List(apart,adjacent).map(_.toString).sorted.mkString("{",",","}")
    /** What PostgreSQL reads of the typed text, as the count returns it: the lists counted (none: no indexable part), and whether the text has a phrase. */
    def counted(text: String): (Option[Long],Boolean) = { val bound=index.bound(lexical(text)); store.db.transaction(c => Sql.one(c,bound.sql,bound.args*)(r => (Option(r.getObject(1)).map(_ => r.getLong(1)),r.getBoolean(2)))).get }
    val texts=List[(String,Boolean,Boolean)](
      // (typed, a phrase, an indexable part)
      // A quoted pair; a typed run that the word rule cuts in two, and one it cuts in three beside a word; a quoted
      // run whose stop words leave two lexemes at a distance; a phrase inside a negation; a phrase beside `or`.
      ("\"copper bridge\"",true,true),("copper-bridge",true,true),("copper_bridge.twice bridge",true,true),("\"deck of a bridge\"",true,true),("copper -\"narrow bridge\"",true,true),("copper OR \"bridge deck\"",true,true),
      // No phrase: a quoted pair of which one word is a stop word; a quoted word that stemming makes the lexeme of
      // another; words together; a negated word; `or`.
      ("\"the bridge\"",false,true),("\"bridges\"",false,true),("copper bridge",false,true),("copper -bridge",false,true),("copper OR deck",false,true),
      // Without an indexable part: with a phrase and without.
      ("-copper",false,false),("-\"copper bridge\"",true,false),("copper OR -bridge",false,false))
    texts.foreach { (typed,phrase,indexable) =>
      assertEquals((counted(typed)._1.isDefined,counted(typed)._2),(indexable,phrase),typed)
      val q=lexical(typed)
      // Without a scope: the two steps for a text without a phrase alone. Under a scope: the form through the
      // index for every text with an indexable part.
      for((within,pushed) <- List[(Option[String],Ranked)](None -> (if(indexable && !phrase) Ranked.Placed else Ranked.Many),Some(literal) -> (if(indexable) Ranked.Placed else Ranked.Many))) {
        val (result,sent)=searches.sent(index.search("a",q,within.fold(SessionScope.none)(_ => scope),None,ReadBudget.unrestricted))
        assertEquals(sent,List(index.bound(q).sql,index.pageStatement(index.statement("a",q,None,None,LegPass.Index,within,pushed),q).sql),s"$typed $within")
        // The statement that reads every matching row is the builder's of before: `many`.
        if(pushed==Ranked.Many) assertEquals(index.statement("a",q,None,None,LegPass.Index,within,Ranked.Many),index.statement("a",q,None,None,LegPass.Index,within,true),s"$typed $within")
        assertEquals(sent.last.contains(RankedSearches.throughPlace),pushed==Ranked.Placed,s"$typed $within")
        assertEquals(result,searches.index(LexicalRanking(0,1,-1,3,PlaceForms.Withheld)).search("a",q,within.fold(SessionScope.none)(_ => scope),None,ReadBudget.unrestricted),s"$typed $within")
      }
    }
    // Hybrid alike, in both passes.
    for((typed,pushed) <- List("\"copper bridge\"" -> Ranked.Many,"copper bridge" -> Ranked.Placed)) {
      val q=hybrid(typed)
      val (_,sent)=searches.sent(index.search("a",q,Some(east)))
      assertEquals(sent.tail.take(1),List(index.pageStatement(index.statement("a",q,Some(east),searches.stored(q),LegPass.Index,None,pushed),q).sql),typed)
    }
    // What the texts find: the phrase in two pieces of one session, the words together in both sessions.
    assertEquals(index.search("a",lexical("\"copper bridge\""),None).hits.map(_.session.id),List(adjacent))
    assertEquals(index.search("a",lexical("copper bridge"),None).hits.map(_.session.id).toSet,Set(apart,adjacent))
    // The statement that reads every matching row, to the character: the digests of its text as the release before
    // the index built it (commit b92ed2132), for a text in lexical and in hybrid mode, with a filter, under a scope,
    // with the product's numbers. One character changed in the builder changes a digest.
    val product=searches.product
    val filtered=unfiltered.copy(project=Some("alpha"),tags=List("gen-tag"),after=Some("2026-01-01T00:00:00Z"))
    val pinned=List[(String,SearchStatement,String)](
      ("lexical",product.statement("a",lexical("\"copper bridge\""),None,None,LegPass.Index,None,true),"8871d224c7d194f1a95949a5e6a974d157377451a8348805e00de2e13e230074"),
      ("lexical, a filter",product.statement("a",lexical("\"copper bridge\"",filtered),None,None,LegPass.Index,None,true),"727b2a4175b98e626872aebf711188f89912990073374d410a290b2debfbce8f"),
      ("lexical, a scope",product.statement("a",lexical("-copper"),None,None,LegPass.Index,Some(literal),true),"dcc5e4230d093e826ae4ef827c8a74e7a559e55256dabb2787202eb994d541d2"),
      ("hybrid",product.statement("a",hybrid("\"copper bridge\""),Some(east),searches.stored(hybrid("\"copper bridge\"")),LegPass.Index,None,true),"eb1450de3dfaf16d7b52dd492d5800f128863f880d1a082bcf191fb6d5b6739a"),
      ("hybrid, the exact pass, a scope",product.statement("a",hybrid("\"copper bridge\""),Some(east),searches.stored(hybrid("\"copper bridge\"")),LegPass.Exact,Some(literal),true),"b35ff52a25340352004a3f40ba8dfae94206d79bcea57abe442ca4bac5a2800e"),
      // The statement for few matches without a scope, and the count's first column, limit and source.
      ("few, lexical",product.statement("a",lexical("copper"),None,None),"965b4ac0c28cbe1effaeda99aa1c1d6bd695d2d060091960995c3b647041a69f"),
      ("few, hybrid",product.statement("a",hybrid("copper",filtered),Some(east),searches.stored(hybrid("copper",filtered))),"dfcf5ae5af7af49bf8dad9bdad3805e05a22d81723bb626f7f2f70d5580effae"))
      // The digests of the hybrid statements are of a space of the form `piece`, whose statements they pin (the unit of
      // the stored vectors, SV.R22). Of the form `text` a hybrid statement has the space's own leg and reaches a
      // candidate's vector through its reference (SV.R10, SV.R11): another text, by that unit's purpose, in the leg, in
      // the lexical leg's join and in the cast of the second ranking, and the same text in every relation of the lists.
      .filter((name,_,_) => form==SpaceForm.Piece || !name.contains("hybrid"))
    assertEquals(pinned.map((name,statement,_) => name -> sha256(statement.sql)),pinned.map((name,_,digest) => name -> digest))
    assertEquals(product.statement("a",lexical("\"copper bridge\""),None,None,LegPass.Index,None,true).args,List[Sql.Param]("a","a","a","\"copper bridge\"",200000,200000,200000,200000,8,8,8,"\"copper bridge\""))
    assert(product.bound(lexical("copper")).sql.startsWith("SELECT CASE WHEN bound.tree<>'T' THEN (SELECT count(*) FROM (SELECT 1 FROM ch_search_words ch WHERE ch.words @@ regexp_replace(bound.tree,'<(-|[0-9]+)>','&','g')::tsquery LIMIT ?) m) END,bound.phrase FROM (SELECT querytree(websearch_to_tsquery('english',?)) AS tree,"),product.bound(lexical("copper")).sql)
  }}

  /** The scope clause of the statement for few matches as the release before the index wrote it on the list rows
    * (commit b92ed2132, kept in `before`), and as it stands now. */
  private val scopeBefore=" AND ch.session_id=ANY(?::uuid[])"
  private val scopeNow=" AND CASE WHEN ch.session_id IN (SELECT named.id FROM unnest(?::uuid[]) named(id)) THEN true END"
  /** Of an executed plan: the filters of the scans of the lists, and how often the plan made the set of a scope's
    * sessions (the executions of the scan that unnests the bound literal as `named`). */
  private def scopeTests(plan: String): (List[String],List[Double]) = {
    val nodes=RankedSearches.nodes(plan)
    (nodes.filter(_.hcursor.get[String]("Relation Name").toOption.contains("ch_search_words")).flatMap(_.hcursor.get[String]("Filter").toOption),
      nodes.filter(node => kind(node)=="Function Scan" && node.hcursor.get[String]("Function Name").toOption.contains("unnest") && node.hcursor.get[String]("Alias").toOption.contains("named")).map(_.hcursor.get[Double]("Actual Loops").toOption.get))
  }

  test("specified: the scoped statement for few matches evaluates its scope once a statement: a list row is tested against a hashed set of the scope's sessions, not against the bound literal cast again") { database { (store,searches) =>
    val s=sessions(store)
    session(store,"c","few-private",List(holding(4,"private")))
    val within=List(s.late,s.inner,s.without)
    val scope=SessionScope(within,Nil)
    val literal=within.map(_.toString).sorted.mkString("{",",","}")
    // The product's numbers: the word stands in 13 lists, and the search takes the statement for few matches.
    val index=searches.product
    for(q <- List(lexical(word),hybrid(word)); pass <- (if(q.mode==SearchMode.Lexical) List(LegPass.Index) else List(LegPass.Exact,LegPass.Index)); generic <- plans) {
      val clue=s"${q.mode}, $pass, generic plan $generic"
      val vector=Option.when(q.mode==SearchMode.Hybrid)(east)
      val statement=index.pageStatement(index.statement("a",q,vector,searches.stored(q),pass,Some(literal)),q)
      // The reproduction (it failed on the release before, which wrote `ch.session_id=ANY(?::uuid[])` on the list
      // rows: the scan's filter held the cast of the literal, evaluated for every row the word index returned).
      // Meant to catch a scope that reaches a list row as a value to cast, whatever the plan.
      val (filters,sets)=scopeTests(executed(store,statement,generic))
      assert(filters.nonEmpty,clue)
      assertEquals(filters.filter(_.contains("uuid[]")),Nil,clue)
      // One hashed set a statement, made once.
      assertEquals((filters.count(_.contains("hashed SubPlan")),sets),(1,List(1.0)),clue)
    }
    // What a search under the scope sends is that statement; without a scope the statement has no such test.
    val (result,sent)=searches.sent(index.search("a",lexical(word),scope,None,ReadBudget.unrestricted))
    assertEquals(sent,List(index.bound(lexical(word)).sql,index.pageStatement(index.statement("a",lexical(word),None,None,LegPass.Index,Some(literal)),lexical(word)).sql))
    assertEquals((sent.last.sliding(scopeNow.length).count(_==scopeNow),sent.last.contains(scopeBefore),index.statement("a",lexical(word),None,None).sql.contains("named(id)")),(1,false,false))
    // The page is the one of the release before: its statement, kept in this suite and run here.
    for(q <- List(lexical(word),lexical(word).copy(limit=1,offset=1),lexical("third"),hybrid(word)); reader <- List("a","c")) {
      val vector=Option.when(q.mode==SearchMode.Hybrid)(east)
      val now=index.statement(reader,q,vector,searches.stored(q),LegPass.Index,Some(literal)); val earlier=before(store,reader,q,vector,Some(literal))
      assertEquals(searches.answered(index.pageStatement(now,q)),searches.answered(index.pageStatement(earlier,q)),s"$reader $q")
    }
    assertEquals((searches.shown(result),result.total),(searches.answered(index.pageStatement(before(store,"a",lexical(word),None,Some(literal)),lexical(word))),2))
    assertEquals(pieces(result),Map(s.late -> holding(3,"third"),s.inner -> holding(3,"fifth")))
  }}

  /** A connection factory that sees the working memory of a session where a search prepares a statement that reads
    * the word lists, and again when that transaction has ended. `options`: the session's startup options. */
  private final class MemorySeen(options: Option[String]) extends ponygirls.runtime.JdbcConnectionFactory {
    val inside=new java.util.concurrent.ConcurrentLinkedQueue[String]()
    val after=new java.util.concurrent.ConcurrentLinkedQueue[String]()
    private def memory(c: java.sql.Connection): String = scala.util.Using.resource(c.createStatement()) { statement => scala.util.Using.resource(statement.executeQuery("SELECT current_setting('work_mem')")) { rows => rows.next(); rows.getString(1) } }
    def open(url: String,properties: java.util.Properties): java.sql.Connection = {
      val own=new java.util.Properties(); own.putAll(properties); options.foreach(own.setProperty("options",_))
      val c=java.sql.DriverManager.getConnection(url,own)
      var read=false
      java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](classOf[java.sql.Connection]),new java.lang.reflect.InvocationHandler {
        def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
          val args=Option(raw).getOrElse(Array.empty[AnyRef])
          if(method.getName=="prepareStatement") args.headOption.foreach { case sql: String if sql.contains("ch_search_words") => inside.add(memory(c)); read=true; case _ => () }
          val result=try method.invoke(c,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
          // The transaction of the read has ended: the session's value, read in a transaction of its own.
          if(read && Set("commit","rollback")(method.getName) && args.isEmpty) { read=false; after.add(memory(c)); if(!c.getAutoCommit) c.rollback() }
          result
        }
      }).asInstanceOf[java.sql.Connection]
    }
    def taken(): (List[String],List[String]) = (Iterator.continually(inside.poll()).takeWhile(_!=null).toList,Iterator.continually(after.poll()).takeWhile(_!=null).toList)
  }

  test("specified: a lexical search with a text runs with at least 64 MB of working memory, in its transaction alone; a session with more keeps it; a hybrid search keeps the session's") { database { (store,_) =>
    val s=sessions(store)
    assertEquals(SearchPolicy.minimumListWorkMemory,"64MB")
    def watched(options: Option[String])(run: (PostgresSearch,PostgresSearch,MemorySeen) => Unit): Unit = {
      val seen=new MemorySeen(options)
      val db=Database.withFactory(store.config,IndexProfileCatalog.current(store.config),seen)
      val archive=new PostgresArchive(db,store.config)
      // The statement for few matches, and the statement for many matches.
      try run(new PostgresSearch(db,archive,store.config,SemanticLegBudget.production,LexicalRanking.production),new PostgresSearch(db,archive,store.config,SemanticLegBudget.production,LexicalRanking(0,1,-1,3)),seen) finally db.close()
    }
    val session=store.db.transaction(c => Sql.one(c,"SELECT current_setting('work_mem')")(_.getString(1))).get
    assertEquals(session,"4MB","the fixture's sessions have PostgreSQL's default")
    watched(None) { (few,many,seen) =>
      val scope=SessionScope(List(s.late,s.early),Nil)
      for(index <- List(few,many); within <- List(SessionScope.none,scope)) {
        seen.taken()
        assertEquals(index.search("a",lexical(word),within,None,ReadBudget.unrestricted).total,if(within.isEmpty) 4 else 2)
        // The count and the page statement, both inside; afterwards the session has its own value again.
        assertEquals(seen.taken(),(List("64MB","64MB"),List("4MB")),s"$within")
        // A hybrid search leaves the working memory as the session has it: it is also what the vector scan's memory is a multiple of.
        assertEquals(index.search("a",hybrid(word),within,Some(east),ReadBudget.unrestricted).hits.nonEmpty,true)
        val (inside,after)=seen.taken()
        assertEquals((inside.distinct,inside.size>=2,after),(List("4MB"),true,List("4MB")),s"$within")
      }
    }
    // A session that has more keeps it, inside and afterwards.
    watched(Some("-c work_mem=128MB")) { (few,many,seen) =>
      for(index <- List(few,many)) {
        assertEquals(index.search("a",lexical(word),None).total,4)
        assertEquals(seen.taken(),(List("128MB","128MB"),List("128MB")))
        index.search("a",hybrid(word),Some(east))
        assertEquals(seen.taken()._1.distinct,List("128MB"))
      }
    }
  }}

  /** An archive of a size at which the planner chooses for the lists as it does on a large one (the cases say how
    * that was established). 90 sessions of reader `a` and 6 of another owner whom the reader may not read, each
    * of the project `crowd`, with one piece of its own publication at ordinal 0 that holds no word of a case, and 300 list rows more at the
    * ordinals 1 to 300, written here by SQL as rows of the published generation (search rows without a list's
    * trigger and with a vector of another number of dimensions, which no semantic leg reads; lists of thirty filler
    * words). By the session's kind:
    *
    *  - `dense` (30, and the 6 hidden ones): the word at every ordinal that 5 does not divide, 240 rows, 51 of them
    *    below ordinal 64;
    *  - `sparse` (30): the word at the ordinals 10, 70, 140 and 210;
    *  - `bare` (30): no word.
    *
    * A row with the word holds the second word at an even ordinal. Every tenth session, in the order of the ids,
    * holds `rareword` at ordinal 7. */
  private final case class Crowd(dense: List[UUID],sparse: List[UUID],bare: List[UUID],hidden: List[UUID]) {
    val own=dense++sparse++bare
    /** The lists that hold the word: the reader's, and those of every owner. */
    val (matching,listed)=(30*240+30*4,36*240+30*4)
    /** With 8 pieces a session and a window of 64 ordinals: the entries of the index of a list's place for the
      * corpus below the window (ordinals 0 to 63 of 90 sessions) and the matching rows there; the entries from the
      * window on of the 60 sessions with fewer than 8 below it (ordinals 64 to 300) and the matching rows there. */
    val (belowEntries,below,beyondEntries,beyond)=(90*64,30*51+30,60*237,30*3)
    /** What the two steps find, and what is picked: 8 of each dense session, 4 of each sparse one. */
    val (found,picked)=(30*51+30+30*3,30*8+30*4)
  }
  private def crowd(store: PostgresStore): Crowd = {
    // The rows that this fixture writes by SQL are pieces that no semantic leg reads: of the form `piece` by a vector
    // of another number of dimensions in the search row, as said above. In a space of the form `text` the same rows are
    // served pieces without a reference, each with a vector in its search row: a break of that form's invariant I1T
    // (the unit of the stored vectors, SV.R5), which the fixture plants and says so. No leg reads them there either:
    // a leg of that form reaches a piece through its reference, and so does the lexical leg's join.
    if(form==SpaceForm.Text) store.breaking()
    val crowded=plain.copy(project=Some("crowd"),startedAt=Some("2026-01-10T00:00:00Z"))
    val own=List.tabulate(90)(n => session(store,"a",s"crowd-$n",List(s"nothing crowd $n"),crowded))
    val hidden=List.tabulate(6)(n => session(store,"c",s"crowd-hidden-$n",List(s"nothing hidden $n"),crowded))
    val (dense,sparse,bare)=(own.zipWithIndex.collect { case (id,n) if n%3==0 => id },own.zipWithIndex.collect { case (id,n) if n%3==1 => id },own.zipWithIndex.collect { case (id,n) if n%3==2 => id })
    def literal(ids: List[UUID]): String = ids.map(_.toString).mkString("{",",","}")
    store.db.transaction { c =>
      // No trigger writes a list for these search rows, and no foreign key is checked row by row.
      Sql.exec(c,"SET LOCAL session_replication_role = replica")
      Sql.exec(c,s"""WITH own AS(SELECT s.id AS session_id,s.published AS generation,g.revision,g.profile,CASE WHEN s.id=ANY(?::uuid[]) THEN 0 WHEN s.id=ANY(?::uuid[]) THEN 1 ELSE 2 END AS kind,row_number() OVER(ORDER BY s.id) AS n
          FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=ANY(?::uuid[])),
        planned AS MATERIALIZED(SELECT gen_random_uuid() AS id,own.session_id,own.generation,own.revision,own.profile,o AS ordinal,
          CASE WHEN own.kind=0 AND o%5<>0 OR own.kind=1 AND o IN(10,70,140,210) THEN '$word '||CASE WHEN o%2=0 THEN '$alsoWord ' ELSE '' END ELSE '' END||CASE WHEN o=7 AND own.n%10=0 THEN 'rareword ' ELSE '' END
            ||(SELECT string_agg('w'||((own.n*31+o*17+j*7)%5000),' ') FROM generate_series(1,30) j) AS text
          FROM own CROSS JOIN generate_series(1,300) o),
        chunks AS(INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) SELECT id,generation,jsonb_build_object('text',text),''::tsvector,NULL,ordinal FROM planned),
        searched AS(INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT id,generation,session_id,revision,profile,''::tsvector,?::vector,ordinal FROM planned)
        INSERT INTO ch_search_words(id,generation,session_id,revision,profile,ordinal,words) SELECT id,generation,session_id,revision,profile,ordinal,to_tsvector('english',text) FROM planned""",
        literal(dense++hidden),literal(sparse),literal(own++hidden),List.fill(SearchPolicy.dimensions(store.config)+1)(1).mkString("[",",","]"))
    }
    // Cases of this fixture compare the rows a scan of the word index returned: no entry of it stays pending. And
    // the planner's estimates are to be of these rows (as `probed` says).
    settled(store)
    store.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val made=Crowd(dense,sparse,bare,hidden)
    assertEquals((lists(store,"true"),lists(store,"words @@ websearch_to_tsquery('english',?)",word),lists(store,"words @@ websearch_to_tsquery('english',?) AND session_id=ANY(?::uuid[])",word,literal(own)),
      lists(store,"words @@ websearch_to_tsquery('english',?) AND session_id=ANY(?::uuid[]) AND ordinal<64",word,literal(own))),(96*301,made.listed,made.matching,made.below))
    // The index of a list's place is as a start leaves it: no statistics of its expression after the ANALYZE.
    assertEquals(store.db.transaction(c => Sql.one(c,"SELECT (SELECT count(*) FROM pg_statistic WHERE starelid=to_regclass(?)),(SELECT attstattarget FROM pg_attribute WHERE attrelid=to_regclass(?) AND attnum=1)",Database.placeIndex,Database.placeIndex)(r => (r.getInt(1),r.getInt(2)))),Some((0,0)))
    made
  }
  test("specified: each of the two steps reads the lists by one intersection of the index of a list's place with the word index and joins its rows with the corpus by one hash join; where the two steps decide, no other row of the lists is read but the picked pieces' lists") { database { (store,searches) =>
    val s=crowd(store)
    // What the cases of this fixture are meant to catch, each a form that was measured to fail on a copy of
    // production's size (the probe of 2026-12-06, 6.2 million lists): a step that leaves the words' condition out
    // of the fence or lets the planner see the query (the index of the place alone, the words tested on every list
    // of the reader's sessions: here a scan that asks one index and returns 5,760 or 14,220 rows); a step that
    // joins the lists with the sessions or asks `IN` (a loop over the sessions with the word's bitmap built for
    // each: an index asked 90 times); one step that reads `matched` (the word index alone, 8,760 rows); a count
    // that reads `matched` although the steps decide.
    // That the plans here are those of a large archive: the planner has no statistics of `words` and none of the
    // index's expression, so its estimates for both conditions are fixed shares of the table's rows (0.5 % for
    // the words, 5 % for an array of sessions whose length it does not know), here as there; what it compares is
    // the cost of fetching the rows one index finds against the cost of asking the other index too, and both grow
    // with the table (the probe's report, section 4.3, has the arithmetic). The plans are read here at this size,
    // executed; the probe read the same shape on its copy in every run, and with the statistics of up to fifty
    // times the rows. What this suite cannot hold is the choice at production's size itself: the cost of a fetch
    // depends on the pages the table has, and planning here with the catalog's row counts multiplied (the probe's
    // way) leaves the pages as they are; tried with 200 times the rows, the second step and the scoped `matched`
    // then take the word index alone, because 29,000 lists on 2,500 pages are cheaper to fetch than 230,000 index
    // entries are to read, which no table of that many rows offers.
    // 500 ranked whole: the two steps find 1,650 pieces with the word and 870 with both words.
    val index=searches.index(LexicalRanking(500,8,-1,64))
    assert(s.found>500 && s.found<s.matching)
    for(q <- List(lexical(word),hybrid(word),lexical(s"$word $alsoWord")); generic <- plans) {
      val clue=s"$q, generic plan $generic"
      val statement=index.pageStatement(index.statement("a",q,Option.when(q.mode==SearchMode.Hybrid)(east),searches.stored(q),LegPass.Index,None,Ranked.Placed),q)
      val plan=executed(store,statement,generic)
      if(q.query==word) {
        // Step 1: the entries of the corpus' sessions below the window and every list that holds the word, intersected.
        assertEquals(reads(plan,"below"),intersection(s.below),clue)
        assertEquals(reads(plan,"beyond"),intersection(s.beyond),clue)
        val asked=RankedSearches.placed(plan).collect { case (relation,node) if Set("below","beyond")(relation) && node.hcursor.get[String]("Index Name").toOption.exists(Set(Database.wordIndex,Database.placeIndex)) => (relation,node.hcursor.get[String]("Index Name").toOption.get,RankedSearches.returned(node)) }
        assertEquals(asked.toSet,Set(("below",Database.wordIndex,s.listed.toLong),("below",Database.placeIndex,s.belowEntries.toLong),("beyond",Database.wordIndex,s.listed.toLong),("beyond",Database.placeIndex,s.beyondEntries.toLong)),clue)
      } else {
        // Two words: the same intersection (the planner cannot see how many words the query has).
        assertEquals((reads(plan,"below").map(read => (read._1,read._2)),reads(plan,"beyond").map(read => (read._1,read._2))),(intersection(0).map(read => (read._1,read._2)),intersection(0).map(read => (read._1,read._2))),clue)
      }
      // The rows of each step meet the corpus in one hash join, which is a full join in the plan.
      assertEquals((joined(plan,"below"),joined(plan,"beyond")),(List(("Hash Join","Full")),List(("Hash Join","Full"))),clue)
      // The two steps found more pieces than are ranked whole: `matched` was not read.
      assertEquals(reads(plan,"matched").map(read => (read._2.flatMap(_._2).distinct,read._3)),List((List(0.0),Some(0L))),clue)
      val tables=RankedSearches.placed(plan).collect { case ("matched",node) if node.hcursor.get[String]("Relation Name").toOption.nonEmpty => node.hcursor.get[Double]("Actual Loops").toOption.get }
      assert(tables.nonEmpty && tables.forall(_==0.0),s"$clue: a table was read in `matched`: $tables")
      // Outside the two steps the lists are read one by its key, a picked piece's (and in hybrid a nearest piece's).
      val elsewhere=RankedSearches.placed(plan).collect { case (relation,node) if !Set("below","beyond","matched")(relation) && node.hcursor.get[String]("Relation Name").toOption.contains("ch_search_words") => node.hcursor.get[String]("Index Name").toOption }
      assert(elsewhere.nonEmpty && elsewhere.forall(_.contains("ch_search_words_pkey")),s"$clue: $elsewhere")
    }
    // The lists that are ranked are the picked pieces': 8 of each dense session, 4 of each sparse one, of 7,320.
    List(lexical(word),hybrid(word)).foreach { q =>
      val plan=explained(store,"ANALYZE,VERBOSE",index.pageStatement(index.statement("a",q,Option.when(q.mode==SearchMode.Hybrid)(east),searches.stored(q),LegPass.Index,None,Ranked.Placed),q))
      val computing=RankedSearches.nodes(plan).filter(_.hcursor.get[List[String]]("Output").toOption.exists(_.exists(_.startsWith("ts_rank_cd("))))
      assert(computing.nonEmpty,plan)
      assertEquals(computing.map(RankedSearches.returned).sum,s.picked.toLong,q.mode.toString)
      // No step hands a list on: the fence returns the rows without their lists.
      val handed=RankedSearches.placed(plan).collect { case (relation,node) if Set("below","beyond","win","rest","head","unfinished","bounded")(relation) => node.hcursor.get[List[String]]("Output").toOption.toList.flatten }.flatten
      assertEquals(handed.filter(_.contains("words")),Nil,q.mode.toString)
    }
    // The answers on this archive: the statement through the index and the one that reads every matching row.
    for(q <- List(lexical(word),hybrid(word),lexical(s"$word $alsoWord")); ranked <- List(500,869,870,s.found-1,s.found,s.matching-1,s.matching)) {
      val two=searches.index(LexicalRanking(ranked,8,-1,64)); val vector=Option.when(q.mode==SearchMode.Hybrid)(east)
      assertEquals(searches.answered(two.pageStatement(two.statement("a",q,vector,searches.stored(q),LegPass.Index,None,Ranked.Placed),q)),searches.answered(two.pageStatement(two.statement("a",q,vector,searches.stored(q),LegPass.Index,None,true),q)),s"$q, $ranked ranked whole")
    }
    assertEquals(searches.answered(index.pageStatement(index.statement("a",lexical(word),None,None,LegPass.Index,None,Ranked.Placed),lexical(word)))._1,60)
  }}

  test("specified: under a filter that leaves the planner few sessions the rows of each step are still joined with the corpus by a hash join") { database { (store,searches) =>
    val s=crowd(store)
    // Meant to catch the inner join: the planner takes the corpus under a filter for a few sessions and a fence
    // for a few rows, and could loop over one for each row of the other, where a filter in fact leaves thousands
    // of sessions and a fence returns hundreds of thousands of rows. A full join is hashed (or merged) whatever
    // the two estimates are. Every session of the fixture passes these filters, and the planner estimates one.
    // Tried once with the inner join put back (2026-12-06, PostgreSQL 18.7): this case failed, the first step a
    // nested loop over its 1,560 rows with the corpus scanned for each; so did the case of the two steps without a
    // filter, alike, and the case of the scope by the join's type alone (a hash join there).
    val index=searches.index(LexicalRanking(1000,8,-1,64))
    for(filter <- List(unfiltered.copy(project=Some("crowd")),unfiltered.copy(project=Some("crowd"),after=Some("2000-01-01T00:00:00Z"),before=Some("2100-01-01T00:00:00Z"))); generic <- plans) {
      val q=lexical(word,filter)
      val statement=index.pageStatement(index.statement("a",q,None,None,LegPass.Index,None,Ranked.Placed),q)
      val plan=executed(store,statement,generic)
      val estimated=RankedSearches.placed(plan).collect { case ("corpus",node) if node.hcursor.get[String]("Subplan Name").toOption.contains("CTE corpus") => (node.hcursor.get[Double]("Plan Rows").toOption.get,RankedSearches.returned(node)) }
      val clue=s"$filter, generic plan $generic: the corpus estimated and returned $estimated"
      assertEquals(estimated.map(_._2),List(90L),clue)
      assert(estimated.forall(_._1<=5),clue)
      assertEquals((reads(plan,"below"),reads(plan,"beyond")),(intersection(s.below),intersection(s.beyond)),clue)
      assertEquals((joined(plan,"below"),joined(plan,"beyond")),(List(("Hash Join","Full")),List(("Hash Join","Full"))),clue)
    }
  }}

  test("specified: under a scope the statement for many matches reads the lists by one intersection of the index of a list's place with the word index, at every ordinal, and joins its rows with the corpus by one hash join") { database { (store,searches) =>
    val s=crowd(store)
    // Meant to catch `matched` written as a join of the lists with the corpus beside the array (the index of the
    // place alone, the words tested on every list of the scope's sessions: 3,010 rows from one index), and
    // `matched` left as it was (the word index alone: 8,760 rows, of every owner).
    // 5 dense and 5 sparse sessions, and 2 that the reader may not read.
    val within=s.dense.take(5)++s.sparse.take(5)++s.hidden.take(2)
    val literal=within.map(_.toString).sorted.mkString("{",",","}")
    val (entries,rows)=(10*301,5*240+5*4)
    for(ranked <- List(0,rows); q <- List(lexical(word),hybrid(word),lexical(s"\"$word $alsoWord\"")); generic <- plans) {
      val clue=s"$ranked ranked whole, $q, generic plan $generic"
      val index=searches.index(LexicalRanking(ranked,8,-1,64))
      val vector=Option.when(q.mode==SearchMode.Hybrid)(east)
      val statement=index.pageStatement(index.statement("a",q,vector,searches.stored(q),if(q.mode==SearchMode.Hybrid) LegPass.Exact else LegPass.Index,Some(literal),Ranked.Placed),q)
      val plan=executed(store,statement,generic)
      if(q.query==word) {
        assertEquals(reads(plan,"matched"),intersection(rows),clue)
        val asked=RankedSearches.placed(plan).collect { case ("matched",node) if node.hcursor.get[String]("Index Name").toOption.exists(Set(Database.wordIndex,Database.placeIndex)) => (node.hcursor.get[String]("Index Name").toOption.get,RankedSearches.returned(node)) }
        assertEquals(asked.toSet,Set((Database.wordIndex,s.listed.toLong),(Database.placeIndex,entries.toLong)),clue)
      } else {
        // A phrase: the index is asked for its words together (the rows at an even ordinal), and the lists are
        // read to compare the places: the word stands directly before the second word in each of them.
        assertEquals(reads(plan,"matched"),intersection(5*120+5*4),clue)
      }
      assertEquals(joined(plan,"matched"),List(("Hash Join","Full")),clue)
      // After `matched` nothing joins, as before.
      val steps=Set("whole","many","head","unfinished","picked")
      assertEquals(RankedSearches.placed(plan).collect { case (relation,node) if steps(relation) && (kind(node).contains("Join") || kind(node)=="Nested Loop") => kind(node) },Nil,clue)
      assertEquals(searches.answered(statement),searches.answered(index.pageStatement(index.statement("a",q,vector,searches.stored(q),if(q.mode==SearchMode.Hybrid) LegPass.Exact else LegPass.Index,Some(literal),true),q)),clue)
    }
  }}

  test("specified: no statement but the forms for many matches that read through it asks the index of a list's place: not the statements for few matches, the statement that reads every matching row, the count or the archive's search") { database { (store,searches) =>
    val s=crowd(store)
    // Meant to catch a statement whose plan the index changes without the unit having changed its text (an index
    // on the session itself changed 21 of 33 kinds of the release's statements on the probe's copy), and a scoped
    // statement for few matches that reaches its rows through the scope's sessions instead of the word index.
    val within=s.dense.take(5)++s.sparse.take(5)
    val literal=within.map(_.toString).sorted.mkString("{",",","}")
    val product=searches.product
    val many=searches.index(LexicalRanking(0,8,-1,64))
    val parsed=ArchiveExpression.parse(word)
    val archive=store.archiveIndex.statement("a",ArchiveQuery(word,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,false),parsed,if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(ArchiveVector(_,east)),None,Option.when(parsed.mode!=SearchMode.Lexical)(PostgresAdapter.stored(store.db,store.config)))
    val unchanged=List[(String,SearchStatement)](
      "few, lexical" -> product.pageStatement(product.statement("a",lexical("rareword"),None,None),lexical("rareword")),
      "few, lexical, the frequent word" -> product.pageStatement(product.statement("a",lexical(word),None,None),lexical(word)),
      "few, hybrid" -> product.pageStatement(product.statement("a",hybrid("rareword"),Some(east),searches.stored(hybrid("rareword"))),hybrid("rareword")),
      "few, lexical, a scope" -> product.pageStatement(product.statement("a",lexical(word),None,None,LegPass.Index,Some(literal)),lexical(word)),
      "few, hybrid, a scope" -> product.pageStatement(product.statement("a",hybrid(word),Some(east),searches.stored(hybrid(word)),LegPass.Exact,Some(literal)),hybrid(word)),
      "many, every matching row, lexical" -> many.pageStatement(many.statement("a",lexical(word),None,None,LegPass.Index,None,true),lexical(word)),
      "many, every matching row, hybrid" -> many.pageStatement(many.statement("a",hybrid(word),Some(east),searches.stored(hybrid(word)),LegPass.Index,None,true),hybrid(word)),
      "many, every matching row, a scope" -> many.pageStatement(many.statement("a",lexical(word),None,None,LegPass.Index,Some(literal),true),lexical(word)),
      "the count" -> product.bound(lexical(word)),
      "the archive's search" -> SearchStatement(archive.text,archive.args))
    for((name,statement) <- unchanged; generic <- plans) {
      val asked=indexes(executed(store,statement,generic))
      assert(!asked(Database.placeIndex),s"$name, generic plan $generic: $asked")
      // Each reaches the lists through the word index (the archive's search and hybrid's nearest pieces also by key).
      assert(asked(Database.wordIndex),s"$name, generic plan $generic: $asked")
    }
    // The control: the forms through the index do ask it, on this archive.
    assert(indexes(executed(store,many.pageStatement(many.statement("a",lexical(word),None,None,LegPass.Index,None,Ranked.Placed),lexical(word)),false))(Database.placeIndex))
    // The scoped statement for few matches on this archive: the word index alone, each of its 7,320 rows of the
    // reader's and 1,440 of another owner's tested against the hashed set before its access is decided, the set
    // made once.
    for(generic <- plans) {
      val plan=executed(store,unchanged(3)._2,generic)
      val (filters,sets)=scopeTests(plan)
      assertEquals((filters.count(_.contains("hashed SubPlan")),filters.filter(_.contains("uuid[]")),sets),(1,Nil,List(1.0)),s"generic plan $generic")
      val scans=RankedSearches.nodes(plan).filter(readsLists)
      assertEquals(scans.map(node => (kind(node),RankedSearches.returned(node))),List(("Bitmap Heap Scan",(5*240+5*4).toLong)),s"generic plan $generic")
    }
  }}

  // The gate after the first step (owner decision Q103; LexicalRanking.dense), and the working memory a hybrid
  // search needs for a form through the index.

  /** Of an executed plan of the statement through the index without a scope: how often the plan of each relation
    * read a table at all (the largest number of executions of a node that reads one; 0: never), for the second
    * step (`beyond`) and for the read of every matching row (`matched`); and how often the lineage's segments
    * were probed, by the relation of the probe (the steps over `matched` stand in `read_head` and in `picked`). */
  private def gated(plan: String): (Map[String,Double],Map[String,Long]) =
    (RankedSearches.placed(plan).collect { case (relation,node) if Set("beyond","matched")(relation) && node.hcursor.get[String]("Relation Name").toOption.nonEmpty => relation -> node.hcursor.get[Double]("Actual Loops").toOption.get }.groupMapReduce(_._1)(_._2)(math.max),
      RankedSearches.probes(plan).view.filterKeys(Set("win","rest","whole","read_head","picked")).toMap)

  test("specified: the second step through the index is made for a dense text alone: one whose first step found more rows than the number times the corpus' sessions; any other reads every matching row once; the answer is the same") { database { (store,searches) =>
    val s=probed(store)
    List.tabulate(3)(n => session(store,"a",s"probe-bare-$n",List("nothing 0","nothing 1")))
    // Two pieces a session, a window of three ordinals, no piece ranked whole: where both steps are made they
    // decide the count. 7 sessions; 7 matching rows below the window (6 pieces and `mixed`'s stray row).
    assertEquals((lists(store,"words @@ websearch_to_tsquery('english',?) AND ordinal<3",word),store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_sources WHERE owner='a'")(_.getInt(1))).get),(7,7))
    def piece(count: Int,place: String): (String,Double) = (holding(count,place),density(count))
    val byTwo=Map(s.done -> piece(2,"done 1"),s.open -> piece(3,"open 3"),s.mixed -> piece(2,"mixed 1"),s.late -> piece(2,"late 4"))
    def read(dense: Int,q: SearchQuery,generic: Boolean): (Map[String,Double],Map[String,Long]) = {
      val index=searches.index(LexicalRanking(0,2,-1,3,dense=dense))
      val vector=Option.when(q.mode==SearchMode.Hybrid)(east)
      val statement=index.pageStatement(index.statement("a",q,vector,searches.stored(q),LegPass.Index,None,Ranked.Placed),q)
      val (result,sent)=searches.sent(index.search("a",q,vector))
      assertEquals(sent.tail.head,statement.sql,s"the number $dense")
      if(q.mode==SearchMode.Lexical) assertEquals(result.hits.map(hit => hit.session.id -> (hit.chunks.head.text,hit.score)).toMap,byTwo,s"the number $dense")
      else assertEquals(searches.shown(result),searches.answered(searches.product.pageStatement(searches.manyBefore("a",q,vector,None,LexicalRanking(0,2,-1,RankedSearches.wide)),q)),s"the number $dense")
      gated(executed(store,statement,generic))
    }
    // Dense: the second step read the lists, `matched` was not read, and the steps tested the rows of another
    // generation that they took. Not dense: the second step was not executed and tested nothing, nothing of
    // `below` was tested, `matched` was read once, and the steps over it tested what the statement that reads
    // every matching row tests: `mixed`'s stray row below the window, `open`'s three from it on.
    val dense=(Map("beyond" -> 1.0,"matched" -> 0.0),Map("win" -> 1L,"rest" -> 3L,"whole" -> 0L,"read_head" -> 0L,"picked" -> 0L))
    val other=(Map("beyond" -> 0.0,"matched" -> 1.0),Map("win" -> 0L,"rest" -> 0L,"whole" -> 0L,"read_head" -> 1L,"picked" -> 3L))
    // Meant to catch the gate's branches swapped (a dense text that reads `matched` although its steps decide; a
    // text that is not dense and asks the index in a second step), a gate that compares the wrong way or with the
    // wrong side of the boundary, and a product of the number and the sessions that overflows.
    for(q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val clue=s"${q.mode}, generic plan $generic"
      // 7 rows are more than 0 times 7 sessions: dense. They are not more than 1 times 7: not dense.
      assertEquals(read(0,q,generic),dense,s"$clue: the number 0")
      assertEquals(read(1,q,generic),other,s"$clue: the number 1")
      List(2,SearchPolicy.rankedDensity,Int.MaxValue).foreach(number => assertEquals(read(number,q,generic),other,s"$clue: the number $number"))
    }
    // One row more below the window, a row of a replaced generation of `late` that is no piece: 8 rows are more
    // than 1 times 7 sessions, and not more than 2 times 7. The first step tests that row too.
    replaced(store,s.late,List((0,holding(6,"late stray 0"),UUID.randomUUID())))
    assertEquals(lists(store,"words @@ websearch_to_tsquery('english',?) AND ordinal<3",word),8)
    for(q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val clue=s"${q.mode}, generic plan $generic, 8 rows"
      assertEquals(read(1,q,generic),(dense._1,dense._2.updated("win",2L)),s"$clue: the number 1")
      assertEquals(read(2,q,generic),(other._1,other._2.updated("read_head",2L)),s"$clue: the number 2")
    }
  }}

  test("specified: for a text that is not dense the statement through the index reads the lists twice, in its first step and once for every matching row; its second step is not executed, and after the read it joins nothing") { database { (store,searches) =>
    val s=crowd(store)
    // Meant to catch a second step that is executed for a text that is not dense (its fence asked for no session
    // still builds the word's bitmap where the planner asks the word index first), a second read of the matching
    // rows, and steps over `matched` that join where the statement that reads every matching row asks a hashed set.
    // The word with a number that nothing reaches; and a word that is not dense by the product's number: 9 rows
    // below the window in 90 sessions.
    val rare=lists(store,"words @@ websearch_to_tsquery('english',?)","rareword")
    val rareOwn=lists(store,"words @@ websearch_to_tsquery('english',?) AND session_id=ANY(?::uuid[])","rareword",s.own.map(_.toString).mkString("{",",","}"))
    assert(rareOwn>0 && rareOwn<=SearchPolicy.rankedDensity*s.own.size && s.below>SearchPolicy.rankedDensity*s.own.size,s"$rareOwn rows of the rare word")
    val after=Set("whole","many","read_head","read_unfinished","picked")
    val member="""ANY \(\(*[\w.]+ = \((hashed )?SubPlan""".r
    for((text,number,below,listed) <- List((word,Int.MaxValue,s.below,s.listed),("rareword",SearchPolicy.rankedDensity,rareOwn,rare)); mode <- List(SearchMode.Lexical,SearchMode.Hybrid); generic <- plans) {
      val q=SearchQuery(text,mode,unfiltered,100,0); val vector=Option.when(mode==SearchMode.Hybrid)(east)
      val clue=s"$text, the number $number, $mode, generic plan $generic"
      val index=searches.index(LexicalRanking(0,8,-1,64,dense=number))
      val statement=index.pageStatement(index.statement("a",q,vector,searches.stored(q),LegPass.Index,None,Ranked.Placed),q)
      val plan=executed(store,statement,generic)
      // The first step: one intersection. The second: planned as one, and no node of it executed, no row, no page.
      assertEquals(reads(plan,"below"),intersection(below),clue)
      assertEquals(reads(plan,"beyond"),List(("Bitmap Heap Scan",List(Database.wordIndex -> Some(0.0),Database.placeIndex -> Some(0.0)),Some(0L))),clue)
      val second=RankedSearches.placed(plan).collect { case ("beyond",node) => node }
      assertEquals(second.map(_.hcursor.get[Double]("Actual Loops").toOption.get).distinct,List(0.0),clue)
      assertEquals(second.flatMap(node => List("Exact Heap Blocks","Lossy Heap Blocks").flatMap(node.hcursor.get[Long](_).toOption)).filter(_>0),Nil,clue)
      // Every matching row is read once, through the word index alone, as the other statement reads it.
      assertEquals(reads(plan,"matched"),List(("Bitmap Heap Scan",List(Database.wordIndex -> Some(1.0)),Some(listed.toLong))),clue)
      // So the word index is asked twice in all, and the index of a list's place once.
      val asked=RankedSearches.nodes(plan).flatMap(node => node.hcursor.get[String]("Index Name").toOption.filter(Set(Database.wordIndex,Database.placeIndex)).map(_ -> node.hcursor.get[Double]("Actual Loops").toOption.get)).filter(_._2>0)
      assertEquals(asked.groupMapReduce(_._1)(_._2)(_+_),Map(Database.wordIndex -> 2.0,Database.placeIndex -> 1.0),clue)
      // After the read nothing joins, and the two memberships of the second step over `matched` are of a hashed set.
      val nodes=RankedSearches.placed(plan).collect { case (relation,node) if after(relation) => node }
      assertEquals(nodes.map(kind).filter(name => name.contains("Join") || name=="Nested Loop"),Nil,clue)
      assertEquals(nodes.flatMap(_.hcursor.get[String]("Filter").toOption).flatMap(member.findAllMatchIn).map(_.group(1)),List.fill(2)("hashed "),clue)
      // The answer is the one of the statement that reads every matching row, and of a dense reading of the text.
      val every=searches.answered(index.pageStatement(index.statement("a",q,vector,searches.stored(q),LegPass.Index,None,true),q))
      assertEquals(searches.answered(statement),every,clue)
      val made=searches.index(LexicalRanking(0,8,-1,64,dense=0))
      assertEquals(searches.answered(made.pageStatement(made.statement("a",q,vector,searches.stored(q),LegPass.Index,None,Ranked.Placed),q)),every,clue)
    }
  }}

  test("specified: a hybrid search is sent a form through the index only where its session has the lists' working memory; with less it is sent the statement that reads every matching row, to the character, and answers the same") { database { (store,_) =>
    val s=sessions(store)
    val scope=SessionScope(List(s.late,s.early,s.tied),Nil)
    val literal=List(s.late,s.early,s.tied).map(_.toString).sorted.mkString("{",",","}")
    // Every text with an indexable part goes to the statement for many matches.
    val ranking=LexicalRanking(0,1,-1,3)
    /** What a search sends, and answers, on a pool whose sessions have `memory` of `work_mem`. */
    def searched(memory: String,q: SearchQuery,within: Boolean,ranked: LexicalRanking=ranking): (SearchResult,List[String]) = {
      val searches=new RankedSearches(store.config,memory)
      try {
        val index=searches.index(ranked)
        searches.sent(index.search("a",q,if(within) scope else SessionScope.none,Option.when(q.mode==SearchMode.Hybrid)(east),ReadBudget.unrestricted))
      } finally searches.close()
    }
    val builder=new PostgresSearch(store.db,store.postgres,store.config,SemanticLegBudget.production,ranking)
    for(within <- List(false,true)) {
      val q=hybrid(word)
      // Under a scope the semantic leg ranks exactly; without one the first pass is through the vector index.
      val pass=if(within) LegPass.Exact else LegPass.Index
      val every=builder.pageStatement(builder.statement("a",q,Some(east),Some(PostgresAdapter.stored(store.db,store.config)),pass,Option.when(within)(literal),true),q).sql
      val through=builder.pageStatement(builder.statement("a",q,Some(east),Some(PostgresAdapter.stored(store.db,store.config)),pass,Option.when(within)(literal),Ranked.Placed),q).sql
      assert(every!=through && !every.contains(RankedSearches.throughPlace) && through.contains(RankedSearches.throughPlace))
      // Less than 64 MB, to the kilobyte below it: the statement that reads every matching row, as the builder of
      // before the index gives it (its digests are held by the case of the texts). 64 MB and more: through the index.
      val answers=List("4MB" -> every,"16MB" -> every,"65535kB" -> every,"64MB" -> through,"65536kB" -> through,"128MB" -> through).map { (memory,statement) =>
        val (result,sent)=searched(memory,q,within)
        assertEquals((sent.head,sent(1)),(builder.bound(q).sql,statement),s"$memory, a scope $within")
        // A second pass of the search is the same kind of statement.
        assertEquals(sent.tail.map(_.contains(RankedSearches.throughPlace)).distinct,List(statement==through),s"$memory, a scope $within")
        result
      }
      assertEquals(answers.distinct.size,1,s"a scope $within")
      // And the answer of a search from which the forms are withheld.
      assertEquals(searched("64MB",q,within,ranking.copy(place=PlaceForms.Withheld))._1,answers.head,s"a scope $within")
      // A lexical search gives its transaction the memory and is sent the form through the index whatever the session has.
      val lexicalSent=searched("16MB",lexical(word),within)._2
      assertEquals(lexicalSent.tail,List(builder.pageStatement(builder.statement("a",lexical(word),None,None,LegPass.Index,Option.when(within)(literal),Ranked.Placed),lexical(word)).sql),s"a scope $within")
    }
    // The scoped statement for few matches keeps its scope clause whatever the session has: it needs no memory.
    val few=new RankedSearches(store.config,"16MB")
    try {
      val (_,sent)=few.sent(few.product.search("a",hybrid(word),scope,Some(east),ReadBudget.unrestricted))
      assertEquals(sent.tail.map(text => (text.sliding(scopeNow.length).count(_==scopeNow),text.contains(RankedSearches.manyMatches))),List((1,false)))
    } finally few.close()
  }}

  // A corpus too small for the window to prove the count (unit U10, correction B2): its sessions times the window
  // are no more than the pieces ranked whole.

  /** Of an executed plan of the statement through the index without a scope: how often the plan of each of the
    * three reads of the lists read a table at all (the largest number of executions of a node that reads one). */
  private def fences(plan: String): Map[String,Double] = RankedSearches.placed(plan).collect { case (relation,node) if Set("below","beyond","matched")(relation) && node.hcursor.get[String]("Relation Name").toOption.nonEmpty =>
    relation -> node.hcursor.get[Double]("Actual Loops").toOption.get }.groupMapReduce(_._1)(_._2)(math.max)

  test("specified: a corpus whose sessions times the window are no more than the pieces ranked whole makes no step through the index: every matching row is read once; one session more, or one piece fewer ranked whole, and the first step is made") { database { (store,searches) =>
    val s=probed(store)
    List.tabulate(3)(n => session(store,"a",s"probe-bare-$n",List("nothing 0","nothing 1")))
    // 7 sessions, a window of three ordinals: the line is at 21 pieces ranked whole. The text is dense wherever
    // the first step is made (the gate at 0), and has 20 matching rows and 19 pieces: with 20 and more ranked
    // whole every piece is ranked, whichever way.
    def piece(count: Int,place: String): (String,Double) = (holding(count,place),density(count))
    val whole=Map(s.done -> piece(8,"done 7"),s.open -> piece(5,"open 5"),s.mixed -> piece(5,"mixed 4"),s.late -> piece(3,"late 5"))
    def read(ranked: Int,q: SearchQuery,generic: Boolean): Map[String,Double] = {
      val index=searches.index(LexicalRanking(ranked,2,-1,3,dense=0))
      val vector=Option.when(q.mode==SearchMode.Hybrid)(east)
      val statement=index.pageStatement(index.statement("a",q,vector,searches.stored(q),LegPass.Index,None,Ranked.Placed),q)
      val (result,sent)=searches.sent(index.search("a",q,vector))
      assertEquals(sent.tail.head,statement.sql,s"$ranked ranked whole")
      if(q.mode==SearchMode.Lexical) assertEquals(result.hits.map(hit => hit.session.id -> (hit.chunks.head.text,hit.score)).toMap,whole,s"$ranked ranked whole")
      else assertEquals(searches.shown(result),searches.answered(searches.product.pageStatement(searches.manyBefore("a",q,vector,None,LexicalRanking(ranked,2,-1,RankedSearches.wide)),q)),s"$ranked ranked whole")
      fences(executed(store,statement,generic))
    }
    // Meant to catch a first step that is made for a corpus under the line (a count of `below` that is evaluated
    // although the corpus' size has answered), the line compared the wrong way or on its wrong side, and a product
    // of the sessions and the window that overflows.
    val under=Map("below" -> 0.0,"beyond" -> 0.0,"matched" -> 1.0)
    // Over the line the two steps are made; they find 12 pieces, no more than are ranked whole, and every matching row is read too.
    val over=Map("below" -> 1.0,"beyond" -> 1.0,"matched" -> 1.0)
    for(q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val clue=s"${q.mode}, generic plan $generic"
      // 7 times 3 are more than 20; they are not more than 21, nor than the product's number or the largest.
      assertEquals(read(20,q,generic),over,s"$clue: 20 ranked whole")
      List(21,22,SearchPolicy.rankedPieces,Int.MaxValue).foreach(ranked => assertEquals(read(ranked,q,generic),under,s"$clue: $ranked ranked whole"))
    }
    // One session more: 8 times 3 are more than 21 and 23, and not more than 24.
    session(store,"a","probe-bare-more",List("nothing 0"))
    for(q <- List(lexical(word),hybrid(word)); generic <- plans) {
      val clue=s"${q.mode}, generic plan $generic, 8 sessions"
      List(21,23).foreach(ranked => assertEquals(read(ranked,q,generic),over,s"$clue: $ranked ranked whole"))
      assertEquals(read(24,q,generic),under,s"$clue: 24 ranked whole")
    }
    // A window above every ordinal with the largest number of pieces ranked whole: 8 times 2,147,483,647 are more.
    val wide=searches.index(LexicalRanking(Int.MaxValue,2,-1,RankedSearches.wide,dense=0))
    assertEquals(fences(executed(store,wide.pageStatement(wide.statement("a",lexical(word),None,None,LegPass.Index,None,Ranked.Placed),lexical(word)),false)).get("below"),Some(1.0))
  }}

  test("specified: for a corpus under the line the statement through the index asks neither index for a step: no node of either step is executed, every matching row is read once through the word index, and after the read it joins nothing") { database { (store,searches) =>
    val s=crowd(store)
    // Meant to catch a first step that is executed for a corpus under the line, whatever it then does with its
    // rows, and a read of every matching row that is not the other statement's.
    // 90 sessions and the product's window: the line is at 5,760 pieces ranked whole. The reader's 7,320 pieces
    // are more: the steps over `matched` pick 360.
    val line=s.own.size*SearchPolicy.rankedWindow
    assert(line<s.matching)
    val after=Set("whole","many","read_head","read_unfinished","picked")
    for(mode <- List(SearchMode.Lexical,SearchMode.Hybrid); generic <- plans) {
      val q=SearchQuery(word,mode,unfiltered,100,0); val vector=Option.when(mode==SearchMode.Hybrid)(east)
      val clue=s"$mode, generic plan $generic"
      val index=searches.index(LexicalRanking(line,8,-1,SearchPolicy.rankedWindow,dense=0))
      val statement=index.pageStatement(index.statement("a",q,vector,searches.stored(q),LegPass.Index,None,Ranked.Placed),q)
      val plan=executed(store,statement,generic)
      // Both steps are planned as one intersection each, and no node of either was executed.
      val never=List(("Bitmap Heap Scan",List(Database.wordIndex -> Some(0.0),Database.placeIndex -> Some(0.0)),Some(0L)))
      assertEquals((reads(plan,"below"),reads(plan,"beyond")),(never,never),clue)
      val steps=RankedSearches.placed(plan).collect { case (relation,node) if Set("below","beyond")(relation) => node }
      assertEquals(steps.map(_.hcursor.get[Double]("Actual Loops").toOption.get).distinct,List(0.0),clue)
      assertEquals(steps.flatMap(node => List("Exact Heap Blocks","Lossy Heap Blocks").flatMap(node.hcursor.get[Long](_).toOption)).filter(_>0),Nil,clue)
      // Every matching row is read once, through the word index alone; the index of a list's place is not asked.
      assertEquals(reads(plan,"matched"),List(("Bitmap Heap Scan",List(Database.wordIndex -> Some(1.0)),Some(s.listed.toLong))),clue)
      val asked=RankedSearches.nodes(plan).flatMap(node => node.hcursor.get[String]("Index Name").toOption.filter(Set(Database.wordIndex,Database.placeIndex)).map(_ -> node.hcursor.get[Double]("Actual Loops").toOption.get)).filter(_._2>0)
      assertEquals(asked.groupMapReduce(_._1)(_._2)(_+_),Map(Database.wordIndex -> 1.0),clue)
      // After the read nothing joins.
      val nodes=RankedSearches.placed(plan).collect { case (relation,node) if after(relation) => node }
      assertEquals(nodes.map(kind).filter(name => name.contains("Join") || name=="Nested Loop"),Nil,clue)
      // The lists ranked are the picked pieces', and the answer is the one of the statement that reads every matching row.
      val every=searches.answered(index.pageStatement(index.statement("a",q,vector,searches.stored(q),LegPass.Index,None,true),q))
      assertEquals(searches.answered(statement),every,clue)
      // One piece fewer ranked whole and the corpus is over the line: the first step is one intersection, and the
      // answer the same.
      val made=searches.index(LexicalRanking(line-1,8,-1,SearchPolicy.rankedWindow,dense=0))
      val through=made.pageStatement(made.statement("a",q,vector,searches.stored(q),LegPass.Index,None,Ranked.Placed),q)
      assertEquals(reads(executed(store,through,generic),"below"),intersection(s.below),clue)
      assertEquals(searches.answered(through),every,clue)
    }
  }}

  test("specified: a piece of a profile that is not compatible is no candidate of Hybrid's lexical leg where the second step through the index reads it: in a session that the first step does not finish, from the window on") { database { (store,searches) =>
    // Two pieces a session, a window of three ordinals, no piece ranked whole. `near` is finished below the window.
    // `far` has no match below it: the second step reads its rows from the window on. The first of them holds the
    // word most often and is of a profile of another space; the next two are its first two pieces for a hybrid search.
    val near=session(store,"a","second-near",List(holding(1,"near 0"),holding(1,"near 1")),piece=place => new UUID(6L,place.toLong))
    val far=session(store,"a","second-far",List("nothing 0","nothing 1","nothing 2",holding(4,"far 3"),holding(1,"far 4"),holding(2,"far 5"),holding(3,"far 6")),piece=place => new UUID(7L,place.toLong))
    incompatible(store,List(new UUID(7L,3L)))
    val ranking=LexicalRanking(0,2,-1,3,dense=0)
    val index=searches.index(ranking)
    val q=hybrid(word)
    // Meant to catch a second step that reads the lists without hybrid's profile test (found by the campaign's
    // deliberate faults on 2026-12-06: with the test taken out of the second step's fence every case passed).
    // The pieces picked: read from the statement the search sends, cut after `picked`.
    val statement=index.pageStatement(index.statement("a",q,Some(east),searches.stored(q),LegPass.Index,None,Ranked.Placed),q)
    val (result,sent)=searches.sent(index.search("a",q,Some(east)))
    assertEquals(sent.tail.head,statement.sql)
    val cut=statement.sql.indexOf(",lexical AS MATERIALIZED(")
    assert(cut>0 && statement.sql.substring(0,cut).contains("picked AS MATERIALIZED("),statement.sql)
    val picked=store.db.transaction { c =>
      SemanticLeg.configure(c,SemanticLegBudget.production)
      Sql.rows(c,statement.sql.substring(0,cut)+" SELECT id FROM picked",statement.args.take(statement.sql.substring(0,cut).count(_=='?'))*)(_.getObject(1,classOf[UUID])).toSet
    }
    assertEquals(picked,Set(new UUID(6L,0L),new UUID(6L,1L),new UUID(7L,4L),new UUID(7L,5L)))
    // Both steps were made, and the second read `far`'s rows: the plan of the statement as sent.
    val made=RankedSearches.placed(executed(store,statement,false)).collect { case (relation,node) if Set("beyond","matched")(relation) && node.hcursor.get[String]("Relation Name").toOption.contains("ch_search_words") => relation -> node.hcursor.get[Double]("Actual Loops").toOption.get }
    assertEquals(made.toMap,Map("beyond" -> 1.0,"matched" -> 0.0))
    // The answer is the one with the forms withheld and the one of the statement before the two steps. `far` is
    // represented by its best compatible piece, which the semantic leg brings (every compatible piece of this
    // fixture is among the nearest, and the rerank credits each candidate for its own list); the piece of the
    // other space holds the word more often and would represent the session were it a candidate, which it can be
    // through the lexical leg alone.
    assertEquals((result.hits.map(_.session.id).toSet,pieces(result)(far)),(Set(near,far),holding(3,"far 6")))
    assertEquals(searches.through("a",q,SessionScope.none,Some(east))(ranking).map(searches.shown),Right(searches.shown(result)))
    assertEquals(searches.shown(result),searches.answered(searches.product.pageStatement(searches.manyBefore("a",q,Some(east),None,LexicalRanking(0,2,-1,RankedSearches.wide)),q)))
    // Lexical mode ranks the piece as any other: it is `far`'s first matching piece.
    assertEquals(pieces(searches.index(ranking).search("a",lexical(word),None))(far),holding(4,"far 3"))
  }}
}
class SearchManyMatchesTest extends SearchManyMatchesCases(SpaceForm.Text)
class SearchManyMatchesPieceTest extends SearchManyMatchesCases(SpaceForm.Piece)
