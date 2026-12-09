package chronicle

import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Try

/** The two statements by which the Archive completes a term's leg whose pass through the vector index came back
  * short (PostgresArchiveIndex: the count of the leg's visible set, and the page statement with the leg ranked
  * exactly), as a list request sends them and a search that is not answered by clauses: they ask for the search
  * rows of the admitted sessions, session by session, and for no other session's (unit NF of the campaign
  * "embedding models", its requirements NF.R1 to NF.R22 as far as they are the Archive's). A session is admitted
  * when it is a row of the page's `corpus` whose owner's indexing is on and that passes the expression's required
  * fields.
  *
  * No builder of the count is open to a suite, so a case takes both statements as a read sent them, with their
  * bound values, from a pool that records ([[SentStatements]]), and executes or explains them again.
  *
  * PostgreSQL only: the statements are this store's. Once for each stored form of the configured space. */
abstract class NarrowFilterLegCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=20.minutes
  private val east=List(1.0,0.0,0.0)
  private val west=List(-1.0,0.0,0.0)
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
  /** The relation of a term's leg in a page statement. */
  private def leg(term: Int): String = s",a$term AS MATERIALIZED("
  /** A leg that is ordered through a vector index: of the form `piece` by the index's own expression of a search
    * row's vector, of the form `text` over the entries of the space's vector table. */
  private def throughIndex(sql: String): Boolean = sql.contains("ORDER BY l2_normalize(ch.embedding)::halfvec(") || sql.contains(" v CROSS JOIN LATERAL(SELECT ch.* FROM ch_text_pieces_")
  /** What a search that is not answered by clauses writes before each of its page statements: the relation that it
    * keeps the page in. */
  private val kept="CREATE TEMP TABLE ch_archive_search_page ON COMMIT DROP AS "
  /** Of what a read sent: its count of the visible set, and its page statements in their order, a search's without
    * the relation that it keeps the page in. */
  private def sentBy(sent: List[SentStatements.Sent]): (List[SentStatements.Sent],List[SentStatements.Sent]) = {
    val selects=sent.map(statement => statement.copy(sql=statement.sql.stripPrefix(kept)))
    (selects.filter(statement => statement.sql.startsWith(corpus) && statement.sql.contains(counted)),selects.filter(statement => statement.sql.startsWith(corpus) && statement.sql.contains(leg(0))))
  }
  /** A request of the list, or (`search`) of a search in a column's order, which is not answered by clauses: the
    * expression, its reader, and the vector of each of its terms' texts. */
  private final case class Request(reader: String,expression: String,vector: List[Double],search: Boolean) {
    val parsed: ParsedArchiveExpression=ArchiveExpression.parse(expression)
    private def vectors: List[ArchiveVector] = parsed.textOperands.map(ArchiveVector(_,vector))
    def send(index: PostgresArchiveIndex): ArchiveResult =
      if(search) index.sourceSearch(reader,ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,ArchiveSearchPolicy.maximumPageSize,false),parsed,vectors,ReadBudget.unrestricted).page
      else index.browse(reader,listed(expression),parsed,vectors)
  }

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
    * (PostgresArchiveIndex.execute): under `memory` of `work_mem`, with the floor of the lists' working memory where
    * the expression's mode reads lists, and the scan's settings; planned with its values, or (`generic`) prepared and
    * executed under `plan_cache_mode = force_generic_plan`, the plan that serves every execution of a cached
    * statement (PieceRetrievalTest's `plan`). */
  private def plan(s: PostgresStore,statement: SentStatements.Sent,lists: Boolean,generic: Boolean,memory: String): String = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,s"SET LOCAL work_mem='$memory'")
    if(lists) ArchiveSearchPolicy.configureLexical(c)
    SemanticLeg.configure(c,SemanticLegBudget.production)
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
  private val kinds=for(generic <- List(false,true); memory <- List(roomy,tight)) yield (generic,memory)
  /** What decides whether a session is admitted: no part of a statement that runs once a search row may read
    * these (NF.R4). */
  private val ofSession=Set("ch_sources","ch_revision_info","ch_generations","ch_lineage_tags","ch_generation_tags","ch_users","ch_members","ponygirls_indexing_preferences","ch_owner_targets","ch_jobs")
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
  /** The nodes of a count's plan outside the plan of `corpus`, and the nodes of a page statement's plan that stand
    * in the plan of the first term's leg. In either plan `corpus` is one sub-plan, executed once. */
  private def legNodes(executed: String,page: Boolean,label: String): List[Json] = {
    val placed=RankedSearches.placed(executed)
    assertEquals(placed.map(_._2).filter(node => str(node,"Subplan Name")=="CTE corpus").map(loops),List(1L),s"$label: corpus is one sub-plan, executed once\n$executed")
    placed.collect { case (relation,node) if (if(page) relation=="a0" else relation!="corpus") => node }
  }

  // ---- A fixture a suite, a case a check ----

  /** `work`, with a failure of the store told by its class and its SQLSTATE: the store's failure names neither in
    * its message, and a log is to say what PostgreSQL refused or ended. */
  private def stated[A](what: String)(work: => A): A = try work catch {
    case refused: StorageFailure => throw new AssertionError(s"$what: the store failed, ${refused.failureClass}, SQLSTATE ${refused.state.getOrElse("none")}",refused)
  }
  /** The cases of one fixture: each runs on the fixture's store when the first of them is run, in the order given,
    * and is reported under its own name (PieceRetrievalTest's `cases`). */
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

  // ---- The archive of a size ----

  private val archive=new PieceArchive(form)
  private val each=300
  private val metaTag="nfmeta"
  private val madeTag="nfmade"
  private val madeTagged=4
  /** PieceRetrievalTest's archive ([[PieceArchive.plant]]: 31,800 pieces in 106 sessions of 300, and 20 rows that are
    * no reader's pieces), each published generation made the root of a lineage of its own, as a publication of this
    * release writes one (PassageStorage.stage, switchRoot: version 0, and a segment of each kind that holds all its
    * rows); with a tag in the metadata of the three sessions of `narrow` and a generated tag of the lineages of four
    * sessions of `rare`; analysed again.
    *
    * Its shape is the sample's of the unit's specification: a session's rows are a hundredth of the table, and
    * under `project:narrow` the reader's sessions that are not admitted hold 31 times the rows of those that are.
    * The lineages are what makes the statements of before the unit read every search row here, and not the
    * archive's size. A row's test asks whether the row is a piece of its session's published generation, by a probe
    * of the lineage's segments. PieceArchive's generations have no lineage and leave the table of the segments
    * empty: a plan prices that probe at nothing, and on that archive the statements of before the unit took the
    * loop through the sessions' index. With the segments of 107 lineages the probe is priced as on an archive that
    * publications wrote, an index probe at eight times the test of a row's profile; a loop that tests every row of
    * the sessions it estimates then costs more than one scan of the search rows hashed against the sessions, in
    * which only the joined rows are tested, and the planner takes the scan, as on the sample. */
  private def planted(s: PostgresStore): archive.Archive = {
    val made=archive.plant(s)
    s.db.transaction { c =>
      val roots=Sql.exec(c,"UPDATE ch_generations g SET lineage=g.id,lineage_version=0 WHERE EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=g.id)")
      assertEquals(roots,made.hidden.size+made.admitted.size+1,"the published generations: the groups' and the tombstone's")
      assertEquals(Sql.exec(c,s"""INSERT INTO ch_lineage_segments(lineage,origin,kind,since,until,lo_major,lo,hi_major,hi,staged_by)
        SELECT g.id,g.id,k.kind,0,NULL,0,0,${GenerationRows.openMajor},${GenerationRows.openEnd},g.id FROM ch_generations g CROSS JOIN (VALUES ${GenerationRows.Kind.values.map(kind => s"('${kind.sql}')").mkString(",")}) k(kind) WHERE g.lineage=g.id"""),roots*GenerationRows.Kind.values.size)
      Sql.exec(c,"INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) SELECT g.id,NULL,NULL,NULL,(SELECT count(*) FROM ch_chunks ch WHERE ch.generation=g.id) FROM ch_generations g WHERE g.lineage=g.id")
      assertEquals(Sql.exec(c,"UPDATE ch_revision_info SET metadata=jsonb_set(metadata,'{tags}',to_jsonb(ARRAY[?::text])) WHERE session_id=ANY(?::uuid[])",metaTag,literal(made.narrow)),made.narrow.size)
      assertEquals(Sql.exec(c,s"INSERT INTO ch_lineage_tags(lineage,tag,pieces) SELECT s.published,?,$each FROM ch_sources s WHERE s.id=ANY(?::uuid[])",madeTag,literal(made.rare.take(madeTagged))),madeTagged)
      Sql.exec(c,"ANALYZE")
    }
    made
  }

  cases("the archive of a size",planted)(
    "NF.R4, NF.R5, NF.R7, NF.R8, NF.R10 (the specification's cases c4, c5, c6): the count of a term's visible set and the term's exact leg, as a list request sends them, read the search rows through the sessions' index by the session's id, once for each admitted session, and those sessions' rows alone; nothing of a session is read outside corpus; a count above its cap ends at the cap; in the form text the leg reads a passing row's reference and its vector by their keys and the count reads neither; without a restriction, under a wide and a narrow project, a tag of the metadata and a generated tag, for a reader of few sessions and in the default mode; planned with values and generic, under 64 MB and 4 MB" -> { (s,made) =>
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
      val cap=SemanticLeg.visibleCap(oneBatch).toLong
      // Each request with the admitted sessions, their pieces, and their rows that are no pieces.
      val requests=List[(String,Request,Long,Long,Long)](
        ("no restriction",Request("a","mode:semantic needle",east,false),made.admitted.size+unpublished,made.admitted.size.toLong*each,others),
        ("a wide project",Request("a","mode:semantic project:main needle",east,false),made.main.size+unpublished,made.main.size.toLong*each,others),
        ("a rare project",Request("a","mode:semantic project:rare needle",east,false),made.rare.size.toLong,made.rare.size.toLong*each,0L),
        ("a narrow project",Request("a","mode:semantic project:narrow needle",east,false),made.narrow.size.toLong,made.narrow.size.toLong*each,0L),
        ("a tag of the metadata",Request("a",s"mode:semantic tag:$metaTag needle",east,false),made.narrow.size.toLong,made.narrow.size.toLong*each,0L),
        ("a generated tag",Request("a",s"mode:semantic tag:$madeTag needle",east,false),madeTagged.toLong,madeTagged.toLong*each,0L),
        // The reader's own pieces are the nearest to `east`: its first pass comes back short for a vector at the other end.
        ("a reader of few sessions",Request("c","mode:semantic needle",west,false),made.hidden.size.toLong,made.hidden.size.toLong*each,0L),
        ("the default mode",Request("a","project:narrow needle",east,false),made.narrow.size.toLong,made.narrow.size.toLong*each,0L))
      door(s,oneBatch) { d =>
        for((name,request,sessions,pieces,failing) <- requests) {
          val (_,sent)=d.executed(request.send(d.index))
          val (counts,pages)=sentBy(sent)
          // A set within the exact bound is ranked exactly; one above it is read through the index again.
          val whole=pieces<cap
          assertEquals((counts.size,pages.size,pages.map(page => throughIndex(page.sql))),(1,2,List(true,!whole)),s"$name: the first pass, the count, and the leg once more")
          val lists=request.parsed.mode!=SearchMode.Semantic
          for((generic,memory) <- kinds) {
            val label=s"$name, ${if(generic) "generic" else "planned with its values"}, $memory"
            // The count.
            val counting=plan(s,counts.head,lists,generic,memory)
            val count=reached(legNodes(counting,page=false,label),label,counting)
            check(count.bySession && count.ofSessions.isEmpty,"the count",s"the count, $label: ${count.described}",counting)
            if(whole) check((count.loops,count.returned,count.removed<=failing,count.sessions)==(sessions,pieces,true,List((1L,sessions))),"the count",
              s"the count, $label: $sessions admitted sessions of $pieces pieces and $failing other rows: ${count.described}",counting)
            else check(count.loops<sessions && count.returned<=cap+each && count.sessions.map(_._1)==List(1L),"the count",s"the count, $label: it ends at its cap of $cap, before the last of $sessions admitted sessions: ${count.described}",counting)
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
                  val references=nodes.filter(node => str(node,"Relation Name")==text.pieces).map(node => (str(node,"Index Name"),str(node,"Index Cond").startsWith("(chunk = ch"),loops(node)<=pieces))
                  val vectors=nodes.filter(node => str(node,"Relation Name")==text.vectors).map(node => (str(node,"Index Name"),str(node,"Index Cond").contains("text_key = "),loops(node)<=pieces))
                  check((references,vectors)==(List((s"${text.pieces}_pkey",true,true)),List((s"${text.vectors}_pkey",true,true))),"the exact leg",
                    s"the exact leg, $label: a passing row's reference and its vector by their keys, each at most once a row (index, its condition, its loops): $references $vectors",ranking)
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
      val found=failures.result()
      assert(found.isEmpty,found.mkString(s"${found.size} of the plans' checks do not hold:\n","\n",""))
    }
  )
}
class NarrowFilterLegTest extends NarrowFilterLegCases(SpaceForm.Text)
class NarrowFilterLegPieceTest extends NarrowFilterLegCases(SpaceForm.Piece)
