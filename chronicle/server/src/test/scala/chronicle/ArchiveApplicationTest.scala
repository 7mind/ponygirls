package chronicle

import chronicle.api.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Clock
import java.util.UUID

/** PostgreSQL-only: every case runs through Application (which operation asks a model, which scope a read needs, what
  * is validated before an embedding), and Application takes an Auth, which is built on Database until the owner's
  * mutations have their port (slice C3c). The archive's own answers are ArchiveIndexContract's on both stores. */
class ArchiveApplicationTest extends munit.FunSuite {
  private final class FailingEmbedder extends Embedder {
    var queries=0
    def query(owner: String,text: String): IO[List[Double]] = IO { queries+=1; throw DomainError("model-http","synthetic unavailable model") }
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("archive must not embed source documents"))
  }
  private def database(f: (Config,Database,PostgresArchive,Application,FailingEmbedder) => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val config=Fixtures.config(); val db=new Database(config,IndexProfileCatalog.current(config)); db.initialize()
    db.transaction { c =>
      Sql.exec(c,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members CASCADE")
      Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
      PostgresAdapter.unregistered(c,config)
    }
    val archive=new PostgresArchive(db,config); val embedder=new FailingEmbedder
    val app=new Application(archive,archive,new PostgresSearch(db,archive,config),embedder,new Auth(db,config),new PostgresEpochs(db),new CollectorProgress(new PostgresCollectorProgressStore(db),Clock.systemUTC()),new PostgresArchiveIndex(db,archive,config),new PostgresActivity(db,Clock.systemUTC()),new PostgresExpressionHintIndex(db,archive,Clock.systemUTC()),ModelFixtures.usage(config))
    try f(config,db,archive,app,embedder) finally db.close()
  }
  private val reader=Identity(UserInfo("a","a",List(Scope.Read)),false,"synthetic")
  private def query(expression: String,cursor: Option[String]): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,cursor,100,false)
  private def call(app: Application,operation: Operation): Result = app.operation(reader,ClientEnvelope(UUID.randomUUID(),operation)).unsafeRunSync()
  test("BG GoodCommunication specified: empty/metadata/mode-only/lexical reads do not invoke any model or require semantic readiness") { database { (config,db,archive,app,embedder) =>
    val receipt=archive.ingest("a",Fixtures.snapshot())
    List("","mode:semantic","project:project","NOT project:missing","mode:lexical PostgreSQL").foreach { expression =>
      val result=call(app,Operation.Archive(query(expression,None))).asInstanceOf[Result.Archive].result
      assertEquals(result.total,1L); assertEquals(result.textScope,ArchiveTextScope.ExactLexical)
    }
    assertEquals(embedder.queries,0)
    val tools=new Mcp(app,new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO])).tools.asArray.get
    List("get_messages","get_chunks").foreach { name =>
      val tool=tools.find(_.hcursor.get[String]("name").contains(name)).get
      assertEquals(tool.hcursor.downField("inputSchema").downField("properties").downField("offset").get[Int]("maximum"),Right(Int.MaxValue))
    }
    val location=call(app,Operation.LocateMessage(receipt.sessionId,ContentView(1,None),"u")).asInstanceOf[Result.LocatedMessage].result
    assertEquals(location.position,0); assertEquals(location.total,1)
    assertEquals(intercept[DomainError](call(app,Operation.GetRaw(receipt.sessionId,Some(1)))).code,"forbidden")
  }}
  test("BG GoodCommunication specified: selected-history find uses Read only and never calls an embedder") { database { (_,_,archive,app,embedder) =>
    val receipt=archive.ingest("a",Fixtures.snapshot()); val view=ContentView(1,None)
    val operation=Operation.SearchSessionMessages(receipt.sessionId,view,"archive",None,100)
    val result=call(app,operation).asInstanceOf[Result.SessionMessageSearch].result
    assertEquals(result,SessionMessageSearchResult(view,List(MessageSearchHit("u",0)),None))
    val locator=call(app,Operation.LocateMessage(receipt.sessionId,view,result.hits.head.messageId)).asInstanceOf[Result.LocatedMessage].result
    assertEquals(locator.position,0)
    val unauthorized=reader.copy(user=reader.user.copy(scopes=Nil))
    assertEquals(intercept[DomainError](app.operation(unauthorized,ClientEnvelope(UUID.randomUUID(),operation)).unsafeRunSync()).code,"forbidden")
    assertEquals(embedder.queries,0)
  }}
  test("BG GoodCommunication specified: validate before embeddings and never silently return metadata when a text model fails") { database { (config,db,archive,app,embedder) =>
    archive.ingest("a",Fixtures.snapshot())
    assertEquals(intercept[DomainError](call(app,Operation.Archive(query("mode:lexical AND text OR project:project",None)))).code,"invalid")
    assertEquals(intercept[DomainError](call(app,Operation.Archive(query("text",Some("invalid-cursor"))))).code,"invalid")
    assertEquals(embedder.queries,0)
    List("project:project OR text","NOT text").foreach { expression =>
      assertEquals(intercept[DomainError](call(app,Operation.Archive(query(expression,None)))).code,"unavailable")
    }
    assertEquals(embedder.queries,2)
  }}
}
