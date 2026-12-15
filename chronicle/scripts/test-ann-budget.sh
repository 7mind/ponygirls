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
# before its first phase, and ends where it is another.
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
# and in each state seven requests are made: a semantic and a hybrid search and a search under each of two project
# filters through MCP (a project of 10 sessions and 1,000 pieces, "the project filter" below; and one of 300 sessions
# and 30,000 pieces, "the medium project"), and Archive search, the Archive's list and the Archive's list under the
# project filter through the browser protocol. What is asserted of their answers:
#   semantic, Archive search, the list   the complete window or `unavailable`, never a short one: a total of at least
#                nine tenths of the sessions of the exact nearest visible chunks (for semantic also 18 of the first
#                20 of those sessions among its hits), or the failure `unavailable`;
#   hybrid       it answers, or fails `unavailable`; its answer is compared with nothing;
#   the project filter, and the list under it   exactly the sessions of the filter's exact window; neither may fail;
#   the medium project   its 20 hits are the first 20 sessions of the filter's exact window; it may not fail.
# Archive search (the web's Search) is answered by clauses through the retrieval of pieces, as the searches through MCP
# are; the list is the request that reaches the Archive's own operand statements, and the list under the project filter
# the one that reaches their exact leg. The script sends no statement of a vector leg: that the planted entries crowd
# the product's leg it reads from the server log of its cluster, which has every statement of the service's role (the
# script is its server's only client, one request at a time). For each request the statements of a vector leg that the
# service sent, up to the end of the request's transaction in the log, must be what SemanticLeg gives: before the
# entries each leg once through the index, no count, no second execution; with them the leg through the index, the
# count of its visible set and the leg through the index again, the second pass, under two scan settings
# (hnsw.max_scan_tuples, hnsw.scan_mem_multiplier) that are each larger than the ones the request's first pass ran
# under, as the log has both (the script holds no copy of their values; the pass's deadline is not read; the visible
# set of a request without a filter, the background's 300,000 pieces with the template's 100, is above the 250,000
# of SemanticLegBudget.exactPieces, and a visible set within that bound would have its leg ranked exactly after the
# count, which is not the sequence asserted here), and, where that pass did not fill the leg, the count
# once more and the leg exactly, whether the request is then answered or fails; under each project filter, in every
# state, through MCP the count and then the leg exactly, with no pass through the index (the medium project's 30,000
# pieces are within the 250,000 up to which a counted set is ranked exactly, SemanticLegBudget.exactPieces, and above
# the 20,000 of before 2026-12-09, when the count of such a filter was followed by the leg through the index), and of
# the list the same two statements, the count and then the leg exactly, with no pass through the index: the project is
# a required field of the list's expression, under which its operand is counted before it is ranked (the list without
# a filter keeps the walk first, as the requests without a filter above). A statement that reads what a leg reads and
# that the script cannot name fails the
# request's assertion, as a missing one does and a transaction without its end in the log, so a fixture that does not
# crowd the leg fails it: with N = 20,000 (form piece, 64MB, 2026-12-08) every first pass came back full and the eight
# assertions of the two crowded states failed. The budget and the assertions are the same in the four runs.
# An assertion prints `ok - <form>, work_mem <memory>, …` or `not ok - …`; a run that ends normally prints a line of
# JSON, its summary, at its end, and one that an error ends (a server log that cannot be read) prints none; the script
# fails if a run fails, and a run that fails does not keep the others from running.
# The four runs with the native server on 2026-12-08, on a tree whose bound of the exact ranking was the 20,000
# pieces of that tree's CandidatePolicy.exactScanChunks, not the 250,000 named above
# (N = 220,000; beside other work on the host; a run's directory by `du` at the run's end): under 64MB 440 s and
# 11.7 GiB for the form piece, 448 s and 6.9 GiB for the form text; under 4MB 434 s and 11.7 GiB, 468 s and 6.9 GiB.
# About 30 minutes and 37 GiB together. From the repository root:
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
