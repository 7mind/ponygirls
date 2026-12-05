-- PostgresLifecycle.scala:146, for vectors of 2 components.
CREATE INDEX IF NOT EXISTS ch_search_hnsw_d2 ON ch_search_chunks USING hnsw ((l2_normalize(embedding)::halfvec(2)) halfvec_cosine_ops) WHERE vector_dims(embedding)=2;
