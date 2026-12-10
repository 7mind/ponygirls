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
  /** The branch of every session of the fixtures (Fixtures.snapshot): a filter that admits every session the reader
    * is admitted to. */
  private val ofBranch=none.copy(gitBranch=Some("main"))
  private val window=SearchPolicy.candidatesPerLeg
  private val roomy="64MB"
  private val tight="4MB"

  // ---- The module, as a door calls it ----

  private def stored(s: PostgresStore): StoredVector = PostgresAdapter.stored(s.db,s.config)
  private def retrieval(s: PostgresStore,ranking: LexicalRanking=LexicalRanking.production,budget: SemanticLegBudget=SemanticLegBudget.production): PieceRetrieval = new PieceRetrieval(s.config,budget,ranking)
  /** A ranking whose bound of the word leg is `pieces`. */
  private def bounded(pieces: Int): LexicalRanking = LexicalRanking.production.copy(hybridPieces=pieces)
  private def literal(ids: Iterable[UUID]): String = ids.map(_.toString).toList.sorted.mkString("{",",","}")
  private def admission(s: PostgresStore,reader: String,filter: SearchFilter=none,scope: Option[Iterable[UUID]]=None): Admission = s.search.admitted(reader,filter,scope.map(literal))
  private val semantic=PieceText(SearchMode.Semantic,east,None,WordReach.Embedded,Nil)
  /** A text in hybrid mode without a word. */
  private val wordless=PieceText(SearchMode.Hybrid,east,None,WordReach.Embedded,Nil)
  /** The agents' word query of a typed text. */
  private def words(text: String): WordQuery = WordQuery("websearch_to_tsquery('english',?)",List(WordRule.websearch(text)))
  private def hybrid(text: String): PieceText = PieceText(SearchMode.Hybrid,east,Some(words(text)),WordReach.Embedded,Nil)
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
  /** The reads of a case, on a pool of the store's database that keeps the text of every statement sent on it. */
  private final class Reads(s: PostgresStore) extends AutoCloseable {
    private val recorded=new RecordedStatements(Some(s"-c work_mem=$roomy"))
    private val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
    private val form=stored(s)
    /** The rows of the vector leg among the candidates, nearest first: the final select of a read of this class. */
    private def leg(plan: SearchStatement): SearchStatement = SearchStatement(plan.sql+" SELECT c.id,c.session_id,c.distance FROM scored c WHERE c.id IN (SELECT a.id FROM ann a) ORDER BY c.vr",plan.args,plan.ann)
    /** What a read of `text` under `built` sends of statements that read search rows, each by its kind (the count,
      * or the way of its leg), and its answer: the rows of its vector leg, nearest first, or its refusal. */
    def sent(budget: SemanticLegBudget,built: Admission,text: PieceText): (List[String],Either[(String,String),List[Near]]) = {
      val module=retrieval(s,budget=budget)
      val ways=VectorWay.values.toList.filter(way => way!=VectorWay.Scope || built.scope.isDefined)
      val kinds=Map(module.count(built,form).sql -> "count")++ways.map(way => leg(module.candidates(built,text,form,way)).sql -> way.toString)
      recorded.taken()
      val answer=Try(IndexedRead.transaction(db) { c =>
        SemanticLeg.configure(c,budget)
        module.run(c,built,text,form)(leg)(r => Near(uuid(r,1),uuid(r,2),r.getDouble(3)))(_.size.toLong)
      }).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other }
      (recorded.taken().filter(_.contains("ch_search_chunks")).map(statement => kinds.getOrElse(statement,fail(s"a statement of no way:\n$statement"))),answer)
    }
    def close(): Unit = db.close()
  }
  private def reading[A](s: PostgresStore)(run: Reads => A): A = { val opened=new Reads(s); try run(opened) finally opened.close() }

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
  private def plan(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String): String = explained(s,statement,select,generic,memory,"ANALYZE,FORMAT JSON").mkString("\n")
  /** The lines of `EXPLAIN (options)` of `statement` with `select` after its relations, run as [[plan]] says. */
  private def explained(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String,options: String): List[String] = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    SemanticLeg.configure(c,SemanticLegBudget.production)
    val sql=statement.sql+" "+select
    if(!generic) Sql.rows(c,s"EXPLAIN ($options) "+sql,statement.args*)(_.getString(1)) else {
      val parts=sql.split("\\?",-1)
      assertEquals(parts.size-1,statement.args.size,"one bound value a parameter")
      def constant(value: Sql.Param): String = value match { case text: String => "'"+text.replace("'","''")+"'"; case id: UUID => s"'$id'"; case other => other.toString }
      Sql.exec(c,"PREPARE piece_retrieval_case AS "+parts.head+parts.tail.zipWithIndex.map((part,index) => s"$$${index+1}$part").mkString)
      try {
        Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
        Sql.rows(c,s"EXPLAIN ($options) EXECUTE piece_retrieval_case(${statement.args.map(constant).mkString(",")})")(_.getString(1))
      } finally Sql.exec(c,"DEALLOCATE piece_retrieval_case")
    }
  }
  /** The options of a plan that a case prints for a unit's record: what was executed, without costs and times. */
  private val asPrinted="ANALYZE,COSTS OFF,TIMING OFF,BUFFERS OFF,SUMMARY OFF"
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
  /** In the plan of a count, the scan of `ch_generations` outside `admitted`: the gate's read of the published
    * generation's row of an admitted session that it reads (unit MF, ruling 5), the one relation of a session
    * that a count reads outside `admitted`. It stands in the plan of `gate` alone, one scan, executed at most once
    * for each of the `sessions` admitted sessions. */
  private def gateGenerations(plan: String,sessions: Long,label: String): Json = {
    val outside=RankedSearches.placed(plan).collect { case (relation,node) if str(node,"Relation Name")=="ch_generations" && relation!="admitted" => (relation,node) }
    assertEquals(outside.map(_._1),List("gate"),s"$label: outside admitted the published generations are read by one scan, in the gate\n$plan")
    val scan=outside.head._2
    assert(loops(scan)<=sessions,s"$label: the gate read a published generation's row ${loops(scan)} times, of $sessions admitted sessions\n$plan")
    scan
  }

  // ---- A fixture a suite, a case a check ----

  /** `work`, with a failure of the store told by its class and its SQLSTATE: the store's failure names neither in
    * its message, and a log is to say what PostgreSQL refused or ended. */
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

  // ---- The states ----

  private def snapshot(title: String,project: String,texts: List[String]): IngestRequest = {
    val base=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map((text,index) => Message(s"m$index",None,"user",text,None,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    base.copy(metadata=base.metadata.copy(title=title,project=Some(project),tags=Nil),messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** The claim of the job of `session`: the owner's waiting jobs are claimed in their order until it comes (a
    * head that the fixture leaves waiting is claimed before it and stays unpublished). */
  private def claim(s: PostgresStore,owner: String,session: UUID): Claim =
    Iterator.continually(s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),300)).take(4).takeWhile(_.isDefined).flatten.find(_.sessionId==session).getOrElse(fail(s"no job of $session to claim"))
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
  /** SemanticLegCorpusTest's second fixture, with the rows of a session the reader may not read and of a tombstone
    * within 0.0006 rad of the query, nearer than every admitted piece, each holding the fixture's words: held pieces (a root of 130 messages continued by an append: the first pieces stay the root's rows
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
    val (unread,_)=publish(s,"c","unread","main",40,0.0002,0.00001)
    val (gone,_)=publish(s,"a","gone","main",10,0.00005,0.00001)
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

  // ---- The archive ----

  private val archive=new PieceArchive(form)
  import archive.*

  /** The ids of each of the relations `names` of `statement`, in one execution. */
  private def relations(s: PostgresStore,statement: SearchStatement,memory: String,names: String*): Map[String,List[UUID]] = {
    val rows=read(s,statement,names.map(name => s"SELECT '$name',id FROM $name").mkString(" UNION ALL "),memory)(r => r.getString(1) -> uuid(r,2))
    names.map(name => name -> rows.collect { case (`name`,id) => id }).toMap
  }
  /** Which form the word leg of `statement` reads under `memory`: whether the gate gives the word index form. */
  private def wordIndexForm(s: PostgresStore,statement: SearchStatement,memory: String): Boolean = read(s,statement,"SELECT by_words FROM form",memory)(_.getBoolean(1)).head
  private def vectorAccess(s: PostgresStore): (String,String) = stored(s) match {
    case StoredVector.Piece => ("ch_search_chunks",StoredVector.Piece.index(SearchPolicy.dimensions(s.config)))
    case text: StoredVector.Text => (text.vectors,text.index)
  }
  /** The nodes from `from` down to `to`, both included; none where `to` is not below `from`. */
  private def path(from: Json,to: Json): List[Json] = if(from==to) List(from) else inputs(from).map(path(_,to)).find(_.nonEmpty).fold(List.empty[Json])(from :: _)
  /** The one scan of the search rows in a plan of the count or of way Sessions, with how it reaches them: the kind
    * of the scan, its index and the index's condition. */
  private def sessionScan(executed: String,label: String): (Json,String,String,String) = RankedSearches.nodes(executed).filter(node => str(node,"Relation Name")=="ch_search_chunks") match {
    case List(scan) if str(scan,"Node Type")=="Bitmap Heap Scan" => val index=inputs(scan).head; (scan,"Bitmap Heap Scan",str(index,"Index Name"),str(index,"Index Cond"))
    case List(scan) => (scan,str(scan,"Node Type"),str(scan,"Index Name"),str(scan,"Index Cond"))
    case other => fail(s"$label: ${other.size} scans of the search rows\n$executed")
  }


  test("specified: 4.1 (round 1): the product's bound of the word leg is 10,000 admitted pieces, and the product's ranking has it") {
    assertEquals((SearchPolicy.hybridPieces,LexicalRanking.production.hybridPieces),(10000,10000))
  }

  /** The digest of a statement: of its text and of its arguments in their order. */
  private def digest(statement: SearchStatement): String =
    java.security.MessageDigest.getInstance("SHA-256").digest((statement.sql+"\u0000"+statement.args.map(_.toString).mkString("\u0001")).getBytes(java.nio.charset.StandardCharsets.UTF_8)).map(byte => f"${byte&0xff}%02x").mkString
  test("specified: unit W, W-4 (8): what the retrieval builds under today's reach of the word leg is what it built before the reach had a name: the text and the arguments of the count and of each way's statement, for each kind of admission and of text that this suite's cases build, pinned by their digests") {
    PostgresAdapter.database(Fixtures.config(),form) { s =>
      val vectors=stored(s)
      val scope=Some(List(new UUID(0,1),new UUID(0,2)))
      val admissions=List("no filter" -> admission(s,"a"),"a project" -> admission(s,"a",project("rare")),"a tag" -> admission(s,"c",none.copy(tags=List("wordtag"))),
        "a project and a branch" -> admission(s,"b",none.copy(project=Some("main"),gitBranch=Some("no such branch"))),"a scope" -> admission(s,"a",none,scope),"a scope and a filter" -> admission(s,"a",project("main"),scope))
      val texts=List("semantic" -> semantic,"hybrid, no word" -> wordless,"hybrid, a word" -> hybrid("half"),"hybrid, a negated word beside one" -> hybrid("needle -half"),"hybrid, a phrase" -> hybrid("\"amber lantern\""),
        "hybrid, no indexable part" -> hybrid("-needle"),"hybrid, two exclusions" -> PieceText(SearchMode.Hybrid,east,Some(words("half")),WordReach.Embedded,List(words("tenth"),words("the"))),
        "semantic, an exclusion" -> PieceText(SearchMode.Semantic,east,None,WordReach.Embedded,List(words("tenth"))))
      val modules=List("the product's" -> retrieval(s),"the bound 3" -> retrieval(s,bounded(3)),"the largest bound" -> retrieval(s,bounded(Int.MaxValue)),"an exact bound of 5000" -> retrieval(s,budget=SemanticLegBudget.production.copy(exactScanChunks=5000)))
      val built=for((ranking,module) <- modules; (admitted,built) <- admissions) yield {
        val ways=VectorWay.values.toList.filter(way => way!=VectorWay.Scope || built.scope.isDefined)
        val statements=module.count(built,vectors) :: (for((_,text) <- texts; way <- ways) yield module.candidates(built,text,vectors,way))
        s"$ranking, $admitted" -> digest(SearchStatement(statements.map(_.sql).mkString("\u0002"),statements.flatMap(_.args)))
      }
      assertEquals(built,PieceRetrievalPins.embedded(form))
    }
  }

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
    },
    "specified: OR.R2, the web's door (4.2): the relation of a clause of the web's Search has a row, once, for exactly the sessions the reader may read whose owner's indexing is on, that have a published generation and whose head passes the clause's fields; without a field it holds the sessions of the agents' relation and reads no revision's row; a field is of the head's revision, where the agents' filter is of the published one" -> { (s,f) =>
      def sessions(reader: String,typed: String): Set[UUID] = {
        val label=s"$reader, `$typed`"
        val query=ArchiveQuery(typed,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
        val clause=ArchiveClauses.route(query,ArchiveExpression.parse(typed)) match { case ClauseRoute.Clauses(List(one)) => one; case other => fail(s"$label: not one clause: $other") }
        val built=s.archiveIndex.admitted(reader,clause.filter)
        val rows=admittedRows(s,built)
        rows.foreach((session,generation) => assertEquals(generation,published(s,session),label))
        val fielded=clause.filter!=ArchiveExpression.True
        assertEquals((built.filtered,built.relation.sql.contains("ch_revision_info"),built.scope),(fielded,fielded,None),label)
        assert(built.relation.sql.startsWith("admitted AS MATERIALIZED(SELECT c.id,c.published,c.lineage,c.lineage_version FROM (SELECT s.id,s.owner,g.id AS published,g.lineage,g.lineage_version"),built.relation.sql)
        if(!fielded) assertEquals(rows,admittedRows(s,admission(s,reader)),s"$label: the agents' relation")
        rows.keySet
      }
      assertEquals((sessions("a","needle"),sessions("b","needle"),sessions("c","needle")),(f.admitted,f.admitted,Set(f.unread)))
      // A field is of the head: the head of `plain` is of the project `rare` and its publication of `main`, so the
      // agents' filter has it under `main` (the case above) and the web's field under `rare`.
      assertEquals((sessions("a","project:main needle"),sessions("a","project:rare needle"),sessions("a","tag:wordtag needle")),(Set(f.again,f.shared),Set(f.plain,f.rare,f.sharedRare),Set(f.grown,f.rewritten)))
      assertEquals((sessions("a","project:main branch:nosuchbranch needle"),sessions("c","project:rare needle")),(Set.empty[UUID],Set.empty[UUID]))
      // The owner's indexing off; the owner disabled; the reader disabled.
      s.chooseIndexing("b",false)
      try assertEquals((sessions("a","needle"),sessions("b","needle"),sessions("a","project:rare needle")),(f.own,f.own,Set(f.plain,f.rare))) finally s.chooseIndexing("b",true)
      s.disable("b")
      try assertEquals((sessions("a","needle"),sessions("b","needle")),(f.own,Set.empty[UUID])) finally s.enable("b")
      s.disable("a")
      try assertEquals((sessions("a","needle"),sessions("b","needle")),(Set.empty[UUID],Set(f.shared,f.sharedRare))) finally s.enable("a")
      assertEquals(sessions("a","needle"),f.admitted)
    },
    "specified: OR.R6, OR.R7 (authorization): in each way, in each mode and under each filter and scope the vector leg and the count have the reader's admitted pieces and no other, each at its distance, where every row of a session the reader may not read and of a tombstone holds the word and lies nearer the query than every admitted piece, and rows of a session without a published generation, of a replaced generation and superseded rows are stored beside them" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val nearest=oracle(s,"a").head.distance
      assert(nearest>1e-6,s"the nearest admitted piece is at $nearest")
      assertEquals((hidden(s,List(f.unread,f.gone),nearest),hidden(s,List(f.unpublished),2.0)._2,searchRows(s,f.replaced),searchRows(s,f.origin)),((50,50),1,10,130))
      def compared(label: String,reader: String,filter: SearchFilter,scope: Option[Iterable[UUID]],expected: Set[UUID]): Unit = {
        val built=admission(s,reader,filter,scope)
        val truth=oracle(s,reader,filter).filter(piece => scope.forall(_.toSet(piece.session)))
        assertEquals(truth.map(_.session).toSet,expected,label)
        assert(truth.size<window,s"$label: ${truth.size} pieces")
        val ways=if(scope.isDefined) List(VectorWay.Scope,VectorWay.Sessions,VectorWay.Index) else List(VectorWay.Sessions,VectorWay.Index)
        for(way <- ways; text <- List(semantic,wordless))
          assertEquals(scored(s,module.candidates(built,text,form,way)),truth,s"$label, $way, ${text.mode}")
        assertEquals(counted(s,module.count(built,form)),truth.size.toLong,label)
      }
      val everything=List(f.plain,f.rare,f.again,f.grown,f.rewritten,f.shared,f.sharedRare,f.unpublished,f.unread,f.head,f.gone)
      // Way Scope: the leg is today's, to the character, with its arguments in their order; the statement has no
      // admitted relation.
      for(filter <- List(none,none.copy(project=Some("main"),tags=List("wordtag"))); (text,mode) <- List(semantic -> SearchMode.Semantic,wordless -> SearchMode.Hybrid)) {
        def leg(statement: SearchStatement,after: Int): (String,List[Sql.Param]) = { val end=statement.sql.indexOf(",candidates AS("); assert(end>0,statement.sql); (statement.sql.substring(0,end),statement.args.dropRight(after)) }
        val today=SearchBefore.statement(s.postgres,s.config,"a",SearchQuery("",mode,filter,10,0),east,form,LegPass.Exact,Some(literal(everything)))
        val built=module.candidates(admission(s,"a",filter,Some(everything)),text,form,VectorWay.Scope)
        assertEquals(leg(built,1),leg(today,3),s"$filter, $mode")
        assert(leg(built,1)._1.startsWith("WITH ann AS MATERIALIZED(SELECT "),built.sql)
      }
      compared("a","a",none,None,f.admitted)
      compared("b","b",none,None,f.admitted)
      compared("c","c",none,None,Set(f.unread))
      compared("a, project main","a",project("main"),None,Set(f.plain,f.again,f.shared))
      compared("a, project rare","a",project("rare"),None,Set(f.rare,f.sharedRare))
      compared("a, a generated tag","a",none.copy(tags=List("wordtag")),None,Set(f.grown,f.rewritten))
      compared("a, a filter that admits nothing","a",project("no such project"),None,Set.empty)
      compared("a, a scope of every session","a",none,Some(everything),f.admitted)
      compared("a, a scope and a filter","a",project("main"),Some(List(f.plain,f.rare,f.unread,f.gone,f.unpublished)),Set(f.plain))
      compared("c, a scope of every session","c",none,Some(everything),Set(f.unread))
      s.chooseIndexing("b",false)
      try { compared("a, b's indexing off","a",none,None,f.own); compared("a, b's indexing off, a scope","a",none,Some(everything),f.own) } finally s.chooseIndexing("b",true)
    },
    "specified: OR.R8, OR.R9 (authorization): in each form the word leg reads the reader's admitted pieces that hold the words and no other, where rows of sessions the reader may not read, of a tombstone, of a session without a published generation, of a replaced generation and superseded rows hold them too; and no such row is a candidate" -> { (s,f) =>
      // Enough admitted pieces for a window, so that the word leg reads; and sessions of the other owner, so that
      // the reader is admitted to fewer than half of the published sessions and the form is the memory's choice.
      val (filler,_)=publish(s,"a","filler","wide",600,0.6,0.0005)
      val crowd=List.tabulate(12)(n => publish(s,"c",s"crowd $n","main",1,0.0007+0.00001*n)._1)
      s.db.transaction { c => Sql.exec(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex); Sql.exec(c,"ANALYZE") }
      val form=stored(s); val module=retrieval(s)
      val admitted=oracle(s,"a").map(_.id).toSet
      assert(admitted.size>=window && admitted.size<2*window,admitted.size.toString)
      val everything=f.admitted.toList++List(filler,f.unpublished,f.unread,f.head,f.gone)++crowd
      assertEquals(hidden(s,List(f.unread,f.gone,f.unpublished)++crowd,2.0)._2,40+10+1+12)
      for(text <- List("needle","thread grown","needle -later","\"needle thread\""); (label,built,way) <- List(("the index",admission(s,"a"),VectorWay.Index),("the sessions",admission(s,"a"),VectorWay.Sessions),("a scope",admission(s,"a",none,Some(everything)),VectorWay.Scope))) {
        val truth=matching(s,"a",none,text)
        assert(truth.nonEmpty,text)
        val statement=module.candidates(built,hybrid(text),form,way)
        for((memory,byWords) <- List((roomy,false),(tight,true))) {
          val rows=relations(s,statement,memory,"matched","lexical","scored")
          assertEquals((wordIndexForm(s,statement,memory),rows("matched").toSet,rows("lexical").toSet),(byWords,truth.toSet,truth.take(window).toSet),s"$text, $label, $memory")
          assert(rows("scored").toSet.subsetOf(admitted),s"$text, $label, $memory: a candidate that is no admitted piece")
        }
      }
    },
    "unit MF (the medium filter), ruling 3, each state that a server writes: the number that a publication recorded is the number of pieces that the count counts of its session, so the count's gate holds at that number and not at one less: for a root, for a root that replaced another whose rows wait for their retirement, for a session whose append kept its root's first pieces, for one whose append wrote every piece again, before its superseded rows are retired and after, and for all of the reader's sessions together" -> { (s,f) =>
      val form=stored(s)
      // The reader's pieces, by their session: of the fixture's sessions, and of the one that a case before this one
      // published.
      val pieces=oracle(s,"a").groupMapReduce(_.session)(_ => 1)(_+_)
      assert(f.admitted.subsetOf(pieces.keySet),s"the fixture: the reader's sessions ${pieces.keySet}")
      def row(built: Admission,gate: Int): (Long,Boolean) = countRow(s,retrieval(s,budget=SemanticLegBudget.production.copy(gatePieces=gate)).count(built,form))
      /** The gate at the number of the pieces that the count counts, and at one less, of each session and of all. */
      def held(label: String): Unit = {
        for((name,session) <- List("a root" -> f.plain,"a root of an owner who shares" -> f.shared,"a root that replaced another" -> f.again,"an append that kept its root's first pieces" -> f.grown,"an append that wrote every piece again" -> f.rewritten)) {
          val built=admission(s,"a",none,Some(List(session))); val counted=pieces(session)
          assertEquals((row(built,counted),row(built,counted-1)),((counted.toLong,true),(counted.toLong,false)),s"$label: $name")
        }
        val total=pieces.values.sum
        assertEquals((row(admission(s,"a"),total),row(admission(s,"a"),total-1)),((total.toLong,true),(total.toLong,false)),s"$label: the reader's sessions together")
      }
      assertEquals((searchRows(s,f.replaced),searchRows(s,f.origin)),(10,130),"the replaced and the superseded rows wait for their retirement")
      held("before the retirement")
      s.maintenance.retire.unsafeRunSync()
      assertEquals((searchRows(s,f.replaced),searchRows(s,f.origin)),(0,0),"the retirement took the replaced and the superseded rows")
      held("after the retirement")
    }
  )

  cases("the archive",plant)(
    "specified: OR.R3, OR.R6: in way Index the vector index is the ordered access path under the limit, the admission is one hashed sub-plan read once from admitted and no join, and nothing of the reader is read outside admitted; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s); val (relation,index)=vectorAccess(s)
      for(filter <- List(none,project("rare")); text <- List(semantic,wordless); (generic,memory) <- kinds) {
        val executed=plan(s,module.candidates(admission(s,"a",filter),text,form,VectorWay.Index),everything,generic,memory)
        val label=s"$filter, ${text.mode}, generic $generic, $memory"
        def described: String = s"$label\n$executed"
        decidedOnce(executed,ofReader,label)
        val leg=of(RankedSearches.placed(executed),"ann")
        val root=leg.find(node => str(node,"Subplan Name")=="CTE ann").getOrElse(fail(described))
        val scan=leg.filter(node => str(node,"Relation Name")==relation) match { case List(one) => one; case _ => fail(described) }
        assertEquals((str(scan,"Node Type"),str(scan,"Index Name"),str(scan,"Order By").contains("<=>")),("Index Scan",index,true),described)
        val down=path(root,scan)
        val limit=down.lastIndexWhere(node => str(node,"Node Type")=="Limit")
        assert(limit>=0 && !down.drop(limit).exists(node => str(node,"Node Type").contains("Sort")),s"the index scan under the limit, no sort between\n$described")
        assertEquals(num(down(limit),"Actual Rows"),window.toLong,described)
        assertEquals(leg.filter(node => str(node,"CTE Name")=="admitted").map(node => (str(node,"Parent Relationship"),loops(node))),List(("SubPlan",1L)),s"the membership: one sub-plan over admitted, read once\n$described")
        assert(leg.exists(node => str(node,"Filter").contains("hashed SubPlan")),s"the membership is hashed\n$described")
      }
    },
    "specified: OR.R7 ([NF] c3, c5, c6): the count and the leg of way Sessions name the search rows once, in a lateral that asks for a session's rows by its id through the sessions' index, once an admitted session, and read those rows alone; nothing of a session is read outside admitted; the count ends at its cap; in the form text a passing row's reference and vector are read by their keys and the count reads neither; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      for((filter,sessions,rows) <- List((project("narrow"),3L,900L),(project("rare"),30L,9000L)); (generic,memory) <- kinds) {
        val built=admission(s,"a",filter)
        val plans=List("the count" -> plan(s,module.count(built,form),"",generic,memory),"the leg" -> plan(s,module.candidates(built,semantic,form,VectorWay.Sessions),everything,generic,memory))
        for((name,executed) <- plans) {
          val label=s"$name, $filter, generic $generic, $memory"
          def described: String = s"$label\n$executed"
          // The count's gate reads the published generation's row of an admitted session that it reads (unit MF,
          // ruling 5): of the relations of a session that one alone, and in the gate's plan alone.
          if(name=="the count") { decidedOnce(executed,ofSession-"ch_generations",label); gateGenerations(executed,sessions,label) } else decidedOnce(executed,ofSession,label)
          val (scan,kind,index,condition)=sessionScan(executed,label)
          assert(Set("Index Scan","Bitmap Heap Scan")(kind) && index=="ch_search_session" && condition.contains("session_id = c.id"),s"$kind, $index, $condition\n$described")
          assertEquals((loops(scan),examined(scan)),(sessions,rows),described)
          form match {
            case text: StoredVector.Text =>
              val nodes=RankedSearches.nodes(executed)
              val (references,vectors)=(nodes.filter(node => str(node,"Relation Name")==text.pieces),nodes.filter(node => str(node,"Relation Name")==text.vectors))
              if(name=="the count") assertEquals((references,vectors),(Nil,Nil),described) else {
                assert(references.size==1 && references.forall(node => str(node,"Index Name")==s"${text.pieces}_pkey" && str(node,"Index Cond").startsWith("(chunk = ch") && loops(node)<=rows),s"a reference by its key\n$described")
                assert(vectors.size==1 && vectors.forall(node => str(node,"Index Name")==s"${text.vectors}_pkey" && str(node,"Index Cond").contains("text_key = ") && loops(node)<=rows),s"a vector by its key\n$described")
              }
            case StoredVector.Piece => ()
          }
        }
      }
      // The cap: 1,001 of rare's 9,000 pieces, reached before the last admitted session in any order of visit.
      val capped=retrieval(s,budget=SemanticLegBudget.production.copy(exactScanChunks=window)).count(admission(s,"a",project("rare")),form)
      assertEquals(counted(s,capped),window+1L)
      val (scan,_,_,_)=sessionScan(plan(s,capped,"",false,roomy),"the capped count")
      assert(loops(scan)<30 && examined(scan)<=window+1+300,s"${loops(scan)} sessions, ${examined(scan)} rows")
    },
    "specified: OR.R7 ([NF] c1, c9, c10), authorization: on the archive the count and each way's leg have the reader's admitted pieces alone, where 3,000 pieces of sessions the reader may not read and rows of a staged and of a retired generation, of a session without a published generation and of a tombstone lie nearer than every one of them; the exact ways give the nearest 1,000 in the order of distance, session, place and id, as today's exact statement does; a text of two owners is ranked once an owner at that owner's vector; a row of no profile of the space, and in the form piece a row of other dimensions, is in no count and no leg" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val truth=oracle(s,"a")
      assertEquals((truth.size,truth.map(_.session).toSet),(28800,f.admitted))
      assertEquals(count(s,s"SELECT count(*) FROM ch_search_chunks sc WHERE (${PostgresAdapter.vectorText(form,"sc")})::vector <=> '[1,0,0]'::vector < ${truth.head.distance}"),3000+extraKinds*extraRows,"the rows nearer than the nearest admitted piece")
      val cap=SemanticLeg.visibleCap(SemanticLegBudget.production).toLong
      def compared(label: String,filter: SearchFilter,scope: Option[Iterable[UUID]],expected: List[Near]): Unit = {
        val built=admission(s,"a",filter,scope)
        val exact=if(scope.isDefined) List(VectorWay.Scope,VectorWay.Sessions) else List(VectorWay.Sessions)
        exact.foreach(way => assertEquals(scored(s,module.candidates(built,semantic,form,way)),expected.take(window),s"$label, $way"))
        val walked=scored(s,module.candidates(built,semantic,form,VectorWay.Index))
        assertEquals((walked.size,walked.toSet.subsetOf(expected.toSet)),(math.min(window,expected.size),true),s"$label, the index")
        assertEquals(counted(s,module.count(built,form)),math.min(cap,expected.size.toLong),label)
        // Today's exact statement, beside it.
        if(scope.isEmpty) assertEquals(scored(s,SearchBefore.statement(s.postgres,s.config,"a",SearchQuery("",SearchMode.Semantic,filter,10,0),east,form,LegPass.Exact,None)),expected.take(window),s"$label, today's exact pass")
      }
      compared("no filter",none,None,truth)
      val rare=oracle(s,"a",project("rare"))
      compared("rare",project("rare"),None,rare)
      compared("narrow",project("narrow"),None,oracle(s,"a",project("narrow")))
      compared("a scope of rare and of every hidden session",none,Some(f.rare++f.hidden++f.extra++f.withExtra),truth.filter(piece => (f.rare++f.withExtra).contains(piece.session)))
      assertEquals(scored(s,module.candidates(admission(s,"c"),semantic,form,VectorWay.Sessions)),oracle(s,"c").take(window),"the other owner reads its own")
      // One text of two owners: the pieces of twin and of narrow, place by place.
      val (twin,narrow)=(scored(s,module.candidates(admission(s,"a",project("twin")),semantic,form,VectorWay.Sessions)),scored(s,module.candidates(admission(s,"a",project("narrow")),semantic,form,VectorWay.Sessions)))
      assertEquals((twin,narrow.size,twin.map(_.id).distinct.size),(oracle(s,"a",project("twin")),900,900))
      // The two groups lie 0.02 apart on the spiral; the stored forms round a distance by less than 0.001.
      assert(twin.map(_.distance).sum/900+0.01<narrow.map(_.distance).sum/900,"each owner's pieces at that owner's vectors")
      // A row of no profile of the space; in the form piece a row of other dimensions.
      val victims=oracle(s,"a",project("narrow")).take(2).map(_.id)
      val profile=s.config.profile
      s.db.transaction { c =>
        Sql.exec(c,"UPDATE ch_search_chunks SET profile='piece-plan-other-space' WHERE id=?",victims.head)
        Sql.exec(c,"UPDATE ch_search_words SET profile='piece-plan-other-space' WHERE id=?",victims.head)
        if(form==StoredVector.Piece) Sql.exec(c,"UPDATE ch_search_chunks SET embedding='[1,0,0,0]' WHERE id=?",victims(1))
      }
      try {
        val gone=if(form==StoredVector.Piece) victims.toSet else Set(victims.head)
        val built=admission(s,"a",project("narrow"))
        assertEquals(counted(s,module.count(built,form)),900L-gone.size)
        for(way <- List(VectorWay.Sessions,VectorWay.Index); text <- List(semantic,wordless)) {
          val found=ids(s,module.candidates(built,text,form,way),"scored").toSet
          assertEquals((found.size,found.intersect(gone)),(900-gone.size,Set.empty[UUID]),s"$way, ${text.mode}")
        }
      } finally s.db.transaction { c =>
        Sql.exec(c,"UPDATE ch_search_chunks SET profile=? WHERE id=?",profile,victims.head)
        Sql.exec(c,"UPDATE ch_search_words SET profile=? WHERE id=?",profile,victims.head)
        if(form==StoredVector.Piece) Sql.exec(c,"UPDATE ch_search_chunks SET embedding=(SELECT ch.embedding FROM ch_chunks ch WHERE ch.id=ch_search_chunks.id) WHERE id=?",victims(1))
      }
    },
    "specified: OR.R8: with the bound 3 a text that three admitted pieces match has them as its candidates beside the vector leg's rows, and one that four match has no candidate outside the vector leg's rows, in each form of the word leg; 3,000 matching pieces of sessions that are not admitted and the matching rows outside a published generation change neither" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s,bounded(3))
      assertEquals(count(s,"SELECT count(*) FROM ch_search_words WHERE session_id=ANY(?::uuid[]) AND words @@ websearch_to_tsquery('english','trio quad')",literal(f.hidden++f.extra++f.withExtra)),3000+extraKinds*extraRows)
      for((label,filter,memory,byWords) <- List(("no filter",none,roomy,true),("rare",project("rare"),roomy,false),("rare, 4 MB",project("rare"),tight,true)); way <- List(VectorWay.Index,VectorWay.Sessions)) {
        val built=admission(s,"a",filter)
        def leg(text: String): (Boolean,Set[UUID],Set[UUID],Int) = {
          val statement=module.candidates(built,hybrid(text),form,way)
          val rows=relations(s,statement,memory,"lexical","scored","ann","matched")
          assertEquals(rows("ann").size,window,s"$label, $way, $text")
          (wordIndexForm(s,statement,memory),rows("lexical").toSet,rows("scored").toSet--rows("ann").toSet,rows("matched").size)
        }
        val (trio,quad)=(matching(s,"a",filter,"trio").toSet,matching(s,"a",filter,"quad").toSet)
        assertEquals((trio.size,quad.size),(3,4),label)
        assertEquals(leg("trio"),(byWords,trio,trio,3),s"$label, $way: at the bound")
        assertEquals(leg("quad"),(byWords,Set.empty[UUID],Set.empty[UUID],4),s"$label, $way: above the bound")
      }
    },
    "specified: OR.R8 (round 1): with the largest bound a ranking admits, which no text passes, the word leg's candidates are its own: the best 1,000 of the admitted pieces whose list satisfies the query, in each form" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s,bounded(Int.MaxValue))
      for((label,filter,way,memory) <- List(("no filter",none,VectorWay.Index,roomy),("rare",project("rare"),VectorWay.Sessions,roomy),("rare, 4 MB",project("rare"),VectorWay.Sessions,tight))) {
        val truth=matching(s,"a",filter,"needle")
        val rows=relations(s,module.candidates(admission(s,"a",filter),hybrid("needle"),form,way),memory,"matched","lexical")
        assertEquals((rows("matched").size,rows("lexical").toSet),(truth.size,truth.take(window).toSet),label)
      }
      assert(matching(s,"a",none,"needle").size>LexicalRanking.production.hybridPieces,"more pieces match than the product's bound")
    },
    "specified: OR.R9, OR.R11: on one state the word index form and the read through both indexes give the same rows of matched and of lexical, for a word, a negated word beside one, a phrase and a text without an indexable part, under a filter and under a scope; a statement executes the word index form's branch alone where at least half of the published sessions are admitted, where the text has no indexable part or where work_mem is under 64 MB, with the lists read through the word index alone under a hashed membership and the limit, and reached never executed; the other branch alone otherwise, the two indexes intersected inside the fence, the join with admitted a full hash or merge join and the lists read by key; planned with values and generic" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val (all,rare,scoped)=(admission(s,"a"),admission(s,"a",project("rare")),admission(s,"a",none,Some(f.rare++f.hidden++f.extra)))
      for(text <- List("half","needle -half","\"amber lantern\"","-needle","trio")) {
        val truth=matching(s,"a",project("rare"),text)
        assert(truth.nonEmpty && truth.size<=LexicalRanking.production.hybridPieces,s"$text: ${truth.size}")
        val unindexable=text=="-needle"
        for((label,built,way) <- List(("a filter",rare,VectorWay.Sessions),("a filter, the index",rare,VectorWay.Index),("a scope",scoped,VectorWay.Scope)); (memory,byWords) <- List((roomy,unindexable),(tight,true))) {
          val statement=module.candidates(built,hybrid(text),form,way)
          val rows=relations(s,statement,memory,"matched","lexical")
          assertEquals((wordIndexForm(s,statement,memory),rows("matched").toSet,rows("lexical").toSet),(byWords,truth.toSet,truth.take(window).toSet),s"$text, $label, $memory")
        }
      }
      assertEquals(matching(s,"a",project("rare"),"\"amber lantern\"").size,2,"the phrase, and not its words apart")
      // At least half admitted: the word index form, whatever the memory.
      val tenth=matching(s,"a",none,"tenth")
      assertEquals(tenth.size,2880)
      val wide=module.candidates(all,hybrid("tenth"),form,VectorWay.Index)
      assertEquals((wordIndexForm(s,wide,roomy),relations(s,wide,roomy,"lexical")("lexical").toSet),(true,tenth.take(window).toSet))
      // The plans.
      for((label,built,way,memory,byWords) <- List(("no filter, 64 MB",all,VectorWay.Index,roomy,true),("rare, 64 MB",rare,VectorWay.Sessions,roomy,false),("rare, 4 MB",rare,VectorWay.Sessions,tight,true),("a scope, 64 MB",scoped,VectorWay.Scope,roomy,false)); generic <- List(false,true)) {
        val executed=plan(s,module.candidates(built,hybrid("half"),form,way),everything,generic,memory)
        def described: String = s"$label, generic $generic\n$executed"
        if(way!=VectorWay.Scope) decidedOnce(executed,ofReader,label)
        val placed=RankedSearches.placed(executed)
        val (matched,reached)=(of(placed,"matched"),of(placed,"reached"))
        assertEquals(matched.find(node => str(node,"Subplan Name")=="CTE matched").map(str(_,"Node Type")),Some("Limit"),described)
        val root=reached.find(node => str(node,"Subplan Name")=="CTE reached").getOrElse(fail(described))
        def listIndexes(nodes: List[Json],ran: Boolean): Set[String] = nodes.filter(node => str(node,"Index Name").startsWith("ch_search_words") && (loops(node)>0)==ran).map(str(_,"Index Name")).toSet
        if(byWords) {
          assertEquals((listIndexes(matched,true),listIndexes(matched,false),loops(root)),(Set(Database.wordIndex),Set("ch_search_words_pkey"),0L),described)
          assert(matched.exists(node => str(node,"Filter").contains("hashed SubPlan") && loops(node)>0),s"the membership is hashed\n$described")
        } else {
          assertEquals((listIndexes(matched,true),listIndexes(matched,false),loops(root)),(Set("ch_search_words_pkey"),Set(Database.wordIndex),1L),described)
          val both=reached.find(node => str(node,"Node Type")=="BitmapAnd").getOrElse(fail(described))
          assertEquals(inputs(both).map(str(_,"Index Name")).toSet,Set(Database.wordIndex,Database.placeIndex),described)
          assertEquals(listIndexes(reached,true),Set(Database.wordIndex,Database.placeIndex),described)
          val joins=reached.filter(node => str(node,"Node Type").contains("Join") || str(node,"Node Type")=="Nested Loop").map(node => (str(node,"Node Type"),str(node,"Join Type")))
          assert(joins==List(("Hash Join","Full")) || joins==List(("Merge Join","Full")),s"$joins\n$described")
          // The lists by their keys: the inner side of a loop over the rows of reached, once a row; 4,500 lists of
          // rare's sessions hold the word.
          val loop=matched.find(node => str(node,"Node Type")=="Nested Loop" && inputs(node).exists(input => str(input,"CTE Name")=="reached")).getOrElse(fail(s"no loop over reached\n$described"))
          val outer=inputs(loop).find(input => str(input,"CTE Name")=="reached").get
          assertEquals((str(outer,"Parent Relationship"),RankedSearches.returned(outer),RankedSearches.returned(root)),("Outer",4500L,4500L),described)
          assertEquals(inputs(loop).filter(_!=outer).map(node => (str(node,"Parent Relationship"),str(node,"Node Type"),str(node,"Index Name"),str(node,"Index Cond").matches("\\(id = r(_[0-9]+)?\\.id\\)"),loops(node))),
            List(("Inner","Index Scan","ch_search_words_pkey",true,4500L)),described)
        }
      }
    },
    "specified: OR.R9 (round 1): for a text without an indexable part the word index form reads the word index with the query as its condition: the index answers with the lists of the whole archive that satisfy the query, the reader's or not, and those are tested; planned with values and generic" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val lists=count(s,"SELECT count(*) FROM ch_search_words WHERE words @@ websearch_to_tsquery('english',?)",WordRule.websearch("-needle")).toLong
      assertEquals((lists,matching(s,"a",project("rare"),"-needle").size),(12L,2))
      for(generic <- List(false,true)) {
        val executed=plan(s,module.candidates(admission(s,"a",project("rare")),hybrid("-needle"),form,VectorWay.Sessions),everything,generic,roomy)
        val matched=of(RankedSearches.placed(executed),"matched")
        val read=matched.filter(node => str(node,"Index Name").startsWith("ch_search_words") && loops(node)>0)
        assertEquals(read.map(node => (str(node,"Node Type"),str(node,"Index Name"),str(node,"Index Cond").contains("words @@"),RankedSearches.returned(node))),List(("Bitmap Index Scan",Database.wordIndex,true,lists)),s"generic $generic\n$executed")
        assertEquals(matched.filter(node => str(node,"Relation Name")=="ch_search_words" && loops(node)>0).map(str(_,"Node Type")),List("Bitmap Heap Scan"),s"generic $generic\n$executed")
      }
    },
    "specified: OR.R10: in an execution whose vector leg has fewer than 1,000 rows no branch of matched and nothing of reached is executed, and every candidate whose list satisfies the query has its credit; planned with values and generic" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val statement=module.candidates(admission(s,"a",project("narrow")),hybrid("half"),form,VectorWay.Sessions)
      for(generic <- List(false,true); memory <- List(roomy,tight)) {
        val executed=plan(s,statement,everything,generic,memory)
        val placed=RankedSearches.placed(executed)
        val read=(of(placed,"matched")++of(placed,"reached")).filter(node => str(node,"Relation Name").nonEmpty || Set("reached","admitted")(str(node,"CTE Name")))
        assert(read.nonEmpty && read.forall(loops(_)==0),s"generic $generic, $memory\n$executed")
      }
      val truth=oracle(s,"a",project("narrow"))
      val holding=matching(s,"a",project("narrow"),"half").toSet
      val rows=read(s,statement,"SELECT id,lex>0 FROM scored")(r => uuid(r,1) -> r.getBoolean(2))
      assertEquals((rows.map(_._1).toSet,rows.collect { case (id,true) => id }.toSet,relations(s,statement,roomy,"lexical")("lexical")),(truth.map(_.id).toSet,holding,Nil))
      assertEquals(holding.size,450)
    },
    "specified: OR.R12, OR.R13: every candidate whose list satisfies the word query has its credit and no other has, at the bound and above it, in each way; a candidate whose list satisfies an excluded query is no candidate and the ranks of the others are numbered without it, in both modes; an excluded query of stop words alone excludes nothing; a statement in semantic mode reads lists only where it excludes" -> { (s,f) =>
      val form=stored(s)
      val built=admission(s,"a",project("rare"))
      final case class Scored(id: UUID,credited: Boolean,lexical: Long,vector: Long,score: Double,distance: Double)
      def rows(statement: SearchStatement): List[Scored] = read(s,statement,"SELECT id,lex>0,lr,vr,score,distance FROM scored")(r => Scored(uuid(r,1),r.getBoolean(2),r.getLong(3),r.getLong(4),r.getDouble(5),r.getDouble(6)))
      def numbered(found: List[Scored],label: String): Unit = assertEquals((found.map(_.lexical).sorted,found.map(_.vector).sorted),((1L to found.size).toList,(1L to found.size).toList),s"$label: the ranks have no gap")
      val admitted=oracle(s,"a",project("rare")).map(_.id).toSet
      val (half,tenth)=(matching(s,"a",project("rare"),"half").toSet,matching(s,"a",project("rare"),"tenth").toSet)
      assertEquals((half.size,tenth.size),(4500,900))
      // The credit: 4,500 admitted pieces hold the word, which is above the bound 3 and under the product's.
      for(module <- List(retrieval(s,bounded(3)),retrieval(s)); way <- List(VectorWay.Index,VectorWay.Sessions,VectorWay.Scope)) {
        val found=rows(module.candidates(if(way==VectorWay.Scope) admission(s,"a",none,Some(f.rare++f.hidden)) else built,hybrid("half"),form,way))
        val label=s"$way, ${found.size} candidates"
        assert(found.size>=window && found.map(_.id).toSet.subsetOf(admitted),label)
        assertEquals(found.filter(_.credited).map(_.id).toSet,found.map(_.id).toSet.intersect(half),label)
        assert(found.exists(_.credited) && found.exists(!_.credited),label)
        assert(found.forall(row => math.abs(row.score-((if(row.credited) 1.0/(60+row.lexical) else 0.0)+1.0/(60+row.vector)))<1e-12),label)
        numbered(found,label)
      }
      // The exclusion, in hybrid mode: the candidates of both legs less those whose list holds the excluded word.
      val module=retrieval(s)
      val plain=rows(module.candidates(built,hybrid("half"),form,VectorWay.Sessions))
      assert(plain.map(_.id).toSet.intersect(tenth).nonEmpty)
      val excluding=module.candidates(built,PieceText(SearchMode.Hybrid,east,Some(words("half")),WordReach.Embedded,List(words("tenth"),words("the"))),form,VectorWay.Sessions)
      val kept=rows(excluding)
      assertEquals(kept.map(_.id).toSet,plain.map(_.id).toSet--tenth,"hybrid")
      numbered(kept,"hybrid")
      assertEquals(read(s,excluding,"SELECT count(*) FROM excluded")(_.getLong(1)),List(1L),"a query of stop words alone is no row of excluded")
      assertEquals(rows(module.candidates(built,PieceText(SearchMode.Hybrid,east,Some(words("half")),WordReach.Embedded,List(words("the"))),form,VectorWay.Sessions)),plain,"stop words alone exclude nothing")
      // In semantic mode: the vector leg's rows less those; no further candidate in the place of a dropped one.
      for(way <- List(VectorWay.Index,VectorWay.Sessions)) {
        val bare=module.candidates(built,semantic,form,way)
        val dropping=module.candidates(built,PieceText(SearchMode.Semantic,east,None,WordReach.Embedded,List(words("tenth"))),form,way)
        assertEquals((bare.sql.contains("ch_search_words"),dropping.sql.contains("ch_search_words")),(false,true),way.toString)
        val (whole,left)=(rows(bare),rows(dropping))
        assertEquals(left.map(_.id).toSet,whole.map(_.id).toSet--tenth,way.toString)
        assert(left.size<whole.size && left.forall(row => !row.credited && math.abs(row.score-(1.0-row.distance))<1e-12),way.toString)
        numbered(left,s"semantic, $way")
      }
    },
    "specified: OR.R4, OR.R5: a read sends, under a scope, the scope's ranking alone and no count; under a filter the count first, then for at most the exact bound of pieces the statement of way Sessions and no walk of a vector index, and for more the statement of way Index, once more under the second pass's budget where it came back short; without either what SemanticLeg.complete sends; a counted leg with fewer rows than min(1,000, its count) fails the read unavailable, hybrid included" -> { (s,f) =>
      val form=stored(s)
      val recorded=new RecordedStatements(Some(s"-c work_mem=$roomy"))
      val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
      try {
        val page=SearchQuery("",SearchMode.Semantic,none,10,0)
        val incomplete=Left(("unavailable",SemanticLeg.incompleteDetail))
        /** What a read of `text` under `built` sends of statements that read search rows, each by its kind (the
          * count, or the way of its leg), and its answer: the leg's rows, or the refusal. */
        def sent(budget: SemanticLegBudget,built: Admission,text: PieceText): (List[String],Either[(String,String),Long]) = {
          val module=retrieval(s,budget=budget)
          val ways=VectorWay.values.toList.filter(way => way!=VectorWay.Scope || built.scope.isDefined)
          val kinds=Map(module.count(built,form).sql -> "count")++ways.map(way => s.search.pageStatement(module.candidates(built,text,form,way),page).sql -> way.toString)
          recorded.taken()
          val answer=Try(IndexedRead.transaction(db) { c =>
            SemanticLeg.configure(c,budget)
            module.run(c,built,text,form)(s.search.pageStatement(_,page))(_.getLong("ann_rows"))(_.head)
          }).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other }.map(_.head)
          (recorded.taken().filter(_.contains("ch_search_chunks")).map(statement => kinds.getOrElse(statement,fail(s"a statement of no way:\n$statement"))),answer)
        }
        val product=SemanticLegBudget.production
        val (all,narrow,rare,scoped)=(admission(s,"a"),admission(s,"a",project("narrow")),admission(s,"a",project("rare")),admission(s,"a",project("rare"),Some(f.rare++f.hidden)))
        val full=Right(window.toLong)
        // A scope, with or without a filter.
        assertEquals(sent(product,scoped,semantic),(List("Scope"),full))
        assertEquals(sent(product,scoped,hybrid("half")),(List("Scope"),full))
        // A filter that leaves at most the exact bound: 900 pieces, and 9,000.
        assertEquals(sent(product,narrow,semantic),(List("count","Sessions"),Right(900L)))
        assertEquals(sent(product,rare,hybrid("half")),(List("count","Sessions"),full))
        // A filter that leaves more than the exact bound, here 5,000.
        assertEquals(sent(product.copy(exactScanChunks=5000),rare,semantic),(List("count","Index"),full))
        // The same where the first walk ends after one batch, every row of which is of a session that is not
        // admitted (SemanticLegBudgetTest's device): once more under the second pass's budget, and refused where
        // that one ends as early.
        val starved=SemanticLegBudget(1,5000,1000000,64,5000,SemanticLegBudget.gatePieces,5000,5000)
        val exhausted=starved.copy(secondScanTuples=1)
        assertEquals(sent(starved,rare,semantic),(List("count","Index","Index"),full))
        assertEquals(sent(exhausted,rare,semantic),(List("count","Index","Index"),incomplete))
        assertEquals(sent(exhausted,rare,hybrid("half")),(List("count","Index","Index"),incomplete))
        // Neither: the walk; where it is short the count, and then the admitted sessions' pieces exactly or the
        // second pass.
        assertEquals(sent(product,all,semantic),(List("Index"),full))
        assertEquals(sent(product,all,hybrid("half")),(List("Index"),full))
        assertEquals(sent(starved,all,semantic),(List("Index","count","Index"),full))
        assertEquals(sent(starved.copy(exactScanChunks=30000),all,semantic),(List("Index","count","Sessions"),full))
        assertEquals(sent(exhausted,all,hybrid("half")),(List("Index","count","Index"),incomplete))
        // The chooser's edge: a counted set of exactly the exact bound is ranked exactly, one piece more is walked.
        assertEquals(sent(product.copy(exactScanChunks=9000),rare,semantic),(List("count","Sessions"),full))
        assertEquals(sent(product.copy(exactScanChunks=8999),rare,semantic),(List("count","Index"),full))
        // In the form text a counted piece that lost its reference: the count has it, the leg has it not.
        form match {
          case text: StoredVector.Text =>
            val victim=oracle(s,"a",project("narrow")).head.id
            val (owner,key)=s.db.transaction(c => Sql.one(c,s"DELETE FROM ${text.pieces} WHERE chunk=? RETURNING owner,encode(text_key,'hex')",victim)(r => (r.getString(1),r.getString(2))).get)
            try {
              assertEquals(sent(product,narrow,semantic),(List("count","Sessions"),incomplete))
              assertEquals(sent(product,narrow,hybrid("half")),(List("count","Sessions"),incomplete))
            } finally s.db.transaction(c => Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) VALUES(?,?,decode(?,'hex'))",victim,owner,key))
            assertEquals(sent(product,narrow,semantic),(List("count","Sessions"),Right(900L)))
          case StoredVector.Piece => ()
        }
      } finally db.close()
    },
    "unit MF (the medium filter), A1, the bound: under a filter that leaves more than 20,000 pieces and at most the product's exact bound, here the 28,800 pieces of the reader's 96 sessions by their branch, a read sends the count and then the statement of way Sessions, and no walk of a vector index, by meaning and in hybrid mode; its leg is the 1,000 nearest admitted pieces in the order of distance, session, place and id" -> { (s,f) => reading(s) { reads =>
      val every=oracle(s,"a",ofBranch)
      assertEquals((every.size,every.map(_.session).toSet,every),(28800,f.admitted,oracle(s,"a")),"the fixture: every admitted session is of the branch")
      for(text <- List(semantic,hybrid("half")))
        assertEquals(reads.sent(SemanticLegBudget.production,admission(s,"a",ofBranch),text),(List("count","Sessions"),Right(every.take(window))),text.mode.toString)
    }},
    "unit MF (the medium filter), A3, the cap follows the bound: under the same filter and an exact bound of 25,000 pieces a read sends the count and the walk: the count is taken past the bound that it is read against, and a count that stopped is no set within the bound" -> { (s,f) => reading(s) { reads =>
      val (kinds,answer)=reads.sent(SemanticLegBudget.production.copy(exactScanChunks=25000),admission(s,"a",ofBranch),semantic)
      assertEquals((kinds,answer.map(_.size)),(List("count","Index"),Right(window)))
    }},
    "unit MF (the medium filter), A2, the completion: a leg that is still short after its second pass is counted once more and then ranked exactly, where it was refused: under a filter the count, the walk, the walk under the second pass's budget, the count and the statement of way Sessions, and without a filter the walk before the first count; by meaning and in hybrid mode; the leg is the 1,000 nearest admitted pieces, those at one distance across the window's end in the order of session, place and id" -> { (s,f) => reading(s) { reads =>
      // Both walks end after one batch, every row of which is of a session that is not admitted (the device of
      // "OR.R4, OR.R5" above); the exact bound is below the 9,000 pieces of `rare`.
      val starved=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=5000)
      val (rare,all)=(oracle(s,"a",project("rare")),oracle(s,"a"))
      assertEquals((rare.size,rare(window-1).distance==rare(window).distance,all.size),(9000,true,28800),"the fixture: the window of rare ends among pieces at one distance")
      for(text <- List(semantic,hybrid("half"))) {
        assertEquals(reads.sent(starved,admission(s,"a",project("rare")),text),(List("count","Index","Index","count","Sessions"),Right(rare.take(window))),s"a filter, ${text.mode}")
        assertEquals(reads.sent(starved,admission(s,"a"),text),(List("Index","count","Index","count","Sessions"),Right(all.take(window))),s"no filter, ${text.mode}")
      }
    }},
    "unit MF (the medium filter), A4 and A6, the completion's edges: a leg that is short after its second pass is ranked exactly where its set, counted once more, is within the completion's bound, and refused where it is one piece above it, after that count and with no exact ranking; the rows of a staged and of a retired generation are not counted; where the completion's bound is no more than the bound that the first count was taken against, that count has already shown more pieces, and the leg is refused as before the unit, with no second count; under a filter and without one" -> { (s,f) => reading(s) { reads =>
      val starved=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=5000)
      val incomplete=Left(("unavailable",SemanticLeg.incompleteDetail))
      def nearest(filter: SearchFilter): Either[(String,String),List[Near]] = Right(oracle(s,"a",filter).take(window))
      // Under a filter: the 9,000 pieces of rare; and the 18,000 of main, two of whose sessions have five rows each
      // of a staged and of a retired generation beside their pieces. A count has one text, whatever its limit: a
      // second count of another text were a statement of no way here.
      for((filter,pieces) <- List(project("rare") -> 9000,project("main") -> 18000)) {
        val built=admission(s,"a",filter)
        assertEquals(oracle(s,"a",filter).size,pieces,filter.toString)
        assertEquals(reads.sent(starved.copy(completedScanChunks=pieces),built,semantic),(List("count","Index","Index","count","Sessions"),nearest(filter)),s"$filter, a completion's bound of its pieces")
        assertEquals(reads.sent(starved.copy(completedScanChunks=pieces-1),built,semantic),(List("count","Index","Index","count"),incomplete),s"$filter, a completion's bound of one piece fewer")
        for(bound <- List(5000,4999,0))
          assertEquals(reads.sent(starved.copy(completedScanChunks=bound),built,semantic),(List("count","Index","Index"),incomplete),s"$filter, a completion's bound of $bound, no more than the exact bound")
      }
      // Without a filter the walk comes first: the reader's 28,800 pieces.
      val all=admission(s,"a")
      assertEquals(reads.sent(starved.copy(completedScanChunks=28800),all,hybrid("half")),(List("Index","count","Index","count","Sessions"),nearest(none)))
      assertEquals(reads.sent(starved.copy(completedScanChunks=28799),all,hybrid("half")),(List("Index","count","Index","count"),incomplete))
      assertEquals(reads.sent(starved.copy(completedScanChunks=5000),all,semantic),(List("Index","count","Index"),incomplete))
    }},
    "unit MF (the medium filter), A5, the completion in the form text: a counted piece that has lost its reference leaves the exact ranking that completes a leg short, and the read is refused, hybrid included, never a partial window and no further statement; with its reference again the leg is the filter's 900 pieces" -> { (s,f) => reading(s) { reads =>
      // An exact bound of no piece: the 900 pieces of narrow are walked, twice and each time to the end of one batch,
      // and then counted once more and ranked exactly.
      val starved=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=0)
      val narrow=admission(s,"a",project("narrow"))
      val truth=oracle(s,"a",project("narrow"))
      val passes=List("count","Index","Index","count","Sessions")
      assertEquals((truth.size,reads.sent(starved,narrow,semantic)),(900,(passes,Right(truth))))
      stored(s) match {
        case text: StoredVector.Text =>
          val victim=truth.head.id
          val (owner,key)=s.db.transaction(c => Sql.one(c,s"DELETE FROM ${text.pieces} WHERE chunk=? RETURNING owner,encode(text_key,'hex')",victim)(r => (r.getString(1),r.getString(2))).get)
          try for(asked <- List(semantic,hybrid("half"))) assertEquals(reads.sent(starved,narrow,asked),(passes,Left(("unavailable",SemanticLeg.incompleteDetail))),asked.mode.toString)
          finally s.db.transaction(c => Sql.exec(c,s"INSERT INTO ${text.pieces}(chunk,owner,text_key) VALUES(?,?,decode(?,'hex'))",victim,owner,key))
          assertEquals(reads.sent(starved,narrow,semantic),(passes,Right(truth)))
        case StoredVector.Piece => ()
      }
    }},
    "unit MF (the medium filter), F, the plan of the exact ranking at the size that the product's bound now admits, the 28,800 pieces of 96 sessions: admitted is one sub-plan, executed once, and nothing of a session is read outside it; the search rows are asked for by the session's id through the sessions' index, once an admitted session, and those sessions' rows alone; in the form text a passing row's reference and vector are read by their keys; the window is kept by a sort in memory, and the ranking writes no temporary file; by meaning and in hybrid mode, planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s); val built=admission(s,"a",ofBranch)
      val (sessions,rows)=(96L,28800L)
      for(text <- List(semantic,wordless); (generic,memory) <- kinds) {
        val label=s"${text.mode}, generic $generic, $memory"
        val executed=plan(s,module.candidates(built,text,form,VectorWay.Sessions),everything,generic,memory)
        def described: String = s"$label\n$executed"
        decidedOnce(executed,ofSession,label)
        val leg=of(RankedSearches.placed(executed),"ann")
        val scan=leg.filter(node => str(node,"Relation Name")=="ch_search_chunks") match { case List(one) => one; case other => fail(s"$label: ${other.size} scans of the search rows in the leg\n$executed") }
        val (kind,index,condition)=if(str(scan,"Node Type")=="Bitmap Heap Scan") { val through=inputs(scan).head; ("Bitmap Heap Scan",str(through,"Index Name"),str(through,"Index Cond")) } else (str(scan,"Node Type"),str(scan,"Index Name"),str(scan,"Index Cond"))
        assert(Set("Index Scan","Bitmap Heap Scan")(kind) && index=="ch_search_session" && condition.contains("session_id = c.id"),s"$kind, $index, $condition\n$described")
        // Every admitted session's rows: its pieces, and the ten rows of a staged and of a retired generation.
        assert(loops(scan)==sessions && examined(scan)>=rows && examined(scan)<=rows+2*archive.extraRows,s"${loops(scan)} sessions, ${examined(scan)} rows\n$described")
        form match {
          case stored: StoredVector.Text =>
            val (references,vectors)=(leg.filter(node => str(node,"Relation Name")==stored.pieces),leg.filter(node => str(node,"Relation Name")==stored.vectors))
            assert(references.size==1 && references.forall(node => str(node,"Index Name")==s"${stored.pieces}_pkey" && str(node,"Index Cond").startsWith("(chunk = ch") && loops(node)<=rows),s"a reference by its key\n$described")
            assert(vectors.size==1 && vectors.forall(node => str(node,"Index Name")==s"${stored.vectors}_pkey" && str(node,"Index Cond").contains("text_key = ") && loops(node)<=rows),s"a vector by its key\n$described")
          case StoredVector.Piece => ()
        }
        // The window: the sort that the set's rows go into keeps the nearest 1,000 in memory, and neither it nor
        // anything below it writes a temporary file (a plan of this server counts the blocks of a node and of
        // what stands below it).
        val sort=path(leg.head,scan).filter(node => str(node,"Node Type")=="Sort").lastOption.getOrElse(fail(s"no sort above the set's rows\n$described"))
        assertEquals((str(sort,"Sort Method"),str(sort,"Sort Space Type"),num(sort,"Actual Rows")),("top-N heapsort","Memory",window.toLong),described)
        assert(sort.hcursor.downField("Temp Written Blocks").focus.isDefined,s"the plan counts no blocks\n$described")
        assertEquals(num(sort,"Temp Written Blocks"),0L,s"the ranking writes a temporary file\n$described")
      }
    },
    "unit MF (the medium filter), B2, the web's clause: the admission of a clause of the web's Search under a field, and of the one clause of two fields joined by OR, each leaving more than 20,000 pieces, is counted and then ranked exactly under the product's budget, with no walk of a vector index, by meaning and in hybrid mode under the web's reach of the word leg" -> { (s,f) => reading(s) { reads =>
      val all=oracle(s,"a")
      val ofTwo=all.filter(piece => (f.main++f.rare).contains(piece.session))
      assertEquals((all.size,ofTwo.size),(28800,27000))
      for((typed,expected) <- List("branch:main needle" -> all,"(project:main AND needle) OR (project:rare AND needle)" -> ofTwo)) {
        val query=ArchiveQuery(typed,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
        val clause=ArchiveClauses.route(query,ArchiveExpression.parse(typed)) match { case ClauseRoute.Clauses(List(one)) => one; case other => fail(s"`$typed`: not one clause: $other") }
        val built=s.archiveIndex.admitted("a",clause.filter)
        val asked=OperandWords.query(TextTerm(clause.items)).getOrElse(fail(s"`$typed`: a clause without a word"))
        assertEquals((clause.text,built.filtered),("needle",true),typed)
        for(text <- List(semantic,PieceText(SearchMode.Hybrid,east,Some(WordQuery(asked.text,asked.args)),WordReach.Every,Nil)))
          assertEquals(reads.sent(SemanticLegBudget.production,built,text),(List("count","Sessions"),Right(expected.take(window))),s"`$typed`, ${text.mode}")
      }
    }},
    "unit MF (the medium filter), the gate: the count that precedes a walk under a filter is taken past the product's exact bound where the pieces that the publications of the filter's sessions recorded sum to at most the gate's pieces, and past the bound of before the unit where they sum to more; the count's statement says which limit it applied, and a read decides by the bound of that limit: a set that is counted whole within the gate is ranked exactly, and a count that stopped above the gate is walked, where both are one number; a set within the bound above the gate is ranked exactly, as before; a filter that the gate misjudges is walked, and completed where the walk comes back short; the counts that follow a walk are not gated" -> { (s,f) => reading(s) { reads =>
      val form=stored(s); val product=SemanticLegBudget.production
      val space: Sql.Param=EmbeddingSpaceDescriptor.from(s.config.embedding).id
      val (wide,rare)=(admission(s,"a",ofBranch),admission(s,"a",project("rare")))
      val full=Right(window)
      /** What the count before a walk gives of `built` under `budget`: the pieces counted, and whether the pieces
        * that the admitted sessions' publications recorded were within the gate. */
      def count(budget: SemanticLegBudget,built: Admission): (Long,Boolean) = countRow(s,retrieval(s,budget=budget).count(built,form))
      def route(budget: SemanticLegBudget,built: Admission): (List[String],Either[(String,String),Int]) = { val (kinds,answer)=reads.sent(budget,built,semantic); (kinds,answer.map(_.size)) }
      // The product's count: the space, by which the gate tests a session's publication; a gate of 125,000 recorded
      // pieces; the space, by which the count tests a row; the limit within the gate past the exact bound of
      // 125,000 pieces, the limit above it today's 20,001.
      assertEquals(retrieval(s).count(wide,form).args.takeRight(5),List[Sql.Param](space,125000,space,125001,ponygirls.retrieval.CandidatePolicy.exactScanChunks+1))
      // The archive is planted without a recorded number, and a session without one adds nothing to the gate's sum
      // (the case of a missing figure, below). Here each of the reader's 96 sessions has the number that its
      // publication would have recorded: its 300 pieces.
      recording(s,f.admitted,300) {
        // 28,800 pieces of 96 sessions under the product's two bounds. A gate of 28,800 pieces: the count is the
        // set, which is ranked exactly. A gate of 28,799: the count stops at 20,001, and the set is walked.
        assertEquals((count(product.copy(gatePieces=28800),wide),route(product.copy(gatePieces=28800),wide)),((28800L,true),(List("count","Sessions"),full)))
        assertEquals((count(product.copy(gatePieces=28799),wide),route(product.copy(gatePieces=28799),wide)),((20001L,false),(List("count","Index"),full)))
        // One number under two limits: the 9,000 pieces of the 30 sessions of rare, and a bound above the gate of
        // 8,999 pieces. Within the gate the count is taken past the exact bound, it is the set, and the set is
        // ranked exactly; above the gate the count stopped at 9,000, and the set is walked.
        val edge=product.copy(gatedScanChunks=8999)
        assertEquals((count(edge.copy(gatePieces=9000),rare),route(edge.copy(gatePieces=9000),rare)),((9000L,true),(List("count","Sessions"),full)))
        assertEquals((count(edge.copy(gatePieces=8999),rare),route(edge.copy(gatePieces=8999),rare)),((9000L,false),(List("count","Index"),full)))
        // More recorded pieces than the gate and a set within the bound above it: counted whole and ranked exactly,
        // as it was before the gate; at that bound's edge too.
        assertEquals((count(product.copy(gatePieces=8999),rare),route(product.copy(gatePieces=8999),rare)),((9000L,false),(List("count","Sessions"),full)))
        assertEquals(route(product.copy(gatePieces=8999,gatedScanChunks=9000),rare),(List("count","Sessions"),full))
        // A filter that the gate takes for a large one and whose walks end after one batch: counted once more, past
        // the completion's bound, and ranked exactly.
        val misjudged=product.copy(firstScanTuples=1,secondScanTuples=1,gatePieces=8999,gatedScanChunks=5000)
        assertEquals(reads.sent(misjudged,rare,semantic),(List("count","Index","Index","count","Sessions"),Right(oracle(s,"a",project("rare")).take(window))))
        // A count that follows a walk: the same text, both limits the cap, and in the place of the gate's pieces a
        // number below every sum, whatever the budget's gate.
        val ungated=retrieval(s,budget=product.copy(gatePieces=0))
        val (first,after)=(ungated.count(wide,form),ungated.count(wide,form,25001))
        assertEquals((after.sql,after.args.takeRight(5),first.args.takeRight(5)),(first.sql,List[Sql.Param](space,-1,space,25001,25001),List[Sql.Param](space,0,space,125001,20001)))
        assertEquals((countRow(s,first),countRow(s,after)),((20001L,false),(25001L,false)))
      }
    }},
    "unit MF (the medium filter), ruling 3, a figure that says less licenses nothing: where the publications of the reader's 96 sessions recorded no piece, the gate holds and the count is taken past the exact bound, here 25,000 pieces; it stops there, and the 28,800 pieces are walked and not ranked exactly: a recorded number chooses the count's limit and never the route" -> { (s,f) => reading(s) { reads =>
      val budget=SemanticLegBudget.production.copy(exactScanChunks=25000,gatePieces=25000)
      val wide=admission(s,"a",ofBranch)
      recording(s,f.admitted,0) {
        assertEquals(countRow(s,retrieval(s,budget=budget).count(wide,stored(s))),(25001L,true))
        val (sent,leg)=reads.sent(budget,wide,semantic)
        assertEquals((sent,leg.map(_.size)),(List("count","Index"),Right(window)))
      }
    }},
    "unit MF (the medium filter), ruling 5, a missing figure: a session whose publication recorded no number of pieces adds nothing to the gate's sum, while the count counts its rows: with no number recorded the gate holds at any number and the count decides alone; with their 300 pieces recorded for the 30 sessions of rare and nothing for the reader's other 66, the gate holds at 9,000 pieces, where the count is the reader's 28,800 pieces, which are ranked exactly, and not at 8,999, where the count stops at 20,001 and the set is walked" -> { (s,f) => reading(s) { reads =>
      val form=stored(s); val product=SemanticLegBudget.production
      val wide=admission(s,"a",ofBranch)
      def row(budget: SemanticLegBudget): (Long,Boolean) = countRow(s,retrieval(s,budget=budget).count(wide,form))
      def route(budget: SemanticLegBudget): (List[String],Either[(String,String),Int]) = { val (kinds,answer)=reads.sent(budget,wide,semantic); (kinds,answer.map(_.size)) }
      assertEquals(count(s,"SELECT count(*) FROM ch_generation_lineage"),0,"the fixture: no publication of the archive recorded a number")
      assertEquals((row(product.copy(gatePieces=0)),route(product.copy(gatePieces=0))),((28800L,true),(List("count","Sessions"),Right(window))))
      recording(s,f.rare,300) {
        assertEquals((row(product.copy(gatePieces=9000)),route(product.copy(gatePieces=9000))),((28800L,true),(List("count","Sessions"),Right(window))))
        assertEquals((row(product.copy(gatePieces=8999)),route(product.copy(gatePieces=8999))),((20001L,false),(List("count","Index"),Right(window))))
      }
    }},
    "unit MF (the medium filter), the gate's plan: in the count the admitted relation is one sub-plan, executed once; the gate is made once and reads it once, and of each admitted session that it reads the published generation's row, the space of that generation's profile and the recorded number, and no search row; the limit is computed once a statement and stands above the scan of the search rows, which is asked for by the session's id through the sessions' index, once an admitted session; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      for((filter,sessions,rows) <- List((ofBranch,96L,28800L),(project("rare"),30L,9000L)); (generic,memory) <- kinds) {
        val label=s"$filter, generic $generic, $memory"
        val executed=plan(s,module.count(admission(s,"a",filter),form),"",generic,memory)
        def described: String = s"$label\n$executed"
        decidedOnce(executed,ofSession-"ch_generations",label)
        val placed=RankedSearches.placed(executed)
        val gate=of(placed,"gate")
        def gateReads(relation: String): List[Json] = gate.filter(node => str(node,"Relation Name")==relation)
        // The gate: one sub-plan, executed once, whose one scan of admitted is executed once. No number is recorded
        // on this archive, so no sum passes the gate's number, and the scan returns every admitted session.
        assertEquals(placed.map(_._2).filter(node => str(node,"Subplan Name")=="CTE gate").map(loops),List(1L),described)
        assertEquals(gate.filter(node => str(node,"CTE Name")=="admitted").map(node => (loops(node),num(node,"Actual Rows"))),List((1L,sessions)),described)
        // Of each session that it reads: the published generation's row, the space of that generation's profile and
        // the recorded number, each once; and no search row.
        assertEquals(loops(gateGenerations(executed,sessions,label)),sessions,described)
        assertEquals((gateReads("ch_index_profiles").map(loops),gateReads("ch_generation_lineage").map(loops),gateReads("ch_search_chunks")),(List(sessions),List(sessions),Nil),described)
        // Beside it one scan of admitted, the count's, executed once; and two reads of the gate's one row, each once.
        assertEquals(placed.collect { case (relation,node) if relation!="gate" && str(node,"CTE Name")=="admitted" => loops(node) },List(1L),described)
        assertEquals(placed.map(_._2).filter(node => str(node,"CTE Name")=="gate").map(loops),List(1L,1L),described)
        // The limit: one node above the one scan of the search rows, executed once.
        val (scan,kind,index,condition)=sessionScan(executed,label)
        assertEquals(placed.map(_._2).filter(node => str(node,"Node Type")=="Limit" && path(node,scan).nonEmpty).map(loops),List(1L),described)
        assert(Set("Index Scan","Bitmap Heap Scan")(kind) && index=="ch_search_session" && condition.contains("session_id = c.id"),s"$kind, $index, $condition\n$described")
        // Every admitted session's rows: its pieces, and the ten rows of a staged and of a retired generation.
        assert(loops(scan)==sessions && examined(scan)>=rows && examined(scan)<=rows+2*archive.extraRows,s"${loops(scan)} sessions, ${examined(scan)} rows\n$described")
      }
      // The plan as the server prints it, for the unit's record.
      println(s"UNIT MF, the gate's plan, form $form, 28,800 pieces of 96 sessions without a recorded number under the product's budget:\n${explained(s,module.count(admission(s,"a",ofBranch),form),"",false,roomy,asPrinted).mkString("\n")}")
    },
    "specified: OR.R12 (round 1): a candidate whose list holds a word of the query and a word the query negates has no credit, and one whose list satisfies the query has it, in each way" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val (satisfying,both)=(matching(s,"a",project("rare"),"needle -half").toSet,matching(s,"a",project("rare"),"needle half").toSet)
      for(way <- List(VectorWay.Index,VectorWay.Sessions)) {
        val rows=read(s,module.candidates(admission(s,"a",project("rare")),hybrid("needle -half"),form,way),"SELECT id,lex FROM scored")(r => uuid(r,1) -> r.getDouble(2))
        val found=rows.map(_._1).toSet
        assert(found.intersect(both).size>=100 && found.intersect(satisfying).size>=window,s"$way: ${found.intersect(both).size} hold both words, ${found.intersect(satisfying).size} satisfy the query")
        assertEquals(rows.collect { case (id,lex) if both(id) => lex }.distinct,List(0.0),s"$way: the credit of a list that holds the negated word")
        assertEquals(rows.collect { case (id,lex) if lex>0 => id }.toSet,found.intersect(satisfying),way.toString)
      }
    },
    "specified: 4.1 (round 1): a typed value is a bound parameter: no word of a text, no word of an excluded term and no value of a filter stands in the text of a statement that a read sends, in any way; a text and an excluded term with a single quote are answered" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val recorded=new RecordedStatements(Some(s"-c work_mem=$roomy"))
      val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
      try {
        val page=SearchQuery("",SearchMode.Hybrid,none,10,0)
        val tokens=List("tenth","trio","quad","rare")
        /** The texts of the statements that a read of `text` under `built` sends; the read has a full window. */
        def sent(built: Admission,text: PieceText): List[String] = {
          recorded.taken()
          val rows=IndexedRead.transaction(db) { c =>
            SemanticLeg.configure(c,SemanticLegBudget.production)
            module.run(c,built,text,form)(s.search.pageStatement(_,page))(_.getLong("ann_rows"))(_.head)
          }
          assertEquals(rows.head,window.toLong)
          recorded.taken()
        }
        // A scope's ranking; the count and the admitted sessions' pieces; the walk.
        val reads=List("a scope" -> admission(s,"a",project("rare"),Some(f.rare++f.hidden)),"a filter" -> admission(s,"a",project("rare")),"neither" -> admission(s,"a"))
        for((label,built) <- reads) {
          val texts=sent(built,PieceText(SearchMode.Hybrid,east,Some(words("tenth trio")),WordReach.Embedded,List(words("quad"))))
          assert(texts.exists(_.contains("asked AS MATERIALIZED(")) && texts.exists(_.contains("excluded AS MATERIALIZED(")),s"$label: the read's statement was recorded")
          for(text <- texts; token <- tokens) assert(!text.toLowerCase.contains(token),s"$label: the typed token $token stands in a statement's text:\n$text")
          sent(built,PieceText(SearchMode.Hybrid,east,Some(words("tenth o'trio")),WordReach.Embedded,List(words("it's quad"))))
        }
      } finally db.close()
    },
    "specified: OR.R7 (round 1, [NF] c8): pieces at one distance across the window's end enter the window of the exact ways in the order of session, place and id" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val truth=oracle(s,"a",project("rare"))
      val edge=truth(window-1).distance
      val (first,last)=(truth.indexWhere(_.distance==edge),truth.lastIndexWhere(_.distance==edge))
      assertEquals((first,last),(window-tiedPlaces/2,window+tiedPlaces/2-1),"the places of the pieces at the window's distance")
      assert(truth(first-1).distance<edge-0.001 && truth(last+1).distance>edge+0.001,"the level stands apart")
      val level=truth.slice(first,last+1)
      assert(level.map(_.session).distinct.size==tiedSessions && level.take(window-first).map(_.id).toSet!=level.sortBy(_.id.toString).take(window-first).map(_.id).toSet,"the order of the ids alone cuts the window otherwise")
      assertEquals(scored(s,module.candidates(admission(s,"a",project("rare")),semantic,form,VectorWay.Sessions)),truth.take(window))
      assertEquals(scored(s,module.candidates(admission(s,"a",none,Some(f.rare++f.hidden)),semantic,form,VectorWay.Scope)),truth.take(window))
    }
  )

  // ---- The reach of the word leg (unit W of the campaign of 2026-12-08; the owner's answer Q142) ----

  private def reaching(text: String,reach: WordReach,excluded: List[String]=Nil): PieceText = PieceText(SearchMode.Hybrid,east,Some(words(text)),reach,excluded.map(words))
  private def rare: SearchFilter = project("rare")
  /** A piece of the published generation of one of `sessions`, read from the generation's chunks and the words that
    * their passages give (`ch_passage_words`): no search row, no list and no profile is read. Whether its words
    * satisfy `text`, their cover density for it, and whether they satisfy one of `excluded`. The generations of the
    * archive have no lineage: a published generation's pieces are its own chunks. */
  private final case class Worded(id: UUID,session: UUID,ordinal: Int,holds: Boolean,lex: Double,dropped: Boolean)
  private def worded(s: PostgresStore,sessions: Iterable[UUID],text: String,excluded: List[String]): List[Worded] = s.db.transaction { c =>
    Sql.rows(c,"""SELECT ch.id,src.id,ch.ordinal,d.words @@ q.query,ts_rank_cd(d.words,q.query),EXISTS(SELECT 1 FROM unnest(?::text[]) x(term) WHERE d.words @@ websearch_to_tsquery('english',x.term))
      FROM ch_sources src JOIN ch_chunks ch ON ch.generation=src.published CROSS JOIN LATERAL(SELECT ch_passage_words(ch.value) AS words) d CROSS JOIN (SELECT websearch_to_tsquery('english',?) AS query) q
      WHERE src.id=ANY(?::uuid[])""",excluded.map(WordRule.websearch).mkString("{",",","}"),WordRule.websearch(text),literal(sessions))(r => Worded(uuid(r,1),uuid(r,2),r.getInt(3),r.getBoolean(4),r.getDouble(5),r.getBoolean(6)))
  }
  /** A candidate as the fusion leaves it: its lexical rank; its vector rank and its distance where it has a vector of
    * the store's space; its score. */
  private final case class Fused(id: UUID,session: UUID,lr: Long,vr: Option[Long],distance: Option[Double],score: Double)
  private def fused(s: PostgresStore,statement: SearchStatement,memory: String=roomy): List[Fused] =
    read(s,statement,"SELECT id,session_id,lr,vr,distance,score,embedding IS NULL,score=1.0/(60+lr) FROM scored",memory) { r =>
      val distance=Option(r.getObject(5)).map(_ => r.getDouble(5))
      // A candidate without a vector has no distance, and its score is the reciprocal of its lexical rank, as the
      // store divides: asked of the store beside the row, since a binary division is not that number.
      assertEquals((distance.isEmpty,distance.isEmpty && !r.getBoolean(8)),(r.getBoolean(7),false),s"the candidate ${uuid(r,1)}")
      Fused(uuid(r,1),uuid(r,2),r.getLong(3),distance.map(_ => r.getLong(4)),distance,r.getDouble(6))
    }.sortBy(_.id.toString)
  /** The candidates that the rule gives, by a model over the fixture's rows. `leg`: the pieces that the vector leg
    * may take, each at its distance (the oracle's, less the pieces that the fixture labels with the second space).
    * `vectors`: the distance of each piece that has a vector of the store's space. `lists`: the pieces whose lists
    * the word leg may read under its reach. The vector leg is the `window` nearest of `leg`; the word leg adds the
    * `window` best of the pieces of `lists` that hold the text while at most `bound` hold it, and none above; a
    * candidate whose words satisfy an excluded term is none; the lexical rank is by the credit, the vector rank
    * among the candidates that have a vector, both then by session, place and id; the score is the reciprocal rank
    * of the credit where there is one, and of the vector where there is one. */
  private def model(leg: List[Near],vectors: Map[UUID,Double],lists: List[Worded],every: List[Worded],bound: Int): List[Fused] = {
    val byId=every.map(piece => piece.id -> piece).toMap
    def ties(id: UUID): (String,Int,String) = (byId(id).session.toString,byId(id).ordinal,id.toString)
    val nearest=leg.sortBy(piece => (piece.distance,ties(piece.id))).take(window).map(_.id)
    val holding=lists.filter(_.holds)
    val added=if(holding.size<=bound) holding.sortBy(piece => (-piece.lex,ties(piece.id))).take(window).map(_.id) else Nil
    val candidates=(nearest++added).distinct.filterNot(byId(_).dropped)
    def credit(id: UUID): Double = if(byId(id).holds) byId(id).lex else 0.0
    val lr=candidates.sortBy(id => (-credit(id),ties(id))).zipWithIndex.map((id,place) => id -> (place+1L)).toMap
    val vr=candidates.filter(vectors.contains).sortBy(id => (vectors(id),ties(id))).zipWithIndex.map((id,place) => id -> (place+1L)).toMap
    val k=SearchPolicy.reciprocalRankConstant
    candidates.map(id => Fused(id,byId(id).session,lr(id),vr.get(id),vectors.get(id),(if(credit(id)>0) 1.0/(k+lr(id)) else 0.0)+vr.get(id).fold(0.0)(rank => 1.0/(k+rank)))).sortBy(_.id.toString)
  }
  /** Each session's best candidate: by the score, then by session, place and id. */
  private def best(candidates: List[Fused],every: List[Worded]): Map[UUID,UUID] = {
    val place=every.map(piece => piece.id -> piece.ordinal).toMap
    candidates.groupBy(_.session).map((session,pieces) => session -> pieces.sortBy(piece => (-piece.score,place(piece.id),piece.id.toString)).head.id)
  }
  private def assertFused(obtained: List[Fused],expected: List[Fused],clue: String): Unit = {
    assertEquals(obtained.map(piece => (piece.id,piece.session,piece.lr,piece.vr,piece.distance)),expected.map(piece => (piece.id,piece.session,piece.lr,piece.vr,piece.distance)),clue)
    obtained.zip(expected).foreach((found,wanted) => assertEqualsDouble(found.score,wanted.score,1e-12,s"$clue: the score of ${found.id}"))
  }
  /** The fixture of the reach: the planted archive with the sessions of [[PieceArchive.waiting]]. */
  private final case class Reach(planted: Archive,added: Waiting) {
    /** The sessions reader `a` is admitted to, by the fixture's list. */
    val admitted: Set[UUID] = planted.admitted++added.admitted
    val hiddenPieces: Set[UUID] = added.hidden.values.flatten.toSet
  }
  /** What a case of the reach compares a statement with, for reader `a` under `filter` and `scope` on the sessions
    * `sessions` of the fixture's list: the model's candidates under each reach. In the form `piece` a piece has a
    * vector of the store's space where its search row is of a profile of it; in the form `text` where it has a
    * reference of the space, which the pieces that the fixture labels with the second space keep. */
  private def expected(s: PostgresStore,f: Reach,sessions: Set[UUID],filter: SearchFilter,text: String,reach: WordReach,bound: Int=LexicalRanking.production.hybridPieces,excluded: List[String]=Nil): (List[Fused],List[Worded]) = {
    val every=worded(s,sessions,text,excluded)
    val truth=oracle(s,"a",filter).filter(piece => sessions(piece.session))
    val leg=truth.filterNot(piece => f.added.relabelled(piece.id))
    val embedded=leg.map(_.id).toSet
    val vectors=(stored(s) match { case StoredVector.Piece => leg; case _: StoredVector.Text => truth }).map(piece => piece.id -> piece.distance).toMap
    (model(leg,if(reach==WordReach.Every) vectors else vectors.filter((id,_) => embedded(id)),if(reach==WordReach.Every) every else every.filter(piece => embedded(piece.id)),every,bound),every)
  }
  /** The sessions of the fixture's list that pass the filter of a project. */
  private def inProject(f: Reach,name: Option[String]): Set[UUID] = name match {
    case None => f.admitted
    case Some("rare") => f.planted.rare.toSet++Set(f.added.waiting,f.added.shared,f.added.mixed)
    case Some("narrow") => f.planted.narrow.toSet+f.added.aside
    case other => fail(s"no list of the sessions of $other")
  }
  /** The three reads on which each form of the word leg is shown: the word index form where most sessions are
    * admitted, the read through both indexes under a filter with 64 MB, and the word index form under it with 4 MB. */
  private val forms=List(("no filter",None,roomy,true),("rare, 64 MB",Some("rare"),roomy,false),("rare, 4 MB",Some("rare"),tight,true))

  // ---- What the cases of the correction round read and compare (unit W, ruling 3 of 2026-12-08) ----

  /** The candidates as [[fused]] reads them, without its assertion that a candidate without a distance scores the
    * reciprocal of its lexical rank: that is so of a candidate with lexical credit and of no other (the review's
    * finding 2). A candidate has no distance exactly where it has no vector. */
  private def fusion(s: PostgresStore,statement: SearchStatement,memory: String): List[Fused] =
    read(s,statement,"SELECT id,session_id,lr,vr,distance,score,embedding IS NULL FROM scored",memory) { r =>
      val distance=Option(r.getObject(5)).map(_ => r.getDouble(5))
      assertEquals(distance.isEmpty,r.getBoolean(7),s"the candidate ${uuid(r,1)}: no distance exactly where no vector")
      Fused(uuid(r,1),uuid(r,2),r.getLong(3),distance.map(_ => r.getLong(4)),distance,r.getDouble(6))
    }.sortBy(_.id.toString)
  /** The lexical credit of each piece by the fixture's rows: the cover density of its words where they satisfy the
    * text, else 0. */
  private def credits(every: List[Worded]): Map[UUID,Double] = every.map(piece => piece.id -> (if(piece.holds) piece.lex else 0.0)).toMap
  /** The tie-break of a piece: its session, its place and its id. */
  private def tie(every: List[Worded]): UUID => (String,Int,String) = {
    val byId=every.map(piece => piece.id -> piece).toMap
    id => (byId(id).session.toString,byId(id).ordinal,id.toString)
  }
  /** The order of the lexical ranks, by the fixture's rows: by the credit, the greatest first, then by the tie-break. */
  private def lexicalOrder(every: List[Worded]): Ordering[UUID] = { val (credit,ties)=(credits(every),tie(every)); Ordering.by((id: UUID) => (-credit(id),ties(id))) }
  /** The candidates of `statement` whose score is not, as the store divides, the sum that the model's candidate
    * gives, and the candidates that the model has not: the reciprocal of 60 and the model's lexical rank where the
    * piece has lexical credit by the fixture's rows and 0 where it has none, and the reciprocal of 60 and the
    * model's vector rank where the model's candidate has a vector and 0 where it has none. The model's ranks are
    * bound after the statement's arguments and divided by the store: a binary division is not that number. */
  private def inexact(s: PostgresStore,statement: SearchStatement,wanted: List[Fused],every: List[Worded],memory: String): List[UUID] = {
    val credit=credits(every)
    def array[A](values: List[A]): String = values.mkString("{",",","}")
    val k=SearchPolicy.reciprocalRankConstant
    read(s,statement.copy(args=statement.args++List[Sql.Param](array(wanted.map(_.id)),array(wanted.map(_.lr)),array(wanted.map(_.vr.fold("NULL")(_.toString))),array(wanted.map(piece => credit(piece.id)>0)))),
      s"SELECT sc.id FROM scored sc LEFT JOIN unnest(?::uuid[],?::bigint[],?::bigint[],?::boolean[]) m(id,lr,vr,credited) ON m.id=sc.id WHERE m.id IS NULL OR sc.score IS DISTINCT FROM (CASE WHEN m.credited THEN 1.0/($k+m.lr) ELSE 0 END)+(CASE WHEN m.vr IS NULL THEN 0 ELSE 1.0/($k+m.vr) END)",memory)(uuid(_,1))
  }
  /** What a case of the correction round holds of one read: the statement of way Sessions for reader `a` under
    * `filter`, its candidates, and the model's over the sessions `sessions` of the fixture's list. */
  private final case class Answer(statement: SearchStatement,rows: List[Fused],wanted: List[Fused],every: List[Worded])
  /** The read of the typed `text` under `reach`, compared with the model: each candidate's ranks and distance, its
    * score as a binary number, and its score as the store divides the model's ranks ([[inexact]]). */
  private def answer(s: PostgresStore,f: Reach,module: PieceRetrieval,sessions: Set[UUID],filter: SearchFilter,text: String,reach: WordReach,memory: String,clue: String): Answer = {
    val statement=module.candidates(admission(s,"a",filter),reaching(text,reach),stored(s),VectorWay.Sessions)
    val (wanted,every)=expected(s,f,sessions,filter,text,reach)
    val rows=fusion(s,statement,memory)
    assertFused(rows,wanted,clue)
    assertEquals(inexact(s,statement,wanted,every,memory),Nil,s"$clue: the candidates whose score is not, as the store divides, the sum of the reciprocals of the model's ranks")
    Answer(statement,rows,wanted,every)
  }
  /** W-4 (1) as ruling 3 narrows it, for every candidate that the model has under both reaches: under the wider
    * reach it has the distance that the statement of today's reach gives it; its lexical rank is the model's rank
    * under today's reach, later by the candidates of the wider reach alone that precede it by their words and
    * earlier by those of today's reach alone that do; its vector rank is the model's under today's reach, later by
    * the candidates of the wider reach alone that have a vector and are nearer, and earlier by those of today's
    * reach alone that are. Gives the model's candidates of the wider reach alone and of today's reach alone. */
  private def assertBetween(today: Answer,wider: Answer,clue: String): (List[Fused],List[Fused]) = {
    val (words,ties)=(lexicalOrder(wider.every),tie(wider.every))
    val nearer=Ordering.by((piece: Fused) => (piece.distance.get,ties(piece.id)))
    val (todays,widers)=(today.wanted.map(_.id).toSet,wider.wanted.map(_.id).toSet)
    val (added,lost)=(wider.wanted.filterNot(piece => todays(piece.id)),today.wanted.filterNot(piece => widers(piece.id)))
    val (was,is)=(today.rows.map(piece => piece.id -> piece).toMap,wider.rows.map(piece => piece.id -> piece).toMap)
    for(piece <- today.wanted if widers(piece.id)) {
      val lr=piece.lr+added.count(other => words.lt(other.id,piece.id))-lost.count(other => words.lt(other.id,piece.id))
      val vr=piece.vr.map(rank => rank+added.count(other => other.distance.isDefined && nearer.lt(other,piece))-lost.count(other => other.distance.isDefined && nearer.lt(other,piece)))
      assertEquals((is(piece.id).lr,is(piece.id).vr,is(piece.id).distance),(lr,vr,was(piece.id).distance),s"$clue: the candidate ${piece.id} under the wider reach, by today's ranks and the candidates of one reach alone")
    }
    (added,lost)
  }
  /** The first sessions of the page that the agents' door makes of a statement's sessions
    * (`PostgresSearch.pageStatement`: by the score, then by the session): each with its best piece and its score. */
  private val pageRows=10
  private def page(s: PostgresStore,statement: SearchStatement,memory: String): List[(UUID,UUID,Double)] =
    read(s,s.search.pageStatement(statement,SearchQuery("",SearchMode.Hybrid,none,pageRows,0)),"",memory)(r => (r.getObject("session_id",classOf[UUID]),r.getObject("id",classOf[UUID]),r.getDouble("score")))
  /** The same page by the model: each session's best candidate ([[best]]), the sessions by its score and their id. */
  private def pageOf(candidates: List[Fused],every: List[Worded]): List[(UUID,UUID,Double)] = {
    val score=candidates.map(piece => piece.id -> piece.score).toMap
    best(candidates,every).toList.map((session,piece) => (session,piece,score(piece))).sortBy(row => (-row._3,row._1.toString)).take(pageRows)
  }
  private def assertPage(obtained: List[(UUID,UUID,Double)],expected: List[(UUID,UUID,Double)],clue: String): Unit = {
    assertEquals(obtained.map(row => (row._1,row._2)),expected.map(row => (row._1,row._2)),clue)
    obtained.zip(expected).foreach((found,wanted) => assertEqualsDouble(found._3,wanted._3,1e-12,s"$clue: the score of the session ${found._1}"))
  }

  cases("the archive with the waiting sessions",s => { val made=plant(s); Reach(made,waiting(s,made)) })(
    "specified: unit W, W-1: the wider reach is refused, internal, where a text has no word leg: in semantic mode, and in hybrid mode without a word query; today's reach is answered there as before" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      for(text <- List(PieceText(SearchMode.Semantic,east,None,WordReach.Every,Nil),PieceText(SearchMode.Hybrid,east,None,WordReach.Every,Nil),PieceText(SearchMode.Semantic,east,None,WordReach.Every,List(words("veto")))); way <- List(VectorWay.Index,VectorWay.Sessions))
        assertEquals(Try(module.candidates(admission(s,"a",rare),text,form,way)).toEither.left.map { case refused: DomainError => refused.code; case other => throw other }.map(_ => "built"),Left("internal"),s"${text.mode}, $way")
      assertEquals(ids(s,module.candidates(admission(s,"a",rare),wordless,form,VectorWay.Sessions),"scored").size,window)
    },
    "specified: unit W, W-4 (1), (2): under the wider reach a waiting session that holds the word is found, represented by its best piece by words, which has no distance and scores the reciprocal of its lexical rank; every candidate has the ranks, the distance and the score that a model over the fixture's rows gives, under each reach, in each form of the word leg (the form by the gate's value) and under a scope; and for a word that every embedded match holds more often than the waiting piece, each embedded candidate has the vector rank, the distance and the score it has under today's reach" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      for(word <- List("calm","wide"); (label,project,memory,byWords) <- forms) {
        val filter=project.fold(none)(this.project); val sessions=inProject(f,project)
        val built=admission(s,"a",filter)
        val found=WordReach.values.toList.map { reach =>
          val statement=module.candidates(built,reaching(word,reach),form,VectorWay.Sessions)
          val (wanted,every)=expected(s,f,sessions,filter,word,reach)
          val rows=fused(s,statement,memory)
          assertFused(rows,wanted,s"$word, $label, $reach")
          assertEquals((wordIndexForm(s,statement,memory),read(s,statement,"SELECT session_id,id FROM sessions",memory)(r => uuid(r,1) -> uuid(r,2)).toMap),(byWords,best(wanted,every)),s"$word, $label, $reach")
          reach -> (rows,every)
        }.toMap
        val (today,_)=found(WordReach.Embedded); val (wider,every)=found(WordReach.Every)
        // The waiting session: no candidate today; under the wider reach its best piece by words, without a distance.
        val ofWaiting=every.filter(piece => piece.session==f.added.waiting && piece.holds).sortBy(piece => (-piece.lex,piece.ordinal))
        assert(ofWaiting.nonEmpty,s"$word: the waiting session holds the word")
        assertEquals(today.filter(piece => f.added.published(piece.session)),Nil,s"$word, $label: today's reach")
        assertEquals(wider.filter(_.session==f.added.waiting).map(piece => (piece.id,piece.vr,piece.distance)),ofWaiting.map(piece => (piece.id,None,None)).sortBy(_._1.toString),s"$word, $label")
        assertEquals(best(wider,every).get(f.added.waiting),Some(ofWaiting.head.id),s"$word, $label")
        // The embedded candidates, under both reaches.
        val waitingOrLabelled=(piece: Fused) => f.added.published(piece.session) || f.added.relabelled(piece.id)
        assertEquals(wider.filterNot(waitingOrLabelled).map(_.id),today.map(_.id),s"$word, $label: the embedded candidates are today's")
        if(word=="calm") assertEquals(wider.filterNot(waitingOrLabelled).map(piece => (piece.id,piece.vr,piece.distance,piece.score)),today.map(piece => (piece.id,piece.vr,piece.distance,piece.score)),s"$label: the vector rank, the distance and the score of each embedded candidate")
      }
      // Under a scope, in the scope's ranking: the sessions of rare and of the fixture, the hidden ones named too.
      val named=f.planted.rare++f.planted.hidden++List(f.added.waiting,f.added.shared,f.added.aside,f.added.mixed,f.added.unread,f.added.gone,f.added.unpublished)
      val within=f.planted.rare.toSet++f.added.admitted
      for(reach <- WordReach.values.toList; (memory,byWords) <- List(roomy -> false,tight -> true)) {
        val statement=module.candidates(admission(s,"a",none,Some(named)),reaching("wide",reach),form,VectorWay.Scope)
        assertFused(fused(s,statement,memory),expected(s,f,within,none,"wide",reach)._1,s"a scope, $reach, $memory")
        assertEquals(wordIndexForm(s,statement,memory),byWords,s"a scope, $reach, $memory")
      }
      // The walk of the vector index: the word leg's candidates are the model's, each without a vector as there.
      val walked=module.candidates(admission(s,"a"),reaching("wide",WordReach.Every),form,VectorWay.Index)
      val (wanted,_)=expected(s,f,f.admitted,none,"wide",WordReach.Every)
      val added=relations(s,walked,roomy,"lexical")("lexical").toSet
      assertEquals(fused(s,walked).filter(piece => added(piece.id)).map(piece => (piece.id,piece.lr,piece.distance.isEmpty)),wanted.filter(piece => added(piece.id)).map(piece => (piece.id,piece.lr,piece.distance.isEmpty)),"the walk")
      assertEquals(added.size,9,"the walk: the nine admitted pieces that hold the word")
    },
    "specified: unit W, W-4 (3): where the vector leg has fewer rows than a window the wider reach still reads the lists and finds the waiting session, in each form of the word leg, and today's reach reads no list: no branch of matched and nothing of reached is executed; planned with values and generic" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val built=admission(s,"a",project("narrow")); val sessions=inProject(f,Some("narrow"))
      def executed(statement: SearchStatement,generic: Boolean,memory: String): (List[Json],List[Json],String) = {
        val text=plan(s,statement,everything,generic,memory)
        val placed=RankedSearches.placed(text)
        (of(placed,"matched").filter(node => str(node,"Relation Name").nonEmpty || Set("reached","admitted")(str(node,"CTE Name"))),of(placed,"reached").filter(node => str(node,"Relation Name").nonEmpty),text)
      }
      val today=module.candidates(built,reaching("wide",WordReach.Embedded),form,VectorWay.Sessions)
      val wider=module.candidates(built,reaching("wide",WordReach.Every),form,VectorWay.Sessions)
      for(generic <- List(false,true); (memory,byWords) <- List(roomy -> false,tight -> true)) {
        val (matched,reached,text)=executed(today,generic,memory)
        assert((matched++reached).nonEmpty && (matched++reached).forall(loops(_)==0),s"today's reach, generic $generic, $memory\n$text")
        val (read,through,shown)=executed(wider,generic,memory)
        // The branch of the form that the gate names is executed, and the other is not.
        val lists=read.filter(node => str(node,"Relation Name")=="ch_search_words")
        assert(lists.exists(loops(_)>0) && lists.exists(loops(_)==0),s"the wider reach, generic $generic, $memory: one branch reads the lists\n$shown")
        assertEquals(through.forall(loops(_)>0),!byWords,s"the wider reach, generic $generic, $memory: reached\n$shown")
      }
      for((memory,byWords) <- List(roomy -> false,tight -> true)) {
        assertEquals((wordIndexForm(s,wider,memory),relations(s,wider,memory,"ann")("ann").size),(byWords,900),memory)
        assertFused(fused(s,wider,memory),expected(s,f,sessions,project("narrow"),"wide",WordReach.Every)._1,s"the wider reach, $memory")
        assertFused(fused(s,today,memory),expected(s,f,sessions,project("narrow"),"wide",WordReach.Embedded)._1,s"today's reach, $memory")
        val rows=relations(s,wider,memory,"lexical","matched")
        assertEquals((rows("lexical").size,rows("matched").size,relations(s,today,memory,"matched","lexical").values.flatten.toList),(1,1,Nil),memory)
        assertEquals(fused(s,wider,memory).filter(_.session==f.added.aside).map(piece => (piece.lr,piece.distance)),List((1L,None)),memory)
      }
    },
    "specified: unit W, W-4 (4): above the bound no piece is a candidate by its words alone, waiting or not, in each form of the word leg; the bound counts the pieces of the reach: eight admitted pieces hold the word under the wider reach and two under today's, so that with the bound 7 today's reach has its two and the wider reach none, and with the bound 8 the wider reach has its eight" -> { (s,f) =>
      val form=stored(s)
      for((label,project,memory,byWords) <- forms.tail; (bound,reach,own,matched) <- List((8,WordReach.Every,8,8),(7,WordReach.Every,0,8),(7,WordReach.Embedded,2,2),(1,WordReach.Embedded,0,2))) {
        val filter=project.fold(none)(this.project); val sessions=inProject(f,project)
        val statement=retrieval(s,bounded(bound)).candidates(admission(s,"a",filter),reaching("wide",reach),form,VectorWay.Sessions)
        val clue=s"$label, the bound $bound, $reach"
        val rows=relations(s,statement,memory,"lexical","matched","ann","scored")
        assertEquals((wordIndexForm(s,statement,memory),rows("lexical").size,rows("matched").size,(rows("scored").toSet--rows("ann").toSet).size,rows("ann").size),(byWords,own,matched,own,window),clue)
        val found=fused(s,statement,memory)
        assertFused(found,expected(s,f,sessions,filter,"wide",reach,bound)._1,clue)
        if(own==0) assertEquals(found.filter(piece => f.added.published(piece.session) || piece.distance.isEmpty),Nil,s"$clue: no candidate by its words alone")
      }
    },
    "specified: unit W, W-4 (5): with equal dimensions in both spaces, the pieces of the waiting sessions, each nearer to the query than every embedded piece, are in no vector leg, through the index, exactly or under a scope, under either reach, and as candidates of the wider reach they have no vector and no distance; a piece of an embedded session whose search row is labelled with the second space has none either in the form piece, whatever its dimensions, and in the form text the vector that its reference names" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      assertEquals(f.added.space.embedding.dimensions,s.config.embedding.dimensions)
      val second=PostgresAdapter.stored(s.db,f.added.space)
      val nearest=oracle(s,"a").head.distance
      val waiting=s.db.transaction(c => Sql.rows(c,"SELECT ch.id FROM ch_chunks ch JOIN ch_sources src ON src.published=ch.generation WHERE src.id=ANY(?::uuid[])",literal(f.added.published))(uuid(_,1))).toSet
      assertEquals((waiting.size,count(s,s"SELECT count(*) FROM ch_search_chunks sc WHERE sc.session_id=ANY(?::uuid[]) AND sc.id=ANY(?::uuid[]) AND (${PostgresAdapter.vectorText(second,"sc")})::vector <=> '[1,0,0]'::vector < $nearest",literal(f.added.published),literal(waiting))),(8,8),"the waiting pieces, and those nearer than the nearest embedded admitted piece")
      if(form==StoredVector.Piece) assertEquals(count(s,s"SELECT count(*) FROM ch_search_chunks sc WHERE sc.id=ANY(?::uuid[]) AND vector_dims(sc.embedding)=${SearchPolicy.dimensions(s.config)}",literal(waiting++f.added.relabelled)),11,"their search rows hold a vector of the store's dimensions")
      val named=f.planted.rare++List(f.added.waiting,f.added.shared,f.added.aside,f.added.mixed)
      for(reach <- WordReach.values.toList; (label,built,way) <- List(("the index",admission(s,"a"),VectorWay.Index),("exactly",admission(s,"a"),VectorWay.Sessions),("a scope",admission(s,"a",none,Some(named)),VectorWay.Scope))) {
        val statement=module.candidates(built,reaching("wide",reach),form,way)
        val clue=s"$reach, $label"
        assertEquals((relations(s,statement,roomy,"ann")("ann").toSet.intersect(waiting++f.added.relabelled),read(s,statement,"SELECT count(*) FROM ann")(_.getInt(1))),(Set.empty[UUID],List(window)),clue)
        val candidates=read(s,statement,"SELECT id,embedding IS NULL,distance IS NULL FROM scored")(r => (uuid(r,1),r.getBoolean(2),r.getBoolean(3)))
        val (ofWaiting,labelled)=(candidates.filter(row => waiting(row._1)),candidates.filter(row => f.added.relabelled(row._1)))
        if(reach==WordReach.Embedded) assertEquals((ofWaiting,labelled),(Nil,Nil),clue) else {
          assertEquals((ofWaiting.size,ofWaiting.forall(row => row._2 && row._3)),(5,true),clue)
          assertEquals((labelled.size,labelled.forall(row => row._2 && row._3),labelled.forall(row => !row._2 && !row._3)),(2,form==StoredVector.Piece,form!=StoredVector.Piece),clue)
        }
      }
    },
    "specified: unit W, W-4 (6): an excluded word in the list of a waiting piece drops it under the wider reach: the waiting session is then represented by its next piece by words, and the ranks of the other candidates are numbered without the dropped one; in each form of the word leg" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      for((label,project,memory,byWords) <- forms) {
        val filter=project.fold(none)(this.project); val sessions=inProject(f,project)
        val statement=module.candidates(admission(s,"a",filter),reaching("wide",WordReach.Every,List("veto","the")),form,VectorWay.Sessions)
        val (wanted,every)=expected(s,f,sessions,filter,"wide",WordReach.Every,excluded=List("veto"))
        val found=fused(s,statement,memory)
        assertFused(found,wanted,label)
        val ofWaiting=every.filter(piece => piece.session==f.added.waiting && piece.holds).sortBy(piece => (-piece.lex,piece.ordinal))
        assertEquals((ofWaiting.map(_.dropped),found.map(_.id).contains(ofWaiting.head.id),read(s,statement,s"SELECT id FROM sessions WHERE session_id='${f.added.waiting}'::uuid",memory)(uuid(_,1))),(List(true,false,false),false,List(ofWaiting(1).id)),label)
        assertEquals((found.map(_.lr).sorted,found.flatMap(_.vr).sorted,wordIndexForm(s,statement,memory)),((1L to found.size).toList,(1L to found.count(_.vr.isDefined)).toList,byWords),s"$label: the ranks have no gap")
      }
    },
    "specified: unit W, W-4 (7), who may be found: under the wider reach, in each form of the word leg, the pieces that the leg reads and the candidates are those of the sessions that the fixture lists as the reader's, and no piece that holds the word more often than any of them is one when it is of a session of an owner the reader may not read, of a tombstone, of a session without a published generation, or of a staged, a retired or a replaced generation of an admitted session; nor a piece of an owner whose indexing is off, or of a session that the filter or the scope leaves out; the other owner finds its own waiting session and none of the reader's" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      // What is hidden holds the word in a list of the second space's profile, with a greater cover density than the
      // list of any piece of the reader's sessions has.
      assertEquals(f.added.hidden.keySet.size,6)
      for((kind,pieces) <- f.added.hidden)
        assertEquals(count(s,"""SELECT count(*) FROM ch_search_words w WHERE w.id=ANY(?::uuid[]) AND w.profile=?
          AND ts_rank_cd(w.words,websearch_to_tsquery('english','wide'))>(SELECT max(ts_rank_cd(own.words,websearch_to_tsquery('english','wide'))) FROM ch_search_words own WHERE own.session_id=ANY(?::uuid[]) AND NOT own.id=ANY(?::uuid[]))""",
          literal(pieces),f.added.space.profile,literal(f.admitted),literal(f.hiddenPieces)),2,kind)
      /** The pieces `matched` read and the candidates beside the vector leg's, for `reader` under `filter` and `scope` in `way`. */
      def compared(clue: String,reader: String,filter: SearchFilter,scope: Option[Iterable[UUID]],way: VectorWay,memory: String,byWords: Boolean,sessions: Set[UUID]): Unit = {
        val statement=module.candidates(admission(s,reader,filter,scope),reaching("wide",WordReach.Every),form,way)
        val holding=worded(s,sessions,"wide",Nil).filter(_.holds).map(_.id).toSet
        val rows=relations(s,statement,memory,"matched","lexical","scored","ann")
        assertEquals((wordIndexForm(s,statement,memory),rows("matched").toSet,rows("lexical").toSet,rows("scored").toSet--rows("ann").toSet--holding),(byWords,holding,holding,Set.empty[UUID]),clue)
        if(reader=="a") assertEquals((rows("scored").toSet++rows("matched").toSet).intersect(f.hiddenPieces),Set.empty[UUID],s"$clue: a piece that no search of the reader may find")
      }
      val everything=f.admitted.toList++f.planted.hidden++f.planted.extra++List(f.added.unread,f.added.gone,f.added.unpublished)
      val ofRare=inProject(f,Some("rare"))
      for((label,project,memory,byWords) <- forms) compared(label,"a",project.fold(none)(this.project),None,VectorWay.Sessions,memory,byWords,inProject(f,project))
      compared("the walk","a",none,None,VectorWay.Index,roomy,true,f.admitted)
      for((memory,byWords) <- List(roomy -> false,tight -> true)) {
        // The filter leaves a session out; the scope does; both do.
        compared(s"narrow, $memory","a",project("narrow"),None,VectorWay.Sessions,memory,byWords,inProject(f,Some("narrow")))
        compared(s"a scope of every session, $memory","a",none,Some(everything),VectorWay.Scope,memory,true,f.admitted)
        compared(s"a scope of the waiting session and of the hidden ones, $memory","a",none,Some(f.planted.rare++List(f.added.waiting,f.added.unread,f.added.gone,f.added.unpublished)),VectorWay.Scope,memory,byWords,f.planted.rare.toSet+f.added.waiting)
        compared(s"a scope and a filter, $memory","a",rare,Some(f.planted.narrow++f.planted.rare++List(f.added.aside,f.added.shared,f.added.unread)),VectorWay.Scope,memory,byWords,f.planted.rare.toSet+f.added.shared)
        // The other owner: its own sessions, the waiting one among them, and none of the reader's.
        compared(s"the other owner, $memory","c",rare,None,VectorWay.Sessions,memory,byWords,Set(f.added.unread))
      }
      // The owner whose indexing is off: its waiting session, and its embedded ones, are no longer the reader's.
      s.chooseIndexing("b",false)
      try for((label,project,memory,byWords) <- forms) compared(s"b's indexing off, $label","a",project.fold(none)(this.project),None,VectorWay.Sessions,memory,byWords,inProject(f,project)--f.planted.twin-f.added.shared)
      finally s.chooseIndexing("b",true)
      compared("b's indexing on again","a",rare,None,VectorWay.Sessions,roomy,false,ofRare)
    },
    "specified: unit W, W-2: under the wider reach each form of the word leg reads as it does under today's: the word index form reads the lists through the word index alone under a hashed membership and the limit, with reached never executed; the read through both indexes intersects the two indexes inside the fence over the admitted sessions and joins admitted by a full hash or merge join; planned with values and generic; no word of the text stands in the statement" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      for((label,project,memory,byWords) <- forms; generic <- List(false,true)) {
        val statement=module.candidates(admission(s,"a",project.fold(none)(this.project)),reaching("wide",WordReach.Every,List("veto")),form,VectorWay.Sessions)
        assert(!statement.sql.contains("wide") && !statement.sql.contains("veto"),statement.sql)
        val executed=plan(s,statement,everything,generic,memory)
        def described: String = s"$label, generic $generic\n$executed"
        decidedOnce(executed,ofReader,label)
        val placed=RankedSearches.placed(executed)
        val (matched,reached)=(of(placed,"matched"),of(placed,"reached"))
        assertEquals(matched.find(node => str(node,"Subplan Name")=="CTE matched").map(str(_,"Node Type")),Some("Limit"),described)
        val root=reached.find(node => str(node,"Subplan Name")=="CTE reached").getOrElse(fail(described))
        def listIndexes(nodes: List[Json],ran: Boolean): Set[String] = nodes.filter(node => str(node,"Index Name").startsWith("ch_search_words") && (loops(node)>0)==ran).map(str(_,"Index Name")).toSet
        if(byWords) {
          assertEquals((listIndexes(matched,true),listIndexes(matched,false),loops(root)),(Set(Database.wordIndex),Set("ch_search_words_pkey"),0L),described)
          assert(matched.exists(node => str(node,"Filter").contains("hashed SubPlan") && loops(node)>0),s"the membership is hashed\n$described")
        } else {
          assertEquals((listIndexes(matched,true),listIndexes(matched,false),loops(root)),(Set("ch_search_words_pkey"),Set(Database.wordIndex),1L),described)
          val both=reached.find(node => str(node,"Node Type")=="BitmapAnd").getOrElse(fail(described))
          assertEquals(inputs(both).map(str(_,"Index Name")).toSet,Set(Database.wordIndex,Database.placeIndex),described)
          val joins=reached.filter(node => str(node,"Node Type").contains("Join") || str(node,"Node Type")=="Nested Loop").map(node => (str(node,"Node Type"),str(node,"Join Type")))
          assert(joins==List(("Hash Join","Full")) || joins==List(("Merge Join","Full")),s"$joins\n$described")
          // The lists of the admitted sessions that hold the word: the eight of their published generations, and the
          // six of the waiting session's staged, retired and replaced generations, which matched then leaves out.
          // No list of a session that is not admitted is among them.
          assertEquals((RankedSearches.returned(root),matched.find(node => str(node,"Subplan Name")=="CTE matched").map(RankedSearches.returned)),(14L,Some(8L)),described)
        }
      }
    },
    // ---- The correction round of the reach (unit W, ruling 3 of 2026-12-08, on the two findings of the review) ----
    "specified: unit W, ruling 3, finding 1 (a), W-4 (1) as narrowed: for a word that at most a window of admitted pieces hold, every candidate of today's reach is a candidate of the wider reach with the vector rank and the distance it has under today's; its lexical rank is its place among all candidates, those of the wider reach alone included: today's rank where none of them precedes it by its words (calm), and later by the number of them that precede it otherwise (wide); its score is, as the store divides, the sum of the reciprocals of the two ranks, lower than today's for an embedded match that one precedes and today's for every other; the waiting session stands on the page where the score of its best piece by words places it; in each form of the word leg, by the model" -> { (s,f) =>
      val module=retrieval(s)
      for(word <- List("wide","calm"); (label,project,memory,byWords) <- forms) {
        val filter=project.fold(none)(this.project); val sessions=inProject(f,project)
        val clue=s"$word, $label"
        val today=answer(s,f,module,sessions,filter,word,WordReach.Embedded,memory,s"$clue, today's reach")
        val wider=answer(s,f,module,sessions,filter,word,WordReach.Every,memory,s"$clue, the wider reach")
        assertEquals((wordIndexForm(s,wider.statement,memory),wider.every.count(_.holds)<=window),(byWords,true),clue)
        val (added,lost)=assertBetween(today,wider,clue)
        assertEquals(lost,Nil,s"$clue: every candidate of today's reach is one of the wider reach")
        assert(added.exists(piece => piece.session==f.added.waiting && piece.distance.isEmpty),s"$clue: a piece of the waiting session is a candidate of the wider reach alone")
        // The embedded matches: today's candidates with lexical credit, and how many candidates of the wider reach
        // alone precede each by their words, both by the model.
        val credit=credits(wider.every); val order=lexicalOrder(wider.every)
        val matches=today.wanted.filter(piece => credit(piece.id)>0)
        val preceding=matches.map(piece => piece.id -> added.count(other => order.lt(other.id,piece.id)).toLong).toMap
        assertEquals((matches.nonEmpty,matches.map(piece => preceding(piece.id)>0).distinct),(true,List(word=="wide")),s"$clue: of wide a candidate of the wider reach alone precedes each embedded match by its words, of calm none does")
        val (was,is)=(today.rows.map(piece => piece.id -> piece).toMap,wider.rows.map(piece => piece.id -> piece).toMap)
        for(piece <- matches) {
          assertEquals((is(piece.id).vr,is(piece.id).distance,is(piece.id).lr),(was(piece.id).vr,was(piece.id).distance,piece.lr+preceding(piece.id)),s"$clue: the embedded match ${piece.id}")
          assertEquals((is(piece.id).score<was(piece.id).score,is(piece.id).score==was(piece.id).score),(preceding(piece.id)>0,preceding(piece.id)==0),s"$clue: the score of the embedded match ${piece.id}")
        }
        // A candidate of today's reach without lexical credit: its score is its vector part, under either reach.
        assertEquals(today.rows.filter(piece => credit(piece.id)==0).filterNot(piece => is(piece.id).score==piece.score).map(_.id),Nil,s"$clue: the candidates without lexical credit whose score differs between the reaches")
        // The page of sessions, as the agents' door orders one: by the score, then by the session.
        val (shown,wantedPage)=(page(s,wider.statement,memory),pageOf(wider.wanted,wider.every))
        assertPage(shown,wantedPage,s"$clue: the page of the wider reach")
        assertPage(page(s,today.statement,memory),pageOf(today.wanted,today.every),s"$clue: the page of today's reach")
        val ofWaiting=wider.every.filter(piece => piece.session==f.added.waiting && piece.holds).sortBy(piece => (-piece.lex,piece.ordinal)).head.id
        val place=wantedPage.indexWhere(_._1==f.added.waiting)
        assert(place>=0,s"$clue: the model's page has the waiting session")
        assertEquals((shown(place)._1,shown(place)._2,page(s,today.statement,memory).exists(_._1==f.added.waiting)),(f.added.waiting,ofWaiting,false),s"$clue: the waiting session at place ${place+1} of the page, by its best piece by words")
        println(s"UNIT W ROUND 1, finding 1 (a), form $form, $clue: ${matches.map(piece => s"the embedded match ${piece.id}: lr ${was(piece.id).lr} -> ${is(piece.id).lr} (${preceding(piece.id)} before it), vr ${was(piece.id).vr.get} -> ${is(piece.id).vr.get}, score ${was(piece.id).score} -> ${is(piece.id).score}").mkString("; ")}; the waiting session at place ${place+1} of the page, score ${shown(place)._3}")
      }
    },
    "specified: unit W, ruling 3, finding 1 (b): the order of two embedded candidates differs between the reaches where candidates of the wider reach alone stand between or before them by their words: for wide an embedded match stands before the nearest embedded candidate under today's reach and after it under the wider reach; the embedded candidates stand in the model's order of scores under each reach, in each form of the word leg" -> { (s,f) =>
      val module=retrieval(s)
      for((label,project,memory,byWords) <- forms) {
        val filter=project.fold(none)(this.project); val sessions=inProject(f,project)
        val today=answer(s,f,module,sessions,filter,"wide",WordReach.Embedded,memory,s"$label, today's reach")
        val wider=answer(s,f,module,sessions,filter,"wide",WordReach.Every,memory,s"$label, the wider reach")
        assertEquals(wordIndexForm(s,wider.statement,memory),byWords,label)
        // The candidates of both reaches: every candidate of today's reach, all embedded.
        val both=today.wanted.map(_.id).toSet.intersect(wider.wanted.map(_.id).toSet)
        assertEquals((both.size,today.wanted.forall(_.distance.isDefined)),(today.wanted.size,true),label)
        val ties=tie(wider.every)
        def ordered(of: Answer): List[UUID] = read(s,of.statement,"SELECT id FROM scored ORDER BY score DESC,session_id,ordinal,id",memory)(uuid(_,1)).filter(both)
        def modelled(of: Answer): List[UUID] = of.wanted.filter(piece => both(piece.id)).sortBy(piece => (-piece.score,ties(piece.id))).map(_.id)
        val (before,after)=(ordered(today),ordered(wider))
        assertEquals(before,modelled(today),s"$label: the order of the embedded candidates under today's reach")
        assertEquals(after,modelled(wider),s"$label: the order of the embedded candidates under the wider reach")
        // By the model: the embedded matches that stand before the nearest embedded candidate today and after it
        // under the wider reach.
        val credit=credits(wider.every)
        def score(of: Answer,id: UUID): Double = of.wanted.find(_.id==id).get.score
        val nearest=today.wanted.find(_.vr.contains(1L)).get.id
        val turned=today.wanted.map(_.id).filter(id => credit(id)>0 && score(today,id)>score(today,nearest) && score(wider,id)<score(wider,nearest))
        assert(turned.nonEmpty && credit(nearest)==0,s"$label: the model has an embedded match whose order with the nearest embedded candidate differs between the reaches")
        for(id <- turned) assertEquals((before.indexOf(id)<before.indexOf(nearest),after.indexOf(id)<after.indexOf(nearest)),(true,false),s"$label: the embedded match $id and the nearest embedded candidate $nearest")
        val places=before.zipWithIndex.toMap
        println(s"UNIT W ROUND 1, finding 1 (b), form $form, $label: ${turned.map(id => s"the embedded match $id at place ${before.indexOf(id)+1} under today's reach and ${after.indexOf(id)+1} under the wider, the nearest embedded candidate at ${before.indexOf(nearest)+1} and ${after.indexOf(nearest)+1}").mkString("; ")}; ${after.zipWithIndex.count((id,place) => places(id)!=place)} of ${both.size} embedded candidates stand at another place")
      }
    },
    "specified: unit W, ruling 3, finding 1, more matches than a window: where more than a window of admitted pieces hold the text under the bound, the 1,000 best by words of the wider reach hold pieces of that reach alone (waiting ones, in no vector leg) in the place of as many embedded matches, which are then candidates of today's reach alone where the vector leg has them not; an embedded candidate farther from the query than such a one has an earlier vector rank under the wider reach, and its distance; every candidate of both reaches has the lexical rank and the vector rank that today's and the candidates of one reach alone that precede it give; in each form of the word leg, by the model" -> { (s,f) =>
      val module=retrieval(s)
      for((label,project,memory,byWords) <- forms.tail) {
        val filter=project.fold(none)(this.project); val sessions=inProject(f,project)
        val text="wide or needle"
        val today=answer(s,f,module,sessions,filter,text,WordReach.Embedded,memory,s"$label, today's reach")
        val wider=answer(s,f,module,sessions,filter,text,WordReach.Every,memory,s"$label, the wider reach")
        val holding=wider.every.count(_.holds)
        assertEquals((wordIndexForm(s,wider.statement,memory),holding>window,holding<=LexicalRanking.production.hybridPieces),(byWords,true,true),s"$label: $holding pieces hold the text")
        val (added,lost)=assertBetween(today,wider,label)
        val credit=credits(wider.every)
        // By the model: the embedded matches that the wider reach has not, each outside the vector leg, and as many
        // candidates of the wider reach alone, each a piece that the fixture publishes or labels under the second space.
        assert(lost.nonEmpty && lost.forall(piece => credit(piece.id)>0 && piece.vr.exists(_>window)),s"$label: ${lost.size} embedded matches are candidates of today's reach alone")
        assertEquals((added.size,added.count(_.distance.isEmpty)>0,added.forall(piece => f.added.published(piece.session) || f.added.relabelled(piece.id))),(lost.size,true,true),s"$label: the candidates of the wider reach alone")
        assertEquals(wider.rows.map(_.id).toSet.intersect(lost.map(_.id).toSet),Set.empty[UUID],label)
        // By the model: the candidates of both reaches whose vector rank is earlier under the wider reach.
        val (was,is)=(today.rows.map(piece => piece.id -> piece).toMap,wider.rows.map(piece => piece.id -> piece).toMap)
        val earlier=today.wanted.filter(piece => wider.wanted.exists(other => other.id==piece.id && other.vr.get<piece.vr.get))
        assert(earlier.nonEmpty,s"$label: the model has a candidate of both reaches with an earlier vector rank under the wider reach")
        for(piece <- earlier) assertEquals((is(piece.id).vr.get<was(piece.id).vr.get,is(piece.id).distance),(true,was(piece.id).distance),s"$label: the candidate ${piece.id}")
        println(s"UNIT W ROUND 1, finding 1, more matches than a window, form $form, $label: $holding pieces hold the text; ${lost.size} embedded matches are candidates of today's reach alone (vr ${lost.flatMap(_.vr).sorted.mkString(",")}); ${added.size} candidates of the wider reach alone, ${added.count(_.distance.isEmpty)} without a vector; ${earlier.size} candidates have an earlier vector rank under the wider reach, the first: ${earlier.sortBy(_.vr).headOption.map(piece => s"${piece.id} vr ${was(piece.id).vr.get} -> ${is(piece.id).vr.get}, lr ${was(piece.id).lr} -> ${is(piece.id).lr}, score ${was(piece.id).score} -> ${is(piece.id).score}").mkString}; a higher score under the wider reach: ${today.rows.count(piece => is.get(piece.id).exists(_.score>piece.score))}")
      }
    },
    "specified: unit W, ruling 3, finding 1, where the reaches agree (OR.R37's condition, of the retrieval): for a text under the bound that no admitted piece without a vector of the store's space holds, the wider reach gives the candidates of today's reach, each with today's ranks, distance and score, and the same page; also where the vector leg has fewer rows than a window, where today's reach reads no list and the wider reach reads them; in each form of the word leg" -> { (s,f) =>
      val module=retrieval(s)
      val reads=forms.map((label,project,memory,byWords) => ("trio",label,project,memory,byWords,3,3))++List(("tenth","narrow, 64 MB",Some("narrow"),roomy,false,0,90),("tenth","narrow, 4 MB",Some("narrow"),tight,true,0,90))
      for((word,label,project,memory,byWords,lists,listsWider) <- reads) {
        val filter=project.fold(none)(this.project); val sessions=inProject(f,project)
        val clue=s"$word, $label"
        val today=answer(s,f,module,sessions,filter,word,WordReach.Embedded,memory,s"$clue, today's reach")
        val wider=answer(s,f,module,sessions,filter,word,WordReach.Every,memory,s"$clue, the wider reach")
        // The condition, by the fixture's rows: of the admitted pieces without a vector of the store's space (the
        // waiting sessions' and the pieces labelled with the second space) none holds the word; some piece does.
        val without=wider.every.filter(piece => f.added.published(piece.session) || f.added.relabelled(piece.id))
        assertEquals((without.nonEmpty,without.count(_.holds),wider.every.count(_.holds)),(true,0,listsWider.max(lists)),clue)
        assertEquals((wordIndexForm(s,wider.statement,memory),relations(s,today.statement,memory,"matched")("matched").size,relations(s,wider.statement,memory,"matched")("matched").size),(byWords,lists,listsWider),s"$clue: the form, and the lists that each reach reads")
        assertEquals(wider.rows,today.rows,s"$clue: the candidates, their ranks, distances and scores")
        assertEquals(assertBetween(today,wider,clue),(Nil,Nil),clue)
        assertEquals(page(s,wider.statement,memory),page(s,today.statement,memory),s"$clue: the page")
        assertPage(page(s,wider.statement,memory),pageOf(wider.wanted,wider.every),s"$clue: the page")
      }
    },
    "specified: unit W, ruling 3, finding 2, OR.R52 as narrowed: a candidate without a vector is scored by its lexical part alone, which is the reciprocal of 60 and its lexical rank where it has lexical credit and 0 where it has none: for a text of a negated term alone, and for one of a word or a negated term, a piece of a waiting session whose list satisfies the text without a word of it stays a candidate, has no distance, a lexical rank and the score 0 exactly, and stands after every candidate with a positive score; its session stands on the page by its best piece, the last where no piece of it has credit; by the model" -> { (s,f) =>
      val module=retrieval(s)
      val filter=project("narrow"); val sessions=inProject(f,Some("narrow"))
      for((text,credited) <- List("-absent" -> 0,"wide or -absent" -> 1); memory <- List(roomy,tight)) {
        val clue=s"$text, $memory"
        val today=answer(s,f,module,sessions,filter,text,WordReach.Embedded,memory,s"$clue, today's reach")
        val wider=answer(s,f,module,sessions,filter,text,WordReach.Every,memory,s"$clue, the wider reach")
        // A text without an indexable part: the word index form, whatever the working memory; the vector leg has
        // every embedded piece of the filter, fewer than a window.
        assertEquals((wordIndexForm(s,wider.statement,memory),relations(s,wider.statement,memory,"ann")("ann").size),(true,900),clue)
        // The fixture's rows: both pieces of the waiting session satisfy the text; `credited` of them hold a word of it.
        val credit=credits(wider.every)
        val ofAside=wider.every.filter(_.session==f.added.aside)
        val uncredited=ofAside.filter(piece => credit(piece.id)==0).map(_.id).toSet
        assertEquals((ofAside.size,ofAside.count(_.holds),ofAside.size-uncredited.size,today.rows.count(_.session==f.added.aside)),(2,2,credited,0),clue)
        // The candidates in the order of their scores, each with its credit, whether its score is 0 as the store
        // has it, whether it has no distance, and its lexical rank.
        val scores=read(s,wider.statement,"SELECT id,lex,score=0,distance IS NULL,lr FROM scored ORDER BY score DESC,session_id,ordinal,id",memory)(r => (uuid(r,1),r.getDouble(2),r.getBoolean(3),r.getBoolean(4),r.getLong(5)))
        val (positive,rest)=scores.span(row => !row._3)
        assertEquals((rest.map(_._1).toSet,rest.forall(row => row._2==0.0 && row._3 && row._4),positive.size),(uncredited,true,wider.wanted.size-uncredited.size),s"$clue: the candidates without a vector and without lexical credit have the score 0 and stand after every candidate with a positive score")
        assertEquals(wider.rows.filter(piece => uncredited(piece.id)).map(piece => (piece.distance,piece.score)),uncredited.toList.map(_ => (None,0.0)),clue)
        // The page: the waiting session by its best piece: the piece with credit where it has one, else the last.
        val (shown,wantedPage)=(page(s,wider.statement,memory),pageOf(wider.wanted,wider.every))
        assertPage(shown,wantedPage,s"$clue: the page")
        val place=shown.indexWhere(_._1==f.added.aside)
        assertEquals((shown.size,place==shown.size-1,shown(place)._3==0.0,uncredited(shown(place)._2)),(4,credited==0,credited==0,credited==0),s"$clue: the waiting session on the page")
        println(s"UNIT W ROUND 1, finding 2, form $form, $clue: ${rest.map(row => s"the candidate ${row._1}: lex ${row._2}, lr ${row._5}, no distance ${row._4}, score 0 ${row._3} (the reciprocal of its lexical rank were ${1.0/(SearchPolicy.reciprocalRankConstant+row._5)})").mkString("; ")}; ${positive.size} candidates with a positive score before them, the least ${wider.rows.filterNot(piece => uncredited(piece.id)).map(_.score).min}; the waiting session at place ${place+1} of ${shown.size} of the page, score ${shown(place)._3}")
      }
    },
    // ---- The addition from the runs of deliberate faults (unit W, ruling 5 of 2026-12-08) ----
    "specified: unit W, ruling 5 (ii): under the wider reach a piece that both legs give is one candidate: for a text that embedded pieces of the vector leg and waiting pieces hold, each embedded piece that the vector leg and the word leg both give stands once among the candidates, with the vector rank, the lexical rank and the score that the model gives it, and the candidates number the rows of the two legs less the pieces of both; where the vector leg is a window and where it is shorter, in each form of the word leg" -> { (s,f) =>
      val module=retrieval(s)
      val text="wide or tenth"
      val reads=forms.tail.map((label,project,memory,byWords) => (label,project,memory,byWords,window))++List(("narrow, 64 MB",Some("narrow"),roomy,false,900),("narrow, 4 MB",Some("narrow"),tight,true,900))
      for((label,project,memory,byWords,nearest) <- reads) {
        val filter=project.fold(none)(this.project); val sessions=inProject(f,project)
        val wider=answer(s,f,module,sessions,filter,text,WordReach.Every,memory,s"$label, the wider reach")
        val credit=credits(wider.every)
        // By the model: every piece that holds the text is the word leg's (at most a window hold it), the waiting
        // ones among them; the pieces of both legs are the candidates with credit that the vector leg has, which
        // are those with a vector rank within the leg's rows (a candidate of the word leg alone is farther).
        val holding=wider.every.filter(_.holds).map(_.id).toSet
        val ofBoth=wider.wanted.filter(piece => credit(piece.id)>0 && piece.vr.exists(_<=nearest)).map(_.id).toSet
        assert(holding.size<=window && ofBoth.nonEmpty && wider.wanted.exists(piece => credit(piece.id)>0 && piece.distance.isEmpty),s"$label: ${holding.size} pieces hold the text, ${ofBoth.size} of them in the vector leg")
        // The statement: the rows of each leg, and how often each piece stands among the candidates.
        val rows=relations(s,wider.statement,memory,"ann","lexical")
        val counted=read(s,wider.statement,"SELECT id,count(*) FROM scored GROUP BY id",memory)(r => uuid(r,1) -> r.getInt(2)).toMap
        assertEquals((wordIndexForm(s,wider.statement,memory),rows("ann").size,rows("lexical").toSet,rows("ann").toSet.intersect(rows("lexical").toSet)),(byWords,nearest,holding,ofBoth),s"$label: the form, the vector leg's rows, the word leg's rows and the pieces of both legs")
        assertEquals((counted.filter((_,times) => times!=1),counted.size,counted.keySet),(Map.empty[UUID,Int],rows("ann").size+rows("lexical").size-ofBoth.size,wider.wanted.map(_.id).toSet),s"$label: each piece is one candidate")
        // Each piece of both legs, as the model has it: a vector rank, a lexical rank among the pieces with credit, a
        // score of both parts.
        val k=SearchPolicy.reciprocalRankConstant
        for(piece <- wider.rows if ofBoth(piece.id)) assertEqualsDouble(piece.score,1.0/(k+piece.lr)+1.0/(k+piece.vr.get),1e-12,s"$label: the piece ${piece.id} of both legs")
        assertEquals(wider.rows.filter(piece => ofBoth(piece.id)).map(_.lr).max<=holding.size,true,s"$label: the lexical ranks of the pieces of both legs are among those of the pieces that hold the text")
        println(s"UNIT W ROUND 1, ruling 5 (ii), form $form, $label: ${rows("ann").size} rows of the vector leg, ${rows("lexical").size} of the word leg, ${ofBoth.size} pieces of both, ${counted.size} candidates, ${wider.wanted.count(_.distance.isEmpty)} without a vector")
      }
    },
    "unit MF (the medium filter), rulings 3 and 5, sessions of another space: the number that a publication under another embedding space recorded is not added to the gate's sum, as none of its pieces is counted: with 100,000 pieces recorded for each of the three sessions that wait, and their 300 pieces for each session of narrow and of rare, the gate holds under narrow at its 900 pieces and not at 899, and under rare at the 9,000 recorded pieces of its 30 sessions and not at 8,999; the count under rare is 9,003: the session whose rows are partly relabelled has no recorded number and adds nothing, and three of its six rows are counted" -> { (s,f) =>
      val form=stored(s)
      def row(filter: SearchFilter,gate: Int): (Long,Boolean) = countRow(s,retrieval(s,budget=SemanticLegBudget.production.copy(gatePieces=gate)).count(admission(s,"a",filter),form))
      assertEquals((admittedRows(s,admission(s,"a",project("narrow"))).keySet,admittedRows(s,admission(s,"a",project("rare"))).keySet),
        (f.planted.narrow.toSet+f.added.aside,f.planted.rare.toSet++Set(f.added.waiting,f.added.shared,f.added.mixed)),"the fixture: the sessions of the two projects")
      recording(s,f.added.published,100000) { recording(s,f.planted.narrow++f.planted.rare,300) {
        assertEquals((row(project("narrow"),900),row(project("narrow"),899)),((900L,true),(900L,false)))
        assertEquals((row(project("rare"),9000),row(project("rare"),8999)),((9003L,true),(9003L,false)))
      }}
    }
  )

  // ---- The many small sessions (unit MF, ruling 3: the gate of the count asks for the recorded pieces) ----

  /** More sessions than the 1,000 by which the count's gate judged a filter before ruling 3, of so few pieces each
    * that all of them together are within the product's exact bound. */
  private val smallSessions=1001
  private val smallPieces=21
  /** [[smallSessions]] sessions of owner `a` in the project `small`, [[smallPieces]] pieces each, and nothing else,
    * planted by SQL as [[PieceArchive.plant]] plants its groups: the pieces on a spiral around the query's vector,
    * in the order of their sessions and places, each with a text of its own; a search row of the form `text`
    * written without a vector; a thousand places a transaction. No generation has a row of
    * `ch_generation_lineage`: no publication recorded a number of pieces here. Returns the sessions. */
  private def small(s: PostgresStore): List[UUID] = {
    val base=Fixtures.snapshot()
    val metadata=Wire.encode(Metadata.codecJson,base.metadata.copy(tags=Nil)).noSpaces
    val source=Wire.encode(SourceIdentity.codecJson,base.source).noSpaces
    val chunk=Wire.encode(Chunk.codecJson,Chunk(new UUID(0,0),new UUID(0,0),"","",Nil,Nil,0.0)).noSpaces
    val total=smallSessions*smallPieces
    val (gap,atOnce)=(2000,1000L)
    s.db.transaction { c =>
      Sql.exec(c,s"""CREATE TABLE piece_small AS SELECT n,o,place,md5('piece-small-source-'||n)::uuid AS sid,md5('piece-small-generation-'||n)::uuid AS gid,md5('piece-small-chunk-'||place)::uuid AS cid,
          ${1.3/math.sqrt(total.toDouble+gap)}*sqrt(place+$gap) AS theta,place*2.399 AS turn
        FROM (SELECT n,o,row_number() OVER(ORDER BY n,o) AS place FROM generate_series(0,${smallSessions-1}) n CROSS JOIN generate_series(0,${smallPieces-1}) o) numbered""")
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision,published,tombstone) SELECT DISTINCT sid,'a','piece-small-'||n,1,gid,false FROM piece_small")
      Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT DISTINCT sid,1,'{}'::jsonb FROM piece_small")
      Sql.exec(c,"""INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count)
        SELECT DISTINCT sid,1,jsonb_set(jsonb_set(?::jsonb,'{title}',to_jsonb('small '||n)),'{project}',to_jsonb('small'::text)),?::jsonb,'Quiescent',false,1 FROM piece_small""",metadata,source)
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,retired) SELECT DISTINCT gid,sid,1,?,'ContextAwareProblems',false FROM piece_small",s.config.profile)
    }
    val served=form match { case SpaceForm.Text => "NULL::vector"; case SpaceForm.Piece => "ch.embedding" }
    try (1L to total.toLong by atOnce).foreach { from =>
      s.db.transaction { c =>
        Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
          SELECT cid,gid,?::jsonb||jsonb_build_object('id',cid,'sessionId',sid,'text','needle small '||place),''::tsvector,ARRAY[cos(theta),sin(theta)*cos(turn),sin(theta)*sin(turn)]::vector,o FROM piece_small WHERE place>=? AND place<? ORDER BY place""",chunk,from,from+atOnce)
        Sql.exec(c,s"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,$served,ch.ordinal FROM piece_small f JOIN ch_chunks ch ON ch.id=f.cid JOIN ch_generations g ON g.id=ch.generation WHERE f.place>=? AND f.place<? ORDER BY f.place",from,from+atOnce)
        PostgresAdapter.settled(c,s.config)
      }
    } finally s.db.transaction { c => Sql.exec(c,"DROP TABLE IF EXISTS piece_small"); () }
    s.db.transaction { c =>
      Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1))
      Sql.exec(c,"ANALYZE")
    }
    val sessions=s.db.transaction(c => Sql.rows(c,"SELECT id FROM ch_sources WHERE source_key LIKE 'piece-small-%' ORDER BY id")(uuid(_,1)))
    assertEquals((sessions.size,count(s,"SELECT count(*) FROM ch_search_chunks"),count(s,"SELECT count(*) FROM ch_search_words"),count(s,"SELECT count(*) FROM ch_generation_lineage")),(smallSessions,total,total,0))
    sessions
  }
  /** A count's row, as a read takes it: the pieces counted, and what the statement says of its gate. */
  private def countRow(s: PostgresStore,statement: SearchStatement): (Long,Boolean) = s.db.transaction(c => Sql.one(c,statement.sql,statement.args*)(r => (r.getLong(1),r.getBoolean(2))).get)
  /** `work`, while the published generation of each of `sessions` has a row of `ch_generation_lineage` that says
    * `pieces` pieces, as a publication records the number of its generation's pieces (PassageStorage.writeLineage);
    * the rows are taken out afterwards. The table's statistics are taken with the rows and without them. */
  private def recording[A](s: PostgresStore,sessions: Iterable[UUID],pieces: Long)(work: => A): A = {
    s.db.transaction { c =>
      assertEquals(Sql.exec(c,"INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) SELECT s.published,NULL,NULL,NULL,? FROM ch_sources s WHERE s.id=ANY(?::uuid[])",pieces,literal(sessions)),sessions.size)
      Sql.exec(c,"ANALYZE ch_generation_lineage")
    }
    try work finally s.db.transaction { c =>
      Sql.exec(c,"DELETE FROM ch_generation_lineage l USING ch_sources s WHERE l.generation=s.published AND s.id=ANY(?::uuid[])",literal(sessions))
      Sql.exec(c,"ANALYZE ch_generation_lineage"); ()
    }
  }

  cases("the many small sessions",small)(
    "unit MF (the medium filter), ruling 3, many small sessions: a filter that admits more than 1,000 sessions whose pieces are within the product's exact bound, here 1,001 sessions of 21 pieces under one project, each with the number of its pieces recorded, is counted whole and ranked exactly, with no walk of a vector index; its leg is the 1,000 nearest admitted pieces in the order of distance, session, place and id" -> { (s,f) => reading(s) { reads =>
      val built=admission(s,"a",project("small"))
      val every=oracle(s,"a",project("small"))
      assertEquals((admittedRows(s,built).keySet,every.size,every.map(_.session).toSet),(f.toSet,smallSessions*smallPieces,f.toSet),"the fixture")
      recording(s,f,smallPieces) {
        assertEquals(countRow(s,retrieval(s).count(built,stored(s))),((smallSessions*smallPieces).toLong,true),"the count's row under the product's budget")
        val (sent,leg)=reads.sent(SemanticLegBudget.production,built,semantic)
        assertEquals(sent,List("count","Sessions"))
        assertEquals(leg,Right(every.take(window)))
      }
    }},
    "unit MF (the medium filter), ruling 3, the gate stops: where the publications of the same 1,001 sessions recorded 1,000 pieces each, the count's gate reads the admitted relation as far as the session that takes the sum of the recorded numbers past the product's 125,000 and no farther, at most 127 sessions in one scan; the count then stops at 20,001 and the set is walked; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) => reading(s) { reads =>
      val form=stored(s); val module=retrieval(s)
      val built=admission(s,"a",project("small"))
      val said=1000
      // The sessions whose numbers take the sum past the bound, and the one that the window's node reads ahead.
      val needed=SemanticLegBudget.production.exactScanChunks/said+1+1
      assertEquals((admittedRows(s,built).size,needed),(smallSessions,127),"the fixture")
      recording(s,f,said) {
        assertEquals(countRow(s,module.count(built,form)),(ponygirls.retrieval.CandidatePolicy.exactScanChunks+1L,false),"the count's row under the product's budget")
        val (sent,leg)=reads.sent(SemanticLegBudget.production,built,semantic)
        assertEquals((sent,leg.map(_.size)),(List("count","Index"),Right(window)))
        for((generic,memory) <- kinds) {
          val label=s"generic $generic, $memory"
          val executed=plan(s,module.count(built,form),"",generic,memory)
          val read=of(RankedSearches.placed(executed),"gate").filter(node => str(node,"CTE Name")=="admitted")
          assertEquals(read.map(loops),List(1L),s"$label: the gate reads admitted by one scan, executed once\n$executed")
          assert(read.forall(node => num(node,"Actual Rows")<=needed),s"$label: the gate's scan of admitted returned ${read.map(node => num(node,"Actual Rows")).mkString(", ")} of the $smallSessions sessions, more than $needed\n$executed")
        }
      }
    }},
    "unit MF (the medium filter), rulings 4 and 5, the gate's plan where numbers are recorded: of each admitted session whose number the gate adds it reads the published generation's row by its key, the space of that generation's profile as the count reads it of a search row, and the recorded number by the generation's key, and no search row; a count that follows a walk ends its gate with the first session that it reads, whatever is recorded; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val built=admission(s,"a",project("small"))
      val said=1000
      // The sessions whose numbers the gate adds: as many as take the sum past its number.
      val added=SemanticLegBudget.production.gatePieces/said+1L
      def gate(executed: String): List[Json] = of(RankedSearches.placed(executed),"gate")
      def summed(executed: String): List[(Long,Long)] = gate(executed).filter(node => str(node,"Node Type")=="WindowAgg").map(node => (loops(node),num(node,"Actual Rows")))
      /** How a plan reads the space of a profile: the kind of its scan and what the scan tests, without the name of
        * the row whose profile it is and the number of a parameter. */
      def spaceTest(node: Json): (String,String,String) = {
        def bare(text: String): String = text.replace("pg.profile","row.profile").replace("ch.profile","row.profile").replaceAll("\\$[0-9]+","\\$n")
        (str(node,"Node Type"),bare(str(node,"Index Cond")),bare(str(node,"Filter")))
      }
      // The statement as the product sends it, for the unit's record.
      println(s"UNIT MF, ruling 5, the count's statement, form $form, under a filter by a project and the product's budget:\n${module.count(built,form).sql}\nits arguments: ${module.count(built,form).args.mkString(", ")}")
      recording(s,f,said) {
        for((generic,memory) <- kinds) {
          val label=s"generic $generic, $memory"
          val executed=plan(s,module.count(built,form),"",generic,memory)
          def described: String = s"$label\n$executed"
          assertEquals(summed(executed),List((1L,added)),described)
          val generation=gateGenerations(executed,smallSessions,label)
          assertEquals((str(generation,"Node Type"),str(generation,"Index Name"),str(generation,"Index Cond"),loops(generation)),("Index Scan","ch_generations_pkey","(id = t.published)",added),described)
          assertEquals(gate(executed).filter(node => str(node,"Relation Name")=="ch_generation_lineage").map(node => (str(node,"Node Type"),str(node,"Index Name"),str(node,"Index Cond"),loops(node))),
            List(("Index Scan","ch_generation_lineage_pkey","(generation = pg.id)",added)),described)
          val (ofGate,ofCount)=RankedSearches.placed(executed).filter((_,node) => str(node,"Relation Name")=="ch_index_profiles").partition(_._1=="gate")
          assertEquals((ofGate.map((_,node) => (spaceTest(node),loops(node))),ofCount.size),(ofCount.map((_,node) => (spaceTest(node),added)),1),described)
          assertEquals(gate(executed).filter(node => str(node,"Relation Name")=="ch_search_chunks"),Nil,described)
          println(s"UNIT MF, ruling 5, the gate's plan, form $form, 1,001 sessions with 1,000 pieces recorded for each, generic $generic, work_mem $memory:\n${explained(s,module.count(built,form),"",generic,memory,asPrinted).mkString("\n")}")
        }
      }
      // A count that follows a walk: in the place of the gate's pieces a number below every sum, so the gate ends
      // with the first session, having read the one after it at most (the window's node reads one row ahead).
      def afterWalk(state: String): Unit = for((generic,memory) <- kinds) {
        val executed=plan(s,module.count(built,form,SemanticLeg.visibleCap(SemanticLegBudget.production)),"",generic,memory)
        def described: String = s"$state, generic $generic, $memory\n$executed"
        assertEquals(summed(executed),List((1L,1L)),described)
        val read=gate(executed).filter(node => str(node,"CTE Name")=="admitted")
        assert(read.map(loops)==List(1L) && read.forall(node => num(node,"Actual Rows")<=2),s"the gate's scan of admitted returned ${read.map(node => num(node,"Actual Rows")).mkString(", ")} rows\n$described")
        assertEquals(loops(gateGenerations(executed,smallSessions,state)),1L,described)
      }
      afterWalk("no number recorded")
      recording(s,f,said)(afterWalk("1,000 pieces recorded for each session"))
    }
  )
}
class PieceRetrievalTest extends PieceRetrievalCases(SpaceForm.Text)
class PieceRetrievalPieceTest extends PieceRetrievalCases(SpaceForm.Piece)

/** The digests of what [[PieceRetrieval]] built at the commit unit W started from (fb48d05ba; its id was 329dabf23
  * before the repository's history was rewritten on 2026-12-08), before the reach of its word leg had a name
  * (unit W, W-4 (8)), by the stored form of the configured space: for each ranking or budget and each admission,
  * one digest of the count and of the statements of every text of the case in every way, texts and arguments.
  *
  * But for the count: since unit MF of the campaign of the embedding models (the medium filter) the count chooses
  * its limit by the pieces that the publications of the admitted sessions recorded and says which it applied
  * ([[PieceRetrieval.count]]), so its text has the gate, and its arguments the gate's two, the space and the
  * gate's pieces, and two limits where they had one. Each digest here is of that unit's tree, and is the digest
  * that stood here before it once the gate is taken out of the count's text with its two arguments and the limit
  * of before stands in the place of the two limits; the statements of every way are as they were. */
private[chronicle] object PieceRetrievalPins {
  def embedded(form: SpaceForm): List[(String,String)] = form match {
    case SpaceForm.Piece => List(
      "the product's, no filter" -> "fc61bb66d87d45f578984e093f1085e60a6a2608b4fd69144defa1f0eca8e920",
      "the product's, a project" -> "ff1145924f9cf872c99c110ac26fe2f19027241d91c3be1dd1fc6b73f8511e4b",
      "the product's, a tag" -> "ba2d45e7c2b4ddef6352b1aff3f5d35c9fc07f4157e2dcdefca8629e708c9ab8",
      "the product's, a project and a branch" -> "ff3548067903df81f97122db6f01e45db8204e5ec9900b7e62de8cf34cba7bd7",
      "the product's, a scope" -> "e5ff3e81d3279686b88a5fff4bb53bc8c8d61b6b676e06869e8763977de22f89",
      "the product's, a scope and a filter" -> "cc8d0e68eda6cbe506ec4395cb5bdac627a1ab8b9ad50e8d636f9d526b1bd512",
      "the bound 3, no filter" -> "b6946971603165d7ffd23d414299a5c89f21d539e8e18c880b5760b030ced79e",
      "the bound 3, a project" -> "a7c9f5c2da83c311e59ee810e4f7a39d78c0dec478c99f928564da03bf136c5e",
      "the bound 3, a tag" -> "49b7980a729faaa781991a94e7c0c3ec734dccb1b93c3964cb9405c37123e12e",
      "the bound 3, a project and a branch" -> "199d5fda8c3c776b22df41dbad26fbae37f9f0da47e60bc8879d0a2a735f3458",
      "the bound 3, a scope" -> "f9939f80e0d8af4d5c284f763ab325743b37c18db80659964d057bda2fe0871d",
      "the bound 3, a scope and a filter" -> "a06eb47f35905a0965f9fc309165d34016b57de6f21ac18e5392f83ae0ced380",
      "the largest bound, no filter" -> "41bc4b2c7ba01f0517d6db2a46745c67b4c8b293b0f4cb5eebf9af216369fe6e",
      "the largest bound, a project" -> "89eb955fb41931d05ad4a3df863b0b1e590bb6b9925ef701518d9da6eefb85d8",
      "the largest bound, a tag" -> "23ad2f00659c7cbea1d613b21d48cbf363e60e9ffbdb7ec463d8992bf4ef6bfc",
      "the largest bound, a project and a branch" -> "e4bd235181fb2f46e384d7c3c4851fc2e8c6984c8a826687dbbdfd37e81d7812",
      "the largest bound, a scope" -> "e1a35310f250b00bfa653126c81d806a4e77c9a26195439fd97849facce6216e",
      "the largest bound, a scope and a filter" -> "c6a43c60adf164deddb7efb41cfa70f5b6db1e968fb2e4102b0edb7439369a75",
      "an exact bound of 5000, no filter" -> "aad1da85088dd32139cbf5c3d70cdaf4c4cc01938d7e26d85ceb3e2d89523ed9",
      "an exact bound of 5000, a project" -> "9620fd7746d542e76ead2efd5901b121803e1f3ba66460665e759a0fec334d23",
      "an exact bound of 5000, a tag" -> "4f4357461a84da5a3f4661fa9f3c6afdeccc672446e9815a4fc58e4782b71fb5",
      "an exact bound of 5000, a project and a branch" -> "ff3539f0e1b196e1272f78f54d616e7fc9904b947f68f091dd697c6e0dd90447",
      "an exact bound of 5000, a scope" -> "3a4a359d1eb00370f554acef03c6834a7c748562befbc9cae37fccd47001d92c",
      "an exact bound of 5000, a scope and a filter" -> "b52ad998bfad6559b883dc42bb34b2f4c69d42c76857e8e35cf300c3b64c9ea2")
    case SpaceForm.Text => List(
      "the product's, no filter" -> "ba7667287724c95f767c3f77de8cd55a12e1394b53fdda6ad20540e82ab3c8a4",
      "the product's, a project" -> "71defd23e404ded15eaa002e8ebf7d500de1291f5133f139c76888be13b305a0",
      "the product's, a tag" -> "2dcd183d71c6c5a5457df43c251f8be405eb4ef2918c923ea1508aa43ceb7d41",
      "the product's, a project and a branch" -> "7bfd0f8b0a346252963fdef9305952355891644d0a4236e1ea64cb16160e2d8a",
      "the product's, a scope" -> "e25724a46b05a7f9f04e4e39eb10afd12b140d1a55327c07e763ff113ea35006",
      "the product's, a scope and a filter" -> "2f89c162b53dd677153326b568adc71fd94c4106076235e4dcb56687249d38eb",
      "the bound 3, no filter" -> "463bae0f770a3acce167d2df4f71e0db6c7a45f950a8608815345213fb7f9a7d",
      "the bound 3, a project" -> "91a6a670d320013c0067340b0184efecc09576fe96099c90a0c926dd35d09a74",
      "the bound 3, a tag" -> "811aa2921d54fe2ee23184080eadb4c2cd988e879a3a886b2a8cfe69c7b72a70",
      "the bound 3, a project and a branch" -> "6e2565d5e03abdcb01cb6e24dfb7c2b292e1efc8e8a414b688d8ac51ab232a45",
      "the bound 3, a scope" -> "63cb9fcef20a63d1cba08ca6eacd99fbdf68bca52a60090715f4fa03badfcd49",
      "the bound 3, a scope and a filter" -> "d9f605e419b2c5c3ba42d3c45f7221780c4d67d027afaf441585bff95416cac4",
      "the largest bound, no filter" -> "371de9c04a605dcacbbeafe2ed5292d79b9d8009cbb6c7f6dcd5dc39286cd5ca",
      "the largest bound, a project" -> "72fceb56cee5903e9e1404c78236f1009a04f71f920cef688dcd45298f688473",
      "the largest bound, a tag" -> "1693bfe51032675e66fc44b3d618895f4d960ce16718c973cdee671106bb8a5b",
      "the largest bound, a project and a branch" -> "ac449a0ff46254a1090295288647a7da165fe2179b53a9c4ce50dcbfbe6c9f18",
      "the largest bound, a scope" -> "386fdd53986e982f58530a9131124cbba882bdbe56f89a5570ea8c1dcdc6d6b3",
      "the largest bound, a scope and a filter" -> "c1dfab875e0746ac8f903b8a86117042d375f1eb5b2e37f1b12f6583977e2901",
      "an exact bound of 5000, no filter" -> "f446eb58a8d58eb36f9ec6f0b0c76a7bb4f0475af9316995ba134c719f2525fa",
      "an exact bound of 5000, a project" -> "c4ddcc56658d5d42ba40ee1e3e9367381d655f3e6f6d746cf1db6868564a3d00",
      "an exact bound of 5000, a tag" -> "ec22de116dee98ee584cb69aad301056c74222edf355f256ea3957dd8d9903e5",
      "an exact bound of 5000, a project and a branch" -> "51b0ddc46bbbb903be0e0fe68efd0fb547c7cc88c8811e5e315f3bde50947630",
      "an exact bound of 5000, a scope" -> "388b29f702439daf5c868876c637b694420b66b2f3ffe7e5832f125a170d4381",
      "an exact bound of 5000, a scope and a filter" -> "24ad25b3ada92198ee47b9d23990d675d69b2a2cc5444b5870dd98feec84e9a3")
  }
}
