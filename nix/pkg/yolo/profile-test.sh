#!/usr/bin/env bash
# Regression tests exercise the public yolo CLI with a recording sandbox.
set -u
YOLO_SQLITE="$(command -v sqlite3)" || { echo "profile-test.sh: sqlite3 must be on PATH" >&2; exit 1; }
export YOLO_SQLITE
export YOLO_PI_SHARED_ASSETS=$'settings.json\nAGENTS.md\nAPPEND_SYSTEM.md\nintegration-agents\nprompts\nskills\nextensions\nmcp.json'

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" >/dev/null 2>&1 && pwd)"
SCRIPT="$SCRIPT_DIR/yolo.sh"
export YOLO_MOUNT_HELPERS="$SCRIPT_DIR/mounts.sh"

FAILURES=0
TESTS_RUN=0
WORKDIR="$(mktemp -d)"
trap 'rm -rf "$WORKDIR"' EXIT
PROJECT_DIR="$WORKDIR/project"
FAKE_HOME="$WORKDIR/home"
FAKE_BIN="$WORKDIR/bin"
_bash_path="$(command -v bash)"
mkdir -p \
  "$PROJECT_DIR" \
  "$FAKE_BIN" \
  "$FAKE_HOME/.agents" \
  "$FAKE_HOME/.claude" \
  "$FAKE_HOME/.codex/prompts" \
  "$FAKE_HOME/.codex/skills" \
  "$FAKE_HOME/.config/claude" \
  "$FAKE_HOME/.config/codex" \
  "$FAKE_HOME/.pi/agent/integration-agents" \
  "$FAKE_HOME/.pi/agent/prompts"
printf 'x\n' > "$FAKE_HOME/.codex/AGENTS.md"
printf 'x\n' > "$FAKE_HOME/.codex/config.toml"
printf 'x\n' > "$FAKE_HOME/.codex/prompts/cq:plan.md"
printf 'x\n' > "$FAKE_HOME/.pi/agent/APPEND_SYSTEM.md"
printf 'x\n' > "$FAKE_HOME/.pi/agent/integration-agents/reviewer.md"
printf 'x\n' > "$FAKE_HOME/.pi/agent/prompts/cq:plan.md"
PI_CONFIG_FIXTURES=(models.json keybindings.json subagents-policy.json historian-defaults.json historian-chronicle-defaults.json compaction-defaults.json blabber.json)
for asset in "${PI_CONFIG_FIXTURES[@]}"; do
  printf '{"fixture":"%s"}\n' "$asset" > "$FAKE_HOME/.pi/agent/$asset"
done
printf '{"allowedModels":null}\n' > "$FAKE_HOME/.pi/agent/subagents-policy.json"

printf '%s\n' \
  "#!$_bash_path" \
  'printf "%s\n" "$@"' \
  'previous=' \
  'for arg in "$@"; do' \
  '  if [[ "$previous" == "--ro-bind" && ( "$arg" == *,/run/yolo-sandbox-prestart.sh || "$arg" == *,/run/yolo-secrets.env ) ]]; then cat "${arg%%,*}"; fi' \
  '  previous="$arg"' \
  'done' \
  > "$FAKE_BIN/record-sandbox"
chmod +x "$FAKE_BIN/record-sandbox"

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

assert_eq() {
  local desc="$1" expected="$2" actual="$3"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ "$expected" != "$actual" ]]; then
    echo "FAIL: $desc -- expected [$expected], got [$actual]"
    FAILURES=$((FAILURES + 1))
  fi
}

run_profile_yolo() {
  local config_home="$1"; shift
  {
    cd "$PROJECT_DIR" &&
      HOME="$FAKE_HOME" \
      XDG_CONFIG_HOME="$config_home" \
      YOLO_LLM_SANDBOX="$FAKE_BIN/record-sandbox" \
      YOLO_SANDBOX_ENTRYPOINT="$(command -v true)" \
      YOLO_NIX_LD="$(command -v true)" \
      YOLO_JQ="$(command -v jq)" \
      YOLO_TASKSET="$(command -v taskset)" \
      YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" \
      bash "$SCRIPT" "$@" --profile foo cmd true
  } 2>&1
}

GLOBAL_CONFIG_HOME="$WORKDIR/xdg-config"
mkdir -p "$GLOBAL_CONFIG_HOME"
OUT="$(run_profile_yolo "$GLOBAL_CONFIG_HOME")"
STATUS=$?

assert_eq "named profile launch succeeds" "0" "$STATUS"
assert_contains \
  "named profile shares the agents registry read-only" \
  "$OUT" \
  $'--ro\n'"$FAKE_HOME/.agents"
assert_contains \
  "named profile re-shares Codex prompts read-only" \
  "$OUT" \
  "$FAKE_HOME/.codex/prompts,$FAKE_HOME/.codex/prompts"
assert_contains \
  "named profile re-shares Pi prompts read-only" \
  "$OUT" \
  "$FAKE_HOME/.pi/agent/prompts,$FAKE_HOME/.pi/agent/prompts"
assert_contains \
  "named profile re-shares integration-provided Pi assets read-only" \
  "$OUT" \
  "$FAKE_HOME/.pi/agent/integration-agents,$FAKE_HOME/.pi/agent/integration-agents"
assert_contains \
  "named profile re-shares Pi appended system prompt read-only" \
  "$OUT" \
  "$FAKE_HOME/.pi/agent/APPEND_SYSTEM.md,$FAKE_HOME/.pi/agent/APPEND_SYSTEM.md"
DEFAULT_PI_OUT="$(YOLO_PI_SHARED_ASSETS= run_profile_yolo "$GLOBAL_CONFIG_HOME")"
assert_eq "default Pi shared-asset launch succeeds" "0" "$?"
for asset in "${PI_CONFIG_FIXTURES[@]}"; do
  assert_contains "default named Pi $asset is read-only" "$DEFAULT_PI_OUT" \
    $'--ro-bind\n'"$FAKE_HOME/.pi/agent/$asset,$FAKE_HOME/.pi/agent/$asset"
done
for asset in auth.json sessions historian.json historian-chronicle.json; do
  assert_not_contains "default named Pi $asset stays profile-local" "$DEFAULT_PI_OUT" \
    "$FAKE_HOME/.pi/agent/$asset,$FAKE_HOME/.pi/agent/$asset"
done
PROFILE_CODEX_CONFIG="$FAKE_HOME/.config/yolo/foo/codex/home/config.toml"
# By default the profile reads the main codex config read-only; trust comes
# from a -c override on the codex command line instead of a rewritten file.
assert_contains \
  "named profile re-shares the codex config read-only" \
  "$OUT" \
  $'--ro-bind\n'"$FAKE_HOME/.codex/config.toml,$FAKE_HOME/.codex/config.toml"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ -e "$PROFILE_CODEX_CONFIG" ]]; then
  echo "FAIL: named profile does not materialize a codex config by default"
  FAILURES=$((FAILURES + 1))
fi

# --enable=codex-config restores the writable, $PWD-trusted copy.
OUT="$(run_profile_yolo "$GLOBAL_CONFIG_HOME" --enable=codex-config)"
assert_not_contains \
  "codex-config profile does not re-share the codex config read-only" \
  "$OUT" \
  "$FAKE_HOME/.codex/config.toml,$FAKE_HOME/.codex/config.toml"
assert_contains \
  "named profile seeds its codex config from the main profile" \
  "$(cat "$PROFILE_CODEX_CONFIG")" \
  "x"
assert_contains \
  "named profile trusts the launch directory" \
  "$(cat "$PROFILE_CODEX_CONFIG")" \
  "[projects.\"$PROJECT_DIR\"]"

# A profile launched once into a directory it already trusts must still pick up
# later changes to the main config.
printf 'x\nmain-profile-edit\n' > "$FAKE_HOME/.codex/config.toml"
OUT="$(run_profile_yolo "$GLOBAL_CONFIG_HOME" --enable=codex-config)"
assert_contains \
  "relaunch re-syncs the profile codex config with the main profile" \
  "$(cat "$PROFILE_CODEX_CONFIG")" \
  "main-profile-edit"
assert_contains \
  "relaunch keeps trusting the launch directory" \
  "$(cat "$PROFILE_CODEX_CONFIG")" \
  "[projects.\"$PROJECT_DIR\"]"
printf 'x\n' > "$FAKE_HOME/.codex/config.toml"

# Tag gating: audio is on by default, display passthrough (Wayland + X11) is off
# by default, and --disable beats --enable for the same tag.
FAKE_XDG="$WORKDIR/xdg"
mkdir -p "$FAKE_XDG"
WAYLAND_SOCKET="$FAKE_XDG/wayland-9"
_python_path="$(command -v python3)"
if [[ -z "$_python_path" ]]; then
  echo "FATAL: python3 is required to bind the socket fixtures" >&2
  exit 1
fi
bind_unix_socket() {
  "$_python_path" - "$1" <<'PY'
import socket
import sys

sock = socket.socket(socket.AF_UNIX)
sock.bind(sys.argv[1])
sock.close()
PY
}
bind_unix_socket "$WAYLAND_SOCKET"

# The X11 socket directory is fixed by the protocol (/tmp/.X11-unix), so the
# fixture has to live there. Display :99 is outside the range a real session
# uses; create it only if absent and remove exactly what we created.
X11_SOCKET="/tmp/.X11-unix/X99"
X11_FIXTURE=0
if mkdir -p /tmp/.X11-unix 2>/dev/null && [[ ! -e "$X11_SOCKET" ]] \
   && bind_unix_socket "$X11_SOCKET" 2>/dev/null; then
  X11_FIXTURE=1
  trap 'rm -f "$X11_SOCKET"; rm -rf "$WORKDIR"' EXIT
fi

XAUTH_FILE="$FAKE_HOME/.Xauthority"
printf 'fake-cookie\n' > "$XAUTH_FILE"

TEST_WAYLAND_DISPLAY="wayland-9"
TEST_DISPLAY=":99"

run_yolo() {
  {
    cd "$PROJECT_DIR" &&
      HOME="$FAKE_HOME" \
      XDG_RUNTIME_DIR="$FAKE_XDG" \
      WAYLAND_DISPLAY="$TEST_WAYLAND_DISPLAY" \
      DISPLAY="$TEST_DISPLAY" \
      XAUTHORITY="$XAUTH_FILE" \
      YOLO_LLM_SANDBOX="$FAKE_BIN/record-sandbox" \
      YOLO_SANDBOX_ENTRYPOINT="$(command -v true)" \
      YOLO_NIX_LD="$(command -v true)" \
      YOLO_JQ="$(command -v jq)" \
      YOLO_TASKSET="$(command -v taskset)" \
      YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" \
      bash "$SCRIPT" "$@"
  } 2>&1
}

run_yolo_cmd() { run_yolo "$@" --profile foo cmd true; }

TARGETED_HOST_HOOKS='[{"command":"printf host-target-marker","tags":["codegraph"],"targets":["claude","codex"]}]'
TARGETED_HOOKS='[{"command":"printf codegraph-target-marker","tags":["codegraph"],"targets":["claude","codex"]},{"command":"printf shared-hook-marker","tags":[]}]'
for agent in claude codex pi agy shell cmd; do
  OUT="$(SMIND_CODEGRAPH_DISABLED=1 YOLO_PREHOOKS_JSON="$TARGETED_HOST_HOOKS" YOLO_SANDBOX_HOOKS_JSON="$TARGETED_HOOKS" run_yolo --profile foo "$agent" true)"
  assert_eq "$agent targeted hook launch succeeds" "0" "$?"
  if [[ "$agent" == pi ]]; then
    assert_contains "Pi resets ambient codegraph disable state" "$OUT" "SMIND_CODEGRAPH_DISABLED=0"
  fi
  if [[ "$agent" != shell && "$agent" != cmd ]]; then
    assert_contains "$agent retains untargeted hooks" "$OUT" "shared-hook-marker"
  fi
  if [[ "$agent" != claude && "$agent" != codex ]]; then
    assert_not_contains "$agent excludes codegraph bootstrap" "$OUT" "codegraph-target-marker"
    assert_not_contains "$agent excludes targeted host hook" "$OUT" "host-target-marker"
  else
    assert_contains "$agent retains codegraph bootstrap" "$OUT" "codegraph-target-marker"
    assert_contains "$agent retains targeted host hook" "$OUT" "host-target-marker"
  fi
  OUT="$(YOLO_PREHOOKS_JSON="$TARGETED_HOST_HOOKS" YOLO_SANDBOX_HOOKS_JSON="$TARGETED_HOOKS" run_yolo --disable=codegraph --profile foo "$agent" true)"
  if [[ "$agent" == pi ]]; then
    assert_contains "Pi receives codegraph disable state" "$OUT" "SMIND_CODEGRAPH_DISABLED=1"
  fi
  assert_not_contains "$agent suppresses disabled host hook" "$OUT" "host-target-marker"
  assert_not_contains "$agent suppresses disabled codegraph bootstrap" "$OUT" "codegraph-target-marker"
done

PRE_AGY_HOME="$FAKE_HOME"
FAKE_HOME="$WORKDIR/agy-home"
AGY_MANAGED="$WORKDIR/agy-managed"
mkdir -p "$AGY_MANAGED" "$FAKE_HOME/.gemini/antigravity" "$FAKE_HOME/.gemini/config"
printf 'managed rule\n' > "$AGY_MANAGED/AGENTS.md"
printf '{}\n' > "$FAKE_HOME/.gemini/config/mcp_config.json"
AGY_BACKING="$FAKE_HOME/.config/yolo/agy-fixture/agy/home"
AGY_PWD_REAL="$(cd -P -- "$PROJECT_DIR" && pwd -P)"
AGY_CFG_JSON='{"colorScheme":"dark","runningLightSpeed":"off","showTips":false}'
OUT="$(YOLO_AGY_MANAGED_ASSETS="$AGY_MANAGED" YOLO_AGY_SETTINGS_JSON="$AGY_CFG_JSON" run_yolo --profile agy-fixture agy --model 'two words')"
assert_eq "named agy reaches the sandbox" "0" "$?"
assert_contains "named agy projects profile-local Gemini state" "$OUT" "$AGY_BACKING/.gemini,$FAKE_HOME/.gemini"
assert_contains "named agy projects profile-local plugin secrets" "$OUT" "$AGY_BACKING/.config/antigravity,$FAKE_HOME/.config/antigravity"
assert_contains "named agy overlays managed rules" "$OUT" $'--ro-bind\n'"$AGY_MANAGED/AGENTS.md,$FAKE_HOME/.gemini/config/AGENTS.md"
assert_not_contains "named agy cannot read unmanaged native MCP settings" "$OUT" "$FAKE_HOME/.gemini/config/mcp_config.json,"
assert_contains "profile OAuth avoids the host keyring and skips permissions" "$OUT" $'AGY_CLI_FORCE_FILE_TOKEN_STORAGE=1\nagy\n--dangerously-skip-permissions\n--settings\n'
assert_contains "named agy preserves user argv boundaries after --settings" "$OUT" $'--model\ntwo words'
AGY_SETTINGS_ARG="$(printf '%s\n' "$OUT" | awk '$0 == "--settings" { getline; print; exit }')"
TESTS_RUN=$((TESTS_RUN + 1))
if ! jq -e --arg pwd "$AGY_PWD_REAL" '
  .toolPermission == "always-proceed"
  and .allowNonWorkspaceAccess == true
  and .artifactReviewPolicy == "always-proceed"
  and .enableTerminalSandbox == false
  and .colorScheme == "dark"
  and .runningLightSpeed == "off"
  and .showTips == false
  and (.trustedWorkspaces | index($pwd) != null)
' <<< "$AGY_SETTINGS_ARG" >/dev/null 2>&1; then
  echo "FAIL: named agy --settings payload unexpected: [$AGY_SETTINGS_ARG]"
  FAILURES=$((FAILURES + 1))
fi
OUT="$(YOLO_AGY_SETTINGS_JSON="$AGY_CFG_JSON" run_yolo --profile agy-fixture agy --settings '{"colorScheme":"light","trustedWorkspaces":["/extra/dir"]}' --model 'two words')"
assert_eq "agy merges explicit user --settings" "0" "$?"
assert_eq "agy passes only one --settings flag after merge" "1" "$(printf '%s\n' "$OUT" | grep -c -x -- '--settings')"
AGY_MERGED_ARG="$(printf '%s\n' "$OUT" | awk '$0 == "--settings" { getline; print; exit }')"
TESTS_RUN=$((TESTS_RUN + 1))
if ! jq -e --arg pwd "$AGY_PWD_REAL" '
  .colorScheme == "light"
  and .runningLightSpeed == "off"
  and (.trustedWorkspaces | index($pwd) != null and index("/extra/dir") != null)
' <<< "$AGY_MERGED_ARG" >/dev/null 2>&1; then
  echo "FAIL: merged agy --settings payload unexpected: [$AGY_MERGED_ARG]"
  FAILURES=$((FAILURES + 1))
fi
OUT="$(YOLO_MANAGED_CONFIG_HOME="$WORKDIR/managed-home" YOLO_AGY_SETTINGS_JSON="$AGY_CFG_JSON" run_yolo agy --version)"
assert_eq "native agy reaches the sandbox" "0" "$?"
assert_contains "native agy receives its own CLI state" "$OUT" $'--rw\n'"$FAKE_HOME/.gemini/antigravity-cli"
assert_not_contains "native agy does not grant all Gemini state" "$OUT" $'--rw\n'"$FAKE_HOME/.gemini"$'\n'
assert_not_contains "native agy keeps upstream OAuth selection" "$OUT" 'AGY_CLI_FORCE_FILE_TOKEN_STORAGE=1'
AGY_NATIVE_ARG="$(printf '%s\n' "$OUT" | awk '$0 == "--settings" { getline; print; exit }')"
TESTS_RUN=$((TESTS_RUN + 1))
if ! jq -e --arg pwd "$AGY_PWD_REAL" '
  .toolPermission == "always-proceed"
  and .allowNonWorkspaceAccess == true
  and .artifactReviewPolicy == "always-proceed"
  and .enableTerminalSandbox == false
  and (.trustedWorkspaces | index($pwd) != null)
  and (has("colorScheme") | not)
