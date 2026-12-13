package blabber.storage

import blabber.support.{Credentials, MainChild, TempPaths}
import cats.effect.ExitCode
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit
import ponygirls.auth.{Password, Secrets}
import ponygirls.retrieval.RetrievalError
import ponygirls.retrieval.postgres.MissingTemporaryPrivilege
import scala.concurrent.duration.*

final class DirectAnnPrivilegePostgresSuite extends munit.FunSuite {
  private val temp = new TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)

  test("serve refuses the Direct index before readiness when its runtime role cannot make temporary tables") {
    // The provider's HBA permits only its provisioned database/role pair. This lane owns the cluster and runs the
    // suites serially: restrict that non-owner role for this case and restore the provider grant afterwards.
    val section = TransferPostgres.section
    val root = Path.of(sys.env("PONYGIRLS_OWNED_FIXTURE_ROOT"))
    val provider = io.circe.parser.parse(Files.readString(root.resolve("provider.json"))).fold(throw _, identity).hcursor
    val port = provider.get[Int]("port").fold(throw _, identity)
    val admin = provider.get[String]("adminRole").fold(throw _, identity)
    require(section.hcursor.get[String]("jdbcUrl").contains(s"jdbc:postgresql://127.0.0.1:$port/blabber") &&
      section.hcursor.get[String]("user").contains("blabber"), "expected the provisioned Blabber database and role")
    val dir = temp.directory("blabber-privilege")
    def sql(statement: String): Unit = {
      val builder = new ProcessBuilder(Path.of(sys.env("PG_BIN"), "psql").toString,
        "-X", "-w", "-v", "ON_ERROR_STOP=1", "-h", root.resolve("cluster/socket").toString,
        "-p", port.toString, "-U", admin, "-d", "postgres", "-c", statement).inheritIO()
      // Do not let libpq environment (e.g. PGHOSTADDR) override the private socket.
      builder.environment().clear()
      val process = builder.start()
      try {
        assert(process.waitFor(10, TimeUnit.SECONDS), "the fixture administrator did not exit")
        assertEquals(process.exitValue(), 0)
      } finally { process.destroyForcibly(); process.waitFor() }
    }
    val privilege = MissingTemporaryPrivilege.privilege
    sql(s"REVOKE $privilege ON DATABASE blabber FROM blabber")
    try {
      def file(name: String, content: String): Json = Json.fromString(Files.writeString(dir.resolve(name), content + "\n").toString)
      val example = io.circe.parser.parse(Files.readString(Path.of("..", "docs", "config.example.json"))).fold(throw _, identity)
      val json = example.hcursor.downField("auth").downField("users").downArray.downField("passwordHashFile")
        .set(file("operator.pbkdf2", Password.hash("synthetic operator password".toCharArray))).up.up
        .downN(1).downField("tokens").downArray.downField("hashFile").set(file("ci.sha256", Secrets.digest(Credentials.token()))).top.get
        .deepMerge(Json.obj("database" -> section))
      val path = Files.writeString(dir.resolve("blabber.json"), json.noSpaces)
      val (exit, errors, output) = MainChild.run(dir, 25.seconds, "serve", path.toString)
      assertEquals(exit, ExitCode.Error.code)
      val failures = errors.filter(_.startsWith("blabber failure "))
      assertEquals(failures.size, 1, errors.mkString("\n"))
      assert(failures.head.contains(s" code=config error=${classOf[RetrievalError].getSimpleName} "), failures.head)
      assert(failures.head.contains(privilege), failures.head)
      assert(!output.linesIterator.contains("blabber: ready"), output)
    } finally sql(s"GRANT $privilege ON DATABASE blabber TO blabber")
  }
}
