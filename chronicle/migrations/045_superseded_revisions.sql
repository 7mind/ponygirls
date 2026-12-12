-- The flag of a superseded revision, and the index of the revisions' rows that are not marked (unit FR, "the filter's
-- relation"). A session has a row of ch_revision_info for every revision that it ever had, and a search under a filter
-- reads the row of its published generation's revision. Nothing in the schema said which row that is, so no index
-- could leave the others out.
--
-- 1. ch_revision_info.superseded. A row may be marked only while its session has a published generation
--    (ch_sources.published) and that generation's revision is greater than the row's. So the row of the published
--    generation's revision is never marked, nor a row of a later revision (a head ahead of its publication), nor any
--    row of a session without a published generation. Read as a count, which is 0:
--      SELECT count(*) FROM ch_revision_info r JOIN ch_sources s ON s.id=r.session_id
--        LEFT JOIN ch_generations g ON g.id=s.published WHERE r.superseded AND (g.id IS NULL OR r.revision>=g.revision)
--    The column is NOT NULL with the default false, which PostgreSQL keeps in the catalog: the table is not rewritten,
--    every row that exists reads false, and a row is born unmarked whichever statement inserts it. The statement that
--    inserts a revision's row (ArchiveProjection) names its columns and not this one, in this release as in the one
--    before it.
-- 2. ch_revision_info_project: the first 257 characters of the project of a row's metadata, its session and its
--    revision, over the rows that are not marked. The key is bounded because a stored project is not, within what a
--    B-tree takes (a whole ingest took a project of any length when this migration was written and an upload's
--    declaration one of 4,096 bytes; both take one of at most 8,192 bytes since):
--    PostgreSQL refuses a B-tree entry of more than 2,704 bytes on its page of 8 kB, and with the whole text as the
--    key a project that is long and does not compress stopped this build, and every later insert of such a row. 257
--    characters are at most 1,028 bytes. They are one more than the 256 that the project of a search's filter may
--    have, so that for a filter's project v, left(project,257)=v holds exactly when project=v
--    (Database.projectKeyCharacters, which the operator's build of the same index is written from). No statement of
--    a release before this migration names the flag, so none implies the index's predicate and none can use the
--    index.
-- This file marks no row: but for its ledger row it is DDL only, as migration 042 is. The marks are the server's
-- (SupersededRevisions): the worker's retirement marks its session's rows right after a switch, and the maintenance
-- pass marks what is left, a bounded number of rows a pass, the rows that a release before this one superseded
-- among them.
-- Each object is made only where the catalog lacks it, looked for in the schema where this session makes its
-- relations, as migration 042 looks for its index: where both are there the file takes no lock but the ledger's. A
-- start that has something to make holds ch_revision_info exclusively by then in any case: migration 006 takes that
-- lock at every start (its ALTER TABLE) and the start's transaction keeps it to its end. So this file adds no table
-- to those that a start locks, and asks for none in another order. A start reaches it only when the index exists or
-- the table is small immediately before it (Database.startupProjectIndexBytes); a larger archive gets the column and
-- the index from the operator's commands first (Database.supersededColumn, Database.projectIndexBuild).
-- Runs at every start; idempotent. No rollback script: the previous release runs with both. Its insert leaves the
-- flag to its default, none of its statements reads or writes the flag, and it keeps the index with the rows it
-- inserts, whatever their project.
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid
      WHERE c.relname='ch_revision_info' AND c.relnamespace=current_schema()::regnamespace AND a.attname='superseded' AND NOT a.attisdropped) THEN
    ALTER TABLE ch_revision_info ADD COLUMN superseded boolean NOT NULL DEFAULT false;
  END IF;
END;
$$;
DO $$
BEGIN
  IF NOT EXISTS(SELECT 1 FROM pg_class c WHERE c.relname='ch_revision_info_project' AND c.relnamespace=current_schema()::regnamespace) THEN
    CREATE INDEX ch_revision_info_project ON ch_revision_info(left(metadata->>'project',257),session_id,revision) WHERE NOT superseded;
  END IF;
END;
$$;
INSERT INTO ch_schema_migrations VALUES(45) ON CONFLICT DO NOTHING;
