#!/usr/bin/env bash
# Lifecycle tests for the yolo clipboard broker (defects:D262, tasks:T1795):
# parent-death registration, readiness, and cleanup races.
# Usage: bash clipboard-proxy-lifecycle-test.sh /path/to/yolo-clipboard-proxy
set -u
# A broker that dies before draining its gate bytes must not SIGPIPE the
# suite itself; the write fails and the assertion layer reports instead.
trap '' PIPE

PROXY="${1:?usage: clipboard-proxy-lifecycle-test.sh /path/to/yolo-clipboard-proxy}"
if [[ ! -x "$PROXY" ]]; then
  echo "FAIL: proxy not executable: $PROXY" >&2
  exit 1
fi

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" >/dev/null 2>&1 && pwd)"

FAILURES=0
TESTS_RUN=0
WORKDIR="$(mktemp -d "${TMPDIR:-/tmp}/cq-clip-life.XXXXXX")"
_bash_path="$(command -v bash)"
_python_path="$(command -v python3)"

# Background helpers (launchers, yolo runs, a dummy socket) run under holders,
# as in clipboard-proxy-test.sh. A holder is a coprocess started with job
# control, so it leads a new process group; it starts its helper in that group
# and lives until the helper is ended, so the group is never empty and its id
# cannot pass to another process meanwhile. It reads its coprocess input, whose
# writing end bash gives only to this shell (close-on-exec, closed in subshells
# other than command substitutions). A line names a signal the holder sends to
# its helper while the helper is its unreaped child (through a pidfd); the
# holder reports the helper's exit as "exited STATUS" on its output. At end of
# file -- end_helper, cleanup, or this shell dying in any way -- the holder ends
# its own group: TERM, a bounded wait for the helper, then KILL. The suite
# signals no recorded process or group id and selects no process by name.
HELPER_TERM_GRACE_SECONDS=2
declare -A HELPER_IN_FD=()
declare -A HELPER_OUT_FD=()
declare -A HELPER_HOLDER_PID=()

# Several holders run at once; bash keeps several coprocesses from 5.3 on.
if (( BASH_VERSINFO[0] < 5 || (BASH_VERSINFO[0] == 5 && BASH_VERSINFO[1] < 3) )); then
  echo "FAIL: this suite needs bash >= 5.3, running $BASH_VERSION" >&2
  exit 1
fi

# The holder: argv = grace seconds, CMD...; fd 0/1 = coprocess input/output,
# fd 3/4 = the caller's stdin/stdout, which CMD gets.
HOLDER_PY="$(cat <<'PY'
import os
import select
import signal
import subprocess
import sys

grace, cmd = float(sys.argv[1]), sys.argv[2:]
if os.getpgrp() != os.getpid():
    sys.exit("holder: not the leader of its process group")
signals = {"TERM": signal.SIGTERM, "KILL": signal.SIGKILL}
# CMD starts as an asynchronous bash command would: SIGINT and SIGQUIT
# ignored, SIGPIPE as inherited from the suite, everything else default.
signal.signal(signal.SIGINT, signal.SIG_IGN)
signal.signal(signal.SIGQUIT, signal.SIG_IGN)
signal.signal(signal.SIGXFSZ, signal.SIG_DFL)
signal.signal(signal.SIGTERM, lambda signum, frame: None)
helper = subprocess.Popen(cmd, stdin=3, stdout=4, close_fds=True, restore_signals=False)
pidfd = os.pidfd_open(helper.pid)
exited = False
pending = b""


def report(line):
    try:
        os.write(1, line.encode())
    except OSError:
        pass


while True:
    ready, _, _ = select.select([0] if exited else [0, pidfd], [], [])
    if not exited and pidfd in ready:
        status = helper.wait()
        exited = True
        report(f"exited {128 - status if status < 0 else status}\n")
    if 0 in ready:
        data = os.read(0, 4096)
        if not data:
            break
        pending += data
        while b"\n" in pending:
            line, pending = pending.split(b"\n", 1)
            if line.decode() not in signals:
                sys.exit(f"holder: unknown request {line!r}")
            if not exited:
                signal.pidfd_send_signal(pidfd, signals[line.decode()])
os.kill(0, signal.SIGTERM)
if not exited:
    select.select([pidfd], [], [], grace)
os.kill(0, signal.SIGKILL)
PY
)"

