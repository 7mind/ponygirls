package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.sql.Connection
import java.util.UUID
import scala.concurrent.duration.*

/** The index pass of a semantic leg of the archive's page statement (`a<i>` of PostgresArchiveIndex.compile) and the
  * reader's corpus. The pass keeps a row of the vector index when its session is one of the corpus that passes the
  * metadata restrictions and whose owner's indexing is on, and the row is a piece of that session's published
  * generation. Until b20a290ce it asked both of the materialized CTE `corpus` in one scalar subquery correlated on the
  * row's session, which PostgreSQL evaluated for every row the index returned as a scan of the whole CTE: a candidate
  * cost as much as the reader has sessions (production, 12,768 sessions: 2.1 ms a candidate, 2.1 s of a leg's 2.2 s).
  *
  * Two cases. The plan of the statement as the page transaction runs it: the vector index is the leg's access path, the
  * corpus is read once under the leg, the session is read by key for the candidates of the corpus's sessions alone,
  * and its published generation only for a row of another origin. And the rows of the legs: the statement with
  * [[previousTest]] in the place of the leg's tests answers the same rows.
  *
  * The precedents: ActivitySnapshotPlanTest (no CTE Scan runs once for each row of another, custom and generic plan)
  * and ActivitySnapshotDifferentialTest with ActivityStatements.previous (a statement of the current code with the
  * rewritten part replaced by its previous text, run beside it); GenerationLineageTest reads the executions of the
  * leg's lookups and their gate from the same plan format, and ArchiveWordSearchTest publishes the states of a
  * session used here.
  *
  * PostgreSQL only: the statement is this store's. */
