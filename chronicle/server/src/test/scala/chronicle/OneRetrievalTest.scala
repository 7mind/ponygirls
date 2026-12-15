package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.sql.ResultSet
import java.util.UUID
import ponygirls.retrieval.RetrievalMode
import ponygirls.retrieval.postgres.CandidateSql
import scala.concurrent.duration.*
import scala.util.Try

/** The statement of a search by meaning as [[PostgresSearch]] built it before the agents' door was put on the
  * retrieval of pieces (commit 5db9111d3: the branch of the semantic modes of `statement`, for a text whose words
  * stand together in at most `manyAbove` lists, with `filter` and `visibleChunks` as they stood beside it), kept
  * here as RankedSearches.manyBefore keeps the statement for many matches of before its two steps. The authorization
  * and the filter are a sub-select for each row a leg reads; a text's lexical leg takes the best of every matching
  * piece. OneRetrievalTest holds the door's answers to it where the specification says they are today's
  * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, OR.R19), and pins its texts by their digests, which
  * it took where it held this builder equal to the product's (that suite at commit 7914b1c8b). */
private[chronicle] object SearchBefore {
  private def filter(f: SearchFilter): (String,List[Sql.Param]) = {
    SearchPolicy.validate(f)
    val b = List.newBuilder[String]; val p = List.newBuilder[Sql.Param]
    List(("project",f.project),("gitBranch",f.gitBranch)).foreach { case (key,v) => v.foreach { s => b += s"r.metadata->>'$key'=?"; p += s } }
    val started=PostgresSearch.start("r.metadata->>'startedAt'")
    f.after.foreach { s => b += s"$started>=?::timestamptz"; p += s }
    f.before.foreach { s => b += s"$started<=?::timestamptz"; p += s }
    val generated=s"ch_generations tagged_g CROSS JOIN LATERAL ${GenerationRows.tags("tagged_g.id","tagged_g.lineage","tagged_g.lineage_version")} tagged WHERE tagged_g.id=s.published AND"
    f.tags.foreach { s => b += s"((r.metadata->'tags') @> ?::jsonb OR EXISTS(SELECT 1 FROM $generated tagged.tag=?))"; val tag=io.circe.Json.arr(io.circe.Json.fromString(s)).noSpaces; p += tag; p += s }
    (b.result().map(" AND "+_).mkString,p.result())
  }
  def statement(archive: PostgresArchive,config: Config,reader: String,q: SearchQuery,asked: List[Double],form: StoredVector,pass: LegPass,scope: Option[String]): SearchStatement = {
    Check(q.mode!=SearchMode.Lexical,"test","the statement kept here is of a mode that ranks by meaning")
    val (fs,fp)=filter(q.filter)
    val (in,ids)=scope.fold(("",List.empty[Sql.Param]))(named => (" AND ch.session_id=ANY(?::uuid[])",List(named)))
    val (listedIn,listedIds)=scope.fold(("",List.empty[Sql.Param]))(named => (" AND CASE WHEN ch.session_id IN (SELECT named.id FROM unnest(?::uuid[]) named(id)) THEN true END",List(named)))
    val authorized=s"(SELECT true FROM ch_sources s CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r WHERE s.id=ch.session_id AND ${archive.indexVisible}$fs OFFSET 0)"
    val acl: List[Sql.Param]=List(reader,reader,reader)++fp
    val text=WordRule.websearch(q.query)
    val listed="ch.id,ch.generation,ch.session_id,ch.revision,ch.ordinal"
    def visibleChunks(vectors: String): String =
      s"ch_sources s JOIN ch_search_chunks ch ON ch.session_id=s.id CROSS JOIN LATERAL(${GenerationRows.publishedInfo("s.id","s.published","ch")}) r$vectors WHERE ${archive.indexVisible}$fs AND ${IndexProfiles.compatibleSql("ch.profile")}"
    val dimensions=SearchPolicy.dimensions(config)
    val queryVector=PostgresSearch.queryVector(form,asked,config)
    val space: Sql.Param=EmbeddingSpaceDescriptor.from(config.embedding).id
    val hybrid=q.mode==SearchMode.Hybrid
    def fields(embedding: String): String = if(hybrid) s"ch.id,ch.generation,ch.session_id,ch.revision,$embedding" else s"$listed,NULL::tsvector AS document,$embedding"
    val (nearest,annArgs)=(form,pass) match {
      case (StoredVector.Piece,LegPass.Index) =>
        (s"SELECT ${fields("ch.embedding")} FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND ${IndexProfiles.compatibleSql("ch.profile")} AND $authorized$in ORDER BY ${CandidateSql.annDistance(dimensions,"ch.embedding")} LIMIT ${SearchPolicy.candidatesPerLeg}",
          List[Sql.Param](space)++acl++ids++List(queryVector))
      case (StoredVector.Piece,LegPass.Exact) =>
        (s"SELECT ${fields("ch.embedding")} FROM ${visibleChunks("")} AND vector_dims(ch.embedding)=$dimensions$in ORDER BY ch.embedding <=> ?::vector,${SearchPolicy.tieBreakSql("ch.")} LIMIT ${SearchPolicy.candidatesPerLeg}",
          acl++List[Sql.Param](space)++ids++List(queryVector))
      case (kept: StoredVector.Text,LegPass.Index) =>
        (s"SELECT ${fields("v.embedding")} FROM ${kept.nearest(s"${IndexProfiles.compatibleSql("ch.profile")} AND $authorized$in",SearchPolicy.tieBreakSql("ch."),SearchPolicy.candidatesPerLeg)}",
          List[Sql.Param](space)++acl++ids++List(queryVector))
      case (kept: StoredVector.Text,LegPass.Exact) =>
        (s"SELECT ${fields("ch.embedding")} FROM ${kept.exact(s"$listed,v.embedding",s"${visibleChunks(kept.referred("ch.id"))}$in",SearchPolicy.tieBreakSql("ch."),SearchPolicy.candidatesPerLeg)}",
          List[Sql.Param](queryVector)++acl++List[Sql.Param](space)++ids)
    }
    val (bestVector,bestJoin)=form match {
      case StoredVector.Piece => ("vectors.embedding",s" JOIN ch_search_chunks vectors ON vectors.id=best.id AND vector_dims(vectors.embedding)=$dimensions")
      case kept: StoredVector.Text => ("v.embedding",kept.referred("best.id"))
    }
    val ann=if(hybrid) s"ann AS MATERIALIZED(SELECT near.id,near.generation,near.session_id,near.revision,list.ordinal,list.words AS document,near.embedding FROM ($nearest) near JOIN ch_search_words list ON list.id=near.id)" else s"ann AS MATERIALIZED($nearest)"
    val (legs,legArgs)=if(hybrid && q.query.nonEmpty)
      (s",lexical AS MATERIALIZED(SELECT best.id,best.generation,best.session_id,best.revision,best.ordinal,best.words AS document,$bestVector FROM (SELECT $listed,ch.words FROM ch_search_words ch WHERE ${IndexProfiles.compatibleSql("ch.profile")} AND ch.words @@ websearch_to_tsquery('english',?) AND $authorized$listedIn ORDER BY ts_rank_cd(ch.words,websearch_to_tsquery('english',?)) DESC,${SearchPolicy.tieBreakSql("ch.")} LIMIT ${SearchPolicy.candidatesPerLeg}) best$bestJoin),candidates AS(SELECT * FROM ann UNION SELECT * FROM lexical)",List[Sql.Param](space,text)++acl++listedIds++List(text))
      else (",candidates AS(SELECT * FROM ann)",Nil)
    val mode=if(q.mode==SearchMode.Semantic) RetrievalMode.Semantic else RetrievalMode.Hybrid
    SearchStatement(s"WITH $ann$legs,"+CandidateSql.rerankCtes(mode,"session_id",PostgresSearch.vectorType(form),SearchPolicy.tieBreak),annArgs++legArgs++List(text,text,queryVector),ann=true)
  }
}

/** Connections on which a case acts once: after the first execution of a statement that `tells`, on whichever
  * connection it is sent. IndexedSearchSnapshotTest's device, with a recognition and a moment of its own. */
private[chronicle] final class ActingOnce(tells: String => Boolean,act: () => Unit) extends ponygirls.runtime.JdbcConnectionFactory {
  val acted=new java.util.concurrent.atomic.AtomicInteger()
  private def proxied[A](of: Class[A],target: AnyRef)(after: (java.lang.reflect.Method,Array[AnyRef],AnyRef) => AnyRef): A =
    java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](of),new java.lang.reflect.InvocationHandler {
      def invoke(self: AnyRef,method: java.lang.reflect.Method,raw: Array[AnyRef]): AnyRef = {
        val args=Option(raw).getOrElse(Array.empty[AnyRef])
        val result=try method.invoke(target,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
        after(method,args,result)
      }
    }).asInstanceOf[A]
  def open(url: String,properties: java.util.Properties): java.sql.Connection =
    proxied(classOf[java.sql.Connection],java.sql.DriverManager.getConnection(url,properties)) { (method,args,result) =>
      val told=method.getName=="prepareStatement" && args.headOption.exists { case sql: String => tells(sql); case _ => false }
      if(!told) result else proxied(classOf[java.sql.PreparedStatement],result) { (inner,_,answer) =>
        if(inner.getName=="executeQuery" && acted.incrementAndGet()==1) act()
        answer
      }
    }
}

/** The agents' search ([[PostgresSearch]], `search_sessions`) on the one retrieval of the pieces of a text
  * ([[PieceRetrieval]]; docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, section 5, OR.R16 to OR.R23 and
  * OR.R51), through the port, on a store of each stored form.
  *
  * Two fixtures, each made once a suite. ''The states'' ([[states]]), through the archive's ports and apart from
  * PieceRetrievalTest's: a session for each way a piece is hidden from a reader, the hidden pieces nearer the query
  * than every piece the reader is admitted to and holding the words the cases ask for, and more admitted pieces
  * than a window holds. ''The archive'' ([[PieceArchive]]), PieceRetrievalTest's, by SQL: 31,800 pieces.
  *
  * What a page is compared with. Where the vector leg is exact (under a filter that leaves at most the exact
  * bound, under a scope, and wherever the reader has fewer pieces than a window): a model of the rule, computed here
  * from the rows of the adapter's exact search (`legacyStatement`, which reaches a reader's pieces from the sessions
  * through the published generations' members and `ch_chunks` and reads no search row, no list and no index), with
  * the window, the bound of the word leg, the two ranks, the fused score and each session's best piece computed in
  * this suite ([[model]]). Where the leg walks the vector index over more pieces than a window (no filter, no
  * scope): the page of the statement of before ([[SearchBefore]]) on the same state, which walks the same index.
  * And in every case the fixture's own list of the sessions and pieces no reader of the case may see.
  *
  * PostgreSQL only: the statements and the bound of the word leg are this store's. */
