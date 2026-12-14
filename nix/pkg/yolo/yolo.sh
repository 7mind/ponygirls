#!/usr/bin/env bash
# yolo - unified LLM tool launcher with llm-sandbox
#
# Required env vars (set by Nix wrapper):
#   YOLO_LLM_SANDBOX            - path to llm-sandbox binary
#   YOLO_SANDBOX_ENTRYPOINT     - path to the in-sandbox entrypoint (loads secrets + sandbox hooks, then exec)
#   YOLO_NIX_LD                 - path to nix-ld binary (bound as /lib64/ld-linux-x86-64.so.2)
#   YOLO_JQ                     - path to jq binary
#   YOLO_TASKSET                - path to taskset binary (util-linux; CPU-affinity limit)
#   YOLO_CUSTOM_PROMPT          - path to the shared prompt-composition library
#   YOLO_SQLITE                 - path to sqlite3 (only needed by --copy-sessions codex:…)
#
# Optional env vars:
#   YOLO_MANAGED_CONFIG_HOME - home-like source of managed assets for named profiles only
#   YOLO_PODMAN_SOCKET_PATH - rootless podman socket path (enables container forwarding)
#   YOLO_PODMAN_SOCKET_URI  - rootless podman socket URI
#   YOLO_MOUNTS_JSON        - configured filesystem grants with optional agent instructions
#   YOLO_MOUNT_HELPERS      - shared library for selecting and describing configured grants
#   YOLO_SECRET_VARS         - newline-separated NAME=/path/to/secret list (smind.hm.dev.llm.yolo.
#                              secretSessionVariables); each readable file's content is composed into
#                              one 0600 file, bound once, and sourced inside the sandbox (never via argv)
#   YOLO_SANDBOX_BIN         - bin dir of a buildEnv of extra packages (smind.hm.dev.llm.yolo.packages)
#                              to prepend onto PATH inside the sandbox; empty means none
#   YOLO_SESSION_VARS        - newline-separated NAME=VALUE list shared by every sandbox profile
#   YOLO_PROFILE_CONFIG_JSON - declared profile name -> its complete { mounts, prompts, secretVars,
#                              validatedVars, sessionVars } (empty key for the unnamed profile);
#                              a declared profile's entry replaces the shared inputs above
#   YOLO_TOKEN_CAPTURE_KEYS  - newline-separated keys (NAME_TOKEN / NAME_TOKEN_FILE) of the runtime
#                              tokens every declared profile registers; scrubbed from the environment
#                              before the flags are parsed
#   YOLO_PROMPT_JSON         - JSON array of { target, tags, prompt } objects (smind.hm.dev.llm.yolo.
#                              promptExtensions); yolo.sh composes each agent's --append-system-prompt
#                              with jq, dropping objects whose tags hit the --disable set
#   YOLO_PREHOOKS_JSON       - JSON array of { command, tags, targets } host hooks (smind.hm.dev.llm.yolo.
#                              hooks.pre-start.host) run before an agent session, dropping --disable'd tags
#   YOLO_SANDBOX_HOOKS_JSON  - JSON array of { command, tags, targets } sandbox hooks (hooks.pre-start.sandbox);
#                              surviving commands are composed into a script the entrypoint sources
#   YOLO_CLIPBOARD_PROXY     - host binary for the clipboard broker (defects:D262)
#   YOLO_CLIPBOARD_SHIM_DIR  - directory containing a `tmux` symlink to the proxy (prepended to
#                              sandbox PATH so agent load-buffer/save-buffer calls hit the shim)
#   YOLO_TMUX                - absolute path to host tmux (broker invokes this with fixed argv)
#   YOLO_TRACE               - 1 prints the launch trace, like --trace (caller's environment)

# Shell tracing and allexport, set or inherited, are suspended around every
# statement that expands a credential (capture, resolution, composition) and
# restored afterwards, so neither a trace line nor an exported scratch
# variable can carry one. Sections do not nest.
_yolo_saved_shell_options=""
credential_section() { { _yolo_saved_shell_options="$-"; set +x +a; } 2>/dev/null; }
end_credential_section() {
  { [[ "$_yolo_saved_shell_options" != *a* ]] || set -a; [[ "$_yolo_saved_shell_options" != *x* ]] || set -x; } 2>/dev/null
}

# Registered runtime tokens (YOLO_VALIDATED_VARS, one KEY=fallback-file line
# each; KEY is NAME_TOKEN or NAME_TOKEN_FILE). Which registrations apply
# depends on the selected profile, which is known only after the flags are
# parsed, and no host-side child of the launcher may see a registered token's
# environment. So before anything else runs, the caller's NAME_TOKEN and
# NAME_TOKEN_FILE of every key any profile registers — the profile-wide
# YOLO_VALIDATED_VARS lines and YOLO_TOKEN_CAPTURE_KEYS, the keys of every
# declared profile's own registrations — are captured into arrays (bash never
# exports an array) and removed from the launcher's environment.
# select_registered_tokens later keeps the registrations of the selected profile.
TOKEN_NAMES=()
TOKEN_KEYS=()
TOKEN_FALLBACKS=()
TOKEN_LITERALS=()
TOKEN_FILES=()
CAPTURED_NAMES=()
CAPTURED_LITERALS=()
CAPTURED_FILES=()
capture_token_environment() {
  credential_section
  local +x line key base partner i seen
  while IFS= read -r line; do
    [[ -n "$line" ]] || continue
    key="${line%%=*}"
    if [[ ! "$key" =~ ^[A-Z_][A-Z0-9_]*_TOKEN(_FILE)?$ ]]; then
      echo "yolo: invalid registered token variable '$key'" >&2
      exit 3
    fi
    base="${key%_FILE}"
    partner="${base}_FILE"
    seen=0
    for i in "${!CAPTURED_NAMES[@]}"; do
      [[ "${CAPTURED_NAMES[i]}" == "$base" ]] && seen=1
    done
    [[ $seen -eq 1 ]] && continue
    CAPTURED_NAMES+=("$base")
    CAPTURED_LITERALS+=("${!base:-}")
    CAPTURED_FILES+=("${!partner:-}")
  done <<< "${YOLO_VALIDATED_VARS:-}"$'\n'"${YOLO_TOKEN_CAPTURE_KEYS:-}"
  for base in "${CAPTURED_NAMES[@]}"; do
    unset "$base" "${base}_FILE"
  done
  end_credential_section
}
capture_token_environment
unset YOLO_TOKEN_CAPTURE_KEYS

# The registrations of the selected profile, read from YOLO_VALIDATED_VARS as
# select_profile_config left it (a declared profile's complete list, else the
# profile-wide one). Two registrations of one base name are refused. A base
# name only another profile registers is not a token in this launch, and its
# captured values are dropped. A key the capture above did not see — a caller
# that supplies YOLO_PROFILE_CONFIG_JSON without YOLO_TOKEN_CAPTURE_KEYS — is
# read from the environment here.
select_registered_tokens() {
  credential_section
  local +x line key base partner i found
  while IFS= read -r line; do
    [[ -n "$line" ]] || continue
    key="${line%%=*}"
    if [[ ! "$key" =~ ^[A-Z_][A-Z0-9_]*_TOKEN(_FILE)?$ ]]; then
      echo "yolo: invalid registered token variable '$key'" >&2
      exit 3
    fi
    base="${key%_FILE}"
    partner="${base}_FILE"
    for i in "${!TOKEN_NAMES[@]}"; do
      if [[ "${TOKEN_NAMES[i]}" == "$base" ]]; then
        echo "yolo: $base is registered twice (as ${TOKEN_KEYS[i]} and as $key)" >&2
        exit 3
      fi
    done
    TOKEN_NAMES+=("$base")
    TOKEN_KEYS+=("$key")
    TOKEN_FALLBACKS+=("${line#*=}")
    found=0
    for i in "${!CAPTURED_NAMES[@]}"; do
      if [[ "${CAPTURED_NAMES[i]}" == "$base" ]]; then
        TOKEN_LITERALS+=("${CAPTURED_LITERALS[i]}")
        TOKEN_FILES+=("${CAPTURED_FILES[i]}")
        found=1
        break
      fi
    done
    if [[ $found -eq 0 ]]; then
      TOKEN_LITERALS+=("${!base:-}")
      TOKEN_FILES+=("${!partner:-}")
    fi
  done <<< "${YOLO_VALIDATED_VARS:-}"
  unset CAPTURED_NAMES CAPTURED_LITERALS CAPTURED_FILES
  end_credential_section
}

: "${YOLO_LLM_SANDBOX:?must be set}"
: "${YOLO_SANDBOX_ENTRYPOINT:?must be set}"
: "${YOLO_NIX_LD:?must be set}"
: "${YOLO_JQ:?must be set}"
: "${YOLO_CUSTOM_PROMPT:?must be set}"
: "${YOLO_TASKSET:?must be set}"

# PROFILE selects an isolated config namespace. Empty means the default
# profile: agents read their real home dirs (~/.claude, ~/.codex, ...).
# A non-empty NAME backs every agent's config with ~/.config/yolo/NAME/<agent>,
# bound onto the standard in-sandbox paths so agents need no profile-specific
# env.
PROFILE=""
COWBOY_RIDE=0
# Host-side profile management (`--list-profiles`, `--delete-profile NAME`,
# `--copy-sessions AGENT:SRC:DST`):
# runs instead of launching the sandbox. Empty means launch normally.
PROFILE_ACTION=""
DELETE_PROFILE_NAME=""
# --purge makes --delete-profile remove the profile instead of backing it up.
PURGE_PROFILE=0
# --copy-sessions AGENT:SRC:DST, validated in copy_sessions.
COPY_SESSIONS_SPEC=""
# Refuse to launch with $PWD == $HOME by default: BASE_ARGS binds $PWD
# read-write, so running from the home directory would mount the entire home
# (credentials, keys, history) into the sandbox. --unsafe-share-home overrides.
UNSAFE_SHARE_HOME=0
# Resource-limit overrides from the CLI (empty = built-in default):
#   --mem-limit=SIZE  -> KiB, 'none' removes the limit
#   --cpu-limit=N     -> hardware threads, 'none' removes the pin
# Validated into MEM_LIMIT/CPU_LIMIT after argument parsing.
MEM_LIMIT_SPEC=""
CPU_LIMIT_SPEC=""
# Launch trace, off by default: `--trace` or YOLO_TRACE=1 makes each layer echo
# its launch steps to stderr with a timestamp (llm-sandbox its `exec bwrap`
# line, the in-sandbox entrypoint its hook commands and final exec) and the
# clipboard broker announce its socket. Without it a launch prints only its
# warnings and errors before the tool's output.
TRACE=0
[[ "${YOLO_TRACE:-}" == "1" ]] && TRACE=1
# Feature suppression: --disable=TAG (repeatable, comma-separated) drops every
# configured mount, prompt fragment, and hook carrying TAG. Audio is tagged "audio"
# (on by default → `--disable=audio` mutes it); the codegraph index bootstrap is
# tagged "codegraph" (`--disable=codegraph` skips it).
# shellcheck disable=SC2034
DISABLE_TAGS=()
ENABLE_TAGS=()
# shellcheck source=/dev/null
source "$YOLO_CUSTOM_PROMPT"
ENV_ARGS=()
# Ad-hoc bind paths given on the CLI (`--ro PATH` / `--rw PATH`, repeatable).
# Unlike configured mounts, these are per-invocation;
# both funnel through the same llm-sandbox `--ro`/`--rw` handling, which binds
# each path at its own location (src == dst) and silently skips it if missing.
# They are appended last — after every built-in bind (BASE_ARGS + the
# profile-specific EXTRA_ARGS) and after the declarative EXTRA_PATH_ARGS —
# because bwrap applies mounts in argv order: the last bind covering a path wins.
# `--bind SRC,DST` / `--ro-bind SRC,DST` remap a host SRC onto a different
# sandbox DST in the same list; see add_adhoc_remap for their validation.
ADHOC_BIND_ARGS=()
# Credential borrowing: `--auth-override AGENT:PROFILE` (repeatable, one per
# agent) binds PROFILE's credentials file read-write over the launched
# profile's, so the session keeps its own state but authenticates as PROFILE.
AUTH_OVERRIDES=()

print_usage() {
  cat <<'EOF'
Usage:
  yolo [FLAGS...] <claude|codex|pi|agy|shell|cmd> [args...]
  yolo --list-profiles
  yolo --delete-profile NAME [--purge]
  yolo --copy-sessions AGENT:SRC:DST
EOF
}

print_help() {
  cat <<'EOF'
yolo — LLM tool launcher inside the llm-sandbox (bubblewrap) sandbox.

EOF
  print_usage
  cat <<'EOF'

Flags (must precede the subcommand):
      --cowboy-ride      No security isolation: preserve host filesystem,
                         PID/network visibility and environment; use bwrap for
                         profile/auth and explicit bind/env overlays. Skip
                         sandbox integrations, hooks and prompt extensions.
                         Resource limits are off unless explicitly requested.
                         Host credentials remain accessible. Bubblewrap still
                         needs mount/user namespaces; host privilege escalation
                         and supplementary-group access may differ. Linux only.
  -p, --profile NAME     Use isolated config namespace ~/.config/yolo/NAME
                         (default: agents read their real ~/.claude, ~/.codex, …)
      --auth-override AGENT:PROFILE
                         Authenticate AGENT (claude|codex|pi) with the credentials
                         of named profile PROFILE while keeping the launched
                         profile's sessions and state (repeatable, one per
                         agent). The credentials file is shared live, so token
                         refreshes are visible to PROFILE too, as long as
                         every claude using PROFILE's credentials runs under
                         yolo. For pi this is its whole auth.json (every
                         provider).
      --disable=TAG      Drop configured mounts, prompt fragments and pre-start
                         hooks carrying TAG (repeatable, comma-separated).
                         Known tags: audio, codegraph, cpu-limit, display,
                         dyngpu, gpu, mem-limit, vm.
      --enable=TAG       Turn on a feature that is off by default (repeatable,
                         comma-separated). Known tags: display (bind Wayland
                         and X11/XWayland), dyngpu (discover and bind Linux GPU
                         devices, sysfs, and NixOS graphics/Vulkan drivers),
                         codex-config (give codex a writable config.toml copy
                         with $PWD trusted, instead of the read-only HM config
                         plus a -c trust override).
                         --disable=TAG wins over --enable=TAG.
      --ro PATH          Ad-hoc read-only bind of a host PATH into the sandbox
                         at the same location (repeatable; skipped if missing).
      --rw PATH          Ad-hoc read-write bind of a host PATH (repeatable;
                         skipped if missing).
      --bind SRC,DST     Ad-hoc read-write bind of host SRC at sandbox path DST
                         (repeatable). SRC must exist (yolo refuses to launch
                         otherwise) and must not contain a comma; DST must be
                         absolute ('~' is not expanded). Missing parents of DST
                         are created inside the sandbox; if they fall under
                         another read-write bind (e.g. $PWD, ~/.claude) the
                         empty mountpoint is created on the host too, and under
                         a read-only bind the launch fails.
      --ro-bind SRC,DST  Same as --bind, read-only.
      --env KEY=VAL      Set an env var inside the sandbox (repeatable). A
                         registered token variable (NAME_TOKEN, NAME_TOKEN_FILE
                         of validatedSessionVariables) is refused: set it in
                         yolo's own environment instead. So are the launcher's
                         YOLO_SECRETS_FILE, YOLO_SANDBOX_HOOKS_FILE and
                         YOLO_SANDBOX_TRACE.
      --mem-limit=SIZE   Memory limit for this launch: KiB, or with a K/M/G/T
                         (1024-based) suffix, e.g. 8G. 'none' removes the
                         limit (default: 1/8 of host RAM).
      --cpu-limit=N      Pin this launch to N hardware threads. 'none' removes
                         the pin (default: 1/4 of hardware threads).
      --unsafe-share-home  Allow running with $PWD == $HOME (binds all of $HOME
                         read-write; refused by default).
      --trace            Print timestamped launch steps to stderr: the exec bwrap
                         line, pre-start hooks, final exec. Same as YOLO_TRACE=1.
  -h, --help             Show this help and exit.

