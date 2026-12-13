package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.lang.management.ManagementFactory
import java.util.UUID
import scala.collection.mutable.ListBuffer

final class ClickHouseManifestSearchContractTest extends SearchIndexContract(ClickHouseManifestSearchFixture) {
  import ClickHouseManifestSearchFixture as Fixture
  import ManifestSearchAdapter.Piece

  private val noFilter = SearchFilter(None, None, None, None, Nil)
  private val east = ProblemPublicationFixtures.vector
  private def lexical(limit: Int) = SearchQuery("needle", SearchMode.Lexical, noFilter, limit, 0)
  private def tags(within: SessionScope) = TagSearchQuery("", noFilter, None, 10, within)
  private def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage

  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse manifest search start (load $load%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = {
    println(f"ClickHouse manifest search end (load $load%.2f): ${context.test.name}")
    super.afterEach(context)
  }

  private def request(project: String, producer: String): IngestRequest = {
    val base = Fixtures.snapshot()
    base.copy(source = base.source.copy(producerSessionId = producer), metadata = base.metadata.copy(project = Some(project), tags = List(project)))
  }
  private def published(store: ContractStore, owner: String, project: String, producer: String): UUID =
    Fixture.publish(store, owner, request(project, producer), List(Piece(s"needle $project", Nil, east))).sessionId

  private def narrowed(index: SearchIndex, within: SessionScope, expected: List[(UUID, String)]): Unit = {
    SearchMode.all.foreach { mode =>
      val query = lexical(10).copy(mode = mode)
      val result = index.search("a", query, within, Option.when(mode != SearchMode.Lexical)(east), ReadBudget.unrestricted)
      assertEquals((result.hits.map(_.session.id).toSet, result.total), (expected.map(_._1).toSet, expected.size), mode.toString)
    }
    val values = expected.map(_._2).sorted.map(Facet(_, 1))
    val facets = index.facets("a", noFilter, within, ReadBudget.unrestricted)
    assertEquals((facets.projects, facets.tags), (values, values))
    assertEquals(index.tags("a", tags(within)), values)
  }

  test("plain embedding progress does not need a Manifest install") {
    ClickHouseAdapter.withStore(Fixtures.config()) { store =>
      val request = Fixtures.snapshot()
      val id = store.archive.ingest("a", request).sessionId
      val claim = store.archive.claim(store.catalog.knownProfiles, ClaimScope.Owner("a"), 300).get
      assertEquals(claim.sessionId, id)
      assert(store.archive.publish(claim, Nil))
      assertEquals(store.search.embeddingProgress("a"), EmbeddingProgress(1, 0, 0))
    }
  }

  test("opening the dark reader cannot prepare a plain layout or bind another deployment") {
    ClickHouseFixture { fixture =>
      val config = Fixtures.config()
      val catalog = IndexProfileCatalog.current(config)
      val declaration = ArchiveDeclaration.of(config, catalog)
      val plain = fixture.storage(fixture.engine(), config)
      plain.start(declaration, _ => ())
      val (engine, wire) = fixture.recorded()
      val dark = ClickHouseStorage.withHeadWrites(engine, config, catalog, global, fixture.limits, UnitSeam.none, None, () => ())
      def open(profile: IndexProfile): SearchIndex =
        dark.manifestSearch(profile, ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock, _ => ())
      val mark = wire.requests.size
      val absent = intercept[StorageFailure](open(catalog.preferred))
      assertEquals((absent.failureClass, absent.state), (StorageFailureClass.Unavailable, Some("store-unavailable")))
      assert(!wire.requests.drop(mark).map(ClickHouseFixture.text).exists(text => text.startsWith("CREATE ") || text.startsWith("INSERT ")))
      dark.start(declaration, _ => ())
      val other = IndexProfileCatalog.current(config.copy(embedding = config.embedding.copy(revision = "another deployment"))).preferred
      assertEquals(intercept[DomainError](open(other)).code, "config")
      assertEquals(open(catalog.preferred).search("a", lexical(10), None).total, 0)
    }
  }

  test("native head naming shadows only the producer term of the readable union") {
    Fixture.store(Fixtures.config()) { store =>
      val kept = published(store, "b", "kept", "producer")
      val shadowed = published(store, "b", "shadowed", "producer")
      val unrelated = published(store, "b", "unrelated", "another")
      val within = SessionScope(List(kept, kept), List("producer", "producer"))
      val index = store.search
      narrowed(index, within, Nil)
      ManifestSearchAdapter.share(store, "b", "a")
      narrowed(index, within, List(kept -> "kept", shadowed -> "shadowed"))
      narrowed(index, SessionScope(List(unrelated), Nil), List(unrelated -> "unrelated"))

      val ownDraft = store.archive.ingest("a", request("draft", "producer")).sessionId
      val installedHead = Fixture.units(store).readSnapshot((_, _, _, heads) => heads.manifestHead(ownDraft.toString))
      assert(installedHead.nonEmpty)
      narrowed(index, SessionScope(Nil, List("producer")), Nil)
      narrowed(index, within, List(kept -> "kept"))
      assertEquals(index.embeddingProgress("a"), EmbeddingProgress(3, 0, 0))
      ManifestSearchAdapter.revoke(store, "b", "a")
      narrowed(index, within, Nil)
      assertEquals(index.embeddingProgress("a"), EmbeddingProgress(0, 0, 0))
    }
  }

  test("1,000 distinct readable names are allowed after shadowing and deduplication; 1,001 refuse whole") {
    Fixture.store(Fixtures.config()) { store =>
      val kept = published(store, "a", "kept", "crowd")
      val privateName = store.archive.ingest("b", request("private", "crowd")).sessionId
      // The many unpublished names need no jobs, staging or index entries; standing still checks each canonical source.
      Fixture.unpublishedNames(store, "a", request("draft", "crowd").source, 999)
      Fixture.probe(store) { (index, fetched) =>
        val within = SessionScope(List(kept, privateName), List("crowd"))
        narrowed(index, within, List(kept -> "kept"))
        ManifestSearchAdapter.share(store, "b", "a")
        narrowed(index, within.copy(sessionIds = List(kept, kept)), List(kept -> "kept"))
        val delivered = fetched()
        val charge = ListBuffer.empty[Long]
        val budget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = { charge += bytes; () } })
        val reads: List[() => Any] = SearchMode.all.map { mode => () =>
          index.search("a", lexical(10).copy(mode = mode), within, Option.when(mode != SearchMode.Lexical)(east), budget)
        } ++ List(() => index.facets("a", noFilter, within, budget), () => index.tags("a", tags(within), budget))
        reads.foreach(read => assertEquals(intercept[DomainError](read()).code, "invalid"))
        assertEquals(charge.toList, Nil)
        assertEquals(fetched(), delivered)
      }
    }
  }

  test("real standing distinguishes a same-width retarget, an unknown descriptor and an annotation-only start") {
    val config = Fixtures.config()
    Fixture.store(config) { original =>
      val old = Set(published(original, "a", "old-one", "first"), published(original, "a", "old-two", "second"))
      assertEquals(original.search.embeddingProgress("a"), EmbeddingProgress(2, 0, 0))
      val next = config.copy(embedding = config.embedding.copy(revision = "same-width replacement space"))
      val store = original.under(next)
      val index = store.search
      val waiting = store.archive.claim(store.catalog.knownProfiles, ClaimScope.Owner("a"), 300).get
      assert(old(waiting.sessionId))
      store.archive.fail(waiting, "annotation-decision-unmatched", IndexingStage.Annotation)
      val fresh = published(store, "b", "fresh", "third")
      ManifestSearchAdapter.share(store, "b", "a")
      assertEquals(index.embeddingProgress("a"), EmbeddingProgress(1, 1, 1))
      val empty = SessionScope(List(UUID.randomUUID()), Nil)
      def semantic(index: SearchIndex, mode: SearchMode, scope: SessionScope): SearchResult =
        index.search("a", lexical(10).copy(mode = mode), scope, Some(east), ReadBudget.unrestricted)
      val modes = List(SearchMode.Semantic, SearchMode.Hybrid)
      modes.foreach(mode => assertEquals(intercept[DomainError](semantic(index, mode, empty)).code, "embedding-change"))

      // The shared owner's descriptor is missing while the reader still has genuine pending work.
      store.retarget("b", "unknown fixture descriptor")
      modes.foreach(mode => assertEquals(intercept[DomainError](semantic(index, mode, empty)).code, "unavailable"))
      ManifestSearchAdapter.revoke(store, "b", "a")
      modes.foreach(mode => assertEquals(intercept[DomainError](semantic(index, mode, empty)).code, "embedding-change"))
      ManifestSearchAdapter.share(store, "b", "a")
      store.retarget("b", store.catalog.preferred.profile)
      modes.foreach(mode => assertEquals(intercept[DomainError](semantic(index, mode, empty)).code, "embedding-change"))
      val pending = store.archive.claim(store.catalog.knownProfiles, ClaimScope.Owner("a"), 300).get
      assertEquals(Set(waiting.sessionId, pending.sessionId), old)
      store.archive.fail(pending, "annotation-decision-unmatched", IndexingStage.Annotation)
      assertEquals(index.embeddingProgress("a"), EmbeddingProgress(1, 0, 2))
      assertEquals(index.search("a", lexical(10), None).hits.map(_.session.id).toSet, old + fresh)
      modes.foreach(mode => assertEquals(semantic(index, mode, SessionScope.none).hits.map(_.session.id), List(fresh)))
      old.foreach(id => assertEquals(store.vectorWidths(id), Set(config.embedding.dimensions)))
      assertEquals(store.vectorWidths(fresh), Set(next.embedding.dimensions))

      val annotation = next.copy(annotation = next.annotation.copy(revision = "new annotation, same embedding"))
      val annotated = store.under(annotation).search
      assertEquals(annotated.embeddingProgress("a"), EmbeddingProgress(1, 0, 2))
      modes.foreach(mode => assertEquals(semantic(annotated, mode, SessionScope.none).hits.map(_.session.id), List(fresh)))
    }
  }

  test("a real standing and rank snapshot delivers ten hits and refuses eleven before reading bodies") {
    Fixture.store(Fixtures.config()) { store =>
      val ids = (1 to 11).map(i => published(store, "a", s"candidate-$i", s"source-$i")).toSet
      Fixture.measuredReader(store) { (index, fetched, wire) =>
        def measure[A](phase: String)(read: => A): A = {
          val mark = wire.requests.size
          val before = load
          val start = System.nanoTime()
          try read finally {
            val elapsed = (System.nanoTime() - start) / 1e9
            val requests = wire.requests.drop(mark)
            val standing = requests.count(ClickHouseFixture.text(_).contains("FROM standing_rows"))
            println(f"ClickHouse joined semantic $phase: $elapsed%.3fs (load $before%.2f -> $load%.2f); ${requests.size} wire statements, $standing standing")
          }
        }
        val query = lexical(10).copy(mode = SearchMode.Semantic)
        val result = measure("ten hits with eleven matches")(index.search("a", query, Some(east)))
        assertEquals((result.hits.size, result.total, result.countScope), (10, 11, SearchCountScope.CandidateWindow))
        assertEquals(result.hits.map(_.session.id), ids.toList.sortBy(_.toString).take(10))
        val delivered = fetched()
        assertEquals(delivered.count(_ == "chunk"), result.hits.size)
        measure("eleven-hit refusal") {
          assertEquals(intercept[DomainError](index.search("a", query.copy(limit = 11), Some(east))).code, "read-budget")
        }
        assertEquals(fetched(), delivered)
      }
    }
  }
}
