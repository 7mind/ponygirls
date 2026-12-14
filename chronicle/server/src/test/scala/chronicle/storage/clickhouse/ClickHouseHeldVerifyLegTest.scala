package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID

/** The whole store-neutral held verifier contract on ClickHouse's shipped verifier ([[ClickHouseHeldSearchVerify]] over
  * [[ClickHouseHeldReading]], with the contract's two-row pages), as several classes that select its cases by name prefix;
  * the last takes every case that no other selects. Every plant is made and read back by [[ClickHouseHeldVerifyLegFixture]]. */
sealed abstract class ClickHouseHeldVerifyLegTest private[clickhouse] (backend: ClickHouseHeldVerifyLegFixture,
    part: Option[ClickHouseHeldVerifyLegTest.Part]) extends HeldSearchVerifyContract(backend, ClickHouseHeldVerifyLegFixture.invocation) {
  override val munitTimeout = ClickHouseAdapter.LegBound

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

/** The one answer this store gives that the common contract does not: the held-omission case of the contract
  * ("a held proof omission is reported until its authority moves") is pinned here with the same plants and sequence. */
final class ClickHouseHeldVerifyLegNativeTest extends munit.FunSuite {
  import HeldSearchVerify.{Address, Finding}
  import HeldSearchVerify.Result.{CheckpointMoved, HeldOmission}
  import PiecesPreparationContract.{Marker, Owner, claim, request, rows}
  override val munitTimeout = ClickHouseAdapter.LegBound

  private val config = PiecesCarryFixture.config
  private val next = config.copy(embedding = config.embedding.copy(revision = "held-verify-other-space"))

  test("a held proof omission is reported until its authority moves, at an address without a count") {
    val backend = new ClickHouseHeldVerifyLegFixture
    def run(a: SessionArchive): (Boolean, List[Finding]) = {
      val found = scala.collection.mutable.ListBuffer.empty[Finding]
      val clean = ClickHouseHeldVerifyLegFixture.invocation(backend.verifyLane(a), cats.effect.IO.unit, f => { found += f; () })
        .unsafeRunSync()
      (clean, found.toList)
    }
    backend.use(config, SpaceForm.Piece) { f =>
      val id = f.archive.ingest(Owner, request(3, None, 0)).sessionId; val c = claim(f, config)
      assert(f.withoutPreparation(f.archive.publishProblems(c, rows(c, 2, List(3d, 4d, 0d)))))
      val piece = f.legacy(id, Marker).head._2
      val generation = f.archive.session(Owner, id).view.generationId.get
      val a = f.startTransitionProfile(next)._1; backend.dropPosting(a, piece)
      assertEquals(HeldSearchVerifyContract.prepare(backend.switchLane(a), id, 8), HeldRestorePreparation.Outcome.Omitted(id, generation, HeldPiecesProof.Reason.Posting))
      // This store's inventory finds the damaged posting while it reads the pieces, so the subject is bad and no count is bound.
      assertEquals(run(a), (false, List(Finding(Address.Publication(id.toString, None, None), HeldOmission(HeldPiecesProof.Reason.Posting)))))
      f.indexing(false)
      assertEquals(run(a), (false, List(Finding(Address.Publication(id.toString, None, None), CheckpointMoved))))
    }
  }
}
