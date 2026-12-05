EXPLAIN WITH classed AS MATERIALIZED (
  SELECT pg_column_size(k.value) AS bytes, CASE
      WHEN s.id IS NULL THEN 'no_source'
      WHEN NOT (j.run_id<>k.run_id OR j.state='Complete' OR (j.state='Failed' AND j.revision<s.revision)) THEN
        CASE WHEN j.state='Failed' THEN 'failed_at_head' ELSE 'open' END
      WHEN EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r LEFT JOIN ch_jobs rj ON rj.id=r.job_id
            LEFT JOIN ch_sources rs ON rs.id=rj.session_id
          WHERE r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
            AND r.source_window=k.window_ordinal AND r.source_part=k.part
            AND (rs.id IS NOT NULL AND (rj.run_id<>r.run_id OR rj.state='Complete'
              OR (rj.state='Failed' AND rj.revision<rs.revision))) IS NOT TRUE) THEN 'pinned'
      WHEN j.run_id<>k.run_id THEN 'earlier_run'
      WHEN j.state='Complete' THEN 'published'
      ELSE 'superseded'
    END AS class
  FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id LEFT JOIN ch_sources s ON s.id=j.session_id
  WHERE k.stage='Embedding'
)
SELECT now() AT TIME ZONE 'utc' AS read_at_utc, class, count(*) AS parts, coalesce(sum(bytes),0) AS stored_bytes
FROM classed GROUP BY class ORDER BY class;
