-- Rollback of the tokens' move, migration 035 (docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.4).
-- Run by an operator with the server stopped, before the release before 035 is started: that release cannot start on a
-- moved database (its start fails at the view which migration 035 leaves under the name ch_tokens). To go back past the
-- browser sessions' move as well, run this script first and chronicle/scripts/down-034-shared-sessions.sql after it.
-- This script drops the view and makes ch_tokens again as that release has it; copies back every token of the shared
-- account table, issued and configured, active and revoked, whatever its owner's state: its id as a uuid, its digest as
-- the hash, `revoked` as it is, `managed` as static_config, the scope `OperateJobs` as operate_jobs, and `info` built
-- from the columns (the id, the name, the scopes in their order without `OperateJobs`, and the time of creation in the
-- text the server prints for it: no decimals of a second, three or six, as its microseconds need, so that a token is
-- listed with the same time before and after); then deletes every token from ponygirls_account_tokens and the ledger
-- row 35. The shared account tables and their columns stay: the earlier release does not read them. Because
-- ponygirls_account_tokens is left empty and the ledger row is gone, nothing waits there to come back: a later start of
-- this release moves the tokens that the earlier release holds then, those copied back among them.
-- Refused before any change, since the earlier release's table cannot hold such a row (none exists by this release's
-- own writes): a token whose id is not a UUID in its canonical text, and a token whose owner has no row in ch_users.
-- Which they are: SELECT id FROM public.ponygirls_account_tokens t WHERE t.id !~
-- '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' OR NOT EXISTS (SELECT 1 FROM public.ch_users u WHERE u.id = t.owner).
-- It addresses every object in the schema public, as the other down scripts do.
--   psql -X -q -v ON_ERROR_STOP=1 [-v mode=preflight] -f chronicle/scripts/down-035-shared-tokens.sql    (changes nothing; prints the plan)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=dry-run -f …    (every change, then ROLLBACK)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=apply -v apply_irreversible=yes -v confirm_database=<name> -v expect_plan=<token> -f …
-- Prints `DOWN035.<key>|<value>` lines, which carry counts and never a row, an id, an owner, a name or a digest; the last
-- line is `DOWN035.result|<outcome>`. `absent`: under the name ch_tokens is nothing or an ordinary table (the move has
-- not run here, or the earlier release's table is there), nothing to do. `refused-another-relation`: under the name
-- is a relation that is neither a table nor a view (a materialized view, a foreign or partitioned table, a sequence, a
-- composite type, an index); the line `DOWN035.relation|<kind>` before it carries its kind as the catalog names it
-- (pg_class.relkind), and nothing is read from it. `refused-another-view`: a view is there that migration 035 did
-- not leave. The script takes back the view of 035 alone and knows it from the catalog: its one text column `moved`, and
-- its definition, which must be the constant that 035 writes. It runs the query of no view under the name, known or
-- not: a view that is not 035's may do anything when it is selected from, and a refusal must have changed nothing. The
-- check is made before a plan is offered and again inside the transaction, once that holds the view. To compare
-- definitions as PostgreSQL prints them, whatever its way of printing, the script makes one temporary view of its own
-- session with the definition of 035 (also in a preflight; it is gone with the session). `refused-tokens`: a token of
-- the two kinds above is held; the two counts say how many of each.
-- Any refusal happens before the first change and exits 3. One transaction: a cut run changed nothing; run the preflight
-- again.
-- Tested by chronicle/server/src/test/scala/chronicle/SharedTokensMigrationTest.scala.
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
-- What is under the name, by its kind in the catalog: nothing ('') or an ordinary table (r), a view (v), or another
-- relation (a materialized view m, a foreign table f, a partitioned table p, a sequence S, a composite type c, an
-- index).
SELECT :'mode' IN ('preflight', 'dry-run', 'apply') AS d_known, :'mode' = 'preflight' AS d_preflight, :'mode' = 'apply' AS d_apply,
  coalesce((SELECT c.relkind::text FROM pg_class c WHERE c.oid = to_regclass('public.ch_tokens')), '') AS d_kind,
  current_database() AS d_database \gset
SELECT :'d_kind' = 'v' AS d_present, :'d_kind' NOT IN ('', 'r', 'v') AS d_other \gset
\if :d_known
\else
\echo DOWN035.result|refused-unknown-mode
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused: mode is preflight, dry-run or apply'; END $$;
\endif
\echo DOWN035.database|:d_database
\if :d_other
\echo DOWN035.relation|:d_kind
\echo DOWN035.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: what is under the name ch_tokens is neither the view that migration 035 leaves nor a table'; END $$;
\endif
\if :d_present
\else
\echo DOWN035.result|absent
\quit
\endif
-- What the move's view stands on: without one of them this is not a database that migration 035 left.
SELECT coalesce(string_agg(name, ',' ORDER BY name), '') AS d_missing FROM (VALUES ('public.ponygirls_account_tokens'), ('public.ch_users'), ('public.ch_schema_migrations'))
  required(name) WHERE to_regclass(name) IS NULL \gset
SELECT :'d_missing' <> '' AS d_incomplete \gset
\if :d_incomplete
\echo DOWN035.missing|:d_missing
\echo DOWN035.result|refused-missing-objects
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: a table that the move of migration 035 stands on is missing'; END $$;
\endif
-- The view of migration 035 and no other, known from the catalog alone and before a plan is offered: its one column,
-- and its definition as PostgreSQL prints it, equal to what PostgreSQL prints for the definition that 035 writes (the
-- temporary view below holds that definition; nothing selects from it or from the view under the name).
CREATE OR REPLACE TEMPORARY VIEW down035_the_view_of_035 AS SELECT 'moved to ponygirls_account_tokens by migration 035; before an older '
  || 'release starts, run chronicle/scripts/down-035-shared-tokens.sql'::text AS moved;
SELECT coalesce((SELECT c.relkind = 'v' FROM pg_class c WHERE c.oid = to_regclass('public.ch_tokens')), false)
  AND coalesce((SELECT array_agg(a.attname::text || ' ' || format_type(a.atttypid, a.atttypmod) ORDER BY a.attnum) FROM pg_attribute a
    WHERE a.attrelid = to_regclass('public.ch_tokens') AND a.attnum > 0 AND NOT a.attisdropped) = ARRAY['moved text'], false)
  AND coalesce(pg_get_viewdef(to_regclass('public.ch_tokens')) = pg_get_viewdef('pg_temp.down035_the_view_of_035'::regclass), false) AS d_view \gset
\if :d_view
\else
\echo DOWN035.result|refused-another-view
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: the view under the name ch_tokens is not the one that migration 035 leaves'; END $$;
\endif
\if :d_preflight
BEGIN TRANSACTION READ ONLY ISOLATION LEVEL REPEATABLE READ;
\else
BEGIN;
LOCK TABLE public.ch_tokens IN ACCESS EXCLUSIVE MODE;
LOCK TABLE public.ch_users IN SHARE MODE;
LOCK TABLE public.ponygirls_account_tokens IN ACCESS EXCLUSIVE MODE;
\endif
-- The same checks again, in the transaction that changes: what is under the name now, which nothing replaces while this
-- transaction holds it. (In the preflight: at its snapshot.)
SELECT coalesce((SELECT c.relkind::text FROM pg_class c WHERE c.oid = to_regclass('public.ch_tokens')), '') AS d_kind \gset
SELECT :'d_kind' NOT IN ('', 'r', 'v') AS d_other \gset
\if :d_other
ROLLBACK;
\echo DOWN035.relation|:d_kind
\echo DOWN035.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: what is under the name ch_tokens is neither the view that migration 035 leaves nor a table'; END $$;
\endif
SELECT coalesce((SELECT c.relkind = 'v' FROM pg_class c WHERE c.oid = to_regclass('public.ch_tokens')), false)
  AND coalesce((SELECT array_agg(a.attname::text || ' ' || format_type(a.atttypid, a.atttypmod) ORDER BY a.attnum) FROM pg_attribute a
    WHERE a.attrelid = to_regclass('public.ch_tokens') AND a.attnum > 0 AND NOT a.attisdropped) = ARRAY['moved text'], false)
  AND coalesce(pg_get_viewdef(to_regclass('public.ch_tokens')) = pg_get_viewdef('pg_temp.down035_the_view_of_035'::regclass), false) AS d_view \gset
\if :d_view
\else
ROLLBACK;
\echo DOWN035.result|refused-another-view
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: the view under the name ch_tokens is not the one that migration 035 leaves'; END $$;
\endif
-- Every held token, judged once: whether its id is a UUID in the canonical text (the text that the earlier release's
-- uuid column prints, so that no two ids become one and a token keeps its id) and whether its owner has a row.
WITH judged AS (
  SELECT t.id, t.revoked, t.managed,
    t.id ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' AS id_uuid,
    EXISTS (SELECT 1 FROM public.ch_users u WHERE u.id = t.owner) AS owner_known
  FROM public.ponygirls_account_tokens t)
SELECT count(*) AS d_held,
  count(*) FILTER (WHERE id_uuid AND owner_known) AS d_copied,
  count(*) FILTER (WHERE NOT id_uuid) AS d_no_uuid,
  count(*) FILTER (WHERE NOT owner_known) AS d_no_owner,
  count(*) FILTER (WHERE NOT (id_uuid AND owner_known)) > 0 AS d_refused,
  -- The plan token binds every held token, by its id and how it is judged and kept, and the counts.
  md5(concat_ws('|', coalesce(string_agg(concat_ws(':', id, id_uuid, owner_known, revoked, managed), ',' ORDER BY id), ''), count(*))) AS d_rows
FROM judged \gset
SELECT (SELECT count(*) FROM public.ch_schema_migrations WHERE version = 35) AS d_ledger \gset
SELECT md5(concat_ws('|', :'d_rows', :d_held, :d_copied, :d_no_uuid, :d_no_owner, :d_ledger)) AS d_plan \gset
\echo DOWN035.tokens.held|:d_held
\echo DOWN035.tokens.refused.id_no_uuid|:d_no_uuid
\echo DOWN035.tokens.refused.owner_without_user|:d_no_owner
\if :d_refused
ROLLBACK;
\echo DOWN035.result|refused-tokens
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: the shared account table holds a token whose id is no UUID in its canonical text or whose owner has no row in ch_users; the script''s header says how to find them'; END $$;
\endif
\echo DOWN035.tokens.copied_back|:d_copied
\echo DOWN035.ledger|:d_ledger
\echo DOWN035.plan|:d_plan
\if :d_preflight
ROLLBACK;
\echo DOWN035.result|preflight-complete
\quit
\endif
\if :d_apply
SELECT :'apply_irreversible' = 'yes' AND :'confirm_database' = current_database() AND :'expect_plan' = :'d_plan' AS d_confirmed \gset
\if :d_confirmed
\else
ROLLBACK;
\echo DOWN035.result|refused-unconfirmed
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: apply needs apply_irreversible=yes, confirm_database=<this database> and expect_plan=<the preflight plan>'; END $$;
\endif
\endif
DROP VIEW public.ch_tokens;
-- As the release before 035 has it: 001.sql, with the columns of 005 and 030.
CREATE TABLE public.ch_tokens(id uuid PRIMARY KEY, owner text NOT NULL REFERENCES public.ch_users(id), hash text UNIQUE NOT NULL, info jsonb NOT NULL,
  revoked boolean NOT NULL DEFAULT false, static_config boolean NOT NULL DEFAULT false, operate_jobs boolean NOT NULL DEFAULT false);
-- `info` as the server writes it (TokenInfo: id, name, scopes, createdAt, revoked; its `revoked` is false in every row,
-- the column holds the fact). The time of creation is printed as the server prints an instant: in UTC, the seconds
-- always, and of the fraction no digit, three or six, as the stored microseconds need.
INSERT INTO public.ch_tokens(id, owner, hash, info, revoked, static_config, operate_jobs)
SELECT t.id::uuid, t.owner, t.digest,
  jsonb_build_object('id', t.id, 'name', t.name, 'scopes', to_jsonb(array_remove(t.scopes, 'OperateJobs')),
    'createdAt', to_char(t.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS')
      || CASE WHEN extract(microseconds FROM t.created_at)::bigint % 1000000 = 0 THEN ''
              WHEN extract(microseconds FROM t.created_at)::bigint % 1000 = 0 THEN to_char(t.created_at AT TIME ZONE 'UTC', '.MS')
              ELSE to_char(t.created_at AT TIME ZONE 'UTC', '.US') END
      || 'Z',
    'revoked', false),
  t.revoked, t.managed, 'OperateJobs' = ANY (t.scopes)
FROM public.ponygirls_account_tokens t;
DELETE FROM public.ponygirls_account_tokens;
DELETE FROM public.ch_schema_migrations WHERE version = 35;
\if :d_apply
COMMIT;
\echo DOWN035.result|applied
\else
ROLLBACK;
\echo DOWN035.result|dry-run-complete
\endif
