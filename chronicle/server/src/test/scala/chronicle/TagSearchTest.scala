package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** What only PostgreSQL has of the tag catalog: the statements, the isolation and the privileges of the adapter's
  * selection. The ten cases that assert what the port fixes (the pages, the matching rule, the counts, the filters,
  * the live authorization) run on both stores in SearchIndexContract, under the names "tag catalog: ...". */
class TagSearchTest extends munit.FunSuite {
  private val emptyFilter=SearchFilter(None,None,None,None,Nil)
  private def query(text: String,after: Option[String],limit: Int): TagSearchQuery=TagSearchQuery(text,emptyFilter,after,limit,SessionScope.none)
  private def fixture(test: ReadSourceFixture => Unit): Unit=ReadSourceFixture.withFixture(_ => IO.raiseError(new AssertionError("tag catalog must not call a provider")))(test)
  private def index(f: ReadSourceFixture): PostgresSearch = {
    val config=f.config.copy(jdbcUrl=f.probe.url(f.config.jdbcUrl))
    val db=f.database(config)
    new PostgresSearch(db,new PostgresArchive(db,config),config)
  }
  private def publish(f: ReadSourceFixture,owner: String,request: IngestRequest,tags: List[List[String]]): IngestReceipt = {
    val receipt=f.archive.ingest(owner,request)
    val claim=f.archive.claim(f.catalog.knownProfiles,ClaimScope.Owner(owner),300).get
    val chunks=tags.map(values => IndexedChunk(Chunk(UUID.randomUUID(),receipt.sessionId,"synthetic tag source","synthetic",values,Nil,0.0),ProblemPublicationFixtures.vector))
    TestPublications.stored(f.db,claim,chunks)
    receipt
  }
  private def request(tags: List[String]): IngestRequest = {
    val original=Fixtures.snapshot()
    original.copy(metadata=original.metadata.copy(tags=tags))
  }
  private def share(f: ReadSourceFixture): UUID = {
    val group=UUID.randomUUID()
    f.db.transaction { c => Sql.exec(c,"INSERT INTO ch_groups VALUES(?,'a','tag catalog fixture')",group); Sql.exec(c,"INSERT INTO ch_members VALUES(?,'a'),(?,'b')",group,group) }
    group
  }
  private def admission(f: ReadSourceFixture,maximum: Long,after: Long => Unit): ReadBudget =
    ReadBudget.admitted(f.probe.admission(ReadAdmission.limited(maximum).unsafeRunSync(),after))
  private def payloads(f: ReadSourceFixture): List[SourceEvent.Payload]=f.probe.observations.collect { case event: SourceEvent.Payload => event }

  // PostgreSQL-only: a pure conversion of the adapter's SQL bigint counts; no store.
  test("BA specified: count conversion rejects negative or overflowing SQL bigint values without truncation") {
    assertEquals(TagSearchPolicy.count(0L),0); assertEquals(TagSearchPolicy.count(Int.MaxValue.toLong),Int.MaxValue)
    List(-1L,Int.MaxValue.toLong+1,Long.MaxValue).foreach(value => assertEquals(intercept[DomainError](TagSearchPolicy.count(value)).code,"projection"))
  }

  // PostgreSQL-only: asserts that no statement at all was issued (the JDBC probe). That a malformed query is refused
  // before anything is charged is SearchIndexContract's.
  test("BG GoodCommunication: invalid bounds Unicode NUL and structured filters are rejected before any SQL") { fixture { f =>
    val search=index(f); val valid=query("",None,100)
    val malformed=List("\u0000","\ud800","\udc00","a\ud800b")
    val invalid=List(valid.copy(limit=0),valid.copy(limit=101),valid.copy(query="x"*2049))++
      malformed.flatMap(value => List(valid.copy(query=value),valid.copy(afterTag=Some(value)),valid.copy(filter=emptyFilter.copy(project=Some(value))),valid.copy(filter=emptyFilter.copy(gitBranch=Some(value))),valid.copy(filter=emptyFilter.copy(after=Some(value))),valid.copy(filter=emptyFilter.copy(before=Some(value))),valid.copy(filter=emptyFilter.copy(tags=List(value)))))++
      List(valid.copy(filter=emptyFilter.copy(project=Some("x"*257))),valid.copy(filter=emptyFilter.copy(gitBranch=Some("x"*257))),valid.copy(filter=emptyFilter.copy(tags=List("x"*129))),valid.copy(filter=emptyFilter.copy(tags=List.fill(33)("a"))),valid.copy(filter=emptyFilter.copy(after=Some("not a timestamp"))))
    invalid.foreach(q => assertEquals(intercept[DomainError](search.tags("a",q,ReadBudget.admitted(ReadAdmission.limited(1).unsafeRunSync()))).code,"invalid"))
    assertEquals(f.probe.observations,Nil)
  }}

