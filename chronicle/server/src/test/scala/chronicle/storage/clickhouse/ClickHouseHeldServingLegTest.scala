package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import java.util.UUID
import ponygirls.retrieval.RetrievalReads

/** The whole store-neutral contract of serving a restored (earlier-space) publication, through both ordinary doors of the dark
  * ClickHouse store (the MCP door [[ClickHouseManifestSearch]] and the joined Archive door [[ManifestArchiveClickHouseJoined]]), as
  * several classes that select its cases by name prefix; the last takes every case that no other selects. The fixture is
  * [[ClickHouseHeldServingLegFixture]]. */
sealed abstract class ClickHouseHeldServingLegTest private[clickhouse] (part: Option[ClickHouseHeldServingLegTest.Part])
    extends HeldServingContract(ClickHouseHeldServingLegFixture.backend, ForeignHeldIdentity.DerivedFromBinding) {
  import ClickHouseHeldServingLegFixture as Leg
  override val munitTimeout = ClickHouseAdapter.LegBound

  /** The case's own handle on its database: the initial archive of the case is wrapped by the fill fixture, and its peer is
    * the joined archive on the same engine and database. */
  private val peers = new ThreadLocal[ClickHouseHeldProofLegFixture.Archive]
  private def peer: ClickHouseHeldProofLegFixture.Archive = Option(peers.get()).getOrElse(fail("no owned serving fixture"))
  private val ranks = new ThreadLocal[Vector[Option[Int]]]

  override protected def withServingFixture(settings: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    super.withServingFixture(settings, form) { f =>
      assert(peers.get() == null)
      peers.set(Leg.archive(f.competing))
      try {
        Leg.admitted(f.competing, settings)
        work(f)
      } finally { peers.remove(); ranks.remove() }
    }
  /** Each start (A, B, A again, with a user enabled or disabled) is a real deployment: its configured enabled states are the
    * enabled accounts of both admission namespaces before a door is asked. */
  override protected def deploy(f: PiecesPreparationContract.Fixture, settings: Config): SessionArchive = {
    val started = super.deploy(f, settings)
    Leg.admitted(started, settings)
    started
  }
  protected def lane(archive: SessionArchive): HeldRestoreSwitch.Lane = ClickHouseHeldSwitchLegFixture.lane(archive)
  protected def readers(f: PiecesPreparationContract.Fixture, archive: SessionArchive, config: Config): (SearchIndex, ManifestArchiveInterfaces.Joined) = {
    val d = Leg.deployment(archive)
    d.search -> d.joined
  }
  protected def aggregateFence(t: Plant, change: () => Unit): (SearchIndex, ReadBudget) =
    Leg.deployment(t.active, change).search -> ReadBudget.unrestricted

  /** The native ranking of the two published pieces is read where the case publishes them; the dense order is what the
    * contract's expected evidence order presumes, and the case that compares it asks for it here. */
  override protected def seed(archive: SessionArchive, generation: UUID): Unit =
    ranks.set(ClickHouseHeldSwitchLegFixture.ties(peer, generation, 2))
  protected def tiedMessages: List[String] = {
    assertEquals(Option(ranks.get()), Some(Vector(Some(0), Some(1))), "the native ranking of the published pieces is not dense")
    List("n0", "n1")
  }

  protected def overwriteTerminal(t: Plant, damage: HeldServingDamage): Unit = Leg.plant(t.active, damage)
  override protected def readTerminal[A](t: Plant, id: UUID)(read: (HeldRestoreJournal.Reader, RetrievalReads) => A): A = Leg.terminal(t.active, id)(read)

  protected def postingReader(archive: SessionArchive, id: UUID): () => Option[HeldPostingWriter] = Leg.reader(peer.db, id)
  protected def damage(archive: SessionArchive, id: UUID, damage: HeldPostingDamage): Unit = Leg.damage(peer.db, id, damage)
  protected def claimCarried(archive: SessionArchive, id: UUID, child: UUID): Unit = Leg.damage(peer.db, id, HeldPostingDamage.Misattribute(child))
  protected def observeBodies[A](t: Plant, chunk: UUID)(work: (ManifestArchiveInterfaces.Joined, () => Int, () => Int) => A): A =
    Leg.observing(Leg.deployment(t.active), chunk)(work)

  private lazy val registered = {
    val tests = super.munitTests().filter(test => ClickHouseHeldServingLegTest.Part.of(test.name) == part)
    println(s"${getClass.getSimpleName}: inherited cases (${tests.size}):\n${tests.map(_.name).mkString("\n")}")
    tests
  }
  override final def munitTests() = registered

  private val os = ManagementFactory.getOperatingSystemMXBean
  private val started = new ThreadLocal[Long]
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    started.set(System.nanoTime())
    println(f"held serving leg start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"held serving leg end (load ${os.getSystemLoadAverage}%.2f, ${(System.nanoTime() - started.get) / 1e9}%.1f s): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHouseHeldServingLegTest.Part.*

final class ClickHouseHeldServingLegAggregatesTest extends ClickHouseHeldServingLegTest(Some(Aggregates))
final class ClickHouseHeldServingLegReceiptsTest extends ClickHouseHeldServingLegTest(Some(Receipts))
final class ClickHouseHeldServingLegPostingsTest extends ClickHouseHeldServingLegTest(Some(Postings))
final class ClickHouseHeldServingLegConsentTest extends ClickHouseHeldServingLegTest(Some(Consent))
final class ClickHouseHeldServingLegClausesTest extends ClickHouseHeldServingLegTest(Some(Clauses))
final class ClickHouseHeldServingLegPreviousTest extends ClickHouseHeldServingLegTest(Some(Previous))
final class ClickHouseHeldServingLegRemainderTest extends ClickHouseHeldServingLegTest(None)

private object ClickHouseHeldServingLegTest {
  enum Part(val prefixes: List[String]) {
    case Aggregates extends Part(List("restored aggregate", "disabling"))
    case Receipts extends Part(List("corrupt state", "the installed life", "a consistent receipt"))
    case Postings extends Part(List("damaged posting", "a carried slot"))
    case Consent extends Part(List("a consent change", "the final consent"))
    case Clauses extends Part(List("a lower scoring", "a publication that excludes"))
    case Previous extends Part(List("a previous held"))
  }
  object Part {
    def of(name: String): Option[Part] = values.find(part => part.prefixes.exists(name.startsWith))
  }
}
