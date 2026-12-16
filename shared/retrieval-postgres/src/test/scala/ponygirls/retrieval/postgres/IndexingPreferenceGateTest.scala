package ponygirls.retrieval.postgres

import ponygirls.retrieval.contract.*
import java.nio.charset.StandardCharsets.UTF_8

class MemoryIndexingPreferenceGateTest extends IndexingPreferenceGateTest with OnMemory {
  protected def chunksPerCandidate: Int = 4
  // The in-memory index has no rows a case can read beside the port.
  protected def indexedBodies(namespace: String): Option[List[String]] = None
}
/** Beside the dual cases, what only PostgreSQL has: the rows of its lexical index, and a second reader of the window
  * case, the approximate (HNSW) index. */
class PostgresIndexingPreferenceGateTest extends IndexingPreferenceGateTest with OnPostgres {
  protected def chunksPerCandidate: Int = PostgresCandidatePolicy.annChunksPerCandidate
  protected def indexedBodies(namespace: String): Option[List[String]] = Some(PostgresBackend.tx { c =>
    Jdbc.rows(c,"SELECT body FROM pony_retrieval_head_chunks WHERE namespace=? ORDER BY source_id,ordinal",Jdbc.key(namespace))(r => new String(r.getBytes(1),UTF_8))
  })
  override protected def gateReaders(db: IndexFixture): List[IndexUnderTest] = {
    PostgresBackend.tx(c => DirectAnnReadFixture.ensureReady(c,gateProfile.space.dimensions))
    super.gateReaders(db):+new IndexUnderTest(PostgresBackend.store(new PostgresRetrieval(db.namespace,Some(gateProfile),GateWindow,0,Some(PostgresBackend.service -> gatePolicy))))
  }
}
