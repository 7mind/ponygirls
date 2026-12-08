package chronicle.storage.mongodb

import chronicle.{ActivityClaimOrderView, ActivityIndex, CollectorProgressStore}
import java.time.Clock

/** Activity and the collectors' reports: the ports [[ActivityIndex]] and [[CollectorProgressStore]] over this store,
  * each an object that the storage gives. The collectors' reports are built ([[MongoCollectorProgress]]). The models'
  * readings and the ledger of adopted manifests are not built on this storage: a server on it would have no Models
  * view.
  *
  * Unit C7 builds the concern in this file and in the files of its building blocks. The rest of the storage names two
  * things of it: this trait and [[ActivityPorts.collections]]. */
private[mongodb] trait ActivityPorts extends StorageUnits {
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C7"))
  /** Activity over this store, of a deployment that runs the claim order `order` and executes the storage's
    * profiles; each read is judged at `clock`'s instant, not at the store's clock. */
  def activity(order: ActivityClaimOrderView, clock: Clock): ActivityIndex = later("ActivityIndex")
  /** The collectors' reports of this store. */
  def collectors: CollectorProgressStore = new MongoCollectorProgress(this)
}
private[mongodb] object ActivityPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]). */
  val collections: Vector[Collection] = Vector(Collectors.collection)
}
