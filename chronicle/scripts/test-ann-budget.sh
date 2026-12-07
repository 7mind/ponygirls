#!/usr/bin/env bash
# On demand (not part of verify): semantic legs crowded by ≥ 200,000 invisible index entries, at production scale and
# settings, through the native server built from this tree, once for each stored form of an embedding space's vectors
# (StoredVector.scala), each form on an owned PostgreSQL cluster of its own (the role settings of production:
# statement_timeout 30 s, work_mem 4 MB):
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
# never a short one; the leg's first pass alone (production budget, by SQL) shows the shortfall it repairs. The budget
# and the assertions are the same in both forms. Every assertion prints `ok - <form>, …`; each form ends with a line of
# JSON, its summary; the run fails if a form fails, and a form that fails does not keep the other from running. About
# 5 minutes and 12 GB for the form piece (N = 220,000; 2026-11); 8 GB more for the form text, which was not timed with
# the native server (2026-12). From the repository root:
#
#   nix develop .#chronicle --command bash -c '
#     export TMPDIR=$(mktemp -d /tmp/ann-budget.XXXXXX)        # short: the PostgreSQL sockets live here
#     ANN_DATA_DIR=/large/disk/ann-budget \                      # new or empty directory for the clusters
#     CHRONICLE_SERVER="$(nix build --no-link --print-out-paths .#chronicle.nativeArtifact)/libexec/chronicle-server" \
#       bash chronicle/scripts/test-ann-budget.sh'
#
# ANN_INVISIBLE_ROWS (default 220000) sets N. Each cluster and server is stopped at the end of its form; ANN_DATA_DIR,
# with a directory for each form, is left for the caller to remove.
set -euo pipefail
: "${CHRONICLE_SERVER:?set CHRONICLE_SERVER to the native server executable built from this tree}"
: "${POSTGRES_HOME:?run inside nix develop .#chronicle (PostgreSQL 18 with pgvector)}"
: "${ANN_DATA_DIR:?set ANN_DATA_DIR to a new or empty directory on a disk with ≥ 30 GB free}"
cd "$(dirname "$0")/../.."
# Both forms, each to its end: a form that fails does not keep the other from running, and fails the run.
status=0
for form in piece text; do
  python3 chronicle/scripts/ann-budget.py "$form" || status=1
done
exit "$status"
