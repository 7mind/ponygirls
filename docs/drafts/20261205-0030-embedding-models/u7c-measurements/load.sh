#!/usr/bin/env bash
# Unit U7c: loads the synthetic rows into the cluster of cluster.sh, with at most 4 processes. Usage: load.sh BASE HERE
set -euo pipefail
base=$1; here=$2
PG=${POSTGRES_HOME:-/nix/store/avwvm1l7jya4dlzcwi3b17wxl6yqv4aq-postgresql-and-plugins-18.7}/bin
export PGPASSWORD=scratch-u7c
p() { "$PG/psql" -h "$base" -U postgres -d chronicle -qAt -v ON_ERROR_STOP=1 "$@"; }
python3 "$here/generate.py" "$base/sessions.tsv" > "$base/sessions.summary"
# Run again after a stop, it keeps the base rows and loads the rest anew.
if [ "$(p -c "SELECT to_regclass('syn_sessions') IS NULL")" = t ]; then
  p -v part=base -v sessions="$base/sessions.tsv" -f "$here/generate.sql" >/dev/null
fi
p -c "SET session_replication_role=replica" -c "TRUNCATE ch_epoch_messages, ch_messages, ch_index_checkpoints, ch_index_checkpoint_refs" \
  -c "DELETE FROM ch_revisions r USING syn_sessions s WHERE s.kind='L' AND r.session_id=syn_id('s',s.i,0)" >/dev/null
for part in messages snapshots; do
  pids=()
  for shard in 0 1 2 3; do p -v part=$part -v shard=$shard -f "$here/generate.sql" >/dev/null & pids+=($!); done
  for pid in "${pids[@]}"; do wait "$pid"; done
done
p -v part=rest -f "$here/generate.sql" >/dev/null
p -c 'VACUUM (ANALYZE)' -c 'CHECKPOINT'
p -F ' ' -c "SELECT c.relname, c.reltuples::bigint, pg_size_pretty(pg_table_size(c.oid)) FROM pg_class c WHERE c.relname IN ('ch_sources','ch_revisions','ch_epoch_messages','ch_messages','ch_jobs','ch_generations','ch_generation_lineage','ch_index_checkpoints') ORDER BY 1"
