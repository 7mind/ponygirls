#!/usr/bin/env bash
set -euo pipefail
dir=$(dirname -- "$0")
exec bash "$dir/test-transfer-pair.sh" clickhouse "$@"
