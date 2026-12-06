-- U7c reading 55 (counts only; no content, no id). Asked by the last check of the specification of the count before
-- a change of the embedding space: the read of a REFERENCE (PublishedDecisions.held, its second statement) reads the
-- holding job's revision's digest, which for a head without an epoch is taken from the whole snapshot, once for each
-- reference that a walk or a job compares. How many of the published heads without an epoch (reading 54: 3,115) have
-- references of stage Annotation under the run that published them, and how many references.
SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
       count(*) AS published_heads_without_an_epoch,
       count(*) FILTER (WHERE g.run_id IS NULL) AS of_them_without_a_recorded_run,
       count(*) FILTER (WHERE refs.n > 0) AS of_them_with_references_of_the_publishing_run,
       coalesce(sum(refs.n), 0) AS such_references,
       coalesce(max(refs.n), 0) AS most_references_of_a_head
FROM ch_sources s
JOIN ch_generations g ON g.id = s.published AND g.revision = s.revision
JOIN ch_revisions r ON r.session_id = s.id AND r.revision = s.revision AND r.epoch IS NULL
JOIN ch_jobs j ON j.session_id = s.id AND j.revision = s.revision AND j.profile = g.profile
LEFT JOIN LATERAL (SELECT count(*) AS n FROM ch_index_checkpoint_refs x
                   WHERE x.job_id = j.id AND x.run_id = g.run_id AND x.stage = 'Annotation') refs ON true
WHERE NOT s.tombstone;
