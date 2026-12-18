package ponygirls.dev

import cats.effect.{IO, Resource}
import distage.{Activation, ModuleDef}
import distage.StandardAxis.World
import java.nio.file.Path
import ponygirls.auth.Secrets
import ponygirls.auth.boundary.DigestReader
import ponygirls.retrieval.{DeclaredEmbeddings, DummyEmbeddingSettings, EmbeddingRequestLimits, EmbeddingService}
import ponygirls.runtime.CatsIOInjector
import scala.concurrent.duration.*

/** One loopback listener. The launcher owns the private directory and removes it after the server stops. */
final class LocalSettings(val port: Int, val home: Path, val secret: String) {
  val host: String = "127.0.0.1"
  val origin: String = s"http://$host:$port"
  val embedding: DummyEmbeddingSettings = DummyEmbeddingSettings(256, EmbeddingRequestLimits(10.seconds, 16, 32768, 1048576))
  def digests(path: String): Resource[IO, DigestReader] = {
    val input = new DigestReader.Synthetic(path, Secrets.digest(secret))
    val graph = DigestReader.module ++ new ModuleDef { make[DigestReader.Synthetic].fromValue(input) }
    CatsIOInjector().produceGet[DigestReader](graph, Activation(World -> World.Mock)).toCats[IO]
  }
  def embeddings: Resource[IO, EmbeddingService] = {
    val graph = DeclaredEmbeddings ++ new ModuleDef { make[DummyEmbeddingSettings].fromValue(embedding) }
    CatsIOInjector().produceGet[EmbeddingService](graph, Activation(World -> World.Mock)).toCats[IO]
  }
}

trait LocalServer {
  /** Run until cancelled, signal once after binding, and propagate startup and background failures. */
  def serve(settings: LocalSettings, ready: IO[Unit]): IO[Unit]
}
