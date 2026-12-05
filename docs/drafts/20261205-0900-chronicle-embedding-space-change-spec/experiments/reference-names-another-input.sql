-- Correction K1: a published reference that carries the genuine input hash of its window's input and names a genuine
-- decision of another input. For each window of source `ref`, what the published run holds for the window's input
-- under U7.R10 as the first version of the specification had it, and under the corrected rule.
-- Needs the functions of decision-read.sql.
SELECT i.w AS window,i.input,
  (SELECT r.source_window||' of '||n.name||' revision '||j.revision||' '||j.profile FROM ch_index_checkpoint_refs r JOIN ch_jobs j ON j.id=r.source_job JOIN x_names n ON n.id=j.session_id
    WHERE r.job_id=x_id('j ref 2 P1') AND r.run_id=x_id('r ref 2 P1') AND r.window_ordinal=i.w) AS reference_names_window,
  coalesce((SELECT h.how||': "'||h.value||'"' FROM x_held(x_id('j ref 2 P1'),x_id('r ref 2 P1'),i.w,i.input,x_id('ref'),'P2',true) h),'nothing') AS first_version_takes,
  coalesce((SELECT h.how||': "'||h.value||'"' FROM x_held(x_id('j ref 2 P1'),x_id('r ref 2 P1'),i.w,i.input,x_id('ref'),'P2',false) h),'nothing') AS corrected_rule_takes
FROM x_inputs i WHERE i.name='ref' ORDER BY i.w;
