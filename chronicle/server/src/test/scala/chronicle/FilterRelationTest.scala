package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.sql.ResultSet
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Using

/** The agents' search statements under a filter read the marks of superseded revisions (unit FR, "the filter's
  * relation", group 2; migration 045). Under a filter the relation of the admitted sessions
  * ([[PostgresSearch.admitted]]) and the relation `corpus` of the statement for many matches, of the facets and of
  * the tag catalog join the revision's row that is not marked, ask the owners' conditions once, and ask the project
  * in the form of the first key of the index of the rows that are not marked ([[Database.projectIndex]]). Nothing
  * else names the flag, and no statement without a filter changes.
  *
  * From this unit on a row that is marked wrongly would hide its session from a search under a filter. So the cases
  * hold answers, in the states that the server reaches: with nothing marked (the state right after migration 045
  * on an archive that an earlier release left), after a worker's retirement marked its session's rows, during a
  * marking by the pass and after it, and where a session's head is ahead of its publication. An answer is held
  * against the statement of before (`legacyStatement`), which stays on its three tables and names no flag, and
  * against the sessions that the case planted. Every publication is the port's or a worker's and every mark is the
  * product's: the worker's retirement (`PostgresArchive.retire`) or the pass (`StorageMaintenance.tune`). Each case
  * that publishes ends with the reading of the invariant of a mark at 0 ([[SupersededRevisions]]).
  *
  * PostgreSQL only: the flag and its index are this store's. Once for each form in which a space stores its
  * vectors: a search by meaning holds the relation in statements of the form. */
