-- Published fills have their own port proof and have never owned a staged generation or job.
DO $$
BEGIN
IF NOT EXISTS (SELECT 1 FROM ch_schema_migrations WHERE version=63) THEN
ALTER TABLE ch_pieces_preparation
  ADD COLUMN binding_kind text NOT NULL DEFAULT 'claimed',
  ALTER COLUMN job_id DROP NOT NULL,
  ALTER COLUMN run_id DROP NOT NULL,
  ALTER COLUMN fence DROP NOT NULL,
  ALTER COLUMN staged_identity DROP NOT NULL,
  ADD CHECK (
    (binding_kind='claimed' AND job_id IS NOT NULL AND run_id IS NOT NULL AND fence IS NOT NULL AND staged_identity IS NOT NULL)
    OR (binding_kind='published-fill' AND job_id IS NULL AND run_id IS NULL AND fence IS NULL AND staged_identity IS NULL
      AND legacy_head IS NOT NULL AND legacy_head=candidate AND carry_parent_pin IS NULL
      AND expected_version IS NULL AND expected_pin IS NULL AND expected_metadata IS NULL
      AND (state<>'not-indexable' OR (reason<>'profile' AND (reason='piece')=(incarnation IS NOT NULL)
        AND description_request IS NULL AND stage_token IS NULL))
      AND detached_epoch IS NULL AND detached_version IS NULL AND detached_pin IS NULL));
END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(63) ON CONFLICT DO NOTHING;
