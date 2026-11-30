#!/usr/bin/env bash
# Full suites of shared/clickhouse-runtime against a ClickHouse server this run owns. Run from anywhere:
#   in the pinned shell (nix develop .#backend or .#chronicle): a process of the flake's nixpkgs binary (CLICKHOUSE_BIN);
#   with --docker: a container of the official image of the same version (development).
# scripts/junit-gate.py fails the run on any failure, error or skip and on an empty run.
set -euo pipefail
cd "$(dirname "$0")/../../.."
usage='Usage: shared/clickhouse-runtime/scripts/test-clickhouse.sh [--docker]'
owner=()
if (( $# == 1 )) && [[ $1 == --docker ]]; then owner=(--docker); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
mkdir -p shared/clickhouse-runtime/target/validation-runs
report=$(mktemp -d "$PWD/shared/clickhouse-runtime/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
if [[ -d shared/clickhouse-runtime/target/test-reports ]]; then
  mv shared/clickhouse-runtime/target/test-reports "$report/previous-test-reports"
fi
echo "ClickHouse runtime test report: $report"
# The fixture's interlock first: the native server's process group is signalled only while its leader is unreaped.
python3 nix/tests/with-owned-clickhouse-test.py nix/tests/with-owned-clickhouse.py
status=0
python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh 'clickhouseRuntime/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" shared/clickhouse-runtime/target/test-reports || status=1
exit "$status"
