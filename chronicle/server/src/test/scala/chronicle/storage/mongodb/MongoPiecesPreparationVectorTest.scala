package chronicle.storage.mongodb

import chronicle.*

final class MongoPiecesPreparationVectorTest extends munit.FunSuite {
  test("physical Float32 non-finiteness refuses only the pieces projection") { MongoFixture { fixture =>
    import PiecesPreparationContract.{Owner, claim, request, rows}
    import PiecesPreparationJournal.{Key, Reason}
    val config = Fixtures.config()
    val f = new MongoPiecesFixture.Case(fixture, config, IndexProfileCatalog.current(config))
    val id = f.archive.ingest(Owner, request(1, None, 0)).sessionId
    val c = claim(f, config)
    assert(f.archive.publishProblems(c, rows(c, 0, List(Double.NaN, 0.0, 0.0))))
    val view = f.archive.session(Owner, id).view
    assertEquals(f.archive.pageChunks(Owner, id, 0, 10, Some(view)).total, 1)
    assertEquals(f.joined((j, _) => j.latest(Key(id, view.generationId.get)).flatMap(_.reason)), Some(Reason.Vector))
    assertEquals(f.readIndex((pieces, _) => pieces.manifestHead(id.toString)), None)
  }}
}
