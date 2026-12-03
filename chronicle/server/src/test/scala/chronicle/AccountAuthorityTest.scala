package chronicle

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.api.*
import java.sql.{Connection,DriverManager}
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger}
import ponygirls.runtime.{BlockingJdbcDatabase,JdbcConnectionFactory}
import scala.concurrent.duration.*
import scala.util.Using

class AccountAuthorityTest extends munit.FunSuite {
  override val munitTimeout=90.seconds
  private def config: IO[Config] = IO {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    Fixtures.config()
  }
  private def database(config: Config): Resource[IO,Database] = Resource.make(IO.blocking {
    val db=new Database(config,IndexProfileCatalog.current(config)); db.initialize(); db
  })(db => IO.blocking(db.close()))

  test("BG GoodCommunication specified: stale WS Logout cannot revoke a reassigned session or store a success receipt") {
    (for {
      c <- Resource.eval(config)
      db <- database(c)
    } yield (c,db)).use { case (c,db) => IO.blocking {
      val auth=new Auth(db,c)
      val secret=Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2
      val owner=auth.browser(secret)
      db.transaction(x => Sql.exec(x,"UPDATE ponygirls_account_sessions SET owner='b' WHERE digest=?",Wire.hash(secret)))
      val request=ClientEnvelope(UUID.randomUUID(),Operation.Logout())
      assertEquals(intercept[DomainError](auth.mutate(owner,request)).code,"unauthorized")
      assertEquals(auth.browser(secret).user.id,"b")
      assertEquals(db.transaction(x => Sql.one(x,"SELECT count(*) FROM ch_mutations WHERE owner='a' AND request_id=?",request.requestId)(_.getInt(1)).get),0)
    }}.unsafeRunSync()
  }

  test("BG GoodCommunication specified: password format validation preserves credential normalization and rolls back invalid configuration") {
    (for {
      c <- Resource.eval(config)
      db <- database(c)
    } yield (c,db)).use { case (c,db) => IO.blocking {
      val auth=new Auth(db,c)
      val secret=Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2
      val original=Config.credential(c.users.find(_.id=="a").get.passwordHashFile)
      val file=java.nio.file.Files.createTempFile("chronicle-invalid-password-",".hash")
      val changed=c.copy(users=c.users.map(u => if(u.id=="a") u.copy(passwordHashFile=file.toString) else u))
      val reload=new Database(changed,db.profiles)
      try {
        java.nio.file.Files.writeString(file,"not-a-password-hash")
        assertEquals(intercept[DomainError](reload.initialize()).code,"config")
        assertEquals(auth.browser(secret).user.id,"a")
        assertEquals(db.transaction(x => Sql.one(x,"SELECT credential FROM ch_users WHERE id='a'")(_.getString(1)).get),original)
        java.nio.file.Files.writeString(file,original+"\r\n")
        reload.initialize()
        assertEquals(auth.browser(secret).user.id,"a")
      } finally { reload.close(); java.nio.file.Files.deleteIfExists(file) }
    }}.unsafeRunSync()
  }

