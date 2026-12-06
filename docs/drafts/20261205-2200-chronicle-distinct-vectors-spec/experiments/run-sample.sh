#!/usr/bin/env bash
# Unit SV0: measurements M2 to M7 on the benchmark's sample, one run, in this order. The files given are the team's
# private data: they are read by the server of the unit's own cluster, and this run prints and writes counts, sizes,
# the names of plans' nodes and times only. Inside `nix develop .#chronicle`, SV0_DIR set to the unit's directory:
#   run-sample.sh INDEX_DIRECTORY OUT          (INDEX_DIRECTORY holds pieces.copy, queries.copy and reference.copy)
# The cluster in SV0_DIR is removed and made again with the settings the index benchmark used (unit B2,
# scripts/embedding-benchmark/index_bench.py:43-57), so that today's form here is that report's `ann768`. Two index
# builds over 768 dimensions and one over 256, each with four workers beside its leader; then one client. A build and
# every timed set start only at a 1-minute load below 50: this script looks every minute for at most 30 minutes and
# measure.py for at most 90; a set that could not start is recorded as not measured. Before M5 one checkpoint writes
# the cluster's changed pages, so that M5's write-ahead log holds the full pages a production server writes at a
# page's first change after a checkpoint. (On 2026-12-06 those pages, 11.9 GiB, had been written by a checkpoint
# that dropping M1's scratch database forced; README.md says how the run went.)
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
index=${1:?the directory of the prepared set}; out=${2:?output directory}
load() { cut -d' ' -f1-3 /proc/loadavg; }
step() { echo "# $(date -u +%Y-%m-%dT%H:%M:%SZ) $1; load $(load)"; }
admitted() { for look in $(seq 0 30); do awk '{ exit !($1 < 50) }' /proc/loadavg && return 0; [ "$look" -lt 30 ] && sleep 60; done; return 1; }
q() { "$here/cluster.sh" psql -d sample -v ON_ERROR_STOP=1 "$@"; }
admitted || { echo "the 1-minute load stayed at 50 or above for 30 minutes ($(load)): nothing started" >&2; exit 3; }
mkdir -p "$out"
step "cluster"
"$here/cluster.sh" destroy
"$here/cluster.sh" init "shared_buffers = 24GB" "huge_pages = off" "fsync = off" "synchronous_commit = off" "full_page_writes = off" \
  "wal_level = minimal" "max_wal_senders = 0" "max_wal_size = 256GB" "checkpoint_timeout = 1d" "autovacuum = off" \
  "maintenance_work_mem = 16GB" "max_parallel_maintenance_workers = 4"
"$here/cluster.sh" start
"$here/cluster.sh" psql -d postgres -c "CREATE DATABASE sample"
step "load"
q -At -v pieces_copy="$index/pieces.copy" -v queries_copy="$index/queries.copy" -v reference_copy="$index/reference.copy" -f "$here/load-sample.sql"
admitted || { step "the load stayed at 50 or above for 30 minutes: the forms were not built, nothing was measured"; "$here/cluster.sh" stop; exit 3; }
step "forms (each 'Time:' line is a statement of forms.sql in its order: the two unique indexes, the index of today's form, BEGIN, the vector table, its rows, COMMIT, its index, then the small tables)"
q -f "$here/forms.sql"
step "prewarm"
q -At -f "$here/prewarm.sql"
step "m2"
python3 "$here/measure.py" sample "$out" m2 --thin 5 >"$out/m2.txt"
if python3 -c 'import json, sys; sys.exit(0 if json.load(open(sys.argv[1]))["every_plan_of_the_new_form_is_the_ordered_scan"] else 1)' "$out/m2.json"; then
  step "m2: every plan of the form text is the ordered scan of the texts' index; the fallback is not measured"
else
  step "m2: a plan of the form text is not the ordered scan of the texts' index; the fallback 4b"
  python3 "$here/measure.py" sample "$out" m2 --thin 5 --new-form text4b >"$out/m2-text4b.txt"
fi
step "m3"; python3 "$here/measure.py" sample "$out" m3 >"$out/m3.txt"
step "m4"; python3 "$here/measure.py" sample "$out" m4 >"$out/m4.txt"
step "m7"; python3 "$here/measure.py" sample "$out" m7 >"$out/m7.txt"
step "m6"; python3 "$here/measure.py" sample "$out" m6 >"$out/m6.txt"
step "m5, several sessions"; "$here/m5-concurrency.sh" sample >"$out/m5-concurrency.txt"
step "checkpoint (writes every changed page of the cluster once), with full pages in the write-ahead log from here on, as a production server has"
q -At -c "ALTER SYSTEM SET full_page_writes = on" -c "SELECT pg_reload_conf()" >/dev/null; sleep 2; q -At -c "CHECKPOINT"
step "m5, the write path"
python3 "$here/measure.py" sample "$out" m5 >"$out/m5.txt"
step "stop"
"$here/cluster.sh" stop
step "done"
