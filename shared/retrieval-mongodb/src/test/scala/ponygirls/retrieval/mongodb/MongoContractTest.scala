package ponygirls.retrieval.mongodb

import ponygirls.retrieval.contract.*

// The contract suites of the retrieval index (`ponygirls.retrieval.contract`, the test sources of `shared/model-http`) on
// MongoDB: every case that runs on the in-memory index, on PostgreSQL (`shared/retrieval-postgres`) and on ClickHouse
// (`shared/retrieval-clickhouse`) runs here, under the bound of a case that those suites have.

class MongoRetrievalContractTest extends RetrievalContractTest with OnMongo {
  // A query's id prefixes are ignored: every query reads its scope, as on the in-memory index and on PostgreSQL.
  protected def readsUnderIdPrefixes: Boolean = false
}
class MongoPublicationFenceTest extends PublicationFenceTest with OnMongo
class MongoIndexingWorkerTest extends IndexingWorkerTest with OnMongo
class MongoPurgeTest extends PurgeTest with OnMongo {
  // Beside what a query sees: no document of the source is left. Its pages are held to be gone after every case.
  override protected def assertGone(f: IndexFixture, id: String): Unit = {
    super.assertGone(f, id)
    assertEquals(mongo.document(f.namespace, id), None)
  }
}
class MongoProjectedAgainTest extends ProjectedAgainTest with OnMongo
class MongoIndexingPreferenceGateTest extends IndexingPreferenceGateTest with OnMongo {
  protected def chunksPerCandidate: Int = 4
  /** What an index without account control reads by words: for each source the chunks that were indexed, which for a
    * parked head are those of the head before it. */
  protected def indexedBodies(namespace: String): Option[List[String]] = Some(mongo.sources(namespace).toList.flatMap((_, source) => source.indexed.toList.flatMap(mongo.bodies)))
}
class MongoAuthorizedCandidateTest extends AuthorizedCandidateTest with OnMongo {
  protected def chunksPerCandidate: Int = 4
  protected def parkedHeads(namespace: String): Option[Set[String]] = Some(mongo.sources(namespace).collect { case (id, source) if source.parked => id }.toSet)
}
class MongoSemanticWindowTest extends SemanticWindowTest with OnMongo {
  protected def chunksPerCandidate: Int = 4
  // The index ranks through the port only: its semantic leg is the exact scan, which the case states by itself.
  protected def ranking(f: IndexFixture, vector: List[Double]): Option[List[String]] = None
}
/** The shared index's probe on MongoDB (`MongoRetrieval.probe`): the cases the in-memory index, PostgreSQL and
  * ClickHouse run. What only this store has of it is in `MongoIndexProbeSuite`. */
class MongoIndexProbeContract extends IndexProbeContract with OnMongo
