package blabber.http

import blabber.api
import blabber.application.StoreFailures
import blabber.domain.{Presence}
import blabber.support.*
import blabber.support.Fixtures.{AlicePerson, MainRoom, Root}
import cats.effect.{IO, Ref, Resource}
import cats.syntax.all.*
import org.http4s.websocket.WebSocketFrame
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The routes and the chat store of a case, between them a store that fails where the case says: the in-memory store
  * with the shared module's in-memory accounts, or one owned PostgreSQL database for both. */
trait FailingRoutes {
  def label: String
  def routes: Resource[IO, (Routes, FailingChatStore)]
  /** The chat store alone, for a case of the live hub without the account layer. */
  def store: StoreAdapter
}
object MemoryFailingRoutes extends FailingRoutes {
  val label = "memory"
  val store: StoreAdapter = MemoryAdapter
  def routes: Resource[IO, (Routes, FailingChatStore)] =
    Routes.over(Fixtures.limits, chat => new FailingChatStore(chat), Fixtures.live, Backend.memory, told = true, SearchSetup.lexical, None)
}
/** The in-memory store behind the store that fails, behind a store that writes the acknowledgements of pulls later, in
  * steps ([[blabber.support.BatchingPullStore]]): a failure the case arms for a pull meets the step. */
object BatchingFailingRoutes extends FailingRoutes {
  val label = "batching"
  val store: StoreAdapter = BatchingAdapter
  def routes: Resource[IO, (Routes, FailingChatStore)] =
    Routes.over(Fixtures.limits, chat => BatchingPullStore.over(new FailingChatStore(chat)), Fixtures.live, Backend.memory, told = true,
      SearchSetup.lexical, None).map((routes, store) => (routes, store.inner))
}
object PostgresFailingRoutes extends FailingRoutes {
  val label = "postgres"
  val store: StoreAdapter = PostgresAdapter
  def routes: Resource[IO, (Routes, FailingChatStore)] = PostgresAdapter.database(PostgresAdapter.config).flatMap { database =>
    Routes.over(Fixtures.limits, chat => new FailingChatStore(chat), Fixtures.live, Backend.postgres(database), told = true, SearchSetup.lexical, None)
  }
}

/** One owned ClickHouse database for the chat rows and the accounts, the store that fails under the routes' units of
  * work and under the steps in which the storage writes the acknowledgements of pulls
  * ([[blabber.support.ClickHouseHeld]]): a failure the case arms for a pull meets the step. */
object ClickHouseFailingRoutes extends FailingRoutes {
  val label = "clickhouse"
  val store: StoreAdapter = blabber.support.ClickHouseAdapter
  def routes: Resource[IO, (Routes, FailingChatStore)] = ClickHouseHeld.routes.map((routes, held) => (routes, held.inner))
}

/** What a client is answered, and what is logged, when the chat store itself fails the unit of work of a request or of
  * a live socket ([[blabber.storage.ChatStore]], "Failures of the store"), class by class: through the production
  * routes and the live hub over a store that fails where a case says ([[FailingChatStore]]), on the in-memory store
  * and on PostgreSQL. Neither store of today raises one of the classes by itself. No assertion shows a body or a
  * credential: replies print their status only. */
