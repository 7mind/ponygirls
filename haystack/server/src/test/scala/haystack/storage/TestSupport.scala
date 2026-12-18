package haystack.storage

import haystack.storage.memory.{MemoryItemRepository, MemoryState, MemoryStorage}
import cats.effect.{IO, Outcome, Resource}
import cats.effect.unsafe.IORuntime
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import haystack.domain.*
import haystack.retrieval.ProjectionPolicy
import haystack.storage.clickhouse.{ClickHouseItemRepository, ClickHouseStorage, HaystackKinds}
import haystack.storage.postgres.{Migrations, PostgresItemRepository, PostgresStorage, Sql}
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong}
import ponygirls.auth.{AccountCredential, AccountIssued, AccountLogin, AccountReads, AccountStorage, AccountStore, AccountUser, Derived, DerivationsOutsideUnits, IndexingPolicy, UnitsOpen}
import ponygirls.auth.clickhouse.AccountKinds
import ponygirls.clickhouse.{ClickHouseEngine, Engines, FaultProxy, OwnedServer, SnapshotQuery, SnapshotTable, TestDatabase, UnitLimits, Wire, WireAnswer, WireLost, WireRequest}
import ponygirls.retrieval.{AdoptedManifest, CandidatePolicy, EmbeddingManifest, ManifestLedger, ManifestSource, MemoryManifestLedger, MemoryRetrieval, MemoryRetrievalInspection, RetrievalProfile, RetrievalReads, RetrievalStore, RetrievalUnit, WorkClaim}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval}
import ponygirls.retrieval.postgres.{PostgresManifestLedger, PostgresRetrieval, RetrievalTransactions}
import ponygirls.runtime.{CredentialFile, JdbcConfig, JdbcDatabase, JdbcLimits}
import java.sql.{Connection, Driver, DriverManager}
import java.util.{Properties, UUID}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Synthetic fixtures only. The PG leg deliberately fails, not silently skips,
  * without explicit test database credentials. Use test-postgres-scala.sh.
  */
object TestSupport {
  private[haystack] val ContractTimeout = 60.seconds
  private[haystack] def runSync[A](program: IO[A])(using runtime: IORuntime): A = program.unsafeRunSync()

  val Alice = Principal("alice", "human", "t1")
  val Bot = Principal("bot", "agent", "t2")
  val Now = Instant.parse("2026-10-07T18:00:00Z")
  val Later = Now.plusSeconds(3600)
  val Activity = "agent-activity"
  private val counter = new AtomicLong
  def requestId(): String = f"0193e8d5-6f5c-7a1b-8c2d-${counter.incrementAndGet()}%012x"
  def doc(title: String = "t", fields: String = "{}", extra: String = ""): String =
    s"""{"title":"$title","description":"d","fields":$fields,"type":"fact","status":"actual","importance":"low","human-attention":"cleared","links":[]$extra}"""
  def op(key: String = "p:a", revision: Long = 0L, document: String = doc(), id: String = requestId()): AcceptedOperation =
    OperationEnvelope.accept(key, document, revision, id)

  def databaseConfig: JdbcConfig = {
    def required(name: String): String = sys.env.getOrElse(name, throw new IllegalStateException(s"$name required: run haystack/scripts/test-postgres-scala.sh (production leg is mandatory)"))
    JdbcConfig(required("HAYSTACK_TEST_JDBC"), required("HAYSTACK_TEST_DB_USER"), Path.of(required("HAYSTACK_TEST_DB_PASSWORD_FILE")),
      JdbcLimits(16, 64, 10.seconds, 5.seconds, 15.seconds, 10.seconds, 15.seconds, 20.seconds))
  }
  def database: Resource[IO, JdbcDatabase] = JdbcDatabase.resource(databaseConfig)
  def wipe(db: JdbcDatabase): IO[Unit] = db.transaction { c =>
    Sql.update(c, "TRUNCATE items,item_revisions,item_links,item_search,item_tag_values,write_requests")
    if (Sql.rows(c, "SELECT to_regclass('item_index_jobs') IS NOT NULL")(_.getBoolean(1)).head)
      Sql.update(c, "TRUNCATE item_index_jobs")
    ()
  }
  def initializedDatabase: Resource[IO, JdbcDatabase] = database.evalTap(Migrations.initialize(_, Activity)).evalTap(wipe)

