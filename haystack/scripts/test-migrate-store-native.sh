#!/usr/bin/env bash
# `haystack-server migrate-store` as the executable named by HAYSTACK_SERVER_COMMAND runs it, on a PostgreSQL database
# and a ClickHouse server this run owns (haystack/server/tests-current/migrate-store.native.mjs; the check
# haystack-migrate-store-native runs it with the static ELF). From the repository root's pinned shell
# (nix develop .#chronicle), after `npm ci` in haystack:
#   HAYSTACK_SERVER_COMMAND=/absolute/path/haystack-server bash haystack/scripts/test-migrate-store-native.sh
# The ClickHouse server is the caller's own (nix/tests/with-owned-clickhouse.py) or one this runner starts through it
# from CLICKHOUSE_BIN. The PostgreSQL database is the caller's owned fixture's (HAYSTACK_TEST_JDBC with
# HAYSTACK_OWNED_TEST_DB=1, as nix/tests/with-owned-postgres.py gives it) or a cluster this runner makes, with pgvector.
# scripts/junit-gate.py fails the run on any failure, error or skip and on an empty run.
set -euo pipefail
if [[ -n "${POSTGRES_HOME:-}" ]]; then export PATH="$POSTGRES_HOME/bin:$PATH"; fi
cd "$(dirname "$0")/../.."
root=$PWD
: "${HAYSTACK_SERVER_COMMAND:?explicit JVM/native executable command required}"
if [[ -z "${PONYGIRLS_OWNED_CLICKHOUSE_ROOT:-}" ]]; then
  exec python3 "$root/nix/tests/with-owned-clickhouse.py" bash "$root/haystack/scripts/test-migrate-store-native.sh"
fi
report="${HAYSTACK_REPORT_DIR:-$(mktemp -d "${TMPDIR:-/tmp}/haystack-migrate-store-report.XXXXXX")}"
if [[ -e "$report" && -n "$(ls -A "$report")" ]]; then echo "refusing to overwrite an existing report: $report" >&2; exit 2; fi
mkdir -p "$report"
if [[ -z "${HAYSTACK_TEST_JDBC:-}" ]]; then
  work="$(mktemp -d "${TMPDIR:-/tmp}/haystack-migrate-store-pg.XXXXXX")"
  pgport="$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')"
  cleanup(){ pg_ctl -D "$work/pg" -m immediate stop >/dev/null 2>&1 || true; rm -rf "$work"; }
  trap cleanup EXIT
  initdb -D "$work/pg" -U postgres --auth=trust >/dev/null
  pg_ctl -D "$work/pg" -l "$report/postgres.log" -o "-k $work -p $pgport -h 127.0.0.1" -w start >/dev/null
  psql -h 127.0.0.1 -p "$pgport" -U postgres -c 'CREATE DATABASE haystack_migrate_store' >/dev/null
  psql -h 127.0.0.1 -p "$pgport" -U postgres -d haystack_migrate_store -c 'CREATE EXTENSION vector' >/dev/null
  (umask 077; printf 'synthetic-owned-test-password\n' > "$work/database-password")
  export HAYSTACK_OWNED_TEST_DB=1 HAYSTACK_TEST_JDBC="jdbc:postgresql://127.0.0.1:$pgport/haystack_migrate_store"
  export HAYSTACK_TEST_DB_USER=postgres HAYSTACK_TEST_DB_PASSWORD_FILE="$work/database-password"
fi
[[ "${HAYSTACK_OWNED_TEST_DB:-}" == 1 ]] || { echo 'HAYSTACK_TEST_JDBC must name an owned disposable database (HAYSTACK_OWNED_TEST_DB=1)' >&2; exit 2; }
cd haystack
status=0
timeout --signal=TERM --kill-after=10s 600 node --import ./scripts/register-generated.mjs --test --test-timeout=300000 \
  --test-reporter=spec --test-reporter-destination=stdout \
  --test-reporter=junit --test-reporter-destination="$report/migrate-store.xml" \
  server/tests-current/migrate-store.native.mjs || status=$?
python3 "$root/scripts/junit-gate.py" --counts "$report/counts.json" "$report" || status=1
echo "Migration report: $report"
exit "$status"
