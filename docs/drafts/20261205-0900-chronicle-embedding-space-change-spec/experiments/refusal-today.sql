-- The third condition of today's refusal (IndexProfiles.scala:92-94): a visible source whose owner targets, or whose
-- published generation has, a profile that is not of the deployment's embedding space.
\i predicates.sql
SELECT 1 FROM ch_sources s LEFT JOIN ch_generations g ON g.id=s.published
  LEFT JOIN ch_owner_targets t ON t.owner=s.owner
  WHERE :index_visible AND (NOT :compatible_t OR (g.id IS NOT NULL AND NOT :compatible_g)) LIMIT 1;
