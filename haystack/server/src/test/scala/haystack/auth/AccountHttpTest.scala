package haystack.auth

import cats.effect.IO
import haystack.{api}
import haystack.http.{ApiClient,Http,ServerUnderTest}
import ponygirls.wire.Ueba
import haystack.storage.{ContractSuite,ClickHouseStorageAdapter,MemoryStorageAdapter,PostgresStorageAdapter,StorageAdapter,TestSupport}
import cats.effect.Deferred
import cats.syntax.all.*
import fs2.Stream
import java.nio.charset.StandardCharsets
import org.http4s.{Header,Method,Request,Response,Status,Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountFailure,AccountJson,IndexingPolicy,Password,PasswordHasher,Secrets,Totp,UnitsOpen}
import java.nio.file.Path
import java.time.{Clock,Instant,ZoneOffset}
import java.util.concurrent.atomic.AtomicReference

/** Behavioral Blackbox Good-Communication: the production routes and the account plane over each storage, the
  * in-memory one and an owned PostgreSQL. */
abstract class AccountHttpContract(adapter:StorageAdapter) extends ContractSuite {
  import AuthFixtures.*
  private def check(name:String)(body: =>Any)(implicit location:munit.Location):Unit=test(name+" ["+adapter.label+"]")(body)
  check("legacy token login cannot install an API bearer as a browser session") { directory { dir=>
    val auth=Auth.load(config(dir))
    run(adapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      http=server.http
      ws<-WebSocketBuilder2[IO]
      request=Request[IO](Method.POST,Uri.unsafeFromString("/api/v1/login")).withEntity(Ueba.encode(api.LoginRequest.codecUeba,api.LoginRequest(AliceToken))).putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),ApiClient.accept,ApiClient.contentType)
      response<-http.routes(ws).orNotFound(request)
      _=assertEquals(response.status,Status.Unauthorized)
      _=assert(response.headers.get(CIString("Set-Cookie")).isEmpty)
    }yield()})
  }}
  check("account token mint rejects stale actor even when a different browser cookie is valid") { directory { dir=>
    val cfg=passwordConfig(dir)
    val auth=Auth.load(cfg.copy(users=cfg.users :+ UserConfig("bob","human","Bob",Vector.empty,Some("bob"),cfg.users.head.passwordHashFile,true)))
    run(adapter.store.use { store=>for{
      server<-ServerUnderTest.start(store,auth,imperative)
      accounts=server.accounts
      signed<-signIn(accounts,"bob",AlicePassword,None)
      http=server.http
      ws<-WebSocketBuilder2[IO]
      request=Request[IO](Method.POST,Uri.unsafeFromString("/api/account/v1/tokens")).withEntity("{\"name\":\"wrong-owner\",\"scopes\":[\"api\"]}").putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),Header.Raw(CIString("Cookie"),"__Host-haystack="+signed.session.secret),Header.Raw(CIString("X-Account-Actor"),ponygirls.auth.AccountJson.actor("alice")),Header.Raw(CIString("Content-Type"),"application/json"))
      response<-http.routes(ws).orNotFound(request)
      _=assertEquals(response.status,Status.Conflict)
      duplicate=request.withHeaders(org.http4s.Headers(request.headers.headers :+ Header.Raw(CIString("X-Account-Actor"),ponygirls.auth.AccountJson.actor("bob"))))
      duplicateResponse<-http.routes(ws).orNotFound(duplicate)
      _=assertEquals(duplicateResponse.status,Status.BadRequest)
      current<-accounts.resolve(RequestHeaders("ts.test:8445",cookie=Vector("__Host-haystack="+signed.session.secret)))
      view<-accounts.account(current)
      _=assertEquals(view.tokens,Vector.empty)
    }yield()})
  }}

  // ---- imperative accounts: the Haystack seam (design §9); behaviour itself is the shared contract ----

  private val Now=Instant.parse("2026-11-17T12:00:00Z")
  private val TotpSecret="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val TotpCode=Totp.code(Totp.decodeSecret(TotpSecret).get,Totp.stepAt(Now))
  private val UserPassword="synthetic imperative password"
  /** The one PBKDF2 hash of these cases: the declared admin's. */
  private lazy val adminHash=Password.hash(AlicePassword.toCharArray)
  /** Imperative password hashing is injected: one unsalted SHA-256 in the `Password` text format (the directory
    * validates the shape), so only the declared admin's login pays for PBKDF2. Never a production hasher. */
  private object FastHasher extends PasswordHasher {
    private val Salt=java.util.Base64.getEncoder.encodeToString(new Array[Byte](16))
    def hash(chars:Array[Char]):String=
      s"pbkdf2-sha256$$${Password.iterations}$$$Salt$$${java.util.Base64.getEncoder.encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(new String(chars).getBytes("UTF-8")))}"
    def verify(chars:Array[Char],encoded:String):Boolean=
      if(encoded==adminHash)Password.verify(chars,encoded) else Secrets.equal(encoded,hash(chars))
  }
  /** Alice is the declared admin with a browser login; `accounts` on with signup. */
  private def accountsConfig(dir:Path,requireApproval:Boolean):AuthConfig={
    val base=config(dir)
    val alice=base.users.head.copy(login=Some("alice"),passwordHashFile=Some(write(dir,"alice.password",adminHash)),admin=true)
    base.copy(users=base.users.updated(0,alice),accounts=Some(AccountsConfig(true,Some(write(dir,"accounts.key",Secrets.generate())),
      SignupConfig(true,requireApproval,100),EnrollmentConfig(false,86400),Some("Haystack test"),Vector.empty)))
  }
  private final class Seam(val server:ServerUnderTest,val auth:AtomicReference[Either[Throwable,Auth]],ws:WebSocketBuilder2[IO]) {
    val http:Http=server.http
    val accounts:AccountService=server.accounts
    def send(method:Method,path:String,body:Option[String],cookie:Option[String]=None,actor:Option[String]=None,
      origin:Boolean=true,bearer:Option[String]=None,fetchSite:Option[String]=None):IO[(Response[IO],String)]=
      exchange(method,path,body.map(text=>Stream.emits(text.getBytes(StandardCharsets.UTF_8)).covary[IO]),cookie,actor,origin,bearer,fetchSite)
    /** From a page on the opted-in plain-HTTP origin: no Origin or Fetch Metadata, only the account module's header. */
    def headerProof(method:Method,path:String,body:Option[String]):IO[(Response[IO],String)]={
      val headers=Vector(Header.Raw(CIString("Host"),"nb.test:8085"),Header.Raw(CIString(Sessions.AccountRequestHeader),Sessions.AccountRequestValue))++
        body.map(_=>Header.Raw(CIString("Content-Type"),"application/json"))
      val request=body.fold(Request[IO](method,Uri.unsafeFromString(path)))(text=>Request[IO](method,Uri.unsafeFromString(path)).withEntity(text))
      http.routes(ws).orNotFound(headers.foldLeft(request)((r,header)=>r.putHeaders(header))).flatMap(response=>response.bodyText.compile.string.map(response->_))
    }
    /** A POST whose body is held after the route admitted it, while `during` changes the configuration. */
    def held(path:String,body:String,cookie:Option[String],actor:Option[String])(during:IO[Unit]):IO[(Response[IO],String)]=for{
      entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
      stream=Stream.eval(entered.complete(())).drain ++ Stream.eval(release.get).drain ++ Stream.emits(body.getBytes(StandardCharsets.UTF_8)).covary[IO]
      fiber<-exchange(Method.POST,path,Some(stream),cookie,actor,true,None).start
      _<-entered.get
      _<-during
      _<-release.complete(())
      result<-fiber.joinWithNever
    }yield result
    private def exchange(method:Method,path:String,body:Option[Stream[IO,Byte]],cookie:Option[String],actor:Option[String],
      origin:Boolean,bearer:Option[String],fetchSite:Option[String]=None):IO[(Response[IO],String)]={
      val headers=Vector(Header.Raw(CIString("Host"),"ts.test:8445"))++Option.when(origin)(Header.Raw(CIString("Origin"),Secure))++
        cookie.map(secret=>Header.Raw(CIString("Cookie"),"__Host-haystack="+secret))++actor.map(id=>Header.Raw(CIString("X-Account-Actor"),AccountJson.actor(id)))++
        bearer.map(token=>Header.Raw(CIString("Authorization"),"Bearer "+token))++body.map(_=>Header.Raw(CIString("Content-Type"),"application/json"))++
        fetchSite.map(value=>Header.Raw(CIString("Sec-Fetch-Site"),value))
      val plain=Request[IO](method,Uri.unsafeFromString(path))
      val request=if(ApiClient.domain(path)) plain.putHeaders(ApiClient.accept) else body.fold(plain)(plain.withBodyStream(_))
      http.routes(ws).orNotFound(headers.foldLeft(request)((r,header)=>r.putHeaders(header))).flatMap { response=>
        (if(ApiClient.domain(path))ApiClient.text(path,response)else response.bodyText.compile.string).map(response->_)
      }
    }
    def login(name:String,password:String):IO[(Response[IO],String)]=
      send(Method.POST,"/api/account/v1/login",Some(s"""{"login":"$name","password":"$password"}"""))
    /** A sign-in from `client`, which the local reverse proxy (a loopback peer) names as the right-most `X-Forwarded-For` element. */
    def loginFrom(client:String,name:String,password:String):IO[(Response[IO],String)]={
      val proxy=Request.Connection(com.comcast.ip4s.SocketAddress(com.comcast.ip4s.IpAddress.fromString("127.0.0.1").get,com.comcast.ip4s.Port.fromInt(8445).get),
        com.comcast.ip4s.SocketAddress(com.comcast.ip4s.IpAddress.fromString("127.0.0.1").get,com.comcast.ip4s.Port.fromInt(50000).get),secure=false)
      val request=Request[IO](Method.POST,Uri.unsafeFromString("/api/account/v1/login")).withEntity(s"""{"login":"$name","password":"$password"}""")
        .putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Origin"),Secure),Header.Raw(CIString("Content-Type"),"application/json"),
          Header.Raw(CIString("X-Forwarded-For"),client)).withAttribute(Request.Keys.ConnectionInfo,proxy)
      http.routes(ws).orNotFound(request).flatMap(response=>response.bodyText.compile.string.map(response->_))
    }
    def signup(name:String):IO[(Response[IO],String)]=send(Method.POST,"/api/account/v1/signup",Some(
      s"""{"username":"$name","email":"$name@example.test","password":"$UserPassword","totpSecret":"$TotpSecret","totpCode":"$TotpCode","requireTotp":false}"""))
  }
  private def cookie(response:Response[IO]):String=
    response.headers.get(CIString("Set-Cookie")).map(_.head.value).getOrElse(fail("session cookie expected")).takeWhile(_!=';').dropWhile(_!='=').drop(1)
  private def code(body:String):String=io.circe.parser.parse(body).toOption.flatMap(_.hcursor.downField("error").get[String]("code").toOption).getOrElse(fail("error body expected"))
  private def seam(initial:Auth,indexingPolicy:IndexingPolicy=IndexingPolicy.defaults)(body:Seam=>IO[Unit]):Unit=run(adapter.store.use { store=>
    // The suite's own hasher is no PBKDF2: its hashes and checks reach the guard of every case through this hook.
    ImperativeRuntime.resource(Clock.fixed(Now,ZoneOffset.UTC),UnitsOpen.hasher(FastHasher)).use { runtime=>for{
      reference<-IO(new AtomicReference[Either[Throwable,Auth]](Right(initial)))
      server<-ServerUnderTest.start(store,initial,()=>reference.get().fold(throw _,identity),runtime,indexingPolicy,None)
      ws<-WebSocketBuilder2[IO]
      _<-body(new Seam(server,reference,ws))
    }yield()}
  })

  check("imperative signup waits for a declared admin's approval, then logs in, reads its profile and logs out; suspension and disable cut its session") { directory { dir=>
    val cfg=accountsConfig(dir,requireApproval=true);val on=Auth.load(cfg);val off=Auth.load(cfg.copy(accounts=None))
    val demoted=Auth.load(cfg.copy(users=cfg.users.updated(0,cfg.users.head.copy(admin=false)):+
      UserConfig("olga","human","Olga",Vector.empty,Some("olga"),cfg.users.head.passwordHashFile,true,admin=true)))
    seam(on) { h=>for{
      (applied,appliedBody)<-h.signup("carol")
      _=assertEquals((applied.status,appliedBody),(Status.Accepted,"""{"status":"pending"}"""))
      _=assert(applied.headers.get(CIString("Set-Cookie")).isEmpty)
      (early,earlyBody)<-h.login("carol",UserPassword)
      _=assertEquals((early.status,code(earlyBody)),(Status.Forbidden,"pending-approval"))
      (admin,_)<-h.login("alice",AlicePassword)
      _<-h.accounts.install(demoted)
      (stale,staleBody)<-h.held("/api/account/v1/admin/users/carol/approve","{}",Some(cookie(admin)),Some("alice"))(IO(h.auth.set(Right(demoted))))
      _=assertEquals((stale.status,code(staleBody)),(Status.Forbidden,"forbidden"))
      (stillPending,stillPendingBody)<-h.login("carol",UserPassword)
      _=assertEquals((stillPending.status,code(stillPendingBody)),(Status.Forbidden,"pending-approval"))
      _<-IO(h.auth.set(Right(on)))
      _<-h.accounts.install(on)
      (approved,approvedBody)<-h.send(Method.POST,"/api/account/v1/admin/users/carol/approve",Some("{}"),Some(cookie(admin)),Some("alice"))
      _=assertEquals((approved.status,approvedBody),(Status.Ok,"""{"ok":true}"""))
      (signed,signedBody)<-h.login("carol",UserPassword)
      _=assertEquals((signed.status,signedBody),(Status.Ok,io.circe.Json.obj("user"->AccountJson.user(ponygirls.auth.AccountUser("carol","human","carol",Some("carol"),None,true,ponygirls.auth.AccountOrigin.Imperative))).noSpaces))
      session=cookie(signed)
      (profile,profileBody)<-h.send(Method.GET,"/api/account/v1/profile",None,Some(session))
      profileJson=io.circe.parser.parse(profileBody).toOption.get.hcursor
      _=assertEquals(profile.status,Status.Ok)
      _=assertEquals((profileJson.get[String]("source").toOption,profileJson.get[Boolean]("admin").toOption,profileJson.get[String]("email").toOption),(Some("imperative"),Some(false),Some("carol@example.test")))
      captured<-h.accounts.resolve(RequestHeaders("ts.test:8445",cookie=Vector("__Host-haystack="+session)))
      _<-IO(h.auth.set(Right(off)))
      _<-h.accounts.live(captured).map(live=>assert(!live,"master off suspends the live socket's session"))
      (suspended,_)<-h.send(Method.GET,"/api/account/v1/profile",None,Some(session))
      _=assertEquals(suspended.status,Status.NotFound)
      _<-IO(h.auth.set(Right(on)))
      _<-h.accounts.live(captured).map(live=>assert(live,"suspension revokes nothing"))
      (out,outBody)<-h.send(Method.POST,"/api/account/v1/logout",Some("{}"),Some(session),Some("carol"))
      _=assertEquals((out.status,outBody),(Status.Ok,"""{"ok":true}"""))
      _=assert(out.headers.get(CIString("Set-Cookie")).exists(_.head.value.contains("Max-Age=0")))
      (again,_)<-h.login("carol",UserPassword)
      capturedAgain<-h.accounts.resolve(RequestHeaders("ts.test:8445",cookie=Vector("__Host-haystack="+cookie(again))))
      (disabled,_)<-h.send(Method.POST,"/api/account/v1/admin/users/carol/enabled",Some("""{"enabled":false}"""),Some(cookie(admin)),Some("alice"))
      _=assertEquals(disabled.status,Status.Ok)
      _<-h.accounts.live(capturedAgain).map(live=>assert(!live,"disable cuts the live socket's session"))
    }yield()}
  }}

  check("account boundary: Origin required, bearer refused, master off answers 404, the existing endpoints keep their bytes") { directory { dir=>
    val cfg=accountsConfig(dir,requireApproval=true);val on=Auth.load(cfg);val off=Auth.load(cfg.copy(accounts=None))
    seam(on) { h=>for{
      (noOrigin,noOriginBody)<-h.send(Method.POST,"/api/account/v1/signup",Some("{}"),origin=false)
      _=assertEquals((noOrigin.status,code(noOriginBody)),(Status.Forbidden,"forbidden"))
      (provenRead,_)<-h.headerProof(Method.GET,"/api/account/v1/policy",None)
      _=assertEquals(provenRead.status,Status.Ok,"an imperative read on the plain-HTTP origin accepts the account request header")
      (provenWrite,provenWriteBody)<-h.headerProof(Method.POST,"/api/account/v1/signup",Some("{}"))
      _=assertEquals((provenWrite.status,code(provenWriteBody)),(Status.Forbidden,"forbidden"),"an unauthenticated write still requires Origin")
      (bearer,bearerBody)<-h.send(Method.GET,"/api/account/v1/policy",None,bearer=Some(AliceToken))
      _=assertEquals((bearer.status,code(bearerBody)),(Status.Unauthorized,"unauthorized"))
      (policy,_)<-h.send(Method.GET,"/api/account/v1/policy",None)
      _=assertEquals(policy.status,Status.Ok)
      (loginOn,loginOnBody)<-h.login("alice",AlicePassword)
      session=cookie(loginOn)
      (issued,issuedBody)<-h.send(Method.POST,"/api/account/v1/tokens",Some("""{"name":"cli","scopes":["api"]}"""),Some(session),Some("alice"))
      _=assertEquals((issued.status,io.circe.parser.parse(issuedBody).toOption.flatMap(_.asObject).map(_.keys.toSet)),(Status.Ok,Some(Set("token","secret"))))
      (rootOn,rootOnBody)<-h.send(Method.GET,"/api/account/v1",None,Some(session))
      (suspendedSignup,suspendedSignupBody)<-h.held("/api/account/v1/signup",
        s"""{"username":"dora","email":"dora@example.test","password":"$UserPassword","totpSecret":"$TotpSecret","totpCode":"$TotpCode","requireTotp":false}""",
        None,None)(IO(h.auth.set(Right(off))))
      (policyOff,policyOffBody)<-h.send(Method.GET,"/api/account/v1/policy",None)
      (signupOff,signupOffBody)<-h.signup("dora")
      _=assertEquals(Vector(suspendedSignup.status->suspendedSignupBody,policyOff.status->policyOffBody,signupOff.status->signupOffBody),
        Vector.fill(3)(Status.NotFound->AccountJson.failure("not-found").noSpaces))
      (loginOff,loginOffBody)<-h.login("alice",AlicePassword)
      (rootOff,rootOffBody)<-h.send(Method.GET,"/api/account/v1",None,Some(session))
      _=assertEquals(Vector(loginOff.status->loginOffBody,rootOff.status->rootOffBody),Vector(loginOn.status->loginOnBody,rootOn.status->rootOnBody))
      (out,outBody)<-h.send(Method.POST,"/api/account/v1/logout",Some("{}"),Some(cookie(loginOff)),Some("alice"))
      _=assertEquals((out.status,outBody),(Status.Ok,"""{"ok":true}"""))
      _<-IO(h.auth.set(Right(on)))
      (dora,doraBody)<-h.login("dora",UserPassword)
      _=assertEquals((dora.status,code(doraBody)),(Status.Unauthorized,"unauthorized"),"the suspended signup created no application")
    }yield()}
  }}

  check("indexing administration is independent of signup and refuses a demoted admin after a held request body") { directory { dir=>
    val cfg=accountsConfig(dir,requireApproval=true).copy(accounts=None)
    val admin=Auth.load(cfg)
    val demoted=Auth.load(cfg.copy(users=cfg.users.map(_.copy(admin=false))))
    val self="/api/account/v1/indexing"
    val indexUsers="/api/account/v1/admin/indexing"
    def body(overrideChoice:String):String=io.circe.Json.obj("userId"->io.circe.Json.fromString("bot"),
      "override"->io.circe.Json.fromString(overrideChoice),"currentPassword"->io.circe.Json.fromString(AlicePassword)).noSpaces
    def bot(raw:String)=io.circe.parser.parse(raw).toOption.get.hcursor.get[Vector[io.circe.Json]]("users").toOption.get
      .find(_.hcursor.get[String]("userId")==Right("bot")).get.hcursor
    seam(admin,IndexingPolicy(false,false,false)) { h=>for{
      (signed,_)<-h.login("alice",AlicePassword)
      session=Some(cookie(signed)); actor=Some("alice")
      (fresh,profile)<-h.send(Method.GET,self,None,session)
      fields=io.circe.parser.parse(profile).toOption.get.hcursor
      _=assertEquals((fresh.status,fields.get[Boolean]("admin"),fields.get[Boolean]("enabled")),(Status.Ok,Right(true),Right(false)))
      _=assertEquals(fresh.headers.get(CIString("Cache-Control")).map(_.head.value),Some("no-store"))
      (missingOrigin,_)<-h.send(Method.POST,indexUsers,Some(body("enabled")),session,actor,origin=false,fetchSite=Some("same-origin"))
      (bearer,_)<-h.send(Method.GET,indexUsers,None,bearer=Some(AliceToken))
      (legacy,_)<-h.send(Method.GET,"/api/account/v1/admin/users",None,session)
      (unexpectedBody,_)<-h.send(Method.GET,self,Some("{}"),session)
      _=assertEquals(Vector(missingOrigin.status,bearer.status,legacy.status,unexpectedBody.status),
        Vector(Status.Forbidden,Status.Unauthorized,Status.NotFound,Status.BadRequest))
      (forced,forcedBody)<-h.send(Method.POST,indexUsers,Some(body("enabled")),session,actor)
      _=assertEquals((forced.status,forcedBody),(Status.Ok,"""{"ok":true}"""))
      (listed,listedBody)<-h.send(Method.GET,indexUsers,None,session)
      _=assertEquals((listed.status,bot(listedBody).get[Boolean]("enabled")),(Status.Ok,Right(true)))
      _<-h.accounts.install(demoted)
      (stale,staleBody)<-h.held(indexUsers,body("inherit"),session,actor)(IO(h.auth.set(Right(demoted))))
      _=assertEquals((stale.status,code(staleBody)),(Status.Forbidden,"forbidden"))
      _<-IO(h.auth.set(Right(admin)))
      (_,stillForced)<-h.send(Method.GET,indexUsers,None,session)
      _=assertEquals(bot(stillForced).get[String]("override"),Right("enabled"))
    }yield()}
  }}

  check("a retained author id cannot be registered and a reload whose declared login collides with an imperative account fails closed") { directory { dir=>
    val cfg=accountsConfig(dir,requireApproval=false)
    seam(Auth.load(cfg)) { h=>for{
      _<-h.server.storage.items.commit(TestSupport.op("p:retained"),haystack.domain.Principal("erin","agent","removed"),TestSupport.Now)
      (retained,retainedBody)<-h.signup("erin")
      _=assertEquals((retained.status,code(retainedBody)),(Status.Conflict,"username-unavailable"))
      (created,_)<-h.signup("frank")
      _=assertEquals(created.status,Status.Ok)
      colliding=cfg.copy(users=cfg.users:+UserConfig("frank-ops","human","Frank",Vector.empty,Some("Frank"),cfg.users.head.passwordHashFile,true))
      reloaded<-h.accounts.reloaded(IO(Auth.load(colliding)))
      _=assertEquals(reloaded.left.toOption,Some(AccountFailure("config")))
      _<-IO(h.auth.set(reloaded))
      (closed,closedBody)<-h.send(Method.GET,"/api/v1/whoami",None,bearer=Some(AliceToken),origin=false)
      _=assertEquals((closed.status,closedBody.contains("\"unavailable\"")),(Status.ServiceUnavailable,true))
    }yield()}
  }}

  check("every identity the items name is retained: the creator, the author of an earlier revision, the principal of a refused write, and each in another letter case") { directory { dir=>
    seam(Auth.load(accountsConfig(dir,requireApproval=false))) { h=>
      val items=h.server.storage.items
      def principal(name:String)=haystack.domain.Principal(name,"agent","removed")
      for{
        _<-items.commit(TestSupport.op("p:edited"),principal("gina"),TestSupport.Now)
        _<-items.commit(TestSupport.op("p:edited",1L,TestSupport.doc("edited")),principal("Heidi"),TestSupport.Later)
        _<-items.commit(TestSupport.op("p:edited",2L,TestSupport.doc("edited again")),principal("ivan"),TestSupport.Later)
        // Judy wrote nothing: the outcome recorded under her name is a refusal.
        refused<-items.commit(TestSupport.op("p:edited",9L),principal("JUDY"),TestSupport.Later).attempt
        _=assertEquals(refused.left.toOption.collect { case fault:haystack.domain.Fault=>fault.code },Some("conflict"))
        taken<-Vector("gina","heidi","ivan","judy").traverse(name=>h.signup(name).map((response,body)=>(name,response.status,code(body))))
        _=assertEquals(taken,Vector("gina","heidi","ivan","judy").map(name=>(name,Status.Conflict,"username-unavailable")))
        (free,_)<-h.signup("karl")
        _=assertEquals(free.status,Status.Ok)
      }yield()
    }
  }}

  check("a sign-in of an in-service account whose password lock holds answers as one of an unknown name: status, body and every header, no Retry-After") { directory { dir=>
    seam(Auth.load(accountsConfig(dir,requireApproval=false))) { h=>
      def answer(reply:(Response[IO],String)):(Int,String,Vector[(String,String)])=
        (reply._1.status.code,reply._2,reply._1.headers.headers.map(header=>header.name.toString->header.value).toVector)
      for{
        (created,_)<-h.signup("carol")
        _=assertEquals(created.status,Status.Ok)
        wrong<-(1 to ponygirls.auth.LockSchedule.Password.threshold).toVector.traverse(n=>h.loginFrom(s"198.51.100.$n","carol","synthetic wrong password"))
        _=assertEquals(wrong.map(_._1.status),Vector.fill(ponygirls.auth.LockSchedule.Password.threshold)(Status.Unauthorized))
        locked<-h.loginFrom("192.0.2.1","carol",UserPassword)
        unknown<-h.loginFrom("192.0.2.2","nobody",UserPassword)
        (lockedWhole,unknownWhole)=(answer(locked),answer(unknown))
        differing=(lockedWhole._3.map(_._1)++unknownWhole._3.map(_._1)).distinct.filter(name=>lockedWhole._3.filter(_._1==name)!=unknownWhole._3.filter(_._1==name))
        _=assert(lockedWhole==unknownWhole,s"the locked account's reply differs from the unknown name's: status ${lockedWhole._1} for ${unknownWhole._1}, "+
          s"body ${lockedWhole._2.length} for ${unknownWhole._2.length} characters, equal ${lockedWhole._2==unknownWhole._2}; headers differing: ${differing.mkString(",")}")
        _=assertEquals((locked._1.status,locked._1.headers.get(CIString("Retry-After"))),(Status.Unauthorized,None))
      }yield()
    }
  }}

  check("a reload that finds a token's digest file missing, or a FIFO there, fails closed at once: requests that need the credentials answer 503 until a reload repairs it") { directory { dir=>
    val cfg=config(dir);val alice=Path.of(cfg.users.head.tokens.head.hashFile);val digest=java.nio.file.Files.readString(alice)
    val unreadable=Some(haystack.domain.Fault("config","unreadable credential file"))
    // Main's reload: the next configuration through `reloaded`, its result published as the reference requests read.
    seam(Auth.load(cfg)) { h=>
      val reload=h.accounts.reloaded(IO.blocking(Auth.load(cfg))).flatTap(result=>IO(h.auth.set(result)))
      val whoami=h.send(Method.GET,"/api/v1/whoami",None,bearer=Some(AliceToken),origin=false).map((response,body)=>(response.status,body.contains("\"unavailable\"")))
      for{
        _<-IO.blocking(java.nio.file.Files.delete(alice))
        missing<-reload
        _=assertEquals(missing.left.toOption,unreadable)
        closed<-whoami
        _=assertEquals(closed,(Status.ServiceUnavailable,true))
        _<-IO.blocking(java.nio.file.Files.writeString(alice,digest))
        repaired<-reload
        _=assert(repaired.isRight,"the repaired reload was refused")
        open<-whoami
        _=assertEquals(open,(Status.Ok,false))
        _<-IO.blocking(java.nio.file.Files.delete(alice))
        fifo<-IO.blocking(Fifo.make(alice))
        // No writer: a reload that opens the FIFO blocks until the probe's bound and its release.
        probed<-Fifo.probe(fifo)(reload)
        fromFifo=probed.fold(reason=>fail(s"the reload at a FIFO digest path: $reason"),identity)
        _=assertEquals(fromFifo.left.toOption,unreadable)
        closedAgain<-whoami
        _=assertEquals(closedAgain,(Status.ServiceUnavailable,true))
        // The public endpoints do not depend on the credentials: they keep answering and do not show the failed reload.
        (health,_)<-h.send(Method.GET,"/api/v1/health",None,origin=false)
        (versions,_)<-h.send(Method.GET,"/api/versions",None,origin=false)
        _=assertEquals((health.status,versions.status),(Status.Ok,Status.Ok))
      }yield()
    }
  }}
}
class MemoryAccountHttpTest extends AccountHttpContract(MemoryStorageAdapter)
class PostgresAccountHttpTest extends AccountHttpContract(PostgresStorageAdapter)
class ClickHouseAccountHttpTest extends AccountHttpContract(ClickHouseStorageAdapter)
