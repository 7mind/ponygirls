package manure

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import java.time.{Clock,Instant}
import manure.storage.clickhouse.*
import io.circe.Json
import java.nio.file.{Files,Path}
import ponygirls.clickhouse.{ClickHouseEngine,Columns,EngineConfig,Engines,KeyRange,OwnedServer,Row,TestDatabase}
import ponygirls.retrieval.{AdoptedManifest,EmbeddingManifest,EmbeddingService,ManifestLedger,ManifestSource}
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** One database per test, on the runner's owned ClickHouse server. */
object ClickHouseLeg extends StoreLeg:
  val name = "clickhouse"
  val memory = false
  val offers: Set[LegOffer] = LegOffer.values.toSet - LegOffer.ClientSample
  override def expectedMigrationAddress(config: Config): (String, String) =
    val server = OwnedServer.required
    (server.uri.toString,server.user)
  private[manure] val wired = manure.plugins.StorageWiring.laterParts(line => System.err.println(line))
  def resource: Resource[IO,BackendFixture] = for
    pair <- owned
    (deployment,store) = pair
    config = deployment.config
    process <- Resource.eval(IO(BackendFixture.kinds.get))
    files <- RootDirectories.resource(config,true,process.lease)
    storage = new ClickHouseStorage(store.own,files.lease,config,Clock.systemUTC())
    backend = new ClickHouseFixtureBackend(store.own,storage)
    stores = backend.stores(config)
    gate <- Resource.eval(process.gate).map(new WatchedGate(_))
    auth = new Auth(config.users)
    clock = new TestClock(1700000000.125)
    faults = new TestFaults
    payloads = new FilesystemPayloads(files.payload,config.limits)
    artifacts = TestArtifacts(stores.metadata,new GatedPayloads(payloads,gate),config.limits,clock,auth,files.lease,gate,faults,wired)
    _ <- Resource.eval(storage.binding.migrate() *> storage.binding.initialize(_ => ()) *>
      AccountFixture.accounts(stores.metadata,auth,wired).initialize() *> artifacts.initialize())
  yield BackendFixture(config,config.dataDir,files.payload,files.lease,auth,auth.authenticate(deployment.ownerToken).get,
    auth.authenticate(deployment.otherToken).get,clock,faults,stores.metadata,artifacts,payloads,deployment.ownerToken,None,None,stores.search,backend)
  def deployment: Resource[IO,Deployment] = owned.map(_._1)
  /** A deployment with its store as this leg makes it: what the suites of this store alone take, which look at the
    * database beside the ports. */
  def owned: Resource[IO,(Deployment,ClickHouseDeployment)] = for
    temp <- temporary
    ownerToken <- Resource.eval(IO(SecretCodec.token()))
    otherToken <- Resource.eval(IO(SecretCodec.token()))
    // The configuration of the in-memory leg: its `database` names no store of this leg.
    config <- Resource.eval(IO.blocking(BackendFixture.config(temp,"jdbc:postgresql://127.0.0.1:1/unused",ownerToken,otherToken,21474836480L)))
    database <- Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(database => IO.blocking(database.close()))
    own <- engine(database)
    store = new ClickHouseDeployment(database,own)
  yield (Deployment(config,ownerToken,otherToken,store),store)
  /** Production's bounds of an engine, with the suites' short pause between the attempts of a commit in doubt. */
  def config(database: TestDatabase): EngineConfig = Engines.config(database,Engines.Units)
  /** An engine over the database: a writer of its own, as a process is. It makes no table. */
  def engine(database: TestDatabase): Resource[IO,ClickHouseEngine] = ClickHouseEngine.resource(config(database))
  private def temporary: Resource[IO,Path] = Resource.make(IO.blocking(Files.createTempDirectory("manure-backend-test-"))) { path => IO.blocking {
    Using.resource(Files.walk(path))(_.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)))
  }}

/** The store of a deployment on ClickHouse beside its starts: `database` on the owned server, and `own`, the
  * fixture's engine over it, by which the fixture observes and arranges as another process would. The arrangements
  * are rows the fixture writes by hand, as the PostgreSQL leg's are SQL of the fixture: they are spelled here and not
  * taken from the storage's codec, so they also say what the storage's rows are.
  */
