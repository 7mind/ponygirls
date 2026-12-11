package haystack

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import haystack.auth.{AuthFixtures, MainFixtures}
import haystack.http.Wire
import haystack.retrieval.ProjectionPolicy
import haystack.storage.{HaystackStorage, TestSupport}
import haystack.storage.clickhouse.ClickHouseStorage
import haystack.storage.postgres.PostgresStorage
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.Path
import java.time.Duration as JavaDuration
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, OwnedServer, TestDatabase}
import scala.concurrent.duration.*
import scala.util.Using

/** The server as `Main` runs it, in a child JVM as deployed, on a store whose index refuses what start-up projects: the
  * line a start ends with, and the way out an operator has, a corpus policy of another name. The store is one that a
  * server before the correction of the projection left: the index holds an item's chunks in the order of its request,
  * under the version start-up projects in the order of the stored text. It is arranged through the storage's ports,
  * and `Main` reaches it by a configuration file, on PostgreSQL and on ClickHouse. What the storages do at a commit
  * and at start-up is `StorageContract`, on three stores. */
abstract class RefusedProjectionStart(label: String) extends munit.FunSuite {
  import AuthFixtures.*
  import MainFixtures.*
  override val munitTimeout = 120.seconds
  /** A command that ends by itself does so within seconds; the bound only stops a hung child. */
  private val ExitBound = 30.seconds
  /** A server is ready well within this; the bound only ends a case whose server never is. */
  private val ServingBound = 60.seconds
  /** What is not the service's on the stderr of a child that came to serve. */
  private val Serving = KnownJvmNotices ++ BoundListenerNotices
  private val Refused = "haystack failure stage=projection code=conflict error=RetrievalError message=\"conflict\""

  /** A store of the case's own, which `Main` reaches by a configuration and the case through the storage's ports. */
  protected trait Held {
    /** `json` as a configuration that selects this store. */
    def selected(json: Json): Json
    def lexicalOutput: String
    /** The storage of the store as a server with this corpus policy and no embedding endpoint opens it. */
    def storage(policy: ProjectionPolicy): Resource[IO, HaystackStorage]
  }
  protected def held: Resource[IO, Held]

