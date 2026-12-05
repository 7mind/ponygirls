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
-- Only so, with -f in a session of its own: a failure then ends the session and with it the start lock of step 2. Run
-- from an open interactive session (\i), a failure in step 2 returns to the prompt with the lock still held, and a
-- second run in that session takes it a second time and gives it back once: it stays held through the batches and
-- until that session ends, and every start of a release fails at its lock timeout meanwhile.
-- It works in the schema where its session makes relations (current_schema()), as a start does.
--
-- Steps. (1) A preflight that reads only and creates nothing: the range, the role, the server (PostgreSQL 18, Unicode
-- 16.0), the counts of search rows, lists and sources, and the probe: a digest of the word lists of every scalar value,
-- which must be the one the tests hold (WordRulePostgresTest); a database whose parser or Unicode tables give another
-- digest is refused. (2) The objects: migrations/036_search_words.sql, the file a start runs, under lock_timeout 5 s.
-- (3) The lists of the search rows that have none, 200 rows a batch in id order, each batch committed. A batch locks
-- the search rows it lists (FOR KEY SHARE) and passes over a row that another transaction holds locked (SKIP LOCKED: a
-- row the serving release is deleting): it never waits for a row lock while it holds one, so it can form no deadlock
-- with a statement of the serving release, and every row it lists stays until its commit. A delete of the serving
-- release that meets a row of the running batch waits until that batch commits, about a second. (4) The metadata lists
-- of the head revisions that have none. (5) The index ch_search_words_fts, built concurrently; like every concurrent
-- build it waits for the transactions that have written the table. (6) The final check (no search row without a list,
-- no head without metadata lists, the index valid) and only then the ledger row 36.
--
-- The start lock. Step 2 runs under the lock under which a start applies the migration files (PostgresLifecycle.start:
-- pg_advisory_xact_lock(71393721)), taken here as a session-level lock before lock_timeout is set and given back after
-- the file. So sessions of the script that are started together, and a start beside them, run the file one after
-- another, and the wait for the lock is not bounded by the 5 s.
--
-- It only inserts into ch_search_words, sets the `words` of head rows of ch_revision_info that have none, and creates
-- objects. It can be interrupted at any point and run again: what exists is passed over. A run confined by `from` or
-- `until` ends after step 3 with `BUILD036.result|range-complete`, so that several sessions can share the lists; a run
-- without them does the rest.
--
-- Where it stops, and what then. A refusal of the preflight happens before any object, prints
-- `BUILD036.result|refused-…` and exits 3. A statement of step 2 that does not get its lock in time fails and has
-- changed nothing; a batch that fails, as one does whose chunk is outside the functions' domain (no text or summary
-- string, or tags that are no array), ends with an error that carries its SQLSTATE and message and names the ids, and
-- nothing but the ids, of such search rows of that batch, every earlier batch committed: in both cases psql exits 3
-- at the error and no `BUILD036.result` line is printed. A search
-- row that was passed over while its deletion was in flight has no list if that deletion is rolled back: a confined run
-- prints how many search rows of its range have no list (`BUILD036.range.search_rows_without_list`), and the final
-- check of an unconfined run finds them and ends with `BUILD036.result|check-failed` (exit 3) without the ledger row;
-- the next run lists them. An interrupted index build leaves an invalid index, which the final check reports the same
-- way: DROP INDEX CONCURRENTLY ch_search_words_fts; and the script again.
--
-- Prints `BUILD036.<key>|<value>` lines, which carry names, counts and ids and never stored text. A run that reaches
-- its end or a refusal prints `BUILD036.result|<outcome>` as its last line: `built` (ledger row 36 written),
-- `range-complete`, `check-failed` or `refused-…`.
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
\set batch_rows 200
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
SELECT pg_input_is_valid(:'from', 'uuid') AND pg_input_is_valid(:'until', 'uuid') AS b_range \gset
\if :b_range
\else
\echo BUILD036.result|refused-invalid-range
DO $$ BEGIN RAISE EXCEPTION 'build-036 refused before any object: from and until are ids of search rows (uuid)'; END $$;
\endif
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

