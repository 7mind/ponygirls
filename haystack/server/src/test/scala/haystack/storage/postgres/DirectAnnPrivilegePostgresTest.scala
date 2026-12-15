package haystack.storage.postgres

import cats.effect.ExitCode
import haystack.auth.{AuthFixtures, MainFixtures}
import haystack.storage.TestSupport
import io.circe.Json
import java.nio.file.Files
import java.sql.DriverManager
import java.util.UUID
import ponygirls.retrieval.RetrievalError
import ponygirls.retrieval.postgres.MissingTemporaryPrivilege
import ponygirls.runtime.CredentialFile
import scala.concurrent.duration.*
import scala.util.Using

final class DirectAnnPrivilegePostgresTest extends munit.FunSuite {
  test("serve refuses the Direct index before readiness when its runtime role cannot make temporary tables") {
    AuthFixtures.directory { dir =>
      val admin = TestSupport.databaseConfig
      require(admin.jdbcUrl.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/haystack_scala_test") && admin.user == "haystack_test",
        "expected the owned Scala PostgreSQL fixture")
      val name = "haystack_privilege_" + UUID.randomUUID().toString.replace("-", "")
      val url = admin.jdbcUrl.take(admin.jdbcUrl.lastIndexOf('/') + 1) + name
      val password = "synthetic-test-password"
      val passwordFile = Files.writeString(dir.resolve("runtime.password"), password + "\n")
      def sql(at: String, statement: String): Unit =
        Using.resource(DriverManager.getConnection(at, admin.user, CredentialFile.read(admin.passwordFile))) { c =>
          Using.resource(c.createStatement())(_.execute(statement)); ()
        }
      sql(admin.jdbcUrl, s"CREATE ROLE $name LOGIN PASSWORD '$password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS")
      try {
        sql(admin.jdbcUrl, s"CREATE DATABASE $name")
        try {
          sql(url, s"""REVOKE ALL ON DATABASE $name FROM PUBLIC; GRANT CONNECT ON DATABASE $name TO $name;
            REVOKE ALL ON SCHEMA public FROM PUBLIC; GRANT USAGE, CREATE ON SCHEMA public TO $name;
            CREATE EXTENSION vector; CREATE EXTENSION pg_trgm""")
          val json = MainFixtures.valid(dir).deepMerge(Json.obj("database" -> Json.obj(
            "jdbcUrl" -> Json.fromString(url), "user" -> Json.fromString(name), "passwordFile" -> Json.fromString(passwordFile.toString))))
          val (exit, errors, output) = MainFixtures.child(dir, Vector.empty, 25.seconds, "serve", MainFixtures.file(dir, json).toString)
          assertEquals(exit, ExitCode.Error.code)
          val failures = errors.filter(_.startsWith("haystack failure "))
          assertEquals(failures.size, 1, errors.mkString("\n"))
          assert(failures.head.contains(s" code=config error=${classOf[RetrievalError].getSimpleName} "), failures.head)
          assert(failures.head.contains(MissingTemporaryPrivilege.privilege), failures.head)
          assert(!output.linesIterator.contains("haystack: ready"), output)
        } finally sql(admin.jdbcUrl, s"DROP DATABASE $name")
      } finally sql(admin.jdbcUrl, s"DROP ROLE $name")
    }
  }
}
