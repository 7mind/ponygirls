package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of the contracts that the concern of content, of Find and of the context of a message completes
// (unit C1): the cases that name Content, Find and Context and no other part, of the archive's ingest, of the reads
// of a session, of Find within a session and of the context of a message. Their other cases name Jobs, Publications
// or a part that is not built on MongoDB, and are cases of these legs once `MongoAdapter.parts` holds what they name.
// The case of MessageContextContract that pins the rows PostgreSQL's adapter charges between a context read's view
// and its excerpts is registered by that leg alone: those rows are a backend's own.

final class ArchiveMongoTest extends ArchiveContract(ponygirls.storage.Store.Mongo)
final class SessionReadsMongoTest extends SessionReadsContract(MongoAdapter)
final class SessionReadsBoundaryMongoTest extends SessionReadsBoundaryContract(MongoAdapter)
final class SessionMessageSearchMongoTest extends SessionMessageSearchContract(MongoAdapter)
final class MessageContextMongoTest extends MessageContextContract(MongoAdapter)
