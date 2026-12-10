package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.file.Files
import manure.*
import ponygirls.clickhouse.{OwnedServer,TestDatabase}
import scala.util.Using

private[clickhouse] object ClickHousePayloadHttpLeg extends PayloadHttpContract.Leg:
  import PayloadHttpContract.*

  def deployment: Resource[IO,(Config,String)] = configuration.flatMap { (work,base,token) =>
    val db = Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(db => IO.blocking(db.close()))
    def onlyFiles: IO[Unit] = IO.blocking {
      Using.resource(Files.list(work)) { entries =>
        assert(entries.allMatch(path => Files.isRegularFile(path)),"store-backed payloads created a directory")
      }
    }
    Resource.onFinalize(onlyFiles).flatMap(_ => db.evalMap(db => IO.blocking {
      val endpoint = db.endpoint
      val fields = List("url" -> Json.fromString(endpoint.uri.toString),
        "database" -> Json.fromString(endpoint.database),"user" -> Json.fromString(endpoint.user)) ++
        endpoint.passwordFile.toList.map(file => "passwordFile" -> Json.fromString(file.toString))
      val json = base.mapObject(_.add("files",Json.fromString("store")).add("storage",Json.fromString("clickhouse"))
        .add("clickhouse",Json.fromFields(fields)))
      (Config.load(Files.writeString(work.resolve("manure.json"),json.noSpaces)),token)
    }))
  }

  def resource: Resource[IO,Running] = deployment.flatMap { (config,token) =>
    Main.resources(config).map(Running(_,token))
  }

final class ClickHousePayloadHttpSuite extends PayloadHttpContract(ClickHousePayloadHttpLeg):
  test("a refused metadata unit commits neither the receipt nor the stage references") {
    ClickHousePayloadHttpLeg.deployment.use { (config,token) =>
      val bytes = Exact.utf8("atomic naming")
      val hash = SecretCodec.sha256(bytes)
      val path = "atomic.bin"
      val request = InitUpload("atomic",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry(path,false,bytes.length,hash)),
        None,Vector.empty,None,None)
      val identity = new Auth(config.users).authenticate(token).getOrElse(fail("missing owner"))
      val stop = new IllegalStateException("before the receipt commit")
      Main.resources(config).use { running => for
        initialized <- running.artifacts.init(identity,request)
        a = initialized.artifact
        receipt = Receipt(a.id,path,0L,bytes.length,hash)
        refused <- running.metadata.transaction { tx =>
          running.payloads.write(a,path,0L,bytes)
          tx.putReceipt(receipt)
          throw stop
        }.attempt
        receipts <- running.metadata.read(_.receipts(a.id,path))
        valid <- IO.blocking(running.payloads.receiptValid(a,receipt))
        _ <- IO { assert(refused.left.toOption.contains(stop)); assert(receipts.isEmpty); assert(!valid) }
        _ <- running.artifacts.putChunk(identity,a.id,path,0L,bytes,hash)
        recorded <- running.metadata.read(_.receipts(a.id,path))
        validNow <- IO.blocking(running.payloads.receiptValid(a,receipt))
        _ <- IO { assertEquals(recorded,Vector(receipt)); assert(validNow) }
      yield () }
    }.unsafeRunSync()
  }

  test("competing writers, including filesystem placement, are refused; restart retains the upload") {
    ClickHousePayloadHttpLeg.deployment.use { (config,token) =>
      val bytes = Exact.utf8("survives the process")
      val hash = SecretCodec.sha256(bytes)
      val path = "restart.bin"
      val request = InitUpload("restart",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry(path,false,bytes.length,hash)),
        None,Vector.empty,None,None)
      val identity = new Auth(config.users).authenticate(token).getOrElse(fail("missing owner"))
      def refuseFilesystem: IO[Unit] = BackendFixture.temporary.use { directory =>
        val filesystem = config.copy(files=ponygirls.storage.Files.Filesystem,payloadDirectory=Some(directory),
          nativeMode="shared",posixLibrary=Some(sys.env("MANURE_POSIX_LIBRARY")))
        Main.resources(filesystem).use(_ => IO.unit).attempt.map { result =>
          val error = result.left.toOption.getOrElse(fail("filesystem placement opened a store-backed database"))
          assert(Main.failureLine(error)._2.contains("code=payload-placement-conflict"),clue(Main.failureLine(error)._2))
        }
      }
      Main.resources(config).use { running => for
        refused <- Main.resources(config).use(_ => IO.unit).attempt
        _ <- IO {
          val error = refused.left.toOption.getOrElse(fail("a second service acquired the same store"))
          assert(Main.failureLine(error)._2.contains("code=payload-writer-in-use"),clue(Main.failureLine(error)._2))
        }
        initialized <- running.artifacts.init(identity,request)
        id = initialized.artifact.id
        _ <- running.artifacts.putChunk(identity,id,path,0L,bytes,hash)
        _ <- running.artifacts.finish(identity,id)
        _ <- refuseFilesystem
      yield id }.flatMap { id =>
        refuseFilesystem *> Main.resources(config).use(_.artifacts.openContent(id,path,None,None,None).use { (_,opened) => IO.blocking {
          assertEquals(opened.size(),bytes.length.toLong)
          assertEquals(opened.read(0,bytes.length).toVector,bytes.toVector)
        }})
      }
    }.unsafeRunSync()
  }