Profile management (no subcommand; runs outside the sandbox):
      --list-profiles    Print the named profiles under ~/.config/yolo.
      --delete-profile NAME
                         Move ~/.config/yolo/NAME (credentials, sessions and
                         state of every agent) to
                         ~/.local/share/yolo/deleted-profiles/NAME-TIMESTAMP.
      --purge            With --delete-profile: remove the profile permanently
                         instead, after an interactive y/N prompt.
      --copy-sessions AGENT:SRC:DST
                         Copy AGENT's (claude|codex|pi) sessions from named
                         profile SRC into named profile DST. Sessions DST
                         already has are never replaced or removed.

Subcommands:
  claude | codex | pi | agy  Launch the named coding agent (bypass-approvals).
  shell                  Interactive shell inside the sandbox.
  cmd <program> [args…]  Run an arbitrary command inside the sandbox.

Resource limits (on by default, applied to the whole launch):
      Each launch is limited to 1/8 of host RAM (process data segment) and
      pinned to 1/4 of the host's hardware threads, so one runaway agent
      cannot OOM or saturate the host. Override per launch with
      --mem-limit=SIZE and --cpu-limit=N ('none' removes that limit), or
      drop them unconditionally with --disable=mem-limit,cpu-limit.

The current working directory ($PWD) is always bound read-write. Extra binds
and devices are also configured declaratively via the home-manager module
(smind.hm.dev.llm.yolo.*).
The sandbox clears other inherited host environment variables; use --env or
declarative session/secret variables to pass them explicitly.
EOF
}

# The command line itself is wrong (as opposed to the host state it refers to):
# say what, point at the help, exit 2.
usage_error() {
  echo "yolo: $1" >&2
  echo "Try 'yolo --help'." >&2
  exit 2
}

# `--bind SRC,DST` / `--ro-bind SRC,DST`: validate and queue an ad-hoc remap.
# Unlike --ro/--rw, a missing SRC is fatal — a remap that silently disappears
# would let the sandboxed tool fall back to (and write into) whatever else is at
# DST. SRC is canonicalized on the host; llm-sandbox splits the spec at its first
# comma, so the canonical SRC must be comma-free. DST is resolved by bwrap inside
# the sandbox, where a literal '~' is not expanded, so it must be absolute.
add_adhoc_remap() {
  local _flag="$1" _spec="$2" _src _dst _src_real
  if [[ "$_spec" != *,* ]]; then
    usage_error "$_flag expects SRC,DST (got '$_spec')"
  fi
  _src="${_spec%%,*}"
  _dst="${_spec#*,}"
  if [[ -z "$_src" || ! -e "$_src" ]]; then
    echo "Error: $_flag source '$_src' does not exist on the host" >&2; exit 1
  fi
  if [[ "$_dst" != /* ]]; then
    usage_error "$_flag destination '$_dst' must be an absolute sandbox path ('~' is not expanded)"
  fi
  _src_real="$(realpath -- "$_src")" || {
    echo "Error: $_flag cannot canonicalize source '$_src'" >&2; exit 1
  }
  if [[ "$_src_real" == *,* ]]; then
    echo "Error: $_flag source '$_src_real' contains a comma, which SRC,DST cannot express" >&2; exit 1
  fi
  ADHOC_BIND_ARGS+=("$_flag" "$_src_real,$_dst")
}

# With tokens registered, an argument may carry one (it is refused below):
# the flags are parsed untraced.
[[ ${#CAPTURED_NAMES[@]} -eq 0 ]] || credential_section
while [[ $# -gt 0 ]]; do
  case "$1" in
    --profile|-p)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "$1 requires a profile name"
      fi
      PROFILE="$2"; shift 2 ;;
    --cowboy-ride) COWBOY_RIDE=1; shift ;;
    --list-profiles) PROFILE_ACTION="list"; shift ;;
    --delete-profile)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "$1 requires a profile name"
      fi
      PROFILE_ACTION="delete"; DELETE_PROFILE_NAME="$2"; shift 2 ;;
    --purge) PURGE_PROFILE=1; shift ;;
    --copy-sessions)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "$1 requires AGENT:SRC:DST"
      fi
      PROFILE_ACTION="copy-sessions"; COPY_SESSIONS_SPEC="$2"; shift 2 ;;
    --auth-override)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "$1 requires AGENT:PROFILE"
      fi
      AUTH_OVERRIDES+=("$2"); shift 2 ;;
    --disable=*)
      IFS=',' read -ra _dtags <<< "${1#*=}"
      DISABLE_TAGS+=("${_dtags[@]}")
      shift ;;
    --enable=*)
      IFS=',' read -ra _etags <<< "${1#*=}"
      ENABLE_TAGS+=("${_etags[@]}")
      shift ;;
    --ro)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "$1 requires a path"
      fi
      ADHOC_BIND_ARGS+=(--ro "$2"); shift 2 ;;
    --rw)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "$1 requires a path"
      fi
      ADHOC_BIND_ARGS+=(--rw "$2"); shift 2 ;;
    --bind|--ro-bind)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "$1 requires SRC,DST"
      fi
      add_adhoc_remap "$1" "$2"; shift 2 ;;
    --mem-limit=*) MEM_LIMIT_SPEC="${1#*=}"; shift ;;
    --mem-limit)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "--mem-limit requires SIZE or 'none'"
      fi
      MEM_LIMIT_SPEC="$2"; shift 2 ;;
    --cpu-limit=*) CPU_LIMIT_SPEC="${1#*=}"; shift ;;
    --cpu-limit)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "--cpu-limit requires N or 'none'"
      fi
      CPU_LIMIT_SPEC="$2"; shift 2 ;;
    --unsafe-share-home) UNSAFE_SHARE_HOME=1; shift ;;
    --trace) TRACE=1; shift ;;
    --env)
      if [[ $# -lt 2 || -z "$2" ]]; then
        usage_error "$1 requires KEY=VAL"
      fi
      case "${2%%=*}" in
        YOLO_SECRETS_FILE|YOLO_SANDBOX_HOOKS_FILE|YOLO_SANDBOX_TRACE)
          usage_error "--env cannot set ${2%%=*}: the launcher hands it to the sandbox itself" ;;
      esac
      ENV_ARGS+=(--env "$2"); shift 2 ;;
    -h|--help) print_help; exit 0 ;;
    -*) usage_error "unknown flag '$1'" ;;
    *) break ;;
  esac
done
[[ ${#CAPTURED_NAMES[@]} -eq 0 ]] || end_credential_section

# True if TAG is in the --disable set.
is_disabled() {
  local _t
  for _t in "${DISABLE_TAGS[@]}"; do
    [[ "$_t" == "$1" ]] && return 0
  done
  return 1
}

# True if TAG is in the --enable set.
is_enabled() {
  local _t
  for _t in "${ENABLE_TAGS[@]}"; do
    [[ "$_t" == "$1" ]] && return 0
  done
  return 1
}

# Gate for a built-in feature: `tag_active TAG on|off` with TAG's default state.
# --disable=TAG always wins; --enable=TAG only matters for a default-off feature.
tag_active() {
  is_disabled "$1" && return 1
  [[ "$2" == "on" ]] && return 0
  is_enabled "$1"
}

# Guard against path traversal / nesting: a profile name maps directly into a
# filesystem path under ~/.config/yolo, so restrict it to a safe charset.
valid_profile_name() {
  [[ "$1" =~ ^[A-Za-z0-9._-]+$ && "$1" != "." && "$1" != ".." ]]
}
if [[ -n "$PROFILE" ]] && ! valid_profile_name "$PROFILE"; then
  usage_error "invalid profile name '$PROFILE' (allowed: letters, digits, '.', '_', '-'; not '.' or '..')"
fi

# Validate the resource-limit specs into MEM_LIMIT (KiB) / CPU_LIMIT (thread
# count): SIZE is KiB or a K/M/G/T (1024-based) suffix, N is a positive
# hardware-thread count, and 'none' removes that limit. Empty stays empty:
# the built-in default (1/8 of host RAM, 1/4 of hardware threads) applies.
MEM_LIMIT=""
CPU_LIMIT=""
if [[ $COWBOY_RIDE -eq 1 ]]; then
  MEM_LIMIT="none"
  CPU_LIMIT="none"
fi

parse_mem_limit() {
  local _spec="$1" _n _mult=1
  if [[ "$_spec" == "none" ]]; then MEM_LIMIT="none"; return; fi
  if [[ "$_spec" =~ ^([0-9]+)([KkMmGgTt])?$ ]]; then
    _n="${BASH_REMATCH[1]}"
    if (( 10#$_n == 0 )); then
      usage_error "--mem-limit=0 would fail every allocation; use 'none' to remove the limit"
    fi
    case "${BASH_REMATCH[2]}" in
      M|m) _mult=1024 ;;
      G|g) _mult=$((1024 * 1024)) ;;
      T|t) _mult=$((1024 * 1024 * 1024)) ;;
    esac
    MEM_LIMIT=$((10#$_n * _mult))
    return
  fi
  usage_error "--mem-limit expects SIZE (KiB, or a K/M/G/T suffix, e.g. 8G) or 'none' (got '$_spec')"
}

parse_cpu_limit() {
  local _spec="$1"
  if [[ "$_spec" == "none" ]]; then CPU_LIMIT="none"; return; fi
  if [[ "$_spec" =~ ^[1-9][0-9]*$ ]]; then CPU_LIMIT="$_spec"; return; fi
  usage_error "--cpu-limit expects a positive hardware-thread count or 'none' (got '$_spec')"
}

[[ -n "$MEM_LIMIT_SPEC" ]] && parse_mem_limit "$MEM_LIMIT_SPEC"
[[ -n "$CPU_LIMIT_SPEC" ]] && parse_cpu_limit "$CPU_LIMIT_SPEC"

# Named profiles live as directories under this root (see profile_dir below).
PROFILES_ROOT="${HOME}/.config/yolo"
# Deleted profiles are kept outside PROFILES_ROOT so that nothing enumerating
# profiles (--list-profiles, tokemon, the Seatbelt policy) still sees them.
PROFILE_BACKUP_ROOT="${HOME}/.local/share/yolo/deleted-profiles"

list_profiles() {
  local _dir
  for _dir in "$PROFILES_ROOT"/*/; do
    [[ -d "$_dir" ]] || continue
    _dir="${_dir%/}"
    printf '%s\n' "${_dir##*/}"
  done
}

delete_profile() {
  local _name="$1" _dir _backup _reply
  if ! valid_profile_name "$_name"; then
    usage_error "invalid profile name '$_name' (allowed: letters, digits, '.', '_', '-'; not '.' or '..')"
  fi
  _dir="$PROFILES_ROOT/$_name"
  if [[ ! -d "$_dir" ]]; then
    echo "Error: profile '$_name' does not exist ($_dir)" >&2
    exit 1
  fi
  if [[ $PURGE_PROFILE -ne 1 ]]; then
    _backup="$PROFILE_BACKUP_ROOT/$_name-$(date +%Y%m%d-%H%M%S)"
    if [[ -e "$_backup" ]]; then
      echo "Error: backup path $_backup already exists; retry in a second" >&2
      exit 1
    fi
    mkdir -p "$PROFILE_BACKUP_ROOT"
    chmod 700 "$PROFILE_BACKUP_ROOT"
    mv -- "$_dir" "$_backup"
    echo "Moved profile '$_name' to $_backup"
    return 0
  fi
  printf "Permanently delete profile '%s' at %s, including every agent's credentials and sessions? [y/N] " "$_name" "$_dir" >&2
  read -r _reply || _reply=""
  if [[ "$_reply" != "y" && "$_reply" != "yes" ]]; then
    echo "Aborted; profile '$_name' kept." >&2
    exit 1
  fi
  rm -rf -- "$_dir"
  echo "Permanently deleted profile '$_name'."
}

# An agent's home inside a named profile, mirroring the add_*_binds layout.
agent_home() {
  case "$2" in
    claude|codex) printf '%s/%s/%s/home' "$PROFILES_ROOT" "$1" "$2" ;;
    pi) printf '%s/%s/pi/home/agent' "$PROFILES_ROOT" "$1" ;;
  esac
}

# Session storage per agent, relative to that agent's home in a profile:
#   claude: projects/<cwd-slug>/<id>.jsonl (+ <id>/ subagent transcripts; the
#           per-project memory/ dir is project state, not a session) and
#           file-history/<id>/ rewind checkpoints;
#   codex:  sessions/ and archived_sessions/ rollouts;
#   pi:     sessions/--<cwd>--/*.jsonl under the agent dir.
session_roots() {
  case "$1" in
    claude) printf '%s\n' projects file-history ;;
    codex) printf '%s\n' sessions archived_sessions ;;
    pi) printf '%s\n' sessions ;;
  esac
}

SESSIONS_COPIED=0
SESSIONS_KEPT=0

