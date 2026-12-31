#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${BABOON:?use the backend development shell (Baboon 0.0.202)}"
echo "d0c1d10441d3e6d0adcf6967d720dfad8956ef627c26d4998b28d7c91f56830c  $BABOON" | sha256sum -c -
opts=(--omit-most-recent-version-suffix-from-paths --omit-most-recent-version-suffix-from-namespaces --generate-ueba-codecs=true --generate-ueba-codecs-by-default=true --generate-json-codecs-by-default=true)
"$BABOON" --model-dir models --lockfile models/lock.json --lockfile-enforcement all-versions \
  :scala --output generated/scala --runtime without "${opts[@]}" \
  :typescript --output generated/typescript --ts-import-suffix .js "${opts[@]}"
python3 ../shared/baboon-runtime/prepare-ueba.py generated
"$BABOON" --model-dir models :scheme --domain=reins.api --version=0.1.0 |
  python3 scripts/gateway-ueba.py | gofmt > tsnet/gateway_generated.go