abstract class StoreFailureHttpContract(world: FailingRoutes) extends ChatSuite {
  /** The bound of a case is the leg's (owner decision Q297). */
  override protected def bound: scala.concurrent.duration.FiniteDuration = world.store.bound
  private def check(name: String)(body: (Routes, FailingChatStore) => IO[Unit]): Unit = test(s"$name [${world.label}]") { run(world.routes.use(body.tupled)) }
  private val conflict = FailingChatStore.failure(StorageFailureClass.ConflictWithWriter)
  private val unknown = FailingChatStore.failure(StorageFailureClass.OutcomeUnknown)
  private def history(routes: Routes): IO[Reply] =
    routes.call("history", Accounts.Alice, api.HistoryRequest.codecJson, api.HistoryRequest("deploy-sync", None, None, 10, false))
  /** What a refusal says: its status, code, message, reason and `Retry-After`. */
  private def refusal(reply: Reply): (Int, String, String, Option[String], Option[String]) =
    (reply.status, reply.failure.code, reply.failure.message, reply.failure.reason, reply.header("Retry-After"))
  /** The lines written since `before`: the failure lines, and the status of each request the request log names. */
  private def logged(routes: Routes, before: Int): IO[(Vector[String], Vector[Int])] = routes.lines.get.map { lines =>
    val fresh = lines.drop(before)
    (fresh.filter(_.startsWith("blabber ")), fresh.flatMap(line => io.circe.parser.parse(line).toOption.flatMap(_.hcursor.get[Int]("status").toOption)))
  }
  /** The requests of a case: each with the entry of the store that its unit of work takes, and its route's name. */
  private def requests(routes: Routes): Vector[(String, StoreEntry, IO[Reply])] = Vector(
    ("attach", StoreEntry.Transaction, routes.attach(Accounts.Bob, "pi:b1", "reviewer")),
    ("post", StoreEntry.Transaction, routes.post(Accounts.Alice, "pi:a1", "words", requestId = "call-1")),
    ("pull", StoreEntry.Transaction, routes.pull(Accounts.Alice, "pi:a1", 0)),
    ("history", StoreEntry.Read, history(routes)))

