-- removal.sql with the relations of `parts` in the order in which a start takes them (ch_jobs, ch_sources, then
-- ch_index_checkpoints). Not the statement of E1.R8: run to see what that order would change.
WITH parts AS MATERIALIZED (
  SELECT k.job_id,k.run_id,k.window_ordinal,k.part
  FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id JOIN ch_index_checkpoints k ON k.job_id=j.id
  WHERE k.stage='Embedding'
    AND (j.run_id<>k.run_id OR j.state='Complete' OR (j.state='Failed' AND j.revision<s.revision))
    AND NOT EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r LEFT JOIN ch_jobs rj ON rj.id=r.job_id
        LEFT JOIN ch_sources rs ON rs.id=rj.session_id
      WHERE r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
        AND r.source_window=k.window_ordinal AND r.source_part=k.part
        AND (rs.id IS NOT NULL AND (rj.run_id<>r.run_id OR rj.state='Complete'
          OR (rj.state='Failed' AND rj.revision<rs.revision))) IS NOT TRUE)
  ORDER BY k.job_id,k.run_id,k.window_ordinal,k.part LIMIT :n FOR UPDATE OF k SKIP LOCKED),
refs AS MATERIALIZED (
  SELECT r.job_id,r.run_id,r.window_ordinal,r.part,r.source_job,r.source_run,r.source_window,r.source_part
  FROM ch_index_checkpoint_refs r JOIN parts d ON r.source_job=d.job_id AND r.source_run=d.run_id
    AND r.source_window=d.window_ordinal AND r.source_part=d.part
  WHERE r.source_stage='Embedding' FOR UPDATE OF r SKIP LOCKED),
doomed AS MATERIALIZED (
  SELECT d.* FROM parts d WHERE NOT EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r
    WHERE r.source_job=d.job_id AND r.source_run=d.run_id AND r.source_stage='Embedding'
      AND r.source_window=d.window_ordinal AND r.source_part=d.part
      AND NOT EXISTS(SELECT 1 FROM refs x WHERE x.job_id=r.job_id AND x.run_id=r.run_id
        AND x.window_ordinal=r.window_ordinal AND x.part=r.part))),
unnamed AS (DELETE FROM ch_index_checkpoint_refs r USING refs x, doomed d
  WHERE r.job_id=x.job_id AND r.run_id=x.run_id AND r.stage='Embedding' AND r.window_ordinal=x.window_ordinal AND r.part=x.part
    AND x.source_job=d.job_id AND x.source_run=d.run_id AND x.source_window=d.window_ordinal AND x.source_part=d.part RETURNING 1),
removed AS (DELETE FROM ch_index_checkpoints k USING doomed d
  WHERE k.job_id=d.job_id AND k.run_id=d.run_id AND k.stage='Embedding'
    AND k.window_ordinal=d.window_ordinal AND k.part=d.part RETURNING 1)
SELECT (SELECT count(*) FROM removed)||'|'||(SELECT count(*) FROM unnamed)||'|'||
  ((SELECT count(*) FROM parts)-(SELECT count(*) FROM doomed)) AS "removed|unnamed|passed_over";
