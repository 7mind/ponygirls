-- This file let a browser session have no end (ch_sessions.expires nullable) and made the trigger of a changed
-- session accordingly: a cookie's refresh does not change authority; an end that is set or moved earlier, a changed
-- credential or owner, and a row changed after its end passed do. The sessions moved to the shared account table
-- (migration 034), which has that trigger now, with its condition; a database of this release has no ch_sessions, and
-- a table of a release before this file is moved as it is, each session with its end. The ledger row stays.
INSERT INTO ch_schema_migrations VALUES(20) ON CONFLICT DO NOTHING;
