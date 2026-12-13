package chronicle.storage.mongodb

import chronicle.{ArchiveDeclaration, Fixtures, IndexProfileCatalog}
import ponygirls.retrieval.RetrievalError
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoSearchRestartTest extends munit.FunSuite {
  test("bare start on a joined handle is not preparation of the search layout") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val catalog = IndexProfileCatalog.current(config)
    val storage = MongoStorage.withSearchUnits(fixture.store(), config, catalog, Limits.production, UnitSeam.none,
      MongoSearchUnits.Hooks.none, MongoFilePlacement.Native)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    assert(!fixture.collections.contains(MongoPiecesJournalDocs.collection.name))
    assert(!fixture.collections.contains(MongoRetrieval.Layouts))
    val refusal = intercept[RetrievalError](storage.searchUnits.get.readForFill((_, _, pieces, _) => pieces.manifestHead("absent")))
    assertEquals(refusal.code, "config")
  }}
}
