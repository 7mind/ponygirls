package chronicle.storage.mongodb

import chronicle.*

// The legs whose cases need the parts of more than one concern, declared where the concerns were brought together
// (MongoLegs.scala says when a leg is declared). No leg states a bound, a lease or a wait of its own.

// Content and Jobs.
final class AnnotationAttemptsMongoTest extends AnnotationAttemptsContract(MongoAdapter)
final class ClaimOrderColumnsMongoTest extends ClaimOrderColumnsContract(MongoAdapter)
/** Under the waiting order (the claims of lane 0), as the ClickHouse leg has it. */
final class ClaimOrderColumnsWaitingMongoTest extends ClaimOrderColumnsContract(MongoAdapter) {
  override protected def claimOrder: ClaimOrderSetting = ClaimOrderSetting.Waiting
}
final class ClaimOrderLaneMongoTest extends ClaimOrderLaneContract(MongoAdapter)
final class ClaimOrderLargeMongoTest extends ClaimOrderLargeContract(MongoAdapter)
final class ClaimOrderQueueMongoTest extends ClaimOrderQueueContract(MongoAdapter)
final class ClaimOrderRerunMongoTest extends ClaimOrderRerunContract(MongoAdapter)
final class ClaimRuleMongoTest extends ClaimRuleContract(MongoAdapter)
private object MongoCheckpointAdapter extends StoreAdapter {
  override def parts: Set[StorePart] = MongoAdapter.parts + StorePart.SecondSpace
  def store(config: Config)(run: ContractStore => Unit): Unit = MongoAdapter.store(config)(run)
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = MongoAdapter.unstarted(config)(run)
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = MongoAdapter.activity(seed)(run)
  def hints(seed: HintTestData.Seed)(run: HintFixture => Unit): Unit = MongoAdapter.hints(seed)(run)
}
final class IndexCheckpointsMongoTest extends IndexCheckpointsContract(MongoCheckpointAdapter)
final class JobHoldsMongoTest extends JobHoldsContract(MongoAdapter)
final class WindowReuseMongoTest extends WindowReuseContract(MongoAdapter)
