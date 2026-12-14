package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.retrieval.StageToken
import scala.concurrent.ExecutionContext

final class MongoHeldRestorePreparationContractTest
    extends MongoHeldRestorePreparationCases(new MongoHeldRestorePreparationContractFixture.Backend)

private abstract class MongoHeldRestorePreparationCases(backend: MongoHeldRestorePreparationContractFixture.Backend)
    extends HeldRestorePreparationContract(backend) with PhysicallyReclaimedHeldRestoreCases {
  import MongoHeldRestorePreparationContractFixture as Fixture

  private def mongo(a: SessionArchive): MongoStorage = a.asInstanceOf[MongoStorage]
  def lane(a: SessionArchive): HeldRestoreWork.Lane = backend.lane(a)
  def maintenance(a: SessionArchive): Unit = {
    val upkeep = mongo(a).maintenance
    (upkeep.sweepStaged *> upkeep.collectIndex).unsafeRunSync()
  }
  // Ordinary upkeep processes the last-reference stage work on these plants; the contract probes
  // the exact saved payload address on both sides of it.
  def completePhysicalCollection(a: SessionArchive, token: StageToken): Unit = ()
  def firstPart(a: SessionArchive, token: StageToken): () => Boolean = Fixture.firstPart(mongo(a), token)
  def ordinals(a: SessionArchive, generation: UUID, count: Int): Vector[Option[Int]] = Fixture.ordinals(mongo(a), generation, count)
  def damagePosting(a: SessionArchive, chunk: UUID): Unit = Fixture.damagePosting(mongo(a), chunk)
  def changeHeldLeaf(a: SessionArchive, id: UUID): () => (() => Unit) = Fixture.changeHeldLeaf(mongo(a), id)
  def clearDisabledTarget(a: SessionArchive): Unit = Fixture.clearDisabledTarget(mongo(a))

  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("MongoDB restore preparation elapsed time and host load", t => t.withBody(() => {
      val host = ManagementFactory.getOperatingSystemMXBean
      val load = host.getSystemLoadAverage
      val start = System.nanoTime()
      t.body().andThen { case _ =>
        println(f"MongoDB restore preparation ${t.name}: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
      }(ExecutionContext.parasitic)
    }))
}
