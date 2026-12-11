-- A receipt extends the exact terminal attempt, whose immutable binding is left intact.
DO $$
BEGIN
IF NOT EXISTS (SELECT 1 FROM ch_schema_migrations WHERE version=46) THEN
ALTER TABLE ch_pieces_preparation
  ADD COLUMN installed_pin text,
  ADD COLUMN detached_epoch bigint,
  ADD COLUMN detached_version text,
  ADD COLUMN detached_pin text,
  ADD COLUMN remaining_epoch bigint,
  ADD CHECK (installed_pin IS NULL OR (state='sealed' AND incarnation IS NOT NULL AND version IS NOT NULL)),
  ADD CHECK (remaining_epoch IS NULL OR (state='not-indexable' AND remaining_epoch>=0)),
  ADD CHECK (detached_epoch IS NULL OR (detached_epoch>=0 AND remaining_epoch IS NOT NULL AND remaining_epoch=detached_epoch+1)),
  ADD CHECK ((detached_pin IS NULL)=(detached_version IS NULL) AND (detached_pin IS NULL OR detached_epoch IS NOT NULL));
END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(46) ON CONFLICT DO NOTHING;
