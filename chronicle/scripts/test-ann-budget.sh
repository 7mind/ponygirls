#!/usr/bin/env bash
# On demand (not part of verify): semantic legs crowded by ≥ 200,000 invisible index entries, at production scale and
# settings, through the native server built from this tree: once for each stored form of an embedding space's vectors
# (StoredVector.scala) under each of two regimes of the service role's work_mem, four runs, each on an owned PostgreSQL
# cluster of its own (the role's statement_timeout is production's 30 s in all four). The regimes, the deployment's
# first:
#   64MB   the team deployment's, by its chart and the operations text (chronicle/docs/operations.md, the place
#          index's "Memory": "Production's role has 64 MB");
#   4MB    the default of the repository's PostgreSQL module (nix/postgres/options.nix, workMem), which a deployment
#          through the module has unless it states another.
# Both, because the memory decides which of its two bounds ends a leg's first pass: the scan's memory is
# hnsw.scan_mem_multiplier (4, CandidatePolicy.scanMemoryMultiplier) times work_mem. Under 4MB that is 16 MB, which
# ends the walk of the vector index before hnsw.max_scan_tuples (200,000) can; under 64MB it is 256 MB, and the
# 200,000 entries end it. The invisible entries planted here are more than that bound. Before 2026-12-07 the check ran
# under 4MB alone, in both forms. A run sets the memory for the role, reads it back from a new session of the role
# before its first phase and in the session of its own statement of the first pass, and ends where it is another.
# The forms:
#   piece  a vector in each chunk and in each search row, the HNSW index over the search rows. The space's row is
#          written before the server's first start as the release before the forms registered one: the form of every
#          deployed archive until its first model change;
#   text   one vector for each text of an owner in the space's own vector table, which the space's HNSW index is over,
#          and a reference for each piece: the space as a start registers it. Every planted piece has a text of its own,
#          so the index has an entry for each piece, as in the form piece, and a planted vector is stored as the store
#          writes one (its unit vector in 2-byte floats; the specification of the stored vectors, section 17, A14),
#          by PostgreSQL's arithmetic of that conversion: the value that the index of the form piece is given of it.
# A cluster holds a 300,000-row background archive (one server-indexed template session cloned in SQL; synthetic topic
# vectors from a loopback stub model) and the form's HNSW index; then
#   uncommitted  N search rows nearer the query than every visible row, inserted by open transactions (a publication in
#                flight), and
#   dead         the same rows rolled back (dead until VACUUM, as retired rows),
# and in each state semantic, hybrid and project-filtered searches through MCP and Archive search through the browser
# protocol must answer the complete window (compared with the exact nearest visible chunks) or fail `unavailable`,
# never a short one; the leg's first pass alone (production budget, by SQL, as the service's role) shows the shortfall
# it repairs. The budget and the assertions are the same in the four runs. Every assertion prints
# `ok - <form>, work_mem <memory>, …`; each run ends with a line of JSON, its summary; the script fails if a run fails,
# and a run that fails does not keep the others from running. With the native server on 2026-12-07 (N = 220,000,
# beside other work on the host), under 64MB: 448 s and 13.6 GB for the form piece, 481 s and 8.4 GB for the form
# text. Under 4MB, of earlier runs: about 5 minutes and 12 GB for the form piece (2026-11), and 8 GB for the form
# text, which was not timed with the native server (2026-12). The four runs' directories together are about 45 GB.
# From the repository root:
#
#   nix develop .#chronicle --command bash -c '
#     export TMPDIR=$(mktemp -d /tmp/ann-budget.XXXXXX)        # short: the PostgreSQL sockets live here
#     ANN_DATA_DIR=/large/disk/ann-budget \                      # new or empty directory for the clusters
#     CHRONICLE_SERVER="$(nix build --no-link --print-out-paths .#chronicle.nativeArtifact)/libexec/chronicle-server" \
#       bash chronicle/scripts/test-ann-budget.sh'
#
# ANN_INVISIBLE_ROWS (default 220000) sets N. ANN_WORK_MEMS (default "64MB 4MB") names the regimes to run, in that
# order: one of them alone where the four runs do not fit one sitting, both forms under it. Each cluster and server is
# stopped at the end of its run; ANN_DATA_DIR, with a directory for each run (`<form>-<memory>`), is left for the
# caller to remove.
set -euo pipefail
: "${CHRONICLE_SERVER:?set CHRONICLE_SERVER to the native server executable built from this tree}"
: "${POSTGRES_HOME:?run inside nix develop .#chronicle (PostgreSQL 18 with pgvector)}"
: "${ANN_DATA_DIR:?set ANN_DATA_DIR to a new or empty directory on a disk with ≥ 50 GB free}"
cd "$(dirname "$0")/../.."
# The four runs, the deployment's regime first, each to its end: a run that fails does not keep the others from
# running, and fails the script.
status=0
for memory in ${ANN_WORK_MEMS:-64MB 4MB}; do
  for form in piece text; do
    python3 chronicle/scripts/ann-budget.py "$form" "$memory" || status=1
  done
done
exit "$status"
