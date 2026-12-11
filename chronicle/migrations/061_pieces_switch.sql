-- A receipt extends the exact terminal attempt, whose immutable binding is left intact.
DO $$
BEGIN
IF NOT EXISTS (SELECT 1 FROM ch_schema_migrations WHERE version=61) THEN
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
-- Earlier receipts always left an absent fence; preserve their meaning when upgrading.
IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='ch_pieces_preparation'::regclass AND attname='remaining_live' AND NOT attisdropped) THEN
ALTER TABLE ch_pieces_preparation
  ADD COLUMN remaining_live boolean NOT NULL DEFAULT false,
  ADD CHECK (NOT remaining_live OR (remaining_epoch IS NOT NULL AND detached_epoch IS NULL));
END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(61) ON CONFLICT DO NOTHING;
