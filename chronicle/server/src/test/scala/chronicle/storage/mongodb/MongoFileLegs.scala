package chronicle.storage.mongodb

import chronicle.{Config, ContractStore, RawStoreContract, StoreAdapter, StorePart, UploadStoreContract}

// Only RawStoreContract's session, sharing and purge fixture is available; other account contracts still wait.
private object MongoRawAdapter extends StoreAdapter with MongoActivitySeed with MongoHintSeed {
  override val parts: Set[StorePart] = MongoAdapter.parts + StorePart.Accounts
  def store(config: Config)(run: ContractStore => Unit): Unit = MongoAdapter.store(config)(run)
}
final class RawStoreMongoTest extends RawStoreContract(MongoRawAdapter)
final class UploadStoreMongoTest extends UploadStoreContract(MongoAdapter)
