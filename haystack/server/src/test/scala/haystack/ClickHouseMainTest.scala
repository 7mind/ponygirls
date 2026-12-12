package haystack

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import haystack.auth.{AuthFixtures, MainFixtures}
import haystack.http.Wire
import haystack.storage.clickhouse.StoreCollection
import haystack.storage.TestSupport
import haystack.storage.clickhouse.HaystackKinds
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.Path
import java.time.Duration as JavaDuration
import ponygirls.clickhouse.{Answer, ClickHouseEngine, Columns, EngineConfig, Engines, OwnedServer, Payload, Row, Statement, TestDatabase, execute}
import java.util.concurrent.{CompletableFuture, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.clickhouse.{CollectionLimits, Fault, FaultProxy, StagedColumn, StagedRow, StagedValue}
import ponygirls.retrieval.clickhouse.CollectionTables
import scala.concurrent.duration.*
import scala.util.Using

/** ClickHouse only: the server as `Main` runs it, in a child JVM as deployed, from a configuration file that selects
  * ClickHouse and has no `database` section: `migrate`, `serve`, a write and reads through HTTP, the ClickHouse server
  * away at a start and under a serving process, a database the server does not have, a store this binary cannot read.
  * A case's database is one of its own on the server the runner owns (the engine's fixture), named in the file as a
  * deployment names its own; the fixture kills and starts that server. What the storage does behind the ports has its
  * own suites (the contract suites on three stores, `ClickHouseItemsTest`); these cases hold that `Main` selects it,
  * and that a start waits, proceeds and fails as the restart-robustness spec says of a start. */
final class ClickHouseMainTest extends munit.FunSuite {
  import AuthFixtures.*
  import MainFixtures.*
  override val munitTimeout = 120.seconds
  /** A command that ends by itself does so within seconds; the bound only stops a hung child. */
  private val ExitBound = 30.seconds
  /** A server is ready, and a serving one has reloaded its accounts, well within this; the bound only ends a case
    * whose server never is. */
  private val ServingBound = 60.seconds
  private val Project = "agent-activity"
  /** What is not the service's on the stderr of a child that came to serve. */
  private val Serving = KnownJvmNotices ++ BoundListenerNotices

  /** A directory and a database of the case's own; the owned server answers again before the database is removed,
    * whatever the case met. */
  private val store = FunFixture[(Path, TestDatabase)](
    _ => (java.nio.file.Files.createTempDirectory("haystack-clickhouse-main-"), new TestDatabase(OwnedServer.required)),
    { case (dir, db) =>
      try {
        if (!db.direct.execute(Statement("SELECT 1 FORMAT JSONEachRow", Nil, Nil, Payload.Alone)).isInstanceOf[Answer.Done[?]]) db.server.start()
        db.close()
      } finally Using.resource(java.nio.file.Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder()).forEach(java.nio.file.Files.delete(_)))
    })
  private def freePort(): Int = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
  /** A complete configuration that selects ClickHouse: the database `database` on the owned server, no section
    * `database`, a listener on `port` whose own origin is the allowed one. `members` go into the section. */
  private def configuration(dir: Path, db: TestDatabase, database: String, port: Int, members: (String, Json)*): Path = {
    val section = clickhouse(db.server.uri.toString, database, db.server.user, (db.server.passwordFile.map(file => "passwordFile" -> Json.fromString(file.toString)).toVector ++ members)*)
    val own = Vector("listenPort" -> Json.fromInt(port), "authReloadMs" -> Json.fromInt(200), "auth/cookieSecure" -> Json.False,
      "auth/allowedHosts" -> Json.arr(Json.fromString("127.0.0.1")), "auth/allowedOrigins" -> Json.arr(Json.fromString(s"http://127.0.0.1:$port")), "auth/insecureHttpOrigins" -> Json.arr())
    file(dir, onClickHouse(own.foldLeft(valid(dir).mapObject(_.remove("database"))) { case (json, (path, value)) => set(json, path, value) }, section))
  }
  /** The rows of a kind as the ClickHouse server holds them: key and body of every version, in key order. */
  private def held(db: TestDatabase, kind: String): Vector[(String, String)] =
    db.rows(s"SELECT key, body FROM control WHERE kind = '$kind' ORDER BY key, seq").map(row => row.text("key") -> row.text("body"))
  /** The units of work that committed to the database. */
  private def committed(db: TestDatabase): Long = db.rows("SELECT count() AS units FROM control WHERE kind = 'commit'").head.whole("units")
  /** Waits, bounded, for what a server does by itself: it is ready; its next reload of the accounts found the store. */
  private def eventually[A](what: String)(probe: => Option[A]): A = {
    val deadline = System.nanoTime() + ServingBound.toNanos
    var found = probe
    while (found.isEmpty && System.nanoTime() < deadline) { Thread.sleep(50); found = probe }
    found.getOrElse(fail(s"$what did not happen within $ServingBound"))
  }
  private def ready(server: Child): Unit = eventually("the server's ready line") {
    if (!server.alive) fail("the server ended before it was ready: " + server.errors.mkString(" | "))
    Option.when(server.output.linesIterator.contains("haystack: ready"))(())
  }

  private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  /** One request of the configured API token; the status and the body. */
  private def post(port: Int, path: String, body: Json): (Int, Json) = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).timeout(JavaDuration.ofSeconds(30))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + AliceToken).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofString())
    answer.statusCode -> io.circe.parser.parse(answer.body).fold(_ => fail(s"$path answered ${answer.statusCode} without JSON"), identity)
  }
  private def putBody(key: String, title: String): Json =
    Wire.encode(api.PutRequest.codecJson, api.PutRequest(key, api.DocumentPayload(TestSupport.doc(title)), 0, java.util.UUID.fromString(TestSupport.requestId())))
  private def get(port: Int, key: String): (Int, Json) = post(port, "/api/v1/get", Wire.encode(api.GetRequest.codecJson, api.GetRequest(key, None)))
  /** A write that was answered: its revision and whether it was a replay. */
  private def written(answer: (Int, Json)): (Int, Option[(Int, Boolean)]) =
    (answer._1, Option.when(answer._1 == 200)(Wire.decode(api.PutResult.codecJson, answer._2)).map(result => result.revision -> result.replayed))
  /** A request that failed: the status, and the code and the message of the failure. */
  private def refused(answer: (Int, Json)): (Int, String, String) = {
    val failure = Wire.decode(api.Failure.codecJson, answer._2)
    (answer._1, failure.code, failure.message)
  }
  private val Unavailable = (503, "unavailable", "unavailable")

  store.test("migrate lays out the ClickHouse database the configuration names, and a second migrate writes nothing; serve answers a write, a read and a search through HTTP from that database; with the ClickHouse server away requests are answered unavailable, and once it is back the same process serves again, its first write after one more unavailable; SIGTERM ends it with exit 0") { case (dir, db) =>
    val port = freePort()
    val path = configuration(dir, db, db.name, port).toString
    assertEquals(child(dir, Vector.empty, ExitBound, "migrate", path), (0, Nil, ""))
    assertEquals(held(db, HaystackKinds.Store), Vector(HaystackKinds.ActivityKey -> Project, HaystackKinds.LayoutKey -> HaystackKinds.LayoutVersion.toString))
    val migrated = committed(db)
    assertEquals(child(dir, Vector.empty, ExitBound, "migrate", path), (0, Nil, ""))
    assertEquals((committed(db), migrated), (1L, 1L))
    val server = start(dir, Vector.empty, "serve", path)
    try {
      ready(server)
      assertEquals(written(post(port, "/api/v1/put", putBody("p:first", "first"))), (200, Some((1, false))))
      val read = get(port, "p:first")
      assertEquals((read._1, Wire.decode(api.Item.codecJson, read._2).document.json), (200, TestSupport.op("p:first", 0, TestSupport.doc("first")).documentCanonical))
      val search = post(port, "/api/v1/search", Wire.encode(api.SearchRequest.codecJson, api.SearchRequest("type:fact", None, 20, None, api.SearchSort("title", "asc"))))
      assertEquals((search._1, Wire.decode(api.SearchResult.codecJson, search._2).items.map(_.key)), (200, List("p:first")))
      assertEquals(held(db, HaystackKinds.Item).map(_._1), Vector("p:first"))

      db.server.kill()
      assertEquals(refused(get(port, "p:first")), Unavailable)
      db.server.start()
      // A reload of the accounts that met the store away is published, and requests fail closed until the next one.
      eventually("a read after the ClickHouse server came back")(Option.when(get(port, "p:first")._1 == 200)(()))
      // The engine's writer was registered with the server that died: its first block is refused, and it registers again.
      val later = putBody("p:later", "later")
      assertEquals(refused(post(port, "/api/v1/put", later)), Unavailable)
      assertEquals(written(post(port, "/api/v1/put", later)), (200, Some((1, false))))
      assertEquals(held(db, HaystackKinds.Item).map(_._1), Vector("p:first", "p:later"))

      server.terminate()
      assertEquals((server.exited(ExitBound), server.errors(Serving)), (Some(0), Nil))
      // Besides the access log, one JSON object for each request, the server said that it has no Models view on this
      // store and that it was ready, and nothing else.
      assertEquals(server.output.linesIterator.filterNot(_.startsWith("{")).toList, List("haystack: " + Main.ModelsViewAbsent, "haystack: ready"))
    } finally server.close()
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
      val path = configuration(dir, db, db.name, port, "url" -> Json.fromString(proxy.uri.toString)).toString
      val server = startWithMain(dir, Vector.empty, Map.empty, "haystack.ScheduledClickHouseMain", "serve", path)
      val kind = "test.collection.schedule"
      val orphan = "scheduleorphan"
      def physical = {
        val row = db.rows(s"SELECT (SELECT count() FROM control WHERE kind = '$kind') AS versions, " +
          s"(SELECT count() FROM retrieval_chunks_v3 WHERE body = '$orphan') AS staged, toUnixTimestamp64Milli(now64(3)) AS stamp").head
        (row.whole("versions") -> row.whole("staged"), row.whole("stamp"))
      }
      def passes = proxy.calls.count(_.text.startsWith("CHECK GRANT ALTER DELETE ON"))
      def reports = server.output.linesIterator.filter(_.startsWith("haystack: collection head=")).toList
      try {
        ready(server)
        Engines.await(firstGrant)
        val waitingAt = server.output.linesIterator.collectFirst { case line if line.startsWith(Waiting) => line.stripPrefix(Waiting).toLong }.get
        assert(firstAt.get() - waitingAt >= Interval.toMillis, "the first collection pass started before the configured delay")
        val (deleted, agedFrom, stagedAt) = ClickHouseEngine.resource(bounds(EngineConfig.production(db.endpoint))).use { engine =>
          for {
            chunks <- engine.read(CollectionTables.in(_, "haystack").find(_.name == "retrieval_chunks_v3").get)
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
        assertEquals(written(post(port, "/api/v1/put", putBody("p:while-collecting", "while collecting"))), (200, Some((1, false))))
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
      val operator = configuration(java.nio.file.Files.createDirectory(dir.resolve("operator")), db, db.name, port).toString
      val path = configuration(dir, db, db.name, port, "url" -> Json.fromString(proxy.uri.toString)).toString
      val server = start(dir, Vector.empty, "serve", path)
      val (writing, release) = (new CountDownLatch(1), new CountDownLatch(1))
      val body = "a message held beside collection"
      proxy.arm(call => FaultProxy.commit(call) && call.text.contains(body), Fault.Pause(writing, release))
      try {
        ready(server)
        val payload = putBody("p:loser", body)
        val pending = CompletableFuture.supplyAsync(() => post(port, "/api/v1/put", payload))
        Engines.await(writing)
        val (exit, errors, report) = child(dir, Vector.empty, ExitBound, "collect-store", operator)
        assertEquals((exit, errors), (0, Nil))
        assert(report.startsWith("head=") && report.contains(" conflicts=0 ") && report.contains(" ended=[] unfinished=[] "), report)
        assertEquals(held(db, "engine.floor").size, 1)
        release.countDown()
        assertEquals(refused(pending.get(ExitBound.toMillis, TimeUnit.MILLISECONDS)), Unavailable)
        assert(!held(db, HaystackKinds.Item).exists(_._1 == "p:loser"))
        assert(!held(db, HaystackKinds.Document).exists(_._2.contains(body)))
        assertEquals(written(post(port, "/api/v1/put", payload)), (200, Some((1, false))))
      } finally { release.countDown(); server.close() }
    }
  }

  store.test("collect-store runs one pass on an existing ClickHouse store and prints its report") { case (dir, db) =>
    val path = configuration(dir, db, db.name, freePort()).toString
    assertEquals(child(dir, Vector.empty, ExitBound, "migrate", path), (0, Nil, ""))
    val (status, errors, output) = child(dir, Vector.empty, ExitBound, "collect-store", path)
    assertEquals((status, errors), (0, Nil))
    assert(output.linesIterator.exists(line => line.startsWith("head=") && line.contains(" stage-floor=")), output)
    assertEquals(held(db, "engine.floor").size, 1)
  }

  store.test("collect-store refuses another activity project without recording a floor or sending a mutation") { case (dir, db) =>
    val path = configuration(dir, db, db.name, freePort())
    assertEquals(child(dir, Vector.empty, ExitBound, "migrate", path.toString), (0, Nil, ""))
    Using.resource(new FaultProxy(db.server.uri)) { proxy =>
      val file = configuration(dir, db, db.name, freePort(), "url" -> Json.fromString(proxy.uri.toString))
      val json = io.circe.parser.parse(java.nio.file.Files.readString(file)).fold(throw _, identity)
      java.nio.file.Files.writeString(file, set(json, "auth/activityProjectId", Json.fromString("another-project")).noSpaces)
      val (status, errors, _) = child(dir, Vector.empty, ExitBound, "collect-store", file.toString)
      assertEquals((status, errors), (1, List("haystack failure stage=collect-store code=config error=Fault message=\"activity namespace mismatch\"")))
      assertEquals(held(db, "engine.floor"), Vector.empty)
      assert(!proxy.calls.exists(_.text.startsWith("ALTER TABLE")))
    }
  }

  store.test("collect-store does not collect a pre-collection layout; migrate upgrades it first") { case (dir, db) =>
    val path = configuration(dir, db, db.name, freePort()).toString
    assertEquals(child(dir, Vector.empty, ExitBound, "migrate", path), (0, Nil, ""))
    ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use(_.write { view =>
      view.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, "3", Columns.empty))
    }).unsafeRunSync()
    val (status, errors, _) = child(dir, Vector.empty, ExitBound, "collect-store", path)
    assertEquals((status, errors), (1, List("haystack failure stage=collect-store code=config error=Fault message=\"collect-store requires a current ClickHouse store; migrate it first\"")))
    assertEquals(held(db, "engine.floor"), Vector.empty)
    assertEquals(child(dir, Vector.empty, ExitBound, "migrate", path), (0, Nil, ""))
    assertEquals(held(db, HaystackKinds.Store).filter(_._1 == HaystackKinds.LayoutKey).last._2, "4")
  }

  store.test("a serving process whose engine meets its fault, a log that contradicts itself, ends by itself: one failure line of the stage serve with the code store-fault, and exit 1") { case (dir, db) =>
    val port = freePort()
    val server = start(dir, Vector.empty, "serve", configuration(dir, db, db.name, port).toString)
    try {
      ready(server)
      assertEquals(written(post(port, "/api/v1/put", putBody("p:before", "before"))), (200, Some((1, false))))
      // A header that names another prev than the head before it: what a slot written twice would leave.
      Engines.breakChain(db)
      // The next unit of the process that may write meets it: the reload of the accounts, within its interval.
      assertEquals(server.exited(ExitBound), Some(1))
      assertEquals(server.errors(Serving), List("haystack failure stage=serve code=store-fault error=ClickHouseFailure message=\"store-fault\""))
    } finally server.close()
  }

  // Real time: the start wait of the configuration, given short, and the owned server's own start.
  store.test("a start while the ClickHouse server is away waits clickhouse.startWaitMs and ends with the wait's line, one failure line of the stage database-wait and exit 1; a start that meets the server away and finds it during its wait says so and goes on") { case (dir, db) =>
    val brief = configuration(dir, db, db.name, freePort(), "startWaitMs" -> Json.fromInt(1000)).toString
    db.server.kill()
    Vector("serve", "migrate").foreach { command =>
      val started = System.nanoTime()
      assertEquals(child(dir, Vector.empty, ExitBound, command, brief), (1, List("haystack database-wait code=clickhouse-unreachable",
        "haystack failure stage=database-wait code=clickhouse-unreachable error=ClickHouseWaitFailure message=\"database-wait-timeout\""), ""), command)
      assert((System.nanoTime() - started).nanos >= 1.second, command)
    }
    // Without the key the bound is production's 120 seconds: the server comes back while this start waits.
    val waiting = start(dir, Vector.empty, "migrate", configuration(dir, db, db.name, freePort()).toString)
    try {
      eventually("the start's wait line")(Option.when(waiting.errors.nonEmpty)(()))
      db.server.start()
      assertEquals(waiting.exited(ExitBound), Some(0))
      assertEquals(waiting.errors.head, "haystack database-wait code=clickhouse-unreachable")
      assert(waiting.errors.size == 2 && waiting.errors(1).matches("haystack database-wait ready seconds=[0-9]+"), waiting.errors.toString)
      assertEquals(held(db, HaystackKinds.Store).map(_._1), Vector(HaystackKinds.ActivityKey, HaystackKinds.LayoutKey))
    } finally waiting.close()
  }

  store.test("a database the ClickHouse server does not have ends a start at once, in the stage database-wait, with the server's code and exit 1: a deployment provides the database") { case (dir, db) =>
    val path = configuration(dir, db, db.name + "_absent", freePort()).toString
    Vector("migrate", "serve").foreach { command =>
      assertEquals(child(dir, Vector.empty, ExitBound, command, path),
        (1, List("haystack failure stage=database-wait code=clickhouse-81 error=ClickHouseWaitFailure message=\"database-unavailable\""), ""), command)
    }
  }

  store.test("a store of a layout this binary does not know ends migrate and serve in the stage migrate as a configuration fault, with exit 1, and nothing is written to it") { case (dir, db) =>
    val path = configuration(dir, db, db.name, freePort()).toString
    // The layout the storage wrote before an item's row had its weight row beside it.
    ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use { engine =>
      engine.createTables(Nil) *> engine.write(_.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, "1", Columns.empty)))
    }.unsafeRunSync()
    Vector("migrate", "serve").foreach { command =>
      assertEquals(child(dir, Vector.empty, ExitBound, command, path),
        (1, List("haystack failure stage=migrate code=config error=Fault message=\"unknown database migration\""), ""), command)
    }
    assertEquals((held(db, HaystackKinds.Store), committed(db)), (Vector(HaystackKinds.LayoutKey -> "1"), 1L))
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
