-- U7c reading c3 (counts and sums only; no message is read): the size of what a walk reads. For the live published
-- sources: whether the published revision is of an epoch, whether the publication is at the head, and whether the
-- head continues the published revision as PublishedDecisions.published asks it (PublishedDecisions.scala:89); the
-- messages, the stored message bytes and the fragments of the published revisions as ch_revisions records them for
-- an epoch revision (migration 024; NULL for a revision with a snapshot of its own); and the windows that the head's
-- job under the owner's target recorded (ch_jobs.total_windows, which a completion keeps: Database.scala:922).
-- Answers the outline's point 9: the bytes and the windows of the whole walk, the largest session, and the sessions
-- of more than 100 and of more than 1,000 windows, which the model-change specification lists as not read.
-- What it touches: ch_sources and ch_generations whole (small), and of ch_revisions two rows a published source by
-- its primary key, with columns of the row itself. No table of messages and no out-of-line value is read.
SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
       (pr.epoch IS NOT NULL) AS published_revision_of_an_epoch,
       (g.revision = s.revision) AS published_at_head,
       coalesce(g.revision = s.revision OR (pr.epoch IS NOT NULL AND pr.epoch = hr.epoch AND pr.message_count <= hr.message_count), false) AS head_continues_the_publication,
       count(*) AS sessions,
       sum(pr.message_count) AS messages, max(pr.message_count) AS most_messages,
       sum(pr.message_bytes) AS message_bytes, max(pr.message_bytes) AS most_message_bytes,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY pr.message_bytes) AS median_message_bytes,
       percentile_disc(0.99) WITHIN GROUP (ORDER BY pr.message_bytes) AS p99_message_bytes,
       sum(pr.fragment_count) AS fragments, max(pr.fragment_count) AS most_fragments,
       count(j.total_windows) AS head_jobs_with_windows, sum(j.total_windows) AS windows, max(j.total_windows) AS most_windows,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY j.total_windows) AS median_windows,
       percentile_disc(0.99) WITHIN GROUP (ORDER BY j.total_windows) AS p99_windows,
       count(*) FILTER (WHERE j.total_windows > 100) AS sessions_above_100_windows,
       count(*) FILTER (WHERE j.total_windows > 1000) AS sessions_above_1000_windows
FROM ch_sources s
JOIN ch_generations g ON g.id = s.published
JOIN ch_revisions pr ON pr.session_id = s.id AND pr.revision = g.revision
JOIN ch_revisions hr ON hr.session_id = s.id AND hr.revision = s.revision
LEFT JOIN ch_owner_targets t ON t.owner = s.owner
LEFT JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = t.profile
WHERE NOT s.tombstone
GROUP BY 2, 3, 4 ORDER BY 2, 3, 4;
