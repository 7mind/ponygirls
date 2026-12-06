#!/usr/bin/env bash
# Starts the three services of the fixture (services.mjs) on an owned, disposable PostgreSQL cluster, as the unit's
# recording script starts one (nix/pkg/pi-extensions/ponygirls-recall/tests/real/record.sh, whose steps these are),
# and keeps them until CONTROL/stop appears or the lifetime ends. Everything it makes is under RUN, a directory of
# $XDG_RUNTIME_DIR, the cluster included; the links through which the extensions' sources resolve their packages are
# in nix/pkg/pi-extensions/node_modules (git-ignored, with the recording script's mark) and are removed at the end.
#   up.sh RUN FIXTURE_PROJECT LIFETIME_SECONDS      # RUN must exist; CONTROL is RUN/control; the log is RUN/services.log
# The embedding service is taken from RC2_EMBEDDING_OPERATION_URL, RC2_EMBEDDING_MANIFEST_URL, RC2_EMBEDDING_KEY_FILE.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
repository=$(cd "$here/../../../.." && pwd -P)
extensions="$repository/nix/pkg/pi-extensions"
run=$1 project=$2 lifetime=$3
[[ -d "$run" && "$run" == "${XDG_RUNTIME_DIR:?}"/* ]] || { printf 'up.sh: RUN must be a directory under XDG_RUNTIME_DIR\n' >&2; exit 2; }

build() { nix build --no-link --print-out-paths "$repository#$1"; }
tools=$(build service-test-fixture-tools)
package=$(build ponygirls-pi-extensions)
sdk=$(build pi-coding-agent)/lib/node_modules/pi-monorepo
clients=$(build manure-clients)

modules="$extensions/node_modules"
readonly mark=".made-by-recall-record"
if [[ -e "$modules" && ! -e "$modules/$mark" ]]; then printf 'up.sh: %s exists and is not the recording script'"'"'s; remove it\n' "$modules" >&2; exit 1; fi
rm -rf "$modules"
trap 'rm -rf "$modules"' EXIT
mkdir -p "$modules/@earendil-works"
: > "$modules/$mark"
ln -s "$package/node_modules/@ponygirls" "$modules/@ponygirls"
ln -s "$sdk" "$modules/@earendil-works/pi-coding-agent"
for name in pi-ai pi-agent-core pi-tui; do ln -s "$sdk/node_modules/@earendil-works/$name" "$modules/@earendil-works/$name"; done
ln -s "$sdk/node_modules/typebox" "$modules/typebox"

export TMPDIR="$run"
env "XDG_RUNTIME_DIR=$run" \
  "RECALL_REAL_HAYSTACK_SERVER=$(build haystack.nativeArtifact)/libexec/haystack-server" \
  "RECALL_REAL_CHRONICLE_SERVER=$(build chronicle.nativeArtifact)/libexec/chronicle-server" \
  "RECALL_REAL_MANURE_SERVER=$(build manure.nativeArtifact)/libexec/manure-server" \
  "RECALL_REAL_MANURE_CLIENTS=$clients" \
  "$tools/bin/with-service-postgres" "--child-timeout-seconds=$((lifetime + 600))" \
  node "$here/services.mjs" --project "$project" --control "$run/control" --lifetime-seconds "$lifetime" > "$run/services.log" 2>&1