# start_helper NAME CMD...: run CMD in the background under a holder.
start_helper() {
  local name="$1"
  shift
  set -m
  { coproc HOLDER { exec "$_python_path" -c "$HOLDER_PY" "$HELPER_TERM_GRACE_SECONDS" "$@"; }; } 3<&0 4>&1
  set +m
  HELPER_IN_FD[$name]=${HOLDER[1]}
  HELPER_OUT_FD[$name]=${HOLDER[0]}
  HELPER_HOLDER_PID[$name]=$HOLDER_PID
}

# signal_helper NAME SIGNAL: the holder sends SIGNAL (TERM or KILL) to its helper.
signal_helper() {
  printf '%s\n' "$2" >&"${HELPER_IN_FD[$1]}"
}

# await_helper NAME: wait until the helper has exited and been reaped; its exit
# status (128+N for signal N) is set in HELPER_STATUS.
await_helper() {
  local line
  if ! read -r line <&"${HELPER_OUT_FD[$1]}" || [[ "$line" != "exited "* ]]; then
    echo "FAIL: the holder of $1 ended without reporting its helper's exit" >&2
    exit 1
  fi
  HELPER_STATUS="${line#exited }"
}

# end_helper NAME: close the holder's input and reap the holder, which has ended
# its group by then.
end_helper() {
  local name="$1" fd="${HELPER_IN_FD[$1]}"
  exec {fd}>&-
  wait "${HELPER_HOLDER_PID[$name]}" 2>/dev/null
  unset "HELPER_IN_FD[$name]" "HELPER_OUT_FD[$name]" "HELPER_HOLDER_PID[$name]"
}

# cleanup is not interrupted by a further INT or TERM.
cleanup() {
  local status=$? name
  trap '' INT TERM
  for name in "${!HELPER_IN_FD[@]}"; do
    end_helper "$name"
  done
  rm -rf "$WORKDIR"
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# The broker reports its own process id before it becomes the broker: test
# cases whose subject is the broker's process read it from BROKER_PID_FILE.
BROKER_PID_FILE="$WORKDIR/broker.pid"
REPORTING_PROXY="$WORKDIR/reporting-proxy"
cat > "$REPORTING_PROXY" <<EOF
#!$_bash_path
if [[ "\${1:-}" == broker ]]; then
  echo \$\$ > "$BROKER_PID_FILE"
fi
exec "$PROXY" "\$@"
EOF
chmod +x "$REPORTING_PROXY"

# read_broker_pid: BROKER_PID from the broker's own report.
read_broker_pid() {
  if ! BROKER_PID="$(cat "$BROKER_PID_FILE")" || [[ -z "$BROKER_PID" ]]; then
    echo "FAIL: the broker reported no process id" >&2
    exit 1
  fi
}

fail() {
  echo "FAIL: $*" >&2
  FAILURES=$((FAILURES + 1))
}

assert_ok() {
  local desc="$1" status="$2"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ "$status" -ne 0 ]]; then
    fail "$desc -- exit $status"
  fi
}

assert_fail() {
  local desc="$1" status="$2"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ "$status" -eq 0 ]]; then
    fail "$desc -- expected non-zero exit"
  fi
}

assert_absent() {
  local desc="$1" path="$2"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ -e "$path" ]]; then
    fail "$desc ($path exists)"
  fi
}

assert_present() {
  local desc="$1" path="$2"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ ! -e "$path" ]]; then
    fail "$desc ($path missing)"
  fi
}

assert_no_process() {
  local desc="$1" pid="$2"
  TESTS_RUN=$((TESTS_RUN + 1))
  if kill -0 "$pid" 2>/dev/null; then
    fail "$desc (pid $pid still alive)"
  fi
}

# Wait (bounded, order-driven) for a process to disappear.
wait_gone() {
  local pid="$1"
  for _ in $(seq 1 150); do
    kill -0 "$pid" 2>/dev/null || return 0
    sleep 0.02
  done
  return 1
}

