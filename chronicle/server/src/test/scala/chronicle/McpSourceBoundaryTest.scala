package chronicle

import chronicle.api.*
import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}

class McpSourceBoundaryTest extends munit.FunSuite {
  private val maximum=64L*1024
  private val vector=ProblemPublicationFixtures.vector
  private def string(value: String): Json=Json.fromString(value)
  private def args(id: UUID): Json=Json.obj("sessionId"->string(id.toString))
  private def query(mode: String): Json=Json.obj("query"->string("archive"),"mode"->string(mode))
  private def admission(f: ReadSourceFixture,after: Long => Unit): ReadAdmission=f.probe.admission(ReadAdmission.limited(maximum).unsafeRunSync(),after)
  private def seed(f: ReadSourceFixture): IngestReceipt=f.publish(Fixtures.snapshot(),"archive synthetic","archive",Nil,Nil)
  private def payloads(f: ReadSourceFixture): List[SourceEvent.Payload]=f.probe.observations.collect { case value: SourceEvent.Payload => value }
  private def authority(f: ReadSourceFixture,user: String): (Auth,Identity,McpRunAccess) = {
    val auth=new Auth(f.db,f.config); val identity=auth.browser(Fixtures.signIn(auth,LoginRequest(user,"synthetic"))._2)
    val authorization=new PostgresRunAuthorization(f.db,auth); val stamp=authorization.capture(identity).unsafeRunSync()
    (auth,identity,new McpRunAccess { def fresh: IO[Identity]=authorization.verify(stamp) })
  }
  /** Whether a statement is of the sequence of a search by meaning without a filter and a scope, by the product's
    * own texts: the lock statement, the count of the reader's admitted pieces, or a statement with a leg. */
  private def ofSearch(f: ReadSourceFixture): String => Boolean = {
    val count=new PieceRetrieval(f.config,SemanticLegBudget.production,LexicalRanking.production)
      .count(new PostgresSearch(f.db,f.archive,f.config).admitted("a",SearchFilter(None,None,None,None,Nil),None),PostgresAdapter.stored(f.db,f.config)).sql
    sql => sql==PostgresSearch.pieceLocks || sql==count || sql.contains(leg)
  }
  /** What every statement with a leg of a search by meaning holds, and no other statement of one. */
  private val leg="ann AS MATERIALIZED("
  test("BG GoodCommunication: admitted semantic and hybrid read the actual deployment guard and one frozen scalar page") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
    seed(f)
    List("semantic","hybrid").foreach { mode =>
      val result=f.tools.invoke(f.access,"search_sessions",query(mode),admission(f,_ => ())).unsafeRunSync()
      assertEquals(result.hcursor.get[Boolean]("isError").toOption,Some(false))
    }
    val statements=f.probe.observations.collect { case SourceEvent.Query(sql,columns) if sql.contains(leg) => columns.toSet }
    assertEquals(statements,List.fill(2)(Set("total","ann_rows","id","generation","session_id","revision","score")))
    assert(payloads(f).exists(_.column=="descriptor"))
  }}
  List("descriptor","profile").foreach { field =>
    test(s"WG GoodCommunication: huge deployment $field is preflighted before the authoritative guard fetches any text") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
      val selected=if(field=="descriptor") f.config.copy(embedding=f.config.embedding.copy(documentPrefix="\u0080"*50000)) else f.config
      if(field=="descriptor") {
        // Registered as a start of an earlier release left it: a declared identity outside an embedding manifest's bounds
        // (a prefix of 50,000 characters of U+0080) is refused where the configuration is read, and no start records one.
        f.db.transaction(c => PostgresAdapter.registered(c,IndexProfileCatalog.current(selected),SpaceForm.Piece))
        f.db.transaction(c => Sql.exec(c,"UPDATE ch_owner_targets SET profile=? WHERE owner='a'",selected.profile))
      } else f.db.transaction(c => Sql.exec(c,"UPDATE ch_owner_targets SET profile=? WHERE owner='a'","opaque"*20000))
      val tools=new LiveMcpRunTools(new Mcp(f.application(selected),new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO])))
      val searching=ofSearch(f)
      assertEquals(intercept[DomainError](tools.invoke(f.access,"search_sessions",query("semantic"),admission(f,_ => ())).unsafeRunSync()).code,"read-budget")
      assertEquals(payloads(f),Nil)
      assert(!f.probe.observations.exists { case SourceEvent.Statement(_,sql) => searching(sql); case _ => false })
    }}
  }
  test("BG GoodCommunication: real sharing revocation while query embedding awaits denies before any source database statement") {
    val entered=Deferred[IO,Unit].unsafeRunSync(); val release=Deferred[IO,Unit].unsafeRunSync()
    ReadSourceFixture.withFixture(_ => entered.complete(()).void *> release.get.as(vector)) { f =>
      seed(f); val group=UUID.randomUUID()
      f.db.transaction { c => Sql.exec(c,"INSERT INTO ch_groups VALUES(?,'a','synthetic')",group); Sql.exec(c,"INSERT INTO ch_members VALUES(?,'a'),(?,'b')",group,group) }
      val (_,_,access)=authority(f,"b")
      val result=(for {
        fiber <- f.tools.invoke(access,"search_sessions",query("semantic"),admission(f,_ => ())).start
        _ <- entered.get.timeout(3.seconds)
        _ <- IO.blocking(f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_members WHERE group_id=? AND user_id='b'",group)))
        _ <- release.complete(())
        result <- fiber.joinWithNever.attempt
      } yield result).unsafeRunSync()
      assertEquals(result.swap.toOption.map(_.asInstanceOf[DomainError].code),Some("authorization-changed"))
      assertEquals(f.probe.observations,Nil)
    }
  }
  private def choose(f: ReadSourceFixture,choice: IndexingChoice): Unit = f.db.transaction { c =>
    IndexingPreferenceSql.store(c,IndexingService.Chronicle,f.config.indexingPolicy).setChoice("a",choice)
    ()
  }
  private def toolResult(value: Json): Result = Wire.decode(Result.codecJson,Wire.parse(value.hcursor.downField("content").downN(0).get[String]("text").toOption.get))
  test("Blackbox GoodCommunication: MCP indexing opt-out hides old pins and oversized generated payloads before preflight or count") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
    val receipt=f.publish(Fixtures.snapshot(),"archive","synthetic"*10000,Nil,Nil)
    val view=f.archive.session("a",receipt.sessionId).view
    val source=args(receipt.sessionId)
    val pin=source.mapObject(_.add("revision",Json.fromInt(view.revision)).add("generationId",string(view.generationId.get.toString)))
    def invoke(name: String,arguments: Json): Result = toolResult(f.tools.invoke(f.access,name,arguments,admission(f,_ => ())).unsafeRunSync())
    assertEquals(intercept[DomainError](invoke("get_chunks",source)).code,"read-budget")
    choose(f,IndexingChoice.Disable)
    try {
      val before=f.probe.observations.size
      val session=invoke("get_session",source).asInstanceOf[Result.Session].result
      assertEquals(session.session.view,ContentView(1,None)); assertEquals(session.session.indexedRevision,None); assertEquals(session.chunks,Nil)
      val chunks=invoke("get_chunks",source).asInstanceOf[Result.Chunks].result
      assertEquals(chunks.total,0); assertEquals(chunks.chunks,Nil)
      assertEquals(invoke("search_sessions",query("semantic")).asInstanceOf[Result.Search].result.total,0)
      for(name <- List("get_session","get_messages","get_chunks")) assertEquals(intercept[DomainError](invoke(name,pin)).code,"indexed-view-disabled")
      val hidden=f.probe.observations.drop(before)
      assert(!hidden.exists { case SourceEvent.Statement(_,sql) => sql.contains("JOIN ch_chunks ch") || sql.contains("SELECT count(*) FROM ch_chunks") || sql.contains("SELECT id,value FROM ch_chunks"); case _ => false })
    } finally choose(f,IndexingChoice.Inherit)
  }}
  test("Blackbox GoodCommunication: opt-out during a bounded read prevents delivery of materialized search results") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
    seed(f)
    val fired=new AtomicBoolean()
    val counted=admission(f,_ => if(fired.compareAndSet(false,true)) choose(f,IndexingChoice.Disable))
    try {
      val error=intercept[DomainError](f.tools.invoke(f.access,"search_sessions",query("lexical"),counted).unsafeRunSync())
      assert(fired.get()); assertEquals((error.code,error.detail),("unavailable","indexing policy changed during read; retry the request"))
      assert(payloads(f).exists(_.column=="value"),"the SQL snapshot saw the old hit; expiration is at the result boundary")
      val fresh=toolResult(f.tools.invoke(f.access,"search_sessions",query("lexical"),admission(f,_ => ())).unsafeRunSync())
      assertEquals(fresh.asInstanceOf[Result.Search].result.total,0)
    } finally choose(f,IndexingChoice.Inherit)
  }}
  test("Blackbox GoodCommunication: a semantic query already embedding still reads current indexing policy") {
    val entered=Deferred[IO,Unit].unsafeRunSync(); val release=Deferred[IO,Unit].unsafeRunSync()
    ReadSourceFixture.withFixture(_ => entered.complete(()).void *> release.get.as(vector)) { f =>
      seed(f)
      try {
        val result=(for {
          fiber <- f.tools.invoke(f.access,"search_sessions",query("semantic"),admission(f,_ => ())).start
          _ <- entered.get.timeout(3.seconds)
          _ <- IO.blocking(choose(f,IndexingChoice.Disable))
          _ <- release.complete(())
          result <- fiber.joinWithNever
        } yield result).unsafeRunSync()
        assertEquals(toolResult(result).asInstanceOf[Result.Search].result.total,0)
      } finally choose(f,IndexingChoice.Inherit)
    }
  }
  test("BG GoodCommunication: logout after numeric admission cannot deliver an already-running bounded source read") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
    val receipt=f.archive.ingest("a",Fixtures.snapshot()); val (auth,identity,access)=authority(f,"a"); val fired=new AtomicBoolean()
    val counted=admission(f,bytes => if(bytes>100 && fired.compareAndSet(false,true)) auth.logout(identity))
    val result=f.tools.invoke(access,"get_messages",args(receipt.sessionId),counted).attempt.unsafeRunSync()
    assert(fired.get()); assert(payloads(f).nonEmpty)
    assert(result.swap.toOption.exists { case d: DomainError => Set("unauthorized","authorization-changed")(d.code); case _ => false })
  }}
  List("sharing","tombstone","purge","append").foreach { change =>
    test(s"BG GoodCommunication: late $change between preflight and fetch keeps one RR snapshot, then fresh reads observe the change") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
      val original=Fixtures.snapshot(); val receipt=f.archive.ingest("a",original); val group=UUID.randomUUID()
      f.db.transaction { c => Sql.exec(c,"INSERT INTO ch_groups VALUES(?,'a','synthetic')",group); Sql.exec(c,"INSERT INTO ch_members VALUES(?,'a'),(?,'b')",group,group) }
      val selected=f.config.copy(jdbcUrl=f.probe.url(f.config.jdbcUrl)); val reader=new PostgresArchive(f.database(selected),selected)
      val fired=new AtomicBoolean(); val who=if(change=="sharing") "b" else "a"
      val counted=admission(f,bytes => if(bytes>100 && fired.compareAndSet(false,true)) {
        change match {
          case "sharing" => f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_members WHERE group_id=? AND user_id='b'",group))
          case "tombstone" => f.db.transaction(c => Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id=?",receipt.sessionId))
          case "purge" => val (auth,identity,_)=authority(f,"a"); auth.mutate(identity,ClientEnvelope(UUID.randomUUID(),Operation.Purge(receipt.sessionId)))
          case "append" => f.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=original.metadata.copy(title="new head")))
        }
        ()
      })
      val result=reader.messages(who,receipt.sessionId,0,100,None,ReadBudget.admitted(counted))
      assert(fired.get()); assertEquals(result.messages,original.messages); assertEquals(result.view,ContentView(1,None))
      if(change=="append") assertEquals(reader.messages(who,receipt.sessionId,0,100,None).view,ContentView(2,None))
      else assertEquals(intercept[DomainError](reader.messages(who,receipt.sessionId,0,100,None)).code,"not-found")
      assert(f.probe.observations.collect { case SourceEvent.Isolation(_,level) => level }.forall(_==Connection.TRANSACTION_REPEATABLE_READ))
    }}
  }
  test("BG GoodCommunication: facet selections cap each field at 100, retain published metadata/order and deduplicate metadata/generated tags") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
    val originals=(0 until 160).map { index =>
      val original=Fixtures.snapshot(); val tag=f"t$index%03d"
      val request=original.copy(metadata=original.metadata.copy(project=Some(f"p$index%03d"),gitBranch=Some(f"b$index%03d"),tags=List("common",tag)))
      val receipt=f.publish(request,"archive","archive",List("common",tag),Nil)
      (request,receipt)
    }
    val original=originals.head._1
    f.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=original.metadata.copy(project=Some("unpublished"))))
    val privateRequest=Fixtures.snapshot().copy(metadata=original.metadata.copy(project=Some("AAA-private")))
    val other=f.archive.ingest("b",privateRequest); val claim=f.archive.claim(f.catalog.knownProfiles,ClaimScope.Owner("b"),300).get
    TestPublications.stored(f.db,claim,List(IndexedChunk(Chunk(UUID.randomUUID(),other.sessionId,"archive","archive",List("private"),Nil,0.0),vector)))
    val result=f.tools.invoke(f.access,"list_facets",Json.obj(),admission(f,_ => ())).unsafeRunSync()
    val content=result.hcursor.downField("content").downN(0).get[String]("text").toOption.get
    val facets=Wire.decode(Result.codecJson,Wire.parse(content)).asInstanceOf[Result.Facets].result
    assertEquals(facets.projects,(0 until 100).map(i => Facet(f"p$i%03d",1)).toList)
    assertEquals(facets.branches,(0 until 100).map(i => Facet(f"b$i%03d",1)).toList)
    assertEquals(facets.tags,Facet("common",160)::(0 until 99).map(i => Facet(f"t$i%03d",1)).toList)
    val events=f.probe.observations
    val consume=events.indexWhere { case _: SourceEvent.Consumed => true; case _ => false }
    val payload=events.indexWhere { case SourceEvent.Query(sql,_) => sql=="FETCH FORWARD 300 FROM ch_mcp_selected_sources"; case _ => false }
    assert(consume>=0 && payload>consume)
    assertEquals(payloads(f).size,300)
  }}
  test("WG GoodCommunication: all eight tools work with a SELECT-only role that is explicitly denied TEMP privilege") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
    val receipt=seed(f); val role="mcp_source_"+UUID.randomUUID().toString.replace("-","")
    val database=f.db.transaction(c => Sql.one(c,"SELECT current_database()")(_.getString(1)).get)
    val databaseIdentifier="\""+database.replace("\"","\"\"")+"\""
    f.db.transaction { c =>
      Sql.exec(c,s"CREATE ROLE $role LOGIN PASSWORD '${Fixtures.databasePassword}'")
      Sql.exec(c,s"REVOKE TEMP ON DATABASE $databaseIdentifier FROM PUBLIC")
      Sql.exec(c,s"GRANT USAGE ON SCHEMA public TO $role")
      Sql.exec(c,s"GRANT SELECT ON ch_sources,ch_users,ch_members,ch_generations,ch_staged_generations,ch_revision_info,ch_messages,ch_epoch_messages,ch_chunks,ch_generation_tags,ch_lineage_tags,ch_lineage_segments,ch_generation_lineage,ch_search_chunks,ch_search_words,ch_jobs,ch_owner_targets,ch_index_profiles,ch_embedding_spaces,ch_security_epoch,ponygirls_indexing_preferences TO $role")
      Sql.exec(c,s"GRANT SELECT(session_id,revision,epoch,message_count,raw_bytes) ON ch_revisions TO $role")
      // A search by meaning of a space of the form text reads the space's two tables (SV.R9 to SV.R14): a role that
      // serves the read tools has SELECT on them, as on the search rows.
      PostgresAdapter.stored(f.db,f.config) match {
        case StoredVector.Piece => ()
        case text: StoredVector.Text => Sql.exec(c,s"GRANT SELECT ON ${text.vectors},${text.pieces} TO $role"); ()
      }
    }
    try {
      val denied=f.database(f.config.copy(databaseUser=role))
      assertEquals(intercept[StorageFailure](denied.transaction(c => Sql.exec(c,"CREATE TEMP TABLE forbidden(i integer)"))).state,Some("42501"))
      val tools=new LiveMcpRunTools(new Mcp(f.application(f.config.copy(databaseUser=role)),new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO])))
      List("get_session"->args(receipt.sessionId),"get_chunks"->args(receipt.sessionId),"get_messages"->args(receipt.sessionId),"list_facets"->Json.obj(),"search_tags"->Json.obj("query"->string("")),
        "search_sessions"->query("semantic"),"related_sessions"->args(receipt.sessionId),"ingest_status"->Json.obj(),"whoami"->Json.obj()).foreach { (name,arguments) =>
        val result=tools.invoke(f.access,name,arguments,admission(f,_ => ())).unsafeRunSync()
        assertEquals(result.hcursor.get[Boolean]("isError").toOption,Some(false))
      }
      assert(!f.probe.observations.exists { case SourceEvent.Statement(_,sql) => sql.startsWith("CREATE") || sql.startsWith("INSERT") || sql.startsWith("UPDATE") || sql.startsWith("DELETE"); case _ => false })
    } finally f.db.transaction { c => Sql.exec(c,s"GRANT TEMP ON DATABASE $databaseIdentifier TO PUBLIC"); Sql.exec(c,s"DROP OWNED BY $role"); Sql.exec(c,s"DROP ROLE $role") }
  }}
  test("WG GoodCommunication: admitted SQL deadline cancels a controlled numeric preflight delay without changing model policy") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
    // Replaces the legacy message table by a delaying view: pinned to the legacy layout.
    val receipt=new PostgresArchive(f.db,f.config,RevisionLayoutPolicy.Legacy).ingest("a",Fixtures.snapshot())
    f.db.transaction { c =>
      Sql.exec(c,"ALTER TABLE ch_messages RENAME TO ch_test_source_messages")
      Sql.exec(c,"CREATE VIEW ch_messages AS SELECT session_id,revision,position,message_id,value || jsonb_build_object('delayed',(SELECT pg_sleep(8))) AS value FROM ch_test_source_messages")
    }
    try {
      val before=System.nanoTime()
      val error=intercept[StorageFailure](f.tools.invoke(f.access,"get_messages",args(receipt.sessionId),admission(f,_ => ())).unsafeRunSync())
      val elapsed=(System.nanoTime()-before).nanos
      assertEquals((error.failureClass,error.state),(StorageFailureClass.DeadlineExceeded,Some("57014"))); assert(elapsed>=4.seconds && elapsed<12.seconds)
      assertEquals(payloads(f),Nil)
      assert(f.probe.observations.exists { case SourceEvent.Statement(_,sql) => sql=="SET LOCAL statement_timeout = '5s'"; case _ => false })
    } finally f.db.transaction { c => Sql.exec(c,"DROP VIEW ch_messages"); Sql.exec(c,"ALTER TABLE ch_test_source_messages RENAME TO ch_messages") }
  }}
  test("BG GoodCommunication: ordinary public MCP source reads evaluate no numeric admission, cursor, or local SQL deadline") { ReadSourceFixture.withFixture(_ => IO.pure(vector)) { f =>
    val receipt=seed(f)
    List("get_session"->args(receipt.sessionId),"get_chunks"->args(receipt.sessionId),"get_messages"->args(receipt.sessionId),"list_facets"->Json.obj(),"search_tags"->Json.obj("query"->string("")),
      "search_sessions"->query("semantic"),"related_sessions"->args(receipt.sessionId),"ingest_status"->Json.obj(),"whoami"->Json.obj()).foreach { (name,arguments) =>
      val rpc=Json.obj("jsonrpc"->string("2.0"),"id"->Json.fromInt(1),"method"->string("tools/call"),"params"->Json.obj("name"->string(name),"arguments"->arguments))
      val result=f.mcp.handle(f.identity,rpc).unsafeRunSync().get
      assertEquals(result.hcursor.downField("result").get[Boolean]("isError").toOption,Some(false))
    }
    val statements=f.probe.observations.collect { case SourceEvent.Statement(_,sql) => sql }
    // Account every statement, including the fixed shared-runtime reset: executed exactly once before each transaction on
    // its connection, never inside one; ordinary domain reads still add no source-budget or SET LOCAL deadline work.
    val boundaries=f.probe.observations.collect {
      case SourceEvent.Executed(id,sql) if sql==Fixtures.runtimeSetupSql => (id,"reset")
      case SourceEvent.Transaction(id,started) => (id,if(started) "begin" else "end")
    }.groupBy(_._1).values.toList
    assert(boundaries.nonEmpty)
    boundaries.foreach(events => assert(events.map(_._2).grouped(3).forall(_==List("reset","begin","end")),events.toString))
    statements.foreach { sql =>
      if(sql==Fixtures.runtimeSetupSql) assert(sql.contains("current_setting(v.name)"))
      else assert(!sql.contains(" AS source_bytes") && !sql.startsWith("DECLARE") && !sql.startsWith("FETCH") && !sql.contains("statement_timeout"))
    }
    assert(!f.probe.observations.exists { case _: SourceEvent.Consumed => true; case _ => false })
  }}
}
