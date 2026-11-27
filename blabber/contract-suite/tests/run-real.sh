#!/usr/bin/env bash
# The client contract suite with its own HTTP clients against a real blabber server: a throwaway instance made by
# blabber/scripts/pilot-server.sh in a temporary directory (loopback, a free port; alice, bob and carol of type human,
# operator as administrator, ci of type agent; the people with a login and a password), torn down at the end. The suite
# registers the cases that need no controlled clock, no view of waiting pulls and no head setting, browser sessions
# included (tests/real-server.acceptance.ts). On demand, not part of the flake check:
#   nix develop .#backend --command bash blabber/contract-suite/tests/run-real.sh
# Waits for the server's own readiness line, not on a timer; on every way out ends the one process it started, by its id
# (TERM, then KILL after a bounded wait). Fails on any failure, error or skip and on an empty run (scripts/junit-gate.py),
# and when a process of the instance outlives the teardown (reported, never signalled). Prints paths, never a token.
set -euo pipefail
suite=$(cd "$(dirname "$0")/.." && pwd -P)
repository=$(cd "$suite/../.." && pwd -P)
: "${POSTGRES_HOME:?run inside nix develop .#backend}"
for tool in java node python3 nix setsid; do
  command -v "$tool" >/dev/null || { printf 'run-real.sh: %s not found on PATH; run inside nix develop .#backend\n' "$tool" >&2; exit 1; }
done
pilot="$repository/blabber/scripts/pilot-server.sh"
# Seconds for the first start, which may build the server jar.
start_deadline_s=900

# The suite imports the compiled generated codecs through its node_modules: a directory that has them is used as it is,
# otherwise the package build is linked there (git-ignored).
if [[ ! -e "$suite/node_modules/@ponygirls/blabber-api/package.json" ]]; then
  if [[ -e "$suite/node_modules" && ! -L "$suite/node_modules" ]]; then
    printf 'run-real.sh: %s has no @ponygirls/blabber-api and is not a link to a package build\n' "$suite/node_modules" >&2
    exit 1
  fi
  package=$(nix build "$repository#ponygirls-pi-extensions" --no-link --print-out-paths)
  ln -sfn "$package/node_modules" "$suite/node_modules"
fi

report=$(mktemp -d "${TMPDIR:-/tmp}/blabber-suite-real-report.XXXXXX")
work=$(mktemp -d "${TMPDIR:-/tmp}/blabber-suite-real.XXXXXX")
state="$work/state"
# Seconds the run may take to end after TERM before it is killed.
grace_s=30
runner=""
postmaster=""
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
teardown() {
  local status=$?
  if [[ -n "$runner" ]]; then
    # Only the process this script started, by its id: TERM, a bounded wait for its output to end, then KILL.
    kill -TERM "$runner" 2>/dev/null || true
    if ! await_signal "$grace_s" closed; then
      printf 'run-real.sh: the server run did not end within %s s of TERM (pid %s); killing it\n' "$grace_s" "$runner" >&2
      kill -KILL "$runner" 2>/dev/null || true
      status=1
    fi
    wait "$runner" 2>/dev/null || true
  fi
  [[ -f "$work/server.log" ]] && cp "$work/server.log" "$report/server.log"
  # pilot-server.sh run stops the PostgreSQL it launched. One that outlives the run is not this script's to signal: it is
  # reported, and its state directory kept.
  if [[ -n "$postmaster" ]] && kill -0 "$postmaster" 2>/dev/null; then
    printf 'run-real.sh: the PostgreSQL of the instance outlived its run (pid %s); state kept in %s\n' "$postmaster" "$work" >&2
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

port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
"$pilot" init "$state" --listen "127.0.0.1:$port" >"$work/init.log"
"$pilot" add-user "$state" alice --name "Alice" >>"$work/init.log"
"$pilot" add-user "$state" bob --name "Bob" >>"$work/init.log"
"$pilot" add-user "$state" carol --name "Carol" >>"$work/init.log"
"$pilot" add-user "$state" operator --admin --name "Operator" >>"$work/init.log"
"$pilot" add-user "$state" ci --agent --name "CI service" >>"$work/init.log"

# A session of its own, so that the run and its PostgreSQL never get the caller's terminal signals. Without job control
# the background command is no group leader, so setsid replaces itself with the run: $! is the run's process id.
setsid "$pilot" run "$state" > >(announce) 2>&1 &
runner=$!
signal=""
read -r -t "$start_deadline_s" -u 3 signal || true
case "$signal" in
  ready) ;;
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
postmaster=$(sed -n '1p' "$state/pgdata/postmaster.pid")

status=0
(
  cd "$suite"
  BLABBER_REAL_URL="http://127.0.0.1:$port" \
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
    timeout --signal=TERM --kill-after=10s 300s node --test --test-concurrency=1 --test-timeout=60000 \
    --test-reporter=spec --test-reporter-destination=stdout \
    --test-reporter=junit --test-reporter-destination="$report/real-server.xml" tests/real-server.acceptance.ts
) || status=$?
python3 "$repository/scripts/junit-gate.py" --counts "$report/counts.json" "$report" || status=1
exit "$status"