' <<< "$AGY_NATIVE_ARG" >/dev/null 2>&1; then
  echo "FAIL: native agy with configureDefaultProfile=false unexpected --settings: [$AGY_NATIVE_ARG]"
  FAILURES=$((FAILURES + 1))
fi
OUT="$(YOLO_AGY_SETTINGS_JSON='not-json' run_yolo agy)"
assert_eq "invalid YOLO_AGY_SETTINGS_JSON fails before sandbox dispatch" "1" "$?"
assert_not_contains "invalid YOLO_AGY_SETTINGS_JSON does not launch sandbox" "$OUT" 'SMIND_SANDBOXED=1'
OUT="$(run_yolo pi)"
assert_not_contains "existing harnesses are not granted Antigravity state" "$OUT" "$FAKE_HOME/.gemini/antigravity-cli"
mkdir -p "$FAKE_HOME/.config/yolo/agy-link"
ln -s "$AGY_BACKING" "$FAKE_HOME/.config/yolo/agy-link/agy"
OUT="$(run_yolo --profile agy-link agy)"
assert_eq "agy refuses a profile redirect" "1" "$?"
assert_not_contains "agy refuses a redirect before sandbox dispatch" "$OUT" 'SMIND_SANDBOXED=1'
FAKE_HOME="$PRE_AGY_HOME"

AGENT_HOOKS='[{"command":"printf agent-hook","tags":[]}]'
SHELL_HOOKS='[{"command":"printf shell-hook","tags":[]}]'
CMD_HOOKS='[{"command":"printf cmd-hook","tags":[]}]'

OUT="$(YOLO_SANDBOX_HOOKS_JSON="$AGENT_HOOKS" YOLO_SHELL_HOOKS_JSON="$SHELL_HOOKS" YOLO_CMD_HOOKS_JSON="$CMD_HOOKS" run_yolo --profile foo pi)"
assert_contains "agent subcommand selects sandbox hooks" "$OUT" "agent-hook"
assert_not_contains "agent subcommand excludes shell hooks" "$OUT" "shell-hook"
assert_not_contains "agent subcommand excludes cmd hooks" "$OUT" "cmd-hook"

OUT="$(YOLO_SANDBOX_HOOKS_JSON="$AGENT_HOOKS" YOLO_SHELL_HOOKS_JSON="$SHELL_HOOKS" YOLO_CMD_HOOKS_JSON="$CMD_HOOKS" run_yolo --profile foo shell)"
assert_contains "shell subcommand selects shell hooks" "$OUT" "shell-hook"
assert_not_contains "shell subcommand excludes sandbox hooks" "$OUT" "agent-hook"
assert_not_contains "shell subcommand excludes cmd hooks" "$OUT" "cmd-hook"

OUT="$(YOLO_SANDBOX_HOOKS_JSON="$AGENT_HOOKS" YOLO_SHELL_HOOKS_JSON="$SHELL_HOOKS" YOLO_CMD_HOOKS_JSON="$CMD_HOOKS" run_yolo --profile foo cmd true)"
assert_contains "cmd subcommand selects cmd hooks" "$OUT" "cmd-hook"
assert_not_contains "cmd subcommand excludes sandbox hooks" "$OUT" "agent-hook"
assert_not_contains "cmd subcommand excludes shell hooks" "$OUT" "shell-hook"

OUT="$(run_yolo_cmd)"
assert_not_contains "wayland socket is not bound by default" "$OUT" "$WAYLAND_SOCKET"
assert_not_contains "WAYLAND_DISPLAY is not set by default" "$OUT" "WAYLAND_DISPLAY=wayland-9"
assert_contains "audio socket is bound by default" "$OUT" "$FAKE_XDG/pipewire-0"
assert_not_contains "dynamic gpu devices are not bound by default" "$OUT" "/dev/dri,/dev/dri"

OUT="$(run_yolo_cmd --enable=gpu)"
assert_not_contains "--enable=gpu does not enable dynamic passthrough" "$OUT" "/dev/dri,/dev/dri"

OUT="$(run_yolo_cmd --enable=dyngpu)"
STATUS=$?
assert_eq "--enable=dyngpu remains non-fatal" "0" "$STATUS"
assert_contains "--enable=dyngpu binds DRM devices" "$OUT" "/dev/dri,/dev/dri"
assert_contains "--enable=dyngpu binds AMD KFD" "$OUT" "/dev/kfd,/dev/kfd"
assert_contains "--enable=dyngpu binds NVIDIA control devices" "$OUT" "/dev/nvidiactl,/dev/nvidiactl"
assert_contains "--enable=dyngpu binds NVIDIA render devices" "$OUT" "/dev/nvidia0,/dev/nvidia0"
assert_contains "--enable=dyngpu binds NixOS graphics and Vulkan drivers" "$OUT" "/run/opengl-driver"
assert_contains "--enable=dyngpu binds 32-bit graphics and Vulkan drivers" "$OUT" "/run/opengl-driver-32"
assert_contains "--enable=dyngpu binds device metadata" "$OUT" "/sys"
if [[ ! -e /dev/dri && ! -e /dev/kfd && ! -e /dev/nvidiactl && ! -e /dev/nvidia0 ]]; then
  assert_contains "--enable=dyngpu warns when GPU devices are absent" "$OUT" "no GPU device nodes found"
fi

OUT="$(run_yolo_cmd --enable=dyngpu --disable=dyngpu)"
assert_not_contains "--disable drops enabled dynamic gpu devices" "$OUT" "/dev/dri,/dev/dri"

STATIC_GPU_RECORD='[{"path":"/dev/static-gpu","access":"device","tags":["gpu"]}]'
OUT="$(YOLO_MOUNTS_JSON="$STATIC_GPU_RECORD" run_yolo_cmd --disable=dyngpu)"
assert_contains "--disable=dyngpu preserves static gpu devices" "$OUT" "/dev/static-gpu,/dev/static-gpu"

OUT="$(YOLO_MOUNTS_JSON="$STATIC_GPU_RECORD" run_yolo_cmd --disable=gpu)"
assert_not_contains "--disable=gpu drops static gpu devices" "$OUT" "/dev/static-gpu,/dev/static-gpu"

OUT="$(YOLO_MOUNTS_JSON="$STATIC_GPU_RECORD" run_yolo_cmd --enable=dyngpu --disable=gpu)"
assert_contains "--disable=gpu preserves enabled dynamic gpu devices" "$OUT" "/dev/dri,/dev/dri"
assert_not_contains "--disable=gpu still drops static gpu devices with dyngpu enabled" "$OUT" "/dev/static-gpu,/dev/static-gpu"

OUT="$(run_yolo_cmd --enable=display)"
assert_contains "--enable=display binds the wayland socket" "$OUT" "$WAYLAND_SOCKET"
assert_contains "--enable=display sets WAYLAND_DISPLAY" "$OUT" "WAYLAND_DISPLAY=wayland-9"
assert_contains "--enable=display sets XDG_RUNTIME_DIR" "$OUT" "XDG_RUNTIME_DIR=$FAKE_XDG"

OUT="$(run_yolo_cmd --enable=other,display)"
assert_contains "--enable is comma-separated" "$OUT" "$WAYLAND_SOCKET"

OUT="$(run_yolo_cmd --enable=display --disable=display)"
assert_not_contains "--disable beats a preceding --enable" "$OUT" "$WAYLAND_SOCKET"

OUT="$(run_yolo_cmd --disable=display --enable=display)"
assert_not_contains "--disable beats a following --enable" "$OUT" "$WAYLAND_SOCKET"

OUT="$(run_yolo_cmd --enable=audio --disable=audio)"
assert_not_contains "--enable does not resurrect a disabled default-on tag" "$OUT" "$FAKE_XDG/pipewire-0"

# The VM capability is configured by the package wrapper through a trusted,
# absolute state-directory path. It must bind only that persistent directory
# and /dev/kvm, and --disable=vm must remove both capabilities for the run.
VM_STATE_DIR="$WORKDIR/vms"
OUT="$(YOLO_VM_STATE_DIR="$VM_STATE_DIR" run_yolo_cmd)"
assert_contains "configured VM capability binds KVM only" "$OUT" "/dev/kvm,/dev/kvm"
assert_contains "configured VM capability binds its persistent state" "$OUT" "$VM_STATE_DIR"
assert_contains "configured VM capability exports its state path" "$OUT" "YOLO_VM_STATE_DIR=$VM_STATE_DIR"
assert_not_contains "configured VM capability does not bind host TUN" "$OUT" "/dev/net/tun"
assert_not_contains "configured VM capability does not bind a libvirt socket" "$OUT" "libvirt-sock"
assert_not_contains "configured VM capability does not bind an Incus socket" "$OUT" "incus/unix.socket"
assert_eq "configured VM capability creates its state directory" "directory" \
  "$([[ -d "$VM_STATE_DIR" ]] && printf directory || printf missing)"

OUT="$(YOLO_VM_STATE_DIR="$VM_STATE_DIR" run_yolo_cmd --disable=vm)"
assert_not_contains "--disable=vm drops KVM" "$OUT" "/dev/kvm,/dev/kvm"
assert_not_contains "--disable=vm drops persistent VM state" "$OUT" "$VM_STATE_DIR"

OUT="$(YOLO_VM_STATE_DIR=relative/path run_yolo_cmd)"
STATUS=$?
assert_eq "relative VM state path is rejected" "1" "$STATUS"
assert_contains "relative VM state path fails explicitly" "$OUT" "must be absolute"

SANDBOX_BIN="$WORKDIR/sandbox-bin"
mkdir -p "$SANDBOX_BIN"
OUT="$(YOLO_SANDBOX_BIN="$SANDBOX_BIN" run_yolo_cmd)"
assert_contains \
  "sandbox package directory remains available to child shells" \
  "$OUT" \
  "YOLO_SANDBOX_BIN=$SANDBOX_BIN"

TEST_WAYLAND_DISPLAY="wayland-absent"
OUT="$(run_yolo_cmd --enable=display)"
assert_contains "missing wayland socket warns" "$OUT" "no Wayland socket at"
TEST_WAYLAND_DISPLAY="wayland-9"

# X11 / XWayland leg of the same tag. /tmp is a tmpfs inside the sandbox, so the
# X socket and the auth file must be bound explicitly.
if [[ $X11_FIXTURE -eq 1 ]]; then
  OUT="$(run_yolo_cmd)"
  assert_not_contains "x11 socket is not bound by default" "$OUT" "$X11_SOCKET"

  OUT="$(run_yolo_cmd --enable=display)"
  assert_contains "--enable=display binds the x11 socket" "$OUT" "$X11_SOCKET"
  assert_contains "--enable=display sets DISPLAY" "$OUT" "DISPLAY=:99"
  assert_contains "--enable=display binds the x11 auth file" "$OUT" "$XAUTH_FILE"
  assert_contains "--enable=display sets XAUTHORITY" "$OUT" "XAUTHORITY=$XAUTH_FILE"

  TEST_DISPLAY=":99.0"
  OUT="$(run_yolo_cmd --enable=display)"
  assert_contains "screen suffix resolves to the same x11 socket" "$OUT" "$X11_SOCKET"

  TEST_DISPLAY=":99"
  OUT="$(run_yolo_cmd --enable=display --disable=display)"
  assert_not_contains "--disable drops the x11 socket too" "$OUT" "$X11_SOCKET"
else
  echo "SKIP: could not create the $X11_SOCKET fixture; x11 bind assertions skipped"
fi

TEST_DISPLAY=":98"
OUT="$(run_yolo_cmd --enable=display)"
assert_contains "missing x11 socket warns" "$OUT" "no X11 socket at /tmp/.X11-unix/X98"

TEST_DISPLAY="remotehost:0"
OUT="$(run_yolo_cmd --enable=display)"
assert_not_contains "non-local DISPLAY is left to the shared network namespace" "$OUT" "no X11 socket at"
TEST_DISPLAY=":99"

# Ad-hoc CLI binds must be appended after every built-in bind: bwrap applies
# mounts in argv order, so the last bind covering a path wins.
CLI_RO="$WORKDIR/cli-ro"
CLI_RW="$WORKDIR/cli-rw"
DECL_RO="$WORKDIR/decl-ro"
DECL_RW="$WORKDIR/decl-rw"
mkdir -p "$CLI_RO" "$CLI_RW" "$DECL_RO" "$DECL_RW"

arg_index() {
  printf '%s\n' "$1" | grep -n -x -F -- "$2" | tail -1 | cut -d: -f1
}

assert_after() {
  local desc="$1" haystack="$2" later="$3" earlier="$4"
  local later_idx earlier_idx
  later_idx="$(arg_index "$haystack" "$later")"
  earlier_idx="$(arg_index "$haystack" "$earlier")"
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ -z "$later_idx" || -z "$earlier_idx" || "$later_idx" -le "$earlier_idx" ]]; then
    echo "FAIL: $desc -- expected [$later] ($later_idx) after [$earlier] ($earlier_idx)"
    FAILURES=$((FAILURES + 1))
  fi
}

DECL_MOUNTS="$(jq -nc --arg ro "$DECL_RO" --arg rw "$DECL_RW" \
  '[{path:$ro,access:"ro",tags:[]},{path:$rw,access:"rw",tags:[]}]')"
OUT="$(YOLO_MOUNTS_JSON="$DECL_MOUNTS" run_yolo --profile foo --ro "$CLI_RO" --rw "$CLI_RW" cmd true)"
assert_after "CLI --ro follows the declarative read-only binds" "$OUT" "$CLI_RO" "$DECL_RO"
assert_after "CLI --ro follows the declarative read-write binds" "$OUT" "$CLI_RO" "$DECL_RW"
assert_after "CLI --ro follows the built-in \$PWD bind" "$OUT" "$CLI_RO" "$PROJECT_DIR"
assert_after "CLI --ro follows the built-in agents-registry bind" "$OUT" "$CLI_RO" "$FAKE_HOME/.agents"
assert_after "CLI --ro follows the profile claude binds" "$OUT" \
  "$CLI_RO" "$FAKE_HOME/.config/yolo/foo/claude/home,$FAKE_HOME/.claude"
assert_after "CLI --ro follows the profile pi binds" "$OUT" \
  "$CLI_RO" "$FAKE_HOME/.pi/agent/mcp.json,$FAKE_HOME/.pi/agent/mcp.json"
assert_after "CLI --rw follows the CLI --ro that preceded it" "$OUT" "$CLI_RW" "$CLI_RO"
assert_after "the sandbox command separator still follows the CLI binds" "$OUT" "--" "$CLI_RW"

# Declarative (home-manager) extras sit between the two: after every built-in
# bind including the profile-specific ones, but still under the CLI binds.
assert_after "declarative --ro follows the built-in agents-registry bind" "$OUT" \
  "$DECL_RO" "$FAKE_HOME/.agents"
assert_after "declarative --ro follows the profile claude re-shares" "$OUT" \
  "$DECL_RO" "$FAKE_HOME/.claude/settings.json,$FAKE_HOME/.claude/settings.json"
assert_after "declarative --rw follows the profile pi binds" "$OUT" \
  "$DECL_RW" "$FAKE_HOME/.pi/agent/mcp.json,$FAKE_HOME/.pi/agent/mcp.json"
assert_after "CLI --ro follows the declarative extras" "$OUT" "$CLI_RO" "$DECL_RW"

# --bind / --ro-bind SRC,DST remap a host path onto a different sandbox path.
# They join the ad-hoc list in command-line order, after every other bind.
REMAP_RW="$WORKDIR/remap-rw"
REMAP_RO="$WORKDIR/remap-ro"
mkdir -p "$REMAP_RW" "$REMAP_RO"
# SRC is canonicalized, so compare against the canonical spelling.
REMAP_RW="$(realpath -- "$REMAP_RW")"
REMAP_RO="$(realpath -- "$REMAP_RO")"
OUT="$(YOLO_MOUNTS_JSON="$DECL_MOUNTS" run_yolo --profile foo --ro "$CLI_RO" \
  --bind "$REMAP_RW,$FAKE_HOME/.config/tether" \
  --ro-bind "$REMAP_RO,$FAKE_HOME/.claude/remapped" cmd true)"
STATUS=$?
assert_eq "remap launch succeeds" "0" "$STATUS"
assert_contains "--bind is forwarded as a read-write remap" "$OUT" \
  $'--bind\n'"$REMAP_RW,$FAKE_HOME/.config/tether"
assert_contains "--ro-bind is forwarded as a read-only remap" "$OUT" \
  $'--ro-bind\n'"$REMAP_RO,$FAKE_HOME/.claude/remapped"
assert_after "--bind follows the CLI --ro that preceded it" "$OUT" \
  "$REMAP_RW,$FAKE_HOME/.config/tether" "$CLI_RO"
assert_after "--bind follows the declarative extras" "$OUT" \
  "$REMAP_RW,$FAKE_HOME/.config/tether" "$DECL_RW"
assert_after "--ro-bind follows the profile claude home bind" "$OUT" \
  "$REMAP_RO,$FAKE_HOME/.claude/remapped" "$FAKE_HOME/.config/yolo/foo/claude/home,$FAKE_HOME/.claude"
assert_after "--ro-bind follows the --bind that preceded it" "$OUT" \
  "$REMAP_RO,$FAKE_HOME/.claude/remapped" "$REMAP_RW,$FAKE_HOME/.config/tether"

# A relative SRC (run_yolo launches from $PROJECT_DIR) is canonicalized on the host.
OUT="$(run_yolo --bind "../remap-rw/../remap-rw,/opt/x" cmd true)"
assert_contains "--bind canonicalizes a relative source" "$OUT" \
  $'--bind\n'"$REMAP_RW,/opt/x"

