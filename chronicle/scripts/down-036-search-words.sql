-- Removal of the word lists, migration 036 (docs/drafts/20261204-2000-chronicle-word-search-spec.md, R38). Starting the
-- release before migration 036 needs no script: its statements run unchanged beside these objects, and the triggers
-- keep the lists complete while it serves. This script removes the objects when they are no longer wanted, and before
-- chronicle/scripts/down-028-generation-lineage.sql, which refuses while ch_search_words exists (it relabels search
-- rows, whose generation and revision the lists repeat). Run by an operator with the server stopped, as the role that
-- owns the service's tables. It drops the triggers ch_search_words_written and ch_revision_words_written, the table
-- ch_search_words with its index, the column ch_revision_info.words, the seven functions and the ledger row 36, in
-- one transaction: a cut run changed nothing. A release that has migration 036 builds everything again at its next
-- start on a small archive, and refuses a larger one until chronicle/scripts/build-036-search-words.sql has run.
-- It addresses every object in the schema public, as the other down scripts do.
--   psql -X -q -v ON_ERROR_STOP=1 [-v mode=preflight] -f chronicle/scripts/down-036-search-words.sql    (read-only; prints the plan)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=dry-run -f …    (every change, then ROLLBACK)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=apply -v apply_irreversible=yes -v confirm_database=<name> -v expect_plan=<token> -f …
-- Prints `DOWN036.<key>|<value>` lines, which carry names and counts and never stored text; the last line is
-- `DOWN036.result|<outcome>`. `absent`: none of the objects and no ledger row is there. Any refusal happens before the
-- first change and exits 3.
-- Tested by chronicle/server/src/test/scala/chronicle/SearchWordsMigrationTest.scala.
\set ON_ERROR_STOP on
\pset pager off
\pset format unaligned
\pset tuples_only on
\pset fieldsep '|'
\if :{?mode}
\else
\set mode preflight
\endif
\if :{?apply_irreversible}
\else
\set apply_irreversible no
\endif
\if :{?confirm_database}
\else
\set confirm_database ''
\endif
\if :{?expect_plan}
\else
\set expect_plan ''
\endif
SET search_path = pg_catalog, public;
SET statement_timeout = 0;
SET lock_timeout = '5s';
SELECT :'mode' IN ('preflight', 'dry-run', 'apply') AS d_known, :'mode' = 'preflight' AS d_preflight, :'mode' = 'apply' AS d_apply,
  current_database() AS d_database, current_user AS d_user \gset
\if :d_known
\else
\echo DOWN036.result|refused-unknown-mode
DO $$ BEGIN RAISE EXCEPTION 'down-036 refused: mode is preflight, dry-run or apply'; END $$;
\endif
\echo DOWN036.database|:d_database
-- The tables that migration 036 stands on: without one of them this is not a database of the service.
SELECT coalesce(string_agg(name, ',' ORDER BY name), '') AS d_missing FROM (VALUES ('public.ch_search_chunks'), ('public.ch_revision_info'),
  ('public.ch_schema_migrations')) required(name) WHERE to_regclass(name) IS NULL \gset
SELECT :'d_missing' <> '' AS d_incomplete \gset
\if :d_incomplete
\echo DOWN036.missing|:d_missing
\echo DOWN036.result|refused-missing-objects
DO $$ BEGIN RAISE EXCEPTION 'down-036 refused before any change: a table that migration 036 stands on is missing'; END $$;
\endif
\if :d_preflight
BEGIN TRANSACTION READ ONLY ISOLATION LEVEL REPEATABLE READ;
\else
BEGIN;
\endif
SELECT (SELECT pg_get_userbyid(relowner)::text FROM pg_class WHERE oid = 'public.ch_search_chunks'::regclass) AS d_search_owner,
  (SELECT pg_get_userbyid(relowner)::text FROM pg_class WHERE oid = 'public.ch_revision_info'::regclass) AS d_info_owner,
  to_regclass('public.ch_search_words') IS NOT NULL AS d_table,
  EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid = 'public.ch_revision_info'::regclass AND attname = 'words' AND NOT attisdropped) AS d_column,
  (SELECT count(*) FROM pg_index x JOIN pg_class c ON c.oid = x.indexrelid WHERE c.relname = 'ch_search_words_fts' AND c.relnamespace = 'public'::regnamespace) AS d_index,
  (SELECT count(*) FROM pg_trigger WHERE NOT tgisinternal AND ((tgrelid = 'public.ch_search_chunks'::regclass AND tgname = 'ch_search_words_written')
    OR (tgrelid = 'public.ch_revision_info'::regclass AND tgname = 'ch_revision_words_written'))) AS d_triggers,
  (SELECT count(*) FROM (VALUES ('public.ch_words_plain(text)'), ('public.ch_words_cased(text)'), ('public.ch_word_list(text)'), ('public.ch_passage_words(jsonb)'),
    ('public.ch_metadata_words(jsonb,jsonb)'), ('public.ch_write_search_words()'), ('public.ch_write_revision_words()')) f(signature) WHERE to_regprocedure(signature) IS NOT NULL) AS d_functions,
  (SELECT count(*) FROM public.ch_schema_migrations WHERE version = 36) AS d_ledger \gset