# Copies every file under SRC_ROOT to the same relative path under DST_ROOT,
# never replacing a file DST_ROOT already has.
copy_session_tree() {
  local _src_root="$1" _dst_root="$2" _file _rel
  while IFS= read -r -d '' _file; do
    _rel="${_file#"$_src_root"/}"
    if [[ -e "$_dst_root/$_rel" ]]; then
      SESSIONS_KEPT=$((SESSIONS_KEPT + 1))
      continue
    fi
    mkdir -p "$(dirname "$_dst_root/$_rel")"
    cp -p -- "$_file" "$_dst_root/$_rel"
    SESSIONS_COPIED=$((SESSIONS_COPIED + 1))
  done < <(find "$_src_root" -path "$_src_root/*/memory" -prune -o -type f -print0)
}

# Codex lists sessions from its state DB, which a completed backfill never
# re-scans for rollouts added behind its watermark; re-arm the backfill so the
# next launch indexes the copied rollouts (existing rows are upserted, not lost).
rearm_codex_backfill() {
  local _home="$1" _db
  : "${YOLO_SQLITE:?must be set to copy codex sessions}"
  for _db in "$_home"/state_*.sqlite; do
    [[ -f "$_db" ]] || continue
    if ! "$YOLO_SQLITE" -cmd '.timeout 5000' "$_db" \
        "UPDATE backfill_state SET status = 'pending', last_watermark = NULL WHERE id = 1;"; then
      echo "Error: could not re-arm the codex session index in $_db; copied sessions stay unlisted until it is re-armed" >&2
      exit 1
    fi
  done
}

copy_sessions() {
  local _spec="$1" _agent _src _dst _extra _name _root _src_home _dst_home _found=0
  IFS=: read -r _agent _src _dst _extra <<< "$_spec"
  case "$_agent" in
    claude|codex|pi) ;;
    *) usage_error "--copy-sessions expects AGENT:SRC:DST with AGENT one of claude, codex, pi (got '$_spec')" ;;
  esac
  if [[ -z "$_dst" || -n "$_extra" ]]; then
    usage_error "--copy-sessions expects AGENT:SRC:DST (got '$_spec')"
  fi
  for _name in "$_src" "$_dst"; do
    if ! valid_profile_name "$_name"; then
      usage_error "invalid profile name '$_name' in --copy-sessions $_spec"
    fi
    if [[ ! -d "$PROFILES_ROOT/$_name" ]]; then
      echo "Error: profile '$_name' does not exist ($PROFILES_ROOT/$_name)" >&2
      exit 1
    fi
  done
  if [[ "$_src" == "$_dst" ]]; then
    usage_error "--copy-sessions $_spec copies a profile onto itself"
  fi
  _src_home="$(agent_home "$_src" "$_agent")"
  _dst_home="$(agent_home "$_dst" "$_agent")"
  while IFS= read -r _root; do
    [[ -d "$_src_home/$_root" ]] || continue
    _found=1
    copy_session_tree "$_src_home/$_root" "$_dst_home/$_root"
  done < <(session_roots "$_agent")
  if [[ $_found -ne 1 ]]; then
    echo "Error: profile '$_src' has no $_agent sessions under $_src_home" >&2
    exit 1
  fi
  if [[ "$_agent" == "codex" && $SESSIONS_COPIED -gt 0 ]]; then
    rearm_codex_backfill "$_dst_home"
  fi
  echo "$_agent sessions '$_src' -> '$_dst': copied $SESSIONS_COPIED file(s), kept $SESSIONS_KEPT already in '$_dst'"
}

# Profile management touches only ~/.config/yolo on the host, so it runs before
# the $HOME guard and never reaches the sandbox.
if [[ $PURGE_PROFILE -eq 1 && "$PROFILE_ACTION" != "delete" ]]; then
  usage_error "--purge only applies to --delete-profile"
fi
if [[ -n "$PROFILE_ACTION" ]]; then
  if [[ $# -gt 0 ]]; then
    usage_error "--list-profiles/--delete-profile/--copy-sessions take no subcommand (got '$1')"
  fi
  case "$PROFILE_ACTION" in
    list) list_profiles ;;
    delete) delete_profile "$DELETE_PROFILE_NAME" ;;
    copy-sessions) copy_sessions "$COPY_SESSIONS_SPEC" ;;
  esac
  exit 0
fi

