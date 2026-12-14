package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*

/** The whole held fill walk contract (its 21 cases) on the real ClickHouse walk and the real held verifier, as several
  * classes that select its cases by name prefix; the last takes every case that no other selects. The contract's own names
  * are the cases' names. */
sealed abstract class ClickHouseHeldWalkLegTest private[clickhouse] (part: Option[ClickHouseHeldWalkLegTest.Part])
    extends HeldFillWalkContract(ClickHouseHeldWalkLegFixture) {
  // Three classes hold a case longer than a third of the leg bound (the largest of four completed runs each, at a host
  // load of 29 to 67 on 14 December 2026): the last class, "bounded turns yield durable progress…", 122.4 s; Clearing,
  // "raw clearing only the published pointer…", 115.3 s; Restores, 4 earlier-space pieces, 108.9 s. Three times each,
  // rounded up to 15 s (Q626). The next longest case (Append, 97.2 s) stays within the leg bound. Set by the coordinator.
  override val munitTimeout =
    if (part.isEmpty) 375.seconds
    else if (part.contains(ClickHouseHeldWalkLegTest.Part.Clearing)) 360.seconds
    else if (part.contains(ClickHouseHeldWalkLegTest.Part.Restores)) 330.seconds
    else ClickHouseAdapter.LegBound
  private val leg = ClickHouseHeldWalkLegFixture

  protected def lane(a: SessionArchive): HeldFillWalk.Lane = leg.lane(a)
  protected def mixedInstall(a: SessionArchive): HeldMixedInstallFixture = ClickHouseHeldSwitchLegFixture.mixed(a)
  protected def nativePointer(a: SessionArchive, id: UUID): Option[UUID] = leg.nativePointer(a, id)
  protected def postingPresent(a: SessionArchive, id: UUID): Boolean = leg.postingPresent(a, id)
  protected def generationRetired(a: SessionArchive, generation: UUID): Boolean = leg.generationRetired(a, generation)
  protected def dropPosting(a: SessionArchive, id: UUID): Unit = leg.dropPosting(a, id)
  protected def rawClearPointer(a: SessionArchive, id: UUID): Unit = leg.rawClearPointer(a, id)
  protected def installForeign(f: PiecesPreparationContract.Fixture, plant: HeldMixedInstallFixture.ForeignInstall): Unit = leg.installForeign(f, plant)
  override protected def runVerification(reading: HeldSearchVerify.Lane, beforeSecondLook: IO[Unit])
    (report: HeldSearchVerify.Finding => Unit): IO[Boolean] = leg.verify(reading, beforeSecondLook)(report)

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseHeldWalkLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  private val started = new ThreadLocal[Long]
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    started.set(System.nanoTime())
    println(f"held walk leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"held walk leg end (load ${os.getSystemLoadAverage}%.2f, ${(System.nanoTime() - started.get) / 1e9}%.1f s): ${context.test.name}")
  } finally super.afterEach(context)
}

final class ClickHouseHeldWalkLegAppendTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Append))
final class ClickHouseHeldWalkLegRestoresTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Restores))
final class ClickHouseHeldWalkLegReopenTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Reopen))
final class ClickHouseHeldWalkLegOrdinaryTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Ordinary))
final class ClickHouseHeldWalkLegClearingTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Clearing))
final class ClickHouseHeldWalkLegLostTest extends ClickHouseHeldWalkLegTest(Some(ClickHouseHeldWalkLegTest.Part.Lost))
final class ClickHouseHeldWalkLegRemainderTest extends ClickHouseHeldWalkLegTest(None)

