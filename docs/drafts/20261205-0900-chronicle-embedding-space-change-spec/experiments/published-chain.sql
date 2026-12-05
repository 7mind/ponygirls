-- The versions of a source's published lineage up to the published one (U7.R9): each with the window it begins at
-- and what the input hashes of its run were made with (IndexCheckpoints.key: the run, the job's profile, the
-- revision's binding and digest). A generation without a lineage version is alone and begins at window 0.
-- psql variable: source.
WITH published AS (SELECT p.id,p.lineage,p.lineage_version FROM ch_sources s JOIN ch_generations p ON p.id=s.published WHERE s.id=:'source')
SELECT coalesce(g.lineage_version,0) AS version,CASE WHEN l.parent IS NULL THEN 0 ELSE pl.last_window END AS first_window,
  j.id AS job,g.run_id AS run,j.profile,r.binding_id AS binding,coalesce(r.envelope->>'digest',r.snapshot->>'digest') AS digest
FROM published p JOIN ch_generations g ON g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)
  LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generation_lineage pl ON pl.generation=l.parent
  LEFT JOIN ch_jobs j ON j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile
  LEFT JOIN ch_revisions r ON r.session_id=g.session_id AND r.revision=g.revision
ORDER BY 1;
