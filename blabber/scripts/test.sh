#!/usr/bin/env bash
# Inner loop: Blabber's JVM test lanes in nix develop .#chronicle. They share sbt and one JUnit report directory.
# Full verification is scripts/verify blabber.
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# == 0 )); then set -- jvm clickhouse mongodb; fi
for part in "$@"; do
  case "$part" in
    jvm|clickhouse|mongodb) ;;
    *) echo 'Usage: blabber/scripts/test.sh [jvm|clickhouse|mongodb]...' >&2; exit 2 ;;
  esac
done
fixture=$(nix build --no-link --print-out-paths .#service-test-fixture-tools)
status=0
for part in "$@"; do
  case "$part" in
    jvm) runner=test-postgres.sh ;;
    clickhouse) runner=test-clickhouse.sh ;;
    mongodb) runner=test-mongodb.sh ;;
  esac
  # Each lane owns its own PostgreSQL database, including the transfer sources of the two target lanes.
  "$fixture/bin/with-service-postgres" bash "blabber/scripts/$runner" || status=1
done
exit "$status"
