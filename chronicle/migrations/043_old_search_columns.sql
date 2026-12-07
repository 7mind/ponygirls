-- The old search columns after the word lists (docs/drafts/20261204-2000-chronicle-word-search-spec.md, R24 and O6).
-- Every search reads the word lists (ch_search_words, migration 036); no statement of the server reads
-- ch_chunks.document, ch_search_chunks.document or the index ch_search_fts over the second. This file drops the index
-- and makes both columns nullable, and a publication of this release writes no value into either
-- (PassageStorage.writePieces, writeSearchRows): its rows have NULL there. The columns stay, with the values that
-- earlier releases wrote: dropping them would rewrite both tables. 002.sql no longer makes the index; until this
-- release it made it at every start that found no relation of the name.
-- Run by every start; idempotent; DDL only. Each statement is executed only while the catalog shows what it takes
-- away: a relation of the index's name in the schema where this session makes its relations (as migration 042 looks
-- for its index), a column that is NOT NULL (as migration 039 looks for its). Each changes the catalog alone (no scan,
-- no rewrite; the index's file is removed when the start's transaction commits) under the ACCESS EXCLUSIVE lock of
-- its table, which a start holds in any case: ch_chunks from 001.sql on, ch_search_chunks from migration 028 on. A
-- later start reads the catalog, asks for no lock here and raises no NOTICE. An index of the name is dropped whoever
-- built it, valid or not: this release makes none.
-- No rollback script. The way back: the release before this one runs with the nullable columns and writes both
-- again; what this release wrote keeps NULL, which no statement of that release reads (a release from before the
-- searches read the word lists finds such a piece by no text). But the 002.sql of every earlier release builds the
-- index inside its start's transaction, with no bound of size, under the start's statement timeout: on a large
-- archive that build can outlast the timeout, and the start then fails at every attempt. Before such a release is
-- started, the operator builds the index beside the serving release, in psql as the table's owner:
--   SET statement_timeout=0; SET lock_timeout=0;
--   CREATE INDEX CONCURRENTLY ch_search_fts ON ch_search_chunks USING gin(document);
-- so that its statement finds the index and builds nothing. A later start of this release drops such an index again.
DO $$
BEGIN
  IF EXISTS(SELECT 1 FROM pg_class c WHERE c.relname='ch_search_fts' AND c.relnamespace=current_schema()::regnamespace) THEN
    DROP INDEX ch_search_fts;
  END IF;
  IF EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid='ch_chunks'::regclass AND attname='document' AND attnotnull) THEN
    ALTER TABLE ch_chunks ALTER COLUMN document DROP NOT NULL;
  END IF;
  IF EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid='ch_search_chunks'::regclass AND attname='document' AND attnotnull) THEN
    ALTER TABLE ch_search_chunks ALTER COLUMN document DROP NOT NULL;
  END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(43) ON CONFLICT DO NOTHING;
