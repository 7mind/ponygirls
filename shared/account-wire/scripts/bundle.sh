#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# TypeScript and esbuild from the lockfiles in chronicle/{web,tests}.
TSC=${TSC:-../../chronicle/web/node_modules/.bin/tsc}
ESBUILD=${ESBUILD:-../../chronicle/tests/node_modules/.bin/esbuild}
"$TSC" --target ES2022 --module ES2022 --moduleResolution Bundler --strict --skipLibCheck --noEmit account-ueba.ts
[[ $("$ESBUILD" --version) == 0.28.2 ]]
"$ESBUILD" account-ueba.ts --bundle --platform=browser --target=es2022 --format=esm --minify \
  --banner:js='// Generated from shared/account-wire/account-ueba.ts by shared/account-wire/scripts/bundle.sh.' \
  --outfile=../account-web/account-ueba.js
