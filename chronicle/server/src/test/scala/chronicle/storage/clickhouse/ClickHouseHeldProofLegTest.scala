package chronicle.storage.clickhouse

import chronicle.{HeldPiecesProofContract, HeldPiecesWork, SessionArchive, StorageFailure}
import java.lang.management.ManagementFactory
import java.util.UUID

sealed abstract class ClickHouseHeldProofLegTest private[clickhouse] (part: Option[ClickHouseHeldProofLegTest.Part])
    extends HeldPiecesProofContract(ClickHouseHeldProofLegFixture) {
  import ClickHouseHeldProofLegFixture as Fixture
  import ClickHouseHeldProofLegTest.Part
  import HeldPiecesProofContract.EvidenceDamage

  private lazy val registered = {
    val tests = super.munitTests().filter(test => Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"held leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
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
