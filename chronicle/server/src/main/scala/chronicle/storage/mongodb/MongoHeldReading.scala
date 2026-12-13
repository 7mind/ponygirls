package chronicle.storage.mongodb

import chronicle.{HeldSearchVerify, IndexProfileCatalog}

/** A factory for the dark, read-only MongoDB lane. Each `Lane.read(step)` opens one joined snapshot,
  * strictly confirms the kept startup occurrence there, and borrows a `Reading` only for the callback.
  * `Reading.borrow` also accepts an absent source; its views are scoped to that borrow. Only
  * materialized data may leave either callback. Neither read nor borrow takes a writer fence.
  */
private[mongodb] trait MongoHeldReading {
  def open(storage: MongoStorage, catalog: IndexProfileCatalog,
      resolution: MongoSearchStartup.Resolved): HeldSearchVerify.Lane
}
