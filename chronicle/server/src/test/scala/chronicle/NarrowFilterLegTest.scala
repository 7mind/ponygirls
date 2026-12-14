package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.postgres.PostgresCandidatePolicy
import scala.concurrent.duration.*
import scala.util.Try

/** The two statements by which the Archive ranks a term's leg exactly (PostgresArchiveIndex: the count of the
  * leg's visible set, and the page statement with the leg ranked exactly), as a list request sends them and a
  * search that is not answered by clauses: they ask for the search rows of the admitted sessions, session by
  * session, and for no other session's (unit NF of the campaign "embedding models", its requirements NF.R1 to
  * NF.R22 as far as they are the Archive's). A session is admitted when it is a row of the page's `corpus` whose
  * owner's indexing is on and that passes the expression's required fields.
  *
  * When a read sends them (unit LC of that campaign, the list counts first). A request without a required field
  * sends its page with the legs through the vector index first, then the count, up to a bound, where a leg came
  * back short, and the page once more with that leg exact where the set is within the exact bound. A request
  * under a required field sends the count first, and no pass through the index before it: the same rows, counted
  * behind the gate of the retrieval of pieces, up to a limit that the statement chooses by the pieces that the
  * publications of the admitted sessions recorded; a set within the exact bound of that limit is ranked exactly
  * in the page statement, which is sent once, and a larger one goes through the index, with the count up to a
  * bound sent again only before a completion (unit MF).
  *
  * No builder of the count is open to a suite, so a case takes both statements as a read sent them, with their
  * bound values, from a pool that records ([[SentStatements]]), and executes or explains them again.
  *
  * PostgreSQL only: the statements are this store's. Once for each stored form of the configured space. */
