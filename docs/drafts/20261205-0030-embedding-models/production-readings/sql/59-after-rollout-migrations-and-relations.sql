-- Reading 59 (after another work's rollout of 2026-12-06 10:23 UTC): the migrations' ledger and which relations exist,
-- the two tables of migration 040 among them. Catalogue and the ledger's numbers only.
SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
       pg_postmaster_start_time() AT TIME ZONE 'utc' AS postmaster_started_utc,
       (SELECT string_agg(m::text, ',' ORDER BY m) FROM (SELECT (to_jsonb(t) ->> (SELECT a.attname FROM pg_attribute a WHERE a.attrelid = 'ch_schema_migrations'::regclass AND a.attnum = 1))::int AS m FROM ch_schema_migrations t) x) AS applied_migrations,
       (SELECT string_agg(r || '=' || (to_regclass(r) IS NOT NULL)::text, ' ' ORDER BY r) FROM unnest(ARRAY['ch_embedding_manifests','ch_embedding_space_changes','ch_run_continuations','ch_model_minutes','ch_search_words']) r) AS relations,
       (SELECT string_agg(c.relname || ':' || (x.indisvalid)::text || ':' || pg_relation_size(c.oid)::text, ' ' ORDER BY c.relname) FROM pg_index x JOIN pg_class c ON c.oid = x.indexrelid WHERE x.indrelid = to_regclass('ch_search_chunks')) AS search_chunk_indexes;
