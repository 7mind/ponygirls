package blabber.retrieval

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import ponygirls.retrieval.{EmbeddingClient, EmbeddingEndpoint, EmbeddingSpace, EmbeddingTelemetry, RetrievalProfile}
import ponygirls.retrieval.postgres.{PostgresRetrieval, SemanticScan}
import ponygirls.runtime.JdbcDatabase

/** The clients of the embedding endpoint, one per kind of work, each with its own admission (`maxConcurrent` running,
  * `maxQueued` waiting) and its own connections: document work cannot fill the queue that queries wait in. */
final case class EmbeddingClients(queries: EmbeddingClient, documents: EmbeddingClient)

/** The shared retrieval library in Blabber: one index of room and direct messages (owner decision Q207) in the namespace
  * `blabber` of the library's tables (`pony_retrieval_*`), without the library's account control (the preference is
  * applied by [[MessageIndexer]] and checked by `application.EmbeddingWorker`). */
object SearchIndex {
  val Namespace = "blabber"

  /** The index; with an embedding space its profile is that space and the projection's policy. The semantic leg is the
    * exact scan over the chunks a query may see (`SemanticScan.Exact`): no row hidden from the caller chooses the path
    * or takes part in an index walk. `candidatesPerLeg`: the ranking window of a leg, `CandidatePolicy.candidatesPerLeg`
    * in production. */
  def create(policy: ProjectionPolicy, space: Option[EmbeddingSpace], candidatesPerLeg: Int): PostgresRetrieval =
    new PostgresRetrieval(Namespace, space.map(RetrievalProfile(_, policy.id)), candidatesPerLeg, SemanticScan.Exact)

  /** The library's tables and its registered profile, after Blabber's own migrations, as Haystack and Manure carry them:
    * the library's checksummed migration ledger. Its `CREATE EXTENSION IF NOT EXISTS vector` creates nothing where the
    * extension exists, which the database's provisioning creates (the role needs no superuser rights). */
  def initialize(database: JdbcDatabase, index: PostgresRetrieval): IO[Unit] = database.transaction(index.initialize)

  /** The configured endpoint's two clients. */
  def clients(endpoint: EmbeddingEndpoint, maxConcurrent: Int, maxQueued: Int): Resource[IO, EmbeddingClients] =
    (EmbeddingClient.resource(endpoint, maxConcurrent, maxQueued, EmbeddingTelemetry.noop),
      EmbeddingClient.resource(endpoint, maxConcurrent, maxQueued, EmbeddingTelemetry.noop)).mapN(EmbeddingClients.apply)
}
