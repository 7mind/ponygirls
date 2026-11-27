package blabber.support

import blabber.application.*
import blabber.domain.*
import blabber.storage.{ChatStore, MemoryChatStore, Migrations, PostgresChatStore}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.nio.file.Path
import java.time.{Duration, Instant}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.runtime.{JdbcConfig, JdbcDatabase, JdbcLimits, JdbcPoolSizing}
import scala.concurrent.duration.*

object Fixtures {
  val Start: Instant = Instant.parse("2026-11-26T18:40:00Z")
  val Alice: Principal = Principal("alice", ParticipantKind.Human, "Alice", admin = false, "laptop")
  val Bob: Principal = Principal("bob", ParticipantKind.Agent, "Bob", admin = false, "t1")
  val Carol: Principal = Principal("carol", ParticipantKind.Agent, "Carol", admin = false, "t1")
  val Root: Principal = Principal("root", ParticipantKind.Human, "Root", admin = true, "t1")
  /** The values of `blabber/docs/config.example.json`; a test of one limit lowers that limit. */
  val limits: Limits = Limits(8192, 16, 64, 20, 60.seconds, 25.seconds, 50, 100)
  val PresenceWindow: FiniteDuration = 60.seconds
  val RetentionDays = 30
  val MainRoom = "deploy-sync"

  /** The least a client reports: the harness and session id of the session key, nothing else. */
  def agentOf(sessionKey: String): AgentInfo = {
    val (harness, rest) = sessionKey.span(_ != ':')
    AgentInfo("", "", harness, rest.drop(1), "", "")
  }

  private val counter = new AtomicLong
  def requestId(): String = "request-" + counter.incrementAndGet()
}

/** One service instance over a store, with the clock, signals and limiter a test inspects. */
final class World(val store: ObservedStore, val time: ManualTime, val signals: RoomSignals, val limiter: PostLimiter, val service: ChatService) {
  import Fixtures.*

  def attach(caller: Principal, session: String, nick: String, room: String = MainRoom, about: String = "", accept: Accept = Accept.Room,
    topic: Option[String] = None, agent: Option[AgentInfo] = None): IO[Attached] =
    service.attach(caller, Attach(room, session, agent.getOrElse(agentOf(session)), nick, about, accept, topic))
  def post(caller: Principal, session: String, body: String, to: Vector[String] = Vector.empty, replyTo: Option[Int] = None,
    requestId: String = Fixtures.requestId(), room: String = MainRoom): IO[Posted] =
    service.post(caller, Post(room, session, to, body, replyTo, requestId))
  def pull(caller: Principal, session: String, after: Int, limit: Int = limits.pullMaxLimit, waitMs: Int = 0, activity: Activity = Activity.Idle,
    room: String = MainRoom): IO[Pulled] =
    service.pull(caller, Pull(room, session, after, limit, waitMs, activity))
  def history(caller: Principal, before: Option[Int] = None, limit: Int = limits.historyMaxLimit, room: String = MainRoom): IO[Vector[Message]] =
    service.history(caller, History(room, before, limit))
  def detachSession(caller: Principal, session: String, room: String = MainRoom): IO[Unit] = service.detach(caller, Detach(room, Some(session), None))
  def detachHandle(caller: Principal, handle: String, room: String = MainRoom): IO[Unit] = service.detach(caller, Detach(room, None, Some(handle)))
  def participant(caller: Principal, handle: String, room: String = MainRoom): IO[ParticipantView] =
    service.roster(caller, room).map(_.participants.find(_.participant.handle.text == handle).getOrElse(throw new AssertionError("no participant " + handle)))
}
object World {
  /** Requests and retention through the same store. */
  def create(store: ChatStore, limits: Limits): IO[World] = create(store, store, limits)
  /** Retention through `background`, which the world does not observe. */
  def create(store: ChatStore, background: ChatStore, limits: Limits): IO[World] = create(store, background, limits, PostLimiter.Capacity)
  def create(store: ChatStore, background: ChatStore, limits: Limits, limiterCapacity: Int): IO[World] = for {
    observed <- ObservedStore.create(store)
    time <- ManualTime.create(Fixtures.Start)
    signals <- RoomSignals.create
    limiter = new PostLimiter(limits.postsPerMinute, Duration.ofMillis(limits.duplicateWindow.toMillis), limiterCapacity)
    service = new ChatService(observed, if (background eq store) observed else background, signals, limiter, time, limits, Fixtures.PresenceWindow, Fixtures.RetentionDays)
  } yield new World(observed, time, signals, limiter, service)
}

/** One store per test. The contract runs against each adapter. */
trait StoreAdapter {
  def label: String
  def store: Resource[IO, ChatStore]
}
object MemoryAdapter extends StoreAdapter {
  val label = "memory"
  def store: Resource[IO, ChatStore] = Resource.eval(IO(new MemoryChatStore))
}
/** The production adapter on an owned synthetic database. Without the environment of `blabber/scripts/test-postgres.sh`
  * its cases fail: they never skip. */
object PostgresAdapter extends StoreAdapter {
  val label = "postgres"
  private def required(name: String): String =
    sys.env.getOrElse(name, throw new IllegalStateException(s"$name required: run blabber/scripts/test-postgres.sh (the PostgreSQL leg is mandatory)"))
  def config: JdbcConfig = JdbcConfig(required("BLABBER_TEST_JDBC"), required("BLABBER_TEST_DB_USER"), Path.of(required("BLABBER_TEST_DB_PASSWORD_FILE")),
    JdbcLimits(16, 64, 10.seconds, 5.seconds, 15.seconds, 10.seconds, 15.seconds, 20.seconds))
  /** A migrated, empty database. */
  def database(config: JdbcConfig): Resource[IO, JdbcDatabase] = database(config, JdbcPoolSizing.compatible(config.limits))
  def database(config: JdbcConfig, sizing: JdbcPoolSizing): Resource[IO, JdbcDatabase] = JdbcDatabase.resource(config, sizing).evalTap(Migrations.initialize).evalTap(_.transaction { connection =>
    val statement = connection.createStatement()
    try statement.execute("TRUNCATE message_recipients, messages, participants, rooms RESTART IDENTITY") finally statement.close()
    ()
  })
  def store: Resource[IO, ChatStore] = database(config).map(new PostgresChatStore(_))
}
