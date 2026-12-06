#!/usr/bin/env bash
# Unit U7c, measurements W 1 to W 3: a scratch cluster with the schema that a start of this tree makes.
# Usage: cluster.sh REPOSITORY_ROOT   (prints the cluster's directory; a Unix socket only, nothing listens on TCP)
set -euo pipefail
root=$1
PG=${POSTGRES_HOME:-/nix/store/avwvm1l7jya4dlzcwi3b17wxl6yqv4aq-postgresql-and-plugins-18.7}/bin
base=$(mktemp -d /mnt/dev-data/pavel-legacy-rehearsal/u7c.XXXXXX)
printf 'scratch-u7c\n' > "$base/pw"
"$PG/initdb" -D "$base/data" -U postgres --pwfile="$base/pw" --auth=scram-sha-256 -E UTF8 --locale=C >"$base/initdb.log"
cat >> "$base/data/postgresql.conf" <<CONF
listen_addresses = ''
unix_socket_directories = '$base'
max_connections = 20
shared_buffers = 8GB
fsync = off
synchronous_commit = off
full_page_writes = off
max_wal_size = 32GB
checkpoint_timeout = 30min
autovacuum = off
CONF
"$PG/pg_ctl" -D "$base/data" -l "$base/server.log" -w start >/dev/null
export PGPASSWORD=scratch-u7c
"$PG/psql" -h "$base" -U postgres -qAt -c 'CREATE DATABASE chronicle'
run() { "$PG/psql" -h "$base" -U postgres -d chronicle -qAt -v ON_ERROR_STOP=1 "$@" >/dev/null; }
# The table of the indexing preferences, which a start makes before migration 032
# (shared/service-auth/.../IndexingPreferences.scala:53-56).
run -c "CREATE TABLE IF NOT EXISTS ponygirls_indexing_preferences(service text NOT NULL, owner_key text NOT NULL CHECK(owner_key ~ '^[0-9a-f]{64}\$'), user_choice boolean, admin_override boolean, epoch bigint NOT NULL CHECK(epoch>=0), PRIMARY KEY (service,owner_key))"
# The order of a start (PostgresLifecycle.scala:250-271). Not applied: 017 (a trigger of writes), 034 and 036 (which a
# start applies under conditions of its own); none of them is read by the count.
for f in 001.sql 002.sql 003_index_progress.sql 004_collector_progress.sql 005_static_tokens.sql \
  006_archive_projection.sql 007_owner_profiles.sql 008_problem_passages.sql 009_transient_security_epoch.sql \
  010_index_checkpoints.sql 011_context_coverage.sql 012_reindex_cohorts.sql 013_revision_bindings.sql \
  014_renewable_sessions.sql 015_annotation_attempts.sql 020_persistent_sessions.sql 021_model_identity_retired.sql \
  022_passage_formats_retired.sql 024_epoch_layout.sql 025_uploads.sql 026_staged_generations.sql \
  027_window_reuse.sql 028_generation_lineage.sql 029_transient_failures.sql 030_operate_jobs.sql \
  031_annotation_provenance.sql 032_indexing_eligibility.sql 033_claim_order.sql 037_embedding_manifests.sql \
  038_embedding_part_index.sql 039_chunk_vector_nullable.sql 040_embedding_space_change.sql; do
  run -f "$root/chronicle/migrations/$f" || { echo "migration $f failed" >&2; exit 1; }
done
echo "$base"
