package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import scala.concurrent.duration.*

/** The binding of a staged generation on the MongoDB storage: what a run's staged generation is continued under, and
  * what the same run's next claim does to one that is not. This is why a queued flat stage of another store is not
  * imported (`PostgresToMongoQueuedFlatStageTest`): the stage must be bound to its run and to the horizon in force, and
  * a stage that is not is abandoned together with the work that it accepted. */
final class MongoTransferPublicationStageTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 5.minutes
  private def keys(fixture: MongoFixture, collection: Collection): Vector[String] = fixture.db.rows(collection.name).map(_.getString("_id").getValue)

  test("a staged generation that is not bound to the horizon in force is abandoned by its own run's next claim, with the work that it accepted; one that is bound is continued") { MongoFixture { fixture =>
    val faults = new StoreFaults
    val storage = started(fixture, seam = faults)
    val outline = (session: UUID) => Outline.root(session, pieces = 1100, perPassage = 4, perWindow = 50, "root")
    // A run that a part of its passages was recorded for, then stopped.
    def stopped(owner: String) = {
      val made = source(storage, owner)
      val claim = claimed(storage, owner)
      faults.arm(StoreFault(StoreOperation.StagePassages(200), StorageFailureClass.DeadlineExceeded, FaultEffect.Refused, 1))
      assertEquals(tried(storage.publishProblems(claim, rootRows(claim, outline(made.session)))), Left(StorageFailureClass.DeadlineExceeded))
      val staged = stagedOf(storage, claim).getOrElse(fail("the stopped publication staged nothing"))
      val accepted = keys(fixture, PassageDocs.collection).count(_.startsWith(staged.generation.toString))
      assert(accepted > 0 && staged.rows && staged.step > 0 && staged.horizon == horizon, s"$accepted passages at step ${staged.step}")
      (made, claim, staged, accepted)
    }

    val (kept, keptClaim, keptStage, _) = stopped("a")
    val again = rootRows(keptClaim, outline(kept.session))
    assert(storage.publishProblems(keptClaim, again))
    assertEquals(again.asked.toList, List(s"passages from ${keptStage.step}", "pieces from 0"))
    assertEquals(viewOf(storage, kept.session).generationId, Some(keptStage.generation))

    val (lost, lostClaim, lostStage, accepted) = stopped("b")
    // The same document of the same run, bound to another horizon than the one in force: any other, as no horizon at all
    // (a stage of a release before it) cannot be stored on this store.
    storage.writing(unit => StagedDocs.advance(unit, lostStage.copy(horizon = horizon + 1)))
    val epoch = storage.reading(Epochs.security)
    val repeat = rootRows(lostClaim, outline(lost.session))
    assert(storage.publishProblems(lostClaim, repeat))
    val view = viewOf(storage, lost.session)
    assertEquals(repeat.asked.toList, List("passages from 0", "pieces from 0"))
    assertNotEquals(view.generationId, Some(lostStage.generation))
    assertEquals(storage.reading(Epochs.security) - epoch, 1L)
    assertEquals((storage.reading(Generations.get(_, lostStage.generation)), stagedOf(storage, lostClaim)), (None, None))
    assertEquals(keys(fixture, PassageDocs.collection).count(_.startsWith(lostStage.generation.toString)), 0, s"the $accepted accepted passages")
    assertEquals(read(storage, lost.session, view, "b"), outline(lost.session).content)
  }}
}
