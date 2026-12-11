#!/usr/bin/env bash
# Matched read-only abort/commit/snapshot measurement, with an abort/abort control, on owned replica sets.
set -euo pipefail
cd "$(dirname "$0")/../../.."
if (( $# != 0 )); then echo 'Usage: shared/mongodb-runtime/scripts/measure-read-commit.sh' >&2; exit 2; fi
: "${MONGODB_BIN:?use the pinned shell (nix develop .#chronicle)}"
for members in 1 3; do
  fixture=()
  if (( members == 3 )); then fixture=(--three-members); fi
  python3 nix/tests/with-owned-mongodb.py --child-timeout-seconds=1800 "${fixture[@]}" \
    bash scripts/backend-sbt.sh "mongodbRuntime/Test/runMain ponygirls.mongodb.MongoReadCommitMeasurement $members"
done
