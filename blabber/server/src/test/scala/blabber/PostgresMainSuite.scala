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
import ponygirls.runtime.{JdbcDatabase, JdbcPoolSizing}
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
  private val LexicalDone = "blabber lexical rebuild: no chunks to rebuild"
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
      assertEquals(MainChild.run(dir, left, "migrate", path), (0, Nil, LexicalDone + "\n"))
      val server = MainChild.start(dir, "serve", path)
      try {
        while (server.alive && !server.output.linesIterator.contains("blabber: ready") && System.nanoTime() < deadline) Thread.sleep(50)
        assert(server.alive && server.output.linesIterator.contains("blabber: ready"), "the server did not come to its ready line: " + server.errors.mkString(" | "))
        server.terminate()
        assertEquals((server.exited(left), server.errors(Serving), server.output.linesIterator.toList), (Some(0), Nil, List(LexicalDone,"blabber: ready")))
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
    assertEquals(MainChild.run(dir, left, "migrate", path), (0, Nil, LexicalDone + "\n"))
    // The HTTP client of the embedding service logs through SLF4J, whose notices are the JVM's (`Serving`).
    val refused = MainChild.start(dir, "serve", path)
    try assertEquals((refused.exited(left), refused.errors(Serving), refused.output), (Some(1), List("blabber failure stage=manifest code=model-identity-unknown " +
      "error=RetrievalError message=\"the embedding service did not report its manifest (model-transport) and none is saved\""), LexicalDone + "\n"))
    finally refused.close()
  }

  private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  /** One request of the configured token of the service account `ci`: the status and the body. */
  private def post(port: Int, operation: String, body: Json): (Int, Json) = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/$operation")).timeout(JavaDuration.ofSeconds(30))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofString())
    answer.statusCode -> io.circe.parser.parse(answer.body).fold(_ => fail(s"$operation answered ${answer.statusCode} without JSON"), identity)
  }
  private val Room = "selection"
  private val Session = "pi:m1"
  private val Body = "kestrel over the harbour"
  /** A search of the room for a word of the message, in `mode`: the status and the body as the wire carries them. */
  private def search(port: Int, mode: api.SearchMode): (Int, Json) =
    post(port, "search", Wire.encode(api.SearchRequest.codecJson, api.SearchRequest("harbour", mode, Some(Room), None, None, false, false, 0, 10)))
  /** The bodies a semantic search of the room finds, and how many messages it counts as not embedded yet. */
  private def found(port: Int): (Int, List[String], Long) = {
    val answer = search(port, api.SearchMode.Semantic)
    if (answer._1 != 200) (answer._1, Nil, 0L) else { val result = Wire.decode(api.SearchResult.codecJson, answer._2); (200, result.hits.map(_.message.body), result.pending) }
  }
  private def ready(server: MainChild.Child, deadline: Long): Unit = {
    while (server.alive && !server.output.linesIterator.contains("blabber: ready") && System.nanoTime() < deadline) Thread.sleep(50)
    assert(server.alive && server.output.linesIterator.contains("blabber: ready"), "the server did not come to its ready line: " + server.errors.mkString(" | "))
  }
  /** A session attaches and posts the message, and the worker of the process embeds it by itself: a semantic search
    * finds it and counts nothing as pending. */
  private def embedded(port: Int, deadline: Long): Unit = {
    assertEquals(post(port, "attach", Wire.encode(api.AttachRequest.codecJson, api.AttachRequest(Room, Session, api.AgentInfo("tester", "host-1.example", "pi", "m1",
      "anthropic/claude-sonnet-4-5", "medium"), "main", "", api.Accept.Room, None)))._1, 200)
    assertEquals(post(port, "post", Wire.encode(api.PostRequest.codecJson, api.PostRequest(Room, Session, Nil, Body, None, "request-1")))._1, 200)
    while (found(port) != (200, List(Body), 0L) && System.nanoTime() < deadline) Thread.sleep(50)
    assertEquals(found(port), (200, List(Body), 0L))
  }

  test("serve with an embedding endpoint that reports its identity says that it adopted the service's manifest, embeds a posted message under the manifest's prefix and answers a semantic search with it through HTTP; a second start says that it kept the manifest and finds the message without asking for its vector again") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-postgres-main")
    PostgresAdapter.database(PostgresAdapter.config).use(_ => IO.unit).unsafeRunSync()
    val port = freePort()
    val manifest = ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions)
    val (service, release) = ManifestServer.resource.allocated.unsafeRunSync()
    try {
      service.serve(manifest).unsafeRunSync()
      val path = embedding(dir, port, ManifestServer.reporting(service.operationUrl, service.manifestUrl, credential(dir)))
      val first = MainChild.start(dir, "serve", path)
      try {
        ready(first, deadline)
        embedded(port, deadline)
        first.terminate()
        assertEquals((first.exited(left), first.errors(Serving), said(first)), (Some(0), Nil, List(LexicalDone,"blabber: " + ManifestEvent.Adopted(None, manifest).line, "blabber: ready")))
      } finally first.close()
      val sent = service.received(ManifestServer.DocumentPrefix).unsafeRunSync()
      assertEquals(sent, Vector(Body))
      val second = MainChild.start(dir, "serve", path)
      try {
        ready(second, deadline)
        assertEquals(found(port), (200, List(Body), 0L))
        second.terminate()
        assertEquals((second.exited(left), second.errors(Serving), said(second)), (Some(0), Nil, List(LexicalDone,"blabber: " + ManifestEvent.Kept(manifest.id).line, "blabber: ready")))
        assertEquals(service.received(ManifestServer.DocumentPrefix).unsafeRunSync(), sent)
      } finally second.close()
    } finally release.unsafeRunSync()
  }

  /** A request for `path` as nobody's browser sends it, or with `bearer` as its token: the status and the failure's code. */
  private def refused(port: Int, path: String, bearer: Option[String]): (Int, String) = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).timeout(JavaDuration.ofSeconds(30)).header("Accept", "application/json")
    val answer = client.send(bearer.fold(request)(secret => request.header("Authorization", "Bearer " + secret)).GET().build(), HttpResponse.BodyHandlers.ofString())
    answer.statusCode -> Wire.decode(api.Failure.codecJson, io.circe.parser.parse(answer.body).fold(_ => fail(s"$path answered ${answer.statusCode} without JSON"), identity)).code
  }
  /** What the lane's database holds of the models' readings, read while no server runs on it: the writers that
    * wrote, and for each series the sum of what the minutes hold of it. */
  private def readings(): (Int, Map[String, Long]) = JdbcDatabase.resource(PostgresAdapter.config, JdbcPoolSizing.compatible(PostgresAdapter.config.limits)).use(_.transaction { c =>
    def rows[A](sql: String)(read: java.sql.ResultSet => A): List[A] = Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery(sql)) { rows =>
      Iterator.continually(rows).takeWhile(_.next()).map(read).toList })
    rows("SELECT count(DISTINCT writer) FROM pony_retrieval_model_minutes")(_.getInt(1)).head ->
      rows("SELECT series, sum(value) FROM pony_retrieval_model_minutes GROUP BY series")(row => row.getString(1) -> row.getLong(2)).toMap
  }).unsafeRunSync()

  test("the Models view as Main composes it on PostgreSQL: the server says nothing of it at its start, a request without a credential is refused unauthorized at /api/models/v1 and its history and a bearer token forbidden, as every route that serves a browser session refuses them; and a server that is told to stop writes the minute in progress under one writer, with the call its worker made for the posted message and the calls its searches made") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-postgres-main")
    PostgresAdapter.database(PostgresAdapter.config).use(_ => IO.unit).unsafeRunSync()
    val port = freePort()
    val manifest = ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions)
    val (service, release) = ManifestServer.resource.allocated.unsafeRunSync()
    try {
      service.serve(manifest).unsafeRunSync()
      val server = MainChild.start(dir, "serve", embedding(dir, port, ManifestServer.reporting(service.operationUrl, service.manifestUrl, credential(dir))))
      try {
        ready(server, deadline)
        embedded(port, deadline)
        val paths = List("/api/models/v1", "/api/models/v1/history/1h")
        assertEquals((paths.map(refused(port, _, None)).distinct, paths.map(refused(port, _, Some(token))).distinct), (List((401, "unauthorized")), List((403, "forbidden"))))
        server.terminate()
        assertEquals((server.exited(left), server.errors(Serving), said(server)), (Some(0), Nil, List(LexicalDone,"blabber: " + ManifestEvent.Adopted(None, manifest).line, "blabber: ready")))
      } finally server.close()
      val (writers, sums) = readings()
      // The message's body is one chunk, sent once; the searches are as many as the case asked until the message was found.
      assertEquals((writers, sums.get("embedding/documents/completed"), sums.get("embedding/documents/texts")), (1, Some(1L), Some(1L)))
      assert(sums.get("embedding/queries/completed").exists(_ >= 1L) && sums.get("recorder/minute").exists(_ >= 1L), sums.toString)
    } finally release.unsafeRunSync()
  }

  /** What the wire carries for a search by meaning whose query could not be embedded, written out: the status, and
    * the body's code and message as the frozen contract has them. */
  private val QueryEmbeddingFailed = (503, io.circe.parser.parse("""{"code":"unavailable","message":"query embedding failed","reason":null}""").fold(throw _, identity))

  test("a serving process whose embedding service starts to report another manifest and to stamp its answers with it holds: through HTTP a semantic and a hybrid search are answered 503 with the code unavailable and the message \"query embedding failed\", no request for a vector reaches the service, and a lexical search is answered as before") {
    val deadline = System.nanoTime() + ChatSuite.Bound.toNanos
    def left: FiniteDuration = (deadline - System.nanoTime()).max(0L).nanos
    val dir = temp.directory("blabber-postgres-main")
    PostgresAdapter.database(PostgresAdapter.config).use(_ => IO.unit).unsafeRunSync()
    val port = freePort()
    val manifest = ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions)
    val other = ManifestServer.manifest("checkpoint-2", ManifestServer.NativeDimensions)
    val changed = "blabber: " + ManifestEvent.Changed(manifest.id, other).line
    val (service, release) = ManifestServer.resource.allocated.unsafeRunSync()
    try {
      service.serve(manifest).unsafeRunSync()
      val server = MainChild.start(dir, "serve", embedding(dir, port, ManifestServer.reporting(service.operationUrl, service.manifestUrl, credential(dir))))
      try {
        ready(server, deadline)
        embedded(port, deadline)
        service.serve(other).unsafeRunSync()
        // The first answer under the other manifest is refused by its stamp, and the binding asks its service at once.
        assertEquals(search(port, api.SearchMode.Semantic), QueryEmbeddingFailed)
        while (!said(server).contains(changed) && System.nanoTime() < deadline) Thread.sleep(50)
        assert(said(server).contains(changed), "the server did not say that its embedding service reports another manifest: " + said(server).mkString(" | "))
        // The binding's state is `Changed` from that line on: both modes by meaning, and nothing is asked of the service.
        val asked = service.received.unsafeRunSync()
        assertEquals(search(port, api.SearchMode.Semantic), QueryEmbeddingFailed)
        assertEquals(search(port, api.SearchMode.Hybrid), QueryEmbeddingFailed)
        assertEquals(service.received.unsafeRunSync(), asked)
        val lexical = search(port, api.SearchMode.Lexical)
        assertEquals((lexical._1, Wire.decode(api.SearchResult.codecJson, lexical._2).hits.map(_.message.body)), (200, List(Body)))
        server.terminate()
        assertEquals((server.exited(left), server.errors(Serving), said(server)), (Some(0), Nil, List(LexicalDone,"blabber: " + ManifestEvent.Adopted(None, manifest).line, "blabber: ready", changed)))
      } finally server.close()
    } finally release.unsafeRunSync()
  }
}
