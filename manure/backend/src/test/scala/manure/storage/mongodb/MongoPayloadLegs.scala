package manure.storage.mongodb

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import com.mongodb.client.MongoClients
import io.circe.Json
import java.nio.file.Files
import manure.*
import org.http4s.{Header,Method,Request,Status,Uri}
import org.typelevel.ci.CIString
import ponygirls.mongodb.{MongoStore,OwnedMongo,ServerSuite,TestDatabase}
import scala.util.Using

private[mongodb] object MongoPayloadLeg extends PayloadsContract.Persistent:
  def database: Resource[IO,TestDatabase] =
    Resource.make(IO.blocking(new TestDatabase(OwnedMongo.required)))(db => IO.blocking(db.close()))
  def owned: Resource[IO,Resource[IO,Payloads]] = database.map { db =>
    MongoStore.resource(db.endpoint,ServerSuite.Limits,"manure-payloads-test")
      .flatMap(MongoPayloads.guarded(_,PayloadsContract.limits))
  }

final class MongoPayloadsSuite extends PayloadsContract(MongoPayloadLeg)

private[mongodb] object MongoPayloadHttpLeg extends PayloadHttpContract.Leg:
  def configured: Resource[IO,(Config,String)] = for
    db <- MongoPayloadLeg.database
    payloads = MongoPayloadRows.endpoint(db.endpoint)
    _ <- Resource.onFinalize(IO.blocking {
      Using.resource(MongoClients.create(db.server.uri))(_.getDatabase(payloads.database).drop())
    })
    (work,base,token) <- PayloadHttpContract.configuration
    config <- Resource.eval(IO.blocking {
      val json = base.mapObject(_.add("files",Json.fromString("store")).add("storage",Json.fromString("mongodb"))
        .add("mongodb",Json.obj("uri" -> Json.fromString(db.endpoint.uri),"database" -> Json.fromString(db.name))))
      Config.load(Files.writeString(work.resolve("server.json"),json.noSpaces))
    })
  yield (config,token)
  def resource: Resource[IO,PayloadHttpContract.Running] =
    configured.flatMap((config,token) => Main.resources(config).map(PayloadHttpContract.Running(_,token)))

final class MongoPayloadHttpSuite extends PayloadHttpContract(MongoPayloadHttpLeg):
  test("a file at the scaled bound uploads, honors its receipt limit across chunk-size changes, fetches and deletes") {
    MongoPayloadHttpLeg.configured.use { (original,token) =>
      val chunk = 262144
      val limit = 786432
      val file = Array.tabulate(limit)(i => (i % 251).toByte)
      val path = "at-bound.bin"
      val config = original.copy(limits=original.limits.copy(maxFileBytes=limit,maxArtifactBytes=limit,maxFilesPerArtifact=1,chunkBytes=chunk))
      val identity = new Auth(config.users).authenticate(token).getOrElse(fail("fixture token not accepted"))
      def host = Header.Raw(CIString("Host"),PayloadHttpContract.authority)
      Main.resources(config).use { r => for
        made <- r.artifacts.init(identity,InitUpload("at bound",ArtifactKind.File,Visibility.Public,
          Vector(ManifestEntry(path,false,limit,SecretCodec.sha256(file))),None,Vector.empty,None,None))
        a = made.artifact
        _ <- (0 until limit by chunk).foldLeft(IO.unit) { (prior,offset) =>
          val bytes = file.slice(offset,offset+chunk)
          val req = Request[IO](Method.PUT,Uri.unsafeFromString(s"/api/current/artifacts/${a.id}/chunks?path=$path&offset=$offset"))
            .withBodyStream(fs2.Stream.chunk(fs2.Chunk.array(bytes)).covary[IO]).putHeaders(host,
              Header.Raw(CIString("Authorization"),s"Bearer $token"),Header.Raw(CIString("Content-Type"),"application/octet-stream"),
              Header.Raw(CIString("Content-Length"),bytes.length.toString),Header.Raw(CIString("X-Chunk-SHA256"),SecretCodec.sha256(bytes)))
          prior *> r.http.app.run(req).flatMap { response => response.as[String].map { text =>
            assertEquals(response.status,Status.Ok,clue(text))
            val received = CurrentWire.decode(manure.api.ChunkReceipt.codecJson,CurrentWire.parse(text)).receivedBytes
            assertEquals(received,(offset+chunk).toLong)
          }}
        }
      yield a }.flatMap { a =>
        val changedChunk = 393216
        val changed = config.copy(limits=config.limits.copy(chunkBytes=changedChunk))
        Main.resources(changed).use { r =>
          val overlap = file.drop(changedChunk).map(b => (b ^ 1).toByte)
          val fetch = Request[IO](Method.GET,Uri.unsafeFromString(s"/api/current/artifacts/${a.id}/files/$path/content")).putHeaders(host)
          for
            refused <- r.artifacts.putChunk(identity,a.id,path,changedChunk,overlap,SecretCodec.sha256(overlap)).attempt
            receipts <- r.metadata.read(_.receipts(a.id,path))
            _ <- IO.blocking {
              assertEquals(refused.left.toOption.collect { case e: DomainError => e.code },Some("restart-upload-required"))
              assertEquals(receipts.map(_.offset),Vector(0L,262144L,524288L))
              assert(receipts.forall(r.payloads.receiptValid(a,_)),"the refused overlap invalidated an acknowledged receipt")
              assert(r.payloads.complete(a,false),"the refused overlap changed the staged bytes")
            }
            ready <- r.artifacts.finish(identity,a.id)
            response <- r.http.app.run(fetch)
            bytes <- response.body.compile.toVector
            _ <- r.artifacts.delete(identity,a.id)
            gone <- r.http.app.run(fetch)
            _ <- IO.blocking {
              assertEquals(ready.state,UploadState.Ready)
              assertEquals((response.status,bytes,gone.status),(Status.Ok,file.toVector,Status.NotFound))
              assert(!r.payloads.structureComplete(a,true))
            }
          yield ()
        }
      }
    }.unsafeRunSync()
  }

  test("a second serving graph on independent Mongo clients is locked; after shutdown HTTP reads the same bytes") {
    MongoPayloadHttpLeg.configured.use { (config,token) =>
      val path = "restart.bin"
      val bytes = Exact.utf8("on disk at the store")
      val sha = SecretCodec.sha256(bytes)
      val identity = new Auth(config.users).authenticate(token).getOrElse(fail("fixture token not accepted"))
      Main.resources(config).use { first => for
        refused <- Main.resources(config).use(_ => IO.unit).attempt
        _ <- IO {
          val (_,line) = Main.failureLine(refused.swap.toOption.getOrElse(fail("a second service started")))
          assert(line.contains("code=payload-store-locked"),clue(line))
        }
        initialized <- first.artifacts.init(identity,InitUpload("restart",ArtifactKind.File,Visibility.Public,
          Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector.empty,None,None))
        id = initialized.artifact.id
        _ <- first.artifacts.putChunk(identity,id,path,0L,bytes,sha)
        _ <- first.artifacts.finish(identity,id)
      yield id }.flatMap { id =>
        Main.resources(config).use { reopened =>
          val req = Request[IO](Method.GET,Uri.unsafeFromString(s"/api/current/artifacts/$id/files/$path/content"))
            .putHeaders(Header.Raw(CIString("Host"),PayloadHttpContract.authority))
          for
            response <- reopened.http.app.run(req)
            received <- response.body.compile.toVector
            _ <- IO(assertEquals((response.status,received),(Status.Ok,bytes.toVector)))
          yield ()
        }
      }
    }.unsafeRunSync()
  }
