#!/usr/bin/env bash
# The suites of Manure's ClickHouse storage (manure.storage.clickhouse): the ClickHouse legs of the contract suites and
# what only that store has, against a ClickHouse server this run owns. Run from anywhere:
#   in the pinned shell (nix develop .#backend or .#chronicle): a process of the flake's nixpkgs binary (CLICKHOUSE_BIN);
#   with --docker: a container of the official image of the same version (development).
# The other suites of the backend, in memory and on PostgreSQL, are manure/scripts/test-backend.sh.
# The suites claim payload roots through the POSIX bridge: MANURE_POSIX_LIBRARY names its shared library; unset, the
# library is compiled here from shared/posix-jni/src/main/c, as manure/scripts/test-backend.sh compiles it.
# JUnit XML lands in manure/backend/target/test-reports; scripts/junit-gate.py fails the run on any failure, error or
# skip and on an empty run.
set -euo pipefail
cd "$(dirname "$0")/../.."
usage='Usage: manure/scripts/test-clickhouse.sh [--docker]'
owner=()
if (( $# == 1 )) && [[ $1 == --docker ]]; then owner=(--docker); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#backend), or pass --docker}"; fi
mkdir -p manure/backend/target/validation-runs
report=$(mktemp -d "$PWD/manure/backend/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
xml=manure/backend/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Manure on ClickHouse test report: $report"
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
"${postgres[@]}" python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash scripts/backend-sbt.sh 'manureServer/ClickHouseSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
