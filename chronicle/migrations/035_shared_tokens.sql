-- The tokens move to the shared account library's table, ponygirls_account_tokens (the design
-- docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.1 and 4.2). Runs at every start, inside the
-- first phase's one transaction, after migration 034; every step can run again. It makes no trigger: no change of a
-- token advances an epoch.
--
-- What is under the name ch_tokens decides:
--   nothing (a new database): only the view of step 4 is left;
--   the view: the move has run, nothing to do;
--   a table: its rows are moved, whether the ledger has row 35 or not. With the row there, an earlier release served
--     on this database after the move, which the view forbids and only a view removed by hand allows. Nothing is
--     ended for that: no change of an owner's state ends a token, and that release could not list, and so could not
--     revoke, a token the library holds. A row whose id or whose hash the library's table holds already is not
--     carried and the library's row stays as it is (a configured token that the earlier release wrote again: this
--     start's installation then writes it from the declaration, its time of creation kept).
-- 1. The lock: it waits, under the start's lock timeout, for every transaction of another process that uses the
--    table; nothing is written to the table afterwards.
-- 2. The check, before any write. A row that cannot be carried refuses the start: nothing is dropped silently, since
--    a token's row is listed to its owner and named by receipts. The predicate is that of
--    chronicle/scripts/check-shared-credentials.sql (`tokens.not_carriable`), expression for expression, so that no
--    row passes that check and fails the copy, and none fails it and passes the copy. A row is carried when all of
--    this holds. Its name (info.name) is a text and not empty. Its scopes (info.scopes) are an array of 1 to 16 texts
--    that are distinct, not empty and without a control character; with the job-operation right, of at most 15. Its
--    time of creation (info.createdAt) is a text in the form the server writes, with up to nine decimals of a second,
--    that names a time. Its hash is 64 lower-case hexadecimal digits. And its scopes do not hold the text
--    `OperateJobs`, whatever the column operate_jobs says: the server keeps the right in that column and never writes
--    the text among the scopes, where the shared table reads it as the right, so that a copy of such a row could give
--    a token a right that it does not have today. No row that the server wrote is refused.
--    The refusal is raised with the SQLSTATE CH035 and the number of such rows, and nothing of a row; the start
--    answers it `migration-required` with the remedy (PostgresLifecycle).
-- 3. The copy. The id is the UUID's canonical text, the digest the hash; the name, the scopes in their order and
--    `revoked` are carried as they are, `static_config` as `managed`; the job-operation right becomes the scope
--    `OperateJobs`, after the others; the time of creation is cut, not rounded, to the microsecond.
-- 4. The table is dropped, its foreign key with it, and a view is left under its name. The view has none of the
--    table's columns: every statement of an earlier release that names ch_tokens fails, and an earlier release cannot
--    start on this database until chronicle/scripts/down-035-shared-tokens.sql has run (and then
--    down-034-shared-sessions.sql). Then the ledger row.
-- Applying it for the first time is an offline step (docs/operations.md): the earlier release must not serve beside
-- this one.
DO $$
DECLARE
  -- In the schema where this start makes its relations, as an earlier release's CREATE TABLE IF NOT EXISTS looked.
  under text := (SELECT c.relkind::text FROM pg_class c WHERE c.relname='ch_tokens' AND c.relnamespace=current_schema()::regnamespace);
  refused bigint;
BEGIN
  IF under='r' THEN
    LOCK TABLE ch_tokens IN ACCESS EXCLUSIVE MODE;
    -- Nested CASE, as in the check script: SQL does not fix the order in which AND evaluates, CASE does (no element
    -- is taken from what is not an array, no time is read from what has not its form).
    SELECT count(*) INTO refused FROM (
      SELECT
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
      FROM ch_tokens t) judged
    WHERE NOT (name_ok AND scopes_ok AND created_ok AND hash_ok AND NOT right_text);
    IF refused>0 THEN
      RAISE EXCEPTION 'ch_tokens holds % tokens that cannot be moved to the shared account tables', refused USING ERRCODE='CH035';
    END IF;
    INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked,scopes,managed)
    SELECT t.id::text,t.owner,t.hash,t.info->>'name',
      regexp_replace(t.info->>'createdAt', '(\.[0-9]{6})[0-9]+', '\1')::timestamptz,t.revoked,
      ARRAY(SELECT e.scope FROM jsonb_array_elements_text(t.info->'scopes') WITH ORDINALITY AS e(scope,n) ORDER BY e.n)
        || CASE WHEN t.operate_jobs THEN ARRAY['OperateJobs'] ELSE ARRAY[]::text[] END,
      t.static_config
    FROM ch_tokens t
    ON CONFLICT DO NOTHING;
    DROP TABLE ch_tokens;
    under := NULL;
  END IF;
  IF under IS NULL THEN
    CREATE VIEW ch_tokens AS SELECT 'moved to ponygirls_account_tokens by migration 035; before an older '
      || 'release starts, run chronicle/scripts/down-035-shared-tokens.sql'::text AS moved;
  ELSIF under<>'v' THEN
    RAISE EXCEPTION 'ch_tokens is neither the table of an earlier release nor the view that migration 035 leaves under its name';
  END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(35) ON CONFLICT DO NOTHING;
