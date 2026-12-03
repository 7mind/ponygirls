#!/usr/bin/env bash
# The suites of Chronicle's ClickHouse storage (chronicle.storage.clickhouse): the ClickHouse legs of the contract suites
# and what only that store has, against ClickHouse servers this run owns. Run from anywhere:
#   in the pinned shell (nix develop .#chronicle or .#backend): processes of the flake's nixpkgs binary (CLICKHOUSE_BIN);
#   with --docker: containers of the official image of the same version (development).
# The other suites of the server, in memory and on PostgreSQL, are chronicle/scripts/test-postgres.sh.
# JUnit XML lands in chronicle/target/test-reports; scripts/junit-gate.py fails the run on any failure, error or skip
# and on an empty run.
#
# The suites run in groups, side by side: one owned server and one forked test JVM a group, the suites of a group one
# after the other on its server. CHRONICLE_CLICKHOUSE_TEST_GROUPS is the number of groups (1: the serial lane); without
# it there are as many as processors (NIX_BUILD_CORES, else nproc), at most max_groups. Which suites share a group is
# sbt's, and so is the one group that runs while no other does, after the others have ended: the group of the suite
# whose case races the leases it gives (chronicleClickHouseSerialSuites in build.sbt). The servers of the groups that
# have ended stay, idle, until the lane ends.
#
# A server is one run of the fixture (nix/tests/with-owned-clickhouse.py): it starts the server, gives it to one command
# and removes it when that command has ended, after it has stopped whatever the command left running. This script
# starts one run a group, all at once. Each run's command writes the variables of its server to the group's file
# (<report>/groups/<group>; CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS names the directory). The command of group 0 then
# waits for the files of all groups and becomes sbt, which gives each group's JVM the variables of that group's file.
# The commands of the other groups do nothing but hold their servers: each reads its standard input to the end, a pipe
# that only this script writes to and that ends when this script closes it or is gone.
#
# The lane ends with the first run of the fixture that ends, whatever ended it:
#   the run of group 0, when sbt has ended (the suites have passed or failed, sbt did not start, the fixture's bound on
#   a command has passed for it) or when that run's server did not start: this script closes the pipe, the other runs
#   end, and each of them must end with status 0;
#   another group's run (its server did not start, or the fixture's bound has passed for its command): the lane has
#   failed. No suite of that group moves to another server. This script ends the runs that are left with SIGTERM, the
#   run of group 0 first, so that sbt and its JVMs are stopped before the other servers go.
# SIGTERM and SIGINT to this script end the runs the same way. A run stops its command and removes its server and its
# directory before it ends, and this script waits for every run before it ends.
set -euo pipefail
cd "$(dirname "$0")/../.."
usage='Usage: chronicle/scripts/test-clickhouse.sh [--docker]'
owner=()
if (( $# == 1 )) && [[ $1 == --docker ]]; then owner=(--docker); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#chronicle), or pass --docker}"; fi
max_groups=6
if [[ -v CHRONICLE_CLICKHOUSE_TEST_GROUPS ]]; then
  groups=$CHRONICLE_CLICKHOUSE_TEST_GROUPS
else
  cores=${NIX_BUILD_CORES:-0}
  if (( cores == 0 )); then cores=$(nproc); fi
  groups=$(( cores < max_groups ? cores : max_groups ))
fi
if [[ ! "$groups" =~ ^[1-9][0-9]*$ ]]; then echo 'CHRONICLE_CLICKHOUSE_TEST_GROUPS must be a positive integer' >&2; exit 2; fi
mkdir -p chronicle/target/validation-runs
report=$(mktemp -d "$PWD/chronicle/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
xml=chronicle/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Chronicle on ClickHouse test report: $report"

# What a run of the fixture runs: bash -c "$group_command" group DIRECTORY GROUP GROUPS [COMMAND...]. It writes the
# variables of the server it was given, named one by one, as the file GROUP of DIRECTORY. With a COMMAND it then waits
# for the files of all GROUPS and becomes that command; without one it holds its server until its standard input ends.
group_command='set -euo pipefail
directory=$1 group=$2 groups=$3
shift 3
{
  printf "%s=%s\n" CLICKHOUSE_TEST_URL "$CLICKHOUSE_TEST_URL" CLICKHOUSE_TEST_USER "$CLICKHOUSE_TEST_USER"
  printf "%s=%s\n" CLICKHOUSE_TEST_CONTROL "$CLICKHOUSE_TEST_CONTROL" PONYGIRLS_OWNED_CLICKHOUSE_ROOT "$PONYGIRLS_OWNED_CLICKHOUSE_ROOT"
  if [[ -v CLICKHOUSE_TEST_PASSWORD_FILE ]]; then printf "%s=%s\n" CLICKHOUSE_TEST_PASSWORD_FILE "$CLICKHOUSE_TEST_PASSWORD_FILE"; fi
} > "$directory/$group.writing"
mv "$directory/$group.writing" "$directory/$group"
if (( $# == 0 )); then while read -r _; do :; done; exit 0; fi
for (( other = 0; other < groups; other++ )); do until [[ -e $directory/$other ]]; do sleep 0.2; done; done
exec "$@"'

export CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS=$report/groups
mkdir "$CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS"
# What the runs print goes through one tee, which ends when the last of them has closed its end of the pipe.
exec {log}> >(exec tee -i "$report/run.log")
tee=$!
# The pipe that the holding commands read. Its only writing end is this script's, so it ends with this script however
# that ends. It is opened a second time, for reading alone: the first end can write too, and a reader must hold none.
mkfifo "$report/hold"
exec {hold}<>"$report/hold" {held}<"$report/hold"
rm "$report/hold"

# The runs of the fixture that have not been waited for, by group.
runs=()
# Ends the runs that are left and waits for them: the run of group 0 first (sbt and its JVMs stop before the other
# servers go), then the others, which SIGTERM ends at once and the end of their pipe also where they hold a server.
end_runs() {
  local group
  trap '' TERM INT
  if [[ -v 'runs[0]' ]]; then
    kill -TERM "${runs[0]}" 2>/dev/null || true
    wait "${runs[0]}" || true
    unset 'runs[0]'
  fi
  exec {hold}>&-
  for group in "${!runs[@]}"; do kill -TERM "${runs[group]}" 2>/dev/null || true; done
  for group in "${!runs[@]}"; do wait "${runs[group]}" || true; done
  runs=()
  exec {log}>&-
  wait "$tee" || true
}
trap end_runs EXIT
trap 'exit 143' TERM
trap 'exit 130' INT

printf 'CHRONICLE ON CLICKHOUSE: %s test groups, one owned ClickHouse server each.\n' "$groups" >&"$log"
for (( group = 0; group < groups; group++ )); do
  if (( group == 0 )); then
    python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash -c "$group_command" group "$CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS" 0 "$groups" \
      bash scripts/backend-sbt.sh 'chronicleServer/ClickHouseSuites/testFull' >&"$log" 2>&1 {log}>&- {hold}>&- {held}<&- &
  else
    python3 nix/tests/with-owned-clickhouse.py "${owner[@]}" bash -c "$group_command" group "$CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS" "$group" "$groups" \
      <&"$held" >&"$log" 2>&1 {log}>&- {hold}>&- {held}<&- &
  fi
  runs[group]=$!
done
exec {held}<&-

status=0 first=0 ended='' which=''
wait -n -p ended "${runs[@]}" || first=$?
for group in "${!runs[@]}"; do if [[ ${runs[group]} == "$ended" ]]; then which=$group; fi; done
if [[ $which == 0 ]]; then
  unset 'runs[0]'
  status=$first
  if (( first == 124 )); then echo 'test-clickhouse.sh: the fixture stopped sbt: its bound on a command had passed (status 124)' >&"$log"; fi
  exec {hold}>&-
  for group in "${!runs[@]}"; do
    code=0
    wait "${runs[group]}" || code=$?
    unset "runs[$group]"
    if (( code != 0 )); then
      echo "test-clickhouse.sh: the lane has failed: the fixture's run for group $group ended with status $code, not 0, after sbt had ended" >&"$log"
      status=1
    fi
  done
else
  if [[ -n $which ]]; then unset "runs[$which]"; fi
  echo "test-clickhouse.sh: the lane has failed: the fixture's run for group ${which:-?} ended with status $first before sbt had ended" \
    '(of the fixture: 124 when its bound on a command has passed; 1, with its report above, when its server did not start)' >&"$log"
  status=1
fi
end_runs
trap - EXIT TERM INT
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
