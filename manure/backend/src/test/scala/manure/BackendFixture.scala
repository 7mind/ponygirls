package manure

import cats.effect.{IO,Resource}
import cats.effect.std.Semaphore
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.sql.{Connection,DriverManager}
import scala.util.Using
import scala.jdk.CollectionConverters.*
import manure.plugins.{ArtifactCatalogueRows,ManurePlugin,RuntimeTransactions,UnleasedTransactions}
import manure.storage.*
import manure.storage.memory.{MemoryChoices,MemoryMetadata,MemoryRootBinding,MemoryRootMigration,MemoryRootState,MemoryStore}
import ponygirls.runtime.{CheckedIO,CheckedIOError,JdbcDatabase,JdbcConfig}
import ponygirls.retrieval.{AdoptedManifest,AdoptionHistory,EmbeddingEndpoint,EmbeddingManifest,EmbeddingService,EmbeddingTransport,IndexProbe,ManifestLedger,ManifestSource,ModelReadingsStore,RetrievalProfile}
import scala.concurrent.duration.FiniteDuration
import io.circe.Json

final class TestClock(var now: Double) extends DomainClock
final class TestFaults extends Faults:
  @volatile var observe: String => Unit = _ => ()
  var armed = Set.empty[String]
  def apply(window: String): Unit =
    observe(window)
    if armed(window) then
      armed -= window
      throw DomainError("unavailable")
/** The storage ports of the service as one configuration builds them over a fixture's data. */
final case class Stores(metadata: Metadata,search: SearchStore)
object Stores:
  /** `stores` with every unit of work of both ports counted for the guard of owner decision Q266
    * (`ponygirls.auth.UnitsOpen`): the account work of Manure runs in these units, so a suite under
    * `DerivationsOutsideUnits` fails a case in which a password is verified or hashed on a thread that is running the
    * work of one. Nothing else of a unit changes: its work, its result and its failure are the store's. */
  def counted(stores: Stores): Stores = Stores(new CountedMetadata(stores.metadata),new CountedSearch(stores.search))
  private final class CountedMetadata(underlying: Metadata) extends Metadata:
    override def uploadReceiptCapacity: Option[Long] = underlying.uploadReceiptCapacity
    def transaction[A](body: MetadataTxn => A): IO[A] = underlying.transaction(ponygirls.auth.UnitsOpen.unit(body))
    override def read[A](body: MetadataReads => A): IO[A] = underlying.read(ponygirls.auth.UnitsOpen.unit(body))
    override lazy val background: Metadata = new CountedMetadata(underlying.background)
  private final class CountedSearch(underlying: SearchStore) extends SearchStore:
    def transaction[A](body: SearchTxn => A): IO[A] = underlying.transaction(ponygirls.auth.UnitsOpen.unit(body))
    override def read[A](body: SearchReads => A): IO[A] = underlying.read(ponygirls.auth.UnitsOpen.unit(body))
    def indexing: ponygirls.retrieval.RetrievalStore = underlying.indexing
    override def prepareIndex(): IO[Unit] = underlying.prepareIndex()
    def adopted(): IO[Option[AdoptedManifest]] = underlying.adopted()
    def opening(opening: Option[IndexOpening]): IO[Unit] = underlying.opening(opening)
    def reproject(): IO[Unit] = underlying.reproject()
/** A fixture's data on one backend, PostgreSQL or memory. */
trait StoreBackend:
  /** The stores of the service configured by `config`, as a start of the service with that configuration builds them
    * and opens their index: under the profile of the space `config` declares, or without one. The index of a
    * configuration whose embedding service reports its identity is opened by a start alone. */
  def stores(config: Config): Stores
  /** What start-up does to the store before the service uses it under `config`: on PostgreSQL the bootstrap of the
    * index, which registers a configured embedding profile; nothing in memory. */
  def bootstrap(config: Config): IO[Unit]
  /** The start-up port over the fixture's data and root lease, as a start with `config` builds it. */
  def binding(config: Config): RootBindingStore
/** The service, ports and controls used by the artifact contract, without requiring a filesystem payload root. */
trait ArtifactsFixture:
  def config: Config
  def lease: RootLease
  def auth: Auth
  def identity: Identity
  def other: Identity
  def clock: TestClock
  def faults: TestFaults
  def metadata: Metadata
  def artifacts: Artifacts
  def catalogue: Catalogue[CheckedIO]
  def payloads: Payloads
  def search: SearchStore

/** `metadata` and `search` are the stores of `config`; `database` and `postgres` are their PostgreSQL side and exist on
  * that backend only, for the suites and assertions that are about PostgreSQL itself. */
