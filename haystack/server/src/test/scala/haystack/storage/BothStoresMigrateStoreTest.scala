package haystack.storage

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import haystack.api
import haystack.auth.{AuthFixtures, MainFixtures}
import haystack.http.Wire
import haystack.storage.clickhouse.{ClickHouseStorage, HaystackKinds}
import haystack.storage.postgres.{PostgresStorage, Sql}
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.time.Duration as JavaDuration
import ponygirls.clickhouse.{ClickHouseEngine, Engines, OwnedServer, TestDatabase, UnitLimits}
import ponygirls.runtime.{JdbcConfig, JdbcDatabase}
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL and ClickHouse together: `haystack-server migrate-store` as `Main` runs it, in a child JVM as deployed,
  * from one configuration file that names both stores, each a database of the case's own on the cluster and on the
  * server the runner owns. A server on PostgreSQL takes a corpus through HTTP and is stopped; the command carries the
  * store; a server on each store then answers the same requests alike. And what the command refuses, with its lines
  * and exit codes: a configuration without both sections, a source this binary did not lay out, a source of another
  * project, a target that is not empty, one that holds another migration, one that is complete; and that a server
  * refuses a target in the middle of a migration, which the command then finishes. What the migration does to its
  * stores step by step, a run that dies after each unit and a source that is written meanwhile are held by the
  * contract (`BothStoresTransferTest`, the same cases on this pair of stores as on the others). */
final class BothStoresMigrateStoreTest extends munit.FunSuite {
  import AuthFixtures.*
  import MainFixtures.*
  override val munitTimeout = 300.seconds
  private val ExitBound = 60.seconds
  private val ServingBound = 90.seconds
  private val Serving = KnownJvmNotices ++ BoundListenerNotices
  private val Unfinished = "haystack failure stage=migrate code=config error=Fault message=\"" + StoreImport.UnfinishedText + "\""

