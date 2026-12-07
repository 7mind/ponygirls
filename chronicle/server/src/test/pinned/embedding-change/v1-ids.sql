-- The statement that made v1-ids.json, once (unit U7c, 2026-12-06; the count's specification, CC.R18): the ids of
-- model identity v1 for invented values, by an implementation apart from chronicle/scripts/embedding-profile-ids.py.
-- The two functions are those of the retirement's SQL at the tag legacy-retirement-tooling
-- (scripts/one-off/legacy-retirement/sql/chronicle/30-identity.sql:24-40), character for character; the two ids are
-- the expressions of its checks of a v1 embedding space (:81) and of a v1 profile (:114), over the descriptors that
-- a registry of that time held for these values. Run with psql on PostgreSQL 18; it reads no table. No tool makes
-- the vector again: EmbeddingProfileIdsTest reads v1-ids.json and compares.
-- circe `noSpaces` of arrays of scalars and arrays; objects are not reproducible (jsonb reorders keys) and yield NULL.
CREATE FUNCTION pg_temp.lr_nospaces(v jsonb) RETURNS text LANGUAGE plpgsql IMMUTABLE AS $f$
DECLARE parts text[] := '{}'; e jsonb; piece text;
BEGIN
  IF jsonb_typeof(v) = 'array' THEN
    FOR e IN SELECT x.e FROM jsonb_array_elements(v) WITH ORDINALITY x(e, o) ORDER BY x.o LOOP
      piece := pg_temp.lr_nospaces(e);
      IF piece IS NULL THEN RETURN NULL; END IF;
      parts := parts || piece;
    END LOOP;
    RETURN '[' || array_to_string(parts, ',') || ']';
  ELSIF jsonb_typeof(v) = 'object' THEN
    RETURN NULL;
  END IF;
  RETURN v::text;
END $f$;
CREATE FUNCTION pg_temp.lr_sha256(v text) RETURNS text LANGUAGE sql IMMUTABLE AS $f$ SELECT encode(sha256(convert_to(v, 'UTF8')), 'hex') $f$;
WITH endpoints AS (
  SELECT pg_temp.lr_sha256('https://embeddings.invalid/v1/embeddings') AS embedding,
         pg_temp.lr_sha256('https://annotations.invalid/v1/chat/completions') AS annotation),
s1 AS (
  SELECT jsonb_build_array('embedding-space-v1', embedding, 'embedding-model-one', 'embedding-revision-one', 1536, true,
                           'query: ', 'passage: ', 'cosine') AS descriptor FROM endpoints),
space AS (
  SELECT pg_temp.lr_sha256(pg_temp.lr_nospaces(s1.descriptor)) AS id FROM s1),
p AS (
  SELECT jsonb_build_array('index-profile-descriptor-v1',
           jsonb_build_array(annotation, 'annotation-model-two', 'annotation-revision-two', 'strict-json-schema:responseTokens2048', '65536'),
           'problem-context-coverage-v1:invented-passage-identity') AS descriptor FROM endpoints)
SELECT json_build_object(
  'embeddingEndpointHash', endpoints.embedding,
  'v1Space', space.id,
  'v1Profile', pg_temp.lr_sha256(pg_temp.lr_nospaces(jsonb_build_array('context-aware-problems-profile-v1', space.id, p.descriptor))))
FROM endpoints, space, p;
