package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of the contracts that the concern of content completes (unit C1): the cases that name Content
// alone, of the archive's ingest and of the reads of a session. Their other cases name Jobs, Publications or a part
// that is not built on MongoDB, and are cases of these legs once `MongoAdapter.parts` holds what they name.

final class ArchiveMongoTest extends ArchiveContract(MongoAdapter)
final class SessionReadsMongoTest extends SessionReadsContract(MongoAdapter)
final class SessionReadsBoundaryMongoTest extends SessionReadsBoundaryContract(MongoAdapter)
