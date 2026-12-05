SELECT stage, count(*) AS checkpoint_rows, count(*) FILTER (WHERE content_hash IS NULL) AS without_content_key,
       sum(octet_length(value)) AS raw_text_bytes, sum(pg_column_size(value)) AS stored_bytes
FROM ch_index_checkpoints GROUP BY stage ORDER BY stage;
