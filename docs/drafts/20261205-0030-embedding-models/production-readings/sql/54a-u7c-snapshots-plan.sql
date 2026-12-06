-- The plan alone (plain EXPLAIN, nothing executed) of reading 54, taken before it.
EXPLAIN
SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
       count(*) AS published_heads_without_an_epoch,
       count(*) FILTER (WHERE g.lineage_version > 0) AS of_them_above_version_0,
       sum(pg_column_size(r.snapshot)) AS stored_snapshot_bytes,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY pg_column_size(r.snapshot)) AS median_stored_snapshot_bytes,
       percentile_disc(0.99) WITHIN GROUP (ORDER BY pg_column_size(r.snapshot)) AS p99_stored_snapshot_bytes,
       max(pg_column_size(r.snapshot)) AS largest_stored_snapshot_bytes,
       sum(j.completed_windows) AS windows,
       sum(j.completed_windows::numeric * pg_column_size(r.snapshot)) AS windows_times_stored_bytes,
       max(j.completed_windows::numeric * pg_column_size(r.snapshot)) AS largest_windows_times_stored_bytes,
       max(j.completed_windows) AS most_windows
FROM ch_sources s
JOIN ch_generations g ON g.id = s.published AND g.revision = s.revision
JOIN ch_revisions r ON r.session_id = s.id AND r.revision = s.revision AND r.epoch IS NULL
JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = g.profile
WHERE NOT s.tombstone;
