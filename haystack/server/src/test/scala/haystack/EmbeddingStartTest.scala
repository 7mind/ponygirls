package haystack

import cats.effect.{IO, Ref, Resource}
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import haystack.application.{TestItems, TestQueries}
import haystack.auth.{AccountService, Auth}
import haystack.domain.Fault
import haystack.http.{ApiClient, Http, LiveHub, Wire}
import haystack.retrieval.HaystackRetrieval
import haystack.storage.{ComponentSpec, HaystackStorage, ImportSource, ImportState, StorageAdapter, StoreUnderTest, TransferRefusal, TransferRefused}
import haystack.storage.TestSupport.*
import io.circe.Json
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import org.http4s.{Header, Method, Request, Status, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*
import ponygirls.storage.Store
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** A server's embedding identity from its configuration to its queries, on each store a server keeps its state in:
  * the start as `Main.serveOwned` makes it (`migrate` of the storage the configuration states, [[EmbeddingStart]],
  * the storage of the decided manifest's profile, which opens its index and records the decision in one unit of work,
  * the rest of its projection, the binding), the production retrieval and worker over it, and the production routes. The configuration is a file read by `Config.load`; the embedding service is
  * [[ControlledEmbedding]], which the server reaches over HTTP as it reaches a model server. The worker is the
  * production one, asked for one poll at a time, so that a case sees the index between two jobs.
  *
  * A case that needs a binding to notice what its service reports gives the start a short watch interval through
  * [[EmbeddingStart.Timing]]; `StartupConfigTest` holds the production values. `PostgresEmbeddingMainTest` and
  * `ClickHouseEmbeddingMainTest` run the same start as `Main` composes it, in a child JVM. */
abstract class EmbeddingStartContract(choice: Store.AxisChoiceDef) extends ComponentSpec(choice, 120.seconds) {
  import ControlledEmbedding.{manifest, space}
  import haystack.auth.AuthFixtures.{BotToken, config as authConfig, imperative, write}
  import haystack.auth.MainFixtures.{set, valid}
  private def check(name: String)(body: World => IO[Unit]): Unit = caseName(name) in {
    (adapter: StorageAdapter, runtime: IORuntime) => guarded(runtime)(world(adapter, runtime).use(body))
  }

  private val indexing = IndexingPolicy.defaults
  private val First = manifest("revision-1", 3)
  private val Revised = manifest("revision-2", 3)
  private val Wider = manifest("revision-2", 4)
  /** The readings of the clocks of a case's starts, in their order. */
  private val T1 = Instant.parse("2026-12-05T10:00:00Z")
  private val T2 = Instant.parse("2026-12-05T11:00:00Z")
  private val T3 = Instant.parse("2026-12-05T12:00:00Z")
  /** No claim asks later than this: a job that is not due then is not queued at all. */
  private val EndOfTime = Instant.parse("2100-01-01T00:00:00Z")
  /** A watch that no case lives to see: what a binding learns under it, it learns at its start and from its answers. */
  private val Unwatched = EmbeddingStart.Timing(1.hour, 5.seconds)
  /** A watch short enough for a case to wait for. */
  private val Watched = EmbeddingStart.Timing(25.millis, 5.seconds)
  private val MaxInputBytes = 8192
  private val Titles = Vector("p:harbour" -> "harbour notes", "p:meadow" -> "meadow notes", "p:orchard" -> "orchard notes")
  /** The item a case commits after the others. */
  private val Late = "p:late" -> "late harbour notes"
  /** The item a case commits while the binding holds. Its key is before the late item's: of two due jobs a claim
    * takes the one of the first source by id. */
  private val Held = "p:held" -> "held orchard notes"
  /** What the embedding service is asked for one item: its title and its description, a chunk each. */
  private def chunks(titles: String*): List[String] = (titles.toList ++ titles.map(_ => "d")).sorted

  /** What a case has: a directory for its files, a controlled embedding service, an empty store, and every line its
    * starts and their bindings said, in their order. */
  private final class World(val dir: Path, val service: ControlledEmbedding, val store: StoreUnderTest, val said: Ref[IO, List[String]])(using IORuntime) {
    def beforeNextManifest(effect: => IO[Unit]): Unit = service.beforeNextManifest(() => runSync(effect))
  }
  private def world(adapter: StorageAdapter, runtime: IORuntime): Resource[IO, World] = for {
    dir <- Resource.make(IO.blocking(Files.createTempDirectory("haystack-embedding-start-"))) { dir => IO.blocking {
      val paths = Files.walk(dir); try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)) finally paths.close()
    } }
    service <- Resource.fromAutoCloseable(IO(new ControlledEmbedding))
    store <- adapter.store
    said <- Resource.eval(Ref.of[IO, List[String]](Nil))
  } yield new World(dir, service, store, said)(using runtime)

  private val files = new AtomicInteger
  /** The section `retrieval` of a complete configuration file whose embedding block reaches the case's service, with
    * the bounds every case has and `members`, as `Config.load` reads it. */
  private def configured(world: World, members: (String, Json)*): RetrievalConfig = {
    val block = Json.fromFields(Vector("operationUrl" -> Json.fromString(world.service.operationUrl), "credentialFile" -> Json.fromString(write(world.dir, "embedding.credential", "")),
      "deadlineMs" -> Json.fromInt(5000), "maxResponseBytes" -> Json.fromInt(1048576), "maxBatch" -> Json.fromInt(16), "maxInputBytes" -> Json.fromInt(MaxInputBytes),
      "maxRequestBytes" -> Json.fromInt(1048576)) ++ members)
    val path = world.dir.resolve(s"service-${files.incrementAndGet()}.json")
    Files.writeString(path, set(valid(world.dir), "retrieval/embedding", block).noSpaces)
    Config.load(path).retrieval
  }
  private def reported(world: World, members: (String, Json)*): RetrievalConfig = configured(world, (("manifestUrl" -> Json.fromString(world.service.manifestUrl)) +: members)*)
  /** The members of a block that declares `space`. */
  private def stating(space: EmbeddingSpace): Vector[(String, Json)] = Vector("model" -> Json.fromString(space.model), "revision" -> Json.fromString(space.revision),
    "dimensions" -> Json.fromInt(space.dimensions), "sendDimensions" -> Json.fromBoolean(space.sendDimensions), "queryPrefix" -> Json.fromString(space.queryPrefix),
    "documentPrefix" -> Json.fromString(space.documentPrefix), "normalization" -> Json.fromString(space.normalization))
  private def declared(world: World, space: EmbeddingSpace): RetrievalConfig = configured(world, stating(space)*)

  /** A serving process over the case's store: what its start decided, its storage, its binding, its retrieval, and
    * what it said. */
  private final class Server(val start: EmbeddingStart, val storage: HaystackStorage, val embedding: ServingEmbedding, val retrieval: HaystackRetrieval,
      said: IO[List[String]], failed: Ref[IO, List[IndexingEvent]]) {
    /** The lines of the start and of the binding, in their order. */
    def lines: IO[List[String]] = said
    /** What the worker reported of its attempts. */
    def failures: IO[List[IndexingEvent]] = failed.get
    def state: IO[IdentityState] = embedding.binding.state
    /** One poll of the production worker: whether it found a job, which it then did, and the failure of that job's
      * attempt, which the worker's own loop passes over after it reported and returned the job. */
    def once: IO[Boolean] = retrieval.worker(event => failed.update(_ :+ event)).getOrElse(fail("the server has no worker")).once
    /** The worker until no job is due: how many jobs it had. */
    def drained: IO[Int] = once.flatMap(worked => if (worked) drained.map(_ + 1) else IO.pure(0))
    val queries = TestQueries(retrieval)
    def search(text: String, mode: RetrievalMode): IO[RetrievalPage] = queries.search(text, mode, Some("p"), false, 0, 20)
    def commit(key: String, title: String): IO[Unit] = storage.items.commit(op(key, document = doc(title)), Alice, Now).void
    /** Whether any job is queued, due or not: asked last in a case, since a claim that finds one takes it. */
    def queued: IO[Boolean] = storage.background.claim(30, EndOfTime).map(_.nonEmpty)
  }
  /** A start of a server with the configuration `config` over the case's store, in the order of `Main.serveOwned`,
    * and the server until the resource ends. `now` is the reading of its clock. `recording` is what the storage is
    * given for the unit that opens its index: the start's own record, unless a case puts something around it. */
  private def serving(world: World, config: RetrievalConfig, timing: EmbeddingStart.Timing, now: Instant, recording: EmbeddingStart => ManifestLedger => Unit): Resource[IO, Server] = for {
    before <- Resource.eval(world.said.get.map(_.size))
    failed <- Resource.eval(Ref.of[IO, List[IndexingEvent]](Nil))
    stated = world.store.serving(config.policy, Main.stated(config), indexing)
    _ <- Resource.eval(stated.migrate(Activity))
    start <- EmbeddingStart(config, stated.saved, timing, IO.pure(now), line => world.said.update(_ :+ line), HttpEmbeddingService.declared).map(_.getOrElse(fail("the configuration has no embedding block")))
    storage = world.store.serving(config.policy, Some(start.profile), indexing)
    _ <- Resource.eval(storage.openIndex(recording(start)).flatMap(projection => start.opened *> projection))
    embedding <- start.bound(EmbeddingTelemetry.noop)
  } yield new Server(start, storage, embedding, new HaystackRetrieval(config.policy, Some(start.profile), storage.index, storage.background, Some(embedding.client), config.batchSize),
    world.said.get.map(_.drop(before)), failed)
  private def serving(world: World, config: RetrievalConfig, timing: EmbeddingStart.Timing, now: Instant): Resource[IO, Server] = serving(world, config, timing, now, _.record)
  /** A lexical-only server over the case's store that commits the three items and ends: what a deployment without
    * the block holds. */
  private def lexicalOnly(world: World, config: RetrievalConfig): IO[Unit] = {
    val storage = world.store.open(config.policy, None, indexing)
    storage.migrate(Activity) *> storage.initializeProjection *> Titles.traverse_((key, title) => storage.items.commit(op(key, document = doc(title)), Alice, Now))
  }
  /** A first start under `config` that commits the three items, embeds them and ends. */
  private def indexed(world: World, config: RetrievalConfig, now: Instant): IO[Unit] = serving(world, config, Unwatched, now).use { server =>
    Titles.traverse_(server.commit(_, _)) *> server.drained.map(assertEquals(_, Titles.size))
  }

  /** The late item committed and its job claimed once and returned as after a failed attempt, due again at once:
    * what a server leaves unfinished. The claim, by which the job is known. */
  private def unfinished(server: Server): IO[WorkClaim] = for {
    _ <- server.commit(Late._1, Late._2)
    claim <- server.storage.background.claim(30, Instant.EPOCH).map(_.getOrElse(fail("the late item has a job")))
    _ = assertEquals((claim.sourceId, claim.attempt), (Late._1, 1))
    returned <- server.storage.background.unit(_.fail(claim, Instant.EPOCH)); _ = assertEquals(returned, Some(Instant.EPOCH.plusNanos(RetrievalUnit.retryDelay(1).toNanos)))
  } yield claim
  /** The job that `left` was a claim of is still the one job of the late item, at its second attempt: its id, its
    * run, its epoch and its profile are that claim's. A job that was superseded and queued again would be another
    * one at its first attempt. The worker then completes it. */
  private def completed(server: Server, left: WorkClaim): IO[Unit] = for {
    again <- server.storage.background.claim(30, Instant.EPOCH.plusSeconds(60)).map(_.getOrElse(fail("the returned job is due")))
    _ = assertEquals((again.jobId, again.run, again.epoch, again.profile, again.sourceId, again.attempt, again.fence > left.fence), (left.jobId, left.run, left.epoch, left.profile, Late._1, 2, true))
    _ <- server.storage.background.unit(_.fail(again, Instant.EPOCH))
    jobs <- server.drained; _ = assertEquals(jobs, 1)
    queued <- server.queued; _ = assertEquals(queued, false)
  } yield ()

  private def eventually(what: String)(holds: IO[Boolean]): IO[Unit] = {
    def poll: IO[Unit] = holds.flatMap(reached => if (reached) IO.unit else IO.sleep(10.millis) *> poll)
    poll.timeoutTo(60.seconds, IO.raiseError(new AssertionError(s"not reached: $what")))
  }
  /** The server comes to have said exactly `lines`: a binding tells its transition after its state has changed. */
  private def told(server: Server, lines: List[String]): IO[Unit] =
    eventually("the lines " + lines.mkString(" | "))(server.lines.map(_ == lines)).handleErrorWith(_ => server.lines.map(assertEquals(_, lines)))
  /** A semantic or hybrid page holds exactly `ids`, counts `pending` more, and names only `under` and its profile. */
  private def ranked(server: Server, mode: RetrievalMode, ids: Set[String], pending: Long, under: EmbeddingManifest): IO[RetrievalPage] = server.search("harbour", mode).map { page =>
    assertEquals((page.hits.map(_.id).toSet, page.hits.size, page.pending), (ids, ids.size, pending), mode.toString)
    assertEquals(page.hits.map(hit => (hit.profile, hit.embeddingSpace)).distinct, if (ids.isEmpty) Nil else List((Some(server.start.profile.id), Some(under.id))), mode.toString)
    page
  }
  private def lexical(server: Server, ids: Set[String]): IO[Unit] =
    server.search("notes", RetrievalMode.Lexical).map(page => assertEquals((page.hits.map(_.id).toSet, page.pending), (ids, 0L)))
  /** The refusal of a query whose embedding failed, the one reason a query has for it. */
  private def unavailable(server: Server, mode: RetrievalMode): IO[Unit] = server.search("harbour", mode).attempt.map {
    case Left(RetrievalError("unavailable", _, Some(UnavailableReason.EmbeddingFailed))) => ()
    case other => fail(s"$mode: expected the refusal of a failed query embedding, got $other")
  }
  private def refusal(start: IO[Any]): IO[(String, String)] = start.attempt.map {
    case Left(error: RetrievalError) => ("RetrievalError", error.code)
    case Left(fault: Fault) => ("Fault", fault.code + ": " + fault.message)
    case other => fail(s"expected a refused start, got $other")
  }

  /** The production routes over a server, asked as the configured agent's token asks them. */
  private final class Surface(http: Http) {
    private def request(method: Method, path: String, body: Json): Request[IO] = {
      val plain = Request[IO](method, Uri.unsafeFromString(path)).putHeaders(Header.Raw(CIString("Host"), "ts.test:8445"), Header.Raw(CIString("Authorization"), "Bearer " + BotToken))
      if (path == "/mcp") plain.withEntity(body.noSpaces).putHeaders(Header.Raw(CIString("Accept"), "application/json, text/event-stream"), Header.Raw(CIString("Content-Type"), "application/json"))
      else ApiClient.request(plain, Some(body))
    }
    private def call(path: String, body: Json): IO[(Status, Json)] = for {
      ws <- WebSocketBuilder2[IO]
      response <- http.routes(ws).orNotFound(request(Method.POST, path, body))
      result <- if (path == "/mcp") response.as[String].map(text => io.circe.parser.parse(text).fold(throw _, identity)) else ApiClient.read(path, response)
    } yield (response.status, result)
    /** `/api/v1/retrieve`: the status, and the keys of a page or the message of a failure. */
    def retrieve(mode: api.RetrievalMode): IO[(Status, Either[String, Set[String]])] =
      call("/api/v1/retrieve", Wire.encode(api.RetrieveRequest.codecJson, api.RetrieveRequest("harbour", mode, Some("p"), false, 0, 20))).map { (status, body) =>
        status -> (if (status == Status.Ok) Right(Wire.decode(api.RetrieveResult.codecJson, body).sources.map(_.key).toSet) else Left(Wire.decode(api.Failure.codecJson, body).message))
      }
    /** `/api/v1/retrieve` where it refuses the mode: the status and the failure. */
    def refused(mode: api.RetrievalMode): IO[(Status, api.Failure)] =
      call("/api/v1/retrieve", Wire.encode(api.RetrieveRequest.codecJson, api.RetrieveRequest("harbour", mode, Some("p"), false, 0, 20))).map((status, body) => status -> Wire.decode(api.Failure.codecJson, body))
    /** `/api/v1/find`, the unified search: a page by relevance of at most `limit` records, or the status and the
      * failure of a refusal. */
    def find(query: String, limit: Int, cursor: Option[String]): IO[Either[(Status, api.Failure), api.FindResult]] =
      call("/api/v1/find", Wire.encode(api.FindRequest.codecJson, api.FindRequest(query, limit, cursor, api.SearchSort("modified-at", "desc"), true, false))).map { (status, body) =>
        if (status == Status.Ok) Right(Wire.decode(api.FindResult.codecJson, body)) else Left(status -> Wire.decode(api.Failure.codecJson, body))
      }
    /** The MCP tool `retrieve`: whether it failed, its text and its structured answer. */
    def tool(arguments: (String, Json)*): IO[(Boolean, String, Json)] = {
      val asked = Json.obj("name" -> Json.fromString("retrieve"), "arguments" -> Json.fromFields(Vector("query" -> Json.fromString("harbour"), "project" -> Json.fromString("p")) ++ arguments))
      call("/mcp", Json.obj("jsonrpc" -> Json.fromString("2.0"), "id" -> Json.fromInt(1), "method" -> Json.fromString("tools/call"), "params" -> asked)).map { (status, body) =>
        assertEquals(status, Status.Ok, body.noSpaces)
        val result = body.hcursor.downField("result")
        (result.get[Boolean]("isError").getOrElse(false), result.downField("content").downArray.get[String]("text").fold(throw _, identity), result.downField("structuredContent").focus.getOrElse(Json.Null))
      }
    }
  }
  private def surface(world: World, server: Server): IO[Surface] = for {
    auth <- IO.blocking(Auth.load(authConfig(world.dir)))
    hub <- LiveHub.create
    accounts = new AccountService(ponygirls.auth.UnitsOpen.counted(server.storage.accounts), () => auth, imperative)
  } yield new Surface(server.queries.http(() => auth, TestItems(server.storage.items), hub, None, accounts, None))

  check("a first start with a reported identity adopts the manifest its service reports: the adoption is recorded with its source and the start's time, the index is opened under the manifest's profile, everything the store holds is embedded and found by a semantic query; the service is asked for its manifest once and bound verified") { world =>
    val config = reported(world)
    for {
      _ <- lexicalOnly(world, config)
      _ = world.service.serve(First)
      _ <- serving(world, config, Unwatched, T1).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Adopted(None, First).line))
        _ = assertEquals(lines, List(s"embedding manifest adopted id=${First.id} model=\"controlled-embedding\" revision=\"revision-1\" dimensions=3 replaced=none"))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(First, ManifestSource.Reported, T1)))
        _ = assertEquals((server.start.adoption, server.start.profile), (Adoption.Adopted(First, None), RetrievalProfile(First.space, config.policy.id)))
        state <- server.state
        _ = assertEquals((state, server.embedding.binding.manifest, server.embedding.binding.source, world.service.manifestQuestions), (IdentityState.Verified(T1), First, ManifestSource.Reported, 1))
        // The projection at start queued every item; nothing is embedded before the worker runs.
        _ <- ranked(server, RetrievalMode.Semantic, Set.empty, 3L, First)
        _ = assertEquals(world.service.documents, Nil)
        jobs <- server.drained; _ = assertEquals(jobs, 3)
        _ = assertEquals(world.service.documents.sorted, chunks(Titles.map(_._2)*))
        found <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 0L, First)
        _ = assertEquals(found.hits.head.id, "p:harbour")
        _ <- ranked(server, RetrievalMode.Hybrid, Titles.map(_._1).toSet, 0L, First)
        // An item committed while it serves is embedded as the others were.
        _ <- server.commit(Late._1, Late._2)
        _ <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 1L, First)
        late <- server.drained; _ = assertEquals(late, 1)
        _ <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet + Late._1, 0L, First)
        _ = assertEquals(world.service.queries.distinct, List("harbour"))
      } yield () }
    } yield ()
  }

  check("a second start with the same manifest keeps it: nothing is recorded, no job is queued and no vector is computed, and a semantic query finds what the first start embedded") { world =>
    val config = reported(world)
    for {
      _ <- IO(world.service.serve(First))
      _ <- indexed(world, config, T1)
      computed = world.service.documents
      _ <- serving(world, config, Unwatched, T2).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Kept(First.id).line))
        _ = assertEquals(server.start.adoption, Adoption.Kept(First))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(First, ManifestSource.Reported, T1)))
        state <- server.state; _ = assertEquals(state, IdentityState.Verified(T2))
        due <- server.once; _ = assertEquals(due, false)
        found <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 0L, First); _ = assertEquals(found.hits.head.id, "p:harbour")
        queued <- server.queued; _ = assertEquals(queued, false)
        _ = assertEquals(world.service.documents, computed)
      } yield () }
    } yield ()
  }

  check("a start after the service's manifest changed, to another revision and then to another dimension, adopts it and says that the index is embedded again: every source gets a job; until it is embedded again a semantic or hybrid query holds only what is, under the new profile, and counts the rest as pending, and a lexical query finds everything; the ledger holds every adoption in its order") { world =>
    val config = reported(world)
    /** A start after the service went from `earlier` to `current`, to the end of the embedding. */
    def changed(earlier: EmbeddingManifest, current: EmbeddingManifest, now: Instant): IO[Unit] = {
      val before = world.service.documents.size
      serving(world, config, Unwatched, now).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Adopted(Some(earlier.id), current).line, EmbeddingStart.EmbeddedAgain))
        _ = assertEquals((server.start.adoption, server.start.profile), (Adoption.Adopted(current, Some(earlier)), RetrievalProfile(current.space, config.policy.id)))
        _ <- List(RetrievalMode.Semantic, RetrievalMode.Hybrid).traverse_(ranked(server, _, Set.empty, 3L, current))
        _ <- lexical(server, Titles.map(_._1).toSet)
        first <- server.once; _ = assertEquals(first, true)
        one <- ranked(server, RetrievalMode.Semantic, Set(Titles.head._1), 2L, current)
        _ <- ranked(server, RetrievalMode.Hybrid, one.hits.map(_.id).toSet, 2L, current)
        rest <- server.drained; _ = assertEquals(rest, 2)
        _ <- List(RetrievalMode.Semantic, RetrievalMode.Hybrid).traverse_(ranked(server, _, Titles.map(_._1).toSet, 0L, current))
        _ = assertEquals(world.service.documents.drop(before).sorted, chunks(Titles.map(_._2)*))
        queued <- server.queued; _ = assertEquals(queued, false)
      } yield () }
    }
    for {
      _ <- IO(world.service.serve(First))
      _ <- indexed(world, config, T1)
      _ = world.service.serve(Revised)
      _ <- changed(First, Revised, T2)
      _ = world.service.serve(Wider)
      _ <- changed(Revised, Wider, T3)
      adoptions <- world.store.adoptions
      _ = assertEquals(adoptions, List(AdoptedManifest(Wider, ManifestSource.Reported, T3), AdoptedManifest(Revised, ManifestSource.Reported, T2), AdoptedManifest(First, ManifestSource.Reported, T1)))
    } yield ()
  }

  check("a declared identity goes through the same start: its adoption is recorded as declared and without details, a second start keeps it, and a block that declares another revision is adopted in its place and embeds everything again; nothing is asked of the service but vectors") { world =>
    val stated = EmbeddingManifest(First.space, None)
    val restated = EmbeddingManifest(Revised.space, None)
    for {
      _ <- IO(world.service.serve(First))
      _ <- serving(world, declared(world, First.space), Unwatched, T1).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Adopted(None, stated).line))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(stated, ManifestSource.Declared, T1)))
        state <- server.state; _ = assertEquals((state, server.embedding.binding.source), (IdentityState.Declared, ManifestSource.Declared))
        _ <- Titles.traverse_(server.commit(_, _))
        jobs <- server.drained; _ = assertEquals(jobs, 3)
        _ <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 0L, First)
      } yield () }
      computed = world.service.documents
      _ <- serving(world, declared(world, First.space), Unwatched, T2).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Kept(First.id).line))
        due <- server.once; _ = assertEquals((due, world.service.documents), (false, computed))
      } yield () }
      _ <- serving(world, declared(world, Revised.space), Unwatched, T3).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Adopted(Some(First.id), restated).line, EmbeddingStart.EmbeddedAgain))
        _ <- ranked(server, RetrievalMode.Semantic, Set.empty, 3L, Revised)
        jobs <- server.drained; _ = assertEquals(jobs, 3)
        _ <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 0L, Revised)
      } yield () }
      adoptions <- world.store.adoptions
      _ = assertEquals(adoptions, List(AdoptedManifest(restated, ManifestSource.Declared, T3), AdoptedManifest(stated, ManifestSource.Declared, T1)))
      _ = assertEquals(world.service.manifestQuestions, 0)
    } yield ()
  }

  check("the first start of this release on a store that a release without the record of manifests indexed adopts the manifest of the space the index was built under and embeds nothing, with the declared block that release had; the switch to a reported identity afterwards keeps it") { world =>
    val config = declared(world, First.space)
    val stated = EmbeddingManifest(First.space, None)
    /** What a server before this release did with the declared block: the storage of the configured profile and a
      * client of the endpoint; no manifest was read or recorded. */
    val earlier: IO[Unit] = {
      val profile = RetrievalProfile(First.space, config.policy.id)
      val storage = world.store.open(config.policy, Some(profile), indexing)
      val endpoint = config.embedding.collect { case EmbeddingConfig.Declared(endpoint) => endpoint }.getOrElse(fail("the block is declared"))
      EmbeddingClient.resource(endpoint, config.maxConcurrent, config.maxQueued, EmbeddingTelemetry.noop).use { client =>
        val worker = new HaystackRetrieval(config.policy, Some(profile), storage.index, storage.background, Some(client), config.batchSize).worker(event => IO.raiseError(new AssertionError(event.line)))
          .getOrElse(fail("the server has no worker"))
        def drained: IO[Unit] = worker.once.flatMap(worked => if (worked) drained else IO.unit)
        storage.migrate(Activity) *> storage.initializeProjection *> Titles.traverse_((key, title) => storage.items.commit(op(key, document = doc(title)), Alice, Now)) *> drained
      }
    }
    /** A start that finds the three items published and has nothing to embed. */
    def settled(server: Server): IO[Unit] = for {
      due <- server.once; _ = assertEquals(due, false)
      found <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 0L, First); _ = assertEquals(found.hits.head.id, "p:harbour")
      queued <- server.queued; _ = assertEquals(queued, false)
      _ = assertEquals(world.service.documents.sorted, chunks(Titles.map(_._2)*))
    } yield ()
    for {
      _ <- IO(world.service.serve(First))
      _ <- earlier
      _ = assertEquals(world.service.documents.sorted, chunks(Titles.map(_._2)*))
      _ <- serving(world, config, Unwatched, T1).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Adopted(None, stated).line))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(stated, ManifestSource.Declared, T1)))
        _ <- settled(server)
      } yield () }
      _ <- serving(world, reported(world), Unwatched, T2).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Kept(First.id).line))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(stated, ManifestSource.Declared, T1)))
        _ <- settled(server)
      } yield () }
    } yield ()
  }

  check("the first start of this release with a reported identity on such a store adopts the manifest its service reports, of the space the index was built under, and embeds nothing") { world =>
    val config = reported(world)
    val profile = RetrievalProfile(First.space, config.policy.id)
    for {
      _ <- IO(world.service.serve(First))
      // The index as an earlier release left it: its sources target the profile, and one of them is published.
      storage = world.store.open(config.policy, Some(profile), indexing)
      _ <- storage.migrate(Activity) *> storage.initializeProjection *> Titles.traverse_((key, title) => storage.items.commit(op(key, document = doc(title)), Alice, Now))
      claim <- storage.background.claim(30, Now).map(_.getOrElse(fail("the first item has a job")))
      _ <- storage.background.unit { index => index.accept(claim, 0, claim.chunks.map(chunk => ControlledEmbedding.vector(ControlledEmbedding.DocumentPrefix + chunk.text, 3))); index.publish(claim) }
      _ <- serving(world, config, Unwatched, T1).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Adopted(None, First).line))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(First, ManifestSource.Reported, T1)))
        // What was published is served, and only the two jobs that release left are done.
        _ <- ranked(server, RetrievalMode.Semantic, Set(claim.sourceId), 2L, First)
        jobs <- server.drained; _ = assertEquals(jobs, 2)
        _ <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 0L, First)
        _ = assertEquals(world.service.documents.sorted, chunks(Titles.map(_._2).filterNot(_ == Titles.find(_._1 == claim.sourceId).get._2)*))
      } yield () }
    } yield ()
  }

  check("the switch of a deployment from a declared identity to a reported one with the same values embeds nothing: the start keeps the manifest, records nothing, computes no vector and leaves every job as it was, a job returned after a failed attempt among them, which is then completed as the job it was; it binds the manifest the service reports") { world =>
    for {
      _ <- IO(world.service.serve(First))
      left <- serving(world, declared(world, First.space), Unwatched, T1).use { server =>
        Titles.traverse_(server.commit(_, _)) *> server.drained.map(assertEquals(_, 3)) *> unfinished(server)
      }
      jobs <- world.store.jobs; _ = assertEquals(jobs.isEmpty, false)
      computed = world.service.documents
      _ <- serving(world, reported(world), Unwatched, T2).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Kept(First.id).line))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(EmbeddingManifest(First.space, None), ManifestSource.Declared, T1)))
        // No row of a job or of the queue was written by the start: nothing superseded, nothing queued anew.
        after <- world.store.jobs; _ = assertEquals(after, jobs)
        state <- server.state
        _ = assertEquals((state, server.embedding.binding.manifest, server.embedding.binding.source), (IdentityState.Verified(T2), First, ManifestSource.Reported))
        found <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 1L, First); _ = assertEquals(found.hits.head.id, "p:harbour")
        _ = assertEquals(world.service.documents, computed)
        _ <- completed(server, left)
        _ <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet + Late._1, 0L, First)
        _ = assertEquals(world.service.documents.drop(computed.size).sorted, chunks(Late._2))
      } yield () }
    } yield ()
  }

  check("that switch while the embedding service cannot be reached: the saved manifest stays bound, unverified, and the start says so; nothing is recorded, every job is left as it was, a job returned after a failed attempt among them, and lexical queries answer; when the service answers, the binding is verified and says so, and that job is completed as the job it was") { world =>
    for {
      _ <- IO(world.service.serve(First))
      left <- serving(world, declared(world, First.space), Unwatched, T1).use { server =>
        Titles.traverse_(server.commit(_, _)) *> server.drained.map(assertEquals(_, 3)) *> unfinished(server)
      }
      jobs <- world.store.jobs; _ = assertEquals(jobs.isEmpty, false)
      computed = world.service.documents
      _ = world.service.leave()
      _ <- serving(world, reported(world), Watched, T2).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Unverified(First.id, "model-transport").line))
        _ = assertEquals(lines, List(s"embedding manifest unverified id=${First.id} code=model-transport: the saved manifest stays bound"))
        _ = assertEquals((server.start.adoption, server.start.profile), (Adoption.Unverified(EmbeddingManifest(First.space, None), "model-transport"), RetrievalProfile(First.space, server.retrieval.policy.id)))
        state <- server.state
        _ = assertEquals((state, server.embedding.binding.manifest, server.embedding.binding.source), (IdentityState.Unverified(T2), EmbeddingManifest(First.space, None), ManifestSource.Reported))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(EmbeddingManifest(First.space, None), ManifestSource.Declared, T1)))
        // No row of a job or of the queue was written by the start: nothing superseded, nothing queued anew.
        after <- world.store.jobs; _ = assertEquals(after, jobs)
        _ <- unavailable(server, RetrievalMode.Semantic)
        _ <- lexical(server, Titles.map(_._1).toSet + Late._1)
        _ = world.service.serve(First)
        _ <- told(server, lines :+ ManifestEvent.Restored(First.id).line)
        verified <- server.state; _ = assertEquals(verified, IdentityState.Verified(T2))
        // What the first server published is served as it is, and the one job it left is the only one.
        _ <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet, 1L, First)
        _ <- completed(server, left)
        _ <- ranked(server, RetrievalMode.Semantic, Titles.map(_._1).toSet + Late._1, 0L, First)
        _ = assertEquals(world.service.documents.drop(computed.size).sorted, chunks(Late._2))
      } yield () }
    } yield ()
  }

  check("a start with nothing saved fails model-identity-unknown when the service cannot be reached or reports no valid manifest, says nothing and records nothing; with a manifest saved those failures leave it bound unverified under their codes; a credential that cannot be read fails the start as a configuration fault whatever is saved") { world =>
    val config = reported(world)
    def start(config: RetrievalConfig): IO[List[String]] = serving(world, config, Unwatched, T2).use(_.lines)
    val unreadable = reported(world, "credentialFile" -> Json.fromString(world.dir.resolve("absent.credential").toString))
    for {
      away <- refusal(start(config)); _ = assertEquals(away, ("RetrievalError", "model-identity-unknown"))
      _ = world.service.report("{\"format\":\"embedding-manifest-v0\"}", 3, First.id)
      invalid <- refusal(start(config)); _ = assertEquals(invalid, ("RetrievalError", "model-identity-unknown"))
      // A declared manifest has no details: a service that reports one reports no valid manifest.
      _ = world.service.report(EmbeddingManifest(First.space, None).json.noSpaces, 3, First.id)
      bare <- refusal(start(config)); _ = assertEquals(bare, ("RetrievalError", "model-identity-unknown"))
      credential <- refusal(start(unreadable)); _ = assertEquals(credential, ("RetrievalError", "config"))
      adoptions <- world.store.adoptions; _ = assertEquals(adoptions, Nil)
      _ = world.service.serve(First)
      _ <- indexed(world, config, T1)
      _ = world.service.leave()
      unreached <- start(config); _ = assertEquals(unreached, List(ManifestEvent.Unverified(First.id, "model-transport").line))
      _ = world.service.report("{\"format\":\"embedding-manifest-v0\"}", 3, First.id)
      unread <- start(config); _ = assertEquals(unread, List(ManifestEvent.Unverified(First.id, "model-identity").line))
      credential <- refusal(start(unreadable)); _ = assertEquals(credential, ("RetrievalError", "config"))
      adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(First, ManifestSource.Reported, T1)))
    } yield ()
  }

  check("a refusal reading the saved adoption stops before the provider; it is not an unavailable provider answer") { world =>
    val config = reported(world)
    val initial = world.store.serving(config.policy, Main.stated(config), indexing)
    val failed = RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
    for {
      _ <- IO(world.service.serve(First))
      _ <- initial.migrate(Activity)
      result <- EmbeddingStart(config, initial.saved *> IO.raiseError(failed), Unwatched, IO.pure(T1),
        line => world.said.update(_ :+ line), HttpEmbeddingService.declared).use_.attempt
      lines <- world.said.get
      _ = assertEquals((result, world.service.manifestQuestions, lines), (Left(failed), 0, Nil))
      _ <- serving(world, config, Unwatched, T2).use_
      ledger <- world.store.adoptions
      _ = assertEquals((world.service.manifestQuestions, ledger), (1, List(AdoptedManifest(First, ManifestSource.Reported, T2))))
    } yield ()
  }

  check("a start records its adoption in the unit of work that opens its index: a start that fails in that unit after the record leaves no adoption and says nothing, and the next start adopts as the first would have") { world =>
    val config = reported(world)
    val failure = new IllegalStateException("the unit that opens the index fails after the record")
    for {
      _ <- IO(world.service.serve(First))
      failed <- serving(world, config, Unwatched, T1, start => ledger => {
        start.record(ledger)
        // Inside the unit the adoption is there; it goes with the unit.
        assertEquals(ledger.current, Some(AdoptedManifest(First, ManifestSource.Reported, T1)))
        throw failure
      }).use_.attempt
      _ = assertEquals(failed, Left(failure))
      left <- (world.store.adoptions, world.said.get).tupled; _ = assertEquals(left, (Nil, Nil))
      _ <- serving(world, config, Unwatched, T2).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Adopted(None, First).line))
        adoptions <- world.store.adoptions; _ = assertEquals(adoptions, List(AdoptedManifest(First, ManifestSource.Reported, T2)))
      } yield () }
    } yield ()
  }

  check("a start whose saved adoption was replaced while it asked its embedding service fails conflict, writes nothing and says nothing, whether it would have adopted or kept; the next start decides on what it finds") { world =>
    val config = reported(world)
    /** While the next start asks the service, another process adopts `manifest`. */
    def meanwhile(manifest: EmbeddingManifest, at: Instant): Unit = world.beforeNextManifest(world.store.adopt(manifest, ManifestSource.Reported, at))
    val conflict = ("RetrievalError", "conflict")
    for {
      _ <- IO(world.service.serve(First))
      // Nothing was saved when the start read, and it would adopt.
      _ = meanwhile(Revised, T1)
      adopting <- refusal(serving(world, config, Unwatched, T2).use_); _ = assertEquals(adopting, conflict)
      left <- (world.store.adoptions, world.said.get).tupled; _ = assertEquals(left, (List(AdoptedManifest(Revised, ManifestSource.Reported, T1)), Nil))
      // The next start finds the other adoption and replaces it with what its service reports.
      _ <- serving(world, config, Unwatched, T2).use(_.lines.map(assertEquals(_, List(ManifestEvent.Adopted(Some(Revised.id), First).line, EmbeddingStart.EmbeddedAgain))))
      // The saved manifest is the reported one, and the start would keep it.
      _ = meanwhile(Wider, T3)
      keeping <- refusal(serving(world, config, Unwatched, T3).use_); _ = assertEquals(keeping, conflict)
      history = List(AdoptedManifest(Wider, ManifestSource.Reported, T3), AdoptedManifest(First, ManifestSource.Reported, T2), AdoptedManifest(Revised, ManifestSource.Reported, T1))
      held <- (world.store.adoptions, world.said.get.map(_.size)).tupled; _ = assertEquals(held, (history, 2))
      _ <- serving(world, config, Unwatched, T3.plusSeconds(1)).use(_.lines.map(assertEquals(_, List(ManifestEvent.Adopted(Some(Wider.id), First).line, EmbeddingStart.EmbeddedAgain))))
      adoptions <- world.store.adoptions; _ = assertEquals(adoptions, AdoptedManifest(First, ManifestSource.Reported, T3.plusSeconds(1)) :: history)
    } yield ()
  }

  check("the check of a declared space against the rest of the configuration is made of a reported manifest at the start, with the same fault and before anything is recorded: a chunk of the corpus policy's size with the document prefix before it is an input within the operation's bound") { world =>
    // The corpus policy of the fixture cuts chunks of 4096 bytes.
    val longest = 4096 + ControlledEmbedding.DocumentPrefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
    val (fitting, short) = ("maxInputBytes" -> Json.fromInt(longest), "maxInputBytes" -> Json.fromInt(longest - 1))
    val refused = ("Fault", "config: invalid service configuration")
    for {
      _ <- IO(world.service.serve(First))
      // Declared: where the configuration is read.
      read <- refusal(IO(configured(world, (stating(First.space) :+ short)*))); _ = assertEquals(read, refused)
      _ = configured(world, (stating(First.space) :+ fitting)*)
      // Reported: the same block is read, since it states no prefix, and the start that learns the prefix refuses it.
      started <- refusal(serving(world, reported(world, short), Unwatched, T1).use_); _ = assertEquals(started, refused)
      adoptions <- world.store.adoptions; _ = assertEquals(adoptions, Nil)
      lines <- serving(world, reported(world, fitting), Unwatched, T1).use(_.lines); _ = assertEquals(lines, List(ManifestEvent.Adopted(None, First).line))
    } yield ()
  }

  check("while a server runs and its embedding service starts to report another manifest and to stamp its answers with it, the binding holds and says so: the indexing attempt whose answer carries the other stamp fails and is returned with its back-off, an attempt that comes due during the hold fails so without a request to the service, semantic and hybrid queries are unavailable with the reason of a failed query embedding, the MCP tool's default mode answers lexically with its notice, lexical queries answer, and what is published stays; once the service reports the bound manifest again the binding says so, queries answer and both returned jobs are embedded, without a restart; a restart while the service reports the other manifest adopts it") { world =>
    val config = reported(world)
    val published = Titles.map(_._1).toSet
    val held = ManifestEvent.Changed(First.id, Revised).line
    val EmbeddingFailed = "query embedding failed"
    for {
      _ <- IO(world.service.serve(First))
      _ <- serving(world, config, Watched, T1).use { server => for {
        _ <- Titles.traverse_(server.commit(_, _)) *> server.drained.map(assertEquals(_, 3))
        routes <- surface(world, server)
        computed = world.service.documents
        _ <- server.commit(Late._1, Late._2)
        // The model server is replaced between two requests of the worker: the next one is answered by the other model.
        _ = world.service.serveFromNextRequest(Revised)
        asked <- IO.realTimeInstant
        attempted <- server.once.attempt
        _ = assertEquals(attempted.left.toOption.collect { case refused: RetrievalError => refused.code }, Some("model-identity"))
        failures <- server.failures
        retry = failures match {
          case List(IndexingEvent.AttemptFailed("haystack", key, 1, Some(at), "model-identity")) if key == Late._1 => at
          case other => fail(s"expected one failed attempt of the late item, returned with its back-off, got $other")
        }
        _ = assert(!retry.isBefore(asked.plusMillis(RetrievalUnit.retryDelay(1).toMillis)), s"$retry is no back-off after $asked")
        lines = List(ManifestEvent.Adopted(None, First).line, held)
        _ <- told(server, lines)
        changed <- server.state; _ = assertEquals(changed, IdentityState.Changed(Revised, T1))
        _ = assertEquals(held, s"embedding service reports another manifest bound=${First.id} reported=${Revised.id} model=\"controlled-embedding\" revision=\"revision-2\" dimensions=3: embedding is held; restart to adopt")
        // The attempt reached the service and its answer was refused for its stamp; a held binding sends nothing.
        _ = assertEquals(world.service.documents.drop(computed.size).sorted, chunks(Late._2))
        sent = world.service.inputs.size
        _ <- List(RetrievalMode.Semantic, RetrievalMode.Hybrid).traverse_(unavailable(server, _))
        _ <- lexical(server, published + Late._1)
        semantic <- routes.retrieve(api.RetrievalMode.Semantic); _ = assertEquals(semantic, (Status.ServiceUnavailable, Left(EmbeddingFailed)))
        hybrid <- routes.retrieve(api.RetrievalMode.Hybrid); _ = assertEquals(hybrid, (Status.ServiceUnavailable, Left(EmbeddingFailed)))
        words <- routes.retrieve(api.RetrievalMode.Lexical); _ = assertEquals(words, (Status.Ok, Right(Set("p:harbour", Late._1))))
        defaulted <- routes.tool()
        notice = s"Hybrid search is not available on this server: $EmbeddingFailed; showing lexical results"
        _ = assertEquals((defaulted._1, defaulted._3.hcursor.get[String]("effective_mode"), defaulted._3.hcursor.get[String]("notice")), (false, Right("lexical"), Right(notice)))
        _ = assert(defaulted._2.linesIterator.contains("notice: " + notice) && defaulted._2.linesIterator.exists(_.startsWith("p:harbour r1 title /title score ")), defaulted._2)
        chosen <- routes.tool("mode" -> Json.fromString("semantic")); _ = assertEquals((chosen._1, chosen._2), (true, "error unavailable: " + EmbeddingFailed))
        _ = assertEquals(world.service.inputs.size, sent)
        // An indexing attempt that comes due while the binding holds: the job of an item committed now. The attempt
        // fails without a request to the service, and the job is returned with its back-off, as the first one was.
        _ <- server.commit(Held._1, Held._2)
        during <- IO.realTimeInstant
        heldAttempt <- server.once.attempt
        _ = assertEquals(heldAttempt.left.toOption.collect { case refused: RetrievalError => refused.code }, Some("model-identity"))
        attempts <- server.failures
        heldRetry = attempts match {
          case List(first, IndexingEvent.AttemptFailed("haystack", key, 1, Some(at), "model-identity")) if key == Held._1 && List(first) == failures => at
          case other => fail(s"expected the failed attempt of the item committed during the hold, returned with its back-off, after the first, got $other")
        }
        _ = assert(!heldRetry.isBefore(during.plusMillis(RetrievalUnit.retryDelay(1).toMillis)), s"$heldRetry is no back-off after $during")
        _ = assertEquals(world.service.inputs.size, sent)
        _ <- lexical(server, published + Late._1 + Held._1)
        // The watch goes on asking, and the binding holds for as long as the service reports the other manifest.
        questions = world.service.manifestQuestions
        _ <- eventually("the watch asked again")(IO(world.service.manifestQuestions >= questions + 3))
        still <- (server.state, server.lines).tupled; _ = assertEquals(still, (IdentityState.Changed(Revised, T1), lines))
        _ = world.service.serve(First)
        _ <- told(server, lines :+ ManifestEvent.Restored(First.id).line)
        restored <- server.state; _ = assertEquals(restored, IdentityState.Verified(T1))
        // What was published before is served as it is: nothing of it was embedded again.
        found <- ranked(server, RetrievalMode.Semantic, published, 2L, First); _ = assertEquals(found.hits.head.id, "p:harbour")
        answered <- routes.retrieve(api.RetrievalMode.Hybrid); _ = assertEquals(answered, (Status.Ok, Right(published)))
        // Both returned jobs are embedded, each after its back-off and not before: the one whose answer was refused,
        // and the one that was attempted during the hold, whose texts reach the service now for the first time.
        _ <- eventually("a returned job is embedded after its back-off")(server.once)
        _ <- eventually("the other returned job is embedded after its back-off")(server.once)
        later <- IO.realTimeInstant; _ = assert(!later.isBefore(retry) && !later.isBefore(heldRetry), s"the jobs were claimed by $later, before $retry or $heldRetry")
        _ <- ranked(server, RetrievalMode.Semantic, published + Late._1 + Held._1, 0L, First)
        _ = assertEquals(world.service.documents.drop(computed.size).sorted, (chunks(Late._2) ++ chunks(Late._2) ++ chunks(Held._2)).sorted)
        failed <- server.failures; _ = assertEquals(failed, attempts)
        queued <- server.queued; _ = assertEquals(queued, false)
      } yield () }
      _ = world.service.serve(Revised)
      _ <- serving(world, config, Unwatched, T2).use { server => for {
        lines <- server.lines; _ = assertEquals(lines, List(ManifestEvent.Adopted(Some(First.id), Revised).line, EmbeddingStart.EmbeddedAgain))
        _ <- ranked(server, RetrievalMode.Semantic, Set.empty, 5L, Revised)
      } yield () }
      adoptions <- world.store.adoptions
      _ = assertEquals(adoptions, List(AdoptedManifest(Revised, ManifestSource.Reported, T2), AdoptedManifest(First, ManifestSource.Reported, T1)))
    } yield ()
  }

  check("the unified search during a hold answers as it answers a failed query embedding, and none of its queries reaches the embedding service: without a directive a first page is lexical with that reason; a directive or a cursor that names semantic or hybrid is refused as the retrieval route refuses the mode; a lexical directive and a query without search text answer as without a hold; once the service reports the bound manifest again the defaulted query is hybrid again, without a restart") { world =>
    val config = reported(world)
    val keys = Titles.map(_._1).toSet
    val EmbeddingFailed = "query embedding failed"
    val Hybrid = (Option(api.RetrievalMode.Hybrid), true, Option.empty[String], Option(haystack.query.FindBounds.Production.nearestPerText))
    def page(result: Either[(Status, api.Failure), api.FindResult]): api.FindResult = result.fold(refused => fail(s"the unified search was refused: $refused"), identity)
    /** What an answer says of its mode: the mode, whether the server chose it, why it is lexical, the nearest sets. */
    def answered(result: api.FindResult): (Option[api.RetrievalMode], Boolean, Option[String], Option[Int]) = (result.mode, result.defaulted, result.fallbackReason, result.nearestPerText)
    def found(result: api.FindResult): List[String] = result.records.map(_.summary.key)
    for {
      _ <- IO(world.service.serve(First))
      _ <- serving(world, config, Watched, T1).use { server => for {
        _ <- Titles.traverse_(server.commit(_, _)) *> server.drained.map(assertEquals(_, 3))
        routes <- surface(world, server)
        // Without a hold. A defaulted query is hybrid: every published record, the one with the word first.
        hybrid <- routes.find("harbour", 20, None).map(page)
        _ = assertEquals((answered(hybrid), found(hybrid).toSet, found(hybrid).head), (Hybrid, keys, "p:harbour"))
        first <- routes.find("harbour", 1, None).map(page)
        cursor = first.cursor.getOrElse(fail("a page of one record of three has a cursor"))
        _ = assertEquals((answered(first), found(first)), (Hybrid, List("p:harbour")))
        byWords <- routes.find("mode:lexical harbour", 20, None).map(page)
        _ = assertEquals((answered(byWords), found(byWords)), ((Some(api.RetrievalMode.Lexical), false, None, None), List("p:harbour")))
        attributes <- routes.find("type:fact", 20, None).map(page)
        _ = assertEquals((answered(attributes), found(attributes).toSet), ((None, false, None, None), keys))

        // The service reports another manifest, and the binding learns it by its watch: the hold.
        _ = world.service.serve(Revised)
        lines = List(ManifestEvent.Adopted(None, First).line, ManifestEvent.Changed(First.id, Revised).line)
        _ <- told(server, lines)
        state <- server.state; _ = assertEquals(state, IdentityState.Changed(Revised, T1))
        sent = world.service.inputs.size
        // No directive, first page: lexical, the server's choice, with the reason of a failed query embedding.
        defaulted <- routes.find("harbour", 20, None).map(page)
        _ = assertEquals((answered(defaulted), defaulted.records), ((Some(api.RetrievalMode.Lexical), true, Some(EmbeddingFailed), None), byWords.records))
        // A mode that a directive or a cursor names is refused as the retrieval route refuses it, never replaced.
        retrieval <- routes.refused(api.RetrievalMode.Semantic)
        _ = assertEquals(retrieval, (Status.ServiceUnavailable, api.Failure("unavailable", EmbeddingFailed, Nil, None)))
        hybridRetrieval <- routes.refused(api.RetrievalMode.Hybrid); _ = assertEquals(hybridRetrieval, retrieval)
        named <- List("mode:semantic harbour", "mode:hybrid harbour").traverse(routes.find(_, 20, None)); _ = assertEquals(named, List(Left(retrieval), Left(retrieval)))
        continued <- routes.find("harbour", 1, Some(cursor)); _ = assertEquals(continued, Left(retrieval))
        // What needs no query vector answers as without a hold.
        lexicalDirective <- routes.find("mode:lexical harbour", 20, None).map(page); _ = assertEquals(lexicalDirective, byWords)
        withoutText <- routes.find("type:fact", 20, None).map(page); _ = assertEquals(withoutText, attributes)
        directed <- routes.find("mode:semantic type:fact", 20, None).map(page); _ = assertEquals((answered(directed), directed.records), (answered(attributes), attributes.records))
        _ = assertEquals(world.service.inputs.size, sent)
        held <- (server.state, server.lines).tupled; _ = assertEquals(held, (IdentityState.Changed(Revised, T1), lines))

        // The service reports the bound manifest again: the same queries are hybrid again, in the same process.
        _ = world.service.serve(First)
        _ <- told(server, lines :+ ManifestEvent.Restored(First.id).line)
        again <- routes.find("harbour", 20, None).map(page)
        _ = assertEquals((answered(again), found(again).toSet, found(again).head), (Hybrid, keys, "p:harbour"))
        next <- routes.find("harbour", 1, Some(cursor)).map(page)
        _ = assertEquals((answered(next), next.records.size, found(next).forall(keys - "p:harbour")), (Hybrid, 1, true))
        _ = assertEquals(world.service.inputs.drop(sent), List.fill(2)(ControlledEmbedding.QueryPrefix + "harbour"))
      } yield () }
    } yield ()
  }
}

