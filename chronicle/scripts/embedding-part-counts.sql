-- The embedding parts of the accepted work, counted by what becomes of each (run by the operator; read-only).
--   psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/embedding-part-counts.sql      (or the same file on standard input)
-- An embedding part is a row of ch_index_checkpoints with the stage 'Embedding': one batch of accepted vectors as JSON
-- text. It is kept while its run can present a claim and removed once the run has ended, by the worker after its switch
-- and by the maintenance pass (IndexCheckpoints, "What is kept"; docs/operations.md, "Embedding parts of ended runs").
-- This script counts the parts by the class that decides, with the bytes each class stores. Run it on the serving
-- release before the release that removes them is deployed (it runs on the earlier release too), and afterwards:
-- `removable` falls to 0 over the passes. Nothing is changed: one read-only transaction of one snapshot, with a
-- statement timeout and a lock timeout. Counts only: no id, no owner and no stored value is printed, and no value is
-- read (a value's stored size is in its row).
-- Prints `EMBPARTS.<key>|<value>` lines and, as the last line, `EMBPARTS.result|complete` (exit 0); it refuses (exit 3) a
-- database in which its tables do not resolve.
-- A class is printed as its number of rows and, under `<class>.bytes`, the bytes its values take as stored. Every
-- embedding part is in exactly one of the three classes of `removable`, `pinned`, `open`, `failed_at_head`, `no_source`.
--   parts: all embedding parts.
--   removable: those the maintenance removes: of a run that has ended, and named by no reference of a run that has not.
--     By the first of these that holds of the part's run:
--     removable.earlier_run: its job holds another run now (a Complete job's retry, a confirmed owner rebuild);
--     removable.published: its job is Complete under it;
--     removable.superseded: its job is Failed at a revision below its source's head (superseded, or failed before its
--       source moved on).
--   pinned: of a run that has ended, and kept because a reference of a run that has not ended names it (a reference
--     whose job has no source row counts as one of a run that has not ended).
--   open: of the current run of a job that is Queued or Running.
--   failed_at_head: of the current run of a job that is Failed at its source's head; kept, because a retry of the job
--     keeps the run and reads them.
--   no_source: of a job without a source row (expected 0); kept.
--   references.ended, references.other: the references to embedding parts that runs which have ended hold, and those
--     of every other run. A reference goes only with the part it names.
-- The condition is the server's (IndexCheckpoints.removeEnded); tested against it by
-- chronicle/server/src/test/scala/chronicle/EmbeddingPartRetirementTest.scala.
\set ON_ERROR_STOP on
\pset pager off
\pset format unaligned
\pset tuples_only on
\pset fieldsep '|'
-- Resolve every table in the service's schema whatever the session's search_path (the operator runs this as postgres),
-- and refuse instead of counting when an expected table does not resolve there.
SET search_path = pg_catalog, public;
SELECT coalesce(string_agg(format('%I.%I', 'public', t), ',' ORDER BY t), '') AS embparts_missing, count(*) > 0 AS embparts_has_missing
FROM unnest(string_to_array('ch_index_checkpoint_refs ch_index_checkpoints ch_jobs ch_sources', ' ')) t WHERE to_regclass(format('%I.%I', 'public', t)) IS NULL \gset
\if :embparts_has_missing
\echo EMBPARTS.missing|:embparts_missing
\echo EMBPARTS.result|refused-missing-objects
SELECT set_config('embparts.missing', :'embparts_missing', false) \gset embparts_ignored_
DO $$ BEGIN RAISE EXCEPTION 'embedding part count refused: expected tables do not resolve (%), so nothing is counted: wrong database, schema or role', current_setting('embparts.missing'); END $$;
\endif
SET default_transaction_read_only = on;
SET statement_timeout = '120s';
SET lock_timeout = '5s';
BEGIN TRANSACTION READ ONLY ISOLATION LEVEL REPEATABLE READ;
SELECT 'EMBPARTS.database', current_database();
-- A run has ended: its job, which has its source row, holds another run, or is Complete, or is Failed below its
-- source's head. Written for the part's job (j, s) and for a referrer's (rj, rs) as the server writes it.
WITH classed AS MATERIALIZED (
  SELECT pg_column_size(k.value) AS bytes, CASE
      WHEN s.id IS NULL THEN 'no_source'
      WHEN NOT (j.run_id<>k.run_id OR j.state='Complete' OR (j.state='Failed' AND j.revision<s.revision)) THEN
        CASE WHEN j.state='Failed' THEN 'failed_at_head' ELSE 'open' END
      WHEN EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r LEFT JOIN ch_jobs rj ON rj.id=r.job_id
            LEFT JOIN ch_sources rs ON rs.id=rj.session_id
          WHERE r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
            AND r.source_window=k.window_ordinal AND r.source_part=k.part
            AND (rs.id IS NOT NULL AND (rj.run_id<>r.run_id OR rj.state='Complete'
              OR (rj.state='Failed' AND rj.revision<rs.revision))) IS NOT TRUE) THEN 'pinned'
      WHEN j.run_id<>k.run_id THEN 'earlier_run'
      WHEN j.state='Complete' THEN 'published'
      ELSE 'superseded'
    END AS class
  FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id LEFT JOIN ch_sources s ON s.id=j.session_id
  WHERE k.stage='Embedding'
)
SELECT
  count(*) AS parts, coalesce(sum(bytes),0) AS parts_bytes,
  count(*) FILTER (WHERE class IN('earlier_run','published','superseded')) AS removable,
  coalesce(sum(bytes) FILTER (WHERE class IN('earlier_run','published','superseded')),0) AS removable_bytes,
  count(*) FILTER (WHERE class='earlier_run') AS earlier_run, coalesce(sum(bytes) FILTER (WHERE class='earlier_run'),0) AS earlier_run_bytes,
  count(*) FILTER (WHERE class='published') AS published, coalesce(sum(bytes) FILTER (WHERE class='published'),0) AS published_bytes,
  count(*) FILTER (WHERE class='superseded') AS superseded, coalesce(sum(bytes) FILTER (WHERE class='superseded'),0) AS superseded_bytes,
  count(*) FILTER (WHERE class='pinned') AS pinned, coalesce(sum(bytes) FILTER (WHERE class='pinned'),0) AS pinned_bytes,
  count(*) FILTER (WHERE class='open') AS open, coalesce(sum(bytes) FILTER (WHERE class='open'),0) AS open_bytes,
  count(*) FILTER (WHERE class='failed_at_head') AS failed_at_head, coalesce(sum(bytes) FILTER (WHERE class='failed_at_head'),0) AS failed_at_head_bytes,
  count(*) FILTER (WHERE class='no_source') AS no_source, coalesce(sum(bytes) FILTER (WHERE class='no_source'),0) AS no_source_bytes
