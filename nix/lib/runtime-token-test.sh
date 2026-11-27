#!/usr/bin/env bash
# Behavioral-Active Blackbox-Atomic; specified runtime credential modes.
set -euo pipefail
helper="${1:-$(dirname "$0")/runtime-token.sh}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
unset HAYSTACK_TOKEN HAYSTACK_TOKEN_FILE MANURE_TOKEN MANURE_TOKEN_FILE BLABBER_TOKEN BLABBER_TOKEN_FILE
token="$(printf '%043d' 0 | tr 0 A)"
printf '%s' "$token" > "$work/raw"
printf '%s\n' "$token" > "$work/lf"
reject() {
  if "$@" > "$work/out" 2> "$work/err"; then echo 'expected rejection' >&2; exit 1; fi
  [[ ! -s "$work/out" ]]
  ! grep -q "$token" "$work/err"
}
# expect_reason TEXT: the last rejection's stderr is exactly the helper's line
# for TEXT (grep: 0 found, 1 not found, other = could not read).
expect_reason() {
  local reason_status=0
  grep -q -x -- "runtime-token: $name: $1" "$work/err" || reason_status=$?
  if [[ "$reason_status" != 0 ]]; then
    echo "rejection by $name lacks the reason '$1' (grep status $reason_status)" >&2
    exit 1
  fi
}
other="$(printf '%043d' 0 | tr 0 Q)"
# A real store file (no secret) for the default-store checks.
real_store_file="$(realpath -- "$(command -v bash)")"
[[ "$real_store_file" == /nix/store/* ]] || { echo "fixture precondition: $real_store_file is not in /nix/store" >&2; exit 1; }
ln -s "$real_store_file" "$work/real-store-link"
# The link's target name ends in a newline; its truncated spelling names a sibling.
mkdir -p "$work/nl"
printf '%s\n' "$other" > "$work/nl/tok"$'\n'
printf '%s\n' "$token" > "$work/nl/tok"
ln -s "$work/nl/tok"$'\n' "$work/nl-link"
# Fixture store and shadow tools for the controlled replacement.
mkdir -p "$work/store2/item" "$work/shadow"
printf '%s\n' "$other" > "$work/store2/item/token"
for tool in wc head readlink; do
  printf '%s\n' "#!$(command -v bash)" \
    "if [[ ! -e '$work/swapped' ]]; then : > '$work/swapped'; ln -sfn '$work/store2/item/token' '$work/swap-token'; fi" \
    "exec '$(command -v "$tool")' \"\$@\"" > "$work/shadow/$tool"
  chmod +x "$work/shadow/$tool"
done
# Scratch names of the helper, past and present, exported by a caller.
scratch_exports=()
for scratch in token content file size name default_file file_name store bytes final_lf loc hex roots root; do
  scratch_exports+=("$scratch=caller-value")
done
# A readlink that fails as it does without /proc.
mkdir -p "$work/noproc"
printf '%s\n' "#!$(command -v bash)" 'exit 1' > "$work/noproc/readlink"
chmod +x "$work/noproc/readlink"
# exec_mode_check LABEL [ENV...]: in exec mode only NAME carries the
# credential, and the caller's own 'token' reaches the consumer unchanged.
exec_mode_check() {
  local label="$1" carriers_status=0 callers_status=0 carriers callers
  shift
  env "$@" "${scratch_exports[@]}" "${name}_FILE=$work/lf" bash "$helper" "$name" '' env > "$work/exec-env"
  carriers="$(grep -F -- "$token" "$work/exec-env")" || carriers_status=$?
  [[ "$carriers_status" == 0 && "$carriers" == "$name=$token" ]] || { echo "exec mode ($label): the credential reaches the consumer other than as $name" >&2; exit 1; }
  callers="$(grep -c -x -- 'token=caller-value' "$work/exec-env")" || callers_status=$?
  [[ "$callers_status" == 0 && "$callers" == 1 ]] || { echo "exec mode ($label): the caller's own 'token' did not reach the consumer" >&2; exit 1; }
}

# run_cases PLATFORM: the cases for the helper's implementation on PLATFORM
# (uname -s as the helper sees it). Linux reads by descriptor; Darwin reads by
# path and keeps the expectations it had before descriptor reading existed.
run_cases() {
local platform="$1"
for name in HAYSTACK_TOKEN MANURE_TOKEN BLABBER_TOKEN; do
  resolved=$(bash "$helper" "$name" "$work/raw")
  [[ "$resolved" == "$token" ]]
  resolved=$(env "$name=$token" bash "$helper" "$name" /missing)
  [[ "$resolved" == "$token" ]]
  resolved=$(env "${name}_FILE=$work/lf" bash "$helper" "$name" /missing)
  [[ "$resolved" == "$token" ]]
  resolved=$(env "$name=" "${name}_FILE=" bash "$helper" "$name" "$work/raw")
  [[ "$resolved" == "$token" ]]
  reject env "$name=$token" "${name}_FILE=/missing" bash "$helper" "$name" "$work/raw"
  reject bash "$helper" "$name" ''
  reject env "$name=${token%?}B" bash "$helper" "$name" "$work/raw"
  reject env "$name=$token " bash "$helper" "$name" "$work/raw"
  reject env "$name=$token"$'\n' bash "$helper" "$name" "$work/raw"
  env "${name}_FILE=$work/raw" bash "$helper" "$name" '' bash -c '[[ ${!1} == "$2" && ! -v "$1_FILE" ]]' bash "$name" "$token"
  for suffix in crlf double-lf nul embedded; do
    case "$suffix" in
      crlf) printf '%s\r\n' "$token" ;;
      double-lf) printf '%s\n\n' "$token" ;;
      nul) printf '%s\0' "$token" ;;
      embedded) printf '%s\nA' "${token:0:41}" ;;
    esac > "$work/bad"
    reject bash "$helper" "$name" "$work/bad"
  done
  reject env "$name=" "${name}_FILE=$work/bad" bash "$helper" "$name" "$work/raw"
  # A token file is judged by where it leads: none inside the Nix store.
  mkdir -p "$work/store/item"
  cp "$work/lf" "$work/store/item/token"
  ln -sfn "$work/store/item/token" "$work/store-link"
  for store_file in "$work/store-link" "$work/store/item/token"; do
    reject env NIX_STORE_DIR="$work/store" bash "$helper" "$name" "$store_file"
    expect_reason 'token file resolves into the Nix store'
  done
  # An inherited NIX_STORE_DIR adds a store to refuse; /nix/store stays refused.
  reject env NIX_STORE_DIR="$work/store" bash "$helper" "$name" "$work/real-store-link"
  expect_reason 'token file resolves into the Nix store'
  # A given path that contains a newline is refused.
  reject bash "$helper" "$name" "$work/nl/tok"$'\n'
  expect_reason 'token file path contains a newline'
  # Exec mode, also with allexport inherited.
  exec_mode_check plain
  exec_mode_check allexport SHELLOPTS=allexport
  [[ "$platform" == Linux ]] || continue
  # Linux only (descriptor reading): a link whose target name ends in a newline
  # is refused rather than resolved to the sibling the truncated name selects.
  reject bash "$helper" "$name" "$work/nl-link"
  expect_reason 'token file path contains a newline'
  # A replacement of the path after the check changes nothing: the shadow
  # tools swap the token file for a link into a fixture store the first time
  # the helper runs one of them, then run the real tool.
  rm -f "$work/swapped" "$work/swap-token"
  cp "$work/lf" "$work/swap-token"
  swapped="$(PATH="$work/shadow:$PATH" NIX_STORE_DIR="$work/store2" bash "$helper" "$name" "$work/swap-token")"
  [[ -e "$work/swapped" ]] || { echo 'the controlled replacement did not happen' >&2; exit 1; }
  [[ "$swapped" == "$token" ]] || { echo 'a replacement after the check changed what was read' >&2; exit 1; }
  # Without /proc the descriptor cannot be located: a clear refusal.
  reject env PATH="$work/noproc:$PATH" bash "$helper" "$name" "$work/lf"
  expect_reason 'reading a token file on Linux needs /proc (/proc/self/fd)'
done
}

native="$(uname -s)"
run_cases "$native"
if [[ "$native" == Linux ]]; then
  # The Darwin implementation is portable shell: run its cases here too, with
  # a uname that reports Darwin.
  mkdir -p "$work/darwin-uname"
  printf '%s\n' "#!$(command -v bash)" 'echo Darwin' > "$work/darwin-uname/uname"
  chmod +x "$work/darwin-uname/uname"
  PATH="$work/darwin-uname:$PATH" run_cases Darwin
fi
echo 'runtime-token tests passed'
