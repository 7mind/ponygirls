#!/usr/bin/env bash
# The suites of Chronicle's MongoDB storage (chronicle.storage.mongodb): the MongoDB legs of the contract suites and
# what only that store has, including uploads and raw file windows, against owned MongoDB servers (MONGODB_BIN,
# set by the pinned shell: nix develop .#chronicle or .#backend). Run from anywhere.
# The other suites of the server are chronicle/scripts/test-postgres.sh (in memory and on PostgreSQL) and
# chronicle/scripts/test-clickhouse.sh.
# JUnit XML lands in chronicle/target/test-reports; scripts/junit-gate.py fails the run on any failure, error or skip
# and on an empty run.
#
# The suites run in groups, side by side: one owned server and one forked test JVM a group, the suites of a group one
# after the other on its server. CHRONICLE_MONGODB_TEST_GROUPS is the number of groups (1: the serial lane); without it
# there are as many as processors (NIX_BUILD_CORES, else nproc), at most max_groups. The number is taken only as
# decimal digits and from 1 to 64; anything else is refused (status 2) before the lane's lock is taken and before the
# earlier reports are moved. Which suites share a group is sbt's.
#
# A server is one run of the fixture (nix/tests/with-owned-mongodb.py): it starts the server, gives it to one command
# and removes it when that command has ended, after it has stopped whatever the command left running. This script
# starts one run a group, all at once, each in a session of its own, so that what a terminal sends to this script's
# process group reaches the runs through this script only. Each run's command writes the variables of its server to
# the group's file (<report>/groups/<group>; CHRONICLE_MONGODB_TEST_GROUP_SERVERS names the directory). The command of
# group 0 then waits for the files of all groups and becomes sbt, which gives each group's JVM the variables of that
# group's file. The commands of the other groups do nothing but hold their servers: each reads its standard input to
# the end, a pipe that only this script writes to and that ends when this script closes it or is gone.
#
# The lane ends with the first run of the fixture that ends, whatever ended it:
#   the run of group 0, when sbt has ended (the suites have passed or failed, sbt did not start, the fixture's bound on
#   a command has passed for it) or when that run's server did not start: this script closes the pipe, the other runs
#   end, and each of them must end with status 0;
#   another group's run (its server did not start, or the fixture's bound has passed for its command): the lane has
#   failed. No suite of that group moves to another server. This script ends the runs that are left.
# SIGTERM, SIGINT, SIGHUP and SIGQUIT to this script end the runs the same way: every run that is left gets SIGTERM,
# which this fixture takes at any moment (it does not let a signal cut the start of its server or its cleanup short,
# stops its command and removes its server), the pipe is closed, and this script waits for every run. While the runs
# are being started a signal is recorded, and acted on once every run that was started is recorded: acted on at once,
# it could come between the start of a run and the record of its process, and that run would be left to itself.
# A shell cannot trap a signal that it inherited as ignored, and such a signal ends nothing here.
#
# What this script cannot guarantee: after its own end by SIGKILL nobody waits. The holding runs end by their pipe and
# remove their servers; the run of group 0 goes on until sbt has ended or the fixture's bound on a command has passed.
# Until then that sbt can still write reports into this worktree, so a new run of this lane here is refused while a
# run lives (the lock below).
# One run of this lane a worktree: a lock on chronicle/target/mongodb-lane.lock, taken without waiting before the
# earlier reports are moved aside and held by this script and by every run of the fixture, so also after this script's
# own end. It does not exclude the other lanes, which write the same directory, nor a reader of the reports.
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# != 0 )); then echo 'Usage: chronicle/scripts/test-mongodb.sh' >&2; exit 2; fi
: "${MONGODB_BIN:?use the pinned shell (nix develop .#chronicle)}"
# A group is a server, whose cache the fixture bounds at 1 GiB, and a JVM.
max_groups=6
if [[ -v CHRONICLE_MONGODB_TEST_GROUPS ]]; then
  groups=$CHRONICLE_MONGODB_TEST_GROUPS
