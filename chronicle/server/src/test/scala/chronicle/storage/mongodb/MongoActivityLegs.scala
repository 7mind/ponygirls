package chronicle.storage.mongodb

import chronicle.*

// The MongoDB legs of the contracts that the concern of Activity and the collectors completes (unit C7). None of
// their cases waits for a part of the adapter: the collectors' cases need the collectors' port alone.

final class CollectorProgressMongoTest extends CollectorProgressContract(MongoAdapter)
