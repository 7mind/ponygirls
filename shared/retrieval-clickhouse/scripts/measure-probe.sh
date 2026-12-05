#!/usr/bin/env bash
# What the module's README states of the index's probe, taken against a ClickHouse server this run owns (MeasureProbe,
# test sources): the time of a probe and what the server reads for it, in a namespace of SOURCES sources of OWNERS
# owners, without account control and with it; and the end of a probe at a deadline it cannot meet.
#   shared/retrieval-clickhouse/scripts/measure-probe.sh [--docker] SOURCES OWNERS ROUNDS
# for example `100000 1000 7`. In the pinned shell (nix develop .#backend or .#chronicle), or with --docker.
set -euo pipefail
cd "$(dirname "$0")/../../.."
usage='Usage: shared/retrieval-clickhouse/scripts/measure-probe.sh [--docker] SOURCES OWNERS ROUNDS'
owner=()
if (( $# >= 1 )) && [[ $1 == --docker ]]; then owner=(--docker); shift; fi
if (( $# != 3 )); then echo "$usage" >&2; exit 2; fi
for argument in "$@"; do [[ $argument =~ ^[0-9]+$ ]] || { echo "$usage" >&2; exit 2; }; done
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
exec python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh "retrievalClickhouse/Test/runMain ponygirls.retrieval.clickhouse.MeasureProbe $*"
