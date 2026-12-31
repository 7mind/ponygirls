package haystack.storage

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import haystack.api
import haystack.auth.{AuthFixtures, MainFixtures}
import haystack.http.{ApiClient, Wire}
import ponygirls.wire.Ueba
import ponygirls.auth.http4s.{AccountFrames, AccountWire}
import haystack.storage.clickhouse.{ClickHouseStorage, HaystackKinds}
import haystack.storage.postgres.{Migrations, PostgresItemRepository, PostgresStorage, Sql}
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.time.Duration as JavaDuration
import ponygirls.clickhouse.{ClickHouseEngine, Engines, Fault, FaultProxy, OwnedServer, TestDatabase, UnitLimits}
import ponygirls.retrieval.postgres.{HaystackLegacyCutoverCorpus as Historical, RetrievalTables}
import ponygirls.runtime.{JdbcConfig, JdbcDatabase, StartFailure}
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
    // The first declared user signs in with a password, as a human of a deployment does.
    val hash = at.dir.resolve("alice.password")
    if (!Files.exists(hash)) Files.writeString(hash, PasswordHash)
    val withLogin = (json: Json) => json.hcursor.downField("auth").downField("users").downArray.withFocus(_.mapObject(_.add("login", Json.fromString("alice")).add("passwordHashFile", Json.fromString(hash.toString)))).top.get
    val json = change(withLogin(own.foldLeft(valid(at.dir)) { case (json, (path, value)) => set(json, path, value) })).mapObject(fields => storage.fold(fields)(value => fields.add("storage", Json.fromString(value))))
    val path = at.dir.resolve(name + ".json")
    Files.writeString(path, json.noSpaces)
    path.toString
  }
  /** Derived once: a declared sign-in is verified with PBKDF2 at its full cost. */
  private lazy val PasswordHash = ponygirls.auth.Password.hash(AlicePassword.toCharArray)
  private def command(at: Stores, arguments: String*): (Int, List[String], String) = child(at.dir, Vector.empty, ExitBound, arguments*)
  /** The lines of a run that copied everything after the piece `resumed` (0: a run from the beginning): the counts by
    * kind, a line for each piece (one of revisions, one of recorded writes, one for each kind of account rows) and for
    * each step of the verification. */
  private def lines(revisions: Int, writes: Int, items: Int, accounts: Vector[Int], resumed: Option[Int] = None): List[String] = {
    val counts = s"revisions=$revisions writes=$writes " + ponygirls.auth.AccountRecord.Kinds.zip(accounts).map((kind, count) => s"$kind=$count").mkString(" ")
    val pieces = (Vector(s"kind=revisions piece=1 records=$revisions", s"kind=writes piece=2 records=$writes") ++ accounts.zipWithIndex.map((count, index) => s"kind=accounts piece=${index + 3} records=$count")).drop(resumed.getOrElse(0))
    (Vector("source " + counts, resumed.fold("target begun")(piece => s"target resumed after piece=$piece")) ++ pieces.map("copy " + _) ++
      Vector("verify content " + counts, s"verify answers items=$items revisions=$revisions", "verify source unchanged", "retire source", s"complete pieces=${accounts.size + 2}")).map("haystack migrate-store " + _).toList
  }
  /** The name the command gives a ClickHouse database on the owned server, reached at `uri`: what it retires the
    * PostgreSQL store for. */
  private def name(database: TestDatabase, uri: Option[URI] = None): String = { val at = uri.getOrElse(database.server.uri); s"${at.getScheme}://${at.getHost}:${at.getPort}/${database.name}" }
  /** The rows of PostgreSQL's ledger that are no migration, each with its time as a start tells it: the row that
    * retires the store, if it is retired. */
  private def retirements(at: Stores): Vector[(String, String)] = at.database.transaction(c =>
    Sql.rows(c, "SELECT version,applied_at FROM schema_migrations WHERE version !~ '^[0-9]{4}-' ORDER BY version")(r => r.getString(1) -> r.getTimestamp(2).toInstant.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString)).unsafeRunSync()
  /** The one line of a start on the PostgreSQL store that a run retired for `target`: the stage, the code and the
    * exit of a refused schema, and which store it was migrated to and when. */
  private def retired(at: Stores, target: String): String = retirements(at) match {
    case Vector((row, time)) =>
      assert(row.matches(s"migrated-to=${java.util.regex.Pattern.quote(target)} content=[0-9a-f]{64}"), row)
      failure("migrate", "config", "Fault", s"the store was migrated to $target at $time and retired: start the server on that store, or go back with revert-store")
    case other => fail(s"the ledger holds ${other.size} rows that are no migration")
  }
  private val Reverted = List("source retired", "target retired", StoreReturn.Restored).map("haystack revert-store " + _)
  /** The layout's row of a ClickHouse database, as its last block has it. */
  private def layout(database: TestDatabase): String =
    database.rows(s"SELECT argMax(body, seq) AS body FROM control WHERE kind = '${HaystackKinds.Store}' AND key = '${HaystackKinds.LayoutKey}'").head.text("body")
  /** The line of a start on a ClickHouse store that was left for the PostgreSQL store of the case. */
  private def left(at: Stores): String = {
    val origin = PostgresStorage(at.database, TransferSupport.policy, None, TransferSupport.indexing).exporting(PieceBounds.production)(view => IO.pure(view.origin)).unsafeRunSync()
    failure("migrate", "config", "Fault", StoreImport.retiredText(origin))
  }
  /** One request of the account plane from a browser at the server's own origin: the status, the body and the cookie
    * the answer set, if it set one. */
  private def account(port: Int, method: String, path: String, body: Option[String], cookie: Option[String] = None, actor: Option[String] = None): (Int, String, Option[String]) = {
    val headers = Vector("Origin" -> s"http://127.0.0.1:$port", "Accept" -> Ueba.MediaType) ++ body.map(_ => "Content-Type" -> Ueba.MediaType) ++
      cookie.map("Cookie" -> _) ++ actor.map(id => "X-Account-Actor" -> ponygirls.auth.AccountJson.actor(id))
    val request = headers.foldLeft(HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).timeout(JavaDuration.ofSeconds(60)))((builder, header) => builder.header(header._1, header._2))
      .method(method, body.fold(HttpRequest.BodyPublishers.noBody())(text => HttpRequest.BodyPublishers.ofByteArray(AccountFrames.bytes(method, path, text)))).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
    assertEquals(answer.headers.firstValue("Content-Type").orElse(""), Ueba.MediaType)
    val result = AccountWire.decodeResponse(method, path, answer.statusCode, answer.body).fold(throw _, identity)
    (answer.statusCode, result.noSpaces, Option(answer.headers.firstValue("Set-Cookie").orElse(null)).map(_.takeWhile(_ != ';')))
  }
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
  private def post(port: Int, path: String, body: Json, token: String = AliceToken): (Int, Json) =
    ApiClient.post(client, URI.create(s"http://127.0.0.1:$port$path"), JavaDuration.ofSeconds(60), token, body)
  private def put(key: String, revision: Int, document: String): Json =
    Wire.encode(api.PutRequest.codecJson, api.PutRequest(key, api.DocumentPayload(document), revision, java.util.UUID.fromString(TestSupport.requestId())))
  private def document(title: String, status: String = "actual", fields: String = "{}", tags: String = "[]", links: String = "[]"): String =
    s"""{"title":"$title","description":"d","fields":$fields,"type":"fact","status":"$status","importance":"low","human-attention":"cleared","links":$links,"tags":$tags}"""

  /** The row versions of the tables whose rows are carried, as PostgreSQL holds them: for each table its name, how
    * many rows, and the place and the inserting transaction of every one. An insert, an update or a delete changes it. */
  private def physical(at: Stores): Vector[(String, Long, String)] = at.database.transaction { c =>
    Vector("items", "item_revisions", "write_requests", "store_metadata", "schema_migrations", "ponygirls_account_users", "ponygirls_account_sessions", "ponygirls_account_tokens",
        "ponygirls_imperative_users", "ponygirls_imperative_enrollments", "ponygirls_indexing_preferences", "ponygirls_account_identities").map(table =>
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

  /** What a server answers of the corpus, to requests that change nothing: every read, each write of the corpus again
    * under its request id, the account of the session's cookie, who each token is, and what a lexical query finds. */
  private final case class Answers(reads: Vector[(Int, Json)], replays: Vector[(Int, Json)], signedIn: (Int, String), who: Vector[(Int, String)], found: Vector[(Int, List[String])])
  private val Words = Vector("alpha", "witness", "restored", "zed")
  private def answers(port: Int, cookie: String, issued: String): Answers = Answers(
    reads.map((path, body) => post(port, path, body)), writes.map((body, token) => post(port, "/api/v1/put", body, token)),
    { val shown = account(port, "GET", "/api/account/v1", None, Some(cookie)); shown._1 -> shown._2 },
    Vector(AliceToken, BotToken, issued).map { token =>
      val (status, who) = ApiClient.send(client, HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/whoami"))
        .header("Authorization", "Bearer " + token).header("Accept", Ueba.MediaType).GET().build())
      status -> who.noSpaces
    }, Words.map(retrieved(port, _)))
  /** A server on PostgreSQL takes the corpus through HTTP, a sign-in and an issued token, answers [[answers]] and is
    * stopped: what the writes were answered, the session's cookie, the issued token's secret, and those answers. */
  private def filled(at: Stores, onPostgres: String, port: Int): (Vector[(Int, Json)], String, String, Answers) = serving(at, onPostgres) {
    val answered = writes.map((body, token) => post(port, "/api/v1/put", body, token))
    // A human signs in and issues a token for an agent: a browser session and an issued token of the store.
    val login = account(port, "POST", "/api/account/v1/login", Some(s"""{"login":"alice","password":"$AlicePassword"}"""))
    assertEquals(login._1, 200, login._2)
    val cookie = login._3.getOrElse(fail("the sign-in set no cookie"))
    val token = account(port, "POST", "/api/account/v1/tokens", Some("""{"name":"agent","scopes":["api"]}"""), Some(cookie), Some("alice"))
    assertEquals(token._1, 200, token._2)
    val issued = io.circe.parser.parse(token._2).toOption.flatMap(_.hcursor.get[String]("secret").toOption).getOrElse(fail("no secret of the issued token"))
    (answered, cookie, issued, answers(port, cookie, issued))
  }
  /** The row versions after a run that retired the store: every one that was there, and one row more in the ledger. */
  private def onlyRetired(before: Vector[(String, Long, String)], after: Vector[(String, Long, String)]): Unit = before.zip(after).foreach {
    case (("schema_migrations", rows, versions), (_, now, held)) => assertEquals(now, rows + 1); assert(held.startsWith(versions + ","), held)
    case (was, is) => assertEquals(is, was)
  }

  stores.test("the command carries a store a server filled through HTTP: one line for each step, exit 0, and of PostgreSQL nothing changed but its ledger, which holds one row more: the store is retired, and serve and migrate on it end as a refused schema ends, with a line that names the ClickHouse store and the time, while check-config judges the file alone; the server on ClickHouse answers every request as the server on PostgreSQL answered it before the run, a retried write among them, and the index of the migrated store is rebuilt by its first start; a second run does nothing") { at =>
    val (first, second) = (freePort(), freePort())
    val onPostgres = configuration(at, "postgresql", None, first)
    val onClickHouse = configuration(at, "clickhouse", Some("clickhouse"), second)
    val (answered, cookie, issued, source) = filled(at, onPostgres, first)
    assertEquals(answered.map(_._1), Vector(200, 200, 200, 200, 200, 200, 200, 200, 200, 200, 409, 404, 400))
    val before = physical(at)
    assertEquals(before.filterNot(_._1 == "schema_migrations").map(_._2), Vector(6L, 10L, 13L, 1L, 2L, 1L, 1L, 0L, 0L, 0L, 0L))
    at.database.transaction(Historical.scopedStore).unsafeRunSync()
    val notCurrent = failure("source", "source-not-current", "TransferRefused", "the source is not laid out as this binary reads it: run migrate on it with this binary first")
    assertEquals(command(at, "migrate-store", onPostgres), (1, List(notCurrent), ""))
    assertEquals(command(at, "migrate", onPostgres), (0, Nil, ""))
    // The server is stopped; the file selects PostgreSQL still, and the command reads both sections whatever it selects.
    // The account rows: the fingerprints of the two declared users, the session, the issued token.
    assertEquals(command(at, "migrate-store", onPostgres), (0, lines(10, 13, 6, Vector(2, 1, 1, 0, 0, 0, 0)), ""))
    // One thing was written to PostgreSQL, the row of its ledger that retires it: every row version of what is carried is the one that was there.
    val after = physical(at)
    onlyRetired(before, after)
    assertEquals(command(at, "migrate-store", onClickHouse), (1, List(failure("target", "target-complete", "StoreMigrationRefused", "the target holds a completed migration: nothing was done")), ""))
    // No server starts on PostgreSQL any more, whatever its file selects it by: the line says where the store went and when.
    val refused = retired(at, name(at.clickhouse))
    def retrievalState = at.database.transaction { c =>
      val layout = Sql.rows(c, """SELECT names.name, jsonb_build_object(
        'relation', to_jsonb(r) - ARRAY['relpages','reltuples','relallvisible','relallfrozen','relfrozenxid','relminmxid'],
        'schema', n.nspname, 'view', CASE WHEN r.relkind='v' THEN pg_get_viewdef(r.oid) END,
        'columns', ARRAY(SELECT to_jsonb(a) || jsonb_build_object('default', pg_get_expr(d.adbin,d.adrelid))
          FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
          WHERE a.attrelid=r.oid AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum),
        'constraints', ARRAY(SELECT conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid=r.oid ORDER BY conname),
        'indexes', ARRAY(SELECT pg_get_indexdef(indexrelid) FROM pg_index WHERE indrelid=r.oid ORDER BY indexrelid),
        'triggers', ARRAY(SELECT tgenabled::text || ':' || pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid=r.oid ORDER BY tgname),
        'inheritance', ARRAY(SELECT inhparent::regclass::text FROM pg_inherits WHERE inhrelid=r.oid ORDER BY inhseqno)
      )::text FROM unnest(string_to_array(?, ',')) AS names(name)
      JOIN pg_class r ON r.oid=to_regclass(names.name) JOIN pg_namespace n ON n.oid=r.relnamespace ORDER BY names.name""",
        Seq(RetrievalTables.names.toVector.sorted.mkString(",")))(r => r.getString(1) -> r.getString(2))
      assertEquals(layout.map(_._1).toSet, RetrievalTables.names)
      val rows = RetrievalTables.tables.toVector.sorted.map { table =>
        table -> Sql.rows(c, s"""SELECT count(*),
          md5(coalesce(string_agg(t.xmin::text || ':' || to_jsonb(t)::text, ',' ORDER BY to_jsonb(t)::text, t.xmin::text), ''))
          FROM $table t""")(r => r.getLong(1) -> r.getString(2)).head
      }
      layout -> rows
    }.unsafeRunSync()
    val retrievalBefore = retrievalState
    assertEquals(command(at, "migrate", onPostgres), (1, List(refused), ""))
    assertEquals(retrievalState, retrievalBefore)
    assertEquals(command(at, "serve", onPostgres), (1, List(refused), ""))
    assertEquals(retrievalState, retrievalBefore)
    // check-config reaches no store: it judges the file, which is a valid one.
    assertEquals(command(at, "check-config", onPostgres), (0, Nil, ""))
    assertEquals(physical(at), after)
    serving(at, onClickHouse) {
      val target = answers(second, cookie, issued)
      reads.zip(source.reads).zip(target.reads).foreach { case (((path, body), was), is) => assertEquals(is, was, path + " " + body.noSpaces) }
      // Each write of the corpus again, under its request id: what it was answered, as a replay where it had committed.
      writes.zip(answered).zip(source.replays.zip(target.replays)).foreach { case (((body, _), original), (was, is)) =>
        assertEquals(is, was, body.noSpaces)
        assertEquals(is._1, original._1)
        if (original._1 == 200) assertEquals(Wire.decode(api.PutResult.codecJson, is._2), Wire.decode(api.PutResult.codecJson, original._2).copy(replayed = true))
        else assertEquals(is._2, original._2)
      }
      // The human is still signed in: the cookie of the session made on PostgreSQL shows the account, with its token.
      assertEquals(target.signedIn, source.signedIn)
      assertEquals(target.signedIn._1, 200)
      assert(target.signedIn._2.contains("\"name\":\"agent\""), "the issued token is listed")
      // A token issued on the migrated store works there, and the session signs out of it.
      assertEquals(account(second, "POST", "/api/account/v1/tokens", Some("""{"name":"another","scopes":["api"]}"""), Some(cookie), Some("alice"))._1, 200)
      assertEquals(target.who, source.who)
      assertEquals(target.who.map(_._1), Vector(200, 200, 200))
      // The index was not carried: the start of the server on ClickHouse projected every current item.
      assertEquals(target.found, source.found)
      target.found.zip(Words).foreach((found, words) => assert(found._2.nonEmpty, words))
      // The migrated store goes on: the next revision of a carried item.
      assertEquals(post(second, "/api/v1/put", put("p:a", 3, document("Alpha on ClickHouse")))._1, 200)
    }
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
    // Nor does going back take a ledger that holds a row this binary does not know: only an earlier build's is taken.
    assertEquals(command(at, "revert-store", both), (1, List(notCurrent), ""))
    at.database.transaction(c => Sql.update(c, "DELETE FROM schema_migrations WHERE version='9999-of-a-later-binary'")).unsafeRunSync()
    val other = configuration(at, "other-project", None, port, set(_, "auth/activityProjectId", Json.fromString("another-project")))
    assertEquals(command(at, "migrate-store", other), (1, List(failure("source", "config", "StoreMigrationRefused", "activity namespace mismatch")), ""))
    // None of the refusals reached the target: it has not even the engine's tables.
    assertEquals(at.clickhouse.rows("SELECT count() AS tables FROM system.tables WHERE database = currentDatabase()").head.whole("tables"), 0L)
    assertEquals(command(at, "migrate", configuration(at, "clickhouse", Some("clickhouse"), port)), (0, Nil, ""))
    val occupied = failure("target", "target-not-empty", "StoreMigrationRefused", "the target holds rows that no migration of this source wrote: empty the target store and run again")
    assertEquals(command(at, "migrate-store", both), (1, List(occupied), ""))
  }

  stores.test("a target in the middle of a migration: no server starts on it, migrate and serve end as a configuration fault that says what to do; the command goes on from it and completes; a target that holds another source's migration is refused, and once a run has completed, a run toward another target is refused as one on a source retired for another store") { at =>
    val port = freePort()
    val onPostgres = configuration(at, "postgresql", None, port)
    val onClickHouse = configuration(at, "clickhouse", Some("clickhouse"), port)
    assertEquals(command(at, "migrate", onPostgres), (0, Nil, ""))
    val source = PostgresStorage(at.database, TransferSupport.policy, None, TransferSupport.indexing)
    val written = (source.initializeProjection *> TransferSupport.corpus(source.items)).unsafeRunSync()
    ClickHouseEngine.resource(Engines.config(at.clickhouse, UnitLimits.production)).use { engine =>
      val target = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
      // A run of the command's own migration that dies after its first piece: the revisions are there, the recorded writes are not.
      new StoreMigration(source, target, name(at.clickhouse), "agent-activity", PieceBounds.production, _ => IO.unit,
        step => IO.raiseWhen(step == StoreMigration.Step.Piece(1L))(new IllegalStateException("the run of the case dies here")), IO.pure(false)).run.attempt.map(died => assert(died.isLeft))
    }.unsafeRunSync()
    assertEquals(at.clickhouse.rows(s"SELECT argMax(body, seq) AS body FROM control WHERE kind = '${HaystackKinds.Store}' AND key = '${HaystackKinds.LayoutKey}'").head.text("body"), HaystackKinds.ImportingLayout)
    assertEquals(command(at, "migrate", onClickHouse), (1, List(Unfinished), ""))
    assertEquals(command(at, "serve", onClickHouse), (1, List(Unfinished), ""))
    val revisions = written.count(_.answer.isRight)
    val none = Vector(0, 0, 0, 0, 0, 0, 0)
    // A database of its own with a migration of something else in progress.
    val elsewhere = new TestDatabase(OwnedServer.required)
    try {
      ClickHouseEngine.resource(Engines.config(elsewhere, UnitLimits.production)).use { engine =>
        val target = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
        target.beginImport("agent-activity", ImportSource("another store", "other content"), "") *> target.importState.map(state => assert(state.isInstanceOf[ImportState.Unfinished], state))
      }.unsafeRunSync()
      val foreign = configuration(at, "foreign", None, port, set(_, "clickhouse/database", Json.fromString(elsewhere.name)))
      assertEquals(command(at, "migrate-store", foreign), (1, List(lines(revisions, written.size, 0, none).head, failure("target", "target-other-source", "StoreMigrationRefused",
        "the target holds an unfinished migration of another source, or the source changed since it began: empty the target store and run again")), ""))
      // No refused or unfinished run retired the source.
      assertEquals(retirements(at), Vector.empty)
      assertEquals(command(at, "migrate-store", onPostgres), (0, lines(revisions, written.size, written.filter(_.answer.isRight).map(_.operation.key).distinct.size, none, resumed = Some(1)), ""))
      assertEquals(command(at, "migrate", onClickHouse), (0, Nil, ""))
      // The completed run retired the source for its target: a run toward any other store is refused before that
      // store is asked anything, with a line that says for which store the source was retired.
      assertEquals(command(at, "migrate-store", foreign), (1, List(failure("source", "source-retired", "StoreMigrationRefused", s"the source was retired by a migration to ${name(at.clickhouse)}, " +
        "which is not the configured target with what the source holds: nothing was done; give the command that store, or go back with revert-store first")), ""))
      assertEquals(command(at, "migrate", onPostgres), (1, List(retired(at, name(at.clickhouse))), ""))
    } finally elsewhere.close()
  }

  stores.test("through Main, a run that is disturbed ends with its line and exit 1 and completes nothing: a signal, after which the next run goes on from the target; a target that does not hold what was copied; a source that is written while the target takes a unit") { at =>
    val port = freePort()
    assertEquals(command(at, "migrate", configuration(at, "postgresql", None, port)), (0, Nil, ""))
    val source = PostgresStorage(at.database, TransferSupport.policy, None, TransferSupport.indexing)
    val written = (source.initializeProjection *> TransferSupport.corpus(source.items)).unsafeRunSync()
    val (revisions, items, none) = (written.count(_.answer.isRight), written.filter(_.answer.isRight).map(_.operation.key).distinct.size, Vector(0, 0, 0, 0, 0, 0, 0))
    val whole = lines(revisions, written.size, items, none)
    /** A run of the command whose ClickHouse is reached through a proxy that makes the request `paused` matches wait:
      * `meanwhile` runs while it waits, with the child, and then the request travels. The child's exit code and lines. */
    def disturbed(database: TestDatabase, name: String, paused: ponygirls.clickhouse.WireCall => Boolean)(meanwhile: Child => Unit): (Option[Int], List[String]) =
      Using.resource(new FaultProxy(database.server.uri)) { proxy =>
        val (parked, gate) = (new java.util.concurrent.CountDownLatch(1), new java.util.concurrent.CountDownLatch(1))
        proxy.arm(paused, Fault.Pause(parked, gate))
        val path = configuration(at, name, None, port, json => set(set(json, "clickhouse/url", Json.fromString(proxy.uri.toString)), "clickhouse/database", Json.fromString(database.name)))
        val child = start(at.dir, Vector.empty, "migrate-store", path)
        try {
          Engines.await(parked)
          meanwhile(child)
          gate.countDown()
          child.exited(ExitBound) -> child.errors
        } finally { gate.countDown(); child.close() }
      }
    val targets = Vector.fill(3)(new TestDatabase(OwnedServer.required))
    try {
      // A target that is changed when everything is copied, before the run reads it back: the first read of a unit
      // after the last piece's block waits while another writer puts another text under an earlier revision.
      val blocks = new java.util.concurrent.atomic.AtomicInteger
      val afterTheCopy = (call: ponygirls.clickhouse.WireCall) => { if (FaultProxy.commit(call)) blocks.incrementAndGet(); blocks.get == 2 + none.size + 1 && call.text.startsWith("SELECT ifNull((SELECT seq FROM control") }
      val unequal = disturbed(targets(1), "unequal", afterTheCopy) { _ =>
        ClickHouseEngine.resource(Engines.config(targets(1), UnitLimits.production)).use(_.write(_.put(
          ponygirls.clickhouse.Row(HaystackKinds.Document, "p:b/0000000001", TestSupport.op(document = TestSupport.doc("another text")).documentCanonical, ponygirls.clickhouse.Columns.empty)))).unsafeRunSync()
      }
      assertEquals(unequal, (Some(1), whole.take(2 + 2 + none.size) ++ List("haystack migrate-store verify content differs in revisions",
        failure("verify", "verification-failed", "StoreMigrationRefused", "the target does not hold what the source holds: the migration is not completed; empty the target store and run again"))))
      val left = configuration(at, "left", Some("clickhouse"), port, set(_, "clickhouse/database", Json.fromString(targets(1).name)))
      assertEquals(command(at, "migrate", left), (1, List(Unfinished), ""))
      // A run whose verification failed wrote nothing to its source: it is not retired.
      assertEquals(retirements(at), Vector.empty)

      // A server that was not stopped: a commit on PostgreSQL while the target takes the import's first unit. The
      // run copies its snapshot, finds the target equal to it, and ends on the source it reads again.
      val changed = disturbed(targets(2), "changed", FaultProxy.commit)(_ => source.items.commit(TestSupport.op("p:written-meanwhile"), TestSupport.Bot, TestSupport.Later).void.unsafeRunSync())
      assertEquals(changed, (Some(1), whole.take(2 + 2 + none.size + 1) ++ List(failure("verify", "source-changed", "StoreMigrationRefused",
        "the source was written during the run: the migration is not completed; stop every server of the source, empty the target store and run again"))))
      val stale = configuration(at, "stale", None, port, set(_, "clickhouse/database", Json.fromString(targets(2).name)))
      assertEquals(command(at, "migrate-store", stale)._1, 1)
      assertEquals(retirements(at), Vector.empty)
      assertEquals(command(at, "migrate", configuration(at, "postgresql", None, port)), (0, Nil, ""))

      // A signal while the target takes the import's first unit: told at once, and the run ends before its next unit.
      val stopping = "haystack migrate-store stopping after the unit in progress"
      val interrupted = disturbed(targets(0), "interrupted", FaultProxy.commit) { child =>
        child.terminate()
        eventually("the line of the signal")(Option.when(child.errors.contains(stopping))(()))
      }
      // The source holds one item more by now: the one that was written during the run before.
      val grown = lines(revisions + 1, written.size + 1, items + 1, none)
      assertEquals(interrupted, (Some(1), List(grown.head, stopping, grown(1), failure("copy", "interrupted", "StoreMigrationRefused", "interrupted: run the command again to go on"))))
      assertEquals(retirements(at), Vector.empty)
      // The next run goes on from the target the interrupted one left, which holds no piece yet; it is the one run
      // of the case that passes its verification, and so the one that retires the source, for its target.
      val onward = configuration(at, "onward", None, port, set(_, "clickhouse/database", Json.fromString(targets(0).name)))
      assertEquals(command(at, "migrate-store", onward), (0, lines(revisions + 1, written.size + 1, items + 1, none, resumed = Some(0)), ""))
      assertEquals(command(at, "migrate", onward), (1, List(retired(at, name(targets(0)))), ""))
    } finally targets.foreach(_.close())
  }

  stores.test("through Main, a target that another writer commits to while the run reads it back: the run ends with a line of its own, which names the target and not the source, and exit 1, and completes nothing; with that writer gone the next run copies nothing, reads the target back anew and completes") { at =>
    val port = freePort()
    val onPostgres = configuration(at, "postgresql", None, port)
    assertEquals(command(at, "migrate", onPostgres), (0, Nil, ""))
    val source = PostgresStorage(at.database, TransferSupport.policy, None, TransferSupport.indexing)
    val written = (source.initializeProjection *> TransferSupport.corpus(source.items)).unsafeRunSync()
    val (revisions, items, none) = (written.count(_.answer.isRight), written.filter(_.answer.isRight).map(_.operation.key).distinct.size, Vector(0, 0, 0, 0, 0, 0, 0))
    // The pieces of the copy: one of revisions, one of recorded writes, one for each kind of account rows.
    val pieces = 2 + none.size
    val ended = Using.resource(new FaultProxy(at.clickhouse.server.uri)) { proxy =>
      // The read-back is the target's own export: a unit that says which state the export is of, then a unit for
      // each piece. The opening read of its third unit, the piece of recorded writes, is held when the copy's last
      // block has landed: the piece of revisions before it was read at the export's state, and this one opens after
      // the other writer's commit.
      val (blocks, opened) = (new java.util.concurrent.atomic.AtomicInteger, new java.util.concurrent.atomic.AtomicInteger)
      val laterRead = (call: ponygirls.clickhouse.WireCall) => {
        if (FaultProxy.commit(call)) blocks.incrementAndGet()
        blocks.get == 1 + pieces && call.text.startsWith("SELECT ifNull((SELECT seq FROM control") && opened.incrementAndGet() == 3
      }
      val (parked, gate) = (new java.util.concurrent.CountDownLatch(1), new java.util.concurrent.CountDownLatch(1))
      proxy.arm(laterRead, Fault.Pause(parked, gate))
      val child = start(at.dir, Vector.empty, "migrate-store", configuration(at, "read-back", None, port, set(_, "clickhouse/url", Json.fromString(proxy.uri.toString))))
      try {
        Engines.await(parked)
        // Another engine on the target's database: a row of a kind of its own, which no reader of the store reads.
        ClickHouseEngine.resource(Engines.config(at.clickhouse, UnitLimits.production)).use(_.write(_.put(
          ponygirls.clickhouse.Row("case.another-writer", "row", "", ponygirls.clickhouse.Columns.empty)))).unsafeRunSync()
        gate.countDown()
        child.exited(ExitBound) -> child.errors
      } finally { gate.countDown(); child.close() }
    }
    assertEquals(ended, (Some(1), lines(revisions, written.size, items, none).take(2 + pieces) ++ List(failure("verify", "target-changed", "StoreMigrationRefused",
      "the target was written while the run read it back: the migration is not completed; stop whatever else writes the target store and run the command again"))))
    // Nothing was completed: no server starts on the target, and the source is not retired.
    val onClickHouse = configuration(at, "clickhouse", Some("clickhouse"), port)
    assertEquals(command(at, "migrate", onClickHouse), (1, List(Unfinished), ""))
    assertEquals(retirements(at), Vector.empty)
    // The next run, alone on the target: it holds every piece, so nothing is copied; all of it is read back and compared.
    assertEquals(command(at, "migrate-store", onPostgres), (0, lines(revisions, written.size, items, none, resumed = Some(pieces)), ""))
    assertEquals(command(at, "migrate", onClickHouse), (0, Nil, ""))
  }

  /** The PostgreSQL store of the case laid out by `migrate` and filled with the migration's corpus through the ports:
    * the storage over it, and how many revisions, recorded writes and items it holds. */
  private def corpus(at: Stores, onPostgres: String): (PostgresStorage, Int, Int, Int) = {
    assertEquals(command(at, "migrate", onPostgres), (0, Nil, ""))
    val source = PostgresStorage(at.database, TransferSupport.policy, None, TransferSupport.indexing)
    val written = (source.initializeProjection *> TransferSupport.corpus(source.items)).unsafeRunSync()
    (source, written.count(_.answer.isRight), written.size, written.filter(_.answer.isRight).map(_.operation.key).distinct.size)
  }
  private val Dies = new IllegalStateException("the run of the case dies here")
  private val NoAccounts = Vector(0, 0, 0, 0, 0, 0, 0)
  private val Complete = failure("target", "target-complete", "StoreMigrationRefused", "the target holds a completed migration: nothing was done")
  private val TargetRetired = failure("target", "target-retired", "StoreMigrationRefused",
    "the target was left for the store it was migrated from and takes no migration: if that store is still retired, finish going back with revert-store; empty the target store before a new migration")

  private def checkHistoricalTransfer(history: String,install: java.sql.Connection => Unit): Unit = stores.test(s"the $history retrieval schema exports, retires and resumes without an intervening serving start") { at =>
    val onPostgres = configuration(at, "postgresql", None, freePort())
    val (source, _, _, _) = corpus(at, onPostgres)
    def move(to: TestDatabase, stop: StoreMigration.Step => IO[Unit]): IO[StoreMigration.Summary] =
      ClickHouseEngine.resource(Engines.config(to, UnitLimits.production)).use { engine =>
        val target = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
        new StoreMigration(source, target, name(to), "agent-activity", PieceBounds.production, _ => IO.unit, stop, IO.pure(false)).run
      }
    val current = Using.resource(new TestDatabase(at.clickhouse.server)) { to =>
      val copied = move(to, _ => IO.unit).unsafeRunSync()
      val mark = source.standing.unsafeRunSync().retirement.get
      source.restore(mark).unsafeRunSync()
      copied.content
    }
    at.database.transaction(install).unsafeRunSync()
    def ledger = at.database.transaction(c => Sql.rows(c, "SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(r => r.getInt(1) -> r.getString(2))).unsafeRunSync()
    val applied = ledger
    val before = physical(at)
    val interrupted = move(at.clickhouse, step => IO.raiseWhen(step == StoreMigration.Step.Retired)(Dies)).attempt.unsafeRunSync()
    assertEquals(interrupted.left.toOption.map(error => StartFailure.unstage(error)._3), Some(Dies))
    assertEquals(layout(at.clickhouse), HaystackKinds.ImportingLayout)
    val (exit, errors, _) = command(at, "serve", onPostgres)
    assertEquals(exit, 1)
    assertEquals(source.standing.unsafeRunSync().retirement.map(_.successor),Some(name(at.clickhouse)))
    assert(errors.exists(_.split(" ").contains("code=config")))
    val resumed = move(at.clickhouse, _ => IO.unit).unsafeRunSync()
    assertEquals(resumed.content, current)
    assertEquals(layout(at.clickhouse), HaystackKinds.LayoutVersion.toString)
    onlyRetired(before, physical(at))
    assertEquals(ledger, applied)
  }
  checkHistoricalTransfer("backlog", Historical.backlogStore)
  checkHistoricalTransfer("manifest entries", Historical.manifestAnnStore)
  checkHistoricalTransfer("linked Direct", Historical.linkPublications)

  stores.test("a complete pre-fence service history transfers to ClickHouse and resumes without a serving migration") { at =>
    val source = PostgresStorage(at.database, TransferSupport.policy, None, TransferSupport.indexing)
    val targetName = name(at.clickhouse)
    val operation = TestSupport.op()
    Migrations.initialize(at.database, TestSupport.Activity, Migrations.preFenceVersions).unsafeRunSync()
    val written = new PostgresItemRepository(at.database).commit(operation, TestSupport.Alice, TestSupport.Now).unsafeRunSync()
    val before = physical(at)
    val origin = source.standing.unsafeRunSync().origin
    ClickHouseEngine.resource(Engines.config(at.clickhouse, UnitLimits.production)).use { engine =>
      val target = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
      def move(stop: StoreMigration.Step => IO[Unit]) = new StoreMigration(source, target, targetName, TestSupport.Activity,
        PieceBounds.production, _ => IO.unit, stop, IO.pure(false)).run
      for {
        interrupted <- move(step => IO.raiseWhen(step == StoreMigration.Step.Retired)(Dies)).attempt
        _ = assertEquals(interrupted.left.toOption.map(StartFailure.unstage(_)._3), Some(Dies))
        retired <- source.standing
        held <- target.importState
        row <- at.database.transaction(c => Sql.rows(c, "SELECT version FROM schema_migrations WHERE version LIKE 'migrated-to=%'")(_.getString(1)).head)
        suffix = row.takeWhile(_ != ' ') + " content=" + ("0" * 64)
        alter = (from: String, to: String) => at.database.transaction(c => Sql.update(c,
          "UPDATE schema_migrations SET version=? WHERE version=?",to,from)).void
        _ <- cats.effect.Resource.make(alter(row,suffix))(_ => alter(suffix,row)).use { _ => for {
          rejected <- move(_ => IO(fail("incompatible retirement reached a transfer step"))).attempt
          _ = assertEquals(rejected.left.toOption.map(StartFailure.unstage(_)._3),
            Some(StoreMigrationRefused(StoreMigrationRefusal.SourceRetired(targetName))))
          state <- target.importState
          _ = assertEquals(state,held)
        } yield () }
        duplicate = at.database.transaction { c =>
          Sql.update(c,"ALTER TABLE schema_migrations DROP CONSTRAINT schema_migrations_pkey")
          Sql.update(c,"INSERT INTO schema_migrations(version,applied_at) SELECT version,applied_at FROM schema_migrations WHERE version=?",row)
        }
        restoreUnique = at.database.transaction { c =>
          Sql.update(c,"DELETE FROM schema_migrations WHERE ctid=(SELECT ctid FROM schema_migrations WHERE version=? ORDER BY ctid DESC LIMIT 1)",row)
          Sql.update(c,"ALTER TABLE schema_migrations ADD PRIMARY KEY(version)")
          ()
        }
        _ <- cats.effect.Resource.make(duplicate)(_ => restoreUnique).use { _ => for {
          retiredAgain <- source.retire(retired.retirement.get).attempt
          rejected <- move(_ => IO.unit).attempt
          state <- target.importState
          expected = Some(TransferRefused(TransferRefusal.SourceNotCurrent))
          _ = assertEquals(rejected.left.toOption.map(StartFailure.unstage(_)._3),expected)
          _ = assertEquals(retiredAgain.left.toOption,expected)
          _ = assertEquals(state,held)
        } yield () }
        completed <- move(_ => IO.unit)
        _ = assertEquals(retired.origin, origin)
        _ = assertEquals(retired.retirement, Some(Retirement.of(targetName, completed.content.text)))
        replayed <- target.items.commit(operation, TestSupport.Alice, TestSupport.Later)
        _ = assertEquals(replayed, written.copy(replayed = true))
      } yield ()
    }.unsafeRunSync()
    onlyRetired(before, physical(at))
    assert(at.database.transaction(c => Sql.rows(c,"SELECT to_regclass('pony_retrieval_migrations') IS NULL")(_.getBoolean(1)).head).unsafeRunSync())
  }

  stores.test("the current ledger without the ANN table and an unsupported held-layout ledger both prevent export and retirement") { at =>
    val source = PostgresStorage(at.database, TransferSupport.policy, None, TransferSupport.indexing)
    val mark = Retirement.of(name(at.clickhouse), "fixture")
    def refused(): Unit = {
      val expected = Left(TransferRefused(TransferRefusal.SourceNotCurrent))
      assertEquals(source.exporting(PieceBounds.production)(_ => IO.unit).attempt.unsafeRunSync(), expected)
      assertEquals(source.retire(mark).attempt.unsafeRunSync(), expected)
      assertEquals(source.standing.unsafeRunSync().retirement, None)
    }
    (source.migrate("agent-activity") *> source.initializeProjection).unsafeRunSync()
    at.database.transaction(c => Sql.update(c, "ALTER TABLE pony_retrieval_mf_ann_entries RENAME TO hidden_ann_entries")).unsafeRunSync()
    refused()
    at.database.transaction { c =>
      Sql.update(c, "ALTER TABLE hidden_ann_entries RENAME TO pony_retrieval_mf_ann_entries")
      Historical.unsupportedHeldStore(c)
    }.unsafeRunSync()
    refused()
  }

  stores.test("a run that dies when it has retired the source and has not completed the target leaves both stores refused, each by serve and by migrate with a line that says why; the next run copies nothing, verifies again, retires nothing anew and completes; then the target starts, the source does not, and a run after it says that the target is complete") { at =>
    val port = freePort()
    val onPostgres = configuration(at, "postgresql", None, port)
    val onClickHouse = configuration(at, "clickhouse", Some("clickhouse"), port)
    val (source, revisions, writes, items) = corpus(at, onPostgres)
    ClickHouseEngine.resource(Engines.config(at.clickhouse, UnitLimits.production)).use { engine =>
      val target = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
      // A run of the command's own migration that dies between its two last steps.
      new StoreMigration(source, target, name(at.clickhouse), "agent-activity", PieceBounds.production, _ => IO.unit, step => IO.raiseWhen(step == StoreMigration.Step.Retired)(Dies), IO.pure(false)).run.attempt
        .map(died => assert(died.isLeft))
    }.unsafeRunSync()
    val refused = retired(at, name(at.clickhouse))
    assertEquals(layout(at.clickhouse), HaystackKinds.ImportingLayout)
    Vector("migrate", "serve").foreach { start =>
      assertEquals(command(at, start, onPostgres), (1, List(refused), ""))
      assertEquals(command(at, start, onClickHouse), (1, List(Unfinished), ""))
    }
    // The target holds every piece: the next run copies none, reads all of it back and compares it, and completes.
    assertEquals(command(at, "migrate-store", onPostgres), (0, lines(revisions, writes, items, NoAccounts, resumed = Some(2 + NoAccounts.size)), ""))
    assertEquals(command(at, "migrate", onClickHouse), (0, Nil, ""))
    // The row that retires the source is the one the run that died wrote: its line is the same, with its time.
    assertEquals(command(at, "migrate", onPostgres), (1, List(refused), ""))
    assertEquals(command(at, "migrate-store", onPostgres), (1, List(Complete), ""))
  }

  stores.test("going back: revert-store leaves the ClickHouse store for the PostgreSQL store and then takes the PostgreSQL store back, one line for each step and exit 0; no server starts on the ClickHouse store any more, serve and migrate end with a line that names the store it was left for, and a migration is refused it as a store that is not empty; the server on PostgreSQL answers every request as before the migration, with every row version it had and nothing of what ClickHouse was given since; a second run finds nothing to go back from") { at =>
    val (first, second) = (freePort(), freePort())
    val onPostgres = configuration(at, "postgresql", None, first)
    val onClickHouse = configuration(at, "clickhouse", Some("clickhouse"), second)
    val (_, cookie, issued, source) = filled(at, onPostgres, first)
    val before = physical(at)
    assertEquals(command(at, "migrate-store", onPostgres)._1, 0)
    // The server on ClickHouse takes a write that PostgreSQL never held.
    serving(at, onClickHouse)(assertEquals(post(second, "/api/v1/put", put("p:since", 0, document("Written since the cut-over")))._1, 200))
    assertEquals(command(at, "revert-store", onClickHouse), (0, Reverted, ""))
    assertEquals(layout(at.clickhouse), HaystackKinds.RetiredLayout)
    val gone = left(at)
    assertEquals(command(at, "migrate", onClickHouse), (1, List(gone), ""))
    assertEquals(command(at, "serve", onClickHouse), (1, List(gone), ""))
    // PostgreSQL holds the row versions it held before the migration, the ledger's among them: the row is gone.
    assertEquals(physical(at), before)
    serving(at, onPostgres) {
      assertEquals(answers(first, cookie, issued), source)
      assertEquals(post(first, "/api/v1/get", Wire.encode(api.GetRequest.codecJson, api.GetRequest("p:since", None)))._1, 404)
    }
    // A new migration needs an empty target, and the store that was left is told as what it is.
    assertEquals(command(at, "migrate-store", onPostgres), (1, List(TargetRetired), ""))
    assertEquals(command(at, "revert-store", onPostgres), (1, List(failure("source", "source-not-retired", "StoreMigrationRefused", "the source is not retired: there is nothing to go back from, and nothing was done")), ""))
    assertEquals(command(at, "migrate", onPostgres), (0, Nil, ""))
  }

  stores.test("a revert-store that dies when it has left the target and has not taken the source back leaves both stores refused; the next run finds the target left, says so, and takes the source back") { at =>
    val port = freePort()
    val onPostgres = configuration(at, "postgresql", None, port)
    val onClickHouse = configuration(at, "clickhouse", Some("clickhouse"), port)
    val (source, _, _, _) = corpus(at, onPostgres)
    assertEquals(command(at, "migrate-store", onPostgres)._1, 0)
    val refused = retired(at, name(at.clickhouse))
    ClickHouseEngine.resource(Engines.config(at.clickhouse, UnitLimits.production)).use { engine =>
      val target: StoreImport = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
      // A run of the command's own going back that dies between its two steps.
      new StoreReturn(source, cats.effect.Resource.pure(Some(target)), name(at.clickhouse), _ => IO.unit, _ => IO.raiseError(Dies)).run.attempt.map(died => assert(died.isLeft))
    }.unsafeRunSync()
    val gone = left(at)
    Vector("migrate", "serve").foreach { start =>
      assertEquals(command(at, start, onPostgres), (1, List(refused), ""))
      assertEquals(command(at, start, onClickHouse), (1, List(gone), ""))
    }
    // Between the two steps of going back a migration is refused the target with the same line, which says how to go on.
    assertEquals(command(at, "migrate-store", onPostgres), (1, List(TargetRetired), ""))
    assertEquals(command(at, "revert-store", onPostgres), (0, List("source retired", "target retired already", StoreReturn.Restored).map("haystack revert-store " + _), ""))
    assertEquals(command(at, "migrate", onPostgres), (0, Nil, ""))
    assertEquals(command(at, "migrate", onClickHouse), (1, List(gone), ""))
  }

  stores.test("revert-store when the ClickHouse server is not reached: without --target-unreachable the run is refused with a line that says so, exit 1, and the source stays retired; with it the run says that the target is not retired and is to be emptied before it is ever started, and takes the source back; and a source that was retired for another store than the file names is refused with a line that names that store") { at =>
    val port = freePort()
    val onPostgres = configuration(at, "postgresql", None, port)
    corpus(at, onPostgres)
    // The migration reaches ClickHouse through a proxy, whose address is the store's name; then the proxy is gone.
    val proxy = new FaultProxy(at.clickhouse.server.uri)
    val through = try {
      val path = configuration(at, "through", None, port, json => set(set(json, "clickhouse/url", Json.fromString(proxy.uri.toString)), "clickhouse/startWaitMs", Json.fromInt(1000)))
      assertEquals(command(at, "migrate-store", path)._1, 0)
      path
    } finally proxy.close()
    val target = name(at.clickhouse, Some(proxy.uri))
    val refused = retired(at, target)
    assertEquals(command(at, "revert-store", onPostgres), (1, List(failure("source", "source-retired", "StoreMigrationRefused", s"the source was retired by a migration to $target, " +
      "which is not the store of this file's section clickhouse: nothing was done; give the command the file that names that store")), ""))
    val away = List("haystack revert-store source retired", "haystack database-wait code=clickhouse-unreachable", "haystack revert-store target not reached code=clickhouse-unreachable")
    assertEquals(command(at, "revert-store", through), (1, away :+ failure("target", "target-unreachable", "StoreMigrationRefused",
      "the target was not reached, so it cannot be retired: nothing was done; run the command again when it can be reached, or with --target-unreachable, and then empty the target before it is ever started"), ""))
    assertEquals(command(at, "migrate", through), (1, List(refused), ""))
    assertEquals(command(at, "revert-store", through, "--target-unreachable"), (0, away ++ List(StoreReturn.NotRetired, StoreReturn.Restored).map("haystack revert-store " + _), ""))
    assertEquals(command(at, "migrate", through), (0, Nil, ""))
    // What the run said it left: the target, reached where it is, was not retired.
    assertEquals(layout(at.clickhouse), HaystackKinds.LayoutVersion.toString)
  }

  /** Unsupported predecessor layouts: before the replay cutover and the service fence, and before the current
    * account version. Both retain the original retirement so they can be taken back, but not resumed. */
  private val Earlier: Vector[(String, Stores => Unit)] = Vector(
    "the service layout before replay retirement" -> (at => at.database.transaction { c =>
      val earlier = Migrations.preFenceVersions.init
      Sql.update(c, s"DELETE FROM schema_migrations WHERE version ~ '^[0-9]{4}-' AND version NOT IN (${earlier.map(_ => "?").mkString(",")})", earlier*)
      Sql.update(c, "ALTER TABLE write_requests ALTER COLUMN digest_format SET DEFAULT 'haystack-op-v1'")
      Sql.update(c, "ALTER TABLE write_requests DROP CONSTRAINT write_requests_current_digest_format_check")
      Sql.update(c, "DELETE FROM haystack_contract_cutovers WHERE contract='haystack.replay/node-retired'")
      ()
    }.unsafeRunSync()),
    "the account tables at the version before" -> (at => at.database.transaction(c => { Sql.update(c, "UPDATE ponygirls_account_schema SET version=1"); () }).unsafeRunSync()))
  private val RetiredEarlier = failure("source", "source-retired", "TransferRefused",
    "the source is retired, and laid out by an earlier build of this server: this binary does not go on from it: finish the migration with the build that began it, or go back with revert-store")
  private val OtherBuild = failure("target", "target-other-build", "StoreMigrationRefused",
    "the target holds a migration under the layout of another build of this server: this binary does not go on with it; finish the migration with the build that began it, or go back with revert-store")
  private val OtherBuildUnretired = failure("target", "target-other-build", "StoreMigrationRefused",
    "the target holds an unfinished migration under the layout of an earlier build of this server, and the source is not retired: this binary does not go on with it; empty the target store and run the command again, or finish the migration with the build that began it")
  private val LaterUnretired = failure("target", "target-other-build", "StoreMigrationRefused",
    "the target is laid out by a later build of this server, and the source is not retired: this binary cannot tell whether that build's migration ended; use the build that laid the target out, and empty the target store only if that build's run is known not to have completed")
  private val TargetLater = failure("target", "target-later-build", "StoreMigrationRefused", "the target is laid out by a later build of this server than this binary: nothing was done; go back with that build or a later one")
  private val SourceLater = failure("source", "source-retired", "TransferRefused",
    "the source was retired by a later build of this server than this binary: nothing was done; finish the migration or go back with that build or a later one")
  /** Another build's run of the migration into `target`, to its end or killed between its two last steps, and then
    * the target's layout row as that build wrote it: `number`, in the middle of the import or not. */
  private def otherRun(source: PostgresStorage, target: TestDatabase, killed: Boolean, number: Int, at: StoreMigration.Step = StoreMigration.Step.Retired): Unit =
    ClickHouseEngine.resource(Engines.config(target, UnitLimits.production)).use { engine =>
      val storage = ClickHouseStorage(engine, TransferSupport.policy, None, TransferSupport.indexing)
      new StoreMigration(source, storage, name(target), "agent-activity", PieceBounds.production, _ => IO.unit, step => IO.raiseWhen(killed && step == at)(Dies), IO.pure(false)).run.attempt
        .map(run => assertEquals(run.isLeft, killed)) *>
        engine.write(_.put(ponygirls.clickhouse.Row(HaystackKinds.Store, HaystackKinds.LayoutKey, number.toString + (if (killed) "/importing" else ""), ponygirls.clickhouse.Columns.empty)))
    }.unsafeRunSync()
  /** A store that an earlier build retired, met by this build: the earlier build's run to its end or killed between
    * its two last steps, then each arrangement of [[Earlier]] on the source and the earlier build's layout row on
    * the target. */
  private def laterBuild(at: Stores, killed: Boolean): Unit = {
    val port = freePort()
    val (source, _, _, _) = corpus(at, configuration(at, "postgresql", None, port))
    val targets = Earlier.map(_ => new TestDatabase(OwnedServer.required))
    val other = new TestDatabase(OwnedServer.required)
    try Earlier.zip(targets).foreach { case ((label, arrange), target) =>
      val file = configuration(at, "earlier", None, port, set(_, "clickhouse/database", Json.fromString(target.name)))
      val onTarget = configuration(at, "earlier-target", Some("clickhouse"), port, set(_, "clickhouse/database", Json.fromString(target.name)))
      def currentItems = source.items.allCurrent().map(_.sortBy(_.key.qualified).map(item => (item.key,item.revision,item.documentCanonical,item.metadata))).unsafeRunSync()
      val before = currentItems
      val accountVersion = at.database.transaction(c => Sql.rows(c, "SELECT version FROM ponygirls_account_schema")(_.getInt(1))).unsafeRunSync()
      otherRun(source, target, killed, HaystackKinds.PreviousLayout)
      arrange(at)
      val refused = retired(at, name(target))
      val start = command(at, "migrate", file)
      val onward = command(at, "migrate-store", file)
      // A file that names another database: the run says for which store the source was retired, and asks that database nothing.
      val elsewhere = configuration(at, "earlier-elsewhere", None, port, set(_, "clickhouse/database", Json.fromString(other.name)))
      assertEquals(command(at, "migrate-store", elsewhere), (1, List(failure("source", "source-retired", "StoreMigrationRefused", s"the source was retired by a migration to ${name(target)}, " +
        "which is not the configured target with what the source holds: nothing was done; give the command that store, or go back with revert-store first")), ""), label)
      assertEquals(other.rows("SELECT count() AS tables FROM system.tables WHERE database = currentDatabase()").head.whole("tables"), 0L, label)
      val back = command(at, "revert-store", file)
      val clue = s"$label: migrate answered $start, migrate-store answered $onward"
      // A start is refused as on every retired store, and the migration is not gone on with: both name the way back.
      assertEquals(start, (1, List(refused), ""), clue)
      assertEquals(back, (0, Reverted, ""), clue)
      // After the completed cut-over the target is complete, and the run says so; after the killed run it says what this build can do.
      assertEquals(onward, (1, List(if (killed) RetiredEarlier else Complete), ""), clue)
      // The target was left by this build's mark, whatever number its layout row held.
      assertEquals(layout(target), HaystackKinds.RetiredLayout)
      // The source is taken back as the earlier build left it: migrate brings its layout up, and it starts.
      assertEquals(command(at, "migrate", file), (0, Nil, ""), clue)
      val refusedByPredecessor = Migrations.initialize(at.database, "agent-activity", Migrations.preFenceVersions).attempt.unsafeRunSync()
      assertEquals(refusedByPredecessor.left.toOption.collect { case fault: haystack.domain.Fault => fault.code }, Some("config"))
      assertEquals(at.database.transaction(c => Sql.rows(c, "SELECT version FROM ponygirls_account_schema")(_.getInt(1))).unsafeRunSync(), accountVersion)
      assertEquals(currentItems, before)
      assertEquals(command(at, "migrate", onTarget), (1, List(left(at)), ""), clue)
    } finally (targets :+ other).foreach(_.close())
  }

  stores.test("a store that an earlier build migrated and retired, met by this build with the ledger short of its last migration or the account tables at the version before: after the completed cut-over a start is refused as on every retired store, migrate-store does not go on and names the way back, and revert-store leaves the target, whose layout row the earlier build wrote, and takes the source back; migrate then brings the source's layout up") { at => laterBuild(at, killed = false) }

  stores.test("the same after the earlier build's run was killed between the source's retirement and the target's last unit: neither store starts, migrate-store names revert-store and not migrate, and revert-store leaves the target in the middle of its import and takes the source back") { at => laterBuild(at, killed = true) }

  stores.test("a store that an earlier build migrated, met by a build that differs by the ClickHouse layout number alone, the source's ledger being this build's: after the completed cut-over migrate-store says that the target is complete; after a run killed between the source's retirement and the target's last unit it is refused at the target before any copy, with a line that names the two ways out; revert-store then leaves the target by this build's mark and takes the source back") { at =>
    val port = freePort()
    val (source, _, _, _) = corpus(at, configuration(at, "postgresql", None, port))
    val targets = Vector(false, true).map(_ -> new TestDatabase(OwnedServer.required))
    try targets.foreach { (killed, target) =>
      val file = configuration(at, "layout", None, port, set(_, "clickhouse/database", Json.fromString(target.name)))
      otherRun(source, target, killed, HaystackKinds.PreviousLayout)
      val before = layout(target)
      // The target's own start, by this build, on the earlier build's unfinished import: a layout it does not know.
      if (killed) assertEquals(command(at, "migrate", configuration(at, "layout-target", Some("clickhouse"), port, set(_, "clickhouse/database", Json.fromString(target.name)))),
        (1, List(failure("migrate", "config", "Fault", "unknown database migration")), ""))
      assertEquals(command(at, "migrate-store", file), (1, List(if (killed) OtherBuild else Complete), ""))
      assertEquals(layout(target), before)
      assertEquals(command(at, "revert-store", file), (0, Reverted, ""))
      assertEquals(layout(target), HaystackKinds.RetiredLayout)
      assertEquals(command(at, "migrate", file), (0, Nil, ""))
    } finally targets.foreach(_._2.close())
  }

  stores.test("a build takes back only what it can read: a store whose account tables are at a version above this build's was retired by a later build, and revert-store is refused it before any effect on either store, with a line that names what to use; migrate-store says later, not earlier, and a start is refused as on every retired store") { at =>
    val port = freePort()
    val file = configuration(at, "postgresql", None, port)
    val (source, _, _, _) = corpus(at, file)
    otherRun(source, at.clickhouse, killed = false, HaystackKinds.LayoutVersion)
    val refused = retired(at, name(at.clickhouse))
    at.database.transaction(c => { Sql.update(c, "UPDATE ponygirls_account_schema SET version=3"); () }).unsafeRunSync()
    val before = physical(at)
    val back = command(at, "revert-store", file)
    val start = command(at, "migrate", file)
    assertEquals(back, (1, List(SourceLater), ""), s"migrate then answered $start")
    assertEquals(start, (1, List(refused), ""))
    assertEquals(command(at, "migrate-store", file), (1, List(SourceLater), ""))
    assertEquals(layout(at.clickhouse), HaystackKinds.LayoutVersion.toString)
    assertEquals(physical(at), before)
  }

  stores.test("a build takes back only what it can read: a target whose layout number is above this build's was laid out by a later build, and revert-store is refused it before the target is marked and with the source still retired; migrate-store does not go on with it either") { at =>
    val port = freePort()
    val file = configuration(at, "postgresql", None, port)
    val (source, _, _, _) = corpus(at, file)
    otherRun(source, at.clickhouse, killed = false, HaystackKinds.LayoutVersion + 1)
    val refused = retired(at, name(at.clickhouse))
    val before = physical(at)
    assertEquals(command(at, "revert-store", file), (1, List("haystack revert-store source retired", TargetLater), ""))
    assertEquals(layout(at.clickhouse), (HaystackKinds.LayoutVersion + 1).toString)
    assertEquals(physical(at), before)
    assertEquals(command(at, "migrate", file), (1, List(refused), ""))
    assertEquals(command(at, "migrate-store", file), (1, List(OtherBuild), ""))
  }

  stores.test("a store that a later build retired, told by a migration of PostgreSQL that this build does not have, after the completed cut-over and after a run killed between the source's retirement and the target's last unit: migrate says that a later build retired it, at the stage and with the code of a refused schema, and migrate-store and revert-store say so before any effect on either store") { at =>
    val port = freePort()
    val (source, _, _, _) = corpus(at, configuration(at, "postgresql", None, port))
    val targets = Vector(false, true).map(_ -> new TestDatabase(OwnedServer.required))
    try targets.foreach { (killed, target) =>
      val file = configuration(at, "later-ledger", None, port, set(_, "clickhouse/database", Json.fromString(target.name)))
      otherRun(source, target, killed, HaystackKinds.LayoutVersion)
      val time = retirements(at).head._2
      at.database.transaction(c => { Sql.update(c, "INSERT INTO schema_migrations(version) VALUES('0008-of-a-later-build')"); () }).unsafeRunSync()
      val before = (physical(at), layout(target))
      val later = failure("migrate", "config", "Fault", s"the store was migrated to ${name(target)} at $time and retired by a later build of this server than this binary: use that build or a later one")
      assertEquals(Vector("migrate", "migrate-store", "revert-store").map(command(at, _, file)), Vector((1, List(later), ""), (1, List(SourceLater), ""), (1, List(SourceLater), "")))
      assertEquals((physical(at), layout(target)), before)
      // Without that row the store is one this build retired: it goes back, and the next state begins on a source that starts.
      at.database.transaction(c => { Sql.update(c, "DELETE FROM schema_migrations WHERE version='0008-of-a-later-build'"); () }).unsafeRunSync()
      assertEquals(command(at, "revert-store", file), (0, Reverted, ""))
    } finally targets.foreach(_._2.close())
  }

  stores.test("another build's run that ended before it retired the source, met by a build of a higher ClickHouse layout number: the source is not retired, and migrate-store is refused at the target with the line that says what works with this build, to empty the target and run again; revert-store has nothing to go back from, and the source starts") { at =>
    val port = freePort()
    val file = configuration(at, "postgresql", None, port)
    val (source, _, _, _) = corpus(at, file)
    otherRun(source, at.clickhouse, killed = true, HaystackKinds.PreviousLayout, StoreMigration.Step.Verified)
    assertEquals(retirements(at), Vector.empty)
    assertEquals(command(at, "migrate-store", file), (1, List(OtherBuildUnretired), ""))
    assertEquals(layout(at.clickhouse), HaystackKinds.PreviousLayout.toString + "/importing")
    assertEquals(command(at, "revert-store", file), (1, List(failure("source", "source-not-retired", "StoreMigrationRefused", "the source is not retired: there is nothing to go back from, and nothing was done")), ""))
    assertEquals(command(at, "migrate", file), (0, Nil, ""))
  }

  stores.test("a later build's run that ended before it retired the source, met by this build: the source is not retired and the target is under that build's layout; migrate-store is refused at the target with a line that does not name revert-store, which has nothing to go back from, and says what holds: this binary cannot tell whether that build's migration ended") { at =>
    val port = freePort()
    val file = configuration(at, "postgresql", None, port)
    val (source, _, _, _) = corpus(at, file)
    otherRun(source, at.clickhouse, killed = true, HaystackKinds.LayoutVersion + 1, StoreMigration.Step.Verified)
    assertEquals(retirements(at), Vector.empty)
    assertEquals(command(at, "migrate-store", file), (1, List(LaterUnretired), ""))
    assertEquals(layout(at.clickhouse), (HaystackKinds.LayoutVersion + 1).toString + "/importing")
    assertEquals(command(at, "revert-store", file), (1, List(failure("source", "source-not-retired", "StoreMigrationRefused", "the source is not retired: there is nothing to go back from, and nothing was done")), ""))
  }
}
