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