FROM classed \gset embparts_
SELECT count(*) FILTER (WHERE ended) AS references_ended, count(*) FILTER (WHERE NOT ended) AS references_other
FROM (SELECT (rs.id IS NOT NULL AND (rj.run_id<>r.run_id OR rj.state='Complete'
      OR (rj.state='Failed' AND rj.revision<rs.revision))) IS TRUE AS ended
    FROM ch_index_checkpoint_refs r LEFT JOIN ch_jobs rj ON rj.id=r.job_id LEFT JOIN ch_sources rs ON rs.id=rj.session_id
    WHERE r.stage='Embedding') q \gset embparts_
COMMIT;
\echo EMBPARTS.parts|:embparts_parts
\echo EMBPARTS.parts.bytes|:embparts_parts_bytes
\echo EMBPARTS.removable|:embparts_removable
\echo EMBPARTS.removable.bytes|:embparts_removable_bytes
\echo EMBPARTS.removable.earlier_run|:embparts_earlier_run
\echo EMBPARTS.removable.earlier_run.bytes|:embparts_earlier_run_bytes
\echo EMBPARTS.removable.published|:embparts_published
\echo EMBPARTS.removable.published.bytes|:embparts_published_bytes
\echo EMBPARTS.removable.superseded|:embparts_superseded
\echo EMBPARTS.removable.superseded.bytes|:embparts_superseded_bytes
\echo EMBPARTS.pinned|:embparts_pinned
\echo EMBPARTS.pinned.bytes|:embparts_pinned_bytes
\echo EMBPARTS.open|:embparts_open
\echo EMBPARTS.open.bytes|:embparts_open_bytes
\echo EMBPARTS.failed_at_head|:embparts_failed_at_head
\echo EMBPARTS.failed_at_head.bytes|:embparts_failed_at_head_bytes
\echo EMBPARTS.no_source|:embparts_no_source
\echo EMBPARTS.no_source.bytes|:embparts_no_source_bytes
\echo EMBPARTS.references.ended|:embparts_references_ended
\echo EMBPARTS.references.other|:embparts_references_other
\echo EMBPARTS.result|complete
