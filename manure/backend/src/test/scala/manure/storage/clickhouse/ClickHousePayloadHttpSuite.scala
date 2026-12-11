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

  test("an upload exactly at the scaled file limit can be put, finished, fetched and deleted") {
    import org.http4s.{Header,Method,Request,Status,Uri}
    import org.typelevel.ci.CIString
    import cats.syntax.all.*
    ClickHousePayloadHttpLeg.deployment.use { (base,token) =>
      val chunk = base.limits.chunkBytes
      val bound = 2 * chunk + 1
      val config = base.copy(limits=base.limits.copy(maxFileBytes=bound))
      val identity = new Auth(config.users).authenticate(token).get
      val path = "at-limit.bin"
      val bytes = Array.tabulate(bound)(i => ((i >>> 4) ^ (i >>> 18) ^ i).toByte)
      val sha = SecretCodec.sha256(bytes)
      val input = InitUpload("file limit",ArtifactKind.File,Visibility.Public,Vector(ManifestEntry(path,false,bound,sha)),
        None,Vector.empty,None,None)
      def header(name: String,value: String): Header.Raw = Header.Raw(CIString(name),value)
      def request(method: Method,target: String): Request[IO] =
        Request[IO](method,Uri.unsafeFromString(target)).putHeaders(header("Host",PayloadHttpContract.authority))
      Main.resources(config).use { running => for
        made <- running.artifacts.init(identity,input)
        id = made.artifact.id
        _ <- (0 until bound by chunk).toVector.traverse_ { at =>
          val part = bytes.slice(at,at + chunk)
          val put = request(Method.PUT,s"/api/current/artifacts/$id/chunks?path=$path&offset=$at")
            .withBodyStream(fs2.Stream.chunk(fs2.Chunk.array(part)).covary[IO]).putHeaders(header("Authorization","Bearer " + token),
              header("Content-Type","application/octet-stream"),header("Content-Length",part.length.toString),
              header("X-Chunk-SHA256",SecretCodec.sha256(part)))
          running.http.app.run(put).flatMap(response => response.as[String].map(body => assertEquals(response.status,Status.Ok,clue(body))))
        }
        finished <- running.artifacts.finish(identity,id)
        fetch = request(Method.GET,s"/api/current/artifacts/$id/files/$path/content")
        response <- running.http.app.run(fetch)
        hash <- response.body.compile.to(Array).map(SecretCodec.sha256)
        _ <- running.artifacts.delete(identity,id)
        gone <- running.http.app.run(fetch)
        _ <- IO {
          assertEquals(finished.state,UploadState.Ready)
          assertEquals((response.status,hash,gone.status),(Status.Ok,sha,Status.NotFound))
          assert(!running.payloads.structureComplete(finished,true))
        }
      yield () }
    }.unsafeRunSync()
  }

  test("capabilities advertise the effective ClickHouse store file limit") {
    import org.http4s.{Header,Method,Request,Status,Uri}
    import org.typelevel.ci.CIString
    import manure.{api => wire}
    val body = CurrentWire.encode(wire.ClientEnvelope.codecJson,
      wire.ClientEnvelope(java.util.UUID.randomUUID(),"1.0.0",wire.Command.GetCapabilities())).noSpaces
    val request = Request[IO](Method.POST,Uri.unsafeFromString("/api/current")).withEntity(body).putHeaders(
      Header.Raw(CIString("Content-Type"),"application/json"),Header.Raw(CIString("Host"),PayloadHttpContract.authority))
    ClickHousePayloadHttpLeg.deployment.use { (config,_) =>
      def verify(config: Config,expected: Long): IO[Unit] = Main.resources(config).use { running =>
        running.http.app.run(request).flatMap(response => response.as[String].map { text =>
          assertEquals(response.status,Status.Ok,clue(text))
          val reply = CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(text))
          reply.result match
            case wire.Result.CapabilityInfo(capabilities) => assertEquals(capabilities.maxFileBytes,expected)
            case other => fail(s"expected capabilities, got ${other.getClass.getSimpleName}")
        })
      }
      val smaller = 1048577L
      verify(config,67108864L) *> verify(config.copy(limits=config.limits.copy(maxFileBytes=smaller)),smaller)
    }.unsafeRunSync()
  }