# --- Deterministic stage kills ----------------------------------------------
# The mini-launcher spawns the broker with the sync FIFOs armed, then waits.
# The test holds the fifo ends, reads the stage byte, has the launcher's holder
# SIGKILL it at exactly that stage, then releases the remaining gates.
run_stage_case() {
  local stage="$1"
  local dir="$WORKDIR/case-$stage"
  mkdir -p "$dir"
  mkfifo "$dir/stage" "$dir/gate"
  rm -f "$BROKER_PID_FILE"
  start_helper "launcher-$stage" "$_bash_path" -c '
    YOLO_CLIPBOARD_SYNC_STAGE="$1/stage" YOLO_CLIPBOARD_SYNC_GATE="$1/gate" \
      "$2" broker --listen "$1/launch/sock" --tmux-socket /tmp/x --tmux /bin/true &
    wait' launcher "$dir" "$REPORTING_PROXY"
  # Open the stage reader first: the broker's first stage write unblocks.
  exec {STAGE_FD}<"$dir/stage"
  # Open the gate writer: the broker's first gate read unblocks.
  exec {GATE_FD}>"$dir/gate"
  local seen=""
  while [[ "$seen" != "$stage" ]]; do
    if ! read -r -n 1 -u "$STAGE_FD" seen; then
      break
    fi
    if [[ "$seen" != "$stage" ]]; then
      # Not the target stage: release the broker to the next stage.
      printf 'x' >&"$GATE_FD"
    fi
  done
  signal_helper "launcher-$stage" KILL
  await_helper "launcher-$stage"
  # Release the target stage's gate and any later ones (the broker holds its
  # gate read end open across stages, so extra bytes simply buffer).
  printf 'x' >&"$GATE_FD"
  printf 'x' >&"$GATE_FD"
  read_broker_pid
  wait_gone "$BROKER_PID" || true
  assert_no_process "stage $stage: no broker survives a pre/post-registration parent SIGKILL" "$BROKER_PID"
  assert_absent "stage $stage: no socket survives" "$dir/launch/sock"
  assert_absent "stage $stage: no private launch directory survives" "$dir/launch"
  exec {STAGE_FD}<&-
  exec {GATE_FD}>&-
  # A surviving broker stays in the launcher's group and ends with it.
  end_helper "launcher-$stage"
}

# A: SIGKILL before registration — the post-registration recheck must turn the
# fork/prctl window into a fatal exit before any bind.
run_stage_case A
# B: SIGKILL between registration and the recheck.
run_stage_case B
# C: SIGKILL after registration — pdeathsig delivers; the handler cleans up.
run_stage_case C

# --- Production yolo.sh readiness + cleanup ----------------------------------
# Minimal harness: fake bwrap records argv (and can sleep to hold the
# foreground launch open), fake jq, a live dummy inherited tmux socket.
BIN="$WORKDIR/bin"
mkdir -p "$BIN"

cat > "$BIN/bwrap-record" <<EOF
#!$_bash_path
printf '%s\n' "\$@" > "\${RECORDER_DIR:?}/argv.txt"
EOF
chmod +x "$BIN/bwrap-record"

cat > "$BIN/bwrap-sleep" <<EOF
#!$_bash_path
printf '%s\n' "\$@" > "\${RECORDER_DIR:?}/argv.txt"
exec sleep 300
EOF
chmod +x "$BIN/bwrap-sleep"

cat > "$BIN/jq" <<EOF
#!$_bash_path
cat >/dev/null || true
printf '{}\n'
EOF
chmod +x "$BIN/jq"

# A live dummy socket for the inherited TMUX coordinate.
DUMMY_SOCK="$WORKDIR/dummy-tmux.sock"
start_helper dummy "$_python_path" - "$DUMMY_SOCK" <<'PY'
import socket
import sys
import time

sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
sock.bind(sys.argv[1])
sock.listen()
time.sleep(600)
PY
for _ in $(seq 1 50); do [[ -S "$DUMMY_SOCK" ]] && break; sleep 0.02; done

SANDBOX_SCRIPT="$WORKDIR/llm-sandbox"
# Pure Nix build sandboxes lack /usr/bin/env; rewrite the shebang to the
# absolute bash path (same rule as the proxy test's fake tmux).
sed "1s|^#!/usr/bin/env bash|#!$_bash_path|" "$SCRIPT_DIR/llm-sandbox.sh" > "$SANDBOX_SCRIPT"
chmod +x "$SANDBOX_SCRIPT"

