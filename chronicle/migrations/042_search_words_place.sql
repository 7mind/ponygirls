-- The index on a word list's place (docs/drafts/20261204-2000-chronicle-word-search-spec.md, section 11): the list's
-- session, as the bytes uuid_send gives its id, and its ordinal. The statements for many matches of the MCP search
-- read the lists of a reader's sessions through it, intersected with the word index (PostgresSearch.statement,
-- Ranked.Placed). It is on the expression, not on session_id: no statement of an earlier release names the
-- expression, so none can use the index, and the operator can build it beside a serving release.
-- The expression gets the statistics target 0 where this file builds the index, in the transaction of the build:
-- ANALYZE stores no statistics of it, as it stores none of ch_search_words.words (migration 036), and the planner
-- keeps one fixed estimate for it. An index that is there already is left as it is: the start settles its target and
-- its statistics by statements of its own and reports them (PostgresLifecycle).
-- The index is looked for, as migration 036 looks for its table, in the schema where this session makes its
-- relations. A start reaches this only when the index exists or the table's heap is small immediately before it,
-- under the table's SHARE lock (Database.startupPlaceIndexBytes); a larger archive gets the index from the operator's
-- two commands first (Database.placeIndexBuild, Database.placeIndexUnmeasured).
-- Runs at every start; idempotent; DDL only. No rollback script: the previous release runs with the index, which
-- none of its statements can use. The down-script of migration 036 drops the table and this index with it; the next
-- start of this release builds both again, whatever the ledger says.
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_class c WHERE c.relname='ch_search_words_place' AND c.relnamespace=current_schema()::regnamespace) THEN
    CREATE INDEX ch_search_words_place ON ch_search_words(uuid_send(session_id),ordinal);
    ALTER INDEX ch_search_words_place ALTER COLUMN 1 SET STATISTICS 0;
  END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(42) ON CONFLICT DO NOTHING;
