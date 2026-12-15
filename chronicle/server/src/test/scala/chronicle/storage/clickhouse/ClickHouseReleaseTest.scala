package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.transfer.Manifest.Bounds
import io.circe.Json
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.FaultProxy
import ponygirls.retrieval.EmbeddingManifest
import ponygirls.runtime.StartFailure.unstage
import scala.util.Using

/** ClickHouse at the public entry point (`Main.run`, [[ClickHouseRelease]]): a ClickHouse configuration takes the store's own
  * route; what that route does not offer is refused typed before anything is contacted; an inherited directory serves only;
  * a completed import answers its stopped verbs with their codes. A refusal is told by its stage and code, never its message. */
final class ClickHouseReleaseTest extends ClickHouseAdmissionLoad {
  import ClickHouseSelectedFixture.*
  import IdentityCases.{json, reported, written}

  override val munitTimeout = ClickHouseAdapter.LegBound

  private val database = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits")
  /** The stage and the code of each line a command printed. */
  private def staged(lines: List[String]): List[(String, String)] = lines.map { line =>
    val fields = line.split(' ').toList
    (fields.find(_.startsWith("stage=")).getOrElse(line), fields.find(_.startsWith("code=")).getOrElse(line))
  }
  private def refused(stage: String, code: String): List[(String, String)] = List(s"stage=$stage" -> s"code=$code")
  private def resolved(path: String): Config = {
    val parsed = DarkStoreProcess.read(path)
    parsed.embedding match {
      case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
      case _: EmbeddingBlock.Reported => fail("the case requires a declared identity")
    }
  }
  private def code(error: Throwable): String = error match {
    case refusal: DomainError => refusal.code
    case ClickHouseCollectionControl.Refused(reason) => reason.code
    case other => other.getClass.getName
  }

