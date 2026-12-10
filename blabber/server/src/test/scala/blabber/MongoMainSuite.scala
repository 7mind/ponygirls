package blabber

import blabber.http.Wire
import blabber.storage.TransferPostgres
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import blabber.support.{Credentials, MainChild}
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.time.Duration as JavaDuration
import ponygirls.mongodb.{OwnedMongo, TestDatabase}
import scala.concurrent.duration.*
import scala.util.Using

/** Start the product in a child JVM on the replica set owned by the lane, with no PostgreSQL section. */
final class MongoMainSuite extends munit.FunSuite {
  override val munitTimeout = 5.minutes
  private val ExitBound = 60.seconds
  private val ReadyBound = 120.seconds
  private val Room = "selection"
  private val Session = "pi:m1"
  private val fixture = FunFixture[(Path, TestDatabase)](
    _ => (Files.createTempDirectory("blabber-mongo-main-"), new TestDatabase(OwnedMongo.required)),
    { case (dir, db) => try db.close() finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_))) })
  private def port(): Int = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
  private def configuration(dir: Path, db: TestDatabase, port: Int, token: String, uri: String): String = {
    def file(name: String, content: String): Json = Json.fromString(Files.writeString(dir.resolve(name), content + "\n").toString)
    val example = io.circe.parser.parse(Files.readString(Path.of("..", "docs", "config.example.json"))).fold(throw _, identity)
    val users = example.hcursor.downField("auth").downField("users")
    val credentialed = users.downArray.downField("passwordHashFile").set(file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray))).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(file("ci.sha256", ponygirls.auth.Secrets.digest(token))).top.get
    val origin = Json.arr(Json.fromString(s"http://127.0.0.1:$port"))
    val allowed = credentialed.hcursor.downField("auth").withFocus(_.mapObject(_.add("cookieSecure", Json.False)
      .add("allowedHosts", Json.arr(Json.fromString("127.0.0.1"))).add("allowedOrigins", origin).add("insecureHttpOrigins", origin))).top.get
    val config = allowed.mapObject(_.remove("database").add("storage", Json.fromString("mongodb")).add("listenPort", Json.fromInt(port))
      .add("mongodb", Json.obj("uri" -> Json.fromString(uri), "database" -> Json.fromString(db.name))))
    Files.writeString(dir.resolve("blabber.json"), config.noSpaces).toString
  }
  private def serving(dir: Path, path: String)(run: MainChild.Child => Unit): Unit = {
    val child = MainChild.start(dir, "serve", path)
    try {
      val deadline = System.nanoTime() + ReadyBound.toNanos
      def ready: Boolean = child.output.linesIterator.contains("blabber: ready")
      while (child.alive && !ready && System.nanoTime() < deadline) Thread.sleep(50)
      assert(ready, child.errors.mkString(" | "))
      run(child)
      child.terminate()
      assertEquals(child.exited(ExitBound), Some(0))
    } finally child.close()
  }
  private val client = HttpClient.newHttpClient()
  private def post(port: Int, token: String, op: String, json: Json): HttpResponse[String] = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/$op")).timeout(JavaDuration.ofSeconds(30))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(json.noSpaces)).build()
    client.send(request, HttpResponse.BodyHandlers.ofString())
  }

  fixture.test("check-config does not lay out MongoDB; serve lays it out and the next server reads the message that the first stored") { case (dir, db) =>
    val token = Credentials.token()
    val listen = port()
    val path = configuration(dir, db, listen, token, db.endpoint.uri)
    assertEquals(MainChild.run(dir, ExitBound, "check-config", path)._1, 0)
    assertEquals(db.rows("blabber_layout").size, 0)
    val text = "stored on MongoDB"
    serving(dir, path) { child =>
      assert(child.output.linesIterator.contains("blabber: " + Main.ModelsViewAbsent))
      assertEquals(post(listen, token, "attach", Wire.encode(api.AttachRequest.codecJson,
        api.AttachRequest(Room, Session, api.AgentInfo("tester", "localhost", "pi", "m1", "", ""), "main", "", api.Accept.Room, None))).statusCode(), 200)
      assertEquals(post(listen, token, "post", Wire.encode(api.PostRequest.codecJson,
        api.PostRequest(Room, Session, Nil, text, None, "request-1"))).statusCode(), 200)
      assertEquals(db.rows("blabber_messages").map(_.getString("body").getValue), Vector(text))
    }
    val migrated = MainChild.run(dir, ExitBound, "migrate", path)
    assertEquals(migrated._1, 0, migrated._2.mkString(" | "))
    serving(dir, path) { _ =>
      val found = post(listen, token, "history", Wire.encode(api.HistoryRequest.codecJson, api.HistoryRequest(Room, None, None, 50, false)))
      assertEquals(found.statusCode(), 200)
      val json = io.circe.parser.parse(found.body()).fold(throw _, identity)
      assertEquals(Wire.decode(api.HistoryResult.codecJson, json).messages.map(_.body), List(text))
    }
  }

  fixture.test("migrate-store to MongoDB retires PostgreSQL and makes the transferred chat searchable by stem") { case (dir, db) =>
    TransferPostgres.source.use { _ => IO.blocking {
      val token = Credentials.token()
      val listen = port()
      val path = configuration(dir, db, listen, token, db.endpoint.uri)
      val config = io.circe.parser.parse(Files.readString(Path.of(path))).fold(throw _, identity).mapObject(_.add("database", TransferPostgres.section))
      Files.writeString(Path.of(path), config.noSpaces)
      val source = Files.writeString(dir.resolve("source.json"), config.mapObject(_.add("storage", Json.fromString("postgresql"))).noSpaces).toString
      val text = "moved from PostgreSQL to MongoDB under a clear sky"
      serving(dir, source) { _ =>
        assertEquals(post(listen, token, "attach", Wire.encode(api.AttachRequest.codecJson,
          api.AttachRequest(Room, Session, api.AgentInfo("tester", "localhost", "pi", "m1", "", ""), "main", "", api.Accept.Room, None))).statusCode(), 200)
        assertEquals(post(listen, token, "post", Wire.encode(api.PostRequest.codecJson,
          api.PostRequest(Room, Session, Nil, text, None, "transfer-main"))).statusCode(), 200)
      }
      val migrated = MainChild.run(dir, ExitBound, "migrate-store", path)
      assertEquals(migrated._1, 0, migrated._2.mkString(" | "))
      val old = MainChild.run(dir, ExitBound, "serve", source)
      assertEquals(old._1, 1)
      assert(old._2.exists(_.contains("PostgreSQL store is retired")))
      serving(dir, path) { _ =>
        val found = post(listen, token, "history", Wire.encode(api.HistoryRequest.codecJson, api.HistoryRequest(Room, None, None, 50, false)))
        assertEquals(found.statusCode(), 200)
        val json = io.circe.parser.parse(found.body()).fold(throw _, identity)
        assertEquals(Wire.decode(api.HistoryResult.codecJson, json).messages.map(_.body), List(text))
        val search = post(listen, token, "search", Wire.encode(api.SearchRequest.codecJson,
          api.SearchRequest("skies", api.SearchMode.Lexical, Some(Room), None, None, false, false, 0, 10)))
        assertEquals(search.statusCode(), 200)
        val hits = io.circe.parser.parse(search.body()).fold(throw _, identity)
        assertEquals(Wire.decode(api.SearchResult.codecJson, hits).hits.map(_.message.body), List(text))
      }
    }}.unsafeToFuture()
  }

  fixture.test("check-config and serve both refuse a standalone MongoDB URI before writing a layout") { case (dir, db) =>
    val path = configuration(dir, db, port(), Credentials.token(), "mongodb://127.0.0.1/")
    for (command <- List("check-config", "serve")) {
      val result = MainChild.run(dir, ExitBound, command, path)
      assertEquals(result._1, 1)
      assert(result._2.exists(_.contains("invalid configuration: mongodb.uri")))
    }
    assertEquals(db.rows("blabber_layout").size, 0)
  }

  private def withMongoMembers(path: String, members: (String, Json)*): Unit = {
    val file = Path.of(path)
    val json = io.circe.parser.parse(Files.readString(file)).fold(throw _, identity)
    val configured = json.hcursor.downField("mongodb").withFocus(_.mapObject(original => members.foldLeft(original) {
      case (objectValue, (key, value)) => objectValue.add(key, value)
    })).top.get
    Files.writeString(file, configured.noSpaces)
    ()
  }
  private val ShortStartWaitMs = 1000
  private val RefusalBound = 10.seconds

  fixture.test("a FIFO password file is refused at database-wait without opening it") { case (dir, db) =>
    val fifo = dir.resolve("password-fifo")
    assertEquals(new ProcessBuilder("mkfifo", fifo.toString).start().waitFor(), 0)
    val path = configuration(dir, db, port(), Credentials.token(), db.endpoint.uri)
    val login = Json.obj("user" -> Json.fromString("blabber"), "source" -> Json.fromString("admin"), "passwordFile" -> Json.fromString(fifo.toString))
    withMongoMembers(path, "login" -> login, "startWaitMs" -> Json.fromInt(ShortStartWaitMs))
    val result = MainChild.run(dir, RefusalBound, "serve", path)
    assertEquals(result._1, 1)
    assert(result._2.exists(_.contains("stage=database-wait code=credential-file")))
  }

  fixture.test("a socket that cannot answer as a MongoDB primary is refused by the configured start wait") { case (dir, db) =>
    Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) { silent =>
      val uri = s"mongodb://127.0.0.1:${silent.getLocalPort}/?replicaSet=blabber"
      val path = configuration(dir, db, port(), Credentials.token(), uri)
      withMongoMembers(path, "startWaitMs" -> Json.fromInt(ShortStartWaitMs))
      val result = MainChild.run(dir, RefusalBound, "serve", path)
      assertEquals(result._1, 1)
      assert(result._2.exists(_.contains("stage=database-wait code=database-wait-timeout")))
    }
  }

}
