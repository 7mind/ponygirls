#!/usr/bin/env bash
# The suites of Blabber's ClickHouse storage (blabber.storage.clickhouse): the ClickHouse legs of the contract suites
# and what only that store has, against a ClickHouse server this run owns. Run from anywhere:
#   in the pinned shell (nix develop .#backend or .#chronicle): a process of the flake's nixpkgs binary (CLICKHOUSE_BIN);
#   with --docker: a container of the official image of the same version (development).
# The other suites of the server, in memory and on PostgreSQL, are blabber/scripts/test-postgres.sh.
# JUnit XML lands in blabber/server/target/test-reports; scripts/junit-gate.py fails the run on any failure, error or
# skip and on an empty run.
# The transfer cases use a PostgreSQL source owned by the same run.
set -euo pipefail
cd "$(dirname "$0")/../.."
usage='Usage: blabber/scripts/test-clickhouse.sh [--docker]'
owner=()
if (( $# == 1 )) && [[ $1 == --docker ]]; then owner=(--docker); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
if [[ -z "${PONYGIRLS_OWNED_FIXTURE_ROOT:-}" ]]; then
  fixture=$(nix build --no-link --print-out-paths .#service-test-fixture-tools)
  exec "$fixture/bin/with-service-postgres" bash blabber/scripts/test-clickhouse.sh "$@"
fi
mkdir -p blabber/target/validation-runs
report=$(mktemp -d "$PWD/blabber/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
xml=blabber/server/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Blabber on ClickHouse test report: $report"
status=0
python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh 'blabberServer/ClickHouseSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
