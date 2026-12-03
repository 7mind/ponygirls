-- Chronicle's credential store before it moves onto the shared account library (owner decisions Q273 and Q281; run by
-- the operator; read-only).
--   psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/check-shared-credentials.sql      (or the same file on standard input)
--   psql -X -q -v ON_ERROR_STOP=1 -v mode=list -f chronicle/scripts/check-shared-credentials.sql
-- A later release moves the browser sessions (`ch_sessions`) and then the tokens (`ch_tokens`) into the tables of the
-- shared account library, and from the first of them on a start applies that library's rule to the declared users.
-- This script counts beforehand what those releases will find. Nothing is changed: one read-only transaction of one
-- snapshot, with a statement timeout and a lock timeout. What each run is for:
--   before the release that moves the sessions: every count. That release needs `users.id_empty`, `users.id_over_128`,
--     `users.login_empty` and `users.outside_library_rule` compared with the configuration (it refuses a start for a
--     declared user among them), and `sessions.not_carried` says how many sessions end with it.
--   after it, before the release that moves the tokens: `ch_sessions` is then the view which that move leaves under the
--     name, and the one line `sessions.moved|1` stands for the seven session counts; everything else is counted as
--     before. That release needs `tokens.not_carriable` to be 0, and its refusal of a start names `mode=list` of this run.
--   after both moves nothing is left to count: `ch_tokens` is no table then, and the run is refused.
-- The default run prints counts only: no id, login, owner, name, hash or digest. It prints `CSC.<key>|<count>` lines
-- and, as the last line, `CSC.result|complete` (exit 0). It refuses (exit 3, nothing counted) a database in which its
-- tables or their columns do not resolve (`CSC.result|refused-missing-objects`: `ch_sessions` is neither the table nor
-- the view that the session move leaves, or another table is none, as `ch_tokens` after the token move), and a `mode`
-- that is neither `count` (the default) nor `list` (`CSC.result|refused-unknown-mode`).
-- It judges every layout whose start the release with migration 035 migrates. A token table without the column of
-- migration 030 (`operate_jobs`), or without that and the column of 005 (`static_config`), is read with the value
-- those migrations give an existing row, false, and counted and listed as the current layout is; a receipts' table
-- without the column of 030 (`ch_mutations.token`) has no receipt that names a token. Where one of the three columns
-- is there, it must have its type. The script writes nothing on any layout.
--   -v mode=list: beside the same counts, one line `CSC.list.token|<id>` for each token row that cannot be carried:
--     exactly the rows that `tokens.not_carriable` counts, in the order of their ids, after the counts. The id is the
--     row's `ch_tokens.id`, a `uuid` column (a table whose `id` is of another type is refused), in its canonical text;
--     nothing else of a row is printed. A token is named by its id in the dashboard's Settings and in the receipts
--     of job operations; the move refuses a start while such a row exists, and the remedy is to remove the listed rows
--     by id with the server stopped (`DELETE FROM ch_tokens WHERE id='<id>'`), which ends those tokens.
-- Sessions (the move carries a session that is none of the three below, with its end; it refuses none):
--   sessions.total, sessions.owners: the rows, and the users that have one.
--   sessions.with_an_end: the sessions that carry an end (no release sets one; a row written by other means may).
--   sessions.not_carried: the sessions the move does not carry, each counted once: those of the next three lines.
--   sessions.past_their_end, sessions.of_disabled_owners: a start deletes these today.
--   sessions.hash_not_sha256: a hash that is not 64 lower-case hexadecimal digits; no cookie can match such a row.
--   sessions.moved: printed, as `sessions.moved|1`, in place of the seven lines above when the sessions have moved.
--     The seven count the rows of `ch_sessions` and what a move would do with them; after the move there is no such
--     row and nothing to carry, and the sessions that the shared tables hold are other rows under other rules, which
--     `shared.sessions` counts. So the seven are left out, not printed as 0, which would read as "no session".
-- Tokens (the move carries every row, or refuses the start while one cannot be carried):
--   tokens.total, tokens.issued_active, tokens.issued_revoked, tokens.configured: all, and by kind; a configured token
--     is counted as configured whatever its row says of revocation.
--   tokens.with_job_operations: those with the job-operation right, which is carried as the scope `OperateJobs`.
--   tokens.of_disabled_owners: kept and refused, today and after the move.
--   tokens.not_carriable: the rows the move cannot carry, each counted once: a row that is not all of the following.
--     Its name (`info.name`) is a text and not empty. Its scopes (`info.scopes`) are an array of 1 to 16 texts that are
--     distinct, not empty and without a control character; with the job-operation right, of at most 15, none of them
--     `OperateJobs` (the carried list, the right appended, is then within the same rule). Its creation time
--     (`info.createdAt`) is a text in the form the server writes (`2026-12-01T10:00:00Z`, with up to nine decimals of a
--     second) that names a time. Its hash is 64 lower-case hexadecimal digits. And its scopes do not hold the text
--     `OperateJobs`, with the right or without it: the server keeps the right in a column of its own and never
--     writes that text among the scopes, where the shared tables read it as the right, so a copy of such a row could
--     give a token a right that it does not have today. No row that the server wrote is one.
--   tokens.not_carriable.name, .scopes, .created_at, .hash: of them, by what the row lacks; a row under each that applies.
--   tokens.not_carriable.operate_jobs_text: of them, the rows whose scopes hold the text `OperateJobs`.
--   tokens.info_id_differs: rows whose `info.id` is not the row's id (the move takes the row's).
--   tokens.name_control_char: names with a control character: carried as they are; a new token may have none.
--   tokens.most_active_of_one_owner, tokens.most_revoked_of_one_owner: the largest number of tokens that are not
--     revoked, and that are revoked, among the owners. The shared library keeps the 100 newest revoked tokens of an
--     owner: above 100, a revocation after the move removes the older ones.
--   tokens.scope.Ingest, .Read, .Raw, .other: the scopes of the tokens, each text of each token's list counted; `other`
--     is any other text.
--   receipts.naming_a_token: the mutation receipts that name the token that executed them (they keep its id).
-- Users (`ch_users`: every user that was ever declared or active, declared now or not, enabled or not; the table cannot
-- tell a user that is declared disabled from one that is no longer declared, so a count above 0 is to be compared with
-- the configuration: the shared library's rule applies to the declared users, enabled or not, and refuses the start):
--   users.total, users.enabled.
--   users.id_empty, users.id_over_128: an id that is empty, or longer than 128 characters (UTF-16 code units, as the
--     rule measures). No change of the configuration remedies either: a user's id is the key of everything it owns.
--   users.login_empty: an empty login. The remedy is another login for that user in the configuration.
--   users.outside_library_rule: a login longer than 128 characters or with a control character; the same remedy.
--   users.credential_not_pbkdf2: enabled users whose stored credential is not in the form of a password hash.
-- The shared library's tables (a start makes them, empty, from the release that carries this script on):
--   shared.tables_present: how many of its three tables exist (0 on a database that only earlier releases started).
--   shared.users, shared.sessions, shared.tokens: their rows, printed when all three exist; 0 before the moves.
-- Tested by chronicle/server/src/test/scala/chronicle/SharedCredentialsCheckTest.scala: a started database without
-- credentials, one with planted rows of every kind counted, in both modes, one whose sessions have moved, and
-- databases whose tables do not resolve.
\set ON_ERROR_STOP on
\pset pager off
\pset format unaligned
\pset tuples_only on
\pset fieldsep '|'
\if :{?mode}
\else
\set mode count
\endif
SELECT :'mode' = 'list' AS csc_list, :'mode' NOT IN ('count', 'list') AS csc_unknown_mode \gset
\if :csc_unknown_mode
\echo CSC.result|refused-unknown-mode
DO $$ BEGIN RAISE EXCEPTION 'shared credentials check refused: mode is count (the default) or list; nothing is counted'; END $$;
\endif
-- Resolve every table in the service's schema whatever the session's search_path (the operator runs this as postgres),
-- and refuse instead of counting when an expected table, or a column of it with its type, does not resolve there.
SET search_path = pg_catalog, public;
-- The sessions have moved when `ch_sessions` is the view that the move leaves under the name: its column is `moved`.
SELECT EXISTS (SELECT 1 FROM pg_class c JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'moved' AND a.attnum > 0 AND NOT a.attisdropped
  WHERE c.oid = to_regclass(format('%I.%I', 'public', 'ch_sessions')) AND c.relkind = 'v' AND format_type(a.atttypid, NULL) = 'text') AS csc_sessions_moved \gset
WITH expected(tbl, col, typ) AS (VALUES
  ('ch_sessions', 'hash', 'text'), ('ch_sessions', 'owner', 'text'), ('ch_sessions', 'expires', 'timestamp with time zone'),
  ('ch_tokens', 'id', 'uuid'), ('ch_tokens', 'owner', 'text'), ('ch_tokens', 'hash', 'text'), ('ch_tokens', 'info', 'jsonb'),
  ('ch_tokens', 'revoked', 'boolean'), ('ch_tokens', 'static_config', 'boolean'), ('ch_tokens', 'operate_jobs', 'boolean'),
  ('ch_users', 'id', 'text'), ('ch_users', 'login', 'text'), ('ch_users', 'enabled', 'boolean'), ('ch_users', 'credential', 'text'),
  ('ch_mutations', 'token', 'uuid')
), later(tbl, col) AS (VALUES
  -- The columns that migrations 005 and 030 add: a table of an older layout may lack them (the tokens' two are read as
  -- false below, and without the receipts' column no receipt names a token).
  ('ch_tokens', 'static_config'), ('ch_tokens', 'operate_jobs'), ('ch_mutations', 'token')
), resolved AS (
  SELECT CASE WHEN c.oid IS NULL THEN format('%I.%I', 'public', e.tbl)
              WHEN (a.atttypid IS NULL AND (e.tbl, e.col) NOT IN (SELECT l.tbl, l.col FROM later l)) OR format_type(a.atttypid, NULL) <> e.typ
                THEN format('%I.%I.%I', 'public', e.tbl, e.col) END AS missing
  FROM expected e
  LEFT JOIN pg_class c ON c.oid = to_regclass(format('%I.%I', 'public', e.tbl)) AND c.relkind IN ('r', 'p')
  LEFT JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = e.col AND a.attnum > 0 AND NOT a.attisdropped
  WHERE NOT (:'csc_sessions_moved'::boolean AND e.tbl = 'ch_sessions')
)
SELECT coalesce(string_agg(DISTINCT missing, ',' ORDER BY missing), '') AS csc_missing, count(missing) > 0 AS csc_has_missing FROM resolved \gset
\if :csc_has_missing
\echo CSC.missing|:csc_missing
\echo CSC.result|refused-missing-objects
SELECT set_config('csc.missing', :'csc_missing', false) \gset csc_ignored_
DO $$ BEGIN RAISE EXCEPTION 'shared credentials check refused: expected tables or columns do not resolve (%), so nothing is counted: wrong database, schema or role, or a database whose tokens have moved', current_setting('csc.missing'); END $$;
\endif
SET default_transaction_read_only = on;
SET statement_timeout = '30s';
SET lock_timeout = '2s';
BEGIN TRANSACTION READ ONLY ISOLATION LEVEL REPEATABLE READ;
SELECT 'CSC.database', current_database();
-- A control character is what the shared library's rule calls one: U+0001 to U+001F and U+007F to U+009F (a text of
-- PostgreSQL holds no U+0000), written as a range of code points, which no locale changes. The length the rule
-- measures is in UTF-16 code units: the characters, and one more for each character beyond U+FFFF.
-- Sessions, unless they have moved. `carried` is the condition of the move's copy, with one reading of the clock.
\if :csc_sessions_moved
\else
WITH clock AS MATERIALIZED (SELECT clock_timestamp() AS at)
SELECT count(*) AS s_total, count(DISTINCT s.owner) AS s_owners,
  count(*) FILTER (WHERE s.expires IS NOT NULL) AS s_end,
  count(*) FILTER (WHERE NOT coalesce(u.enabled AND s.hash ~ '^[0-9a-f]{64}$' AND (s.expires IS NULL OR s.expires > clock.at), false)) AS s_not_carried,
  count(*) FILTER (WHERE s.expires <= clock.at) AS s_past,
  count(*) FILTER (WHERE u.enabled IS NOT TRUE) AS s_disabled,
  count(*) FILTER (WHERE s.hash !~ '^[0-9a-f]{64}$') AS s_hash
FROM clock, ch_sessions s LEFT JOIN ch_users u ON u.id = s.owner \gset csc_
\endif
-- Tokens. One statement judges every row once (`judged`): the count of the rows that cannot be carried and the list
-- of their ids are of the same rows. Nested CASE: SQL does not fix the order in which AND evaluates, CASE does (no
-- element is taken from what is not an array, no time is read from what has not its form).
WITH judged AS MATERIALIZED (
  SELECT t.id, t.owner, t.revoked, t.static_config, t.operate_jobs, t.info,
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
    CASE WHEN jsonb_typeof(t.info->'scopes') = 'array' THEN t.info->'scopes' @> '["OperateJobs"]'::jsonb ELSE false END AS right_text,
    coalesce(u.enabled, false) AS owner_enabled
  -- The table's rows with the two later columns as the migrations give them where the table lacks one: a row's column
  -- by its name when the row has it, false otherwise.
  FROM (SELECT k.id, k.owner, k.hash, k.info, k.revoked,
          coalesce((to_jsonb(k) ->> 'static_config')::boolean, false) AS static_config,
          coalesce((to_jsonb(k) ->> 'operate_jobs')::boolean, false) AS operate_jobs
        FROM ch_tokens k) t LEFT JOIN ch_users u ON u.id = t.owner
), scopes AS MATERIALIZED (
  SELECT e.scope #>> '{}' AS scope
  FROM judged j CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(j.info->'scopes') = 'array' THEN j.info->'scopes' ELSE '[]'::jsonb END) e(scope)
  WHERE jsonb_typeof(e.scope) = 'string'
)
SELECT count(*) AS t_total,
  count(*) FILTER (WHERE NOT static_config AND NOT revoked) AS t_active,
  count(*) FILTER (WHERE NOT static_config AND revoked) AS t_revoked,
  count(*) FILTER (WHERE static_config) AS t_configured,
  count(*) FILTER (WHERE operate_jobs) AS t_jobs,
  count(*) FILTER (WHERE NOT owner_enabled) AS t_disabled,
  count(*) FILTER (WHERE NOT (name_ok AND scopes_ok AND created_ok AND hash_ok AND NOT right_text)) AS t_not,
  count(*) FILTER (WHERE NOT name_ok) AS t_not_name,
  count(*) FILTER (WHERE NOT scopes_ok) AS t_not_scopes,
  count(*) FILTER (WHERE NOT created_ok) AS t_not_created,
  count(*) FILTER (WHERE NOT hash_ok) AS t_not_hash,
  count(*) FILTER (WHERE right_text) AS t_not_right_text,
  count(*) FILTER (WHERE info->>'id' IS DISTINCT FROM id::text) AS t_id_differs,
  count(*) FILTER (WHERE CASE WHEN jsonb_typeof(info->'name') = 'string' THEN info->>'name' ~ '[\u0001-\u001F\u007F-\u009F]' ELSE false END) AS t_name_control,
  (SELECT coalesce(max(n), 0) FROM (SELECT count(*) AS n FROM judged WHERE NOT revoked GROUP BY owner) x) AS t_most_active,
  (SELECT coalesce(max(n), 0) FROM (SELECT count(*) AS n FROM judged WHERE revoked GROUP BY owner) x) AS t_most_revoked,
  (SELECT count(*) FROM scopes WHERE scope = 'Ingest') AS t_scope_ingest,
  (SELECT count(*) FROM scopes WHERE scope = 'Read') AS t_scope_read,
  (SELECT count(*) FROM scopes WHERE scope = 'Raw') AS t_scope_raw,
  (SELECT count(*) FROM scopes WHERE scope NOT IN ('Ingest', 'Read', 'Raw')) AS t_scope_other,
  coalesce(string_agg('CSC.list.token|' || id::text, E'\n' ORDER BY id) FILTER (WHERE NOT (name_ok AND scopes_ok AND created_ok AND hash_ok AND NOT right_text)), '') AS t_listed
