package blabber

import blabber.IndexStartContract.{Job, Process, Store}
import blabber.retrieval.SearchIndex
import blabber.storage.PostgresBlabberStorage
import blabber.support.{NoAccounts, PostgresAdapter}
import blabber.support.Fixtures.Projection
import cats.effect.{IO, Resource}
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.util.Base64
import ponygirls.auth.IndexingPolicy
import java.time.Instant
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, ManifestSource, RetrievalProfile}
import ponygirls.retrieval.postgres.{PostgresManifestLedger, PostgresRetrieval}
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
        Process(PostgresBlabberStorage.opening(own, Projection, IndexingPolicy.defaults, NoAccounts), idle)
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
      def indexing: IO[Vector[Job]] = database.transaction { c =>
        Using.resource(c.prepareStatement("SELECT id, profile, state, attempts FROM pony_retrieval_jobs ORDER BY source_id, epoch")) { statement =>
          Using.resource(statement.executeQuery()) { result =>
            val out = Vector.newBuilder[Job]
            while (result.next()) out += Job(result.getString("id"), result.getString("profile"), result.getString("state"), result.getInt("attempts"))
            out.result()
          }
        }
      }
      val queued = "Queued"
      val complete = "Complete"
      def published: IO[Vector[String]] = database.transaction(c => texts(c, "pony_retrieval_generations") ++ texts(c, "pony_retrieval_chunks"))
      def profiles: IO[Int] = database.transaction(texts(_, "pony_retrieval_profiles").size)
      def adopt(manifest: EmbeddingManifest, at: Instant): IO[Unit] = database.transaction { c =>
        PostgresRetrieval.migrate(c)
        ledger.on(c).adopt(manifest, ManifestSource.Reported, at)
        ()
      }
      /** A row of the profile's id that states another space: a profile is immutable, and the library refuses to
        * register it otherwise. An index without a profile registers none. */
      def spoil(profile: RetrievalProfile): IO[Unit] = database.transaction { c =>
        Using.resource(c.prepareStatement("INSERT INTO pony_retrieval_profiles(namespace,id,space,descriptor,policy) VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING")) { statement =>
          statement.setString(1, Base64.getUrlEncoder.withoutPadding.encodeToString(SearchIndex.Namespace.getBytes(StandardCharsets.UTF_8)))
          statement.setString(2, profile.id)
          statement.setString(3, "another-space")
          statement.setString(4, "[]")
          statement.setBytes(5, profile.policy.getBytes(StandardCharsets.UTF_8))
          statement.executeUpdate()
          ()
        }
      }
    }
  }
}
