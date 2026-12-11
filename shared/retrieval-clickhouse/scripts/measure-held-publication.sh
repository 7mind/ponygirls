#!/usr/bin/env bash
# Measure the fixed E13 restore/readback workload on a disposable, owned ClickHouse server.
set -euo pipefail
cd "$(dirname "$0")/../../.."
if (( $# != 0 )); then echo 'Usage: bash shared/retrieval-clickhouse/scripts/measure-held-publication.sh' >&2; exit 2; fi
: "${CLICKHOUSE_BIN:?use the pinned shell (nix develop .#chronicle)}"
exec python3 nix/tests/with-owned-clickhouse.py bash scripts/backend-sbt.sh \
  'retrievalClickhouse/Test/runMain ponygirls.retrieval.clickhouse.MeasureHeldPublication'
