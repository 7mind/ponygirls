package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.{Files,Path}
import java.time.{Clock,Instant}
import manure.*
import manure.storage.*
import ponygirls.mongodb.{Doc,MongoLimits,MongoStore,OwnedMongo,ServerSuite,Stored,TestDatabase,WriteUnit}
import ponygirls.retrieval.{AdoptedManifest,Adoption,EmbeddingManifest,EmbeddingService,ManifestLedger,ManifestSource}
import ponygirls.retrieval.mongodb.{MongoManifestLedger,MongoRetrieval}
import ponygirls.runtime.StartFailure.staged
import scala.jdk.CollectionConverters.*
import scala.util.Using

object MongoLeg extends StoreLeg:
  val name = "mongodb"
  val memory = false
  val offers: Set[LegOffer] = Set(LegOffer.Backend,LegOffer.Start)
  override def expectedMigrationAddress(config: Config): (String,String) = (OwnedMongo.required.uri,"")
  private val process = ProcessKinds.shared
  private val clock = Clock.systemUTC()
  private val quota = 21474836480L
  private val unusedJdbc = "jdbc:postgresql://127.0.0.1:1/unused"
  private val stderr: String => IO[Unit] = line => IO(System.err.println(line))
  private val laterParts = manure.plugins.StorageWiring.laterParts(System.err.println)

  private[mongodb] def temporary: Resource[IO,Path] = Resource.make(IO.blocking(Files.createTempDirectory("manure-mongodb-test-"))) { path => IO.blocking {
    Using.resource(Files.walk(path))(_.iterator().asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)))
  }}
  private def database: Resource[IO,TestDatabase] = Resource.make(IO.blocking(new TestDatabase(OwnedMongo.required)))(db => IO.blocking(db.close()))
  private def open(db: TestDatabase): Resource[IO,MongoStore] = MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-test")
  private def base: Resource[IO,(Config,String,String,TestDatabase)] = for
    temp <- temporary
    db <- database
    token <- Resource.eval(IO(SecretCodec.token()))
    other <- Resource.eval(IO(SecretCodec.token()))
    config <- Resource.eval(IO.blocking(BackendFixture.config(temp,unusedJdbc,token,other,quota)))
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

  def deployment: Resource[IO,Deployment] = deployment(ServerSuite.Limits,MongoStorage.FinishDocumentReserve)

  private[mongodb] def deployment(limits: MongoLimits,finishDocumentReserve: Int): Resource[IO,Deployment] = for
    (config,token,other,db) <- base
    own <- MongoStore.resource(db.endpoint,limits,"manure-test")
  yield Deployment(config,token,other,new MongoDeployment(db,own,finishDocumentReserve))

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

  private[mongodb] final class MongoDeployment(db: TestDatabase,own: MongoStore,finishDocumentReserve: Int) extends DeploymentStore:
    private val ledger = new MongoManifestLedger(MongoStorage.Namespace)
    private def open(db: TestDatabase): Resource[IO,MongoStore] = MongoStore.resource(db.endpoint,own.limits,"manure-test")
    private def service(config: Config,recover: Boolean,authority: Option[RootAuthorityProvider],around: StartStores => StartStores,
        lines: String => IO[Unit],watch: SearchEmbedding.Watch): Resource[IO,Started] = for
      files <- RootDirectories.resource(config,recover,process.lease)
      store <- open(db)
      settings = Option.when(recover)(config.embedding).flatten
      models <- settings match
        case None => Resource.pure[IO,Option[EmbeddingService]](None)
        case Some(settings) => SearchEmbedding.service(settings,watch,event => lines("manure " + event.line)).map(Some(_)).adaptError(staged("embedding"))
      embedding = new SearchEmbedding(models,config.embedding)
      gate <- Resource.eval(process.gate)
      storage = new MongoStorage(store,files.lease,config,clock,finishDocumentReserve)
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
    def binding(config: Config,files: RootDirectories): Resource[IO,RootBindingStore] = open(db).map(store => new MongoStorage(store,files.lease,config,clock,finishDocumentReserve).binding)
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
final class RootMigrationMongoSuite extends RootMigrationContract(MongoLeg)

