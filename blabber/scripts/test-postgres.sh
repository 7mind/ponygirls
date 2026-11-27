#!/usr/bin/env bash
# The complete blabber server suites: the behavioural contract on the in-memory store and on PostgreSQL, the
# PostgreSQL-only locking, ordering and idempotency cases, and the HTTP, configuration and authentication suites.
# JUnit XML lands in blabber/server/target/test-reports; scripts/junit-gate.py fails the run on any failure, error
# or skip and on an empty run. The gate also counts each configuration: the suites whose class name contains
# "Postgres" run on PostgreSQL, all others on the in-memory store or on no store.
# The database is only the owned fixture's: run under nix/tests/with-owned-postgres.py (on the host,
# `with-service-postgres` of `.#service-test-fixture-tools`, inside `nix develop .#backend`), which provisions the
# database `blabber` for a role without superuser rights and names it in PONYGIRLS_TEST_DATABASE_BLABBER. Every case
# truncates the blabber tables, so no other database is accepted: without the fixture's marker, or with a database
# named through BLABBER_TEST_JDBC, BLABBER_TEST_DB_USER or BLABBER_TEST_DB_PASSWORD_FILE, the run is refused.
set -euo pipefail
cd "$(dirname "$0")/../.."
refuse() { printf 'test-postgres.sh: refused: %s\n' "$1" >&2; exit 2; }
for name in BLABBER_TEST_JDBC BLABBER_TEST_DB_USER BLABBER_TEST_DB_PASSWORD_FILE; do
  if [[ -n "${!name+set}" ]]; then refuse "$name is set; the database comes from the owned fixture only"; fi
done
root="${PONYGIRLS_OWNED_FIXTURE_ROOT:-}"
if [[ -z "$root" || ! -d "$root" || -L "$root" || ! -f "$root/.owned-test-only" ]] ||
  [[ "$(<"$root/.owned-test-only")" != ponygirls-owned-test-v1 ]]; then
  refuse 'not inside the owned PostgreSQL fixture (nix/tests/with-owned-postgres.py)'
fi
descriptor="${PONYGIRLS_TEST_DATABASE_BLABBER:-}"
if [[ -z "$descriptor" ]]; then refuse 'the owned fixture provides no database blabber'; fi
# The suites read the connection from these three variables (blabber/server/src/test/scala/blabber/support/World.scala).
mapfile -t connection < <(python3 -c 'import json,sys
d=json.loads(sys.argv[1])
for key in ("jdbcUrl","user","passwordFile"):
    value=d[key]
    assert isinstance(value,str) and value and "\n" not in value, key
    print(value)' "$descriptor")
export BLABBER_TEST_JDBC="${connection[0]}" BLABBER_TEST_DB_USER="${connection[1]}"
export BLABBER_TEST_DB_PASSWORD_FILE="${connection[2]}"
report=$(mktemp -d "${TMPDIR:-/tmp}/blabber-report.XXXXXX")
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
