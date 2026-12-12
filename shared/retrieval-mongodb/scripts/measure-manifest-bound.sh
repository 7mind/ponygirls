#!/usr/bin/env bash
# Opt-in; run through bash in nix develop .#chronicle. No service database is accepted.
set -euo pipefail
cd "$(dirname "$0")/../../.."
case "$#:${1:-}" in
  0:|1:members-768) ;;
  *) echo 'Usage: shared/retrieval-mongodb/scripts/measure-manifest-bound.sh [members-768]' >&2; exit 2 ;;
esac
: "${MONGODB_BIN:?use the pinned shell (nix develop .#chronicle)}"
mkdir -p shared/retrieval-mongodb/target/validation-runs
report=$(mktemp -d "$PWD/shared/retrieval-mongodb/target/validation-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
echo "MongoDB manifest bound measurement: $report"
python3 nix/tests/with-owned-mongodb.py --child-timeout-seconds=14400 --data-root="$report" \
  bash scripts/backend-sbt.sh "retrievalMongodb/Test/runMain ponygirls.retrieval.mongodb.MongoManifestBoundMeasurement${1:+ $1}" \
  2>&1 | tee "$report/run.log"
