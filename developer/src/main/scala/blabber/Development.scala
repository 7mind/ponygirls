package blabber

import blabber.auth.{AuthConfig, BlabberAuth}
import blabber.domain.{Limits, LiveLimits}
import blabber.retrieval.ProjectionPolicy
import cats.effect.IO
import ponygirls.auth.{IndexingPolicy, Secrets}
import ponygirls.auth.boundary.{DeclaredTokenConfig, DeclaredUserConfig, ImperativeAccountsConfig}
import ponygirls.dev.{LocalServer, LocalSettings}
import ponygirls.retrieval.EmbeddingTransport
import scala.concurrent.duration.*

/** A private, memory-only instance of the Blabber API. The launcher owns the directory and shutdown. */
final class Development extends LocalServer {
  override def serve(settings: LocalSettings, ready: IO[Unit]): IO[Unit] = IO.defer {
    val path = settings.home.resolve("blabber.sha256").toString
    val config = configuration(settings, path)
    require(config.store == StoreConfig.Memory && config.listenHost == "127.0.0.1" &&
      config.auth.users.forall(u => u.login.isEmpty && u.passwordHashFile.isEmpty) &&
      !config.auth.accounts.enabled && config.auth.accounts.keyFile.isEmpty, "invalid developer configuration")
    settings.digests(path).use { digests =>
      val reload = IO(BlabberAuth.withDigests(config.auth, digests))
      reload.flatMap { auth =>
        Main.withLayout(config, auth, serving = true) { (published, store, laid) =>
          Main.serve(config, reload, auth, published, pages = None, opened = laid.openedDeclared(settings.embeddings),
            fault = store.fault, collection = IO.never, address = Main.listener(config), ready = ready)
        }
      }
    }
  }

  private def configuration(settings: LocalSettings, path: String): Config = {
    require(settings.port > 0 && settings.port <= 65535, "invalid Blabber port")
    require(Secrets.canonical(settings.secret), "invalid Blabber bearer")
    val user = DeclaredUserConfig("developer", "agent", "Developer", Vector(DeclaredTokenConfig("default", path)),
      login = None, passwordHashFile = None, enabled = true, admin = false)
    val accounts = ImperativeAccountsConfig(enabled = false, keyFile = None, signupEnabled = false, requireApproval = true,
      maxUsers = 1, enrollmentEnabled = false, enrollmentTtlSeconds = 86400, issuer = None, reservedUsernames = Vector.empty)
    val auth = AuthConfig(Vector(user), Vector.empty, cookieSecure = true, allowedHosts = Vector(settings.host),
      allowedOrigins = Vector(settings.origin), insecureHttpOrigins = Vector(settings.origin), accounts = accounts)

    // Only the declared identity and bounds are used. No model credential is created or HTTP provider acquired.
    val bounds = settings.embedding.limits
    val endpoint = EmbeddingTransport(settings.origin, settings.home.resolve("unused-model-credential").toString,
      bounds.deadline, 1048576, bounds.maxBatch, bounds.maxInputBytes, bounds.maxRequestBytes).endpoint(settings.embedding.space)
    val policy = ProjectionPolicy(8192)
    Config.fits(endpoint, policy, bounds.maxBatch)
    val retrieval = RetrievalConfig(policy, Some(EmbeddingConfig.Declared(endpoint)), maxConcurrent = 2, maxQueued = 8,
      batchSize = bounds.maxBatch, leaseSeconds = 120, pollInterval = 500.millis)
    val limits = Limits(bodyBytes = 8192, recipients = 16, participantsPerRoom = 64, postsPerMinute = 20,
      duplicateWindow = 1.minute, pullMaxWait = 25.seconds, pullMaxLimit = 50, historyMaxLimit = 100)
    val live = LiveLimits(socketsPerAccount = 32, socketsPerSession = 8, frameBytes = 1024, queuedFrames = 64, queuedBytes = 65536)
    Config(settings.host, settings.port, maxConnections = 128, webRoot = None, store = StoreConfig.Memory,
      postgresql = None, clickhouse = None, mongodb = None, auth = auth, authReload = 1.second, limits = limits, live = live,
      presenceWindow = 1.minute, retention = RetentionConfig(30, 1.hour), administrators = AdministratorsConfig(othersDirect = false),
      indexing = IndexingPolicy(defaultEnabled = true, allowOptIn = false, allowOptOut = false), retrieval = retrieval)
  }
}
