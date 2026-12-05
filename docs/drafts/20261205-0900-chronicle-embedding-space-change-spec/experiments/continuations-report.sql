-- The jobs of the head of each source with their state, and the run that each job's run continues
-- (ch_run_continuations), followed link by link; the record of the retargetings.
WITH RECURSIVE links(job,run,depth,ended_job,ended_run) AS (
  SELECT j.id,j.run_id,1,c.ended_job,c.ended_run FROM ch_jobs j JOIN ch_run_continuations c ON c.job_id=j.id AND c.run_id=j.run_id
  UNION
  SELECT l.job,l.run,l.depth+1,c.ended_job,c.ended_run FROM links l JOIN ch_run_continuations c ON c.job_id=l.ended_job AND c.run_id=l.ended_run WHERE l.depth<16)
SELECT n.name AS source,j.revision AS rev,j.profile,j.state,coalesce(j.error,'') AS error,j.attempts,
  coalesce((SELECT string_agg(ej.profile||' rev '||ej.revision||CASE WHEN xr.run_id=l.ended_run THEN ' (the run it began the fixture with)' ELSE ' (a run made by a retargeting)' END,' <- ' ORDER BY l.depth)
    FROM links l JOIN ch_jobs ej ON ej.id=l.ended_job LEFT JOIN x_runs xr ON xr.job=l.ended_job WHERE l.job=j.id AND l.run=j.run_id),'') AS its_run_continues
FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id AND s.revision=j.revision JOIN x_names n ON n.id=s.id ORDER BY n.name,j.profile;
SELECT id,profile,earlier_profiles,owners,jobs_ended,jobs_queued,failures_carried,runs_continued,chains_dropped FROM ch_embedding_space_changes ORDER BY id;
