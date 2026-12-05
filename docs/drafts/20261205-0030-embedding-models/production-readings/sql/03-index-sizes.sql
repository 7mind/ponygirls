SELECT t.relname AS table_name, i.relname AS index_name, am.amname AS method, pg_relation_size(i.oid) AS bytes
FROM pg_index x JOIN pg_class i ON i.oid = x.indexrelid JOIN pg_class t ON t.oid = x.indrelid JOIN pg_am am ON am.oid = i.relam
WHERE t.relname IN ('ch_index_checkpoints','ch_chunks','ch_search_chunks')
ORDER BY bytes DESC;
