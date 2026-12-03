-- The browser sessions move to the shared account library's table, ponygirls_account_sessions (the design
-- docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, 4.1 and 4.2). Runs at every start, inside the
-- first phase's one transaction, after the library's initialiser made its tables; every step can run again.
--
-- 1. Chronicle's triggers on the library's table, which exist in Chronicle's database only. A removed session, a
--    session whose digest, owner or password identity changes, an end that is set, moved earlier or changed after it
--    passed, and a TRUNCATE advance the security epoch in the transaction that does it, whoever does it (the
--    library's code, an operator's SQL). Each is created only when the catalog does not have it, so that a later start
--    takes no lock on the table for them.
-- 2. The move. What is under the name ch_sessions decides:
--      nothing (a new database): only the view of step 3 is left;
--      the view: the move has run, nothing to do;
--      a table and no ledger row 34: its rows are moved;
--      a table although ledger row 34 is there: an earlier release served on this database after the move, which the
--        view forbids and only a view removed by hand allows. No revocation of that release reached the sessions the
--        library holds, so every one of them is ended first, each through its trigger; then the table's rows are
--        moved. A session made in between is carried, every cookie from before the first move is refused.
--    A row is carried with its hash as the digest, its owner, its end and, as its password identity, the SHA-256 of
--    the credential its owner has in ch_users at this moment, before this start's installation writes the
--    declaration: the credential the session is valid under (every change of a credential deleted the owner's
--    sessions in its transaction). The library gives the session an id. Not carried: a session past its end and one of
--    a disabled owner (a start deletes both), and a row whose hash is not 64 lower-case hexadecimal digits (no cookie
--    can match it). The move refuses nothing.
-- 3. The table is dropped, its triggers and its foreign key with it, and a view is left under its name. The view has
--    none of the table's columns and can carry no row trigger: every statement of an earlier release that names
--    ch_sessions fails, and an earlier release cannot start on this database until
--    chronicle/scripts/down-034-shared-sessions.sql has run. Then the ledger row.
-- Applying it for the first time is an offline step (docs/operations.md): LOCK TABLE waits, under the start's lock
-- timeout, for every transaction that uses ch_sessions, and the earlier release must not serve beside this one.
DO $$
DECLARE
  -- In the schema where this start makes its relations, as an earlier release's CREATE TABLE IF NOT EXISTS looked.
  under text := (SELECT c.relkind::text FROM pg_class c WHERE c.relname='ch_sessions' AND c.relnamespace=current_schema()::regnamespace);
  moved_before boolean := EXISTS(SELECT 1 FROM ch_schema_migrations WHERE version=34);
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_trigger WHERE tgrelid='ponygirls_account_sessions'::regclass AND tgname='ch_security_sessions' AND NOT tgisinternal) THEN
    CREATE TRIGGER ch_security_sessions AFTER DELETE ON ponygirls_account_sessions
      FOR EACH ROW EXECUTE FUNCTION ch_advance_security_epoch();
  END IF;
  IF NOT EXISTS(SELECT 1 FROM pg_trigger WHERE tgrelid='ponygirls_account_sessions'::regclass AND tgname='ch_security_session_update' AND NOT tgisinternal) THEN
    CREATE TRIGGER ch_security_session_update AFTER UPDATE ON ponygirls_account_sessions FOR EACH ROW WHEN (
      OLD IS DISTINCT FROM NEW AND (
        OLD.digest IS DISTINCT FROM NEW.digest OR
        OLD.owner IS DISTINCT FROM NEW.owner OR
        OLD.password_identity IS DISTINCT FROM NEW.password_identity OR
        (OLD.expires_at IS NULL AND NEW.expires_at IS NOT NULL) OR
        (OLD.expires_at IS NOT NULL AND (
          OLD.expires_at<=clock_timestamp() OR
          (NEW.expires_at IS NOT NULL AND NEW.expires_at<OLD.expires_at)
        ))
      )
    ) EXECUTE FUNCTION ch_advance_security_epoch();
  END IF;
  IF NOT EXISTS(SELECT 1 FROM pg_trigger WHERE tgrelid='ponygirls_account_sessions'::regclass AND tgname='ch_security_truncate' AND NOT tgisinternal) THEN
    CREATE TRIGGER ch_security_truncate AFTER TRUNCATE ON ponygirls_account_sessions
      FOR EACH STATEMENT EXECUTE FUNCTION ch_advance_security_epoch();
  END IF;

  IF under='r' THEN
    LOCK TABLE ch_sessions IN ACCESS EXCLUSIVE MODE;
    IF moved_before THEN
      DELETE FROM ponygirls_account_sessions;
    END IF;
    INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity,expires_at)
    SELECT 'session-' || gen_random_uuid(),s.owner,s.hash,encode(sha256(convert_to(u.credential,'UTF8')),'hex'),s.expires
    FROM ch_sessions s JOIN ch_users u ON u.id=s.owner
    WHERE u.enabled AND s.hash ~ '^[0-9a-f]{64}$' AND (s.expires IS NULL OR s.expires>clock_timestamp())
    ON CONFLICT (digest) DO NOTHING;
    DROP TABLE ch_sessions;
    under := NULL;
  END IF;
  IF under IS NULL THEN
    CREATE VIEW ch_sessions AS SELECT 'moved to ponygirls_account_sessions by migration 034; before an older '
      || 'release starts, run chronicle/scripts/down-034-shared-sessions.sql'::text AS moved;
  ELSIF under<>'v' THEN
    RAISE EXCEPTION 'ch_sessions is neither the table of an earlier release nor the view that migration 034 leaves under its name';
  END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(34) ON CONFLICT DO NOTHING;
