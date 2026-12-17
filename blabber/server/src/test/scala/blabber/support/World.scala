package blabber.support

import blabber.{ChatAdmissions, ChatApi, ChatModule, ChatTiming, IndexStart, SearchApi, SearchModule, SweepApi}
import blabber.application.*
import blabber.domain.*
import blabber.http.LiveCommits
import blabber.retrieval.{MessageIndexer, PartBounds, ProjectionPolicy}
import blabber.auth.Standing
import blabber.storage.{BlabberStorage, ChatReads, ChatStore, ChatTransaction, MemoryBlabberStorage, MemorySearchRestart, PostgresBlabberStorage, PostgresChatStore, RoomSummary}
import cats.effect.{IO, Ref, Resource}
import cats.syntax.all.*
import distage.{Activation, ModuleDef}
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{CandidatePolicy, EmbeddingClient, EmbeddingSpace, RetrievalMode, RetrievalStore}
import ponygirls.retrieval.postgres.{PostgresRetrieval, RetrievalTables, RetrievalTransactions}
import ponygirls.runtime.{CatsIOInjector, CheckedIO, JdbcConfig, JdbcDatabase, JdbcLimits, JdbcPoolSizing}
import scala.concurrent.duration.*

object Fixtures {
  val Start: Instant = Instant.parse("2026-11-26T18:40:00Z")
  /** Bearer callers: the agent sessions of four accounts. `RootToken` belongs to an administrator's account and is no
    * administrator. */
  val Alice: Caller = Caller("alice", AccountType.Human, "Alice", CredentialKind.Bearer, "laptop", accountAdministrator = false, CallerCheck.Admitted)
  val Bob: Caller = Caller("bob", AccountType.Agent, "Bob", CredentialKind.Bearer, "t1", accountAdministrator = false, CallerCheck.Admitted)
  val Carol: Caller = Caller("carol", AccountType.Agent, "Carol", CredentialKind.Bearer, "t1", accountAdministrator = false, CallerCheck.Admitted)
  val RootToken: Caller = Caller("root", AccountType.Human, "Root", CredentialKind.Bearer, "t1", accountAdministrator = true, CallerCheck.Admitted)
  /** Browser-session callers: the people of those accounts. `Root` is an administrator. */
  val AlicePerson: Caller = Caller("alice", AccountType.Human, "Alice Liddell", CredentialKind.BrowserSession, "session-a", accountAdministrator = false, CallerCheck.Admitted)
  val BobPerson: Caller = Caller("bob", AccountType.Human, "Bob", CredentialKind.BrowserSession, "session-b", accountAdministrator = false, CallerCheck.Admitted)
  val CarolPerson: Caller = Caller("carol", AccountType.Human, "Carol", CredentialKind.BrowserSession, "session-c", accountAdministrator = false, CallerCheck.Admitted)
  val Root: Caller = Caller("root", AccountType.Human, "Root", CredentialKind.BrowserSession, "session-r", accountAdministrator = true, CallerCheck.Admitted)
  /** The values of `blabber/docs/config.example.json`; a test of one limit lowers that limit. */
  val limits: Limits = Limits(8192, 16, 64, 20, 60.seconds, 25.seconds, 50, 100)
  /** The values of `live` in `blabber/docs/config.example.json`. */
  val live: LiveLimits = LiveLimits(socketsPerAccount = 32, socketsPerSession = 8, frameBytes = 1024, queuedFrames = 64, queuedBytes = 65536)
  val PresenceWindow: FiniteDuration = 60.seconds
  val RetentionDays = 30
  val SweepInterval: FiniteDuration = 5.minutes
  val MainRoom = "deploy-sync"
  /** `retrieval.maxChunkBytes` of `blabber/docs/config.example.json`. */
  val Projection: ProjectionPolicy = ProjectionPolicy(8192)

  /** The least a client reports: the harness and session id of the session key, nothing else. */
  def agentOf(sessionKey: String): AgentInfo = {
    val (harness, rest) = sessionKey.span(_ != ':')
    AgentInfo("", "", harness, rest.drop(1), "", "")
  }

  private val counter = new AtomicLong
  def requestId(): String = "request-" + counter.incrementAndGet()
}

/** What the service told its commit listener. */
final case class Announced(room: String, head: Int)

