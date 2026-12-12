package haystack

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import haystack.auth.{AuthFixtures, MainFixtures}
import haystack.http.Wire
import haystack.storage.{HaystackStorage, TestSupport}
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.Path
import java.time.Duration as JavaDuration
import haystack.storage.clickhouse.HaystackKinds
import ponygirls.clickhouse.{ClickHouseEngine, Columns, EngineConfig, OwnedServer, Row, TestDatabase}
import ponygirls.retrieval.{EmbeddingManifest, ManifestEvent, ManifestLedger, ManifestSource}
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import ponygirls.retrieval.postgres.PostgresManifestLedger
import scala.concurrent.duration.*
import scala.util.Using

/** The server as `Main` runs it, in a child JVM as deployed, from a configuration file whose embedding block is of
  * the reported kind, against [[ControlledEmbedding]]: that `Main` composes the start `EmbeddingStartContract` holds
  * case by case. The lines of a start and of a binding are the server's standard output, a failed start is its one
  * line on standard error, queries and writes go through HTTP, and the adoptions are read from the store by the
  * shared ledger while no server serves. The watch has production's interval here: nothing in the case waits
  * for it. On PostgreSQL and on ClickHouse. */
abstract class EmbeddingMain(label: String) extends munit.FunSuite {
  import AuthFixtures.*
  import MainFixtures.*
  override val munitTimeout = 240.seconds
  /** A command that ends by itself does so within seconds; the bound only stops a hung child. */
  private val ExitBound = 30.seconds
  /** A server is ready, and its worker has embedded two items, well within this; the bound only ends a case whose
    * server never is. */
  private val ServingBound = 60.seconds
  /** What is not the service's on the stderr of a child that made an HTTP client or came to serve. */
  private val Serving = KnownJvmNotices ++ BoundListenerNotices
  private val First = ControlledEmbedding.manifest("revision-1", 3)
  private val Revised = ControlledEmbedding.manifest("revision-2", 3)
  private val Third = ControlledEmbedding.manifest("revision-3", 3)

  /** A store of the case's own, which `Main` reaches by a configuration. */
  protected trait Held {
    /** `json` as a configuration that selects this store. */
    def selected(json: Json): Json
    /** The adoptions the store holds for Haystack's index, the last one first, each by its manifest and its source;
      * asked while no server runs on the store. */
    def adoptions: IO[List[(EmbeddingManifest, ManifestSource)]]
    /** An adoption of `manifest` as reported, made by the shared ledger in a unit of work of its own: what the start
      * of another process leaves. */
    def adopt(manifest: EmbeddingManifest): IO[Unit]
    /** From now on the store is no server's to write, by what the store itself holds: what a cut-over, or another
      * build's start, leaves beside a server that is starting. */
    def carryAway: IO[Unit]
    /** The message a start on such a store is refused with, as a pattern. */
    def carriedAway: String
    /** What the store holds of an opened index: the names of what the unit that opens one writes besides an
      * adoption. */
    def opened: IO[List[String]]
    /** The lexical maintenance line before the index's opening transaction, or nothing on other stores. */
    def lexicalSaid: List[String]
    /** What a server on this store says at its start of its Models view: nothing where the store keeps the models'
      * readings, and that it has none where the store keeps none. */
    def modelsViewSaid: List[String]
    /** What a request without a credential is answered at `/api/models/v1`: refused as every route refuses it
      * where the server has the view, no operation of the server where it has none. */
    def modelsViewUnasked: (Int, String)
    /** What the store holds of the models' readings, asked while no server runs on it: the writers that wrote, and
      * for each series the sum of what the minutes hold of it; none on a store that keeps no readings. */
    def readings: IO[Option[(Int, Map[String, Long])]]
  }
  protected def held: Resource[IO, Held]

