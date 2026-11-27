#!/usr/bin/env bash
# The complete blabber server suites: the behavioural contract on the in-memory store and on PostgreSQL, the
# PostgreSQL-only locking, ordering and idempotency cases, and the HTTP, configuration and authentication suites.
# JUnit XML lands in blabber/server/target/test-reports; scripts/junit-gate.py fails the run on any failure, error
# or skip and on an empty run. The gate also counts each configuration: the suites whose class name contains
# "Postgres" run on PostgreSQL, all others on the in-memory store or on no store.
# The database is only the owned fixture's: run under nix/tests/with-owned-postgres.py (on the host,
# `with-service-postgres` of `.#service-test-fixture-tools`, inside `nix develop .#backend`), which provisions the
# database `blabber` for a role without superuser rights and names it in PONYGIRLS_TEST_DATABASE_BLABBER. Every case
# migrates and truncates, so the descriptor must name the fixture's own database as the fixture recorded it in
# provider.json (cluster, port, database, role, password file inside the fixture root), and that cluster's postmaster
# must be running; anything else, and any database named through BLABBER_TEST_JDBC, BLABBER_TEST_DB_USER or
# BLABBER_TEST_DB_PASSWORD_FILE, is refused before sbt starts.
set -euo pipefail
cd "$(dirname "$0")/../.."
refuse() { printf 'test-postgres.sh: refused: %s\n' "$1" >&2; exit 2; }
for name in BLABBER_TEST_JDBC BLABBER_TEST_DB_USER BLABBER_TEST_DB_PASSWORD_FILE; do
  if [[ -n "${!name+set}" ]]; then refuse "$name is set; the database comes from the owned fixture only"; fi
done
# The binding follows manure/tests/target_server.py: the fixture root, its provider.json and the descriptor agree.
# Prints the three connection values the suites read (blabber/server/src/test/scala/blabber/support/World.scala).
binding_status=0
binding=$(python3 - <<'PY'
import json, os, sys
from pathlib import Path
EXIT_REFUSED = 3
def refuse(reason):
    print(reason)
    sys.exit(EXIT_REFUSED)
value = os.environ.get('PONYGIRLS_OWNED_FIXTURE_ROOT', '')
root = Path(value)
try:
    marker = (root / '.owned-test-only').read_bytes() if value and root.is_absolute() else None
except OSError:
    marker = None
if (marker != b'ponygirls-owned-test-v1\n' or root.resolve() != root or not root.name.startswith('ponygirls-owned-pg-')):
    refuse('not inside the owned PostgreSQL fixture (nix/tests/with-owned-postgres.py)')
provider = json.loads((root / 'provider.json').read_text())
if provider['stateDirectory'] != str(root / 'cluster') or 'blabber' not in provider['databases']:
    refuse('the fixture records no cluster of its own with a database blabber')
recorded = provider['databases']['blabber']
port = provider['port']
expected = {'jdbcUrl': f'jdbc:postgresql://127.0.0.1:{port}/{recorded["name"]}', 'user': recorded['user'],
            'passwordFile': recorded['passwordFile']}
descriptor = os.environ.get('PONYGIRLS_TEST_DATABASE_BLABBER', '')
if not descriptor:
    refuse('the owned fixture provides no database blabber')
named = json.loads(descriptor)
if any(named.get(key) != expected[key] for key in expected):
    refuse('PONYGIRLS_TEST_DATABASE_BLABBER does not name the fixture\'s own database blabber')
if not Path(expected['passwordFile']).resolve(strict=True).is_relative_to(root):
    refuse('the password file lies outside the fixture root')
# The live cluster: the postmaster of the fixture's data directory runs and listens on the recorded port.
try:
    pid_file = (root / 'cluster' / 'data' / 'postmaster.pid').read_text().splitlines()
    os.kill(int(pid_file[0]), 0)
    live = int(pid_file[3]) == port
except (OSError, IndexError, ValueError):
    live = False
if not live:
    refuse('the fixture\'s cluster is not running on its recorded port')
for key in ('jdbcUrl', 'user', 'passwordFile'):
    print(expected[key])
PY
) || binding_status=$?
if (( binding_status == 3 )); then refuse "$binding"; fi
if (( binding_status != 0 )); then refuse "the fixture binding could not be read (exit $binding_status)"; fi
mapfile -t connection <<<"$binding"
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
