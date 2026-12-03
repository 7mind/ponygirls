#!/usr/bin/env bash
# What the module's README states of the embedding worker's units, taken against a ClickHouse server this run owns
# (MeasureQueue, test sources): a poll that finds nothing due, a claim, an acceptance and a publication over a
# namespace whose sources were all embedded before, and the poll and the claim as they were before a claim read the
# queue.
#   shared/retrieval-clickhouse/scripts/measure-queue.sh [--docker] SOURCES ROUNDS [BACKLOG]
# for example `100000 30 10000`: with BACKLOG, a claim is also measured beside that many queued jobs.
#   shared/retrieval-clickhouse/scripts/measure-queue.sh [--docker] pinned SOURCES ROUNDS
# for example `pinned 100000 30`: a poll and a claim in queues that hold jobs which cannot be claimed.
#   shared/retrieval-clickhouse/scripts/measure-queue.sh [--docker] call SOURCES ROUNDS
# for example `call 100000 30`: the worker's poll as the store's own claim (RetrievalStore.claim) beside the same poll
# in a unit of the caller, without and with a job that cannot be claimed before the history; and a claim, the look
# and the unit that writes timed apart. In the pinned shell (nix develop .#backend or .#chronicle), or with --docker.
set -euo pipefail
cd "$(dirname "$0")/../../.."
usage='Usage: shared/retrieval-clickhouse/scripts/measure-queue.sh [--docker] SOURCES ROUNDS [BACKLOG] | [--docker] pinned|call SOURCES ROUNDS'
owner=()
if (( $# >= 1 )) && [[ $1 == --docker ]]; then owner=(--docker); shift; fi
if (( $# != 2 && $# != 3 )); then echo "$usage" >&2; exit 2; fi
section=()
if [[ $1 == pinned || $1 == call ]]; then section=("$1"); shift; if (( $# != 2 )); then echo "$usage" >&2; exit 2; fi; fi
for argument in "$@"; do [[ $argument =~ ^[0-9]+$ ]] || { echo "$usage" >&2; exit 2; }; done
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
exec python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh "retrievalClickhouse/Test/runMain ponygirls.retrieval.clickhouse.MeasureQueue ${section[*]} $*"
