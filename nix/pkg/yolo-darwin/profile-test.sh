#!/usr/bin/env bash
# Deterministic tests source the real pre-exec helpers without reaching exec.
# They cover yolo's policy fragment, profile layout, and HOME guard. Live
# Seatbelt enforcement must run outside Nix's own Darwin sandbox because
# sandbox-exec cannot nest there; see README.md's manual checklist.
set -u
export YOLO_PI_SHARED_ASSETS=$'settings.json\nAGENTS.md\nAPPEND_SYSTEM.md\nintegration-agents\nprompts\nskills\nextensions\nmcp.json'

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" >/dev/null 2>&1 && pwd)"
SCRIPT="$SCRIPT_DIR/yolo-darwin.sh"
GOLDEN_FILE="$SCRIPT_DIR/testdata/profile-foo.sb"

# Satisfy mandatory paths; these commands are never invoked before the exec seam.
_true_path="$(command -v true || echo /bin/true)"
_bash_path="$(command -v bash || echo /bin/bash)"
_jq_path="$(command -v jq || echo /usr/bin/jq)"
_python_path="$(command -v python3 || echo /usr/bin/python3)"
export YOLO_SANDBOX_EXEC="$_true_path"
export YOLO_JQ="$_jq_path"
YOLO_SQLITE="$(command -v sqlite3)" || { echo "profile-test.sh: sqlite3 must be on PATH" >&2; exit 1; }
export YOLO_SQLITE
export YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh"
export YOLO_MOUNT_HELPERS="$SCRIPT_DIR/../yolo/mounts.sh"

FAILURES=0
TESTS_RUN=0
WORKDIR="$(cd -P -- "$(mktemp -d)" && pwd -P)"
trap 'rm -rf "$WORKDIR"' EXIT
TEST_SANDBOX_ENTRYPOINT="$WORKDIR/yolo-sandbox-entrypoint"
cp "$SCRIPT_DIR/../yolo/sandbox-entrypoint.sh" "$TEST_SANDBOX_ENTRYPOINT"
chmod +x "$TEST_SANDBOX_ENTRYPOINT"
export YOLO_SANDBOX_ENTRYPOINT="$TEST_SANDBOX_ENTRYPOINT"
PROJECT_DIR="$WORKDIR/project"
FAKE_HOME="$WORKDIR/home"
mkdir -p "$PROJECT_DIR" "$FAKE_HOME"

assert_eq() {
  local desc="$1" expected="$2" actual="$3"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ "$expected" != "$actual" ]]; then
    echo "FAIL: $desc -- expected [$expected], got [$actual]"
    FAILURES=$((FAILURES + 1))
  fi
}
assert_contains() {
  local desc="$1" haystack="$2" needle="$3"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ "$haystack" != *"$needle"* ]]; then
    echo "FAIL: $desc -- expected output to contain [$needle]"
    FAILURES=$((FAILURES + 1))
  fi
}
assert_not_contains() {
  local desc="$1" haystack="$2" needle="$3"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ "$haystack" == *"$needle"* ]]; then
    echo "FAIL: $desc -- expected output NOT to contain [$needle]"
    FAILURES=$((FAILURES + 1))
  fi
}
assert_zero() {
  local desc="$1" status="$2"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ "$status" -ne 0 ]]; then
    echo "FAIL: $desc -- expected exit 0, got $status"
    FAILURES=$((FAILURES + 1))
  fi
}
assert_nonzero() {
  local desc="$1" status="$2"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ "$status" -eq 0 ]]; then
    echo "FAIL: $desc -- expected non-zero exit, got 0"
    FAILURES=$((FAILURES + 1))
  fi
}
# Octal file mode, portable across GNU (stat -c) and BSD/macOS (stat -f) stat.
_mode() { stat -c '%a' "$1" 2>/dev/null || stat -f '%Lp' "$1" 2>/dev/null; }

run_script() {
  # These cases exit before sandbox execution.
  OUT="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" bash "$SCRIPT" "$@" 2>&1)"
  STATUS=$?
}

# Source through the pre-exec helpers while excluding dispatch and exec.
PREFIX="$WORKDIR/prefix.sh"
awk '/^yolo_exec_agent\(\) \{/{exit} {print}' "$SCRIPT" > "$PREFIX"

render_profile() {
  (cd "$PROJECT_DIR" && HOME="$FAKE_HOME" bash -c \
    'source "$1" cmd true; prepare_path_grants && _render_yolo_rules "$2" "$3"' _ "$PREFIX" "$@")
}
render_profile_cli() {
  (cd "$PROJECT_DIR" && HOME="$FAKE_HOME" bash -c \
    'p="$1"; shift; source "$p" "$@"; prepare_path_grants && _render_yolo_rules "$PROFILE" "$PWD"' _ "$PREFIX" "$@")
}
dump_state() {
  (cd "$PROJECT_DIR" && HOME="$FAKE_HOME" bash -c '
     p="$1"; shift; source "$p"
     echo "PROFILE=${PROFILE:-}"
     echo "CLAUDE_CONFIG_DIR=${CLAUDE_CONFIG_DIR:-<unset>}"
     echo "CODEX_HOME=${CODEX_HOME:-<unset>}"
     echo "PI_PROFILE_DIR=${PI_PROFILE_DIR:-<unset>}"
   ' _ "$PREFIX" "$@")
}
source_guard() {
  local dir="$1" home="$2"; shift 2
  OUT="$(cd "$dir" && HOME="$home" bash -c 'source "$1" cmd true' _ "$PREFIX" "$@" 2>&1)"
  STATUS=$?
}

# ── usage / dispatch (exit before exec) ─────────────────────────────────────
run_script
assert_nonzero "no args exits non-zero" "$STATUS"
assert_contains "no args prints usage" "$OUT" "Usage: yolo-darwin"
run_script --help
assert_zero "--help exits zero" "$STATUS"
run_script bogus
assert_nonzero "unknown subcommand exits non-zero" "$STATUS"
assert_contains "unknown subcommand names the rejected tool" "$OUT" 'Unknown tool: bogus'
run_script --profile .. cmd true
assert_nonzero "invalid profile '..' exits non-zero" "$STATUS"
assert_contains "invalid profile '..' reports charset error" "$OUT" "invalid profile name"

# ── profile management (host-side, exits before exec) ───────────────────────
mkdir -p "$FAKE_HOME/.config/yolo/alpha/claude" "$FAKE_HOME/.config/yolo/beta"
: > "$FAKE_HOME/.config/yolo/not-a-profile"
run_script --list-profiles
assert_zero "--list-profiles exits zero" "$STATUS"
assert_eq "--list-profiles prints profile dir names, sorted" $'alpha\nbeta' "$OUT"
OUT="$(cd "$FAKE_HOME" && HOME="$FAKE_HOME" bash "$SCRIPT" --list-profiles 2>&1)"
assert_eq "--list-profiles works from \$HOME" $'alpha\nbeta' "$OUT"
run_script --list-profiles claude
assert_nonzero "--list-profiles rejects a trailing subcommand" "$STATUS"
run_script --delete-profile beta </dev/null
assert_zero "--delete-profile moves to backup without prompting" "$STATUS"
assert_eq "--delete-profile removes the profile from ~/.config/yolo" "no" "$([[ -e "$FAKE_HOME/.config/yolo/beta" ]] && echo yes || echo no)"
BACKUPS=("$FAKE_HOME/.local/share/yolo/deleted-profiles"/beta-*)
assert_eq "--delete-profile leaves exactly one backup" "1" "${#BACKUPS[@]}"
assert_contains "--delete-profile reports the backup path" "$OUT" "${BACKUPS[0]}"
mkdir -p "$FAKE_HOME/.config/yolo/beta"
OUT="$(cd "$PROJECT_DIR" && printf 'n\n' | HOME="$FAKE_HOME" bash "$SCRIPT" --delete-profile beta --purge 2>&1)"; STATUS=$?
assert_nonzero "declined --purge exits non-zero" "$STATUS"
assert_eq "declined --purge keeps the profile" "yes" "$([[ -d "$FAKE_HOME/.config/yolo/beta" ]] && echo yes || echo no)"
OUT="$(cd "$PROJECT_DIR" && printf 'y\n' | HOME="$FAKE_HOME" bash "$SCRIPT" --delete-profile beta --purge 2>&1)"; STATUS=$?
assert_zero "confirmed --purge exits zero" "$STATUS"
assert_eq "confirmed --purge removes the profile" "no" "$([[ -e "$FAKE_HOME/.config/yolo/beta" ]] && echo yes || echo no)"
run_script --purge cmd true
assert_nonzero "--purge without --delete-profile exits non-zero" "$STATUS"
OUT="$(cd "$PROJECT_DIR" && printf 'y\n' | HOME="$FAKE_HOME" bash "$SCRIPT" --delete-profile beta 2>&1)"; STATUS=$?
assert_nonzero "--delete-profile of a missing profile exits non-zero" "$STATUS"
assert_contains "--delete-profile of a missing profile names it" "$OUT" "profile 'beta' does not exist"
OUT="$(cd "$PROJECT_DIR" && printf 'y\n' | HOME="$FAKE_HOME" bash "$SCRIPT" --delete-profile .. 2>&1)"; STATUS=$?
assert_nonzero "--delete-profile with an invalid name exits non-zero" "$STATUS"
assert_eq "--delete-profile with an invalid name leaves siblings" "yes" "$([[ -d "$FAKE_HOME/.config/yolo/alpha" ]] && echo yes || echo no)"
CS_SRC="$FAKE_HOME/.config/yolo/cs-src"
CS_DST="$FAKE_HOME/.config/yolo/cs-dst"
mkdir -p "$CS_SRC/claude/projects/-p/memory" "$CS_SRC/codex/sessions/2026" "$CS_SRC/pi/sessions/--p--" \
  "$CS_DST/claude/projects/-p" "$CS_DST/codex"
printf 'src\n' > "$CS_SRC/claude/projects/-p/s1.jsonl"
printf 'new\n' > "$CS_SRC/claude/projects/-p/s3.jsonl"
printf 'mem\n' > "$CS_SRC/claude/projects/-p/memory/MEMORY.md"
printf 'dst\n' > "$CS_DST/claude/projects/-p/s1.jsonl"
printf 'a\n' > "$CS_SRC/codex/sessions/2026/rollout-a.jsonl"
printf 'x\n' > "$CS_SRC/pi/sessions/--p--/x.jsonl"
"$YOLO_SQLITE" "$CS_DST/codex/state_5.sqlite" \
  "CREATE TABLE backfill_state (id INTEGER PRIMARY KEY, status TEXT NOT NULL, last_watermark TEXT, last_success_at INTEGER, updated_at INTEGER NOT NULL);
   INSERT INTO backfill_state VALUES (1, 'complete', 'sessions/x', 1, 1);"
run_script --copy-sessions claude:cs-src:cs-dst
assert_zero "--copy-sessions claude exits zero" "$STATUS"
assert_eq "--copy-sessions claude keeps DST's shared session" "dst" "$(cat "$CS_DST/claude/projects/-p/s1.jsonl")"
assert_eq "--copy-sessions claude copies new sessions" "new" "$(cat "$CS_DST/claude/projects/-p/s3.jsonl" 2>&1)"
assert_eq "--copy-sessions claude skips project memory" "no" "$([[ -e "$CS_DST/claude/projects/-p/memory" ]] && echo yes || echo no)"
run_script --copy-sessions codex:cs-src:cs-dst
assert_zero "--copy-sessions codex exits zero" "$STATUS"
assert_eq "--copy-sessions codex copies rollouts" "a" "$(cat "$CS_DST/codex/sessions/2026/rollout-a.jsonl" 2>&1)"
assert_eq "--copy-sessions codex re-arms the backfill" "pending|" \
  "$("$YOLO_SQLITE" "$CS_DST/codex/state_5.sqlite" "SELECT status || '|' || ifnull(last_watermark, '') FROM backfill_state")"
run_script --copy-sessions pi:cs-src:cs-dst
assert_zero "--copy-sessions pi exits zero" "$STATUS"
assert_eq "--copy-sessions pi copies sessions" "x" "$(cat "$CS_DST/pi/sessions/--p--/x.jsonl" 2>&1)"
run_script --copy-sessions codex:cs-src:cs-src
assert_nonzero "--copy-sessions onto the same profile exits non-zero" "$STATUS"
run_script --copy-sessions codex:cs-src:missing
assert_nonzero "--copy-sessions into a missing profile exits non-zero" "$STATUS"
rm -rf "$FAKE_HOME/.config/yolo" "$FAKE_HOME/.local"
run_script --work cmd true
assert_nonzero "unknown flag exits non-zero" "$STATUS"
assert_contains "unknown flag is reported by name" "$OUT" "Unknown flag: --work"

# ── generated policy ─────────────────────────────────────────────────────────
RENDERED="$(render_profile foo /tmp/x)"
GOLDEN="$(cat "$GOLDEN_FILE" 2>/dev/null || true)"
assert_eq "rendered foo profile matches testdata/profile-foo.sb" "$GOLDEN" "$RENDERED"
mkdir -p "$FAKE_HOME/.agents"
RENDERED_AGENTS="$(render_profile foo /tmp/x)"
assert_contains "allows ~/.agents read-only" "$RENDERED_AGENTS" \
  $'(allow file-read* file-read-metadata\n    (literal "'"$FAKE_HOME/.agents"$'")\n    (subpath "'"$FAKE_HOME/.agents"$'"))'

DECL_RO="$WORKDIR/declarative-ro"
DECL_RW="$WORKDIR/declarative-rw"
CLI_RO="$WORKDIR/cli-ro"
CLI_RW="$WORKDIR/cli-rw"
SSH_TARGET="$WORKDIR/ssh-key-target"
SSH_LINK="$WORKDIR/ssh-key"
PODMAN_SOCKET_TARGET="$WORKDIR/runtime/podman/podman-machine-default-api.sock"
PODMAN_SOCKET_LINK="$FAKE_HOME/.local/share/containers/podman/machine/podman.sock"
PODMAN_SOCKET_URI="unix://$PODMAN_SOCKET_LINK"
mkdir -p \
  "$DECL_RO" \
  "$DECL_RW" \
  "$CLI_RO" \
  "$CLI_RW" \
  "$(dirname "$PODMAN_SOCKET_TARGET")" \
  "$(dirname "$PODMAN_SOCKET_LINK")"
printf private-key > "$SSH_TARGET"
ln -s "$SSH_TARGET" "$SSH_LINK"
"$_python_path" - "$PODMAN_SOCKET_TARGET" <<'PY'
import socket
import sys

sock = socket.socket(socket.AF_UNIX)
sock.bind(sys.argv[1])
sock.close()
PY
ln -s "$PODMAN_SOCKET_TARGET" "$PODMAN_SOCKET_LINK"
DECL_MOUNTS="$($_jq_path -nc --arg ro "$DECL_RO" --arg ssh "$SSH_LINK" --arg rw "$DECL_RW" \
  '[{path:$ro,access:"ro",tags:[]},{path:$ssh,access:"ro",tags:[]},{path:$rw,access:"rw",tags:[]}]')"
RENDERED_PATHS="$(YOLO_MOUNTS_JSON="$DECL_MOUNTS" \
  render_profile_cli --profile foo --ro "$CLI_RO" --rw "$CLI_RW" cmd true)"
assert_contains "declarative read-only path receives only read operations" "$RENDERED_PATHS" \
  $'(allow file-read* file-read-metadata\n    (literal "'"$DECL_RO"$'")\n    (subpath "'"$DECL_RO"$'"))'
assert_contains "CLI read-only path receives only read operations" "$RENDERED_PATHS" \
  $'(allow file-read* file-read-metadata\n    (literal "'"$CLI_RO"$'")\n    (subpath "'"$CLI_RO"$'"))'
assert_contains "declarative read-write path receives write operations" "$RENDERED_PATHS" \
  $'(allow file-read* file-write* file-write-create file-read-metadata file-ioctl\n    (literal "'"$DECL_RW"$'")\n    (subpath "'"$DECL_RW"$'"))'
assert_contains "CLI read-write path receives write operations" "$RENDERED_PATHS" \
  $'(allow file-read* file-write* file-write-create file-read-metadata file-ioctl\n    (literal "'"$CLI_RW"$'")\n    (subpath "'"$CLI_RW"$'"))'
assert_contains "declared SSH-key symlink receives read access" "$RENDERED_PATHS" "(literal \"$SSH_LINK\")"
assert_contains "declared SSH-key target receives read access" "$RENDERED_PATHS" "(literal \"$SSH_TARGET\")"

# Seatbelt is last-match-wins, so ad-hoc CLI grants must render after every
# declarative grant — including declarative read-write ones.
grant_line() {
  printf '%s\n' "$RENDERED_PATHS" | grep -n -F -- "(literal \"$1\")" | tail -1 | cut -d: -f1
}
assert_grant_after() {
  local desc="$1" later_access="$2" later_path="$3" earlier_access="$4" earlier_path="$5"
  local later_idx earlier_idx
  later_idx="$(grant_line "$later_path")"
  earlier_idx="$(grant_line "$earlier_path")"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ -z "$later_idx" || -z "$earlier_idx" || "$later_idx" -le "$earlier_idx" ]]; then
    echo "FAIL: $desc -- expected $later_access $later_path ($later_idx) after $earlier_access $earlier_path ($earlier_idx)"
    FAILURES=$((FAILURES + 1))
  fi
}
assert_grant_after "CLI read-only grant follows the declarative read-only grant" \
  ro "$CLI_RO" ro "$DECL_RO"
