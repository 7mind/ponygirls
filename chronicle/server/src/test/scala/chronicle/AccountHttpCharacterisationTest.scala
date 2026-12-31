package chronicle

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import com.comcast.ip4s.*
import distage.*
import izumi.logstage.api.Log
import org.http4s.{Message as _,Http as _,*}
import org.http4s.client.Client
import org.http4s.ember.client.EmberClientBuilder
import org.http4s.ember.server.EmberServerBuilder
import org.typelevel.ci.CIString
import chronicle.api.{ClientEnvelope,LoginRequest,Operation,Result,ServerEnvelope}
import ponygirls.auth.{AccountJson,IndexingPolicy,Secrets,Totp}
import java.lang.reflect.{InvocationHandler,InvocationTargetException,Method as JavaMethod,Proxy}
import java.nio.charset.StandardCharsets
import java.sql.{Connection,Driver,DriverManager,DriverPropertyInfo,SQLException}
import java.time.Instant
import java.util.{Properties,UUID}
import java.util.concurrent.{CompletableFuture,CompletionStage,LinkedBlockingQueue,TimeUnit}
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*
import scala.concurrent.duration.*

/** Characterisation of Chronicle's account routes served through the shared dispatcher, as they are before the account
  * reply writer is shared (stage 5 of the account HTTP deduplication): the exact `Set-Cookie` strings of a set and a
  * cleared session, statuses, literal bodies and every response header with its order and multiplicity, `Retry-After`
  * on every `429` and `503`, the `account security` line and its position after the commit of the transaction that
  * caused it, the boundary's refusals, the cookie selection, the body rule per route, and the transactions and
  * statements each request takes. Expected bodies, cookies and lines are literals of the cases. Assertions on a header, a
  * body, a cookie or a log line report fixed messages and never their values; statuses and counts are compared as numbers.
  * The cases named "fix 3" pin the session cookie's name per mode (`__Host-chronicle` with `secureCookies`,
  * `chronicle_session` without) and that only that mode's name is read.
  *
  * The clock: since fix 1 part B, Chronicle's account attempt window and its second-factor and lock checks read the clock
  * of its wiring (`Auth`'s `clock`, which `AccountPlane.resource` receives too); the fixture gives `Auth` a controlled one
  * that moves only when a case moves it. The `429`'s `Retry-After` is pinned exactly, and TOTP codes are computed for the
  * controlled clock's instant: a sign-up's code for its step, a wrong code as one matching no step within ten of it.
  *
  * PostgreSQL only: the routes are built on Auth, which is built on Database until slice F5; a storage failure is a SQLSTATE
  * the recorded driver injects.
  */
final class AccountHttpCharacterisationTest extends munit.FunSuite {
  override val munitTimeout=90.seconds
  private val root="/api/account/v1"
  private val imperativePassword="synthetic imperative"
  private val totpSecret="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val httpsOrigin="https://127.0.0.1:8448"

