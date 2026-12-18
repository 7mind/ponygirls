package ponygirls.retrieval.clickhouse

import cats.effect.unsafe.IORuntime
import distage.{DIKey, ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import ponygirls.retrieval.contract.*
import ponygirls.testkit.CatsFixture

// The contract suites of the retrieval index (`ponygirls.retrieval.contract`, the test sources of `shared/model-http`) on
// ClickHouse: every case that runs on the in-memory index and on PostgreSQL (`shared/retrieval-postgres`) runs here.

class ClickHouseRetrievalContractTest extends RetrievalContractTest with ManyUnits {
  // The sources' rows are declared under the beginnings of keys of a query's id prefixes (`RetrievalStatements.beginnings`).
  protected def readsUnderIdPrefixes: Boolean = true
}
class ClickHousePublicationFenceTest extends PublicationFenceTest with OnClickHouse
final class ClickHouseIndexingWorkerTest extends IndexingWorkerTest {
  protected def repo = Repo.Prod
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(memoizationRoots = base.memoizationRoots + DIKey[WorkerBackend], moduleOverrides = base.moduleOverrides ++ new ModuleDef {
      make[WorkerBackend].tagged(Repo.Prod).fromResource { (cats: CatsFixture, runtime: IORuntime) =>
        cats.managed(ClickHouseBackend.owned(runtime).map(backend => WorkerBackend(backend, backend.checkQueues)))
      }
    })
  }
}
class ClickHousePurgeTest extends PurgeTest with OnClickHouse {
  // Beside what a query sees: no live row of the index's kinds is left of the source.
  override protected def assertGone(f: IndexFixture, id: String): Unit = {
    super.assertGone(f, id)
    assertEquals(clickhouse.rowsOf(f.namespace, id), Vector.empty)
  }
}
class ClickHouseProjectedAgainTest extends ProjectedAgainTest with OnClickHouse
class ClickHouseIndexingPreferenceGateTest extends IndexingPreferenceGateTest with OnClickHouse {
  protected def chunksPerCandidate: Int = 4
  /** What a query by words can reach in the table the text index is over: for each source the chunks an index without
    * account control reads, which for a parked head are those of the head before it. */
  protected def indexedBodies(namespace: String): Option[List[String]] = Some(clickhouse.sources(namespace).toList.flatMap { (id, source) =>
    source.indexed.toList.flatMap(staged => clickhouse.bodies(Names.Chunks, namespace, id, staged.stage))
  })
}
class ClickHouseAuthorizedCandidateTest extends AuthorizedCandidateTest with ManyUnits {
  // The exact scan groups by source before taking the window, without an ANN chunk oversampling window.
  protected def chunksPerCandidate: Int = 1
  protected def parkedHeads(namespace: String): Option[Set[String]] = Some(clickhouse.sources(namespace).collect { case (id, source) if source.parked => id }.toSet)
}
class ClickHouseSemanticWindowTest extends SemanticWindowTest with OnClickHouse {
  protected def chunksPerCandidate: Int = 4
  // The index ranks through the port only: its semantic leg is the exact scan, which the case states by itself.
  protected def ranking(f: IndexFixture, vector: List[Double]): Option[List[String]] = None
}
/** The shared index's probe on ClickHouse (`ClickHouseRetrieval.probe`): the cases the in-memory index and PostgreSQL
  * run. What only this store has of it is in `ClickHouseIndexProbeSuite`. */
class ClickHouseIndexProbeContract extends IndexProbeContract with OnClickHouse