  private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  private def post(port: Int, path: String, body: Json): (Int, Json) = {
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).timeout(JavaDuration.ofSeconds(30))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + AliceToken).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofString())
    answer.statusCode -> io.circe.parser.parse(answer.body).fold(_ => fail(s"$path answered ${answer.statusCode} without JSON"), identity)
  }
  /** A request without a credential, as nobody's browser sends it: the status and the code of the failure. */
  private def unasked(port: Int, path: String): (Int, String) = {
    val answer = client.send(HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).timeout(JavaDuration.ofSeconds(30)).header("Accept", "application/json").GET().build(),
      HttpResponse.BodyHandlers.ofString())
    answer.statusCode -> Wire.decode(api.Failure.codecJson, io.circe.parser.parse(answer.body).fold(_ => fail(s"$path answered ${answer.statusCode} without JSON"), identity)).code
  }
  private def put(port: Int, key: String, title: String): Int =
    post(port, "/api/v1/put", Wire.encode(api.PutRequest.codecJson, api.PutRequest(key, api.DocumentPayload(TestSupport.doc(title)), 0, java.util.UUID.fromString(TestSupport.requestId()))))._1
  /** A query for `harbour`: the status, and of a page each source with the embedding space of its hit and the count
    * of what is not embedded yet, of a failure its message. */
  private def retrieve(port: Int, mode: api.RetrievalMode): (Int, Either[String, (List[(String, Option[String])], Long)]) = {
    val (status, body) = post(port, "/api/v1/retrieve", Wire.encode(api.RetrieveRequest.codecJson, api.RetrieveRequest("harbour", mode, None, false, 0, 10)))
    status -> (if (status == 200) { val page = Wire.decode(api.RetrieveResult.codecJson, body); Right(page.sources.map(source => source.key -> source.embeddingSpace) -> page.pending) }
      else Left(Wire.decode(api.Failure.codecJson, body).message))
  }
  private def eventually[A](what: String)(probe: => Option[A]): A = {
    val deadline = System.nanoTime() + ServingBound.toNanos
    var found = probe
    while (found.isEmpty && System.nanoTime() < deadline) { Thread.sleep(50); found = probe }
    found.getOrElse(fail(s"$what did not happen within $ServingBound"))
  }
  /** What the server said on its standard output besides its access log, one JSON object for each request. */
  private def said(server: Child): List[String] = server.output.linesIterator.filterNot(_.startsWith("{")).toList
  /** `serve` from `path` until it is ready, `body` against it, then SIGTERM: it ends with exit 0 and no line of its
    * own on standard error. What it said in all. */
  private def serving(dir: Path, path: Path)(body: Child => Unit): List[String] = {
    val server = start(dir, Vector.empty, "serve", path.toString)
    try {
      eventually("the server's ready line") {
        if (!server.alive) fail("the server ended before it was ready: " + server.errors.mkString(" | "))
        Option.when(said(server).contains("haystack: ready"))(())
      }
      body(server)
      server.terminate()
      assertEquals((server.exited(ExitBound), server.errors(Serving)), (Some(0), Nil))
      said(server)
    } finally server.close()
  }

  private val files = new java.util.concurrent.atomic.AtomicInteger
  /** A complete configuration of `store` with the reported block of `service`, in a file of its own, and the port it
    * listens on: a free one at each call. */
  private def configured(dir: Path, store: Held, service: ControlledEmbedding): (Path, Int) = {
    val port = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
    val block = Json.obj("operationUrl" -> Json.fromString(service.operationUrl), "manifestUrl" -> Json.fromString(service.manifestUrl),
      "credentialFile" -> Json.fromString(write(dir, "embedding.credential", "")), "deadlineMs" -> Json.fromInt(5000), "maxResponseBytes" -> Json.fromInt(1048576),
      "maxBatch" -> Json.fromInt(16), "maxInputBytes" -> Json.fromInt(8192), "maxRequestBytes" -> Json.fromInt(1048576))
    val own = Vector("listenPort" -> Json.fromInt(port), "auth/cookieSecure" -> Json.False, "auth/allowedHosts" -> Json.arr(Json.fromString("127.0.0.1")),
      "auth/allowedOrigins" -> Json.arr(Json.fromString(s"http://127.0.0.1:$port")), "auth/insecureHttpOrigins" -> Json.arr(), "retrieval/embedding" -> block)
    val path = dir.resolve(s"service-${files.incrementAndGet()}.json")
    java.nio.file.Files.writeString(path, store.selected(own.foldLeft(valid(dir)) { case (json, (member, value)) => set(json, member, value) }).noSpaces)
    path -> port
  }

  test(s"a store that stops being a server's to write while a start asks its embedding service is refused by the unit that opens the index, with the code and the text a fresh start is refused with: exit 1, nothing adopted, nothing of an index opened, nothing said [$label]") {
    directory { dir => held.use { store => IO.blocking { Using.resource(new ControlledEmbedding) { service =>
      service.serve(First)
      // `migrate` of this start finds the store a server's; the store is carried away while the manifest is asked for.
      service.beforeNextManifest(() => store.carryAway.unsafeRunSync())
      val overtaken = start(dir, Vector.empty, "serve", configured(dir, store, service)._1.toString)
      val refused = try { assertEquals((overtaken.exited(ExitBound), overtaken.output), (Some(1), "")); overtaken.errors(Serving) } finally overtaken.close()
      val line = "haystack failure stage=projection code=config error=Fault message=\"" + store.carriedAway + "\""
      assert(refused.size == 1 && refused.head.matches(line), refused.toString)
      assertEquals((service.manifestQuestions, store.adoptions.unsafeRunSync(), store.opened.unsafeRunSync()), (1, Nil, Nil))
      // A fresh start is refused by `migrate`, before it asks anything, with the same code and text.
      assertEquals(child(dir, Vector.empty, ExitBound, "serve", configured(dir, store, service)._1.toString), (1, refused.map(_.replace("stage=projection", "stage=migrate")), ""))
      assertEquals((service.manifestQuestions, store.adoptions.unsafeRunSync(), store.opened.unsafeRunSync()), (1, Nil, Nil))
    } } }.unsafeRunSync() }
  }

  test(s"with a reported identity migrate lays the store out and asks nothing of the embedding service; serve: with nothing saved and the embedding service away the start ends in the stage embedding with model-identity-unknown and exit 1; with the service there it adopts the manifest and says so, embeds what is written and answers semantic queries under the manifest's space; the next start keeps the manifest and embeds nothing; when the service reports another manifest the running server says that it holds, refuses semantic queries and answers lexical ones; the start after that adopts the other manifest, says that the index is embedded again, and embeds it; a start during which another process adopts ends in the stage embedding with conflict and exit 1, having written no adoption and said no manifest line [$label]") {
    directory { dir => held.use { store => IO.blocking { Using.resource(new ControlledEmbedding) { service =>
      def configuration(): (Path, Int) = configured(dir, store, service)
      val both = List("p:harbour", "p:meadow")
      def found(port: Int, under: EmbeddingManifest): Boolean = retrieve(port, api.RetrievalMode.Semantic) match {
        case (200, Right((sources, 0L))) if sources.map(_._1).sorted == both => assertEquals((sources.head._1, sources.map(_._2).distinct), ("p:harbour", List(Some(under.id)))); true
        case (200, Right(_)) => false
        case other => fail(s"a semantic query was answered $other")
      }

      // `migrate` lays the store out without an embedding profile: it asks nothing of the service, which is away.
      assertEquals(child(dir, Vector.empty, ExitBound, "migrate", configuration()._1.toString), (0, Nil, ""))
      assertEquals((service.manifestQuestions, store.adoptions.unsafeRunSync()), (0, Nil))
      // Nothing saved, and the service away: the server does not come up, and says why in one line.
      val unknown = start(dir, Vector.empty, "serve", configuration()._1.toString)
      try assertEquals((unknown.exited(ExitBound), unknown.errors(Serving), unknown.output),
        (Some(1), List("haystack failure stage=embedding code=model-identity-unknown error=RetrievalError message=\"model-identity-unknown\""), ""))
      finally unknown.close()
      assertEquals(store.adoptions.unsafeRunSync(), Nil)

      service.serve(First)
      val (adopting, first) = configuration()
      assertEquals(serving(dir, adopting) { _ =>
        assertEquals(both.map(key => put(first, key, key.drop(2) + " notes")), List(200, 200))
        eventually("both items are embedded and found")(Option.when(found(first, First))(()))
      }, store.lexicalSaid ++ List("haystack: " + ManifestEvent.Adopted(None, First).line) ++ store.modelsViewSaid ++ List("haystack: ready"))
      assertEquals(service.documents.sorted, List("d", "d", "harbour notes", "meadow notes"))
      assertEquals(store.adoptions.unsafeRunSync(), List(First -> ManifestSource.Reported))

      val (keeping, second) = configuration()
      assertEquals(serving(dir, keeping) { server =>
        assert(found(second, First), "the published items are found at once")
        // The service is replaced under the running server: the next answer carries the other stamp.
        service.serve(Revised)
        assertEquals(retrieve(second, api.RetrievalMode.Semantic), (503, Left("query embedding failed")))
        eventually("the server says that it holds")(Option.when(said(server).contains("haystack: " + ManifestEvent.Changed(First.id, Revised).line))(()))
        assertEquals(retrieve(second, api.RetrievalMode.Hybrid), (503, Left("query embedding failed")))
        assertEquals(retrieve(second, api.RetrievalMode.Lexical), (200, Right((List("p:harbour" -> None), 0L))))
      }, store.lexicalSaid ++ List("haystack: " + ManifestEvent.Kept(First.id).line) ++ store.modelsViewSaid ++ List("haystack: ready", "haystack: " + ManifestEvent.Changed(First.id, Revised).line))
      // Kept: no vector was computed by the second server.
      assertEquals(service.documents.sorted, List("d", "d", "harbour notes", "meadow notes"))
      assertEquals(store.adoptions.unsafeRunSync(), List(First -> ManifestSource.Reported))

      val (again, third) = configuration()
      assertEquals(serving(dir, again) { _ =>
        eventually("both items are embedded again and found")(Option.when(found(third, Revised))(()))
      }, store.lexicalSaid ++ List("haystack: " + ManifestEvent.Adopted(Some(First.id), Revised).line, "haystack: " + EmbeddingStart.EmbeddedAgain) ++ store.modelsViewSaid ++ List("haystack: ready"))
      assertEquals(service.documents.sorted, List("d", "d", "d", "d", "harbour notes", "harbour notes", "meadow notes", "meadow notes"))
      assertEquals(store.adoptions.unsafeRunSync(), List(Revised -> ManifestSource.Reported, First -> ManifestSource.Reported))

      // While the next start asks its service, another process adopts: the decision was made on what is no longer
      // the last adoption, and the unit that opens the index refuses to record it.
      service.beforeNextManifest(() => store.adopt(Third).unsafeRunSync())
      val overtaken = start(dir, Vector.empty, "serve", configuration()._1.toString)
      try assertEquals((overtaken.exited(ExitBound), overtaken.errors(Serving), overtaken.output),
        (Some(1), List("haystack failure stage=embedding code=conflict error=RetrievalError message=\"conflict\""), store.lexicalSaid.map(_ + "\n").mkString))
      finally overtaken.close()
      assertEquals(store.adoptions.unsafeRunSync(), List(Third -> ManifestSource.Reported, Revised -> ManifestSource.Reported, First -> ManifestSource.Reported))
    } } }.unsafeRunSync() }
  }

  test(s"the Models view as Main composes it: where the store keeps the models' readings a request without a session is refused at /api/models/v1 as every route refuses it, and a server that is told to stop writes the minute in progress under one writer, with the calls its worker and its queries made; where the store keeps none the server says so at its start, the path is no operation of it whoever asks, and nothing is recorded [$label]") {
    directory { dir => held.use { store => IO.blocking { Using.resource(new ControlledEmbedding) { service =>
      service.serve(First)
      val (path, port) = configured(dir, store, service)
      val both = List("p:harbour", "p:meadow")
      val said = serving(dir, path) { _ =>
        assertEquals(both.map(key => put(port, key, key.drop(2) + " notes")), List(200, 200))
        eventually("both items are embedded and found")(retrieve(port, api.RetrievalMode.Semantic) match {
          case (200, Right((sources, 0L))) if sources.map(_._1).sorted == both => Some(())
          case (200, Right(_)) => None
          case other => fail(s"a semantic query was answered $other")
        })
        assertEquals(List("/api/models/v1", "/api/models/v1/history/1h").map(unasked(port, _)).distinct, List(store.modelsViewUnasked))
      }
      assertEquals(said, store.lexicalSaid ++ List("haystack: " + ManifestEvent.Adopted(None, First).line) ++ store.modelsViewSaid ++ List("haystack: ready"))
      store.readings.unsafeRunSync() match {
        case None => assertEquals(store.modelsViewUnasked, (404, "not-found"))
        case Some((writers, sums)) =>
          assertEquals(store.modelsViewUnasked, (401, "unauthorized"))
          // Each item is one request of its two chunks; the queries are as many as the case asked until both were found.
          assertEquals((writers, sums.get("embedding/documents/completed"), sums.get("embedding/documents/texts")), (1, Some(2L), Some(4L)))
          assert(sums.get("embedding/queries/completed").exists(_ >= 1L) && sums.get("recorder/minute").exists(_ >= 1L), sums.toString)
      }
    } } }.unsafeRunSync() }
  }
}

