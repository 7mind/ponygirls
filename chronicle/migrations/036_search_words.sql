-- The word lists of the word search (docs/drafts/20261204-2000-chronicle-word-search-spec.md, sections 3 to 6 and 8).
-- Run by every start inside its first phase's transaction, and by the operator's script
-- chronicle/scripts/build-036-search-words.sql in autocommit beside a serving release; every statement can run again.
--
-- 1. The cut of stored text, PostgreSQL's form of chronicle.WordRule (WordRulePostgresTest holds the two equal): the
--    words of a text, and its parts after a space at each change of case. The classes are PostgreSQL's own tables
--    (COLLATE "pg_unicode_fast"), not the database's locale.
-- 2. The list of a field (the words, 1,024 empty positions, the parts, each stemmed by `english`), of a passage (its
--    text, summary and tags, 1,024 empty positions between two) and of a revision's metadata (one list a value, in the
--    order of ArchiveProjection.metadataValues). '''-'':1024' is a filler: a lexeme that no cut text yields, removed
--    again once it has moved what follows it. The functions are not tolerant: a chunk without a text or a summary has
--    no list (NULL, which ch_search_words.words refuses), and tags that are no array raise.
-- 3. ch_search_words, one row a search row, with the search row's generation, session, revision and profile and the
--    chunk's ordinal repeated. Its GIN index ch_search_words_fts is not built here: the script builds it concurrently,
--    a start on a small archive in its transaction (PostgresLifecycle). No statistics of `words`: with them the planner
--    reads the whole table for a word that most passages hold.
-- 4. Two triggers, so that the lists are complete whichever release writes: every statement that inserts search rows
--    inserts their lists, and every revision's info row gets its metadata lists as it is inserted. A list goes with its
--    search row by the foreign key.
-- The table, the column and the triggers are made only when the catalog does not have them, in the schema where this
-- session makes its relations, so that a later start takes no lock for them. Each is a statement of its own: run by
-- the script, each takes its one lock (ACCESS EXCLUSIVE on ch_revision_info for the column; SHARE ROW EXCLUSIVE on
-- ch_search_chunks for the table's foreign key and for its trigger, on ch_revision_info for its trigger) and gives it
-- back before the next asks for another. No ledger row: row 36 is written by the script after its final check, or by
-- the start that filled the lists itself.
CREATE OR REPLACE FUNCTION ch_words_plain(value text) RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN regexp_replace(lower(value COLLATE "pg_unicode_fast"), '[^[:alnum:]]+', ' ', 'g');
CREATE OR REPLACE FUNCTION ch_words_cased(value text) RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN ch_words_plain(regexp_replace(regexp_replace(value COLLATE "pg_unicode_fast",
    '([[:lower:][:digit:]])([[:upper:]])', '\1 \2', 'g'), '([[:upper:]])([[:upper:]][[:lower:]])', '\1 \2', 'g'));
CREATE OR REPLACE FUNCTION ch_word_list(value text) RETURNS tsvector LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN ts_delete(to_tsvector('english'::regconfig, ch_words_plain(value)) || '''-'':1024'::tsvector
    || to_tsvector('english'::regconfig, ch_words_cased(value)), '-');
CREATE OR REPLACE FUNCTION ch_passage_words(value jsonb) RETURNS tsvector LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN ts_delete(ch_word_list(value->>'text') || '''-'':1024'::tsvector || ch_word_list(value->>'summary')
    || '''-'':1024'::tsvector
    || ch_word_list(array_to_string(ARRAY(SELECT jsonb_array_elements_text(value->'tags')), ' ')), '-');
CREATE OR REPLACE FUNCTION ch_metadata_words(metadata jsonb, source jsonb) RETURNS tsvector[]
  LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN ARRAY(SELECT ch_word_list(field.value) FROM unnest(ARRAY[metadata->>'title', metadata->>'producer',
      source->>'format', source->>'producerSessionId', metadata->>'project', metadata->>'workdir',
      metadata->>'gitRemote', metadata->>'gitBranch', metadata->>'gitCommit', metadata->>'model']
      || ARRAY(SELECT jsonb_array_elements_text(metadata->'tags'))) WITH ORDINALITY field(value, place)
    WHERE field.value IS NOT NULL ORDER BY field.place);
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_class c WHERE c.relname='ch_search_words' AND c.relnamespace=current_schema()::regnamespace) THEN
    CREATE TABLE ch_search_words(
      id uuid PRIMARY KEY REFERENCES ch_search_chunks(id) ON DELETE CASCADE,
      generation uuid NOT NULL, session_id uuid NOT NULL, revision integer NOT NULL, profile text NOT NULL,
      ordinal integer NOT NULL, words tsvector NOT NULL);
    ALTER TABLE ch_search_words ALTER COLUMN words SET STATISTICS 0;
  END IF;
END;
$$;
CREATE OR REPLACE FUNCTION ch_write_search_words() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO ch_search_words(id,generation,session_id,revision,profile,ordinal,words)
  SELECT added.id,added.generation,added.session_id,added.revision,added.profile,ch.ordinal,ch_passage_words(ch.value)
  FROM added JOIN ch_chunks ch ON ch.id=added.id;
  RETURN NULL;
END;
$$;
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_trigger WHERE tgrelid='ch_search_chunks'::regclass AND tgname='ch_search_words_written' AND NOT tgisinternal) THEN
    CREATE TRIGGER ch_search_words_written AFTER INSERT ON ch_search_chunks
      REFERENCING NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION ch_write_search_words();
  END IF;
END;
$$;
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_attribute WHERE attrelid='ch_revision_info'::regclass AND attname='words' AND NOT attisdropped) THEN
    ALTER TABLE ch_revision_info ADD COLUMN words tsvector[];
  END IF;
END;
$$;
CREATE OR REPLACE FUNCTION ch_write_revision_words() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  NEW.words := ch_metadata_words(NEW.metadata, NEW.source);
  RETURN NEW;
END;
$$;
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_trigger WHERE tgrelid='ch_revision_info'::regclass AND tgname='ch_revision_words_written' AND NOT tgisinternal) THEN
    CREATE TRIGGER ch_revision_words_written BEFORE INSERT ON ch_revision_info
      FOR EACH ROW EXECUTE FUNCTION ch_write_revision_words();
  END IF;
END;
$$;
