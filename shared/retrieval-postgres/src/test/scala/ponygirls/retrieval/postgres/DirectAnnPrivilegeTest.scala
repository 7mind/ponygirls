package ponygirls.retrieval.postgres

import java.sql.{Connection, DriverManager, SQLException}
import java.time.Instant
import java.util.UUID
import org.postgresql.PGConnection
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import scala.util.Using

final class DirectAnnPrivilegeTest extends munit.FunSuite {
  import Jdbc.*

  /** The pgr-one cluster is disposable. Mirror the provider's non-owner login, database and public-schema ACLs,
    * administrator-installed extensions, and per-role limits; omit TEMPORARY from the database grant. */
  private def restricted(run: Connection => Unit): Unit = {
    val bootstrap = PostgresBackend.url
    require(bootstrap.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/postgres"), "expected the owned bootstrap database")
    val name = "privilege_" + UUID.randomUUID().toString.replace("-", "")
    val url = bootstrap.stripSuffix("postgres") + name
    val password = "synthetic-test-password"
    Using.resource(DriverManager.getConnection(bootstrap, "postgres", "")) { admin =>
      exec(admin, s"CREATE ROLE $name LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '$password'")
      try {
        exec(admin, s"CREATE DATABASE $name")
        try {
          exec(admin, s"REVOKE ALL ON DATABASE $name FROM PUBLIC")
          exec(admin, s"GRANT CONNECT ON DATABASE $name TO $name")
          exec(admin, s"ALTER ROLE $name CONNECTION LIMIT 12")
          for ((key, value) <- List("statement_timeout" -> "30000ms", "lock_timeout" -> "5000ms",
              "idle_in_transaction_session_timeout" -> "30000ms", "work_mem" -> "4MB"))
            exec(admin, s"ALTER ROLE $name IN DATABASE $name SET $key = '$value'")
          Using.resource(DriverManager.getConnection(url, "postgres", "")) { owner =>
            exec(owner, "REVOKE ALL ON SCHEMA public FROM PUBLIC")
            exec(owner, s"GRANT USAGE, CREATE ON SCHEMA public TO $name")
            exec(owner, "CREATE EXTENSION IF NOT EXISTS vector")
            exec(owner, "CREATE EXTENSION IF NOT EXISTS pg_trgm")
          }
          Using.resource(DriverManager.getConnection(url, name, password)) { c =>
            c.setAutoCommit(false)
            run(c)
          }
        } finally exec(admin, s"DROP DATABASE $name")
      } finally exec(admin, s"DROP ROLE $name")
    }
  }

  test("Direct Exact requires the database privilege when opening, before publication") {
    restricted { c =>
      val index = new PostgresRetrieval("direct", Some(ControlledFixtures.profile), CandidatePolicy.candidatesPerLeg, SemanticScan.Exact)
      PostgresRetrieval.migrate(c)
      c.commit()
      val refused = try {
        index.initialize(c)
        None
      } catch { case error: RetrievalError => Some(error) }
      refused match {
        case Some(error) =>
          assertEquals(error.code, "config")
          assert(error.getCause.isInstanceOf[MissingTemporaryPrivilege], clues(error.getCause))
        case None =>
          c.commit()
          val source = ControlledFixtures.source("first", "text", Set("reader"))
          index.put(c, source)
          val claim = index.claim(c, RetrievalUnit.MaxLeaseSeconds, Instant.now()).get
          index.accept(c, claim, 0, List(ControlledFixtures.vector))
          val late = intercept[SQLException](index.publish(c, claim))
          assertEquals(late.getSQLState, "42501")
          throw new AssertionError("Direct opened; its first publication was denied during detach", late)
      }
    }
  }

  test("Manifest starts with a role that cannot create temporary tables, without a privilege query") {
    restricted { c =>
      c.unwrap(classOf[PGConnection]).setPrepareThreshold(1)
      val index = PostgresRetrieval.manifest("manifest", None, CandidatePolicy.candidatesPerLeg, None)
      PostgresRetrieval.migrate(c)
      index.initialize(c)
      ManifestNamespace.bind(c, index)
      c.commit()
      assertEquals(index.on(c).manifestHead("absent"), None)
      assertEquals(rows(c, "SELECT statement FROM pg_prepared_statements")(_.getString(1))
        .filter(_.toLowerCase(java.util.Locale.ROOT).contains("has_database_privilege")), Nil)
    }
  }
}
