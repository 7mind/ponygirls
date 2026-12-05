SELECT now() AT TIME ZONE 'utc' AS read_at_utc, j.state, (s.id IS NULL) AS no_source, coalesce(j.revision = s.revision, false) AS at_source_head, count(*) AS jobs
FROM ch_jobs j LEFT JOIN ch_sources s ON s.id = j.session_id
GROUP BY j.state, (s.id IS NULL), coalesce(j.revision = s.revision, false) ORDER BY j.state, 3, 4;
