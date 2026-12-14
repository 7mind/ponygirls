package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import scala.concurrent.duration.*

/** The whole store-neutral held verifier contract on ClickHouse's shipped verifier ([[ClickHouseHeldSearchVerify]] over
  * [[ClickHouseHeldReading]], with the contract's two-row pages), as several classes that select its cases by name prefix;
  * the last takes every case that no other selects. Every plant is made and read back by [[ClickHouseHeldVerifyLegFixture]]. */
sealed abstract class ClickHouseHeldVerifyLegTest private[clickhouse] (backend: ClickHouseHeldVerifyLegFixture,
    part: Option[ClickHouseHeldVerifyLegTest.Part]) extends HeldSearchVerifyContract(backend, ClickHouseHeldVerifyLegFixture.invocation) {
  // The Restores class holds the leg's longest case, "restores Piece/4 …": 100.4 s at a host load of 36 on 14 December 2026,
  // the largest of six completed runs (others ran through loads of 40 to 95). Three times that, rounded up to 15 s (Q626).
  // The next longest case, of the Stable class (97.8 s), stays within the leg bound. Set by the coordinator.
  override val munitTimeout =
    if (part.contains(ClickHouseHeldVerifyLegTest.Part.Restores)) 315.seconds else ClickHouseAdapter.LegBound

  protected def verifyLane(a: SessionArchive): HeldSearchVerify.Lane = backend.verifyLane(a)
  protected def switchLane(a: SessionArchive): HeldRestoreSwitch.Lane = backend.switchLane(a)
  protected def dropPosting(a: SessionArchive, id: UUID): Unit = backend.dropPosting(a, id)
  protected def changeIndex(a: SessionArchive, receipt: HeldRestoreJournal.Receipt, damage: String): Unit = backend.changeIndex(a, receipt, damage)
  protected def beforeProof(a: SessionArchive, generation: UUID, count: Int): Unit = backend.beforeProof(a, generation, count)
  protected def legacyState(a: SessionArchive, generation: UUID): Any = backend.legacyState(a, generation)

  /** The neutral installer, in one joint unit of the fixture, with the heads read back as ClickHouse stores them. */
  override protected def installHeads(f: PiecesPreparationContract.Fixture, sources: UUID*): Unit = {
    val before = backend.heads()
    super.installHeads(f, sources*)
    backend.sawHeads(before, sources)
  }

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseHeldVerifyLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  private val started = new ThreadLocal[Long]
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    started.set(System.nanoTime())
    println(f"held verify leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"held verify leg end (load ${os.getSystemLoadAverage}%.2f, ${(System.nanoTime() - started.get) / 1e9}%.1f s): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHouseHeldVerifyLegTest.Part.*

final class ClickHouseHeldVerifyLegRestoresTest extends ClickHouseHeldVerifyLegTest(new ClickHouseHeldVerifyLegFixture, Some(Restores))
final class ClickHouseHeldVerifyLegInstalledTest extends ClickHouseHeldVerifyLegTest(new ClickHouseHeldVerifyLegFixture, Some(Installed))
final class ClickHouseHeldVerifyLegCarriedTest extends ClickHouseHeldVerifyLegTest(new ClickHouseHeldVerifyLegFixture, Some(Carried))
final class ClickHouseHeldVerifyLegStableTest extends ClickHouseHeldVerifyLegTest(new ClickHouseHeldVerifyLegFixture, Some(Stable))
final class ClickHouseHeldVerifyLegMovementTest extends ClickHouseHeldVerifyLegTest(new ClickHouseHeldVerifyLegFixture, Some(Movement))
final class ClickHouseHeldVerifyLegRemainderTest extends ClickHouseHeldVerifyLegTest(new ClickHouseHeldVerifyLegFixture, None)

private object ClickHouseHeldVerifyLegTest {
  enum Part(val prefixes: List[String]) {
    case Restores extends Part(List("restores"))
    case Installed extends Part(List("changed installed"))
    case Carried extends Part(List("the carried", "both walks"))
    case Stable extends Part(List("a stable", "a held proof", "a historical"))
    case Movement extends Part(List("a purge", "a new published", "a publication that", "a source that"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}

/** What this store answers beside the common contract, and the one finding its verifier raises from two walks. */
final class ClickHouseHeldVerifyLegNativeTest extends munit.FunSuite {
  import HeldSearchVerify.{Address, Finding}
  import HeldSearchVerify.Result.{HeldOmission, Legacy, Missing}
  import PiecesPreparationContract.{Marker, Owner, claim, request, rows}
  override val munitTimeout = ClickHouseAdapter.LegBound

  private val config = PiecesCarryFixture.config
  private val next = config.copy(embedding = config.embedding.copy(revision = "held-verify-other-space"))
  private val components = List(3d, 4d, 0d)

  private def run(backend: ClickHouseHeldVerifyLegFixture, a: SessionArchive): (Boolean, List[Finding]) = {
    val found = scala.collection.mutable.ListBuffer.empty[Finding]
    val clean = ClickHouseHeldVerifyLegFixture.invocation(backend.verifyLane(a), cats.effect.IO.unit, f => { found += f; () }).unsafeRunSync()
    (clean, found.toList)
  }

  // This store's inventory answers a damaged posting as a bad subject: the preparation writes no proof, only the fill walk records
  // the omission, and a bad subject's omission is exact by its reason alone, so the other stores' transient CheckpointMoved
  // (policy changed, walk not yet run again) does not occur here.
  test("a held proof omission is missing until the earlier-space fill walk records it, and stays reported when the owner's consent changes") {
    val backend = new ClickHouseHeldVerifyLegFixture
    backend.use(config, SpaceForm.Piece) { f =>
      val id = f.archive.ingest(Owner, request(3, None, 0)).sessionId; val c = claim(f, config)
      assert(f.withoutPreparation(f.archive.publishProblems(c, rows(c, 2, components))))
      val piece = f.legacy(id, Marker).head._2
      val generation = f.archive.session(Owner, id).view.generationId.get
      val a = f.startTransitionProfile(next)._1; backend.dropPosting(a, piece)
      val reason = HeldPiecesProof.Reason.Posting
      val where = Address.Publication(id.toString, None, None)
      val held = (false, List(Finding(where, HeldOmission(reason))))
      val h = backend.handle(a)
      def walked(): List[(UUID, HeldFillWalk.Result)] = {
        val walk = new ClickHouseHeldFillWalk(h.native, h.catalog, ClickHouseHeldReading.observe(h.native, h.catalog))
        val seen = scala.collection.mutable.ListBuffer.empty[(UUID, HeldFillWalk.Result)]
        HeldFillWalk.run(walk, 128, 40, 0)((key, result) => { seen += key -> result; () }).unsafeRunSync()
        seen.toList
      }
      // (i) the preparation omits, (ii) nothing is recorded yet
      assertEquals(HeldSearchVerifyContract.prepare(backend.switchLane(a), id, 8), HeldRestorePreparation.Outcome.Omitted(id, generation, reason))
      assertEquals(run(backend, a), (false, List(Finding(where, Missing))))
      // (iii) the walk records the omission, (iv) the verifier reports it
      assertEquals(walked(), List(id -> HeldFillWalk.Result.HeldOmission(reason)))
      assertEquals(run(backend, a), held)
      // (v) the owner's consent changes: the same finding; (vi) after the walk runs again: still that finding
      f.indexing(false)
      assertEquals(run(backend, a), held)
      assertEquals(walked().map(_._1), List(id))
      assertEquals(run(backend, a), held)
    }
  }

  // The source walk and the inverse walk raise one damaged posting identically, and that is one finding; the findings of two
  // publications differ in address and are both reported.
  test("a damaged posting is reported once for each installed publication that has one") {
    val backend = new ClickHouseHeldVerifyLegFixture
    backend.use(config, SpaceForm.Piece) { f =>
      val published = List(3, 4).map { count =>
        val id = f.archive.ingest(Owner, request(count, None, 0)).sessionId; val c = claim(f, config)
        assert(f.withoutPreparation(f.archive.publishProblems(c, rows(c, 2, components))))
        id -> f.legacy(id, Marker).head._2
      }
      val a = f.startTransitionProfile(next)._1; val lane = backend.switchLane(a)
      published.foreach { (id, _) =>
        HeldSearchVerifyContract.prepare(lane, id, 8) match {
          case p: HeldRestorePreparation.Outcome.Prepared => new HeldRestoreSwitch(lane).install(p)
          case other => fail(s"preparation refused: ${other.getClass.getSimpleName}")
        }
      }
      published.foreach((_, piece) => backend.dropPosting(a, piece))
      val (clean, found) = run(backend, a)
      assert(!clean)
      assertEquals(found.sortBy(_.address.toString),
        published.map((id, _) => Finding(Address.Publication(id.toString, None, None), Legacy(HeldPiecesProof.Reason.Posting))).sortBy(_.address.toString))
    }
  }
}
