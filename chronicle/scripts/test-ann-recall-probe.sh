#!/usr/bin/env bash
# On demand (not part of verify): the recall probe (ann-recall-probe.py, ann-recall-probe.md) on an embedding space of
# the stored form `text` (StoredVector.scala), against an owned PostgreSQL cluster and the native server built from
# this tree. Run it when the semantic leg's statement, the stored forms or the probe change, and before the probe is
# used on a deployment, with the native server of the release that is deployed there: the probe's leg is a copy of the
# service's statement, and between runs of this check nothing notices that the two have come apart.
#
# The cluster is made as the check of the semantic legs' budget makes one of the form `text` (ann-budget.py): the
# server's first start makes the schema and registers the configured space, in the form `text`, with its two tables
# and its index; the server indexes and publishes one session through a loopback stub model; the rest of the archive is
# planted in SQL (about 135,000 pieces of 256 dimensions, a vector for each text of an owner in the space's vector
# table and a reference for each piece). Of them are not to be found by the reader, and are planted nearer its
# queries than what is, or on a text that a piece to be found holds: the sessions of an owner outside the reader's
# groups, of a member who is no enabled user, of a member whose indexing is off, a purged session, the rows of a
# generation that is not the published one and of a lineage's range that its published version no longer holds, and
# a session under a profile of another embedding space. Twenty texts are held by more than 100 pieces to be found, of
# several sessions and two owners, so that the 100th nearest piece of a query near one is inside a run of equal
# distances.
#
# What is asserted (test-ann-recall-probe.py, `check`):
#   the leg         every leg that the probe sent is, in the cluster's log, the statement that the server sent for an
#                   MCP search of the reader by meaning, to the character through the service's relation `ranked`,
#                   with no table named after it, under the service's settings of the index scan; under each value of
#                   the deployment's `indexing.defaultEnabled` (the one literal of the statement that the probe is
#                   told: --indexing-default), for a reader who has a member with its indexing off;
#   who and what    the visible pieces that the probe counts, the texts that it draws its queries from, and for each
#                   query its exact nearest 100 pieces, in their order and with their distances, are those of this
#                   check's own ranking over its own table of what it planted to be found: for the reader under both
#                   defaults, and for an account whose every leg is short (the exact lists then come by the probe's
#                   ranking of the sessions' pieces, and by the read of the vector table otherwise; the probe holds
#                   the two equal for eight queries, --verify-exact); the read-only role that the probe connects as
#                   is given a float8 in 15 significant digits by default (extra_float_digits 0), which do not read
#                   back as the same number: the distances that the probe reads may not depend on it;
#   the gate        an after run on the unchanged archive reuses the baseline's queries and gives its values, and the
#                   comparison finds no defect; the comparison refuses a pair of two forms and names both, a pair
#                   under two defaults of an owner's indexing, and a pair of two readers, of whom it names neither; a
#                   run refuses a baseline of another form or space, a baseline of another reader (before anything is
#                   sent, and without that reader's id), a schema that contradicts the space's form, and a `text`
#                   space without --indexing-default;
#   the bounds      each statement of a run that reads a relation is sent in a transaction that began read-only,
#                   directly after its limit was set to no more than the statement limit, and under a budget below
#                   that limit to no more than the budget; the vector table is read in 16 block ranges, and after the
#                   first the screen has its seconds and the seconds projected for the others; where those are more
#                   than is left for them (the check leaves them a millisecond, by --exact-seconds) the run ends there
#                   (status 2, no file) with one range read and no more; more short legs than --max-short, a statement
#                   limit of a millisecond and a budget of 0.6 s end a run the same way, and so does a lock that a
#                   statement waits for (a second connection holds the vector index's; the run has --lock-seconds 1
#                   and does not end before the second has passed; the default of 5 s is asserted apart, of a run
#                   that names none); a limit below a millisecond, which would be sent as 0 and read as no limit,
#                   is refused before anything is sent, for each of the four limits; an account without a vector in
#                   the space is refused before any scan;
#   what is shown   nothing that a run printed holds a UUID, a vector, a word or a key of a planted text, or an
#                   account other than its reader;
#   what is logged  the cluster logs every statement of the probe's role, without the values of its parameters: no
#                   line that it has of the runs holds a vector, a distance or a UUID, so no statement has one in
#                   its text; and a statement that failed with parameters bound to it (the one that waited for the
#                   lock) is there without their values, although the role's default is to log them
#                   (log_parameter_max_length_on_error -1).
# An assertion prints `ok - …` or `not ok - …`; the check ends with a line of JSON, its counts, and fails if one failed.
# A run on 2026-12-13 (the native server of 74a2d5a33; beside other work on the host, at a 1-minute load of about 20):
# both steps in 155 s, the directory 1.4 GiB at their end. From the repository root:
#
#   nix develop .#chronicle --command bash -c '
#     # TMPDIR is short: the PostgreSQL sockets live in it. RECALL_PROBE_DATA_DIR is a new or empty directory for the
#     # cluster.
#     export TMPDIR=$(mktemp -d /tmp/recall-probe.XXXXXX)
#     RECALL_PROBE_DATA_DIR=/large/disk/recall-probe \
#     CHRONICLE_SERVER="$(nix build --no-link --print-out-paths .#chronicle.nativeArtifact)/libexec/chronicle-server" \
#       bash chronicle/scripts/test-ann-recall-probe.sh'
#
# The cluster and the server are stopped at the end of each step; RECALL_PROBE_DATA_DIR is left for the caller to
# remove. Over a directory that `build` has filled, `python3 chronicle/scripts/test-ann-recall-probe.py check` runs the
# assertions again (CHRONICLE_SERVER is not read then).
set -euo pipefail
: "${CHRONICLE_SERVER:?set CHRONICLE_SERVER to the native server executable built from this tree}"
: "${POSTGRES_HOME:?run inside nix develop .#chronicle (PostgreSQL 18 with pgvector)}"
: "${RECALL_PROBE_DATA_DIR:?set RECALL_PROBE_DATA_DIR to a new or empty directory on a disk with ≥ 5 GB free}"
cd "$(dirname "$0")/../.."
python3 chronicle/scripts/test-ann-recall-probe.py build
python3 chronicle/scripts/test-ann-recall-probe.py check