  /** Only fixture CREATE/DROP DATABASE uses an autocommit admin connection:
    * PostgreSQL forbids those statements in transactions. Every tested service,
    * repository and migration operation uses actual JdbcDatabase.resource.
    */
  def emptyDatabase: Resource[IO, JdbcDatabase] = emptyDatabaseWithConfig.map(_._2)
  /** As `emptyDatabase`, with the configuration that reaches the database: for a case that opens it once more, under
    * limits of its own, or beside the pool. */
  def emptyDatabaseWithConfig: Resource[IO, (JdbcConfig, JdbcDatabase)] = {
    val name = "haystack_scala_test_" + UUID.randomUUID().toString.replace("-", "")
    def admin(sql: String): IO[Unit] = IO.blocking {
      val config = databaseConfig
      val props = new Properties
      props.setProperty("user", config.user)
      props.setProperty("password", CredentialFile.read(config.passwordFile))
      props.setProperty("connectTimeout", "5")
      props.setProperty("socketTimeout", "15")
      val c = DriverManager.getConnection(config.jdbcUrl, props)
      try {
        val s = c.createStatement()
        try s.execute(sql) finally s.close()
      } finally c.close()
      ()
    }
    Resource.make(admin("CREATE DATABASE " + name))(_ => admin("DROP DATABASE " + name + " WITH (FORCE)")).flatMap { _ =>
      val base = databaseConfig
      val config = base.copy(jdbcUrl = base.jdbcUrl.take(base.jdbcUrl.lastIndexOf('/') + 1) + name)
      JdbcDatabase.resource(config).map(config -> _)
    }
  }
}

trait RepositoryAdapter {
  def label: String
  def resource: Resource[IO, ItemRepository]
}
object MemoryAdapter extends RepositoryAdapter {
  val label = "memory"
  def resource: Resource[IO, ItemRepository] = Resource.eval(IO(new MemoryItemRepository))
}
object PostgresAdapter extends RepositoryAdapter {
  val label = "postgres"
  def resource: Resource[IO, ItemRepository] = TestSupport.initializedDatabase.map(new PostgresItemRepository(_))
}

/** The items alone on ClickHouse: an engine over a database of its own on the server the runner owns (see
  * [[ClickHouseStorageAdapter]]), without a projection and without accounts. */
object ClickHouseAdapter extends RepositoryAdapter {
  val label = "clickhouse"
  def resource: Resource[IO, ItemRepository] = ClickHouseStorageAdapter.engine.map(new ClickHouseItemRepository(_, None, None, ClickHouseItemRepository.PageBytes))
}

/** One empty store of a backend for one case: what one database is to the PostgreSQL storage. It gives what the suites
  * ask of a backend beyond the storage port. */
trait StoreUnderTest {
  /** A storage over this store, as a server with this configuration opens it, before its start-up (`migrate`, then
    * `initializeProjection`). Storages of one store see the same items, accounts and index rows. */
  def open(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): HaystackStorage
  /** The store as a server wrote it before its index was bound to the accounts' preferences: the items without a
    * projection, and the index of the same sources without account control, started. What such a server left is what
    * a storage of this store finds at its start-up. */
  def unbound(profile: Option[RetrievalProfile]): IO[(ItemRepository, RetrievalStore)]
  /** How many writes the store has recorded, whatever their outcomes. */
  def recordedWrites: IO[Long]
  /** From now on the store cannot read a browser session: a unit of work that looks one up fails, every other one
    * goes on. */
  def loseSessions: IO[Unit]
  /** A storage over this store as a migration reads it; a backend that gives no export has none. */
  def source(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): HaystackStorage & StoreExport =
    throw new UnsupportedOperationException("this store gives no export")
  /** A storage over this store as a migration fills it; a backend that takes no import has none. */
  def target(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): HaystackStorage & StoreImport & StoreExport =
    throw new UnsupportedOperationException("this store takes no import")
  /** How many writes of imperative user rows the store has made so far, one for each row inserted, updated or deleted,
    * as each leg of the account plane's contract counts them (`AccountPlaneContract.withStorage`); asked after
    * `migrate`, while no unit of work is in progress. */
  def imperativeUserWrites: IO[Long]
  /** A storage over this store as a serving start opens it, which also answers for the manifests the store's index
    * was built with; a backend that keeps no such ledger has none. */
  def serving(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): HaystackStorage & IndexManifests =
    throw new UnsupportedOperationException("this store keeps no ledger of manifests")
  /** Every adoption the store holds for Haystack's index, the last one first: read by the shared ledger itself, below
    * the storage's ports, after the start that brought the index's tables up to date. */
  def adoptions: IO[List[AdoptedManifest]] = throw new UnsupportedOperationException("this store keeps no ledger of manifests")
  /** An adoption made by the shared ledger itself, in a unit of work of its own, below the storage's ports: what the
    * start of another process leaves. */
  def adopt(manifest: EmbeddingManifest, source: ManifestSource, at: Instant): IO[Unit] = throw new UnsupportedOperationException("this store keeps no ledger of manifests")
  /** Every indexing job the store holds for Haystack's index as the store itself names it, read below the ports: a
    * text for each row, in a fixed order. Equal texts before and after mean that no job was written, superseded,
    * replaced by an equal one or added. */
  def jobs: IO[Vector[String]] = throw new UnsupportedOperationException("this store's jobs are not read below its ports")
}
/** A backend of the suites that run on both stores: an abstract suite takes one, and a `Memory...` and a `Postgres...`
  * class give it [[MemoryStorageAdapter]] and [[PostgresStorageAdapter]]. */