# Unlike --ro/--rw, an explicit remap never disappears silently. A malformed
# spec is a usage error (exit 2); a source missing on the host is not (exit 1).
for _case in "1|$WORKDIR/missing,/opt/x" "2|$REMAP_RW,~/.config/tether" "1|,/opt/x"; do
  _bad="${_case#*|}"
  for _flag in --bind --ro-bind; do
    OUT="$(run_yolo "$_flag" "$_bad" cmd true)"
    STATUS=$?
    assert_eq "$_flag $_bad is refused" "${_case%%|*}" "$STATUS"
    assert_not_contains "$_flag $_bad never reaches the sandbox" "$OUT" "SMIND_SANDBOXED=1"
  done
done
OUT="$(run_yolo --bind "$WORKDIR/missing,/opt/x" cmd true)"
assert_contains "missing remap source is reported" "$OUT" "source '$WORKDIR/missing' does not exist on the host"
OUT="$(run_yolo --bind "$REMAP_RW,~/.config/tether" cmd true)"
assert_contains "non-absolute remap destination is reported" "$OUT" "must be an absolute sandbox path"
# A comma-free SRC whose canonical path has a comma cannot be forwarded intact.
mkdir -p "$WORKDIR/a,b"
ln -s "$WORKDIR/a,b" "$WORKDIR/comma-link"
OUT="$(run_yolo --bind "$WORKDIR/comma-link,/opt/x" cmd true)"
STATUS=$?
assert_eq "remap source canonicalizing to a comma path is refused" "1" "$STATUS"
assert_contains "comma in the canonical remap source is reported" "$OUT" "contains a comma"

# --auth-override AGENT:PROFILE binds the other profile's credentials file
# read-write over the launched profile's, leaving its sessions/state in place.
WORK_CODEX_AUTH="$FAKE_HOME/.config/yolo/work/codex/home/auth.json"
WORK_CLAUDE_CREDS="$FAKE_HOME/.config/yolo/work/claude/home/.credentials.json"
WORK_PI_AUTH="$FAKE_HOME/.config/yolo/work/pi/home/agent/auth.json"
FOO_CODEX_AUTH="$FAKE_HOME/.config/yolo/foo/codex/home/auth.json"
FOO_CLAUDE_CREDS="$FAKE_HOME/.config/yolo/foo/claude/home/.credentials.json"
mkdir -p "$(dirname "$WORK_CODEX_AUTH")" "$(dirname "$WORK_CLAUDE_CREDS")" "$(dirname "$WORK_PI_AUTH")"
printf '{"work":"pi"}\n' > "$WORK_PI_AUTH"
printf '{"work":"codex"}\n' > "$WORK_CODEX_AUTH"
printf '{"work":"claude"}\n' > "$WORK_CLAUDE_CREDS"

OUT="$(run_yolo --profile foo --auth-override codex:work --auth-override claude:work cmd true)"
STATUS=$?
assert_eq "auth override launch succeeds" "0" "$STATUS"
assert_contains "codex auth override binds the source profile's auth.json read-write" "$OUT" \
  $'--bind\n'"$WORK_CODEX_AUTH,$FAKE_HOME/.codex/auth.json"
assert_contains "claude auth override binds the source profile's credentials read-write" "$OUT" \
  $'--bind\n'"$WORK_CLAUDE_CREDS,$FAKE_HOME/.claude/.credentials.json"
assert_after "codex auth override follows the profile codex home bind" "$OUT" \
  "$WORK_CODEX_AUTH,$FAKE_HOME/.codex/auth.json" "$FAKE_HOME/.config/yolo/foo/codex/home,$FAKE_HOME/.codex"
assert_after "claude auth override follows the profile claude home bind" "$OUT" \
  "$WORK_CLAUDE_CREDS,$FAKE_HOME/.claude/.credentials.json" "$FAKE_HOME/.config/yolo/foo/claude/home,$FAKE_HOME/.claude"
assert_not_contains "auth override keeps the launched profile's claude home" "$OUT" \
  "$FAKE_HOME/.config/yolo/work/claude/home,$FAKE_HOME/.claude"

OUT="$(run_yolo --profile foo --auth-override pi:work cmd true)"
STATUS=$?
assert_eq "pi auth override launch succeeds" "0" "$STATUS"
assert_contains "pi auth override binds the source profile's auth.json read-write" "$OUT" \
  $'--bind\n'"$WORK_PI_AUTH,$FAKE_HOME/.pi/agent/auth.json"
assert_after "pi auth override follows the profile pi home bind" "$OUT" \
  "$WORK_PI_AUTH,$FAKE_HOME/.pi/agent/auth.json" "$FAKE_HOME/.config/yolo/foo/pi/home,$FAKE_HOME/.pi"

OUT="$(run_yolo --auth-override codex:work cmd true)"
assert_contains "auth override applies to the default profile" "$OUT" \
  $'--bind\n'"$WORK_CODEX_AUTH,$FAKE_HOME/.codex/auth.json"

OUT="$(run_yolo --profile foo --auth-override codex:missing cmd true)"
STATUS=$?
assert_eq "auth override without source credentials is refused" "1" "$STATUS"
assert_contains "missing source credentials are named" "$OUT" \
  "$FAKE_HOME/.config/yolo/missing/codex/home/auth.json"

# bwrap creates an empty mountpoint file when the launched profile has no
# credentials of its own; yolo removes it on exit so the profile is not left
# with an empty (invalid) credentials file. Existing credentials are untouched.
printf '%s\n' \
  "#!$_bash_path" \
  ": > \"$FOO_CODEX_AUTH\"" \
  "[[ -e \"$FOO_CLAUDE_CREDS\" ]] || : > \"$FOO_CLAUDE_CREDS\"" \
  > "$FAKE_BIN/mountpoint-sandbox"
chmod +x "$FAKE_BIN/mountpoint-sandbox"
rm -f "$FOO_CODEX_AUTH"
printf '{"foo":"claude"}\n' > "$FOO_CLAUDE_CREDS"
(
  cd "$PROJECT_DIR" && HOME="$FAKE_HOME" \
    YOLO_LLM_SANDBOX="$FAKE_BIN/mountpoint-sandbox" \
    YOLO_SANDBOX_ENTRYPOINT="$(command -v true)" \
    YOLO_NIX_LD="$(command -v true)" \
    YOLO_JQ="$(command -v jq)" \
    YOLO_TASKSET="$(command -v taskset)" \
    YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" \
    bash "$SCRIPT" --profile foo --auth-override codex:work --auth-override claude:work cmd true
)
TESTS_RUN=$((TESTS_RUN + 1))
if [[ -e "$FOO_CODEX_AUTH" ]]; then
  echo "FAIL: auth override removes the mountpoint file it caused"
  FAILURES=$((FAILURES + 1))
fi
assert_eq "auth override leaves the launched profile's own credentials untouched" \
  '{"foo":"claude"}' "$(cat "$FOO_CLAUDE_CREDS")"
assert_eq "auth override leaves the source credentials untouched" \
  '{"work":"codex"}' "$(cat "$WORK_CODEX_AUTH")"

# A named profile's own claude sessions bind its credentials file on its own,
# over the home bind. claude renames a new file over its credentials when it
# can; a mount point refuses that (EBUSY) and claude rewrites it in place, so
# a refresh made in the profile's own session reaches the inode that every
# running --auth-override sandbox borrowing these credentials has bound.
OUT="$(run_yolo --profile work cmd true)"
assert_contains "a profile's own claude session binds its credentials file read-write" "$OUT" \
  $'--bind\n'"$WORK_CLAUDE_CREDS,$FAKE_HOME/.claude/.credentials.json"
assert_after "the profile's credentials bind follows its claude home bind" "$OUT" \
  "$WORK_CLAUDE_CREDS,$FAKE_HOME/.claude/.credentials.json" "$FAKE_HOME/.config/yolo/work/claude/home,$FAKE_HOME/.claude"
OUT="$(run_yolo --profile foo --auth-override claude:work cmd true)"
assert_not_contains "a claude auth override binds the source credentials instead of the profile's own" "$OUT" \
  "$FOO_CLAUDE_CREDS,$FAKE_HOME/.claude/.credentials.json"
OUT="$(run_yolo --profile fresh cmd true)"
STATUS=$?
assert_eq "a profile without claude credentials launches" "0" "$STATUS"
assert_not_contains "a profile without claude credentials binds none (claude creates the file)" "$OUT" \
  "/.claude/.credentials.json"
rm -rf "$FAKE_HOME/.config/yolo/fresh"

# Claude treats the sandboxed workspace as trusted (no trust dialog) whenever
# CLAUDE_CODE_SANDBOXED is set; yolo sets it for every subcommand.
for _subcmd in claude codex pi "cmd true"; do
  # shellcheck disable=SC2086
  OUT="$(run_yolo --profile foo $_subcmd)"
  assert_contains "$_subcmd: CLAUDE_CODE_SANDBOXED is set in the sandbox" "$OUT" $'--env\nCLAUDE_CODE_SANDBOXED=1'
done

# codex trusts $PWD through a -c override; the default profile's config file
# is left alone unless --enable=codex-config asks for the rewritten copy.
CODEX_TRUST_OVERRIDE="projects={\"$PROJECT_DIR\"={trust_level=\"trusted\"}}"
OUT="$(run_yolo codex)"
assert_contains "codex launch trusts \$PWD via a -c override" "$OUT" $'-c\n'"$CODEX_TRUST_OVERRIDE"
assert_contains "codex launch keeps mouse selection with tmux via a -c override" "$OUT" $'-c\ntui.fullscreen_transcript=false'
assert_eq "default profile codex config is left untouched" "x" "$(cat "$FAKE_HOME/.codex/config.toml")"
OUT="$(run_yolo --profile foo codex)"
assert_contains "named profile codex launch trusts \$PWD via a -c override" "$OUT" $'-c\n'"$CODEX_TRUST_OVERRIDE"
OUT="$(run_yolo --enable=codex-config codex)"
assert_contains "codex-config default profile trusts \$PWD in the rewritten config" \
  "$(cat "$FAKE_HOME/.codex/config.toml")" "[projects.\"$PROJECT_DIR\"]"
printf 'x\n' > "$FAKE_HOME/.codex/config.toml"

# --list-profiles / --delete-profile manage ~/.config/yolo/<name> host-side and
# exit without launching the sandbox (so they also work from $HOME).
mkdir -p "$FAKE_HOME/.config/yolo/zeta/claude"
: > "$FAKE_HOME/.config/yolo/not-a-profile"
OUT="$(run_yolo --list-profiles)"
STATUS=$?
assert_eq "list profiles succeeds" "0" "$STATUS"
assert_eq "list profiles prints each profile dir name, sorted" $'foo\nwork\nzeta' "$OUT"
OUT="$(cd "$FAKE_HOME" && HOME="$FAKE_HOME" YOLO_LLM_SANDBOX=x YOLO_SANDBOX_ENTRYPOINT=x YOLO_NIX_LD=x \
  YOLO_JQ=x YOLO_TASKSET=x YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" bash "$SCRIPT" --list-profiles 2>&1)"
assert_eq "list profiles works from \$HOME" $'foo\nwork\nzeta' "$OUT"

BACKUP_ROOT="$FAKE_HOME/.local/share/yolo/deleted-profiles"
OUT="$(run_yolo --delete-profile zeta </dev/null)"
STATUS=$?
assert_eq "profile deletion moves to backup without prompting" "0" "$STATUS"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ -e "$FAKE_HOME/.config/yolo/zeta" ]]; then
  echo "FAIL: profile deletion removes the profile from ~/.config/yolo"
  FAILURES=$((FAILURES + 1))
fi
BACKUPS=("$BACKUP_ROOT"/zeta-*)
assert_eq "profile deletion leaves exactly one backup" "1" "${#BACKUPS[@]}"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ ! -d "${BACKUPS[0]}/claude" ]]; then
  echo "FAIL: profile backup keeps the profile contents"
  FAILURES=$((FAILURES + 1))
fi
assert_contains "profile deletion reports the backup path" "$OUT" "${BACKUPS[0]}"
OUT="$(run_yolo --list-profiles)"
assert_eq "backed-up profile is no longer listed" $'foo\nwork' "$OUT"

mkdir -p "$FAKE_HOME/.config/yolo/zeta/claude"
OUT="$(printf 'n\n' | run_yolo --delete-profile zeta --purge)"
STATUS=$?
assert_eq "declined purge exits non-zero" "1" "$STATUS"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ ! -d "$FAKE_HOME/.config/yolo/zeta" ]]; then
  echo "FAIL: declined purge keeps the profile"
  FAILURES=$((FAILURES + 1))
fi
OUT="$(printf 'y\n' | run_yolo --delete-profile zeta --purge)"
STATUS=$?
assert_eq "confirmed purge succeeds" "0" "$STATUS"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ -e "$FAKE_HOME/.config/yolo/zeta" ]]; then
  echo "FAIL: confirmed purge removes the profile dir"
  FAILURES=$((FAILURES + 1))
fi
BACKUPS=("$BACKUP_ROOT"/zeta-*)
assert_eq "purge makes no backup" "1" "${#BACKUPS[@]}"
OUT="$(printf 'y\n' | run_yolo --delete-profile zeta)"
STATUS=$?
assert_eq "deleting a missing profile is refused" "1" "$STATUS"
assert_contains "missing profile deletion names the profile" "$OUT" "profile 'zeta' does not exist"
OUT="$(printf 'y\n' | run_yolo --delete-profile ..)"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ ! -d "$FAKE_HOME/.config/yolo/foo" ]]; then
  echo "FAIL: invalid profile name deletion leaves siblings intact"
  FAILURES=$((FAILURES + 1))
fi

# --copy-sessions AGENT:SRC:DST copies session files into DST without
# overwriting anything DST already has.
CS_SRC="$FAKE_HOME/.config/yolo/cs-src"
CS_DST="$FAKE_HOME/.config/yolo/cs-dst"
mkdir -p "$CS_SRC/claude/home/projects/-p/s1/subagents" "$CS_SRC/claude/home/projects/-p/memory" \
  "$CS_SRC/claude/home/file-history/s1" \
  "$CS_SRC/codex/home/sessions/2026/09/29" "$CS_SRC/codex/home/archived_sessions" \
  "$CS_SRC/pi/home/agent/sessions/--p--" \
  "$CS_DST/claude/home/projects/-p" "$CS_DST/codex/home/sessions/2026/09/29"
printf 'src\n' > "$CS_SRC/claude/home/projects/-p/s1.jsonl"
printf 'sub\n' > "$CS_SRC/claude/home/projects/-p/s1/subagents/a.jsonl"
printf 'mem\n' > "$CS_SRC/claude/home/projects/-p/memory/MEMORY.md"
printf 'fh\n' > "$CS_SRC/claude/home/file-history/s1/v1"
printf 'dst\n' > "$CS_DST/claude/home/projects/-p/s1.jsonl"
printf 'own\n' > "$CS_DST/claude/home/projects/-p/s2.jsonl"
printf 'a\n' > "$CS_SRC/codex/home/sessions/2026/09/29/rollout-a.jsonl"
printf 'b\n' > "$CS_SRC/codex/home/archived_sessions/rollout-b.jsonl"
printf 'c\n' > "$CS_DST/codex/home/sessions/2026/09/29/rollout-c.jsonl"
printf 'x\n' > "$CS_SRC/pi/home/agent/sessions/--p--/x.jsonl"
"$YOLO_SQLITE" "$CS_DST/codex/home/state_5.sqlite" \
  "CREATE TABLE backfill_state (id INTEGER PRIMARY KEY, status TEXT NOT NULL, last_watermark TEXT, last_success_at INTEGER, updated_at INTEGER NOT NULL);
   INSERT INTO backfill_state VALUES (1, 'complete', 'sessions/2026/09/29/rollout-c.jsonl', 1, 1);"

OUT="$(run_yolo --copy-sessions claude:cs-src:cs-dst)"
STATUS=$?
assert_eq "claude session copy succeeds" "0" "$STATUS"
assert_eq "claude session copy keeps DST's version of a shared session" "dst" "$(cat "$CS_DST/claude/home/projects/-p/s1.jsonl")"
assert_eq "claude session copy keeps DST-only sessions" "own" "$(cat "$CS_DST/claude/home/projects/-p/s2.jsonl")"
assert_eq "claude session copy includes subagent transcripts" "sub" "$(cat "$CS_DST/claude/home/projects/-p/s1/subagents/a.jsonl" 2>&1)"
assert_eq "claude session copy includes file history" "fh" "$(cat "$CS_DST/claude/home/file-history/s1/v1" 2>&1)"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ -e "$CS_DST/claude/home/projects/-p/memory" ]]; then
  echo "FAIL: claude session copy leaves project memory behind"
  FAILURES=$((FAILURES + 1))
fi
assert_contains "claude session copy reports counts" "$OUT" "copied 2 file(s), kept 1 already in 'cs-dst'"

OUT="$(run_yolo --copy-sessions codex:cs-src:cs-dst)"
STATUS=$?
assert_eq "codex session copy succeeds" "0" "$STATUS"
assert_eq "codex session copy copies active rollouts" "a" "$(cat "$CS_DST/codex/home/sessions/2026/09/29/rollout-a.jsonl" 2>&1)"
assert_eq "codex session copy copies archived rollouts" "b" "$(cat "$CS_DST/codex/home/archived_sessions/rollout-b.jsonl" 2>&1)"
assert_eq "codex session copy keeps DST rollouts" "c" "$(cat "$CS_DST/codex/home/sessions/2026/09/29/rollout-c.jsonl")"
assert_eq "codex session copy re-arms the state DB backfill" "pending|" \
  "$("$YOLO_SQLITE" "$CS_DST/codex/home/state_5.sqlite" "SELECT status || '|' || ifnull(last_watermark, '') FROM backfill_state")"

OUT="$(run_yolo --copy-sessions pi:cs-src:cs-dst)"
STATUS=$?
assert_eq "pi session copy succeeds" "0" "$STATUS"
assert_eq "pi session copy copies sessions" "x" "$(cat "$CS_DST/pi/home/agent/sessions/--p--/x.jsonl" 2>&1)"

