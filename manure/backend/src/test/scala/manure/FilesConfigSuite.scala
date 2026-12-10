package manure

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.file.Files
import ponygirls.storage.{Files as PayloadFiles}

final class FilesConfigSuite extends munit.FunSuite:
  import PayloadHttpContract.{configuration,memoryConfig}

  test("files defaults to filesystem, and only filesystem requires a payload path") {
    configuration.use { (work,base,_) => IO.blocking {
      val filename = work.resolve("server.json")
      def load(json: Json): Config = Config.load(Files.writeString(filename,json.noSpaces))
      val memory = memoryConfig(base)
      val root = work.resolve("not-created")
      val filesystem = memory.mapObject(_.add("data_dir",Json.fromString(root.toString)))
      val defaults = load(filesystem)
      assertEquals(defaults.files,PayloadFiles.Filesystem)
      assertEquals(defaults.payloadDirectory,Some(root))
      assertEquals(load(filesystem.mapObject(_.add("files",Json.fromString("filesystem")))),defaults)
      assertEquals(intercept[DomainError](load(memory)).code,"bad-envelope")
      val inStore = load(memory.mapObject(_.add("files",Json.fromString("store"))))
      assertEquals(inStore.files,PayloadFiles.InStore)
      assertEquals(inStore.payloadDirectory,None)
      for invalid <- Vector(Json.fromString("anywhere"),Json.Null,Json.True) do
        assertEquals(intercept[DomainError](load(filesystem.mapObject(_.add("files",invalid)))).code,"bad-envelope")
      assert(!Files.exists(root))
    }}.unsafeRunSync()
  }

  test("files: store refuses explicit filesystem-only keys even when null or equal to an old default") {
    configuration.use { (work,base,_) => IO.blocking {
      val path = work.resolve("server.json")
      val memory = memoryConfig(base).mapObject(_.add("files",Json.fromString("store")))
      val directorySettings = Vector("data_dir" -> Json.fromString("/not-used-data"),
        "root_authority" -> Json.Null,"root_binding" -> Json.obj("mode" -> Json.fromString("strict")),
        "migration_receipt_dir" -> Json.Null,"migration_manifest_max_bytes" -> Json.fromInt(67108864),
        "migration_manifest_max_entries" -> Json.fromInt(1000000),"native_mode" -> Json.fromString("linked"),"posix_library" -> Json.Null)
      directorySettings.foreach { (key,value) =>
        val json = memory.mapObject(_.add(key,value))
        val error = intercept[FilesConfigurationFailure](Config.load(Files.writeString(path,json.noSpaces)))
        assertEquals(error.detail,s"files: store does not accept $key")
      }
    }}.unsafeRunSync()
  }

  private def notBuilt(store: StoreConfig,name: String): Unit =
    configuration.use { (work,base,_) =>
      val parsed = IO.blocking {
        val json = memoryConfig(base).mapObject(_.add("files",Json.fromString("store")))
        Config.load(Files.writeString(work.resolve("server.json"),json.noSpaces))
      }
      parsed.flatMap(config => Main.resources(config.copy(store=store,databaseStartWait=oneSecond)).use(_ => IO.unit).attempt).map {
        case Left(error) =>
          val (_,line) = Main.failureLine(error)
          assert(line.startsWith("manure failure stage=config code=configuration "),clue(line))
          assert(line.endsWith(s""" message="files: store payloads in $name are not built yet""""),clue(line))
        case Right(_) => fail("an unbuilt payload adapter started")
      }
    }.unsafeRunSync()

  private val oneSecond = scala.concurrent.duration.FiniteDuration(1,java.util.concurrent.TimeUnit.SECONDS)

  test("PostgreSQL store payloads need no payload directory or native library") {
    manure.storage.postgres.PostgresPayloadLeg.settings.use { settings => IO.blocking {
      val parsed = Config.load(settings.path)
      assertEquals(parsed.store,StoreConfig.Postgresql)
      assertEquals(parsed.files,PayloadFiles.InStore)
      assertEquals(parsed.payloadDirectory,None)
      assertEquals(parsed.posixLibrary,None)
    }}.unsafeRunSync()
  }

  test("MongoDB store placement validates without a directory or a database connection") {
    configuration.use { (work,base,_) => IO.blocking {
      val json = base.mapObject(_.add("files",Json.fromString("store")).add("storage",Json.fromString("mongodb"))
        .add("mongodb",Json.obj("uri" -> Json.fromString("mongodb://127.0.0.1:1/?replicaSet=fixture"),
          "database" -> Json.fromString("manure"))))
      val config = Config.load(Files.writeString(work.resolve("server.json"),json.noSpaces))
      assertEquals(config.files,PayloadFiles.InStore)
      assertEquals(config.payloadDirectory,None)
    }}.unsafeRunSync()
  }

  test("ClickHouse refuses store payloads before database readiness") {
    val endpoint = ponygirls.clickhouse.Endpoint(java.net.URI.create("http://127.0.0.1:1/"),"manure","writer",None)
    notBuilt(StoreConfig.ClickHouse(endpoint,oneSecond),"ClickHouse")
  }