  /** What the recorded account database and the logger saw, in one order. */
  private enum Recorded {
    case Began(connection: Int)
    case Prepared(connection: Int,sql: String)
    case Committed(connection: Int)
    case RolledBack(connection: Int)
    case Logged(level: Log.Level,text: String,names: List[String])
  }
  /** A JDBC driver in front of PostgreSQL's for the account database of `Auth`: it records each transaction's start
    * (auto-commit off), each statement prepared, each commit and rollback once it returned; while `fault` is armed, preparing
    * a statement that starts with its text fails with its SQLSTATE before anything reaches the database. */
  private final class Recorder extends Driver {
    private val prefix="jdbc:chronicle-account-characterisation:"
    private val connections=new AtomicInteger()
    val events=new ConcurrentLinkedQueue[Recorded]()
    @volatile var fault: Option[(String,String)]=None
    def url(original: String): String=prefix+original
    def recorded: Vector[Recorded]=events.asScala.toVector
    def acceptsURL(url: String): Boolean=url.startsWith(prefix)
    def connect(url: String,properties: Properties): Connection =
      if(!acceptsURL(url)) null else {
        val delegate=DriverManager.getConnection(url.stripPrefix(prefix),properties)
        val id=connections.incrementAndGet()
        Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),new InvocationHandler {
          def invoke(proxy: AnyRef,method: JavaMethod,args: Array[AnyRef]): AnyRef = {
            val arguments=if(args==null) Array.empty[AnyRef] else args
            if(method.getName=="prepareStatement") {
              val sql=arguments(0).asInstanceOf[String]
              events.add(Recorded.Prepared(id,sql))
              fault.filter((start,_) => sql.startsWith(start)).foreach((_,state) => throw new SQLException("synthetic fault",state))
            }
            val result=try method.invoke(delegate,arguments*) catch { case e: InvocationTargetException => throw e.getCause }
            method.getName match {
              case "setAutoCommit" if arguments(0)==java.lang.Boolean.FALSE => events.add(Recorded.Began(id))
              case "commit" if arguments.isEmpty => events.add(Recorded.Committed(id))
              case "rollback" if arguments.isEmpty => events.add(Recorded.RolledBack(id))
              case _ => ()
            }
            result
          }
        }).asInstanceOf[Connection]
      }
    def getPropertyInfo(url: String,properties: Properties): Array[DriverPropertyInfo]=Array.empty
    def getMajorVersion: Int=1
    def getMinorVersion: Int=0
    def jdbcCompliant: Boolean=false
    def getParentLogger: java.util.logging.Logger=java.util.logging.Logger.getLogger("chronicle.test.account")
  }
  /** Log lines as the code interpolated them, with their level and argument names, into the recorder's order. */
  private def logger(recorder: Recorder): logstage.IzLogger = logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
    def flush(entry: Log.Entry): Unit = {
      val text=entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)),"","").map(_+_).mkString
      recorder.events.add(Recorded.Logged(entry.context.dynamic.level,text,entry.message.args.map(_.name).toList))
      ()
    }
  }))

  private final case class Reply(status: Int,bytes: Array[Byte],headers: Vector[(String,String)],method: String,path: String) {
    def body: String=UebaClient.project(path,method,status,bytes)
    def setCookies: Vector[String]=headers.collect { case (name,value) if name.equalsIgnoreCase("Set-Cookie") => value }
    def cookie: String=setCookies.head.takeWhile(_!=';')
    def secret: String=cookie.drop(cookie.indexOf('=')+1)
  }
  private final case class Settings(accounts: Boolean,approval: Boolean,secure: Boolean)
  /** The clock `Auth` reads: it moves only when a case moves it. */
  private final class TestClock(start: Instant) extends java.time.Clock {
    @volatile private var now: Instant=start
    def advance(seconds: Long): Unit = now=now.plusSeconds(seconds)
    def getZone: java.time.ZoneId = java.time.ZoneOffset.UTC
    override def withZone(zone: java.time.ZoneId): java.time.Clock = this
    override def instant(): Instant = now
  }
  private final case class Fixture(config: Config,services: PostgresTestServices,recorder: Recorder,client: Client[IO],base: String,clock: TestClock) {
    val authority: String=java.net.URI.create(config.allowedOrigin).getRawAuthority
    private def run(request: Request[IO]): IO[Reply] = client.run(request).use(r => r.body.compile.to(Array).map(bytes =>
      Reply(r.status.code,bytes,r.headers.headers.map(h => h.name.toString -> h.value).toVector,request.method.name,request.uri.path.renderString))).timeout(10.seconds)
    /** Exactly `headers` beside the entity's length and UEBA Accept: no other `Content-Type`. */
    def send(method: Method,path: String,body: String,headers: List[(String,String)]): IO[Reply] = {
      val bare=Request[IO](method,Uri.unsafeFromString(base+path))
      val supplied=headers.map((k,v) => Header.Raw(CIString(k),v))
      val request=if(UebaClient.domain(path)) {
        val req=bare.withHeaders(Headers(supplied))
        if(path=="/api/jobs/v1" || path=="/api/collector/progress") req.withEntity(Array.emptyByteArray).putHeaders(UebaClient.accept,UebaClient.content)
        else UebaClient.request(req,body)
      } else if(path.startsWith(root)) UebaClient.account(bare,body,headers)
      else {
        val entity=bare.withEntity(body)
        entity.withHeaders(Headers(entity.headers.headers.filterNot(_.name==CIString("Content-Type"))++supplied))
      }
      run(request)
    }
    def browser(cookie: Option[String]): List[(String,String)] =
      List("Host"->authority,"Origin"->config.allowedOrigin,"Content-Type"->UebaClient.media)++cookie.map("Cookie"->_)
    def get(path: String,cookie: Option[String]): IO[Reply]=send(Method.GET,root+path,"",browser(cookie))
    def post(path: String,cookie: Option[String],actor: Option[String],body: String): IO[Reply] =
      send(Method.POST,root+path,body,browser(cookie)++actor.map(id => "X-Account-Actor"->AccountJson.actor(id)))
    def login(name: String,password: String): IO[Reply]=post("/login",None,None,s"""{"login":"$name","password":"$password"}""")
    def signup(name: String): IO[Reply] = IO(Totp.code(Totp.decodeSecret(totpSecret).get,Totp.stepAt(clock.instant()))).flatMap { code =>
      post("/signup",None,None,s"""{"username":"$name","email":"$name@example.test","password":"$imperativePassword","totpSecret":"$totpSecret","totpCode":"$code","requireTotp":false}""")
    }
    def recover(name: String,code: String): IO[Reply] =
      post("/recover",None,None,s"""{"username":"$name","totp":"$code","password":"$imperativePassword"}""")
    /** A GET whose body is `bytes`, sent chunked: no `Content-Length`. */
    def streamed(path: String,bytes: Array[Byte],headers: List[(String,String)]): IO[Reply] = {
      val request=Request[IO](Method.GET,Uri.unsafeFromString(base+root+path)).withBodyStream(fs2.Stream.emits(bytes.toSeq).covary[IO])
        .withHeaders(Headers((headers:+("Transfer-Encoding"->"chunked")).map((k,v) => Header.Raw(CIString(k),v))))
      run(request.putHeaders(UebaClient.accept))
    }
    /** `io` while preparing a statement that starts with `sql` fails with SQLSTATE `state`. */
    def faulted[A](sql: String,state: String)(io: IO[A]): IO[A] =
      Resource.make(IO { recorder.fault=Some(sql -> state) })(_ => IO { recorder.fault=None }).use(_ => io)
    /** What the recorder saw while `io` ran, `io`'s reply read completely. */
    def observed(io: IO[Reply]): IO[(Reply,Vector[Recorded])] = for {
      before <- IO(recorder.recorded.size)
      reply <- io
      seen <- IO(recorder.recorded.drop(before))
    } yield (reply,seen)
  }
  private def username(): String="u"+java.util.UUID.randomUUID().toString.take(8)
  /** A synthetic accounts key file, removed on release; a write that fails removes it at once. */
  private def accountsKey: Resource[IO,java.nio.file.Path] = Resource.make(IO.blocking {
    val key=java.nio.file.Files.createTempFile("chronicle-accounts-",".key")
    try {
      java.nio.file.Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
      java.nio.file.Files.writeString(key,Wire.secret())
      key
    } catch { case failure: Throwable => java.nio.file.Files.deleteIfExists(key); throw failure }
  })(key => IO.blocking(java.nio.file.Files.deleteIfExists(key)).void)
  private def imperativeAccounts(key: java.nio.file.Path,requireApproval: Boolean): AccountsConfig =
    AccountsConfig(true,Some(key.toString),SignupConfig(true,requireApproval,AccountsConfig.defaultMaxUsers),EnrollmentConfig(false,AccountsConfig.defaultEnrollmentTtlSeconds),None,Nil)
  private def clearImperative(database: Database): Unit = database.transaction { c =>
    List("ponygirls_account_sessions","ponygirls_account_tokens","ch_owner_targets").foreach(table => Sql.exec(c,s"DELETE FROM $table WHERE owner IN(SELECT id FROM ponygirls_imperative_users)"))
    Sql.exec(c,"DELETE FROM ch_users WHERE id IN(SELECT id FROM ponygirls_imperative_users)")
    Sql.exec(c,"DELETE FROM ponygirls_imperative_users")
  }
  private def clearIndexing(database: Database): Unit = database.transaction(c => Sql.exec(c,"DELETE FROM ponygirls_indexing_preferences"))
  private def fixture(settings: Settings): Resource[IO,Fixture] = for {
    base <- Resource.eval(IO {
      if(!sys.env.contains("CHRONICLE_TEST_JDBC"))
        fail("PostgreSQL required: run chronicle/scripts/test-postgres.sh (or chronicle/scripts/test.sh backend), which owns the clusters and sets CHRONICLE_TEST_JDBC")
      Fixtures.config()
    })
    key <- if(settings.accounts) accountsKey.map(Some(_)) else Resource.pure[IO,Option[java.nio.file.Path]](None)
    accounts=key.map(imperativeAccounts(_,settings.approval))
    config=base.copy(allowedOrigin=if(settings.secure) httpsOrigin else base.allowedOrigin,secureCookies=settings.secure,accounts=accounts,
      indexingPolicy=IndexingPolicy(false,true,false),users=base.users.map(user => user.copy(admin=user.id=="a")))
    recorder <- Resource.make(IO { val recorder=new Recorder; DriverManager.registerDriver(recorder); recorder })(recorder => IO(DriverManager.deregisterDriver(recorder)))
    recorded <- Resource.make(IO.blocking(Fixtures.database(config.copy(jdbcUrl=recorder.url(config.jdbcUrl)),IndexProfileCatalog.current(config))))(db => IO.blocking(db.close()))
    clock=new TestClock(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
    runtimeClient <- EmberClientBuilder.default[IO].build
    services <- {
      val module=PostgresTestGraph.module.overriddenBy(new ModuleDef {
        make[Config].fromValue(config); make[EmbeddingIdentity].fromValue(ModelFixtures.declared(config))
        make[Client[IO]].fromValue(runtimeClient)
        make[logstage.IzLogger].fromValue(logger(recorder))
        make[Auth].from { (jobs: JobBudget) => new Auth(recorded,config,jobs,clock) }
      })
      PostgresTestGraph.produce[PostgresTestServices](module).toCats[IO]
    }
    _ <- Resource.eval(IO.blocking {
      services.database.initialize()
      services.database.transaction(c => Sql.exec(c,"TRUNCATE ponygirls_account_tokens,ponygirls_account_sessions,ch_mutations CASCADE"))
      services.database.initialize()
    })
    // Indexing choices outlive a fixture otherwise: every case starts and ends without any.
    _ <- Resource.make(IO.blocking(clearIndexing(services.database)))(_ => IO.blocking(clearIndexing(services.database)))
    _ <- if(accounts.isEmpty) Resource.unit[IO] else Resource.make(IO.blocking(clearImperative(services.database)))(_ => IO.blocking(clearImperative(services.database)))
    plane <- services.http.accountPlane
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpWebSocketApp(ws => services.http.routes(ws,plane).orNotFound).build
    client <- EmberClientBuilder.default[IO].build
  } yield Fixture(config,services,recorder,client,s"http://127.0.0.1:${server.address.getPort}",clock)

  // ---- expectations, literally ----
  private def failureBody(code: String): String = s"""{"error":{"code":"$code","message":"${code.replace('-',' ')}"}}"""
  private def user(id: String): String = s"""{"id":"$id","login":"$id","displayName":"$id","actor":"${AccountJson.actor(id)}"}"""
  private type ExpectedHeaders = Reply => Vector[(String,String)]
  /** Assert the exact bytes of the fixture's JSON projection and all headers without the server's `Date`.
    * Account cookies and retry delays are attached to the local answer before UEBA delivery. */
  private def jsonHeaders(body: String,more: (String,String)*): ExpectedHeaders = reply => {
    if(reply.path=="/mcp") Vector("Connection"->"keep-alive","Content-Length"->body.getBytes(StandardCharsets.UTF_8).length.toString,"Content-Type"->"application/json","Cache-Control"->"no-store")++more
    else {
      val bytes=ponygirls.auth.http4s.AccountWire.encodeResponse(reply.method,reply.path,reply.status,Wire.parse(body))
      assert(reply.bytes.sameElements(bytes),"the account response bytes differ")
      Vector("Connection"->"keep-alive","Cache-Control"->"no-store")++more++Vector("Content-Length"->bytes.length.toString,"Content-Type"->UebaClient.media)
    }
  }
  private def binaryHeaders(bytes: Array[Byte],more: (String,String)*): ExpectedHeaders = reply => {
    assert(reply.bytes.sameElements(bytes),"the domain response bytes differ")
    Vector("Connection"->"keep-alive","Content-Length"->bytes.length.toString,"Content-Type"->UebaClient.media,"Cache-Control"->"no-store")++more
  }
  /** 400 days in seconds, written out: the persistent cookie's lifetime. */
  private def setCookie(secret: String,secure: Boolean): String =
    s"${cookieName(secure)}=$secret; Max-Age=34560000; Path=/; SameSite=Strict${if(secure) "; Secure" else ""}; HttpOnly"
  private def clearedCookie(secure: Boolean): String =
    s"${cookieName(secure)}=; Max-Age=0; Path=/; SameSite=Strict${if(secure) "; Secure" else ""}; HttpOnly"
  /** The session cookie's name, written out: `__Host-` with `secureCookies` (HTTPS), the unprefixed name without. */
  private def cookieName(secure: Boolean): String = if(secure) "__Host-chronicle" else "chronicle_session"
  /** The profile of the declared administrator `a` (enrollment off). */
  private val adminProfile: String = s"""{"user":${user("a")},"source":"declarative","admin":true,"email":null,"totp":{"required":false,"state":"none"},"manage":{"email":false,"password":false,"totp":false,"users":true,"enrollment":false,"reset":true}}"""
  /** The profile of an imperative account signed up by the cases (no TOTP requirement, not an administrator). */
  private def imperativeProfile(name: String): String =
    s"""{"user":${user(name)},"source":"imperative","admin":false,"email":"$name@example.test","totp":{"required":false,"state":"ok"},"manage":{"email":true,"password":true,"totp":true,"users":false,"enrollment":false,"reset":false}}"""
  /** The account read of a declared user without accounts on: no configured or issued token. */
  private def accountRead(id: String): String = s"""{"user":${user(id)},"tokens":[],"scopes":["Ingest","Read","Raw"]}"""
  /** The policy of the fixture's accounts: sign-up on without approval, enrollment off, the issuer named by its origin. */
  private val policyBody: String = """{"signup":true,"approval":false,"enrollment":false,"reset":true,"issuer":"Chronicle (127.0.0.1)","username":{"pattern":"^[a-z][a-z0-9_-]{2,31}$"},"password":{"minLength":12,"maxLength":1024},"totp":{"algorithm":"SHA1","digits":6,"period":30,"secretBytes":20}}"""
  /** The user list of the fixture: the declared users `a` (administrator), `b` and `c`, no imperative account. */
  private val usersBody: String = {
    def declared(id: String,admin: Boolean): String =
      s"""{"id":"$id","login":"$id","displayName":"$id","type":"human","source":"declarative","status":"active","admin":$admin,"email":null,"createdAt":null,"createdVia":null,"createdBy":null,"approvedBy":null,"totpRequired":null,"totpState":"none","locked":false,"pendingEnrollment":null}"""
    s"""{"users":[${declared("a",true)},${declared("b",false)},${declared("c",false)}]}"""
  }
  /** `a`'s indexing state under the fixture's policy (off by default, opt-in allowed), before and after choosing it. */
  private val adminIndexing: String = """{"userId":"a","admin":true,"allowOptIn":true,"allowOptOut":false,"defaultEnabled":false,"enabled":false,"choice":"inherit","override":"inherit"}"""
  private val adminIndexingEnabled: String = """{"userId":"a","admin":true,"allowOptIn":true,"allowOptOut":false,"defaultEnabled":false,"enabled":true,"choice":"enabled","override":"inherit"}"""
  /** `cookie` authenticates the account whose profile is `profile`: its profile read answers exactly that. */
  private def authenticates(f: Fixture,cookie: String,profile: String,what: String): IO[Unit] =
    f.get("/profile",Some(cookie)).map(reply => exactly(reply,200,profile,jsonHeaders(profile),s"$what: the profile its cookie reads"))
  /** The `account security` lines of `seen`: exactly `expected` (level info, argument `fields`), in order; their positions. */
  private def security(seen: Vector[Recorded],expected: Vector[String],what: String): Vector[Int] = {
    val found=seen.zipWithIndex.collect { case (line: Recorded.Logged,at) if line.text.startsWith("account security") => (line,at) }
    assert(found.map(_._1)==expected.map(text => Recorded.Logged(Log.Level.Info,text,List("fields"))),s"$what: the security lines differ in text, level, argument, order or number")
    found.map(_._2)
  }
  /** A six-digit code that matches no TOTP step within ten of `at`'s for `secret`. */
  private def wrongCode(secret: String,at: Instant): String = {
    val key=Totp.decodeSecret(secret).get
    val now=Totp.stepAt(at)
    val near=(now-10 to now+10).map(Totp.code(key,_)).toSet
    Iterator.from(0).map(n => f"$n%06d").find(code => !near(code)).get
  }
  /** A token of `owner` written by hand into the shared account table, with these texts as its scopes: the secret. */
  private def handWritten(c: Connection,owner: String,scopes: List[String]): String = {
    val secret=Wire.secret()
    Sql.exec(c,"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,scopes) VALUES(?,?,?,'written by hand',now(),?::text[])",UUID.randomUUID().toString,owner,Wire.hash(secret),scopes.mkString("{",",","}"))
    secret
  }
  private def exactly(reply: Reply,status: Int,body: String,headers: ExpectedHeaders,what: String): Unit = {
    assert(reply.status==status,s"$what: the status differs")
    if(reply.path.startsWith(root)) assert(Wire.parse(reply.body)==Wire.parse(body),s"$what: the decoded body differs")
    else assert(reply.body==body,s"$what: the body differs")
    // Ember's server writes one `Date` first, the time of the answer.
    assert(reply.headers.headOption.exists(_._1=="Date") && reply.headers.count(_._1.equalsIgnoreCase("Date"))==1,s"$what: not exactly one Date, first")
    val expected=headers(reply)
    assert(reply.headers.tail==expected,s"$what: the headers differ in name, value, order or number: ${reply.headers.tail.map(_._1)} vs ${expected.map(_._1)}")
  }
  private def lines(seen: Vector[Recorded],start: String): Vector[Recorded.Logged] =
    seen.collect { case line: Recorded.Logged if line.text.startsWith(start) => line }
  /** (transactions begun, statements prepared other than the pool's reset at each borrow) */
  private def work(seen: Vector[Recorded]): (Int,Int) =
    (seen.count { case Recorded.Began(_) => true; case _ => false },seen.count { case Recorded.Prepared(_,sql) => sql!=Fixtures.runtimeSetupSql; case _ => false })
  private def write(sql: String): Boolean = { val verb=sql.trim.takeWhile(_!=' ').toUpperCase; Set("INSERT","UPDATE","DELETE")(verb) }
  /** Every transaction of `seen` that prepared a write ended by a commit that returned before the line at `line`; there is
    * at least one. */
  private def committedBefore(seen: Vector[Recorded],line: Int,what: String): Unit = {
    val writes=seen.zipWithIndex.collect { case (Recorded.Prepared(connection,sql),index) if write(sql) => connection -> index }
    assert(writes.nonEmpty,s"$what: the request wrote nothing")
    writes.foreach { (connection,index) =>
      val end=seen.zipWithIndex.drop(index).collectFirst {
        case (Recorded.Committed(`connection`),at) => true -> at
        case (Recorded.RolledBack(`connection`),at) => false -> at
      }
      assert(end.exists((committed,at) => committed && at<line),s"$what: a write's transaction did not commit before the line")
    }
  }

  List(false,true).foreach { secure =>
    test(s"a session the dispatcher sets: exact Set-Cookie, status, body and headers of a declared sign-in, an imperative sign-up and sign-in (secureCookies=$secure)") {
      fixture(Settings(accounts=true,approval=false,secure=secure)).use { f => for {
        declared <- f.login("a","synthetic")
        name <- IO(username())
        signedUp <- f.signup(name)
        imperative <- f.login(name,imperativePassword)
        profile <- f.get("/profile",Some(imperative.cookie))
        declaredProfile <- f.get("/profile",Some(declared.cookie))
        upProfile <- f.get("/profile",Some(signedUp.cookie))
        _ <- IO {
          List(declared,signedUp,imperative).foreach(reply => assert(reply.setCookies.size==1 && Secrets.canonical(reply.secret),"one cookie with a canonical secret"))
          val declaredBody=s"""{"user":${user("a")}}"""
          exactly(declared,200,declaredBody,jsonHeaders(declaredBody,"Set-Cookie"->setCookie(declared.secret,secure)),"declared sign-in")
          val signedUpBody=s"""{"status":"active","user":${user(name)}}"""
          exactly(signedUp,200,signedUpBody,jsonHeaders(signedUpBody,"Set-Cookie"->setCookie(signedUp.secret,secure)),"imperative sign-up")
          val imperativeBody=s"""{"user":${user(name)}}"""
          exactly(imperative,200,imperativeBody,jsonHeaders(imperativeBody,"Set-Cookie"->setCookie(imperative.secret,secure)),"imperative sign-in")
          // A reply that keeps the cookie sets none; each cookie set above reads its own account's profile.
          exactly(declaredProfile,200,adminProfile,jsonHeaders(adminProfile),"the declared sign-in's cookie")
          exactly(upProfile,200,imperativeProfile(name),jsonHeaders(imperativeProfile(name)),"the sign-up's cookie")
          exactly(profile,200,imperativeProfile(name),jsonHeaders(imperativeProfile(name)),"the imperative sign-in's cookie")
        }
      } yield () }.unsafeRunSync()
    }
  }

  List(false,true).foreach { secure =>
    test(s"a cleared session: exact Set-Cookie of the account and the legacy sign-out, and of the account sign-in without the dispatcher (secureCookies=$secure)") {
      fixture(Settings(accounts=false,approval=false,secure=secure)).use { f => for {
        a <- f.login("a","synthetic")
        b <- f.login("b","synthetic")
        aRead <- f.get("",Some(a.cookie))
        bRead <- f.get("",Some(b.cookie))
        out <- f.post("/logout",Some(a.cookie),Some("a"),"{}")
        legacy <- f.send(Method.POST,"/api/logout","",f.browser(Some(b.cookie)))
        _ <- IO {
          val aBody=s"""{"user":${user("a")}}"""
          exactly(a,200,aBody,jsonHeaders(aBody,"Set-Cookie"->setCookie(a.secret,secure)),"account sign-in without the dispatcher")
          // Each cookie reads its own account (accounts off: the account read, which renews the cookie).
          exactly(aRead,200,accountRead("a"),jsonHeaders(accountRead("a"),"Set-Cookie"->setCookie(a.secret,secure)),"a's cookie")
          exactly(bRead,200,accountRead("b"),jsonHeaders(accountRead("b"),"Set-Cookie"->setCookie(b.secret,secure)),"b's cookie")
          exactly(out,200,"""{"ok":true}""",jsonHeaders("""{"ok":true}""","Set-Cookie"->clearedCookie(secure)),"account sign-out")
          exactly(legacy,200,"{}",binaryHeaders(ponygirls.wire.Ueba.encode(api.LogoutAck.codecUeba,api.LogoutAck()),"Set-Cookie"->clearedCookie(secure)),"legacy sign-out")
        }
      } yield () }.unsafeRunSync()
    }
  }

  // A configured account's sign-in only inserts a session: it does not end the one its request presented (an in-service
  // account's sign-in does). Behaviour from before fix 1, pinned on both routes in both modes.
  List(false,true).foreach { accounts =>
    test(s"a configured account's sign-in with a live cookie leaves that cookie's session valid, on both routes (accounts=$accounts)") {
      fixture(Settings(accounts=accounts,approval=false,secure=false)).use { f => for {
        first <- f.login("a","synthetic")
        account <- f.post("/login",Some(first.cookie),None,"""{"login":"a","password":"synthetic"}""")
        afterAccount <- f.get("",Some(first.cookie))
        legacy <- f.send(Method.POST,"/api/login",Wire.encode(LoginRequest.codecJson,LoginRequest("a","synthetic")).noSpaces,f.browser(Some(first.cookie)))
        afterLegacy <- f.get("",Some(first.cookie))
        _ <- IO {
          List(first,account,legacy).foreach(reply => assert(reply.status==200 && reply.setCookies.size==1,"a sign-in that sets one cookie"))
          assert(account.secret!=first.secret && legacy.secret!=first.secret,"each sign-in sets a session of its own")
          assert(readUser(afterAccount)=="200 a","the earlier cookie no longer authenticates after the account sign-in")
          assert(readUser(afterLegacy)=="200 a","the earlier cookie no longer authenticates after the legacy sign-in")
        }
      } yield () }.unsafeRunSync()
    }
  }

  // The other half, which no case pinned before the credential store's move (slice C1): an in-service (imperative) account's
  // sign-in ends the live session its request presented, its own or another account's. The shared core hands the presented
  // secret to Chronicle's sessions as `replaced` (ImperativeAccounts.establish), and ChronicleSessions.establish (Auth.scala)
  // passes it on to the library's, which after its insert ends the session of that secret when it is live, whoever owns
  // it (before the sessions moved: `DELETE FROM ch_sessions s USING ch_users u WHERE s.hash=? AND u.id=s.owner AND <the
  // session is live>`, which named no owner). Both routes hand the secret over: the dispatcher's request (`sessionSecret`)
  // and Auth.legacyLogin (`previous`). A refused sign-in ends nothing, and no session but the presented one ends.
  test("an imperative account's sign-in with a live cookie ends that cookie's session, its own or a configured account's, on both routes; a refused sign-in ends none") {
    fixture(Settings(accounts=true,approval=false,secure=false)).use { f =>
      def account(name: String,password: String,cookie: String): IO[Reply] = f.post("/login",Some(cookie),None,s"""{"login":"$name","password":"$password"}""")
      def legacy(name: String,password: String,cookie: String): IO[Reply] =
        f.send(Method.POST,"/api/login",Wire.encode(LoginRequest.codecJson,LoginRequest(name,password)).noSpaces,f.browser(Some(cookie)))
      def reads(cookies: Reply*): IO[List[String]] = cookies.toList.traverse(reply => f.get("",Some(reply.cookie)).map(readUser))
      for {
        name <- IO(username())
        own <- f.signup(name)
        configured <- f.login("a","synthetic")
        // Refused: a wrong password, on each route, each presenting a live session.
        wrongAccount <- account(name,"wrong "+imperativePassword,own.cookie)
        wrongLegacy <- legacy(name,"wrong "+imperativePassword,configured.cookie)
        afterRefused <- reads(own,configured)
        // Its own session presented on the account route, then the session that set on the legacy route.
        second <- account(name,imperativePassword,own.cookie)
        afterSecond <- reads(own,second,configured)
        third <- legacy(name,imperativePassword,second.cookie)
        afterThird <- reads(second,third,configured)
        // A configured account's session presented on the account route, and another of its sessions on the legacy route.
        fourth <- account(name,imperativePassword,configured.cookie)
        afterFourth <- reads(configured,fourth,third)
        again <- f.login("a","synthetic")
        fifth <- legacy(name,imperativePassword,again.cookie)
        afterFifth <- reads(again,fifth,fourth,third)
        _ <- IO {
          assertEquals(List(wrongAccount.status,wrongLegacy.status),List(401,401))
          assert(wrongAccount.setCookies.isEmpty && wrongLegacy.setCookies.isEmpty,"a refused sign-in set a cookie")
          assertEquals(afterRefused,List(s"200 $name","200 a"),"the presented sessions after the refused sign-ins")
          List(own,configured,second,third,fourth,again,fifth).foreach(reply => assert(reply.status==200 && reply.setCookies.size==1,"a sign-in that sets one cookie"))
          assert(List(own,configured,second,third,fourth,again,fifth).map(_.secret).distinct.size==7,"each sign-in sets a session of its own")
          assertEquals(afterSecond,List("401 -",s"200 $name","200 a"),"its own session presented on the account route: that session, the new one, another account's")
          assertEquals(afterThird,List("401 -",s"200 $name","200 a"),"its own session presented on the legacy route: that session, the new one, another account's")
          assertEquals(afterFourth,List("401 -",s"200 $name",s"200 $name"),"a configured account's session presented on the account route: that session, the new one, the account's earlier one")
          assertEquals(afterFifth,List("401 -",s"200 $name",s"200 $name",s"200 $name"),"a configured account's session presented on the legacy route: that session, the new one, the account's earlier ones")
        }
      } yield ()
    }.unsafeRunSync()
  }

  // Pinned before the credential store's move (slice C1): the revoke route reads its path's id as a UUID before it looks any
  // token up (Auth.revokeAccountToken: `scala.util.Try(UUID.fromString(id)).getOrElse(throw DomainError("not-found","token not
  // found"))`, after the session, the owner's mutex and the actor). A text that is no UUID answers as an unknown token does and
  // names no token: the standard id of the shared account library (`issued-` and a UUID) is such a text here. What is compared
  // is the UUID and not its text: java.util.UUID reads the hex digits in either case, so the id in upper case names the token.
  test("a token id that is no UUID is not-found on the revoke route, as an unknown token's is: status, literal body, headers, no cookie, nothing revoked; the id in upper case names the token") {
    fixture(Settings(accounts=false,approval=false,secure=false)).use { f =>
      /** The status of a `whoami` over MCP with the bearer `secret`. */
      def bearer(secret: String): IO[Int] = f.send(Method.POST,"/mcp","""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"whoami","arguments":{}}}""",
        List("Origin"->f.config.allowedOrigin,"Content-Type"->"application/json","Accept"->"application/json, text/event-stream","Authorization"->s"Bearer $secret")).map(_.status)
      for {
        a <- f.login("a","synthetic")
        revoke=(id: String) => f.post(s"/tokens/$id/revoke",Some(a.cookie),Some("a"),"{}")
        // Three tokens, for one whose id has a letter among its hex digits (all but three in ten million ids have one).
        issued <- List("first","second","third").traverse(name => f.post("/tokens",Some(a.cookie),Some("a"),s"""{"name":"$name","scopes":["Read"]}"""))
        tokens <- IO(issued.map { reply =>
          val json=Wire.parse(reply.body).hcursor
          (json.downField("token").get[String]("id").fold(_ => fail("the issue answered no id"),identity),json.get[String]("secret").fold(_ => fail("the issue answered no secret"),identity))
        })
        chosen <- IO(tokens.find((id,_) => id!=id.toUpperCase).getOrElse(fail("no issued id has a letter")))
        id=chosen._1
        refused <- List(
          "a word" -> "nope",
          "the shared library's standard id" -> s"issued-$id",
          "the id without its hyphens" -> id.replace("-",""),
          "the id and a digit more" -> (id+"0"),
          "the id with a letter that is no hex digit" -> (id.init+"g"),
          "an unknown UUID" -> UUID.randomUUID().toString
        ).traverse((what,text) => revoke(text).map(what -> _))
        afterRefused <- tokens.traverse((_,secret) => bearer(secret))
        upper <- revoke(id.toUpperCase)
        afterUpper <- tokens.traverse((_,secret) => bearer(secret))
        _ <- IO {
          assert(issued.forall(_.status==200) && tokens.map(_._1).distinct.size==3 && tokens.forall((id,_) => id==UUID.fromString(id).toString),"three tokens issued, their ids canonical UUIDs")
          refused.foreach((what,reply) => exactly(reply,404,failureBody("not-found"),jsonHeaders(failureBody("not-found")),what))
          assertEquals(afterRefused,List(200,200,200),"every token authenticates after the refused revocations")
          exactly(upper,200,"""{"ok":true}""",jsonHeaders("""{"ok":true}""","Set-Cookie"->setCookie(a.secret,false)),"the revocation by the id in upper case")
          assertEquals(afterUpper,tokens.map((other,_) => if(other==id) 401 else 200),"the token of that id is revoked, and no other")
        }
      } yield ()
    }.unsafeRunSync()
  }

  // Pinned through the tokens' move (slice C2b), for a row that no server writes: a stored token whose scopes hold a text
  // that is no scope of Chronicle's. Before the move such a row failed the typed decode of its `info` (`Wire.decode`:
  // `invalid`, "invalid payload") where the row was read: at the resolution of its secret, and in its owner's list.
  // Since the move the scopes are texts of the shared account library's row, which Chronicle reads into its typed
  // scopes at the same two places, with the same refusal (ChronicleAccounts.granted). The shared library's own default
  // scope, `api`, is such a text. The job-operation right is no typed scope either, and is not one of these: it is
  // kept beside them (JobOperationsHttpTest).
  test("a stored token whose scopes hold a text that is no scope of Chronicle's is 400 invalid \"invalid payload\" at its resolution, on every bearer route, for the shared library's scope api and for an unknown text beside a known one: status, literal body, headers, no cookie; a token of the same owner beside it authenticates") {
    fixture(Settings(accounts=false,approval=false,secure=false)).use { f =>
      val whoami="""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"whoami","arguments":{}}}"""
      def bearer(path: String,body: String,secret: String): IO[Reply] = f.send(Method.POST,path,body,
        List("Origin"->f.config.allowedOrigin,"Content-Type"->"application/json","Accept"->"application/json, text/event-stream","Authorization"->s"Bearer $secret"))
      for {
        b <- f.login("b","synthetic")
        issued <- f.post("/tokens",Some(b.cookie),Some("b"),"""{"name":"beside","scopes":["Read"]}""")
        beside <- IO(Wire.parse(issued.body).hcursor.get[String]("secret").fold(_ => fail("the issue answered no secret"),identity))
        written <- IO.blocking(f.services.database.transaction(c => List(List("api"),List("Read","Custom")).map(scopes => handWritten(c,"b",scopes))))
        mcp <- written.traverse(secret => bearer("/mcp",whoami,secret))
        jobs <- written.traverse(secret => bearer("/api/jobs/v1","{}",secret))
        progress <- written.traverse(secret => bearer("/api/collector/progress","{}",secret))
        working <- bearer("/mcp",whoami,beside)
        _ <- IO {
          val refusal="""{"code":"invalid","message":"invalid payload"}"""
          mcp.foreach(reply => exactly(reply,400,refusal,jsonHeaders(refusal),"the resolution of a token with a scope that is none of Chronicle's"))
          val bytes=ponygirls.wire.Ueba.encode(api.Failure.codecUeba,Wire.decode(api.Failure.codecJson,Wire.parse(refusal)))
          (jobs++progress).foreach(reply => exactly(reply,400,refusal,binaryHeaders(bytes),"an unrecognised token scope"))
          assertEquals(working.status,200,"the token beside them")
        }
      } yield ()
    }.unsafeRunSync()
  }

  test("a stored token whose scopes hold a text that is no scope of Chronicle's makes its owner's list 400 invalid on the account read, with the literal body and headers and no cookie, and invalid \"invalid payload\" on the WebSocket's ListTokens; the list of another owner is answered") {
    fixture(Settings(accounts=false,approval=false,secure=false)).use { f => for {
      a <- f.login("a","synthetic")
      b <- f.login("b","synthetic")
      _ <- IO.blocking(f.services.database.transaction(c => handWritten(c,"b",List("Read","Custom"))))
      ofB <- f.get("",Some(b.cookie))
      ofA <- f.get("",Some(a.cookie))
      socket <- IO.blocking { val auth=new Auth(f.services.database,f.config); (intercept[DomainError](auth.tokens(auth.browser(b.secret))),auth.tokens(auth.browser(a.secret)).tokens) }
      _ <- IO {
        exactly(ofB,400,failureBody("invalid"),jsonHeaders(failureBody("invalid")),"the account read of the owner of such a token")
        exactly(ofA,200,accountRead("a"),jsonHeaders(accountRead("a"),"Set-Cookie"->setCookie(a.secret,false)),"the account read of another owner")
        assertEquals(socket,(DomainError("invalid","invalid payload"),Nil))
      }
    } yield () }.unsafeRunSync()
  }

  test("Retry-After on the sign-in window's 429, the dispatcher's 503 and a 503 raised outside the dispatcher, with its log line") {
    fixture(Settings(accounts=true,approval=false,secure=false)).use { f =>
      val unavailable=failureBody("unavailable")
      val session="SELECT * FROM ponygirls_account_sessions WHERE digest=?"
      for {
        name <- IO(username())
        signedUp <- f.signup(name)
        _ <- authenticates(f,signedUp.cookie,imperativeProfile(name),"the sign-up")
        // The dispatcher's 503: the projection row disabled, the imperative core signs in, Chronicle's store cannot insert the session.
        _ <- IO.blocking(f.services.database.transaction(c => Sql.exec(c,"UPDATE ch_users SET enabled=false WHERE id=?",name)))
        refused <- f.login(name,imperativePassword)
        _ <- IO.blocking(f.services.database.transaction(c => Sql.exec(c,"UPDATE ch_users SET enabled=true WHERE id=?",name)))
        // Nine more sign-ins from the same address fill its window of ten a minute (on the wiring's clock, which then moves
        // on 15 s); the eleventh is refused for the rest of the window.
        wrong <- List.fill(9)(f.login("a","wrong synthetic")).sequence
        _ <- IO(f.clock.advance(15))
        limited <- f.login("a","synthetic")
        database <- f.faulted(session,"08006")(f.observed(f.get("/profile",Some(signedUp.cookie))))
        failed <- f.faulted(session,"XX000")(f.observed(f.get("/profile",Some(signedUp.cookie))))
        indexing <- f.faulted(session,"XX000")(f.observed(f.get("/indexing",Some(signedUp.cookie))))
        _ <- IO {
          exactly(refused,503,unavailable,jsonHeaders(unavailable,"Retry-After"->"5"),"the dispatcher's 503")
          wrong.foreach(reply => exactly(reply,401,failureBody("unauthorized"),jsonHeaders(failureBody("unauthorized")),"a wrong password"))
          exactly(limited,429,failureBody("rate-limited"),jsonHeaders(failureBody("rate-limited"),"Retry-After"->"45"),"the sign-in window's 429")
          List(database,failed,indexing).foreach((reply,_) => exactly(reply,503,unavailable,jsonHeaders(unavailable,"Retry-After"->"5"),"a 503 outside the dispatcher"))
          assert(lines(database._2,"account request").map(line => (line.level,line.text))==Vector(Log.Level.Warn -> "account request refused: database unavailable"),
            "the database-unavailable line differs in text, level or number")
          List(failed,indexing).foreach((_,seen) => assert(lines(seen,"account request").map(line => (line.level,line.text))==Vector(Log.Level.Error -> "account request failed"),
            "the failure line differs in text, level or number"))
        }
      } yield ()
    }.unsafeRunSync()
  }

  test("the account security line: its text, once per event, written after the transaction that caused it committed") {
    fixture(Settings(accounts=true,approval=true,secure=false)).use { f => for {
      name <- IO(username())
      admin <- f.login("a","synthetic")
      applied <- f.observed(f.signup(name))
      approved <- f.observed(f.post(s"/admin/users/$name/approve",Some(admin.cookie),Some("a"),"{}"))
      chosen <- f.observed(f.post("/indexing",Some(admin.cookie),Some("a"),"""{"choice":"enabled"}"""))
      read <- f.observed(f.get("/profile",Some(admin.cookie)))
      _ <- IO {
        exactly(applied._1,202,"""{"status":"pending"}""",jsonHeaders("""{"status":"pending"}"""),"a pending sign-up")
        exactly(approved._1,200,"""{"ok":true}""",jsonHeaders("""{"ok":true}"""),"an approval")
        exactly(chosen._1,200,adminIndexingEnabled,jsonHeaders(adminIndexingEnabled),"an indexing choice")
        exactly(read._1,200,adminProfile,jsonHeaders(adminProfile),"the administrator's cookie")
        List(
          (applied._2,s"account security event=account.signup target=$name outcome=pending clientAddress=127.0.0.1","sign-up"),
          (approved._2,s"account security event=account.approved actor=a target=$name clientAddress=127.0.0.1","approval"),
          (chosen._2,"account security event=account.indexing.choice-changed actor=a target=a outcome=enabled clientAddress=127.0.0.1","indexing choice")
        ).foreach { (seen,text,what) =>
          security(seen,Vector(text),what).foreach(committedBefore(seen,_,what))
        }
        security(read._2,Vector.empty,"a read")
      }
    } yield () }.unsafeRunSync()
  }

  test("the security lines of a reply that sets a cookie and of a reply with two events, each after the commit of its write") {
    fixture(Settings(accounts=true,approval=false,secure=false)).use { f => for {
      name <- IO(username())
      active <- f.observed(f.signup(name))
      code <- IO(wrongCode(totpSecret,f.clock.instant()))
      // A recovery with a wrong code counts on the account's recovery counter; the fifth locks recovery.
      counted <- List.fill(4)(f.observed(f.recover(name,code))).sequence
      locking <- f.observed(f.recover(name,code))
      _ <- authenticates(f,active._1.cookie,imperativeProfile(name),"the active sign-up")
      _ <- IO {
        val activeBody=s"""{"status":"active","user":${user(name)}}"""
        exactly(active._1,200,activeBody,jsonHeaders(activeBody,"Set-Cookie"->setCookie(active._1.secret,false)),"an active sign-up")
        security(active._2,Vector(s"account security event=account.signup target=$name outcome=active clientAddress=127.0.0.1"),"an active sign-up")
          .foreach(committedBefore(active._2,_,"an active sign-up"))
        val rejected=s"account security event=account.recovery.rejected target=$name outcome=unauthorized clientAddress=127.0.0.1"
        (counted:+locking).foreach((reply,_) => exactly(reply,401,failureBody("unauthorized"),jsonHeaders(failureBody("unauthorized")),"a refused recovery"))
        counted.foreach((_,seen) => security(seen,Vector(rejected),"a refused recovery").foreach(committedBefore(seen,_,"a refused recovery")))
        security(locking._2,Vector(s"account security event=account.locked target=$name outcome=recovery clientAddress=127.0.0.1",rejected),"the locking recovery")
          .foreach(committedBefore(locking._2,_,"the locking recovery"))
      }
    } yield () }.unsafeRunSync()
  }

  test("the boundary's refusals on the dispatched routes: statuses and literal bodies, neither a cookie nor Retry-After") {
    fixture(Settings(accounts=true,approval=false,secure=false)).use { f => f.login("a","synthetic").flatTap(a => authenticates(f,a.cookie,adminProfile,"a")).flatMap { a =>
      val cookie=a.cookie
      val browser=f.browser(Some(cookie))
      def without(name: String): List[(String,String)]=browser.filterNot(_._1==name)
      val actor="X-Account-Actor"->AccountJson.actor("a")
      val email="""{"email":"a@example.test"}"""
      def read(path: String,headers: List[(String,String)]): IO[Reply]=f.send(Method.GET,root+path,"",headers)
      def change(headers: List[(String,String)],body: String=email): IO[Reply]=f.send(Method.POST,root+"/profile/email",body,headers)
      List(
        ("a query",read("/profile?x=1",browser),400,"invalid"),
        ("two Host headers",read("/profile",browser:+("Host"->f.authority)),403,"forbidden"),
        ("two Origin headers",read("/profile",browser:+("Origin"->f.config.allowedOrigin)),403,"forbidden"),
        ("two Cookie headers",read("/profile",browser:+("Cookie"->cookie)),403,"forbidden"),
        ("a duplicate session cookie",read("/profile",without("Cookie"):+("Cookie"->s"$cookie; $cookie")),403,"forbidden"),
        ("a bearer beside the cookie",read("/profile",browser:+("Authorization"->"Bearer synthetic")),403,"forbidden"),
        ("a bearer alone",read("/profile",without("Cookie"):+("Authorization"->"Bearer synthetic")),403,"forbidden"),
        ("an indexing read with a bearer",read("/indexing",without("Cookie"):+("Authorization"->"Bearer synthetic")),403,"forbidden"),
        ("a sign-in with a bearer",f.send(Method.POST,root+"/login","""{"login":"a","password":"synthetic"}""",List("Host"->f.authority,"Origin"->f.config.allowedOrigin,"Content-Type"->UebaClient.media,"Authorization"->"Bearer synthetic")),403,"forbidden"),
        ("another port",read("/profile",without("Host"):+("Host"->"127.0.0.1:1")),403,"forbidden"),
        ("a Host with user information",read("/profile",without("Host"):+("Host"->s"user@${f.authority}")),403,"forbidden"),
        ("a write without Origin",change(without("Origin"):+actor),403,"forbidden"),
        ("a write from another origin",change(without("Origin"):+("Origin"->"http://127.0.0.1:1"):+actor),403,"forbidden"),
        ("a write without Content-Type",change(without("Content-Type"):+actor),400,"invalid"),
        ("a write of another Content-Type",change(without("Content-Type"):+("Content-Type"->"text/plain"):+actor),415,""),
        ("a write with two Content-Type headers",change(browser:+("Content-Type"->UebaClient.media):+actor),400,"invalid"),
        ("a write beyond the account body bound",change(browser:+actor," "*(AccountJson.maxBodyBytes+1)),413,"too-large"),
        ("a write that is not JSON",change(browser:+actor,"{not json}"),400,"invalid"),
        ("a write without X-Account-Actor",change(browser),400,"invalid"),
        ("a write naming another actor",change(browser:+("X-Account-Actor"->AccountJson.actor("b"))),409,"conflict"),
        ("a read without a session",read("/profile",without("Cookie")),401,"unauthorized")
      ).traverse((what,reply,status,code) => reply.map(r => (what,r,status,code))).map { refusals =>
        refusals.foreach { (what,reply,status,code) =>
          if(status==415) {
            assertEquals((reply.status,reply.bytes.length,reply.setCookies),(status,0,Vector.empty[String]),what)
            assertEquals(reply.headers.filterNot(h => h._1=="Date" || h._1=="Connection" || h==("Content-Length"->"0")),Vector("Cache-Control"->"no-store"),what)
          } else exactly(reply,status,failureBody(code),jsonHeaders(failureBody(code)),what)
        }
      }
    } }.unsafeRunSync()
  }

  test("disabled account features report typed absence before authorization, including dashboard discovery and callback navigation") {
    fixture(Settings(accounts=false,approval=false,secure=false)).use { f => for {
      signedIn <- f.login("a","synthetic")
      missing <- List(
        f.get("/profile",Some(signedIn.cookie)),
        f.get("/policy",None),
        f.get("/admin/users",Some(signedIn.cookie)),
        f.get("/admin/sign-in",None),
        f.post("/signup",None,None,"{}"),
        f.send(Method.GET,root+"/sso/disabled/callback?error=denied", "",List("Host"->f.authority))
      ).traverse(f.observed)
      stillSignedIn <- f.get("",Some(signedIn.cookie))
      _ <- IO {
        missing.foreach { (reply,seen) =>
          assertEquals(reply.status,404,reply.path)
          assertEquals(reply.headers.filter(_._1=="Content-Type").map(_._2),Vector(UebaClient.media),reply.path)
          assertEquals(reply.headers.filter(_._1=="Cache-Control").map(_._2),Vector("no-store"),reply.path)
          assertEquals(Wire.parse(reply.body),AccountJson.failure("not-found"),reply.path)
          assertEquals(reply.setCookies,Vector.empty[String],reply.path)
          assertEquals(work(seen),(0,0),reply.path)
          security(seen,Vector.empty,reply.path)
        }
        assert(missing.last._1.headers.contains("Referrer-Policy"->"no-referrer"))
        assertEquals(stillSignedIn.status,200)
      }
    } yield () }.unsafeRunSync()
  }

  test("cookie selection: a duplicate session cookie is refused on the account routes only, elsewhere the first is taken") {
    fixture(Settings(accounts=true,approval=false,secure=false)).use { f => for {
      a <- f.login("a","synthetic")
      valid=a.cookie
      stale="chronicle_session="+Secrets.generate()
      others=f.browser(None)
      duplicate <- f.send(Method.GET,root+"/profile","",others:+("Cookie"->s"$valid; $stale"))
      unrelated <- f.send(Method.GET,root+"/profile","",others:+("Cookie"->s"unrelated=1; $valid"))
      empty <- f.send(Method.GET,root+"/profile","",others:+("Cookie"->"chronicle_session="))
      refreshFirst <- f.send(Method.POST,"/api/session/refresh","",others:+("Cookie"->s"$valid; $stale"))
      refreshSecond <- f.send(Method.POST,"/api/session/refresh","",others:+("Cookie"->s"$stale; $valid"))
      refreshHeaders <- f.send(Method.POST,"/api/session/refresh","",others:+("Cookie"->valid):+("Cookie"->stale))
      _ <- IO {
        exactly(duplicate,403,failureBody("forbidden"),jsonHeaders(failureBody("forbidden")),"a duplicate session cookie on an account route")
        exactly(unrelated,200,adminProfile,jsonHeaders(adminProfile),"an unrelated cookie beside the session's")
        exactly(empty,401,failureBody("unauthorized"),jsonHeaders(failureBody("unauthorized")),"an empty session cookie")
        List(refreshFirst,refreshHeaders).foreach { reply =>
          assertEquals(reply.status,200)
          assert(reply.setCookies==Vector(setCookie(a.secret,false)),"the first session cookie is renewed")
        }
        assertEquals(refreshSecond.status,401)
        assert(refreshSecond.setCookies.isEmpty,"a refused refresh sets no cookie")
      }
    } yield () }.unsafeRunSync()
  }

  test("the body rule per dispatched route: indexing reads refuse a body, other reads ignore it, writes need their compact account DTO") {
    fixture(Settings(accounts=true,approval=false,secure=false)).use { f => for {
      a <- f.login("a","synthetic")
      browser=f.browser(Some(a.cookie))
      indexingBody <- f.send(Method.GET,root+"/indexing","{}",browser)
      indexingStreamed <- f.streamed("/indexing","{}".getBytes(StandardCharsets.UTF_8),browser)
      indexingEmpty <- f.get("/indexing",Some(a.cookie))
      profileBody <- f.send(Method.GET,root+"/profile","{}",browser)
      policyRead <- f.send(Method.GET,root+"/policy","not json",f.browser(None))
      usersRead <- f.send(Method.GET,root+"/admin/users","{}",browser)
      loginEmpty <- f.post("/login",None,None,"")
      emailArray <- f.post("/profile/email",Some(a.cookie),Some("a"),"[]")
      approveFields <- f.post("/admin/users/nobody1/approve",Some(a.cookie),Some("a"),"""{"extra":true}""")
      choiceExtra <- f.post("/indexing",Some(a.cookie),Some("a"),"""{"choice":"enabled","extra":true}""")
      _ <- IO {
        exactly(indexingBody,400,failureBody("invalid"),jsonHeaders(failureBody("invalid")),"an indexing read with a body")
        exactly(indexingStreamed,400,failureBody("invalid"),jsonHeaders(failureBody("invalid")),"an indexing read with a streamed body")
        exactly(indexingEmpty,200,adminIndexing,jsonHeaders(adminIndexing),"an indexing read")
        exactly(profileBody,200,adminProfile,jsonHeaders(adminProfile),"a profile read with a body")
        exactly(policyRead,200,policyBody,jsonHeaders(policyBody),"a policy read with a body")
        exactly(usersRead,200,usersBody,jsonHeaders(usersBody),"a user list with a body")
        List(loginEmpty,emailArray,approveFields,choiceExtra).foreach(reply => exactly(reply,400,failureBody("invalid"),jsonHeaders(failureBody("invalid")),"a write's body"))
      }
    } yield () }.unsafeRunSync()
  }

  test("transactions and statements per dispatched request, counted after the response was read") {
    fixture(Settings(accounts=true,approval=false,secure=false)).use { f => for {
      name <- IO(username())
      declared <- f.observed(f.login("a","synthetic"))
      signedUp <- f.observed(f.signup(name))
      imperative <- f.observed(f.login(name,imperativePassword))
      cookie=imperative._1.cookie
      admin=declared._1.cookie
      policy <- f.observed(f.get("/policy",None))
      policyCookie <- f.observed(f.get("/policy",Some(cookie)))
      profile <- f.observed(f.get("/profile",Some(cookie)))
      email <- f.observed(f.post("/profile/email",Some(cookie),Some(name),s"""{"email":"$name@example.test"}"""))
      users <- f.observed(f.get("/admin/users",Some(admin)))
      indexing <- f.observed(f.get("/indexing",Some(cookie)))
      choice <- f.observed(f.post("/indexing",Some(cookie),Some(name),"""{"choice":"enabled"}"""))
      wrong <- f.observed(f.login(name,"wrong "+imperativePassword))
      _ <- authenticates(f,admin,adminProfile,"the declared sign-in")
      _ <- authenticates(f,signedUp._1.cookie,imperativeProfile(name),"the sign-up")
      _ <- authenticates(f,cookie,imperativeProfile(name),"the imperative sign-in")
      _ <- IO {
        val all=List(declared,signedUp,imperative,policy,policyCookie,profile,email,users,indexing,choice)
        all.foreach((reply,_) => assertEquals(reply.status,200))
        assertEquals(wrong._1.status,401)
        // declared sign-in, sign-up, imperative sign-in, policy without and with a session, profile, e-mail change, user list,
        // indexing read and choice, a wrong password. The imperative core derives nothing from a password inside a transaction
        // (owner decision Q266): the transaction that lacks a derivation is rolled back, and the one that follows the derivation
        // decides. So the sign-up takes a transaction without a statement before its statements (it asks for the hash
        // first), and the imperative sign-in, right or wrong, one that takes its owner's locks and reads its row before the
        // one that decides. The declared sign-in is the library's, in Chronicle's transactions: one that reads the directory
        // and the user's projection row and ends for want of the derivation, and one that reads both again, takes the owner's
        // exclusion, reads the fingerprint and inserts the session. Since the sessions are the library's rows (migration 034),
        // the session of a request is resolved by the directory, the session's row, for a declared owner its fingerprint,
        // and the projection row, where it was one statement; a sign-in also reads the directory, and Chronicle's sessions
        // for the core take the library's exclusion beside the owner's mutex and read the projection row before a session
        // is written. Before that move the numbers were (1,3),(2,11),(2,5),(0,0),(1,1),(2,4),(2,5),(2,7),(2,7),(2,11),(2,5).
        // Active sign-up sets one admission fact per search namespace in its existing write transaction.
        // Since the identities of provider sign-in, the profile and the user list each read the identities' rows
        // (one SELECT of ponygirls_account_identities), with or without the feature: 9 became 10 and 14 became 15.
        assertEquals((all:+wrong).map((_,seen) => work(seen)),List((2,7),(2,18),(2,10),(0,0),(1,3),(2,10),(2,10),(2,15),(2,10),(2,14),(2,7)))
      }
    } yield () }.unsafeRunSync()
  }

  // ---- fix 3: the session cookie is `__Host-chronicle` with `secureCookies`, and only its mode's name is read ----
  /** A browser WebSocket that sends `Cookie: cookie` and a Hello: the result of the first answer (a close before any answer
    * reads as `transport-closed`). */
  private def hello(f: Fixture,cookie: String): IO[Result] = IO.blocking {
    val inbox=new LinkedBlockingQueue[Result]()
    val client=java.net.http.HttpClient.newHttpClient()
    try {
      val listener=new UebaClient.Listener {
        def message(ws: java.net.http.WebSocket,value: ServerEnvelope,bytes: Array[Byte]): Unit = { inbox.offer(value.result); () }
        override def onClose(ws: java.net.http.WebSocket,code: Int,reason: String): CompletionStage[?] = {
          inbox.offer(Result.Error(chronicle.api.Failure("transport-closed",""))); CompletableFuture.completedFuture(null)
        }
      }
      val ws=client.newWebSocketBuilder().header("Origin",f.config.allowedOrigin).header("Cookie",cookie)
        .buildAsync(java.net.URI.create(f.base.replace("http://","ws://")+"/api/ws"),listener).get(10,TimeUnit.SECONDS)
      try {
        UebaClient.send(ws,ClientEnvelope(UUID.randomUUID(),Operation.Hello(List(Wire.versions.current)))).get(10,TimeUnit.SECONDS)
        val answer=inbox.poll(10,TimeUnit.SECONDS)
        assert(answer!=null,"the WebSocket did not answer the Hello")
        answer
      } finally ws.abort()
    } finally client.close()
  }
  /** The status of an account read and the user it answers (`-` for none). */
  private def readUser(reply: Reply): String =
    s"${reply.status} ${Wire.parse(reply.body).hcursor.downField("user").get[String]("id").getOrElse("-")}"
  /** The user a Hello answers, or the failure code of its refusal. */
  private def helloUser(result: Result): Either[String,String] = result match {
    case hello: Result.Hello => Right(hello.user.id)
    case Result.Error(failure) => Left(failure.code)
    case _ => Left("unexpected answer")
  }

  test("fix 3, secure mode: the legacy sign-in, the refresh and a token's issue and revoke set the cookie as __Host-chronicle") {
    fixture(Settings(accounts=false,approval=false,secure=true)).use { f => for {
      legacy <- f.send(Method.POST,"/api/login",Wire.encode(LoginRequest.codecJson,LoginRequest("a","synthetic")).noSpaces,f.browser(None))
      refreshed <- f.send(Method.POST,"/api/session/refresh","",f.browser(Some(legacy.cookie)))
      issued <- f.post("/tokens",Some(legacy.cookie),Some("a"),"""{"name":"fix3","scopes":["Read"]}""")
      id <- IO(Wire.parse(issued.body).hcursor.downField("token").get[String]("id").fold(_ => fail("the issued token has no id"),identity))
      revoked <- f.post(s"/tokens/$id/revoke",Some(legacy.cookie),Some("a"),"{}")
      _ <- IO {
        assert(legacy.status==200 && legacy.setCookies==Vector(setCookie(legacy.secret,true)) && Secrets.canonical(legacy.secret),"legacy sign-in: the session cookie differs")
        List(refreshed -> "refresh",issued -> "token issue",revoked -> "token revoke").foreach { (reply,what) =>
          assert(reply.status==200 && reply.setCookies==Vector(setCookie(legacy.secret,true)),s"$what: the renewed session cookie differs")
        }
      }
    } yield () }.unsafeRunSync()
  }

  // Enrollment redemption, recovery and the password change set the cookie through the same callback of `accountReply` as the
  // sign-up; each needs a second factor on the system clock, which the production code offers no seam to control.
  test("fix 3, secure mode: a dispatched reply (an active sign-up) and the legacy sign-in with the dispatcher set __Host-chronicle") {
    fixture(Settings(accounts=true,approval=false,secure=true)).use { f => for {
      name <- IO(username())
      signedUp <- f.signup(name)
      legacy <- f.send(Method.POST,"/api/login",Wire.encode(LoginRequest.codecJson,LoginRequest("a","synthetic")).noSpaces,f.browser(None))
      upProfile <- f.get("/profile",Some(signedUp.cookie))
      legacyProfile <- f.get("/profile",Some(legacy.cookie))
      _ <- IO {
        assertEquals(List("active sign-up"->(signedUp.status==200 && signedUp.setCookies==Vector(setCookie(signedUp.secret,true)) && Secrets.canonical(signedUp.secret)),
          "legacy sign-in, dispatcher on"->(legacy.status==200 && legacy.setCookies==Vector(setCookie(legacy.secret,true)) && Secrets.canonical(legacy.secret))),
          List("active sign-up"->true,"legacy sign-in, dispatcher on"->true),"status 200 and exactly the __Host-chronicle Set-Cookie")
        exactly(upProfile,200,imperativeProfile(name),jsonHeaders(imperativeProfile(name)),"the sign-up's cookie")
        exactly(legacyProfile,200,adminProfile,jsonHeaders(adminProfile),"the legacy sign-in's cookie")
      }
    } yield () }.unsafeRunSync()
  }

  test("fix 3, secure mode: a cookie named chronicle_session authenticates nothing, on an account route, a raw read, the refresh, the WebSocket and beside a bearer, valid or not") {
    fixture(Settings(accounts=false,approval=false,secure=true)).use { f => for {
      a <- f.login("a","synthetic")
      valid="__Host-chronicle="+a.secret
      plain="chronicle_session="+a.secret
      raw=s"/api/raw/${UUID.randomUUID()}"
      read <- f.get("",Some(plain))
      rawPlain <- f.send(Method.GET,raw,"",f.browser(Some(plain)))
      rawValid <- f.send(Method.GET,raw,"",f.browser(Some(valid)))
      refresh <- f.send(Method.POST,"/api/session/refresh","",f.browser(Some(plain)))
      socketPlain <- hello(f,plain)
      socketValid <- hello(f,valid)
      mcp=(cookie: String) => f.send(Method.POST,"/mcp","{}",List("Origin"->f.config.allowedOrigin,"Content-Type"->"application/json","Authorization"->"Bearer synthetic","Cookie"->cookie))
      bearerPlain <- mcp(plain)
      bearerValid <- mcp(valid)
      issued <- f.post("/tokens",Some(a.cookie),Some("a"),"""{"name":"fix3-bearer","scopes":["Read"]}""")
      token <- IO(Wire.parse(issued.body).hcursor.get[String]("secret").fold(_ => fail("the issue answered no secret"),identity))
      whoami=(cookie: Option[String]) => f.send(Method.POST,"/mcp","""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"whoami","arguments":{}}}""",
        List("Origin"->f.config.allowedOrigin,"Content-Type"->"application/json","Accept"->"application/json, text/event-stream","Authorization"->s"Bearer $token")++cookie.map("Cookie"->_))
      tokenAlone <- whoami(None)
      tokenPlain <- whoami(Some(plain))
      tokenValid <- whoami(Some(valid))
      _ <- IO {
        // A valid token beside chronicle_session is served as the token alone is; beside __Host-chronicle it is a mix: 403.
        assertEquals(List("valid token"->tokenAlone.status.toString,"valid token beside it"->tokenPlain.status.toString,"valid token beside __Host-chronicle"->tokenValid.status.toString),
          List("valid token"->"200","valid token beside it"->"200","valid token beside __Host-chronicle"->"403"))
        assert(tokenPlain.body==tokenAlone.body,"a valid token beside chronicle_session: not the token's own answer")
      }
      _ <- IO {
        // A raw read of a session that does not exist: 404 once authenticated. A bearer beside a session cookie: 403.
        assertEquals(List("account read"->read.status.toString,"raw read"->rawPlain.status.toString,"raw read, __Host-chronicle"->rawValid.status.toString,
          "refresh"->refresh.status.toString,"WebSocket"->helloUser(socketPlain).toString,"WebSocket, __Host-chronicle"->helloUser(socketValid).toString,
          "bearer beside it"->bearerPlain.status.toString,"bearer beside __Host-chronicle"->bearerValid.status.toString),
          List("account read"->"401","raw read"->"401","raw read, __Host-chronicle"->"404","refresh"->"401","WebSocket"->"Left(unauthorized)",
            "WebSocket, __Host-chronicle"->"Right(a)","bearer beside it"->"401","bearer beside __Host-chronicle"->"403"))
        exactly(read,401,failureBody("unauthorized"),jsonHeaders(failureBody("unauthorized")),"the account read with chronicle_session")
        assert(refresh.setCookies.isEmpty,"the refused refresh set a cookie")
      }
    } yield () }.unsafeRunSync()
  }

  test("fix 3, secure mode: a planted chronicle_session beside the session's cookie is ignored, two __Host-chronicle are refused") {
    fixture(Settings(accounts=false,approval=false,secure=true)).use { f => for {
      a <- f.login("a","synthetic")
      b <- f.login("b","synthetic")
      valid="__Host-chronicle="+a.secret
      planted="chronicle_session="+b.secret
      before <- f.get("",Some(s"$valid; $planted"))
      after <- f.get("",Some(s"$planted; $valid"))
      socket <- hello(f,s"$planted; $valid")
      twice <- f.get("",Some(s"$valid; __Host-chronicle=${b.secret}"))
      rawTwice <- f.send(Method.GET,s"/api/raw/${UUID.randomUUID()}","",f.browser(Some(s"$valid; __Host-chronicle=${b.secret}")))
      _ <- IO {
        assertEquals(List(readUser(before),readUser(after),helloUser(socket).toString,readUser(twice),rawTwice.status.toString),
          List("200 a","200 a",Right("a").toString,"403 -","403"),"account read planted after, before, WebSocket, two __Host-chronicle on an account route and a raw read")
        List(before -> "planted after",after -> "planted before").foreach { (reply,what) =>
          exactly(reply,200,accountRead("a"),jsonHeaders(accountRead("a"),"Set-Cookie"->setCookie(a.secret,true)),s"$what: the account read")
        }
        assertEquals(helloUser(socket),Right("a"),"the WebSocket beside a planted chronicle_session")
        exactly(twice,403,failureBody("forbidden"),jsonHeaders(failureBody("forbidden")),"two __Host-chronicle cookies on an account route")
        assertEquals(rawTwice.status,403,"two __Host-chronicle cookies on a raw read")
      }
    } yield () }.unsafeRunSync()
  }

  test("fix 3, plain-HTTP mode: the session cookie stays chronicle_session; a __Host-chronicle cookie is not read") {
    fixture(Settings(accounts=false,approval=false,secure=false)).use { f => for {
      a <- f.login("a","synthetic")
      b <- f.login("b","synthetic")
      prefixed <- f.get("",Some("__Host-chronicle="+a.secret))
      beside <- f.get("",Some(s"${a.cookie}; __Host-chronicle=${b.secret}"))
      socket <- hello(f,"__Host-chronicle="+a.secret)
      _ <- IO {
        assert(a.cookie=="chronicle_session="+a.secret,"plain-HTTP sign-in: not named chronicle_session")
        exactly(prefixed,401,failureBody("unauthorized"),jsonHeaders(failureBody("unauthorized")),"the account read with __Host-chronicle")
        exactly(beside,200,accountRead("a"),jsonHeaders(accountRead("a"),"Set-Cookie"->setCookie(a.secret,false)),"the account read beside a __Host-chronicle")
        assertEquals(helloUser(socket),Left("unauthorized"),"the WebSocket with __Host-chronicle")
      }
    } yield () }.unsafeRunSync()
  }
}
