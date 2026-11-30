#!/usr/bin/env bash
# Runs every experiment and keeps each one's output under results/<mode>/.
#   docs/drafts/20261130-1730-clickhouse-storage-design/run_all.sh                 # Docker: clickhouse/clickhouse-server:26.10
#   CH_DESIGN_NATIVE=/nix/store/...-clickhouse-26.10.4.207-stable/bin/clickhouse \
#     docs/drafts/20261130-1730-clickhouse-storage-design/run_all.sh               # a process of that binary, no Docker
# The Nix binary of the flake's pinned nixpkgs: nix build --inputs-from . nixpkgs#clickhouse --no-link --print-out-paths
set -u
here="$(cd "$(dirname "$0")" && pwd)"
mode="docker"; [ -n "${CH_DESIGN_NATIVE:-}" ] && mode="native"
out="$here/results/$mode"; mkdir -p "$out"
failed=0
for script in "$here"/[0-9][0-9]_*.py; do
  name="$(basename "$script" .py)"
  if python3 "$script" > "$out/$name.txt" 2>&1; then echo "ok        $name"; else echo "DIFFERENT $name (see results/$mode/$name.txt)"; failed=1; fi
done
exit $failed