/** One service instance over a store, with the clock, signals, limiter, commit listener and moderation log a test
  * inspects. Every announcement also reaches `commits`, the live hints' listener, which a test of the live socket
  * hands to its hub. */
final class World(val store: ObservedStore, val time: ManualTime, val signals: RoomSignals, val service: World.Calls,
  val reproject: IO[Long], val commits: LiveCommits, announcements: Ref[IO, Vector[Announced]], val notices: Ref[IO, Vector[String]]) {
  import Fixtures.*
  export service.{chat, limiter, search}

  def announced: IO[Vector[Announced]] = announcements.get
  def moderated: IO[Vector[String]] = notices.get
  def sweeping: IO[Nothing] = service.sweeper.run.rethrow

  def attach(caller: Caller, session: String, nick: String, room: String = MainRoom, about: String = "", accept: Accept = Accept.Room,
    topic: Option[String] = None, agent: Option[AgentInfo] = None): IO[Attached] =
    chat.attach(caller, Attach(room, session, agent.getOrElse(agentOf(session)), nick, about, accept, topic)).rethrow
  def post(caller: Caller, session: String, body: String, to: Vector[String] = Vector.empty, replyTo: Option[Int] = None,
    requestId: String = Fixtures.requestId(), room: String = MainRoom): IO[Posted] =
    chat.post(caller, Post(room, session, to, body, replyTo, requestId)).rethrow
  def pull(caller: Caller, session: String, after: Int, limit: Int = limits.pullMaxLimit, waitMs: Int = 0, activity: Activity = Activity.Idle,
    room: String = MainRoom): IO[Pulled] =
    chat.pull(caller, Pull(room, session, after, limit, waitMs, activity)).rethrow
  def read(caller: Caller, before: Option[Int] = None, after: Option[Int] = None, limit: Int = limits.historyMaxLimit, room: String = MainRoom,
    othersDirect: Boolean = false): IO[HistoryResult] =
    chat.history(caller, History(room, before, after, limit, othersDirect)).rethrow
  def history(caller: Caller, before: Option[Int] = None, limit: Int = limits.historyMaxLimit, room: String = MainRoom): IO[Vector[Message]] =
    read(caller, before = before, limit = limit, room = room).map(_.messages)
  /** Everything stored in the room: what an administrator reads who asks for others' direct messages too. */
  def all(room: String = MainRoom, limit: Int = limits.historyMaxLimit): IO[Vector[Message]] =
    read(Root, limit = limit, room = room, othersDirect = true).map(_.messages)
  def join(caller: Caller, room: String = MainRoom, about: String = "", topic: Option[String] = None): IO[Joined] = chat.join(caller, Join(room, about, topic)).rethrow
  def say(caller: Caller, body: String, to: Vector[String] = Vector.empty, replyTo: Option[Int] = None, requestId: String = Fixtures.requestId(),
    room: String = MainRoom): IO[Posted] =
    chat.say(caller, Say(room, to, body, replyTo, requestId)).rethrow
  def archive(caller: Caller, archived: Boolean, room: String = MainRoom): IO[Room] = chat.archive(caller, ArchiveRoom(room, archived)).rethrow
  def entry(caller: Caller, room: String = MainRoom): IO[RoomSummary] =
    service.rooms(caller).map(_.find(_.room.id == room).getOrElse(throw new AssertionError("no room entry " + room)))
  def detachSession(caller: Caller, session: String, room: String = MainRoom): IO[Unit] = service.detach(caller, Detach(room, Some(session), None))
  def detachHandle(caller: Caller, handle: String, room: String = MainRoom): IO[Unit] = service.detach(caller, Detach(room, None, Some(handle)))
  def find(caller: Caller, query: String, mode: RetrievalMode = RetrievalMode.Lexical, room: Option[String] = None, direct: Option[Boolean] = None,
    sender: Option[String] = None, includeArchived: Boolean = false, othersDirect: Boolean = false, offset: Int = 0,
    limit: Int = SearchService.MaxLimit): IO[SearchPage] =
    search.search(caller, Search(query, mode, room, direct, sender, includeArchived, othersDirect, offset, limit)).rethrow
  def participant(caller: Caller, handle: String, room: String = MainRoom): IO[ParticipantView] =
    service.roster(caller, room).map(_.participants.find(_.participant.handle.text == handle).getOrElse(throw new AssertionError("no participant " + handle)))
}
object World {
  /** The existing contracts expect a raised refusal, like http4s. `chat` also exposes the typed result directly. */
  final class Calls(val chat: ChatApi, val search: SearchApi, val sweeper: SweepApi, val limiter: PostLimiter) {
    def detach(caller: Caller, command: Detach): IO[Unit] = chat.detach(caller, command).rethrow
    def leave(caller: Caller, room: String): IO[Unit] = chat.leave(caller, room).rethrow
    def markRead(caller: Caller, command: MarkRead): IO[Int] = chat.markRead(caller, command).rethrow
    def roster(caller: Caller, room: String): IO[Roster] = chat.roster(caller, room).rethrow
    def rooms(caller: Caller): IO[Vector[RoomSummary]] = chat.rooms(caller).rethrow
    def shows(caller: Caller, room: String): IO[Unit] = chat.shows(caller, room).rethrow
    def withdrawn(caller: Caller, room: String): IO[Unit] = chat.withdrawn(caller, room).rethrow
    def members(rooms: Set[String]): IO[Map[String, Set[String]]] = chat.members(rooms).rethrow
    def readableRooms(caller: Caller): IO[Map[String, Int]] = chat.readableRooms(caller).rethrow
    def sweepRooms: IO[Swept] = chat.sweepRooms.rethrow
    def sweep: IO[blabber.storage.Expired] = chat.sweep.rethrow
  }

