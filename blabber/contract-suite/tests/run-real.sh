#!/usr/bin/env bash
# The client contract suite with its own HTTP clients against a real blabber server: a throwaway instance made by
# blabber/scripts/pilot-server.sh in a temporary directory (loopback, a free port; alice, bob and carol of type human,
# operator as administrator, ci of type agent; the people with a login and a password), torn down at the end. The suite
# registers the cases that need no controlled clock, no view of waiting pulls and no head setting, browser sessions
# included (tests/real-server.acceptance.ts). The cases' process starts first and binds the scripted embedding endpoint
# (src/embedding/endpoint.ts) to port zero; the instance's configuration names the port it reports. The JVM build on a
# cluster of the instance's own, on demand:
#   nix develop .#backend --command bash blabber/contract-suite/tests/run-real.sh
# Options: --server EXECUTABLE runs that blabber-server (the packaged native one) instead of the JVM build;
# --owned-database takes the database blabber of the owned PostgreSQL fixture this runs under
# (nix/tests/with-owned-postgres.py: PONYGIRLS_TEST_DATABASE_BLABBER, checked against the fixture's record, else refused
# with exit 2 before anything starts) instead of a cluster of the instance's own. --owned-mongodb uses the replica
# set of nix/tests/with-owned-mongodb.py instead. --report DIR writes the report there (an
# absent or empty directory) instead of a new temporary one. The flake check blabber-contract-native uses all three.
# Waits for the server's own readiness line, not on a timer; on every way out ends the two processes it started (the
# cases' run and the server's), each by its id (TERM, then KILL after a bounded wait). Fails on any failure, error or skip and on an empty run (scripts/junit-gate.py);
# when the run ends by itself after the server was ready, or does not exit 0 after TERM (a shutdown that was not clean);
# and when a child the run recorded (pilot-server.sh run: children/server, children/postmaster) outlives it, which is then
# ended by its recorded process id and start time. Nothing else is ever signalled. Prints paths, never a token.
set -euo pipefail
suite=$(cd "$(dirname "$0")/.." && pwd -P)
repository=$(cd "$suite/../.." && pwd -P)
refuse() { printf 'run-real.sh: refused: %s\n' "$1" >&2; exit 2; }
server_executable="" owned_database=false owned_mongodb=false report=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --server) [[ $# -ge 2 ]] || refuse "--server needs EXECUTABLE"; server_executable=$2; shift 2 ;;
    --owned-database) owned_database=true; shift ;;
    --owned-mongodb) owned_mongodb=true; shift ;;
    --report) [[ $# -ge 2 ]] || refuse "--report needs DIR"; report=$2; shift 2 ;;
    *) refuse "unknown argument: $1" ;;
  esac
done
tools=(node python3 setsid)
[[ -n "$server_executable" ]] || tools+=(java)
for tool in "${tools[@]}"; do
  command -v "$tool" >/dev/null || { printf 'run-real.sh: %s not found on PATH; run inside nix develop .#backend\n' "$tool" >&2; exit 1; }
done
[[ $owned_database == false || $owned_mongodb == false ]] || refuse "select at most one owned database fixture"
[[ $owned_database == true || $owned_mongodb == true ]] || : "${POSTGRES_HOME:?run inside nix develop .#backend}"
pilot="$repository/blabber/scripts/pilot-server.sh"
pilot_init=()
if [[ $owned_database == true ]]; then
  # The binding of blabber/scripts/test-native.sh: the descriptor must name the fixture's own database blabber as the
  # fixture recorded it, with its password file inside the fixture root, and the fixture's cluster must run. The server
  # migrates the database it is given, so nothing else is accepted. Prints the URL, the role and the password file.
  binding_status=0
  binding=$(python3 - <<'PY'
import json, os, sys
from pathlib import Path
def refuse(reason):
    print(reason)
    sys.exit(3)
value = os.environ.get('PONYGIRLS_OWNED_FIXTURE_ROOT', '')
root = Path(value)
try:
    marker = (root / '.owned-test-only').read_bytes() if value and root.is_absolute() else None
except OSError:
    marker = None
if marker != b'ponygirls-owned-test-v1\n' or root.resolve() != root or not root.name.startswith('ponygirls-owned-pg-'):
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
    refuse("PONYGIRLS_TEST_DATABASE_BLABBER does not name the fixture's own database blabber")
if not Path(expected['passwordFile']).resolve(strict=True).is_relative_to(root):
    refuse('the password file lies outside the fixture root')
try:
    pid_file = (root / 'cluster' / 'data' / 'postmaster.pid').read_text().splitlines()
    os.kill(int(pid_file[0]), 0)
    live = int(pid_file[3]) == port
except (OSError, IndexError, ValueError):
    live = False
if not live:
    refuse("the fixture's cluster is not running on its recorded port")
print(expected['jdbcUrl'])
print(expected['user'])
print(expected['passwordFile'])
PY
  ) || binding_status=$?
  if (( binding_status == 3 )); then refuse "$binding"; fi
  if (( binding_status != 0 )); then refuse "the fixture binding could not be read (exit $binding_status)"; fi
  mapfile -t database <<<"$binding"
  pilot_init=(--database-url "${database[0]}" --database-user "${database[1]}" --database-password-file "${database[2]}")
elif [[ $owned_mongodb == true ]]; then
  pilot_init=(--owned-mongodb)
fi
pilot_run=()
[[ -z "$server_executable" ]] || pilot_run=(--server "$server_executable")
if [[ -n "$report" ]]; then
  if [[ -e "$report" ]]; then
    [[ -d "$report" ]] || refuse "the report directory is not a directory: $report"
    listing_status=0
    listing=$(ls -A -- "$report") || listing_status=$?
    ((listing_status == 0)) || refuse "the report directory cannot be listed: $report"
    [[ -z "$listing" ]] || refuse "the report directory is not empty: $report"
  fi
  mkdir -p "$report"
  report=$(cd "$report" && pwd -P)
fi
# Seconds for the first start, which may build the server jar.
start_deadline_s=900
# Seconds the cases' process may take to report the endpoint's port; seconds its cases may take once the server is ready.
tests_start_deadline_s=120
run_deadline_s=300

# The suite imports the compiled generated codecs through its node_modules: a directory that has them is used as it is,
# otherwise the package build is linked there (git-ignored).
if [[ ! -e "$suite/node_modules/@ponygirls/blabber-api/package.json" ]]; then
  if [[ -e "$suite/node_modules" && ! -L "$suite/node_modules" ]]; then
    printf 'run-real.sh: %s has no @ponygirls/blabber-api and is not a link to a package build\n' "$suite/node_modules" >&2
    exit 1
  fi
  command -v nix >/dev/null || { printf 'run-real.sh: nix not found on PATH, and %s has no @ponygirls/blabber-api\n' "$suite/node_modules" >&2; exit 1; }
  package=$(nix build "$repository#ponygirls-pi-extensions" --no-link --print-out-paths)
  ln -sfn "$package/node_modules" "$suite/node_modules"
fi

[[ -n "$report" ]] || report=$(mktemp -d "${TMPDIR:-/tmp}/blabber-suite-real-report.XXXXXX")
work=$(mktemp -d "${TMPDIR:-/tmp}/blabber-suite-real.XXXXXX")
state="$work/state"
# Seconds the run may take to end after TERM before it is killed: above what pilot-server.sh run itself allows its
# children after a stop (server_grace_s and postmaster_grace_s, 25 s together).
grace_s=30
# Seconds a child the run left behind has to end after its signal before it is killed.
leftover_grace_s=10
runner=""
tests=""
ready=false
# The server's output goes through `announce`, which logs it and writes one line to this FIFO when the server says it is
# ready (or `ended` when its output ends first), and `closed` when its output ends. The FIFO is open both ways here, so a
# write never blocks and a read waits for a line, with a deadline: no polling.
signals="$work/signals"
mkfifo "$signals"
exec 3<>"$signals"
announce() {
  local said=0 line
  while IFS= read -r line; do
    printf '%s\n' "$line" >>"$work/server.log"
    if ((said == 0)) && [[ $line == 'blabber: ready' ]]; then
      said=1
      printf 'ready\n' >"$signals"
    fi
  done
  ((said == 1)) || printf 'ended\n' >"$signals"
  printf 'closed\n' >"$signals"
}
# Waits up to $1 seconds for the line $2 on the FIFO; fails at the deadline.
await_signal() {
  local line
  while read -r -t "$1" -u 3 line; do
    [[ $line == "$2" ]] && return 0
  done
  return 1
}
# Whether the job $1 of this shell still runs (its status not yet collected).
running_job() {
  local listing job
  listing=$(jobs -rp) || { printf 'run-real.sh: could not list the jobs of this shell\n' >&2; exit 1; }
  for job in $listing; do
    [[ $job != "$1" ]] || return 0
  done
  return 1
}
# Whether the job $1 ended within $2 seconds.
ended_within() {
  local tenths=$(($2 * 10))
  while running_job "$1"; do
    ((tenths > 0)) || return 1
    sleep 0.1
    tenths=$((tenths - 1))
  done
}
# "START STATE" of process $1 (fields 22 and 3 of /proc/PID/stat), or "gone".
identity() {
  local stat
  stat=$(cat "/proc/$1/stat" 2>/dev/null) || { printf 'gone\n'; return 0; }
  local -a fields
  read -r -a fields <<<"${stat##*) }"
  printf '%s %s\n' "${fields[19]}" "${fields[0]}"
}
# Whether the process recorded as PID $1 with start time $2 still runs (a zombie has ended).
recorded_runs() {
  local now
  now=$(identity "$1")
  [[ $now != gone && ${now% *} == "$2" && ${now#* } != Z ]]
}
teardown() {
  local status=$? run_status=0
  if [[ -n "$tests" ]]; then
    # The cases' run, by its id, when this script ends before it did (the server was never ready, or a signal).
    if running_job "$tests"; then
      kill -TERM "$tests" 2>/dev/null || true
    fi
    if ! ended_within "$tests" "$grace_s"; then
      printf 'run-real.sh: the cases did not end within %s s of TERM (pid %s); killing them\n' "$grace_s" "$tests" >&2
      kill -KILL "$tests" 2>/dev/null || true
      status=1
    fi
    wait "$tests" 2>/dev/null || true
  fi
  if [[ -n "$runner" ]]; then
    # Only the process this script started, by its id. Once the server was ready, the run must still be running here
    # (an end of its own is a crash), end on TERM and exit 0 (a clean shutdown); else the run fails.
    local requested=false killed=false
    if running_job "$runner"; then
      kill -TERM "$runner" 2>/dev/null || true
      requested=true
    fi
    if ! ended_within "$runner" "$grace_s"; then
      printf 'run-real.sh: the server run did not end within %s s of TERM (pid %s); killing it\n' "$grace_s" "$runner" >&2
      kill -KILL "$runner" 2>/dev/null || true
      killed=true
      status=1
    fi
    wait "$runner" 2>/dev/null || run_status=$?
    if [[ $requested == false && $ready == true ]]; then
      printf 'run-real.sh: the server run ended by itself after the server was ready (exit %s)\n' "$run_status" >&2
      status=1
    elif [[ $requested == true && $killed == false && $run_status -ne 0 ]]; then
      # Its own account says which: a serve that ended by itself before the TERM, or a shutdown that was not clean.
      printf 'run-real.sh: the server run did not end with a clean shutdown on TERM (exit %s)\n' "$run_status" >&2
      status=1
    fi
  fi
  # pilot-server.sh run records each child it launched (server, postmaster) in children/ until it has reaped it. A
  # record left behind is a run that was killed or failed to reap: the process it names, if it is still that process,
  # gets its stop signal, then KILL, and the run fails. Nothing else is ever signalled.
  local left=false record pid start signal tenths
  for record in "$state"/children/server "$state"/children/postmaster; do
    [[ -f "$record" ]] || continue
    read -r pid start <"$record"
    recorded_runs "$pid" "$start" || continue
    left=true
    signal=TERM
    [[ $record != */postmaster ]] || signal=INT
    printf 'run-real.sh: the %s of the run (pid %s) outlived it; ending it\n' "${record##*/}" "$pid" >&2
    kill -"$signal" "$pid" 2>/dev/null || true
    tenths=$((leftover_grace_s * 10))
    while recorded_runs "$pid" "$start" && ((tenths > 0)); do
      sleep 0.1
      tenths=$((tenths - 1))
    done
    if recorded_runs "$pid" "$start"; then
      kill -KILL "$pid" 2>/dev/null || true
    fi
  done
  if [[ $left == true ]]; then
    status=1
  fi
  if [[ -n "$runner" ]] && ! await_signal "$grace_s" closed; then
    printf 'run-real.sh: the server output did not end within %s s\n' "$grace_s" >&2
    status=1
  fi
  if [[ -n "$runner" && $run_status -ne 0 && -f "$work/server.log" ]]; then
    grep -E '^pilot-server\.sh: ' "$work/server.log" >&2 || true
  fi
  [[ ! -f "$work/server.log" ]] || cp "$work/server.log" "$report/server.log"
  local survivor=false
  for record in "$state"/children/server "$state"/children/postmaster; do
    [[ -f "$record" ]] || continue
    read -r pid start <"$record"
    if recorded_runs "$pid" "$start"; then
      printf 'run-real.sh: the %s of the run (pid %s) survived KILL; state kept in %s\n' "${record##*/}" "$pid" "$work" >&2
      survivor=true
    fi
  done
  if [[ $survivor == true ]]; then
    status=1
  else
    rm -rf "$work"
  fi
  printf 'Real-server contract report: %s\n' "$report"
  exit "$status"
}
trap teardown EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# The cases' process (tests/real-server.acceptance.ts) starts before anything else binds a port: it binds the scripted
# embedding endpoint to port zero and keeps it bound, writes the port to $port_fifo and waits for the line on
# $ready_fifo that names the server's origin once it is ready. Both FIFOs are open both ways here before it starts
# (fds 4 and 5), so no open waits and a read here has a deadline; it does not inherit them. Its deadline covers the
# server's start and its cases.
port_fifo="$work/embedding-port"
ready_fifo="$work/server-ready"
mkfifo "$port_fifo" "$ready_fifo"
exec 4<>"$port_fifo" 5<>"$ready_fifo"
(
  exec 3>&- 4>&- 5>&-
  cd "$suite"
  BLABBER_REAL_PORT_FIFO="$port_fifo" BLABBER_REAL_READY_FIFO="$ready_fifo" \
    BLABBER_REAL_TOKEN_FILE_FIRST="$state/tokens/alice.token" \
    BLABBER_REAL_TOKEN_FILE_SECOND="$state/tokens/bob.token" \
    BLABBER_REAL_TOKEN_FILE_THIRD="$state/tokens/carol.token" \
    BLABBER_REAL_TOKEN_FILE_ADMINISTRATOR="$state/tokens/operator.token" \
    BLABBER_REAL_TOKEN_FILE_SERVICE="$state/tokens/ci.token" \
    BLABBER_REAL_LOGIN_FIRST=alice BLABBER_REAL_PASSWORD_FILE_FIRST="$state/passwords/alice.password" \
    BLABBER_REAL_LOGIN_SECOND=bob BLABBER_REAL_PASSWORD_FILE_SECOND="$state/passwords/bob.password" \
    BLABBER_REAL_LOGIN_THIRD=carol BLABBER_REAL_PASSWORD_FILE_THIRD="$state/passwords/carol.password" \
    BLABBER_REAL_LOGIN_ADMINISTRATOR=operator BLABBER_REAL_PASSWORD_FILE_ADMINISTRATOR="$state/passwords/operator.password" \
    NO_COLOR=1 \
    exec timeout --signal=TERM --kill-after=10s "$((tests_start_deadline_s + start_deadline_s + run_deadline_s))s" \
    node --test --test-concurrency=1 --test-timeout=60000 \
    --test-reporter=spec --test-reporter-destination=stdout \
    --test-reporter=junit --test-reporter-destination="$report/real-server.xml" tests/real-server.acceptance.ts
) &
tests=$!
embedding_port=""
read -r -t "$tests_start_deadline_s" -u 4 embedding_port || true
if [[ ! $embedding_port =~ ^[0-9]+$ ]]; then
  printf 'run-real.sh: the cases did not report the embedding endpoint'"'"'s port within %s s\n' "$tests_start_deadline_s" >&2
  exit 1
fi

port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
"$pilot" init "$state" --listen "127.0.0.1:$port" "${pilot_init[@]}" >"$work/init.log"
"$pilot" add-user "$state" alice --name "Alice" >>"$work/init.log"
"$pilot" add-user "$state" bob --name "Bob" >>"$work/init.log"
"$pilot" add-user "$state" carol --name "Carol" >>"$work/init.log"
"$pilot" add-user "$state" operator --admin --name "Operator" >>"$work/init.log"
"$pilot" add-user "$state" ci --agent --name "CI service" >>"$work/init.log"

# Semantic and Hybrid search through the scripted embedding endpoint, on the port the cases' process reported.
install -m 600 /dev/null "$state/embedding-credential"
embedding_block=$(cd "$suite" && node tests/embedding-config.ts "$embedding_port" "$state/embedding-credential")
next_config=$(mktemp "$state/config.json.XXXXXX")
python3 - "$state/config.json" "$embedding_block" >"$next_config" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as source:
    config = json.load(source)
config["retrieval"]["embedding"] = json.loads(sys.argv[2])
json.dump(config, sys.stdout, indent=2, ensure_ascii=False)
PY
mv "$next_config" "$state/config.json"

# A session of its own, so that the run and its PostgreSQL never get the caller's terminal signals. Without job control
# the background command is no group leader, so setsid replaces itself with the run: $! is the run's process id.
setsid "$pilot" run "$state" "${pilot_run[@]}" > >(announce) 2>&1 &
runner=$!
signal=""
read -r -t "$start_deadline_s" -u 3 signal || true
case "$signal" in
  ready) ready=true ;;
  ended)
    wait "$runner" 2>/dev/null || true
    runner=""
    printf 'run-real.sh: the server ended before it was ready; log follows\n' >&2
    tail -n 40 "$work/server.log" >&2
    exit 1
    ;;
  *)
    printf 'run-real.sh: the server was not ready within %s s\n' "$start_deadline_s" >&2
    exit 1
    ;;
esac

status=0
printf 'http://127.0.0.1:%s\n' "$port" >&5
exec 5>&-
wait "$tests" || status=$?
tests=""
python3 "$repository/scripts/junit-gate.py" --counts "$report/counts.json" "$report" || status=1
exit "$status"
