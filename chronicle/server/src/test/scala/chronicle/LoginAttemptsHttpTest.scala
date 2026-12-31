package chronicle

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import com.comcast.ip4s.{IpAddress,Port,SocketAddress}
import distage.*
import izumi.logstage.api.Log
import org.http4s.{Http as _,*}
import org.http4s.client.Client
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import chronicle.api.LoginRequest
import ponygirls.auth.{CredentialGate,GateOccupancy,ImperativeAccountApi,Password,PasswordDerivations,Totp}
import java.lang.reflect.{InvocationHandler,InvocationTargetException,Method as JavaMethod,Proxy}
import java.nio.charset.StandardCharsets
import java.sql.{Connection,Driver,DriverManager,DriverPropertyInfo,SQLException}
import java.time.Instant
import java.util.{Properties,UUID}
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*
import scala.concurrent.duration.*

/** Fix 1, part B: Chronicle's password sign-in is limited per client and its password work is bounded by the account
  * plane's credential gate, on both sign-in routes (`POST /api/account/v1/login` and the legacy `POST /api/login`) and in
  * both modes (imperative accounts on; accounts from the configuration only). The routes are called in process, each
  * request from a client address of its case; the account database of `Auth` and the logger are recorded, and the clock
  * of Chronicle's wiring is a controlled one. Assertions never print a cookie: a reply records only whether it set one.
  * PostgreSQL only: the routes are built on Auth, which is built on Database until slice F5; a storage failure is a SQLSTATE
  * the recorded driver injects.
  */
final class LoginAttemptsHttpTest extends munit.FunSuite {
  override val munitTimeout=120.seconds
  private val imperativePassword="synthetic imperative"
  private val totpSecret="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val windowSeconds=60L

