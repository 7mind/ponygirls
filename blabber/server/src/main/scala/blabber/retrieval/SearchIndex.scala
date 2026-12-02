package blabber.retrieval

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.time.Instant
import ponygirls.retrieval.{EmbeddingClient, EmbeddingEndpoint, EmbeddingTelemetry, IndexingEvent, IndexingWorker, RetrievalStore}
import scala.concurrent.duration.FiniteDuration

/** The clients of the embedding endpoint, one per kind of work, each with its own admission (`maxConcurrent` running,
  * `maxQueued` waiting) and its own connections: document work cannot fill the queue that queries wait in. */
final case class EmbeddingClients(queries: EmbeddingClient, documents: EmbeddingClient)

/** The shared retrieval library in Blabber: one index of room and direct messages (owner decision Q207) in the namespace
  * `blabber` of the library's index, account-controlled with Blabber's key: a source's owner is its sender's account,
  * whose indexing preference every query, claim, acceptance and publication reads (design 8.2, ruling R48). The index
  * itself is the storage's (`blabber.storage.BlabberStorage`): the chat units of work write its sources, and its units
  * of work for the worker are the storage's `index`. */
object SearchIndex {
  val Namespace = "blabber"

  /** The library's embedding worker on the storage's index (`BlabberStorage.index`: its units of work run beside
    * retention, never before a request), with `clock` for its back-off; `leaseSeconds` and `pollInterval` are the
    * configuration's. */
  def worker(index: RetrievalStore, documents: EmbeddingClient, batchSize: Int, leaseSeconds: Int, pollInterval: FiniteDuration,
    clock: IO[Instant], events: IndexingEvent => IO[Unit]): IndexingWorker =
    new IndexingWorker(index, documents, batchSize, leaseSeconds, pollInterval, clock, events)

  /** The configured endpoint's two clients. */
  def clients(endpoint: EmbeddingEndpoint, maxConcurrent: Int, maxQueued: Int): Resource[IO, EmbeddingClients] =
    (EmbeddingClient.resource(endpoint, maxConcurrent, maxQueued, EmbeddingTelemetry.noop),
      EmbeddingClient.resource(endpoint, maxConcurrent, maxQueued, EmbeddingTelemetry.noop)).mapN(EmbeddingClients.apply)
}
