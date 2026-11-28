package manure

import cats.effect.{Deferred,IO}
import cats.effect.std.Semaphore
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import com.comcast.ip4s.{IpAddress,Port,SocketAddress}
import org.http4s.{Header,Method,Request,Response,Uri}
import org.typelevel.ci.CIString
import manure.{api => wire}
import ponygirls.auth.{AccountJson,CredentialGate,FastPasswordHasher,IndexingPolicy,Password,Secrets,Totp}
import java.nio.file.{Files,Path}
import java.util.UUID
import java.lang.reflect.{InvocationHandler,InvocationTargetException,Method as JavaMethod,Proxy}
import java.sql.{Connection,Driver,DriverManager,Statement}
import java.util.Properties
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicInteger,AtomicReference}
import munit.FunSuite
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Characterisation of Manure's account plane as it is before the shared account code is adopted (stage 4 of the
  * account HTTP deduplication): exact cookie strings and response headers, statuses and failure bodies of refusals the
  * shared plane answers differently, the login and mutation throttles, the account event log line, `Retry-After`, the
  * freshness of password-hash and digest files, and the metadata transactions each account request takes. Secrets never
  * appear in an assertion's failure text.
  */
final class AccountHttpCharacterisationSuite extends FunSuite:
  private val Origin = "http://127.0.0.1:47329"
  private val Root = "/api/account/v1"
  private val Renewed = "; Path=/; HttpOnly; SameSite=Strict; Max-Age=34560000"
  private val Cleared = "; Path=/; HttpOnly; SameSite=Strict; Max-Age=0"
  private val gate = CredentialGate.resource.use(IO.pure).unsafeRunSync()

  private def request(method: Method,path: String,token: Option[String] = None,origin: Option[String] = None): Request[IO] =
    var r = Request[IO](method,Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString("Host"),"127.0.0.1:47329"))
    token.foreach(v => r = r.putHeaders(Header.Raw(CIString("Authorization"),"Bearer " + v)))
    origin.foreach(v => r = r.putHeaders(Header.Raw(CIString("Origin"),v)))
    r
  private def json(r: Request[IO],body: String): Request[IO] = r.withEntity(body).putHeaders(Header.Raw(CIString("Content-Type"),"application/json"))
  private def withCookie(r: Request[IO],cookie: String): Request[IO] = r.putHeaders(Header.Raw(CIString("Cookie"),cookie))
  private def actor(r: Request[IO],id: String): Request[IO] = r.putHeaders(Header.Raw(CIString("X-Account-Actor"),AccountJson.actor(id)))
  /** Appends a header, keeping every earlier value of the same name. */
  private def adding(r: Request[IO],name: String,value: String): Request[IO] =
    r.withHeaders(org.http4s.Headers(r.headers.headers :+ Header.Raw(CIString(name),value)))
  private def command(c: wire.Command,token: Option[String]): Request[IO] =
    json(request(Method.POST,"/api/current",token),CurrentWire.encode(wire.ClientEnvelope.codecJson,
      wire.ClientEnvelope(UUID.fromString("01234567-89ab-4def-8123-456789abcdef"),"1.0.0",c)).noSpaces)
  private def http(f: BackendFixture,metadata: Metadata,artifacts: Artifacts,adjust: Config => Config): Http =
    val config = adjust(f.config.copy(apiOrigin=ApiOrigin.parse(Origin),port=47329))
    val engine = SearchProjection.retrieval(config)
    val projection = new SearchProjection(config,engine)
    val auth = new Auth(config.users,config.accounts)
    val search = new Search(f.database.get,f.lease,config,auth,f.clock,engine,projection,None)
    val accounts = new Accounts(metadata,auth)
    new Http(config,artifacts,new Catalogue(artifacts,config.limits,f.clock),auth,f.clock,search,accounts,
      new AccountPlane(metadata,auth,accounts,gate,FastPasswordHasher,f.clock))
  private def app(f: BackendFixture,adjust: Config => Config = c => c): Http = http(f,f.metadata,f.artifacts,adjust)
  /** The adapter over a metadata store that counts the transactions it starts. */
  private def counted(f: BackendFixture,adjust: Config => Config = c => c): IO[(Http,AtomicInteger)] = Semaphore[IO](1L).map { exclusion =>
    val transactions = new AtomicInteger
    val metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = IO(transactions.incrementAndGet()) *> f.metadata.transaction(body)
    (http(f,metadata,new Artifacts(metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults),adjust),transactions)
  }
  private def run(body: BackendFixture => IO[Unit]): Unit = BackendFixture.resource(true).use(body).unsafeRunSync()
  private def setCookies(r: Response[IO]): List[String] = r.headers.headers.filter(_.name == CIString("Set-Cookie")).map(_.value)
  private def value(setCookie: String): String = setCookie.takeWhile(_ != ';')
  private def headerValues(r: Response[IO],name: String): List[String] = r.headers.headers.filter(_.name == CIString(name)).map(_.value)
  private def login(h: Http,name: String = "owner",password: String = "fixture-password",cookie: Option[String] = None): IO[Response[IO]] =
    h.app.run(cookie.foldLeft(json(request(Method.POST,Root + "/login",None,Some(Origin)),s"""{"login":"$name","password":"$password"}"""))(withCookie))
  private def signedIn(h: Http,name: String = "owner"): IO[String] = login(h,name).map { r =>
    assertEquals(r.status.code,200)
    value(setCookies(r).head)
  }
  private def failure(code: String): String = AccountJson.failure(code).noSpaces
  /** Status and body; the body of a refusal never carries a secret, so it may be printed. */
  private def answer(h: Http,r: Request[IO]): IO[(Int,String,Response[IO])] = h.app.run(r).flatMap(res => res.as[String].map(body => (res.status.code,body,res)))
  /** The security headers of every account response, without the entity's length and the cookie. */
  private def securityHeaders(r: Response[IO]): Set[(String,String)] =
    r.headers.headers.filterNot(h => Set("Content-Length","Set-Cookie").contains(h.name.toString)).map(h => h.name.toString -> h.value).toSet
  private val AccountHeaders: Set[(String,String)] = Set("Content-Type" -> "application/json","Origin-Agent-Cluster" -> "?1",
    "Cross-Origin-Opener-Policy" -> "same-origin","Cross-Origin-Resource-Policy" -> "same-origin","X-Content-Type-Options" -> "nosniff",
    "Cache-Control" -> "no-store","Referrer-Policy" -> "no-referrer")
  private def ownerFile(f: BackendFixture): Path = f.config.users.find(_.id == f.identity.userId).get.passwordHashFile.get
  private def digestFile(f: BackendFixture,user: String): Path = f.config.users.find(_.id == user).get.tokens.head.hashFile
  private def imperative(f: BackendFixture): Config => Config =
    val key = f.rootPath.resolveSibling("accounts.key")
    if !Files.exists(key) then Files.writeString(key,Secrets.generate())
    c => c.copy(users=c.users.map(u => if u.id == "loginonly" then u.copy(admin=true) else u),
      accounts=Some(AccountsConfig(true,Some(key),AccountSignupConfig(true,false,100),AccountsConfig.defaultEnrollment,"Manure (127.0.0.1)",Vector.empty)))

  /** Metadata whose `nth` transaction after `arm` waits at its entry — before its connection and the metadata lock — until
    * released; no clock is involved. */
  private final class Gate(f: BackendFixture):
    private val armed = new AtomicReference[Option[(Int,Deferred[IO,Unit],Deferred[IO,Unit])]](None)
    private val seen = new AtomicInteger
    /** Arrival and release of the `nth` transaction from now. */
    def arm(nth: Int): IO[(Deferred[IO,Unit],Deferred[IO,Unit])] = for
      arrived <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      _ <- IO { seen.set(0); armed.set(Some((nth,arrived,release))) }
    yield (arrived,release)
    val metadata: Metadata = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = IO {
        armed.get match
          case Some((nth,arrived,release)) if seen.incrementAndGet() == nth => armed.set(None); Some((arrived,release))
          case _ => None
      }.flatMap {
        case Some((arrived,release)) => arrived.complete(()) *> release.get
        case None => IO.unit
      } *> f.metadata.transaction(body)
  private def gated(f: BackendFixture,adjust: Config => Config = c => c): IO[(Gate,Http)] = Semaphore[IO](1L).map { exclusion =>
    val gate = new Gate(f)
    (gate,http(f,gate.metadata,new Artifacts(gate.metadata,f.payloads,f.config.limits,f.clock,f.auth,f.lease,exclusion,f.faults),adjust))
  }
  /** A deadline on a case that waits for a gate; it bounds a defect, never a step that passes. */
  private val Deadline = 30.seconds

  /** Records the SQL text of every statement the PostgreSQL connections it opens prepare or execute (Haystack's
    * `HttpAccountReadsTest` does the same). */
  private final class StatementRecorder extends Driver:
    private val postgres = new org.postgresql.Driver
    val statements = new ConcurrentLinkedQueue[String]
    private def forwarded(target: AnyRef,method: JavaMethod,args: Array[AnyRef]): AnyRef =
      try method.invoke(target,(if args == null then Array.empty[AnyRef] else args)*) catch case failure: InvocationTargetException => throw failure.getCause
    private def proxy[A](kind: Class[A],handler: InvocationHandler): A = kind.cast(Proxy.newProxyInstance(getClass.getClassLoader,Array[Class[?]](kind),handler))
    private def recorded(statement: Statement): Statement = proxy(classOf[Statement],(_,method,args) => {
      if Set("execute","executeQuery","executeUpdate","executeLargeUpdate","addBatch")(method.getName) && args != null && args.nonEmpty then
        args(0) match
          case sql: String => statements.add(sql)
          case _ => ()
      forwarded(statement,method,args)
    })
    private def recorded(connection: Connection): Connection = proxy(classOf[Connection],(_,method,args) => {
      if Set("prepareStatement","prepareCall")(method.getName) then statements.add(args(0).asInstanceOf[String])
      forwarded(connection,method,args) match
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
  /** The recorder ahead of the registered PostgreSQL driver for `body`, then unregistered. */
  private def recording[A](body: StatementRecorder => A): A =
    val recorder = new StatementRecorder
    val registered = DriverManager.getDrivers.asScala.toVector.filter(_.isInstanceOf[org.postgresql.Driver])
    registered.foreach(DriverManager.deregisterDriver)
    DriverManager.registerDriver(recorder)
    registered.foreach(DriverManager.registerDriver)
    try body(recorder) finally DriverManager.deregisterDriver(recorder)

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
        Vector(signIn,read,issue,revoke,indexing,refused,logout).foreach(response => assertEquals(securityHeaders(response),AccountHeaders))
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
        assertEquals(headerValues(response,"Retry-After"),Nil,clue(name))
        assert(setCookies(response).isEmpty,s"$name: a cookie was set")
      }}
      fetchSite <- h.app.run(adding(adding(withCookie(request(Method.GET,Root),cookie),"Sec-Fetch-Site","same-origin"),"Sec-Fetch-Site","cross-site"))
      _ <- IO(assertEquals(fetchSite.status.code,200))
    yield ()
  }}

  test("the login limit keys by the socket peer and counts before the body; account mutations share the per-user limit; neither sets Retry-After") { run { f =>
    val limited = app(f,_.copy(loginRatePerMinutePerIp=2,rateLimitPerMinute=2))
    val imperativeLimited = app(f,c => imperative(f)(c).copy(loginRatePerMinutePerIp=1))
    val malformed = json(request(Method.POST,Root + "/login",None,Some(Origin)),"x")
    for
      first <- answer(limited,malformed)
      second <- login(limited)
      third <- answer(limited,json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"owner","password":"fixture-password"}"""))
      cookie = value(setCookies(second).head)
      issue = (n: Int) => actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),s"""{"name":"t$n","scopes":["api"]}"""),cookie),f.identity.userId)
      issued <- (1 to 2).toVector.traverse(n => limited.app.run(issue(n)).map(_.status.code))
      throttled <- answer(limited,issue(3))
      read <- limited.app.run(withCookie(request(Method.GET,Root),cookie))
      logout <- answer(limited,actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),f.identity.userId))
      imperativeFirst <- login(imperativeLimited,"loginonly")
      imperativeSecond <- answer(imperativeLimited,json(request(Method.POST,Root + "/login",None,Some(Origin)),"""{"login":"loginonly","password":"fixture-password"}"""))
      _ <- IO {
        assert(first._1 == 400 && first._2 == failure("invalid"),s"malformed sign-in: status ${first._1}")
        assertEquals(second.status.code,200)
        Vector(third,throttled,logout,imperativeSecond).foreach { (status,body,response) =>
          assert(status == 429 && body == failure("rate-limited"),s"throttled: status $status")
          assertEquals(headerValues(response,"Retry-After"),Nil)
          assert(setCookies(response).isEmpty,"a throttled request set a cookie")
        }
        assertEquals(issued,Vector(200,200))
        assertEquals(read.status.code,200)
        assertEquals(imperativeFirst.status.code,200)
      }
    yield ()
  }}

  test("the login limit is one bucket per socket peer, whatever X-Forwarded-For says; the mutation limit one bucket per user") { run { f =>
    val owner = f.config.users.find(_.id == f.identity.userId).get
    val limited = app(f,c => c.copy(loginRatePerMinutePerIp=1,rateLimitPerMinute=1,
      users=c.users :+ owner.copy(id="owner-B",tokens=Vector.empty,login=Some("owner-B"))))
    def from(peer: String,forwarded: Option[String])(r: Request[IO]): Request[IO] =
      val connection = Request.Connection(SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(47329).get),
        SocketAddress(IpAddress.fromString(peer).get,Port.fromInt(50000).get),false)
      forwarded.foldLeft(r.withAttribute(Request.Keys.ConnectionInfo,connection))((req,address) => req.putHeaders(Header.Raw(CIString("X-Forwarded-For"),address)))
    def signIn(name: String,peer: String,forwarded: Option[String]): IO[Response[IO]] =
      limited.app.run(from(peer,forwarded)(json(request(Method.POST,Root + "/login",None,Some(Origin)),s"""{"login":"$name","password":"fixture-password"}""")))
    def issue(cookie: String,owner: String): IO[Int] = limited.app.run(actor(withCookie(json(request(Method.POST,Root + "/tokens",None,Some(Origin)),
      """{"name":"limited","scopes":["api"]}"""),cookie),owner)).map(_.status.code)
    for
      firstPeer <- signIn("owner","127.0.0.1",Some("192.0.2.10"))
      samePeerOtherClient <- signIn("owner-B","127.0.0.1",Some("192.0.2.11"))
      otherPeer <- signIn("owner-B","127.0.0.2",None)
      ownerIssues <- (1 to 2).toVector.traverse(_ => issue(value(setCookies(firstPeer).head),f.identity.userId))
      otherUserIssues <- issue(value(setCookies(otherPeer).head),"owner-B")
      _ <- IO {
        assertEquals((firstPeer.status.code,samePeerOtherClient.status.code,otherPeer.status.code),(200,429,200))
        assertEquals((ownerIssues,otherUserIssues),(Vector(200,429),200))
      }
    yield ()
  }}

  test("account events are written after commit as one MANURE_ACCOUNT_EVENT line each; a wrong password writes none") { run { f =>
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    val signup = json(request(Method.POST,Root + "/signup",None,Some(Origin)),
      s"""{"username":"charlie","email":"charlie@example.test","password":"synthetic charlie password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}""")
    val captured = new java.io.ByteArrayOutputStream()
    val capture = new java.io.PrintStream(captured,true,"UTF-8")
    def lines: Vector[String] = captured.synchronized(captured.toString("UTF-8")).linesIterator.filter(_.startsWith("MANURE_ACCOUNT_EVENT ")).toVector
    // The event lines written when a transaction's work has finished, before it commits; one entry per transaction.
    val atCommit = new java.util.concurrent.ConcurrentLinkedQueue[Int]
    val probed = new Metadata:
      def transaction[A](body: MetadataTxn => A): IO[A] = f.metadata.transaction { tx => val result = body(tx); atCommit.add(lines.size); result }
    val h = http(f,probed,f.artifacts,imperative(f))
    val original = System.out
    def capturing[A](work: IO[A]): IO[A] = IO(System.setOut(capture)).bracket(_ => work)(_ => IO(System.setOut(original)))
    val expected = Vector("""MANURE_ACCOUNT_EVENT {"event":"account.signup","target":"charlie","outcome":"active","clientAddress":"unknown"}""")
    for
      response <- capturing(h.app.run(signup).flatTap(_.body.compile.drain))
      afterSignup = lines
      signupCommits = atCommit.asScala.toVector
      _ <- IO(atCommit.clear())
      wrong <- capturing(login(h,"charlie","not the password").flatTap(_.body.compile.drain))
      _ <- IO {
        assertEquals((response.status.code,wrong.status.code),(200,401))
        assert(signupCommits.nonEmpty && signupCommits.forall(_ == 0),"an event line was written before the sign-up committed")
        assert(atCommit.asScala.forall(_ == 1),"an event line was written during the wrong password's transaction")
        assert(afterSignup == expected,"the sign-up did not write exactly its one event line")
        assert(lines == expected,"a wrong password wrote an event line")
      }
    yield ()
  }}

  test("an account 503 raised outside the dispatcher carries no Retry-After") { run { f =>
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
        answers.foreach { (status,body,response) =>
          assert(status == 503 && body == failure("unavailable"),s"unavailable: status $status")
          assertEquals(headerValues(response,"Retry-After"),Nil)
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
        assertEquals(listing.hcursor.downField("tokens").downArray.get[String]("id").toOption,Some("primary"))
        assertEquals(listing.hcursor.downField("tokens").downArray.get[String]("source").toOption,Some("configured"))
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
      IO(counter.set(0)) *> service.app.run(r).flatMap(res => res.body.compile.drain.as((res.status.code,counter.get())))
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
        assertEquals(Vector(signIn,issue,revoke,bearerIssue,indexing,indexingNotASecret,policyOff,logout),
          Vector((200,1),(200,2),(200,2),(401,1),(200,2),(401,1),(404,1),(200,2)))
        assertEquals(Vector(onDeclared,policy,profile,profileNotASecret),Vector((200,1),(200,0),(200,2),(401,1)))
      }
    yield ()
  }}

  test("account-plane sign-out and a replacing sign-in delete the session's content grants in their transaction") { run { f =>
    val h = app(f)
    def granted(cookie: String): IO[(String,String,String)] = for
      identity <- new Accounts(f.metadata,f.auth).browser(cookie.stripPrefix("manure-dev=")).map(_.get)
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
    for
      first <- signedIn(h)
      (firstId,firstPending,firstGrant) <- granted(first)
      beforeReplacement <- rows(firstPending,firstGrant)
      replacing <- login(h,cookie=Some(first))
      second = value(setCookies(replacing).head)
      (secondId,secondPending,secondGrant) <- granted(second)
      afterReplacement <- (usable(firstId,firstGrant),usable(secondId,secondGrant)).tupled
      firstRows <- rows(firstPending,firstGrant)
      logout <- h.app.run(actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),second),f.identity.userId))
      afterLogout <- usable(secondId,secondGrant)
      secondRows <- rows(secondPending,secondGrant)
      _ <- IO {
        assertEquals(beforeReplacement,(true,true))
        assertEquals(afterReplacement,(false,true))
        assertEquals(firstRows,(false,false))
        assertEquals((logout.status.code,afterLogout,secondRows),(200,false,(false,false)))
      }
    yield ()
  }}

  test("a password hash rotated while a request waits at the metadata lock decides that request; a waiting request does not undo a later rotation") { run { f =>
    val file = ownerFile(f)
    def rotate(password: String): IO[Unit] = IO.blocking(Files.writeString(file,Password.hash(password.toCharArray) + "\n")).void
    (for
      (gate,h) <- gated(f)
      original <- IO.blocking(Files.readString(file))
      before <- signedIn(h)
      // An account read with the old session waits; the hash is rotated; nothing else runs before it continues.
      (arrived,release) <- gate.arm(1)
      stale <- h.app.run(withCookie(request(Method.GET,Root),before)).start
      _ <- arrived.get
      _ <- rotate("second password")
      _ <- release.complete(())
      staleRead <- stale.joinWithNever
      // A configured bearer's request waits; the hash is rotated again and a sign-in with the new password commits first.
      (bearerArrived,bearerRelease) <- gate.arm(1)
      waiting <- h.app.run(command(wire.Command.Whoami(),Some(f.token))).start
      _ <- bearerArrived.get
      _ <- rotate("third password")
      fresh <- login(h,"owner","third password")
      freshCookie = value(setCookies(fresh).head)
      _ <- bearerRelease.complete(())
      whoami <- waiting.joinWithNever
      afterWaiting <- h.app.run(withCookie(request(Method.GET,Root),freshCookie))
      replay <- h.app.run(withCookie(request(Method.GET,Root),before))
      _ <- IO.blocking(Files.writeString(file,original))
      _ <- IO {
        assertEquals((staleRead.status.code,replay.status.code,fresh.status.code,whoami.status.code,afterWaiting.status.code),(401,401,200,200,200))
        assert(setCookies(staleRead).isEmpty,"the stale read set a cookie")
      }
    yield ()).timeout(Deadline)
  }}

  test("a declared password rotated between an indexing request's cookie lookup and its transaction refuses it without effect") { run { f =>
    val file = ownerFile(f)
    (for
      (gate,h) <- gated(f)
      original <- IO.blocking(Files.readString(file))
      cookie <- signedIn(h)
      (arrived,release) <- gate.arm(2)
      running <- h.app.run(actor(withCookie(json(request(Method.POST,Root + "/indexing",None,Some(Origin)),"""{"choice":"disabled"}"""),cookie),f.identity.userId)).start
      _ <- arrived.get
      _ <- IO.blocking(Files.writeString(file,Password.hash("replacement password".toCharArray) + "\n"))
      _ <- release.complete(())
      response <- running.joinWithNever
      (status,body) <- response.as[String].map(text => (response.status.code,text))
      _ <- IO.blocking(Files.writeString(file,original))
      preference <- f.metadata.transaction(_.accounts.indexingPreferences(f.config.indexingPolicy).get(f.identity.userId))
      _ <- IO {
        assertEquals((status,preference == ponygirls.auth.IndexingPreference.inherited),(401,true))
        assert(body == failure("unauthorized"),"indexing after the rotation: another failure body")
      }
    yield ()).timeout(Deadline)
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

  test("the statements each account request sends to the database") {
    recording { recorder => run { f =>
      val off = app(f)
      val on = app(f,imperative(f))
      val owner = f.identity.userId
      def count(service: Http,r: Request[IO]): IO[(Int,Int)] =
        IO(recorder.statements.clear()) *> service.app.run(r).flatMap(res => res.body.compile.drain.as((res.status.code,recorder.statements.size)))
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
        logout <- count(off,actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),cookie),owner))
        onDeclaredLogin <- count(on,signIn)
        onCookie <- signedIn(on)
        profile <- count(on,withCookie(request(Method.GET,Root + "/profile"),onCookie))
        onRead <- count(on,withCookie(request(Method.GET,Root),onCookie))
        _ <- IO {
          assertEquals((Vector(declaredLogin,read,issue,revoke,whoamiBearer,whoamiCookie,indexing,logout),Vector(onDeclaredLogin,profile,onRead)),
            (Vector((200,7),(200,7),(200,17),(200,20),(200,10),(200,12),(200,13),(200,20)),Vector((200,7),(200,12),(200,7))))
        }
      yield ()
    }}
  }