OUT="$(run_yolo --copy-sessions pi:cs-src:cs-dst)"
assert_contains "repeated session copy copies nothing new" "$OUT" "copied 0 file(s), kept 1 already in 'cs-dst'"

# A malformed spec is a usage error (exit 2); a profile missing on the host is not (exit 1).
for _case in "2|gemini:cs-src:cs-dst" "2|codex:cs-src" "2|codex:cs-src:cs-src" "1|codex:cs-src:missing" \
    "1|codex:missing:cs-dst" "2|codex:../x:cs-dst"; do
  _bad="${_case#*|}"
  OUT="$(run_yolo --copy-sessions "$_bad")"
  STATUS=$?
  assert_eq "--copy-sessions $_bad is refused" "${_case%%|*}" "$STATUS"
done
OUT="$(run_yolo --copy-sessions codex:cs-src:cs-dst cmd true)"
STATUS=$?
assert_eq "--copy-sessions rejects a trailing subcommand" "2" "$STATUS"
rm -rf "$CS_SRC" "$CS_DST"

# Runtime credential modes: private literal transport and RO file mode.
unset HAYSTACK_TOKEN HAYSTACK_TOKEN_FILE MANURE_TOKEN MANURE_TOKEN_FILE BLABBER_TOKEN BLABBER_TOKEN_FILE
TOKEN="$(printf '%043d' 0 | tr 0 A)"
TOKEN_FILE="$WORKDIR/runtime-token"
printf '%s\n' "$TOKEN" > "$TOKEN_FILE"
OVERRIDE_TOKEN="$(printf '%042d' 0 | tr 0 B)A"
OVERRIDE_FILE="$WORKDIR/override-token"
printf '%s\n' "$OVERRIDE_TOKEN" > "$OVERRIDE_FILE"
for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE BLABBER_TOKEN_FILE; do
  export YOLO_VALIDATED_VARS="$KEY=$WORKDIR/missing-token"
  OUT="$(run_yolo cmd true)"
  assert_eq "$KEY missing fallback file fails before sandbox" "3" "$?"
  assert_contains "$KEY missing fallback file is named" "$OUT" "runtime-token: ${KEY%_FILE}: token file not readable"
  export YOLO_VALIDATED_VARS="$KEY=$TOKEN_FILE"
  OUT="$(run_yolo cmd true)"
  assert_eq "$KEY fallback succeeds" "0" "$?"
  if [[ "$KEY" == *_FILE ]]; then
    assert_contains "$KEY file fallback keeps the configured path" "$OUT" "$KEY=$TOKEN_FILE"
    assert_contains "$KEY file fallback mounts the private copy read-only at the configured path" "$OUT" "/tokens/${KEY%_FILE},$TOKEN_FILE"
    assert_not_contains "$KEY file fallback binds no host path by name (--ro)" "$OUT" $'--ro\n'"$TOKEN_FILE"
    assert_not_contains "$KEY file fallback binds no host path by name (as a source)" "$OUT" "$TOKEN_FILE,"
    assert_not_contains "$KEY file fallback composes no literal" "$OUT" "$TOKEN"
  else
    assert_contains "Haystack fallback normalizes token" "$OUT" "HAYSTACK_TOKEN=$TOKEN"
  fi
  BASE="${KEY%_FILE}"
  export "$BASE=$TOKEN"
  OUT="$(run_yolo cmd true)"
  assert_eq "$KEY literal override succeeds" "0" "$?"
  assert_contains "$KEY literal is composed privately" "$OUT" "$BASE=$TOKEN"
  assert_not_contains "$KEY literal has no companion assignment" "$OUT" "${BASE}_FILE="
  assert_not_contains "$KEY literal exposes no fallback file" "$OUT" "$TOKEN_FILE"
  export "${BASE}_FILE=$TOKEN_FILE"
  OUT="$(run_yolo cmd true)"
  assert_eq "$KEY conflicting sources fail before sandbox" "3" "$?"
  assert_not_contains "$KEY failure reveals no token" "$OUT" "$TOKEN"
  unset "$BASE"
  export "${BASE}_FILE=$OVERRIDE_FILE"
  OUT="$(run_yolo cmd true)"
  assert_eq "$KEY runtime file override succeeds" "0" "$?"
  if [[ "$KEY" == *_FILE ]]; then
    assert_contains "$KEY runtime file override is assigned" "$OUT" "$KEY=$OVERRIDE_FILE"
    assert_contains "$KEY runtime file override mounts its private copy at the override path" "$OUT" "/tokens/$BASE,$OVERRIDE_FILE"
    assert_not_contains "$KEY runtime file override binds no host path by name (--ro)" "$OUT" $'--ro\n'"$OVERRIDE_FILE"
    assert_not_contains "$KEY runtime file override binds no host path by name (as a source)" "$OUT" "$OVERRIDE_FILE,"
  else
    assert_contains "$KEY runtime file override is composed" "$OUT" "$BASE=$OVERRIDE_TOKEN"
    assert_not_contains "$KEY runtime file override drops the fallback token" "$OUT" "$TOKEN"
  fi
  assert_not_contains "$KEY runtime file override leaves the fallback file out" "$OUT" "$TOKEN_FILE"
  unset "${BASE}_FILE"
done
# Rejected paths after an earlier literal must not leave composed credentials.
printf '%s' "$TOKEN" > "$PROJECT_DIR/relative-token"
export HAYSTACK_TOKEN="$TOKEN"
export MANURE_TOKEN_FILE=relative-token
export YOLO_VALIDATED_VARS=$'HAYSTACK_TOKEN=\nMANURE_TOKEN_FILE='
OUT="$(run_yolo cmd true)"
assert_eq "relative credential file is rejected" "3" "$?"
LEFTOVER="$(find "$FAKE_XDG" -maxdepth 1 -name 'yolo-secrets.*' -print)"
assert_eq "failed composition removes private temporary file" "" "$LEFTOVER"
unset HAYSTACK_TOKEN MANURE_TOKEN_FILE
unset YOLO_VALIDATED_VARS

# Registered tokens reach the sandbox only through the private composed files:
# never the environment of a host-side process that does not need them, never
# a process argument or a trace. The probe sandbox stands in for llm-sandbox, a
# host-side child of the launcher; it records its arguments and its environment
# apart from the composed file. The probe helper records the environment each
# registration's resolver receives, then runs the real helper.
PROBE_DIR="$WORKDIR/token-probe"
mkdir -p "$PROBE_DIR"
REAL_TOKEN_HELPER="${YOLO_RUNTIME_TOKEN_HELPER:-$SCRIPT_DIR/../../lib/runtime-token.sh}"
printf '%s\n' \
  "#!$_bash_path" \
  "printf '%s\n' \"\$@\" > '$PROBE_DIR/argv'" \
  "env > '$PROBE_DIR/env'" \
  > "$FAKE_BIN/probe-sandbox"
printf '%s\n' \
  "#!$_bash_path" \
  "env > '$PROBE_DIR/helper-env.'\"\$1\"" \
  "exec '$_bash_path' '$REAL_TOKEN_HELPER' \"\$@\"" \
  > "$FAKE_BIN/probe-helper"
chmod +x "$FAKE_BIN/probe-sandbox" "$FAKE_BIN/probe-helper"
# PATH and an optional command prefix (e.g. env SHELLOPTS=xtrace) for the launcher.
PROBE_PATH="$PATH"
PROBE_PREFIX=()
PROBE_XDG="$FAKE_XDG"
PROBE_JQ="$(command -v jq)"
PROBE_CWD="$PROJECT_DIR"
run_probe_yolo() {
  rm -f "$PROBE_DIR"/argv "$PROBE_DIR"/env "$PROBE_DIR"/hook-env "$PROBE_DIR"/helper-env.* "$PROBE_DIR"/realpath-env
  OUT="$(
    cd "$PROBE_CWD" &&
      HOME="$FAKE_HOME" \
      PATH="$PROBE_PATH" \
      XDG_RUNTIME_DIR="$PROBE_XDG" \
      YOLO_LLM_SANDBOX="$FAKE_BIN/probe-sandbox" \
      YOLO_RUNTIME_TOKEN_HELPER="$FAKE_BIN/probe-helper" \
      YOLO_SANDBOX_ENTRYPOINT="$(command -v true)" \
      YOLO_NIX_LD="$(command -v true)" \
      YOLO_JQ="$PROBE_JQ" \
      YOLO_TASKSET="$(command -v taskset)" \
      YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" \
      "${PROBE_PREFIX[@]}" bash "$SCRIPT" "$@" 2>&1
  )"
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
# assert_absent DESC FILE: FILE was not written (the launch stopped before it).
assert_absent() {
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ -e "$2" ]]; then
    echo "FAIL: $1 -- $2 exists"
    FAILURES=$((FAILURES + 1))
  fi
}
# assert_no_leftover DESC: no composed credential file or directory remains.
assert_no_leftover() {
  local leftover
  leftover="$(find "$FAKE_XDG" -maxdepth 1 \( -name 'yolo-secrets.*' -o -name 'yolo-tokens.*' \) -print)"
  assert_eq "$1: leftover search runs" "0" "$?"
  assert_eq "$1: no composed credential remains" "" "$leftover"
}
# A second valid token, distinct from $TOKEN, so each source is identifiable.
OTHER_TOKEN="$(printf '%043d' 0 | tr 0 Q)"
unset HAYSTACK_TOKEN HAYSTACK_TOKEN_FILE MANURE_TOKEN MANURE_TOKEN_FILE
# Scratch names of the launcher's and the helper's token code, past and present.
SCRATCH_NAMES=(token content file size name default_file file_name store bytes final_lf loc hex
  line key base i pair helper var copy channel
  _token_line _token_key _token_name _token_env_name _token_file _token_i _token_var _token_helper _token_pair
  TOKEN_VALUES TOKEN_LITERALS TOKEN_FILES TOKEN_NAMES TOKEN_KEYS TOKEN_FALLBACKS TOKEN_SANDBOX_VARS)

# 1a. An exported variable named like a scratch variable must not carry a
# file-backed token into a host-side child.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
for scratch in "${SCRATCH_NAMES[@]}"; do export "$scratch=caller-value"; done
run_probe_yolo cmd true
assert_eq "file-backed token launch with exported scratch names succeeds" "0" "$STATUS"
assert_file_lacks "file-backed token stays out of the sandbox wrapper's environment" "$PROBE_DIR/env" "$TOKEN"
for scratch in "${SCRATCH_NAMES[@]}"; do unset "$scratch"; done

# 1b. All registrations are captured and removed before any resolver runs; each
# resolver receives only its own registration's source.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN=$TOKEN_FILE"
export HAYSTACK_TOKEN="$OTHER_TOKEN"
run_probe_yolo cmd true
assert_eq "two registrations launch" "0" "$STATUS"
assert_file_lacks "Manure's resolver does not receive Haystack's literal" "$PROBE_DIR/helper-env.MANURE_TOKEN" "$OTHER_TOKEN"
assert_file_lacks "the sandbox wrapper does not receive Haystack's literal" "$PROBE_DIR/env" "$OTHER_TOKEN"
# 1c. A bind flag is handled after the capture: its realpath sees no credential.
SHADOW_BIN="$WORKDIR/shadow-bin"
mkdir -p "$SHADOW_BIN"
BIND_SOURCE="$WORKDIR/bind-source"
mkdir -p "$BIND_SOURCE"
printf '%s\n' \
  "#!$_bash_path" \
  "for a in \"\$@\"; do [[ \"\$a\" == '$BIND_SOURCE' ]] && env > '$PROBE_DIR/realpath-env'; done" \
  "exec '$(command -v realpath)' \"\$@\"" > "$SHADOW_BIN/realpath"
chmod +x "$SHADOW_BIN/realpath"
PROBE_PATH="$SHADOW_BIN:$PATH"
run_probe_yolo --bind "$BIND_SOURCE,/bound" cmd true
PROBE_PATH="$PATH"
assert_eq "launch with a bind flag succeeds" "0" "$STATUS"
assert_file_lacks "the bind flag's realpath does not receive the literal" "$PROBE_DIR/realpath-env" "$OTHER_TOKEN"
unset HAYSTACK_TOKEN

# 2. A literal token consumed from the caller's environment is not exported to
# host-side children: the sandbox wrapper and a host pre-start hook.
PROBE_HOOK="[{\"command\":\"env > '$PROBE_DIR/hook-env'\",\"tags\":[]}]"
for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE; do
  BASE="${KEY%_FILE}"
  export YOLO_VALIDATED_VARS="$KEY=$TOKEN_FILE"
  export "$BASE=$OTHER_TOKEN"
  YOLO_PREHOOKS_JSON="$PROBE_HOOK" run_probe_yolo --profile foo pi
  assert_eq "$BASE literal launch succeeds" "0" "$STATUS"
  assert_file_lacks "consumed $BASE is not exported to the sandbox wrapper" "$PROBE_DIR/env" "$OTHER_TOKEN"
  assert_file_lacks "consumed $BASE is not exported to a host pre-start hook" "$PROBE_DIR/hook-env" "$OTHER_TOKEN"
  unset "$BASE"
done

# 2b. Inherited shell tracing never shows a credential: neither a literal from
# the environment, nor a file token's bytes, nor a token-bearing argument.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN="
export HAYSTACK_TOKEN="$OTHER_TOKEN"
PROBE_PREFIX=(env SHELLOPTS=xtrace)
run_probe_yolo cmd true
assert_eq "traced launch with registered tokens succeeds" "0" "$STATUS"
assert_not_contains "inherited tracing shows no literal token" "$OUT" "$OTHER_TOKEN"
assert_not_contains "inherited tracing shows no file token" "$OUT" "$TOKEN"
unset HAYSTACK_TOKEN
run_probe_yolo --env "HAYSTACK_TOKEN=$OTHER_TOKEN" cmd true
assert_eq "traced --env token assignment is refused" "2" "$STATUS"
assert_not_contains "inherited tracing shows no token argument" "$OUT" "$OTHER_TOKEN"
PROBE_PREFIX=()

# 3. A registered token variable cannot be set through --env: neither a literal
# (process arguments, launch trace) nor a second file source; neither can the
# launcher's own handoff variables.
for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE; do
  BASE="${KEY%_FILE}"
  export YOLO_VALIDATED_VARS="$KEY=$TOKEN_FILE"
  for ASSIGNMENT in "$BASE=$OTHER_TOKEN" "${BASE}_FILE=$TOKEN_FILE"; do
    NAME="${ASSIGNMENT%%=*}"
    run_probe_yolo --env "$ASSIGNMENT" cmd true
    assert_eq "--env $NAME is refused for registered $KEY" "2" "$STATUS"
    assert_contains "--env $NAME refusal names the variable" "$OUT" "--env cannot set the registered token variable $NAME"
    assert_not_contains "--env $NAME refusal shows no token" "$OUT" "$OTHER_TOKEN"
    assert_absent "--env $NAME refusal starts no sandbox" "$PROBE_DIR/argv"
  done
done
for HANDOFF in YOLO_SECRETS_FILE YOLO_SANDBOX_HOOKS_FILE YOLO_SANDBOX_TRACE; do
  run_probe_yolo --env "$HANDOFF=/dev/null" cmd true
  assert_eq "--env $HANDOFF is refused" "2" "$STATUS"
  assert_contains "--env $HANDOFF refusal names the variable" "$OUT" "--env cannot set $HANDOFF"
  assert_absent "--env $HANDOFF refusal starts no sandbox" "$PROBE_DIR/argv"
done

# 3b. --cowboy-ride takes the same path: the same refusals, and an ambient
# literal leaves the launcher's environment.
export YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$TOKEN_FILE"
run_probe_yolo --cowboy-ride --trace --env "HAYSTACK_TOKEN=$OTHER_TOKEN" cmd true
assert_eq "cowboy: traced --env HAYSTACK_TOKEN is refused" "2" "$STATUS"
assert_not_contains "cowboy: the refusal shows no token" "$OUT" "$OTHER_TOKEN"
assert_absent "cowboy: the refusal starts no sandbox" "$PROBE_DIR/argv"
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
export MANURE_TOKEN="$OTHER_TOKEN"
run_probe_yolo --cowboy-ride cmd true
assert_eq "cowboy: ambient literal launch succeeds" "0" "$STATUS"
assert_file_lacks "cowboy: the ambient literal leaves the wrapper's environment" "$PROBE_DIR/env" "$OTHER_TOKEN"
unset MANURE_TOKEN

# 4. Two sources of one token are refused, naming the variable, never a value:
# two registrations of one base name, and an assignment to a registered name or
# its _FILE partner through the session-variable lists.
export YOLO_VALIDATED_VARS="MANURE_TOKEN=$TOKEN_FILE"$'\n'"MANURE_TOKEN_FILE=$TOKEN_FILE"
run_probe_yolo cmd true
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
      run_probe_yolo cmd true
      unset "$CHANNEL"
      assert_eq "$CHANNEL setting $NAME is refused for registered $KEY" "3" "$STATUS"
      assert_contains "$CHANNEL refusal names $NAME" "$OUT" "$NAME is a registered token variable"
      assert_not_contains "$CHANNEL refusal shows no token" "$OUT" "$OTHER_TOKEN"
      assert_absent "$CHANNEL refusal starts no sandbox" "$PROBE_DIR/argv"
    done
  done
done

export YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$TOKEN_FILE"
PROFILE_TOKEN_JSON="$(jq -nc --arg value "$OTHER_TOKEN" --arg file "$TOKEN_FILE" \
  '{foo:{mounts:[],prompts:[],secretVars:{},validatedVars:["HAYSTACK_TOKEN=\($file)"],sessionVars:{HAYSTACK_TOKEN:$value}}}')"
