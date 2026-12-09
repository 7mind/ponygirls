#!/usr/bin/env bash
# Haystack's MongoDB contract legs and the PostgreSQL-to-MongoDB transfer, against servers this run owns.
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# != 0 )); then echo 'Usage: haystack/scripts/test-mongodb.sh' >&2; exit 2; fi
: "${MONGODB_BIN:?use the pinned shell (nix develop .#chronicle)}"
: "${POSTGRES_HOME:?use the pinned shell (nix develop .#chronicle)}"
if [[ -v HAYSTACK_TEST_JDBC || -v HAYSTACK_TEST_DB_USER || -v HAYSTACK_TEST_DB_PASSWORD_FILE ]]; then
  echo 'test-mongodb.sh: refused: PostgreSQL fixture variables are already set; this run owns its cluster' >&2
  exit 2
fi
mkdir -p haystack/target/validation-runs
report=$(mktemp -d "$PWD/haystack/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
base=$(mktemp -d "${TMPDIR:-/tmp}/haystack-mongodb-pg.XXXXXX")
cleanup() {
  "$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >"$report/stop.log" 2>&1 || true
  rm -rf "$base"
}
trap cleanup EXIT
port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
"$POSTGRES_HOME/bin/initdb" -D "$base/data" -U haystack_test -A trust --no-locale --encoding=UTF8 >"$report/init.log"
"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$report/postgres.log" -o "-h 127.0.0.1 -p $port -k $base" -w start >/dev/null
"$POSTGRES_HOME/bin/createdb" -h "$base" -p "$port" -U haystack_test haystack_scala_test
printf '%s' 'synthetic-test-password-not-a-secret' >"$base/password"
chmod 600 "$base/password"
export HAYSTACK_TEST_JDBC="jdbc:postgresql://127.0.0.1:$port/haystack_scala_test"
export HAYSTACK_TEST_DB_USER=haystack_test
export HAYSTACK_TEST_DB_PASSWORD_FILE="$base/password"
xml=haystack/server/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Haystack on MongoDB test report: $report"
status=0
python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh 'haystackServer/MongoSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
