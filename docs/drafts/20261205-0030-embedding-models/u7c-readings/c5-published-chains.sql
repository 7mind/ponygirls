-- U7c reading c5 (counts only): the chains of the published generations (the model-change specification's U7.R9;
-- PublishedDecisions.scala:103-121). For the live published sources: the version of the published generation in its
-- lineage, the members of its chain, and what a whole chain needs of each member: the published generation's source
-- and profile, a run, a job of its source, revision and profile, a binding of its revision, and for a revision of an
-- epoch a digest in its envelope. The digest of a revision with a snapshot of its own is not tested: testing it
-- reads the stored snapshot. The order of the versions' first windows is not tested either.
-- Answers: the length of the chains (the walk asks for a chain once for each expected window), and a lower bound of
-- the count's reason `chain`, without a walk.
WITH pub AS (
  SELECT s.id AS session_id, g.id AS generation, g.lineage, g.lineage_version, g.profile
  FROM ch_sources s JOIN ch_generations g ON g.id = s.published WHERE NOT s.tombstone),
members AS (
  SELECT p.generation AS published, coalesce(p.lineage_version, 0) AS published_version, p.session_id, p.profile, m.id, m.session_id AS member_session,
         m.revision AS member_revision, m.profile AS member_profile, m.run_id
  FROM pub p JOIN ch_generations m ON m.id = p.generation
  UNION ALL
  SELECT p.generation, p.lineage_version, p.session_id, p.profile, m.id, m.session_id, m.revision, m.profile, m.run_id
  FROM pub p JOIN ch_generations m ON m.lineage = p.lineage AND m.lineage_version <= p.lineage_version AND m.id <> p.generation
  WHERE p.lineage_version IS NOT NULL),
checked AS (
  SELECT m.published, m.published_version,
         (m.member_session = m.session_id AND m.member_profile = m.profile AND m.run_id IS NOT NULL) AS own_with_run,
         EXISTS(SELECT 1 FROM ch_jobs j WHERE j.session_id = m.member_session AND j.revision = m.member_revision AND j.profile = m.member_profile) AS has_job,
         EXISTS(SELECT 1 FROM ch_revisions r WHERE r.session_id = m.member_session AND r.revision = m.member_revision AND r.binding_id IS NOT NULL
                  AND (r.epoch IS NULL OR r.envelope ? 'digest')) AS keyed,
         EXISTS(SELECT 1 FROM ch_revisions r WHERE r.session_id = m.member_session AND r.revision = m.member_revision AND r.epoch IS NULL) AS of_a_snapshot_revision
  FROM members m),
chains AS (
  SELECT published, published_version, count(*) AS members, bool_and(own_with_run AND has_job AND keyed) AS members_complete,
         bool_or(of_a_snapshot_revision) AS with_a_snapshot_revision
  FROM checked GROUP BY published, published_version)
SELECT now() AT TIME ZONE 'utc' AS read_at_utc, count(*) AS published_generations,
       count(*) FILTER (WHERE published_version = 0) AS at_version_0,
       max(published_version) AS greatest_version,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY members) AS median_chain_length,
       percentile_disc(0.99) WITHIN GROUP (ORDER BY members) AS p99_chain_length,
       sum(members) AS chain_members,
       count(*) FILTER (WHERE members <> published_version + 1) AS chains_with_a_gap,
       count(*) FILTER (WHERE NOT members_complete) AS chains_with_an_incomplete_member,
       count(*) FILTER (WHERE with_a_snapshot_revision) AS chains_with_a_snapshot_revision
FROM chains;
