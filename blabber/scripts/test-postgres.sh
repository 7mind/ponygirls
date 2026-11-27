#!/usr/bin/env bash
# The complete blabber server suites: the behavioural contract on the in-memory store and on PostgreSQL, the
# PostgreSQL-only locking, ordering and idempotency cases, and the HTTP, configuration and authentication suites.
# JUnit XML lands in blabber/server/target/test-reports; scripts/junit-gate.py fails the run on any failure, error
# or skip and on an empty run. The gate also counts each configuration: the suites whose class name contains
# "Postgres" run on PostgreSQL, all others on the in-memory store or on no store.
# Owned, synthetic PostgreSQL only by default. An explicit external test database must be disposable: every case
# truncates the blabber tables.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${POSTGRES_HOME:?run inside nix develop .#backend}"
report=$(mktemp -d "${TMPDIR:-/tmp}/blabber-report.XXXXXX")
base=""
cleanup() {
  if [[ -n "$base" ]]; then
    "$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >"$report/stop.log" 2>&1 || true
    rm -rf "$base"
  fi
}
trap cleanup EXIT
if [[ -z "${BLABBER_TEST_JDBC:-}" ]]; then
  base=$(mktemp -d "${TMPDIR:-/tmp}/blabber-pg.XXXXXX")
  port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
  "$POSTGRES_HOME/bin/initdb" -D "$base/data" -U blabber_test -A trust --no-locale --encoding=UTF8 >"$report/init.log"
  "$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$report/server.log" -o "-h 127.0.0.1 -p $port -k $base" -w start
  "$POSTGRES_HOME/bin/createdb" -h 127.0.0.1 -p "$port" -U blabber_test blabber_test
  printf '%s' 'synthetic-test-password-not-a-secret' >"$base/password"
  chmod 600 "$base/password"
  export BLABBER_TEST_JDBC="jdbc:postgresql://127.0.0.1:$port/blabber_test"
  export BLABBER_TEST_DB_USER=blabber_test
  export BLABBER_TEST_DB_PASSWORD_FILE="$base/password"
fi
: "${BLABBER_TEST_DB_USER:?explicit test user required}"
: "${BLABBER_TEST_DB_PASSWORD_FILE:?explicit test password file required}"
# Preserve old XML separately; never count stale passing results as this run.
xml=blabber/server/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
printf 'Reports: %s\n' "$report"
status=0
bash scripts/backend-sbt.sh "$@" 'blabberServer/testFull' || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
mkdir "$report/postgres" "$report/memory"
for file in "$xml"/*.xml; do
  [[ -e "$file" ]] || continue
  case "$(basename "$file")" in
    *Postgres*) cp "$file" "$report/postgres/" ;;
    *) cp "$file" "$report/memory/" ;;
  esac
done
printf 'postgres: '
python3 scripts/junit-gate.py --counts "$report/counts-postgres.json" "$report/postgres" || status=1
printf 'memory and storeless: '
python3 scripts/junit-gate.py --counts "$report/counts-memory.json" "$report/memory" || status=1
exit "$status"
