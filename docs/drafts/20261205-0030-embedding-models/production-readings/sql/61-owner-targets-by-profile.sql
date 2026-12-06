-- Reading 61: the owners' targets by profile, with the profile's space and policy (reading 06 again, after the rollout).
SELECT t.profile, p.embedding_space, p.policy, count(*) AS owners FROM ch_owner_targets t LEFT JOIN ch_index_profiles p ON p.profile = t.profile GROUP BY t.profile, p.embedding_space, p.policy ORDER BY owners DESC;
