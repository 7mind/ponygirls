package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.storage.files.FileLayout
import chronicle.storage.mongodb.MongoOwnedRoleFixture.Privilege
import io.circe.Json
import java.io.{OutputStream, PrintStream}
import java.lang.management.ManagementFactory
import java.net.{InetSocketAddress, URI}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.channels.ServerSocketChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.CompletableFuture
import scala.util.Using

/** MongoDB at the public entry point (`Main.run`, the shipped registry and selector, [[MongoRelease]]): what each verb answers
  * before anything is contacted, a declared configuration that serves on either ordinary placement, is released and serves again,
  * and a start the server refuses for a missing privilege. A refusal is told by the stage and the code of its one line. */
final class MongoReleaseTest extends munit.FunSuite {
  import IdentityCases.{json, reported, written}
  import MongoSelectedFixture.{config, directory, disk}

  private def timed(name: String)(run: => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val (load, start) = (host.getSystemLoadAverage, System.nanoTime())
    try run finally println(f"MongoDB release $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
  /** The stage and the code of the one failure line of a run of `Main.run`, and its exit. */
  private def answer(arguments: String*): (Int, Option[(String, String)]) = {
    val (code, _, lines) = IdentityCases.command(arguments*)
    code -> lines.collectFirst { case line if line.startsWith("chronicle failure ") =>
      "stage=(\\S+) code=(\\S+)".r.findFirstMatchIn(line).map(m => m.group(1) -> m.group(2)).get }
  }
  private val jdbc = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits")
  private def native(base: Json, url: String, database: String, login: List[(String, Json)] = Nil): Json = base.mapObject(fields =>
    jdbc.foldLeft(fields)(_.remove(_)).add("storage", Json.fromString("mongodb"))
      .add("mongodb", Json.obj((List("url" -> Json.fromString(url), "database" -> Json.fromString(database)) ++ login)*))
      .add("search", Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(5000))))
  private def pin(dir: Path): Json = Json.obj("directory" -> Json.fromString(dir.toString), "pin" -> Json.obj("version" -> Json.fromInt(FileLayout.Version),
    "archive" -> Json.fromString(UUID.randomUUID().toString), "nonce" -> Json.fromString(UUID.randomUUID().toString), "device" -> Json.fromInt(1), "inode" -> Json.fromInt(1)))

  test("before any contact: a reported identity, a malformed inherited directory, standby, the PostgreSQL verbs and collect-store are refused typed") {
    timed("admission") { Using.resource(ServerSocketChannel.open()) { endpoint =>
      // The endpoint the files name: a listener of this case, whose backlog would hold any connection a verb made.
      endpoint.bind(new InetSocketAddress("127.0.0.1", 0)).configureBlocking(false)
      val url = s"mongodb://127.0.0.1:${endpoint.socket.getLocalPort}/?replicaSet=owned"
      ProviderStub.resource.use { stub => IO.blocking { directory { dir =>
        val c = stub.configure(config())
        val declared = native(json(c, IdentityCases.declared(c)), url, "archive")
        written(native(json(c, reported(c, stub.manifestUrl)), url, "archive")) { path =>
          for (verb <- List("serve", "search-verify", "search-verify-held", "search-fill", "collect-store"))
            assertEquals(answer(verb, path), (1, Some("config" -> "config")), verb)
        }
        for (bad <- List(declared.mapObject(_.add("inheritedFiles", Json.obj("directory" -> Json.fromString(dir.toString)))),
            declared.mapObject(_.add("inheritedFiles", pin(dir)).add("files", Json.fromString("filesystem")).add("data_dir", Json.fromString(dir.toString)))))
          written(bad)(path => assertEquals(answer("serve", path), (1, Some("config" -> "config"))))
        written(declared) { path =>
          val expected = List(
            List("serve-standby", path) -> ("serve-standby" -> "config"),
            List("migrate", path) -> ("migrate" -> "config"),
            List("reseed-claim-order", path) -> ("reseed-claim-order" -> "config"),
            List("count-embedding-change", path, "not-a-profile") -> ("count-embedding-change" -> "invalid"),
            List("count-embedding-change", path) -> ("count-embedding-change" -> "config"),
            List("search-fill", path, "soon") -> ("config" -> "config"),
            List("search-verify-held", path, "more") -> ("search-verify-held" -> "invalid"),
            List("collect-store", path, "now") -> ("collect-store" -> "invalid"),
            List("collect-store", path) -> ("collect-store" -> "collection-unavailable"))
          assertEquals(expected.map((args, _) => args -> answer(args*)), expected.map((args, told) => args -> (1, Some(told))))
        }
        assertEquals(stub.manifestCalls.get, 0)
        assert(endpoint.accept() == null, "a verb connected to the selected endpoint")
      }}}.unsafeRunSync()
    }}
  }

  /** `Main.run serve PATH` on a fiber of its own, its standard output watched for the listener's line: `use` runs while it listens,
    * then the process is released (cancelled, as TERM ends it). */
  private def serving[A](path: String)(use: => A): A = {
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
  /** A browser and a token holder of one serving: its connections are closed before the listener is released (`close`), so the
    * release does not wait for idle sockets to drain. */
  private final class Client(c: Config, token: String) extends AutoCloseable {
    private val http = HttpClient.newHttpClient()
    def close(): Unit = http.close()
    private def send(path: String, edit: HttpRequest.Builder => HttpRequest.Builder): HttpResponse[Array[Byte]] =
      http.send(edit(HttpRequest.newBuilder(URI.create(c.allowedOrigin + path)).header("Origin", c.allowedOrigin)).build(), HttpResponse.BodyHandlers.ofByteArray())
    private def post(path: String, body: Json, headers: (String, String)*) = send(path, b =>
      headers.foldLeft(b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)))((r, h) => r.header(h._1, h._2)))
    def login(user: String): String =
      post("/api/login", Wire.encode(LoginRequest.codecJson, LoginRequest(user, "synthetic"))).headers().firstValue("Set-Cookie").orElseThrow().takeWhile(_ != ';')
    def ingest(offered: IngestRequest): IngestReceipt = {
      val done = post("/api/ingest", Wire.encode(IngestRequest.codecJson, offered), "Authorization" -> s"Bearer $token")
      assertEquals(done.statusCode(), 200)
      Wire.decode(IngestReceipt.codecJson, Wire.parse(new String(done.body(), UTF_8)))
    }
    /** The bytes of the receipt's first file as `user` reads them, or the status of a refusal. */
    def raw(user: String, receipt: IngestReceipt): Either[Int, Vector[Byte]] = {
      val cookie = "Cookie" -> login(user)
      val base = s"/api/raw/${receipt.sessionId}/${receipt.revision}"
      val listed = send(base, _.header(cookie._1, cookie._2))
      if (listed.statusCode() != 200) Left(listed.statusCode())
      else {
        val manifest = Wire.decode(RawManifest.codecJson, Wire.parse(new String(listed.body(), UTF_8)))
        Right(send(s"$base/${manifest.files.head.index}", _.header(cookie._1, cookie._2)).body().toVector)
      }
    }
  }

