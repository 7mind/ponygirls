-- A notice is a hint, not authority. No source FK: the bounded upgrade seed must not lock source rows.
-- A missing source has no journal rows (the journal's FK), so maintenance simply acknowledges that notice.
CREATE TABLE ch_pieces_prune (
  session_id uuid NOT NULL,
  specific boolean NOT NULL,
  candidate uuid NOT NULL,
  PRIMARY KEY(session_id,specific,candidate),
  CHECK(specific OR candidate=session_id)
);

CREATE INDEX ch_pieces_preparation_prunable ON ch_pieces_preparation(session_id,candidate,attempt)
  WHERE installed_pin IS NOT NULL OR remaining_epoch IS NOT NULL
    OR (state='abandoned' AND stage_token IS NULL AND description_request IS NULL);

CREATE FUNCTION ch_pieces_prune_notice() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.tombstone AND NOT OLD.tombstone THEN
    INSERT INTO ch_pieces_prune VALUES(NEW.id,false,NEW.id) ON CONFLICT DO NOTHING;
  ELSIF NOT NEW.tombstone AND OLD.published IS NOT NULL AND NEW.published IS DISTINCT FROM OLD.published THEN
    INSERT INTO ch_pieces_prune VALUES(NEW.id,true,OLD.published) ON CONFLICT DO NOTHING;
  END IF;
  RETURN NULL;
END
$$;
CREATE TRIGGER ch_pieces_prune_notice AFTER UPDATE OF published,tombstone ON ch_sources
  FOR EACH ROW EXECUTE FUNCTION ch_pieces_prune_notice();

-- Capture a bound, not a history. Maintenance advances the persisted seek and commits its notices in the same
-- page. The trigger takes over for changes on either side of that cursor as soon as this migration commits.
CREATE TABLE ch_pieces_prune_seed (
  only_row boolean PRIMARY KEY DEFAULT true CHECK(only_row),
  high_session uuid NOT NULL,
  high_candidate uuid NOT NULL,
  high_attempt integer NOT NULL,
  after_session uuid,
  after_candidate uuid,
  after_attempt integer
);
INSERT INTO ch_pieces_prune_seed(high_session,high_candidate,high_attempt)
  SELECT session_id,candidate,attempt FROM ch_pieces_preparation ORDER BY session_id DESC,candidate DESC,attempt DESC LIMIT 1;
