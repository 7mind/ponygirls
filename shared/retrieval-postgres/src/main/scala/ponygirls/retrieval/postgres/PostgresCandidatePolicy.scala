package ponygirls.retrieval.postgres

object PostgresCandidatePolicy {
  /** A namespace holding at most this many published chunks ranks its semantic leg by an exact scan; above it the
    * approximate HNSW index (which can miss chunks it never reaches, e.g. beside large groups of identical vectors). */
  val exactScanChunks = 20000
  /** Above `exactScanChunks` the HNSW scan reads this many chunks per window slot before keeping each source's best. */
  val annChunksPerCandidate = 4
  /** `hnsw.ef_search`, at the largest value pgvector 0.8.7 takes (`hnsw.h:62`): the size of the candidate list of the
    * HNSW scan's graph search (`hnswscan.c:60`). Under the iterative scan of [[CandidateSql.configureStatements]] the
    * index returns in batches of at most this many graph elements, the first from that search and each later one
    * from the nearest candidates discarded so far (`hnswscan.c:73-91`); an element gives the heap rows it holds one by
    * one, up to 10 (`hnsw.h:69`, `hnswscan.c:298-331`), and in strict order a row nearer than the last row the index
    * emitted is dropped (`hnswscan.c:318-324`). The first search runs whole before a row is returned and before
    * `maxScanTuples` or the scan's memory are consulted (`hnswscan.c:254-271`). The value sizes that search's
    * candidate list and its visited table (`hnswutils.c:677-684`); whether a scan uses more memory before its first
    * row at a larger value was not measured. The value does not bound what a scan loads or returns before it ends. */
  val efSearch = 1000
  val maxScanTuples = 200000
  val scanMemoryMultiplier = 4
}
