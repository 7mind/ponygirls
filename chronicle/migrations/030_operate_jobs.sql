-- Job operations for tokens (R-f): `operate_jobs` is the account-plane scope OperateJobs of a token (never part of the
-- typed TokenInfo; every existing token keeps false), `token` the token that executed a mutation first (NULL: a browser
-- session or an earlier release; no foreign key, configured tokens can be deleted). Runs at every start; idempotent;
-- metadata only. An earlier release ignores both columns.
-- The tokens moved to the shared account table (migration 035), whose rows carry the right as the scope `OperateJobs`:
-- a database of this release has no table ch_tokens, only the view that 035 leaves under the name. `operate_jobs` is
-- added only while ch_tokens is a table, that is on a database of a release before 035, so that the move finds the
-- column it reads; the view is left alone. `ch_mutations.token` is as before: it keeps naming a token by its id.
DO $$
BEGIN
  IF EXISTS(SELECT 1 FROM pg_class c WHERE c.relname='ch_tokens' AND c.relnamespace=current_schema()::regnamespace AND c.relkind='r') THEN
    ALTER TABLE ch_tokens ADD COLUMN IF NOT EXISTS operate_jobs boolean NOT NULL DEFAULT false;
  END IF;
END;
$$;
ALTER TABLE ch_mutations ADD COLUMN IF NOT EXISTS token uuid;