FROM judged \gset csc_
SELECT EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = to_regclass(format('%I.%I', 'public', 'ch_mutations'))
  AND a.attname = 'token' AND a.attnum > 0 AND NOT a.attisdropped) AS csc_receipts_name_tokens \gset
\if :csc_receipts_name_tokens
SELECT count(*) AS r_token FROM ch_mutations WHERE token IS NOT NULL \gset csc_
\else
SELECT 0 AS r_token \gset csc_
\endif
SELECT count(*) AS u_total, count(*) FILTER (WHERE enabled) AS u_enabled,
  count(*) FILTER (WHERE id = '') AS u_id_empty,
  count(*) FILTER (WHERE char_length(id) + char_length(regexp_replace(id, '[\u0001-\uFFFF]', '', 'g')) > 128) AS u_id_long,
  count(*) FILTER (WHERE login = '') AS u_login_empty,
  count(*) FILTER (WHERE char_length(login) + char_length(regexp_replace(login, '[\u0001-\uFFFF]', '', 'g')) > 128
    OR login ~ '[\u0001-\u001F\u007F-\u009F]') AS u_login_rule,
  count(*) FILTER (WHERE enabled AND (char_length(credential) > 256
    OR credential !~ '^pbkdf2-sha256\$[0-9]+\$[A-Za-z0-9+/=]+\$[A-Za-z0-9+/=]+$')) AS u_credential
