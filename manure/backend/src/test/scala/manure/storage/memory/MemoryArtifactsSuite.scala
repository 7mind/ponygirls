package manure.storage.memory

import cats.effect.{IO,Resource}
import cats.effect.std.Semaphore
import cats.syntax.all.*
import distage.*
import io.circe.Json
import java.nio.file.Files
import manure.*
import manure.plugins.{ManurePlugin,StoreModules}
import manure.storage.RootLease
import ponygirls.runtime.{CatsIOInjector,CheckedIO}
import ponygirls.storage.{Files as PayloadFiles,Store}
import scala.util.Using

/** Volatile metadata and payloads from the serving graph. Only config and the real Auth reader's
  * credentials use temporary files; there is no payload directory, native bridge or database. */
private[manure] object MemoryArtifactsFixture extends StoreFixtures[ArtifactsFixture]:
  def resource: Resource[IO,ArtifactsFixture] = resource(None)
  def chooseMemory: Option[MemoryChoices => Resource[IO,ArtifactsFixture]] = Some(choices => resource(Some(choices)))

  private final class Tokens(val owner: String,val other: String)
  private final class Fixture(val config: Config,val lease: RootLease,val auth: Auth,tokens: Tokens,
    val clock: TestClock,val faults: TestFaults,val metadata: Metadata,val artifacts: Artifacts,
    val catalogue: Catalogue[CheckedIO],val payloads: Payloads,val search: SearchStore,binding: RootBindingStore,accounts: Accounts) extends ArtifactsFixture:
    val identity = auth.authenticate(tokens.owner).get
    val other = auth.authenticate(tokens.other).get
    def initialize(): IO[Int] = binding.migrate() *> search.opening(None) *> binding.initialize(_ => ()) *>
      accounts.initialize() *> artifacts.initialize()

  private def resource(choices: Option[MemoryChoices]): Resource[IO,ArtifactsFixture] = for
    work <- BackendFixture.temporary
    tokens <- Resource.eval(IO(new Tokens(SecretCodec.token(),SecretCodec.token())))
    config <- Resource.eval(IO.blocking {
      val json = Json.obj("storage" -> Json.fromString("memory"),"files" -> Json.fromString("store"),
        "api_origin" -> Json.fromString("http://127.0.0.1:0"),"loopback_dev" -> Json.True,"content_mode" -> Json.fromString("path"),
        "users" -> BackendFixture.users(work,tokens.owner,tokens.other))
      Config.load(Files.writeString(work.resolve("config.json"),json.noSpaces))
    })
    selected = Store.activation(Store.Memory) ++ PayloadFiles.activation(config.files)
    files <- Resource.eval(StoreModules.storeFiles(config,selected))
    lease <- files.lease
    graph = new ModuleDef {
      include(ManurePlugin)
      include(files.bindings)
    }.overriddenBy(new ModuleDef {
      make[Config].fromValue(config)
      make[RootLease].fromValue(lease)
      make[Semaphore[IO]].fromEffect(() => Semaphore[IO](1L))
      make[ponygirls.auth.CredentialGate].fromEffect(() => ponygirls.auth.CredentialGate.resource.use(IO.pure))
      make[ponygirls.auth.sso.SignInProviders[CheckedIO]].fromValue(AccountFixture.noProviders)
      make[Tokens].fromValue(tokens)
      make[TestClock].from(() => new TestClock(1700000000.125))
      make[DomainClock].using[TestClock]
      make[TestFaults]
      make[Faults].using[TestFaults]
      choices.foreach(choice => make[MemoryStore].tagged(Store.Memory).from(() => new MemoryStore(choice)))
      make[Fixture]
    })
    f <- CatsIOInjector().produceGet[Fixture](graph,selected).toCats[IO]
    _ <- Resource.eval(f.initialize())
  yield f

final class MemoryStoreCatalogueSuite extends PortableCatalogueContract[ArtifactsFixture](Store.Memory,PayloadFiles.InStore,_ => None)

final class MemoryArtifactsSuite extends PortableArtifactsContract[ArtifactsFixture](Store.Memory,PayloadFiles.InStore):
  // The in-process promotion is atomic: no filesystem interruption points inside it.
  protected def publishWindows: List[String] = Nil
  protected def live(f: ArtifactsFixture,a: Artifact): Boolean = f.payloads.structureComplete(a,true)
  protected def anyPayload(f: ArtifactsFixture,a: Artifact): Boolean = live(f,a) || f.payloads.structureComplete(a,false)
  protected def plantOrphan(f: ArtifactsFixture,a: Artifact): Unit =
    val upload = a.copy(state=UploadState.Uploading)
    f.payloads.stage(upload)
    f.payloads.write(upload,"資料/file.txt",0,bytes)
    f.payloads.publish(upload.copy(state=UploadState.Publishing),NoFaults.apply)
    assert(live(f,a))
  protected def corrupt(f: ArtifactsFixture,a: Artifact,data: Array[Byte]): Unit =
    f.payloads.write(a,"資料/file.txt",0,data)
    f.payloads.truncateTo(a,"資料/file.txt",data.length)
    assert(!f.payloads.complete(a,false))
  protected def assertStaged(f: ArtifactsFixture,a: Artifact): Unit = assert(f.payloads.complete(a,false))
  protected def emptyTopology(f: ArtifactsFixture,a: Artifact): (Boolean,Long) =
    (live(f,a),Using.resource(f.payloads.open(a,"zero"))(_.size()))