trait StorageAdapter {
  def label: String
  /** An empty store of its own at each use. */
  def store: Resource[IO, StoreUnderTest]
  /** As `store`, with a count of what the store did so far: its last three numbers are the transactions begun,
    * committed and rolled back, the ones before them count the calls the backend can count below the ports. Equal
    * counts before and after mean that nothing reached the store. */
  def counted: Resource[IO, (StoreUnderTest, IO[Vector[Int]])]
}
/** The in-memory storage over a state of its own for each store. */
object MemoryStorageAdapter extends StorageAdapter {
  val label = "memory"
  private final class Store(wrap: HaystackStorage => HaystackStorage) extends StoreUnderTest {
    private val state = new MemoryState
    private var retirement = Option.empty[Retirement]
    private def active: IO[Unit] = IO(state.synchronized(retirement.foreach(held => throw Fault("config", s"the store was migrated to ${held.successor} and retired"))))
    private val sessionsLost = new AtomicBoolean(false)
    /** The account store once its browser sessions are lost: an operation of the store that reads one fails, in a
      * unit of work that only reads as in a transaction. What the imperative core reads of them is not cut: no case of
      * a lost store reaches it. */
    private class SessionlessReads(inner: AccountReads) extends AccountReads {
      export inner.{directory, activeImperativeUsers, bearer, tokens, administrator}
      protected def lost: Nothing = throw new IllegalStateException("memory store: the browser sessions are lost")
      def browser(users: Vector[AccountUser], secret: String): Option[AccountCredential] = lost
    }
    private final class Sessionless(inner: AccountStore) extends SessionlessReads(inner) with AccountStore {
      export inner.{installDeclared, imperative, indexing}
      def loginReplacing(users: Vector[AccountUser], login: String, password: String, derived: Derived, previous: Option[String]): AccountLogin = lost
      def logout(users: Vector[AccountUser], secret: String): Unit = lost
      def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = lost
      def revoke(users: Vector[AccountUser], session: AccountCredential, id: String): Unit = lost
    }
    def open(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): HaystackStorage = {
      val storage = new MemoryStorage(state, policy, profile, indexing)
      wrap(new HaystackStorage {
        export storage.{items, index, background}
        def migrate(activityProjectId: String): IO[Unit] = active *> storage.migrate(activityProjectId)
        def initializeProjection: IO[Unit] = active *> storage.initializeProjection
        val accounts: AccountStorage = new AccountStorage {
          def transaction[A](work: AccountStore => A): IO[A] = storage.accounts.transaction(store => work(if (sessionsLost.get) new Sessionless(store) else store))
          def read[A](work: AccountReads => A): IO[A] = storage.accounts.read(store => work(if (sessionsLost.get) new SessionlessReads(store) else store))
          def afterCommit(failure: Throwable): Boolean = storage.accounts.afterCommit(failure)
        }
      })
    }
    def unbound(profile: Option[RetrievalProfile]): IO[(ItemRepository, RetrievalStore)] = IO(new MemoryItemRepository(state.items, None, None) ->
      RetrievalStore.memory(new MemoryRetrieval(HaystackStorage.IndexNamespace, profile, CandidatePolicy.candidatesPerLeg, None, state.index, () => Instant.now())))
    def recordedWrites: IO[Long] = IO(state.items.recorded.toLong)
    def loseSessions: IO[Unit] = IO(sessionsLost.set(true))
    /** The memory source is a test of the retirement protocol, not a transfer source of the executable. */
    override def source(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): HaystackStorage & StoreExport & StoreRetirement = {
      val storage = new MemoryStorage(state, policy, profile, indexing)
      new HaystackStorage with StoreExport with StoreRetirement {
        export storage.{accounts, items, index, background}
        def migrate(activityProjectId: String): IO[Unit] = active *> storage.migrate(activityProjectId)
        def initializeProjection: IO[Unit] = active *> storage.initializeProjection
        def exporting[A](bounds: PieceBounds)(work: ExportView => IO[A]): IO[A] = storage.exporting(bounds) { view =>
          IO(state.synchronized(Store.this.retirement)).flatMap(held => work(new ExportView {
            export view.{origin, activityProject, revisions, writes, accounts}
            val retirement = held
          }))
        }
        def standing: IO[StoreStanding] = IO(state.synchronized {
          if (state.bound.isEmpty) throw TransferRefused(TransferRefusal.SourceNotCurrent)
          StoreStanding(state.origin, retirement)
        })
        def retire(held: Retirement): IO[Unit] = IO(state.synchronized {
          require(held.valid, "invalid retirement")
          if (state.bound.isEmpty) throw TransferRefused(TransferRefusal.SourceNotCurrent)
          if (retirement.exists(_ != held)) throw TransferRefused(TransferRefusal.SourceRetired)
          retirement = Some(held)
        })
        def restore(held: Retirement): IO[Unit] = IO(state.synchronized {
          if (retirement.exists(_ != held)) throw TransferRefused(TransferRefusal.SourceRetired)
          retirement = None
        })
      }
    }
    override def target(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): MemoryStorage = serving(policy, profile, indexing)
    override def serving(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): MemoryStorage = new MemoryStorage(state, policy, profile, indexing)
    private val ledger = new MemoryManifestLedger(HaystackStorage.IndexNamespace, state.manifests)
    override def adoptions: IO[List[AdoptedManifest]] = IO.blocking(ledger.unit(_.history(ManifestLedger.MaxHistory)))
    override def adopt(manifest: EmbeddingManifest, source: ManifestSource, at: Instant): IO[Unit] = IO.blocking(ledger.unit(_.adopt(manifest, source, at))).void
    override def jobs: IO[Vector[String]] = IO.blocking(MemoryRetrievalInspection.read(state.index, HaystackStorage.IndexNamespace).jobs.map(_.toString))
    /** Counted by the in-memory rows themselves, those of a unit that threw included. */
    def imperativeUserWrites: IO[Long] = IO(UnitsOpen.imperativeUserWrites(state.accounts))
  }
  def store: Resource[IO, StoreUnderTest] = Resource.eval(IO(new Store(identity)))
  /** Counted at the ports: every call of a member of a storage, and the units of work of the accounts, those that only
    * read among them, begun, committed (their work returned) and rolled back (it threw), as `AccountStorage` states
    * them: what a transaction of the database is to the PostgreSQL count. */
  def counted: Resource[IO, (StoreUnderTest, IO[Vector[Int]])] = Resource.eval(IO {
    val calls = new AtomicInteger; val begun = new AtomicInteger; val committed = new AtomicInteger; val rolledBack = new AtomicInteger
    val called = IO { calls.incrementAndGet(); () }
    def countedIndex(inner: RetrievalStore): RetrievalStore = new RetrievalStore {
      export inner.{namespace, controlsIndexing, failureCode}
      def unit[A](work: RetrievalUnit => A): IO[A] = called *> inner.unit(work)
      def read[A](work: RetrievalReads => A): IO[A] = called *> inner.read(work)
      // One call of a member of the storage, as every other: the store's own claim, whatever units it is made of.
      def claim(leaseSeconds: Int, now: Instant): IO[Option[WorkClaim]] = called *> inner.claim(leaseSeconds, now)
    }
    def storage(inner: HaystackStorage): HaystackStorage = new HaystackStorage {
      def migrate(activityProjectId: String): IO[Unit] = called *> inner.migrate(activityProjectId)
      val items: ItemRepository = new ItemRepository {
        def current(key: ItemKey): IO[Option[StoredItem]] = called *> inner.items.current(key)
        def revision(key: ItemKey, revision: Long): IO[Option[StoredItem]] = called *> inner.items.revision(key, revision)
        def history(key: ItemKey): IO[Vector[RevisionMeta]] = called *> inner.items.history(key)
        def allCurrent(): IO[Vector[StoredItem]] = called *> inner.items.allCurrent()
        override def search(input: haystack.query.SearchInput): IO[haystack.query.SearchResult] = called *> inner.items.search(input)
        override def complete(fragment: String): IO[Vector[String]] = called *> inner.items.complete(fragment)
        override def observedValues(field: String): IO[Vector[String]] = called *> inner.items.observedValues(field)
        def find(input: haystack.query.FindInput): IO[haystack.query.FindPage] = called *> inner.items.find(input)
        def commit(operation: AcceptedOperation, principal: Principal, now: Instant): IO[CommitSuccess] = called *> inner.items.commit(operation, principal, now)
      }
      val accounts: AccountStorage = new AccountStorage {
        private def counting[A](unit: IO[A]): IO[A] = called *> IO(begun.incrementAndGet()) *> unit.guaranteeCase {
          case Outcome.Succeeded(_) => IO { committed.incrementAndGet(); () }
          case _ => IO { rolledBack.incrementAndGet(); () }
        }
        def transaction[A](work: AccountStore => A): IO[A] = counting(inner.accounts.transaction(work))
        def read[A](work: AccountReads => A): IO[A] = counting(inner.accounts.read(work))
        def afterCommit(failure: Throwable): Boolean = inner.accounts.afterCommit(failure)
      }
      val index: RetrievalStore = countedIndex(inner.index)
      val background: RetrievalStore = countedIndex(inner.background)
      def initializeProjection: IO[Unit] = called *> inner.initializeProjection
    }
    (new Store(storage), IO(Vector(calls.get, begun.get, committed.get, rolledBack.get)))
  })
}
/** The PostgreSQL storage as `Main` opens it, over an empty database of its own for each store, on the owned cluster. */
object PostgresStorageAdapter extends StorageAdapter {
  val label = "postgres"
  final class Store(database: JdbcDatabase) extends StoreUnderTest {
    def open(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): HaystackStorage = PostgresStorage(database, policy, profile, indexing)
    def unbound(profile: Option[RetrievalProfile]): IO[(ItemRepository, RetrievalStore)] = {
      val index = new PostgresRetrieval(HaystackStorage.IndexNamespace, profile)
      database.transaction(index.initialize).as(new PostgresItemRepository(database) -> index.units(new RetrievalTransactions {
        def transaction[A](run: Connection => A): IO[A] = database.transaction(run)
      }))
    }
    def recordedWrites: IO[Long] = database.transaction(c => Sql.rows(c, "SELECT count(*) FROM write_requests")(_.getLong(1)).head)
    def loseSessions: IO[Unit] = database.transaction(c => Sql.update(c, "ALTER TABLE ponygirls_account_sessions RENAME TO ponygirls_account_sessions_unavailable")).void
    override def source(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): PostgresStorage = PostgresStorage(database, policy, profile, indexing)
    /** Below the ports, for the cases that arrange what no port writes. */
    def sql[A](work: Connection => A): IO[A] = database.transaction(work)
    private val ledger = new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, HaystackStorage.IndexNamespace)
    override def serving(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): PostgresStorage = PostgresStorage(database, policy, profile, indexing)
    override def adoptions: IO[List[AdoptedManifest]] = database.transaction(c => ledger.on(c).history(ManifestLedger.MaxHistory))
    override def adopt(manifest: EmbeddingManifest, source: ManifestSource, at: Instant): IO[Unit] = database.transaction(c => ledger.on(c).adopt(manifest, source, at)).void
    /** The rows of the adapter's table of jobs, every column: id, source, epoch, profile, run, state, fence, attempts,
      * lease, earliest retry, preference epoch. */
    override def jobs: IO[Vector[String]] = database.transaction(c => Sql.rows(c, "SELECT j::text FROM pony_retrieval_jobs j ORDER BY id")(_.getString(1)))
    /** Counted by the database, as the account module's own PostgreSQL leg counts them: a trigger on the imperative
      * users' table moves a sequence for each row inserted, updated or deleted, which a rollback does not undo. The
      * first call puts the trigger in place: what a case compares was written after a call. */
    def imperativeUserWrites: IO[Long] = database.transaction { c =>
      val probe = "imperative_user_writes_probe"
      if (Sql.rows(c, s"SELECT count(*) FROM pg_trigger WHERE tgname='$probe'")(_.getInt(1)).head == 0) {
        Sql.update(c, s"CREATE SEQUENCE $probe")
        Sql.update(c, s"CREATE FUNCTION $probe() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN PERFORM nextval('$probe'); RETURN NULL; END $$$$")
        Sql.update(c, s"CREATE TRIGGER $probe AFTER INSERT OR UPDATE OR DELETE ON ponygirls_imperative_users FOR EACH ROW EXECUTE FUNCTION $probe()")
      }
      Sql.rows(c, s"SELECT CASE WHEN is_called THEN last_value ELSE 0 END FROM $probe")(_.getLong(1)).head
    }
  }
  def store: Resource[IO, StoreUnderTest] = TestSupport.emptyDatabase.map(new Store(_))
  /** Counts what the connections it opens do. */
  private final class JdbcCounter extends Driver {
    private val postgres = new org.postgresql.Driver
    val connections = new AtomicInteger
    val calls = new AtomicInteger
    val begun = new AtomicInteger
    val commits = new AtomicInteger
    val rollbacks = new AtomicInteger
    private def counted(connection: Connection): Connection = classOf[Connection].cast(Proxy.newProxyInstance(getClass.getClassLoader,
      Array[Class[?]](classOf[Connection]), (_, method: Method, args: Array[AnyRef]) => {
        calls.incrementAndGet()
        val none = args == null || args.isEmpty
        method.getName match {
          case "setAutoCommit" if !none && args(0) == java.lang.Boolean.FALSE => begun.incrementAndGet()
          case "commit" if none => commits.incrementAndGet()
          case "rollback" if none => rollbacks.incrementAndGet()
          case _ => ()
        }
        try method.invoke(connection, (if (none) Array.empty[AnyRef] else args)*) catch { case failure: InvocationTargetException => throw failure.getCause }
      }))
    /** Everything counted so far. */
    def snapshot: Vector[Int] = Vector(connections.get, calls.get, begun.get, commits.get, rollbacks.get)
    def connect(url: String, info: Properties): Connection = Option(postgres.connect(url, info)).map { opened => connections.incrementAndGet(); counted(opened) }.orNull
    def acceptsURL(url: String): Boolean = postgres.acceptsURL(url)
    def getPropertyInfo(url: String, info: Properties): Array[java.sql.DriverPropertyInfo] = postgres.getPropertyInfo(url, info)
    def getMajorVersion: Int = postgres.getMajorVersion
    def getMinorVersion: Int = postgres.getMinorVersion
    def jdbcCompliant: Boolean = postgres.jdbcCompliant
    def getParentLogger: java.util.logging.Logger = postgres.getParentLogger
  }
  /** Counted below the pool: a JDBC driver registered ahead of PostgreSQL's while the store is in use observes what the
    * pool's connections do: how many connections it opens, every call made on a connection, and the transactions begun
    * (`setAutoCommit(false)`), committed and rolled back. */
  def counted: Resource[IO, (StoreUnderTest, IO[Vector[Int]])] = Resource.make(IO {
    val counter = new JdbcCounter
    val registered = DriverManager.getDrivers.asScala.toVector.filter(_.isInstanceOf[org.postgresql.Driver])
    registered.foreach(DriverManager.deregisterDriver)
    DriverManager.registerDriver(counter)
    registered.foreach(DriverManager.registerDriver)
    counter
  })(counter => IO(DriverManager.deregisterDriver(counter))).flatMap(counter => store.map(_ -> IO(counter.snapshot)))
}

