-- For each window of a source, what a job of another embedding space takes by U7.R9 and U7.R10: the version of the
-- published lineage that governs the window (the last one that begins at or before it), and the decision that
-- version's run holds there when it carries the expected input hash. `expected` is here h_in(governing run, window):
-- the stand-in for the input hash recomputed for that run over the window's input; psql variable `changed` names a
-- window whose input the new job derives otherwise (its expected hash differs), -1 for none.
-- This file is of the specification's first version: for a reference it compares the reference's own input hash
-- and the named row's output hash, and it does not verify the decision that the reference names. The corrected
-- rule (U7.R10: the named decision's input hash recomputed for the run that holds it) is decision-read.sql. What
-- this file still shows is which version governs a window and which row is compared.
-- psql variables: source, windows (how many the new job has), changed.
WITH published AS (SELECT p.id,p.lineage,p.lineage_version FROM ch_sources s JOIN ch_generations p ON p.id=s.published WHERE s.id=:'source'),
chain AS (
  SELECT coalesce(g.lineage_version,0) AS version,CASE WHEN l.parent IS NULL THEN 0 ELSE pl.last_window END AS first_window,j.id AS job,g.run_id AS run
  FROM published p JOIN ch_generations g ON g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)
    LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generation_lineage pl ON pl.generation=l.parent
    LEFT JOIN ch_jobs j ON j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile)
SELECT w AS window,governing.version AS governed_by,coalesce(held.how,'nothing matched') AS taken,coalesce(held.value,'') AS decision
FROM generate_series(0,:windows-1) w
  LEFT JOIN LATERAL (SELECT * FROM chain c WHERE c.first_window<=w ORDER BY c.version DESC LIMIT 1) governing ON true
  LEFT JOIN LATERAL (
    SELECT x.how,x.value FROM (
      SELECT 'own' AS how,k.value,k.input_hash,k.output_hash,k.output_hash AS accepted,1 AS place
      FROM ch_index_checkpoints k WHERE k.job_id=governing.job AND k.run_id=governing.run AND k.stage='Annotation' AND k.window_ordinal=w AND k.part=0
      UNION ALL
      SELECT 'reference',k.value,r.input_hash,k.output_hash,r.output_hash,2
      FROM ch_index_checkpoint_refs r JOIN ch_index_checkpoints k ON k.job_id=r.source_job AND k.run_id=r.source_run AND k.stage=r.source_stage
        AND k.window_ordinal=r.source_window AND k.part=r.source_part
      WHERE r.job_id=governing.job AND r.run_id=governing.run AND r.stage='Annotation' AND r.window_ordinal=w AND r.part=0) x
    WHERE x.input_hash=h_in(governing.run,w)||CASE WHEN w=:changed THEN 'x' ELSE '' END AND x.output_hash=x.accepted ORDER BY x.place LIMIT 1) held ON true
ORDER BY w;