else
  cores=${NIX_BUILD_CORES:-0}
  if (( cores == 0 )); then cores=$(nproc); fi
  groups=$(( cores < max_groups ? cores : max_groups ))
fi
# Judged as text, before any arithmetic on it: at most two digits, so nothing can wrap round.
if [[ ! $groups =~ ^[123456789][0123456789]?$ ]] || (( groups > 64 )); then
  echo "test-mongodb.sh: refused: CHRONICLE_MONGODB_TEST_GROUPS must be a number from 1 to 64 in decimal digits, not '$groups'" >&2
  exit 2
fi
mkdir -p chronicle/target/validation-runs
exec {lane}> chronicle/target/mongodb-lane.lock
if ! python3 -c 'import fcntl, sys; fcntl.flock(int(sys.argv[1]), fcntl.LOCK_EX | fcntl.LOCK_NB)' "$lane" 2> /dev/null; then
  echo 'test-mongodb.sh: refused: a run of this lane in this worktree has not ended (its sbt can still write chronicle/target/test-reports)' >&2
  exit 2
fi
report=$(mktemp -d "$PWD/chronicle/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
# Earlier XML is moved aside: it must not count for this run.
xml=chronicle/target/test-reports
if [[ -d "$xml" ]]; then mv "$xml" "$report/previous-test-reports"; fi
echo "Chronicle on MongoDB test report: $report"

# What a run of the fixture runs: bash -c "$group_command" group DIRECTORY GROUP GROUPS [COMMAND...]. It writes the
# variables of the server it was given as the file GROUP of DIRECTORY. With a COMMAND it then waits for the files of
# all GROUPS and becomes that command; without one it holds its server until its standard input ends.
group_command='set -euo pipefail
directory=$1 group=$2 groups=$3
shift 3
printf "%s=%s\n" MONGODB_TEST_URL "$MONGODB_TEST_URL" PONYGIRLS_OWNED_MONGODB_ROOT "$PONYGIRLS_OWNED_MONGODB_ROOT" > "$directory/$group.writing"
mv "$directory/$group.writing" "$directory/$group"
if (( $# == 0 )); then while read -r _; do :; done; exit 0; fi
for (( other = 0; other < groups; other++ )); do until [[ -e $directory/$other ]]; do sleep 0.2; done; done
exec "$@"'
# What starts a run of the fixture: the command that follows, in a session of its own.
in_session='import os, sys; os.setsid(); os.execvp(sys.argv[1], sys.argv[1:])'

export CHRONICLE_MONGODB_TEST_GROUP_SERVERS=$report/groups
mkdir "$CHRONICLE_MONGODB_TEST_GROUP_SERVERS"
# The pipe that the holding commands read. Its only writing end is this script's, so it ends with this script however
# that ends. It is opened a second time, for reading alone: the first end can write too, and a reader must hold none.
mkfifo "$report/hold"
exec {hold}<>"$report/hold" {held}<"$report/hold"
rm "$report/hold"

# The runs of the fixture that have not been waited for, by group.
runs=()
# Whether the run with that process id still runs: a child of this shell that has not ended. Read from /proc, so that a
# number given to another process after the run was reaped is never taken for the run.
runs_on() {
  local stat state parent
  { stat=$(< "/proc/$1/stat"); } 2> /dev/null || return 1
  read -r state parent _ <<< "${stat##*) }"
  [[ $state != Z && $parent == "$$" ]]
}
# Waits until that child of this shell has ended. Bash ends a `wait` early for a signal that it has taken, also one
# that is ignored by now: so the wait is made again while the child still runs.
reap() { while wait "$1" 2> /dev/null; runs_on "$1"; do sleep 0.2 || true; done; }
# Ends the runs that are left and waits for them.
end_runs() {
  local group
  trap '' TERM INT HUP QUIT
  for group in "${!runs[@]}"; do
    if runs_on "${runs[group]}"; then kill -TERM "${runs[group]}" 2> /dev/null || true; fi
  done
  exec {hold}>&-
  for group in "${!runs[@]}"; do reap "${runs[group]}"; done
  runs=()
}
trap end_runs EXIT
signalled=''
for name in TERM INT HUP QUIT; do trap "signalled=\${signalled:-$name}" "$name"; done
# Ends this script for the signal named, or does nothing where none is. The four signals are ignored before the exit,
# not only in end_runs, which the exit starts: a second signal between the two would end the script without it.
end_by() {
  local code
  case $1 in TERM) code=143 ;; INT) code=130 ;; HUP) code=129 ;; QUIT) code=131 ;; *) return 0 ;; esac
  trap '' TERM INT HUP QUIT
  exit "$code"
}