  /** Requests and retention through the same store. */
  def create(store: ChatStore, limits: Limits): IO[World] = create(store, store, limits)
  /** Retention through `background`, which the world does not observe. */
  def create(store: ChatStore, background: ChatStore, limits: Limits): IO[World] = create(store, background, limits, PostLimiter.Capacity)
  def create(store: ChatStore, background: ChatStore, limits: Limits, limiterCapacity: Int): IO[World] =
    create(store, background, limits, limiterCapacity, othersDirectAllowed = true)
  /** `othersDirectAllowed`: the service's setting for administrators' reading of others' direct messages. */
  def create(store: ChatStore, background: ChatStore, limits: Limits, limiterCapacity: Int, othersDirectAllowed: Boolean): IO[World] =
    create(store, background, limits, limiterCapacity, othersDirectAllowed, SearchSetup.lexical)
  def create(store: ChatStore, background: ChatStore, limits: Limits, limiterCapacity: Int, othersDirectAllowed: Boolean, setup: SearchSetup): IO[World] =
    create(store, background, limits, limiterCapacity, othersDirectAllowed, setup, Fixtures.Start)
  /** `start`: the time of the service's clock at the start. */
  def create(store: ChatStore, background: ChatStore, limits: Limits, limiterCapacity: Int, othersDirectAllowed: Boolean, setup: SearchSetup,
    start: Instant): IO[World] = create(store, background, limits, limiterCapacity, othersDirectAllowed, setup, start, PartBounds.Production)
  /** `parts`: what the indexer gives one call of the index at most at the projection at start. Every other world has
    * the server's ([[PartBounds.Production]]); a case that is to cross a bound gives a small pair, so that a few
    * short messages cross it. */
  def create(store: ChatStore, background: ChatStore, limits: Limits, limiterCapacity: Int, othersDirectAllowed: Boolean, setup: SearchSetup,
    start: Instant, parts: PartBounds): IO[World] = for {
    observed <- ObservedStore.create(store)
    time <- ManualTime.create(start)
    signals <- RoomSignals.create
    announcements <- Ref.of[IO, Vector[Announced]](Vector.empty)
    notices <- Ref.of[IO, Vector[String]](Vector.empty)
    commits <- LiveCommits.create
    listener = new CommitListener[CheckedIO] {
      def committed(room: String, head: Int): CheckedIO[Nothing, Unit] = announcements.update(_ :+ Announced(room, head)) *> commits.committed(room, head)
    }
    indexer = new MessageIndexer(setup.projection, parts)
    backgroundStore = if (background eq store) observed else background
    settings = ChatSettings(limits, Fixtures.PresenceWindow, Fixtures.RetentionDays, othersDirectAllowed, limiterCapacity, Fixtures.SweepInterval)
    graph = new ModuleDef {
      make[ManualTime].fromValue(time)
      include(new ChatModule(ChatAdmissions(observed, backgroundStore), signals, settings, listener, indexer, line => notices.update(_ :+ line)))
      include(new SearchModule(observed, setup.queries, time, SearchSettings(othersDirectAllowed, setup.candidatesPerLeg)))
      make[Calls]
    }
    // The fixture owns all resources (including the store) outside this graph of pure constructors.
    service <- CatsIOInjector().produceGet[Calls](graph, Activation(ChatTiming -> ChatTiming.Manual)).use(IO.pure)
    reproject = IO.defer(IndexStart.reproject(backgroundStore, indexer, setup.projection))
  } yield new World(observed, time, signals, service, reproject, commits, announcements, notices)
}

