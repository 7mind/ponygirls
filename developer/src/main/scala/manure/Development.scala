package manure

import cats.effect.IO
import io.circe.Json
import ponygirls.dev.{LocalServer,LocalSettings}
import ponygirls.retrieval.EmbeddingTransport
import scala.concurrent.duration.*

final class Development extends LocalServer:
  override def serve(settings: LocalSettings,ready: IO[Unit]): IO[Unit] =
    val hash = settings.home.resolve("manure.sha256").toString
    IO.blocking(configuration(settings,hash)).flatMap { config =>
      settings.digests(hash).use(reader => Main.serveMemory(config,settings.embeddings,reader,ready))
    }

  private def configuration(settings: LocalSettings,hash: String): Config =
    Require(SecretCodec.canonical(settings.secret),"bad-envelope")
    val token = Json.obj("id" -> Json.fromString("primary"),"hashFile" -> Json.fromString(hash))
    val user = Json.obj("id" -> Json.fromString("developer"),"type" -> Json.fromString("agent"),"tokens" -> Json.arr(token))
    val maxBytes = Json.fromLong(64L * 1024 * 1024)
    val config = Config.decode(Json.obj(
      "listen_address" -> Json.fromString(settings.host),"port" -> Json.fromInt(settings.port),
      "api_origin" -> Json.fromString(settings.origin),"loopback_dev" -> Json.True,"trusted_proxies" -> Json.arr(),
      "content_mode" -> Json.fromString("path"),"users" -> Json.arr(user),
      "dashboard_dir" -> Json.Null,"unlock_shell_dir" -> Json.Null,"viewer_dir" -> Json.Null,
      "storage" -> Json.fromString("memory"),"files" -> Json.fromString("store"),
      "storage_quota_bytes" -> maxBytes,"max_file_bytes" -> maxBytes,"max_artifact_bytes" -> maxBytes))

    // The configuration checks transport bounds even with an injected provider. No credential file is created.
    val limits = settings.embedding.limits
    val transport = EmbeddingTransport("http://127.0.0.1:0/unused",settings.home.resolve("unused").toString,
      limits.deadline,limits.maxRequestBytes,limits.maxBatch,limits.maxInputBytes,limits.maxRequestBytes)
    config.copy(embedding=Some(EmbeddingSettings(transport,EmbeddingIdentity.Declared(settings.embedding.space),
      maxConcurrent=1,maxQueued=4,batchSize=limits.maxBatch,leaseSeconds=120,pollInterval=1.second)))
