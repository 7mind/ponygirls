package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Config, DomainError, Fixtures, IdentityCases, ProviderStub}
import io.circe.Json
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import scala.util.Using

/** MongoDB's present standing at the public entry point ([[MongoRelease]]): every verb of `Main.run` refuses a MongoDB selection in
  * `config`, with the selector's own refusal, before any other member is read and before anything is contacted. The
  * shipped transfer slots are pinned by MongoDB's own pair cases. MongoDB's release changes this case. */
final class MongoReleaseTest extends munit.FunSuite {
  import IdentityCases.{json, reported, written}
  private val refusal = List(s"""chronicle failure stage=config code=config error=DomainError message="${MongoRelease.Unbuilt}"""")
  private val verbs = List(List("serve"), List("serve-standby"), List("migrate"), List("reseed-claim-order"), List("search-fill"),
    List("search-verify"), List("search-verify", "pieces"), List("count-embedding-change"))
  private val database = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits")

  test("every verb refuses a MongoDB selection in config, reading nothing past the selector and contacting nothing") {
    // The endpoint the file names: a listener of this case, whose backlog would hold any connection a verb made.
    Using.resource(ServerSocketChannel.open()) { endpoint =>
      endpoint.bind(new InetSocketAddress("127.0.0.1", 0)).configureBlocking(false)
      val port = endpoint.socket.getLocalPort
      ProviderStub.resource.use { stub => IO.blocking {
        val config = stub.configure(Fixtures.config())
        val section = Json.obj("url" -> Json.fromString(s"mongodb://127.0.0.1:${port}/?replicaSet=owned"), "database" -> Json.fromString("archive"))
        val search = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(250))
        // A complete file whose identity a provider reports, and the selector alone: every other member absent.
        val complete = json(config, reported(config, stub.manifestUrl)).mapObject(fields => database.foldLeft(fields)(_.remove(_))
          .add("storage", Json.fromString("mongodb")).add("mongodb", section).add("search", search))
        List(complete, Json.obj("storage" -> Json.fromString("mongodb"))).foreach { input => written(input) { path =>
          verbs.foreach { verb =>
            val (code, out, lines) = IdentityCases.command((verb.head :: path :: verb.tail)*)
            assertEquals((code, lines), (1, refusal), verb)
            // Nothing on standard output but the report that search-verify always closes with.
            if (verb.head != "search-verify") assertEquals(out, "", verb)
          }
          // MongoDB's own verbs are no verbs of the shipped entry point: its usage, and no failure line.
          List("search-verify-held", "collect-store").foreach { verb =>
            val (code, out, lines) = IdentityCases.command(verb, path)
            assertEquals((code, lines), (1, Nil), verb)
            assert(out.nonEmpty, verb)
          }
          assertEquals(intercept[DomainError](Config.load(path)).code, "config")
        }}
        assertEquals(stub.manifestCalls.get, 0)
        assert(endpoint.accept() == null, "a verb connected to the selected endpoint")
      }}.unsafeRunSync()
    }
  }
}
