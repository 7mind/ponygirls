package blabber.retrieval

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.sql.Connection
import java.time.Instant
import ponygirls.auth.{IndexingPolicy, IndexingService}
import ponygirls.retrieval.{EmbeddingClient, EmbeddingEndpoint, EmbeddingSpace, EmbeddingTelemetry, IndexingEvent, IndexingWorker, RetrievalProfile}
import ponygirls.retrieval.postgres.{PostgresRetrieval, RetrievalTransactions, SemanticScan}
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.FiniteDuration

/** The clients of the embedding endpoint, one per kind of work, each with its own admission (`maxConcurrent` running,
  * `maxQueued` waiting) and its own connections: document work cannot fill the queue that queries wait in. */
final case class EmbeddingClients(queries: EmbeddingClient, documents: EmbeddingClient)

/** The shared retrieval library in Blabber: one index of room and direct messages (owner decision Q207) in the namespace
  * `blabber` of the library's tables (`pony_retrieval_*`), in the library's account-controlled form with Blabber's key
  * (`IndexingService.Blabber`), as Haystack and Manure use it: a source's owner is its sender's account, whose indexing
  * preference (the account plane's `/indexing`, under the configured `indexing` policy) every query, claim, acceptance
  * and publication reads (design 8.2, ruling R48). */
object SearchIndex {
  val Namespace = "blabber"

  /** The index; with an embedding space its profile is that space and the projection's policy. The semantic leg is the
    * exact scan over the chunks a query may see (`SemanticScan.Exact`): no row hidden from the caller chooses the path
    * or takes part in an index walk. The ranking window of a leg is the library's `CandidatePolicy.candidatesPerLeg`.
    * `indexing`: the configured policy of the preferences, the same the account plane serves. */
  def create(policy: ProjectionPolicy, space: Option[EmbeddingSpace], indexing: IndexingPolicy): PostgresRetrieval =
    new PostgresRetrieval(Namespace, space.map(RetrievalProfile(_, policy.id)), IndexingService.Blabber, indexing, SemanticScan.Exact)

  /** The library's tables and its registered profile, after Blabber's own migrations, as Haystack and Manure carry them:
    * the library's checksummed migration ledger. Its `CREATE EXTENSION IF NOT EXISTS vector` creates nothing where the
    * extension exists, which the database's provisioning creates (the role needs no superuser rights). */
  def initialize(database: JdbcDatabase, index: PostgresRetrieval): IO[Unit] = database.transaction(index.initialize)

  /** The library's embedding worker on `database`'s transactions (the background admission in production), with `clock`
    * for its back-off; `leaseSeconds` and `pollInterval` are the configuration's. */
  def worker(index: PostgresRetrieval, database: JdbcDatabase, documents: EmbeddingClient, batchSize: Int, leaseSeconds: Int, pollInterval: FiniteDuration,
    clock: IO[Instant], events: IndexingEvent => IO[Unit]): IndexingWorker =
    new IndexingWorker(index.units(new RetrievalTransactions {
      def transaction[A](run: Connection => A): IO[A] = database.transaction(run)
    }), documents, batchSize, leaseSeconds, pollInterval, clock, events)

  /** The configured endpoint's two clients. */
  def clients(endpoint: EmbeddingEndpoint, maxConcurrent: Int, maxQueued: Int): Resource[IO, EmbeddingClients] =
    (EmbeddingClient.resource(endpoint, maxConcurrent, maxQueued, EmbeddingTelemetry.noop),
      EmbeddingClient.resource(endpoint, maxConcurrent, maxQueued, EmbeddingTelemetry.noop)).mapN(EmbeddingClients.apply)
}
