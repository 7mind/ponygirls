package chronicle.storage.clickhouse

import chronicle.{HeldPiecesProofContract, HeldPiecesWork, SessionArchive, StorageFailure}
import java.lang.management.ManagementFactory
import java.util.UUID

sealed abstract class ClickHouseHeldProofLegTest private[clickhouse] (part: Option[ClickHouseHeldProofLegTest.Part])
    extends HeldPiecesProofContract(ClickHouseHeldProofLegFixture) {
  import ClickHouseHeldProofLegFixture as Fixture
  import ClickHouseHeldProofLegTest.Part
  import HeldPiecesProofContract.EvidenceDamage

  // Limits set by the coordinator on 16 December 2026. This leg ran under the neutral contract's own 2 minutes, unlike
  // its sibling legs, which declare the store's bound. The Remainder part's one case ("3 pieces: one checkpoint decides
  // lost replies at every boundary without side effects") completed in 90.9 s, 96.5 s, 97.3 s, 102.5 s and 104.6 s on
  // 13 to 15 December (host loads 20 to 60), ran out of the 2 minutes after 122.7 s in a verification's lane on
  // 16 December (load 36, the MongoDB lane beside it) and took 102.2 s in that lane alone: three times the largest
  // completed time, rounded up to 15 s (the owner's rule Q604). The other parts keep the store's bound for a contract
  // leg: their slowest cases completed in 66 s and less.
  override val munitTimeout: scala.concurrent.duration.Duration =
    if (part.isEmpty) scala.concurrent.duration.Duration(315, "s") else ClickHouseAdapter.LegBound

  private lazy val registered = {
    val tests = super.munitTests().filter(test => Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"held leg start (load ${os.getSystemLoadAverage}%.2f, limit ${munitTimeout.toSeconds} s): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"held leg end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)

  protected def store(a: SessionArchive): HeldPiecesWork.Store = Fixture.archive(a).proof.journalStore
  protected def ties(a: SessionArchive, generation: UUID): Vector[Option[Int]] = Fixture.ties(a, generation)
  protected def change(a: SessionArchive, session: UUID, generation: UUID, piece: UUID, damage: String): () => Unit =
    Fixture.damage(a, session, generation, piece, EvidenceDamage.values.find(_.label == damage).get)
  protected def replaceRevisionBinding(a: SessionArchive, id: UUID, revision: Int, replacement: UUID): Unit =
    Fixture.replaceRevisionBinding(a, id, revision, replacement)
  override protected def abortProofBeforeSubmit[A](a: SessionArchive, real: HeldPiecesWork.Store, id: UUID)
      (action: HeldPiecesWork.View => A)(supplied: => StorageFailure): Nothing = Fixture.abort(a, real, id)(action)(supplied)
}

import ClickHouseHeldProofLegTest.Part.*

final class ClickHouseHeldProofLegDamageTest extends ClickHouseHeldProofLegTest(Some(Damage))
final class ClickHouseHeldProofLegIdentityTest extends ClickHouseHeldProofLegTest(Some(Identity))
final class ClickHouseHeldProofLegAuthorityTest extends ClickHouseHeldProofLegTest(Some(Authority))
final class ClickHouseHeldProofLegMovementTest extends ClickHouseHeldProofLegTest(Some(Movement))
final class ClickHouseHeldProofLegPublicationTest extends ClickHouseHeldProofLegTest(Some(Publication))
final class ClickHouseHeldProofLegRecoveryTest extends ClickHouseHeldProofLegTest(Some(Recovery))
final class ClickHouseHeldProofLegEmptyReplayTest extends ClickHouseHeldProofLegTest(Some(EmptyReplay))
final class ClickHouseHeldProofLegRemainderTest extends ClickHouseHeldProofLegTest(None)

private object ClickHouseHeldProofLegTest {
  enum Part(val prefixes: List[String]) {
    case Damage extends Part(List("missing-", "foreign-", "wrong-descriptor"))
    case Identity extends Part(List("Piece: original", "a changed annotation", "an existing claimed", "only the published revision", "inherited slots"))
    case Authority extends Part(List("an empty named", "only the exact request", "policy cycles", "consent cycles", "the import probe"))
    case Movement extends Part(List("publication invalidates", "tombstone invalidates", "incarnation invalidates", "target epoch invalidates"))
    case Publication extends Part(List("an extra tail", "a stable gap", "changing only installed", "a payload scan", "a fitting successor"))
    case Recovery extends Part(List("a rolled-back replacement", "overlapping provers", "shared held-row", "unavailability before", "an unavailable fresh"))
    case EmptyReplay extends Part(List("0 pieces:"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
