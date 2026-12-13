package chronicle.storage.clickhouse

import chronicle.*
import scala.concurrent.duration.{Duration, FiniteDuration}

/** Register-only coverage; the contracts that need a retargeting start remain unregistered. */
object ClickHouseCheckpointAdapter extends StoreAdapter {
  override def parts: Set[StorePart] = ClickHouseAdapter.parts + StorePart.SecondSpace
  override def lastPhase: Boolean = ClickHouseAdapter.lastPhase
  override def caseBound(own: Duration): Duration = ClickHouseAdapter.caseBound(own)
  override def caseLease(own: Int, declared: Option[FiniteDuration]): Int = ClickHouseAdapter.caseLease(own, declared)
  override def caseWait(own: FiniteDuration, declared: Option[FiniteDuration]): FiniteDuration = ClickHouseAdapter.caseWait(own, declared)
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = ClickHouseAdapter.unstarted(config)(run)
  def store(config: Config)(run: ContractStore => Unit): Unit = ClickHouseAdapter.store(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = ClickHouseAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = ClickHouseAdapter.hints(seed)(run)
}
