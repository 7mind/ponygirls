package manure

import cats.effect.IO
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
import java.util.concurrent.atomic.AtomicInteger
import munit.FunSuite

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

  test("account events are written after commit as one MANURE_ACCOUNT_EVENT line each; a wrong password writes none") { run { f =>
    val h = app(f,imperative(f))
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val code = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(java.time.Instant.ofEpochSecond(f.clock.now.toLong)))
    val signup = json(request(Method.POST,Root + "/signup",None,Some(Origin)),
      s"""{"username":"charlie","email":"charlie@example.test","password":"synthetic charlie password","totpSecret":"$secret","totpCode":"$code","requireTotp":false}""")
    val original = System.out
    val captured = new java.io.ByteArrayOutputStream()
    val tee = new java.io.PrintStream(new java.io.OutputStream:
      def write(b: Int): Unit = { captured.synchronized(captured.write(b)); original.write(b) }
      override def write(b: Array[Byte],off: Int,len: Int): Unit = { captured.synchronized(captured.write(b,off,len)); original.write(b,off,len) }
    ,true,"UTF-8")
    for
      response <- IO(System.setOut(tee)).bracket(_ => h.app.run(signup).flatTap(_.body.compile.drain))(_ => IO(System.setOut(original)))
      wrong <- IO(System.setOut(tee)).bracket(_ => login(h,"charlie","not the password").flatTap(_.body.compile.drain))(_ => IO(System.setOut(original)))
      lines = captured.synchronized(captured.toString("UTF-8")).linesIterator.filter(_.startsWith("MANURE_ACCOUNT_EVENT ")).toVector
      _ <- IO {
        assertEquals((response.status.code,wrong.status.code),(200,401))
        assertEquals(lines,Vector(
          """MANURE_ACCOUNT_EVENT {"event":"account.signup","target":"charlie","outcome":"active","clientAddress":"unknown"}"""))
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

  test("account-plane sign-out and a replacing sign-in revoke the session's content grants in their transaction") { run { f =>
    val h = app(f)
    def granted(cookie: String): IO[(String,String)] = for
      identity <- new Accounts(f.metadata,f.auth).browser(cookie.stripPrefix("manure-dev=")).map(_.get)
      initialized <- f.artifacts.init(identity,InitUpload("grants",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None))
      id = initialized.artifact.id
      _ <- f.artifacts.finish(identity,id)
      oneTime <- f.artifacts.createGrant(identity,id)
      (grant,_) <- f.artifacts.redeem(id,oneTime)
    yield (id,grant)
    def usable(id: String,grant: String): IO[Boolean] = f.artifacts.contentInfo(id,Some(grant),None,None).attempt.map(_.isRight)
    for
      first <- signedIn(h)
      (firstId,firstGrant) <- granted(first)
      replacing <- login(h,cookie=Some(first))
      second = value(setCookies(replacing).head)
      (secondId,secondGrant) <- granted(second)
      afterReplacement <- (usable(firstId,firstGrant),usable(secondId,secondGrant)).tupled
      logout <- h.app.run(actor(withCookie(json(request(Method.POST,Root + "/logout",None,Some(Origin)),"{}"),second),f.identity.userId))
      afterLogout <- usable(secondId,secondGrant)
      _ <- IO {
        assertEquals(afterReplacement,(false,true))
        assertEquals((logout.status.code,afterLogout),(200,false))
      }
    yield ()
  }}
