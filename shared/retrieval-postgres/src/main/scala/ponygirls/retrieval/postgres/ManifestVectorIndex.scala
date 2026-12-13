package ponygirls.retrieval.postgres

import ponygirls.retrieval.Vectors

/** The retired pieces index, retained only for old-index coexistence controls. */
object ManifestVectorIndex {
  def name(dimensions: Int): String = s"pony_retrieval_mf_hnsw_${Vectors.dimensions(dimensions)}"

  def createSql(dimensions: Int): String = ManifestAnnIndex.createSql(dimensions)
    .replace(ManifestAnnIndex.name(dimensions),name(dimensions))
    .replace(ManifestAnnIndex.relation,"pony_retrieval_mf_pieces")
    // These controls check the index identity, not legacy graph recall; keep its build cheap.
    .replace(" WHERE "," WITH (m=2,ef_construction=4) WHERE ")
}
