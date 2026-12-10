package ponygirls.retrieval.postgres

import ponygirls.retrieval.Vectors

/** Provisioned separately from Manifest initialization. All namespaces of this layout share the index for a dimension. */
object ManifestVectorIndex {
  private[postgres] val relation="pony_retrieval_mf_pieces"
  private[postgres] def expression(dimensions: Int,column: String): String =
    s"l2_normalize($column)::halfvec(${Vectors.dimensions(dimensions)})"
  private[postgres] def predicate(dimensions: Int,column: String): String = s"vector_dims($column)=$dimensions"

  def createSql(dimensions: Int): String =
    s"CREATE INDEX pony_retrieval_mf_hnsw_$dimensions ON $relation USING hnsw " +
      s"((${expression(dimensions,"embedding")}) halfvec_cosine_ops) WHERE ${predicate(dimensions,"embedding")}"
}
