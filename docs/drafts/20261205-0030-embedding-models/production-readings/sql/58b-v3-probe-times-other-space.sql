-- Reading 58b-v3-probe-times-other-space (unit V3): the probe that the plan of unit V3 proposes for the Models view of Chronicle, executed once
-- for its plan and times, under a space that no profile has (every session then asks for its job). Counts only; no content.
EXPLAIN (ANALYZE, BUFFERS)
WITH o AS MATERIALIZED (SELECT u.id, t.profile AS target FROM ch_users u LEFT JOIN ch_owner_targets t ON t.owner = u.id WHERE u.enabled)
SELECT x.class, count(*) AS sessions, sum(x.pieces) AS pieces
FROM (SELECT CASE WHEN gp.embedding_space = '0000000000000000000000000000000000000000000000000000000000000000' THEN 'embedded' WHEN j.id IS NOT NULL THEN 'pending' ELSE 'failed' END AS class,
             coalesce(l.pieces, (SELECT count(*) FROM ch_chunks c WHERE c.generation = g.id)) AS pieces
      FROM ch_sources s JOIN o ON o.id = s.owner JOIN ch_generations g ON g.id = s.published
      JOIN ch_index_profiles gp ON gp.profile = g.profile AND gp.policy IN ('ContextAwareProblemsV1')
      LEFT JOIN ch_generation_lineage l ON l.generation = g.id
      LEFT JOIN LATERAL (SELECT q.id FROM ch_jobs q WHERE gp.embedding_space <> '0000000000000000000000000000000000000000000000000000000000000000'
                           AND o.target = 'd2adcf6e3134782cb630150eb842880b91981b66bd83ee16730c2b63e0302983' AND q.session_id = s.id
                           AND q.revision = s.revision AND q.profile = o.target AND q.state IN ('Queued', 'Running')) j ON true
      WHERE NOT s.tombstone) x
GROUP BY x.class;
