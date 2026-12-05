package chronicle

/** The stored form of a piece's vector, decided in this one place
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R29): the column that holds the vector, the
  * type to which a statement casts a vector it is given as a parameter, the function that reads a stored value's
  * number of dimensions, and the vector index of the search rows of a number of dimensions, by its name and its
  * definition. It has one value: 4-byte floats in a column of pgvector's type `vector`, of ch_chunks and of
  * ch_search_chunks, searched through an index over their normalized 2-byte form.
  *
  * The index statement of a start and the operator's command that a refused start names take the name and the
  * definition from here ([[PostgresLifecycle]]). The statements that write, copy, read, test, rank and clear a stored
  * vector (PassageStorage, Search, ArchiveIndex, and the shared CandidateSql) name the column, the cast and the
  * function in their own texts, which agree with these values: a unit that changes the stored form changes this
  * object and those statements, and no requirement that is stated over "the stored vector". */
object StoredVector {
  /** The column of ch_chunks and of ch_search_chunks that holds a piece's vector. */
  val column = "embedding"
  /** The type to which a statement casts a vector that it is given as a parameter. */
  val parameterType = "vector"
  /** The function that answers the number of dimensions of a stored value. */
  val dimensionsOf = "vector_dims"
  /** The name of the vector index of the search rows of `dimensions` dimensions. */
  def index(dimensions: Int): String = s"ch_search_hnsw_d$dimensions"
  /** What the index of `dimensions` dimensions is built on and of: the search rows whose vector has that many
    * dimensions, by the cosine distance of the normalized vector in its 2-byte form. */
  def indexDefinition(dimensions: Int): String =
    s"ON ch_search_chunks USING hnsw ((l2_normalize($column)::halfvec($dimensions)) halfvec_cosine_ops) WHERE $dimensionsOf($column)=$dimensions"
  /** The operator's build of [[index]] beside a serving release (psql, autocommit): the index a start would build, by
    * the same name and definition. */
  def indexBuild(dimensions: Int): String = s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${index(dimensions)} ${indexDefinition(dimensions)}"
}
