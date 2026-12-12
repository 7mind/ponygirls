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
xml=shared/mongodb-runtime/target/test-reports
if [[ -d $xml ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "MongoDB runtime test report: $report"
status=0
suite=ponygirls.mongodb.MongoReadDurabilitySuite
python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh \
  "set mongodbRuntime / Test / testOptions += Tests.Filter(_ != \"$suite\")" \
  'mongodbRuntime/testFull' 2>&1 | tee "$report/run.log" || status=$?
if [[ -d $xml ]]; then mv "$xml" "$report/single-member"; fi
python3 nix/tests/with-owned-mongodb.py --three-members bash scripts/backend-sbt.sh \
  "mongodbRuntime/Test/testOnly $suite" 2>&1 | tee -a "$report/run.log" || status=$?
if [[ -d $xml ]]; then mv "$xml" "$report/three-members"; fi
python3 scripts/junit-gate.py --counts "$report/counts.json" "$report/single-member" "$report/three-members" || status=1
# The Nix check exports only top-level XML. Linking also fails if the two fixtures emitted the same suite filename.
mkdir -p "$xml"
for file in "$report"/{single-member,three-members}/*.xml; do
  if [[ -f $file ]]; then ln -- "$file" "$xml/${file##*/}" || status=1; fi
done
exit "$status"
