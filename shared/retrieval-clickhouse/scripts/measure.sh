#!/usr/bin/env bash
# The latencies the module's README states, taken against a ClickHouse server this run owns (MeasureLatency, test
# sources): the units of one small source's way into the index, and the three query modes over a corpus.
#   shared/retrieval-clickhouse/scripts/measure.sh [--docker] DIMENSIONS SOURCES CHUNKS WORDS ROUNDS
# for example `768 1000 3 150 50`. In the pinned shell (nix develop .#backend or .#chronicle), or with --docker.
set -euo pipefail
cd "$(dirname "$0")/../../.."
usage='Usage: shared/retrieval-clickhouse/scripts/measure.sh [--docker] DIMENSIONS SOURCES CHUNKS WORDS ROUNDS'
owner=()
if (( $# >= 1 )) && [[ $1 == --docker ]]; then owner=(--docker); shift; fi
if (( $# != 5 )); then echo "$usage" >&2; exit 2; fi
for argument in "$@"; do [[ $argument =~ ^[0-9]+$ ]] || { echo "$usage" >&2; exit 2; }; done
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
exec python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh "retrievalClickhouse/Test/runMain ponygirls.retrieval.clickhouse.MeasureLatency $*"
