#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p target
(
  cd tsnet
  CGO_ENABLED=0 go build -mod=readonly -tags ts_omit_logtail -trimpath -o ../target/reins-tsnet .
)
(
  cd web
  npm ci --no-audit --no-fund
  npm run build
  test -s dist/reins-web/index.html
)
chronicle-sbt stageServer
