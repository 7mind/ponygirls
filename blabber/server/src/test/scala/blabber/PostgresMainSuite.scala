package blabber

import blabber.http.Wire
import blabber.support.{ChatSuite, MainChild, ManifestServer, PostgresAdapter}
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.time.Duration as JavaDuration
import ponygirls.retrieval.ManifestEvent
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL only: the server as `Main` runs it, in a child JVM as deployed, on the lane's own database, from a
  * configuration that selects PostgreSQL and has a `clickhouse` section beside its `database`. What a start on
  * PostgreSQL does has its checks on the native executable; this suite holds one thing of the store's selection that
  * needs a PostgreSQL server which answers: a start that has come past its database asks nothing of the section it
  * did not select. (`ConfigSuite` holds the same for a start whose database is away, without a server.) And it holds
  * that `Main` starts its index by the start code whose behaviour `PostgresIndexStartSuite` states: the lines and the
  * exit of a start whose embedding endpoint reports its identity, and a message embedded and found through HTTP. */
final class PostgresMainSuite extends munit.FunSuite {
  /** The bound of a case of this lane, as every suite on PostgreSQL has it (owner decision Q297): the case as a whole,
    * its two child JVMs included. Each wait of the case ends when that bound has passed since the case began. */
  override val munitTimeout = ChatSuite.Bound
  private val Serving = MainChild.KnownJvmNotices ++ MainChild.BoundListenerNotices
  private val temp = new blabber.support.TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)
  private def freePort(): Int = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
  /** The token of the service account `ci` in every configuration of the suite. */
  private val token = blabber.support.Credentials.token()

  /** The example configuration on the lane's database, with credential files of the case, a listener on a free port
    * and `clickhouse` beside `database`; no key `storage`. */
  private def configuration(dir: Path, clickhouse: Json): String = configuration(dir, clickhouse, freePort(), identity)
  /** The same with a listener on `port`, changed by `change`. */
  private def configuration(dir: Path, clickhouse: Json, port: Int, change: Json => Json): String = {
    def file(name: String, content: String): Json = Json.fromString(Files.writeString(dir.resolve(name), content).toString)
    val example = io.circe.parser.parse(Files.readString(Path.of("..", "docs", "config.example.json"))).fold(throw _, identity)
    val credentialed = example.hcursor.downField("auth").downField("users").downArray.downField("passwordHashFile")
      .set(file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(file("ci.sha256", ponygirls.auth.Secrets.digest(token) + "\n")).top.get
    val owned = PostgresAdapter.config
    val database = credentialed.hcursor.downField("database").withFocus(_.mapObject(_.add("jdbcUrl", Json.fromString(owned.jdbcUrl))
      .add("user", Json.fromString(owned.user)).add("passwordFile", Json.fromString(owned.passwordFile.toString)))).top.get
    Files.writeString(dir.resolve("blabber.json"), change(database.mapObject(_.add("listenPort", Json.fromInt(port)).add("clickhouse", clickhouse))).noSpaces).toString
  }

  test("a start on PostgreSQL that its server answers asks nothing of a clickhouse section beside it: migrate ends with exit 0, serve comes to its ready line and ends with exit 0 at SIGTERM, no line names ClickHouse, and at the section's address, where the case listens, nobody connects") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-postgres-main")
    // A migrated, empty database, as every case of the lane begins with.
    PostgresAdapter.database(PostgresAdapter.config).use(_ => IO.unit).unsafeRunSync()
    Using.resource(new java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))) { listener =>
      listener.setSoTimeout(250)
      // A start that asked the section would connect here and, unanswered, end within the section's own second.
      val path = configuration(dir, Json.obj("url" -> Json.fromString(s"http://127.0.0.1:${listener.getLocalPort}"), "database" -> Json.fromString("blabber_synthetic"),
        "user" -> Json.fromString("synthetic"), "startWaitMs" -> Json.fromInt(1000)))
      assertEquals(MainChild.run(dir, left, "migrate", path), (0, Nil, ""))
      val server = MainChild.start(dir, "serve", path)
      try {
        while (server.alive && !server.output.linesIterator.contains("blabber: ready") && System.nanoTime() < deadline) Thread.sleep(50)
        assert(server.alive && server.output.linesIterator.contains("blabber: ready"), "the server did not come to its ready line: " + server.errors.mkString(" | "))
        server.terminate()
        assertEquals((server.exited(left), server.errors(Serving), server.output.linesIterator.toList), (Some(0), Nil, List("blabber: ready")))
      } finally server.close()
      intercept[java.net.SocketTimeoutException](listener.accept())
    }
  }

  /** A section `clickhouse` that nothing serves and nothing asks. */
  private val Beside = Json.obj("url" -> Json.fromString("http://127.0.0.1:1"), "database" -> Json.fromString("blabber_synthetic"), "user" -> Json.fromString("synthetic"))
  /** A configuration whose listener answers a bearer token at its own address, with `embedding` as its endpoint. */
  private def embedding(dir: Path, port: Int, embedding: Json): String = configuration(dir, Beside, port, json => ManifestServer.configured(embedding)(
    json.hcursor.downField("auth").withFocus(_.mapObject(_.add("allowedHosts", Json.arr(Json.fromString("127.0.0.1"))))).top.get))
  private def credential(dir: Path): Path = Files.writeString(dir.resolve("embedding.credential"), "")
  /** What a child has said besides its access log, one JSON object for each request. */
  private def said(server: MainChild.Child): List[String] = server.output.linesIterator.filterNot(_.startsWith("{")).toList

  test("with an embedding endpoint that reports its identity and that nothing serves, on a database without a saved manifest: check-config refuses a manifest URL of another origin than the operation's, in the stage config; migrate lays the database out and ends with exit 0, for it asks no embedding service; serve does not come up: one failure line of the stage manifest with the code model-identity-unknown, and exit 1") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-postgres-main")
    PostgresAdapter.database(PostgresAdapter.config).use(_ => IO.unit).unsafeRunSync()
    val (operationUrl, manifestUrl) = ManifestServer.nowhere()
    // The shared service's own rule for a reported configuration, where the configuration is read.
    val elsewhere = embedding(temp.directory("blabber-postgres-main"), freePort(), ManifestServer.reporting(operationUrl, ManifestServer.nowhere()._2, credential(dir)))
    assertEquals(MainChild.run(dir, left, "check-config", elsewhere),
      (1, List("blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: retrieval.embedding.manifestUrl\""), ""))
    val path = embedding(dir, freePort(), ManifestServer.reporting(operationUrl, manifestUrl, credential(dir)))
    assertEquals(MainChild.run(dir, left, "check-config", path), (0, Nil, ""))
    assertEquals(MainChild.run(dir, left, "migrate", path), (0, Nil, ""))
    // The HTTP client of the embedding service logs through SLF4J, whose notices are the JVM's (`Serving`).
    val refused = MainChild.start(dir, "serve", path)
    try assertEquals((refused.exited(left), refused.errors(Serving), refused.output), (Some(1), List("blabber failure stage=manifest code=model-identity-unknown " +
      "error=RetrievalError message=\"the embedding service did not report its manifest (model-transport) and none is saved\""), ""))
    finally refused.close()
  }

  test("serve with an embedding endpoint that reports its identity says that it adopted the service's manifest, embeds a posted message under the manifest's prefix and answers a semantic search with it through HTTP; a second start says that it kept the manifest and finds the message without asking for its vector again") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-postgres-main")
    PostgresAdapter.database(PostgresAdapter.config).use(_ => IO.unit).unsafeRunSync()
    val port = freePort()
    val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
    def post(operation: String, body: Json): (Int, Json) = {
      val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/$operation")).timeout(JavaDuration.ofSeconds(30))
        .header("Content-Type", "application/json").header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
      val answer = client.send(request, HttpResponse.BodyHandlers.ofString())
      answer.statusCode -> io.circe.parser.parse(answer.body).fold(_ => fail(s"$operation answered ${answer.statusCode} without JSON"), identity)
    }
    val (room, session, body) = ("selection", "pi:m1", "kestrel over the harbour")
    /** The bodies a semantic search of the room finds, and how many messages it counts as not embedded yet. */
    def found(): (Int, List[String], Long) = {
      val answer = post("search", Wire.encode(api.SearchRequest.codecJson, api.SearchRequest("harbour", api.SearchMode.Semantic, Some(room), None, None, false, false, 0, 10)))
      if (answer._1 != 200) (answer._1, Nil, 0L) else { val result = Wire.decode(api.SearchResult.codecJson, answer._2); (200, result.hits.map(_.message.body), result.pending) }
    }
    def ready(server: MainChild.Child): Unit = {
      while (server.alive && !server.output.linesIterator.contains("blabber: ready") && System.nanoTime() < deadline) Thread.sleep(50)
      assert(server.alive && server.output.linesIterator.contains("blabber: ready"), "the server did not come to its ready line: " + server.errors.mkString(" | "))
    }
    val manifest = ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions)
    val (service, release) = ManifestServer.resource.allocated.unsafeRunSync()
    try {
      service.serve(manifest).unsafeRunSync()
      val path = embedding(dir, port, ManifestServer.reporting(service.operationUrl, service.manifestUrl, credential(dir)))
      val first = MainChild.start(dir, "serve", path)
      try {
        ready(first)
        assertEquals(post("attach", Wire.encode(api.AttachRequest.codecJson, api.AttachRequest(room, session, api.AgentInfo("tester", "host-1.example", "pi", "m1",
          "anthropic/claude-sonnet-4-5", "medium"), "main", "", api.Accept.Room, None)))._1, 200)
        assertEquals(post("post", Wire.encode(api.PostRequest.codecJson, api.PostRequest(room, session, Nil, body, None, "request-1")))._1, 200)
        // The worker of the process embeds it by itself.
        while (found() != (200, List(body), 0L) && System.nanoTime() < deadline) Thread.sleep(50)
        assertEquals(found(), (200, List(body), 0L))
        first.terminate()
        assertEquals((first.exited(left), first.errors(Serving), said(first)), (Some(0), Nil, List("blabber: " + ManifestEvent.Adopted(None, manifest).line, "blabber: ready")))
      } finally first.close()
      val sent = service.received(ManifestServer.DocumentPrefix).unsafeRunSync()
      assertEquals(sent, Vector(body))
      val second = MainChild.start(dir, "serve", path)
      try {
        ready(second)
        assertEquals(found(), (200, List(body), 0L))
        second.terminate()
        assertEquals((second.exited(left), second.errors(Serving), said(second)), (Some(0), Nil, List("blabber: " + ManifestEvent.Kept(manifest.id).line, "blabber: ready")))
        assertEquals(service.received(ManifestServer.DocumentPrefix).unsafeRunSync(), sent)
      } finally second.close()
    } finally release.unsafeRunSync()
  }
}