abstract class NarrowFilterLegCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=20.minutes
  private val east=List(1.0,0.0,0.0)
  private val west=List(-1.0,0.0,0.0)
  /** The vector of a request's second term, where a case gives its terms two. */
  private val second=List(0.6,0.8,0.0)
  /** A unit vector at angle `theta` from `east`, turned by `turn` around it. */
  private def at(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
  private val roomy="64MB"
  private val tight="4MB"
  private def stored(s: PostgresStore): StoredVector = PostgresAdapter.stored(s.db,s.config)
  private def literal(ids: Iterable[UUID]): String = ids.map(_.toString).toList.sorted.mkString("{",",","}")
  private def listed(expression: String,limit: Int=100): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,true)

  // ---- What a read sent ----

  /** The archive index on a pool of the store's database that keeps every statement the pool sends, with its bound
    * values, under the budget of a semantic leg that a case gives. */
  private final class Door(s: PostgresStore,budget: SemanticLegBudget) extends AutoCloseable {
    private val recorded=new SentStatements
    private val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),recorded)
    val index=new PostgresArchiveIndex(db,new PostgresArchive(db,s.config),s.config,budget)
    /** `read`'s answer and every statement it sent, in order, each with its bound values. */
    def executed[A](read: => A): (A,List[SentStatements.Sent]) = { recorded.taken(); val result=read; (result,recorded.taken()) }
    def close(): Unit = db.close()
  }
  private def door[A](s: PostgresStore,budget: SemanticLegBudget)(run: Door => A): A = { val opened=new Door(s,budget); try run(opened) finally opened.close() }
  /** The product's budget with a first pass that ends after the vector index's first batch: where that batch holds
    * rows of sessions that are not admitted alone, a leg comes back short, and the read sends the count. */
  private val oneBatch=SemanticLegBudget.production.copy(firstScanTuples=1)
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
  // The parts of a statement's text by which a case tells what it is.
  private val corpus="WITH corpus AS MATERIALIZED("
  /** The count of a leg's visible set: the rows of the corpus's sessions that it counts, up to a bound. */
  private val counted=") SELECT count(*) FROM (SELECT 1 FROM corpus c "
  /** The count that a request under a required field sends before its legs (unit LC, the list counts first): the
    * same rows, counted up to a limit that the statement chooses behind the gate of the retrieval of pieces, the
    * relation `gate` after `corpus`; one row, the count and whether the pieces that the publications of the
    * admitted sessions recorded were within the gate. */
  private val gate=",gate AS MATERIALIZED("
  private val gated=" SELECT (SELECT count(*) FROM (SELECT 1 FROM corpus c "
  private def isCount(sql: String): Boolean = sql.startsWith(corpus) && sql.contains(counted)
  private def isGated(sql: String): Boolean = sql.startsWith(corpus) && sql.contains(gate) && sql.contains(gated)
  /** The relation of a term's leg in a page statement. */
  private def leg(term: Int): String = s",a$term AS MATERIALIZED("
  /** A leg that is ordered through a vector index: of the form `piece` by the index's own expression of a search
    * row's vector, of the form `text` over the entries of the space's vector table. */
  private def throughIndex(sql: String): Boolean = sql.contains("ORDER BY l2_normalize(ch.embedding)::halfvec(") || sql.contains(" v CROSS JOIN LATERAL(SELECT ch.* FROM ch_text_pieces_")
  /** What a search that is not answered by clauses writes before each of its page statements: the relation that it
    * keeps the page in. */
  private val kept="CREATE TEMP TABLE ch_archive_search_page ON COMMIT DROP AS "
  /** Of what a read sent: its counts of the visible set in their order, the one behind the gate and the one up to
    * a bound alike, and its page statements in their order, a search's without the relation that it keeps the page
    * in. */
  private def sentBy(sent: List[SentStatements.Sent]): (List[SentStatements.Sent],List[SentStatements.Sent]) = {
    val selects=sent.map(statement => statement.copy(sql=statement.sql.stripPrefix(kept)))
    (selects.filter(statement => isCount(statement.sql) || isGated(statement.sql)),selects.filter(statement => statement.sql.startsWith(corpus) && statement.sql.contains(leg(0))))
  }
  /** The row of a count behind the gate, executed again with the values that the read bound: the pieces counted,
    * and whether the recorded pieces were within the gate. */
  private def gatedRow(s: PostgresStore,count: SentStatements.Sent): (Long,Boolean) = {
    assert(isGated(count.sql),s"a count behind the gate:\n${count.sql}")
    s.db.transaction(c => Sql.one(c,count.sql,bound(count)*)(r => (r.getLong(1),r.getBoolean(2))).get)
  }
  /** A request of the list, or (`search`) of a search in a column's order, which is not answered by clauses: the
    * expression, its reader, and the vector of each of its terms' texts. */
  private final case class Request(reader: String,expression: String,vector: List[Double],search: Boolean) {
    val parsed: ParsedArchiveExpression=ArchiveExpression.parse(expression)
    private def vectors: List[ArchiveVector] = parsed.textOperands.map(ArchiveVector(_,vector))
    /** The search, in the order of a column or (`relevance`) by relevance. */
    def searched(index: PostgresArchiveIndex,relevance: Boolean): ArchiveSearchResult = {
      val q=ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,ArchiveSearchPolicy.maximumPageSize,relevance)
      assertEquals(ArchiveClauses.route(q,parsed),ClauseRoute.Statements,s"`$expression`, by relevance $relevance, is not answered by clauses")
      index.sourceSearch(reader,q,parsed,vectors,ReadBudget.unrestricted)
    }
    def send(index: PostgresArchiveIndex): ArchiveResult = if(search) searched(index,false).page else index.browse(reader,listed(expression),parsed,vectors)
  }
  /** What a read sent of a term's legs and of the settings of the vector index's scan, in order: a setting (`set`);
    * a page statement whose leg goes through the index (`index`) or is exact (`exact`); the count up to a bound
    * (`count`) and the count behind the gate (`gated count`); the lock statement of a read whose page names the
    * lineages' segments before the search rows (`lock`). A search keeps each page in a relation, and a pass of it
    * is three statements: the relation dropped (`drop`), the page statement that fills it (`kept index`,
    * `kept exact`), and the read of its legs' rows (`rows`); its counts are the list's statements, in no
    * relation. */
  private def sequence(sent: List[SentStatements.Sent]): List[String] = sent.map(_.sql).flatMap { sql =>
    def pass: String = if(throughIndex(sql)) "index" else "exact"
    if(sql.startsWith("SET LOCAL hnsw.")) Some("set")
    else if(sql==PostgresArchiveIndex.hybridLocks) Some("lock")
    else if(sql=="DROP TABLE IF EXISTS pg_temp.ch_archive_search_page") Some("drop")
    else if(sql.startsWith(kept+corpus) && sql.contains(leg(0))) Some(s"kept $pass")
    else if(sql.startsWith("SELECT ann_rows_0") && sql.endsWith(" FROM ch_archive_search_page LIMIT 1")) Some("rows")
    else if(isGated(sql)) Some("gated count")
    else if(isCount(sql)) Some("count")
    else if(sql.startsWith(corpus) && sql.contains(leg(0))) Some(pass)
    else None
  }
  /** The sequence of a read whose leg the first pass left short: the five settings of the scan before the first
    * pass, the first pass, the count, and (`again`) the pass with the leg exact. */
  private def shortLeg(search: Boolean,again: Boolean): List[String] =
    List.fill(5)("set")++(if(search) List("drop","kept index","rows","count")++(if(again) List("drop","kept exact","rows") else Nil) else List("index","count")++(if(again) List("exact") else Nil))
  /** A page as a read sends it, with every leg exact (`exact`) or through the index: one statement of the list,
    * three of a search. */
  private def sentPage(search: Boolean,exact: Boolean): List[String] = {
    val pass=if(exact) "exact" else "index"
    if(search) List("drop",s"kept $pass","rows") else List(pass)
  }
  /** The sequence of a read under a required field whose set is within the exact bound (unit LC): the five settings
    * of the scan, the lock statement where the request's first term has a word query (`locked`), the count behind
    * the gate, and the page once, every leg exact. No pass through the index. */
  private def countedFirst(search: Boolean,locked: Boolean): List[String] =
    List.fill(5)("set")++(if(locked) List("lock") else Nil)++List("gated count")++sentPage(search,exact=true)
  /** The sequence of a read under a required field whose count went to the exact bound's limit and found the set
    * above the bound, where both passes through the index end after one batch that holds rows of sessions that
    * are not admitted alone (unit LC, with unit MF's completion): the settings, the count behind the gate, the
    * page through the index, the second pass's two settings and the page through the index again, the count once
    * more up to the completion's bound, and the page with the leg exact. */
  private def countedAndWalked(search: Boolean): List[String] =
    List.fill(5)("set")++List("gated count")++sentPage(search,exact=false)++List("set","set")++sentPage(search,exact=false)++List("count")++sentPage(search,exact=true)
  /** The sequence of a read under a required field whose count stopped at the limit above the gate, where the
    * first pass through the index ends after one batch that holds rows of sessions that are not admitted alone
    * (unit LC, the coordinator's ruling 3 of the unit): the settings and the count behind the gate, and then what
    * a read without a count before its walk sends ([[shortLeg]]): the page through the index, the count against
    * the exact bound, which finds the set within it, and the page with the leg exact. */
  private def gatedAndWalked(search: Boolean): List[String] =
    List.fill(5)("set")++List("gated count")++sentPage(search,exact=false)++List("count")++sentPage(search,exact=true)

  /** Connections on which the first execution of a statement that `armed` takes fails as the driver fails a
    * statement that PostgreSQL cancelled (SQLSTATE 57014), and is not sent. They keep, in order and over all of
    * them, every statement that is prepared (`prepared`) and every execution (`executed`), the failed one too. */
  private final class Cancelling(armed: String => Boolean) extends ponygirls.runtime.JdbcConnectionFactory {
    private val events=new java.util.concurrent.ConcurrentLinkedQueue[(String,String)]()
    private val cancelled=new java.util.concurrent.atomic.AtomicBoolean(false)
    private def forward(target: AnyRef,method: java.lang.reflect.Method,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
    private def proxy[A](of: Class[A])(invoke: (java.lang.reflect.Method,Array[AnyRef]) => AnyRef): A =
      java.lang.reflect.Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](of),(_,method,args) => invoke(method,if(args==null) Array.empty[AnyRef] else args)).asInstanceOf[A]
    def open(url: String,properties: java.util.Properties): Connection = {
      val connection=java.sql.DriverManager.getConnection(url,properties)
      proxy(classOf[Connection]) { (method,args) =>
        (method.getName,args.toList,forward(connection,method,args)) match {
          case ("prepareStatement",(sql: String)::_,statement: java.sql.PreparedStatement) =>
            events.add("prepared" -> sql)
            proxy(classOf[java.sql.PreparedStatement]) { (called,values) =>
              if(Set("execute","executeQuery","executeUpdate")(called.getName) && values.isEmpty) {
                events.add("executed" -> sql)
                if(armed(sql) && cancelled.compareAndSet(false,true)) throw new java.sql.SQLException("canceling statement due to statement timeout","57014")
              }
              forward(statement,called,values)
            }
          case (_,_,answer) => answer
        }
      }
    }
    /** What the connections kept since the last call. */
    def taken(): List[(String,String)] = Iterator.continually(events.poll()).takeWhile(_!=null).toList
  }

  // ---- The statements of before the unit ----

  /** A statement with its arguments. */
  private final case class Statement(sql: String,args: List[Sql.Param]) {
    /** The same statement for another reader: a statement's first three arguments are its reader, of the corpus. */
    def of(reader: String): Statement = { assertEquals(args.take(3),List[Sql.Param]("a","a","a")); copy(args=List.fill[Sql.Param](3)(reader)++args.drop(3)) }
  }
  private def statement(sent: SentStatements.Sent): Statement = Statement(sent.sql,bound(sent))
  /** History, not the product's text: the rows that the count and an exact leg read at 2ee7ebf2f, the unit's base,
    * verbatim (ArchiveIndex.scala: `published` at :495, the count at :519, the exact legs of the two forms at :577
    * and :583, with StoredVector.Text.referred and exact as they are): the corpus's sessions joined with the search
    * rows by an ordinary join. `restrictions` is the text of the expression's required fields, which the statements
    * write there. */
  private val piecesBefore="corpus c JOIN ch_search_chunks ch ON ch.session_id=c.id AND (c.indexing_allowed AND (c.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=c.lineage AND held_m.origin=ch.generation AND held_m.since<=c.lineage_version AND (held_m.until IS NULL OR held_m.until>c.lineage_version) AND held_m.kind='piece' AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1)))"
  private val profileBefore="EXISTS(SELECT compatible.embedding_space FROM ch_index_profiles compatible WHERE compatible.profile=ch.profile AND compatible.policy IN('ContextAwareProblemsV1') AND compatible.embedding_space=? OFFSET 0)"
  private def countBefore(form: StoredVector,dimensions: Int,restrictions: String): String = form match {
    case StoredVector.Piece => s"SELECT count(*) FROM (SELECT 1 FROM $piecesBefore WHERE vector_dims(ch.embedding)=$dimensions AND $profileBefore AND ($restrictions) LIMIT ?) visible"
    case _: StoredVector.Text => s"SELECT count(*) FROM (SELECT 1 FROM $piecesBefore WHERE $profileBefore AND ($restrictions) LIMIT ?) visible"
  }
  private def legBefore(form: StoredVector,dimensions: Int,term: Int,restrictions: String): String = form match {
    case StoredVector.Piece =>
      s"a$term AS MATERIALIZED(SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,ch.embedding <=> ?::vector AS distance FROM $piecesBefore WHERE vector_dims(ch.embedding)=$dimensions AND $profileBefore AND ($restrictions) ORDER BY distance,ch.session_id,ch.ordinal,ch.id LIMIT 1000)"
    case text: StoredVector.Text =>
      s"a$term AS MATERIALIZED(SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,ch.distance FROM (SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,v.embedding <=> ?::halfvec($dimensions) AS distance FROM $piecesBefore JOIN ${text.pieces} referred ON referred.chunk=ch.id JOIN ${text.vectors} v ON v.owner=referred.owner AND v.text_key=referred.text_key WHERE $profileBefore AND ($restrictions) OFFSET 0) ch ORDER BY ch.distance,ch.session_id,ch.ordinal,ch.id LIMIT 1000)"
  }
  /** In a page statement whose legs go through the index, the test of a row that the index returned, from its
    * beginning to the restrictions and from them to its lookup of the session: the unit left it as it was. */
  private val membership=" AND CASE WHEN ch.session_id IN (SELECT c.id FROM corpus c WHERE c.indexing_allowed AND ("
  private val keyed=")) THEN (SELECT true FROM ch_sources "
  /** The text of the expression's required fields, as a page statement whose legs go through the index has it. */
  private def restrictionsOf(indexed: String): String = {
    val start=indexed.indexOf(membership); val end=indexed.indexOf(keyed,start)
    assert(start>0 && end>start,s"the test of an index pass is a membership in the corpus and a lookup by key:\n$indexed")
    indexed.substring(start+membership.length,end)
  }
  /** The count as the base sent it for the same request: the product's statement, whose corpus and arguments the
    * unit left as they were, with the rows of before in the place of the rows that it counts. */
  private def countedBefore(count: Statement,form: StoredVector,dimensions: Int,restrictions: String): Statement = {
    val at=count.sql.indexOf(counted)
    assert(at>0,count.sql)
    val text=count.sql.substring(0,at+2)+countBefore(form,dimensions,restrictions)
    assertEquals(text.count(_=='?'),count.args.size,"every argument keeps its parameter")
    Statement(text,count.args)
  }
  /** The count as the base of unit NF sent it for the request of a count behind the gate (unit LC), up to `cap`:
    * the product's corpus, with the rows of before in the place of the rows that it counts, and no gate. After the
    * reader's three a count behind the gate binds, for the gate, the space, the arguments of the required fields
    * and the gate's pieces, and then, for the rows that it counts, the space and the fields' arguments again, and
    * its two limits: the count of before takes the reader's three, the arguments of the rows, and `cap`. */
  private def countedBeforeGate(count: Statement,form: StoredVector,dimensions: Int,restrictions: String,cap: Int): Statement = {
    val at=count.sql.indexOf(gate)
    assert(isGated(count.sql) && at>0,count.sql)
    val fields=(count.args.size-8)/2
    assertEquals(count.args.size,8+2*fields,"the reader's three, the gate's space, fields and pieces, the rows' space and fields, and two limits")
    val rows=count.args.slice(5+fields,6+2*fields)
    assertEquals(rows,count.args.slice(3,4+fields),"the gate reads the sessions that the count reads: the same space and the same arguments of the fields")
    val text=count.sql.substring(0,at)+" "+countBefore(form,dimensions,restrictions)
    val args=count.args.take(3)++rows++List[Sql.Param](cap)
    assertEquals(text.count(_=='?'),args.size,"every argument has its parameter")
    Statement(text,args)
  }
  /** What a page statement answers: the sessions of its rows in their order, and its total. */
  private def answered(c: Connection,page: Statement): (List[UUID],Long) = {
    val rows=Sql.rows(c,page.sql,page.args*)(r => (Option(r.getObject("id",classOf[UUID])),r.getLong("total")))
    (rows.flatMap(_._1),rows.head._2)
  }
  private val window=s" LIMIT ${SearchPolicy.candidatesPerLeg})"
  /** A page statement whose legs are exact as the base sent it for the same request: the product's statement with
    * the leg of each of its `terms` replaced by the leg of before; the restrictions, and with them the statement's
    * arguments, keep their place. */
  private def rankedBefore(page: Statement,terms: Int,form: StoredVector,dimensions: Int,restrictions: String): Statement = {
    val text=(0 until terms).foldLeft(page.sql) { (sql,term) =>
      val start=sql.indexOf(leg(term))+1; val end=sql.indexOf(window,start)
      assert(start>0 && end>start,s"the leg of term $term ends at its window:\n$sql")
      sql.substring(0,start)+legBefore(form,dimensions,term,restrictions)+sql.substring(end+window.length)
    }
    assertEquals(text.count(_=='?'),page.args.size,"every argument keeps its parameter")
    Statement(text,page.args)
  }
  private final case class LegRow(term: Int,id: UUID,session: UUID,revision: Int,generation: UUID,ordinal: Int,distance: Double)
  private val pageSelect=" SELECT counted.total,page.*,"
  /** The rows of the legs of a page statement's `terms`, as the statement's relations hold them, read by a select
    * of the legs in the place of the page's select; in the legs' order: the distance, the session, the place, the
    * id. */
  private def legRows(c: Connection,page: Statement,terms: Int): List[LegRow] = {
    val at=page.sql.indexOf(pageSelect)
    assert(at>0 && page.sql.indexOf(pageSelect,at+1)<0,s"one select of the page:\n${page.sql}")
    val relations=page.sql.substring(0,at)
    val read=(0 until terms).map(term => s"SELECT $term AS term,id,session_id,revision,generation,ordinal,distance FROM a$term").mkString(" UNION ALL ")
    Sql.rows(c,s"$relations $read",page.args.take(relations.count(_=='?'))*)(r => LegRow(r.getInt(1),r.getObject(2,classOf[UUID]),r.getObject(3,classOf[UUID]),r.getInt(4),r.getObject(5,classOf[UUID]),r.getInt(6),r.getDouble(7)))
      .sortBy(row => (row.term,row.distance,row.session.toString,row.ordinal,row.id.toString))
  }
  /** Every row of a page statement, each column as its text. */
  private def pageRows(c: Connection,page: Statement): List[List[String]] = Sql.rows(c,page.sql,page.args*)(r => (1 to r.getMetaData.getColumnCount).map(r.getString).toList)

  // ---- Plans ----

  private def str(node: Json,field: String): String = node.hcursor.get[String](field).getOrElse("")
  private def mean(node: Json,field: String): Double = node.hcursor.get[Double](field).getOrElse(0.0)
  private def inputs(node: Json): List[Json] = node.hcursor.downField("Plans").values.toList.flatten
  private def loops(node: Json): Long = math.round(mean(node,"Actual Loops"))
  /** The rows a node returned over its executions: a plan gives their mean. */
  private def returned(node: Json): Long = math.round(mean(node,"Actual Rows")*mean(node,"Actual Loops"))
  /** The rows a scan read and did not return, over its executions: those its filter removed and those a recheck
    * removed. A plan gives each as a whole number an execution. */
  private def removed(node: Json): Long = math.round((mean(node,"Rows Removed by Filter")+mean(node,"Rows Removed by Index Recheck"))*mean(node,"Actual Loops"))
  /** The executed plan of a statement as a read sent it, in a transaction of a list read
    * (PostgresArchiveIndex.execute): it begins under `memory` of `work_mem`, a role's, which is raised to the floor
    * of the lists' working memory, 16 MB, where the expression's mode reads lists (`lists`: every mode but
    * `mode:semantic`), as the product raises it before it plans; with the scan's settings; planned with its values,
    * or (`generic`) prepared and executed under `plan_cache_mode = force_generic_plan`, the plan that serves every
    * execution of a cached statement (PieceRetrievalTest's `plan`). `settings`: statements of the case's own that
    * the transaction executes before the statement is planned. */
  private def plan(s: PostgresStore,statement: SentStatements.Sent,lists: Boolean,generic: Boolean,memory: String,settings: List[String]=Nil): String = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    if(lists) ArchiveSearchPolicy.configureLexical(c)
    SemanticLeg.configure(c,SemanticLegBudget.production)
    settings.foreach(Sql.exec(c,_))
    val args=bound(statement)
    if(!generic) Sql.one(c,"EXPLAIN (ANALYZE,FORMAT JSON) "+statement.sql,args*)(_.getString(1)).get else {
      val parts=statement.sql.split("\\?",-1)
      assertEquals(parts.size-1,args.size,"one bound value a parameter")
      def constant(value: Sql.Param): String = value match { case text: String => "'"+text.replace("'","''")+"'"; case id: UUID => s"'$id'"; case other => other.toString }
      Sql.exec(c,"PREPARE narrow_filter_leg_case AS "+parts.head+parts.tail.zipWithIndex.map((part,index) => s"$$${index+1}$part").mkString)
      try {
        Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
        Sql.one(c,s"EXPLAIN (ANALYZE,FORMAT JSON) EXECUTE narrow_filter_leg_case(${args.map(constant).mkString(",")})")(_.getString(1)).get
      } finally Sql.exec(c,"DEALLOCATE narrow_filter_leg_case")
    }
  }
  /** The kinds of a plan: planned with its values or generic, in a transaction that begins under a role's working
    * memory of 64 MB or of 4 MB. A plan of `mode:semantic` is planned under that memory. A plan of the default
    * mode is planned under 64 MB or under 16 MB: the service raises 4 MB to its floor for a mode that reads lists
    * ([[ArchiveSearchPolicy.configureLexical]]) before it sends a statement, and [[plan]] does the same. */
  private val kinds=for(generic <- List(false,true); memory <- List(roomy,tight)) yield (generic,memory)
  /** What decides whether a session is admitted: no part of a statement that runs once a search row may read
    * these (NF.R4). */
  private val ofSession=Set("ch_sources","ch_revision_info","ch_generations","ch_lineage_tags","ch_generation_tags","ch_users","ch_members","ponygirls_indexing_preferences","ch_owner_targets","ch_jobs")
  /** The conditions by which a lookup names the row of the outer side that it is asked for, as a plan writes them:
    * a column of the table, with its alias or without, equal to a column of another row. Of a reference the
    * chunk's id; of a vector the owner and the text's key, both members of the vectors' key. An equality is the
    * same condition whichever of its sides is written first, and a plan writes the two sides as the statement
    * has them where it filters a scan of the table, and the index's column first where it reads an index: each
    * condition is read in either order of its sides ([[equated]]), the same two columns and nothing else. */
  private val byChunk=equated("chunk","id")
  private val byOwner=equated("owner","owner")
  private val byTextKey=equated("text_key","text_key")
  /** The equality of the table's column `own`, with its alias or without, and the column `outer` of another row,
    * as a plan writes it, in either order of the two sides. */
  private def equated(own: String,outer: String): scala.util.matching.Regex = raw"""\(((\w+\.)?$own = \w+\.$outer|\w+\.$outer = (\w+\.)?$own)\)""".r
  /** A scan of `table` in the plan of a leg, read as the lookup of a row: `scan`, its kind; `conditions`, what it
    * applies, wherever the plan states it (an index's condition, a recheck's, a filter; of a bitmap's heap scan
    * also the conditions of the index scans below it); `top`, the kind of the lookup's topmost node, and `asked`,
    * that node's loops: how often the outer side asked for a row. The topmost node is the scan itself, or, where
    * the plan keeps a lookup's answers by its key, the Memoize node between the scan and the join that asks. How
    * often a scan below such a node runs is PostgreSQL's own matter, and nothing is read of it. */
  private final case class Lookup(scan: String,top: String,conditions: String,asked: Long) {
    def described: String = s"$scan${if(top==scan) "" else s" below $top"}, conditions [$conditions], asked for $asked times"
  }
  private def lookups(nodes: List[Json],table: String): List[Lookup] = nodes.filter(node => str(node,"Relation Name")==table).map { scan =>
    val conditions=(List("Index Cond","Recheck Cond","Filter").map(str(scan,_))++inputs(scan).map(str(_,"Index Cond"))).filter(_.nonEmpty).mkString(" ")
    def above(node: Json): Option[Json] = nodes.find(parent => inputs(parent).contains(node))
    // From the scan up to the join that asks for it, the nodes with one input: a Memoize node among them is the
    // lookup's topmost node.
    val top=Iterator.iterate(above(scan))(_.flatMap(above)).takeWhile(_.isDefined).flatten.takeWhile(node => inputs(node).size==1).find(node => str(node,"Node Type")=="Memoize").getOrElse(scan)
    Lookup(str(scan,"Node Type"),str(top,"Node Type"),conditions,loops(top))
  }
  /** What a plan shows of the search rows it read for a leg: `nodes`, the nodes of the plan that are the leg's (of
    * a count every node outside the plan of `corpus`, of a page statement the plan of the leg's relation). */
  /** The condition of a scan of the sessions' index that asks for the rows of the session of a row `c` (a plan
    * numbers an alias that a statement has more than once). */
  private val ofCorpusRow="""\(session_id = c(_\d+)?\.id\)""".r
  private final case class Reached(kind: String,index: String,condition: String,loops: Long,returned: Long,removed: Long,sessions: List[(Long,Long)],ofSessions: List[String]) {
    /** The search rows are asked for by the session: a scan of the sessions' index whose condition is the equality
      * of the row's session with the id of the corpus's row (NF.R5). */
    def bySession: Boolean = Set("Index Scan","Bitmap Heap Scan")(kind) && index=="ch_search_session" && ofCorpusRow.matches(condition)
    def described: String = s"$kind of ch_search_chunks, index [$index], index condition [$condition], $loops loops, $returned rows returned and $removed removed; scans of corpus (loops, rows): ${sessions.mkString(" ")}; relations of a session: ${ofSessions.mkString(" ")}"
  }
  private def reached(nodes: List[Json],label: String,executed: => String): Reached = {
    val (kind,index,condition,scan)=nodes.filter(node => str(node,"Relation Name")=="ch_search_chunks") match {
      case List(scan) if str(scan,"Node Type")=="Bitmap Heap Scan" => val through=inputs(scan).head; ("Bitmap Heap Scan",str(through,"Index Name"),str(through,"Index Cond"),scan)
      case List(scan) => (str(scan,"Node Type"),str(scan,"Index Name"),str(scan,"Index Cond"),scan)
      case other => fail(s"$label: ${other.size} scans of the search rows\n$executed")
    }
    Reached(kind,index,condition,loops(scan),returned(scan),removed(scan),nodes.filter(node => str(node,"CTE Name")=="corpus").map(node => (loops(node),returned(node))),nodes.map(str(_,"Relation Name")).filter(ofSession).distinct)
  }
  /** The nodes of a count's plan outside the plan of `corpus` and, of a count behind the gate, outside the plan of
    * `gate` ([[gateNodes]] has those), and the nodes of a page statement's plan that stand in the plan of the first
    * term's leg. In either plan `corpus` is one sub-plan, executed once. */
  private def legNodes(executed: String,page: Boolean,label: String): List[Json] = {
    val placed=RankedSearches.placed(executed)
    assertEquals(placed.map(_._2).filter(node => str(node,"Subplan Name")=="CTE corpus").map(loops),List(1L),s"$label: corpus is one sub-plan, executed once\n$executed")
    placed.collect { case (relation,node) if (if(page) relation=="a0" else relation!="corpus" && relation!="gate") => node }
  }
  /** The nodes of the plan of a count behind the gate that stand in the plan of its relation `gate`, which is one
    * sub-plan, executed once; and how often the statement outside it reads the gate's one row. */
  private def gateNodes(executed: String,label: String): (List[Json],List[Long]) = {
    val placed=RankedSearches.placed(executed)
    assertEquals(placed.map(_._2).filter(node => str(node,"Subplan Name")=="CTE gate").map(loops),List(1L),s"$label: gate is one sub-plan, executed once\n$executed")
    (placed.collect { case ("gate",node) => node },placed.collect { case (relation,node) if relation!="gate" && str(node,"CTE Name")=="gate" => loops(node) })
  }
  /** The nodes from `from` down to `to`, both included; none where `to` is not below `from` (PieceRetrievalTest's
    * `path`). */
  private def path(from: Json,to: Json): List[Json] = if(from==to) List(from) else inputs(from).map(path(_,to)).find(_.nonEmpty).fold(List.empty[Json])(from :: _)

  // ---- A fixture a suite, a case a check ----

  /** `work`, with a failure of the store told by its class and its SQLSTATE: the store's failure names neither in
    * its message, and a log is to say what PostgreSQL refused or ended. */
  private def stated[A](what: String)(work: => A): A = try work catch {
    case refused: StorageFailure => throw new AssertionError(s"$what: the store failed, ${refused.failureClass}, SQLSTATE ${refused.state.getOrElse("none")}",refused)
  }
  /** The cases of one fixture: each runs on the fixture's store when the first of them is run, in the order given,
    * and is reported under its own name (PieceRetrievalTest's `cases`). `users`: the users that the fixture's store
    * has beside a, b and c. */
  private def cases[F](fixture: String,made: PostgresStore => F,users: List[String]=Nil)(checks: (String,(PostgresStore,F) => Unit)*): Unit = {
    lazy val outcomes: Try[Map[String,Try[Unit]]] = Try {
      var results=Map.empty[String,Try[Unit]]
      PostgresAdapter.database(ClaimOrderFixtures.withUsers(Fixtures.config(),users*),form) { s =>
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
  /** A request of `count` messages, each holding the fixture's words. */
  private def thread(title: String,project: String,count: Int): IngestRequest = snapshot(title,project,List.tabulate(count)(index => s"needle thread $title $index"))
  /** The claim of the job of `session`: the owner's waiting jobs are claimed in their order until it comes. */
  private def claim(s: PostgresStore,owner: String,session: UUID): Claim =
    Iterator.continually(s.postgres.claim(Set(s.config.profile),ClaimScope.Owner(owner),300)).take(4).takeWhile(_.isDefined).flatten.find(_.sessionId==session).getOrElse(fail(s"no job of $session to claim"))
  /** One piece a message, the piece of message `i` at `theta+step*i` from `east`. */
  private def pieces(session: UUID,request: IngestRequest,theta: Double,step: Double): List[IndexedChunk] =
    Fragments.split(request.messages).zipWithIndex.map((chunk,index) => IndexedChunk(chunk.copy(sessionId=session),at(theta+step*index,index*2.399)))
  /** Ingests `request` for `owner` and publishes it as a root. */
  private def publish(s: PostgresStore,owner: String,request: IngestRequest,theta: Double,step: Double): UUID = {
    val session=s.postgres.ingest(owner,request).sessionId
    assert(s.postgres.publish(claim(s,owner,session),pieces(session,request,theta,step)))
    session
  }
  private def count(s: PostgresStore,sql: String,args: Sql.Param*): Int = s.db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)
  private def published(s: PostgresStore,session: UUID): UUID = s.db.transaction(c => Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",session)(_.getObject(1,classOf[UUID])).get)
  private def searchRows(s: PostgresStore,generation: UUID): Int = count(s,"SELECT count(*) FROM ch_search_chunks WHERE generation=?",generation)
  /** The sessions of the states, and the generations whose rows are no reader's pieces. Reader `a`; owner `b` shares
    * a group with `a`; owner `c` does not. */
  private final case class States(plain: UUID,rare: UUID,again: UUID,replaced: UUID,grown: UUID,root: UUID,rewritten: UUID,origin: UUID,branched: UUID,tagged: UUID,waiting: UUID,lost: UUID,
    shared: UUID,sharedRare: UUID,unpublished: UUID,hidden: List[UUID],head: UUID,gone: UUID,staged: UUID)
  private val metadataTag="metatag"
  private val branch="feature"
  /** The pieces that a restriction to the project `rare` admits: of `rare`, of `sharedRare` and of `plain`, whose head
    * is of that project. */
  private val rarePieces=40
  private val lostPieces=6
  /** Every state in which a search row can be for a reader of the Archive (the specification's NF.R17), through the
    * archive's ports where a port makes the state (SemanticLegCorpusTest's second fixture, as PieceRetrievalTest has
    * it), by SQL where none does:
    *
    *  - pieces of a published generation; held pieces (`grown`: a root of 130 messages continued by an append, whose
    *    first pieces stay the root's rows inside a segment); superseded pieces that wait for their retirement
    *    (`origin`, of `rewritten`); a replaced generation that waits for its retirement (`replaced`, of `again`); a
    *    generation that is not published, of a published session (`staged`, of `rare`: three rows, the nearest of
    *    all); a first publication that stopped among its search rows (`unpublished`: a head without a published
    *    generation); a head that was never published (`head`); a tombstone with its rows left (`gone`);
    *  - `waiting`: a session of the project `rare` whose search rows are of a profile of no registered embedding
    *    space, nearer than every piece that the project's restriction admits; of the form `text` its rows keep
    *    their references in the configured space's table;
    *  - `lost`, alone in its project: of the form `text` one of its six pieces has lost its reference, and is
    *    counted and not ranked; of the form `piece` one of its six rows holds a vector of other dimensions, and is
    *    neither;
    *  - for the restrictions, which are of a session's head: two projects, and `plain`, published under `main`
    *    with a later head of `rare`; a branch (`branched`); a tag of the metadata (`tagged`) and the generated tag
    *    `wordtag` of the two sessions that the worker published; owner `b`'s sessions;
    *  - `hidden`: two sessions of owner `c`, each of a batch of the vector index's scan, the nearest to `east`
    *    after the rows above that are no pieces: the first pass of a reader who may not read them, cut after one
    *    batch, returns none of that reader's pieces. */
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
    assertEquals((searchRows(s,root)>=100,searchRows(s,root)+searchRows(s,published(s,grown)),searchRows(s,origin),searchRows(s,published(s,rewritten))),(true,200,130,200),"the held pieces, and the superseded ones, which wait for their retirement")
    val plainRequest=thread("plain","main",20)
    val plain=publish(s,"a",plainRequest,0.3,0.001)
    val rare=publish(s,"a",thread("rare","rare",10),1.0,0.001)
    val againRequest=thread("again","main",10)
    val again=publish(s,"a",againRequest,0.05,0.001)
    val replaced=published(s,again)
    val later=snapshot("again","main",List.tabulate(10)(index => s"needle thread again later $index")).copy(source=againRequest.source,expectedRevision=1)
    s.postgres.ingest("a",later)
    val taken=claim(s,"a",again)
    assert(s.postgres.publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,pieces(again,later,0.5,0.001)))))
    assertNotEquals(published(s,again),replaced)
    assertEquals(searchRows(s,replaced),10,"the replaced pieces wait for the retirement")
    val branched={ val base=thread("branched","main",5); publish(s,"a",base.copy(metadata=base.metadata.copy(gitBranch=Some(branch))),0.6,0.001) }
    val tagged={ val base=thread("tagged","main",5); publish(s,"a",base.copy(metadata=base.metadata.copy(tags=List(metadataTag))),0.65,0.001) }
    val waiting=publish(s,"a",thread("waiting","rare",5),0.26,0.001)
    val lost=publish(s,"a",thread("lost","lost",lostPieces),0.7,0.001)
    val shared=publish(s,"b",thread("shared","main",20),0.27,0.001)
    val sharedRare=publish(s,"b",thread("shared rare","rare",10),0.9,0.001)
    s.share("b","a")
    val unpublished=s.postgres.ingest("b",request(messages(600,"needle thread unpublished"),None,0)).sessionId
    s.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_stop() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF (SELECT ordinal FROM ch_chunks ch WHERE ch.id=NEW.id)>=500 THEN RAISE EXCEPTION 'stopped'; END IF; RETURN NEW; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_stop BEFORE INSERT ON ch_search_chunks FOR EACH ROW EXECUTE FUNCTION ch_test_stop()")
    }
    try assert(steady.once.unsafeRunSync()) finally s.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_stop() CASCADE"))
    assertEquals(s.db.transaction(c => Sql.one(c,"SELECT (SELECT published IS NULL FROM ch_sources WHERE id=?),(SELECT count(*) FROM ch_search_chunks WHERE session_id=?)",unpublished,unpublished)(r => (r.getBoolean(1),r.getInt(2)))),
      Some((true,500)),"the rows of a session without a published generation")
    val batch=PostgresCandidatePolicy.efSearch
    val hidden=List.tabulate(2)(n => publish(s,"c",thread(s"hidden $n","main",batch),0.002+0.125*n,0.125/batch))
    val gone=publish(s,"a",thread("gone","main",10),0.00005,0.00001)
    s.postgres.ingest("a",snapshot("plain later","rare",List("needle thread later")).copy(source=plainRequest.source,expectedRevision=1))
    val head=s.postgres.ingest("a",snapshot("head","main",List("needle thread head"))).sessionId
    val staged=UUID.randomUUID()
    val form=stored(s)
    s.db.transaction { c =>
      Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",gone)
      // A generation of `rare` that is not published, with its rows, as PieceArchive plants one.
      val chunk=Wire.encode(Chunk.codecJson,Chunk(new UUID(0,0),new UUID(0,0),"","",Nil,Nil,0.0)).noSpaces
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,retired) VALUES(?,?,1,?,'ContextAwareProblems',false)",staged,rare,s.config.profile)
      Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
        SELECT md5('narrow-filter-staged-'||o)::uuid,?,?::jsonb||jsonb_build_object('id',md5('narrow-filter-staged-'||o)::uuid,'sessionId',?::uuid,'text','needle thread staged '||o),''::tsvector,ARRAY[cos(0.00001*(o+1)),sin(0.00001*(o+1)),0]::vector,o FROM generate_series(0,2) o""",staged,chunk,rare.toString)
      Sql.exec(c,s"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,${form match { case StoredVector.Piece => "ch.embedding"; case _: StoredVector.Text => "NULL::vector" }},ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=?",staged)
      PostgresAdapter.settled(c,s.config)
      assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET profile='narrow-filter-other-space' WHERE session_id=?",waiting),5)
      val victim=Sql.one(c,"SELECT id FROM ch_search_chunks WHERE session_id=? ORDER BY ordinal LIMIT 1",lost)(_.getObject(1,classOf[UUID])).get
      form match {
        case text: StoredVector.Text => assertEquals(Sql.exec(c,s"DELETE FROM ${text.pieces} WHERE chunk=?",victim),1); s.breaking()
        case StoredVector.Piece => assertEquals(Sql.exec(c,"UPDATE ch_search_chunks SET embedding='[1,0,0,0]' WHERE id=?",victim),1)
      }
      Sql.exec(c,"ANALYZE")
    }
    assertEquals((searchRows(s,staged),count(s,"SELECT count(*) FROM ch_sources s WHERE (s.id=? AND s.published IS NULL) OR (s.id=? AND s.revision=2 AND (SELECT g.revision FROM ch_generations g WHERE g.id=s.published)=1)",head,plain)),(3,2))
    States(plain,rare,again,replaced,grown,root,rewritten,origin,branched,tagged,waiting,lost,shared,sharedRare,unpublished,hidden,head,gone,staged)
  }

  // ---- The archive of a size ----

  private val archive=new PieceArchive(form)
  private val each=300
  private val metaTag="nfmeta"
  private val madeTag="nfmade"
  /** The owner whose indexing is off, and the pieces of each of its sessions ([[planted]]). */
  private val unindexedOwner="d"
  private val unindexedRows=5
  private val madeTagged=4
  /** PieceRetrievalTest's archive ([[PieceArchive.plant]]: 31,800 pieces in 106 sessions of 300, and 20 rows that are
    * no reader's pieces), each published generation made the root of a lineage of its own, as a publication of this
    * release writes one (PassageStorage.stage, switchRoot: version 0, and a segment of each kind that holds all its
    * rows); with a tag in the metadata of the three sessions of `narrow` and a generated tag of the lineages of four
    * sessions of `rare`; analysed again.
    *
    * Its shape is the sample's of the unit's specification: a session's rows are a hundredth of the table, and
    * under `project:narrow` the reader's sessions that are not admitted hold 31 times the rows of those that are.
    * The lineages, and not the archive's size, are what made the statements of before the unit scan every search
    * row here: while the table of the segments is empty a plan prices the probe of a row's test (whether the row is
    * a piece of the published generation) at nothing, and those statements took the loop through the sessions'
    * index.
    *
    * Beside the archive, three sessions of owner `d`, who is in a group with reader `a` and in another with reader
    * `c`, and whose indexing is off: one of each project that a case restricts by (`main`, `rare` and `narrow`, the
    * last with both tags in its metadata), each published through the archive's ports with `unindexedRows` pieces
    * while the owner's indexing was on, farther from `east` than every piece of the archive. Turning indexing off
    * deletes nothing of what is stored: the sessions stay rows of the corpus of a reader of the group, with their
    * search rows, and no reader is admitted to them. They are the second of what is returned, in the order of the
    * projects above. */
  private def planted(s: PostgresStore): (archive.Archive,List[UUID]) = {
    val made=archive.plant(s)
    s.db.transaction { c =>
      val roots=Sql.exec(c,"UPDATE ch_generations g SET lineage=g.id,lineage_version=0 WHERE EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=g.id)")
      assertEquals(roots,made.hidden.size+made.admitted.size+1,"the published generations: the groups' and the tombstone's")
      assertEquals(Sql.exec(c,s"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,staged_by)
        SELECT g.id,g.id,k.kind,0,NULL,0,0,${GenerationRows.openMajor},${GenerationRows.openEnd},g.id FROM ch_generations g CROSS JOIN (VALUES ${GenerationRows.Kind.values.map(kind => s"('${kind.sql}')").mkString(",")}) k(kind) WHERE g.lineage=g.id"""),roots*GenerationRows.Kind.values.size)
      Sql.exec(c,"INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) SELECT g.id,NULL,NULL,NULL,(SELECT count(*) FROM ch_chunks ch WHERE ch.generation=g.id) FROM ch_generations g WHERE g.lineage=g.id")
      assertEquals(Sql.exec(c,"UPDATE ch_revision_info SET metadata=jsonb_set(metadata,'{tags}',to_jsonb(ARRAY[?::text])) WHERE session_id=ANY(?::uuid[])",metaTag,literal(made.narrow)),made.narrow.size)
      assertEquals(Sql.exec(c,s"INSERT INTO ch_lineage_tags(lineage,tag,pieces) SELECT s.published,?,$each FROM ch_sources s WHERE s.id=ANY(?::uuid[])",madeTag,literal(made.rare.take(madeTagged))),madeTagged)
      // A piece of the archive has no place in a message, and a search shows the place of a row's piece as the row's
      // evidence (ArchiveSearchWitnesses.read), so it could show no session of the archive. The pieces of `rare`,
      // the project under which this suite's searches find rows, get one, the same for each: the first character of
      // a message `m0`. No case reads more of it than that a search of the project is answered.
      val place=Wire.encode(Chunk.codecJson,Chunk(new UUID(0,0),new UUID(0,0),"","",Nil,List(Span("m0",0,1)),0.0)).hcursor.downField("spans").focus.get.noSpaces
      assertEquals(Sql.exec(c,"UPDATE ch_chunks ch SET value=jsonb_set(ch.value,'{spans}',?::jsonb) WHERE ch.generation IN (SELECT s.published FROM ch_sources s WHERE s.id=ANY(?::uuid[]))",place,literal(made.rare)),made.rare.size*each)
      Sql.exec(c,"ANALYZE")
    }
    val unindexed=List("main","rare","narrow").zipWithIndex.map { (project,n) =>
      val base=thread(s"unindexed $project",project,unindexedRows)
      publish(s,unindexedOwner,if(project=="narrow") base.copy(metadata=base.metadata.copy(tags=List(metaTag,madeTag))) else base,1.5+0.01*n,0.001)
    }
    s.share(unindexedOwner,"a"); s.share(unindexedOwner,"c")
    s.chooseIndexing(unindexedOwner,false)
    // As the archive's planting ends: no entry of the word index stays pending, and the statistics are of these rows.
    s.db.transaction { c =>
      Sql.one(c,"SELECT gin_clean_pending_list(?::regclass)",Database.wordIndex)(_.getLong(1))
      Sql.exec(c,"ANALYZE")
    }
    assertEquals(count(s,"SELECT count(*) FROM ch_search_chunks WHERE session_id=ANY(?::uuid[])",literal(unindexed)),unindexed.size*unindexedRows,"the stored search rows of the sessions of the owner whose indexing is off")
    (made,unindexed)
  }

  cases("the archive of a size",planted,List(unindexedOwner))(
    "NF.R4, NF.R5, NF.R7, NF.R8, NF.R10 (the specification's cases c4, c5, c6): the count of a term's visible set, and the term's exact leg where the read sends one, as a list request sends them, read the search rows through the sessions' index by the session's id, once for each admitted session, and those sessions' rows alone, so for no session of an owner whose indexing is off, of which the reader's corpus has one or more under every restriction; nothing of a session is read outside corpus by the count's rows and by the leg; a count above its cap ends at the cap, and no exact leg follows it; in the form text the leg reaches a passing row's reference and its vector each by one lookup that names the row and is asked for once a piece, whichever scan the planner takes for it, also in the plan that it makes where it may keep no lookup's answers and in the one where it is offered no nested loop, and the count reads neither; under a required field the count stands first and behind the gate (unit LC), which is made once and reads, of each admitted session, the published generation's row, the space of its profile and the recorded number, and no search row, while the count's limit is computed once and stands above the scan of the search rows; without a restriction, under a wide and a narrow project, a tag of the metadata and a generated tag, for a reader of few sessions and in the default mode; planned with values and generic, for a role's working memory of 64 MB and of 4 MB (in the default mode the service raises 4 MB to its floor of 16 MB before it plans)" -> { (s,sized) =>
      val (made,unindexed)=sized
      // The sessions of owner `d`, whose indexing is off ([[planted]]), are there for the loops that this case holds
      // of the count and of the exact leg: "it is executed for an admitted session and for no other"
      // (PostgresArchiveIndex.visibleRows, of the subquery that reads a session's search rows). A statement that
      // did not ask the owner's indexing of the corpus's row (`c.indexing_allowed`) would read the stored search rows
      // of every such session that the reader's corpus has, to pass none of them: no answer shows that, and the
      // number of loops does, one more for each such session. Three sessions and not one, because a session is of
      // one project and the requests restrict by three: so every request whose loops the case holds has such a
      // session in its reader's corpus under its restriction. The premise, by the product's list: each of the
      // case's readers has the three sessions as heads of its archive, and under each restriction of the case's
      // requests the one of them that is of that project or has that tag in its metadata.
      door(s,oneBatch) { d =>
        def heads(reader: String,restriction: String): Set[UUID] = Request(reader,s"$restriction user:$unindexedOwner".trim,east,false).send(d.index).rows.map(_.head.id).toSet
        val (ofMain,ofRare,ofNarrow)=(unindexed(0),unindexed(1),unindexed(2))
        assertEquals(List(heads("a",""),heads("c",""),heads("a","project:main"),heads("a","project:rare"),heads("a","project:narrow"),heads("a",s"tag:$metaTag"),heads("a",s"tag:$madeTag")),
          List(unindexed.toSet,unindexed.toSet,Set(ofMain),Set(ofRare),Set(ofNarrow),Set(ofNarrow),Set(ofNarrow)),"the sessions of the owner whose indexing is off, in the archive of each reader and under each restriction of the case")
      }
      val failures=List.newBuilder[String]
      var shown=Set.empty[String]
      /** Holds `holds`, or records what the plan showed; the first plan of each statement that fails a check is
        * recorded whole. */
      def check(holds: Boolean,statement: String,clue: => String,executed: => String): Unit = if(!holds) {
        failures+=clue+(if(shown(statement)) "" else s"\nthe plan:\n$executed")
        shown+=statement
      }
      // The reader's sessions that the corpus has beside the published ones: the head without a published generation.
      val unpublished=1L
      // The rows of an admitted session that are no pieces of it: of a staged and of a retired generation, in two
      // sessions of `main`, and of the head without a published generation.
      val others=3L*archive.extraRows
      // Each request with its budget, the admitted sessions, their pieces, and their rows that are no pieces. What a
      // read sends, and so which plans the case holds, follows the size of the visible set against the budget's
      // exact bound (SemanticLeg.complete, SemanticLeg.counted): the product's 125,000 pieces, and in two requests a
      // bound under which the set is above it. A request without a required field sends its first pass, which ends
      // after one batch here, then the count up to a bound, then the leg once more. A request under a required field
      // (unit LC) sends the count first, behind the gate, and then its page: with the leg exact where the set is
      // within the bound; through the index, and once more under the second pass's settings, where it is above.
      //
      //   request                                    sessions  pieces  the case holds the plan of
      //   no restriction (reader a)                        96  28,800  the count and the exact leg
      //   no restriction, an exact bound of 20,000         96  28,800  the count alone: it stops at its cap of 20,001,
      //                                                                and the read sends the leg through the index
      //                                                                again, no exact leg
      //   a wide project (main)                            60  18,000  the count behind the gate and the exact leg
      //   a wide project, an exact bound of 10,000         60  18,000  the count behind the gate alone: it stops at
      //                                                                its limit of 10,001, and the read sends the
      //                                                                leg through the index, no exact leg
      //   a rare project                                   30   9,000  the count behind the gate and the exact leg
      //   a narrow project                                  3     900  the count behind the gate and the exact leg
      //   a tag of the metadata                             3     900  the count behind the gate and the exact leg
      //   a generated tag                                   4   1,200  the count behind the gate and the exact leg
      //   a reader of few sessions (reader c)              10   3,000  the count and the exact leg
      //   the default mode (narrow)                         3     900  the count behind the gate and the exact leg
      //
      // In the first four the corpus admits one session more, the reader's head without a published generation, which
      // has rows and no piece. Under every request the corpus has, beside the admitted sessions, the sessions of
      // owner `d` that pass its restriction (three without a restriction, one under each restriction): they are in
      // no column of this table, and a loop for one of them is a loop more than the sessions' column allows. Each
      // published generation has the number of its pieces recorded (`planted`), and under every field here they
      // sum to less than the product's gate: the gate reads every admitted session, and the count is taken to
      // the limit of the exact bound.
      val requests=List[(String,SemanticLegBudget,Request,Long,Long,Long)](
        ("no restriction",oneBatch,Request("a","mode:semantic needle",east,false),made.admitted.size+unpublished,made.admitted.size.toLong*each,others),
        ("no restriction, an exact bound of 20,000",oneBatch.copy(exactScanChunks=20000),Request("a","mode:semantic needle",east,false),made.admitted.size+unpublished,made.admitted.size.toLong*each,others),
        ("a wide project",oneBatch,Request("a","mode:semantic project:main needle",east,false),made.main.size+unpublished,made.main.size.toLong*each,others),
        ("a wide project, an exact bound of 10,000",oneBatch.copy(exactScanChunks=10000),Request("a","mode:semantic project:main needle",east,false),made.main.size+unpublished,made.main.size.toLong*each,others),
        ("a rare project",oneBatch,Request("a","mode:semantic project:rare needle",east,false),made.rare.size.toLong,made.rare.size.toLong*each,0L),
        ("a narrow project",oneBatch,Request("a","mode:semantic project:narrow needle",east,false),made.narrow.size.toLong,made.narrow.size.toLong*each,0L),
        ("a tag of the metadata",oneBatch,Request("a",s"mode:semantic tag:$metaTag needle",east,false),made.narrow.size.toLong,made.narrow.size.toLong*each,0L),
        ("a generated tag",oneBatch,Request("a",s"mode:semantic tag:$madeTag needle",east,false),madeTagged.toLong,madeTagged.toLong*each,0L),
        // The reader's own pieces are the nearest to `east`: its first pass comes back short for a vector at the other end.
        ("a reader of few sessions",oneBatch,Request("c","mode:semantic needle",west,false),made.hidden.size.toLong,made.hidden.size.toLong*each,0L),
        ("the default mode",oneBatch,Request("a","project:narrow needle",east,false),made.narrow.size.toLong,made.narrow.size.toLong*each,0L))
      for((name,budget,request,sessions,pieces,failing) <- requests) {
        door(s,budget) { d =>
          val cap=SemanticLeg.visibleCap(budget).toLong
          val (_,sent)=d.executed(request.send(d.index))
          val (counts,pages)=sentBy(sent)
          // A set within the exact bound is ranked exactly; one above it is read through the index again.
          val whole=pieces<cap
          val filtered=request.parsed.candidateFilter!=ArchiveExpression.True
          if(filtered) assertEquals((counts.map(count => isGated(count.sql)),pages.map(page => throughIndex(page.sql))),(List(true),if(whole) List(false) else List(true,true)),
            s"$name: the count behind the gate, and the page once with the leg exact, or through the index and once more where the set is above the bound")
          else assertEquals((counts.map(count => isGated(count.sql)),pages.map(page => throughIndex(page.sql))),(List(false),List(true,!whole)),s"$name: the first pass, the count, and the leg once more")
          val lists=request.parsed.mode!=SearchMode.Semantic
          for((generic,memory) <- kinds) {
            val label=s"$name, ${if(generic) "generic" else "planned with its values"}, begun under $memory"
            // The count: its rows, of the count up to a bound and of the count behind the gate alike.
            val counting=plan(s,counts.head,lists,generic,memory)
            val outside=legNodes(counting,page=false,label)
            val count=reached(outside,label,counting)
            check(count.bySession && count.ofSessions.isEmpty,"the count",s"the count, $label: ${count.described}",counting)
            if(whole) check((count.loops,count.returned,count.removed<=failing,count.sessions)==(sessions,pieces,true,List((1L,sessions))),"the count",
              s"the count, $label: $sessions admitted sessions of $pieces pieces and $failing other rows: ${count.described}",counting)
            else check(count.loops<sessions && count.returned<=cap+each && count.sessions.map(_._1)==List(1L),"the count",s"the count, $label: it ends at its cap of $cap, before the last of $sessions admitted sessions: ${count.described}",counting)
            // The gate of a count that stands first (unit LC), as PieceRetrievalTest holds the gate of the retrieval's
            // count: made once; one scan of the admitted sessions, executed once, which returns them all (their
            // recorded pieces are within the gate); of each the published generation's row, and of each that has one
            // the space of its profile and the recorded number; no search row. Outside it the gate's one row is read
            // twice, each once, and the limit that it gives stands above the scan of the search rows, computed once.
            if(filtered) {
              val (ofGate,read)=gateNodes(counting,label)
              def reads(relation: String): List[Long] = ofGate.filter(node => str(node,"Relation Name")==relation).map(loops)
              val published=pieces/each
              val admitted=ofGate.filter(node => str(node,"CTE Name")=="corpus").map(node => (loops(node),returned(node)))
              check((admitted,reads("ch_generations"),reads("ch_index_profiles"),reads("ch_generation_lineage"),reads("ch_search_chunks"),read)==(List((1L,sessions)),List(sessions),List(published),List(published),Nil,List(1L,1L)),"the gate",
                s"the gate, $label: of $sessions admitted sessions, $published of them published: its scans of corpus (loops, rows) $admitted, its reads of ch_generations ${reads("ch_generations")}, of ch_index_profiles ${reads("ch_index_profiles")}, of ch_generation_lineage ${reads("ch_generation_lineage")}, of ch_search_chunks ${reads("ch_search_chunks")}; the reads of its row outside it $read",counting)
              val rows=outside.filter(node => str(node,"Relation Name")=="ch_search_chunks")
              val limits=outside.filter(node => str(node,"Node Type")=="Limit" && rows.exists(scan => path(node,scan).nonEmpty)).map(loops)
              check(limits==List(1L),"the gate",s"the gate, $label: one limit above the scan of the search rows, executed once: $limits",counting)
              check(ofGate.map(str(_,"Relation Name")).filter(ofSession).distinct==List("ch_generations"),"the gate",s"the gate, $label: of the relations of a session it reads the published generations alone: ${ofGate.map(str(_,"Relation Name")).filter(ofSession).distinct}",counting)
            }
            // The exact leg, in its page statement.
            if(whole) {
              val ranking=plan(s,pages.last,lists,generic,memory)
              val nodes=legNodes(ranking,page=true,label)
              val exact=reached(nodes,label,ranking)
              check(exact.bySession && exact.ofSessions.isEmpty,"the exact leg",s"the exact leg, $label: ${exact.described}",ranking)
              check((exact.loops,exact.returned,exact.removed<=failing,exact.sessions)==(sessions,pieces,true,List((1L,sessions))),"the exact leg",
                s"the exact leg, $label: $sessions admitted sessions of $pieces pieces and $failing other rows: ${exact.described}",ranking)
              stored(s) match {
                case text: StoredVector.Text =>
                  // The leg reaches a passing row's reference and its vector by two lookups (StoredVector.Text.keyed):
                  // in the plan each of the space's two tables is read by one scan that names the outer row, the
                  // reference's by the chunk's id, the vector's by the owner and the text's key, and each lookup
                  // is asked for once for each row that reaches it, which are the leg's pieces: in this archive
                  // every piece has its reference and its vector. That is the statement's shape. Which scan the
                  // planner takes for a lookup, an index's or the table's, and whether it keeps a lookup's
                  // answers by its key, are its choices by cost and no part of what is held: no index is named.
                  def keyed(of: List[Json]): (List[(Boolean,Boolean)],List[(Boolean,Boolean)],String) = {
                    val (references,vectors)=(lookups(of,text.pieces),lookups(of,text.vectors))
                    (references.map(one => (byChunk.findFirstIn(one.conditions).isDefined,one.asked==pieces)),
                      vectors.map(one => (byOwner.findFirstIn(one.conditions).isDefined && byTextKey.findFirstIn(one.conditions).isDefined,one.asked==pieces)),
                      s"the reference's: ${references.map(_.described).mkString("; ")}; the vector's: ${vectors.map(_.described).mkString("; ")}")
                  }
                  val once=List((true,true))
                  val (references,vectors,lookedUp)=keyed(nodes)
                  check((references,vectors)==(once,once),"the exact leg",
                    s"the exact leg, $label: a passing row's reference and its vector, each by one scan that names the outer row and is asked for once for each of the $pieces pieces: $lookedUp",ranking)
                  // The same two lookups in the plan that the planner makes of the statement where it is offered no
                  // nested loop (`enable_nestloop` off). The setting takes the planner's choice away, so that the
                  // verdict is of the statement's shape and not of the fixture's size: a lookup behind a fence
                  // that names the piece is a nested loop whatever is estimated, and two tables that are merely
                  // joined are then hashed or merged whole, by scans that name no outer row and run once (unit
                  // NF, ruling 7; StoredVector.Text.keyed). Nothing else is asked of that plan.
                  val unlooped=plan(s,pages.last,lists,generic,memory,List("SET LOCAL enable_nestloop = off"))
                  val fenced=RankedSearches.placed(unlooped).collect { case ("a0",node) => node }
                  val (fencedReferences,fencedVectors,fencedLookedUp)=keyed(fenced)
                  check((fencedReferences,fencedVectors)==(once,once),"the exact leg, no nested loop offered",
                    s"the exact leg, $label, planned where no nested loop is offered: a passing row's reference and its vector, each by one scan that names the outer row and is asked for once for each of the $pieces pieces: $fencedLookedUp",unlooped)
                  // The ordinary plan once more where the planner may keep no lookup's answers (`enable_memoize` off
                  // in the plan's own transaction). A lookup's topmost node has two forms, the scan itself and a
                  // Memoize node above it, and which of them a plan has is the planner's choice: with this
                  // archive's statistics it keeps the answers of both lookups, so that without this plan a run
                  // would read the one form alone. With the setting off the planner builds no such node: the case
                  // holds that premise, and then the same shape, read at the scans themselves. Nothing else is
                  // asked of that plan.
                  val unkept=plan(s,pages.last,lists,generic,memory,List("SET LOCAL enable_memoize = off"))
                  val bare=RankedSearches.placed(unkept).collect { case ("a0",node) => node }
                  val tops=(lookups(bare,text.pieces)++lookups(bare,text.vectors)).map(_.top)
                  check(!tops.contains("Memoize"),"the exact leg, no lookup's answers kept",
                    s"the exact leg, $label, planned where no lookup's answers may be kept: a Memoize node stands above a lookup's scan (the lookups' topmost nodes: ${tops.mkString(", ")})",unkept)
                  val (bareReferences,bareVectors,bareLookedUp)=keyed(bare)
                  check((bareReferences,bareVectors)==(once,once),"the exact leg, no lookup's answers kept",
                    s"the exact leg, $label, planned where no lookup's answers may be kept: a passing row's reference and its vector, each by one scan that names the outer row and runs once for each of the $pieces pieces: $bareLookedUp",unkept)
                  check(!counts.head.sql.contains(text.pieces) && !counts.head.sql.contains(text.vectors) && !RankedSearches.nodes(counting).exists(node => Set(text.pieces,text.vectors)(str(node,"Relation Name"))),"the count",
                    s"the count, $label: it names a table of the space's vectors",counting)
                case StoredVector.Piece => ()
              }
            }
          }
        }
      }
      // The cap: 1,001 of rare's 9,000 pieces, reached before the last admitted session in any order of visit.
      val capped=oneBatch.copy(exactScanChunks=SearchPolicy.candidatesPerLeg)
      door(s,capped) { d =>
        val (_,sent)=d.executed(Request("a","mode:semantic project:rare needle",east,false).send(d.index))
        val (counts,_)=sentBy(sent)
        assertEquals(counts.size,1)
        val least=SemanticLeg.visibleCap(capped).toLong
        assertEquals(s.db.transaction(c => Sql.one(c,counts.head.sql,bound(counts.head)*)(_.getLong(1))),Some(least),"the count of a set above its cap is the cap")
        val counting=plan(s,counts.head,lists=false,generic=false,roomy)
        val count=reached(legNodes(counting,page=false,"the capped count"),"the capped count",counting)
        check(count.bySession && count.loops<made.rare.size && count.returned<=least+each,"the count",s"the count under a cap of $least, of ${made.rare.size} admitted sessions of $each pieces: ${count.described}",counting)
      }
      // The plan of a count behind the gate as the server prints it, for the unit's record: under the wide project,
      // 60 published sessions of 300 pieces and the head without a published generation, planned with its values.
      door(s,oneBatch) { d =>
        val (_,sent)=d.executed(Request("a","mode:semantic project:main needle",east,false).send(d.index))
        val first=sentBy(sent)._1.head
        assert(isGated(first.sql),first.sql)
        val printed=IndexedRead.transaction(s.db) { c =>
          Sql.exec(c,s"SET LOCAL work_mem='$roomy'")
          SemanticLeg.configure(c,SemanticLegBudget.production)
          Sql.rows(c,"EXPLAIN (ANALYZE,COSTS OFF,TIMING OFF,BUFFERS OFF,SUMMARY OFF) "+first.sql,bound(first)*)(_.getString(1))
        }
        println(s"UNIT LC, the list's count behind the gate, form $form, under project:main, work_mem $roomy; its statement:\n${first.sql}\nits values: ${first.bound.map(value => s"${value.kind}:${value.value}").mkString(", ")}\nits plan:\n${printed.mkString("\n")}")
      }
      val found=failures.result()
      assert(found.isEmpty,found.mkString(s"${found.size} of the plans' checks do not hold:\n","\n",""))
    },
    "unit LC (the list counts first), the gate and the bound through the port: the count that a request under a required field sends before its legs is taken to the limit of the exact bound where the pieces that the publications of the admitted sessions recorded sum to at most the gate's pieces, and to the limit of the bound of before unit MF where they sum to more, a bound's limit being one piece above the larger of the bound and a window (SemanticLeg.visibleCap; every bound of this case is above a window, so one piece above the bound); the statement says which limit it applied and the read decides by the bound of that limit: a set that the count found within it is ranked exactly in one page statement, with no pass through the index; a count that went to the exact bound's limit and found more is walked, and completed where both walks come back short; one that stopped at the limit above the gate is walked and then counted against the exact bound, as a read without a count before its walk; at the exact bound's edge a set of the bound's pieces is ranked exactly and a set of one piece more is walked; a recorded number chooses the limit and never the route: where the numbers say less than the rows, the gate holds, the count goes to the exact bound's limit and finds the set above the bound, and the set is walked; the answer is the exact ranking's wherever both walks end after one batch; for the list and for a search in a column's order" -> { (s,sized) =>
      val (made,_)=sized
      // Both passes through the index end after one batch of the scan, which holds rows of sessions that are not
      // admitted alone (the group `hidden` and the rows that are no pieces stand nearest the query): a set above
      // its bound is walked twice, counted once more and ranked exactly in a third execution (unit MF).
      val starved=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1)
      // The project `rare`: 30 sessions of 300 pieces, each with the number that its publication recorded.
      val pieces=made.rare.size*each
      def recorded: Int = count(s,"SELECT coalesce(sum(l.pieces),0) FROM ch_sources s JOIN ch_generation_lineage l ON l.generation=s.published WHERE s.id=ANY(?::uuid[])",literal(made.rare))
      assertEquals(recorded,pieces,"the fixture: the pieces that the publications of rare recorded")
      // The bound of the limit that a count takes where the recorded pieces are above the gate.
      val gatedBound=5000
      for(search <- List(false,true)) {
        val route=if(search) "a search in a column's order" else "the list"
        val request=Request("a","mode:semantic project:rare needle",east,search)
        /** Under `budget`: the request's answer (the sessions of its rows in their order, and its total), what it
          * sent of its leg, the row of its first count, and the number of each count after it. */
        def under(budget: SemanticLegBudget): ((List[UUID],Long),List[String],(Long,Boolean),List[Long]) = door(s,budget) { d =>
          val (answer,sent)=d.executed(request.send(d.index))
          val counts=sentBy(sent)._1
          assert(counts.nonEmpty,s"$route: the request sent no count")
          ((answer.rows.map(_.head.id),answer.total),sequence(sent),gatedRow(s,counts.head),counts.tail.map(count => s.db.transaction(c => Sql.one(c,count.sql,bound(count)*)(_.getLong(1)).get)))
        }
        // The recorded pieces are the gate's pieces: the count goes past the product's exact bound, finds the set,
        // and the set is ranked exactly.
        val (expected,ranked,within,after)=under(starved.copy(gatePieces=pieces,gatedScanChunks=gatedBound))
        assertEquals((ranked,within,after),(countedFirst(search,locked=false),(pieces.toLong,true),Nil),s"$route: recorded pieces within the gate")
        assert(expected._1.nonEmpty && expected._1.forall(made.rare.contains) && expected._2>=expected._1.size,s"$route: the exact ranking's page is of sessions of rare: $expected")
        // One piece less in the gate: the count stops one piece above the bound of its limit, which says nothing of
        // the exact bound. The read goes on as without a count before its walk: the walk, which comes back short,
        // the count against the product's exact bound, which finds the set, and the page with the leg exact.
        assertEquals(under(starved.copy(gatePieces=pieces-1,gatedScanChunks=gatedBound)),(expected,gatedAndWalked(search),(gatedBound+1L,false),List(pieces.toLong)),s"$route: recorded pieces above the gate")
        // Above the gate and within the bound of that limit: ranked exactly, by that bound.
        assertEquals(under(starved.copy(gatePieces=pieces-1,gatedScanChunks=pieces)),(expected,countedFirst(search,locked=false),(pieces.toLong,false),Nil),s"$route: recorded pieces above the gate, the set within the bound of that limit")
        // The exact bound's edge, within the gate: a set of the bound's pieces, and a set of one piece more, whose
        // count stops at its limit.
        assertEquals(under(starved.copy(exactScanChunks=pieces,gatePieces=pieces,gatedScanChunks=gatedBound)),(expected,countedFirst(search,locked=false),(pieces.toLong,true),Nil),s"$route: an exact bound of the set's pieces")
        assertEquals(under(starved.copy(exactScanChunks=pieces-1,gatePieces=pieces,gatedScanChunks=gatedBound)),(expected,countedAndWalked(search),(pieces.toLong,true),List(pieces.toLong)),s"$route: an exact bound one piece below the set")
        // The gate and the exact bound one number, as the product has them, one piece below the set. With the
        // numbers as recorded they are above the gate: the count stops at the limit above the gate, and the read
        // goes on as without it: the walk, the count against the exact bound, which stops one piece above it, the
        // second pass, the count once more up to the completion's bound and the page with the leg exact. With one
        // session's number gone they say less than the rows and are within the gate: the count goes to the exact
        // bound's limit, finds the set above the bound, and the set is walked: the numbers chose the limit, the
        // count decided.
        val edge=starved.copy(exactScanChunks=pieces-1,gatePieces=pieces-1,gatedScanChunks=gatedBound)
        val walkedAsWithout=List.fill(5)("set")++List("gated count")++sentPage(search,exact=false)++List("count","set","set")++sentPage(search,exact=false)++List("count")++sentPage(search,exact=true)
        assertEquals(under(edge),(expected,walkedAsWithout,(gatedBound+1L,false),List(pieces.toLong,pieces.toLong)),s"$route: the numbers as recorded, above the gate")
        def said(number: Int): Unit = s.db.transaction { c => assertEquals(Sql.exec(c,"UPDATE ch_generation_lineage SET pieces=? WHERE generation=(SELECT published FROM ch_sources WHERE id=?)",number.toLong,made.rare.head),1); () }
        said(0)
        try {
          assertEquals(recorded,pieces-each,"the numbers say less than the rows")
          assertEquals(under(edge),(expected,countedAndWalked(search),(pieces.toLong,true),List(pieces.toLong)),s"$route: numbers that say less than the rows, within the gate")
        } finally said(each)
      }
    },
    "unit LC (the list counts first), after a count that stopped at the limit above the gate: the gate lets the count before the walk stop early and decides nothing of what follows a short walk, so the read goes on as a read does that sends no count before its walk: the page through the index, and where a leg comes back short the count against the exact bound and, the set being within it, the page once more with the leg exact; the answer is the exact ranking's, also where the completion's bound is below the set; of the list and of a search in a column's order" -> { (s,sized) =>
      val (made,_)=sized
      val pieces=made.rare.size*each
      // The first pass ends after one batch of the scan, which holds no admitted row. The project's 9,000 recorded
      // pieces are one above the gate, so the count stops at the limit above the gate, of 5,000 pieces; the exact
      // bound is the set's 9,000. The completion's bound is 5,000 too: a read that took the bound of the count's
      // limit for the exact bound would walk twice and then refuse, its set above the completion's bound.
      val starved=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=pieces)
      val gatedBound=5000
      for(search <- List(false,true)) {
        val route=if(search) "a search in a column's order" else "the list"
        val request=Request("a","mode:semantic project:rare needle",east,search)
        // The exact ranking's answer: the recorded pieces within the gate, the count finds the set within the bound.
        val expected=door(s,starved.copy(gatePieces=pieces)) { d =>
          val (page,sent)=d.executed(request.send(d.index))
          assertEquals(sequence(sent),countedFirst(search,locked=false),s"$route: the exact ranking")
          (page.rows.map(_.head.id),page.total)
        }
        assert(expected._1.nonEmpty && expected._1.forall(made.rare.contains),s"$route: the exact ranking's page is of sessions of rare: $expected")
        door(s,starved.copy(gatePieces=pieces-1,gatedScanChunks=gatedBound,completedScanChunks=gatedBound)) { d =>
          val (page,sent)=d.executed(request.send(d.index))
          assertEquals(((page.rows.map(_.head.id),page.total),sequence(sent)),
            (expected,gatedAndWalked(search)),route)
          // The count behind the gate stopped one piece above its limit's bound; the count that follows the short
          // walk goes to the exact bound's limit and finds the set.
          val counts=sentBy(sent)._1
          assertEquals((gatedRow(s,counts.head),counts.tail.map(count => s.db.transaction(c => Sql.one(c,count.sql,bound(count)*)(_.getLong(1)).get))),((gatedBound+1L,false),List(pieces.toLong)),route)
        }
      }
    },
    "unit LC (the list counts first), who may be found above the bound through the product's scan: a request under a required field whose set the count found above the bound of its limit sends its page through the index, and the walk fills its window: the page is of the sessions that the field admits, each row one of the project's sessions and none twice, with as many rows as the total or as a page holds, and the total is of at least as many sessions as a window's pieces need of the archive's sessions and of no more than the project has; no nearest neighbour is named; of the list and of a search in a column's order; where the count went to the exact bound's limit and where it stopped at the limit above the gate" -> { (s,sized) =>
      val (made,_)=sized
      val pieces=made.rare.size*each
      // A window's pieces lie in at least this many of the archive's sessions, which hold `each` pieces.
      val fewest=(SearchPolicy.candidatesPerLeg+each-1)/each
      val budgets=List(
        // The recorded pieces are within the gate, and the count stops one piece above an exact bound of one piece
        // less than the set.
        "an exact bound one piece below the set" -> SemanticLegBudget.production.copy(exactScanChunks=pieces-1,gatePieces=pieces),
        // The recorded pieces are above the gate, and the count stops one piece above the bound of that limit.
        "a count that stopped at the limit above the gate" -> SemanticLegBudget.production.copy(gatePieces=pieces-1,gatedScanChunks=5000))
      // Every route is asked under every budget, and what does not hold of any is reported together: a fault of
      // the walk is seen on the list and on a search each by its own checks, not on the first of them alone.
      val failures=List.newBuilder[String]
      for((name,budget) <- budgets; search <- List(false,true)) door(s,budget) { d =>
        val route=s"${if(search) "a search in a column's order" else "the list"}, $name"
        def held(condition: Boolean,what: => String): Unit = if(!condition) failures+=s"$route: $what"
        val request=Request("a","mode:semantic project:rare needle",east,search)
        val (found,sent)=d.executed(request.send(d.index))
        // The count, the page through the index, and nothing after it: the product's scan passes the pieces of the
        // other projects, which stand nearer, and fills the window.
        held(sequence(sent)==List.fill(5)("set")++List("gated count")++sentPage(search,exact=false),s"it sent ${sequence(sent)}")
        val sessions=found.rows.map(_.head.id)
        held(sessions.forall(made.rare.contains) && sessions.distinct.size==sessions.size,s"each row a session of the project, none twice: $sessions")
        val page=if(search) ArchiveSearchPolicy.maximumPageSize else listed(request.expression).limit
        held(sessions.size.toLong==math.min(found.total,page.toLong),s"${sessions.size} rows of a total of ${found.total}")
        held(found.total>=fewest && found.total<=made.rare.size,s"a total of ${found.total} sessions, of a window of ${SearchPolicy.candidatesPerLeg} pieces in sessions of $each")
      }
      val broken=failures.result()
      assert(broken.isEmpty,broken.mkString(s"${broken.size} of the walk's checks do not hold:\n","\n",""))
    }
  )

  cases("the states",states)(
    "NF.R1, NF.R6, NF.R12, NF.R15, NF.R17 (the specification's case c2): the count of a term's visible set and a page statement whose legs are exact give what the statements of before the unit give, executed beside them in one transaction: the count's number, each leg's rows with their distances, and the page's rows; of the list's statement and of a search's; with one term, with two and with a negated one; without a restriction, under project:, tag:, user:, branch:, a negated field, two fields, a field that admits nothing and one that admits the session whose piece is counted and not ranked; for three readers; with an owner's indexing off, with an owner disabled and with the reader disabled" -> { (s,f) =>
      val form=stored(s); val dimensions=SearchPolicy.dimensions(s.config)
      val any="mode:semantic needle"; val ofRare="mode:semantic project:rare needle"; val ofLost="mode:semantic project:lost needle"; val ofOwner="user:b mode:semantic needle"; val negated="project:rare NOT absent"
      val expressions=List(any,"needle","needle AND thread","needle OR thread",ofRare,"project:main needle","tag:wordtag needle",s"mode:semantic tag:$metadataTag needle",ofOwner,s"branch:$branch needle","NOT project:main needle",
        "project:main user:a needle AND thread","mode:semantic project:rare needle AND thread","project:absent needle",ofLost,negated)
      // Of each expression: the count as a list request of reader a sent it; the list's page statement with every
      // leg exact, built for two vectors; a search's, as the search sent it where its legs came back short.
      final case class Texts(expression: String,parsed: ParsedArchiveExpression,restrictions: String,count: Statement,listed: Statement,searched: Option[Statement])
      val texts=door(s,oneBatch) { d =>
        expressions.map { expression =>
          val parsed=ArchiveExpression.parse(expression)
          val (_,sent)=d.executed(Try(Request("a",expression,east,false).send(d.index)))
          val (counts,pages)=sentBy(sent)
          // Without a required field a list request sends its first pass and then the count; under one (unit LC)
          // the count behind the gate, and then its page with every leg exact.
          val filtered=parsed.candidateFilter!=ArchiveExpression.True
          assertEquals((counts.map(count => isGated(count.sql)),pages.headOption.map(page => throughIndex(page.sql))),(List(filtered),Some(!filtered)),
            s"$expression: a list request sends its first pass and the count, or under a required field the count behind the gate and its page with the legs exact")
          val vectors=parsed.textOperands.zipWithIndex.map((text,index) => ArchiveVector(text,if(index==0) east else second))
          val page=s.archiveIndex.statement("a",listed(expression),parsed,vectors,None,Some(form),parsed.terms.indices.map(_ -> LegPass.Exact).toMap)
          // The text of the required fields, from the page statement whose legs go through the index, which a
          // request under a required field does not send.
          val indexed=s.archiveIndex.statement("a",listed(expression),parsed,vectors,None,Some(form))
          val (_,searching)=d.executed(Try(Request("a",expression,east,true).send(d.index)))
          // A search's page with its legs exact: the last page statement that it sent, the only one under a
          // required field.
          Texts(expression,parsed,restrictionsOf(indexed.text),statement(counts.head),Statement(page.text,page.args),sentBy(searching)._2.lastOption.filterNot(page => throughIndex(page.sql)).map(statement))
        }
      }
      /** For `reader`, each expression's count and the rows of its legs, by the statements of before, after the
        * product's statements were found to give the same, and the pages equal. */
      def compared(reader: String,state: String): Map[String,(Long,List[LegRow])] = texts.map { t =>
        val label=s"$state, reader $reader: ${t.expression}"
        val terms=t.parsed.terms.size
        IndexedRead.transaction(s.db) { c =>
          if(t.parsed.mode!=SearchMode.Semantic) ArchiveSearchPolicy.configureLexical(c)
          SemanticLeg.configure(c,SemanticLegBudget.production)
          def number(count: Statement): Long = Sql.one(c,count.sql,count.args*)(_.getLong(1)).get
          val count=t.count.of(reader)
          // A count behind the gate says which of its two limits, its last two values, it applied: the count of
          // before is taken up to that one.
          val visible=if(isGated(count.sql)) {
            val (now,few)=Sql.one(c,count.sql,count.args*)(r => (r.getLong(1),r.getBoolean(2))).get
            val limit=(if(few) count.args.init.last else count.args.last) match { case value: Int => value; case other => fail(s"$label: a limit of the count that is no integer: $other") }
            val before=number(countedBeforeGate(count,form,dimensions,t.restrictions,limit))
            assertEquals(now,before,s"$label: the count behind the gate")
            before
          } else {
            val before=number(countedBefore(count,form,dimensions,t.restrictions))
            assertEquals(number(count),before,s"$label: the count")
            before
          }
          val page=t.listed.of(reader); val before=rankedBefore(page,terms,form,dimensions,t.restrictions)
          val legs=legRows(c,before,terms)
          assertEquals(legRows(c,page,terms),legs,s"$label: the legs of the list's page")
          assertEquals(pageRows(c,page),pageRows(c,before),s"$label: the list's page")
          t.searched.foreach { sent =>
            val search=sent.of(reader); val searchBefore=rankedBefore(search,terms,form,dimensions,t.restrictions)
            assertEquals(legRows(c,search,terms),legRows(c,searchBefore,terms),s"$label: the legs of a search's page")
            assertEquals(pageRows(c,search),pageRows(c,searchBefore),s"$label: a search's page")
          }
          t.expression -> (visible,legs)
        }
      }.toMap
      def sessions(found: Map[String,(Long,List[LegRow])],expression: String): Set[UUID] = found(expression)._2.map(_.session).toSet
      def held(found: Map[String,(Long,List[LegRow])],expression: String): (Long,Set[UUID]) = (found(expression)._1,sessions(found,expression))

      // Every owner enabled and indexed. What the comparison compared, by the statements of before.
      val on=List("a","b","c").map(reader => reader -> compared(reader,"every owner enabled and indexed")).toMap
      val own=Set(f.plain,f.rare,f.again,f.grown,f.rewritten,f.branched,f.tagged,f.lost)
      // A search's page statement was compared for every expression: under a field that admits nothing the search
      // sends its page too, with the leg exact over no piece, where before unit LC it sent its first pass alone.
      assertEquals(texts.filter(_.searched.isEmpty).map(_.expression),Nil)
      // The pieces of the published generations, the held ones among them, and no other row; the nearer rows of
      // another space's profile take no place.
      assertEquals(sessions(on("a"),any),own++Set(f.shared,f.sharedRare))
      val generations=on("a")(any)._2.map(_.generation).toSet
      assert(generations.contains(f.root) && List(f.replaced,f.origin,f.staged).forall(!generations(_)),"held, replaced, superseded and unpublished rows")
      assertEquals(held(on("a"),ofRare),(rarePieces.toLong,Set(f.rare,f.sharedRare,f.plain)))
      assertEquals(held(on("a"),negated),(rarePieces.toLong,Set(f.rare,f.sharedRare,f.plain)))
      // Counted and not ranked in the form text; neither in the form piece.
      assertEquals((on("a")(ofLost)._1,on("a")(ofLost)._2.size,sessions(on("a"),ofLost)),(form match { case _: StoredVector.Text => lostPieces.toLong; case StoredVector.Piece => lostPieces-1L },lostPieces-1,Set(f.lost)))
      assertEquals((sessions(on("a"),"project:main needle"),sessions(on("a"),"tag:wordtag needle"),sessions(on("a"),s"mode:semantic tag:$metadataTag needle"),sessions(on("a"),s"branch:$branch needle")),
        (Set(f.again,f.branched,f.tagged,f.shared),Set(f.grown,f.rewritten),Set(f.tagged),Set(f.branched)))
      assertEquals((sessions(on("a"),ofOwner),sessions(on("a"),"NOT project:main needle"),sessions(on("a"),"project:main user:a needle AND thread")),
        (Set(f.shared,f.sharedRare),Set(f.plain,f.rare,f.grown,f.rewritten,f.lost,f.sharedRare),Set(f.again,f.branched,f.tagged)))
      assertEquals(held(on("a"),"project:absent needle"),(0L,Set.empty[UUID]))
      // Two legs of two vectors hold the same sessions at other distances.
      val two=on("a")("mode:semantic project:rare needle AND thread")._2
      assertEquals((two.filter(_.term==0),two.filter(_.term==1).map(_.id).toSet),(on("a")(ofRare)._2,on("a")(ofRare)._2.map(_.id).toSet))
      assertNotEquals(two.filter(_.term==1).map(_.distance),two.filter(_.term==0).map(_.distance))
      // The group's other member reads the same sessions; the owner outside it its own alone, of which the nearer
      // session fills the window.
      assertEquals((sessions(on("b"),any),held(on("b"),ofRare)),(sessions(on("a"),any),held(on("a"),ofRare)))
      assertEquals((on("c")(any)._1,on("c")(any)._2.size,sessions(on("c"),any),held(on("c"),ofRare)),(2L*PostgresCandidatePolicy.efSearch,SearchPolicy.candidatesPerLeg,Set(f.hidden.head),(0L,Set.empty[UUID])))

      // Owner b's indexing off: its sessions stay in the corpus of every reader of the group, and no row of them passes.
      s.chooseIndexing("b",false)
      try {
        val off=List("a","b","c").map(reader => reader -> compared(reader,"owner b's indexing off")).toMap
        assertEquals((sessions(off("a"),any),sessions(off("b"),any),held(off("a"),ofRare),held(off("a"),ofOwner)),(own,own,(rarePieces-10L,Set(f.rare,f.plain)),(0L,Set.empty[UUID])))
      } finally s.chooseIndexing("b",true)
      // An owner disabled: its sessions are in no reader's corpus, and as a reader it has none.
      s.disable("b")
      try {
        val disabled=List("a","b").map(reader => reader -> compared(reader,"owner b disabled")).toMap
        assertEquals((sessions(disabled("a"),any),held(disabled("b"),any)),(own,(0L,Set.empty[UUID])))
      } finally s.enable("b")
      s.disable("a")
      try {
        val disabled=List("a","b").map(reader => reader -> compared(reader,"reader a disabled")).toMap
        assertEquals((held(disabled("a"),any),sessions(disabled("b"),any)),((0L,Set.empty[UUID]),Set(f.shared,f.sharedRare)))
      } finally s.enable("a")
      assertEquals(sessions(compared("a","every owner enabled and indexed again"),any),own++Set(f.shared,f.sharedRare))
    },
    "NF.R2, NF.R6, NF.R11, NF.R12 (the specification's cases c10 and c11, lines p10 to p12), on the route of unit LC: through the port a term's leg under a required field is counted first, behind the gate, and then ranked exactly in its page, which is sent once, behind five settings of the scan, the lock statement where the request's first term has a word query, and with nothing else of a leg, a search its page as its three statements and the count in no relation; a set of at most the exact bound is answered by its exact ranking, rows of another space's profile that lie nearer take no place and are not counted, and a restriction that admits nothing sends the count and the page with the leg exact over no piece; in the form text a piece that is counted and not ranked refuses the read, in the form piece a row of other dimensions is neither and the read answers; the leg of a negated term is ranked alike, and decides the rows; for the list and for a search, in the order of a column and by relevance" -> { (s,f) =>
      val form=stored(s)
      val rare=Set(f.rare,f.sharedRare,f.plain)
      door(s,SemanticLegBudget(1,50,10000,64,5000,SemanticLegBudget.gatePieces,50,50)) { d =>
        /** What a request answered (the sessions of its rows and its total; or its refusal), what it sent of its
          * legs, and the number that its count gives. */
        def asked(request: Request): (Either[(String,String),(Set[UUID],Long)],List[String],Long) = {
          val (answer,sent)=d.executed(Try(request.send(d.index)).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other })
          val (counts,_)=sentBy(sent)
          assertEquals(counts.size,1,request.expression)
          (answer.map(page => (page.rows.map(_.head.id).toSet,page.total)),sequence(sent),s.db.transaction(c => Sql.one(c,counts.head.sql,bound(counts.head)*)(_.getLong(1)).get))
        }
        for(search <- List(false,true)) {
          val route=if(search) "a search in a column's order" else "the list"
          // By meaning, and in the default mode for a word that no piece and no head holds: the leg alone selects.
          // `waiting`, of the project and nearer than every piece of it, has rows of another space's profile alone.
          // In the default mode the term has a word query, and the read sends the lock statement before its count.
          for((expression,locked) <- List("mode:semantic project:rare needle" -> false,"project:rare absent" -> true))
            assertEquals(asked(Request("a",expression,east,search)),(Right((rare,3L)),countedFirst(search,locked),rarePieces.toLong),s"$route: $expression")
          assertEquals(asked(Request("a","mode:semantic project:absent needle",east,search)),(Right((Set.empty[UUID],0L)),countedFirst(search,locked=false),0L),route)
          // The session whose piece lost its reference (the form text), or holds a vector of other dimensions (piece).
          val lost=asked(Request("a","mode:semantic project:lost needle",east,search))
          form match {
            // Counted and not ranked: the one exact execution returns one piece less than was counted, and no
            // scan of the index was sent. The refusal has that route's own detail.
            case _: StoredVector.Text => assertEquals(lost,(Left(("unavailable",SemanticLeg.unrankedDetail)),countedFirst(search,locked=false),lostPieces.toLong),route)
            case StoredVector.Piece => assertEquals(lost,(Right((Set(f.lost),1L)),countedFirst(search,locked=false),lostPieces-1L),route)
          }
          // A negated term: its window holds every piece of the project's three sessions, which it then leaves out.
          assertEquals(asked(Request("a","project:rare NOT absent",east,search)),(Right((Set(f.waiting),1L)),countedFirst(search,locked=true),rarePieces.toLong),route)
        }
        // The same by relevance, the request that Search sends: one with a negated term alone is not answered by clauses.
        val negated=Request("a","project:rare NOT absent",east,true)
        val (found,sent)=d.executed(negated.searched(d.index,true))
        assertEquals((found.page.rows.map(_.head.id),found.page.total,sequence(sent)),(List(f.waiting),1L,countedFirst(search=true,locked=true)))
        // A search's evidence of a row that the exact leg selected: the session's two nearest pieces, in that order.
        val shown=Request("a","mode:semantic project:rare needle",east,true).searched(d.index,false)
        assertEquals(shown.evidence.map(evidence => evidence.sessionId -> evidence.matches.map(place => (place.kind,place.span.messageId))).toMap,rare.map(_ -> List((ArchiveMatchKind.Semantic,"m0"),(ArchiveMatchKind.Semantic,"m1"))).toMap)
      }
    },
    "unit MF (the medium filter), C1, on the route of unit LC: through the port a term's leg that is still short after its second pass is counted once more and then ranked exactly, where the request was refused: the count behind the gate, which stands first under a required field, the first pass, the page once more under the second pass's two settings, the count once more and the page with the leg exact, a search each pass as its three statements; the answer is the one of the same request whose first count already sends the exact leg; for the list and for a search in a column's order" -> { (s,f) =>
      val rare=Set(f.rare,f.sharedRare,f.plain)
      // Both passes end after one batch of the scan, which holds rows of sessions that are not admitted alone, and the
      // exact bound is one below the project's pieces; `within` has an exact bound of the project's pieces.
      val starved=SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=rarePieces-1)
      val within=SemanticLegBudget.production.copy(firstScanTuples=1,exactScanChunks=rarePieces)
      for(search <- List(false,true)) {
        val route=if(search) "a search in a column's order" else "the list"
        val request=Request("a","mode:semantic project:rare needle",east,search)
        val expected=door(s,within)(d => request.send(d.index))
        assertEquals((expected.rows.map(_.head.id).toSet,expected.total),(rare,3L),route)
        door(s,starved) { d =>
          val (answer,sent)=d.executed(Try(request.send(d.index)).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other })
          val counts=sentBy(sent)._1.map(count => s.db.transaction(c => Sql.one(c,count.sql,bound(count)*)(_.getLong(1)).get))
          assertEquals((answer,sequence(sent),counts),(Right(expected),countedAndWalked(search),List.fill(2)(rarePieces.toLong)),route)
        }
      }
    },
    "NF.R13 (the specification's case c14, lines 4 and 5): a count, and an exact pass, that is cancelled fails the read once: the statement is executed once, nothing of the read is prepared or executed after it, and the list fails with the store's failure of a deadline, SQLSTATE 57014, a search with its own deadline" -> { (s,f) =>
      // The request is under a required field: its count is the one behind the gate, and stands first (unit LC).
      val aCount=(sql: String) => isGated(sql)
      val isExact=(sql: String) => sql.stripPrefix(kept).startsWith(corpus) && sql.contains(leg(0)) && !throughIndex(sql)
      for(search <- List(false,true); (name,armed) <- List("the count" -> aCount,"the exact pass" -> isExact)) {
        val label=s"${if(search) "a search in a column's order" else "the list"}, $name"
        val connections=new Cancelling(armed)
        val db=Database.withFactory(s.config,IndexProfileCatalog.current(s.config),connections)
        try {
          val index=new PostgresArchiveIndex(db,new PostgresArchive(db,s.config),s.config,SemanticLegBudget(1,50,10000,64,5000,SemanticLegBudget.gatePieces,50,50))
          val request=Request("a","mode:semantic project:rare needle",east,search)
          connections.taken()
          val failed=Try(request.send(index)).failed.getOrElse(fail(s"$label: the read answered"))
          val events=connections.taken()
          failed match {
            case refused: DomainError if search => assertEquals(refused.code,"deadline",label)
            case failure: StorageFailure if !search => assertEquals((failure.failureClass,failure.state),(StorageFailureClass.DeadlineExceeded,Some("57014")),label)
            case other => fail(s"$label: the read failed otherwise: $other")
          }
          assertEquals(events.count((kind,sql) => kind=="executed" && armed(sql)),1,s"$label: executed once")
          assertEquals(events.lastOption.map((kind,sql) => (kind,armed(sql))),Some(("executed",true)),s"$label: nothing is prepared or executed after the cancelled statement: ${events.map((kind,sql) => s"$kind ${sql.take(60)}").mkString("; ")}")
          // What preceded it is the read as it goes where nothing is cancelled: before an exact pass the count, and
          // no pass through the index.
          assertEquals(events.collect { case ("executed",sql) if sql.stripPrefix(kept).startsWith(corpus) => if(aCount(sql)) "count" else if(throughIndex(sql)) "index" else "exact" },if(armed eq aCount) List("count") else List("count","exact"),label)
        } finally db.close()
      }
    },
    "unit LC (the list counts first), the route through the port: a request with a text that is not lexical under a required field sends, behind the five settings of the scan, the count behind the gate and then its page once, every leg ranked exactly, where its first pass through the index would end after one batch, and no statement of it orders through a vector index: with one term, with two, with a negated one, and in the default mode; a request whose first term has a word query sends the lock statement before its count, and one whose first term has none does not; a search each page as its three statements; a field under OR is no required field, and its request keeps the walk first, counts after it and ranks exactly then" -> { (s,f) =>
      val form=stored(s)
      val rare=Set(f.rare,f.sharedRare,f.plain)
      door(s,oneBatch) { d =>
        for(search <- List(false,true)) {
          val route=if(search) "a search in a column's order" else "the list"
          // Each request with whether its first term has a word query, and the sessions that it selects: the
          // project's three, whose forty pieces every window holds; under the negated term the project's one other
          // session, whose rows are of another space's profile and in no window.
          for((expression,locked,sessions) <- List(("mode:semantic project:rare needle",false,rare),("mode:semantic project:rare needle AND thread",false,rare),("project:rare absent",true,rare),
            ("project:rare NOT absent",true,Set(f.waiting)),("\"->\" AND needle AND project:rare",false,rare))) {
            val (found,sent)=d.executed(Request("a",expression,east,search).send(d.index))
            assertEquals((found.rows.map(_.head.id).toSet,found.total,sequence(sent)),(sessions,sessions.size.toLong,countedFirst(search,locked)),s"$route: $expression")
            assert(!sent.exists(statement => throughIndex(statement.sql)),s"$route: $expression: a statement of the read orders through a vector index")
          }
          // A field under OR restricts no leg: the walk first, which ends after one batch, then the count up to a
          // bound, and the page once more with the legs exact. Its legs rank every piece that reader a may read:
          // in the form text the one that has lost its reference is counted and not ranked, and refuses the read.
          val every=Set(f.plain,f.rare,f.again,f.grown,f.rewritten,f.branched,f.tagged,f.lost,f.shared,f.sharedRare)
          val (answer,walked)=d.executed(Try(Request("a","mode:semantic ((project:rare AND needle) OR thread)",east,search).send(d.index)).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other })
          assertEquals((answer.map(page => (page.rows.map(_.head.id).toSet,page.total)),sequence(walked)),
            (form match { case _: StoredVector.Text => Left(("unavailable",SemanticLeg.incompleteDetail)); case StoredVector.Piece => Right((every,every.size.toLong)) },shortLeg(search,again=true)),s"$route: a field under OR")
        }
      }
    },
    "unit LC (the list counts first), who may be found on the changed route: through the port, under the product's budget, a request under a required field is answered with the sessions, in their order, and the total that the statements of before unit NF give its reader, by the count behind the gate and one page whose legs are exact, and by no statement that orders through a vector index; where those statements count a piece that their leg does not rank (the form text: a piece that has lost its reference) the request is refused, and a reader who is no enabled user is refused; under project:, tag:, user:, branch:, a negated field, two fields and a field that admits nothing, with two terms and with a negated one; for the list and for a search in a column's order; for three readers; with an owner's indexing off, with an owner disabled and with the reader disabled" -> { (s,f) =>
      val form=stored(s); val dimensions=SearchPolicy.dimensions(s.config)
      val product=SemanticLegBudget.production
      val expressions=List("mode:semantic project:rare needle","project:main needle","tag:wordtag needle",s"mode:semantic tag:$metadataTag needle","user:b mode:semantic needle",s"branch:$branch needle","NOT project:main needle",
        "project:main user:a needle AND thread","mode:semantic project:rare needle AND thread","project:absent needle","mode:semantic project:lost needle","project:rare NOT absent")
      // Of each expression, for the list and for a search: the count and the page statement as the read of reader a
      // sent them, with the text of its required fields.
      final case class Asked(expression: String,parsed: ParsedArchiveExpression,restrictions: String,search: Boolean,count: Statement,page: Statement)
      door(s,product) { d =>
        val texts=for(expression <- expressions; search <- List(false,true)) yield {
          val parsed=ArchiveExpression.parse(expression)
          val (_,sent)=d.executed(Try(Request("a",expression,east,search).send(d.index)))
          val (counts,pages)=sentBy(sent)
          assertEquals((counts.map(count => isGated(count.sql)),pages.map(page => throughIndex(page.sql)),sent.exists(statement => throughIndex(statement.sql))),(List(true),List(false),false),
            s"$expression, search $search: the count behind the gate, one page with its legs exact, and no statement through a vector index")
          val indexed=s.archiveIndex.statement("a",listed(expression),parsed,parsed.textOperands.map(ArchiveVector(_,east)),None,Some(form))
          Asked(expression,parsed,restrictionsOf(indexed.text),search,statement(counts.head),statement(pages.head))
        }
        /** For `reader`, of whom `enabled` says whether it is an enabled user: each request through the port
          * beside the statements of before. */
        def held(reader: String,enabled: Boolean,state: String): Unit = for(t <- texts) {
          val label=s"$state, reader $reader, ${if(t.search) "a search in a column's order" else "the list"}: ${t.expression}"
          val terms=t.parsed.terms.size
          // What the statements of before give: the count, each leg's rows, and the page.
          val (visible,legs,page)=IndexedRead.transaction(s.db) { c =>
            if(t.parsed.mode!=SearchMode.Semantic) ArchiveSearchPolicy.configureLexical(c)
            SemanticLeg.configure(c,product)
            val count=countedBeforeGate(t.count.of(reader),form,dimensions,t.restrictions,SemanticLeg.visibleCap(product))
            val before=rankedBefore(t.page.of(reader),terms,form,dimensions,t.restrictions)
            (Sql.one(c,count.sql,count.args*)(_.getLong(1)).get,legRows(c,before,terms),answered(c,before))
          }
          // A leg that holds fewer rows than a window and than the pieces counted is no complete window.
          val complete=(0 until terms).forall(term => legs.count(_.term==term)>=math.min(SearchPolicy.candidatesPerLeg.toLong,visible))
          val limit=if(t.search) ArchiveSearchPolicy.maximumPageSize else listed(t.expression).limit
          val expected=if(!enabled) Left("unauthorized") else if(!complete) Left("unavailable") else Right((page._1.take(limit),page._2))
          val (answer,sent)=d.executed(Try(Request(reader,t.expression,east,t.search).send(d.index)).toEither.left.map { case refused: DomainError => refused.code; case other => throw other })
          assertEquals(answer.map(found => (found.rows.map(_.head.id),found.total)),expected,label)
          assert(!sent.exists(statement => throughIndex(statement.sql)),s"$label: a statement of the read orders through a vector index")
        }
        for(reader <- List("a","b","c")) held(reader,enabled=true,"every owner enabled and indexed")
        s.chooseIndexing("b",false)
        try for(reader <- List("a","b","c")) held(reader,enabled=true,"owner b's indexing off") finally s.chooseIndexing("b",true)
        s.disable("b")
        try { held("a",enabled=true,"owner b disabled"); held("b",enabled=false,"owner b disabled") } finally s.enable("b")
        s.disable("a")
        try { held("a",enabled=false,"reader a disabled"); held("b",enabled=true,"reader a disabled") } finally s.enable("a")
        // The fixture's own check that the comparison compared something: the project's three sessions for reader a.
        val rare=texts.find(t => t.expression=="mode:semantic project:rare needle" && !t.search).get
        assertEquals(d.index.browse("a",listed(rare.expression),rare.parsed,rare.parsed.textOperands.map(ArchiveVector(_,east))).rows.map(_.head.id).toSet,Set(f.rare,f.sharedRare,f.plain))
      }
    },
    "unit LC (the list counts first), the lock statement and the requests without a leg: under a required field a request in the mode Lexical and a request without a term send no lock statement before their page, and a request by meaning sends none before its count; a request of the default mode whose first term has a word query sends exactly one, the statement of the order of its page, before its count; of the list and of a search in a column's order" -> { (s,f) =>
      // The lock statement keeps the order in which a request asks for the tables of its page where the count would
      // ask for them in another (PostgresArchiveIndex.execute). A request without a leg counts nothing, and a
      // request by meaning counts in the order of its page: neither has a reason to send it.
      def locks(sent: List[SentStatements.Sent]): List[String] = sent.map(_.sql).filter(_.startsWith("LOCK TABLE"))
      door(s,SemanticLegBudget.production) { d =>
        for(search <- List(false,true)) {
          val route=if(search) "a search in a column's order" else "the list"
          for((expression,what) <- List("mode:lexical project:rare needle" -> "in the mode Lexical","project:rare" -> "without a term","mode:semantic project:rare needle" -> "by meaning")) {
            val (_,sent)=d.executed(Request("a",expression,east,search).send(d.index))
            // The request sent its page, so the statements of this read were recorded.
            assert(sent.exists(_.sql.contains(corpus)),s"$route: `$expression` sent a statement of its page")
            assertEquals(locks(sent),Nil,s"$route: a request $what, `$expression`, sends no lock statement")
          }
          // The same recorder sees the statement where it is due: once, and before the count.
          val (_,sent)=d.executed(Request("a","project:rare needle",east,search).send(d.index))
          assertEquals(locks(sent),List(PostgresArchiveIndex.hybridLocks),s"$route: the default mode, the first term with a word query: one lock statement, of the order of its page")
          val (lock,count)=(sent.indexWhere(_.sql==PostgresArchiveIndex.hybridLocks),sent.indexWhere(statement => isGated(statement.sql)))
          assert(lock>=0 && lock<count,s"$route: the lock statement stands before the count: places $lock and $count of ${sent.size}")
        }
      }
    }
  )

  // ---- Ties ----

  private val tied=400
  private val nearer=SearchPolicy.candidatesPerLeg+100
  /** The four sessions of the project `tied` in the order of their ids, each of 400 pieces at one vector: 1,600
    * pieces at one distance from any query. A piece's id falls as its session and its place rise, so that the order
    * of the ids alone is the reverse of the order of session, place and id. And `nearer`, a session of the same
    * reader in another project, with more pieces than a window holds, each nearer to `east` than the tied ones.
    * Each piece has a text of its own: in the form text the vector index then has an entry for each, as in the form
    * piece. The case's request is under the project, a required field: it counts first and ranks the 1,600 exactly,
    * and sends no pass through the index (unit LC). */
  private def ties(s: PostgresStore): (List[UUID],Map[UUID,List[UUID]]) = {
    def publication(project: String,chunks: UUID => List[IndexedChunk]): UUID = {
      val session=s.postgres.ingest("a",snapshot(project,project,List(s"a head of $project"))).sessionId
      val taken=s.postgres.claim(Set(s.config.profile),ClaimScope.Owner("a"),300).getOrElse(fail("no job to claim"))
      assertEquals(taken.sessionId,session)
      s.storePublication(taken,chunks(session))
      session
    }
    publication("other",session => List.tabulate(nearer)(index => IndexedChunk(Chunk(UUID.randomUUID(),session,s"a nearer piece $index","synthetic",Nil,Nil,0.0),at(0.01+0.0001*index,index*2.399))))
    // The sessions' ids are drawn at their ingest: the pieces' ids are given once the four are known and ordered.
    val heads=List.fill(4)(s.postgres.ingest("a",snapshot("tied","tied",List("a head of tied"))).sessionId).sortBy(_.toString)
    assertEquals(s.db.transaction(c => Sql.rows(c,"SELECT id FROM ch_sources WHERE id=ANY(?::uuid[]) ORDER BY id",literal(heads))(_.getObject(1,classOf[UUID]))),heads,"as PostgreSQL orders the four ids")
    val pieces=heads.zipWithIndex.map((session,rank) => session -> List.tabulate(tied)(place => new UUID(0L,1L+(heads.size-1-rank)*tied+(tied-1-place)))).toMap
    List.fill(4)(s.postgres.claim(Set(s.config.profile),ClaimScope.Owner("a"),300).getOrElse(fail("no job to claim"))).foreach { taken =>
      s.storePublication(taken,pieces(taken.sessionId).map(id => IndexedChunk(Chunk(id,taken.sessionId,s"a text of the ties $id","synthetic",Nil,Nil,0.0),at(0.5,0.0))))
    }
    s.db.transaction { c =>
      // A search row's place, which a publication of the product writes with the row and this fixture's does not.
      assertEquals(Sql.exec(c,"UPDATE ch_search_chunks s SET ordinal=ch.ordinal FROM ch_chunks ch WHERE ch.id=s.id AND s.session_id=ANY(?::uuid[])",literal(heads)),heads.size*tied)
      Sql.exec(c,"ANALYZE")
    }
    (heads,pieces)
  }

  cases("the ties",ties)(
    "NF.R1 (the specification's case c8): the cut of a window among pieces at one distance is in the order of session, place and id: of 1,600 such pieces in four admitted sessions, behind more than a window of nearer pieces of a session that the restriction leaves out, the exact leg holds the first 1,000 in that order and none of the others, and the list has the three sessions that they are of, where the order of the ids alone would leave the first session out" -> { (s,f) =>
      val (heads,pieces)=f
      val window=SearchPolicy.candidatesPerLeg
      val expected=heads.flatMap(pieces).take(window)
      assertEquals((expected.size,heads.flatMap(pieces).sortBy(_.toString).take(window).toSet.intersect(pieces(heads.head).toSet)),(window,Set.empty[UUID]),"the thousand smallest ids hold no piece of the first session")
      val request=Request("a","mode:semantic project:tied needle",east,false)
      // Executed directly: the leg's rows as its relation holds them, in the leg's own order.
      val page=s.archiveIndex.statement("a",listed(request.expression),request.parsed,request.parsed.textOperands.map(ArchiveVector(_,east)),None,Some(stored(s)),Map(0 -> LegPass.Exact))
      val select=page.text.indexOf(pageSelect)
      assert(select>0,page.text)
      val relations=page.text.substring(0,select)
      val held=IndexedRead.transaction(s.db) { c =>
        SemanticLeg.configure(c,SemanticLegBudget.production)
        Sql.rows(c,s"$relations SELECT id,distance FROM a0 ORDER BY distance,session_id,ordinal,id",page.args.take(relations.count(_=='?'))*)(r => (r.getObject(1,classOf[UUID]),r.getDouble(2)))
      }
      assertEquals((held.map(_._1),held.map(_._2).distinct.size),(expected,1))
      // Through the port, under a budget whose exact bound holds the 1,600: the count behind the gate, and the page
      // with the leg exact.
      door(s,SemanticLegBudget(1,2000,10000,64,5000,SemanticLegBudget.gatePieces,2000,2000)) { d =>
        val (found,sent)=d.executed(request.send(d.index))
        assertEquals((found.rows.map(_.head.id).toSet,found.total,sequence(sent)),(heads.take(3).toSet,3L,countedFirst(search=false,locked=false)))
      }
    }
  )

  // ---- The completion's bound ----

  private val crowded=1200
  /** Two sessions of owner `c`, each of a batch of the vector index's scan and the nearest to `east`, as `hidden` of
    * the states; and behind them three sessions of reader `a`, of 400 pieces each, each piece with a text and a
    * vector of its own: 1,200 pieces, more than the limit of a first count, of which a pass that ends with its
    * first batch reaches none. */
  private def crowd(s: PostgresStore): List[UUID] = {
    val batch=PostgresCandidatePolicy.efSearch; val each=crowded/3
    (0 until 2).foreach(n => publish(s,"c",thread(s"hidden $n","main",batch),0.002+0.125*n,0.125/batch))
    val wide=List.tabulate(3)(n => publish(s,"a",thread(s"wide $n","wide",each),0.3+0.1*n,0.1/each))
    s.db.transaction { c => Sql.exec(c,"ANALYZE"); () }
    wide
  }

  cases("the crowd",crowd)(
    "unit MF (the medium filter), the completion's bound through the port (unit SD, the coordinator's ruling 3): the count that follows the second pass goes one piece past the completion's bound, and it decides: of a reader's 1,200 pieces behind a crowd on which both passes spend their scan, under a completion's bound of 1,200 the leg is ranked exactly in a third execution, and under a bound of 1,199 the request is refused unavailable as incomplete and nothing is ranked; for the list and for a search in a column's order" -> { (s,wide) =>
      // Both passes end after one batch of the scan, which holds pieces of the crowd alone. The exact bound (50) is
      // below the reader's 1,200 pieces, so the leg is walked twice and its set is counted twice: up to the first
      // count's limit, and after the second pass up to one piece past the completion's bound.
      def starved(completed: Int): SemanticLegBudget = SemanticLegBudget.production.copy(firstScanTuples=1,secondScanTuples=1,exactScanChunks=50,completedScanChunks=completed)
      val first=SemanticLeg.visibleCap(starved(crowded)).toLong
      assertEquals(first,SearchPolicy.candidatesPerLeg+1L,"the first count's limit, which is below the reader's pieces")
      for(search <- List(false,true)) {
        val route=if(search) "a search in a column's order" else "the list"
        val request=Request("a","mode:semantic needle",east,search)
        /** Under a completion's bound of `completed` pieces: what the request is answered (the sessions of its rows
          * and its total; or its refusal), what it sent of its leg, and the number that each of its counts gives. */
        def under(completed: Int): (Either[(String,String),(Set[UUID],Long)],List[String],List[Long]) = door(s,starved(completed)) { d =>
          val (answer,sent)=d.executed(Try(request.send(d.index)).toEither.left.map { case refused: DomainError => (refused.code,refused.detail); case other => throw other })
          (answer.map(page => (page.rows.map(_.head.id).toSet,page.total)),sequence(sent),sentBy(sent)._1.map(count => s.db.transaction(c => Sql.one(c,count.sql,bound(count)*)(_.getLong(1)).get)))
        }
        val (within,ranked,counted)=under(crowded)
        assertEquals(within,Right((wide.toSet,3L)),s"$route: a visible set of the completion's bound, 1,200 pieces, is ranked exactly after the count that follows the second pass")
        val (beyond,walked,recounted)=under(crowded-1)
        assertEquals(beyond,Left(("unavailable",SemanticLeg.incompleteDetail)),s"$route: a visible set of one piece more than the completion's bound is refused as incomplete: the count that follows the second pass goes past the bound, and no set above it is ranked exactly")
        // What was sent: the five settings, the first pass and its count, the second pass's two settings, that
        // pass and its count; and the exact ranking where the set is within the bound.
        val twice=List.fill(5)("set")++(if(search) List("drop","kept index","rows","count","set","set","drop","kept index","rows","count") else List("index","count","set","set","index","count"))
        val exact=if(search) List("drop","kept exact","rows") else List("exact")
        assertEquals((ranked,counted),(twice++exact,List(first,crowded.toLong)),s"$route, a bound of 1,200: the passes, and what the two counts give")
        assertEquals((walked,recounted),(twice,List(first,crowded.toLong)),s"$route, a bound of 1,199: the passes, and what the two counts give")
      }
    }
  )
}
class NarrowFilterLegTest extends NarrowFilterLegCases(SpaceForm.Text)
class NarrowFilterLegPieceTest extends NarrowFilterLegCases(SpaceForm.Piece)