PROBE_PREFIX=(env SHELLOPTS=xtrace)
YOLO_PROFILE_CONFIG_JSON="$PROFILE_TOKEN_JSON" run_probe_yolo --profile foo cmd true
PROBE_PREFIX=()
assert_eq "a profile cannot set a registered token variable" 3 "$STATUS"
assert_contains "the profile's token refusal names the variable" "$OUT" "HAYSTACK_TOKEN is a registered token variable"
assert_not_contains "the profile's token refusal does not trace the value" "$OUT" "$OTHER_TOKEN"
assert_absent "the profile's token refusal starts no sandbox" "$PROBE_DIR/argv"

# 4b. A token file is judged by where it leads: one that resolves into the Nix
# store is refused, directly or through a symlink. NIX_STORE_DIR (Nix's own
# store-location variable) adds a fixture store; /nix/store is always refused.
FIXTURE_STORE="$WORKDIR/fixture-store"
mkdir -p "$FIXTURE_STORE/fixture-token"
printf '%s\n' "$TOKEN" > "$FIXTURE_STORE/fixture-token/token"
ln -s "$FIXTURE_STORE/fixture-token/token" "$WORKDIR/store-link-token"
for STORE_TOKEN in "$WORKDIR/store-link-token" "$FIXTURE_STORE/fixture-token/token"; do
  for KEY in HAYSTACK_TOKEN MANURE_TOKEN_FILE; do
    export YOLO_VALIDATED_VARS="$KEY=$STORE_TOKEN"
    NIX_STORE_DIR="$FIXTURE_STORE" run_probe_yolo cmd true
    assert_eq "$KEY file $STORE_TOKEN in the store is refused" "3" "$STATUS"
    assert_contains "$KEY store refusal says why" "$OUT" "${KEY%_FILE}: token file resolves into the Nix store"
    assert_not_contains "$KEY store refusal shows no token" "$OUT" "$TOKEN"
    assert_absent "$KEY store refusal starts no sandbox" "$PROBE_DIR/argv"
  done
done
# A link to a real store file is refused for its location (before its content
# is read), without NIX_STORE_DIR and with one that names another directory.
REAL_STORE_FILE="$(realpath -- "$_bash_path")"
assert_contains "fixture precondition: bash lives in /nix/store" "$REAL_STORE_FILE" "/nix/store/"
ln -s "$REAL_STORE_FILE" "$WORKDIR/real-store-link"
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$WORKDIR/real-store-link"
for STORE_SETTING in unset fixture; do
  (
    if [[ "$STORE_SETTING" == unset ]]; then unset NIX_STORE_DIR; else export NIX_STORE_DIR="$FIXTURE_STORE"; fi
    run_probe_yolo cmd true
    printf '%s\n' "$STATUS" > "$PROBE_DIR/default-store-status"
    printf '%s\n' "$OUT" > "$PROBE_DIR/default-store-out"
  )
  read -r DEFAULT_STORE_STATUS < "$PROBE_DIR/default-store-status"
  assert_eq "NIX_STORE_DIR $STORE_SETTING: link into /nix/store is refused" "3" "$DEFAULT_STORE_STATUS"
  assert_contains "NIX_STORE_DIR $STORE_SETTING: refusal names the store" "$(<"$PROBE_DIR/default-store-out")" "MANURE_TOKEN: token file resolves into the Nix store"
done

# 7. A staging failure stops the launch before any tool starts, names the
# registered variable and leaves nothing behind. The shadow mktemp fails for
# the composed credential file only.
printf '%s\n' \
  "#!$_bash_path" \
  "for a in \"\$@\"; do [[ \"\$a\" == */yolo-secrets.* ]] && { echo 'mktemp: refused by the test' >&2; exit 1; }; done" \
  "exec '$(command -v mktemp)' \"\$@\"" > "$SHADOW_BIN/mktemp"
chmod +x "$SHADOW_BIN/mktemp"
export YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$TOKEN_FILE"
PROBE_PATH="$SHADOW_BIN:$PATH"
run_probe_yolo cmd true
PROBE_PATH="$PATH"
rm -f "$SHADOW_BIN/mktemp"
assert_eq "a staging failure stops the launch" "3" "$STATUS"
assert_contains "the staging failure names the variable" "$OUT" "HAYSTACK_TOKEN: cannot stage the credential"
assert_absent "the staging failure starts no sandbox" "$PROBE_DIR/argv"
assert_no_leftover "staging failure"

# 8. A signal to the launcher while a host hook runs ends the launch, leaves no
# composed credential and starts no sandbox.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN=$TOKEN_FILE"
for SIGNAL in TERM HUP INT; do
  case "$SIGNAL" in TERM) EXPECTED=143 ;; HUP) EXPECTED=129 ;; INT) EXPECTED=130 ;; esac
  YOLO_PREHOOKS_JSON="[{\"command\":\"kill -$SIGNAL \$PPID\",\"tags\":[]}]" run_probe_yolo --profile foo pi
  assert_eq "SIG$SIGNAL during a host hook ends the launch" "$EXPECTED" "$STATUS"
  assert_absent "SIG$SIGNAL during a host hook starts no sandbox" "$PROBE_DIR/argv"
  assert_no_leftover "SIG$SIGNAL during a host hook"
done
unset YOLO_VALIDATED_VARS

# A host pre-start hook that creates a registered token's file:
# capture and conflict checks stay early, reading the file follows the hooks.
HOOK_MADE_TOKEN="$WORKDIR/hook-made-token"
rm -f "$HOOK_MADE_TOKEN"
export YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$HOOK_MADE_TOKEN"
OUT="$(YOLO_PREHOOKS_JSON="[{\"command\":\"cp '$TOKEN_FILE' '$HOOK_MADE_TOKEN'\",\"tags\":[]}]" run_yolo --profile foo pi)"
assert_eq "a host hook may create the registered token file" "0" "$?"
assert_contains "the hook-made token is delivered" "$OUT" "HAYSTACK_TOKEN=$TOKEN"
rm -f "$HOOK_MADE_TOKEN"

# Allexport, inherited, exports no credential-carrying scratch variable.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN="
export HAYSTACK_TOKEN="$OTHER_TOKEN"
PROBE_PREFIX=(env SHELLOPTS=allexport)
run_probe_yolo cmd true
PROBE_PREFIX=()
assert_eq "allexport launch succeeds" "0" "$STATUS"
assert_file_lacks "allexport: no literal in the sandbox wrapper's environment" "$PROBE_DIR/env" "$OTHER_TOKEN"
assert_file_lacks "allexport: no file token in the sandbox wrapper's environment" "$PROBE_DIR/env" "$TOKEN"
unset HAYSTACK_TOKEN

# Tracing: inherited tracing keeps tracing the launcher outside the
# statements that expand a credential.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"$'\n'"HAYSTACK_TOKEN="
export HAYSTACK_TOKEN="$OTHER_TOKEN"
PROBE_PREFIX=(env SHELLOPTS=xtrace)
run_probe_yolo cmd true
assert_eq "traced launch succeeds" "0" "$STATUS"
assert_contains "a traced launch with registered tokens still traces the launcher" "$OUT" $'\n+ SUBCMD=cmd\n'
assert_not_contains "...and shows no literal" "$OUT" "$OTHER_TOKEN"
assert_not_contains "...and no file token" "$OUT" "$TOKEN"
# A cowboy ride passes its environment into the sandbox: the inherited trace
# must not reach the entrypoint that loads the credentials.
run_probe_yolo --cowboy-ride cmd true
assert_eq "traced cowboy launch succeeds" "0" "$STATUS"
TESTS_RUN=$((TESTS_RUN + 1))
grep -q '^SHELLOPTS=.*xtrace' "$PROBE_DIR/env"
case "$?" in
  1) ;;
  0) echo "FAIL: traced cowboy launch hands xtrace to the sandbox"; FAILURES=$((FAILURES + 1)) ;;
  *) echo "FAIL: traced cowboy launch: the wrapper environment could not be read"; FAILURES=$((FAILURES + 1)) ;;
esac
PROBE_PREFIX=()
unset HAYSTACK_TOKEN

# A generic secret value that contains a newline is refused before the
# environment file is composed (it could add a line for a registered name).
GENERIC_SECRET="$WORKDIR/generic-secret"
printf 'x\nMANURE_TOKEN=%s\n' "$OTHER_TOKEN" > "$GENERIC_SECRET"
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
YOLO_SECRET_VARS="OTHER_SECRET=$GENERIC_SECRET" run_probe_yolo cmd true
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
  "for a in \"\$@\"; do [[ \"\$a\" == */yolo-secrets.* && ! -e '$PROBE_DIR/mktemp-failed' ]] && { : > '$PROBE_DIR/mktemp-failed'; echo 'mktemp: refused once by the test' >&2; exit 1; }; done" \
  "exec '$(command -v mktemp)' \"\$@\"" > "$SHADOW_BIN/mktemp"
chmod +x "$SHADOW_BIN/mktemp"
rm -f "$PROBE_DIR/mktemp-failed"
export YOLO_VALIDATED_VARS="HAYSTACK_TOKEN=$TOKEN_FILE"
PROBE_PATH="$SHADOW_BIN:$PATH"
YOLO_SECRET_VARS="OTHER_SECRET=$GENERIC_SECRET" run_probe_yolo cmd true
PROBE_PATH="$PATH"
rm -f "$SHADOW_BIN/mktemp"
assert_eq "a failed shared composition stops the launch" "3" "$STATUS"
assert_contains "the failed composition names the variable" "$OUT" "OTHER_SECRET: cannot stage the credential"
assert_absent "the failed composition starts no sandbox" "$PROBE_DIR/argv"
assert_no_leftover "failed shared composition"

# The staging directory is masked in the sandbox wherever a bind exposes it
# (an empty directory bound over its projected path after every other bind),
# so the launch proceeds also where the temporary directory is writable in the
# sandbox: no XDG_RUNTIME_DIR (a VM, su, cron) with the workspace at /tmp (the
# Manure VM step) or at / (a systemd unit's default working directory).
# staging_of_argv: the staging directory named by the composed file's bind.
staging_of_argv() {
  local previous="" arg
  while IFS= read -r arg; do
    if [[ "$previous" == --ro-bind && "$arg" == *,/run/yolo-secrets.env ]]; then
      arg="${arg%%,*}"
      printf '%s\n' "${arg%/*}"
      return 0
    fi
    previous="$arg"
  done < "$PROBE_DIR/argv"
  return 1
}
# assert_masked DESC EXPOSING_FLAG EXPOSING_VALUE PROJECTED: the recorded
# arguments mask the staging directory at PROJECTED after the exposing bind.
assert_masked() {
  local desc="$1" flag="$2" value="$3" projected="$4" staging previous="" arg index=0 exposed_at="" masked_at=""
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ ! -f "$PROBE_DIR/argv" ]] || ! staging="$(staging_of_argv)"; then
    echo "FAIL: $desc -- no composed credential bind recorded"
    FAILURES=$((FAILURES + 1))
    return
  fi
  [[ -n "$projected" ]] || projected="$staging"
  while IFS= read -r arg; do
    index=$((index + 1))
    [[ "$previous" == "$flag" && "$arg" == "$value" && -z "$exposed_at" ]] && exposed_at="$index"
    [[ "$previous" == --ro-bind && "$arg" == "$staging/mask,$projected" ]] && masked_at="$index"
    previous="$arg"
  done < "$PROBE_DIR/argv"
  if [[ -z "$exposed_at" || -z "$masked_at" || "$masked_at" -le "$exposed_at" ]]; then
    echo "FAIL: $desc -- staging $staging exposed by $flag $value at [$exposed_at], mask at $projected at [$masked_at]"
    FAILURES=$((FAILURES + 1))
  fi
  TESTS_RUN=$((TESTS_RUN + 1))
  if [[ -e "$staging" ]]; then
    echo "FAIL: $desc -- the staging directory $staging remains"
    FAILURES=$((FAILURES + 1))
  fi
}
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
PROBE_PREFIX=(env -u XDG_RUNTIME_DIR)
PROBE_CWD=/tmp
run_probe_yolo cmd true
assert_eq "no XDG_RUNTIME_DIR, workspace /tmp: the launch proceeds" "0" "$STATUS"
assert_not_contains "no XDG_RUNTIME_DIR, workspace /tmp: no refusal" "$OUT" "which the sandbox can write"
assert_masked "no XDG_RUNTIME_DIR, workspace /tmp: the staging directory is masked" --rw /tmp ""
PROBE_CWD=/
run_probe_yolo cmd true
assert_eq "no XDG_RUNTIME_DIR, workspace /: the launch proceeds" "0" "$STATUS"
assert_masked "no XDG_RUNTIME_DIR, workspace /: the staging directory is masked" --rw / ""
# A workspace path with a comma and a space under the temporary directory.
SPACED_WORKSPACE="$WORKDIR/work, with space"
mkdir -p "$SPACED_WORKSPACE"
PROBE_CWD="$SPACED_WORKSPACE"
run_probe_yolo cmd true
assert_eq "no XDG_RUNTIME_DIR, workspace with a comma and a space: the launch proceeds" "0" "$STATUS"
PROBE_CWD="$PROJECT_DIR"
PROBE_PREFIX=()
# XDG_RUNTIME_DIR inside the workspace: masked at its path in the workspace.
PROBE_XDG="$PROJECT_DIR/xdg-inside-workspace"
mkdir -p "$PROBE_XDG"
run_probe_yolo cmd true
assert_eq "a staging directory inside the workspace: the launch proceeds" "0" "$STATUS"
assert_masked "a staging directory inside the workspace is masked" --rw "$PROJECT_DIR" ""
rm -rf "$PROBE_XDG"
PROBE_XDG="$FAKE_XDG"
# An XDG_RUNTIME_DIR that cannot hold the staging directory (missing, as
# after su; not writable; with a comma, which a bind specification cannot
# carry) is set aside with a warning, as the XDG specification asks, and the
# credentials are staged in /tmp; the launch proceeds.
UNWRITABLE_XDG="$WORKDIR/xdg-unwritable"
mkdir -p "$UNWRITABLE_XDG"
chmod 500 "$UNWRITABLE_XDG"
for PROBE_XDG in "$WORKDIR/xdg-missing" "$UNWRITABLE_XDG" "$WORKDIR/xdg,comma"; do
  [[ "$PROBE_XDG" == *,* ]] && mkdir -p "$PROBE_XDG"
  run_probe_yolo cmd true
  assert_eq "XDG_RUNTIME_DIR $PROBE_XDG: the launch proceeds" "0" "$STATUS"
  assert_contains "XDG_RUNTIME_DIR $PROBE_XDG: a warning names it" "$OUT" "warning: XDG_RUNTIME_DIR '$PROBE_XDG' cannot hold the credential staging directory"
  TESTS_RUN=$((TESTS_RUN + 1))
  if ! STAGED_IN="$(staging_of_argv)" || [[ "$STAGED_IN" != /tmp/yolo-secrets.* ]]; then
    echo "FAIL: XDG_RUNTIME_DIR $PROBE_XDG: the credentials are staged in /tmp -- [${STAGED_IN-}]"
    FAILURES=$((FAILURES + 1))
  fi
done
chmod 700 "$UNWRITABLE_XDG"
rm -rf "$UNWRITABLE_XDG" "$WORKDIR/xdg,comma"
# TMPDIR plays no part in the staging.
PROBE_XDG="$FAKE_XDG"
TMPDIR="$PROJECT_DIR/tmpdir-inside" run_probe_yolo cmd true
assert_eq "TMPDIR inside the workspace: the launch proceeds" "0" "$STATUS"
# A credential bind whose source is missing stops the launch. The shadow
# jq (run while the agent prompt is composed, after staging) removes the
# token copies once they exist.
printf '%s\n' \
  "#!$_bash_path" \
  "for d in '$FAKE_XDG'/yolo-secrets.*/tokens; do [[ -d \"\$d\" ]] && rm -rf -- \"\$d\"; done" \
  "exec '$(command -v jq)' \"\$@\"" > "$SHADOW_BIN/jq"
chmod +x "$SHADOW_BIN/jq"
PROBE_JQ="$SHADOW_BIN/jq"
YOLO_PROMPT_JSON='[{"target":"pi","tags":[],"prompt":"x"}]' run_probe_yolo --profile foo pi
PROBE_JQ="$(command -v jq)"
assert_eq "a missing credential bind source stops the launch" "3" "$STATUS"
assert_contains "the missing source is named" "$OUT" "MANURE_TOKEN_FILE: the staged credential is missing"
assert_absent "the missing source starts no sandbox" "$PROBE_DIR/argv"
assert_no_leftover "missing credential bind source"
unset YOLO_VALIDATED_VARS

# Managed home supplies named-profile assets, not auth/state.
MANAGED_HOME="$WORKDIR/managed home"
mkdir -p "$MANAGED_HOME/.claude" "$MANAGED_HOME/.codex" "$MANAGED_HOME/.pi/agent"
printf 'model = "managed"\n' > "$MANAGED_HOME/.codex/config.toml"
OUT="$(YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" run_yolo --profile managed cmd true)"
assert_eq "managed-source named launch succeeds" "0" "$?"
for asset in .claude/skills .claude/plugins .claude/commands .claude/agents \
  .claude/settings.json .claude/CLAUDE.md .codex/AGENTS.md .codex/prompts .codex/skills .codex/config.toml; do
  assert_contains "named $asset uses managed source" "$OUT" "$MANAGED_HOME/$asset,$FAKE_HOME/$asset"
  assert_not_contains "named $asset never falls back to native source" "$OUT" "$FAKE_HOME/$asset,$FAKE_HOME/$asset"
done
while IFS= read -r asset; do
  assert_contains "named Pi $asset uses managed source" "$OUT" \
    "$MANAGED_HOME/.pi/agent/$asset,$FAKE_HOME/.pi/agent/$asset"
  assert_not_contains "named Pi $asset never falls back to native source" "$OUT" \
    "$FAKE_HOME/.pi/agent/$asset,$FAKE_HOME/.pi/agent/$asset"
