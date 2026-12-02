#!/usr/bin/env bash
# The suites of Haystack's migration from PostgreSQL to ClickHouse (the classes of the server's test sources whose
# names hold "BothStores"): the migration's contract on that pair of stores and `haystack-server migrate-store` as Main
# runs it, against a PostgreSQL cluster and a ClickHouse server this run owns. Run from anywhere, in the pinned shell
# (nix develop .#chronicle: POSTGRES_HOME and CLICKHOUSE_BIN). The cluster is made as test-postgres-scala.sh makes its
# own, and the ClickHouse server is owned through the engine's fixture, as test-clickhouse.sh owns one.
# JUnit XML lands in haystack/server/target/test-reports; scripts/junit-gate.py fails the run on any failure, error or
# skip and on an empty run.
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# != 0 )); then echo 'Usage: haystack/scripts/test-both-stores.sh' >&2; exit 2; fi
: "${POSTGRES_HOME:?run inside nix develop .#chronicle}"
: "${CLICKHOUSE_BIN:?run inside nix develop .#chronicle}"
if [[ -n "${HAYSTACK_TEST_JDBC:-}" ]]; then echo 'test-both-stores.sh: refused: HAYSTACK_TEST_JDBC is set; this runner owns its cluster' >&2; exit 2; fi
mkdir -p haystack/target/validation-runs
report=$(mktemp -d "$PWD/haystack/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
base=$(mktemp -d "${TMPDIR:-/tmp}/haystack-both-pg.XXXXXX")
cleanup() {
  "$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >"$report/stop.log" 2>&1 || true
  rm -rf "$base"
}
trap cleanup EXIT
port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
"$POSTGRES_HOME/bin/initdb" -D "$base/data" -U haystack_test -A trust --no-locale --encoding=UTF8 >"$report/init.log"
"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$report/server.log" -o "-h 127.0.0.1 -p $port -k $base" -w start
"$POSTGRES_HOME/bin/createdb" -h 127.0.0.1 -p "$port" -U haystack_test haystack_scala_test
printf '%s' 'synthetic-test-password-not-a-secret' >"$base/password"
chmod 600 "$base/password"
export HAYSTACK_TEST_JDBC="jdbc:postgresql://127.0.0.1:$port/haystack_scala_test"
export HAYSTACK_TEST_DB_USER=haystack_test
export HAYSTACK_TEST_DB_PASSWORD_FILE="$base/password"
# Earlier XML is moved aside: it must not count for this run.
xml=haystack/server/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Haystack on both stores test report: $report"
status=0
python3 nix/tests/with-owned-clickhouse.py bash scripts/backend-sbt.sh 'haystackServer/BothStoresSuites/testFull' 2>&1 | tee "$report/run.log" || status=$?
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
