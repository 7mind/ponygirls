package chronicle.storage.mongodb

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID

final class MongoHeldOmissionContractTest extends HeldOmissionContract(MongoHeldOmissionContractFixture,MongoHeldOmissionContractFixture) with PendingWriterRecovery {
  import PiecesPreparationContract.{Fixture as PublicationFixture,rows}
  private val fixture = MongoHeldOmissionContractFixture

  override protected val config: Config = MongoHeldFixture.config
  override protected def deploy(f: PublicationFixture): SessionArchive = fixture.deploy(next)
  protected def lane(a: SessionArchive): HeldRestoreSwitch.Lane = fixture.lane(a)
  protected def reconciliation(a: SessionArchive): HeldOmissionReconcile.Lane = fixture.reconciliation(a)
  protected def holdWriter(a: SessionArchive,id: UUID)(work: => Unit): Unit = fixture.holdWriter(id)(work)
  protected def omitted(f: PublicationFixture,a: SessionArchive,c: Claim): Boolean =
    fixture.countLimited(a)(a.publishProblems(c,rows(c,1,List(3d,4d,0d))))
  protected def lose(f: PublicationFixture,a: SessionArchive,c: Claim,commit: Boolean,failure: StorageFailure)(ended: () => Unit): Boolean =
    fixture.lose(a,commit,failure)(ended)(omitted(f,a,c))
  protected def changePublishedCount(a: SessionArchive,id: UUID,generation: UUID,before: Int,after: Int): Unit =
    fixture.changePublishedCount(id,generation,before,after)

  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("MongoDB omission elapsed time and host load",t => t.withBody(() => {
      val host = ManagementFactory.getOperatingSystemMXBean
      val load = host.getSystemLoadAverage
      val start = System.nanoTime()
      try t.body() finally println(f"MongoDB held omission [${t.name}]: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
    }))
}