final class ClickHouseDeployment(val database: TestDatabase,val own: ClickHouseEngine) extends DeploymentStore:
  private val stderr: String => IO[Unit] = line => IO(System.err.println(line))
  private val ledger = new ClickHouseManifestLedger("manure")
  private def serve(config: Config,recover: Boolean,authority: Option[RootAuthorityProvider],around: StartStores => StartStores,
    lines: String => IO[Unit],watch: SearchEmbedding.Watch): Resource[IO,Started] = for
    process <- Resource.eval(IO(BackendFixture.kinds.get))
    files <- RootDirectories.resource(config,recover,process.lease)
    engine <- ClickHouseLeg.engine(database)
    storage = new ClickHouseStorage(engine,files.lease,config,Clock.systemUTC())
    stores = around(StartStores(storage.metadata,storage.search,storage.binding))
    gate <- Resource.eval(process.gate)
    auth = new Auth(config.users,config.accounts)
    artifacts = TestArtifacts(stores.metadata,new FilesystemPayloads(files.payload,config.limits),config.limits,SystemDomainClock,
      auth,files.lease,gate,NoFaults,ClickHouseLeg.wired)
    accounts = AccountFixture.accounts(stores.metadata,auth,ClickHouseLeg.wired)
    models <- (if recover then config.embedding else None) match
      case None => Resource.pure[IO,Option[EmbeddingService]](None)
      case Some(settings) => SearchEmbedding.service(settings,watch,event => lines("manure " + event.line)).map(Some(_))
        .adaptError(ponygirls.runtime.StartFailure.staged("embedding"))
    embedding = SearchFixture.embedding(models,config.embedding,stores.search)
    search = SearchFixture.query(stores.search,files.lease,config,auth,SystemDomainClock,new SearchProjection(config),embedding.client)
    decision <- Resource.eval(Main.startup(config,recover,authority,files,stores.binding,accounts,artifacts,stores.search,embedding,lines))
    _ <- embedding.bind(decision).adaptError(ponygirls.runtime.StartFailure.staged("embedding"))
  yield Started(artifacts,search,SearchFixture.worker(stores.search.indexing,embedding.client,config.embedding),stores.metadata,accounts,embedding)
  def start(config: Config,authority: Option[RootAuthorityProvider]): Resource[IO,Started] =
    serve(config,true,authority,identity,stderr,SearchEmbedding.Watch.production)
  def watching(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Started] =
    serve(config,true,None,identity,lines,watch)
  def startOver(config: Config,around: StartStores => StartStores,lines: String => IO[Unit]): Resource[IO,Started] =
    serve(config,true,None,around,lines,SearchEmbedding.Watch.production)
  def migrate(config: Config,authority: Option[RootAuthorityProvider]): IO[Unit] =
    serve(config,false,authority,identity,stderr,SearchEmbedding.Watch.production).use(_ => IO.unit)
  def binding(config: Config,files: RootDirectories): Resource[IO,RootBindingStore] =
    ClickHouseLeg.engine(database).map(engine => new ClickHouseStorage(engine,files.lease,config,Clock.systemUTC()).binding)
  def migration(config: Config): Resource[IO,RootMigrationStore] =
    ClickHouseLeg.engine(database).map(engine => new ClickHouseRootMigration(engine,database.endpoint))
  def observe: IO[RootOwnershipState] = ClickHouseRootBinding.observe(own,None)
  /** No table in the database: the engine's two are the store's schema, and nothing is stored without them. */
  def pristine: IO[Boolean] = IO.blocking(database.rows("SELECT count() AS tables FROM system.tables WHERE database = currentDatabase()").head.whole("tables") == 0)
  def contents: IO[AnyRef] = own.read { view =>
    val kinds = ManureKinds.All.filterNot(kind => Set(ManureKinds.Root,ManureKinds.Store,ManureKinds.Layout)(kind)) ++
      ponygirls.retrieval.clickhouse.ClickHouseRetrieval.Kinds
    kinds.map { kind =>
      val current = view.range(KeyRange(kind,"",None,Int.MaxValue,false))
      kind -> current.map(row => SecretCodec.sha256(row.toString))
    }
  }
  def manifests: IO[List[AdoptedManifest]] = own.read(ledger.history(_,ManifestLedger.MaxHistory))
  def adopt(manifest: EmbeddingManifest,source: ManifestSource): IO[Unit] = own.write(view => ledger.on(view).adopt(manifest,source,Instant.now())).void
  def client: Resource[IO,Unit] = ClickHouseLeg.engine(database).void
  def rebind(identity: Array[Byte]): IO[Unit] = own.write { view =>
    Require(view.get("manure.root","binding").nonEmpty,"fixture-unbound")
    view.put(Row("manure.root","binding",java.util.HexFormat.of().formatHex(identity),Columns.empty))
  }
  def unbind: IO[Unit] = own.write(_.delete("manure.root","binding"))
  def imported(record: ImportedDestination): IO[Unit] = own.write(_.put(Row("manure.root","destination",Json.obj("id" -> Json.fromString(record.id),
    "root" -> Json.fromString(record.root),"source" -> Json.fromString(record.source),"writesStarted" -> Json.fromBoolean(record.writesStarted)).noSpaces,Columns.empty)))
