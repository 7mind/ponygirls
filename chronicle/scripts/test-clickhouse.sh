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
# it there are as many as processors (NIX_BUILD_CORES, else nproc), at most max_groups. The number is taken only as
# decimal digits and from 1 to 64: a group is a server and a JVM (about 1.3 GiB), the default is at most max_groups, and two
# digits keep every later arithmetic on it far from an overflow. Anything else is refused (status 2) before the lane's
# lock is taken and before the earlier reports are moved. Which suites share a group is
# sbt's, from the suites' names and group_seed (CHRONICLE_TEST_GROUP_SEED, which this script sets for its sbt), and so
# is the one group that runs while no other does, before the others or after them: the group of the suite
# with a case that comes near its bound beside them (chronicleClickHouseSerialSuites in build.sbt, with what was
# measured). The servers of the groups that have ended stay, idle, until the lane ends.
# Every run of the fixture gets lane_seconds as its bound on a command, in place of the fixture's default of an hour:
# the bound is the guard against a lane that never ends, and the suites alone come near an hour once the account legs
# run (11 December, host load 100 to 150, six groups: 8,843 s of suites beside the serial one, 2,506 s in the fullest
# of the five side-by-side groups, then the serial suite's 958 to 1,283 s). Groups are filled by name, not by time.
# Ten groups since 13 December (six before): the lane had grown from 114 to about 150 suites. With six groups it took
# 78 minutes at 114 suites (12,262 s of suites beside the serial one, 1,119 s for the serial suite), and the first 51
# suites of the larger lane ran 1.3 times slower beside the other checks of a verification: about 125 minutes were
# to be expected against lane_seconds. Nine side-by-side groups bring the fullest group back to under an hour; the
# bound is unchanged.
# Fourteen groups, a group seed and a bound of 220 minutes since 14 December. The lane of 148 suites took 89.7 and
# 93.4 minutes with ten groups on 13 December (its serial suite 1,418 and 2,056 s of that). Since then it has grown to
# 176 suites; taking each suite's largest completed time, that is 33,862 s beside the serial suite (an estimate:
# the times were measured at host loads of 20 to 80, not in one run). Filled by name alone (seed 0), the fullest of the
# thirteen side-by-side groups would hold 4,938 s; with group_seed it holds 3,208 s (mean 2,605 s): about
# 110 minutes for the lane with its compile and the serial suite. The bound is twice that estimate (the owner's rule
# for a lane's guard is about twice its largest measured whole-lane time; this lane has not been measured yet). The
# seed was chosen by trying seeds against those times; choose it again when the lane's suites change much, and set the
# bound again from the lane's next measured time.
# Chosen again on 14 December (evening): that morning's lane of 177 suites took about 80 minutes. The lane now holds
# 335 suite classes (the contract legs are registered as several classes each); taking each class's largest completed
# time, that is 50,543 s beside the serial suite. Filled by name alone the fullest side-by-side group would hold
# 4,975 s; with the seed below it holds 4,287 s (mean 3,888 s): about 85 to 95 minutes for the lane. The bound stays.
# Chosen again on 16 December: that lane of 335 classes took about 97 minutes on 14 December. The lane now holds 363
# suite classes (the release of the store, its imported starts, the carried-window and batching suites); taking each
# class's largest completed time, that is 58,657 s beside the serial suite. Filled by name alone the fullest
# side-by-side group would hold 6,855 s; with the seed below it holds 4,917 s (mean 4,512 s): about 95 to 105 minutes
# for the lane. The bound stays (about twice).
#
# A server is one run of the fixture (nix/tests/with-owned-clickhouse.py): it starts the server, gives it to one command
# and removes it when that command has ended, after it has stopped whatever the command left running. This script
# starts one run a group, all at once, each in a session of its own. Each run's command writes the variables of its
# server to the group's file (<report>/groups/<group>; CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS names the directory).
# The command of group 0 then waits for the files of all groups and becomes sbt, which gives each group's JVM the
# variables of that group's file. The commands of the other groups do nothing but hold their servers: each reads its
# standard input to the end, a pipe that only this script writes to and that ends when this script closes it or is gone.
#
# The lane ends with the first run of the fixture that ends, whatever ended it:
#   the run of group 0, when sbt has ended (the suites have passed or failed, sbt did not start, the fixture's bound on
#   a command has passed for it) or when that run's server did not start: this script closes the pipe, the other runs
#   end, and each of them must end with status 0;
#   another group's run (its server did not start, or the fixture's bound has passed for its command): the lane has
#   failed. No suite of that group moves to another server. This script ends the runs that are left, as below.
# SIGTERM, SIGINT, SIGHUP and SIGQUIT to this script end the runs the same way. While the runs are being started a
# signal is recorded, and acted on once every run that was started is recorded. No run is started once the signal is
# recorded: a start is decided in the forked child, by what was recorded when the shell forked it. A signal recorded
# after the fork, also one that came just before it, finds the run started, and it is ended with the others. A run
# that ends while the others are still being started ends the lane like any other: the runs are asked of, not waited
# for in the order of their ends.
# A shell cannot trap a signal that it inherited as ignored, and such a signal ends nothing here. A shell without job
# control starts a background command with SIGINT and SIGQUIT ignored: a caller that starts the lane so ends it with
# SIGTERM, or restores the signal's default action before it starts bash.
#
# How the runs that are left are ended. A run of the fixture must not be signalled while it creates its server (it could
# end without removing what was just created), so:
#   the run of group 0 gets SIGTERM, and only once its command has started (its group's file is there: the server is
#   up, and from then on the fixture stops the command and removes the server on a signal): sbt and its JVMs are
#   stopped before the other servers go. Before that this script waits for the file, or for that run to end;
#   the other runs get no signal at all: the pipe is closed, a holding command ends at once, also one that only
#   starts later, and its run removes its server.
# This script waits for every run before it ends, and a run of the fixture ends only after its cleanup: a lane that is
# told to end while servers start ends when each start has succeeded or failed and each cleanup has ended. Neither of
# the fixture's times is a deadline for that: READY_SECONDS (120 s) is its budget for a server to answer, and with
# --docker DOCKER_SECONDS (300 s) bounds each docker command, not a start or a cleanup. A docker command of the cleanup
# that fails or runs out of its time can leave a container, also one whose creation the fixture recorded.
# The runs are in sessions of their own so that what a terminal sends to this script's process group (SIGINT, SIGQUIT,
# SIGHUP) reaches the runs through this script only.
# What this script cannot guarantee:
#   a signal that somebody sends to a run of the fixture itself, past this script, while that run creates its server
#   (the fixture's own window);
#   with --docker, a container whose creation was done but not answered within the fixture's bound on a docker command:
#   the fixture ends without having recorded the container and removes nothing, and this script must not remove a
#   container that it cannot know to be its own (the fixture's limit: that container is left);
#   the one SIGTERM to the run of group 0, inside the fixture's own window: the fixture looks for a recorded signal and
#   then arms the wait for its command (two statements), and a signal that it handles between the two is only recorded.
#   That run then goes on until its command has ended or the lane's bound on a command (lane_seconds) has passed; this
#   script sends it no second SIGTERM and waits for it;
#   the SIGTERM to the run of group 0 names its process by its number, checked just before as this shell's child: a
#   number that the system gave to another process between the two commands (the run ended and was reaped there, and
#   its number was taken again at once) would get the signal;
#   its own end by SIGKILL: then nobody waits. The holding runs end by their pipe and remove their servers; the run of
#   group 0 goes on until sbt has ended or, where a group's file never comes (this script was killed while it started
#   the runs, or a server did not start), until the lane's bound on a command (lane_seconds). Until then that sbt can
#   still write reports into this worktree (chronicle/target/test-reports), so a new run of this lane here is refused
#   while that run lives (the lock below).
# One run of this lane a worktree: a lock on chronicle/target/clickhouse-lane.lock, taken without waiting before the
# earlier reports are moved aside and held by this script and by the run of group 0 (sbt's), so also after this
# script's own end. It does not exclude the PostgreSQL lane, which writes the same directory, nor a reader of the
# reports.
set -euo pipefail
cd "$(dirname "$0")/../.."
usage='Usage: chronicle/scripts/test-clickhouse.sh [--docker]'
owner=()
if (( $# == 1 )) && [[ $1 == --docker ]]; then owner=(--docker); elif (( $# != 0 )); then echo "$usage" >&2; exit 2; fi
if (( ${#owner[@]} == 0 )); then : "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#chronicle), or pass --docker}"; fi
max_groups=14
lane_seconds=13200
group_seed=995
if [[ -v CHRONICLE_CLICKHOUSE_TEST_GROUPS ]]; then
  groups=$CHRONICLE_CLICKHOUSE_TEST_GROUPS
else
  cores=${NIX_BUILD_CORES:-0}
  if (( cores == 0 )); then cores=$(nproc); fi
  groups=$(( cores < max_groups ? cores : max_groups ))
fi
# Judged as text, before any arithmetic on it: at most two digits, so nothing can wrap round.
if [[ ! $groups =~ ^[123456789][0123456789]?$ ]] || (( groups > 64 )); then
  echo "test-clickhouse.sh: refused: CHRONICLE_CLICKHOUSE_TEST_GROUPS must be a number from 1 to 64 in decimal digits, not '$groups'" >&2
  exit 2
fi
mkdir -p chronicle/target/validation-runs
exec {lane}> chronicle/target/clickhouse-lane.lock
if ! python3 -c 'import fcntl, sys; fcntl.flock(int(sys.argv[1]), fcntl.LOCK_EX | fcntl.LOCK_NB)' "$lane" 2> /dev/null; then
  echo 'test-clickhouse.sh: refused: a run of this lane in this worktree has not ended (its sbt can still write chronicle/target/test-reports)' >&2
  exit 2
fi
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
# What starts a run of the fixture: the command that follows, in a session of its own.
in_session='import os, sys; os.setsid(); os.execvp(sys.argv[1], sys.argv[1:])'

export CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS=$report/groups
export CHRONICLE_TEST_GROUP_SEED=$group_seed
mkdir "$CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS"
# What the runs print goes through one tee, which no signal ends: it ends when the last of them has closed its end of
# the pipe.
exec {log}> >(trap '' TERM INT HUP QUIT; exec tee "$report/run.log")
tee=$!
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
# that is ignored by now (two signals that came together): so the wait is made again while the child still runs.
reap() { while wait "$1" 2> /dev/null; runs_on "$1"; do sleep 0.2 || true; done; }
# Ends the runs that are left and waits for them (the head says why in this way): the run of group 0 by SIGTERM once
# its command has started, the others by the end of their pipe alone.
end_runs() {
  local group
  trap '' TERM INT HUP QUIT
  if [[ -v 'runs[0]' ]]; then
    until [[ -e $CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS/0 ]] || ! runs_on "${runs[0]}"; do sleep 0.2 || true; done
    if runs_on "${runs[0]}"; then kill -TERM "${runs[0]}" 2>/dev/null || true; fi
    reap "${runs[0]}"
    unset 'runs[0]'
  fi
  exec {hold}>&-
  for group in "${!runs[@]}"; do reap "${runs[group]}"; done
  runs=()
  exec {log}>&-
  reap "$tee"
}
trap end_runs EXIT
# While the runs are being started a signal is only recorded: acted on at once, it could come between the start of a
# run and the record of its process, and that run would be left to itself.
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

# Becomes the run of the fixture for group $1. Called in the background, so this is the forked child, which has
# `signalled` as it was at the fork: where a signal was recorded by then, it starts nothing. The run of group 0 keeps
# the lane's lock.
start_run() {
  if [[ -n $signalled ]]; then trap - EXIT; exit 0; fi
  if (( $1 == 0 )); then
    exec python3 -c "$in_session" python3 nix/tests/with-owned-clickhouse.py "--child-timeout-seconds=$lane_seconds" "${owner[@]}" bash -c "$group_command" group "$CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS" 0 "$groups" \
      bash scripts/backend-sbt.sh 'chronicleServer/ClickHouseSuites/testFull' >&"$log" 2>&1 {log}>&- {hold}>&- {held}<&-
  else
    exec python3 -c "$in_session" python3 nix/tests/with-owned-clickhouse.py "--child-timeout-seconds=$lane_seconds" "${owner[@]}" bash -c "$group_command" group "$CHRONICLE_CLICKHOUSE_TEST_GROUP_SERVERS" "$1" "$groups" \
      <&"$held" >&"$log" 2>&1 {log}>&- {hold}>&- {held}<&- {lane}>&-
  fi
}
printf 'CHRONICLE ON CLICKHOUSE: %s test groups, one owned ClickHouse server each.\n' "$groups" >&"$log"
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
if (( ${#runs[@]} == 0 )); then echo 'test-clickhouse.sh: no run of the fixture was started' >&"$log"; exit 1; fi

# The first run that has ended, the lowest group of several: looked for twice a second in what the shell's children
# are (runs_on), not with `wait -n`, which waits for the next end and can pass over a run that ended earlier, as one
# does whose server did not start while the other runs were still being started.
status=0 first=0 which=''
until [[ -n $which ]]; do
  for group in "${!runs[@]}"; do if ! runs_on "${runs[group]}"; then which=$group; break; fi; done
  # A sleep that a signal to the whole process group ends is one more turn of the loop: the signal's trap ends the lane.
  if [[ -z $which ]]; then sleep 0.5 || true; fi
done
wait "${runs[which]}" || first=$?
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
  unset "runs[$which]"
  echo "test-clickhouse.sh: the lane has failed: the fixture's run for group $which ended with status $first before sbt had ended" \
    '(of the fixture: 124 when its bound on a command has passed; 1, with its report above, when its server did not start)' >&"$log"
  status=1
fi
end_runs
trap - EXIT TERM INT HUP QUIT
python3 scripts/junit-gate.py --counts "$report/counts.json" "$xml" || status=1
exit "$status"