final class MemoryEmbeddingStartTest extends EmbeddingStartContract(Store.Memory)

/** On PostgreSQL: a database of its own for each case, on the owned cluster. */
final class PostgresEmbeddingStartTest extends EmbeddingStartContract(Store.Postgres)

/** On ClickHouse: a database of its own for each case, on the server the runner owns. */
final class ClickHouseEmbeddingStartTest extends EmbeddingStartContract(Store.ClickHouse) {
  "a ClickHouse store that holds an adoption and nothing else is not empty: an import does not begin on it, and the adoption stays" in {
    (adapter: StorageAdapter, runtime: IORuntime) => guarded(runtime) {
      val policy = haystack.retrieval.ProjectionPolicy("embedding-start-import", true, Vector.empty, 4096)
      val source = ImportSource("postgresql://source.test:5432/haystack", "content-of-the-source")
      val adopted = AdoptedManifest(ControlledEmbedding.manifest("revision-1", 3), ManifestSource.Reported, Instant.parse("2026-12-05T10:00:00Z"))
      adapter.store.use { store =>
        val target = store.target(policy, None, IndexingPolicy.defaults)
        for {
          empty <- target.importState; _ = assertEquals(empty, ImportState.Empty)
          _ <- store.adopt(adopted.manifest, adopted.source, adopted.adoptedAt)
          state <- target.importState; _ = assertEquals(state, ImportState.Occupied)
          begun <- target.beginImport(Activity, source, "start").attempt
          _ = assertEquals(begun.left.toOption.collect { case TransferRefused(refusal) => refusal }, Some(TransferRefusal.TargetOccupied))
          adoptions <- store.adoptions; _ = assertEquals(adoptions, List(adopted))
        } yield ()
      }
    }
  }
}
