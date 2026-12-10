package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of the contracts that the concern of the search index and the expression hints completes (unit
// C5).
//
// ExpressionHintsContract: seven cases name no part of the adapter and need the adapter's seeded hints
// (`MongoHintSeed`), which this concern builds over the documents of content, of jobs, of the collectors and of the
// publications; its case of the published tags names Publications and Search; three more name Accounts.
// SearchIndexContract also has cases for Archive and StoredForm, which this leg does not have.

final class ExpressionHintsMongoTest extends ExpressionHintsContract(MongoAdapter)
final class SearchIndexMongoTest extends SearchIndexContract(MongoAdapter)
