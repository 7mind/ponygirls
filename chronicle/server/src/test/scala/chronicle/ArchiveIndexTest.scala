package chronicle

import chronicle.api.*
import io.circe.Json
import java.util.{Base64,UUID}
import java.nio.charset.StandardCharsets.UTF_8

/** What only PostgreSQL has of the archive index: the SQL twins of two predicates, corpora written by SQL beyond the
  * candidate bound, and the plans of its statements. The cases that assert what the port fixes (fields, text
  * operands, column orders, cursors and their anchors, provenance) run on both stores in ArchiveIndexContract. */
/** The cases of the Archive index over rows written by SQL, on a store whose configured embedding space is registered in `form`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26): once for each form. */
abstract class ArchiveIndexSqlCases(form: SpaceForm) extends munit.FunSuite {
  private def database(f: (Config,Database,PostgresArchive,PostgresArchiveIndex) => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val config=Fixtures.config(); val db=Fixtures.database(config,IndexProfileCatalog.current(config)); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    PostgresAdapter.formed(db,config,form)
    val archive=new PostgresArchive(db,config)
    try f(config,db,archive,new PostgresArchiveIndex(db,archive,config)) finally { try PostgresAdapter.unformed(db,config,form) finally db.close() }
  }
  private def snapshot(texts: List[String]): IngestRequest = {
    val original=Fixtures.snapshot()
    val messages=texts.zipWithIndex.map { case (text,index) => Message(s"m$index",None,"user",text,None,index) }
    val raw=messages.map(message => Json.obj("id"->Json.fromString(message.id),"text"->Json.fromString(message.text)).noSpaces).mkString("","\n","\n")
    original.copy(metadata=original.metadata.copy(title="archive row",tags=Nil),messages=messages,files=List(RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  private def query(expression: String,sort: ArchiveSort,direction: SortDirection,cursor: Option[String],limit: Int): ArchiveQuery = ArchiveQuery(expression,sort,direction,cursor,limit,false)
  private def browse(index: ArchiveIndex,reader: String,q: ArchiveQuery): ArchiveResult = {
    val parsed=ArchiveExpression.parse(q.expression)
    val vectors=if(parsed.mode==SearchMode.Lexical) Nil else parsed.textOperands.map(text => ArchiveVector(text,List(1.0,0.0,0.0)))
    index.browse(reader,q,parsed,vectors)
  }
  private def all(index: ArchiveIndex,expression: String,sort: ArchiveSort,direction: SortDirection,limit: Int): List[ArchiveRow] = {
    var cursor=Option.empty[String]
    val values=List.newBuilder[ArchiveRow]
    var more=true
    while(more) {
      val page=browse(index,"a",query(expression,sort,direction,cursor,limit))
      values++=page.rows; cursor=page.nextCursor; more=cursor.nonEmpty
    }
    values.result()
  }
  // PostgreSQL-only: the SQL twin of AgentKind.classify over a stored source without the key, which no ingest writes.
  // The predicate's meaning over the heads a reader sees is ArchiveIndexContract's.
  test("BG GoodCommunication specified: the agent predicate's SQL classifies a source without a subagentId key as main") { database { (config,db,archive,index) =>
    val base=snapshot(List("agent needle"))
    val missing=archive.ingest("a",base.copy(source=base.source.copy(format=SourceFormat.Claude,subagentId=None)))
    db.transaction { c =>
      val sql=AgentKind.sql("source",AgentKind.Main)
      val classified=Sql.one(c,s"SELECT $sql FROM (SELECT source-'subagentId' AS source FROM ch_revision_info WHERE session_id=?) candidate",missing.sessionId)(_.getBoolean(1)).get
      assert(classified)
    }
  }}
  // PostgreSQL-only: the SQL twin of RecordedYoloProfile.fromRootId over the shared cases. The predicate's meaning over
  // the heads a reader sees is ArchiveIndexContract's.
  test("BG GoodCommunication specified: the recorded yolo profile's SQL derives the profile of every shared case") { database { (config,db,archive,index) =>
    RecordedYoloProfileTest.cases.filterNot(_.rootId.contains('\u0000')).foreach { fixture =>
      db.transaction { c =>
        val source=io.circe.Json.obj("discoveryRootId"->io.circe.Json.fromString(fixture.rootId))
        val actual=Sql.one(c,s"SELECT ${RecordedYoloProfile.sql("source")} FROM (SELECT ?::jsonb AS source) candidate",source.noSpaces)(r => Option(r.getString(1))).get
        assertEquals(actual,fixture.profile,fixture.rootId)
      }
    }
  }}

  private def seed(config: Config,db: Database,size: Int,published: Boolean): Unit = {
    val request=snapshot(List("needlealpha")); val snapshotJson=Wire.encode(IngestRequest.codecJson,request).noSpaces
    val messageJson=Wire.encode(Message.codecJson,request.messages.head).noSpaces
    val chunk=Wire.encode(Chunk.codecJson,Fragments.split(request.messages).head).noSpaces
    db.transaction { c =>
      Sql.exec(c,s"CREATE TEMP TABLE fixture AS SELECT i,md5('archive-source'||i)::uuid AS sid,md5('archive-generation'||i)::uuid AS gid,md5('archive-chunk'||i)::uuid AS cid FROM generate_series(1,$size)i")
      Sql.exec(c,"INSERT INTO ch_sources(id,owner,source_key,revision) SELECT sid,'a',i::text,1 FROM fixture")
      Sql.exec(c,"INSERT INTO ch_revisions SELECT sid,1,?::jsonb FROM fixture",snapshotJson)
      Sql.exec(c,"INSERT INTO ch_revision_info SELECT sid,1,?::jsonb,?::jsonb,'Quiescent',false,'2026-01-01T00:00:00Z',1767225600,1,1 FROM fixture",Wire.encode(Metadata.codecJson,request.metadata).noSpaces,Wire.encode(SourceIdentity.codecJson,request.source).noSpaces)
      Sql.exec(c,"INSERT INTO ch_messages SELECT sid,1,0,'m0',?::jsonb FROM fixture",messageJson)
      Sql.exec(c,"INSERT INTO ch_archive_fragments SELECT sid,1,0,'needlealpha' FROM fixture")
      if(published) {
        Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format) SELECT gid,sid,1,?,'ContextAwareProblems' FROM fixture",config.profile)
        Sql.exec(c,"INSERT INTO ch_chunks SELECT cid,gid,?::jsonb || jsonb_build_object('id',cid,'sessionId',sid),to_tsvector('english','needlealpha'),'[1,0,0]'::vector,0 FROM fixture",chunk)
        Sql.exec(c,"INSERT INTO ch_search_chunks SELECT cid,gid,sid,1,?,to_tsvector('english','needlealpha'),'[1,0,0]'::vector FROM fixture",config.profile)
        Sql.exec(c,"UPDATE ch_sources s SET published=f.gid FROM fixture f WHERE s.id=f.sid")
        PostgresAdapter.settled(c,config)
        // On `text` the fixture's pieces are of one text, so one entry of the index has them all, and the case that
        // switches index scans off joins that entry's references to the search rows without an index: without
        // statistics the planner tests every search row once for each reference, and the case's statements ran
        // beyond its time. So the rows written here are analyzed, as a case that reads a plan analyzes its fixture.
        if(form==SpaceForm.Text) Sql.exec(c,"ANALYZE")
      }
    }
    // An autovacuum pass that reads these tables while the transaction above is open records them as "0 rows in N pages";
    // the planner then expects one row from each and joins this suite's 1,105 heads by nested loops, seconds a statement,
    // until the next pass a minute later. A manual ANALYZE after the commit is always the last record: VACUUM and ANALYZE
    // of one table exclude each other, and autovacuum skips a table that is locked.
    db.transaction { c => Sql.exec(c,"ANALYZE"); () }
  }
  // PostgreSQL-only: its 1,105 sources are rows written by SQL, which no port writes that fast.
  test("BG GoodCommunication specified: raw browsing, Lexical literal membership and Hybrid membership by a metadata word remain unbounded beyond ANN1000 over heads that are not published") { database { (config,db,archive,index) =>
    seed(config,db,1105,false)
    val rows=all(index,"",ArchiveSort.LastTimestamp,SortDirection.Desc,100)
    assertEquals(rows.size,1105); assertEquals(rows.map(_.head.id).distinct.size,1105)
    // No head is published: Hybrid finds none by a word of its text and every one by a word of its title.
    val text=browse(index,"a",query("needlealpha",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100))
    assertEquals(text.total,0L); assertEquals(text.annChunkLimitPerOperand,Some(1000)); assertEquals(text.textScope,ArchiveTextScope.BoundedCandidateSets)
    val literal=browse(index,"a",query("mode:lexical needlealpha",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100))
    assertEquals(literal.total,1105L); assertEquals(literal.textScope,ArchiveTextScope.ExactLexical)
    val hybrid=browse(index,"a",query("archive",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100))
    assertEquals(hybrid.total,1105L); assertEquals(hybrid.annChunkLimitPerOperand,Some(1000)); assertEquals(hybrid.textScope,ArchiveTextScope.BoundedCandidateSets)
    val ranked=browse(index,"a",query("archive",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100).copy(preferRelevance=true))
    assertEquals(ranked.total,1105L); assert(ranked.relevanceOrdered)
    assert(ranked.rows.forall(row => row.publishedView.isEmpty && row.matchedView.contains(row.head.view)))
    val complement=browse(index,"a",query("mode:semantic NOT absent",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100))
    assertEquals(complement.total,1105L); assert(complement.rows.forall(_.matchedView.isEmpty))
  }}
  // PostgreSQL-only: its 1,105 publications are rows written by SQL.
  test("specified: Hybrid membership by a word of a published piece is unbounded beyond ANN1000") { database { (config,db,archive,index) =>
    seed(config,db,1105,true)
    // Every session has one piece, all at the operand's vector: a window holds 1,000 of them.
    val semantic=browse(index,"a",query("mode:semantic needlealpha",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100))
    assertEquals(semantic.total,1000L)
    val hybrid=browse(index,"a",query("needlealpha",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100))
    assertEquals(hybrid.total,1105L); assertEquals(hybrid.annChunkLimitPerOperand,Some(1000)); assertEquals(hybrid.textScope,ArchiveTextScope.BoundedCandidateSets)
    assert(hybrid.rows.forall(row => row.publishedView.nonEmpty && row.matchedView==row.publishedView))
    assertEquals(all(index,"needlealpha",ArchiveSort.LastTimestamp,SortDirection.Desc,100).map(_.head.id).distinct.size,1105)
  }}
  // PostgreSQL-only: a corpus written by SQL, planner settings of the connection and the statement's plan.
  test("BG GoodCommunication specified: required metadata-only subtrees restrict candidate SQL before limit under exact scan control; mixed Boolean syntax does not") { database { (config,db,archive,index) =>
    seed(config,db,1100,true)
    val target=snapshot(List("far candidate")).copy(metadata=snapshot(List("unused")).metadata.copy(project=Some("target"),tags=List("keep")))
    val out=archive.ingest("a",target); val claim=archive.claim(Set(config.profile),ClaimScope.AllOwners,300).get
    assert(archive.publish(claim,List(IndexedChunk(Fragments.split(target.messages).head.copy(sessionId=out.sessionId),List(0.0,1.0,0.0)))))
    val separator=if(config.jdbcUrl.contains("?")) "&" else "?"
    val options=java.net.URLEncoder.encode("-c enable_indexscan=off -c enable_bitmapscan=off",java.nio.charset.StandardCharsets.UTF_8)
    val exactConfig=config.copy(jdbcUrl=config.jdbcUrl+separator+"options="+options)
    val exactDb=Fixtures.database(exactConfig,IndexProfileCatalog.current(exactConfig))
    val exactIndex=new PostgresArchiveIndex(exactDb,new PostgresArchive(exactDb,exactConfig),exactConfig)
    def count(body: String): Long = {
      val q=query("mode:semantic ("+body+")",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100)
      val original=browse(exactIndex,"a",q)
      val ranked=browse(exactIndex,"a",q.copy(preferRelevance=true))
      assertEquals(ranked.total,original.total,body)
      List(false,true).foreach { relevance =>
        val selected=q.copy(limit=ArchiveSearchPolicy.maximumPageSize,preferRelevance=relevance)
        val parsed=ArchiveExpression.parse(selected.expression)
        val vectors=parsed.textOperands.map(text => ArchiveVector(text,List(1.0,0.0,0.0)))
        val cards=exactIndex.sourceSearch("a",selected,parsed,SearchTexts.of(selected,parsed).map(text => ArchiveVector(text,List(1.0,0.0,0.0))),ReadBudget.unrestricted)
        ArchiveClauses.route(selected,parsed) match {
          case ClauseRoute.Statements =>
            assertEquals(cards.page,browse(exactIndex,"a",selected),body)
            assertEquals(cards.page.total,ranked.total,body)
          // A search that is answered by clauses: each clause's window is of the sessions that pass the clause's own
          // fields, wherever the fields stand in the expression. Every clause of these bodies has the target project
          // among its fields, so the search finds the one session of that project, also where the list, which
          // restricts a window by the required fields alone, finds none.
          case ClauseRoute.Clauses(clauses) =>
            assertEquals((cards.page.rows.map(_.head.id),cards.page.total),if(clauses.isEmpty) (Nil,0L) else (List(out.sessionId),1L),body)
        }
      }
      ranked.total
    }
    assertEquals(count("project:target (foo OR bar)"),1L)
    assertEquals(count("(project:target AND foo) OR (project:target AND bar)"),0L)
    assertEquals(count("(project:target OR project:missing) NOT tag:spam foo"),1L)
    assertEquals(count("NOT (project:target AND foo)"),1101L)
    assertEquals(count("foo OR NOT foo"),1101L)
    assertEquals(count("foo AND NOT foo"),0L)
    // Candidate fragments of a multi-trigram literal are matched once, in a plan node of their own, before the corpus join; single-key patterns keep their per-session probe.
    def candidateScanFirst(operand: String): Boolean = {
      val literal=query("mode:lexical \""+operand+"\"",ArchiveSort.LastTimestamp,SortDirection.Desc,None,10)
      val statement=exactIndex.statement("a",literal,ArchiveExpression.parse(literal.expression),Nil,None,None)
      val plan=exactDb.transaction(c => Sql.rows(c,"EXPLAIN "+statement.text,statement.args*)(_.getString(1))).map(_.trim)
      plan.zip(plan.drop(1)).exists { case (header,node) => header.startsWith("CTE ") && node.contains("ch_archive_fragments") }
    }
    assert(candidateScanFirst("abcd"),"multi-trigram literal must scan head candidates before the corpus join")
    assert(!candidateScanFirst("aaaa"),"single-trigram literal must keep the per-session probe")
  }}
  // PostgreSQL-only: the plan of the adapter's statement over a poisoned raw row.
  test("Perf GoodCommunication: empty metadata projection does not touch100MiB raw snapshot or message payloads") { database { (config,db,archive,index) =>
    val out=archive.ingest("a",snapshot(List("tiny visible message")))
    // Explicitly poison only the owned raw fixture, retaining the thin projected read surface.
    db.transaction { c =>
      Sql.exec(c,"ALTER TABLE ch_revisions DISABLE TRIGGER ch_immutable_revision")
      Sql.exec(c,"UPDATE ch_revisions SET snapshot=jsonb_set(snapshot,'{files,0,content}',to_jsonb(repeat('r',100*1024*1024))) WHERE session_id=?",out.sessionId)
      Sql.exec(c,"ALTER TABLE ch_revisions ENABLE TRIGGER ch_immutable_revision")
    }
    val q=query("",ArchiveSort.LastTimestamp,SortDirection.Desc,None,100)
    val statement=index.statement("a",q,ArchiveExpression.parse(""),Nil,None,None)
    val plan=db.transaction(c => Sql.rows(c,"EXPLAIN (ANALYZE,BUFFERS) "+statement.text,statement.args*)(_.getString(1)).mkString("\n"))
    println("ARCHIVE100MiB PROJECTION PLAN\n"+plan)
    assert(!plan.contains("ch_revisions"),plan); assert(!plan.contains("ch_messages"),plan); assert(!plan.contains("ch_archive_fragments"),plan)
    assertEquals(browse(index,"a",q).rows.head.head.id,out.sessionId)
  }}
}
class ArchiveIndexTest extends ArchiveIndexSqlCases(SpaceForm.Text)
class ArchiveIndexPieceTest extends ArchiveIndexSqlCases(SpaceForm.Piece)
