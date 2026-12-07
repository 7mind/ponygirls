#!/usr/bin/env bash
# Acceptance runs of the ingest limits (docs/drafts/20261121-0055-ingest-limits-spec.md §9; U8's runs A, B, D, E of the
# append-only ingest extended), on demand, not part of verify. The native server built from this tree in `serve` (normal
# indexing workers) at the default bounds: -XX:MaxHeapSize=6871947673 (the 8 GiB container's native default), the default
# indexing budget, the deployment limits (maxFileBytes 8 GiB, maxMessages 2,000,000, maxRecordBytes 32 MiB, maxBodyBytes
# 256 MiB, maxRawReadBytes default), -XX:+PrintGC, GET /api/versions probed every 100 ms from before the start to the stop
# (asserted: every answer 200 within 1 s of monotonic time, never more than 200 ms without a probe, the probe alive at the
# stop); PostgreSQL with production's current settings applied and checked (service role: statement_timeout 30 s,
# lock_timeout 35 s, idle_in_transaction_session_timeout 60 s, work_mem 64 MB, the team deployment's by its chart and the
# operations text, where the repository's PostgreSQL module defaults to 4 MB; max_wal_size 1 GB); the collector built from
# this tree with --max-old-space-size=256 and --trace-gc straight to the server (asserted: --once exits 0 and leaves no
# report-failed diagnostic); the CLI built from this tree, every call's peak RSS recorded; a loopback stub model server
# (768 dimensions); synthetic Pi sessions generated in a private temporary directory; the owned database only. Every
# assertion prints `ok - …`; the last line is a JSON summary with wall time, WAL, disk and the peak heaps and RSS. The
# wall-time and disk budgets below are assertions (disk: the cluster and the run's directory with the fixtures, sampled
# every 10 s and once at the end). Exit 1 on any failed assertion; exit 3 (`incomplete`) when a leg of the stage could
# not run with these binaries (`not run - …` lines: e.g. a CLI without `raw --output`, a collector without the incremental
# append); legs of a later stage are listed as outside the stage.
#   A  A′ 1,000,000,000 raw bytes uploaded as a replacement (WAL per raw byte reported), +5 % as an append (incremental,
#      parsing the delta, collector CPU ≤ 10 s), the maxFileBytes boundary (413 above it), a 16 MiB session indexing, the
#      head's indexing verdict, reads (pages, locate, context, Find, Archive search ≤ 1.0 s as the median of three CLI
#      calls, GetRaw too-large), the raw
#      downloads (a streaming cookie client, `chronicle raw --output FILE` and `--output -` with peak RSS ≤ 128 MB, the
#      dashboard's link in Chromium with the page's JS heap ≤ 64 MB; each byte-exact); then the S2 -> S1 rollback
#      (down-025-uploads.sql, the S1 server CHRONICLE_S1_SERVER with workers): the same verdicts. ≤ 4 h, ≤ 50 GB.
#   B  B′ 4,400,000,000 raw bytes with records of 9-20 MiB (large parts), appended to; raw_bytes > 2^32 exact; pages
#      holding the large records through the CLI and the browser protocol; Archive search ≤ 1.0 s and within 0.2 s of an
#      A run's (UPLOAD_BOUNDS_COMPARE_A=its output); the downloads as in A (≥ 4 GiB); the head's indexing verdict while
#      four other sessions index; stage l5 (B″): then a ≈ 1 % append (+44,000,000 bytes with a 10 MiB record and a marker)
#      to the indexed head, published incrementally: from before the upload to the end of the retirement every generation
#      table's inserted/updated/deleted tuples and the model calls within the tail (none of the open passage rewritten),
#      WAL, lag from the commit to the switch, peak heap, no semantic search unavailable meanwhile; the marker found by a
#      chunk of the new tail at the new revision, the chunk page at the new end, the prefix's pages and hits unchanged;
#      semantic and hybrid search, CLI and MCP, find the session first. ≤ 16 h, ≤ 130 GB: run it with the data root below
#      and a long wrapper timeout. UPLOAD_BOUNDS_KEEP=1 keeps the indexed state after B5 in the data root (snapshot/: the
#      cluster copied while stopped, the run's directory run/ with its session files hard-linked, the fixture's state;
#      ≈ the cluster's size again) and the final cluster (final-<time>/); UPLOAD_BOUNDS_RESUME=1 with the same data root
#      restores the snapshot into the wrapper's new cluster (the session files truncated to their kept sizes) and runs
#      only B6-B8.
#   D  a 2 MB session grows by six appends while its jobs run (stub annotation delay 1 s per window) and ends indexed at
#      its head; jobs and windows spent; stage l5 (D′): annotation calls at most the head's windows plus two per later
#      complete job, the first publication a root and every later one incremental. ≤ 30 min.
#   E  gate O (scripts/test-main-collector.sh) against this tree's server, heaps bounded and the server probed; then the raw
#      read compatibility (scripts/test-raw-compat.sh: BASE_SERVER and BASE_CLI of 66fce48e) on the same database. ≤ 15 min.
#   H  (stage l5) a 1 GiB session indexed as a root, then 10 appends of +0.5 % each published incrementally: per revision rows
#      written, every generation-table write and model call bounded by the addition and the passage open at the cut, WAL,
#      lag and writes not growing across the versions; then the head republished twice as a root (RetryJob,
#      incrementalPublication=false on another server; the second root is the ANN baseline). Against both roots: the stored
#      content (visible indexed rows) and the exact nearest-neighbour answers (index scans disabled) are equal, lexical
#      answers and pages too; the incremental head's ANN recall (semantic and hybrid) is not below the roots'; each
#      head's database is kept as a dump under the data root (not removed). ≤ 9 h, ≤ 60 GB (the dumps not counted).
#      In the stored form of the embedding space's vectors that UPLOAD_BOUNDS_FORM names, which has no default
#      (chronicle/server/src/main/scala/chronicle/StoredVector.scala), with the same assertions in both, each over that
#      form's rows:
#        piece  a vector in each chunk's row and in each search row, the vector index over the search rows. The space's
#               row is written before the first start as the release before the forms registered one: the form of every
#               deployed archive until its first model change. A retirement clears the vector of each superseded piece.
#        text   one 2-byte vector for each distinct text of an owner in the space's own table, which the space's own
#               index is over, and a reference for each piece: the space as a start registers it (nothing is written
#               before the first start). The stored content compares each piece's reference and the stored vector of
#               its text; the exact answers and the ANN leg take the query's vector as the server converts it. The
#               accounting has the space's two tables and the queue of the keys to erase beside the generation tables;
#               after each append's retirement, and before a head is measured, the leg waits until the server's upkeep
#               (a pass a minute) has taken the queued keys; the vector table's write counts are asserted over each
#               append's window (no update, no delete) and over each root's (no insert either); the three heads have
#               the same vector rows.
#   G  the 1 GiB session grows by 20 appends of +0.5 % (each incremental; collector CPU per append), then a same-length
#      in-place edit of a line in the middle plus an append: a replacement (source-prefix-changed) whose archive equals the
#      file. The initial 1 GiB upload ≤ 30 min, the growth with the edit ≤ 30 min, the run ≤ 1 h; ≤ 25 GB.
# One run per invocation. The owned-database wrapper stops its command after an hour unless given
# --child-timeout-seconds=N (at most 86400); A and B need more. Large data (the cluster's data directory through the
# wrapper's --data-root, the fixtures, collector state and downloads through UPLOAD_BOUNDS_DATA_ROOT; the harness checks
# both are the same place) goes under the run's directory in the ingest-c scratch area; sockets stay in the short TMPDIR.
# From the repository root (S1 tip 7bc75834 = agent/ingest-b-s1: the rollback binary of A):
#
#   nix develop .#chronicle --command bash -c '
#     export TMPDIR=$(mktemp -d /tmp/upload-bounds.XXXXXX)    # short: PostgreSQL and Chromium socket paths
#     export UPLOAD_BOUNDS_DATA_ROOT=/mnt/dev-data/pavel-legacy-rehearsal/scratch-ingest-c/ACC.<run>    # mkdir -p first
#     CHRONICLE_SERVER="$(nix build --no-link --print-out-paths .#chronicle.nativeArtifact)/libexec/chronicle-server" \
#     CHRONICLE_S1_SERVER="$(nix build --no-link --print-out-paths "git+file://$PWD?rev=7bc75834ffc86edd2480372e4e693cafeb91fa41#chronicle.nativeArtifact")/libexec/chronicle-server" \
#     CHRONICLE_COLLECTOR="$(nix build --no-link --print-out-paths .#chronicle-collector)" \
#     CHRONICLE_CLI="$(nix build --no-link --print-out-paths .#chronicle-cli)/bin/chronicle" \
#     CHRONICLE_WEB_ROOT="$(nix build --no-link --print-out-paths .#chronicle.web)/share/chronicle/web" \
#     CHRONICLE_CHROMIUM="$(nix build --no-link --print-out-paths --inputs-from . nixpkgs#chromium)/bin/chromium" \
#     MAIN_COLLECTOR="$(nix build --no-link --print-out-paths "git+file://$PWD?rev=0aedcfa8bcdbfd93610ba63b3836384240538b83#chronicle-collector")/bin/chronicle-collector" \
#     BASE_SERVER="$(nix build --no-link --print-out-paths "git+file://$PWD?rev=66fce48e651758158e6df8bee4d6ed443160421c#chronicle.nativeArtifact")/libexec/chronicle-server" \
#     BASE_CLI="$(nix build --no-link --print-out-paths "git+file://$PWD?rev=66fce48e651758158e6df8bee4d6ed443160421c#chronicle-cli")/bin/chronicle" \
#     "$(nix build --no-link --print-out-paths .#service-test-fixture-tools)/bin/with-service-postgres" --child-timeout-seconds=21600 \
#       --data-root="$UPLOAD_BOUNDS_DATA_ROOT" \
#       nice -n 10 bash chronicle/scripts/test-upload-bounds.sh A|B|D|E|G|H'
#
# For H the command above also takes UPLOAD_BOUNDS_STAGE=l5 (the leg is of that stage), UPLOAD_BOUNDS_FORM=piece or text,
# and the wrapper's --child-timeout-seconds=86400 (the leg ran 13 h 30 min at its own size).
# CHRONICLE_S1_SERVER is needed by A only, MAIN_COLLECTOR, BASE_SERVER and BASE_CLI by E only, CHRONICLE_COLLECTOR by A, B, D, G and H; without
# CHRONICLE_WEB_ROOT and CHRONICLE_CHROMIUM the dashboard download of A and B is `not run`. UPLOAD_BOUNDS_FORM=piece|text is
# H's stored form (above; required, no default); A, B and E are of the form piece and refuse text, D and G state no form
# and refuse any; the form is in the run's summary. UPLOAD_BOUNDS_STAGE=prefix
# (default; L4, L1, L3, L6, L2) or l5 (streamed indexing as well) selects the stage the run accepts: a run of stage l5
# reports the L5 legs whose assertions are not written yet as `not run` (incomplete), a prefix run lists them as outside it.
# UPLOAD_BOUNDS_EVIDENCE=DIR keeps the server logs, probe samples, collector output and Chromium's log;
# UPLOAD_BOUNDS_PROXY=1 puts U8's logging proxy between collector and server (diagnostic: status and time of every
# request). To try the harness (not an acceptance run): UPLOAD_BOUNDS_SCALE=0.01 shrinks the fixtures, the raw read
# bound and the indexing budget (leg H: at 0.01 none of the ten appends writes pieces of the open passage again, at
# 0.0101 four do, by where the stub's passages fall); UPLOAD_BOUNDS_D_DELAY=0.3 shortens D's annotation delay.
set -euo pipefail
usage='Usage: chronicle/scripts/test-upload-bounds.sh A|B|D|E|G|H'
[[ $# == 1 && $1 =~ ^[ABDEGH]$ ]] || { echo "$usage" >&2; exit 2; }
: "${CHRONICLE_SERVER:?set CHRONICLE_SERVER to the native server executable built from this tree}"
: "${CHRONICLE_CLI:?set CHRONICLE_CLI to the chronicle CLI built from this tree}"
: "${PONYGIRLS_OWNED_FIXTURE_ROOT:?run via the owned with-service-postgres wrapper}"
case $1 in
  A) : "${CHRONICLE_S1_SERVER:?set CHRONICLE_S1_SERVER to the native server of the S1 tip 7bc75834 (the rollback binary)}" ;;
  E) : "${MAIN_COLLECTOR:?set MAIN_COLLECTOR to the chronicle-collector executable built from main 0aedcfa8}"
     : "${BASE_SERVER:?set BASE_SERVER to the server executable built from 66fce48e (test-raw-compat.sh)}"
     : "${BASE_CLI:?set BASE_CLI to the chronicle CLI built from 66fce48e (test-raw-compat.sh)}" ;;
  H) : "${UPLOAD_BOUNDS_FORM:?set UPLOAD_BOUNDS_FORM to piece or text, the stored form of the embedding space that the leg runs in (no default)}" ;;
esac
[[ $1 == E ]] || : "${CHRONICLE_COLLECTOR:?set CHRONICLE_COLLECTOR to the chronicle-collector package built from this tree}"
cd "$(dirname "$0")/../.."
exec python3 chronicle/scripts/upload-bounds.py "$1"
