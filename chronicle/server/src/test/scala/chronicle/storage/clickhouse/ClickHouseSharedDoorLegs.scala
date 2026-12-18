package chronicle.storage.clickhouse

import chronicle.*
import java.lang.management.ManagementFactory
import scala.concurrent.duration.{Duration, DurationInt}

final class ArchiveMutationClickHouseTest extends ArchiveMutationContract(ponygirls.storage.Store.ClickHouse) {
  override protected def clickHouseAdapter: StoreAdapter = ClickHouseManifestSearchFixture
}

private object ClickHouseSharedDoorAdapter extends StoreAdapter {
  override val parts: Set[StorePart] = ClickHouseAdapter.parts + StorePart.Archive
  override def lastPhase: Boolean = ClickHouseAdapter.lastPhase
  override def caseBound(own: Duration): Duration = ClickHouseAdapter.caseBound(own)
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = ClickHouseAdapter.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = ClickHouseAdapter.hints(seed)(run)
  def store(config: Config)(run: ContractStore => Unit): Unit =
    ManifestArchiveClickHouseFixture(config)(fixture => run(new ClickHouseSharedDoorStore(fixture)))
}

private final class ClickHouseSharedDoorStore(fixture: ManifestArchiveClickHouseFixture) extends ContractStore {
  private val joined = fixture.store
  export joined.{search as _, under as _, disable as _, enable as _, *}
  lazy val search: SearchIndex = fixture.mcpSearch()
  def under(declared: Config): ContractStore = new ClickHouseSharedDoorStore(fixture.restart(declared))

  // Use the same joined projection update as ChronicleSessions.updated, not the legacy native-only hook.
  def disable(user: String): Unit = setEnabled(user, false)
  def enable(user: String): Unit = setEnabled(user, true)
  private def setEnabled(user: String, enabled: Boolean): Unit = accounts.write { unit =>
    val credential = unit.taken(user).getOrElse(throw DomainError("test", "the account projection is missing"))
    Check(unit.updated(user, credential, enabled), "test", "the account projection was not updated")
  }
}

private trait ClickHouseSharedDoorLoads extends munit.FunSuite {
  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse shared door start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"ClickHouse shared door end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

sealed abstract class EmbeddingSpaceSearchCommonClickHouseSuite private[clickhouse] (partition: Option[EmbeddingSpaceSearchCommonClickHouseSuite.Part])
    extends EmbeddingSpaceSearchCommonContract(ClickHouseSharedDoorAdapter) with ClickHouseSharedDoorLoads {
  override final def munitTests() = super.munitTests().filter(test => EmbeddingSpaceSearchCommonClickHouseSuite.Part.of(test.name) == partition)
}

private object EmbeddingSpaceSearchCommonClickHouseSuite {
  enum Part {
    case StandingN13, Standing, RetryLong, RetryChange, Retry, MassRetryLong, MassRetry
  }
  object Part {
    private val n13 = "N13, N15, N19, U7.R22: one pending session of another owner, seen through a group, refuses a reader " +
      "among any number of embedded ones, with the two numbers of the moment from the beginning to the last pending session; " +
      "a reader who cannot see that session is not refused; an embedded session whose newer revision waits to be indexed " +
      "refuses nobody; word search answers from every session throughout"
    private val wrRetry = "WR (c), (d), (e), (f): a session whose failed job its owner retries, by the single retry or by Retry " +
      "failed, waits while the retried job is queued and while it runs, and refuses nobody; it waits when that job fails again, " +
      "and is embedded and found once it has published; retried again and then given a newer revision, whose job is another " +
      "row that no retry took, it waits until its head is published"
    private val mrRetry = "MR.R8, MR.R22 (A3.3): the sessions that a mass retry selects, published under another embedding " +
      "space than the deployed one, wait before the apply and after it: while their jobs are queued, while " +
      "they run and when one fails again; the renewed one and the re-queued one alike, for their owner and " +
      "for a reader of its sessions, who are refused nothing and find them by their words alone; a reader " +
      "of none of them is answered after the apply as before it; a later mass retry, Retry failed and Retry " +
      "indexing job of the job that failed again leave its session waiting; a session is embedded and found " +
      "once its job has published"
    private val named = Map(n13 -> StandingN13, wrRetry -> RetryLong, mrRetry -> MassRetryLong)
    // The parenthesized change cases have their own lane before the general WR prefix.
    private val prefixes = List("N" -> Standing, "WR (" -> RetryChange, "WR" -> Retry, "MR" -> MassRetry)
    // Any case outside the dedicated names and prefixes belongs to Rest.
    def of(name: String): Option[Part] =
      named.get(name).orElse(prefixes.collectFirst { case (prefix, part) if name.startsWith(prefix) => part })
  }
}

import EmbeddingSpaceSearchCommonClickHouseSuite.Part

final class EmbeddingSpaceSearchCommonClickHouseN13Test extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.StandingN13)) {
  // Limit from measurements (Q604, Q626): completed in 276.180 s at host load 31.33 to 35.26 on 13 December and in
  // 300.553 s at load 51.13 to 33.14 on 14 December; three times the larger, rounded up to 15 s. Set by the coordinator.
  override val munitTimeout = 915.seconds
}

// The limits of the classes below are the coordinator's (Q626): three times the largest COMPLETED time of a case of the
// class on 14 December 2026, rounded up to 15 s, with the one-minute host load of that run.
final class EmbeddingSpaceSearchCommonClickHouseNTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.Standing)) {
  // Six cases, 32.9 to 206.503 s (the N16 case, load 36.25 to 50.09); the class 629.8 s.
  override val munitTimeout = 630.seconds
}
final class EmbeddingSpaceSearchCommonClickHouseWRRetryTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.RetryLong)) {
  // One case: 583.922 s at load 63.06 to 61.95.
  override val munitTimeout = 1755.seconds
}

final class EmbeddingSpaceSearchCommonClickHouseWRChangeTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.RetryChange)) {
  // Two cases: "WR (a), (b), (g)" 182.140 s at load 24.34 to 15.88 and 225.487 s at load 61.95 to 65.77; "WR (j)"
  // 125.027 s and 163.499 s.
  override val munitTimeout = 690.seconds
}

final class EmbeddingSpaceSearchCommonClickHouseWRTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.Retry)) {
  // Five cases, 37.0 to 192.368 s (ruling 4, a second start; load 68.46 to 66.87); the class 510.0 s at load 16 to 32.
  override val munitTimeout = 585.seconds
}

final class EmbeddingSpaceSearchCommonClickHouseMRRetryTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.MassRetryLong)) {
  // One case: 1,460.643 s at load 41.17 to 31.11: 1,441.6 s of it in 52,302 synchronous wire calls, none waiting for a
  // lease. An earlier run beside the class's other cases did not complete under the leg's bound and is no measurement.
  override val munitTimeout = 4395.seconds
}

final class EmbeddingSpaceSearchCommonClickHouseMRTest extends EmbeddingSpaceSearchCommonClickHouseSuite(Some(Part.MassRetry)) {
  // Four cases, 130.3 to 237.584 s (MR.R8 (A3.3), a session published below its head; load 33.31 to 38.51); the class
  // 776.8 s.
  override val munitTimeout = 720.seconds
}

// One case of 13.1 s: the leg's standing bound.
final class EmbeddingSpaceSearchCommonClickHouseRestTest extends EmbeddingSpaceSearchCommonClickHouseSuite(None)
