-- Reading 34 (unit E2, round 2): sizes and visibility of ch_chunks and of its two (generation, …) indexes, to judge
-- what an index-only pass over ch_chunks_order would cost. Catalogue only.
SELECT c.relname, c.relkind, c.relpages, c.relallvisible, c.reltuples::bigint AS reltuples, pg_relation_size(c.oid) AS bytes,
       (SELECT indisunique FROM pg_index i WHERE i.indexrelid = c.oid) AS is_unique,
       (SELECT pg_get_indexdef(c.oid) WHERE c.relkind = 'i') AS definition
FROM pg_class c
WHERE c.relname IN ('ch_chunks', 'ch_chunks_order', 'ch_chunks_generation_identity') AND c.relnamespace = 'public'::regnamespace
ORDER BY c.relname;
