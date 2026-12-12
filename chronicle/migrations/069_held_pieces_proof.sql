-- One replaceable, payload-free checkpoint per source. Registered once under the lifecycle's marker.
-- No foreign key: a page never needs the ingest or switch's source row lock. Birth and generation are
-- authenticated on every use. The primary key bounds histories, including through target recreation.
CREATE TABLE IF NOT EXISTS ch_held_pieces_proof (
  session_id uuid PRIMARY KEY,
  attempt uuid NOT NULL,
  sequence bigint NOT NULL CHECK (sequence>=0),
  phase text NOT NULL,
  generation uuid NOT NULL,
  basis text NOT NULL,
  interval_seek bigint NOT NULL,
  slot integer NOT NULL CHECK (slot>=0),
  chain text NOT NULL,
  pairs integer NOT NULL CHECK (pairs>=0),
  pair_chain text NOT NULL,
  tag_locator text NOT NULL,
  fixed integer NOT NULL CHECK (fixed>=0),
  sealed boolean NOT NULL,
  omission text,
  CHECK (NOT sealed OR (phase='Seal' AND omission IS NULL))
);