# The subcommand is checked here, ahead of the $HOME guard, the resource limits
# and every launch side effect (clipboard broker, profile and state
# directories), so a mistyped command changes nothing on the host.
if [[ $# -eq 0 ]]; then
  print_usage >&2
  echo "Try 'yolo --help'." >&2
  exit 2
fi
case "$1" in
  claude|codex|pi|agy|shell) ;;
  cmd)
    if [[ $# -lt 2 ]]; then
      usage_error "cmd requires a program to run"
    fi
    ;;
  *) usage_error "unknown command '$1' (expected claude, codex, pi, agy, shell or cmd)" ;;
esac

# A declared profile (YOLO_PROFILE_CONFIG_JSON, keyed by profile name; the
# empty name is the launch without --profile) carries its complete settings:
# the profile-wide ones with its own entries layered on top. Replace the
# profile-wide inputs with the selected profile's; an undeclared name keeps
# them.
select_profile_config() {
  credential_section
  local +x selected missing
  if [[ -n "${YOLO_PROFILE_CONFIG_JSON:-}" ]]; then
    selected="$("$YOLO_JQ" -c --arg profile "$PROFILE" '.[$profile] // empty' <<< "$YOLO_PROFILE_CONFIG_JSON")" || exit 1
    if [[ -n "$selected" ]]; then
      missing="$("$YOLO_JQ" -r '["mounts", "prompts", "secretVars", "validatedVars", "sessionVars"] - keys | join(", ")' <<< "$selected")" || exit 1
      if [[ -n "$missing" ]]; then
        echo "yolo: the configuration of profile '$PROFILE' lacks: $missing" >&2
        exit 1
      fi
      YOLO_MOUNTS_JSON="$("$YOLO_JQ" -c '.mounts' <<< "$selected")" || exit 1
      YOLO_PROMPT_JSON="$("$YOLO_JQ" -c '.prompts' <<< "$selected")" || exit 1
      YOLO_SECRET_VARS="$("$YOLO_JQ" -r '.secretVars | to_entries[] | "\(.key)=\(.value)"' <<< "$selected")" || exit 1
      YOLO_VALIDATED_VARS="$("$YOLO_JQ" -r '.validatedVars[]' <<< "$selected")" || exit 1
      YOLO_SESSION_VARS="$("$YOLO_JQ" -r '.sessionVars | to_entries[] | "\(.key)=\(.value)"' <<< "$selected")" || exit 1
    fi
  fi
  end_credential_section
}
select_profile_config
unset YOLO_PROFILE_CONFIG_JSON
select_registered_tokens

# Registered runtime tokens captured at the start: their sources are checked
# here, early and in every mode (--cowboy-ride included); the token files are
# read after the host pre-start hooks (one may create them), just before the
# credentials are composed. A registered name and its _FILE partner reach the
# sandbox only this way: --env, sessionVariables (YOLO_SESSION_VARS) and
# secretSessionVariables (YOLO_SECRET_VARS) cannot set them.
TOKEN_SANDBOX_VARS=()
TOKEN_VALUES=()
TOKEN_COPY_DIR=""
# The configured (or runtime) path of each file-mode token, kept as NAME_FILE.
TOKEN_PATHS=()
check_registered_token_sources() {
  credential_section
  local +x i j name channel line
  for i in "${!TOKEN_NAMES[@]}"; do
    for name in "${TOKEN_NAMES[i]}" "${TOKEN_NAMES[i]}_FILE"; do
      for ((j = 1; j < ${#ENV_ARGS[@]}; j += 2)); do
        if [[ "${ENV_ARGS[j]%%=*}" == "$name" ]]; then
          usage_error "--env cannot set the registered token variable $name; set ${TOKEN_NAMES[i]} or ${TOKEN_NAMES[i]}_FILE in yolo's environment instead"
        fi
      done
      for channel in YOLO_SESSION_VARS YOLO_SECRET_VARS; do
        while IFS= read -r line; do
          if [[ "${line%%=*}" == "$name" ]]; then
            echo "yolo: $name is a registered token variable; $channel cannot set it" >&2
            exit 3
          fi
        done <<< "${!channel:-}"
      done
    done
  done
  end_credential_section
}
check_registered_token_sources

# Each registration's resolver, the runtime-token helper, receives only that
# registration's own sources. Results wait in arrays: the exact bytes of a
# token file for a file-mode key (staged as a private copy), the token for a
# literal-mode key. Called inside the composition's credential section.
resolve_registered_tokens() {
  local +x i helper selected
  helper="${YOLO_RUNTIME_TOKEN_HELPER:-$(dirname "${BASH_SOURCE[0]}")/../../lib/runtime-token.sh}"
  for i in "${!TOKEN_NAMES[@]}"; do
    # The sentinel keeps a final newline of the token file.
    if ! TOKEN_VALUES[i]="$(
      (
        if [[ -n "${TOKEN_LITERALS[i]}" ]]; then export "${TOKEN_NAMES[i]}=${TOKEN_LITERALS[i]}"; fi
        if [[ -n "${TOKEN_FILES[i]}" ]]; then export "${TOKEN_NAMES[i]}_FILE=${TOKEN_FILES[i]}"; fi
        exec bash "$helper" "${TOKEN_NAMES[i]}" "${TOKEN_FALLBACKS[i]}"
      ) && printf x
    )"; then
      exit 3
    fi
    TOKEN_VALUES[i]="${TOKEN_VALUES[i]%x}"
    if [[ "${TOKEN_KEYS[i]}" == *_TOKEN_FILE && -z "${TOKEN_LITERALS[i]}" ]]; then
      selected="${TOKEN_FILES[i]:-${TOKEN_FALLBACKS[i]}}"
      if [[ "$selected" != /* || "$selected" == *$'\n'* ]]; then
        echo "yolo: ${TOKEN_KEYS[i]}: runtime token file path must be absolute and single-line" >&2
        exit 3
      fi
      TOKEN_SANDBOX_VARS[i]="${TOKEN_KEYS[i]}"
      TOKEN_PATHS[i]="$selected"
    else
      TOKEN_SANDBOX_VARS[i]="${TOKEN_NAMES[i]}"
      TOKEN_VALUES[i]="${TOKEN_VALUES[i]%$'\n'}"
    fi
  done
  unset TOKEN_LITERALS TOKEN_FILES
}

# Fail-safe: refuse to run with the working directory equal to $HOME. BASE_ARGS
# binds $PWD read-write into the sandbox, so launching from the home directory
# would mount the entire home — every credential, SSH/agenix key, and shell
# history — read-write, defeating the per-tool config isolation this wrapper
# exists to provide. Compare canonical paths so symlinked or trailing-slash
# forms still match. --unsafe-share-home opts out.
_pwd_real="$(readlink -f -- "${PWD}" 2>/dev/null || printf '%s' "${PWD}")"
_home_real="$(readlink -f -- "${HOME}" 2>/dev/null || printf '%s' "${HOME}")"
if [[ "$_pwd_real" == "$_home_real" && $UNSAFE_SHARE_HOME -ne 1 && $COWBOY_RIDE -ne 1 ]]; then
  echo "Error: refusing to run yolo from \$HOME ($_home_real)." >&2
  echo "       \$PWD is bound read-write into the sandbox, so this would expose your" >&2
  echo "       entire home directory (credentials, keys, history) and defeat profile" >&2
  echo "       isolation. cd into a project subdirectory, or pass --unsafe-share-home" >&2
  echo "       to override." >&2
  exit 1
fi

# Host resource limits for one launch. A runaway agent must not OOM or
# saturate the host: memory is capped at 1/8 of host RAM (RLIMIT_DATA, set
# soft+hard so the sandboxed tree cannot raise it back) and the process tree
# is pinned to 1/4 of the host's hardware threads (the first quarter of the
# currently allowed CPU list). Both cover everything the invocation runs —
# pre-start hooks, the clipboard broker, and the whole sandboxed tree —
# because rlimits and the affinity mask are inherited across exec and into
# bubblewrap's namespaces.
#
# RLIMIT_DATA (brk + private anonymous mmap) rather than RLIMIT_AS: address
# space a runtime reserves but never touches (V8's heap cage) counts against
# AS and would false-kill agents on small hosts; DATA tracks committed
# private memory. The CPU pin is sched_setaffinity: a process can widen its
# own mask again, so it is politeness rather than a hard boundary (unlike the
# memory rlimit). If the current affinity mask already holds fewer CPUs than
# the quota (a nested launch), the mask is left at the allowed list.
#
# `--mem-limit=SIZE` / `--cpu-limit=N` override the defaults for one launch
# ('none' removes that limit); `--disable=mem-limit` / `--disable=cpu-limit`
# drop the respective limit unconditionally.
if tag_active mem-limit on && [[ "$MEM_LIMIT" != "none" ]]; then
  _mem_limit_kib="$MEM_LIMIT"
  if [[ -z "$_mem_limit_kib" ]]; then
    _mem_total_kib="$(awk '/^MemTotal:/ { print $2 }' /proc/meminfo)"
    if [[ ! "$_mem_total_kib" =~ ^[0-9]+$ ]]; then
      echo "Error: cannot read MemTotal from /proc/meminfo" >&2
      exit 1
    fi
    _mem_limit_kib="$((_mem_total_kib / 8))"
  fi
  ulimit -d "$_mem_limit_kib" || {
    echo "Error: cannot set the process data-segment limit" >&2
    exit 1
  }
fi
if tag_active cpu-limit on && [[ "$CPU_LIMIT" != "none" ]]; then
  _cpu_quota="$CPU_LIMIT"
  if [[ -z "$_cpu_quota" ]]; then
    _cpu_quota=$(( $(nproc --all) / 4 ))
    (( _cpu_quota < 1 )) && _cpu_quota=1
  fi
  _cpus_allowed="$(awk '/^Cpus_allowed_list:/ { print $2 }' /proc/self/status)"
  _cpu_pick=()
  IFS=',' read -ra _cpu_ranges <<< "$_cpus_allowed"
  for _cpu_range in "${_cpu_ranges[@]}"; do
    if [[ "$_cpu_range" == *-* ]]; then
      _cpu_lo="${_cpu_range%-*}"
      _cpu_hi="${_cpu_range#*-}"
      for (( _cpu = _cpu_lo; _cpu <= _cpu_hi && ${#_cpu_pick[@]} < _cpu_quota; _cpu++ )); do
        _cpu_pick+=("$_cpu")
      done
    else
      _cpu_pick+=("$_cpu_range")
    fi
    (( ${#_cpu_pick[@]} >= _cpu_quota )) && break
  done
  if [[ ${#_cpu_pick[@]} -eq 0 ]]; then
    echo "Error: cannot parse Cpus_allowed_list from /proc/self/status" >&2
    exit 1
  fi
  if [[ ${#_cpu_pick[@]} -lt _cpu_quota ]]; then
    echo "warning: CPU quota $_cpu_quota exceeds the ${#_cpu_pick[@]} allowed CPUs; pinning to all of them" >&2
  fi
  _cpu_csv="$(IFS=,; printf '%s' "${_cpu_pick[*]}")"
  "$YOLO_TASKSET" -pc "$_cpu_csv" $$ >/dev/null || {
    echo "Error: cannot pin CPU affinity to $_cpu_csv" >&2
    exit 1
  }
fi

# Host-side backing directory for an agent within the active named profile.
profile_dir() { printf '%s/%s/%s' "${PROFILES_ROOT}" "${PROFILE}" "$1"; }

# Credentials file of each agent, relative to its home dir (~/.claude, ~/.codex,
# ~/.pi in the sandbox; <profile>/<agent>/home on the host). Every agent
# rewrites it in place when the target is a mount point (codex and pi always
# truncate+write; claude falls back from rename to in-place on EBUSY), so a file
# bind stays live. Where the file is not a mount point, claude renames a new
# file over it, which detaches every file bind of the old one; so a named
# profile's own claude sessions bind it too (add_claude_binds), and only a
# claude run outside yolo on the profile directory can still detach them.
# pi's auth.json holds all of its providers at once, and its proper-lockfile
# lock (auth.json.lock, a sibling dir) stays per profile.
agent_credentials_file() {
  case "$1" in
    claude) printf '.credentials.json' ;;
    codex) printf 'auth.json' ;;
    pi) printf 'agent/auth.json' ;;
    *) return 1 ;;
  esac
}

# Validated --auth-override binds, appended after every agent home bind.
# AUTH_PLACEHOLDERS lists launched-profile credential paths that do not exist
# yet: bwrap creates an empty mount-point file there, removed again on exit.
AUTH_BIND_ARGS=()
AUTH_PLACEHOLDERS=()
_auth_agents_seen=" "
for _override in "${AUTH_OVERRIDES[@]}"; do
  _agent="${_override%%:*}"
  _src_profile="${_override#*:}"
  if [[ "$_override" != *:* ]] || ! _cred_file="$(agent_credentials_file "$_agent")"; then
    usage_error "--auth-override expects AGENT:PROFILE with AGENT one of claude, codex, pi (got '$_override')"
  fi
  if ! valid_profile_name "$_src_profile"; then
    usage_error "invalid profile name '$_src_profile' in --auth-override $_override"
  fi
  if [[ "$_src_profile" == "$PROFILE" ]]; then
    usage_error "--auth-override $_override names the launched profile itself"
  fi
  if [[ "$_auth_agents_seen" == *" $_agent "* ]]; then
    usage_error "more than one --auth-override for $_agent"
  fi
  _auth_agents_seen+="$_agent "
  _src="${PROFILES_ROOT}/${_src_profile}/${_agent}/home/${_cred_file}"
  if [[ ! -f "$_src" || ! -s "$_src" ]]; then
    echo "Error: profile '$_src_profile' has no $_agent credentials at $_src (log in there first: yolo --profile $_src_profile $_agent)" >&2
    exit 1
  fi
  if [[ -n "$PROFILE" ]]; then
    _dst_host="$(profile_dir "$_agent")/home/${_cred_file}"
  else
    _dst_host="${HOME}/.${_agent}/${_cred_file}"
  fi
  [[ -e "$_dst_host" ]] || AUTH_PLACEHOLDERS+=("$_dst_host")
  AUTH_BIND_ARGS+=(--bind "$_src,${HOME}/.${_agent}/${_cred_file}")
done

# A profile's writable home is bound onto the agent's real home dir, then the
# HM-managed assets (settings.json, CLAUDE.md, skills, ...) are re-shared
# read-only on top via --ro-bind. bwrap creates each --ro-bind destination by
# following whatever entry already exists at that path. Earlier yolo revisions
# left absolute-store symlinks at those paths in the profile home; pointing
# into a home-manager generation that later gets garbage-collected, they dangle
# and bwrap aborts the whole launch with
#   Can't create file at <dest>: No such file or directory
# Drop any leftover symlink at the re-shared leaves so bwrap creates fresh
# mountpoints. An agent's genuine writable state at these exact leaves is never
# a symlink, so this only clears stale re-share artifacts.
clear_reshare_leftovers() {
  local base="$1"; shift
  local leaf
  for leaf in "$@"; do
    [[ -L "$base/$leaf" ]] && rm -f "$base/$leaf"
  done
}

SUBCMD="$1"; shift
CMD_ARGS=("$@")

# Host-side resources removed on exit (composed credential and hook files, the
# token copies, the SSH config overlays, the clipboard broker,
# --auth-override placeholders). When credential files will be written, the
# cleanup is installed here, before the first of them exists, and fatal
# signals exit through it (an untrapped TERM/HUP/INT would skip the EXIT trap).
STAGING_DIR=""
SECRET_TMPFILE=""
SANDBOX_HOOKS_TMPFILE=""
SSH_CONFIG_TMPFILE=""
SSH_CONFIG_DROPINS=""
CLIP_BROKER_PID=""
CLIP_PROXY_DIR=""
_yolo_cleanup() {
  rm -f "$SANDBOX_HOOKS_TMPFILE" "$SSH_CONFIG_TMPFILE"
  [[ -n "$SSH_CONFIG_DROPINS" ]] && rm -rf -- "$SSH_CONFIG_DROPINS"
  [[ -n "$STAGING_DIR" ]] && rm -rf -- "$STAGING_DIR"
  local _placeholder
  for _placeholder in "${AUTH_PLACEHOLDERS[@]}"; do
    [[ -f "$_placeholder" && ! -s "$_placeholder" ]] && rm -f "$_placeholder"
  done
  if [[ -n "${CLIP_BROKER_PID:-}" ]]; then
    kill "$CLIP_BROKER_PID" 2>/dev/null || true
    wait "$CLIP_BROKER_PID" 2>/dev/null || true
    CLIP_BROKER_PID=""
  fi
  if [[ -n "${CLIP_PROXY_DIR:-}" ]]; then
    rm -rf "$CLIP_PROXY_DIR"
    CLIP_PROXY_DIR=""
  fi
}
if [[ -n "${YOLO_SECRET_VARS:-}" || ${#TOKEN_NAMES[@]} -gt 0 ]]; then
  trap '_yolo_cleanup' EXIT
  trap 'exit 143' TERM
  trap 'exit 130' INT
  trap 'exit 129' HUP
fi

ANNOUNCE_MOUNTS=0
if [[ $COWBOY_RIDE -eq 1 ]]; then
  echo 'warning: yolo --cowboy-ride provides no security isolation; host files and credentials are accessible.' >&2
  BASE_ARGS=(--cowboy-ride)
  # Inherited agent-home overrides must not bypass the selected mount overlays.
  for _agent in claude codex pi; do
    if [[ -n "$PROFILE" || "$_auth_agents_seen" == *" $_agent "* ]]; then
      case "$_agent" in
        claude) BASE_ARGS+=(--env "CLAUDE_CONFIG_DIR=$HOME/.claude") ;;
        codex) BASE_ARGS+=(--env "CODEX_HOME=$HOME/.codex") ;;
        pi) BASE_ARGS+=(--env "PI_CODING_AGENT_DIR=$HOME/.pi/agent") ;;
      esac
    fi
  done
  BASE_ARGS+=("${ENV_ARGS[@]}")
  EXTRA_PATH_ARGS=()
  SECRET_TMPFILE=""
  SANDBOX_HOOKS_TMPFILE=""
  SSH_CONFIG_TMPFILE=""
  CLIP_BROKER_PID=""
else
# Container socket forwarding (triggered by YOLO_PODMAN_SOCKET_PATH)
SOCKET_ARGS=()
if [[ -n "${YOLO_PODMAN_SOCKET_PATH:-}" && -n "${YOLO_PODMAN_SOCKET_URI:-}" ]]; then
  if [[ -S "$YOLO_PODMAN_SOCKET_PATH" ]]; then
    SOCKET_ARGS+=(--rw "$YOLO_PODMAN_SOCKET_PATH")
    SOCKET_ARGS+=(--env "DOCKER_HOST=$YOLO_PODMAN_SOCKET_URI")
    SOCKET_ARGS+=(--env "CONTAINER_HOST=$YOLO_PODMAN_SOCKET_URI")
  else
    echo "warning: podsvc-llm Podman socket not available, skipping bind: $YOLO_PODMAN_SOCKET_PATH" >&2
  fi
fi

# Clipboard bridge (defects:D262). NEVER bind the host tmux socket directory
# into the sandbox: tmux authenticates by socket access alone and exposes
# run-shell / new-window / etc., which the host tmux daemon would execute
# outside bubblewrap (confused deputy → sandbox escape).
#
# Instead, when $TMUX points at a live host socket, start a per-launch broker
# on the HOST for fixed `tmux load-buffer` / `tmux save-buffer` invocations
# and, when opted in, a fixed window query pinned to the originating pane.
# Only the broker's dedicated socket directory is bound into the sandbox, and
# a PATH-prepending `tmux` shim accepts only the broker's fixed invocations.
# The sandbox TMUX coordinate is rewritten
# to the broker socket with fixed non-host fields, and the llm-sandbox layer
# confines every bind that would otherwise expose the inherited socket
# (YOLO_CONFINE_TMUX_SOCKET, tasks:T1793).
TMUX_BIND_ARGS=()
CLIP_PROXY_DIR=""
CLIP_BROKER_PID=""
CLIP_SHIM_DIR=""
SANDBOX_TMUX=""
SANDBOX_CLIP_SOCK=""
SANDBOX_TMUX_COMMAND=""
SANDBOX_TMUX_PANE=""
if [[ -n "${TMUX:-}" ]]; then
  _tmux_sock="${TMUX%%,*}"
  if [[ -S "$_tmux_sock" ]]; then
    # The inherited socket never crosses the boundary: llm-sandbox masks or
    # omits every bind that would expose it, by path or by object identity
    # (argv, not env — the YOLO_* env is scrubbed before the sandbox exec).
    TMUX_BIND_ARGS+=(--confine-socket "$_tmux_sock")
    if [[ -n "${YOLO_CLIPBOARD_PROXY:-}" ]]; then
      _clip_root="${XDG_RUNTIME_DIR:-/tmp}"
      CLIP_PROXY_DIR="$(mktemp -d "${_clip_root}/yolo-clip.XXXXXX")"
      # Restrict the directory to the launching user before the socket appears.
      chmod 700 "$CLIP_PROXY_DIR"
      _clip_sock="${CLIP_PROXY_DIR}/sock"
      _tmux_bin="${YOLO_TMUX:-tmux}"
      # The broker announces its socket only under the launch trace.
      _clip_trace_args=()
      [[ $TRACE -eq 1 ]] && _clip_trace_args=(--trace)
      _clip_query_args=()
      _tmux_fields="${TMUX#*,}"
      _tmux_server_pid="${_tmux_fields%%,*}"
      _max_tmux_server_pid=2147483647
      if [[ "${YOLO_ALLOW_TMUX_WINDOW_QUERY:-0}" == 1 && "${TMUX_PANE:-}" =~ ^%[0-9]+$ &&
            "$_tmux_fields" == *,* && "$_tmux_server_pid" =~ ^[123456789][0123456789]{0,9}$ &&
            "$_tmux_server_pid" -le "$_max_tmux_server_pid" &&
            "${YOLO_CLIPBOARD_SHIM_DIR:-}" == /* && -x "$YOLO_CLIPBOARD_SHIM_DIR/tmux" ]]; then
        _clip_query_args=(--tmux-pane "$TMUX_PANE" --tmux-server-pid "$_tmux_server_pid")
      fi
      "${YOLO_CLIPBOARD_PROXY}" broker \
        --listen "$_clip_sock" \
        --tmux-socket "$_tmux_sock" \
        --tmux "$_tmux_bin" "${_clip_trace_args[@]}" "${_clip_query_args[@]}" &
      CLIP_BROKER_PID=$!
      # Readiness requires BOTH a live child and a successful connection to
      # the freshly created socket (a connect+close probe speaking no
      # protocol): a stale socket file or an exited child both fail closed.
      _clip_ready=0
      _clip_state="stale-socket"
      _clip_wait=0
      while [[ $_clip_wait -lt 100 ]]; do
        if ! kill -0 "$CLIP_BROKER_PID" 2>/dev/null; then
          _clip_state="exited-child"
          break
        fi
        if [[ -S "$_clip_sock" ]] && YOLO_CLIPBOARD_SOCK="$_clip_sock" "${YOLO_CLIPBOARD_PROXY}" client probe 2>/dev/null; then
          _clip_ready=1
          break
        fi
        sleep 0.05
        _clip_wait=$((_clip_wait + 1))
      done
      if [[ $_clip_ready -eq 1 ]]; then
        CLIP_SHIM_DIR="${YOLO_CLIPBOARD_SHIM_DIR:-}"
        TMUX_BIND_ARGS+=(--rw "$CLIP_PROXY_DIR")
        SANDBOX_CLIP_SOCK="$_clip_sock"
        # The sandbox TMUX coordinate names ONLY the broker socket with fixed
        # non-host fields: clipboard detection stays active while neither the
        # raw host socket path nor the host server PID crosses the boundary.
        SANDBOX_TMUX="$_clip_sock,0,0"
        if [[ ${#_clip_query_args[@]} -ne 0 ]]; then
          SANDBOX_TMUX_COMMAND="$CLIP_SHIM_DIR/tmux"
          SANDBOX_TMUX_PANE="${_clip_query_args[1]}"
        fi
      else
        if [[ -n "$CLIP_BROKER_PID" ]]; then
          kill "$CLIP_BROKER_PID" 2>/dev/null || true
          wait "$CLIP_BROKER_PID" 2>/dev/null || true
          CLIP_BROKER_PID=""
        fi
        rm -rf "$CLIP_PROXY_DIR"
        CLIP_PROXY_DIR=""
        if [[ "$_clip_state" == "exited-child" ]]; then
          echo "warning: yolo clipboard broker exited before becoming ready; clipboard disabled" >&2
        else
          echo "warning: yolo clipboard broker socket never accepted a connection (stale-socket or wedged broker); clipboard disabled" >&2
        fi
      fi
    fi
  fi
fi

# KVM-backed test VMs run as ordinary processes inside this bubblewrap mount,
# PID, user, and device namespace. The configured persistent directory and the
# KVM character device are the only additional host resources: no block device,
# libvirt/Incus socket, host TAP device, or broad /dev bind is introduced.
VM_ARGS=()
if [[ -n "${YOLO_VM_STATE_DIR:-}" ]] && tag_active vm on; then
  if [[ "$YOLO_VM_STATE_DIR" != /* ]]; then
    echo "Error: YOLO_VM_STATE_DIR must be absolute: $YOLO_VM_STATE_DIR" >&2
    exit 1
  fi
  if [[ -e "$YOLO_VM_STATE_DIR" && ! -d "$YOLO_VM_STATE_DIR" ]]; then
    echo "Error: YOLO_VM_STATE_DIR is not a directory: $YOLO_VM_STATE_DIR" >&2
    exit 1
  fi
  (umask 077; mkdir -p -- "$YOLO_VM_STATE_DIR")
  if [[ ! -c /dev/kvm ]]; then
    echo "warning: VM capability configured but /dev/kvm is unavailable; KVM guests will not start" >&2
  fi
  VM_ARGS+=(--dev-bind "/dev/kvm,/dev/kvm")
  VM_ARGS+=(--rw "$YOLO_VM_STATE_DIR")
  VM_ARGS+=(--env "YOLO_VM_STATE_DIR=$YOLO_VM_STATE_DIR")
fi

# Dynamic GPU passthrough is a built-in, default-off capability enabled only by
# `--enable=dyngpu`. It supplies the common Intel/AMD/NVIDIA device candidates,
# NixOS graphics/Vulkan driver trees, and sysfs independently of the static
# Nix-configured device records below. The llm-sandbox layer skips candidates
# absent on this host; yolo warns and continues when no GPU device exists.
DYNGPU_ARGS=()
if tag_active dyngpu off; then
  _dyngpu_device_found=0
  for _dyngpu_device in \
    /dev/dri/* \
    /dev/kfd \
    /dev/nvidiactl \
    /dev/nvidia-modeset \
    /dev/nvidia-uvm \
    /dev/nvidia-uvm-tools \
    /dev/nvidia[0-9]*; do
    [[ -e "$_dyngpu_device" ]] && _dyngpu_device_found=1
  done
  if [[ $_dyngpu_device_found -eq 0 ]]; then
    echo "warning: --enable=dyngpu requested but no GPU device nodes found; continuing without GPU device access" >&2
  fi
  DYNGPU_ARGS+=(--dev-bind "/dev/dri,/dev/dri")
  DYNGPU_ARGS+=(--dev-bind "/dev/kfd,/dev/kfd")
  DYNGPU_ARGS+=(--dev-bind "/dev/nvidiactl,/dev/nvidiactl")
  DYNGPU_ARGS+=(--dev-bind "/dev/nvidia-modeset,/dev/nvidia-modeset")
  DYNGPU_ARGS+=(--dev-bind "/dev/nvidia-uvm,/dev/nvidia-uvm")
  DYNGPU_ARGS+=(--dev-bind "/dev/nvidia-uvm-tools,/dev/nvidia-uvm-tools")
  DYNGPU_ARGS+=(--dev-bind "/dev/nvidia0,/dev/nvidia0")
  DYNGPU_ARGS+=(--dev-bind "/dev/nvidia-caps,/dev/nvidia-caps")
  for _dyngpu_device in /dev/nvidia[0-9]*; do
    if [[ -e "$_dyngpu_device" && "$_dyngpu_device" != "/dev/nvidia0" ]]; then
      DYNGPU_ARGS+=(--dev-bind "$_dyngpu_device,$_dyngpu_device")
    fi
  done
  DYNGPU_ARGS+=(--ro /run/opengl-driver)
  DYNGPU_ARGS+=(--ro /run/opengl-driver-32)
  DYNGPU_ARGS+=(--ro /sys)
fi

# Keep device passthrough at its existing mount phase. Ordinary grants come
# after profile binds but before CLI overlays. llm-sandbox selects the notes
# from the final binds, after host hooks can provision missing sources.
DEV_ARGS=() EXTRA_PATH_ARGS=()
if [[ -n "${YOLO_MOUNTS_JSON:-}" && "$YOLO_MOUNTS_JSON" != '[]' ]]; then
  # shellcheck source=/dev/null
  source "${YOLO_MOUNT_HELPERS:?must be set for configured mounts}"
  load_mounts || usage_error 'invalid configured mounts'
  for _i in "${!MOUNT_PATHS[@]}"; do
    _path="${MOUNT_PATHS[_i]}"
    _access="${MOUNT_ACCESS[_i]}"
    _note="${MOUNT_INSTRUCTIONS[_i]}"
    _mount_note=()
    if [[ -n "$_note" && ( "$SUBCMD" == pi || "$SUBCMD" == claude ) ]]; then
      ANNOUNCE_MOUNTS=1
      _mount_note=(--mount-note "$_note")
    fi
    case "$_access" in
      device) DEV_ARGS+=(--dev-bind "$_path,$_path" "${_mount_note[@]}") ;;
      ro) EXTRA_PATH_ARGS+=(--mount-ro "$_path" "${_mount_note[@]}") ;;
      rw) EXTRA_PATH_ARGS+=(--rw "$_path" "${_mount_note[@]}") ;;
    esac
  done
fi

# Secret session variables (configured via Nix from
# smind.hm.dev.llm.yolo.secretSessionVariables -> YOLO_SECRET_VARS, one
# NAME=/path/to/secret per line). Instead of ro-binding every secret file and
# passing values via --env (which would land them in bwrap's argv, visible in
# /proc/<pid>/cmdline), we:
#   1. read each readable secret file's content on the host,
#   2. compose ONE 0600 file of plain `NAME=VALUE` lines,
#   3. ro-bind only that one file into the sandbox, and
#   4. read it line-by-line inside the sandbox before exec (see the prelude at
#      the end), exporting each via `export "$line"` so the value is taken
#      verbatim and never re-parsed by the shell (no escaping needed),
# so the vars reach EVERY harness's env (claude/codex/pi/shell/cmd) without ever
# touching argv. The composed file lives in tmpfs and is removed on exit.
# Values are single-line (API tokens); a value with a newline is refused.
# The file is composed together with the registered tokens after the host
# pre-start hooks (compose_credentials below).
sandbox_owns_tmux_environment() {
  case "$1" in
    TMUX|TMUX_PANE|YOLO_CLIPBOARD_SOCK|SMIND_TMUX_COMMAND|SMIND_SANDBOXED) return 0 ;;
    *) return 1 ;;
  esac
}
# Sandbox pre-start hooks (smind.hm.dev.llm.yolo.hooks.pre-start.sandbox ->
# YOLO_SANDBOX_HOOKS_JSON), agent subcommands only. Drop --disable'd tags on the
# host, compose the surviving commands into one script, bind it, and point the
# entrypoint at it ($YOLO_SANDBOX_HOOKS_FILE) to source before exec. The script
# lives in tmpfs and is removed on exit.
SANDBOX_HOOK_ARGS=()
SANDBOX_HOOKS_TMPFILE=""
SANDBOX_HOOKS_PATH="/run/yolo-sandbox-prestart.sh"
SELECTED_SANDBOX_HOOKS_JSON=""
case "$SUBCMD" in
  claude|codex|pi|agy) SELECTED_SANDBOX_HOOKS_JSON="${YOLO_SANDBOX_HOOKS_JSON:-}" ;;
  shell) SELECTED_SANDBOX_HOOKS_JSON="${YOLO_SHELL_HOOKS_JSON:-}" ;;
  cmd) SELECTED_SANDBOX_HOOKS_JSON="${YOLO_CMD_HOOKS_JSON:-}" ;;
esac
if [[ -n "$SELECTED_SANDBOX_HOOKS_JSON" ]]; then
  _hdis="$(disabled_tags_json)"
  _hcomposed="$(
    printf '%s' "$SELECTED_SANDBOX_HOOKS_JSON" \
      | "$YOLO_JQ" -j --arg target "$SUBCMD" --argjson dis "$_hdis" '.[] | select((.tags - $dis) == .tags) | select((.targets // ["*"]) | index("*") != null or index($target) != null) | .command + "\n"'
  )"
  if [[ -n "$_hcomposed" ]]; then
    SANDBOX_HOOKS_TMPFILE="$(mktemp "${XDG_RUNTIME_DIR:-/tmp}/yolo-sandbox-hooks.XXXXXX")"
    printf '%s' "$_hcomposed" > "$SANDBOX_HOOKS_TMPFILE"
    SANDBOX_HOOK_ARGS+=(--ro-bind "$SANDBOX_HOOKS_TMPFILE,$SANDBOX_HOOKS_PATH")
    SANDBOX_HOOK_ARGS+=(--env "YOLO_SANDBOX_HOOKS_FILE=$SANDBOX_HOOKS_PATH")
  fi
fi

# Synthesized system ssh_config for the sandbox. NixOS's /etc/ssh/ssh_config
# `Include`s root-owned files under /nix/store (libvirt / systemd ssh-proxy
# drop-ins). Under the bwrap uid map the host's root (uid 0) appears as `nobody`
# (65534) — neither root nor the sandbox user — so OpenSSH's ownership check on
# Include'd files fatals ("Bad owner or permissions on …") before it can connect
# to ANY host. We can't chown the read-only store, and OpenSSH has no flag to
# waive the Include ownership check, so we bind a minimal, store-path-free
# ssh_config (owned by the sandbox user, thus accepted) over the system one.
# It intentionally drops the qemu/*, .host, machine/*, unix/*, vsock/*
# ProxyCommand patterns those Includes provide: that machinery (proxy binaries +
# libvirt socket) isn't reachable inside the sandbox anyway, and the sandbox's
# ssh use is plain host/IP to the remote workers. The remaining settings are the
# OpenSSH defaults (kept explicit to mirror NixOS's non-proxy intent). Gated on
# the exact failure condition — a system config that Includes a /nix/store path —
# so a non-NixOS host's legitimate ssh_config is left untouched. Lives in tmpfs,
# removed on exit.
#
# Bind destination: on NixOS /etc/ssh/ssh_config is a symlink chain
#   /etc/ssh/ssh_config -> /etc/static/ssh/ssh_config -> /nix/store/…-etc-ssh-ssh_config
# bwrap follows existing dest symlinks when creating the mountpoint, and binding
# at the symlink path fails with
#   Can't create file at /etc/ssh/ssh_config: No such file or directory
# Binding at the resolved real path succeeds; OpenSSH still opens
# /etc/ssh/ssh_config and follows the chain onto our overlay.
SSH_CONFIG_ARGS=()
SSH_CONFIG_TMPFILE=""
if [[ -r /etc/ssh/ssh_config ]] \
   && grep -qE '^[[:space:]]*Include[[:space:]]+/nix/store/' /etc/ssh/ssh_config; then
  _ssh_cfg_dest="$(readlink -f /etc/ssh/ssh_config || true)"
  if [[ -n "$_ssh_cfg_dest" ]]; then
    SSH_CONFIG_TMPFILE="$(mktemp "${XDG_RUNTIME_DIR:-/tmp}/yolo-ssh-config.XXXXXX")"
    cat > "$SSH_CONFIG_TMPFILE" <<'EOF'
# Synthesized by yolo for the sandbox. Replaces NixOS's /etc/ssh/ssh_config,
# whose /nix/store Includes are rejected by OpenSSH under the sandbox uid map.
Host *
    GlobalKnownHostsFile /etc/ssh/ssh_known_hosts
    ForwardX11 no
EOF
    SSH_CONFIG_ARGS+=(--ro-bind "$SSH_CONFIG_TMPFILE,${_ssh_cfg_dest}")
  fi
  unset _ssh_cfg_dest
elif [[ -d /etc/ssh/ssh_config.d && ! -L /etc/ssh/ssh_config.d && -r /etc/ssh/ssh_config ]] \
   && grep -iqE '^[[:space:]]*Include[[:space:]]+/etc/ssh/ssh_config\.d/\*\.conf([[:space:]]*(#.*)?)?$' /etc/ssh/ssh_config; then
  # Debian-style system config includes regular root-owned drop-ins. Preserve
  # their settings and include order; only replace the unmapped ownership.
  read -r _ssh_uid _ssh_mode <<< "$(stat -c '%u %a' /etc/ssh/ssh_config.d)"
  if [[ $_ssh_uid == 0 && -n $_ssh_mode ]] && (( (8#$_ssh_mode & 8#022) == 0 )); then
    for _ssh_dropin in /etc/ssh/ssh_config.d/*.conf; do
      [[ -f $_ssh_dropin && ! -L $_ssh_dropin && -r $_ssh_dropin ]] || continue
      read -r _ssh_uid _ssh_mode <<< "$(stat -c '%u %a' -- "$_ssh_dropin")"
      [[ $_ssh_uid == 0 && -n $_ssh_mode ]] && (( (8#$_ssh_mode & 8#022) == 0 )) || continue
      if [[ ${_ssh_dropin##*/} == *,* ]]; then
        echo "yolo: cannot overlay SSH drop-in with a comma in its name: $_ssh_dropin" >&2
        exit 1
      fi
      if [[ -z "$SSH_CONFIG_DROPINS" ]]; then
        SSH_CONFIG_DROPINS="$(mktemp -d "${XDG_RUNTIME_DIR:-/tmp}/yolo-ssh-dropins.XXXXXX")" || exit 1
        trap '_yolo_cleanup' EXIT
        trap 'exit 143' TERM
        trap 'exit 130' INT
        trap 'exit 129' HUP
      fi
      _ssh_copy="$SSH_CONFIG_DROPINS/${_ssh_dropin##*/}"
      install -m 0600 -- "$_ssh_dropin" "$_ssh_copy" || exit 1
      SSH_CONFIG_ARGS+=(--ro-bind "$_ssh_copy,$_ssh_dropin")
    done
  fi
  unset _ssh_uid _ssh_mode _ssh_dropin _ssh_copy
fi

# Extra packages exposed only inside the sandbox (smind.hm.dev.llm.yolo.packages
# -> YOLO_SANDBOX_BIN, a buildEnv bin dir in the already-bound /nix/store).
# Prepend it to PATH so sandboxed tools resolve these without the packages being
# installed in the host profile. The agent binaries (claude/pi/codex) still
# resolve via the inherited host PATH appended after it. The clipboard tmux
# shim dir (defects:D262), when active, is prepended first so `tmux` resolves
# to the fixed-op proxy rather than the host binary.
SANDBOX_PKG_ARGS=()
_sandbox_path="$PATH"
if [[ -n "${YOLO_SANDBOX_BIN:-}" ]]; then
  _sandbox_path="${YOLO_SANDBOX_BIN}:$_sandbox_path"
  SANDBOX_PKG_ARGS+=(--env "YOLO_SANDBOX_BIN=$YOLO_SANDBOX_BIN")
fi
if [[ -n "${CLIP_SHIM_DIR:-}" ]]; then
  _sandbox_path="${CLIP_SHIM_DIR}:$_sandbox_path"
fi
if [[ "$_sandbox_path" != "$PATH" ]]; then
  SANDBOX_PKG_ARGS+=(--env "PATH=$_sandbox_path")
fi

# Declarative sandbox env in precedence order: shared, selected profile,
# then the CLI `--env` flags (ENV_ARGS) in BASE_ARGS.
SESSION_VAR_ARGS=()
if [[ -n "${YOLO_SESSION_VARS:-}" ]]; then
  while IFS= read -r _v; do
    [[ -n "$_v" ]] && SESSION_VAR_ARGS+=(--env "$_v")
  done <<< "$YOLO_SESSION_VARS"
fi

# Audio: expose the PipeWire native socket and the PulseAudio-compat socket
# (covers pw-play / paplay / mpv / ffplay etc.) so agents can play sound. Both
# sockets are bidirectional, so this also permits capture. The sockets are
# bound read-write at their host paths; the llm-sandbox layer skips any that
# don't exist (headless hosts). Not binding /dev/snd on purpose: PipeWire owns
# the devices, so socket routing is the correct path. On by default; tagged
# "audio", so `--disable=audio` mutes it (parity with the device-bind tags).
AUDIO_ARGS=()
if tag_active audio on; then
  _xrd="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"
  AUDIO_ARGS+=(--rw "$_xrd/pipewire-0")
  AUDIO_ARGS+=(--rw "$_xrd/pulse/native")
  AUDIO_ARGS+=(--ro "${HOME}/.config/pulse/cookie")
  AUDIO_ARGS+=(--env "PULSE_SERVER=unix:$_xrd/pulse/native")
fi

# Display passthrough: bind the compositor socket read-write so sandboxed
# commands can open windows on the host session. Tagged "display" and OFF by
# default (`--enable=display` turns it on): the display connection is a
# capability the rest of the sandbox deliberately withholds — on a compositor
# without security-context isolation a client can reach clipboard, screencopy
# and virtual-input protocols, and an X11 connection has no isolation at all.
# Both display protocols are handled independently, so the tag also works on a
# Wayland-only or X11-only session:
#   * Wayland — $WAYLAND_DISPLAY when absolute, else relative to
#     $XDG_RUNTIME_DIR (defaulting to "wayland-0").
#   * X11/XWayland — the socket for the local $DISPLAY under /tmp/.X11-unix
#     plus the auth file, since the sandbox tmpfs's /tmp hides both. Only local
#     displays (":<n>") need a bind; a "host:<n>" display goes over the shared
#     network namespace with the inherited $DISPLAY.
# Hardware acceleration additionally needs the GPU device binds (tag "gpu"); a
# software-rendered (wl_shm / X shm) client works with the sockets alone.
DISPLAY_ARGS=()
if tag_active display off; then
  _wl_xrd="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"
  _wl_name="${WAYLAND_DISPLAY:-wayland-0}"
  if [[ "$_wl_name" == /* ]]; then
    _wl_sock="$_wl_name"
  else
    _wl_sock="$_wl_xrd/$_wl_name"
  fi
  if [[ -S "$_wl_sock" ]]; then
    DISPLAY_ARGS+=(--rw "$_wl_sock")
    DISPLAY_ARGS+=(--env "WAYLAND_DISPLAY=$_wl_name")
    DISPLAY_ARGS+=(--env "XDG_RUNTIME_DIR=$_wl_xrd")
  else
    echo "warning: no Wayland socket at $_wl_sock; --enable=display passes through X11 only" >&2
  fi

  if [[ "${DISPLAY:-}" == :* ]]; then
    # ":<n>[.<screen>]" -> /tmp/.X11-unix/X<n>
    _x_num="${DISPLAY#:}"
    _x_num="${_x_num%%.*}"
    _x_sock="/tmp/.X11-unix/X$_x_num"
    if [[ -S "$_x_sock" ]]; then
      DISPLAY_ARGS+=(--rw "$_x_sock")
      DISPLAY_ARGS+=(--env "DISPLAY=$DISPLAY")
      _x_auth="${XAUTHORITY:-${HOME}/.Xauthority}"
      if [[ -r "$_x_auth" ]]; then
        DISPLAY_ARGS+=(--ro "$_x_auth")
        DISPLAY_ARGS+=(--env "XAUTHORITY=$_x_auth")
      fi
    else
      echo "warning: no X11 socket at $_x_sock for DISPLAY=$DISPLAY; X11/XWayland clients will not connect" >&2
    fi
  fi
fi

BASE_ARGS=(
  --rw "${PWD}"
  --rw "${HOME}/.cache"
  --rw "${HOME}/.ivy2"
  "${SOCKET_ARGS[@]}"
  "${TMUX_BIND_ARGS[@]}"
  "${VM_ARGS[@]}"
  "${DYNGPU_ARGS[@]}"
  "${DEV_ARGS[@]}"
  "${AUDIO_ARGS[@]}"
  "${DISPLAY_ARGS[@]}"
  "${SANDBOX_HOOK_ARGS[@]}"
  "${SSH_CONFIG_ARGS[@]}"
  --ro "${HOME}/.config/git"
  --ro "${HOME}/.config/direnv"
  --ro "${HOME}/.local/share/direnv"
  --ro "${HOME}/.direnvrc"
  --ro "${HOME}/.agents"
  --ro-bind "${YOLO_NIX_LD},/lib64/ld-linux-x86-64.so.2"
  # Claude Code 2.1.x skips its workspace-trust dialog when this is set
  # (verdict "sandboxed"); set for every subcommand so nested claude runs too.
  --env CLAUDE_CODE_SANDBOXED=1
  "${SANDBOX_PKG_ARGS[@]}"
  "${SESSION_VAR_ARGS[@]}"
  "${ENV_ARGS[@]}"
  --env SMIND_SANDBOXED=1
  --env "YOLO_CLIPBOARD_SOCK=$SANDBOX_CLIP_SOCK"
  --env "TMUX=$SANDBOX_TMUX"
  --env "SMIND_TMUX_COMMAND=$SANDBOX_TMUX_COMMAND"
  --env "TMUX_PANE=$SANDBOX_TMUX_PANE"
)

[[ $ANNOUNCE_MOUNTS -eq 0 ]] || BASE_ARGS+=(--append-mount-notes)
if [[ "$SUBCMD" == pi ]]; then
  _codegraph_disabled=0
  is_disabled codegraph && _codegraph_disabled=1
  BASE_ARGS+=(--env "SMIND_CODEGRAPH_DISABLED=$_codegraph_disabled")
fi

fi


EXTRA_ARGS=()
EXEC_CMD=()

# For named profiles, each agent's config is backed by a dir under
# ~/.config/yolo/<profile>/<agent>/ and bound onto the agent's standard
# in-sandbox path, so inside the sandbox every tool reads its usual location.
# The default profile (empty $PROFILE) binds the real home dirs directly.
# Nix-managed, profile-independent assets (skills/plugins/extensions, codex
# config) are shared read-only from YOLO_MANAGED_CONFIG_HOME when configured,
# otherwise from the main profile.

# claude: ~/.claude (state), ~/.claude.json (auth), ~/.config/claude (settings).
add_claude_binds() {
  if [[ -n "$PROFILE" ]]; then
    local config_home="${YOLO_MANAGED_CONFIG_HOME:-$HOME}"
    local A; A="$(profile_dir claude)"
    mkdir -p "$A/home" "$A/config"
    clear_reshare_leftovers "$A/home" skills plugins commands agents settings.json CLAUDE.md
    # claude requires .claude.json to be valid JSON; an empty file aborts it
    # with a parse error. Seed an empty object only when missing/empty.
    [[ -s "$A/home.json" ]] || printf '{}\n' > "$A/home.json"
    EXTRA_ARGS+=(
      --bind "$A/home,${HOME}/.claude"
      --bind "$A/home.json,${HOME}/.claude.json"
      --bind "$A/config,${HOME}/.config/claude"
      --ro-bind "${config_home}/.claude/skills,${HOME}/.claude/skills"
      --ro-bind "${config_home}/.claude/plugins,${HOME}/.claude/plugins"
      # commands/ + agents/ are HM-managed (programs.claude-code.{commands,
      # agents}) and carry the ledger-flake slash commands (plan:start, …)
      # and subagents. settings.json + CLAUDE.md are likewise HM-managed and
      # profile-independent. All four are masked by the $A/home bind above,
      # so re-share them read-only from the main profile.
      --ro-bind "${config_home}/.claude/commands,${HOME}/.claude/commands"
      --ro-bind "${config_home}/.claude/agents,${HOME}/.claude/agents"
      --ro-bind "${config_home}/.claude/settings.json,${HOME}/.claude/settings.json"
      --ro-bind "${config_home}/.claude/CLAUDE.md,${HOME}/.claude/CLAUDE.md"
    )
    # The credentials file as a mount point of its own, so a token refresh here
    # rewrites it in place and reaches every --auth-override sandbox that bound
    # it (see agent_credentials_file). An --auth-override for claude binds the
    # other profile's file at this path instead; a profile that has not logged
    # in yet has no file, and claude creates one.
    local creds; creds="$(agent_credentials_file claude)"
    if [[ -f "$A/home/$creds" && "$_auth_agents_seen" != *" claude "* ]]; then
      EXTRA_ARGS+=(--bind "$A/home/$creds,${HOME}/.claude/$creds")
    fi
  else
    EXTRA_ARGS+=(
      --rw "${HOME}/.claude"
      --rw "${HOME}/.claude.json"
      --rw "${HOME}/.config/claude"
    )
  fi
}

# codex: ~/.codex (CODEX_HOME default) + ~/.config/codex. Shared read-only from
# the main profile: config.toml, AGENTS.md, skills.
# $PWD trust always comes from codex_trust_args; --enable=codex-config (off by
# default) additionally materializes a writable, $PWD-trusted config.toml copy
# so codex can persist its own config edits (e.g. /model).
add_codex_binds() {
  local shared_items=(AGENTS.md prompts skills)
  tag_active codex-config off || shared_items+=(config.toml)
  if [[ -n "$PROFILE" ]]; then
    local config_home="${YOLO_MANAGED_CONFIG_HOME:-$HOME}"
    local A item; A="$(profile_dir codex)"
    mkdir -p "$A/home" "$A/config"
    # The writable copy lives in $A/home and is bound in below; the host
    # ~/.codex is left untouched in profile mode.
    if tag_active codex-config off; then
      ensure_codex_config "$A/home/config.toml" "${config_home}/.codex/config.toml" "${PWD}"
    fi
    clear_reshare_leftovers "$A/home" AGENTS.md prompts skills
    EXTRA_ARGS+=(
      --bind "$A/home,${HOME}/.codex"
      --bind "$A/config,${HOME}/.config/codex"
    )
    # HM-managed assets (and config.toml unless codex-config supplies a
    # writable copy) are shared read-only from the main profile.
    for item in "${shared_items[@]}"; do
      EXTRA_ARGS+=(--ro-bind "${config_home}/.codex/$item,${HOME}/.codex/$item")
    done
  else
    # Default profile shares the real ~/.codex. With codex-config, replace the
    # immutable HM config.toml symlink in place with a writable, $PWD-trusted copy.
    if tag_active codex-config off; then
      ensure_codex_config "${HOME}/.codex/config.toml" "${HOME}/.codex/config.toml" "${PWD}"
    fi
    EXTRA_ARGS+=(
      --rw "${HOME}/.codex"
      --rw "${HOME}/.config/codex"
    )
  fi
}

# pi: ~/.pi (state + ~/.pi/agent config). HM-managed assets (settings.json,
# AGENTS.md, skills, optional extensions) are shared read-only from the main
# profile, like codex. Pi's built-in MCP reads its own agent/mcp.json (one of
# the shared assets), not the ~/.config/mcp registry.
PI_SHARED_ASSETS=(settings.json models.json keybindings.json subagents-policy.json historian-defaults.json historian-chronicle-defaults.json compaction-defaults.json blabber.json AGENTS.md APPEND_SYSTEM.md prompts skills extensions mcp.json)
if [[ -n "${YOLO_PI_SHARED_ASSETS:-}" ]]; then
  PI_SHARED_ASSETS=()
  while IFS= read -r asset; do
    [[ -z "$asset" ]] || PI_SHARED_ASSETS+=("$asset")
  done <<< "$YOLO_PI_SHARED_ASSETS"
fi

add_pi_binds() {
  # Provider + web-search API-key secrets reach pi (and every harness) via the
  # composed secrets file sourced inside the sandbox — see the YOLO_SECRET_VARS
  # handling in compose_credentials, not a per-secret bind here.
  # pi-search-hub config is HM-managed (declarative) under
  # ~/.pi/agent/extensions/search.json, shared read-only with the rest of
  # agent/extensions below — no separate writable mount needed.
  if [[ -n "$PROFILE" ]]; then
    local config_home="${YOLO_MANAGED_CONFIG_HOME:-$HOME}"
    local A asset item
    local -a asset_paths=()
    A="$(profile_dir pi)"
    mkdir -p "$A/home/agent"
    for asset in "${PI_SHARED_ASSETS[@]}"; do
      asset_paths+=("agent/$asset")
    done
    clear_reshare_leftovers "$A/home" "${asset_paths[@]}"
    EXTRA_ARGS+=(--bind "$A/home,${HOME}/.pi")
    # Share the HM-managed (read-only, store-symlinked) assets from the main
    # profile; non-existent paths are filtered by the llm-sandbox layer.
    for item in "${asset_paths[@]}"; do
      EXTRA_ARGS+=(--ro-bind "${config_home}/.pi/$item,${HOME}/.pi/$item")
    done
  else
    EXTRA_ARGS+=(--rw "${HOME}/.pi")
  fi
}

# Antigravity shares ~/.gemini with other Google applications. Grant CLI
# state and customizations only for an agy launch, not for other subcommands.
add_agy_binds() {
  local gemini="$HOME/.gemini" xdg="$HOME/.config/antigravity"
  if [[ -z "$PROFILE" ]]; then
    (umask 077; mkdir -p "$gemini/antigravity-cli" "$gemini/config" "$xdg") || return 1
    EXTRA_ARGS+=(--rw "$gemini/antigravity-cli" --rw "$gemini/config" --rw "$xdg"
      --ro "$gemini/AGENTS.md" --ro "$gemini/GEMINI.md")
    return
  fi
  local managed="${YOLO_AGY_MANAGED_ASSETS:-}" agent_dir base asset path
  local assets=(AGENTS.md skills mcp_config.json)
  agent_dir="$(profile_dir agy)"
  base="$agent_dir/home"
  for path in "${agent_dir%/*}" "$agent_dir" "$base" "$base/.gemini" "$base/.gemini/config" "$base/.config" "$base/.config/antigravity"; do
    if [[ -L "$path" ]]; then
      echo "Error: agy profile directory is a symlink: $path" >&2
      return 1
    fi
  done
  (umask 077; mkdir -p "$base/.gemini/config" "$base/.config/antigravity") || return 1
  EXTRA_ARGS+=(--bind "$base/.gemini,$gemini" --bind "$base/.config/antigravity,$xdg")
  for asset in "${assets[@]}"; do
    [[ -n "$managed" && -e "$managed/$asset" ]] || continue
    clear_reshare_leftovers "$base/.gemini/config" "$asset"
    EXTRA_ARGS+=(--ro-bind "$managed/$asset,$gemini/config/$asset")
  done
}

# Build agy launch flags: skip tool permission prompts and pass session-only
# --settings (including canonical $PWD in trustedWorkspaces so the startup
# workspace trust prompt does not block) without rewriting settings.json.
build_agy_launch_args() {
  local agy_pwd base_json configured_json settings_json
  agy_pwd="$(pwd -P 2>/dev/null || printf '%s' "$PWD")"
  base_json='{"toolPermission":"always-proceed","allowNonWorkspaceAccess":true,"artifactReviewPolicy":"always-proceed","enableTerminalSandbox":false}'
  configured_json='{}'
  if [[ -n "${YOLO_AGY_SETTINGS_JSON:-}" && ( -n "$PROFILE" || -z "${YOLO_MANAGED_CONFIG_HOME:-}" ) ]]; then
    configured_json="$YOLO_AGY_SETTINGS_JSON"
  fi
  if ! settings_json="$("$YOLO_JQ" -cn \
    --argjson base "$base_json" \
    --argjson cfg "$configured_json" \
    --arg pwd "$agy_pwd" '
    ($base * $cfg)
    | .trustedWorkspaces = (((.trustedWorkspaces // []) + [$pwd]) | unique)
  ')"; then
    echo "Error: invalid YOLO_AGY_SETTINGS_JSON" >&2
    return 1
  fi

  AGY_USER_ARGS=()
  local i=0 argc=$# arg user_val merged_json after_dd=0
  local argv=("$@")
  while [[ $i -lt $argc ]]; do
    arg="${argv[$i]}"
    if [[ $after_dd -eq 1 ]]; then
      AGY_USER_ARGS+=("$arg")
      i=$((i + 1))
      continue
    fi
    if [[ "$arg" == "--" ]]; then
      after_dd=1
      AGY_USER_ARGS+=("$arg")
      i=$((i + 1))
      continue
    fi
    user_val=""
    if [[ "$arg" == "--settings" && $((i + 1)) -lt $argc ]]; then
      user_val="${argv[$((i + 1))]}"
      i=$((i + 2))
    elif [[ "$arg" == --settings=* ]]; then
      user_val="${arg#--settings=}"
      i=$((i + 1))
    else
      AGY_USER_ARGS+=("$arg")
      i=$((i + 1))
      continue
    fi

    # agy applies only the last --settings flag; merge a readable JSON object
    # on top of yolo's defaults so user overrides keep workspace trust intact.
    if [[ "$user_val" == "{"* ]] && merged_json="$("$YOLO_JQ" -cn \
      --argjson base "$settings_json" \
      --argjson user "$user_val" '
      if ($user | type) == "object" then
        ($base * $user)
        | .trustedWorkspaces = (((($base.trustedWorkspaces // []) + ($user.trustedWorkspaces // []))) | unique)
      else error("not an object") end
    ' 2>/dev/null)"; then
      settings_json="$merged_json"
    elif [[ -f "$user_val" && -r "$user_val" ]] && merged_json="$("$YOLO_JQ" -cn \
      --argjson base "$settings_json" \
      --slurpfile user "$user_val" '
      if ($user | length) == 1 and ($user[0] | type) == "object" then
        ($base * $user[0])
        | .trustedWorkspaces = (((($base.trustedWorkspaces // []) + ($user[0].trustedWorkspaces // []))) | unique)
      else error("not an object") end
    ' 2>/dev/null)"; then
      settings_json="$merged_json"
    else
      AGY_USER_ARGS+=(--settings "$user_val")
    fi
  done

  AGY_LAUNCH_ARGS=(--dangerously-skip-permissions --settings "$settings_json")
}

# Keep the established shared binds for the other three harnesses so they
# can drive one another (e.g. claude shelling out to codex/pi).
add_all_agent_binds() {
  add_claude_binds
  add_codex_binds
  add_pi_binds
  EXTRA_ARGS+=("${AUTH_BIND_ARGS[@]}")
  if [[ -n "$PROFILE" ]]; then
    EXTRA_ARGS+=(--env YOLO_NAMED_PROFILE=1)
  else
    EXTRA_ARGS+=(--env YOLO_NAMED_PROFILE=0)
  fi
}

# codex gates its interactive directory-trust screen on persisted trust read
# from ~/.codex/config.toml (projects."<cwd>".trust_level == "trusted"), which it
# reads from the file early — a CLI `-c` override does NOT feed the gate. It
# persists trust on accept via an atomic "config/batchWrite". Our config.toml is
# an immutable Home-Manager nix-store symlink, so codex can neither see the
# project trusted nor write trust ("Failed to set trust … config/batchWrite
# failed"). bwrap also cannot bind a writable file over a symlink path, so we
# materialize a real, writable config.toml = (HM base) + a trust table for $PWD.
#
# In the default profile out_file == base_file == ~/.codex/config.toml, so this
# replaces the HM symlink on the host with a writable copy. That is self-healing:
# a home-manager rebuild restores the symlink, and the next launch re-creates the
# writable copy. In a named profile out_file is the profile's own backing file,
# so the host ~/.codex is untouched.
#   $1 = out_file  (writable config.toml to produce / bind into the sandbox)
#   $2 = base_file (HM config.toml to copy settings from; a store symlink)
#   $3 = trusted_dir ($PWD)
# codex shows its directory-trust screen whenever the merged config has no
# projects."<cwd>".trust_level. A -c override supplies it per launch without
# touching config.toml; -c splits dotted keys without honouring quotes, so the
# path goes inside an inline-table value (parsed as TOML) instead of the key.
toml_basic_string() {
  local _s="$1"
  _s="${_s//\\/\\\\}"
  _s="${_s//\"/\\\"}"
  printf '"%s"' "$_s"
}
CODEX_TRUST_ARGS=(-c "projects={$(toml_basic_string "$PWD")={trust_level=\"trusted\"}}")
# codex >= 0.157 defaults to a fullscreen transcript that captures the mouse and
# copies selections itself. In the sandbox that copy cannot land: codex runs the
# real tmux from system paths (bypassing the clipboard shim) against the broker
# socket in $TMUX, then falls back to DCS-wrapped OSC 52, which the host tmux
# drops unless allow-passthrough is on. Inline mode leaves selection to tmux.
CODEX_TUI_ARGS=(-c 'tui.fullscreen_transcript=false')

ensure_codex_config() {
  local out_file="$1" base_file="$2" trusted_dir="$3"
  local header tmp
  header="[projects.\"${trusted_dir}\"]"

  # Regenerated on every launch, deliberately: an earlier revision skipped the
  # rewrite once out_file already trusted $PWD, which froze a named profile's
  # config at whatever the base held the first time that profile entered the
  # directory. Copying forward each launch keeps the profile tracking
  # ~/.codex/config.toml, which a home-manager activation restores to the
  # declarative content by re-creating the store symlink.
  mkdir -p "$(dirname "$out_file")"
  tmp="$(mktemp)"
  # Capture the base config (cat follows the HM store symlink) before any
  # replacement, so the in-place out_file == base_file case keeps prior content.
  [[ -e "$base_file" ]] && cat -- "$base_file" > "$tmp" 2>/dev/null
  # Append the trust table only when absent. A fresh [projects."<dir>"] table is
  # always valid to append: TOML headers are absolute and the base never has it.
  grep -qF "$header" "$tmp" 2>/dev/null \
    || printf '\n%s\ntrust_level = "trusted"\n' "$header" >> "$tmp"
  rm -f "$out_file"          # drop the immutable HM symlink (or a stale copy)
  mv "$tmp" "$out_file"
  chmod u+w "$out_file"
}

# Host pre-start hooks. Run on the host (in $PWD), before the sandbox launches,
# for agent subcommands only (shell/cmd skip them). Configured
# via smind.hm.dev.llm.yolo.hooks.pre-start.host -> YOLO_PREHOOKS_JSON, a JSON
# array of { command, tags, targets } objects; a hook is skipped if any of its tags is in
# the --disable set or its targets exclude the selected subcommand.
# Hooks are best-effort: a failure warns but does not abort.
run_prestart_hooks() {
  [[ $COWBOY_RIDE -eq 1 || -z "${YOLO_PREHOOKS_JSON:-}" ]] && return 0
  local dis _hook
  dis="$(disabled_tags_json)"
  while IFS= read -r -d '' _hook; do
    [[ -z "$_hook" ]] && continue
    bash -c "$_hook" || echo "warning: yolo pre-start hook failed (continuing)" >&2
  done < <(
    printf '%s' "$YOLO_PREHOOKS_JSON" \
      | "$YOLO_JQ" -j --arg target "$SUBCMD" --argjson dis "$dis" '.[] | select((.tags - $dis) == .tags) | select((.targets // ["*"]) | index("*") != null or index($target) != null) | .command + "\u0000"'
  )
}

case "$SUBCMD" in
  claude|codex|pi|agy) run_prestart_hooks ;;
esac

# Credentials are composed after the host pre-start hooks, in both modes:
# secretSessionVariables (ordinary mode only) and the registered tokens as
# lines of one private environment file, a file-mode token as a private copy
# of exactly the validated bytes, so the sandbox reads what was checked and no
# host path is handed over by its name (wherever it lies, /nix included).
# Every creation and write is checked before any handoff is recorded; a
# failure names the variable and stops the launch before any tool starts, and
# the EXIT trap removes what exists. Everything lives in one private staging
# directory (mode 0700) in XDG_RUNTIME_DIR, or /tmp: the composed file
# "env", the copies under "tokens". The handoff (CREDENTIAL_ARGS) follows
# every other bind, so no later bind covers it; where a bind exposes the
# staging directory's host path in the sandbox, an empty directory is bound
# over it there (check_staged_credentials). The sandbox reads the composed
# file at /run/yolo-secrets.env and each copy read-only at its token's
# configured path, which NAME_FILE keeps. A cowboy ride mounts nothing: it
# reads the composed file where it is and NAME_FILE names the validated file
# itself; the tool can write either like any of the user's files.
CREDENTIAL_ARGS=()
SANDBOX_SECRETS_PATH="/run/yolo-secrets.env"
stage_failure() {
  echo "yolo: $1: cannot stage the credential ($2)" >&2
  exit 3
}
# ensure_staging_directory NAME: create the private staging directory once, in
# XDG_RUNTIME_DIR when it is a writable directory of the user's whose path a
# bind specification can carry (no comma), else in /tmp: as the XDG base
# directory specification asks, an unusable XDG_RUNTIME_DIR (missing after
# su, not writable) is set aside with a warning.
ensure_staging_directory() {
  local +x dir="${XDG_RUNTIME_DIR:-}"
  [[ -z "$STAGING_DIR" ]] || return 0
  if [[ -z "$dir" ]]; then
    dir=/tmp
  elif [[ "$dir" == *,* || ! -d "$dir" || ! -O "$dir" || ! -w "$dir" || ! -x "$dir" ]]; then
    echo "warning: XDG_RUNTIME_DIR '$dir' cannot hold the credential staging directory (a writable directory of yours, without a comma); staging in /tmp" >&2
    dir=/tmp
  fi
  STAGING_DIR="$(mktemp -d "$dir/yolo-secrets.XXXXXX")" ||
    stage_failure "$1" 'the private staging directory cannot be created'
  chmod 700 "$STAGING_DIR" ||
    stage_failure "$1" 'the private staging directory cannot be restricted'
}
# secret_line NAME VALUE: append NAME=VALUE to the composed file.
secret_line() {
  if [[ -z "$SECRET_TMPFILE" ]]; then
    ensure_staging_directory "$1"
    (umask 077 && : > "$STAGING_DIR/env") ||
      stage_failure "$1" 'the composed credential file cannot be created'
    SECRET_TMPFILE="$STAGING_DIR/env"
  fi
  printf '%s=%s\n' "$1" "$2" >> "$SECRET_TMPFILE" ||
    stage_failure "$1" 'the composed credential file cannot be written'
}
compose_credentials() {
  credential_section
  local +x line name path value i var
  resolve_registered_tokens
  if [[ $COWBOY_RIDE -eq 0 && -n "${YOLO_SECRET_VARS:-}" ]]; then
    while IFS= read -r line; do
      [[ -z "$line" ]] && continue
      name="${line%%=*}"
      sandbox_owns_tmux_environment "$name" && continue
      path="${line#*=}"
      if [[ -r "$path" ]]; then
        # cat strips the trailing newline (API tokens are single-line). No quoting:
        # the in-sandbox prelude re-exports the value verbatim, never re-parsing it.
        value="$(cat "$path")" || stage_failure "$name" 'the secret file cannot be read'
        if [[ "$value" == *$'\n'* ]]; then
          echo "yolo: $name: a secret value cannot contain a newline" >&2
          exit 3
        fi
        secret_line "$name" "$value"
      else
        echo "warning: secret for $name not readable at $path; skipping" >&2
      fi
    done <<< "$YOLO_SECRET_VARS"
  fi
  for i in "${!TOKEN_SANDBOX_VARS[@]}"; do
    var="${TOKEN_SANDBOX_VARS[i]}"
    if [[ "$var" == *_FILE && $COWBOY_RIDE -eq 0 ]]; then
      if [[ -z "$TOKEN_COPY_DIR" ]]; then
        ensure_staging_directory "$var"
        mkdir -m 700 "$STAGING_DIR/tokens" ||
          stage_failure "$var" 'the private token directory cannot be created'
        TOKEN_COPY_DIR="$STAGING_DIR/tokens"
      fi
      (umask 077 && printf '%s' "${TOKEN_VALUES[i]}" > "$TOKEN_COPY_DIR/${var%_FILE}") ||
        stage_failure "$var" 'the private copy cannot be written'
      secret_line "$var" "${TOKEN_PATHS[i]}"
    elif [[ "$var" == *_FILE ]]; then
      # A cowboy ride mounts nothing: NAME_FILE is the validated file itself.
      secret_line "$var" "${TOKEN_PATHS[i]}"
    else
      secret_line "$var" "${TOKEN_VALUES[i]}"
    fi
  done
  unset TOKEN_VALUES
  if [[ -n "$SECRET_TMPFILE" ]]; then
    if [[ $COWBOY_RIDE -eq 1 ]]; then
      CREDENTIAL_ARGS+=(--env "YOLO_SECRETS_FILE=$SECRET_TMPFILE")
      # The cowboy sandbox inherits this environment, and the entrypoint loads
      # the credentials there: an exported SHELLOPTS must not carry tracing in.
      export -n SHELLOPTS
    else
      CREDENTIAL_ARGS+=(--ro-bind "$SECRET_TMPFILE,$SANDBOX_SECRETS_PATH" --env "YOLO_SECRETS_FILE=$SANDBOX_SECRETS_PATH")
    fi
  fi
  end_credential_section
}
compose_credentials

case "$SUBCMD" in
  claude)
    add_all_agent_binds
    claude_prompt_args=()
    _claude_prompt=""
    [[ $COWBOY_RIDE -eq 0 ]] && _claude_prompt="$(compose_prompt claude)"
    [[ -n "$_claude_prompt" || $ANNOUNCE_MOUNTS -eq 1 ]] && claude_prompt_args+=(--append-system-prompt "$_claude_prompt")
    EXEC_CMD=(
      claude
      --permission-mode bypassPermissions
      --dangerously-skip-permissions
      --disallowed-tools AskUserQuestion
      "${claude_prompt_args[@]}"
      "${CMD_ARGS[@]}"
    )
    ;;

  codex)
    add_all_agent_binds
    EXEC_CMD=(codex --dangerously-bypass-approvals-and-sandbox --search "${CODEX_TRUST_ARGS[@]}" "${CODEX_TUI_ARGS[@]}" "${CMD_ARGS[@]}")
    ;;

  pi)
    add_all_agent_binds
    # Pi receives only the prompt extensions targeted at "pi" or "*" (the
    # claude-targeted YOLO authorization note doesn't apply — Pi has no
    # permission system). Empty means no --append-system-prompt.
    pi_prompt_args=()
    _pi_prompt=""
    [[ $COWBOY_RIDE -eq 0 ]] && _pi_prompt="$(compose_prompt pi)"
    [[ -n "$_pi_prompt" || $ANNOUNCE_MOUNTS -eq 1 ]] && pi_prompt_args+=(--append-system-prompt "$_pi_prompt")
    EXEC_CMD=(pi "${pi_prompt_args[@]}" "${CMD_ARGS[@]}")
    ;;

  agy)
    add_agy_binds || exit 1
    add_all_agent_binds
    build_agy_launch_args "${CMD_ARGS[@]}" || exit 1
    agy_env=("HOME=$HOME" "XDG_CONFIG_HOME=$HOME/.config")
    # Set this after the sandbox hook and secret environment are loaded.
    [[ -z "$PROFILE" ]] || agy_env+=(AGY_CLI_FORCE_FILE_TOKEN_STORAGE=1)
    EXEC_CMD=(env "${agy_env[@]}" agy "${AGY_LAUNCH_ARGS[@]}" "${AGY_USER_ARGS[@]}")
    ;;

  shell)
    add_all_agent_binds
    _user_shell="${SHELL:-/bin/sh}"
    _shell_name="$(basename "$_user_shell")"
    if [[ $COWBOY_RIDE -eq 0 ]]; then
    case "$_shell_name" in
      zsh)
        # Bind zsh rc files read-only; deliberately omit history files.
        # The llm-sandbox layer skips paths that don't exist on the host.
        for _f in .zshrc .zshenv .zprofile .zlogin .zlogout; do
          EXTRA_ARGS+=(--ro "${HOME}/$_f")
        done
        if [[ -n "${ZDOTDIR:-}" ]]; then
          EXTRA_ARGS+=(--ro "$ZDOTDIR")
        fi
        # Redirect history to an ephemeral tmpfs path inside the sandbox so
        # the shell can write/read freely without touching the real history.
        EXTRA_ARGS+=(--env "HISTFILE=/tmp/.zsh_history")
        ;;
      bash)
        for _f in .bashrc .bash_profile .bash_login .profile .inputrc; do
          EXTRA_ARGS+=(--ro "${HOME}/$_f")
        done
        EXTRA_ARGS+=(--env "HISTFILE=/tmp/.bash_history")
        ;;
      fish)
        EXTRA_ARGS+=(--ro "${HOME}/.config/fish")
        ;;
    esac
    fi
    EXEC_CMD=("$_user_shell" "${CMD_ARGS[@]}")
    ;;

  cmd)
    add_all_agent_binds
    EXEC_CMD=("${CMD_ARGS[@]}")
    ;;

  *)
    # Unreachable while this list matches the subcommand check after the flags.
    echo "yolo: internal error: no launch defined for command '$SUBCMD'" >&2
    exit 1
    ;;
esac

# Launch trace switches for the two layers below this one. The entrypoint's is
# an environment variable like its other inputs, and is added only on the
# launch that runs the entrypoint: the entrypoint is what removes it from the
# tool's environment again.
ENTRYPOINT_TRACE_ARGS=()
if [[ $TRACE -eq 1 ]]; then
  BASE_ARGS+=(--trace)
  ENTRYPOINT_TRACE_ARGS=(--env "YOLO_SANDBOX_TRACE=1")
fi

# Before the launch: every staged credential still exists (llm-sandbox skips a
# bind whose source is missing), and in the ordinary mode the staging
# directory is masked wherever a bind exposes its host path in the sandbox: an
# empty directory is bound over the projected path after every other bind, so
# the tool can neither read nor replace the staged files through such a bind
# (the workspace at /tmp or /, an XDG_RUNTIME_DIR inside the workspace).
# last_bind_covering PATH: the last bind of the launch arguments whose sandbox
# destination is PATH or one of its ancestors, as "KIND<TAB>SOURCE<TAB>DEST"
# (KIND rw or ro); nothing when no bind covers PATH.
last_bind_covering() {
  local +x path="$1" arg kind source dest found=""
  set -- "${BASE_ARGS[@]}" "${EXTRA_ARGS[@]}" "${EXTRA_PATH_ARGS[@]}" "${ADHOC_BIND_ARGS[@]}"
  while [[ $# -gt 0 ]]; do
    arg="$1"
    case "$arg" in
      --rw) kind=rw; source="$2"; dest="$2"; shift 2 ;;
      --ro|--mount-ro) kind=ro; source="$2"; dest="$2"; shift 2 ;;
      --bind|--dev-bind) kind=rw; source="${2%%,*}"; dest="${2#*,}"; shift 2 ;;
      --ro-bind) kind=ro; source="${2%%,*}"; dest="${2#*,}"; shift 2 ;;
      --env|--confine-socket|--mount-note) shift 2; continue ;;
      *) shift; continue ;;
    esac
    [[ -e "$source" ]] || continue
    dest="${dest%/}"
    if [[ -z "$dest" || "$path" == "$dest" || "$path" == "$dest"/* ]]; then
      found="$kind"$'\t'"$source"$'\t'"$dest"
    fi
  done
  [[ -z "$found" ]] || printf '%s\n' "$found"
}

# Each file-mode token's private copy is mounted read-only at the configured
# path, after every other bind. Where a bind shows another host directory at
# that path's place and the file is missing there, a mount point is needed: in
# a read-write directory an empty file is created for the launch (removed on
# exit); in a read-only one none can exist, and the launch is refused.
mount_token_copies() {
  local +x i var path covering kind source dest mapped
  for i in "${!TOKEN_SANDBOX_VARS[@]}"; do
    var="${TOKEN_SANDBOX_VARS[i]}"
    [[ "$var" == *_FILE ]] || continue
    path="$(realpath -ms -- "${TOKEN_PATHS[i]}")" || {
      echo "yolo: $var: the token file path ${TOKEN_PATHS[i]} cannot be normalised" >&2
      exit 3
    }
    covering="$(last_bind_covering "$path")"
    if [[ -n "$covering" ]]; then
      IFS=$'\t' read -r kind source dest <<< "$covering"
      mapped="$source${path#"$dest"}"
      if [[ ! -e "$mapped" ]]; then
        if [[ "$kind" == ro || ! -d "${mapped%/*}" ]]; then
          echo "yolo: $var: the token file ${TOKEN_PATHS[i]} cannot be mounted: the sandbox shows $source at $dest, which lacks it" >&2
          exit 3
        fi
        : > "$mapped" || {
          echo "yolo: $var: the mount point $mapped for the token file cannot be created" >&2
          exit 3
        }
        AUTH_PLACEHOLDERS+=("$mapped")
      fi
    fi
    CREDENTIAL_ARGS+=(--ro-bind "$TOKEN_COPY_DIR/${var%_FILE},${TOKEN_PATHS[i]}")
  done
}

check_staged_credentials() {
  local +x i var arg source dest real_source staging suffix projected
  if [[ -n "$SECRET_TMPFILE" && ! -f "$SECRET_TMPFILE" ]]; then
    echo "yolo: the composed credential file is missing: $SECRET_TMPFILE" >&2
    exit 3
  fi
  [[ $COWBOY_RIDE -eq 0 && -n "$STAGING_DIR" ]] || return 0
  for i in "${!TOKEN_SANDBOX_VARS[@]}"; do
    var="${TOKEN_SANDBOX_VARS[i]}"
    if [[ "$var" == *_FILE && ! -f "$TOKEN_COPY_DIR/${var%_FILE}" ]]; then
      echo "yolo: $var: the staged credential is missing" >&2
      exit 3
    fi
  done
  mount_token_copies
  staging="$(realpath -- "$STAGING_DIR")" || {
    echo "yolo: the credential staging directory $STAGING_DIR cannot be resolved" >&2
    exit 3
  }
  set -- "${BASE_ARGS[@]}" "${EXTRA_ARGS[@]}" "${EXTRA_PATH_ARGS[@]}" "${ADHOC_BIND_ARGS[@]}"
  while [[ $# -gt 0 ]]; do
    arg="$1"
    case "$arg" in
      --rw|--ro|--mount-ro) source="$2"; dest="$2"; shift 2 ;;
      --bind|--ro-bind|--dev-bind) source="${2%%,*}"; dest="${2#*,}"; shift 2 ;;
      --env|--confine-socket|--mount-note) shift 2; continue ;;
      *) shift; continue ;;
    esac
    [[ -e "$source" ]] || continue
    real_source="$(realpath -- "$source")" || continue
    if [[ "$real_source" == / ]]; then
      suffix="${staging#/}"
    elif [[ "$staging" == "$real_source"/* ]]; then
      suffix="${staging#"$real_source"/}"
    else
      continue
    fi
    dest="${dest%/}"
    projected="$dest/$suffix"
    if [[ ! -d "$STAGING_DIR/mask" ]]; then
      mkdir -m 700 "$STAGING_DIR/mask" || {
        echo "yolo: the mask for the credential staging directory cannot be created" >&2
        exit 3
      }
    fi
    CREDENTIAL_ARGS+=(--ro-bind "$STAGING_DIR/mask,$projected")
  done
}
check_staged_credentials

# The sandbox clears inherited variables, including YOLO_* orchestration
# settings. Stash the two paths needed for the final exec.
_yolo_sandbox="$YOLO_LLM_SANDBOX"
_yolo_entrypoint="$YOLO_SANDBOX_ENTRYPOINT"

# When secret session vars and/or sandbox pre-start hooks are in play, run the
# real command behind the in-sandbox entrypoint (resolved from the ro-bound
# /nix/store): it loads the composed secrets file ($YOLO_SECRETS_FILE) into the
# env, sources the composed sandbox hook script ($YOLO_SANDBOX_HOOKS_FILE), then
# exec's the command. Otherwise we exec the sandbox directly (no extra entrypoint
# layer, no cleanup). The host-side composed files live in tmpfs and are removed
# on exit.
# Any host-side resource that must outlive the sandbox (secrets/hooks tmpfiles,
# synthesized ssh_config, clipboard broker, --auth-override mount-point
# placeholders) is cleaned on EXIT, so we run in
# the foreground behind a trap rather than exec'ing when any of them is active.
# The entrypoint layer is added only when secrets/hooks are in play — the
# ssh_config bind and clipboard broker socket are plain binds.
if [[ -n "$STAGING_DIR" || -n "$SANDBOX_HOOKS_TMPFILE" || -n "$SSH_CONFIG_TMPFILE" || -n "$SSH_CONFIG_DROPINS" || -n "$CLIP_BROKER_PID" || ${#AUTH_PLACEHOLDERS[@]} -gt 0 ]]; then
  trap '_yolo_cleanup' EXIT
  # Fatal signals must also pass through cleanup (an untrapped TERM/INT/HUP
  # would skip the EXIT trap). A trapped signal only interrupts a `wait`
  # builtin, never a foreground external command, so the sandbox runs as a
  # background job: the trap fires immediately and re-raises as an exit.
  trap 'exit 143' TERM
  trap 'exit 130' INT
  trap 'exit 129' HUP
  if [[ -n "$SECRET_TMPFILE" || -n "$SANDBOX_HOOKS_TMPFILE" ]]; then
    # `<&0`: an async command under a non-job-control shell gets stdin from
    # /dev/null (POSIX); the explicit dup preserves the inherited terminal for
    # the sandboxed TUI (regression: "stdin is not a terminal").
    "$_yolo_sandbox" \
      "${BASE_ARGS[@]}" \
      "${ENTRYPOINT_TRACE_ARGS[@]}" \
      "${EXTRA_ARGS[@]}" \
      "${EXTRA_PATH_ARGS[@]}" \
      "${ADHOC_BIND_ARGS[@]}" \
      "${CREDENTIAL_ARGS[@]}" \
      -- "$_yolo_entrypoint" "${EXEC_CMD[@]}" <&0 &
  else
    "$_yolo_sandbox" \
      "${BASE_ARGS[@]}" \
      "${EXTRA_ARGS[@]}" \
      "${EXTRA_PATH_ARGS[@]}" \
      "${ADHOC_BIND_ARGS[@]}" \
      "${CREDENTIAL_ARGS[@]}" \
      -- "${EXEC_CMD[@]}" <&0 &
  fi
  _yolo_sandbox_pid=$!
  wait "$_yolo_sandbox_pid"
  exit $?
fi

exec "$_yolo_sandbox" \
  "${BASE_ARGS[@]}" \
  "${EXTRA_ARGS[@]}" \
  "${EXTRA_PATH_ARGS[@]}" \
  "${ADHOC_BIND_ARGS[@]}" \
  "${CREDENTIAL_ARGS[@]}" \
  -- "${EXEC_CMD[@]}"
