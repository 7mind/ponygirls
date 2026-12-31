package manure

import cats.effect.{Deferred,IO,Resource}
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import com.comcast.ip4s.{IpAddress,Port,SocketAddress}
import org.http4s.{Header,Method,Request,Response,Uri}
import org.typelevel.ci.CIString
import manure.{api => wire}
import ponygirls.auth.{AccountJson,CredentialGate,FastPasswordHasher,GateOccupancy,ImperativeAccountApi,IndexingPolicy,Password,Secrets,Totp}
import ponygirls.auth.boundary.{DigestReader,IdentityConfig,ProviderConfig,RuleConfig,SignInConfig}
import ponygirls.auth.sso.SignInProviders
import ponygirls.runtime.CheckedIO
import io.circe.Json
import java.nio.file.{Files,Path}
import java.util.UUID
import java.lang.reflect.{InvocationHandler,InvocationTargetException,Method as JavaMethod,Proxy}
import java.sql.{Connection,Driver,DriverManager,Statement}
import java.util.Properties
import java.util.concurrent.{CompletableFuture,ConcurrentLinkedQueue,CountDownLatch}
import java.util.concurrent.atomic.{AtomicInteger,AtomicReference}
import munit.FunSuite
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Characterisation of Manure's account plane as it is before the shared account code is adopted (stage 4 of the
  * account HTTP deduplication): exact cookie strings and response headers, statuses and failure bodies of refusals the
  * shared plane answers differently, the login and mutation throttles, the account event log line, `Retry-After`, the
  * freshness of password-hash and digest files, and the metadata transactions each account request takes. Secrets never
  * appear in an assertion's failure text.
  *
  * The cases here state the account plane's behaviour and run on the in-memory store and on PostgreSQL. Those that
  * observe the database itself are in [[AccountHttpPostgresSuite]].
  */
