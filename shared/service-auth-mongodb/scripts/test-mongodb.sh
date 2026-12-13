#!/usr/bin/env bash
# The account contracts against this run's own MongoDB server and PostgreSQL cluster.
# Run inside nix develop .#chronicle; the JUnit gate refuses failures, skips and empty runs.
set -euo pipefail
cd "$(dirname "$0")/../../.."
if (( $# != 0 )); then echo 'Usage: shared/service-auth-mongodb/scripts/test-mongodb.sh' >&2; exit 2; fi
: "${MONGODB_BIN:?use the pinned shell (nix develop .#chronicle)}"
: "${POSTGRES_HOME:?use the pinned shell (nix develop .#chronicle)}"
if [[ -v MONGO_ACCOUNT_TEST_JDBC || -v PONYGIRLS_AUTH_MONGODB_PG_ROOT ]]; then
  echo 'test-mongodb.sh: refused: PostgreSQL fixture variables are already set; this run owns its cluster' >&2
  exit 2
fi
mkdir -p shared/service-auth-mongodb/target/validation-runs
report=$(mktemp -d "$PWD/shared/service-auth-mongodb/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
base=$(mktemp -d "${TMPDIR:-/tmp}/auth-mongodb-pg.XXXXXX")
cleanup() {
  "$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >"$report/stop.log" 2>&1 || true
  rm -rf "$base"
}
trap cleanup EXIT
port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
"$POSTGRES_HOME/bin/initdb" -D "$base/data" -U postgres -A trust --no-locale --encoding=UTF8 >"$report/init.log"
"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$report/postgres.log" -o "-h 127.0.0.1 -p $port -k $base" -w start >/dev/null
"$POSTGRES_HOME/bin/psql" -X -q -v ON_ERROR_STOP=1 -h "$base" -p "$port" -U postgres -d postgres \
  -c 'CREATE ROLE account_test LOGIN' -c 'CREATE DATABASE accounts OWNER account_test'
export MONGO_ACCOUNT_TEST_JDBC="jdbc:postgresql://127.0.0.1:$port/accounts"
export PONYGIRLS_AUTH_MONGODB_PG_ROOT="$base"
printf '%s %s\n' ponygirls-auth-mongodb-postgres-test-v1 "$MONGO_ACCOUNT_TEST_JDBC" >"$base/.owned-test-only"
xml=shared/service-auth-mongodb/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Accounts on MongoDB test report: $report"
status=0
python3 nix/tests/with-owned-mongodb.py bash scripts/backend-sbt.sh 'serviceAuthMongodb/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
