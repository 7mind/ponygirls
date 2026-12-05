-- The schema of a database that a release with units U6, E1 and E2 has started: the repository's migration files in
-- the order of PostgresLifecycle.start (PostgresLifecycle.scala:125-140, :174), then the three migrations of the
-- branches (037 of U6, 038 of E1, 039 of E2), each taken with `git show <commit>:chronicle/migrations/<file>`.
-- Not run: the lifecycle's own statements between the files, the account tables with migration 034, migration 017
-- (the start's last transaction) and the vector index of a dimension (index-of-a-new-dimension.sql makes a table of its own).
-- psql variables: M, the directory chronicle/migrations of the worktree; B, a directory that holds the three files.
\set ON_ERROR_STOP 1
-- The table of the shared library's IndexingPreferenceSql.initialize (IndexingPreferences.scala:54-57), which a start
-- makes before migration 032 (PostgresLifecycle.scala:138): 032 puts a trigger on it, and the predicate "the owner's
-- indexing is on" reads it.
CREATE TABLE IF NOT EXISTS ponygirls_indexing_preferences(
  service text NOT NULL, owner_key text NOT NULL CHECK(owner_key ~ '^[0-9a-f]{64}$'),
  user_choice boolean, admin_override boolean, epoch bigint NOT NULL CHECK(epoch>=0),
  PRIMARY KEY (service,owner_key));
BEGIN;
\i :M/001.sql
\i :M/002.sql
\i :M/003_index_progress.sql
\i :M/004_collector_progress.sql
\i :M/005_static_tokens.sql
\i :M/006_archive_projection.sql
\i :M/007_owner_profiles.sql
\i :M/008_problem_passages.sql
\i :M/009_transient_security_epoch.sql
\i :M/010_index_checkpoints.sql
\i :M/011_context_coverage.sql
\i :M/012_reindex_cohorts.sql
\i :M/013_revision_bindings.sql
\i :M/014_renewable_sessions.sql
\i :M/015_annotation_attempts.sql
\i :M/020_persistent_sessions.sql
\i :M/021_model_identity_retired.sql
\i :M/022_passage_formats_retired.sql
\i :M/024_epoch_layout.sql
\i :M/025_uploads.sql
\i :M/026_staged_generations.sql
\i :M/027_window_reuse.sql
\i :M/028_generation_lineage.sql
\i :M/029_transient_failures.sql
\i :M/030_operate_jobs.sql
\i :M/031_annotation_provenance.sql
\i :M/032_indexing_eligibility.sql
\i :M/033_claim_order.sql
\i :B/037_embedding_manifests.sql
\i :B/038_embedding_part_index.sql
\i :M/036_search_words.sql
\i :B/039_chunk_vector_nullable.sql
\ir u7-tables.sql
COMMIT;
