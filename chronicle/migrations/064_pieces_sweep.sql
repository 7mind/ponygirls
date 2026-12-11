CREATE INDEX IF NOT EXISTS ch_pieces_preparation_open
  ON ch_pieces_preparation(session_id,candidate,attempt)
  WHERE installed_pin IS NULL AND remaining_epoch IS NULL AND state<>'abandoned';
CREATE INDEX IF NOT EXISTS ch_pieces_preparation_visible
  ON ch_pieces_preparation(session_id,candidate,attempt) WHERE state<>'abandoned';
CREATE INDEX IF NOT EXISTS ch_pieces_preparation_replacement
  ON ch_pieces_preparation(session_id,candidate,binding_kind,version,incarnation,attempt DESC) WHERE stage_token IS NOT NULL;
INSERT INTO ch_schema_migrations VALUES(64) ON CONFLICT DO NOTHING;
