package blabber

import blabber.http.Wire
import blabber.support.{ChatSuite, MainChild}
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.time.Duration as JavaDuration
import scala.concurrent.duration.*
import scala.util.Using

/** The server as `Main` runs it, in a child JVM, on `storage: memory`, from the example configuration without its
  * `database` section: it starts with no database to wait for, serves a posted message to a search, says that it keeps
  * no models' readings, and ends at SIGTERM. */
final class MemoryMainSuite extends munit.FunSuite {
  override val munitTimeout = ChatSuite.Bound
  private val temp = new blabber.support.TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)
  private def freePort(): Int = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
  private val token = blabber.support.Credentials.token()
  private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  private val Room = "selection"
  private val Session = "pi:m1"
  private val Body = "kestrel over the harbour"

  private def configuration(dir: Path, port: Int): String = {
    def file(name: String, content: String): Json = Json.fromString(Files.writeString(dir.resolve(name), content).toString)
    val example = io.circe.parser.parse(Files.readString(Path.of("..", "docs", "config.example.json"))).fold(throw _, identity)
    val credentialed = example.hcursor.downField("auth").downField("users").downArray.downField("passwordHashFile")
      .set(file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(file("ci.sha256", ponygirls.auth.Secrets.digest(token) + "\n")).top.get
    val hosted = credentialed.hcursor.downField("auth").withFocus(_.mapObject(_.add("allowedHosts", Json.arr(Json.fromString("127.0.0.1"))))).top.get
    val memory = hosted.mapObject(_.remove("database").add("storage", Json.fromString("memory")).add("listenPort", Json.fromInt(port)))
    Files.writeString(dir.resolve("blabber.json"), memory.noSpaces).toString
  }
  private def post(port: Int, operation: String, body: Json): (Int, Json) = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/$operation")).timeout(JavaDuration.ofSeconds(30))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofString())
    answer.statusCode -> io.circe.parser.parse(answer.body).fold(_ => fail(s"$operation answered ${answer.statusCode} without JSON"), identity)
  }

  test("a server on storage memory migrates and starts with no database, serves a posted message to a search by words, says it keeps no models' readings, and ends with exit 0 at SIGTERM") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-memory-main")
    val port = freePort()
    val path = configuration(dir, port)
    assertEquals(MainChild.run(dir, left, "check-config", path), (0, Nil, ""))
    assertEquals(MainChild.run(dir, left, "migrate", path), (0, Nil, ""))
    val server = MainChild.start(dir, "serve", path)
    try {
      while (server.alive && !server.output.linesIterator.contains("blabber: ready") && System.nanoTime() < deadline) Thread.sleep(50)
      assert(server.alive && server.output.linesIterator.contains("blabber: ready"), "the server did not come to its ready line: " + server.errors.mkString(" | "))
      assertEquals(post(port, "attach", Wire.encode(api.AttachRequest.codecJson, api.AttachRequest(Room, Session, api.AgentInfo("tester", "host-1.example", "pi", "m1",
        "anthropic/claude-sonnet-4-5", "medium"), "main", "", api.Accept.Room, None)))._1, 200)
      assertEquals(post(port, "post", Wire.encode(api.PostRequest.codecJson, api.PostRequest(Room, Session, Nil, Body, None, "request-1")))._1, 200)
      val (status, answer) = post(port, "search", Wire.encode(api.SearchRequest.codecJson, api.SearchRequest("harbour", api.SearchMode.Lexical, Some(Room), None, None, false, false, 0, 10)))
      assertEquals(status, 200)
      assertEquals(Wire.decode(api.SearchResult.codecJson, answer).hits.map(_.message.body), List(Body))
      server.terminate()
      assertEquals(server.exited(left), Some(0))
      assertEquals(server.output.linesIterator.filterNot(_.startsWith("{")).toList, List("blabber: " + Main.ModelsViewAbsent, "blabber: ready"))
    } finally server.close()
  }
}
