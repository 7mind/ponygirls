package chronicle

import chronicle.api.*
import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import org.http4s.{Http as _,Message as _,*}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import java.time.Clock
import java.util.UUID
import ponygirls.storage.{StorageFailure as CommonFailure,StorageFailureClass as CommonClass}
import scala.concurrent.duration.*

/** What the contract reads of a store beside its routes, outside the failure decorators: the ports of the store itself,
  * each as the same store answers it. */
trait StoreFailureObservations {
  /** The jobs the store holds. */
  def jobs(): Int
  /** The owner's live upload attempts. */
  def liveUploads(owner: String): Int
  /** The stored phase of an upload attempt; None for one the store does not keep. */
  def uploadPhase(upload: UUID): Option[UploadPhase]
}
/** What the routes of one case are assembled over: the store's ports (the ones the failure decorators wrap, the ones
  * that stay as they are for the case's own arrangements and readings), the ports that its application is given, and
  * what the routes' authentication stands on. `uploads` is asked for each use: a store that makes a new view of its
  * attempts for each use gives a new one. */
final class StoreFailureHttpPorts(val config: Config,val auth: Auth,val accounts: AccountUnits,val mutations: OwnerMutations,
    val archive: SessionArchive,val uploads: () => UploadStore,val collectors: CollectorProgressStore,val observed: StoreFailureObservations,
    val reads: SessionReads,val raw: RawStore,val search: SearchIndex,val epochs: AccessEpochs,val archiveIndex: ArchiveIndex,
    val activity: ActivityIndex,val hints: ExpressionHintIndex,val runs: RunAuthorization)
/** A store under the contract's routes: the ports of one empty store, alive while `scoped` runs its case. */
trait StoreFailureHttpFixture {
  def scoped(run: StoreFailureHttpPorts => Unit): Unit
}
object StoreFailureHttpFixture {
  /** PostgreSQL's ports. The in-memory leg is `memory` and takes the ports of the archive, the uploads and the
    * collectors from the in-memory archive; everything else stays PostgreSQL's, authentication included. */
  private final class OnPostgres(memory: Boolean) extends StoreFailureHttpFixture {
    def scoped(run: StoreFailureHttpPorts => Unit): Unit = PostgresAdapter.database(Fixtures.config()) { pg =>
      val config=pg.config; val db=pg.db
      val store: ContractStore = if(memory) new MemoryStore(config) else pg
      val auth=pg.auth(config)
      val observed=new StoreFailureObservations {
        def jobs(): Int = store.queue.rows.size
        def liveUploads(owner: String): Int = store.liveUploads(owner)
        def uploadPhase(upload: UUID): Option[UploadPhase] = store.uploadRecord(upload).map(_.phase)
      }
      run(new StoreFailureHttpPorts(config,auth,pg.accounts,pg.mutations,store.archive,() => store.uploads(config,UploadPolicy.production),store.collectors,observed,
        pg.postgres,pg.postgres,pg.search,pg.epochs,pg.archiveIndex,new PostgresActivity(db,Clock.systemUTC()),new PostgresExpressionHintIndex(db,pg.postgres,Clock.systemUTC()),
        new PostgresRunAuthorization(db,auth)))
    }
  }
  val postgres: StoreFailureHttpFixture = new OnPostgres(memory=false)
  val memory: StoreFailureHttpFixture = new OnPostgres(memory=true)
}

/** What the routes answer when the store itself fails a request's unit with a class that only a second store raises,
  * and with the class of a unit that ran too long ([[StorageFailureClass]]; Http.handle): for each route whose store
  * is a port the HTTP layer is given (the ingest; an upload's open, part, commit, abort and status; a collector's
  * report), over a store that fails where a case says, under which the store's real one works ([[FailingArchive]],
  * [[FailingUploads]], [[FailingCollectors]]). Written once over a [[StoreFailureHttpFixture]], which supplies the ports
  * of one store: PostgreSQL's, the in-memory archive's (both legs use PostgreSQL for authentication), and the
  * registered MongoDB and ClickHouse stores' (their own accounts and authorization). The profile-switch case injects the failure
  * through `Auth`'s owner-mutation port and checks the account route's separate error handler.
  * What the worker does is StoreFailureContract's. */