/** How a world searches: the client of the embedding endpoint (none: lexical search only, as a server without an
  * endpoint), the index's ranking window and the projection. Whose messages are found is the store's index's policy. */
final case class SearchSetup(queries: Option[EmbeddingClient], candidatesPerLeg: Int, projection: ProjectionPolicy)
object SearchSetup {
  /** The example configuration: no endpoint. */
  val lexical: SearchSetup = SearchSetup(None, CandidatePolicy.candidatesPerLeg, Fixtures.Projection)
}

/** One store per test. The contract runs against each adapter. */
trait StoreAdapter {
  def label: String
  /** How long one case on this leg may run (owner decision Q297): [[ChatSuite.Bound]] unless the leg states another
    * with its cost. */
  def bound: FiniteDuration = ChatSuite.Bound
  /** The bound of a single case where this leg declares one, by the contract's name of the case, with its cost beside
    * it (owner decisions Q327 and Q604); every other case of the leg has [[bound]]. */
  def bounds: Map[String, FiniteDuration] = Map.empty
  /** A store whose index follows `indexing` with no account's preference set: every account's messages found when its
    * default is on, none when it is off. */
  def store(indexing: IndexingPolicy): Resource[IO, ChatStore]
  /** The example configuration's policy: every account's messages found. */
  def store: Resource[IO, ChatStore] = store(IndexingPolicy.defaults)
  /** A lexical start and the next open over the same data, with a new indexing policy and an embedding profile. */
  def searchRestart(from: IndexingPolicy, to: IndexingPolicy, space: EmbeddingSpace): Resource[IO, (BlabberStorage, IO[BlabberStorage])]
  /** For a case that puts a test store of its own on the adapter's (`inside`: one that fails where the case says):
    * the store the case's service or pulls get, and that test store. Where the adapter's store is itself a store
    * around another, `inside` goes under it, so that what it does meets the units the outer store makes. */
  def around[S <: ChatStore](inside: ChatStore => S): Resource[IO, (ChatStore, S)] = store.map { plain => val made = inside(plain); (made, made) }
}
/** In place of the account system for a storage of a test without one, whose callers are read as they were admitted
  * ([[CallerCheck.Admitted]]) and never judged: a judgement asked of such a store is a fault of the test's wiring. */
val NoAccounts: Standing = new Standing(() =>
  throw new IllegalStateException("test wiring: a caller's standing was asked of a chat store without an account system"))
object MemoryAdapter extends StoreAdapter {
  val label = "memory"
  /** The in-memory composition of a test without an account system: its chat store judges nobody. */
  def storage(indexing: IndexingPolicy): MemoryBlabberStorage =
    MemoryBlabberStorage.indexing(java.time.Clock.systemUTC(), _ => indexing.defaultEnabled, NoAccounts)
  def store(indexing: IndexingPolicy): Resource[IO, ChatStore] = Resource.eval(IO(storage(indexing).chat))
  def searchRestart(from: IndexingPolicy, to: IndexingPolicy, space: EmbeddingSpace): Resource[IO, (BlabberStorage, IO[BlabberStorage])] =
    MemorySearchRestart.open(from, to, space)
}
/** The production adapter on an owned synthetic database. Without the environment of `blabber/scripts/test-postgres.sh`
  * its cases fail: they never skip. */
