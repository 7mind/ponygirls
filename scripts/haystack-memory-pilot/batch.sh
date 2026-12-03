#!/usr/bin/env bash
# Runs a plan of sessions on an owned PostgreSQL cluster that lives exactly as long as the batch.
# Usage: batch.sh RUNTIME.json CONDITIONS_DIR OUTPUT_DIR LABEL MODEL THINKING CONCURRENCY PLAN.json [TIMEOUT_SECONDS]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
runtime=${1:?RUNTIME.json}
fixture_tools=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["fixtureTools"])' "$runtime")
timeout=${9:-28800}
exec "$fixture_tools/bin/with-service-postgres" "--child-timeout-seconds=$timeout" python3 "$here/run.py" "${@:1:8}"
