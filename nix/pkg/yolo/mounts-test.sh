#!/usr/bin/env bash
# Launch the real wrappers with recording bwrap/Seatbelt adapters.
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
yolo_dir="$PWD"
work="$(cd -P -- "$(mktemp -d)" && pwd -P)"
trap 'rm -rf -- "$work"' EXIT
export HOME="$work/home" XDG_RUNTIME_DIR="$work/runtime"
unset TMUX WAYLAND_DISPLAY DISPLAY
mkdir -p "$HOME" "$XDG_RUNTIME_DIR" "$work/bin" "$work/project" \
  "$work/rw scratch" "$work/ro" "$work/unannotated" "$work/parent/child" "$work/device"

printf '#!%s\nprintf "%%s\\n" "$@"\n' "$(command -v bash)" > "$work/bin/bwrap"
{
  printf '#!%s\n' "$(command -v bash)"
  printf '%s\n' 'if [[ "$1" == --write-base-profile ]]; then printf "(version 1)\n"; exit 0; fi' \
    '[[ "$1" == --use-profile ]] || exit 1' 'cat -- "$2"' 'printf "%s\n" "$@"'
} > "$work/bin/seatbelt"
chmod +x "$work/bin/"*
export YOLO_JQ="$(command -v jq)" YOLO_SQLITE="$(command -v sqlite3)"
export YOLO_TASKSET="$(command -v true)" YOLO_NIX_LD="$(command -v true)"
export YOLO_MOUNT_STAT="$(command -v stat)" YOLO_MOUNT_FINDMNT="$(command -v true)"
export YOLO_MOUNT_PROMPT_ENTRYPOINT="$yolo_dir/mounts-linux-prompt.sh"
export YOLO_CUSTOM_PROMPT="$yolo_dir/custom-prompt.sh" YOLO_MOUNT_HELPERS="$yolo_dir/mounts.sh"
export YOLO_SANDBOX_ENTRYPOINT="$yolo_dir/sandbox-entrypoint.sh"
printf '#!%s\nexec %q %q "$@"\n' "$(command -v bash)" "$(command -v bash)" \
  "$yolo_dir/llm-sandbox.sh" > "$work/bin/llm-sandbox"
chmod +x "$work/bin/llm-sandbox"
export YOLO_LLM_SANDBOX="$work/bin/llm-sandbox" YOLO_SANDBOX_EXEC="$work/bin/seatbelt"
export YOLO_PROMPT_JSON='[{"target":"*","tags":[],"prompt":"ordinary prompt"}]'
export YOLO_PREHOOKS_JSON="$(jq -nc --arg command "mkdir -p '$work/provisioned'" '[{command:$command,tags:[]}]')"
export YOLO_MOUNTS_JSON="$(jq -nc --arg w "$work" '[
  {path:($w+"/rw scratch"),access:"rw",tags:["scratch"],instruction:"use for scratch\nKeep deliverables elsewhere."},
  {path:($w+"/ro"),access:"ro",tags:["scratch"],instruction:"reference material only"},
  {path:($w+"/unannotated"),access:"rw",tags:[]},
  {path:($w+"/missing"),access:"rw",tags:[],instruction:"unavailable scratch"},
  {path:($w+"/provisioned"),access:"rw",tags:[],instruction:"provisioned scratch"},
  {path:($w+"/parent/child"),access:"rw",tags:[],instruction:"superseded scratch"},
  {path:($w+"/device"),access:"device",tags:["scratch"],instruction:"device instruction"}
]')"

platform="$1"
case "$platform" in
  linux) launcher="$yolo_dir/yolo.sh"; export PATH="$work/bin:$PATH" ;;
  darwin) launcher="$yolo_dir/../yolo-darwin/yolo-darwin.sh" ;;
  *) exit 2 ;;
esac
cd -- "$work/project"

expect() {
  if [[ "$out" != *"$1"* ]]; then
    printf 'Missing %s in:\n%s\n' "$1" "$out" >&2
    exit 1
  fi
}
reject() {
  if [[ "$out" == *"$1"* ]]; then
    printf 'Unexpected %s in:\n%s\n' "$1" "$out" >&2
    exit 1
  fi
}

expect_grant() {
  local access="$1" path="$2" flag
  if [[ "$platform" == linux ]]; then
    case "$access" in ro) flag=--ro-bind ;; rw) flag=--bind ;; device) flag=--dev-bind ;; esac
    expect "$flag"$'\n'"$path"$'\n'"$path"
  else
    expect $';; Explicit '"$access"$' grant\n'
    expect $'    (literal "'"$path"$'")\n    (subpath "'"$path"'"))'
  fi
}

out="$(bash "$launcher" pi)"
expect 'ordinary prompt'
expect_grant rw "$work/rw scratch"
expect_grant ro "$work/ro"
expect_grant rw "$work/unannotated"
expect $'use for scratch\nKeep deliverables elsewhere.'
expect 'reference material only'
expect 'provisioned scratch'
expect 'superseded scratch'
reject "$work/missing"
reject 'unavailable scratch'
if [[ "$platform" == linux ]]; then
  expect_grant device "$work/device"
  expect 'device instruction'
else
  reject "$work/device"
  reject 'device instruction'
fi

out="$(bash "$launcher" --disable=scratch claude)"
expect 'provisioned scratch'
expect "$work/unannotated"
reject "$work/rw scratch"
reject "$work/ro"
reject "$work/device"
reject 'use for scratch'
reject 'reference material only'
reject 'device instruction'

out="$(bash "$launcher" --ro "$work/parent" pi)"
expect_grant ro "$work/parent"
expect 'provisioned scratch'
if [[ "$platform" == linux ]]; then
  reject 'superseded scratch'
else
  expect 'superseded scratch' # Seatbelt's parent read grant does not replace child write access.
fi

out="$(bash "$launcher" --rw "$work/parent" pi)"
expect_grant rw "$work/parent"
expect 'provisioned scratch'
reject 'superseded scratch'

if [[ "$platform" == linux && -d /nix/store ]]; then
  out="$(YOLO_MOUNTS_JSON='[{"path":"/nix/store","access":"ro","tags":[],"instruction":"declared Nix grant"}]' bash "$launcher" pi)"
  expect 'declared Nix grant'
fi

option_tag="$(jq -nc --arg path "$work/unannotated" '[{path:$path,access:"rw",tags:["-n"],instruction:"option-like tag"}]')"
out="$(YOLO_MOUNTS_JSON="$option_tag" bash "$launcher" --disable=-n pi)"
reject "$work/unannotated"
reject 'option-like tag'

out="$(YOLO_PROMPT_JSON='' bash "$launcher" cmd true)"
expect "$work/unannotated"
reject 'use for scratch'
reject --append-system-prompt

out="$(YOLO_PROMPT_JSON='' YOLO_MOUNTS_JSON='[]' bash "$launcher" pi)"
reject --append-system-prompt
printf '%s mount and prompt checks passed\n' "$platform"
