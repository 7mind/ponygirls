#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
./scripts/build.sh
(cd tsnet && CGO_ENABLED=0 go test -mod=readonly -tags ts_omit_logtail ./...)
chronicle-sbt 'set Test / unmanagedSourceDirectories += baseDirectory.value / "integration"' Test/testFull
(cd web && npm test)
node --test integration/live.mjs integration/client.mjs
node web/tests/browser.mjs
env -i PATH="$PATH" PG_BIN="$PG_BIN" PI_OFFLINE=1 PI_TELEMETRY=0 PI_MONOREPO_ROOT="$PI_MONOREPO_ROOT" \
  PI_REINS_EXTENSIONS="$PI_REINS_EXTENSIONS" PLAYWRIGHT_BROWSERS_PATH="$PLAYWRIGHT_BROWSERS_PATH" \
  node integration/pi.mjs
