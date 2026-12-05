SELECT g.profile, p.embedding_space, count(*) AS published_generations,
       count(*) FILTER (WHERE g.lineage_version IS NOT NULL AND g.lineage_version > 0) AS later_lineage_versions
FROM ch_sources s JOIN ch_generations g ON g.id = s.published LEFT JOIN ch_index_profiles p ON p.profile = g.profile
WHERE NOT s.tombstone GROUP BY g.profile, p.embedding_space ORDER BY published_generations DESC;
