-- A piece that search no longer serves keeps its text and loses its vector
-- (docs/drafts/20261205-0100-chronicle-vector-retention-spec.md, section 4): ch_chunks.embedding becomes nullable.
-- NULL means that the chunk has no search row and no vector; no other value stands for it. A chunk has a vector while
-- it has a search row, while its generation is staged, and while it is a piece of its source's published generation.
-- The transaction that deletes the search rows of a replaced generation or of a superseded range clears the vectors of
-- their chunks (PassageStorage.retireStep, retireRangeStep); the rows that earlier releases left are cleared by the
-- operator's script chronicle/scripts/clear-unserved-vectors.sql beside the serving release. No publication writes
-- NULL, and ch_search_chunks.embedding stays NOT NULL.
-- Run by every start; idempotent. The ALTER is executed only while the catalog shows the column NOT NULL: it changes
-- the catalog alone (no scan, no rewrite) under the table's ACCESS EXCLUSIVE lock, which a start holds from migration
-- 001 on in any case. A later start reads the catalog and asks for no lock here.
-- No rollback script: the previous release runs with the nullable column, and NOT NULL cannot be restored once a
-- vector is cleared.
DO $$
BEGIN
  IF EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid='ch_chunks'::regclass AND attname='embedding' AND attnotnull) THEN
    ALTER TABLE ch_chunks ALTER COLUMN embedding DROP NOT NULL;
  END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(39) ON CONFLICT DO NOTHING;
