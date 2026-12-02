#!/usr/bin/env bash
# The suites of Chronicle's ClickHouse storage (chronicle.storage.clickhouse): the ClickHouse legs of the contract suites
# and what only that store has, against a ClickHouse server this run owns. Run from anywhere:
#   in the pinned shell (nix develop .#chronicle or .#backend): a process of the flake's nixpkgs binary (CLICKHOUSE_BIN);
#   with --docker: a container of the official image of the same version (development).
# The other suites of the server, in memory and on PostgreSQL, are chronicle/scripts/test-postgres.sh.
# JUnit XML lands in chronicle/target/test-reports; scripts/junit-gate.py fails the run on any failure, error or skip
# and on an empty run.
set -euo pipefail
cd "$(dirname "$0")/../.."
usage='Usage: chronicle/scripts/test-clickhouse.sh [--docker]'
owner=()
if (( $# == 1 )) && [[ $1 == --docker ]]; then owner=(--docker); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#chronicle), or pass --docker}"; fi
mkdir -p chronicle/target/validation-runs
report=$(mktemp -d "$PWD/chronicle/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
xml=chronicle/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Chronicle on ClickHouse test report: $report"
status=0
python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh 'chronicleServer/ClickHouseSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
