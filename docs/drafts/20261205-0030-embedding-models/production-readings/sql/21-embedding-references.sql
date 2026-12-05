SELECT now() AT TIME ZONE 'utc' AS read_at_utc, count(*) FILTER (WHERE ended) AS references_of_ended_runs, count(*) FILTER (WHERE NOT ended) AS references_of_other_runs
FROM (SELECT (rs.id IS NOT NULL AND (rj.run_id<>r.run_id OR rj.state='Complete'
      OR (rj.state='Failed' AND rj.revision<rs.revision))) IS TRUE AS ended
    FROM ch_index_checkpoint_refs r LEFT JOIN ch_jobs rj ON rj.id=r.job_id LEFT JOIN ch_sources rs ON rs.id=rj.session_id
    WHERE r.stage='Embedding') q;
