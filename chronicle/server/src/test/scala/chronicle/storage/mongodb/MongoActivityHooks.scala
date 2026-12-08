package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, ActivityIndex, ActivityTestData, CollectorProgressStore, IndexProfileCatalog}
import java.time.Clock

/** What the cases of Activity and of the collectors ask of this store (`ContractStore`, `ActivityHooks`): the two
  * ports over the store, and Activity as another deployment on the store has it. The ports are the storage's
  * ([[ActivityPorts]]), which unit C7 builds. */
trait MongoActivityHooks {
  protected def storage: MongoStorage
  /** A storage over a store of its own on the case's database, as a process of `executed`'s profiles has one. */
  protected def deployment(executed: IndexProfileCatalog): MongoStorage
  def collectors: CollectorProgressStore = storage.collectors
  def activity(view: ActivityClaimOrderView, clock: Clock): ActivityIndex = storage.activity(view, clock)
  /** Another deployment on the store: a storage of another catalog over the same database, which no start of its
    * own prepared. */
  def activityOf(executed: IndexProfileCatalog)(run: ((ActivityClaimOrderView, Clock) => ActivityIndex) => Unit): Unit = {
    val other = deployment(executed)
    run((view, clock) => other.activity(view, clock))
  }
}

/** The adapter's entry of Activity (`StoreAdapter.activity`): an index over a store that holds what a seed plants,
  * observed at the seed's instant. Unit C7 builds it in this file. */
trait MongoActivitySeed {
  def activity(seed: ActivityTestData.Seed)(run: ActivityIndex => Unit): Unit = throw new NotBuilt("StoreAdapter.activity", Some("C7"))
}
