#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${BABOON:?use the backend development shell (Baboon 0.0.200)}"
echo "1d0debf771b8a22334e68cf7e6f99d55443f2451279eae3713ad1b155a96cfc4  $BABOON" | sha256sum -c -
opts=(--omit-most-recent-version-suffix-from-paths --omit-most-recent-version-suffix-from-namespaces --generate-ueba-codecs=false --generate-json-codecs-by-default=true)
"$BABOON" --model-dir models --lockfile models/lock.json --lockfile-enforcement all-versions \
  :scala --output generated/scala --runtime without "${opts[@]}" \
  :typescript --output generated/typescript --ts-import-suffix .js "${opts[@]}"
