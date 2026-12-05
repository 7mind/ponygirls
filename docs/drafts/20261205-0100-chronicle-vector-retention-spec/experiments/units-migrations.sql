-- What the migrations of E1.R9 and E2.R1 execute, as the specification gives them (they take the next free numbers
-- when their units land). At a later start the first asks for SHARE on ch_index_checkpoints and the second, guarded
-- by the catalog, for no lock.
CREATE INDEX IF NOT EXISTS ch_index_checkpoints_embedding ON ch_index_checkpoints(job_id,run_id,window_ordinal,part) WHERE stage='Embedding';
DO $$ BEGIN IF EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid='ch_chunks'::regclass AND attname='embedding' AND attnotnull) THEN
  ALTER TABLE ch_chunks ALTER COLUMN embedding DROP NOT NULL; END IF; END $$;
