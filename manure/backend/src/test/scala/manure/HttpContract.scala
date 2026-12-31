package manure

import cats.effect.{Deferred,IO,Resource}
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import org.http4s.{Header,Headers,Method,Request,Uri}
import ponygirls.wire.Ueba
import org.typelevel.ci.CIString
import manure.{api => wire}
import ponygirls.retrieval.UnavailableReason
import ponygirls.auth.http4s.{AccountFrames,AccountWire}
import ponygirls.auth.{AccountJson,CredentialGate,FastPasswordHasher,IndexingPolicy,PasswordHasher,Secrets,Totp}
import com.comcast.ip4s.{Host,Port}
import org.http4s.ember.server.EmberServerBuilder
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import munit.FunSuite

/** Actual http4s adapter + real FS, over the in-memory store and over real PG; target-process/socket/browser legs are
  * additional suites, not substituted by these controlled request tests.
  */
abstract class HttpContract(leg: StoreLeg) extends FunSuite with ponygirls.auth.DerivationsOutsideUnits:
  private def request(method: Method,path: String,token: Option[String] = None,origin: Option[String] = None): Request[IO] =
    var r = Request[IO](method,Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString("Host"),"127.0.0.1:47329"))
    if path.startsWith("/api/account/") || path.startsWith("/api/models/") then r = r.putHeaders(TestWire.accept)
    token.foreach(v => r = r.putHeaders(Header.Raw(CIString("Authorization"),"Bearer " + v)))
    origin.foreach(v => r = r.putHeaders(Header.Raw(CIString("Origin"),v)))
    r
  private val gate = CredentialGate.resource.use(IO.pure).unsafeRunSync()
  /** The test hasher the helpers give their account planes, as the guard sees it (`UnitsOpen.hasher`): a hash or a
    * check it makes on a thread that is running the work of a unit of the store fails the case. The helpers name it
    * as they did. PBKDF2 needs no such passing: the guard sees it where it is computed. */
  private val FastPasswordHasher: PasswordHasher = ponygirls.auth.UnitsOpen.hasher(ponygirls.auth.FastPasswordHasher)
  private def app(f: BackendFixture,adjust: Config => Config = c => c,hasher: PasswordHasher = FastPasswordHasher): Http =
    adapter(f,f.metadata,f.artifacts,adjust,hasher)
  private def adapter(f: BackendFixture,metadata: Metadata,artifacts: Artifacts,adjust: Config => Config,hasher: PasswordHasher): Http =
    val config = adjust(f.config.copy(apiOrigin=ApiOrigin.parse("http://127.0.0.1:47329"),port=47329))
    val auth = new Auth(config.users,config.accounts)
    val search = SearchFixture.query(f.backend.stores(config).search,f.lease,config,auth,f.clock,new SearchProjection(config),None)
    val accounts = AccountFixture.accounts(metadata,auth)
    AccountFixture.http(config,artifacts,BackendFixture.catalogue(artifacts,config.limits,f.clock),auth,f.clock,search,accounts,
      metadata,gate,hasher,BackendFixture.unmeasured)
  /** The adapter over accounts and artifacts that count the metadata transactions they start (on PostgreSQL each one
      * pooled database transaction); `afterCommit` follows the commit of the n-th of them. */
  private final class Counted(val http: Http,transactions: AtomicInteger):
    /** The response of `request`, its body drained, and the transactions it took. */
    def run(request: Request[IO]): IO[(org.http4s.Response[IO],Array[Byte],Int)] = for
      _ <- IO(transactions.set(0))
      response <- http.app.run(request)
      bytes <- response.body.compile.to(Array)
    yield (response,bytes,transactions.get())
  private def counted(f: BackendFixture,afterCommit: Int => IO[Unit] = _ => IO.unit,adjust: Config => Config = c => c): IO[Counted] = Semaphore[IO](1L).map { exclusion =>
    val transactions = new AtomicInteger
    val metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] =
        IO(transactions.incrementAndGet()).flatMap(n => f.metadata.transaction(body).flatTap(_ => afterCommit(n)))
      def read[A](body: MetadataReads => A): IO[A] = transaction(body)
    new Counted(adapter(f,metadata,TestArtifacts(metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults),adjust,FastPasswordHasher),transactions)
  }
  private val commandRequestId = UUID.fromString("01234567-89ab-4def-8123-456789abcdef")
  private def command(c: wire.Command,token: Option[String],origin: Option[String] = None): Request[IO] =
    TestWire.post(request(Method.POST,"/api/current",token,origin),envelope(c))
  private def browserLogin(h: Http): IO[org.http4s.Response[IO]] = h.app.run(
    TestWire.account(request(Method.POST,"/api/account/v1/login",None,Some(Api)),"""{"login":"owner","password":"fixture-password"}"""))
  private def browserCookie(h: Http): IO[String] = browserLogin(h).map { response =>
    assertEquals(response.status.code,200)
    response.headers.headers.find(_.name == CIString("Set-Cookie")).get.value.takeWhile(_ != ';')
  }
  private def run(body: (BackendFixture,Http) => IO[Unit]): Unit = leg.resource.use(f => body(f,app(f))).unsafeRunSync()
  test("account settings requires browser authentication and static bearer cookies are not sessions") { run { (f,h) => for
    account <- h.app.run(request(Method.GET,"/api/account/v1"))
    _ <- IO(assertEquals(account.status.code,401))
    cookie <- h.app.run(command(wire.Command.Whoami(),None).putHeaders(Header.Raw(CIString("Cookie"),"manure-dev="+f.token)))
    _ <- IO(assertEquals(cookie.status.code,401))
    legacy <- h.app.run(command(wire.Command.Login(f.token),None,Some("http://127.0.0.1:47329")))
    _ <- IO { assertEquals(legacy.status.code,400); assert(!legacy.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
  yield () }}
  test("the account read authenticates its session cookie in its own transaction; any other credential is refused as before") { run { (f,_) => for
    c <- counted(f)
    cookie <- browserCookie(c.http)
    account = request(Method.GET,"/api/account/v1")
    (read,body,transactions) <- c.run(account.putHeaders(Header.Raw(CIString("Cookie"),cookie)))
    (bearer,_,bearerTransactions) <- c.run(request(Method.GET,"/api/account/v1",Some(f.token)))
    (ambiguous,_,ambiguousTransactions) <- c.run(request(Method.GET,"/api/account/v1",Some(f.token)).putHeaders(Header.Raw(CIString("Cookie"),cookie)))
    (anonymous,_,anonymousTransactions) <- c.run(account)
    _ <- AccountFixture.accounts(f.metadata,f.auth).logout(cookie.split("=",2)(1))
    (stale,_,staleTransactions) <- c.run(account.putHeaders(Header.Raw(CIString("Cookie"),cookie)))
    _ <- IO {
      assertEquals(read.status.code,200)
      assertEquals(headerOf(read,"Content-Type"),Some(Ueba.MediaType))
      assertEquals(AccountWire.decodeResponse("GET","/api/account/v1",read.status.code,body).toOption.get.hcursor.downField("user").get[String]("login").toOption,Some("owner"))
      assertEquals(read.headers.headers.filter(_.name == CIString("Set-Cookie")).map(_.value.takeWhile(_ != ';')),List(cookie))
      // A bearer is looked up and then refused; nothing is looked up for two credentials or none.
      assertEquals((bearer.status.code,bearerTransactions),(401,1))
      assertEquals((ambiguous.status.code,ambiguousTransactions),(400,0))
      assertEquals((anonymous.status.code,anonymousTransactions),(401,0))
      assertEquals((stale.status.code,staleTransactions),(401,1))
      Vector(bearer,ambiguous,anonymous,stale).foreach(response => assert(!response.headers.headers.exists(_.name == CIString("Set-Cookie"))))
      assertEquals(transactions,1)
    }
  yield () }}
  test("domain dispatch rejects a session logged out while its Whoami body is held") { run { (f,h) =>
    val deadline = 10.seconds
    for
      cookie <- browserCookie(h)
      bodyStarted <- Deferred[IO,Unit]
      releaseBody <- Deferred[IO,Unit]
      original = command(wire.Command.Whoami(),None).putHeaders(Header.Raw(CIString("Cookie"),cookie))
      held = original.withBodyStream(fs2.Stream.eval(bodyStarted.complete(()).void *> releaseBody.get).drain ++ original.body)
      response <- Resource.make(h.app.run(held).start)(running => releaseBody.complete(()).void *> running.cancel).use { running => for
        _ <- bodyStarted.get
        logout <- h.app.run(TestWire.account(request(Method.POST,"/api/account/v1/logout",None,Some(Api)),"{}")
          .putHeaders(Header.Raw(CIString("Cookie"),cookie),Header.Raw(CIString("X-Account-Actor"),ponygirls.auth.AccountJson.actor(f.identity.userId))))
        _ <- IO(assertEquals(logout.status.code,200))
        _ <- releaseBody.complete(())
        response <- running.joinWithNever
      yield response }.timeout(deadline)
      body <- TestWire.answer(response)
      _ <- IO {
        assertEquals(response.status.code,401)
        assertEquals(body.result.asInstanceOf[wire.Result.Error].failure.code,wire.ErrorCode.Unauthorized)
        assert(!response.headers.headers.exists(_.name == CIString("Set-Cookie")))
      }
    yield ()
  }}
  test("a revoked bearer cannot dispatch even a public command after its body is read") { run { (f,h) =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    val actor = Vector(AccountJson.actor(f.identity.userId))
    for
      cookie <- browserCookie(h)
      session = cookie.split("=",2)(1)
      issued <- accounts.issue(session,"short-lived",actor)
      original = command(wire.Command.Version(),Some(issued.secret))
      before <- h.app.run(original)
      revoke = accounts.revoke(session,issued.token.id,actor)
      after <- h.app.run(original.withBodyStream(fs2.Stream.eval(revoke).drain ++ original.body))
      answer <- TestWire.answer(after)
      _ <- IO {
        assertEquals((before.status.code,after.status.code),(200,401))
        assertEquals(answer.requestId,commandRequestId)
        assert(!after.headers.headers.exists(_.name == CIString("Set-Cookie")))
      }
    yield ()
  }}
  test("a session ended just after admission receives neither a Models answer nor the plane's own refusal") { run { (f,h) =>
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    val root = ponygirls.retrieval.ModelsPlane.Root
    def check(path: String,status: Int): IO[Unit] = for
      cookie <- browserCookie(h)
      asked = request(Method.GET,path).putHeaders(Header.Raw(CIString("Cookie"),cookie))
      boundary <- counted(f)
      (legacy,empty,work) <- boundary.run(asked.putHeaders(Header.Raw(CIString("Accept"),"application/json")))
      _ <- IO {
        assertEquals((legacy.status.code,empty.length,work),(406,0,0))
        assertEquals((headerOf(legacy,"Cache-Control"),cookiesSet(legacy)),(Some("no-store"),Vector.empty[String]))
      }
      live <- h.app.run(asked)
      revoking <- counted(f,n => if n == 1 then accounts.logout(cookie.split("=",2)(1)) else IO.unit)
      (revoked,_,units) <- revoking.run(asked)
      _ <- IO {
        assertEquals(live.status.code,status)
        assertEquals(live.headers.headers.exists(_.name == CIString("Set-Cookie")),status == 200)
        assertEquals((revoked.status.code,units),(401,2))
        assert(!revoked.headers.headers.exists(_.name == CIString("Set-Cookie")))
      }
    yield ()
    check(root,200) *> check(root + "/missing",404)
  }}
  test("chunk admission spends the same user window as an account mutation before either request reads its body") { run { (f,_) =>
    val h = app(f,_.copy(rateLimitPerMinute=1))
    val origin = "http://127.0.0.1:47329"
    val id = "a"*32
    for
      cookie <- browserCookie(h)
      pulled <- Deferred[IO,Unit]
      body = fs2.Stream.eval(pulled.complete(()).void).drain
      chunk = request(Method.PUT,s"/api/current/artifacts/$id/chunks",Some(f.token)).withBodyStream(body).putHeaders(TestWire.accept)
      denied <- h.app.run(chunk.putHeaders(Header.Raw(CIString("Origin"),"https://other.invalid")))
      missingPath <- h.app.run(chunk)
      logout = request(Method.POST,"/api/account/v1/logout",None,Some(origin)).withBodyStream(body).putHeaders(
        Header.Raw(CIString("Cookie"),cookie),Header.Raw(CIString("Content-Type"),Ueba.MediaType))
      limited <- h.app.run(logout)
      read <- h.app.run(request(Method.GET,"/api/account/v1").putHeaders(Header.Raw(CIString("Cookie"),cookie)))
      consumed <- pulled.tryGet
      _ <- IO {
        assertEquals((denied.status.code,missingPath.status.code,limited.status.code,read.status.code),(403,400,429,200))
        assertEquals(consumed,None)
      }
    yield ()
  }}
  test("stale browser cookies do not prevent public shell loading and password reauthentication") { run { (f,h) => for
    cookie <- browserCookie(h)
    _ <- AccountFixture.accounts(f.metadata,f.auth).logout(cookie.split("=",2)(1))
    shell <- h.app.run(request(Method.GET,"/").putHeaders(Header.Raw(CIString("Cookie"),cookie)))
    _ <- IO(assertEquals(shell.status.code,200))
    relogin <- h.app.run(TestWire.account(request(Method.POST,"/api/account/v1/login",None,Some(Api)),
      """{"login":"owner","password":"fixture-password"}""").putHeaders(Header.Raw(CIString("Cookie"),cookie)))
    _ <- IO(assertEquals(relogin.status.code,200))
  yield () }}
  test("account mutations reject a stale settings actor before any token effect") { run { (f,h) => for
    cookie <- browserCookie(h)
    response <- h.app.run(TestWire.account(request(Method.POST,"/api/account/v1/tokens",None,Some(Api)),
      """{"name":"stale-owner","scopes":["api"]}""").putHeaders(Header.Raw(CIString("Cookie"),cookie),Header.Raw(CIString("X-Account-Actor"),"0"*64)))
    _ <- IO(assertEquals(response.status.code,409))
    tokens <- AccountFixture.accounts(f.metadata,f.auth).read(cookie.split("=",2)(1))
    _ <- IO(assert(!tokens._2.exists(_.name == "stale-owner")))
  yield () }}
  test("settings actor from owner A cannot issue/revoke/logout after another tab changes the cookie to owner B") { run { (f,_) =>
    val owner = f.config.users.find(_.id == f.identity.userId).get
    val h = app(f,c => c.copy(users=c.users :+ owner.copy(id="owner-B",tokens=Vector.empty,login=Some("owner-B"))))
    def account(method: Method,path: String,cookie: String,actors: Vector[String],body: String): Request[IO] =
      val req = TestWire.account(request(method,path,None,Some(Api)),body).putHeaders(Header.Raw(CIString("Cookie"),cookie))
      req.withHeaders(org.http4s.Headers(req.headers.headers ++ actors.map(value => Header.Raw(CIString("X-Account-Actor"),value))))
    for
      cookieA <- browserCookie(h)
      settingsA <- h.app.run(account(Method.GET,"/api/account/v1",cookieA,Vector.empty,""))
      actorA <- TestWire.readAccount(settingsA).map(_.hcursor.downField("user").get[String]("actor").toOption.get)
      loginB <- h.app.run(TestWire.account(request(Method.POST,"/api/account/v1/login",None,Some(Api)),"""{"login":"owner-B","password":"fixture-password"}"""))
      cookieB = loginB.headers.headers.find(_.name == CIString("Set-Cookie")).get.value.takeWhile(_ != ';')
      actorB = ponygirls.auth.AccountJson.actor("owner-B")
      _ <- Vector((Vector(actorA),409),(Vector.empty,400),(Vector(actorB,actorB),400),(Vector("invalid"),400)).traverse_ { (actors,status) =>
        h.app.run(account(Method.POST,"/api/account/v1/tokens",cookieB,actors,"""{"name":"stale-settings","scopes":["api"]}""")).flatMap(r => IO(assertEquals(r.status.code,status)))
      }
      listed <- h.app.run(account(Method.GET,"/api/account/v1",cookieB,Vector.empty,""))
      listing <- TestWire.readAccount(listed)
      _ <- IO(assertEquals(listing.hcursor.get[Vector[io.circe.Json]]("tokens").toOption.get,Vector.empty))
      issued <- h.app.run(account(Method.POST,"/api/account/v1/tokens",cookieB,Vector(actorB),"""{"name":"owner-B","scopes":["api"]}"""))
      token <- TestWire.readAccount(issued,Method.POST,"/tokens")
      id = token.hcursor.downField("token").get[String]("id").toOption.get
      revoked <- h.app.run(account(Method.POST,s"/api/account/v1/tokens/$id/revoke",cookieB,Vector(actorA),"{}"))
      logout <- h.app.run(account(Method.POST,"/api/account/v1/logout",cookieB,Vector(actorA),"{}"))
      intact <- h.app.run(account(Method.GET,"/api/account/v1",cookieB,Vector.empty,""))
      intactBody <- TestWire.readAccount(intact)
      _ <- IO {
        assertEquals(revoked.status.code,409); assertEquals(logout.status.code,409); assertEquals(intact.status.code,200)
        assertEquals(intactBody.hcursor.downField("tokens").downArray.get[Boolean]("revoked").toOption,Some(false))
      }
    yield ()
  }}
  test("account HTTP login/settings/one-time token/revoke/logout share only browser session authority") { run { (f,h) =>
    def account(method: Method,path: String,cookie: String,body: String): Request[IO] =
      TestWire.account(request(method,path,None,Some(Api)),body)
        .putHeaders(Header.Raw(CIString("Cookie"),cookie),
          Header.Raw(CIString("X-Account-Actor"),ponygirls.auth.AccountJson.actor(f.identity.userId)))
    for
      login <- browserLogin(h)
      loginBody <- TestWire.readAccount(login,Method.POST,"/login").map(_.noSpaces)
      cookie <- IO {
        assertEquals(login.status.code,200)
        assert(!loginBody.contains(f.token)); assert(!loginBody.contains("fixture-password"))
        val value = login.headers.headers.find(_.name == CIString("Set-Cookie")).get.value
        assert(value.contains("Max-Age=34560000")); assert(value.contains("HttpOnly; SameSite=Strict")); assert(!value.contains("Domain="))
        value.takeWhile(_ != ';')
      }
      settings <- h.app.run(account(Method.GET,"/api/account/v1",cookie,""))
      settingsBody <- TestWire.readAccount(settings)
      _ <- IO {
        assertEquals(settings.status.code,200)
        assertEquals(settingsBody.hcursor.downField("user").get[String]("id").toOption,Some(f.identity.userId))
        assertEquals(settingsBody.hcursor.downField("tokens").downArray.get[String]("source").toOption,Some("configured"))
      }
      issue <- h.app.run(account(Method.POST,"/api/account/v1/tokens",cookie,"""{"name":"terminal","scopes":["api"]}"""))
      issued <- TestWire.readAccount(issue,Method.POST,"/tokens")
      secret = issued.hcursor.get[String]("secret").toOption.get
      id = issued.hcursor.downField("token").get[String]("id").toOption.get
      _ <- IO(assertEquals(issue.status.code,200))
      who <- h.app.run(command(wire.Command.Whoami(),Some(secret)))
      _ <- IO(assertEquals(who.status.code,200))
      _ <- Vector(
        request(Method.GET,"/api/account/v1",Some(secret)),
        request(Method.GET,"/api/account/v1",Some(f.token)),
        command(wire.Command.Whoami(),Some(cookie.split("=",2)(1))),
        command(wire.Command.Whoami(),None).putHeaders(Header.Raw(CIString("Cookie"),"manure-dev="+secret))
      ).traverse_(r => h.app.run(r).flatMap(response => IO(assertEquals(response.status.code,401))))
      immutable <- h.app.run(account(Method.POST,"/api/account/v1/tokens/primary/revoke",cookie,"{}"))
      unknown <- h.app.run(account(Method.POST,"/api/account/v1/tokens/unknown/revoke",cookie,"{}"))
      invalidScope <- h.app.run(account(Method.POST,"/api/account/v1/tokens",cookie,"""{"name":"terminal","scopes":["admin"]}"""))
      _ <- IO { assertEquals(immutable.status.code,403); assertEquals(unknown.status.code,404); assertEquals(invalidScope.status.code,403) }
      listed <- h.app.run(account(Method.GET,"/api/account/v1",cookie,""))
      listedBody <- TestWire.readAccount(listed).map(_.noSpaces)
      _ <- IO { assert(!listedBody.contains(secret)); assert(listedBody.contains(id)) }
      revoke <- h.app.run(account(Method.POST,s"/api/account/v1/tokens/$id/revoke",cookie,"{}"))
      replay <- h.app.run(command(wire.Command.Whoami(),Some(secret)))
      logout <- h.app.run(account(Method.POST,"/api/account/v1/logout",cookie,"{}"))
      sessionReplay <- h.app.run(account(Method.GET,"/api/account/v1",cookie,""))
      configured <- h.app.run(command(wire.Command.Whoami(),Some(f.token)))
      _ <- IO {
        assertEquals(revoke.status.code,200); assertEquals(replay.status.code,401); assertEquals(logout.status.code,200)
        assertEquals(sessionReplay.status.code,401); assertEquals(configured.status.code,200)
        Vector(login,settings,issue,immutable,unknown,invalidScope,listed,revoke,logout,sessionReplay).foreach { response =>
          assert(response.headers.headers.exists(x => x.name == CIString("Cache-Control") && x.value == "no-store"))
        }
      }
    yield ()
  }}
  test("imperative signup, approval, login, profile, search and logout through the owner-key mapping in path mode") { run { (f,_) =>
    val origin = "http://127.0.0.1:47329"
    val key = Files.writeString(f.rootPath.resolveSibling("accounts.key"),Secrets.generate())
    val h = app(f,c => c.copy(users=c.users.map(u => if u.login.contains("loginonly") then u.copy(admin=true) else u),
      accounts=Some(AccountsConfig(true,Some(key),AccountSignupConfig(true,true,100),AccountsConfig.defaultEnrollment,"Manure (127.0.0.1)",Vector.empty))))
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    def account(method: Method,path: String,body: Option[String],cookie: Option[String],owner: Option[String]): Request[IO] =
      val base = request(method,"/api/account/v1" + path,None,Some(origin))
      val withBody = body.fold(base)(b => TestWire.account(base,b))
      withBody.putHeaders((cookie.map(v => Header.Raw(CIString("Cookie"),v)) ++ owner.map(id => Header.Raw(CIString("X-Account-Actor"),AccountJson.actor(id)))).toSeq.map(Header.ToRaw.rawToRaw)*)
    def setCookie(response: org.http4s.Response[IO]): Option[String] =
      response.headers.headers.find(_.name == CIString("Set-Cookie")).map(_.value.takeWhile(_ != ';'))
    val login = account(Method.POST,"/login",Some("""{"login":"alice","password":"synthetic alice password"}"""),None,None)
    for
      signup <- h.app.run(account(Method.POST,"/signup",Some(s"""{"username":"alice","email":"alice@example.test","password":"synthetic alice password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}"""),None,None))
      signupBody <- TestWire.readAccount(signup,Method.POST,"/signup").map(_.noSpaces)
      pending <- h.app.run(login)
      pendingBody <- TestWire.readAccount(pending,Method.POST,"/login")
      _ <- IO {
        assertEquals((signup.status.code,signupBody,setCookie(signup)),(202,"""{"status":"pending"}""",None))
        assertEquals((pending.status.code,pendingBody.hcursor.downField("error").get[String]("code").toOption),(403,Some("pending-approval")))
      }
      adminLogin <- h.app.run(account(Method.POST,"/login",Some("""{"login":"loginonly","password":"fixture-password"}"""),None,None))
      approved <- h.app.run(account(Method.POST,"/admin/users/alice/approve",Some("{}"),setCookie(adminLogin),Some("loginonly")))
      signedIn <- h.app.run(login)
      cookie = setCookie(signedIn).get
      profile <- h.app.run(account(Method.GET,"/profile",None,Some(cookie),None)).flatMap(TestWire.readAccount(_,Method.GET,"/profile")).map(_.hcursor)
      // PostgreSQL's own rows: its sessions are kept under the bounded owner key, never the public id.
      owners <- f.database.traverse(_.transaction(c => Jdbc.rows(c,"SELECT owner FROM ponygirls_account_sessions")(_.getString(1))))
      initialized <- f.artifacts.init(f.identity,InitUpload("imperative needle",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,initialized.artifact.id)
      found <- h.app.run(command(wire.Command.Search(wire.SearchQuery("needle",wire.SearchMode.Lexical,wire.SearchFilter(None,None,None,Nil,None,None),1,None)),None,Some(origin))
        .putHeaders(Header.Raw(CIString("Cookie"),cookie))).flatMap(TestWire.answer)
      logout <- h.app.run(account(Method.POST,"/logout",Some("{}"),Some(cookie),Some("alice")))
      replay <- h.app.run(account(Method.GET,"/profile",None,Some(cookie),None))
      _ <- IO {
        assertEquals((approved.status.code,signedIn.status.code),(200,200))
        assertEquals((profile.downField("user").get[String]("id").toOption,profile.get[String]("source").toOption),(Some("alice"),Some("imperative")))
        owners.foreach(rows => assert(rows.contains(SecretCodec.sha256("manure-account-owner-v1\u0000alice")) && !rows.contains("alice"),clue(rows)))
        val page = found.result.asInstanceOf[wire.Result.SearchResults].page
        assertEquals(page.hits.map(_.artifact.artifactId),List(initialized.artifact.id))
        assertEquals((logout.status.code,replay.status.code),(200,401))
      }
    yield ()
  }}
  test("account boundary rejects wrong origins, duplicate credentials, oversized, malformed or legacy bodies and content contexts") { run { (f,h) =>
    val path = "/api/account/v1/login"
    def login(body: String): Request[IO] = TestWire.account(request(Method.POST,path,None,Some(Api)),body)
    val valid = AccountWire.encodeRequest("POST",path,CurrentWire.parse("""{"login":"owner","password":"fixture-password"}"""))
    for
      cookie <- browserCookie(h)
      _ <- Vector(
        (request(Method.GET,"/api/account/v1?x=secret"),400),
        (request(Method.GET,"/api/account/v1?"),400),
        (request(Method.GET,"/api/account/v1",None,Some("http://attacker.test")),403),
        (TestWire.post(request(Method.POST,path),valid),403),
        (TestWire.post(request(Method.POST,path,None,Some(Api)),valid.dropRight(1)),400),
        (TestWire.post(request(Method.POST,path,None,Some(Api)),valid :+ 0.toByte),400),
        (request(Method.GET,"/api/account/v1",Some(f.token)).putHeaders(Header.Raw(CIString("Cookie"),cookie)),400),
        (request(Method.GET,"/api/account/v1").putHeaders(Header.Raw(CIString("Cookie"),cookie+"; "+cookie)),400),
        (login("""{"login":"owner","password":"fixture-password","password":"secret"}"""),400),
        (login("""{"login":"owner","password":"fixture-password","unknown":"secret"}"""),400),
        (login("[]"),400),
        (login("x"*16385),413),
        (login("["*9+"0"+"]"*9),400),
        (login("""{"login":"owner","password":"secret"}"""),401)
      ).traverse_ { (req,status) => h.app.run(req).flatMap { response => AccountFrames.result(req,response).map { value =>
        assertEquals(response.status.code,status); assert(!value.noSpaces.contains("secret")); assert(!value.noSpaces.contains("fixture-password"))
        assert(value.hcursor.downField("error").get[String]("code").isRight)
      }}}
      repeated = request(Method.GET,"/api/account/v1")
      duplicateHeader <- h.app.run(repeated.withHeaders(repeated.headers ++ org.http4s.Headers(
        Header.Raw(CIString("Authorization"),"Bearer "+f.token),Header.Raw(CIString("Authorization"),"Bearer "+f.token))))
      _ <- IO(assertEquals(duplicateHeader.status.code,400))
      mounted <- h.app.run(TestWire.post(request(Method.POST,"/view/"+("a"*32)+path),valid))
      subdomain <- app(f,_.copy(contentMode="subdomain",contentSuffix="localhost")).app.run(
        TestWire.post(request(Method.POST,path,None,Some(Api)),valid).putHeaders(Header.Raw(CIString("Host"),("a"*32)+".localhost:47329")))
      _ <- IO { assertEquals(mounted.status.code,404); assertEquals(subdomain.status.code,404) }
    yield ()
  }}
  test("indexing in path mode uses the exact public owner ID and admin proof even with imperative accounts off") { run { (f,_) =>
    val origin = "http://127.0.0.1:47329"
    val root = "/api/account/v1"
    val owner = f.identity.userId // The public ID contains NUL and a non-ASCII character.
    val adjust: Config => Config = c => c.copy(users=c.users.map(u => if u.id == "loginonly" then u.copy(admin=true) else u),
      indexingPolicy=IndexingPolicy(true,false,true))
    val h = app(f,adjust,PasswordHasher.Pbkdf2)
    def post(path: String,cookie: String,actor: String,data: String): Request[IO] =
      val body = AccountWire.encodeRequest("POST",root+path,CurrentWire.parse(data))
      TestWire.post(request(Method.POST,root+path,None,Some(origin)),body).putHeaders(
        Header.Raw(CIString("Cookie"),cookie),Header.Raw(CIString("X-Account-Actor"),AccountJson.actor(actor)))
    def get(path: String,cookie: String): Request[IO] = request(Method.GET,root+path).putHeaders(Header.Raw(CIString("Cookie"),cookie))
    def adminBody(target: String,choice: String,password: String): String = io.circe.Json.obj(
      "userId" -> io.circe.Json.fromString(target),"override" -> io.circe.Json.fromString(choice),"currentPassword" -> io.circe.Json.fromString(password)).noSpaces
    def send(req: Request[IO],expected: Int): IO[io.circe.Json] = h.app.run(req).flatMap { res => AccountFrames.result(req,res).map { value =>
      assertEquals(res.status.code,expected)
      assertEquals(res.headers.get(CIString("Cache-Control")).map(_.head.value),Some("no-store"))
      assert(res.headers.get(CIString("Set-Cookie")).isEmpty)
      value
    }}
    for
      cookie <- browserCookie(h)
      admin <- h.app.run(TestWire.account(request(Method.POST,root+"/login",None,Some(origin)),"""{"login":"loginonly","password":"fixture-password"}"""))
      adminCookie = admin.headers.get(CIString("Set-Cookie")).get.head.value.takeWhile(_ != ';')
      _ <- send(get("/admin/indexing",cookie),403)
      _ <- send(get("/admin/users",adminCookie),404)
      _ <- send(request(Method.GET,root+"/indexing",Some(f.token)),400)
      _ <- send(TestWire.post(get("/indexing",cookie),AccountWire.encodeRequest("POST",root+"/logout",io.circe.Json.obj())),400)
      _ <- send(post("/indexing",cookie,"loginonly","""{"choice":"disabled"}"""),409)
      off <- send(post("/indexing",cookie,owner,"""{"choice":"disabled"}"""),200)
      _ <- IO(assertEquals((off.hcursor.get[String]("userId"),off.hcursor.get[Boolean]("enabled")),(Right(owner),Right(false))))
      reset <- send(post("/indexing",cookie,owner,"""{"choice":"inherit"}"""),200)
      _ <- IO(assertEquals(reset.hcursor.get[Boolean]("enabled"),Right(true)))
      _ <- send(post("/admin/indexing",adminCookie,"loginonly",adminBody(owner.replace("\u0000",""),"disabled","fixture-password")),404)
      wrong <- send(post("/admin/indexing",adminCookie,"loginonly",adminBody(owner,"disabled","incorrect password")),403)
      _ <- IO(assertEquals(wrong.hcursor.downField("error").get[String]("code"),Right("proof-rejected")))
      done <- send(post("/admin/indexing",adminCookie,"loginonly",adminBody(owner,"disabled","fixture-password")),200)
      _ <- IO(assertEquals(done,io.circe.Json.obj("ok" -> io.circe.Json.True)))
      denied <- send(post("/indexing",cookie,owner,"""{"choice":"inherit"}"""),403)
      _ <- IO(assertEquals(denied.hcursor.downField("error").get[String]("code"),Right("forbidden")))
      current <- send(get("/indexing",cookie),200)
      _ <- IO(assertEquals((current.hcursor.get[String]("choice"),current.hcursor.get[String]("override"),current.hcursor.get[Boolean]("enabled")),
        (Right("inherit"),Right("disabled"),Right(false))))
      content <- app(f,c => adjust(c).copy(contentMode="subdomain",contentSuffix="localhost")).app.run(
        get("/indexing",cookie).putHeaders(Header.Raw(CIString("Host"),("a"*32)+".localhost:47329")))
      _ <- IO(assertEquals(content.status.code,404))
    yield ()
  }}
  test("legacy form logout invalidates the server session as well as credential-bound content grants") { run { (f,h) => for
    cookie <- browserCookie(h)
    identity <- AccountFixture.accounts(f.metadata,f.auth).browser(cookie.split("=",2)(1)).map(_.get)
    initialized <- f.artifacts.init(identity,InitUpload("logout",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
    id = initialized.artifact.id
    _ <- f.artifacts.finish(identity,id)
    oneTime <- f.artifacts.createGrant(identity,id)
    (grant,_) <- f.artifacts.redeem(id,oneTime)
    logout <- h.app.run(request(Method.POST,"/api/current/logout",None,Some("http://127.0.0.1:47329"))
      .withEntity("").putHeaders(Header.Raw(CIString("Content-Type"),"application/x-www-form-urlencoded"),Header.Raw(CIString("Cookie"),cookie)))
    replay <- h.app.run(command(wire.Command.Whoami(),None).putHeaders(Header.Raw(CIString("Cookie"),cookie)))
    denied <- f.artifacts.contentInfo(id,Some(grant),None,None).attempt
    configured <- h.app.run(command(wire.Command.Whoami(),Some(f.token)))
    _ <- IO { assertEquals(logout.status.code,303); assertEquals(replay.status.code,401); assert(denied.isLeft); assertEquals(configured.status.code,200) }
  yield () }}
  test("dashboard favicon and shared ui assets are public, same-origin, without exposing other files") { run { (f,_) =>
    val directory = f.rootPath.resolve("dashboard-assets")
    val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 32 32\"><path d=\"M0 0h32v32H0z\"/></svg>"
    for
      _ <- IO.blocking {
        java.nio.file.Files.createDirectories(directory)
        java.nio.file.Files.writeString(directory.resolve("favicon.svg"),svg)
        java.nio.file.Files.writeString(directory.resolve("private.txt"),"not a dashboard asset")
        Vector("account.js","account-client.js","models.js","models-client.js","common.js","overlays.js","detail.js","upload.js").foreach(name => java.nio.file.Files.writeString(directory.resolve(name),"export {};"))
        java.nio.file.Files.writeString(directory.resolve("account.css"),"dialog { display: block; }")
        java.nio.file.Files.writeString(directory.resolve("models.css"),"svg { display: block; }")
        java.nio.file.Files.writeString(directory.resolve("upload.css"),"dialog { display: block; }")
        java.nio.file.Files.createDirectories(directory.resolve("ui/fonts"))
        java.nio.file.Files.writeString(directory.resolve("ui/tokens.css"),":root { --text: #000; }")
        java.nio.file.Files.write(directory.resolve("ui/fonts/InterVariable.woff2"),Array[Byte](119,79,70,50))
        java.nio.file.Files.writeString(directory.resolve("ui/README.md"),"not a dashboard asset")
      }
      h = app(f,_.copy(dashboardDir=Some(directory)))
      response <- h.app.run(request(Method.GET,"/favicon.svg"))
      body <- response.as[String]
      _ <- IO {
        assertEquals(response.status.code,200)
        assertEquals(body,svg)
        assertEquals(response.headers.headers.find(_.name == CIString("Content-Type")).map(_.value),Some("image/svg+xml"))
        val policy = response.headers.headers.find(_.name == CIString("Content-Security-Policy")).map(_.value).getOrElse("")
        Vector("default-src 'self'","script-src 'self'","object-src 'none'","base-uri 'none'","frame-ancestors 'none'","form-action 'self'")
          .foreach(directive => assert(policy.contains(directive),policy))
      }
      _ <- Vector("/account.js","/account-client.js","/account.css","/models.js","/models-client.js","/models.css","/upload.css","/common.js","/overlays.js","/detail.js","/upload.js").traverse_(path => h.app.run(request(Method.GET,path)).flatMap(r => IO {
        assertEquals(r.status.code,200,path)
        assertEquals(r.headers.headers.find(_.name == CIString("Cache-Control")).map(_.value),Some("no-store"),path)
      }))
      _ <- Vector("/ui/tokens.css" -> "text/css; charset=utf-8","/ui/fonts/InterVariable.woff2" -> "font/woff2").traverse_ { (path,contentType) =>
        h.app.run(request(Method.GET,path)).flatMap(r => IO {
          assertEquals(r.status.code,200)
          assertEquals(r.headers.headers.find(_.name == CIString("Content-Type")).map(_.value),Some(contentType))
        })
      }
      _ <- Vector("/private.txt","/ui/README.md").traverse_(path => h.app.run(request(Method.GET,path)).flatMap(r => IO(assertEquals(r.status.code,404))))
    yield ()
  }}
  test("password retrieval is explicit, live-authenticated and strict cookie-Origin guarded") { run { (f,h) => for
    session <- browserCookie(h)
    a <- f.artifacts.init(f.identity,InitUpload("external",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
    c = wire.Command.GetExternalPassword(a.artifact.id)
    anonymous <- h.app.run(command(c,None))
    _ <- IO(assertEquals(anonymous.status.code,401))
    cookie <- h.app.run(command(c,None).putHeaders(Header.Raw(CIString("Cookie"),session)))
    _ <- IO(assertEquals(cookie.status.code,403))
    hostile <- h.app.run(command(c,Some(f.token),Some("http://attacker.test")))
    _ <- IO(assertEquals(hostile.status.code,403))
    allowed <- h.app.run(command(c,None,Some("http://127.0.0.1:47329")).putHeaders(Header.Raw(CIString("Cookie"),session)))
    response <- TestWire.answer(allowed)
    _ <- IO { assertEquals(allowed.status.code,200);assertEquals(response.result,wire.Result.ExternalPasswordRetrieved(a.externalPassword));assert(allowed.headers.headers.exists(x => x.name == CIString("Cache-Control") && x.value == "no-store")) }
    _ <- f.metadata.transaction(_.putExternalPassword(a.artifact.id,None))
    legacy <- h.app.run(command(c,Some(f.token)))
    legacyBody <- TestWire.answer(legacy)
    _ <- IO(assertEquals(legacyBody.result,wire.Result.ExternalPasswordRetrieved(None)))
    _ <- IO.blocking(java.nio.file.Files.writeString(f.config.users.find(_.id == f.identity.userId).get.tokens.head.hashFile,SecretCodec.sha256(SecretCodec.token())+"\n"))
    revoked <- h.app.run(command(c,Some(f.token)))
    _ <- IO(assertEquals(revoked.status.code,401))
  yield () }}
  test("recoverable password never enters ordinary management responses or sidecars") { run { (f,h) => for
    a <- f.artifacts.init(f.identity,InitUpload("no secret metadata",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
    _ <- IO.blocking {
      val sidecar=java.nio.file.Files.readString(f.rootPath.resolve("staging/"+a.artifact.id+".json"))
      assert(!sidecar.contains(a.externalPassword.get))
    }
    _ <- f.artifacts.finish(f.identity,a.artifact.id)
    _ <- Vector[wire.Command](wire.Command.GetArtifact(a.artifact.id),wire.Command.GetManifest(a.artifact.id),
      wire.Command.ListArtifacts(wire.CatalogueQuery("",false,None,None,wire.CatalogueSort.Name,wire.SortDirection.Asc,20,None,Nil,None,None))).traverse_ { c =>
      h.app.run(command(c,Some(f.token))).flatMap(r => r.body.compile.to(Array).map { bytes =>
        val response = TestWire.decode(wire.ServerEnvelope.codecUeba,bytes)
        assertEquals(r.status.code,200)
        assert(!bytes.containsSlice(Exact.utf8(a.externalPassword.get)))
        assert(!CurrentWire.encode(wire.ServerEnvelope.codecJson,response).noSpaces.contains("externalPassword"))
      })
    }
    _ <- f.metadata.transaction(_.putExternalPassword(a.artifact.id,Some(ExternalPasswordSecret("synthetic-integrity-mismatch"))))
    response <- h.app.run(command(wire.Command.GetExternalPassword(a.artifact.id),Some(f.token)))
    error <- response.body.compile.to(Array)
    _ <- IO {
      assertEquals(response.status.code,503)
      assert(!error.containsSlice(Exact.utf8(a.externalPassword.get)))
      assert(!error.containsSlice(Exact.utf8("synthetic-integrity-mismatch")))
      assertEquals(failureCode(error),Some(wire.ErrorCode.Unavailable))
    }
  yield () }}
  test("sole current generated route and unsupported version rejection; no old REST") { run { (f,h) => for
    version <- h.app.run(command(wire.Command.Version(),None))
    decoded <- TestWire.answer(version)
    _ <- IO { assertEquals((version.status.code,decoded.requestId),(200,commandRequestId)); assert(decoded.result.isInstanceOf[wire.Result.Version]) }
    old <- h.app.run(request(Method.GET,"/api/v1/artifacts",Some(f.token)))
    _ <- IO(assertEquals(old.status.code,404))
    rejected <- h.app.run(TestWire.post(request(Method.POST,"/api/current"),TestWire.command(commandRequestId,wire.Command.Version(),"0.0.0")))
    refusal <- TestWire.answer(rejected)
    _ <- IO(assertEquals((rejected.status.code,refusal.requestId,refusal.result.asInstanceOf[wire.Result.Error].failure.code),
      (400,commandRequestId,wire.ErrorCode.UnsupportedVersion)))
  yield () }}
  test("anonymous capabilities advertise the exact policy used by current catalogue cursors") { run { (f,h) => for
    response <- h.app.run(command(wire.Command.GetCapabilities(),None))
    body <- TestWire.answer(response)
    capabilities = body.result.asInstanceOf[wire.Result.CapabilityInfo].capabilities
    query = wire.CatalogueQuery("Straße",false,None,None,wire.CatalogueSort.Name,wire.SortDirection.Asc,1,None,Nil,None,None)
    cursor = CataloguePolicy.encode(CataloguePolicy.Position(CataloguePolicy.Value.Text("Straße"),"a"*32),query)
    policy = CurrentWire.parse(Exact.string(java.util.Base64.getUrlDecoder.decode(cursor))).hcursor.get[String]("policy").toOption.get
    _ <- IO { assertEquals(response.status.code,200);assertEquals(policy,"utf8-casefold-16.0.0-v1");assertEquals(capabilities.cataloguePolicy,policy) }
  yield () }}
  test("host/origin/cookie-bearer ambiguity and static module containment") { run { (f,h) => for
    host <- h.app.run(command(wire.Command.Version(),None).putHeaders(Header.Raw(CIString("Host"),"attacker.test")))
    _ <- IO(assertEquals(host.status.code,400))
    wrong <- h.app.run(command(wire.Command.DeleteArtifact("a"*32),Some(f.token),Some("http://attacker.test")))
    _ <- IO(assertEquals(wrong.status.code,403))
    duplicate <- h.app.run(command(wire.Command.Whoami(),Some(f.token)).putHeaders(Header.Raw(CIString("Cookie"),"manure-dev="+f.token)))
    _ <- IO(assertEquals(duplicate.status.code,400))
    module <- h.app.run(request(Method.GET,"/current/manure/api/index.js"))
    _ <- IO(assertEquals(module.status.code,200))
    traversal <- h.app.run(request(Method.GET,"/current/../../manure/db.js"))
    _ <- IO(assertEquals(traversal.status.code,404))
  yield () }}
  test("refusal precedence for requests with no credentials and a foreign origin") { run { (_,h) =>
    val origin = Some("https://other.invalid")
    val id = "a"*32
    for
      denied <- h.app.run(command(wire.Command.DeleteArtifact(id),None,origin))
      form <- h.app.run(request(Method.POST,"/api/current/logout",None,origin))
      chunk <- h.app.run(request(Method.PUT,s"/api/current/artifacts/$id/chunks",None,origin).putHeaders(TestWire.accept))
      _ <- IO(assertEquals((denied.status.code,form.status.code,chunk.status.code),(401,401,403)))
    yield ()
  }}
  test("generated management mutations require exact Origin for cookie but absent allowed bearer") { run { (f,h) =>
    val init = wire.Command.InitUpload("empty",wire.ArtifactKind.Directory,wire.Visibility.Internal,None,Nil,Nil,None,None)
    for
      session <- browserCookie(h)
      bearer <- h.app.run(command(init,Some(f.token)))
      _ <- IO(assertEquals(bearer.status.code,200))
      cookie <- h.app.run(command(init,None).putHeaders(Header.Raw(CIString("Cookie"),session)))
      _ <- IO(assertEquals(cookie.status.code,403))
      login <- browserLogin(h)
      _ <- IO { assertEquals(login.status.code,200); assert(login.headers.headers.exists(x => x.name == CIString("Set-Cookie") && x.value.contains("HttpOnly"))) }
      hostileForm <- h.app.run(request(Method.POST,"/api/current/logout",None,Some("http://attacker.test"))
        .withEntity("").putHeaders(Header.Raw(CIString("Content-Type"),"application/x-www-form-urlencoded"),Header.Raw(CIString("Cookie"),session)))
      _ <- IO(assertEquals(hostileForm.status.code,403))
    yield ()
  }}
  // Regression: browser login must not mint an agent cookie that makes GET / forbidden.
  for route <- Vector("generated","form") do
    test(s"legacy browser $route token login rejects humans and agents without a cookie; password login survives reload") { run { (f,h) =>
      def login(token: String): Request[IO] =
        if route == "generated" then command(wire.Command.Login(token),None,Some("http://127.0.0.1:47329"))
        else request(Method.POST,"/api/current/login",None,Some("http://127.0.0.1:47329"))
          .withEntity("token="+token).putHeaders(Header.Raw(CIString("Content-Type"),"application/x-www-form-urlencoded"))
      def cookies(response: org.http4s.Response[IO]): List[String] =
        response.headers.headers.filter(_.name == CIString("Set-Cookie")).map(_.value)
      val agentToken = SecretCodec.token()
      for
        _ <- IO.blocking(java.nio.file.Files.writeString(f.config.users.find(_.userType == "agent").get.tokens.head.hashFile,SecretCodec.sha256(agentToken)+"\n"))
        legacyHuman <- h.app.run(login(f.token))
        _ <- IO { assertEquals(legacyHuman.status.code,400); assert(cookies(legacyHuman).isEmpty) }
        human <- browserLogin(h)
        cookie <- IO {
          assertEquals(human.status.code,200)
          assertEquals(cookies(human).size,1)
          assert(cookies(human).head.contains("HttpOnly"))
          cookies(human).head.takeWhile(_ != ';')
        }
        _ <- Vector.fill(2)(()).traverse_ { _ =>
          h.app.run(request(Method.GET,"/").putHeaders(Header.Raw(CIString("Cookie"),cookie))).flatMap { response =>
            response.as[String].map { html => assertEquals(response.status.code,200); assert(html.contains("<html")) }
          }
        }
        who <- h.app.run(command(wire.Command.Whoami(),Some(agentToken)))
        principal <- TestWire.answer(who)
        _ <- IO { assertEquals(who.status.code,200); assert(principal.result.isInstanceOf[wire.Result.Identity]) }
        listed <- h.app.run(command(wire.Command.ListArtifacts(wire.CatalogueQuery("",false,None,None,wire.CatalogueSort.Name,wire.SortDirection.Asc,20,None,Nil,None,None)),Some(agentToken)))
        _ <- IO(assertEquals(listed.status.code,200))
        rejected <- h.app.run(login(agentToken))
        _ <- IO { assert(cookies(rejected).isEmpty,"rejected browser login must not set cookies"); assertEquals(rejected.status.code,400) }
      yield ()
    }}
  // Regression: direct path-mode navigation previously ignored the dashboard session.
  // Behavioral/blackbox with a controlled store (memory or PostgreSQL) and filesystem dependencies.
  test("a refused browser document renders the failure status instead of downloading a binary API error") { run { (f,h) =>
    val host = Header.Raw(CIString("Host"),"localhost:47329")
    val html = Header.Raw(CIString("Accept"),"text/html,application/xhtml+xml,*/*;q=0.8")
    val page = navigated(request(Method.GET,"/").putHeaders(host,html))
    val api = page.putHeaders(TestWire.accept)
    for
      refused <- h.app.run(page)
      text <- refused.as[String]
      typed <- h.app.run(api)
      body <- TestWire.answer(typed)
      _ <- IO {
        assertEquals(typed.status.code,400)
        assertEquals(body.result.asInstanceOf[wire.Result.Error].failure.code,wire.ErrorCode.BadHost)
        assertEquals(refused.status,typed.status)
        assertEquals(headerOf(typed,"Content-Type"),Some(Ueba.MediaType))
        assert(headerOf(refused,"Content-Type").exists(_.startsWith("text/plain")))
        assertEquals(text,refused.status.reason)
        assertEquals(headerOf(refused,"Cache-Control"),Some("no-store"))
        assertEquals(headerOf(refused,"X-Content-Type-Options"),Some("nosniff"))
        assertEquals(cookiesSet(refused),Vector.empty)
      }
    yield ()
  }}
  test("internal document navigation exchanges a human session for a scoped grant, never raw management access") { run { (f,h) =>
    val bytes = Exact.utf8("internal navigation fixture")
    def navigate(path: String,cookie: Option[String]): Request[IO] =
      val r = request(Method.GET,path).putHeaders(Header.Raw(CIString("Sec-Fetch-Mode"),"navigate"),
        Header.Raw(CIString("Sec-Fetch-Dest"),"document"),Header.Raw(CIString("Accept"),"text/html"))
      cookie.fold(r)(v => r.putHeaders(Header.Raw(CIString("Cookie"),v)))
    for
      a <- f.artifacts.init(f.identity,InitUpload("navigation",ArtifactKind.Directory,Visibility.Internal,
        Vector(ManifestEntry("index.html",false,bytes.length,SecretCodec.sha256(bytes)),ManifestEntry("nested/secret.md",false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      id = a.artifact.id
      _ <- f.artifacts.putChunk(f.identity,id,"nested/secret.md",0,bytes,SecretCodec.sha256(bytes))
      _ <- f.artifacts.putChunk(f.identity,id,"index.html",0,bytes,SecretCodec.sha256(bytes))
      _ <- f.artifacts.finish(f.identity,id)
      session <- browserCookie(h)
      _ <- Vector(s"/view/$id",s"/view/$id/nested/",s"/view/$id/nested/secret.md",s"/view/$id/__manure/view/nested/secret.md").traverse_ { path =>
        h.app.run(navigate(path,Some(session))).flatMap { r => IO {
          assertEquals(r.status.code,303)
          assertEquals(r.headers.headers.find(_.name == CIString("Location")).map(_.value),Some(if path == s"/view/$id" then path+"/" else path))
          assert(r.headers.headers.exists(_.name == CIString("Set-Cookie")))
        }}
      }
      handoff <- h.app.run(navigate(s"/view/$id/",Some(session)))
      grant <- IO {
        assertEquals(handoff.status.code,303)
        assertEquals(handoff.headers.headers.find(_.name == CIString("Location")).map(_.value),Some(s"/view/$id/"))
        assertEquals(handoff.headers.headers.count(_.name == CIString("Set-Cookie")),2)
        val cookie = handoff.headers.headers.find(h => h.name == CIString("Set-Cookie") && h.value.startsWith("mgrant-dev-")).get.value
        assert(cookie.startsWith("mgrant-dev-"+id+"=")); assert(cookie.contains(s"Path=/view/$id/; HttpOnly; SameSite=Lax"))
        assert(!cookie.contains(f.token)); cookie.takeWhile(_ != ';')
      }
      opened <- h.app.run(navigate(s"/view/$id/",Some(session+"; "+grant)))
      text <- opened.as[String]
      _ <- IO { assertEquals(opened.status.code,200); assertEquals(text,Exact.string(bytes)); assert(!opened.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
      _ <- Vector(
        request(Method.GET,s"/view/$id/").putHeaders(Header.Raw(CIString("Cookie"),session)),
        navigate(s"/view/$id/__manure/raw/nested/secret.md",Some(session)),
        navigate(s"/view/$id/__manure/files/nested/secret.md/content",Some(session)),
        navigate(s"/view/$id/",None).putHeaders(Header.Raw(CIString("Authorization"),"Bearer "+f.token))
      ).traverse_ { req => h.app.run(req).flatMap(r => IO { assertEquals(r.status.code,401); assert(!r.headers.headers.exists(_.name == CIString("Set-Cookie"))) }) }
      bridge <- h.app.run(navigate(s"/view/$id/nested/?untrusted=https://attacker.test",None))
      bridgeHtml <- bridge.as[String]
      _ <- IO {
        assertEquals(bridge.status.code,200)
        assert(bridgeHtml.contains(s"0;url=/view/$id/nested/?manure-continue=1"))
        assert(bridgeHtml.contains(s"href=\"/view/$id/__manure/viewer/favicon.svg\""))
        assert(!bridgeHtml.contains("attacker.test")); assert(!bridgeHtml.contains("<script"))
        assert(bridge.headers.headers.exists(h => h.name == CIString("Content-Security-Policy") && h.value.contains("default-src 'none'")))
        assert(!bridge.headers.headers.exists(_.name == CIString("Set-Cookie")))
      }
      _ <- Vector("1","unknown","1&manure-continue=1").traverse_ { marker =>
        h.app.run(navigate(s"/view/$id/?manure-continue=$marker",None)).flatMap { r => r.as[String].flatMap { html => IO {
          assertEquals(r.status.code,401); assert(html.contains(s"/#/artifact/$id"))
          assert(html.contains(s"href=\"/view/$id/__manure/viewer/favicon.svg\""))
          assert(!html.contains("http-equiv=\"refresh\"")); assert(!r.headers.headers.exists(_.name == CIString("Set-Cookie")))
        }}}
      }
      resumed <- h.app.run(navigate(s"/view/$id/nested/?manure-continue=unknown&redirect=https://attacker.test",Some(session)))
      _ <- IO { assertEquals(resumed.status.code,303); assertEquals(resumed.headers.headers.find(_.name == CIString("Location")).map(_.value),Some(s"/view/$id/nested/")) }
      _ <- Vector(
        navigate(s"/view/$id/?manure-continue=1",None).putHeaders(Header.Raw(CIString("Origin"),"http://attacker.test")),
        navigate(s"/view/$id/",None).putHeaders(Header.Raw(CIString("Origin"),"null"))
      ).traverse_ { req => h.app.run(req).flatMap(r => IO { assertEquals(r.status.code,403); assert(!r.headers.headers.exists(_.name == CIString("Set-Cookie"))) }) }
      _ <- Vector(
        request(Method.GET,s"/view/$id/?manure-continue=1"),
        navigate(s"/view/$id/__manure/raw/nested/secret.md?manure-continue=1",None),
        navigate(s"/view/$id/__manure/files/nested/secret.md/content?manure-continue=1",None),
        navigate(s"/view/$id/?manure-continue=1",None).putHeaders(Header.Raw(CIString("Authorization"),"Bearer invalid"))
      ).traverse_ { req => h.app.run(req).flatMap(r => IO { assertEquals(r.status.code,401); assert(!r.headers.headers.exists(_.name == CIString("Set-Cookie"))) }) }
      apiMarker <- h.app.run(TestWire.post(request(Method.POST,s"/view/$id/__manure/current?manure-continue=1"),
        envelope(wire.ContentCommand.GetManifest())).putHeaders(Header.Raw(CIString("Cookie"),session)))
      _ <- IO { assertEquals(apiMarker.status.code,401); assert(!apiMarker.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
      escapedBridge <- h.app.run(navigate(s"/view/$id/a%22%3C%3E%26?manure-continue-fake=1",None))
      escapedHtml <- escapedBridge.as[String]
      _ <- IO { assertEquals(escapedBridge.status.code,200); assert(escapedHtml.contains(s"/view/$id/a%22%3C%3E%26?manure-continue=1")) }
      unknown <- h.app.run(navigate("/view/00000000000000000000000000000000/?manure-continue=1",None))
      _ <- IO(assertEquals(unknown.status.code,404))
      invalidBridge <- h.app.run(navigate(s"/view/$id/%2Fattacker.test",None))
      _ <- IO { assertEquals(invalidBridge.status.code,400); assert(!invalidBridge.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
      hostile <- h.app.run(navigate(s"/view/$id/",Some(session)).putHeaders(Header.Raw(CIString("Origin"),"http://attacker.test")))
      _ <- IO { assertEquals(hostile.status.code,403); assert(!hostile.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
      deep <- h.app.run(navigate(s"/view/$id/nested/secret.md",Some(grant)))
      deepText <- deep.as[String]
      _ <- IO { assertEquals(deep.status.code,200); assertEquals(deepText,Exact.string(bytes)) }
      viewer <- app(f,_.copy(viewerDir=None)).app.run(navigate(s"/view/$id/__manure/view/nested/secret.md",Some(grant)))
      viewerText <- viewer.as[String]
      _ <- IO { assertEquals(viewer.status.code,200); assertEquals(viewerText,Exact.string(bytes)) }
      invalid <- h.app.run(navigate(s"/view/$id/%2Fattacker.test",Some(session)))
      _ <- IO { assertEquals(invalid.status.code,400); assert(!invalid.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
      ambiguous <- h.app.run(navigate(s"/view/$id/",Some(session)).putHeaders(Header.Raw(CIString("Authorization"),"Bearer "+f.token)))
      _ <- IO { assertEquals(ambiguous.status.code,400); assert(!ambiguous.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
      sub = app(f,_.copy(contentMode="subdomain",contentSuffix="localhost"))
      isolated <- sub.app.run(navigate("/",Some(session)).putHeaders(Header.Raw(CIString("Host"),id+".localhost:47329")))
      _ <- IO {
        assertEquals((isolated.status.code,isolated.headers.headers.find(_.name == CIString("Location")).map(_.value)),(303,Option(s"http://127.0.0.1:47329/?open=$id&next=%2F")))
        assert(!isolated.headers.headers.exists(_.name == CIString("Set-Cookie")))
      }
      other <- f.artifacts.init(f.identity,InitUpload("other internal",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,other.artifact.id)
      wrongArtifact <- h.app.run(navigate(s"/view/${other.artifact.id}/",Some(grant)))
      _ <- IO { assertEquals(wrongArtifact.status.code,200); assert(!wrongArtifact.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
      agentToken = SecretCodec.token()
      _ <- IO.blocking(java.nio.file.Files.writeString(f.config.users.find(_.userType == "agent").get.tokens.head.hashFile,SecretCodec.sha256(agentToken)+"\n"))
      agent <- h.app.run(navigate(s"/view/$id/",Some("manure-dev="+agentToken)))
      _ <- IO { assertEquals(agent.status.code,401); assert(!agent.headers.headers.exists(_.name == CIString("Set-Cookie"))) }
      logout <- h.app.run(command(wire.Command.Logout(),None,Some("http://127.0.0.1:47329")).putHeaders(Header.Raw(CIString("Cookie"),session)))
      _ <- IO(assertEquals(logout.status.code,200))
      replay <- h.app.run(command(wire.Command.Whoami(),None).putHeaders(Header.Raw(CIString("Cookie"),session)))
      _ <- IO(assertEquals(replay.status.code,401))
      revoked <- h.app.run(request(Method.GET,s"/view/$id/nested/secret.md").putHeaders(Header.Raw(CIString("Cookie"),grant)))
      _ <- IO(assertEquals(revoked.status.code,401))
    yield ()
  }}
  test("negotiation rejects legacy or ambiguous media on both APIs and chunk PUT before body, credentials or writes") { run { (f,_) =>
    def wrong(req: Request[IO],name: String): Vector[Request[IO]] =
      val key = CIString(name)
      val extra = Header.Raw(key,Ueba.MediaType)
      Vector(req.removeHeader(key),req.putHeaders(Header.Raw(key,"application/json")),req.putHeaders(Header.Raw(key,"*/*")),
        req.putHeaders(Header.Raw(key,Ueba.MediaType + "; charset=utf-8")),req.withHeaders(Headers(req.headers.headers :+ extra)))
    for
      c <- counted(f)
      session <- browserCookie(c.http)
      cookie = Header.Raw(CIString("Cookie"),session)
      external <- f.artifacts.init(f.identity,InitUpload("external",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,external.artifact.id)
      logout = command(wire.Command.Logout(),None,Some(Api)).putHeaders(cookie)
      unlock = TestWire.post(request(Method.POST,s"/view/${external.artifact.id}/__manure/current",None,Some(Api)),
        envelope(wire.ContentCommand.Unlock(external.externalPassword.get)))
      chunk = request(Method.PUT,s"/api/current/artifacts/${external.artifact.id}/chunks",Some(f.token)).putHeaders(TestWire.accept)
      pulled <- Deferred[IO,Unit]
      legacy = logout.withEntity(CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(commandRequestId,CurrentWire.version,wire.Command.Logout())).noSpaces)
        .putHeaders(Header.Raw(CIString("Content-Type"),"application/json"),Header.Raw(CIString("Accept"),"application/json"))
      requests = ((Vector(logout,unlock,chunk).flatMap(wrong(_,"Accept")) :+ legacy).map(_ -> 406) ++
        Vector(logout,unlock).flatMap(wrong(_,"Content-Type")).map(_ -> 415))
      _ <- requests.traverse_ { (req,status) =>
        c.run(req.withBodyStream(fs2.Stream.eval(pulled.complete(())).drain ++ req.body)).map { (answer,bytes,units) =>
          assertEquals((answer.status.code,bytes.length,units),(status,0,0))
          assertEquals(headerOf(answer,"Cache-Control"),Some("no-store"))
          assertEquals(cookiesSet(answer),Vector.empty[String])
        }
      }
      read <- pulled.tryGet
      alive <- c.http.app.run(command(wire.Command.Whoami(),None).putHeaders(cookie))
      _ <- IO(assertEquals((read,alive.status.code),(None,200)))
    yield ()
  }}
  test("a held response spends the last connection until its body ends; overload uses each plane's own error") { run { (f,_) => for
    listener <- app(f,_.copy(maxConnections=1)).admitted
    probe = command(wire.Command.Version(),None)
    held <- listener.run(probe)
    account <- listener.run(request(Method.GET,"/api/account/v1").putHeaders(TestWire.accept))
    accountError <- TestWire.readAccount(account)
    models <- listener.run(request(Method.GET,"/api/models/v1").putHeaders(TestWire.accept))
    modelError <- TestWire.readModels(models,"/api/models/v1").map(CurrentWire.decode(wire.ServerEnvelope.codecJson,_))
    commandBusy <- listener.run(probe)
    error <- TestWire.answer(commandBusy)
    _ <- held.body.compile.drain
    released <- listener.run(probe).flatTap(_.body.compile.drain)
    _ <- IO {
      Vector(account,models,commandBusy).foreach { response =>
        assertEquals((response.status.code,headerOf(response,"Retry-After"),headerOf(response,"Connection")),(503,Some("5"),Some("close")))
        assertEquals((headerOf(response,"Cache-Control"),cookiesSet(response)),(Some("no-store"),Vector.empty[String]))
      }
      assertEquals(accountError,AccountJson.failure("unavailable"))
      assertEquals(modelError,error)
      assertEquals((error.requestId,error.result.asInstanceOf[wire.Result.Error].failure.code),(new UUID(0L,0L),wire.ErrorCode.Unavailable))
      assertEquals((held.status.code,released.status.code),(200,200))
    }
  yield () }}
  test("bounded body, duplicate messages and framing fail before initialization effects") { run { (f,h) => for
    init = envelope(wire.Command.InitUpload("empty",wire.ArtifactKind.Directory,wire.Visibility.Internal,None,Nil,Nil,None,None))
    req = request(Method.POST,"/api/current",Some(f.token))
    dup <- h.app.run(TestWire.post(req,init ++ init))
    _ <- IO(assertEquals(dup.status.code,400))
    legacy <- h.app.run(TestWire.post(req,Exact.utf8("{\"apiVersion\":\"1.0.0\",\"apiVersion\":\"1.0.0\"}")))
    _ <- IO(assertEquals(legacy.status.code,400))
    large <- h.app.run(TestWire.post(req,new Array[Byte](f.config.limits.maxRequestBodyBytes+1)))
    _ <- IO(assertEquals(large.status.code,413))
    framing <- h.app.run(TestWire.post(req,init).putHeaders(Header.Raw(CIString("Transfer-Encoding"),"chunked")))
    _ <- IO(assertEquals(framing.status.code,400))
    rows <- f.metadata.transaction(_.artifacts(None,100))
    _ <- IO(assertEquals(rows.size,0))
  yield () }}
  test("raw chunks/download byte ranges stream current contract and no secret in manifests") { run { (f,h) =>
    val bytes = Exact.utf8("0123456789")
    for
      initialized <- f.artifacts.init(f.identity,InitUpload("range",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry("a+b.txt",false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      id = initialized.artifact.id
      put <- h.app.run(request(Method.PUT,s"/api/current/artifacts/$id/chunks?path=a%2Bb.txt&offset=0",Some(f.token))
        .withEntity(bytes).putHeaders(TestWire.accept,Header.Raw(CIString("X-Chunk-SHA256"),SecretCodec.sha256(bytes))))
      _ <- IO(assertEquals(put.status.code,200))
      receipt <- TestWire.receipt(put)
      _ <- IO(assertEquals(receipt.receivedBytes,10L))
      _ <- f.artifacts.finish(f.identity,id)
      fetched <- h.app.run(request(Method.GET,s"/api/current/artifacts/$id/files/a+b.txt/content").putHeaders(Header.Raw(CIString("Range"),"bytes=2-4")))
      content <- fetched.body.compile.to(Array)
      _ <- IO { assertEquals(fetched.status.code,206); assertEquals(Exact.string(content),"234"); assert(fetched.headers.headers.exists(x => x.name == CIString("Content-Range") && x.value == "bytes 2-4/10")) }
      bad <- h.app.run(request(Method.GET,s"/api/current/artifacts/$id/files/a+b.txt/content").putHeaders(Header.Raw(CIString("Range"),"bytes=99-")))
      invalidRange <- TestWire.answer(bad)
      _ <- IO(assertEquals((bad.status.code,headerOf(bad,"Content-Range"),invalidRange.result.asInstanceOf[wire.Result.Error].failure.code),
        (416,Some("bytes */10"),wire.ErrorCode.InvalidRange)))
      invalid <- h.app.run(request(Method.GET,s"/api/current/artifacts/$id/files/%ff/content"))
      _ <- IO(assertEquals(invalid.status.code,400))
    yield ()
  }}
  test("a content file is authorised once for its response and once more when it is opened") { run { (f,_) =>
    val text = "internal file bytes"
    val bytes = Exact.utf8(text)
    def navigated(r: Request[IO]): Request[IO] = r.putHeaders(Header.Raw(CIString("Sec-Fetch-Mode"),"navigate"),Header.Raw(CIString("Sec-Fetch-Dest"),"document"))
    for
      c <- counted(f)
      a <- f.artifacts.init(f.identity,InitUpload("counted content",ArtifactKind.Directory,Visibility.Internal,
        Vector(ManifestEntry("nested/notes.md",false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      id = a.artifact.id
      _ <- f.artifacts.putChunk(f.identity,id,"nested/notes.md",0,bytes,SecretCodec.sha256(bytes))
      _ <- f.artifacts.finish(f.identity,id)
      handoff <- f.artifacts.createGrant(f.identity,id)
      (grant,_) <- f.artifacts.redeem(id,handoff)
      cookie = Header.Raw(CIString("Cookie"),s"mgrant-dev-$id=$grant")
      file = request(Method.GET,s"/view/$id/nested/notes.md").putHeaders(cookie)
      viewer = request(Method.GET,s"/view/$id/__manure/view/nested/notes.md").putHeaders(cookie,Header.Raw(CIString("Range"),"bytes=0-7"))
      download = request(Method.GET,s"/view/$id/__manure/files/nested/notes.md/content").putHeaders(cookie)
      listing = request(Method.GET,s"/view/$id/nested/").putHeaders(cookie)
      observed <- Vector("file" -> file,"file, document navigation" -> navigated(file),"viewer range" -> viewer,"viewer range, document navigation" -> navigated(viewer),
        "file with a password header" -> file.putHeaders(Header.Raw(CIString("X-Manure-Password"),"not-a-password")),"download" -> download,
        "listing" -> listing,"listing, document navigation" -> navigated(listing)).traverse { (label,r) =>
        c.run(r).map((response,body,transactions) => (label,response.status.code,Exact.string(body),transactions))
      }
      _ <- IO {
        val (files,listings) = observed.splitAt(6)
        assertEquals(files.map((label,status,body,_) => (label,status,body)),Vector(("file",200,text),("file, document navigation",200,text),
          ("viewer range",206,text.take(8)),("viewer range, document navigation",206,text.take(8)),("file with a password header",200,text),("download",200,text)))
        listings.foreach((label,status,body,_) => assert(status == 200 && body.contains("notes.md"),label))
        // A file: the response's authorisation and the open's. An offered password is not what authorised the page
        // of a file, so that file is authorised with it as before. A listing opens nothing.
        assertEquals(observed.map((label,_,_,transactions) => s"$label: $transactions transactions"),Vector("file: 2 transactions","file, document navigation: 2 transactions",
          "viewer range: 2 transactions","viewer range, document navigation: 2 transactions","file with a password header: 3 transactions","download: 2 transactions",
          "listing: 1 transactions","listing, document navigation: 1 transactions"))
      }
    yield ()
  }}
  test("a management download authorises its bearer and the artifact in one transaction, and once more when it is opened") { run { (f,_) =>
    val text = "0123456789"
    val bytes = Exact.utf8(text)
    val accounts = AccountFixture.accounts(f.metadata,f.auth)
    def failure(body: Array[Byte]): wire.ErrorCode =
      TestWire.decode(wire.ServerEnvelope.codecUeba,body).result.asInstanceOf[wire.Result.Error].failure.code
    for
      (_,session) <- SignInAdmission.run(accounts.login(_,"owner","fixture-password",None))
      actor = Vector(AccountJson.actor(session.credential.userId))
      issued <- accounts.issue(session.secret,"download",actor)
      revoking = new java.util.concurrent.atomic.AtomicBoolean(false)
      // The bearer is revoked once the request's credential was resolved, before the download's own transaction.
      c <- counted(f,n => if n == 1 && revoking.compareAndSet(true,false) then accounts.revoke(session.secret,issued.token.id,actor) else IO.unit)
      a <- f.artifacts.init(f.identity,InitUpload("download",ArtifactKind.File,Visibility.Internal,
        Vector(ManifestEntry("a.txt",false,bytes.length,SecretCodec.sha256(bytes))),Some(60),Vector.empty,None,None))
      id = a.artifact.id
      download = (artifact: String,path: String,token: Option[String]) => request(Method.GET,s"/api/current/artifacts/$artifact/files/$path/content",token)
      (uploading,uploadingBody,_) <- c.run(download(id,"a.txt",Some(issued.secret)))
      _ <- f.artifacts.putChunk(f.identity,id,"a.txt",0,bytes,SecretCodec.sha256(bytes))
      _ <- f.artifacts.finish(f.identity,id)
      (whole,wholeBody,wholeTransactions) <- c.run(download(id,"a.txt",Some(issued.secret)))
      (range,rangeBody,rangeTransactions) <- c.run(download(id,"a.txt",Some(issued.secret)).putHeaders(Header.Raw(CIString("Range"),"bytes=2-4")))
      (anonymous,anonymousBody,anonymousTransactions) <- c.run(download(id,"a.txt",None))
      (unknown,unknownBody,_) <- c.run(download("0"*32,"a.txt",Some(issued.secret)))
      (absent,absentBody,_) <- c.run(download(id,"b.txt",Some(issued.secret)))
      _ <- IO { f.clock.now = a.artifact.expiresAtSeconds.get }
      (expired,expiredBody,_) <- c.run(download(id,"a.txt",Some(issued.secret)))
      (expiredAnonymous,expiredAnonymousBody,_) <- c.run(download(id,"a.txt",None))
      _ <- IO { f.clock.now = a.artifact.createdAtSeconds; revoking.set(true) }
      (revoked,revokedBody,revokedTransactions) <- c.run(download(id,"a.txt",Some(issued.secret)))
      _ <- IO {
        assertEquals((whole.status.code,Exact.string(wholeBody)),(200,text))
        assertEquals((range.status.code,Exact.string(rangeBody)),(206,"234"))
        assertEquals(Vector(uploading -> uploadingBody,anonymous -> anonymousBody,unknown -> unknownBody,absent -> absentBody,expired -> expiredBody,
          expiredAnonymous -> expiredAnonymousBody,revoked -> revokedBody).map((response,body) => response.status.code -> failure(body)),
          Vector(404 -> wire.ErrorCode.NotFound,401 -> wire.ErrorCode.GrantRequired,404 -> wire.ErrorCode.NotFound,404 -> wire.ErrorCode.NotFound,
            410 -> wire.ErrorCode.Expired,404 -> wire.ErrorCode.NotFound,401 -> wire.ErrorCode.Unauthorized))
        // Without a credential the content authorisation and the open; a revoked bearer stops at the download's transaction.
        assertEquals((anonymousTransactions,revokedTransactions),(1,2))
        // The credential, the download's own transaction, the open.
        assertEquals((wholeTransactions,rangeTransactions),(3,3))
      }
    yield ()
  }}
  test("content hosting preserves user styles, inline scripts, no API and security headers") { run { (f,h) =>
    val bytes = Exact.utf8("user css")
    for
      a <- f.artifacts.init(f.identity,InitUpload("site",ArtifactKind.Directory,Visibility.Public,Vector(ManifestEntry("styles.css",false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"styles.css",0,bytes,SecretCodec.sha256(bytes))
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      response <- h.app.run(request(Method.GET,s"/view/${a.artifact.id}/styles.css"))
      data <- response.as[String]
      _ <- IO {
        assertEquals(data,"user css"); assertEquals(response.status.code,200)
        def header(name: String) = response.headers.headers.find(_.name == CIString(name)).map(_.value)
        val policy = header("Content-Security-Policy").getOrElse("")
        Vector("frame-ancestors 'none'","base-uri 'none'","form-action 'self'").foreach(directive => assert(policy.contains(directive),policy))
        assert(!policy.contains("sandbox"),policy)
        assertEquals(header("Cache-Control"),Some("no-store"))
        assertEquals(header("X-Content-Type-Options"),Some("nosniff"))
        assertEquals(header("Referrer-Policy"),Some("no-referrer"))
        assertEquals(header("Cross-Origin-Resource-Policy"),Some("same-origin"))
        assertEquals(header("Cross-Origin-Opener-Policy"),Some("same-origin"))
        assertEquals(header("Origin-Agent-Cluster"),Some("?1"))
        assertEquals(header("Access-Control-Allow-Origin"),None)
      }
      api <- h.app.run(request(Method.POST,s"/view/${a.artifact.id}/api/current",Some(f.token)))
      _ <- IO(assertEquals(api.status.code,404))
    yield ()
  }}
  test("reserved path prefixes never become user content: upload init refuses them as invalid-path") { run { (f,h) =>
    val digest = SecretCodec.sha256(Exact.utf8("x"))
    Vector("__manure/x.txt","api/y.txt","__manure","api").traverse_ { path =>
      h.app.run(command(wire.Command.InitUpload("reserved",wire.ArtifactKind.Directory,wire.Visibility.Internal,None,
        List(wire.ManifestEntry.File(path,1L,digest)),Nil,None,None),Some(f.token))).flatMap(r => TestWire.answer(r).map { reply =>
        assertEquals(r.status.code,400,path)
        assertEquals(reply.result.asInstanceOf[wire.Result.Error].failure.code,wire.ErrorCode.InvalidPath,path)
      })
    }
  }}
  test("content form redirects have exactly zero framed body bytes and preserve cookie and location effects") { run { (f,h) =>
    def form(id: String,action: String,value: String,cookie: Option[String] = None): Request[IO] =
      val r=request(Method.POST,s"/view/$id/__manure/$action",None,Some("http://127.0.0.1:47329")).withEntity(value)
        .putHeaders(Header.Raw(CIString("Content-Type"),"application/x-www-form-urlencoded"))
      cookie.fold(r)(v => r.putHeaders(Header.Raw(CIString("Cookie"),v)))
    def emptyRedirect(response: org.http4s.Response[IO]): IO[String] = response.body.compile.to(Array).map { bytes =>
      assertEquals(response.status.code,303)
      assertEquals(response.headers.headers.filter(_.name==CIString("Content-Length")).map(_.value),List("0"))
      assertEquals(bytes.toVector,Vector.empty)
      assert(response.headers.headers.exists(x => x.name==CIString("Location") && x.value.startsWith("/view/")))
      response.headers.headers.find(_.name==CIString("Set-Cookie")).get.value.split(";",2)(0)
    }
    for
      external <- f.artifacts.init(f.identity,InitUpload("external forms",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,external.artifact.id)
      unlocked <- h.app.run(form(external.artifact.id,"unlock","password="+external.externalPassword.get))
      cookie <- emptyRedirect(unlocked)
      _ <- IO(assert(cookie.startsWith("mgrant-dev-"+external.artifact.id+"=")))
      loggedOut <- h.app.run(form(external.artifact.id,"logout","",Some(cookie)))
      _ <- emptyRedirect(loggedOut)
      _ <- IO(assert(loggedOut.headers.headers.exists(x => x.name==CIString("Set-Cookie") && x.value.contains("Max-Age=0"))))
      internal <- f.artifacts.init(f.identity,InitUpload("internal forms",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,internal.artifact.id)
      handoff <- f.artifacts.createGrant(f.identity,internal.artifact.id)
      redeemed <- h.app.run(form(internal.artifact.id,"grant","grant="+handoff))
      _ <- emptyRedirect(redeemed)
    yield ()
  }}
  test("a form body that is no form is a bad request on every route that reads one, and spends nothing: an escape that is not hexadecimal or is cut short, " +
    "in a name or in a value, and a byte that is not UTF-8") { leg.resource.use { f =>
    // One unlock a minute: a refused form that counted as an attempt would leave none for the password.
    val h = app(f,_.copy(unlockRatePerMinute=1))
    def posted(path: String,body: Array[Byte],cookie: Option[String] = None): IO[org.http4s.Response[IO]] =
      val form = request(Method.POST,path,None,Some(Api)).withEntity(body).putHeaders(Header.Raw(CIString("Content-Type"),"application/x-www-form-urlencoded"))
      h.app.run(cookie.fold(form)(withCookie(form,_)))
    val broken = Vector("x%zz=1","x=%zz","x%=1","x=%","x%4=1","x=%4").map(pair => pair -> Exact.utf8(pair)) :+ ("x=<0xFF>" -> Array[Byte]('x','=',0xff.toByte))
    for
      session <- browserCookie(h)
      external <- f.artifacts.init(f.identity,InitUpload("external",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,external.artifact.id)
      internal <- site(f,Visibility.Internal)
      id = internal.artifact.id
      value <- f.artifacts.createGrant(f.identity,id)
      held <- f.artifacts.createGrant(f.identity,id).flatMap(f.artifacts.redeem(id,_)).map(grant => s"mgrant-dev-$id=${grant._1}")
      // Each route with the fields of its work and one more pair: the work is done unless that pair refuses the body.
      unlock = (pair: Array[Byte]) => posted(s"/view/${external.artifact.id}/__manure/unlock",Exact.utf8(s"password=${external.externalPassword.get}&") ++ pair)
      redeem = (pair: Array[Byte]) => posted(s"/view/$id/__manure/grant",Exact.utf8(s"grant=$value&") ++ pair)
      routes = Vector[(String,Array[Byte] => IO[org.http4s.Response[IO]])]("/api/current/logout" -> (pair => posted("/api/current/logout",pair,Some(session))),
        "/__manure/unlock" -> unlock,"/__manure/grant" -> redeem,"/__manure/logout" -> (pair => posted(s"/view/$id/__manure/logout",pair,Some(held))))
      _ <- broken.traverse_ { (name,pair) => routes.traverse_ { (route,post) =>
        post(pair).flatMap(r => refusalOf(r).map(refusal => assertEquals((refusal,headerOf(r,"Retry-After")),(refused(400,wire.ErrorCode.BadEnvelope),Option.empty[String]),s"$route $name")))
      } }
      // Nothing was spent: the session and the grant of the refused logouts hold, and the same password and grant do their work.
      after <- Vector(h.app.run(withCookie(command(wire.Command.Whoami(),None),session)),h.app.run(withCookie(request(Method.GET,s"/view/$id/nested/secret.md"),held)),
        unlock(Exact.utf8("x=1")),redeem(Exact.utf8("x=1"))).traverse(_.flatMap(r => r.body.compile.drain.as(r.status.code)))
      _ <- IO(assertEquals(after,Vector(200,200,303,303)))
    yield ()
  }.unsafeRunSync() }
  test("a form body is read as form-encoded text: `+` is a space and `%2B` a plus, an escape whose bytes are not UTF-8 is U+FFFD, a name without `=` has an " +
    "empty value, and a name that comes twice is refused") { run { (f,h) => for
    a <- site(f,Visibility.Internal)
    id = a.artifact.id
    // The grant's form: its answer shows `next` as it was read.
    answered = (fields: String) => f.artifacts.createGrant(f.identity,id).flatMap { value =>
      h.app.run(request(Method.POST,s"/view/$id/__manure/grant",None,Some(Api)).withEntity(s"grant=$value&$fields")
        .putHeaders(Header.Raw(CIString("Content-Type"),"application/x-www-form-urlencoded"))).flatMap(refusalOf).map(answer => (answer._1,answer._2,answer._3))
    }
    led = (to: String) => (303,Option.empty[wire.ErrorCode],Option(s"/view/$id/__manure/continue$to"))
    refusal = (code: wire.ErrorCode) => (400,Option(code),Option.empty[String])
    _ <- Vector("next=/a+b" -> led("/a%20b"),"next=/a%20b" -> led("/a%20b"),"next=/a%2Bb" -> led("/a%2Bb"),"next=/a%FFb" -> led("/a%EF%BF%BDb"),
      "next=" -> refusal(wire.ErrorCode.InvalidPath),"next" -> refusal(wire.ErrorCode.InvalidPath),"x=1&x=2" -> refusal(wire.ErrorCode.BadEnvelope))
      .traverse_((fields,expected) => answered(fields).map(assertEquals(_,expected,fields)))
  yield () }}
  private def posted(h: Http,path: String,body: Array[Byte],cookie: Option[String] = None): IO[org.http4s.Response[IO]] =
    val req = TestWire.post(request(Method.POST,path,None,Some(Api)),body)
    h.app.run(cookie.fold(req)(withCookie(req,_)))
  private def envelope(c: wire.Command): Array[Byte] = TestWire.command(commandRequestId,c)
  private def envelope(c: wire.ContentCommand): Array[Byte] = TestWire.content(commandRequestId,c)
  test("trailing bytes and malformed UTF-8 in a UEBA string, on either route, spend nothing") { leg.resource.use { f =>
    // One unlock and one mutation a minute: a refused body that counted as either would leave none for the password or for the session's logout.
    val h = app(f,_.copy(unlockRatePerMinute=1,rateLimitPerMinute=1))
    val inString = (more: Int) => (valid: Array[Byte]) => {
      val version = Exact.utf8(CurrentWire.version)
      valid.updated(valid.indexOfSlice(version) + version.length - 1,more.toByte)
    }
    val broken = Vector[(String,Array[Byte] => Array[Byte])]("<0xFF> after the envelope" -> (_ :+ 0xff.toByte),"<0xFF> in a string" -> inString(0xff),
      "the first byte of two after the envelope" -> (_ :+ 0xc3.toByte),"the first byte of two in a string" -> inString(0xc3))
    for
      session <- browserCookie(h)
      external <- f.artifacts.init(f.identity,InitUpload("external",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,external.artifact.id)
      internal <- site(f,Visibility.Internal)
      id = internal.artifact.id
      value <- f.artifacts.createGrant(f.identity,id)
      held <- f.artifacts.createGrant(f.identity,id).flatMap(f.artifacts.redeem(id,_)).map(grant => s"mgrant-dev-$id=${grant._1}")
      // Each route with the envelope of its work as `sent` leaves it: the work is done unless the body is refused.
      logout = (sent: Array[Byte] => Array[Byte]) => posted(h,"/api/current",sent(envelope(wire.Command.Logout())),Some(session))
      unlock = (sent: Array[Byte] => Array[Byte]) =>
        posted(h,s"/view/${external.artifact.id}/__manure/current",sent(envelope(wire.ContentCommand.Unlock(external.externalPassword.get))))
      redeem = (sent: Array[Byte] => Array[Byte]) => posted(h,s"/view/$id/__manure/current",sent(envelope(wire.ContentCommand.RedeemGrant(value))))
      leave = (sent: Array[Byte] => Array[Byte]) => posted(h,s"/view/$id/__manure/current",sent(envelope(wire.ContentCommand.Logout())),Some(held))
      routes = Vector("/api/current Logout" -> logout,"/__manure/current Unlock" -> unlock,"/__manure/current RedeemGrant" -> redeem,"/__manure/current Logout" -> leave)
      _ <- broken.traverse_ { (name,sent) => routes.traverse_ { (route,post) =>
        post(sent).flatMap(r => refusalOf(r).map(refusal => assertEquals((refusal,headerOf(r,"Retry-After")),(refused(400,wire.ErrorCode.BadEnvelope),Option.empty[String]),s"$route $name")))
      } }
      // Nothing was spent: the grant of the refused logouts reads its page, and each envelope as it is does its work, the session's logout last.
      after <- Vector(h.app.run(withCookie(request(Method.GET,s"/view/$id/nested/secret.md"),held)),unlock(identity),redeem(identity),logout(identity))
        .traverse(_.flatMap(r => r.body.compile.drain.as(r.status.code)))
      _ <- IO(assertEquals(after,Vector(200,200,200,200)))
    yield ()
  }.unsafeRunSync() }
  test("both routes require one whole compact UEBA envelope; only decoded requests supply a correlation id") { run { (f,h) => for
    a <- site(f,Visibility.Public)
    routes = Vector("/api/current" -> ((version: String) => TestWire.command(commandRequestId,wire.Command.Version(),version)),
      s"/view/${a.artifact.id}/__manure/current" -> ((version: String) => TestWire.content(commandRequestId,wire.ContentCommand.GetManifest(),version)))
    _ <- routes.traverse_ { (path,encoded) =>
      val valid = encoded(CurrentWire.version)
      val malformed = Vector(Array.emptyByteArray,Exact.utf8("{"),Exact.utf8("\ufeff") ++ valid,Exact.utf8("[]"),Exact.utf8("""{"apiVersion":"1.0.0"}"""),
        valid.dropRight(1),valid.updated(0,1.toByte),valid :+ 0.toByte)
      val bad = (400,new UUID(0L,0L),Option(wire.ErrorCode.BadEnvelope))
      val cases = malformed.map(_ -> bad) ++ Vector(valid -> (200,commandRequestId,Option.empty[wire.ErrorCode]),
        encoded("0.0.0") -> (400,commandRequestId,Option(wire.ErrorCode.UnsupportedVersion)))
      cases.traverse_ { (body,expected) => posted(h,path,body).flatMap { response => TestWire.answer(response).map { answer =>
        val code = Option(answer.result).collect { case wire.Result.Error(failure) => failure.code }
        assertEquals((response.status.code,answer.requestId,code),expected,path)
      }}}
    }
  yield () }}
  test("unlock refuses UTF-8 surrogates as malformed, a literal escape as the wrong password, then accepts the password") { run { (f,h) => for
    external <- f.artifacts.init(f.identity,InitUpload("external",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
    _ <- f.artifacts.finish(f.identity,external.artifact.id)
    unlock = (body: Array[Byte]) => posted(h,s"/view/${external.artifact.id}/__manure/current",body)
    _ <- Vector(0xa0 -> "\\ud800",0xb0 -> "\\udc00").traverse_ { (middle,escape) =>
      val malformed = envelope(wire.ContentCommand.Unlock("abc")).dropRight(3) ++ Array(0xed.toByte,middle.toByte,0x80.toByte)
      unlock(malformed).flatMap(r => refusalOf(r).map(refusal => assertEquals((refusal,headerOf(r,"Retry-After")),(refused(400,wire.ErrorCode.BadEnvelope),Option.empty[String]),escape))) *>
        unlock(envelope(wire.ContentCommand.Unlock(escape))).flatMap(r => refusalOf(r).map(refusal => assertEquals((refusal,headerOf(r,"Retry-After")),(refused(401,wire.ErrorCode.PasswordInvalid),Option.empty[String]),escape)))
    }
    opened <- unlock(envelope(wire.ContentCommand.Unlock(external.externalPassword.get))).flatMap(refusalOf)
    _ <- IO(assertEquals((opened._1,opened._4.size),(200,1)))
  yield () }}
  test("the unlock throttle counts per artifact and client: behind the trusted proxy a client that spent its attempts leaves another judged by its password, " +
    "and is itself judged by its password on another artifact; an IPv6 /64 is one client, two IPv4 addresses are two; without a trusted proxy the socket " +
    "peer's bucket counts") { run { (f,h) =>
    val limit = f.config.unlockRatePerMinute
    /** The status of an unlock form posted on a connection from `peer`, which forwards `forwarded` as `X-Forwarded-For`. */
    def unlock(id: String,password: String,peer: String,forwarded: Option[String]): IO[Int] =
      val connection = Request.Connection(com.comcast.ip4s.SocketAddress(com.comcast.ip4s.IpAddress.fromString("127.0.0.1").get,com.comcast.ip4s.Port.fromInt(47329).get),
        com.comcast.ip4s.SocketAddress(com.comcast.ip4s.IpAddress.fromString(peer).get,com.comcast.ip4s.Port.fromInt(50000).get),false)
      val form = request(Method.POST,s"/view/$id/__manure/unlock",None,Some("http://127.0.0.1:47329")).withEntity("password=" + password)
        .putHeaders(Header.Raw(CIString("Content-Type"),"application/x-www-form-urlencoded")).withAttribute(Request.Keys.ConnectionInfo,connection)
      h.app.run(forwarded.fold(form)(client => form.putHeaders(Header.Raw(CIString("X-Forwarded-For"),client)))).flatMap(r => r.body.compile.drain.as(r.status.code))
    def proxied(id: String,password: String,client: String): IO[Int] = unlock(id,password,"127.0.0.1",Some(client))
    def spend(attempt: => IO[Int],what: String): IO[Unit] =
      Vector.fill(limit)(attempt).sequence.map(statuses => assertEquals(statuses,Vector.fill(limit)(401),what))
    def external(name: String): IO[(String,String)] = for
      created <- f.artifacts.init(f.identity,InitUpload(name,ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,created.artifact.id)
    yield (created.artifact.id,created.externalPassword.get)
    val wrong = "not-the-password"
    for
      (first,right) <- external("per client v4")
      _ <- spend(proxied(first,wrong,"192.0.2.1"),"client A's wrong passwords")
      refusedA <- proxied(first,right,"192.0.2.1")
      wrongB <- proxied(first,wrong,"192.0.2.2")
      rightB <- proxied(first,right,"192.0.2.2")
      stillA <- proxied(first,right,"192.0.2.1")
      _ <- IO(assertEquals((refusedA,wrongB,rightB,stillA),(429,401,303,429),"(A after its attempts, B wrong, B right, A again)"))
      (second,secondRight) <- external("per client v6")
      otherArtifactWrong <- proxied(second,wrong,"192.0.2.1")
      otherArtifactRight <- proxied(second,secondRight,"192.0.2.1")
      _ <- IO(assertEquals((otherArtifactWrong,otherArtifactRight),(401,303),"(client A on another artifact: wrong, right)"))
      _ <- spend(proxied(second,wrong,"2001:db8:1:2::1"),"an IPv6 client's wrong passwords")
      sameNetwork <- proxied(second,secondRight,"2001:db8:1:2::ffff")
      otherNetwork <- proxied(second,secondRight,"2001:db8:1:3::1")
      _ <- IO(assertEquals((sameNetwork,otherNetwork),(429,303),"(another address of the same /64, an address of another /64)"))
      (third,thirdRight) <- external("per peer without a trusted proxy")
      _ <- spend(unlock(third,wrong,"192.0.2.50",Some("198.51.100.1")),"an untrusted peer's wrong passwords")
      samePeer <- unlock(third,thirdRight,"192.0.2.50",Some("198.51.100.2"))
      otherPeer <- unlock(third,thirdRight,"192.0.2.51",Some("198.51.100.1"))
      _ <- IO(assertEquals((samePeer,otherPeer),(429,303),"(the untrusted peer naming another client, another untrusted peer naming the first client)"))
    yield ()
  }}
  test("locked external landing alone prompts; unknown assets and revoked file grants are never a 200 password form") { run { (f,h) =>
    val bytes=Exact.utf8("private artifact bytes")
    for
      initialized <- f.artifacts.init(f.identity,InitUpload("locked",ArtifactKind.File,Visibility.External,Vector(ManifestEntry("e.txt",false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      id=initialized.artifact.id
      _ <- f.artifacts.putChunk(f.identity,id,"e.txt",0,bytes,SecretCodec.sha256(bytes))
      _ <- f.artifacts.finish(f.identity,id)
      landing <- h.app.run(request(Method.GET,s"/view/$id/"))
      landingText <- landing.as[String]
      _ <- IO { assertEquals(landing.status.code,200);assert(landingText.contains("password")) }
      missing <- h.app.run(request(Method.GET,s"/view/$id/nope.js"))
      missingText <- missing.as[String]
      _ <- IO { assertEquals(missing.status.code,404);assert(!missingText.contains("<html")) }
      builtin=app(f,_.copy(unlockShellDir=None))
      _ <- Vector("unlock.js","styles.css","nope.js").traverse_ { name =>
        builtin.app.run(request(Method.GET,s"/view/$id/$name")).flatMap { response => response.as[String].map { body =>
          assertEquals(response.status.code,404);assert(!body.contains("<html"))
        }}
      }
      grant <- f.artifacts.unlock(id,initialized.externalPassword.get)
      cookie="mgrant-dev-"+id+"="+grant._1
      accepted <- h.app.run(request(Method.GET,s"/view/$id/e.txt").putHeaders(Header.Raw(CIString("Cookie"),cookie)))
      acceptedBytes <- accepted.body.compile.to(Array)
      _ <- IO { assertEquals(accepted.status.code,200);assertEquals(acceptedBytes.toVector,bytes.toVector) }
      _ <- f.artifacts.rotate(f.other,id)
      revoked <- h.app.run(request(Method.GET,s"/view/$id/e.txt").putHeaders(Header.Raw(CIString("Cookie"),cookie)))
      revokedText <- revoked.as[String]
      _ <- IO { assertEquals(revoked.status.code,404);assert(!revokedText.contains("<html"));assert(!revokedText.contains("private artifact bytes")) }
    yield ()
  }}
  // Regression: document-navigation preflight must not bypass the external unlock handler.
  test("locked external document navigation retains packaged and builtin password pages and missing-path controls") { run { (f,h) =>
    def navigate(path: String): Request[IO] = request(Method.GET,path).putHeaders(
      Header.Raw(CIString("Sec-Fetch-Mode"),"navigate"),Header.Raw(CIString("Sec-Fetch-Dest"),"document"))
    for
      a <- f.artifacts.init(f.identity,InitUpload("external navigation",ArtifactKind.Directory,Visibility.External,Vector.empty,None,Vector.empty,None,None))
      id = a.artifact.id
      _ <- f.artifacts.finish(f.identity,id)
      _ <- Vector(h,app(f,_.copy(unlockShellDir=None))).zipWithIndex.traverse_ { (handler,index) =>
        for
          _ <- Vector(s"/view/$id/",s"/view/$id/__manure/password").traverse_ { path =>
            handler.app.run(navigate(path)).flatMap { response => response.as[String].map { html =>
              assertEquals(response.status.code,200)
              assert(html.contains("<html")); assert(html.contains("password"))
              assert(response.headers.headers.exists(x => x.name == CIString("Content-Type") && x.value.startsWith("text/html")))
              assert(!response.headers.headers.exists(_.name == CIString("Set-Cookie")))
            }}
          }
          bare <- handler.app.run(navigate(s"/view/$id"))
          _ <- IO { assertEquals(bare.status.code,303); assert(bare.headers.headers.exists(x => x.name == CIString("Location") && x.value == s"/view/$id/")) }
          _ <- Vector("unlock.js","styles.css").traverse_ { name =>
            handler.app.run(navigate(s"/view/$id/$name")).flatMap { response => IO(assertEquals(response.status.code,if index == 0 then 200 else 404)) }
          }
          _ <- Vector("missing.txt","nested/","__manure/raw/missing.txt").traverse_ { name =>
            handler.app.run(navigate(s"/view/$id/$name")).flatMap { response => response.as[String].map { body =>
              assertEquals(response.status.code,if name.startsWith("__manure/raw/") then 401 else 404)
              assert(!body.contains("<html")); assert(!response.headers.headers.exists(_.name == CIString("Set-Cookie")))
            }}
          }
        yield ()
      }
    yield ()
  }}
  test("metadata-only management retrieval filters ready/expiry and excludes payload secrets") { run { (f,h) =>
    val bytes = Exact.utf8("secret payload body no index")
    for
      a <- f.artifacts.init(f.identity,InitUpload("Purple hayneedle",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry("hayneedle.txt",false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"hayneedle.txt",0,bytes,SecretCodec.sha256(bytes))
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      query = wire.SearchQuery("hayneedle",wire.SearchMode.Lexical,wire.SearchFilter(None,None,None,Nil,None,None),20,None)
      unauthorized <- h.app.run(command(wire.Command.Search(query),None))
      _ <- IO(assertEquals(unauthorized.status.code,401))
      response <- h.app.run(command(wire.Command.Search(query),Some(f.token)))
      result <- TestWire.answer(response)
      _ <- IO { assertEquals(response.status.code,200); assertEquals(result.result.asInstanceOf[wire.Result.SearchResults].page.hits.map(_.artifact.artifactId),List(a.artifact.id)) }
      missing <- h.app.run(command(wire.Command.Search(query.copy(query="secret")),Some(f.token)))
      absent <- TestWire.answer(missing)
      _ <- IO(assertEquals(absent.result.asInstanceOf[wire.Result.SearchResults].page.hits,Nil))
      lexicalOnly <- h.app.run(command(wire.Command.Search(query.copy(mode=wire.SearchMode.Semantic)),Some(f.token)))
      refused <- TestWire.answer(lexicalOnly)
      _ <- IO {
        assertEquals(lexicalOnly.status.code,503)
        assertEquals(refused.result,wire.Result.Error(wire.Failure(wire.ErrorCode.SearchUnavailable,UnavailableReason.NotConfigured.text,None)))
      }
    yield ()
  }}

  test("current HTTP init/catalogue/search roundtrip explicit metadata with closed validation and evidence") { run { (f,h) =>
    val tags=List("tagneedle"," release ","CASE")
    val host="hostneedle.例"
    val project="/projectneedle/𐀀"
    def result(response: org.http4s.Response[IO]): IO[wire.Result] = TestWire.answer(response).map(_.result)
    def search(q: wire.SearchQuery): IO[wire.SearchPage] = h.app.run(command(wire.Command.Search(q),Some(f.token))).flatMap(result).map(_.asInstanceOf[wire.Result.SearchResults].page)
    for
      response <- h.app.run(command(wire.Command.InitUpload("artifact",wire.ArtifactKind.Directory,wire.Visibility.Internal,None,Nil,tags,Some(host),Some(project)),Some(f.token)))
      initialized <- result(response)
      id=initialized.asInstanceOf[wire.Result.UploadInitialized].artifactId
      info <- h.app.run(command(wire.Command.GetArtifact(id),Some(f.token))).flatMap(result)
      artifact=info.asInstanceOf[wire.Result.ArtifactInfo].artifact
      _ <- IO { assertEquals(artifact.tags,tags); assertEquals(artifact.hostname,Some(host)); assertEquals(artifact.projectPath,Some(project)) }
      _ <- f.artifacts.finish(f.identity,artifact.artifactId)
      _ <- Vector(("tagneedle",wire.EvidenceField.Tag),(host,wire.EvidenceField.Hostname),(project,wire.EvidenceField.ProjectPath)).traverse_ { (text,field) =>
        search(wire.SearchQuery(text,wire.SearchMode.Lexical,wire.SearchFilter(None,None,None,tags,Some(host),Some(project)),1,None)).map { page =>
          assertEquals(page.total,1L,clue(text)); assertEquals(page.hits.map(_.artifact.artifactId),List(artifact.artifactId))
          assertEquals(page.hits.head.evidence.map(_.field),List(field))
          assertEquals(page.hits.head.artifact.tags,tags)
        }
      }
      _ <- Vector(wire.SearchFilter(None,None,None,List("case"),None,None),wire.SearchFilter(None,None,None,Nil,Some(host.toUpperCase(java.util.Locale.ROOT)),None),wire.SearchFilter(None,None,None,Nil,None,Some(project+"/"))).traverse_ { filter =>
        search(wire.SearchQuery("tagneedle",wire.SearchMode.Lexical,filter,1,None)).map(page => assertEquals(page.total,0L))
      }
      bad <- h.app.run(command(wire.Command.Search(wire.SearchQuery("tagneedle",wire.SearchMode.Lexical,wire.SearchFilter(None,None,None,List("\ufeff"),None,None),1,None)),Some(f.token)))
      _ <- IO(assertEquals(bad.status.code,400))
      listed <- h.app.run(command(wire.Command.ListArtifacts(wire.CatalogueQuery("PROJECTNEEDLE",false,None,None,wire.CatalogueSort.Name,wire.SortDirection.Asc,1,None,tags,Some(host),Some(project))),Some(f.token)))
      page <- result(listed)
      _ <- IO(assertEquals(page.asInstanceOf[wire.Result.Catalogue].page.artifacts.map(_.artifactId),List(artifact.artifactId)))
    yield ()
  }}

  // Specified: Behavioral-Active / Blackbox / Good Communication (memory or owned PG + FS).
  test("Manure-owned preview and access shells share a mount-aware public favicon without changing artifact bytes") { run { (f,_) =>
    val source = java.nio.file.Path.of(sys.env("MANURE_SOURCE_ROOT"))
    val files = Vector("README.md" -> "# Preview", "empty" -> "", "site/index.html" -> "<title>Uploaded site</title>", "favicon.svg" -> "uploaded favicon")
    for
      a <- f.artifacts.init(f.identity,InitUpload("preview icons",ArtifactKind.Directory,Visibility.Public,
        files.map { (p,b) => ManifestEntry(p,false,Exact.utf8(b).length,SecretCodec.sha256(Exact.utf8(b))) } :+ ManifestEntry("nested",true,0,""),None,Vector.empty,None,None))
      _ <- files.filter(_._2.nonEmpty).traverse_ { (p,b) => f.artifacts.putChunk(f.identity,a.artifact.id,p,0,Exact.utf8(b),SecretCodec.sha256(Exact.utf8(b))) }
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      expected <- IO.blocking(java.nio.file.Files.readString(source.resolve("manure/web/dashboard/favicon.svg")))
      _ <- Vector("path","subdomain").traverse_ { mode =>
        val h = app(f,_.copy(viewerDir=Some(source.resolve("manure/web/viewer")),unlockShellDir=Some(source.resolve("manure/web/unlock")),contentMode=mode,contentSuffix="localhost"))
        val mount = if mode == "path" then s"/view/${a.artifact.id}" else ""
        def req(path: String) = request(Method.GET,mount + path).putHeaders(Header.Raw(CIString("Host"),if mode == "path" then "127.0.0.1:47329" else a.artifact.id + ".localhost:47329"))
        val icon = mount + "/__manure/viewer/favicon.svg"
        def checkShell(response: org.http4s.Response[IO]): IO[Unit] = response.as[String].map { html =>
          assert(html.contains("rel=\"icon\""),s"missing preview favicon in $mode shell")
          assert(html.contains("href=\"" + icon + "\""),s"incorrect preview favicon mount in $mode shell")
        }
        for
          _ <- Vector("/","/nested/","/__manure/view/README.md").traverse_ { path => h.app.run(req(path)).flatMap(checkShell) }
          disabled = app(f,_.copy(viewerDir=None,contentMode=mode,contentSuffix="localhost"))
          _ <- disabled.app.run(req("/")).flatMap(checkShell)
          response <- h.app.run(req("/__manure/viewer/favicon.svg"))
          svg <- response.as[String]
          _ <- IO {
            assertEquals(response.status.code,200)
            assertEquals(svg,expected)
            assertEquals(response.headers.headers.find(_.name == CIString("Content-Type")).map(_.value),Some("image/svg+xml"))
          }
          _ <- Vector("/site/" -> "<title>Uploaded site</title>","/favicon.svg" -> "uploaded favicon","/README.md" -> "# Preview").traverse_ { (path,expected) =>
            h.app.run(req(path)).flatMap(_.as[String]).map(body => assertEquals(body,expected))
          }
        yield ()
      }
      _ <- f.artifacts.patch(f.identity,a.artifact.id,ArtifactPatch(None,Some(Visibility.External),TtlPatch.Unchanged))
      _ <- Vector("path","subdomain").traverse_ { mode =>
        val mount = if mode == "path" then s"/view/${a.artifact.id}" else ""
        def req(path: String) = request(Method.GET,mount + path).putHeaders(Header.Raw(CIString("Host"),if mode == "path" then "127.0.0.1:47329" else a.artifact.id + ".localhost:47329"))
        val icon = mount + "/__manure/viewer/favicon.svg"
        val h = app(f,_.copy(contentMode=mode,contentSuffix="localhost",unlockShellDir=Some(source.resolve("manure/web/unlock"))))
        for
          _ <- Vector(h,app(f,_.copy(contentMode=mode,contentSuffix="localhost",unlockShellDir=None,viewerDir=None,dashboardDir=None))).traverse_ { server =>
            for
              shell <- server.app.run(req("/"))
              html <- shell.as[String]
              _ <- IO(assert(html.contains("href=\"" + icon + "\"")))
              response <- server.app.run(req("/__manure/viewer/favicon.svg"))
              svg <- response.as[String]
              _ <- IO { assertEquals(response.status.code,200); assertEquals(svg,expected) }
              raw <- server.app.run(req("/__manure/raw/README.md"))
              _ <- IO(assert(raw.status.code != 200,"favicon access must not grant artifact access"))
            yield ()
          }
        yield ()
      }
    yield ()
  }}
  test("viewer shells show the original artifact creation time across preview routes and hosting modes") { run { (f,_) =>
    val source = java.nio.file.Path.of(sys.env("MANURE_SOURCE_ROOT"))
    val files = Vector("README.md","nested/readme.md")
    for
      a <- f.artifacts.init(f.identity,InitUpload("timestamp",ArtifactKind.Directory,Visibility.Public,
        files.map(name => ManifestEntry(name,false,0,SecretCodec.sha256(Array.emptyByteArray))),None,Vector.empty,None,None))
      _ <- IO { f.clock.now += 3600 }
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      _ <- Vector("path","subdomain").traverse_ { mode =>
        val h = app(f,_.copy(viewerDir=Some(source.resolve("manure/web/viewer")),contentMode=mode,contentSuffix="localhost"))
        val mount = if mode == "path" then s"/view/${a.artifact.id}" else ""
        def req(path: String) = request(Method.GET,mount + path).putHeaders(Header.Raw(CIString("Host"),
          if mode == "path" then "127.0.0.1:47329" else a.artifact.id + ".localhost:47329"))
        Vector("/","/nested/","/__manure/view/README.md").traverse_ { path =>
          h.app.run(req(path)).flatMap { response => response.as[String].map { html =>
            assertEquals(response.status.code,200)
            assert(html.contains("uploaded <time"),path)
            assert(html.contains("datetime=\"" + a.artifact.createdAt + "\" title=\"" + a.artifact.createdAt + "\">" + a.artifact.createdAt + "</time>"),path)
            assert(!html.contains("__MANURE_CREATED_AT__"))
            assert(!html.contains(Exact.displayTime(f.clock.now)))
          }}
        }
      }
    yield ()
  }}
  test("viewer negotiation, escaped shell, raw ranges, exact authorized assets and disabled fallback") { run { (f,_) =>
    val bytes = Exact.utf8("# viewer bytes")
    val name = "a&\"<馬>.md"
    val encoded = "a%26%22%3C%E9%A6%AC%3E.md"
    def hdr(name: String,value: String) = Header.Raw(CIString(name),value)
    def value(r: org.http4s.Response[IO],name: String) = r.headers.headers.find(_.name == CIString(name)).map(_.value).getOrElse("")
    for
      dir <- IO.blocking {
        val dir = java.nio.file.Files.createDirectory(f.config.dataDir.getParent.resolve("viewer"))
        java.nio.file.Files.writeString(dir.resolve("index.html"),"""<meta id="manure-viewer" data-path="__MANURE_PATH__" data-raw-url="__MANURE_RAW_URL__" data-download-url="__MANURE_DOWNLOAD_URL__" data-kind="__MANURE_KIND__"><script src="__MANURE_ASSET_BASE__/viewer.js"></script>""")
        Vector("viewer.js","styles.css","graphviz-worker.js","pdf.worker.min.mjs","pdf.renderer.min.mjs").foreach(n => java.nio.file.Files.writeString(dir.resolve(n),"asset:" + n))
        dir
      }
      h = app(f,_.copy(viewerDir=Some(dir)))
      a <- f.artifacts.init(f.identity,InitUpload("viewer",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry(name,false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      id = a.artifact.id
      base = s"/view/$id"
      _ <- f.artifacts.putChunk(f.identity,id,name,0,bytes,SecretCodec.sha256(bytes))
      _ <- f.artifacts.finish(f.identity,id)
      raw <- h.app.run(request(Method.GET,base + "/"))
      rawBody <- raw.as[String]
      _ <- IO { assertEquals(rawBody,Exact.string(bytes)); assertEquals(value(raw,"Vary"),"Accept") }
      _ <- Vector("*/*","application/json","text/html;q=0","application/xhtml+xml").traverse_ { accept =>
        h.app.run(request(Method.GET,base + "/").putHeaders(hdr("Accept",accept))).flatMap(r => r.as[String].flatMap(b => IO(assertEquals(b,Exact.string(bytes)))))
      }
      shell <- h.app.run(request(Method.GET,base + "/").putHeaders(hdr("Accept","text/html")))
      html <- shell.as[String]
      _ <- IO {
        assertEquals(shell.status.code,200)
        assert(html.contains("a&amp;&quot;&lt;馬&gt;.md"))
        assert(html.contains(base + "/__manure/raw/" + encoded))
        assert(html.contains("src=\"" + base + "/__manure/viewer/viewer.js\""))
        assert(value(shell,"Content-Security-Policy").contains("script-src 'self' 'wasm-unsafe-eval'"))
        // Regression: Chromium blocks Mermaid's generated inline SVG styles without this allowance.
        val policy = value(shell,"Content-Security-Policy")
        assert(policy.contains("style-src 'self' 'unsafe-inline'"))
        assertEquals(policy.split(";").map(_.trim).find(_.startsWith("script-src ")),Some("script-src 'self' 'wasm-unsafe-eval'"))
        assert(policy.contains("object-src 'none'"))
        assert(policy.contains("frame-src 'none'"))
      }
      _ <- Vector(base + "/",base + "/__manure/raw/" + encoded,base + "/__manure/view/" + encoded,base + "/__manure/files/" + encoded + "/content").traverse_ { path =>
        h.app.run(request(Method.GET,path).putHeaders(hdr("Accept","text/html"),hdr("Range","bytes=2-7"))).flatMap { r =>
          r.as[String].flatMap(b => IO { assertEquals(r.status.code,206); assertEquals(b,"viewer") })
        }
      }
      direct <- h.app.run(request(Method.GET,base + "/" + encoded).putHeaders(hdr("Accept","text/html")))
      directBody <- direct.as[String]
      _ <- IO(assertEquals(directBody,Exact.string(bytes)))
      asset <- h.app.run(request(Method.GET,base + "/__manure/viewer/pdf.renderer.min.mjs"))
      assetBody <- asset.as[String]
      _ <- IO(assertEquals(assetBody,"asset:pdf.renderer.min.mjs"))
      _ <- Vector("index.html","../index.html","unknown.js","viewer.js/extra").traverse_ { path =>
        h.app.run(request(Method.GET,base + "/__manure/viewer/" + path)).flatMap(r => IO(assertEquals(r.status.code,404)))
      }
      missing <- h.app.run(request(Method.GET,base + "/__manure/view/no.md"))
      _ <- IO(assertEquals(missing.status.code,404))
      disabled <- app(f,_.copy(viewerDir=None)).app.run(request(Method.GET,base + "/").putHeaders(hdr("Accept","text/html")))
      disabledBody <- disabled.as[String]
      _ <- IO(assertEquals(disabledBody,Exact.string(bytes)))
      absent <- app(f,_.copy(viewerDir=Some(dir.resolve("missing")))).app.run(request(Method.GET,base + "/").putHeaders(hdr("Accept","text/html")))
      _ <- IO(assertEquals(absent.status.code,404))
      site <- f.artifacts.init(f.identity,InitUpload("directory",ArtifactKind.Directory,Visibility.Public,
        Vector("index.html","note.md").map(n => ManifestEntry(n,false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      _ <- Vector("index.html","note.md").traverse_(n => f.artifacts.putChunk(f.identity,site.artifact.id,n,0,bytes,SecretCodec.sha256(bytes)))
      _ <- f.artifacts.finish(f.identity,site.artifact.id)
      _ <- Vector("/","/note.md").traverse_ { suffix =>
        h.app.run(request(Method.GET,s"/view/${site.artifact.id}" + suffix).putHeaders(hdr("Accept","text/html"))).flatMap(r => r.as[String].flatMap(b => IO(assertEquals(b,Exact.string(bytes)))))
      }
      explicit <- h.app.run(request(Method.GET,s"/view/${site.artifact.id}/__manure/view/note.md"))
      explicitBody <- explicit.as[String]
      _ <- IO { assertEquals(explicit.status.code,200); assert(explicitBody.contains("data-kind=\"markdown\"")) }
      unsupported <- h.app.run(request(Method.GET,s"/view/${site.artifact.id}/__manure/view/index.html"))
      _ <- IO(assertEquals(unsupported.status.code,404))
      _ <- IO.blocking {
        val oversized = new java.io.RandomAccessFile(dir.resolve("styles.css").toFile,"rw")
        try oversized.setLength(16777217L) finally oversized.close()
      }
      oversized <- h.app.run(request(Method.GET,base + "/__manure/viewer/styles.css"))
      _ <- IO(assertEquals(oversized.status.code,404))
      sub = app(f,_.copy(viewerDir=Some(dir),contentMode="subdomain",contentSuffix="localhost"))
      subShell <- sub.app.run(request(Method.GET,"/").putHeaders(hdr("Host",id + ".localhost:47329"),hdr("Accept","text/html;q=0.8")))
      subHtml <- subShell.as[String]
      _ <- IO { assertEquals(subShell.status.code,200); assert(subHtml.contains("src=\"/__manure/viewer/viewer.js\"")); assert(!subHtml.contains(base)) }
      _ <- f.artifacts.patch(f.identity,id,ArtifactPatch(None,Some(Visibility.External),TtlPatch.Unchanged))
      _ <- Vector("/__manure/view/" + encoded,"/__manure/viewer/viewer.js","/__manure/raw/" + encoded).traverse_ { path =>
        h.app.run(request(Method.GET,base + path)).flatMap { r => r.as[String].flatMap(b => IO { assert(r.status.code != 200); assert(!b.contains("<meta")); assert(!b.contains("asset:")) }) }
      }
      _ <- f.artifacts.delete(f.identity,id)
      deleted <- h.app.run(request(Method.GET,base + "/").putHeaders(hdr("Accept","text/html")))
      _ <- IO(assertEquals(deleted.status.code,404))
    yield ()
  }}

  // Specified (UX-M4): the listing is styled only by the content shell (unlock_shell_dir: the shared design system,
  // content.css, chrome.js), under a policy that admits nothing else of the content origin, which also serves uploaded
  // files. The shell does not depend on the dashboard or the viewer being enabled; without a shell the page is bare.
  test("directory listing uses the content shell under a reserved-asset CSP, independent of dashboard and viewer") { run { (f,_) =>
    val files = Vector("docs/notes.txt" -> "plain", "docs/a\"<b>.py" -> "print(1)")
    val shellAssets = Vector("/__manure/shell/ui/tokens.css","/__manure/shell/ui/components.css","/__manure/shell/content.css")
    def value(r: org.http4s.Response[IO],name: String) = r.headers.headers.find(_.name == CIString(name)).map(_.value).getOrElse("")
    for
      shell <- IO.blocking {
        val directory = f.rootPath.resolve("content-shell")
        java.nio.file.Files.createDirectories(directory.resolve("ui"))
        Vector("ui/tokens.css","ui/components.css","content.css").foreach(name => java.nio.file.Files.writeString(directory.resolve(name),":root {}"))
        java.nio.file.Files.writeString(directory.resolve("chrome.js"),"export {};")
        java.nio.file.Files.writeString(directory.resolve("ui/README.md"),"not a served asset")
        directory
      }
      a <- f.artifacts.init(f.identity,InitUpload("listing",ArtifactKind.Directory,Visibility.Public,
        files.map { (p,b) => ManifestEntry(p,false,Exact.utf8(b).length,SecretCodec.sha256(Exact.utf8(b))) },None,Vector.empty,None,None))
      _ <- files.traverse_ { (p,b) => f.artifacts.putChunk(f.identity,a.artifact.id,p,0,Exact.utf8(b),SecretCodec.sha256(Exact.utf8(b))) }
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      _ <- Vector("path","subdomain").traverse_ { mode =>
        // Neither the dashboard nor the viewer is enabled: the listing still gets its whole presentation.
        val h = app(f,_.copy(viewerDir=None,dashboardDir=None,unlockShellDir=Some(shell),contentMode=mode,contentSuffix="localhost"))
        val bare = app(f,_.copy(unlockShellDir=None,contentMode=mode,contentSuffix="localhost"))
        val mount = if mode == "path" then s"/view/${a.artifact.id}" else ""
        val host = if mode == "path" then "127.0.0.1:47329" else a.artifact.id + ".localhost:47329"
        def req(path: String) = request(Method.GET,mount + path).putHeaders(Header.Raw(CIString("Host"),host))
        val reserved = "http://" + host + mount + "/__manure/"
        for
          listing <- h.app.run(req("/docs/"))
          html <- listing.as[String]
          _ <- IO {
            assertEquals(listing.status.code,200)
            shellAssets.foreach(css => assert(html.contains("<link rel=\"stylesheet\" href=\"" + mount + css + "\">"),s"$mode listing lacks $css"))
            assert(html.contains("<script type=\"module\" src=\"" + mount + "/__manure/shell/chrome.js\"></script>"))
            assert(!html.contains("/__manure/viewer/styles.css") && !html.contains("/__manure/viewer/viewer.js"),"no viewer assets without a README")
            val policy = value(listing,"Content-Security-Policy").split(";").map(_.trim).toVector
            assertEquals(policy.find(_.startsWith("default-src ")),Some("default-src 'none'"))
            assertEquals(policy.find(_.startsWith("style-src ")),Some(s"style-src ${reserved}shell/"))
            assertEquals(policy.find(_.startsWith("script-src ")),Some(s"script-src ${reserved}shell/"))
            assert(!policy.exists(d => d.contains("'self'") || d.contains("unsafe")),policy)
            assert(html.contains("a&quot;&lt;b&gt;.py") && !html.contains("a\"<b>.py"),"listing names are escaped")
          }
          _ <- (shellAssets :+ "/__manure/shell/chrome.js").traverse_ { asset => h.app.run(req(asset)).flatMap(r => IO(assertEquals(r.status.code,200,asset))) }
          hidden <- h.app.run(req("/__manure/shell/ui/README.md"))
          _ <- IO(assertEquals(hidden.status.code,404))
          plain <- bare.app.run(req("/docs/"))
          plainHtml <- plain.as[String]
          missing <- bare.app.run(req("/__manure/shell/content.css"))
          _ <- IO {
            assertEquals(plain.status.code,200)
            assert(plainHtml.contains("aria-label=\"Directory contents\""))
            assert(!plainHtml.contains("/__manure/shell/") && !plainHtml.contains("<script"),"without a shell the listing references no shell asset")
            assert(!value(plain,"Content-Security-Policy").contains("script-src"))
            assertEquals(missing.status.code,404)
          }
        yield ()
      }
    yield ()
  }}
  // Regression (UX-M4): source files downloaded instead of previewing; archives stay downloads behind an explicit card.
  // Specified: every type except HTML has a viewer page. Well-known names are text, media get a player, and a type
  // that is not listed is `unknown` (shown as text when its content is text, otherwise a download card).
  // What a browser, a client that does not ask for HTML and a byte range are answered for each named file. `kind`:
  // the viewer's marker, or None where the stored bytes are served raw. One case a kind of file, none uploading more
  // than five names: the nineteen names in one case passed the 30-second bound of a case on the ClickHouse leg
  // under host load.
  private def negotiatesViewer(files: (String,Option[String])*): Unit = run { (f,_) =>
    val viewer = Some(java.nio.file.Path.of(sys.env("MANURE_SOURCE_ROOT"),"manure/web/viewer"))
    val h = app(f,_.copy(viewerDir=viewer))
    files.toVector.traverse_ { (name,kind) =>
      val bytes = Exact.utf8("payload of " + name)
      for
        a <- f.artifacts.init(f.identity,InitUpload(name,ArtifactKind.File,Visibility.Public,Vector(ManifestEntry(name,false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
        _ <- f.artifacts.putChunk(f.identity,a.artifact.id,name,0,bytes,SecretCodec.sha256(bytes))
        _ <- f.artifacts.finish(f.identity,a.artifact.id)
        response <- h.app.run(request(Method.GET,s"/view/${a.artifact.id}/").putHeaders(Header.Raw(CIString("Accept"),"text/html")))
        body <- response.as[String]
        unshelled <- app(f,_.copy(viewerDir=viewer,unlockShellDir=None)).app.run(request(Method.GET,s"/view/${a.artifact.id}/").putHeaders(Header.Raw(CIString("Accept"),"text/html")))
        unshelledBody <- unshelled.as[String]
        _ <- IO {
          assertEquals(response.status.code,200)
          kind match
            case Some(value) =>
              assert(body.contains("data-kind=\"" + value + "\""),name)
              assert(body.contains("href=\"/view/" + a.artifact.id + "/__manure/shell/content.css\""),"viewer links the content shell")
              assert(unshelledBody.contains("data-kind=\"" + value + "\"") && !unshelledBody.contains("__manure/shell"),"no shell links without a shell directory")
            case None => assertEquals(body,Exact.string(bytes))
        }
        // Clients that do not ask for HTML, and byte ranges, always get the stored bytes.
        direct <- h.app.run(request(Method.GET,s"/view/${a.artifact.id}/"))
        directBody <- direct.as[String]
        ranged <- h.app.run(request(Method.GET,s"/view/${a.artifact.id}/").putHeaders(Header.Raw(CIString("Accept"),"text/html"),Header.Raw(CIString("Range"),"bytes=0-6")))
        rangedBody <- ranged.as[String]
        _ <- IO {
          assertEquals(directBody,Exact.string(bytes),name)
          assertEquals(ranged.status.code,206,name)
          assertEquals(rangedBody,"payload",name)
        }
      yield ()
    }
  }
  test("file artifacts negotiate a viewer by type: text, by extension") {
    negotiatesViewer("summarise.py" -> Some("text"),"fix.diff" -> Some("text"),"Main.kt" -> Some("text"),"flake.lock" -> Some("text")) }
  test("file artifacts negotiate a viewer by type: text, by name") {
    negotiatesViewer("Makefile" -> Some("text"),"Dockerfile" -> Some("text"),"LICENSE" -> Some("text"),".gitignore" -> Some("text")) }
  test("file artifacts negotiate a viewer by type: media") {
    negotiatesViewer("demo.webm" -> Some("video"),"clip.MP4" -> Some("video"),"tone.wav" -> Some("audio")) }
  test("file artifacts negotiate a viewer by type: archive card") { negotiatesViewer("bundle.zip" -> Some("archive")) }
  test("file artifacts negotiate a viewer by type: unknown") {
    negotiatesViewer("model.safetensors" -> Some("unknown"),"run-20261120" -> Some("unknown"),"BUILD" -> Some("unknown"),"html" -> Some("unknown"),
      "page.html." -> Some("unknown")) }
  test("file artifacts negotiate a viewer by type: HTML stays raw bytes") { negotiatesViewer("page.html" -> None,"PAGE.HTM" -> None) }
  // Specified: the viewer page may load media of its own origin (audio and video players) and nothing else new.
  test("the viewer policy admits same-origin media; media files have media types on their raw URL") { run { (f,_) =>
    val viewer = Some(java.nio.file.Path.of(sys.env("MANURE_SOURCE_ROOT"),"manure/web/viewer"))
    val h = app(f,_.copy(viewerDir=viewer))
    val files = Vector("demo.webm" -> "video/webm","clip.mp4" -> "video/mp4","take.mov" -> "video/quicktime","old.ogv" -> "video/ogg","song.mp3" -> "audio/mpeg",
      "tone.wav" -> "audio/wav","voice.ogg" -> "audio/ogg","voice.opus" -> "audio/ogg","track.m4a" -> "audio/mp4","master.flac" -> "audio/flac","raw.aac" -> "audio/aac")
    def value(r: org.http4s.Response[IO],name: String) = r.headers.headers.find(_.name == CIString(name)).map(_.value).getOrElse("")
    for
      a <- f.artifacts.init(f.identity,InitUpload("media",ArtifactKind.Directory,Visibility.Public,
        files.map((path,_) => ManifestEntry(path,false,Exact.utf8(path).length,SecretCodec.sha256(Exact.utf8(path)))),None,Vector.empty,None,None))
      _ <- files.traverse_((path,_) => f.artifacts.putChunk(f.identity,a.artifact.id,path,0,Exact.utf8(path),SecretCodec.sha256(Exact.utf8(path))))
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      _ <- files.traverse_ { (path,mime) =>
        for
          page <- h.app.run(request(Method.GET,s"/view/${a.artifact.id}/__manure/view/$path"))
          html <- page.as[String]
          bytes <- h.app.run(request(Method.GET,s"/view/${a.artifact.id}/__manure/raw/$path").putHeaders(Header.Raw(CIString("Range"),"bytes=2-4")))
          part <- bytes.as[String]
          _ <- IO {
            assertEquals(page.status.code,200,path)
            assert(html.contains("data-kind=\"" + mime.takeWhile(_ != '/') + "\""),path)
            val policy = value(page,"Content-Security-Policy").split(";").map(_.trim).toVector
            assertEquals(policy.find(_.startsWith("media-src ")),Some("media-src 'self'"),path)
            assertEquals(policy.find(_.startsWith("default-src ")),Some("default-src 'none'"),path)
            assertEquals(value(bytes,"Content-Type"),mime,path)
            assertEquals(bytes.status.code,206,"players seek with byte ranges")
            assertEquals(part,path.substring(2,5),path)
          }
        yield ()
      }
    yield ()
  }}
  // Regression: a text file inside a directory artifact was application/octet-stream on its own URL, so a browser
  // downloaded run.sh, fix.diff or values.yaml instead of showing it. Site assets and unknown types keep their type.
  test("files of text types are served as text/plain on their direct and raw URLs") { run { (f,h) =>
    val plain = "text/plain; charset=utf-8"
    val expected = Vector("run.sh" -> plain,"fix.diff" -> plain,"values.yaml" -> plain,"src/Main.scala" -> plain,"tool.py" -> plain,"notes.txt" -> plain,
      "build.log" -> plain,"table.csv" -> plain,"config.xml" -> plain,"data.json" -> "application/json","app.js" -> "application/javascript; charset=utf-8",
      "site.css" -> "text/css; charset=utf-8","page.html" -> "text/html; charset=utf-8","photo.png" -> "image/png","blob.bin" -> "application/octet-stream",
      "bundle.zip" -> "application/octet-stream","noextension" -> "application/octet-stream","Makefile" -> plain,"docker/Dockerfile" -> plain,
      "LICENSE" -> plain,".gitignore" -> plain,"flake.lock" -> plain,"demo.webm" -> "video/webm","tone.wav" -> "audio/wav",
      // Regression (review F5): the type was taken from the text after any dot of the path, so these were text/html.
      "html" -> "application/octet-stream","page.html." -> "application/octet-stream","dir.html/data" -> "application/octet-stream","dir.html/readme" -> plain)
    def contentType(r: org.http4s.Response[IO]) = r.headers.headers.find(_.name == CIString("Content-Type")).map(_.value)
    for
      a <- f.artifacts.init(f.identity,InitUpload("types",ArtifactKind.Directory,Visibility.Public,
        expected.map((path,_) => ManifestEntry(path,false,Exact.utf8(path).length,SecretCodec.sha256(Exact.utf8(path)))),None,Vector.empty,None,None))
      _ <- expected.traverse_((path,_) => f.artifacts.putChunk(f.identity,a.artifact.id,path,0,Exact.utf8(path),SecretCodec.sha256(Exact.utf8(path))))
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      _ <- expected.traverse_ { (path,mime) =>
        Vector(s"/view/${a.artifact.id}/$path",s"/view/${a.artifact.id}/__manure/raw/$path").traverse_ { url =>
          for
            response <- h.app.run(request(Method.GET,url).putHeaders(Header.Raw(CIString("Accept"),"text/html")))
            body <- response.as[String]
            _ <- IO {
              assertEquals(response.status.code,200,url)
              assertEquals(contentType(response),Some(mime),url)
              assertEquals(response.headers.headers.find(_.name == CIString("X-Content-Type-Options")).map(_.value),Some("nosniff"),url)
              assertEquals(body,path,"the bytes are the stored file")
            }
          yield ()
        }
      }
      download <- h.app.run(request(Method.GET,s"/view/${a.artifact.id}/__manure/files/run.sh/content"))
      _ <- download.body.compile.drain
      _ <- IO(assertEquals(contentType(download),Some("application/octet-stream"),"attachment downloads stay opaque"))
    yield ()
  }}
  // Regression: directories without an index were inaccessible, including empty uploads.
  // Behavioral-Active / Blackbox / Good Communication (memory or owned PostgreSQL + filesystem).
  test("no-index directories browse immediate children, nested and empty directories") { run { (f,h) =>
    for
      a <- f.artifacts.init(f.identity,InitUpload("directory",ArtifactKind.Directory,Visibility.Public,
        Vector(ManifestEntry("nested",true,0,""),ManifestEntry("empty",true,0,""),
          ManifestEntry("nested/leaf",true,0,""),ManifestEntry("a & <b>.md",false,0,SecretCodec.sha256(Array.emptyByteArray))),None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      base = s"/view/${a.artifact.id}"
      root <- h.app.run(request(Method.GET,base + "/"))
      html <- root.as[String]
      _ <- IO {
        assertEquals(root.status.code,200)
        assert(html.contains("a &amp; &lt;b&gt;.md"))
        assert(html.contains(base + "/__manure/view/a%20%26%20%3Cb%3E.md"))
        assert(html.contains(base + "/nested/"))
        assert(!html.contains("nested/leaf"))
      }
      redirect <- h.app.run(request(Method.GET,base + "/nested"))
      _ <- IO(assertEquals(redirect.status.code,303))
      _ <- Vector("nested/","nested/leaf/","empty/").traverse_ { path =>
        h.app.run(request(Method.GET,base + "/" + path)).flatMap { r =>
          r.as[String].map { body => assertEquals(r.status.code,200); assert(body.contains("Parent directory")) }
        }
      }
      absent <- h.app.run(request(Method.GET,base + "/absent/"))
      _ <- IO(assertEquals(absent.status.code,404))
    yield ()
  }}
  test("directory README uses local Markdown preview; html then htm indices retain original bytes") { run { (f,_) =>
    val files = Vector("README.md" -> "# Read me", "site/index.htm" -> "htm site",
      "both/index.html" -> "html wins", "both/index.htm" -> "htm loses", "site/README.md" -> "not a preview",
      "nested/README.md" -> "# Nested")
    val h = app(f,_.copy(viewerDir=Some(java.nio.file.Path.of(sys.env("MANURE_SOURCE_ROOT"),"manure/web/viewer"))))
    for
      a <- f.artifacts.init(f.identity,InitUpload("<directory>",ArtifactKind.Directory,Visibility.Public,
        files.map { (p,b) => ManifestEntry(p,false,Exact.utf8(b).length,SecretCodec.sha256(Exact.utf8(b))) },None,Vector.empty,None,None))
      _ <- files.traverse_ { (p,b) => f.artifacts.putChunk(f.identity,a.artifact.id,p,0,Exact.utf8(b),SecretCodec.sha256(Exact.utf8(b))) }
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      base = s"/view/${a.artifact.id}"
      _ <- Vector("" -> "README.md", "nested/" -> "nested/README.md").traverse_ { (dir,readme) =>
        h.app.run(request(Method.GET,base + "/" + dir)).flatMap { r => r.as[String].map { html =>
          assertEquals(r.status.code,200)
          assert(html.contains("aria-label=\"Directory contents\""))
          assert(html.contains("data-kind=\"markdown\""))
          assert(html.contains("data-raw-url=\"" + base + "/__manure/raw/" + readme + "\""))
          assert(html.contains("&lt;directory&gt;"))
          assert(!html.contains("# Read me"),"README bytes are rendered by the existing local viewer, not inserted as HTML")
          assert(r.headers.headers.exists(x => x.name == CIString("Content-Security-Policy") && x.value.contains("frame-src 'none'")))
        }}
      }
      _ <- Vector("site/" -> "htm site","both/" -> "html wins").traverse_ { (dir,expected) =>
        h.app.run(request(Method.GET,base + "/" + dir)).flatMap(r => r.as[String].map(b => assertEquals(b,expected)))
      }
      raw <- h.app.run(request(Method.GET,base + "/README.md"))
      text <- raw.as[String]
      _ <- IO(assertEquals(text,"# Read me"))
      disabled <- app(f,_.copy(viewerDir=None)).app.run(request(Method.GET,base + "/"))
      html <- disabled.as[String]
      _ <- IO { assertEquals(disabled.status.code,200); assert(html.contains("Directory contents")); assert(!html.contains("data-kind")) }
      sub = app(f,_.copy(viewerDir=Some(java.nio.file.Path.of(sys.env("MANURE_SOURCE_ROOT"),"manure/web/viewer")),contentMode="subdomain",contentSuffix="localhost"))
      response <- sub.app.run(request(Method.GET,"/").putHeaders(Header.Raw(CIString("Host"),a.artifact.id+".localhost:47329")))
      subHtml <- response.as[String]
      _ <- IO { assertEquals(response.status.code,200); assert(subHtml.contains("href=\"/site/\"")); assert(subHtml.contains("data-raw-url=\"/__manure/raw/README.md\"")) }
      empty <- f.artifacts.init(f.identity,InitUpload("empty",ArtifactKind.Directory,Visibility.Public,Vector.empty,None,Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,empty.artifact.id)
      emptyResponse <- h.app.run(request(Method.GET,s"/view/${empty.artifact.id}/"))
      emptyHtml <- emptyResponse.as[String]
      _ <- IO { assertEquals(emptyResponse.status.code,200); assert(emptyHtml.contains("Empty directory")) }
    yield ()
  }}
  // Regression: a lowercase readme.md was listed but not rendered.
  // Behavioral-Active / Blackbox / Good Communication (memory or owned PG + filesystem).
  test("directory README matching is immediate, case-insensitive and deterministically preferred") { run { (f,_) =>
    val files = Vector("lower/readme.md", "upper/README.md", "upper/readme.md", "upper/ReadMe.md",
      "prefer-lower/readme.md", "prefer-lower/ReadMe.md", "mixed/Readme.MD", "mixed/ReadMe.md",
      "not-immediate/deeper/readme.md", "directory/README.md/child.txt")
    val bytes = Exact.utf8("# Readme variant")
    val h = app(f,_.copy(viewerDir=Some(java.nio.file.Path.of(sys.env("MANURE_SOURCE_ROOT"),"manure/web/viewer"))))
    for
      a <- f.artifacts.init(f.identity,InitUpload("readme cases",ArtifactKind.Directory,Visibility.Public,
        files.map(p => ManifestEntry(p,false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      _ <- files.traverse_(p => f.artifacts.putChunk(f.identity,a.artifact.id,p,0,bytes,SecretCodec.sha256(bytes)))
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
      base = s"/view/${a.artifact.id}"
      _ <- Vector("lower" -> "readme.md", "upper" -> "README.md", "prefer-lower" -> "readme.md", "mixed" -> "ReadMe.md").traverse_ { (dir,name) =>
        h.app.run(request(Method.GET,base + "/" + dir + "/")).flatMap { response => response.as[String].map { html =>
          assertEquals(response.status.code,200)
          assert(html.contains("data-kind=\"markdown\""),s"missing Markdown preview for $dir/$name")
          assert(html.contains("data-path=\"" + dir + "/" + name + "\""),s"wrong README preference for $dir")
        }}
      }
      _ <- Vector("not-immediate", "directory").traverse_ { dir =>
        h.app.run(request(Method.GET,base + "/" + dir + "/")).flatMap { response => response.as[String].map { html =>
          assertEquals(response.status.code,200)
          assert(!html.contains("data-kind="),"only immediate regular README files may render")
        }}
      }
    yield ()
  }}

  // ---- The gate's two sides (slice S2-PM, design 2.2 and 2.8). ----

  test("a deletion beside readers of the same artifact: each open of the file gives the whole file or not-found, and each answer of the route is 404 or 200 with the whole file; never another failure") { run { (f,h) =>
    val content = Exact.utf8("read beside a deletion")
    val upload: IO[String] = for
      a <- f.artifacts.init(f.identity,InitUpload("beside",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry("a.txt",false,content.length,SecretCodec.sha256(content))),None,Vector.empty,None,None))
      _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"a.txt",0,content,SecretCodec.sha256(content))
      ready <- f.artifacts.finish(f.identity,a.artifact.id)
    yield ready.id
    val whole = "the whole file"
    val absent = "not found"
    /** One request for the file through the route: how it ended. The route takes two units of work, the
      * authorisation's (`contentInfo`) and the open's (`openContent`), and answers when the file is open (owner
      * decision Q355): an artifact that is deleted between the two is the second unit's refusal, `404`, and a file
      * that was opened is sent whole whatever becomes of its artifact. No answer has another end. */
    def request(id: String): IO[String] = h.app.run(this.request(Method.GET,s"/api/current/artifacts/$id/files/a.txt/content")).flatMap { response =>
      response.body.compile.to(Array).attempt.map {
        case Right(bytes) if response.status.code == 200 && java.util.Arrays.equals(bytes,content) => whole
        case Right(_) if response.status.code == 404 => absent
        case other => s"a failure: status ${response.status.code}, body ${other.fold(_.getClass.getSimpleName,bytes => s"of ${bytes.length} bytes")}"
      }
    }
    /** One open of the file by the service, which is what the gate's reading side is about: the file is read whole,
      * also when its trees went after it was opened, or the artifact is absent. */
    def open(id: String): IO[String] = f.artifacts.openContent(id,"a.txt",None,None,None).use((_,file) => IO.blocking(file.read(0,content.length))).attempt.map {
      case Right(bytes) if java.util.Arrays.equals(bytes,content) => whole
      case Left(refused: DomainError) if refused.code == "not-found" => absent
      case other => s"a failure: ${other.fold(_.getClass.getSimpleName,bytes => s"${bytes.length} bytes")}"
    }
    /** Reads until the deletion has ended, and once more after it. */
    def reader(read: IO[String],deleted: Deferred[IO,Unit]): IO[Vector[String]] =
      def loop(seen: Vector[String]): IO[Vector[String]] = read.flatMap { answer =>
        deleted.tryGet.flatMap(ended => if ended.isEmpty then loop(seen :+ answer) else read.map(last => seen :+ answer :+ last))
      }
      loop(Vector.empty)
    (1 to 4).toVector.traverse_ { _ => for
      id <- upload
      deleted <- Deferred[IO,Unit]
      requests <- (1 to 3).toVector.traverse(_ => reader(request(id),deleted).start)
      opens <- (1 to 3).toVector.traverse(_ => reader(open(id),deleted).start)
      _ <- f.artifacts.delete(f.identity,id)
      _ <- deleted.complete(())
      answered <- requests.traverse(_.joinWithNever)
      opened <- opens.traverse(_.joinWithNever)
      _ <- IO {
        assertEquals(answered.flatten.toSet -- Set(whole,absent),Set.empty[String])
        assertEquals(opened.flatten.toSet -- Set(whole,absent),Set.empty[String])
        assertEquals((answered ++ opened).map(_.last),Vector.fill(6)(absent))
      }
    yield () }
  }}

  // ---- The store's own failures at the routes (slice S2-PM, design 2.1). ----

  /** The adapter over stores that fail the units a case names ([[StoreFaults]]). */
  private def failingApp(f: BackendFixture): IO[(StoreFaults,Http)] = Semaphore[IO](1L).map { exclusion =>
    val faults = new StoreFaults
    val config = f.config.copy(apiOrigin=ApiOrigin.parse("http://127.0.0.1:47329"),port=47329)
    val auth = new Auth(config.users,config.accounts)
    val metadata = faults.metadata(f.metadata)
    val artifacts = TestArtifacts(metadata,f.payloads,config.limits,f.clock,f.auth,f.lease,exclusion,f.faults)
    val search = SearchFixture.query(faults.search(f.backend.stores(config).search),f.lease,config,auth,f.clock,new SearchProjection(config),None)
    val accounts = AccountFixture.accounts(metadata,auth)
    (faults,AccountFixture.http(config,artifacts,BackendFixture.catalogue(artifacts,config.limits,f.clock),auth,f.clock,search,accounts,
      metadata,gate,FastPasswordHasher,BackendFixture.unmeasured))
  }
  test("a unit that the store fails is answered 503 unavailable with Retry-After 5 at every route, whatever the class: the credential's unit and the operation's, of a command, a query and a file, the unit in which the file is opened included; nothing of a refused unit is stored") { leg.resource.use { f => failingApp(f).flatMap { (faults,h) =>
    /** The status, the failure's code and the Retry-After of `r` when the unit `skip` units on of `port` fails. */
    def answered(port: String,skip: Int,cause: Throwable,point: FaultPoint,r: Request[IO]): IO[(Int,Option[wire.ErrorCode],Option[String])] = for
      _ <- faults.fail(port,cause,point,skip)
      response <- h.app.run(r)
      body <- response.body.compile.to(Array)
    yield (response.status.code,failureCode(body),
      response.headers.headers.find(_.name == CIString("Retry-After")).map(_.value))
    /** The units of the metadata port that `r` takes when nothing fails. */
    def unitsOf(r: Request[IO]): IO[Int] = faults.units *> h.app.run(r).flatMap(_.body.compile.drain) *> faults.units.map(_.count(_.startsWith("metadata.")))
    val unavailable = (503,Option[wire.ErrorCode](wire.ErrorCode.Unavailable),Option("5"))
    val content = Exact.utf8("abc")
    val init = command(wire.Command.InitUpload("empty",wire.ArtifactKind.Directory,wire.Visibility.Internal,None,Nil,Nil,None,None),Some(f.token))
    val query = command(wire.Command.Search(wire.SearchQuery("needle",wire.SearchMode.Lexical,wire.SearchFilter(None,None,None,Nil,None,None),1,None)),Some(f.token))
    for
      a <- f.artifacts.init(f.identity,InitUpload("needle",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry("a.txt",false,content.length,SecretCodec.sha256(content))),None,Vector.empty,None,None))
      _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"a.txt",0,content,SecretCodec.sha256(content))
      ready <- f.artifacts.finish(f.identity,a.artifact.id)
      file = request(Method.GET,s"/api/current/artifacts/${ready.id}/files/a.txt/content")
      get = command(wire.Command.GetArtifact(ready.id),Some(f.token))
      // The last unit of a command is the operation's; the ones before it judge the credential. This init is stored.
      reading <- unitsOf(get)
      initializing <- unitsOf(init)
      _ <- IO(assert(reading >= 2 && initializing >= 2,s"a command's units: $reading and $initializing"))
      _ <- StoreFaults.classes.traverse_ { cause => for
        credential <- answered("metadata",0,cause,FaultPoint.Refused,command(wire.Command.Whoami(),Some(f.token)))
        operation <- answered("metadata",reading-1,cause,FaultPoint.Refused,get)
        writing <- answered("metadata",initializing-1,cause,FaultPoint.Refused,init)
        found <- answered("search",0,cause,FaultPoint.Refused,query)
        delivered <- answered("search",1,cause,FaultPoint.Refused,query)
        download <- answered("metadata",0,cause,FaultPoint.Refused,file)
        // The file is opened in the request's second unit of work, and the head is made when that unit has ended
        // (owner decision Q355): a failure of the store there is the route's answer like every other.
        opened <- answered("metadata",1,cause,FaultPoint.Refused,file)
        _ <- IO(assertEquals(Vector(credential,operation,writing,found,delivered,download,opened),Vector.fill(7)(unavailable),cause.getMessage))
      yield () }
      refused <- f.metadata.transaction(_.sessions(None))
      // A unit that kept its work behind a lost answer is answered the same: the client cannot tell the two apart.
      lost <- answered("metadata",initializing-1,StoreFaults.unknown,FaultPoint.AfterCommit,init)
      kept <- f.metadata.transaction(_.sessions(None))
      _ <- IO { assertEquals(lost,unavailable); assertEquals((refused,kept),(1L,2L)) }
      // The same requests are answered once the store answers.
      who <- h.app.run(command(wire.Command.Whoami(),Some(f.token)))
      got <- h.app.run(file)
      bytes <- got.body.compile.to(Array)
      _ <- IO { assertEquals((who.status.code,got.status.code),(200,200)); assertEquals(Exact.string(bytes),"abc") }
    yield ()
  }}.unsafeRunSync() }

  // ---- A finish that finds its artifact publishing, at the route (slice M-R1, owner decision Q354). ----

  test("a finish that finds its artifact publishing and whose recovery the store fails, or its admission refuses, is answered 503 unavailable with Retry-After 5, whatever the class and the refusal, and the artifact stays publishing; the finish made again completes it and is answered the conflict, and the one after it the ready artifact") { leg.resource.use { f => failingApp(f).flatMap { (faults,h) =>
    val content = Exact.utf8("left publishing")
    def finish(id: String): Request[IO] = command(wire.Command.FinishUpload(id),Some(f.token))
    /** The status, the failure's code and the Retry-After of a finish of `id`. */
    def answered(id: String): IO[(Int,Option[wire.ErrorCode],Option[String])] = h.app.run(finish(id)).flatMap { response =>
      response.body.compile.to(Array).map { body =>
        (response.status.code,failureCode(body),
          response.headers.headers.find(_.name == CIString("Retry-After")).map(_.value))
      }
    }
    /** An upload with all its bytes that a publication marked `publishing` and left there. */
    val left: IO[String] = for
      a <- f.artifacts.init(f.identity,InitUpload("left",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry("a.txt",false,content.length,SecretCodec.sha256(content))),None,Vector.empty,None,None))
      _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"a.txt",0,content,SecretCodec.sha256(content))
      _ <- f.metadata.transaction(_.put(a.artifact.copy(state=UploadState.Publishing)))
    yield a.artifact.id
    def state(id: String): IO[Option[UploadState]] = f.metadata.transaction(_.artifact(id).map(_.state))
    for
      // The units of a recovering finish that nothing fails: the last of them is the recovery's.
      first <- left
      units <- faults.units *> h.app.run(finish(first)).flatMap(_.body.compile.drain) *> faults.units.map(_.count(_.startsWith("metadata.")))
      _ <- IO(assert(units >= 3,s"a recovering finish's units: $units"))
      admission = Vector("admission-full","admission-timeout","runtime-closed").map(code => ponygirls.runtime.RuntimeFailure(code))
      _ <- (StoreFaults.classes ++ admission).traverse_ { cause => for
        id <- left
        _ <- faults.fail("metadata",cause,FaultPoint.Refused,units-1)
        refused <- answered(id)
        between <- state(id)
        again <- answered(id)
        done <- answered(id)
        after <- state(id)
        _ <- IO {
          assertEquals((refused,between),((503,Option[wire.ErrorCode](wire.ErrorCode.Unavailable),Option("5")),Option(UploadState.Publishing)),cause.getMessage)
          assertEquals((again,done,after),((409,Option[wire.ErrorCode](wire.ErrorCode.StateConflict),Option.empty[String]),(200,Option.empty[wire.ErrorCode],Option.empty[String]),Option(UploadState.Ready)),cause.getMessage)
        }
      yield () }
    yield ()
  }}.unsafeRunSync() }

  test("a finish that finds its artifact publishing and whose recovery's unit committed behind a lost answer of the store is answered the same 503 unavailable with Retry-After 5: the artifact is ready, as the unit left it, and the finish made again is answered the ready artifact, 200") { leg.resource.use { f => failingApp(f).flatMap { (faults,h) =>
    val content = Exact.utf8("left publishing")
    /** The status, the failure's code and the Retry-After of a finish of `id`. */
    def answered(id: String): IO[(Int,Option[wire.ErrorCode],Option[String])] = h.app.run(command(wire.Command.FinishUpload(id),Some(f.token))).flatMap { response =>
      response.body.compile.to(Array).map(body => (response.status.code,failureCode(body),headerOf(response,"Retry-After")))
    }
    /** An upload with all its bytes that a publication marked `publishing` and left there. */
    val left: IO[String] = for
      a <- f.artifacts.init(f.identity,InitUpload("left",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry("a.txt",false,content.length,SecretCodec.sha256(content))),None,Vector.empty,None,None))
      _ <- f.artifacts.putChunk(f.identity,a.artifact.id,"a.txt",0,content,SecretCodec.sha256(content))
      _ <- f.metadata.transaction(_.put(a.artifact.copy(state=UploadState.Publishing)))
    yield a.artifact.id
    def state(id: String): IO[Option[UploadState]] = f.metadata.transaction(_.artifact(id).map(_.state))
    for
      // The units of a recovering finish that nothing fails: the last of them is the recovery's.
      first <- left
      units <- faults.units *> answered(first) *> faults.units.map(_.count(_.startsWith("metadata.")))
      _ <- IO(assert(units >= 3,s"a recovering finish's units: $units"))
      // The store's outcome is unknown to the service when the recovery's unit has committed (owner decision Q378):
      // the answer is the 503 of a unit the store refused, and the client, which cannot tell the two apart, makes
      // the finish again. Nothing was retried or undone in place: the artifact is what the unit made it.
      id <- left
      _ <- faults.fail("metadata",StoreFaults.unknown,FaultPoint.AfterCommit,units-1)
      lost <- answered(id)
      between <- state(id)
      again <- answered(id)
      after <- state(id)
      _ <- IO {
        assertEquals((lost,between),((503,Option[wire.ErrorCode](wire.ErrorCode.Unavailable),Option("5")),Option(UploadState.Ready)))
        assertEquals((again,after),((200,Option.empty[wire.ErrorCode],Option.empty[String]),Option(UploadState.Ready)))
      }
    yield ()
  }}.unsafeRunSync() }

  // ---- The file route opens its file before it answers (slice M-R1, owner decision Q355). ----

  /** The payloads of a case, remembering every file they opened: how a case sees that a file an answer held is
    * closed. An open file answers its size; a closed one refuses the call. `afterOpen` runs inside each open, when
    * the file is open, for a case that has something to do at that moment. */
  private final class OpenedFiles(underlying: Payloads) extends Payloads:
    private val files = new ConcurrentLinkedQueue[OpenedPayload]
    @volatile var afterOpen: () => Unit = () => ()
    /** When a file was last opened, on the clock of `IO.monotonic`, for a case that asks `afterOpen` to note it. */
    @volatile var openedAt: FiniteDuration = Duration.Zero
    export underlying.{open as _,*}
    def open(a: Artifact,path: String): OpenedPayload =
      val file = underlying.open(a,path)
      files.add(file); afterOpen(); file
    /** How many files were opened, and how many of them are still open. */
    def opened: Int = files.size
    def stillOpen: Int = files.asScala.count(file => try { file.size(); true } catch case _: java.nio.channels.ClosedChannelException => false)
  /** A store that counts the units of work begun since `reset`, runs what a case gave it when one has ended, and
    * remembers which grants its units put into the store. */
  private final class CountedUnits(underlying: Metadata) extends Metadata:
    private val begun = new AtomicInteger
    @volatile private var after: Int => IO[Unit] = _ => IO.unit
    @volatile private var ended: Int => IO[Unit] = _ => IO.unit
    /** The grants the units put, each as its hash and whether it is a one-time grant. */
    private val grants = new ConcurrentLinkedQueue[(String,Boolean)]
    /** From now on the units are counted from 1, and `next(n)` follows the end of the n-th. */
    def reset(next: Int => IO[Unit] = _ => IO.unit): IO[Unit] = IO { begun.set(0); after = next; ended = _ => IO.unit }
    /** As `reset`, with `next(n)` following the end of the n-th unit however it ended: a unit that refuses too. */
    def resetEnded(next: Int => IO[Unit]): IO[Unit] = IO { begun.set(0); after = _ => IO.unit; ended = next }
    def count: IO[Int] = IO(begun.get)
    /** How many grants the store holds of those that a unit of this adapter put into it, of both kinds: a look into
      * the store for every grant that a request to the adapter can have made. */
    def grantsStored: IO[Int] = underlying.read { tx =>
      grants.asScala.toVector.distinct.count((hash,oneTime) => if oneTime then tx.oneTime(hash).nonEmpty else tx.content(hash).nonEmpty)
    }
    private def unit[A](work: IO[A]): IO[A] = IO(begun.incrementAndGet()).flatMap(n => work.flatTap(_ => after(n)).guarantee(ended(n)))
    private final class Putting(tx: MetadataTxn) extends MetadataTxn:
      export tx.{putOneTime as _,putContent as _,*}
      def putOneTime(grant: OneTimeGrant): Unit = { grants.add((grant.hash,true)); tx.putOneTime(grant) }
      def putContent(grant: ContentGrant): Unit = { grants.add((grant.hash,false)); tx.putContent(grant) }
    def transaction[A](body: MetadataTxn => A): IO[A] = unit(underlying.transaction(tx => body(new Putting(tx))))
    def read[A](body: MetadataReads => A): IO[A] = unit(underlying.read(body))
  /** The adapter of a case about the file routes: over payloads that remember their opens, and over a store that
    * fails the units a case names and counts the units of a request. */
  private final case class FileRoutes(http: Http,files: OpenedFiles,faults: StoreFaults,units: CountedUnits)
  private def fileRoutes(f: BackendFixture,adjust: Config => Config = c => c): IO[FileRoutes] = Semaphore[IO](1L).map { exclusion =>
    val faults = new StoreFaults
    val units = new CountedUnits(faults.metadata(f.metadata))
    val files = new OpenedFiles(f.payloads)
    val artifacts = TestArtifacts(units,files,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults)
    FileRoutes(adapter(f,units,artifacts,adjust,FastPasswordHasher),files,faults,units)
  }
  /** A ready artifact of the one file `a.txt` with `content`, uploaded chunk by chunk, as its creation answered it. */
  private def uploaded(f: BackendFixture,content: Array[Byte],visibility: Visibility): IO[Initialized] = for
    a <- f.artifacts.init(f.identity,InitUpload("served",ArtifactKind.File,visibility,Vector(ManifestEntry("a.txt",false,content.length,SecretCodec.sha256(content))),None,Vector.empty,None,None))
    step = f.config.limits.chunkBytes
    _ <- content.grouped(step).toVector.zipWithIndex.traverse_ { (chunk,index) =>
      f.artifacts.putChunk(f.identity,a.artifact.id,"a.txt",index.toLong*step,chunk,SecretCodec.sha256(chunk))
    }
    _ <- f.artifacts.finish(f.identity,a.artifact.id)
  yield a
  /** A ready public artifact of the one file `a.txt` with `content`. */
  private def served(f: BackendFixture,content: Array[Byte]): IO[String] = uploaded(f,content,Visibility.Public).map(_.artifact.id)
  /** Every route that answers the bytes of an artifact's file, each as its request for the file `name` of `id` and
    * the status of its answer: the management route without and with a credential, and under the artifact's own
    * origin the file's path, the raw path, the download and the viewer's path, which answers bytes to a request
    * with a range (it carries one for the whole file here) and the viewer's page to any other. */
  private def fileRequests(f: BackendFixture,id: String,name: String = "a.txt"): Vector[(String,Request[IO],Int)] = Vector(
    ("the management download",request(Method.GET,s"/api/current/artifacts/$id/files/$name/content"),200),
    ("the management download with a credential",request(Method.GET,s"/api/current/artifacts/$id/files/$name/content",Some(f.token)),200),
    ("the file's path",request(Method.GET,s"/view/$id/$name"),200),
    ("the raw path",request(Method.GET,s"/view/$id/__manure/raw/$name"),200),
    ("the content download",request(Method.GET,s"/view/$id/__manure/files/$name/content"),200),
    ("the viewer's path with a range",request(Method.GET,s"/view/$id/__manure/view/$name").putHeaders(Header.Raw(CIString("Range"),"bytes=0-")),206))
  private val FileRouteCount = 6
  private def ranged(r: Request[IO],range: String): Request[IO] = r.putHeaders(Header.Raw(CIString("Range"),range))
  private def headerOf(response: org.http4s.Response[IO],name: String): Option[String] = response.headers.headers.find(_.name == CIString(name)).map(_.value)
  /** The failure's code of an answer that is the routes' envelope. */
  private def failureCode(body: Array[Byte]): Option[wire.ErrorCode] =
    Ueba.decode(wire.ServerEnvelope.codecUeba,body).toOption.collect { case wire.ServerEnvelope(_,wire.Result.Error(failure)) => failure.code }
  /** How long [[eventually]] asks: the bound of a defect, never of a step that passes. */
  private val Within = 20.seconds
  /** Until `condition` holds, asked every few milliseconds: for what another fiber is about to do. */
  private def eventually(condition: IO[Boolean]): IO[Unit] =
    def asked: IO[Unit] = condition.flatMap(held => if held then IO.unit else IO.sleep(5.millis) *> asked)
    asked.timeout(Within)
  /** The request's time of the cases whose subject that time is. It is real time: the service counts it on the
    * clock, from three places (the request, the open of an answer's file, the first pull of a body), and no case
    * can complete it by an effect. What such a case does not time is the store: the units of work of its requests
    * end inside the same time, since a request whose units outlast it is answered `503` before it opens anything.
    * So this time is seconds longer than those units take, on a loaded host too, and each case counts from the
    * event its sentence names (the open, the first block read, the request) and asserts what the time does there:
    * not before it, and closed in the end. */
  private val RequestTime = 5.seconds
  /** How long before the request's time has passed a case looks at a file that must still be open then: "not before
    * the time" is that look, which finds the file open and has ended before the time. When a poll noticed the close
    * says nothing of it. */
  private val Before = 1.second

  test("every route that answers a file's bytes opens the file before it answers, in the last unit of work of its request: the answer holds one open file and no side of the gate, and the file is closed when the body was read; a range of it likewise; and a file that was opened is sent whole when its artifact is deleted before the body is read") { leg.resource.use { f => fileRoutes(f).flatMap { routes =>
    val content = Exact.utf8("0123456789")
    (0 until FileRouteCount).toVector.traverse_ { index => for
      id <- served(f,content)
      (name,asked,status) = fileRequests(f,id)(index)
      // The whole file. When the answer exists the file is open and every unit of the request has ended.
      _ <- routes.units.reset()
      before <- IO(routes.files.opened)
      response <- routes.http.app.run(asked)
      answered <- (routes.units.count,IO((routes.files.opened-before,routes.files.stillOpen))).tupled
      body <- response.body.compile.to(Array)
      read <- (routes.units.count,IO(routes.files.stillOpen)).tupled
      // A range of it.
      part <- routes.http.app.run(ranged(asked,"bytes=2-4"))
      partBody <- part.body.compile.to(Array)
      // Deleted after the open: the trees are gone, and the answer's body is the whole file all the same. The
      // deletion is asked of the same service, so it takes the mutating side of the gate the file was opened
      // under: an answer that held a side of that gate while its body is unread would keep it waiting for ever.
      held <- routes.http.app.run(asked)
      deleted <- routes.http.app.run(command(wire.Command.DeleteArtifact(id),Some(f.token)))
      gone <- IO.blocking(!Files.exists(f.rootPath.resolve("live").resolve(id)))
      late <- held.body.compile.to(Array)
      closed <- IO(routes.files.stillOpen)
      after <- routes.http.app.run(asked)
      _ <- IO {
        assertEquals((response.status.code,headerOf(response,"Content-Length"),Exact.string(body)),(status,Option("10"),"0123456789"),name)
        assertEquals(answered._2,(1,1),s"$name: the files opened for the answer, and those open when it was made")
        assertEquals(read,(answered._1,0),s"$name: the units of the request after its body was read, and the files still open")
        assertEquals((part.status.code,headerOf(part,"Content-Range"),Exact.string(partBody)),(206,Option("bytes 2-4/10"),"234"),name)
        assertEquals((deleted.status.code,gone,held.status.code,Exact.string(late),closed),(200,true,status,"0123456789",0),s"$name: deleted after the open")
        assertEquals(after.status.code,404,s"$name: asked again after the deletion")
      }
    yield () }
  }}.unsafeRunSync() }

  test("a file route opens nothing for a request it refuses before the open: a range it cannot serve is 416, a path the manifest lacks is 404, and a HEAD is answered by no file route (404)") { leg.resource.use { f => fileRoutes(f).flatMap { routes =>
    val content = Exact.utf8("0123456789")
    for
      id <- served(f,content)
      _ <- fileRequests(f,id).zip(fileRequests(f,id,"absent.txt")).traverse_ { case ((name,asked,_),(_,absent,_)) => for
        unsatisfiable <- routes.http.app.run(ranged(asked,"bytes=99-"))
        malformed <- routes.http.app.run(ranged(asked,"bytes=a-b"))
        lacking <- routes.http.app.run(absent)
        head <- routes.http.app.run(asked.withMethod(Method.HEAD))
        _ <- IO {
          assertEquals(Vector(unsatisfiable,malformed).map(r => (r.status.code,headerOf(r,"Content-Range"))),Vector.fill(2)((416,Option("bytes */10"))),name)
          assertEquals((lacking.status.code,head.status.code),(404,404),name)
          assertEquals((routes.files.opened,routes.files.stillOpen),(0,0),s"$name: files opened, and still open")
        }
      yield () }
    yield ()
  }}.unsafeRunSync() }

  /** The status, the failure's code, the Retry-After and whether the answer has a file's head. */
  private def seenFileAnswer(routes: FileRoutes,asked: Request[IO]): IO[(Int,Option[wire.ErrorCode],Option[String],Boolean)] =
    routes.http.app.run(asked).flatMap { response =>
      response.body.compile.to(Array).map { body =>
        (response.status.code,failureCode(body),headerOf(response,"Retry-After"),
          headerOf(response,"Accept-Ranges").nonEmpty || headerOf(response,"Content-Range").nonEmpty || headerOf(response,"Content-Disposition").nonEmpty)
      }
    }
  private def unavailableFileAnswer = (503,Option[wire.ErrorCode](wire.ErrorCode.Unavailable),Option("5"),false)

  private final class FileOpenProbe(f: BackendFixture,index: Int):
    val name: String = fileRequests(f,"0"*32)(index)._1
    /** The baseline request (a whole-file range for the viewer) and a partial range, for a new artifact. */
    def fresh: IO[(String,Vector[Request[IO]])] = served(f,Exact.utf8("0123456789")).map { id =>
      val (_,asked,_) = fileRequests(f,id)(index)
      (id,Vector(asked,ranged(asked,"bytes=2-4")))
    }

  /** Each case measures where the open runs for every route, in its own fixture. */
  private def fileOpenCase(body: (BackendFixture,FileRoutes,FileOpenProbe,Int,Vector[Request[IO]]) => IO[Unit]): Unit =
    leg.resource.use { f => fileRoutes(f).flatMap { routes =>
      (0 until FileRouteCount).toVector.traverse_ { index =>
        val probe = new FileOpenProbe(f,index)
        for
          (_,requests) <- probe.fresh
          _ <- routes.units.reset()
          _ <- routes.http.app.run(requests.head).flatMap(_.body.compile.drain)
          units <- routes.units.count
          _ <- IO(assert(units >= 2,s"${probe.name}: $units units"))
          _ <- body(f,routes,probe,units,requests)
        yield ()
      }
    }}.unsafeRunSync()

  Vector("baseline request","partial range").zipWithIndex.foreach { (variant,which) =>
    test(s"deletion between file route units returns 404 not-found without file headers ($variant)") { fileOpenCase { (f,routes,probe,units,_) =>
      val absent = (404,Option[wire.ErrorCode](wire.ErrorCode.NotFound),Option.empty[String],false)
      for
        // Delete when the unit before the open has ended: the open's unit refuses, and that is the answer.
        (victim,asking) <- probe.fresh
        opened <- IO(routes.files.opened)
        _ <- routes.units.reset(n => if n == units-1 then f.artifacts.delete(f.identity,victim) else IO.unit)
        answer <- seenFileAnswer(routes,asking(which))
        _ <- routes.units.reset()
        now <- IO((routes.files.opened-opened,routes.files.stillOpen))
        _ <- IO(assertEquals((answer,now),(absent,(0,0)),s"${probe.name}: deleted between the units"))
      yield ()
    }}
  }

  StoreFaults.classes.foreach { cause =>
    test(s"refused file open (${cause.getMessage}) returns 503 unavailable with Retry-After 5, with a range and without") { fileOpenCase { (_,routes,probe,units,requests) =>
      requests.traverse_ { asked => for
        opened <- IO(routes.files.opened)
        _ <- routes.faults.fail("metadata",cause,FaultPoint.Refused,units-1)
        answer <- seenFileAnswer(routes,asked)
        now <- IO((routes.files.opened-opened,routes.files.stillOpen))
        _ <- IO(assertEquals((answer,now),(unavailableFileAnswer,(0,0)),s"${probe.name}, ${cause.getMessage}"))
      yield () }
    }}
  }

  test("a lost file-open answer returns 503 and closes the file, with a range and without") { fileOpenCase { (_,routes,probe,units,requests) => for
    // The unit ran and opened the file before the store's answer was lost.
    _ <- requests.traverse_ { asked => for
      opened <- IO(routes.files.opened)
      _ <- routes.faults.fail("metadata",StoreFaults.unknown,FaultPoint.AfterCommit,units-1)
      answer <- seenFileAnswer(routes,asked)
      now <- IO((routes.files.opened-opened,routes.files.stillOpen))
      _ <- IO(assertEquals((answer,now),(unavailableFileAnswer,(1,0)),s"${probe.name}, behind a lost answer"))
    yield () }
    // The same request is answered once the store answers.
    again <- routes.http.app.run(requests.head)
    whole <- again.body.compile.to(Array)
    _ <- IO(assertEquals((Exact.string(whole),routes.files.stillOpen),("0123456789",0),probe.name))
  yield () }}

  test("a reader that goes away during the body: one that takes the first bytes and stops, and one that is ended while it waits for more, each leave the file closed when their reading has ended") { leg.resource.use { f => fileRoutes(f).flatMap { routes =>
    // Three blocks of the route's reading: the body is not read in one step.
    val content = Array.tabulate[Byte](3*65536)(index => (index % 251).toByte)
    for
      id <- served(f,content)
      asked = request(Method.GET,s"/api/current/artifacts/$id/files/a.txt/content")
      stopping <- routes.http.app.run(asked)
      taken <- stopping.body.take(10).compile.to(Array)
      stopped <- IO((routes.files.opened,routes.files.stillOpen))
      waiting <- routes.http.app.run(asked)
      first <- Deferred[IO,Unit]
      reader <- waiting.body.chunks.evalMap(_ => first.complete(()) *> IO.never[Unit]).compile.drain.start
      _ <- first.get
      during <- IO(routes.files.stillOpen)
      _ <- reader.cancel
      ended <- IO((routes.files.opened,routes.files.stillOpen))
      _ <- IO {
        assertEquals((taken.toVector,stopped),(content.take(10).toVector,(1,0)))
        assertEquals((during,ended),(1,(2,0)))
      }
    yield ()
  }}.unsafeRunSync() }

  test("an answer nobody reads keeps its file for the request's time, counted from the open, and no longer: the file is closed then and not before, and a body that is begun afterwards fails unavailable") { leg.resource.use { f =>
    val time = RequestTime
    fileRoutes(f,_.copy(requestTimeout=time)).flatMap { routes => for
      id <- served(f,Exact.utf8("0123456789"))
      // What is timed begins at the open, which the payloads tell the case; the request's units before it are not in it.
      _ <- IO { routes.files.afterOpen = () => routes.files.openedAt = System.nanoTime().nanos }
      dropped <- routes.http.app.run(request(Method.GET,s"/api/current/artifacts/$id/files/a.txt/content"))
      opened <- IO(routes.files.opened)
      // Not before the time: a second before it has passed since the open, the file is looked at and is open.
      now <- IO.monotonic
      _ <- IO.sleep(routes.files.openedAt + time - Before - now)
      still <- IO(routes.files.stillOpen)
      looked <- IO.monotonic
      _ <- eventually(IO(routes.files.stillOpen == 0))
      late <- dropped.body.compile.drain.attempt
      _ <- IO {
        assertEquals((dropped.status.code,opened),(200,1))
        assert(looked-routes.files.openedAt < time,s"the case looked at the file ${(looked-routes.files.openedAt).toMillis} ms after its open, when the request's time of ${time.toMillis} ms had passed: it has not shown the file open before that time")
        assertEquals(still,1,s"the file was closed before the request's time of ${time.toMillis} ms had passed since its open")
        assertEquals(late.left.toOption,Option[Throwable](DomainError("unavailable")))
      }
    yield () }
  }.unsafeRunSync() }

  test("a body that is read more slowly than the request's time is cut at that time, and its file is closed when the reader comes back; a reader that does not wait has the whole file") { leg.resource.use { f =>
    val time = RequestTime
    val content = Array.tabulate[Byte](3*65536)(index => (index % 251).toByte)
    fileRoutes(f,_.copy(requestTimeout=time)).flatMap { routes => for
      id <- served(f,content)
      asked = request(Method.GET,s"/api/current/artifacts/$id/files/a.txt/content")
      prompt <- routes.http.app.run(asked).flatMap(_.body.compile.to(Array))
      slow <- routes.http.app.run(asked)
      received <- cats.effect.Ref.of[IO,Int](0)
      // What is timed begins at the body's first block, when the request's units have ended: the reader takes a
      // block and then stays away for longer than the request's time.
      _ <- slow.body.chunks.evalMap(chunk => received.update(_ + chunk.size) *> IO.sleep(time + 1.second)).compile.drain
      bytes <- received.get
      _ <- IO {
        assertEquals(prompt.length,content.length)
        assert(bytes < content.length,s"the slow reader received $bytes of ${content.length} bytes")
        assertEquals((routes.files.opened,routes.files.stillOpen),(2,0))
      }
    yield () }
  }.unsafeRunSync() }

  test("the request's time that runs out while the file is being opened is answered 503, and the file that the unit opened all the same is closed") { leg.resource.use { f =>
    val time = RequestTime
    fileRoutes(f,_.copy(requestTimeout=time)).flatMap { routes =>
      val release = new java.util.concurrent.CountDownLatch(1)
      (for
        id <- served(f,Exact.utf8("0123456789"))
        // The unit that opens the file stays inside the open until the case lets it go.
        _ <- IO { routes.files.afterOpen = () => release.await() }
        asking <- routes.http.app.run(request(Method.GET,s"/api/current/artifacts/$id/files/a.txt/content")).flatMap { response =>
          response.body.compile.to(Array).map(body => (response.status.code,failureCode(body),headerOf(response,"Retry-After")))
        }.start
        // What is timed is the request, from its beginning. Its first unit has seconds of that time to end in; the
        // open, once the case has seen it begun, is held until the time has run out with a second to spare (the
        // request began before its open did).
        _ <- eventually(IO(routes.files.opened == 1))
        held <- IO(routes.files.stillOpen)
        _ <- IO.sleep(time + 1.second) *> IO(release.countDown())
        answer <- asking.joinWithNever
        _ <- eventually(IO(routes.files.stillOpen == 0))
        _ <- IO {
          assertEquals(held,1)
          assertEquals(answer,(503,Option[wire.ErrorCode](wire.ErrorCode.Unavailable),Option("5")))
        }
      yield ()).guarantee(IO { routes.files.afterOpen = () => (); release.countDown() })
    }
  }.unsafeRunSync() }

  test("the end of the service's answers closes the file of an answer that was made and never read, and has closed it when it returns: the payload root then closes at once; a file route asked afterwards answers 503") { leg.resource.use { f => fileRoutes(f).flatMap { routes => for
    id <- served(f,Exact.utf8("0123456789"))
    asked = request(Method.GET,s"/api/current/artifacts/$id/files/a.txt/content")
    dropped <- routes.http.app.run(asked)
    held <- IO((routes.files.opened,routes.files.stillOpen))
    _ <- routes.http.end
    ended <- IO(routes.files.stillOpen)
    late <- dropped.body.compile.drain.attempt
    after <- routes.http.app.run(asked)
    _ <- IO {
      // The request's time is the configuration's 30 s here: nothing but the end closed this file.
      assertEquals((f.config.requestTimeout,dropped.status.code,held,ended),(30.seconds,200,(1,1),0))
      assertEquals(late.left.toOption,Option[Throwable](DomainError("unavailable")))
      assertEquals((after.status.code,headerOf(after,"Retry-After"),routes.files.opened),(503,Option("5"),1))
    }
  yield () }}.unsafeRunSync() }

  test("through a server's socket: a GET that is read to its end, a GET whose client has gone before the server sends the answer, a GET whose client goes during the body and a HEAD, which no file route answers; every file the server opened is closed when its client is done, long before the request's time") { leg.resource.use { f => fileRoutes(f).flatMap { routes =>
    // Larger than a socket takes at once: a server that sends it to a client that reads nothing cannot finish.
    val content = Array.tabulate[Byte](6*1024*1024)(index => (index % 251).toByte)
    val Held = CIString("X-Case-Hold")
    Deferred[IO,Unit].flatMap { gone =>
      // The service's app; the answer to a request that asks for it is held back until the case says the client went.
      val app = org.http4s.HttpApp[IO](req => routes.http.app.run(req).flatTap(_ => if req.headers.get(Held).nonEmpty then gone.get else IO.unit))
      EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withShutdownTimeout(1.second).withHttpApp(app).build.use { server =>
        def connect: IO[java.net.Socket] = IO.blocking(new java.net.Socket("127.0.0.1",server.address.getPort))
        def send(socket: java.net.Socket,method: String,path: String,extra: String = ""): IO[Unit] = IO.blocking {
          socket.getOutputStream.write(Exact.utf8(s"$method $path HTTP/1.1\r\nHost: 127.0.0.1:47329\r\n$extra\r\n")); socket.getOutputStream.flush()
        }
        /** The status line and the number of body bytes of a response that is read until the server closes. */
        def readAll(socket: java.net.Socket): IO[(String,Int)] = IO.blocking {
          val bytes = socket.getInputStream.readAllBytes()
          val head = new String(bytes,java.nio.charset.StandardCharsets.ISO_8859_1)
          val end = head.indexOf("\r\n\r\n")
          (head.takeWhile(_ != '\r'),bytes.length-(end+4))
        }
        for
          id <- served(f,content)
          path = s"/api/current/artifacts/$id/files/a.txt/content"
          // Read to its end.
          whole <- connect.bracket(socket => send(socket,"GET",path,"Connection: close\r\n") *> readAll(socket))(socket => IO.blocking(socket.close()))
          _ <- eventually(IO(routes.files.stillOpen == 0))
          first <- IO(routes.files.opened)
          // The client goes when the file is open and before the server has the answer to send.
          early <- connect
          _ <- send(early,"GET",path,"X-Case-Hold: 1\r\n")
          _ <- eventually(IO(routes.files.opened == 2))
          heldOpen <- IO(routes.files.stillOpen)
          _ <- IO.blocking(early.close()) *> gone.complete(())
          _ <- eventually(IO(routes.files.stillOpen == 0))
          // The client goes during the body: it reads the head and a little, and closes.
          during <- connect
          _ <- send(during,"GET",path)
          some <- IO.blocking(during.getInputStream.readNBytes(1024).length)
          _ <- eventually(IO(routes.files.opened == 3))
          _ <- IO.blocking(during.close())
          _ <- eventually(IO(routes.files.stillOpen == 0))
          // A HEAD of the same path: no file route answers it, and nothing is opened.
          head <- connect.bracket(socket => send(socket,"HEAD",path,"Connection: close\r\n") *> readAll(socket))(socket => IO.blocking(socket.close()))
          _ <- IO {
            assertEquals(whole,("HTTP/1.1 200 OK",content.length))
            assertEquals((first,heldOpen,some),(1,1,1024))
            assertEquals(head._1,"HTTP/1.1 404 Not Found")
            assertEquals((routes.files.opened,routes.files.stillOpen),(3,0))
            assertEquals(f.config.requestTimeout,30.seconds,"the time after which an answer nobody reads would be closed anyway")
          }
        yield ()
      }
    }
  }}.unsafeRunSync() }

  test("through a server's socket, an answer that the server begins to send after the request's time: the file was closed by then, the body fails at its first pull, the client is sent nothing and the connection ends") { leg.resource.use { f =>
    val time = RequestTime
    fileRoutes(f,_.copy(requestTimeout=time)).flatMap { routes =>
      // The service's app; the server is given the answer of a file when the answer's owner has given the file up.
      // Before that, a second before the request's time has passed since the open, the app looks at the file, which
      // is open, while the server has not been given the answer; and it notes when it hands the answer on.
      val seen = new java.util.concurrent.atomic.AtomicReference(Option.empty[(Int,FiniteDuration,FiniteDuration)])
      val app = org.http4s.HttpApp[IO](req => routes.http.app.run(req).flatTap(_ => for
        now <- IO.monotonic
        _ <- IO.sleep(routes.files.openedAt + time - Before - now)
        still <- IO(routes.files.stillOpen)
        looked <- IO.monotonic
        _ <- eventually(IO(routes.files.stillOpen == 0))
        handed <- IO.monotonic
        _ <- IO(seen.set(Some((still,looked-routes.files.openedAt,handed-routes.files.openedAt))))
      yield ()))
      EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withShutdownTimeout(1.second).withHttpApp(app).build.use { server => for
        id <- served(f,Exact.utf8("0123456789"))
        // What is timed begins at the open, which the payloads tell the case; the request's units before it are not in it.
        _ <- IO { routes.files.afterOpen = () => routes.files.openedAt = System.nanoTime().nanos }
        // Everything the server sends until it ends the connection; a server that kept it open would end the case.
        received <- IO.blocking(new java.net.Socket("127.0.0.1",server.address.getPort)).bracket { socket => IO.blocking {
          socket.setSoTimeout(20000)
          socket.getOutputStream.write(Exact.utf8(s"GET /api/current/artifacts/$id/files/a.txt/content HTTP/1.1\r\nHost: 127.0.0.1:47329\r\n\r\n")); socket.getOutputStream.flush()
          socket.getInputStream.readAllBytes().length
        }}(socket => IO.blocking(socket.close()))
        _ <- IO {
          val (still,looked,handed) = seen.get.getOrElse(fail("the app did not hand an answer to the server"))
          assertEquals((received,routes.files.opened,routes.files.stillOpen),(0,1,0))
          assert(looked < time,s"the app looked at the file ${looked.toMillis} ms after its open, when the request's time of ${time.toMillis} ms had passed: it has not shown the file open before that time")
          assertEquals(still,1,s"the file was closed before the request's time of ${time.toMillis} ms had passed since its open")
          assert(handed >= time,s"the server was given the answer ${handed.toMillis} ms after the file was opened, before the request's time of ${time.toMillis} ms had passed")
        }
      yield () }
    }
  }.unsafeRunSync() }

  // ---- A refusal of the open is the route's failure answer (slice M-R1-2, owner decision Q379). ----

  /** `asked` as a browser asks for a document it navigates to. */
  private def navigated(asked: Request[IO]): Request[IO] =
    asked.putHeaders(Header.Raw(CIString("Sec-Fetch-Mode"),"navigate"),Header.Raw(CIString("Sec-Fetch-Dest"),"document"))
  private def cookiesSet(response: org.http4s.Response[IO]): Vector[String] =
    response.headers.headers.filter(_.name == CIString("Set-Cookie")).map(_.value).toVector

  test("an artifact that is made internal between a document navigation's authorisation and the open of its file is answered the open's refusal, 401 grant-required, in the route's two units of work: the session is not exchanged for a grant, no grant is stored and nothing leads on; the same navigation of an artifact that is internal from its first unit on is led on to its grant as before") { leg.resource.use { f => fileRoutes(f).flatMap { routes => for
    id <- served(f,Exact.utf8("0123456789"))
    session <- browserCookie(routes.http)
    navigation = navigated(request(Method.GET,s"/view/$id/a.txt").putHeaders(Header.Raw(CIString("Cookie"),session)))
    // Beside it, the same navigation with no change in between: while the artifact is public, the navigation of a
    // signed-in human is the file, in the route's two units.
    _ <- routes.units.reset()
    whole <- routes.http.app.run(navigation)
    body <- whole.body.compile.to(Array)
    units <- routes.units.count
    // Made internal when the navigation's authorisation has ended: the unit that opens the file refuses. While the
    // open was in the body, that refusal ended a body; as an answer it must not begin the exchange, which asks for
    // the session and writes a grant.
    _ <- routes.units.reset(n => if n == 1 then f.artifacts.patch(f.identity,id,ArtifactPatch(None,Some(Visibility.Internal),TtlPatch.Unchanged)).void else IO.unit)
    refused <- routes.http.app.run(navigation)
    refusedBody <- refused.body.compile.to(Array)
    after <- routes.units.count
    stored <- routes.units.grantsStored
    // And the navigation again: the artifact is internal now, the refusal is the first unit's, and the exchange is
    // its answer as it was. It also shows that a grant the adapter makes is found in the store by this case.
    _ <- routes.units.reset()
    led <- routes.http.app.run(navigation)
    _ <- led.body.compile.drain
    exchanged <- routes.units.grantsStored
    _ <- IO {
      assertEquals((whole.status.code,Exact.string(body),units),(200,"0123456789",2))
      assertEquals((refused.status.code,failureCode(refusedBody),headerOf(refused,"Location"),after),(401,Option[wire.ErrorCode](wire.ErrorCode.GrantRequired),Option.empty[String],2))
      assertEquals(cookiesSet(refused),Vector.empty[String],"the refused navigation set a cookie")
      assertEquals(stored,0,"grants in the store after the refused navigation")
      assertEquals((led.status.code,headerOf(led,"Location")),(303,Option(s"/view/$id/a.txt")))
      assert(cookiesSet(led).exists(_.startsWith(s"mgrant-dev-$id=")),cookiesSet(led).map(_.takeWhile(_ != '=')).toString)
      assertEquals(exchanged,2,"the one-time grant and the content grant of the exchange, in the store")
      assertEquals((routes.files.opened,routes.files.stillOpen),(1,0))
    }
  yield () }}.unsafeRunSync() }

  test("an external password that is rotated between the authorisation of a file's request and the open of the file is answered the open's refusal, 401 password-required, in the route's two units of work, at the artifact's root, at a document navigation of the root and at the file's path: no unlock page, no 404 and no grant; the same request after the rotation is refused by its first unit and answered the unlock page as before") { leg.resource.use { f => fileRoutes(f).flatMap { routes =>
    val refusal = (401,Option[wire.ErrorCode](wire.ErrorCode.PasswordRequired),Option(Ueba.MediaType),2)
    for
      artifact <- uploaded(f,Exact.utf8("0123456789"),Visibility.External)
      id = artifact.artifact.id
      root = request(Method.GET,s"/view/$id/")
      /** The cookie of a grant that `password` unlocks. */
      unlocked = (password: String) => f.artifacts.unlock(id,password).map(grant => Header.Raw(CIString("Cookie"),s"mgrant-dev-$id=${grant._1}"))
      /** `asked` with a grant of `password`, the password rotated when the request's first unit has ended: the new
        * password, and the answer's status, failure, content type and count of units. */
      rotatedBeneath = (asked: Request[IO],password: String) => for
        cookie <- unlocked(password)
        next <- Deferred[IO,String]
        _ <- routes.units.reset(n => if n == 1 then f.artifacts.rotate(f.identity,id).flatMap(next.complete).void else IO.unit)
        response <- routes.http.app.run(asked.putHeaders(cookie))
        bytes <- response.body.compile.to(Array)
        count <- routes.units.count
        _ <- routes.units.reset()
        rotated <- next.tryGet.flatMap(IO.fromOption(_)(new IllegalStateException("the request's first unit did not end: nothing was rotated")))
      yield (rotated,(response.status.code,failureCode(bytes),headerOf(response,"Content-Type"),count))
      first <- IO.fromOption(artifact.externalPassword)(new IllegalStateException("an external artifact without a password"))
      // Beside them, the same request with no change in between: the file, in the route's two units.
      cookie <- unlocked(first)
      _ <- routes.units.reset()
      whole <- routes.http.app.run(root.putHeaders(cookie))
      body <- whole.body.compile.to(Array)
      units <- routes.units.count
      (second,atRoot) <- rotatedBeneath(root,first)
      (third,atNavigation) <- rotatedBeneath(navigated(root),second)
      (_,atPath) <- rotatedBeneath(request(Method.GET,s"/view/$id/a.txt"),third)
      stored <- routes.units.grantsStored
      // And the root again with the grant of the first password: the refusal is the first unit's, and the unlock
      // page is its answer as it was.
      _ <- routes.units.reset()
      prompted <- routes.http.app.run(root.putHeaders(cookie))
      page <- prompted.as[String]
      asked <- routes.units.count
      _ <- IO {
        assertEquals((whole.status.code,Exact.string(body),units),(200,"0123456789",2))
        assertEquals(atRoot,refusal,"the artifact's root")
        assertEquals(atNavigation,refusal,"a document navigation of the root")
        assertEquals(atPath,refusal,"the file's path")
        assertEquals(stored,0,"grants in the store that the adapter made")
        assertEquals((prompted.status.code,headerOf(prompted,"Content-Type").exists(_.startsWith("text/html")),page.contains("password"),asked),(200,true,true,1))
        assertEquals((routes.files.opened,routes.files.stillOpen),(1,0))
      }
    yield ()
  }}.unsafeRunSync() }

  test("a request that offers a password beside its grant is authorised with it once more before its file is opened: an external password that is rotated before that authorisation is refused by it, 401 password-required in two units of work with no file opened, and is not answered the unlock page") { leg.resource.use { f => fileRoutes(f).flatMap { routes => for
    artifact <- uploaded(f,Exact.utf8("0123456789"),Visibility.External)
    id = artifact.artifact.id
    password <- IO.fromOption(artifact.externalPassword)(new IllegalStateException("an external artifact without a password"))
    grant <- f.artifacts.unlock(id,password)
    asked = request(Method.GET,s"/view/$id/").putHeaders(Header.Raw(CIString("Cookie"),s"mgrant-dev-$id=${grant._1}"),Header.Raw(CIString("X-Manure-Password"),password))
    // Beside it, the same request with no change in between: the file, in three units, the grant's authorisation,
    // the password's and the open.
    _ <- routes.units.reset()
    whole <- routes.http.app.run(asked)
    body <- whole.body.compile.to(Array)
    units <- routes.units.count
    // Rotated when the first authorisation has ended: the second one refuses. The fallbacks belong to the first unit
    // and to nothing after it, so this refusal is the route's failure answer as the open's is. The owner's decision
    // Q383: "The same as the open, as built: a refusal of any unit after the first is the route's failure answer
    // (`401` with its code, no unlock page, no grant exchange, no further unit)."
    _ <- routes.units.reset(n => if n == 1 then f.artifacts.rotate(f.identity,id).void else IO.unit)
    refused <- routes.http.app.run(asked)
    refusedBody <- refused.body.compile.to(Array)
    after <- routes.units.count
    _ <- routes.units.reset()
    _ <- IO {
      assertEquals((whole.status.code,Exact.string(body),units),(200,"0123456789",3))
      assertEquals((refused.status.code,failureCode(refusedBody),headerOf(refused,"Content-Type"),after),(401,Option[wire.ErrorCode](wire.ErrorCode.PasswordRequired),Option(Ueba.MediaType),2))
      assertEquals((routes.files.opened,routes.files.stillOpen),(1,0))
    }
  yield () }}.unsafeRunSync() }

  test("an internal artifact that is made external between a document navigation's first authorisation and the route's entry into its content again is answered that later authorisation's refusal, 401 password-required, at the root and at the file's path, in the units of the navigation that nothing changed: not the unlock page and not 404; a navigation that its first authorisation refuses password-required is answered the unlock page by that refusal, in one unit of work") { leg.resource.use { f => fileRoutes(f).flatMap { routes =>
    val refusal = (401,Option[wire.ErrorCode](wire.ErrorCode.PasswordRequired),Option(Ueba.MediaType))
    /** The status, the failure's code and the content type of the answer to a document navigation of `path` by a bearer. */
    def asked(path: String): IO[(Int,Option[wire.ErrorCode],Option[String])] = routes.http.app.run(navigated(request(Method.GET,path,Some(f.token)))).flatMap { response =>
      response.body.compile.to(Array).map(body => (response.status.code,failureCode(body),headerOf(response,"Content-Type")))
    }
    for
      artifact <- uploaded(f,Exact.utf8("0123456789"),Visibility.Internal)
      id = artifact.artifact.id
      visible = (as: Visibility) => f.artifacts.patch(f.identity,id,ArtifactPatch(None,Some(as),TtlPatch.Unchanged)).void
      // Beside them, the same navigation with no change in between. A bearer is no session to exchange, so the route
      // enters its content again, whose authorisation refuses as the first did.
      _ <- routes.units.reset()
      unchanged <- asked(s"/view/$id/")
      units <- routes.units.count
      // Made external when the first authorisation has ended, refused: the content's authorisation is a later unit
      // of the request, and its refusal is the route's failure answer (owner decision Q383).
      _ <- routes.units.resetEnded(n => if n == 1 then visible(Visibility.External) else IO.unit)
      atRoot <- asked(s"/view/$id/")
      rootUnits <- routes.units.count
      _ <- visible(Visibility.Internal) *> routes.units.resetEnded(n => if n == 1 then visible(Visibility.External) else IO.unit)
      atPath <- asked(s"/view/$id/a.txt")
      pathUnits <- routes.units.count
      // The ordinary locked landing: the artifact is external from the first unit on, and the navigation has no
      // grant. Its first authorisation's refusal is the unlock page's, and the content is not asked again.
      _ <- routes.units.reset()
      landing <- routes.http.app.run(navigated(request(Method.GET,s"/view/$id/")))
      page <- landing.as[String]
      landingUnits <- routes.units.count
      _ <- routes.units.reset()
      _ <- IO {
        assertEquals(unchanged,(401,Option[wire.ErrorCode](wire.ErrorCode.GrantRequired),Option(Ueba.MediaType)))
        assertEquals((atRoot,rootUnits),(refusal,units),"the artifact's root")
        assertEquals((atPath,pathUnits),(refusal,units),"the file's path")
        assertEquals((landing.status.code,headerOf(landing,"Content-Type").exists(_.startsWith("text/html")),page.contains("password"),landingUnits),(200,true,true,1))
        assertEquals((routes.files.opened,routes.files.stillOpen),(0,0))
      }
    yield ()
  }}.unsafeRunSync() }

  // ---- Content links: an artifact's own address that opens, and addresses of the old form (CONTRACT §7.3.2). ----

  private val Api = "http://127.0.0.1:47329"
  private val LinkedPage = Exact.utf8("the page asked for")
  /** The adapter in `subdomain` mode, artifacts on `<id>.localhost`. */
  private def linked(f: BackendFixture,adjust: Config => Config = c => c): Http = app(f,c => adjust(c.copy(contentMode="subdomain",contentSuffix="localhost")))
  private def onHost(id: String,asked: Request[IO]): Request[IO] = asked.putHeaders(Header.Raw(CIString("Host"),id + ".localhost:47329"))
  private def withCookie(asked: Request[IO],cookie: String): Request[IO] = asked.putHeaders(Header.Raw(CIString("Cookie"),cookie))
  /** A ready directory artifact with `index.html` and `nested/secret.md`, each [[LinkedPage]]. */
  private def site(f: BackendFixture,visibility: Visibility): IO[Initialized] = for
    a <- f.artifacts.init(f.identity,InitUpload("linked",ArtifactKind.Directory,visibility,Vector("index.html","nested/secret.md").map(path =>
      ManifestEntry(path,false,LinkedPage.length,SecretCodec.sha256(LinkedPage))),None,Vector.empty,None,None))
    _ <- Vector("index.html","nested/secret.md").traverse_(path => f.artifacts.putChunk(f.identity,a.artifact.id,path,0,LinkedPage,SecretCodec.sha256(LinkedPage)))
    _ <- f.artifacts.finish(f.identity,a.artifact.id)
  yield a
  private def queryValue(value: String): String = java.net.URLEncoder.encode(value,"UTF-8")
  private def openAddress(id: String,continuation: String): String = s"$Api/?open=$id&next=${queryValue(continuation)}"
  /** The form that redeems a one-time grant, as the dashboard posts it. */
  private def redemption(path: String,fields: (String,String)*): Request[IO] =
    request(Method.POST,path,None,None).withEntity(fields.map((key,value) => key + "=" + queryValue(value)).mkString("&"))
      .putHeaders(Header.Raw(CIString("Content-Type"),"application/x-www-form-urlencoded"))
  private def from(asked: Request[IO],origin: String): Request[IO] = asked.putHeaders(Header.Raw(CIString("Origin"),origin))
  /** Status, code of the envelope's failure, `Location`, and the cookies set. */
  private def refusalOf(response: org.http4s.Response[IO]): IO[(Int,Option[wire.ErrorCode],Option[String],Vector[String])] =
    response.body.compile.to(Array).map(body => (response.status.code,failureCode(body),headerOf(response,"Location"),cookiesSet(response)))
  /** What keeps an answer out of another origin's documents, frames and forms: the resource policy, and the content
    * policy's `frame-ancestors` and `form-action`. */
  private def shield(response: org.http4s.Response[IO]): (Option[String],Option[String],Option[String]) =
    val directives = headerOf(response,"Content-Security-Policy").toVector.flatMap(_.split(";").map(_.trim))
    (headerOf(response,"Cross-Origin-Resource-Policy"),directives.find(_.startsWith("frame-ancestors ")),directives.find(_.startsWith("form-action ")))
  /** A cookie that is set, without its value. */
  private def unvalued(cookie: String): String = cookie.takeWhile(_ != '=') + cookie.dropWhile(_ != ';')
  private val NoGrant = (401,Option[wire.ErrorCode](wire.ErrorCode.GrantRequired),Option.empty[String],Vector.empty[String])
  private def refused(status: Int,code: wire.ErrorCode) = (status,Option(code),Option.empty[String],Vector.empty[String])

  test("a document navigation to an internal artifact's own host without a grant that holds is led to the dashboard's open address, whatever management credential comes with it; a grant that holds is served") { leg.resource.use { f =>
    val sub = linked(f)
    for
      a <- site(f,Visibility.Internal)
      id = a.artifact.id
      other <- site(f,Visibility.Internal)
      led = (asked: Request[IO]) => sub.app.run(asked).flatMap(r => r.body.compile.to(Array).map(body => (r.status.code,headerOf(r,"Location"),cookiesSet(r),body.length)))
      // H1: the whole address, for the root, a directory, a file and a viewer path.
      _ <- Vector("/","/nested/","/nested/secret.md","/__manure/view/nested/secret.md").traverse_ { path =>
        led(onHost(id,navigated(request(Method.GET,path)))).map(answer => assertEquals(answer,(303,Option(openAddress(id,path)),Vector.empty[String],0),path))
      }
      // H30: the redirect has the headers of every answer.
      plain <- sub.app.run(onHost(id,navigated(request(Method.GET,"/nested/secret.md"))))
      _ <- IO(assertEquals((headerOf(plain,"Cache-Control"),headerOf(plain,"Referrer-Policy"),headerOf(plain,"Cross-Origin-Opener-Policy")),
        (Option("no-store"),Option("no-referrer"),Option("same-origin"))))
      // H2: a session, a token and a token that is not valid change nothing, and nothing is made by the answer.
      session <- browserCookie(sub)
      _ <- Vector(
        withCookie(navigated(request(Method.GET,"/nested/secret.md")),session),
        navigated(request(Method.GET,"/nested/secret.md",Some(f.token))),
        navigated(request(Method.GET,"/nested/secret.md",Some("not-a-token"))),
        withCookie(navigated(request(Method.GET,"/nested/secret.md",Some(f.token))),session),
        withCookie(navigated(request(Method.GET,"/nested/secret.md")),session)
      ).traverse_(asked => led(onHost(id,asked)).map(answer => assertEquals(answer,(303,Option(openAddress(id,"/nested/secret.md")),Vector.empty[String],0))))
      // H3: the authorisation decides, not the cookie's presence.
      held <- f.artifacts.createGrant(f.identity,id).flatMap(f.artifacts.redeem(id,_)).map(_._1)
      foreign <- f.artifacts.createGrant(f.identity,other.artifact.id).flatMap(f.artifacts.redeem(other.artifact.id,_)).map(_._1)
      served <- sub.app.run(onHost(id,withCookie(navigated(request(Method.GET,"/nested/secret.md")),"mgrant-dev=" + held)))
      bytes <- served.body.compile.to(Array)
      _ <- IO(assertEquals((served.status.code,headerOf(served,"Location"),bytes.toVector),(200,Option.empty[String],LinkedPage.toVector)))
      // H30: and it is shielded as the page is.
      _ <- IO(assertEquals(shield(plain),shield(served)))
      _ <- f.artifacts.patch(f.identity,id,ArtifactPatch(None,Some(Visibility.Public),TtlPatch.Unchanged))
      _ <- f.artifacts.patch(f.identity,id,ArtifactPatch(None,Some(Visibility.Internal),TtlPatch.Unchanged))
      _ <- Vector(held,foreign,"zz").traverse_ { cookie =>
        led(onHost(id,withCookie(navigated(request(Method.GET,"/nested/secret.md")),"mgrant-dev=" + cookie)))
          .map(answer => assertEquals(answer,(303,Option(openAddress(id,"/nested/secret.md")),Vector.empty[String],0)))
      }
    yield ()
  }.unsafeRunSync() }

  test("only a document navigation to a page of a ready internal artifact is led to the dashboard: every other request, artifact, path and server is answered as it was") { leg.resource.use { f =>
    val sub = linked(f)
    def fetched(mode: Option[String],destination: Option[String]): Request[IO] =
      val asked = request(Method.GET,"/nested/secret.md")
      (mode.map("Sec-Fetch-Mode" -> _) ++ destination.map("Sec-Fetch-Dest" -> _)).foldLeft(asked)((r,h) => r.putHeaders(Header.Raw(CIString(h._1),h._2)))
    for
      a <- site(f,Visibility.Internal)
      id = a.artifact.id
      answer = (host: String,asked: Request[IO]) => sub.app.run(onHost(host,asked)).flatMap(refusalOf)
      // H4: subresources, frames, requests without the headers, other methods.
      _ <- Vector(fetched(None,None),fetched(Some("navigate"),None),fetched(None,Some("document")),fetched(Some("navigate"),Some("iframe")),
        fetched(Some("no-cors"),Some("image")),fetched(Some("cors"),Some("empty")),fetched(Some("cors"),Some("document"))).zipWithIndex.traverse_ { (asked,index) =>
        answer(id,asked).map(assertEquals(_,NoGrant,s"request $index"))
      }
      _ <- Vector(Method.POST,Method.HEAD).traverse_ { method =>
        answer(id,navigated(request(method,"/nested/secret.md"))).map(got => assertEquals((got._1,got._3,got._4),(404,Option.empty[String],Vector.empty[String]),method.name))
      }
      // H5: the reserved routes are no pages.
      _ <- Vector("/__manure/raw/nested/secret.md","/__manure/files/nested/secret.md/content","/__manure/viewer/viewer.js","/__manure/editable.js").traverse_ { path =>
        answer(id,navigated(request(Method.GET,path))).map(assertEquals(_,NoGrant,path))
      }
      _ <- answer(id,navigated(request(Method.GET,"/api/x"))).map(assertEquals(_,refused(404,wire.ErrorCode.NotFound)))
      // H7: a path that is none is refused before any address is made, for a known and an unknown id.
      _ <- Vector(id,"0"*32).traverse_ { host =>
        Vector("/%2Fattacker.test","/a//x","/a/../b","/a%00b","/a%0D%0Ab","/__manure/view/%2Fattacker.test").traverse_ { path =>
          answer(host,navigated(request(Method.GET,path))).map(assertEquals(_,refused(400,wire.ErrorCode.InvalidPath),s"$host $path"))
        }
      }
      // H6: other artifacts, and ids without a ready artifact.
      open <- site(f,Visibility.Public)
      locked <- site(f,Visibility.External)
      uploading <- f.artifacts.init(f.identity,InitUpload("uploading",ArtifactKind.Directory,Visibility.Internal,
        Vector(ManifestEntry("index.html",false,LinkedPage.length,SecretCodec.sha256(LinkedPage))),None,Vector.empty,None,None))
      shown <- sub.app.run(onHost(open.artifact.id,navigated(request(Method.GET,"/nested/secret.md"))))
      _ <- shown.body.compile.drain
      _ <- IO(assertEquals((shown.status.code,headerOf(shown,"Location")),(200,Option.empty[String])))
      prompt <- sub.app.run(onHost(locked.artifact.id,navigated(request(Method.GET,"/"))))
      _ <- IO(assertEquals((prompt.status.code,headerOf(prompt,"Location"),headerOf(prompt,"Content-Type").exists(_.startsWith("text/html"))),(200,Option.empty[String],true)))
      _ <- answer(locked.artifact.id,navigated(request(Method.GET,"/nested/secret.md"))).map(assertEquals(_,refused(404,wire.ErrorCode.NotFound),"a nested path of an external artifact"))
      _ <- Vector("0"*32,uploading.artifact.id).traverse_ { host =>
        answer(host,navigated(request(Method.GET,"/"))).map(assertEquals(_,refused(404,wire.ErrorCode.NotFound),host))
      }
      expiring <- f.artifacts.init(f.identity,InitUpload("expiring",ArtifactKind.Directory,Visibility.Internal,Vector.empty,Some(60L),Vector.empty,None,None))
      _ <- f.artifacts.finish(f.identity,expiring.artifact.id)
      created = f.clock.now
      _ <- IO { f.clock.now = expiring.artifact.expiresAtSeconds.get }
      _ <- answer(expiring.artifact.id,navigated(request(Method.GET,"/"))).map(assertEquals(_,refused(404,wire.ErrorCode.NotFound),"an expired artifact"))
      _ <- IO { f.clock.now = created }
      // H9: no dashboard, nowhere to lead to.
      _ <- linked(f,_.copy(dashboardDir=None)).app.run(onHost(id,navigated(request(Method.GET,"/nested/secret.md")))).flatMap(refusalOf).map(assertEquals(_,NoGrant))
    yield ()
  }.unsafeRunSync() }

  test("the open address holds the path asked for as one value whatever characters a name has, and is not made when it would pass its bound") { leg.resource.use { f =>
    val sub = linked(f)
    for
      a <- site(f,Visibility.Internal)
      id = a.artifact.id
      located = (path: String) => sub.app.run(onHost(id,navigated(request(Method.GET,path)))).map(r => (r.status.code,headerOf(r,"Location")))
      // H8: names that would end the value, or add a second one, if they were written as they are.
      _ <- Vector("/a%26open%3D" + "f"*32 + "%26next%3Dx","/a%3Db%23c%3Fd","/100%25%20done.md").traverse_ { path =>
        located(path).map { (status,location) =>
          val query = Uri.unsafeFromString(location.getOrElse(fail(s"no address for $path"))).query.multiParams
          assertEquals((status,query.keySet,query.get("open"),query.get("next")),(303,Set("open","next"),Option(Seq(id)),Option(Seq(path))),path)
        }
      }
      // H31: the path and query of the address at its bound, and one character over it. A character of three bytes is
      // fifteen characters of the query.
      wide = "%E4%B8%AD"
      atBound = "/" + wide*44 + "/" + wide*44 + "/" + wide*44 + "abcdefghij.txt"
      (status,location) <- located(atBound)
      _ <- IO(assertEquals((status,location.map(_.stripPrefix(Api).length)),(303,Option(2048))))
      over <- sub.app.run(onHost(id,navigated(request(Method.GET,atBound + "x")))).flatMap(refusalOf)
      _ <- IO(assertEquals(over,NoGrant))
    yield ()
  }.unsafeRunSync() }

  test("the form that redeems a grant takes the page to continue to: it is validated before the grant is used, the browser is sent through the continuation route, and that route leads on only with a grant that holds") { leg.resource.use { f =>
    val sub = linked(f,_.copy(viewerDir=None))
    for
      a <- site(f,Visibility.Internal)
      id = a.artifact.id
      granted = f.artifacts.createGrant(f.identity,id)
      redeemed = (asked: Request[IO]) => sub.app.run(onHost(id,asked))
      // H12, R21: the form, the continuation route, the page.
      _ <- Vector("/","/nested/","/nested/secret.md","/__manure/view/nested/secret.md").traverse_ { path => for
        value <- granted
        answer <- redeemed(from(redemption("/__manure/grant","grant" -> value,"next" -> path),Api))
        cookie <- IO {
          assertEquals((answer.status.code,headerOf(answer,"Location")),(303,Option("/__manure/continue" + path)),path)
          val set = cookiesSet(answer)
          assert(set.size == 1 && set.head.startsWith("mgrant-dev=") && set.head.contains("; Path=/; HttpOnly; SameSite=Lax"),set.map(_.dropWhile(_ != ';')).toString)
          set.head.takeWhile(_ != ';')
        }
        continued <- redeemed(withCookie(navigated(request(Method.GET,"/__manure/continue" + path)),cookie))
        _ <- IO(assertEquals((continued.status.code,headerOf(continued,"Location"),cookiesSet(continued)),(303,Option(path),Vector.empty[String]),path))
        page <- redeemed(withCookie(navigated(request(Method.GET,path)),cookie))
        _ <- IO(assertEquals((page.status.code,headerOf(page,"Location")),(200,Option.empty[String]),path))
        // H30: the two redirects are shielded as the file's page is.
        _ <- IO(if path == "/nested/secret.md" then assertEquals(shield(answer),shield(page),"the form's answer"))
        _ <- IO(if path == "/nested/secret.md" then assertEquals(shield(continued),shield(page),"the continuation route"))
        // The grant cookie is the one the form without `next` sets.
        bare <- granted.flatMap(other => redeemed(from(redemption("/__manure/grant","grant" -> other),Api)))
        _ <- IO(assertEquals(cookiesSet(answer).map(unvalued),cookiesSet(bare).map(unvalued),path))
        bytes <- page.body.compile.to(Array)
        _ <- IO(if path == "/nested/secret.md" then assertEquals(bytes.toVector,LinkedPage.toVector))
      yield () }
      // H13: a `next` that is no continuation refuses the form and leaves the grant unused. `/a%2Fb` is refused only as
      // a name that holds `/` when decoded; a name that begins with one is refused as a path as well.
      _ <- Vector("//evil.example/","https://evil.example/","/\\evil.example","/__manure/logout","/__manure/files/a/content","/api/x","/a/../b",
        "/__manure/view/../x","","a","/a\r\nb","/" + "a"*1025,"/%2F%2Fevil.example","/a%2Fb").traverse_ { next => for
        value <- granted
        refusal <- redeemed(from(redemption("/__manure/grant","grant" -> value,"next" -> next),Api)).flatMap(refusalOf)
        _ <- IO(assertEquals(refusal,refused(400,wire.ErrorCode.InvalidPath),next.take(40)))
        again <- redeemed(from(redemption("/__manure/grant","grant" -> value,"next" -> "/"),Api))
        _ <- IO(assertEquals((again.status.code,headerOf(again,"Location")),(303,Option("/__manure/continue/")),"the grant after " + next.take(40)))
      yield () }
      // H13: an encoded dot pair in a name is a name. It leaves encoded again, on this host: `%2e%2e` a browser would
      // read as a dot segment.
      value <- granted
      kept <- redeemed(from(redemption("/__manure/grant","grant" -> value,"next" -> "/%252e%252e/x"),Api))
      _ <- IO(assertEquals((kept.status.code,headerOf(kept,"Location")),(303,Option("/__manure/continue/%252e%252e/x"))))
      onward <- redeemed(withCookie(navigated(request(Method.GET,"/__manure/continue/%252e%252e/x")),cookiesSet(kept).head.takeWhile(_ != ';')))
      _ <- IO(assertEquals((onward.status.code,headerOf(onward,"Location")),(303,Option("/%252e%252e/x"))))
      // H14: the origin rule holds with `next`.
      value <- granted
      form = redemption("/__manure/grant","grant" -> value,"next" -> "/nested/secret.md")
      _ <- Vector(from(form,"http://attacker.test"),from(form,"null"),form,from(form,s"http://$id.localhost:47329")).traverse_ { asked =>
        redeemed(asked).flatMap(refusalOf).map(assertEquals(_,refused(403,wire.ErrorCode.Forbidden)))
      }
      proper <- redeemed(from(form,Api))
      _ <- IO(assertEquals((proper.status.code,headerOf(proper,"Location")),(303,Option("/__manure/continue/nested/secret.md"))))
    yield ()
  }.unsafeRunSync() }

  test("the continuation route without a grant that holds answers a page that leads nowhere by itself, and for an artifact that needs no grant or cannot give one answers as any route of it does") { leg.resource.use { f =>
    val sub = linked(f)
    for
      a <- site(f,Visibility.Internal)
      id = a.artifact.id
      session <- browserCookie(sub)
      // H16, H17: the page. Its one link is the continuation, as the address has it.
      _ <- Vector("/a%22%3C%3E%26.md","/%252e%252e/x").traverse_ { target => Vector(
        request(Method.GET,"/__manure/continue" + target),
        withCookie(request(Method.GET,"/__manure/continue" + target),"mgrant-dev=" + "A"*43),
        withCookie(navigated(request(Method.GET,"/__manure/continue" + target)),session)
      ).traverse_ { asked => sub.app.run(onHost(id,asked)).flatMap(r => r.as[String].map { html =>
        assertEquals((r.status.code,headerOf(r,"Location"),headerOf(r,"Refresh"),cookiesSet(r)),(401,Option.empty[String],Option.empty[String],Vector.empty[String]))
        assert(headerOf(r,"Content-Type").exists(_.startsWith("text/html")) && headerOf(r,"Content-Security-Policy").exists(_.startsWith("default-src 'none'")))
        val lower = html.toLowerCase(java.util.Locale.ROOT)
        assert(!lower.contains("<script") && !lower.contains("http-equiv"),html)
        assertEquals("<a\\s[^>]*>".r.findAllIn(html).toVector,Vector(s"<a href=\"$target\">"))
      }) } }
      // H18: a rest that is no continuation.
      _ <- Vector("/__manure/continue","/__manure/continue//x","/__manure/continue/a/../b","/__manure/continue/__manure/files/a/content","/__manure/continue/api/x",
        "/__manure/continue/%2F%2Fevil.example","/__manure/continue/a%2Fb").traverse_ { path =>
        sub.app.run(onHost(id,request(Method.GET,path))).flatMap(refusalOf).map(assertEquals(_,refused(400,wire.ErrorCode.InvalidPath),path))
      }
      // H28: other artifacts.
      open <- site(f,Visibility.Public)
      locked <- site(f,Visibility.External)
      gone <- site(f,Visibility.Internal)
      _ <- f.artifacts.delete(f.identity,gone.artifact.id)
      led <- sub.app.run(onHost(open.artifact.id,request(Method.GET,"/__manure/continue/nested/secret.md")))
      _ <- IO(assertEquals((led.status.code,headerOf(led,"Location")),(303,Option("/nested/secret.md"))))
      _ <- sub.app.run(onHost(locked.artifact.id,request(Method.GET,"/__manure/continue/"))).flatMap(refusalOf)
        .map(assertEquals(_,refused(401,wire.ErrorCode.PasswordRequired)))
      _ <- sub.app.run(onHost(gone.artifact.id,request(Method.GET,"/__manure/continue/"))).flatMap(refusalOf)
        .map(assertEquals(_,refused(404,wire.ErrorCode.NotFound)))
    yield ()
  }.unsafeRunSync() }

  test("in path mode the continuation carries the mount once, and a navigation is never led to the dashboard's open address") { run { (f,h) => for
    a <- site(f,Visibility.Internal)
    id = a.artifact.id
    // H10: path mode's own page, as it was.
    own <- h.app.run(navigated(request(Method.GET,s"/view/$id/nested/secret.md")))
    _ <- IO(assertEquals((own.status.code,headerOf(own,"Location")),(200,Option.empty[String])))
    // H29.
    value <- f.artifacts.createGrant(f.identity,id)
    answer <- h.app.run(from(redemption(s"/view/$id/__manure/grant","grant" -> value,"next" -> "/nested/secret.md"),Api))
    cookie <- IO {
      assertEquals((answer.status.code,headerOf(answer,"Location")),(303,Option(s"/view/$id/__manure/continue/nested/secret.md")))
      cookiesSet(answer).head.takeWhile(_ != ';')
    }
    continued <- h.app.run(withCookie(request(Method.GET,s"/view/$id/__manure/continue/nested/secret.md"),cookie))
    _ <- IO(assertEquals((continued.status.code,headerOf(continued,"Location")),(303,Option(s"/view/$id/nested/secret.md"))))
  yield () }}

  test("an artifact that is made internal between a document navigation's authorisation and the open of its file, on its own host, is answered the open's refusal in the route's two units: nothing leads to the dashboard from a later unit") { leg.resource.use { f => fileRoutes(f,_.copy(contentMode="subdomain",contentSuffix="localhost")).flatMap { routes => for
    id <- served(f,Exact.utf8("0123456789"))
    navigation = onHost(id,navigated(request(Method.GET,"/a.txt")))
    _ <- routes.units.reset(n => if n == 1 then f.artifacts.patch(f.identity,id,ArtifactPatch(None,Some(Visibility.Internal),TtlPatch.Unchanged)).void else IO.unit)
    refusal <- routes.http.app.run(navigation).flatMap(refusalOf)
    after <- routes.units.count
    // The navigation again: internal from its first unit on, it is led to the dashboard in that one unit.
    _ <- routes.units.reset()
    led <- routes.http.app.run(navigation)
    _ <- led.body.compile.drain
    units <- routes.units.count
    stored <- routes.units.grantsStored
    _ <- IO {
      assertEquals((refusal,after),(NoGrant,2))
      assertEquals((led.status.code,headerOf(led,"Location"),units),(303,Option(openAddress(id,"/a.txt")),1))
      assertEquals(stored,0,"grants in the store that the adapter made")
    }
  yield () }}.unsafeRunSync() }

  test("the dashboard's page is answered the same with an open address in its query, with a session or without: the server reads nothing of the query and no session for it") { leg.resource.use { f =>
    val sub = linked(f)
    def page(asked: Request[IO]) = sub.app.run(asked).flatMap(r => r.as[String].map(body =>
      (r.status.code,r.headers.headers.filterNot(_.name == CIString("Date")).map(h => (h.name.toString,h.value)),body)))
    for
      session <- browserCookie(sub)
      plain <- page(request(Method.GET,"/"))
      _ <- Vector(request(Method.GET,"/?open=" + "a"*32 + "&next=%2F"),withCookie(request(Method.GET,"/?open=" + "a"*32 + "&next=%2F"),session),
        withCookie(request(Method.GET,"/"),session)).traverse_(asked => page(asked).map(assertEquals(_,plain)))
      _ <- IO { assertEquals(plain._1,200); assert(!plain._2.exists(_._1.equalsIgnoreCase("Set-Cookie"))) }
    yield ()
  }.unsafeRunSync() }

  test("in subdomain mode an address of the old form on the API origin is answered a permanent redirect to the artifact's own host, the same for every id and credential, with the rest and the query as they came") { leg.resource.use { f =>
    val sub = linked(f)
    def moved(asked: Request[IO]) = sub.app.run(asked).flatMap(r => r.body.compile.to(Array).map(body =>
      (r.status.code,headerOf(r,"Location"),cookiesSet(r),headerOf(r,"Cache-Control"),body.length)))
    def to(location: String) = (308,Option(location),Vector.empty[String],Option("no-store"),0)
    for
      a <- site(f,Visibility.Internal)
      id = a.artifact.id
      host = s"http://$id.localhost:47329"
      // H20, H32: the rest and the query, byte for byte.
      _ <- Vector(s"/view/$id" -> "/",s"/view/$id/" -> "/","/nested/a%20b.md?x=1&y=%2F" -> "/nested/a%20b.md?x=1&y=%2F",
        "/__manure/view/a.md?manure-continue=1" -> "/__manure/view/a.md?manure-continue=1","/x?a=%2F&b=c+d&e=%20" -> "/x?a=%2F&b=c+d&e=%20").traverse_ { (asked,rest) =>
        moved(request(Method.GET,if asked.startsWith("/view/") then asked else s"/view/$id$asked")).map(assertEquals(_,to(host + rest),asked))
      }
      // H21: nothing is looked up.
      unknown = "0"*32
      known <- sub.app.run(request(Method.GET,s"/view/$id/x"))
      absent <- sub.app.run(request(Method.GET,s"/view/$unknown/x"))
      headers = (r: org.http4s.Response[IO],of: String) => r.headers.headers.filterNot(_.name == CIString("Date")).map(h => (h.name.toString,h.value.replace(of,"<id>")))
      _ <- IO(assertEquals((absent.status.code,headers(absent,unknown)),(known.status.code,headers(known,id))))
      // It is shielded as every answer of this origin is.
      unrouted <- sub.app.run(request(Method.GET,"/view"))
      _ <- IO(assertEquals(shield(known),shield(unrouted)))
      // H22: no credential is resolved for the answer.
      session <- browserCookie(sub)
      _ <- Vector(withCookie(request(Method.GET,s"/view/$id/x"),session),request(Method.GET,s"/view/$id/x",Some(f.token)),request(Method.GET,s"/view/$id/x",Some("not-a-token")),
        withCookie(request(Method.GET,s"/view/$id/x",Some(f.token)),session)).traverse_(asked => moved(asked).map(assertEquals(_,to(host + "/x"))))
      // H23: the rest cannot reach the authority.
      _ <- Vector(s"/view/$id//evil.example/x",s"/view/$id/%2F%2Fevil.example",s"/view/$id?next=//evil.example",s"/view/$id/@evil.example/").traverse_ { asked =>
        sub.app.run(request(Method.GET,asked)).map { r =>
          val location = java.net.URI.create(headerOf(r,"Location").getOrElse(fail(s"no address for $asked")))
          assertEquals((r.status.code,location.getScheme,location.getHost,location.getPort,location.getRawUserInfo),(308,"http",s"$id.localhost",47329,null),asked)
        }
      }
      // H24: other methods and other paths are no old addresses.
      _ <- (Vector(Method.POST,Method.PUT,Method.HEAD,Method.DELETE).map(request(_,s"/view/$id/x")) ++
        Vector("/view","/view/",s"/view/${id.take(31)}",s"/view/${id}0/",s"/view/${id.toUpperCase(java.util.Locale.ROOT)}/",s"/viewer/$id",s"/view/$id@evil.example/",s"/x/view/$id/")
          .map(request(Method.GET,_))).traverse_ { asked =>
        sub.app.run(asked).flatMap(refusalOf).map(assertEquals(_,refused(404,wire.ErrorCode.NotFound),asked.method.name + " " + asked.uri.renderString))
      }
      // An id that is none is no old address for a credential either: one that is not valid is refused as on every path.
      _ <- sub.app.run(request(Method.GET,s"/view/${id}0/",Some("not-a-token"))).flatMap(refusalOf).map(assertEquals(_,refused(401,wire.ErrorCode.Unauthorized)))
      // H25: on an artifact's host the path is that artifact's.
      other <- site(f,Visibility.Internal)
      _ <- sub.app.run(onHost(other.artifact.id,request(Method.GET,s"/view/$id/x"))).flatMap(refusalOf).map(assertEquals(_,NoGrant))
      // H27: the content address is of the origin the request came on (a second origin does not start in this mode;
      // the adapter is asked directly).
      second = linked(f,_.copy(allowedApiOrigins=Vector(ApiOrigin.parse("http://second.localhost:47330"))))
      elsewhere <- second.app.run(request(Method.GET,s"/view/$id/x").putHeaders(Header.Raw(CIString("Host"),"second.localhost:47330")))
      _ <- IO(assertEquals((elsewhere.status.code,headerOf(elsewhere,"Location")),(308,Option(s"http://$id.localhost:47330/x"))))
      // H26: path mode.
      mounted <- app(f).app.run(navigated(request(Method.GET,s"/view/$id/nested/secret.md")))
      _ <- IO(assertEquals((mounted.status.code,headerOf(mounted,"Location")),(200,Option.empty[String])))
    yield ()
  }.unsafeRunSync() }

  // ---- No script is served as a service worker's: a request with the header field `Service-Worker` (CONTRACT §7.3). ----

  private val WorkerField = "Service-Worker"
  private val WorkerScript = Exact.utf8("/* a worker that does nothing */\n")
  /** A ready directory artifact with `index.html` ([[LinkedPage]]), `sw.js` and `nested/w.js` (each [[WorkerScript]]). */
  private def scripted(f: BackendFixture,visibility: Visibility): IO[Initialized] =
    val files = Vector("index.html" -> LinkedPage,"sw.js" -> WorkerScript,"nested/w.js" -> WorkerScript)
    for
      a <- f.artifacts.init(f.identity,InitUpload("scripted",ArtifactKind.Directory,visibility,files.map((path,bytes) =>
        ManifestEntry(path,false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None))
      _ <- files.traverse_((path,bytes) => f.artifacts.putChunk(f.identity,a.artifact.id,path,0,bytes,SecretCodec.sha256(bytes)))
      _ <- f.artifacts.finish(f.identity,a.artifact.id)
    yield a
  /** `asked` as a browser asks for the script of a service worker, when a page registers one and at each check for an
    * update. */
  private def forWorker(asked: Request[IO],value: String = "script"): Request[IO] = asked.putHeaders(Header.Raw(CIString(WorkerField),value))
  private val NoWorker = refused(403,wire.ErrorCode.Forbidden)
  /** `answer` under the name of its request, on one line: a comparison of many requests then names each that differs. */
  private def named(name: String,answer: Any): String = name + ": " + answer
  /** What `http` answers each of `asked` ([[refusalOf]]), [[named]]. */
  private def answersOf(http: Http,asked: Vector[(String,Request[IO])]): IO[Vector[String]] =
    asked.traverse((name,request) => http.app.run(request).flatMap(refusalOf).map(named(name,_)))
  /** Status, `Location`, and whether the body is [[LinkedPage]]. */
  private def pageOf(response: org.http4s.Response[IO]): IO[(Int,Option[String],Boolean)] =
    response.body.compile.to(Array).map(body => (response.status.code,headerOf(response,"Location"),body.toVector == LinkedPage.toVector))
  /** Status, whether the body is [[WorkerScript]], and `Cache-Control`. */
  private def scriptOf(response: org.http4s.Response[IO]): IO[(Int,Boolean,Option[String])] =
    response.body.compile.to(Array).map(body => (response.status.code,body.toVector == WorkerScript.toVector,headerOf(response,"Cache-Control")))

  test("a request with the field Service-Worker is refused at every route of an artifact's own host, 403 forbidden; the script asked for without the field is served, and not to be stored") { leg.resource.use { f =>
    for
      viewer <- IO.blocking {
        val directory = Files.createDirectory(f.rootPath.resolveSibling("viewer-scripts"))
        Vector("viewer.js","editable.js").foreach(name => Files.writeString(directory.resolve(name),"// " + name + "\n"))
        directory
      }
      sub = linked(f,_.copy(viewerDir=Some(viewer)))
      a <- scripted(f,Visibility.Public)
      id = a.artifact.id
      // K1: a file, a nested file, the root, and the reserved routes that answer a script.
      paths = Vector("/sw.js","/nested/w.js","/","/__manure/raw/sw.js","/__manure/files/sw.js/content","/__manure/viewer/viewer.js","/__manure/editable.js")
      refusals <- answersOf(sub,paths.map(path => path -> onHost(id,forWorker(request(Method.GET,path)))))
      _ <- IO(assertEquals(refusals,paths.map(named(_,NoWorker))))
      plain <- paths.traverse(path => sub.app.run(onHost(id,request(Method.GET,path))).flatMap(r => r.body.compile.drain.as(named(path,r.status.code))))
      _ <- IO(assertEquals(plain,paths.map(named(_,200)),"without the field"))
      served <- sub.app.run(onHost(id,request(Method.GET,"/sw.js"))).flatMap(scriptOf)
      _ <- IO(assertEquals(served,(200,true,Option("no-store"))))
    yield ()
  }.unsafeRunSync() }

  test("a request with the field Service-Worker is refused before the artifact is looked up or authorised: the same for an internal artifact with a grant that holds and without one, an external artifact and an id without an artifact") { leg.resource.use { f =>
    val sub = linked(f)
    for
      internal <- scripted(f,Visibility.Internal)
      external <- scripted(f,Visibility.External)
      id = internal.artifact.id
      held <- f.artifacts.createGrant(f.identity,id).flatMap(f.artifacts.redeem(id,_)).map(_._1)
      // K2: each with what it is answered without the field. The unlock page is a `200` that is not the artifact's page.
      asked = Vector(
        ("an internal artifact with a grant that holds",onHost(id,withCookie(request(Method.GET,"/"),"mgrant-dev=" + held)),(200,Option.empty[String],true)),
        ("an internal artifact without a grant, as a document navigation",onHost(id,navigated(request(Method.GET,"/"))),(303,Option(openAddress(id,"/")),false)),
        ("an internal artifact without a grant",onHost(id,request(Method.GET,"/")),(401,Option.empty[String],false)),
        ("an external artifact without a grant",onHost(external.artifact.id,request(Method.GET,"/")),(200,Option.empty[String],false)),
        ("an id without an artifact",onHost("0"*32,request(Method.GET,"/")),(404,Option.empty[String],false)))
      refusals <- answersOf(sub,asked.map((name,request,_) => name -> forWorker(request)))
      _ <- IO(assertEquals(refusals,asked.map((name,_,_) => named(name,NoWorker))))
      plain <- asked.traverse((name,request,_) => sub.app.run(request).flatMap(pageOf).map(named(name,_)))
      _ <- IO(assertEquals(plain,asked.map((name,_,today) => named(name,today)),"without the field"))
    yield ()
  }.unsafeRunSync() }

  test("a request with the field Service-Worker is refused whatever the field's value, however its name is written and however often it comes") { leg.resource.use { f =>
    val sub = linked(f)
    val field = (name: String) => Header.Raw(CIString(name),"script")
    for
      a <- scripted(f,Visibility.Public)
      asked = onHost(a.artifact.id,request(Method.GET,"/sw.js"))
      // K3: the value is not read. Then the name as an HTTP/2 edge forwards it, and two fields of the name.
      fields = Vector(
        "the value script" -> forWorker(asked,"script"),"the value other" -> forWorker(asked,"other"),"the empty value" -> forWorker(asked,""),
        "the name in lower case" -> asked.putHeaders(field(WorkerField.toLowerCase(java.util.Locale.ROOT))),
        "the field twice" -> asked.withHeaders(asked.headers ++ org.http4s.Headers(field(WorkerField),field(WorkerField))))
      refusals <- answersOf(sub,fields)
      _ <- IO(assertEquals(refusals,fields.map((name,_) => named(name,NoWorker))))
    yield ()
  }.unsafeRunSync() }

  test("a request with the field Service-Worker is refused under the mount of path mode; the script asked for without the field is served, and not to be stored") { run { (f,h) => for
    a <- scripted(f,Visibility.Public)
    base = s"/view/${a.artifact.id}"
    // K4.
    paths = Vector("/sw.js","/","/__manure/raw/sw.js")
    refusals <- answersOf(h,paths.map(path => path -> forWorker(request(Method.GET,base + path))))
    _ <- IO(assertEquals(refusals,paths.map(named(_,NoWorker))))
    served <- h.app.run(request(Method.GET,base + "/sw.js")).flatMap(scriptOf)
    _ <- IO(assertEquals(served,(200,true,Option("no-store"))))
  yield () }}

  test("a request with the field Service-Worker is refused on a management host before a credential is read, in both modes: the API's route with a session, a token, a token that is none and two credentials, the dashboard's assets, a path that is no route and the account plane, each without a cookie and in no unit of work") { leg.resource.use { f =>
    Vector[(String,Config => Config)]("path mode" -> (c => c),"subdomain mode" -> (_.copy(contentMode="subdomain",contentSuffix="localhost"))).traverse_ { (mode,adjust) => for
      c <- counted(f,adjust = adjust)
      session <- browserCookie(c.http)
      whoami = (token: Option[String]) => command(wire.Command.Whoami(),token,Some(Api))
      // K5: the routes' envelope, then the account plane's failure.
      asked = Vector(
        "a session" -> withCookie(whoami(None),session),
        "a token" -> whoami(Some(f.token)),
        "a token that is none" -> whoami(Some("not-a-token")),
        "a session and a token" -> withCookie(whoami(Some(f.token)),session),
        "a script of the dashboard" -> request(Method.GET,"/app.js"),
        "the dashboard's page" -> request(Method.GET,"/"),
        "a path that is no route" -> request(Method.GET,"/nope"))
      refusals <- asked.traverse((name,request) => c.run(forWorker(request)).map((response,body,units) =>
        named(name,((response.status.code,failureCode(body),headerOf(response,"Location"),cookiesSet(response).map(unvalued)),units))))
      _ <- IO(assertEquals(refusals,asked.map((name,_) => named(name,(NoWorker,0))),mode))
      (plane,body,units) <- c.run(forWorker(withCookie(request(Method.GET,"/api/account/v1"),session)))
      denied <- IO.fromEither(AccountWire.decodeResponse("GET","/api/account/v1",plane.status.code,body))
      _ <- IO(assertEquals((plane.status.code,denied.hcursor.downField("error").get[String]("code").toOption,cookiesSet(plane).map(unvalued),units),
        (403,Option("forbidden"),Vector.empty[String],0),mode))
      // Without the field the session is read and renewed.
      (renewed,_,read) <- c.run(withCookie(whoami(None),session))
      _ <- IO(assertEquals((renewed.status.code,cookiesSet(renewed).map(_.takeWhile(_ != ';')) == Vector(session),read > 0),(200,true,true),mode))
    yield () }
  }.unsafeRunSync() }

  test("a request with the field Service-Worker to an address of the old form is refused on the API origin in subdomain mode, before the redirect, for an id with an artifact and one without") { leg.resource.use { f =>
    val sub = linked(f)
    for
      a <- scripted(f,Visibility.Public)
      // K6.
      ids = Vector("an id with an artifact" -> a.artifact.id,"an id without an artifact" -> "0"*32)
      refusals <- answersOf(sub,ids.map((name,id) => name -> forWorker(request(Method.GET,s"/view/$id/sw.js"))))
      _ <- IO(assertEquals(refusals,ids.map((name,_) => named(name,NoWorker))))
      moved <- ids.traverse((name,id) => sub.app.run(request(Method.GET,s"/view/$id/sw.js")).map(r => named(name,r.status.code)))
      _ <- IO(assertEquals(moved,ids.map((name,_) => named(name,308)),"without the field"))
    yield ()
  }.unsafeRunSync() }

  test("a request without the field Service-Worker is served whatever its Sec-Fetch-Dest: a script asked for as a dedicated or a shared worker's, as a page's script and as a service worker's import") { leg.resource.use { f =>
    val sub = linked(f)
    val mounted = app(f)
    for
      a <- scripted(f,Visibility.Public)
      id = a.artifact.id
      // K7.
      asked = Vector("worker","sharedworker","script","serviceworker").flatMap { destination =>
        Vector((destination + " on the artifact's host",sub,onHost(id,request(Method.GET,"/sw.js"))),(destination + " under the mount",mounted,request(Method.GET,s"/view/$id/sw.js")))
          .map((name,http,asked) => (name,http,asked.putHeaders(Header.Raw(CIString("Sec-Fetch-Dest"),destination))))
      }
      served <- asked.traverse((name,http,asked) => http.app.run(asked).flatMap(scriptOf).map(answer => named(name,(answer._1,answer._2))))
      _ <- IO(assertEquals(served,asked.map((name,_,_) => named(name,(200,true)))))
    yield ()
  }.unsafeRunSync() }

  test("a request with the field Service-Worker is answered by the checks of host and transport first, as the same request without the field: bad-host on a host that is none of the service's, tls-required over a transport that the configuration refuses") { run { (f,h) =>
    val secured = app(f,_.copy(loopbackDev=false,apiOrigin=ApiOrigin.parse("https://127.0.0.1:47329")))
    // K8, beside the note's seven: its 4.1 has the refusal after the checks that every request passes.
    val asked = Vector(
      ("a host that is none of the service's",h,request(Method.GET,"/sw.js").putHeaders(Header.Raw(CIString("Host"),"elsewhere.example.org")),refused(400,wire.ErrorCode.BadHost)),
      ("a transport that the configuration refuses",secured,request(Method.GET,"/sw.js"),refused(403,wire.ErrorCode.TlsRequired)))
    for
      answers <- asked.traverse((name,http,request,_) => http.app.run(forWorker(request)).flatMap(refusalOf).map(named(name,_)))
      _ <- IO(assertEquals(answers,asked.map((name,_,_,checked) => named(name,checked))))
      plain <- asked.traverse((name,http,request,_) => http.app.run(request).flatMap(refusalOf).map(named(name,_)))
      _ <- IO(assertEquals(plain,asked.map((name,_,_,checked) => named(name,checked)),"without the field"))
    yield ()
  }}

final class HttpMemorySuite extends HttpContract(MemoryLeg)
final class HttpPostgresSuite extends HttpContract(PostgresLeg)
