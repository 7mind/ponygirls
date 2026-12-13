#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
: "${POSTGRES_HOME:?use pinned nix develop .#chronicle}"
umask 077
mkdir -p shared/retrieval-postgres/target
base=$(mktemp -d "$PWD/shared/retrieval-postgres/target/retrieval-bound.XXXXXX")
trap '"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >/dev/null 2>&1 || true; rm -rf "$base"' EXIT
port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
python3 -c 'import secrets; print(secrets.token_hex(32))' > "$base/password"
"$POSTGRES_HOME/bin/initdb" -D "$base/data" -U postgres -A scram-sha-256 --pwfile="$base/password" --no-locale --encoding=UTF8 > "$base/init.log"
"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$base/server.log" -o "-h 127.0.0.1 -p $port -k '' -c fsync=on -c synchronous_commit=on -c full_page_writes=on -c statement_timeout=60s -c temp_file_limit=2GB" -w start || { tail -30 "$base/server.log"; exit 1; }
"$POSTGRES_HOME/bin/postgres" --version
java --version
export MANIFEST_BOUND_RUN_DIR="$base"
export CHRONICLE_TEST_JDBC="jdbc:postgresql://127.0.0.1:$port/postgres"
timeout 90m bash scripts/backend-sbt.sh 'set retrievalPostgres / Test / run / javaOptions += "-Xmx2g"' \
  'retrievalPostgres/Test/runMain ponygirls.retrieval.postgres.ManifestPieceBoundMeasurement' || { tail -30 "$base/server.log"; exit 1; }
