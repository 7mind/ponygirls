package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.sql.ResultSet
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Try

/** The retrieval of the pieces of one text ([[PieceRetrieval]];
  * docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, section 4, OR.R2 to OR.R13), statement by statement,
  * on a store of each stored form. Nothing of the product calls the module yet: the cases build its statements and
  * run them as a door would.
  *
  * Two fixtures, each made once a suite, with its cases run on it one after another and reported one by one.
  *
  * ''The states'' ([[States]]), through the archive's ports: SemanticLegCorpusTest's second fixture with a hidden
  * session for each condition of an admission, each nearer the query than every piece the reader is admitted to,
  * and each holding the fixture's words.
  *
  * ''The archive'' ([[plant]]), by SQL: 31,800 pieces in 106 sessions. Its sizes are stated at [[groups]].
  *
  * What a case compares an answer with is never the retrieval's own text: the oracle ([[oracle]]) is
  * `PostgresSearch.legacyStatement`, which reaches a reader's pieces from the sessions through the published
  * generations' members and `ch_chunks`, and reads no search row, no list and no index of either.
  *
  * PostgreSQL only: the statements are this store's. */
abstract class PieceRetrievalCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=20.minutes
  private val east=List(1.0,0.0,0.0)
  private def at(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
  private val none=SearchFilter(None,None,None,None,Nil)
  private def project(name: String): SearchFilter = none.copy(project=Some(name))
  private val window=SearchPolicy.candidatesPerLeg
  private val roomy="64MB"
  private val tight="4MB"

  // ---- The module, as a door calls it ----

  private def stored(s: PostgresStore): StoredVector = PostgresAdapter.stored(s.db,s.config)
  private def retrieval(s: PostgresStore,ranking: LexicalRanking=LexicalRanking.production,budget: SemanticLegBudget=SemanticLegBudget.production): PieceRetrieval = new PieceRetrieval(s.config,budget,ranking)
  private def literal(ids: Iterable[UUID]): String = ids.map(_.toString).toList.sorted.mkString("{",",","}")
  private def admission(s: PostgresStore,reader: String,filter: SearchFilter=none,scope: Option[Iterable[UUID]]=None): Admission = s.search.admitted(reader,filter,scope.map(literal))
  private val semantic=PieceText(SearchMode.Semantic,east,None,Nil)
  /** The agents' word query of a typed text. */
  private def words(text: String): WordQuery = WordQuery("websearch_to_tsquery('english',?)",List(WordRule.websearch(text)))
  private def hybrid(text: String): PieceText = PieceText(SearchMode.Hybrid,east,Some(words(text)),Nil)
  /** The rows of `select`, read after the relations of `statement`, in a transaction of a read with the scan's
    * settings and `memory` of `work_mem`. */
  private def read[A](s: PostgresStore,statement: SearchStatement,select: String,memory: String=roomy)(row: ResultSet => A): List[A] = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    SemanticLeg.configure(c,SemanticLegBudget.production)
    Sql.rows(c,statement.sql+" "+select,statement.args*)(row)
  }
  private def uuid(r: ResultSet,column: Int): UUID = r.getObject(column,classOf[UUID])
  private def ids(s: PostgresStore,statement: SearchStatement,relation: String,memory: String=roomy): List[UUID] = read(s,statement,s"SELECT id FROM $relation",memory)(uuid(_,1))
  private final case class Near(id: UUID,session: UUID,distance: Double)
  /** The candidates in the order of their distance: the vector rank of the fusion. */
  private def scored(s: PostgresStore,statement: SearchStatement,memory: String=roomy): List[Near] =
    read(s,statement,"SELECT id,session_id,distance FROM scored ORDER BY vr",memory)(r => Near(uuid(r,1),uuid(r,2),r.getDouble(3)))
  private def counted(s: PostgresStore,statement: SearchStatement): Long = s.db.transaction(c => Sql.one(c,statement.sql,statement.args*)(_.getLong(1)).get)

  // ---- The oracle ----

  /** The pieces `reader` is admitted to under `filter`, nearest the query first and then in the order of the
    * tie-break, by the exact search of the adapter (`legacyStatement`): of the published generation of each session
    * the reader may read whose owner's indexing is on, of a compatible profile, with the distance of each. */
  private def oracle(s: PostgresStore,reader: String,filter: SearchFilter=none): List[Near] = {
    val legacy=s.search.legacyStatement(reader,SearchQuery("",SearchMode.Semantic,filter,1,0),Some(east),Some(stored(s)))
    read(s,legacy,"SELECT id,session_id,distance FROM scored ORDER BY distance,session_id,ordinal,id")(r => Near(uuid(r,1),uuid(r,2),r.getDouble(3)))
  }
  /** Of those pieces the ones whose words satisfy the typed `text`, best first as the word leg orders them: by the
    * cover density of the words that the passage gives (`ch_passage_words` of the chunk, no stored list), then by
    * the tie-break. */
  private def matching(s: PostgresStore,reader: String,filter: SearchFilter,text: String): List[UUID] = {
    val legacy=s.search.legacyStatement(reader,SearchQuery("",SearchMode.Semantic,filter,1,0),Some(east),Some(stored(s)))
    val asked=WordRule.websearch(text)
    read(s,legacy.copy(args=legacy.args++List[Sql.Param](asked,asked)),
      "SELECT id FROM corpus WHERE document @@ websearch_to_tsquery('english',?) ORDER BY ts_rank_cd(document,websearch_to_tsquery('english',?)) DESC,session_id,ordinal,id")(uuid(_,1))
  }

  // ---- Plans ----

  private def str(node: Json,field: String): String = node.hcursor.get[String](field).getOrElse("")
  private def num(node: Json,field: String): Long = node.hcursor.get[Double](field).toOption.fold(0L)(value => math.round(value))
  private def inputs(node: Json): List[Json] = node.hcursor.downField("Plans").values.toList.flatten
  private def below(node: Json): List[Json] = node :: inputs(node).flatMap(below)
  private def loops(node: Json): Long = num(node,"Actual Loops")
  /** The rows a scan read over its executions: returned, removed by its filter and removed by a recheck. */
  private def examined(node: Json): Long = (num(node,"Actual Rows")+num(node,"Rows Removed by Filter")+num(node,"Rows Removed by Index Recheck"))*loops(node)
  /** The executed plan of `statement` with `select` after its relations, as a read's transaction runs it: planned
    * with its values, or (`generic`) prepared and executed under `plan_cache_mode = force_generic_plan`; under
    * `memory` of `work_mem` and the scan's settings (ArchiveOneTermTest, TextVectorSearchTest.ranWith). */
  private def plan(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String): String = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    SemanticLeg.configure(c,SemanticLegBudget.production)
    val sql=statement.sql+" "+select
    if(!generic) Sql.one(c,"EXPLAIN (ANALYZE,FORMAT JSON) "+sql,statement.args*)(_.getString(1)).get else {
      val parts=sql.split("\\?",-1)
      assertEquals(parts.size-1,statement.args.size,"one bound value a parameter")
      def constant(value: Sql.Param): String = value match { case text: String => "'"+text.replace("'","''")+"'"; case id: UUID => s"'$id'"; case other => other.toString }
      Sql.exec(c,"PREPARE piece_retrieval_case AS "+parts.head+parts.tail.zipWithIndex.map((part,index) => s"$$${index+1}$part").mkString)
      try {
        Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
        Sql.one(c,s"EXPLAIN (ANALYZE,FORMAT JSON) EXECUTE piece_retrieval_case(${statement.args.map(constant).mkString(",")})")(_.getString(1)).get
      } finally Sql.exec(c,"DEALLOCATE piece_retrieval_case")
    }
  }
  private val everything="SELECT (SELECT count(*) FROM ann),(SELECT count(*) FROM sessions)"
  /** The nodes of the plan that stand in the plan of the relation `relation`. */
  private def of(placed: List[(String,Json)],relation: String): List[Json] = placed.collect { case (`relation`,node) => node }
  private val kinds=for(generic <- List(false,true); memory <- List(roomy,tight)) yield (generic,memory)
  /** What decides an admission and is of a session: no part of a statement that runs once a search row or once a
    * list row may read these (OR.R3; with the sources and the generations: NF.R4). */
  private val ofReader=Set("ch_users","ch_members","ponygirls_indexing_preferences","ch_revision_info")
  private val ofSession=ofReader++Set("ch_sources","ch_generations","ch_lineage_tags","ch_generation_tags")
  /** In `plan`, every scan of one of `relations` stands in the plan of `admitted`, which is one sub-plan, executed
    * once, and read by scans of it. */
  private def decidedOnce(plan: String,relations: Set[String],label: String): Unit = {
    val placed=RankedSearches.placed(plan)
    val outside=placed.collect { case (relation,node) if relations(str(node,"Relation Name")) && relation!="admitted" => (relation,str(node,"Relation Name")) }
    assertEquals(outside,Nil,s"$label: a scan of a relation of the reader or of a session outside admitted\n$plan")
    val roots=placed.map(_._2).filter(node => str(node,"Subplan Name")=="CTE admitted")
    assertEquals(roots.map(loops),List(1L),s"$label: admitted is one sub-plan, executed once\n$plan")
    assert(placed.exists((_,node) => str(node,"CTE Name")=="admitted"),s"$label: admitted is read\n$plan")
  }

  // ---- A fixture a suite, a case a check ----

  /** The cases of one fixture: each runs on the fixture's store when the first of them is run, in the order given,
    * and is reported under its own name. */
  private def cases[F](fixture: String,made: PostgresStore => F)(checks: (String,(PostgresStore,F) => Unit)*): Unit = {
    lazy val outcomes: Try[Map[String,Try[Unit]]] = Try {
      var results=Map.empty[String,Try[Unit]]
      PostgresAdapter.database(Fixtures.config(),form) { s =>
        val state=made(s)
        checks.foreach((name,check) => results+=name -> Try(check(s,state)))
      }
      results
    }
    checks.foreach((name,_) => test(name) { outcomes.get.getOrElse(name,fail(s"the fixture $fixture did not reach this case")).get })
  }

  // ---- The states ----

  private def snapshot(title: String,project: String,texts: List[String]): IngestRequest = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,None,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    base.copy(metadata=base.metadata.copy(title=title,project=Some(project),tags=Nil),messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  private def claim(s: PostgresStore,owner: String,session: UUID): Claim = {
    val taken=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(taken.sessionId,session)
    taken
  }
  /** One piece a message, the piece of message `i` at `theta+step*i` from the query. */
  private def pieces(session: UUID,request: IngestRequest,theta: Double,step: Double): List[IndexedChunk] =
    Fragments.split(request.messages).zipWithIndex.map((chunk,index) => IndexedChunk(chunk.copy(sessionId=session),at(theta+step*index,index*2.399)))
  /** A session of `count` messages, each holding the fixture's words, published as a root. */
  private def publish(s: PostgresStore,owner: String,title: String,project: String,count: Int,theta: Double,step: Double=0.001): (UUID,IngestRequest) = {
    val request=snapshot(title,project,List.tabulate(count)(index => s"needle thread $title $index"))
    val session=s.postgres.ingest(owner,request).sessionId
    assert(s.postgres.publish(claim(s,owner,session),pieces(session,request,theta,step)))
    (session,request)
  }
  private def count(s: PostgresStore,sql: String,args: Sql.Param*): Int = s.db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)
  private def published(s: PostgresStore,session: UUID): UUID = s.db.transaction(c => Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",session)(uuid(_,1)).get)
  private def searchRows(s: PostgresStore,generation: UUID): Int = count(s,"SELECT count(*) FROM ch_search_chunks WHERE generation=?",generation)
  /** The sessions of the states and the generations whose rows no reader is admitted to. Reader `a`; owner `b`
    * shares a group with `a`; owner `c` does not. Every piece and every hidden row holds "needle thread". */
  private final case class States(plain: UUID,rare: UUID,again: UUID,replaced: UUID,grown: UUID,root: UUID,rewritten: UUID,origin: UUID,shared: UUID,sharedRare: UUID,
    unpublished: UUID,unread: UUID,head: UUID,gone: UUID) {
    /** The sessions `a` is admitted to while `b`'s indexing is on and `b` is enabled. */
    val admitted: Set[UUID] = Set(plain,rare,again,grown,rewritten,shared,sharedRare)
    val own: Set[UUID] = Set(plain,rare,again,grown,rewritten)
  }
  /** SemanticLegCorpusTest's second fixture, with every hidden row nearer the query than the nearest admitted piece
    * (0.2 rad): held pieces (a root of 130 messages continued by an append: the first pieces stay the root's rows
    * inside a segment), superseded pieces (the origin's rows of a session whose append rewrote every piece, kept
    * from their retirement), a replaced generation that waits for its retirement, a first publication that stopped
    * among its search rows (a session without a published generation), a session of an owner the reader may not
    * read, a head without a publication, and a source that is a tombstone with its rows left. */
  private def states(s: PostgresStore): States = {
    import SearchWordsFixtures.{drain,messages,request,worker}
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
    assertEquals((searchRows(s,origin),searchRows(s,published(s,rewritten))),(130,200),"the superseded pieces wait for the retirement")
    val (plain,plainRequest)=publish(s,"a","plain","main",20,0.3)
    val (rare,_)=publish(s,"a","rare","rare",10,1.0)
    val (again,againRequest)=publish(s,"a","again","main",10,0.05)
    val replaced=published(s,again)
    val later=snapshot("again","main",List.tabulate(10)(index => s"needle thread again later $index")).copy(source=againRequest.source,expectedRevision=1)
    s.postgres.ingest("a",later)
    val taken=claim(s,"a",again)
    assert(s.postgres.publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,pieces(again,later,0.5,0.001)))))
    assertNotEquals(published(s,again),replaced)
    assertEquals(searchRows(s,replaced),10,"the replaced pieces wait for the retirement")
    val (shared,_)=publish(s,"b","shared","main",20,0.25)
    val (sharedRare,_)=publish(s,"b","shared rare","rare",10,0.9)
    s.share("b","a")
    val unpublished=s.postgres.ingest("b",request(messages(600,"needle thread unpublished"),None,0)).sessionId
    s.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_stop() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF (SELECT ordinal FROM ch_chunks ch WHERE ch.id=NEW.id)>=500 THEN RAISE EXCEPTION 'stopped'; END IF; RETURN NEW; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_stop BEFORE INSERT ON ch_search_chunks FOR EACH ROW EXECUTE FUNCTION ch_test_stop()")
    }
    try assert(steady.once.unsafeRunSync()) finally s.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_stop() CASCADE"))
    assertEquals(s.db.transaction(c => Sql.one(c,"SELECT (SELECT published IS NULL FROM ch_sources WHERE id=?),(SELECT count(*) FROM ch_search_chunks WHERE session_id=?)",unpublished,unpublished)(r => (r.getBoolean(1),r.getInt(2)))),
      Some((true,500)),"the rows of a session without a published generation")
    val (unread,_)=publish(s,"c","unread","main",40,0.002)
    val (gone,_)=publish(s,"a","gone","main",10,0.001,0.0001)
    s.db.transaction(c => Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",gone))
    s.postgres.ingest("a",snapshot("plain later","rare",List("needle thread later")).copy(source=plainRequest.source,expectedRevision=1))
    val head=s.postgres.ingest("a",snapshot("head","main",List("needle thread head"))).sessionId
    s.db.transaction(c => Sql.exec(c,"ANALYZE"))
    States(plain,rare,again,replaced,grown,root,rewritten,origin,shared,sharedRare,unpublished,unread,head,gone)
  }
  /** Today's relation of the reader's sessions, `corpus`, as the statement of many matches has it: its ids. */
  private def corpus(s: PostgresStore,reader: String,filter: SearchFilter,scope: Option[Iterable[UUID]]): (String,Set[UUID]) = {
    val many=s.search.statement(reader,SearchQuery("needle",SearchMode.Lexical,filter,1,0),None,None,LegPass.Index,scope.map(literal),Ranked.Many)
    val end=many.sql.indexOf(",matched AS MATERIALIZED(")
    assert(many.sql.startsWith("WITH corpus AS MATERIALIZED(") && end>0,many.sql)
    val relation=many.sql.substring("WITH ".length,end)
    (relation,read(s,SearchStatement(s"WITH $relation",many.args.take(relation.count(_=='?'))),"SELECT id FROM corpus")(uuid(_,1)).toSet)
  }
  /** The rows of the admitted relation of `admission`: a session's id with its published generation, once. */
  private def admittedRows(s: PostgresStore,admission: Admission): Map[UUID,UUID] = {
    val rows=read(s,SearchStatement("WITH "+admission.relation.sql,admission.relation.args),"SELECT id,published,lineage,lineage_version FROM admitted")(r => uuid(r,1) -> uuid(r,2))
    assertEquals(rows.map(_._1).distinct.size,rows.size,"one row a session")
    rows.toMap
  }
  /** How many search rows of `sessions` lie nearer the query than `distance`, and how many of their lists hold the
    * fixture's word. */
  private def hidden(s: PostgresStore,sessions: Iterable[UUID],distance: Double): (Int,Int) =
    (count(s,s"SELECT count(*) FROM ch_search_chunks sc WHERE sc.session_id=ANY(?::uuid[]) AND (${PostgresAdapter.vectorText(stored(s),"sc")})::vector <=> '[1,0,0]'::vector < $distance",literal(sessions)),
      count(s,"SELECT count(*) FROM ch_search_words w WHERE w.session_id=ANY(?::uuid[]) AND w.words @@ websearch_to_tsquery('english','needle')",literal(sessions)))


  cases("the states",states)(
    "specified: OR.R2: a session is a row of admitted, once, exactly when the reader may read it, its owner's indexing is on, it has a published generation, it passes the filter and it is in the scope; without a filter the relation joins no revision's row and holds the sessions of today's corpus, with a filter it is the corpus's text less the metadata" -> { (s,f) =>
      def sessions(reader: String,filter: SearchFilter=none,scope: Option[Iterable[UUID]]=None): Set[UUID] = {
        val label=s"$reader, $filter, $scope"
        val built=admission(s,reader,filter,scope)
        val rows=admittedRows(s,built)
        rows.foreach((session,generation) => assertEquals(generation,published(s,session),label))
        val (text,today)=corpus(s,reader,filter,scope)
        assertEquals(rows.keySet,today,s"$label: today's corpus")
        assertEquals((built.filtered,built.relation.sql.contains("ch_revision_info"),built.scope.map(_.ids)),(filter!=none,filter!=none,scope.map(literal)),label)
        if(filter!=none) assertEquals(built.relation.sql,text.replace("corpus AS MATERIALIZED(","admitted AS MATERIALIZED(").replace(",g.lineage_version,r.metadata FROM",",g.lineage_version FROM"),label)
        assert(built.relation.sql.startsWith("admitted AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version FROM ch_sources s JOIN ch_generations g ON g.id=s.published"),built.relation.sql)
        rows.keySet
      }
      assertEquals((sessions("a"),sessions("b"),sessions("c")),(f.admitted,f.admitted,Set(f.unread)))
      // The filter is of the published revision: the head of `plain` is of another project than its publication.
      assertEquals((sessions("a",project("main")),sessions("a",project("rare")),sessions("a",none.copy(tags=List("wordtag")))),(Set(f.plain,f.again,f.shared),Set(f.rare,f.sharedRare),Set(f.grown,f.rewritten)))
      assertEquals(sessions("a",none.copy(project=Some("main"),gitBranch=Some("no such branch"))),Set.empty[UUID])
      // The scope: of the sessions it names, those that are admitted.
      val named=List(f.plain,f.shared,f.unread,f.unpublished,f.head,f.gone)
      assertEquals((sessions("a",none,Some(named)),sessions("a",project("rare"),Some(List(f.plain,f.rare))),sessions("c",none,Some(named))),(Set(f.plain,f.shared),Set(f.rare),Set(f.unread)))
      // The owner's indexing off; the owner disabled; the reader disabled.
      s.chooseIndexing("b",false)
      try assertEquals((sessions("a"),sessions("b"),sessions("a",project("rare"))),(f.own,f.own,Set(f.rare))) finally s.chooseIndexing("b",true)
      s.disable("b")
      try assertEquals((sessions("a"),sessions("b")),(f.own,Set.empty[UUID])) finally s.enable("b")
      s.disable("a")
      try assertEquals((sessions("a"),sessions("b")),(Set.empty[UUID],Set(f.shared,f.sharedRare))) finally s.enable("a")
      assertEquals(sessions("a"),f.admitted)
    }
  )
}
class PieceRetrievalTest extends PieceRetrievalCases(SpaceForm.Text)
class PieceRetrievalPieceTest extends PieceRetrievalCases(SpaceForm.Piece)
