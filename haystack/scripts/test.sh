#!/usr/bin/env bash
# Inner loop: runs Haystack test parts with their existing runners, concurrently where they share no state. Run inside
# `nix develop .#chronicle` after `npm ci` in haystack and haystack/cli. It is for iteration, not evidence: full
# verification is `scripts/verify haystack`. `native`, `clickhouse-native` and `browser` run against the native ELF built
# from this tree (`nix build .#haystack.nativeArtifact`: new files must be tracked, `git add -N`), as does
# `migrate-store-native` (the command migrate-store on an owned PostgreSQL cluster and an owned ClickHouse server); `browser` uses the
# Chromium and nginx of the flake's pinned nixpkgs, and the package is built from this tree for it (`nix build .#haystack`):
# its leg restart.mjs serves the web root of the package that the NixOS module names, and evaluating the module builds
# nothing. `native` is the transport suite on PostgreSQL, `clickhouse-native`
# the same suite with servers whose configuration selects ClickHouse, on a ClickHouse server the runner owns. `jvm` runs
# the server's suites on memory and PostgreSQL, `clickhouse` their ClickHouse legs and the suites of the ClickHouse
# storage, against a ClickHouse server the runner owns, `provisioned` the storage as the restricted user of a database
# the managed ClickHouse provider made (nix/clickhouse), `both-stores` the migration from PostgreSQL to ClickHouse,
# against a cluster and a server the runner owns. `mongodb` runs the MongoDB contracts and transfer legs,
# on its own MongoDB replica set and PostgreSQL cluster. Without arguments every part runs.
set -euo pipefail
usage='Usage: haystack/scripts/test.sh [jvm|clickhouse|provisioned|both-stores|mongodb|native|clickhouse-native|migrate-store-native|web|browser|cli]...'
all_parts=(jvm clickhouse provisioned both-stores mongodb native clickhouse-native migrate-store-native web browser cli)
# `browser` reinstalls haystack/node_modules (npm ci --offline), which `native`, `clickhouse-native` and `web` read: they
# run in sequence.
node_parts=(browser native clickhouse-native migrate-store-native web)
# The sbt parts share one build (and haystack/server/target/test-reports): they run in sequence.
sbt_parts=(jvm clickhouse provisioned both-stores mongodb)
cd "$(dirname "$0")/../.."

# The server's suites on memory and on an owned PostgreSQL cluster (the runner of the haystack-jvm check).
part_jvm() { bash haystack/scripts/test-postgres-scala.sh; }
# Their ClickHouse legs and what only that store has, on an owned ClickHouse server (the runner of haystack-clickhouse-jvm).
part_clickhouse() { bash haystack/scripts/test-clickhouse.sh; }
# The engine and the storage as a key's restricted user, on a server the managed provider's script started and
# provisioned (the runner of haystack-clickhouse-provisioned-jvm).
part_provisioned() { bash haystack/scripts/test-clickhouse-provisioned.sh; }
# The migration from PostgreSQL to ClickHouse on an owned cluster and an owned server (the runner of haystack-both-stores-jvm).
part_both-stores() { bash haystack/scripts/test-both-stores.sh; }
part_mongodb() { bash haystack/scripts/test-mongodb.sh; }
part_native() {
  HAYSTACK_ARTIFACT_KIND=native HAYSTACK_SERVER_ARTIFACT_FILE="$server" HAYSTACK_SERVER_COMMAND="$server" \
    bash haystack/scripts/test-current.sh
}
# The transport suite with the same ELF on ClickHouse (the runner of haystack-clickhouse-native).
part_clickhouse-native() {
  HAYSTACK_TEST_STORAGE=clickhouse HAYSTACK_ARTIFACT_KIND=native HAYSTACK_SERVER_ARTIFACT_FILE="$server" \
    HAYSTACK_SERVER_COMMAND="$server" bash haystack/scripts/test-current.sh
}
# `migrate-store` as the same ELF runs it, on an owned PostgreSQL cluster and an owned ClickHouse server (the runner of
# haystack-migrate-store-native).
part_migrate-store-native() { HAYSTACK_SERVER_COMMAND="$server" bash haystack/scripts/test-migrate-store-native.sh; }
part_web() { cd haystack/web && npm run typecheck && npm test; }
part_browser() {
  HAYSTACK_ARTIFACT_KIND=native HAYSTACK_SERVER_ARTIFACT_FILE="$server" HAYSTACK_SERVER_COMMAND="$server" \
    HAYSTACK_CHROMIUM="$chromium/bin/chromium" HAYSTACK_NGINX="$nginx/bin/nginx" bash haystack/scripts/test-browser.sh
}
part_cli() { cd haystack/cli && npm run typecheck && npm test; }