assert_grant_after "CLI read-only grant follows the declarative read-write grant" \
  ro "$CLI_RO" rw "$DECL_RW"
assert_grant_after "CLI read-write grant follows the CLI read-only grant that preceded it" \
  rw "$CLI_RW" ro "$CLI_RO"

# Declarative grants outrank the profile-specific re-grants they may overlap.
PROFILE_REGRANT_LINE="$(printf '%s\n' "$RENDERED_PATHS" \
  | grep -n -F -- '(subpath (string-append (param "HOME_DIR") "/.config/yolo/foo/pi")))' | tail -1 | cut -d: -f1)"
DECL_RO_LINE="$(grant_line "$DECL_RO")"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ -z "$PROFILE_REGRANT_LINE" || -z "$DECL_RO_LINE" || "$DECL_RO_LINE" -le "$PROFILE_REGRANT_LINE" ]]; then
  echo "FAIL: declarative grant follows the active-profile re-grant -- expected declarative ($DECL_RO_LINE) after profile ($PROFILE_REGRANT_LINE)"
  FAILURES=$((FAILURES + 1))
fi

# The upstream base grants ~/.config/mcp read access; no sandboxed agent reads
# it, so yolo denies it in every profile, before any configured grant (which
# may still re-grant it explicitly).
MCP_DENY=$'(deny file-read*\n    (subpath (string-append (param "HOME_DIR") "/.config/mcp")))'
assert_contains "default: denies upstream ~/.config/mcp grant" "$(render_profile "" /tmp/x)" "$MCP_DENY"
MCP_DENY_LINE="$(printf '%s\n' "$RENDERED_PATHS" \
  | grep -n -F -- '"/.config/mcp")))' | tail -1 | cut -d: -f1)"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ -z "$MCP_DENY_LINE" || -z "$DECL_RO_LINE" || "$DECL_RO_LINE" -le "$MCP_DENY_LINE" ]]; then
  echo "FAIL: configured grants follow the ~/.config/mcp deny -- expected declarative ($DECL_RO_LINE) after deny ($MCP_DENY_LINE)"
  FAILURES=$((FAILURES + 1))
fi

RENDERED_DEFAULT="$(render_profile '' /tmp/x)"
assert_contains "default: allows real ~/.claude" "$RENDERED_DEFAULT" '(subpath (string-append (param "HOME_DIR") "/.claude"))'
assert_contains "default: allows real ~/.pi" "$RENDERED_DEFAULT" '(subpath (string-append (param "HOME_DIR") "/.pi"))'
assert_not_contains "default: no per-profile yolo/<name> re-allow" "$RENDERED_DEFAULT" '(param "HOME_DIR") "/.config/yolo/'
assert_not_contains "default: no real-home deny (uses the real homes directly)" "$RENDERED_DEFAULT" 'Library/Caches/claude-cli-nodejs'
assert_not_contains "default: no pi shared-asset re-allow block" "$RENDERED_DEFAULT" '/.pi/agent/settings.json'

RENDERED_ESC="$(render_profile foo '/tmp/a"b\c')"
assert_contains "\$PWD with special chars is escaped for SBPL" "$RENDERED_ESC" '(subpath "/tmp/a\"b\\c")'

# ── profile -> dir resolution (named profile: 700 dirs; default: real homes) ─
DUMP="$(dump_state --profile foo cmd true)"
assert_contains "named: CLAUDE_CONFIG_DIR under yolo/foo/claude" "$DUMP" "CLAUDE_CONFIG_DIR=$FAKE_HOME/.config/yolo/foo/claude"
assert_contains "named: CODEX_HOME under yolo/foo/codex" "$DUMP" "CODEX_HOME=$FAKE_HOME/.config/yolo/foo/codex"
assert_contains "named: PI_PROFILE_DIR under yolo/foo/pi" "$DUMP" "PI_PROFILE_DIR=$FAKE_HOME/.config/yolo/foo/pi"
assert_eq "named: CLAUDE_CONFIG_DIR created mode 700" "700" "$(_mode "$FAKE_HOME/.config/yolo/foo/claude")"
assert_eq "named: CODEX_HOME created mode 700" "700" "$(_mode "$FAKE_HOME/.config/yolo/foo/codex")"
assert_eq "named: pi dir created mode 700" "700" "$(_mode "$FAKE_HOME/.config/yolo/foo/pi")"

DUMP_DEFAULT="$(dump_state cmd true)"
assert_contains "default: CLAUDE_CONFIG_DIR unset" "$DUMP_DEFAULT" "CLAUDE_CONFIG_DIR=<unset>"
assert_contains "default: CODEX_HOME unset" "$DUMP_DEFAULT" "CODEX_HOME=<unset>"
assert_contains "default: PI_PROFILE_DIR is the real ~/.pi" "$DUMP_DEFAULT" "PI_PROFILE_DIR=$FAKE_HOME/.pi"

# ── stand-in sandbox adapters and agent ─────────────────────────────────────
FAKE_BIN="$WORKDIR/fake-bin"
mkdir -p "$FAKE_BIN"
# The generated script, rather than this test process, expands its positional parameters.
# shellcheck disable=SC2016
# These single-quoted lines are generated script source, not expressions here.
# shellcheck disable=SC2016
printf '%s\n' \
  "#!$_bash_path" \
  'if [[ "${1:-}" == "--write-base-profile" ]]; then printf "(version 1)\n"; exit 0; fi' \
  'while [[ $# -gt 0 ]]; do' \
  '  if [[ "$1" == "--append-system-prompt" ]]; then' \
  '    printf "prompt<<%s>>\n" "$2"' \
  '    shift 2' \
  '  else' \
  '    shift' \
  '  fi' \
  'done' \
  'env | sed -n "/^YOLO_/s/=.*//p" | sort' > "$FAKE_BIN/prompt-sandbox"
# shellcheck disable=SC2016
printf '%s\n' \
  "#!$_bash_path" \
  'if [[ "${1:-}" == "--write-base-profile" ]]; then printf "(version 1)\n"; exit 0; fi' \
  '[[ -n "${CAPTURE_ARGS_FILE:-}" ]] && printf "%s\n" "$@" > "$CAPTURE_ARGS_FILE"' \
  '[[ -n "${CAPTURE_POINTERS_FILE:-}" ]] && printf "%s\n%s\n" "${YOLO_SECRETS_FILE:-}" "${YOLO_SANDBOX_HOOKS_FILE:-}" > "$CAPTURE_POINTERS_FILE"' \
  'previous=' \
  'for arg in "$@"; do' \
  '  if [[ "$previous" == "--use-profile" && -n "${CAPTURE_PROFILE_FILE:-}" ]]; then cp "$arg" "$CAPTURE_PROFILE_FILE"; break; fi' \
  '  previous="$arg"' \
  'done' \
  'while [[ $# -gt 0 && "$1" != "--" ]]; do shift; done' \
  '[[ "${1:-}" == "--" ]] && shift' \
  'exec "$@"' > "$FAKE_BIN/capture-sandbox"
# shellcheck disable=SC2016
printf '%s\n' \
  "#!$_bash_path" \
  'printf "DECLARED=%s\n" "${DECLARED:-<unset>}"' \
  'printf "ORDER=%s\n" "${ORDER:-<unset>}"' \
  'printf "SECRET_VALUE=%s\n" "${SECRET_VALUE:-<unset>}"' \
  'printf "GH_TOKEN=%s\n" "${GH_TOKEN:-<unset>}"' \
  'printf "HOST_ONLY=%s\n" "${HOST_ONLY:-<unset>}"' \
  'printf "CLAUDE_CODE_SANDBOXED=%s\n" "${CLAUDE_CODE_SANDBOXED:-<unset>}"' \
  'printf "TERMINFO_DIRS=%s\n" "${TERMINFO_DIRS:-<unset>}"' \
  'printf "NIX_LD=%s\n" "${NIX_LD:-<unset>}"' \
  'printf "NIX_CONFIG=%s\n" "${NIX_CONFIG:-<unset>}"' \
  'printf "SMIND_CODEGRAPH_DISABLED=%s\n" "${SMIND_CODEGRAPH_DISABLED:-<unset>}"' \
  'printf "SANDBOX_HOOK=%s\n" "${SANDBOX_HOOK:-<unset>}"' \
  'printf "SHELL_HOOK=%s\n" "${SHELL_HOOK:-<unset>}"' \
  'printf "CMD_HOOK=%s\n" "${CMD_HOOK:-<unset>}"' \
  'printf "DISABLED_HOOK=%s\n" "${DISABLED_HOOK:-<unset>}"' \
  'printf "DOCKER_HOST=%s\n" "${DOCKER_HOST:-<unset>}"' \
  'printf "CONTAINER_HOST=%s\n" "${CONTAINER_HOST:-<unset>}"' \
  'printf "EXTRA_TOOL=%s\n" "$(command -v yolo-extra-tool || printf missing)"' \
  'env | sed -n "/^YOLO_/s/=.*//p" | sort' > "$FAKE_BIN/pi"
chmod +x \
  "$FAKE_BIN/prompt-sandbox" \
  "$FAKE_BIN/capture-sandbox" \
  "$FAKE_BIN/pi"

# The launcher runs agy with its own HOME only after Seatbelt has been selected.
AGY_MANAGED="$WORKDIR/agy-managed"
AGY_RULE='fixture Antigravity rule'
AGY_BACKING="$FAKE_HOME/.config/yolo/agy-fixture/agy/home"
mkdir -p "$AGY_MANAGED" "$FAKE_HOME/.gemini/config"
printf '%s\n' "$AGY_RULE" > "$AGY_MANAGED/AGENTS.md"
printf '{}\n' > "$FAKE_HOME/.gemini/config/mcp_config.json"
printf '%s\n' "#!$_bash_path" \
  'printf "%s\n" "$HOME" "$XDG_CONFIG_HOME" "${AGY_CLI_FORCE_FILE_TOKEN_STORAGE-unset}" "$@"' \
  > "$FAKE_BIN/agy"
