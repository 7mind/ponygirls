#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${BABOON:?set BABOON to the pinned 0.0.202 executable}"
echo 'd0c1d10441d3e6d0adcf6967d720dfad8956ef627c26d4998b28d7c91f56830c  '"$BABOON" | sha256sum -c -
"$BABOON" --model-dir models --lockfile models/lock.json \
 :scala --output generated/scala --omit-most-recent-version-suffix-from-paths --omit-most-recent-version-suffix-from-namespaces --generate-ueba-codecs=true --generate-ueba-codecs-by-default=true --generate-json-codecs-by-default=true \
 :typescript --output generated/typescript --omit-most-recent-version-suffix-from-paths --omit-most-recent-version-suffix-from-namespaces --generate-ueba-codecs=true --generate-ueba-codecs-by-default=true --generate-json-codecs-by-default=true --ts-import-suffix .js
python3 ../shared/baboon-runtime/prepare-ueba.py generated
python3 scripts/generate-python.py
