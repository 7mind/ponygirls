package blabber

import blabber.http.Wire
import blabber.support.{ChatSuite, MainChild, ManifestServer}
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

  private def configuration(dir: Path, port: Int): String = configuration(dir, port, identity)
  private def configuration(dir: Path, port: Int, change: Json => Json): String = {
    def file(name: String, content: String): Json = Json.fromString(Files.writeString(dir.resolve(name), content).toString)
    val example = io.circe.parser.parse(Files.readString(Path.of("..", "docs", "config.example.json"))).fold(throw _, identity)
    val credentialed = example.hcursor.downField("auth").downField("users").downArray.downField("passwordHashFile")
      .set(file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(file("ci.sha256", ponygirls.auth.Secrets.digest(token) + "\n")).top.get
    val hosted = credentialed.hcursor.downField("auth").withFocus(_.mapObject(_.add("allowedHosts", Json.arr(Json.fromString("127.0.0.1"))))).top.get
    val memory = hosted.mapObject(_.remove("database").add("storage", Json.fromString("memory")).add("listenPort", Json.fromInt(port)))
    Files.writeString(dir.resolve("blabber.json"), change(memory).noSpaces).toString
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

  test("a server serves provider sign-in from the identity providers of its command and reloads the block with them: a start for a configured provider answers the provider's address with this server's callback as the redirect address, and after the file switches the provider off the start is gone while the accounts are still served") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-memory-main")
    val port = freePort()
    val origin = s"http://127.0.0.1:$port"
    def text(value: String): Json = Json.fromString(value)
    val secret = Files.writeString(dir.resolve("hub.secret"), "synthetic-client-secret\n").toString
    val key = Files.writeString(dir.resolve("accounts.key"), ponygirls.auth.Secrets.generate() + "\n").toString
    def signIn(enabled: Boolean)(config: Json): Json = config.hcursor.downField("auth").withFocus(_.mapObject(auth => auth.add("cookieSecure", Json.False)
      .add("allowedOrigins", Json.arr(text(origin))).add("insecureHttpOrigins", Json.arr(text(origin)))
      .add("accounts", auth("accounts").get.mapObject(_.add("enabled", Json.True).add("keyFile", text(key)).add("issuer", text("Blabber")).add("sso", Json.obj(
        "providers" -> Json.arr(Json.obj("name" -> text("hub"), "kind" -> text("github"), "enabled" -> Json.fromBoolean(enabled), "label" -> text("Hub"),
          "settings" -> Json.obj("clientId" -> text("0123456789abcdef0123"), "clientSecretFile" -> text(secret)))),
        "rules" -> Json.arr())))))).top.get
    def account(method: String, path: String, body: Option[Json]): (Int, Json) = {
      val request = HttpRequest.newBuilder(URI.create(s"$origin/api/account/v1$path")).timeout(JavaDuration.ofSeconds(30)).header("Origin", origin)
      val sent = body.fold(request.GET())(json => request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.noSpaces))).build()
      val answer = client.send(sent, HttpResponse.BodyHandlers.ofString())
      answer.statusCode -> io.circe.parser.parse(answer.body).fold(_ => fail(s"$method $path answered ${answer.statusCode} without JSON"), identity)
    }
    def start: (Int, Json) = account("POST", "/sso/hub/start", Some(Json.obj("returnTo" -> text("/"))))
    val path = configuration(dir, port, signIn(enabled = true))
    val server = MainChild.start(dir, "serve", path)
    try {
      while (server.alive && !server.output.linesIterator.contains("blabber: ready") && System.nanoTime() < deadline) Thread.sleep(50)
      assert(server.alive && server.output.linesIterator.contains("blabber: ready"), "the server did not come to its ready line: " + server.errors.mkString(" | "))
      val (status, started) = start
      assertEquals(status, 200)
      val location = started.hcursor.get[String]("location").fold(_ => fail("a start without a location"), org.http4s.Uri.unsafeFromString)
      assertEquals((location.scheme.map(_.value), location.params.get("redirect_uri")), (Some("https"), Some(s"$origin/api/account/v1/sso/hub/callback")))
      // The reload reads the file again (authReloadMs of the example: a second).
      configuration(dir, port, signIn(enabled = false))
      while (start._1 == 200 && System.nanoTime() < deadline) Thread.sleep(100)
      assertEquals((start._1, account("GET", "/policy", None)._1), (404, 200))
      server.terminate()
      assertEquals(server.exited(left), Some(0))
    } finally server.close()
  }

  /** The member `retrieval.embedding` that declares the identity of the controlled service's model. */
  private def declared(dir: Path, operationUrl: String): Json = {
    val space = ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions).space
    val bounds = ManifestServer.transport(operationUrl, Files.writeString(dir.resolve("embedding.credential"), ""))
    Json.obj("operationUrl" -> Json.fromString(operationUrl), "model" -> Json.fromString(space.model), "revision" -> Json.fromString(space.revision),
      "dimensions" -> Json.fromInt(space.dimensions), "sendDimensions" -> Json.fromBoolean(space.sendDimensions), "documentPrefix" -> Json.fromString(space.documentPrefix),
      "queryPrefix" -> Json.fromString(space.queryPrefix), "normalization" -> Json.fromString(space.normalization), "credentialFile" -> Json.fromString(bounds.credentialFile),
      "deadlineMs" -> Json.fromLong(bounds.deadline.toMillis), "maxResponseBytes" -> Json.fromInt(bounds.maxResponseBytes), "maxBatch" -> Json.fromInt(bounds.maxBatch),
      "maxInputBytes" -> Json.fromInt(bounds.maxInputBytes), "maxRequestBytes" -> Json.fromInt(bounds.maxRequestBytes))
  }

  test("a server on storage memory with a declared embedding endpoint embeds a posted message under the declared prefix by the worker of the process and answers a semantic search with it, counting nothing as pending") {
    import cats.effect.unsafe.implicits.global
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-memory-main")
    val port = freePort()
    val (service, release) = ManifestServer.resource.allocated.unsafeRunSync()
    try {
      service.serve(ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions)).unsafeRunSync()
      val path = configuration(dir, port, ManifestServer.configured(declared(dir, service.operationUrl)))
      assertEquals(MainChild.run(dir, left, "check-config", path), (0, Nil, ""))
      val server = MainChild.start(dir, "serve", path)
      try {
        while (server.alive && !server.output.linesIterator.contains("blabber: ready") && System.nanoTime() < deadline) Thread.sleep(50)
        assert(server.alive && server.output.linesIterator.contains("blabber: ready"), "the server did not come to its ready line: " + server.errors.mkString(" | "))
        assertEquals(post(port, "attach", Wire.encode(api.AttachRequest.codecJson, api.AttachRequest(Room, Session, api.AgentInfo("tester", "host-1.example", "pi", "m1",
          "anthropic/claude-sonnet-4-5", "medium"), "main", "", api.Accept.Room, None)))._1, 200)
        assertEquals(post(port, "post", Wire.encode(api.PostRequest.codecJson, api.PostRequest(Room, Session, Nil, Body, None, "request-1")))._1, 200)
        def found: (Int, List[String], Long) = {
          val (status, answer) = post(port, "search", Wire.encode(api.SearchRequest.codecJson, api.SearchRequest("harbour", api.SearchMode.Semantic, Some(Room), None, None, false, false, 0, 10)))
          if (status != 200) (status, Nil, 0L) else { val result = Wire.decode(api.SearchResult.codecJson, answer); (200, result.hits.map(_.message.body), result.pending) }
        }
        while (found != (200, List(Body), 0L) && System.nanoTime() < deadline) Thread.sleep(50)
        assertEquals(found, (200, List(Body), 0L))
        server.terminate()
        assertEquals(server.exited(left), Some(0))
      } finally server.close()
      assertEquals(service.received(ManifestServer.DocumentPrefix).unsafeRunSync(), Vector(Body))
    } finally release.unsafeRunSync()
  }
}
