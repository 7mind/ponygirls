package chronicle.storage.mongodb

import chronicle.{IndexProfileCatalog, PiecesCarryContract, PiecesCarryFixture, PiecesPreparation, PiecesPreparationJournal, PublicationPieces, SpaceForm, StorageFailure, StorageFailureClass}

final class MongoPiecesCarryTest extends PiecesCarryContract(MongoPiecesFixture) {
  test("a reopened writer resumes a nonfinal seal and the child carries from that installed pin") { MongoFixture { database =>
    import PiecesCarryFixture.{Line, OrdinaryVector, Trace, config}
    import PiecesPreparationJournal.{Key, Receipt, State}
    val catalog = IndexProfileCatalog.current(config)
    val fixture = new MongoPiecesFixture.Case(database, config, catalog)
    val count = PiecesPreparation.WorkingRows + 7
    val line = new Line(fixture, config, OrdinaryVector, Vector(count, count + 1), faithful = true)
    val root = line.next(1)
    val offered = line.root(root, count, Vector(0, count - 2))
    val trace = new Trace(64)
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("lost nonfinal seal response"))
    trace.committed = () => if (trace.seals > 0 && !trace.sealedVersion) throw lost
    assert(intercept[StorageFailure](fixture.traceCarry(trace)(fixture.archive.publishProblems(root, offered))) eq lost)
    val key = Key(line.session, fixture.staged(root))
    val checkpoint = line.history(key).last
    assertEquals(checkpoint.state, State.Preparing)
    assert(checkpoint.checked > 0)
    assertEquals(line.head, None)
    val reopened = fixture.opened(config, catalog)
    val resume = new Trace(64)
    assert(fixture.traceCarry(resume)(reopened.publishProblems(root, offered)))
    assertEquals(resume.sealRequests.head, checkpoint.stage.get -> checkpoint.checked)
    val pin = line.head.get.pin
    assertEquals(line.history(key).last.receipt, Some(Receipt.Installed(pin)))
    val c = line.next(2)
    val next = new Trace(64)
    assert(fixture.traceCarry(next)(reopened.publishProblems(c, line.child(c, count + 1, Vector(0, count), Vector.empty))))
    assertEquals(next.begins.head.parent, Some(pin))
    assert(next.parts.exists(_.parentFirst.isDefined))
  }}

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
