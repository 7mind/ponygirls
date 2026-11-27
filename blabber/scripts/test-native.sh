#!/usr/bin/env bash
# The native executable against the owned PostgreSQL fixture's database `blabber`, as the fixture's role without
# superuser rights: blabber/server/tests-native drives it over loopback HTTP (migrations, authentication, the live
# socket's refusal of a bearer caller, a long poll whose client disconnects). JUnit XML lands in the report directory;
# scripts/junit-gate.py fails the run on any failure, error or skip and on an empty run.
# The database is only the owned fixture's: run under nix/tests/with-owned-postgres.py (on the host,
# `with-service-postgres` of `.#service-test-fixture-tools`), which provisions the database `blabber` and names it in
# PONYGIRLS_TEST_DATABASE_BLABBER. The executable migrates and serves on it, so the descriptor must name the fixture's
# own database as the fixture recorded it in provider.json (cluster, port, database, role, password file inside the
# fixture root), and that cluster's postmaster must be running; anything else is refused before the executable starts.
# BLABBER_SERVER_COMMAND names the executable; PG_BIN the PostgreSQL client tools the driver reads the database with.
set -euo pipefail
cd "$(dirname "$0")/../.."
root=$PWD
refuse() { printf 'test-native.sh: refused: %s\n' "$1" >&2; exit 2; }
[[ -n "${BLABBER_SERVER_COMMAND:-}" && -x "$BLABBER_SERVER_COMMAND" ]] || refuse 'BLABBER_SERVER_COMMAND names no executable'
[[ -n "${PG_BIN:-}" && -x "$PG_BIN/psql" ]] || refuse 'PG_BIN names no PostgreSQL client tools'
# The binding of blabber/scripts/test-postgres.sh (after manure/tests/target_server.py). Prints the descriptor, its
# connection limits included, once its connection values agree with the fixture's record.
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
if any(named.get(key) != expected[key] for key in expected) or set(named) != {*expected, 'limits'}:
    refuse('PONYGIRLS_TEST_DATABASE_BLABBER does not name the fixture\'s own database blabber')
if not Path(expected['passwordFile']).resolve(strict=True).is_relative_to(root):
    refuse('the password file lies outside the fixture root')
try:
    pid_file = (root / 'cluster' / 'data' / 'postmaster.pid').read_text().splitlines()
    os.kill(int(pid_file[0]), 0)
    live = int(pid_file[3]) == port
except (OSError, IndexError, ValueError):
    live = False
if not live:
    refuse('the fixture\'s cluster is not running on its recorded port')
print(json.dumps(named))
PY
) || binding_status=$?
if (( binding_status == 3 )); then refuse "$binding"; fi
if (( binding_status != 0 )); then refuse "the fixture binding could not be read (exit $binding_status)"; fi
export BLABBER_NATIVE_DATABASE="$binding"
report="${BLABBER_REPORT_DIR:-$(mktemp -d "${TMPDIR:-/tmp}/blabber-native-report.XXXXXX")}"
if [[ -e "$report" && -n "$(ls -A "$report")" ]]; then refuse "the report directory is not empty: $report"; fi
mkdir -p "$report"
# Runaway guards, not pass conditions: the run takes about the disconnect case's pull wait (8 s) plus starts.
deadline=120
status=0
# The build sandbox's output is a terminal: without NO_COLOR, failure messages carry escape codes the XML cannot hold.
NO_COLOR=1 timeout --signal=TERM --kill-after=10s "$deadline" node --test --test-timeout=60000 \
  --test-reporter=spec --test-reporter-destination=stdout \
  --test-reporter=junit --test-reporter-destination="$report/native.xml" \
  blabber/server/tests-native/*.test.mjs || status=$?
python3 "$root/scripts/junit-gate.py" --counts "$report/counts.json" "$report" || status=1
echo "Native report: $report"
exit "$status"
