package haystack.http

import cats.effect.{Deferred, IO, Resource}
import haystack.api
import haystack.auth.{AccountService, Auth, AuthFixtures, ImperativeRuntime}
import haystack.storage.{ContractSuite, TestSupport}
import haystack.storage.postgres.PostgresStorage
import ponygirls.wire.Ueba
import java.sql.{Connection, DriverManager}
import java.time.Clock
import org.http4s.{Header, Method, Request, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{IndexingPolicy, PasswordHasher}
import ponygirls.runtime.{CredentialFile, JdbcDatabase, JdbcLimits}
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL only: what the routes answer when PostgreSQL does not finish a request's work within a time bound of the
  * configuration: a statement that `statementTimeoutMs` ends (SQLSTATE 57014), and a request that waits for a
  * connection of the pool beyond `queueTimeoutMs`. Each is `503 unavailable`, to be sent again, and that is what a
  * store that bounds the duration of a unit of work is answered as (`unit-too-long`, `StoreFailureHttpContract`).
  * Real time, one bound to a case: the case gives its bound short through the limits of the database the routes are
  * opened over, and every other time bound of those limits is longer than the suite allows a case. So only the case's
  * own bound can end a request that waits, and no answer depends on which of two bounds expires first or on how soon
  * a request comes to wait: a case waits for what it needs to see for as long as that takes. */
final class PostgresTimeBoundsHttpTest extends ContractSuite {
  import AuthFixtures.*
  private val StatementBound = 1.second
  private val QueueBound = 300.millis
  /** A time bound that plays no part in a case: longer than the suite allows a case (`munitTimeout`), so that a case
    * in which it expires has failed by the suite's bound, whatever it goes on to see; finite, so that such a case
    * ends. It does not lengthen a case that passes: what it bounds there ends when the case lets go of the table. */
  private val OutOfReach = munitTimeout.toMillis.millis * 2
  /** `limits` with every time bound out of reach: a case gives the one it is about. */
  private def outOfReach(limits: JdbcLimits): JdbcLimits = limits.copy(queueTimeout = OutOfReach, connectTimeout = OutOfReach,
    statementTimeout = OutOfReach, lockTimeout = OutOfReach, idleTransactionTimeout = OutOfReach, socketTimeout = OutOfReach)
  private val headers = List("Host" -> "ts.test:8445", "Content-Type" -> Ueba.MediaType, "Accept" -> Ueba.MediaType, "Authorization" -> ("Bearer " + AliceToken))
  /** What a read is answered: the status, the failure's code and message, `Retry-After`. */
  private type Answer = (Int, Option[(String, String)], Option[String])
  private val Unavailable: Answer = (503, Some(("unavailable", "unavailable")), None)
  /** A read on a fiber of its own: empty while it is not answered, then its answer and how long that took. */
  private type Reading = Deferred[IO, Either[Throwable, (Answer, FiniteDuration)]]

  /** The routes of a server over a database with the item `p:held`, and the session with which a case holds the
    * items' table. */
  private final class Served(http: Http, ws: WebSocketBuilder2[IO], other: Connection) {
    private val request = headers.foldLeft(Request[IO](Method.POST, Uri.unsafeFromString("/api/v1/get")).withEntity(Ueba.encode(api.GetRequest.codecUeba, api.GetRequest("p:held", None))))(
      (request, header) => request.putHeaders(Header.Raw(CIString(header._1), header._2)))
    /** A read of the item through the routes: what it is answered, and how long that took. */
    val read: IO[(Answer, FiniteDuration)] = IO.defer(http.routes(ws).orNotFound(request)).flatMap(response => response.body.compile.to(Array).map { bytes =>
      val failure = Option.when(response.status.code != 200)(Ueba.decode(api.Failure.codecUeba, bytes).fold(throw _, identity)).map(failure => failure.code -> failure.message)
      (response.status.code, failure, response.headers.get(CIString("Retry-After")).map(_.head.value))
    }).timed.map(_.swap)
    /** The read on a fiber of its own. */
    val reading: IO[Reading] = Deferred[IO, Either[Throwable, (Answer, FiniteDuration)]].flatTap(answered => read.attempt.flatMap(answered.complete).start)
    /** The case's session takes the items' table for itself: a read of the item waits for the table until `free`. */
    val hold: IO[Unit] = IO.blocking { other.setAutoCommit(false); Using.resource(other.createStatement())(_.execute("LOCK TABLE items IN ACCESS EXCLUSIVE MODE")); () }
    val free: IO[Unit] = IO.blocking(other.rollback())
    /** How many sessions wait for the items' table. From `pg_locks`, which every statement reads anew: of
      * `pg_stat_activity` a transaction keeps the sessions of its first look, and the case's session is in one while
      * it holds the table, so that view would not show a connection that the pool opened afterwards. */
    private val waiting: IO[Int] = IO.blocking(Using.resource(other.createStatement()) { query =>
      Using.resource(query.executeQuery("SELECT count(*) FROM pg_locks WHERE locktype = 'relation' AND relation = 'items'::regclass" +
        " AND database = (SELECT oid FROM pg_database WHERE datname = current_database()) AND NOT granted")) { rows => rows.next(); rows.getInt(1) }
    })
    /** Left once the read `started` was answered, right once `sessions` sessions wait for the table: whichever the
      * case sees first, however long it takes. No count ends the wait: a read is answered in the end, by a bound out
      * of reach at the latest. */
    def answeredOrWaiting(started: Reading, sessions: Int): IO[Either[(Answer, FiniteDuration), Unit]] = started.tryGet.flatMap {
      case Some(answered) => IO.fromEither(answered).map(Left(_))
      case None => waiting.flatMap(count => if (count >= sessions) IO.pure(Right(())) else IO.sleep(10.millis) >> answeredOrWaiting(started, sessions))
    }
  }
  /** Runs `body` over the routes of a server whose database is opened under the limits that `bound` makes of those
    * with every time bound out of reach. The start-up and the item go through the database as the fixture opens it,
    * under no bound of a case. */
  private def served[A](bound: JdbcLimits => JdbcLimits)(body: Served => IO[A]): A = directory { dir =>
    val auth = Auth.load(passwordConfig(dir))
    val fixture = for {
      (config, database) <- TestSupport.emptyDatabaseWithConfig
      pool <- JdbcDatabase.resource(config.copy(limits = bound(outOfReach(config.limits))))
      runtime <- ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2)
      // Opened last and so closed first: when a case ends while its session holds the table, the table is free, and
      // what waits for it ends, before the pool waits for its requests to end.
      other <- Resource.make(IO.blocking(DriverManager.getConnection(config.jdbcUrl, config.user, CredentialFile.read(config.passwordFile))))(connection => IO.blocking(connection.close()))
      starting = PostgresStorage(database, ServerUnderTest.Policy, None, IndexingPolicy.defaults)
      storage = PostgresStorage(pool, ServerUnderTest.Policy, None, IndexingPolicy.defaults)
      routes <- Resource.eval(for {
        _ <- starting.migrate(TestSupport.Activity)
        _ <- new AccountService(ponygirls.auth.UnitsOpen.counted(starting.accounts), () => auth, runtime, IndexingPolicy.defaults).install(auth)
        _ <- starting.initializeProjection
        _ <- starting.items.commit(TestSupport.op("p:held", 0, TestSupport.doc()), TestSupport.Alice, TestSupport.Now)
        hub <- LiveHub.create
        ws <- WebSocketBuilder2[IO]
      } yield new Served(new ServerUnderTest(storage, new AccountService(ponygirls.auth.UnitsOpen.counted(storage.accounts), () => auth, runtime, IndexingPolicy.defaults), hub, () => auth, None).http, ws, other))
    } yield routes
    run(fixture.use(body))
  }

  test("a read whose statement PostgreSQL ends at its time bound is answered 503 unavailable without Retry-After, after the bound and not before; made again once the table is free, the read answers") {
    served(_.copy(statementTimeout = StatementBound)) { routes =>
      for {
        (before, _) <- routes.read
        _ <- routes.hold
        // Nothing else is in flight and no other bound is within reach: the read waits for the table until PostgreSQL
        // ends its statement.
        (ended, took) <- routes.read
        _ <- routes.free
        (after, _) <- routes.read
      } yield {
        assertEquals((before._1, ended, after._1), (200, Unavailable, 200))
        assert(took >= StatementBound, s"the read of the held table was answered after $took")
      }
    }
  }

  test("a read that waits for a connection beyond the pool's bound is answered 503 unavailable without Retry-After, after the bound and not before, while the read that has the pool's one connection still waits for the table; once the table is free that one answers, and the read made again answers too") {
    // The routes get one connection, so that a second request waits for the first one's, and the short bound of that wait.
    served(_.copy(maxConnections = 1, maxQueued = 4, queueTimeout = QueueBound)) { routes =>
      for {
        (before, _) <- routes.read
        _ <- routes.hold
        first <- routes.reading
        // The first read has the pool's one connection and waits on it for the table. No bound within reach ends that
        // wait: it lasts until the case lets go of the table.
        _ <- routes.answeredOrWaiting(first, sessions = 1).flatMap(_.fold(answered => IO(fail(s"the first read was answered before it came to wait for the table: $answered")), IO.pure))
        second <- routes.reading
        // The second read has no connection to wait for the table on: the queue's bound alone can end it. A second
        // session that waits for the table is a read that the pool admitted.
        (queued, took) <- routes.answeredOrWaiting(second, sessions = 2).flatMap(_.fold(IO.pure, _ => IO(fail("the pool admitted the second read: it waits for the table as the first one does"))))
        firstWaits <- first.tryGet.map(_.isEmpty)
        _ <- routes.free
        (ended, _) <- first.get.rethrow
        (again, _) <- routes.read
      } yield {
        // The table was held throughout: the read that has the connection cannot have been answered.
        assert(firstWaits, "the read that has the pool's one connection was answered before the queued one")
        assertEquals((before._1, queued, ended._1, again._1), (200, Unavailable, 200, 200))
        assert(took >= QueueBound, s"the queued read was answered after $took")
      }
    }
  }
}
