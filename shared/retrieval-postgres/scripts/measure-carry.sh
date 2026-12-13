#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
: "${POSTGRES_HOME:?use pinned nix develop .#chronicle}"
umask 077
base=$(mktemp -d "${TMPDIR:-/tmp}/retrieval-carry.XXXXXX")
trap '"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >/dev/null 2>&1 || true; rm -rf "$base"' EXIT
port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
python3 -c 'import secrets; print(secrets.token_hex(32))' > "$base/password"
"$POSTGRES_HOME/bin/initdb" -D "$base/data" -U postgres -A scram-sha-256 --pwfile="$base/password" --no-locale --encoding=UTF8 > "$base/init.log"
"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$base/server.log" -o "-h 127.0.0.1 -p $port -k $base -c fsync=on -c synchronous_commit=on" -w start
export CHRONICLE_TEST_JDBC="jdbc:postgresql://127.0.0.1:$port/postgres"
export MANIFEST_CARRY_PASSWORD_FILE="$base/password"
"$POSTGRES_HOME/bin/postgres" --version
java --version
bash scripts/backend-sbt.sh 'set retrievalPostgres / Test / run / javaOptions += "-Xmx2g"' \
  'retrievalPostgres/Test/runMain ponygirls.retrieval.postgres.ManifestCarryMeasurement'