-- (2) The objects, by the file a start runs, under the start lock (a session-level lock: in autocommit a
-- transaction-level one would not span the file). It is asked for while lock_timeout is 0; a session that ends inside
-- this step gives it back by ending.
SELECT pg_advisory_lock(71393721) AS b_start_lock \gset
\echo BUILD036.start_lock|held
SET lock_timeout = :'lock_timeout';
SELECT current_setting('lock_timeout') AS b_lock_timeout \gset
\echo BUILD036.lock_timeout|:b_lock_timeout
\ir ../migrations/036_search_words.sql
SET lock_timeout = 0;
SELECT pg_advisory_unlock(71393721) AS b_start_lock_released \gset
\echo BUILD036.objects|present

-- (3) The lists of the search rows that have none. A batch locks the search rows it lists before it lists them and
-- never waits for one: a row that another transaction holds locked (the serving release is deleting it) is passed over.
-- So the foreign key's check of every list finds the batch's own lock, and a delete of the serving release that meets
-- a row of the running batch waits until the batch commits. A row that was passed over lies behind the batches: gone
-- if its deletion commits, and without a list if it is rolled back, which the counts below and the final check show.
SELECT set_config('build036.from', :'from', false) IS NOT NULL AND set_config('build036.until', :'until', false) IS NOT NULL
  AND set_config('build036.batch_rows', :'batch_rows', false) IS NOT NULL AS b_configured \gset
DO $$
DECLARE
  batch_rows constant integer := current_setting('build036.batch_rows')::integer;
  until_id constant uuid := current_setting('build036.until')::uuid;
  last_id uuid := current_setting('build036.from')::uuid;
  next_id uuid;
  batches bigint := 0;
  outside text;
BEGIN
  LOOP
    BEGIN
      -- The lists get the batch's bounds too: a merge anti-join otherwise reads every list below the batch, each batch.
      WITH batch AS (SELECT s.id FROM ch_search_chunks s WHERE s.id > last_id AND s.id < until_id
          AND NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id = s.id AND w.id > last_id AND w.id < until_id)
          ORDER BY s.id LIMIT batch_rows FOR KEY SHARE OF s SKIP LOCKED),
      written AS (INSERT INTO ch_search_words(id,generation,session_id,revision,profile,ordinal,words)
        SELECT s.id,s.generation,s.session_id,s.revision,s.profile,ch.ordinal,ch_passage_words(ch.value)
        FROM batch b JOIN ch_search_chunks s ON s.id = b.id JOIN ch_chunks ch ON ch.id = s.id ON CONFLICT DO NOTHING)
      SELECT id INTO next_id FROM batch ORDER BY id DESC LIMIT 1;
    EXCEPTION WHEN OTHERS THEN
      SELECT string_agg(b.id::text, ' ' ORDER BY b.id) INTO outside
      FROM (SELECT s.id FROM ch_search_chunks s WHERE s.id > last_id AND s.id < until_id
          AND NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id = s.id AND w.id > last_id AND w.id < until_id)
          ORDER BY s.id LIMIT batch_rows FOR KEY SHARE OF s SKIP LOCKED) b
        JOIN ch_chunks ch ON ch.id = b.id
      WHERE (jsonb_typeof(ch.value->'text') = 'string' AND jsonb_typeof(ch.value->'summary') = 'string'
        AND (ch.value->'tags' IS NULL OR jsonb_typeof(ch.value->'tags') = 'array')) IS NOT TRUE;
      RAISE EXCEPTION 'build-036: a batch of word lists failed (%: %); search rows of this batch whose chunk is outside the domain: %',
        SQLSTATE, SQLERRM, coalesce(outside, 'none') USING ERRCODE = SQLSTATE;
    END;
    EXIT WHEN next_id IS NULL;
    last_id := next_id;
    batches := batches + 1;
    COMMIT;
  END LOOP;
  PERFORM set_config('build036.batches', batches::text, false);
END;
$$;
SELECT current_setting('build036.batches') AS b_batches \gset
\echo BUILD036.batches|:b_batches
\if :b_confined
SELECT count(*) AS b_range_without FROM ch_search_chunks s WHERE s.id > :'from'::uuid AND s.id < :'until'::uuid
  AND NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id = s.id AND w.id > :'from'::uuid AND w.id < :'until'::uuid) \gset
\echo BUILD036.range.search_rows_without_list|:b_range_without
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
