#!/usr/bin/env bash
# What the module's README states of an index with a source for each message of a chat, taken against a ClickHouse
# server this run owns (MeasureScope, test sources): a query by words with the id prefixes of the asker's rooms and
# without them, and the purge of 256 neighbours in one call and source by source.
#   shared/retrieval-clickhouse/scripts/measure-scope.sh [--docker] SOURCES WORDS ROUNDS
# for example `100000 20 30`. In the pinned shell (nix develop .#backend or .#chronicle), or with --docker.
set -euo pipefail
cd "$(dirname "$0")/../../.."
usage='Usage: shared/retrieval-clickhouse/scripts/measure-scope.sh [--docker] SOURCES WORDS ROUNDS'
owner=()
if (( $# >= 1 )) && [[ $1 == --docker ]]; then owner=(--docker); shift; fi
if (( $# != 3 )); then echo "$usage" >&2; exit 2; fi
for argument in "$@"; do [[ $argument =~ ^[0-9]+$ ]] || { echo "$usage" >&2; exit 2; }; done
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
exec python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh "retrievalClickhouse/Test/runMain ponygirls.retrieval.clickhouse.MeasureScope $*"