/** On PostgreSQL: a database of the case's own on the owned cluster. */
final class PostgresEmbeddingMainTest extends EmbeddingMain("postgres") {
  import MainFixtures.set
  protected def held: Resource[IO, Held] = TestSupport.emptyDatabaseWithConfig.map { (config, database) =>
    new Held {
      // The smallest start wait passes a healthy database without a wait line.
      def selected(json: Json): Json = Vector("database/jdbcUrl" -> Json.fromString(config.jdbcUrl), "database/user" -> Json.fromString(config.user),
        "database/passwordFile" -> Json.fromString(config.passwordFile.toString), "database/limits/startWaitMs" -> Json.fromInt(1000)).foldLeft(json) { case (json, (member, value)) => set(json, member, value) }
      // Before a start brought the index's tables up to date the ledger's table does not exist: no adoption.
      def adoptions: IO[List[(EmbeddingManifest, ManifestSource)]] = database.transaction { c =>
        val exists = Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery(s"SELECT to_regclass('${PostgresManifestLedger.AdapterTable}') IS NOT NULL")) { rows => rows.next(); rows.getBoolean(1) })
        if (!exists) Nil
        else new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, HaystackStorage.IndexNamespace).on(c).history(ManifestLedger.MaxHistory).map(adoption => adoption.manifest -> adoption.source)
      }
      def adopt(manifest: EmbeddingManifest): IO[Unit] =
        database.transaction(c => new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, HaystackStorage.IndexNamespace).on(c).adopt(manifest, ManifestSource.Reported, java.time.Instant.now())).void
      // A cut-over's last step on the source: the store is retired for the one that holds what it held.
      private val successor = "http://clickhouse.test:8123/haystack"
      def carryAway: IO[Unit] = haystack.storage.postgres.Migrations.retire(database, haystack.storage.Retirement.of(successor, "the content of the case"))
      val carriedAway: String = java.util.regex.Pattern.quote(s"the store was migrated to $successor at ") + "[0-9TZ:-]+" + java.util.regex.Pattern.quote(" and retired: start the server on that store, or go back with revert-store")
      // The profile's row and the vector index of its dimensions: what the transaction that initializes an index writes.
      def opened: IO[List[String]] = database.transaction { c =>
        def texts(sql: String): List[String] = Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery(sql)) { rows =>
          Iterator.continually(rows).takeWhile(_.next()).map(_.getString(1)).toList })
        texts("SELECT 'profile ' || id FROM pony_retrieval_profiles") ++ texts("SELECT indexname::text FROM pg_indexes WHERE indexname LIKE 'pony_retrieval_hnsw_d%'")
      }
      val lexicalSaid = List("haystack lexical rebuild: no chunks to rebuild")
      val modelsViewSaid: List[String] = Nil
      val modelsViewUnasked: (Int, String) = (401, "unauthorized")
      def readings: IO[Option[(Int, Map[String, Long])]] = database.transaction { c =>
        def rows[A](sql: String)(read: java.sql.ResultSet => A): List[A] = Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery(sql)) { rows =>
          Iterator.continually(rows).takeWhile(_.next()).map(read).toList })
        Some(rows("SELECT count(DISTINCT writer) FROM pony_retrieval_model_minutes")(_.getInt(1)).head ->
          rows("SELECT series, sum(value) FROM pony_retrieval_model_minutes GROUP BY series")(row => row.getString(1) -> row.getLong(2)).toMap)
      }
    }
  }
}