/** The ClickHouse storage (`haystack.storage.clickhouse`) over a database of its own for each store, on the ClickHouse
  * server the runner owns (the engine's fixture: `nix/tests/with-owned-clickhouse.py`, `OwnedServer`, `TestDatabase`;
  * `haystack/scripts/test-clickhouse.sh` starts it). A store has one engine, as a server process has one for its
  * database: every storage opened over the store shares it. Without the fixture's environment a case fails; nothing
  * here starts a server. */
object ClickHouseStorageAdapter extends StorageAdapter {
  val label = "clickhouse"
  /** The wire of a store's engine: it counts what the engine sends to the server and, once the sessions are lost,
    * fails every statement that reads one. For the ClickHouse-only cases it also holds a statement back. */
  final class Observed(inner: Wire) extends Wire {
    private val statements = new AtomicInteger; private val opened = new AtomicInteger; private val committed = new AtomicInteger
    private val sessionsLost = new AtomicBoolean(false)
    private val held = new java.util.concurrent.atomic.AtomicReference(Option.empty[(WireRequest => Boolean, CountDownLatch, CountDownLatch)])
    def loseSessions(): Unit = sessionsLost.set(true)
    /** The next statement that `matches` waits before it is sent: the first latch opens when it has arrived, and it
      * travels when the second is opened. */
    def hold(matches: WireRequest => Boolean): (CountDownLatch, CountDownLatch) = {
      val (arrived, release) = (new CountDownLatch(1), new CountDownLatch(1))
      held.set(Some((matches, arrived, release)))
      (arrived, release)
    }
    /** The statements sent, the units of work opened (each opens with one read of the head), the blocks the server
      * acknowledged (a unit commits by one), and the units that ended without one: nothing of those exists. Read
      * while no unit is in progress. */
    def counts: Vector[Int] = Vector(statements.get, opened.get, committed.get, opened.get - committed.get)
    private val named = new java.util.concurrent.ConcurrentLinkedQueue[String]
    /** Every statement the engine gave the wire, in order, each by what it is ([[Observed.name]]). */
    def sent: Vector[String] = named.asScala.toVector
    private val gone = new java.util.concurrent.atomic.AtomicReference(Option.empty[WireRequest => Boolean])
    private val lost = new AtomicBoolean(false)
    /** From the first statement that `matches` on, nothing of this engine reaches the server and nothing is answered:
      * what a server process that was killed at that statement leaves. The store is of no use afterwards. */
    def cut(matches: WireRequest => Boolean): Unit = gone.set(Some(matches))
    private val interposed = new java.util.concurrent.atomic.AtomicReference(Option.empty[(WireRequest => Boolean, () => Unit)])
    /** Before each statement that `matches` is sent, `effect` runs to its end, on the engine's thread: what another
      * process does between two statements of this one. */
    def interpose(matches: WireRequest => Boolean)(effect: () => Unit): Unit = interposed.set(Some((matches, effect)))
    private val asked = new java.util.concurrent.ConcurrentLinkedQueue[(List[String], Observed.Read)]
    /** How each statement that read `kind` asked for its rows, in the order they were sent. */
    def reads(kind: String): Vector[Observed.Read] = asked.asScala.toVector.collect { case (kinds, read) if kinds.contains(kind) => read }
    /** Every read of one of `kinds` with the kind it read, in the one order in which the statements were sent: what a
      * case compares when the reads of several kinds follow each other. */
    def readsOf(kinds: Set[String]): Vector[(String, Observed.Read)] = asked.asScala.toVector.flatMap((read, how) => read.filter(kinds).map(_ -> how))
    def send(request: WireRequest): WireAnswer = {
      // The three kinds a session's rows are of are what the sessions table is to PostgreSQL.
      if (sessionsLost.get && Observed.kinds(request).exists(Observed.Sessions)) throw WireLost(WireLost.Reason.Connection)
      if (lost.get || gone.get.exists(_(request))) { lost.set(true); throw WireLost(WireLost.Reason.Connection) }
      interposed.get.filter(_._1(request)).foreach(_._2())
      val waiting = held.get
      waiting.filter(_._1(request)).foreach { (_, arrived, release) =>
        if (held.compareAndSet(waiting, None)) { arrived.countDown(); Engines.await(release) }
      }
      named.add(Observed.name(request))
      val text = request.query.collectFirst { case ("query", text) => text }.getOrElse(new String(request.body, java.nio.charset.StandardCharsets.UTF_8))
      statements.incrementAndGet()
      if (text.startsWith(Observed.OpeningRead)) opened.incrementAndGet()
      val read = Observed.kinds(request)
      if (read.nonEmpty) asked.add(read -> Observed.Read.of(request))
      val answer = inner.send(request)
      if (text == Observed.Commit && answer.status == 200) committed.incrementAndGet()
      answer
    }
  }
  object Observed {
    private val Sessions = Set(AccountKinds.Session, AccountKinds.SessionId, AccountKinds.SessionOwner)
    /** The engine's opening read of a unit and its commit, as it sends them (`ponygirls.clickhouse.Statements`). */
    private val OpeningRead = "SELECT ifNull((SELECT seq FROM control WHERE kind = 'commit'"
    private val Commit = "INSERT INTO control FORMAT JSONEachRow"
    /** How a statement asks for rows of `control`, as the engine sends its reads (`ponygirls.clickhouse.Statements`). */
    enum Read {
      /** One row by its key. */
      case Point
      /** The keys after a given one in key order, `limit` of them at the most: the server reads on from that key and
        * stops. */
      case Range(limit: Long)
      /** A statement of an adapter's own over tables of whole kinds: the server reads every row of each. */
      case Tables
    }
    object Read {
      def of(request: WireRequest): Read = {
        val parameters = request.query.toMap
        if (parameters.keysIterator.exists(_.startsWith("param_snapshot_kind_"))) Tables
        else parameters.get("param_limit").flatMap(_.toLongOption).fold(Point)(Range(_))
      }
    }
    /** A statement of the engine as itself. */
    val Opening = "opening read"
    val Block = "block"
    val ReadBack = "read-back"
    val Staged = "staged INSERT"
    val Created = "CREATE TABLE"
    def text(request: WireRequest): String = request.query.collectFirst { case ("query", text) => text }.getOrElse(new String(request.body, java.nio.charset.StandardCharsets.UTF_8))
    /** What a statement is: one of the names above; a read of rows of `control` as `<how> of <kinds>` ([[key]],
      * [[range]], [[tables]]); anything else by the beginning of its text. */
    def name(request: WireRequest): String = {
      val statement = text(request)
      val read = kinds(request)
      if (statement.startsWith(OpeningRead)) Opening
      else if (statement == Commit) Block
      else if (statement.startsWith("SELECT groupArray(commit_id) AS holders")) ReadBack
      else if (statement.startsWith("INSERT INTO retrieval_")) Staged
      else if (statement.startsWith("CREATE TABLE IF NOT EXISTS")) Created
      else if (read.nonEmpty) Read.of(request) match {
        case Read.Point => key(read.head)
        case Read.Range(limit) => range(read.head, limit)
        case Read.Tables => tables(read*)
      }
      else statement.take(48)
    }
    def key(kind: String): String = s"key of $kind"
    def range(kind: String, limit: Long): String = s"range of $kind, $limit"
    def tables(kinds: String*): String = s"statement over ${kinds.mkString(", ")}"
    /** The kinds of `control` a statement reads: of a point or a range read, and of the tables of an adapter's own. */
    def kinds(request: WireRequest): List[String] = request.query.collect { case (name, kind) if name == "param_kind" || name.startsWith("param_snapshot_kind_") => kind }
  }
  /** A store: an engine with production's bounds (or `units`) over a database, and what the suites ask beyond the port. */
  final class Store(val engine: ClickHouseEngine, val wire: Option[Observed], db: TestDatabase) extends StoreUnderTest {
    def open(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): ClickHouseStorage = ClickHouseStorage(engine, policy, profile, indexing)
    override def source(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): ClickHouseStorage = open(policy, profile, indexing)
    override def target(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): ClickHouseStorage = open(policy, profile, indexing)
    def unbound(profile: Option[RetrievalProfile]): IO[(ItemRepository, RetrievalStore)] = {
      val index = new ClickHouseRetrieval(HaystackStorage.IndexNamespace, profile, ClickHouseRetrieval.CandidatesPerLeg, None)
      engine.createTables(index.tables).as(new ClickHouseItemRepository(engine, None, None, ClickHouseItemRepository.PageBytes) -> index.units(engine))
    }
    def recordedWrites: IO[Long] = engine.read(_.select(SnapshotQuery("SELECT count() AS recorded FROM writes", List(SnapshotTable("writes", HaystackKinds.Write, "")), Nil))(_.whole("recorded")).head)
    private val ledger = new ClickHouseManifestLedger(HaystackStorage.IndexNamespace)
    override def serving(policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): ClickHouseStorage = open(policy, profile, indexing)
    override def adoptions: IO[List[AdoptedManifest]] = engine.read(ledger.history(_, ManifestLedger.MaxHistory))
    override def adopt(manifest: EmbeddingManifest, source: ManifestSource, at: Instant): IO[Unit] = ledger.units(engine).unit(_.adopt(manifest, source, at)).void
    /** Every version of every row of the index's jobs and of its queue of the jobs that can be claimed, read straight
      * from the table: a job that a unit wrote again, as it was or otherwise, has a version more. */
    override def jobs: IO[Vector[String]] = IO.blocking(db.rows(
      "SELECT concat(kind, ' ', key, ' seq=', toString(seq), ' deleted=', toString(deleted), ' ', body, ' ', s1, ' ', s2, ' ', toString(n1), ' ', toString(n2), ' ', toString(t1)) AS line " +
        "FROM control WHERE kind IN ('retrieval.job', 'retrieval.due') ORDER BY kind, key, seq").map(_.text("line")))
    /** Below the ports, as PostgreSQL loses its table: the statement that reads a session fails on its way to the
      * server, and the engine fails the unit `store-unavailable`. */
    def loseSessions: IO[Unit] = IO(wire.getOrElse(throw new IllegalStateException("this store's engine has no observed wire")).loseSessions())
    /** The row versions of the imperative users' kind in `control`, read straight from the table, as the account
      * adapter's own leg counts them: one for each row a unit that committed put or deleted. */
    def imperativeUserWrites: IO[Long] =
      IO.blocking(db.rows(s"SELECT count() AS versions FROM control WHERE kind = '${AccountKinds.ImperativeUser}'").head.whole("versions"))
  }
  private def database: Resource[IO, TestDatabase] = Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(db => IO.blocking(db.close()))
  private def observed(db: TestDatabase): Resource[IO, (Store, Observed)] = {
    val wire = new Observed(db.wire())
    Engines.over(db, Engines.Units, wire).map(engine => new Store(engine, Some(wire), db) -> wire)
  }
  /** The engine of an empty store of its own, alone. */
  private[storage] def engine: Resource[IO, ClickHouseEngine] = database.flatMap(observed).map(_._1.engine)
  def store: Resource[IO, StoreUnderTest] = database.flatMap(observed).map(_._1)
  /** Counted below the ports, on the wire: see [[Observed.counts]]. */
  def counted: Resource[IO, (StoreUnderTest, IO[Vector[Int]])] = database.flatMap(observed).map((store, wire) => store -> IO(wire.counts))