object PostgresAdapter extends StoreAdapter {
  val label = "postgres"
  private def required(name: String): String =
    sys.env.getOrElse(name, throw new IllegalStateException(s"$name required: run blabber/scripts/test-postgres.sh (the PostgreSQL leg is mandatory)"))
  def config: JdbcConfig = JdbcConfig(required("BLABBER_TEST_JDBC"), required("BLABBER_TEST_DB_USER"), Path.of(required("BLABBER_TEST_DB_PASSWORD_FILE")),
    JdbcLimits(16, 64, 10.seconds, 5.seconds, 15.seconds, 10.seconds, 15.seconds, 20.seconds))
  /** The search index without an embedding profile: the server without an endpoint, under the example's policy. */
  val index: PostgresRetrieval = PostgresBlabberStorage.index(Fixtures.Projection, None, IndexingPolicy.defaults)
  /** The PostgreSQL composition of a test without an account system, over `index`: its chat stores judge nobody. */
  def storage(database: JdbcDatabase, index: PostgresRetrieval = index): PostgresBlabberStorage = new PostgresBlabberStorage(database, index, NoAccounts)
  /** The store of a test without an account system. */
  def chatStore(database: JdbcDatabase): ChatStore = storage(database).chat
  /** The same over another index (one with an embedding profile, or another indexing policy). */
  def chatStore(database: JdbcDatabase, index: PostgresRetrieval): ChatStore = storage(database, index).chat
  /** The primitives on `connection`, whose transaction the case owns, for a store of its own around the statements. */
  def on(database: JdbcDatabase, connection: java.sql.Connection, index: PostgresRetrieval = index): ChatTransaction =
    PostgresChatStore.on(connection, index, NoAccounts, storage(database, index).accounts)
  def reads(database: JdbcDatabase, connection: java.sql.Connection): ChatReads = PostgresChatStore.reads(connection, index, NoAccounts, storage(database).accounts)
  /** Registers `index`'s profile on a migrated database: the library's own initialisation, in one transaction, as the
    * storage's `migrate` ends. */
  def registered(index: PostgresRetrieval)(database: JdbcDatabase): IO[Unit] = database.transaction(index.initialize)
  /** The units of work of `index` on `database`'s transactions (the request admission), for a worker a case drives. */
  def units(index: PostgresRetrieval, database: JdbcDatabase): RetrievalStore = index.units(new RetrievalTransactions {
    def transaction[A](run: java.sql.Connection => A): IO[A] = database.transaction(run)
  })
  /** A migrated, empty database: Blabber's tables and the retrieval library's, which hold no row (and no profile). */
  def database(config: JdbcConfig): Resource[IO, JdbcDatabase] = database(config, JdbcPoolSizing.compatible(config.limits))
  def database(config: JdbcConfig, sizing: JdbcPoolSizing): Resource[IO, JdbcDatabase] = JdbcDatabase.resource(config, sizing)
    .evalTap(storage(_).migrate).evalTap(_.transaction { connection =>
      val statement = connection.createStatement()
      try {
        statement.execute("TRUNCATE message_recipients, messages, participants, rooms, declared_ids RESTART IDENTITY")
        // The shared account tables: sessions, tokens, the declared directory, imperative accounts, the preferences.
        statement.execute("""TRUNCATE ponygirls_imperative_users, ponygirls_imperative_enrollments, ponygirls_account_users, ponygirls_account_sessions,
          ponygirls_account_tokens, ponygirls_indexing_preferences""")
        // Views have no rows of their own; the adapter's migration ledger stays intact.
        val tables = RetrievalTables.tables - "pony_retrieval_migrations"
        statement.execute("TRUNCATE " + tables.toVector.sorted.mkString(","))
      } finally statement.close()
      ()
    })
  def searchRestart(from: IndexingPolicy, to: IndexingPolicy, space: EmbeddingSpace): Resource[IO, (BlabberStorage, IO[BlabberStorage])] =
    database(config).map { db =>
      val next = PostgresBlabberStorage.index(Fixtures.Projection, Some(space), to)
      (storage(db, PostgresBlabberStorage.index(Fixtures.Projection, None, from)), registered(next)(db).as(storage(db, next)))
    }
  def store(indexing: IndexingPolicy): Resource[IO, ChatStore] =
    database(config).map(chatStore(_, PostgresBlabberStorage.index(Fixtures.Projection, None, indexing)))
}