chmod +x "$FAKE_BIN/agy"
run_agy() {
  (cd "$PROJECT_DIR" && HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" \
    YOLO_AGY_MANAGED_ASSETS="$AGY_MANAGED" YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    bash "$SCRIPT" --env "CAPTURE_PROFILE_FILE=$WORKDIR/agy-seatbelt" "$@" agy --model 'two words')
}
AGY_CFG_JSON='{"colorScheme":"dark","runningLightSpeed":"off","showTips":false}'
AGY_PWD_REAL="$(cd -P -- "$PROJECT_DIR" && pwd -P)"
OUT="$(YOLO_AGY_SETTINGS_JSON="$AGY_CFG_JSON" run_agy --profile agy-fixture --env AGY_CLI_FORCE_FILE_TOKEN_STORAGE=0)"
assert_zero "named agy reaches the sandbox child" "$?"
AGY_SETTINGS_ARG="$(printf '%s\n' "$OUT" | awk '$0 == "--settings" { getline; print; exit }')"
assert_eq "named agy gets its own HOME, file OAuth, permission skip, and argv boundaries" \
  "$AGY_BACKING"$'\n'"$AGY_BACKING/.config"$'\n1\n--dangerously-skip-permissions\n--settings\n'"$AGY_SETTINGS_ARG"$'\n--model\ntwo words' "$OUT"
TESTS_RUN=$((TESTS_RUN + 1))
if ! "$YOLO_JQ" -e --arg pwd "$AGY_PWD_REAL" '
  .toolPermission == "always-proceed"
  and .allowNonWorkspaceAccess == true
  and .artifactReviewPolicy == "always-proceed"
  and .enableTerminalSandbox == false
  and .colorScheme == "dark"
  and .runningLightSpeed == "off"
  and .showTips == false
  and (.trustedWorkspaces | index($pwd) != null)
' <<< "$AGY_SETTINGS_ARG" >/dev/null 2>&1; then
  echo "FAIL: named agy darwin --settings payload unexpected: [$AGY_SETTINGS_ARG]"
  FAILURES=$((FAILURES + 1))
fi
assert_eq "named agy receives the managed rule" "$AGY_RULE" "$(<"$AGY_BACKING/.gemini/config/AGENTS.md")"
assert_nonzero "named agy does not import unmanaged native MCP settings" "$(test -e "$AGY_BACKING/.gemini/config/mcp_config.json"; echo $?)"
assert_contains "named agy Seatbelt grants the selected home" "$(<"$WORKDIR/agy-seatbelt")" "(subpath \"$AGY_BACKING\")"
assert_contains "named agy Seatbelt masks the native Gemini tree" "$(<"$WORKDIR/agy-seatbelt")" '"HOME_DIR") "/.gemini"'
OUT="$(YOLO_MANAGED_CONFIG_HOME="$WORKDIR/managed-home" YOLO_AGY_SETTINGS_JSON="$AGY_CFG_JSON" run_agy)"
assert_zero "default agy reaches the sandbox child" "$?"
AGY_DEFAULT_SETTINGS="$(printf '%s\n' "$OUT" | awk '$0 == "--settings" { getline; print; exit }')"
assert_eq "default agy keeps the real home, native credential selection, and permission skip" \
  "$FAKE_HOME"$'\n'"$FAKE_HOME/.config"$'\nunset\n--dangerously-skip-permissions\n--settings\n'"$AGY_DEFAULT_SETTINGS"$'\n--model\ntwo words' "$OUT"
TESTS_RUN=$((TESTS_RUN + 1))
if ! "$YOLO_JQ" -e --arg pwd "$AGY_PWD_REAL" '
  .toolPermission == "always-proceed"
  and .allowNonWorkspaceAccess == true
  and .artifactReviewPolicy == "always-proceed"
  and .enableTerminalSandbox == false
  and (.trustedWorkspaces | index($pwd) != null)
  and (has("colorScheme") | not)
' <<< "$AGY_DEFAULT_SETTINGS" >/dev/null 2>&1; then
  echo "FAIL: default agy darwin --settings with configureDefaultProfile=false unexpected: [$AGY_DEFAULT_SETTINGS]"
  FAILURES=$((FAILURES + 1))
fi
assert_contains "default agy Seatbelt grants the CLI store" "$(<"$WORKDIR/agy-seatbelt")" "(subpath \"$FAKE_HOME/.gemini/antigravity-cli\")"
assert_not_contains "default agy Seatbelt does not grant all Gemini state" "$(<"$WORKDIR/agy-seatbelt")" "(subpath \"$FAKE_HOME/.gemini\")"
OUT="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" \
  YOLO_AGY_MANAGED_ASSETS="$AGY_MANAGED" YOLO_AGY_SETTINGS_JSON="$AGY_CFG_JSON" YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
  bash "$SCRIPT" --env "CAPTURE_PROFILE_FILE=$WORKDIR/agy-seatbelt" --profile agy-fixture agy --settings '{"colorScheme":"light","trustedWorkspaces":["/extra/dir"]}' --model 'two words')"
assert_zero "darwin agy merges explicit user --settings" "$?"
assert_eq "darwin agy passes only one --settings flag after merge" "1" "$(printf '%s\n' "$OUT" | grep -c -x -- '--settings')"
AGY_MERGED_ARG="$(printf '%s\n' "$OUT" | awk '$0 == "--settings" { getline; print; exit }')"
TESTS_RUN=$((TESTS_RUN + 1))
if ! "$YOLO_JQ" -e --arg pwd "$AGY_PWD_REAL" '
  .colorScheme == "light"
  and .runningLightSpeed == "off"
  and (.trustedWorkspaces | index($pwd) != null and index("/extra/dir") != null)
' <<< "$AGY_MERGED_ARG" >/dev/null 2>&1; then
  echo "FAIL: darwin merged agy --settings payload unexpected: [$AGY_MERGED_ARG]"
  FAILURES=$((FAILURES + 1))
fi
mkdir -p "$FAKE_HOME/.config/yolo/agy-link"
ln -s "$AGY_BACKING" "$FAKE_HOME/.config/yolo/agy-link/agy"
OUT="$(run_agy --profile agy-link 2>&1)"
assert_nonzero "agy refuses a profile redirect" "$?"
assert_not_contains "agy refuses a redirect before the child executes" "$OUT" 'two words'

# ── custom system prompt ──
PROMPT_JSON='[{"target":"claude","tags":[],"prompt":"claude only"},{"target":"*","tags":["gpu"],"prompt":"shared line"},{"target":"*","tags":["audio"],"prompt":"audio line"},{"target":"pi","tags":[],"prompt":"pi only"}]'
run_prompt_exec() {
  OUT="$(
    cd "$PROJECT_DIR" &&
      HOME="$FAKE_HOME" \
      YOLO_PROMPT_JSON="$PROMPT_JSON" \
      YOLO_TEST_SENTINEL=present \
      YOLO_SANDBOX_EXEC="$FAKE_BIN/prompt-sandbox" \
      bash "$SCRIPT" "$@" 2>&1
  )"
  STATUS=$?
}

run_prompt_exec claude
assert_zero "claude launch with custom prompt succeeds" "$STATUS"
assert_contains "claude receives targeted and shared prompt fragments" "$OUT" $'prompt<<claude only\n\nshared line\n\naudio line>>'
assert_not_contains "claude excludes pi-targeted prompt fragments" "$OUT" "pi only"
# Orchestration variables must stop at the launcher boundary.
assert_not_contains "confined child excludes orchestration variables except profile marker" \
  "$(printf '%s\n' "$OUT" | grep -Ev '^YOLO_(NAMED_PROFILE|CLIPBOARD_SOCK)$')" "YOLO_"
run_prompt_exec pi
assert_zero "pi launch with custom prompt succeeds" "$STATUS"
assert_contains "pi receives shared and targeted prompt fragments" "$OUT" $'prompt<<shared line\n\naudio line\n\npi only>>'
assert_not_contains "pi excludes claude-targeted prompt fragments" "$OUT" "claude only"
run_prompt_exec --disable=unused,gpu --disable=audio claude
assert_zero "claude launch with disabled prompt tags succeeds" "$STATUS"
assert_contains "repeatable and comma-separated disable tags preserve untagged fragments" "$OUT" "prompt<<claude only>>"
assert_not_contains "disabled gpu prompt fragment is excluded" "$OUT" "shared line"
assert_not_contains "disabled audio prompt fragment is excluded" "$OUT" "audio line"
run_prompt_exec --enable=display,audio --disable=audio claude
assert_zero "claude launch with enable tags succeeds" "$STATUS"
assert_not_contains "--disable beats --enable for the same tag" "$OUT" "audio line"
assert_contains "--enable leaves default-on fragments intact" "$OUT" "shared line"

# ── configured environment, secrets, packages, and hooks ─────────────────────
check_profile_env() {
  local expected="$1" out
  shift
  out="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    YOLO_SESSION_VARS=$'COMMON=shared\nMODE=global' \
    YOLO_PROFILE_CONFIG_JSON='{"":{"mounts":[],"prompts":[],"secretVars":{},"validatedVars":[],"sessionVars":{"COMMON":"shared","MODE":"unnamed"}},"work.v2":{"mounts":[],"prompts":[],"secretVars":{},"validatedVars":[],"sessionVars":{"COMMON":"shared","MODE":" x=y $HOME\\bin ","WORK_ONLY":""}},"personal":{"mounts":[],"prompts":[],"secretVars":{},"validatedVars":[],"sessionVars":{"COMMON":"shared","MODE":"personal"}}}' \
    bash "$SCRIPT" "$@" cmd "$_bash_path" -c 'printf "<%s>|<%s>|<%s>\n" "$COMMON" "$MODE" "${WORK_ONLY-unset}"' 2>&1)"
  assert_zero "profile environment ($*) launches" "$?"
  assert_eq "profile environment ($*) reaches the child" "$expected" "$out"
}
check_profile_env '<shared>|<unnamed>|<unset>'
check_profile_env '<shared>|< x=y $HOME\bin >|<>' --profile work.v2
check_profile_env '<shared>|<personal>|<unset>' --profile personal
check_profile_env '<shared>|<global>|<unset>' --profile default
check_profile_env '<shared>|<cli>|<>' -p work.v2 --env MODE=cli

EXTRA_BIN="$WORKDIR/extra-bin"
mkdir -p "$EXTRA_BIN"
printf '%s\n' "#!$_bash_path" 'exit 0' > "$EXTRA_BIN/yolo-extra-tool"
chmod +x "$EXTRA_BIN/yolo-extra-tool"
SECRET_SOURCE="$WORKDIR/secret-token"
printf '%s\n' "from-secret-file" > "$SECRET_SOURCE"
HOST_HOOK_MARKER="$WORKDIR/host-hook"
DISABLED_HOST_HOOK_MARKER="$WORKDIR/disabled-host-hook"
CAPTURE_ARGS_FILE="$WORKDIR/captured-args"
CAPTURE_POINTERS_FILE="$WORKDIR/captured-pointers"
CAPTURE_PROFILE_FILE="$WORKDIR/captured-profile"
# shellcheck disable=SC2016
HOST_HOOKS="$(
  "$_jq_path" -nc \
    --arg run "printf host > '$HOST_HOOK_MARKER'" \
    --arg skip "printf disabled > '$DISABLED_HOST_HOOK_MARKER'" \
    '[{command:$run,tags:[]},{command:$skip,tags:["skip"]}]'
)"
SANDBOX_HOOKS="$(
  "$_jq_path" -nc \
    '[{command:"export SANDBOX_HOOK=ran",tags:[]},{command:"export DISABLED_HOOK=ran",tags:["skip"]}]'
)"
SHELL_HOOKS='[{"command":"export SHELL_HOOK=ran","tags":[]}]'
CMD_HOOKS='[{"command":"export CMD_HOOK=ran","tags":[]}]'
OUT="$(
  cd "$PROJECT_DIR" &&
    unset DOCKER_HOST CONTAINER_HOST &&
    HOME="$FAKE_HOME" \
    PATH="$FAKE_BIN:$PATH" \
    CAPTURE_ARGS_FILE="$CAPTURE_ARGS_FILE" \
    CAPTURE_POINTERS_FILE="$CAPTURE_POINTERS_FILE" \
    CAPTURE_PROFILE_FILE="$CAPTURE_PROFILE_FILE" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    YOLO_SANDBOX_BIN="$EXTRA_BIN" \
    YOLO_SESSION_VARS=$'DECLARED=session\nORDER=session\nSECRET_VALUE=session' \
    YOLO_SECRET_VARS="SECRET_VALUE=$SECRET_SOURCE"$'\n'"GH_TOKEN=$SECRET_SOURCE" \
    GH_TOKEN=host-personal-token \
    HOST_ONLY=host-value \
    YOLO_PODMAN_SOCKET_PATH="$PODMAN_SOCKET_LINK" \
    YOLO_PODMAN_SOCKET_URI="$PODMAN_SOCKET_URI" \
    YOLO_PREHOOKS_JSON="$HOST_HOOKS" \
    YOLO_SANDBOX_HOOKS_JSON="$SANDBOX_HOOKS" \
    YOLO_SHELL_HOOKS_JSON="$SHELL_HOOKS" \
    YOLO_CMD_HOOKS_JSON="$CMD_HOOKS" \
    bash "$SCRIPT" --disable=skip \
      --env "CAPTURE_ARGS_FILE=$CAPTURE_ARGS_FILE" \
      --env "CAPTURE_POINTERS_FILE=$CAPTURE_POINTERS_FILE" \
      --env "CAPTURE_PROFILE_FILE=$CAPTURE_PROFILE_FILE" \
      --env ORDER=cli --env SECRET_VALUE=cli pi 2>&1
)"
STATUS=$?
assert_zero "configured environment launch succeeds" "$STATUS"
assert_contains "declarative session variable reaches agent" "$OUT" "DECLARED=session"
assert_contains "explicit --env overrides declarative session variable" "$OUT" "ORDER=cli"
assert_contains "secret file value overrides non-secret values" "$OUT" "SECRET_VALUE=from-secret-file"
assert_contains "sandbox secret overrides inherited token" "$OUT" "GH_TOKEN=from-secret-file"
assert_contains "unlisted host variable is absent" "$OUT" "HOST_ONLY=<unset>"
assert_contains "Claude workspace trust is pre-accepted inside the sandbox" "$OUT" "CLAUDE_CODE_SANDBOXED=1"
assert_contains "sandbox hook exports reach agent" "$OUT" "SANDBOX_HOOK=ran"
assert_contains "agent subcommand excludes shell hooks" "$OUT" "SHELL_HOOK=<unset>"
assert_contains "agent subcommand excludes cmd hooks" "$OUT" "CMD_HOOK=<unset>"
assert_contains "disabled sandbox hook does not run" "$OUT" "DISABLED_HOOK=<unset>"
assert_contains "Podman canonical socket URI reaches Docker clients" "$OUT" "DOCKER_HOST=unix://$PODMAN_SOCKET_TARGET"
assert_contains "Podman canonical socket URI reaches Podman clients" "$OUT" "CONTAINER_HOST=unix://$PODMAN_SOCKET_TARGET"
CAPTURED_PROFILE="$(cat "$CAPTURE_PROFILE_FILE" 2>/dev/null || true)"
assert_not_contains "Podman alias is not added to the allowlist" "$CAPTURED_PROFILE" "$PODMAN_SOCKET_LINK"
assert_contains "Podman connects to only the exact pinned path" "$CAPTURED_PROFILE" \
  "(allow network-outbound (literal \"$PODMAN_SOCKET_TARGET\"))"
