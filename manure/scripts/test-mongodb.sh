#!/usr/bin/env bash
# Runs Manure's MongoDB contract legs on this run's own replica set. Run inside nix develop .#chronicle.
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# != 0 )); then echo 'Usage: manure/scripts/test-mongodb.sh' >&2; exit 2; fi
: "${MONGODB_BIN:?use the pinned shell (nix develop .#chronicle)}"
mkdir -p manure/backend/target/validation-runs
report=$(mktemp -d "$PWD/manure/backend/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
xml=manure/backend/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Manure on MongoDB test report: $report"
export MANURE_SOURCE_ROOT="$PWD"
if [[ ! -v MANURE_POSIX_LIBRARY ]]; then
  : "${JAVA_HOME:?pinned JDK required}"
  cc -std=c11 -Wall -Wextra -Werror -Wconversion -Wsign-conversion -Wshadow -Wformat=2 -Wstrict-prototypes -Wmissing-prototypes -fPIC -shared \
   -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" shared/posix-jni/src/main/c/posix_native.c -o "$report/libmanure_posix.so"
  export MANURE_POSIX_LIBRARY="$report/libmanure_posix.so"
fi
# The exact-input Nix runner already provides PostgreSQL. The local lane owns one itself.
postgres=()
if [[ ! -v PONYGIRLS_OWNED_FIXTURE_ROOT ]]; then postgres=(bash manure/scripts/with-transfer-postgres.sh); fi
status=0
"${postgres[@]}" python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh 'manureServer/MongoSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
