package chronicle

/** The stored form of a piece's vector, decided in this one place
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R29): the column that holds the vector, the
  * function that reads a stored value's number of dimensions, and the vector index of the search rows of a number of
  * dimensions, by its name and its definition. It has one value: 4-byte floats in a column of pgvector's type
  * `vector`, of ch_chunks and of ch_search_chunks, searched through an index over their normalized 2-byte form.
  *
  * The index statement of a start and the operator's command that a refused start names take the name and the
  * definition from here ([[PostgresLifecycle]]). The statements that write, copy, read, test, rank and clear a stored
  * vector (PassageStorage, Search, ArchiveIndex, and the shared CandidateSql) name the column, the function and the
  * type to which they cast a vector that they are given as a parameter (`vector`) in their own texts, which agree
  * with these values: a unit that changes the stored form changes this object and those statements, and no
  * requirement that is stated over "the stored vector". The type of a parameter's cast is no value of this object:
  * no statement takes it from here. */
object StoredVector {
  /** The column of ch_chunks and of ch_search_chunks that holds a piece's vector. */
  val column = "embedding"
  /** The names of the stored forms that this release serves, as the row of an embedding space names the form of the
    * space's vectors in `ch_embedding_spaces.vector_form`. No release makes that column yet: the unit that gives the
    * spaces registered from then on another stored form adds it
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1), with `piece` for the form of this object.
    * A start refuses a database in which a space of a form that is not listed here, or of no recorded form, is
    * registered ([[PostgresLifecycle]]); a release that serves a further form lists its name here. */
  val forms: List[String] = List("piece")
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