  /** ClickHouse only: a store whose engine's units last `duration` at the most and whose collection passes remove
    * what is `horizon` old by the server's clock, stages included once they are twice that old; and the database. For
    * the case that runs a pass in real time. */
  def collecting(duration: FiniteDuration, horizon: FiniteDuration): Resource[IO, (TestDatabase, Store)] = for {
    db <- database
    engine <- ClickHouseEngine.resource(Engines.collecting(db, duration, horizon, horizon)).evalTap(_.createTables(Nil))
  } yield (db, new Store(engine, None, db))

  /** ClickHouse only: `count` stores over one database, each with an engine of its own, as that many server processes
    * have, with the wires of their engines; and the database, for what a case reads below the ports. */
  def processes(count: Int): Resource[IO, (TestDatabase, Vector[(Store, Observed)])] = for {
    db <- database
    stores <- Vector.fill(count)(observed(db)).sequence
  } yield (db, stores)
  private def behindProxy(db: TestDatabase, units: UnitLimits): Resource[IO, (FaultProxy, Store)] = for {
    proxy <- Resource.make(IO.blocking(new FaultProxy(db.server.uri)))(proxy => IO.blocking(proxy.close()))
    config = Engines.config(db, units)
    engine <- ClickHouseEngine.resource(config.copy(endpoint = config.endpoint.copy(uri = proxy.uri))).evalTap(_.createTables(Nil))
  } yield (proxy, new Store(engine, None, db))
  /** ClickHouse only: a store whose engine reaches the server through the engine's fault proxy, with `units` as the
    * bounds of its units of work. */
  def proxied(units: UnitLimits): Resource[IO, (TestDatabase, FaultProxy, Store)] = database.flatMap(db => behindProxy(db, units).map((proxy, store) => (db, proxy, store)))
  /** ClickHouse only: over one database, a store with production's bounds and then a second one as [[proxied]] gives
    * it: a second process, the only one whose units have the bounds `units` and meet the proxy's faults. */
  def proxiedBeside(units: UnitLimits): Resource[IO, (TestDatabase, FaultProxy, Store, Store)] = for {
    db <- database
    (steady, _) <- observed(db)
    (proxy, other) <- behindProxy(db, units)
  } yield (db, proxy, steady, other)
}

