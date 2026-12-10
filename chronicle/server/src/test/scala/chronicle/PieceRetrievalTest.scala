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
  private def plan(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String): String = explained(s,statement,select,generic,memory,"ANALYZE,FORMAT JSON",Nil)
  /** The plan of that statement which the planner makes where it is not offered a sequential scan
    * (`enable_seqscan` off), planned in the same way and under the same settings, and not executed: what it shows
    * is whether a key can serve a condition, which the executed plan of a table of a few pages does not say (the
    * case P1 of unit WF has the sizes). */
  private def keyed(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String): String = explained(s,statement,select,generic,memory,"FORMAT JSON",List("SET LOCAL enable_seqscan = off"))
  /** EXPLAIN with `options` of `statement` with `select` after its relations, in a read's transaction after
    * `settings`. */
  private def explained(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String,options: String,settings: List[String]): String = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    SemanticLeg.configure(c,SemanticLegBudget.production)
    settings.foreach(Sql.exec(c,_))
    val sql=statement.sql+" "+select
    if(!generic) Sql.one(c,s"EXPLAIN ($options) "+sql,statement.args*)(_.getString(1)).get else {
      val parts=sql.split("\\?",-1)
      assertEquals(parts.size-1,statement.args.size,"one bound value a parameter")
      def constant(value: Sql.Param): String = value match { case text: String => "'"+text.replace("'","''")+"'"; case id: UUID => s"'$id'"; case other => other.toString }
      Sql.exec(c,"PREPARE piece_retrieval_case AS "+parts.head+parts.tail.zipWithIndex.map((part,index) => s"$$${index+1}$part").mkString)
      try {
        Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
        Sql.one(c,s"EXPLAIN ($options) EXECUTE piece_retrieval_case(${statement.args.map(constant).mkString(",")})")(_.getString(1)).get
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

  /** How often `part` stands in `text`. */
  private def times(text: String,part: String): Int = text.split(java.util.regex.Pattern.quote(part),-1).length-1
  /** What a case over many plans found not to hold, as the case C0 of unit AL collects it: each finding with the
    * kind of its check, its cell and what the plan showed; the first plan that fails a kind is kept whole, once a
    * cell. */
  private final class Findings {
    private val found=List.newBuilder[String]
    private var (failed,recorded)=(Set.empty[String],Set.empty[String])
    /** Holds `holds`, or records `clue` for the check `kind` in the cell `label`, whose plan is `executed`. */
    def check(holds: Boolean,kind: String,label: String,clue: => String,executed: => String): Unit = if(!holds) {
      val whole= !failed(kind) && !recorded(label)
      found+=s"$kind, $label: $clue"+(if(whole) s"\nthe plan:\n$executed" else "")
      failed+=kind
      if(whole) recorded+=label
    }
    /** Fails the case with every finding. */
    def assertNone(): Unit = { val all=found.result(); assert(all.isEmpty,all.mkString(s"${all.size} of the plans' checks do not hold:\n","\n","")) }
  }
  /** The relations that say which owners' sessions the index shows a reader. */
  private val ofOwners=Set("ch_users","ch_members","ponygirls_indexing_preferences")
  /** Nodes of a plan, for a finding: the kind of each, what it reads and how often it ran. */
  private def told(nodes: List[Json]): String = if(nodes.isEmpty) "none" else nodes.map(node => s"${str(node,"Node Type")} of ${List(str(node,"Relation Name"),str(node,"CTE Name"),str(node,"Index Name"),str(node,"Subplan Name")).filter(_.nonEmpty).mkString(" ")}, ${loops(node)} loops").mkString("; ")
  /** What a test of one row reads of its session: the session's row, its published generation's, and the row of
    * that generation's revision. */
  private val ofOne=Set("ch_sources","ch_generations","ch_revision_info")
  /** Whether `node` reads a table by its primary key. */
  private def byKey(node: Json): Boolean = Set("Index Scan","Index Only Scan")(str(node,"Node Type")) && str(node,"Index Name")==s"${str(node,"Relation Name")}_pkey"
  /** What holds of the plan of the relation `relation` in `placed` where it tests each row itself, against the
    * select of the admitted relation for the row's one session (unit WF of the campaign of the embedding models,
    * the wide filter), `rows` being the rows that the plan gave the test at most; recorded in `found` where it does
    * not hold. (a) No node of it reads `admitted`. (b) The users, the members and the indexing preferences are read
    * there, each scan at most once a user, however many rows are tested: the owners are selected once for the
    * test that stands in this relation, not once for each row (a statement that tests rows in two relations, the
    * walk's and the word leg's, selects them in each). (c) A session's row, its published generation's and the
    * row of that generation's revision are each read there, each scan at most once a tested row; and in
    * `planned`, the plan that the planner makes of the same statement where it is not offered a sequential scan
    * ([[keyed]]), every scan of those three tables there is by the table's primary key: the keys can serve the
    * test, which is what an archive of more than a few pages of sessions needs. */
  private def testedItself(found: Findings,s: PostgresStore,placed: List[(String,Json)],planned: String,relation: String,rows: Long,label: String,executed: => String): Unit = {
    val nodes=of(placed,relation)
    val readers=nodes.filter(node => str(node,"CTE Name")=="admitted" && loops(node)>0)
    found.check(readers.isEmpty,"(a)",s"$label, $relation",s"the relation admitted is read: ${told(readers)}",executed)
    val users=count(s,"SELECT count(*) FROM ch_users").toLong
    val owners=nodes.filter(node => ofOwners(str(node,"Relation Name")))
    found.check(Set("ch_users","ponygirls_indexing_preferences").subsetOf(owners.filter(loops(_)>0).map(str(_,"Relation Name")).toSet) && owners.forall(loops(_)<=users),"(b)",s"$label, $relation",
      s"the users, the members and the indexing preferences are not each read at most once a user, of $users users: ${told(owners.filter(loops(_)>0))}",executed)
    val read=nodes.filter(node => ofOne(str(node,"Relation Name")))
    found.check(read.filter(loops(_)>0).map(str(_,"Relation Name")).toSet==ofOne && read.forall(loops(_)<=rows),"(c)",s"$label, $relation",
      s"a session's row, its published generation's and the row of that generation's revision are not each read, at most once a tested row, of $rows rows: ${told(read)}",executed)
    val served=of(RankedSearches.placed(planned),relation).filter(node => ofOne(str(node,"Relation Name")))
    found.check(served.map(str(_,"Relation Name")).toSet==ofOne && served.forall(byKey),"(c), no sequential scan offered",s"$label, $relation",
      s"a session's row, its published generation's and the row of that generation's revision are not each read by its key: ${if(served.isEmpty) "none" else served.map(node => s"${str(node,"Node Type")} of ${str(node,"Relation Name")} ${str(node,"Index Name")}".trim).mkString("; ")}",planned)
  }
  /** What holds of the executed plan `placed` of a statement of way `Index` whose walk tests each piece itself, the
    * parts (a) to (c) of the case P1 of unit WF, recorded in `found` where it does not hold: (a) no relation of the
    * admitted sessions is built, and none is read, by the walk or by anything else; (b), (c) the walk's own test of
    * a piece ([[testedItself]], with `planned`), and nothing of the reader or of a session is read outside the
    * walk. */
  private def walkedItself(found: Findings,s: PostgresStore,placed: List[(String,Json)],planned: String,label: String,executed: => String): Unit = {
    val built=placed.map(_._2).filter(node => (str(node,"Subplan Name")=="CTE admitted" || str(node,"CTE Name")=="admitted") && loops(node)>0)
    found.check(built.isEmpty,"(a)",label,s"the relation admitted is built or read: ${told(built)}",executed)
    testedItself(found,s,placed,planned,"ann",walkTested(s,placed),label,executed)
    val outside=placed.collect { case (where,node) if where!="ann" && ofSession(str(node,"Relation Name")) && loops(node)>0 => node }
    found.check(outside.isEmpty,"(c)",label,s"a relation of the reader or of a session is read outside the walk: ${told(outside)}",executed)
  }
  /** The rows that the walk of the vector index gave its test at most, in the plan of `ann`: in the form `piece`
    * the rows that the scan of the search rows returned or its filter removed; in the form `text` the search rows
    * that the references of the entries gave, one a probe by its key. */
  private def walkTested(s: PostgresStore,placed: List[(String,Json)]): Long = {
    val rows=of(placed,"ann").filter(node => str(node,"Relation Name")=="ch_search_chunks")
    stored(s) match { case StoredVector.Piece => rows.map(examined).sum; case _: StoredVector.Text => rows.map(loops).sum }
  }
  /** What the case of OR.R3 and OR.R6 holds of the walk itself in the plan of `ann`, by its assertions: the vector
    * index (`index`, of `relation`) is the ordered access path under the limit, with no sort between, and the limit
    * returns a window. */
  private def orderedWalk(placed: List[(String,Json)],relation: String,index: String,described: => String): Unit = {
    val leg=of(placed,"ann")
    val root=leg.find(node => str(node,"Subplan Name")=="CTE ann").getOrElse(fail(described))
    val scan=leg.filter(node => str(node,"Relation Name")==relation) match { case List(one) => one; case _ => fail(described) }
    assertEquals((str(scan,"Node Type"),str(scan,"Index Name"),str(scan,"Order By").contains("<=>")),("Index Scan",index,true),described)
    val down=path(root,scan)
    val limit=down.lastIndexWhere(node => str(node,"Node Type")=="Limit")
    assert(limit>=0 && !down.drop(limit).exists(node => str(node,"Node Type").contains("Sort")),s"the index scan under the limit, no sort between\n$described")
    assertEquals(num(down(limit),"Actual Rows"),window.toLong,described)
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

  /** `work` while a fourth user, `d`, is in a group of owner `c`'s with `c`, and in no other: the user and the group
    * are made before it and taken away after it. */
  private def fourth(s: PostgresStore)(work: => Unit): Unit = {
    val group=UUID.randomUUID()
    s.db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_users VALUES('d','d',true,'synthetic')")
      Sql.exec(c,"INSERT INTO ch_groups VALUES(?,'c','a group of the other owner')",group)
      Sql.exec(c,"INSERT INTO ch_members VALUES(?,'c'),(?,'d')",group,group); ()
    }
    try work finally s.db.transaction { c =>
      Sql.exec(c,"DELETE FROM ch_members WHERE group_id=?",group)
      Sql.exec(c,"DELETE FROM ch_groups WHERE id=?",group)
      Sql.exec(c,"DELETE FROM ch_users WHERE id='d'"); ()
    }
  }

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

  private def sha256(text: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)).map(byte => f"${byte&0xff}%02x").mkString
  /** The digest of a statement: of its text and of its arguments in their order. */
  private def digest(statement: SearchStatement): String =
    java.security.MessageDigest.getInstance("SHA-256").digest((statement.sql+"\u0000"+statement.args.map(_.toString).mkString("\u0001")).getBytes(java.nio.charset.StandardCharsets.UTF_8)).map(byte => f"${byte&0xff}%02x").mkString
  /** The kinds of admission whose statements the case of W-4 (8) pins, each as the agents' door builds it. */
  private def pinnedAdmissions(s: PostgresStore): List[(String,Admission)] = {
    val scope=Some(List(new UUID(0,1),new UUID(0,2)))
    List("no filter" -> admission(s,"a"),"a project" -> admission(s,"a",project("rare")),"a tag" -> admission(s,"c",none.copy(tags=List("wordtag"))),
      "a project and a branch" -> admission(s,"b",none.copy(project=Some("main"),gitBranch=Some("no such branch"))),"a scope" -> admission(s,"a",none,scope),"a scope and a filter" -> admission(s,"a",project("main"),scope))
  }
  /** What the case of W-4 (8) pins of `admissions`: for each ranking or budget and each admission, one digest of
    * the count and of the statements of every text of the case in every way that is `taken`, texts and arguments;
    * that case takes every way. */
  private def pinnedBuilds(s: PostgresStore,admissions: List[(String,Admission)],taken: VectorWay => Boolean): List[(String,String)] = {
    val vectors=stored(s)
    val texts=List("semantic" -> semantic,"hybrid, no word" -> wordless,"hybrid, a word" -> hybrid("half"),"hybrid, a negated word beside one" -> hybrid("needle -half"),"hybrid, a phrase" -> hybrid("\"amber lantern\""),
      "hybrid, no indexable part" -> hybrid("-needle"),"hybrid, two exclusions" -> PieceText(SearchMode.Hybrid,east,Some(words("half")),WordReach.Embedded,List(words("tenth"),words("the"))),
      "semantic, an exclusion" -> PieceText(SearchMode.Semantic,east,None,WordReach.Embedded,List(words("tenth"))))
    val modules=List("the product's" -> retrieval(s),"the bound 3" -> retrieval(s,bounded(3)),"the largest bound" -> retrieval(s,bounded(Int.MaxValue)),"an exact bound of 5000" -> retrieval(s,budget=SemanticLegBudget.production.copy(exactScanChunks=5000)))
    for((ranking,module) <- modules; (admitted,built) <- admissions) yield {
      val ways=VectorWay.values.toList.filter(way => (way!=VectorWay.Scope || built.scope.isDefined) && taken(way))
      val statements=module.count(built,vectors) :: (for((_,text) <- texts; way <- ways) yield module.candidates(built,text,vectors,way))
      s"$ranking, $admitted" -> digest(SearchStatement(statements.map(_.sql).mkString("\u0002"),statements.flatMap(_.args)))
    }
  }
  test("specified: unit W, W-4 (8): what the retrieval builds under today's reach of the word leg is what it built before the reach had a name: the text and the arguments of the count and of each way's statement, for each kind of admission and of text that this suite's cases build, pinned by their digests") {
    PostgresAdapter.database(Fixtures.config(),form) { s => assertEquals(pinnedBuilds(s,pinnedAdmissions(s),_ => true),PieceRetrievalPins.embedded(form)) }
  }
  test("specified: unit WF (the wide filter), the member: an admission has the select of its relation for one session exactly where a filter restricts and no scope does; and for an admission that has none the retrieval builds what it built before the unit, under a filter too: the text and the arguments of the count and of each way's statement, for each kind of admission and of text of the case of W-4 (8), by the digests that case held before the unit; with the member, the count and the statements of way Sessions are those without it") {
    PostgresAdapter.database(Fixtures.config(),form) { s =>
      val admissions=pinnedAdmissions(s)
      for((label,built) <- admissions) assertEquals(built.session.isDefined,built.filtered && built.scope.isEmpty,label)
      val tested=admissions.collect { case (label,built) if built.session.isDefined => label }
      assertEquals(tested,List("a project","a tag","a project and a branch"))
      // The statements of before the unit are not dead text: the retrieval builds them wherever a door gives no
      // select for one session, as the web's door does until its own unit gives one. So what the unit changes in a
      // statement is what the member brings and nothing else: with the member not given, each digest of an
      // admission under a filter without a scope is the one that stood before the unit
      // (PieceRetrievalPins.byRelation).
      val (under,bare)=(admissions.filter((_,built) => built.session.isDefined),admissions.collect { case (label,built) if built.session.isDefined => label -> built.copy(session=None) })
      assertEquals(pinnedBuilds(s,bare,_ => true),PieceRetrievalPins.byRelation(form))
      // And the member changes the statements of way Index alone: the count and every statement of way Sessions of
      // an admission that has it are, texts and arguments, those of the same admission without it.
      assertEquals(pinnedBuilds(s,under,_!=VectorWay.Index),pinnedBuilds(s,bare,_!=VectorWay.Index))
      // The one statement of this kind that another suite pins, by the digest of its text: the agents' statement of
      // a hybrid text of one word under a project, a tag and a date, of the form `piece` ("few, hybrid" of
      // SearchManyMatchesTest). With the member it has that case's digest of today, without it the digest that
      // stood there before the unit.
      if(form==SpaceForm.Piece) {
        val door=admission(s,"a",none.copy(project=Some("alpha"),tags=List("gen-tag"),after=Some("2026-01-01T00:00:00Z")))
        def text(built: Admission): String = sha256(retrieval(s).candidates(built,hybrid("copper"),stored(s),VectorWay.Index).sql)
        assertEquals((text(door),text(door.copy(session=None))),("384ebc7ba9498cf936530ff17d923d122daf090bbd2ef0425c403c89f1cbfae7","b670cf94c56fdeb73f40c6ce531b172b4e8c9bc1882ec32ecf119809b5cb18e6"))
      }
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
    "specified: unit SD (the second deployment's line), the web's door, the member: the admission of a clause of the web's Search has a list of ids exactly where the clause has no field, and it is the agents' list, text and arguments, for each reader; under a field of each kind that an expression has, under a negated field and under fields joined by AND and by OR it has none; and it has no select for one session for any clause. So a clause without a field sends in way Index the statements that the agents' door sends without a filter, over the list, and its count and way Sessions read the clause's relation; a clause under a field sends in every way the statements of the relation, whose walk asks the relation for a row's session" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      /** The admission of the one clause of `typed`, and whether the clause has a field. */
      def built(reader: String,typed: String): (Admission,Boolean) = {
        val query=ArchiveQuery(typed,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
        val clause=ArchiveClauses.route(query,ArchiveExpression.parse(typed)) match { case ClauseRoute.Clauses(List(one)) => one; case other => fail(s"$reader, `$typed`: not one clause: $other") }
        (s.archiveIndex.admitted(reader,clause.filter),clause.filter!=ArchiveExpression.True)
      }
      // The texts of a clause: by meaning, and in hybrid mode with a word, under the web's reach of the word leg.
      val texts=List(semantic,hybrid("needle").copy(reach=WordReach.Every))
      def said(text: PieceText): String = s"${text.mode}, ${text.words.fold("no word")(_ => "a word")}"
      def begins(statement: SearchStatement,relation: SearchStatement): Boolean = statement.sql.startsWith(s"WITH ${relation.sql},") && statement.args.startsWith(relation.args)
      for(reader <- List("a","b","c"); typed <- List("needle","mode:semantic needle","needle NOT copper")) {
        val label=s"$reader, `$typed`"
        val (web,fielded)=built(reader,typed)
        assertEquals(fielded,false,label)
        val agents=admission(s,reader).ids.getOrElse(fail(s"$reader: the agents' admission without a filter and a scope has no list of ids"))
        assertEquals(web.ids.map(list => (list.sql,list.args)),Some((agents.sql,agents.args)),s"$label: the list of ids, the agents' text and arguments")
        assertEquals((web.session.isDefined,web.filtered,web.scope),(false,false,None),s"$label: no select for one session, no filter, no scope")
        for(text <- texts; way <- List(VectorWay.Index,VectorWay.Sessions)) {
          val statement=module.candidates(web,text,form,way)
          assert(begins(statement,if(way==VectorWay.Index) agents else web.relation),s"$label, ${said(text)}, $way: the statement begins with ${if(way==VectorWay.Index) "the list of ids" else "the relation"}")
          // From the vector leg on, a walk of the web's admission is the walk of the agents' admission of that text.
          if(way==VectorWay.Index) assertEquals(statement.sql,module.candidates(admission(s,reader),text,form,way).sql,s"$label, ${said(text)}: the walk is the agents' walk of that text")
        }
        assert(module.count(web,form).sql.startsWith(s"WITH ${web.relation.sql}") && !module.count(web,form).sql.contains(agents.sql),s"$label: the count reads the relation")
      }
      // Under a field: a field of each kind (ArchivePredicate), a negated one, and fields joined by AND and by OR.
      val fields=List("user:b","tag:wordtag","project:main","branch:main","producer:pi","model:m","yolo-profile:p","agent:main","format:pi","status:complete","status:unscheduled","after:2000-01-01T00:00:00Z","before:2100-01-01T00:00:00Z",
        "NOT user:b","NOT project:main","project:main user:b","(project:main OR user:b)","NOT (project:main OR user:b)")
      for(reader <- List("a","b"); field <- fields; typed <- List(s"$field needle",s"mode:semantic $field needle")) {
        val label=s"$reader, `$typed`"
        val (web,fielded)=built(reader,typed)
        assertEquals(fielded,true,label)
        assertEquals((web.ids,web.session.isDefined,web.filtered,web.scope),(None,false,true,None),s"$label: no list of ids, no select for one session, a filter, no scope")
        for(text <- texts; way <- List(VectorWay.Index,VectorWay.Sessions)) {
          val statement=module.candidates(web,text,form,way)
          assert(begins(statement,web.relation),s"$label, ${said(text)}, $way: the statement begins with the clause's relation")
          if(way==VectorWay.Index) assert(statement.sql.contains("CASE WHEN ch.session_id IN (SELECT a.id FROM admitted a) THEN ") && !statement.sql.contains("lineages") && !statement.sql.contains("lists AS MATERIALIZED("),
            s"$label, ${said(text)}: the walk asks the relation for a row's session, and the statement has neither the list's lineages nor a bounded read")
        }
      }
      // The fields above are of the twelve kinds that an expression has at this unit (ArchivePredicate), each as
      // the kind it is meant to be; a kind that is added later is not found by this line and has to be named here.
      def kinds(filter: ArchiveExpression): Set[String] = filter match {
        case ArchiveExpression.Field(field) => Set(field.productPrefix)
        case ArchiveExpression.And(left,right) => kinds(left)++kinds(right)
        case ArchiveExpression.Or(left,right) => kinds(left)++kinds(right)
        case ArchiveExpression.Not(nested) => kinds(nested)
        case _ => Set.empty
      }
      assertEquals(fields.flatMap(field => kinds(ArchiveExpression.parse(s"$field needle").expression)).toSet,
        Set("User","Tag","Project","Branch","Producer","Model","YoloProfile","Agent","Format","Status","After","Before"))
    },
    "specified: unit AL (the admitted list), C1: the sessions that the statement of way Index has in admitted, without a filter and without a scope, are the sessions of the relation and of today's corpus, one row a session: by meaning, in hybrid mode without a word and with one; for each reader, with an owner's indexing off, with an owner disabled and with the reader disabled; and with an owner who is a member of another group alone, with a third user: nothing of that owner's is listed for the reader, is a candidate or is on the reader's page, by meaning and in hybrid mode with a word that the owner's pieces hold, and the third user, a member of both groups, has the sessions of both" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      /** The sessions `reader` is admitted to by the relation: those of today's corpus and, one row a session,
        * those of `admitted` in the statement of way Index of each text. */
      def sessions(reader: String): Set[UUID] = {
        val built=admission(s,reader)
        val rows=admittedRows(s,built).keySet
        assertEquals(rows,corpus(s,reader,none,None)._2,s"$reader: today's corpus")
        for(text <- List(semantic,wordless,hybrid("needle"))) {
          val listed=ids(s,module.candidates(built,text,form,VectorWay.Index),"admitted")
          assertEquals((listed.distinct.size,listed.toSet),(listed.size,rows),s"$reader, ${text.mode}, ${text.words.fold("no word")(_ => "a word")}: one row a session, and the relation's sessions")
        }
        rows
      }
      assertEquals((sessions("a"),sessions("b"),sessions("c")),(f.admitted,f.admitted,Set(f.unread)))
      s.chooseIndexing("b",false)
      try assertEquals((sessions("a"),sessions("b")),(f.own,f.own)) finally s.chooseIndexing("b",true)
      s.disable("b")
      try assertEquals((sessions("a"),sessions("b")),(f.own,Set.empty[UUID])) finally s.enable("b")
      s.disable("a")
      try assertEquals((sessions("a"),sessions("b")),(Set.empty[UUID],Set(f.shared,f.sharedRare))) finally s.enable("a")
      assertEquals(sessions("a"),f.admitted)
      // The same group, not any group (ruling 5 of unit AL). Owner c, enabled and with its indexing on, has a
      // published session whose pieces hold the word and lie nearer the query than every piece the reader is
      // admitted to. It becomes a member of a group with b. The reader a is a member of a group with b too, and of
      // none with c: were an owner in any group listed for a reader in any group, c's pieces came first.
      assertEquals(hidden(s,List(f.unread),oracle(s,"a").head.distance),(40,40),"the owner's pieces: nearer the query than every admitted piece, and holding the word")
      val other=UUID.randomUUID()
      s.db.transaction { c =>
        Sql.exec(c,"INSERT INTO ch_groups VALUES(?,'c','synthetic')",other)
        Sql.exec(c,"INSERT INTO ch_members VALUES(?,'c'),(?,'b')",other,other)
      }
      try {
        val built=admission(s,"a")
        /** The sessions of the rows of the page that a read of `text` answers the reader, as the agents' door runs
          * it (the read's passes, `PieceRetrieval.run`, each with the door's page). */
        def page(text: PieceText): List[UUID] = IndexedRead.transaction(s.db) { c =>
          Sql.exec(c,s"SET LOCAL work_mem='$roomy'")
          SemanticLeg.configure(c,SemanticLegBudget.production)
          module.run(c,built,text,form)(s.search.pageStatement(_,SearchQuery("",text.mode,none,pageRows,0)))(r => (r.getLong("ann_rows"),r.getObject("session_id",classOf[UUID])))(_.head._1).map(_._2)
        }
        for((label,text) <- List("by meaning" -> semantic,"in hybrid mode with a word" -> hybrid("needle"))) {
          val walk=module.candidates(built,text,form,VectorWay.Index)
          val candidates=read(s,walk,"SELECT session_id FROM scored")(uuid(_,1))
          assertEquals((ids(s,walk,"admitted").toSet,candidates.toSet,page(text).toSet),(f.admitted,f.admitted,f.admitted),
            s"$label, the reader a: the sessions of the list, of the candidates and of the page, and none of them the session of the owner in another group")
        }
        // Who is listed, each list against the relation and the corpus: for a nothing of c; for b, a member of both
        // groups, the sessions of both; for c the sessions of b and its own, and nothing of a.
        assertEquals((sessions("a"),sessions("b"),sessions("c")),(f.admitted,f.admitted+f.unread,Set(f.unread,f.shared,f.sharedRare)))
      } finally s.db.transaction(c => Sql.exec(c,"DELETE FROM ch_groups WHERE id=?",other))
      assertEquals((sessions("a"),sessions("b"),sessions("c")),(f.admitted,f.admitted,Set(f.unread)))
    },
    "specified: unit AL (the admitted list), C1 (the member): an admission has a list of ids exactly where neither a filter nor a scope restricts; its rows are the relation's sessions, each with its published generation, one row a session, and its text names no generation and no revision; the statements of way Index have the list for their admitted relation, without a word leg and with one, and the count and the statements of way Sessions have the relation" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val texts=List(semantic,wordless,hybrid("needle"))
      def said(text: PieceText): String = s"${text.mode}, ${text.words.fold("no word")(_ => "a word")}"
      /** Whether `statement` begins with the relation `relation`, as the first of its relations. */
      def begins(statement: SearchStatement,relation: SearchStatement): Boolean = statement.sql.startsWith(s"WITH ${relation.sql},") && statement.args.startsWith(relation.args)
      for(reader <- List("a","b","c")) {
        val built=admission(s,reader)
        val list=built.ids.getOrElse(fail(s"$reader: an admission without a filter and a scope has no list of ids"))
        val rows=read(s,SearchStatement("WITH "+list.sql,list.args),"SELECT id,published FROM admitted")(r => uuid(r,1) -> uuid(r,2))
        assertEquals((rows.map(_._1).distinct.size,rows.toMap),(rows.size,admittedRows(s,built)),s"$reader: one row a session, and the relation's sessions with their published generations")
        assert(list.sql.startsWith("admitted AS MATERIALIZED(SELECT s.id,s.published FROM ch_sources s WHERE ") && !list.sql.contains("ch_generations") && !list.sql.contains("ch_revision_info"),list.sql)
        for(text <- texts; way <- List(VectorWay.Index,VectorWay.Sessions)) {
          val listed=way==VectorWay.Index
          assert(begins(module.candidates(built,text,form,way),if(listed) list else built.relation),s"$reader, ${said(text)}, $way: the statement begins with ${if(listed) "the list of ids" else "the relation"}")
        }
        assert(module.count(built,form).sql.startsWith(s"WITH ${built.relation.sql} SELECT count(*)"),s"$reader: the count reads the relation")
      }
      // Under a filter and under a scope: no list of ids, and the relation in every statement that has one. Since
      // unit WF of the campaign of the embedding models (the wide filter) an admission under a filter without a
      // scope has the relation's select for one session (Admission.session), by which a statement of way Index
      // tests each row itself: without a word leg such a statement has no relation of the admitted sessions, and
      // with one it begins with the relation as before, for the word leg's forms.
      val named=Some(List(f.plain,f.shared,f.unread))
      for((label,built) <- List("a project" -> admission(s,"a",project("main")),"a tag" -> admission(s,"a",none.copy(tags=List("wordtag"))),"a scope" -> admission(s,"a",none,named),"a scope and a filter" -> admission(s,"a",project("main"),named))) {
        assertEquals(built.ids,None,label)
        assertEquals(built.session.isDefined,built.scope.isEmpty,s"$label: the select for one session, under a filter without a scope alone")
        for(text <- texts; way <- List(VectorWay.Index,VectorWay.Sessions)) {
          val statement=module.candidates(built,text,form,way)
          if(way==VectorWay.Index && built.scope.isEmpty && text.words.isEmpty) assert(!statement.sql.contains("admitted"),s"$label, ${said(text)}, $way: the statement names no relation of the admitted sessions")
          else assert(begins(statement,built.relation),s"$label, ${said(text)}, $way: the statement begins with the relation")
        }
      }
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
      // An owner disabled, and the reader disabled (unit AL, C2).
      s.disable("b")
      try { compared("a, b disabled","a",none,None,f.own); compared("b, b disabled","b",none,None,Set.empty) } finally s.enable("b")
      s.disable("a")
      try { compared("a, a disabled","a",none,None,Set.empty); compared("b, a disabled","b",none,None,Set(f.shared,f.sharedRare)) } finally s.enable("a")
      // Unit WF (the wide filter), N1: the same states under each filter, where the walk tests the piece itself: who
      // may be found is decided for a walked piece as the relation decides it for a session.
      /** [[compared]] under each of the three filters: of the sessions of `expected`, those that pass each. */
      def filtered(label: String,reader: String,expected: Set[UUID]): Unit =
        for((name,filter,passing) <- List(("project main",project("main"),Set(f.plain,f.again,f.shared,f.unread)),("project rare",project("rare"),Set(f.rare,f.sharedRare)),("a generated tag",none.copy(tags=List("wordtag")),Set(f.grown,f.rewritten))))
          compared(s"$label, $name",reader,filter,None,expected.intersect(passing))
      filtered("b","b",f.admitted)
      filtered("c","c",Set(f.unread))
      s.chooseIndexing("b",false)
      try { filtered("a, b's indexing off","a",f.own); filtered("b, b's indexing off","b",f.own) } finally s.chooseIndexing("b",true)
      s.disable("b")
      try { filtered("a, b disabled","a",f.own); filtered("b, b disabled","b",Set.empty) } finally s.enable("b")
      s.disable("a")
      try { filtered("a, a disabled","a",Set.empty); filtered("b, a disabled","b",Set(f.shared,f.sharedRare)) } finally s.enable("a")
      // The other owner in a group of its own with a fourth user: the reader is in no group with either, and reads
      // neither; the fourth user reads the other owner's session.
      fourth(s) {
        filtered("a, the other owner in a group with a fourth user","a",f.admitted); filtered("c, in a group with a fourth user","c",Set(f.unread)); filtered("the fourth user","d",Set(f.unread))
        compared("the fourth user","d",none,None,Set(f.unread))
      }
      filtered("a, as before","a",f.admitted)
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
    "specified: unit AL (the admitted list), C2 (the word leg): with an owner disabled the word leg of the walk without a filter and a scope reads, in each of its forms, the reader's own pieces that hold the word and no piece of the disabled owner's sessions, which hold it too" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      s.disable("b")
      try {
        // The case before this one left the reader a window of pieces of its own, and fewer than half of the
        // published sessions: the vector leg is full, and the form of the word leg is the memory's choice.
        val truth=matching(s,"a",none,"needle")
        assert(oracle(s,"a").size>=window && truth.nonEmpty,s"${truth.size} of the reader's own pieces hold the word")
        assertEquals(hidden(s,List(f.shared,f.sharedRare),2.0)._2,30,"the lists of the disabled owner's sessions hold the word")
        val statement=module.candidates(admission(s,"a"),hybrid("needle"),form,VectorWay.Index)
        for((memory,byWords) <- List((roomy,false),(tight,true))) {
          val rows=relations(s,statement,memory,"ann","matched","lexical")
          assertEquals((wordIndexForm(s,statement,memory),rows("ann").size,rows("matched").toSet,rows("lexical").toSet),(byWords,window,truth.toSet,truth.take(window).toSet),s"b disabled, $memory")
        }
      } finally s.enable("b")
    },
    "specified: unit WF (the wide filter), N2, who may be found, the word leg: in way Index under a filter the word leg reads the reader's admitted pieces that hold the text and no other, and no other is a candidate, where rows of sessions the reader may not read, of a tombstone, of a session without a published generation, of a replaced generation and superseded rows hold it too: for each reader, with an owner's indexing off, with an owner disabled, with the reader disabled and with the other owner in a group of its own with a fourth user; under each filter; in each reach of the word leg; where at most the bound's lists hold the text and where more do, under 64 MB and 4 MB; for a word and for a phrase; where the vector leg is shorter than a window today's reach reads no list; and a list of a profile of another space is no piece of today's reach" -> { (s,f) =>
      // A window of the reader's pieces under one filter, so that the word leg of today's reach reads there.
      publish(s,"a","filler main","main",window,0.8,0.0005)
      s.db.transaction { c => Sql.exec(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex); Sql.exec(c,"ANALYZE") }
      val form=stored(s)
      val filters=List("project main" -> project("main"),"project rare" -> project("rare"),"a generated tag" -> none.copy(tags=List("wordtag")))
      val (word,phrase)=("needle","\"needle thread\"")
      // What is hidden holds the words: the sessions of the owner the reader may not read, the tombstone, the session
      // without a published generation, the replaced generation and the superseded rows.
      def holds(condition: String,args: Sql.Param*): Int = count(s,s"SELECT count(*) FROM ch_search_words w WHERE w.words @@ to_tsquery('english','needle <-> thread') AND $condition",args*)
      assert(List(holds("w.session_id=?",f.unread),holds("w.session_id=?",f.gone),holds("w.session_id=?",f.unpublished),holds("w.generation=?",f.replaced),holds("w.generation=?",f.origin)).forall(_>0),"each kind of hidden row holds the words")
      // The reads: by the bounded read, where at most the bound's lists of the whole archive hold the words; and by
      // each of today's forms, under a bound that fewer lists pass and that the reader's admitted pieces do.
      val most=matching(s,"a",project("main"),word).size
      val all=count(s,"SELECT count(*) FROM ch_search_words w WHERE w.words @@ to_tsquery('english','needle & thread')")
      assert(most>=window && most<all && all<=LexicalRanking.production.hybridPieces,s"$most admitted pieces under the widest filter, $all lists that hold the words")
      val reads=List(("at most the bound's lists",retrieval(s),roomy),("more lists than the bound, 64 MB",retrieval(s,bounded(most)),roomy),("more lists than the bound, 4 MB",retrieval(s,bounded(most)),tight))
      /** The word leg of `reader` under each filter, for each text, reach and read: `relabelled` are admitted
        * pieces whose search row and list are labelled with a profile of no registered space. */
      def legs(label: String,reader: String,texts: List[String]=List(word),relabelled: Set[UUID]=Set.empty): Unit = for((name,filter) <- filters; text <- texts) {
        val admitted=oracle(s,reader,filter).map(_.id).toSet
        val truth=matching(s,reader,filter,text)
        for(reach <- WordReach.values.toList; (kind,module,memory) <- reads) {
          val clue=s"$label, $name, `$text`, $reach, $kind"
          val rows=relations(s,module.candidates(admission(s,reader,filter),reaching(text,reach),form,VectorWay.Index),memory,"ann","matched","lexical","scored")
          // The vector leg: admitted pieces of a compatible profile alone, at most a window of them.
          assert(rows("ann").size<=math.min(window,(admitted--relabelled).size) && rows("ann").toSet.subsetOf(admitted--relabelled),s"$clue: the vector leg has ${rows("ann").size} rows, of ${(admitted--relabelled).size} admitted pieces")
          // Today's reach reads the lists where the vector leg has a window, and those of a compatible profile.
          val reading=reach==WordReach.Every || rows("ann").size>=window
          if((admitted--relabelled).size>=window) assertEquals(rows("ann").size,window,s"$clue: the vector leg has no window, of ${(admitted--relabelled).size} admitted pieces")
          val expected=if(!reading) Nil else if(reach==WordReach.Embedded) truth.filterNot(relabelled) else truth
          assertEquals((rows("matched").toSet,rows("lexical").toSet),(expected.toSet,expected.take(window).toSet),clue)
          assert(rows("scored").toSet.subsetOf(admitted),s"$clue: a candidate that is no admitted piece")
        }
      }
      legs("a","a",List(word,phrase)); legs("b","b"); legs("c","c")
      assertEquals((oracle(s,"a",project("main")).size>=window,matching(s,"c",project("main"),word).size,matching(s,"a",project("rare"),phrase).size),(true,52,20),"the pieces under the filters: a window and more of the reader's under one, where today's reach reads; fewer elsewhere")
      s.chooseIndexing("b",false)
      try { legs("a, b's indexing off","a"); legs("b, b's indexing off","b") } finally s.chooseIndexing("b",true)
      s.disable("b")
      try { legs("a, b disabled","a"); legs("b, b disabled","b") } finally s.enable("b")
      s.disable("a")
      try { legs("a, a disabled","a"); legs("b, a disabled","b") } finally s.enable("a")
      fourth(s) { legs("a, the other owner in a group with a fourth user","a"); legs("c, in a group with a fourth user","c"); legs("the fourth user","d") }
      // A list of a profile of another space: no piece of today's reach, in the vector leg or in the word leg; the
      // wider reach, which tests no profile, has it by its words.
      val victim=matching(s,"a",project("main"),word).head
      val profile=s.config.profile
      s.db.transaction { c =>
        Sql.exec(c,"UPDATE ch_search_chunks SET profile='piece-plan-other-space' WHERE id=?",victim)
        Sql.exec(c,"UPDATE ch_search_words SET profile='piece-plan-other-space' WHERE id=?",victim); ()
      }
      try legs("a, a list of another space's profile","a",List(word,phrase),Set(victim)) finally s.db.transaction { c =>
        Sql.exec(c,"UPDATE ch_search_chunks SET profile=? WHERE id=?",profile,victim)
        Sql.exec(c,"UPDATE ch_search_words SET profile=? WHERE id=?",profile,victim); ()
      }
    }
  )

  // ---- A session whose revisions differ in what a filter asks ----

  /** `session`, of reader `a`: stored at an earlier revision under the project `early` and published there (`root`),
    * then stored at a later revision under the project `late`, with more messages, and published again by a
    * worker that leaves the pieces of the unchanged messages where they are: the published generation holds them
    * as pieces of the earlier origin, whose search rows and lists keep the earlier generation and revision. It
    * has `pieces` pieces, each within 0.96 rad of the query (the worker's vectors). Beside it two sessions of one
    * revision each, their pieces from 1.2 rad on, so that a piece of `session` that passes a walk's test is in the
    * walk's window: one under `late`, which with `session`'s pieces makes a window, and one of a window's pieces
    * under `early`. So the exact search has a window of pieces under either project, and the word leg of today's
    * reach reads. */
  private final case class Moved(session: UUID,root: UUID,pieces: Int)
  private def moved(s: PostgresStore): Moved = {
    import SearchWordsFixtures.{drain,messages,request,worker}
    val steady=worker(s.postgres,s.config,false)
    def under(project: String,stored: IngestRequest): IngestRequest = stored.copy(metadata=stored.metadata.copy(project=Some(project)))
    val (first,grown)=(130,200)
    val session=s.postgres.ingest("a",under("early",request(messages(first,"needle thread moved"),None,0))).sessionId
    drain(steady)
    val root=published(s,session)
    s.postgres.ingest("a",under("late",request(messages(grown,"needle thread moved"),Some(s.postgres.headSnapshot("a",session).source),1)))
    drain(steady)
    assertNotEquals(published(s,session),root)
    publish(s,"a","beside late","late",window-grown,1.2,0.0002)
    publish(s,"a","beside early","early",window,1.2,0.0002)
    s.db.transaction { c => Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)); Sql.exec(c,"ANALYZE") }
    Moved(session,root,grown)
  }

  cases("a session whose revisions differ in their project",moved)(
    "specified: unit WF (the wide filter), ruling 16, a piece of an earlier origin under a filter: where a session is published at a later revision that holds pieces of an earlier origin, and the two revisions differ in their project, way Index tests such a piece by the row of the published revision and not by that of the revision of the piece's own row: under the project of the published revision the pieces of the earlier origin are found, by the walk and by the word leg's bounded read of a text whose words few lists hold together, in each reach; under the project of the earlier revision nothing of the session is found; each answer is the exact search's" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      // The state. Two revisions, the earlier under `early`, the later under `late`; the published generation is of
      // the later one and the root of the earlier; a search row, and its list, is of the earlier origin at the
      // earlier revision or of the published generation at the later.
      val revisions=s.db.transaction(c => Sql.rows(c,"SELECT revision,metadata->>'project' FROM ch_revision_info WHERE session_id=? ORDER BY revision",f.session)(r => r.getInt(1) -> r.getString(2)))
      val (earlier,later)=revisions match { case List((one,"early"),(two,"late")) => (one,two); case other => fail(s"the revisions and their projects: $other") }
      val current=published(s,f.session)
      assertEquals(s.db.transaction(c => Sql.rows(c,"SELECT id,revision FROM ch_generations WHERE id=ANY(?::uuid[])",literal(List(f.root,current)))(r => uuid(r,1) -> r.getInt(2))).toMap,Map(f.root -> earlier,current -> later),"each generation's revision")
      val rows=s.db.transaction(c => Sql.rows(c,"SELECT sc.id,sc.generation,sc.revision,w.generation,w.revision FROM ch_search_chunks sc JOIN ch_search_words w ON w.id=sc.id WHERE sc.session_id=?",f.session)(r => (uuid(r,1),(uuid(r,2),r.getInt(3)),(uuid(r,4),r.getInt(5)))))
      assert(rows.forall((_,row,list) => row==list && (row==(f.root,earlier) || row==(current,later))),"each search row of the session and its list: of the earlier origin at its revision, or of the published generation at its own")
      val ofRoot=rows.collect { case (id,(generation,_),_) if generation==f.root => id }.toSet
      // The exact search: under the later project every piece of the session, those of the earlier origin among
      // them; under the earlier project none of it, and pieces that all lie farther from the query than each of
      // the session's, so that a piece of the session that passed a walk's test there would be in its window.
      val (late,early)=(oracle(s,"a",project("late")),oracle(s,"a",project("early")))
      val pieces=late.collect { case piece if piece.session==f.session => piece.id }.toSet
      val held=pieces.intersect(ofRoot)
      assertEquals((pieces.size,held.nonEmpty,(pieces--held).nonEmpty,early.count(_.session==f.session)),(f.pieces,true,true,0),s"the session's pieces by the exact search, ${held.size} of them of the earlier origin")
      assert(early.nonEmpty && late.filter(_.session==f.session).forall(_.distance<early.head.distance),"each piece of the session lies nearer the query than every piece under the earlier project")
      // A text whose words few lists hold together: lists of the session alone, those of pieces of the earlier
      // origin among them.
      val word="gateway"
      val holding=s.db.transaction(c => Sql.rows(c,"SELECT w.id FROM ch_search_words w WHERE w.words @@ websearch_to_tsquery('english',?)",WordRule.websearch(word))(uuid(_,1))).toSet
      assert(holding.subsetOf(rows.map(_._1).toSet) && holding.intersect(held).nonEmpty && holding.size<=LexicalRanking.production.hybridPieces,s"${holding.size} lists hold `$word`, ${holding.intersect(held).size} of them of pieces of the earlier origin")
      // What is not the exact search's, cell by cell: the case fails with all of it.
      val found=List.newBuilder[String]
      def sized(ids: Iterable[UUID]): String = { val all=ids.toSet; s"${all.size} pieces, ${all.intersect(pieces).size} of the session, ${all.intersect(held).size} of its earlier origin" }
      /** Under `filter`: the walk's pieces and the word leg's are the exact search's, in each mode, reach and
        * memory, the session's pieces among them being `expected`; and the bounded read has the lists that hold
        * the word, which are few, so that the leg's rows are those of its first branch, over that read. */
      def compared(label: String,filter: SearchFilter,expected: Set[UUID]): Unit = {
        val built=admission(s,"a",filter)
        assert(built.session.isDefined,s"$label: the admission has the select for one session")
        val truth=oracle(s,"a",filter)
        val admitted=truth.map(_.id).toSet
        assertEquals((truth.size,admitted.intersect(pieces)),(window,expected),s"$label: the exact search has a window of pieces, and these of the session")
        // The walk's test: by meaning and in hybrid mode without a word.
        for(text <- List(semantic,wordless)) {
          val walked=scored(s,module.candidates(built,text,form,VectorWay.Index))
          if(walked!=truth) found+=s"$label, the walk, ${text.mode}: ${sized(walked.map(_.id))}; the exact search: ${sized(admitted)}"
        }
        // The word leg: its bounded read, whose rows are tested as the walk's are.
        val matches=matching(s,"a",filter,word)
        assertEquals(matches.toSet,holding.intersect(expected),s"$label: the exact search's pieces that hold `$word`")
        for(reach <- WordReach.values.toList; memory <- List(roomy,tight)) {
          val clue=s"$label, the word leg, `$word`, $reach, $memory"
          val statement=module.candidates(built,reaching(word,reach),form,VectorWay.Index)
          val legs=relations(s,statement,memory,"ann","matched","lexical","scored")
          val bounded=read(s,statement,"SELECT (SELECT count(*) FROM lists),(SELECT f.yes FROM few f)",memory)(r => (r.getInt(1),r.getBoolean(2)))
          if(bounded!=List((holding.size,true))) found+=s"$clue: the bounded read's rows, and whether they are few: $bounded, of ${holding.size} lists that hold the word"
          if((legs("matched").toSet,legs("lexical").toSet)!=(matches.toSet,matches.take(window).toSet)) found+=s"$clue: matched ${sized(legs("matched"))}, lexical ${sized(legs("lexical"))}; the exact search: ${sized(matches)}"
          if(legs("ann").toSet!=admitted || legs("scored").toSet!=admitted) found+=s"$clue: the vector leg ${sized(legs("ann"))}, the candidates ${sized(legs("scored"))}; the exact search: ${sized(admitted)}"
        }
      }
      // Under the project of the published revision every piece of the session is found, those of the earlier
      // origin among them; under the project of the earlier revision, which the published one is not of, none.
      compared("the project of the published revision",project("late"),pieces)
      compared("the project of the earlier revision",project("early"),Set.empty)
      val all=found.result()
      assert(all.isEmpty,all.mkString(s"${all.size} answers are not the exact search's:\n","\n",""))
    }
  )

  cases("the archive",plant)(
    "specified: OR.R3, OR.R6: in way Index the vector index is the ordered access path under the limit; without a filter the admission is one hashed sub-plan read once from admitted and no join, and nothing of the reader is read outside admitted; under a filter the walk tests the piece itself and no relation of the admitted sessions is executed; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s); val (relation,index)=vectorAccess(s)
      for(filter <- List(none,project("rare")); text <- List(semantic,wordless); (generic,memory) <- kinds) {
        val statement=module.candidates(admission(s,"a",filter),text,form,VectorWay.Index)
        val executed=plan(s,statement,everything,generic,memory)
        val label=s"$filter, ${text.mode}, generic $generic, $memory"
        def described: String = s"$label\n$executed"
        // Since unit WF of the campaign of the embedding models (the wide filter) a walk under a filter without a
        // scope tests each piece itself, by the admission's select for one session, and its statement has no
        // relation of the admitted sessions. What this case held of `admitted` in the cells under the filter (the
        // reader's relations read inside it alone, it one sub-plan executed once, the membership one hashed
        // sub-plan read once from it) holds no longer there, and holds without a filter as it did. Under the filter
        // what holds in its place is the parts (a) to (c) of that unit's case P1: no relation is executed, the
        // owners are selected once for the walk's test, and a session's rows are read at most once a tested piece,
        // by their keys where the planner is not offered a sequential scan.
        val itself=filter!=none
        if(itself) { val found=new Findings; walkedItself(found,s,RankedSearches.placed(executed),keyed(s,statement,everything,generic,memory),label,executed); found.assertNone() }
        else decidedOnce(executed,ofReader,label)
        val leg=of(RankedSearches.placed(executed),"ann")
        val root=leg.find(node => str(node,"Subplan Name")=="CTE ann").getOrElse(fail(described))
        val scan=leg.filter(node => str(node,"Relation Name")==relation) match { case List(one) => one; case _ => fail(described) }
        assertEquals((str(scan,"Node Type"),str(scan,"Index Name"),str(scan,"Order By").contains("<=>")),("Index Scan",index,true),described)
        val down=path(root,scan)
        val limit=down.lastIndexWhere(node => str(node,"Node Type")=="Limit")
        assert(limit>=0 && !down.drop(limit).exists(node => str(node,"Node Type").contains("Sort")),s"the index scan under the limit, no sort between\n$described")
        assertEquals(num(down(limit),"Actual Rows"),window.toLong,described)
        if(!itself) assertEquals(leg.filter(node => str(node,"CTE Name")=="admitted").map(node => (str(node,"Parent Relationship"),loops(node))),List(("SubPlan",1L)),s"the membership: one sub-plan over admitted, read once\n$described")
        if(!itself) assert(leg.exists(node => str(node,"Filter").contains("hashed SubPlan")),s"the membership is hashed\n$described")
      }
    },
    "specified: unit AL (the admitted list), C0: in way Index without a filter and without a scope the plan of admitted reads no generation, asks for an owner's indexing preference at most once a user and scans the sources once; and what OR.R3 and OR.R6 hold of a plan of this way holds beside that: nothing of the reader is read outside admitted, which is one sub-plan executed once, and the membership is one hashed sub-plan read once from it; by meaning, in hybrid mode without a word and in hybrid mode with a word in each reach of the word leg; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      // What the plan of this statement showed on production on 2026-12-09, at the fixture's size: before the unit a
      // generation was read and a preference asked for once for each of the reader's sessions, 96 here, of three users.
      val form=stored(s); val module=retrieval(s)
      val (users,sources)=(count(s,"SELECT count(*) FROM ch_users").toLong,count(s,"SELECT count(*) FROM ch_sources").toLong)
      val failures=List.newBuilder[String]
      var (failed,recorded)=(Set.empty[String],Set.empty[String])
      /** Holds `holds`, or records what the plan of the cell `label` showed; the first plan that fails a check of
        * the kind `kind` is recorded whole, once. */
      def check(holds: Boolean,kind: String,label: String,clue: => String,executed: => String): Unit = if(!holds) {
        val shown= !failed(kind) && !recorded(label)
        failures+=s"$kind, $label: $clue"+(if(shown) s"\nthe plan:\n$executed" else "")
        failed+=kind
        if(shown) recorded+=label
      }
      // With a word the walk holds the same list since the unit's second step, whatever the reach of its word leg.
      for(text <- List(semantic,wordless)++WordReach.values.toList.map(reaching("half",_)); (generic,memory) <- kinds) {
        val executed=plan(s,module.candidates(admission(s,"a"),text,form,VectorWay.Index),everything,generic,memory)
        val label=s"${text.mode}${text.words.fold("")(_ => s" with a word, ${text.reach}")}, generic $generic, $memory"
        val placed=RankedSearches.placed(executed)
        def scans(relation: String): List[Json] = of(placed,"admitted").filter(node => str(node,"Relation Name")==relation)
        def described(nodes: List[Json]): String = nodes.map(node => s"${str(node,"Node Type")} of ${loops(node)} loops and ${examined(node)} rows").mkString("; ")
        // (a) The generation's row is the row's own test's to read (GenerationRows.publishedPiece), not the list's.
        val generations=scans("ch_generations")
        check(generations.isEmpty,"(a)",label,s"the plan of admitted reads the generations: ${described(generations)}",executed)
        // (b) The preference is the owner's: asked of the users, not of each session.
        val preferences=scans("ponygirls_indexing_preferences")
        check(preferences.nonEmpty && preferences.map(loops).sum<=users,"(b)",label,s"the plan of admitted asks for an indexing preference ${preferences.map(loops).sum} times, of $users users: ${described(preferences)}",executed)
        // (c) One pass over the sources.
        val listed=scans("ch_sources")
        check(listed.map(loops)==List(1L) && listed.map(examined).sum<=sources,"(c)",label,s"the plan of admitted does not scan the sources once, examining at most the $sources of them: ${described(listed)}",executed)
        // (d) What the case of OR.R3 and OR.R6 holds of a plan of this way, by its own assertions.
        check(Try(decidedOnce(executed,ofReader,label)).isSuccess,"(d)",label,"a relation of the reader is scanned outside admitted, or admitted is not one sub-plan that is executed once and read",executed)
        val leg=of(placed,"ann")
        val membership=leg.filter(node => str(node,"CTE Name")=="admitted").map(node => (str(node,"Parent Relationship"),loops(node)))
        check(membership==List(("SubPlan",1L)),"(d)",label,s"the membership is not one sub-plan over admitted, read once: $membership",executed)
        check(leg.exists(node => str(node,"Filter").contains("hashed SubPlan")),"(d)",label,"the membership is not hashed",executed)
      }
      val found=failures.result()
      assert(found.isEmpty,found.mkString(s"${found.size} of the plans' checks do not hold:\n","\n",""))
    },
    "specified: unit AL (the admitted list), C5: in way Index with a word leg, without a filter and without a scope, admitted is the list of ids and reads no generation, and the read through both indexes joins lineages, which no other relation reads: where the word index form reads, neither reached nor lineages is executed; where reached reads, lineages is executed once, gives one row a session of admitted and reads the generations at most once an admitted session, and reached reads it once, by a hash or a merge join and never by a loop, under the two word indexes intersected; outside lineages a generation is read under the gate of a row of another origin alone; both forms give the pieces that the exact search admits; for the reader of most sessions and for a reader of few, under 64 MB and 4 MB, in each reach of the word leg, planned with values and generic" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      /** The aliases of the scans of the generations below `node` that stand neither in the plan of `lineages` nor
        * under the gate of a row of another origin (a one-time filter with `<>`: GenerationRows.publishedPiece). */
      def ungated(node: Json,gated: Boolean): List[String] = if(str(node,"Subplan Name")=="CTE lineages") Nil else {
        val here=gated || str(node,"One-Time Filter").contains("<>")
        Option.when(str(node,"Relation Name")=="ch_generations" && !here)(str(node,"Alias")).toList++inputs(node).flatMap(ungated(_,here))
      }
      // Reader a is admitted to 96 of the 106 published sessions, reader c to 10: for c the gate of the form gives
      // the read through both indexes under 64 MB and the word index form under 4 MB.
      for((cell,reader,memory,byWords,sessions) <- List(("the reader of most sessions, 64 MB","a",roomy,true,f.admitted.size),("a reader of few sessions, 64 MB","c",roomy,false,f.hidden.size),("a reader of few sessions, 4 MB","c",tight,true,f.hidden.size)); reach <- WordReach.values.toList; generic <- List(false,true)) {
        val label=s"$cell, $reach"
        val statement=module.candidates(admission(s,reader),reaching("half",reach),form,VectorWay.Index)
        val rows=relations(s,statement,memory,"ann","matched")
        assertEquals((wordIndexForm(s,statement,memory),rows("ann").size,rows("matched").nonEmpty),(byWords,window,true),s"$label: the form, a window of the vector leg, and the word leg reads")
        val executed=plan(s,statement,everything,generic,memory)
        def described: String = s"$label, generic $generic\n$executed"
        decidedOnce(executed,ofReader,label)
        val placed=RankedSearches.placed(executed)
        def root(relation: String): Json = placed.map(_._2).find(node => str(node,"Subplan Name")==s"CTE $relation").getOrElse(fail(s"no relation $relation\n$described"))
        def generations(relation: String): List[Json] = of(placed,relation).filter(node => str(node,"Relation Name")=="ch_generations")
        assertEquals((generations("admitted"),ungated(placed.head._2,false)),(Nil,Nil),s"admitted reads no generation, and outside lineages one is read under the gate alone\n$described")
        val readers=placed.collect { case (relation,node) if str(node,"CTE Name")=="lineages" => (relation,loops(node)) }
        if(byWords) assertEquals((loops(root("reached")),loops(root("lineages")),generations("lineages").map(loops).sum,readers),(0L,0L,0L,List(("reached",0L))),described)
        else {
          assertEquals((loops(root("reached")),loops(root("lineages")),RankedSearches.returned(root("lineages")),readers),(1L,1L,sessions.toLong,List(("reached",1L))),described)
          assert(generations("lineages").nonEmpty && generations("lineages").map(loops).sum<=sessions,s"lineages reads the generations at most once an admitted session\n$described")
          // OR.R11 of this form of the read, as the case of OR.R9 and OR.R11 holds it where reached joins admitted.
          val reached=of(placed,"reached")
          val joins=reached.filter(node => str(node,"Node Type").contains("Join") || str(node,"Node Type")=="Nested Loop").map(node => (str(node,"Node Type"),str(node,"Join Type")))
          assert(joins==List(("Hash Join","Full")) || joins==List(("Merge Join","Full")),s"$joins\n$described")
          assertEquals(reached.filter(node => str(node,"Node Type")=="BitmapAnd").map(inputs(_).map(str(_,"Index Name")).toSet),List(Set(Database.wordIndex,Database.placeIndex)),described)
        }
      }
      // Both forms, for the reader of few: every second piece of its ten sessions holds the word.
      val truth=matching(s,"c",none,"half")
      assertEquals(truth.size,1500)
      for(memory <- List(roomy,tight)) {
        val rows=relations(s,module.candidates(admission(s,"c"),hybrid("half"),form,VectorWay.Index),memory,"matched","lexical")
        assertEquals((rows("matched").toSet,rows("lexical").toSet),(truth.toSet,truth.take(window).toSet),s"a reader of few sessions, $memory")
      }
    },
    "specified: unit WF (the wide filter), P1: in way Index under a filter without a scope the walked piece is tested itself and no relation of the admitted sessions is built: the statement executes no plan of admitted and no node reads one; the users, the members and the indexing preferences are read at most once a user, however many pieces the walk tests; a session's row, its published generation's and the row of that generation's revision are each read at most once a piece that the walk tests, and by their keys in the plan that the planner makes where it is not offered a sequential scan, and nothing of the reader or of a session is read outside the walk; and what OR.R6 holds of the walk holds beside that: the vector index is the ordered access path under the limit, with no sort between, and the leg has a window; by meaning and in hybrid mode without a word; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      // What the plan of this statement showed on production on 2026-12-09 under a project of 7,047 sessions: before
      // the unit the relation of those sessions was built and hashed before the walk's first row, 250 of the page's
      // 421 ms, where the release before tested the walk's rows alone.
      val form=stored(s); val module=retrieval(s); val (relation,index)=vectorAccess(s)
      val found=new Findings
      for(text <- List(semantic,wordless); (generic,memory) <- kinds) {
        val statement=module.candidates(admission(s,"a",project("rare")),text,form,VectorWay.Index)
        val executed=plan(s,statement,everything,generic,memory)
        val label=s"${text.mode}, generic $generic, $memory"
        val placed=RankedSearches.placed(executed)
        // (a) No relation of the admitted sessions is built or read. (b), (c) The walk's own test of a piece. (c) has
        // two parts, for the archive's sizes: its ch_sources has 108 rows in three pages and its ch_generations 110,
        // and for one tested row the planner prices reading each whole (4.70 and 4.10) below a read by a key (two
        // pages, about 8.3). So the executed plan reads both by a sequential scan once a tested row, and only the
        // revision's row by its key; it holds how often each is read. On production the same text is planned with
        // the three primary keys (the plan of 2026-12-09 under the project of 7,047 sessions: ch_sources_pkey on
        // id = ch.session_id, ch_generations_pkey on id = s.published, ch_revision_info_pkey on
        // session_id = ch.session_id and revision = g.revision). That the keys can serve the test is held on the
        // plan that the planner makes of the same statement where it is not offered a sequential scan, which is not
        // executed.
        walkedItself(found,s,placed,keyed(s,statement,everything,generic,memory),label,executed)
        // (d) What the case of OR.R3 and OR.R6 holds of the walk itself, by its own assertions.
        found.check(Try(orderedWalk(placed,relation,index,label)).isSuccess,"(d)",label,"the vector index is not the ordered access path under the limit, with no sort between and a window of rows",executed)
      }
      found.assertNone()
    },
    "specified: unit WF (the wide filter), P2: in way Index under a filter without a scope the word leg first reads the lists that hold the text's words together through the word index, at most one more than its bound of them, and tests the piece of each itself: for a text that at most the bound's lists hold, the relation of the admitted sessions, the choice of the form and the read through both indexes are not executed, the bounded read is executed once, through the word index alone, the lists of the pieces that pass are read by their keys, and matched is the pieces that the exact search admits; a phrase's words are asked of the index together, so that no list is read to compare the words' places before the bound is known, and the phrase is tested on the lists of the admitted pieces alone; for a text without an indexable part the bounded read asks the word index nothing; for a text that more lists hold than the bound the read stops one past it and one of today's two forms reads, as before; the walk beside the leg tests the piece itself; in each reach of the word leg; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      // What the plan of this statement showed on production on 2026-12-09 under a project of 7,047 sessions, for a
      // text that 2,578 lists of the archive hold: before the unit the word leg read the 3,457,469 entries of the
      // index of a list's place for those sessions, 476 of the page's 968 ms, to keep 53 lists.
      val form=stored(s); val module=retrieval(s)
      val bound=LexicalRanking.production.hybridPieces
      val key="ch_search_words_pkey"
      /** The lists of the whole archive that satisfy `query`, whoever owns them. */
      def holding(query: String): Long = count(s,"SELECT count(*) FROM ch_search_words WHERE words @@ to_tsquery('english',?)",query).toLong
      // The typed text; its words together, as the index is asked for them (none: no indexable part); whether at most
      // the bound's lists of the archive hold them. The hidden owner's 3,000 pieces and the 20 extra rows hold `trio`
      // and the phrase; of the three lists of the reader's that hold the phrase's two words, two hold the phrase.
      val texts=List(("trio",Some("trio"),true),("\"amber lantern\"",Some("amber & lantern"),true),("half",Some("half"),false),("-needle",None,false))
      assertEquals((holding("trio"),holding("amber & lantern"),holding("amber <-> lantern"),holding("half")>bound),(3023L,3023L,3022L,true),"the lists of the archive that hold the texts' words")
      // The lists that hold each text's words together, and the reader's admitted pieces among them: the pieces whose
      // lists the first branch of matched reads by their keys.
      val held=texts.collect { case (text,Some(words),_) => text -> holding(words) }.toMap
      val passing=Map("trio" -> matching(s,"a",project("rare"),"trio").size.toLong,"\"amber lantern\"" -> matching(s,"a",project("rare"),"amber lantern").size.toLong)
      assertEquals(passing.values.toList,List(3L,3L),"the reader's pieces that hold the words together")
      val found=new Findings
      for((text,together,few) <- texts; reach <- WordReach.values.toList; (generic,memory) <- kinds) {
        val statement=module.candidates(admission(s,"a",project("rare")),reaching(text,reach),form,VectorWay.Index)
        val executed=plan(s,statement,everything,generic,memory)
        val planned=keyed(s,statement,everything,generic,memory)
        val label=s"`$text`, $reach, generic $generic, $memory"
        val placed=RankedSearches.placed(executed)
        def root(relation: String): Option[Json] = placed.map(_._2).find(node => str(node,"Subplan Name")==s"CTE $relation")
        def ran(relation: String): Option[Long] = root(relation).map(loops)
        /** The indexes of the lists that the plan of `relation` names in a node that ran, or in one that did not. */
        def listIndexes(relation: String,ran: Boolean): Set[String] = of(placed,relation).filter(node => str(node,"Index Name").startsWith("ch_search_words") && (loops(node)>0)==ran).map(str(_,"Index Name")).toSet
        // The bounded read: through the word index alone, once, to one past the bound, with no list read again to
        // compare the places of a phrase's words; for a text without an indexable part its scan never runs.
        val scanned=of(placed,"lists").filter(node => str(node,"Relation Name")=="ch_search_words")
        together match {
          case Some(words) =>
            found.check(ran("lists").contains(1L) && listIndexes("lists",true)==Set(Database.wordIndex) && listIndexes("lists",false).isEmpty && scanned.map(node => (str(node,"Node Type"),loops(node),num(node,"Rows Removed by Index Recheck")))==List(("Bitmap Heap Scan",1L,0L)),
              "the bounded read",label,s"it is not one read through the word index alone, without a list removed by a recheck: executed ${ran("lists")} times; ${told(of(placed,"lists").filter(node => str(node,"Relation Name").nonEmpty || str(node,"Index Name").nonEmpty))}; removed by a recheck: ${scanned.map(num(_,"Rows Removed by Index Recheck"))}",executed)
            found.check(root("lists").map(RankedSearches.returned).contains(math.min(held(text),bound+1L)),"the bounded read",label,s"its rows are ${root("lists").map(RankedSearches.returned)}, of ${held(text)} lists that hold the words `$words` together and a bound of $bound",executed)
          case None =>
            found.check(listIndexes("lists",true).isEmpty && listIndexes("lists",false)==Set(Database.wordIndex) && scanned.nonEmpty && scanned.forall(loops(_)==0),"the bounded read",label,s"it asks the word index for a text without an indexable part: ${told(of(placed,"lists").filter(node => str(node,"Relation Name").nonEmpty || str(node,"Index Name").nonEmpty))}",executed)
        }
        // Which read gives matched its rows. At most the bound's lists: the bounded read's rows, each tested itself,
        // and the lists of those that pass by their keys; nothing of the relation's forms is executed. More, or no
        // indexable part: one of today's forms, and the bounded read's rows are not read again.
        val again=of(placed,"matched").filter(node => str(node,"CTE Name")=="lists").map(loops)
        if(few) {
          found.check((ran("admitted"),ran("form"),ran("reached"))==(Some(0L),Some(0L),Some(0L)),"the relation's forms",label,s"the relation admitted, the choice of the form and the read through both indexes are executed ${(ran("admitted"),ran("form"),ran("reached"))} times",executed)
          val fetched=of(placed,"matched").filter(node => str(node,"Index Name")==key && loops(node)>0)
          found.check(again==List(1L) && listIndexes("matched",true)==Set(key) && listIndexes("matched",false)==Set(Database.wordIndex,key) && fetched.map(node => (str(node,"Node Type"),loops(node)))==List(("Index Scan",passing(text))),
            "matched",label,s"its rows are not the bounded read's, each list of a piece that passed read by its key, ${passing(text)} of them: the bounded read's rows read $again times; ${told(of(placed,"matched").filter(node => str(node,"Index Name").startsWith("ch_search_words")))}",executed)
          testedItself(found,s,placed,planned,"matched",root("lists").fold(0L)(RankedSearches.returned),label,executed)
        } else {
          val byWords=together.isEmpty || memory==tight
          found.check((ran("admitted"),ran("form"),ran("reached"))==(Some(1L),Some(1L),Some(if(byWords) 0L else 1L)),"the relation's forms",label,s"the relation admitted, the choice of the form and the read through both indexes are executed ${(ran("admitted"),ran("form"),ran("reached"))} times, where the word index form reads: $byWords",executed)
          found.check(again==List(0L) && listIndexes("matched",true)==Set(if(byWords) Database.wordIndex else key),"matched",label,s"it is not read in today's form alone (the word index form: $byWords): the bounded read's rows read $again times; ${told(of(placed,"matched").filter(node => str(node,"Index Name").startsWith("ch_search_words")))}",executed)
        }
        // The walk beside the leg tests the piece itself, whichever read the word leg takes.
        testedItself(found,s,placed,planned,"ann",walkTested(s,placed),label,executed)
      }
      found.assertNone()
      // The rows: the pieces that the exact search admits and whose words satisfy the text, and the best of them.
      for((text,sized) <- texts.map(_._1).zip(List(3,2,4500,2)); reach <- WordReach.values.toList; memory <- List(roomy,tight)) {
        val truth=matching(s,"a",project("rare"),text)
        val rows=relations(s,module.candidates(admission(s,"a",project("rare")),reaching(text,reach),form,VectorWay.Index),memory,"matched","lexical")
        assertEquals((truth.size,rows("matched").toSet,rows("lexical").toSet),(sized,truth.toSet,truth.take(window).toSet),s"`$text`, $reach, $memory")
      }
    },
    "specified: unit WF (the wide filter), P3, the bound of the bounded read is the word leg's own: with the bound 3, in way Index under a filter, a text that three lists of the whole archive hold, the reader's or not, is read by the bounded read, and the reader's pieces among them are the leg's candidates; a text that four lists hold is read by one of today's forms, as before, whose bound counts the reader's admitted pieces alone: three of them are its candidates, four give none outside the vector leg's rows; the bounded read gives at most four rows; under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s,bounded(3))
      /** The piece at the place `ordinal` of the session `key` of the archive, and the word that it holds and no
        * other piece does (PieceArchive: `u` and the piece's place in the archive). */
      def unique(key: String,ordinal: Int): (UUID,String) = {
        val (piece,word)=s.db.transaction(c => Sql.one(c,"SELECT ch.id,substring(ch.value->>'text' from 'u[0-9]+$') FROM ch_chunks ch JOIN ch_sources src ON src.published=ch.generation WHERE src.source_key=? AND ch.ordinal=?",key,ordinal)(r => (uuid(r,1),r.getString(2)))).getOrElse(fail(s"no piece $ordinal of $key"))
        assertEquals(count(s,"SELECT count(*) FROM ch_search_words WHERE words @@ websearch_to_tsquery('english',?)",word),1,s"the lists that hold $word")
        (piece,word)
      }
      // Four pieces of the last session of `rare`, which lies outside every window, and one of the hidden owner's.
      val own=List(100,101,102,104).map(unique("piece-plan-4-29",_))
      val (_,foreign)=unique("piece-plan-0-0",5)
      def either(words: List[String]): String = words.mkString(" or ")
      val (trio,quad)=(matching(s,"a",project("rare"),"trio").toSet,matching(s,"a",project("rare"),"quad").toSet)
      assertEquals((trio.size,quad.size),(3,4))
      // (the text, the reader's admitted pieces that hold it, the lists of the whole archive that hold it)
      val texts=List(("trio",trio,3023),("quad",quad,3024),(either(own.take(3).map(_._2)),own.take(3).map(_._1).toSet,3),(either(own.map(_._2)),own.map(_._1).toSet,4),
        (either(own.take(2).map(_._2):+foreign),own.take(2).map(_._1).toSet,3),(either(own.take(3).map(_._2):+foreign),own.take(3).map(_._1).toSet,4))
      val built=admission(s,"a",project("rare"))
      // The answers, which the unit does not change: at most three admitted pieces are the leg's candidates.
      for((text,admitted,lists) <- texts; memory <- List(roomy,tight)) {
        assertEquals((matching(s,"a",project("rare"),text).toSet,count(s,"SELECT count(*) FROM ch_search_words WHERE words @@ websearch_to_tsquery('english',?)",WordRule.websearch(text))),(admitted,lists),s"`$text`: the fixture")
        val rows=relations(s,module.candidates(built,hybrid(text),form,VectorWay.Index),memory,"ann","matched","lexical","scored")
        val candidates=if(admitted.size<=3) admitted else Set.empty[UUID]
        assertEquals((rows("ann").size,rows("matched").toSet,rows("lexical").toSet,rows("scored").toSet--rows("ann").toSet),(window,admitted,candidates,candidates),s"`$text`, $memory")
      }
      // The bounded read: at most one more row than the bound, and at most the bound's lists exactly where three hold the text.
      for((text,_,lists) <- texts; memory <- List(roomy,tight)) {
        val gave=read(s,module.candidates(built,hybrid(text),form,VectorWay.Index),"SELECT (SELECT count(*) FROM lists),(SELECT f.yes FROM few f)",memory)(r => (r.getInt(1),r.getBoolean(2)))
        assertEquals(gave,List((math.min(lists,4),lists<=3)),s"`$text`, $memory: the rows of the bounded read, and whether they are at most the bound")
      }
    },
    "specified: unit WF (the wide filter), P4: which way a search under a filter takes is decided once, by the count before the leg: a read whose filter leaves more pieces than the exact bound sends the count and then the walk, and no statement of it asks how many sessions are admitted but where the word leg chooses between today's two forms; by meaning, in hybrid mode without a word and with one, for a text of few lists, of many, a phrase and a text without an indexable part" -> { (s,f) =>
      val form=stored(s)
      val recorded=new RecordedStatements(Some(s"-c work_mem=$roomy"))
      val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
      try {
        val budget=SemanticLegBudget.production.copy(exactScanChunks=5000)
        val module=retrieval(s,budget=budget)
        val built=admission(s,"a",project("rare"))
        val page=SearchQuery("",SearchMode.Semantic,none,10,0)
        val (counts,chooses)=("count(*) FROM admitted","form AS MATERIALIZED(SELECT 2*(SELECT count(*) FROM admitted)>=")
        for((label,text) <- List("by meaning" -> semantic,"hybrid, no word" -> wordless,"hybrid, a word of few lists" -> hybrid("trio"),"hybrid, a word of many lists" -> hybrid("half"),"hybrid, a phrase" -> hybrid("\"amber lantern\""),"hybrid, no indexable part" -> hybrid("-needle"))) {
          val kinds=Map(module.count(built,form).sql -> "count")++List(VectorWay.Index,VectorWay.Sessions).map(way => s.search.pageStatement(module.candidates(built,text,form,way),page).sql -> way.toString)
          recorded.taken()
          val rows=IndexedRead.transaction(db) { c =>
            SemanticLeg.configure(c,budget)
            module.run(c,built,text,form)(s.search.pageStatement(_,page))(_.getLong("ann_rows"))(_.head)
          }
          val sent=recorded.taken().filter(_.contains("ch_search_chunks"))
          assertEquals((sent.map(statement => kinds.getOrElse(statement,fail(s"$label: a statement of no way:\n$statement"))),rows.head),(List("count","Index"),window.toLong),label)
          for(statement <- sent) assertEquals(times(statement,counts),times(statement,chooses),s"$label: the admitted sessions are counted outside the choice of the word leg's form:\n$statement")
          assertEquals(sent.map(times(_,chooses)),List(0,if(text.words.isDefined) 1 else 0),s"$label: the count, and the walk")
        }
      } finally db.close()
    },
    "specified: OR.R7 ([NF] c3, c5, c6): the count and the leg of way Sessions name the search rows once, in a lateral that asks for a session's rows by its id through the sessions' index, once an admitted session, and read those rows alone; nothing of a session is read outside admitted; the count ends at its cap; in the form text a passing row's reference and vector are read by their keys and the count reads neither; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      for((filter,sessions,rows) <- List((project("narrow"),3L,900L),(project("rare"),30L,9000L)); (generic,memory) <- kinds) {
        val built=admission(s,"a",filter)
        val plans=List("the count" -> plan(s,module.count(built,form),"",generic,memory),"the leg" -> plan(s,module.candidates(built,semantic,form,VectorWay.Sessions),everything,generic,memory))
        for((name,executed) <- plans) {
          val label=s"$name, $filter, generic $generic, $memory"
          def described: String = s"$label\n$executed"
          decidedOnce(executed,ofSession,label)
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
        val starved=SemanticLegBudget(1,5000,1000000,64,5000)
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
    },
    "specified: unit AL (the admitted list), ruling 4, a published generation that names no row: a source that is no tombstone, of an owner the reader may read, whose published generation is set and names no row of the generations, which no writer of the server leaves, is a row of the list of ids and none of the relation, and the count that chooses the form of the word leg counts it with the list alone: with as many of them as bring the list to half of the sources whose published generation is set, the walk with the list reads the word lists through the word index where the walk with the relation reads them through both indexes; with either, a search by meaning and a hybrid search with a word have the same candidates and the same rows of the word leg and answer the same page, in the same order with the same total and without a refusal, and nothing is of a session so repointed, whose rows stand as they were and gave the first hit before" -> { (s,f) =>
      // Today's behaviour, held as it is: the list is not given a test of the generation's row, which every search
      // would pay for a state that no writer leaves and in which no answer differs (PostgresSearch.admittedIds).
      val form=stored(s); val module=retrieval(s)
      val texts=List("by meaning" -> semantic,"hybrid with a word" -> hybrid("half"))
      def walk(built: Admission,text: PieceText): SearchStatement = module.candidates(built,text,form,VectorWay.Index)
      /** What a read of `text` under `built` answers through the agents' page, as a door runs it (the read's passes,
        * `PieceRetrieval.run`): the page's rows in their order, each with the total, the leg's rows, the session,
        * the piece, the generation, the revision and the score; or the refusal. */
      def answered(built: Admission,text: PieceText): Either[(String,String),List[(Long,Long,UUID,UUID,UUID,Int,java.math.BigDecimal)]] = Try(IndexedRead.transaction(s.db) { c =>
        Sql.exec(c,s"SET LOCAL work_mem='$roomy'")
        SemanticLeg.configure(c,SemanticLegBudget.production)
        module.run(c,built,text,form)(s.search.pageStatement(_,SearchQuery("",text.mode,none,pageRows,0)))(r =>
          (r.getLong("total"),r.getLong("ann_rows"),r.getObject("session_id",classOf[UUID]),r.getObject("id",classOf[UUID]),r.getObject("generation",classOf[UUID]),r.getInt("revision"),r.getBigDecimal("score")))(_.head._2)
      }).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other }
      // Before: the list and the relation hold the reader's ten sessions. The session to repoint is the reader's
      // first hit by meaning.
      val listed=admission(s,"c"); val joined=listed.copy(ids=None)
      assertEquals((ids(s,walk(listed,semantic),"admitted").toSet,ids(s,walk(joined,semantic),"admitted").toSet),(f.hidden.toSet,f.hidden.toSet))
      val repointed=answered(listed,semantic).toOption.flatMap(_.headOption).map(_._3).getOrElse(fail("the reader's search by meaning has no hit"))
      val (held,absent)=(published(s,repointed),UUID.randomUUID())
      // The archive's sources whose published generation is set: its 106 published sessions and its tombstone. And
      // as many further sources of the reader as bring the list to half of them all: 87.
      val pointers=count(s,"SELECT count(*) FROM ch_sources WHERE published IS NOT NULL")
      assertEquals((f.hidden.size,pointers),(10,107))
      val further=List.fill(pointers-2*f.hidden.size)(UUID.randomUUID())
      assert(f.hidden.contains(repointed) && further.nonEmpty && count(s,"SELECT count(*) FROM ch_generations WHERE id=?",absent)==0,s"$repointed, ${further.size} further sources")
      s.db.transaction { c =>
        Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",absent,repointed)
        Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,published) SELECT x,'c','a published generation that names no row, '||x,? FROM unnest(?::uuid[]) x",absent,literal(further))
      }
      try {
        // What differs: the sessions of admitted, and with them the first of the two counts of the gate, and its choice.
        val (withList,withRelation)=(walk(listed,hybrid("half")),walk(joined,hybrid("half")))
        assertEquals((ids(s,withList,"admitted").toSet,ids(s,withRelation,"admitted").toSet),(f.hidden.toSet++further,f.hidden.toSet-repointed),"the sessions of admitted: with the list, with the relation")
        def gate(statement: SearchStatement): (Long,Long,Boolean) =
          read(s,statement,"SELECT (SELECT count(*) FROM admitted),(SELECT count(*) FROM ch_sources p WHERE p.published IS NOT NULL),(SELECT by_words FROM form)")(r => (r.getLong(1),r.getLong(2),r.getBoolean(3))).head
        // With the list the reader's ten sessions, the repointed one among them, and the 87 further sources, of 194;
        // with the relation the nine sessions whose published generation has its row.
        assertEquals((gate(withList),gate(withRelation)),((97L,194L,true),(9L,194L,false)),
          "the two counts of the gate and the form it gives (true: through the word index): with the list, with the relation")
        // What does not: the rows. No candidate is of the repointed session, and the candidates are the same.
        for((label,text) <- texts) {
          def candidates(built: Admission): List[(UUID,UUID)] = read(s,walk(built,text),"SELECT id,session_id FROM scored")(r => (uuid(r,1),uuid(r,2)))
          val (ofList,ofRelation)=(candidates(listed),candidates(joined))
          assertEquals((ofList.count(_._2==repointed),ofRelation.count(_._2==repointed)),(0,0),s"$label: the candidates of the repointed session, with the list and with the relation")
          assert(ofRelation.size>=window && ofList.toSet==ofRelation.toSet,s"$label: ${ofList.size} candidates with the list, ${ofRelation.size} with the relation, ${ofList.toSet.intersect(ofRelation.toSet).size} of them the same")
        }
        // The word leg, through the word index with the list and through both indexes with the relation: the pieces
        // of the nine sessions that hold the word, as the exact search admits them, and the best of them.
        val truth=matching(s,"c",none,"half")
        assertEquals(truth.size,(f.hidden.size-1)*150)
        for((label,statement) <- List("with the list" -> withList,"with the relation" -> withRelation)) {
          val rows=relations(s,statement,roomy,"matched","lexical")
          assertEquals((rows("matched").toSet,rows("lexical").toSet),(truth.toSet,truth.take(window).toSet),s"the word leg $label")
        }
        // The answers: the same page, of a full leg, with no hit of the repointed session.
        for((label,text) <- texts) {
          val (ofList,ofRelation)=(answered(listed,text),answered(joined,text))
          assert(ofRelation.exists(page => page.nonEmpty && page.forall(row => row._1>=page.size && row._2==window.toLong)),s"$label, with the relation: $ofRelation")
          assertEquals(ofList,ofRelation,s"$label: the page with the list is the page with the relation")
          assert(ofList.exists(_.forall(_._3!=repointed)),s"$label: a hit of the repointed session")
        }
      } finally s.db.transaction { c =>
        Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",held,repointed)
        Sql.exec(c,"DELETE FROM ch_sources WHERE id=ANY(?::uuid[])",literal(further))
      }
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
    }
  )
}
class PieceRetrievalTest extends PieceRetrievalCases(SpaceForm.Text)
class PieceRetrievalPieceTest extends PieceRetrievalCases(SpaceForm.Piece)

