#!/usr/bin/env bash
# Chronicle transfer suites, with two databases this run owns. Run under nix develop .#chronicle.
# The lock excludes another pair run, not the other Chronicle lanes that write the same JUnit directory.
set -euo pipefail
dir=$(dirname -- "$0")
cd "$dir/../.."
refuse() { printf 'Chronicle transfer runner refused: %s\n' "$1" >&2; exit 2; }
lane=${1:-}
case "$lane" in
  mongodb)
    config=PostgresMongoSuites
    prefix=chronicle.storage.mongodb.PostgresToMongo
    binary=MONGODB_BIN
    bound=()
    ;;
  clickhouse)
    config=PostgresClickHouseSuites
    prefix=chronicle.storage.clickhouse.PostgresToClickHouse
    binary=CLICKHOUSE_BIN
    # The fixture's bound on its command, in place of its default of an hour (the owner's rule for a lane's guard:
    # about twice its largest measured whole-lane time). Measured on 13 December with 16 suites: about 40 minutes
    # beside the PostgreSQL lane, 2,148 s of sbt on a quiet host. On 14 December the Files control suite joined the
    # lane: its one case completed in 1,365 to 1,553 s (host load 33 to 48), which makes the lane about 62 minutes.
    # Set again when the lane's measured time changes.
    bound=(--child-timeout-seconds=7500)
    ;;
  *) refuse 'expected mongodb or clickhouse' ;;
esac
shift
if (( $# == 0 )); then
  task="chronicleServer/$config/testFull"
elif (( $# == 2 )) && [[ $1 == --suite && $2 == "$prefix"* && ${2#"$prefix"} =~ ^[A-Za-z0-9_]+$ ]]; then
  task="chronicleServer/$config/testOnly $2"
else
  refuse "expected no arguments or --suite ${prefix}<SuiteName>"
fi
# Check presence, even for empty values. Keep PG_BIN (toolchain location), not libpq inputs.
for name in "${!PG@}" "${!CHRONICLE_TEST_@}" "${!CHRONICLE_MONGODB_TEST_GROUP@}" "${!CHRONICLE_CLICKHOUSE_TEST_GROUP@}" \
  "${!MONGODB_TEST_@}" "${!CLICKHOUSE_TEST_@}" "${!PONYGIRLS_OWNED_@}" CHRONICLE_REQUIRE_POSTGRES; do
  [[ -v $name ]] || continue
  case "$name" in
    PG_BIN) ;;
    PG*|CHRONICLE_TEST_JDBC|CHRONICLE_REQUIRE_POSTGRES|CHRONICLE_TEST_GROUP*|CHRONICLE_MONGODB_TEST_GROUP*|CHRONICLE_CLICKHOUSE_TEST_GROUP*|MONGODB_TEST_*|CLICKHOUSE_TEST_*|PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT|PONYGIRLS_OWNED_MONGODB_ROOT|PONYGIRLS_OWNED_CLICKHOUSE_ROOT)
      refuse "caller set $name" ;;
  esac
done
: "${POSTGRES_HOME:?run inside nix develop .#chronicle}"
[[ -n ${!binary:-} ]] || refuse "set $binary with the pinned shell"
export NO_PROXY=127.0.0.1,localhost no_proxy=127.0.0.1,localhost
mkdir -p chronicle/target/validation-runs
exec 9>chronicle/target/transfer-pair.lock
flock -n 9 || refuse 'a transfer pair runner already holds this checkout'
stamp=$(date -u +%Y%m%dT%H%M%SZ)
report=$(mktemp -d "$PWD/chronicle/target/validation-runs/postgres-$lane.$stamp.XXXXXX")
xml=chronicle/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
printf 'Chronicle PostgreSQL and %s test report: %s\n' "$lane" "$report"
base=''
wrapper=''
interrupted=0
wrapper_running() {
  local stat state parent
  { stat=$(< "/proc/$wrapper/stat"); } 2>/dev/null || return 1
  read -r state parent _ <<< "${stat##*) }"
  [[ $state != Z && $parent == "$$" ]]
}
cleanup() {
  local status=$?
  trap '' HUP INT QUIT TERM
  if [[ -n "$wrapper" ]]; then
    # Only the owned wrapper is a background job. It drains its own workload and stops its server.
    kill -TERM %% 2>/dev/null || true
    # The signal that ended the first wait can also interrupt a wait from this trap.
    while wait "$wrapper" 2>/dev/null; wrapper_running; do sleep 0.2 || true; done
  fi
  if [[ -n "$base" ]]; then
    if [[ -f "$base/data/postmaster.pid" ]] &&
      ! "$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >"$report/stop.log" 2>&1; then
      printf 'Failed to stop the private PostgreSQL cluster; see %s/stop.log\n' "$report" >&2
      if (( status == 0 )); then status=1; fi
    else
      rm -rf -- "$base"
    fi
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'interrupted=129' HUP
trap 'interrupted=130' INT
trap 'interrupted=131' QUIT
trap 'interrupted=143' TERM
end_by_signal() {
  trap '' HUP INT QUIT TERM
  exit "$1"
}
check_signal() { if (( interrupted != 0 )); then end_by_signal "$interrupted"; fi; }
base=$(mktemp -d "${TMPDIR:-/tmp}/chronicle-pair-pg.XXXXXX")
port=$(python3 -c 'import socket
with socket.socket() as s:
    s.bind(("127.0.0.1", 0))
    print(s.getsockname()[1])')
printf '%s\n' chronicle-test-password > "$base/password"
chmod 600 "$base/password"
check_signal
"$POSTGRES_HOME/bin/initdb" -D "$base/data" -U postgres -A scram-sha-256 --pwfile="$base/password" --no-locale --encoding=UTF8 >"$report/init.log" 2>&1
check_signal
# Quote the private socket directory for the shell pg_ctl uses. Never continue to JDBC after a bind/start failure.
socket_dir="'${base//\'/\'\\\'\'}'"
# No automatic maintenance: an automatic ANALYZE or VACUUM holds its table lock past the 250 ms that a freeze of the
# source waits (SourceBusy). What a case then has to state itself: the comment in test-postgres.sh.
"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$report/postgres.log" -o "-h 127.0.0.1 -p $port -k $socket_dir -c autovacuum=off" -w start 9>&- >"$report/start.log" 2>&1
check_signal
export CHRONICLE_TEST_JDBC="jdbc:postgresql://127.0.0.1:$port/postgres"
export PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT="$base" CHRONICLE_REQUIRE_POSTGRES=1
printf 'ponygirls-owned-chronicle-postgres-test-v1 %s\n' "$CHRONICLE_TEST_JDBC" > "$base/.owned-test-only"
check_signal
status=0
# Keep the fixture out of the runner's terminal process group: only the runner sends it TERM.
in_session='import os, sys; os.setsid(); os.execv(sys.executable, [sys.executable, *sys.argv[1:]])'
python3 -c "$in_session" "nix/tests/with-owned-$lane.py" "${bound[@]}" bash scripts/backend-sbt.sh "$task" >"$report/run.log" 2>&1 &
wrapper=$!
# Acquisition is over. A signal now exits immediately, including just before wait.
trap 'end_by_signal 129' HUP
trap 'end_by_signal 130' INT
trap 'end_by_signal 131' QUIT
trap 'end_by_signal 143' TERM
check_signal
wait "$wrapper" || status=$?
wrapper=''
cat "$report/run.log"
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || { if (( status == 0 )); then status=1; fi; }
exit "$status"
