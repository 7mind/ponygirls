-- What a retargeting left: the targets, and each source's jobs. `run`: whether the job still has the run it had.
SELECT owner,profile,epoch FROM ch_owner_targets ORDER BY owner;
SELECT n.name AS source,j.revision AS rev,j.profile,j.state,coalesce(j.error,'') AS error,j.attempts,j.fence,
  CASE WHEN r.job IS NULL THEN 'new job' WHEN r.run_id=j.run_id THEN 'kept' ELSE 'another' END AS run,
  coalesce(j.bulk::text,'') AS bulk,
  CASE WHEN j.waiting_since IS NULL THEN '' WHEN j.waiting_since>=timestamptz '2026-12-05 08:00:01+00' THEN 'this start' ELSE to_char(timestamptz '2026-12-05 08:00:00+00'-j.waiting_since,'FMDDD "d" HH24:MI:SS') END AS waits_for
FROM ch_jobs j JOIN x_names n ON n.id=j.session_id LEFT JOIN x_runs r ON r.job=j.id ORDER BY n.name,j.revision,j.profile;