  for (placement <- List("store", "filesystem"))
  test(s"a declared MongoDB configuration serves through Main.run ($placement placement), is released and serves again; the stopped verbs answer") {
    timed(s"serve, release, serve again ($placement)") { MongoFixture { f => directory { dir =>
      val c = config()
      val secret = Wire.secret()
      val tokenFile = Files.writeString(dir.resolve("token"), secret)
      Files.setPosixFilePermissions(tokenFile, PosixFilePermissions.fromString("rw-------"))
      val token = Json.obj("id" -> Json.fromString(UUID.randomUUID().toString), "userId" -> Json.fromString("a"), "name" -> Json.fromString("release"),
        "scopes" -> Json.arr(Json.fromString("Ingest")), "tokenFile" -> Json.fromString(tokenFile.toString))
      val base = native(json(c, IdentityCases.declared(c)), f.db.endpoint.uri, f.db.endpoint.database).mapObject(_.add("staticTokens", Json.arr(token)))
      val placed = if (placement == "store") base else base.mapObject(_.add("files", Json.fromString("filesystem")).add("data_dir", Json.fromString(disk(dir, "data").toString)))
      val path = Files.writeString(dir.resolve("store.json"), placed.noSpaces).toString
      val (first, offered) = (Fixtures.snapshot(), Fixtures.snapshot())
      val receipt = serving(path) { Using.resource(new Client(c, secret)) { client =>
        val receipt = client.ingest(first)
        assertEquals(client.raw("a", receipt), Right(first.files.head.content.getBytes(UTF_8).toVector))
        receipt
      }}
      // Stopped: the strict verbs read what was served; collect-store has no stopped-store authority; standby is not offered.
      assertEquals(IdentityCases.command("search-verify", path)._1, 0)
      assertEquals(IdentityCases.command("search-verify-held", path)._1, 0)
      assertEquals(answer("collect-store", path), (1, Some("collect-store" -> "collection-unavailable")))
      assertEquals(answer("serve-standby", path), (1, Some("serve-standby" -> "config")))
      serving(path) { Using.resource(new Client(c, secret)) { client =>
        assertEquals(client.raw("a", receipt), Right(first.files.head.content.getBytes(UTF_8).toVector))
        assertEquals(client.raw("b", receipt), Left(404))
        val later = client.ingest(offered)
        assertEquals(client.raw("a", later), Right(offered.files.head.content.getBytes(UTF_8).toVector))
      }}
      // The same database selected as an inherited directory takes the imported entrance, which finds no completed import.
      written(placed.mapObject(_.remove("files").remove("data_dir").add("inheritedFiles", pin(disk(dir, "inherited"))))) { inherited =>
        assertEquals(answer("search-verify", inherited), (1, Some("identity" -> "conflict")))
      }
    }}}
  }

