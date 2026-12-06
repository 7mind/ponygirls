-- U7c reading c8 (a plan with its times; it returns no row of a table): the statement of the chain of a published
-- generation as the server asks it (PublishedDecisions.scala:104-110, its text), for the live published generation
-- of the greatest lineage version; the parameter is a sub-select here, so the plan names no id.
-- The walk asks this statement once for each expected window (PublishedDecisions.scala:155): on synthetic rows it
-- took 4 ms for a lineage of 22 versions (the model-change specification, 4.3). This answers what it takes on the
-- team's rows for the longest chain.
-- To the coordinator: for a member whose revision has a snapshot of its own the statement evaluates
-- snapshot->>'digest' inside the database, as the server's statement does. Nothing but the plan is returned.
EXPLAIN (ANALYZE, BUFFERS)
SELECT g.id,coalesce(g.lineage_version,0),l.parent,pl.last_window,j.id,g.run_id,g.session_id=p.session_id AND g.profile=p.profile,
    r.binding_id IS NOT NULL AND coalesce(r.envelope->>'digest',r.snapshot->>'digest') IS NOT NULL
  FROM ch_generations p JOIN ch_generations g ON g.id=p.id OR (p.lineage_version IS NOT NULL AND g.lineage=p.lineage AND g.lineage_version<=p.lineage_version)
    LEFT JOIN ch_generation_lineage l ON l.generation=g.id LEFT JOIN ch_generation_lineage pl ON pl.generation=l.parent
    LEFT JOIN ch_jobs j ON j.session_id=g.session_id AND j.revision=g.revision AND j.profile=g.profile
    LEFT JOIN ch_revisions r ON r.session_id=g.session_id AND r.revision=g.revision
  WHERE p.id=(SELECT pub.id FROM ch_sources s JOIN ch_generations pub ON pub.id=s.published WHERE NOT s.tombstone
              ORDER BY pub.lineage_version DESC NULLS LAST, pub.id LIMIT 1) ORDER BY 2;
