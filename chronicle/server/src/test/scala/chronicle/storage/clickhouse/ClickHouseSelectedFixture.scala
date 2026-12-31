package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.plugins.{StoreLaunch, StoreModules}
import distage.{DIKey, Module, ModuleDef}
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.UUID
import org.http4s.{Header, Method, Request, Status, Uri}
import org.http4s.client.Client
import org.typelevel.ci.CIString
import ponygirls.clickhouse.{ClickHouseEngine, Endpoint, EngineConfig, TestDatabase}
import ponygirls.retrieval.EmbeddingManifest
import ponygirls.storage.Store
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[clickhouse] final class ClickHouseSelectedFixture(val selected: ClickHouseSelectedStore, val auth: Auth,
    val archive: SessionArchive, val reads: SessionReads, val worker: WorkerArchive, val search: SearchIndex,
    val archiveIndex: ArchiveIndex, val authorization: RunAuthorization) {
  // Use native hooks only for test mutations the authorization contract places beside its resolved ports.
  def authorizationFixture: (ClickHouseStore, Auth, SessionArchive, RunAuthorization) = {
    val native = selected.native
    (new ClickHouseStore(ClickHouseFixture.config, native, () => native), auth, archive, authorization)
  }
  def publishEmpty(owner: String): Boolean = {
    val work = worker.archive
    val claim = work.claim(work.knownProfiles, ClaimScope.Owner(owner), 300).get
    work.publishProblems(claim, ProblemsPublication.rows(TestPublications.from(claim, Nil)))
  }
}

