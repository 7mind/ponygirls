-- Dispatch only: true for embedding, false for annotation, NULL for an unrouted job (including existing rows).
-- An annotation job can offer a range of committed decisions to a separate embedding lease. The checkpoints,
-- not these high-water marks, remain authoritative. With no token, prefix_until is an optional cooldown.
ALTER TABLE ch_jobs ADD COLUMN IF NOT EXISTS embedding_lane boolean,
  ADD COLUMN IF NOT EXISTS prefix_first integer,
  ADD COLUMN IF NOT EXISTS prefix_ready integer,
  ADD COLUMN IF NOT EXISTS prefix_completed integer,
  ADD COLUMN IF NOT EXISTS prefix_target_epoch bigint,
  ADD COLUMN IF NOT EXISTS prefix_producer_fence bigint,
  ADD COLUMN IF NOT EXISTS prefix_token uuid,
  ADD COLUMN IF NOT EXISTS prefix_lease_ready integer,
  ADD COLUMN IF NOT EXISTS prefix_security_epoch bigint,
  ADD COLUMN IF NOT EXISTS prefix_until timestamptz;
DO $$ BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='ch_jobs'::regclass AND conname='ch_jobs_prefix_bounds') THEN
    ALTER TABLE ch_jobs ADD CONSTRAINT ch_jobs_prefix_bounds CHECK (
      (prefix_first,prefix_ready,prefix_completed,prefix_target_epoch,prefix_producer_fence,prefix_token,prefix_lease_ready,prefix_security_epoch,prefix_until) IS NULL
      OR (embedding_lane IS FALSE AND state IN('Queued','Running')
        AND (prefix_first,prefix_ready,prefix_completed,prefix_target_epoch,prefix_producer_fence) IS NOT NULL
        AND (state<>'Running' OR prefix_producer_fence=fence)
        AND prefix_target_epoch>=0 AND prefix_first>=0 AND prefix_first<prefix_ready
        AND prefix_completed BETWEEN prefix_first AND prefix_ready
        AND ((prefix_token,prefix_lease_ready,prefix_security_epoch) IS NULL OR (
          (prefix_token,prefix_lease_ready,prefix_security_epoch,prefix_until) IS NOT NULL
          AND prefix_security_epoch>=0 AND prefix_completed<prefix_lease_ready AND prefix_lease_ready<=prefix_ready)))
    );
  END IF;
END $$;
CREATE INDEX IF NOT EXISTS ch_jobs_prefix_ready ON ch_jobs(id)
  WHERE embedding_lane=false AND state IN('Queued','Running') AND prefix_completed<prefix_ready;

-- All retry paths advance the retry epoch or replace the run. Rebuilds and retargets can replace a run
-- in place (ON CONFLICT DO UPDATE). Cover those writes even from a release that does not know the hint.
-- Only a dedicated annotation worker advances the producer fence on a take. A combined worker (including
-- an older binary) can write the same parts as the consumer, so that take must invalidate the offer.
CREATE OR REPLACE FUNCTION ch_clear_index_lane() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.run_id IS DISTINCT FROM NEW.run_id OR OLD.annotation_retry_epoch IS DISTINCT FROM NEW.annotation_retry_epoch THEN
    NEW.embedding_lane := NULL;
  END IF;
  IF NEW.embedding_lane IS NOT FALSE OR OLD.indexing_epoch IS DISTINCT FROM NEW.indexing_epoch
      OR NEW.state NOT IN('Queued','Running')
      OR (NEW.state='Running' AND NEW.prefix_producer_fence IS DISTINCT FROM NEW.fence) THEN
    NEW.prefix_first := NULL;
    NEW.prefix_ready := NULL;
    NEW.prefix_completed := NULL;
    NEW.prefix_target_epoch := NULL;
    NEW.prefix_producer_fence := NULL;
    NEW.prefix_token := NULL;
    NEW.prefix_lease_ready := NULL;
    NEW.prefix_security_epoch := NULL;
    NEW.prefix_until := NULL;
  END IF;
  RETURN NEW;
END;
$$;
CREATE OR REPLACE TRIGGER ch_clear_index_lane BEFORE UPDATE OF run_id,annotation_retry_epoch,indexing_epoch,embedding_lane,state ON ch_jobs
  FOR EACH ROW WHEN (OLD.embedding_lane IS NOT NULL) EXECUTE FUNCTION ch_clear_index_lane();
