#!/usr/bin/env bash
# The shared client contract suite (blabber/contract-suite) with the extension's HTTP client as the session client,
# against a real blabber server: a throwaway instance made by blabber/scripts/pilot-server.sh in a temporary directory
# (loopback, a free port; alice, bob and carol of type human, operator as administrator, ci of type agent), torn down
# at the end. The run signs nobody in, so the suite registers the cases that need no browser session, no controlled
# clock, no view of waiting pulls and no head setting, search included (the configuration pilot-server.sh writes has the
# indexing and retrieval blocks, lexical only); one case of the extension runs the tool's search action. On demand, not
# part of the flake check:
#   nix develop .#backend --command bash nix/pkg/pi-extensions/ponygirls-blabber/tests/run-real.sh
# Fails on any failure, error or skip and on an empty run (scripts/junit-gate.py), and when a process of the
# instance outlives the teardown. Prints paths, never a token.
set -euo pipefail
extension=$(cd "$(dirname "$0")/.." && pwd -P)
repository=$(cd "$extension/../../../.." && pwd -P)
: "${POSTGRES_HOME:?run inside nix develop .#backend}"
for tool in java node python3 nix setsid; do
  command -v "$tool" >/dev/null || { printf 'run-real.sh: %s not found on PATH; run inside nix develop .#backend\n' "$tool" >&2; exit 1; }
done
pilot="$repository/blabber/scripts/pilot-server.sh"
# Seconds for the first start, which may build the server jar.
start_deadline_s=900

# The extension and the suite import the compiled generated codecs through a node_modules above them, which only the
# packaged tree has: link this checkout's build there, as ./pi-test does (git-ignored).
package=$(nix build "$repository#ponygirls-pi-extensions" --no-link --print-out-paths)
for modules in "$extension/../node_modules" "$repository/blabber/contract-suite/node_modules"; do
  if [[ -e "$modules" && ! -L "$modules" ]]; then
    printf 'run-real.sh: %s is not a link to a package build; remove it\n' "$modules" >&2
    exit 1
  fi
  ln -sfn "$package/node_modules" "$modules"
done

report=$(mktemp -d "${TMPDIR:-/tmp}/blabber-real-report.XXXXXX")
work=$(mktemp -d "${TMPDIR:-/tmp}/blabber-real.XXXXXX")
state="$work/state"
runner=""
postmaster=""
teardown() {
  local status=$?
  if [[ -n "$runner" ]]; then
    kill -TERM "$runner" 2>/dev/null || true
    wait "$runner" 2>/dev/null || true
  fi
  [[ -f "$work/server.log" ]] && cp "$work/server.log" "$report/server.log"
  # pilot-server.sh run stops the PostgreSQL it launched; anything still running is a leak, stopped here and failed.
  if [[ -n "$postmaster" ]] && kill -0 "$postmaster" 2>/dev/null; then
    printf 'run-real.sh: the PostgreSQL of the instance outlived its run (pid %s); stopping it\n' "$postmaster" >&2
    "$POSTGRES_HOME/bin/pg_ctl" -D "$state/pgdata" -m immediate -w stop >/dev/null 2>&1 || true
    status=1
  fi
  if [[ -n "$runner" ]] && kill -0 "$runner" 2>/dev/null; then
    printf 'run-real.sh: the server run outlived TERM (pid %s)\n' "$runner" >&2
    kill -KILL "$runner" 2>/dev/null || true
    status=1
  fi
  rm -rf "$work"
  printf 'Real-server contract report: %s\n' "$report"
  exit "$status"
}
trap teardown EXIT

port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
"$pilot" init "$state" --listen "127.0.0.1:$port" >"$work/init.log"
"$pilot" add-user "$state" alice --name "Alice" >>"$work/init.log"
"$pilot" add-user "$state" bob --name "Bob" >>"$work/init.log"
"$pilot" add-user "$state" carol --name "Carol" >>"$work/init.log"
"$pilot" add-user "$state" operator --admin --name "Operator" >>"$work/init.log"
"$pilot" add-user "$state" ci --agent --name "CI service" >>"$work/init.log"

# A session of its own, so that the run and its PostgreSQL never get the caller's terminal signals.
setsid "$pilot" run "$state" >"$work/server.log" 2>&1 &
runner=$!
waited=0
until grep -q '^blabber: ready$' "$work/server.log"; do
  if ! kill -0 "$runner" 2>/dev/null; then
    wait "$runner" 2>/dev/null || true
    runner=""
    printf 'run-real.sh: the server ended before it was ready; log follows\n' >&2
    tail -n 40 "$work/server.log" >&2
    exit 1
  fi
  ((waited < start_deadline_s * 2)) || { printf 'run-real.sh: the server was not ready within %s s\n' "$start_deadline_s" >&2; exit 1; }
  sleep 0.5
  waited=$((waited + 1))
done
postmaster=$(sed -n '1p' "$state/pgdata/postmaster.pid")

status=0
(
  cd "$extension"
  BLABBER_REAL_URL="http://127.0.0.1:$port" \
    BLABBER_REAL_TOKEN_FILE_FIRST="$state/tokens/alice.token" \
    BLABBER_REAL_TOKEN_FILE_SECOND="$state/tokens/bob.token" \
    BLABBER_REAL_TOKEN_FILE_THIRD="$state/tokens/carol.token" \
    BLABBER_REAL_TOKEN_FILE_ADMINISTRATOR="$state/tokens/operator.token" \
    BLABBER_REAL_TOKEN_FILE_SERVICE="$state/tokens/ci.token" \
    NO_COLOR=1 \
    timeout --signal=TERM --kill-after=10s 300s node --test --test-concurrency=1 --test-timeout=60000 \
    --test-reporter=spec --test-reporter-destination=stdout \
    --test-reporter=junit --test-reporter-destination="$report/real-server.xml" tests/real-server.acceptance.ts
) || status=$?
python3 "$repository/scripts/junit-gate.py" --counts "$report/counts.json" "$report" || status=1
exit "$status"
