package chronicle.storage.mongodb

import cats.effect.{Clock, IO}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.util.{Locale, UUID}
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.retrieval.{ManifestPiece, ManifestPin, RetrievalError, StageProgress}
import scala.concurrent.duration.*

final class MongoSecondSpaceSearchTest extends munit.FunSuite {
  import EmbeddingSpaceJobCases.{job, unmatchedCode}
  import MongoManifestSearchFixture.{readPieces, storage}
  import MongoSecondSpaceSearchWitness.{Held, held}
  import WindowReuseFixtures.{Annotator, message, request}

  private val word = "tungsten"
  private val narrow = List(1.0, 0.0, 0.0)
  private val wideQuery = narrow :+ 0.0
  private val wideDocument = List(0.5, 0.5, 0.5, 0.5)
  private val byMeaning = List(SearchMode.Semantic, SearchMode.Hybrid)
  private val ownProject = "owned-project"
  private val sharedProject = "shared-project"

  private def ingest(s: ContractStore, owner: String, project: String): IngestReceipt = {
    val input = request(List(message(s"message-$owner", 0, s"a $word fault in $project")))
    s.archive.ingest(owner, input.copy(metadata = input.metadata.copy(project = Some(project))))
  }

  private final class Share(owner: String, reader: String) {
    private val group = UUID.randomUUID()
    def create(s: ContractStore): Unit = {
      s.mutations.mutate(owner)(_.created(group, s"$owner shares with $reader"))
      add(s)
    }
    def add(s: ContractStore): Unit = {
      val invitation = UUID.randomUUID()
      s.mutations.mutate(owner)(_.invited(invitation, group, reader))
      s.mutations.mutate(reader)(_.accepted(invitation, group))
    }
    def revoke(s: ContractStore): Unit = s.mutations.mutate(owner)(_.removed(group, reader))
  }

  private final class Lane(s: ContractStore, label: String, components: List[Double]) {
    private val annotator = new Annotator(label)
    private val embeds = new AtomicInteger(0)
    private val embedder = new Embedder {
      def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO {
        embeds.addAndGet(text.size)
        text.map(_ => components)
      }
      def query(owner: String, text: String): IO[List[Double]] = IO.raiseError(new AssertionError("worker queried the embedder"))
    }
    private val worker = ModelFixtures.worker(s.archive, annotator, embedder, s.config, new WorkerLog().logger)
    def once(annotation: Int, pieces: Int): Unit = {
      val before = (annotator.calls.get(), embeds.get())
      assert(worker.once.unsafeRunSync())
      assertEquals((annotator.calls.get() - before._1, embeds.get() - before._2), (annotation, pieces))
    }
    def idle(): Unit = {
      val before = (annotator.calls.get(), embeds.get())
      assert(!worker.once.unsafeRunSync())
      assertEquals((annotator.calls.get(), embeds.get()), before)
    }
  }

  // This suite must not satisfy an Archive read by substituting the MCP corpus for the missing port.
  private def outsideMcp: Nothing = throw new AssertionError("MCP search used the Archive index")
  private val noArchive = new ArchiveIndex {
    def ranking: ArchiveRanking = outsideMcp
    def searchRanking: ArchiveRanking = outsideMcp
    def browse(reader: String, query: ArchiveQuery, parsed: ParsedArchiveExpression, vectors: List[ArchiveVector]): ArchiveResult = outsideMcp
    def sourceSearch(reader: String, query: ArchiveQuery, parsed: ParsedArchiveExpression, vectors: List[ArchiveVector], budget: ReadBudget): ArchiveSearchResult = outsideMcp
    def producerSessions(reader: String, producerSessionId: String, budget: ReadBudget): List[ProducerSession] = outsideMcp
  }

