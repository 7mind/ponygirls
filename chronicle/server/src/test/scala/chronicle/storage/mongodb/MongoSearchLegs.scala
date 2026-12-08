package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of the contracts that the concern of the search index and the expression hints completes (unit
// C5). Seven cases of ExpressionHintsContract name no part of the adapter: they need the adapter's seeded hints
// (`MongoHintSeed`), which this concern builds over the documents of content, of jobs and of the collectors. Its case
// of the published tags is a case of this leg once `MongoAdapter.parts` holds Publications and Search, and three more
// name Accounts, which is not built on MongoDB.

final class ExpressionHintsMongoTest extends ExpressionHintsContract(MongoAdapter)