abstract class SemanticLegCorpusCases(form: SpaceForm) extends munit.FunSuite {
  override val munitTimeout=5.minutes
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(run)
  /** The vector of the first text operand and of the second. */
  private val first=List(1.0,0.0,0.0)
  private val second=List(0.6,0.8,0.0)
  /** A unit vector at angle `theta` from `first`, turned by `turn` around it. */
  private def at(theta: Double,turn: Double): List[Double] = List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn))
  private def query(expression: String): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,100,true)
  private def statement(s: PostgresStore,reader: String,expression: String): (ParsedArchiveExpression,ArchiveSql) = {
    val parsed=ArchiveExpression.parse(expression)
    val vectors=parsed.textOperands.zipWithIndex.map((operand,index) => ArchiveVector(operand,if(index==0) first else second))
    (parsed,s.archiveIndex.statement(reader,query(expression),parsed,vectors,None,Some(PostgresAdapter.stored(s.db,s.config))))
  }
  /** The settings of the page transaction (PostgresArchiveIndex.execute) for an expression with a text operand. */
  private def configure(c: Connection,parsed: ParsedArchiveExpression): Unit = {
    if(parsed.mode!=SearchMode.Semantic) ArchiveSearchPolicy.configureLexical(c)
    SemanticLeg.configure(c,SemanticLegBudget.production)
  }

  // ---- The previous text ----

  /** History, not the product's text: the one test of the index pass as the page statement had it at b20a290ce
    * (ArchiveIndex.scala:390 with `published` of its line 341 and GenerationRows.piece), verbatim; `restrictions` is the
    * text of the metadata restrictions, which the statement writes there. */
  private def previousTest(restrictions: String): String =
    s"(SELECT true FROM corpus c WHERE c.id=ch.session_id AND (c.indexing_allowed AND (c.published=ch.generation OR (SELECT true FROM ch_lineage_segments held_m WHERE held_m.lineage=c.lineage AND held_m.origin=ch.generation AND held_m.since<=c.lineage_version AND (held_m.until IS NULL OR held_m.until>c.lineage_version) AND held_m.kind='piece' AND ch.ordinal>=held_m.lo AND ch.ordinal<held_m.hi LIMIT 1))) AND ($restrictions) OFFSET 0)"
  /** The text of the tests of a leg's index pass: from their beginning to the restrictions; between the restrictions
    * and the lookup of the session by key; and their end, with what follows them. */
  private val membership=" AND CASE WHEN ch.session_id IN (SELECT c.id FROM corpus c WHERE c.indexing_allowed AND ("
  private val keyed=")) THEN (SELECT true FROM ch_sources "
  private val ordered=" OFFSET 0) END ORDER BY "
  /** The statement as b20a290ce issued it: `sql`, a statement of the current code, with the tests of each of its `legs`
    * index passes replaced by [[previousTest]] (no other part of the statement was rewritten). The restrictions, and
    * with them the statement's arguments, keep their place. */
  private def previous(sql: ArchiveSql,legs: Int): ArchiveSql = {
    def replaced(text: String,from: Int,done: Int): (String,Int) = text.indexOf(membership,from) match {
      case -1 => (text,done)
      case start =>
        val restricted=text.indexOf(keyed,start)
        val last=text.indexOf(ordered,restricted)
        assert(restricted>start && last>restricted,s"the tests of an index pass are a membership in the corpus and a lookup by key:\n$text")
        val restrictions=text.substring(start+membership.length,restricted)
        val old=" AND "+previousTest(restrictions)
        replaced(text.substring(0,start)+old+text.substring(last+ordered.length-" ORDER BY ".length),start+old.length,done+1)
    }
    val (text,done)=replaced(sql.text,0,0)
    assertEquals(done,legs,s"one index pass for each text operand:\n${sql.text}")
    assertEquals(text.count(_=='?'),sql.args.size,"every argument keeps its parameter")
    assert(!text.contains("ch.session_id IN") && !text.contains("FROM ch_sources ks"),text)
    ArchiveSql(text,sql.args)
  }

  // ---- The rows of the legs ----

  private final case class LegRow(operand: Int,id: UUID,session: UUID,generation: UUID,distance: Double)
  private val page=" SELECT counted.total,page.*,"
  /** The rows of the statement's legs `a0` … : the statement's CTEs, read by a select of the legs in the place of the
    * page's select, with the arguments of the CTEs; sorted here, by the operand, the distance and the id, to compare
    * two readings. Which rows a leg keeps, and at which distances, is what the cases compare, not their order: the
    * select asks for none. PostgreSQL's answer to an `ORDER BY operand,distance,id` of one leg of the form `text` is
    * not sorted: it takes the leg's rows for ordered by `distance` already, as the index returned them, and sorts
    * batch by batch, while entries that are equal for the index come from it in an order that it does not define. */
  private def legRows(c: Connection,sql: ArchiveSql,legs: Int): List[LegRow] = {
    val at=sql.text.indexOf(page)
    assert(at>0 && sql.text.indexOf(page,at+1)<0,s"one select of the page:\n${sql.text}")
    val ctes=sql.text.substring(0,at)
    val read=(0 until legs).map(index => s"SELECT $index AS operand,id,session_id,generation,distance FROM a$index").mkString(" UNION ALL ")
    Sql.rows(c,s"$ctes $read",sql.args.take(ctes.count(_=='?'))*)(r =>
      LegRow(r.getInt(1),r.getObject(2,classOf[UUID]),r.getObject(3,classOf[UUID]),r.getObject(4,classOf[UUID]),r.getDouble(5))).sortBy(row => (row.operand,row.distance,row.id.toString))
  }
  /** The relation whose vector index a leg of the store's space scans, and that index
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R9): of the form `piece` the search rows and
    * the index over them of the space's dimensions; of the form `text` the space's vector table and its index, an
    * entry of which is an owner's text. */
  private def access(s: PostgresStore): (String,String) = PostgresAdapter.stored(s.db,s.config) match {
    case StoredVector.Piece => ("ch_search_chunks",StoredVector.Piece.index(SearchPolicy.dimensions(s.config)))
    case text: StoredVector.Text => (text.vectors,text.index)
  }
  /** How each of the statement's legs reads `relation`, the one of the leg's vector index ([[access]]), in the plan
    * of the transaction: node type and index. */
  private def legScans(c: Connection,sql: ArchiveSql,legs: Int,relation: String): List[List[(String,String)]] = {
    val plan=Wire.parse(Sql.one(c,"EXPLAIN (FORMAT JSON) "+sql.text,sql.args*)(_.getString(1)).get).asArray.get.head.hcursor.downField("Plan").focus.get
    (0 until legs).toList.map { index =>
      val leg=nodes(plan).find(node => text(node,"Subplan Name").contains(s"CTE a$index")).getOrElse(fail(plan.spaces2))
      nodes(leg).filter(node => text(node,"Relation Name").contains(relation)).map(node => (text(node,"Node Type").getOrElse(""),text(node,"Index Name").getOrElse("")))
    }
  }
  /** Every row of the page statement, each column as its text. */
  private def pageRows(c: Connection,sql: ArchiveSql): List[List[String]] = Sql.rows(c,sql.text,sql.args*)(r => (1 to r.getMetaData.getColumnCount).map(r.getString).toList)

  // ---- Plans ----

  private def children(node: Json): List[Json] = node.hcursor.downField("Plans").focus.flatMap(_.asArray).toList.flatten
  private def nodes(node: Json): List[Json] = node :: children(node).flatMap(nodes)
  private def text(node: Json,field: String): Option[String] = node.hcursor.downField(field).focus.flatMap(_.asString)
  private def number(node: Json,field: String): Long = node.hcursor.downField(field).focus.flatMap(_.asNumber).fold(0L)(value => math.round(value.toDouble))
  private def constant(value: Sql.Param): String = value match {
    case text: String => "'"+text.replace("'","''")+"'"
    case id: UUID => s"'$id'"
    case other => other.toString
  }
  /** The executed plan of the statement under the page transaction's settings: planned with its arguments (`custom`),
    * or the plan a connection caches once the statement is prepared on it, in which no argument is a constant. The
    * memory budget is pinned: a work_mem of 4 MB, the default of the repository's PostgreSQL module, and
    * hash_mem_multiplier at its default. The team deployment's role has 64 MB, under which these plans are pinned
    * by no suite. */
  private def executed(s: PostgresStore,parsed: ParsedArchiveExpression,sql: ArchiveSql,generic: Boolean): Json = IndexedRead.transaction(s.db) { c =>
    Sql.exec(c,"SET LOCAL work_mem='4MB'"); Sql.exec(c,"SET LOCAL hash_mem_multiplier=2")
    configure(c,parsed)
    val explain="EXPLAIN (ANALYZE, FORMAT JSON) "
    val plan=if(!generic) Sql.one(c,explain+sql.text,sql.args*)(_.getString(1)).get else {
      val pieces=sql.text.split("\\?",-1).toList
      assertEquals(pieces.size-1,sql.args.size,"every question mark of the statement is a parameter")
      Sql.exec(c,"PREPARE ch_test_leg AS "+pieces.head+pieces.tail.zipWithIndex.map((piece,index) => s"$$${index+1}$piece").mkString)
      try {
        Sql.exec(c,"SET LOCAL plan_cache_mode = force_generic_plan")
        Sql.one(c,s"${explain}EXECUTE ch_test_leg(${sql.args.map(constant).mkString(",")})")(_.getString(1)).get
      } finally Sql.exec(c,"DEALLOCATE ch_test_leg")
    }
    Wire.parse(plan).asArray.get.head.hcursor.downField("Plan").focus.get
  }

  /** An archive for the plan: reader `a` owns `own` sessions, every tenth of project `rare` and the others of `main`,
    * each published with one piece; `stale` of them keep a row of an earlier generation as well, which is of a session
    * of the corpus and no piece of its published generation; owner `c` has `foreign` sessions the reader may not read.
    * The vectors lie on a spiral around the first operand's vector, evenly over a cap of 1.3 rad (a graph of the vector
    * index over separate dense groups can leave one unreachable from another, GenerationLineageTest.hidden): the other
    * owner's nearest (within 0.52 rad), then the stale rows (to 0.6 rad), then the reader's pieces. Written by SQL as
    * IndexedSearchTest and ActivityPlanFixture write an archive of a size: ids derived from the row, every table smaller
    * than ANALYZE samples. */
  private val own=1500
  private val stale=100
  private val foreign=300
  private def plant(s: PostgresStore): Unit = s.db.transaction { c =>
    val base=Fixtures.snapshot()
    val metadata=Wire.encode(Metadata.codecJson,base.metadata.copy(tags=Nil)).noSpaces
    val source=Wire.encode(SourceIdentity.codecJson,base.source).noSpaces
    val chunk=Wire.encode(Chunk.codecJson,Chunk(new UUID(0,0),new UUID(0,0),"","",Nil,Nil,0.0)).noSpaces
    // On the form `text` a stale row has a text of its own: with the text of its session's published piece the two
    // would be one entry of the space's index, at one place of the spiral.
    val ofKind=form match { case SpaceForm.Piece => ""; case SpaceForm.Text => "||' of kind '||kind" }
    // Kinds: 0 the other owner's pieces, 1 the stale rows of the first `stale` of the reader's sessions, 2 the reader's
    // published pieces; `place` counts the rows in that order, from the first operand's vector outwards.
    Sql.exec(c,s"""CREATE TEMP TABLE leg_plan ON COMMIT DROP AS SELECT kind,n,place,md5('leg-plan-source-'||(kind=0)||n)::uuid AS sid,md5('leg-plan-generation-'||place)::uuid AS gid,md5('leg-plan-chunk-'||place)::uuid AS cid,
      CASE WHEN kind=0 THEN 'c' ELSE 'a' END AS owner,CASE WHEN n%10=9 THEN 'rare' ELSE 'main' END AS project,0.03*sqrt(place) AS theta
      FROM (SELECT kind,n,row_number() OVER(ORDER BY kind,n) AS place FROM (SELECT 0 AS kind,generate_series(0,${foreign-1}) AS n UNION ALL SELECT 1,generate_series(0,${stale-1}) UNION ALL SELECT 2,generate_series(0,${own-1})) kinds) placed""")
    Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision,published) SELECT sid,owner,'leg-plan-'||kind||'-'||n,1,gid FROM leg_plan WHERE kind<>1")
    Sql.exec(c,"INSERT INTO ch_revisions(session_id,revision,snapshot) SELECT sid,1,'{}'::jsonb FROM leg_plan WHERE kind<>1")
    Sql.exec(c,"""INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,message_count)
      SELECT sid,1,jsonb_set(jsonb_set(?::jsonb,'{title}',to_jsonb('plan '||n)),'{project}',to_jsonb(project)),?::jsonb,'Quiescent',false,1 FROM leg_plan WHERE kind<>1""",metadata,source)
    Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,retired) SELECT gid,sid,1,?,'ContextAwareProblems',kind=1 FROM leg_plan ORDER BY place",s.config.profile)
    Sql.exec(c,s"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
      SELECT cid,gid,?::jsonb||jsonb_build_object('id',cid,'sessionId',sid,'text','needle thread '||n$ofKind),to_tsvector('english','needle thread'),ARRAY[cos(theta),sin(theta)*cos(place*2.399),sin(theta)*sin(place*2.399)]::vector,0 FROM leg_plan ORDER BY place""",chunk)
    Sql.exec(c,"INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM leg_plan f JOIN ch_chunks ch ON ch.id=f.cid JOIN ch_generations g ON g.id=ch.generation ORDER BY f.place")
    PostgresAdapter.settled(c,s.config)
    Sql.exec(c,"ANALYZE")
  }

  test("specified: a semantic leg reads the corpus once, not once for every candidate") { database { s =>
    plant(s)
    val (relation,vectorIndex)=access(s)
    // A semantic search, a two-word search of the default mode (two legs, and the word part beside them) and a search
    // with a metadata restriction, whose argument the membership in the corpus carries.
    for(expression <- List("mode:semantic needle","needle AND thread","project:main mode:semantic needle"); generic <- List(false,true)) {
      val (parsed,sql)=statement(s,"a",expression)
      val plan=executed(s,parsed,sql,generic)
      val legs=s.db.transaction { c => configure(c,parsed); legRows(c,sql,parsed.textOperands.size) }
      parsed.textOperands.indices.foreach { index =>
        val label=s"$expression, ${if(generic) "generic" else "custom"} plan, leg a$index"
        def describe: String = s"$label\n${plan.spaces2}"
        val leg=nodes(plan).find(node => text(node,"Subplan Name").contains(s"CTE a$index")).getOrElse(fail(describe))
        // The access path: the one scan of the relation of the vector index under the leg is that index's, in its
        // order, below the leg's limit.
        val limit=nodes(leg).find(node => text(node,"Node Type").contains("Limit")).getOrElse(fail(describe))
        val scans=nodes(limit).filter(node => text(node,"Relation Name").contains(relation))
        assertEquals(scans.map(node => (text(node,"Node Type"),text(node,"Index Name"))),List((Some("Index Scan"),Some(vectorIndex))),describe)
        val scan=scans.head
        assert(text(scan,"Order By").exists(_.contains("<=>")),describe)
        // The candidates: the rows the index returned, those the leg kept and those its filter removed (the first
        // operand's vector has the other owner's rows and the stale ones nearest: its leg removes rows of sessions
        // outside the corpus, more than there are stale rows); and `tested`, the node whose filter the leg's tests are.
        // Of the form `piece` that is the scan of the vector index itself. Of the form `text` an entry of the index is
        // an owner's text: the leg reads the entry's pieces by their references and each piece's search row by its
        // key, once for each entry here, where every piece has a text of its own, and tests the piece there. That
        // node runs once for each entry and reports its rows as a mean of its runs, so what the tests removed is
        // the entries that the index returned less the rows that the leg kept.
        val (tested,kept,removed)=PostgresAdapter.stored(s.db,s.config) match {
          case StoredVector.Piece => (scan,number(scan,"Actual Rows"),number(scan,"Rows Removed by Filter"))
          case _: StoredVector.Text =>
            val pieces=nodes(limit).filter(node => text(node,"Relation Name").contains("ch_search_chunks")) match {
              case List(lookup) if text(lookup,"Node Type").contains("Index Scan") && text(lookup,"Index Name").contains("ch_search_chunks_pkey") && text(lookup,"Index Cond").exists(_.startsWith("(id = ")) => lookup
              case _ => fail(s"one lookup of a piece's search row by its key\n$describe")
            }
            val entries=number(scan,"Actual Rows")
            assertEquals(number(pieces,"Actual Loops"),entries,describe)
            (pieces,number(limit,"Actual Rows"),entries-number(limit,"Actual Rows"))
        }
        val rows=legs.filter(_.operand==index)
        assert(kept>=50 && (index>0 || removed>stale) && rows.size==kept && rows.map(_.session).distinct.size>=50,s"kept $kept, removed $removed, ${rows.size} rows of ${rows.map(_.session).distinct.size} sessions\n$describe")
        // The filter's sub-plans: everything below the node that tests.
        val filter=children(tested).flatMap(nodes)
        def executions(relation: String): List[Long] = filter.filter(node => text(node,"Relation Name").contains(relation)).map(number(_,"Actual Loops"))
        val corpus=filter.filter(node => text(node,"Node Type").contains("CTE Scan") && text(node,"CTE Name").contains("corpus")).map(number(_,"Actual Loops"))
        println(s"SEMANTIC LEG $label: the index returned ${kept+removed} rows, $kept kept; scans of the CTE corpus under the leg's filter, loops of each: ${corpus.mkString(",")}; ch_sources: ${executions("ch_sources").mkString(",")}; ch_generations: ${executions("ch_generations").mkString(",")}")
        assert(corpus.nonEmpty,s"the leg's filter reads the corpus\n$describe")
        assertEquals(corpus.filter(_>1),Nil,s"a scan of the CTE corpus under the leg's filter runs once, not once for every candidate\n$describe")
        // The session: read by its key, once for a candidate of a session of the corpus (a row kept, or a stale row)
        // and not for a row of another session. Its published generation: read by its key under the gate of another
        // origin, at most once for a stale row; the first operand's leg, which has the stale rows among its nearest,
        // reads it.
        def byKey(relation: String,key: String): Json = filter.filter(node => text(node,"Relation Name").contains(relation)) match {
          case List(lookup) if text(lookup,"Node Type").contains("Index Scan") && text(lookup,"Index Name").contains(key) && text(lookup,"Index Cond").exists(_.startsWith("(id = ")) => lookup
          case _ => fail(s"one lookup of $relation by its key\n$describe")
        }
        val sessions=number(byKey("ch_sources","ch_sources_pkey"),"Actual Loops")
        assert(sessions>=kept && sessions<=kept+stale,s"ch_sources: $sessions lookups for $kept rows kept of ${kept+removed}, $stale stale rows\n$describe")
        val generation=byKey("ch_generations","ch_generations_pkey")
        val gates=filter.filter(node => text(node,"One-Time Filter").exists(_.contains("published <> ")) && nodes(node).contains(generation))
        assert(gates.nonEmpty,s"the published generation is read under the gate of another origin\n$describe")
        val generations=number(generation,"Actual Loops")
        assert(generations<=stale && generations<=sessions-kept && (index>0 || generations>0),s"ch_generations: $generations lookups, $sessions of ch_sources for $kept rows kept, $stale stale rows\n$describe")
      }
    }
  }}

  // ---- The same rows ----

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
  /** One piece a message, the piece of message `i` at `theta+0.001*i` from the first operand's vector. */
  private def pieces(session: UUID,request: IngestRequest,theta: Double): List[IndexedChunk] =
    Fragments.split(request.messages).zipWithIndex.map((chunk,index) => IndexedChunk(chunk.copy(sessionId=session),at(theta+0.001*index,index*2.399)))
  /** A session of `count` messages, published as a root. */
  private def publish(s: PostgresStore,owner: String,title: String,project: String,count: Int,theta: Double): (UUID,IngestRequest) = {
    val request=snapshot(title,project,List.tabulate(count)(index => s"needle thread $title $index"))
    val session=s.postgres.ingest(owner,request).sessionId
    assert(s.postgres.publish(claim(s,owner,session),pieces(session,request,theta)))
    (session,request)
  }
  private def count(s: PostgresStore,sql: String,args: Sql.Param*): Int = s.db.transaction(c => Sql.one(c,sql,args*)(_.getInt(1)).get)
  private def published(s: PostgresStore,session: UUID): UUID = s.db.transaction(c => Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",session)(_.getObject(1,classOf[UUID])).get)
  private def searchRows(s: PostgresStore,generation: UUID): Int = count(s,"SELECT count(*) FROM ch_search_chunks WHERE generation=?",generation)

  test("specified: a semantic leg's index pass keeps the rows its previous text kept") { database { s =>
    import SearchWordsFixtures.{drain,messages,request,worker}
    // The sessions the production worker publishes come first: it takes every waiting job. Held pieces: it publishes
    // 130 messages as a root and 70 appended ones incrementally; the first 130 pieces stay the root's rows, inside a
    // segment of the new version's lineage.
    val steady=worker(s.postgres,s.config,false)
    val grown=s.postgres.ingest("a",request(messages(130,"needle thread grown"),None,0)).sessionId
    drain(steady)
    val root=published(s,grown)
    s.postgres.ingest("a",request(messages(200,"needle thread grown"),Some(s.postgres.headSnapshot("a",grown).source),1))
    drain(steady)
    assertNotEquals(published(s,grown),root)
    val held=searchRows(s,root)
    assertEquals((held>=100,held+searchRows(s,published(s,grown))),(true,200),"the first pieces are the root's rows, the appended ones the new generation's")
    // Superseded pieces: every appended window changes the summary of the one passage, so the incremental publication
    // writes every piece again; the retirement of the origin's search rows is refused, as a crash after the switch
    // leaves them to the maintenance pass. They are rows of an origin of the lineage outside the version's segments.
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
    assertEquals((searchRows(s,origin),searchRows(s,published(s,rewritten)),count(s,"SELECT count(*) FROM ch_search_retirements WHERE origin=?",origin)),(130,200,1),"the superseded pieces wait for the retirement")
    // Reader a's sessions that a publication of the fixture's own publishes as a root.
    val (plain,plainRequest)=publish(s,"a","plain","main",20,0.3)
    val (rare,_)=publish(s,"a","rare","rare",10,1.0)
    // A replaced generation: the second revision is published as a root by the publication alone, without the
    // retirement that follows it (ArchiveWordSearchTest's device), so the first one's rows wait for it.
    val (again,againRequest)=publish(s,"a","again","main",10,0.2)
    val replaced=published(s,again)
    val later=snapshot("again","main",List.tabulate(10)(index => s"needle thread again later $index")).copy(source=againRequest.source,expectedRevision=1)
    s.postgres.ingest("a",later)
    val taken=claim(s,"a",again)
    assert(s.postgres.publishProblems(taken,ProblemsPublication.rows(TestPublications.from(taken,pieces(again,later,0.5)))))
    assertNotEquals(published(s,again),replaced)
    assertEquals((searchRows(s,replaced),count(s,"SELECT count(*) FROM ch_generation_retirements WHERE generation=?",replaced)),(10,1),"the replaced pieces wait for the retirement")
    // Owner b's sessions, which reader a reads through a group; owner c's, which it may not read, the nearest of all.
    val (shared,_)=publish(s,"b","shared","main",20,0.25)
    val (sharedRare,_)=publish(s,"b","shared rare","rare",10,0.9)
    s.share("b","a")
    // A first publication that stopped between two statements of its search rows (SearchWordsStorageTest's device):
    // rows of a session of the corpus whose `published` is NULL. The last publication of the fixture: its job waits.
    val unpublished=s.postgres.ingest("b",request(messages(600,"needle thread unpublished"),None,0)).sessionId
    s.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION ch_test_stop() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF (SELECT ordinal FROM ch_chunks ch WHERE ch.id=NEW.id)>=500 THEN RAISE EXCEPTION 'stopped'; END IF; RETURN NEW; END $$")
      Sql.exec(c,"CREATE TRIGGER ch_test_stop BEFORE INSERT ON ch_search_chunks FOR EACH ROW EXECUTE FUNCTION ch_test_stop()")
    }
    try assert(steady.once.unsafeRunSync()) finally s.db.transaction(c => Sql.exec(c,"DROP FUNCTION ch_test_stop() CASCADE"))
    assertEquals(s.db.transaction(c => Sql.one(c,"SELECT (SELECT published IS NULL FROM ch_sources WHERE id=?),(SELECT count(*) FROM ch_search_chunks WHERE session_id=?)",unpublished,unpublished)(r => (r.getBoolean(1),r.getInt(2)))),
      Some((true,500)),"the rows of a session without a published generation")
    val (unread,_)=publish(s,"c","unread","main",40,0.002)
    // Last, what no worker may take: a head revision after a publication, and a head without a publication.
    s.postgres.ingest("a",snapshot("plain later","main",List("needle thread later")).copy(source=plainRequest.source,expectedRevision=1))
    val head=s.postgres.ingest("a",snapshot("head","main",List("needle thread head"))).sessionId
    assertEquals(count(s,"SELECT count(*) FROM ch_sources s WHERE (s.id=? AND s.published IS NULL) OR (s.id=? AND s.revision=2 AND (SELECT g.revision FROM ch_generations g WHERE g.id=s.published)=1)",head,plain),2)
    s.db.transaction(c => Sql.exec(c,"ANALYZE"))
    val all=count(s,"SELECT count(*) FROM ch_search_chunks")

    val expressions=List("mode:semantic needle","needle","needle AND thread","needle OR thread","project:main needle","mode:semantic project:rare needle AND thread","NOT project:main needle",
      "user:b mode:semantic needle","tag:wordtag needle","project:main user:a needle AND thread")
    val (relation,vectorIndex)=access(s)
    val indexed=List(("Index Scan",vectorIndex))
    /** The legs of `expression` for `reader` by the previous text, after they were found equal to the product's, and
      * the pages equal. Both texts read every leg through the vector index: rows that differed would differ by the
      * tests, not by what an approximate index reaches. */
    def compared(reader: String,expression: String): List[LegRow] = {
      val (parsed,sql)=statement(s,reader,expression)
      val legs=parsed.textOperands.size
      val old=previous(sql,legs)
      IndexedRead.transaction(s.db) { c =>
        configure(c,parsed)
        assertEquals((legScans(c,old,legs,relation),legScans(c,sql,legs,relation)),(List.fill(legs)(indexed),List.fill(legs)(indexed)),s"$reader: $expression")
        val before=legRows(c,old,legs)
        assertEquals(legRows(c,sql,legs),before,s"$reader: $expression")
        assertEquals(pageRows(c,sql),pageRows(c,old),s"$reader: $expression")
        before
      }
    }
    def sessions(rows: List[LegRow]): Set[UUID] = rows.map(_.session).toSet
    def generations(rows: List[LegRow]): Set[UUID] = rows.map(_.generation).toSet

    // The owners' indexing on.
    val on=(for(reader <- List("a","b","c"); expression <- expressions) yield (reader,expression) -> compared(reader,expression)).toMap
    // What the comparison compared, by the previous text. Reader a's semantic leg: the pieces of the published
    // generations of its sessions and of the group's, the held ones among them; no replaced or superseded row, none
    // of the session without a published generation and none of the session it may not read.
    val leg=on(("a","mode:semantic needle"))
    assertEquals(sessions(leg),Set(plain,rare,again,grown,rewritten,shared,sharedRare))
    assert(generations(leg).contains(root) && !generations(leg).contains(replaced) && !generations(leg).contains(origin),"held, replaced and superseded pieces")
    // Fewer rows pass than the index returns, for every reader: fewer than are stored and than a leg's window holds.
    assert(on.values.forall(rows => rows.count(_.operand==0)<math.min(all,SearchPolicy.candidatesPerLeg)))
    // Two legs of two vectors: the first is the semantic search's, the second holds rows of the same sessions at other
    // distances (which of them a scan of the vector index reaches from another vector is the index's matter).
    val two=on(("a","needle AND thread"))
    val other=two.filter(_.operand==1)
    assertEquals(two.filter(_.operand==0),leg)
    assertEquals((sessions(other),other.map(_.id).toSet.subsetOf(leg.map(_.id).toSet)),(sessions(leg),true))
    assertNotEquals(other.map(row => row.id -> row.distance).toSet,leg.map(row => row.id -> row.distance).toSet)
    // The restrictions, with their arguments, each alone and two beside two operands.
    assertEquals(sessions(on(("a","project:main needle"))),Set(plain,again,shared))
    assertEquals(sessions(on(("a","mode:semantic project:rare needle AND thread"))),Set(rare,sharedRare))
    assertEquals(sessions(on(("a","NOT project:main needle"))),Set(rare,grown,rewritten,sharedRare))
    assertEquals(sessions(on(("a","user:b mode:semantic needle"))),Set(shared,sharedRare))
    assertEquals(sessions(on(("a","tag:wordtag needle"))),Set(grown,rewritten))
    assertEquals(sessions(on(("a","project:main user:a needle AND thread"))),Set(plain,again))
    // The other readers: the group's other member reads the same sessions, the owner outside it its own alone.
    assertEquals((sessions(on(("b","mode:semantic needle"))),sessions(on(("c","mode:semantic needle")))),(sessions(leg),Set(unread)))

    // Owner b's indexing off: its sessions stay in the corpus of every reader of the group, and no row of them passes.
    s.chooseIndexing("b",false)
    val off=(for(reader <- List("a","b","c"); expression <- expressions) yield (reader,expression) -> compared(reader,expression)).toMap
    assertEquals(searchRows(s,published(s,shared)),20,"the rows of the owner whose indexing is off are stored")
    assertEquals((sessions(off(("a","mode:semantic needle"))),sessions(off(("b","mode:semantic needle"))),sessions(off(("c","mode:semantic needle")))),
      (Set(plain,rare,again,grown,rewritten),Set(plain,rare,again,grown,rewritten),Set(unread)))
    assertEquals((sessions(off(("a","user:b mode:semantic needle"))),sessions(off(("a","project:main needle")))),(Set.empty[UUID],Set(plain,again)))
      }}
}
class SemanticLegCorpusTest extends SemanticLegCorpusCases(SpaceForm.Text)
class SemanticLegCorpusPieceTest extends SemanticLegCorpusCases(SpaceForm.Piece)
