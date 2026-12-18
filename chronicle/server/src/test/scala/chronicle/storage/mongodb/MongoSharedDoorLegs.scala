package chronicle.storage.mongodb

import cats.effect.{Clock, IO}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.lang.management.ManagementFactory
import java.util.{Locale, UUID}
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, MongoStore, Query}

final class ArchiveMutationMongoTest extends ArchiveMutationContract(ponygirls.storage.Store.Mongo) {
  override protected def mongoAdapter: StoreAdapter = ManifestArchiveMongoDoorAdapter
}

final class SearchMaintenanceMongoTest extends SearchMaintenanceContract(ManifestArchiveMongoDoorAdapter.maintenance)
  with MongoSharedDoorMeasurements

private[mongodb] trait MongoSharedDoorMeasurements extends munit.FunSuite {
  private def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage

  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"Mongo shared door start (load $load%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = {
    println(f"Mongo shared door end (load $load%.2f): ${context.test.name}")
    super.afterEach(context)
  }
}

private[mongodb] object MongoMaintenancePlant extends munit.Assertions {
  /** Unlike a user's redundant choice, this historical write explicitly advances the owner epoch while consent stays off. */
  def indexing(storage: MongoStorage, config: Config, owner: String, allowed: Boolean, epoch: Long): Unit =
    storage.writing { unit =>
      val service = IndexingService.Chronicle
      val policy = config.indexingPolicy
      val before = MongoAccounts.preference(unit, service, owner)
      Check(!allowed && !before.enabled(policy) && epoch > before.epoch, "test", "expected a later epoch with indexing still off")
      val prefs = MongoAccounts.preferenceDocuments(service, policy)
      unit.in(prefs.collection).put(Doc("_id" -> Doc.text(prefs.prefix + prefs.key(owner)), "choice" -> Doc.flag(allowed),
        "override" -> Doc.optional(Option.empty[Boolean])(Doc.flag), "epoch" -> Doc.long(epoch)))
      Epochs.indexingChanged(unit)
      val after = MongoAccounts.preference(unit, service, owner)
      Check(!after.enabled(policy) && after.epoch == epoch, "test", "the exact Off preference was not written")
    }

  /** A flat compatibility publication never had a lineage. Its tags live on the generation rather than in lineage counts. */
  def flat(storage: MongoStorage, claim: Claim, chunks: List[IndexedChunk]): UUID = {
    val id = UUID.randomUUID()
    val held = Runs.root(id)
    val generation = StoredGeneration(id, claim.sessionId, claim.profile, PassageFormat.ContextAwareProblems.toString,
      None, Some(claim.runId), Some(claim.jobId), claim.revision, 0, chunks.size, None, None, retired = false, Some(held))
    val tags = chunks.iterator.flatMap(_.chunk.tags).toSet
    val pointer = PublishedGeneration.Flat(id, claim.revision)
    val pieces = chunks.zipWithIndex.map { (indexed, ordinal) =>
      val piece = ProblemRows.Piece(0, ordinal, indexed.chunk, ProblemRows.Embedded.Accepted(indexed.vector), ProblemPassages.SourceSpan("", 0, 0, 0))
      PieceWrite.of(claim.owner, claim.sessionId, id, piece)
    }
    storage.writing { unit =>
      val source = Sources.get(unit, claim.sessionId).filter(s => s.owner == claim.owner && s.published.isEmpty)
        .getOrElse(throw DomainError("test", "the flat publication needs an unpublished source"))
      val job = JobDocs.get(unit, claim.jobId).filter(j => j.run == claim.runId && j.state == JobState.Running)
        .getOrElse(throw DomainError("test", "the flat publication needs a running job"))
      val revision = Content.description(unit, source.id, claim.revision, None).getOrElse(throw DomainError("test", "missing flat revision"))
      val row = GenerationDocs.withPublicationTags(GenerationDocs.document(generation, None), tags, MongoStore.DocumentBytes.toLong)
      PieceWrite.insert(unit, pieces)
      GenerationDocs.collection.in(unit).insert(row)
      Published.put(unit, Published.ofFlat(claim.owner, row, revision, tags, storage.limits.publications))
      Sources.publish(unit, source.id, Some(pointer))
      JobDocs.put(unit, job.copy(state = JobState.Complete, error = None, failureStage = None, until = None))
    }
    id
  }

  def searchable(storage: MongoStorage, search: SearchIndex, claim: Claim, generation: UUID): Unit = {
    storage.reading { unit =>
      val kept = GenerationDocs.get(unit, generation, None)
      assert(kept.exists(g => g.flat && g.lineageId.isEmpty), "the filled generation must still be flat")
      assertEquals(Sources.get(unit, claim.sessionId).flatMap(_.published), Some(PublishedGeneration.Flat(generation, claim.revision)))
    }
    val query = SearchQuery("planted", SearchMode.Lexical, SearchFilter(None, None, None, None, Nil), 10, 0)
    val result = search.search(claim.owner, query, None)
    val found = result.hits.map(hit => hit.session.id -> hit.session.view)
    val expected = List(claim.sessionId -> ContentView(claim.revision, Some(generation)))
    assertEquals((result.total, found), (1, expected), "shared lexical search before rebuild")
  }

  def searchRows(storage: MongoStorage): SearchRows = storage.reading { unit =>
    val words = Math.toIntExact(SearchDocs.words.in(unit).count(Doc(), None))
    val lineageTags = Math.toIntExact(TagCounts.counts.collection.in(unit).count(Doc(), None))
    val flatTags = GenerationDocs.collection.in(unit).all(Query.all).flatMap(GenerationDocs.publicationTags).map(_.size).sum
    SearchRows(words, lineageTags + flatTags)
  }
}

