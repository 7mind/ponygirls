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
status=0
for part in "$@"; do
  case "$part" in
    jvm) python3 nix/tests/with-owned-postgres.py bash blabber/scripts/test-postgres.sh || status=1 ;;
    clickhouse) bash blabber/scripts/test-clickhouse.sh || status=1 ;;
    mongodb) bash blabber/scripts/test-mongodb.sh || status=1 ;;
  esac
done
exit "$status"