# The fixture's bound on one group's whole run, compilation included. On 2026-12-27, in the build sandbox under a
# host load of 55 to 66, the slowest group's suites took 3286 s after about 300 s of compilation and the fixture's
# standard hour cut the lane with no failing case (1860 s outside the sandbox); about twice that.
group_bound=--child-timeout-seconds=7200

# Becomes the run of the fixture for group $1. Called in the background, so this is the forked child, which has
# `signalled` as it was at the fork: where a signal was recorded by then, it starts nothing.
start_run() {
  if [[ -n $signalled ]]; then trap - EXIT; exit 0; fi
  if (( $1 == 0 )); then
    exec python3 -c "$in_session" python3 nix/tests/with-owned-mongodb.py "$group_bound" bash -c "$group_command" group "$CHRONICLE_MONGODB_TEST_GROUP_SERVERS" 0 "$groups" \
      bash scripts/backend-sbt.sh 'chronicleServer/MongoSuites/testFull' {hold}>&- {held}<&-
  else
    exec python3 -c "$in_session" python3 nix/tests/with-owned-mongodb.py "$group_bound" bash -c "$group_command" group "$CHRONICLE_MONGODB_TEST_GROUP_SERVERS" "$1" "$groups" \
      <&"$held" {hold}>&- {held}<&-
  fi
}
printf 'CHRONICLE ON MONGODB: %s test groups, one owned MongoDB server each.\n' "$groups"
for (( group = 0; group < groups; group++ )); do
  if [[ -n $signalled ]]; then break; fi
  start_run "$group" &
  runs[group]=$!
done
exec {held}<&-
# Every run that was started is recorded: from here a signal ends the lane when it comes, and one that was recorded
# does now.
for name in TERM INT HUP QUIT; do trap "end_by $name" "$name"; done
end_by "$signalled"
# Without a run there is nothing whose end could end the lane.
if (( ${#runs[@]} == 0 )); then echo 'test-mongodb.sh: no run of the fixture was started' >&2; exit 1; fi

# The first run that has ended, the lowest group of several: looked for twice a second in what the shell's children
# are (runs_on), not with `wait -n`, which waits for the next end and can pass over a run that ended earlier.
status=0 first=0 which=''
until [[ -n $which ]]; do
  for group in "${!runs[@]}"; do if ! runs_on "${runs[group]}"; then which=$group; break; fi; done
  # A sleep that a signal to the whole process group ends is one more turn of the loop: the signal's trap ends the lane.
  if [[ -z $which ]]; then sleep 0.5 || true; fi
done
wait "${runs[which]}" || first=$?
unset "runs[$which]"
if [[ $which == 0 ]]; then
  status=$first
  if (( first == 124 )); then echo 'test-mongodb.sh: the fixture stopped sbt: its bound on a command had passed (status 124)' >&2; fi
  exec {hold}>&-
  for group in "${!runs[@]}"; do
    code=0
    wait "${runs[group]}" || code=$?
    unset "runs[$group]"
    if (( code != 0 )); then
      echo "test-mongodb.sh: the lane has failed: the fixture's run for group $group ended with status $code, not 0, after sbt had ended" >&2
      status=1
    fi
  done
else
  echo "test-mongodb.sh: the lane has failed: the fixture's run for group $which ended with status $first before sbt had ended" \
    '(of the fixture: 124 when its bound on a command has passed; 1, with its report above, when its server did not start)' >&2
  status=1
fi
end_runs
trap - EXIT TERM INT HUP QUIT
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
