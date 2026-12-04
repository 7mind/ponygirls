-- The word lists of migration 036, built on an existing archive beside the serving release
-- (docs/drafts/20261204-2000-chronicle-word-search-spec.md, section 6; docs/operations.md, "Word lists (migration 036)").
-- A start of the release that has migration 036 builds the lists itself only on an archive of at most 10,000 search
-- rows and 50,000 sources; a larger one it refuses until this script has ended with `BUILD036.result|built`.
--
-- Run it with psql in autocommit (no -1, no surrounding BEGIN), as the role that owns the service's tables, from any
-- directory (the migration file is found beside this one):
--   psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/build-036-search-words.sql
--   psql -X -q -v ON_ERROR_STOP=1 -c 'SET ROLE <owner>' -f chronicle/scripts/build-036-search-words.sql    (an admin session)
--   psql -X -q -v ON_ERROR_STOP=1 -v from=<uuid> -v until=<uuid> -f …    (only the lists of the search rows with from < id < until)
-- It works in the schema where its session makes relations (current_schema()), as a start does.
--
-- Steps. (1) A preflight that reads only and creates nothing: the role, the server (PostgreSQL 18, Unicode 16.0), the
-- counts of search rows, lists and sources, and the probe: a digest of the word lists of every scalar value, which must
-- be the one the tests hold (WordRulePostgresTest); a database whose parser or Unicode tables give another digest is
-- refused. (2) The objects: migrations/036_search_words.sql, the file a start runs, under lock_timeout 5 s; a
-- statement that does not get its lock in time fails and has changed nothing, and the script is run again. (3) The
-- lists of the search rows that have none, 2,000 rows a batch in id order, each batch committed. A batch that fails
-- foreign_key_violation (the serving release retired a search row the batch had selected) is run again, at most 5 times
-- in a row. A batch that fails for another reason stops the script: the error names the ids, and nothing but the ids,
-- of the batch's search rows whose chunk is outside the functions' domain (no text or summary string, or tags that are
-- no array); every earlier batch stays committed. (4) The metadata lists of the head revisions that have none. (5) The
-- index ch_search_words_fts, built concurrently. (6) The final check (no search row without a list, no head without
-- metadata lists, the index valid) and only then the ledger row 36.
--
-- It only inserts into ch_search_words, sets the `words` of head rows of ch_revision_info that have none, and creates
-- objects. It can be interrupted at any point and run again: what exists is passed over. An interrupted index build
-- leaves an invalid index, which the final check reports: DROP INDEX CONCURRENTLY ch_search_words_fts; and the script
-- again. A run confined by `from` or `until` ends after step 3 with `BUILD036.result|range-complete`, so that several
-- sessions can share the lists; a run without them does the rest.
--
-- Prints `BUILD036.<key>|<value>` lines, which carry names, counts and ids and never stored text; the last line is
-- `BUILD036.result|<outcome>`. A refusal of the preflight happens before any object and exits 3.
-- Tested by chronicle/server/src/test/scala/chronicle/SearchWordsMigrationTest.scala.
\set ON_ERROR_STOP on
\pset pager off
\pset format unaligned
\pset tuples_only on
\pset fieldsep '|'
-- The digest of the probe on PostgreSQL 18 with the Unicode 16.0 tables, in a database of locale C and in one of libc
-- C.UTF-8 (the specification's R14; the probe below is that statement with the functions' bodies written out, since
-- no function exists yet).
\set probe_expected 67d02b745ee69cac686c8bf425812dfd
\set batch_rows 2000
\set batch_repetitions 5
\set b_confined false
\if :{?from}
\set b_confined true
\else
\set from 00000000-0000-0000-0000-000000000000
\endif
\if :{?until}
\set b_confined true
\else
\set until ffffffff-ffff-ffff-ffff-ffffffffffff
\endif
\if :{?lock_timeout}
\else
\set lock_timeout 5s
\endif
SET statement_timeout = 0;
SET lock_timeout = 0;

-- (1) The preflight.
SELECT current_database() AS b_database, coalesce(current_schema()::text, '') AS b_schema, current_user AS b_user,
  coalesce((SELECT pg_get_userbyid(c.relowner)::text FROM pg_class c
    WHERE c.relname = 'ch_search_chunks' AND c.relkind = 'r' AND c.relnamespace = current_schema()::regnamespace), '') AS b_search_owner,
  coalesce((SELECT pg_get_userbyid(c.relowner)::text FROM pg_class c
    WHERE c.relname = 'ch_revision_info' AND c.relkind = 'r' AND c.relnamespace = current_schema()::regnamespace), '') AS b_info_owner,
  current_setting('server_version_num')::integer / 10000 AS b_version, unicode_version() AS b_unicode \gset
SELECT :'b_search_owner' <> '' AND :'b_info_owner' <> '' AS b_tables,
  :'b_user' = :'b_search_owner' AND :'b_user' = :'b_info_owner' AS b_owner,
  :b_version = 18 AND :'b_unicode' = '16.0' AS b_server,
  format('psql -X -q -v ON_ERROR_STOP=1 -c ''SET ROLE %I'' -f chronicle/scripts/build-036-search-words.sql', :'b_search_owner') AS b_as_owner \gset