contains() { local item=$1; shift; local candidate; for candidate in "$@"; do [[ $candidate == "$item" ]] && return 0; done; return 1; }
if (( $# == 0 )); then parts=("${all_parts[@]}"); else parts=("$@"); fi
checked=()
for part in "${parts[@]}"; do
  if ! contains "$part" "${all_parts[@]}" || contains "$part" "${checked[@]}"; then echo "$usage" >&2; exit 2; fi
  checked+=("$part")
done
if contains native "${parts[@]}" || contains clickhouse-native "${parts[@]}" || contains migrate-store-native "${parts[@]}" || contains browser "${parts[@]}"; then
  server="$(nix build --no-link --print-out-paths .#haystack.nativeArtifact)/libexec/haystack-server"
fi
if contains browser "${parts[@]}"; then
  chromium=$(nix build --no-link --print-out-paths --inputs-from . nixpkgs#chromium)
  nginx=$(nix build --no-link --print-out-paths --inputs-from . nixpkgs#nginx)
  # The package whose web root the leg restart.mjs serves.
  nix build --no-link .#haystack
fi
# Logs stay in the ignored build directory: `nix develop` removes its TMPDIR on exit.
mkdir -p haystack/target/test-runs
logs=$(mktemp -d "$PWD/haystack/target/test-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
run_part() {
  local name=$1 started=$SECONDS status=0
  ( "part_$name" ) > "$logs/$name.log" 2>&1 || status=$?
  printf '%s %s\n' "$status" "$((SECONDS - started))" > "$logs/$name.status"
}
run_lane() { local name; for name in "$@"; do run_part "$name"; done; }
# Each lane is its own process group, so an interrupt stops whole runner trees and their EXIT traps run.
set -m
lanes=()
trap 'for lane in "${lanes[@]}"; do kill -TERM -- "-$lane" 2>/dev/null || true; done; wait; exit 130' INT TERM
node_lane=()
for part in "${node_parts[@]}"; do if contains "$part" "${parts[@]}"; then node_lane+=("$part"); fi; done
if (( ${#node_lane[@]} > 0 )); then run_lane "${node_lane[@]}" & lanes+=($!); fi
sbt_lane=()
for part in "${sbt_parts[@]}"; do if contains "$part" "${parts[@]}"; then sbt_lane+=("$part"); fi; done
if (( ${#sbt_lane[@]} > 0 )); then run_lane "${sbt_lane[@]}" & lanes+=($!); fi
for part in "${parts[@]}"; do
  if ! contains "$part" "${node_parts[@]}" && ! contains "$part" "${sbt_parts[@]}"; then run_lane "$part" & lanes+=($!); fi
done
for lane in "${lanes[@]}"; do wait "$lane"; done
failed=0
for part in "${parts[@]}"; do
  read -r status seconds < "$logs/$part.status"
  if (( status == 0 )); then outcome=PASS; else outcome="FAIL (exit $status)"; failed=1; fi
  printf '%-17s %-15s %5ss  %s\n' "$part" "$outcome" "$seconds" "$logs/$part.log"
done
exit "$failed"
