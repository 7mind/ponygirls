-- start.sql for the release before E1 and E2, without its pauses; after each file the table locks that the start's
-- session holds on the tables of these experiments, printed as file|table|mode (start-table-locks.txt keeps each
-- lock where it first appears).
BEGIN;
SELECT pg_advisory_xact_lock(71393721);
\i :M/001.sql
SELECT '001.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/002.sql
SELECT '002.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/003_index_progress.sql
SELECT '003_index_progress.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/004_collector_progress.sql
SELECT '004_collector_progress.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/005_static_tokens.sql
SELECT '005_static_tokens.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/006_archive_projection.sql
SELECT '006_archive_projection.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/007_owner_profiles.sql
SELECT '007_owner_profiles.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/008_problem_passages.sql
SELECT '008_problem_passages.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/009_transient_security_epoch.sql
SELECT '009_transient_security_epoch.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/010_index_checkpoints.sql
SELECT '010_index_checkpoints.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/011_context_coverage.sql
SELECT '011_context_coverage.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/012_reindex_cohorts.sql
SELECT '012_reindex_cohorts.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/013_revision_bindings.sql
SELECT '013_revision_bindings.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/014_renewable_sessions.sql
SELECT '014_renewable_sessions.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/015_annotation_attempts.sql
SELECT '015_annotation_attempts.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/020_persistent_sessions.sql
SELECT '020_persistent_sessions.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/021_model_identity_retired.sql
SELECT '021_model_identity_retired.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/022_passage_formats_retired.sql
SELECT '022_passage_formats_retired.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/024_epoch_layout.sql
SELECT '024_epoch_layout.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/025_uploads.sql
SELECT '025_uploads.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/026_staged_generations.sql
SELECT '026_staged_generations.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/027_window_reuse.sql
SELECT '027_window_reuse.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/028_generation_lineage.sql
SELECT '028_generation_lineage.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/029_transient_failures.sql
SELECT '029_transient_failures.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/030_operate_jobs.sql
SELECT '030_operate_jobs.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/031_annotation_provenance.sql
SELECT '031_annotation_provenance.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/032_indexing_eligibility.sql
SELECT '032_indexing_eligibility.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/033_claim_order.sql
SELECT '033_claim_order.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i start-index.sql
SELECT 'the index statement (PostgresLifecycle.scala:146)|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
\i :M/036_search_words.sql
SELECT '036_search_words.sql|'||c.relname||'|'||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND c.relname IN(:tables) ORDER BY c.relname,l.mode;
COMMIT;
