package chronicle

import ponygirls.retrieval.RetrievalUnit

final class MemorySearchVerifyTest extends SearchVerifyContract(MemoryPiecesPreparationFixture) {
  test("a verifier page exposes only read views and cannot swallow a following page") {
    import PiecesPreparationContract.{Owner,request}
    import SearchVerify.Namespace
    val config=PiecesCarryFixture.config
    MemoryPiecesPreparationFixture.use(config,SpaceForm.Piece) { fixture =>
      val ids=List.fill(SearchVerify.SourcePage+1)(fixture.archive.ingest(Owner,request(1,None,0)).sessionId).sortBy(_.toString)
      val lane=fixture.verifyLane(fixture.archive,config)
      val first=lane.read { at =>
        Namespace.values.foreach(ns => assert(!at.index(ns).isInstanceOf[RetrievalUnit]))
        at.sources(None).map(_.id)
      }
      assertEquals(first,ids.init)
      assertEquals(lane.read(_.sources(first.lastOption).map(_.id)),List(ids.last))
    }
  }
}