  // PostgreSQL-only: the statements of the adapter's bounded selection (its cursor, no FETCH after a refusal).
  test("WG GoodCommunication: source budget rejects the bounded numeric page before any JDBC JSON or tag payload") { fixture { f =>
    val values=(0 until 100).map(i => f"long-$i%03d-"+("x"*1000)).toList
    publish(f,"a",request(Nil),values.grouped(10).toList)
    val failure=intercept[DomainError](index(f).tags("a",query("",None,100),admission(f,65536L,_ => ())))
    assertEquals(failure.code,"read-budget"); assertEquals(payloads(f),Nil)
    val statements=f.probe.observations.collect { case SourceEvent.Statement(_,sql) => sql }
    assert(statements.exists(_.startsWith("DECLARE ch_mcp_selected_sources")))
    assert(!statements.contains("FETCH FORWARD 100 FROM ch_mcp_selected_sources"))
    assertEquals(f.probe.activeResults.get(),0)
  }}

  // PostgreSQL-only: the order of the driver's events, the cursor's statements and the isolation level. That a change
  // made while the read is charged is not in its answer is SearchIndexContract's ("one state").
  test("WG GoodCommunication: admitted tags use a bounded frozen RR selection before decode and fresh pages see sharing loss") { fixture { f =>
    publish(f,"a",request(List("visible")),List(List("also-visible")))
    val group=share(f); val changed=new AtomicBoolean()
    val budget=admission(f,65536L,_ => if(changed.compareAndSet(false,true)) f.db.transaction(c => Sql.exec(c,"DELETE FROM ch_members WHERE group_id=? AND user_id='b'",group)))
    val search=index(f)
    assertEquals(search.tags("b",query("",None,2),budget),List(Facet("also-visible",1),Facet("visible",1)))
    assert(changed.get()); assertEquals(search.tags("b",query("",None,2)),Nil)
    val events=f.probe.observations
    val consumed=events.indexWhere { case _: SourceEvent.Consumed => true; case _ => false }
    val payload=events.indexWhere { case _: SourceEvent.Payload => true; case _ => false }
    assert(consumed>=0 && payload>consumed)
    assert(events.exists { case SourceEvent.Statement(_,sql) => sql=="FETCH FORWARD 2 FROM ch_mcp_selected_sources"; case _ => false })
    assert(events.exists { case SourceEvent.Statement(_,sql) => sql=="SET LOCAL statement_timeout = '5s'"; case _ => false })
    assert(events.collect { case SourceEvent.Isolation(_,level) => level }.forall(_==Connection.TRANSACTION_REPEATABLE_READ))
    assertEquals(f.probe.activeResults.get(),0)
  }}

  // PostgreSQL-only: a database role and its privileges.
  test("WG GoodCommunication: admitted catalog works with SELECT only and no TEMP privilege") { fixture { f =>
    publish(f,"a",request(List("select-only")),List(Nil))
    val role="tag_catalog_"+UUID.randomUUID().toString.replace("-","")
    val database=f.db.transaction(c => Sql.one(c,"SELECT current_database()")(_.getString(1)).get)
    val identifier="\""+database.replace("\"","\"\"")+"\""
    f.db.transaction { c =>
      Sql.exec(c,s"CREATE ROLE $role LOGIN PASSWORD '${Fixtures.databasePassword}'"); Sql.exec(c,s"REVOKE TEMP ON DATABASE $identifier FROM PUBLIC")
      Sql.exec(c,s"GRANT USAGE ON SCHEMA public TO $role")
      Sql.exec(c,s"GRANT SELECT ON ch_sources,ch_users,ch_members,ch_generations,ch_revision_info,ch_generation_tags,ch_lineage_tags,ch_security_epoch,ponygirls_indexing_preferences TO $role")
    }
    try {
      val config=f.config.copy(databaseUser=role,jdbcUrl=f.probe.url(f.config.jdbcUrl)); val db=f.database(config)
      assertEquals(intercept[StorageFailure](db.transaction(c => Sql.exec(c,"CREATE TEMP TABLE forbidden(i integer)"))).state,Some("42501"))
      val search=new PostgresSearch(db,new PostgresArchive(db,config),config)
      assertEquals(search.tags("a",query("",None,100),admission(f,65536L,_ => ())),List(Facet("select-only",1)))
      assert(!f.probe.observations.exists { case SourceEvent.Statement(_,sql) => List("INSERT","UPDATE","DELETE").exists(sql.startsWith); case _ => false })
    } finally f.db.transaction { c => Sql.exec(c,s"GRANT TEMP ON DATABASE $identifier TO PUBLIC"); Sql.exec(c,s"DROP OWNED BY $role"); Sql.exec(c,s"DROP ROLE $role") }
  }}
}
