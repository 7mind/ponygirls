-- A later start of a process: its first transaction as PostgresLifecycle.start makes it
-- (PostgresLifecycle.scala:122-177),
-- reduced to what takes table locks on the tables of these experiments: the advisory lock (:123), the migration files
-- in the order of :125-140, the index statement of :146 (start-index.sql) and migration 036 (:174). Not run: the
-- lifecycle's own statements between the files, migration 034 and the account tables, and the start's later
-- transactions (migration 017 is in the second).
-- psql variables: M, the directory chronicle/migrations; after and pause: the start is held for `pause` seconds after
-- the file `after`, a stand-in for a start that is at that point when a unit begins; units: 1 to run, after 033, what
-- the migrations of E1.R9 and E2.R1 execute (units-migrations.sql), 0 for the release before them.
\set ON_ERROR_STOP 1
BEGIN;
SELECT pg_advisory_xact_lock(71393721);
\i :M/001.sql
SELECT pg_sleep(CASE WHEN :'after'='001.sql' THEN :pause ELSE 0 END);
\i :M/002.sql
SELECT pg_sleep(CASE WHEN :'after'='002.sql' THEN :pause ELSE 0 END);
\i :M/003_index_progress.sql
SELECT pg_sleep(CASE WHEN :'after'='003_index_progress.sql' THEN :pause ELSE 0 END);
\i :M/004_collector_progress.sql
SELECT pg_sleep(CASE WHEN :'after'='004_collector_progress.sql' THEN :pause ELSE 0 END);
\i :M/005_static_tokens.sql
SELECT pg_sleep(CASE WHEN :'after'='005_static_tokens.sql' THEN :pause ELSE 0 END);
\i :M/006_archive_projection.sql
SELECT pg_sleep(CASE WHEN :'after'='006_archive_projection.sql' THEN :pause ELSE 0 END);
\i :M/007_owner_profiles.sql
SELECT pg_sleep(CASE WHEN :'after'='007_owner_profiles.sql' THEN :pause ELSE 0 END);
\i :M/008_problem_passages.sql
SELECT pg_sleep(CASE WHEN :'after'='008_problem_passages.sql' THEN :pause ELSE 0 END);
\i :M/009_transient_security_epoch.sql
SELECT pg_sleep(CASE WHEN :'after'='009_transient_security_epoch.sql' THEN :pause ELSE 0 END);
\i :M/010_index_checkpoints.sql
SELECT pg_sleep(CASE WHEN :'after'='010_index_checkpoints.sql' THEN :pause ELSE 0 END);
\i :M/011_context_coverage.sql
SELECT pg_sleep(CASE WHEN :'after'='011_context_coverage.sql' THEN :pause ELSE 0 END);
\i :M/012_reindex_cohorts.sql
SELECT pg_sleep(CASE WHEN :'after'='012_reindex_cohorts.sql' THEN :pause ELSE 0 END);
\i :M/013_revision_bindings.sql
SELECT pg_sleep(CASE WHEN :'after'='013_revision_bindings.sql' THEN :pause ELSE 0 END);
\i :M/014_renewable_sessions.sql
SELECT pg_sleep(CASE WHEN :'after'='014_renewable_sessions.sql' THEN :pause ELSE 0 END);
\i :M/015_annotation_attempts.sql
SELECT pg_sleep(CASE WHEN :'after'='015_annotation_attempts.sql' THEN :pause ELSE 0 END);
\i :M/020_persistent_sessions.sql
SELECT pg_sleep(CASE WHEN :'after'='020_persistent_sessions.sql' THEN :pause ELSE 0 END);
\i :M/021_model_identity_retired.sql
SELECT pg_sleep(CASE WHEN :'after'='021_model_identity_retired.sql' THEN :pause ELSE 0 END);
\i :M/022_passage_formats_retired.sql
SELECT pg_sleep(CASE WHEN :'after'='022_passage_formats_retired.sql' THEN :pause ELSE 0 END);
\i :M/024_epoch_layout.sql
SELECT pg_sleep(CASE WHEN :'after'='024_epoch_layout.sql' THEN :pause ELSE 0 END);
\i :M/025_uploads.sql
SELECT pg_sleep(CASE WHEN :'after'='025_uploads.sql' THEN :pause ELSE 0 END);
\i :M/026_staged_generations.sql
SELECT pg_sleep(CASE WHEN :'after'='026_staged_generations.sql' THEN :pause ELSE 0 END);
\i :M/027_window_reuse.sql
SELECT pg_sleep(CASE WHEN :'after'='027_window_reuse.sql' THEN :pause ELSE 0 END);
\i :M/028_generation_lineage.sql
SELECT pg_sleep(CASE WHEN :'after'='028_generation_lineage.sql' THEN :pause ELSE 0 END);
\i :M/029_transient_failures.sql
SELECT pg_sleep(CASE WHEN :'after'='029_transient_failures.sql' THEN :pause ELSE 0 END);
\i :M/030_operate_jobs.sql
SELECT pg_sleep(CASE WHEN :'after'='030_operate_jobs.sql' THEN :pause ELSE 0 END);
\i :M/031_annotation_provenance.sql
SELECT pg_sleep(CASE WHEN :'after'='031_annotation_provenance.sql' THEN :pause ELSE 0 END);
\i :M/032_indexing_eligibility.sql
SELECT pg_sleep(CASE WHEN :'after'='032_indexing_eligibility.sql' THEN :pause ELSE 0 END);
\i :M/033_claim_order.sql
SELECT pg_sleep(CASE WHEN :'after'='033_claim_order.sql' THEN :pause ELSE 0 END);
\if :units
\i units-migrations.sql
\endif
\i start-index.sql
\i :M/036_search_words.sql
COMMIT;
\echo the start committed