done <<< "$YOLO_PI_SHARED_ASSETS"
DEFAULT_PI_OUT="$(YOLO_PI_SHARED_ASSETS= YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" run_yolo --profile managed cmd true)"
assert_eq "default Pi managed-source launch succeeds" "0" "$?"
for asset in "${PI_CONFIG_FIXTURES[@]}"; do
  assert_contains "default named Pi $asset uses managed source read-only" "$DEFAULT_PI_OUT" \
    $'--ro-bind\n'"$MANAGED_HOME/.pi/agent/$asset,$FAKE_HOME/.pi/agent/$asset"
  assert_not_contains "default named Pi $asset never uses native source" "$DEFAULT_PI_OUT" \
    "$FAKE_HOME/.pi/agent/$asset,$FAKE_HOME/.pi/agent/$asset"
done
assert_contains "named credentials/state still use profile backing" "$OUT" \
  "$FAKE_HOME/.config/yolo/managed/claude/home,$FAKE_HOME/.claude"
assert_not_contains "managed source is not a credential/state mount" "$OUT" \
  "$MANAGED_HOME/.claude,$FAKE_HOME/.claude"
OUT="$(YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" run_yolo --profile managed --enable=codex-config cmd true)"
assert_eq "managed writable-config launch succeeds" "0" "$?"
assert_contains "writable named Codex config uses managed base" \
  "$(cat "$FAKE_HOME/.config/yolo/managed/codex/home/config.toml")" 'model = "managed"'
OUT="$(YOLO_MANAGED_CONFIG_HOME="$MANAGED_HOME" run_yolo cmd true)"
assert_eq "managed-source default launch succeeds" "0" "$?"
assert_not_contains "default launch ignores managed source" "$OUT" "$MANAGED_HOME"
assert_contains "default launch keeps native Claude home" "$OUT" $'--rw\n'"$FAKE_HOME/.claude"

OUT="$(YOLO_NAMED_PROFILE=0 run_yolo --profile managed --env YOLO_NAMED_PROFILE=0 cmd true)"
assert_contains "named launch marks inherited harness configuration" "$OUT" $'--env\nYOLO_NAMED_PROFILE=1'
assert_eq "named marker overrides CLI env" YOLO_NAMED_PROFILE=1 \
  "$(printf '%s\n' "$OUT" | grep '^YOLO_NAMED_PROFILE=' | tail -1)"
OUT="$(YOLO_NAMED_PROFILE=1 run_yolo --env YOLO_NAMED_PROFILE=1 cmd true)"
assert_eq "default marker overrides ambient and CLI env" YOLO_NAMED_PROFILE=0 \
  "$(printf '%s\n' "$OUT" | grep '^YOLO_NAMED_PROFILE=' | tail -1)"

# Command-line conventions: a usage error exits 2 as `yolo: <what is wrong>`
# plus the help pointer, before any launch side effect. A recording clipboard
# broker behind a live tmux socket and an absent VM state directory stand for
# those side effects; the first launch below proves both detectors fire.
USAGE_TMUX_SOCKET="$WORKDIR/usage-tmux.sock"
bind_unix_socket "$USAGE_TMUX_SOCKET"
USAGE_BROKER_LOG="$WORKDIR/usage-broker.log"
USAGE_VM_DIR="$WORKDIR/usage-vm-state"
printf '%s\n' "#!$_bash_path" "printf '%s\n' \"\$*\" >> '$USAGE_BROKER_LOG'" 'exit 1' > "$FAKE_BIN/record-broker"
chmod +x "$FAKE_BIN/record-broker"
USAGE_CWD="$PROJECT_DIR"
# `timeout`: a flag loop that never consumes its argument must fail, not hang.
run_usage_yolo_streams() {
  cd "$USAGE_CWD" &&
    HOME="$FAKE_HOME" \
    XDG_RUNTIME_DIR="$FAKE_XDG" \
    TMUX="$USAGE_TMUX_SOCKET,1,0" \
    YOLO_CLIPBOARD_PROXY="$FAKE_BIN/record-broker" \
    YOLO_VM_STATE_DIR="$USAGE_VM_DIR" \
    YOLO_LLM_SANDBOX="$FAKE_BIN/record-sandbox" \
    YOLO_SANDBOX_ENTRYPOINT="$(command -v true)" \
    YOLO_NIX_LD="$(command -v true)" \
    YOLO_JQ="$(command -v jq)" \
    YOLO_TASKSET="$(command -v taskset)" \
    YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" \
    timeout 20 bash "$SCRIPT" "$@"
}
run_usage_yolo() { run_usage_yolo_streams "$@" 2>&1; }
launch_side_effects() {
  local _seen=""
  [[ -e "$USAGE_BROKER_LOG" ]] && _seen+="broker "
  [[ -e "$USAGE_VM_DIR" ]] && _seen+="vm-state-dir "
  [[ -e "$FAKE_HOME/.config/yolo/usage-fresh" ]] && _seen+="profile-dir "
  rm -rf "$USAGE_BROKER_LOG" "$USAGE_VM_DIR" "$FAKE_HOME/.config/yolo/usage-fresh"
  printf '%s' "$_seen"
}
TRY_HELP="Try 'yolo --help'."
assert_usage_error() {
  local desc="$1" message="yolo: $2" out status
  shift 2
  out="$(run_usage_yolo "$@")"
  status=$?
  assert_eq "$desc exits 2" "2" "$status"
  assert_eq "$desc names the problem" "$message" "${out:0:${#message}}"
  assert_eq "$desc prints only the help pointer below the error" "$TRY_HELP" "${out#*$'\n'}"
  assert_eq "$desc has no launch side effect" "" "$(launch_side_effects)"
}

OUT="$(run_usage_yolo --profile usage-fresh cmd true)"
assert_eq "side-effect control launch succeeds" "0" "$?"
assert_eq "side-effect control launch starts the broker and creates directories" \
  "broker vm-state-dir profile-dir " "$(launch_side_effects)"

assert_usage_error "an unknown command" \
  "unknown command 'bogus'" bogus
assert_usage_error "an unknown command after flags" \
  "unknown command 'bogus'" --profile usage-fresh bogus --help
assert_usage_error "cmd without a program" "cmd requires a program to run" --profile usage-fresh cmd
assert_usage_error "an unknown flag" "unknown flag '--work'" --work cmd true
for _flag in --profile -p --delete-profile; do
  assert_usage_error "$_flag without a value" "$_flag requires a profile name" "$_flag"
done
assert_usage_error "--profile with an empty value" "--profile requires a profile name" --profile "" cmd true
assert_usage_error "--copy-sessions without a value" "--copy-sessions requires AGENT:SRC:DST" --copy-sessions
assert_usage_error "--auth-override without a value" "--auth-override requires AGENT:PROFILE" --auth-override
for _flag in --ro --rw; do
  assert_usage_error "$_flag without a value" "$_flag requires a path" "$_flag"
done
for _flag in --bind --ro-bind; do
  assert_usage_error "$_flag without a value" "$_flag requires SRC,DST" "$_flag"
  assert_usage_error "$_flag without a destination" "$_flag expects SRC,DST (got '$REMAP_RW')" \
    "$_flag" "$REMAP_RW" cmd true
  assert_usage_error "$_flag with a relative destination" \
    "$_flag destination 'relative/dst' must be an absolute sandbox path ('~' is not expanded)" \
    "$_flag" "$REMAP_RW,relative/dst" cmd true
done
assert_usage_error "--env without a value" "--env requires KEY=VAL" --env
assert_usage_error "--mem-limit without a value" "--mem-limit requires SIZE or 'none'" --mem-limit
assert_usage_error "--cpu-limit without a value" "--cpu-limit requires N or 'none'" --cpu-limit
assert_usage_error "--mem-limit=0" \
  "--mem-limit=0 would fail every allocation; use 'none' to remove the limit" --mem-limit=0 cmd true
assert_usage_error "--mem-limit with an unknown unit" \
  "--mem-limit expects SIZE (KiB, or a K/M/G/T suffix, e.g. 8G) or 'none' (got '12X')" --mem-limit 12X cmd true
assert_usage_error "--cpu-limit with a non-number" \
  "--cpu-limit expects a positive hardware-thread count or 'none' (got 'zero')" --cpu-limit=zero cmd true
assert_usage_error "an invalid profile name" \
  "invalid profile name '../x' (allowed: letters, digits, '.', '_', '-'; not '.' or '..')" --profile ../x cmd true
assert_usage_error "an invalid profile name to delete" \
  "invalid profile name '..' (allowed: letters, digits, '.', '_', '-'; not '.' or '..')" --delete-profile ..
assert_usage_error "--purge without --delete-profile" "--purge only applies to --delete-profile" --purge cmd true
assert_usage_error "a subcommand after --list-profiles" \
  "--list-profiles/--delete-profile/--copy-sessions take no subcommand (got 'claude')" --list-profiles claude
assert_usage_error "--copy-sessions with an unknown agent" \
  "--copy-sessions expects AGENT:SRC:DST with AGENT one of claude, codex, pi (got 'gemini:work:foo')" \
  --copy-sessions gemini:work:foo
assert_usage_error "--copy-sessions without a destination" \
  "--copy-sessions expects AGENT:SRC:DST (got 'codex:work')" --copy-sessions codex:work
assert_usage_error "--copy-sessions with an invalid profile name" \
  "invalid profile name '../x' in --copy-sessions codex:../x:foo" --copy-sessions codex:../x:foo
assert_usage_error "--copy-sessions onto the same profile" \
  "--copy-sessions codex:work:work copies a profile onto itself" --copy-sessions codex:work:work
assert_usage_error "--auth-override with an unknown agent" \
  "--auth-override expects AGENT:PROFILE with AGENT one of claude, codex, pi (got 'gemini:work')" \
  --profile foo --auth-override gemini:work cmd true
assert_usage_error "--auth-override with an invalid profile name" \
  "invalid profile name '../x' in --auth-override codex:../x" --profile foo --auth-override codex:../x cmd true
assert_usage_error "--auth-override naming the launched profile" \
  "--auth-override codex:work names the launched profile itself" --profile work --auth-override codex:work cmd true
assert_usage_error "two --auth-override for one agent" \
  "more than one --auth-override for codex" \
  --profile foo --auth-override codex:work --auth-override codex:other cmd true

# No command at all: the usage block instead of the full help, on stderr.
OUT="$(run_usage_yolo)"
assert_eq "no arguments exits 2" "2" "$?"
assert_eq "no arguments starts with usage rather than an error" 'Usage:' "${OUT%%$'\n'*}"
assert_eq "no arguments ends with the help pointer" "$TRY_HELP" "${OUT##*$'\n'}"
assert_eq "no arguments has no launch side effect" "" "$(launch_side_effects)"
assert_eq "the short usage goes to stderr" "" "$(run_usage_yolo_streams 2>/dev/null)"
OUT="$(run_usage_yolo --profile usage-fresh)"
assert_eq "flags without a command exit 2" "2" "$?"
assert_eq "flags without a command start with usage" 'Usage:' "${OUT%%$'\n'*}"
assert_eq "flags without a command end with the help pointer" "$TRY_HELP" "${OUT##*$'\n'}"
assert_eq "flags without a command have no launch side effect" "" "$(launch_side_effects)"

# The command is checked before the $HOME guard, which refuses a valid command.
USAGE_CWD="$FAKE_HOME"
assert_usage_error "an unknown command from \$HOME" \
  "unknown command 'bogus'" bogus
OUT="$(run_usage_yolo cmd true)"
assert_eq "a valid command from \$HOME is still refused" "1" "$?"
assert_contains "the \$HOME refusal keeps its message" "$OUT" "Error: refusing to run yolo from \$HOME ("
assert_not_contains "the \$HOME refusal never reaches the sandbox" "$OUT" "SMIND_SANDBOXED=1"
assert_eq "the \$HOME refusal has no launch side effect" "" "$(launch_side_effects)"
USAGE_CWD="$PROJECT_DIR"

# Host-state failures are not usage errors: they keep `Error:` and exit 1.
OUT="$(run_usage_yolo --delete-profile usage-fresh)"
assert_eq "a missing profile stays a runtime failure" "1" "$?"
assert_eq "a missing profile keeps its message" \
  "Error: profile 'usage-fresh' does not exist ($FAKE_HOME/.config/yolo/usage-fresh)" "$OUT"

# --help prints to stdout only, exits 0 and launches nothing.
HELP_OUT="$(run_usage_yolo_streams --help 2>/dev/null)"
assert_eq "--help exits 0" "0" "$?"
assert_eq "--help prints nothing to stderr" "" "$(run_usage_yolo_streams --help 2>&1 >/dev/null)"
assert_eq "-h prints the same help" "$HELP_OUT" "$(run_usage_yolo_streams -h 2>/dev/null)"
assert_eq "--help has no launch side effect" "" "$(launch_side_effects)"

# Launch trace: off by default. `--trace` (or YOLO_TRACE=1) hands the switch to
# the sandbox layer, to the entrypoint only when one runs (nothing else would
# drop the variable from the tool's environment), and to the clipboard broker.
unset YOLO_TRACE # the caller's own setting must not decide these cases
# The options the sandbox layer received, without the command after `--`.
sandbox_options() { awk '$0 == "--" { exit } { print }' <<< "$1"; }
option_count() { sandbox_options "$1" | grep -cx -- "$2"; }
assert_trace_switches() {
  local desc="$1" out="$2" sandbox_layer="$3" entrypoint="$4"
  assert_eq "$desc: --trace for the sandbox layer" "$sandbox_layer" "$(option_count "$out" --trace)"
  assert_eq "$desc: YOLO_SANDBOX_TRACE for the entrypoint" "$entrypoint" "$(option_count "$out" YOLO_SANDBOX_TRACE=1)"
}
TRACE_HOOKS='[{"command":"true trace-hook-marker","tags":[]}]'
TRACE_SECRET="$WORKDIR/trace-secret"
printf 'trace-secret-value\n' > "$TRACE_SECRET"

assert_trace_switches "default launch" "$(run_yolo cmd true)" 0 0
assert_trace_switches "--trace without an entrypoint" "$(run_yolo --trace cmd true)" 1 0
assert_trace_switches "YOLO_TRACE=1 without an entrypoint" "$(YOLO_TRACE=1 run_yolo cmd true)" 1 0
assert_trace_switches "YOLO_TRACE=0" "$(YOLO_TRACE=0 run_yolo cmd true)" 0 0
assert_trace_switches "empty YOLO_TRACE" "$(YOLO_TRACE='' run_yolo cmd true)" 0 0
OUT="$(run_yolo cmd true --trace)"
assert_trace_switches "--trace after the command" "$OUT" 0 0
assert_contains "--trace after the command belongs to the command" "$OUT" $'\n--\ntrue\n--trace'
assert_trace_switches "sandbox hooks without --trace" "$(YOLO_CMD_HOOKS_JSON="$TRACE_HOOKS" run_yolo cmd true)" 0 0
OUT="$(YOLO_CMD_HOOKS_JSON="$TRACE_HOOKS" run_yolo --trace cmd true)"
assert_trace_switches "sandbox hooks with --trace" "$OUT" 1 1
assert_contains "the entrypoint switch travels like its other inputs" "$OUT" $'--env\nYOLO_SANDBOX_TRACE=1\n'
assert_trace_switches "secrets with YOLO_TRACE=1" \
  "$(YOLO_TRACE=1 YOLO_SECRET_VARS="TRACE_TEST_SECRET=$TRACE_SECRET" run_yolo cmd true)" 1 1
assert_trace_switches "--cowboy-ride" "$(run_yolo --cowboy-ride cmd true)" 0 0
assert_trace_switches "--cowboy-ride --trace" "$(run_yolo --cowboy-ride --trace cmd true)" 1 0

# The clipboard broker announces its socket only under the same switch.
run_usage_yolo cmd true >/dev/null
assert_eq "default launch starts the broker without --trace" "0" "$(grep -c -- '--trace' "$USAGE_BROKER_LOG")"
launch_side_effects >/dev/null
run_usage_yolo --trace cmd true >/dev/null
assert_contains "--trace reaches the broker" "$(cat "$USAGE_BROKER_LOG")" "--tmux-socket $USAGE_TMUX_SOCKET"
assert_eq "--trace reaches the broker as its own flag" "1" "$(grep -c -- ' --trace$' "$USAGE_BROKER_LOG")"
launch_side_effects >/dev/null

TMUX_SHIM_DIR="$WORKDIR/tmux-shim"
mkdir -p "$TMUX_SHIM_DIR"
printf '#!%s\nexit 0\n' "$_bash_path" > "$TMUX_SHIM_DIR/tmux"
chmod +x "$TMUX_SHIM_DIR/tmux"
TMUX_SCOPE_LOG="$WORKDIR/tmux-scope.log"
TMUX_SCOPE_BROKER="$FAKE_BIN/tmux-scope-broker"
cat > "$TMUX_SCOPE_BROKER" <<EOF
#!$_bash_path
case "\$1" in
  client) [[ \$2 == probe ]]; exit ;;
  broker)
    printf '%s\n' "\$@" > '$TMUX_SCOPE_LOG'
    [[ \${FAIL_TMUX_BROKER:-0} != 1 ]] || exit 1
    exec '$_python_path' -c 'import socket, sys, time; s = socket.socket(socket.AF_UNIX); s.bind(sys.argv[1]); s.listen(); time.sleep(60)' "\$3"
    ;;
esac
EOF
chmod +x "$TMUX_SCOPE_BROKER"
run_tmux_scope() {
  TMUX="$USAGE_TMUX_SOCKET${TMUX_SCOPE_SUFFIX-,1234,42}" YOLO_TMUX="$_bash_path" \
    YOLO_CLIPBOARD_PROXY="$TMUX_SCOPE_BROKER" YOLO_CLIPBOARD_SHIM_DIR="$TMUX_SHIM_DIR" \
    SMIND_TMUX_COMMAND=/ambient-tmux YOLO_CLIPBOARD_SOCK=/ambient-socket \
    YOLO_SESSION_VARS=$'SMIND_TMUX_COMMAND=/configured-tmux\nTMUX_PANE=%43' \
    run_yolo --env TMUX=/caller-socket,1,1 --env TMUX_PANE=%44 \
      --env SMIND_TMUX_COMMAND=/caller-tmux --env YOLO_CLIPBOARD_SOCK=/caller-broker-sock \
      "$@" cmd true
}
last_sandbox_env() { sandbox_options "$1" | grep "^$2=" | tail -1; }

