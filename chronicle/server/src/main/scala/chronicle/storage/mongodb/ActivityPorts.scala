package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, ActivityIndex, CollectorProgressStore}
import java.time.Clock

/** Activity and the collectors' reports: the ports [[ActivityIndex]] and [[CollectorProgressStore]] over this store,
  * each an object that the storage gives ([[MongoActivity]], [[MongoCollectorProgress]]). The models' readings and
  * the ledger of adopted manifests are not built on this storage: a server on it would have no Models view.
  *
  * Unit C7 builds the concern in this file and in the files of its building blocks. The rest of the storage names
  * three things of it: this trait, [[ActivityPorts.collections]], and what the hints of an expression read of the job
  * list and of the collectors ([[MongoActivity.read]]). */
private[mongodb] trait ActivityPorts extends StorageUnits {
  /** Activity over this store, of a deployment that runs the claim order `order` and executes the storage's
    * profiles; each read is judged at `clock`'s instant, not at the store's clock. */
  def activity(order: ActivityClaimOrderView, clock: Clock): MongoActivity = new MongoActivity(this, executable, order, clock)
  /** The collectors' reports of this store. */
  def collectors: CollectorProgressStore = new MongoCollectorProgress(this)
}
private[mongodb] object ActivityPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]). */
  val collections: Vector[Collection] = Vector(Collectors.collection)
}