/** The base of the server's suites. Every case of them runs under the guard of owner decision Q266
  * (`DerivationsOutsideUnits`): one in which a password is verified or hashed inside the work of a unit of work of the
  * account storage fails, on whatever store and behind whatever wrapper the case runs. The units are counted where a
  * suite hands the storage's accounts to its account service (`UnitsOpen.counted`). */
abstract class ContractSuite extends munit.FunSuite with DerivationsOutsideUnits with FaultChecks {
  override val munitTimeout = TestSupport.ContractTimeout
  def run[A](program: IO[A]): A = TestSupport.runSync(program)
  protected def faultEquals[A](actual: A, expected: A): Unit = assertEquals(actual, expected)
  protected def unexpectedFault(message: String): Nothing = fail(message)
}

private[haystack] trait FaultChecks {
  protected def faultEquals[A](actual: A, expected: A): Unit
  protected def unexpectedFault(message: String): Nothing
  def expectFault[A](program: IO[A], code: String, revision: Option[Long] = None): IO[Fault] = program.attempt.map {
    case Left(f: Fault) => faultEquals(f.code, code); faultEquals(f.currentRevision, revision); f
    case Left(other) => unexpectedFault("expected typed " + code + ", got " + other.getClass.getName)
    case Right(_) => unexpectedFault("expected typed " + code + ", operation succeeded")
  }
}
