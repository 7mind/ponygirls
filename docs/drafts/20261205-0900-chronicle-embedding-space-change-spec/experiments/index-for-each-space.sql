-- One vector index for each dimension (today, layout D) against one for each profile, that is for each embedding space
-- of an annotation identity (layout S), for a change between two spaces of the same dimensions (specification 3.5, 6.4,
-- section 11 O7). Two tables of the shape of ch_search_chunks with the same rows: 100,000 rows of the earlier profile
-- 'p1' and, added later, 10,000 rows of the new profile 'p2', all of 768 components. The vectors are uniform random
-- numbers: they have no structure, so a query of one "space" is as near to the rows of the other as to its own. That
-- is the worst case for a shared index and no prediction for two real models.
-- This file: the layouts, what the adopting start creates, what the insertions meet, and the plans of a leg.
-- index-for-each-space-end.sql, run after it on the same tables: the end of the change. It drops the tables.
-- psql variables: none. Run in a database made by schema.sql.
\set ON_ERROR_STOP 1
\pset pager off
DROP TABLE IF EXISTS x_d, x_s, x_old, x_new, x_q;
CREATE TABLE x_old(LIKE ch_search_chunks INCLUDING STORAGE);
CREATE TABLE x_new(LIKE ch_search_chunks INCLUDING STORAGE);
INSERT INTO x_old(id,generation,session_id,revision,profile,document,embedding,ordinal)
  SELECT gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),1,'p1',''::tsvector,
    (SELECT array_agg((random()-0.5)::real) FROM generate_series(1,768) WHERE i>0)::vector,i FROM generate_series(1,100000) i;
INSERT INTO x_new(id,generation,session_id,revision,profile,document,embedding,ordinal)
  SELECT gen_random_uuid(),gen_random_uuid(),gen_random_uuid(),1,'p2',''::tsvector,
    (SELECT array_agg((random()-0.5)::real) FROM generate_series(1,768) WHERE i>0)::vector,i FROM generate_series(1,10000) i;
CREATE TABLE x_d(LIKE ch_search_chunks INCLUDING STORAGE);
CREATE TABLE x_s(LIKE ch_search_chunks INCLUDING STORAGE);
INSERT INTO x_d SELECT * FROM x_old;
INSERT INTO x_s SELECT * FROM x_old;
VACUUM (ANALYZE) x_d; VACUUM (ANALYZE) x_s;
SELECT count(*) AS rows,pg_size_pretty(pg_relation_size('x_d')) AS heap,
  pg_size_pretty(pg_relation_size((SELECT reltoastrelid FROM pg_class WHERE oid='x_d'::regclass))) AS out_of_line FROM x_d;

\echo == 1. The index of the earlier rows, as each layout has it before the change (a build over 100,000 rows)
\timing on
CREATE INDEX x_d_hnsw_d768 ON x_d USING hnsw ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops) WHERE vector_dims(embedding)=768;
CREATE INDEX x_s_hnsw_p1 ON x_s USING hnsw ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops) WHERE profile='p1';
\timing off
SELECT c.relname AS index,pg_size_pretty(pg_relation_size(c.oid)) AS size FROM pg_class c WHERE c.relname IN ('x_d_hnsw_d768','x_s_hnsw_p1') ORDER BY 1;

\echo == 2. What the adopting start creates. D: nothing, the index of 768 dimensions exists. S: the index of the new profile, which no row has yet.
\echo ==    The predicate on the plain column reads the heap only; the predicate vector_dims(embedding) reads every vector out of line.
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT count(*) FROM x_s WHERE profile='p2';
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT count(*) FROM x_s WHERE vector_dims(embedding)=256;
BEGIN;
\timing on
CREATE INDEX x_s_hnsw_p2 ON x_s USING hnsw ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops) WHERE profile='p2';
\timing off
SELECT l.mode,l.granted FROM pg_locks l WHERE l.relation='x_s'::regclass AND l.pid=pg_backend_pid() ORDER BY 1;
COMMIT;

\echo == 3. What the insertions of the change meet: 10,000 rows of the new profile, one statement
\echo ==    D: into the graph that holds the 100,000 earlier entries
\timing on
INSERT INTO x_d SELECT * FROM x_new;
\timing off
\echo ==    S: into the own, empty graph of the new profile (the index of the earlier profile takes no entry)
\timing on
INSERT INTO x_s SELECT * FROM x_new;
\timing off
VACUUM (ANALYZE) x_d; VACUUM (ANALYZE) x_s;
SELECT c.relname AS index,pg_size_pretty(pg_relation_size(c.oid)) AS size FROM pg_class c WHERE c.relname IN ('x_d_hnsw_d768','x_s_hnsw_p1','x_s_hnsw_p2') ORDER BY 1;

\echo == 4. A semantic leg of the new profile during the change, with the settings of the server (CandidateSql.configureStatements)
\echo ==    The query vector is a row of the EARLIER profile: in the shared graph that row is the nearest entry.
CREATE TABLE x_q AS SELECT embedding FROM x_old ORDER BY id LIMIT 1;
SET hnsw.iterative_scan = strict_order; SET hnsw.ef_search = 200; SET hnsw.max_scan_tuples = 200000; SET hnsw.scan_mem_multiplier = 4;
\echo == 4a. D, the shape of the statement of today (Search.scala:348): the dimension as a literal, the profile as a filter
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT ch.id FROM x_d ch WHERE vector_dims(ch.embedding)=768 AND ch.profile='p2'
  ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize((SELECT embedding FROM x_q)::vector)::halfvec(768) LIMIT 1000;
\echo == 4b. S, the profile as a literal and no test of the dimension: the index of the profile, and no row removed
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT ch.id FROM x_s ch WHERE ch.profile='p2'
  ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize((SELECT embedding FROM x_q)::vector)::halfvec(768) LIMIT 1000;
\echo == 4c. S, the same with the test of the dimension kept, as the statement has it today: which plan the planner takes
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT ch.id FROM x_s ch WHERE vector_dims(ch.embedding)=768 AND ch.profile='p2'
  ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize((SELECT embedding FROM x_q)::vector)::halfvec(768) LIMIT 1000;
\echo == 4d. S, the profile as a parameter: a generic plan cannot prove the predicate of the index, a custom plan can
PREPARE leg(text) AS SELECT ch.id FROM x_s ch WHERE ch.profile=$1
  ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize((SELECT embedding FROM x_q)::vector)::halfvec(768) LIMIT 1000;
SET plan_cache_mode = force_generic_plan;
EXPLAIN (COSTS OFF) EXECUTE leg('p2');
SET plan_cache_mode = force_custom_plan;
EXPLAIN (COSTS OFF) EXECUTE leg('p2');
RESET plan_cache_mode;
\echo == 4e. S, the profile only through a sub-select, as IndexProfiles.compatibleSql has it today: the index of the profile is not taken
EXPLAIN (COSTS OFF) SELECT ch.id FROM x_s ch WHERE EXISTS(SELECT 1 FROM (VALUES('p2')) c(profile) WHERE c.profile=ch.profile OFFSET 0)
  ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize((SELECT embedding FROM x_q)::vector)::halfvec(768) LIMIT 1000;
\echo == 4f. S, a leg over the earlier profile (a return, 7.2): its own index
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT ch.id FROM x_s ch WHERE ch.profile='p1'
  ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize((SELECT embedding FROM x_q)::vector)::halfvec(768) LIMIT 1000;
