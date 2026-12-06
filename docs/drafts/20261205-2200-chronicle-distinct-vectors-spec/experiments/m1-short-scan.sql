-- Unit SV0, measurement M1: the smallest reproduction of a short scan (the finding's s7-repro-short-scan.sql: 430 rows
-- of 768 dimensions, 330 of them one vector) in today's form and in the form `text`, built in one session from the
-- same rows in the same order. PostgreSQL 18.7, pgvector 0.8.7; any database of an owned cluster:
--   psql -X -v ON_ERROR_STOP=1 -f m1-short-scan.sql
-- Synthetic vectors only. A "text" here is a vector: the 330 rows of one vector are 330 pieces of one text. A vector
-- row is keyed by the owner and the text's key (the owner's answer Q475). The form `text` is built twice from the same
-- rows: with every piece of one owner (m1_*), and with each of the 330 pieces of another owner (m1x_*), which is the
-- case the form does not solve: one text held by more owners than a closed group needs.
CREATE EXTENSION IF NOT EXISTS vector;
DROP TABLE IF EXISTS repro, m1_pieces, m1x_pieces, m1_chunks, m1_vectors, m1x_vectors;
-- Today's form: the reproduction's table and index, letter for letter.
CREATE TABLE repro(id serial PRIMARY KEY, kind text NOT NULL, embedding vector NOT NULL);
CREATE INDEX repro_hnsw ON repro USING hnsw ((l2_normalize(embedding)::halfvec(768)) halfvec_cosine_ops) WHERE vector_dims(embedding)=768;
-- The form `text` (the specification's SV.R2): one row a text with its vector as 2-byte floats and the index over
-- them; one reference a piece. m1_chunks stands for ch_search_chunks.
CREATE TABLE m1_chunks(id integer PRIMARY KEY, kind text NOT NULL, session_id integer NOT NULL, ordinal integer NOT NULL);
CREATE TABLE m1_vectors(owner text NOT NULL, text_key bytea NOT NULL, embedding halfvec(768) NOT NULL, PRIMARY KEY(owner, text_key));
CREATE INDEX m1_vectors_hnsw ON m1_vectors USING hnsw (embedding halfvec_cosine_ops);
CREATE TABLE m1_pieces(chunk integer PRIMARY KEY REFERENCES m1_chunks(id) ON DELETE CASCADE, owner text NOT NULL, text_key bytea NOT NULL,
  FOREIGN KEY(owner, text_key) REFERENCES m1_vectors(owner, text_key));
CREATE INDEX m1_pieces_text ON m1_pieces(owner, text_key);
CREATE TABLE m1x_vectors(owner text NOT NULL, text_key bytea NOT NULL, embedding halfvec(768) NOT NULL, PRIMARY KEY(owner, text_key));
CREATE INDEX m1x_vectors_hnsw ON m1x_vectors USING hnsw (embedding halfvec_cosine_ops);
CREATE TABLE m1x_pieces(chunk integer PRIMARY KEY REFERENCES m1_chunks(id) ON DELETE CASCADE, owner text NOT NULL, text_key bytea NOT NULL,
  FOREIGN KEY(owner, text_key) REFERENCES m1x_vectors(owner, text_key));
CREATE INDEX m1x_pieces_text ON m1x_pieces(owner, text_key);
SELECT setseed(0.20261205);
-- The reproduction's rows: 100 of random directions and 330 that share one vector, in random order.
CREATE TEMP TABLE staged AS
  SELECT random() AS ord, 'random' AS kind, (SELECT array_agg(random_normal())::vector FROM generate_series(1, 768) WHERE g > 0) AS embedding FROM generate_series(1, 100) g
  UNION ALL
  SELECT random(), 'same', same.v FROM (SELECT array_agg(random_normal())::vector AS v FROM generate_series(1, 768)) same, generate_series(1, 330);
CREATE TEMP TABLE arrived AS SELECT (row_number() OVER (ORDER BY ord))::integer AS id, kind, embedding, sha256(convert_to(embedding::text,'UTF8')) AS text_key FROM staged;
-- One row after another, as publications add rows to an index that exists.
INSERT INTO repro(kind, embedding) SELECT kind, embedding FROM arrived ORDER BY id;
-- The same pieces in the same order: a text's vector is stored when its first piece arrives, and never again.
INSERT INTO m1_vectors(owner, text_key, embedding) SELECT 'o', text_key, embedding::halfvec(768) FROM (SELECT DISTINCT ON (text_key) id, text_key, embedding FROM arrived ORDER BY text_key, id) first ORDER BY id;
INSERT INTO m1_chunks(id, kind, session_id, ordinal) SELECT id, kind, id % 7, id FROM arrived ORDER BY id;
INSERT INTO m1_pieces(chunk, owner, text_key) SELECT id, 'o', text_key FROM arrived ORDER BY id;
-- The same pieces, each piece of the shared text of an owner of its own: 330 vector rows of one value.
INSERT INTO m1x_vectors(owner, text_key, embedding) SELECT CASE kind WHEN 'same' THEN 'o' || id ELSE 'o' END, text_key, embedding::halfvec(768) FROM arrived ORDER BY id;
INSERT INTO m1x_pieces(chunk, owner, text_key) SELECT id, CASE kind WHEN 'same' THEN 'o' || id ELSE 'o' END, text_key FROM arrived ORDER BY id;
ANALYZE repro; ANALYZE m1_vectors; ANALYZE m1_chunks; ANALYZE m1_pieces; ANALYZE m1x_vectors; ANALYZE m1x_pieces;
\echo 'pieces by kind with their distinct vectors, and the texts stored'
SELECT kind, count(*) AS pieces, count(DISTINCT text_key) AS distinct_vectors FROM arrived GROUP BY kind ORDER BY kind;
SELECT (SELECT count(*) FROM m1_vectors) AS vectors_stored_of_one_owner, (SELECT count(*) FROM m1x_vectors) AS vectors_stored_of_331_owners;
SELECT embedding::text AS q FROM repro WHERE kind = 'same' LIMIT 1 \gset
\set today 'SELECT kind FROM repro WHERE vector_dims(embedding)=768 ORDER BY l2_normalize(embedding)::halfvec(768) <=> l2_normalize(' :'q' '::vector)::halfvec(768) LIMIT 4000'
\set text 'SELECT ch.kind FROM m1_vectors v CROSS JOIN LATERAL (SELECT ch.* FROM m1_pieces r JOIN m1_chunks ch ON ch.id = r.chunk WHERE r.owner = v.owner AND r.text_key = v.text_key ORDER BY ch.session_id, ch.ordinal, ch.id OFFSET 0) ch ORDER BY v.embedding <=> ' :'q' '::halfvec(768) LIMIT 4000'
\set owners 'SELECT ch.kind FROM m1x_vectors v CROSS JOIN LATERAL (SELECT ch.* FROM m1x_pieces r JOIN m1_chunks ch ON ch.id = r.chunk WHERE r.owner = v.owner AND r.text_key = v.text_key ORDER BY ch.session_id, ch.ordinal, ch.id OFFSET 0) ch ORDER BY v.embedding <=> ' :'q' '::halfvec(768) LIMIT 4000'
BEGIN;
SET LOCAL hnsw.iterative_scan = strict_order;
SET LOCAL hnsw.ef_search = :ef;
SET LOCAL hnsw.max_scan_tuples = 200000;
SET LOCAL hnsw.scan_mem_multiplier = 4;
SET LOCAL enable_seqscan = off;  -- as the reproduction: on tables this small the planner is asked for the index scan
\echo 'plan, today''s form:'
EXPLAIN (COSTS OFF) :today \g |grep -v 'Key:\|Cond:\|Order By' | grep -o 'Limit\|Nested Loop\|Hash Join\|Merge Join\|Subquery Scan\|Incremental Sort\|Sort\|Bitmap Heap Scan on [a-z0-9_]*\|Bitmap Index Scan on [a-z0-9_]*\|Index Only Scan using [a-z0-9_]* on [a-z0-9_]*\|Index Scan using [a-z0-9_]* on [a-z0-9_]*\|Seq Scan on [a-z0-9_]*'
\echo 'today''s form, asked for 4000 rows at the shared vector: rows returned, by kind (430 pieces exist)'
SELECT kind, count(*) AS rows_returned FROM (:today) scan GROUP BY kind ORDER BY kind;
\echo 'plan, the form text (statement 4a):'
EXPLAIN (COSTS OFF) :text \g |grep -v 'Key:\|Cond:\|Order By' | grep -o 'Limit\|Nested Loop\|Hash Join\|Merge Join\|Subquery Scan\|Incremental Sort\|Sort\|Bitmap Heap Scan on [a-z0-9_]*\|Bitmap Index Scan on [a-z0-9_]*\|Index Only Scan using [a-z0-9_]* on [a-z0-9_]*\|Index Scan using [a-z0-9_]* on [a-z0-9_]*\|Seq Scan on [a-z0-9_]*'
\echo 'the form text, asked for 4000 rows at the shared vector: rows returned, by kind (430 pieces exist)'
SELECT kind, count(*) AS rows_returned FROM (:text) scan GROUP BY kind ORDER BY kind;
\echo 'the form text with the shared text of 330 owners, asked for 4000 rows at the shared vector: rows returned, by kind (430 pieces exist)'
SELECT kind, count(*) AS rows_returned FROM (:owners) scan GROUP BY kind ORDER BY kind;
COMMIT;
