#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${BABOON:?use nix develop .#backend from the repository root}"
echo 'd0c1d10441d3e6d0adcf6967d720dfad8956ef627c26d4998b28d7c91f56830c  '"$BABOON" | sha256sum -c -
"$BABOON" --model-dir models --lockfile models/lock.json \
 :scala --output generated/scala --runtime without --omit-most-recent-version-suffix-from-paths --omit-most-recent-version-suffix-from-namespaces --generate-ueba-codecs=true --generate-ueba-codecs-by-default=true --generate-json-codecs-by-default=true \
 :typescript --output generated/typescript --omit-most-recent-version-suffix-from-paths --omit-most-recent-version-suffix-from-namespaces --generate-ueba-codecs=true --generate-ueba-codecs-by-default=true --generate-json-codecs-by-default=true --ts-import-suffix .js \
 :openapi --output generated/schema-input
python3 ../shared/baboon-runtime/prepare-ueba.py generated
web/node_modules/.bin/tsc -p scripts/tsconfig.schemas.json
node web/.cache/schema-builder/scripts/schema-generate.js generated/schema-input/ontology_api/v0_1_0/openapi.json models/ontology.baboon generated/wire generated/typescript/GeneratedWirePlan.ts d0c1d10441d3e6d0adcf6967d720dfad8956ef627c26d4998b28d7c91f56830c
