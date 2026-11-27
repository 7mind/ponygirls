package blabber.retrieval

import cats.effect.IO
import java.sql.Connection
import java.time.Instant
import ponygirls.retrieval.{EmbeddingClient, EmbeddingSpace, RetrievalProfile}
import ponygirls.retrieval.postgres.{IndexingEvent, IndexingWorker, PostgresRetrieval, RetrievalTransactions}
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.FiniteDuration

/** The shared retrieval library in Blabber: one index of room and direct messages (owner decision Q207) in the namespace
  * `blabber` of the library's tables (`pony_retrieval_*`), without the library's account control (the preference is
  * applied by [[MessageIndexer]]). */
object SearchIndex {
  val Namespace = "blabber"

  /** The index; with an embedding space its profile is that space and the projection's policy. */
  def create(policy: ProjectionPolicy, space: Option[EmbeddingSpace]): PostgresRetrieval =
    new PostgresRetrieval(Namespace, space.map(RetrievalProfile(_, policy.id)))

  /** The library's tables and its registered profile, after Blabber's own migrations, as Haystack and Manure carry them:
    * the library's checksummed migration ledger. Its `CREATE EXTENSION IF NOT EXISTS vector` creates nothing where the
    * extension exists, which the database's provisioning creates (the role needs no superuser rights). */
  def initialize(database: JdbcDatabase, index: PostgresRetrieval): IO[Unit] = database.transaction(index.initialize)

  /** The embedding worker of the library on `database`'s transactions (the background admission in production), with
    * `clock` for its back-off. `leaseSeconds` and `pollInterval` are the configuration's. */
  def worker(index: PostgresRetrieval, database: JdbcDatabase, client: EmbeddingClient, batchSize: Int, leaseSeconds: Int, pollInterval: FiniteDuration,
    clock: IO[Instant], events: IndexingEvent => IO[Unit]): IndexingWorker =
    new IndexingWorker(index, new RetrievalTransactions {
      def transaction[A](run: Connection => A): IO[A] = database.transaction(run)
    }, client, batchSize, leaseSeconds, pollInterval, clock, events)
}
