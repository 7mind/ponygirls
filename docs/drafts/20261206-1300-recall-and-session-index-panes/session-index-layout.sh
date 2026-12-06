#!/usr/bin/env bash
# Lays the session index extension of this checkout out as its flake check does, so that plain Node resolves what
# it imports (the shared packages, the SDK of Pi): for the trial's measure and for running its tests by hand.
#
#   session-index-layout.sh DIRECTORY     # DIRECTORY is made anew; its ponygirls-session-index is a copy
set -euo pipefail
dir=${1:?usage: session-index-layout.sh DIRECTORY}
repo=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
mapfile -t built < <(cd "$repo" && nix build --no-link --print-out-paths \
  .#ponygirls-pi-search .#ponygirls-pi-settings .#ponygirls-pi-ui .#ponygirls-pi-extensions .#pi-coding-agent)
search=${built[0]} settings=${built[1]} ui=${built[2]} bundle=${built[3]} sdk=${built[4]}/lib/node_modules/pi-monorepo
extensions=$repo/nix/pkg/pi-extensions
rm -rf "$dir"
mkdir -p "$dir"
cd "$dir"
cp -r "$extensions/ponygirls-session-index" ponygirls-session-index
mkdir -p ponygirls-inbox/src ponygirls-historian/src ponygirls-recall
cp -r "$extensions/ponygirls-recall/src" ponygirls-recall/src
cp "$extensions/ponygirls-inbox/src/project.ts" ponygirls-inbox/src/project.ts
for source in evidence model validation chronicle-model; do
  cp "$extensions/ponygirls-historian/src/$source.ts" "ponygirls-historian/src/$source.ts"
done
mkdir -p node_modules/@ponygirls node_modules/@earendil-works ponygirls-session-index/node_modules
ln -s "$search" node_modules/@ponygirls/pi-search
ln -s "$bundle/node_modules/@ponygirls/chronicle-privacy" node_modules/@ponygirls/chronicle-privacy
ln -s "$settings" node_modules/@ponygirls/pi-settings
ln -s "$ui" node_modules/@ponygirls/pi-ui
ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
for package in pi-ai pi-agent-core pi-tui; do
  ln -s "$sdk/node_modules/@earendil-works/$package" "node_modules/@earendil-works/$package"
done
ln -s "$sdk/node_modules/typebox" node_modules/typebox
ln -s "$sdk/node_modules/@types" ponygirls-session-index/node_modules/@types
