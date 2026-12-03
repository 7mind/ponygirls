#!/usr/bin/env bash
# Builds the arms and the instruction files of the pilot under OUT (a new directory outside the repository).
#   OUT/<name>/ponygirls-subagents  the deployed extension with src/tools.ts taken from the arm's source
#   OUT/files                       the global instruction files deployed on this host (AGENTS.md, APPEND_SYSTEM.md)
# An arm's source is `rev:<git revision>`, `tree` (the working tree) or the path of a tools.ts. The arms differ in
# src/tools.ts and in nothing else; arm names are single letters and x is the baseline by convention.
# Usage: DEPLOYED_EXTENSIONS=... arms.sh OUT NAME=SOURCE [NAME=SOURCE...]      e.g. arms.sh OUT x=rev:main y=tree
set -euo pipefail
out=${1:?OUT}; shift
test $# -gt 0 || { echo "at least one NAME=SOURCE" >&2; exit 2; }
: "${DEPLOYED_EXTENSIONS:?directory that holds the deployed ponygirls-subagents, its sibling modules and node_modules}"
here=$(cd "$(dirname "$0")" && pwd); repo=$(git -C "$here" rev-parse --show-toplevel)
source_path=nix/pkg/pi-extensions/ponygirls-subagents/src/tools.ts
test ! -e "$out"; mkdir -p "$out/files"
for spec in "$@"; do
  arm=${spec%%=*}; source=${spec#*=}
  [[ $arm =~ ^[a-z]$ ]] || { echo "arm name must be one letter: $arm" >&2; exit 2; }
  mkdir -p "$out/$arm"
  cp -rL "$DEPLOYED_EXTENSIONS/ponygirls-subagents" "$out/$arm/ponygirls-subagents"
  chmod -R u+w "$out/$arm/ponygirls-subagents"
  # The extension imports sibling modules of its directory: everything else there is linked, not copied.
  for entry in "$DEPLOYED_EXTENSIONS"/*; do
    name=$(basename "$entry"); test "$name" = ponygirls-subagents || ln -s "$entry" "$out/$arm/$name"
  done
  case $source in
    rev:*) git -C "$repo" show "${source#rev:}:$source_path" > "$out/$arm/ponygirls-subagents/src/tools.ts"; from="revision $(git -C "$repo" rev-parse "${source#rev:}")" ;;
    tree) cp "$repo/$source_path" "$out/$arm/ponygirls-subagents/src/tools.ts"; from="working tree at $(git -C "$repo" rev-parse HEAD)$(git -C "$repo" diff --quiet HEAD -- "$source_path" || echo ', modified')" ;;
    *) cp "$source" "$out/$arm/ponygirls-subagents/src/tools.ts"; from="file $source" ;;
  esac
  if diff -q "$DEPLOYED_EXTENSIONS/ponygirls-subagents/src/tools.ts" "$out/$arm/ponygirls-subagents/src/tools.ts" >/dev/null; then same="equals the deployed extension"; else same="differs from the deployed extension in src/tools.ts only"; fi
  echo "arm $arm: $from; $same; sha256 $(sha256sum < "$out/$arm/ponygirls-subagents/src/tools.ts" | cut -d' ' -f1)"
  diff -rq "$DEPLOYED_EXTENSIONS/ponygirls-subagents" "$out/$arm/ponygirls-subagents" | grep -v 'src/tools.ts' && { echo "arm $arm differs from the deployed extension outside src/tools.ts" >&2; exit 1; } || true
done
agent=${PI_DEPLOYED_AGENT_DIR:-$HOME/.pi/agent}
cp -L "$agent/AGENTS.md" "$agent/APPEND_SYSTEM.md" "$out/files/"
chmod u+w "$out/files/"*
for file in "$out"/files/*; do echo "$(basename "$file"): $(wc -c < "$file") bytes, sha256 $(sha256sum < "$file" | cut -d' ' -f1)"; done
