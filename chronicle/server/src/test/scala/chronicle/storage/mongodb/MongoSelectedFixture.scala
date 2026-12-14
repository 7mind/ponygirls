package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import distage.*
import io.circe.Json
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[mongodb] object MongoSelectedFixture {
  val watch: EmbeddingIdentity.Watch = EmbeddingIdentity.Watch.production
  private val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val jdbc = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits")

  final class Ports(val auth: Auth, val authorization: RunAuthorization, val archive: SessionArchive, val reads: SessionReads,
      val worker: WorkerArchive, val collectors: CollectorProgressStore, val selected: MongoSelectedStore)

  private val graph: Module = StoreModules.production ++ new ModuleDef { make[Ports] }

  def config(): Config = {
    val port = ModelsMountCases.freePort()
    Fixtures.config().copy(listenPort = port, allowedOrigin = s"http://127.0.0.1:$port")
  }

  def prepare(fixture: MongoFixture, config: Config): Unit =
    Using.resource(ponygirls.mongodb.MongoStore.open(fixture.db.endpoint, ponygirls.mongodb.ServerSuite.Limits, "chronicle-test-prepare")) { store =>
      fixture.storage(store, config, Limits.production, UnitSeam.none)
        .start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    }

  // Roots belong to the owning server fixture, not to the worktree (whose ancestry need not be trusted).
  def directory[A](use: Path => A): A = {
    val root = Path.of(sys.env("PONYGIRLS_OWNED_MONGODB_ROOT"))
    val path = Files.createTempDirectory(root, "chronicle-selected-", privateDirectory)
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverseIterator.foreach(Files.delete(_)))
  }

  def disk(parent: Path, name: String): Path = Files.createDirectory(parent.resolve(name), privateDirectory)

  def file(path: Path, fixture: MongoFixture, config: Config, placement: Option[Path]): String = {
    val endpoint = fixture.db.endpoint
    val content = IdentityCases.json(config, IdentityCases.declared(config)).mapObject { fields =>
      val selected = jdbc.foldLeft(fields)((obj, name) => obj.remove(name))
        .add("storage", Json.fromString("mongodb"))
        .add("mongodb", Json.obj("url" -> Json.fromString(endpoint.uri), "database" -> Json.fromString(endpoint.database)))
        .add("search", Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(5000)))
      placement.fold(selected)(root => selected.add("files", Json.fromString("filesystem")).add("data_dir", Json.fromString(root.toString)))
    }
    Files.writeString(path, content.noSpaces).toString
  }

  def serve(path: String, inspect: Set[DIKey] => IO[Unit] = _ => IO.unit): Resource[IO, DarkStoreProcess.Running[Ports]] =
    DarkStoreProcess.serve[Ports](path, graph, workersEnabled = false, watch, inspect)

  def command(path: String, operation: StoreLaunch.Command, report: String => Unit): IO[Boolean] =
    DarkStoreProcess.command(path, graph, operation, watch, report)

  def prepared(config: Config)(run: Ports => IO[Unit]): Unit = MongoFixture { fixture => directory { dir =>
    prepare(fixture, config)
    val path = file(dir.resolve("store.json"), fixture, config, None)
    serve(path).use(process => run(process.root)).unsafeRunSync()
  }}

  /** The collector contract only requests this one port. Refuse accidental use as a general contract adapter. */
  object CollectorAdapter extends StoreAdapter {
    override val parts: Set[StorePart] = Set.empty
    private def unsupported: Nothing = throw new NotBuilt("non-collector selected contract fixture", None)
    def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = unsupported
    def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = unsupported
    def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = unsupported
    def store(config: Config)(run: ContractStore => Unit): Unit =
      prepared(config.copy(listenPort = 0))(ports => IO.blocking(run(new CollectorsOnly(ports))))

    private final class CollectorsOnly(ports: Ports) extends ContractStore {
      def collectors: CollectorProgressStore = ports.collectors
      def disable(user: String): Unit = ports.selected.storage.writing(Users.enable(_, user, false))
      private lazy val unsupportedStore: ContractStore = unsupported
      export unsupportedStore.{collectors as _, disable as _, *}
    }
  }
}
