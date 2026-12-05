-- What the index of a dimension that no row has costs to create (U7.R7): a table of the shape of ch_search_chunks
-- (its `embedding` stored out of line and not compressed, as migration 001 stores it) with 100,000 vectors of 768
-- components, and the index of 256 dimensions as the start creates it (PostgresLifecycle.scala:146), first inside a
-- transaction, then CONCURRENTLY.
\set ON_ERROR_STOP 1
DROP TABLE IF EXISTS x_search;
CREATE TABLE x_search(LIKE ch_search_chunks INCLUDING STORAGE);
INSERT INTO x_search(id,generation,session_id,revision,profile,document,embedding,ordinal)
  SELECT gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),1,'p',''::tsvector,
    (SELECT array_agg(random()::real) FROM generate_series(1,768) WHERE i>0)::vector,i FROM generate_series(1,100000) i;
VACUUM (ANALYZE) x_search;
SELECT count(*) AS rows,pg_size_pretty(pg_relation_size('x_search')) AS heap,
  pg_size_pretty(pg_relation_size((SELECT reltoastrelid FROM pg_class WHERE oid='x_search'::regclass))) AS out_of_line FROM x_search;
\echo == the predicate alone: the vector of every row is read out of line to learn its dimensions
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT count(*) FROM x_search WHERE vector_dims(embedding)=256;
\echo == inside a transaction, as a start creates it: the time, and the lock it holds on the table until the transaction ends
BEGIN;
\timing on
CREATE INDEX IF NOT EXISTS x_search_hnsw_d256 ON x_search USING hnsw ((l2_normalize(embedding)::halfvec(256)) halfvec_cosine_ops) WHERE vector_dims(embedding)=256;
\timing off
SELECT l.mode,l.granted FROM pg_locks l WHERE l.relation='x_search'::regclass AND l.pid=pg_backend_pid() ORDER BY 1;
ROLLBACK;
\echo == CONCURRENTLY, as an operator builds it beside a serving release: the time, and the lock while it runs is SHARE UPDATE EXCLUSIVE
\timing on
CREATE INDEX CONCURRENTLY IF NOT EXISTS x_search_hnsw_d256 ON x_search USING hnsw ((l2_normalize(embedding)::halfvec(256)) halfvec_cosine_ops) WHERE vector_dims(embedding)=256;
\timing off
SELECT indisvalid AS valid,pg_size_pretty(pg_relation_size(indexrelid)) AS size FROM pg_index WHERE indexrelid='x_search_hnsw_d256'::regclass;
\echo == the same index found at a later start: no scan
\timing on
CREATE INDEX IF NOT EXISTS x_search_hnsw_d256 ON x_search USING hnsw ((l2_normalize(embedding)::halfvec(256)) halfvec_cosine_ops) WHERE vector_dims(embedding)=256;
\timing off
DROP TABLE x_search;
