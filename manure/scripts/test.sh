#!/usr/bin/env bash
# Inner loop: runs Manure test parts with their existing runners, concurrently where they share no state (the sbt
# parts share one build and run in sequence). Run inside `nix develop .#chronicle` after `npm ci` in manure/web/viewer.
# It is for iteration, not evidence: full verification is `scripts/verify manure`. `jvm` runs the backend's suites in
# memory and on PostgreSQL, `mongodb` their MongoDB legs on an owned replica set, and `clickhouse` their ClickHouse legs and the suites of the ClickHouse storage
# (manure.storage.clickhouse), against a ClickHouse server the runner owns. `target` runs the full target suite against
# the native ELF built from this tree (new files must be tracked, `git add -N`), in the environment of the
# manure-native check (pinned Chromium, Playwright, MCP SDK, packaged viewer) and on an owned provider cluster. Without
# arguments every part runs.
set -euo pipefail
usage='Usage: manure/scripts/test.sh [jvm|clickhouse|mongodb|target|viewer]...'
all_parts=(jvm clickhouse mongodb target viewer)
# The sbt parts share one build (and manure/backend/target/test-reports): they run in sequence.
sbt_parts=(jvm clickhouse mongodb)
cd "$(dirname "$0")/../.."

part_jvm() { bash manure/scripts/test-backend.sh; }
# The ClickHouse legs of the contract suites and what only that store has (the runner of manure-clickhouse-jvm).
part_clickhouse() { bash manure/scripts/test-clickhouse.sh; }
part_mongodb() { bash manure/scripts/test-mongodb.sh; }
part_target() {
  nix develop .#checks.x86_64-linux.manure-native --command \
    "$tools/bin/with-service-postgres" bash manure/scripts/test-target.sh native "$server"
}
part_viewer() { cd manure/web/viewer && npm test; }

contains() { local item=$1; shift; local candidate; for candidate in "$@"; do [[ $candidate == "$item" ]] && return 0; done; return 1; }
if (( $# == 0 )); then parts=("${all_parts[@]}"); else parts=("$@"); fi
checked=()
for part in "${parts[@]}"; do
  if ! contains "$part" "${all_parts[@]}" || contains "$part" "${checked[@]}"; then echo "$usage" >&2; exit 2; fi
  checked+=("$part")
done
if contains target "${parts[@]}"; then
  server="$(nix build --no-link --print-out-paths .#manure.nativeArtifact)/libexec/manure-server"
  tools=$(nix build --no-link --print-out-paths .#service-test-fixture-tools)
fi
# Logs stay in the ignored build directory: `nix develop` removes its TMPDIR on exit.
mkdir -p manure/target/test-runs
logs=$(mktemp -d "$PWD/manure/target/test-runs/$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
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
sbt_lane=()
for part in "${sbt_parts[@]}"; do if contains "$part" "${parts[@]}"; then sbt_lane+=("$part"); fi; done
if (( ${#sbt_lane[@]} > 0 )); then run_lane "${sbt_lane[@]}" & lanes+=($!); fi
for part in "${parts[@]}"; do
  if ! contains "$part" "${sbt_parts[@]}"; then run_lane "$part" & lanes+=($!); fi
done
for lane in "${lanes[@]}"; do wait "$lane"; done
failed=0
for part in "${parts[@]}"; do
  read -r status seconds < "$logs/$part.status"
  if (( status == 0 )); then outcome=PASS; else outcome="FAIL (exit $status)"; failed=1; fi
  printf '%-10s %-15s %5ss  %s\n' "$part" "$outcome" "$seconds" "$logs/$part.log"
done
exit "$failed"