  private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  /** The sources a lexical query of the configured API token finds, each with what its hit names. */
  private def retrieved(port: Int, text: String): (Int, List[(String, Int, String, String, String)]) = {
    val body = Wire.encode(api.RetrieveRequest.codecJson, api.RetrieveRequest(text, api.RetrievalMode.Lexical, None, false, 0, 10))
    val request = HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/retrieve")).timeout(JavaDuration.ofSeconds(30))
      .header("Content-Type", "application/json").header("Authorization", "Bearer " + AliceToken).POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofString())
    val sources = if (answer.statusCode != 200) Nil else Wire.decode(api.RetrieveResult.codecJson, io.circe.parser.parse(answer.body).fold(throw _, identity)).sources
    answer.statusCode -> sources.map(source => (source.key, source.revision, source.pointer, source.text, source.policy))
  }
  /** `serve` from `path` until it is ready, `body` against it, then SIGTERM: it ends with exit 0 and no line of its own. */
  private def serving[A](dir: Path, path: Path)(body: => A): A = {
    val server = start(dir, Vector.empty, "serve", path.toString)
    try {
      val deadline = System.nanoTime() + ServingBound.toNanos
      while (!server.output.linesIterator.contains("haystack: ready")) {
        if (!server.alive) fail("the server ended before it was ready: " + server.errors.mkString(" | "))
        if (System.nanoTime() > deadline) fail(s"the server was not ready within $ServingBound")
        Thread.sleep(50)
      }
      val result = body
      server.terminate()
      assertEquals((server.exited(ExitBound), server.errors(Serving)), (Some(0), Nil))
      result
    } finally server.close()
  }

  test(s"serve on a store whose index holds an item's chunks in the order of its request ends in the stage projection with the index's code and exit 1, and migrate succeeds; with retrieval.policy renamed serve starts and answers every item under the new policy; after that it starts under the first name too [$label]") {
    directory { dir => held.use { store => IO.blocking {
      val files = new java.util.concurrent.atomic.AtomicInteger
      /** A complete configuration of this store whose corpus policy has the name `policy`, in a file of its own, and the
        * port it listens on: a free one at each call. */
      def configuration(policy: String): (Path, Int) = {
        val port = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
        val own = Vector("listenPort" -> Json.fromInt(port), "auth/cookieSecure" -> Json.False, "auth/allowedHosts" -> Json.arr(Json.fromString("127.0.0.1")),
          "auth/allowedOrigins" -> Json.arr(Json.fromString(s"http://127.0.0.1:$port")), "auth/insecureHttpOrigins" -> Json.arr(), "retrieval/policy" -> Json.fromString(policy))
        val path = dir.resolve(s"service-${files.incrementAndGet()}.json")
        java.nio.file.Files.writeString(path, store.selected(own.foldLeft(valid(dir)) { case (json, (member, value)) => set(json, member, value) }).noSpaces)
        path -> port
      }
      val First = "corpus-first"
      val Renamed = "corpus-renamed"
      val loaded = Config.load(configuration(First)._1)
      val (policy, other) = (loaded.retrieval.policy, Config.load(configuration(Renamed)._1).retrieval.policy)
      store.storage(policy).use { storage => for {
        _ <- storage.migrate(loaded.auth.activityProjectId) *> storage.initializeProjection
        unsorted <- IO(TestSupport.op("p:unsorted", 0, TestSupport.doc("unsorted", """{"public":{"b":"beta words","a":"alpha words"}}""")))
        _ <- storage.items.commit(unsorted, TestSupport.Alice, TestSupport.Now)
        _ <- storage.items.commit(TestSupport.op("p:sorted", 0, TestSupport.doc("sorted", """{"public":{"a":"gamma words","b":"delta words"}}""")), TestSupport.Alice, TestSupport.Now)
        item <- storage.items.current(unsorted.key).map(_.getOrElse(fail("the store lost the item")))
        // What a server before the correction left of the first item: its head under the same version, with the chunks
        // of its fields in the order of the request, b before a.
        head = policy.project(item)
        left = head.copy(chunks = head.chunks.take(2) ++ head.chunks.drop(2).reverse)
        _ = assertEquals(left.chunks.flatMap(_.provenance.pointer), List("/title", "/description", "/public/b", "/public/a"))
        _ <- storage.index.unit { view => view.purge("p:unsorted"); view.put(left) }
      } yield () }.unsafeRunSync()

      // Under the same policy the projection refuses after lexical maintenance; `migrate` projects nothing.
      assertEquals(child(dir, Vector.empty, ExitBound, "serve", configuration(First)._1.toString), (1, List(Refused), store.lexicalOutput))
      assertEquals(child(dir, Vector.empty, ExitBound, "migrate", configuration(First)._1.toString), (0, Nil, ""))
      /** A server whose corpus policy has the name `name` answers a word of each item with its hit: the key, the
        * revision, the pointer, the text and the policy, `policy`. */
      def answers(name: String, policy: ProjectionPolicy, what: String): Unit = {
        val (path, port) = configuration(name)
        serving(dir, path)(assertEquals((retrieved(port, "beta"), retrieved(port, "gamma")),
          (200 -> List(("p:unsorted", 1, "/public/b", "beta words", policy.id)), 200 -> List(("p:sorted", 1, "/public/a", "gamma words", policy.id))), what))
      }
      // Another name is another identity of the policy: every head is projected afresh, under the new version.
      answers(Renamed, other, "under the new name")
      // After that the first name is another version of every head too, and start-up refuses none.
      answers(First, policy, "under the first name again")
    } }.unsafeRunSync() }
  }
}

/** On PostgreSQL: a database of the case's own on the owned cluster. */
final class PostgresRefusedProjectionStartTest extends RefusedProjectionStart("postgres") {
  import MainFixtures.set
  protected def held: Resource[IO, Held] = TestSupport.emptyDatabaseWithConfig.map { (config, database) =>
    new Held {
      // The smallest start wait passes a healthy database without a wait line.
      def selected(json: Json): Json = Vector("database/jdbcUrl" -> Json.fromString(config.jdbcUrl), "database/user" -> Json.fromString(config.user),
        "database/passwordFile" -> Json.fromString(config.passwordFile.toString), "database/limits/startWaitMs" -> Json.fromInt(1000)).foldLeft(json) { case (json, (member, value)) => set(json, member, value) }
      val lexicalOutput = "haystack lexical rebuild: no chunks to rebuild\n"
      def storage(policy: ProjectionPolicy): Resource[IO, HaystackStorage] = Resource.pure(PostgresStorage(database, policy, None, IndexingPolicy.defaults))
    }
  }
}

/** On ClickHouse: a database of the case's own on the server the runner owns, and no section `database`. The engine
  * the case arranges the store with is closed before a server starts, as one process has one engine for a database. */
final class ClickHouseRefusedProjectionStartTest extends RefusedProjectionStart("clickhouse") {
  import MainFixtures.{clickhouse, onClickHouse}
  protected def held: Resource[IO, Held] = Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(db => IO.blocking(db.close())).map { db =>
    new Held {
      def selected(json: Json): Json = onClickHouse(json.mapObject(_.remove("database")),
        clickhouse(db.server.uri.toString, db.name, db.server.user, db.server.passwordFile.map(file => "passwordFile" -> Json.fromString(file.toString)).toVector*))
      val lexicalOutput = ""
      def storage(policy: ProjectionPolicy): Resource[IO, HaystackStorage] =
        ClickHouseEngine.resource(EngineConfig.production(db.endpoint)).map(engine => ClickHouseStorage(engine, policy, None, IndexingPolicy.defaults))
    }
  }
}
