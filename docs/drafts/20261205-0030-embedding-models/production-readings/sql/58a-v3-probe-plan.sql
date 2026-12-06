-- The plan alone (plain EXPLAIN, nothing executed) of the probe that the plan of unit V3 proposes for the Models view
-- of Chronicle (the pieces of the published generations of the sessions the index shows, in three classes), under the
-- space in use. The owners are reduced to the enabled users; the policy is the one executable policy.
EXPLAIN
WITH o AS MATERIALIZED (SELECT u.id, t.profile AS target FROM ch_users u LEFT JOIN ch_owner_targets t ON t.owner = u.id WHERE u.enabled)
SELECT x.class, count(*) AS sessions, sum(x.pieces) AS pieces
FROM (SELECT CASE WHEN gp.embedding_space = 'dd7f554c00b0b4e81b7bd053acd393da715d046892b5e130c4b224b9439f26be' THEN 'embedded' WHEN j.id IS NOT NULL THEN 'pending' ELSE 'failed' END AS class,
             coalesce(l.pieces, (SELECT count(*) FROM ch_chunks c WHERE c.generation = g.id)) AS pieces
      FROM ch_sources s JOIN o ON o.id = s.owner JOIN ch_generations g ON g.id = s.published
      JOIN ch_index_profiles gp ON gp.profile = g.profile AND gp.policy IN ('ContextAwareProblemsV1')
      LEFT JOIN ch_generation_lineage l ON l.generation = g.id
      LEFT JOIN LATERAL (SELECT q.id FROM ch_jobs q WHERE gp.embedding_space <> 'dd7f554c00b0b4e81b7bd053acd393da715d046892b5e130c4b224b9439f26be'
                           AND o.target = 'd2adcf6e3134782cb630150eb842880b91981b66bd83ee16730c2b63e0302983' AND q.session_id = s.id
                           AND q.revision = s.revision AND q.profile = o.target AND q.state IN ('Queued', 'Running')) j ON true
      WHERE NOT s.tombstone) x
GROUP BY x.class;
