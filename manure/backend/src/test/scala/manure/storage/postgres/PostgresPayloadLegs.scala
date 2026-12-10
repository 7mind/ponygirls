package manure.storage.postgres

import cats.effect.{IO,Resource}
import io.circe.Json
import manure.*
import ponygirls.runtime.JdbcDatabase
import scala.util.Using

private[manure] object PostgresPayloadLeg extends PayloadsContract.Persistent:
  def config: Resource[IO,(Config,String)] = BackendFixture.configuration.map { (base,token,_) => (base,token) }
  def migrated: Resource[IO,Config] = config.evalMap { (base,_) =>
    // The port's persistent scenario owns its backing store, not Main's metadata-driven orphan sweeper.
    JdbcDatabase.resource(base.database).use(_.migrate("manure",List(PostgresPayloads.migration))).as(base)
  }
  def at(config: Config,limits: Limits): Resource[IO,Payloads] =
    val session = new PostgresPayloadSession(config)
    session.lease.map(_ => new PostgresPayloads(session,limits))
  def owned: Resource[IO,Resource[IO,Payloads]] = migrated.map(at(_,PayloadsContract.limits))

  def settings: Resource[IO,MainHttpFixture.Settings] = config.evalMap { (base,token) =>
    MainHttpFixture.configure(base,token)(_.mapObject(_.remove("data_dir").remove("native_mode").remove("posix_library")
      .add("storage",Json.fromString("postgresql")).add("files",Json.fromString("store")))
      .deepMerge(Json.obj("database" -> Json.obj("user" -> Json.fromString(base.database.user),
        "passwordFile" -> Json.fromString(base.database.passwordFile.toString),
        "limits" -> Json.obj("maxConnections" -> Json.fromInt(1))))))
  }

final class PostgresPayloadsSuite extends PayloadsContract(PostgresPayloadLeg)

final class PostgresPayloadHttpSuite extends PayloadHttpContract(new PayloadHttpContract.Leg:
  import PayloadHttpContract.*
  def resource: Resource[IO,Running] = PostgresPayloadLeg.settings.evalMap { settings => IO.blocking {
    val config = Config.load(settings.path)
    val api = ApiOrigin.parse(origin)
    (config.copy(apiOrigin=api,port=api.port,limits=PayloadsContract.limits),settings.ownerToken)
  }}.flatMap((config,token) => Main.resources(config).map(Running(_,token))))

final class PostgresPayloadMainSuite extends MainHttpContract(persistent = true,modelsAvailable = true):
  protected def settings: Resource[IO,MainHttpFixture.Settings] = PostgresPayloadLeg.settings

  test("a second service process is refused by the PostgreSQL payload namespace, before binding HTTP") {
    import cats.effect.unsafe.implicits.global
    import java.nio.file.Path
    import java.util.concurrent.TimeUnit
    settings.use { cfg =>
      MainHttpFixture.serve(cfg) { _ => IO.blocking {
        val java = Path.of(System.getProperty("java.home"),"bin","java").toString
        val classpath = sys.props("manure.test.childClasspath")
        val command = new ProcessBuilder(java,"-cp",classpath,"manure.CheckConfigProbe","serve",cfg.path.toString)
          .redirectErrorStream(true)
        command.environment().clear()
        val child = command.start()
        try
          assert(child.waitFor(15L,TimeUnit.SECONDS),"the competing service did not refuse startup")
          val output = Using.resource(child.getInputStream)(_.readNBytes(16385))
          assert(output.length <= 16384)
          val lines = Exact.string(output)
          assertEquals(child.exitValue(),1,clue(lines))
          assert(lines.contains("stage=payload-store code=payload-store-locked"),clue(lines))
          assert(!lines.contains("MANURE_READY"),clue(lines))
        finally
          child.destroyForcibly(); child.waitFor(5L,TimeUnit.SECONDS)
      }}
    }.unsafeRunSync()
  }
