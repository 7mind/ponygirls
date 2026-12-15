package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.net.InetSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.{Files, Path}
import ponygirls.retrieval.EmbeddingManifest
import ponygirls.storage.Store
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The member `files` of a server file on PostgreSQL and in memory, read at the public entrance (`Main.run`, as
  * `IdentityCases.command` runs it) by the rule the native stores read it by: absent or `"store"` is what a file without it
  * has always been, and `"filesystem"` is refused at the configuration (`config`, before a connection, a directory or a
  * model endpoint is touched) because the uploads of these stores are kept in the store in this revision and a start must not
  * serve them from there silently. A refusal is told by the stage and the code of its one line. */
final class FilesSelectionRefusalTest extends munit.FunSuite {
  import IdentityCases.{declared, json, reported}

  /** The selections of a store that is neither MongoDB nor ClickHouse: the member `storage` of the file, and its choice. */
  private val selections: List[(String, Option[String], Store.AxisChoiceDef)] = List(
    ("storage absent", None, Store.Postgres), ("postgresql", Some("postgresql"), Store.Postgres), ("memory", Some("memory"), Store.Memory))
  /** Every verb that reads a server file (`migrate-store` reads its own, by its own grammar). */
  private val verbs = List("serve", "serve-standby", "migrate", "reseed-claim-order", "search-fill", "search-verify", "count-embedding-change")