\echo BUILD036.database|:b_database
\echo BUILD036.schema|:b_schema
\echo BUILD036.role|:b_user
\echo BUILD036.owner.ch_search_chunks|:b_search_owner
\echo BUILD036.owner.ch_revision_info|:b_info_owner
\if :b_tables
\else
\echo BUILD036.result|refused-missing-tables
DO $$ BEGIN RAISE EXCEPTION 'build-036 refused before any object: ch_search_chunks and ch_revision_info are not both tables of the schema in which this session makes relations'; END $$;
\endif
\if :b_owner
\else
\echo BUILD036.as_owner|:b_as_owner
\echo BUILD036.result|refused-another-role
DO $$ BEGIN RAISE EXCEPTION 'build-036 refused before any object: this session''s role does not own ch_search_chunks and ch_revision_info; objects of another role fail the service''s publications and its next start. Run the script in a session of the owner, or after SET ROLE to it (the line BUILD036.as_owner)'; END $$;
\endif
\echo BUILD036.server_version|:b_version
\echo BUILD036.unicode_version|:b_unicode
\if :b_server
\else
\echo BUILD036.result|refused-another-server
DO $$ BEGIN RAISE EXCEPTION 'build-036 refused before any object: the word lists are tested on PostgreSQL 18 with the Unicode 16.0 tables'; END $$;
\endif
SELECT EXISTS(SELECT 1 FROM pg_class c WHERE c.relname = 'ch_search_words' AND c.relnamespace = current_schema()::regnamespace) AS b_lists_table \gset
SELECT (SELECT count(*) FROM ch_search_chunks) AS b_search_rows, (SELECT count(*) FROM ch_sources) AS b_sources \gset
\if :b_lists_table
SELECT count(*) AS b_lists FROM ch_search_words \gset
\else
\set b_lists 0
\endif
\echo BUILD036.search_rows|:b_search_rows
\echo BUILD036.lists|:b_lists
\echo BUILD036.sources|:b_sources
SELECT md5(string_agg(ts_delete(to_tsvector('english'::regconfig, regexp_replace(lower((chr(cp)) COLLATE "pg_unicode_fast"), '[^[:alnum:]]+', ' ', 'g')) || '''-'':1024'::tsvector || to_tsvector('english'::regconfig, regexp_replace(lower((regexp_replace(regexp_replace((chr(cp)) COLLATE "pg_unicode_fast", '([[:lower:][:digit:]])([[:upper:]])', '\1 \2', 'g'), '([[:upper:]])([[:upper:]][[:lower:]])', '\1 \2', 'g')) COLLATE "pg_unicode_fast"), '[^[:alnum:]]+', ' ', 'g')), '-')::text || '|' || ts_delete(to_tsvector('english'::regconfig, regexp_replace(lower(('a'||chr(cp)||'B') COLLATE "pg_unicode_fast"), '[^[:alnum:]]+', ' ', 'g')) || '''-'':1024'::tsvector || to_tsvector('english'::regconfig, regexp_replace(lower((regexp_replace(regexp_replace(('a'||chr(cp)||'B') COLLATE "pg_unicode_fast", '([[:lower:][:digit:]])([[:upper:]])', '\1 \2', 'g'), '([[:upper:]])([[:upper:]][[:lower:]])', '\1 \2', 'g')) COLLATE "pg_unicode_fast"), '[^[:alnum:]]+', ' ', 'g')), '-')::text, ',' ORDER BY cp)) AS b_probe
FROM generate_series(1,1114111) cp WHERE cp NOT BETWEEN 55296 AND 57343 \gset
SELECT :'b_probe' = :'probe_expected' AS b_probed \gset
\echo BUILD036.probe|:b_probe
\if :b_probed
\else
\echo BUILD036.probe.expected|:probe_expected
\echo BUILD036.result|refused-another-probe
DO $$ BEGIN RAISE EXCEPTION 'build-036 refused before any object: the probe of this database is not the tested one (its text search parser or its Unicode tables differ), so its word lists would not be the ones the tests hold'; END $$;
\endif

-- (2) The objects, by the file a start runs.
SET lock_timeout = :'lock_timeout';
SELECT current_setting('lock_timeout') AS b_lock_timeout \gset
\echo BUILD036.lock_timeout|:b_lock_timeout
\ir ../migrations/036_search_words.sql
SET lock_timeout = 0;
\echo BUILD036.objects|present

-- (3) The lists of the search rows that have none. The foreign key's check locks each search row it found until the
-- batch commits; the batch takes no row lock of its own (a lock in its select would make a retirement wait for the
-- whole batch and could deadlock with one).
SELECT set_config('build036.from', :'from', false) IS NOT NULL AND set_config('build036.until', :'until', false) IS NOT NULL
  AND set_config('build036.batch_rows', :'batch_rows', false) IS NOT NULL
  AND set_config('build036.batch_repetitions', :'batch_repetitions', false) IS NOT NULL AS b_configured \gset
DO $$
DECLARE
  batch_rows constant integer := current_setting('build036.batch_rows')::integer;
  batch_repetitions constant integer := current_setting('build036.batch_repetitions')::integer;
  until_id constant uuid := current_setting('build036.until')::uuid;
  last_id uuid := current_setting('build036.from')::uuid;
  next_id uuid;
  failures integer;
  batches bigint := 0;
  repeated bigint := 0;
  outside text;
BEGIN
  LOOP
    failures := 0;
    LOOP
      BEGIN
        WITH batch AS (SELECT s.id FROM ch_search_chunks s WHERE s.id > last_id AND s.id < until_id
            AND NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id = s.id) ORDER BY s.id LIMIT batch_rows),
        written AS (INSERT INTO ch_search_words(id,generation,session_id,revision,profile,ordinal,words)
          SELECT s.id,s.generation,s.session_id,s.revision,s.profile,ch.ordinal,ch_passage_words(ch.value)
          FROM batch b JOIN ch_search_chunks s ON s.id = b.id JOIN ch_chunks ch ON ch.id = s.id ON CONFLICT DO NOTHING)
        SELECT id INTO next_id FROM batch ORDER BY id DESC LIMIT 1;
        EXIT;
      EXCEPTION
        WHEN foreign_key_violation THEN
          failures := failures + 1;
          IF failures >= batch_repetitions THEN RAISE; END IF;
          repeated := repeated + 1;
          RAISE NOTICE 'build-036: a batch failed foreign_key_violation (a search row it had selected was retired meanwhile); it is run again (failure % of at most %)', failures, batch_repetitions;
        WHEN OTHERS THEN
          SELECT string_agg(b.id::text, ' ' ORDER BY b.id) INTO outside
          FROM (SELECT s.id FROM ch_search_chunks s WHERE s.id > last_id AND s.id < until_id
              AND NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id = s.id) ORDER BY s.id LIMIT batch_rows) b
            JOIN ch_chunks ch ON ch.id = b.id
          WHERE (jsonb_typeof(ch.value->'text') = 'string' AND jsonb_typeof(ch.value->'summary') = 'string'
            AND (ch.value->'tags' IS NULL OR jsonb_typeof(ch.value->'tags') = 'array')) IS NOT TRUE;
          RAISE EXCEPTION 'build-036: a batch of word lists failed (%: %); search rows of this batch whose chunk is outside the domain: %',
            SQLSTATE, SQLERRM, coalesce(outside, 'none') USING ERRCODE = SQLSTATE;
      END;
    END LOOP;
    EXIT WHEN next_id IS NULL;
    last_id := next_id;
    batches := batches + 1;
    COMMIT;
  END LOOP;
  PERFORM set_config('build036.batches', batches::text, false), set_config('build036.repeated', repeated::text, false);
END;
$$;
SELECT current_setting('build036.batches') AS b_batches, current_setting('build036.repeated') AS b_repeated \gset
\echo BUILD036.batches|:b_batches
\echo BUILD036.batches.repeated|:b_repeated
\if :b_confined
\echo BUILD036.result|range-complete
\quit
\endif

-- (4) The metadata lists of the heads that have none. A head only ever moves to a newer row, which the trigger filled.
WITH filled AS (UPDATE ch_revision_info i SET words = ch_metadata_words(i.metadata, i.source)
  FROM ch_sources s WHERE i.session_id = s.id AND i.revision = s.revision AND i.words IS NULL RETURNING 1)
SELECT count(*) AS b_heads FROM filled \gset
\echo BUILD036.heads.filled|:b_heads

-- (5) The index.
CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_words_fts ON ch_search_words USING gin(words);

-- (6) The final check, and only then the ledger row.
SELECT (SELECT count(*) FROM ch_search_chunks s WHERE NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id = s.id)) AS b_rows_without,
  (SELECT count(*) FROM ch_sources s JOIN ch_revision_info i ON i.session_id = s.id AND i.revision = s.revision WHERE i.words IS NULL) AS b_heads_without,
  (SELECT count(*) FROM pg_index x JOIN pg_class c ON c.oid = x.indexrelid
    WHERE c.relname = 'ch_search_words_fts' AND c.relnamespace = current_schema()::regnamespace AND x.indisvalid) AS b_valid_indexes \gset
\echo BUILD036.check.search_rows_without_list|:b_rows_without
\echo BUILD036.check.heads_without_metadata_lists|:b_heads_without
\echo BUILD036.check.valid_index|:b_valid_indexes
SELECT :b_rows_without = 0 AND :b_heads_without = 0 AND :b_valid_indexes = 1 AS b_checked \gset
\if :b_checked
\else
\echo BUILD036.result|check-failed
DO $$ BEGIN RAISE EXCEPTION 'build-036: the final check failed and ledger row 36 is not written. An index ch_search_words_fts that is not valid is left by an interrupted build: DROP INDEX CONCURRENTLY ch_search_words_fts; then run the script again'; END $$;
\endif
INSERT INTO ch_schema_migrations VALUES(36) ON CONFLICT DO NOTHING;
\echo BUILD036.result|built