abstract class OneRetrievalCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=20.minutes
  private val east=List(1.0,0.0,0.0)
  private def at(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
  private val none=SearchFilter(None,None,None,None,Nil)
  private def project(name: String): SearchFilter = none.copy(project=Some(name))
  private val window=SearchPolicy.candidatesPerLeg
  private val pageSize=100
  private val modes=List(SearchMode.Semantic,SearchMode.Hybrid)
  /** The lock statement of a search by meaning (the specification's 4.9), as the door is to send it. */
  private val lock="LOCK TABLE ch_search_chunks,ch_revision_info,ch_lineage_segments IN ACCESS SHARE MODE"
  private def asked(text: String,mode: SearchMode,filter: SearchFilter=none): SearchQuery = SearchQuery(text,mode,filter,pageSize,0)
  private def stored(s: PostgresStore): StoredVector = PostgresAdapter.stored(s.db,s.config)
  private def literal(ids: Iterable[UUID]): String = ids.map(_.toString).toList.distinct.sorted.mkString("{",",","}")
  private def scoped(ids: Option[Iterable[UUID]]): SessionScope = ids.fold(SessionScope.none)(named => SessionScope(named.toList,Nil))
  private def uuid(r: ResultSet,column: Int): UUID = r.getObject(column,classOf[UUID])
  private def sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)).map(byte => f"${byte&0xff}%02x").mkString
  private def read[A](s: PostgresStore,statement: SearchStatement,select: String)(row: ResultSet => A): List[A] = IndexedRead.transaction(s.db) { c =>
    SemanticLeg.configure(c,SemanticLegBudget.production)
    Sql.rows(c,statement.sql+" "+select,statement.args*)(row)
  }
  private def count(s: PostgresStore,sql: String,args: Sql.Param*): Int = s.db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)

  // ---- The door ----

  /** A pool of the store's database whose sessions have `memory` of `work_mem` and that keeps the text of every
    * statement sent on it, and searches on it. */
  private final class Door(s: PostgresStore,memory: String) extends AutoCloseable {
    private val recorded=new RecordedStatements(Some(s"-c work_mem=$memory"))
    private val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
    private val archive=new PostgresArchive(db,s.config)
    def search(ranking: LexicalRanking,budget: SemanticLegBudget): PostgresSearch = new PostgresSearch(db,archive,s.config,budget,ranking)
    val product: PostgresSearch = search(LexicalRanking.production,SemanticLegBudget.production)
    /** The web's door on the same pool, as the service builds it. */
    val archiveIndex: PostgresArchiveIndex = new PostgresArchiveIndex(db,archive,s.config,SemanticLegBudget.production,LexicalRanking.production)
    /** `read`'s answer and every statement it sent, in order. */
    def sent[A](read: => A): (A,List[String]) = { recorded.taken(); val result=read; (result,recorded.taken()) }
    def close(): Unit = db.close()
  }
  private val roomy="64MB"
  private val tight="4MB"
  private def door[A](s: PostgresStore,memory: String=roomy)(run: Door => A): A = { val opened=new Door(s,memory); try run(opened) finally opened.close() }
  /** A page as (total, the hits as session, piece and score). */
  private type Page=(Int,List[(UUID,UUID,Double)])
  private def shown(result: SearchResult): Page = (result.total,result.hits.map(hit => (hit.session.id,hit.chunks.head.id,hit.score)))
  /** What a page statement answers, run as a search runs it. */
  private def answered(s: PostgresStore,statement: SearchStatement): Page = IndexedRead.transaction(s.db) { c =>
    SemanticLeg.configure(c,SemanticLegBudget.production)
    val rows=Sql.rows(c,statement.sql,statement.args*)(r => (r.getInt("total"),Option(r.getObject("session_id",classOf[UUID])).map(session => (session,r.getObject("id",classOf[UUID]),r.getDouble("score")))))
    (rows.head._1,rows.flatMap(_._2))
  }
  /** The page of the statement of before, through the vector index, for `q` on this state. */
  private def before(s: PostgresStore,reader: String,q: SearchQuery,pass: LegPass=LegPass.Index,scope: Option[String]=None): Page =
    answered(s,s.search.pageStatement(SearchBefore.statement(s.postgres,s.config,reader,q,east,stored(s),pass,scope),q))
  /** A search's answer or its refusal. */
  private def outcome(search: => SearchResult): Either[(String,String),SearchResult] = Try(search).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other }

  /** The typed text of `q` as the door is to give it to the retrieval: in hybrid mode a text that is not empty has
    * its word query, the agents' own; no exclusion. */
  private def typed(q: SearchQuery): PieceText =
    PieceText(q.mode,east,Option.when(q.mode==SearchMode.Hybrid && q.query.nonEmpty)(WordQuery("websearch_to_tsquery('english',?)",List(WordRule.websearch(q.query)))),WordReach.Embedded,Nil)
  /** The statements of the sequence of a search by meaning among `sent`, each by its name: the lock statement, the
    * count of the admitted pieces, and the page statement of each way, known by their whole texts as the retrieval
    * builds them for this search. A statement that reads the search rows, the lists or a space's vectors and is
    * none of those is named by its text, so that no comparison passes over it. */
  private def sequence(s: PostgresStore,index: PostgresSearch,ranking: LexicalRanking,budget: SemanticLegBudget,reader: String,q: SearchQuery,scope: Option[Iterable[UUID]],sent: List[String]): List[String] = {
    val module=new PieceRetrieval(s.config,budget,ranking)
    val admission=index.admitted(reader,q.filter,scope.map(literal))
    val text=typed(q)
    val ways=VectorWay.values.toList.filter(way => way!=VectorWay.Scope || scope.isDefined)
    val known=Map(lock -> "lock",module.count(admission,stored(s)).sql -> "count")++ways.map(way => index.pageStatement(module.candidates(admission,text,stored(s),way),q).sql -> way.toString)
    sent.flatMap(statement => known.get(statement).orElse(Option.when(List("ch_search_chunks","ch_search_words","ch_text_").exists(statement.contains))(s"another statement: $statement")))
  }

  // ---- The model ----

  /** A piece the reader is admitted to, as the exact search reads it: its place, its distance from the query's
    * vector, the cover density of the typed text in its words, and whether its words satisfy the text. */
  private final case class Piece(id: UUID,session: UUID,ordinal: Int,distance: Double,lex: Double,holds: Boolean)
  private def pieces(s: PostgresStore,reader: String,filter: SearchFilter,text: String): List[Piece] = {
    val legacy=s.search.legacyStatement(reader,SearchQuery(text,SearchMode.Semantic,filter,1,0),Some(east),Some(stored(s)))
    read(s,legacy.copy(args=legacy.args:+WordRule.websearch(text)),"SELECT id,session_id,ordinal,distance,lex,document @@ websearch_to_tsquery('english',?) FROM ranked")(r =>
      Piece(uuid(r,1),uuid(r,2),r.getInt(3),r.getDouble(4),r.getDouble(5),r.getBoolean(6)))
  }
  private val ties: Ordering[Piece] = Ordering.by((piece: Piece) => (piece.session.toString,piece.ordinal,piece.id.toString))
  private def ordered(by: Piece => Double): Ordering[Piece] = Ordering.by(by).orElse(ties)
  /** The page the rule gives over `admitted`, the pieces of the reader's filtered and scoped corpus: the window is
    * the `window` pieces nearest the vector; in hybrid mode a text adds its `window` best matching pieces while at
    * most `bound` pieces match, and none above that; a candidate has a lexical credit where its words satisfy the
    * text; hybrid fuses the two ranks, semantic mode scores by the distance; a session is its best piece. */
  private def model(admitted: List[Piece],q: SearchQuery,bound: Int): Page = {
    val worded=q.mode==SearchMode.Hybrid && q.query.nonEmpty
    val nearest=admitted.sorted(using ordered(_.distance)).take(window)
    val matching=admitted.filter(_.holds)
    val added=if(worded && matching.size<=bound) matching.sorted(using ordered(-_.lex)).take(window) else Nil
    val candidates=(nearest++added).distinctBy(_.id)
    def credit(piece: Piece): Double = if(worded && piece.holds) piece.lex else 0.0
    def ranks(order: Ordering[Piece]): Map[UUID,Int] = candidates.sorted(using order).zipWithIndex.map((piece,place) => piece.id -> (place+1)).toMap
    val (lr,vr)=(ranks(ordered(piece => -credit(piece))),ranks(ordered(_.distance)))
    val k=SearchPolicy.reciprocalRankConstant
    def score(piece: Piece): Double = if(q.mode==SearchMode.Semantic) 1.0-piece.distance else (if(credit(piece)>0) 1.0/(k+lr(piece.id)) else 0.0)+1.0/(k+vr(piece.id))
    val best=candidates.groupBy(_.session).values.toList.map(_.sorted(using ordered(piece => -score(piece))).head)
    val hits=best.map(piece => (piece.session,piece.id,score(piece))).sortBy((session,_,score) => (-score,session.toString))
    (hits.size,hits.slice(q.offset,q.offset+q.limit))
  }
  /** The page is the model's: total, sessions, pieces and order, and each score to the twelfth decimal (the store
    * divides decimal numbers, the model binary ones). */
  private def assertPage(obtained: Page,expected: Page,clue: String): Unit = {
    assertEquals((obtained._1,obtained._2.map((session,piece,_) => (session,piece))),(expected._1,expected._2.map((session,piece,_) => (session,piece))),clue)
    obtained._2.zip(expected._2).foreach { case ((_,piece,score),(_,_,modelled)) => assert(math.abs(score-modelled)<1e-12,s"$clue: the score $score of $piece, modelled $modelled") }
  }
  /** Nothing of `result` is of a session or a piece that the fixture lists as hidden from the reader: no hit, no
    * piece that represents one, and no session beyond the hits in the count. */
  private def assertNothingHidden(result: SearchResult,sessions: Set[UUID],hiddenPieces: Set[UUID],clue: String): Unit = {
    assertEquals(result.hits.map(_.session.id).filter(sessions),Nil,s"$clue: a hidden session is a hit")
    assertEquals(result.hits.flatMap(_.chunks).filter(chunk => hiddenPieces(chunk.id) || sessions(chunk.sessionId)).map(_.id),Nil,s"$clue: a hidden piece represents a hit")
    assertEquals(result.total,result.hits.size,s"$clue: the count has a session that the page of $pageSize does not show")
  }

  // ---- A fixture a suite, a case a check ----

  private def stated[A](what: String)(work: => A): A = try work catch {
    case refused: StorageFailure => throw new AssertionError(s"$what: the store failed, ${refused.failureClass}, SQLSTATE ${refused.state.getOrElse("none")}",refused)
  }
  /** The cases of one fixture: each runs on the fixture's store when the first of them is run, in the order given,
    * and is reported under its own name. */
  private def cases[F](fixture: String,made: PostgresStore => F)(checks: (String,(PostgresStore,F) => Unit)*): Unit = {
    lazy val outcomes: Try[Map[String,Try[Unit]]] = Try {
      var results=Map.empty[String,Try[Unit]]
      PostgresAdapter.database(Fixtures.config(),form) { s =>
        val state=stated(s"the fixture $fixture")(made(s))
        checks.foreach((name,check) => results+=name -> Try(stated("the case")(check(s,state))))
      }
      results
    }
    checks.foreach((name,_) => test(name) { outcomes.get.getOrElse(name,fail(s"the fixture $fixture did not reach this case")).get })
  }

  /** What makes the walk of the statement of before whole on this suite's fixtures, held of each of them: no vector
    * stands at more search rows than the vector index keeps at one of its elements ([[PieceArchive.tiedPlaces]]:
    * with 600 pieces at one vector a walk left pieces of another group out of its reach). A case that compares a
    * page with the page of [[before]] takes that walk whole; the door completes a short walk and the statement of
    * before, run once, does not. The vectors are counted as the index holds them, each a unit vector of 2-byte
    * numbers; a search row is counted for its vector, so a text that several pieces share counts for each. */
  private def walkable[F](made: PostgresStore => F)(s: PostgresStore): F = {
    val fixture=made(s)
    val vector=s"l2_normalize((${PostgresAdapter.vectorText(stored(s),"sc")})::vector)::halfvec(${SearchPolicy.dimensions(s.config)})::text"
    val most=count(s,s"SELECT COALESCE(max(placed.rows),0) FROM (SELECT count(*) AS rows FROM (SELECT $vector AS place FROM ch_search_chunks sc) at WHERE at.place IS NOT NULL GROUP BY at.place) placed")
    assert(most>=1 && most<=archive.tiedPlaces,s"$most search rows at one vector")
    fixture
  }

  // ---- The states ----

  private def snapshot(title: String,project: String,texts: List[String]): IngestRequest = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,None,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    base.copy(metadata=base.metadata.copy(title=title,project=Some(project),tags=Nil),messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** The claim of the job of `session`, among its owner's waiting jobs. */
  private def claim(s: PostgresStore,owner: String,session: UUID): Claim =
    Iterator.continually(s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),300)).take(4).takeWhile(_.isDefined).flatten.find(_.sessionId==session).getOrElse(fail(s"no job of $session to claim"))
  /** One piece a message, the piece of message `i` at `theta+step*i` from the query's vector. */
  private def placed(session: UUID,request: IngestRequest,theta: Double,step: Double): List[IndexedChunk] =
    Fragments.split(request.messages).zipWithIndex.map((chunk,index) => IndexedChunk(chunk.copy(sessionId=session),at(theta+step*index,index*2.399)))
  /** A session of one piece a text, published as a root. */
  private def publish(s: PostgresStore,owner: String,title: String,project: String,texts: List[String],theta: Double,step: Double): (UUID,IngestRequest) = {
    val request=snapshot(title,project,texts)
    val session=s.postgres.ingest(owner,request).sessionId
    assert(s.postgres.publish(claim(s,owner,session),placed(session,request,theta,step)))
    (session,request)
  }
  private def published(s: PostgresStore,session: UUID): UUID = s.db.transaction(c => Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",session)(uuid(_,1)).get)
  private def searchRows(s: PostgresStore,condition: String,args: Sql.Param*): Set[UUID] = s.db.transaction(c => Sql.rows(c,s"SELECT id FROM ch_search_chunks WHERE $condition",args*)(uuid(_,1))).toSet
  /** The sessions of the states. Reader `a`; owner `b` shares a group with `a`; owner `c` shares none. `hidden`
    * and `hiddenPieces`: the sessions that reader `a` is admitted to none of, and every search row that is no piece
    * of a published generation of a session that `a` or `b` may read. */
  private final case class States(plain: UUID,rare: UUID,again: UUID,grown: UUID,rewritten: UUID,filler: UUID,near: UUID,far: List[UUID],titled: UUID,shared: UUID,sharedRare: UUID,
    unpublished: UUID,unread: UUID,crowd: UUID,head: UUID,gone: UUID,hiddenPieces: Set[UUID]) {
    val own: Set[UUID] = Set(plain,rare,again,grown,rewritten,filler,near,titled)++far
    val admitted: Set[UUID] = own++Set(shared,sharedRare)
    val ofC: Set[UUID] = Set(unread,crowd)
    val hidden: Set[UUID] = Set(unpublished,unread,crowd,head,gone)
    val everything: List[UUID] = (admitted++hidden).toList
  }
  /** The pieces a reader of the states may be shown: of reader `a` and of `b` every piece that is not hidden. */
  private val fillerPieces=1200
  /** The states: for reader `a`, 1,676 admitted pieces in 14 sessions, so that a window leaves pieces out, and
    * beside them the rows of each kind that no search of `a` may return, all holding the fixture's word `needle`:
    *
    *  - nearest the query of all, within 0.001 rad, and holding `copper` too: the 40 pieces of a session of an
    *    owner `a` may not read (`unread`), the 5 of another (`crowd`), and the 10 of a source that is a tombstone;
    *  - the 10 rows of a replaced generation that waits for its retirement (`again`, nearer than its published
    *    pieces), the 130 superseded rows of a session whose append rewrote every piece (`rewritten`), and the 500
    *    rows of a first publication that stopped among them (`unpublished`: no published generation);
    *  - a head without a publication, and a head newer than its publication under another project (`plain`).
    *
    * Held pieces (the root's rows of `grown`, inside a segment of its lineage) are pieces of `a`. `near` holds
    * `copper` in the reader's nearest piece, `far` in four pieces outside every window; `titled` holds `harbour`
    * in its title and in no piece. */
  private def states(s: PostgresStore): States = {
    import SearchWordsFixtures.{drain,messages,request,worker}
    s.share("b","a")
    val steady=worker(s.postgres,s.config,false)
    val grown=s.postgres.ingest("a",request(messages(130,"needle thread grown"),None,0)).sessionId
    drain(steady)
    val root=published(s,grown)
    s.postgres.ingest("a",request(messages(200,"needle thread grown"),Some(s.postgres.headSnapshot("a",grown).source),1))
    drain(steady)
    assertNotEquals(published(s,grown),root)
    val changing=worker(s.postgres,s.config,true)
    val rewritten=s.postgres.ingest("a",request(messages(130,"needle thread rewritten"),None,0)).sessionId
    drain(changing)
    val origin=published(s,rewritten)
    s.postgres.ingest("a",request(messages(200,"needle thread rewritten"),Some(s.postgres.headSnapshot("a",rewritten).source),1))
    s.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_keep() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'kept'; END $$")
      Sql.exec(c,s"CREATE TRIGGER ch_test_keep BEFORE DELETE ON ch_search_chunks FOR EACH ROW WHEN (OLD.generation='$origin'::uuid) EXECUTE FUNCTION ch_test_keep()")
    }
    try assert(changing.once.unsafeRunSync()) finally s.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_keep() CASCADE"))
    assertNotEquals(published(s,rewritten),origin)
    def texts(title: String,count: Int): List[String] = List.tabulate(count)(index => s"needle thread $title $index"+(if(index%2==0) " half" else ""))
    val (plain,plainRequest)=publish(s,"a","plain","main",texts("plain",20),0.3,0.001)
    val (rare,_)=publish(s,"a","rare","rare",texts("rare",10),1.0,0.001)
    val (again,againRequest)=publish(s,"a","again","main",texts("again",10),0.05,0.001)
    val replaced=published(s,again)
    val later=snapshot("again","main",texts("again later",10)).copy(source=againRequest.source,expectedRevision=1)
    s.postgres.ingest("a",later)
    val taken=claim(s,"a",again)
    assert(s.postgres.publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,placed(again,later,0.5,0.001)))))
    assertNotEquals(published(s,again),replaced)
    val (filler,_)=publish(s,"a","filler","wide",texts("filler",fillerPieces),0.4,0.0005)
    val (near,_)=publish(s,"a","near","main",List("copper needle near"),0.01,0.0)
    val far=List.tabulate(4)(n => publish(s,"a",s"far $n","main",List(s"copper needle far $n"),1.25+0.01*n,0.0)._1)
    val (titled,_)=publish(s,"a","harbour notes","main",List("needle thread quiet"),1.3,0.0)
    val (shared,_)=publish(s,"b","shared","main",texts("shared",20),0.25,0.001)
    val (sharedRare,_)=publish(s,"b","shared rare","rare",texts("shared rare",10),0.9,0.001)
    val unpublished=s.postgres.ingest("b",request(messages(600,"needle thread unpublished"),None,0)).sessionId
    s.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_stop() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF (SELECT ordinal FROM ch_chunks ch WHERE ch.id=NEW.id)>=500 THEN RAISE EXCEPTION 'stopped'; END IF; RETURN NEW; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_stop BEFORE INSERT ON ch_search_chunks FOR EACH ROW EXECUTE FUNCTION ch_test_stop()")
    }
    try assert(steady.once.unsafeRunSync()) finally s.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_stop() CASCADE"))
    val (unread,_)=publish(s,"c","unread","main",List.tabulate(40)(index => s"copper needle thread unread $index half"),0.0002,0.00001)
    val (crowd,_)=publish(s,"c","crowd","main",List.tabulate(5)(index => s"copper needle crowd $index"),0.0007,0.00001)
    val (gone,_)=publish(s,"a","gone","main",List.tabulate(10)(index => s"copper needle thread gone $index half"),0.00005,0.00001)
    s.db.transaction(c => Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",gone))
    s.postgres.ingest("a",snapshot("plain later","rare",List("needle thread later")).copy(source=plainRequest.source,expectedRevision=1))
    val head=s.postgres.ingest("a",snapshot("head","main",List("needle thread head"))).sessionId
    s.db.transaction { c => Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)); Sql.exec(c,"ANALYZE") }
    val hiddenPieces=searchRows(s,"session_id=ANY(?::uuid[]) OR generation=ANY(?::uuid[])",literal(List(unpublished,unread,crowd,head,gone)),literal(List(replaced,origin)))
    val made=States(plain,rare,again,grown,rewritten,filler,near,far,titled,shared,sharedRare,unpublished,unread,crowd,head,gone,hiddenPieces)
    // What the cases rest on: the numbers of the hidden rows, that each kind holds the word, and that those of the
    // unread owner and of the tombstone lie nearer the query than every piece reader `a` is admitted to.
    def rows(condition: String,args: Sql.Param*): Int = count(s,s"SELECT count(*) FROM ch_search_chunks sc WHERE $condition",args*)
    def holding(word: String,condition: String,args: Sql.Param*): Int = count(s,s"SELECT count(*) FROM ch_search_words sc WHERE sc.words @@ websearch_to_tsquery('english','$word') AND $condition",args*)
    assertEquals((rows("sc.generation=?",replaced),rows("sc.generation=?",origin),rows("sc.session_id=?",unpublished),rows("sc.session_id=ANY(?::uuid[])",literal(List(unread,crowd,gone))),hiddenPieces.size),(10,130,500,55,695))
    assertEquals((holding("needle","sc.generation=?",replaced),holding("needle","sc.generation=?",origin),holding("needle","sc.session_id=?",unpublished),holding("copper","sc.session_id=ANY(?::uuid[])",literal(List(unread,crowd,gone)))),(10,1,1,55))
    val admitted=pieces(s,"a",none,"needle")
    assertEquals((admitted.size,admitted.map(_.session).toSet,admitted.map(_.id).toSet.intersect(hiddenPieces)),(476+fillerPieces,made.admitted,Set.empty[UUID]))
    val nearest=admitted.map(_.distance).min
    assertEquals(rows(s"sc.session_id=ANY(?::uuid[]) AND (${PostgresAdapter.vectorText(stored(s),"sc")})::vector <=> '[1,0,0]'::vector < $nearest",literal(List(unread,crowd,gone))),55,"the hidden rows nearer than the nearest admitted piece")
    made
  }
  /** `work` while each of `sessions` is of the project `project`, by the metadata of each of its revisions; after it
    * each revision has its own project again. */
  private def inProject(s: PostgresStore,sessions: List[UUID],project: String)(work: => Unit): Unit = {
    val own=s.db.transaction(c => Sql.rows(c,"SELECT session_id,revision,metadata->>'project' FROM ch_revision_info WHERE session_id=ANY(?::uuid[])",literal(sessions))(r => (uuid(r,1),r.getInt(2),r.getString(3))))
    def named(session: UUID,revision: Int,as: String): Unit = s.db.transaction { c => Sql.exec(c,"UPDATE ch_revision_info SET metadata=jsonb_set(metadata,'{project}',to_jsonb(?::text)) WHERE session_id=? AND revision=?",as,session,revision); () }
    own.foreach((session,revision,_) => named(session,revision,project))
    try work finally own.foreach((session,revision,was) => named(session,revision,was))
  }
  /** The sessions and pieces that no page of `reader` may show, by the fixture's list. */
  private def hiddenFrom(f: States,reader: String): Set[UUID] = if(reader=="c") f.admitted++Set(f.unpublished,f.head,f.gone) else f.hidden

  test("specified: OR.R19: the statement of before that this suite keeps is the one pinned by its digests, for each mode, pass, filter and scope") {
    PostgresAdapter.database(Fixtures.config(),form) { s =>
      val filtered=none.copy(project=Some("alpha"),tags=List("gen-tag"),after=Some("2026-01-01T00:00:00Z"))
      val scope=Some("{00000000-0000-0000-0000-000000000001}")
      val built=for((name,q) <- List("semantic" -> asked("",SearchMode.Semantic),"semantic, a filter" -> asked("",SearchMode.Semantic,filtered),"hybrid" -> asked("copper",SearchMode.Hybrid),
          "hybrid, a filter" -> asked("copper",SearchMode.Hybrid,filtered),"hybrid, no text" -> asked("",SearchMode.Hybrid));
          (way,pass,within) <- List(("the index",LegPass.Index,None),("exactly",LegPass.Exact,None),("the index, a scope",LegPass.Index,scope),("exactly, a scope",LegPass.Exact,scope))) yield {
        s"$name, $way" -> sha256(SearchBefore.statement(s.postgres,s.config,"a",q,east,stored(s),pass,within).sql)
      }
      assertEquals(built,OneRetrievalPins.before(form))
    }
  }

  test("specified: 5.2: for a mode that ranks by meaning the search's builder of a statement gives the retrieval's relations in the way that its arguments name: the pass through the index the walk, the exact pass the admitted sessions' pieces and under a scope the scope's ranking; no ranking chooses another statement; a missing vector is refused as before") {
    PostgresAdapter.database(Fixtures.config(),form) { s =>
      val module=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production)
      val filtered=none.copy(project=Some("alpha"),tags=List("gen-tag"),after=Some("2026-01-01T00:00:00Z"))
      val scope=Some("{00000000-0000-0000-0000-000000000001}")
      for(q <- List(asked("",SearchMode.Semantic),asked("",SearchMode.Semantic,filtered),asked("copper -zinc",SearchMode.Hybrid),asked("copper",SearchMode.Hybrid,filtered),asked("",SearchMode.Hybrid));
          (pass,within,way) <- List((LegPass.Index,None,VectorWay.Index),(LegPass.Exact,None,VectorWay.Sessions),(LegPass.Index,scope,VectorWay.Index),(LegPass.Exact,scope,VectorWay.Scope))) {
        val clue=s"${q.mode} `${q.query}`, ${q.filter}, $pass, $within"
        val built=s.search.statement("a",q,Some(east),Some(stored(s)),pass,within)
        assertEquals(built,module.candidates(s.search.admitted("a",q.filter,within),typed(q),stored(s),way),clue)
        for(ranked <- Ranked.values) assertEquals(s.search.statement("a",q,Some(east),Some(stored(s)),pass,within,ranked),built,s"$clue, $ranked")
        assertEquals(outcome { s.search.statement("a",q,None,Some(stored(s)),pass,within); fail(s"$clue: built without a vector") },Left(("unavailable","query embedding unavailable")),clue)
      }
    }
  }

  cases("the states",walkable(states))(
    "specified: authorization through the door, where the vector leg is exact (the reader has fewer pieces than a window, a filter, a scope): each page is the model's over the pieces the exact search admits, in semantic and in hybrid mode, for a word, a phrase, negated terms and negated terms alone, under the product's bound of the word leg and under a bound of 3, with 64 MB and with 4 MB of working memory; and no page, count or representing piece is of a session or a row that the fixture lists as hidden, where the hidden rows lie nearest the query and hold the words" -> { (s,f) =>
      val texts=List("needle","copper","half","finding7","needle -later","\"needle thread\"","-later","-needle -copper","harbour")
      def compared(d: Door,label: String,reader: String,filter: SearchFilter,scope: Option[List[UUID]],bounds: List[Int]): Unit =
        for(q <- asked("",SearchMode.Semantic,filter) :: texts.map(asked(_,SearchMode.Hybrid,filter)); bound <- (if(q.mode==SearchMode.Hybrid) bounds else bounds.take(1))) {
          val clue=s"$label, ${q.mode} `${q.query}`, a bound of $bound"
          val admitted=pieces(s,reader,filter,q.query).filter(piece => scope.forall(_.contains(piece.session)))
          val result=d.search(LexicalRanking.production.copy(hybridPieces=bound),SemanticLegBudget.production).search(reader,q,scoped(scope),Some(east),ReadBudget.unrestricted)
          assertPage(shown(result),model(admitted,q,bound),clue)
          assertNothingHidden(result,hiddenFrom(f,reader),if(reader=="c") Set.empty else f.hiddenPieces,clue)
        }
      val product=List(SearchPolicy.hybridPieces)
      for(memory <- List(roomy,tight)) door(s,memory) { d =>
        compared(d,s"$memory: c","c",none,None,product)
        compared(d,s"$memory: a, project main","a",project("main"),None,product)
        compared(d,s"$memory: a, project rare","a",project("rare"),None,product)
        compared(d,s"$memory: b, project rare","b",project("rare"),None,product)
        compared(d,s"$memory: a, a generated tag","a",none.copy(tags=List("wordtag")),None,product)
        compared(d,s"$memory: a, a filter that admits nothing","a",project("no such project"),None,product)
        // More pieces than a window, ranked exactly: the word leg reads, and its bound decides.
        compared(d,s"$memory: a, project wide","a",project("wide"),None,List(SearchPolicy.hybridPieces,3))
        compared(d,s"$memory: a, a scope of every session","a",none,Some(f.everything),List(SearchPolicy.hybridPieces,3,5))
        compared(d,s"$memory: a, a scope and a filter","a",project("main"),Some(List(f.plain,f.rare,f.near,f.far.head,f.unread,f.gone,f.unpublished)),product)
        compared(d,s"$memory: c, a scope of every session","c",none,Some(f.everything),product)
      }
      // The model's page above the bound is another one than under it: the four sessions that hold the word outside
      // the window are hits under a bound of 5 and none under a bound of 3.
      val every=pieces(s,"a",none,"copper")
      def sessions(bound: Int): Set[UUID] = model(every,asked("copper",SearchMode.Hybrid),bound)._2.map(_._1).toSet
      assertEquals((every.count(_.holds),f.far.toSet.subsetOf(sessions(5)),f.far.toSet.intersect(sessions(3)),sessions(3)(f.near)),(5,true,Set.empty[UUID],true))
      s.chooseIndexing("b",false)
      try door(s) { d =>
        compared(d,"b's indexing off: a, project rare","a",project("rare"),None,product)
        compared(d,"b's indexing off: a, a scope of every session","a",none,Some(f.everything),product)
        assertEquals(pieces(s,"a",none,"needle").map(_.session).toSet,f.own)
      } finally s.chooseIndexing("b",true)
    },
    "specified: OR.R19, OR.R23: without a filter and without a scope, where the leg walks the vector index over more pieces than a window, the page of a text that at most the bound's pieces match is the page of the statement of before on the same state: hits, pieces, scores, order and total, in semantic and in hybrid mode, for one word, three words, a phrase, a stemmed word, a negated term and negated terms alone, for each reader; nothing of it is hidden; and a negated term removes no session that the vector leg found" -> { (s,f) => door(s) { d =>
      val texts=List("needle","copper","needle thread grown","\"needle thread\"","threads","half","finding7","needle -later","-later","-needle -copper","harbour")
      for(reader <- List("a","b","c"); q <- asked("",SearchMode.Semantic) :: texts.map(asked(_,SearchMode.Hybrid))) {
        val clue=s"$reader, ${q.mode} `${q.query}`"
        val result=d.product.search(reader,q,Some(east))
        assertEquals(shown(result),before(s,reader,q),clue)
        assert(result.hits.nonEmpty,clue)
        assertNothingHidden(result,hiddenFrom(f,reader),if(reader=="c") Set.empty else f.hiddenPieces,clue)
      }
      // Under a scope the statement of before ranks the scope's pieces exactly, and so does the door.
      for(q <- asked("",SearchMode.Semantic) :: texts.map(asked(_,SearchMode.Hybrid)))
        assertEquals(shown(d.product.search("a",q,SessionScope(f.everything,Nil),Some(east),ReadBudget.unrestricted)),before(s,"a",q,LegPass.Exact,Some(literal(f.everything))),s"a scope, ${q.mode} `${q.query}`")
      // OR.R23. Every published piece of `again` holds the negated word, and the session is found by its vectors.
      val meant=d.product.search("a",asked("",SearchMode.Semantic),Some(east)).hits.map(_.session.id).toSet
      assert(meant(f.again) && pieces(s,"a",none,"later").filter(_.session==f.again).forall(_.holds),"the session of the negated word is in the window")
      for(text <- List("-later","needle -later","-needle -copper"))
        assert(meant.subsetOf(d.product.search("a",asked(text,SearchMode.Hybrid),Some(east)).hits.map(_.session.id).toSet),s"`$text` removed a session of the vector leg")
    }},
    "specified: 5.1, OR.R8, OR.R12, OR.R20: above the bound of the word leg, where the leg walks the vector index: a text that more of the reader's admitted pieces match than the bound adds no piece by its words, the page is the vector leg's sessions and a piece of the window that holds the word has its credit; at the bound the text's pieces are added, as before; the pieces of sessions the reader may not read count for nothing; the count's scope, the ranking limit and the offset's bound are today's" -> { (s,f) => door(s) { d =>
      def bounded(pieces: Int): PostgresSearch = d.search(LexicalRanking.production.copy(hybridPieces=pieces),SemanticLegBudget.production)
      val copper=asked("copper",SearchMode.Hybrid)
      // Five of the reader's pieces hold the word, one of them in the window; 55 hidden rows hold it too.
      assertEquals(pieces(s,"a",none,"copper").filter(_.holds).map(_.session).toSet,f.far.toSet+f.near)
      val meant=d.product.search("a",asked("",SearchMode.Semantic),Some(east))
      val window=meant.hits.map(_.session.id).toSet
      assert(window(f.near) && f.far.forall(!window(_)),"the fixture: one session of the word in the window, four outside")
      for(bound <- List(3,4)) {
        val above=bounded(bound).search("a",copper,Some(east))
        assertEquals((above.total,above.hits.map(_.session.id).toSet,above.countScope,above.rankingLimit),(meant.total,window,SearchCountScope.CandidateWindow,Some(2*SearchPolicy.candidatesPerLeg)),s"a bound of $bound")
        // The one piece of the window that holds the word is the first by its words and stands where its distance
        // puts it among the reader's pieces; no other hit has a lexical credit.
        val k=SearchPolicy.reciprocalRankConstant
        assertEquals(above.hits.filter(_.score>1.0/(k+1)+1e-12).map(_.session.id),List(f.near),s"a bound of $bound")
        val every=pieces(s,"a",none,"copper")
        val place=1+every.count(_.distance<every.find(_.session==f.near).get.distance)
        assert(place<=10 && math.abs(above.hits.head.score-(1.0/(k+1)+1.0/(k+place)))<1e-12,s"a bound of $bound: ${above.hits.head.score}, the piece is the ${place}th nearest")
        assertNothingHidden(above,f.hidden,f.hiddenPieces,s"a bound of $bound")
      }
      for(bound <- List(5,SearchPolicy.hybridPieces)) {
        val within=bounded(bound).search("a",copper,Some(east))
        assertEquals(shown(within),before(s,"a",copper),s"a bound of $bound")
        assertEquals((within.total,within.hits.map(_.session.id).toSet),(meant.total+f.far.size,window++f.far),s"a bound of $bound")
        assertNothingHidden(within,f.hidden,f.hiddenPieces,s"a bound of $bound")
      }
      assert(meant.total<=SearchPolicy.candidatesPerLeg)
      for((mode,limit) <- List(SearchMode.Semantic -> SearchPolicy.candidatesPerLeg,SearchMode.Hybrid -> 2*SearchPolicy.candidatesPerLeg)) {
        assertEquals(outcome(d.product.search("a",asked("copper",mode).copy(offset=limit),Some(east))).left.map(_._1),Left("invalid"),mode.toString)
        assertEquals(d.product.search("a",asked("copper",mode).copy(offset=limit-1),Some(east)).hits,Nil,mode.toString)
      }
    }},
    "specified: 4.8, 4.9, 5.1, OR.R16, OR.R22, OR.R51: what a search by meaning sends: the lock statement after the reads before a leg and before every statement that reads a piece; without a filter and a scope the walk, and the count after it where it gave fewer rows than a window; under a filter the count first, then the admitted sessions' pieces exactly where they are at most the exact bound, else the walk; under a scope the scope's ranking alone, whose leg is the leg of before to the character; no count of the lists that hold the words, no relation picked, no question of the session's working memory by a statement of its own and no setting of it but around the exact ranking in the form text, and no statement that reads the words of a revision's metadata" -> { (s,f) => door(s) { d =>
      def sends(label: String,ranking: LexicalRanking,budget: SemanticLegBudget,reader: String,q: SearchQuery,scope: Option[List[UUID]],expected: List[String]): List[String] = {
        val index=d.search(ranking,budget)
        val (result,sent)=d.sent(outcome(index.search(reader,q,scoped(scope),Some(east),ReadBudget.unrestricted)))
        assert(result.isRight,s"$label: $result")
        assertEquals(sequence(s,index,ranking,budget,reader,q,scope,sent),expected,label)
        assert(sent.lastIndexWhere(_.startsWith("SET LOCAL hnsw."))<sent.indexOf(lock),s"$label: the lock statement follows the scan's settings\n${sent.mkString("\n")}")
        assert(!sent.contains(index.bound(q).sql) && !sent.exists(_.contains("picked AS")),s"$label: a count of the lists, or the relation picked\n${sent.mkString("\n")}")
        assert(!sent.exists(_.startsWith("SELECT pg_size_bytes(current_setting('work_mem'))")),s"$label: the session's working memory asked by a statement of its own")
        // The working memory is set around the exact ranking of the admitted sessions' pieces in a space of the form
        // `text`, and given back after it (SemanticLeg.underSetMemory): directly before and directly after that
        // statement, and nowhere else. In the form `piece` no statement sets it.
        val exact=index.pageStatement(new PieceRetrieval(s.config,budget,ranking).candidates(index.admitted(reader,q.filter,scope.map(literal)),typed(q),stored(s),VectorWay.Sessions),q).sql
        val around=if(form==SpaceForm.Text) sent.zipWithIndex.collect { case (statement,at) if statement==exact => List(at-1,at+1) }.flatten else Nil
        assertEquals(sent.zipWithIndex.collect { case (statement,at) if statement.contains("set_config('work_mem'") => at },around,s"$label: where the session's working memory is set")
        for(statement <- sent; alias <- "ch_revision_info ([a-z_]+)".r.findAllMatchIn(statement).map(_.group(1)).toList.distinct)
          assert(s"\\b$alias\\.words\\b".r.findFirstIn(statement).isEmpty,s"$label: the words of a revision's metadata are read\n$statement")
        sent
      }
      val (product,budget)=(LexicalRanking.production,SemanticLegBudget.production)
      // Every text is sent to the statement for many matches by this ranking, where a ranking still chooses one.
      val pushed=LexicalRanking(SearchPolicy.rankedPieces,SearchPolicy.rankedSessionPieces,-1,SearchPolicy.rankedWindow)
      for(q <- List(asked("",SearchMode.Semantic),asked("needle",SearchMode.Hybrid),asked("\"needle thread\" -later",SearchMode.Hybrid),asked("",SearchMode.Hybrid)); ranking <- List(product,pushed)) {
        val said=s"${q.mode} `${q.query}`, many above ${ranking.manyAbove}"
        sends(s"$said: a",ranking,budget,"a",q,None,List("lock","Index"))
        sends(s"$said: c, fewer pieces than a window",ranking,budget,"c",q,None,List("lock","Index","count"))
        sends(s"$said: a, project rare",ranking,budget,"a",q.copy(filter=project("rare")),None,List("lock","count","Sessions"))
        sends(s"$said: a, project wide",ranking,budget,"a",q.copy(filter=project("wide")),None,List("lock","count","Sessions"))
        sends(s"$said: a, project wide, an exact bound of 500 pieces",ranking,budget.copy(exactScanChunks=500),"a",q.copy(filter=project("wide")),None,List("lock","count","Index"))
        for((filter,name) <- List(none -> "a scope",project("main") -> "a scope and a filter")) {
          val scoped=q.copy(filter=filter)
          val sent=sends(s"$said: a, $name",ranking,budget,"a",scoped,Some(f.everything),List("lock","Scope"))
          val kept=SearchBefore.statement(s.postgres,s.config,"a",scoped,east,stored(s),LegPass.Exact,Some(literal(f.everything))).sql
          val leg=kept.substring(kept.indexOf("ann AS MATERIALIZED("),List(",lexical AS MATERIALIZED(",",candidates AS(").map(kept.indexOf).filter(_>0).min)
          assert(leg.endsWith(")") && sent.count(_.contains(leg))==1,s"$said: a, $name: the leg of before, to the character\n$leg\n${sent.mkString("\n")}")
        }
      }
    }},
    "specified: 5.1: a search by meaning that is refused for its vector or its filter sends no lock statement and no statement that reads a piece: a missing vector, a vector of another dimension, a vector of zeros, a malformed filter; without a filter, under a filter and under a scope" -> { (s,f) => door(s) { d =>
      for(mode <- modes; (filter,scope,name) <- List((none,None,"neither"),(project("rare"),None,"a filter"),(none,Some(f.everything),"a scope"),(project("main"),Some(f.everything),"a scope and a filter"))) {
        val q=asked("needle",mode,filter)
        def refused(label: String,expected: (String,Option[String]))(search: => SearchResult): Unit = {
          val (result,sent)=d.sent(outcome(search))
          assertEquals(result.left.map((code,detail) => (code,expected._2.map(_ => detail))),Left((expected._1,expected._2)),s"$mode, $name, $label")
          assertEquals(sent.filter(statement => statement.startsWith("LOCK") || List("ch_search_chunks","ch_search_words","ch_text_").exists(statement.contains)),Nil,s"$mode, $name, $label")
        }
        refused("no vector",("unavailable",Some("query embedding unavailable")))(d.product.search("a",q,scoped(scope),None,ReadBudget.unrestricted))
        refused("two dimensions",("invalid",None))(d.product.search("a",q,scoped(scope),Some(List(1.0,0.0)),ReadBudget.unrestricted))
        refused("zeros",("invalid",None))(d.product.search("a",q,scoped(scope),Some(List(0.0,0.0,0.0)),ReadBudget.unrestricted))
        refused("an empty project",("invalid",None))(d.product.search("a",q.copy(filter=filter.copy(project=Some(""))),scoped(scope),Some(east),ReadBudget.unrestricted))
      }
    }},
    "specified: ruling 4 (b): a reader whose own indexing is off finds, by meaning and in hybrid mode, the sessions that others share and none of its own" -> { (s,f) =>
      s.chooseIndexing("a",false)
      try door(s) { d =>
        for(q <- asked("",SearchMode.Semantic) :: List("needle","copper","half","-later").map(asked(_,SearchMode.Hybrid))) {
          val clue=s"${q.mode} `${q.query}`"
          val result=d.product.search("a",q,Some(east))
          assertEquals((result.hits.map(_.session.id).toSet,result.hits.map(_.session.id).filter(f.own)),(Set(f.shared,f.sharedRare),Nil),clue)
          assertPage(shown(result),model(pieces(s,"a",none,q.query),q,SearchPolicy.hybridPieces),clue)
          assertNothingHidden(result,f.hidden++f.own,f.hiddenPieces,clue)
        }
      } finally s.chooseIndexing("a",true)
    },
    "specified: ruling 4 (d): a hybrid search on a session with less than the lists' working memory answers what it answers on one that has it: with 16 MB the word leg reads through the word index where with 64 MB it reads through both indexes, and the pages are one, without a filter, under a filter and under a scope" -> { (s,f) =>
      val module=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production)
      /** Which form the word leg of the search reads under `memory`, and how many pieces it matched. */
      def read(memory: String,q: SearchQuery,scope: Option[List[UUID]]): (Boolean,Int) = {
        val way=if(scope.isDefined) VectorWay.Scope else if(q.filter==none) VectorWay.Index else VectorWay.Sessions
        val statement=module.candidates(s.search.admitted("a",q.filter,scope.map(literal)),typed(q),stored(s),way)
        IndexedRead.transaction(s.db) { c =>
          Sql.exec(c,s"SET LOCAL work_mem='$memory'"); SemanticLeg.configure(c,SemanticLegBudget.production)
          Sql.one(c,statement.sql+" SELECT g.by_words,(SELECT count(*) FROM matched) FROM form g",statement.args*)(r => (r.getBoolean(1),r.getInt(2))).get
        }
      }
      val scant="16MB"
      door(s,roomy) { has => door(s,scant) { lacks =>
        for(text <- List("needle","half","copper","\"needle thread\"","needle -later"); (filter,scope,name) <- List((none,None,"neither"),(project("wide"),None,"a filter"),(none,Some(f.everything),"a scope"))) {
          val q=asked(text,SearchMode.Hybrid,filter); val clue=s"`$text`, $name"
          def answer(d: Door): SearchResult = d.product.search("a",q,scoped(scope),Some(east),ReadBudget.unrestricted)
          assertEquals(answer(lacks),answer(has),clue)
          assert(answer(has).hits.nonEmpty,clue)
          // Under the filter the reader is admitted to one session of many: the form is the memory's choice there.
          if(filter!=none) assertEquals((read(roomy,q,scope),read(scant,q,scope)._1),((false,read(scant,q,scope)._2),true),clue)
        }
      }}
    },
    "specified: OR.R51: a session whose only match is a metadata value of its head is no hit of a hybrid search, as before: the word of its title, which no piece holds, finds the vector leg's sessions alone and gives none a credit" -> { (s,f) => door(s) { d =>
      assertEquals((count(s,"SELECT count(*) FROM ch_revision_info WHERE session_id=? AND metadata->>'title'='harbour notes'",f.titled),pieces(s,"a",none,"harbour").count(_.holds)),(1,0))
      val meant=d.product.search("a",asked("",SearchMode.Semantic),Some(east))
      val found=d.product.search("a",asked("harbour",SearchMode.Hybrid),Some(east))
      assert(!meant.hits.exists(_.session.id==f.titled),"the fixture: the session of the title is outside the window")
      assertEquals((found.total,found.hits.map(_.session.id).toSet,found.hits.count(_.score>1.0/(SearchPolicy.reciprocalRankConstant+1)+1e-12)),(meant.total,meant.hits.map(_.session.id).toSet,0))
      assertEquals(d.product.search("a",asked("harbour",SearchMode.Lexical),None).total,0)
    }},
    "specified: ruling 3: every typed value of a search is a bound parameter: no token of the query's text, of the filter's project, branch and tags, of the scope's ids or of the reader stands in the text of any statement that the search sends, in semantic and in hybrid mode, without a filter, under a filter and under a scope; and each search answers" -> { (s,f) =>
      // The times of a filter are instants and the query's vector is numbers: neither can carry a token; the
      // recording keeps texts, and a bound value is no part of one.
      val reader="readerq7z9k"
      val (owned,branch,tags,producer)=("projectw3x8m","branchk2v5t",List("tagj6n4c","tagh9d1r"),"producerz8p3f")
      s.db.transaction { c =>
        Sql.exec(c,"INSERT INTO ch_users VALUES(?,?,true,'synthetic')",reader,reader)
        Sql.exec(c,"INSERT INTO ch_owner_targets(owner,profile) VALUES(?,?)",reader,s.config.profile)
      }
      s.share("a",reader)
      val request={ val base=snapshot("tokens",owned,List("needle thread o'token5y2b here")); base.copy(metadata=base.metadata.copy(gitBranch=Some(branch),tags=tags),source=base.source.copy(collectorNamespace="tokens")) }
      val session=s.postgres.ingest("a",request).sessionId
      assert(s.postgres.publish(claim(s,"a",session),placed(session,request,0.02,0.0)))
      val filter=none.copy(project=Some(owned),gitBranch=Some(branch),tags=tags)
      val scope=SessionScope(List(session,f.plain,f.unread),List(producer))
      val tokens=List("token5y2b",reader,owned,branch,producer,session.toString,f.plain.toString,f.unread.toString)++tags
      door(s) { d =>
        for(mode <- modes; (within,sought,name) <- List((SessionScope.none,none,"neither"),(SessionScope.none,filter,"a filter"),(scope,none,"a scope"),(scope,filter,"a scope and a filter"))) {
          val (result,sent)=d.sent(d.product.search(reader,asked("needle o'token5y2b",mode,sought),within,Some(east),ReadBudget.unrestricted))
          assert(result.hits.exists(_.session.id==session),s"$mode, $name: the search answers with the session of the tokens")
          assert(sent.exists(_.contains("ann AS MATERIALIZED(")),s"$mode, $name: the search's statements were recorded")
          for(statement <- sent; token <- tokens) assert(!statement.toLowerCase.contains(token),s"$mode, $name: the typed token $token stands in a statement's text:\n$statement")
        }
      }
    },
    "specified: OR.R17: every statement of a search runs in one snapshot: a publication that is committed after the count of a filtered search and before its leg, of a piece nearer the query than every other and holding the word, changes nothing of the answer; the next search has it" -> { (s,f) =>
      for(mode <- modes) {
        val q=asked("needle",mode,project("rare"))
        val steady=shown(s.search.search("a",q,Some(east)))
        assert(Set(f.rare,f.sharedRare).subsetOf(steady._2.map(_._1).toSet),s"$mode: the sessions of the project")
        var late=Option.empty[UUID]
        // The piece that is published meanwhile is the nearest of all and holds the word more often than any other:
        // the first by both ranks, so the first hit of the next search in either mode.
        val (held,nearer)=if(mode==SearchMode.Semantic) ("needle needle thread late",0.003) else ("needle needle needle thread late",0.002)
        // The count of the search's filter, told by its text as the retrieval builds it.
        val count=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production).count(s.search.admitted("a",q.filter,None),stored(s)).sql
        val acting=new ActingOnce(_==count,() => late=Some(publish(s,"a",s"late $mode","rare",List(held),nearer,0.0)._1))
        val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),acting)
        try {
          val result=new PostgresSearch(db,new PostgresArchive(db,s.config),s.config).search("a",q,Some(east))
          assertEquals((acting.acted.get()>=1,late.isDefined),(true,true),s"$mode: the count was sent, and the publication made after it")
          assertEquals(shown(result),steady,s"$mode: the answer of the snapshot")
        } finally db.close()
        assertEquals(s.search.search("a",q,Some(east)).hits.headOption.map(_.session.id),late,s"$mode: the next search")
      }
    },
    "specified: unit WF (the wide filter), N3: under a filter that leaves more pieces than a window, the exact bound being lowered so that the walk is sent after the count, the page is the page of the statement of before on the same state: hits, pieces, scores, order and total, in semantic and in hybrid mode, for a word, a phrase, a stemmed word, a negated term and negated terms alone; for the owner and for a reader of the owner's group; under the product's bound of the word leg and under a bound that the lists of the whole archive pass and the reader's pieces do not, with 64 MB and with 4 MB of working memory; nothing of a page is hidden, where for the case the sessions of the owner whom neither reader may read and a tombstone of the reader's are of the filter's project, each of their rows nearer the query than every piece of a page" -> { (s,f) =>
      // The exact bound 0: the filter's pieces are walked. Only a filter that leaves more pieces than a window is
      // asked so. Under one that leaves fewer the door asks the walk for every one of them and refuses the search
      // where the walk does not give them all, as it did not on this fixture in the form piece (22 pieces of the
      // project `rare`): the product ranks such a filter's pieces exactly and sends no walk.
      val walked=SemanticLegBudget.production.copy(exactScanChunks=0)
      val wide=project("wide")
      val texts=List("needle","copper","half","\"needle thread\"","threads","needle -later","-later","-needle -copper")
      def compared(d: Door,label: String,reader: String,ranking: LexicalRanking): Unit =
        for(q <- asked("",SearchMode.Semantic,wide) :: texts.map(asked(_,SearchMode.Hybrid,wide))) {
          val clue=s"$label, ${q.mode} `${q.query}`"
          val index=d.search(ranking,walked)
          val (result,sent)=d.sent(index.search(reader,q,Some(east)))
          assertEquals(sequence(s,index,ranking,walked,reader,q,None,sent),List("lock","count","Index"),clue)
          assertEquals(shown(result),before(s,reader,q),clue)
          assert(result.hits.nonEmpty,clue)
          assertNothingHidden(result,hiddenFrom(f,reader),f.hiddenPieces,clue)
        }
      val product=LexicalRanking.production
      // The reader's pieces under the filter are more than a window, and each holds `needle`; the lists of the whole
      // archive that hold it are more: under a bound of the reader's own the bounded read does not answer that text,
      // and one of today's forms does, by the session's working memory.
      val own=pieces(s,"a",wide,"needle").count(_.holds)
      val lists=count(s,"SELECT count(*) FROM ch_search_words w WHERE w.words @@ websearch_to_tsquery('english','needle')")
      assert(own>window && lists>own && lists<=product.hybridPieces,s"$own of the reader's pieces under the filter hold the word, $lists lists of the archive")
      // The states keep every row that is hidden from these readers in another project, where no walk is asked: with
      // a walk's test of a row that asked no owner's condition this case was green (a deliberate fault of the unit's
      // author). So for the case the two sessions of the owner whom neither reader may read and the reader's
      // tombstone are of the filter's project: 55 rows that pass the filter, hold the words and lie nearer the query
      // than every piece a page may show.
      val refused=List(f.unread,f.crowd,f.gone)
      inProject(s,refused,"wide") {
        assertEquals(count(s,"SELECT count(*) FROM ch_search_chunks sc JOIN ch_revision_info r ON r.session_id=sc.session_id AND r.revision=sc.revision WHERE sc.session_id=ANY(?::uuid[]) AND r.metadata->>'project'='wide'",literal(refused)),55,"the hidden rows under the filter")
        assertEquals(pieces(s,"a",wide,"needle").count(_.holds),own,"the reader's pieces under the filter are what they were")
        for(memory <- List(roomy,tight)) door(s,memory) { d =>
          compared(d,s"$memory: a","a",product)
          compared(d,s"$memory: a, a bound of $own","a",product.copy(hybridPieces=own))
          compared(d,s"$memory: b","b",product)
        }
      }
    }
  )

  private final case class Profiled(filler: UUID,near: UUID,far: UUID,other: UUID)
  /** SearchManyMatchesTest's fixture of the profile's test, with a window's worth of pieces before it so that the
    * word leg reads: `near` holds the word in two pieces inside the window; `far`, outside it, holds it in three,
    * of which the one that holds it most often has its search row and its list labelled with a profile of another
    * embedding space of the same dimensions (the generation keeps its profile, the piece its stored vector).
    * Reader `a` is admitted to 3 of the 8 published sessions, so that the form of the word leg is the memory's
    * choice. */
  private def profiled(s: PostgresStore): Profiled = {
    val (filler,_)=publish(s,"a","filler","wide",List.tabulate(window+100)(index => s"plain filler $index"),0.1,0.0005)
    val (near,_)=publish(s,"a","near","main",List("profword near 0","profword near 1"),0.05,0.001)
    val (far,_)=publish(s,"a","far","main",List("profword profword profword profword zero","profword one","profword profword two"),1.2,0.001)
    List.tabulate(5)(n => publish(s,"c",s"crowd $n","main",List(s"plain crowd $n"),1.3,0.0))
    val zero=searchRows(s,"session_id=? AND ordinal=0",far).head
    val other=s.config.copy(embedding=s.config.embedding.copy(revision="different-space-same-dimensions"))
    s.db.transaction { c =>
      PostgresAdapter.registered(c,IndexProfileCatalog.current(other),form)
      assertEquals((Sql.exec(c,"UPDATE ch_search_words SET profile=? WHERE id=?",other.profile,zero),Sql.exec(c,"UPDATE ch_search_chunks SET profile=? WHERE id=?",other.profile,zero)),(1,1))
      Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)); Sql.exec(c,"ANALYZE")
    }
    Profiled(filler,near,far,zero)
  }

  cases("the profiles",walkable(profiled))(
    "specified: ruling 4 (a): a piece of a profile of another embedding space is no candidate of the word leg of a hybrid search, in each of the leg's two forms: the session that the words alone find is a hit and is represented by its best piece of a compatible profile, where the piece of the other space holds the word most often" -> { (s,f) =>
      val q=asked("profword",SearchMode.Hybrid)
      val module=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production)
      val statement=module.candidates(s.search.admitted("a",none,None),typed(q),stored(s),VectorWay.Index)
      assertEquals(count(s,"SELECT count(*) FROM ch_search_words w WHERE w.words @@ websearch_to_tsquery('english','profword')"),5)
      for((memory,byWords) <- List(roomy -> false,tight -> true)) door(s,memory) { d =>
        // The form that reads under this memory, and the pieces it matched: the four of a compatible profile.
        val read=IndexedRead.transaction(s.db) { c =>
          Sql.exec(c,s"SET LOCAL work_mem='$memory'"); SemanticLeg.configure(c,SemanticLegBudget.production)
          Sql.one(c,statement.sql+" SELECT g.by_words,(SELECT count(*) FROM matched),(SELECT count(*) FROM ann) FROM form g",statement.args*)(r => (r.getBoolean(1),r.getInt(2),r.getInt(3))).get
        }
        assertEquals(read,(byWords,4,window),memory)
        val result=d.product.search("a",q,Some(east))
        assertEquals((result.hits.map(_.session.id).toSet,result.hits.find(_.session.id==f.far).map(_.chunks.head.text),result.hits.flatMap(_.chunks).map(_.id).filter(_==f.other)),
          (Set(f.filler,f.near,f.far),Some("profword profword two"),Nil),memory)
      }
    }
  )

  private final case class Paged(pairs: List[(UUID,UUID)],level: List[UUID],rest: List[UUID],nearby: UUID,dotted: UUID,crowd: List[UUID]) {
    val ofC: List[UUID] = pairs.flatMap((nearer,worded) => List(nearer,worded))++level++rest
    val ofA: List[UUID] = List(nearby,dotted)++crowd
  }
  private val crowdSessions=12
  private val crowdPieces=100
  private val pagePairs=6
  private val pageLevel=6
  /** The pages: 22 sessions of owner `c`, one piece each, so that a page of fewer sessions is full and its edge
    * falls between equal scores, in each mode.
    *
    *  - `pairs`, nearest the query, each piece at a distance of its own: the nearer session of a pair holds
    *    `pageword` once less than the other, and a pair holds it more often than the next one. So the nearer is one
    *    place ahead by the vector and one behind by the words, and the two fused scores of a pair are one number.
    *  - `level`, farther: six sessions at one vector, without the word: by meaning their scores are one number.
    *  - `rest`: four more, farther still.
    *
    * And of owner `a`, whom `c` shares no group with: `nearby`, more pieces than a window, nearest the query, so
    * that a word leg reads; `dotted`, outside the window, whose one piece holds `gateway_deploy.py`, a term that
    * the lists hold cut into three words; and `crowd`, outside the window too: twelve sessions of a hundred pieces
    * that each hold `rankword`, once, but the last piece of each session, which holds it five times. So of the
    * 1,200 pieces that hold the word the twelve best by rank are the last of their sessions, and the first thousand
    * in the order of session, place and id are the whole of ten sessions and no piece of the other two. */
  private def paged(s: PostgresStore): Paged = {
    def words(count: Int): String = List.fill(count)("pageword").mkString(" ")
    val pairs=List.tabulate(pagePairs) { pair =>
      val (nearer,_)=publish(s,"c",s"pair $pair nearer","main",List(s"${words(2*(pagePairs-pair)-1)} nearer $pair"),0.1+0.02*(2*pair),0.0)
      val (worded,_)=publish(s,"c",s"pair $pair worded","main",List(s"${words(2*(pagePairs-pair))} worded $pair"),0.1+0.02*(2*pair+1),0.0)
      (nearer,worded)
    }
    val level=List.tabulate(pageLevel)(n => publish(s,"c",s"level $n","main",List(s"plain level $n"),0.5,0.0)._1)
    val rest=List.tabulate(4)(n => publish(s,"c",s"rest $n","main",List(s"plain rest $n"),0.7+0.05*n,0.0)._1)
    val (nearby,_)=publish(s,"a","nearby","wide",List.tabulate(window+100)(index => s"plain nearby $index"),0.05,0.0005)
    val (dotted,_)=publish(s,"a","dotted","main",List("the script gateway_deploy.py is kept here"),1.3,0.0)
    val crowd=List.tabulate(crowdSessions) { n =>
      val texts=List.tabulate(crowdPieces)(index => if(index==crowdPieces-1) s"rankword rankword rankword rankword rankword crowd $n last" else s"rankword crowd $n $index")
      publish(s,"a",s"crowd $n","main",texts,1.0+0.01*n,0.0001)._1
    }
    s.db.transaction { c => Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)); Sql.exec(c,"ANALYZE") }
    Paged(pairs,level,rest,nearby,dotted,crowd)
  }

  cases("the pages",walkable(paged))(
    "specified: ruling 6, 2a: a full page: of 22 sessions found, the pages of 1, of 5 and of 7 sessions at every offset are the model's and are the slices of the whole answer, in semantic and in hybrid mode, where the two scores at an edge of a page are equal: six sessions at one vector, and six pairs of sessions whose places by the words and by the vector are exchanged" -> { (s,f) => door(s) { d =>
      val admitted=pieces(s,"c",none,"pageword")
      assertEquals((admitted.size,admitted.map(_.session).toSet,admitted.count(_.holds)),(f.ofC.size,f.ofC.toSet,2*pagePairs))
      // The places after which two neighbours of the whole answer have one score: a place k is the edge of a page
      // where the hits before it number a multiple of the page's size.
      val tied=Map(SearchMode.Semantic -> (2*pagePairs+1 until 2*pagePairs+pageLevel).toList,SearchMode.Hybrid -> List.tabulate(pagePairs)(pair => 2*pair+1))
      for((mode,text) <- List(SearchMode.Semantic -> "",SearchMode.Hybrid -> "pageword")) {
        val whole=d.product.search("c",asked(text,mode),Some(east))
        val scores=whole.hits.map(_.score)
        assertEquals((whole.total,whole.hits.size),(f.ofC.size,f.ofC.size),mode.toString)
        assertPage(shown(whole),model(admitted,asked(text,mode),SearchPolicy.hybridPieces),mode.toString)
        assertEquals((1 until scores.size).filter(place => scores(place-1)==scores(place)).toList,tied(mode),s"$mode: the neighbours of one score")
        for(limit <- List(1,5,7)) {
          assert((limit until whole.total by limit).exists(tied(mode).contains),s"$mode, pages of $limit: no edge between equal scores")
          for(offset <- 0 until whole.total by limit) {
            val q=asked(text,mode).copy(limit=limit,offset=offset)
            val clue=s"$mode, a page of $limit at $offset"
            val result=d.product.search("c",q,Some(east))
            assertEquals((result.total,result.hits.size),(whole.total,math.min(limit,whole.total-offset)),clue)
            assertPage(shown(result),model(admitted,q,SearchPolicy.hybridPieces),clue)
            assertEquals(shown(result)._2,shown(whole)._2.slice(offset,offset+limit),clue)
          }
        }
      }
    }},
    "specified: ruling 6, 2c: a text that the rewrite of its terms changes is searched as rewritten: `gateway_deploy.py`, which as typed matches no list and as rewritten the one piece that holds it, outside the vector window: in hybrid mode that piece's session is a hit by its words, the page is the page of the statement of before, and under a scope the model's" -> { (s,f) => door(s) { d =>
      val text="gateway_deploy.py"
      def lists(query: String): Int = count(s,"SELECT count(*) FROM ch_search_words w WHERE w.words @@ websearch_to_tsquery('english',?)",query)
      assertEquals((WordRule.websearch(text)==text,lists(WordRule.websearch(text)),lists(text)),(false,1,0),"the fixture: the rewrite changes the text and the lists that match it")
      val admitted=pieces(s,"a",none,text)
      val holding=admitted.filter(_.holds)
      assertEquals((admitted.map(_.session).toSet,holding.map(_.session)),(f.ofA.toSet,List(f.dotted)))
      assert(admitted.count(_.distance<holding.head.distance)>=window,"the fixture: the piece that holds the term lies outside the window")
      assertEquals(d.product.search("a",asked(text,SearchMode.Semantic),Some(east)).hits.map(_.session.id),List(f.nearby),"by meaning the session of the term is no hit")
      val q=asked(text,SearchMode.Hybrid)
      val result=d.product.search("a",q,Some(east))
      assertEquals((result.total,result.hits.map(_.session.id).toSet,result.hits.find(_.session.id==f.dotted).map(_.chunks.head.id)),(2,Set(f.nearby,f.dotted),Some(holding.head.id)))
      assertEquals(shown(result),before(s,"a",q))
      assertPage(shown(d.product.search("a",q,SessionScope(f.ofA++f.ofC,Nil),Some(east),ReadBudget.unrestricted)),model(admitted,q,SearchPolicy.hybridPieces),"a scope of every session")
      assertNothingHidden(result,f.ofC.toSet,Set.empty,"the term")
    }},
    "specified: ruling 6, 2b: the candidates of the word leg are the best by their rank, where the rank and the order of session, place and id disagree: of 1,200 pieces that hold `rankword`, more than a window and at most the bound, all outside the vector window, the twelve that hold it most often are the last of their sessions; each of the twelve sessions is a hit and is represented by that piece; the page is the page of the statement of before, and under a scope the model's" -> { (s,f) => door(s) { d =>
      val q=asked("rankword",SearchMode.Hybrid)
      val admitted=pieces(s,"a",none,q.query)
      val holding=admitted.filter(_.holds)
      val ranked=holding.sorted(using ordered(-_.lex))
      val (best,once)=ranked.splitAt(crowdSessions)
      assertEquals((holding.size,holding.map(_.session).toSet,best.map(_.session).toSet,best.map(_.ordinal).distinct),(crowdSessions*crowdPieces,f.crowd.toSet,f.crowd.toSet,List(crowdPieces-1)))
      assert(holding.size>window && holding.size<=SearchPolicy.hybridPieces && best.map(_.lex).min>once.map(_.lex).max,"the fixture: more matching pieces than a window, at most the bound, and twelve of a higher rank")
      assertEquals(admitted.sorted(using ordered(_.distance)).take(window).count(_.holds),0,"the fixture: no piece of the vector window holds the word")
      // The first thousand in the order of session, place and id: ten sessions whole, and no piece of two.
      val placed=holding.sorted(using ties).take(window)
      assertEquals((placed.map(_.session).toSet.size,ranked.take(window).map(_.session).toSet.size),(window/crowdPieces,crowdSessions))
      val result=d.product.search("a",q,Some(east))
      assertEquals((result.total,result.hits.map(_.session.id).toSet),(1+crowdSessions,f.crowd.toSet+f.nearby))
      assertEquals(result.hits.filter(hit => f.crowd.contains(hit.session.id)).map(_.chunks.head.id).toSet,best.map(_.id).toSet,"each session of the word is represented by its piece of the highest rank")
      assertEquals(shown(result),before(s,"a",q))
      assertNothingHidden(result,f.ofC.toSet,Set.empty,"no scope")
      val everything=f.ofA++f.ofC
      val within=shown(d.product.search("a",q,SessionScope(everything,Nil),Some(east),ReadBudget.unrestricted))
      assertPage(within,model(admitted,q,SearchPolicy.hybridPieces),"a scope of every session")
      assertEquals(within,before(s,"a",q,LegPass.Exact,Some(literal(everything))),"a scope of every session: the statement of before")
    }}
  )

  private val archive=new PieceArchive(form)
  /** The rows of the archive that no reader is admitted to: the pieces of the owner the reader may not read, and
    * the rows of a staged and of a retired generation, of a session without a published one and of a tombstone. */
  private def archiveHidden(s: PostgresStore,f: archive.Archive): (Set[UUID],Set[UUID]) = {
    val sessions=(f.hidden++f.extra).toSet
    val rows=searchRows(s,"session_id=ANY(?::uuid[]) OR generation=ANY(ARRAY(SELECT md5('piece-plan-generation-extra-'||k)::uuid FROM generate_series(0,?) k))",literal(sessions),archive.extraKinds-1)
    assertEquals(rows.size,3000+archive.extraKinds*archive.extraRows)
    (sessions,rows)
  }

  cases("the archive",walkable(archive.plant))(
    "specified: 4.8, K3: under a filter, on an archive of 31,800 pieces: the count is sent first; a filter that leaves fewer pieces than a window, or more and at most the exact bound, is answered by the admitted sessions' pieces ranked exactly, with no statement that walks a vector index, and the page is the model's, under the product's bound of the word leg and under a bound of 3; a filter that leaves more than the exact bound walks the index, and its page is the page of the statement of before; nothing of a page is hidden, where 3,020 hidden rows lie nearest the query and hold every word" -> { (s,f) => door(s) { d =>
      val (hiddenSessions,hiddenRows)=archiveHidden(s,f)
      val budget=SemanticLegBudget.production
      val texts=List("needle","tenth","trio","quad","\"amber lantern\"","needle -half","-needle","-trio -quad")
      for((name,expected,bounds) <- List(("narrow",f.narrow,List(SearchPolicy.hybridPieces)),("rare",f.rare,List(SearchPolicy.hybridPieces,3)));
          q <- asked("",SearchMode.Semantic,project(name)) :: texts.map(asked(_,SearchMode.Hybrid,project(name))); bound <- (if(q.mode==SearchMode.Hybrid) bounds else bounds.take(1))) {
        val clue=s"project $name, ${q.mode} `${q.query}`, a bound of $bound"
        val ranking=LexicalRanking.production.copy(hybridPieces=bound)
        val index=d.search(ranking,budget)
        val (result,sent)=d.sent(index.search("a",q,Some(east)))
        assertEquals(sequence(s,index,ranking,budget,"a",q,None,sent),List("lock","count","Sessions"),clue)
        val admitted=pieces(s,"a",q.filter,q.query)
        assertEquals(admitted.map(_.session).toSet,expected.toSet,clue)
        assertPage(shown(result),model(admitted,q,bound),clue)
        assertNothingHidden(result,hiddenSessions,hiddenRows,clue)
      }
      // The bound decides on this fixture: four pieces of one session of `rare`, outside the window, hold `quad`.
      val quad=pieces(s,"a",project("rare"),"quad")
      val worded=quad.filter(_.holds).map(_.session).distinct
      def found(bound: Int): Boolean = model(quad,asked("quad",SearchMode.Hybrid),bound)._2.map(_._1).exists(worded.contains)
      assertEquals((quad.count(_.holds),worded.size,found(SearchPolicy.hybridPieces),found(3)),(4,1,true,false))
      // More than the exact bound: the walk, which the statement of before makes too.
      val smaller=budget.copy(exactScanChunks=5000)
      for(q <- List(asked("",SearchMode.Semantic,project("rare")),asked("trio",SearchMode.Hybrid,project("rare")),asked("needle -half",SearchMode.Hybrid,project("rare")))) {
        val clue=s"an exact bound of 5,000, ${q.mode} `${q.query}`"
        val index=d.search(LexicalRanking.production,smaller)
        val (result,sent)=d.sent(index.search("a",q,Some(east)))
        assertEquals(sequence(s,index,LexicalRanking.production,smaller,"a",q,None,sent),List("lock","count","Index"),clue)
        assertEquals(shown(result),before(s,"a",q),clue)
        assertNothingHidden(result,hiddenSessions,hiddenRows,clue)
      }
    }},
    "unit MF (the medium filter), B1, through the agents' door: under a filter that leaves more than 20,000 pieces and at most the product's exact bound, here the 28,800 pieces of the reader's 96 sessions by their branch, a search sends the lock statement, the count and the admitted sessions' pieces ranked exactly, and no statement that walks a vector index; the page is the model's, by meaning and in hybrid mode, for a text under the bound of the word leg and for one above it; nothing of it is hidden, where 3,020 hidden rows lie nearest the query and hold every word" -> { (s,f) => door(s) { d =>
      val (hiddenSessions,hiddenRows)=archiveHidden(s,f)
      val (ranking,budget)=(LexicalRanking.production,SemanticLegBudget.production)
      val ofBranch=none.copy(gitBranch=Some("main"))
      for(q <- asked("",SearchMode.Semantic,ofBranch) :: List("tenth","trio","needle -half").map(asked(_,SearchMode.Hybrid,ofBranch))) {
        val clue=s"${q.mode} `${q.query}`"
        val (result,sent)=d.sent(d.product.search("a",q,Some(east)))
        assertEquals(sequence(s,d.product,ranking,budget,"a",q,None,sent),List("lock","count","Sessions"),clue)
        val admitted=pieces(s,"a",q.filter,q.query)
        assertEquals((admitted.size,admitted.map(_.session).toSet),(28800,f.admitted),clue)
        assertPage(shown(result),model(admitted,q,SearchPolicy.hybridPieces),clue)
        assertNothingHidden(result,hiddenSessions,hiddenRows,clue)
      }
    }},
    "unit MF (the medium filter), E, who may be found on the two routes that the unit adds, through the agents' door: where a filter's set above 20,000 pieces is ranked exactly, and where a leg that is short after its second pass is counted once more and ranked exactly, each page is the model's over the pieces that the exact search admits to the reader, and no page, count or representing piece is of a session or a row that is hidden from that reader, where 3,020 such rows lie nearest the query and hold every word: for the reader, for the member of the reader's group, and with the indexing of the group's other owner off; and for the owner outside the group, whose own pieces 3,000 of those rows are, on the exact route, and for a query at the other end, where that owner's walks are short, on the completion's, whose page is then the exact route's" -> { (s,f) => door(s) { d =>
      val (hiddenSessions,hiddenRows)=archiveHidden(s,f)
      val ranking=LexicalRanking.production
      val ofBranch=none.copy(gitBranch=Some("main"))
      // Both walks end after one batch, every row of which is hidden from the readers a and b; the exact bound is
      // below the 9,000 pieces of rare.
      val starved=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=5000)
      def held(label: String,budget: SemanticLegBudget,reader: String,q: SearchQuery,expected: List[String],sessions: Set[UUID],hidden: Set[UUID],hiddenPieces: Set[UUID]): Unit = {
        val clue=s"$label: $reader, ${q.mode} `${q.query}`"
        val index=d.search(ranking,budget)
        val (result,sent)=d.sent(index.search(reader,q,Some(east)))
        assertEquals(sequence(s,index,ranking,budget,reader,q,None,sent),expected,clue)
        val admitted=pieces(s,reader,q.filter,q.query)
        assertEquals(admitted.map(_.session).toSet,sessions,clue)
        assertPage(shown(result),model(admitted,q,SearchPolicy.hybridPieces),clue)
        assertNothingHidden(result,hidden,hiddenPieces,clue)
      }
      val exactly=List("lock","count","Sessions")
      def routes(label: String,sessions: Set[UUID],hidden: Set[UUID],hiddenPieces: Set[UUID]): Unit = for(reader <- List("a","b"); mode <- modes) {
        val text=if(mode==SearchMode.Semantic) "" else "trio"
        held(s"$label, a set above 20,000 pieces",SemanticLegBudget.production,reader,asked(text,mode,ofBranch),exactly,sessions,hidden,hiddenPieces)
        held(s"$label, a completion under a filter",starved,reader,asked(text,mode,project("rare")),List("lock","count","Index","Index","count","Sessions"),f.rare.toSet,hidden,hiddenPieces)
        held(s"$label, a completion without a filter",starved,reader,asked(text,mode),List("lock","Index","count","Index","count","Sessions"),sessions,hidden,hiddenPieces)
      }
      routes("every owner indexed",f.admitted,hiddenSessions,hiddenRows)
      // The owner outside the group reads its own ten sessions, 3,000 pieces, and nothing of the group's.
      val others=searchRows(s,"session_id<>ALL(?::uuid[])",literal(f.hidden))
      val (own,foreign)=(f.hidden.toSet,f.admitted++f.extra)
      // Its pieces are the nearest to the query of the other cases, and no walk is short for it there. A walk that
      // ends after one batch is short for it where the query lies at the other end, nearest the group's pieces:
      // its completions, against an exact bound of 2,000 pieces, then give the page of the exact route, which
      // sends the count and the ranking alone.
      val west=List(-1.0,0.0,0.0)
      def opposite(label: String,budget: SemanticLegBudget,q: SearchQuery,expected: List[String]): Page = {
        val clue=s"$label: c, ${q.mode} `${q.query}`"
        val index=d.search(ranking,budget)
        val (result,sent)=d.sent(index.search("c",q,Some(west)))
        assertEquals(sequence(s,index,ranking,budget,"c",q,None,sent),expected,clue)
        assert(result.hits.nonEmpty && result.hits.forall(hit => own(hit.session.id)),s"$clue: the reader's own sessions")
        assertNothingHidden(result,foreign,others,clue)
        shown(result)
      }
      val few=starved.copy(exactScanChunks=2000)
      for(mode <- modes) {
        val text=if(mode==SearchMode.Semantic) "" else "trio"
        held("the owner outside the group",SemanticLegBudget.production,"c",asked(text,mode,ofBranch),exactly,own,foreign,others)
        val ranked=opposite("the owner outside the group, the query at the other end",SemanticLegBudget.production,asked(text,mode,ofBranch),exactly)
        assertEquals(opposite("the owner outside the group, a completion under a filter",few,asked(text,mode,ofBranch),List("lock","count","Index","Index","count","Sessions")),ranked,mode.toString)
        assertEquals(opposite("the owner outside the group, a completion without a filter",few,asked(text,mode),List("lock","Index","count","Index","count","Sessions")),ranked,mode.toString)
      }
      // The indexing of owner b off: its three sessions are no reader's, and the 27,900 pieces left are ranked exactly.
      s.chooseIndexing("b",false)
      try routes("owner b's indexing off",f.admitted--f.twin,hiddenSessions++f.twin,hiddenRows++searchRows(s,"session_id=ANY(?::uuid[])",literal(f.twin)))
      finally s.chooseIndexing("b",true)
    }},
    "specified: OR.R19, 5.1: without a filter, on an archive of 31,800 pieces of which the 3,020 nearest the query are hidden: a text that at most 10,000 of the reader's pieces match has the page of the statement of before, also negated terms alone; a text that more match has the vector leg's sessions alone, where the statement of before added sessions by the words; under a scope the page is the model's and that of the statement of before" -> { (s,f) => door(s) { d =>
      val (hiddenSessions,hiddenRows)=archiveHidden(s,f)
      val (ranking,budget)=(LexicalRanking.production,SemanticLegBudget.production)
      val meant=d.product.search("a",asked("",SearchMode.Semantic),Some(east))
      val window=meant.hits.map(_.session.id).toSet
      assertEquals(shown(meant),before(s,"a",asked("",SearchMode.Semantic)))
      val worded=pieces(s,"a",project("rare"),"trio").filter(_.holds).map(_.session).distinct match { case List(one) => one; case other => fail(s"the fixture: ${other.size} sessions hold the words") }
      assert(!window(worded),"the fixture: the session of the rare words is outside the window")
      // Under the bound: 2,880, 3, 4, 2 and 2 of the reader's 28,800 pieces match.
      for(text <- List("tenth","trio","quad","\"amber lantern\"","-needle")) {
        val q=asked(text,SearchMode.Hybrid)
        val (result,sent)=d.sent(d.product.search("a",q,Some(east)))
        assertEquals(sequence(s,d.product,ranking,budget,"a",q,None,sent),List("lock","Index"),text)
        assertEquals(shown(result),before(s,"a",q),text)
        assertNothingHidden(result,hiddenSessions,hiddenRows,text)
        if(text!="tenth") assert(result.hits.exists(_.session.id==worded),s"`$text`: the session that only the words find")
      }
      // Above it: 28,798, 14,400 and 28,797 match.
      for(text <- List("needle","half","-trio")) {
        val q=asked(text,SearchMode.Hybrid)
        val result=d.product.search("a",q,Some(east))
        assertEquals((result.total,result.hits.map(_.session.id).toSet,result.countScope,result.rankingLimit),(meant.total,window,SearchCountScope.CandidateWindow,Some(2*SearchPolicy.candidatesPerLeg)),text)
        assertNothingHidden(result,hiddenSessions,hiddenRows,text)
        val earlier=before(s,"a",q)
        assert(earlier._2.map(_._1).toSet!=window,s"`$text`: the statement of before found the same sessions: the case would not tell the bound")
      }
      // A scope of a project's sessions and of every hidden one: ranked exactly, as before.
      val named=f.rare++f.hidden++f.extra
      for(q <- asked("",SearchMode.Semantic) :: List("trio","needle -half","-needle").map(asked(_,SearchMode.Hybrid))) {
        val clue=s"a scope, ${q.mode} `${q.query}`"
        val (result,sent)=d.sent(d.product.search("a",q,SessionScope(named,Nil),Some(east),ReadBudget.unrestricted))
        assertEquals(sequence(s,d.product,ranking,budget,"a",q,Some(named),sent),List("lock","Scope"),clue)
        assertPage(shown(result),model(pieces(s,"a",none,q.query).filter(piece => f.rare.contains(piece.session)),q,SearchPolicy.hybridPieces),clue)
        assertEquals(shown(result),before(s,"a",q,LegPass.Exact,Some(literal(named))),clue)
        assertNothingHidden(result,hiddenSessions,hiddenRows,clue)
      }
    }},
    "specified: ruling 4 (c): what a hybrid search sends when its first pass comes back short: the walk, the count, and then the admitted sessions' pieces exactly or the walk once more under the wider budget, each once, with one and the same word leg in both passes but for where reached takes a session's lineage from, lineages in the walk and admitted in the exact pass; and it answers what the search under the product's budget answers" -> { (s,f) => door(s) { d =>
      val (hiddenSessions,hiddenRows)=archiveHidden(s,f)
      val q=asked("trio",SearchMode.Hybrid)
      // SemanticLegBudgetTest's device: a first pass of one tuple ends after its first batch, every row of which is
      // hidden here (3,020 hidden rows lie nearest the query).
      val starved=SemanticLegBudget(1,5000,1000000,64,5000,SemanticLegBudget.gatePieces,5000,5000)
      // The walk without a filter and a scope holds the admitted sessions as a list of ids, and its `reached`
      // joins the relation `lineages` for the lineage that the exact pass's `admitted` carries itself
      // (PieceRetrieval.wordLeg; ruling 3 of unit AL of the campaign of the embedding models).
      val lineages="lineages AS MATERIALIZED(SELECT a.id,a.published,g.lineage,g.lineage_version FROM admitted a JOIN ch_generations g ON g.id=a.published),"
      val (joinsLineages,joinsAdmitted)=(" FULL JOIN lineages c ON "," FULL JOIN admitted c ON ")
      def times(text: String,part: String): Int = text.split(java.util.regex.Pattern.quote(part),-1).length-1
      /** The relations of the word leg in a statement's text: from the text's query to the candidates, with the
        * lineage's relation written back: `lineages` dropped, and `reached` joining `admitted`. */
      def wordLeg(statement: String): String = {
        val (from,to)=(statement.indexOf("asked AS MATERIALIZED("),statement.indexOf(",candidates AS("))
        assert(from>0 && to>from,statement)
        val leg=statement.substring(from,to)
        (leg.substring(0,leg.indexOf(",ann AS MATERIALIZED("))+leg.substring(leg.indexOf(",form AS MATERIALIZED("))).replace(lineages,"").replace(joinsLineages,joinsAdmitted)
      }
      val product=d.product.search("a",q,Some(east))
      assertEquals(shown(product),before(s,"a",q))
      for((budget,expected) <- List(starved -> List("lock","Index","count","Index"),starved.copy(exactScanChunks=30000) -> List("lock","Index","count","Sessions"))) {
        val clue=s"an exact bound of ${budget.exactScanChunks}"
        val index=d.search(LexicalRanking.production,budget)
        val (result,sent)=d.sent(index.search("a",q,Some(east)))
        assertEquals(sequence(s,index,LexicalRanking.production,budget,"a",q,None,sent),expected,clue)
        val passes=sent.filter(_.contains("ann AS MATERIALIZED("))
        assertEquals((passes.size,passes.map(wordLeg).distinct.size,passes.forall(wordLeg(_).contains("lexical AS MATERIALIZED("))),(2,1,true),clue)
        // What the helper writes back, and so the one place where the legs of a walk and of an exact pass differ:
        // a walk has `lineages`, once, and its `reached` joins it; the exact pass has neither.
        assertEquals(passes.map(pass => (times(pass,lineages),times(pass,joinsLineages),times(pass,joinsAdmitted))),expected.filter(Set("Index","Sessions")).map(way => if(way=="Index") (1,1,0) else (0,0,1)),clue)
        if(expected.last=="Index") assertEquals(shown(result),shown(product),clue)
        else assertPage(shown(result),model(pieces(s,"a",none,q.query),q,SearchPolicy.hybridPieces),clue)
        assertEquals(result.hits.map(_.session.id).toSet,product.hits.map(_.session.id).toSet,clue)
        assertNothingHidden(result,hiddenSessions,hiddenRows,clue)
      }
    }},
    "specified: unit WF (the wide filter), N3 on the archive: under a filter that leaves 9,000 pieces, more than an exact bound of 5,000, the walk is sent after the count and the page is the page of the statement of before: hits, pieces, scores, order and total, in semantic and in hybrid mode, for texts that at most the word leg's bound of lists of the whole archive hold (three pieces, four, a phrase, every tenth piece), for a text that more lists hold and for one without an indexable part, with 64 MB and with 4 MB of working memory; nothing of a page is hidden, where 3,020 hidden rows lie nearest the query and hold every word" -> { (s,f) =>
      val (hiddenSessions,hiddenRows)=archiveHidden(s,f)
      val smaller=SemanticLegBudget.production.copy(exactScanChunks=5000)
      val ranking=LexicalRanking.production
      def lists(text: String): Int = count(s,"SELECT count(*) FROM ch_search_words w WHERE w.words @@ websearch_to_tsquery('english',?)",WordRule.websearch(text))
      // (the text, whether at most the bound's lists of the whole archive hold its words)
      val texts=List(("trio",true),("quad",true),("\"amber lantern\"",true),("tenth",true),("needle -half",false),("-needle",true))
      for((text,few) <- texts) assertEquals(lists(text)<=ranking.hybridPieces,few,s"`$text`: ${lists(text)} lists")
      for(memory <- List(roomy,tight)) door(s,memory) { d =>
        for(q <- asked("",SearchMode.Semantic,project("rare")) :: texts.map((text,_) => asked(text,SearchMode.Hybrid,project("rare")))) {
          val clue=s"$memory, ${q.mode} `${q.query}`"
          val index=d.search(ranking,smaller)
          val (result,sent)=d.sent(index.search("a",q,Some(east)))
          assertEquals(sequence(s,index,ranking,smaller,"a",q,None,sent),List("lock","count","Index"),clue)
          assertEquals(shown(result),before(s,"a",q),clue)
          assert(result.hits.nonEmpty && pieces(s,"a",q.filter,q.query).count(_.holds)<=ranking.hybridPieces,clue)
          assertNothingHidden(result,hiddenSessions,hiddenRows,clue)
        }
      }
    }
  )

  // ---- Both doors on one state (the specification's 10.4, OR.R1, OR.R37; OR.R17 for the web's door) ----

  private val beside=6
  private val doorSessions=14
  /** `near`: a session of the project `wide`, six pieces fewer than a window, nearest the query. `found`: fourteen
    * sessions of the project `main`, three pieces each, every piece at a distance of its own beyond `near`'s; the
    * pieces of the first two are the window's last six, every other piece is outside it. */
  private final case class Doors(near: UUID,found: List[UUID])
  /** The texts that both doors are asked: one word; three words; a quoted phrase; a word that the store stems. */
  private val doorTexts=List("copper","copper zinc alloy","\"copper pipe\"","kettles")
  /** Reader `a` alone. The words of [[doorTexts]] stand in pieces inside the window and outside it, in several
    * pieces of a session and in pieces of several sessions, a different number of times, so that the pieces'
    * ranks by the words differ; no title and no project holds one of them; every session is published under the
    * deployed embedding space. */
  private def doors(s: PostgresStore): Doors = {
    val (near,_)=publish(s,"a","nearest","wide",List.tabulate(window-beside)(index => s"plain nearest $index"),0.01,0.00005)
    val texts=List(
      List("a plain start","a copper pipe runs here","nothing more"),
      List("plain again","more of the plain","the plain third"),
      List("a copper zinc alloy is cast","a kettle on the stove","plain filling"),
      List("zinc and copper make an alloy","the kettles boil","copper copper"),
      List("a copper pipe beside a copper pipe","plain words","plain ends"),
      List("a pipe of copper","an alloy","some zinc"),
      List("kettle kettle kettle","a plain kettle","plain"),
      List("copper copper copper copper","plain metal","plain ore"),
      List("the copper zinc alloy and the copper zinc alloy","a zinc alloy","copper"),
      List("plain talk","a copper pipe","kettles and a kettle"),
      List("zinc","alloy","copper wire"),
      List("the alloy of zinc with copper","copper pipe copper pipe copper pipe","plain close"),
      List("a kettle","plain","copper copper copper"),
      List("plain only","copper zinc","an alloy kettle"))
    assertEquals(texts.size,doorSessions)
    val found=texts.zipWithIndex.map((pieces,session) => publish(s,"a",s"notes $session","main",pieces,0.2+0.03*session,0.007)._1)
    s.db.transaction { c => Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)); Sql.exec(c,"ANALYZE") }
    Doors(near,found)
  }
  /** A request of the web's Search for a typed text: by relevance, `rows` a page. */
  private def card(expression: String,rows: Int,cursor: Option[String]=None): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,cursor,rows,true)
  private def searched(index: ArchiveIndex,q: ArchiveQuery): ArchiveSearchResult = {
    val parsed=ArchiveExpression.parse(q.expression)
    index.sourceSearch("a",q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,east)),ReadBudget.unrestricted)
  }
  private def expression(text: String,mode: SearchMode): String = if(mode==SearchMode.Semantic) s"mode:semantic $text" else text
  /** A statement of the retrieval from its vector leg to the relation of the sessions: what both doors have of it. */
  private val lastRelation="sessions AS(SELECT DISTINCT ON(session_id) * FROM scored ORDER BY session_id,score DESC,session_id,ordinal,id)"
  private def legToSessions(sql: String): String = {
    val (from,to)=(sql.indexOf("ann AS MATERIALIZED("),sql.indexOf(lastRelation))
    assert(from>=0 && to>from,s"no statement of the retrieval: $sql")
    sql.substring(from,to+lastRelation.length)
  }
  /** The way of a statement of the retrieval that was sent without a scope: through a vector index, or through the
    * admitted sessions. */
  private def wayOf(sql: String): VectorWay = if(sql.contains(" FROM admitted c CROSS JOIN LATERAL(SELECT ")) VectorWay.Sessions else VectorWay.Index

  cases("both doors",walkable(doors))(
    "specified: OR.R1: for one text, in one mode and one way, both doors send one statement from the vector leg to the sessions: by meaning the same text; in hybrid mode the web's is the retrieval's statement of that text under the wider reach of the word leg, which the web's door names, and the agents' the one under the reach of before; without a filter and under one" -> { (s,f) => door(s) { d =>
      val module=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production)
      for(mode <- modes; (q,written) <- List(asked("copper",mode) -> expression("copper",mode),asked("copper",mode,project("main")) -> expression("project:main copper",mode))) {
        val clue=s"$mode `$written`"
        val (_,ofAgents)=d.sent(d.product.search("a",q,Some(east)))
        val (_,ofWeb)=d.sent(searched(d.archiveIndex,card(written,10)))
        val (agents,web)=(ofAgents.filter(_.contains("ann AS MATERIALIZED(")),ofWeb.filter(_.contains("ann AS MATERIALIZED(")))
        assert(agents.nonEmpty && web.map(wayOf)==agents.map(wayOf),s"$clue: the ways sent, ${web.map(wayOf)} and ${agents.map(wayOf)}")
        assertEquals(agents.map(wayOf).head,if(q.filter==none) VectorWay.Index else VectorWay.Sessions,clue)
        // Each door's own relation of the admitted sessions stands before the leg, and its own final select after the sessions.
        assert(web.zip(agents).forall((one,other) => one!=other),clue)
        val admission=s.search.admitted("a",q.filter,None)
        def built(reach: WordReach): List[String] = agents.map(statement => legToSessions(module.candidates(admission,typed(q).copy(reach=reach),stored(s),wayOf(statement)).sql))
        assertEquals(agents.map(legToSessions),built(WordReach.Embedded),s"$clue: the agents' door")
        if(mode==SearchMode.Semantic) assertEquals(web.map(legToSessions),agents.map(legToSessions),s"$clue: one text")
        else {
          assertEquals(web.map(legToSessions),built(WordReach.Every),s"$clue: the web's door, under the wider reach")
          assertNotEquals(built(WordReach.Every),built(WordReach.Embedded),s"$clue: the reach is of the statement's text")
        }
      }
    }},
    "specified: OR.R37, 10.4: for a text under the bound, without a field and without an operator, that no metadata value of a head holds and no waiting piece matches, one clause of the web's Search and the agents' search give the same sessions in the same order with the same score and the same best piece, and the same total: one word, three words, a quoted phrase and a stemmed word, by meaning and in hybrid mode" -> { (s,f) => door(s) { d =>
      def number(sql: String,args: Sql.Param*): Int = count(s,sql,args*)
      for(text <- doorTexts; mode <- modes) {
        val clue=s"$mode `$text`"
        val q=asked(text,mode); val first=card(expression(text,mode),1); val parsed=ArchiveExpression.parse(first.expression)
        val clause=ArchiveClauses.route(first,parsed) match { case ClauseRoute.Clauses(List(one)) => one; case other => fail(s"$clue: not one clause: $other") }
        assertEquals((clause.text,clause.excluded,clause.filter),(text.replace("\"",""),Set.empty[TextTerm],ArchiveExpression.True),clue)
        // What the comparison rests on, asserted of the fixture first: the two doors' word queries are one query;
        // no metadata value of a head satisfies it; every piece is of the deployed space; the text is under the bound.
        val words=OperandWords.query(TextTerm(clause.items)).getOrElse(fail(s"$clue: a text without a word"))
        val one=s.db.transaction(c => Sql.one(c,s"SELECT websearch_to_tsquery('english',?)::text,(${words.text})::text",(List[Sql.Param](WordRule.websearch(text))++words.args)*)(r => (r.getString(1),r.getString(2))).get)
        assertEquals(one._1,one._2,s"$clue: the agents' word query and the web's")
        assertEquals(number(s"SELECT count(*) FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision WHERE EXISTS(SELECT 1 FROM unnest(i.words) value(list) WHERE value.list @@ (${words.text}))",words.args*),0,s"$clue: a head's metadata value holds the text")
        assertEquals(number(s"SELECT count(*) FROM ch_search_chunks ch WHERE NOT ${IndexProfiles.compatibleSql("ch.profile")}",EmbeddingSpaceDescriptor.from(s.config.embedding).id),0,s"$clue: a waiting piece")
        val matching=number(s"SELECT count(*) FROM ch_search_words w WHERE w.words @@ (${words.text})",words.args*)
        assert(matching>=3 && matching<=SearchPolicy.hybridPieces,s"$clue: $matching pieces match")
        // The agents' search.
        val agents=d.product.search("a",q,Some(east))
        assertEquals(agents.hits.map(_.score).distinct.size,agents.hits.size,s"$clue: two sessions of one score")
        assert(agents.hits.size>=3 && agents.total==agents.hits.size,s"$clue: ${agents.hits.size} hits of ${agents.total}")
        if(mode==SearchMode.Hybrid) assert(agents.hits.map(_.session.id).exists(f.found.drop(2).contains),s"$clue: a session is found by its words, outside the window")
        // The web's chain of pages of one row, read to its end: each row, its first place, and of each but the last
        // the score its page's cursor carries.
        var cursor=Option.empty[String]; var rows=List.empty[(UUID,Option[ArchiveSourceMatch],Option[String])]; var more=true
        while(more) {
          assert(rows.size<=agents.hits.size,s"$clue: the web's chain is longer than the agents' page")
          val page=searched(d.archiveIndex,first.copy(cursor=cursor))
          assertEquals((page.page.rows.size,page.page.total),(1,agents.total.toLong),clue)
          cursor=page.page.nextCursor; more=cursor.nonEmpty
          val score=cursor.map(value => Wire.parse(new String(java.util.Base64.getUrlDecoder.decode(value),java.nio.charset.StandardCharsets.UTF_8)).hcursor.downField("last").downN(0).as[String].toOption.getOrElse(fail(s"$clue: a cursor without a score")))
          rows:+=((page.page.rows.head.head.id,page.evidence.head.matches.headOption,score))
        }
        assertEquals(rows.map(_._1),agents.hits.map(_.session.id),s"$clue: the sessions and their order")
        rows.zip(agents.hits).foreach { case ((session,place,score),hit) =>
          score.foreach(text => assertEquals(new java.math.BigDecimal(text).doubleValue,hit.score,s"$clue: the score of $session"))
          // The best piece: the web's first place is the piece's first span, or lies inside its one span.
          val piece=hit.chunks.head; val found=place.getOrElse(fail(s"$clue: $session has no place"))
          if(found.kind==ArchiveMatchKind.Semantic) assertEquals(Option(found.span),piece.spans.headOption,s"$clue: the piece of $session")
          else assert(piece.spans.size==1 && piece.spans.head.messageId==found.span.messageId && piece.spans.head.start<=found.span.start && found.span.end<=piece.spans.head.end,s"$clue: the place $found of $session in the piece ${piece.spans}")
        }
        assertEquals(rows.last._3,None,s"$clue: the last page has no next")
      }
    }},
    "specified: OR.R17, the web's door: every statement of a search by clauses runs in one snapshot: a publication that is committed after the count of a clause with a field and before its leg, of a piece nearer the query than every other and holding the word, changes nothing of the answer; the next search has it" -> { (s,f) =>
      var published=Set.empty[UUID]
      for(mode <- modes) {
        val q=card(expression("project:main copper",mode),10)
        val steady=searched(s.archiveIndex,q)
        assert(steady.page.rows.nonEmpty && steady.page.rows.forall(row => f.found.contains(row.head.id) || published(row.head.id)),s"$mode: sessions of the project")
        var late=Option.empty[UUID]
        // The piece that is published meanwhile is the nearest of all and holds the word more often than any other:
        // the first by both ranks, so the first row of the next search in either mode.
        val (held,nearer)=if(mode==SearchMode.Semantic) ("copper copper copper copper copper late",0.003) else ("copper copper copper copper copper copper late",0.002)
        // The count of the clause's field, told by its text as the retrieval builds it over the clause's admission.
        val clause=ArchiveClauses.route(q,ArchiveExpression.parse(q.expression)) match { case ClauseRoute.Clauses(List(one)) => one; case other => fail(s"$mode: not one clause: $other") }
        val count=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production).count(s.archiveIndex.admitted("a",clause.filter),stored(s)).sql
        val acting=new ActingOnce(_==count,() => late=Some(publish(s,"a",s"late $mode","main",List(held),nearer,0.0)._1))
        val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),acting)
        try {
          val result=searched(new PostgresArchiveIndex(db,new PostgresArchive(db,s.config),s.config),q)
          assertEquals((acting.acted.get()>=1,late.isDefined),(true,true),s"$mode: the count was sent, and the publication made after it")
          assertEquals(result,steady,s"$mode: the answer of the snapshot")
        } finally db.close()
        assertEquals(searched(s.archiveIndex,q).page.rows.headOption.map(_.head.id),late,s"$mode: the next search")
        published++=late
      }
    }
  )

  // ---- Who may be found, at the agents' door: two groups without a common pair (ruling 6 of unit D) ----

  test("ruling 6 of unit D (who may be found), the agents' door on the state of ArchiveClauseSearchContract's case of the two groups: a member of one group finds nothing of an owner who is a member of another group alone: reader a, in a group with owner b, finds b's session and no session of owner c, who is in a group with d and in none with a, where c's pieces lie nearer the query and one holds the word; without a filter and under one, by meaning and in hybrid mode; d finds both of c's") {
    PostgresAdapter.database(ClaimOrderFixtures.withUsers(Fixtures.config(),"d"),form) { s =>
      // `share` makes a group of the two: a and b are the members of one, c and d of another; no group holds a and c.
      s.share("b","a"); s.share("c","d")
      assertEquals(count(s,"SELECT count(*) FROM ch_members x JOIN ch_members y ON x.group_id=y.group_id WHERE x.user_id='a' AND y.user_id='c'"),0)
      assertEquals((count(s,"SELECT count(*) FROM ch_members WHERE user_id='a'"),count(s,"SELECT count(*) FROM ch_members WHERE user_id='c'")),(1,1),"each is a member of a group")
      val (shared,_)=publish(s,"b","lamp notes","main",List("a copper lamp"),0.3,0.0)
      val (pieced,_)=publish(s,"c","coin notes","main",List("a copper coin"),0.1,0.0)
      val (titled,_)=publish(s,"c","copper ledger","main",List("an iron gate"),0.2,0.0)
      val requests=for(mode <- modes; filter <- List(none,project("main"))) yield asked("copper",mode,filter)
      def found(reader: String): List[Either[(String,String),(Int,Set[UUID])]] = requests.map(q => outcome(s.search.search(reader,q,Some(east))).map(result => (result.total,result.hits.map(_.session.id).toSet)))
      // Reader a: b's session alone, as a hit and in the total, in each of the four requests.
      assertEquals(found("a"),requests.map(_ => Right((1,Set(shared)))))
      // The control, and the same rule from the other group: the member of c's group finds both of c's, and nothing of b's.
      assertEquals(found("d"),requests.map(_ => Right((2,Set(pieced,titled)))))
    }
  }

  /** After a change of the embedding space, made as the service makes it (a process of the next space, and each
    * session's job claimed under it): `embedded` is embedded again, its one piece holding `copper` twice; `ahead`
    * waits, its piece holds the word three times; `behind` waits, its piece holds it once. PostgreSQL ranks these
    * pieces' words by their number, so by the words `ahead` is the first of the three, `embedded` the second and
    * `behind` the third. No title holds the word. */
  private final case class Changed(store: PostgresStore,embedded: UUID,ahead: UUID,behind: UUID)
  private def changed(first: PostgresStore): Changed = {
    val (embedded,request)=publish(first,"a","bridge notes","main",List("copper copper bridge"),0.01,0.0)
    val (ahead,_)=publish(first,"a","kettle notes","main",List("copper copper copper kettle"),0.02,0.0)
    val (behind,_)=publish(first,"a","lamp notes","main",List("a copper lamp"),0.03,0.0)
    val s=first.under(EmbeddingSpaceCases.space(first.config,"space-2"))
    Iterator.continually(s.postgres.claim(Set(s.config.profile),ClaimScope.Owner("a"),300)).takeWhile(_.nonEmpty).flatten.foreach { taken =>
      if(taken.sessionId==embedded) assert(s.postgres.publish(taken,placed(embedded,request,0.01,0.0)))
      else s.postgres.fail(taken,"annotation-decision-unmatched",IndexingStage.Annotation)
    }
    assertEquals(s.search.embeddingProgress("a"),EmbeddingProgress(1,0,2))
    s.db.transaction { c => Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)); Sql.exec(c,"ANALYZE") }
    Changed(s,embedded,ahead,behind)
  }

  cases("the change of the space",changed)(
    "specified: OR.R37, where its condition does not hold (the owner's answer Q142; ruling 3 of unit W): a waiting piece matches the text's words, and the doors differ as decided: the agents' search finds the embedded session alone, the first by its words and by its vector; the web's Search finds the two waiting sessions besides, each by its words alone, and there the embedded piece is the second by its words, after the waiting piece that holds the word more often, so that its session's score is lower than at the agents' door; by meaning both doors find the embedded session alone" -> { (_,f) => val s=f.store; door(s) { d =>
      val k=SearchPolicy.reciprocalRankConstant
      def near(score: Double,expected: Double,clue: String): Unit = assert(math.abs(score-expected)<1e-12,s"$clue: $score, expected $expected")
      val agents=d.product.search("a",asked("copper",SearchMode.Hybrid),Some(east))
      assertEquals((agents.total,agents.hits.map(_.session.id)),(1,List(f.embedded)),"the agents' door")
      near(agents.hits.head.score,2.0/(k+1),"the agents' score of the embedded session")
      val whole=searched(d.archiveIndex,card("copper",10))
      assertEquals((whole.page.total,whole.page.rows.map(_.head.id)),(3L,List(f.embedded,f.ahead,f.behind)),"the web's door")
      // The web's scores, from the cursors of the chain of pages of one row: the embedded session's two parts, of the
      // second place by the words and the first by the vector; the waiting session's one part, of the first by the words.
      var cursor=Option.empty[String]; var scores=List.empty[(UUID,Double)]
      for(_ <- 0 until 2) {
        val page=searched(d.archiveIndex,card("copper",1,cursor)); cursor=page.page.nextCursor
        val score=cursor.flatMap(value => Wire.parse(new String(java.util.Base64.getUrlDecoder.decode(value),java.nio.charset.StandardCharsets.UTF_8)).hcursor.downField("last").downN(0).as[String].toOption).getOrElse(fail("a page without a cursor's score"))
        scores:+=(page.page.rows.head.head.id -> new java.math.BigDecimal(score).doubleValue)
      }
      assertEquals(scores.map(_._1),List(f.embedded,f.ahead))
      near(scores(0)._2,1.0/(k+2)+1.0/(k+1),"the web's score of the embedded session")
      near(scores(1)._2,1.0/(k+1),"the web's score of the waiting session that holds the word most often")
      val meant=d.product.search("a",asked("copper",SearchMode.Semantic),Some(east))
      val shownByMeaning=searched(d.archiveIndex,card("mode:semantic copper",10))
      assertEquals(((meant.total,meant.hits.map(_.session.id)),(shownByMeaning.page.total,shownByMeaning.page.rows.map(_.head.id))),((1,List(f.embedded)),(1L,List(f.embedded))),"by meaning")
    }}
  )
}
class OneRetrievalTest extends OneRetrievalCases(SpaceForm.Text)
class OneRetrievalPieceTest extends OneRetrievalCases(SpaceForm.Piece)

