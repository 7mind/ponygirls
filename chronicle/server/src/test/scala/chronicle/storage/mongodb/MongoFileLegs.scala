package chronicle.storage.mongodb

import chronicle.{Config, ContractStore, RawStoreContract, StoreAdapter, StorePart, UploadStoreContract}

// The raw leg's cases that need accounts run on the account hooks (MongoAccountHooks); Accounts stays off in MongoAdapter for the other contracts.
private object MongoRawAdapter extends StoreAdapter with MongoActivitySeed with MongoHintSeed {
  override val parts: Set[StorePart] = MongoAdapter.parts + StorePart.Accounts
  def store(config: Config)(run: ContractStore => Unit): Unit = MongoAdapter.store(config)(run)
}
final class RawStoreMongoTest extends RawStoreContract(MongoRawAdapter)
final class UploadStoreMongoTest extends UploadStoreContract(MongoAdapter)
