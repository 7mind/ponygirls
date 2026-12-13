#!/usr/bin/env bash
# Nix's lane provides the policy-owned fixture. For the developer runner only, own a fresh cluster here.
set -euo pipefail
if [[ -n ${PONYGIRLS_OWNED_FIXTURE_ROOT:-} ]]; then exec "$@"; fi
: "${POSTGRES_HOME:?use the pinned nix develop .#chronicle shell}"
base=$(mktemp -d "${TMPDIR:-/tmp}/manure-transfer-pg.XXXXXXXX")
cleanup() {
  "$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >/dev/null 2>&1 || true
  rm -rf "$base"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
port=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
printf '%s\n' manure-transfer-fixture > "$base/password"
chmod 600 "$base/password"
"$POSTGRES_HOME/bin/initdb" -D "$base/data" -U postgres -A scram-sha-256 --pwfile="$base/password" --no-locale --encoding=UTF8 > "$base/init.log"
"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$base/server.log" -o "-h 127.0.0.1 -p $port -k $base -c fsync=off -c synchronous_commit=off -c full_page_writes=off -c scram_iterations=1" -w start >/dev/null
export MANURE_TEST_JDBC_URL="jdbc:postgresql://127.0.0.1:$port/postgres" MANURE_TEST_JDBC_USER=postgres
export MANURE_TEST_JDBC_PASSWORD_FILE="$base/password" MANURE_TEST_ALLOW_CREATEDB=1
"$@"
