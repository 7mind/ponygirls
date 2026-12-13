package blabber.storage

import blabber.support.{Credentials, MainChild, PostgresAdapter, TempPaths}
import cats.effect.ExitCode
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.TimeUnit
import ponygirls.auth.{Password, Secrets}
import ponygirls.retrieval.RetrievalError
import ponygirls.retrieval.postgres.MissingTemporaryPrivilege
import scala.concurrent.duration.*

final class DirectAnnPrivilegePostgresSuite extends munit.FunSuite {
  private val temp = new TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)

  test("serve refuses the Direct index before readiness when its runtime role cannot make temporary tables") {
    val root = Path.of(sys.env("PONYGIRLS_OWNED_FIXTURE_ROOT"))
    require(root.isAbsolute && root.toRealPath() == root && root.getFileName.toString.startsWith("ponygirls-owned-pg-") &&
      Files.readString(root.resolve(".owned-test-only")) == "ponygirls-owned-test-v1\n", "expected the owned PostgreSQL fixture")
    val provider = io.circe.parser.parse(Files.readString(root.resolve("provider.json"))).fold(throw _, identity).hcursor
    val port = provider.get[Int]("port").fold(throw _, identity)
    val admin = provider.get[String]("adminRole").fold(throw _, identity)
    val config = PostgresAdapter.config
    val pid = Files.readAllLines(root.resolve("cluster/data/postmaster.pid"))
    require(provider.get[String]("stateDirectory").contains(root.resolve("cluster").toString) && pid.size() >= 4 &&
      pid.get(3) == port.toString && ProcessHandle.of(pid.get(0).toLong).isPresent &&
      config.jdbcUrl == s"jdbc:postgresql://127.0.0.1:$port/blabber", "expected the live fixture database")
    val name = "blabber_privilege_" + UUID.randomUUID().toString.replace("-", "")
    val dir = temp.directory("blabber-privilege")
    val password = "synthetic-test-password"
    def sql(database: String, statement: String): Unit = {
      val builder = new ProcessBuilder(Path.of(sys.env("PG_BIN"), "psql").toString,
        "-X", "-w", "-v", "ON_ERROR_STOP=1", "-h", root.resolve("cluster/socket").toString,
        "-p", port.toString, "-U", admin, "-d", database, "-c", statement).inheritIO()
      // Do not let libpq environment (e.g. PGHOSTADDR) override the private socket.
      builder.environment().clear()
      val process = builder.start()
      try {
        assert(process.waitFor(10, TimeUnit.SECONDS), "the fixture administrator did not exit")
        assertEquals(process.exitValue(), 0)
      } finally { process.destroyForcibly(); process.waitFor() }
    }
    sql("postgres", s"CREATE ROLE $name LOGIN PASSWORD '$password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS")
    try {
      sql("postgres", s"CREATE DATABASE $name")
      try {
        sql(name, s"""REVOKE ALL ON DATABASE $name FROM PUBLIC; GRANT CONNECT ON DATABASE $name TO $name;
          REVOKE ALL ON SCHEMA public FROM PUBLIC; GRANT USAGE, CREATE ON SCHEMA public TO $name;
          CREATE EXTENSION vector; CREATE EXTENSION pg_trgm""")
        def file(fileName: String, content: String): Json = Json.fromString(Files.writeString(dir.resolve(fileName), content + "\n").toString)
        val example = io.circe.parser.parse(Files.readString(Path.of("..", "docs", "config.example.json"))).fold(throw _, identity)
        val json = example.hcursor.downField("auth").downField("users").downArray.downField("passwordHashFile")
          .set(file("operator.pbkdf2", Password.hash("synthetic operator password".toCharArray))).up.up
          .downN(1).downField("tokens").downArray.downField("hashFile").set(file("ci.sha256", Secrets.digest(Credentials.token()))).top.get
          .deepMerge(Json.obj("database" -> Json.obj("jdbcUrl" -> Json.fromString(s"jdbc:postgresql://127.0.0.1:$port/$name"),
            "user" -> Json.fromString(name), "passwordFile" -> file("runtime.password", password))))
        val path = Files.writeString(dir.resolve("blabber.json"), json.noSpaces)
        val (exit, errors, output) = MainChild.run(dir, 25.seconds, "serve", path.toString)
        assertEquals(exit, ExitCode.Error.code)
        val failures = errors.filter(_.startsWith("blabber failure "))
        assertEquals(failures.size, 1, errors.mkString("\n"))
        assert(failures.head.contains(s" code=config error=${classOf[RetrievalError].getSimpleName} "), failures.head)
        assert(failures.head.contains(MissingTemporaryPrivilege.privilege), failures.head)
        assert(!output.linesIterator.contains("blabber: ready"), output)
      } finally sql("postgres", s"DROP DATABASE $name")
    } finally sql("postgres", s"DROP ROLE $name")
  }
}
