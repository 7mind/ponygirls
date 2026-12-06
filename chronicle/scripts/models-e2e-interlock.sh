#!/usr/bin/env bash
# The interlock of chronicle/scripts/models-e2e.mjs, which opens only a database that the fixture wrapper owns. Given a
# fixture root with the wrapper's marker, a descriptor whose password file is outside that root and whose URL is of a
# port of 127.0.0.1 where nothing listens, and in the place of the server a stand-in that records that it was run, the
# script exits non-zero with the interlock's message and has run nothing. The Nix check runs this once, before the
# wrapper's run (nix/tests/chronicle-models-e2e.nix); the dashboard and the browsers' path are the caller's, as for the
# script itself (CHRONICLE_WEB_ROOT, PLAYWRIGHT_BROWSERS_PATH).
#   models-e2e-interlock.sh <the script> <log>
set -euo pipefail
entry=$1 log=$2
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
mkdir "$scratch/root" "$scratch/outside"
printf 'ponygirls-owned-test-v1\n' > "$scratch/root/.owned-test-only"
: > "$scratch/outside/password"
printf '#!/bin/sh\n: > "%s"\nexit 1\n' "$scratch/server-ran" > "$scratch/server"
chmod +x "$scratch/server"
status=0
CHRONICLE_SERVER="$scratch/server" PONYGIRLS_OWNED_FIXTURE_ROOT="$scratch/root" \
  PONYGIRLS_TEST_DATABASE_CHRONICLE="{\"jdbcUrl\":\"jdbc:postgresql://127.0.0.1:9/unowned\",\"user\":\"unowned\",\"passwordFile\":\"$scratch/outside/password\",\"limits\":{}}" \
  node "$entry" > "$log" 2>&1 || status=$?
cat "$log"
if [[ -e "$scratch/server-ran" ]]; then echo "interlock: the script ran its server on a database that is not the wrapper's own" >&2; exit 1; fi
if (( status == 0 )); then echo "interlock: the script did not refuse" >&2; exit 1; fi
if ! grep -qF "the descriptor's password file is not inside the owned fixture root" "$log"; then echo "interlock: the script ended for another reason than the interlock's" >&2; exit 1; fi
echo "ok - the interlock: a database that is not the wrapper's own is refused, and the server was not run"