/** The digests of the texts of [[SearchBefore.statement]], taken where the product's builder still built them
  * (commit 5db9111d3, where OneRetrievalTest held the two equal), by the stored form of the configured space. Of
  * the form `piece`, "hybrid, a filter, the index" is the digest that SearchManyMatchesTest pinned at that commit
  * for the product's statement of the same arguments ("few, hybrid"). */
private[chronicle] object OneRetrievalPins {
  def before(form: SpaceForm): List[(String,String)] = form match {
    case SpaceForm.Piece => List(
      "semantic, the index" -> "18568630ac3b6d1505fe526a34671b27da23d8ed36e715ba3df50e1be928d172",
      "semantic, exactly" -> "06a6715d73cd0938eb8e6e8432aad01534070e9557f0e766e5f715c4d5be7c25",
      "semantic, the index, a scope" -> "2c2c0d072d03e33610bef3d979f79a5ac78e0b6381feae4cc96a4b7f943a6303",
      "semantic, exactly, a scope" -> "9e08e7918536ee81cd9627757583406be7a80991775d5f5d7d8d81899f48167a",
      "semantic, a filter, the index" -> "eb9a806e6eb0ebbdee86a156323f427acbfd436b8f92c58a66ae1417c99b5cd0",
      "semantic, a filter, exactly" -> "cacfa0e404f9daa353ea768877895140d786c9fc0fc00619f36d5248bca2723d",
      "semantic, a filter, the index, a scope" -> "1502ad1aa5843bd7e19c8eba333ca9e9b978211f2fe3a516f7f188133625d00b",
      "semantic, a filter, exactly, a scope" -> "77189f702743eebf629e827d58bafeb4c7e17afc42218ccc26ba54d039ec0dd0",
      "hybrid, the index" -> "71f9a6497fd070e641161e5f1955345bfde9c7fbd1edddd6aa1fe31a0ce51d63",
      "hybrid, exactly" -> "713fc5175dfc89df2fadbbee427a36dfb7fa614e085e376eeabe26c3b9699069",
      "hybrid, the index, a scope" -> "95703f549dbf97bf8e699e131786fabf7eb7e49d29d63a947d8aa25282530fb7",
      "hybrid, exactly, a scope" -> "c59baf3ab6a05f18fe88cc780a169bbd737a672d8628798f30ba66563a1372be",
      "hybrid, a filter, the index" -> "dfcf5ae5af7af49bf8dad9bdad3805e05a22d81723bb626f7f2f70d5580effae",
      "hybrid, a filter, exactly" -> "ed2c3f8fa8e97a011d504446a33dcb33f1e6236b4eeeeb19119e7666d137fbb1",
      "hybrid, a filter, the index, a scope" -> "c25cd37ef13c879c82097dc5f1b8a7d644768d264e8dc9393bf2d89793d735d2",
      "hybrid, a filter, exactly, a scope" -> "8432730a144d422df6a10886cc619a002e75fc1681979917ef5970dffd5a614e",
      "hybrid, no text, the index" -> "88268c3d4c374403fdda4e75ac5e81abbc725115ab970aa4fc81ead7db99da22",
      "hybrid, no text, exactly" -> "7da961d52ff81111967f8d28f5fbad37b49602847684f5e2d1a71a1b38dc2bdf",
      "hybrid, no text, the index, a scope" -> "547065c49facafce38c5e5a6531f578c92386088ae45fc3ccafc56a97e70ba7f",
      "hybrid, no text, exactly, a scope" -> "9ecdc2fc2bd8c9e4fe911e8cec7e487ed6feea58b9d8d6a9f599f2c23d6e8027")
    case SpaceForm.Text => List(
      "semantic, the index" -> "c0ec955583e3576d40263fd145a144418aea72d61c13429b7f22fb8865757c7f",
      "semantic, exactly" -> "2a4a135366074d34288b99e5a9455c3fc015f4acf079c7a361f98e057bfa70dc",
      "semantic, the index, a scope" -> "e027b0131d3d4bd547500ea1eb0ce09cc5ffedbd02692c441698712f6ffc1566",
      "semantic, exactly, a scope" -> "c5cc5abd3515ba5698b58e753978be159af932a5505906ac4e2a91a4d8a3e719",
      "semantic, a filter, the index" -> "fb24dc10793d12b5a80fec071d2bdf736f63fb762a09cdc5bedb942805ead39d",
      "semantic, a filter, exactly" -> "47ab5333cb9b434ba1aa42f14efa4499c17698cbdb853152a0c7f99dd254be4b",
      "semantic, a filter, the index, a scope" -> "75161e10828844aa656659c482a8e228a5dfc317132b195ef56e6f272a2580cf",
      "semantic, a filter, exactly, a scope" -> "995eff47c6877c9cecfc134351a6b8e10c6c5cdce9161ec3ea849216650262f2",
      "hybrid, the index" -> "0423693977c98b27e4acf118cc34483de30655bfa3907c2c3ed4321e49640c38",
      "hybrid, exactly" -> "121d3d760517e7a2bb45fddce7d87f78e08b09187b3376a2d2e4bc49567558dd",
      "hybrid, the index, a scope" -> "0f5d53335ce2f29c226a71219f6ea05111fb6aa5ebff17210e285443066c51d3",
      "hybrid, exactly, a scope" -> "d2a20ef1e3a34228b19aadd9677fa6fc68e001c2864a8554e236ff81ca583742",
      "hybrid, a filter, the index" -> "92d1437a549eb25bdd27f2aa81d8fa11b2bf1f2f78f431f61f783964554235ac",
      "hybrid, a filter, exactly" -> "6dee34e7fb8d2cea219058c8b921d4e57c08cb2d7e0822e9fd6d89fcc11f4663",
      "hybrid, a filter, the index, a scope" -> "30b5de57647c7f9dabbad010c7d79229c139b75fb9fc5b5d6299bcfb24a476a0",
      "hybrid, a filter, exactly, a scope" -> "1c553a3f5776e51e11509930bfea3a170be9c6bd1418445e92859da358a248d8",
      "hybrid, no text, the index" -> "d4118919faea4735678f51f68dd5f60c7dbc8e13e47e6b9a947a28a8f2297003",
      "hybrid, no text, exactly" -> "728b747a542891efbf935ab37b0299ce5d59c66337eacbc9c2f2f3c88c9413d1",
      "hybrid, no text, the index, a scope" -> "a42588b1fc978fa72bc9e5acc7e212194af0b49c0758646b58c932c3b0ad8ce9",
      "hybrid, no text, exactly, a scope" -> "15a90d2b9a831a3747932d7f3d50a154b92ca16377f9428002d960b0d1be5bb3")
  }
}
