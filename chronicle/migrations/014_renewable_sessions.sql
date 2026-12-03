-- This file made the trigger of a changed browser session on ch_sessions (a still-live cookie's lifetime extended
-- is no change of authority; liveness is judged at the row trigger). The sessions moved to the shared account table
-- (migration 034), which has the trigger now; a database of this release has no ch_sessions. The ledger row stays.
INSERT INTO ch_schema_migrations VALUES(14) ON CONFLICT DO NOTHING;