  private enum Recorded {
    case Began
    case Prepared(sql: String)
    case Logged(level: Log.Level,text: String)
  }
  /** A JDBC driver in front of PostgreSQL's for the account database of `Auth`: it records each transaction's start and
    * each statement prepared; while `fault` is armed, preparing a statement that starts with its text fails with its
    * SQLSTATE before anything reaches the database; while `before` is armed, its step runs before a statement that starts
    * with its text is prepared, on the thread that prepares it; while `failAfterSessionCommit` is set, the commit of a
    * transaction that inserted a session fails after PostgreSQL committed it. */
  private final class Recorder extends Driver {
    private val prefix="jdbc:chronicle-login-attempts:"
    private val connections=new AtomicInteger()
    val events=new ConcurrentLinkedQueue[Recorded]()
    @volatile var fault: Option[(String,String)]=None
    @volatile var before: Option[(String,() => Unit)]=None
    @volatile var failAfterSessionCommit: Boolean=false
    def url(original: String): String=prefix+original
    def recorded: Vector[Recorded]=events.asScala.toVector
    def acceptsURL(url: String): Boolean=url.startsWith(prefix)
    def connect(url: String,properties: Properties): Connection =
      if(!acceptsURL(url)) null else {
        val delegate=DriverManager.getConnection(url.stripPrefix(prefix),properties)
        connections.incrementAndGet()
        Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),new InvocationHandler {
          // Whether the current transaction inserted a session.
          private var session=false
          def invoke(proxy: AnyRef,method: JavaMethod,args: Array[AnyRef]): AnyRef = {
            val arguments=if(args==null) Array.empty[AnyRef] else args
            if(method.getName=="prepareStatement") {
              val sql=arguments(0).asInstanceOf[String]
              events.add(Recorded.Prepared(sql))
              fault.filter((start,_) => sql.startsWith(start)).foreach((_,state) => throw new SQLException("synthetic fault",state))
              before.filter((start,_) => sql.startsWith(start)).foreach((_,step) => step())
              if(sql.startsWith("INSERT INTO ponygirls_account_sessions")) session=true
            }
            val result=try method.invoke(delegate,arguments*) catch { case e: InvocationTargetException => throw e.getCause }
            if(method.getName=="setAutoCommit" && arguments(0)==java.lang.Boolean.FALSE) { events.add(Recorded.Began); session=false }
            if(method.getName=="commit" && arguments.isEmpty && session) {
              session=false
              if(failAfterSessionCommit) throw new SQLException("synthetic fault after the commit","XX000")
            }
            result
          }
        }).asInstanceOf[Connection]
      }
    def getPropertyInfo(url: String,properties: Properties): Array[DriverPropertyInfo]=Array.empty
    def getMajorVersion: Int=1
    def getMinorVersion: Int=0
    def jdbcCompliant: Boolean=false
    def getParentLogger: java.util.logging.Logger=java.util.logging.Logger.getLogger("chronicle.test.login-attempts")
  }
  private def logger(recorder: Recorder): logstage.IzLogger = logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
    def flush(entry: Log.Entry): Unit = { recorder.events.add(Recorded.Logged(entry.context.dynamic.level,entry.message.template.parts.mkString)); () }
  }))
  /** The clock of Chronicle's wiring in these cases: it moves only when a case moves it. */
  private final class TestClock(start: Instant) extends java.time.Clock {
    @volatile private var now: Instant=start
    def advance(seconds: Long): Unit = now=now.plusSeconds(seconds)
    def getZone: java.time.ZoneId = java.time.ZoneOffset.UTC
    override def withZone(zone: java.time.ZoneId): java.time.Clock = this
    override def instant(): Instant = now
  }

  private enum Route { case Account, Legacy }
  private final case class SignInPath(route: Route,accounts: Boolean) {
    override def toString: String = s"${if(route==Route.Account) "POST /api/account/v1/login" else "POST /api/login"} with ${if(accounts) "imperative accounts on" else "accounts from the configuration only"}"
  }
  private val paths: List[SignInPath] = for { accounts <- List(false,true); route <- List(Route.Account,Route.Legacy) } yield SignInPath(route,accounts)
  private final case class Reply(status: Int,body: String,retryAfter: Option[String],cookie: Boolean)
  private final case class Settings(accounts: Boolean,approval: Boolean)

  private final class Fixture(val config: Config,val plane: AccountPlane,val recorder: Recorder,val clock: TestClock,app: HttpApp[IO],val auth: Auth,val database: Database) {
    private val authority=java.net.URI.create(config.allowedOrigin).getRawAuthority
    private val local=SocketAddress(IpAddress.fromString("127.0.0.1").get,Port.fromInt(config.listenPort).get)
    def request(path: String,client: String,body: fs2.Stream[IO,Byte],cookie: Option[String]): Request[IO] =
      Request[IO](Method.POST,Uri.unsafeFromString(path)).withBodyStream(body)
        .putHeaders((List("Host"->authority,"Origin"->config.allowedOrigin,"Content-Type"->UebaClient.media,"Accept"->UebaClient.media)++cookie.map(secret => "Cookie"->s"chronicle_session=$secret")).map((k,v) => Header.Raw(CIString(k),v))*)
        .withAttribute(Request.Keys.ConnectionInfo,Request.Connection(local,SocketAddress(IpAddress.fromString(client).get,Port.fromInt(40000).get),false))
    def signInRequest(route: Route,client: String,body: fs2.Stream[IO,Byte],cookie: Option[String]): Request[IO] =
      route match {
        case Route.Account => request(Http.accountPrefix+"/login",client,body,cookie)
        case Route.Legacy => request("/api/login",client,body,cookie)
      }
    def send(request: Request[IO]): IO[Reply] = app.run(request).flatMap(r => UebaClient.read(request,r).map(text =>
      Reply(r.status.code,text,r.headers.get(CIString("Retry-After")).map(_.head.value),r.headers.get(CIString("Set-Cookie")).nonEmpty)))
    def signIn(route: Route,client: String,login: String,password: String): IO[Reply] = send(signInRequest(route,client,credentials(route,login,password),None))
    /** A sign-in's status, body and every response header in order, to compare two replies whole; never printed. */
    def exchange(route: Route,client: String,login: String,password: String): IO[(Int,String,List[(String,String)])] =
      {
        val request=signInRequest(route,client,credentials(route,login,password),None)
        app.run(request).flatMap(r => UebaClient.read(request,r).map(text => (r.status.code,text,r.headers.headers.map(header => header.name.toString -> header.value))))
      }
    /** An account-route sign-in with a TOTP code, whole as `exchange` gives it. */
    def codeExchange(client: String,login: String,password: String,totp: String): IO[(Int,String,List[(String,String)])] = {
      val body=io.circe.Json.obj("login"->io.circe.Json.fromString(login),"password"->io.circe.Json.fromString(password),"totp"->io.circe.Json.fromString(totp))
      val request=signInRequest(Route.Account,client,accountStream("/login",body.noSpaces),None)
      app.run(request).flatMap(r => UebaClient.read(request,r).map(text => (r.status.code,text,r.headers.headers.map(header => header.name.toString -> header.value))))
    }
    /** A sign-in body whose password field is missing. */
    def malformed(route: Route,client: String): IO[Reply] = {
      val body=credentials(route,"a","synthetic").take(3)
      send(signInRequest(route,client,body,None))
    }
    def notJson(route: Route,client: String): IO[Reply] = send(signInRequest(route,client,bytes("not json"),None))
    /** `count` malformed sign-ins of `client`, each answered 400. */
    def fill(route: Route,client: String,count: Int): IO[Unit] = (1 to count).toList.traverse_(_ => malformed(route,client).map(reply => assertEquals(reply.status,400,"a malformed sign-in")))
    def signup(client: String,name: String,requireTotp: Boolean): IO[Reply] = IO(Totp.code(Totp.decodeSecret(totpSecret).get,Totp.stepAt(clock.instant()))).flatMap { code =>
      send(request(Http.accountPrefix+"/signup",client,accountStream("/signup",s"""{"username":"$name","email":"$name@example.test","password":"$imperativePassword","totpSecret":"$totpSecret","totpCode":"$code","requireTotp":$requireTotp}"""),None))
    }
    /** `io` while preparing a statement that starts with `sql` fails with SQLSTATE `state`. */
    def faulted[A](sql: String,state: String)(io: IO[A]): IO[A] =
      Resource.make(IO { recorder.fault=Some(sql -> state) })(_ => IO { recorder.fault=None }).use(_ => io)
    /** `io` while `step` runs before each statement that starts with `sql` is prepared. */
    def preparing[A](sql: String)(step: () => Unit)(io: IO[A]): IO[A] =
      Resource.make(IO { recorder.before=Some(sql -> step) })(_ => IO { recorder.before=None }).use(_ => io)
    /** What the recorder saw while `io` ran. */
    def observed[A](io: IO[A]): IO[(A,Vector[Recorded])] = for {
      before <- IO(recorder.recorded.size)
      result <- io
      seen <- IO(recorder.recorded.drop(before))
    } yield (result,seen)
  }
  private def bytes(text: String): fs2.Stream[IO,Byte] = fs2.Stream.emits(text.getBytes(StandardCharsets.UTF_8).toSeq).covary[IO]
  private def accountStream(path: String,text: String): fs2.Stream[IO,Byte] = fs2.Stream.emits(UebaClient.accountBytes(Http.accountPrefix+path,text)).covary[IO]
  private def credentials(route: Route,login: String,password: String): fs2.Stream[IO,Byte] = route match {
    case Route.Account => accountStream("/login",io.circe.Json.obj("login"->io.circe.Json.fromString(login),"password"->io.circe.Json.fromString(password)).noSpaces)
    case Route.Legacy => fs2.Stream.emits(ponygirls.wire.Ueba.encode(LoginRequest.codecUeba,LoginRequest(login,password))).covary[IO]
  }
  private def username(): String="u"+UUID.randomUUID().toString.take(8)
  private def accountsKey: Resource[IO,java.nio.file.Path] = Resource.make(IO.blocking {
    val key=java.nio.file.Files.createTempFile("chronicle-accounts-",".key")
    try {
      java.nio.file.Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
      java.nio.file.Files.writeString(key,Wire.secret())
      key
    } catch { case failure: Throwable => java.nio.file.Files.deleteIfExists(key); throw failure }
  })(key => IO.blocking(java.nio.file.Files.deleteIfExists(key)).void)
  private def clearImperative(database: Database): Unit = database.transaction { c =>
    List("ponygirls_account_sessions","ponygirls_account_tokens","ch_owner_targets").foreach(table => Sql.exec(c,s"DELETE FROM $table WHERE owner IN(SELECT id FROM ponygirls_imperative_users)"))
    Sql.exec(c,"DELETE FROM ch_users WHERE id IN(SELECT id FROM ponygirls_imperative_users)")
    Sql.exec(c,"DELETE FROM ponygirls_imperative_users")
  }
  /** The instant the controlled clock starts at: now, to the second (a TOTP code computed for it is the current one). */
  private def now(): Instant = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
  private def fixture(settings: Settings,start: Instant): Resource[IO,Fixture] = for {
    base <- Resource.eval(IO {
      if(!sys.env.contains("CHRONICLE_TEST_JDBC"))
        fail("PostgreSQL required: run chronicle/scripts/test-postgres.sh (or chronicle/scripts/test.sh backend), which owns the clusters and sets CHRONICLE_TEST_JDBC")
      Fixtures.config()
    })
    key <- if(settings.accounts) accountsKey.map(Some(_)) else Resource.pure[IO,Option[java.nio.file.Path]](None)
    // Imperative accounts require an enabled administrator: `a`.
    config=base.copy(accounts=key.map(path => AccountsConfig(true,Some(path.toString),SignupConfig(true,settings.approval,AccountsConfig.defaultMaxUsers),
      EnrollmentConfig(false,AccountsConfig.defaultEnrollmentTtlSeconds),None,Nil)),users=base.users.map(user => user.copy(admin=user.id=="a")))
    recorder <- Resource.make(IO { val recorder=new Recorder; DriverManager.registerDriver(recorder); recorder })(recorder => IO(DriverManager.deregisterDriver(recorder)))
    recorded <- Resource.make(IO.blocking(Fixtures.database(config.copy(jdbcUrl=recorder.url(config.jdbcUrl)),IndexProfileCatalog.current(config))))(db => IO.blocking(db.close()))
    clock=new TestClock(start)
    services <- {
      val module=PostgresTestGraph.module.overriddenBy(new ModuleDef {
        make[Config].fromValue(config); make[EmbeddingIdentity].fromValue(ModelFixtures.declared(config))
        make[Client[IO]].fromValue(Client.fromHttpApp[IO](HttpApp.notFound[IO]))
        make[logstage.IzLogger].fromValue(logger(recorder))
        make[java.time.Clock].fromValue(clock)
        make[Auth].from { (jobs: JobBudget) => new Auth(recorded,config,jobs,clock) }
      })
      PostgresTestGraph.produce[PostgresTestServices](module).toCats[IO]
    }
    _ <- Resource.eval(IO.blocking {
      services.database.initialize()
      services.database.transaction(c => Sql.exec(c,"TRUNCATE ponygirls_account_tokens,ponygirls_account_sessions,ch_mutations CASCADE"))
      services.database.initialize()
    })
    _ <- if(settings.accounts) Resource.make(IO.blocking(clearImperative(services.database)))(_ => IO.blocking(clearImperative(services.database))) else Resource.unit[IO]
    plane <- services.http.accountPlane
    ws <- Resource.eval(WebSocketBuilder2[IO])
  } yield new Fixture(config,plane,recorder,clock,services.http.routes(ws,plane).orNotFound,new Auth(recorded,config,new JobBudget(JobLimits.production,clock),clock),services.database)

  // ---- expectations ----
  private def rateLimitedBody(route: Route): String = route match {
    case Route.Account => """{"error":{"code":"rate-limited","message":"rate limited"}}"""
    case Route.Legacy => """{"code":"rate-limited","message":"too many login attempts"}"""
  }
  private def unavailableBody(route: Route): String = route match {
    case Route.Account => """{"error":{"code":"unavailable","message":"unavailable"}}"""
    case Route.Legacy => """{"code":"unavailable","message":"login capacity exhausted"}"""
  }
  /** The window's refusal: `429`, the route's rate-limited body, `Retry-After` `seconds`, no cookie. */
  private def limited(route: Route,reply: Reply,seconds: Long,what: String): Unit = {
    assertEquals(reply.status,429,s"$what: the status")
    assert(reply.body==rateLimitedBody(route),s"$what: the body differs")
    assertEquals(reply.retryAfter,Some(seconds.toString),s"$what: Retry-After")
    assert(!reply.cookie,s"$what: a cookie was set")
  }
  private def signedIn(reply: Reply,what: String): Unit = {
    assertEquals(reply.status,200,s"$what: the status")
    assert(reply.cookie,s"$what: no cookie was set")
  }
  /** The work `seen` shows: transactions begun, statements prepared, log lines. */
  private def work(seen: Vector[Recorded]): Int = seen.size
  /** The slot of the attempt `client` made is kept: nine malformed sign-ins fill the window, the next is refused. */
  private def kept(f: Fixture,route: Route,client: String,what: String): IO[Unit] =
    f.fill(route,client,AttemptLimiterWindow-1) *> f.malformed(route,client).map(reply => limited(route,reply,windowSeconds,s"$what: the attempt kept its slot"))
  private val AttemptLimiterWindow=ponygirls.auth.AttemptLimiter.RequestsPerAddress
  /** Both places of the gate's running operations held by the test until `use` ends. */
  private def holding[A](f: Fixture)(use: IO[A]): IO[A] =
    Deferred[IO,Unit].flatMap { release =>
      (1 to CredentialGate.Concurrency).toList.traverse(_ => Deferred[IO,Unit].flatMap(in => f.plane.gate.run(in.complete(()) *> release.get).start.map(_ -> in))).flatMap { holders =>
        holders.traverse_(_._2.get) *> use.guarantee(release.complete(()).void *> holders.traverse_(_._1.join.void))
      }
    }
  /** Waits until the gate holds at least `count` running and waiting operations. */
  private def occupied(f: Fixture,count: Int): IO[Unit] = GateOccupancy(f.plane.gate).flatMap(n => if(n>=count) IO.unit else IO.cede *> occupied(f,count))

  // ---- the window ----
  List(Route.Account,Route.Legacy).foreach { route =>
    val path=SignInPath(route,accounts=false)
    test(s"$path: the eleventh wrong password of a client within a minute is 429 with Retry-After; another client and another /64 are admitted, a /64 is one client") {
      fixture(Settings(accounts=false,approval=false),now()).use { f => for {
        wrong <- (1 to AttemptLimiterWindow).toList.traverse(_ => f.signIn(route,"192.0.2.10","a","wrong synthetic"))
        _ <- IO(f.clock.advance(20))
        refused <- f.signIn(route,"192.0.2.10","a","synthetic")
        other <- f.signIn(route,"192.0.2.11","a","synthetic")
        _ <- f.fill(route,"2001:db8:1:2::a",AttemptLimiterWindow)
        neighbour <- f.signIn(route,"2001:db8:1:2::b","a","synthetic")
        elsewhere <- f.signIn(route,"2001:db8:1:3::a","a","synthetic")
        _ <- IO(f.clock.advance(windowSeconds-20))
        again <- f.signIn(route,"192.0.2.10","a","synthetic")
      } yield {
        wrong.foreach(reply => assertEquals(reply.status,401,"a wrong password"))
        limited(route,refused,windowSeconds-20,"the eleventh attempt")
        signedIn(other,"another client")
        limited(route,neighbour,windowSeconds,"another address of the same /64")
        signedIn(elsewhere,"an address of another /64")
        signedIn(again,"the first client after its window")
      } }.unsafeRunSync()
    }
  }

  paths.foreach { path =>
    test(s"$path: a refused attempt reads no body, touches no database and logs nothing, a stale session cookie beside it included") {
      fixture(Settings(path.accounts,approval=false),now()).use { f => for {
        _ <- f.fill(path.route,"192.0.2.20",AttemptLimiterWindow)
        pulled <- Ref.of[IO,Boolean](false)
        poisoned=fs2.Stream.eval(pulled.set(true)).drain ++ fs2.Stream.raiseError[IO](new IllegalStateException("the body of a refused attempt was read"))
        stale=Wire.secret()
        (unread,unreadSeen) <- f.observed(f.send(f.signInRequest(path.route,"192.0.2.20",poisoned,Some(stale))))
        read <- pulled.get
        (looked,lookedSeen) <- f.observed(f.send(f.signInRequest(path.route,"192.0.2.20",credentials(path.route,"a","synthetic"),Some(stale))))
      } yield {
        assert(!read,"the body of the refused attempt was read")
        limited(path.route,unread,windowSeconds,"the refused attempt with an unreadable body")
        assertEquals(work(unreadSeen),0,"the refused attempt with an unreadable body: transactions, statements and log lines")
        limited(path.route,looked,windowSeconds,"the refused attempt with a stale session cookie")
        assertEquals(work(lookedSeen),0,"the refused attempt with a stale session cookie: transactions, statements and log lines")
      } }.unsafeRunSync()
    }
  }

  test("the window and the second factor read the clock of Chronicle's wiring") {
    fixture(Settings(accounts=true,approval=false),now().plusSeconds(86400)).use { f => for {
      signedUp <- f.signup("192.0.2.100",username(),requireTotp=false)
      _ <- IO(assertEquals(signedUp.status,200,"a sign-up whose code is the current one on the wiring's clock"))
      _ <- f.fill(Route.Account,"192.0.2.101",AttemptLimiterWindow)
      refused <- f.malformed(Route.Account,"192.0.2.101")
      _ <- IO(f.clock.advance(windowSeconds))
      again <- f.malformed(Route.Account,"192.0.2.101")
    } yield {
      limited(Route.Account,refused,windowSeconds,"the eleventh attempt")
      assertEquals(again.status,400,"the window ends a minute later on the wiring's clock")
    } }.unsafeRunSync()
  }

  /** Every public entry to a password verification for a caller without a session, with the outcome of a first use: the
    * functions that use their admission first, and in imperative mode the dispatcher's sign-in, whose configured fallback
    * only it hands out. Each verifies inside a transaction of `Auth`'s database (a configured account) or after one that
    * asked for the verification (an in-service account, owner decision Q266): a use that begins none verifies nothing. */
  private def entries(f: Fixture): List[(String,ponygirls.auth.LoginAttempt => Int)] = {
    val legacy="the legacy sign-in" -> ((attempt: ponygirls.auth.LoginAttempt) => { f.auth.legacyLogin(attempt,LoginRequest("a","synthetic"),None); 200 })
    val account="the account sign-in" -> ((attempt: ponygirls.auth.LoginAttempt) => { f.auth.accountLogin(attempt,"a","synthetic"); 200 })
    def dispatched(login: String,password: String)(attempt: ponygirls.auth.LoginAttempt): Int = {
      val body=io.circe.Json.obj("login"->io.circe.Json.fromString(login),"password"->io.circe.Json.fromString(password))
      f.auth.dispatchedLogin(f.plane.api,attempt,f.plane.access.get,ponygirls.auth.AccountRequest("POST","/login",Some(body),Vector.empty,None,None,"192.0.2.250")).unsafeRunSync().status
    }
    List(legacy,account)++f.plane.access.toList.flatMap(_ => List(
      "the dispatcher's sign-in of a configured account (its fallback)" -> dispatched("a","synthetic"),
      "the dispatcher's sign-in of an in-service account" -> dispatched(f.config.users.head.id+"-unknown","synthetic")))
  }
  List(false,true).foreach { accounts =>
    test(s"every public entry to a password verification uses its admission first: a repeat reaches neither the database nor a verification (accounts=$accounts)") {
      fixture(Settings(accounts,approval=false),now()).use { f => IO.blocking {
        entries(f).foreach { (what,verify) =>
          Fixtures.admitted { attempt =>
            val first=f.recorder.recorded.size
            val status=verify(attempt)
            assert(f.recorder.recorded.drop(first).contains(Recorded.Began),s"$what: the first use began no transaction")
            assert(status==200 || status==401,s"$what: the first use answered $status")
            val before=f.recorder.recorded.size
            val second=intercept[IllegalStateException](verify(attempt))
            assertEquals(second.getMessage,"a sign-in admission was used twice",s"$what: the second use")
            assertEquals(f.recorder.recorded.size,before,s"$what: the second use began a transaction or prepared a statement")
          }
        }
      }}.unsafeRunSync()
    }
  }

  /** What compiling a use of `Auth`'s configured fallback, a private `DeclarativeLogin`, from outside `Auth` reports. */
  private def fallbackUse(auth: Auth): String = compileErrors("auth.configuredFallback.login(\"a\",\"synthetic\",None)")
  /** What compiling a call of `Auth`'s configured verification on a transaction's connection from outside `Auth` reports. */
  private def configuredVerification(auth: Auth,c: java.sql.Connection): String = compileErrors("auth.configuredAccountLogin(c,\"a\",\"synthetic\")")
  List("configuredFallback" -> (() => fallbackUse(null)),"configuredAccountLogin" -> (() => configuredVerification(null,null))).foreach { (member,errors) =>
    test(s"Auth's $member cannot be accessed from outside Auth") {
      val reported=errors()
      assert(reported.contains(s"$member cannot be accessed as a member of"),s"$member: the compiler does not refuse it for its access: $reported")
    }
  }

  // ---- the gate ----
  paths.foreach { path =>
    test(s"$path: a sign-in reads its body before it waits in the account plane's gate; with eighteen admitted the next is 503 with Retry-After, verifies nothing and keeps its slot") {
      fixture(Settings(path.accounts,approval=false),now()).use { f => for {
        read <- Deferred[IO,Unit]
        (first,refused,seen) <- holding(f)(for {
          first <- f.send(f.signInRequest(path.route,"192.0.2.60",credentials(path.route,"a","synthetic") ++ fs2.Stream.exec(read.complete(()).void),None)).start
          waited <- IO.race(first.joinWithNever,occupied(f,CredentialGate.Concurrency+1))
          _ <- IO(assert(waited.isRight,"the sign-in did not wait in the account plane's gate"))
          bodyRead <- read.tryGet
          _ <- IO(assert(bodyRead.nonEmpty,"the sign-in waited in the gate before its body was read"))
          waiters <- (1 until CredentialGate.QueueLength).toList.traverse(_ => f.plane.gate.run(IO.unit).start)
          _ <- occupied(f,CredentialGate.Concurrency+CredentialGate.QueueLength)
          (refused,seen) <- f.observed(f.signIn(path.route,"192.0.2.61","a","synthetic"))
        } yield (first,refused,seen))
        answered <- first.joinWithNever
        _ <- kept(f,path.route,"192.0.2.61","the sign-in the full gate refused")
      } yield {
        assertEquals(refused.status,503,"the sign-in beyond the gate's queue: the status")
        assert(refused.body==unavailableBody(path.route),"the sign-in beyond the gate's queue: the body differs")
        assertEquals(refused.retryAfter,Some("5"),"the sign-in beyond the gate's queue: Retry-After")
        assertEquals(seen.count { case Recorded.Logged(_,_) => false; case _ => true },0,"the sign-in beyond the gate's queue: transactions and statements")
        signedIn(answered,"the sign-in that waited in the gate")
      } }.unsafeRunSync()
    }
  }

  List(Route.Account,Route.Legacy).foreach { route =>
    val path=SignInPath(route,accounts=false)
    test(s"$path: two sign-ins that hold their bodies open do not stall a third") {
      fixture(Settings(accounts=false,approval=false),now()).use { f =>
        Deferred[IO,Unit].flatMap { release =>
          val opened=if(route==Route.Account) UebaClient.accountBytes(Http.accountPrefix+"/login","""{"login":"a","password":"synthetic"}""")
            else ponygirls.wire.Ueba.encode(LoginRequest.codecUeba,LoginRequest("a","synthetic"))
          def held(client: String): IO[(cats.effect.FiberIO[Reply],Deferred[IO,Unit])] = Deferred[IO,Unit].flatMap { pulling =>
            val stream=fs2.Stream.emits(opened.take(4).toSeq).covary[IO] ++ fs2.Stream.exec(pulling.complete(()).void) ++ fs2.Stream.exec(release.get) ++ fs2.Stream.emits(opened.drop(4).toSeq)
            f.send(f.signInRequest(route,client,stream,None)).start.map(_ -> pulling)
          }
          // Before fix 1 part B the two held Chronicle's two login permits while their bodies were read, and the third waited.
          (for {
            (a,aPulling) <- held("192.0.2.30")
            (b,bPulling) <- held("192.0.2.31")
            _ <- aPulling.get *> bPulling.get
            third <- f.signIn(route,"192.0.2.32","a","synthetic")
            _ <- release.complete(())
            answers <- List(a,b).traverse(_.joinWithNever)
          } yield {
            signedIn(third,"the third sign-in, while the two bodies are open")
            answers.foreach(reply => signedIn(reply,"a sign-in whose body was held open"))
          }).guarantee(release.complete(()).void)
        }
      }.unsafeRunSync()
    }
  }

  // ---- what is counted ----
  /** The sessions of `owner` in the database. */
  private def sessions(f: Fixture,owner: String): Int = f.database.transaction(c => Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions WHERE owner=?",owner)(_.getInt(1)).get)
  List(Route.Account,Route.Legacy).foreach { route =>
    val path=SignInPath(route,accounts=true)
    test(s"$path: an in-service account's sign-in gives its slot back; one whose transaction fails after its session was committed keeps it") {
      fixture(Settings(accounts=true,approval=false),now()).use { f =>
        val name=username()
        for {
          _ <- f.signup("192.0.2.120",name,requireTotp=false).map(reply => assertEquals(reply.status,200,"the sign-up"))
          success <- f.signIn(route,"192.0.2.121",name,imperativePassword)
          _ <- f.fill(route,"192.0.2.121",AttemptLimiterWindow-1)
          tenth <- f.malformed(route,"192.0.2.121")
          eleventh <- f.malformed(route,"192.0.2.121")
          _ <- IO {
            signedIn(success,"an in-service account's sign-in")
            assertEquals(tenth.status,400,"the tenth counted attempt after the sign-in is admitted")
            limited(route,eleventh,windowSeconds,"the eleventh counted attempt")
          }
          before <- IO.blocking(sessions(f,name))
          failed <- Resource.make(IO { f.recorder.failAfterSessionCommit=true })(_ => IO { f.recorder.failAfterSessionCommit=false })
            .use(_ => f.signIn(route,"192.0.2.122",name,imperativePassword))
          after <- IO.blocking(sessions(f,name))
          _ <- IO {
            route match {
              case Route.Account => assertEquals((failed.status,failed.retryAfter),(503,Some("5")),"a sign-in whose transaction failed after the commit")
              case Route.Legacy => assertEquals(failed.status,500,"a sign-in whose transaction failed after the commit")
            }
            assert(!failed.cookie,"a sign-in whose transaction failed after the commit set a cookie")
            assertEquals(after,before+1,"the failed sign-in's session was committed")
          }
          _ <- kept(f,route,"192.0.2.122","a sign-in whose transaction failed after its session was committed")
        } yield ()
      }.unsafeRunSync()
    }
  }

  // An in-service account's password is verified between two transactions, against the hash the first one read; a hash
  // that was replaced meanwhile is verified again, at most `PasswordDerivations.Maximum` times. Here the hash is replaced
  // before every read of the account's row, by another connection, so each transaction of the sign-in finds a hash that
  // was not verified yet.
  List(Route.Account,Route.Legacy).foreach { route =>
    val path=SignInPath(route,accounts=true)
    test(s"$path: an in-service account's sign-in whose hash is replaced before each of its transactions is given the bound's verifications and then " +
      "answered as the route answers a full gate, 503 with Retry-After; it establishes nothing and keeps its slot, and the next sign-in is served") {
      fixture(Settings(accounts=true,approval=false),now()).use { f =>
        val name=username()
        def hash(): String = f.database.transaction(c => Sql.one(c,"SELECT password_hash FROM ponygirls_imperative_users WHERE id=?",name)(_.getString(1)).get)
        def replace(hash: String): Unit = { f.database.transaction(c => Sql.exec(c,"UPDATE ponygirls_imperative_users SET password_hash=? WHERE id=?",hash,name)); () }
        // Made before the attempt: more hashes of other passwords than the attempt has transactions.
        val others=Vector.tabulate(PasswordDerivations.Maximum+2)(n => Password.hash(s"synthetic replaced password $n".toCharArray))
        val replaced=new AtomicInteger()
        for {
          _ <- f.signup("192.0.2.140",name,requireTotp=false).map(reply => assertEquals(reply.status,200,"the sign-up"))
          stored <- IO.blocking(hash())
          sessionsBefore <- IO.blocking(sessions(f,name))
          (refused,seen) <- f.observed(f.preparing("SELECT * FROM ponygirls_imperative_users WHERE id=?")(() => replace(others(replaced.getAndIncrement())))(
            f.signIn(route,"192.0.2.141",name,imperativePassword)))
          sessionsAfter <- IO.blocking(sessions(f,name))
          _ <- IO {
            assertEquals(refused.status,503,"the sign-in that used up its verifications: the status")
            assert(refused.body==unavailableBody(route),"the sign-in that used up its verifications: the body differs from a full gate's")
            assertEquals(refused.retryAfter,Some(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString),"the sign-in that used up its verifications: Retry-After")
            assert(!refused.cookie,"the sign-in that used up its verifications set a cookie")
            assertEquals(sessionsAfter,sessionsBefore,"the sign-in that used up its verifications established a session")
            // One transaction for each verification it was given, each ended without a write, and the one that asked for one more.
            assertEquals((seen.count(_==Recorded.Began),replaced.get),(PasswordDerivations.Maximum+1,PasswordDerivations.Maximum+1),
              "the transactions of the sign-in, and the hashes it found replaced")
            assertEquals(seen.count { case Recorded.Prepared(sql) => sql.startsWith("UPDATE") || sql.startsWith("INSERT") || sql.startsWith("DELETE"); case _ => false },0,
              "the sign-in that used up its verifications wrote")
          }
          _ <- kept(f,route,"192.0.2.141","a sign-in that used up its verifications")
          // The control: with the hash the sign-up stored, the same sign-in is served.
          _ <- IO.blocking(replace(stored))
          served <- f.signIn(route,"192.0.2.142",name,imperativePassword)
          _ <- IO(signedIn(served,"the next sign-in"))
        } yield ()
      }.unsafeRunSync()
    }
  }

  List(false,true).foreach { accounts =>
    val path=SignInPath(Route.Legacy,accounts)
    test(s"$path: a verification whose database is unavailable answers 503 with Retry-After and keeps its slot") {
      fixture(Settings(accounts,approval=false),now()).use { f => for {
        refused <- f.faulted("SELECT * FROM ponygirls_imperative_users","08006")(f.signIn(Route.Legacy,"192.0.2.130","a","synthetic"))
        _ <- IO {
          assertEquals(refused.status,503,"the status")
          assert(refused.body=="""{"code":"unavailable","message":"database unavailable"}""","the body differs")
          assertEquals(refused.retryAfter,Some("5"),"Retry-After")
          assert(!refused.cookie,"a cookie was set")
        }
        _ <- kept(f,Route.Legacy,"192.0.2.130","a verification whose database is unavailable")
      } yield () }.unsafeRunSync()
    }
  }

  paths.foreach { path =>
    test(s"$path: an attempt that ends signed in gives its slot back; a malformed body, a body that is not JSON, a wrong password, an error and a cancellation keep theirs") {
      fixture(Settings(path.accounts,approval=false),now()).use { f =>
        val route=path.route
        for {
          success <- f.signIn(route,"192.0.2.40","a","synthetic")
          _ <- f.fill(route,"192.0.2.40",AttemptLimiterWindow-1)
          tenth <- f.malformed(route,"192.0.2.40")
          eleventh <- f.malformed(route,"192.0.2.40")
          _ <- IO {
            signedIn(success,"a sign-in")
            assertEquals(tenth.status,400,"the tenth counted attempt after a sign-in is admitted")
            limited(route,eleventh,windowSeconds,"the eleventh counted attempt")
          }
          malformed <- f.malformed(route,"192.0.2.41")
          _ <- IO(assertEquals(malformed.status,400,"a body whose fields are missing")) *> kept(f,route,"192.0.2.41","a body whose fields are missing")
          notJson <- f.notJson(route,"192.0.2.42")
          _ <- IO(assertEquals(notJson.status,400,"a body that is not JSON")) *> kept(f,route,"192.0.2.42","a body that is not JSON")
          wrong <- f.signIn(route,"192.0.2.43","a","wrong synthetic")
          _ <- IO(assertEquals(wrong.status,401,"a wrong password")) *> kept(f,route,"192.0.2.43","a wrong password")
          failed <- f.faulted("SELECT * FROM ponygirls_imperative_users","XX000")(f.signIn(route,"192.0.2.44","a","synthetic"))
          _ <- IO {
            route match {
              case Route.Account => assertEquals((failed.status,failed.retryAfter),(503,Some("5")),"a sign-in whose database statement fails")
              case Route.Legacy => assertEquals(failed.status,500,"a sign-in whose database statement fails")
            }
          } *> kept(f,route,"192.0.2.44","a sign-in whose database statement fails")
          _ <- holding(f)(for {
            cancelled <- f.signIn(route,"192.0.2.45","a","synthetic").start
            waited <- IO.race(cancelled.joinWithNever,occupied(f,CredentialGate.Concurrency+1))
            _ <- IO(assert(waited.isRight,"the sign-in did not wait in the account plane's gate"))
            _ <- cancelled.cancel
          } yield ())
          _ <- kept(f,route,"192.0.2.45","a sign-in cancelled in the gate")
        } yield ()
      }.unsafeRunSync()
    }
  }

  List(Route.Account,Route.Legacy).foreach { route =>
    val path=SignInPath(route,accounts=true)
    test(s"$path: a second factor still required, a pending and a locked account keep the slot; a locked account answers as an unknown name") {
      val totpCode=fixture(Settings(accounts=true,approval=false),now()).use { f =>
        val second=username()
        val locked=username()
        for {
          _ <- f.signup("192.0.2.70",second,requireTotp=true).map(reply => assertEquals(reply.status,200,"the sign-up of an account that requires a second factor"))
          required <- f.signIn(route,"192.0.2.71",second,imperativePassword)
          _ <- IO(assertEquals(required.status,401,"a sign-in without the second factor it requires")) *> kept(f,route,"192.0.2.71","a second factor still required")
          _ <- f.signup("192.0.2.72",locked,requireTotp=false).map(reply => assertEquals(reply.status,200,"the sign-up of an account to lock"))
          _ <- (1 to ponygirls.auth.LockSchedule.Password.threshold).toList.traverse_(n => f.signIn(route,s"198.51.100.$n",locked,"wrong "+imperativePassword).map(reply => assertEquals(reply.status,401,"a wrong password")))
          // The lock lasts a minute from the last failure; the clock moves on 15 s.
          _ <- IO(f.clock.advance(15))
          refused <- f.signIn(route,"192.0.2.73",locked,imperativePassword)
          lockedReply <- f.exchange(route,"192.0.2.74",locked,imperativePassword)
          unknownReply <- f.exchange(route,"192.0.2.75",username(),imperativePassword)
          _ <- IO {
            assertEquals((refused.status,refused.retryAfter,refused.cookie),(401,None,false),"a sign-in of a locked account: (status, Retry-After, cookie)")
            assert(lockedReply==unknownReply,"a sign-in of a locked account: its status, body or headers differ from an unknown name's")
          } *> kept(f,route,"192.0.2.73","a locked account")
        } yield ()
      }
      val pending=fixture(Settings(accounts=true,approval=true),now()).use { f =>
        val applicant=username()
        for {
          _ <- f.signup("192.0.2.80",applicant,requireTotp=false).map(reply => assertEquals(reply.status,202,"an application"))
          refused <- f.signIn(route,"192.0.2.81",applicant,imperativePassword)
          _ <- IO(assertEquals(refused.status,403,"a sign-in of a pending account")) *> kept(f,route,"192.0.2.81","a pending account")
        } yield ()
      }
      (totpCode *> pending).unsafeRunSync()
    }
  }

  test("POST /api/account/v1/login with imperative accounts on: while the password lock holds and the account row cannot be written, every attempt " +
    "with a code answers alike, unavailable with Retry-After and no cookie; one without a code answers as an unknown name; the rows and sessions " +
    "are as before, column for column") {
    // A fixed instant: Auth gives its clock to the imperative core, so every code below is of a known step.
    val start=Instant.parse("2026-11-30T12:00:00Z")
    fixture(Settings(accounts=true,approval=false),start).use { f =>
      val (judged,codeLocked)=(username(),username())
      val otherSecret="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
      val wrong="wrong "+imperativePassword
      val clients=new AtomicInteger(0)
      def client(): String = s"198.51.100.${clients.incrementAndGet()}"
      def code(secret: String): String = Totp.code(Totp.decodeSecret(secret).get,Totp.stepAt(f.clock.instant()))
      /** Every column of the account's row, and every column of each of its sessions; compared, never printed. */
      def stored(id: String): IO[(String,List[String])] = IO.blocking(f.database.transaction(c => (
        Sql.one(c,"SELECT row_to_json(u)::text FROM ponygirls_imperative_users u WHERE id=?",id)(_.getString(1)).get,
        Sql.rows(c,"SELECT row_to_json(s)::text FROM ponygirls_account_sessions s WHERE owner=? ORDER BY 1",id)(_.getString(1)))))
      def lock(id: String): IO[Unit] = (1 to ponygirls.auth.LockSchedule.Password.threshold).toList.traverse_(_ =>
        f.signIn(Route.Account,client(),id,wrong).map(reply => assertEquals(reply.status,401,"a wrong password")))
      val labels=Vector("the code counter locked","a wrong password, a wrong code","the right password, a wrong code","a wrong password, a valid code","both right")
      for {
        _ <- List(judged,codeLocked).traverse_(id => f.signup(client(),id,requireTotp=true).map(reply => assertEquals(reply.status,200,"a sign-up")))
        // The sign-ups spent the current step: the codes below are of the next one.
        _ <- IO(f.clock.advance(Totp.StepSeconds.toLong))
        _ <- IO {
          val enrolled=Totp.decodeSecret(totpSecret).get
          val spent=Totp.stepAt(start)
          assert(Totp.verify(enrolled,code(totpSecret),f.clock.instant(),spent)!=Totp.Verdict.Rejected,"the valid fixture code is not accepted")
          val current=Totp.stepAt(f.clock.instant())
          assert(!(current-1 to current+2).exists(step => Totp.code(enrolled,step)==code(otherSecret)),"the wrong fixture code is one of the enrolled secret's codes")
        }
        _ <- lock(judged) *> lock(codeLocked)
        _ <- (1 to ponygirls.auth.LockSchedule.Totp.threshold).toList.traverse_(_ =>
          f.codeExchange(client(),codeLocked,imperativePassword,code(otherSecret)).map(reply => assertEquals(reply._1,401,"the right password, a wrong code")))
        before <- (stored(judged),stored(codeLocked)).tupled
        attempts <- f.faulted("UPDATE ponygirls_imperative_users","XX000")(for {
          replies <- List(
            f.codeExchange(client(),codeLocked,imperativePassword,code(totpSecret)),
            f.codeExchange(client(),judged,wrong,code(otherSecret)),
            f.codeExchange(client(),judged,imperativePassword,code(otherSecret)),
            f.codeExchange(client(),judged,wrong,code(totpSecret)),
            f.codeExchange(client(),judged,imperativePassword,code(totpSecret))).sequence
          withoutCode <- f.exchange(Route.Account,client(),judged,imperativePassword)
          unknown <- f.exchange(Route.Account,client(),username(),imperativePassword)
        } yield (replies,withoutCode,unknown))
        after <- (stored(judged),stored(codeLocked)).tupled
        _ <- IO {
          val (replies,withoutCode,unknown)=attempts
          labels.zip(replies).foreach { (label,reply) =>
            assert(reply==replies.head,s"under the fault, $label: status ${reply._1}; its reply differs from the first attempt's (status ${replies.head._1})")
          }
          val retryAfter=replies.head._3.collect { case (name,value) if name.equalsIgnoreCase("Retry-After") => value }
          assertEquals((replies.head._1,retryAfter),(503,List("5")),"under the fault: (status, Retry-After)")
          assert(replies.head._2=="""{"error":{"code":"unavailable","message":"unavailable"}}""","under the fault: the body differs from unavailable's")
          assert(withoutCode==unknown,s"under the fault, without a code: status ${withoutCode._1}; its reply differs from an unknown name's (status ${unknown._1})")
          (replies:+withoutCode:+unknown).foreach(reply => assert(!reply._3.exists(_._1.equalsIgnoreCase("Set-Cookie")),s"under the fault: a reply (status ${reply._1}) sets a cookie"))
          List("the account whose factors were judged" -> (before._1,after._1),"the account whose code counter is locked" -> (before._2,after._2)).foreach {
            case (which,((rowBefore,sessionsBefore),(rowAfter,sessionsAfter))) =>
              assert(rowAfter==rowBefore,s"$which: its row differs after the fault")
              assert(sessionsAfter==sessionsBefore,s"$which: its sessions differ after the fault (${sessionsAfter.size} for ${sessionsBefore.size})")
          }
        }
      } yield ()
    }.unsafeRunSync()
  }
}
