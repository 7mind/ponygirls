CREATE TABLE pony_retrieval_lex_rules(
  namespace text PRIMARY KEY, name text NOT NULL, revision integer NOT NULL, spec_sha256 text NOT NULL,
  build uuid NOT NULL DEFAULT gen_random_uuid(), UNIQUE(namespace,build));
ALTER TABLE pony_retrieval_head_chunks ALTER COLUMN document DROP NOT NULL;
ALTER TABLE pony_retrieval_chunks ALTER COLUMN document DROP NOT NULL;
ALTER TABLE pony_retrieval_parked_chunks ALTER COLUMN token_text DROP NOT NULL;

-- Do not populate shadow evidence from legacy bodies. NOT VALID admits existing rows, not new writes.
DO $$
DECLARE tab text;
BEGIN
  FOREACH tab IN ARRAY ARRAY['pony_retrieval_head_chunks','pony_retrieval_parked_chunks','pony_retrieval_chunks'] LOOP
    EXECUTE format('ALTER TABLE %I ADD COLUMN lex_build uuid, ADD COLUMN segments bytea[],
      ADD COLUMN terms bytea[], ADD COLUMN frequencies bigint[], ADD COLUMN lex_keys bytea[],
      ADD COLUMN plain_starts integer[], ADD COLUMN plain_places bigint[],
      ADD COLUMN parts_starts integer[], ADD COLUMN parts_places bigint[],
      ADD FOREIGN KEY(namespace,lex_build) REFERENCES pony_retrieval_lex_rules(namespace,build),
      ADD CHECK (lex_build IS NOT NULL AND segments IS NOT NULL AND terms IS NOT NULL AND frequencies IS NOT NULL
        AND lex_keys IS NOT NULL AND plain_starts IS NOT NULL AND plain_places IS NOT NULL
        AND parts_starts IS NOT NULL AND parts_places IS NOT NULL
        AND cardinality(terms)=cardinality(frequencies) AND cardinality(plain_starts)=cardinality(terms)+1
        AND cardinality(parts_starts)=cardinality(terms)+1 AND plain_starts[1]=1 AND parts_starts[1]=1
        AND plain_starts[cardinality(plain_starts)]=cardinality(plain_places)+1
        AND parts_starts[cardinality(parts_starts)]=cardinality(parts_places)+1) NOT VALID',tab);
  END LOOP;
END $$;
CREATE INDEX pony_retrieval_head_lex_keys ON pony_retrieval_head_chunks USING gin(lex_keys);
CREATE INDEX pony_retrieval_pub_lex_keys ON pony_retrieval_chunks USING gin(lex_keys);
