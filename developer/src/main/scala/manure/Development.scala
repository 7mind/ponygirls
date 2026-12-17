package manure

import cats.effect.IO
import io.circe.Json
import java.nio.file.Files
import ponygirls.dev.{LocalServer,LocalSettings}
import ponygirls.retrieval.EmbeddingTransport
import scala.concurrent.duration.*

final class Development extends LocalServer:
  override def serve(settings: LocalSettings,ready: IO[Unit]): IO[Unit] =
    IO.blocking(configuration(settings)).flatMap(config => Main.serveMemory(config,settings.embeddings,ready))

  private def configuration(settings: LocalSettings): Config =
    Require(SecretCodec.canonical(settings.secret),"bad-envelope")
    // Manure re-reads this digest for every bearer check. The launcher owns the private directory.
    val hash = Files.createTempFile(settings.home,"manure-",".hash")
    Files.writeString(hash,SecretCodec.sha256(settings.secret))
    val token = Json.obj("id" -> Json.fromString("primary"),"hashFile" -> Json.fromString(hash.toString))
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