assert_contains "Podman path is protected from substitution" "$CAPTURED_PROFILE" \
  $'(deny file-write*\n    (literal "'"$PODMAN_SOCKET_TARGET"'"))'
assert_contains "Podman runtime socket target receives read access" "$CAPTURED_PROFILE" "(literal \"$PODMAN_SOCKET_TARGET\")"
assert_contains "extra package bin is prepended to PATH" "$OUT" "EXTRA_TOOL=$EXTRA_BIN/yolo-extra-tool"
assert_not_contains "configured child excludes orchestration variables except profile marker" \
  "$(printf '%s\n' "$OUT" | grep -Ev '^YOLO_(NAMED_PROFILE|CLIPBOARD_SOCK)$')" "YOLO_"
assert_eq "enabled host hook runs" "host" "$(cat "$HOST_HOOK_MARKER" 2>/dev/null || true)"
assert_eq "disabled host hook does not run" "absent" "$(if [[ -e "$DISABLED_HOST_HOOK_MARKER" ]]; then echo present; else echo absent; fi)"
CAPTURED_ARGS="$(cat "$CAPTURE_ARGS_FILE" 2>/dev/null || true)"
assert_not_contains "secret value never appears in sandbox argv" "$CAPTURED_ARGS" "from-secret-file"
SECRET_TMP_PATH="$(sed -n '1p' "$CAPTURE_POINTERS_FILE" 2>/dev/null)"
HOOK_TMP_PATH="$(sed -n '2p' "$CAPTURE_POINTERS_FILE" 2>/dev/null)"
assert_contains "secret tempfile is supplied to sandbox entrypoint" "$SECRET_TMP_PATH" "yolo-darwin-secrets."
assert_contains "hook tempfile is supplied to sandbox entrypoint" "$HOOK_TMP_PATH" "yolo-darwin-hooks."
assert_eq "secret temp file is removed after launch" "absent" "$(if [[ -n "$SECRET_TMP_PATH" && -e "$SECRET_TMP_PATH" ]]; then echo present; else echo absent; fi)"
assert_eq "sandbox-hook temp file is removed after launch" "absent" "$(if [[ -n "$HOOK_TMP_PATH" && -e "$HOOK_TMP_PATH" ]]; then echo present; else echo absent; fi)"

OUT="$(
  cd "$PROJECT_DIR" &&
    HOME="$FAKE_HOME" \
    PATH="$FAKE_BIN:$PATH" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    GH_TOKEN=host-personal-token \
    HOST_ONLY=host-value \
    TERMINFO_DIRS=/test/terminfo \
    NIX_LD=/test/ld \
    NIX_CONFIG=host-only \
    bash "$SCRIPT" cmd "$FAKE_BIN/pi" 2>&1
)"
STATUS=$?
assert_zero "default-deny launch succeeds" "$STATUS"
assert_contains "inherited GH_TOKEN is absent" "$OUT" "GH_TOKEN=<unset>"
assert_contains "inherited unrelated variable is absent" "$OUT" "HOST_ONLY=<unset>"
assert_contains "terminal database is retained" "$OUT" "TERMINFO_DIRS=/test/terminfo"
assert_contains "Nix loader is retained" "$OUT" "NIX_LD=/test/ld"
assert_contains "Nix configuration is not inherited" "$OUT" "NIX_CONFIG=<unset>"

OUT="$(
  cd "$PROJECT_DIR" &&
    HOME="$FAKE_HOME" \
    PATH="$FAKE_BIN:$PATH" \
    SHELL="$FAKE_BIN/pi" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    YOLO_SANDBOX_HOOKS_JSON="$SANDBOX_HOOKS" \
    YOLO_SHELL_HOOKS_JSON="$SHELL_HOOKS" \
    YOLO_CMD_HOOKS_JSON="$CMD_HOOKS" \
    bash "$SCRIPT" shell 2>&1
)"
STATUS=$?
assert_zero "shell hook launch succeeds" "$STATUS"
assert_contains "shell subcommand selects shell hooks" "$OUT" "SHELL_HOOK=ran"
assert_contains "shell subcommand excludes sandbox hooks" "$OUT" "SANDBOX_HOOK=<unset>"
assert_contains "shell subcommand excludes cmd hooks" "$OUT" "CMD_HOOK=<unset>"

OUT="$(
  cd "$PROJECT_DIR" &&
    HOME="$FAKE_HOME" \
    PATH="$FAKE_BIN:$PATH" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    YOLO_SANDBOX_HOOKS_JSON="$SANDBOX_HOOKS" \
    YOLO_SHELL_HOOKS_JSON="$SHELL_HOOKS" \
    YOLO_CMD_HOOKS_JSON="$CMD_HOOKS" \
    bash "$SCRIPT" cmd "$FAKE_BIN/pi" 2>&1
)"
STATUS=$?
assert_zero "cmd hook launch succeeds" "$STATUS"
assert_contains "cmd subcommand selects cmd hooks" "$OUT" "CMD_HOOK=ran"
assert_contains "cmd subcommand excludes sandbox hooks" "$OUT" "SANDBOX_HOOK=<unset>"
assert_contains "cmd subcommand excludes shell hooks" "$OUT" "SHELL_HOOK=<unset>"

TARGETED_HOST_HOOKS='[{"command":"printf host-target-marker","tags":["codegraph"],"targets":["claude","codex"]}]'
TARGETED_HOOKS='[{"command":"printf codegraph-target-marker","tags":["codegraph"],"targets":["claude","codex"]},{"command":"printf shared-hook-marker","tags":[]}]'
ln -s "$FAKE_BIN/pi" "$FAKE_BIN/claude"
ln -s "$FAKE_BIN/pi" "$FAKE_BIN/codex"
for agent in claude codex pi shell cmd; do
  for disabled in "" --disable=codegraph; do
    OUT="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" \
      YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
      SMIND_CODEGRAPH_DISABLED=1 SHELL="$FAKE_BIN/pi" \
      YOLO_PREHOOKS_JSON="$TARGETED_HOST_HOOKS" YOLO_SANDBOX_HOOKS_JSON="$TARGETED_HOOKS" \
      bash "$SCRIPT" ${disabled:+"$disabled"} "$agent" "$FAKE_BIN/pi" 2>&1)"
    assert_zero "$agent targeted hook launch succeeds ($disabled)" "$?"
    if [[ "$agent" == pi ]]; then
      expected_disabled=0
      [[ -z "$disabled" ]] || expected_disabled=1
      assert_contains "Pi receives explicit codegraph disable state ($disabled)" "$OUT" "SMIND_CODEGRAPH_DISABLED=$expected_disabled"
    fi
    if [[ "$agent" != shell && "$agent" != cmd ]]; then
      assert_contains "$agent retains untargeted hooks ($disabled)" "$OUT" "shared-hook-marker"
    fi
    if [[ ( "$agent" != claude && "$agent" != codex ) || -n "$disabled" ]]; then
      assert_not_contains "$agent excludes targeted host hook ($disabled)" "$OUT" "host-target-marker"
      assert_not_contains "$agent excludes codegraph bootstrap ($disabled)" "$OUT" "codegraph-target-marker"
    else
      assert_contains "$agent retains targeted host hook" "$OUT" "host-target-marker"
      assert_contains "$agent retains codegraph bootstrap" "$OUT" "codegraph-target-marker"
    fi
  done
done

# An absent configured socket matches Linux yolo: warn, skip the grant, and do
# not advertise an unusable endpoint to Docker-compatible clients.
MISSING_PODMAN_SOCKET="$WORKDIR/missing-podman.sock"
OUT="$(
  cd "$PROJECT_DIR" &&
    unset DOCKER_HOST CONTAINER_HOST &&
    HOME="$FAKE_HOME" \
    PATH="$FAKE_BIN:$PATH" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    YOLO_PODMAN_SOCKET_PATH="$MISSING_PODMAN_SOCKET" \
    YOLO_PODMAN_SOCKET_URI="unix://$MISSING_PODMAN_SOCKET" \
    bash "$SCRIPT" pi 2>&1
)"
STATUS=$?
assert_zero "missing configured Podman socket does not prevent launch" "$STATUS"
assert_contains "missing configured Podman socket emits a warning" "$OUT" \
  "warning: podsvc-llm Podman socket not available, skipping bind: $MISSING_PODMAN_SOCKET"
assert_contains "missing configured Podman socket leaves Docker endpoint unset" "$OUT" "DOCKER_HOST=<unset>"
assert_contains "missing configured Podman socket leaves Podman endpoint unset" "$OUT" "CONTAINER_HOST=<unset>"

# ── copied HM assets ─────────────────────────────────────────────────────────
RESHARE_HOME="$WORKDIR/reshare-home"
mkdir -p \
  "$RESHARE_HOME/.claude/skills" \
  "$RESHARE_HOME/.codex/prompts" \
  "$RESHARE_HOME/.codex/skills" \
  "$RESHARE_HOME/.pi/agent/integration-agents" \
  "$RESHARE_HOME/.pi/agent/prompts" \
  "$RESHARE_HOME/.pi/agent/skills"
echo x > "$RESHARE_HOME/.claude/settings.json"
echo x > "$RESHARE_HOME/.claude/CLAUDE.md"
echo x > "$RESHARE_HOME/.codex/AGENTS.md"
printf 'model = "test"\n' > "$RESHARE_HOME/.codex/config.toml"
echo x > "$RESHARE_HOME/.codex/prompts/cq:plan.md"
echo x > "$RESHARE_HOME/.pi/agent/settings.json"
echo x > "$RESHARE_HOME/.pi/agent/APPEND_SYSTEM.md"
PI_CONFIG_FIXTURES=(models.json keybindings.json subagents-policy.json historian-defaults.json historian-chronicle-defaults.json compaction-defaults.json blabber.json)
for asset in "${PI_CONFIG_FIXTURES[@]}"; do
  printf '{"fixture":"%s"}\n' "$asset" > "$RESHARE_HOME/.pi/agent/$asset"
done
printf '{"allowedModels":null}\n' > "$RESHARE_HOME/.pi/agent/subagents-policy.json"
echo x > "$RESHARE_HOME/.pi/agent/integration-agents/reviewer.md"
echo x > "$RESHARE_HOME/.pi/agent/prompts/cq:plan.md"
run_profile_sync() {
  cd "$PROJECT_DIR" &&
    HOME="$RESHARE_HOME" \
    PATH="$FAKE_BIN:$PATH" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    bash "$SCRIPT" "$@" --profile foo cmd true 2>&1
}
OUT="$(run_profile_sync)"
STATUS=$?
assert_zero "cmd launch prepares every profile's assets" "$STATUS"
# By default the profile's config.toml is a plain copy of the main one; trust
# and file credential stores come from -c overrides on the codex command line.
assert_eq "default launch copies the Codex config verbatim" 'model = "test"' "$(cat "$RESHARE_HOME/.config/yolo/foo/codex/config.toml" 2>/dev/null)"
OUT="$(run_profile_sync --enable=codex-config)"
STATUS=$?
assert_zero "codex-config launch prepares every profile's assets" "$STATUS"
RESHARE_PROF="$RESHARE_HOME/.config/yolo/foo"
_is_real_file() { if [[ -f "$1" && ! -L "$1" ]]; then echo yes; else echo no; fi; }
_is_real_dir()  { if [[ -d "$1" && ! -L "$1" ]]; then echo yes; else echo no; fi; }
OUT="$(YOLO_PI_SHARED_ASSETS= run_profile_sync --enable=codex-config)"
assert_zero "default shared-asset launch succeeds" "$?"
for asset in "${PI_CONFIG_FIXTURES[@]}"; do
  assert_eq "default Pi $asset is copied as a real file" yes "$(_is_real_file "$RESHARE_PROF/pi/$asset")"
  cmp -s "$RESHARE_HOME/.pi/agent/$asset" "$RESHARE_PROF/pi/$asset"
  assert_zero "default Pi $asset content matches its managed source" "$?"
