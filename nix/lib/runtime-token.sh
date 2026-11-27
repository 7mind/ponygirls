#!/usr/bin/env bash
# Runtime-only credential resolution. Arguments contain names/paths, never secrets.
#
#   runtime-token NAME FALLBACK_FILE            print the credential
#   runtime-token NAME FALLBACK_FILE CMD [ARG]  run CMD with NAME set to it
#
# NAME is a *_TOKEN variable. A nonempty NAME (literal) or NAME_FILE (path)
# from the environment wins over FALLBACK_FILE; both nonempty is ambiguous. A
# token file is judged by the file actually opened: it must be a regular file
# outside the Nix store (/nix/store, and NIX_STORE_DIR when set), and its bytes
# are read once, from that opened file. Output mode prints a file's exact bytes
# (with its final LF, if any) or a literal followed by LF.
#
# Prerequisite: on Linux a token file is located through its open descriptor
# in /proc/self/fd, so /proc must be mounted; without it the helper refuses
# every token file with a message that names /proc. macOS reads by path.
#
# Consumers: yolo (Linux and macOS launchers), haystack-run, Pi's Haystack MCP
# Authorization header (nix/hm/haystack.nix) and chronicle-run.

# This script holds credentials: never trace it and never export implicitly,
# also when tracing or allexport is inherited.
{ set +x +a; } 2>/dev/null
set -euo pipefail
export LC_ALL=C

reject() { echo "runtime-token: $name: $1" >&2; exit 3; }

# in_store PATH: PATH lies in /nix/store or in NIX_STORE_DIR when that is set.
# An inherited NIX_STORE_DIR adds a store to refuse; it never replaces
# /nix/store.
in_store() {
  local +x root real
  for root in /nix/store "${NIX_STORE_DIR:-}"; do
    [[ -n "$root" ]] || continue
    if [[ -d "$root" ]]; then
      real="$(realpath -- "$root")" || reject 'Nix store path cannot be resolved'
    else
      real="$root"
    fi
    [[ "$1" == "$real" || "$1" == "$real"/* ]] && return 0
  done
  return 1
}

# Linux: open the file once and decide everything on the opened object; a
# replacement of the path after the open changes nothing.
read_by_descriptor() {
  local +x loc hex octet char
  local -a octets
  [[ -d /proc/self/fd ]] || reject 'reading a token file on Linux needs /proc (/proc/self/fd)'
  [[ -f "$file" ]] || reject 'token file not readable'
  { exec 3< "$file"; } 2>/dev/null || reject 'token file not readable'
  [[ -f /dev/fd/3 ]] || reject 'token file not readable'
  loc="$(readlink -- /proc/self/fd/3 && printf x)" || reject 'reading a token file on Linux needs /proc (/proc/self/fd)'
  loc="${loc%x}"
  [[ "$loc" == *$'\n' ]] || reject 'reading a token file on Linux needs /proc (/proc/self/fd)'
  loc="${loc%$'\n'}"
  [[ "$loc" != *$'\n'* ]] || reject 'token file path contains a newline'
  if in_store "$loc"; then reject 'token file resolves into the Nix store'; fi
  hex="$(head -c 45 <&3 | od -An -v -tx1)" || reject 'token file not readable'
  exec 3<&-
  read -r -d '' -a octets <<< "$hex" || true
  case "${#octets[@]}" in
    43) final_lf=0 ;;
    44) [[ "${octets[43]}" == 0a ]] || reject 'token file must end with LF'; final_lf=1 ;;
    *) reject 'token file must contain 43 bytes with at most one final LF' ;;
  esac
  token=""
  for octet in "${octets[@]:0:43}"; do
    case "$octet" in
      2d|5f|3[0-9]|4[1-9a-f]|5[0-9a]|6[1-9a-f]|7[0-9a]) ;;
      *) reject 'invalid token file bytes' ;;
    esac
    printf -v char %b "\\x$octet"
    token+="$char"
  done
}

# macOS: unchanged path-based reading (resolve, check, reopen); see
# docs/drafts/20261127-1954-yolo-darwin-token-findings.md.
read_by_path() {
  local +x size content
  [[ -f "$file" && -r "$file" ]] || reject 'token file not readable'
  file="$(realpath -- "$file")" || reject 'token file path cannot be resolved'
  if in_store "$file"; then reject 'token file resolves into the Nix store'; fi
  size="$(wc -c < "$file" | tr -d '[:space:]')"
  [[ "$size" == 43 || "$size" == 44 ]] || reject 'token file must contain 43 bytes with at most one final LF'
  content="$(cat -- "$file"; printf x)"
  content="${content%x}"
  [[ "${#content}" == "$size" ]] || reject 'invalid token file bytes'
  final_lf=0
  if [[ "$size" == 44 ]]; then
    [[ "${content: -1}" == $'\n' ]] || reject 'token file must end with LF'
    content="${content%$'\n'}"
    final_lf=1
  fi
  token="$content"
}

# Credentials live only in unexported locals, whatever the caller exported
# under the same names; the caller's own values of those names pass through.
main() {
  local +x name default_file file_name token file final_lf platform
  name="$1"
  default_file="$2"
  shift 2
  if [[ ! "$name" =~ ^[A-Z_][A-Z0-9_]*_TOKEN$ ]]; then
    echo 'runtime-token: invalid token variable name' >&2
    exit 3
  fi
  file_name="${name}_FILE"
  token="${!name:-}"
  file="${!file_name:-}"
  # The helper's own children never see the credential variables.
  unset "$name" "$file_name"
  if [[ -n "$token" && -n "$file" ]]; then
    echo "runtime-token: $name: ambiguous-credentials: both $name and $file_name are nonempty" >&2
    exit 2
  fi
  final_lf=1
  if [[ -z "$token" ]]; then
    file="${file:-$default_file}"
    [[ -n "$file" ]] || reject 'missing credential'
    [[ "$file" != *$'\n'* ]] || reject 'token file path contains a newline'
    platform="$(uname -s)"
    case "$platform" in
      Linux) read_by_descriptor ;;
      Darwin) read_by_path ;;
      *) reject "unsupported platform $platform" ;;
    esac
  fi
  # A 32-byte base64url token has two zero padding bits in its last sextet.
  [[ "$token" =~ ^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$ ]] || reject 'token must be canonical unpadded base64url for 32 bytes'
  if [[ $# == 0 ]]; then
    printf '%s' "$token"
    if [[ "$final_lf" == 1 ]]; then printf '\n'; fi
  else
    export "$name=$token"
    exec "$@"
  fi
}

main "$@"
