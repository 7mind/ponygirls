#!/usr/bin/env bash
# Blabber's MongoDB contract legs on a replica set this run owns. Run inside nix develop .#chronicle.
# The transfer cases use a PostgreSQL source owned by the same run.
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# != 0 )); then echo 'Usage: blabber/scripts/test-mongodb.sh' >&2; exit 2; fi
: "${MONGODB_BIN:?use the pinned shell (nix develop .#chronicle)}"
if [[ -z "${PONYGIRLS_OWNED_FIXTURE_ROOT:-}" ]]; then
  fixture=$(nix build --no-link --print-out-paths .#service-test-fixture-tools)
  exec "$fixture/bin/with-service-postgres" bash blabber/scripts/test-mongodb.sh "$@"
fi
mkdir -p blabber/target/validation-runs
report=$(mktemp -d "$PWD/blabber/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
xml=blabber/server/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Blabber on MongoDB test report: $report"
status=0
python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh 'blabberServer/MongoSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
