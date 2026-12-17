#!/usr/bin/env bash
# The native acceptance of Chronicle's packaged executable (the owner's decisions Q674 and Q680): whole test classes whose
# every `serve` and `migrate-store` is a process of the executable named here, started by the class and witnessed by its
# live /proc/<pid>/exe (chronicle/server/src/test/scala/chronicle/NativeAcceptanceProcess.scala). The JVM of a class
# seeds and inspects; it runs none of the operations claimed native.
#   member               the verify member chronicle-posix-native: a directory placement served on MongoDB and on
#                        ClickHouse, and both whole transfers from PostgreSQL to MongoDB with their successors;
#   clickhouse-transfer  the on-demand check chronicle-clickhouse-native-transfer: both whole transfers from PostgreSQL to
#                        ClickHouse with their successors.
# Run from anywhere inside the pinned shell (nix develop .#chronicle: MONGODB_BIN, CLICKHOUSE_BIN, POSTGRES_HOME and the
# POSIX library of the fixture JVMs, CHRONICLE_POSIX_LIBRARY); in the Nix build sandbox under the private-root wrapper
# (nix/tests/chronicle-posix-native.nix). Each class is one invocation on servers of its own (the stores' owned-server
# fixtures; for a transfer, chronicle/scripts/test-transfer-pair.sh with its owned PostgreSQL), one after another; the
# fresh JUnit XML of each goes to chronicle/target/native-reports/<name> and is judged there by scripts/junit-gate.py
# (a failure, an error, a skip or an empty run fails). A class that fails does not stop the next one; the run fails.
set -euo pipefail
cd "$(dirname "$0")/../.."
refuse() { printf 'test-posix-native.sh: refused: %s\n' "$1" >&2; exit 2; }
usage='expected member or clickhouse-transfer, then the absolute path of the packaged executable'
(( $# == 2 )) || refuse "$usage"
part=$1 executable=$2
case "$part" in member|clickhouse-transfer) ;; *) refuse "$usage" ;; esac
[[ $executable == /* ]] || refuse 'the executable is not named by an absolute path'
# Before any directory is made or any server started: a path that is no executable file ends the run here.
[[ -f $executable && -x $executable ]] || refuse "the executable is not an executable regular file: $executable"
for name in CHRONICLE_ACCEPTANCE_ENTRANCE CHRONICLE_ACCEPTANCE_EXECUTABLE; do
  if [[ -v $name ]]; then refuse "caller set $name"; fi
done
: "${POSTGRES_HOME:?run inside nix develop .#chronicle}" "${CHRONICLE_POSIX_LIBRARY:?set CHRONICLE_POSIX_LIBRARY for the fixture JVMs}"
# The native-required mode of the classes: each class resolves the executable again before any fixture of its own and
# reads every child's identity from the live process.
export CHRONICLE_ACCEPTANCE_ENTRANCE=native CHRONICLE_ACCEPTANCE_EXECUTABLE=$executable
export NO_PROXY=127.0.0.1,localhost no_proxy=127.0.0.1,localhost
xml=chronicle/target/test-reports
reports=chronicle/target/native-reports
mkdir -p chronicle/target/validation-runs
stamp=$(date -u +%Y%m%dT%H%M%SZ)
earlier=$(mktemp -d "$PWD/chronicle/target/validation-runs/native.$stamp.XXXXXX")
# Earlier reports must not count for this run.
if [[ -d $reports ]]; then mv "$reports" "$earlier/native-reports"; fi
mkdir "$reports"
printf 'Chronicle native acceptance (%s) of %s; earlier reports: %s\n' "$part" "$executable" "$earlier"
status=0
# One whole class: NAME COMMAND...; its fresh XML (and none older) is judged in $reports/NAME.
class() {
  local name=$1 code=0
  shift
  if [[ -d $xml ]]; then mv "$xml" "$earlier/test-reports.before-$name"; fi
  printf '== %s: %s\n' "$name" "$*"
  "$@" || code=$?
  mkdir "$reports/$name"
  if [[ -d $xml ]]; then find "$xml" -maxdepth 1 -name '*.xml' -exec mv -t "$reports/$name" {} +; fi
  python3 scripts/junit-gate.py --counts "$reports/$name.counts.json" "$reports/$name" || { if (( code == 0 )); then code=1; fi; }
  printf '== %s: exit %s\n' "$name" "$code"
  if (( code != 0 )); then status=1; fi
}
sbt=(bash scripts/backend-sbt.sh)
case "$part" in
  member)
    : "${MONGODB_BIN:?set MONGODB_BIN}" "${CLICKHOUSE_BIN:?set CLICKHOUSE_BIN}"
    class directory-mongodb python3 nix/tests/with-owned-mongodb.py \
      "${sbt[@]}" 'chronicleServer/MongoSuites/testOnly chronicle.storage.mongodb.MongoDirectoryServingTest'
    class directory-clickhouse python3 nix/tests/with-owned-clickhouse.py \
      "${sbt[@]}" 'chronicleServer/ClickHouseSuites/testOnly chronicle.storage.clickhouse.ClickHouseDirectoryServingTest'
    class transfer-mongodb bash chronicle/scripts/test-postgres-mongodb.sh --suite chronicle.storage.mongodb.PostgresToMongoReleaseTest
    ;;
  clickhouse-transfer)
    : "${CLICKHOUSE_BIN:?set CLICKHOUSE_BIN}"
    class transfer-clickhouse bash chronicle/scripts/test-postgres-clickhouse.sh --suite chronicle.storage.clickhouse.PostgresToClickHouseMainRunTest
    ;;
esac
exit "$status"