done
printf '{"allowedModels":[]}\n' > "$RESHARE_HOME/.pi/agent/subagents-policy.json"
OUT="$(YOLO_PI_SHARED_ASSETS= run_profile_sync --enable=codex-config)"
assert_zero "changed policy relaunch succeeds" "$?"
cmp -s "$RESHARE_HOME/.pi/agent/subagents-policy.json" "$RESHARE_PROF/pi/subagents-policy.json"
assert_zero "changed policy is refreshed on relaunch" "$?"
assert_contains "previous profile policy is backed up" "$(cat "$RESHARE_PROF/pi/subagents-policy.json.yolobak-1" 2>/dev/null)" '"allowedModels":null'
assert_eq "reshare: claude settings.json copied as a real file" "yes" "$(_is_real_file "$RESHARE_PROF/claude/settings.json")"
assert_eq "reshare: claude CLAUDE.md copied as a real file" "yes" "$(_is_real_file "$RESHARE_PROF/claude/CLAUDE.md")"
assert_eq "reshare: claude skills copied as a real dir" "yes" "$(_is_real_dir "$RESHARE_PROF/claude/skills")"
assert_eq "reshare: codex AGENTS.md copied as a real file" "yes" "$(_is_real_file "$RESHARE_PROF/codex/AGENTS.md")"
assert_eq "reshare: codex prompts copied as a real dir" "yes" "$(_is_real_dir "$RESHARE_PROF/codex/prompts")"
assert_eq "reshare: codex skills copied as a real dir" "yes" "$(_is_real_dir "$RESHARE_PROF/codex/skills")"
assert_eq "reshare: pi settings.json copied as a real file" "yes" "$(_is_real_file "$RESHARE_PROF/pi/settings.json")"
assert_eq "reshare: pi appended system prompt copied as a real file" "yes" "$(_is_real_file "$RESHARE_PROF/pi/APPEND_SYSTEM.md")"
assert_eq "reshare: integration-provided Pi assets copied as a real dir" "yes" "$(_is_real_dir "$RESHARE_PROF/pi/integration-agents")"
assert_eq "reshare: pi prompts copied as a real dir" "yes" "$(_is_real_dir "$RESHARE_PROF/pi/prompts")"
assert_eq "reshare: pi skills copied as a real dir" "yes" "$(_is_real_dir "$RESHARE_PROF/pi/skills")"
assert_eq "reshare: copied content matches the source" "x" "$(cat "$RESHARE_PROF/codex/AGENTS.md")"
assert_eq "reshare: copied Codex prompt content matches the source" "x" "$(cat "$RESHARE_PROF/codex/prompts/cq:plan.md" 2>/dev/null)"
assert_contains "cmd launch materializes Codex profile config" "$(cat "$RESHARE_PROF/codex/config.toml" 2>/dev/null)" 'model = "test"'
assert_contains "cmd launch trusts the launch directory" "$(cat "$RESHARE_PROF/codex/config.toml" 2>/dev/null)" "[projects.\"$PROJECT_DIR\"]"

# A profile launched once into a directory it already trusts must still pick up
# later changes to the main config.
printf 'model = "test"\nmain-profile-edit = true\n' > "$RESHARE_HOME/.codex/config.toml"
OUT="$(run_profile_sync --enable=codex-config)"
STATUS=$?
assert_zero "relaunch into a trusted directory succeeds" "$STATUS"
assert_contains "relaunch re-syncs the Codex profile config with the main profile" \
  "$(cat "$RESHARE_PROF/codex/config.toml" 2>/dev/null)" 'main-profile-edit = true'
assert_contains "relaunch keeps trusting the launch directory" \
  "$(cat "$RESHARE_PROF/codex/config.toml" 2>/dev/null)" "[projects.\"$PROJECT_DIR\"]"
assert_contains "relaunch keeps the file-backed CLI credential store" \
  "$(cat "$RESHARE_PROF/codex/config.toml" 2>/dev/null)" 'cli_auth_credentials_store = "file"'
assert_contains "relaunch keeps the file-backed MCP credential store" \
  "$(cat "$RESHARE_PROF/codex/config.toml" 2>/dev/null)" 'mcp_oauth_credentials_store = "file"'
assert_eq "reshare: initial copy does not create a backup" "absent" "$(if [[ -e "$RESHARE_PROF/claude/settings.json.yolobak-1" ]]; then echo present; else echo absent; fi)"

echo sentinel > "$RESHARE_PROF/claude/settings.json"
echo user-prompt > "$RESHARE_PROF/codex/prompts/cq:plan.md"
echo user-only > "$RESHARE_PROF/codex/prompts/user.md"
OUT="$(run_profile_sync)"
STATUS=$?
assert_zero "second launch synchronizes every profile's assets" "$STATUS"
assert_eq "reshare: differing file is overwritten from source" "x" "$(cat "$RESHARE_PROF/claude/settings.json")"
assert_eq "reshare: differing file is preserved in first backup" "sentinel" "$(cat "$RESHARE_PROF/claude/settings.json.yolobak-1" 2>/dev/null)"
assert_eq "reshare: differing directory is overwritten from source" "x" "$(cat "$RESHARE_PROF/codex/prompts/cq:plan.md" 2>/dev/null)"
assert_eq "reshare: differing directory is preserved in first backup" "user-prompt" "$(cat "$RESHARE_PROF/codex/prompts.yolobak-1/cq:plan.md" 2>/dev/null)"
assert_eq "reshare: user-only directory content is preserved in backup" "user-only" "$(cat "$RESHARE_PROF/codex/prompts.yolobak-1/user.md" 2>/dev/null)"
assert_eq "reshare: user-only directory content is absent after sync" "absent" "$(if [[ -e "$RESHARE_PROF/codex/prompts/user.md" ]]; then echo present; else echo absent; fi)"

OUT="$(run_profile_sync)"
STATUS=$?
assert_zero "unchanged launch keeps synchronized profile assets" "$STATUS"
assert_eq "reshare: unchanged file does not create another backup" "absent" "$(if [[ -e "$RESHARE_PROF/claude/settings.json.yolobak-2" ]]; then echo present; else echo absent; fi)"
assert_eq "reshare: unchanged directory does not create another backup" "absent" "$(if [[ -e "$RESHARE_PROF/codex/prompts.yolobak-2" ]]; then echo present; else echo absent; fi)"

echo second-edit > "$RESHARE_PROF/claude/settings.json"
OUT="$(run_profile_sync)"
STATUS=$?
assert_zero "later differing launch synchronizes profile assets" "$STATUS"
assert_eq "reshare: later differing file is overwritten from source" "x" "$(cat "$RESHARE_PROF/claude/settings.json")"
assert_eq "reshare: later differing file uses next backup suffix" "second-edit" "$(cat "$RESHARE_PROF/claude/settings.json.yolobak-2" 2>/dev/null)"

# ── $PWD==$HOME refusal guard (+ --unsafe-share-home + symlink canonicalization)
source_guard "$FAKE_HOME" "$FAKE_HOME"
assert_nonzero "PWD==HOME refused" "$STATUS"
assert_contains "PWD==HOME error message" "$OUT" "refusing to run yolo-darwin from \$HOME"
source_guard "$PROJECT_DIR" "$FAKE_HOME"
assert_zero "a non-home project dir is allowed" "$STATUS"
HOME_SUBDIR="$FAKE_HOME/subdir"; mkdir -p "$HOME_SUBDIR"
source_guard "$HOME_SUBDIR" "$FAKE_HOME"
assert_zero "a subdir of \$HOME is allowed (guard fires on PWD==HOME only)" "$STATUS"
SYMLINK_HOME="$WORKDIR/home-symlink"; ln -s "$FAKE_HOME" "$SYMLINK_HOME"
source_guard "$SYMLINK_HOME" "$FAKE_HOME"
assert_nonzero "symlinked \$PWD resolving to \$HOME refuses (portable canonicalization)" "$STATUS"
OUT="$(cd "$SYMLINK_HOME" && HOME="$FAKE_HOME" bash -c 'source "$1" --unsafe-share-home cmd true' _ "$PREFIX" 2>&1)"; STATUS=$?
assert_zero "--unsafe-share-home overrides the symlinked-\$HOME refusal" "$STATUS"

# ── codex launch overrides ──────────────────────────────────────────────────
printf '%s\n' "#!$_bash_path" 'printf "%s\n" "$@"' > "$FAKE_BIN/codex"
chmod +x "$FAKE_BIN/codex"
CODEX_HOME_DIR="$WORKDIR/codex-home"
mkdir -p "$CODEX_HOME_DIR/.codex"
printf 'model = "test"\n' > "$CODEX_HOME_DIR/.codex/config.toml"
run_codex() {
  OUT="$(cd "$PROJECT_DIR" && HOME="$CODEX_HOME_DIR" PATH="$FAKE_BIN:$PATH" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" bash "$SCRIPT" "$@" codex 2>&1)"
  STATUS=$?
}
run_codex
assert_zero "codex launch succeeds" "$STATUS"
assert_contains "codex launch trusts \$PWD via -c" "$OUT" $'-c\n'"projects={\"$PROJECT_DIR\"={trust_level=\"trusted\"}}"
assert_contains "codex launch selects the file CLI credential store via -c" "$OUT" $'-c\ncli_auth_credentials_store="file"'
assert_contains "codex launch selects the file MCP credential store via -c" "$OUT" $'-c\nmcp_oauth_credentials_store="file"'
assert_eq "default-profile codex config is left untouched" 'model = "test"' "$(cat "$CODEX_HOME_DIR/.codex/config.toml")"
run_codex --enable=codex-config
assert_contains "codex-config rewrites the default-profile config with trust" \
  "$(cat "$CODEX_HOME_DIR/.codex/config.toml")" "[projects.\"$PROJECT_DIR\"]"

# Runtime credential modes, using the real in-sandbox entrypoint.
unset HAYSTACK_TOKEN HAYSTACK_TOKEN_FILE MANURE_TOKEN MANURE_TOKEN_FILE
TOKEN="$(printf '%043d' 0 | tr 0 A)"
TOKEN_FILE="$WORKDIR/runtime-token"
printf '%s\n' "$TOKEN" > "$TOKEN_FILE"
run_runtime_token() {
  OUT="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    bash "$SCRIPT" cmd bash -c 'printf "resolved=%s\nfile=%s\n" "${HAYSTACK_TOKEN:-${MANURE_TOKEN:-}}" "${MANURE_TOKEN_FILE:-}"' 2>&1)"
  STATUS=$?
}
for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE; do
  export YOLO_VALIDATED_VARS="$KEY=$TOKEN_FILE"
  run_runtime_token
  assert_zero "$KEY fallback succeeds" "$STATUS"
  if [[ "$KEY" == *_FILE ]]; then
    assert_contains "Manure fallback retains file mode" "$OUT" "file=$TOKEN_FILE"
  else
    assert_contains "Haystack fallback normalizes token" "$OUT" "resolved=$TOKEN"
  fi
  BASE="${KEY%_FILE}"
  export "$BASE=$TOKEN"
  run_runtime_token
  assert_zero "$KEY literal override succeeds" "$STATUS"
  assert_contains "$KEY literal reaches child" "$OUT" "resolved=$TOKEN"
  export "${BASE}_FILE=$TOKEN_FILE"
  run_runtime_token
  assert_eq "$KEY conflict fails closed" "3" "$STATUS"
  assert_not_contains "$KEY conflict reveals no token" "$OUT" "$TOKEN"
  unset "$BASE"
  run_runtime_token
  assert_zero "$KEY runtime file override succeeds" "$STATUS"
  unset "${BASE}_FILE"
done
unset YOLO_VALIDATED_VARS

# Registered tokens stay out of host-side children that do not need them, out
# of process arguments and out of traces. The probe sandbox records the
# environment of its --write-base-profile call, a host-side child the launcher
# starts after the credentials are resolved, apart from the composed secrets
# file. The probe helper records the environment each resolver receives.
PROBE_DIR="$WORKDIR/token-probe"
PROBE_TMP="$WORKDIR/token-tmp"
mkdir -p "$PROBE_DIR" "$PROBE_TMP"
REAL_TOKEN_HELPER="${YOLO_RUNTIME_TOKEN_HELPER:-$SCRIPT_DIR/../../lib/runtime-token.sh}"
printf '%s\n' \
  "#!$_bash_path" \
  "if [[ \"\${1:-}\" == --write-base-profile ]]; then env > '$PROBE_DIR/env'; printf '(version 1)\n'; exit 0; fi" \
  "printf '%s\n' \"\$@\" > '$PROBE_DIR/argv'" \
  'while [[ $# -gt 0 && "$1" != "--" ]]; do shift; done' \
  '[[ "${1:-}" == "--" ]] && shift' \
  'exec "$@"' > "$FAKE_BIN/probe-sandbox"
printf '%s\n' \
  "#!$_bash_path" \
  "env > '$PROBE_DIR/helper-env.'\"\$1\"" \
  "exec '$_bash_path' '$REAL_TOKEN_HELPER' \"\$@\"" \
  > "$FAKE_BIN/probe-helper"