  test("a start the server refuses for a privilege the principal lacks is store-grants on every route; with the grant it serves") {
    timed("store-grants") { Using.resource(MongoOwnedRoleFixture.start()) { server =>
      val actions = List("find", "insert", "update", "remove", "listCollections", "listIndexes")
      val database = server.newDatabase()
      val principal = server.principal(database, Nil, List(Privilege("", actions)))
      val c = config()
      val login = List("user" -> Json.fromString(principal.user), "passwordFile" -> Json.fromString(principal.passwordFile.toString),
        "authSource" -> Json.fromString(principal.source))
      val path = server.file(s"store-${UUID.randomUUID()}.json", native(json(c, IdentityCases.declared(c)), server.url, database, login).noSpaces).toString
      val dispatched = MongoDarkDispatch.run[MongoDarkDispatchTest.Root](List("serve", path), DarkStoreProcess.read,
        chronicle.plugins.StoreModules.production ++ new distage.ModuleDef { make[MongoDarkDispatchTest.Root] }, MongoSelectedFixture.watch, _ => (),
        new MongoDarkDispatch.Hooks[MongoDarkDispatchTest.Root](_ => IO.unit, (_, _) => IO.raiseError(new IllegalStateException("a refused start served"))))
      val line = Main.failureLine(dispatched.attempt.unsafeRunSync().swap.toOption.getOrElse(fail("a refused start served")))
      assert(line.startsWith("chronicle failure stage=migrate code=store-grants "), line)
      assertEquals(answer("serve", path), (1, Some("migrate" -> "store-grants")))
      server.reshape(principal, Nil, List(Privilege("", actions ++ List("createCollection", "createIndex"))))
      serving(path)(())
    }}
  }
}