  private def client(s: ContractStore, components: List[Double]): Mcp = {
    val archive = storage(s)
    val clock = ManifestSearchAdapter.clock
    val embedder = new Embedder {
      def query(owner: String, text: String): IO[List[Double]] = IO.pure(components)
      def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("search embedded a document"))
    }
    val order = ActivityClaimOrderView.of(s.config)
    val app = new Application(archive, s.raws(4096), s.search, embedder, s.auth(s.config), s.epochs,
      TestCollectorProgress(archive.collectors, clock), noArchive, archive.activity(order, clock), archive.hints(order, clock), ModelFixtures.usage(s.config))
    new Mcp(app, new OperationRecord(logstage.IzLogger(), Clock[IO]),
      SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact))
  }

  private type Hits = Set[(UUID, ContentView)]
  private def search(mcp: Mcp, reader: String, mode: SearchMode, scope: List[UUID], project: Option[String]): Either[String, Hits] = {
    def text(value: String): Json = Json.fromString(value)
    val fields = List("query" -> text(word), "mode" -> text(mode.toString.toLowerCase(Locale.ROOT)))
    val scoped = Option.when(scope.nonEmpty)("sessionIds" -> Json.arr(scope.map(id => text(id.toString))*))
    val arguments = Json.obj((fields ++ scoped ++ project.map(p => "project" -> text(p)))*)
    val call = Json.obj("jsonrpc" -> text("2.0"), "id" -> Json.fromInt(1), "method" -> text("tools/call"),
      "params" -> Json.obj("name" -> text("search_sessions"), "arguments" -> arguments))
    val result = mcp.handle(Identity(UserInfo(reader, reader, List(Scope.Read)), false, "synthetic"), call)
      .unsafeRunSync().get.hcursor.downField("result")
    val blocks = result.get[Vector[Json]]("content").toTry.get
    assertEquals(blocks.size, 1)
    val payload = Wire.parse(blocks.head.hcursor.get[String]("text").toTry.get)
    if (result.get[Boolean]("isError").toTry.get) Left(Wire.decode(Failure.codecJson, payload).code)
    else Wire.decode(Result.codecJson, payload) match {
      case Result.Search(found) =>
        val views = found.hits.map(hit => hit.session.id -> hit.session.view).toSet
        assertEquals(found.total, views.size)
        assertEquals(found.hits.size, views.size)
        Right(views)
      case other => fail(s"expected the MCP search result, got $other")
    }
  }

  private def meaning(mcp: Mcp, reader: String, expected: Either[String, Hits], scope: List[UUID] = Nil, project: Option[String] = None): Unit =
    byMeaning.foreach(mode => assertEquals(search(mcp, reader, mode, scope, project), expected, s"$reader / $mode / $scope / $project"))
  private def lexical(mcp: Mcp, reader: String, expected: Held*): Unit =
    assertEquals(search(mcp, reader, SearchMode.Lexical, Nil, None), Right(expected.map(_.hit).toSet))
  private def progress(s: ContractStore, reader: String, embedded: Long, pending: Long, waiting: Long): Unit =
    assertEquals(s.search.embeddingProgress(reader), EmbeddingProgress(embedded, pending, waiting))

  test("a shared pending publication guards MCP before scope and filters; only a replaced pin needs work on return") {
    MongoManifestSearchFixture.store(Fixtures.config()) { a =>
      val own = ingest(a, "a", ownProject)
      new Lane(a, "earlier decision", narrow).once(1, 1)
      val survivor = ingest(a, "b", sharedProject)
      // A regular publication without an accepted annotation decision. The B worker must refuse it rather than invent one.
      val port = a.archive.claim(Set(a.config.profile), ClaimScope.Owner("b"), PublishedDecisionCases.lease).get
      assertEquals(port.jobId, survivor.jobId)
      assert(a.archive.publish(port, Fragments.split(port.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId = port.sessionId), narrow))))
      val shared = new Share("b", "a")
      shared.create(a)
      val kept = held(a, "a", survivor.sessionId, narrow)
      val first = held(a, "a", own.sessionId, narrow)
      meaning(client(a, narrow), "a", Right(Set(first.hit, kept.hit)))

      val b = a.under(EmbeddingSpaceCases.space(a.config, "wide-mcp", wideDocument.size))
      val mcp = client(b, wideQuery)
      val replacing = job(b, own.sessionId)
      val failing = job(b, survivor.sessionId)
      progress(b, "a", 0, 2, 0)
      meaning(mcp, "a", Left("embedding-change"))
      lexical(mcp, "a", first, kept)

      val lease = PublishedDecisionCases.lease
      assertEquals(b.archive.claim(Set(b.config.profile), ClaimScope.Owner("b"), lease).map(_.jobId), Some(failing))
      val worker = new Lane(b, "must reuse", wideDocument)
      worker.once(0, 1)
      assertEquals(b.job(replacing).state, JobState.Complete)
      assertEquals(b.references(replacing), Map((IndexingStage.Annotation, 0, 0) -> (own.jobId, 0, 0)))
      val wide = held(b, "a", own.sessionId, wideDocument)
      assertNotEquals(wide.pin, first.pin)
      assertEquals(held(b, "a", survivor.sessionId, narrow), kept)
      progress(b, "a", 1, 1, 0)
      meaning(mcp, "a", Left("embedding-change"), scope = List(own.sessionId))
      meaning(mcp, "a", Left("embedding-change"), project = Some(ownProject))
      assertEquals(search(mcp, "a", SearchMode.Lexical, Nil, Some(ownProject)), Right(Set(wide.hit)))
      lexical(mcp, "a", wide, kept)

      shared.revoke(b)
      progress(b, "a", 1, 0, 0)
      meaning(mcp, "a", Right(Set(wide.hit)), scope = List(own.sessionId))
      lexical(mcp, "a", wide)
      shared.add(b)
      b.advance((lease + 1).seconds)
      worker.once(0, 0)
      val failed = b.job(failing)
      assertEquals((failed.state, failed.error, failed.stage), (JobState.Failed, Some(unmatchedCode), Some(IndexingStage.Annotation)))
      assertEquals(held(b, "a", survivor.sessionId, narrow), kept)
      progress(b, "a", 1, 0, 1)
      lexical(mcp, "a", wide, kept)
      meaning(mcp, "a", Right(Set(wide.hit)))
      meaning(client(b, narrow), "a", Left("invalid"))

      shared.revoke(b)
      progress(b, "b", 0, 0, 1)
      meaning(mcp, "b", Right(Set.empty))
      lexical(mcp, "b", kept)
      val back = b.under(a.config)
      val again = client(back, narrow)
      val restored = new Lane(back, "must reuse again", narrow)
      assertEquals(back.job(own.jobId).state, JobState.Queued)
      assertEquals(back.job(survivor.jobId).state, JobState.Complete)
      progress(back, "b", 1, 0, 0)
      meaning(again, "b", Right(Set(kept.hit)))
      assertEquals(held(back, "b", survivor.sessionId, narrow), kept)
      progress(back, "a", 0, 1, 0)
      meaning(again, "a", Left("embedding-change"), scope = List(own.sessionId))
      lexical(again, "a", wide)

      restored.once(0, 1)
      assertEquals(back.job(own.jobId).state, JobState.Complete)
      restored.idle()
      val replaced = held(back, "a", own.sessionId, narrow)
      assertNotEquals(replaced.pin, first.pin)
      assertNotEquals(replaced.pin, wide.pin)
      readPieces(back) { index =>
        assertEquals(intercept[RetrievalError](index.manifestPieces(own.sessionId.toString, wide.pin, 0, 1)).code, "conflict")
      }
      shared.add(back)
      assertEquals(held(back, "a", survivor.sessionId, narrow), kept)
      progress(back, "a", 2, 0, 0)
      meaning(again, "a", Right(Set(replaced.hit, kept.hit)))
      lexical(again, "a", replaced, kept)
    }
  }

  test("a visible unknown target refuses MCP before a pending witness, until sharing is removed") {
    MongoManifestSearchFixture.store(Fixtures.config()) { a =>
      val pending = ingest(a, "b", sharedProject)
      new Lane(a, "held decision", narrow).once(1, 1)
      val shared = new Share("b", "a")
      shared.create(a)
      val b = a.under(EmbeddingSpaceCases.space(a.config, "wide-standing", wideDocument.size))
      val own = ingest(b, "a", ownProject)
      val lease = PublishedDecisionCases.lease
      assertEquals(b.archive.claim(Set(b.config.profile), ClaimScope.Owner("b"), lease).map(_.sessionId), Some(pending.sessionId))
      new Lane(b, "current decision", wideDocument).once(1, 1)
      val ownPin = held(b, "a", own.sessionId, wideDocument)
      val pendingPin = held(b, "a", pending.sessionId, narrow)
      ingest(b, "c", "unknown-project")
      val unknown = new Share("c", "a")
      unknown.create(b)
      val mcp = client(b, wideQuery)
      meaning(mcp, "a", Left("embedding-change"), scope = List(own.sessionId))
      observeStanding(b, "a", EmbeddingStanding.Visible(false, EmbeddingProgress(1, 1, 0)))
      storage(b).writing { unit =>
        val target = Targets.get(unit, "c").get
        Targets.put(unit, "c", target.copy(profile = "unregistered-target"))
      }
      progress(b, "a", 1, 1, 0)
      meaning(mcp, "a", Left("unavailable"))
      meaning(mcp, "a", Left("unavailable"), scope = List(own.sessionId))
      lexical(mcp, "a", ownPin, pendingPin)
      unknown.revoke(b)
      meaning(mcp, "a", Left("embedding-change"), scope = List(own.sessionId))
      shared.revoke(b)
      progress(b, "a", 1, 0, 0)
      meaning(mcp, "a", Right(Set(ownPin.hit)))
      lexical(mcp, "a", ownPin)
    }
  }

  private def observeStanding(s: ContractStore, reader: String, expected: EmbeddingStanding.Visible): Unit = {
    val timing = ModelsTiming.production
    val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, s.config.indexingPolicy)
    var observed = Option.empty[MongoStandingRows.Cost]
    val standing = new MongoEmbeddingStanding(storage(s), s.catalog.preferred, preferences, timing.probeDeadline,
      timing.readDeadline, MongoStandingRows.production, cost => observed = Some(cost))
    val started = System.nanoTime()
    val read = standing.visible(reader)
    val micros = (System.nanoTime() - started) / 1000L
    assertEquals(read, expected)
    val cost = observed.get
    println(s"Mongo second-space admitted standing: work=${cost.work} bson=${cost.bson} elapsed_us=$micros")
  }
}

private[mongodb] object MongoSecondSpaceSearchWitness extends munit.Assertions {
  import MongoManifestSearchFixture.{readPieces, storage}

  final case class Held(id: UUID, view: ContentView, pin: ManifestPin) {
    def hit: (UUID, ContentView) = id -> view
  }

  /** A one-piece ordinary root. The sample digests the stored components in order, not the profile's declared width. */
  def held(s: ContractStore, reader: String, id: UUID, components: List[Double]): Held = {
    val view = s.archive.session(reader, id).view
    val chunks = storage(s).pageChunks(reader, id, 0, 2, Some(view), ReadBudget.unrestricted).chunks
    assertEquals(chunks.size, 1)
    val chunk = SessionProjection.pieceChunk(chunks.head)
    readPieces(s) { index =>
      val pin = index.manifestHead(id.toString).get.pin
      val expected = ManifestPiece(0, chunk.id, StageProgress.pieceDigest(chunk, Some(components)), true)
      assertEquals(index.manifestPieces(id.toString, pin, 0, 1), Vector(expected))
      Held(id, view, pin)
    }
  }
}