chmod +x "$FAKE_BIN/probe-sandbox" "$FAKE_BIN/probe-helper"
PROBE_PATH="$FAKE_BIN:$PATH"
PROBE_PREFIX=()
run_token_probe() {
  rm -f "$PROBE_DIR"/argv "$PROBE_DIR"/env "$PROBE_DIR"/hook-env "$PROBE_DIR"/helper-env.*
  OUT="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" PATH="$PROBE_PATH" TMPDIR="$PROBE_TMP" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/probe-sandbox" YOLO_RUNTIME_TOKEN_HELPER="$FAKE_BIN/probe-helper" \
    "${PROBE_PREFIX[@]}" bash "$SCRIPT" "$@" 2>&1)"
  STATUS=$?
}
# assert_file_lacks DESC FILE NEEDLE: FILE was written, could be read, and does
# not contain NEEDLE (grep: 0 found, 1 cleanly not found, other = error).
assert_file_lacks() {
  local desc="$1" file="$2" needle="$3" grep_status
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ ! -f "$file" ]]; then
    echo "FAIL: $desc -- $file was not written"
    FAILURES=$((FAILURES + 1))
    return
  fi
  grep -qF -- "$needle" "$file"
  grep_status=$?
  case "$grep_status" in
    1) ;;
    0) echo "FAIL: $desc -- $file contains [$needle]"; FAILURES=$((FAILURES + 1)) ;;
    *) echo "FAIL: $desc -- $file could not be read (grep status $grep_status)"; FAILURES=$((FAILURES + 1)) ;;
  esac
}
assert_absent() {
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ -e "$2" ]]; then
    echo "FAIL: $1 -- $2 exists"
    FAILURES=$((FAILURES + 1))
  fi
}
assert_no_leftover() {
  local leftover
  leftover="$(find "$PROBE_TMP" -mindepth 1 -maxdepth 1 -print)"
  assert_eq "$1: leftover search runs" "0" "$?"
  assert_eq "$1: no composed credential remains" "" "$leftover"
}
OTHER_TOKEN="$(printf '%043d' 0 | tr 0 Q)"
TOKEN_CHILD=(cmd bash -c 'printf "literal=%s\nfile=%s\n" "${MANURE_TOKEN:+set}" "${MANURE_TOKEN_FILE:-}"')
SCRATCH_NAMES=(token content file size name default_file file_name store bytes final_lf loc hex
  line key base i pair helper var copy channel token_i
  _token_line _token_key _token_name _token_env_name _token_file _token_i _token_var _token_helper _token_pair
  TOKEN_VALUES TOKEN_LITERALS TOKEN_FILES TOKEN_NAMES TOKEN_KEYS TOKEN_FALLBACKS TOKEN_SANDBOX_VARS)

# 1a. Exported scratch names must not carry a file-backed token into a host child.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
for scratch in "${SCRATCH_NAMES[@]}"; do export "$scratch=caller-value"; done
run_token_probe "${TOKEN_CHILD[@]}"
assert_zero "file-backed token launch with exported scratch names succeeds" "$STATUS"
assert_contains "file-backed token keeps file transport" "$OUT" $'literal=\nfile='"$TOKEN_FILE"
assert_file_lacks "file-backed token stays out of a host child's environment" "$PROBE_DIR/env" "$TOKEN"
# 1b. ...nor carry a token argument into a resolver: the --env refusal comes
# before any resolver runs.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN=$TOKEN_FILE"
run_token_probe --env "HAYSTACK_TOKEN=$OTHER_TOKEN" "${TOKEN_CHILD[@]}"
assert_eq "--env for the second registration is refused" "1" "$STATUS"
assert_absent "no resolver runs before the --env refusal" "$PROBE_DIR/helper-env.MANURE_TOKEN"
for scratch in "${SCRATCH_NAMES[@]}"; do unset "$scratch"; done

# 1c. All registrations are captured and removed before any resolver runs; each
# resolver receives only its own registration's source.
export HAYSTACK_TOKEN="$OTHER_TOKEN"
run_token_probe "${TOKEN_CHILD[@]}"
assert_zero "two registrations launch" "$STATUS"
assert_file_lacks "Manure's resolver does not receive Haystack's literal" "$PROBE_DIR/helper-env.MANURE_TOKEN" "$OTHER_TOKEN"
unset HAYSTACK_TOKEN

# 2. A consumed literal is not exported to host children: the policy probe and
# a host pre-start hook.
PROBE_HOOK="[{\"command\":\"env > '$PROBE_DIR/hook-env'\",\"tags\":[]}]"
for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE; do
  BASE="${KEY%_FILE}"
  export YOLO_VALIDATED_VARS="$KEY=$TOKEN_FILE"
  export "$BASE=$OTHER_TOKEN"
  YOLO_PREHOOKS_JSON="$PROBE_HOOK" run_token_probe pi
  assert_zero "$BASE literal launch succeeds" "$STATUS"
  assert_file_lacks "consumed $BASE is not exported to a host child" "$PROBE_DIR/env" "$OTHER_TOKEN"
  assert_file_lacks "consumed $BASE is not exported to a host pre-start hook" "$PROBE_DIR/hook-env" "$OTHER_TOKEN"
  unset "$BASE"
done

# 2b. Inherited shell tracing never shows a credential.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN="
export HAYSTACK_TOKEN="$OTHER_TOKEN"
PROBE_PREFIX=(env SHELLOPTS=xtrace)
run_token_probe cmd true
assert_zero "traced launch with registered tokens succeeds" "$STATUS"
assert_not_contains "inherited tracing shows no literal token" "$OUT" "$OTHER_TOKEN"
assert_not_contains "inherited tracing shows no file token" "$OUT" "$TOKEN"
unset HAYSTACK_TOKEN
run_token_probe --env "HAYSTACK_TOKEN=$OTHER_TOKEN" cmd true
assert_eq "traced --env token assignment is refused" "1" "$STATUS"
assert_not_contains "inherited tracing shows no token argument" "$OUT" "$OTHER_TOKEN"
PROBE_PREFIX=()

# 3. A registered token variable cannot be set through --env, nor can the
# launcher's own handoff variables.
for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE; do
  BASE="${KEY%_FILE}"
  export YOLO_VALIDATED_VARS="$KEY=$TOKEN_FILE"
  for ASSIGNMENT in "$BASE=$OTHER_TOKEN" "${BASE}_FILE=$TOKEN_FILE"; do
    NAME="${ASSIGNMENT%%=*}"
    run_token_probe --env "$ASSIGNMENT" "${TOKEN_CHILD[@]}"
    assert_eq "--env $NAME is refused for registered $KEY" "1" "$STATUS"
    assert_contains "--env $NAME refusal names the variable" "$OUT" "--env cannot set the registered token variable $NAME"
    assert_not_contains "--env $NAME refusal shows no token" "$OUT" "$OTHER_TOKEN"
    assert_absent "--env $NAME refusal starts no sandbox" "$PROBE_DIR/argv"
  done
done
for HANDOFF in YOLO_SECRETS_FILE YOLO_SANDBOX_HOOKS_FILE YOLO_SANDBOX_TRACE; do
  run_token_probe --env "$HANDOFF=/dev/null" "${TOKEN_CHILD[@]}"
  assert_eq "--env $HANDOFF is refused" "1" "$STATUS"
  assert_contains "--env $HANDOFF refusal names the variable" "$OUT" "--env cannot set $HANDOFF"
  assert_absent "--env $HANDOFF refusal starts no sandbox" "$PROBE_DIR/argv"
done

# 4. Two sources of one token are refused, naming the variable.
export YOLO_VALIDATED_VARS="MANURE_TOKEN=$TOKEN_FILE"$'\n'"MANURE_TOKEN_FILE=$TOKEN_FILE"
run_token_probe "${TOKEN_CHILD[@]}"
assert_eq "two registrations of MANURE_TOKEN are refused" "3" "$STATUS"
assert_contains "the duplicate registration is named" "$OUT" "MANURE_TOKEN is registered twice"
assert_absent "the duplicate registration starts no sandbox" "$PROBE_DIR/argv"
for CHANNEL in YOLO_SESSION_VARS YOLO_SECRET_VARS; do
  for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE; do
    BASE="${KEY%_FILE}"
    export YOLO_VALIDATED_VARS="$KEY=$TOKEN_FILE"
    for NAME in "$BASE" "${BASE}_FILE"; do
      if [[ "$CHANNEL" == YOLO_SESSION_VARS && "$NAME" == "$BASE" ]]; then VALUE="$OTHER_TOKEN"; else VALUE="$TOKEN_FILE"; fi
      export "$CHANNEL=$NAME=$VALUE"
      run_token_probe "${TOKEN_CHILD[@]}"
      unset "$CHANNEL"
      assert_eq "$CHANNEL setting $NAME is refused for registered $KEY" "3" "$STATUS"
      assert_contains "$CHANNEL refusal names $NAME" "$OUT" "$NAME is a registered token variable"
      assert_not_contains "$CHANNEL refusal shows no token" "$OUT" "$OTHER_TOKEN"
      assert_absent "$CHANNEL refusal starts no sandbox" "$PROBE_DIR/argv"
    done
  done
done

export YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$TOKEN_FILE"
PROFILE_TOKEN_JSON="$("$_jq_path" -nc --arg value "$OTHER_TOKEN" --arg file "$TOKEN_FILE" \
  '{foo:{mounts:[],prompts:[],secretVars:{},validatedVars:["HAYSTACK_TOKEN=\($file)"],sessionVars:{HAYSTACK_TOKEN:$value}}}')"
PROBE_PREFIX=(env SHELLOPTS=xtrace)
YOLO_PROFILE_CONFIG_JSON="$PROFILE_TOKEN_JSON" run_token_probe --profile foo "${TOKEN_CHILD[@]}"
PROBE_PREFIX=()
assert_eq "a profile cannot set a registered token variable" 3 "$STATUS"
assert_contains "the profile's token refusal names the variable" "$OUT" "HAYSTACK_TOKEN is a registered token variable"
assert_not_contains "the profile's token refusal does not trace the value" "$OUT" "$OTHER_TOKEN"
assert_absent "the profile's token refusal starts no sandbox" "$PROBE_DIR/argv"

# 4b. A token file that resolves into the Nix store is refused.
FIXTURE_STORE="$WORKDIR/fixture-store"
mkdir -p "$FIXTURE_STORE/fixture-token"
printf '%s\n' "$TOKEN" > "$FIXTURE_STORE/fixture-token/token"
ln -s "$FIXTURE_STORE/fixture-token/token" "$WORKDIR/store-link-token"
for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE; do
  export YOLO_VALIDATED_VARS="$KEY=$WORKDIR/store-link-token"
  NIX_STORE_DIR="$FIXTURE_STORE" run_token_probe "${TOKEN_CHILD[@]}"
  assert_eq "$KEY file linked into the store is refused" "3" "$STATUS"
  assert_contains "$KEY store refusal says why" "$OUT" "${KEY%_FILE}: token file resolves into the Nix store"
  assert_absent "$KEY store refusal starts no sandbox" "$PROBE_DIR/argv"
done

# 7. A staging failure stops the launch before any tool starts, names the
# registered variable and leaves nothing behind. The shadow mktemp fails for
# the composed credential file only.
SHADOW_BIN="$WORKDIR/shadow-bin"
mkdir -p "$SHADOW_BIN"
printf '%s\n' \
  "#!$_bash_path" \
  "for a in \"\$@\"; do [[ \"\$a\" == */yolo-darwin-secrets.* ]] && { echo 'mktemp: refused by the test' >&2; exit 1; }; done" \
  "exec '$(command -v mktemp)' \"\$@\"" > "$SHADOW_BIN/mktemp"
chmod +x "$SHADOW_BIN/mktemp"
export YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$TOKEN_FILE"
PROBE_PATH="$SHADOW_BIN:$FAKE_BIN:$PATH"
run_token_probe "${TOKEN_CHILD[@]}"
PROBE_PATH="$FAKE_BIN:$PATH"
assert_eq "a staging failure stops the launch" "3" "$STATUS"
assert_contains "the staging failure names the variable" "$OUT" "HAYSTACK_TOKEN: cannot stage the credential"
assert_absent "the staging failure starts no sandbox" "$PROBE_DIR/argv"
assert_no_leftover "staging failure"

# 8. A signal to the launcher while the confined command runs leaves no
# composed credential behind: TERM and HUP end the launch through the EXIT trap
# installed at startup; after INT a non-interactive bash waits for the command
# and completes the launch.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN=$TOKEN_FILE"
for SIGNAL in TERM HUP INT; do
  run_token_probe cmd bash -c "kill -$SIGNAL \$PPID"
  case "$SIGNAL" in
    TERM) assert_eq "SIGTERM during the launch ends it" "143" "$STATUS" ;;
    HUP) assert_eq "SIGHUP during the launch ends it" "129" "$STATUS" ;;
    INT) assert_zero "SIGINT during the launch lets it complete" "$STATUS" ;;
  esac
  assert_no_leftover "SIG$SIGNAL during the launch"
done

# 9. The file-mode path must be absolute and single-line; the refusal names the key.
printf '%s\n' "$TOKEN" > "$PROJECT_DIR/relative-token"
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=relative-token"
run_token_probe "${TOKEN_CHILD[@]}"
assert_eq "a relative token file path is refused" "3" "$STATUS"
assert_contains "the relative path refusal names the key" "$OUT" "MANURE_TOKEN_FILE: runtime token file path must be absolute and single-line"
assert_absent "the relative path refusal starts no sandbox" "$PROBE_DIR/argv"
rm -f "$PROJECT_DIR/relative-token"
unset YOLO_VALIDATED_VARS

# A host pre-start hook that creates a registered token's file:
# capture and conflict checks stay early, reading the file follows the hooks.
HOOK_MADE_TOKEN="$WORKDIR/hook-made-token"
rm -f "$HOOK_MADE_TOKEN"
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$HOOK_MADE_TOKEN"
YOLO_PREHOOKS_JSON="[{\"command\":\"cp '$TOKEN_FILE' '$HOOK_MADE_TOKEN'\",\"tags\":[]}]" \
  run_token_probe pi
assert_zero "a host hook may create the registered token file" "$STATUS"
rm -f "$HOOK_MADE_TOKEN"

