SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
       CASE WHEN t.profile IS NOT NULL THEN 'targeted' WHEN p.profile IS NOT NULL THEN 'registered, not targeted' ELSE 'not registered' END AS profile_kind,
       dense_rank() OVER (ORDER BY j.profile) AS profile_number, j.state, coalesce(j.revision = s.revision, false) AS at_source_head,
       count(*) AS jobs, count(DISTINCT j.session_id) AS sessions
FROM ch_jobs j LEFT JOIN ch_sources s ON s.id = j.session_id
LEFT JOIN ch_index_profiles p ON p.profile = j.profile
LEFT JOIN (SELECT DISTINCT profile FROM ch_owner_targets) t ON t.profile = j.profile
GROUP BY 2, j.profile, j.state, coalesce(j.revision = s.revision, false) ORDER BY 2, 3, 4, 5;
