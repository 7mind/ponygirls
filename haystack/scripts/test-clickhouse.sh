#!/usr/bin/env bash
# The suites of Haystack's ClickHouse storage (haystack.storage.clickhouse): the ClickHouse legs of the contract suites
# and what only that store has, against a ClickHouse server this run owns. Run from anywhere:
#   in the pinned shell (nix develop .#backend or .#chronicle): a process of the flake's nixpkgs binary (CLICKHOUSE_BIN);
#   with --docker: a container of the official image of the same version (development).
# The other suites of the server, on memory and PostgreSQL, are haystack/scripts/test-postgres-scala.sh.
# JUnit XML lands in haystack/server/target/test-reports; scripts/junit-gate.py fails the run on any failure, error or
# skip and on an empty run.
set -euo pipefail
cd "$(dirname "$0")/../.."
usage='Usage: haystack/scripts/test-clickhouse.sh [--docker]'
owner=()
if (( $# == 1 )) && [[ $1 == --docker ]]; then owner=(--docker); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
mkdir -p haystack/target/validation-runs
report=$(mktemp -d "$PWD/haystack/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
xml=haystack/server/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Haystack on ClickHouse test report: $report"
status=0
python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh 'haystackServer/ClickHouseSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
