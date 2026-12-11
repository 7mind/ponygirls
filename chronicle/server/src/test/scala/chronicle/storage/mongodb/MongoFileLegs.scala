package chronicle.storage.mongodb

import chronicle.{RawStoreContract, UploadStoreContract}

final class RawStoreMongoTest extends RawStoreContract(MongoAdapter)
final class UploadStoreMongoTest extends UploadStoreContract(MongoAdapter)