final class UploadRestartMongoSuite extends UploadRestartContract(MongoLeg,true):
  private val DocumentLimit = 16
  private val FinishReserve = 8
  override protected def deployment: Resource[IO,Deployment] =
    MongoLeg.deployment(ServerSuite.Limits.copy(unitDocuments=DocumentLimit),FinishReserve)

  test("an already oversized upload is left unchanged by finish and startup recovery and can be deleted") {
    deployment.use { d =>
      val whole = new Array[Byte](ChunkCount * ChunkBytes)
      val identity = new Auth(d.config.users).authenticate(d.ownerToken).get
      val path = "payload"
      val config = d.config.copy(limits=d.config.limits.copy(chunkBytes=4*ChunkBytes,
        maxArtifactBytes=whole.length,maxFileBytes=whole.length,maxFilesPerArtifact=1))
      val upload = InitUpload("legacy",ArtifactKind.File,Visibility.Internal,Vector(ManifestEntry(path,false,whole.length,SecretCodec.sha256(whole))),None,Vector.empty,None,None)
      def verifyRefusal(server: Started,a: Artifact): IO[Unit] = for
        refused <- server.artifacts.finish(identity,a.id).attempt
        _ <- IO(assertEquals(refused.left.toOption,Some(DomainError(Artifacts.RestartUploadRequired))))
        held <- server.metadata.read(tx => (tx.artifact(a.id),tx.receipts(a.id,path).size))
        _ <- IO(assertEquals(held,(Some(a),ChunkCount)))
      yield ()
      for
        publishing <- d.start(config).use { server => for
          a <- server.artifacts.init(identity,upload).map(_.artifact)
          _ <- IO.blocking(Files.write(config.dataDir.resolve(s"staging/${a.id}/tree/$path"),whole))
          sha = SecretCodec.sha256(whole.take(ChunkBytes))
          _ <- (0 until ChunkCount).toList.traverse_(i => server.metadata.transaction(
            _.putReceipt(Receipt(a.id,path,i.toLong*ChunkBytes,ChunkBytes,sha))))
          _ <- verifyRefusal(server,a)
          publishing = a.copy(state=UploadState.Publishing)
          _ <- server.metadata.transaction(_.put(publishing))
        yield publishing }
        _ <- d.start(config).use { server => for
          _ <- verifyRefusal(server,publishing)
          _ <- IO.blocking {
            assert(Files.exists(config.dataDir.resolve(s"staging/${publishing.id}/tree/$path")))
            assert(!Files.exists(config.dataDir.resolve(s"live/${publishing.id}")))
          }
          _ <- server.artifacts.delete(identity,publishing.id)
          held <- server.metadata.read(tx => (tx.artifact(publishing.id),tx.receipts(publishing.id,path)))
          _ <- IO {
            assertEquals(held,(None,Vector.empty[Receipt]))
            assert(!Files.exists(config.dataDir.resolve(s"staging/${publishing.id}")))
          }
        yield () }
      yield ()
    }.unsafeRunSync()
  }

  test("a mixed grid is refused before writing when retained receipts and missing chunks exceed capacity") {
    deployment.use { d =>
      val whole = Array.fill(7 * ChunkBytes)(1.toByte)
      val identity = new Auth(d.config.users).authenticate(d.ownerToken).get
      val path = "mixed"
      val original = d.config.copy(limits=d.config.limits.copy(chunkBytes=ChunkBytes,
        maxArtifactBytes=whole.length,maxFileBytes=whole.length,maxFilesPerArtifact=1))
      val resumed = original.copy(limits=original.limits.copy(chunkBytes=ChunkBytes+1))
      val upload = InitUpload("mixed",ArtifactKind.File,Visibility.Internal,Vector(ManifestEntry(path,false,whole.length,SecretCodec.sha256(whole))),None,Vector.empty,None,None)
      val before = whole.take(ChunkBytes)
      val after = whole.take(resumed.limits.chunkBytes)
      for
        a <- d.start(original).use { server => for
          a <- server.artifacts.init(identity,upload).map(_.artifact)
          _ <- List(1,3,5).traverse_(i => server.artifacts.putChunk(identity,a.id,path,i.toLong*ChunkBytes,before,SecretCodec.sha256(before)))
        yield a }
        _ <- d.start(resumed).use { server =>
          val staged = resumed.dataDir.resolve(s"staging/${a.id}/tree/$path")
          for
            prior <- IO.blocking(Files.readAllBytes(staged).toVector)
            before <- server.metadata.read(tx => (tx.artifact(a.id),tx.receipts(a.id,path)))
            status <- server.artifacts.status(identity,a.id).attempt
            put <- server.artifacts.putChunk(identity,a.id,path,0L,after,SecretCodec.sha256(after)).attempt
            after <- server.metadata.read(tx => (tx.artifact(a.id),tx.receipts(a.id,path)))
            _ <- IO.blocking {
              assertEquals(before._2.size,3)
              assertEquals(status.left.toOption,Some(DomainError(Artifacts.RestartUploadRequired)))
              assertEquals(put.left.toOption,Some(DomainError(Artifacts.RestartUploadRequired)))
              assertEquals(after,before)
              assertEquals(Files.readAllBytes(staged).toVector,prior)
            }
          yield ()
        }
      yield ()
    }.unsafeRunSync()
  }

  test("a complete staged file with only an EOF receipt does not prevent resuming the other file") {
    deployment.use { d =>
      val whole = Array.fill(ChunkCount * ChunkBytes + 1)(1.toByte)
      val tail = whole.takeRight(1)
      val sha = SecretCodec.sha256(tail)
      val identity = new Auth(d.config.users).authenticate(d.ownerToken).get
      val original = d.config.copy(limits=d.config.limits.copy(chunkBytes=4*ChunkBytes,
        maxArtifactBytes=whole.length+1,maxFileBytes=whole.length,maxFilesPerArtifact=2))
      val resumed = original.copy(limits=original.limits.copy(chunkBytes=ChunkBytes,maxArtifactBytes=2,maxFileBytes=1))
      val upload = InitUpload("complete file",ArtifactKind.Directory,Visibility.Internal,Vector(
        ManifestEntry("large",false,whole.length,SecretCodec.sha256(whole)),ManifestEntry("small",false,1,sha)),None,Vector.empty,None,None)
      for
        a <- d.start(original).use { server => for
          a <- server.artifacts.init(identity,upload).map(_.artifact)
          _ <- whole.grouped(original.limits.chunkBytes).zipWithIndex.toList.traverse_ { (bytes,i) =>
            server.artifacts.putChunk(identity,a.id,"large",i.toLong*original.limits.chunkBytes,bytes,SecretCodec.sha256(bytes))
          }
        yield a }
        _ <- d.start(resumed).use { server => for
          retained <- server.metadata.read(_.receipts(a.id,"large"))
          _ <- IO(assertEquals(retained.map(_.length),Vector(1L)))
          status <- server.artifacts.status(identity,a.id)
          _ <- IO(assertEquals(status.files.map(p => p.path -> p.receivedBytes),Vector("large" -> whole.length.toLong,"small" -> 0L)))
          _ <- server.artifacts.putChunk(identity,a.id,"small",0L,tail,sha)
          ready <- server.artifacts.finish(identity,a.id)
          _ <- IO(assertEquals(ready.state,UploadState.Ready))
        yield () }
      yield ()
    }.unsafeRunSync()
  }
