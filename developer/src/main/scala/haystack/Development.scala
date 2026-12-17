package haystack

import cats.effect.IO
import haystack.auth.{AuthConfig, TokenConfig, Tokens, UserConfig}
import haystack.retrieval.ProjectionPolicy
import java.nio.file.{Files, StandardOpenOption}
import ponygirls.auth.IndexingPolicy
import ponygirls.dev.{LocalServer, LocalSettings}
import ponygirls.retrieval.EmbeddingTransport

/** API-only Haystack. The launcher owns the private directory and supplies the declared in-process model. */
final class Development extends LocalServer {
  override def serve(settings: LocalSettings, ready: IO[Unit]): IO[Unit] = IO.blocking {
    val digest = settings.home.resolve("haystack.sha256")
    Files.writeString(digest, Tokens.hash(settings.secret), StandardOpenOption.CREATE_NEW)
    val developer = UserConfig("developer", "human", "Developer", Vector(TokenConfig("api", digest.toString)))
    val auth = AuthConfig("agent-activity", Vector(developer), cookieSecure = true,
      allowedHosts = Vector(settings.host), allowedOrigins = Vector(settings.origin))

    // The configuration carries the declared space and request bounds. Its HTTP fields are inert: there
    // is no credential file and the declared service is acquired from the launcher's graph, not over HTTP.
    val limits = settings.embedding.limits
    val endpoint = EmbeddingTransport(settings.origin + "/unused", settings.home.resolve("unused").toString,
      limits.deadline, limits.maxRequestBytes, limits.maxBatch, limits.maxInputBytes, limits.maxRequestBytes)
      .endpoint(settings.embedding.space)
    val policy = ProjectionPolicy("developer", includeMetadata = true, approvedFieldPrefixes = Vector.empty, maxChunkBytes = 4096)
    val retrieval = RetrievalConfig(policy, Some(EmbeddingConfig.Declared(endpoint)), maxConcurrent = 2, maxQueued = 16, batchSize = limits.maxBatch)
    Config(settings.host, settings.port, webRoot = None, authReloadMs = 1000, auth = auth, store = StoreConfig.Memory,
      postgresql = None, clickhouse = None, mongodb = None, retrieval = retrieval, indexingPolicy = IndexingPolicy.defaults)
  }.flatMap(config => Main.serveInMemory(config, settings.embeddings, ready))
}