/** The digests of what [[PieceRetrieval]] built at the commit unit W started from (fb48d05ba; its id was 329dabf23
  * before the repository's history was rewritten on 2026-12-08), before the reach of its word leg had a name
  * (unit W, W-4 (8)), by the stored form of the configured space: for each ranking or budget and each admission,
  * one digest of the count and of the statements of every text of the case in every way, texts and arguments.
  * Since unit AL of the campaign of the embedding models (the admitted list) the four digests of an admission
  * without a filter and a scope, in each form, are of that unit's tree: there the statements of way Index, eight of
  * the seventeen that a digest holds, have the admitted sessions as the admission's list of ids
  * ([[Admission.ids]]), and the five of them with a word leg have the relation `lineages`, which their `reached`
  * joins. Each is the digest that stood here before the unit once the admission's relation is written in the place
  * of the list, `lineages` is taken out and `reached` joins `admitted`.
  * Since unit WF of that campaign (the wide filter) the twelve digests of an admission under a filter without a
  * scope, in each form, are of that unit's tree: there the statements of way Index, eight of the seventeen that a
  * digest holds, test each row itself by the admission's select for one session ([[Admission.session]]); the
  * three of them without a word leg have no relation `admitted`, and the five with one have the relations `lists`
  * and `few` and a first branch of `matched` over them. [[byRelation]] has the twelve that stood here before that
  * unit: the retrieval builds their statements for the same admissions with no select for one session given, and
  * a case holds that (unit WF, the member). The eight other digests of each form are those of the commit unit W
  * started from. */