FROM ch_users \gset csc_
SELECT count(*) AS shared_present, count(*) = 3 AS shared_all
FROM (VALUES ('ponygirls_account_users'), ('ponygirls_account_sessions'), ('ponygirls_account_tokens')) t(name)
WHERE to_regclass(format('%I.%I', 'public', t.name)) IS NOT NULL \gset csc_
\if :csc_shared_all
SELECT (SELECT count(*) FROM public.ponygirls_account_users) AS shared_users, (SELECT count(*) FROM public.ponygirls_account_sessions) AS shared_sessions,
  (SELECT count(*) FROM public.ponygirls_account_tokens) AS shared_tokens \gset csc_
\endif
COMMIT;
\if :csc_sessions_moved
\echo CSC.sessions.moved|1
\else
\echo CSC.sessions.total|:csc_s_total
\echo CSC.sessions.owners|:csc_s_owners
\echo CSC.sessions.with_an_end|:csc_s_end
\echo CSC.sessions.not_carried|:csc_s_not_carried
\echo CSC.sessions.past_their_end|:csc_s_past
\echo CSC.sessions.of_disabled_owners|:csc_s_disabled
\echo CSC.sessions.hash_not_sha256|:csc_s_hash
\endif
\echo CSC.tokens.total|:csc_t_total
\echo CSC.tokens.issued_active|:csc_t_active
\echo CSC.tokens.issued_revoked|:csc_t_revoked
\echo CSC.tokens.configured|:csc_t_configured
\echo CSC.tokens.with_job_operations|:csc_t_jobs
\echo CSC.tokens.of_disabled_owners|:csc_t_disabled
\echo CSC.tokens.not_carriable|:csc_t_not
\echo CSC.tokens.not_carriable.name|:csc_t_not_name
\echo CSC.tokens.not_carriable.scopes|:csc_t_not_scopes
\echo CSC.tokens.not_carriable.created_at|:csc_t_not_created
\echo CSC.tokens.not_carriable.hash|:csc_t_not_hash
\echo CSC.tokens.not_carriable.operate_jobs_text|:csc_t_not_right_text
\echo CSC.tokens.info_id_differs|:csc_t_id_differs
\echo CSC.tokens.name_control_char|:csc_t_name_control
\echo CSC.tokens.most_active_of_one_owner|:csc_t_most_active
\echo CSC.tokens.most_revoked_of_one_owner|:csc_t_most_revoked
\echo CSC.tokens.scope.Ingest|:csc_t_scope_ingest
\echo CSC.tokens.scope.Read|:csc_t_scope_read
\echo CSC.tokens.scope.Raw|:csc_t_scope_raw
\echo CSC.tokens.scope.other|:csc_t_scope_other
\echo CSC.receipts.naming_a_token|:csc_r_token
\echo CSC.users.total|:csc_u_total
\echo CSC.users.enabled|:csc_u_enabled
\echo CSC.users.id_empty|:csc_u_id_empty
\echo CSC.users.id_over_128|:csc_u_id_long
\echo CSC.users.login_empty|:csc_u_login_empty
\echo CSC.users.outside_library_rule|:csc_u_login_rule
\echo CSC.users.credential_not_pbkdf2|:csc_u_credential
\echo CSC.shared.tables_present|:csc_shared_present
\if :csc_shared_all
\echo CSC.shared.users|:csc_shared_users
\echo CSC.shared.sessions|:csc_shared_sessions
\echo CSC.shared.tokens|:csc_shared_tokens
\endif
\if :csc_list
SELECT :csc_t_not > 0 AS csc_listing \gset
\if :csc_listing
\echo :csc_t_listed
\endif
\endif
\echo CSC.result|complete
