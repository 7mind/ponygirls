SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
  (SELECT count(*) FROM ch_index_profiles) AS profiles,
  (SELECT count(*) FROM ch_embedding_spaces) AS embedding_spaces,
  (SELECT count(*) FROM (SELECT 1 FROM ch_index_profiles GROUP BY policy, descriptor) g) AS annotation_identities,
  (SELECT count(*) FROM (SELECT 1 FROM ch_index_profiles GROUP BY policy, descriptor HAVING count(DISTINCT embedding_space) > 1) g) AS identities_with_more_than_one_space,
  (SELECT count(DISTINCT profile) FROM ch_owner_targets) AS profiles_targeted,
  (SELECT count(DISTINCT g.profile) FROM ch_sources s JOIN ch_generations g ON g.id = s.published WHERE NOT s.tombstone) AS profiles_published,
  (SELECT count(DISTINCT profile) FROM ch_jobs) AS profiles_with_jobs,
  (SELECT count(DISTINCT profile) FROM ch_search_chunks) AS profiles_with_search_rows;