abstract class AccountHttpContract(leg: StoreLeg) extends FunSuite with ponygirls.auth.DerivationsOutsideUnits:
  protected val Origin = "http://127.0.0.1:47329"
  protected val Root = "/api/account/v1"
  private val Renewed = "; Path=/; HttpOnly; SameSite=Strict; Max-Age=34560000"
  private val Cleared = "; Path=/; HttpOnly; SameSite=Strict; Max-Age=0"
  private val gate = CredentialGate.resource.use(IO.pure).unsafeRunSync()

  protected def request(method: Method,path: String,token: Option[String] = None,origin: Option[String] = None): Request[IO] =
    var r = Request[IO](method,Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString("Host"),"127.0.0.1:47329"))
    token.foreach(v => r = r.putHeaders(Header.Raw(CIString("Authorization"),"Bearer " + v)))
    origin.foreach(v => r = r.putHeaders(Header.Raw(CIString("Origin"),v)))
    r
  protected def json(r: Request[IO],body: String): Request[IO] = r.withEntity(body).putHeaders(Header.Raw(CIString("Content-Type"),"application/json"))
  protected def withCookie(r: Request[IO],cookie: String): Request[IO] = r.putHeaders(Header.Raw(CIString("Cookie"),cookie))
  protected def actor(r: Request[IO],id: String): Request[IO] = r.putHeaders(Header.Raw(CIString("X-Account-Actor"),AccountJson.actor(id)))
  /** Appends a header, keeping every earlier value of the same name. */
  private def adding(r: Request[IO],name: String,value: String): Request[IO] =
    r.withHeaders(org.http4s.Headers(r.headers.headers :+ Header.Raw(CIString(name),value)))
  protected def command(c: wire.Command,token: Option[String]): Request[IO] =
    json(request(Method.POST,"/api/current",token),CurrentWire.encode(wire.ClientEnvelope.codecJson,
      wire.ClientEnvelope(UUID.fromString("01234567-89ab-4def-8123-456789abcdef"),"1.0.0",c)).noSpaces)
  private def http(f: BackendFixture,metadata: Metadata,artifacts: Artifacts,adjust: Config => Config): Http = gatedHttp(f,metadata,artifacts,adjust,gate)
  private def gatedHttp(f: BackendFixture,metadata: Metadata,artifacts: Artifacts,adjust: Config => Config,gate: CredentialGate): Http =
    val config = adjust(f.config.copy(apiOrigin=ApiOrigin.parse(Origin),port=47329))
    val auth = new Auth(config.users,config.accounts)
    val search = SearchFixture.query(f.backend.stores(config).search,f.lease,config,auth,f.clock,new SearchProjection(config),None)
    val accounts = AccountFixture.accounts(metadata,auth)
    AccountFixture.http(config,artifacts,BackendFixture.catalogue(artifacts,config.limits,f.clock),auth,f.clock,search,accounts,
      metadata,gate,ponygirls.auth.UnitsOpen.hasher(FastPasswordHasher),BackendFixture.unmeasured)
  protected def app(f: BackendFixture,adjust: Config => Config = c => c): Http = http(f,f.metadata,f.artifacts,adjust)
  /** The adapter over a metadata store that counts the transactions it starts. */
  private def counted(f: BackendFixture,adjust: Config => Config = c => c): IO[(Http,AtomicInteger)] = countedGated(f,adjust,gate)
  private def countedGated(f: BackendFixture,adjust: Config => Config,gate: CredentialGate): IO[(Http,AtomicInteger)] = Semaphore[IO](1L).map { exclusion =>
    val transactions = new AtomicInteger
    val metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = IO(transactions.incrementAndGet()) *> f.metadata.transaction(body)
      def read[A](body: MetadataReads => A): IO[A] = transaction(body)
    (gatedHttp(f,metadata,TestArtifacts(metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults),adjust,gate),transactions)
  }
  /** The adapter over a metadata store that runs `ended` whenever one of its transactions has ended, kept or not. */
  private def observed(f: BackendFixture,adjust: Config => Config = c => c)(ended: IO[Unit]): IO[Http] = Semaphore[IO](1L).map { exclusion =>
    val metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = f.metadata.transaction(body).guarantee(ended)
      def read[A](body: MetadataReads => A): IO[A] = transaction(body)
    http(f,metadata,TestArtifacts(metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults),adjust)
  }
  /** `r` as received on a connection from `peer`, with one `X-Forwarded-For` field per element of `forwarded`, in order. */
  protected def from(peer: String,forwarded: Vector[String])(r: Request[IO]): Request[IO] =
    val connection = Request.Connection(SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(47329).get),
      SocketAddress(IpAddress.fromString(peer).get,Port.fromInt(50000).get),false)
    forwarded.foldLeft(r.withAttribute(Request.Keys.ConnectionInfo,connection))(adding(_,"X-Forwarded-For",_))
  /** A password sign-in request of `name` (invented credentials only). */
  protected def signInRequest(name: String,password: String): Request[IO] =
    json(request(Method.POST,Root + "/login",None,Some(Origin)),s"""{"login":"$name","password":"$password"}""")
  /** The fixture's loopback proxy, which forwards `client` as the right-most `X-Forwarded-For` element. */
  private def behindProxy(client: String)(r: Request[IO]): Request[IO] = from("127.0.0.1",Vector(client))(r)
  /** The account modes a sign-in is checked in, each with its configuration for a fixture. */
  private def modes: Vector[(String,BackendFixture => Config => Config)] =
    Vector("accounts from the configuration only" -> (_ => c => c),"imperative accounts on" -> imperative)
  protected def run(body: BackendFixture => IO[Unit]): Unit = leg.resource.use(body).unsafeRunSync()
  protected def setCookies(r: Response[IO]): List[String] = r.headers.headers.filter(_.name == CIString("Set-Cookie")).map(_.value)
  protected def value(setCookie: String): String = setCookie.takeWhile(_ != ';')
  protected def headerValues(r: Response[IO],name: String): List[String] = r.headers.headers.filter(_.name == CIString(name)).map(_.value)
  protected def login(h: Http,name: String = "owner",password: String = "fixture-password",cookie: Option[String] = None): IO[Response[IO]] =
    h.app.run(cookie.foldLeft(json(request(Method.POST,Root + "/login",None,Some(Origin)),s"""{"login":"$name","password":"$password"}"""))(withCookie))
  protected def signedIn(h: Http,name: String = "owner"): IO[String] = login(h,name).map { r =>
    assertEquals(r.status.code,200)
    value(setCookies(r).head)
  }
  /** Manure's failure bodies as the protocol writes them, literally. */
  private val Refusals: Map[String,String] = Map(
    "invalid" -> """{"error":{"code":"invalid","message":"invalid"}}""",
    "unauthorized" -> """{"error":{"code":"unauthorized","message":"unauthorized"}}""",
    "forbidden" -> """{"error":{"code":"forbidden","message":"forbidden"}}""",
    "not-found" -> """{"error":{"code":"not-found","message":"not found"}}""",
    "rate-limited" -> """{"error":{"code":"rate-limited","message":"rate limited"}}""",
    "unavailable" -> """{"error":{"code":"unavailable","message":"unavailable"}}""")
  protected def failure(code: String): String = Refusals(code)
  /** Status, body and response; assertions on them report fixed messages, never the body or a header value. */
  protected def answer(h: Http,r: Request[IO]): IO[(Int,String,Response[IO])] = h.app.run(r).flatMap(res => res.as[String].map(body => (res.status.code,body,res)))
  /** The headers of an account response other than the entity's length and the cookie, each occurrence counted. */
  private def securityHeaders(r: Response[IO]): Vector[(String,String)] =
    r.headers.headers.filterNot(h => Set("Content-Length","Set-Cookie").contains(h.name.toString)).map(h => h.name.toString -> h.value).toVector.sorted
  private val AccountHeaders: Vector[(String,String)] = Vector("Content-Type" -> "application/json","Origin-Agent-Cluster" -> "?1",
    "Cross-Origin-Opener-Policy" -> "same-origin","Cross-Origin-Resource-Policy" -> "same-origin","X-Content-Type-Options" -> "nosniff",
    "Cache-Control" -> "no-store","Referrer-Policy" -> "no-referrer").sorted
  protected def ownerFile(f: BackendFixture): Path = f.config.users.find(_.id == f.identity.userId).get.passwordHashFile.get
  private def digestFile(f: BackendFixture,user: String): Path = f.config.users.find(_.id == user).get.tokens.head.hashFile
  protected def imperative(f: BackendFixture): Config => Config =
    val key = f.rootPath.resolveSibling("accounts.key")
    if !Files.exists(key) then Files.writeString(key,Secrets.generate())
    c => c.copy(users=c.users.map(u => if u.id == "loginonly" then u.copy(admin=true) else u),
      accounts=Some(AccountsConfig(true,Some(key),AccountSignupConfig(true,false,100),AccountsConfig.defaultEnrollment,"Manure (127.0.0.1)",Vector.empty)))

  /** Metadata whose `nth` transaction after `arm` waits at its entry, before its connection, the root lease and the
    * metadata lock, until released. Every metadata transaction runs inside the root lease, an in-process monitor, so this
    * is the only point at which another transaction can commit while one waits; no clock is involved. */
  protected final class EntryGate(f: BackendFixture):
    private val armed = new AtomicReference[Option[(Int,CompletableFuture[Unit],CountDownLatch)]](None)
    private val seen = new AtomicInteger
    def arm(nth: Int): (CompletableFuture[Unit],CountDownLatch) =
      val arrived = new CompletableFuture[Unit]
      val release = new CountDownLatch(1)
      seen.set(0)
      armed.set(Some((nth,arrived,release)))
      (arrived,release)
    val metadata: Metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = IO.blocking {
        armed.get match
          case Some((nth,arrived,release)) if seen.incrementAndGet() == nth =>
            armed.set(None)
            arrived.complete(())
            release.await()
          case _ => ()
      } *> f.metadata.transaction(body)
      def read[A](body: MetadataReads => A): IO[A] = transaction(body)
  protected def entryGated(f: BackendFixture): IO[(EntryGate,Http)] = Semaphore[IO](1L).map { exclusion =>
    val gate = new EntryGate(f)
    (gate,http(f,gate.metadata,TestArtifacts(gate.metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults),c => c))
  }
  /** `r` running while `body` runs; when `body` ends, also by failure, the lock gate is released and then the request is
    * cancelled, so that nothing is left waiting. */
  protected def whileRunning[A](h: Http,r: Request[IO],release: CountDownLatch)(body: IO[Response[IO]] => IO[A]): IO[A] =
    (for
      outcome <- h.app.run(r).background
      _ <- Resource.onFinalize(IO(release.countDown()))
    yield outcome).use(outcome => body(outcome.flatMap(_.embedNever)))
  /** A deadline on a case that waits for a gate; it bounds a defect, never a step that passes. */
  protected val Deadline = 30.seconds

  test("session cookies are set, renewed and cleared with exact strings; account responses carry the security headers") { run { f =>
    val h = app(f)
    for
      signIn <- login(h)
      cookie = value(setCookies(signIn).head)
      secret = cookie.stripPrefix("manure-dev=")
      read <- h.app.run(withCookie(request(Method.GET,Root),cookie))
      issue <- h.app.run(actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),"""{"name":"terminal","scopes":["api"]}"""),cookie),f.identity.userId))
      id <- issue.as[String].map(text => CurrentWire.parse(text).hcursor.downField("token").get[String]("id").toOption.get)
      revoke <- h.app.run(actor(withCookie(json(request(Method.POST,s"$Root/tokens/$id/revoke",None,Some(Origin)),"{}"),cookie),f.identity.userId))
      indexing <- h.app.run(withCookie(request(Method.GET,Root + "/indexing"),cookie))
      refused <- h.app.run(request(Method.GET,Root))
      logout <- h.app.run(actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),f.identity.userId))
      _ <- IO {
        assert(cookie.startsWith("manure-dev=") && Secrets.canonical(secret),"the sign-in cookie names manure-dev with a canonical secret")
        Vector(signIn,read,issue,revoke).zipWithIndex.foreach { (response,index) =>
          assertEquals(response.status.code,200)
          assert(setCookies(response) == List(cookie + Renewed),s"response $index sets exactly the renewed session cookie")
        }
        assertEquals(indexing.status.code,200)
        assert(setCookies(indexing).isEmpty,"the indexing read sets no cookie")
        assertEquals(refused.status.code,401)
        assert(setCookies(refused).isEmpty,"a refused account read sets no cookie")
        assertEquals(logout.status.code,200)
        assert(setCookies(logout) == List("manure-dev=" + Cleared),"sign-out clears exactly the session cookie")
        Vector(signIn,read,issue,revoke,indexing,refused,logout).zipWithIndex.foreach { (response,index) =>
          assert(securityHeaders(response) == AccountHeaders,s"response $index: the headers differ in name, value or number")
        }
      }
    yield ()
  }}

  test("the session cookie is named by the request's origin; on HTTPS Secure stands before Max-Age") { run { f =>
    val https = app(f,_.copy(loopbackDev=false,apiOrigin=ApiOrigin.parse("https://127.0.0.1:47329")))
    val plain = app(f,_.copy(loopbackDev=false,allowInsecureHttp=true))
    val proxy = Request.Connection(SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(47329).get),
      SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(50000).get),false)
    def secure(r: Request[IO]): Request[IO] =
      r.withAttribute(Request.Keys.ConnectionInfo,proxy).putHeaders(Header.Raw(CIString("X-Forwarded-Proto"),"https"))
    val credentials = """{"login":"owner","password":"fixture-password"}"""
    for
      secureIn <- https.app.run(secure(json(request(Method.POST,Root + "/login",None,Some("https://127.0.0.1:47329")),credentials)))
      secureCookie = value(setCookies(secureIn).head)
      secureOut <- https.app.run(secure(actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some("https://127.0.0.1:47329")),"{}"),secureCookie),f.identity.userId)))
      plainIn <- plain.app.run(json(request(Method.POST,Root + "/login",None,Some(Origin)),credentials))
      plainCookie = value(setCookies(plainIn).head)
      _ <- IO {
        assertEquals((secureIn.status.code,secureOut.status.code,plainIn.status.code),(200,200,200))
        assert(secureCookie.startsWith("__Host-manure=") && setCookies(secureIn) == List(secureCookie + "; Path=/; HttpOnly; SameSite=Strict; Secure; Max-Age=34560000"),
          "an HTTPS sign-in sets __Host-manure with Secure before Max-Age")
        assert(setCookies(secureOut) == List("__Host-manure=; Path=/; HttpOnly; SameSite=Strict; Secure; Max-Age=0"),"an HTTPS sign-out clears __Host-manure")
        assert(plainCookie.startsWith("manure-http=") && setCookies(plainIn) == List(plainCookie + Renewed),"a plain-HTTP sign-in sets manure-http without Secure")
      }
    yield ()
  }}

  test("account-plane refusals answer with Manure's statuses and failure bodies, without Retry-After") { run { f =>
    val h = app(f)
    val on = app(f,imperative(f))
    for
      cookie <- signedIn(h)
      onCookie <- signedIn(on)
      owner = f.identity.userId
      issue = (r: Request[IO]) => json(r,"""{"name":"terminal","scopes":["api"]}""")
      cases = Vector[(String,Http,Request[IO],Int,String)](
        ("policy, master switch off, signed out",h,request(Method.GET,Root + "/policy"),401,"unauthorized"),
        ("policy, master switch off, signed in",h,withCookie(request(Method.GET,Root + "/policy"),cookie),404,"not-found"),
        ("unknown path, master switch off, signed in",h,actor(withCookie(json(request(Method.POST,Root + "/unknown",None,Some(Origin)),"{}"),cookie),owner),404,"not-found"),
        ("token issue with a configured bearer",h,issue(request(Method.POST,Root + "/tokens",Some(f.token),Some(Origin))),401,"unauthorized"),
        ("token issue with a bearer and a cookie",h,withCookie(issue(request(Method.POST,Root + "/tokens",Some(f.token),Some(Origin))),cookie),400,"invalid"),
        ("indexing with a bearer and a cookie",h,withCookie(request(Method.GET,Root + "/indexing",Some(f.token)),cookie),400,"invalid"),
        ("indexing with a bearer",h,request(Method.GET,Root + "/indexing",Some(f.token)),400,"invalid"),
        ("profile with a bearer, master switch on",on,request(Method.GET,Root + "/profile",Some(f.token)),400,"invalid"),
        ("profile with a bearer and a cookie, master switch on",on,withCookie(request(Method.GET,Root + "/profile",Some(f.token)),onCookie),400,"invalid"),
        ("logout without Origin",h,actor(withCookie(json(request(Method.POST,Root + "/logout"),"{}"),cookie),owner),403,"forbidden"),
        ("token issue from another origin",h,actor(withCookie(issue(request(Method.POST,Root + "/tokens",None,Some("http://127.0.0.1:1"))),cookie),owner),403,"forbidden"),
        ("account read with a cookie that is not a secret",h,withCookie(request(Method.GET,Root),"manure-dev=not-a-secret"),401,"unauthorized"),
        ("account read with two Host headers",h,adding(withCookie(request(Method.GET,Root),cookie),"Host","127.0.0.1:47329"),400,"invalid"),
        ("token issue with a media type in capitals",h,actor(withCookie(request(Method.POST,Root + "/tokens",None,Some(Origin)).withEntity("""{"name":"terminal","scopes":["api"]}""")
          .putHeaders(Header.Raw(CIString("Content-Type"),"Application/JSON")),cookie),owner),400,"invalid"),
        ("logout with Transfer-Encoding",h,adding(actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),owner),"Transfer-Encoding","chunked"),400,"invalid"),
        ("indexing on GET with a body",h,withCookie(json(request(Method.GET,Root + "/indexing"),"{}"),cookie),400,"invalid"))
      _ <- cases.traverse_ { (name,service,req,status,code) => answer(service,req).map { (actual,body,response) =>
        assert(actual == status && body == failure(code),s"$name: status $actual")
        assert(headerValues(response,"Retry-After").isEmpty,s"$name: Retry-After was set")
        assert(setCookies(response).isEmpty,s"$name: a cookie was set")
      }}
      fetchSite <- h.app.run(adding(adding(withCookie(request(Method.GET,Root),cookie),"Sec-Fetch-Site","same-origin"),"Sec-Fetch-Site","cross-site"))
      _ <- IO(assertEquals(fetchSite.status.code,200))
    yield ()
  }}

  test("the sign-in window counts before the body what does not end signed in, a malformed body included, and its refusal carries Retry-After; account mutations share the per-user limit without Retry-After") { run { f =>
    val limited = app(f,_.copy(loginRatePerMinutePerIp=2,rateLimitPerMinute=2))
    val imperativeLimited = app(f,c => imperative(f)(c).copy(loginRatePerMinutePerIp=1))
    val malformed = json(request(Method.POST,Root + "/login",None,Some(Origin)),"x")
    for
      first <- answer(limited,malformed)
      second <- login(limited)
      third <- answer(limited,json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"owner","password":"fixture-password"}"""))
      fourth <- answer(limited,malformed)
      refused <- answer(limited,json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"owner","password":"fixture-password"}"""))
      cookie = value(setCookies(second).head)
      issue = (n: Int) => actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),s"""{"name":"t$n","scopes":["api"]}"""),cookie),f.identity.userId)
      issued <- (1 to 2).toVector.traverse(n => limited.app.run(issue(n)).map(_.status.code))
      throttled <- answer(limited,issue(3))
      read <- limited.app.run(withCookie(request(Method.GET,Root),cookie))
      logout <- answer(limited,actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),f.identity.userId))
      imperativeFirst <- login(imperativeLimited,"loginonly")
      imperativeSecond <- answer(imperativeLimited,json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"loginonly","password":"fixture-password"}"""))
      _ <- IO {
        Vector(first,fourth).foreach { (status,body,_) => assert(status == 400 && body == failure("invalid"),s"malformed sign-in: status $status") }
        assertEquals((second.status.code,third._1),(200,200))
        assert(refused._1 == 429 && refused._2 == failure("rate-limited"),s"refused sign-in: status ${refused._1}")
        assert(headerValues(refused._3,"Retry-After") == List("60"),"the refused sign-in's Retry-After differs")
        assert(setCookies(refused._3).isEmpty,"the refused sign-in set a cookie")
        Vector(throttled,logout).foreach { (status,body,response) =>
          assert(status == 429 && body == failure("rate-limited"),s"throttled: status $status")
          assert(headerValues(response,"Retry-After").isEmpty,"Retry-After was set")
          assert(setCookies(response).isEmpty,"a throttled request set a cookie")
        }
        assertEquals(issued,Vector(200,200))
        assertEquals(read.status.code,200)
        assertEquals((imperativeFirst.status.code,imperativeSecond._1),(200,200))
      }
    yield ()
  }}

  test("the sign-in window is one bucket per client, the right-most X-Forwarded-For element from a trusted peer, else the socket peer; the mutation limit one bucket per user") { run { f =>
    val owner = f.config.users.find(_.id == f.identity.userId).get
    val limited = app(f,c => c.copy(loginRatePerMinutePerIp=1,rateLimitPerMinute=1,
      users=c.users :+ owner.copy(id="owner-B",tokens=Vector.empty,login=Some("owner-B"))))
    def signIn(name: String,password: String,peer: String,forwarded: Option[String]): IO[Response[IO]] =
      limited.app.run(from(peer,forwarded.toVector)(signInRequest(name,password)))
    def issue(cookie: String,owner: String): IO[Int] = limited.app.run(actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),
      """{"name":"limited","scopes":["api"]}"""),cookie),owner)).map(_.status.code)
    for
      firstPeer <- signIn("owner","fixture-password","127.0.0.1",Some("192.0.2.10"))
      samePeerOtherClient <- signIn("owner-B","fixture-password","127.0.0.1",Some("192.0.2.11"))
      otherPeer <- signIn("owner-B","fixture-password","127.0.0.2",None)
      wrong <- signIn("owner","not the password","127.0.0.1",Some("192.0.2.10"))
      sameClient <- signIn("owner","fixture-password","127.0.0.1",Some("192.0.2.10"))
      samePeer <- signIn("owner","not the password","127.0.0.1",Some("192.0.2.11"))
      untrustedPeer <- signIn("owner","not the password","127.0.0.2",Some("192.0.2.10"))
      untrustedAgain <- signIn("owner","fixture-password","127.0.0.2",Some("192.0.2.12"))
      ownerIssues <- (1 to 2).toVector.traverse(_ => issue(value(setCookies(firstPeer).head),f.identity.userId))
      otherUserIssues <- issue(value(setCookies(otherPeer).head),"owner-B")
      _ <- IO {
        assertEquals((firstPeer.status.code,samePeerOtherClient.status.code,otherPeer.status.code),(200,200,200))
        assertEquals((wrong.status.code,sameClient.status.code,samePeer.status.code),(401,429,401))
        assertEquals((untrustedPeer.status.code,untrustedAgain.status.code),(401,429))
        assertEquals((ownerIssues,otherUserIssues),(Vector(200,429),200))
      }
    yield ()
  }}

  test("an account 503 raised outside the dispatcher carries Retry-After, on the sign-in route and on every other") { run { f =>
    val h = app(f)
    val file = ownerFile(f)
    for
      cookie <- signedIn(h)
      original <- IO.blocking(Files.readString(file))
      _ <- IO.blocking(Files.writeString(file,"malformed\n"))
      answers <- Vector(withCookie(request(Method.GET,Root),cookie),withCookie(request(Method.GET,Root + "/indexing"),cookie),
        json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"owner","password":"fixture-password"}"""))
        .traverse(answer(h,_))
      _ <- IO.blocking(Files.writeString(file,original))
      restored <- h.app.run(withCookie(request(Method.GET,Root),cookie))
      _ <- IO {
        answers.zip(Vector(Some("5"),Some("5"),Some("5"))).foreach { case ((status,body,response),retry) =>
          assert(status == 503 && body == failure("unavailable"),s"unavailable: status $status")
          assert(headerValues(response,"Retry-After") == retry.toList,"Retry-After differs")
        }
        assertEquals(restored.status.code,200)
      }
    yield ()
  }}

  test("password-hash files are read again in every account transaction, without a restart") { run { f =>
    val h = app(f)
    val file = ownerFile(f)
    for
      original <- IO.blocking(Files.readString(file))
      before <- signedIn(h)
      _ <- IO.blocking(Files.writeString(file,Password.hash("replacement password".toCharArray) + "\n"))
      stale <- h.app.run(withCookie(request(Method.GET,Root),before))
      staleIndexing <- h.app.run(withCookie(request(Method.GET,Root + "/indexing"),before))
      oldPassword <- login(h)
      newPassword <- login(h,"owner","replacement password")
      after = value(setCookies(newPassword).head)
      current <- h.app.run(withCookie(request(Method.GET,Root),after))
      currentIndexing <- h.app.run(withCookie(request(Method.GET,Root + "/indexing"),after))
      _ <- IO.blocking(Files.writeString(file,original))
      reverted <- h.app.run(withCookie(request(Method.GET,Root),after))
      _ <- IO {
        assertEquals((stale.status.code,staleIndexing.status.code,oldPassword.status.code),(401,401,401))
        assertEquals((newPassword.status.code,current.status.code,currentIndexing.status.code),(200,200,200))
        assertEquals(reverted.status.code,401)
      }
    yield ()
  }}

  test("configured digest files are read on every check; the account read lists configured tokens without reading them") { run { f =>
    val h = app(f)
    val owner = digestFile(f,f.identity.userId)
    val other = digestFile(f,"other")
    def whoami(token: String): IO[Int] = h.app.run(command(wire.Command.Whoami(),Some(token))).map(_.status.code)
    for
      cookie <- signedIn(h)
      digest <- IO.blocking(Files.readString(owner))
      otherDigest <- IO.blocking(Files.readString(other))
      initially <- whoami(f.token)
      _ <- IO.blocking(Files.delete(owner))
      removed <- whoami(f.token)
      listing <- h.app.run(withCookie(request(Method.GET,Root),cookie)).flatMap(_.as[String]).map(CurrentWire.parse)
      _ <- IO.blocking(Files.writeString(owner,"malformed\n"))
      malformed <- whoami(f.token)
      _ <- IO.blocking(Files.writeString(owner,digest))
      restored <- whoami(f.token)
      _ <- IO.blocking(Files.writeString(other,digest))
      shared <- whoami(f.token)
      _ <- IO.blocking(Files.writeString(other,otherDigest))
      distinct <- whoami(f.token)
      _ <- IO {
        assertEquals((initially,removed,malformed,restored,shared,distinct),(200,401,401,200,401,200))
        assert(listing.hcursor.downField("tokens").downArray.get[String]("id").toOption.contains("primary") &&
          listing.hcursor.downField("tokens").downArray.get[String]("source").toOption.contains("configured"),"the listing differs")
      }
    yield ()
  }}

  test("a secret that is a configured and an issued token at once is refused as ambiguous") { run { f =>
    val h = app(f)
    for
      cookie <- signedIn(h)
      issued <- h.app.run(actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),"""{"name":"both","scopes":["api"]}"""),cookie),f.identity.userId))
      secret <- issued.as[String].map(text => CurrentWire.parse(text).hcursor.get[String]("secret").toOption.get)
      before <- h.app.run(command(wire.Command.Whoami(),Some(secret)))
      _ <- IO.blocking(Files.writeString(digestFile(f,"other"),SecretCodec.sha256(secret) + "\n"))
      both <- h.app.run(command(wire.Command.Whoami(),Some(secret)))
      body <- both.as[String].map(text => CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(text)))
      _ <- IO {
        assertEquals((before.status.code,both.status.code),(200,400))
        assertEquals(body.result.asInstanceOf[wire.Result.Error].failure.code,wire.ErrorCode.AmbiguousCredentials)
      }
    yield ()
  }}

  test("the metadata transactions each account request takes") { run { f =>
    def count(service: Http,counter: AtomicInteger,r: Request[IO]): IO[(Int,Int)] =
      IO(counter.set(0)) *> service.app.run(r).flatMap(res => res.body.compile.drain *> IO((res.status.code,counter.get())))
    val owner = f.identity.userId
    for
      (h,transactions) <- counted(f)
      (on,onTransactions) <- counted(f,imperative(f))
      signIn <- count(h,transactions,json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"owner","password":"fixture-password"}"""))
      cookie <- signedIn(h)
      issueRequest = actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),"""{"name":"counted","scopes":["api"]}"""),cookie),owner)
      issue <- count(h,transactions,issueRequest)
      id <- h.app.run(issueRequest).flatMap(_.as[String]).map(text => CurrentWire.parse(text).hcursor.downField("token").get[String]("id").toOption.get)
      revoke <- count(h,transactions,actor(withCookie(json(request(Method.POST,s"$Root/tokens/$id/revoke",None,Some(Origin)),"{}"),cookie),owner))
      bearerIssue <- count(h,transactions,json(request(Method.POST,Root + "/tokens",Some(f.token),Some(Origin)),"""{"name":"counted","scopes":["api"]}"""))
      indexing <- count(h,transactions,withCookie(request(Method.GET,Root + "/indexing"),cookie))
      indexingNotASecret <- count(h,transactions,withCookie(request(Method.GET,Root + "/indexing"),"manure-dev=not-a-secret"))
      policyOff <- count(h,transactions,withCookie(request(Method.GET,Root + "/policy"),cookie))
      logout <- count(h,transactions,actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),owner))
      onDeclared <- count(on,onTransactions,json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"owner","password":"fixture-password"}"""))
      onCookie <- signedIn(on)
      policy <- count(on,onTransactions,request(Method.GET,Root + "/policy"))
      profile <- count(on,onTransactions,withCookie(request(Method.GET,Root + "/profile"),onCookie))
      profileNotASecret <- count(on,onTransactions,withCookie(request(Method.GET,Root + "/profile"),"manure-dev=not-a-secret"))
      _ <- IO {
        // A declared sign-in takes two: the transaction that ends for want of its password's verification, which is made
        // between them with no transaction open, and the one that decides and commits.
        assertEquals(Vector(signIn,issue,revoke,bearerIssue,indexing,indexingNotASecret,policyOff,logout),
          Vector((200,2),(200,2),(200,2),(401,1),(200,2),(401,1),(404,1),(200,2)))
        assertEquals(Vector(onDeclared,policy,profile,profileNotASecret),Vector((200,2),(200,0),(200,2),(401,1)))
      }
    yield ()
  }}

  test("a configured digest replaced between the checks before and after one request's body refuses the request") { run { f =>
    val h = app(f)
    val file = digestFile(f,f.identity.userId)
    val rotated = SecretCodec.token()
    val original = command(wire.Command.Whoami(),Some(f.token))
    val rotating = original.withBodyStream(fs2.Stream.eval(IO.blocking(Files.writeString(file,SecretCodec.sha256(rotated) + "\n"))).drain ++ original.body)
    for
      digest <- IO.blocking(Files.readString(file))
      response <- h.app.run(rotating)
      body <- response.as[String].map(text => CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(text)))
      next <- h.app.run(command(wire.Command.Whoami(),Some(rotated)))
      _ <- IO.blocking(Files.writeString(file,digest))
      _ <- IO {
        assertEquals(response.status.code,401)
        assertEquals(body.result.asInstanceOf[wire.Result.Error].failure.code,wire.ErrorCode.Unauthorized)
        assertEquals(next.status.code,200)
      }
    yield ()
  }}

  test("a dispatched imperative sign-in refused by the shared attempt window answers 429 with its Retry-After") { run { f =>
    val h = app(f,imperative(f))
    val attempt = json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"nobody","password":"not the password"}""")
    for
      answers <- (1 to 11).toVector.traverse(_ => answer(h,attempt))
      _ <- IO {
        assertEquals(answers.map(_._1),Vector.fill(10)(401) :+ 429)
        val (_,body,response) = answers.last
        assert(body == failure("rate-limited"),"the refused sign-in's body differs")
        assert(headerValues(response,"Retry-After") == List("60"),"the refused sign-in's Retry-After differs")
        assert(setCookies(response).isEmpty,"the refused sign-in set a cookie")
      }
    yield ()
  }}

  /** The production bounds of the shared credential gate, written out: the full-gate case fills exactly these. */
  private val Running = 2
  private val Waiting = 16
  /** A sign-in of `name` from `client` behind the proxy: its status, and whether the session cookie it set reads the account
    * signed in as `name` (compared, never printed). */
  private def signInSession(h: Http,name: String,password: String,client: String): IO[(Int,Boolean)] =
    h.app.run(behindProxy(client)(signInRequest(name,password))).flatMap { response =>
      response.body.compile.drain *> (setCookies(response).headOption.map(value) match
        case None => IO.pure((response.status.code,false))
        case Some(cookie) => h.app.run(withCookie(request(Method.GET,Root),cookie)).flatMap(read => read.as[String].map { body =>
          (response.status.code,read.status.code == 200 && CurrentWire.parse(body).hcursor.downField("user").get[String]("login").toOption.contains(name))
        }))
    }

  test("imperative accounts on: sign-ins of an in-service account that end signed in do not use up the window, and each delivers a session that reads that account") { run { f =>
    val h = app(f,imperative(f))
    val (name,password) = ("charlie","synthetic charlie password")
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    val signup = json(request(Method.POST,Root + "/signup",None,Some(Origin)),
      s"""{"username":"$name","email":"$name@example.test","password":"$password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}""")
    for
      created <- h.app.run(signup).flatMap(response => response.body.compile.drain.as(response.status.code))
      signedIn <- (1 to 10).toVector.traverse(_ => signInSession(h,name,password,"192.0.2.1"))
      eleventh <- h.app.run(behindProxy("192.0.2.1")(signInRequest(name,"not the password"))).map(_.status.code)
      _ <- IO {
        assertEquals(created,200,"the sign-up of an active imperative account")
        assertEquals(signedIn,Vector.fill(10)((200,true)),"ten sign-ins of the in-service account: (status, the session reads that account)")
        assertEquals(eleventh,401,"the eleventh attempt of that client is admitted")
      }
    yield ()
  }}

  test("imperative accounts on: a sign-in of an in-service account whose password lock holds answers as one of an unknown name: status, body and every header, no Retry-After") { run { f =>
    val h = app(f,imperative(f))
    val (name,password) = ("delia","synthetic delia password")
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    val signup = json(request(Method.POST,Root + "/signup",None,Some(Origin)),
      s"""{"username":"$name","email":"$name@example.test","password":"$password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}""")
    val threshold = ponygirls.auth.LockSchedule.Password.threshold
    def whole(reply: (Int,String,Response[IO])): (Int,String,List[(String,String)]) = (reply._1,reply._2,reply._3.headers.headers.map(header => header.name.toString -> header.value))
    for
      created <- h.app.run(signup).flatMap(response => response.body.compile.drain.as(response.status.code))
      wrong <- (1 to threshold).toVector.traverse(n => answer(h,behindProxy(s"198.51.100.$n")(signInRequest(name,"not the password"))))
      locked <- answer(h,behindProxy("192.0.2.1")(signInRequest(name,password)))
      unknown <- answer(h,behindProxy("192.0.2.2")(signInRequest("nobody",password)))
      _ <- IO {
        assertEquals(created,200,"the sign-up of an active imperative account")
        assertEquals(wrong.map(_._1),Vector.fill(threshold)(401),"the wrong passwords that lock it")
        assert(whole(locked) == whole(unknown),"the locked account's status, body or headers differ from the unknown name's")
        assertEquals((locked._1,headerValues(locked._3,"Retry-After")),(401,Nil),"(status, Retry-After) of the locked account's sign-in")
      }
    yield ()
  }}

  // The next six cases state through the storage port what `AccountHttpPostgresSuite` also observes in the database:
  // a unit of work that has ended in place of a JDBC commit, the start of a metadata transaction in place of the
  // acquisition of the metadata lock, the metadata transactions a request takes in place of its statements.

  test("account events are written when the metadata transactions of their request have ended, as one MANURE_ACCOUNT_EVENT line each; a wrong password writes none") { run { f =>
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    val signup = json(request(Method.POST,Root + "/signup",None,Some(Origin)),
      s"""{"username":"charlie","email":"charlie@example.test","password":"synthetic charlie password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}""")
    val captured = new java.io.ByteArrayOutputStream()
    val capture = new java.io.PrintStream(captured,true,"UTF-8")
    def lines: Vector[String] = captured.synchronized(captured.toString("UTF-8")).linesIterator.filter(_.startsWith("MANURE_ACCOUNT_EVENT ")).toVector
    // The event lines written when each metadata transaction has ended.
    val atEnd = new ConcurrentLinkedQueue[Int]
    val original = System.out
    def capturing[A](work: IO[A]): IO[A] = IO(System.setOut(capture)).bracket(_ => work)(_ => IO(System.setOut(original)))
    val expected = Vector("""MANURE_ACCOUNT_EVENT {"event":"account.signup","target":"charlie","outcome":"active","clientAddress":"unknown"}""")
    for
      h <- observed(f,imperative(f))(IO { atEnd.add(lines.size); () })
      response <- capturing(h.app.run(signup).flatTap(_.body.compile.drain))
      afterSignup = lines
      signupEnds = atEnd.asScala.toVector
      _ <- IO(atEnd.clear())
      wrong <- capturing(login(h,"charlie","not the password").flatTap(_.body.compile.drain))
      wrongEnds = atEnd.asScala.toVector
      _ <- IO {
        assertEquals((response.status.code,wrong.status.code),(200,401))
        assert(signupEnds.nonEmpty && signupEnds.forall(_ == 0),"an event line was written before the sign-up's transactions had ended")
        assert(afterSignup == expected,"the sign-up did not write exactly its one event line")
        assert(wrongEnds.nonEmpty && wrongEnds.forall(_ == 1),"an event line was written during the wrong password's transaction")
        assert(lines == expected,"a wrong password wrote an event line")
      }
    yield ()
  }}

  test("account-plane sign-out and a replacing sign-in end the session's content grants with the session: no metadata transaction ends with one gone and the other left") { run { f =>
    def granted(cookie: String): IO[(String,String,String)] = for
      identity <- AccountFixture.accounts(f.metadata,f.auth).browser(cookie.stripPrefix("manure-dev=")).map(_.get)
      initialized <- f.artifacts.init(identity,InitUpload("grants",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      id = initialized.artifact.id
      _ <- f.artifacts.finish(identity,id)
      pending <- f.artifacts.createGrant(identity,id)
      oneTime <- f.artifacts.createGrant(identity,id)
      (grant,_) <- f.artifacts.redeem(id,oneTime)
    yield (id,pending,grant)
    def usable(id: String,grant: String): IO[Boolean] = f.artifacts.contentInfo(id,Some(grant),None,None).attempt.map(_.isRight)
    /** In one unit of work: whether the session of `cookie` is live, and whether its pending one-time grant and its
      * redeemed content grant are stored. */
    def stored(cookie: String,pending: String,grant: String): IO[(Boolean,Boolean,Boolean)] = f.metadata.transaction { tx =>
      (f.auth.browser(tx.accounts,cookie.stripPrefix("manure-dev=")).nonEmpty,tx.oneTime(SecretCodec.sha256(pending)).nonEmpty,tx.content(SecretCodec.sha256(grant)).nonEmpty)
    }
    val watched = new AtomicReference[Option[(String,String,String)]](None)
    val seen = new ConcurrentLinkedQueue[(Boolean,Boolean,Boolean)]
    val whole = Set((true,true,true),(false,false,false))
    for
      // After each metadata transaction of the watched request: the session and both grants, read together.
      h <- observed(f)(IO(watched.get).flatMap(_.traverse_((cookie,pending,grant) => stored(cookie,pending,grant).map(state => { seen.add(state); () }))))
      first <- signedIn(h)
      (firstId,firstPending,firstGrant) <- granted(first)
      beforeReplacement <- stored(first,firstPending,firstGrant)
      _ <- IO(watched.set(Some((first,firstPending,firstGrant))))
      replacing <- login(h,cookie=Some(first)).flatTap(_.body.compile.drain)
      replaced <- IO { watched.set(None); val states = seen.asScala.toVector; seen.clear(); states }
      second = value(setCookies(replacing).head)
      (secondId,secondPending,secondGrant) <- granted(second)
      afterReplacement <- (usable(firstId,firstGrant),usable(secondId,secondGrant)).tupled
      _ <- IO(watched.set(Some((second,secondPending,secondGrant))))
      logout <- h.app.run(actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),second),f.identity.userId)).flatTap(_.body.compile.drain)
      loggedOut <- IO { watched.set(None); seen.asScala.toVector }
      afterLogout <- usable(secondId,secondGrant)
      _ <- IO {
        assertEquals(beforeReplacement,(true,true,true))
        assertEquals(afterReplacement,(false,true))
        assert(replaced.nonEmpty && replaced.forall(whole) && replaced.last == (false,false,false),s"the replacing sign-in: $replaced")
        assertEquals((logout.status.code,afterLogout),(200,false))
        assert(loggedOut.nonEmpty && loggedOut.forall(whole) && loggedOut.last == (false,false,false),s"the sign-out: $loggedOut")
      }
    yield ()
  }}

  test("a password hash rotated while a request waits to start its metadata transaction decides it; one waiting to start does not undo a later rotation") { run { f =>
    val file = ownerFile(f)
    def rotate(password: String): IO[Unit] = IO.blocking(Files.writeString(file,Password.hash(password.toCharArray) + "\n")).void
    (for
      (gate,h) <- entryGated(f)
      original <- IO.blocking(Files.readString(file))
      before <- signedIn(h)
      // An account read with the old session waits to start its transaction; the hash is rotated.
      (arrived,release) <- IO(gate.arm(1))
      staleRead <- whileRunning(h,withCookie(request(Method.GET,Root),before),release) { response =>
        IO.fromCompletableFuture(IO(arrived)) *> rotate("second password") *> IO(release.countDown()) *> response
      }
      // A configured bearer's request waits to start its transaction; the hash is rotated again and a sign-in with the
      // new password ends first.
      (bearerArrived,bearerRelease) <- IO(gate.arm(1))
      (whoami,fresh) <- whileRunning(h,command(wire.Command.Whoami(),Some(f.token)),bearerRelease) { response => for
        _ <- IO.fromCompletableFuture(IO(bearerArrived))
        _ <- rotate("third password")
        fresh <- login(h,"owner","third password")
        _ <- IO(bearerRelease.countDown())
        whoami <- response
      yield (whoami,fresh) }
      freshCookie = value(setCookies(fresh).head)
      afterWaiting <- h.app.run(withCookie(request(Method.GET,Root),freshCookie))
      replay <- h.app.run(withCookie(request(Method.GET,Root),before))
      _ <- IO.blocking(Files.writeString(file,original))
      _ <- IO {
        assertEquals((staleRead.status.code,replay.status.code,fresh.status.code,whoami.status.code,afterWaiting.status.code),(401,401,200,200,200))
        assert(setCookies(staleRead).isEmpty,"the stale read set a cookie")
      }
    yield ()).timeout(Deadline)
  }}

  test("a declared password rotated between an indexing request's cookie lookup and the start of its transaction refuses it without effect") { run { f =>
    val file = ownerFile(f)
    (for
      (gate,h) <- entryGated(f)
      original <- IO.blocking(Files.readString(file))
      cookie <- signedIn(h)
      // The lookup is the request's first metadata transaction; the indexing transaction, its second, waits to start.
      (arrived,release) <- IO(gate.arm(2))
      response <- whileRunning(h,actor(withCookie(json(request(Method.POST,Root + "/indexing",None,Some(Origin)),"""{"choice":"disabled"}"""),cookie),
          f.identity.userId),release) { response =>
        IO.fromCompletableFuture(IO(arrived)) *> IO.blocking(Files.writeString(file,Password.hash("replacement password".toCharArray) + "\n")) *>
          IO(release.countDown()) *> response
      }
      (status,body) <- response.as[String].map(text => (response.status.code,text))
      _ <- IO.blocking(Files.writeString(file,original))
      preference <- f.metadata.transaction(_.accounts.indexingPreferences(f.config.indexingPolicy).get(f.identity.userId))
      _ <- IO {
        assertEquals((status,preference == ponygirls.auth.IndexingPreference.inherited),(401,true))
        assert(body == failure("unauthorized"),"indexing after the rotation: another failure body")
      }
    yield ()).timeout(Deadline)
  }}

  /** The probe refused after `fill`, with a well-formed session cookie that names no session: its status, rate-limited
    * body, `Retry-After`, whether it set a cookie, whether its body was pulled, the metadata transactions it took and
    * the bytes it wrote to standard output (where the account event lines go), in one comparison. */
  private def refusalWork(h: Http,transactions: AtomicInteger,label: String,fill: IO[Unit],probe: Request[IO] => Request[IO]): IO[Unit] =
    val read = new java.util.concurrent.atomic.AtomicBoolean(false)
    val bytes = Exact.utf8("""{"login":"owner","password":"fixture-password"}""")
    val refusal = probe(withCookie(signInRequest("owner","fixture-password"),"manure-dev=" + Secrets.generate()))
      .withBodyStream(fs2.Stream.exec(IO(read.set(true))) ++ fs2.Stream.chunk(fs2.Chunk.array(bytes)))
    val captured = new java.io.ByteArrayOutputStream()
    val capture = new java.io.PrintStream(captured,true,"UTF-8")
    val original = System.out
    for
      _ <- fill
      _ <- IO(transactions.set(0))
      refused <- IO(System.setOut(capture)).bracket(_ => answer(h,refusal))(_ => IO(System.setOut(original)))
      _ <- IO {
        val (status,body,response) = refused
        assertEquals((status,body == failure("rate-limited"),headerValues(response,"Retry-After"),setCookies(response).nonEmpty,read.get,
          transactions.get,captured.size),(429,true,List("60"),false,false,0,0),
          s"$label: (status, rate-limited body, Retry-After, cookie set, body pulled, metadata transactions, bytes to standard output)")
      }
    yield ()

  test("accounts from the configuration only: a refused sign-in reads no body, takes no metadata transaction and writes no log line") { run { f =>
    counted(f).flatMap { (h,transactions) =>
      refusalWork(h,transactions,"configuration only",
        (1 to 10).toVector.traverse_(_ => h.app.run(signInRequest("nobody","not the password")).flatMap(_.body.compile.drain)),r => r)
    }
  }}

  test("imperative accounts on: a sign-in refused by the shared window, which one client filled through two trusted proxies, reads no body, takes no metadata transaction and writes no log line") { run { f =>
    counted(f,c => imperative(f)(c).copy(trustedProxies=c.trustedProxies :+ Network("127.0.0.2/32"))).flatMap { (h,transactions) =>
      val client = "192.0.2.1"
      def wrong(peer: String): IO[Unit] = h.app.run(from(peer,Vector(client))(signInRequest("nobody","not the password"))).flatMap { response =>
        response.body.compile.drain *> IO(assertEquals(response.status.code,401,s"a wrong password through $peer"))
      }
      refusalWork(h,transactions,"imperative accounts on",
        Vector.fill(5)("127.0.0.1").traverse_(wrong) *> Vector.fill(5)("127.0.0.2").traverse_(wrong),from("127.0.0.1",Vector(client)))
    }
  }}

  // Fix 1, part C: the per-client sign-in window and the credential gate on Manure's own sign-in route.

  modes.foreach { (mode,configured) =>
    test(s"$mode: behind the trusted proxy each client has its own sign-in window: ten wrong passwords of one client refuse its eleventh with Retry-After, not another client's") { run { f =>
      val (a,b) = ("192.0.2.1","192.0.2.2")
      val adjust = configured(f)
      val h = app(f,adjust)
      for
        wrong <- (1 to 10).toVector.traverse(_ => answer(h,behindProxy(a)(signInRequest("nobody","not the password"))))
        other <- answer(h,behindProxy(b)(signInRequest("nobody","not the password")))
        _ <- IO(f.clock.now += 20.5)
        refused <- answer(h,behindProxy(a)(signInRequest("owner","fixture-password")))
        _ <- IO(f.clock.now += 39.5)
        later <- answer(h,behindProxy(a)(signInRequest("owner","fixture-password")))
        _ <- IO {
          assertEquals(wrong.map(_._1),Vector.fill(10)(401),mode)
          assertEquals(other._1,401,s"$mode: another client behind the same proxy")
          assert(refused._1 == 429 && refused._2 == failure("rate-limited"),s"$mode: the eleventh attempt, status ${refused._1}")
          assert(headerValues(refused._3,"Retry-After") == List("40"),s"$mode: Retry-After of the refusal 20.5 s into the window")
          assert(setCookies(refused._3).isEmpty,s"$mode: the refusal set a cookie")
          assertEquals(later._1,200,s"$mode: the first client after its window")
        }
      yield ()
    }}

    test(s"$mode: X-Forwarded-For counts only from a trusted proxy, and then only the right-most element of its last field") { run { f =>
      val untrusted = "192.0.2.50"
      val (a,b,c) = ("192.0.2.1","192.0.2.2","192.0.2.3")
      val wrong = signInRequest("nobody","not the password")
      val adjust = configured(f)
      val h = app(f,adjust)
      def status(peer: String,forwarded: Vector[String]): IO[Int] = h.app.run(from(peer,forwarded)(wrong)).map(_.status.code)
      for
        fromUntrusted <- (1 to 10).toVector.traverse(i => status(untrusted,Vector(s"198.51.100.$i")))
        untrustedEleventh <- status(untrusted,Vector("198.51.100.99"))
        leftParts <- (1 to 10).toVector.traverse(i => status("127.0.0.1",Vector(s"203.0.113.$i, $a")))
        lastFieldB <- status("127.0.0.1",Vector(a,b))
        lastFieldA <- status("127.0.0.1",Vector(b,a))
        spoofedLeft <- status("127.0.0.1",Vector(s"$a, $c"))
        _ <- IO {
          assertEquals(fromUntrusted,Vector.fill(10)(401),s"$mode: an untrusted peer's attempts")
          assertEquals(untrustedEleventh,429,s"$mode: an untrusted peer is one client whatever its header says")
          assertEquals(leftParts,Vector.fill(10)(401),s"$mode: a client behind the proxy with varying left parts")
          assertEquals((lastFieldB,lastFieldA,spoofedLeft),(401,429,401),s"$mode: the right-most element of the last field decides")
        }
      yield ()
    }}

    test(s"$mode: sign-ins of the declared owner that end signed in do not use up the window, and each delivers a session that reads the owner's account") { run { f =>
      val h = app(f,configured(f))
      (1 to 11).toVector.traverse(_ => signInSession(h,"owner","fixture-password","192.0.2.1"))
        .map(results => assertEquals(results,Vector.fill(11)((200,true)),s"$mode: (status, the session reads the owner's account)"))
    }}

    test(s"$mode: with the credential gate full, two running and sixteen waiting, a sign-in answers 503 with Retry-After, verifies nothing and keeps its slot") { run { f =>
      val adjust = configured(f)
      CredentialGate.resource.use { gate =>
        for
          (h,transactions) <- countedGated(f,adjust.andThen(_.copy(loginRatePerMinutePerIp=1)),gate)
          release <- Deferred[IO,Unit]
          entered <- Vector.fill(Running)(Deferred[IO,Unit]).sequence
          running <- entered.traverse(signal => gate.run(signal.complete(()) *> release.get).start)
          _ <- entered.traverse_(_.get)
          waiting <- Vector.fill(Waiting)(gate.run(IO.unit).start).sequence
          _ <- (IO.cede *> GateOccupancy.of(gate)).iterateUntil(_ == Running + Waiting).timeout(Deadline)
          _ <- IO(transactions.set(0))
          full <- answer(h,behindProxy("192.0.2.1")(signInRequest("owner","fixture-password")))
          again <- answer(h,behindProxy("192.0.2.1")(signInRequest("owner","fixture-password")))
          verified = transactions.get
          _ <- release.complete(())
          _ <- (running ++ waiting).traverse_(_.joinWithNever)
          _ <- IO {
            assert(full._1 == 503 && full._2 == failure("unavailable"),s"$mode: with the gate full, status ${full._1}")
            assert(headerValues(full._3,"Retry-After") == List("5"),s"$mode: Retry-After of the full gate")
            assert(setCookies(full._3).isEmpty,s"$mode: the full gate's answer set a cookie")
            assertEquals(verified,0,s"$mode: metadata transactions while the gate was full")
            assert(again._1 == 429 && headerValues(again._3,"Retry-After") == List("60"),s"$mode: the next attempt of that client, status ${again._1}")
          }
        yield ()
      }
    }}
  }

  // ---- The store's own failures at the account plane (slice S2-PM, design 2.1). ----

  test("a unit that the store fails is answered 503 unavailable at the account plane, whatever the class: the sign-in route with the protocol's Retry-After and no cookie, also when the session was made behind a lost answer; a sign-out that was refused leaves the session live") { run { f => Semaphore[IO](1L).flatMap { exclusion =>
    val faults = new StoreFaults
    val metadata = faults.metadata(f.metadata)
    val h = http(f,metadata,TestArtifacts(metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults),c => c)
    val retry = List(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString)
    /** The status, the body, the Retry-After and the cookies of `r` when the unit `skip` units on fails. */
    def answered(skip: Int,cause: Throwable,point: FaultPoint,r: Request[IO]): IO[(Int,String,List[String],List[String])] =
      faults.fail("metadata",cause,point,skip) *> answer(h,r).map((status,body,response) => (status,body,headerValues(response,"Retry-After"),setCookies(response)))
    for
      cookie <- signedIn(h)
      read = withCookie(request(Method.GET,Root),cookie)
      logout = actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),f.identity.userId)
      _ <- StoreFaults.classes.traverse_ { cause => for
        first <- answered(0,cause,FaultPoint.Refused,signInRequest("owner","fixture-password"))
        deciding <- answered(1,cause,FaultPoint.Refused,signInRequest("owner","fixture-password"))
        account <- answered(0,cause,FaultPoint.Refused,read)
        out <- answered(0,cause,FaultPoint.Refused,logout)
        still <- answer(h,read)
        _ <- IO {
          val unavailable = (503,failure("unavailable"))
          assertEquals(Vector(first,deciding).map(a => (a._1,a._2,a._3,a._4)),Vector.fill(2)((503,failure("unavailable"),retry,Nil)),cause.getMessage)
          // The other account routes answer the failure with the plane's Retry-After too (owner decision Q354).
          assertEquals(Vector(account,out).map(a => (a._1,a._2,a._3,a._4)),Vector.fill(2)((unavailable._1,unavailable._2,retry,Nil)),cause.getMessage)
          assertEquals(still._1,200,cause.getMessage)
        }
      yield () }
      // The deciding unit made the session and the answer was lost: no cookie is handed out; a sign-in made again signs in.
      lost <- answered(1,StoreFaults.unknown,FaultPoint.AfterCommit,signInRequest("owner","fixture-password"))
      _ <- IO(assertEquals(lost,(503,failure("unavailable"),retry,Nil)))
      again <- login(h)
      _ <- IO { assertEquals(again.status.code,200); assertEquals(setCookies(again).size,1) }
    yield ()
  }}}

  // ---- A failure of the store says when to come back, at every route of the plane (slice M-R1, owner decision Q354). ----

  /** Every endpoint of the account plane but the sign-in, each as a request with the session `cookie` of `user`: the
    * four of the declared accounts, and the indexing and the imperative ones as the account library lists them, so
    * that an endpoint the library gains is asked too. Whatever its body and its path say, such a request begins a
    * unit of work: the session's, the credential's, or the account read's one. */
  private def everyEndpoint(cookie: String,user: String): Vector[(String,Request[IO])] =
    val imperativeOnes = ponygirls.auth.AccountEndpoint.values.toVector.map(endpoint => (endpoint.method,endpoint.segments.map {
      case ponygirls.auth.AccountEndpoint.Username => "someone"
      case ponygirls.auth.AccountEndpoint.Enrollment => "enrollment-00000000-0000-4000-8000-000000000000"
      case segment => segment
    }.mkString("/","/","")))
    val indexingOnes = ponygirls.auth.IndexingAccountEndpoint.values.toVector.map(endpoint => (endpoint.method,endpoint.path))
    val declaredOnes = Vector(("GET",""),("POST","/logout"),("POST","/tokens"),("POST","/tokens/some-token/revoke"))
    (declaredOnes ++ indexingOnes ++ imperativeOnes).map { (method,path) =>
      val asked = if method == "GET" then withCookie(request(Method.GET,Root + path),cookie)
        else actor(withCookie(json(request(Method.POST,Root + path,None,Some(Origin)),"{}"),cookie),user)
      (s"$method $Root$path",asked)
    }
  /** The adapter over a store that fails the units a case names, with the store's failures as `later` knows them. */
  private def failing(f: BackendFixture,later: LaterParts,adjust: Config => Config): IO[(StoreFaults,Http)] = Gate.single.map { exclusion =>
    val faults = new StoreFaults
    val metadata = faults.metadata(f.metadata)
    val config = adjust(f.config.copy(apiOrigin=ApiOrigin.parse(Origin),port=47329))
    val auth = new Auth(config.users,config.accounts)
    val artifacts = TestArtifacts(metadata,f.payloads,config.limits,f.clock,f.auth,f.lease,exclusion,f.faults,later)
    val accounts = AccountFixture.accounts(metadata,auth,later)
    (faults,AccountFixture.http(config,artifacts,BackendFixture.catalogue(artifacts,config.limits,f.clock),auth,f.clock,
      SearchFixture.query(f.backend.stores(config).search,f.lease,config,auth,f.clock,new SearchProjection(config),None),accounts,
      metadata,gate,ponygirls.auth.UnitsOpen.hasher(FastPasswordHasher),BackendFixture.unmeasured))
  }
  /** The plane's one `Retry-After`: the account protocol's. */
  private val ComeBack = List(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString)
  /** What `r` is answered when the unit of work `skip` units on fails with `cause`: the status, the body, the
    * `Retry-After` and the cookies; and how many units of the store the request began. */
  private def refusedAt(faults: StoreFaults,h: Http,skip: Int,cause: Throwable,point: FaultPoint,r: Request[IO]): IO[((Int,String,List[String],List[String]),Int)] = for
    _ <- faults.units *> faults.fail("metadata",cause,point,skip)
    (status,body,response) <- answer(h,r)
    begun <- faults.units.map(_.count(_.startsWith("metadata.")))
    _ <- faults.disarm
  yield ((status,body,headerValues(response,"Retry-After"),setCookies(response)),begun)

  test("a unit that the store fails is answered 503 unavailable with the plane's Retry-After at every endpoint of the account plane, whatever the class: at the first unit of work of each, and at the operation's unit; nothing of a refused unit is stored, and a unit that kept its work behind a lost answer is answered the same") { run { f =>
    failing(f,LaterParts.classified,imperative(f)).flatMap { (faults,h) =>
      val unavailable = (503,failure("unavailable"),ComeBack,List.empty[String])
      val admin = "loginonly"
      def issue(cookie: String,name: String): Request[IO] =
        actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),s"""{"name":"$name","scopes":["api"]}"""),cookie),admin)
      /** The account read of the session: its status, and each token's name and whether it is revoked. */
      def tokens(cookie: String): IO[(Int,Vector[(String,Boolean)])] = answer(h,withCookie(request(Method.GET,Root),cookie)).map { (status,body,_) =>
        (status,CurrentWire.parse(body).hcursor.downField("tokens").values.toVector.flatten.flatMap(token =>
          (token.hcursor.get[String]("name").toOption,token.hcursor.get[Boolean]("revoked").toOption).tupled))
      }
      for
        cookie <- signedIn(h,admin)
        endpoints = everyEndpoint(cookie,admin)
        // The first unit of work of each endpoint's request: nothing of the request has been judged yet.
        _ <- StoreFaults.classes.traverse_ { cause => endpoints.traverse_ { (name,asked) =>
          refusedAt(faults,h,0,cause,FaultPoint.Refused,asked).map(seen => assertEquals(seen,(unavailable,1),s"$name, its first unit, ${cause.getMessage}"))
        }}
        // The operation's unit, the second of a request that reaches its operation.
        kept <- answer(h,issue(cookie,"kept")).map((_,body,_) => CurrentWire.parse(body).hcursor.downField("token").get[String]("id").toOption.get)
        before <- tokens(cookie)
        operations = Vector(
          "sign-out" -> actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),admin),
          "token issue" -> issue(cookie,"refused"),
          "token revocation" -> actor(withCookie(json(request(Method.POST,s"$Root/tokens/$kept/revoke",None,Some(Origin)),"{}"),cookie),admin),
          "indexing read" -> withCookie(request(Method.GET,Root + "/indexing"),cookie),
          "indexing choice" -> actor(withCookie(json(request(Method.POST,Root + "/indexing",None,Some(Origin)),"""{"choice":"disabled"}"""),cookie),admin),
          "indexing users" -> withCookie(request(Method.GET,Root + "/admin/indexing"),cookie),
          "profile" -> withCookie(request(Method.GET,Root + "/profile"),cookie),
          "users" -> withCookie(request(Method.GET,Root + "/admin/users"),cookie),
          "enrollments" -> withCookie(request(Method.GET,Root + "/admin/enrollments"),cookie))
        _ <- StoreFaults.classes.traverse_ { cause => operations.traverse_ { (name,asked) =>
          refusedAt(faults,h,1,cause,FaultPoint.Refused,asked).map(seen => assertEquals(seen,(unavailable,2),s"$name, the operation's unit, ${cause.getMessage}"))
        }}
        // Nothing of a refused unit is stored: the session is live, the token is as it was, and no token was issued.
        after <- tokens(cookie)
        _ <- IO(assertEquals((before,after),((200,Vector(("kept",false))),(200,Vector(("kept",false))))))
        // A unit that kept its work, the store's answer lost: the client is told the same, and the token is there.
        lost <- refusedAt(faults,h,1,StoreFaults.unknown,FaultPoint.AfterCommit,issue(cookie,"behind a lost answer"))
        issued <- tokens(cookie)
        _ <- IO { assertEquals(lost,(unavailable,2)); assertEquals(issued._1,200); assertEquals(issued._2.toSet,Set(("kept",false),("behind a lost answer",false))) }
      yield ()
    }
  }}
  test("every 503 of the account plane carries the plane's Retry-After, whatever raised it, on routes that are no sign-in: a refusal of the store's admission, a failure of the type PostgreSQL's wiring names for its store, a refusal config or unavailable of the account rules, and a defect, each outside the dispatcher and inside it; and the request's time") { run { f =>
    failing(f,LaterParts.classified,imperative(f)).flatMap { (faults,h) =>
      val unavailable = (503,failure("unavailable"),ComeBack,List.empty[String])
      val admin = "loginonly"
      // What a unit of work can be ended with that is no class of a store's failure, each raised where the unit begins.
      val causes: Vector[(String,Throwable)] = Vector(
        "the admission is full" -> ponygirls.runtime.RuntimeFailure("admission-full"),
        "the admission's wait ran out" -> ponygirls.runtime.RuntimeFailure("admission-timeout"),
        "the admission is closed" -> ponygirls.runtime.RuntimeFailure("runtime-closed"),
        "a failure of the JDBC runtime" -> new ponygirls.runtime.JdbcFailure("database-unavailable",Some("08006")),
        "a refusal config of Manure's rules" -> DomainError("config"),
        "a refusal config of the account library's" -> ponygirls.auth.AccountFailure("config"),
        "a refusal unavailable of Manure's rules" -> DomainError("unavailable"),
        "a refusal unavailable of the account library's" -> ponygirls.auth.AccountFailure("unavailable"),
        "a defect" -> new IllegalStateException("a defect"))
      for
        cookie <- signedIn(h,admin)
        read = withCookie(request(Method.GET,Root),cookie)
        out = actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),admin)
        indexing = withCookie(request(Method.GET,Root + "/indexing"),cookie)
        profile = withCookie(request(Method.GET,Root + "/profile"),cookie)
        // The first unit of each request is the credential's or the session's, outside the dispatcher; the second of
        // the indexing read and of the profile is the dispatcher's own, whose refusals it answers itself.
        places = Vector(("the account read",read,0),("a sign-out, the credential's unit",out,0),("a sign-out, its own unit",out,1),
          ("the indexing read, the session's unit",indexing,0),("the indexing read, the dispatcher's unit",indexing,1),
          ("the profile, the session's unit",profile,0),("the profile, the dispatcher's unit",profile,1))
        _ <- causes.traverse_ { (cause,error) => places.traverse_ { (place,asked,skip) =>
          refusedAt(faults,h,skip,error,FaultPoint.Refused,asked).map(seen => assertEquals(seen,(unavailable,skip+1),s"$place: $cause"))
        }}
        still <- answer(h,read)
        _ <- IO(assertEquals(still._1,200))
        // The request's time: a unit that never begins, so that the request can end by its time alone.
        never = new Metadata:
          def transaction[A](body: MetadataTxn => A): IO[A] = IO.never
          def read[A](body: MetadataReads => A): IO[A] = IO.never
        exclusion <- Semaphore[IO](1L)
        slow = http(f,never,TestArtifacts(never,f.payloads,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults),c => imperative(f)(c).copy(requestTimeout=200.millis))
        _ <- Vector("the account read" -> read,"a sign-out" -> out,"the indexing read" -> indexing,"the profile" -> profile).traverse_ { (place,asked) =>
          answer(slow,asked).map((status,body,response) =>
            assertEquals((status,body,headerValues(response,"Retry-After"),setCookies(response)),unavailable,s"$place: the request's time"))
        }
      yield ()
    }
  }}

  // ---- Provider sign-in. The providers are of the kind `dummy` of a mock world, which asks nobody: its start sends
  // the browser to the service's own callback with the first person's id as the code, and a callback with another
  // person's id as the code signs that person in. The people are invented. ----

  private val SignIn = Root + "/sso"
  private def text(value: String): Json = Json.fromString(value)
  private def person(id: String,team: String): Json = Json.obj("id" -> text(id),"scope" -> text("people.example.org"),"subject" -> text("subject-of-" + id),
    "login" -> text(id),"name" -> text("Person " + id),"asserted" -> Json.obj("team" -> Json.arr(text(team))))
  /** `people`: stan is admitted by a rule, gail is for review by a rule, lee is named by no rule; `off` is switched off. */
  private def block(origin: Option[String]): SignInConfig = SignInConfig(origin,7,"deny","shown",Vector(
      ProviderConfig("people","dummy",true,"People",Json.obj("people" -> Json.arr(person("stan","staff"),person("gail","guests"),person("lee","leavers")))),
      ProviderConfig("off","dummy",false,"Switched off",Json.obj("people" -> Json.arr(person("nobody","staff"))))),
    Vector(RuleConfig("staff","people",false,Vector("team" -> Vector("staff")),None,"admit"),
      RuleConfig("guests","people",false,Vector("team" -> Vector("guests")),None,"review")))
  /** Imperative accounts with the block of provider sign-in. */
  private def signingIn(f: BackendFixture,origin: Option[String] = None): Config => Config = c =>
    val on = imperative(f)(c)
    on.copy(accounts=on.accounts.map(_.copy(sso=Some(block(origin)))))
  /** A registry of a mock world: the kinds of a production command and the kind `dummy`. */
  private def providers(body: SignInProviders[CheckedIO] => Unit): Unit = AccountFixture.mockProviders(body)
  /** The adapter of a service whose accounts were loaded over `registry`, as a start loads them, and whose graph has
    * that registry. */
  private def signInApp(f: BackendFixture,registry: SignInProviders[CheckedIO],adjust: Config => Config): Http =
    val config = adjust(f.config.copy(apiOrigin=ApiOrigin.parse(Origin),port=47329))
    val auth = new Auth(config.users,config.accounts,DigestReader.Bounded,registry,config.origins)
    val search = SearchFixture.query(f.backend.stores(config).search,f.lease,config,auth,f.clock,new SearchProjection(config),None)
    AccountFixture.http(config,f.artifacts,BackendFixture.catalogue(f.artifacts,config.limits,f.clock),auth,f.clock,search,AccountFixture.accounts(f.metadata,auth),
      f.metadata,gate,ponygirls.auth.UnitsOpen.hasher(FastPasswordHasher),BackendFixture.unmeasured,registry)
  private def signInCase(body: (BackendFixture,SignInProviders[CheckedIO]) => IO[Unit]): Unit = providers(registry => run(f => body(f,registry)))
  /** An accepted start: the flow cookie as a browser returns it, and the state the provider is to return. */
  private final case class Started(flow: String,state: String)
  private def startRequest(provider: String,host: String,origin: String): Request[IO] =
    json(Request[IO](Method.POST,Uri.unsafeFromString(s"$SignIn/$provider/start")).putHeaders(Header.Raw(CIString("Host"),host),Header.Raw(CIString("Origin"),origin)),
      """{"returnTo":"/"}""")
  /** A start at the origin `origin` of the host `host`, which must be accepted and send the browser to that origin's
    * own callback. */
  private def started(h: Http,provider: String,host: String = "127.0.0.1:47329",origin: String = Origin): IO[Started] =
    answer(h,startRequest(provider,host,origin)).map { (status,body,response) =>
      assertEquals(status,200,"the start")
      val location = CurrentWire.parse(body).hcursor.get[String]("location").toOption.get
      assert(location.startsWith(s"$origin$SignIn/$provider/callback?"),"the kind dummy sends the browser to the provider's own callback at the sign-in origin")
      Started(value(setCookies(response).head),location.split("state=",2)(1).takeWhile(_ != '&'))
    }
  /** What a browser sends with a navigation that another site started: no `Origin`, no session cookie, nothing that
    * proves the same origin. */
  private def navigation(path: String,host: String = "127.0.0.1:47329"): Request[IO] =
    Request[IO](Method.GET,Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString("Host"),host),Header.Raw(CIString("Sec-Fetch-Site"),"cross-site"))
  /** The callback that signs the person `id` in, as the provider's site sends the browser to it. */
  private def returning(provider: String,start: Started,id: String,host: String = "127.0.0.1:47329"): Request[IO] =
    withCookie(navigation(s"$SignIn/$provider/callback?code=$id&state=${start.state}",host),start.flow)
  private def sentTo(r: Response[IO]): List[String] = headerValues(r,"Location")
  /** The names of the cookies an answer sets: a failure's text holds no value of one. */
  private def cookiesSet(r: Response[IO]): List[String] = setCookies(r).map(_.takeWhile(_ != '='))
  private def sessionOf(r: Response[IO],name: String = "manure-dev"): Option[String] = setCookies(r).find(_.startsWith(name + "=")).map(value)

  private val Https = "https://127.0.0.1:47329"
  /** A request as the trusted proxy hands on one that it received over HTTPS. */
  private def secure(r: Request[IO]): Request[IO] =
    val proxy = Request.Connection(SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(47329).get),
      SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(50000).get),false)
    r.withAttribute(Request.Keys.ConnectionInfo,proxy).putHeaders(Header.Raw(CIString("X-Forwarded-Proto"),"https"))
  /** Provider sign-in in a service of the one origin [[Https]], whose session cookie is `__Host-manure`. */
  private def overHttps(f: BackendFixture): Config => Config = c => signingIn(f)(c).copy(loopbackDev=false,apiOrigin=ApiOrigin.parse(Https))

  test("provider sign-in from the start to the service's own routes: the callback arrives as a navigation of another site and sets the session beside the cleared flow cookie; the account it made is read, issues a token that the API takes, revokes it and signs out") {
    signInCase { (f,registry) =>
      val h = signInApp(f,registry,signingIn(f))
      for
        begun <- answer(h,startRequest("people","127.0.0.1:47329",Origin))
        start <- started(h,"people")
        done <- h.app.run(returning("people",start,"stan"))
        cookie = sessionOf(done).getOrElse(fail("the callback set no session cookie"))
        read <- answer(h,withCookie(request(Method.GET,Root),cookie))
        issued <- answer(h,actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),"""{"name":"made","scopes":["api"]}"""),cookie),"stan"))
        token = CurrentWire.parse(issued._2).hcursor
        secret = token.get[String]("secret").toOption.get
        who <- answer(h,command(wire.Command.Whoami(),Some(secret)))
        revoked <- answer(h,actor(withCookie(json(request(Method.POST,s"$Root/tokens/${token.downField("token").get[String]("id").toOption.get}/revoke",None,Some(Origin)),"{}"),cookie),"stan"))
        after <- answer(h,command(wire.Command.Whoami(),Some(secret)))
        out <- answer(h,actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),"stan"))
        gone <- answer(h,withCookie(request(Method.GET,Root),cookie))
        _ <- IO {
          assertEquals(setCookies(begun._3).map(_.dropWhile(_ != ';')),List("; Path=/; HttpOnly; SameSite=Lax; Max-Age=600"),"the flow cookie of a start")
          assert(setCookies(begun._3).head.startsWith("manure-dev-sso="),"the flow cookie is named after the session cookie of the request's class")
          assertEquals((done.status.code,sentTo(done)),(303,List("/#account-sso=ok&provider=people&user=stan")))
          assert(setCookies(done).toSet == Set(cookie + Renewed,"manure-dev-sso=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0"),
            "the callback did not set the session cookie beside the cleared flow cookie")
          assertEquals(cookiesSet(done).size,2)
          assertEquals((read._1,CurrentWire.parse(read._2).hcursor.downField("user").get[String]("id").toOption),(200,Some("stan")))
          assertEquals((issued._1,who._1,revoked._1,after._1,out._1,gone._1),(200,200,200,401,200,401))
          assertEquals(CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(who._2)).result.asInstanceOf[wire.Result.Identity].principal.userId,"stan")
        }
      yield ()
    }
  }

  test("a provider sign-in for review gives no session and leaves an application that the users list shows as waiting; an admitted person's account is listed as admitted, and a person no rule names leaves nothing") {
    signInCase { (f,registry) =>
      val h = signInApp(f,registry,signingIn(f))
      def standings(cookie: String): IO[Map[String,(Option[String],Option[String],Option[String])]] =
        answer(h,withCookie(request(Method.GET,Root + "/admin/users"),cookie)).map { (status,body,_) =>
          assertEquals(status,200)
          CurrentWire.parse(body).hcursor.downField("users").values.toVector.flatten.map(_.hcursor).map(user =>
            user.get[String]("id").toOption.get -> (user.get[String]("status").toOption,user.get[String]("standing").toOption,user.get[String]("credentials").toOption)).toMap
        }
      for
        gail <- started(h,"people").flatMap(start => h.app.run(returning("people",start,"gail")))
        stan <- started(h,"people").flatMap(start => h.app.run(returning("people",start,"stan")))
        lee <- started(h,"people").flatMap(start => h.app.run(returning("people",start,"lee")))
        admin <- signedIn(h,"loginonly")
        listed <- standings(admin)
        approved <- answer(h,actor(withCookie(json(request(Method.POST,Root + "/admin/users/gail/approve",None,Some(Origin)),"{}"),admin),"loginonly"))
        again <- started(h,"people").flatMap(start => h.app.run(returning("people",start,"gail")))
        _ <- IO {
          assertEquals((sentTo(gail),sessionOf(gail).nonEmpty),(List("/#account-sso=pending&provider=people&user=gail"),false))
          assertEquals((sentTo(lee),sessionOf(lee).nonEmpty),(List("/#account-sso=refused&provider=people"),false))
          assert(sessionOf(stan).nonEmpty,"the admitted person got no session")
          assertEquals(listed.get("gail"),Some((Some("pending"),Some("waiting"),Some("none"))))
          assertEquals(listed.get("stan"),Some((Some("active"),Some("admitted"),Some("none"))))
          assertEquals(listed.get("lee"),None)
          assertEquals((approved._1,sentTo(again),sessionOf(again).nonEmpty),(200,List("/#account-sso=ok&provider=people&user=gail"),true))
        }
      yield ()
    }
  }

  test("a start is accepted at the sign-in origin alone: from another origin of the service it is forbidden before it counts against the client's window, and the callback at that origin is not found") {
    val Second = "http://second.example.org:47329"
    def twoOrigins(f: BackendFixture,signInOrigin: Option[String]): Config => Config =
      c => signingIn(f,signInOrigin)(c).copy(loopbackDev=false,allowInsecureHttp=true,allowedApiOrigins=Vector(ApiOrigin.parse(Second)))
    signInCase { (f,registry) =>
      val first = signInApp(f,registry,twoOrigins(f,None))
      val second = signInApp(f,registry,twoOrigins(f,Some(Second)))
      def refusedStart(h: Http,host: String,origin: String): IO[(Int,String,List[String])] =
        answer(h,startRequest("people",host,origin)).map((status,body,response) => (status,body,cookiesSet(response)))
      val forbidden = (403,failure("forbidden"),List.empty[String])
      for
        // More refused starts than a client's window holds: had one of them been counted, the start after them would wait.
        elsewhere <- (1 to 31).toVector.traverse(_ => refusedStart(first,"second.example.org:47329",Second))
        start <- started(first,"people")
        astray <- answer(first,returning("people",start,"stan","second.example.org:47329"))
        home <- first.app.run(returning("people",start,"stan"))
        // The same two requests against a service whose block names the other origin: what was accepted is refused.
        swapped <- refusedStart(second,"127.0.0.1:47329",Origin)
        other <- started(second,"people","second.example.org:47329",Second)
        strayed <- answer(second,returning("people",other,"stan"))
        landed <- second.app.run(returning("people",other,"stan","second.example.org:47329"))
        _ <- IO {
          assertEquals(elsewhere.distinct,Vector(forbidden))
          assertEquals((astray._1,astray._2,cookiesSet(astray._3)),(404,failure("not-found"),Nil))
          assertEquals((sentTo(home),sessionOf(home,"manure-http").nonEmpty),(List("/#account-sso=ok&provider=people&user=stan"),true))
          assertEquals(swapped,forbidden)
          assertEquals((strayed._1,strayed._2,cookiesSet(strayed._3)),(404,failure("not-found"),Nil))
          assertEquals((sentTo(landed),sessionOf(landed,"manure-http").nonEmpty),(List("/#account-sso=ok&provider=people&user=stan"),true))
        }
      yield ()
    }
  }

  test("the callback's boundary: it asks for no Origin, no proof of the same origin and no session; what it refuses it answers without a cookie, and every answer of the route keeps its address from caches and referrers; a refused request leaves the flow to its person") {
    signInCase { (f,registry) =>
      val h = signInApp(f,registry,signingIn(f))
      val content = signInApp(f,registry,c => signingIn(f)(c).copy(contentMode="subdomain",contentSuffix="localhost"))
      val without = app(f,imperative(f))
      def more(r: Request[IO],name: String,header: String): Request[IO] = r.withHeaders(org.http4s.Headers(r.headers.headers :+ Header.Raw(CIString(name),header)))
      /** The status and the body of an answer that set no cookie, sent the browser nowhere and keeps the address to
        * itself. */
      def refused(service: Http,r: Request[IO]): IO[(Int,String)] = answer(service,r).map { (status,body,response) =>
        assertEquals((headerValues(response,"Cache-Control"),headerValues(response,"Referrer-Policy"),cookiesSet(response),sentTo(response)),
          (List("no-store"),List("no-referrer"),Nil,Nil),s"the answer $status")
        (status,body)
      }
      val invalid = (400,failure("invalid"))
      val notFound = (404,failure("not-found"))
      for
        start <- started(h,"people")
        own = returning("people",start,"stan")
        state = "state=" + start.state
        queries = Vector("code twice" -> s"code=stan&code=stan&$state","state twice" -> s"code=stan&$state&$state","error twice" -> s"code=stan&$state&error=a&error=b",
          "iss twice" -> s"code=stan&$state&iss=a&iss=b","a code beyond its bound" -> s"code=${"c" * 4097}&$state","a state of another form" -> "code=stan&state=not-a-state")
        _ <- Vector(
          "a second Sec-Fetch-Site" -> (more(own,"Sec-Fetch-Site","same-origin"),invalid),
          "the Origin of another site" -> (more(own,"Origin","https://elsewhere.example.org"),(403,failure("forbidden"))),
          "a bearer credential" -> (more(own,"Authorization","Bearer " + f.token),invalid),
          "a body" -> (json(own,"{}"),invalid),
          "two session cookies" -> (withCookie(navigation(own.uri.renderString),s"${start.flow}; manure-dev=${Secrets.generate()}; manure-dev=${Secrets.generate()}"),invalid),
          "two flow cookies" -> (withCookie(navigation(own.uri.renderString),s"${start.flow}; ${start.flow}"),invalid),
          "a host that is not the service's" -> (returning("people",start,"stan","elsewhere.example.org:47329"),invalid),
          "a provider that is switched off" -> (returning("off",start,"nobody"),notFound),
          "a provider that is not configured" -> (returning("nobody",start,"stan"),notFound),
          "a segment that is no provider's name" -> (returning("People",start,"stan"),notFound)).traverse_ { case (name,(asked,expected)) =>
            refused(h,asked).map(seen => assertEquals(seen,expected,name))
          }
        _ <- queries.traverse_((name,query) => refused(h,withCookie(navigation(s"$SignIn/people/callback?$query"),start.flow)).map(seen => assertEquals(seen,invalid,name)))
        // On a content host there is no account plane, and the routes of content answer; without the block there is
        // no such route.
        hosted <- refused(content,returning("people",start,"stan","0123456789abcdef0123456789abcdef.localhost:47329")).map(_._1)
        absent <- refused(without,returning("people",start,"stan"))
        // A POST is not the callback: it is a request of the plane, which takes no query.
        posted <- refused(h,more(json(request(Method.POST,own.uri.renderString,None,Some(Origin)),"{}"),"Cookie",start.flow))
        // None of these was the person's callback: the flow is still theirs.
        done <- h.app.run(own)
        _ <- IO {
          assertEquals((hosted,absent,posted),(404,notFound,invalid))
          assertEquals((done.status.code,sentTo(done),headerValues(done,"Cache-Control"),headerValues(done,"Referrer-Policy"),sessionOf(done).nonEmpty),
            (303,List("/#account-sso=ok&provider=people&user=stan"),List("no-store"),List("no-referrer"),true))
        }
      yield ()
    }
  }

  test("a callback that ends signed in ends the session its browser presented under the cookie of the request's class, and no session presented under the other class's name") {
    signInCase { (f,registry) =>
      val h = signInApp(f,registry,overHttps(f))
      /** The secret of the session that a sign-in's answer set. */
      def secretOf(r: Response[IO]): String = sessionOf(r,"__Host-manure").getOrElse(fail("no session cookie of the secure class")).stripPrefix("__Host-manure=")
      def start: IO[Started] = h.app.run(secure(startRequest("people","127.0.0.1:47329",Https))).flatMap { begun =>
        begun.as[String].map(body => Started(value(setCookies(begun).head),
          CurrentWire.parse(body).hcursor.get[String]("location").toOption.get.split("state=",2)(1).takeWhile(_ != '&')))
      }
      def reads(secret: String): IO[(Int,Option[String])] = answer(h,secure(withCookie(request(Method.GET,Root),"__Host-manure=" + secret))).map { (status,body,_) =>
        (status,Option.when(status == 200)(CurrentWire.parse(body).hcursor.downField("user").get[String]("id").toOption).flatten)
      }
      for
        own <- start.flatMap(begun => h.app.run(secure(returning("people",begun,"stan")))).map(secretOf)
        other <- h.app.run(secure(json(request(Method.POST,Root + "/login",None,Some(Https)),"""{"login":"loginonly","password":"fixture-password"}"""))).map(secretOf)
        before <- (reads(own),reads(other)).tupled
        again <- start
        // A browser at the HTTPS origin also sends the cookie that a plain-HTTP origin of the same host set. Here it
        // holds another live session: the one the answer replaces is the one of the cookie the answer sets.
        done <- h.app.run(secure(withCookie(navigation(s"$SignIn/people/callback?code=stan&state=${again.state}"),
          s"${again.flow}; __Host-manure=$own; manure-http=$other")))
        made = secretOf(done)
        after <- (reads(own),reads(other),reads(made)).tupled
        _ <- IO {
          assertEquals(before,((200,Some("stan")),(200,Some("loginonly"))))
          assertEquals(sentTo(done),List("/#account-sso=ok&provider=people&user=stan"))
          assert(made != own,"the callback set the presented session again")
          assertEquals(after,((401,None),(200,Some("loginonly")),(200,Some("stan"))))
        }
      yield ()
    }
  }

  test("a callback that the rules refuse leaves the session its browser presented, and sets or clears no session cookie") {
    signInCase { (f,registry) =>
      val h = signInApp(f,registry,signingIn(f))
      for
        cookie <- started(h,"people").flatMap(start => h.app.run(returning("people",start,"stan"))).map(sessionOf(_).getOrElse(fail("no session")))
        start <- started(h,"people")
        refused <- h.app.run(withCookie(navigation(s"$SignIn/people/callback?code=lee&state=${start.state}"),s"${start.flow}; $cookie"))
        read <- answer(h,withCookie(request(Method.GET,Root),cookie))
        _ <- IO {
          assertEquals((sentTo(refused),cookiesSet(refused)),(List("/#account-sso=refused&provider=people"),List("manure-dev-sso")))
          assertEquals((read._1,CurrentWire.parse(read._2).hcursor.downField("user").get[String]("id").toOption),(200,Some("stan")))
        }
      yield ()
    }
  }

  test("on an HTTPS origin the flow cookie is __Host-manure-sso with Secure, set by the start and cleared by the callback beside the session cookie of that class") {
    signInCase { (f,registry) =>
      val h = signInApp(f,registry,overHttps(f))
      for
        begun <- h.app.run(secure(startRequest("people","127.0.0.1:47329",Https)))
        location <- begun.as[String].map(body => CurrentWire.parse(body).hcursor.get[String]("location").toOption.get)
        flow = setCookies(begun)
        done <- h.app.run(secure(withCookie(navigation(location.stripPrefix(Https)),value(flow.head))))
        _ <- IO {
          assertEquals(flow.map(cookie => (cookie.startsWith("__Host-manure-sso="),cookie.dropWhile(_ != ';'))),List((true,"; Path=/; HttpOnly; SameSite=Lax; Max-Age=600; Secure")))
          assert(location.startsWith(s"$Https$SignIn/people/callback?"),"the redirect address is of the sign-in origin")
          val session = sessionOf(done,"__Host-manure").getOrElse(fail("no session cookie of the secure class"))
          assert(setCookies(done).toSet == Set(session + "; Path=/; HttpOnly; SameSite=Strict; Secure; Max-Age=34560000",
            "__Host-manure-sso=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0; Secure"),"the callback did not set the session cookie of the secure class beside the cleared flow cookie")
        }
      yield ()
    }
  }

  test("the sign-in methods are read by an administrator, with each provider's redirect address at the sign-in origin, and by nobody else") {
    signInCase { (f,registry) =>
      val h = signInApp(f,registry,signingIn(f))
      for
        stan <- started(h,"people").flatMap(start => h.app.run(returning("people",start,"stan"))).map(sessionOf(_).get)
        admin <- signedIn(h,"loginonly")
        out <- answer(h,request(Method.GET,Root + "/admin/sign-in"))
        member <- answer(h,withCookie(request(Method.GET,Root + "/admin/sign-in"),stan))
        read <- answer(h,withCookie(request(Method.GET,Root + "/admin/sign-in"),admin))
        _ <- IO {
          assertEquals((out._1,member._1,read._1),(401,403,200))
          assertEquals(CurrentWire.parse(read._2).hcursor.downField("providers").values.toVector.flatten.map(_.hcursor.get[String]("redirect").toOption),
            Vector(Some(s"$Origin$SignIn/people/callback"),Some(s"$Origin$SignIn/off/callback")))
        }
      yield ()
    }
  }

  // ---- The accounts that nobody can sign in to, at a start. The declared users alice, bob and carol are people of
  // the provider `corp` too, and signed in there before configuration assigned their identities to them: the names
  // the account library derived for their accounts had to avoid the declared ones. The people are invented. ----

  /** A person whom a rule admits and whose provider reports the name of `of`. */
  private def namesake(id: String,of: String): Json = person(id,"staff").mapObject(_.add("login",text(of)))
  /** `corp`: alice and bob are for review by a rule, carol is admitted by a rule, and so is erin, bob's namesake. */
  private val corp = SignInConfig(None,7,"deny","shown",
    Vector(ProviderConfig("corp","dummy",true,"Corp",Json.obj("people" -> Json.arr(person("alice","guests"),person("bob","guests"),person("carol","staff"),
      namesake("erin","bob"))))),
    Vector(RuleConfig("staff","corp",false,Vector("team" -> Vector("staff")),None,"admit"),RuleConfig("guests","corp",false,Vector("team" -> Vector("guests")),None,"review")))
  /** Imperative accounts with `corp` as `block` has it, and the declared users alice, bob and carol, each with a
    * password; those in `assigned` have their identity of `corp` assigned to them. */
  private def declaring(f: BackendFixture,assigned: Set[String],block: SignInConfig = corp): Config => Config = c =>
    val on = imperative(f)(c)
    val people = Vector("alice","bob","carol").map(id => UserConfig(id,"human",Vector.empty,id,login=Some(id),passwordHashFile=Some(ownerFile(f)),
      identities=if assigned(id) then Vector(UserIdentity("corp",IdentityConfig(None,"subject-of-" + id))) else Vector.empty))
    on.copy(users=on.users ++ people,accounts=on.accounts.map(_.copy(sso=Some(block))))
  /** A service over the fixture's store, as a start with `adjust`'s configuration builds it over `registry`: the
    * account service, which a start initializes, and the adapter, of one graph; and the artifacts, which judge a
    * grant by the directory of that configuration. */
  private final case class Served(accounts: Accounts,http: Http,artifacts: Artifacts)
  private def served(f: BackendFixture,registry: SignInProviders[CheckedIO],adjust: Config => Config): IO[Served] = Gate.single.map { exclusion =>
    val config = adjust(f.config.copy(apiOrigin=ApiOrigin.parse(Origin),port=47329))
    val auth = new Auth(config.users,config.accounts,DigestReader.Bounded,registry,config.origins)
    val artifacts = TestArtifacts(f.metadata,f.payloads,config.limits,f.clock,auth,f.lease,exclusion,f.faults,LaterParts.classified)
    val search = SearchFixture.query(f.backend.stores(config).search,f.lease,config,auth,f.clock,new SearchProjection(config),None)
    val service = AccountFixture.service(config,artifacts,BackendFixture.catalogue(artifacts,config.limits,f.clock),auth,f.clock,search,
      f.metadata,gate,ponygirls.auth.UnitsOpen.hasher(FastPasswordHasher),BackendFixture.unmeasured,registry)
    Served(service.accounts,service.http,artifacts)
  }
  /** `work`, and the account events the service wrote to its standard output while it ran: the fields of each line,
    * in the order of the lines. */
  private def writing[A](work: IO[A]): IO[(A,Vector[Map[String,String]])] =
    val captured = new java.io.ByteArrayOutputStream()
    val capture = new java.io.PrintStream(captured,true,"UTF-8")
    val original = System.out
    IO(System.setOut(capture)).bracket(_ => work)(_ => IO(System.setOut(original))).map { result =>
      (result,captured.toString("UTF-8").linesIterator.filter(_.startsWith("MANURE_ACCOUNT_EVENT ")).toVector.map { line =>
        CurrentWire.parse(line.stripPrefix("MANURE_ACCOUNT_EVENT ")).as[Map[String,String]].fold(throw _,identity)
      })
    }
  /** A provider sign-in of the person `id` of `corp`. */
  private def arriving(h: Http,id: String): IO[Response[IO]] = started(h,"corp").flatMap(start => h.app.run(returning("corp",start,id)))
  private def issuing(h: Http,cookie: String,user: String): IO[(Int,String)] =
    answer(h,actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),"""{"name":"kept","scopes":["api"]}"""),cookie),user)).map { (status,body,_) =>
      (status,CurrentWire.parse(body).hcursor.get[String]("secret").toOption.getOrElse(fail("no token was issued")))
    }
  /** What the deletion of the account `id` answers the administrator of `cookie`, by its status and the code of its
    * error, and the account events it wrote. */
  private def deleting(h: Http,cookie: String,id: String): IO[((Int,Option[String]),Vector[Map[String,String]])] =
    writing(answer(h,actor(withCookie(json(request(Method.POST,s"$Root/admin/users/$id/delete",None,Some(Origin)),"{}"),cookie),"loginonly")).map { (status,body,_) =>
      (status,CurrentWire.parse(body).hcursor.downField("error").get[String]("code").toOption)
    })
  /** What the service's own routes answer a session's cookie, at the account read, and a token, at the API. */
  private def taken(h: Http,cookie: String,token: String): IO[(Int,Int)] =
    (answer(h,withCookie(request(Method.GET,Root),cookie)).map(_._1),answer(h,command(wire.Command.Whoami(),Some(token))).map(_._1)).tupled

  test("a start on a store that holds an application and an approved account that nobody signed in to, of identities that configuration now assigns to declared users, and an account in use of a third: before any request of an administrator the application is gone, the two accounts are disabled and the third's session and token are refused at the service's routes, and the start wrote one account event for each of the three, with the account and its declared user; the users list then shows the two accounts as superseded and not for deleting, a deletion of the one that nobody signed in to is forbidden and writes nothing, and its name is given to nobody else") {
    signInCase { (f,registry) => for
      before <- served(f,registry,declaring(f,Set.empty))
      // alice applies. bob applies, is approved, and does not sign in again. carol is admitted, and issues a token.
      alice <- arriving(before.http,"alice")
      bob <- arriving(before.http,"bob")
      carol <- arriving(before.http,"carol")
      cookie = sessionOf(carol).getOrElse(fail("the admitted person got no session"))
      admin <- signedIn(before.http,"loginonly")
      approved <- answer(before.http,actor(withCookie(json(request(Method.POST,Root + "/admin/users/bob-2/approve",None,Some(Origin)),"""{"distinctFrom":"bob"}"""),admin),"loginonly"))
      (issued,token) <- issuing(before.http,cookie,"carol-2")
      held <- taken(before.http,cookie,token)
      // The start of a service whose configuration assigns the three identities.
      after <- served(f,registry,declaring(f,Set("alice","bob","carol")))
      (_,events) <- writing(after.accounts.initialize())
      ended <- taken(after.http,cookie,token)
      // Only now an administrator asks.
      asking <- signedIn(after.http,"loginonly")
      ((status,body,_),later) <- writing(answer(after.http,withCookie(request(Method.GET,Root + "/admin/users"),asking)))
      (refused,told) <- deleting(after.http,asking,"bob-2")
      erin <- arriving(after.http,"erin")
      _ <- IO {
        def superseded(account: String,outcome: String,declared: String): Map[String,String] = Map("event" -> "account.sso.superseded","target" -> account,
          "outcome" -> outcome,"clientAddress" -> "installation","provider" -> "corp","declared" -> declared)
        assertEquals((sentTo(alice),sentTo(bob)),(List("/#account-sso=pending&provider=corp&user=alice-2"),List("/#account-sso=pending&provider=corp&user=bob-2")))
        assertEquals((approved._1,issued,held),(200,200,(200,200)))
        assertEquals((ended,events),((401,401),Vector(superseded("alice-2","deleted","alice"),superseded("bob-2","disabled","bob"),superseded("carol-2","disabled","carol"))),
          "after the start: (the session's account read, the token's Whoami), and the events the start wrote")
        val listed = CurrentWire.parse(body).hcursor.downField("users").values.toVector.flatten.map(_.hcursor).map(user => user.get[String]("id").toOption.get ->
          (user.get[String]("status").toOption,user.downField("superseded").get[String]("by").toOption,user.get[Boolean]("deletable").toOption)).toMap
        assertEquals((status,listed.get("alice-2"),listed.get("bob-2"),listed.get("carol-2")),
          (200,None,Some((Some("disabled"),Some("bob"),Some(false))),Some((Some("disabled"),Some("carol"),Some(false)))),
          "the list's status, and the three as listed: (status, superseded by, for deleting)")
        assertEquals(later,Vector.empty,"the events of the list's reply: the start left nothing to end")
        assertEquals((refused,told),((403,Some("forbidden")),Vector.empty),"the deletion of bob-2: (status, the code of its error), and the events it wrote")
        assertEquals(sentTo(erin),List("/#account-sso=ok&provider=corp&user=bob-3"),"where the first sign-in of bob's namesake is sent")
      }
    yield () }
  }

  test("a start that supersedes an account ends its session and its token where they are kept, under the owner keys: with the assignment taken back and the account enabled again neither is taken, and the token is listed as revoked; a grant that the session made is refused from the start on") {
    signInCase { (f,registry) =>
      def word[A](asked: IO[A]): IO[String] = asked.attempt.map(_.fold({ case refused: DomainError => refused.code; case other => throw other },_ => "honoured"))
      for
        before <- served(f,registry,declaring(f,Set.empty))
        carol <- arriving(before.http,"carol")
        cookie = sessionOf(carol).getOrElse(fail("the admitted person got no session"))
        (_,token) <- issuing(before.http,cookie,"carol-2")
        session <- before.accounts.browser(cookie.stripPrefix("manure-dev=")).map(_.getOrElse(fail("the session is not live")))
        // An artifact of the fixture's owner, and two grants of it that the session made: one waits, one was redeemed.
        initialized <- f.artifacts.init(f.identity,InitUpload("superseded",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
        id = initialized.artifact.id
        _ <- f.artifacts.finish(f.identity,id)
        pending <- before.artifacts.createGrant(session,id)
        handoff <- before.artifacts.createGrant(session,id)
        (content,_) <- before.artifacts.redeem(id,handoff)
        honoured <- word(before.artifacts.contentInfo(id,Some(content),None,None))
        // What a service answers the grant that waits, at its redemption, and the content grant.
        grants = (artifacts: Artifacts) => (word(artifacts.redeem(id,pending)),word(artifacts.contentInfo(id,Some(content),None,None))).tupled
        after <- served(f,registry,declaring(f,Set("carol")))
        _ <- after.accounts.initialize()
        ended <- (taken(after.http,cookie,token),grants(after.artifacts)).tupled
        // The assignment is taken back, and an administrator enables the account: carol signs in to it again.
        undone <- served(f,registry,declaring(f,Set.empty))
        _ <- undone.accounts.initialize()
        admin <- signedIn(undone.http,"loginonly")
        enabled <- answer(undone.http,actor(withCookie(json(request(Method.POST,Root + "/admin/users/carol-2/enabled",None,Some(Origin)),"""{"enabled":true}"""),admin),"loginonly"))
        back <- arriving(undone.http,"carol")
        again = sessionOf(back).getOrElse(fail("the enabled account got no session"))
        read <- answer(undone.http,withCookie(request(Method.GET,Root),again))
        still <- (taken(undone.http,cookie,token),grants(undone.artifacts)).tupled
        _ <- IO {
          val refused = ((401,401),("grant-invalid","grant-required"))
          assertEquals(honoured,"honoured","the content grant before the start")
          assertEquals(ended,refused,"after the start: (the session's account read, the token's Whoami), (the grant that waits, the content grant)")
          assertEquals((enabled._1,sentTo(back)),(200,List("/#account-sso=ok&provider=corp&user=carol-2")))
          assertEquals(CurrentWire.parse(read._2).hcursor.downField("tokens").values.toVector.flatten.map(_.hcursor.get[Boolean]("revoked").toOption),Vector(Some(true)),
            "the tokens the account read lists, each by whether it is revoked")
          assertEquals(still,refused,"with the account enabled again")
        }
      yield ()
    }
  }

  /** `corp` where alice is admitted as carol is, and so is dave, carol's namesake. */
  private val namesakes = corp.copy(providers=Vector(ProviderConfig("corp","dummy",true,"Corp",Json.obj("people" -> Json.arr(
    person("alice","staff"),person("bob","guests"),person("carol","staff"),namesake("dave","carol"))))))
  /** A command of the management API as a browser sends it with a session's cookie. */
  private def bySession(c: wire.Command,cookie: String): Request[IO] = withCookie(command(c,None),cookie).putHeaders(Header.Raw(CIString("Origin"),Origin))

  test("a start disables an account of an identity that configuration now assigns to a declared user, and does not delete it, where the service keeps the account's id as the author of an edit, though the account holds no session and no token: the start's event says disabled, the users list shows the account as superseded and not for deleting, and the next person whose provider reports the same name is given another; an account that only signed in and out is disabled at the same start as well, and a deletion of either is forbidden and writes nothing") {
    signInCase { (f,registry) =>
      /** What the sign-out of `user` answers, and the account read its cookie is answered then. */
      def leaving(h: Http,cookie: String,user: String): IO[(Int,Int)] =
        answer(h,actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),user)).map(_._1)
          .product(answer(h,withCookie(request(Method.GET,Root),cookie)).map(_._1))
      for
        before <- served(f,registry,declaring(f,Set.empty,namesakes))
        // An artifact of the fixture's owner, open for editing, with an edit of the owner's.
        initialized <- f.artifacts.init(f.identity,InitUpload("edited",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
        id = initialized.artifact.id
        _ <- f.artifacts.finish(f.identity,id)
        _ <- f.artifacts.setEditable(f.identity,id,true)
        _ <- f.artifacts.putValues(f.identity,id,ValueChange(Vector(ValueEntry("k","1")),Vector.empty))
        // carol signs in, edits the artifact and signs out. alice signs in and out.
        carol <- arriving(before.http,"carol")
        cookie = sessionOf(carol).getOrElse(fail("the admitted person got no session"))
        edited <- answer(before.http,bySession(wire.Command.PutValues(id,wire.ValueChange(List(wire.ValueEntry("k","2")),Nil)),cookie))
        left <- leaving(before.http,cookie,"carol-2")
        alice <- arriving(before.http,"alice")
        other <- leaving(before.http,sessionOf(alice).getOrElse(fail("the admitted person got no session")),"alice-2")
        (edits,_) <- f.artifacts.edits(f.identity,id,None,10)
        // The start of a service whose configuration assigns the two identities.
        after <- served(f,registry,declaring(f,Set("alice","carol"),namesakes))
        (_,events) <- writing(after.accounts.initialize())
        admin <- signedIn(after.http,"loginonly")
        (status,body,_) <- answer(after.http,withCookie(request(Method.GET,Root + "/admin/users"),admin))
        deletions <- Vector("alice-2","carol-2").traverse(deleting(after.http,admin,_))
        dave <- arriving(after.http,"dave")
        _ <- IO {
          def superseded(account: String,outcome: String,declared: String): Map[String,String] = Map("event" -> "account.sso.superseded","target" -> account,
            "outcome" -> outcome,"clientAddress" -> "installation","provider" -> "corp","declared" -> declared)
          assertEquals((sentTo(carol),sentTo(alice)),(List("/#account-sso=ok&provider=corp&user=carol-2"),List("/#account-sso=ok&provider=corp&user=alice-2")))
          assertEquals((edited._1,left,other),(200,(200,401),(200,401)),"carol's edit, and of each of the two: (the sign-out, the account read after it)")
          assertEquals(edits.map(edit => edit.revision -> edit.author),Vector(2L -> Some("carol-2"),1L -> Some(f.identity.userId)),"the edits the store keeps, each with its author")
          val listed = CurrentWire.parse(body).hcursor.downField("users").values.toVector.flatten.map(_.hcursor).map(user => user.get[String]("id").toOption.get ->
            (user.get[String]("status").toOption,user.downField("superseded").get[String]("by").toOption,user.get[Boolean]("deletable").toOption)).toMap
          assertEquals((events,status,listed.get("alice-2"),listed.get("carol-2"),sentTo(dave)),
            (Vector(superseded("alice-2","disabled","alice"),superseded("carol-2","disabled","carol")),200,Some((Some("disabled"),Some("alice"),Some(false))),
              Some((Some("disabled"),Some("carol"),Some(false))),List("/#account-sso=ok&provider=corp&user=carol-3")),
            "the events the start wrote; the list's status; alice-2 and carol-2 as listed: (status, superseded by, for deleting); where dave's first sign-in is sent")
          assertEquals(deletions,Vector.fill(2)(((403,Option("forbidden")),Vector.empty[Map[String,String]])),
            "the deletion of alice-2 and of carol-2, each: (status, the code of its error), and the events it wrote")
        }
      yield ()
    }
  }

final class AccountHttpMemorySuite extends AccountHttpContract(MemoryLeg)

/** PostgreSQL only, beyond the contract: these cases need the JDBC statement recorder, which sees the statements a
  * request sends, each commit, and the acquisition of the metadata lock at which a transaction can be held.
  */
final class AccountHttpPostgresSuite extends AccountHttpContract(PostgresLeg):
  /** What a recorded PostgreSQL connection did, in order. */
  private enum Recorded:
    case Sql(text: String)
    case Committed
  /** Records the SQL text of every statement the PostgreSQL connections it opens prepare or execute (Haystack's
    * `HttpAccountReadsTest` does the same) and each commit that succeeded, after which it runs `committed`. An armed lock
    * gate holds the `nth` acquisition of Manure's metadata lock, on the connection's thread before the lock statement is
    * prepared, until released; no clock is involved. */
  private final class StatementRecorder extends Driver:
    private val postgres = new org.postgresql.Driver
    val statements = new ConcurrentLinkedQueue[String]
    val events = new ConcurrentLinkedQueue[Recorded]
    @volatile var committed: () => Unit = () => ()
    private val lockArmed = new AtomicReference[Option[(Int,CompletableFuture[Unit],CountDownLatch)]](None)
    private val acquisitions = new AtomicInteger
    /** Arrival and release of the `nth` acquisition of the metadata lock from now. */
    def armLock(nth: Int): (CompletableFuture[Unit],CountDownLatch) =
      val arrived = new CompletableFuture[Unit]
      val release = new CountDownLatch(1)
      acquisitions.set(0)
      lockArmed.set(Some((nth,arrived,release)))
      (arrived,release)
    private def sql(text: String): Unit =
      statements.add(text)
      events.add(Recorded.Sql(text))
    private def acquiring(text: String): Unit = if text.contains(MetadataLock) then lockArmed.get match
      case Some((nth,arrived,release)) if acquisitions.incrementAndGet() == nth =>
        lockArmed.set(None)
        arrived.complete(())
        release.await()
      case _ => ()
    private def forwarded(target: AnyRef,method: JavaMethod,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,(if args == null then Array.empty[AnyRef] else args)*) catch case failure: InvocationTargetException => throw failure.getCause
    private def proxy[A](kind: Class[A],handler: InvocationHandler): A = kind.cast(Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](kind),handler))
    private def recorded(statement: Statement): Statement = proxy(classOf[Statement],(_,method,args) => {
      if Set("execute","executeQuery","executeUpdate","executeLargeUpdate","addBatch")(method.getName) && args != null && args.nonEmpty then
        args(0) match
          case text: String => sql(text)
          case _ => ()
      forwarded(statement,method,args)
    })
    private def recorded(connection: Connection): Connection = proxy(classOf[Connection],(_,method,args) => {
      if Set("prepareStatement","prepareCall")(method.getName) then
        val text = args(0).asInstanceOf[String]
        sql(text)
        acquiring(text)
      val result = forwarded(connection,method,args)
      if method.getName == "commit" then
        events.add(Recorded.Committed)
        committed()
      result match
        case statement: Statement if method.getName == "createStatement" => recorded(statement)
        case other => other
    })
    def connect(url: String,info: Properties): Connection = Option(postgres.connect(url,info)).map(recorded).orNull
    def acceptsURL(url: String): Boolean = postgres.acceptsURL(url)
    def getPropertyInfo(url: String,info: Properties): Array[java.sql.DriverPropertyInfo] = postgres.getPropertyInfo(url,info)
    def getMajorVersion: Int = postgres.getMajorVersion
    def getMinorVersion: Int = postgres.getMinorVersion
    def jdbcCompliant: Boolean = postgres.jdbcCompliant
    def getParentLogger: java.util.logging.Logger = postgres.getParentLogger
  /** Manure's metadata lock, taken by every metadata transaction. */
  private val MetadataLock = "pg_advisory_xact_lock(714159263)"
  /** The recorder ahead of the registered PostgreSQL driver for `body`, then unregistered. */
  private def recording[A](body: StatementRecorder => A): A =
    val recorder = new StatementRecorder
    val registered = DriverManager.getDrivers.asScala.toVector.filter(_.isInstanceOf[org.postgresql.Driver])
    registered.foreach(DriverManager.deregisterDriver)
    DriverManager.registerDriver(recorder)
    registered.foreach(DriverManager.registerDriver)
    try body(recorder) finally DriverManager.deregisterDriver(recorder)
  private def recorded(body: (BackendFixture,StatementRecorder) => IO[Unit]): Unit = recording(recorder => run(f => body(f,recorder)))

  test("account events are written after their transaction's commit as one MANURE_ACCOUNT_EVENT line each; a wrong password writes none") { recorded { (f,recorder) =>
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    val signup = json(request(Method.POST,Root + "/signup",None,Some(Origin)),
      s"""{"username":"charlie","email":"charlie@example.test","password":"synthetic charlie password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}""")
    val captured = new java.io.ByteArrayOutputStream()
    val capture = new java.io.PrintStream(captured,true,"UTF-8")
    def lines: Vector[String] = captured.synchronized(captured.toString("UTF-8")).linesIterator.filter(_.startsWith("MANURE_ACCOUNT_EVENT ")).toVector
    // The event lines written when each JDBC commit has returned.
    val atCommit = new ConcurrentLinkedQueue[Int]
    val h = app(f,imperative(f))
    val original = System.out
    def capturing[A](work: IO[A]): IO[A] =
      IO { recorder.committed = () => { atCommit.add(lines.size); () }; System.setOut(capture) }
        .bracket(_ => work)(_ => IO { System.setOut(original); recorder.committed = () => () })
    val expected = Vector("""MANURE_ACCOUNT_EVENT {"event":"account.signup","target":"charlie","outcome":"active","clientAddress":"unknown"}""")
    for
      response <- capturing(h.app.run(signup).flatTap(_.body.compile.drain))
      afterSignup = lines
      signupCommits = atCommit.asScala.toVector
      _ <- IO(atCommit.clear())
      wrong <- capturing(login(h,"charlie","not the password").flatTap(_.body.compile.drain))
      _ <- IO {
        assertEquals((response.status.code,wrong.status.code),(200,401))
        assert(signupCommits.nonEmpty && signupCommits.forall(_ == 0),"an event line was written before the sign-up's commit returned")
        assert(afterSignup == expected,"the sign-up did not write exactly its one event line")
        assert(atCommit.asScala.forall(_ == 1),"an event line was written during the wrong password's transaction")
        assert(lines == expected,"a wrong password wrote an event line")
      }
    yield ()
  }}

  test("account-plane sign-out and a replacing sign-in delete the session's content grants in the transaction that ends the session") { recorded { (f,recorder) =>
    val h = app(f)
    def granted(cookie: String): IO[(String,String,String)] = for
      identity <- AccountFixture.accounts(f.metadata,f.auth).browser(cookie.stripPrefix("manure-dev=")).map(_.get)
      initialized <- f.artifacts.init(identity,InitUpload("grants",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      id = initialized.artifact.id
      _ <- f.artifacts.finish(identity,id)
      pending <- f.artifacts.createGrant(identity,id)
      oneTime <- f.artifacts.createGrant(identity,id)
      (grant,_) <- f.artifacts.redeem(id,oneTime)
    yield (id,pending,grant)
    def usable(id: String,grant: String): IO[Boolean] = f.artifacts.contentInfo(id,Some(grant),None,None).attempt.map(_.isRight)
    /** Whether the pending one-time grant's row and the redeemed content grant's row exist. */
    def rows(pending: String,grant: String): IO[(Boolean,Boolean)] = f.metadata.transaction(tx =>
      (tx.oneTime(SecretCodec.sha256(pending)).nonEmpty,tx.content(SecretCodec.sha256(grant)).nonEmpty))
    /** Whether one committed transaction of `work` deleted a session and both kinds of grant rows. */
    def together[A](work: IO[A]): IO[(A,Boolean)] = IO(recorder.events.clear()) *> work.flatMap { result => IO {
      val transactions = recorder.events.asScala.toVector.foldLeft(Vector(Vector.empty[String])) {
        case (done,Recorded.Committed) => done :+ Vector.empty
        case (done,Recorded.Sql(text)) => done.init :+ (done.last :+ text)
      }.init
      (result,transactions.exists(statements => Vector("DELETE FROM ponygirls_account_sessions","DELETE FROM manure.one_time_grants",
        "DELETE FROM manure.content_grants").forall(deletion => statements.exists(_.startsWith(deletion)))))
    }}
    for
      first <- signedIn(h)
      (firstId,firstPending,firstGrant) <- granted(first)
      beforeReplacement <- rows(firstPending,firstGrant)
      (replacing,replacedTogether) <- together(login(h,cookie=Some(first)).flatTap(_.body.compile.drain))
      second = value(setCookies(replacing).head)
      (secondId,secondPending,secondGrant) <- granted(second)
      afterReplacement <- (usable(firstId,firstGrant),usable(secondId,secondGrant)).tupled
      firstRows <- rows(firstPending,firstGrant)
      (logout,logoutTogether) <- together(h.app.run(actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),second),
        f.identity.userId)).flatTap(_.body.compile.drain))
      afterLogout <- usable(secondId,secondGrant)
      secondRows <- rows(secondPending,secondGrant)
      _ <- IO {
        assertEquals(beforeReplacement,(true,true))
        assertEquals((afterReplacement,firstRows,replacedTogether),((false,true),(false,false),true))
        assertEquals((logout.status.code,afterLogout,secondRows,logoutTogether),(200,false,(false,false),true))
      }
    yield ()
  }}

  test("a password hash rotated while a request waits at the metadata lock decides it; one waiting to start does not undo a later rotation") { recorded { (f,recorder) =>
    val file = ownerFile(f)
    def rotate(password: String): IO[Unit] = IO.blocking(Files.writeString(file,Password.hash(password.toCharArray) + "\n")).void
    (for
      (gate,h) <- entryGated(f)
      original <- IO.blocking(Files.readString(file))
      before <- signedIn(h)
      // An account read with the old session waits at the acquisition of the metadata lock; the hash is rotated.
      (arrived,release) <- IO(recorder.armLock(1))
      staleRead <- whileRunning(h,withCookie(request(Method.GET,Root),before),release) { response =>
        IO.fromCompletableFuture(IO(arrived)) *> rotate("second password") *> IO(release.countDown()) *> response
      }
      // A configured bearer's request waits at its transaction's entry (inside it, the root lease would hold every other
      // transaction); the hash is rotated again and a sign-in with the new password commits first.
      (bearerArrived,bearerRelease) <- IO(gate.arm(1))
      (whoami,fresh) <- whileRunning(h,command(wire.Command.Whoami(),Some(f.token)),bearerRelease) { response => for
        _ <- IO.fromCompletableFuture(IO(bearerArrived))
        _ <- rotate("third password")
        fresh <- login(h,"owner","third password")
        _ <- IO(bearerRelease.countDown())
        whoami <- response
      yield (whoami,fresh) }
      freshCookie = value(setCookies(fresh).head)
      afterWaiting <- h.app.run(withCookie(request(Method.GET,Root),freshCookie))
      replay <- h.app.run(withCookie(request(Method.GET,Root),before))
      _ <- IO.blocking(Files.writeString(file,original))
      _ <- IO {
        assertEquals((staleRead.status.code,replay.status.code,fresh.status.code,whoami.status.code,afterWaiting.status.code),(401,401,200,200,200))
        assert(setCookies(staleRead).isEmpty,"the stale read set a cookie")
      }
    yield ()).timeout(Deadline)
  }}

  test("a declared password rotated between an indexing request's cookie lookup and its transaction refuses it without effect") { recorded { (f,recorder) =>
    val h = app(f)
    val file = ownerFile(f)
    (for
      original <- IO.blocking(Files.readString(file))
      cookie <- signedIn(h)
      // The lookup's transaction takes the metadata lock first; the indexing transaction waits at its acquisition.
      (arrived,release) <- IO(recorder.armLock(2))
      response <- whileRunning(h,actor(withCookie(json(request(Method.POST,Root + "/indexing",None,Some(Origin)),"""{"choice":"disabled"}"""),cookie),
          f.identity.userId),release) { response =>
        IO.fromCompletableFuture(IO(arrived)) *> IO.blocking(Files.writeString(file,Password.hash("replacement password".toCharArray) + "\n")) *>
          IO(release.countDown()) *> response
      }
      (status,body) <- response.as[String].map(text => (response.status.code,text))
      _ <- IO.blocking(Files.writeString(file,original))
      preference <- f.metadata.transaction(_.accounts.indexingPreferences(f.config.indexingPolicy).get(f.identity.userId))
      _ <- IO {
        assertEquals((status,preference == ponygirls.auth.IndexingPreference.inherited),(401,true))
        assert(body == failure("unauthorized"),"indexing after the rotation: another failure body")
      }
    yield ()).timeout(Deadline)
  }}

  /** Counted, after each response body was drained, with imperative accounts off: a declared sign-in, the account read, a
    * token issued and revoked, `Whoami` with the configured bearer and with the session cookie, the indexing read and
    * choice, the sign-out; with imperative accounts on: a declared sign-in through the dispatch, the profile, the account
    * read. Other routes are not counted here. */
  test("the statements these account requests send to the database: sign-in, account read, token issue and revoke, Whoami, indexing read and choice, sign-out, profile") {
    recording { recorder => run { f =>
      val off = app(f,_.copy(indexingPolicy=IndexingPolicy(true,true,true)))
      val on = app(f,imperative(f))
      val owner = f.identity.userId
      def count(service: Http,r: Request[IO]): IO[(Int,Int)] =
        IO(recorder.statements.clear()) *> service.app.run(r).flatMap(res => res.body.compile.drain *> IO((res.status.code,recorder.statements.size)))
      val signIn = json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"owner","password":"fixture-password"}""")
      for
        _ <- signedIn(off)
        declaredLogin <- count(off,signIn)
        cookie <- signedIn(off)
        read <- count(off,withCookie(request(Method.GET,Root),cookie))
        issueRequest = actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),"""{"name":"counted","scopes":["api"]}"""),cookie),owner)
        issue <- count(off,issueRequest)
        id <- off.app.run(issueRequest).flatMap(_.as[String]).map(text => CurrentWire.parse(text).hcursor.downField("token").get[String]("id").toOption.get)
        revoke <- count(off,actor(withCookie(json(request(Method.POST,s"$Root/tokens/$id/revoke",None,Some(Origin)),"{}"),cookie),owner))
        whoamiBearer <- count(off,command(wire.Command.Whoami(),Some(f.token)))
        whoamiCookie <- count(off,withCookie(command(wire.Command.Whoami(),None),cookie))
        indexing <- count(off,withCookie(request(Method.GET,Root + "/indexing"),cookie))
        indexingSet <- count(off,actor(withCookie(json(request(Method.POST,Root + "/indexing",None,Some(Origin)),"""{"choice":"disabled"}"""),cookie),owner))
        logout <- count(off,actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),owner))
        onDeclaredLogin <- count(on,signIn)
        onCookie <- signedIn(on)
        profile <- count(on,withCookie(request(Method.GET,Root + "/profile"),onCookie))
        onRead <- count(on,withCookie(request(Method.GET,Root),onCookie))
        _ <- IO {
          // A declared sign-in sends the statements of its two transactions. The one that ends for want of its password's
          // verification sends 3 (the reset of its connection, the metadata lock and the read of the imperative users: it
          // holds no derivation and does not reconcile, owner decision Q304) and is rolled back; the one that commits sends
          // 7: those, the read of the fingerprints before the read of the imperative users, the owner lock, the read of
          // the owner's fingerprint and the session's INSERT.
          // The profile sends 13: one of them is the read of the account's identity rows (the identities of provider
          // sign-in), which it makes whether or not provider sign-in is configured.
          assertEquals((Vector(declaredLogin,read,issue,revoke,whoamiBearer,whoamiCookie,indexing,indexingSet,logout),Vector(onDeclaredLogin,profile,onRead)),
            (Vector((200,10),(200,7),(200,17),(200,20),(200,10),(200,12),(200,13),(200,17),(200,20)),Vector((200,10),(200,13),(200,7))))
        }
      yield ()
    }}
  }

  /** The probe `refused` after `fill`, with a well-formed session cookie that names no session: its status, rate-limited
    * body, `Retry-After`, whether it set a cookie, whether its body was pulled, the statements and commits it sent to the
    * database and the bytes it wrote to standard output (where the account event lines go), in one comparison. */
  private def refusalCost(h: Http,recorder: StatementRecorder,label: String,fill: IO[Unit],probe: Request[IO] => Request[IO]): IO[Unit] =
    val read = new java.util.concurrent.atomic.AtomicBoolean(false)
    val bytes = Exact.utf8("""{"login":"owner","password":"fixture-password"}""")
    val refusal = probe(withCookie(signInRequest("owner","fixture-password"),"manure-dev=" + Secrets.generate()))
      .withBodyStream(fs2.Stream.exec(IO(read.set(true))) ++ fs2.Stream.chunk(fs2.Chunk.array(bytes)))
    val captured = new java.io.ByteArrayOutputStream()
    val capture = new java.io.PrintStream(captured,true,"UTF-8")
    val original = System.out
    for
      _ <- fill
      _ <- IO { recorder.statements.clear(); recorder.events.clear() }
      refused <- IO(System.setOut(capture)).bracket(_ => answer(h,refusal))(_ => IO(System.setOut(original)))
      _ <- IO {
        val (status,body,response) = refused
        assertEquals((status,body == failure("rate-limited"),headerValues(response,"Retry-After"),setCookies(response).nonEmpty,read.get,
          recorder.statements.size,recorder.events.size,captured.size),(429,true,List("60"),false,false,0,0,0),
          s"$label: (status, rate-limited body, Retry-After, cookie set, body pulled, statements, commits, bytes to standard output)")
      }
    yield ()

  test("accounts from the configuration only: a refused sign-in reads no body, sends nothing to the database and writes no log line (a guard: before fix 1 part C the socket-peer throttle refused before the body too)") { recorded { (f,recorder) =>
    val h = app(f)
    refusalCost(h,recorder,"configuration only",
      (1 to 10).toVector.traverse_(_ => h.app.run(signInRequest("nobody","not the password")).flatMap(_.body.compile.drain)),r => r)
  }}

  test("imperative accounts on: a sign-in refused by the shared window, which one client filled through two trusted proxies each below the old socket-peer limit, reads no body, sends nothing to the database and writes no log line") { recorded { (f,recorder) =>
    val h = app(f,c => imperative(f)(c).copy(trustedProxies=c.trustedProxies :+ Network("127.0.0.2/32")))
    val client = "192.0.2.1"
    def wrong(peer: String): IO[Unit] = h.app.run(from(peer,Vector(client))(signInRequest("nobody","not the password"))).flatMap { response =>
      response.body.compile.drain *> IO(assertEquals(response.status.code,401,s"a wrong password through $peer"))
    }
    refusalCost(h,recorder,"imperative accounts on",
      Vector.fill(5)("127.0.0.1").traverse_(wrong) *> Vector.fill(5)("127.0.0.2").traverse_(wrong),from("127.0.0.1",Vector(client)))
  }}