/** On ClickHouse: a database of the case's own on the server the runner owns, and no section `database`. The engine
  * that reads the adoptions is open only while it reads, between two servers: one process has one engine for a
  * database. */
final class ClickHouseEmbeddingMainTest extends EmbeddingMain("clickhouse") {
  import MainFixtures.{clickhouse, onClickHouse}
  protected def held: Resource[IO, Held] = Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(db => IO.blocking(db.close())).map { db =>
    new Held {
      def selected(json: Json): Json = onClickHouse(json.mapObject(_.remove("database")),
        clickhouse(db.server.uri.toString, db.name, db.server.user, db.server.passwordFile.map(file => "passwordFile" -> Json.fromString(file.toString)).toVector*))
      def adoptions: IO[List[(EmbeddingManifest, ManifestSource)]] = ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use { engine =>
        engine.createTables(Nil) *> engine.read(new ClickHouseManifestLedger(HaystackStorage.IndexNamespace).history(_, ManifestLedger.MaxHistory)).map(_.map(adoption => adoption.manifest -> adoption.source))
      }
      // A second engine over the database, as another process has one: the server it overtakes has no unit open
      // while it waits for its embedding service.
      def adopt(manifest: EmbeddingManifest): IO[Unit] = ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use { engine =>
        new ClickHouseManifestLedger(HaystackStorage.IndexNamespace).units(engine).unit(_.adopt(manifest, ManifestSource.Reported, java.time.Instant.now())).void
      }
      // Another build's start on the store: the layout's row holds a number this binary does not know.
      def carryAway: IO[Unit] = ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).use { engine =>
        engine.write(_.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, (HaystackKinds.LayoutVersion + 1).toString, Columns.empty)))
      }
      val carriedAway: String = "unknown database migration"
      // The layout and lexical rule binding are `migrate`'s, written before a start asks its embedding service.
      private val LayoutKinds = Set("retrieval.layout", "retrieval.lex-rule")
      // The rows of the index's other kinds in the store's control table, whatever version: a store without items has
      // none before a first page committed, and none after one that was refused.
      def opened: IO[List[String]] = IO.blocking(db.rows(
        s"SELECT concat(kind, ' ', key) AS line FROM control WHERE kind IN (${ponygirls.retrieval.clickhouse.ClickHouseRetrieval.Kinds.filterNot(LayoutKinds).map("'" + _ + "'").mkString(", ")}) ORDER BY kind, key, seq").map(_.text("line")).toList)
      val lexicalSaid: List[String] = Nil
      val modelsViewSaid: List[String] = List("haystack: " + Main.ModelsViewAbsent)
      val modelsViewUnasked: (Int, String) = (404, "not-found")
      val readings: IO[Option[(Int, Map[String, Long])]] = IO.pure(None)
    }
  }
}
