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
-- here, or the earlier release's table is there), nothing to do, exit 0. The same answer where a dry run or an apply
-- finds an ordinary table there only once it has its lock (and a preflight a table or nothing at its snapshot):
-- another transaction took the view away and put the table under the name while the script waited for its lock.
-- The script gives that answer as soon as it has the lock, before it asks for either of its two other locks;
-- nothing is changed. `refused-another-relation`: under the name is a
-- relation that is neither a table nor a view (a materialized view, a foreign or partitioned table, a sequence, a
-- composite type, an index); the line `DOWN034.relation|<kind>` before it carries its kind as the catalog names it
-- (pg_class.relkind), and nothing is read from it. The same two lines where another transaction put such a relation
-- under the name while a dry run or an apply waited for its lock, whether LOCK TABLE takes the relation (a
-- partitioned table) or answers it with an error, which the script then catches (each of the others). There the kind
-- is the one that LOCK TABLE refused, taken from its error and not from the name, which can hold another thing by
-- then. PostgreSQL names the refused kind in the error's detail alone, in its English text ("This operation is not
-- supported for materialized views.", and one such text for each other kind); the script knows the six texts, and
-- where the server words the detail otherwise (another version's wording, a translated message) the line is
-- `DOWN034.relation|?`, with the same result line and the same exit.
-- `refused-another-view`: a view is there that migration 034 did not leave.
-- The script takes back the view of 034 alone and knows it from the catalog: its one text column `moved`, and
-- its definition, which must be the constant that 034 writes. It runs the query of no view under the name, known or
-- not: a view that is not 034's may do anything when it is selected from, and a refusal must have changed nothing. The
-- check is made before a plan is offered and again inside the transaction, once that holds the view. To compare
-- definitions as PostgreSQL prints them, whatever its way of printing, the script makes one temporary view of its own
-- session with the definition of 034 (also in a preflight; it is gone with the session).
-- Any refusal happens before the first change and exits 3. One transaction: a cut run changed nothing; run the preflight
-- again. Two ends of a dry run or an apply are no refusals of the script's and print no `DOWN034.result` line: one
-- of its locks is not granted within 5 s (lock_timeout), or the name holds nothing when its lock is taken.
-- PostgreSQL's own error then ends the script (SQLSTATE 55P03, 42P01), exit 3, nothing changed.
-- A third such end, in every mode, the preflight among them, where two runs of this script meet. A run whose first
-- check is waiting for the view's definition (its comparison asks for the view shared) while another run holds the
-- name, inside its transaction that changes, ends when that run commits, having taken the move back: the view that
-- was waited for is gone, and PostgreSQL's own error ends the waiting run (SQLSTATE XX000, "could not open relation
-- with OID ..."), exit 3, with the `DOWN034.database` line alone. Where the other run rolls back (a dry run, a
-- refusal) the waiting run goes on; where the name is held for more than the 5 s, the wait ends as above, 55P03.
-- And a run that read the kind under the name before the other run's commit and tests the view after it can print
-- `DOWN034.result|refused-another-view`, exit 3, though a table and no view is under the name by then: the first
-- check asks the name twice. Nothing is changed in either case: run the preflight again.
-- The transaction that changes states its isolation level, READ COMMITTED: the default of the caller's connection
-- (default_transaction_isolation) does not matter. The preflight reads in one snapshot (READ ONLY, REPEATABLE READ).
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
-- The transaction that changes, of a dry run and of an apply. It states its level, READ COMMITTED, so that the default
-- of the caller's connection (default_transaction_isolation) does not matter. Its first lock stands in a block, and a
-- DO statement takes a snapshot where LOCK TABLE alone takes none: at REPEATABLE READ or SERIALIZABLE that would be
-- the transaction's one snapshot, taken before the lock is granted, and a browser session committed while the script
-- waited for its lock would be neither counted nor copied back and would stay in the library's table. At READ
-- COMMITTED each statement reads what is committed when it starts, and two statements read the same only where a lock
-- keeps it still. The three locks, and what each keeps still:
--   on what is under the name ch_sessions, ACCESS EXCLUSIVE: no other transaction drops, replaces or renames it, so
--     its kind and the view's definition, as they are checked below, stand until this transaction drops the view;
--   on ch_users, SHARE: no other transaction writes a row of it, so the owner's row that judges a session below
--     (whether it is enabled, its credential) is the row that the copy reads;
--   on ponygirls_account_sessions, ACCESS EXCLUSIVE: no other transaction reads or writes it or changes its
--     triggers, so the rows that are judged, the rows that are copied and the rows that are deleted are the same
--     rows, and the triggers that are counted for the plan are those that are dropped.
-- The ledger's row (ch_schema_migrations) is counted for the plan and deleted at the end, and no lock of its own keeps
-- it still: the first and the third lock do. Beside this script only a start of the server writes that row, and it
-- inserts it in the transaction of its first phase after the library's initialiser has taken
-- ponygirls_account_sessions there in SHARE mode (its index statement, at every start), which the third lock
-- excludes until this transaction ends; no start deletes a row of the ledger; and another run of this script waits
-- at the first lock. No lock keeps the script's temporary view, which is its connection's own: no other connection
-- can make or replace a relation there, and where it is gone the statement that names it fails; nor the function
-- public.ch_advance_security_epoch, which the triggers made below name: PostgreSQL has no lock for a function.
-- The first lock stands in a block that catches one error and no other: wrong_object_type (SQLSTATE 42809), with
-- which LOCK TABLE answers a relation of a kind it does not take (a materialized view, a foreign table, a sequence, a
-- composite type, an index), as when another transaction put one under the name while this statement waited. The
-- block records the outcome in settings of this transaction: that the lock was taken, or that it was not and the kind
-- that LOCK TABLE refused. That kind is taken from the error itself, and the handler resolves no name: the refused
-- relation is not held, and a statement later the name can hold another thing or nothing. The error carries the kind
-- in its detail and nowhere else (no id of the relation, no kind), one English text of PostgreSQL's for each kind
-- that LOCK TABLE refuses; the handler knows the six and records `?` for any other text (a server that words them
-- otherwise, or in another language), and the refusal is the same. Without the record that the lock was taken the
-- script goes no further, whatever the name holds afterwards: it refuses below, with the lines of the first check. A
-- lock taken in the block is held by this transaction until it ends, as one taken by a statement of its own is: the
-- block's subtransaction passes its locks to the transaction when it ends without an error. Every other error of the
-- statement is PostgreSQL's own and ends the script here, nothing changed: a lock that is not granted within
-- lock_timeout (55P03), a name that holds nothing when the lock is taken (42P01).
BEGIN ISOLATION LEVEL READ COMMITTED;
DO $$
DECLARE
  refused text;
