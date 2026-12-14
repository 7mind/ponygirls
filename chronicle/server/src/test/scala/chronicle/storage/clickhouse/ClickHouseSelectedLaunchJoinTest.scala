package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import chronicle.api.*
import org.http4s.ember.client.EmberClientBuilder
import ponygirls.clickhouse.EngineConfig

/** The selected ClickHouse launcher joined to the declared first start: it probes once, classifies once and takes exactly one
  * route. The cases go through the production module and a configuration file, as the process does. */
final class ClickHouseSelectedLaunchJoinTest extends ClickHouseAdmissionLoad {
  import ClickHouseSelectedFixture.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  private def ingest(running: Running, client: org.http4s.client.Client[IO], request: IngestRequest): IO[(IngestReceipt, String)] = {
    val http = new Listener(running, client)
    for {
      cookie <- http.login()
      token <- http.token(cookie)
      json <- http.post("/api/ingest", Some(Wire.encode(IngestRequest.codecJson, request)), token)
      receipt = Wire.decode(IngestReceipt.codecJson, json)
      raw <- http.raw(receipt, cookie)
    } yield (receipt, raw)
  }

  test("a fresh database with a declared configuration is started by the selected launcher, and reopened with its bytes") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      val request = Fixtures.snapshot()
      file(config, fixture.db.endpoint, None) { path =>
        EmberClientBuilder.default[IO].build.use { client =>
          for {
            first <- serve(path).use(running => ingest(running, client, request))
            _ <- IO(assertEquals(first._2, request.files.head.content))
            again <- serve(path).use { running =>
              val http = new Listener(running, client)
              http.login().flatMap(http.raw(first._1, _))
            }
          } yield assertEquals(again, request.files.head.content)
        }.unsafeRunSync()
      }
    }
  }

  test("an archive kept by the declared start is reopened by the selected launcher") {
    ClickHouseFixture { fixture =>
      val config = settings(Fixtures.config())
      val content = UploadFixtures.header(3) ++ UploadFixtures.pi("u", "s", "user", "kept archive λ", 1)
      val engine = EngineConfig.production(fixture.db.endpoint)
      val resolution = EmbeddingResolution.declared(config, None)
      val receipt = ClickHouseDeclaredBootstrap.start(engine, config, resolution, Placement.InStore).use { ready =>
        IO.blocking {
          val uploads = ready.native.uploadStore(UploadPolicy.production)
          val opened = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None))
          UploadFixtures.send(uploads, "a", opened.uploadId, UploadFixtures.part(0, content))
          uploads.commit("a", opened.uploadId)
        }
      }.unsafeRunSync()
      file(config, fixture.db.endpoint, None) { path =>
        EmberClientBuilder.default[IO].build.use { client =>
          serve(path).use { running =>
            val http = new Listener(running, client)
            http.login().flatMap(http.raw(receipt, _))
          }
        }.map(raw => assertEquals(raw, content.raw)).unsafeRunSync()
      }
    }
  }
}
