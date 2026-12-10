package blabber

import blabber.http.Wire
import blabber.storage.clickhouse.StoreCollection
import blabber.storage.TransferPostgres
import cats.effect.IO
import blabber.support.{MainChild, ManifestServer}
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.time.Duration as JavaDuration
import ponygirls.clickhouse.{ClickHouseEngine, Columns, EngineConfig, Engines, OwnedServer, Row, TestDatabase}
import ponygirls.retrieval.ManifestEvent
import java.util.concurrent.{CompletableFuture, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.clickhouse.{CollectionLimits, Fault, FaultProxy, StagedColumn, StagedRow, StagedValue}
import ponygirls.retrieval.clickhouse.CollectionTables
import scala.concurrent.duration.*
import scala.util.Using

/** ClickHouse only: the server as `Main` runs it, in a child JVM as deployed, from a configuration file that selects
  * ClickHouse and has no `database` section: `check-config`, `migrate`, `serve` on a database that holds nothing and
  * on the store an earlier process left, requests through HTTP, and each start that this store refuses with its line.
  * A case's database is one of its own on the server the runner owns (the engine's fixture), named in the file as a
  * deployment names its own. What the storage does behind the ports has its own suites (the contract suites' ClickHouse
  * legs, `ClickHouseStorageSuite`); these cases hold that `Main` selects it and that a start proceeds and fails as a
  * start on PostgreSQL does, with this store's codes. And they hold that `Main` starts its index by the start code
  * whose behaviour `ClickHouseIndexStartSuite` states: the lines and the exit of a start whose embedding endpoint
  * reports its identity, its adoption as a row of the store, and a message embedded and found through HTTP. */
final class ClickHouseMainSuite extends munit.FunSuite {
  /** The bound of a case of the ClickHouse leg (owner decision Q297); a case here is a few child JVMs and ends well
    * within it. */
  override val munitTimeout = 5.minutes
  /** A command that ends by itself does so within seconds; the bound only stops a hung child. */
  private val ExitBound = 60.seconds
  /** A server is ready well within this; the bound only ends a case whose server never is. */
  private val ServingBound = 120.seconds
  /** What is not the service's on the stderr of a child that came to serve. */
  private val Serving = MainChild.KnownJvmNotices ++ MainChild.BoundListenerNotices
  /** The kind and the key of the row that holds the chat data's layout, and the row as this binary writes it in
    * production: as they are in the store, not as the storage's code names them. */
  private val Layout = "blabber.layout"
  private val LayoutRow = "version" -> """{"layout":4,"bucket":1024,"bodyBytes":8192}"""
  /** The kind and the key of the layout row of the account rows and of the index of the namespace `blabber`, as they
    * are in the store; this binary writes `2` under each. */
  private val AccountLayout = "account.layout" -> "version"
  private val IndexLayout = "retrieval.layout" -> "YmxhYmJlcg"
  private val LexicalRuleRow = "retrieval.lex-rule" -> IndexLayout._2
  private val EarlierIndexLayout = "2"
  /** What a start says of a store whose account rows, and whose index, are of another layout. */
  private val AccountsOfAnotherLayout = "blabber failure stage=migrate code=config error=ConfigFault message=\"the account rows are of another layout\""
  private val IndexOfAnotherLayout = "blabber failure stage=migrate code=config error=ConfigFault message=\"the index is of another layout\""

  /** A directory and a database of the case's own. */
  private val store = FunFixture[(Path, TestDatabase)](
    _ => (Files.createTempDirectory("blabber-clickhouse-main-"), new TestDatabase(OwnedServer.required)),
    { case (dir, db) => try db.close() finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_))) })
  private def freePort(): Int = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
  private val token = blabber.support.Credentials.token()
  /** The section `clickhouse` for the case's database on the owned server; `members` are added to it or replace its
    * own. */
  private def section(db: TestDatabase, members: (String, Json)*): Json = Json.fromFields(Vector("url" -> Json.fromString(db.server.uri.toString),
    "database" -> Json.fromString(db.name), "user" -> Json.fromString(db.server.user)) ++ db.server.passwordFile.map(file => "passwordFile" -> Json.fromString(file.toString)) ++ members)
  /** The example configuration as one that selects ClickHouse and has no section `database`: `section`, a listener on
    * `port` whose own origin is the allowed one, credential files of the case, and the accounts reloaded five times a
    * second. `beside`: the example's section `database` stays beside it (a PostgreSQL server that nothing in a case
    * provides). */
  private def configuration(dir: Path, section: Json, port: Int, beside: Boolean = false, change: Json => Json = identity): String = {
    def file(name: String, content: String): Json = Json.fromString(Files.writeString(dir.resolve(name), content).toString)
    val example = io.circe.parser.parse(Files.readString(Path.of("..", "docs", "config.example.json"))).fold(throw _, identity)
    val origin = Json.arr(Json.fromString(s"http://127.0.0.1:$port"))
    val users = example.hcursor.downField("auth").downField("users")
    val credentialed = users.downArray.downField("passwordHashFile").set(file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(file("ci.sha256", ponygirls.auth.Secrets.digest(token) + "\n")).top.get
    val auth = credentialed.hcursor.downField("auth").withFocus(_.mapObject(_.add("cookieSecure", Json.False).add("allowedHosts", Json.arr(Json.fromString("127.0.0.1")))
      .add("allowedOrigins", origin).add("insecureHttpOrigins", origin))).top.get
    Files.writeString(dir.resolve("blabber.json"), change(auth.mapObject(_.filterKeys(key => beside || key != "database").add("storage", Json.fromString("clickhouse")).add("clickhouse", section)
      .add("listenPort", Json.fromInt(port)).add("authReloadMs", Json.fromInt(200)))).noSpaces).toString
  }
  /** The rows of a kind as the ClickHouse server holds them: key and body of every version, in key order. */
  private def held(db: TestDatabase, kind: String): Vector[(String, String)] =
    db.rows(s"SELECT key, body FROM control WHERE kind = '$kind' ORDER BY key, seq").map(row => row.text("key") -> row.text("body"))
  /** The units of work that committed to the database. */
  private def committed(db: TestDatabase): Long = db.rows("SELECT count() AS units FROM control WHERE kind = 'commit'").head.whole("units")
  private def tables(db: TestDatabase): Long = db.rows("SELECT count() AS tables FROM system.tables WHERE database = currentDatabase()").head.whole("tables")
  private def eventually[A](what: String)(probe: => Option[A]): A = {
    val deadline = System.nanoTime() + ServingBound.toNanos
    var found = probe
    while (found.isEmpty && System.nanoTime() < deadline) { Thread.sleep(50); found = probe }
    found.getOrElse(fail(s"$what did not happen within $ServingBound"))
  }
  private def ready(server: MainChild.Child): Unit = eventually("the server's ready line") {
    if (!server.alive) fail("the server ended before it was ready: " + server.errors.mkString(" | "))
    Option.when(server.output.linesIterator.contains("blabber: ready"))(())
  }
  /** What a server that served and was stopped has said besides its access log, one JSON object for each request. */
  private def said(server: MainChild.Child): List[String] = server.output.linesIterator.filterNot(_.startsWith("{")).toList
  /** What a server on this store says at its start of its Models view: the store keeps no readings of the models. */
  private val NoModelsView = "blabber: " + Main.ModelsViewAbsent

  private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  /** A client whose request travels on a connection of its own. */
  private def alone: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  /** One request of the configured token of the service account `ci`, through `via`; the status and the body. */
  private def post(port: Int, operation: String, body: Json, via: HttpClient = client): (Int, Json) = {
    val (answer, json) = postResponse(port, operation, body, via)
    (answer.statusCode, json)
  }
  private def postResponse(port: Int, operation: String, body: Json, via: HttpClient): (HttpResponse[String], Json) = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/$operation")).timeout(JavaDuration.ofSeconds(60))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
    val answer = via.send(request, HttpResponse.BodyHandlers.ofString())
    answer -> io.circe.parser.parse(answer.body).fold(_ => fail(s"$operation answered ${answer.statusCode} without JSON"), identity)
  }
  /** What the paths of the dashboard's Models view are answered on this store, to nobody and to the configured
    * token: the status and the failure's code of each. */
  private def modelsView(port: Int): List[(Int, String)] = for {
    path <- List("/api/models/v1", "/api/models/v1/history/1h")
    credential <- List(None, Some(token))
  } yield {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).timeout(JavaDuration.ofSeconds(60)).header("Accept", "application/json")
    val answer = client.send(credential.fold(request)(secret => request.header("Authorization", "Bearer " + secret)).GET().build(), HttpResponse.BodyHandlers.ofString())
    // An answer of the view is no failure to decode: it is named as what it is.
    answer.statusCode -> (if (answer.statusCode == 200) "answered"
      else Wire.decode(api.Failure.codecJson, io.circe.parser.parse(answer.body).fold(_ => fail(s"$path answered ${answer.statusCode} without JSON"), identity)).code)
  }
  /** The store keeps no readings of the models: the paths are no operation of a server on it, whoever asks. */
  private val NoSuchOperation = List((404, "not-found"))
  private val Room = "selection"
  private val Session = "pi:m1"
  private def attach(port: Int, session: String = Session, nick: String = "main"): Int = post(port, "attach", Wire.encode(api.AttachRequest.codecJson,
    api.AttachRequest(Room, session, api.AgentInfo("tester", "host-1.example", "pi", session.stripPrefix("pi:"), "anthropic/claude-sonnet-4-5", "medium"), nick, "", api.Accept.Room, None)))._1
  /** A post of the attached session: the status, and of an answered one the sequence and whether it was a replay. */
  private def say(port: Int, body: String, requestId: String, via: HttpClient = client): (Int, Option[(Int, Boolean)]) = {
    val answer = post(port, "post", Wire.encode(api.PostRequest.codecJson, api.PostRequest(Room, Session, Nil, body, None, requestId)), via)
    (answer._1, Option.when(answer._1 == 200)(Wire.decode(api.PostResult.codecJson, answer._2)).map(result => result.seq -> result.replayed))
  }
  /** The room's Chat messages as the history route answers them: sequence and body. */
  private def history(port: Int, via: HttpClient = client): (Int, List[(Int, String)]) = {
    val answer = post(port, "history", Wire.encode(api.HistoryRequest.codecJson, api.HistoryRequest(Room, None, None, 50, false)), via)
    (answer._1, if (answer._1 != 200) Nil else Wire.decode(api.HistoryResult.codecJson, answer._2).messages.filter(_.kind == api.MessageKind.Chat).map(message => message.seq -> message.body))
  }

  store.test("serve on a database that holds nothing lays it out with production's bucket and answers an attach, a post and a history through HTTP from that database; it says at its start that it has no Models view on this store, and the view's paths are no operation of it, whoever asks; SIGTERM ends it with exit 0; a second start on the store it left writes no layout again and serves what the first stored") { case (dir, db) =>
    val port = freePort()
    val path = configuration(dir, section(db), port)
    assertEquals(tables(db), 0L)
    val first = MainChild.start(dir, "serve", path)
    val stored = try {
      ready(first)
      assertEquals(held(db, Layout), Vector(LayoutRow))
      assertEquals(attach(port), 200)
      val posted = say(port, "stored on ClickHouse", "request-1")
      assertEquals((posted._1, posted._2.map(_._2)), (200, Some(false)))
      val seq = posted._2.map(_._1).getOrElse(fail("the post's sequence"))
      assertEquals(history(port), (200, List(seq -> "stored on ClickHouse")))
      // The message is a row of the database the configuration names.
      assert(held(db, "blabber.message").exists(_._2.contains("stored on ClickHouse")), "the message's row")
      assertEquals(modelsView(port).distinct, NoSuchOperation)
      first.terminate()
      assertEquals((first.exited(ExitBound), first.errors(Serving), said(first)), (Some(0), Nil, List(NoModelsView, "blabber: ready")))
      seq
    } finally first.close()
    val second = MainChild.start(dir, "serve", path)
    try {
      ready(second)
      assertEquals(held(db, Layout), Vector(LayoutRow))
      assertEquals(history(port), (200, List(stored -> "stored on ClickHouse")))
      // The post sent again under its request id is the stored one, replayed; a new one follows it.
      assertEquals(attach(port), 200)
      assertEquals(say(port, "stored on ClickHouse", "request-1"), (200, Some(stored -> true)))
      assertEquals(say(port, "after the restart", "request-2")._1, 200)
      assertEquals(history(port)._2.map(_._2), List("stored on ClickHouse", "after the restart"))
      second.terminate()
      assertEquals((second.exited(ExitBound), second.errors(Serving), said(second)), (Some(0), Nil, List(NoModelsView, "blabber: ready")))
    } finally second.close()
  }

  test("the production collection interval and horizons") {
    assertEquals((StoreCollection.Interval, CollectionLimits.production.horizon, CollectionLimits.production.stagingHorizon),
      (10.minutes, 10.minutes, 1.hour))
  }

  store.test("scheduled collection waits for its interval and the horizons, serves during removal, and drains on shutdown") { case (dir, db) =>
    import ScheduledClickHouseMain.*
    Using.resource(new FaultProxy(db.server.uri)) { proxy =>
      val (firstGrant, startFirst, removing, release) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
      val firstAt = new AtomicLong
      proxy.arm(call => {
        val grants = call.text.startsWith("CHECK GRANT ALTER DELETE ON")
        if (grants) firstAt.set(System.currentTimeMillis())
        grants
      }, Fault.Pause(firstGrant, startFirst))
      val port = freePort()
      val path = configuration(dir, section(db, "url" -> Json.fromString(proxy.uri.toString)), port)
      val server = MainChild.startWithMain(dir, "blabber.ScheduledClickHouseMain", "serve", path)
      val kind = "test.collection.schedule"
      val orphan = "scheduleorphan"
      def physical = {
        val row = db.rows(s"SELECT (SELECT count() FROM control WHERE kind = '$kind') AS versions, " +
          s"(SELECT count() FROM retrieval_chunks_v3 WHERE body = '$orphan') AS staged, toUnixTimestamp64Milli(now64(3)) AS stamp").head
        (row.whole("versions") -> row.whole("staged"), row.whole("stamp"))
      }
      def passes = proxy.calls.count(_.text.startsWith("CHECK GRANT ALTER DELETE ON"))
      def reports = server.output.linesIterator.filter(_.startsWith("blabber: collection head=")).toList
      try {
        ready(server)
        Engines.await(firstGrant)
        val waitingAt = server.output.linesIterator.collectFirst { case line if line.startsWith(Waiting) => line.stripPrefix(Waiting).toLong }.get
        assert(firstAt.get() - waitingAt >= Interval.toMillis, "the first collection pass started before the configured delay")
        val (deleted, agedFrom, stagedAt) = ClickHouseEngine.resource(bounds(EngineConfig.production(db.endpoint))).use { engine =>
          for {
            chunks <- engine.read(CollectionTables.in(_, "blabber").find(_.name == "retrieval_chunks_v3").get)
            stagedAt <- engine.staging { stages =>
              val stage = stages.open(chunks, "fixture", "unnamed")
              stage.insert(List(StagedRow(0, chunks.columns.map {
                // One value a column of the adapter's table as it is declared here: the fixture follows its layout.
                case StagedColumn.Text("chunk_id") => StagedValue.Text("id")
                case StagedColumn.Text("body") => StagedValue.Text(orphan)
                case StagedColumn.Text(_) | StagedColumn.SearchableText(_) => StagedValue.Text("")
                case StagedColumn.Texts(_, _) => StagedValue.Texts(Vector.empty)
                case StagedColumn.Wholes(_) => StagedValue.Wholes(Vector.empty)
                case StagedColumn.Vector(_, dimension) => StagedValue.Vector(Vector.fill(dimension)(0f))
              })))
              stage.id.takeWhile(_ != '-').toLong
            }
            _ <- engine.write(_.put(Row(kind, "key", "removed by schedule", Columns.empty)))
            (deleted, agedFrom) <- engine.write { view => view.delete(kind, "key"); (view.head + 1, view.stamp) }
          } yield (deleted, agedFrom, stagedAt)
        }.unsafeRunSync()
        assertEquals(physical._1, (2L, 1L))
        startFirst.countDown()
        val early = eventually("the first collection report")(reports.headOption)
        val floor = "floor=[0-9]+\\.\\.([0-9]+)".r.findFirstMatchIn(early).get.group(1).toLong
        assert(floor < deleted, early)
        assertEquals(physical._1, (2L, 1L))
        eventually("automatic removal of old rows and the unnamed stage") {
          val ((versions, staged), stamp) = physical
          if (versions < 2) assert(stamp > agedFrom + Horizon.toMillis, "collection removed a version before the slot horizon")
          if (staged == 0) assert(stamp > stagedAt + (Horizon * 2).toMillis, "collection removed a stage before it was eligible")
          Option.when(versions == 0 && staged == 0)(())
        }
        val removed = eventually("the automatic staged removal report")(reports.find(_.contains("staged=[retrieval_chunks_v3:1]")))
        assert(removed.contains(s"horizon-ms=${Horizon.toMillis}"), removed)

        proxy.arm(_.text.contains("FROM system.mutations"), Fault.Pause(removing, release))
        Engines.await(removing)
        val underway = passes
        val logged = reports.size
        Thread.sleep((Interval * 2).toMillis)
        assertEquals(passes, underway)
        assertEquals(attach(port), 200)
        server.terminate()
        assertEquals(server.exited(Interval * 2), None)
        assertEquals(passes, underway)
        release.countDown()
        assertEquals((server.exited(ExitBound), server.errors(Serving), passes, reports.size), (Some(0), Nil, underway, logged + 1))
      } finally { startFirst.countDown(); release.countDown(); server.close() }
    }
  }

  store.test("a write whose slot another process takes for collection is retryable and stores nothing") { case (dir, db) =>
    Using.resource(new FaultProxy(db.server.uri)) { proxy =>
      val port = freePort()
      val operator = configuration(Files.createDirectory(dir.resolve("operator")), section(db), port)
      val path = configuration(dir, section(db, "url" -> Json.fromString(proxy.uri.toString)), port)
      val server = MainChild.start(dir, "serve", path)
      val (writing, release) = (new CountDownLatch(1), new CountDownLatch(1))
      val body = "a message held beside collection"
      proxy.arm(call => FaultProxy.commit(call) && call.text.contains(body), Fault.Pause(writing, release))
      try {
        ready(server)
        assertEquals(attach(port), 200)
        val requestId = "collection-loser"
        val payload = Wire.encode(api.PostRequest.codecJson, api.PostRequest(Room, Session, Nil, body, None, requestId))
        val pending = CompletableFuture.supplyAsync(() => postResponse(port, "post", payload, client))
        Engines.await(writing)
        val (exit, errors, report) = MainChild.run(dir, ExitBound, "collect-store", operator)
        assertEquals((exit, errors), (0, Nil))
        assert(report.startsWith("head=") && report.contains(" conflicts=0 ") && report.contains(" ended=[] unfinished=[] "), report)
        assertEquals(held(db, "engine.floor").size, 1)
        release.countDown()
        val (response, json) = pending.get(ExitBound.toMillis, TimeUnit.MILLISECONDS)
        assertEquals((response.statusCode, Wire.decode(api.Failure.codecJson, json).code, response.headers.firstValue("Retry-After").orElse("")),
          (503, "unavailable", "1"))
        assertEquals(history(port), (200, Nil))
        assert(!held(db, "blabber.message").exists(_._2.contains(body)))
        assert(!held(db, "blabber.request").exists(_._1.contains(requestId)))
        assertEquals(say(port, body, requestId), (200, Some((1, false))))
      } finally { release.countDown(); server.close() }
    }
  }

  store.test("collect-store runs one pass on an existing ClickHouse store and prints its report") { case (dir, db) =>
    val path = configuration(dir, section(db), freePort())
    assertEquals(MainChild.run(dir, ExitBound, "migrate", path), (0, Nil, ""))
    val (status, errors, output) = MainChild.run(dir, ExitBound, "collect-store", path)
    assertEquals((status, errors), (0, Nil))
    assert(output.linesIterator.exists(line => line.startsWith("head=") && line.contains(" stage-floor=")), output)
    assertEquals(held(db, "engine.floor").size, 1)
  }

  store.test("migrate upgrades the pre-collection layout without changing the recorded bucket or body limit") { case (dir, db) =>
    val path = configuration(dir, section(db), freePort())
    assertEquals(MainChild.run(dir, ExitBound, "migrate", path), (0, Nil, ""))
    ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use(_.write { view =>
      view.put(Row(Layout, "version", """{"layout":3,"bucket":16,"bodyBytes":65536}""", Columns.empty))
    }).unsafeRunSync()
    assertEquals(MainChild.run(dir, ExitBound, "migrate", path), (0, Nil, ""))
    assertEquals(held(db, Layout).last, "version" -> """{"layout":4,"bucket":16,"bodyBytes":65536}""")
  }

  store.test("check-config reaches no store; migrate lays out the database the configuration names and a second migrate writes nothing; serve starts on the store migrate left") { case (dir, db) =>
    val port = freePort()
    val path = configuration(dir, section(db), port)
    assertEquals(MainChild.run(dir, ExitBound, "check-config", path), (0, Nil, ""))
    assertEquals(tables(db), 0L)
    assertEquals(MainChild.run(dir, ExitBound, "migrate", path), (0, Nil, ""))
    assertEquals(held(db, Layout), Vector(LayoutRow))
    val migrated = committed(db)
    assertEquals(MainChild.run(dir, ExitBound, "migrate", path), (0, Nil, ""))
    assertEquals((held(db, Layout), committed(db), migrated), (Vector(LayoutRow), 1L, 1L))
    val server = MainChild.start(dir, "serve", path)
    try {
      ready(server)
      assertEquals((attach(port), held(db, Layout)), (200, Vector(LayoutRow)))
      server.terminate()
      assertEquals((server.exited(ExitBound), server.errors(Serving), said(server)), (Some(0), Nil, List(NoModelsView, "blabber: ready")))
    } finally server.close()
  }

  store.test("a serving process whose engine meets its fault, a log that contradicts itself, ends by itself: one failure line of the stage serve with the code store-fault, and exit 1") { case (dir, db) =>
    val port = freePort()
    val server = MainChild.start(dir, "serve", configuration(dir, section(db), port))
    try {
      ready(server)
      assertEquals(attach(port), 200)
      // A header that names another prev than the head before it: what a slot written twice would leave.
      Engines.breakChain(db)
      // The next unit of the process that may write meets it: the reload of the accounts, within its interval.
      assertEquals(server.exited(ExitBound), Some(1))
      assertEquals(server.errors(Serving), List("blabber failure stage=serve code=store-fault error=ClickHouseFailure message=\"store-fault\""))
    } finally server.close()
  }

  /** `json` with `limits.bodyBytes` of `bytes`. */
  private def bodies(bytes: Int)(json: Json): Json = json.hcursor.downField("limits").withFocus(_.mapObject(_.add("bodyBytes", Json.fromInt(bytes)))).top.get
  /** The layout row of a store whose record of the largest body is `bytes`. */
  private def recorded(bytes: Int): (String, String) = "version" -> s"""{"layout":4,"bucket":1024,"bodyBytes":$bytes}"""
  /** A body of `bytes` bytes that is as heavy in an answer of the store as a body of that size can be: control
    * characters, which a JSON document writes in six characters each and an answer of the engine in seven. The first
    * tells the body `n` from the others (a sender's body is not stored twice within the duplicate window) and weighs
    * what the others weigh. */
  private def heaviest(bytes: Int, n: Int): String = (0x0E + n).toChar.toString + "\u0001" * (bytes - 1)
  /** A request whose answer may be tens of megabytes: the status and the answer's bytes, not decoded. */
  private def heavy(port: Int, operation: String, body: Json): (Int, Array[Byte]) = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/$operation")).timeout(JavaDuration.ofSeconds(120))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
    answer.statusCode -> answer.body
  }
  /** How often `bytes` holds the six characters by which a JSON document writes U+0001. */
  private def controls(bytes: Array[Byte]): Long = {
    val mark = ("\\" + "u0001").getBytes(java.nio.charset.StandardCharsets.US_ASCII)
    var (count, at) = (0L, 0)
    while (at <= bytes.length - mark.length) {
      if ((0 until mark.length).forall(offset => bytes(at + offset) == mark(offset))) { count += 1; at += mark.length } else at += 1
    }
    count
  }
  /** The room list as the token's account reads it: the status and the body. */
  private def rooms(port: Int): (Int, String) = {
    val answer = client.send(HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/rooms")).timeout(JavaDuration.ofSeconds(60))
      .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString())
    answer.statusCode -> answer.body
  }
  /** `work` beside a server that serves the configuration `path` and is then stopped as a supervisor stops it. */
  private def serving[A](dir: Path, path: String)(work: => A): A = {
    val server = MainChild.start(dir, "serve", path)
    try {
      ready(server)
      val result = work
      server.terminate()
      assertEquals((server.exited(ExitBound), server.errors(Serving)), (Some(0), Nil))
      result
    } finally server.close()
  }

  store.test("migrate-store to ClickHouse retires PostgreSQL and makes the transferred chat searchable by stem") { case (dir, db) =>
    TransferPostgres.source.use { _ => IO.blocking {
      val port = freePort()
      val path = configuration(dir, section(db), port, change = _.mapObject(_.add("database", TransferPostgres.section)))
      val config = io.circe.parser.parse(Files.readString(Path.of(path))).fold(throw _, identity)
      val source = Files.writeString(dir.resolve("source.json"), config.mapObject(_.add("storage", Json.fromString("postgresql"))).noSpaces).toString
      val text = "moved from PostgreSQL to ClickHouse under a clear sky"
      serving(dir, source) {
        assertEquals(attach(port), 200)
        assertEquals(post(port, "post", Wire.encode(api.PostRequest.codecJson,
          api.PostRequest(Room, Session, Nil, text, None, "transfer-main")))._1, 200)
      }
      val migrated = MainChild.run(dir, ExitBound, "migrate-store", path)
      assertEquals(migrated._1, 0, migrated._2.mkString(" | "))
      val old = MainChild.run(dir, ExitBound, "serve", source)
      assertEquals(old._1, 1)
      assert(old._2.exists(_.contains("PostgreSQL store is retired")))
      serving(dir, path) {
        val (status, found) = post(port, "history", Wire.encode(api.HistoryRequest.codecJson, api.HistoryRequest(Room, None, None, 50, false)))
        assertEquals(status, 200)
        assertEquals(Wire.decode(api.HistoryResult.codecJson, found).messages.map(_.body), List(text))
        val (searchStatus, hits) = search(port, "skies", api.SearchMode.Lexical)
        assertEquals(searchStatus, 200)
        assertEquals(Wire.decode(api.SearchResult.codecJson, hits).hits.map(_.message.body), List(text))
      }
    }}.unsafeToFuture()
  }

  store.test("a live PostgreSQL pull reports retirement after its first read") { case (dir, db) =>
    TransferPostgres.source.use { (_, storage) => IO.blocking {
      val port = freePort()
      val path = configuration(dir, section(db), port, change = _.mapObject(_.add("database", TransferPostgres.section)))
      val config = io.circe.parser.parse(Files.readString(Path.of(path))).fold(throw _, identity)
      val source = Files.writeString(dir.resolve("source.json"), config.mapObject(_.add("storage", Json.fromString("postgresql"))).noSpaces).toString
      val running = MainChild.start(dir, "serve", source)
      try {
        ready(running)
        assertEquals(attach(port), 200)
        val waitMs = blabber.support.Fixtures.limits.pullMaxWait.toMillis.toInt
        val body = Wire.encode(api.PullRequest.codecJson, api.PullRequest(Room, Session, 0, 1, waitMs, api.Activity.Busy)).noSpaces
        val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/pull")).timeout(JavaDuration.ofSeconds(60))
          .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
          .POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val pull = client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        eventually("the first acknowledgement of the pull") {
          val reported = storage.chat.read(_.participantBySession(Room, "ci", Session).exists(_.activity == blabber.domain.Activity.Busy)).unsafeRunSync()
          Option.when(reported)(())
        }
        val migrated = MainChild.run(dir, ExitBound, "migrate-store", path)
        assertEquals(migrated._1, 0, migrated._2.mkString(" | "))
        val answer = pull.get(ExitBound.toMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(answer.statusCode(), 503)
        val failure = Wire.decode(api.Failure.codecJson, io.circe.parser.parse(answer.body()).fold(throw _, identity))
        assertEquals(failure.message, "the PostgreSQL store is retired; use the destination")
        assert(running.output.linesIterator.contains("blabber failure route=pull error=store-retired"))
      } finally running.close()
    }}.unsafeToFuture()
  }

  // Ten bodies of a megabyte travel through HTTP, in and out twice: the case's time is theirs.
  store.test("the store's record of the largest body over three starts of one database: a start with a larger limits.bodyBytes raises the record in its own migrate stage and stores bodies of that size; a start with the smaller limit again leaves the record, and a history, a pull and the room list answer what was stored under the larger one: more of the heaviest bodies than one answer of the store holds") { case (dir, db) =>
    val port = freePort()
    val (small, large, heavyBodies) = (8192, blabber.domain.Limits.MaxBodyBytes, 10)
    val Reader = "pi:m2"
    def limited(name: String, bytes: Int): String = configuration(Files.createDirectory(dir.resolve(name)), section(db), port, change = bodies(bytes))
    // The first start lays the store out under the example's limit of a body.
    serving(dir, limited("first", small))(assertEquals(held(db, Layout), Vector(recorded(small))))
    // A start with a larger limit: its own migrate stage has raised the record before it serves, and it stores bodies
    // of that size. Ten of the heaviest: a page of such rows is 8, and ten are beyond one answer of the store.
    serving(dir, limited("second", large)) {
      assertEquals(held(db, Layout), Vector(recorded(small), recorded(large)))
      // A second session of the room is there when they are stored: a pull delivers a session what others posted.
      assertEquals((attach(port), attach(port, Reader, "reader")), (200, 200))
      (0 until heavyBodies).foreach(n => assertEquals(say(port, heaviest(large, n), s"heavy-$n")._1, 200, s"the heavy post $n"))
    }
    // A start with the smaller limit again: nothing lowers the record, and what was stored under the larger limit is
    // read by the page that the record counts, where the limit alone would ask for all ten rows in one statement.
    serving(dir, limited("third", small)) {
      assertEquals(held(db, Layout), Vector(recorded(small), recorded(large)))
      val history = heavy(port, "history", Wire.encode(api.HistoryRequest.codecJson, api.HistoryRequest(Room, None, None, 50, false)))
      assertEquals((history._1, controls(history._2)), (200, heavyBodies.toLong * (large - 1)))
      val pull = heavy(port, "pull", Wire.encode(api.PullRequest.codecJson, api.PullRequest(Room, Reader, 0, 50, 0, api.Activity.Idle)))
      assertEquals((pull._1, controls(pull._2)), (200, heavyBodies.toLong * (large - 1)))
      // The list is asked by the token's account, which has two agent sessions and no person in the room: it reads the
      // newest message and makes no unread count, and so answers whichever way a page is counted. It shows that the
      // list is served, not the record; the unread count's page is held against the storage (`ClickHouseStorageSuite`,
      // "the room list's unread count"). What depends on the record here: this start itself (its projection), the
      // history and the pull.
      val listed = rooms(port)
      assert(listed._1 == 200 && listed._2.contains("\"" + Room + "\""), s"the room list: ${listed._1}")
      // What this start stores is bounded by its own limit.
      assertEquals(say(port, heaviest(small, 0), "small")._1, 200)
      assertEquals(held(db, Layout), Vector(recorded(small), recorded(large)))
    }
  }

  /** A request that failed: the status and the failure's code. */
  private def refused(answer: (Int, Json)): (Int, String) = (answer._1, Wire.decode(api.Failure.codecJson, answer._2).code)
  private val Unavailable = (503, "unavailable")
  private def historyAsked(port: Int, via: HttpClient): (Int, Json) =
    post(port, "history", Wire.encode(api.HistoryRequest.codecJson, api.HistoryRequest(Room, None, None, 50, false)), via)
  private val ReloadRefused = "blabber: accounts: configuration reload refused: ClickHouseFailure"
  private val ReloadApplied = "blabber: accounts: configuration reload applied"
  /** The request log's line of a request that the store failed. */
  private def failed(route: String): String = s"blabber failure route=$route error=ClickHouseFailure"

  // From the moment the server is killed each request travels on a connection of its own (`alone`): while the reload
  // of the accounts is refused a request is answered before its body is read, and the listener then closes that
  // connection, so that a request sent on it at once would meet the close and not an answer.
  store.test("a serving process whose ClickHouse server goes away answers its requests unavailable and says once that the reload of the accounts is refused; once the server is back the same process says that the reload is applied and serves again, its first write after one more unavailable; SIGTERM ends it with exit 0") { case (dir, db) =>
    val port = freePort()
    val server = MainChild.start(dir, "serve", configuration(dir, section(db), port))
    try {
      ready(server)
      assertEquals(attach(port), 200)
      val before = say(port, "before the server went away", "request-1")
      assertEquals((before._1, before._2.map(_._2)), (200, Some(false)))
      val first = before._2.map(_._1).getOrElse(fail("the post's sequence"))
      db.server.kill()
      // The owned server answers again for the cases after this one, whatever this one meets.
      try {
        assertEquals(refused(historyAsked(port, alone)), Unavailable)
        // The next reload of the accounts meets the store away, within its interval, and is published as refused: every
        // account decision fails closed from then on.
        eventually("the line of the refused reload")(Option.when(said(server).contains(ReloadRefused))(()))
        assertEquals(refused(historyAsked(port, alone)), Unavailable)
        assertEquals(say(port, "while the server was away", "request-away", alone)._1, 503)
        assert(server.alive, "the process ended while its ClickHouse server was away: " + server.errors.mkString(" | "))
      } finally db.server.start()
      // A reload that finds the store is published, and requests are served again: the same process.
      eventually("a read after the ClickHouse server came back")(Option.when(historyAsked(port, alone)._1 == 200)(()))
      assertEquals(history(port, alone), (200, List(first -> "before the server went away")))
      // The engine's writer was registered with the server that died: its first block is refused, and it registers again.
      assertEquals(say(port, "after the server came back", "request-2", alone)._1, 503)
      assertEquals(say(port, "after the server came back", "request-2", alone), (200, Some((first + 1) -> false)))
      assertEquals(history(port, alone)._2, List(first -> "before the server went away", (first + 1) -> "after the server came back"))
      server.terminate()
      assertEquals((server.exited(ExitBound), server.errors(Serving)), (Some(0), Nil))
      // One line when the outcome of the reloads changes, however many reloads met the store away; and the request
      // log's line for each request that the store failed.
      assertEquals(said(server).filter(_.startsWith("blabber: ")), List(NoModelsView, "blabber: ready", ReloadRefused, ReloadApplied))
      assertEquals(said(server).filterNot(_.startsWith("blabber: ")).toSet, Set(failed("history"), failed("post")))
    } finally server.close()
  }

  // Real time: the start wait of the configuration, given short.
  store.test("a start whose ClickHouse server does not answer waits clickhouse.startWaitMs and ends with the wait's line, one failure line of the stage database-wait and exit 1; the database section beside it is not asked") { case (dir, db) =>
    // Nothing listens at the port. The section `database` beside it names a PostgreSQL server that is not there either:
    // the lines are the selected store's.
    val away = configuration(dir, section(db, "url" -> Json.fromString("http://127.0.0.1:1"), "startWaitMs" -> Json.fromInt(1000)), freePort(), beside = true)
    Vector("serve", "migrate").foreach { command =>
      val started = System.nanoTime()
      assertEquals(MainChild.run(dir, ExitBound, command, away), (1, List("blabber database-wait code=clickhouse-unreachable",
        "blabber failure stage=database-wait code=clickhouse-unreachable error=ClickHouseWaitFailure message=\"database-wait-timeout\""), ""), command)
      assert((System.nanoTime() - started).nanos >= 1.second, command)
    }
    assertEquals(tables(db), 0L)
  }

  store.test("a password the ClickHouse server refuses, and a database it does not have, end a start at once, in the stage database-wait, with the server's code and exit 1; no line holds the password") { case (dir, db) =>
    val wrong = "synthetic-wrong-password-not-a-secret"
    val refused = configuration(dir, section(db, "passwordFile" -> Json.fromString(Files.writeString(dir.resolve("wrong.password"), wrong).toString)), freePort())
    val absent = configuration(Files.createDirectory(dir.resolve("absent")), section(db, "database" -> Json.fromString(db.name + "_absent")), freePort())
    Vector("migrate", "serve").foreach { command =>
      val (exit, errors, output) = MainChild.run(dir, ExitBound, command, refused)
      assert(!errors.exists(_.contains(wrong)) && !output.contains(wrong), command)
      assertEquals((exit, errors, output), (1, List("blabber failure stage=database-wait code=clickhouse-194 error=ClickHouseWaitFailure message=\"database-unavailable\""), ""), command)
      assertEquals(MainChild.run(dir, ExitBound, command, absent),
        (1, List("blabber failure stage=database-wait code=clickhouse-81 error=ClickHouseWaitFailure message=\"database-unavailable\""), ""), command)
    }
    assertEquals(tables(db), 0L)
  }

  store.test("a store of a layout this binary does not know ends migrate and serve in the stage migrate as a configuration fault, with exit 1, and nothing is written to it") { case (dir, db) =>
    val path = configuration(dir, section(db), freePort())
    val other = "version" -> """{"layout":2,"bucket":1024}"""
    ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use { engine =>
      engine.createTables(Nil) *> engine.write(_.put(Row(Layout, other._1, other._2, Columns.empty)))
    }.unsafeRunSync()
    Vector("migrate", "serve").foreach { command =>
      assertEquals(MainChild.run(dir, ExitBound, command, path),
        (1, List("blabber failure stage=migrate code=config error=ConfigFault message=\"unknown database migration\""), ""), command)
    }
    assertEquals((held(db, Layout), committed(db)), (Vector(other), 1L))
    // The refusal is of the number, not of a member that the row above lacks: a row with every member this binary
    // writes, under a later number, on a database of its own.
    val later = new TestDatabase(OwnedServer.required)
    try {
      val complete = "version" -> """{"layout":5,"bucket":1024,"bodyBytes":8192}"""
      val laterPath = configuration(Files.createDirectory(dir.resolve("later")), section(later), freePort())
      ClickHouseEngine.resource(EngineConfig.production(later.endpoint)).use { engine =>
        engine.createTables(Nil) *> engine.write(_.put(Row(Layout, complete._1, complete._2, Columns.empty)))
      }.unsafeRunSync()
      Vector("migrate", "serve").foreach { command =>
        assertEquals(MainChild.run(dir, ExitBound, command, laterPath),
          (1, List("blabber failure stage=migrate code=config error=ConfigFault message=\"unknown database migration\""), ""), s"later $command")
      }
      assertEquals((held(later, Layout), committed(later)), (Vector(complete), 1L))
    } finally later.close()
    // What this binary lays out: one account layout, and the index layout and its lexical rule binding.
    val laid = new TestDatabase(OwnedServer.required)
    try {
      assertEquals(MainChild.run(dir, ExitBound, "migrate", configuration(Files.createDirectory(dir.resolve("laid")), section(laid), freePort())), (0, Nil, ""))
      assertEquals((held(laid, AccountLayout._1), held(laid, IndexLayout._1), held(laid, LexicalRuleRow._1)),
        (Vector(AccountLayout._2 -> "2"), Vector(IndexLayout._2 -> "3"), Vector(LexicalRuleRow._2 -> ponygirls.retrieval.lexical.LexicalRule.id.specSha256)))
    } finally laid.close()
    // A foreign account layout, the previous index layout, or an earlier index whose only rows are jobs.
    val earlierJob = "retrieval.job" -> (IndexLayout._2 + "/aXRlbQ")
    Vector((AccountLayout, "3", "accounts", AccountsOfAnotherLayout),
      (IndexLayout, EarlierIndexLayout, "index", IndexOfAnotherLayout),
      (earlierJob, "{}", "unmarked-index", IndexOfAnotherLayout)).foreach { case ((kind, key), body, name, line) =>
      val store = new TestDatabase(OwnedServer.required)
      try {
        val path = configuration(Files.createDirectory(dir.resolve(name)), section(store), freePort())
        ClickHouseEngine.resource(EngineConfig.production(store.endpoint)).use { engine =>
          engine.createTables(Nil) *> engine.write(_.put(Row(kind, key, body, Columns.empty)))
        }.unsafeRunSync()
        Vector("migrate", "serve").foreach(command => assertEquals(MainChild.run(dir, ExitBound, command, path), (1, List(line), ""), s"$name $command"))
        assertEquals((held(store, kind), committed(store)), (Vector(key -> body), 1L), name)
      } finally store.close()
    }
  }

  /** The kind of the rows of the store's record of adopted manifests, and the key of the first adoption of the
    * namespace `blabber`, as they are in the store. */
  private val Adoptions = "retrieval.manifest"
  private val FirstAdoption = "YmxhYmJlcg/0000000000000000001"
  private def credential(dir: Path): Path = Files.writeString(dir.resolve("embedding.credential"), "")
  /** A search of the room for the word in `mode`: the status and the body as the wire carries them. */
  private def search(port: Int, word: String, mode: api.SearchMode): (Int, Json) =
    post(port, "search", Wire.encode(api.SearchRequest.codecJson, api.SearchRequest(word, mode, Some(Room), None, None, false, false, 0, 10)))
  /** The bodies a semantic search of the room finds for the word, and how many messages it counts as not embedded yet. */
  private def found(port: Int, word: String): (Int, List[String], Long) = {
    val answer = search(port, word, api.SearchMode.Semantic)
    if (answer._1 != 200) (answer._1, Nil, 0L) else { val result = Wire.decode(api.SearchResult.codecJson, answer._2); (200, result.hits.map(_.message.body), result.pending) }
  }
  /** What the wire carries for a search by meaning whose query could not be embedded, written out: the status, and
    * the body's code and message as the frozen contract has them. */
  private val QueryEmbeddingFailed = (503, io.circe.parser.parse("""{"code":"unavailable","message":"query embedding failed","reason":null}""").fold(throw _, identity))

  store.test("with an embedding endpoint that reports its identity and that nothing serves, on a store without a saved manifest: migrate lays the store out and ends with exit 0, for it asks no embedding service; serve does not come up: one failure line of the stage manifest with the code model-identity-unknown, and exit 1; no adoption is a row of the store") { case (dir, db) =>
    val (operationUrl, manifestUrl) = ManifestServer.nowhere()
    val path = configuration(dir, section(db), freePort(), change = ManifestServer.configured(ManifestServer.reporting(operationUrl, manifestUrl, credential(dir))))
    assertEquals(MainChild.run(dir, ExitBound, "check-config", path), (0, Nil, ""))
    assertEquals(MainChild.run(dir, ExitBound, "migrate", path), (0, Nil, ""))
    assertEquals(held(db, Layout), Vector(LayoutRow))
    // The HTTP client of the embedding service logs through SLF4J, whose notices are the JVM's (`Serving`).
    val refused = MainChild.start(dir, "serve", path)
    try assertEquals((refused.exited(ExitBound), refused.errors(Serving), refused.output), (Some(1), List("blabber failure stage=manifest code=model-identity-unknown " +
      "error=RetrievalError message=\"the embedding service did not report its manifest (model-transport) and none is saved\""), ""))
    finally refused.close()
    assertEquals(held(db, Adoptions), Vector.empty)
  }

  store.test("serve with an embedding endpoint that reports its identity says that it adopted the service's manifest, whose document is a row of the store, embeds a posted message under the manifest's prefix and answers a semantic search with it through HTTP, and has no Models view either; a second start says that it kept the manifest, records no adoption and finds the message without asking for its vector again") { case (dir, db) =>
    val port = freePort()
    val body = "kestrel over the harbour"
    val manifest = ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions)
    val (service, release) = ManifestServer.resource.allocated.unsafeRunSync()
    try {
      service.serve(manifest).unsafeRunSync()
      val path = configuration(dir, section(db), port, change = ManifestServer.configured(ManifestServer.reporting(service.operationUrl, service.manifestUrl, credential(dir))))
      val first = MainChild.start(dir, "serve", path)
      try {
        ready(first)
        assertEquals(held(db, Adoptions), Vector(FirstAdoption -> manifest.json.noSpaces))
        assertEquals((attach(port), say(port, body, "request-1")._1), (200, 200))
        // The worker of the process embeds it by itself.
        eventually("the message is embedded and found by meaning")(Option.when(found(port, "harbour") == (200, List(body), 0L))(()))
        // With an embedding endpoint too: the server measures none of the calls it just made.
        assertEquals(modelsView(port).distinct, NoSuchOperation)
        first.terminate()
        assertEquals((first.exited(ExitBound), first.errors(Serving), said(first)), (Some(0), Nil, List("blabber: " + ManifestEvent.Adopted(None, manifest).line, NoModelsView, "blabber: ready")))
      } finally first.close()
      val sent = service.received(ManifestServer.DocumentPrefix).unsafeRunSync()
      assertEquals(sent, Vector(body))
      val second = MainChild.start(dir, "serve", path)
      try {
        ready(second)
        assertEquals(found(port, "harbour"), (200, List(body), 0L))
        second.terminate()
        assertEquals((second.exited(ExitBound), second.errors(Serving), said(second)), (Some(0), Nil, List("blabber: " + ManifestEvent.Kept(manifest.id).line, NoModelsView, "blabber: ready")))
        assertEquals((held(db, Adoptions), service.received(ManifestServer.DocumentPrefix).unsafeRunSync()), (Vector(FirstAdoption -> manifest.json.noSpaces), sent))
      } finally second.close()
    } finally release.unsafeRunSync()
  }

  store.test("a serving process whose embedding service starts to report another manifest and to stamp its answers with it holds: through HTTP a semantic and a hybrid search are answered 503 with the code unavailable and the message \"query embedding failed\", no request for a vector reaches the service, and a lexical search is answered as before") { case (dir, db) =>
    val port = freePort()
    val body = "kestrel over the harbour"
    val manifest = ManifestServer.manifest("checkpoint-1", ManifestServer.NativeDimensions)
    val other = ManifestServer.manifest("checkpoint-2", ManifestServer.NativeDimensions)
    val changed = "blabber: " + ManifestEvent.Changed(manifest.id, other).line
    val (service, release) = ManifestServer.resource.allocated.unsafeRunSync()
    try {
      service.serve(manifest).unsafeRunSync()
      val server = MainChild.start(dir, "serve", configuration(dir, section(db), port,
        change = ManifestServer.configured(ManifestServer.reporting(service.operationUrl, service.manifestUrl, credential(dir)))))
      try {
        ready(server)
        assertEquals((attach(port), say(port, body, "request-1")._1), (200, 200))
        eventually("the message is embedded and found by meaning")(Option.when(found(port, "harbour") == (200, List(body), 0L))(()))
        service.serve(other).unsafeRunSync()
        // The first answer under the other manifest is refused by its stamp, and the binding asks its service at once.
        assertEquals(search(port, "harbour", api.SearchMode.Semantic), QueryEmbeddingFailed)
        eventually("the line of a service that reports another manifest")(Option.when(said(server).contains(changed))(()))
        // The binding's state is `Changed` from that line on: both modes by meaning, and nothing is asked of the service.
        val asked = service.received.unsafeRunSync()
        assertEquals(search(port, "harbour", api.SearchMode.Semantic), QueryEmbeddingFailed)
        assertEquals(search(port, "harbour", api.SearchMode.Hybrid), QueryEmbeddingFailed)
        assertEquals(service.received.unsafeRunSync(), asked)
        val lexical = search(port, "harbour", api.SearchMode.Lexical)
        assertEquals((lexical._1, Wire.decode(api.SearchResult.codecJson, lexical._2).hits.map(_.message.body)), (200, List(body)))
        server.terminate()
        assertEquals((server.exited(ExitBound), server.errors(Serving), said(server)), (Some(0), Nil, List("blabber: " + ManifestEvent.Adopted(None, manifest).line, NoModelsView, "blabber: ready", changed)))
      } finally server.close()
    } finally release.unsafeRunSync()
  }
}

object ScheduledClickHouseMain extends cats.effect.IOApp {
  val Interval = 2.seconds
  val Horizon = 6.seconds
  val Waiting = "fixture collection wait started at="
  def bounds(config: EngineConfig): EngineConfig = config.copy(units = config.units.copy(duration = 2.seconds),
    collection = config.collection.copy(horizon = Horizon, stagingHorizon = Horizon))
  def run(args: List[String]): IO[cats.effect.ExitCode] =
    Main.runWithCollectionTiming(args, IO.realTime.flatMap(at => IO.println(Waiting + at.toMillis)) *> IO.sleep(Interval), bounds)
}
