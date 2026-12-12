package chronicle.storage.mongodb

import chronicle.{PiecesCarryContract, PiecesCarryFixture, PublicationPieces, SpaceForm}

final class MongoPiecesCarryTest extends PiecesCarryContract(MongoPiecesFixture) {
  test("a physical candidate tag page advances past a removed predecessor tag") {
    import PiecesCarryFixture.{Line, OrdinaryVector, config}
    import PublicationPieces.*
    MongoPiecesFixture.use(config, SpaceForm.Piece) { fixture =>
      val line = new Line(fixture, config, OrdinaryVector, Vector(3, 4), faithful = true)
      val root = line.next(1)
      assert(fixture.archive.publishProblems(root, line.root(root, 3, Vector(0))))
      val child = line.next(2)
      var observed = false
      assert(fixture.afterCommit(() => if (!observed) fixture.read { reader =>
        val plan = reader.plan(candidate(child))
        val page = reader.tags(plan, None, 1)
        assertEquals(page, TagPage(Vector.empty, Some("r1")))
        assertEquals(reader.tags(plan, page.next, 1), TagPage(Vector("r2"), None))
        observed = true
      })(fixture.archive.publishProblems(child, line.child(child, 4, Vector(0), Vector.empty))))
      assert(observed)
    }
  }
}
