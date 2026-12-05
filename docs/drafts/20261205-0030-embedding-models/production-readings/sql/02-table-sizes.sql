SELECT n.nspname AS schema, c.relname AS table_name, c.reltuples::bigint AS estimated_rows,
       pg_relation_size(c.oid) AS heap_bytes,
       CASE WHEN c.reltoastrelid = 0 THEN 0 ELSE pg_total_relation_size(c.reltoastrelid) END AS toast_bytes,
       pg_indexes_size(c.oid) AS index_bytes,
       pg_total_relation_size(c.oid) AS total_bytes
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE c.relkind = 'r' AND n.nspname NOT IN ('pg_catalog','information_schema')
  AND c.relname IN ('ch_index_checkpoints','ch_index_checkpoint_refs','ch_chunks','ch_search_chunks','ch_generations','ch_jobs','ch_sources','ch_problem_passages','ch_problem_spans','ch_context_spans')
ORDER BY total_bytes DESC;
