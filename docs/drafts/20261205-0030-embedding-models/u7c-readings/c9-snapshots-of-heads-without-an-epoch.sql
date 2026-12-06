-- U7c reading c9 (sizes and counts only; it reads no content and detoasts nothing: pg_column_size of a value that is
-- stored out of line answers from its pointer). Asked for by the measurement W 2 (../u7c-measurements/README.md): for
-- a published head WITHOUT an epoch, the chain's statement and the statement of `verified` each evaluate
-- snapshot->>'digest' (PublishedDecisions.scala:51, :105), once for each expected window, and `claimed` reads the
-- snapshot once (RevisionContent.scala:41-44). What that costs is windows times the stored size of the snapshot,
-- which no reading has: reading 45 has the windows of these heads, reading 46 the 43.3 GB of all snapshots.
-- The windows are the head job's completed windows, as a walk has at most that many expected windows.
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
