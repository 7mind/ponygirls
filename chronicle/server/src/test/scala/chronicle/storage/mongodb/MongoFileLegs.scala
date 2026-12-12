package chronicle.storage.mongodb

import chronicle.{RawStoreContract, StoreAdapter, UploadStoreContract}

final class RawStoreMongoTest extends RawStoreContract(MongoAdapter) with MongoEmptyFileRegression {
  override protected val storeAdapter: StoreAdapter = MongoAdapter
}
final class UploadStoreMongoTest extends UploadStoreContract(MongoAdapter)
