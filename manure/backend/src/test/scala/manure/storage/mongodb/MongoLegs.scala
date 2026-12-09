package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.time.{Clock,Instant}
import manure.*
import manure.storage.*
import ponygirls.mongodb.{Doc,MongoStore,OwnedMongo,ServerSuite,Stored,TestDatabase,WriteUnit}
import ponygirls.retrieval.{AdoptedManifest,Adoption,EmbeddingManifest,EmbeddingService,ManifestLedger,ManifestSource}
import ponygirls.retrieval.mongodb.{MongoManifestLedger,MongoRetrieval}
import ponygirls.runtime.StartFailure.staged
import scala.jdk.CollectionConverters.*
import scala.util.Using

object MongoLeg extends StoreLeg:
  val name = "mongodb"
  val memory = false
  val offers: Set[LegOffer] = Set(LegOffer.Backend,LegOffer.Start)
  private val process = ProcessKinds.shared
  private val clock = Clock.systemUTC()
  private val quota = 21474836480L
  private val unusedJdbc = "jdbc:postgresql://127.0.0.1:1/unused"
  private val stderr: String => IO[Unit] = line => IO(System.err.println(line))
  private val laterParts = manure.plugins.StorageWiring.laterParts(System.err.println)

  private def temporary: Resource[IO,Path] = Resource.make(IO.blocking(Files.createTempDirectory("manure-mongodb-test-"))) { path => IO.blocking {
    Using.resource(Files.walk(path))(_.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)))
  }}
  private def database: Resource[IO,TestDatabase] = Resource.make(IO.blocking(new TestDatabase(OwnedMongo.required)))(db => IO.blocking(db.close()))
  private def open(db: TestDatabase): Resource[IO,MongoStore] = MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-test")
  private def base: Resource[IO,(Config,String,String,TestDatabase)] = for
    temp <- temporary
    db <- database
    token <- Resource.eval(IO(SecretCodec.token()))
    other <- Resource.eval(IO(SecretCodec.token()))
    unused <- Resource.eval(IO.blocking(BackendFixture.config(temp,unusedJdbc,token,other,quota)))
    config = unused.copy(database=unused.database.copy(jdbcUrl=db.endpoint.uri,user=""))
  yield (config,token,other,db)

  def resource: Resource[IO,BackendFixture] = for
    (config,token,other,db) <- base
    bridge <- Resource.eval(IO.blocking(PosixNative.shared(sys.env("MANURE_POSIX_LIBRARY"))))
    root <- Resource.make(IO.blocking(ConfinedDirectory.open(config.dataDir,bridge)))(r => IO.blocking(r.close()))
    lease <- Resource.make(IO.blocking(root.lease(process.lease)))(RootDirectories.close)
    store <- open(db)
    backend = new MongoBackend(store,lease)
    stores <- Resource.eval(IO.blocking(backend.stores(config)))
    gate <- Resource.eval(process.gate).map(new WatchedGate(_))
    auth = new Auth(config.users)
    now = new TestClock(1700000000.125)
    faults = new TestFaults
    payloads = new FilesystemPayloads(root,config.limits)
    artifacts = new Artifacts(stores.metadata,new GatedPayloads(payloads,gate),config.limits,now,auth,lease,gate,faults,laterParts)
    _ <- Resource.eval(new Accounts(stores.metadata,auth,laterParts).initialize() *> artifacts.initialize())
  yield BackendFixture(config,config.dataDir,root,lease,auth,auth.authenticate(token).get,auth.authenticate(other).get,now,faults,
    stores.metadata,artifacts,payloads,token,None,None,stores.search,backend)

  def deployment: Resource[IO,Deployment] = for
    (config,token,other,db) <- base
    own <- open(db)
  yield Deployment(config,token,other,new MongoDeployment(db,own))

  private final class MongoBackend(store: MongoStore,lease: RootLease) extends StoreBackend:
    private val opened = new java.util.concurrent.ConcurrentHashMap[Config,Stores]()
    def stores(config: Config): Stores = opened.computeIfAbsent(config,c => {
      val storage = new MongoStorage(store,lease,c,clock)
      val opening = c.embedding.map(_.identity) match
        case None => storage.search.opening(None)
        case Some(EmbeddingIdentity.Declared(space)) => storage.search.adopted().flatMap { saved =>
          val manifest = EmbeddingManifest(space,None)
          storage.search.opening(Some(IndexOpening(saved,Adoption.decide(saved,Right(manifest)),ManifestSource.Declared,Instant.now())))
        }
        case Some(EmbeddingIdentity.Reported(_)) => IO.raiseError(new IllegalArgumentException("the reported index is opened by a start"))
      (storage.binding.migrate() *> opening *> storage.binding.initialize(_ => ())).unsafeRunSync()
      Stores.counted(Stores(storage.metadata,storage.search))
    })
    def bootstrap(config: Config): IO[Unit] = IO.blocking(stores(config)).void
    def binding(config: Config): RootBindingStore = new MongoStorage(store,lease,config,clock).binding

  private[mongodb] final class MongoDeployment(db: TestDatabase,own: MongoStore) extends DeploymentStore:
    private val ledger = new MongoManifestLedger(MongoStorage.Namespace)
    private def service(config: Config,recover: Boolean,authority: Option[RootAuthorityProvider],around: StartStores => StartStores,
        lines: String => IO[Unit],watch: SearchEmbedding.Watch): Resource[IO,Started] = for
      files <- RootDirectories.resource(config,recover,process.lease)
      store <- open(db)
      models <- (if recover then config.embedding else None) match
        case None => Resource.pure[IO,Option[EmbeddingService]](None)
        case Some(settings) => SearchEmbedding.service(settings,watch,event => lines("manure " + event.line)).map(Some(_)).adaptError(staged("embedding"))
      embedding = new SearchEmbedding(models,config.embedding)
      gate <- Resource.eval(process.gate)
      storage = new MongoStorage(store,files.lease,config,clock)
      ports = around(StartStores(storage.metadata,storage.search,storage.binding))
      auth = new Auth(config.users,config.accounts)
      artifacts = new Artifacts(ports.metadata,new FilesystemPayloads(files.payload,config.limits),config.limits,SystemDomainClock,auth,files.lease,gate,NoFaults,laterParts)
      accounts = new Accounts(ports.metadata,auth,laterParts)
      search = new Search(ports.search,files.lease,config,auth,SystemDomainClock,new SearchProjection(config),embedding.client)
      decision <- Resource.eval(Main.startup(config,recover,authority,files,ports.binding,accounts,artifacts,ports.search,embedding,lines))
      _ <- embedding.bind(decision).adaptError(staged("embedding"))
    yield Started(artifacts,search,new SearchWorker(ports.search.indexing,embedding.client,config.embedding),ports.metadata,accounts,embedding)

    def start(config: Config,authority: Option[RootAuthorityProvider]): Resource[IO,Started] =
      service(config,true,authority,identity,stderr,SearchEmbedding.Watch.production)
    def watching(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Started] =
      service(config,true,None,identity,lines,watch)
    def startOver(config: Config,around: StartStores => StartStores,lines: String => IO[Unit]): Resource[IO,Started] =
      service(config,true,None,around,lines,SearchEmbedding.Watch.production)
    def migrate(config: Config,authority: Option[RootAuthorityProvider]): IO[Unit] =
      service(config,false,authority,identity,stderr,SearchEmbedding.Watch.production).use(_ => IO.unit)
    def binding(config: Config,files: RootDirectories): Resource[IO,RootBindingStore] = open(db).map(store => new MongoStorage(store,files.lease,config,clock).binding)
    def migration(config: Config): Resource[IO,RootMigrationStore] = open(db).map(store => new MongoRootMigration(store,db.endpoint))
    def observe: IO[RootOwnershipState] = IO.blocking(own.read(view => RootDocuments.observe(view,view.in(Collections.Root).get(Collections.Receipt))))
    def pristine: IO[Boolean] = IO.blocking(!own.direct.prepared)
    def contents: IO[AnyRef] = IO.blocking {
      import MetadataDocuments.*
      Vector(Artifacts,Receipts,OneTime,Content,Passwords,Snapshots,EditingRows,Values,Edits).map { docs =>
        docs.collection -> db.rows(docs.collection).map(row => SecretCodec.sha256(Exact.utf8(row.toJson)))
      }
    }
    def manifests: IO[List[AdoptedManifest]] = IO.blocking(own.read(view => ledger.history(view,ManifestLedger.MaxHistory)))
    def adopt(manifest: EmbeddingManifest,source: ManifestSource): IO[Unit] = IO.blocking(own.write(view => ledger.on(view).adopt(manifest,source,Instant.now()))).void
    def client: Resource[IO,Unit] = Resource.eval(IO.raiseError(new IllegalStateException("MongoDB root migration uses a write fence, not a client sample")))
    private def arrange(work: WriteUnit => Unit): IO[Unit] = IO.blocking {
      own.direct.prepare()
      own.direct.ensure(Collections.Root,Nil)
      own.write(work)
    }
    def rebind(identity: Array[Byte]): IO[Unit] = arrange { view =>
      Require(view.in(Collections.Root).get(Collections.Binding).nonEmpty,"fixture-unbound")
      RootDocuments.put(view,RootDocuments.binding(identity))
    }
    def unbind: IO[Unit] = arrange { view =>
      view.admit(1,1)
      view.in(Collections.Root).delete(Collections.Binding)
    }
    def imported(record: ImportedDestination): IO[Unit] = arrange { view =>
      RootDocuments.put(view,Doc("_id" -> Doc.text("destination"),"id" -> Doc.text(record.id),"root" -> Doc.text(record.root),
        "source" -> Doc.text(record.source),"writesStarted" -> Doc.flag(record.writesStarted)))
    }
    def jobs: IO[Vector[(String,String,Long,String)]] = IO.blocking {
      db.rows(MongoRetrieval.Sources).collect {
        case row if !row.get("job").isNull =>
          val held = Stored(MongoRetrieval.Sources,row).nested("job")
          val state = held.text("state") match
            case "queued" => "Queued"
            case "running" => "Running"
            case "complete" => "Complete"
            case "superseded" => "Superseded"
            case _ => throw new IllegalStateException("unknown job state")
          (held.text("id"),held.text("profile"),held.long("epoch"),state)
      }
    }

