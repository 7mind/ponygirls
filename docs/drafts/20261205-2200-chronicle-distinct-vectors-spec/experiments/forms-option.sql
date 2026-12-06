-- Unit SV0, an option that the specification does not take (its section 11): the reference carries its piece's
-- session, in an index after the owner and the key, so that the predicate of a leg is decided from the references'
-- index and the search row is read for the pieces that pass. `tp5` is `tp` with that column; measure.py's form `text5`.
CREATE TABLE tp5 AS SELECT r.chunk, r.owner, r.text_key, c.session FROM tp r JOIN chunks c ON c.id = r.chunk;
CREATE INDEX tp5_text ON tp5(owner, text_key, session, chunk);
VACUUM (FREEZE, ANALYZE) tp5;
SELECT count(*) AS references_with_their_session FROM tp5;
