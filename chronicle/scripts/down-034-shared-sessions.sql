-- Rollback of the browser sessions' move, migration 034 (docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.4).
-- Run by an operator with the server stopped, before the release before 034 is started: that release cannot start on a
-- moved database (its start fails at the view which migration 034 leaves under the name ch_sessions). This script drops the
-- view and makes ch_sessions again as that release has it, with its three triggers; copies back every session of the
-- shared account table whose owner is enabled in ch_users and whose password identity is the SHA-256 of that owner's
-- ch_users.credential, each with its end as it is, one past its end included (the earlier release has the row and refuses
-- it by that end, and its next start deletes it); then deletes every session from ponygirls_account_sessions and drops
-- Chronicle's three triggers on that table and the ledger row 34.
-- Not copied back, and so ended: a session of a disabled owner and a session whose password identity is not its owner's
-- credential's (the shared account library holds both dead; the earlier release judges a session by its row alone and would
-- take it for valid). The shared account tables, their fingerprints and their columns stay: the earlier release does not
-- read them. Because ponygirls_account_sessions is left empty and the ledger row is gone, nothing waits there to come
-- back: a later start of this release moves the sessions that the earlier release holds then, those copied back among them.
-- It addresses every object in the schema public, as the other down scripts do.
--   psql -X -q -v ON_ERROR_STOP=1 [-v mode=preflight] -f chronicle/scripts/down-034-shared-sessions.sql    (changes nothing; prints the plan)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=dry-run -f …    (every change, then ROLLBACK)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=apply -v apply_irreversible=yes -v confirm_database=<name> -v expect_plan=<token> -f …
-- Prints `DOWN034.<key>|<value>` lines, which carry counts and never a row, an owner or a digest; the last line is
-- `DOWN034.result|<outcome>`. `absent`: under the name ch_sessions is nothing or an ordinary table (the move has not run
-- here, or the earlier release's table is there), nothing to do. `refused-another-relation`: under the name is a
-- relation that is neither a table nor a view (a materialized view, a foreign or partitioned table, a sequence, a
-- composite type, an index); the line `DOWN034.relation|<kind>` before it carries its kind as the catalog names it
-- (pg_class.relkind), and nothing is read from it. `refused-another-view`: a view is there that migration 034 did not
-- leave. The script takes back the view of 034 alone and knows it from the catalog: its one text column `moved`, and
-- its definition, which must be the constant that 034 writes. It runs the query of no view under the name, known or
-- not: a view that is not 034's may do anything when it is selected from, and a refusal must have changed nothing. The
-- check is made before a plan is offered and again inside the transaction, once that holds the view. To compare
-- definitions as PostgreSQL prints them, whatever its way of printing, the script makes one temporary view of its own
-- session with the definition of 034 (also in a preflight; it is gone with the session).
-- Any refusal happens before the first change and exits 3. One transaction: a cut run changed nothing; run the preflight
-- again.
-- Tested by chronicle/server/src/test/scala/chronicle/SharedSessionsMigrationTest.scala.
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
  coalesce((SELECT c.relkind::text FROM pg_class c WHERE c.oid = to_regclass('public.ch_sessions')), '') AS d_kind,
  current_database() AS d_database \gset
SELECT :'d_kind' = 'v' AS d_present, :'d_kind' NOT IN ('', 'r', 'v') AS d_other \gset
\if :d_known
\else
\echo DOWN034.result|refused-unknown-mode
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused: mode is preflight, dry-run or apply'; END $$;
\endif
\echo DOWN034.database|:d_database
\if :d_other
\echo DOWN034.relation|:d_kind
\echo DOWN034.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused before any change: what is under the name ch_sessions is neither the view that migration 034 leaves nor a table'; END $$;
\endif
\if :d_present
\else
\echo DOWN034.result|absent
\quit
\endif
-- What the move's view stands on: without one of them this is not a database that migration 034 left.
SELECT coalesce(string_agg(name, ',' ORDER BY name), '') AS d_missing FROM (VALUES ('public.ponygirls_account_sessions'), ('public.ch_users'), ('public.ch_schema_migrations'),
  ('public.ch_security_epoch')) required(name) WHERE to_regclass(name) IS NULL \gset
SELECT :'d_missing' <> '' AS d_incomplete \gset
\if :d_incomplete
\echo DOWN034.missing|:d_missing
\echo DOWN034.result|refused-missing-objects
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused before any change: a table that the move of migration 034 stands on is missing'; END $$;
\endif
-- The view of migration 034 and no other, known from the catalog alone and before a plan is offered: its one column,
-- and its definition as PostgreSQL prints it, equal to what PostgreSQL prints for the definition that 034 writes (the
-- temporary view below holds that definition; nothing selects from it or from the view under the name).
CREATE OR REPLACE TEMPORARY VIEW down034_the_view_of_034 AS SELECT 'moved to ponygirls_account_sessions by migration 034; before an older '
  || 'release starts, run chronicle/scripts/down-034-shared-sessions.sql'::text AS moved;
SELECT coalesce((SELECT c.relkind = 'v' FROM pg_class c WHERE c.oid = to_regclass('public.ch_sessions')), false)
  AND coalesce((SELECT array_agg(a.attname::text || ' ' || format_type(a.atttypid, a.atttypmod) ORDER BY a.attnum) FROM pg_attribute a
    WHERE a.attrelid = to_regclass('public.ch_sessions') AND a.attnum > 0 AND NOT a.attisdropped) = ARRAY['moved text'], false)
  AND coalesce(pg_get_viewdef(to_regclass('public.ch_sessions')) = pg_get_viewdef('pg_temp.down034_the_view_of_034'::regclass), false) AS d_view \gset
\if :d_view
\else
\echo DOWN034.result|refused-another-view
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused before any change: the view under the name ch_sessions is not the one that migration 034 leaves'; END $$;
\endif
\if :d_preflight
BEGIN TRANSACTION READ ONLY ISOLATION LEVEL REPEATABLE READ;
\else
BEGIN;
LOCK TABLE public.ch_sessions IN ACCESS EXCLUSIVE MODE;
LOCK TABLE public.ch_users IN SHARE MODE;
LOCK TABLE public.ponygirls_account_sessions IN ACCESS EXCLUSIVE MODE;
\endif
-- The same checks again, in the transaction that changes: what is under the name now, which nothing replaces while this
-- transaction holds it. (In the preflight: at its snapshot.)
SELECT coalesce((SELECT c.relkind::text FROM pg_class c WHERE c.oid = to_regclass('public.ch_sessions')), '') AS d_kind \gset
SELECT :'d_kind' NOT IN ('', 'r', 'v') AS d_other \gset
\if :d_other
ROLLBACK;
\echo DOWN034.relation|:d_kind
\echo DOWN034.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused before any change: what is under the name ch_sessions is neither the view that migration 034 leaves nor a table'; END $$;
\endif
SELECT coalesce((SELECT c.relkind = 'v' FROM pg_class c WHERE c.oid = to_regclass('public.ch_sessions')), false)
  AND coalesce((SELECT array_agg(a.attname::text || ' ' || format_type(a.atttypid, a.atttypmod) ORDER BY a.attnum) FROM pg_attribute a
    WHERE a.attrelid = to_regclass('public.ch_sessions') AND a.attnum > 0 AND NOT a.attisdropped) = ARRAY['moved text'], false)
  AND coalesce(pg_get_viewdef(to_regclass('public.ch_sessions')) = pg_get_viewdef('pg_temp.down034_the_view_of_034'::regclass), false) AS d_view \gset
\if :d_view
\else
ROLLBACK;
\echo DOWN034.result|refused-another-view
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused before any change: the view under the name ch_sessions is not the one that migration 034 leaves'; END $$;
\endif
WITH judged AS (
  SELECT s.id, coalesce(u.enabled, false) AS enabled,
    u.id IS NOT NULL AND s.password_identity = encode(sha256(convert_to(u.credential, 'UTF8')), 'hex') AS own_identity
  FROM public.ponygirls_account_sessions s LEFT JOIN public.ch_users u ON u.id = s.owner)
SELECT count(*) AS d_held,
  count(*) FILTER (WHERE enabled AND own_identity) AS d_copied,
  count(*) FILTER (WHERE NOT enabled) AS d_disabled,
  count(*) FILTER (WHERE enabled AND NOT own_identity) AS d_identity,
  -- The plan token binds every held session, by its id and how it is judged, and the counts.
  md5(concat_ws('|', coalesce(string_agg(concat_ws(':', id, enabled, own_identity), ',' ORDER BY id), ''), count(*))) AS d_rows
FROM judged \gset
SELECT (SELECT count(*) FROM pg_trigger WHERE tgrelid = 'public.ponygirls_account_sessions'::regclass AND NOT tgisinternal
    AND tgname IN ('ch_security_sessions', 'ch_security_session_update', 'ch_security_truncate')) AS d_triggers,
  (SELECT count(*) FROM public.ch_schema_migrations WHERE version = 34) AS d_ledger \gset
SELECT md5(concat_ws('|', :'d_rows', :d_held, :d_copied, :d_disabled, :d_identity, :d_triggers, :d_ledger)) AS d_plan \gset
\echo DOWN034.sessions.held|:d_held
\echo DOWN034.sessions.copied_back|:d_copied
\echo DOWN034.sessions.not_copied.disabled_owner|:d_disabled
\echo DOWN034.sessions.not_copied.identity_not_the_owners|:d_identity
\echo DOWN034.triggers|:d_triggers
\echo DOWN034.ledger|:d_ledger
\echo DOWN034.plan|:d_plan
\if :d_preflight
ROLLBACK;
\echo DOWN034.result|preflight-complete
\quit
\endif
\if :d_apply
SELECT :'apply_irreversible' = 'yes' AND :'confirm_database' = current_database() AND :'expect_plan' = :'d_plan' AS d_confirmed \gset
\if :d_confirmed
\else
ROLLBACK;
\echo DOWN034.result|refused-unconfirmed
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused before any change: apply needs apply_irreversible=yes, confirm_database=<this database> and expect_plan=<the preflight plan>'; END $$;
\endif
\endif
DROP VIEW public.ch_sessions;
-- As the release before 034 has it: 001.sql, with the end nullable (020), and the triggers of 009 and 020.
CREATE TABLE public.ch_sessions(hash text PRIMARY KEY, owner text NOT NULL REFERENCES public.ch_users(id), expires timestamptz);
INSERT INTO public.ch_sessions(hash, owner, expires)
SELECT s.digest, s.owner, s.expires_at
FROM public.ponygirls_account_sessions s JOIN public.ch_users u ON u.id = s.owner
WHERE u.enabled AND s.password_identity = encode(sha256(convert_to(u.credential, 'UTF8')), 'hex');
CREATE TRIGGER ch_security_sessions AFTER DELETE ON public.ch_sessions
FOR EACH ROW EXECUTE FUNCTION public.ch_advance_security_epoch();
CREATE TRIGGER ch_security_session_update AFTER UPDATE ON public.ch_sessions
FOR EACH ROW WHEN (
  OLD IS DISTINCT FROM NEW AND (
    OLD.hash IS DISTINCT FROM NEW.hash OR
    OLD.owner IS DISTINCT FROM NEW.owner OR
    (OLD.expires IS NULL AND NEW.expires IS NOT NULL) OR
    (OLD.expires IS NOT NULL AND (
      OLD.expires<=clock_timestamp() OR
      (NEW.expires IS NOT NULL AND NEW.expires<OLD.expires)
    ))
  )
) EXECUTE FUNCTION public.ch_advance_security_epoch();
CREATE TRIGGER ch_security_truncate AFTER TRUNCATE ON public.ch_sessions
FOR EACH STATEMENT EXECUTE FUNCTION public.ch_advance_security_epoch();
-- Every session leaves the shared table, each through its trigger: the security epoch advances for each.
DELETE FROM public.ponygirls_account_sessions;
DROP TRIGGER IF EXISTS ch_security_sessions ON public.ponygirls_account_sessions;
DROP TRIGGER IF EXISTS ch_security_session_update ON public.ponygirls_account_sessions;
DROP TRIGGER IF EXISTS ch_security_truncate ON public.ponygirls_account_sessions;
DELETE FROM public.ch_schema_migrations WHERE version = 34;
\if :d_apply
COMMIT;
\echo DOWN034.result|applied
\else
ROLLBACK;
\echo DOWN034.result|dry-run-complete
\endif