abstract class FilterRelationCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=15.minutes
  private val none=SearchFilter(None,None,None,None,Nil)
  private def project(name: String): SearchFilter = none.copy(project=Some(name))
  private val east=List(1.0,0.0,0.0)
  private def at(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
  private def uuid(r: ResultSet,column: Int): UUID = r.getObject(column,classOf[UUID])
  private def literal(ids: Iterable[UUID]): String = ids.map(_.toString).toList.sorted.mkString("{",",","}")
  private def stored(s: PostgresStore): StoredVector = PostgresAdapter.stored(s.db,s.config)
  /** How often `part` stands in `text`. */
  private def times(text: String,part: String): Int = text.split(java.util.regex.Pattern.quote(part),-1).length-1

  // ---- The archive of a case ----

  /** What a revision's metadata says where a filter reads it. */
  private final case class Said(project: String,branch: String,started: String,tags: List[String])
  private def said(project: String,branch: String,day: String,tags: String*): Said = Said(project,branch,s"2026-${day}T00:00:00Z",tags.toList)
  /** A revision of `count` messages, each one piece that holds the word `finding`: every revision of a session
    * continues the one before it by one message. */
  private def request(title: String,told: Said,count: Int,source: Option[SourceIdentity],expected: Int): IngestRequest = {
    val base=Fixtures.snapshot()
    val messages=List.tabulate(count)(index => Message(s"m$index",None,"user",s"finding number $index of $title",None,index))
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces+"\n").mkString
    base.copy(source=source.getOrElse(base.source),expectedRevision=expected,metadata=base.metadata.copy(title=title,project=Some(told.project),gitBranch=Some(told.branch),startedAt=Some(told.started),tags=told.tags),
      messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** What a case plants, through the ports: revisions by ingests, publications by the port's own statements, and the
    * worker's retirement after a switch where the case says so. */
  private final class Planted(val s: PostgresStore) {
    private var sources=Map.empty[UUID,SourceIdentity]
    private var revisions=Map.empty[(UUID,Int),IngestRequest]
    private var held=Map.empty[UUID,Claim]
    private var angles=Map.empty[UUID,Double]
    /** The next revision of `session`, or the first revision of a new session of `owner`. Its session. */
    def revision(owner: String,session: Option[UUID],title: String,told: Said): UUID = {
      val number=session.fold(1)(known => revisions.keys.count(_._1==known)+1)
      val asked=request(title,told,number,session.map(sources),number-1)
      val id=s.postgres.ingest(owner,asked).sessionId
      session.foreach(known => assertEquals(id,known,s"$title: a revision of its session"))
      sources+=id -> asked.source; revisions+=(id,number) -> asked
      if(!angles.contains(id)) angles+=id -> 0.05*(angles.size+1)
      id
    }
    /** A session of `owner` with one revision for each of `told`, in their order; nothing of it is published. */
    def session(owner: String,title: String,told: Said*): UUID = {
      val id=revision(owner,None,title,told.head)
      told.tail.foreach(revision(owner,Some(id),title,_))
      id
    }
    /** The claim of the waiting job of `session`: the owner's waiting jobs are claimed in their order until it comes.
      * A claim is kept until its revision is published, under a lease that outlasts the case, so that no worker of
      * the case takes its job. */
    def claim(owner: String,session: UUID): Claim = {
      var taken=0
      while(!held.contains(session)) {
        taken+=1; assert(taken<=64,s"no job of $session to claim")
        val next=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),3600).getOrElse(fail(s"no job of $owner to claim, looking for that of $session"))
        held+=next.sessionId -> next
      }
      held(session)
    }
    /** One piece a message of the claimed revision. */
    private def pieces(session: UUID,revision: Int): List[IndexedChunk] =
      Fragments.split(revisions((session,revision)).messages).zipWithIndex.map((chunk,index) => IndexedChunk(chunk.copy(sessionId=session),at(angles(session)+0.001*index,index*2.399)))
    /** The waiting revision of `session` published by the port alone: staged and switched. No retirement follows, so
      * no row is marked: what a worker leaves that stops between its switch and its retirement. */
    def switched(owner: String,session: UUID): Claim = {
      val taken=claim(owner,session)
      assert(s.postgres.publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,pieces(session,taken.revision)))),s"the publication of revision ${taken.revision} of $session")
      held-=session
      taken
    }
    /** The waiting revision of `session` published as the worker publishes it: the switch, then the worker's
      * retirement (PostgresArchive.retire), whose last step marks the session's rows below the published revision. */
    def published(owner: String,session: UUID): Unit = s.postgres.retire(switched(owner,session))
    /** The published revision of `session`. */
    def publication(session: UUID): Option[Int] = s.db.transaction(c => Sql.one(c,"SELECT g.revision FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",session)(_.getInt(1)))
  }
  /** The invariant of a mark as a reading (docs/operations.md gives it to the operator): the marked rows whose
    * session has no published generation, or one of a revision that is not greater than the row's. */
  private val reading="SELECT count(*) FROM ch_revision_info r JOIN ch_sources s ON s.id=r.session_id LEFT JOIN ch_generations g ON g.id=s.published WHERE r.superseded AND (g.id IS NULL OR r.revision>=g.revision)"
  private def broken(s: PostgresStore): Long = s.db.transaction(c => Sql.one(c,reading)(_.getLong(1)).get)
  /** The marked rows, each by its session and its revision. */
  private def marked(s: PostgresStore): Set[(UUID,Int)] = s.db.transaction(c => Sql.rows(c,"SELECT session_id,revision FROM ch_revision_info WHERE superseded")(r => (uuid(r,1),r.getInt(2)))).toSet
  /** The rows that a marking may mark: those below their session's published revision. */
  private def below(s: PostgresStore): Set[(UUID,Int)] =
    s.db.transaction(c => Sql.rows(c,"SELECT r.session_id,r.revision FROM ch_revision_info r JOIN ch_sources s ON s.id=r.session_id JOIN ch_generations g ON g.id=s.published WHERE r.revision<g.revision")(r => (uuid(r,1),r.getInt(2)))).toSet
  /** A case on the runner's emptied archive, of a space of the suite's form. The invariant's reading is 0 when the
    * case ends. */
  private def archive(run: Planted => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form) { s =>
    run(new Planted(s))
    assertEquals(broken(s),0L,"the invariant's reading when the case ends")
  }
  /** A pass of the maintenance whose marking makes one statement of one row. */
  private def rowByRow(s: PostgresStore): PostgresMaintenance =
    new PostgresMaintenance(s.db.maintenance,logstage.IzLogger(),PostgresMaintenance.partsPerStatement,PostgresMaintenance.statementsPerPass,TextVectorErasure.vectorsPerStatement,TextVectorErasure.vectorLockWait,1,1)

  // ---- The door ----

  /** The agents' door of the store on connections that keep the text of every statement prepared on them. */
  private final class Door(s: PostgresStore) extends AutoCloseable {
    private val recorded=new RecordedStatements()
    private val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
    private val archive=new PostgresArchive(db,s.config)
    def search(budget: SemanticLegBudget): PostgresSearch = new PostgresSearch(db,archive,s.config,budget)
    def search(ranking: LexicalRanking): PostgresSearch = new PostgresSearch(db,archive,s.config,SemanticLegBudget.production,ranking)
    /** The statements prepared since the last call. */
    def sent(): List[String] = recorded.taken()
    def close(): Unit = db.close()
  }
  private def door[A](s: PostgresStore)(run: Door => A): A = Using.resource(new Door(s))(run)
  /** The budgets of a search by meaning under a filter. Under the product's the count is within the exact bound on
    * a case's archive, and the admitted sessions' pieces are ranked exactly: the count and that statement hold the
    * relation. Under an exact bound of 0 the walk of the vector index is sent after the count: it tests each row by
    * the relation's select for one session, and in hybrid mode its word leg reads the relation. */
  private val exactly="the product's budget" -> SemanticLegBudget.production
  private val walked="an exact bound of 0" -> SemanticLegBudget.production.copy(exactScanChunks=0,gatedScanChunks=0)
  private val budgets=List(exactly,walked)
  /** Rankings under which every lexical text takes the statement for many matches and every matching piece is
    * ranked, in each of that statement's two forms: both hold the relation `corpus`. */
  private val rankings=List("many matches, through the index of a list's place" -> LexicalRanking(Int.MaxValue,2,-1,RankedSearches.wide,dense=0),
    "many matches, every matching row" -> LexicalRanking(Int.MaxValue,2,-1,RankedSearches.wide,PlaceForms.Withheld,0))

  // ---- What is read ----

  /** The sessions that the statement of before admits for `reader` under `filter` (`legacyStatement`, the oracle of
    * the suites of the retrieval): the sessions of its corpus, which joins the sources, their published generations
    * and those generations' revisions and names no flag. */
  private def truth(s: PostgresStore,reader: String,filter: SearchFilter): Set[UUID] = {
    val before=s.search.legacyStatement(reader,SearchQuery("",SearchMode.Lexical,filter,1,0),None,None)
    assert(!before.sql.contains("superseded"),before.sql)
    s.db.transaction(c => Sql.rows(c,before.sql+" SELECT DISTINCT session_id FROM corpus",before.args*)(uuid(_,1))).toSet
  }
  /** The sessions of the relation `admitted` that the agents' door builds, each once and with the generation that
    * its source publishes. */
  private def admitted(s: PostgresStore,reader: String,filter: SearchFilter,scope: Option[Set[UUID]]): Set[UUID] = {
    val relation=s.search.admitted(reader,filter,scope.map(literal)).relation
    val rows=s.db.transaction(c => Sql.rows(c,s"WITH ${relation.sql} SELECT a.id,a.published,(SELECT s.published FROM ch_sources s WHERE s.id=a.id) FROM admitted a",relation.args*)(r => (uuid(r,1),uuid(r,2),uuid(r,3))))
    assertEquals(rows.map(_._1).distinct.size,rows.size,"one row a session")
    rows.foreach((id,published,current) => assertEquals(published,current,s"the published generation of $id"))
    rows.map(_._1).toSet
  }
  /** The relation `corpus` as the statement for many matches has it, which is the one of the facets and of the tag
    * catalog: its text and its arguments, cut out of that statement. */
  private def corpusOf(s: PostgresStore,reader: String,filter: SearchFilter,scope: Option[Set[UUID]]): SearchStatement = {
    val many=s.search.statement(reader,SearchQuery("finding",SearchMode.Lexical,filter,1,0),None,None,LegPass.Index,scope.map(literal),Ranked.Many)
    val end=many.sql.indexOf(",matched AS MATERIALIZED(")
    assert(many.sql.startsWith("WITH corpus AS MATERIALIZED(") && end>0,many.sql)
    val relation=many.sql.substring("WITH ".length,end)
    SearchStatement(relation,many.args.take(times(relation,"?")))
  }
  private def corpus(s: PostgresStore,reader: String,filter: SearchFilter,scope: Option[Set[UUID]]): Set[UUID] = {
    val relation=corpusOf(s,reader,filter,scope)
    val rows=s.db.transaction(c => Sql.rows(c,s"WITH ${relation.sql} SELECT id FROM corpus",relation.args*)(uuid(_,1)))
    assertEquals(rows.distinct.size,rows.size,"one row a session")
    rows.toSet
  }
  /** What the relation, the corpus and the statement of before each hold for `reader` under `filter`: `expected`. */
  private def rows(s: PostgresStore,reader: String,filter: SearchFilter,expected: Set[UUID],label: String): Unit =
    assertEquals((truth(s,reader,filter),admitted(s,reader,filter,None),corpus(s,reader,filter,None)),(expected,expected,expected),s"$label: the statement of before, the relation and the corpus")
  /** A page: its hits in their order, each by its session and its piece, and its total. */
  private def page(result: SearchResult): (List[(UUID,UUID)],Int) = (result.hits.map(hit => (hit.session.id,hit.chunks.head.id)),result.total)
  private def same(found: SearchResult,before: SearchResult,label: String): Unit = {
    assertEquals(page(found),page(before),label)
    found.hits.zip(before.hits).foreach((mine,theirs) => assertEqualsDouble(mine.score,theirs.score,1e-9,label))
  }
  private def within(scope: Set[UUID]): SessionScope = SessionScope(scope.toList,Nil)
  private def facets(index: PostgresSearch,filter: SearchFilter,scope: Set[UUID]): FacetsResult = index.facets("a",filter,within(scope),ReadBudget.unrestricted)
  private def tags(index: PostgresSearch,filter: SearchFilter,scope: Set[UUID]): List[Facet] = index.tags("a",TagSearchQuery("",filter,None,TagSearchPolicy.maximumValues,within(scope)))
  /** The facets and the tag catalog of the sessions `of`, by the statements without a filter, which this unit
    * leaves: asked under a scope of exactly those sessions. Of no session: nothing. */
  private def listed(index: PostgresSearch,of: Set[UUID]): (FacetsResult,List[Facet]) = if(of.isEmpty) (FacetsResult(Nil,Nil,Nil),Nil) else (facets(index,none,of),tags(index,none,of))
  /** Every read of reader `a` under `filter`, in the state that the archive is in, finds `expected` and answers
    * what the statement of before answers.
    *  - The statement of before admits `expected`; the relation and the corpus hold `expected`.
    *  - A search by meaning, in semantic and in hybrid mode, under each budget: the page of the statement of before
    *    (hits, pieces, order, scores and total).
    *  - A lexical search by the statement for many matches, in both its forms: the page of the statement of before.
    *  - The facets and the tag catalog: those of `expected` by the statements without a filter.
    *  - Under the scope `scope` too: the relation, the corpus, a hybrid search, the lexical searches and the
    *    facets hold the sessions of `expected` that the scope names. */
  private def answers(s: PostgresStore,d: Door,filter: SearchFilter,expected: Set[UUID],scope: Set[UUID],label: String): Unit = {
    assert(scope.nonEmpty,"a scope of no session is no scope")
    rows(s,"a",filter,expected,label)
    for((budget,value) <- budgets; (mode,text) <- List(SearchMode.Semantic -> "",SearchMode.Hybrid -> "finding")) {
      val q=SearchQuery(text,mode,filter,50,0)
      val found=d.search(value).search("a",q,Some(east))
      assertEquals(found.hits.map(_.session.id).toSet,expected,s"$label: $mode, $budget")
      same(found,s.search.searchLegacy("a",q,Some(east)),s"$label: $mode, $budget")
    }
    val lexical=SearchQuery("finding",SearchMode.Lexical,filter,50,0)
    for((ranking,value) <- rankings) {
      val found=d.search(value).search("a",lexical,None)
      assertEquals(found.hits.map(_.session.id).toSet,expected,s"$label: lexical, $ranking")
      same(found,s.search.searchLegacy("a",lexical,None),s"$label: lexical, $ranking")
    }
    val index=d.search(SemanticLegBudget.production)
    assertEquals((facets(index,filter,Set.empty),tags(index,filter,Set.empty)),listed(index,expected),s"$label: the facets and the tag catalog")
    val named=expected.intersect(scope)
    assertEquals((admitted(s,"a",filter,Some(scope)),corpus(s,"a",filter,Some(scope))),(named,named),s"$label, under a scope: the relation and the corpus")
    def sessions(found: SearchResult): Set[UUID] = { assertEquals(found.total,found.hits.size,s"$label, under a scope"); found.hits.map(_.session.id).toSet }
    assertEquals(sessions(index.search("a",SearchQuery("finding",SearchMode.Hybrid,filter,50,0),within(scope),Some(east),ReadBudget.unrestricted)),named,s"$label, under a scope: hybrid")
    for((ranking,value) <- rankings) assertEquals(sessions(d.search(value).search("a",lexical,within(scope),None,ReadBudget.unrestricted)),named,s"$label, under a scope: lexical, $ranking")
    assertEquals((facets(index,filter,scope),tags(index,filter,scope)),listed(index,named),s"$label, under a scope: the facets and the tag catalog")
  }
  /** The two lexical reads of reader `a` under `filter` that hold neither relation, and that [[answers]] does not
    * have: a word within its number of matches, whose statement tests the session of each matching list row itself,
    * and the empty text, whose statement tests the session of each search row so. Each finds `expected`, each
    * session counted once, and answers what the statement of before answers; under the scope `scope` each finds
    * the sessions of `expected` that the scope names. */
  private def testedByRow(s: PostgresStore,d: Door,filter: SearchFilter,expected: Set[UUID],scope: Set[UUID],label: String): Unit = {
    assert(scope.nonEmpty,"a scope of no session is no scope")
    // The product's ranking: the cases' word, which each planted piece holds, is within its number of matches.
    val index=d.search(SemanticLegBudget.production)
    val named=expected.intersect(scope)
    for((read,text) <- List("lexical, a word within its number of matches" -> "finding","lexical, the empty text" -> "")) {
      val q=SearchQuery(text,SearchMode.Lexical,filter,50,0)
      val found=index.search("a",q,None)
      assertEquals((found.hits.map(_.session.id).toSet,found.total),(expected,expected.size),s"$label: $read")
      same(found,s.search.searchLegacy("a",q,None),s"$label: $read")
      val scoped=index.search("a",q,within(scope),None,ReadBudget.unrestricted)
      assertEquals((scoped.hits.map(_.session.id).toSet,scoped.total),(named,named.size),s"$label, under a scope: $read")
    }
  }

  // ---- Plans ----

  private def str(node: Json,field: String): String = node.hcursor.get[String](field).getOrElse("")
  private def num(node: Json,field: String): Double = node.hcursor.get[Double](field).getOrElse(0.0)
  private def inputs(node: Json): List[Json] = node.hcursor.downField("Plans").values.toList.flatten
  private def under(node: Json): List[Json] = node :: inputs(node).flatMap(under)
  /** The options of a plan that a case prints for the unit's record: what was executed, without costs and times. */
  private val asPrinted="ANALYZE,COSTS OFF,TIMING OFF,BUFFERS OFF,SUMMARY OFF"
  /** `EXPLAIN (options)` of `statement`: planned with its values, or (`generic`) prepared with the types that the
    * driver declares for its values (a string is `varchar`) and executed under `plan_cache_mode =
    * force_generic_plan`, the plan that serves every value. */
  private def explained(s: PostgresStore,statement: SearchStatement,generic: Boolean,options: String): String = IndexedRead.transaction(s.db) { c =>
    if(!generic) Sql.rows(c,s"EXPLAIN ($options) "+statement.sql,statement.args*)(_.getString(1)).mkString("\n") else {
      val parts=statement.sql.split("\\?",-1)
      assertEquals(parts.size-1,statement.args.size,"one bound value a parameter")
      def declared(value: Sql.Param): String = value match { case _: String => "varchar"; case _: UUID => "uuid"; case _: Int => "int4"; case _: Long => "int8"; case _: Boolean => "bool" }
      def constant(value: Sql.Param): String = value match { case text: String => "'"+text.replace("'","''")+"'"; case id: UUID => s"'$id'"; case other => other.toString }
      Sql.exec(c,s"PREPARE filter_relation_case(${statement.args.map(declared).mkString(",")}) AS "+parts.head+parts.tail.zipWithIndex.map((part,index) => s"$$${index+1}$part").mkString)
      try {
        Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
        Sql.rows(c,s"EXPLAIN ($options) EXECUTE filter_relation_case(${statement.args.map(constant).mkString(",")})")(_.getString(1)).mkString("\n")
      } finally Sql.exec(c,"DEALLOCATE filter_relation_case")
    }
  }
  private val regimes=List(false -> "planned with its values",true -> "generic")
  /** A scan of the revisions' rows in an executed plan: the index that it reads the rows through (none: it reads
    * the table), that index's condition, and the rows that it read over its executions: returned, removed by its
    * filter and removed by a recheck. */
  private final case class RevisionScan(index: String,condition: String,read: Long)
  /** The scans of the revisions' rows that stand in the plan of the relation `relation` of the executed `plan`. */
  private def revisionScans(plan: String,relation: String): List[RevisionScan] = RankedSearches.placed(plan).collect { case (`relation`,node) if str(node,"Relation Name")=="ch_revision_info" =>
    val through=if(str(node,"Node Type")=="Bitmap Heap Scan") inputs(node).flatMap(under).filter(input => str(input,"Node Type")=="Bitmap Index Scan") else List(node)
    RevisionScan(through.map(str(_,"Index Name")).mkString("+"),through.map(str(_,"Index Cond")).mkString(" AND "),math.round((num(node,"Actual Rows")+num(node,"Rows Removed by Filter")+num(node,"Rows Removed by Index Recheck"))*num(node,"Actual Loops")))
  }
  /** Prints the executed plans of `statement`, in both regimes, for the unit's record. */
  private def printed(s: PostgresStore,label: String,statement: SearchStatement): Unit = for((generic,regime) <- regimes) {
    println(s"FR2-PLAN ${form.toString.toLowerCase} | $label | $regime")
    explained(s,statement,generic,asPrinted).linesIterator.foreach(line => println(s"FR2-PLAN | $line"))
  }
  /** The relation of `admission` and the relation `corpus` under `filter`, each read whole. */
  private def relations(s: PostgresStore,filter: SearchFilter): List[(String,SearchStatement)] = {
    val relation=s.search.admitted("a",filter,None).relation
    val read=corpusOf(s,"a",filter,None)
    List("admitted" -> SearchStatement(s"WITH ${relation.sql} SELECT count(*) FROM admitted",relation.args),"corpus" -> SearchStatement(s"WITH ${read.sql} SELECT count(*) FROM corpus",read.args))
  }

  // ---- The cases ----

  test("FR2.R1 to FR2.R4: under a filter of any of its five fields the relation of the admitted sessions and the relation corpus join the revision's row that is not marked, ask the owners once and ask a project in the form of the index's first key, with the arguments of before; the select for one session, the scoped sessions' test, the statement's test of a row and the statement of before keep their texts and name no flag; without a filter the relation, the list of ids and the corpus are the texts of before; and of what a search, a facet list and a tag catalog send, a statement names the flag only in those two relations, under a filter only") { archive { planted => door(planted.s) { d =>
    val s=planted.s
    val joined="ch_sources s JOIN ch_generations g ON g.id=s.published JOIN ch_revision_info r ON r.session_id=s.id AND r.revision=g.revision"
    val owners=s"s.owner=ANY(ARRAY(${s.postgres.indexedOwners})) AND NOT s.tombstone"
    val equality=" AND r.metadata->>'project'=?"
    val keyed=s" AND left(r.metadata->>'project',${Database.projectKeyCharacters})=?"
    val scopes=List(None,Some(Set(new UUID(0,1),new UUID(0,2))))
    def in(scope: Option[Set[UUID]]): String = scope.fold("")(_ => " AND s.id=ANY(?::uuid[])")
    val fields=List("a project" -> project("alpha"),"a branch" -> none.copy(gitBranch=Some("main")),"a start after" -> none.copy(after=Some("2026-01-01T00:00:00Z")),"a start before" -> none.copy(before=Some("2026-12-31T00:00:00Z")),
      "a tag" -> none.copy(tags=List("red")),"all five" -> SearchFilter(Some("alpha"),Some("main"),Some("2026-01-01T00:00:00Z"),Some("2026-12-31T00:00:00Z"),List("red","blue")))
    for((name,filter) <- fields) {
      val projects=if(filter.project.isDefined) 1 else 0
      // The filter's conditions as the select for one session has them: the texts of before.
      val one=s.search.admitted("a",filter,None).session.getOrElse(fail(s"$name: no select for one session"))("ch.session_id")
      val head=s"SELECT true FROM $joined WHERE s.id=ch.session_id AND $owners"
      assert(one.sql.startsWith(head),s"$name: the select for one session\n${one.sql}")
      val conditions=one.sql.stripPrefix(head)
      assertEquals((times(conditions,equality),times(one.sql,"superseded"),times(one.sql,"left(")),(projects,0,0),s"$name: the select for one session")
      for(scope <- scopes) {
        val label=s"$name${scope.fold("")(_ => ", under a scope")}"
        val built=s.search.admitted("a",filter,scope.map(literal))
        val relation=s"admitted AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version FROM $joined AND NOT r.superseded WHERE $owners${conditions.replace(equality,keyed)}${in(scope)})"
        assertEquals(built.relation.sql,relation,s"$label: the relation")
        val arguments: List[Sql.Param]=one.args++scope.map(literal).toList
        assertEquals(built.relation.args,arguments,s"$label: the relation's arguments")
        assertEquals((built.filtered,built.session.isDefined,built.ids.isDefined),(true,scope.isEmpty,false),label)
        val read=corpusOf(s,"a",filter,scope)
        assertEquals(read.sql,relation.replace("admitted AS MATERIALIZED(","corpus AS MATERIALIZED(").replace(",g.lineage_version FROM",",g.lineage_version,r.metadata FROM"),s"$label: the corpus")
        assertEquals(read.args,built.relation.args,s"$label: the corpus's arguments")
        // Nowhere else: the scoped sessions' test, the statement's test of a row, the statement of before.
        val elsewhere=built.scope.map(scoped => "the scoped sessions' test" -> scoped.visible.sql).toList++List(
          "the statement's test of a row" -> s.search.statement("a",SearchQuery("finding",SearchMode.Lexical,filter,1,0),None,None,LegPass.Index,scope.map(literal)).sql,
          "the statement of before" -> s.search.legacyStatement("a",SearchQuery("finding",SearchMode.Lexical,filter,1,0),None,None).sql)
        for((what,text) <- elsewhere) assertEquals((times(text,"superseded"),times(text,"left("),times(text,equality)),(0,0,projects),s"$label: $what\n$text")
        built.scope.foreach(scoped => assert(scoped.visible.sql.startsWith(s.postgres.indexVisible),s"$label: the scoped sessions' test\n${scoped.visible.sql}"))
      }
    }
    // Without a filter: the texts of before, which name no flag.
    for(scope <- scopes) {
      val label=s"no filter${scope.fold("")(_ => ", under a scope")}"
      val built=s.search.admitted("a",none,scope.map(literal))
      assertEquals(built.relation.sql,s"admitted AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE ${s.postgres.indexVisible}${in(scope)})",s"$label: the relation")
      assertEquals(built.ids.map(_.sql),Option.when(scope.isEmpty)(s"admitted AS MATERIALIZED(SELECT s.id,s.published FROM ch_sources s WHERE s.published IS NOT NULL AND $owners)"),s"$label: the list of ids")
      assertEquals((built.filtered,built.session.isDefined),(false,false),label)
      assertEquals(corpusOf(s,"a",none,scope).sql,s"corpus AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version,r.metadata FROM $joined WHERE ${s.postgres.indexVisible}${in(scope)})",s"$label: the corpus")
    }
    // What is sent. One session, of one piece that holds the word; each read by what it is to find.
    val session=planted.session("a","sent",said("alpha","main","01-10","red"))
    planted.published("a",session)
    val of=Set(session)
    val every=rankings.head._2
    /** The reads, each with how many of its statements hold one of the two relations under a filter without a
      * scope, and under a filter and a scope. */
    def reads(filter: SearchFilter,scope: Set[UUID]): List[(String,Int,Int,() => Any)] = {
      def search(index: PostgresSearch,text: String,mode: SearchMode): SearchResult = index.search("a",SearchQuery(text,mode,filter,10,0),within(scope),Option.when(mode!=SearchMode.Lexical)(east),ReadBudget.unrestricted)
      def found(result: SearchResult): Unit = assertEquals(result.hits.map(_.session.id).toSet,of)
      List(
        // The count and the admitted sessions' pieces ranked exactly; under a scope the scope's ranking alone, and in hybrid mode its word leg.
        ("semantic, the product's budget",2,0,() => found(search(d.search(exactly._2),"",SearchMode.Semantic))),
        ("hybrid, the product's budget",2,1,() => found(search(d.search(exactly._2),"finding",SearchMode.Hybrid))),
        // The count and the walk, which tests a row by the select for one session; in hybrid mode its word leg reads the relation.
        ("semantic, an exact bound of 0",1,0,() => found(search(d.search(walked._2),"",SearchMode.Semantic))),
        ("hybrid, an exact bound of 0",2,1,() => found(search(d.search(walked._2),"finding",SearchMode.Hybrid))),
        ("lexical, many matches through the index of a list's place",1,1,() => found(search(d.search(every),"finding",SearchMode.Lexical))),
        ("lexical, many matches by every matching row",1,1,() => found(search(d.search(rankings(1)._2),"finding",SearchMode.Lexical))),
        ("lexical, within the number: each row tested",0,0,() => found(search(d.search(exactly._2),"finding",SearchMode.Lexical))),
        ("lexical, the empty text",0,0,() => found(search(d.search(exactly._2),"",SearchMode.Lexical))),
        ("the facets",1,1,() => assert(facets(d.search(exactly._2),filter,scope).projects.nonEmpty)),
        ("the tag catalog",1,1,() => assert(tags(d.search(exactly._2),filter,scope).nonEmpty)))
    }
    val places=List(s"admitted AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version FROM $joined AND NOT r.superseded WHERE $owners AND left(r.metadata->>'project',",
      s"corpus AS MATERIALIZED(SELECT s.id,s.published,g.lineage,g.lineage_version,r.metadata FROM $joined AND NOT r.superseded WHERE $owners AND left(r.metadata->>'project',")
    val asked=project("alpha").copy(tags=List("red"))
    for((filter,scope,label) <- List((asked,Set.empty[UUID],"under a filter"),(asked,of,"under a filter and a scope"),(none,Set.empty[UUID],"without a filter"),(none,of,"under a scope alone")); (name,unscoped,scoped,read) <- reads(filter,scope)) {
      d.sent(); read()
      val sent=d.sent()
      assert(sent.nonEmpty,s"$name, $label: nothing was recorded")
      // The flag and the index's form of the project stand in the two relations' own places and nowhere else.
      for(text <- sent) assertEquals((times(text,"superseded"),times(text,"left(")),(places.map(times(text,_)).sum,places.map(times(text,_)).sum),s"$name, $label\n$text")
      assertEquals(sent.count(_.contains("superseded")),if(filter==none) 0 else if(scope.isEmpty) unscoped else scoped,s"$name, $label: the statements that name the flag, of\n${sent.mkString("\n")}")
    }
    // The statement of before, as the suites send it: no flag.
    d.sent(); assertEquals(d.search(exactly._2).searchLegacy("a",SearchQuery("finding",SearchMode.Hybrid,asked,10,0),Some(east)).hits.map(_.session.id).toSet,of)
    assertEquals(d.sent().count(_.contains("superseded")),0,"the statement of before")
  }}}

  test("FR2.R6 (a): where many revisions of each session are superseded and the pass has marked them, the relation and the corpus under a project, and the count of a search by meaning under it, reach the project's rows through the index of the rows that are not marked, by the index's first key, planned with its values and generic, and read the project's published rows and no marked row; the plans under a project, under a branch, a tag and a time alone and without a filter are printed with nothing marked and with all marked") { archive { planted =>
    val s=planted.s
    // 20 sessions of the project and 60 of six others, each of 8 to 12 revisions that say the same, the last one
    // published by a worker that stops after its switch: 800 rows, 720 of them below a publication.
    val (wanted,others)=(20,60)
    val sessions=for(n <- (0 until wanted+others).toList) yield {
      val told=if(n<wanted) said("wanted","main","01-10") else said(s"other-${n%6}",if(n%12==0) "rare" else "main",if(n%12==2) "11-01" else "01-10",(if(n%12==1) List("rare") else Nil)*)
      val revisions=8+n%5
      val id=planted.session("a",s"session $n",List.fill(revisions)(told)*)
      planted.switched("a",id)
      (id,told,revisions)
    }
    val ofProject=sessions.collect { case (id,told,_) if told.project=="wanted" => id }.toSet
    val (rowsOfProject,superseded)=(sessions.collect { case (_,told,revisions) if told.project=="wanted" => revisions }.sum,sessions.map(_._3-1).sum)
    assertEquals((ofProject.size,rowsOfProject,sessions.map(_._3).sum,superseded),(20,200,800,720))
    val alone=List("a branch alone" -> none.copy(gitBranch=Some("rare")),"a tag alone" -> none.copy(tags=List("rare")),"a time alone" -> none.copy(after=Some("2026-06-01T00:00:00Z")))
    val expected: Map[String,Set[UUID]]=Map("a branch alone" -> sessions.collect { case (id,told,_) if told.branch=="rare" => id }.toSet,"a tag alone" -> sessions.collect { case (id,told,_) if told.tags.contains("rare") => id }.toSet,
      "a time alone" -> sessions.collect { case (id,told,_) if told.started.startsWith("2026-11") => id }.toSet)
    assertEquals(expected.values.map(_.size).toList,List(5,5,5))
    def unmarked(of: String): Long = s.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_revision_info WHERE NOT superseded AND metadata->>'project'=?",of)(_.getLong(1)).get)
    // The count of a search by meaning under the project (PieceRetrieval.count, with the gate of unit MF): the
    // statement that every such search sends first, which holds the relation.
    val count=new PieceRetrieval(s.config,SemanticLegBudget.production,LexicalRanking.production).count(s.search.admitted("a",project("wanted"),None),stored(s))
    /** The answers, and the plans for the record, in the state `state`. */
    def recorded(state: String): Unit = {
      s.db.transaction(c => Sql.exec(c,"ANALYZE"))
      rows(s,"a",project("wanted"),ofProject,s"$state, the project")
      for((name,filter) <- alone) rows(s,"a",filter,expected(name),s"$state, $name")
      for((name,filter) <- ("a project" -> project("wanted")) :: alone; (relation,statement) <- relations(s,filter)) printed(s,s"$state | $name | $relation",statement)
      printed(s,s"$state | a project | the count of a search by meaning",count)
      printed(s,s"$state | no filter | corpus",relations(s,none)(1)._2)
      // Under a filter without a project the plan is the planner's choice at the size of the table, and the case
      // holds what is the same in both regimes: the relation has the filter's sessions, and the revisions' rows
      // are read through the same index, as many of them, whether the statement is planned with its values or not.
      for((name,filter) <- alone; (relation,statement) <- relations(s,filter)) {
        def planned(prepared: Boolean): (List[Long],List[(String,Long)]) = {
          val plan=explained(s,statement,prepared,"ANALYZE,FORMAT JSON")
          val held=RankedSearches.nodes(plan).filter(node => str(node,"CTE Name")==relation).map(node => math.round(num(node,"Actual Rows")*num(node,"Actual Loops")))
          (held,revisionScans(plan,relation).map(scan => (scan.index,scan.read)))
        }
        val (valued,generic)=(planned(false),planned(true))
        assertEquals((valued._1,generic._1),(List(expected(name).size.toLong),List(expected(name).size.toLong)),s"$state, $name, $relation: the rows of the relation, planned with its values and generic")
        assertEquals(generic._2,valued._2,s"$state, $name, $relation: the scans of the revisions' rows of the generic plan and of the plan with its values")
      }
    }
    // Nothing is marked: the state right after the migration. Every revision's row is in the index.
    assertEquals((marked(s),unmarked("wanted")),(Set.empty[(UUID,Int)],rowsOfProject.toLong))
    recorded("nothing marked")
    // The pass marks: every row below its session's published revision, and no other.
    s.maintenance.tune.unsafeRunSync()
    assertEquals((marked(s).size,marked(s)==below(s),unmarked("wanted")),(superseded,true,wanted.toLong))
    recorded("all marked")
    // Under the project: through the index, by its first key, and the project's published rows alone.
    for((generic,regime) <- regimes; (relation,statement) <- relations(s,project("wanted")):+("admitted" -> count)) {
      val plan=explained(s,statement,generic,"ANALYZE,FORMAT JSON")
      val label=s"${if(statement eq count) "the count's " else ""}$relation, $regime"
      val scans=revisionScans(plan,relation)
      assertEquals(scans.map(scan => (scan.index,scan.read)),List((Database.projectIndex,wanted.toLong)),s"$label: the scans of the revisions' rows, each by its index and the rows it read, of ${scans.mkString("; ")}")
      assert(scans.head.condition.contains(s"(metadata ->> 'project'::text), ${Database.projectKeyCharacters})"),s"$label: the index's condition is not on its first key: ${scans.head.condition}")
    }
  }}

  test("FR2.R5 (b), (g): a search, a facet list and a tag catalog under a project, a branch, a tag, a time bound and two fields together answer what the statement of before answers and find the sessions by their published revisions, never by a superseded one: with nothing marked, after the retirement of a publication by the port marked its session's rows, after that of a publication by a worker, after each row that a pass marks, and after a pass of the product's bounds; a marking marks exactly the rows below a published revision, and the invariant's reading is 0 in each state") { archive { planted => door(planted.s) { d =>
    val s=planted.s
    s.share("b","a")
    // A worker's session first, while no other job waits: published twice by a worker that stops after its switch,
    // its second publication a version of the first one's lineage. The worker's annotator gives every piece the
    // tag `wordtag`, a tag of the generation and of no revision's metadata.
    val stopping=SearchWordsFixtures.worker(new ForwardingArchive(s.postgres) { override def retire(c: Claim): Unit = () },s.config,false)
    val grown=planted.session("a","grown",said("alpha","main","01-10","red"))
    SearchWordsFixtures.drain(stopping)
    planted.revision("a",Some(grown),"grown",said("omega","wip","09-10","amber"))
    SearchWordsFixtures.drain(stopping)
    assertEquals((planted.publication(grown),s.db.transaction(c => Sql.one(c,"SELECT g.lineage_version IS NOT NULL FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",grown)(_.getBoolean(1)))),(Some(2),Some(true)))
    // The sessions of the port's publications. A superseded revision says something else than the published one.
    val first=planted.session("a","first",said("gone","old","01-05","stale"),said("gone","old","01-05","stale"),said("alpha","main","01-10","red"))
    planted.switched("a",first)
    val second=planted.session("a","second",said("alpha","main","01-10","red"))
    planted.switched("a",second)
    planted.revision("a",Some(second),"second",said("beta","dev","03-10","red","blue"))
    planted.switched("a",second)
    val third=planted.session("a","third",said("beta","dev","03-10"),said("alpha","dev","05-10","blue"))
    planted.switched("a",third)
    val shared=planted.session("b","shared",said("beta","main","01-10","red"),said("alpha","main","07-10"))
    planted.switched("b",shared)
    // No reader a finds these: another owner's that is not shared, a session without a publication, a head's values.
    val foreign=planted.session("c","foreign",said("alpha","main","01-10","red"))
    planted.switched("c",foreign)
    val unpublished=planted.session("a","unpublished",said("alpha","main","01-10","red"))
    planted.claim("a",unpublished)
    val ahead=planted.session("a","ahead",said("beta","main","02-10","blue"))
    planted.switched("a",ahead)
    planted.revision("a",Some(ahead),"ahead",said("alpha","dev","08-10","red"))
    planted.claim("a",ahead)
    // What the switches queued is retired by the maintenance's own step, which marks nothing.
    s.maintenance.retire.unsafeRunSync()
    val scope=Set(first,second,foreign,unpublished)
    val filters=List("the project alpha" -> project("alpha"),"the project beta" -> project("beta"),"a project of superseded revisions alone" -> project("gone"),"the branch dev" -> none.copy(gitBranch=Some("dev")),
      "the tag red" -> none.copy(tags=List("red")),"the tag of the worker's generation" -> none.copy(tags=List("wordtag")),"a start after April" -> none.copy(after=Some("2026-04-01T00:00:00Z")),
      "a start before February" -> none.copy(before=Some("2026-02-01T00:00:00Z")),"the project alpha and the tag red" -> project("alpha").copy(tags=List("red")),"the project alpha and the branch main" -> project("alpha").copy(gitBranch=Some("main")))
    def state(name: String,expected: List[Set[UUID]],whole: Boolean): Unit = {
      assertEquals(expected.size,filters.size)
      for(((label,filter),sessions) <- filters.zip(expected)) if(whole) answers(s,d,filter,sessions,scope,s"$name, $label") else rows(s,"a",filter,sessions,s"$name, $label")
      assertEquals(broken(s),0L,s"$name: the invariant's reading")
    }
    // Nothing is marked, and there are rows to mark: the state right after the migration.
    assertEquals((marked(s),below(s)),(Set.empty[(UUID,Int)],Set((grown,1),(first,1),(first,2),(second,1),(third,1),(shared,1))))
    val before=List(Set(first,third,shared),Set(second,ahead),Set.empty[UUID],Set(second,third),Set(first,second),Set(grown),Set(third,shared,grown),Set(first),Set(first),Set(first,shared))
    state("nothing marked",before,true)
    // A publication with its retirement, by the port and by a worker: each marks its own session's rows. In each
    // state the answers are read before the marks: a mark that is wrong shows as a session that a filter loses.
    val after=List(Set(first,second,third,shared),Set(ahead),Set.empty[UUID],Set(third),Set(first),Set(grown),Set(second,third,shared,grown),Set(first),Set(first),Set(first,second,shared))
    planted.revision("a",Some(second),"second",said("alpha","main","06-10","green"))
    planted.published("a",second)
    state("after the retirement of a publication by the port",after,true)
    assertEquals(marked(s),Set((second,1),(second,2)))
    planted.revision("a",Some(grown),"grown",said("omega","main","09-10","amber"))
    SearchWordsFixtures.drain(SearchWordsFixtures.worker(s.postgres,s.config,false))
    assertEquals(planted.publication(grown),Some(3))
    state("after the retirement of a publication by a worker",after,true)
    assertEquals(marked(s),Set((second,1),(second,2),(grown,1),(grown,2)))
    // During a marking by the pass: after each row that it marks.
    val pass=rowByRow(s)
    var passes=0
    while(marked(s)!=below(s)) {
      passes+=1; assert(passes<=16,"the passes do not end")
      val had=marked(s)
      pass.tune.unsafeRunSync()
      state(s"after pass $passes of one row",after,passes==1)
      assertEquals((marked(s).size,had.subsetOf(marked(s)),marked(s).subsetOf(below(s))),(had.size+1,true,true),s"pass $passes")
    }
    assertEquals((passes,marked(s)),(4,Set((second,1),(second,2),(grown,1),(grown,2),(first,1),(first,2),(third,1),(shared,1))))
    // A pass of the product's bounds finds nothing more to mark.
    s.maintenance.tune.unsafeRunSync()
    state("after a pass of the product's bounds",after,true)
    assertEquals(marked(s),below(s))
  }}}

  test("FR2.R5 (c), (g): a session whose head is ahead of its publication is found under its published revision's project, branch and tag and not under the head's, before and after a pass; once the head is published, under the head's and not under the earlier revision's, before a marking and after a pass marked the earlier revision's row; and again where a later head is ahead of a publication whose earlier rows are marked, and after that head is published with its retirement") { archive { planted => door(planted.s) { d =>
    val s=planted.s
    val other=planted.session("a","other",said("delta","main","01-10"))
    planted.published("a",other)
    val ahead=planted.session("a","ahead",said("alpha","main","01-10","red"))
    planted.published("a",ahead)
    planted.revision("a",Some(ahead),"ahead",said("delta","dev","08-10","blue"))
    planted.claim("a",ahead)
    val filters=List("the project alpha" -> project("alpha"),"the project delta" -> project("delta"),"the project epsilon" -> project("epsilon"),"the branch dev" -> none.copy(gitBranch=Some("dev")),"the tag blue" -> none.copy(tags=List("blue")),
      "the project delta and the branch dev" -> project("delta").copy(gitBranch=Some("dev")))
    def state(name: String,expected: List[Set[UUID]],marks: Set[(UUID,Int)]): Unit = {
      assertEquals(expected.size,filters.size)
      // The answers before the marks: a mark that is wrong shows as a session that a filter loses.
      for(((label,filter),sessions) <- filters.zip(expected)) answers(s,d,filter,sessions,Set(ahead),s"$name, $label")
      assertEquals(marked(s),marks,s"$name: the marked rows")
      assertEquals(broken(s),0L,s"$name: the invariant's reading")
    }
    def passed(): Unit = s.maintenance.tune.unsafeRunSync()
    // The head, revision 2, is ahead of the publication, revision 1.
    val first=List(Set(ahead),Set(other),Set.empty[UUID],Set.empty[UUID],Set.empty[UUID],Set.empty[UUID])
    state("a head ahead of its publication",first,Set.empty)
    passed()
    state("a head ahead of its publication, after a pass",first,Set.empty)
    // The head is published, by a worker that stops after its switch: revision 1's row is superseded and not marked.
    planted.switched("a",ahead)
    val second=List(Set.empty[UUID],Set(ahead,other),Set.empty[UUID],Set(ahead),Set(ahead),Set(ahead))
    state("the head published, nothing marked",second,Set.empty)
    passed()
    state("the head published, after a pass",second,Set((ahead,1)))
    // A later head, revision 3, ahead of the publication, revision 2, whose earlier row is marked.
    planted.revision("a",Some(ahead),"ahead",said("epsilon","main","09-10"))
    planted.claim("a",ahead)
    state("a later head ahead of its publication",second,Set((ahead,1)))
    passed()
    state("a later head ahead of its publication, after a pass",second,Set((ahead,1)))
    planted.published("a",ahead)
    state("the later head published with its retirement",List(Set.empty[UUID],Set(other),Set(ahead),Set.empty[UUID],Set.empty[UUID],Set.empty[UUID]),Set((ahead,1),(ahead,2)))
  }}}

  test("FR2.R3 (d): the two bounds' tie: a filter's project has at most 256 characters and the index's first key holds 257, and a filter of a project of 255, of 256 and of 256 characters of several bytes finds the session of exactly that project, beside sessions whose projects go on after it, to 257 and to 300 characters, two of them equal in their first 257; so do the two lexical reads that hold neither relation and test each row's session themselves, a word within its number of matches and the empty text, without a scope and under one that names the projects of 256 characters and those that go on after them; no project of more than 256 characters is a filter, and no filter of the first 256 or 255 characters of a longer project finds its session") { archive { planted => door(planted.s) { d =>
    val s=planted.s
    def legal(name: String): Boolean = try { SearchPolicy.validate(project(name)); true } catch { case refused: DomainError if refused.code=="invalid" => false }
    // The filter's bound and the index's differ by one.
    assertEquals((Database.projectKeyCharacters,legal("x"*(Database.projectKeyCharacters-1)),legal("x"*Database.projectKeyCharacters)),(257,true,false))
    val short="p"+"x"*254
    val exact=short+"y"
    val longer=exact+"z"
    val (long,twin)=(longer+"w"*43,longer+"v"*43)
    // Characters of two bytes, and of four (two UTF-16 units each: 128 of them are the 256 units a filter may have).
    val wide="\u00e9"*256
    val wider=wide+"\u00e9"
    val astral="\ud83d\ude00"*128
    val astralLonger=astral+"\ud83d\ude00"
    assertEquals(List(short,exact,longer,long,twin,wide,wider,astral,astralLonger).map(name => (name.codePointCount(0,name.length),legal(name))),
      List((255,true),(256,true),(257,false),(300,false),(300,false),(256,true),(257,false),(128,true),(129,false)))
    assertEquals((long.take(257),long==twin),(twin.take(257),false))
    val projects=List("255" -> short,"256" -> exact,"257" -> longer,"300" -> long,"300, the twin" -> twin,"256 of two bytes" -> wide,"257 of two bytes" -> wider,"128 of four bytes" -> astral,"129 of four bytes" -> astralLonger)
    val sessions=projects.map { (name,value) =>
      val id=planted.session("a",s"project of $name",said(value,"main","01-10"))
      planted.published("a",id)
      value -> id
    }.toMap
    s.db.transaction(c => Sql.exec(c,"ANALYZE"))
    // A legal filter finds the session of exactly its project.
    for((name,value) <- projects if legal(value)) answers(s,d,project(value),Set(sessions(value)),Set(sessions(exact),sessions(longer)),s"the project of $name characters")
    // So do the two lexical reads that hold neither relation and test a row's session by the filter themselves;
    // under a scope too, which names the projects of 256 characters and those that go on after them.
    val tied=Set(exact,longer,long,twin,wide,wider).map(sessions)
    for((name,value) <- projects if legal(value)) testedByRow(s,d,project(value),Set(sessions(value)),tied,s"the project of $name characters")
    // A longer project is no filter, and the filters of its first characters find other sessions than its own.
    for((name,value) <- projects if !legal(value)) {
      val refused=intercept[DomainError](d.search(exactly._2).search("a",SearchQuery("",SearchMode.Semantic,project(value),10,0),Some(east)))
      assertEquals(refused.code,"invalid",name)
      // Its first 256 UTF-16 units, the longest filter that begins as it does, and those less their last character.
      val whole=value.take(256)
      for((cut,what) <- List(whole -> "its first 256 units",whole.substring(0,whole.offsetByCodePoints(whole.length,-1)) -> "its first 256 units less a character")) {
        assert(legal(cut),s"$name, $what")
        val found=admitted(s,"a",project(cut),None)
        assertEquals((found,found(sessions(value))),(sessions.get(cut).toSet,false),s"the project of $name characters, $what")
        rows(s,"a",project(cut),sessions.get(cut).toSet,s"the project of $name characters, $what")
      }
    }
  }}}

  test("FR2.R2 (e): who may be found under a filter: the reader's own sessions and those of an owner who shares a group with the reader, where the owner is enabled and the owner's indexing is on; not a session of an owner in another group of that owner's alone, of a disabled owner, of an owner whose indexing is off, a tombstone, a purged session, nor anything for a disabled reader or once the sharing is revoked; for each reader the statement of before, the relation and the corpus hold the same sessions") { archive { planted => door(planted.s) { d =>
    val s=planted.s
    val alpha=project("alpha")
    def session(owner: String,title: String): UUID = { val id=planted.session(owner,title,said("beta","main","01-05"),said("alpha","main","01-10","red")); planted.published(owner,id); id }
    val (mine,theirs,foreign,gone,purged)=(session("a","mine"),session("b","theirs"),session("c","foreign"),session("a","gone"),session("a","purged"))
    // Reader a and owner b are in one group, owner b and owner c in another: a and c share none.
    s.share("b","a"); s.share("b","c")
    // A tombstone whose publication is left, the state of the fixtures of the retrieval's suites, which no purge of
    // the server leaves: the relation's own condition on the source is all that keeps it out. And a purge.
    s.db.transaction(c => Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",gone))
    s.purge(purged)
    def readers(a: Set[UUID],b: Set[UUID],c: Set[UUID],label: String): Unit = for((reader,expected) <- List("a" -> a,"b" -> b,"c" -> c)) rows(s,reader,alpha,expected,s"$label, reader $reader")
    answers(s,d,alpha,Set(mine,theirs),Set(mine,foreign,gone),"the groups")
    readers(Set(mine,theirs),Set(mine,theirs,foreign),Set(theirs,foreign),"the groups")
    s.chooseIndexing("b",false)
    try { answers(s,d,alpha,Set(mine),Set(mine,theirs),"owner b's indexing off"); readers(Set(mine),Set(mine,foreign),Set(foreign),"owner b's indexing off") } finally s.chooseIndexing("b",true)
    s.chooseIndexing("a",false)
    try { answers(s,d,alpha,Set(theirs),Set(mine,theirs),"reader a's own indexing off"); readers(Set(theirs),Set(theirs,foreign),Set(theirs,foreign),"reader a's own indexing off") } finally s.chooseIndexing("a",true)
    s.disable("b")
    try { answers(s,d,alpha,Set(mine),Set(mine,theirs),"owner b disabled"); readers(Set(mine),Set.empty,Set(foreign),"owner b disabled") } finally s.enable("b")
    s.disable("a")
    try readers(Set.empty,Set(theirs,foreign),Set(theirs,foreign),"reader a disabled") finally s.enable("a")
    s.revokeSharing("b","a")
    try { answers(s,d,alpha,Set(mine),Set(mine,theirs),"the sharing revoked"); readers(Set(mine),Set(theirs,foreign),Set(theirs,foreign),"the sharing revoked") } finally s.share("b","a")
    answers(s,d,alpha,Set(mine,theirs),Set(mine,foreign,gone),"the groups again")
  }}}

  test("FR2.R8, a wrong mark: the row of a session's published revision marked by hand, as no statement of the server marks one: the invariant's reading counts it; under a filter the session is in the statement of before and in neither relation, and the facets, the tag catalog, a lexical search for many matches and a search by meaning that ranks exactly leave it out, while a lexical search within its number of matches and the walk of the vector index, which test a row's session themselves, find it, and so does a Hybrid search by its vector leg, which is the walk or the ranking of a scope around the session (no word leg runs beside it: the fixture's vector leg has less than a full window); under that scope and the filter the facets, the tag catalog and a lexical search for many matches are empty; without a filter every read finds it; the operator's unmarking of the rows that the reading counts changes that row alone, the reading is 0 and every read under the filter finds the session again") { archive { planted => door(planted.s) { d =>
    val s=planted.s
    val kept=planted.session("a","kept",said("alpha","main","01-10","red"))
    planted.published("a",kept)
    val lost=planted.session("a","lost",said("alpha","main","01-05"),said("alpha","main","01-10","red"))
    planted.published("a",lost)
    val (alpha,both)=(project("alpha"),Set(kept,lost))
    answers(s,d,alpha,both,both,"before the wrong mark")
    assertEquals(marked(s),Set((lost,1)))
    // The wrong mark: the published revision's row. docs/operations.md says what it does and what an operator does.
    assertEquals(s.db.transaction(c => Sql.exec(c,"UPDATE ch_revision_info SET superseded=true WHERE session_id=? AND revision=2",lost)),1)
    assertEquals(broken(s),1L)
    def search(index: PostgresSearch,text: String,mode: SearchMode,filter: SearchFilter): Set[UUID] =
      index.search("a",SearchQuery(text,mode,filter,50,0),Option.when(mode!=SearchMode.Lexical)(east)).hits.map(_.session.id).toSet
    val index=d.search(exactly._2)
    // Under the filter the two relations lose the session, and so does what reads them.
    assertEquals((truth(s,"a",alpha),admitted(s,"a",alpha,None),corpus(s,"a",alpha,None)),(both,Set(kept),Set(kept)),"under the filter: the statement of before, the relation and the corpus")
    assertEquals((search(index,"",SearchMode.Semantic,alpha),search(index,"finding",SearchMode.Hybrid,alpha)),(Set(kept),Set(kept)),"under the filter: a search by meaning that ranks exactly")
    for((ranking,value) <- rankings) assertEquals(search(d.search(value),"finding",SearchMode.Lexical,alpha),Set(kept),s"under the filter: lexical, $ranking")
    assertEquals((facets(index,alpha,Set.empty),tags(index,alpha,Set.empty)),listed(index,Set(kept)),"under the filter: the facets and the tag catalog")
    // What tests a row's session itself reads no mark, and finds it.
    assertEquals((search(index,"finding",SearchMode.Lexical,alpha),search(d.search(walked._2),"",SearchMode.Semantic,alpha)),(both,both),"under the filter: a lexical search within its number of matches, and the walk")
    // In Hybrid the candidates are the two legs' rows together, and the vector leg by the walk has the session. No word
    // leg runs here: it starts only beside a full window of the vector leg, which this fixture does not fill.
    assertEquals(search(d.search(walked._2),"finding",SearchMode.Hybrid,alpha),both,"under the filter: hybrid, its vector leg by the walk")
    // Under a scope around the session, and the filter of its project (ruling 2 of the unit, after the review): the
    // scope's ranking by meaning asks for the scope's sessions itself and reads no mark, so a search by meaning finds
    // the session, a Hybrid one does by that same vector leg (again no word leg runs), and so does a lexical search
    // within its number of matches. What reads the relations has no row: the facets, the tag catalog and a lexical
    // search for many matches.
    def scoped(index: PostgresSearch,text: String,mode: SearchMode): Set[UUID] =
      index.search("a",SearchQuery(text,mode,alpha,50,0),within(Set(lost)),Option.when(mode!=SearchMode.Lexical)(east),ReadBudget.unrestricted).hits.map(_.session.id).toSet
    assertEquals((scoped(index,"",SearchMode.Semantic),scoped(index,"finding",SearchMode.Hybrid),scoped(index,"finding",SearchMode.Lexical)),(Set(lost),Set(lost),Set(lost)),"under the scope and the filter: by meaning, hybrid, and lexical within its number of matches")
    assertEquals((facets(index,alpha,Set(lost)),tags(index,alpha,Set(lost))),listed(index,Set.empty),"under the scope and the filter: the facets and the tag catalog")
    for((ranking,value) <- rankings) assertEquals(scoped(d.search(value),"finding",SearchMode.Lexical),Set.empty[UUID],s"under the scope and the filter: lexical, $ranking")
    assertEquals((admitted(s,"a",alpha,Some(Set(lost))),corpus(s,"a",alpha,Some(Set(lost)))),(Set.empty[UUID],Set.empty[UUID]),"under the scope and the filter: the relation and the corpus")
    // Without a filter every read finds it.
    assertEquals((admitted(s,"a",none,None),corpus(s,"a",none,None),search(index,"",SearchMode.Semantic,none),search(index,"finding",SearchMode.Hybrid,none)),(both,both,both,both),"without a filter")
    for((ranking,value) <- rankings) assertEquals(search(d.search(value),"finding",SearchMode.Lexical,none),both,s"without a filter: lexical, $ranking")
    assertEquals((facets(index,none,Set.empty),tags(index,none,Set.empty)),listed(index,both),"without a filter: the facets and the tag catalog")
    // The operator's unmarking of the rows that the reading counts (docs/operations.md): that row and no other.
    assertEquals(s.db.transaction(c => Sql.exec(c,"UPDATE ch_revision_info r SET superseded=false FROM ch_sources s LEFT JOIN ch_generations g ON g.id=s.published WHERE s.id=r.session_id AND r.superseded AND (g.id IS NULL OR r.revision>=g.revision)")),1)
    assertEquals((broken(s),marked(s)),(0L,Set((lost,1))))
    answers(s,d,alpha,both,both,"after the operator's unmarking")
  }}}
}
final class FilterRelationTest extends FilterRelationCases(SpaceForm.Text)
final class FilterRelationPieceTest extends FilterRelationCases(SpaceForm.Piece)
