#!/usr/bin/env bash
# Starts the Blabber server of the fixture (blabber-service.mjs) on an owned, disposable PostgreSQL cluster of its
# own, as recall-canary-2/up.sh starts the other three services, and keeps it until RUN/control-blabber/stop appears
# or the lifetime ends. Everything it makes is under RUN, a directory of $XDG_RUNTIME_DIR, the cluster included.
# It makes no link in the checkout: the extension's client is read from the packaged tree, which resolves its own
# packages, so it runs beside recall-canary-2/up.sh and beside a recording.
#   blabber-up.sh RUN LIFETIME_SECONDS      # RUN must exist; the log is RUN/blabber.log
#   touch RUN/control-blabber/stop          # stops it
# The embedding service, if any, is taken from RC2_EMBEDDING_OPERATION_URL, RC2_EMBEDDING_MANIFEST_URL and
# RC2_EMBEDDING_KEY_FILE; without all three the server serves lexical search only.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
repository=$(cd "$here/../../../.." && pwd -P)
[[ $# -eq 2 ]] || { printf 'usage: blabber-up.sh RUN LIFETIME_SECONDS\n' >&2; exit 2; }
run=$1 lifetime=$2
[[ -d "$run" && "$run" == "${XDG_RUNTIME_DIR:?}"/* ]] || { printf 'blabber-up.sh: RUN must be a directory under XDG_RUNTIME_DIR\n' >&2; exit 2; }
[[ "$lifetime" =~ ^[1-9][0-9]*$ ]] || { printf 'blabber-up.sh: LIFETIME_SECONDS must be a positive integer\n' >&2; exit 2; }

build() { nix build --no-link --print-out-paths "$repository#$1"; }
tools=$(build service-test-fixture-tools)
package=$(build ponygirls-pi-extensions)
server=$(build blabber.nativeArtifact)/libexec/blabber-server

export TMPDIR="$run"
env "MC2_BLABBER_SERVER=$server" "MC2_BLABBER_EXTENSION=$package/ponygirls-blabber" \
  "$tools/bin/with-service-postgres" "--child-timeout-seconds=$((lifetime + 600))" \
  node "$here/blabber-service.mjs" --run "$run" --lifetime-seconds "$lifetime" > "$run/blabber.log" 2>&1