  check("a request whose unit of work the store refused for another writer is answered unavailable with the shortest wait and a message of its own, and no failure is logged; the same request again succeeds") { (routes, store) => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api").map(reply => assertEquals(reply.status, 200))
    _ <- requests(routes).traverse_ { (route, entry, request) => for {
      before <- routes.lines.get.map(_.size)
      _ <- store.failNext(entry, conflict, FailurePoint.Refused)
      refused <- request
      _ = assertEquals(refusal(refused), (503, "unavailable", "the store was written by another process first; retry", None, Some("1")), route)
      lines <- logged(routes, before)
      _ = assertEquals(lines, (Vector.empty, Vector(503)), route)
      again <- request
      _ = assertEquals(again.status, 200, route)
    } yield () }
    // The refused post was not stored, and its request made again was: the room holds one message.
    stored <- history(routes).map(_.as(api.HistoryResult.codecJson).messages.map(_.body))
    _ = assertEquals(stored, List("words"))
  } yield () }

  check("a request whose unit of work the store failed in any other way is answered as an outage, and one line names its route and the store's code; the same request again succeeds") { (routes, store) => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api").map(reply => assertEquals(reply.status, 200))
    failures = FailingChatStore.classified.filter(_ != conflict)
    _ <- (for { failure <- failures; request <- requests(routes) } yield (failure, request)).traverse_ { case (failure, (route, entry, request)) => for {
      before <- routes.lines.get.map(_.size)
      _ <- store.failNext(entry, failure, FailurePoint.Refused)
      failed <- request
      clue = s"$route ${failure.failureClass.code}"
      _ = assertEquals(refusal(failed), (503, "unavailable", "service unavailable", None, Some(Http.UnavailableRetryAfterSeconds.toString)), clue)
      lines <- logged(routes, before)
      _ = assertEquals(lines, (Vector(s"blabber failure route=$route error=${failure.failureClass.code}"), Vector(503)), clue)
      again <- request
      _ = assertEquals(again.status, 200, clue)
    } yield () }
  } yield () }

  check("a post that took effect although the store could not tell is answered as an outage; the same request again is its replay") { (routes, store) => for {
    _ <- routes.attach(Accounts.Alice, "pi:a1", "api").map(reply => assertEquals(reply.status, 200))
    _ <- store.failNext(StoreEntry.Transaction, unknown, FailurePoint.AfterCommit)
    failed <- routes.post(Accounts.Alice, "pi:a1", "words", requestId = "call-1")
    _ = assertEquals(refusal(failed), (503, "unavailable", "service unavailable", None, Some(Http.UnavailableRetryAfterSeconds.toString)))
    again <- routes.post(Accounts.Alice, "pi:a1", "words", requestId = "call-1")
    posted = again.as(api.PostResult.codecJson)
    _ = assertEquals((again.status, posted.seq, posted.replayed), (200, 1, true))
  } yield () }

  private def ping(room: Option[String]): WebSocketFrame =
    WebSocketFrame.Text(Wire.encode(api.LiveFrame.codecJson, api.LiveFrame("ping", Some("n"), Some(1.0), None, room, None)).noSpaces)
  private def drain(socket: LiveSocket): IO[Vector[WebSocketFrame]] = socket.take.flatMap(_.fold(IO.pure(Vector.empty[WebSocketFrame]))(frame => drain(socket).map(frame +: _)))
  private def pongs(frames: Vector[WebSocketFrame]): Int = frames.count { case WebSocketFrame.Text(text, _) => text.contains("\"pong\""); case _ => false }
  private def closes(frames: Vector[WebSocketFrame]): Vector[Int] = frames.collect { case close: WebSocketFrame.Close => close.closeCode }

  test(s"a person's report that the store goes on refusing for another writer ends no socket and logs no failure: the ping is answered and the next ping records the report; another failure of the store closes the socket as an outage and logs its code [${world.label}]") {
    run(world.store.store.use { plain =>
      val store = new FailingChatStore(plain)
      (for {
        chat <- Resource.eval(World.create(store, Fixtures.limits))
        sessions <- Resource.eval(TestSessions.create)
        lines <- Resource.eval(Ref.of[IO, Vector[String]](Vector.empty))
        hub <- LiveHub.resource(chat.service, chat.service, chat.commits, Fixtures.live, LiveTiming(Routes.Heartbeat), chat.time, line => lines.update(_ :+ line))
        _ <- Resource.eval(chat.join(AlicePerson))
        _ <- Resource.eval(chat.commits.whenSettled)
        socket <- hub.register(AlicePerson, sessions.standing(AlicePerson)).evalMap(_.fold(IO.raiseError[LiveSocket](new AssertionError("the socket was refused")))(IO.pure))
      } yield (chat, lines, socket)).use { (chat, lines, socket) =>
        def presence: IO[Presence] = chat.participant(Root, "alice/human").map(_.presence)
        for {
          first <- drain(socket)
          // One refusal more than the service makes good.
          _ <- store.failNext(StoreEntry.Transaction, conflict, FailurePoint.Refused, times = StoreFailures.Repeats + 1)
          _ <- socket.receive(ping(Some(MainRoom)))
          answered <- drain(socket)
          dropped <- (presence, lines.get).tupled
          _ = assertEquals((closes(first), pongs(answered), closes(answered), dropped), (Vector.empty, 1, Vector.empty, (Presence.Away, Vector.empty)))
          _ <- socket.receive(ping(Some(MainRoom)))
          recorded <- (drain(socket), presence, lines.get).tupled
          _ = assertEquals((pongs(recorded._1), closes(recorded._1), recorded._2, recorded._3), (1, Vector.empty, Presence.Online, Vector.empty))
          // An unknown outcome of the report's end: an outage.
          _ <- store.failNext(StoreEntry.Transaction, unknown, FailurePoint.Refused)
          _ <- socket.receive(ping(None))
          ended <- (drain(socket), lines.get).tupled
          _ = assertEquals((closes(ended._1), ended._2), (Vector(LiveHub.TryLater), Vector("blabber live failure step=receive error=outcome-unknown")))
        } yield ()
      }
    })
  }
}

final class MemoryStoreFailureHttpSuite extends StoreFailureHttpContract(MemoryFailingRoutes)
final class PostgresStoreFailureHttpSuite extends StoreFailureHttpContract(PostgresFailingRoutes)
final class BatchingStoreFailureHttpSuite extends StoreFailureHttpContract(BatchingFailingRoutes)
final class ClickHouseStoreFailureHttpSuite extends StoreFailureHttpContract(ClickHouseFailingRoutes)
