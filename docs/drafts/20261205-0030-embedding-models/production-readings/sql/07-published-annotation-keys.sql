WITH pub AS (
  SELECT s.id AS session_id, p.id AS generation, p.lineage, p.lineage_version, p.run_id
  FROM ch_sources s JOIN ch_generations p ON p.id = s.published WHERE NOT s.tombstone),
runs AS (
  SELECT session_id, run_id FROM pub WHERE run_id IS NOT NULL
  UNION
  SELECT pub.session_id, m.run_id FROM pub JOIN ch_generations m ON m.lineage = pub.lineage AND m.lineage_version <= pub.lineage_version
  WHERE pub.lineage_version IS NOT NULL AND m.run_id IS NOT NULL),
flagged AS (
  SELECT r.session_id, bool_or(k.content_hash IS NULL) AS has_unkeyed, bool_and(k.content_hash IS NULL) AS all_unkeyed, count(*) AS annotation_checkpoints
  FROM runs r JOIN ch_jobs j ON j.session_id = r.session_id
       JOIN ch_index_checkpoints k ON k.job_id = j.id AND k.run_id = r.run_id AND k.stage = 'Annotation'
  GROUP BY r.session_id)
SELECT (SELECT count(*) FROM pub) AS published_sessions,
       (SELECT count(*) FROM pub WHERE run_id IS NULL) AS published_without_run,
       count(*) AS sessions_with_own_annotation_checkpoints,
       count(*) FILTER (WHERE has_unkeyed) AS sessions_with_some_unkeyed,
       count(*) FILTER (WHERE all_unkeyed) AS sessions_with_all_unkeyed,
       sum(annotation_checkpoints) AS annotation_checkpoints_of_published_lineages
FROM flagged;
