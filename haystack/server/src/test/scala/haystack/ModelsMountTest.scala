package haystack

import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import haystack.application.{TestItems, TestQueries}
import haystack.auth.{AccountService, Auth, RequestHeaders}
import haystack.http.{Http, LiveHub, Wire}
import haystack.retrieval.HaystackRetrieval
import haystack.storage.{ContractSuite, ModelMeasurements, PostgresStorageAdapter, StoreUnderTest}
import haystack.storage.TestSupport.*
import haystack.storage.postgres.PostgresStorage
import io.circe.Json
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import org.http4s.{Header, Method, Request, Response, Status, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountJson, IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.retrieval.*
import ponygirls.runtime.RuntimeFailure
import ponygirls.wire.Ueba
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The Models view of a server from its embedding client to its answers, on PostgreSQL, the store that keeps the
  * models' readings: the start in the order of `Main.serveOwned` (as `EmbeddingStartContract` composes it), the
  * recording drawn before the binding, the binding's one client with the recorder, [[ServingModels]] over the
  * storage's measurements, the production retrieval and worker, and the production routes with the plane. The
  * embedding service is [[ControlledEmbedding]].
  *
  * The loop is `ServingModels`' own, under a wall clock and a sleep that a case moves ([[Time]]): no case waits for a
  * minute, and a case that needs a written minute moves the clock to the boundary and reads the answer until the
  * minute is in it. `ModelReadingsWriterTest` (`shared/model-http`) holds the loop's production values; a server's
  * clock and sleep are `Main`'s, which `EmbeddingMain` and the browser suite run. */
final class PostgresModelsMountTest extends ContractSuite {
  import ControlledEmbedding.manifest
  import haystack.auth.AuthFixtures.{AlicePassword, BotToken, imperative, passwordConfig, signIn, write}
  import haystack.auth.MainFixtures.{set, valid}
  override val munitTimeout = 120.seconds
  private def check(name: String)(body: World => IO[Unit])(implicit location: munit.Location): Unit = test(name)(run(world.use(body)))

  private val indexing = IndexingPolicy.defaults
  private val First = manifest("revision-1", 3)
  private val Revised = manifest("revision-2", 3)
  /** Where a case's clock stands at its start, twenty seconds into a minute, and the boundaries after it. */
  private val Started = Instant.parse("2026-12-05T12:00:20Z")
  private val Minute = Instant.parse("2026-12-05T12:00:00Z")
  private val Boundary = Instant.parse("2026-12-05T12:01:00Z")
  private val NextBoundary = Instant.parse("2026-12-05T12:02:00Z")
  /** The place of a minute among the sixty points of the hour's history when the answer's time is the boundary after it. */
  private val LastWritten = 58
  private val Unwatched = EmbeddingStart.Timing(1.hour, 5.seconds)
  /** A watch short enough for a case to wait for. */
  private val Watched = EmbeddingStart.Timing(25.millis, 5.seconds)
  private val Summary = ModelsPlane.Root
  private val Hour = ModelsPlane.Root + "/history/1h"
  private val MinutesTable = "pony_retrieval_model_minutes"
  private val Host = "ts.test:8445"
  private val SessionCookie = "__Host-haystack="
  /** The route of a handler that cannot wait, which either credential reads. */
  private val Whoami = "/api/v1/whoami"

  private final case class Answer(path: String, response: Response[IO]) {
    export response.{status, headers}
    def model: IO[Json] = response.body.compile.to(Array).map { bytes =>
      assertEquals(headers.headers.filter(_.name == CIString("Content-Type")).map(_.value), List(Ueba.MediaType))
      ModelsWire.decodeResponse(path, status.code, bytes).fold(throw _, identity)
    }
  }

  /** A wall clock and a sleep that the case moves: a sleeper wakes when the clock has reached its time, and not
    * before; one that is cancelled is no sleeper any more. */
  private final class Time(state: Ref[IO, (Instant, List[(Instant, Deferred[IO, Unit])])]) {
    val clock: IO[Instant] = state.get.map(_._1)
    def sleep(duration: FiniteDuration): IO[Unit] = Deferred[IO, Unit].flatMap { woken =>
      state.modify { (now, waiting) =>
        val at = now.plusNanos(duration.toNanos)
        if (at.isAfter(now)) ((now, (at, woken) :: waiting), woken.get.onCancel(state.update((now, waiting) => (now, waiting.filterNot(_._2 eq woken))))) else ((now, waiting), IO.unit)
      }.flatten
    }
    def advance(to: Instant): IO[Unit] = state.modify { (_, waiting) => val (due, later) = waiting.partition(!_._1.isAfter(to)); ((to, later), due.traverse_(_._2.complete(()))) }.flatten
    /** How many sleep: a server's loop is its one sleeper, while it waits for its minute boundary. */
    def sleepers: IO[Int] = state.get.map(_._2.size)
  }

  /** What a case has: a directory for its files, a controlled embedding service, an empty database, the accounts'
    * configuration as the routes read it, and its time. */
  private final class World(val dir: Path, val service: ControlledEmbedding, val store: PostgresStorageAdapter.Store, val auth: AtomicReference[Auth], val time: Time)
  /** The adapter's store as what it is: the measurements are the PostgreSQL storage's own. */
  private def postgres(store: StoreUnderTest): PostgresStorageAdapter.Store = store match {
    case own: PostgresStorageAdapter.Store => own
    case other => fail("the PostgreSQL adapter gave a store of " + other.getClass.getName)
  }
  private def world: Resource[IO, World] = for {
    dir <- Resource.make(IO.blocking(Files.createTempDirectory("haystack-models-mount-"))) { dir => IO.blocking {
      val paths = Files.walk(dir); try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)) finally paths.close()
    } }
    service <- Resource.fromAutoCloseable(IO(new ControlledEmbedding))
    store <- PostgresStorageAdapter.store.map(postgres)
    auth <- Resource.eval(IO.blocking(new AtomicReference(Auth.load(passwordConfig(dir)))))
    time <- Resource.eval(Ref.of[IO, (Instant, List[(Instant, Deferred[IO, Unit])])]((Started, Nil)).map(new Time(_)))
  } yield new World(dir, service, store, auth, time)

  private val files = new AtomicInteger
  /** The section `retrieval` of a complete configuration file, as `Config.load` reads it: with `block` as its
    * embedding block, or lexical-only. */
  private def configured(world: World, block: Option[Json]): RetrievalConfig = {
    val path = world.dir.resolve(s"service-${files.incrementAndGet()}.json")
    Files.writeString(path, set(valid(world.dir), "retrieval/embedding", block.getOrElse(Json.Null)).noSpaces)
    Config.load(path).retrieval
  }
  /** A block of the reported kind that reaches the case's service. */
  private def reported(world: World): RetrievalConfig = configured(world, Some(Json.obj("operationUrl" -> Json.fromString(world.service.operationUrl),
    "manifestUrl" -> Json.fromString(world.service.manifestUrl), "credentialFile" -> Json.fromString(write(world.dir, "embedding.credential", "")), "deadlineMs" -> Json.fromInt(5000),
    "maxResponseBytes" -> Json.fromInt(1048576), "maxBatch" -> Json.fromInt(16), "maxInputBytes" -> Json.fromInt(8192), "maxRequestBytes" -> Json.fromInt(1048576))))

  /** The storage's measurements with what a case puts around the reads of the view: `reads` counts each read of the
    * readings and of the ledger, and `before` runs before each read of the readings. */
  private final class Observed(inner: ModelMeasurements, reads: AtomicInteger, before: IO[Unit]) extends ModelMeasurements {
    val readings: ModelReadingsStore = new ModelReadingsStore {
      def unit[A](work: ModelReadings => A): IO[A] = inner.readings.unit(work)
      def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = IO(reads.incrementAndGet()) *> before *> inner.readings.read(deadline)(work)
      def failureCode(error: Throwable): Option[String] = inner.readings.failureCode(error)
    }
    def recording: ModelReadingsStore = inner.recording
    val adoptions: AdoptionHistory = new AdoptionHistory {
      def last(limit: Int): IO[List[AdoptedManifest]] = IO(reads.incrementAndGet()) *> inner.adoptions.last(limit)
    }
    def probe(clock: IO[Instant]): IndexProbe = inner.probe(clock)
  }

  /** A serving process over the case's store: what its start decided, its storage, its binding, its retrieval, the
    * composition of its Models view, and its routes as a signed-in user, a token and nobody ask them. */
  private final class Server(val start: Option[EmbeddingStart], val storage: PostgresStorage, val embedding: Option[ServingEmbedding], val retrieval: HaystackRetrieval,
      val models: ServingModels, http: Http, accounts: AccountService, session: String, val reads: AtomicInteger) {
    /** One poll of the production worker. */
    def once: IO[Boolean] = retrieval.worker(_ => IO.unit).getOrElse(fail("the server has no worker")).once
    def commit(key: String, title: String): IO[Unit] = committed(Alice, key, title)
    def committed(by: haystack.domain.Principal, key: String, title: String): IO[Unit] = storage.items.commit(op(key, document = doc(title)), by, Now).void
    /** The worker until no job is due: how many jobs it had. */
    def drained: IO[Int] = once.flatMap(worked => if (worked) drained.map(_ + 1) else IO.pure(0))
    /** The account's own choice of whether what it wrote is indexed, as its account plane sets it. */
    def choose(of: haystack.domain.Principal, choice: IndexingChoice): IO[Unit] = storage.accounts.transaction { accounts =>
      accounts.indexing(IndexingService.Haystack, indexing).setChoice(of.userId, choice)
      ()
    }
    def search(text: String): IO[RetrievalPage] = TestQueries(retrieval).search(text, RetrievalMode.Semantic, Some("p"), false, 0, 20)
    private def asked(method: Method, target: String, credential: Option[Header.Raw]): IO[Answer] = WebSocketBuilder2[IO].flatMap { ws =>
      val uri = Uri.unsafeFromString(target)
      val headers = List(Header.Raw(CIString("Host"), Host), Header.Raw(CIString("Accept"), Ueba.MediaType)) ++ credential
      http.routes(ws).orNotFound(headers.foldLeft(Request[IO](method, uri))((request, header) => request.putHeaders(header)))
        .map(response => Answer(uri.path.renderString, response))
    }
    private val cookie = Header.Raw(CIString("Cookie"), SessionCookie + session)
    /** The dashboard's request: a `GET` with the session's cookie and `Accept`, and nothing else. */
    def signedIn(target: String): IO[Answer] = asked(Method.GET, target, Some(cookie))
    def posted(target: String): IO[Answer] = asked(Method.POST, target, Some(cookie))
    def token(target: String): IO[Answer] = bearer(BotToken, target)
    /** A request with the bearer token `secret` and no cookie. */
    def bearer(secret: String, target: String): IO[Answer] = asked(Method.GET, target, Some(Header.Raw(CIString("Authorization"), "Bearer " + secret)))
    /** A token the signed-in user issues for themselves, as the account page issues one: its secret. */
    def issued: IO[String] = accounts.resolve(RequestHeaders(Host, cookie = Vector(SessionCookie + session)))
      .flatMap(owner => accounts.issue(owner, "terminal", Vector("api"), Vector(AccountJson.actor("alice")))).map(_.secret)
    /** A request with the session's cookie under a value that no session has: a well-formed secret, the session's own
      * with its first character changed. */
    def forged(target: String): IO[Answer] =
      asked(Method.GET, target, Some(Header.Raw(CIString("Cookie"), SessionCookie + (if (session.head == 'A') 'B' else 'A') + session.tail)))
    def signedOut(target: String): IO[Answer] = asked(Method.GET, target, None)
    /** An answer of the view to the signed-in user. */
    def answer(target: String): IO[Json] = signedIn(target).flatMap(response => response.model.map { body =>
      assertEquals(response.status, Status.Ok, body.noSpaces)
      body
    })
  }
  /** A start of a server with the configuration `config` over the case's store, in the order of `Main.serveOwned`,
    * and the server until the resource ends, its loop beside it where it has one. `before` runs before each read of
    * the readings that the view makes. */
  private def serving(world: World, config: RetrievalConfig, timing: EmbeddingStart.Timing, before: IO[Unit]): Resource[IO, Server] = for {
    stated <- Resource.pure[IO, PostgresStorage](world.store.serving(config.policy, Main.stated(config), indexing))
    _ <- Resource.eval(stated.migrate(Activity))
    start <- EmbeddingStart(config, stated.saved, timing, world.time.clock, _ => IO.unit, HttpEmbeddingService.declared)
    storage = world.store.serving(config.policy, start.map(_.profile), indexing)
    accounts = new AccountService(ponygirls.auth.UnitsOpen.counted(storage.accounts), () => world.auth.get, imperative, indexing)
    _ <- Resource.eval(accounts.install(world.auth.get))
    _ <- Resource.eval(storage.openIndex(start.fold[ManifestLedger => Unit](_ => ())(_.record)).flatMap(projection => start.traverse_(_.opened) *> projection))
    recording <- Resource.eval(start.traverse(_ => ModelsRecording.draw))
    embedding <- start.traverse(_.bound(recording.fold(EmbeddingTelemetry.noop)(_.recorder.embedding)))
    reads = new AtomicInteger
    models = new ServingModels(new Observed(storage, reads, before), (start, embedding, recording).mapN((decided, served, drawn) => new MeasuredEmbedding(served.binding, decided.adopted, drawn)),
      world.time.clock, world.time.sleep, _ => IO.unit)
    retrieval = new HaystackRetrieval(config.policy, start.map(_.profile), storage.index, storage.background, embedding.map(_.client), config.batchSize)
    hub <- Resource.eval(LiveHub.create)
    http = TestQueries(retrieval).http(() => world.auth.get, TestItems(storage.items), hub, None, accounts, Some(models))
    signed <- Resource.eval(signIn(accounts, "alice", AlicePassword, None))
    // As `Main` runs it beside its other loops: started once the server is composed, cancelled before its store closes.
    _ <- Resource.make(models.loop.getOrElse(IO.never).start)(_.cancel)
  } yield new Server(start, storage, embedding, retrieval, models, http, accounts, signed.session.secret, reads)
  private def serving(world: World, config: RetrievalConfig): Resource[IO, Server] = serving(world, config, Unwatched, IO.unit)

  private def eventually(what: String)(holds: IO[Boolean]): IO[Unit] = {
    def poll: IO[Unit] = holds.flatMap(reached => if (reached) IO.unit else IO.sleep(10.millis) *> poll)
    poll.timeoutTo(60.seconds, IO.raiseError(new AssertionError(s"not reached: $what")))
  }
  private def member(json: Json, path: String*): Json = path.foldLeft(json)((at, name) => at.hcursor.downField(name).focus.getOrElse(fail(s"the answer has no ${path.mkString(".")}: ${json.noSpaces}")))
  /** How many minutes of each of the sixty points of the hour a process recorded. */
  private def covered(history: Json): List[Int] = member(history, "covered").as[List[Int]].fold(throw _, identity)
  /** The loop has done what it does at its start, or after a pass, and waits for its next boundary. */
  private def waiting(time: Time): IO[Unit] = eventually("the loop waits for its boundary")(time.sleepers.map(_ == 1))
  /** The clock passes `boundary` while the loop waits for it, and the loop's write of the minute before it is in the
    * hour's history: the answer. */
  private def written(world: World, server: Server, boundary: Instant): IO[Json] =
    waiting(world.time) *> world.time.advance(boundary) *> eventually("the minute before " + boundary)(server.answer(Hour).map(covered(_)(LastWritten) == 1)) *> server.answer(Hour)
  /** The entry of the embedding role's `purpose` in a history; none when the range has no reading of it. */
  private def entry(history: Json, purpose: String): Option[Json] =
    member(history, "calls").asArray.getOrElse(fail("calls is no array")).find(entry => member(entry, "role") == Json.fromString("embedding") && member(entry, "purpose") == Json.fromString(purpose))
  private def number(json: Json, path: String*): Long = member(json, path*).as[Long].fold(throw _, identity)
  /** The status of a refusal, its code as the routes of Haystack write a failure, and its `Cache-Control` headers. */
  private def refusal(response: Answer): IO[(Status, String, List[String])] = response.model.map { body =>
    if (response.status.isSuccess) fail(s"expected a refusal, answered ${response.status.code}: ${body.noSpaces.take(200)}")
    (response.status, Wire.decode(api.Failure.codecJson, body).code, response.headers.headers.filter(_.name == CIString("Cache-Control")).map(_.value))
  }
  private val NoStore = List("no-store")
  /** A refusal that does not renew the session: a refusal is no answer of the view. */
  private def unrenewed(response: Answer): IO[(Status, String, List[String])] = {
    assertEquals(response.headers.get(CIString("Set-Cookie")).map(_.head.value), None, "a refusal sets no cookie")
    refusal(response)
  }
  /** The index as a summary gives it: the minute of the reading, the records the index is to hold, those embedded,
    * waiting and returned by a failed attempt; none while no reading is stored. */
  private def index(summary: Json): Option[(String, Long, Long, Long, Long)] = Option.unless(member(summary, "index").isNull)(
    (member(summary, "index", "minute").asString.getOrElse(fail("the index has no minute")), number(summary, "index", "sources"), number(summary, "index", "embedded"), number(summary, "index", "pending"), number(summary, "index", "failed")))
  private def minutes(world: World): IO[Long] = world.store.sql { c =>
    Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery(s"SELECT count(*) FROM $MinutesTable")) { rows => rows.next(); rows.getLong(1) })
  }

  check("an embedding call of the worker and one of a query are counted by the recorder the client was given, the loop writes them as the minute that ended when the clock passes its boundary, and the routes answer them to the signed-in user: one completed call of each purpose with its texts, in that minute and in no other; the summary names the bound manifest, verified, and its adoption as the ledger holds it") { world =>
    world.service.serve(First)
    serving(world, reported(world)).use { server => for {
      adopted <- world.store.adoptions.map(_.headOption)
      _ = assertEquals(server.start.map(_.adopted), adopted, "the adoption the loop writes under is the ledger's")
      _ = assertEquals(server.models.loop.nonEmpty, true)
      _ <- server.commit("p:harbour", "harbour notes")
      worked <- server.once; _ = assertEquals(worked, true)
      page <- server.search("harbour"); _ = assertEquals(page.hits.map(_.id), List("p:harbour"))
      before <- server.answer(Hour)
      _ = assertEquals((covered(before).sum, member(before, "calls")), (0, Json.arr()), "nothing is written before the boundary")
      history <- written(world, server, Boundary)
      _ = assertEquals(covered(history), List.fill(LastWritten)(0) ++ List(1, 0))
      _ = assertEquals((member(history, "from"), member(history, "until"), member(history, "stepSeconds")),
        (Json.fromString("2026-12-05T11:02:00Z"), Json.fromString("2026-12-05T12:02:00Z"), Json.fromInt(60)))
      documents = entry(history, "documents").getOrElse(fail("no entry of the documents: " + history.noSpaces))
      queries = entry(history, "queries").getOrElse(fail("no entry of the queries: " + history.noSpaces))
      // The item's title and its description are a chunk each, sent in one request; a query is one text.
      _ = assertEquals((number(documents, "range", "completed"), number(documents, "range", "texts"), number(documents, "range", "cancelled"), member(documents, "range", "failed")), (1L, 2L, 0L, Json.obj()))
      _ = assertEquals((number(queries, "range", "completed"), number(queries, "range", "texts"), number(queries, "range", "cancelled"), member(queries, "range", "failed")), (1L, 1L, 0L, Json.obj()))
      _ = assertEquals(member(documents, "completed").as[List[Option[Long]]].fold(throw _, identity), List.fill(LastWritten)(None) ++ List(Some(1L), None))
      summary <- server.answer(Summary)
      _ = assertEquals((member(summary, "embedding", "manifest", "id"), member(summary, "embedding", "source"), member(summary, "embedding", "identity", "state"), member(summary, "embedding", "adopted", "id")),
        (Json.fromString(First.id), Json.fromString("reported"), Json.fromString("verified"), Json.fromString(First.id)))
      _ = assertEquals(member(summary, "embedding").hcursor.keys.map(_.toSet), Some(Set("manifest", "source", "identity", "adopted", "earlier")), "Haystack never says that it is rebuilding")
      _ = assertEquals(summary.hcursor.keys.map(_.toSet), Some(Set("version", "at", "embedding", "index")), "Haystack has no annotation model")
      // The loop asked the index at the boundary: the one record, embedded, read in the minute that ended.
      _ = assertEquals(index(summary), Some((Minute.toString, 1L, 1L, 0L, 0L)))
      _ = assertEquals(member(history, "index", "embedded").as[List[Option[Long]]].fold(throw _, identity), List.fill(LastWritten)(None) ++ List(Some(1L), None))
    } yield () }
  }

  check("the index as the view counts it: the records it is to hold are those whose creator and last author allow indexing, and embedded are those the worker published; after a restart under another manifest the summary names the earlier one with what the index held under it and the minute of that reading, and has no index of its own until the restarted server's loop has written its first minute; then the index is that server's reading, in which every such record waits under the new manifest, which the index never held") { world =>
    world.service.serve(First)
    val config = reported(world)
    for {
      _ <- serving(world, config).use { server => for {
        _ <- server.commit("p:harbour", "harbour notes") *> server.committed(Bot, "p:meadow", "meadow notes") *> server.commit("p:orchard", "orchard notes")
        _ <- server.choose(Bot, IndexingChoice.Disable)
        // The record of the account that refuses is never claimed: the worker has the two others.
        jobs <- server.drained; _ = assertEquals(jobs, 2)
        _ <- written(world, server, Boundary)
        summary <- server.answer(Summary)
        _ = assertEquals(index(summary), Some((Minute.toString, 2L, 2L, 0L, 0L)), "the third record is in none of the four numbers")
        _ = assertEquals(member(summary, "embedding", "earlier"), Json.arr())
      } yield () }
      left <- minutes(world)
      _ = world.service.serve(Revised)
      _ <- serving(world, config).use { server => for {
        _ = assertEquals(server.start.map(_.adoption), Some(Adoption.Adopted(Revised, Some(First))))
        // The loop has done what it does at its start and waits for its first boundary: it has written no minute.
        _ <- waiting(world.time)
        rows <- minutes(world); _ = assertEquals(rows, left, "the restarted server has written nothing yet")
        summary <- server.answer(Summary)
        // The earlier server's reading is within the hour, and it is of the earlier adoption: it is no index of this server.
        _ = assertEquals(index(summary), None, "no reading of the index under the adoption this server is bound under")
        earlier = member(summary, "embedding", "earlier").asArray.getOrElse(fail("earlier is no array"))
        _ = assertEquals(earlier.map(entry => (member(entry, "manifest", "id"), member(entry, "from"), member(entry, "until"), entry.hcursor.downField("embedded").focus, entry.hcursor.downField("at").focus)),
          Vector((Json.fromString(First.id), Json.fromString(Started.toString), Json.fromString(Boundary.toString), Some(Json.fromInt(2)), Some(Json.fromString(Minute.toString)))))
        _ = assertEquals((member(summary, "embedding", "manifest", "id"), member(summary, "embedding", "adopted", "id")), (Json.fromString(Revised.id), Json.fromString(Revised.id)))
        // The first server's stop wrote its part of the minute too: the index of that minute is this server's reading,
        // written by its loop under the key the plane was given.
        _ <- world.time.advance(NextBoundary)
        _ <- eventually("the index read under the new manifest")(server.answer(Summary).map(index(_).nonEmpty))
        again <- server.answer(Summary)
        _ = assertEquals(index(again), Some((Boundary.toString, 2L, 0L, 2L, 0L)), "what is embedded again after a change of manifest is seen in the counts")
        _ = assertEquals(member(again, "embedding", "earlier").asArray.map(_.map(entry => (member(entry, "manifest", "id"), entry.hcursor.downField("embedded").focus))),
          Some(Vector((Json.fromString(First.id), Some(Json.fromInt(2))))), "the earlier model keeps what the index held under it")
      } yield () }
    } yield ()
  }

  check("a request without a credential is refused unauthorized before anything is read: the database sees no statement and the view's reads are not made; a bearer token is refused unauthorized after its own lookup, the view's reads not made; so are a token the signed-in user issued, which another route admits, offered without a cookie, and the session's cookie under a forged value; each with the one no-store") { world =>
    world.service.serve(First)
    PostgresStorageAdapter.counted.use { (counted, counts) =>
      val own = new World(world.dir, world.service, postgres(counted), world.auth, world.time)
      serving(own, reported(own)).use { server => for {
        // The loop has done what it does at its start: nothing of the server moves.
        _ <- waiting(own.time)
        before <- counts
        nobody <- List(Summary, Hour, ModelsPlane.Root + "/history/7d", "/api/models/other").traverse(server.signedOut(_).flatMap(refusal))
        _ = assertEquals(nobody.distinct, List((Status.Unauthorized, "unauthorized", NoStore)))
        after <- counts
        _ = assertEquals((after, server.reads.get), (before, 0), "nothing reached the store")
        agent <- List(Summary, Hour).traverse(server.token(_).flatMap(refusal))
        _ = assertEquals(agent.distinct, List((Status.Unauthorized, "unauthorized", NoStore)))
        _ = assertEquals(server.reads.get, 0, "a token read nothing of the readings or the ledger")
        // Two more that are no signed-in browser: a token the user issued for themselves, and the session's cookie
        // under a value that no session has.
        secret <- server.issued
        admitted <- server.bearer(secret, Whoami)
        _ = assertEquals(admitted.status, Status.Ok, "the issued token authenticates: a route that reads either credential admits it")
        issued <- List(Summary, Hour).traverse(server.bearer(secret, _).flatMap(refusal))
        _ = assertEquals(issued.distinct, List((Status.Unauthorized, "unauthorized", NoStore)), "an issued token without a cookie")
        forged <- List(Summary, Hour).traverse(server.forged(_).flatMap(refusal))
        _ = assertEquals(forged.distinct, List((Status.Unauthorized, "unauthorized", NoStore)), "the session's cookie under a forged value")
        _ = assertEquals(server.reads.get, 0, "neither read the readings or the ledger")
        allowed <- server.signedIn(Summary)
        _ = assertEquals((allowed.status, allowed.headers.headers.filter(_.name == CIString("Cache-Control")).map(_.value), allowed.headers.get(CIString("Set-Cookie")).nonEmpty, server.reads.get > 0),
          (Status.Ok, NoStore, true, true), "the signed-in user is answered, and the session's cookie is renewed as on every route")
      } yield () }
    }
  }

  check("under /api/models/ the signed-in user is told Haystack's own refusals: another path and another method are no operation, a query string is the envelope's fault, a store that fails and an answer that fails otherwise are unavailable; each with the one no-store, and none of the plane's renews the session") { world =>
    world.service.serve(First)
    val failing = new AtomicReference(Option.empty[Throwable])
    serving(world, reported(world), Unwatched, IO.defer(failing.get.fold(IO.unit)(IO.raiseError))).use { server => for {
      unknown <- List(server.signedIn("/api/models/v2"), server.signedIn(ModelsPlane.Root + "/history/2h"), server.signedIn(ModelsPlane.Root + "/"), server.posted(Summary)).traverse(_.flatMap(unrenewed))
      _ = assertEquals(unknown.distinct, List((Status.NotFound, "not-found", NoStore)))
      query <- server.signedIn(Summary + "?range=1h").flatMap(refusal)
      _ = assertEquals(query, (Status.BadRequest, "bad-envelope", NoStore))
      _ = failing.set(Some(RuntimeFailure("admission-timeout")))
      store <- List(Summary, Hour).traverse(server.signedIn(_).flatMap(unrenewed))
      _ = assertEquals(store.distinct, List((Status.ServiceUnavailable, "unavailable", NoStore)))
      _ = failing.set(Some(new IllegalStateException("retrieval invariant: a row of the case")))
      other <- List(Summary, Hour).traverse(server.signedIn(_).flatMap(unrenewed))
      _ = assertEquals(other.distinct, List((Status.ServiceUnavailable, "unavailable", NoStore)))
    } yield () }
  }

  check("a caller whose account is gone when the readings have been read is refused unauthorized, whatever was read") { world =>
    world.service.serve(First)
    val gone = IO.blocking { val config = passwordConfig(world.dir); world.auth.set(Auth.load(config.copy(users = Vector(config.users(1))))) }
    serving(world, reported(world), Unwatched, gone).use { server => for {
      revoked <- server.signedIn(Hour)
      refused <- refusal(revoked)
      _ = assertEquals((refused, revoked.headers.get(CIString("Set-Cookie")).isEmpty, server.reads.get > 0), ((Status.Unauthorized, "unauthorized", NoStore), true, true))
    } yield () }
  }

  check("a caller whose account is gone when a read of the readings has failed is refused unauthorized, and is not told that the store was away") { world =>
    world.service.serve(First)
    val gone = IO.blocking { val config = passwordConfig(world.dir); world.auth.set(Auth.load(config.copy(users = Vector(config.users(1))))) }
    serving(world, reported(world), Unwatched, gone *> IO.raiseError(RuntimeFailure("admission-timeout"))).use { server => for {
      answers <- List(Summary, Hour).traverse(server.signedIn(_).flatMap(unrenewed))
      _ = assertEquals((answers.distinct, server.reads.get > 0), (List((Status.Unauthorized, "unauthorized", NoStore)), true))
    } yield () }
  }

  check("while the embedding service reports another manifest the summary says that the binding holds, with the reported manifest beside the bound one, and a query refused by the hold is a failed call under model-identity in the minute's history") { world =>
    world.service.serve(First)
    serving(world, reported(world), Watched, IO.unit).use { server => for {
      _ = world.service.serve(Revised)
      _ <- eventually("the binding holds")(server.embedding.traverse(_.binding.state).map(_.exists { case IdentityState.Changed(_, _) => true; case _ => false }))
      summary <- server.answer(Summary)
      _ = assertEquals((member(summary, "embedding", "identity", "state"), member(summary, "embedding", "identity", "reported", "id"), member(summary, "embedding", "manifest", "id")),
        (Json.fromString("changed"), Json.fromString(Revised.id), Json.fromString(First.id)))
      held <- server.search("harbour").attempt
      _ = assert(held.left.exists { case refused: RetrievalError => refused.code == "unavailable"; case _ => false }, held.toString)
      history <- written(world, server, Boundary)
      queries = entry(history, "queries").getOrElse(fail("no entry of the queries: " + history.noSpaces))
      _ = assertEquals((number(queries, "range", "completed"), member(queries, "range", "failed")), (0L, Json.obj("model-identity" -> Json.fromInt(1))))
    } yield () }
  }

  check("a lexical-only server has no loop and writes no reading; its routes answer the signed-in user that no embedding is configured, with no index and an hour in which nothing was recorded") { world =>
    serving(world, configured(world, None)).use { server => for {
      _ = assertEquals((server.start.isEmpty, server.models.loop.isEmpty), (true, true))
      _ <- server.commit("p:harbour", "harbour notes")
      _ <- world.time.advance(Boundary) *> world.time.advance(NextBoundary)
      summary <- server.answer(Summary)
      _ = assertEquals((member(summary, "embedding"), member(summary, "index")), (Json.Null, Json.Null))
      history <- server.answer(Hour)
      _ = assertEquals((covered(history).sum, member(history, "calls")), (0, Json.arr()))
      rows <- minutes(world); _ = assertEquals(rows, 0L)
    } yield () }
  }

  check("a server without the embedding block reads nothing of what a server with the block wrote before it: the minute stays in the store, and neither its history of the hour and of the day that hold that minute nor its summary answer anything of it or read the store") { world =>
    world.service.serve(First)
    for {
      _ <- serving(world, reported(world)).use { server => for {
        _ <- server.commit("p:harbour", "harbour notes")
        worked <- server.once; _ = assertEquals(worked, true)
        _ <- server.search("harbour")
        history <- written(world, server, Boundary)
        _ = assertEquals((covered(history), entry(history, "documents").nonEmpty, entry(history, "queries").nonEmpty), (List.fill(LastWritten)(0) ++ List(1, 0), true, true))
      } yield () }
      rows <- minutes(world); _ = assert(rows > 0L, "the earlier server's minute is in the store")
      _ <- serving(world, configured(world, None)).use { server => for {
        _ = assertEquals((server.start.isEmpty, server.models.loop.isEmpty), (true, true))
        // The clock stands where the earlier server left it: the minute it wrote is in the hour and in the day asked for.
        summary <- server.answer(Summary)
        _ = assertEquals((member(summary, "at"), member(summary, "embedding"), member(summary, "index")), (Json.fromString(Boundary.toString), Json.Null, Json.Null))
        answers <- List(Hour, ModelsPlane.Root + "/history/24h").traverse(server.answer)
        _ = assertEquals(answers.map(history => (covered(history).sum, member(history, "calls"))), List((0, Json.arr()), (0, Json.arr())), "nothing of the earlier server's minute is answered")
        _ = assertEquals(server.reads.get, 0, "the readings and the ledger were not read")
      } yield () }
      kept <- minutes(world); _ = assertEquals(kept, rows, "the rows stay as they are until a server with the block expires them")
    } yield ()
  }
}