SELECT :'d_user' = :'d_search_owner' AND :'d_user' = :'d_info_owner' AS d_owner,
  :'d_table'::boolean OR :'d_column'::boolean OR :d_index > 0 OR :d_triggers > 0 OR :d_functions > 0 OR :d_ledger > 0 AS d_present \gset
\if :d_present
\else
ROLLBACK;
\echo DOWN036.result|absent
\quit
\endif
\echo DOWN036.role|:d_user
\echo DOWN036.owner.ch_search_chunks|:d_search_owner
\echo DOWN036.owner.ch_revision_info|:d_info_owner
\if :d_owner
\else
ROLLBACK;
\echo DOWN036.result|refused-another-role
DO $$ BEGIN RAISE EXCEPTION 'down-036 refused before any change: this session''s role does not own ch_search_chunks and ch_revision_info; run the script in a session of the owner, or after SET ROLE to it'; END $$;
\endif
\if :d_table
SELECT count(*) AS d_lists FROM public.ch_search_words \gset
\else
\set d_lists 0
\endif
\if :d_column
SELECT count(*) AS d_metadata_lists FROM public.ch_revision_info WHERE words IS NOT NULL \gset
\else
\set d_metadata_lists 0
\endif
-- The plan token binds which objects are there and how many lists go with them.
SELECT md5(concat_ws('|', :'d_table', :'d_column', :d_index, :d_triggers, :d_functions, :d_ledger, :d_lists, :d_metadata_lists)) AS d_plan \gset
\echo DOWN036.table|:d_table
\echo DOWN036.column|:d_column
\echo DOWN036.index|:d_index
\echo DOWN036.triggers|:d_triggers
\echo DOWN036.functions|:d_functions
\echo DOWN036.ledger|:d_ledger
\echo DOWN036.lists|:d_lists
\echo DOWN036.metadata_lists|:d_metadata_lists
\echo DOWN036.plan|:d_plan
\if :d_preflight
ROLLBACK;
\echo DOWN036.result|preflight-complete
\quit
\endif
\if :d_apply
SELECT :'apply_irreversible' = 'yes' AND :'confirm_database' = current_database() AND :'expect_plan' = :'d_plan' AS d_confirmed \gset
\if :d_confirmed
\else
ROLLBACK;
\echo DOWN036.result|refused-unconfirmed
DO $$ BEGIN RAISE EXCEPTION 'down-036 refused before any change: apply needs apply_irreversible=yes, confirm_database=<this database> and expect_plan=<the preflight plan>'; END $$;
\endif
\endif
DROP TRIGGER IF EXISTS ch_search_words_written ON public.ch_search_chunks;
DROP TRIGGER IF EXISTS ch_revision_words_written ON public.ch_revision_info;
DROP TABLE IF EXISTS public.ch_search_words;
ALTER TABLE public.ch_revision_info DROP COLUMN IF EXISTS words;
DROP FUNCTION IF EXISTS public.ch_write_search_words(), public.ch_write_revision_words(), public.ch_metadata_words(jsonb,jsonb),
  public.ch_passage_words(jsonb), public.ch_word_list(text), public.ch_words_cased(text), public.ch_words_plain(text);
DELETE FROM public.ch_schema_migrations WHERE version = 36;
\if :d_apply
COMMIT;
\echo DOWN036.result|applied
\else
ROLLBACK;
\echo DOWN036.result|dry-run-complete
\endif