# start_yolo FLAVOR ARGS...: start the production launcher under the holder
# "yolo". The holder's helper execs yolo.sh directly, so the helper IS the
# yolo.sh process and the TERM/KILL its holder sends reach yolo.sh's traps.
# FLAVOR = bwrap-record|bwrap-sleep; the rest are yolo args. The holder, and
# whatever the run leaves in its group, stays until `end_helper yolo`.
start_yolo() {
  local flavor="$1"
  shift
  rm -f "$WORKDIR/recorder/argv.txt" "$BROKER_PID_FILE"
  mkdir -p "$WORKDIR/recorder" "$WORKDIR/home/rt"
  cp "$BIN/$flavor" "$BIN/bwrap"
  chmod +x "$BIN/bwrap"
  start_helper yolo "$_bash_path" -c 'cd "$1" && shift && exec "$@"' in-workdir "$WORKDIR" \
    env -i \
      PATH="$BIN:$PATH" \
      HOME="$WORKDIR/home" \
      RECORDER_DIR="$WORKDIR/recorder" \
      XDG_RUNTIME_DIR="$WORKDIR/home/rt" \
      YOLO_LLM_SANDBOX="$SANDBOX_SCRIPT" \
      YOLO_SANDBOX_ENTRYPOINT="$(command -v true)" \
      YOLO_NIX_LD="$(command -v true)" \
      YOLO_JQ="$BIN/jq" \
      YOLO_TASKSET="$(command -v taskset)" \
      YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" \
      YOLO_CLIPBOARD_PROXY="${YOLO_PROXY_UNDER_TEST:-$REPORTING_PROXY}" \
      YOLO_TMUX="$(command -v true)" \
      TMUX="$DUMMY_SOCK,0,0" \
      bash "$SCRIPT_DIR/yolo.sh" "$@"
}

# run_yolo FLAVOR ARGS...: run the launcher to its end; returns its exit status.
run_yolo() {
  start_yolo "$@"
  await_helper yolo
  return "$HELPER_STATUS"
}

# Fake proxies for readiness states.
cat > "$BIN/fake-proxy-exited" <<EOF
#!$_bash_path
exit 42
EOF
chmod +x "$BIN/fake-proxy-exited"

cat > "$BIN/fake-proxy-stale" <<EOF
#!$_bash_path
# Parse --listen, create a STALE socket file (bound and abandoned), then idle.
listen=""
while [[ \$# -gt 0 ]]; do
  case "\$1" in
    --listen) listen="\$2"; shift 2 ;;
    --tmux-socket|--tmux) shift 2 ;;
    broker) shift ;;
    *) exit 64 ;;
  esac
done
[[ -n "\$listen" ]]
mkdir -p "\$(dirname "\$listen")"
"$_python_path" -c 'import socket,sys; s=socket.socket(socket.AF_UNIX); s.bind(sys.argv[1]); s.close()' "\$listen"
echo \$\$ > "\$WORKDIR/stale.pid"
exec sleep 300
EOF
chmod +x "$BIN/fake-proxy-stale"

# Live broker: readiness succeeds and the sandbox sees the broker coordinate.
run_yolo bwrap-record cmd true
assert_ok "live broker launch succeeds" "$?"
TESTS_RUN=$((TESTS_RUN + 1))
if ! grep -qx 'YOLO_CLIPBOARD_SOCK' "$WORKDIR/recorder/argv.txt"; then
  fail "live broker readiness did not yield a clipboard coordinate"
fi
TESTS_RUN=$((TESTS_RUN + 1))
if awk -v dummy="$DUMMY_SOCK" '/^TMUX$/{getline; if (index($0, dummy)) found=1} END{exit !found}' "$WORKDIR/recorder/argv.txt"; then
  fail "sandbox TMUX value leaked the inherited host socket path"
fi
# The foreground run is over: the broker and its private dir must be gone.
assert_absent "normal launcher exit removed the private launch directory" \
  "$(find "$WORKDIR/home/rt" -maxdepth 1 -name 'yolo-clip.*' -print -quit 2>/dev/null || echo /nonexistent)"
read_broker_pid
if kill -0 "$BROKER_PID" 2>/dev/null; then
  TESTS_RUN=$((TESTS_RUN + 1))
  fail "normal launcher exit left a broker alive"
fi
# A surviving broker stays in the run's group and ends with it.
end_helper yolo

# Exited child: the broker dies before readiness; yolo fails closed (blank
# TMUX, no broker, no dir) but still launches.
YOLO_PROXY_UNDER_TEST="$BIN/fake-proxy-exited" run_yolo bwrap-record cmd true 2> "$WORKDIR/stderr.exited"
assert_ok "exited-child launch still completes (fail-closed clipboard)" "$?"
TESTS_RUN=$((TESTS_RUN + 1))
if ! grep -q "broker exited before becoming ready" "$WORKDIR/stderr.exited"; then
  fail "exited-child readiness state not distinguished in diagnostics"
