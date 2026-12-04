-- A token that configuration manages is marked in its row (ch_tokens.static_config). The tokens moved to the shared
-- account table (migration 035), whose rows carry the mark as `managed`: a database of this release has no table
-- ch_tokens, only the view that 035 leaves under the name. The column is added only while ch_tokens is a table, that is
-- on a database of a release before 035, so that the move finds the column it reads; the view is left alone
-- (`ADD COLUMN IF NOT EXISTS` would fail on it: it asks whether the column exists, not whether the name is a table).
DO $$
BEGIN
  IF EXISTS(SELECT 1 FROM pg_class c WHERE c.relname='ch_tokens' AND c.relnamespace=current_schema()::regnamespace AND c.relkind='r') THEN
    ALTER TABLE ch_tokens ADD COLUMN IF NOT EXISTS static_config boolean NOT NULL DEFAULT false;
  END IF;
END;
$$;
