-- The form of an embedding space's stored vectors, and what a space of the form `text` needs of the schema before a
-- start makes that space's own tables (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R5,
-- SV.R18, SV.R21, SV.R28).
-- ch_embedding_spaces.vector_form is the form of a space, recorded with its row for good. `piece`: a vector in each
-- piece's rows of ch_chunks and ch_search_chunks; every space that was registered without a form has it, by the
-- column's default. `text`: one vector for each distinct text of an owner, in two tables of the space's own, which
-- the start that finds the space of that form makes (StoredVector.Text). No statement updates the column.
-- ch_search_chunks.embedding becomes nullable, as ch_chunks.embedding is since migration 039: a piece of a `text`
-- space has NULL in both rows from its first write. A search row of a `piece` space keeps its vector.
-- ch_text_erasures is the queue of the keys whose vectors a maintenance pass may erase. Every deletion of a reference,
-- a row of a `text` space's reference table, adds its space, owner and key through that table's row trigger, which
-- calls ch_queue_text_erasure with the space's id, in the transaction that removes the reference. The queue takes a
-- key twice, and queueing waits for no other transaction. Its key (space, owner, id) is declared with the table, so
-- that no later start asks for a lock of it; an owner's rows of a space are taken in the order of their ids.
-- ch_sources.owner does not change: a vector and a reference carry the owner of their piece's session, so a trigger
-- refuses an update that changes the value, and passes one that names the column with its own value.
-- Run by every start; idempotent; DDL only: it writes no row of ch_chunks or ch_search_chunks and builds no index over
-- them. Each ALTER and the trigger are executed only while the catalog lacks what they make. A first application
-- takes the ACCESS EXCLUSIVE locks of ch_embedding_spaces and ch_search_chunks and a SHARE ROW EXCLUSIVE lock of
-- ch_sources: it waits for a transaction that keeps a read of one of the first two, or a write of the third, open,
-- until that ends or the start's own timeout ends the start, which then leaves nothing of the migration. It rewrites
-- no table and reads no row of ch_chunks, ch_search_chunks or ch_sources; at most the registry's own rows, one for
-- each registered space, are read, for the new column's check. A later start reads the catalog and asks for no lock
-- of the three.
-- No rollback script: an earlier release names no form when it registers a space and so registers `piece`, writes a
-- vector into every search row, never updates ch_sources.owner and neither reads nor writes the queue; no start
-- refuses a migration number that it does not know.
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid='ch_embedding_spaces'::regclass AND attname='vector_form' AND NOT attisdropped) THEN
    ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text NOT NULL DEFAULT 'piece' CHECK(vector_form IN('piece','text'));
  END IF;
  IF EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid='ch_search_chunks'::regclass AND attname='embedding' AND attnotnull) THEN
    ALTER TABLE ch_search_chunks ALTER COLUMN embedding DROP NOT NULL;
  END IF;
END;
$$;
CREATE TABLE IF NOT EXISTS ch_text_erasures(
  id bigint GENERATED ALWAYS AS IDENTITY,
  space text NOT NULL,
  owner text NOT NULL,
  text_key bytea NOT NULL,
  PRIMARY KEY(space,owner,id));
CREATE OR REPLACE FUNCTION ch_queue_text_erasure() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO ch_text_erasures(space,owner,text_key) VALUES(TG_ARGV[0],OLD.owner,OLD.text_key);
  RETURN NULL;
END;
$$;
CREATE OR REPLACE FUNCTION ch_immutable_source_owner() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.owner IS DISTINCT FROM OLD.owner THEN
    RAISE EXCEPTION 'immutable source owner' USING ERRCODE='23514';
  END IF;
  RETURN NEW;
END;
$$;
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_trigger WHERE tgrelid='ch_sources'::regclass AND tgname='ch_immutable_source_owner' AND NOT tgisinternal) THEN
    CREATE TRIGGER ch_immutable_source_owner BEFORE UPDATE OF owner ON ch_sources FOR EACH ROW EXECUTE FUNCTION ch_immutable_source_owner();
  END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(44) ON CONFLICT DO NOTHING;
