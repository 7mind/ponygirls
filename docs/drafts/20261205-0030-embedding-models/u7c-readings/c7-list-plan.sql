-- U7c reading c7 (a plan with its times; it returns no row of a table): the count's first statement in reference
-- form, for a change to a new embedding space. The owners that U7.R1 selects for a destination of the policy and
-- descriptor of the profile that most owners target, on a space that no row names, with their live sources and what
-- the row of U7.R5 of each is decided on: the read of `heads` of EmbeddingSpaceChange.statement
-- (EmbeddingSpaceChange.scala:96-102) with the destination by values and no source left out.
-- Part B fixes the statement's text; this answers what it costs on the team's rows. With its writes the
-- retargeting's statement took 540 ms on synthetic rows of the team's counts (the model-change specification, 3.2).
EXPLAIN (ANALYZE, BUFFERS)
WITH n AS MATERIALIZED (
  SELECT NULL::text AS profile, NULL::text AS embedding_space, p.policy, p.descriptor
  FROM ch_index_profiles p
  WHERE p.profile = (SELECT t.profile FROM ch_owner_targets t GROUP BY t.profile ORDER BY count(*) DESC, t.profile LIMIT 1)),
x_moved AS MATERIALIZED (
  SELECT t.owner, t.profile AS earlier
  FROM ch_owner_targets t JOIN ch_index_profiles p ON p.profile = t.profile CROSS JOIN n
  WHERE t.profile IS DISTINCT FROM n.profile AND p.policy = n.policy AND p.descriptor = n.descriptor
    AND p.embedding_space IS DISTINCT FROM n.embedding_space)
SELECT s.owner, s.id, j.state,
       EXISTS(SELECT 1 FROM ch_generations g JOIN ch_index_profiles gp ON gp.profile = g.profile
              WHERE g.id = s.published AND g.revision = s.revision AND gp.policy = n.policy AND gp.descriptor = n.descriptor) AS head_published,
       EXISTS(SELECT 1 FROM ch_generations g WHERE g.id = s.published AND g.profile = n.profile AND g.revision = s.revision) AS published_under_the_destination
FROM x_moved m CROSS JOIN n
JOIN ch_sources s ON s.owner = m.owner AND NOT s.tombstone
LEFT JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = m.earlier
ORDER BY s.owner, s.id;