  /** A directory, a PostgreSQL database and a ClickHouse database of the case's own. */
  private final class Stores(val dir: Path, val postgres: JdbcConfig, val database: JdbcDatabase, releasePostgres: IO[Unit], val clickhouse: TestDatabase) {
    def close(): Unit = try releasePostgres.unsafeRunSync() finally try clickhouse.close() finally
      Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_)))
  }
  private val stores = FunFixture[Stores](_ => {
    val ((config, database), release) = TestSupport.emptyDatabaseWithConfig.allocated.unsafeRunSync()
    new Stores(Files.createTempDirectory("haystack-both-stores-"), config, database, release, new TestDatabase(OwnedServer.required))
  }, _.close())
  private def freePort(): Int = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)

  /** A complete configuration with both sections, as the command needs it; `storage` selects the store of a server
    * (none: the key is absent, which is PostgreSQL). `change` edits it for a case. */
  private def configuration(at: Stores, name: String, storage: Option[String], port: Int, change: Json => Json = identity): String = {
    val database = Json.obj("jdbcUrl" -> Json.fromString(at.postgres.jdbcUrl), "user" -> Json.fromString(at.postgres.user), "passwordFile" -> Json.fromString(at.postgres.passwordFile.toString),
      "limits" -> Json.obj("maxConnections" -> Json.fromInt(8), "maxQueued" -> Json.fromInt(16), "queueTimeoutMs" -> Json.fromInt(5000), "connectTimeoutMs" -> Json.fromInt(5000),
        "statementTimeoutMs" -> Json.fromInt(15000), "lockTimeoutMs" -> Json.fromInt(5000), "idleTransactionTimeoutMs" -> Json.fromInt(15000), "socketTimeoutMs" -> Json.fromInt(20000)))
    val section = clickhouse(at.clickhouse.server.uri.toString, at.clickhouse.name, at.clickhouse.server.user, at.clickhouse.server.passwordFile.map(file => "passwordFile" -> Json.fromString(file.toString)).toVector*)
    val own = Vector("listenPort" -> Json.fromInt(port), "authReloadMs" -> Json.fromInt(200), "auth/cookieSecure" -> Json.False, "auth/allowedHosts" -> Json.arr(Json.fromString("127.0.0.1")),
      "auth/allowedOrigins" -> Json.arr(Json.fromString(s"http://127.0.0.1:$port")), "auth/insecureHttpOrigins" -> Json.arr(), "database" -> database, "clickhouse" -> section)
    val json = change(own.foldLeft(valid(at.dir)) { case (json, (path, value)) => set(json, path, value) }).mapObject(fields => storage.fold(fields)(value => fields.add("storage", Json.fromString(value))))
    val path = at.dir.resolve(name + ".json")
    Files.writeString(path, json.noSpaces)
    path.toString
  }
  private def command(at: Stores, arguments: String*): (Int, List[String], String) = child(at.dir, Vector.empty, ExitBound, arguments*)
  private def failure(stage: String, code: String, error: String, message: String): String = s"haystack failure stage=$stage code=$code error=$error message=\"$message\""

  private def eventually[A](what: String)(probe: => Option[A]): A = {
    val deadline = System.nanoTime() + ServingBound.toNanos
    var found = probe
    while (found.isEmpty && System.nanoTime() < deadline) { Thread.sleep(50); found = probe }
    found.getOrElse(fail(s"$what did not happen within $ServingBound"))
  }
  /** A serving child on the configuration, ready; stopped as a supervisor stops it when the body has ended. */
  private def serving[A](at: Stores, path: String)(body: => A): A = {
    val server = start(at.dir, Vector.empty, "serve", path)
    try {
      eventually("the server's ready line") {
        if (!server.alive) fail("the server ended before it was ready: " + server.errors.mkString(" | "))
        Option.when(server.output.linesIterator.contains("haystack: ready"))(())
      }
      val result = body
      server.terminate()
      assertEquals(server.exited(ExitBound), Some(0))
      assertEquals(server.errors(Serving), Nil)
      result
    } finally server.close()
  }

  private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  /** One request under a configured token: the status and the body. */
  private def post(port: Int, path: String, body: Json, token: String = AliceToken): (Int, Json) = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).timeout(JavaDuration.ofSeconds(60))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofString())
    answer.statusCode -> io.circe.parser.parse(answer.body).fold(_ => fail(s"$path answered ${answer.statusCode} without JSON"), identity)
  }
  private def put(key: String, revision: Int, document: String): Json =
    Wire.encode(api.PutRequest.codecJson, api.PutRequest(key, api.DocumentPayload(document), revision, java.util.UUID.fromString(TestSupport.requestId())))
  private def document(title: String, status: String = "actual", fields: String = "{}", tags: String = "[]", links: String = "[]"): String =
    s"""{"title":"$title","description":"d","fields":$fields,"type":"fact","status":"$status","importance":"low","human-attention":"cleared","links":$links,"tags":$tags}"""

  /** The row versions of the tables whose rows are carried, as PostgreSQL holds them: for each table its name, how
    * many rows, and the place and the inserting transaction of every one. An insert, an update or a delete changes it. */
  private def physical(at: Stores): Vector[(String, Long, String)] = at.database.transaction { c =>
    Vector("items", "item_revisions", "write_requests", "store_metadata", "schema_migrations").map(table =>
      Sql.rows(c, s"SELECT count(*),coalesce(string_agg(ctid::text||'/'||xmin::text,',' ORDER BY ctid),'') FROM $table")(r => (table, r.getLong(1), r.getString(2))).head)
  }.unsafeRunSync()

  /** The writes of the corpus, each with the token that makes it: items of several revisions by two principals, one
    * archived and restored, links and tags, a field the configuration approves for the index, and three writes that
    * are refused for good. */
  private val writes: Vector[(Json, String)] = Vector(
    put("p:a", 0, document("Alpha first", fields = """{"public":{"note":"approved searchable words"},"n":9007199254740993}""")) -> AliceToken,
    put("p:a", 1, document("Alpha second", tags = """["red","blue"]""", links = """[["rel","q:z"]]""")) -> BotToken,
    put("p:a", 2, document("Alpha third", tags = """["red"]""", fields = """{"public":"third witness"}""")) -> AliceToken,
    put("p:b", 0, document("Beta", tags = """["blue"]""")) -> BotToken,
    put("p:b", 1, document("Beta", status = "archived", tags = """["blue"]""")) -> AliceToken,
    put("p:b", 2, document("Beta restored", tags = """["blue","green"]""")) -> BotToken,
    put("q:z", 0, document("Zed", links = """[["rel","p:a"]]""", fields = """{"public":"exact phrase here"}""")) -> AliceToken,
    put("a1:y", 0, document("in a1")) -> BotToken, put("a:x", 0, document("in a")) -> AliceToken, put("p:gone", 0, document("Gone", status = "archived")) -> BotToken,
    put("p:a", 0, document("Alpha again")) -> AliceToken, put("p:none", 4, document("Nothing")) -> BotToken,
    put("p:invalid", 0, document("Invalid").replace("\"links\":[]", "\"links\":[],\"unknown\":1")) -> AliceToken)
  /** Requests that only read, over the API: `get` of current and of earlier revisions, `history`, `search`, `values`,
    * `complete`, and who the token is. */
  private val reads: Vector[(String, Json)] = {
    val keys = Vector("p:a", "p:b", "q:z", "a1:y", "a:x", "p:gone", "p:none", "p:invalid")
    keys.map(key => "/api/v1/get" -> Wire.encode(api.GetRequest.codecJson, api.GetRequest(key, None))) ++
      Vector(1, 2, 3, 4).map(revision => "/api/v1/get" -> Wire.encode(api.GetRequest.codecJson, api.GetRequest("p:a", Some(revision)))) ++
      keys.map(key => "/api/v1/history" -> Wire.encode(api.HistoryRequest.codecJson, api.HistoryRequest(key))) ++
      Vector("", "archived:all", "tag:red", "alpha OR beta", "\"exact phrase\"", "linked-to:\"p:a\"", "created-by:alice", "modified-by:bot", "project:p type:fact").flatMap(query =>
        Vector("key", "modified-at").map(field => "/api/v1/search" -> Wire.encode(api.SearchRequest.codecJson, api.SearchRequest(query, None, 20, None, api.SearchSort(field, "asc"))))) ++
      Vector("type", "status", "importance", "tags").map(field => "/api/v1/values" -> Wire.encode(api.ValuesRequest.codecJson, api.ValuesRequest(field))) ++
      Vector("tag:", "tag:r", "status:", "p:", "q:z").map(fragment => "/api/v1/complete" -> Wire.encode(api.QueryRequest.codecJson, api.QueryRequest(fragment, fragment.length)))
  }
  /** The sources a lexical query of the index finds, by key. */
  private def retrieved(port: Int, words: String): (Int, List[String]) = {
    val (status, body) = post(port, "/api/v1/retrieve", Wire.encode(api.RetrieveRequest.codecJson, api.RetrieveRequest(words, api.RetrievalMode.Lexical, None, true, 0, 20)))
    status -> (if (status == 200) Wire.decode(api.RetrieveResult.codecJson, body).sources.map(_.key).sorted else Nil)
  }

  stores.test("the command carries a store a server filled through HTTP: one line for each step, exit 0, nothing of PostgreSQL changed; a server on each store then answers every request alike, a retried write among them, and the index of the migrated store is rebuilt by its first start; a second run does nothing") { at =>
    val (first, second) = (freePort(), freePort())
    val onPostgres = configuration(at, "postgresql", None, first)
    val onClickHouse = configuration(at, "clickhouse", Some("clickhouse"), second)
    val answered = serving(at, onPostgres)(writes.map((body, token) => post(first, "/api/v1/put", body, token)))
    assertEquals(answered.map(_._1), Vector(200, 200, 200, 200, 200, 200, 200, 200, 200, 200, 409, 404, 400))
    val before = physical(at)
    assertEquals(before.map(_._2), Vector(6L, 10L, 13L, 1L, 7L))
    // The server is stopped; the file selects PostgreSQL still, and the command reads both sections whatever it selects.
    assertEquals(command(at, "migrate-store", onPostgres), (0, List(
      "haystack migrate-store source revisions=10 writes=13", "haystack migrate-store target begun",
      "haystack migrate-store copy kind=revisions piece=1 records=10", "haystack migrate-store copy kind=writes piece=2 records=13",
      "haystack migrate-store verify content revisions=10 writes=13", "haystack migrate-store verify answers items=6 revisions=10",
      "haystack migrate-store verify source unchanged", "haystack migrate-store complete pieces=2"), ""))
    // Nothing was written to PostgreSQL: every row version of what is carried is the one that was there.
    assertEquals(physical(at), before)
    assertEquals(command(at, "migrate-store", onClickHouse), (1, List(failure("target", "target-complete", "StoreMigrationRefused", "the target holds a completed migration: nothing was done")), ""))
    serving(at, onPostgres) { serving(at, onClickHouse) {
      reads.foreach { (path, body) => assertEquals(post(second, path, body), post(first, path, body), path + " " + body.noSpaces) }
      // Each write of the corpus again, under its request id: what it was answered, as a replay where it had committed.
      writes.zip(answered).foreach { case ((body, token), original) =>
        val (source, target) = (post(first, "/api/v1/put", body, token), post(second, "/api/v1/put", body, token))
        assertEquals(target, source, body.noSpaces)
        assertEquals(target._1, original._1)
        if (original._1 == 200) assertEquals(Wire.decode(api.PutResult.codecJson, target._2), Wire.decode(api.PutResult.codecJson, original._2).copy(replayed = true))
        else assertEquals(target._2, original._2)
      }
      Vector(AliceToken, BotToken).foreach { token =>
        val who = Vector(first, second).map(port => client.send(HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/whoami")).header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString()))
        assertEquals(who.map(_.statusCode), Vector(200, 200))
        assertEquals(who(1).body, who(0).body)
      }
      // The index was not carried: the start of the server on ClickHouse projected every current item.
      Vector("alpha", "witness", "restored", "zed").foreach { words =>
        val found = retrieved(second, words)
        assertEquals(found, retrieved(first, words), words)
        assert(found._2.nonEmpty, words)
      }
      // The migrated store goes on: the next revision of a carried item.
      assertEquals(post(second, "/api/v1/put", put("p:a", 3, document("Alpha on ClickHouse")))._1, 200)
    } }
  }

  stores.test("the command refuses, each with one line and exit 1, and writes nothing: a file without one of the two sections; a source no server laid out, one of a later layout and one of another project; a target a server laid out") { at =>
    val port = freePort()
    val both = configuration(at, "both", None, port)
    val config = failure("config", "config", "Fault", "invalid service configuration")
    assertEquals(command(at, "migrate-store", configuration(at, "no-clickhouse", None, port, _.mapObject(_.remove("clickhouse")))), (1, List(config), ""))
    assertEquals(command(at, "migrate-store", configuration(at, "no-database", Some("clickhouse"), port, _.mapObject(_.remove("database")))), (1, List(config), ""))
    // The file is a server's configuration: its rules are check-config's, and the command is one of the binary's.
    assertEquals(command(at, "check-config", both), (0, Nil, ""))
    val notCurrent = failure("source", "source-not-current", "TransferRefused", "the source is not laid out as this binary reads it: run migrate on it with this binary first")
    assertEquals(command(at, "migrate-store", both), (1, List(notCurrent), ""))
    assertEquals(at.database.transaction(c => Sql.rows(c, "SELECT to_regclass('schema_migrations') IS NULL")(_.getBoolean(1)).head).unsafeRunSync(), true)
    assertEquals(command(at, "migrate", both), (0, Nil, ""))
    at.database.transaction(c => Sql.update(c, "INSERT INTO schema_migrations(version) VALUES('9999-of-a-later-binary')")).unsafeRunSync()
    assertEquals(command(at, "migrate-store", both), (1, List(notCurrent), ""))
    at.database.transaction(c => Sql.update(c, "DELETE FROM schema_migrations WHERE version='9999-of-a-later-binary'")).unsafeRunSync()
    val other = configuration(at, "other-project", None, port, set(_, "auth/activityProjectId", Json.fromString("another-project")))
    assertEquals(command(at, "migrate-store", other), (1, List(failure("source", "config", "StoreMigrationRefused", "activity namespace mismatch")), ""))
    // None of the refusals reached the target: it has not even the engine's tables.
    assertEquals(at.clickhouse.rows("SELECT count() AS tables FROM system.tables WHERE database = currentDatabase()").head.whole("tables"), 0L)
    assertEquals(command(at, "migrate", configuration(at, "clickhouse", Some("clickhouse"), port)), (0, Nil, ""))
    val occupied = failure("target", "target-not-empty", "StoreMigrationRefused", "the target holds rows that no migration of this source wrote: empty the target store and run again")
    assertEquals(command(at, "migrate-store", both), (1, List(occupied), ""))
  }

  stores.test("a target in the middle of a migration: no server starts on it, migrate and serve end as a configuration fault that says what to do; the command goes on from it and completes; a target that holds another source's migration is refused") { at =>
    val port = freePort()
    val onPostgres = configuration(at, "postgresql", None, port)
    val onClickHouse = configuration(at, "clickhouse", Some("clickhouse"), port)
    assertEquals(command(at, "migrate", onPostgres), (0, Nil, ""))
    val source = PostgresStorage(at.database, TransferSupport.policy, None, TransferSupport.indexing)
    val written = (source.initializeProjection *> TransferSupport.corpus(source.items)).unsafeRunSync()
    ClickHouseEngine.resource(Engines.config(at.clickhouse, UnitLimits.production)).use { engine =>
      val target = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
      // A run of the command's own migration that dies after its first piece: the revisions are there, the recorded writes are not.
      new StoreMigration(source, target, "agent-activity", PieceBounds.production, _ => IO.unit,
        step => IO.raiseWhen(step == StoreMigration.Step.Piece(1L))(new IllegalStateException("the run of the case dies here")), IO.pure(false)).run.attempt.map(died => assert(died.isLeft))
    }.unsafeRunSync()
    assertEquals(at.clickhouse.rows(s"SELECT argMax(body, seq) AS body FROM control WHERE kind = '${HaystackKinds.Store}' AND key = '${HaystackKinds.LayoutKey}'").head.text("body"), HaystackKinds.ImportingLayout)
    assertEquals(command(at, "migrate", onClickHouse), (1, List(Unfinished), ""))
    assertEquals(command(at, "serve", onClickHouse), (1, List(Unfinished), ""))
    val revisions = written.count(_.answer.isRight)
    assertEquals(command(at, "migrate-store", onPostgres), (0, List(
      s"haystack migrate-store source revisions=$revisions writes=${written.size}", "haystack migrate-store target resumed after piece=1",
      s"haystack migrate-store copy kind=writes piece=2 records=${written.size}", s"haystack migrate-store verify content revisions=$revisions writes=${written.size}",
      s"haystack migrate-store verify answers items=${written.filter(_.answer.isRight).map(_.operation.key).distinct.size} revisions=$revisions",
      "haystack migrate-store verify source unchanged", "haystack migrate-store complete pieces=2"), ""))
    assertEquals(command(at, "migrate", onClickHouse), (0, Nil, ""))
    // A database of its own with a migration of something else in progress.
    val elsewhere = new TestDatabase(OwnedServer.required)
    try {
      ClickHouseEngine.resource(Engines.config(elsewhere, UnitLimits.production)).use { engine =>
        val target = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
        target.beginImport("agent-activity", ImportSource("another store", "other content"), "") *> target.importState.map(state => assert(state.isInstanceOf[ImportState.Unfinished], state))
      }.unsafeRunSync()
      val foreign = configuration(at, "foreign", None, port, set(_, "clickhouse/database", Json.fromString(elsewhere.name)))
      assertEquals(command(at, "migrate-store", foreign), (1, List(s"haystack migrate-store source revisions=$revisions writes=${written.size}", failure("target", "target-other-source", "StoreMigrationRefused",
        "the target holds an unfinished migration of another source, or the source changed since it began: empty the target store and run again")), ""))
    } finally elsewhere.close()
  }
}