private[clickhouse] object ClickHouseSelectedFixture extends munit.Assertions {
  type Running = DarkStoreProcess.Running[ClickHouseSelectedFixture]
  private val graph: Module = StoreModules.production ++ new ModuleDef { make[ClickHouseSelectedFixture] }
  private val watch = EmbeddingIdentity.Watch.production
  private val Verify = StoreLaunch.Command("search-verify", List("pieces"))
  val Origin = "http://127.0.0.1"

  def settings(config: Config): Config = config.copy(listenPort = 0, allowedOrigin = Origin, jdbcUrl = "jdbc:poison:unused")

  private def directory[A](parent: Path)(use: Path => A): A = {
    val dir = Files.createTempDirectory(parent, "sel3-owned-")
    try use(dir) finally Using.resource(Files.walk(dir))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }

  /** Application data, under the owned server's private root. A checkout can have group-writable ancestors. */
  def filesRoot[A](db: TestDatabase)(use: Path => A): A = directory(db.server.control.getParent)(use)

  private def scratch: Path = {
    // sbt forks from the Chronicle project, not the worktree root.
    val root = Iterator.iterate(Path.of("").toAbsolutePath)(_.getParent).takeWhile(_ != null)
      .find(path => Files.isRegularFile(path.resolve("build.sbt"))).getOrElse(fail("repository root not found"))
    Files.createDirectories(root.resolve(".local"))
  }

  def file[A](config: Config, endpoint: Endpoint, disk: Option[Path])(use: String => A): A = directory(scratch) { dir =>
    val section = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database),
      "user" -> Json.fromString(endpoint.user))
    val secret = endpoint.passwordFile.fold(section)(path => section.mapObject(_.add("passwordFile", Json.fromString(path.toString))))
    val shared = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromLong(ArchiveSearchPolicy.statementDeadlineMillis))
    val input = IdentityCases.json(config, IdentityCases.declared(config)).mapObject { fields =>
      val selected = fields.add("storage", Json.fromString("clickhouse")).add("clickhouse", secret).add("search", shared)
      disk.fold(selected)(root => selected.add("files", Json.fromString("filesystem")).add("data_dir", Json.fromString(root.toString)))
    }
    val path = Files.writeString(dir.resolve("chronicle.json"), input.noSpaces)
    use(path.toString)
  }

  /** Only physical tables: start must still initialize both search rules, layout, directory, targets and queue. */
  def prepare(config: Config, endpoint: Endpoint): Unit = {
    val settings = EngineConfig.production(endpoint)
    ClickHouseEngine.resource(settings).use { engine =>
      val catalog = IndexProfileCatalog.current(config)
      val archive = ClickHouseStorage.withHeadWrites(engine, config, catalog, global, StorageLimits.of(settings), UnitSeam.none, None, () => ())
      engine.createTables(ChronicleTables.all(catalog.profiles.map(_.embedding.dimensions)) ++ archive.searchUnits.get.tables)
    }.unsafeRunSync()
  }

  def serve(path: String, inspect: Set[DIKey] => IO[Unit]): Resource[IO, Running] =
    DarkStoreProcess.serve[ClickHouseSelectedFixture](path, graph, workersEnabled = false, watch, inspect)

  def serve(path: String): Resource[IO, Running] = serve(path, _ => IO.unit)

  def verify(path: String, print: String => Unit): IO[Boolean] = DarkStoreProcess.command(path, graph, Verify, watch, print)

  def started(path: String): Resource[IO, StoreLaunch.Started[?]] = Resource.eval(IO.blocking(DarkStoreProcess.read(path))).flatMap { parsed =>
    StoreModules.launch(parsed, StoreModules.production, Store.activation(parsed.storage)).flatMap { launch =>
      Resource.eval(launch.waited.use(identity)).flatMap { observed =>
        val config = parsed.embedding match {
          case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
          case _: EmbeddingBlock.Reported => fail("the fault fixture requires declared identity")
        }
        val resolution = EmbeddingResolution.declared(config, observed.saved)
        observed.resolve(resolution).serving(config, EmbeddingIdentity.declared(resolution, _ => ())).start
      }
    }
  }

  def withRunning(config: Config)(use: Running => IO[Unit]): Unit = ClickHouseFixture { fixture =>
    val deployed = settings(config)
    prepare(deployed, fixture.db.endpoint)
    file(deployed, fixture.db.endpoint, None)(path => serve(path).use(use).unsafeRunSync())
  }

  final class Listener(running: Running, client: Client[IO]) {
    def request(method: Method, path: String, body: Option[Json], fields: (String, String)*): IO[(Status, String, String)] = {
      val uri = Uri.unsafeFromString(s"http://127.0.0.1:${running.address.getPort}$path")
      // This client spans restarts; don't retain an idle connection to a listener we're about to release.
      val headers = List("Origin" -> Origin, "Host" -> "127.0.0.1", "Content-Type" -> "application/json", "Connection" -> "close") ++ fields
      val request = Request[IO](method, uri)
      val sent: List[Header.ToRaw] = headers.map { (key,value) => Header.Raw(CIString(key),value) }
      val call = if(chronicle.UebaClient.domain(path)) chronicle.UebaClient.request(request.putHeaders(sent*),body.fold("")(_.noSpaces))
        else body.fold(request)(json => request.withEntity(json.noSpaces)).putHeaders(sent*)
      client.run(call).use { response =>
        chronicle.UebaClient.read(call,response).map(text => (response.status, text,
          response.headers.get(CIString("Set-Cookie")).fold("")(_.head.value.takeWhile(_ != ';'))))
      }
    }

    def login(): IO[String] = request(Method.POST, "/api/login", Some(Wire.encode(LoginRequest.codecJson, LoginRequest("a", "synthetic"))))
      .map { (status, body, cookie) => assertEquals(status, Status.Ok, body); assert(cookie.nonEmpty); cookie }

    def token(cookie: String): IO[String] = IO.blocking {
      val auth = running.root.auth
      val result = auth.mutate(auth.browser(cookie.drop(cookie.indexOf('=') + 1)), ClientEnvelope(UUID.randomUUID(),
        Operation.MintToken("fixture ingest and read", List(Scope.Ingest, Scope.Read))))
      result match {
        case Result.Token(token) => token.secret.get
        case other => fail(s"unexpected token response ${other.getClass.getName}")
      }
    }

    def post(path: String, body: Option[Json], token: String): IO[Json] = request(Method.POST, path, body, "Authorization" -> s"Bearer $token")
      .map { (status, content, _) => assertEquals(status, Status.Ok, content); Wire.parse(content) }

    def raw(receipt: IngestReceipt, cookie: String): IO[String] = request(Method.GET, s"/api/raw/${receipt.sessionId}/${receipt.revision}/0", None, "Cookie" -> cookie)
      .map { (status, body, _) => assertEquals(status, Status.Ok, body); body }
  }
}