# Allexport, inherited, exports no credential-carrying scratch variable.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN="
export HAYSTACK_TOKEN="$OTHER_TOKEN"
PROBE_PREFIX=(env SHELLOPTS=allexport)
run_token_probe cmd true
PROBE_PREFIX=()
assert_zero "allexport launch succeeds" "$STATUS"
assert_file_lacks "allexport: no literal in a host child's environment" "$PROBE_DIR/env" "$OTHER_TOKEN"
assert_file_lacks "allexport: no file token in a host child's environment" "$PROBE_DIR/env" "$TOKEN"

# Tracing: inherited tracing keeps tracing the launcher outside the
# statements that expand a credential.
PROBE_PREFIX=(env SHELLOPTS=xtrace)
run_token_probe cmd true
PROBE_PREFIX=()
assert_zero "traced launch succeeds" "$STATUS"
assert_contains "a traced launch with registered tokens still traces the launcher" "$OUT" $'\n+ SUBCMD=cmd\n'
assert_not_contains "...and shows no literal" "$OUT" "$OTHER_TOKEN"
assert_not_contains "...and no file token" "$OUT" "$TOKEN"
unset HAYSTACK_TOKEN

# A generic secret value that contains a newline is refused before the
# environment file is composed.
GENERIC_SECRET="$WORKDIR/generic-secret"
printf 'x\nMANURE_TOKEN=%s\n' "$OTHER_TOKEN" > "$GENERIC_SECRET"
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
YOLO_SECRET_VARS="OTHER_SECRET=$GENERIC_SECRET" run_token_probe "${TOKEN_CHILD[@]}"
assert_eq "a multi-line generic secret is refused" "3" "$STATUS"
assert_contains "the multi-line refusal names the variable" "$OUT" "OTHER_SECRET: a secret value cannot contain a newline"
assert_not_contains "the multi-line refusal shows no value" "$OUT" "$OTHER_TOKEN"
assert_absent "the multi-line refusal starts no sandbox" "$PROBE_DIR/argv"
assert_no_leftover "multi-line generic secret"

# Generic and registered secrets share one checked composition: the first
# creation fails once; the launch stops, naming the variable, before any handoff.
printf 'generic-value\n' > "$GENERIC_SECRET"
printf '%s\n' \
  "#!$_bash_path" \
  "for a in \"\$@\"; do [[ \"\$a\" == */yolo-darwin-secrets.* && ! -e '$PROBE_DIR/mktemp-failed' ]] && { : > '$PROBE_DIR/mktemp-failed'; echo 'mktemp: refused once by the test' >&2; exit 1; }; done" \
  "exec '$(command -v mktemp)' \"\$@\"" > "$SHADOW_BIN/mktemp"
chmod +x "$SHADOW_BIN/mktemp"
rm -f "$PROBE_DIR/mktemp-failed"
export YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$TOKEN_FILE"
PROBE_PATH="$SHADOW_BIN:$FAKE_BIN:$PATH"
YOLO_SECRET_VARS="OTHER_SECRET=$GENERIC_SECRET" run_token_probe "${TOKEN_CHILD[@]}"
PROBE_PATH="$FAKE_BIN:$PATH"
rm -f "$SHADOW_BIN/mktemp"
assert_eq "a failed shared composition stops the launch" "3" "$STATUS"
assert_contains "the failed composition names the variable" "$OUT" "OTHER_SECRET: cannot stage the credential"
assert_absent "the failed composition starts no sandbox" "$PROBE_DIR/argv"
assert_no_leftover "failed shared composition"
unset YOLO_VALIDATED_VARS

# Managed assets replace conflicting native assets only for named profiles.
MANAGED_HOME="$WORKDIR/managed home"
for asset in .claude/settings.json .claude/CLAUDE.md .claude/skills/review/SKILL.md \
  .claude/plugins/plugin.json .claude/commands/plan.md .claude/agents/reviewer.md \
  .codex/AGENTS.md .codex/prompts/plan.md .codex/skills/review/SKILL.md \
  .pi/agent/settings.json .pi/agent/AGENTS.md .pi/agent/APPEND_SYSTEM.md \
  .pi/agent/integration-agents/reviewer.md .pi/agent/prompts/plan.md \
  .pi/agent/skills/review/SKILL.md .pi/agent/extensions/plugin.js .pi/agent/mcp.json \
  .pi/agent/models.json .pi/agent/keybindings.json .pi/agent/subagents-policy.json \
  .pi/agent/historian-defaults.json .pi/agent/historian-chronicle-defaults.json .pi/agent/compaction-defaults.json .pi/agent/blabber.json; do
  mkdir -p "$MANAGED_HOME/$(dirname "$asset")"
  printf 'managed:%s\n' "$asset" > "$MANAGED_HOME/$asset"
done
printf 'model = "managed"\n' > "$MANAGED_HOME/.codex/config.toml"
printf 'not-profile-auth\n' > "$MANAGED_HOME/.pi/agent/auth.json"
printf 'not-profile-state\n' > "$MANAGED_HOME/.claude/history.jsonl"
OUT="$(YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" run_profile_sync)"
assert_zero "managed-source named launch succeeds" "$?"
for asset in claude/settings.json claude/CLAUDE.md claude/skills/review/SKILL.md \
  claude/plugins/plugin.json claude/commands/plan.md claude/agents/reviewer.md \
  codex/AGENTS.md codex/prompts/plan.md codex/skills/review/SKILL.md \
  pi/settings.json pi/AGENTS.md pi/APPEND_SYSTEM.md pi/integration-agents/reviewer.md \
  pi/prompts/plan.md pi/skills/review/SKILL.md pi/extensions/plugin.js pi/mcp.json; do
  assert_contains "managed named asset $asset" "$(cat "$RESHARE_PROF/$asset" 2>/dev/null)" 'managed:'
done
OUT="$(YOLO_PI_SHARED_ASSETS= YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" run_profile_sync)"
assert_zero "default managed shared-asset launch succeeds" "$?"
for asset in "${PI_CONFIG_FIXTURES[@]}"; do
  assert_contains "default Pi $asset uses managed source" "$(cat "$RESHARE_PROF/pi/$asset" 2>/dev/null)" 'managed:'
done
assert_eq "named Codex config uses managed source" 'model = "managed"' "$(cat "$RESHARE_PROF/codex/config.toml")"
assert_eq "managed Pi credentials are not copied" no "$([[ -e "$RESHARE_PROF/pi/auth.json" ]] && echo yes || echo no)"
assert_eq "managed Claude state is not copied" no "$([[ -e "$RESHARE_PROF/claude/history.jsonl" ]] && echo yes || echo no)"
OUT="$(YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" run_profile_sync --enable=codex-config)"
assert_zero "managed writable-config launch succeeds" "$?"
assert_contains "writable named Codex config uses managed base" "$(cat "$RESHARE_PROF/codex/config.toml")" 'model = "managed"'
# A missing managed asset must not import a native counterpart into a fresh profile.
printf 'native-only\n' > "$RESHARE_HOME/.claude/settings.json"
rm "$MANAGED_HOME/.claude/settings.json"
OUT="$(cd "$PROJECT_DIR" && HOME="$RESHARE_HOME" PATH="$FAKE_BIN:$PATH" \
  YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
  bash "$SCRIPT" --profile managed-missing cmd true 2>&1)"
assert_zero "missing managed asset launch succeeds" "$?"
assert_eq "missing managed asset does not fall back to native" no \
  "$([[ -e "$RESHARE_HOME/.config/yolo/managed-missing/claude/settings.json" ]] && echo yes || echo no)"
YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" run_codex
assert_zero "managed-source default launch succeeds" "$STATUS"
assert_not_contains "default launch ignores managed source" "$OUT" "$MANAGED_HOME"
assert_not_contains "native Codex config never uses managed source" "$(cat "$CODEX_HOME_DIR/.codex/config.toml")" 'model = "managed"'
assert_eq "native Claude settings remain unchanged" native-only "$(cat "$RESHARE_HOME/.claude/settings.json")"

OUT="$(cd "$PROJECT_DIR" && HOME="$RESHARE_HOME" PATH="$FAKE_BIN:$PATH" \
  YOLO_NAMED_PROFILE=0 YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
  bash "$SCRIPT" --profile foo --env YOLO_NAMED_PROFILE=0 cmd printenv YOLO_NAMED_PROFILE 2>&1)"
assert_zero "named marker child launch succeeds" "$?"
assert_eq "named marker overrides ambient and CLI env in child" 1 "$OUT"
OUT="$(cd "$PROJECT_DIR" && HOME="$RESHARE_HOME" PATH="$FAKE_BIN:$PATH" \
  YOLO_NAMED_PROFILE=1 YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
  bash "$SCRIPT" --env YOLO_NAMED_PROFILE=1 cmd printenv YOLO_NAMED_PROFILE 2>&1)"
assert_zero "default marker child launch succeeds" "$?"
assert_eq "default marker overrides ambient and CLI env in child" 0 "$OUT"

UNIX_DENY='(deny network-outbound (regex #".+"))'
DNS_ALLOW='(allow network-outbound (literal "/private/var/run/mDNSResponder"))'
assert_eq "only the system DNS socket is allowed after explicit file grants" "$UNIX_DENY"$'\n'"$DNS_ALLOW" \
  "$(printf '%s\n' "$RENDERED_PATHS" | tail -2)"

ORIGIN_SOCKET="$PROJECT_DIR/tmux.sock"
ORIGIN_ALIAS="$PROJECT_DIR/origin-link.sock"
"$_python_path" - "$ORIGIN_SOCKET" <<'PY'
import socket
import sys

with socket.socket(socket.AF_UNIX) as listener:
    listener.bind(sys.argv[1])
PY
ln -s "$ORIGIN_SOCKET" "$ORIGIN_ALIAS"
FAKE_BROKER="$FAKE_BIN/clipboard-proxy"
printf '#!%s\n' "$_python_path" > "$FAKE_BROKER"
cat "$SCRIPT_DIR/testdata/fake-clipboard-proxy.py" >> "$FAKE_BROKER"
chmod +x "$FAKE_BROKER"
mkdir "$FAKE_BIN/shim"
printf '#!%s\nexit 0\n' "$_bash_path" > "$FAKE_BIN/shim/tmux"
chmod +x "$FAKE_BIN/shim/tmux"
BROKER_ARGS="$WORKDIR/clipboard-args"
RUN_TMP="$PROJECT_DIR/tmp"
mkdir "$RUN_TMP"
ln -s "$RUN_TMP" "$PROJECT_DIR/tmp-link"

run_broker_case() {
  local allow="$1" pane="$2" proxy="$3" tmp="$4"; shift 4
  rm -f "$BROKER_ARGS" "$CAPTURE_PROFILE_FILE"
  OUT="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" \
    TMPDIR="$tmp" FAKE_BROKER_ARGS="$BROKER_ARGS" \
    YOLO_SANDBOX_EXEC="$FAKE_BIN/capture-sandbox" \
    YOLO_CLIPBOARD_PROXY="$proxy" YOLO_CLIPBOARD_SHIM_DIR="$FAKE_BIN/shim" \
    YOLO_TMUX="$FAKE_BIN/shim/tmux" YOLO_ALLOW_TMUX_WINDOW_QUERY="$allow" \
    TMUX="$ORIGIN_ALIAS${FIXTURE_TMUX_SUFFIX-,98765,17}" TMUX_PANE="$pane" \
    YOLO_SESSION_VARS=$'TMUX=session\nTMUX_PANE=session\nSMIND_TMUX_COMMAND=session\nYOLO_CLIPBOARD_SOCK=session' \
    bash "$SCRIPT" --env "CAPTURE_PROFILE_FILE=$CAPTURE_PROFILE_FILE" \
      --env TMUX=cli --env TMUX_PANE=cli --env SMIND_TMUX_COMMAND=cli \
      --env YOLO_CLIPBOARD_SOCK=cli "$@" cmd "$_bash_path" -c '
        printf "TMUX=%s\nTMUX_PANE=%s\nSMIND_TMUX_COMMAND=%s\nYOLO_CLIPBOARD_SOCK=%s\n" \
          "$TMUX" "$TMUX_PANE" "$SMIND_TMUX_COMMAND" "$YOLO_CLIPBOARD_SOCK"
        printf "PATH=%s\n" "$PATH"
        exit 37' 2>&1)"
  STATUS=$?
}

run_broker_case 1 %123 "$FAKE_BROKER" "$PROJECT_DIR/tmp-link" --rw "$PROJECT_DIR" --env "PATH=/chosen:$PATH"
assert_eq "broker launch preserves the child status" 37 "$STATUS"
LISTENER="$(sed -n '2p' "$BROKER_ARGS" 2>/dev/null)"
assert_contains "broker listens in canonical configured TMPDIR" "$LISTENER" "$RUN_TMP/"
assert_contains "broker receives canonical host socket, not symlink" "$(cat "$BROKER_ARGS" 2>/dev/null)" \
  $'--tmux-socket\n'"$ORIGIN_SOCKET"
assert_contains "broker receives opt-in bound pane and inherited server PID" "$(cat "$BROKER_ARGS" 2>/dev/null)" \
  $'--tmux-pane\n%123\n--tmux-server-pid\n98765'
