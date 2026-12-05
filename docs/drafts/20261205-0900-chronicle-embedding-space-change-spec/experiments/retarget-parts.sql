-- The embedding parts of the fixture and whether their run has ended by E1's condition
-- (agent/em-e1:IndexCheckpoints.scala:196-197): the part's run is no longer its job's, or the job is Complete, or it
-- is Failed below its source's head.
SELECT n.name AS source,j.revision AS rev,j.profile,j.state,coalesce(j.error,'') AS error,
  (j.run_id<>k.run_id OR j.state='Complete' OR (j.state='Failed' AND j.revision<s.revision)) AS run_has_ended
FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id JOIN ch_sources s ON s.id=j.session_id JOIN x_names n ON n.id=s.id
WHERE k.stage='Embedding' ORDER BY 1,2,3;
