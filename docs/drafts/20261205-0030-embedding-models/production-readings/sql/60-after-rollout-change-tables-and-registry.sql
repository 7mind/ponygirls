-- Reading 60 (after another work's rollout of 2026-12-06 10:23 UTC, which installed the release with migration 040):
-- did its first start retarget anyone? The rows of the two tables of migration 040, the registry, the owners' targets,
-- the adoptions of the manifests' ledger (how each was come by and the first characters of its id), the jobs by state.
-- Counts and identifiers of spaces only; no content.
SELECT now() AT TIME ZONE 'utc' AS read_at_utc,
  (SELECT count(*) FROM ch_embedding_space_changes) AS space_changes,
  (SELECT count(*) FROM ch_run_continuations) AS run_continuations,
  (SELECT count(*) FROM ch_embedding_spaces) AS embedding_spaces,
  (SELECT count(*) FROM ch_index_profiles) AS profiles,
  (SELECT count(*) FROM (SELECT 1 FROM ch_index_profiles GROUP BY policy, descriptor HAVING count(DISTINCT embedding_space) > 1) g) AS identities_with_more_than_one_space,
  (SELECT count(*) FROM ch_owner_targets) AS owner_targets,
  (SELECT count(DISTINCT profile) FROM ch_owner_targets) AS profiles_targeted,
  (SELECT count(*) FROM ch_embedding_manifests) AS adoptions,
  (SELECT string_agg(source || ':' || left(id, 12), ' ' ORDER BY ordinal) FROM ch_embedding_manifests) AS adoptions_by_source_and_id_prefix,
  (SELECT string_agg(state || '=' || n, ' ' ORDER BY state) FROM (SELECT state, count(*) AS n FROM ch_jobs GROUP BY state) j) AS jobs_by_state,
  (SELECT count(*) FROM ch_jobs WHERE state = 'Failed' AND error = 'embedding-space-superseded') AS jobs_superseded_by_a_change;
