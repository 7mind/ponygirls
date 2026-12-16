#!/usr/bin/env bash
# Chronicle transfer suites, with two databases this run owns. Run under nix develop .#chronicle.
# The lock excludes another pair run, not the other Chronicle lanes that write the same JUnit directory.
set -euo pipefail
dir=$(dirname -- "$0")
cd "$dir/../.."
refuse() { printf 'Chronicle transfer runner refused: %s\n' "$1" >&2; exit 2; }
lane=${1:-}
pair_parts=0
part=''
# A lane runs as pair_parts parts (--part 0 to pair_parts-1), each on its own source copy, PostgreSQL and target server: the
# classes are split by one TestGroups.assign (build.sbt, chroniclePairPartSettings) over group_seed and a part fails unless it
# ran exactly its group. nix/tests/jvm-suites.nix reads each lane's pair_parts below to make one check a part. pair_parts and
# group_seed are set by the coordinator at each cut from the classes' measured times, with the projected sums beside them.
case "$lane" in
  mongodb)
    config=PostgresMongoSuites
    prefix=chronicle.storage.mongodb.PostgresToMongo
    binary=MONGODB_BIN
    # The fixture's bound on ONE PART's command, in place of its default of an hour (the owner's rule for a lane's guard:
    # about twice its largest measured whole time). Measured on 15 December 2026 with 49 classes in four parts, built side
    # by side in the Nix sandbox (host load 27 to 65): 8,396 s of suite time together, the fullest part 3,118 s, all four
    # built in 3,355 s with the compile. With the seed below the fullest part is projected at 2,919 s of suite time and
    # about 250 s of compile and server start: the bound is about twice that.
    bound=(--child-timeout-seconds=6300)
    # Set on 16 Dec for 53 classes from each class's largest measured suite time (11,870 s together), the assignment
    # simulated for seeds 1 to 60,000: parts of 2,986, 2,948, 2,945 and 2,990 s (by the times of the last whole build of
    # the lane alone: 2,677, 1,765, 2,572 and 2,784 s). The earlier seed, picked for 52 classes, projected a part of
    # 3,327 s once the 53rd class was added.
    # Set again on 16 Dec for 54 classes (the whole transfers through the process entrance joined the lane; 12,063 s
    # together), seeds 1 to 20,000: parts of 3,014, 2,991, 3,029 and 3,031 s.
    pair_parts=4
    group_seed=5779
    ;;
  clickhouse)
    config=PostgresClickHouseSuites
    prefix=chronicle.storage.clickhouse.PostgresToClickHouse
    binary=CLICKHOUSE_BIN
    # The fixture's bound on ONE PART's command, in place of its default of an hour (the owner's rule for a lane's
    # guard: about twice its largest measured whole time). Measured on 15 December 2026 with 25 classes in three parts,
    # built side by side in the Nix sandbox beside another landing's verification (host load 41 to 57): the parts'
    # commands took 4,005 s, 3,858 s and 4,145 s, the compile included (3,815, 3,673 and 3,956 s of suite time). The
    # same 25 classes run one after another on the host took 8,169 s.
    # Measured on 15 December 2026 with all 68 classes in six parts, built side by side in the Nix sandbox (host load 8
    # to 47): the whole build took 6,551 s; under the earlier seed the fullest part ran 6,306 s of suite time, the six
    # together 29,060 s. The bound is about twice the fullest part this seed projects (4,939 s) and 1.7 times the
    # fullest part measured under any seed.
    bound=(--child-timeout-seconds=10800)
    # Set on 15 Dec for those 68 classes from that build's suite times, the assignment simulated for seeds 1 to
    # 60,000: parts of 4,939, 4,743, 4,747, 4,803, 4,937 and 4,892 s.
    # Set again on 16 Dec for 69 classes (the whole transfers through the process entrance joined the lane with about
    # 970 s; 30,031 s together; the earlier seed would have put 6,426 s into one part), seeds 1 to 20,000: parts of
    # 5,073, 5,060, 5,165, 4,891, 5,025 and 4,818 s. The bound stays about twice the fullest.
    pair_parts=6
    group_seed=13704
    ;;
  *) refuse 'expected mongodb or clickhouse' ;;
esac
shift
if (( $# == 0 )); then
  task="chronicleServer/$config/testFull"
elif (( $# == 2 )) && [[ $1 == --suite && $2 == "$prefix"* && ${2#"$prefix"} =~ ^[A-Za-z0-9_]+$ ]]; then
  task="chronicleServer/$config/testOnly $2"
elif (( $# == 2 && pair_parts > 0 )) && [[ $1 == --part && $2 =~ ^(0|[1-9][0-9]?)$ ]] && (( $2 < pair_parts )); then
  part=$2
  task="chronicleServer/$config/testFull"
else
  refuse "expected no arguments, --suite ${prefix}<SuiteName>, or --part <index> below pair_parts of the lane"
fi
# Check presence, even for empty values. Keep PG_BIN (toolchain location), not libpq inputs.
for name in "${!PG@}" "${!CHRONICLE_TEST_@}" "${!CHRONICLE_PAIR_@}" "${!CHRONICLE_MONGODB_TEST_GROUP@}" "${!CHRONICLE_CLICKHOUSE_TEST_GROUP@}" \
  "${!MONGODB_TEST_@}" "${!CLICKHOUSE_TEST_@}" "${!PONYGIRLS_OWNED_@}" CHRONICLE_REQUIRE_POSTGRES; do
  [[ -v $name ]] || continue
  case "$name" in
    PG_BIN) ;;
    PG*|CHRONICLE_PAIR_*|CHRONICLE_TEST_JDBC|CHRONICLE_REQUIRE_POSTGRES|CHRONICLE_TEST_GROUP*|CHRONICLE_MONGODB_TEST_GROUP*|CHRONICLE_CLICKHOUSE_TEST_GROUP*|MONGODB_TEST_*|CLICKHOUSE_TEST_*|PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT|PONYGIRLS_OWNED_MONGODB_ROOT|PONYGIRLS_OWNED_CLICKHOUSE_ROOT)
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
if [[ -n $part ]]; then
  assignment=$report/part-assignment
  export CHRONICLE_PAIR_PART=$part CHRONICLE_PAIR_PARTS=$pair_parts CHRONICLE_PAIR_SEED=$group_seed CHRONICLE_PAIR_ASSIGNMENT=$assignment
fi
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
# A part ran its group: the classes the sbt run assigned to it, and no other, each with cases in one report.
if [[ -n $part ]]; then
  python3 - "$assignment" "$xml" <<'PY' || { if (( status == 0 )); then status=1; fi; }
import collections, pathlib, sys
import xml.etree.ElementTree as ET
assigned = collections.Counter(pathlib.Path(sys.argv[1]).read_text().split())
reported = collections.Counter()
for report in sorted(pathlib.Path(sys.argv[2]).glob("*.xml")):
    for suite in ET.parse(report).getroot().iter("testsuite"):
        if suite.find("testcase") is not None: reported[suite.get("name")] += 1
problems = [f"{name}: assigned {assigned[name]}, reported {reported[name]}" for name in sorted(assigned | reported) if assigned[name] != reported[name]]
if not assigned: problems.append("the assignment is empty")
if problems:
    print("Part did not run its group:\n" + "\n".join(problems), file=sys.stderr)
    sys.exit(1)
print(f"Part ran its group: {sum(assigned.values())} classes")
PY
fi
exit "$status"