  // A configured user whose `ch_users` row is disabled by other means than a start (row 28 of the move's design: any
  // writer's disabling refuses the user at once): its sign-in is refused as a login that selects nobody, whatever the
  // password, on both routes, and leaves no session; enabled again, it signs in. Before the sessions moved onto the
  // library the sign-in's statement selected enabled rows only; since then the directory given to the library has the
  // user disabled while the row is.
  test("a configured user's sign-in while its user row is disabled by SQL is unauthorized on both routes, with the right password as with a wrong one, and leaves no session; enabled again it signs in") {
    (for {
      c <- Resource.eval(config)
      db <- database(c)
    } yield (c,db)).use { case (c,db) => IO.blocking {
      val auth=new Auth(db,c)
      def sessions(): Int = db.transaction(x => Sql.one(x,"SELECT count(*) FROM ponygirls_account_sessions WHERE owner='a'")(_.getInt(1)).get)
      val before=sessions()
      db.transaction(x => Sql.exec(x,"UPDATE ch_users SET enabled=false WHERE id='a'"))
      try {
        List("synthetic","wrong synthetic").foreach { password =>
          val legacy=intercept[DomainError](Fixtures.signIn(auth,LoginRequest("a",password)))
          val account=intercept[DomainError](Fixtures.admitted(auth.accountLogin(_,"a",password)))
          assertEquals(List(legacy,account).map(refused => (refused.code,refused.detail)),List.fill(2)(("unauthorized","invalid credentials")),password.takeWhile(_!=' '))
        }
        assertEquals(sessions(),before)
      } finally db.transaction(x => Sql.exec(x,"UPDATE ch_users SET enabled=true WHERE id='a'"))
      assertEquals(auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2).user.id,"a")
      assertEquals(sessions(),before+1)
    }}.unsafeRunSync()
  }

  // A sign-out beside a start that ends its session (the open point of the shared library's `endSession`): the route has
  // resolved the session, a start then ends it, and the sign-out's unit judges again. A start that disabled the user is
  // answered by the user's row, "session revoked"; one that changed the user's password hash ended the session and left
  // the user enabled, and the unit finds no session under the row's lock, "session expired or revoked". Both sign-outs,
  // and the WebSocket's, answer `unauthorized` and remove nothing; no receipt is stored for the refused Logout.
  List("disabled" -> "session revoked","password" -> "session expired or revoked").foreach { (change,detail) =>
    test(s"a sign-out whose session a start ended after the route resolved it is refused, unauthorized '$detail' ($change), on the legacy and the account sign-out and the WebSocket's Logout") {
      (for {
        c <- Resource.eval(config)
        db <- database(c)
      } yield (c,db)).use { case (c,db) => IO.blocking {
        val auth=new Auth(db,c)
        val actor=Vector(ponygirls.auth.AccountJson.actor("a"))
        val file=java.nio.file.Files.createTempFile("chronicle-sign-out-",".hash"); java.nio.file.Files.writeString(file,Password.hash("different synthetic".toCharArray))
        val changed=change match {
          case "disabled" => c.copy(users=c.users.map(u => if(u.id=="a") u.copy(enabled=false) else u))
          case "password" => c.copy(users=c.users.map(u => if(u.id=="a") u.copy(passwordHashFile=file.toString) else u))
        }
        try {
          val identity=auth.browser(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
          val other=Fixtures.signIn(auth,LoginRequest("b","synthetic"))._2
          Using.resource(new Database(changed,db.profiles))(_.initialize())
          val request=ClientEnvelope(UUID.randomUUID(),Operation.Logout())
          List[() => Any](() => auth.logout(identity),() => auth.accountLogout(identity,actor),() => auth.mutate(identity,request)).foreach { signOut =>
            val refused=intercept[DomainError](signOut())
            assertEquals((refused.code,refused.detail),("unauthorized",detail))
          }
          assertEquals(db.transaction(x => Sql.one(x,"SELECT count(*) FROM ch_mutations WHERE owner='a' AND request_id=?",request.requestId)(_.getInt(1)).get),0)
          assertEquals(auth.browser(other).user.id,"b","another user's session is as it was")
        } finally { java.nio.file.Files.deleteIfExists(file); db.initialize() }
      }}.unsafeRunSync()
    }
  }

  /** A pause between the two units of a configured user's sign-in: the first read the directory and ended for want of
    * the password's derivation, which was then made; the second is about to read the directory again. The sign-in holds
    * no transaction and no lock there. The directory's statement is the first of each unit: the pause is taken before
    * the second one of an armed sign-in is prepared. */
  private final case class UnitPause(entered: CountDownLatch,release: CountDownLatch,units: AtomicInteger,armed: AtomicBoolean) {
    private def invoke(target: Object,method: java.lang.reflect.Method,args: Array[Object]): Object =
      try method.invoke(target,args*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
    def connection(underlying: Connection): Connection = java.lang.reflect.Proxy.newProxyInstance(classOf[Connection].getClassLoader,Array(classOf[Connection]),(_,method,args) => {
      val arguments=if(args==null) Array.empty[Object] else args
      if(method.getName=="prepareStatement" && arguments(0).asInstanceOf[String].startsWith("SELECT * FROM ponygirls_imperative_users") && armed.get() && units.incrementAndGet()==2) {
        armed.set(false)
        entered.countDown()
        Check(release.await(15,TimeUnit.SECONDS),"test","sign-in barrier release timed out")
      }
      invoke(underlying,method,arguments)
    }).asInstanceOf[Connection]
  }

  List("legacy","account").foreach { endpoint => List("disabled","removed","password").foreach { change =>
    test(s"BG GoodCommunication specified: $endpoint login cannot survive $change reconciliation between credential lookup and session insertion") {
      (for {
        original <- Resource.eval(config)
        pause=UnitPause(new CountDownLatch(1),new CountDownLatch(1),new AtomicInteger(0),new AtomicBoolean(false))
        runtime=BlockingJdbcDatabase.withConnectionFactory(original.jdbcConfig,new JdbcConnectionFactory {
          def open(url: String,properties: java.util.Properties): Connection=pause.connection(DriverManager.getConnection(url,properties))
        })
        db <- Resource.make(IO.blocking { val db=Database.withRuntime(original,IndexProfileCatalog.current(original),runtime); db.initialize(); db })(db => IO.blocking(db.close()))
      } yield (original,pause,db)).use { case (original,pause,db) =>
        val auth=new Auth(db,original)
        val login=IO.blocking { pause.armed.set(true); if(endpoint=="legacy") Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2 else Fixtures.admitted(auth.accountLogin(_,"a","synthetic"))._2 }
        Resource.make(login.start)(fiber => IO(pause.release.countDown()) *> fiber.cancel).use { loginFiber => for {
          _ <- IO.blocking(assert(pause.entered.await(5,TimeUnit.SECONDS),"login must reach the barrier between its units"))
          changed <- IO.blocking {
            change match {
              case "disabled" => original.copy(users=original.users.map(u => if(u.id=="a") u.copy(enabled=false) else u))
              case "removed" => original.copy(users=original.users.filterNot(_.id=="a"))
              case "password" =>
                val file=java.nio.file.Files.createTempFile("chronicle-login-password-",".hash")
                java.nio.file.Files.writeString(file,Password.hash("different synthetic".toCharArray))
                original.copy(users=original.users.map(u => if(u.id=="a") u.copy(passwordHashFile=file.toString) else u))
            }
          }
          // The sign-in holds nothing between its units: the reconciliation is not held up and completes.
          _ <- database(changed).use(_ => IO.unit).timeout(10.seconds)
          _ <- IO(pause.release.countDown())
          // Its second unit judges the user as the reconciliation left it, under the owner's exclusion: the projection
          // row (disabled, removed) or the fingerprint (another password hash). It is refused and leaves no session.
          outcome <- loginFiber.joinWithNever.attempt
          _ <- IO(assertEquals(outcome.left.map { case d: DomainError => d.code; case other => other.toString }.map(_ => "a session"),Left("unauthorized")))
          _ <- if(change=="password") IO.unit else IO.blocking(db.initialize())
          _ <- IO.blocking(assertEquals(db.transaction(c => Sql.one(c,"SELECT count(*) FROM ponygirls_account_sessions WHERE owner='a'")(_.getInt(1))),Some(0)))
        } yield () }
      }.unsafeRunSync()
    }
  } }
}
