package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.mongodb.Doc

final class MongoSharedSearchTest extends munit.FunSuite {
  private val filter = SearchFilter(None, None, None, None, Nil)
  private val vector = List(1.0, 0.0, 0.0)
  private def started(body: MongoStorage => Unit): Unit = MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage.writing { unit =>
      List("a", "b").foreach(owner => Sharing.members.in(unit).insert(Doc("_id" -> Doc.text(owner), "user" -> Doc.text(owner), "group" -> Doc.text("shared"))))
    }
    body(storage)
  }
  private def request(producer: String): IngestRequest = {
    val base = Fixtures.snapshot()
    base.copy(source = base.source.copy(producerSessionId = producer))
  }
  private def published(storage: MongoStorage, owner: String, producer: String): UUID = {
    val id = UUID.randomUUID()
    val piece = IndexedChunk(Chunk(UUID.randomUUID(), id, "needle", "summary", List(producer), Nil, 0.0), vector)
    storage.writing(MongoSearchCorpus.published(_, owner, id, request(producer), UUID.randomUUID(), storage.knownProfiles.head, List(piece)))
    id
  }

  test("a reader's producer name shadows shared sources before the scope is bounded, across search, facets and tags") { started { storage =>
    val shadowed = "shadowed"
    storage.writing { unit =>
      (0 until SessionScopePolicy.resolutionRows).foreach(_ => MongoSearchCorpus.source(unit, "a", UUID.randomUUID(), request(shadowed)))
    }
    val first = published(storage, "b", shadowed)
    val second = published(storage, "a", "second")
    val scope = SessionScope(Nil, List(shadowed, "second"))
    val q = SearchQuery("needle", SearchMode.Lexical, filter, 10, 0)
    assertEquals(storage.search("b", q, scope, None, ReadBudget.unrestricted).hits.map(_.session.id).toSet, Set(first, second))
    assertEquals(storage.facets("b", filter, scope, ReadBudget.unrestricted).tags.map(_.value).toSet, Set(shadowed, "second", "synthetic"))
    assertEquals(storage.tags("b", TagSearchQuery("", filter, None, 10, scope), ReadBudget.unrestricted).map(_.value).toSet, Set(shadowed, "second", "synthetic"))
    val oversized = SessionScope(Nil, List(shadowed))
    assertEquals(intercept[DomainError](storage.search("a", q, oversized, None, ReadBudget.unrestricted)).code, "invalid")
  }}

  test("an eligible shared source with an unknown target refuses semantic and hybrid search outside the scope, even without a publication") { started { storage =>
    val own = published(storage, "a", "own")
    storage.writing { unit =>
      MongoSearchCorpus.source(unit, "b", UUID.randomUUID(), request("shared"))
      Targets.put(unit, "b", OwnerTarget("unregistered", 1L))
    }
    val scope = SessionScope(List(own), Nil)
    def search(mode: SearchMode): SearchResult = storage.search("a", SearchQuery("needle", mode, filter, 10, 0), scope, Some(vector), ReadBudget.unrestricted)
    val modes = List(SearchMode.Semantic, SearchMode.Hybrid)
    modes.foreach(mode => assertEquals(intercept[DomainError](search(mode)).code, "unavailable"))
    published(storage, "b", "published-shared")
    modes.foreach(mode => assertEquals(intercept[DomainError](search(mode)).code, "unavailable"))
    storage.accounts.write(_.accounts.indexing(IndexingService.Chronicle, Fixtures.config().indexingPolicy).setChoice("b", IndexingChoice.Disable))
    modes.foreach(mode => assertEquals(search(mode).hits.map(_.session.id), List(own)))
  }}
}
