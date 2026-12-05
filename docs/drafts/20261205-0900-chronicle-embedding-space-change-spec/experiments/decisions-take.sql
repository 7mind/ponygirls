-- What a job of another embedding space records of the walk (U7.R11): for each window whose published decision
-- matched, a reference of its own run at the window's coordinates that names the checkpoint row itself (never a
-- reference), with the output it held. Then the job's publication: a root of its own lineage, published.
-- psql variables: source, job, run (the new job and its run), windows, generation (the new generation's id).
WITH published AS (SELECT p.id,p.lineage,p.lineage_version FROM ch_sources s JOIN ch_generations p ON p.id=s.published WHERE s.id=:'source'),
chain AS (
  SELECT coalesce(g.lineage_version,0) AS version,CASE WHEN l.parent IS NULL THEN 0 ELSE pl.last_window END AS first_window,j.id AS job,g.run_id AS run
  FROM published p JOIN ch_generations g ON g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)
    LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generation_lineage pl ON pl.generation=l.parent
    LEFT JOIN ch_jobs j ON j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile)
INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
SELECT :'job',:'run','Annotation',w,0,h_in(:'run',w),held.job_id,held.run_id,'Annotation',held.window_ordinal,0,held.output_hash
FROM generate_series(0,:windows-1) w
  JOIN LATERAL (SELECT * FROM chain c WHERE c.first_window<=w ORDER BY c.version DESC LIMIT 1) governing ON true
  JOIN LATERAL (
    SELECT x.job_id,x.run_id,x.window_ordinal,x.output_hash FROM (
      SELECT k.job_id,k.run_id,k.window_ordinal,k.output_hash,k.input_hash,k.output_hash AS accepted,1 AS place
      FROM ch_index_checkpoints k WHERE k.job_id=governing.job AND k.run_id=governing.run AND k.stage='Annotation' AND k.window_ordinal=w AND k.part=0
      UNION ALL
      SELECT k.job_id,k.run_id,k.window_ordinal,k.output_hash,r.input_hash,r.output_hash,2
      FROM ch_index_checkpoint_refs r JOIN ch_index_checkpoints k ON k.job_id=r.source_job AND k.run_id=r.source_run AND k.stage=r.source_stage
        AND k.window_ordinal=r.source_window AND k.part=r.source_part
      WHERE r.job_id=governing.job AND r.run_id=governing.run AND r.stage='Annotation' AND r.window_ordinal=w AND r.part=0) x
    WHERE x.input_hash=h_in(governing.run,w) AND x.output_hash=x.accepted ORDER BY x.place LIMIT 1) held ON true;
INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,run_id,lineage,lineage_version)
  SELECT :'generation',j.session_id,j.revision,j.profile,'ContextAwareProblems',:'run',:'generation',0 FROM ch_jobs j WHERE j.id=:'job';
INSERT INTO ch_generation_lineage(generation,parent,last_window,cut,pieces) VALUES(:'generation',NULL,:windows-1,'{}',10);
UPDATE ch_sources SET published=:'generation' WHERE id=:'source';
UPDATE ch_jobs SET state='Complete' WHERE id=:'job';
