package ponygirls.retrieval.postgres

import ponygirls.retrieval.*

/** Whether every candidate of a fusion has a stored vector. `Required`: each has one, as every caller's candidates
  * had before the value. `Optional`: a candidate may have none (`embedding` is NULL): it has no distance, takes no
  * place among the vector ranks of the others, and its hybrid score is its lexical part alone: the reciprocal of
  * 60 and its lexical rank where it has lexical credit (`lex>0`), and 0 where it has none. The lexical ranks are
  * of all candidates, those without a vector included. */
enum CandidateVectors { case Required, Optional }

/** Shared executable PostgreSQL ranking policy. Authorization remains inside each
  * caller's SQL relation BEFORE the returned ANN order/limit; never post-filter IDs.
  * Column arguments are identifiers, not SQL predicates or user fragments.
  */
object CandidateSql {
  private def column(value: String): String = {
    RetrievalChecks(value.matches("[a-z_][a-z_0-9]*(\\.[a-z_][a-z_0-9]*)?"),"config","invalid ranking column")
    value
  }
  def annDistance(dimensions: Int,embeddingColumn: String): String = {
    ponygirls.retrieval.Vectors.dimensions(dimensions)
    s"l2_normalize(${column(embeddingColumn)})::halfvec($dimensions) <=> l2_normalize(?::vector)::halfvec($dimensions)"
  }
  def score(mode: RetrievalMode): String = mode match {
    case RetrievalMode.Lexical => "lex"
    case RetrievalMode.Semantic => "1.0-distance"
    case RetrievalMode.Hybrid => s"(CASE WHEN lex>0 THEN 1.0/(${CandidatePolicy.reciprocalRankConstant}+lr) ELSE 0 END)+1.0/(${CandidatePolicy.reciprocalRankConstant}+vr)"
  }
  /** The second form of the hybrid score, for candidates of which some have no stored vector
    * ([[CandidateVectors.Optional]]): the first form's lexical part, and the vector part of a candidate that has a
    * distance alone. A candidate without a vector has a NULL distance, which the vector ranks order after every
    * distance, so the ranks of the candidates that have one are numbered as without it; its own vector rank is not
    * read, and its score is its lexical part: `1.0/(60+lr)` where `lex>0`, and 0 where its document satisfies the
    * query without credit (a query of negated terms alone), with which it stays a candidate after every candidate
    * of a positive score. `lr` numbers all candidates, so a candidate without a vector that has more credit
    * stands before one with a vector, whose lexical rank is then later than among the candidates with a vector
    * alone. [[score]] is the first form and is not changed by this one. */
  private def scoreWithoutVectors: String =
    s"(CASE WHEN lex>0 THEN 1.0/(${CandidatePolicy.reciprocalRankConstant}+lr) ELSE 0 END)+(CASE WHEN distance IS NULL THEN 0 ELSE 1.0/(${CandidatePolicy.reciprocalRankConstant}+vr) END)"
  /** The type of a stored vector, to which a statement casts the query's vector that it is given as a parameter:
    * pgvector's `vector`, or its `halfvec` of a stated number of dimensions. A type's name, not an SQL fragment. */
  private def vectorType(value: String): String = {
    RetrievalChecks(value.matches("vector|halfvec\\([1-9][0-9]{0,3}\\)"),"config","invalid vector type")
    value
  }
  /** Input candidates: id, entity key, document (tsvector), embedding (the stored vector, of the type `stored`) and the
    * `tieBreak` columns, which order exactly equal scores (ascending, NULLs last; the last one unique). The distance
    * is between a candidate's stored vector and the query's vector, the statement's parameter cast to `stored`.
    * `lexical`: a column of the candidates of the type `tsquery` that holds the word query; none: the typed text,
    * bound twice before the query's vector. `vectors`: with [[CandidateVectors.Required]], which every caller that
    * names nothing has, the text is what it was before the parameter, to the character; with
    * [[CandidateVectors.Optional]] a candidate's `embedding` may be NULL and the hybrid score is the second form
    * ([[scoreWithoutVectors]]), every other relation unchanged. Only the hybrid mode has that form: a semantic
    * score is a distance, and a lexical one reads no vector. */
  def rerankCtes(mode: RetrievalMode,entityColumn: String,stored: String,tieBreak: List[String]=List("id"),lexical: Option[String]=None,vectors: CandidateVectors=CandidateVectors.Required): String = {
    val entity=column(entityColumn)
    RetrievalChecks(tieBreak.nonEmpty,"config","invalid ranking tie-break")
    val ties=tieBreak.map(column).mkString(",")
    val query=lexical.fold("websearch_to_tsquery('english',?)")(column)
    val credit=s"CASE WHEN document @@ $query THEN ts_rank_cd(document,$query) ELSE 0 END"
    val fused=vectors match {
      case CandidateVectors.Required => score(mode)
      case CandidateVectors.Optional =>
        RetrievalChecks(mode==RetrievalMode.Hybrid,"config","only the hybrid score has a form for candidates without a vector")
        scoreWithoutVectors
    }
    s"ranked AS(SELECT *,$credit AS lex,embedding <=> ?::${vectorType(stored)} AS distance FROM candidates),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,$ties) AS lr,row_number() OVER(ORDER BY distance,$ties) AS vr FROM ranked),scored AS(SELECT *,$fused AS score FROM ranked2),sessions AS(SELECT DISTINCT ON($entity) * FROM scored ORDER BY $entity,score DESC,$ties)"
  }
  val configureStatements: List[String] = List(
    "SET LOCAL hnsw.iterative_scan = strict_order",
    s"SET LOCAL hnsw.ef_search = ${PostgresCandidatePolicy.efSearch}",
    s"SET LOCAL hnsw.max_scan_tuples = ${PostgresCandidatePolicy.maxScanTuples}",
    s"SET LOCAL hnsw.scan_mem_multiplier = ${PostgresCandidatePolicy.scanMemoryMultiplier}")
}
