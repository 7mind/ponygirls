#!/usr/bin/env bash
# Full suites of shared/mongodb-runtime against a MongoDB server this run owns: a process of the flake's nixpkgs binary
# (MONGODB_BIN, set by the pinned shell: nix develop .#backend or .#chronicle). Run from anywhere.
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
python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh 'mongodbRuntime/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" shared/mongodb-runtime/target/test-reports || status=1
exit "$status"
