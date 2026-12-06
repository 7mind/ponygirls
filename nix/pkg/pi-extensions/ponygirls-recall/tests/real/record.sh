#!/usr/bin/env bash
# The on-demand leg of recall's remote sources: for each service named (default: all four), starts that service's own
# server from this repository on the database of an owned, disposable PostgreSQL cluster, puts controlled content,
# calls the service's tools in a real Pi session as recall's nested calls reach them, and writes the outcomes to
# tests/fixtures/<service>.json. It fails when an answer no longer reads as the cases expect. No deployed service is
# called and no credential is read: every token is made by the run for its own server.
#   nix/pkg/pi-extensions/ponygirls-recall/tests/real/record.sh [haystack] [chronicle] [manure] [blabber]
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
extensions=$(cd "$here/../../.." && pwd -P)
repository=$(cd "$extensions/../../.." && pwd -P)
: "${XDG_RUNTIME_DIR:?the recording keeps its files under XDG_RUNTIME_DIR}"
[[ $# -gt 0 ]] || set -- haystack chronicle manure blabber
# Seconds one service's recording may take, its server's start included.
readonly service_timeout_s=600

build() { nix build --no-link --print-out-paths "$repository#$1"; }
tools=$(build service-test-fixture-tools)
package=$(build ponygirls-pi-extensions)
sdk=$(build pi-coding-agent)/lib/node_modules/pi-monorepo

# The extensions resolve the shared libraries and pi through a node_modules above them, which only the packaged tree
# has: link the packages there for the run (git-ignored), and remove the links afterwards.
modules="$extensions/node_modules"
if [[ -e "$modules" ]]; then
  printf 'record.sh: %s exists; remove it\n' "$modules" >&2
  exit 1
fi
trap 'rm -rf "$modules"' EXIT
mkdir -p "$modules/@earendil-works"
ln -s "$package/node_modules/@ponygirls" "$modules/@ponygirls"
ln -s "$sdk" "$modules/@earendil-works/pi-coding-agent"
for name in pi-ai pi-agent-core pi-tui; do ln -s "$sdk/node_modules/@earendil-works/$name" "$modules/@earendil-works/$name"; done
ln -s "$sdk/node_modules/typebox" "$modules/typebox"

for service in "$@"; do
  case "$service" in
    haystack|chronicle|manure|blabber) ;;
    *) printf 'record.sh: unknown service %s\n' "$service" >&2; exit 2 ;;
  esac
  server=$(build "$service.nativeArtifact")/libexec/$service-server
  # Manure's tools are those of its own command-line clients, which the session starts as the MCP server.
  clients=""
  [[ "$service" != manure ]] || clients=$(build manure-clients)
  printf 'record.sh: recording %s\n' "$service" >&2
  env "RECALL_REAL_${service^^}_SERVER=$server" "RECALL_REAL_MANURE_CLIENTS=$clients" \
    "$tools/bin/with-service-postgres" "--child-timeout-seconds=$service_timeout_s" node "$here/$service.mjs"
done