  private def text(value: String): Json = Json.fromString(value)
  /** `base` as the file of a selection: `files` and `data_dir` as the case states them, or absent. */
  private def file(base: Json, storage: Option[String], files: Option[Json], dataDir: Option[Path]): Json = base.mapObject { fields =>
    val selected = storage.fold(fields.remove("storage"))(word => fields.add("storage", text(word)))
    val placed = files.fold(selected.remove("files"))(selected.add("files", _))
    dataDir.fold(placed.remove("data_dir"))(path => placed.add("data_dir", text(path.toString)))
  }
  private def config(url: String): Config = {
    val port = TestPorts.free()
    Fixtures.config().copy(jdbcUrl = url, listenPort = port, allowedOrigin = s"http://127.0.0.1:$port", databaseStartWaitMs = 1000)
  }
  private def decoded(content: Json): Config = {
    val read = ConfigFile.parse(content)
    assertEquals(read.nativeStore, None)
    read.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(read.embedding match {
      case EmbeddingBlock.Declared(embedding) => embedding
      case other => fail(s"a declared block was written: $other")
    }), None))
  }
  private def refusal(content: Json): DomainError = intercept[DomainError](ConfigFile.parse(content))
  /** The stage and the code of the one failure line of a run of `Main.run`, with its exit and its lines on standard error. */
  private def answer(arguments: String*): (Int, List[String], Option[(String, String)]) = {
    val (exit, _, lines) = IdentityCases.command(arguments*)
    val told = lines.collectFirst { case line if line.startsWith("chronicle failure ") =>
      "stage=(\\S+) code=(\\S+)".r.findFirstMatchIn(line).map(m => m.group(1) -> m.group(2)).get }
    (exit, lines, told)
  }
  private def scratch[A](use: Path => A): A = {
    val parent = Files.createTempDirectory("chronicle-files-selection-")
    try use(parent) finally { List("absent", "held").foreach(name => Files.deleteIfExists(parent.resolve(name))); Files.deleteIfExists(parent) }
  }

  test("a file without files, and one with files: store, decode on PostgreSQL and in memory to what they state; data_dir beside it is unread") {
    val c = config("jdbc:postgresql://127.0.0.1:1/unused")
    val base = json(c, declared(c))
    for ((label, storage, choice) <- selections) {
      val absent = decoded(file(base, storage, None, None))
      assertEquals(absent, c, label)
      assertEquals(ConfigFile.parse(file(base, storage, None, None)).storage, choice, label)
      assertEquals(decoded(file(base, storage, Some(text("store")), None)), absent, label)
      // The directory beside the store placement stays unread, as on the native stores in store mode.
      assertEquals(decoded(file(base, storage, Some(text("store")), Some(Path.of("not/absolute")))), absent, label)
      assertEquals(decoded(file(base, storage, None, Some(Path.of("not/absolute")))), absent, label)
    }
  }

  test("an unknown word, null and another type of files are invalid files, as on the native stores") {
    val c = config("jdbc:postgresql://127.0.0.1:1/unused")
    val base = json(c, declared(c))
    for ((label, storage, _) <- selections; bad <- List(text("disk"), text("Filesystem"), text(""), Json.Null, Json.fromInt(1), Json.True, Json.arr(text("store")), Json.obj())) {
      val failure = refusal(file(base, storage, Some(bad), None))
      assertEquals((failure.code, failure.detail), ("config", NativeStoreSettings.invalid("files")), s"$label $bad")
    }
  }

  test("files: filesystem is refused at the configuration, with or without a data_dir, and the file decodes without that member") {
    scratch { parent =>
      val c = config("jdbc:postgresql://127.0.0.1:1/unused")
      val base = json(c, declared(c))
      for ((label, storage, _) <- selections; dataDir <- List(None, Some(parent.resolve("absent")), Some(parent))) {
        val failure = refusal(file(base, storage, Some(text("filesystem")), dataDir))
        assertEquals(failure.code, "config", s"$label $dataDir")
        // The store's own reason reaches the failure (taken from its definition), not the reader's generic one.
        assertEquals(failure.detail, NativeStoreSettings.filesystemNotSelectable, s"$label $dataDir")
        dataDir.foreach(path => assert(!failure.detail.contains(path.toString), s"$label: the reason names the directory"))
        // Only the member selects the refusal: the same file without it decodes.
        assertEquals(decoded(file(base, storage, None, dataDir)), c, s"$label $dataDir")
      }
      assertEquals(Files.list(parent).iterator.asScala.toList, Nil)
    }
  }

  for ((label, storage, _) <- selections)
    test(s"$label: files: filesystem is refused by every verb that reads a server file, before a connection, a directory or a model endpoint is touched") {
      // The JDBC endpoint the file names is a listener of this case, whose backlog would hold any connection a verb made.
      Using.resource(ServerSocketChannel.open()) { endpoint =>
        endpoint.bind(new InetSocketAddress("127.0.0.1", 0)).configureBlocking(false)
        ProviderStub.resource.use { stub => IO.blocking { scratch { parent =>
          val absent = parent.resolve("absent")
          val held = Files.createDirectory(parent.resolve("held"))
          val c = stub.configure(config(s"jdbc:postgresql://127.0.0.1:${endpoint.socket.getLocalPort}/chronicle"))
          // The identity is reported: a start that went on would ask the service, which answers nothing.
          val base = json(c, reported(c, stub.manifestUrl))
          for (dataDir <- List(None, Some(absent), Some(held)); verb <- verbs)
            IdentityCases.written(file(base, storage, Some(text("filesystem")), dataDir)) { path =>
              val (exit, lines, told) = answer(verb, path)
              assertEquals((exit, lines.size, told), (1, 1, Some("config" -> "config")), s"$verb $dataDir")
              dataDir.foreach(where => assert(!lines.head.contains(where.toString), s"$verb: the line names the directory"))
            }
          assert(!Files.exists(absent), "a directory was created")
          assertEquals(Files.list(held).iterator.asScala.toList, Nil)
          assertEquals((stub.manifestCalls.get, stub.embeddingCalls.get, stub.chatCalls.get), (0, 0, 0))
          assert(endpoint.accept() == null, "a verb connected to the endpoint of the file")
          // The listener holds what connects to it: a connection made by a verb would have been seen above.
          Using.resource(new java.net.Socket("127.0.0.1", endpoint.socket.getLocalPort))(_ => assert(endpoint.accept() != null, "the listener holds no connection"))
        }}}.unsafeRunSync()
      }
    }
}