abstract class StoreFailureHttpContract(fixture: StoreFailureHttpFixture) extends munit.FunSuite {
  import PortOperation.*
  import UploadFixtures.*
  override val munitTimeout=3.minutes
  private val embedder=new Embedder {
    def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("no query embedding"))
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("no document embedding"))
  }
  private final case class Reply(status: Status,failure: Option[Failure],retryAfter: Option[String])
  /** One request of a route with what its unit leaves in the store, read beside the routes: `effect` before the unit
    * took effect (`before`) and after it. `settle` ends the upload attempt the call worked on, so that the owner's
    * live attempts stay below their bound over the calls of one case. */
  private final case class Call(operation: PortOperation,request: Request[IO],effect: () => String,before: String,after: String,settle: () => Unit=() => ())
  private final class Routes(val store: StoreFailureHttpPorts,val failures: ArmedFailures,val log: WorkerLog,app: HttpApp[IO],token: String,cookie: String) {
    private val uploads=store.uploads()
    private val head=header(3)++pi("u1","s","user","question",1)
    def send(request: Request[IO]): Reply = app(request).flatMap(response => UebaClient.read(request,response).map { body =>
      val failure=Option.when(!response.status.isSuccess)(Wire.decode(Failure.codecJson,Wire.parse(body)))
      Reply(response.status,failure,response.headers.get(CIString("Retry-After")).map(_.head.value))
    }).unsafeRunSync()
    private def request(method: Method,path: String,body: String): Request[IO] =
      UebaClient.request(Request[IO](method,Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString("Authorization"),s"Bearer $token")),body)
    private def phase(id: UUID): String = store.observed.uploadPhase(id).fold("none")(_.toString)
    /** A request of `operation`'s route, on state of its own that the store's ports arranged. */
    def call(operation: PortOperation): Call = operation match {
      case Ingest =>
        val jobs=() => store.observed.jobs().toString; val before=jobs()
        Call(operation,request(Method.POST,"/api/ingest",Wire.encode(IngestRequest.codecJson,Fixtures.snapshot()).noSpaces),jobs,before,(before.toInt+1).toString)
      case PortOperation.UploadOpen =>
        val live=() => store.observed.liveUploads("a").toString; val before=live()
        val declared=declaration(source(),0,head,None)
        Call(operation,request(Method.POST,"/api/ingest/uploads",Wire.encode(chronicle.api.UploadOpen.codecJson,declared).noSpaces),live,before,(before.toInt+1).toString,() => { uploads.abort("a",uploads.open("a",declared).uploadId); () })
      case PortOperation.UploadPart =>
        val id=uploads.open("a",declaration(source(),0,head,None)).uploadId
        Call(operation,request(Method.POST,s"/api/ingest/uploads/$id/parts",Wire.encode(chronicle.api.UploadPart.codecJson,part(0,head)).noSpaces),() => uploads.status("a",id).receivedParts.toString,"0","1",() => { uploads.abort("a",id); () })
      case UploadCommit =>
        val id=uploads.open("a",declaration(source(),0,head,None)).uploadId; UploadFixtures.send(uploads,"a",id,part(0,head))
        Call(operation,request(Method.POST,s"/api/ingest/uploads/$id/commit",""),() => phase(id),"Open","Committed",() => { uploads.abort("a",id); () })
      case UploadAbort =>
        val id=uploads.open("a",declaration(source(),0,head,None)).uploadId
        Call(operation,request(Method.POST,s"/api/ingest/uploads/$id/abort",""),() => phase(id),"Open","Aborted",() => { uploads.abort("a",id); () })
      case UploadStatus =>
        val id=uploads.open("a",declaration(source(),0,head,None)).uploadId
        Call(operation,request(Method.GET,s"/api/ingest/uploads/$id",""),() => phase(id),"Open","Open",() => { uploads.abort("a",id); () })
      case CollectorReport =>
        val reports=() => store.collectors.status("a").size.toString; val before=reports()
        val report=CollectorProgressUpdate(s"collector-${UUID.randomUUID()}",1,UUID.randomUUID(),CollectorPhase.Idle,"2026-10-26T00:00:00Z",CollectorCounters(1,1,0,0,0,0,1,0,0,0,0,0,123L),123L,123L,None,None)
        Call(operation,request(Method.POST,"/api/collector/progress",Wire.encode(CollectorProgressUpdate.codecJson,report).noSpaces),reports,before,(before.toInt+1).toString)
      case other => fail(s"no route of $other is on a port")
    }
    def profileSwitch(): (Status,io.circe.Json,Option[String]) = {
      import io.circe.Json
      val origin=store.config.allowedOrigin
      val payload=Json.obj("requestId" -> Json.fromString(UUID.randomUUID().toString),"targetProfile" -> Json.fromString("a" * 64),
        "selectionHash" -> Json.fromString("b" * 64),"confirm" -> Json.True)
      val call=UebaClient.request(Request[IO](Method.POST,Uri.unsafeFromString("/api/maintenance/v1/profile-switch")),payload.noSpaces)
        .putHeaders(Header.Raw(CIString("Host"),java.net.URI.create(origin).getRawAuthority),Header.Raw(CIString("Origin"),origin),
          Header.Raw(CIString("Cookie"),s"${store.config.sessionCookieName}=$cookie"))
      app(call).flatMap(response => UebaClient.read(call,response).map(body => (response.status,Wire.parse(body),response.headers.get(CIString("Retry-After")).map(_.head.value)))).unsafeRunSync()
    }
    def refusals: List[String] = log.lines.filter(_.startsWith("request "))
  }
  private val operations=List(Ingest,PortOperation.UploadOpen,PortOperation.UploadPart,UploadCommit,UploadAbort,UploadStatus,CollectorReport)
  private def withRoutes(run: Routes => Unit): Unit = withRoutes(None)(run)
  private def withRoutes(refuseSwitch: Option[() => Throwable])(run: Routes => Unit): Unit = fixture.scoped { store =>
    val config=store.config
    val failures=new ArmedFailures; val log=new WorkerLog
    val auth=store.auth
    val httpAuth=refuseSwitch.fold(auth) { failure =>
      val actual=store.mutations
      val failing=new OwnerMutations {
        export actual.{mutate as _, *}
        def mutate[A](owner: String)(work: OwnerUnit => A): A = throw failure()
      }
      Auth.over(store.accounts,failing,config,auth.jobs,auth.clock)
    }
    val collectors=TestCollectorProgress(new FailingCollectors(store.collectors,failures),Clock.systemUTC())
    val app=TestApplication(store.reads,store.raw,store.search,embedder,auth,store.epochs,collectors,store.archiveIndex,store.activity,store.hints,ModelFixtures.usage(config))
    val protocol=new VersionedWire; val wire=new McpTestWire(protocol)
    (for {
      tools <- Resource.eval(McpTestFixtures.ordinaryTools)
      model <- Resource.eval(McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("unused by the cases of a store's failures"))))
      runs <- McpTestRuns.resource(tools,model,store.runs,new SystemMcpRunClock(Clock.systemUTC(),cats.effect.Clock[IO]),wire,IO(UUID.randomUUID()))
      controls <- BrowserControlAdmission.resource
      snapshots <- SnapshotAdmission.resource(logstage.IzLogger(),SnapshotAdmission.ingestWait)
      http = new Http(config,httpAuth,app,new FailingArchive(store.archive,failures),new Mcp(app,new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO])),log.logger,Http.WebRoot(None),protocol,TestApplication.browser(app,runs,wire),controls,Http.SocketLiveness.production,snapshots,
        new FailingUploads(store.uploads(),failures),new RawStream(store.raw,auth,logstage.IzLogger(),RawStream.Policy.production),new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO]),ModelFixtures.noModels)
      plane <- http.accountPlane
      ws <- Resource.eval(WebSocketBuilder2[IO])
    } yield http.routes(ws,plane).orNotFound).use { routes => IO.blocking {
      val (_,cookie)=Fixtures.signIn(auth,LoginRequest("a","synthetic")); val owner=auth.browser(cookie)
      val token=auth.mutate(owner,ClientEnvelope(UUID.randomUUID(),Operation.MintToken("store failures",List(Scope.Ingest)))).asInstanceOf[Result.Token].result.secret.get
      run(new Routes(store,failures,log,routes,token,cookie))
    }}.unsafeRunSync()
  }
  private val limit=StoreUnits.Repeats.production.limit
  private val unavailable=Reply(Status.ServiceUnavailable,Some(Failure("unavailable","database unavailable")),Some("5"))
  private val tooLarge=Reply(Status.PayloadTooLarge,Some(Failure("too-large","the request changes more than the store takes in one unit of work")),None)
  private val failed=Reply(Status.InternalServerError,Some(Failure("unavailable","request failed")),None)

  test("a request's unit that the store refuses for another writer, once and twice, is made again inside the request: the route answers as if nothing had been refused, and the unit took effect once") { withRoutes { routes =>
    operations.foreach { operation => List(1 -> RaisedAs.Common,2 -> RaisedAs.Classified).foreach { (times,as) =>
      val call=routes.call(operation); val asked=routes.failures.asked(operation)
      routes.failures.refuse(operation,() => as.failure(StorageFailureClass.ConflictWithWriter),times)
      val reply=routes.send(call.request)
      assertEquals((reply.status,routes.failures.asked(operation)-asked,routes.failures.pending,call.effect()),(Status.Ok,times+1,0,call.after),s"$operation refused $times times")
      call.settle()
    }}
    assertEquals(routes.refusals,Nil)
  }}

  test("a unit that the store goes on refusing for another writer is made again a bounded number of times; then the route answers 503 unavailable with Retry-After, nothing of the request exists, and the same request sent again takes effect") { withRoutes { routes =>
    operations.foreach { operation =>
      val call=routes.call(operation); val asked=routes.failures.asked(operation); val lines=routes.refusals.size
      routes.failures.refuse(operation,() => RaisedAs.Common.failure(StorageFailureClass.ConflictWithWriter),limit+1)
      val reply=routes.send(call.request)
      // One more execution than the bound of the repeats, and not one beyond.
      assertEquals((reply,routes.failures.asked(operation)-asked,routes.failures.pending,call.effect()),(unavailable,limit+1,0,call.before),operation.toString)
      assertEquals(routes.refusals.drop(lines),List("request refused: the store was written by another writer first"),operation.toString)
      assertEquals((routes.send(call.request).status,call.effect()),(Status.Ok,call.after),s"$operation, sent again")
      call.settle()
    }
  }}

  test("a unit that the store refuses as too large is not made again: the route answers 413 too-large, the answer to a request beyond a size bound, and nothing of the request exists") { withRoutes { routes =>
    operations.zipWithIndex.foreach { (operation,index) =>
      val as=RaisedAs.values(index%2)
      val call=routes.call(operation); val asked=routes.failures.asked(operation); val lines=routes.refusals.size
      routes.failures.refuse(operation,() => as.failure(StorageFailureClass.UnitTooLarge),1)
      assertEquals((routes.send(call.request),routes.failures.asked(operation)-asked,call.effect()),(tooLarge,1,call.before),s"$operation, raised $as")
      assertEquals(routes.refusals.drop(lines),List("request refused: it changes more than the store takes in one unit of work"),operation.toString)
      call.settle()
    }
  }}

  test("a profile switch refused unit-too-large answers the same 413 as the other REST routes; other storage failures keep the account route's responses") {
    val unavailableBody=Wire.encode(Failure.codecJson,Failure("unavailable","unavailable"))
    val tooLargeBody=Wire.encode(Failure.codecJson,tooLarge.failure.get)
    List(
      (StorageFailureClass.UnitTooLarge,Status.PayloadTooLarge,tooLargeBody,None),
      (StorageFailureClass.Unavailable,Status.ServiceUnavailable,unavailableBody,Some("5")),
      (StorageFailureClass.DeadlineExceeded,Status.ServiceUnavailable,unavailableBody,None)
    ).foreach { (kind,status,body,retryAfter) =>
      withRoutes(Some(() => RaisedAs.Classified.failure(kind))) { routes =>
        assertEquals(routes.profileSwitch(),(status,body,retryAfter),kind.toString)
      }
    }
  }

  // Each failure is raised in the unit's place here: nothing of the request exists. An unknown outcome can also follow
  // the unit's effect: the next case.
  test("a unit that ran too long is answered as a statement that PostgreSQL ended at its time limit is, and an unknown outcome as before: 500, the unit made once") { withRoutes { routes =>
    val classes=List[(String,() => Throwable)](
      "unit-too-long of the common vocabulary" -> (() => CommonFailure(CommonClass.UnitTooLong,None)),
      "PostgreSQL's statement timeout" -> (() => PostgresFailures.failure(ponygirls.runtime.JdbcFailure("database-unavailable",Some("57014")))),
      "outcome-unknown of the common vocabulary" -> (() => CommonFailure(CommonClass.OutcomeUnknown,None)))
    assertEquals(classes.map((_,failure) => StorageFailure.classOf(failure())),List(StorageFailureClass.DeadlineExceeded,StorageFailureClass.DeadlineExceeded,StorageFailureClass.OutcomeUnknown).map(Some(_)))
    operations.foreach { operation => classes.foreach { (name,failure) =>
      val call=routes.call(operation); val asked=routes.failures.asked(operation); val lines=routes.refusals.size
      routes.failures.refuse(operation,failure,1)
      assertEquals((routes.send(call.request),routes.failures.asked(operation)-asked,call.effect()),(failed,1,call.before),s"$operation, $name")
      assertEquals(routes.refusals.drop(lines),List("request failed"),s"$operation, $name")
      call.settle()
    }}
  }}

  test("an unknown outcome that follows the unit's effect is answered 500 as well, the unit made once: all of the request exists, and the same request sent again is answered from what it left and takes effect no second time") { withRoutes { routes =>
    operations.foreach { operation =>
      val call=routes.call(operation); val asked=routes.failures.asked(operation); val lines=routes.refusals.size
      routes.failures.lose(operation,() => CommonFailure(CommonClass.OutcomeUnknown,None))
      assertEquals((routes.send(call.request),routes.failures.asked(operation)-asked,routes.failures.pending,call.effect()),(failed,1,0,call.after),operation.toString)
      assertEquals(routes.refusals.drop(lines),List("request failed"),operation.toString)
      assertEquals((routes.send(call.request).status,routes.failures.asked(operation)-asked,call.effect()),(Status.Ok,2,call.after),s"$operation, sent again")
      call.settle()
    }
  }}
}
/** The routes over PostgreSQL's ports. */
final class StoreFailureHttpPostgresTest extends StoreFailureHttpContract(StoreFailureHttpFixture.postgres)
/** The routes over the in-memory archive's ports (the bearer resolved on PostgreSQL: see the contract). */
final class StoreFailureHttpMemoryTest extends StoreFailureHttpContract(StoreFailureHttpFixture.memory)
