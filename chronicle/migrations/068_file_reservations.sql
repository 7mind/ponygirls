-- The archive and the gate use different transactions. A reservation must be able to commit before the
-- archive's source, generation and tail exist: do not add foreign keys to those rows on the unnamed form.
-- Startup holds its existing lock, and applies this only when the marker is missing. A ledger-only loss
-- must not rerun the shape conversion over already installed constraints or touch any rows.
DO $$ BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conrelid='ch_file_objects'::regclass AND conname='ch_file_objects_form') THEN
    ALTER TABLE ch_file_objects
      ADD COLUMN reservation_binding bytea,
      ADD COLUMN reservation_source uuid,
      ADD COLUMN reservation_scope text,
      ADD COLUMN reservation_owner uuid,
      ADD COLUMN reservation_file integer,
      ADD COLUMN first_observed_at timestamptz;
    -- Keep the old FK, unique seek key, PK, and checks. The former NOT NULL constraints on the extent
    -- columns now apply only to the named form; their names continue to identify violations.
    ALTER TABLE ch_file_objects
      ALTER COLUMN tail DROP NOT NULL,
      ALTER COLUMN start_offset DROP NOT NULL,
      ALTER COLUMN length DROP NOT NULL,
      ALTER COLUMN sha256 DROP NOT NULL,
      ALTER COLUMN proof DROP NOT NULL,
      ALTER COLUMN seal DROP NOT NULL,
      ADD CONSTRAINT ch_file_objects_tail_not_null CHECK(tail IS NOT NULL OR reservation_binding IS NOT NULL),
      ADD CONSTRAINT ch_file_objects_start_offset_not_null CHECK((tail IS NULL) = (start_offset IS NULL)),
      ADD CONSTRAINT ch_file_objects_length_not_null CHECK((tail IS NULL) = (length IS NULL)),
      ADD CONSTRAINT ch_file_objects_sha256_not_null CHECK((tail IS NULL) = (sha256 IS NULL)),
      ADD CONSTRAINT ch_file_objects_proof_not_null CHECK((tail IS NULL) = (proof IS NULL)),
      ADD CONSTRAINT ch_file_objects_seal_not_null CHECK((tail IS NULL) = (seal IS NULL)),
      ADD CONSTRAINT ch_file_objects_form CHECK(CASE WHEN tail IS NOT NULL THEN
        reservation_binding IS NULL AND reservation_source IS NULL AND reservation_scope IS NULL AND
        reservation_owner IS NULL AND reservation_file IS NULL AND first_observed_at IS NULL
      ELSE
        reservation_binding IS NOT NULL AND octet_length(reservation_binding)=52 AND
        reservation_source IS NOT NULL AND reservation_scope IS NOT NULL AND
        reservation_scope IN ('Writer','Attempt','Epoch') AND reservation_owner IS NOT NULL AND
        reservation_file IS NOT NULL AND reservation_file>=0 AND
        CASE WHEN first_observed_at IS NULL THEN ticket IS NULL AND NOT erased
             WHEN ticket IS NULL THEN NOT erased ELSE true END
      END);
  END IF;
END $$;

-- Reserved, Observed and pending Ticketed. Named and Acknowledged are permanent ID fences, not work.
CREATE INDEX IF NOT EXISTS ch_file_objects_unnamed_actionable ON ch_file_objects(object_id)
  WHERE tail IS NULL AND NOT erased;
