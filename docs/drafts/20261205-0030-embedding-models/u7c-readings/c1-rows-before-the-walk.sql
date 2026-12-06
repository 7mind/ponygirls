-- U7c reading c1 (counts only; no id and no content is read): what a change to a new embedding space does to each
-- live source before any walk. For every live source: whether its owner's target is a registered profile (U7.R1
-- selects such an owner for a destination of the same policy and descriptor on a space that no row names); the kind
-- of the profile of its published generation; whether it is published at its head; the state of the head's job under
-- the owner's target; and the row of U7.R5 that follows (EmbeddingSpaceChange.scala:96-102, :118-124).
-- Answers: the count's classes noJob and carriedFailed and the number of sessions to walk (queued), as they are at
-- the reading; how many live sources are published under a profile that is not registered (the outline's point 1);
-- how many owners are not selected. One statement; small tables only (the joins of reading 24).
SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
       CASE WHEN t.owner IS NULL THEN 'no target' WHEN tp.profile IS NULL THEN 'not registered' ELSE 'registered' END AS owner_target,
       CASE WHEN s.published IS NULL THEN 'none'
            WHEN g.id IS NULL THEN 'generation missing'
            WHEN gp.profile IS NULL THEN 'not registered'
            WHEN g.profile = t.profile THEN 'the target'
            WHEN gp.policy = tp.policy AND gp.descriptor = tp.descriptor AND gp.embedding_space = tp.embedding_space THEN 'same identity, same space'
            WHEN gp.policy = tp.policy AND gp.descriptor = tp.descriptor THEN 'same identity, another space'
            ELSE 'another identity' END AS published_profile,
       coalesce(g.revision = s.revision, false) AS published_at_head,
       coalesce(j.state, 'none') AS head_job,
       CASE WHEN j.id IS NULL THEN 'noJob'
            WHEN j.state = 'Complete' AND NOT hp.head_published THEN 'noJob'
            WHEN j.state = 'Failed' AND NOT hp.head_published THEN 'carriedFailed'
            ELSE 'queued' END AS row_of_u7_r5,
       count(*) AS sessions, count(DISTINCT s.owner) AS owners
FROM ch_sources s
LEFT JOIN ch_owner_targets t ON t.owner = s.owner
LEFT JOIN ch_index_profiles tp ON tp.profile = t.profile
LEFT JOIN ch_generations g ON g.id = s.published
LEFT JOIN ch_index_profiles gp ON gp.profile = g.profile
LEFT JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = t.profile
CROSS JOIN LATERAL (SELECT coalesce(g.revision = s.revision AND gp.policy = tp.policy AND gp.descriptor = tp.descriptor, false) AS head_published) hp
WHERE NOT s.tombstone
GROUP BY 2, 3, 4, 5, 6 ORDER BY 2, 3, 4, 5, 6;
