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
-- Refused before any change: a token that the earlier release's table or a later move of this release cannot take.
-- None exists by this release's own writes; such a row was written by hand.
--   An id that is not a UUID in its canonical text (lower case, with its hyphens): the earlier table's uuid column would
--   give the id another text, and two ids could become one. Every id that this release writes is canonical: the move
--   writes `id::text` of a uuid, a mint writes the text of a random UUID (ChronicleAccounts' rule TokenIds.Uuid), and a
--   configured token's id is the text of the UUID that its configuration declares. The script folds or changes no id.
--   An owner that has no row in ch_users: the earlier table's foreign key does not take it.
--   A time of creation outside the years 0001 to 9999 of UTC (before 0001-01-01T00:00:00Z, at or after
--   10000-01-01T00:00:00Z, or not finite): the earlier table could hold any text, but step 2 of migration 035 takes a
--   year of four digits only, so a later start could not move such a row again. No server writes one: a time of
--   creation is the server's clock. (A row of the earlier table at hour 24 or second 60 of 9999-12-31 is such a time
--   once it has moved: PostgreSQL reads that text as the first instant of year 10000.)
--   A row that step 2 of migration 035 refuses as this script writes it (tokens.refused.row_not_carriable). The script
--   forms the rows it is about to write and applies step 2's predicate to them, so that what is judged is what is
--   copied. The predicate is that of chronicle/migrations/035_shared_tokens.sql and of
--   chronicle/scripts/check-shared-credentials.sql; this is its third place, and SharedTokensMigrationTest holds the
--   three texts equal. Said of the library's columns: a name that is empty; scopes that, without the job-operation
--   right, are none, more than 16 (15 beside the right), not all different, or hold an empty text, a control
--   character or no text (a NULL, or a list of more than one dimension). No server writes such a row: a mint and a
--   declaration take a name of 1 to 128 characters and Chronicle's own scopes, Read beside the right. The other
--   classes of step 2 have no form in a row of the library's table: its name is a text and its scopes a list by their
--   columns' types, its digest is 64 lower-case hexadecimal digits by the table's constraint, the right's text is
--   taken out of the scopes here (a row that holds it twice is written, and moved again, with the right once), and
--   the time's text is this script's.
-- Each count is of its own condition, and a token is counted under every one it meets: a time at or after year 10000,
-- or one that is not finite, under its year's key and under tokens.refused.row_not_carriable, since its text is not in
-- step 2's form. A time before year 1 is written without its era: its text has the form and, but for one day, names
-- another instant, and it is counted under its year's key alone. The one day is 29 February of a leap year before
-- year 1 (1 BC, 5 BC, ...): the year of that number after it has no such day, so the text names no time and the token
-- is counted under tokens.refused.row_not_carriable as well. No time within the years 0001 to 9999 has a text that
-- names no time: the script prints the day and the time that PostgreSQL holds, in UTC.
-- Which they are, for the first four counts: SELECT id FROM public.ponygirls_account_tokens t WHERE t.id !~
-- '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' OR NOT EXISTS (SELECT 1 FROM public.ch_users u WHERE u.id = t.owner)
-- OR t.created_at < '0001-01-01T00:00:00Z' OR t.created_at >= '10000-01-01T00:00:00Z'. And for the last, the predicate
-- said of the library's columns (SharedTokensMigrationTest runs this statement beside the script):
--   SELECT t.id FROM public.ponygirls_account_tokens t WHERE t.name = '' OR t.digest !~ '^[0-9a-f]{64}$'
--     OR NOT isfinite(t.created_at) OR t.created_at >= '10000-01-01T00:00:00Z'
--     OR NOT pg_input_is_valid(to_char(t.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'), 'timestamptz')
--     OR CASE WHEN array_ndims(t.scopes) = 1 THEN
--       cardinality(array_remove(t.scopes, 'OperateJobs')) NOT BETWEEN 1 AND CASE WHEN 'OperateJobs' = ANY (t.scopes) THEN 15 ELSE 16 END
--       OR EXISTS (SELECT 1 FROM unnest(array_remove(t.scopes, 'OperateJobs')) s(scope) GROUP BY s.scope
--         HAVING s.scope IS NULL OR s.scope = '' OR s.scope ~ '[\u0001-\u001F\u007F-\u009F]' OR count(*) > 1)
--       ELSE true END;
-- What to do with one, with the server stopped: correct it in ponygirls_account_tokens (its id to the canonical text
-- where no other row has that id; its created_at to a time within those years; its name to one that is not empty; its
-- scopes to 1 to 16 different texts that are not empty and hold no control character, 15 beside the right), or remove
-- the token, which then no longer works; then run the script again.
-- It addresses every object in the schema public, as the other down scripts do. A dry run and an apply read the tokens
-- from the table that their lock holds under the library's name, ponygirls_account_tokens: were that table renamed
-- and another put under its name while the script waited for its locks, the script would judge, copy and empty the
-- table under the name. An apply is refused (`refused-unconfirmed`) when the rows under its locks give another plan
-- than the one it was told to expect, and for nothing else about them. A plan is made of each held token's id, of how
-- the token is judged, of whether it is revoked and whether it is configured, of the counts and of the ledger's row:
-- not of a token's digest, name, scopes, owner or time of creation, and not of the table. A plan that matches
-- therefore does not show that the table, or a token's digest in it, is the one that the preflight read: where the
-- table may have been changed since the preflight, look at its rows before the apply.
--   psql -X -q -v ON_ERROR_STOP=1 [-v mode=preflight] -f chronicle/scripts/down-035-shared-tokens.sql    (changes nothing; prints the plan)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=dry-run -f …    (every change, then ROLLBACK)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=apply -v apply_irreversible=yes -v confirm_database=<name> -v expect_plan=<token> -f …
-- Prints `DOWN035.<key>|<value>` lines, which carry counts and never a row, an id, an owner, a name or a digest; the last
-- line is `DOWN035.result|<outcome>`. `absent`: under the name ch_tokens is nothing or an ordinary table (the move has
-- not run here, or the earlier release's table is there), nothing to do, exit 0. The same answer where a dry run or an
-- apply finds an ordinary table there only once it has its lock (and a preflight a table or nothing at its
-- snapshot): another transaction took the view away and put the table under the name while the script waited for
-- its lock. The script gives that answer as soon as it has the lock, before it asks for either of its two other
-- locks; nothing is changed. `refused-another-relation`: under the name
-- is a relation that is neither a table nor a view (a materialized view, a foreign or partitioned table, a sequence, a
-- composite type, an index); the line `DOWN035.relation|<kind>` before it carries its kind as the catalog names it
-- (pg_class.relkind), and nothing is read from it. The same two lines where another transaction put such a relation
-- under the name while a dry run or an apply waited for its lock, whether LOCK TABLE takes the relation (a
-- partitioned table) or answers it with an error, which the script then catches (each of the others). There the kind
-- is the one that LOCK TABLE refused, taken from its error and not from the name, which can hold another thing by
-- then. PostgreSQL names the refused kind in the error's detail alone, in its English text ("This operation is not
-- supported for materialized views.", and one such text for each other kind); the script knows the six texts, and
-- where the server words the detail otherwise (another version's wording, a translated message) the line is
-- `DOWN035.relation|?`, with the same result line and the same exit.
-- `refused-another-view`: a view is there that migration 035 did not leave.
-- The script takes back the view of 035 alone and knows it from the catalog: its one text column `moved`, and
-- its definition, which must be the constant that 035 writes. It runs the query of no view under the name, known or
-- not: a view that is not 035's may do anything when it is selected from, and a refusal must have changed nothing. The
-- check is made before a plan is offered and again inside the transaction, once that holds the view. To compare
-- definitions as PostgreSQL prints them, whatever its way of printing, the script makes one temporary view of its own
-- session with the definition of 035 (also in a preflight; it is gone with the session). `refused-tokens`: a token of
-- the kinds above is held; the five counts say how many of each.
-- Any refusal happens before the first change and exits 3. One transaction: a cut run changed nothing; run the preflight
-- again. Two ends of a dry run or an apply are no refusals of the script's and print no `DOWN035.result` line: one
-- of its locks is not granted within 5 s (lock_timeout), or the name holds nothing when its lock is taken.
-- PostgreSQL's own error then ends the script (SQLSTATE 55P03, 42P01), exit 3, nothing changed.
-- A third such end, in every mode, the preflight among them, where two runs of this script meet. A run whose first
-- check is waiting for the view's definition (its comparison asks for the view shared) while another run holds the
-- name, inside its transaction that changes, ends when that run commits, having taken the move back: the view that
-- was waited for is gone, and PostgreSQL's own error ends the waiting run (SQLSTATE XX000, "could not open relation
-- with OID ..."), exit 3, with the `DOWN035.database` line alone. Where the other run rolls back (a dry run, a
-- refusal) the waiting run goes on; where the name is held for more than the 5 s, the wait ends as above, 55P03.
-- And a run that read the kind under the name before the other run's commit and tests the view after it can print
-- `DOWN035.result|refused-another-view`, exit 3, though a table and no view is under the name by then: the first
-- check asks the name twice. Nothing is changed in either case: run the preflight again.
-- The transaction that changes states its isolation level, READ COMMITTED: the default of the caller's session
-- (default_transaction_isolation) does not matter. The preflight reads in one snapshot (READ ONLY, REPEATABLE READ).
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
\else
-- The transaction that changes, of a dry run and of an apply. It states its level, READ COMMITTED, so that the default
-- of the caller's session (default_transaction_isolation) does not matter. Its first lock stands in a block, and a DO
-- statement takes a snapshot where LOCK TABLE alone takes none: at REPEATABLE READ or SERIALIZABLE that would be the
-- transaction's one snapshot, taken before the lock is granted, and a token committed while the script waited for its
-- lock would be neither counted nor copied back and would stay in the library's table. At READ COMMITTED each
-- statement reads what is committed when it starts, and two statements read the same only where a lock keeps it
-- still. The three locks, and what each keeps still:
--   on what is under the name ch_tokens, ACCESS EXCLUSIVE: no other transaction drops, replaces or renames it, so
--     its kind and the view's definition, as they are checked below, stand until this transaction drops the view;
--   on ch_users, SHARE: no other transaction writes a row of it, so an owner that the judgement below finds has its
--     row when the copy's foreign key asks for it;
--   on ponygirls_account_tokens, ACCESS EXCLUSIVE: no other transaction reads or writes it, so the rows that are
--     judged, the rows that are copied and the rows that are deleted are the same rows.
-- The ledger's row (ch_schema_migrations) is counted for the plan and deleted at the end, and no lock of its own keeps
-- it still: the first and the third lock do. Beside this script only a start of the server writes that row, and it
-- inserts it in the transaction of its first phase after the library's initialiser has taken
-- ponygirls_account_tokens there in SHARE mode (its index statement, at every start), which the third lock excludes
-- until this transaction ends; no start deletes a row of the ledger; and another run of this script waits at the
-- first lock. No lock keeps the script's two temporary views, which are its session's own: no other session can make
-- or replace a relation there, and where one is gone the statement that names it fails.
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
  LOCK TABLE public.ch_tokens IN ACCESS EXCLUSIVE MODE;
  PERFORM set_config('down035.lock', 'taken', true);
EXCEPTION WHEN wrong_object_type THEN
  GET STACKED DIAGNOSTICS refused = PG_EXCEPTION_DETAIL;
  PERFORM set_config('down035.lock', 'not taken', true),
    set_config('down035.lock_kind', CASE refused
      WHEN 'This operation is not supported for materialized views.' THEN 'm'
      WHEN 'This operation is not supported for foreign tables.' THEN 'f'
      WHEN 'This operation is not supported for sequences.' THEN 'S'
      WHEN 'This operation is not supported for composite types.' THEN 'c'
      WHEN 'This operation is not supported for indexes.' THEN 'i'
      WHEN 'This operation is not supported for partitioned indexes.' THEN 'I'
      ELSE '?' END, true);
END $$;
SELECT current_setting('down035.lock', true) IS DISTINCT FROM 'taken' AS d_unlocked, coalesce(current_setting('down035.lock_kind', true), '') AS d_lock_kind \gset
\if :d_unlocked
ROLLBACK;
\echo DOWN035.relation|:d_lock_kind
\echo DOWN035.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: what is under the name ch_tokens is neither the view that migration 035 leaves nor a table'; END $$;
\endif
-- What the first lock holds, asked before either of the two other locks: the checks of the start again, on what is
-- under the name now, which nothing replaces while this transaction holds it. They answer as the first checks do,
-- and no answer but one needs a further lock, so the script gives it here and does not wait for a lock that it would
-- not use: a relation of another kind (a partitioned table, which LOCK TABLE takes) is refused with its two lines;
-- an ordinary table is the state before the move, `absent`, exit 0 (another transaction took the view away and put
-- a table under the name while this script waited for its lock: the lock that it was given is on that table, and
-- there is no move to take back); a view that is not the migration's is refused. (Nothing under the name is answered
-- as a table is; here that cannot be, since the first lock holds what the name has.) Only with the migration's view
-- under the name does the script go on to its two other locks, in their order.
SELECT coalesce((SELECT c.relkind::text FROM pg_class c WHERE c.oid = to_regclass('public.ch_tokens')), '') AS d_kind \gset
SELECT :'d_kind' NOT IN ('', 'r', 'v') AS d_other \gset
\if :d_other
ROLLBACK;
\echo DOWN035.relation|:d_kind
\echo DOWN035.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: what is under the name ch_tokens is neither the view that migration 035 leaves nor a table'; END $$;
\endif
SELECT :'d_kind' = 'v' AS d_present \gset
\if :d_present
\else
ROLLBACK;
\echo DOWN035.result|absent
\quit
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
LOCK TABLE public.ch_users IN SHARE MODE;
LOCK TABLE public.ponygirls_account_tokens IN ACCESS EXCLUSIVE MODE;
\endif
-- The rows as this script writes them, in one place: the judgement below reads them and the copy writes them, so that
-- what is judged is what is copied. A temporary view of this session, as the one above. It is made where its table
-- is held: in a dry run and an apply inside the transaction that changes, after the three locks, so that it reads
-- the table that the third lock holds and that the DELETE below empties. A view keeps the table it was made on,
-- whatever name that table has later: made before the locks, it would go on reading a table that another
-- transaction renamed while this script waited, and the rows of the table put under the name in its place would be
-- deleted without having been copied. In a preflight it is made before the read-only transaction, in which no view
-- can be made: a preflight changes nothing, and the apply that is given its plan judges the rows again.
-- `info` as the server writes it (TokenInfo: id, name, scopes, createdAt, revoked;
-- its `revoked` is false in every row, the column holds the fact). The job-operation right is taken out of the scopes,
-- every occurrence of its text, and kept in its column; out of a list of one dimension only, since PostgreSQL removes
-- from no other (such a list is written as it is, and refused below). The time of creation is printed as the server
-- prints an instant: in UTC, the seconds always, and of the fraction no digit, three or six, as the stored
-- microseconds need; its year has four digits for every time that is not refused below.
CREATE OR REPLACE TEMPORARY VIEW down035_rows AS
SELECT t.id, t.owner, t.digest AS hash,
  jsonb_build_object('id', t.id, 'name', t.name,
    'scopes', to_jsonb(CASE WHEN array_ndims(t.scopes) = 1 THEN array_remove(t.scopes, 'OperateJobs') ELSE t.scopes END),
    'createdAt', to_char(t.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS')
      || CASE WHEN extract(microseconds FROM t.created_at)::bigint % 1000000 = 0 THEN ''
              WHEN extract(microseconds FROM t.created_at)::bigint % 1000 = 0 THEN to_char(t.created_at AT TIME ZONE 'UTC', '.MS')
              ELSE to_char(t.created_at AT TIME ZONE 'UTC', '.US') END
      || 'Z',
    'revoked', false) AS info,
  t.revoked, t.managed AS static_config, coalesce('OperateJobs' = ANY (t.scopes), false) AS operate_jobs, t.created_at
FROM public.ponygirls_account_tokens t;
\if :d_preflight
BEGIN TRANSACTION READ ONLY ISOLATION LEVEL REPEATABLE READ;
-- The same checks for a preflight, inside its transaction: what is under the name at its snapshot, where it holds no
-- lock, answered as the first checks answer it (an ordinary table or nothing: `absent`). The statements are those of
-- the transaction that changes, above, in their second place.
SELECT coalesce((SELECT c.relkind::text FROM pg_class c WHERE c.oid = to_regclass('public.ch_tokens')), '') AS d_kind \gset
SELECT :'d_kind' NOT IN ('', 'r', 'v') AS d_other \gset
\if :d_other
ROLLBACK;
\echo DOWN035.relation|:d_kind
\echo DOWN035.result|refused-another-relation
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: what is under the name ch_tokens is neither the view that migration 035 leaves nor a table'; END $$;
\endif
SELECT :'d_kind' = 'v' AS d_present \gset
\if :d_present
\else
ROLLBACK;
\echo DOWN035.result|absent
\quit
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
\endif
-- Every held token, judged once: whether its id is a UUID in the canonical text (the text that the earlier release's
-- uuid column prints, so that no two ids become one and a token keeps its id), whether its owner has a row, whether
-- its time of creation lies in the years 0001 to 9999 of UTC (a time that is not finite lies outside them), and
-- whether step 2 of migration 035 takes the row as this script writes it.
WITH written AS (
  -- Step 2 of migration 035, on each row as written. The five expressions are those of
  -- chronicle/migrations/035_shared_tokens.sql and of chronicle/scripts/check-shared-credentials.sql, and this is their
  -- third place: SharedTokensMigrationTest compares the three texts.
  SELECT t.id, t.owner, t.revoked, t.static_config, t.created_at,
    coalesce(jsonb_typeof(t.info->'name') = 'string' AND t.info->>'name' <> '', false) AS name_ok,
    CASE WHEN jsonb_typeof(t.info->'scopes') = 'array' THEN coalesce((
        SELECT count(*) BETWEEN 1 AND CASE WHEN t.operate_jobs THEN 15 ELSE 16 END
          AND bool_and(CASE WHEN jsonb_typeof(e.scope) = 'string'
                THEN e.scope #>> '{}' <> '' AND e.scope #>> '{}' !~ '[\u0001-\u001F\u007F-\u009F]' AND NOT (t.operate_jobs AND e.scope #>> '{}' = 'OperateJobs')
                ELSE false END)
          AND count(DISTINCT e.scope #>> '{}') = count(*)
        FROM jsonb_array_elements(t.info->'scopes') e(scope)), false)
      ELSE false END AS scopes_ok,
    CASE WHEN jsonb_typeof(t.info->'createdAt') = 'string' THEN
      CASE WHEN t.info->>'createdAt' ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,9})?Z$'
        THEN pg_input_is_valid(regexp_replace(t.info->>'createdAt', '(\.[0-9]{6})[0-9]+', '\1'), 'timestamptz')
        ELSE false END
      ELSE false END AS created_ok,
    t.hash ~ '^[0-9a-f]{64}$' AS hash_ok,
    CASE WHEN jsonb_typeof(t.info->'scopes') = 'array' THEN t.info->'scopes' @> '["OperateJobs"]'::jsonb ELSE false END AS right_text
  FROM pg_temp.down035_rows t),
judged AS (
  SELECT t.id, t.revoked, t.static_config AS managed,
    t.id ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' AS id_uuid,
    EXISTS (SELECT 1 FROM public.ch_users u WHERE u.id = t.owner) AS owner_known,
    t.created_at < make_timestamptz(1, 1, 1, 0, 0, 0, 'UTC') AS created_early,
    t.created_at >= make_timestamptz(10000, 1, 1, 0, 0, 0, 'UTC') AS created_late,
    (name_ok AND scopes_ok AND created_ok AND hash_ok AND NOT right_text) AS carriable
  FROM written t)
SELECT count(*) AS d_held,
  count(*) FILTER (WHERE id_uuid AND owner_known AND NOT created_early AND NOT created_late AND carriable) AS d_copied,
  count(*) FILTER (WHERE NOT id_uuid) AS d_no_uuid,
  count(*) FILTER (WHERE NOT owner_known) AS d_no_owner,
  count(*) FILTER (WHERE created_early) AS d_early,
  count(*) FILTER (WHERE created_late) AS d_late,
  count(*) FILTER (WHERE NOT carriable) AS d_not_carriable,
  count(*) FILTER (WHERE NOT (id_uuid AND owner_known AND NOT created_early AND NOT created_late AND carriable)) > 0 AS d_refused,
  -- The plan token binds every held token, by its id and how it is judged and kept, and the counts.
  md5(concat_ws('|', coalesce(string_agg(concat_ws(':', id, id_uuid, owner_known, created_early, created_late, carriable, revoked, managed), ',' ORDER BY id), ''), count(*))) AS d_rows
FROM judged \gset
SELECT (SELECT count(*) FROM public.ch_schema_migrations WHERE version = 35) AS d_ledger \gset
SELECT md5(concat_ws('|', :'d_rows', :d_held, :d_copied, :d_no_uuid, :d_no_owner, :d_early, :d_late, :d_not_carriable, :d_ledger)) AS d_plan \gset
\echo DOWN035.tokens.held|:d_held
\echo DOWN035.tokens.refused.id_no_uuid|:d_no_uuid
\echo DOWN035.tokens.refused.owner_without_user|:d_no_owner
\echo DOWN035.tokens.refused.created_before_year_1|:d_early
\echo DOWN035.tokens.refused.created_after_year_9999|:d_late
\echo DOWN035.tokens.refused.row_not_carriable|:d_not_carriable
\if :d_refused
ROLLBACK;
\echo DOWN035.result|refused-tokens
DO $$ BEGIN RAISE EXCEPTION 'down-035 refused before any change: the shared account table holds a token whose id is no UUID in its canonical text, whose owner has no row in ch_users, whose time of creation lies outside the years 0001 to 9999, or whose row as this script would write it step 2 of migration 035 refuses; the script''s header says how to find them'; END $$;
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
-- The rows as the view above forms them: the ones that were judged.
INSERT INTO public.ch_tokens(id, owner, hash, info, revoked, static_config, operate_jobs)
SELECT t.id::uuid, t.owner, t.hash, t.info, t.revoked, t.static_config, t.operate_jobs
FROM pg_temp.down035_rows t;
DELETE FROM public.ponygirls_account_tokens;
DELETE FROM public.ch_schema_migrations WHERE version = 35;
\if :d_apply
COMMIT;
\echo DOWN035.result|applied
\else
ROLLBACK;
\echo DOWN035.result|dry-run-complete
\endif
