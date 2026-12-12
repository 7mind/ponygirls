package ponygirls.retrieval.postgres

import ponygirls.retrieval.{Vectors => CoreVectors,*}

class CandidateSqlTest extends munit.FunSuite {
  test("BA: a vector takes pgvector's text form") {
    assertEquals(Vectors.sql(List(1.0,0.0,0.0),3),"[1.0,0.0,0.0]")
  }
  test("BA: identifier-only SQL API cannot inject predicates") {
    assert(CandidateSql.annDistance(3,"ch.embedding").contains("halfvec(3)"))
    intercept[RetrievalError](CandidateSql.annDistance(3,"embedding) OR true --"))
    intercept[RetrievalError](AttributeKey.parse("name' OR true"))
    assert(CandidateSql.rerankCtes(RetrievalMode.Semantic,"source_id","halfvec(768)").contains("embedding <=> ?::halfvec(768) AS distance"))
    List("vector) OR true --","halfvec","halfvec(0)","text").foreach(refused => intercept[RetrievalError](CandidateSql.rerankCtes(RetrievalMode.Semantic,"source_id",refused)))
  }
  test("BA: the reranking relations of the shared index, as texts: what Haystack's and Manure's index sent before the cast of a query's vector became an argument of the function, in each mode") {
    val ranked="ranked AS(SELECT *,CASE WHEN document @@ websearch_to_tsquery('english',?) THEN ts_rank_cd(document,websearch_to_tsquery('english',?)) ELSE 0 END AS lex,embedding <=> ?::vector AS distance FROM candidates),ranked2 AS(SELECT *,row_number() OVER(ORDER BY lex DESC,id) AS lr,row_number() OVER(ORDER BY distance,id) AS vr FROM ranked),scored AS(SELECT *,"
    val sessions=" AS score FROM ranked2),sessions AS(SELECT DISTINCT ON(source_id) * FROM scored ORDER BY source_id,score DESC,id)"
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Lexical,"source_id","vector"),ranked+"lex"+sessions)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Semantic,"source_id","vector"),ranked+"1.0-distance"+sessions)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"source_id","vector"),ranked+"(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+1.0/(60+vr)"+sessions)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"source_id","vector",List("id"),Some("query")),ranked.replace("websearch_to_tsquery('english',?)","query")+"(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+1.0/(60+vr)"+sessions)
  }
  test("unit W, W-3: the reranking relations where a candidate may have no stored vector: the hybrid score has a second form, which counts the vector rank of a candidate that has a distance alone, and every other relation is the first form's; the first form is the text of a caller that names nothing and of one that names it; no other mode has a second form") {
    val ties=List("session_id","ordinal","id")
    val first="(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+1.0/(60+vr)"
    val required=CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id","halfvec(768)",ties,Some("query"))
    assert(required.contains(s"scored AS(SELECT *,$first AS score FROM ranked2)"),required)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id","halfvec(768)",ties,Some("query"),vectors=CandidateVectors.Required),required)
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"session_id","halfvec(768)",ties,Some("query"),vectors=CandidateVectors.Optional),
      required.replace(first,"(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+(CASE WHEN distance IS NULL THEN 0 ELSE 1.0/(60+vr) END)"))
    assertEquals(CandidateSql.rerankCtes(RetrievalMode.Hybrid,"source_id","vector",vectors=CandidateVectors.Optional),
      CandidateSql.rerankCtes(RetrievalMode.Hybrid,"source_id","vector").replace(first,"(CASE WHEN lex>0 THEN 1.0/(60+lr) ELSE 0 END)+(CASE WHEN distance IS NULL THEN 0 ELSE 1.0/(60+vr) END)"))
    List(RetrievalMode.Lexical,RetrievalMode.Semantic).foreach { mode =>
      assertEquals(CandidateSql.rerankCtes(mode,"source_id","vector",vectors=CandidateVectors.Required),CandidateSql.rerankCtes(mode,"source_id","vector"))
      intercept[RetrievalError](CandidateSql.rerankCtes(mode,"source_id","vector",vectors=CandidateVectors.Optional))
    }
  }
  test("BA: the settings of a candidate scan through the HNSW index, as production sets them") {
    assertEquals(CandidateSql.configureStatements,List("SET LOCAL hnsw.iterative_scan = strict_order","SET LOCAL hnsw.ef_search = 1000",
      "SET LOCAL hnsw.max_scan_tuples = 200000","SET LOCAL hnsw.scan_mem_multiplier = 4"))
  }
}