final class ArtifactsMongoSuite extends ArtifactsContract(MongoLeg)
final class CatalogueMongoSuite extends CatalogueContract(MongoLeg)
final class ValuesMongoSuite extends ValuesContract(MongoLeg)
final class ValuesHttpMongoSuite extends ValuesHttpContract(MongoLeg)
final class AccountsMongoSuite extends AccountsContract(MongoLeg)
final class AccountHttpMongoSuite extends AccountHttpContract(MongoLeg)
final class HttpMongoSuite extends HttpContract(MongoLeg)
final class SearchMongoSuite extends SearchContract(MongoLeg)
final class IndexingPreferenceSearchMongoSuite extends IndexingPreferenceSearchContract(MongoLeg)
final class EmbeddingIdentityMongoSuite extends EmbeddingIdentityContract(MongoLeg):
  protected def jobs(sc: Scene): IO[Option[Vector[(String,String,Long,String)]]] = sc.deployment.store match
    case store: MongoLeg.MongoDeployment => store.jobs.map(Some(_))
    case _ => IO.raiseError(new IllegalStateException("not a MongoDB fixture"))
final class RuntimeMongoSuite extends RuntimeContract(MongoLeg)
final class RootBindingMongoSuite extends RootBindingContract(MongoLeg)
final class RootBindingPolicyMongoSuite extends RootBindingPolicyContract(MongoLeg)
final class RootMigrationMongoSuite extends RootMigrationContract(MongoLeg):
  test("commands use the write fence: a committed pending receipt blocks stale metadata writers") {
    MongoLeg.deployment.use { deployment =>
      deployment.start(deployment.config).use { service =>
        deployment.store.migration(deployment.config).use { migration => for
          held <- migration.snapshot(identity)
          legacy <- IO(held.binding.asInstanceOf[PhysicalRootBinding])
          witness = RootVolumeWitness(RootVolume("storage.example.test","owned-mongo-fixture"),"pod","claim","volume",deployment.config.dataDir)
          plan = RootMigrationPlan(held.database,deployment.config.dataDir,None,legacy,legacy,witness,None,None,
            Vector.fill(RootMarker.Bytes)(0.toByte),"owned MongoDB fence test")
          _ <- migration.exclusive(_.begin(plan))
          result <- service.metadata.transaction(_ => fail("the stale writer must not run")).attempt
          _ <- IO(assert(result.left.toOption.exists(_.isInstanceOf[RootBindingChanged])))
        yield () }
      }
    }.unsafeRunSync()
  }
