-- The lifecycle records this migration's file-derived marker in this same transaction.
CREATE TABLE ch_transfer_control (
  singleton boolean PRIMARY KEY CHECK (singleton),
  archive uuid NOT NULL,
  phase text NOT NULL CHECK (phase IN ('Active','Frozen','Cancelling','Retired')),
  witness jsonb,
  CHECK ((phase = 'Active') = (witness IS NULL))
);
INSERT INTO ch_transfer_control (singleton, archive, phase) VALUES (true, pg_catalog.gen_random_uuid(), 'Active');

CREATE TABLE ch_transfer_cancellations (
  freeze_id uuid PRIMARY KEY,
  receipt jsonb NOT NULL
);

-- Do not read the control table here: a pre-freeze snapshot must refuse too.
CREATE FUNCTION ch_transfer_reject_write() RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
  RAISE EXCEPTION USING ERRCODE = 'CHTF1', MESSAGE = 'Chronicle source is fenced for transfer';
END;
$$;
