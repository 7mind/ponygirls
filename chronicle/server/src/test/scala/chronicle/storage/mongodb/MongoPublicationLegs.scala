package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of the contracts that the concern of publications completes (unit C4): their first cases name
// Content, Jobs and Publications. A publication is the worker's, so most of them drive a worker over the claims, the
// ledger and the accepted work of the jobs' concern and read through the reads of content. Their other cases name a
// part that is not built on MongoDB (accounts, uploads, the removal of embedding parts) or the last phase of a
// publication, which this store does not have (`MongoAdapter.lastPhase`), and are no cases of these legs. No leg
// states a bound of its own.

final class PublicationMongoTest extends PublicationContract(MongoAdapter)
final class StorageMaintenanceMongoTest extends StorageMaintenanceContract(MongoAdapter)
final class TransientRecordMongoTest extends TransientRecordContract(MongoAdapter)
final class ProviderHoldMongoTest extends ProviderHoldContract(MongoAdapter)
final class ProviderBackoffMongoTest extends ProviderBackoffContract(MongoAdapter)
final class ProviderCoolDownMongoTest extends ProviderCoolDownContract(MongoAdapter)
final class ClaimOrderReplayMongoTest extends ClaimOrderReplayContract(MongoAdapter)
final class AnnotationContinuationMongoTest extends AnnotationContinuationContract(MongoAdapter)
final class ClaimOrderAnnotationContinuationMongoTest extends AnnotationContinuationContract(MongoAdapter) with ClaimOrderContinuationRerun
final class ClaimOrderLargeContinuationMongoTest extends ClaimOrderLargeContinuationContract(MongoAdapter)
