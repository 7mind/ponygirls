package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of Chronicle's contract suites. The storage on MongoDB is built as far as the storage on
// ClickHouse, so the contracts that have a leg here are those that have one there. A contract case names the parts of
// the archive it needs (`StorePart`) and is a case of this leg once `MongoAdapter.parts` holds them; until then it is
// not defined here. The legs run in the lane of chronicle/scripts/test-mongodb.sh (the sbt configuration MongoSuites:
// the suites whose names hold "Mongo") and in no other. No leg states a bound, a lease or a wait of its own: none was
// measured.
//
// A leg is declared once it defines a case: munit reports a suite without a case as ignored, and the lane's gate
// (scripts/junit-gate.py) fails a run that holds one. A concern declares the legs that its parts complete in a file
// of its own beside its hooks (MongoContentLegs, MongoActivityLegs, MongoSearchLegs and the like); the legs whose
// cases need the parts of more than one concern are in MongoJoinedLegs. This file holds the legs of the skeleton,
// whose first cases need no part.
//
// The other contracts have no leg here, as on ClickHouse: their cases wait for a part that is not built on MongoDB
// (accounts, uploads, the raw files, the archive index, a second embedding space, the removal of embedding parts), or
// name no part and need one of those.

final class AccessEpochsMongoTest extends AccessEpochsContract(MongoAdapter)
final class ArchiveLifecycleMongoTest extends ArchiveLifecycleContract(MongoAdapter)
final class StoreFailureMongoTest extends StoreFailureContract(MongoAdapter)