fi
TESTS_RUN=$((TESTS_RUN + 1))
if ! awk '/^TMUX$/{getline; if ($0 == "") found=1} END{exit !found}' "$WORKDIR/recorder/argv.txt"; then
  fail "exited-child launch did not blank the sandbox TMUX"
fi
assert_absent "exited-child leaves no private launch directory" \
  "$(find "$WORKDIR/home/rt" -maxdepth 1 -name 'yolo-clip.*' -print -quit 2>/dev/null || echo /nonexistent)"
end_helper yolo

# Stale socket: a socket file exists but nothing accepts; readiness times out
# with the stale-socket diagnostic and the wedged child is terminated+reaped.
YOLO_PROXY_UNDER_TEST="$BIN/fake-proxy-stale" run_yolo bwrap-record cmd true 2> "$WORKDIR/stderr.stale"
assert_ok "stale-socket launch still completes (fail-closed clipboard)" "$?"
TESTS_RUN=$((TESTS_RUN + 1))
if ! grep -q "never accepted a connection" "$WORKDIR/stderr.stale"; then
  fail "stale-socket readiness state not distinguished in diagnostics"
fi
if [[ -s "$WORKDIR/stale.pid" ]]; then
  assert_no_process "timeout terminated and reaped the wedged broker" "$(< "$WORKDIR/stale.pid")"
fi
assert_absent "stale-socket timeout leaves no private launch directory" \
  "$(find "$WORKDIR/home/rt" -maxdepth 1 -name 'yolo-clip.*' -print -quit 2>/dev/null || echo /nonexistent)"
end_helper yolo

# Repeated signaled launcher exits (TERM): production traps route through
# cleanup; nothing broker- or filesystem-side survives, across rounds.
for round in 1 2 3; do
  start_yolo bwrap-sleep cmd true
  for _ in $(seq 1 150); do
    [[ -s "$WORKDIR/recorder/argv.txt" ]] && break
    sleep 0.02
  done
  signal_helper yolo TERM
  await_helper yolo
  yolo_status=$HELPER_STATUS
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ $yolo_status -ne 143 ]]; then
    fail "round $round: signaled launcher did not exit 143 (got $yolo_status)"
  fi
  assert_absent "round $round: signaled launcher removed the private launch directory" \
    "$(find "$WORKDIR/home/rt" -maxdepth 1 -name 'yolo-clip.*' -print -quit 2>/dev/null || echo /nonexistent)"
  read_broker_pid
  if kill -0 "$BROKER_PID" 2>/dev/null; then
    TESTS_RUN=$((TESTS_RUN + 1))
    fail "round $round: signaled launcher left a broker alive"
  fi
  # Ends the fake sandbox's sleep and anything else the run left in its group.
  end_helper yolo
done

# Non-clean parent death (SIGKILL) of the production launcher after readiness:
# the broker's own pdeathsig + handler must clean socket and directory.
start_yolo bwrap-sleep cmd true
for _ in $(seq 1 150); do
  [[ -s "$WORKDIR/recorder/argv.txt" ]] && break
  sleep 0.02
done
signal_helper yolo KILL
await_helper yolo
read_broker_pid
wait_gone "$BROKER_PID" || true
TESTS_RUN=$((TESTS_RUN + 1))
if kill -0 "$BROKER_PID" 2>/dev/null; then
  fail "SIGKILLed launcher left a broker alive (pdeathsig did not fire)"
fi
assert_absent "SIGKILLed launcher: broker removed its private launch directory" \
  "$(find "$WORKDIR/home/rt" -maxdepth 1 -name 'yolo-clip.*' -print -quit 2>/dev/null || echo /nonexistent)"
# Ends the fake sandbox's sleep and anything else the run left in its group.
end_helper yolo

# Canary: nothing outside the private launch directory is touched.
mkdir -p "$WORKDIR/home/rt/canary-dir"
printf 'canary' > "$WORKDIR/home/rt/canary-dir/marker"
YOLO_PROXY_UNDER_TEST="$BIN/fake-proxy-exited" run_yolo bwrap-record cmd true >/dev/null 2>&1
assert_present "cleanup removes only the private launch directory" "$WORKDIR/home/rt/canary-dir/marker"
end_helper yolo

if [[ $FAILURES -ne 0 ]]; then
  echo "$FAILURES of $TESTS_RUN clipboard-proxy lifecycle tests failed" >&2
  exit 1
fi
echo "All $TESTS_RUN clipboard-proxy lifecycle tests passed"
