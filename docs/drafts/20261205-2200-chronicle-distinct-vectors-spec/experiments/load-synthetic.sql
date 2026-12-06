-- Unit SV0: a small synthetic stand-in for the sample's load, for dry runs of measure.py (seconds; no private data).
-- 3,270 pieces of 768 dimensions in 60 sessions, 2,241 distinct vectors: one in 401 pieces, one in 330, 100 in 4
-- each; 40 vectors within a cosine distance of 1e-5 of the one in 330 pieces (a group of near texts); one vector
-- that is twice another (two texts of one index value). 41 queries, the last two at the vectors in 401 and in 330 pieces, and
-- for each its 50 nearest pieces by exact search (the benchmark's reference).
CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE pieces(id bigint, session integer, embedding vector(768));
CREATE TABLE queries(qid integer, embedding vector(768));
SELECT setseed(0.42);
CREATE TEMP TABLE base AS SELECT g AS b, (SELECT array_agg(random_normal())::vector FROM generate_series(1,768) WHERE g>0) AS e FROM generate_series(1,2200) g;
INSERT INTO pieces SELECT row_number() OVER (ORDER BY random()), floor(random()*60)::integer, e FROM (
  SELECT e FROM base UNION ALL SELECT e FROM base, generate_series(1,400) WHERE b=1 UNION ALL SELECT e FROM base, generate_series(1,3) WHERE b BETWEEN 2 AND 101
  UNION ALL SELECT e FROM base, generate_series(1,329) WHERE b=102
  UNION ALL SELECT e + (SELECT array_agg(random_normal()*0.001)::vector FROM generate_series(1,768) WHERE g>0) FROM base, generate_series(1,40) g WHERE b=102
  UNION ALL SELECT e + e FROM base WHERE b=103) x;
INSERT INTO queries SELECT g-1, (SELECT array_agg(random_normal())::vector FROM generate_series(1,768) WHERE g>0) FROM generate_series(1,39) g;
INSERT INTO queries SELECT 39, e FROM base WHERE b=1;
INSERT INTO queries SELECT 40, e FROM base WHERE b=102;
-- The benchmark's reference: for each query its 50 nearest pieces by exact cosine.
CREATE TABLE reference(qid integer, id bigint);
INSERT INTO reference SELECT q.qid, n.id FROM queries q CROSS JOIN LATERAL (SELECT p.id FROM pieces p ORDER BY p.embedding <=> q.embedding, p.id LIMIT 50) n;
CREATE INDEX reference_qid ON reference(qid);
