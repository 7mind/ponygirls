package chronicle.storage.mongodb

import chronicle.*
import chronicle.PiecesPreparationContract.{Fixture as PublicationFixture, Owner, request}
import java.lang.management.ManagementFactory
import java.util.UUID

/** The store-neutral held verifier contract, whole, on MongoDB's Piece layout: the verifier lane is a fresh
  * `MongoHeldReading.open` over the kept deployment of each archive, the switch its real switch, and every plant is
  * damage to MongoDB's own stored documents, read back through [[MongoHeldVerifyPlants]] before the verifier runs. */
final class MongoHeldSearchVerifyContractTest private (backend: MongoHeldMixedBackend) extends HeldSearchVerifyContract(backend) with HeldInventoryKeepsDamagedPostingReady {
  def this() = this(new MongoHeldMixedBackend)
  private val plants = new MongoHeldVerifyPlants(backend)

  protected def verifyLane(a: SessionArchive): HeldSearchVerify.Lane = {
    val deployment = backend.world.deployment(a)
    MongoHeldReading.open(deployment.storage, deployment.catalog, deployment.kept)
  }
  protected def switchLane(a: SessionArchive): HeldRestoreSwitch.Lane = backend.world.deployment(a).switch
  protected def dropPosting(a: SessionArchive, id: UUID): Unit = plants.dropPosting(a, id)
  protected def changeIndex(a: SessionArchive, receipt: HeldRestoreJournal.Receipt, damage: String): Unit = plants.changeIndex(a, receipt, damage)
  protected def beforeProof(a: SessionArchive, generation: UUID, count: Int): Unit = plants.beforeProof(a, generation, count)
  protected def legacyState(a: SessionArchive, generation: UUID): Any = plants.legacyState(generation)

  /** MongoDB's seal is opaque (it consumes piece and pair cursors), so the neutral installer cannot install a head;
    * the fixture's own `verifyPlantHead` does, and its one joint unit is granted a pieces switch for every head. */
  override protected def installHeads(f: PublicationFixture, sources: UUID*): Unit = {
    val before = plants.heads()
    backend.world.active.storage.searchUnits.get.writeJoined(MongoSearchUnits.Switches(pieces = sources.size, heads = 2)) { (_, _, pieces, _) =>
      sources.foreach(id => f.verifyPlantHead(pieces, Owner, id, 1, request(1, None, 0)))
    }
    plants.sawHeads(before, sources)
  }

  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("MongoDB held verify elapsed time and host load", t => t.withBody(() => {
      val host = ManagementFactory.getOperatingSystemMXBean
      val load = host.getSystemLoadAverage
      val start = System.nanoTime()
      try t.body() finally println(f"MongoDB held verify contract [${t.name}]: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
    }))
}
