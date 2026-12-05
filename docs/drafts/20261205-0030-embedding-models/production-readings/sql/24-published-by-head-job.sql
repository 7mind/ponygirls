SELECT now() AT TIME ZONE 'utc' AS read_at_utc, coalesce(j.state, 'no job') AS head_job_state, (g.revision = s.revision) AS published_at_head, count(*) AS sessions
FROM ch_sources s JOIN ch_generations g ON g.id = s.published
LEFT JOIN ch_owner_targets t ON t.owner = s.owner
LEFT JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = t.profile
WHERE NOT s.tombstone
GROUP BY coalesce(j.state, 'no job'), (g.revision = s.revision) ORDER BY 2, 3;
