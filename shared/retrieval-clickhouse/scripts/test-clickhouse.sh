#!/usr/bin/env bash
# Full suites of shared/retrieval-clickhouse (the contract suites of the retrieval index on ClickHouse, and what only
# this store has) against a ClickHouse server this run owns. Run from anywhere:
#   in the pinned shell (nix develop .#backend or .#chronicle): a process of the flake's nixpkgs binary (CLICKHOUSE_BIN);
#   with --docker: a container of the official image of the same version (development).
# scripts/junit-gate.py fails the run on any failure, error or skip and on an empty run.
set -euo pipefail
cd "$(dirname "$0")/../../.."
usage='Usage: shared/retrieval-clickhouse/scripts/test-clickhouse.sh [--docker]'
owner=()
if (( $# == 1 )) && [[ $1 == --docker ]]; then owner=(--docker); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
mkdir -p shared/retrieval-clickhouse/target/validation-runs
report=$(mktemp -d "$PWD/shared/retrieval-clickhouse/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
if [[ -d shared/retrieval-clickhouse/target/test-reports ]]; then
  mv shared/retrieval-clickhouse/target/test-reports "$report/previous-test-reports"
fi
echo "Retrieval on ClickHouse test report: $report"
status=0
python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh 'retrievalClickhouse/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" shared/retrieval-clickhouse/target/test-reports || status=1
exit "$status"
