package chronicle.storage.mongodb

import chronicle.{DomainError, HeldPiecesProducer, HeldPiecesProofContract, HeldPiecesWork, IndexProfileCatalog, SessionArchive}
import ponygirls.retrieval.HeldOrdinal
import java.lang.management.ManagementFactory
import java.util.UUID
import scala.util.{Failure, Success, Try}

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
      val cold = new HeldPiecesProducer(store(f.reopen(active)))
      assertEquals(proof(cold, held.id, 1), seal)
      val saved = cold.withSeal(seal)(_.pieces(0, 2))
      assertEquals(saved.map(_.ordinal), declared.map(HeldOrdinal.Legacy.apply))
      assertEquals(saved.map(_.components), Vector.fill(2)(Some(offered.map(_.toFloat.toDouble))))
    }
  }

  test("a detached page returns the bits the seal committed or refuses as stale, never a replaced vector") {
    Fixture.owned(config, IndexProfileCatalog.current(config)) { f =>
      val held = plant(f, 1)
      val producer = new HeldPiecesProducer(store(f.start(next)))
      val seal = proof(producer, held.id, 1)
      val committed = producer.withSeal(seal)(_.pieces(0, 1))
      var undo = () => ()
      try producer.withSeal(seal) { read =>
        undo = Fixture.replaceVector(f.competing, held.generation, 0, Array(0.0f, 1.0f, 0.0f))
        Try(read.pieces(0, 1)) match {
          case Success(page) => assertEquals(page, committed)
          case Failure(e: DomainError) => assertEquals(e.code, "stale-publication")
          case Failure(e) => throw e
        }
      } finally undo()
      assertEquals(producer.withSeal(seal)(_.pieces(0, 1)), committed)
    }
  }

  test("reopening a kept occurrence refuses once a later start superseded it, though the same space was started again") {
    Fixture.owned(config, IndexProfileCatalog.current(config)) { f =>
      val first = f.start(next)
      val _ = f.start(config)
      val again = f.start(next)
      assertEquals(intercept[DomainError](f.reopen(first)).code, "config")
      val _ = f.reopen(again)
    }
  }

  test("one detached page of a sealed publication at the proof's whole stated fit") {
    Fixture.owned(config, IndexProfileCatalog.current(config)) { f =>
      val size = MongoHeldPiecesInventory.PostingRows
      val held = plant(f, size)
      val producer = new HeldPiecesProducer(store(f.start(next)))
      val seal = proof(producer, held.id, 128)
      assertEquals(seal.binding.count, size)
      val start = System.nanoTime()
      var pageOnly = 0L
      val page = producer.withSeal(seal) { read =>
        val inner = System.nanoTime()
        val page = read.pieces(0, 128)
        pageOnly = System.nanoTime() - inner
        page
      }
      val whole = System.nanoTime() - start
      println(f"MongoDB held detached page: $size words, ${page.size} pieces: ${pageOnly / 1e9}%.3f s in the page, ${whole / 1e9}%.3f s with entry; load ${os.getSystemLoadAverage}%.2f")
      assertEquals(page.size, 128)
    }
  }
}