final case class BackendFixture(config: Config,rootPath: Path,root: ConfinedDirectory,lease: RootLease,
  auth: Auth,identity: Identity,other: Identity,clock: TestClock,faults: TestFaults,metadata: Metadata,
  artifacts: Artifacts,payloads: Payloads,token: String,database: Option[JdbcTransactions],postgres: Option[PostgresSearch],
  search: SearchStore,backend: StoreBackend) extends ArtifactsFixture:
  lazy val catalogue: Catalogue[CheckedIO] = BackendFixture.catalogue(artifacts,config.limits,clock)
/** The storage ports a start uses, as one deployment builds them: what a case that fails a unit of a start wraps. */
final case class StartStores(metadata: Metadata,search: SearchStore,binding: RootBindingStore)
/** A started service as the suites use it, on either backend. `embedding` is its embedding service and the binding
  * its start made of it. */
final case class Started(artifacts: Artifacts,search: Search,worker: SearchWorker,metadata: Metadata,accounts: Accounts,embedding: SearchEmbedding)
/** A deployment that is started more than once over the same data and payload root. `start` is the whole of start-up:
  * `Main.resources` on PostgreSQL, the same root claims, services and start-up (`Main.startup`) over one `MemoryStore`
  * in memory. */
final case class Deployment(config: Config,ownerToken: String,otherToken: String,store: DeploymentStore):
  def start(config: Config): Resource[IO,Started] = store.start(config,None)
  /** `start` of a service whose binding asks its embedding service at `watch`, where a start has the production
    * interval and deadline, and whose lines are given to `lines`, where a start writes them to its standard error. */
  def watching(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Started] = store.watching(config,watch,lines)
/** The store of a deployment beside its starts, on one backend: the other entries of the process, the ports as those
  * entries build them, what a suite may look at, and what history or an administrator did to the store. The last
  * group arranges a case and is never the service's behaviour: on PostgreSQL it is SQL of the fixture, in memory a
  * change of the `MemoryStore`.
  */
trait DeploymentStore:
  /** `serve`'s start-up over the store; `authority` is the root authority the configuration would name. */
  def start(config: Config,authority: Option[RootAuthorityProvider]): Resource[IO,Started]
  /** `serve`'s start-up over the store, with `watch` in the place of the production interval and deadline at which a
    * binding asks its embedding service, and `lines` in the place of the standard error: what the start writes beside
    * its failure and, afterwards, each transition of the binding. */
  def watching(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Started]
  /** `serve`'s start-up over the store with its ports as `around` hands them on, for the cases that fail a unit of a
    * start: the services of a start wired by hand, since the production graph has no place for a port of a case, and
    * the one `Main.startup` over them. `lines` is given what the start writes beside its failure, which the process
    * writes to its standard error. */
  def startOver(config: Config,around: StartStores => StartStores,lines: String => IO[Unit]): Resource[IO,Started]
  /** `migrate CONFIG`: start-up without recovery, released at once. */
  def migrate(config: Config,authority: Option[RootAuthorityProvider]): IO[Unit]
  /** The start-up port over these root directories, as a start builds it; whoever holds it is a client of the store,
    * as a started service is. */
  def binding(config: Config,files: RootDirectories): Resource[IO,RootBindingStore]
  /** The port of the root-identity commands, as they build it. */
  def migration(config: Config): Resource[IO,RootMigrationStore]
  /** What the store says about its payload root now, read without a claim on any payload root. */
  def observe: IO[RootOwnershipState]
  /** Whether the store is as it was created: no schema, nothing stored. */
  def pristine: IO[Boolean]
  /** Everything the store holds of artifacts, receipts, grants, passwords and snapshots, in a form that is equal
    * exactly while none of it changed; neither the binding nor the migration receipt is part of it. */
  def contents: IO[AnyRef]
  /** The manifests the index was built with as the store's ledger holds them, the adoption made last first; of a
    * store whose schema a start brought up. */
  def manifests: IO[List[AdoptedManifest]]
  /** Arranges: `manifest` recorded as adopted now, as another start of the store left it. */
  def adopt(manifest: EmbeddingManifest,source: ManifestSource): IO[Unit]
  /** Another client of the store, of the account the service uses, connected while the resource is held. */
  def client: Resource[IO,Unit]
  /** Arranges: `identity` in the place of the stored binding, as another node or an administrator left it. */
  def rebind(identity: Array[Byte]): IO[Unit]
  /** Arranges: the stored binding removed. */
  def unbind: IO[Unit]
  /** Arranges: the record an offline import leaves in the store. */
  def imported(record: ImportedDestination): IO[Unit]

