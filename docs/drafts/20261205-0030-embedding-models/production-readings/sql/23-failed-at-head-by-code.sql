SELECT now() AT TIME ZONE 'utc' AS read_at_utc, left(j.error, 60) AS error_code, j.failure_stage,
       (g.id IS NOT NULL) AS session_published, coalesce(g.revision = s.revision, false) AS published_at_head, count(*) AS jobs
FROM ch_jobs j JOIN ch_sources s ON s.id = j.session_id AND s.revision = j.revision
LEFT JOIN ch_generations g ON g.id = s.published
WHERE j.state = 'Failed' AND NOT s.tombstone
GROUP BY left(j.error, 60), j.failure_stage, (g.id IS NOT NULL), coalesce(g.revision = s.revision, false)
ORDER BY count(*) DESC;