private object ClickHouseHeldWalkLegTest {
  /** The first part whose prefix the name starts with: the append case, with its 129 pieces, is selected before the other
    * checkpoint cases. */
  enum Part(val prefixes: List[String]) {
    case Append extends Part(List("reopens the durable append"))
    case Restores extends Part(List("restores"))
    case Reopen extends Part(List("reopens the durable"))
    case Ordinary extends Part(List("an ordinary omission", "an installed", "an ended"))
    case Clearing extends Part(List("raw clearing", "a successor", "a stable unreadable"))
    case Lost extends Part(List("a committed switch", "a rolled back switch", "a mixed switch"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}

/** What each consumer of the held inventory answers for the exact pointed generation retired, and for the targets and
  * ancestors that stay broken lineages: the stored subject of the install read, the proof producer, the restore
  * preparation, and the walk with the verifier over the same reading. One case for each consumer and plant, each in an
  * owned database of its own (the producer and the preparation write their checkpoint). Every answer is printed. */
final class ClickHouseHeldWalkLegNativeTest extends munit.FunSuite {
  import PiecesPreparationContract.{Fixture as ArchiveFixture, Owner, claim, request, rows}
  import HeldPiecesProof.Reason
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val leg = ClickHouseHeldWalkLegFixture
  private val config = PiecesCarryFixture.config
  private val next = config.copy(embedding = config.embedding.copy(revision = "walk-other-space"))
  private val os = ManagementFactory.getOperatingSystemMXBean

  private def historical(f: ArchiveFixture, c: Claim, published: ProblemRows): Unit = assert(f.withoutPreparation(f.archive.publishProblems(c, published)))
  /** A root of four pieces, and with `child` a child that inherits from it (the lineage the proof contract's inheritance
    * case builds), both historical publications of the earlier space. */
  private def published(f: ArchiveFixture, child: Boolean): UUID = {
    val line = new PiecesCarryFixture.Line(f, config, List(0.6251234, -0.75, 0.0), Vector(4, 6), true)
    val root = line.next(1)
    historical(f, root, line.root(root, 4, Vector(0, 3)))
    if (child) {
      val second = line.next(2)
      historical(f, second, line.child(second, 6, Vector.empty, Vector.empty))
    }
    line.session
  }
  private def produced(a: SessionArchive, id: UUID): HeldPiecesProof.Outcome = {
    val producer = new HeldPiecesProducer(ClickHouseHeldProofLegFixture.archive(a).proof.journalStore)
    var out = producer.open(id)
    var left = 500
    while (out.isInstanceOf[HeldPiecesProof.Outcome.More] && left > 0) {
      out = producer.advance(out.asInstanceOf[HeldPiecesProof.Outcome.More].cursor, 128)
      left -= 1
    }
    assert(left > 0, "the proof did not finish")
    out
  }
  private def retire(f: ArchiveFixture, a: SessionArchive, generation: UUID): Unit = {
    assert(!leg.generationRetired(a, generation))
    f.retireFilled(generation)
    assert(leg.generationRetired(a, generation))
  }

  private type Damage = (ArchiveFixture, SessionArchive, UUID) => Unit
  private val plants: List[(String, Reason, Boolean, Damage)] = List(
    ("the retired exact pointed generation", Reason.Form, false, (f, a, id) => retire(f, a, leg.nativePointer(a, id).get)),
    ("an absent pointed generation row", Reason.Lineage, false, (_, a, id) => leg.deleteGeneration(a, id)),
    ("a pointer bound to another revision", Reason.Lineage, false, (_, a, id) => leg.misbindPointer(a, id)),
    ("a retired ancestor of the pointed generation", Reason.Lineage, true, (f, a, id) => retire(f, a, leg.parentOfPointed(a, id))))

  private type Consume = (SessionArchive, HeldFillWalk.Lane, UUID, UUID, Reason) => Unit
  private val consumers: List[(String, Consume)] = List(
    ("the install read's subject and the proof producer", (a, l, id, g, reason) => {
      val subject = l.switch.read(id, None)(_.source.subject())
      val outcome = produced(a, id)
      println(s"held walk native: subject $subject, producer $outcome")
      assertEquals(subject, HeldPiecesWork.Subject.Bad(g, reason))
      assertEquals(outcome, HeldPiecesProof.Outcome.Omitted(id, g, reason))
    }),
    ("the restore preparation", (_, l, id, g, reason) => {
      val outcome = new HeldRestoreWriter(l.switch.preparation).open(id)
      println(s"held walk native: preparation $outcome")
      assertEquals(outcome, HeldRestorePreparation.Outcome.Omitted(id, g, reason))
    }),
    ("the walk and the verifier", (_, l, id, _, reason) => {
      val reported = ListBuffer.empty[(UUID, HeldFillWalk.Result)]
      val ended = HeldFillWalk.run(l, 1, 128, 1)((who, result) => { reported += who -> result; () }).unsafeRunSync()
      val findings = ListBuffer.empty[HeldSearchVerify.Finding]
      val clean = leg.verify(l.reading, IO.unit)(found => { findings += found; () }).unsafeRunSync()
      println(s"held walk native: walk $ended $reported, verifier $clean ${findings.map(_.result)}")
      assertEquals(reported.toList, List(id -> HeldFillWalk.Result.HeldOmission(reason)))
      assert(!clean)
      assert(findings.map(_.result).contains(HeldSearchVerify.Result.HeldOmission(reason)))
    }))

  for ((label, reason, child, damage) <- plants; (consumer, consume) <- consumers) test(s"native: $consumer for $label answers $reason") {
    val begin = System.nanoTime()
    val before = os.getSystemLoadAverage
    leg.use(config, SpaceForm.Piece) { f =>
      val id = published(f, child)
      val a = f.startTransitionProfile(next)._1
      val g = leg.nativePointer(a, id).get
      damage(f, a, id)
      consume(a, leg.lane(a), id, g, reason)
    }
    println(f"held walk native: $label / $consumer ${(System.nanoTime() - begin) / 1e9}%.1f s, load $before%.2f to ${os.getSystemLoadAverage}%.2f")
  }
}
