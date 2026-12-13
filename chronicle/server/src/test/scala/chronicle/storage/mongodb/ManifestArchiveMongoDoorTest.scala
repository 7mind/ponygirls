package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import ponygirls.retrieval.RetrievalUnit

final class ManifestArchiveMongoDoorTest extends munit.FunSuite with ClauseSearchFixtures {
  test("a native publication installed by the jobless fill serves its published witness") { MongoFixture { db =>
    import PiecesPreparationContract.{Owner, claim as take, request, rows}
    val config = PiecesCarryFixture.config
    val catalog = IndexProfileCatalog.current(config)
    val f = new MongoPiecesFixture.Case(db, config, catalog)
    val id = f.archive.ingest(Owner, request(1, None, 0)).sessionId
    val taken = take(f, config)
    assert(f.withoutPreparation(f.archive.publishProblems(taken, rows(taken, 2, east))))
    val view = f.archive.session(Owner, id).view
    val index = ManifestArchiveMongoDoorAdapter.door(f.archive, config, catalog.preferred)
    val q = card("mode:lexical firstwinner")
    assertEquals(searched(index, q, Owner).page.rows, Nil)
    assertEquals(PiecesFill.run(id, new MongoPiecesFill(f.archive, catalog, id), RetrievalUnit.MaxManifestPieces),
      PiecesFill.Outcome.Installed)
    val found = searched(index, q, Owner)
    assertEquals((found.page.rows.map(_.head.id), found.page.total), (List(id), 1L))
    assertEquals(row(found, id).matchedView, Some(view))
    assert(places(found, id).exists(m => m.view == view && m.kind == ArchiveMatchKind.Literal))
  }}
}
