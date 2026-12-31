package chronicle

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.api.*
import com.comcast.ip4s.*
import distage.*
import io.circe.Json
import izumi.logstage.api.Log
import org.http4s.{Message as _,Http as _,*}
import org.http4s.client.Client
import org.http4s.ember.client.EmberClientBuilder
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.implicits.*
import org.typelevel.ci.CIString
import ponygirls.auth.boundary.{ProviderConfig,RuleConfig}
import ponygirls.auth.sso.SignInProviders
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.*

/** Provider sign-in through Chronicle's own routes and boundaries, on PostgreSQL, with the `dummy` kind of a mock
  * world in the place of the process's providers (SignInFixtures.providers): who reaches `start` and the callback, what
  * the callback answers and sets, that a session it made ends when the library says and is extended by nothing here,
  * and that the routes are absent without the feature. The operation, the rules and the flow are the shared account
  * library's and have their cases there. */
class ProviderSignInHttpTest extends munit.FunSuite {
  import SignInFixtures.{everyone,person,provider}
  override val munitTimeout=90.seconds
  private val root="/api/account/v1"
  private final case class Reply(status: Status,body: String,headers: Headers) {
    def json: Json=Wire.parse(body)
    def all(name: String): List[String]=headers.headers.filter(_.name==CIString(name)).map(_.value)
    def setCookies: List[String]=all("Set-Cookie")
    /** `name=value` of the one cookie of that name this reply sets. */
    def cookie(name: String): String = setCookies.filter(_.startsWith(name+"=")) match {
      case List(only) => only.takeWhile(_!=';')
      case other => fail(s"one $name cookie was to be set: ${other.size}")
    }
  }
  private final case class Fixture(config: Config,services: PostgresTestServices,client: Client[IO],base: String,lines: java.util.concurrent.ConcurrentLinkedQueue[String]) {
    val origin: String=config.allowedOrigin
    val host: String=java.net.URI.create(origin).getRawAuthority
    val session: String=config.sessionCookieName
    val flow: String=session+"-sso"
    /** A request with exactly these headers. */
    def send(method: Method,path: String,headers: List[(String,String)],body: String = ""): IO[Reply] = {
      val bare=Request[IO](method,Uri.unsafeFromString(base+path))
      val request=if(UebaClient.domain(path)) bare.putHeaders(headers.map((k,v) => Header.Raw(CIString(k),v))*)
        else UebaClient.account(bare,body,headers)
      client.run(request).use(r => UebaClient.read(request,r).map(text => Reply(r.status,text,r.headers))).timeout(20.seconds)
    }
    def get(path: String,cookie: Option[String]): IO[Reply] = send(Method.GET,path,List("Host"->host,"Origin"->origin)++cookie.map("Cookie"->_))
    def start(name: String,returnTo: String = "/"): IO[Reply] = send(Method.POST,s"$root/sso/$name/start",List("Host"->host,"Origin"->origin,"Content-Type"->UebaClient.media),s"""{"returnTo":"$returnTo"}""")
    /** The callback as a browser sends it after the provider's site: a navigation of another site, with the flow cookie
      * alone, no `Origin`, no custom header and no session. `path` is the address's path and query. */
    def callback(path: String,cookies: List[String],extra: List[(String,String)] = Nil,body: String = "",from: String = host): IO[Reply] =
      send(Method.GET,path,List("Host"->from,"Sec-Fetch-Site"->"cross-site")++Option.when(cookies.nonEmpty)("Cookie"->cookies.mkString("; "))++extra,body)
    /** A start and the address its provider sends the browser back to, with the code of `code` in the place of the
      * first person's: the flow cookie, and the callback's path and query. */
    def began(name: String,code: String,returnTo: String = "/"): IO[(String,String)] = start(name,returnTo).map { started =>
      assertEquals(started.status,Status.Ok,started.body)
      val location=started.json.hcursor.get[String]("location").toOption.get
      val state=SignInFixtures.parameter(location,"state").get
      (started.cookie(flow),s"$root/sso/$name/callback?code=$code&state=$state")
    }
    /** A whole provider sign-in of `code`: the callback's reply. */
    def signIn(name: String,code: String,returnTo: String = "/"): IO[Reply] = began(name,code,returnTo).flatMap((cookie,path) => callback(path,List(cookie)))
    def login(name: String): IO[Reply]=send(Method.POST,root+"/login",List("Host"->host,"Origin"->origin,"Content-Type"->UebaClient.media),s"""{"login":"$name","password":"synthetic"}""")
    def refresh(cookie: String): IO[Reply]=send(Method.POST,"/api/session/refresh",List("Host"->host,"Origin"->origin,"Cookie"->cookie,"Accept"->UebaClient.media))
    def end(cookie: String): IO[Option[java.sql.Timestamp]] = IO.blocking(services.database.transaction(c =>
      Sql.one(c,"SELECT expires_at FROM ponygirls_account_sessions WHERE digest=?",Wire.hash(cookie.stripPrefix(session+"=")))(row => Option(row.getTimestamp(1)))).flatten)
    def logged: List[String] = { import scala.jdk.CollectionConverters.*; lines.asScala.toList }
  }
  private def logger(lines: java.util.concurrent.ConcurrentLinkedQueue[String]): logstage.IzLogger = logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
    def flush(entry: Log.Entry): Unit = { lines.add(entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)),"","").map(_+_).mkString); () }
  }))
  private def accounts(): AccountsConfig = {
    val key=java.nio.file.Files.createTempFile("chronicle-sso-accounts-",".key")
    java.nio.file.Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    java.nio.file.Files.writeString(key,Wire.secret())
    AccountsConfig(true,Some(key.toString),SignupConfig(false,true,AccountsConfig.defaultMaxUsers),EnrollmentConfig(false,AccountsConfig.defaultEnrollmentTtlSeconds),None,Nil)
  }
  // Removes what a case made of accounts, with their projections and identities, so no later suite sees them.
  private def clear(database: Database): Unit = database.transaction { c =>
    List("ponygirls_account_sessions","ponygirls_account_tokens","ch_owner_targets").foreach(table => Sql.exec(c,s"DELETE FROM $table WHERE owner IN(SELECT id FROM ponygirls_imperative_users)"))
    Sql.exec(c,"DELETE FROM ch_users WHERE id IN(SELECT id FROM ponygirls_imperative_users)")
    Sql.exec(c,"DELETE FROM ponygirls_imperative_users")
    Sql.exec(c,"DELETE FROM ponygirls_account_identities")
  }
  /** A server over PostgreSQL whose configuration is the fixture's with `configure` applied: `a` its administrator. */
  private def fixture(configure: Config => Config): Resource[IO,Fixture] = for {
    actual <- Resource.eval(IO {
      if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
      val config=Fixtures.config()
      configure(config.copy(users=config.users.map(user => user.copy(admin=user.id=="a"))))
    })
    registry <- SignInFixtures.providers
    lines=new java.util.concurrent.ConcurrentLinkedQueue[String]
    runtimeClient <- EmberClientBuilder.default[IO].build
    services <- {
      val module=PostgresTestGraph.module.overriddenBy(new ModuleDef {
        make[Config].fromValue(actual); make[EmbeddingIdentity].fromValue(ModelFixtures.declared(actual)); make[Client[IO]].fromValue(runtimeClient)
        make[logstage.IzLogger].fromValue(logger(lines))
        make[SignInProviders[CheckedIO]].fromValue(registry)
      })
      PostgresTestGraph.produce[PostgresTestServices](module).toCats[IO]
    }
    _ <- Resource.eval(IO.blocking {
      services.database.initialize()
      services.database.transaction(c => Sql.exec(c,"TRUNCATE ponygirls_account_tokens,ponygirls_account_sessions,ch_mutations CASCADE"))
      services.database.initialize()
    })
    _ <- Resource.make(IO.blocking(clear(services.database)))(_ => IO.blocking(clear(services.database)))
    plane <- services.http.accountPlane
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpWebSocketApp(ws => services.http.routes(ws,plane).orNotFound).build
    client <- EmberClientBuilder.default[IO].build
  } yield Fixture(actual,services,client,s"http://127.0.0.1:${server.address.getPort}",lines)
  private def signIn(providers: Vector[ProviderConfig],rules: Vector[RuleConfig],sessionDays: Int = 7)(config: Config): Config =
    SignInFixtures.withSignIn(config.copy(accounts=Some(accounts())),providers,rules,sessionDays)
  /** What every answer of the callback's route carries: its address holds the code. */
  private def unkept(reply: Reply): Unit = {
    assertEquals(reply.all("Cache-Control"),List("no-store"),reply.status.toString)
    assertEquals(reply.all("Referrer-Policy"),List("no-referrer"),reply.status.toString)
  }

  test("a first provider sign-in through start and the callback: a navigation of another site with the flow cookie alone is signed in, the account has its projection row and its session is the archive's, and no log line holds a secret of the flow") {
    fixture(signIn(Vector(provider("acme",person("code-of-dana-4711","subject-1","dana"))),Vector(everyone("acme","admit")))).use { f => for {
      started <- f.start("acme","/archive")
      _ <- IO {
        assertEquals(started.status,Status.Ok,started.body)
        assertEquals(started.setCookies.size,1)
        assert(started.setCookies.head.contains("HttpOnly") && started.setCookies.head.contains("SameSite=Lax"),started.setCookies.head.dropWhile(_!=';'))
      }
      location=started.json.hcursor.get[String]("location").toOption.get
      _ <- IO(assert(location.startsWith(s"${f.origin}$root/sso/acme/callback?"),location.takeWhile(_!='?')))
      flow=started.cookie(f.flow)
      returned <- f.callback(location.stripPrefix(f.origin),List(flow))
      _ <- IO {
        assertEquals(returned.status,Status.SeeOther,returned.body)
        assertEquals(returned.all("Location"),List("/archive#account-sso=ok&provider=acme&user=dana"))
        unkept(returned)
        // Both cookies are set: the new session, and the flow cleared beside it.
        assertEquals(returned.setCookies.size,2,returned.setCookies.map(_.takeWhile(_!='=')).toString)
        assert(returned.setCookies.exists(set => set.startsWith(f.flow+"=;") && set.contains("Max-Age=0")))
        assert(returned.setCookies.exists(set => set.startsWith(f.session+"=") && set.contains("SameSite=Strict") && set.contains("HttpOnly")))
      }
      session=returned.cookie(f.session)
      account <- f.get(root,Some(session))
      archive <- f.refresh(session)
      projected <- IO.blocking(f.services.database.transaction(c => Sql.one(c,"SELECT enabled FROM ch_users WHERE id=?","dana")(_.getBoolean(1))))
      _ <- IO {
        assertEquals((account.status,account.json.hcursor.downField("user").get[String]("login").toOption),(Status.Ok,Some("dana")))
        assertEquals(archive.status,Status.Ok)
        assertEquals(projected,Some(true))
        val security=f.logged.filter(_.startsWith("account security"))
        assert(security.exists(line => line.contains("event=account.sso.signed-in") && line.contains("target=dana") && line.contains("provider=acme")),security.toString)
        val secrets=List("code-of-dana-4711",SignInFixtures.parameter(location,"state").get,flow.stripPrefix(f.flow+"="),session.stripPrefix(f.session+"="))
        secrets.foreach(secret => assert(!f.logged.exists(_.contains(secret)) && !returned.body.contains(secret),"a secret of the flow in a log line or in the redirect's body"))
      }
    } yield () }.unsafeRunSync()
  }

  test("start is reached from the sign-in origin alone and exists for a provider that is configured and switched on; a refused start sets no cookie") {
    val off=provider("retired",person("code-r","subject-r","rhea")).copy(enabled=false)
    fixture(signIn(Vector(provider("acme",person("code-1","subject-1","dana")),off),Vector(everyone("acme","admit")))).use { f =>
      def post(name: String,origin: Option[String],body: String): IO[Reply] =
        f.send(Method.POST,s"$root/sso/$name/start",List("Host"->f.host,"Content-Type"->UebaClient.media)++origin.map("Origin"->_),body)
      val good="""{"returnTo":"/"}"""
      for {
        elsewhere <- post("acme",Some("https://elsewhere.example.org"),good)
        without <- post("acme",None,good)
        // A provider that does not exist is answered before the body is read: this body is no JSON.
        unknown <- post("nobody",Some(f.origin),"{")
        switchedOff <- post("retired",Some(f.origin),good)
        malformed <- post("acme",Some(f.origin),"{")
        taken <- post("acme",Some(f.origin),good)
        _ <- IO {
          assertEquals(List(elsewhere,without,unknown,switchedOff,malformed,taken).map(_.status),List(Status.Forbidden,Status.Forbidden,Status.NotFound,Status.NotFound,Status.BadRequest,Status.Ok))
          List(elsewhere,without,unknown,switchedOff,malformed).foreach(refused => assertEquals(refused.setCookies,Nil,refused.status.toString))
        }
      } yield ()
    }.unsafeRunSync()
  }

  test("the callback's boundary: each refusal is answered with its status, uncached and without a referrer, and leaves the flow cookie; a flow that is not this browser's is the outcome failed and no session") {
    fixture(signIn(Vector(provider("acme",person("code-1","subject-1","dana"))),Vector(everyone("acme","admit")))).use { f => for {
      begun <- f.began("acme","code-1")
      (flow,path)=begun
      session <- f.login("a").map(_.cookie(f.session))
      state=SignInFixtures.parameter(path,"state").get
      refusals <- List(
        "another host" -> f.callback(path,List(flow),from="elsewhere.example.org").map(_ -> Status.Forbidden),
        "an origin of another site" -> f.callback(path,List(flow),List("Origin"->"https://elsewhere.example.org")).map(_ -> Status.Forbidden),
        "a bearer credential" -> f.callback(path,List(flow),List("Authorization"->"Bearer synthetic")).map(_ -> Status.Forbidden),
        "a body" -> f.callback(path,List(flow),List("Content-Type"->"application/json"),"{}").map(_ -> Status.BadRequest),
        "a state given twice" -> f.callback(path+s"&state=$state",List(flow)).map(_ -> Status.BadRequest),
        "two flow cookies" -> f.callback(path,List(flow,flow)).map(_ -> Status.Forbidden),
        "two session cookies" -> f.callback(path,List(flow,session,session)).map(_ -> Status.Forbidden),
        "a provider that is not configured" -> f.callback(path.replace("/sso/acme/","/sso/nobody/"),List(flow)).map(_ -> Status.NotFound)
      ).traverse((name,sent) => sent.map(name -> _))
      _ <- IO(refusals.foreach { case (name,(reply,status)) =>
        assertEquals(reply.status,status,name); unkept(reply); assertEquals(reply.setCookies,Nil,name)
      })
      // After every refusal the flow is still this browser's: its callback is taken, also with the origin itself named.
      stranger <- f.callback(path.replace(state,Wire.secret()),List(flow))
      bare <- f.callback(path,Nil)
      taken <- f.callback(path,List(flow),List("Origin"->f.origin))
      _ <- IO {
        List(stranger,bare).foreach { reply =>
          assertEquals((reply.status,reply.all("Location")),(Status.SeeOther,List("/#account-sso=failed")))
          unkept(reply)
          assertEquals(reply.setCookies.map(_.takeWhile(_!='=')),List(f.flow),"the flow cookie is cleared and no session is set")
        }
        assertEquals((taken.status,taken.all("Location")),(Status.SeeOther,List("/#account-sso=ok&provider=acme&user=dana")))
      }
    } yield () }.unsafeRunSync()
  }

  test("a session that a provider sign-in made ends when the library says: a renewal and a read of the account leave its end where it is, and past it the session is refused where a password session of the same user is taken") {
    val declared=signIn(Vector(provider("acme",person("code-of-a","subject-of-a","anybody"))),Vector.empty,sessionDays=3).andThen { config =>
      config.copy(users=config.users.map(user => if(user.id=="a") user.copy(identities=Vector(UserIdentityConfig("acme",None,"subject-of-a"))) else user))
    }
    fixture(declared).use { f => for {
      password <- f.login("a").map(_.cookie(f.session))
      returned <- f.signIn("acme","code-of-a")
      _ <- IO(assertEquals(returned.all("Location"),List("/#account-sso=ok&provider=acme&user=a")))
      provided=returned.cookie(f.session)
      ends <- (f.end(password),f.end(provided)).tupled
      _ <- IO {
        assertEquals(ends._1,None,"a password session has no end")
        val left=java.time.Duration.between(java.time.Instant.now(),ends._2.get.toInstant)
        assert(left.compareTo(java.time.Duration.ofDays(3))<=0 && left.compareTo(java.time.Duration.ofDays(3).minusMinutes(10))>0,left.toString)
      }
      renewed <- f.refresh(provided)
      read <- f.get(root,Some(provided))
      after <- f.end(provided)
      _ <- IO { assertEquals((renewed.status,read.status),(Status.Ok,Status.Ok)); assertEquals(after,ends._2,"nothing here moves the end") }
      // The store's clock cannot be moved: the stored end is moved behind it instead.
      _ <- IO.blocking(f.services.database.transaction(c => Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()-interval '1 second' WHERE digest=?",Wire.hash(provided.stripPrefix(f.session+"=")))))
      ended <- (f.refresh(provided),f.get(root,Some(provided))).tupled
      kept <- (f.refresh(password),f.get(root,Some(password))).tupled
      _ <- IO {
        assertEquals((ended._1.status,ended._2.status),(Status.Unauthorized,Status.Unauthorized))
        assertEquals((kept._1.status,kept._2.status),(Status.Ok,Status.Ok))
      }
    } yield () }.unsafeRunSync()
  }

  test("without the block the two routes do not exist and the administrators' view says so; with it the view names each provider's redirect address, to an administrator alone") {
    val paths=List(Method.POST -> s"$root/sso/acme/start",Method.GET -> s"$root/sso/acme/callback?code=code-1&state=${Wire.secret()}")
    def asked(f: Fixture): IO[List[Reply]] = paths.traverse((method,path) =>
      if(method==Method.POST) f.send(method,path,List("Host"->f.host,"Origin"->f.origin,"Content-Type"->UebaClient.media),"""{"returnTo":"/"}""") else f.callback(path,Nil))
    val absent=fixture(config => config.copy(accounts=Some(accounts()))).use { f => for {
      replies <- asked(f)
      administrator <- f.login("a").map(_.cookie(f.session))
      view <- f.get(s"$root/admin/sign-in",Some(administrator))
      _ <- IO {
        assertEquals(replies.map(_.status),List(Status.NotFound,Status.NotFound))
        unkept(replies(1))
        assertEquals((view.status,view.json.hcursor.get[Vector[Json]]("providers").toOption,view.json.hcursor.downField("origin").focus),(Status.Ok,Some(Vector.empty),Some(Json.Null)))
      }
    } yield () }
    val present=fixture(signIn(Vector(provider("acme",person("code-1","subject-1","dana"))),Vector(everyone("acme","admit")))).use { f => for {
      anonymous <- f.get(s"$root/admin/sign-in",None)
      other <- f.login("b").map(_.cookie(f.session))
      forbidden <- f.get(s"$root/admin/sign-in",Some(other))
      administrator <- f.login("a").map(_.cookie(f.session))
      view <- f.get(s"$root/admin/sign-in",Some(administrator))
      _ <- IO {
        assertEquals(List(anonymous,forbidden,view).map(_.status),List(Status.Unauthorized,Status.Forbidden,Status.Ok))
        assertEquals(view.json.hcursor.downField("providers").downArray.get[String]("redirect").toOption,Some(s"${f.origin}$root/sso/acme/callback"))
      }
    } yield () }
    // With the master switch off the three paths are no routes, as every path of the imperative accounts.
    val off=fixture(identity).use { f => for {
      replies <- asked(f)
      view <- f.get(s"$root/admin/sign-in",None)
      policy <- f.get(s"$root/policy",None)
      _ <- IO(assertEquals((replies:+view).map(_.status),List.fill(3)(policy.status)))
    } yield () }
    (absent *> present *> off).unsafeRunSync()
  }
}
