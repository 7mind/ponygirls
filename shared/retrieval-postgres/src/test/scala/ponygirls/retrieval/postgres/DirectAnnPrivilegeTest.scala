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

  /** The suite's database is disposable. Mirror the provider's non-owner login, database and public-schema ACLs,
    * administrator-installed extensions, and per-role limits; omit TEMPORARY from the database grant.
    *
    * The helper asks nothing of the suite's database's name or of the cluster's authentication: it bootstraps as
    * `postgres` with an empty password through `PostgresBackend.url`, as the other suites of the module do (the
    * inner-loop cluster trusts it everywhere; the shared lane trusts it for that one database only and demands
    * SCRAM passwords elsewhere). The bootstrap role must be a superuser: from it the helper creates, per call, a
    * temporary administrative role with a generated password, which is the one login into the new database that
    * both authentication shapes accept; it sets the database up and holds no object of the restricted role. The
    * restricted role, the administrative role and the database carry one name prefix unique to the call, and all
    * are dropped when the case ends, also when it fails. Nothing in the suite's own database or for PUBLIC changes. */
  private def restricted(run: Connection => Unit): Unit = {
    val bootstrap = PostgresBackend.url
    val target = "^(jdbc:postgresql://[^/]+/)([^?]+)(.*)$".r
    val (prefix, suffix) = bootstrap match {
      case target(head, _, tail) => (head, tail)
      case _ => throw new IllegalArgumentException("unexpected CHRONICLE_TEST_JDBC form")
    }
    val name = "privilege_" + UUID.randomUUID().toString.replace("-", "")
    val administrator = name + "_adm"
    val url = prefix + name + suffix
    val password = "synthetic-test-password"
    val administratorPassword = UUID.randomUUID().toString.replace("-", "")
    Using.resource(DriverManager.getConnection(bootstrap, "postgres", "")) { boot =>
      val superuser = one(boot, "SELECT rolsuper FROM pg_roles WHERE rolname = current_user")(_.getBoolean(1)).contains(true)
      if (!superuser)
        fail("the bootstrap role of CHRONICLE_TEST_JDBC must be a superuser: it creates the administrative role that sets up the privilege fixture")
      exec(boot, s"CREATE ROLE $administrator LOGIN SUPERUSER PASSWORD '$administratorPassword'")
      try {
        exec(boot, s"CREATE ROLE $name LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '$password'")
        try {
          exec(boot, s"CREATE DATABASE $name")
          try {
            exec(boot, s"REVOKE ALL ON DATABASE $name FROM PUBLIC")
            exec(boot, s"GRANT CONNECT ON DATABASE $name TO $name")
            exec(boot, s"ALTER ROLE $name CONNECTION LIMIT 12")
            for ((key, value) <- List("statement_timeout" -> "30000ms", "lock_timeout" -> "5000ms",
                "idle_in_transaction_session_timeout" -> "30000ms", "work_mem" -> "4MB"))
              exec(boot, s"ALTER ROLE $name IN DATABASE $name SET $key = '$value'")
            Using.resource(DriverManager.getConnection(url, administrator, administratorPassword)) { owner =>
              exec(owner, "REVOKE ALL ON SCHEMA public FROM PUBLIC")
              exec(owner, s"GRANT USAGE, CREATE ON SCHEMA public TO $name")
              exec(owner, "CREATE EXTENSION IF NOT EXISTS vector")
              exec(owner, "CREATE EXTENSION IF NOT EXISTS pg_trgm")
            }
            Using.resource(DriverManager.getConnection(url, name, password)) { c =>
              c.setAutoCommit(false)
              run(c)
            }
          } finally exec(boot, s"DROP DATABASE $name")
        } finally exec(boot, s"DROP ROLE $name")
      } finally exec(boot, s"DROP ROLE $administrator")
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
