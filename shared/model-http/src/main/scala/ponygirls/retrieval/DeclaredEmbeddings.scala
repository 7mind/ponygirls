package ponygirls.retrieval

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import distage.{Activation, Lifecycle, ModuleDef}
import distage.StandardAxis.World
import java.util.Locale
import ponygirls.runtime.CatsIOInjector

/** A synthetic space cannot acquire the identity of the production endpoint it stands in for. */
final case class DummyEmbeddingSettings(dimensions: Int, limits: EmbeddingRequestLimits) {
  def space: EmbeddingSpace = EmbeddingSpace("dummy-word-counts", "v1", dimensions, true, "", "", "cosine")
}

object DeclaredEmbeddings extends ModuleDef {
  def production(endpoint: EmbeddingEndpoint): Resource[IO, EmbeddingService] = {
    val graph = this ++ new ModuleDef { make[EmbeddingEndpoint].fromValue(endpoint) }
    CatsIOInjector().produceGet[EmbeddingService](graph, Activation(World -> World.Real)).toCats[IO]
  }

  make[EmbeddingService].tagged(World.Real).fromResource { (endpoint: EmbeddingEndpoint) =>
    // Lifecycle.fromCats releases via a Scala 3 Cats List instance absent from the pinned Scala 2.13 ABI.
    Lifecycle.makePair(HttpEmbeddingService.declared(endpoint).allocated)
  }
  make[EmbeddingService].tagged(World.Mock).fromEffect { (settings: DummyEmbeddingSettings) =>
    DummyEmbeddingService.declared(settings)
  }
}

/** A deterministic bag of words for exercising indexing and queries, not a measure of semantic relevance.
  * The client shares admission, cancellation, input limits and telemetry with the network adapter. */
object DummyEmbeddingService {
  private val Word = "[\\p{L}\\p{N}]+".r

  def declared(settings: DummyEmbeddingSettings): IO[EmbeddingService] = IO {
    val stated = EmbeddingManifest(settings.space, None)
    settings.limits.validate()
    stated.validate()
    EmbeddingService.declared(stated) { (running, queued, telemetry) =>
      EmbeddingClient.bounded(stated.space, settings.limits, running, queued, telemetry, EmbeddingGuard.none) { (batch, admit) =>
        admit *> batch.inputs.traverse(text => IO(vector(text, settings.dimensions))).map(batch.completed(_, None))
      }
    }
  }

  private def vector(text: String, dimensions: Int): List[Double] = {
    val counts = Array.fill(dimensions)(0.0)
    val words = Word.findAllIn(text.toLowerCase(Locale.ROOT))
    // Even an empty or punctuation-only input must have a nonzero vector for cosine distance.
    if (!words.hasNext) counts(Math.floorMod(text.hashCode, dimensions)) = 1.0
    words.foreach(word => counts(Math.floorMod(word.hashCode, dimensions)) += 1.0)
    counts.toList
  }
}
