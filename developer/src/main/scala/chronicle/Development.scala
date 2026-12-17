package chronicle

import cats.effect.{IO, Resource}
import chronicle.plugins.StoreModules
import distage.{Activation, Lifecycle, Module, ModuleDef}
import distage.StandardAxis.World
import io.circe.Json
import java.nio.file.{Files, Path}
import org.http4s.client.Client
import ponygirls.auth.Secrets
import ponygirls.dev.{LocalServer, LocalSettings}
import ponygirls.retrieval.{EmbeddingClient, EmbeddingTelemetry}
import ponygirls.runtime.JdbcLimits
import ponygirls.storage.Store
import scala.concurrent.duration.*

/** The developer process supplies only a private directory, a password and a loopback listener. The in-memory
  * archive still starts from a real declaration and the same account, socket and worker graph as `serve`. */
final class Development extends LocalServer {
  override def serve(settings: LocalSettings, ready: IO[Unit]): IO[Unit] = IO.defer {
    val lines = new java.util.concurrent.ConcurrentLinkedQueue[String]()
    val report: String => Unit = line => { lines.add(line); () }
    graph(settings, report).use { (config, module, activation) =>
      ChronicleInjector().produceGet[RuntimeServices](module, activation).toCats[IO].use { services =>
        Main.start(services.lifecycle, services.declaration, report, StoreUnits.Repeats.production) *>
          IO.defer(Main.listen(config, services, true, lines.toArray(Array.empty[String]).toList, IO.unit, _ => ready))
      }
    }
  }

  private[chronicle] def graph(settings: LocalSettings, report: String => Unit): Resource[IO, (Config, Module, Activation)] = configured(settings).map { config =>
    val identity = EmbeddingIdentity.declared(EmbeddingResolution.declared(config, None), report)
    // Even an accidental new dependency on the production model transport must not reach a network.
    val offline = Client[IO](_ => Resource.eval(IO.raiseError(DomainError("internal", "no model transport in development"))))
    val module = Main.servingGraph(StoreModules.production, config, offline, identity).overriddenBy(new ModuleDef {
      make[Http.WebRoot].fromValue(Http.WebRoot(None))
      make[EmbeddingClient].tagged(World.Mock).fromResource { (bound: EmbeddingIdentity) =>
        Lifecycle.makePair(settings.embeddings.flatMap(_.bind(bound.manifest, verified = true))
          .evalMap(_.client(config.indexing.embeddingRequests, 0, EmbeddingTelemetry.noop)).allocated)
      }
      make[DummyCalls].tagged(World.Mock)
      make[ProblemPassageAnnotator].tagged(World.Mock).from[DummyAnnotator]
      make[Embedder].tagged(World.Mock).from[DummyEmbedder]
      make[McpTestModel].tagged(World.Mock).from[DummyMcpModel]
    })
    val activation = Store.activation(Store.Memory) ++ SearchDoor.activation(config.search) ++ Activation(World -> World.Mock)
    (config, module, activation)
  }

  private def configured(settings: LocalSettings): Resource[IO, Config] =
    Resource.make(IO.blocking(Files.createTempFile(settings.home, "chronicle-", ".hash")))(path => IO.blocking(Files.delete(path)))
      .evalMap { hash => IO.blocking {
        Check(Secrets.canonical(settings.secret), "config", "invalid developer password")
        Check(settings.port > 0 && settings.port <= 65535, "config", "invalid developer port")
        val password = settings.secret.toCharArray
        try Files.writeString(hash, Password.hash(password)) finally java.util.Arrays.fill(password, '\u0000')
        val config = configuration(settings, hash)
        config.validate()
        config
      }}

  private def configuration(settings: LocalSettings, hash: Path): Config = {
    // Config retains JDBC and transport fields even for memory. No such credential is created or read.
    val absent = settings.home.resolve("unused").toString
    val endpoint = "http://127.0.0.1:1/unused"
    val limits = settings.embedding.limits
    val embedding = EmbeddingAccess(endpoint, absent, limits.deadline.toSeconds.toInt, 1048576).identified(settings.embedding.space)
    val annotation = ModelConfig(endpoint, "dummy-window", "v1", absent, 10, 1048576,
      AnnotationRequestPolicy("one-problem-per-window", 2048, Json.obj()))
    Config(settings.host, settings.port, settings.origin, secureCookies = false,
      jdbcUrl = "jdbc:postgresql://127.0.0.1:1/unused", databaseUser = "unused", databasePasswordFile = absent,
      users = List(UserConfig("developer", "developer", hash.toString, enabled = true, admin = false)),
      maxBodyBytes = 8388608, maxFiles = 16, maxFileBytes = 4194304, maxMessages = 10000, sessionTtlSeconds = 43200,
      annotation = annotation, embedding = embedding, allowInsecureHttp = false, staticTokens = Nil,
      indexing = IndexingCapacity.defaults, databaseLimits = JdbcLimits(1, 0, 1.second, 1.second, 1.millis, 1.second, 1.second, 1.second),
      accounts = None, maxRawReadBytes = 8388608, maxIndexingBudgetBytes = Config.defaultIndexingBudgetBytes,
      maxSmallJobBudgetBytes = None, search = SearchDoor.SharedIndex(30.seconds, SearchDoor.Scan.Exact))
  }
}
