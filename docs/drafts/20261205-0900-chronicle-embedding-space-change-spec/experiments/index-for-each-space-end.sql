-- A step towards the end of a change between two spaces of the same dimensions, on the tables that
-- index-for-each-space.sql left (specification 6.7, section 11 O7): a tenth of the rows of the earlier profile is
-- retired (deleted), then the table is vacuumed. That is the proportion at which the table's own setting asks for a
-- vacuum on the team's database: after 100,000 deleted rows (migration 026).
-- D: the dead entries are in the one graph, which serves. S: the index of the earlier profile is dropped first.
-- A first attempt deleted all 100,000 earlier rows at once: the vacuum of the shared graph ran 26 min 26 s in one
-- run and 9 min 30 s in a second without finishing, and both were cancelled. Their output is not kept.
\set ON_ERROR_STOP 1
\pset pager off
SET hnsw.iterative_scan = strict_order; SET hnsw.ef_search = 200; SET hnsw.max_scan_tuples = 200000; SET hnsw.scan_mem_multiplier = 4;
\echo == 5a. D: 10,000 of the 100,000 rows of the earlier profile are deleted; the vacuum takes their entries out of the graph that serves
DELETE FROM x_d WHERE profile='p1' AND ordinal<=10000;
\timing on
VACUUM x_d;
\timing off
\echo == 5b. S: the index of the earlier profile is dropped; then the same deletion and vacuum
\timing on
DROP INDEX x_s_hnsw_p1;
\timing off
DELETE FROM x_s WHERE profile='p1' AND ordinal<=10000;
\timing on
VACUUM x_s;
\timing off
SELECT c.relname AS index,pg_size_pretty(pg_relation_size(c.oid)) AS size FROM pg_class c WHERE c.relname IN ('x_d_hnsw_d768','x_s_hnsw_p2') ORDER BY 1;
\echo == 5c. the leg of the new profile afterwards: D reads the graph that holds both, S its own
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT ch.id FROM x_d ch WHERE vector_dims(ch.embedding)=768 AND ch.profile='p2'
  ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize((SELECT embedding FROM x_q)::vector)::halfvec(768) LIMIT 1000;
EXPLAIN (ANALYZE,BUFFERS,COSTS OFF,TIMING OFF) SELECT ch.id FROM x_s ch WHERE ch.profile='p2'
  ORDER BY l2_normalize(ch.embedding)::halfvec(768) <=> l2_normalize((SELECT embedding FROM x_q)::vector)::halfvec(768) LIMIT 1000;
DROP TABLE x_d, x_s, x_old, x_new, x_q;
