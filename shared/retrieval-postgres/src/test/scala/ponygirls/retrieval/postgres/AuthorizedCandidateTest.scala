package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*

class MemoryAuthorizedCandidateTest extends AuthorizedCandidateTest with OnMemory {
  protected def chunksPerCandidate: Int = 4
  // The in-memory index has no rows a case can read beside the port.
  protected def parkedHeads(namespace: String): Option[Set[String]] = None
}
/** Beside the dual cases, what only PostgreSQL has: the adapter's default window, and a second reader of the window
  * cases, the approximate (HNSW) index, whose use the query plan shows. */
class PostgresAuthorizedCandidateTest extends AuthorizedCandidateTest with OnPostgres {
  protected def chunksPerCandidate: Int = PostgresCandidatePolicy.annChunksPerCandidate
  import ControlledFixtures.*
  private val ProductionCandidatesPerLeg = 1000
  protected def parkedHeads(namespace: String): Option[Set[String]] =
    Some(PostgresBackend.tx(c => Jdbc.rows(c,"SELECT id FROM pony_retrieval_sources WHERE namespace=? AND head_parked",Jdbc.key(namespace))(r => Jdbc.unkey(r.getString(1)))).toSet)
  /** The namespace is below the exact-scan threshold; the second index ranks it through the HNSW index, which the planner
    * takes for a namespace that is most of its table (as in production) and here once sorts are discouraged. */
  override protected def readers(f: IndexFixture,probe: RetrievalQuery): List[IndexUnderTest] = {
    val approximate=new PostgresRetrieval(f.namespace,f.profile,Window,0)
    val plan=PostgresBackend.tx { c =>
      DirectAnnReadFixture.ensureReady(c,Dimensions)
      Jdbc.exec(c,"SET LOCAL enable_sort = off")
      CandidateSql.configureStatements.foreach(Jdbc.exec(c,_))
      DirectAnnReadFixture.explain(c,approximate.plan(c,probe,Some(leaning(0.0))))
    }
    assert(DirectAnnReadFixture.walked(plan,Dimensions),plan)
    List(f.index,new IndexUnderTest(PostgresBackend.store(approximate,c => { Jdbc.exec(c,"SET LOCAL enable_sort = off"); () })))
  }

  test("Contract: the production candidate window is 1000 per leg") {
    assertEquals(CandidatePolicy.candidatesPerLeg,ProductionCandidatesPerLeg)
    assertEquals(new PostgresRetrieval("production-window",None).candidatesPerLeg,ProductionCandidatesPerLeg)
  }
}