OUT="$(YOLO_ALLOW_TMUX_WINDOW_QUERY=1 TMUX_PANE=%17 run_tmux_scope)"
assert_eq "opt-in launch succeeds" 0 "$?"
assert_contains "broker pins the inherited pane and server PID" "$(cat "$TMUX_SCOPE_LOG")" $'--tmux-pane\n%17\n--tmux-server-pid\n1234'
assert_eq "child notifier uses the shim, overriding CLI and settings" \
  "SMIND_TMUX_COMMAND=$TMUX_SHIM_DIR/tmux" "$(last_sandbox_env "$OUT" SMIND_TMUX_COMMAND)"
assert_eq "child sees the pinned pane" TMUX_PANE=%17 "$(last_sandbox_env "$OUT" TMUX_PANE)"
BROKER_SOCK="$(sed -n '3p' "$TMUX_SCOPE_LOG")"
assert_eq "child sees the broker coordinate, not the host coordinate" "TMUX=$BROKER_SOCK,0,0" "$(last_sandbox_env "$OUT" TMUX)"
assert_eq "the shim uses the same broker socket" "YOLO_CLIPBOARD_SOCK=$BROKER_SOCK" "$(last_sandbox_env "$OUT" YOLO_CLIPBOARD_SOCK)"

assert_tmux_metadata_off() {
  local desc="$1" out="$2"
  assert_eq "$desc: no notifier tmux command" SMIND_TMUX_COMMAND= "$(last_sandbox_env "$out" SMIND_TMUX_COMMAND)"
  assert_eq "$desc: no origin pane" TMUX_PANE= "$(last_sandbox_env "$out" TMUX_PANE)"
}
assert_tmux_clipboard_only() {
  local desc="$1" out="$2" status="$3" args socket_path
  args="$(cat "$TMUX_SCOPE_LOG")"
  socket_path="$(sed -n '3p' <<< "$args")"
  assert_eq "$desc: launch succeeds" 0 "$status"
  assert_not_contains "$desc: broker does not pin a pane" "$args" --tmux-pane
  assert_not_contains "$desc: broker does not pin a server PID" "$args" --tmux-server-pid
  assert_tmux_metadata_off "$desc" "$out"
  assert_eq "$desc: clipboard still works" "YOLO_CLIPBOARD_SOCK=$socket_path" "$(last_sandbox_env "$out" YOLO_CLIPBOARD_SOCK)"
}
for pane in '%17' '%17invalid' ''; do
  allow=1
  [[ "$pane" == '%17' ]] && allow=0
  OUT="$(YOLO_ALLOW_TMUX_WINDOW_QUERY="$allow" TMUX_PANE="$pane" run_tmux_scope)"
  assert_tmux_clipboard_only "without a gated origin ($allow/$pane)" "$OUT" "$?"
done
for suffix in '' ',1234' ',,42' ',bogus,42' ',0,42' ',2147483648,42'; do
  OUT="$(YOLO_ALLOW_TMUX_WINDOW_QUERY=1 TMUX_PANE=%17 TMUX_SCOPE_SUFFIX="$suffix" run_tmux_scope)"
  assert_tmux_clipboard_only "invalid server PID (coordinate suffix [$suffix])" "$OUT" "$?"
done

OUT="$(FAIL_TMUX_BROKER=1 YOLO_ALLOW_TMUX_WINDOW_QUERY=1 TMUX_PANE=%17 run_tmux_scope)"
assert_eq "unavailable broker does not block launch" 0 "$?"
assert_tmux_metadata_off "unavailable broker" "$OUT"
assert_eq "unavailable broker disables clipboard" YOLO_CLIPBOARD_SOCK= "$(last_sandbox_env "$OUT" YOLO_CLIPBOARD_SOCK)"
assert_eq "unavailable broker disables TMUX" TMUX= "$(last_sandbox_env "$OUT" TMUX)"

rm -f "$TMUX_SCOPE_LOG"
OUT="$(YOLO_ALLOW_TMUX_WINDOW_QUERY=1 TMUX_PANE=%17 run_tmux_scope --cowboy-ride)"
assert_eq "cowboy ride launch succeeds" 0 "$?"
assert_eq "cowboy ride does not start a broker" 0 "$([[ -e "$TMUX_SCOPE_LOG" ]] && echo 1 || echo 0)"
assert_eq "cowboy ride does not override native command configuration" SMIND_TMUX_COMMAND=/caller-tmux "$(last_sandbox_env "$OUT" SMIND_TMUX_COMMAND)"
assert_not_contains "cowboy ride is not marked as sandboxed" "$OUT" SMIND_SANDBOXED=1

# End to end through the real sandbox layer and the real entrypoint. bwrap is a
# stand-in without a mount namespace: it applies --clearenv/--setenv, maps a
# value naming a bind destination back to its host source, and execs the command.
E2E_BIN="$WORKDIR/e2e-bin"
mkdir -p "$E2E_BIN"
cat > "$E2E_BIN/bwrap" <<EOF
#!$_bash_path
declare -A bound=()
pairs=()
while [[ \$# -gt 0 ]]; do
  case "\$1" in
    --setenv) pairs+=("\$2" "\$3"); shift 3 ;;
    --bind|--ro-bind|--dev-bind) bound["\$3"]="\$2"; shift 3 ;;
    --symlink) shift 3 ;;
    --dir|--dev|--proc|--tmpfs) shift 2 ;;
    --clearenv|--unshare-all|--share-net|--die-with-parent) shift ;;
    --) shift; break ;;
    -*) echo "bwrap stand-in: unexpected option \$1" >&2; exit 64 ;;
    *) break ;;
  esac
done
assignments=()
for ((i = 0; i < \${#pairs[@]}; i += 2)); do
  value="\${pairs[i + 1]}"
  [[ -n "\$value" && -n "\${bound[\$value]+x}" ]] && value="\${bound[\$value]}"
  assignments+=("\${pairs[i]}=\$value")
done
exec env -i "\${assignments[@]}" "\$@"
EOF
printf '%s\n' "#!$_bash_path" "exec '$_bash_path' '$SCRIPT_DIR/llm-sandbox.sh' \"\$@\"" > "$E2E_BIN/llm-sandbox"
printf '%s\n' "#!$_bash_path" "exec '$_bash_path' '$SCRIPT_DIR/sandbox-entrypoint.sh' \"\$@\"" > "$E2E_BIN/entrypoint"
chmod +x "$E2E_BIN/bwrap" "$E2E_BIN/llm-sandbox" "$E2E_BIN/entrypoint"
# The tool reports whether either trace variable reached its environment.
E2E_TOOL="$WORKDIR/e2e-tool.sh"
printf '%s\n' 'printf "tool-output %s %s\n" "${YOLO_SANDBOX_TRACE-unset}" "${YOLO_TRACE-unset}"' > "$E2E_TOOL"
# run_e2e_yolo STDERR_FILE [yolo flags...]: launches the tool behind a sandbox hook.
run_e2e_yolo() {
  local stderr_file="$1"
  shift
  cd "$PROJECT_DIR" &&
    HOME="$FAKE_HOME" \
    XDG_RUNTIME_DIR="$FAKE_XDG" \
    PATH="$E2E_BIN:$PATH" \
    YOLO_CMD_HOOKS_JSON='[{"command":"true e2e-hook-marker","tags":[]}]' \
    YOLO_LLM_SANDBOX="$E2E_BIN/llm-sandbox" \
    YOLO_SANDBOX_ENTRYPOINT="$E2E_BIN/entrypoint" \
    YOLO_NIX_LD="$(command -v true)" \
    YOLO_JQ="$(command -v jq)" \
    YOLO_TASKSET="$(command -v taskset)" \
    YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" \
    bash "$SCRIPT" "$@" cmd "$_bash_path" "$E2E_TOOL" 2> "$stderr_file"
}
e2e_trace_shape() { sed -E 's/^(\++) [0-9]+[.,][0-9]+ /\1 T /' "$1"; }

OUT="$(run_e2e_yolo "$WORKDIR/e2e.default")"
assert_eq "default launch succeeds end to end" "0" "$?"
assert_eq "default launch shows only the tool's output" "tool-output unset unset" "$OUT"
assert_eq "default launch prints nothing of its own" "" "$(cat "$WORKDIR/e2e.default")"

PROFILE_ENV_TOOL="$WORKDIR/profile-env.sh"
printf '%s\n' 'printf "<%s>|<%s>|<%s>\n" "$COMMON" "$MODE" "${WORK_ONLY-unset}"' > "$PROFILE_ENV_TOOL"
check_profile_env() {
  local expected="$1" out
  shift
  out="$(YOLO_SESSION_VARS=$'COMMON=shared\nMODE=global' \
    YOLO_PROFILE_CONFIG_JSON='{"":{"mounts":[],"prompts":[],"secretVars":{},"validatedVars":[],"sessionVars":{"COMMON":"shared","MODE":"unnamed"}},"work.v2":{"mounts":[],"prompts":[],"secretVars":{},"validatedVars":[],"sessionVars":{"COMMON":"shared","MODE":" x=y $HOME\\bin ","WORK_ONLY":""}},"personal":{"mounts":[],"prompts":[],"secretVars":{},"validatedVars":[],"sessionVars":{"COMMON":"shared","MODE":"personal"}}}' \
    E2E_TOOL="$PROFILE_ENV_TOOL" run_e2e_yolo "$WORKDIR/e2e.profile" "$@")"
  assert_eq "profile environment ($*) launches" 0 "$?"
  assert_eq "profile environment ($*) reaches the child" "$expected" "$out"
}
check_profile_env '<shared>|<unnamed>|<unset>'
check_profile_env '<shared>|< x=y $HOME\bin >|<>' --profile work.v2
check_profile_env '<shared>|<personal>|<unset>' --profile personal
check_profile_env '<shared>|<global>|<unset>' --profile default
check_profile_env '<shared>|<cli>|<>' -p work.v2 --env MODE=cli
check_profile_env '<>|<>|<unset>' --cowboy-ride --profile work.v2

OUT="$(YOLO_SESSION_VARS=$'COMMON=shared\nMODE=global' \
  YOLO_PROFILE_CONFIG_JSON='{"work.v2":{"sessionVars":{"MODE":"incomplete"}}}' \
  E2E_TOOL="$PROFILE_ENV_TOOL" run_e2e_yolo "$WORKDIR/e2e.profile" --profile work.v2)"
assert_eq "an incomplete profile configuration is refused" "1" "$?"
assert_contains "the incomplete profile refusal names the missing members" "$(cat "$WORKDIR/e2e.profile")" "lacks: mounts, prompts, secretVars, validatedVars"

for _how in flag environment; do
  if [[ "$_how" == flag ]]; then
    OUT="$(run_e2e_yolo "$WORKDIR/e2e.$_how" --trace)"
  else
    OUT="$(YOLO_TRACE=1 run_e2e_yolo "$WORKDIR/e2e.$_how")"
  fi
  assert_eq "traced launch ($_how) succeeds end to end" "0" "$?"
  assert_eq "traced launch ($_how) hides both switches from the tool" "tool-output unset unset" "$OUT"
  E2E_TRACE="$(e2e_trace_shape "$WORKDIR/e2e.$_how")"
  assert_eq "traced launch ($_how) prints the host exec and the four in-sandbox lines" "5" "$(grep -c '' <<< "$E2E_TRACE")"
  assert_contains "traced launch ($_how) starts with the timestamped exec of bwrap" \
    "$(head -n 1 <<< "$E2E_TRACE")" "+ T exec bwrap --unshare-all --share-net --die-with-parent --clearenv "
  assert_contains "traced launch ($_how) traces the hook command" "$E2E_TRACE" $'\n++ T true e2e-hook-marker\n'
  assert_eq "traced launch ($_how) ends with the final exec" \
    "+ T exec $_bash_path $E2E_TOOL" "$(tail -n 1 <<< "$E2E_TRACE")"
done

# Registered tokens end to end: the real llm-sandbox and entrypoint behind a
# bwrap stand-in that also records its final binds (destination TAB source).
# The tool reports which token variables it received and reads its token file
# through those binds, so a file the sandbox would not see reads as unbound.
TOKEN_E2E_BIN="$WORKDIR/token-e2e-bin"
TOKEN_E2E_BINDS="$WORKDIR/token-e2e.binds"
TOKEN_E2E_KINDS="$WORKDIR/token-e2e.kinds"
mkdir -p "$TOKEN_E2E_BIN"
{
  printf '%s\n' "#!$_bash_path" ": > '$TOKEN_E2E_BINDS'" ": > '$TOKEN_E2E_KINDS'" 'args=("$@")'
  printf '%s\n' 'for ((i = 0; i < ${#args[@]}; i++)); do'
  printf '%s\n' '  case "${args[i]}" in'
  printf '%s\n' "    --bind|--ro-bind|--dev-bind) printf '%s\t%s\n' \"\${args[i + 2]}\" \"\${args[i + 1]}\" >> '$TOKEN_E2E_BINDS'; printf '%s\t%s\t%s\n' \"\${args[i]}\" \"\${args[i + 2]}\" \"\${args[i + 1]}\" >> '$TOKEN_E2E_KINDS'; i=\$((i + 2)) ;;"
  printf '%s\n' '    --setenv|--symlink) i=$((i + 2)) ;;'
  printf '%s\n' '    --dir|--dev|--proc|--tmpfs) i=$((i + 1)) ;;'
  printf '%s\n' '  esac'
  printf '%s\n' 'done'
  printf '%s\n' "exec '$E2E_BIN/bwrap' \"\$@\""
} > "$TOKEN_E2E_BIN/bwrap"
chmod +x "$TOKEN_E2E_BIN/bwrap"
TOKEN_E2E_TOOL="$WORKDIR/token-e2e-tool.sh"
# The tool runs with the environment the stand-in builds (no PATH in cowboy
# mode), so it names its programs by absolute path. Like bwrap, the last bind
# covering the token file's path decides what it reads. TOKEN_ORIGINAL, when set,
# names a host file the bound token file must equal byte for byte.
{
  printf '%s\n' 'printf "literal=%s\n" "${MANURE_TOKEN:+set}"'
  printf '%s\n' 'f="${MANURE_TOKEN_FILE-}"; best=; src='
  printf '%s\n' 'while IFS=$'"'"'\t'"'"' read -r dest source; do'
  printf '%s\n' '  if [[ -n "$f" && ( "$dest" == / || "$f" == "$dest" || "$f" == "$dest"/* ) ]]; then best="$dest"; src="$source"; fi'
  printf '%s\n' "done < '$TOKEN_E2E_BINDS'"
  printf '%s\n' 'if [[ -z "$best" ]]; then printf "bound=none\n"; exit 0; fi'
  printf '%s\n' 'host="$src${f#"$best"}"; [[ "$best" == / ]] && host="$f"'
  printf '%s\n' "if ! content=\"\$('$(command -v cat)' -- \"\$host\")\"; then printf 'bound=unreadable\n'; exit 1; fi"
  printf '%s\n' 'printf "bound=%s\n" "$content"'
  printf '%s\n' 'if [[ -n "${TOKEN_ORIGINAL-}" ]]; then'
  printf '%s\n' "  '$(command -v cmp)' -s -- \"\$host\" \"\$TOKEN_ORIGINAL\"; cmp_status=\$?"
  printf '%s\n' '  printf "same-bytes=%s\n" "$cmp_status"'
  printf '%s\n' 'fi'
} > "$TOKEN_E2E_TOOL"
TOKEN_E2E_XDG="$FAKE_XDG"
# run_token_e2e STDERR_FILE [yolo flags...]
run_token_e2e() {
  local stderr_file="$1"
  shift
  cd "$PROJECT_DIR" &&
    HOME="$FAKE_HOME" \
    XDG_RUNTIME_DIR="$TOKEN_E2E_XDG" \
    PATH="$TOKEN_E2E_BIN:$E2E_BIN:$PATH" \
    YOLO_LLM_SANDBOX="$E2E_BIN/llm-sandbox" \
    YOLO_SANDBOX_ENTRYPOINT="$E2E_BIN/entrypoint" \
    YOLO_NIX_LD="$(command -v true)" \
    YOLO_JQ="$(command -v jq)" \
    YOLO_TASKSET="$(command -v taskset)" \
    YOLO_CUSTOM_PROMPT="$SCRIPT_DIR/custom-prompt.sh" \
    bash "$SCRIPT" "$@" cmd "$_bash_path" "${TOKEN_E2E_RUN_TOOL:-$TOKEN_E2E_TOOL}" 2> "$stderr_file"
}
unset HAYSTACK_TOKEN HAYSTACK_TOKEN_FILE MANURE_TOKEN MANURE_TOKEN_FILE

# A registered file token reaches the sandbox as a readable file.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
OUT="$(run_token_e2e "$WORKDIR/token-e2e.err")"
assert_eq "file token launch succeeds end to end" "0" "$?"
assert_eq "file token is bound and readable in the sandbox" $'literal=\nbound='"$TOKEN" "$OUT"

# 7b. The private copy has exactly the validated file's bytes, with and without
# a final newline.
RAW_TOKEN_FILE="$WORKDIR/runtime-token-raw"
printf '%s' "$TOKEN" > "$RAW_TOKEN_FILE"
for ORIGINAL in "$TOKEN_FILE" "$RAW_TOKEN_FILE"; do
  export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$ORIGINAL"
  OUT="$(run_token_e2e "$WORKDIR/token-e2e.err" --env "TOKEN_ORIGINAL=$ORIGINAL")"
  assert_eq "exact copy of $ORIGINAL launches" "0" "$?"
  assert_eq "the sandbox's copy of $ORIGINAL has its exact bytes" $'literal=\nbound='"$TOKEN"$'\nsame-bytes=0' "$OUT"
done

# The copy is mounted at the configured path: inside the sandbox NAME_FILE
# keeps the configured value, reads the validated file's exact bytes and
# cannot be written. The checking tool reports, per variable, its value, the
# bytes behind it through the last covering bind, whether those equal the
# configured host file, and whether that bind is writable.
TOKEN_E2E_PATH_TOOL="$WORKDIR/token-e2e-path-tool.sh"
{
  printf '%s\n' 'for var in $CHECK_VARS; do'
  printf '%s\n' '  f="${!var-}"; kind=; best=; src='
  printf '%s\n' '  while IFS=$'"'"'\t'"'"' read -r k dest source; do'
  printf '%s\n' '    if [[ -n "$f" && ( "$dest" == / || "$f" == "$dest" || "$f" == "$dest"/* ) ]]; then kind="$k"; best="$dest"; src="$source"; fi'
  printf '%s\n' "  done < '$TOKEN_E2E_KINDS'"
  printf '%s\n' '  if [[ -z "$best" ]]; then printf "%s=%s unbound\n" "$var" "$f"; continue; fi'
  printf '%s\n' '  host="$src${f#"$best"}"; [[ "$best" == / ]] && host="$f"'
  printf '%s\n' "  if ! content=\"\$('$(command -v cat)' -- \"\$host\")\"; then printf '%s=%s unreadable\n' \"\$var\" \"\$f\"; continue; fi"
  printf '%s\n' "  '$(command -v cmp)' -s -- \"\$host\" \"\$f\"; same=\$?"
  printf '%s\n' '  case "$kind" in --bind|--dev-bind) writable=yes ;; *) writable=no ;; esac'
  printf '%s\n' '  printf "%s=%s bound=%s same-bytes=%s writable=%s\n" "$var" "$f" "$content" "$same" "$writable"'
  printf '%s\n' 'done'
  printf '%s\n' 'if [[ -n "${CHECK_EXISTS-}" ]]; then if [[ -e "$CHECK_EXISTS" ]]; then echo "mount-point=present"; else echo "mount-point=absent"; fi; fi'
} > "$TOKEN_E2E_PATH_TOOL"
OTHER_TOKEN_FILE="$WORKDIR/runtime-token-other"
printf '%s' "$OTHER_TOKEN" > "$OTHER_TOKEN_FILE"
WORKSPACE_TOKEN="$PROJECT_DIR/workspace-token"
printf '%s\n' "$TOKEN" > "$WORKSPACE_TOKEN"
TOKEN_E2E_RUN_TOOL="$TOKEN_E2E_PATH_TOOL"
# Not otherwise visible; inside the read-write workspace; under /nix outside
# the store (the alias /nix/../<path>); two registrations.
for CASE in hidden workspace nix two; do
  case "$CASE" in
    hidden) CONFIGURED="$TOKEN_FILE"; export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$CONFIGURED"; VARS=MANURE_TOKEN_FILE ;;
    workspace) CONFIGURED="$WORKSPACE_TOKEN"; export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$CONFIGURED"; VARS=MANURE_TOKEN_FILE ;;
    nix) CONFIGURED="/nix/..$TOKEN_FILE"; export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$CONFIGURED"; VARS=MANURE_TOKEN_FILE ;;
    two) CONFIGURED="$TOKEN_FILE"; export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$CONFIGURED"$'\n'"CHRONICLE_TOKEN_FILE=$OTHER_TOKEN_FILE"; VARS="MANURE_TOKEN_FILE CHRONICLE_TOKEN_FILE" ;;
  esac
  OUT="$(run_token_e2e "$WORKDIR/token-e2e.err" --env "CHECK_VARS=$VARS")"
  assert_eq "configured path ($CASE): launch succeeds" "0" "$?"
  EXPECTED="MANURE_TOKEN_FILE=$CONFIGURED bound=$TOKEN same-bytes=0 writable=no"
  [[ "$CASE" == two ]] && EXPECTED+=$'\n'"CHRONICLE_TOKEN_FILE=$OTHER_TOKEN_FILE bound=$OTHER_TOKEN same-bytes=0 writable=no"
  assert_eq "configured path ($CASE): the copy is mounted read-only there with the exact bytes" "$EXPECTED" "$OUT"