private[chronicle] object PieceRetrievalPins {
  def embedded(form: SpaceForm): List[(String,String)] = form match {
    case SpaceForm.Piece => List(
      "the product's, no filter" -> "3f3b5ffe62bb8c810eb0eaa622a6dea8929b359b28e5735a02601c57a8577655",
      "the product's, a project" -> "53e80e5043bf02c98cec8344392fbd83999503044eb91725f3c121c0509e187c",
      "the product's, a tag" -> "579766e69065dea38c15ddce06ba0572c9e4b24816711fa7687b59207beeeaa8",
      "the product's, a project and a branch" -> "bc4c8afba12af1227f46fbd327cfd5b615989c2457cdfe32583bed917bc43f79",
      "the product's, a scope" -> "1e6a5a5aaeaeb21909c33abb0c49d73eae5445f8bc1f2883f605ca791f0c076e",
      "the product's, a scope and a filter" -> "000d86191c04b0ff362c0c8f98e52e40c50426c952a70f208da2bcc313346a9b",
      "the bound 3, no filter" -> "1011e33a7316d3b91813b5aba43c167d60d6602f0ff171ca9eb67e023c9ad324",
      "the bound 3, a project" -> "f32f3350dcaedca6e42629357540b426bdb9900126272278fad94095b70ac06d",
      "the bound 3, a tag" -> "7630ea99c6920eaae678338bf6c1424d575a0ca7c945bc987567a9beae590389",
      "the bound 3, a project and a branch" -> "e1da760598fc26b3dd69edffb03dc0bac164c322d044594799b9030953125f11",
      "the bound 3, a scope" -> "10ce446abc830a1b39f1a0ba9b510aec8744fe5d19605b4057d01dbe4510ce05",
      "the bound 3, a scope and a filter" -> "3015f2b6165b4e855037433c54060e81316abdee657e8bded1259793666b9cae",
      "the largest bound, no filter" -> "0540658ce2190e5906336f31676134935c3d78d717a064f3d3310bdea19e86fc",
      "the largest bound, a project" -> "6f404b30742b51f76bc09884b8cf93fdea3ec82fe5fe1ccf9e34cb2cdea28506",
      "the largest bound, a tag" -> "69db014cb0265f62e3fb6643e3b13f118d18914066ae78c97e091bfbac95c0c7",
      "the largest bound, a project and a branch" -> "77cf83c081514f5fc1fa08f8bf84dae619dd69fdbbd760df50eb555b02e06c60",
      "the largest bound, a scope" -> "20a67579ecd54dc56ad45cc17adcbf94128ce3e2b52118dc6be368a9fd83a050",
      "the largest bound, a scope and a filter" -> "2803f9210fec32627ec6f0561fee4ade4049af7dadd82804c65e544292e4d88d",
      "an exact bound of 5000, no filter" -> "69d213338817cad2179902dc41927e428cd2a8c58ea9a9a4c6a61c9303767951",
      "an exact bound of 5000, a project" -> "05f1ff50dbb402e573165ac68c7301e5bd2b5469bf63bf8adaac5c8c26d9a2f2",
      "an exact bound of 5000, a tag" -> "4cc316a4c748c50cc4a44bd616a9b87435f987d2cfa0a8a6260e706ed43e3565",
      "an exact bound of 5000, a project and a branch" -> "985f78e17b1a73f9b2568e8934b6ac5d5fa312d04bfc8aaf18e3d360c8c2c498",
      "an exact bound of 5000, a scope" -> "c62a5d3221cafc9a71713517e082856840ae1887e62de5e7f016b60c6946cf12",
      "an exact bound of 5000, a scope and a filter" -> "7ad460ec2d16812eee0957fa1830d801dc11d92f0361b17ed6aafac2c4851fd4")
    case SpaceForm.Text => List(
      "the product's, no filter" -> "9b52ab4a5a22c97e8ae5e2a6d0012ac6d03f730415877351859c05bb58a4115d",
      "the product's, a project" -> "5085b727db90b170f68ac56c16553acebc70a736a887171d4f055509614181d5",
      "the product's, a tag" -> "2f79307d8ec38660f8f452be5a95a3d7941d9520de9819f5f9c37a8cab297947",
      "the product's, a project and a branch" -> "a9248ccd2413ae5e357673159aca77961876c334a7c0f45d93a3e7aeca09e2bb",
      "the product's, a scope" -> "9beeeff67f154ff29c5257907c11fc44f8d73e351db368a04ff80cf3696ad861",
      "the product's, a scope and a filter" -> "49d9c092f38ae08328951cce6fe2297cf5a962cbcdf8111326c9c2222f942ca6",
      "the bound 3, no filter" -> "1f1e25d0e41ff4cc162403b6870ef5076b0a791170a432808c23ccd4e77e8083",
      "the bound 3, a project" -> "012ed8e479fd94b05084cf6e62b18274ddb5510f69886837d672e03a1a10f44d",
      "the bound 3, a tag" -> "d38dfba08b37041d846683b927a00ce16287b58cf459564e25dca10bce8dece9",
      "the bound 3, a project and a branch" -> "4c43cde24f03a425120c0c8b58a7342c3a06d05b64bba59d9c86fe3a378dd543",
      "the bound 3, a scope" -> "dcd2a7cf8abf13ac07a5d773f59bda3a4ef5f7fb6f0646d8a1a03de7dd09843a",
      "the bound 3, a scope and a filter" -> "d47de966a217271647c0498d908d01a20c809ef5ab386e3bdf391157533db4bb",
      "the largest bound, no filter" -> "24e372d361c0203fba7e5642e3b273f1a26cd93ab04245d900ff8eafb3ef725f",
      "the largest bound, a project" -> "a006e9371c0120db01344954291c58c7957c0c37631b924369098fae1b724273",
      "the largest bound, a tag" -> "31a0a1d37ccd97662fbaae8700182190e4521202d56ceea2951831d0c57854b8",
      "the largest bound, a project and a branch" -> "0fcd879d253f8c87b3f393a4db668c10477f464fa26c28eda7d982958ef7fa4f",
      "the largest bound, a scope" -> "438b06c9a50da4ead57a7876e81d6b027a112fed5ae193f70c307554e72bde09",
      "the largest bound, a scope and a filter" -> "c707d75ad3e4ef5b89ebdda12655098237de98c2c9387a92f9311f1ce612fc5c",
      "an exact bound of 5000, no filter" -> "0a05286aa7c4b9f6d774ab4d04cd7c5579280d4d1acb438e03609f4f4c81ca13",
      "an exact bound of 5000, a project" -> "72fdbb21ff9914739e0f35c7b7363d02c9e3fc3e013badf9b7493cec6fa52aeb",
      "an exact bound of 5000, a tag" -> "09c55c827d4290d1d47405cd10ee7918053e181920c7ef66e4e65f22333674ee",
      "an exact bound of 5000, a project and a branch" -> "cf98044a44037b4fa26266bc085f80c57dc9b0791588159f3bd6b477bff53d0f",
      "an exact bound of 5000, a scope" -> "6f97c35b98b9c0916cdb75d7e8d644897f4c6b88bea5b716114ed0479425237a",
      "an exact bound of 5000, a scope and a filter" -> "4ceafc341879e8f5db386370b01ef658851854eab0b43b34639fcf29e72a4a96")
  }
  /** The digests of [[embedded]] for an admission under a filter without a scope as they stood before unit WF of
    * the campaign of the embedding models (the wide filter), those of the commit unit W started from: of the
    * statements that ask the relation `admitted` for a row's session, which the retrieval builds for an admission
    * that has no select for one session. */
  def byRelation(form: SpaceForm): List[(String,String)] = form match {
    case SpaceForm.Piece => List(
      "the product's, a project" -> "969b7f0d3fa2cf3a1846c541bb696e9058f4009f2b751b9087efc84e6f106544",
      "the product's, a tag" -> "5f0a6840456851e577f99db8cffc614ef56fe7a59f615bd40954f19d326b81fe",
      "the product's, a project and a branch" -> "20bf3d3aa4dac7cba6063357192f05ea0e8622680b81e0ac4c7c8b46d940431c",
      "the bound 3, a project" -> "13a4a0a1c9c69b0426b6917b267207bfb47405621910f5876cb99688e3aa68b0",
      "the bound 3, a tag" -> "aecfa272d3a9d5958d0dcdab9499ed53d05cf17531de164693dd52e08b94ebee",
      "the bound 3, a project and a branch" -> "81b6dd68882cfac81411ef36fcf8e4a0b2d3d9d7531a399ac5875aeb1ced3a62",
      "the largest bound, a project" -> "ce99e4cca1bc65b9056e0662ebbaaa5b8436e787c0350dfa8bfaff4cd10b8ccc",
      "the largest bound, a tag" -> "490ea036b800a5d18413aa46f752350bf1eb053b80d96ed26a8a59f2c7d92da5",
      "the largest bound, a project and a branch" -> "fff2630fe11279661e9feb1f096ca032041fef82f97b52c33af3a23437da7dfb",
      "an exact bound of 5000, a project" -> "6e023378701ef4460b3f2f9ff4d5c52d380f1d225c5c4c4551afcbfeebdeab19",
      "an exact bound of 5000, a tag" -> "87430fdbea36636731b958bf924a7d34db19975bb29d620d47e8a817d500b639",
      "an exact bound of 5000, a project and a branch" -> "074eaf40ec00a05a2d6958df525856cfb1c12549d59dda3b0199a945aa6d01ee")
    case SpaceForm.Text => List(
      "the product's, a project" -> "0110e8e3a5f4f7c6f164a9eb6662b944e4642896fcc34e909fa36ccccfe13735",
      "the product's, a tag" -> "ed6cab75d3e60c7f8af7b7b89507bdfb60dd99be1ed3b41a330cc28db4d05748",
      "the product's, a project and a branch" -> "8d85b87824c81ad3d5656c834079fdce245b244c63cab3615f95c3c035d8028a",
      "the bound 3, a project" -> "fdd718b7f62db7382b223625eaac9b1f326ab97c11e387c0f18eba8b07547406",
      "the bound 3, a tag" -> "3403d5ab8371f2a86a73baa13e9d8b23a105ae6e151de8dfa246fb94f151bfa6",
      "the bound 3, a project and a branch" -> "ece45b8689d207956515a9ef9a201f4cadff3092708c9565bbbe99ec9a692b7a",
      "the largest bound, a project" -> "ca73a1ac00eef6bc4cc0de53583ffdcea6637e2b37f4101cd4f517b8fa0fd460",
      "the largest bound, a tag" -> "e12d51fbb1de3838bc7210176a69cf8cc4ba1f19ae569a05035cc8261257b61b",
      "the largest bound, a project and a branch" -> "dcfbd0e801656e65a609ef8cafdf073056f8c319a09d99af7b2a905caed99c6e",
      "an exact bound of 5000, a project" -> "2f473bae35e240191b12ddad6fd38adb53f25caa65651a722c7654bdc7492ed1",
      "an exact bound of 5000, a tag" -> "800b3e04256f8e0aff0e47d290972d4c0257f125c34fdb43b1f8d1e471567118",
      "an exact bound of 5000, a project and a branch" -> "000646ccc702ee64052cde26e0470d78db70462e4ebe59cef42161128dc73e58")
  }
}
