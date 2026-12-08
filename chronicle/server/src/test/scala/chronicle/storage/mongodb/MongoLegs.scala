package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of Chronicle's contract suites. The storage on MongoDB is built as far as the storage on
// ClickHouse, so the contracts that have a leg here are those that have one there. A contract case names the parts of
// the archive it needs (`StorePart`) and is a case of this leg once `MongoAdapter.parts` holds them; until then it is
// not defined here. The legs run in the lane of chronicle/scripts/test-mongodb.sh (the sbt configuration MongoSuites:
// the suites whose names hold "Mongo") and in no other. No leg states a bound, a lease or a wait of its own: none was
// measured.
//
// A leg is declared here once it defines a case: munit reports a suite without a case as ignored, and the lane's gate
// (scripts/junit-gate.py) fails a run that holds one. So whoever states a part (`MongoContentHooks.parts` and the
// like) declares the legs that the part completes. The legs that wait, each as `<Contract>MongoTest` and with the
// parts that its first case needs:
//   Content: ArchiveContract, SessionReadsContract, SessionReadsBoundaryContract.
//   Content, Jobs: AnnotationAttemptsContract, ClaimOrderColumnsContract (and a second leg under the waiting order,
//     ClaimOrderColumnsWaitingMongoTest, which overrides `claimOrder`), ClaimOrderLaneContract, ClaimOrderLargeContract,
//     ClaimOrderQueueContract, ClaimOrderRerunContract, ClaimRuleContract, IndexCheckpointsContract, JobHoldsContract,
//     WindowReuseContract.
//   Content, Context: MessageContextContract.
//   Content, Find: SessionMessageSearchContract.
//   Content, Jobs, Publications: AnnotationContinuationContract (and a second leg under the waiting order,
//     ClaimOrderAnnotationContinuationMongoTest, with ClaimOrderContinuationRerun), ClaimOrderLargeContinuationContract,
//     ClaimOrderReplayContract, ProviderBackoffContract, ProviderCoolDownContract, ProviderHoldContract,
//     PublicationContract, StorageMaintenanceContract, TransientRecordContract.
//   Content, Jobs, Publications, Search: SearchIndexContract.
// Three legs wait for a unit and not for a part, because their cases name no part and need what the unit builds:
// ActivityContract (`StoreAdapter.activity`) and CollectorProgressContract (the collectors' port) for unit C7,
// ExpressionHintsContract (`StoreAdapter.hints`) for unit C5. Each is declared by its unit.
//
// The other contracts have no leg here, as on ClickHouse: their cases wait for a part that is not built on MongoDB
// (accounts, uploads, the raw files, the archive index, a second embedding space, the removal of embedding parts), or
// name no part and need one of those.

final class AccessEpochsMongoTest extends AccessEpochsContract(MongoAdapter)
final class ArchiveLifecycleMongoTest extends ArchiveLifecycleContract(MongoAdapter)
final class StoreFailureMongoTest extends StoreFailureContract(MongoAdapter)
// Its one case without a part needs no store. Its cases of Content and Jobs read through the Activity port, which
// unit C7 builds: they fail `NotBuilt` if those two parts are stated before that unit's Activity is in the tree.
final class ActivityClaimOrderMongoTest extends ActivityClaimOrderContract(MongoAdapter)
