-- U7c reading c4 (sizes only, from the catalogue; the form of reading 02): the relations that a walk reads.
-- Answers the outline's point 9: the sizes of the tables that hold the messages, which no reading took (the
-- model-change specification's 2.1 and 15.1), and of the tables of the walk's probes.
SELECT n.nspname AS schema, c.relname AS table_name, c.reltuples::bigint AS estimated_rows,
       pg_relation_size(c.oid) AS heap_bytes,
       CASE WHEN c.reltoastrelid = 0 THEN 0 ELSE pg_total_relation_size(c.reltoastrelid) END AS toast_bytes,
       pg_indexes_size(c.oid) AS index_bytes,
       pg_total_relation_size(c.oid) AS total_bytes
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE c.relkind = 'r' AND n.nspname NOT IN ('pg_catalog','information_schema')
  AND c.relname IN ('ch_epoch_messages','ch_messages','ch_revisions','ch_revision_info','ch_epochs','ch_index_checkpoints','ch_index_checkpoint_refs','ch_generations','ch_generation_lineage','ch_jobs','ch_sources','ch_reindex_members')
ORDER BY total_bytes DESC;
