-- What a semantic or hybrid read asks before it ranks (U7.R19, U7.R20), in reference form: one pass over the sources
-- the reader may search (Database.scala:275).
--   unknown_profile  a visible owner's target, or a visible published generation, has a profile that is no registered
--                    profile of an executable policy: the read is refused as it is today.
--   embedded         visible sources published under the deployment's embedding space.
--   pending          visible sources published under another space whose owner targets the deployment's profile and
--                    whose head has a job under it that is Queued or Running: the read is refused while there is one.
--   waiting          visible sources published under another space with no such job: they refuse no read.
-- psql variables: reader, space (the deployment's embedding space), profile (the deployment's profile).
\i predicates.sql
SELECT coalesce(bool_or(tp.profile IS NULL OR (g.id IS NOT NULL AND gp.profile IS NULL)),false) AS unknown_profile,
  count(*) FILTER (WHERE gp.embedding_space=:'space') AS embedded,
  count(*) FILTER (WHERE gp.embedding_space<>:'space' AND underway.job IS NOT NULL) AS pending,
  count(*) FILTER (WHERE gp.embedding_space<>:'space' AND underway.job IS NULL) AS waiting
FROM ch_sources s LEFT JOIN ch_owner_targets t ON t.owner=s.owner
  LEFT JOIN ch_index_profiles tp ON tp.profile=t.profile AND tp.policy IN('ContextAwareProblemsV1')
  LEFT JOIN ch_generations g ON g.id=s.published
  LEFT JOIN ch_index_profiles gp ON gp.profile=g.profile AND gp.policy IN('ContextAwareProblemsV1')
  LEFT JOIN LATERAL (SELECT j.id AS job FROM ch_jobs j WHERE gp.embedding_space<>:'space' AND t.profile=:'profile'
    AND j.session_id=s.id AND j.revision=s.revision AND j.profile=t.profile AND j.state IN('Queued','Running')) underway ON true
WHERE :index_visible;
