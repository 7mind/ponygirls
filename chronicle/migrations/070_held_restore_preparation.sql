-- No foreign key on the publication: purge invalidates by incarnation, not by walking work history.
-- Only a caller-locked restore unit creates or replaces a checkpoint. The latest assigned token
-- remains addressable even when the collector has drained the abandoned stage.
CREATE TABLE IF NOT EXISTS ch_held_restore_preparation (
  session_id uuid NOT NULL,
  attempt uuid NOT NULL,
  ordinal bigint NOT NULL CHECK(ordinal>0),
  epoch bigint NOT NULL,
  version text NOT NULL,
  stage_id text,
  checkpoint jsonb NOT NULL,
  PRIMARY KEY (session_id,attempt)
);
CREATE UNIQUE INDEX IF NOT EXISTS ch_held_restore_current ON ch_held_restore_preparation(session_id,ordinal DESC);
CREATE UNIQUE INDEX IF NOT EXISTS ch_held_restore_anchor ON ch_held_restore_preparation(session_id,epoch,version) WHERE stage_id IS NOT NULL;
