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
  /** The admission of the one clause of the typed expression `typed` at the web's door
    * ([[PostgresArchiveIndex.admitted]]). */
  private def clauseAdmission(s: PostgresStore,reader: String,typed: String): Admission = {
    val query=ArchiveQuery(typed,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
    ArchiveClauses.route(query,ArchiveExpression.parse(typed)) match { case ClauseRoute.Clauses(List(one)) => s.archiveIndex.admitted(reader,one.filter); case other => fail(s"$reader, `$typed`: not one clause: $other") }
  }
  /** How a statement tests the row `row` by the select for one session `select` of an admission: the beginning of
    * the test, which the retrieval builds from the select ([[PieceRetrieval]]). */
  private def testedBy(select: String => SearchStatement,row: String): String = s"(${select(s"$row.session_id").sql} AND "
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
  private def plan(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String): String = explained(s,statement,select,generic,memory,"ANALYZE,FORMAT JSON",Nil).mkString("\n")
  /** The plan of that statement which the planner makes where it is not offered a sequential scan
    * (`enable_seqscan` off), planned in the same way and under the same settings, and not executed: what it shows
    * is whether a key can serve a condition, which the executed plan of a table of a few pages does not say (the
    * case P1 of unit WF has the sizes). */
  private def keyed(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String): String = explained(s,statement,select,generic,memory,"FORMAT JSON",List("SET LOCAL enable_seqscan = off")).mkString("\n")
  /** The lines of `EXPLAIN (options)` of `statement` with `select` after its relations, in a read's transaction
    * after `settings`, run as [[plan]] says. */
  private def explained(s: PostgresStore,statement: SearchStatement,select: String,generic: Boolean,memory: String,options: String,settings: List[String]): List[String] = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    SemanticLeg.configure(c,SemanticLegBudget.production)
    settings.foreach(Sql.exec(c,_))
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
      // select for one session, as the web's door gives none for a clause with a field `tag:` (unit WW, the web's
      // wide field, gives it for every other clause under a field). So what the unit changes in a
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
      // stood there before the unit, b670cf94…, as it is since the relation of the admitted sessions under a filter
      // reads the marks of superseded revisions (unit FR of the campaign, the filter's relation): each of the two
      // is the digest of before that unit once the relation's three changes are undone in the statement's text.
      if(form==SpaceForm.Piece) {
        val door=admission(s,"a",none.copy(project=Some("alpha"),tags=List("gen-tag"),after=Some("2026-01-01T00:00:00Z")))
        def text(built: Admission): String = sha256(retrieval(s).candidates(built,hybrid("copper"),stored(s),VectorWay.Index).sql)
        assertEquals((text(door),text(door.copy(session=None))),("99af4b1bb009c6f01a9828f5cc889f453d8cb58d04ee98dcfae63776154388ac","c499f7bf88e09c085ad869b96ff1a86f057bd1a7863a6b9eb757c9bc89582141"))
      }
    }
  }

  test("specified: unit WW (the web's wide field), WW.R10 (c3): where the sessions have many revisions each, here twelve sessions of 21 revisions with the tables analyzed, the test of a walked row reads one row of the revisions for the row: in the executed plan of a walk under a field of the head's metadata each scan of ch_revision_info inside the walk is by the table's primary key, with the session and the revision in the index's condition, and reads at most one row for each of its executions; by meaning and in hybrid mode without a word, planned with values and generic, under 64 MB and 4 MB") {
    PostgresAdapter.database(Fixtures.config(),form) { s =>
      val revisions=21
      val sessions=List.tabulate(12) { n =>
        val first=snapshot(s"many $n","kept",List(s"needle thread many $n, revision 1"))
        val session=s.postgres.ingest("a",first).sessionId
        val last=(1 until revisions).foldLeft(first) { (_,revision) =>
          val next=snapshot(s"many $n","kept",List(s"needle thread many $n, revision ${revision+1}")).copy(source=first.source,expectedRevision=revision)
          s.postgres.ingest("a",next)
          next
        }
        assert(s.postgres.publish(claim(s,"a",session),pieces(session,last,0.1+0.01*n,0.001)))
        session
      }
      s.db.transaction(c => Sql.exec(c,"ANALYZE"))
      assertEquals(s.db.transaction(c => Sql.rows(c,"SELECT count(*) FROM ch_revision_info WHERE session_id=ANY(?::uuid[]) GROUP BY session_id",literal(sessions))(_.getInt(1))),List.fill(sessions.size)(revisions),"the revisions of each session")
      val web=clauseAdmission(s,"a","project:kept needle")
      assert(web.session.isDefined,"the admission has the select for one session")
      val module=retrieval(s); val vectors=stored(s)
      val found=new Findings
      for(text <- List(semantic,wordless); (generic,memory) <- kinds) {
        val executed=plan(s,module.candidates(web,text,vectors,VectorWay.Index),everything,generic,memory)
        val label=s"${text.mode}, generic $generic, $memory"
        val read=of(RankedSearches.placed(executed),"ann").filter(node => str(node,"Relation Name")=="ch_revision_info")
        found.check(read.exists(loops(_)>0) && read.filter(loops(_)>0).forall(node => byKey(node) && str(node,"Index Cond").contains("session_id") && str(node,"Index Cond").contains("revision") && examined(node)<=loops(node)),"(c3)",label,
          s"the revisions are not read by both columns of their key, one row for a tested row: ${if(read.isEmpty) "no scan of them in the walk" else read.map(node => s"${str(node,"Node Type")} ${str(node,"Index Name")}, ${str(node,"Index Cond")}, ${loops(node)} loops, ${examined(node)} rows read").mkString("; ")}",executed)
      }
      found.assertNone()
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
    "specified: unit SD (the second deployment's line) and unit WW (the web's wide field: WW.R1, WW.R7, WW.R8), the web's door, the member: the admission of a clause of the web's Search has a list of ids exactly where the clause has no field, and it is the agents' list, text and arguments, for each reader; it has the select for one session exactly where the clause has a field and no field `tag:`, under a field of each kind that an expression has, under a negated field and under fields joined by AND and by OR, and never both; the select's arguments are the relation's. So a clause without a field sends in way Index the statements that the agents' door sends without a filter, over the list, and its count and way Sessions read the clause's relation; a clause under a field without `tag:` sends in way Index a walk that tests a row by the select, which by meaning holds no relation and with a word has the bounded read of the word index, and its count and its statements of way Sessions are those of the admission without the select; a clause with `tag:` sends in every way the statements of the relation, whose walk asks the relation for a row's session" -> { (s,f) =>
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
      // Under a field: a field of each kind (ArchivePredicate), a negated one, and fields joined by AND and by OR;
      // and the kind that is given no select, `tag:`, negated and joined with a given kind by AND and by OR.
      val fields=List("user:b","tag:wordtag","project:main","branch:main","producer:pi","model:m","yolo-profile:p","agent:main","format:pi","status:complete","status:unscheduled","after:2000-01-01T00:00:00Z","before:2100-01-01T00:00:00Z",
        "NOT user:b","NOT project:main","project:main user:b","(project:main OR user:b)","NOT (project:main OR user:b)","NOT tag:wordtag","project:main tag:wordtag","(project:main OR tag:wordtag)")
      def same(left: SearchStatement,right: SearchStatement): Boolean = left.sql==right.sql && left.args==right.args
      for(reader <- List("a","b"); field <- fields; typed <- List(s"$field needle",s"mode:semantic $field needle")) {
        val label=s"$reader, `$typed`"
        val (web,fielded)=built(reader,typed)
        assertEquals(fielded,true,label)
        // Unit WW (the web's wide field) edits what this case asserted here, that the admission has no select for
        // one session for any clause, and below, that every walk under a field asks the relation for a row's
        // session: by the unit's design the web's door gives the select under a field of every kind but `tag:`.
        val selects= !field.contains("tag:")
        assertEquals((web.ids,web.session.isDefined,web.filtered,web.scope),(None,selects,true,None),s"$label: no list of ids, the select for one session exactly where the clause has no field `tag:`, a filter, no scope")
        web.session.foreach(select => assertEquals(select("x.id").args,web.relation.args,s"$label: the select's arguments are the relation's"))
        // The member moves the statements of way Index alone: the count and each statement of way Sessions are those
        // of the same admission without it, and read the relation.
        val bare=web.copy(session=None)
        assert(same(module.count(web,form),module.count(bare,form)) && module.count(web,form).sql.startsWith(s"WITH ${web.relation.sql}"),s"$label: the count is that of the admission without the select, over the relation")
        for(text <- texts) {
          val (ranked,walk)=(module.candidates(web,text,form,VectorWay.Sessions),module.candidates(web,text,form,VectorWay.Index))
          assert(same(ranked,module.candidates(bare,text,form,VectorWay.Sessions)) && begins(ranked,web.relation),s"$label, ${said(text)}, Sessions: the statement is that of the admission without the select, and begins with the clause's relation")
          web.session match {
            case Some(select) =>
              // The walk tests a row by the select, once, and is not the walk of the admission without it; with a
              // word the rows of the word leg's bounded read are tested by the same select, once, and the
              // statement begins with the clause's relation, which the word leg's two forms read; by meaning the
              // statement holds no relation.
              val worded=text.words.nonEmpty
              assertEquals((times(walk.sql,testedBy(select,"ch")),times(walk.sql,testedBy(select,"w")),same(walk,module.candidates(bare,text,form,VectorWay.Index))),(1,if(worded) 1 else 0,false),
                s"$label, ${said(text)}: the walk tests a row by the select, and with a word the rows of the bounded read by it too")
              assertEquals((walk.sql.contains(web.relation.sql),begins(walk,web.relation)),(worded,worded),s"$label, ${said(text)}: the relation stands in the walk's statement with a word alone")
            case None =>
              assert(begins(walk,web.relation),s"$label, ${said(text)}, Index: the statement begins with the clause's relation")
              assert(walk.sql.contains("CASE WHEN ch.session_id IN (SELECT a.id FROM admitted a) THEN ") && !walk.sql.contains("lineages") && !walk.sql.contains("lists AS MATERIALIZED("),
                s"$label, ${said(text)}: the walk asks the relation for a row's session, and the statement has neither the list's lineages nor a bounded read")
          }
        }
      }
    },
    "specified: unit WW (the web's wide field), WW.R3 and WW.R2: the select for one session of a clause's admission has the relation's arguments, and a row for a session exactly where the clause's relation has a row of it: asked for every source of the fixture (among them a session whose head is ahead of its publication, one whose generation was replaced, one without a publication, a head without one, a tombstone, the sessions of an owner who shares a group with the reader and of one who does not), for each clause of the member's case that has the select, for each reader; with an owner's indexing off, with an owner disabled, with the reader disabled, and for a reader of the other owner's group alone" -> { (s,f) =>
      val fields=List("user:b","project:main","project:rare","branch:main","producer:pi","model:m","yolo-profile:p","agent:main","format:pi","status:complete","status:queued","status:unscheduled","after:2000-01-01T00:00:00Z","before:2100-01-01T00:00:00Z",
        "NOT user:b","NOT project:main","project:main user:b","(project:main OR user:b)","NOT (project:main OR user:b)")
      /** The sessions, of every source of the store, for which the select of the clause under `field` has a row:
        * they are the sessions of the clause's relation. */
      def selected(reader: String,field: String,state: String): Set[UUID] = {
        val label=s"$state, $reader, `$field`"
        val built=clauseAdmission(s,reader,s"$field needle")
        val one=built.session.getOrElse(fail(s"$label: the admission has no select for one session"))("x.id")
        assertEquals(one.args,built.relation.args,s"$label: the select's arguments are the relation's")
        val rows=s.db.transaction(c => Sql.rows(c,s"SELECT x.id FROM ch_sources x WHERE (${one.sql})",one.args*)(uuid(_,1))).toSet
        assertEquals(rows,admittedRows(s,built).keySet,s"$label: the sessions of the select and those of the relation")
        rows
      }
      def compared(readers: List[String],state: String): Unit = for(reader <- readers; field <- fields) selected(reader,field,state)
      // The plain state. A field is of the head: the head of `plain` is of the project `rare`, its publication of
      // `main`. No session that the fixture hides is a row.
      compared(List("a","b","c"),"the plain state")
      assertEquals((selected("a","project:main","the plain state"),selected("a","project:rare","the plain state"),selected("a","user:b","the plain state"),selected("c","project:main","the plain state")),
        (Set(f.again,f.shared),Set(f.plain,f.rare,f.sharedRare),Set(f.shared,f.sharedRare),Set(f.unread)))
      s.chooseIndexing("b",false)
      try { compared(List("a","b"),"b's indexing off"); assertEquals(selected("a","project:rare","b's indexing off"),Set(f.plain,f.rare)) } finally s.chooseIndexing("b",true)
      s.disable("b")
      try { compared(List("a","b"),"b disabled"); assertEquals((selected("a","project:rare","b disabled"),selected("b","project:rare","b disabled")),(Set(f.plain,f.rare),Set.empty[UUID])) } finally s.enable("b")
      s.disable("a")
      try { compared(List("a","b"),"a disabled"); assertEquals((selected("a","project:rare","a disabled"),selected("b","project:rare","a disabled")),(Set.empty[UUID],Set(f.sharedRare))) } finally s.enable("a")
      fourth(s) { compared(List("d"),"a reader of the other owner's group"); assertEquals(selected("d","project:main","a reader of the other owner's group"),Set(f.unread)) }
    },
    "specified: unit WW (the web's wide field), WW.R6 and WW.R5, who may be found by a walk under a field, through the web's door: with an exact bound below the field's pieces a clause under a project is counted and then walked, and its rows and its total are the sessions of the fixture's list and those of the same request under the product's budget, which ranks the field's pieces exactly: nothing of an owner whom the reader may not read, of a tombstone, of a session without a publication or of a replaced generation, where rows of an unread owner and of a tombstone lie nearer the query than every piece that the reader may find and hold the word; a session whose head is of another project than its publication is found under its head's project, by its published pieces, and not under its publication's; a reader of no session under the field has no row; with an owner's indexing off and with that owner disabled, nothing of the owner's; the walk tests a row by the select for one session of the clause's admission; by meaning and in the default mode" -> { (s,f) =>
      assertEquals(hidden(s,List(f.unread,f.gone),oracle(s,"a").head.distance),(50,50),"the hidden pieces: nearer the query than every admitted piece, and holding the word")
      val recorded=new RecordedStatements(None)
      val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
      try {
        // An exact bound below the pieces under each field of the case that has any; the product's is above them.
        val walked=new PostgresArchiveIndex(db,new PostgresArchive(db,s.config),s.config,SemanticLegBudget.production.copy(exactScanChunks=5))
        /** The sessions of the request's page and its total, or its refusal. */
        def answered(index: ArchiveIndex,reader: String,typed: String): Either[(String,String),(List[UUID],Long)] = {
          val q=ArchiveQuery(typed,ArchiveSort.LastTimestamp,SortDirection.Desc,None,ArchiveSearchPolicy.maximumPageSize,true); val parsed=ArchiveExpression.parse(typed)
          Try(index.sourceSearch(reader,q,parsed,SearchTexts.of(q,parsed).map(ArchiveVector(_,east)),ReadBudget.unrestricted)).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other }
            .map(result => (result.page.rows.map(_.head.id),result.page.total))
        }
        def held(state: String,reader: String,field: String,expected: Set[UUID],walks: Boolean): Unit = for(mode <- List("","mode:semantic ")) {
          val typed=s"$mode$field needle"; val label=s"$state, $reader, `$typed`"
          recorded.taken()
          val found=answered(walked,reader,typed)
          val sent=recorded.taken()
          val exact=answered(s.archiveIndex,reader,typed)
          assertEquals(found.map((rows,total) => (rows.toSet,total)),Right((expected,expected.size.toLong)),s"$label: the sessions of the fixture's list and no other, each counted once")
          assertEquals(found.map((rows,total) => (rows.toSet,total)),exact.map((rows,total) => (rows.toSet,total)),s"$label: the walk's rows and total are the exact ranking's")
          if(mode.nonEmpty) assertEquals(found,exact,s"$label: by meaning, in the exact ranking's order")
          // Whether the clause was walked: a statement of the request tests a row by the select of the clause's
          // admission, which a statement of way Index alone does.
          val select=clauseAdmission(s,reader,typed).session.getOrElse(fail(s"$label: the admission has no select for one session"))
          assertEquals(sent.exists(_.contains(testedBy(select,"ch"))),walks,s"$label: whether a statement of the request tests a row by the select for one session")
        }
        for(reader <- List("a","b")) {
          held("the plain state",reader,"project:main",Set(f.again,f.shared),true)
          held("the plain state",reader,"project:rare",Set(f.plain,f.rare,f.sharedRare),true)
        }
        held("the plain state","c","project:main",Set(f.unread),true)
        held("the plain state","c","project:rare",Set.empty,false)
        s.chooseIndexing("b",false)
        try { held("b's indexing off","a","project:main",Set(f.again),true); held("b's indexing off","a","project:rare",Set(f.plain,f.rare),true) } finally s.chooseIndexing("b",true)
        s.disable("b")
        try { held("b disabled","a","project:main",Set(f.again),true); held("b disabled","a","project:rare",Set(f.plain,f.rare),true) } finally s.enable("b")
      } finally db.close()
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
        // Since unit MF (the medium filter) the count's gate follows the relation, and reads it as the count does.
        assert(module.count(built,form).sql.startsWith(s"WITH ${built.relation.sql},gate AS MATERIALIZED(SELECT NOT EXISTS(SELECT 1 FROM (SELECT sum("),s"$reader: the count reads the relation")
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

  // ---- A session whose published generation names no row, under a filter ----

  /** Two sessions of reader `a` under the project `kept`, each published as a root, every piece holding the
    * fixture's word: `session`, whose publication a case repoints, and `beside`. Nothing else is in the archive. */
  private final case class Orphaned(session: UUID,beside: UUID)
  private def orphaned(s: PostgresStore): Orphaned = {
    val (session,_)=publish(s,"a","orphaned","kept",5,0.3)
    val (beside,_)=publish(s,"a","beside","kept",3,0.6)
    s.db.transaction { c => Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1)); Sql.exec(c,"ANALYZE") }
    Orphaned(session,beside)
  }

  cases("a session whose published generation names no row, under a filter",orphaned)(
    "specified: unit AS (the assertions to the rule), the fault run of unit WF, entry 22: a list row whose generation names no row of the generations is not found. A source of the reader's own that is no tombstone, whose published generation is set and names no row, with the lists of its pieces carrying that id, is not admitted in way Index under a filter: the test of a row by the select for one session asks for the generation's row, so no list of the session that the word leg's bounded read gives passes it; the word leg's rows and its best are the other session's pieces, as the exact search has them, no candidate is of the session and no row of a walk by meaning; under the wider reach of the word leg, under 64 MB and 4 MB; before the state is made the session's pieces are rows of the word leg with the other's. No writer of the server leaves the state: it is made by SQL, as the case of unit AL's ruling 4 makes the source's half of it" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val filter=project("kept"); val word="needle"
      val built=admission(s,"a",filter)
      assert(built.session.isDefined,"the admission has the select for one session")
      def piecesOf(session: UUID): Set[UUID] = s.db.transaction(c => Sql.rows(c,"SELECT id FROM ch_search_chunks WHERE session_id=?",session)(uuid(_,1))).toSet
      val (own,beside)=(piecesOf(f.session),piecesOf(f.beside))
      assertEquals((own.size,beside.size),(5,3),"the pieces of the two sessions")
      val holding=s.db.transaction(c => Sql.rows(c,"SELECT w.id FROM ch_search_words w WHERE w.words @@ websearch_to_tsquery('english',?)",WordRule.websearch(word))(uuid(_,1))).toSet
      assertEquals(holding,own++beside,s"the lists that hold `$word`: those of the two sessions' pieces")
      // The walk under the filter for the word, under the wider reach of the word leg. Under today's reach the leg
      // reads only behind a vector leg of a window's rows, which a walk of the vector index would have to give;
      // under the wider reach it reads wherever the text has a word. So nothing that is compared here rests on
      // what the vector index returns: the bounded read is the word index's, the candidates are the rows of the
      // two legs, and a row of the vector leg is a piece that passed the walk's test.
      val statement=module.candidates(built,reaching(word,WordReach.Every),form,VectorWay.Index)
      /** Under `memory`: the bounded read's rows with whether they are few; the word leg's rows; its best; the
        * candidates. */
      def walked(memory: String): ((Int,Boolean),Set[UUID],Set[UUID],Set[UUID]) = {
        val legs=relations(s,statement,memory,"matched","lexical","scored")
        (read(s,statement,"SELECT (SELECT count(*) FROM lists),(SELECT f.yes FROM few f)",memory)(r => (r.getInt(1),r.getBoolean(2))).head,legs("matched").toSet,legs("lexical").toSet,legs("scored").toSet)
      }
      val memories=List(roomy,tight)
      // Before: both sessions are admitted, and the word leg's rows are the pieces of both, through the bounded
      // read, as the exact search has them.
      assertEquals(matching(s,"a",filter,word).toSet,own++beside,"before: the exact search's pieces that hold the word")
      for(memory <- memories) assertEquals(walked(memory),((own.size+beside.size,true),own++beside,own++beside,own++beside),s"before, $memory: the bounded read's rows and whether they are few; matched; lexical; the candidates")
      // The state. No writer leaves it: a publication sets `published` to a generation that has its row, and a
      // list is written with its search row's generation (the trigger of migration 036 and the two fills copy
      // it). No constraint forbids it of a list, whose generation references nothing; a search row cannot carry
      // the id, its generation references the generations (migration 002).
      val (held,absent)=(published(s,f.session),UUID.randomUUID())
      assertEquals(count(s,"SELECT count(*) FROM ch_generations WHERE id=?",absent),0)
      s.db.transaction { c =>
        Sql.exec(c,"UPDATE ch_sources SET published=? WHERE id=?",absent,f.session)
        Sql.exec(c,"UPDATE ch_search_words SET generation=? WHERE session_id=?",absent,f.session)
      }
      assertEquals(s.db.transaction(c => Sql.rows(c,"SELECT DISTINCT sc.generation,w.generation FROM ch_search_chunks sc JOIN ch_search_words w ON w.id=sc.id WHERE sc.session_id=?",f.session)(r => (uuid(r,1),uuid(r,2)))),List((held,absent)),
        "the session's search rows keep their generation, and their lists carry the id that names no row")
      // After: the exact search admits the other session alone. The bounded read still gives the lists of both
      // sessions, so each list of the repointed session came to the row's test, and none passed it.
      assertEquals((oracle(s,"a",filter).map(_.session).toSet,matching(s,"a",filter,word).toSet),(Set(f.beside),beside),"after: the exact search's sessions, and its pieces that hold the word")
      for(memory <- memories) assertEquals(walked(memory),((own.size+beside.size,true),beside,beside,beside),s"after, $memory: the bounded read's rows and whether they are few; matched; lexical; the candidates")
      // And by meaning: whatever the walk gives, no row of it is of the repointed session.
      for(text <- List(semantic,wordless))
        assertEquals(scored(s,module.candidates(built,text,form,VectorWay.Index)).map(_.session).toSet-f.beside,Set.empty[UUID],s"after, ${text.mode}, without a word: the sessions of the walk's rows other than the session beside")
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
      // The product's count: the space, by which the gate tests a session's publication; the budget's gate of
      // recorded pieces; the space, by which the count tests a row; the limit within the gate, one piece past the
      // budget's exact bound, and the limit above it, one piece past its bound of before the unit.
      assertEquals(retrieval(s).count(wide,form).args.takeRight(5),List[Sql.Param](space,product.gatePieces,space,product.exactScanChunks+1,product.gatedScanChunks+1))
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
        assertEquals((after.sql,after.args.takeRight(5),first.args.takeRight(5)),(first.sql,List[Sql.Param](space,-1,space,25001,25001),List[Sql.Param](space,0,space,product.exactScanChunks+1,product.gatedScanChunks+1)))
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
    },
    "specified: unit WW (the web's wide field), WW.R10 (a), (b), (c1), (c2), (d), the plan of a walk under a field of the web's Search: the walked piece is tested itself by the select for one session of the clause's admission, and no relation of the admitted sessions is in the statement; the users, the members and the indexing preferences are read at most once a user, however many pieces the walk tests; of the piece's session the walk reads what the clause's fields read, each at most once a piece that it tests, and nothing of the reader or of a session is read outside the walk: under `user:` the session's row and its published generation's, under a field of the head's metadata the head's row too, under `status:` the owner's target and the job besides; in the plan that the planner makes where it is not offered a sequential scan each of those is read by the table's primary key, the job by its unique key, and the owner's target through an index of its table with the owner in the index's condition, at most one row for each execution; and the vector index is the ordered access path under the limit, with no sort between, and the leg has a window; by meaning and in hybrid mode without a word; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s); val (relation,index)=vectorAccess(s)
      val users=count(s,"SELECT count(*) FROM ch_users").toLong
      // A field of each class of cost, with the tables that the test of one row reads of the row's session under
      // it. The archive has no job: every session of an owner with a target is unscheduled.
      val (targets,jobs)=("ch_owner_targets","ch_jobs")
      val ofSource=Set("ch_sources","ch_generations")
      val classes=List("user:a" -> ofSource,"project:rare" -> (ofSource+"ch_revision_info"),"status:unscheduled" -> (ofSource++Set("ch_revision_info",targets,jobs)))
      /** Whether `index` is the primary key of its table, or (`unique`) a unique index of it. */
      def keyOf(index: String,unique: Boolean): Boolean = count(s,s"SELECT count(*) FROM pg_index WHERE indexrelid=?::regclass AND ${if(unique) "indisunique" else "indisprimary"}",index)==1
      /** Whether a scan serves the test of one row by a key: through the table's primary key; the job through its
        * unique key; the owner's target (ruling 11 of the unit's brief) through an index of its table with the
        * owner in the index's condition: its primary key, or the index of a profile's owners, which holds the two
        * columns that the select reads of a target and which PostgreSQL 18 searches by the owner. */
      def indexed(node: Json): Boolean = Set("Index Scan","Index Only Scan")(str(node,"Node Type")) && (str(node,"Relation Name") match {
        case `targets` => str(node,"Index Cond").contains("owner")
        case `jobs` => keyOf(str(node,"Index Name"),true)
        case _ => keyOf(str(node,"Index Name"),false)
      })
      val ofJobs=Set(targets,jobs)
      val found=new Findings
      for((field,tables) <- classes; text <- List(semantic,wordless); (generic,memory) <- kinds) {
        val web=clauseAdmission(s,"a",s"$field needle")
        assert(web.session.isDefined,s"`$field`: the admission has the select for one session")
        val statement=module.candidates(web,text,form,VectorWay.Index)
        val executed=plan(s,statement,everything,generic,memory)
        val label=s"`$field`, ${text.mode}, generic $generic, $memory"
        val placed=RankedSearches.placed(executed)
        val leg=of(placed,"ann"); val tested=walkTested(s,placed)
        // (a) No relation of the admitted sessions: none in the statement, so none in the plan.
        val admitted=placed.map(_._2).filter(node => str(node,"Subplan Name")=="CTE admitted" || str(node,"CTE Name")=="admitted")
        found.check(admitted.isEmpty && !statement.sql.contains("admitted"),"(a)",label,s"a relation of the admitted sessions is in the statement: ${told(admitted)}",executed)
        // (b) The owners are selected once for the walk's test, not once for each row.
        val owners=leg.filter(node => ofOwners(str(node,"Relation Name")))
        found.check(owners.exists(node => str(node,"Relation Name")=="ch_users" && loops(node)>0) && owners.forall(loops(_)<=users),"(b)",label,
          s"the users, the members and the indexing preferences are not each read at most once a user, of $users users: ${told(owners.filter(loops(_)>0))}",executed)
        // (c1) What the fields read of the row's session, each at most once a tested row; nothing of it elsewhere.
        val read=leg.filter(node => (ofSession++ofJobs--ofOwners)(str(node,"Relation Name")))
        found.check(read.filter(loops(_)>0).map(str(_,"Relation Name")).toSet==tables && read.forall(loops(_)<=tested),"(c1)",label,
          s"the walk does not read ${tables.toList.sorted.mkString(", ")} and nothing else of a session, each at most once a tested row, of $tested rows: ${told(read)}",executed)
        val outside=placed.collect { case (where,node) if where!="ann" && (ofSession++ofJobs)(str(node,"Relation Name")) && loops(node)>0 => node }
        found.check(outside.isEmpty,"(c1)",label,s"a relation of the reader or of a session is read outside the walk: ${told(outside)}",executed)
        // (c2) The tables can serve the test: the plan that the planner makes where it is not offered a sequential scan.
        val planned=keyed(s,statement,everything,generic,memory)
        val served=of(RankedSearches.placed(planned),"ann").filter(node => tables(str(node,"Relation Name")))
        def said(nodes: List[Json]): String = if(nodes.isEmpty) "none" else nodes.map(node => s"${str(node,"Node Type")} of ${str(node,"Relation Name")} ${str(node,"Index Name")}, ${str(node,"Index Cond")}, ${num(node,"Actual Rows")} rows, ${loops(node)} loops").mkString("; ")
        found.check(served.map(str(_,"Relation Name")).toSet==tables && served.forall(indexed),"(c2), no sequential scan offered",label,s"not each by its key: ${said(served)}",planned)
        // And executed so, the owner's target gives at most one row for each execution of its scan.
        if(tables(targets)) {
          val ran=explained(s,statement,everything,generic,memory,"ANALYZE,FORMAT JSON",List("SET LOCAL enable_seqscan = off")).mkString("\n")
          val target=of(RankedSearches.placed(ran),"ann").filter(node => str(node,"Relation Name")==targets)
          found.check(target.exists(loops(_)>0) && target.forall(node => indexed(node) && num(node,"Actual Rows")<=1),"(c2), the owner's target, no sequential scan offered, executed",label,
            s"not through an index by the owner, at most one row for each execution: ${said(target)}",ran)
        }
        // (d) What the case of OR.R3 and OR.R6 holds of the walk itself.
        found.check(Try(orderedWalk(placed,relation,index,label)).isSuccess,"(d)",label,"the vector index is not the ordered access path under the limit, with no sort between and a window of rows",executed)
      }
      found.assertNone()
    },
    "specified: unit WW (the web's wide field), WW.R11, the word leg of a walk under a field of the web's Search, under the web's reach: for a word that at most the bound's lists of the archive hold, the relation of the admitted sessions, the choice of the form and the read through both indexes are not executed; the bounded read is executed once, through the word index alone; the lists of the pieces that pass the select are read by their keys, and matched is the pieces that the exact search admits under the field and whose words satisfy the text; with the bound 3, a text that three lists of the archive hold is read by the bounded read and one that four hold by one of the two forms over the relation: where the four are of pieces under the field the leg has no candidate of its own, and where three are of pieces under the field and one is of a piece that the reader may read outside it the three are the leg's candidates; in each the word leg's rows, the vector leg's number of rows and the candidates beside them, each with its ranks and its score, are those of the statement that ranks the field's pieces exactly; planned with values and generic, under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      val web=clauseAdmission(s,"a","project:rare needle")
      assert(web.session.isDefined,"the admission has the select for one session")
      // The field's sessions are those of the agents' filter in this archive, whose heads are their publications:
      // the oracle of the exact search under the project. Three of the reader's pieces under it hold the word, of
      // 3,023 lists of the archive that do.
      val truth=matching(s,"a",project("rare"),"trio")
      assertEquals((truth.size,count(s,"SELECT count(*) FROM ch_search_words WHERE words @@ to_tsquery('english','trio')")),(3,3023),"the reader's pieces under the field that hold the word, and the lists of the archive that hold it")
      val found=new Findings
      for((generic,memory) <- kinds) {
        val executed=plan(s,module.candidates(web,reaching("trio",WordReach.Every),form,VectorWay.Index),everything,generic,memory)
        val label=s"`trio`, generic $generic, $memory"
        val placed=RankedSearches.placed(executed)
        def ran(relation: String): Option[Long] = placed.map(_._2).find(node => str(node,"Subplan Name")==s"CTE $relation").map(loops)
        found.check((ran("admitted"),ran("form"),ran("reached"))==(Some(0L),Some(0L),Some(0L)),"the relation's forms",label,s"the relation admitted, the choice of the form and the read through both indexes are executed ${(ran("admitted"),ran("form"),ran("reached"))} times",executed)
        val through=of(placed,"lists").filter(node => str(node,"Index Name").startsWith("ch_search_words") && loops(node)>0).map(str(_,"Index Name")).toSet
        found.check(ran("lists").contains(1L) && through==Set(Database.wordIndex),"the bounded read",label,s"it is not one read through the word index alone: executed ${ran("lists")} times, through ${through.toList.sorted.mkString(", ")}",executed)
        val fetched=of(placed,"matched").filter(node => str(node,"Relation Name")=="ch_search_words" && byKey(node) && loops(node)>0)
        found.check(fetched.map(node => (str(node,"Node Type"),loops(node)))==List(("Index Scan",truth.size.toLong)),"matched",label,s"the lists of the pieces that passed are not read by their keys, ${truth.size} of them: ${told(fetched)}",executed)
      }
      found.assertNone()
      for(memory <- List(roomy,tight)) {
        val rows=relations(s,module.candidates(web,reaching("trio",WordReach.Every),form,VectorWay.Index),memory,"matched","lexical")
        assertEquals((rows("matched").toSet,rows("lexical").toSet),(truth.toSet,truth.toSet),s"`trio`, $memory: the pieces that the exact search admits under the field and whose words satisfy the text")
      }
      // The bound is the word leg's own (the case P3 of unit WF, for the web's admission): four pieces of the last
      // session of the field's project, which lies outside every window, and one of a session of the reader's own
      // in another project, each with a word that no other piece of the archive holds.
      val narrow=retrieval(s,bounded(3))
      def unique(key: String,ordinal: Int): (UUID,String) =
        s.db.transaction(c => Sql.one(c,"SELECT ch.id,substring(ch.value->>'text' from 'u[0-9]+$') FROM ch_chunks ch JOIN ch_sources src ON src.published=ch.generation WHERE src.source_key=? AND ch.ordinal=?",key,ordinal)(r => (uuid(r,1),r.getString(2)))).getOrElse(fail(s"no piece $ordinal of $key"))
      val own=List(100,101,102,104).map(unique("piece-plan-4-29",_))
      val (outside,elsewhere)=unique("piece-plan-1-0",5)
      assertEquals((matching(s,"a",none,elsewhere),matching(s,"a",project("rare"),elsewhere)),(List(outside),Nil),"the piece outside the field: the reader may read it, by its word, and the field does not admit it")
      // (the text's words; the reader's pieces under the field that hold it)
      val texts=List("three lists, of pieces under the field" -> (own.take(3).map(_._2),own.take(3).map(_._1)),"four lists, of pieces under the field" -> (own.map(_._2),own.map(_._1)),
        "four lists, three of pieces under the field and one of a piece that the reader may read outside it" -> (own.take(3).map(_._2):+elsewhere,own.take(3).map(_._1)))
      for((stated,(words,under)) <- texts; memory <- List(roomy,tight)) {
        val text=reaching(words.mkString(" or "),WordReach.Every); val label=s"$stated, $memory"
        val (walk,exact)=(narrow.candidates(web,text,form,VectorWay.Index),narrow.candidates(web,text,form,VectorWay.Sessions))
        assertEquals(read(s,walk,"SELECT (SELECT count(*) FROM lists),(SELECT f.yes FROM few f)",memory)(r => (r.getInt(1),r.getBoolean(2))),List((words.size,words.size<=3)),s"$label: the rows of the bounded read, and whether they are at most the bound")
        val (walked,ranked)=(relations(s,walk,memory,"ann","matched","lexical"),relations(s,exact,memory,"ann","matched","lexical"))
        assertEquals((walked("matched").toSet,walked("lexical").toSet),(ranked("matched").toSet,ranked("lexical").toSet),s"$label: the word leg's rows are those of the statement that ranks exactly")
        // The leg's rows are the reader's pieces under the field that hold the text, and no piece outside it; at
        // most the bound of them are its candidates, and more give it none.
        val candidates=if(under.size<=3) under.toSet else Set.empty[UUID]
        assertEquals((walked("matched").toSet,walked("lexical").toSet),(under.toSet,candidates),s"$label: the reader's pieces under the field that hold the text, and the leg's candidates among them")
        // What the statement returns beside the vector leg's window: the candidates that the words give, each with
        // its two ranks and its score, as the statement that ranks exactly returns them.
        def beside(statement: SearchStatement,ann: List[UUID]): List[(UUID,UUID,Long,Option[Long],Double)] = fused(s,statement,memory).filterNot(piece => ann.toSet(piece.id)).sortBy(_.id.toString).map(piece => (piece.id,piece.session,piece.lr,piece.vr,piece.score))
        assertEquals((walked("ann").size,beside(walk,walked("ann"))),(ranked("ann").size,beside(exact,ranked("ann"))),s"$label: the vector leg's rows in number, and the candidates beside them with their ranks and scores, are those of the statement that ranks exactly")
        assertEquals((walked("ann").size,beside(walk,walked("ann")).map(_._1).toSet),(window,candidates),s"$label: a window of the vector leg, and the leg's candidates beside it")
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
    },
    "specified: unit WW (the web's wide field), WW.R11, a waiting session under a field of the web's Search: in a walk under a field, under the web's reach, the pieces of a session that is published under another embedding space are rows of the word leg by their words where the session passes the field, through the bounded read and the select for one session, and none where it does not; and no piece that the reader may not find is a row, where each holds the word more often than any piece of the reader's; under 64 MB and 4 MB" -> { (s,f) =>
      val form=stored(s); val module=retrieval(s)
      /** Of the walk under `field` for the word `wide`: whether the bounded read's rows are at most the bound, and
        * the pieces of matched with their sessions. */
      def rows(field: String,memory: String): (List[Boolean],Set[UUID],Set[UUID]) = {
        val web=clauseAdmission(s,"a",s"$field wide")
        assert(web.session.isDefined,s"`$field`: the admission has the select for one session")
        val walk=module.candidates(web,reaching("wide",WordReach.Every),form,VectorWay.Index)
        val matched=read(s,walk,"SELECT id,session_id FROM matched",memory)(r => uuid(r,1) -> uuid(r,2))
        (read(s,walk,"SELECT f.yes FROM few f",memory)(_.getBoolean(1)),matched.map(_._1).toSet,matched.map(_._2).toSet)
      }
      for(memory <- List(roomy,tight)) {
        // The fixture: `wide` in eight admitted pieces under the project `rare`, of the waiting session, of the
        // shared one and of `mixed`, and in one of `aside`, under `narrow`.
        val (few,pieces,sessions)=rows("project:rare",memory)
        assertEquals((few,pieces.size,sessions,pieces.intersect(f.hiddenPieces)),(List(true),8,Set(f.added.waiting,f.added.shared,f.added.mixed),Set.empty[UUID]),s"$memory, under the project of the waiting session")
        val (_,aside,under)=rows("project:narrow",memory)
        assertEquals((aside.size,under),(1,Set(f.added.aside)),s"$memory, under the other project")
      }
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
        assertEquals(countRow(s,module.count(built,form)),(ponygirls.retrieval.postgres.PostgresCandidatePolicy.exactScanChunks+1L,false),"the count's row under the product's budget")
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
  * started from.
  *
  * But for the count: since unit MF of the campaign of the embedding models (the medium filter) the count chooses
  * its limit by the pieces that the publications of the admitted sessions recorded and says which it applied
  * ([[PieceRetrieval.count]]), so its text has the gate, and its arguments the gate's two, the space and the
  * gate's pieces, and two limits where they had one. Each digest here is of that unit's tree, and is the digest
  * that stood here before it once the gate is taken out of the count's text with its two arguments and the limit
  * of before stands in the place of the two limits; the statements of every way are as they were.
  *
  * The three units met on one line (unit SD, the second deployment's line: its merge of unit MF onto the line
  * that had units AL and WF), where every digest was taken once more: each is of the count with the gate and of
  * the statements of way Index of units AL and WF together. With the gate taken out of the count as said above
  * each is the digest that the line had before that merge; and for the admissions with their list of ids and
  * their select for one session not given, each is the digest of unit MF's own tree. [[byRelation]] was taken
  * again with them, for the count alone: its twelve of each form are now the digests of unit MF's own tree for
  * those admissions.
  *
  * Since unit FR of that campaign (the filter's relation, its second group; migration 045) the sixteen digests of
  * an admission under a filter, in each form, and the twelve of [[byRelation]] are of that unit's tree: there the
  * relation of an admission under a filter joins the revision's row that is not marked superseded, asks what the
  * visibility asks of an owner once, of the owners' array, and asks a project of the first 257 characters of the
  * row's project ([[PostgresSearch.admitted]]). Each is the digest that stood here before the unit once those
  * three are undone in the relation's text, where every statement of a digest has it; the admission's select for
  * one session did not change. The eight digests of an admission without a filter, in each form, are as they
  * were. */
private[chronicle] object PieceRetrievalPins {
  def embedded(form: SpaceForm): List[(String,String)] = form match {
    case SpaceForm.Piece => List(
      "the product's, no filter" -> "e80869fdd6e6837b75d107d116d7cd699922505653a03f0eb5c9621f0da5ac6e",
      "the product's, a project" -> "390db299fc65981d00b43909396efa67ca4f2bbd5686319bd941e37b85769486",
      "the product's, a tag" -> "6951357a5eba9ead19ed71a5bc5ef948e5ef6770b674bb724fa0151ecc2bd27f",
      "the product's, a project and a branch" -> "27c071e6c4ea24e2018f2008debba8067ec25c41fdca68ee0178836d8e56bba7",
      "the product's, a scope" -> "e5ff3e81d3279686b88a5fff4bb53bc8c8d61b6b676e06869e8763977de22f89",
      "the product's, a scope and a filter" -> "fcd99292b6d5c7decf03e0babaded9611d4e7b1ce6cf5f27841bea9a021a32bd",
      "the bound 3, no filter" -> "1ab47736338a7086ffcbab6980b4071ef7243c00c32f72fa3b9f6afa4c6d2df3",
      "the bound 3, a project" -> "7b38c6f161c508cc2368f232ea7754f8e7b5ce0d1411582f8c97762377802b28",
      "the bound 3, a tag" -> "8c8644aa6df0bac4c825a86e9ab8cabf5fc7b3e8fb4cf3173846c887de10607c",
      "the bound 3, a project and a branch" -> "33efeed87d98bfc32ed9ad21c9eabdb01d6f9a4b64870b6aabe702dc1ea22adc",
      "the bound 3, a scope" -> "f9939f80e0d8af4d5c284f763ab325743b37c18db80659964d057bda2fe0871d",
      "the bound 3, a scope and a filter" -> "ae67cf392081131b1a529a7864c4ef6a004ba8046e1193762e3e64bc480be075",
      "the largest bound, no filter" -> "11d3848251cd218815d808830970f173c7615bc5f000039e5fe52cca1ea400a7",
      "the largest bound, a project" -> "efd0a31782b0694856bd7057de993646274dd1fc478db380a7d642144a74a91a",
      "the largest bound, a tag" -> "dcdae5b18254127b7e38ccd82ce6fe49090ccd613b566ef675a79e369c43e4cc",
      "the largest bound, a project and a branch" -> "5e69d8e0db18ce3816416d903706249272f48f2fd95a036d3e5c6c3ef963ccae",
      "the largest bound, a scope" -> "e1a35310f250b00bfa653126c81d806a4e77c9a26195439fd97849facce6216e",
      "the largest bound, a scope and a filter" -> "03897d7b4739de2c5d226e41b0249766ae5984c9c9492ee551e467cc8e487e5d",
      "an exact bound of 5000, no filter" -> "9f0192b0ff0dee71443e897650d5f284cd5009d9370abcaa68ef0e21ac6237eb",
      "an exact bound of 5000, a project" -> "6b147f4fd34635e85822ed72b5fea569cd2e32e94ce08be0a927ee3bf2d02dce",
      "an exact bound of 5000, a tag" -> "3745e715830d08ba276e4791049b66cd4e092ad3e7710e61539724baea6449fc",
      "an exact bound of 5000, a project and a branch" -> "631a8acaa1e8322c8c6cbbb509ed7fe7b56c9bee53a7c080002aaed7afc72419",
      "an exact bound of 5000, a scope" -> "3a4a359d1eb00370f554acef03c6834a7c748562befbc9cae37fccd47001d92c",
      "an exact bound of 5000, a scope and a filter" -> "ae0269eb488a841891e203c60a4e878686ee33d06d046e20c235dd9b9962bda0")
    case SpaceForm.Text => List(
      "the product's, no filter" -> "0c0e6adda257c9c792756f3fd2b34e7527ad9b9be77e2ceb985a693a56e1ba32",
      "the product's, a project" -> "9718e361f1704e686c4ab9516345c5065606c7781b4415456259c575b1d37f45",
      "the product's, a tag" -> "7f05d98f757608638c25c4c05fc1e3b994e46862785cfaa400072a3bac61c0e6",
      "the product's, a project and a branch" -> "adba0ca8aa609941dfd4bb990f672ee5fbec6d915733813dd02ddfc892103050",
      "the product's, a scope" -> "e25724a46b05a7f9f04e4e39eb10afd12b140d1a55327c07e763ff113ea35006",
      "the product's, a scope and a filter" -> "98ecb9b575def6e2df287187483e41073a1312b4382d7012f00bd58f7c6ba9d2",
      "the bound 3, no filter" -> "caf04a397809056a11151f05f365c8d58e3a533d58489c1e3a8e47cce17cdf7c",
      "the bound 3, a project" -> "4657a2b1ae9593a8c64f1d7bc949d130f28efd9bceb2cf13470528a58043d073",
      "the bound 3, a tag" -> "3f84551ba876b2314c9762e67c843d0947da517833c4b40b422100107074117a",
      "the bound 3, a project and a branch" -> "17eca55f06754d13d01f4cc7e11b918a5a46fca6b38e508f054f0eb752cee990",
      "the bound 3, a scope" -> "63cb9fcef20a63d1cba08ca6eacd99fbdf68bca52a60090715f4fa03badfcd49",
      "the bound 3, a scope and a filter" -> "9caceedb5cf5e075b5ce3c0b81036330c6e5f37c5171f1d7852ed55ca5f7acbd",
      "the largest bound, no filter" -> "937ff177ce2090d3919e62499281a13ad63c7aaa2ca64c8a70c6104a26744305",
      "the largest bound, a project" -> "883e3b7745da5df3334a06cfcbc1ef6028b55babd3772ea5cc1eaaf0a28ef512",
      "the largest bound, a tag" -> "77985664da5245f41961c6a51ecca189f3f5247eb48380dc35249c1231163bd8",
      "the largest bound, a project and a branch" -> "147d45096023f8eba9eb62e491779518c2ece51466ad1385f1165212d35dc3ac",
      "the largest bound, a scope" -> "386fdd53986e982f58530a9131124cbba882bdbe56f89a5570ea8c1dcdc6d6b3",
      "the largest bound, a scope and a filter" -> "fb5f6803ed3044c6fc262e0f08b0e4b561bd4f37de7b734c3c3a4293d66ebbdc",
      "an exact bound of 5000, no filter" -> "2c0f549f2f4b2ac0f2848b21fbcdd9d952f2beb7bb7d7fe5d820655929ff9634",
      "an exact bound of 5000, a project" -> "2628afb5517c686d3086a1c06cd2c44aeb5fa3ffd4e29a5a8c69e93f4554c99c",
      "an exact bound of 5000, a tag" -> "a3cc618692a3773fc74cafbd44c3520489ef682770fd76785c6ce904460383e9",
      "an exact bound of 5000, a project and a branch" -> "18d8185f5e0ff28e934db3b9d5965f95338f1ac46fe99043b9a40783c5273c94",
      "an exact bound of 5000, a scope" -> "388b29f702439daf5c868876c637b694420b66b2f3ffe7e5832f125a170d4381",
      "an exact bound of 5000, a scope and a filter" -> "859dbc007679c4e1ea81075454850f0a1cad62f15ca01798e274f2958ddcd550")
  }
  /** The digests of [[embedded]] for an admission under a filter without a scope as they stood before unit WF of
    * the campaign of the embedding models (the wide filter), those of the commit unit W started from: of the
    * statements that ask the relation `admitted` for a row's session, which the retrieval builds for an admission
    * that has no select for one session. */
  def byRelation(form: SpaceForm): List[(String,String)] = form match {
    case SpaceForm.Piece => List(
      "the product's, a project" -> "a8e7c81d3a8211e2a6e744c8da3855e81428979671ff605eda4f45b9208629d3",
      "the product's, a tag" -> "466e535b460b0337df00ca35f3051019a81a8d667846827bf86f66a2ff1aa6ef",
      "the product's, a project and a branch" -> "65a7901010242df7994f5a6cbd2c782be773ba6f11ca2d7db28eaa41d4c7d1aa",
      "the bound 3, a project" -> "6f4b8b33c54f1d4b210fe949985b8ab9e0f1c3bdb2e01bac629150f5e4bf4bf5",
      "the bound 3, a tag" -> "e6ddb3ace98143c35d828657af0c9b51ad49c1dc42da24dfb25109a820df2f03",
      "the bound 3, a project and a branch" -> "da7664986a82bda66035dbbdc704810af2f340ccb70d316222f68366857c9d35",
      "the largest bound, a project" -> "1ea6ea6da120cd1313f22e9383dad068eaff36321037efbcd455be1f7aaaab81",
      "the largest bound, a tag" -> "50da663385b2e553d43fd5662ec46ae1fcd52ea6227d14764a7e385edb0874fa",
      "the largest bound, a project and a branch" -> "a400d4d1cca261e21aaa3ea31718445e48137b6bf4aa0e12bf8580d6ab0ffca3",
      "an exact bound of 5000, a project" -> "2f2458d5012aa8f077e6095ab4e93b617495ffc1d5ce8af9b759f85885326716",
      "an exact bound of 5000, a tag" -> "24dd6f5674968704e00f3029da83309d51cb4c54f3c068cf982cf7c36fee5fb7",
      "an exact bound of 5000, a project and a branch" -> "f8ca4f03fae4562264d16d98184a305eb297a980a5755a820b1076ac1a0cd66d")
    case SpaceForm.Text => List(
      "the product's, a project" -> "acc9e8cd447a2dcc65c6a5a0fdfd5560be6ab6be13bf109acd03cc4f7c1870b8",
      "the product's, a tag" -> "f7cb3fcb3ebda099919a76e99ccb6485dec212667cc89d1fcf419baf59e498b8",
      "the product's, a project and a branch" -> "34b241165d766a27af219d0313a7a43aee7927e46d8cc8457c18ab54242992a3",
      "the bound 3, a project" -> "b7c02d33cb5a4859724e0c3f6f667828f00de7a7aa2852b1e06aeb87de4628f3",
      "the bound 3, a tag" -> "accb417d390a98d7aa8c6b78c6380d88baca89cfa0b26d9cec45c49abd20a6b1",
      "the bound 3, a project and a branch" -> "63a2ccd96527012463601a3f2c61c7e0ebe28feee6dda501d9b145ee8cf48d94",
      "the largest bound, a project" -> "00592866cab3ca1eab0fe1bc093289c64757b00d7dfe5ce468fc74f66ae28da4",
      "the largest bound, a tag" -> "33839482f0551187ea62af8bfc3ce5312e9aba8af9e0d055a2e7073b80b37c3e",
      "the largest bound, a project and a branch" -> "9ffa8c6990d2305b6885510d8fd1b2b8b0f727336ec043d59456209cd8d666dc",
      "an exact bound of 5000, a project" -> "d312f7c556e09294547e221b57ba979d110808623f025546c275c6a7c707f944",
      "an exact bound of 5000, a tag" -> "2a730dfce08f40f807e79d7d3d01ee158a4ea76c1580e22ecf5808cb0fec5b4e",
      "an exact bound of 5000, a project and a branch" -> "f9b4d5f360c88b8bde90ce14779183aba799fcf945de485c820ea25755eb2803")
  }
}
