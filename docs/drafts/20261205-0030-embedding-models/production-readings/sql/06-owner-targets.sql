SELECT t.profile, p.embedding_space, count(*) AS owners FROM ch_owner_targets t LEFT JOIN ch_index_profiles p ON p.profile = t.profile GROUP BY t.profile, p.embedding_space ORDER BY owners DESC;
