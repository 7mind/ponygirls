-- Unit SV0, measurements M2 to M7: both forms over one loaded table pieces(id, session, embedding vector(768)).
-- Today's form: `pieces` stands for ch_search_chunks with its vector, under production's index definition
-- (PostgresLifecycle.scala:218). The form `text` (the specification's SV.R2): `tv` is the vector table, keyed by the
-- owner and the text's key; `tp` the reference table; `chunks` stands for ch_search_chunks without a vector. The load
-- files hold vectors and no text, so a "text" is a distinct vector and its key the hash of the vector's bytes; and the
-- sample is of one owner (production reading 41), so every row has the one owner below. Prints counts only.
\set owner '''00000000-0000-4000-8000-000000000001'''
\timing on
CREATE UNIQUE INDEX pieces_id ON pieces(id);
CREATE UNIQUE INDEX queries_qid ON queries(qid);
CREATE INDEX pieces_hnsw ON pieces USING hnsw ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops) WHERE vector_dims(embedding)=768;
BEGIN;
CREATE TABLE tv(owner text NOT NULL, text_key bytea NOT NULL CHECK(octet_length(text_key)=32), embedding halfvec(768) NOT NULL CHECK(l2_norm(embedding)>0), PRIMARY KEY(owner, text_key));
INSERT INTO tv SELECT DISTINCT ON (k) :owner, k, e FROM (SELECT sha256(vector_send(embedding)) AS k, embedding::halfvec(768) AS e, id FROM pieces) p ORDER BY k, id;
COMMIT;
CREATE INDEX tv_hnsw ON tv USING hnsw (embedding halfvec_cosine_ops);
CREATE TABLE chunks(id bigint PRIMARY KEY, session integer NOT NULL, ordinal integer NOT NULL);
INSERT INTO chunks SELECT id, session, (row_number() OVER (PARTITION BY session ORDER BY id))::integer FROM pieces;
CREATE TABLE tp(chunk bigint PRIMARY KEY REFERENCES chunks(id) ON DELETE CASCADE, owner text NOT NULL, text_key bytea NOT NULL, FOREIGN KEY(owner, text_key) REFERENCES tv(owner, text_key));
INSERT INTO tp SELECT id, :owner, sha256(vector_send(embedding)) FROM pieces;
CREATE INDEX tp_text ON tp(owner, text_key);
-- The queue and its row trigger (SV.R18), for M5.
CREATE TABLE erasures(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, owner text NOT NULL, text_key bytea NOT NULL);
CREATE INDEX erasures_owner ON erasures(owner, id);
CREATE FUNCTION queue_erasure() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO erasures(owner, text_key) VALUES(OLD.owner, OLD.text_key); RETURN NULL; END; $$;
CREATE TRIGGER tp_removed AFTER DELETE ON tp FOR EACH ROW EXECUTE FUNCTION queue_erasure();
-- Visibility: three shares of the sessions, standing for the reader's authorization (a probe by key for each piece).
CREATE TABLE seen(share text NOT NULL, session integer NOT NULL, PRIMARY KEY(share, session));
INSERT INTO seen SELECT 'all', s FROM (SELECT DISTINCT session AS s FROM pieces) x;
INSERT INTO seen SELECT 'half', s FROM (SELECT DISTINCT session AS s FROM pieces) x WHERE s % 2 = 0;
INSERT INTO seen SELECT 'fiftieth', s FROM (SELECT DISTINCT session AS s FROM pieces) x WHERE s % 50 = 0;
\timing off
VACUUM (FREEZE, ANALYZE) pieces; VACUUM (FREEZE, ANALYZE) tv; VACUUM (FREEZE, ANALYZE) chunks; VACUUM (FREEZE, ANALYZE) tp; VACUUM (FREEZE, ANALYZE) seen; ANALYZE queries; ANALYZE reference;
SELECT (SELECT count(*) FROM pieces) AS pieces, (SELECT count(*) FROM tv) AS texts, (SELECT count(*) FROM tp) AS refs, (SELECT count(*) FROM queries) AS queries, (SELECT count(*) FROM reference) AS reference_rows;
SELECT share, count(*) AS sessions, (SELECT count(*) FROM pieces p WHERE p.session IN (SELECT session FROM seen s2 WHERE s2.share = s.share)) AS visible_pieces FROM seen s GROUP BY share ORDER BY share;