object BackendFixture:
  /** For the fixtures that assemble services by hand over an observed or faulting Artifacts. */
  private[manure] def catalogue(artifacts: Artifacts,limits: Limits,clock: DomainClock): Catalogue[CheckedIO] =
    new Catalogue.Impl[CheckedIO](new ArtifactCatalogueRows(artifacts),limits,ManurePlugin.catalogueTime(clock))(using new CheckedIOError)

  /** The kinds of the root lease and of the gate that the in-memory fixtures give their services: a suite's, for its
    * whole run ([[SharedKinds]]). PostgreSQL's fixtures take the kinds its wiring picks, whatever is set here. */
  private[manure] val kinds = new java.util.concurrent.atomic.AtomicReference(ProcessKinds.exclusive)
  val source: Path = Path.of(sys.env.getOrElse("MANURE_SOURCE_ROOT",throw new IllegalArgumentException("MANURE_SOURCE_ROOT required")))
  private[manure] def temporary: Resource[IO,Path] = Resource.make(IO.blocking(Files.createTempDirectory("manure-backend-test-"))) { path => IO.blocking {
    Using.resource(Files.walk(path))(_.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)))
  }}
  private def ownedDatabase: Resource[IO,String] =
    Require(sys.env.get("MANURE_TEST_ALLOW_CREATEDB").contains("1"), "unavailable")
    val url = sys.env.getOrElse("MANURE_TEST_JDBC_URL",throw new IllegalArgumentException("required owned PG leg unavailable"))
    val user = sys.env.getOrElse("MANURE_TEST_JDBC_USER","postgres")
    val password = Files.readString(Path.of(sys.env("MANURE_TEST_JDBC_PASSWORD_FILE"))).stripSuffix("\n")
    val id = "manure_test_" + java.util.UUID.randomUUID().toString.replace("-","")
    def execute(sql: String): IO[Unit] = IO.blocking {
      Class.forName("org.postgresql.Driver")
      Using.resource(DriverManager.getConnection(url,user,password))(c => Using.resource(c.createStatement())(_.execute(sql)))
      ()
    }
    Resource.make(execute("CREATE DATABASE " + id).as(url.substring(0,url.lastIndexOf('/')+1) + id))(_ => execute("DROP DATABASE " + id + " WITH (FORCE)"))
  /** Every production-adapter scenario uses a real non-owner runtime role.
    * Administration exists only in this freshly created disposable fixture.
    */
  private def runtimeRole(temp: Path,url: String,roleSchema: Boolean): Resource[IO,(String,Path)] =
    val user=if roleSchema then "manure" else "manure_runtime_"+java.util.UUID.randomUUID().toString.replace("-","")
    val password=SecretCodec.token();val file=temp.resolve("runtime-password")
    val admin=sys.env.getOrElse("MANURE_TEST_JDBC_USER","postgres")
    val adminPassword=Files.readString(Path.of(sys.env("MANURE_TEST_JDBC_PASSWORD_FILE"))).stripSuffix("\n")
    val database=url.substring(url.lastIndexOf('/')+1)
    def execute(sql: String): IO[Unit] = IO.blocking {
      Using.resource(DriverManager.getConnection(url,admin,adminPassword)) { c => Using.resource(c.createStatement())(_.execute(sql)) };()
    }
    val acquire=IO.blocking(Files.writeString(file,password+"\n")) *>
      execute("CREATE ROLE " + user + " LOGIN PASSWORD '"+password+"' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT") *>
      execute("CREATE EXTENSION IF NOT EXISTS vector; REVOKE ALL ON DATABASE " + database + " FROM PUBLIC; GRANT CONNECT, TEMPORARY ON DATABASE " + database + " TO " + user + "; REVOKE CREATE ON SCHEMA public FROM PUBLIC; CREATE SCHEMA manure; GRANT USAGE,CREATE ON SCHEMA public,manure TO " + user)
    Resource.make(acquire.as((user,file)))(_ => execute("DROP OWNED BY " + user + " CASCADE; DROP ROLE " + user))

  /** The `embedding` block of a declared identity: `endpoint` is its transport and the space it declares. */
  def declared(endpoint: EmbeddingEndpoint,maxConcurrent: Int,maxQueued: Int,batchSize: Int,leaseSeconds: Int,pollInterval: FiniteDuration): EmbeddingSettings =
    EmbeddingSettings(EmbeddingTransport(endpoint.operationUrl,endpoint.credentialFile,endpoint.deadline,endpoint.maxResponseBytes,endpoint.maxBatch,endpoint.maxInputBytes,endpoint.maxRequestBytes),
      EmbeddingIdentity.Declared(endpoint.space),maxConcurrent,maxQueued,batchSize,leaseSeconds,pollInterval)
  /** The profile a start opens the index under for a configuration that declares its embedding space or has no
    * embedding service. A configuration whose service reports its identity has none before a start asked. */
  private[manure] def profile(config: Config): Option[RetrievalProfile] = config.embedding.map(_.identity).map {
    case EmbeddingIdentity.Declared(space) => SearchProjection.profile(EmbeddingManifest(space,None))
    case EmbeddingIdentity.Reported(_) => throw new IllegalArgumentException("the index of a reported identity is opened by a start")
  }
  /** The Models view of a lexical-only server, for the routes that the cases which are not about that view build by
    * hand: such a view reads nothing of what a store keeps for it ([[ServingModels]]), so the fixture gives it no
    * store, and a read is a fault of the case. */
  private[manure] def unmeasured: ServingModels =
    def unread[A]: A = throw new IllegalStateException("fixture: the Models view of a lexical-only server read its store")
    val measurements = new ModelMeasurements:
      def readings: ModelReadingsStore = unread
      def recording: ModelReadingsStore = unread
      val adoptions: AdoptionHistory = new AdoptionHistory:
        def last(limit: Int): IO[List[AdoptedManifest]] = IO(unread)
      def probe(clock: IO[java.time.Instant]): IndexProbe = unread
    val lexical = new MeasurementSource:
      def measured: Option[MeasuredEmbedding] = None
    new ServingModels(measurements,lexical,IO.realTimeInstant,duration => IO.sleep(duration),_ => IO.unit)
  /** PBKDF2 at the production iteration count costs about 0.2 s of CPU; every fixture verifies the same fixture password. */
  private lazy val fixturePasswordHash: String = ponygirls.auth.Password.hash("fixture-password".toCharArray)
  private[manure] def users(path: Path,token: String,otherToken: String): Json =
    val hash = path.resolve("owner.hash"); Files.writeString(hash,SecretCodec.sha256(token)+"\n")
    val otherHash = path.resolve("other.hash"); Files.writeString(otherHash,SecretCodec.sha256(otherToken)+"\n")
    val passwordHash = path.resolve("owner-password.hash"); Files.writeString(passwordHash,fixturePasswordHash+"\n")
    Json.arr(Json.obj("id" -> Json.fromString("owner\u0000馬"),"type" -> Json.fromString("human"),"login" -> Json.fromString("owner"),"passwordHashFile" -> Json.fromString(passwordHash.toString),"tokens" -> Json.arr(Json.obj("id" -> Json.fromString("primary"),"hashFile" -> Json.fromString(hash.toString)))),
      Json.obj("id" -> Json.fromString("other"),"type" -> Json.fromString("agent"),"tokens" -> Json.arr(Json.obj("id" -> Json.fromString("primary"),"hashFile" -> Json.fromString(otherHash.toString)))),
      Json.obj("id" -> Json.fromString("loginonly"),"type" -> Json.fromString("human"),"login" -> Json.fromString("loginonly"),"passwordHashFile" -> Json.fromString(passwordHash.toString),"tokens" -> Json.arr()))
  def config(path: Path,url: String,token: String,otherToken: String,quota: Long): Config =
    val declared = users(path,token,otherToken)
    val configFile = path.resolve("config.json")
    val root = Files.createDirectory(path.resolve("payloads"))
    val password = sys.env.getOrElse("MANURE_TEST_JDBC_PASSWORD_FILE",path.resolve("dummy-password").toString)
    if !Files.exists(Path.of(password)) then Files.writeString(Path.of(password),"dummy\n")
    val json = Json.obj("data_dir" -> Json.fromString(root.toString),"api_origin" -> Json.fromString("http://127.0.0.1:0"),
      "listen_address" -> Json.fromString("127.0.0.1"),"port" -> Json.fromInt(0),"content_mode" -> Json.fromString("path"),
      "content_suffix" -> Json.fromString(""),"loopback_dev" -> Json.True,"storage_quota_bytes" -> Json.fromLong(quota),
      "native_mode" -> Json.fromString("shared"),"posix_library" -> Json.fromString(sys.env("MANURE_POSIX_LIBRARY")),
      "dashboard_dir" -> Json.fromString(source.resolve("manure/web/dashboard").toString),
      "unlock_shell_dir" -> Json.fromString(source.resolve("manure/web/unlock").toString),
      "users" -> declared,
      "database" -> Json.obj("jdbcUrl" -> Json.fromString(url),"user" -> Json.fromString(sys.env.getOrElse("MANURE_TEST_JDBC_USER","postgres")),"passwordFile" -> Json.fromString(password),
        "limits" -> Json.obj("maxConnections" -> Json.fromInt(4),"maxQueued" -> Json.fromInt(16),"queueTimeoutMs" -> Json.fromInt(5000),"connectTimeoutMs" -> Json.fromInt(5000),"statementTimeoutMs" -> Json.fromInt(30000),"lockTimeoutMs" -> Json.fromInt(5000),"idleTransactionTimeoutMs" -> Json.fromInt(30000),"socketTimeoutMs" -> Json.fromInt(30000))))
    Files.writeString(configFile,json.noSpaces); Config.load(configFile)
  def configuration: Resource[IO,(Config,String,String)] = configuration(roleSchema=false)
  // Transfer suites run serially against an owned cluster and use the production role and its same-named schema.
  def configurationInRoleSchema: Resource[IO,(Config,String,String)] = configuration(roleSchema=true)
  private def configuration(roleSchema: Boolean): Resource[IO,(Config,String,String)] = for
    temp <- temporary
    url <- ownedDatabase
    token <- Resource.eval(IO(SecretCodec.token()))
    other <- Resource.eval(IO(SecretCodec.token()))
    role <- runtimeRole(temp,url,roleSchema)
    base <- Resource.eval(IO.blocking(config(temp,url,token,other,21474836480L)))
    cfg = base.copy(database=base.database.copy(user=role._1,passwordFile=role._2))
  yield (cfg,token,other)
  def resource(postgres: Boolean,quota: Long = 21474836480L): Resource[IO,BackendFixture] = build(postgres,quota,MemoryChoices.asPostgres)
  /** The fixture in memory over a store that was told what to do where the ports leave a store a choice. */
  def memory(choices: MemoryChoices): Resource[IO,BackendFixture] = build(false,21474836480L,choices)
  private def build(postgres: Boolean,quota: Long,choices: MemoryChoices): Resource[IO,BackendFixture] = for
    temp <- temporary
    url <- if postgres then ownedDatabase else Resource.pure[IO,String]("jdbc:postgresql://127.0.0.1:1/unused")
    token <- Resource.eval(IO(SecretCodec.token()))
    otherToken <- Resource.eval(IO(SecretCodec.token()))
    role <- if postgres then runtimeRole(temp,url,roleSchema=false).map(Some(_)) else Resource.pure[IO,Option[(String,Path)]](None)
    base <- Resource.eval(IO.blocking(config(temp,url,token,otherToken,quota)))
    cfg = role.map(r => base.copy(database=base.database.copy(user=r._1,passwordFile=r._2))).getOrElse(base)
    bridge <- Resource.eval(IO.blocking(PosixNative.shared(sys.env("MANURE_POSIX_LIBRARY"))))
    root <- Resource.make(IO.blocking(ConfinedDirectory.open(cfg.dataDir,bridge)))(r => IO.blocking(r.close()))
    process = if postgres then ProcessKinds.exclusive else kinds.get
    lease <- Resource.make(IO.blocking(root.lease(process.lease)))(RootDirectories.close)
    db <- if postgres then JdbcDatabase.resource(cfg.database).map(Some(_)) else Resource.pure[IO,Option[JdbcDatabase]](None)
    transactions = db.map { d => new JdbcTransactions { def transaction[A](f: java.sql.Connection => A): IO[A] = d.transaction(c => lease.run(f(c))) } }
    index = transactions.map(_ => postgresSearch(cfg))
    _ <- Resource.eval((transactions,index).tupled.traverse_ { (t,search) => t.transaction { c =>
      val sql = Files.readString(source.resolve("manure/migration/schema.sql"))
      Using.resource(c.createStatement())(_.execute(sql)); CatalogueProjection.initialize(c); search.initialize(c)
    }})
    backend = (db,transactions).tupled.fold[StoreBackend](new MemoryBackend(lease,choices))((d,t) => new PostgresBackend(d,t,lease))
    stores = backend.stores(cfg)
    repo = stores.metadata
    gate <- Resource.eval(process.gate).map(new WatchedGate(_))
    auth = new Auth(cfg.users)
    clock = new TestClock(1700000000.125)
    faults = new TestFaults
    payloads = new FilesystemPayloads(root,cfg.limits)
    // The fixture's own service fails a call of the payloads made outside the gate's side for it ([[GatedPayloads]]).
    service = TestArtifacts(repo,new GatedPayloads(payloads,gate),cfg.limits,clock,auth,lease,gate,faults,wired)
    _ <- Resource.eval(AccountFixture.accounts(repo,auth,wired).initialize() *> service.initialize())
  yield BackendFixture(cfg,cfg.dataDir,root,lease,auth,auth.authenticate(token).get,auth.authenticate(otherToken).get,clock,faults,repo,service,payloads,token,transactions,index,stores.search,backend)
  /** The search side of the store as the graph builds it for `config`: its index is not opened. */
  private def unopenedSearch(config: Config): PostgresSearch = new PostgresSearch(PostgresSearch.ledger,config.indexingPolicy,new SearchProjection(config))
  /** That search side with its index opened as a start of `config` opens it ([[profile]]). */
  private def postgresSearch(config: Config): PostgresSearch =
    val search = unopenedSearch(config)
    search.open(profile(config))
    search
  private final class PostgresBackend(database: JdbcDatabase,transactions: JdbcTransactions,lease: RootLease) extends StoreBackend:
    def stores(config: Config): Stores =
      val search = postgresSearch(config)
      Stores.counted(Stores(new PostgresMetadata(transactions,lease,search),new PostgresSearchStore(transactions,lease,search,new UnleasedTransactions(database))))
    def bootstrap(config: Config): IO[Unit] = transactions.transaction(c => postgresSearch(config).initialize(c))
    def binding(config: Config): RootBindingStore = new PostgresRootBinding(database,transactions,postgresSearch(config))
  private final class MemoryBackend(lease: RootLease,choices: MemoryChoices) extends StoreBackend:
    private val store = new MemoryStore(choices)
    /** The in-memory ports of `config` with their index opened as a start of `config` opens it ([[profile]]). */
    private def opened(config: Config): MemoryMetadata =
      val metadata = new MemoryMetadata(store,lease,config)
      metadata.open(profile(config))
      metadata
    def stores(config: Config): Stores =
      val metadata = opened(config)
      Stores.counted(Stores(metadata,metadata.search))
    def bootstrap(config: Config): IO[Unit] = IO.unit
    def binding(config: Config): RootBindingStore = new MemoryRootBinding(store,lease,opened(config))
  /** A deployment for the suites that start the service more than once, or use the store beside its starts. */
  def deployment(postgres: Boolean): Resource[IO,Deployment] =
    if postgres then configuration.map((config,ownerToken,otherToken) => Deployment(config,ownerToken,otherToken,new PostgresDeployment(config)))
    else for
      temp <- temporary
      ownerToken <- Resource.eval(IO(SecretCodec.token()))
      otherToken <- Resource.eval(IO(SecretCodec.token()))
      base <- Resource.eval(IO.blocking(config(temp,"jdbc:postgresql://127.0.0.1:1/unused",ownerToken,otherToken,21474836480L)))
    yield Deployment(base,ownerToken,otherToken,new MemoryDeployment(new MemoryStore(MemoryChoices.asPostgres)))
  private def started(services: manure.plugins.RuntimeServices): Started =
    Started(services.artifacts,services.search,services.worker,services.metadata,services.accounts,services.embedding)
  private[manure] def administrator[A](base: Config)(body: Connection => A): IO[A] = IO.blocking {
    val owned = sys.env("MANURE_TEST_JDBC_URL")
    val prefix = owned.substring(0,owned.lastIndexOf('/')+1)
    Require(sys.env.get("MANURE_TEST_ALLOW_CREATEDB").contains("1") && base.database.jdbcUrl.startsWith(prefix) &&
      base.database.jdbcUrl.stripPrefix(prefix).matches("manure_test_[0-9a-f]{32}") &&
      base.database.user.matches("manure_runtime_[0-9a-f]{32}"),"owned-fixture-required")
    val password = Files.readString(Path.of(sys.env("MANURE_TEST_JDBC_PASSWORD_FILE"))).stripSuffix("\n")
    Using.resource(DriverManager.getConnection(base.database.jdbcUrl,sys.env("MANURE_TEST_JDBC_USER"),password))(body)
  }
  /** The store of `base`'s database. Its arrangements run as the runtime role, except the import record, which the
    * converter's administrator writes: that one refuses any database but a disposable one of this fixture. */
  private final class PostgresDeployment(base: Config) extends DeploymentStore:
    private def runtime[A](body: Connection => A): IO[A] = JdbcDatabase.resource(base.database).use(_.transaction(body))
    def start(config: Config,authority: Option[RootAuthorityProvider]): Resource[IO,Started] =
      authority.fold(Main.resources(config))(Main.resourcesWithAuthority(config,_)).map(started)
    def watching(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Started] = Main.resourcesWatching(config,watch,lines).map(started)
    def startOver(config: Config,around: StartStores => StartStores,lines: String => IO[Unit]): Resource[IO,Started] = for
      files <- RootDirectories.resource(config,true)
      database <- JdbcDatabase.resource(config.database)
      transactions = new RuntimeTransactions(database,files.lease)
      index = unopenedSearch(config)
      stores = around(StartStores(new PostgresMetadata(transactions,files.lease,index),new PostgresSearchStore(transactions,files.lease,index,new UnleasedTransactions(database)),
        new PostgresRootBinding(database,transactions,index)))
      gate <- Resource.eval(Semaphore[IO](1L))
      auth = new Auth(config.users,config.accounts)
      artifacts = TestArtifacts(stores.metadata,new FilesystemPayloads(files.payload,config.limits),config.limits,SystemDomainClock,auth,files.lease,Gate.single(gate),NoFaults,wired)
      accounts = AccountFixture.accounts(stores.metadata,auth,wired)
      models <- embeddingService(config,SearchEmbedding.Watch.production,lines)
      embedding = SearchFixture.embedding(models,config.embedding,stores.search)
      search = SearchFixture.query(stores.search,files.lease,config,auth,SystemDomainClock,new SearchProjection(config),embedding.client)
      decision <- Resource.eval(Main.startup(config,true,None,files,stores.binding,accounts,artifacts,stores.search,embedding,lines))
      _ <- embedding.bind(decision).adaptError(ponygirls.runtime.StartFailure.staged("embedding"))
    yield Started(artifacts,search,SearchFixture.worker(stores.search.indexing,embedding.client,config.embedding),stores.metadata,accounts,embedding)
    def migrate(config: Config,authority: Option[RootAuthorityProvider]): IO[Unit] = Main.buildResources(config,false,authority,SearchEmbedding.Watch.production,standardError).use(_ => IO.unit)
    def binding(config: Config,files: RootDirectories): Resource[IO,RootBindingStore] =
      JdbcDatabase.resource(config.database).map(database => new PostgresRootBinding(database,new RuntimeTransactions(database,files.lease),postgresSearch(config)))
    def migration(config: Config): Resource[IO,RootMigrationStore] = PostgresRootMigration.resource(config)
    def observe: IO[RootOwnershipState] = runtime(PostgresRootSql.observe)
    def pristine: IO[Boolean] = runtime { c =>
      Jdbc.rows(c,"SELECT count(*) FROM pg_tables WHERE schemaname IN ('manure','public')")(_.getLong(1)).head == 0
    }
    def contents: IO[AnyRef] = runtime { c =>
      val tables = Jdbc.rows(c,"SELECT tablename FROM pg_tables WHERE schemaname='manure' AND tablename NOT IN ('root_owner','root_identity_migrations') ORDER BY tablename")(_.getString(1))
      tables.map { table =>
        val quoted = "\""+table.replace("\"","\"\"")+"\""
        table -> Jdbc.rows(c,"SELECT pg_catalog.record_send(t) FROM manure."+quoted+" t")(r => SecretCodec.sha256(r.getBytes(1))).sorted
      }
    }
    def manifests: IO[List[AdoptedManifest]] = runtime(c => PostgresSearch.ledger.on(c).history(ManifestLedger.MaxHistory))
    def adopt(manifest: EmbeddingManifest,source: ManifestSource): IO[Unit] = runtime(c => PostgresSearch.ledger.on(c).adopt(manifest,source,java.time.Instant.now())).void
    def client: Resource[IO,Unit] = Resource.make(IO.blocking {
      DriverManager.getConnection(base.database.jdbcUrl,base.database.user,Files.readString(base.database.passwordFile).stripSuffix("\n"))
    })(connection => IO.blocking(connection.close())).void
    def rebind(identity: Array[Byte]): IO[Unit] = runtime { c =>
      Require(Jdbc.rows(c,"UPDATE manure.root_owner SET identity=? WHERE singleton RETURNING true",identity)(_.getBoolean(1)).size == 1,"fixture-unbound")
    }
    def unbind: IO[Unit] = runtime(c => Jdbc.exec(c,"DELETE FROM manure.root_owner"))
    def imported(record: ImportedDestination): IO[Unit] = administrator(base) { c =>
      Jdbc.exec(c,"CREATE SCHEMA manure_offline; CREATE TABLE manure_offline.destination(id text PRIMARY KEY,root text NOT NULL,source text,writes_started boolean NOT NULL)")
      Jdbc.exec(c,"INSERT INTO manure_offline.destination VALUES(?,?,?,?)",record.id,record.root,record.source,record.writesStarted)
      Jdbc.exec(c,"GRANT USAGE ON SCHEMA manure_offline TO "+base.database.user)
      Jdbc.exec(c,"GRANT SELECT ON manure_offline.destination TO "+base.database.user)
    }
  private final class MemoryDeployment(store: MemoryStore) extends DeploymentStore:
    private def arrange(change: MemoryRootState => MemoryRootState): IO[Unit] = IO.blocking(store.rootUnit(None)(unit => unit.state = change(unit.state)))
    def start(config: Config,authority: Option[RootAuthorityProvider]): Resource[IO,Started] = memoryService(store,config,true,authority,identity,standardError,SearchEmbedding.Watch.production)
    def watching(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Started] = memoryService(store,config,true,None,identity,lines,watch)
    def startOver(config: Config,around: StartStores => StartStores,lines: String => IO[Unit]): Resource[IO,Started] = memoryService(store,config,true,None,around,lines,SearchEmbedding.Watch.production)
    def migrate(config: Config,authority: Option[RootAuthorityProvider]): IO[Unit] = memoryService(store,config,false,authority,identity,standardError,SearchEmbedding.Watch.production).use(_ => IO.unit)
    def binding(config: Config,files: RootDirectories): Resource[IO,RootBindingStore] = store.client.as {
      val metadata = new MemoryMetadata(store,files.lease,config)
      metadata.open(profile(config))
      new MemoryRootBinding(store,files.lease,metadata)
    }
    def migration(config: Config): Resource[IO,RootMigrationStore] = MemoryRootMigration.resource(store,config)
    def observe: IO[RootOwnershipState] = IO.blocking(store.rootUnit(None)(_.observation))
    def pristine: IO[Boolean] = IO.blocking(store.pristine)
    def contents: IO[AnyRef] = IO.blocking(store.data)
    def manifests: IO[List[AdoptedManifest]] = IO.blocking(store.manifests(_.history(ManifestLedger.MaxHistory)))
    def adopt(manifest: EmbeddingManifest,source: ManifestSource): IO[Unit] = IO.blocking(store.manifests(_.adopt(manifest,source,java.time.Instant.now()))).void
    def client: Resource[IO,Unit] = store.client.void
    def rebind(identity: Array[Byte]): IO[Unit] = arrange { state =>
      Require(state.binding.nonEmpty,"fixture-unbound")
      state.copy(binding=Some(identity.toVector))
    }
    def unbind: IO[Unit] = arrange(_.copy(binding=None))
    def imported(record: ImportedDestination): IO[Unit] = arrange(_.copy(destination=Some(record)))
  /** The embedding service `config` names, as `serve` builds it for the services a fixture wires by hand: its failure is
    * the `embedding` stage's, and `lines` is told each transition of its binding. */
  private def embeddingService(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Option[EmbeddingService]] = config.embedding match
    case None => Resource.pure[IO,Option[EmbeddingService]](None)
    case Some(settings) => SearchEmbedding.service(settings,watch,event => lines("manure " + event.line)).map(Some(_)).adaptError(ponygirls.runtime.StartFailure.staged("embedding"))
  /** A start in memory, in `Main.buildResources`' order without the database: the claims on the root directories, the
    * embedding service the configuration names (`serve` only), the services over one `MemoryStore`, of which the start
    * is a client while it runs, then `Main.startup` and the binding of the embedding service. The services and the
    * start use the store's ports as `around` hands them on. */
  private val standardError: String => IO[Unit] = line => IO(System.err.println(line))
  /** What the graph binds for a later part's failure: the wiring's word on its store's failures, to standard error.
    * The services the fixture builds by hand take it, as the graph's do. */
  private val wired: LaterParts = manure.plugins.StorageWiring.laterParts(line => System.err.println(line))
  private def memoryService(store: MemoryStore,config: Config,recover: Boolean,authority: Option[RootAuthorityProvider],
    around: StartStores => StartStores,lines: String => IO[Unit],watch: SearchEmbedding.Watch): Resource[IO,Started] = for
    process <- Resource.eval(IO(kinds.get))
    files <- RootDirectories.resource(config,recover,process.lease)
    root = files.payload
    lease = files.lease
    models <- if recover then embeddingService(config,watch,lines) else Resource.pure[IO,Option[EmbeddingService]](None)
    gate <- Resource.eval(process.gate)
    _ <- store.client
    memory = new MemoryMetadata(store,lease,config)
    stores = around(StartStores(memory,memory.search,new MemoryRootBinding(store,lease,memory)))
    metadata = stores.metadata
    auth = new Auth(config.users,config.accounts)
    artifacts = TestArtifacts(metadata,new FilesystemPayloads(root,config.limits),config.limits,SystemDomainClock,auth,lease,gate,NoFaults,wired)
    accounts = AccountFixture.accounts(metadata,auth,wired)
    embedding = SearchFixture.embedding(models,config.embedding,stores.search)
    search = SearchFixture.query(stores.search,lease,config,auth,SystemDomainClock,new SearchProjection(config),embedding.client)
    decision <- Resource.eval(Main.startup(config,recover,authority,files,stores.binding,accounts,artifacts,stores.search,embedding,lines))
    _ <- embedding.bind(decision).adaptError(ponygirls.runtime.StartFailure.staged("embedding"))
  yield Started(artifacts,search,SearchFixture.worker(stores.search.indexing,embedding.client,config.embedding),metadata,accounts,embedding)