assert_contains "child receives synthetic TMUX" "$OUT" "TMUX=$LISTENER,0,0"
assert_contains "child learns only the broker pathname" "$OUT" "YOLO_CLIPBOARD_SOCK=$LISTENER"
assert_contains "child learns valid opted-in bound pane" "$OUT" 'TMUX_PANE=%123'
assert_contains "metadata client is the pinned shim" "$OUT" "SMIND_TMUX_COMMAND=$FAKE_BIN/shim/tmux"
assert_contains "shim precedes explicitly supplied PATH" "$OUT" "PATH=$FAKE_BIN/shim:/chosen"
assert_not_contains "host socket alias is not in child environment" "$OUT" "$ORIGIN_ALIAS"
assert_not_contains "host server id is not in child environment" "$OUT" '98765'
CAPTURED_PROFILE="$(cat "$CAPTURE_PROFILE_FILE" 2>/dev/null)"
assert_contains "only broker listen pathname is approved" "$CAPTURED_PROFILE" "(allow network-outbound (literal \"$LISTENER\"))"
assert_not_contains "host tmux is never approved" "$CAPTURED_PROFILE" "(allow network-outbound (literal \"$ORIGIN_SOCKET\"))"
assert_contains "host tmux pathname is protected from replacement" "$CAPTURED_PROFILE" \
  $'(deny file-write*\n    (literal "'"$ORIGIN_SOCKET"'"))'
assert_contains "entire broker directory is protected from writes" "$CAPTURED_PROFILE" "(subpath \"${LISTENER%/*}\"))"
assert_eq "broker is stopped and socket directory removed" absent \
  "$([[ -d "${LISTENER%/*}" ]] && echo present || echo absent)"

for inputs in '0 %123' '1 123'; do
  read -r allow pane <<< "$inputs"
  run_broker_case "$allow" "$pane" "$FAKE_BROKER" "$RUN_TMP"
  assert_eq "clipboard-only launch preserves the child status ($inputs)" 37 "$STATUS"
  assert_not_contains "pane is never passed to broker ($inputs)" "$(cat "$BROKER_ARGS" 2>/dev/null)" '--tmux-pane'
  assert_not_contains "server PID is never passed to broker ($inputs)" "$(cat "$BROKER_ARGS" 2>/dev/null)" '--tmux-server-pid'
  assert_contains "pane is cleared ($inputs)" "$OUT" $'TMUX_PANE=\n'
  assert_contains "query command is cleared ($inputs)" "$OUT" $'SMIND_TMUX_COMMAND=\n'
done

for suffix in '' ',98765' ',,17' ',0,17' ',-23,17' ',not-a-pid,17' ',2147483648,17'; do
  FIXTURE_TMUX_SUFFIX="$suffix" run_broker_case 1 %123 "$FAKE_BROKER" "$RUN_TMP"
  assert_eq "invalid server coordinate preserves child status ($suffix)" 37 "$STATUS"
  LISTENER="$(sed -n '2p' "$BROKER_ARGS" 2>/dev/null)"
  assert_contains "invalid server coordinate still starts clipboard broker ($suffix)" "$LISTENER" "$RUN_TMP/"
  assert_contains "invalid server coordinate still publishes clipboard socket ($suffix)" "$OUT" "YOLO_CLIPBOARD_SOCK=$LISTENER"
  assert_not_contains "invalid server coordinate omits pane flag ($suffix)" "$(cat "$BROKER_ARGS" 2>/dev/null)" '--tmux-pane'
  assert_not_contains "invalid server coordinate omits server PID flag ($suffix)" "$(cat "$BROKER_ARGS" 2>/dev/null)" '--tmux-server-pid'
  assert_contains "invalid server coordinate clears child metadata ($suffix)" "$OUT" $'TMUX_PANE=\nSMIND_TMUX_COMMAND=\n'
done

run_broker_case 1 %123 "$(type -P false)" "$RUN_TMP"
assert_eq "broken broker still launches without tmux and preserves child status" 37 "$STATUS"
assert_contains "broken broker is observable" "$OUT" 'clipboard disabled'
assert_contains "broken broker clears child capabilities" "$OUT" $'TMUX=\nTMUX_PANE=\nSMIND_TMUX_COMMAND=\nYOLO_CLIPBOARD_SOCK='
assert_eq "failed broker directory is removed" '' "$(find "$RUN_TMP" -mindepth 1 -maxdepth 1 -type d)"

LONG_TMP="$RUN_TMP/$(printf '%105s' '' | tr ' ' x)"
mkdir "$LONG_TMP"
run_broker_case 1 %123 "$FAKE_BROKER" "$LONG_TMP"
assert_eq "overlong explicit TMPDIR keeps child confined without clipboard" 37 "$STATUS"
assert_eq "overlong explicit TMPDIR never starts a broker under any fallback" absent \
  "$([[ -e "$BROKER_ARGS" ]] && echo present || echo absent)"
assert_contains "overlong TMPDIR does not leak host TMUX" "$OUT" $'TMUX=\n'

CONTROL_PATH="$PROJECT_DIR/"$'folded\npath'
mkdir "$CONTROL_PATH"
run_broker_case 0 %123 '' "$RUN_TMP" --rw "$CONTROL_PATH"
assert_nonzero "a multiline grant path is refused" "$STATUS"
assert_eq "invalid grant cannot launch the sandbox with a partial profile" absent \
  "$([[ -e "$CAPTURE_PROFILE_FILE" ]] && echo present || echo absent)"

BASE_FAIL="$FAKE_BIN/failed-base"
cat > "$BASE_FAIL" <<EOF
#!$_bash_path
if [[ "\$1" == --write-base-profile ]]; then
  printf '(version 1)\n'
  exit 55
fi
printf ran > "$WORKDIR/partial-profile-ran"
EOF
chmod +x "$BASE_FAIL"
OUT="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" TMPDIR="$RUN_TMP" YOLO_SANDBOX_EXEC="$BASE_FAIL" \
  bash "$SCRIPT" cmd true 2>&1)"
assert_nonzero "nonzero upstream profile renderer is fatal even with output" "$?"
assert_eq "partial upstream profile never launches" absent \
  "$([[ -e "$WORKDIR/partial-profile-ran" ]] && echo present || echo absent)"

# ── per-profile configuration ────────────────────────────────────────────────
# A declared profile's entry in YOLO_PROFILE_CONFIG_JSON carries its complete
# settings and replaces the profile-wide ones; an undeclared name keeps them.
SHARED_MOUNT_DIR="$WORKDIR/profile-shared-mount"
PROFILE_MOUNT_DIR="$WORKDIR/profile-own-mount"
mkdir -p "$SHARED_MOUNT_DIR" "$PROFILE_MOUNT_DIR"
SHARED_SECRET_SOURCE="$WORKDIR/profile-shared-secret"
printf '%s\n' "shared-secret-value" > "$SHARED_SECRET_SOURCE"
PROFILE_SECRET_SOURCE="$WORKDIR/profile-own-secret"
printf '%s\n' "profile-secret-value" > "$PROFILE_SECRET_SOURCE"
PROFILE_CONFIG_JSON="$("$_jq_path" -nc \
  --arg sharedMount "$SHARED_MOUNT_DIR" --arg ownMount "$PROFILE_MOUNT_DIR" \
  --arg shared "$SHARED_SECRET_SOURCE" --arg own "$PROFILE_SECRET_SOURCE" --arg tokenFile "$TOKEN_FILE" \
  '{ playq: {
       mounts: [{ path: $sharedMount, access: "ro", tags: [], instruction: null },
                { path: $ownMount, access: "rw", tags: [], instruction: null }],
       prompts: [{ target: "*", tags: [], prompt: "shared-only-prompt" },
                 { target: "*", tags: [], prompt: "profile-only-prompt" }],
       secretVars: { SHARED_SECRET: $shared, PROFILE_SECRET: $own },
       validatedVars: ["PROFILE_TOKEN_FILE=\($tokenFile)"],
       sessionVars: { MODE: "playq" }
     } }')"
SHARED_MOUNTS_JSON="$("$_jq_path" -nc --arg path "$SHARED_MOUNT_DIR" '[{path:$path,access:"ro",tags:[],instruction:null}]')"
SHARED_PROMPTS_JSON='[{"target":"*","tags":[],"prompt":"shared-only-prompt"}]'
PROFILE_CAPTURED_PROFILE="$WORKDIR/profile-captured-profile"
PROFILE_CHILD=(cmd bash -c 'printf "<%s>|<%s>|<%s>|<%s>\n" "$MODE" "$SHARED_SECRET" "${PROFILE_SECRET-unset}" "${PROFILE_TOKEN_FILE-unset}"')
run_profile_config() {
  local sandbox="$1"
  shift
  rm -f "$PROFILE_CAPTURED_PROFILE"
  OUT="$(cd "$PROJECT_DIR" && HOME="$FAKE_HOME" PATH="$FAKE_BIN:$PATH" \
    YOLO_SANDBOX_EXEC="$sandbox" \
    YOLO_MOUNTS_JSON="$SHARED_MOUNTS_JSON" \
    YOLO_PROMPT_JSON="$SHARED_PROMPTS_JSON" \
    YOLO_SECRET_VARS="SHARED_SECRET=$SHARED_SECRET_SOURCE" \
    YOLO_SESSION_VARS=$'MODE=global' \
    YOLO_TOKEN_CAPTURE_KEYS="PROFILE_TOKEN_FILE" \
    YOLO_PROFILE_CONFIG_JSON="$PROFILE_CONFIG_JSON" \
    bash "$SCRIPT" "$@" 2>&1)"
  STATUS=$?
}

run_profile_config "$FAKE_BIN/capture-sandbox" --env "CAPTURE_PROFILE_FILE=$PROFILE_CAPTURED_PROFILE" --profile playq "${PROFILE_CHILD[@]}"
assert_zero "a declared profile launches" "$STATUS"
assert_contains "a declared profile sets its own session variable" "$OUT" "<playq>|"
assert_contains "a declared profile composes the profile-wide secret" "$OUT" "|<shared-secret-value>|"
assert_contains "a declared profile composes its own secret" "$OUT" "|<profile-secret-value>|"
assert_contains "a declared profile registers its own runtime token" "$OUT" "|<$TOKEN_FILE>"
PROFILE_CAPTURED="$(cat "$PROFILE_CAPTURED_PROFILE" 2>/dev/null || true)"
assert_contains "a declared profile applies its own mount" "$PROFILE_CAPTURED" "(literal \"$PROFILE_MOUNT_DIR\")"
assert_contains "a declared profile keeps the profile-wide mount" "$PROFILE_CAPTURED" "(literal \"$SHARED_MOUNT_DIR\")"

run_profile_config "$FAKE_BIN/prompt-sandbox" --profile playq claude
assert_zero "a declared profile's prompt launch succeeds" "$STATUS"
assert_contains "a declared profile applies its own prompt fragment" "$OUT" "profile-only-prompt"
assert_contains "a declared profile keeps the profile-wide prompt fragment" "$OUT" "shared-only-prompt"

for _launch in "without a profile|" "with an undeclared profile|--profile other"; do
  run_profile_config "$FAKE_BIN/capture-sandbox" --env "CAPTURE_PROFILE_FILE=$PROFILE_CAPTURED_PROFILE" ${_launch#*|} "${PROFILE_CHILD[@]}"
  assert_zero "a launch ${_launch%%|*} keeps the profile-wide settings" "$STATUS"
  assert_contains "a launch ${_launch%%|*} keeps the profile-wide session variable" "$OUT" "<global>|"
  assert_contains "a launch ${_launch%%|*} keeps the profile-wide secret" "$OUT" "|<shared-secret-value>|"
  assert_not_contains "a launch ${_launch%%|*} gets no profile secret" "$OUT" "profile-secret-value"
  assert_not_contains "a launch ${_launch%%|*} does not register the profile's runtime token" "$OUT" "$TOKEN_FILE"
  PROFILE_CAPTURED="$(cat "$PROFILE_CAPTURED_PROFILE" 2>/dev/null || true)"
  assert_contains "a launch ${_launch%%|*} keeps the profile-wide mount" "$PROFILE_CAPTURED" "(literal \"$SHARED_MOUNT_DIR\")"
  assert_not_contains "a launch ${_launch%%|*} gets no profile mount" "$PROFILE_CAPTURED" "(literal \"$PROFILE_MOUNT_DIR\")"
  run_profile_config "$FAKE_BIN/prompt-sandbox" ${_launch#*|} claude
  assert_zero "a prompt launch ${_launch%%|*} succeeds" "$STATUS"
  assert_contains "a launch ${_launch%%|*} keeps the profile-wide prompt fragment" "$OUT" "shared-only-prompt"
  assert_not_contains "a launch ${_launch%%|*} gets no profile prompt fragment" "$OUT" "profile-only-prompt"
done

# A runtime token only one profile registers is scrubbed from the launcher's
# environment in every launch, and is a token in that profile's launches only.
OWN_TOKEN_JSON='{"playq":{"mounts":[],"prompts":[],"secretVars":{},"validatedVars":["PROFILE_TOKEN="],"sessionVars":{}}}'
export PROFILE_TOKEN="$OTHER_TOKEN"
YOLO_TOKEN_CAPTURE_KEYS="PROFILE_TOKEN" YOLO_PREHOOKS_JSON="$PROBE_HOOK" run_token_probe --profile other pi
assert_zero "a token another profile registers launches elsewhere" "$STATUS"
assert_file_lacks "a token another profile registers reaches no host hook" "$PROBE_DIR/hook-env" "$OTHER_TOKEN"
assert_file_lacks "a token another profile registers reaches no host child" "$PROBE_DIR/env" "$OTHER_TOKEN"
YOLO_TOKEN_CAPTURE_KEYS="PROFILE_TOKEN" YOLO_PROFILE_CONFIG_JSON="$OWN_TOKEN_JSON" run_token_probe --profile playq pi
assert_zero "a profile's own runtime token launches" "$STATUS"
assert_file_lacks "a profile's own runtime token is consumed, not exported" "$PROBE_DIR/env" "$OTHER_TOKEN"
unset PROFILE_TOKEN

# ── summary ─────────────────────────────────────────────────────────────────
echo "$TESTS_RUN assertions run, $FAILURES failed."
[[ "$FAILURES" -eq 0 ]]
