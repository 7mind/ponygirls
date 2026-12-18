package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of the contracts that the concern of Activity and the collectors completes (unit C7). The cases of
// CollectorProgressContract and of ActivityContract name no part of the adapter: they need the collectors' port and
// the adapter's seeded Activity (`MongoActivitySeed`), which this concern builds. ActivityClaimOrderContract has one
// case that names no part; its other cases read the Activity index of a store that has Content and Jobs, and are
// cases of this leg once `MongoAdapter.parts` holds both; four of them name Accounts as well.

final class CollectorProgressMongoTest extends CollectorProgressContract(ponygirls.storage.Store.Mongo) {
  override protected def mongoAdapter: StoreAdapter = MongoSelectedFixture.CollectorAdapter
}
final class ActivityMongoTest extends ActivityContract(MongoAdapter)
final class ActivityClaimOrderMongoTest extends ActivityClaimOrderContract(MongoAdapter)
