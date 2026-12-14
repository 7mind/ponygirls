package chronicle.storage.mongodb

import chronicle.{HeldPiecesProducer, HeldPiecesProofContract, HeldPiecesWork, IndexProfileCatalog, SessionArchive}
import ponygirls.retrieval.HeldOrdinal
import java.lang.management.ManagementFactory
import java.util.UUID

final class MongoHeldProofLegTest extends HeldPiecesProofContract(MongoHeldProofLegFixture) {
  import MongoHeldProofLegFixture as Fixture
  import HeldPiecesProofContract.EvidenceDamage

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"MongoDB held proof start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"MongoDB held proof end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)

  protected def store(a: SessionArchive): HeldPiecesWork.Store = Fixture.deployment(a).proof
  protected def ties(a: SessionArchive, g: UUID): Vector[Option[Int]] = Fixture.ties(a, g)
  protected def change(a: SessionArchive, session: UUID, generation: UUID, piece: UUID, damage: String): () => Unit =
    Fixture.damage(a, session, generation, piece, EvidenceDamage.values.find(_.label == damage).get)
  protected def replaceRevisionBinding(a: SessionArchive, id: UUID, revision: Int, replacement: UUID): Unit =
    Fixture.replaceRevisionBinding(a, id, revision, replacement)

  test("a restarted proof retains an absent legacy tie and a non-slot tie") {
    Fixture.owned(config, IndexProfileCatalog.current(config)) { f =>
      val held = plant(f, 2)
      MongoHeldServingFixture.seedTies(f.archive.storage, held.generation)
      val declared = ties(f.archive, held.generation)
      assertEquals(declared, Vector(None, Some(37)))
      val active = f.start(next)
      val seal = proof(new HeldPiecesProducer(store(active)), held.id, 2)
      val cold = new HeldPiecesProducer(store(f.reopen(next)))
      assertEquals(proof(cold, held.id, 1), seal)
      val saved = cold.withSeal(seal)(_.pieces(0, 2))
      assertEquals(saved.map(_.ordinal), declared.map(HeldOrdinal.Legacy.apply))
      assertEquals(saved.map(_.components), Vector.fill(2)(Some(offered.map(_.toFloat.toDouble))))
    }
  }
}