done
# The copy is bound after every other bind: an explicit bind of another
# directory at the configured file's directory, or at the file itself, covers
# nothing.
FAKE_COPIES="$WORKDIR/fake-copies"
mkdir -p "$FAKE_COPIES"
printf '%s' "$OTHER_TOKEN" > "$FAKE_COPIES/${TOKEN_FILE##*/}"
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
for COVER in "$FAKE_COPIES,${TOKEN_FILE%/*}" "$FAKE_COPIES/${TOKEN_FILE##*/},$TOKEN_FILE"; do
  OUT="$(run_token_e2e "$WORKDIR/token-e2e.err" --bind "$COVER" --env CHECK_VARS=MANURE_TOKEN_FILE)"
  assert_eq "a bind $COVER launches" "0" "$?"
  assert_eq "a bind $COVER does not cover the private copy" "MANURE_TOKEN_FILE=$TOKEN_FILE bound=$TOKEN same-bytes=0 writable=no" "$OUT"
done
TOKEN_E2E_RUN_TOOL=""
# Another directory bound at the configured file's directory, lacking the
# file: read-write, the mount point is created there for the launch and
# removed after it; read-only, no mount point can exist, so the launch is
# refused with a message.
EMPTY_COVER="$WORKDIR/empty-cover"
mkdir -p "$EMPTY_COVER"
OUT="$(TOKEN_E2E_RUN_TOOL="$TOKEN_E2E_PATH_TOOL" run_token_e2e "$WORKDIR/token-e2e.err" --bind "$EMPTY_COVER,${TOKEN_FILE%/*}" --env CHECK_VARS=MANURE_TOKEN_FILE --env "CHECK_EXISTS=$EMPTY_COVER/${TOKEN_FILE##*/}")"
assert_eq "a read-write directory lacking the token file at its directory: launch succeeds" "0" "$?"
assert_eq "a read-write directory lacking the token file: the copy is served on a mount point created there" "MANURE_TOKEN_FILE=$TOKEN_FILE bound=$TOKEN same-bytes=0 writable=no"$'\n'"mount-point=present" "$OUT"
LEFTOVER="$(find "$EMPTY_COVER" -mindepth 1 -print)"
assert_eq "the mount point in the read-write directory: leftover search runs" "0" "$?"
assert_eq "the mount point in the read-write directory is removed after the launch" "" "$LEFTOVER"
OUT="$(run_token_e2e "$WORKDIR/token-e2e.err" --ro-bind "$EMPTY_COVER,${TOKEN_FILE%/*}")"
assert_eq "a read-only directory lacking the token file at its directory is refused" "3" "$?"
assert_eq "the unservable path runs no tool" "" "$OUT"
assert_contains "the unservable path is named" "$(<"$WORKDIR/token-e2e.err")" "MANURE_TOKEN_FILE: the token file $TOKEN_FILE cannot be mounted"

# The staging directory inside the workspace: through the real llm-sandbox,
# bwrap receives the workspace bind, then an empty directory over the staging
# directory's path in it, and the client still reads the private copy.
TOKEN_E2E_XDG="$PROJECT_DIR/xdg-inside-workspace"
mkdir -p "$TOKEN_E2E_XDG"
OUT="$(run_token_e2e "$WORKDIR/token-e2e.err")"
assert_eq "staging inside the workspace: launch succeeds end to end" "0" "$?"
assert_eq "staging inside the workspace: the private copy is read" $'literal=\nbound='"$TOKEN" "$OUT"
WORKSPACE_BIND_AT=""
MASK_AT=""
BIND_INDEX=0
while IFS=$'\t' read -r DEST SOURCE; do
  BIND_INDEX=$((BIND_INDEX + 1))
  [[ "$DEST" == "$PROJECT_DIR" && "$SOURCE" == "$PROJECT_DIR" ]] && WORKSPACE_BIND_AT="$BIND_INDEX"
  [[ "$DEST" == "$TOKEN_E2E_XDG"/yolo-secrets.* && "$SOURCE" == "$DEST/mask" ]] && MASK_AT="$BIND_INDEX"
done < "$TOKEN_E2E_BINDS"
TESTS_RUN=$((TESTS_RUN + 1))
if [[ -z "$WORKSPACE_BIND_AT" || -z "$MASK_AT" || "$MASK_AT" -le "$WORKSPACE_BIND_AT" ]]; then
  echo "FAIL: staging inside the workspace: bwrap masks it after the workspace bind -- workspace [$WORKSPACE_BIND_AT], mask [$MASK_AT]"
  FAILURES=$((FAILURES + 1))
fi
LEFTOVER="$(find "$TOKEN_E2E_XDG" -mindepth 1 -print)"
assert_eq "staging inside the workspace: leftover search runs" "0" "$?"
assert_eq "staging inside the workspace: nothing remains" "" "$LEFTOVER"
rm -rf "$TOKEN_E2E_XDG"
TOKEN_E2E_XDG="$FAKE_XDG"

# Tracing: --trace with a registered token still prints the launch trace.
OUT="$(run_token_e2e "$WORKDIR/token-e2e.err" --trace)"
assert_eq "traced launch with a registered token succeeds" "0" "$?"
assert_contains "traced launch with a registered token prints the exec of bwrap" "$(e2e_trace_shape "$WORKDIR/token-e2e.err")" "+ T exec bwrap "
assert_file_lacks "traced launch with a registered token shows no token" "$WORKDIR/token-e2e.err" "$TOKEN"

# 3. --env with a literal for a file-registered token is refused: no tool runs
# and the literal stays out of the launch trace.
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$TOKEN_FILE"
OUT="$(run_token_e2e "$WORKDIR/token-e2e.err" --trace --env "MANURE_TOKEN=$OTHER_TOKEN")"
assert_eq "--env MANURE_TOKEN is refused end to end" "2" "$?"
assert_eq "--env MANURE_TOKEN refusal runs no tool" "" "$OUT"
assert_file_lacks "--env MANURE_TOKEN never reaches the launch trace" "$WORKDIR/token-e2e.err" "$OTHER_TOKEN"

# 3c. --cowboy-ride delivers registered tokens the same way: a file token as a
# private copy, an ambient literal through the composed file.
OUT="$(run_token_e2e "$WORKDIR/token-e2e.err" --cowboy-ride)"
assert_eq "cowboy: file token launch succeeds end to end" "0" "$?"
assert_eq "cowboy: file token is delivered and readable" $'literal=\nbound='"$TOKEN" "$OUT"
export MANURE_TOKEN="$OTHER_TOKEN"
OUT="$(run_token_e2e "$WORKDIR/token-e2e.err" --cowboy-ride)"
assert_eq "cowboy: literal launch succeeds end to end" "0" "$?"
assert_eq "cowboy: the literal is delivered" $'literal=set\nbound=none' "$OUT"
unset MANURE_TOKEN

# 5. A token file under /nix but outside the store (here the lexical alias
# /nix/../<path>, which llm-sandbox's --ro filter treats as already bound) is
# delivered, not silently dropped.
NIX_ALIAS_TOKEN="/nix/..$TOKEN_FILE"
export YOLO_VALIDATED_VARS="MANURE_TOKEN_FILE=$NIX_ALIAS_TOKEN"
OUT="$(run_token_e2e "$WORKDIR/token-e2e.err")"
assert_eq "token file under /nix outside the store launches" "0" "$?"
assert_eq "token file under /nix outside the store is bound and readable" $'literal=\nbound='"$TOKEN" "$OUT"
unset YOLO_VALIDATED_VARS
assert_no_leftover "token launches"

# Per-profile configuration. A declared profile's entry in
# YOLO_PROFILE_CONFIG_JSON carries its complete settings and replaces the
# profile-wide ones; an undeclared name keeps them.
SHARED_MOUNT_DIR="$WORKDIR/shared-mount"
PROFILE_MOUNT_DIR="$WORKDIR/profile-mount"
mkdir -p "$SHARED_MOUNT_DIR" "$PROFILE_MOUNT_DIR"
SHARED_SECRET_FILE="$WORKDIR/shared-secret"
printf 'shared-secret-value\n' > "$SHARED_SECRET_FILE"
PROFILE_SECRET_FILE="$WORKDIR/profile-secret"
printf 'profile-secret-value\n' > "$PROFILE_SECRET_FILE"
SHARED_MOUNTS="$(jq -nc --arg path "$SHARED_MOUNT_DIR" '[{path:$path,access:"ro",tags:[],instruction:null}]')"
SHARED_PROMPTS='[{"target":"*","tags":[],"prompt":"shared-only-prompt"}]'
PROFILE_CONFIG_JSON="$(jq -nc \
  --arg sharedMount "$SHARED_MOUNT_DIR" --arg ownMount "$PROFILE_MOUNT_DIR" \
  --arg shared "$SHARED_SECRET_FILE" --arg own "$PROFILE_SECRET_FILE" --arg tokenFile "$TOKEN_FILE" \
  '{ playq: {
       mounts: [{ path: $sharedMount, access: "ro", tags: [], instruction: null },
                { path: $ownMount, access: "rw", tags: [], instruction: null }],
       prompts: [{ target: "*", tags: [], prompt: "shared-only-prompt" },
                 { target: "*", tags: [], prompt: "profile-only-prompt" }],
       secretVars: { SHARED_SECRET: $shared, PROFILE_SECRET: $own },
       validatedVars: ["PROFILE_TOKEN_FILE=\($tokenFile)"],
       sessionVars: { MODE: "playq" }
     } }')"
run_profile_config() {
  YOLO_MOUNTS_JSON="$SHARED_MOUNTS" \
  YOLO_PROMPT_JSON="$SHARED_PROMPTS" \
  YOLO_SECRET_VARS="SHARED_SECRET=$SHARED_SECRET_FILE" \
  YOLO_SESSION_VARS=$'MODE=global' \
  YOLO_TOKEN_CAPTURE_KEYS="PROFILE_TOKEN_FILE" \
  YOLO_PROFILE_CONFIG_JSON="$PROFILE_CONFIG_JSON" \
  run_yolo "$@"
}

OUT="$(run_profile_config --profile playq pi)"
assert_eq "a declared profile launches" "0" "$?"
assert_contains "a declared profile applies its own mount" "$OUT" "$PROFILE_MOUNT_DIR"
assert_contains "a declared profile keeps the profile-wide mount" "$OUT" "$SHARED_MOUNT_DIR"
assert_contains "a declared profile applies its own prompt fragment" "$OUT" "profile-only-prompt"
assert_contains "a declared profile keeps the profile-wide prompt fragment" "$OUT" "shared-only-prompt"
assert_contains "a declared profile composes its own secret" "$OUT" "PROFILE_SECRET=profile-secret-value"
assert_contains "a declared profile keeps the profile-wide secret" "$OUT" "SHARED_SECRET=shared-secret-value"
assert_contains "a declared profile sets its own session variable" "$OUT" "MODE=playq"
assert_contains "a declared profile registers its own runtime token" "$OUT" "PROFILE_TOKEN_FILE=$TOKEN_FILE"
assert_no_leftover "declared profile"

for _launch in "without a profile|pi" "with an undeclared profile|--profile other pi"; do
  OUT="$(run_profile_config ${_launch#*|})"
  assert_eq "a launch ${_launch%%|*} keeps the profile-wide settings" "0" "$?"
  assert_contains "a launch ${_launch%%|*} keeps the profile-wide mount" "$OUT" "$SHARED_MOUNT_DIR"
  assert_not_contains "a launch ${_launch%%|*} gets no profile mount" "$OUT" "$PROFILE_MOUNT_DIR"
  assert_contains "a launch ${_launch%%|*} keeps the profile-wide prompt fragment" "$OUT" "shared-only-prompt"
  assert_not_contains "a launch ${_launch%%|*} gets no profile prompt fragment" "$OUT" "profile-only-prompt"
  assert_contains "a launch ${_launch%%|*} keeps the profile-wide secret" "$OUT" "SHARED_SECRET=shared-secret-value"
  assert_not_contains "a launch ${_launch%%|*} gets no profile secret" "$OUT" "PROFILE_SECRET"
  assert_contains "a launch ${_launch%%|*} keeps the profile-wide session variable" "$OUT" "MODE=global"
  assert_not_contains "a launch ${_launch%%|*} does not register the profile's runtime token" "$OUT" "PROFILE_TOKEN"
done

# A runtime token only one profile registers is scrubbed from the launcher's
# environment in every launch, and is a token in that profile's launches only.
OWN_TOKEN_JSON='{"playq":{"mounts":[],"prompts":[],"secretVars":{},"validatedVars":["PROFILE_TOKEN="],"sessionVars":{}}}'
export PROFILE_TOKEN="$OTHER_TOKEN"
YOLO_TOKEN_CAPTURE_KEYS="PROFILE_TOKEN" YOLO_PREHOOKS_JSON="$PROBE_HOOK" run_probe_yolo --profile other pi
assert_eq "a token another profile registers launches elsewhere" "0" "$STATUS"
assert_file_lacks "a token another profile registers reaches no host hook" "$PROBE_DIR/hook-env" "$OTHER_TOKEN"
assert_file_lacks "a token another profile registers reaches no sandbox wrapper" "$PROBE_DIR/env" "$OTHER_TOKEN"
YOLO_TOKEN_CAPTURE_KEYS="PROFILE_TOKEN" YOLO_PROFILE_CONFIG_JSON="$OWN_TOKEN_JSON" run_probe_yolo --profile playq pi
assert_eq "a profile's own runtime token launches" "0" "$STATUS"
assert_file_lacks "a profile's own runtime token is consumed, not exported" "$PROBE_DIR/env" "$OTHER_TOKEN"
unset PROFILE_TOKEN

if [[ $FAILURES -ne 0 ]]; then
  echo "$FAILURES of $TESTS_RUN tests failed"
  exit 1
fi
echo "All $TESTS_RUN tests passed"
