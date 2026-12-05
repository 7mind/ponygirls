package haystack.auth

import cats.effect.{Deferred,IO,Resource}
import cats.syntax.all.*
import fs2.Stream
import haystack.{api,domain}
import haystack.application.ItemService
import haystack.http.{Http,LiveHub,ServerUnderTest,Wire}
import haystack.retrieval.HaystackRetrieval
import haystack.storage.{ContractSuite,ClickHouseStorageAdapter,FailingStorage,FailurePoint,ItemRepository,MemoryStorageAdapter,PostgresStorageAdapter,StorageAdapter,StorageOperation,StoreFailures,StoreUnderTest,TestSupport}
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import org.http4s.{Header,Method,Request,Response,Status,Uri}
import org.http4s.ember.client.EmberClientBuilder
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{RetrievalReads,RetrievalStore,RetrievalUnit,WorkClaim}
import com.comcast.ip4s.{Host,Port}
import scala.concurrent.duration.*

/** Regression: the body stream is held AFTER the production route captured its
  * initial auth. Revoking then releasing it must not read data or commit a write.
  * The production routes over each storage; no automatic mocks or production credential reads.
  */
abstract class HttpAuthorityLifetimeContract(adapter:StorageAdapter) extends ContractSuite {
  import AuthFixtures.*
  private def check(name:String)(body: =>Any)(implicit location:munit.Location):Unit=test(name+" ["+adapter.label+"]")(body)
  private val key="authority:private"
  private val secret="synthetic-private-authority-canary"
  private def payload(route:String):io.circe.Json=route match{
    case "put"|"cookie-put"=>Wire.encode(api.PutRequest.codecJson,api.PutRequest(key,api.DocumentPayload(TestSupport.doc(secret)),0,java.util.UUID.fromString(TestSupport.requestId())))
    case "get"=>Wire.encode(api.GetRequest.codecJson,api.GetRequest(key,None))
    case "history"=>Wire.encode(api.HistoryRequest.codecJson,api.HistoryRequest(key))
    case "search"=>Wire.encode(api.SearchRequest.codecJson,api.SearchRequest("",None,20,None,api.SearchSort("key","asc")))
    case "complete"|"analyze"=>Wire.encode(api.QueryRequest.codecJson,api.QueryRequest("type:",5))
    case "mcp"=>io.circe.Json.obj("jsonrpc"->io.circe.Json.fromString("2.0"),"id"->io.circe.Json.fromInt(1),"method"->io.circe.Json.fromString("tools/call"),"params"->io.circe.Json.obj("name"->io.circe.Json.fromString("put"),"arguments"->io.circe.Json.obj("key"->io.circe.Json.fromString(key),"document_json"->io.circe.Json.fromString(TestSupport.doc(secret)),"expected_revision"->io.circe.Json.fromInt(0),"request_id"->io.circe.Json.fromString(TestSupport.requestId()))))
  }
  Vector("put","cookie-put","get","history","search","complete","analyze","mcp").foreach { route=>
    check("revocation after body admission denies the route before dispatch: "+route) { directory { dir=>
      val configBefore=passwordConfig(dir);val current=new AtomicReference(Auth.load(configBefore))
      run(adapter.store.use { store=>for{
        server<-ServerUnderTest.start(store,current.get(),()=>current.get(),imperative,IndexingPolicy.defaults,None)
        accounts=server.accounts
        signed<-signIn(accounts,"alice",AlicePassword,None)
        repo=server.storage.items
        _<-if(Set("put","cookie-put","mcp").contains(route))IO.unit else repo.commit(TestSupport.op(key,document=TestSupport.doc(secret)),TestSupport.Bot,TestSupport.Now).void
        http=server.http
        ws<-WebSocketBuilder2[IO]
        entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
        bytes=payload(route).noSpaces.getBytes(java.nio.charset.StandardCharsets.UTF_8)
        body=Stream.eval(entered.complete(())).drain ++ Stream.eval(release.get).drain ++ Stream.emits(bytes).covary[IO]
        path=if(route=="mcp")"/mcp"else"/api/v1/"+(if(route=="cookie-put")"put"else if(route=="analyze")"query/analyze"else route)
        credential=if(route=="cookie-put")Header.Raw(CIString("Cookie"),"__Host-haystack="+signed.session.secret)else Header.Raw(CIString("Authorization"),"Bearer "+AliceToken)
        request=Request[IO](Method.POST,Uri.unsafeFromString(path)).withBodyStream(body).putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),credential,Header.Raw(CIString("Content-Type"),"application/json"),Header.Raw(CIString("Accept"),"application/json, text/event-stream"))
        fiber<-http.routes(ws).orNotFound(request).start
        _<-entered.get.timeout(2.seconds)
        _<-IO(current.set(Auth.load(configBefore.copy(users=Vector(configBefore.users(1))))))
        _<-release.complete(())
        response<-fiber.joinWithNever.timeout(5.seconds)
        text<-response.as[String]
        _=assertEquals(response.status,Status.Unauthorized)
        _=assert(!text.contains(secret));_=assert(response.headers.get(CIString("Set-Cookie")).isEmpty)
        item<-repo.current(domain.QualifiedId.decodeKey(key))
        _=assertEquals(item.isEmpty,Set("put","cookie-put","mcp").contains(route))
        count<-store.recordedWrites
        _=assertEquals(count,if(Set("put","cookie-put","mcp").contains(route))0L else 1L)
      }yield()})
    }}
  }
  check("real loopback non-upgrade426 responses never consume live session slots") { directory { dir=>
    val auth=Auth.load(passwordConfig(dir).copy(cookieSecure=false,allowedHosts=Vector("127.0.0.1"),allowedOrigins=Vector("http://allowed.test"),insecureHttpOrigins=Vector.empty))
    run(adapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      accounts=server.accounts
      signed<-signIn(accounts,"alice",AlicePassword,None)
      hub=server.hub
      http=server.http
      _<-EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withShutdownTimeout(1.second).withHttpWebSocketApp(ws=>http.routes(ws).orNotFound).build.use { server=>
        EmberClientBuilder.default[IO].build.use { client=>
          val request=Request[IO](Method.GET,Uri.unsafeFromString(s"http://127.0.0.1:${server.address.getPort}/api/v1/live")).putHeaders(Header.Raw(CIString("Origin"),"http://allowed.test"),Header.Raw(CIString("Cookie"),"haystack-dev="+signed.session.secret))
          (1 to 8).toList.traverse_(_=>client.run(request).use(response=>IO(assertEquals(response.status,Status.UpgradeRequired)))) *>
          accounts.resolve(RequestHeaders("127.0.0.1",cookie=Vector("haystack-dev="+signed.session.secret))).flatMap(a=>hub.register(a).use(_=>IO.unit))
        }
      }
    }yield()})
  }}
  Vector("http","mcp").foreach { transport=>
    check("issued bearer revoked after the read cannot deliver private response: "+transport) { directory { dir=>
      val auth=Auth.load(passwordConfig(dir))
      run(adapter.store.use { store=>for{
        server<-ServerUnderTest.start(store,auth,imperative)
        accounts=server.accounts
        signed<-signIn(accounts,"alice",AlicePassword,None)
        owner<-accounts.resolve(RequestHeaders("ts.test:8445",cookie=Vector("__Host-haystack="+signed.session.secret)))
        issued<-accounts.issue(owner,"held read",Vector("api"),Vector(ponygirls.auth.AccountJson.actor("alice")))
        repo=server.storage.items
        _<-repo.commit(TestSupport.op(key,document=TestSupport.doc(secret)),TestSupport.Bot,TestSupport.Now)
        entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
        delayed=new haystack.storage.ItemRepository {
          export repo.{revision,history,allCurrent,commit,find}
          def current(key:domain.ItemKey):IO[Option[domain.StoredItem]]=repo.current(key).flatTap(_=>entered.complete(()).void *> release.get)
        }
        http=server.routes(new ItemService(delayed,(_,_)=>IO.unit),server.retrieval)
        ws<-WebSocketBuilder2[IO]
        input=if(transport=="http")Wire.encode(api.GetRequest.codecJson,api.GetRequest(key,None))else io.circe.Json.obj("jsonrpc"->io.circe.Json.fromString("2.0"),"id"->io.circe.Json.fromInt(1),"method"->io.circe.Json.fromString("tools/call"),"params"->io.circe.Json.obj("name"->io.circe.Json.fromString("get"),"arguments"->io.circe.Json.obj("key"->io.circe.Json.fromString(key))))
        request=Request[IO](Method.POST,Uri.unsafeFromString(if(transport=="http")"/api/v1/get"else"/mcp")).withEntity(input.noSpaces).putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Authorization"),"Bearer "+issued.secret),Header.Raw(CIString("Content-Type"),"application/json"),Header.Raw(CIString("Accept"),"application/json, text/event-stream"))
        fiber<-http.routes(ws).orNotFound(request).start
        _<-entered.get.timeout(2.seconds)
        _<-accounts.revoke(owner,issued.token.id,Vector(ponygirls.auth.AccountJson.actor("alice")))
        _<-release.complete(())
        response<-fiber.joinWithNever.timeout(5.seconds)
        text<-response.as[String]
        _=assertEquals(response.status,Status.Unauthorized)
        _=assert(!text.contains(secret))
      }yield()})
    }}
  }
  private val IssueToken="""{"name":"held","scopes":["api"]}"""
  private val IssueUnknownScope="""{"name":"held","scopes":["admin"]}"""
  // (what happens while the body is held, body, status, tokens issued)
  private val StoreFails="the session store fails"
  private val OtherCookieAndStoreFails="another session cookie is selected and the session store fails"
  Vector(("nothing",IssueToken,Status.Ok,1L),("logout",IssueToken,Status.Unauthorized,0L),("another cookie name",IssueToken,Status.Unauthorized,0L),
    ("logout",IssueUnknownScope,Status.Unauthorized,0L),("nothing",IssueUnknownScope,Status.Forbidden,0L),
    // An outage of the session store is answered as an outage, also when the request no longer presents the captured cookie.
    (StoreFails,IssueToken,Status.ServiceUnavailable,0L),(OtherCookieAndStoreFails,IssueToken,Status.ServiceUnavailable,0L)).foreach { (change,input,status,issued)=>
    check(s"account token issue after body admission: $change while held, ${if(input==IssueToken)"api scope"else"unknown scope"}") { directory { dir=>
      val configBefore=passwordConfig(dir);val current=new AtomicReference(Auth.load(configBefore))
      run(adapter.store.use { store=>for{
        server<-ServerUnderTest.start(store,current.get(),()=>current.get(),imperative,IndexingPolicy.defaults,None)
        accounts=server.accounts
        signed<-signIn(accounts,"alice",AlicePassword,None)
        owner<-accounts.resolve(RequestHeaders("ts.test:8445",cookie=Vector("__Host-haystack="+signed.session.secret)))
        http=server.http
        ws<-WebSocketBuilder2[IO]
        entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
        body=Stream.eval(entered.complete(())).drain ++ Stream.eval(release.get).drain ++ Stream.emits(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)).covary[IO]
        // The second cookie is the one a plain-HTTP authority of the same host would have set; it is no session.
        cookies="__Host-haystack="+signed.session.secret+(if(change==OtherCookieAndStoreFails)"; haystack-dev="+AliceSession else "")
        storeFails=store.loseSessions
        request=Request[IO](Method.POST,Uri.unsafeFromString("/api/account/v1/tokens")).withBodyStream(body).putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),Header.Raw(CIString("Cookie"),cookies),Header.Raw(CIString("X-Account-Actor"),ponygirls.auth.AccountJson.actor("alice")),Header.Raw(CIString("Content-Type"),"application/json"))
        fiber<-http.routes(ws).orNotFound(request).start
        _<-entered.get.timeout(2.seconds)
        _<-change match {
          case "logout"=>accounts.logout(owner,Vector(ponygirls.auth.AccountJson.actor("alice")))
          // The session cookie of this request is no longer the one the configuration selects for its host.
          case "another cookie name"=>IO(current.set(Auth.load(configBefore.copy(cookieSecure=false))))
          case StoreFails=>storeFails
          case OtherCookieAndStoreFails=>IO(current.set(Auth.load(configBefore.copy(cookieSecure=false)))) *> storeFails
          case _=>IO.unit
        }
        _<-release.complete(())
        response<-fiber.joinWithNever.timeout(5.seconds)
        _=assertEquals(response.status,status)
        _=assertEquals(response.headers.get(CIString("Set-Cookie")).nonEmpty,status==Status.Ok)
        count<-server.storage.accounts.transaction(_.tokens("alice").size.toLong)
        _=assertEquals(count,issued)
      }yield()})
    }}
  }
  /** The index with a barrier inside its units of work, those that only read among them: once a case sets one, a unit
    * of work that began says so and waits there, in its store, for the release. */
  private final class HeldIndex(inner:RetrievalStore) extends RetrievalStore {
    @volatile var barrier=Option.empty[(CountDownLatch,CountDownLatch)]
    export inner.{namespace,controlsIndexing,failureCode}
    private def held():Unit=barrier.foreach { (begun,release)=>
      begun.countDown()
      if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("held index release deadline")
    }
    def unit[A](work:RetrievalUnit=>A):IO[A]=inner.unit { index=>held();work(index) }
    def read[A](work:RetrievalReads=>A):IO[A]=inner.read { index=>held();work(index) }
    // The unit that claims, with the barrier of every unit of this index.
    def claim(leaseSeconds:Int,now:java.time.Instant):IO[Option[WorkClaim]]=unit(_.claim(leaseSeconds,now))
  }
  // (the page the retrieval reads, what a caller who stays authorized is answered)
  Vector(("a private hit",Status.Ok),("a hit whose published identity is invalid",Status.ServiceUnavailable)).foreach { (page,authorized)=>
  check("issued bearer revoked while retrieval reads is unauthorized, whatever its page would have answered: "+page) { directory { dir=>
    val auth=Auth.load(passwordConfig(dir))
    val begun=new CountDownLatch(1);val release=new CountDownLatch(1)
    run(adapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      accounts=server.accounts
      signed<-signIn(accounts,"alice",AlicePassword,None)
      owner<-accounts.resolve(RequestHeaders("ts.test:8445",cookie=Vector("__Host-haystack="+signed.session.secret)))
      issued<-accounts.issue(owner,"held retrieval",Vector("api"),Vector(ponygirls.auth.AccountJson.actor("alice")))
      repo=server.storage.items
      _<-repo.commit(TestSupport.op(key,document=TestSupport.doc(secret)),TestSupport.Bot,TestSupport.Now)
      held=new HeldIndex(server.storage.index)
      retrieval=new HaystackRetrieval(ServerUnderTest.Policy,None,held,server.storage.background,None,4)
      http=server.routes(server.service,retrieval)
      ws<-WebSocketBuilder2[IO]
      // The head of the source is projected again under a version that names no projection policy.
      _<-if(authorized==Status.Ok)IO.unit else repo.current(domain.QualifiedId.decodeKey(key)).flatMap(item=>
        server.storage.index.unit(_.put(ServerUnderTest.Policy.project(item.get).copy(version="1/not-a-projection-policy"))))
      input=Wire.encode(api.RetrieveRequest.codecJson,api.RetrieveRequest("canary",api.RetrievalMode.Lexical,None,false,0,10))
      request=Request[IO](Method.POST,Uri.unsafeFromString("/api/v1/retrieve")).withEntity(input.noSpaces).putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Authorization"),"Bearer "+issued.secret),Header.Raw(CIString("Content-Type"),"application/json"))
      answered<-http.routes(ws).orNotFound(request)
      answer<-answered.as[String]
      _=assertEquals(answered.status,authorized)
      _=if(authorized==Status.Ok)assert(answer.contains(secret)) else assertEquals(Wire.decode(api.Failure.codecJson,io.circe.parser.parse(answer).fold(throw _,identity)).code,"unavailable")
      // The lexical read waits at the barrier, so the request is held inside its handler, after the body was admitted.
      _<-IO { held.barrier=Some(begun->release) }
      fiber<-http.routes(ws).orNotFound(request).start
      _<-IO.blocking(assert(begun.await(2,TimeUnit.SECONDS)))
      _<-accounts.revoke(owner,issued.token.id,Vector(ponygirls.auth.AccountJson.actor("alice")))
      _<-IO(release.countDown())
      response<-fiber.joinWithNever.timeout(5.seconds)
      text<-response.as[String]
      _=assertEquals(response.status,Status.Unauthorized)
      _=assert(!text.contains(secret))
    }yield()}.guarantee(IO(release.countDown())))
  }}
  }

  // A failure is an answer too: where it follows a wait, the identity is checked once more before it is delivered, as
  // before a result. Each case holds a request inside the server, after its admission, and lets it fail when released.
  private val Absent="authority:absent"
  private val Actor=Vector(ponygirls.auth.AccountJson.actor("alice"))
  /** What a refused request says: its status and the code of its failure (`/mcp` answers a JSON-RPC error, whose
    * message is the code). */
  private def refusal(response:Response[IO]):IO[(Status,String)]=response.as[String].map { text=>
    val answer=io.circe.parser.parse(text).fold(throw _,identity).hcursor
    response.status->answer.get[String]("code").orElse(answer.downField("error").get[String]("message")).fold(throw _,identity)
  }
  /** `request` through `http`, held in the server from `entered` until `release`, while `meanwhile` runs: its refusal. */
  private def heldRefusal(http:Http,request:Request[IO],entered:Deferred[IO,Unit],release:Deferred[IO,Unit],meanwhile:IO[Unit]):IO[(Status,String)]=
    WebSocketBuilder2[IO].flatMap { ws=>(for{
      held<-http.routes(ws).orNotFound(request).background
      // On every exit, and before the request's fiber is ended: a wait that times out leaves no request held.
      _<-Resource.onFinalize(release.complete(()).void)
    }yield held).use { held=>for{
      _<-entered.get.timeout(2.seconds)
      _<-meanwhile
      _<-release.complete(())
      response<-held.flatMap(_.embedNever).timeout(5.seconds)
      answer<-refusal(response)
    }yield answer } }
  /** A bearer issued to alice on `server`: its secret, and its revocation. */
  private def issuedBearer(server:ServerUnderTest):IO[(String,IO[Unit])]=for{
    signed<-signIn(server.accounts,"alice",AlicePassword,None)
    owner<-server.accounts.resolve(RequestHeaders("ts.test:8445",cookie=Vector("__Host-haystack="+signed.session.secret)))
    issued<-server.accounts.issue(owner,"held failure",Vector("api"),Actor)
  }yield issued.secret->server.accounts.revoke(owner,issued.token.id,Actor)
  /** The routes of `server` over a repository whose read of a current item says that it has ended and then waits. */
  private def readHeld(server:ServerUnderTest,entered:Deferred[IO,Unit],release:Deferred[IO,Unit]):Http={
    val repo=server.storage.items
    server.routes(new ItemService(new ItemRepository {
      export repo.{revision,history,allCurrent,commit,find}
      def current(key:domain.ItemKey):IO[Option[domain.StoredItem]]=repo.current(key).flatTap(_=>entered.complete(()).void *> release.get)
    },(_,_)=>IO.unit),server.retrieval)
  }
  /** `POST path` by `bearer` with a body that says when its reading begins, waits for `release` and then is `text`. */
  private def heldBody(path:String,bearer:String,text:String,entered:Deferred[IO,Unit],release:Deferred[IO,Unit]):Request[IO]=
    Request[IO](Method.POST,Uri.unsafeFromString(path)).withBodyStream(Stream.eval(entered.complete(())).drain ++ Stream.eval(release.get).drain ++ Stream.emits(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)).covary[IO])
      .putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Authorization"),"Bearer "+bearer),Header.Raw(CIString("Content-Type"),"application/json"),Header.Raw(CIString("Accept"),"application/json, text/event-stream"))
  private def getAbsent(credential:Header.Raw):Request[IO]=Request[IO](Method.POST,Uri.unsafeFromString("/api/v1/get")).withEntity(Wire.encode(api.GetRequest.codecJson,api.GetRequest(Absent,None)).noSpaces)
    .putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),credential,Header.Raw(CIString("Content-Type"),"application/json"))
  // (whether the bearer is revoked while the request is held, how a case's name says so)
  private val StandsOrRevoked=Vector((false,"the bearer stands"),(true,"the bearer is revoked meanwhile"))
  StandsOrRevoked.foreach { (revoked,meanwhile)=>
    check("a get of an absent item, held in its read: not-found while the bearer stands, unauthorized once it is revoked: "+meanwhile) { directory { dir=>
      val auth=Auth.load(passwordConfig(dir))
      run(adapter.store.use { store=>for{
        server<-ServerUnderTest.start(store,auth,imperative)
        (bearer,revoke)<-issuedBearer(server)
        entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
        answer<-heldRefusal(readHeld(server,entered,release),getAbsent(Header.Raw(CIString("Authorization"),"Bearer "+bearer)),entered,release,if(revoked)revoke else IO.unit)
      }yield assertEquals(answer,if(revoked)Status.Unauthorized->"unauthorized" else Status.NotFound->"not-found")})
    }}
  }
  check("a get of an absent item, held in its read, by a session whose store fails meanwhile: the failure of the identity's check is the answer") { directory { dir=>
    val auth=Auth.load(passwordConfig(dir))
    run(adapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      signed<-signIn(server.accounts,"alice",AlicePassword,None)
      entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
      answer<-heldRefusal(readHeld(server,entered,release),getAbsent(Header.Raw(CIString("Cookie"),"__Host-haystack="+signed.session.secret)),entered,release,store.loseSessions)
    }yield assertEquals(answer,Status.ServiceUnavailable->"unavailable")})
  }}
  Vector("get"->"/api/v1/get","analyze"->"/api/v1/query/analyze","find-analyze"->"/api/v1/find-analyze","mcp"->"/mcp").foreach { (route,path)=>
    StandsOrRevoked.foreach { (revoked,meanwhile)=>
      check(s"a body that is no JSON, held before its bytes: bad-envelope while the bearer stands, unauthorized once it is revoked: $route, $meanwhile") { directory { dir=>
        val auth=Auth.load(passwordConfig(dir))
        run(adapter.store.use { store=>for{
          server<-ServerUnderTest.start(store,auth,imperative)
          (bearer,revoke)<-issuedBearer(server)
          entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
          answer<-heldRefusal(server.http,heldBody(path,bearer,"{",entered,release),entered,release,if(revoked)revoke else IO.unit)
        }yield assertEquals(answer,if(revoked)Status.Unauthorized->"unauthorized" else Status.BadRequest->"bad-envelope")})
      }}
    }
  }

  // The failure of a check is the answer, and no later check replaces it. In these cases the account store fails at
  // one check of a request whose bearer is revoked while its body is held.
  private val LostConnection=ponygirls.runtime.JdbcFailure("database-unavailable",Some("08006"))
  /** A started server over a storage of `store` that a case makes fail, with what arms its failures. */
  private def failingServer(store:StoreUnderTest,auth:Auth):IO[(ServerUnderTest,StoreFailures)]=for{
    failures<-IO(new StoreFailures)
    storage=new FailingStorage(store.open(ServerUnderTest.Policy,None,IndexingPolicy.defaults),failures)
    _<-storage.migrate(TestSupport.Activity)
    accounts=new AccountService(ponygirls.auth.UnitsOpen.counted(storage.accounts),()=>auth,imperative,IndexingPolicy.defaults)
    _<-accounts.install(auth)
    hub<-LiveHub.create
    _<-storage.initializeProjection
  }yield new ServerUnderTest(storage,accounts,hub,()=>auth,None)->failures
  // (the route, its path, a body that it would dispatch)
  private val Dispatched=Vector(("get","/api/v1/get",Wire.encode(api.GetRequest.codecJson,api.GetRequest(Absent,None))),
    ("mcp","/mcp",io.circe.Json.obj("jsonrpc"->io.circe.Json.fromString("2.0"),"id"->io.circe.Json.fromInt(1),"method"->io.circe.Json.fromString("tools/list"))))
  // (what the store does after the bearer was revoked, the account reads that pass before the one that fails, the answer)
  private val ChecksAfterTheBody=Vector(
    ("the check refuses the revoked bearer and the store fails after it",1,Status.Unauthorized->"unauthorized"),
    ("the check fails with the store, which then answers again",0,Status.ServiceUnavailable->"unavailable"))
  Dispatched.foreach { (route,path,valid)=>
    ChecksAfterTheBody.foreach { (what,readsBeforeTheFailure,expected)=>
      check(s"the failure of the check after the body is the answer, whatever a later check would say: $route, $what") { directory { dir=>
        val auth=Auth.load(passwordConfig(dir))
        run(adapter.store.use { store=>for{
          (server,failures)<-failingServer(store,auth)
          (bearer,revoke)<-issuedBearer(server)
          entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
          answer<-heldRefusal(server.http,heldBody(path,bearer,valid.noSpaces,entered,release),entered,release,
            revoke *> failures.failAfter(StorageOperation.AccountRead,readsBeforeTheFailure,LostConnection,FailurePoint.Refused))
        }yield assertEquals(answer,expected)})
      }}
    }
  }

  // A refusal that the request's head alone decides is no wait and has no check after it: the account store failing
  // after the admission does not change the answer. The limit of a body and the most that is read of a refused one
  // are stated as the contract has them.
  private val BodyLimit=3*1024*1024
  private val RefusedBodyBound=4L*BodyLimit
  // (the declaration, the headers that make it)
  private val RefusedOnTheHead=Vector(
    "a length beyond what is read of a refused body"->Vector("Content-Length"->(RefusedBodyBound+1).toString),
    "a length beyond the limit by a sender that expects 100 Continue"->Vector("Content-Length"->(BodyLimit+1L).toString,"Expect"->"100-continue"))
  Vector("get"->"/api/v1/get","analyze"->"/api/v1/query/analyze","mcp"->"/mcp").foreach { (route,path)=>
    RefusedOnTheHead.foreach { (declaration,declared)=>
      check(s"a body refused on the request's head is too-large also when the account store fails after the admission: $route, $declaration") { directory { dir=>
        val auth=Auth.load(passwordConfig(dir))
        run(adapter.store.use { store=>for{
          (server,failures)<-failingServer(store,auth)
          (bearer,_)<-issuedBearer(server)
          ws<-WebSocketBuilder2[IO]
          headers=Vector("Host"->"ts.test:8445","Authorization"->("Bearer "+bearer),"Content-Type"->"application/json","Accept"->"application/json, text/event-stream")++declared
          request=headers.foldLeft(Request[IO](Method.POST,Uri.unsafeFromString(path)))((request,header)=>request.putHeaders(Header.Raw(CIString(header._1),header._2)))
          // The admission reads the account store once; its next read fails.
          _<-failures.failAfter(StorageOperation.AccountRead,1,LostConnection,FailurePoint.Refused)
          response<-server.http.routes(ws).orNotFound(request).timeout(5.seconds)
          answer<-refusal(response)
        }yield assertEquals(answer,Status.PayloadTooLarge->"too-large")})
      }}
    }
  }

  // The legacy logout: when its transaction fails after the admission, the session is checked before that failure is
  // answered. (A logout that succeeds ends the session on purpose and is answered without a check.)
  // (what the store does with the logout's transaction, the answer)
  Vector(
    ("takes effect and then fails: the session is no more",FailurePoint.AfterCommit,Status.Unauthorized->"unauthorized"),
    ("fails and nothing of it exists: the session stands",FailurePoint.Refused,Status.ServiceUnavailable->"unavailable")).foreach { (what,point,expected)=>
    check(s"a legacy logout whose transaction fails is answered after a check of its session: the transaction $what") { directory { dir=>
      val auth=Auth.load(passwordConfig(dir))
      run(adapter.store.use { store=>for{
        (server,failures)<-failingServer(store,auth)
        signed<-signIn(server.accounts,"alice",AlicePassword,None)
        ws<-WebSocketBuilder2[IO]
        request=Request[IO](Method.POST,Uri.unsafeFromString("/api/v1/logout")).putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),Header.Raw(CIString("Cookie"),"__Host-haystack="+signed.session.secret))
        _<-failures.failNext(StorageOperation.AccountTransaction,LostConnection,point)
        response<-server.http.routes(ws).orNotFound(request).timeout(5.seconds)
        answer<-refusal(response)
      }yield assertEquals(answer,expected)})
    }}
  }
}
class MemoryHttpAuthorityLifetimeTest extends HttpAuthorityLifetimeContract(MemoryStorageAdapter)
class PostgresHttpAuthorityLifetimeTest extends HttpAuthorityLifetimeContract(PostgresStorageAdapter)
class ClickHouseHttpAuthorityLifetimeTest extends HttpAuthorityLifetimeContract(ClickHouseStorageAdapter)