  test("a ClickHouse configuration takes the store's own route; standby and PostgreSQL's verbs are refused config, a reported identity too, before any contact") {
    // The endpoint the file names: a listener of this case, whose backlog would hold any connection a verb made.
    Using.resource(ServerSocketChannel.open()) { endpoint =>
      endpoint.bind(new InetSocketAddress("127.0.0.1", 0)).configureBlocking(false)
      val port = endpoint.socket.getLocalPort
      ProviderStub.resource.use { stub => IO.blocking {
        val config = stub.configure(Fixtures.config())
        val section = Json.obj("url" -> Json.fromString(s"http://127.0.0.1:${port}"), "database" -> Json.fromString("archive"), "user" -> Json.fromString("fixture"))
        val search = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(250))
        def selected(embedding: Json) = json(config, embedding).mapObject(fields => database.foldLeft(fields)(_.remove(_))
          .add("storage", Json.fromString("clickhouse")).add("clickhouse", section).add("search", search))
        val own = List(List("serve"), List("search-fill"), List("search-verify"), List("search-verify", "pieces"), List("search-verify-held"), List("collect-store"))
        val postgres = List("migrate", "reseed-claim-order", "count-embedding-change")
        def answers(path: String, verbs: List[List[String]], expected: List[String] => List[(String, String)]): Unit = verbs.foreach { verb =>
          val (exit, out, lines) = IdentityCases.command((verb.head :: path :: verb.tail)*)
          assertEquals((exit, staged(lines)), (1, expected(verb)), verb)
          assertEquals(out, "", verb)
        }
        // A reported identity is refused at its stage, before the database is waited for (owner's rule, Q660).
        written(selected(reported(config, stub.manifestUrl))) { path =>
          answers(path, own, _ => refused("identity", "config"))
          answers(path, List("serve-standby") :: postgres.map(List(_)), verb => refused(verb.head, "config"))
        }
        written(selected(IdentityCases.declared(config))) { path =>
          answers(path, List("serve-standby") :: postgres.map(List(_)), verb => refused(verb.head, "config"))
          answers(path, List(List("collect-store", "now"), List("search-verify-held", "now")), verb => refused(verb.head, "invalid"))
        }
        // The selector alone: the reader names the missing section; the store's own verbs are no verbs of an unread file.
        written(Json.obj("storage" -> Json.fromString("clickhouse"))) { path =>
          answers(path, List("serve") :: List("serve-standby") :: postgres.map(List(_)), _ => refused("config", "config"))
          List("search-verify-held", "collect-store").foreach { verb =>
            val (exit, out, lines) = IdentityCases.command(verb, path)
            assertEquals((exit, lines), (1, Nil), verb)
            assert(out.nonEmpty, verb)
          }
        }
        assertEquals(stub.manifestCalls.get, 0)
        assert(endpoint.accept() == null, "a verb connected to the selected endpoint")
      }}.unsafeRunSync()
    }
  }

  test("an inherited directory answers store-serving-only to the strict verbs and collection-unavailable to collect-store, before the directory or the database is touched") {
    ClickHouseFixture { fixture => Using.resource(new FaultProxy(fixture.db.endpoint.uri)) { proxy =>
      val config = settings(Fixtures.config())
      file(config, fixture.db.endpoint.copy(uri = proxy.uri), None) { path =>
        val parsed = DarkStoreProcess.read(path)
        val ordinary = parsed.nativeStore match {
          case Some(found: NativeStoreSettings.ClickHouse) => found
          case other => fail(s"not a ClickHouse file: $other")
        }
        val absent = Path.of(path).getParent.resolve("inherited")
        val pin = RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L)
        val launch = ClickHouseSelectedStore.launch(parsed, ordinary.copy(placement = Placement.Inherited(absent, pin, Bounds.Production)))
        val trusted = resolved(path)
        val strict = List(StoreLaunch.Command("search-fill", Nil), StoreLaunch.Command("search-verify", Nil),
          StoreLaunch.Command("search-verify", List("pieces")), StoreLaunch.Command("search-verify-held", Nil))
        (strict.map(_ -> "store-serving-only") :+ (StoreLaunch.Command("collect-store", Nil) -> "collection-unavailable")).foreach { (command, expected) =>
          // The command as `Main.strict` runs it: admission, then the observation and the strict continuation.
          val answer = (launch.admit(command) *> launch.waited.use(identity).flatMap { observed =>
            observed.resolve(EmbeddingResolution.declared(trusted, observed.saved)).strict(trusted, command, _ => ()).use(identity)
          }).attempt.unsafeRunSync()
          assertEquals(answer.left.map(code), Left(expected), command)
        }
        assertEquals(proxy.calls, Nil)
        assert(!Files.exists(absent), "the directory was made")
      }
    }}
  }

  test("a completed Store import before its first serving: the public entrance answers each stopped verb with its code, and writes nothing") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new ClickHouseSelectedImportedFixture.Import(f, resolved(path), Bounds.Production, None)
        world.complete()
        val before = f.db.rows("SELECT max(seq) AS head FROM control").head.whole("head")
        val verbs = List(List("search-fill"), List("search-verify"), List("search-verify", "pieces"), List("search-verify-held"))
        // What the dark entrance answers, by type: the evidence of what the process line had to name.
        (verbs :+ List("collect-store")).foreach { verb =>
          val answer = DarkStoreProcess.command(path, StoreModules.production, StoreLaunch.Command(verb.head, verb.tail), EmbeddingIdentity.Watch.production, _ => ())
            .attempt.unsafeRunSync()
          println(s"release: unserved import, dark entrance, $verb answers ${answer.left.map(error => unstage(error) match { case (where, _, cause) => s"stage=$where ${cause.getClass.getName} ${code(cause)}" })}")
        }
        verbs.foreach { verb =>
          val (exit, _, lines) = IdentityCases.command((verb.head :: path :: verb.tail)*)
          assertEquals((exit, staged(lines)), (1, refused(verb.head, "config")), verb)
        }
        val (exit, out, lines) = IdentityCases.command("collect-store", path)
        assertEquals((exit, out, staged(lines)), (1, "", refused("collect-store", "collection-manifest-binding")))
        assertEquals(f.db.rows("SELECT max(seq) AS head FROM control").head.whole("head"), before, "a stopped verb wrote")
      }
    }
  }
}