BEGIN
  LOCK TABLE public.ch_sessions IN ACCESS EXCLUSIVE MODE;
  PERFORM set_config('down034.lock', 'taken', true);
EXCEPTION WHEN wrong_object_type THEN
  GET STACKED DIAGNOSTICS refused = PG_EXCEPTION_DETAIL;
  PERFORM set_config('down034.lock', 'not taken', true),
    set_config('down034.lock_kind', CASE refused
      WHEN 'This operation is not supported for materialized views.' THEN 'm'
      WHEN 'This operation is not supported for foreign tables.' THEN 'f'
      WHEN 'This operation is not supported for sequences.' THEN 'S'
      WHEN 'This operation is not supported for composite types.' THEN 'c'
      WHEN 'This operation is not supported for indexes.' THEN 'i'
      WHEN 'This operation is not supported for partitioned indexes.' THEN 'I'
      ELSE '?' END, true);
END $$;
SELECT current_setting('down034.lock', true) IS DISTINCT FROM 'taken' AS d_unlocked, coalesce(current_setting('down034.lock_kind', true), '') AS d_lock_kind \gset
\if :d_unlocked
ROLLBACK;
\echo DOWN034.relation|:d_lock_kind
\echo DOWN034.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused before any change: what is under the name ch_sessions is neither the view that migration 034 leaves nor a table'; END $$;
\endif
\endif
-- The same checks again, inside the transaction: in a dry run and an apply on what the first lock holds, which nothing
-- replaces while this transaction holds it, and before either of the two other locks is asked for; in a preflight at
-- its snapshot. They answer as the first checks do, and no answer but one needs a further lock, so the script gives
-- it here and does not wait for a lock that it would not use: a relation of another kind (a partitioned table, which
-- LOCK TABLE takes) is refused with its two lines; an ordinary table is the state before the move, `absent`, exit 0
-- (another transaction took the view away and put a table under the name while this script waited for its lock: the
-- lock that it was given is on that table, and there is no move to take back); a view that is not the migration's is
-- refused. (Nothing under the name is answered as a table is; a dry run and an apply cannot find that, since their
-- first lock holds what the name has.) Only with the migration's view under the name does the script go on to its
-- two other locks, in their order.
SELECT coalesce((SELECT c.relkind::text FROM pg_class c WHERE c.oid = to_regclass('public.ch_sessions')), '') AS d_kind \gset
SELECT :'d_kind' NOT IN ('', 'r', 'v') AS d_other \gset
\if :d_other
ROLLBACK;
\echo DOWN034.relation|:d_kind
\echo DOWN034.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-034 refused before any change: what is under the name ch_sessions is neither the view that migration 034 leaves nor a table'; END $$;
\endif
SELECT :'d_kind' = 'v' AS d_present \gset
\if :d_present
\else
ROLLBACK;
\echo DOWN034.result|absent
\quit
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
\if :d_preflight
\else
LOCK TABLE public.ch_users IN SHARE MODE;
LOCK TABLE public.ponygirls_account_sessions IN ACCESS EXCLUSIVE MODE;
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
