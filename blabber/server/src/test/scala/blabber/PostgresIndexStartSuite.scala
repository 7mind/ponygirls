package blabber

import blabber.IndexStartContract.{Process, Store}
import blabber.retrieval.SearchIndex
import blabber.storage.PostgresBlabberStorage
import blabber.support.{NoAccounts, PostgresAdapter}
import blabber.support.Fixtures.Projection
import cats.effect.{IO, Resource}
import java.sql.Connection
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{AdoptedManifest, ManifestLedger}
import ponygirls.retrieval.postgres.PostgresManifestLedger
import ponygirls.runtime.{JdbcDatabase, JdbcPoolSizing}
import scala.util.Using

/** The start of a server's index on PostgreSQL: the lane's own database, migrated and empty as every case of the lane
  * begins with, and for each process of a case a pool of its own, through the companion's constructor and its record
  * of manifests, as `Main` opens the store. */
final class PostgresIndexStartSuite extends IndexStartContract {
  protected def label = "postgres"
  private val ledger = new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, SearchIndex.Namespace)
  /** Every row of a table of the library as JSON text, in the order of the texts. */
  private def texts(c: Connection, table: String): Vector[String] = Using.resource(c.prepareStatement(s"SELECT row_to_json(t)::text FROM $table t ORDER BY 1")) { statement =>
    Using.resource(statement.executeQuery()) { result => val out = Vector.newBuilder[String]; while (result.next()) out += result.getString(1); out.result() }
  }
  protected def store: Resource[IO, Store] = PostgresAdapter.database(PostgresAdapter.config).map { database =>
    new Store {
      def process: Resource[IO, Process] = JdbcDatabase.resource(PostgresAdapter.config, JdbcPoolSizing.compatible(PostgresAdapter.config.limits)).map { own =>
        Process(PostgresBlabberStorage(own, Projection, _, IndexingPolicy.defaults, NoAccounts), _.migrate, PostgresBlabberStorage.manifests(own), idle)
      }
      /** No session of the database but the one that asks is in a transaction: the lane runs one suite at a time on
        * its database, so every other session is the process's. */
      private def idle: IO[Boolean] = database.transaction { c =>
        Using.resource(c.prepareStatement("""SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND pid<>pg_backend_pid()
          AND backend_type='client backend' AND xact_start IS NOT NULL""")) { statement =>
          Using.resource(statement.executeQuery()) { result => result.next(); result.getLong(1) == 0L }
        }
      }
      def history: IO[List[AdoptedManifest]] = database.transaction(c => ledger.on(c).history(ManifestLedger.MaxHistory))
      def jobs: IO[Vector[String]] = database.transaction(texts(_, "pony_retrieval_jobs"))
      def published: IO[Vector[String]] = database.transaction(c => texts(c, "pony_retrieval_generations") ++ texts(c, "pony_retrieval_chunks"))
    }
  }
}
