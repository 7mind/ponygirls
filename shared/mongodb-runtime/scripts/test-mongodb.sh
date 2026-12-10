#!/usr/bin/env bash
# Full suites of shared/mongodb-runtime on owned MongoDB replica sets. The durability suite alone needs three
# members; every other suite uses the original one-member fixture. Run from anywhere in the pinned shell.
# scripts/junit-gate.py fails the run on any failure, error or skip and on an empty run.
set -euo pipefail
cd "$(dirname "$0")/../../.."
if (( $# != 0 )); then echo 'Usage: shared/mongodb-runtime/scripts/test-mongodb.sh' >&2; exit 2; fi
: "${MONGODB_BIN:?use the pinned shell (nix develop .#backend or .#chronicle)}"
mkdir -p shared/mongodb-runtime/target/validation-runs
report=$(mktemp -d "$PWD/shared/mongodb-runtime/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
if [[ -d shared/mongodb-runtime/target/test-reports ]]; then
  mv shared/mongodb-runtime/target/test-reports "$report/previous-test-reports"
fi
echo "MongoDB runtime test report: $report"
status=0
suite=ponygirls.mongodb.MongoReadDurabilitySuite
xml=shared/mongodb-runtime/target/test-reports
report_setting='set mongodbRuntime / Test / testReportsDirectory := (mongodbRuntime / baseDirectory).value / "target" / "test-reports"'
python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh \
  "$report_setting / \"single-member\"" \
  "set mongodbRuntime / Test / testOptions += Tests.Filter(_ != \"$suite\")" \
  'mongodbRuntime/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 nix/tests/with-owned-mongodb.py --three-members bash scripts/backend-sbt.sh \
  "$report_setting / \"three-members\"" \
  "mongodbRuntime/Test/testOnly $suite" 2>&1 | tee -a "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml/single-member" "$xml/three-members" || status=1
exit "$status"
