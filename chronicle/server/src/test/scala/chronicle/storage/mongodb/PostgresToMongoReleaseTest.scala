package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.storage.transfer.{RootReceipt, SourceStanding, TransferCommandTestInputs}
import chronicle.storage.transfer.TransferPairSupport as Pair
import chronicle.NativeAcceptanceProcess.Entrance
import io.circe.Json
import java.io.{OutputStream, PrintStream}
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.CompletableFuture
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The whole released transfer to MongoDB through `Main.run` with the shipped registry, Store and Files, then the
  * successor served through `Main.run` (Files by its dedicated member `inheritedFiles`), released and served again: the
  * bytes PostgreSQL held are read, new ones written and read on both handles. Its scratch directory and directory
  * placement must pass the production ancestry checks from `/`: in the Nix build sandbox the transfer lane therefore
  * runs under the private-root wrapper (`nix/tests/trusted-root.nix`; the owner's decision Q666). In the native check
  * (chronicle-posix-native, the owner's decision Q674) the command and both servings are processes of the packaged executable
  * ([[NativeAcceptanceProcess]]); in the transfer lane they are `Main.run` in this JVM. */
final class PostgresToMongoReleaseTest extends NativeAcceptanceProcess.Owning {
  // The slower case (Files) completed in 146.6 s on 15 December 2026 and in 144.0 s on 16 December (host loads 12 to
  // 20); the Store case in 55.0 s. Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout: Duration = 450.seconds

  /** A request that is not answered fails after the suite's own limit, instead of waiting silently for it. */
  private def requestLimit: java.time.Duration = java.time.Duration.ofNanos(munitTimeout.toNanos)
  private val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"release pair case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private val jdbc = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits")
  /** A configuration with a static ingest token of `a` (its file private) and a listener of its own. */
  private def tokened(dir: Path)(base: Config): Config = {
    val file = Files.writeString(dir.resolve(s"token-${UUID.randomUUID()}"), Wire.secret())
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
    val port = ModelsMountCases.freePort()
    base.copy(listenPort = port, allowedOrigin = s"http://127.0.0.1:$port",
      staticTokens = List(StaticTokenConfig(UUID.randomUUID(), "a", "release", List(Scope.Ingest), file.toString)))
  }
  private def tokens(c: Config): Json = Json.arr(c.staticTokens.map(t => Json.obj("id" -> Json.fromString(t.id.toString), "userId" -> Json.fromString(t.userId),
    "name" -> Json.fromString(t.name), "scopes" -> Json.arr(Json.fromString("Ingest")), "tokenFile" -> Json.fromString(t.tokenFile)))*)
  /** The serving file of the successor: `c`'s settings on MongoDB, with `placement`'s members. */
  private def serving(c: Config, mongo: MongoFixture, dir: Path, placement: List[(String, Json)]): String = {
    val base = IdentityCases.json(c.copy(staticTokens = Nil), IdentityCases.declared(c)).mapObject(fields => jdbc.foldLeft(fields)(_.remove(_))
      .add("storage", Json.fromString("mongodb")).add("staticTokens", tokens(c))
      .add("mongodb", Json.obj("url" -> Json.fromString(mongo.db.endpoint.uri), "database" -> Json.fromString(mongo.db.endpoint.database)))
      .add("search", Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(5000))))
    Files.writeString(dir.resolve("serve.json"), placement.foldLeft(base)((j, m) => j.mapObject(_.add(m._1, m._2))).noSpaces).toString
  }
  private def migrate(config: Json, dir: Path, id: UUID): (Int, String, List[String]) = {
    val path = Files.writeString(dir.resolve("transfer.json"), config.noSpaces)
    entrance match {
      case native: Entrance.Native => NativeAcceptanceProcess.command(native, bound, "migrate-store", path.toString, "run", id.toString)
      case Entrance.Jvm => IdentityCases.command("migrate-store", path.toString, "run", id.toString)
    }
  }
  /** What the run left in its scratch directory: its lock, and nothing else. */
  private def scratchLeft(scratch: Path): Unit =
    assertEquals(scala.util.Using.resource(Files.list(scratch))(_.iterator().asScala.map(_.getFileName.toString).toSet), Set("lock"), "the scratch directory after the run")

  private def served[A](path: String, c: Config)(use: => A): A = entrance match {
    case native: Entrance.Native => NativeAcceptanceProcess.served(native, path, c.staticTokens.map(t => Files.readString(Path.of(t.tokenFile))), bound)(_ => use)
    case Entrance.Jvm => inProcess(path)(use)
  }
  private def inProcess[A](path: String)(use: => A): A = {
    val listening = new CompletableFuture[Unit]()
    val original = System.out
    System.setOut(new PrintStream(new OutputStream {
      private val line = new StringBuilder
      def write(byte: Int): Unit = {
        original.write(byte)
        if (byte == '\n') { if (line.toString.contains("chronicle listening address=")) listening.complete(()); line.clear() }
        else line.append(byte.toChar)
      }
    }, true))
    try (for {
      fiber <- Main.run(List("serve", path)).start
      ready <- IO.race(IO.fromCompletableFuture(IO(listening)), fiber.join)
      _ <- IO.whenA(ready.isRight)(IO.raiseError(new AssertionError(s"serve ended before it listened: $ready")))
      done <- IO.blocking(use).guarantee(fiber.cancel)
    } yield done).unsafeRunSync() finally System.setOut(original)
  }
  private final class Client(c: Config) extends AutoCloseable {
    private val http = HttpClient.newHttpClient()
    def close(): Unit = http.close()
    private val token = Files.readString(Path.of(c.staticTokens.head.tokenFile))
    private def send(path: String, edit: HttpRequest.Builder => HttpRequest.Builder): HttpResponse[Array[Byte]] =
      http.send(edit(HttpRequest.newBuilder(URI.create(c.allowedOrigin + path)).timeout(requestLimit).header("Origin", c.allowedOrigin)).build(), HttpResponse.BodyHandlers.ofByteArray())
    private def post(path: String, body: Json, headers: (String, String)*) = send(path, b =>
      headers.foldLeft(b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)))((r, h) => r.header(h._1, h._2)))
    private def login(user: String): String =
      post("/api/login", Wire.encode(LoginRequest.codecJson, LoginRequest(user, "synthetic"))).headers().firstValue("Set-Cookie").orElseThrow().takeWhile(_ != ';')
    def ingest(offered: IngestRequest): IngestReceipt = {
      val done = post("/api/ingest", Wire.encode(IngestRequest.codecJson, offered), "Authorization" -> s"Bearer $token")
      assertEquals(done.statusCode(), 200)
      Wire.decode(IngestReceipt.codecJson, Wire.parse(new String(done.body(), UTF_8)))
    }
    def raw(user: String, session: UUID, revision: Int): Either[Int, String] = {
      val cookie = login(user)
      val base = s"/api/raw/$session/$revision"
      val listed = send(base, _.header("Cookie", cookie))
      if (listed.statusCode() != 200) Left(listed.statusCode())
      else {
        val manifest = Wire.decode(RawManifest.codecJson, Wire.parse(new String(listed.body(), UTF_8)))
        Right(new String(send(s"$base/${manifest.files.head.index}", _.header("Cookie", cookie)).body(), UTF_8))
      }
    }
  }
  private def completed(ran: (Int, String, List[String])): Unit = {
    assertEquals(ran._1, 0, ran._3.mkString("\n"))
    assert(ran._2.contains("completed source=retired target=complete"), ran._2)
  }
  /** Serve, release, serve again: `old` reads the same before and after; a write on each handle reads back, the first on the second. */
  private def twice(path: String, c: Config)(old: Client => Unit): Unit = {
    val written = served(path, c) { scala.util.Using.resource(new Client(c)) { client =>
      old(client)
      val offered = Fixtures.snapshot()
      val receipt = client.ingest(offered)
      assertEquals(client.raw("a", receipt.sessionId, receipt.revision), Right(offered.files.head.content))
      offered -> receipt
    }}
    served(path, c) { scala.util.Using.resource(new Client(c)) { client =>
      old(client)
      assertEquals(client.raw("a", written._2.sessionId, written._2.revision), Right(written._1.files.head.content))
      assertEquals(client.raw("c", written._2.sessionId, written._2.revision), Left(404))
      val later = Fixtures.snapshot()
      val receipt = client.ingest(later)
      assertEquals(client.raw("a", receipt.sessionId, receipt.revision), Right(later.files.head.content))
    }}
  }

  test("Store: Main.run migrate-store with the shipped registry, then Main.run serves the successor, releases it and serves again") {
    timed("store") { MongoFixture { mongo => MongoSelectedFixture.directory { dir => Pair.postgres { original =>
      val c = tokened(dir)(original)
      Pair.started(c) { db =>
        val first = Fixtures.snapshot()
        val receipt = new PostgresArchive(db, c).ingest("a", first)
        val binding = Pair.inputs(c, db).binding
        val archive = run(new PostgresTransferFence(db, binding).standing) match {
          case SourceStanding.Active(a) => a
          case other => fail(s"the fresh archive is not Active: $other")
        }
        val scratch = Files.createDirectory(dir.resolve("scratch"), privateMode)
        val transfer = TransferCommandTestInputs.put(TransferCommandTestInputs.put(TransferCommandTestInputs.settings(c, archive, scratch), "staticTokens", tokens(c)),
          "mongodb", Json.obj("url" -> Json.fromString(mongo.db.endpoint.uri), "database" -> Json.fromString(mongo.db.endpoint.database)))
        completed(migrate(transfer, dir, UUID.randomUUID()))
        scratchLeft(scratch)
        // The source's own standing, on a connection opened after the command: the command's line is not the witness.
        val standing = scala.util.Using.resource(new Database(c, db.profiles))(d => run(new PostgresTransferFence(d, binding).standing))
        assert(standing.isInstanceOf[SourceStanding.Retired], s"the source stands as ${standing.getClass.getSimpleName}")
        twice(serving(c, mongo, dir, Nil), c)(client => assertEquals(client.raw("a", receipt.sessionId, receipt.revision), Right(first.files.head.content)))
      }
    }}}}
  }

  test("Files: Main.run migrate-store with the shipped registry, then Main.run serves the inherited directory by inheritedFiles, releases it and serves again") {
    import PostgresToMongoFilesTransferRehearsal.{c2, inWorld}
    timed("files") { MongoFixture { mongo => MongoSelectedFixture.directory { dir =>
      inWorld(mongo, tokened(dir)) { w =>
        val (seeded, _) = w.history()
        val scratch = Files.createDirectory(dir.resolve("scratch"), privateMode)
        val transfer = w.json.hcursor.downField("transfer").focus.get.mapObject(_.add("scratchDirectory", Json.fromString(scratch.toString)))
        completed(migrate(TransferCommandTestInputs.put(TransferCommandTestInputs.put(w.json, "transfer", transfer), "staticTokens", tokens(w.cfg)), dir, w.id.value))
        scratchLeft(scratch)
        // The hand-off stamp in the directory, beside the objects PostgreSQL wrote there.
        assertEquals(PostgresToMongoFilesTransferRehearsal.stampsOf(PostgresToMongoFilesTransferRehearsal.listing(w.root.path)).size, 1, "hand-off stamps")
        // The source's own standing and its hand-off receipt, on a connection opened after the command (the bindings are the world's: its configuration
        // carries the token; the world's own `authority` is built from a file without it): the command's line is not the witness.
        scala.util.Using.resource(new Database(w.cfg, w.db.profiles))(d => run(new PostgresTransferFence(d, w.inputs.binding).rootStanding)) match {
          case (SourceStanding.Retired(_), Some(RootReceipt.Handoff(_))) => ()
          case other => fail(s"the source stands as ${other._1.getClass.getSimpleName}, receipt ${other._2.map(_.getClass.getSimpleName)}")
        }
        val inherited = Json.obj("directory" -> Json.fromString(w.root.path.toString), "pin" -> w.pinJson(w.pin))
        twice(serving(w.cfg, mongo, dir, List("inheritedFiles" -> inherited)), w.cfg)(client =>
          assertEquals(client.raw("a", seeded.s1, 2), Right(c2.raw)))
      }
    }}}
  }

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
}
