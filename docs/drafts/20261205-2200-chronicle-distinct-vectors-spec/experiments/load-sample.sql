-- Unit SV0: the benchmark's load files (the team's private data) into the unit's own cluster. Prints counts only.
--   psql -v pieces_copy=/absolute/pieces.copy -v queries_copy=/absolute/queries.copy -v reference_copy=/absolute/reference.copy -f load-sample.sql
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_prewarm;
BEGIN;
CREATE TABLE pieces(id bigint, session integer, embedding vector(768)) WITH (parallel_workers = 4);
CREATE TABLE queries(qid integer, embedding vector(768));
CREATE TABLE reference(qid integer, id bigint);
COPY pieces FROM :'pieces_copy' (FORMAT binary);
COPY queries FROM :'queries_copy' (FORMAT binary);
COPY reference FROM :'reference_copy' (FORMAT binary);
COMMIT;
CREATE INDEX reference_qid ON reference(qid);
SELECT count(*) AS pieces, count(DISTINCT session) AS sessions FROM pieces;
SELECT count(*) AS queries FROM queries;
SELECT count(*) AS reference_rows, count(DISTINCT qid) AS queries_with_a_reference FROM reference;
