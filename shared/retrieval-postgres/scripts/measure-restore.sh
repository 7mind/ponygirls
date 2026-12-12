#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
: "${POSTGRES_HOME:?use pinned nix develop .#chronicle}"
umask 077
mkdir -p shared/retrieval-postgres/target
base=$(mktemp -d "$PWD/shared/retrieval-postgres/target/retrieval-restore.XXXXXX")
trap '"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -m immediate -w stop >/dev/null 2>&1 || true; rm -rf "$base"' EXIT
port=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')
"$POSTGRES_HOME/bin/initdb" -D "$base/data" -U postgres -A trust --no-locale --encoding=UTF8 > "$base/init.log"
"$POSTGRES_HOME/bin/pg_ctl" -D "$base/data" -l "$base/server.log" -o "-h 127.0.0.1 -p $port -k '' -c fsync=on -c synchronous_commit=on" -w start
export CHRONICLE_TEST_JDBC="jdbc:postgresql://127.0.0.1:$port/postgres"
"$POSTGRES_HOME/bin/postgres" --version
uptime
bash scripts/backend-sbt.sh 'set retrievalPostgres / Test / run / javaOptions += "-Xmx2g"' \
  'retrievalPostgres/Test/runMain ponygirls.retrieval.postgres.ManifestRestoreMeasurement'
uptime
