package manure

import cats.effect.{ExitCode, IO}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit
import ponygirls.retrieval.RetrievalError
import ponygirls.retrieval.postgres.MissingTemporaryPrivilege
import scala.util.Using

final class DirectAnnPrivilegePostgresSuite extends munit.FunSuite:
  test("serve refuses the Direct index before readiness when its runtime role cannot make temporary tables") {
    BackendFixture.configuration.use { (config, token, _) =>
      val database = config.database
      val name = database.jdbcUrl.substring(database.jdbcUrl.lastIndexOf('/') + 1)
      // The fixture creates a dedicated non-owner role and database for this case. Change just its database grant.
      BackendFixture.administrator(config) { c =>
        Using.resource(c.createStatement())(_.execute(s"REVOKE ${MissingTemporaryPrivilege.privilege} ON DATABASE $name FROM ${database.user}"))
      } *> MainHttpFixture.configure(config, token)(_.deepMerge(Json.obj("database" -> Json.obj(
        "user" -> Json.fromString(database.user), "passwordFile" -> Json.fromString(database.passwordFile.toString))))).flatMap { settings => IO.blocking {
        val path = settings.path
        val dir = path.getParent
        val err = dir.resolve("privilege.err")
        val out = dir.resolve("privilege.out")
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString
        val builder = new ProcessBuilder(java, "-cp", sys.props("manure.test.childClasspath"), "manure.Main", "serve", path.toString)
        Vector("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").foreach(builder.environment().remove)
        val process = builder.redirectError(err.toFile).redirectOutput(out.toFile).start()
        try
          assert(process.waitFor(25, TimeUnit.SECONDS), "serve did not exit")
          assertEquals(process.exitValue(), ExitCode.Error.code)
        finally
          process.destroyForcibly(); process.waitFor()
        val errors = Files.readString(err)
        val failures = errors.linesIterator.filter(_.startsWith("manure failure ")).toList
        assertEquals(failures.size, 1, errors)
        assert(failures.head.contains(s" code=config error=${classOf[RetrievalError].getSimpleName} "), failures.head)
        assert(failures.head.contains(MissingTemporaryPrivilege.privilege), failures.head)
        val output = Files.readString(out)
        assert(!output.linesIterator.exists(_.startsWith("MANURE_READY ")), output)
      }}
    }.unsafeRunSync()
  }
