package haystack.http

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import haystack.api
import haystack.auth.{AccountService, Auth, AuthFixtures, ImperativeRuntime}
import haystack.storage.{ContractSuite, TestSupport}
import haystack.storage.postgres.PostgresStorage
import io.circe.Json
import java.sql.{Connection, DriverManager}
import java.time.Clock
import org.http4s.{Header, Method, Request, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{IndexingPolicy, PasswordHasher}
import ponygirls.runtime.{CredentialFile, JdbcDatabase}
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL only: what the routes answer when PostgreSQL does not finish a request's work within a time bound of the
  * configuration: a statement that `statementTimeoutMs` ends (SQLSTATE 57014), and a request that waits for a
  * connection of the pool beyond `queueTimeoutMs`. Each is `503 unavailable`, to be sent again, and that is what a
  * store that bounds the duration of a unit of work is answered as (`unit-too-long`, `StoreFailureHttpContract`).
  * Real time: the two bounds are given short through the limits of the database the routes are opened over. */
final class PostgresTimeBoundsHttpTest extends ContractSuite {
  import AuthFixtures.*
  private val StatementBound = 1.second
  private val QueueBound = 300.millis
  private val headers = List("Host" -> "ts.test:8445", "Content-Type" -> "application/json", "Authorization" -> ("Bearer " + AliceToken))
  private val Unavailable = (503, Some(("unavailable", "unavailable")), Option.empty[String])

  test("a read whose statement PostgreSQL ends at its time bound, and one that waits for a connection beyond the pool's bound, are each answered 503 unavailable without Retry-After, after the bound and not before; made again once the table is free, the read answers") { directory { dir =>
    val auth = Auth.load(passwordConfig(dir))
    run(TestSupport.emptyDatabaseWithConfig.use { case (config, database) =>
      // The routes get one connection, so that a second request waits for the first one's, and the two short bounds.
      val bounded = config.copy(limits = config.limits.copy(maxConnections = 1, maxQueued = 4, queueTimeout = QueueBound, statementTimeout = StatementBound))
      val holder = Resource.make(IO.blocking(DriverManager.getConnection(config.jdbcUrl, config.user, CredentialFile.read(config.passwordFile))))(connection => IO.blocking(connection.close()))
      (JdbcDatabase.resource(bounded), ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2), holder).tupled.use { case (served, runtime, other) =>
        val starting = PostgresStorage(database, ServerUnderTest.Policy, None, IndexingPolicy.defaults)
        val storage = PostgresStorage(served, ServerUnderTest.Policy, None, IndexingPolicy.defaults)
        val accounts = new AccountService(storage.accounts, () => auth, runtime, IndexingPolicy.defaults)
        /** A read of the item through the routes: the status, the failure's code and message, `Retry-After`, and how long it took. */
        def read(http: Http, ws: WebSocketBuilder2[IO]): IO[((Int, Option[(String, String)], Option[String]), FiniteDuration)] = {
          val request = headers.foldLeft(Request[IO](Method.POST, Uri.unsafeFromString("/api/v1/get")).withEntity(Wire.encode(api.GetRequest.codecJson, api.GetRequest("p:held", None)).noSpaces))(
            (request, header) => request.putHeaders(Header.Raw(CIString(header._1), header._2)))
          http.routes(ws).orNotFound(request).flatMap(response => response.as[String].map { text =>
            val failure = Option.when(response.status.code != 200)(Wire.decode(api.Failure.codecJson, io.circe.parser.parse(text).getOrElse(Json.Null))).map(failure => failure.code -> failure.message)
            (response.status.code, failure, response.headers.get(CIString("Retry-After")).map(_.head.value))
          }).timed.map(_.swap)
        }
        def statement(connection: Connection, sql: String): Unit = Using.resource(connection.createStatement())(_.execute(sql))
        /** Whether a backend of the database waits for a lock, as the other session sees it. */
        def waitingForLock(connection: Connection): Boolean = Using.resource(connection.createStatement()) { query =>
          Using.resource(query.executeQuery("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'")) { rows => rows.next(); rows.getInt(1) > 0 }
        }
        def untilWaiting(left: Int): IO[Unit] = IO.blocking(waitingForLock(other)).flatMap {
          case true => IO.unit
          case false if left > 0 => IO.sleep(10.millis) *> untilWaiting(left - 1)
          case false => IO.raiseError(new AssertionError("the first read did not come to wait for the table"))
        }
        for {
          _ <- starting.migrate(TestSupport.Activity)
          _ <- accounts.install(auth)
          _ <- starting.initializeProjection
          _ <- starting.items.commit(TestSupport.op("p:held", 0, TestSupport.doc()), TestSupport.Alice, TestSupport.Now)
          hub <- LiveHub.create
          http = new ServerUnderTest(storage, accounts, hub, () => auth, None).http
          ws <- WebSocketBuilder2[IO]
          before <- read(http, ws)
          // Another session holds the items' table: a read of it waits, until PostgreSQL ends its statement.
          _ <- IO.blocking { other.setAutoCommit(false); statement(other, "LOCK TABLE items IN ACCESS EXCLUSIVE MODE") }
          // A read with the instant at which its answer was there.
          answered = read(http, ws).flatMap(answer => IO.monotonic.map(answer -> _))
          first <- answered.start
          _ <- untilWaiting(80)
          // The pool's one connection is the first read's: this one waits for it, until the queue's bound.
          (queued, queuedAt) <- answered
          (ended, endedAt) <- first.joinWithNever
          _ <- IO.blocking(other.rollback())
          after <- read(http, ws)
        } yield {
          assertEquals((before._1._1, queued._1, ended._1, after._1._1), (200, Unavailable, Unavailable, 200))
          // The queue's bound ended the second read, and not the statement's: it was answered while the first one,
          // which held the pool's one connection, still waited for the table.
          assert(queuedAt < endedAt, s"the queued read was answered ${queuedAt - endedAt} after the read that held the connection")
          assert(queued._2 >= QueueBound, s"the queued read was answered after ${queued._2}")
          assert(ended._2 >= StatementBound, s"the read of the held table was answered after ${ended._2}")
        }
      }
    })
  } }
}