final class EmbeddingSpaceSearchCommonMongoTest extends EmbeddingSpaceSearchCommonContract(ManifestArchiveMongoDoorAdapter)
  with MongoSharedDoorMeasurements {
  import EmbeddingSpaceSearchCases.*

  override protected def routes(s: ContractStore): List[Route] = {
    val mcp = client(s)
    super.routes(s) ++ List(SearchMode.Semantic, SearchMode.Hybrid).flatMap { mode => List(
      Route(s"the MCP tool search_sessions, $mode", Reach.Embedded, (reader, _) => tool(mcp, reader, mode, Nil)),
      Route(s"the MCP tool search_sessions under a scope, $mode", Reach.Embedded, (reader, scope) => tool(mcp, reader, mode, scope)))
    }
  }

  private def client(s: ContractStore): Mcp = {
    val archive = s.archive.asInstanceOf[MongoStorage]
    val clock = ManifestSearchAdapter.clock
    val embedder = new Embedder {
      def query(owner: String, text: String): IO[List[Double]] = IO.pure(near)
      def documents(owner: String, text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("search embedded a document"))
    }
    val order = ActivityClaimOrderView.of(s.config)
    val app = TestApplication(archive, s.raws(4096), s.search, embedder, s.auth(s.config), s.epochs,
      TestCollectorProgress(archive.collectors, clock), s.archiveIndex, archive.activity(order, clock), archive.hints(order, clock), ModelFixtures.usage(s.config))
    new Mcp(app, new OperationRecord(logstage.IzLogger(), Clock[IO]),
      SearchDoor.SharedIndex(ManifestSearchAdapter.contractDeadline, SearchDoor.Scan.Exact))
  }

  private def tool(mcp: Mcp, reader: String, mode: SearchMode, scope: List[UUID]): Set[UUID] = {
    def text(value: String): Json = Json.fromString(value)
    val fields = List("query" -> text(word), "mode" -> text(mode.toString.toLowerCase(Locale.ROOT)), "limit" -> Json.fromInt(100))
    val scoped = Option.when(scope.nonEmpty)("sessionIds" -> Json.arr(scope.map(id => text(id.toString))*))
    val call = Json.obj("jsonrpc" -> text("2.0"), "id" -> Json.fromInt(1), "method" -> text("tools/call"),
      "params" -> Json.obj("name" -> text("search_sessions"), "arguments" -> Json.obj((fields ++ scoped)*)))
    val result = mcp.handle(Identity(UserInfo(reader, reader, List(Scope.Read)), false, "synthetic"), call)
      .unsafeRunSync().getOrElse(fail("the tool did not answer")).hcursor.downField("result")
    val payload = Wire.parse(result.downField("content").downArray.get[String]("text").fold(error => fail(error.toString), identity))
    if (result.get[Boolean]("isError").toTry.get) {
      val refusal = Wire.decode(Failure.codecJson, payload)
      throw DomainError(refusal.code, refusal.message)
    }
    Wire.decode(Result.codecJson, payload) match {
      case Result.Search(found) => hits(found)
      case other => fail(s"expected the MCP search result, got $other")
    }
  }
}
