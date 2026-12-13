#!/usr/bin/env bash
# macOS counterpart to the Linux bwrap launcher, using Seatbelt confinement.
#
# Required env vars (set by the Nix wrapper):
#   YOLO_SANDBOX_EXEC - path to the Darwin sandbox-exec wrapper/binary
#   YOLO_JQ           - path to jq binary
#   YOLO_CUSTOM_PROMPT - path to the shared prompt-composition library
#   YOLO_MOUNTS_JSON / YOLO_MOUNT_HELPERS - configured filesystem grants and selection library
#   YOLO_SANDBOX_ENTRYPOINT - shared secret/hook-loading child entrypoint
#   YOLO_SQLITE       - path to sqlite3 (only needed by --copy-sessions codex:…)

# Shell tracing and allexport, set or inherited, are suspended around every
# statement that expands a credential (capture, flag parsing with tokens
# registered, resolution, composition) and restored afterwards, so neither a
# trace line nor an exported scratch variable can carry one. Sections do not
# nest.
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
      echo "Error: invalid registered token variable '$key'" >&2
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
      echo "Error: invalid registered token variable '$key'" >&2
      exit 3
    fi
    base="${key%_FILE}"
    partner="${base}_FILE"
    for i in "${!TOKEN_NAMES[@]}"; do
      if [[ "${TOKEN_NAMES[i]}" == "$base" ]]; then
        echo "Error: $base is registered twice (as ${TOKEN_KEYS[i]} and as $key)" >&2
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

: "${YOLO_SANDBOX_EXEC:?must be set}"
: "${YOLO_JQ:?must be set}"
: "${YOLO_CUSTOM_PROMPT:?must be set}"
: "${YOLO_SANDBOX_ENTRYPOINT:?must be set}"

# YOLO_MANAGED_CONFIG_HOME optionally supplies managed assets for named profiles.
# An empty profile preserves each agent's native home-directory defaults.
PROFILE=""
# Host-side profile management (`--list-profiles`, `--delete-profile NAME`,
# `--copy-sessions AGENT:SRC:DST`):
# runs instead of launching the sandbox. Empty means launch normally.
PROFILE_ACTION=""
DELETE_PROFILE_NAME=""
# --purge makes --delete-profile remove the profile instead of backing it up.
PURGE_PROFILE=0
# --copy-sessions AGENT:SRC:DST, validated in copy_sessions.
COPY_SESSIONS_SPEC=""
UNSAFE_SHARE_HOME=0
# Applied only to the child; explicit pairs override profile-derived values.
ENV_PAIRS=()
SESSION_ENV_PAIRS=()
SANDBOX_PACKAGE_ENV_PAIRS=()
SOCKET_ENV_PAIRS=()
BUILTIN_RO_PATHS=("${HOME}/.agents")
# Ad-hoc `--ro PATH` / `--rw PATH` grants given on the CLI, kept in submission
# order and rendered after every declarative grant: Seatbelt is last-match-wins.
CLI_PATH_GRANTS=()
CLEANUP_FILES=()
CLIP_PROXY_DIR=""
CLIP_BROKER_PID=""
CLIP_BROKER_SOCKET=""
CLIP_ORIGIN_SOCKET=""
CLIP_SHIM_DIR=""
CLIP_BOUND_PANE=""
PODMAN_SOCKET=""
# Feature suppression: --disable=TAG is repeatable and comma-separated.
# shellcheck disable=SC2034
DISABLE_TAGS=()
# Feature activation: --enable=TAG (same syntax) turns on a feature that is OFF
# by default. Prompt fragments and pre-start hooks are on by default, so on
# Darwin --enable currently only feeds tag_active for future opt-in features;
# --disable always wins over --enable for the same tag.
# shellcheck disable=SC2034
ENABLE_TAGS=()
# shellcheck source=/dev/null
source "$YOLO_CUSTOM_PROMPT"

cleanup_yolo_broker() {
  if [[ -n "$CLIP_BROKER_PID" ]]; then
    kill "$CLIP_BROKER_PID" 2>/dev/null || true
    wait "$CLIP_BROKER_PID" 2>/dev/null || true
    CLIP_BROKER_PID=""
  fi
  if [[ -n "$CLIP_PROXY_DIR" ]]; then
    if [[ -d "$CLIP_PROXY_DIR" && ! -L "$CLIP_PROXY_DIR" ]]; then
      rm -f -- "$CLIP_PROXY_DIR/sock"
      rmdir -- "$CLIP_PROXY_DIR" 2>/dev/null || true
    fi
    CLIP_PROXY_DIR=""
  fi
}

cleanup_yolo_tempfiles() {
  cleanup_yolo_broker
  local file
  for file in "${CLEANUP_FILES[@]}"; do
    [[ -n "$file" ]] && rm -f -- "$file"
  done
}
trap cleanup_yolo_tempfiles EXIT

validate_env_pair() {
  if [[ ! "$1" =~ ^[A-Za-z_][A-Za-z0-9_]*= ]]; then
    echo "Error: invalid --env value '$1' (expected KEY=VAL; KEY must match ^[A-Za-z_][A-Za-z0-9_]*)" >&2
    exit 1
  fi
}

print_help() {
  cat <<'EOF'
yolo — LLM tool launcher inside a macOS Seatbelt sandbox.

Usage: yolo-darwin [FLAGS...] <claude|codex|pi|agy|shell|cmd> [args...]
       yolo-darwin --list-profiles
       yolo-darwin --delete-profile NAME [--purge]
       yolo-darwin --copy-sessions AGENT:SRC:DST

Flags (must precede the subcommand):
  -p, --profile NAME     Use isolated config namespace ~/.config/yolo/NAME
                         (default: agents read their native home directories).
      --disable=TAG      Drop configured path grants, prompt fragments and
                         pre-start hooks carrying TAG (repeatable, comma-separated).
      --enable=TAG       Turn on a feature that is off by default (repeatable,
                         comma-separated).
                         Known tags: codex-config (give codex a writable
                         config.toml with $PWD trust and file credential
                         stores written in, instead of -c overrides).
                         --disable=TAG wins over --enable=TAG.
      --ro PATH          Grant ad-hoc read-only access to PATH (repeatable;
                         skipped if missing).
      --rw PATH          Grant ad-hoc read-write access to PATH (repeatable;
                         skipped if missing).
      --env KEY=VAL      Set an env var inside the sandbox (repeatable). A
                         registered token variable (NAME_TOKEN, NAME_TOKEN_FILE
                         of validatedSessionVariables) is refused: set it in
                         yolo's own environment instead. So are the launcher's
                         YOLO_SECRETS_FILE, YOLO_SANDBOX_HOOKS_FILE and
                         YOLO_SANDBOX_TRACE.
      --unsafe-share-home  Allow running with $PWD == $HOME (grants all of $HOME
                         read-write; refused by default).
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
  claude | codex | pi | agy  Launch the named coding agent (bypass approvals).
  shell                  Interactive shell inside the sandbox.
  cmd <program> [args…]  Run an arbitrary command inside the sandbox.

The current working directory ($PWD) is always granted read-write. Additional
paths, packages, environment variables, secrets, and hooks can be configured
declaratively through smind.hm.dev.llm.yolo.*.
Other inherited host environment variables are cleared; use --env or
declarative session/secret variables to pass them explicitly.
EOF
}

if [[ -n "${YOLO_SANDBOX_BIN:-}" ]]; then
  SANDBOX_PACKAGE_ENV_PAIRS+=("PATH=$YOLO_SANDBOX_BIN:$PATH")
fi

# With tokens registered, an argument may carry one (it is refused below):
# the flags are parsed untraced.
[[ ${#CAPTURED_NAMES[@]} -eq 0 ]] || credential_section
while [[ $# -gt 0 ]]; do
  case "$1" in
    --profile|-p)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "Error: $1 requires a profile name" >&2; exit 1
      fi
      PROFILE="$2"; shift 2 ;;
    --list-profiles) PROFILE_ACTION="list"; shift ;;
    --delete-profile)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "Error: $1 requires a profile name" >&2; exit 1
      fi
      PROFILE_ACTION="delete"; DELETE_PROFILE_NAME="$2"; shift 2 ;;
    --purge) PURGE_PROFILE=1; shift ;;
    --copy-sessions)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "Error: $1 requires AGENT:SRC:DST" >&2; exit 1
      fi
      PROFILE_ACTION="copy-sessions"; COPY_SESSIONS_SPEC="$2"; shift 2 ;;
    --disable=*)
      IFS=',' read -ra _dtags <<< "${1#*=}"
      DISABLE_TAGS+=("${_dtags[@]}")
      shift ;;
    --enable=*)
      IFS=',' read -ra _etags <<< "${1#*=}"
      ENABLE_TAGS+=("${_etags[@]}")
      shift ;;
    --ro|--rw)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "Error: $1 requires a path" >&2; exit 1
      fi
      CLI_PATH_GRANTS+=("${1#--}"$'\t'"$2"); shift 2 ;;
    --unsafe-share-home) UNSAFE_SHARE_HOME=1; shift ;;
    --env)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "Error: $1 requires a KEY=VAL argument" >&2; exit 1
      fi
      validate_env_pair "$2"
      case "${2%%=*}" in
        YOLO_SECRETS_FILE|YOLO_SANDBOX_HOOKS_FILE|YOLO_SANDBOX_TRACE)
          echo "Error: --env cannot set ${2%%=*}: the launcher hands it to the sandbox itself" >&2
          exit 1 ;;
      esac
      ENV_PAIRS+=("$2"); shift 2 ;;
    -h|--help) print_help; exit 0 ;;
    -*) echo "Unknown flag: $1" >&2; echo "Try 'yolo --help'." >&2; exit 1 ;;
    *) break ;;
  esac
done
[[ ${#CAPTURED_NAMES[@]} -eq 0 ]] || end_credential_section

# Tag state helpers, mirroring the Linux wrapper: a built-in feature asks
# `tag_active TAG on|off` with its default state, --disable=TAG always wins, and
# --enable=TAG only matters for a default-off feature.
is_disabled() {
  local _t
  for _t in "${DISABLE_TAGS[@]}"; do
    [[ "$_t" == "$1" ]] && return 0
  done
  return 1
}

is_enabled() {
  local _t
  for _t in "${ENABLE_TAGS[@]}"; do
    [[ "$_t" == "$1" ]] && return 0
  done
  return 1
}

tag_active() {
  is_disabled "$1" && return 1
  [[ "$2" == "on" ]] && return 0
  is_enabled "$1"
}

# Profile names map directly to paths under ~/.config/yolo.
valid_profile_name() {
  [[ "$1" =~ ^[A-Za-z0-9._-]+$ && "$1" != "." && "$1" != ".." ]]
}
if [[ -n "$PROFILE" ]] && ! valid_profile_name "$PROFILE"; then
  echo "Error: invalid profile name '$PROFILE' (allowed: letters, digits, '.', '_', '-'; not '.' or '..')" >&2
  exit 1
fi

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
    echo "Error: invalid profile name '$_name' (allowed: letters, digits, '.', '_', '-'; not '.' or '..')" >&2
    exit 1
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

# An agent's home inside a named profile: CLAUDE_CONFIG_DIR, CODEX_HOME and
# PI_CODING_AGENT_DIR point straight at these (see PROFILE_ENV_PAIRS).
agent_home() {
  printf '%s/%s/%s' "$PROFILES_ROOT" "$1" "$2"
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
    *) echo "Error: --copy-sessions expects AGENT:SRC:DST with AGENT one of claude, codex, pi (got '$_spec')" >&2; exit 1 ;;
  esac
  if [[ -z "$_dst" || -n "$_extra" ]]; then
    echo "Error: --copy-sessions expects AGENT:SRC:DST (got '$_spec')" >&2
    exit 1
  fi
  for _name in "$_src" "$_dst"; do
    if ! valid_profile_name "$_name"; then
      echo "Error: invalid profile name '$_name' in --copy-sessions $_spec" >&2
      exit 1
    fi
    if [[ ! -d "$PROFILES_ROOT/$_name" ]]; then
      echo "Error: profile '$_name' does not exist ($PROFILES_ROOT/$_name)" >&2
      exit 1
    fi
  done
  if [[ "$_src" == "$_dst" ]]; then
    echo "Error: --copy-sessions $_spec copies a profile onto itself" >&2
    exit 1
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
  echo "Error: --purge only applies to --delete-profile" >&2
  exit 1
fi
if [[ -n "$PROFILE_ACTION" ]]; then
  if [[ $# -gt 0 ]]; then
    echo "Error: --list-profiles/--delete-profile/--copy-sessions take no subcommand (got '$1')" >&2
    exit 1
  fi
  case "$PROFILE_ACTION" in
    list) list_profiles ;;
    delete) delete_profile "$DELETE_PROFILE_NAME" ;;
    copy-sessions) copy_sessions "$COPY_SESSIONS_SPEC" ;;
  esac
  exit 0
fi

# Resolve symlinks portably; stock macOS does not provide `readlink -f`.
_canonicalize() { (cd -P -- "$1" 2>/dev/null && printf '%s\001' "$PWD") || printf '%s\001' "$1"; }
_pwd_real="$(_canonicalize "${PWD}")"
_pwd_real="${_pwd_real%$'\001'}"
_home_real="$(_canonicalize "${HOME}")"
_home_real="${_home_real%$'\001'}"
if [[ "$_pwd_real" == "$_home_real" && $UNSAFE_SHARE_HOME -ne 1 ]]; then
  echo "Error: refusing to run yolo-darwin from \$HOME ($_home_real)." >&2
  echo "       \$PWD is bound read-write into the sandbox, so this would expose your" >&2
  echo "       entire home directory (credentials, keys, history) and defeat profile" >&2
  echo "       isolation. cd into a project subdirectory, or pass --unsafe-share-home" >&2
  echo "       to override." >&2
  exit 1
fi

if [[ $# -eq 0 ]]; then
  print_help >&2
  exit 1
fi

SUBCMD="$1"; shift
CMD_ARGS=("$@")

case "$SUBCMD" in
  claude|codex|pi|agy|shell) ;;
  cmd)
    if [[ ${#CMD_ARGS[@]} -eq 0 ]]; then
      echo "Usage: yolo-darwin [flags...] cmd <program> [args...]" >&2
      exit 1
    fi
    ;;
  *)
    echo "Unknown tool: $SUBCMD" >&2
    echo "Supported: claude, codex, pi, agy, shell, cmd" >&2
    exit 1
    ;;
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
        echo "Error: the configuration of profile '$PROFILE' lacks: $missing" >&2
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
# here, early; the token files are read after the host pre-start hooks (one
# may create them), when the credentials are composed. A registered name and
# its _FILE partner reach the sandbox only this way: --env, sessionVariables
# (YOLO_SESSION_VARS) and secretSessionVariables (YOLO_SECRET_VARS) cannot set
# them.
TOKEN_SANDBOX_VARS=()
TOKEN_VALUES=()
check_registered_token_sources() {
  credential_section
  local +x i name pair channel line
  for i in "${!TOKEN_NAMES[@]}"; do
    for name in "${TOKEN_NAMES[i]}" "${TOKEN_NAMES[i]}_FILE"; do
      for pair in "${!ENV_PAIRS[@]}"; do
        if [[ "${ENV_PAIRS[pair]%%=*}" == "$name" ]]; then
          echo "Error: --env cannot set the registered token variable $name; set ${TOKEN_NAMES[i]} or ${TOKEN_NAMES[i]}_FILE in yolo's environment instead" >&2
          exit 1
        fi
      done
      for channel in YOLO_SESSION_VARS YOLO_SECRET_VARS; do
        while IFS= read -r line; do
          if [[ "${line%%=*}" == "$name" ]]; then
            echo "Error: $name is a registered token variable; $channel cannot set it" >&2
            exit 3
          fi
        done <<< "${!channel:-}"
      done
    done
  done
  end_credential_section
}
check_registered_token_sources

if [[ -n "${YOLO_SESSION_VARS:-}" ]]; then
  while IFS= read -r _session_pair; do
    [[ -z "$_session_pair" ]] && continue
    validate_env_pair "$_session_pair"
    SESSION_ENV_PAIRS+=("$_session_pair")
  done <<< "$YOLO_SESSION_VARS"
fi

# Each registration's resolver, the runtime-token helper, receives only that
# registration's own sources. Results wait in arrays: the token for a
# literal-mode key, the selected file path for a file-mode key. Called inside
# the composition's credential section.
resolve_registered_tokens() {
  local +x i helper
  helper="${YOLO_RUNTIME_TOKEN_HELPER:-$(dirname "${BASH_SOURCE[0]}")/../../lib/runtime-token.sh}"
  for i in "${!TOKEN_NAMES[@]}"; do
    if ! TOKEN_VALUES[i]="$(
      if [[ -n "${TOKEN_LITERALS[i]}" ]]; then export "${TOKEN_NAMES[i]}=${TOKEN_LITERALS[i]}"; fi
      if [[ -n "${TOKEN_FILES[i]}" ]]; then export "${TOKEN_NAMES[i]}_FILE=${TOKEN_FILES[i]}"; fi
      exec bash "$helper" "${TOKEN_NAMES[i]}" "${TOKEN_FALLBACKS[i]}"
    )"; then
      exit 3
    fi
    if [[ "${TOKEN_KEYS[i]}" == *_TOKEN_FILE && -z "${TOKEN_LITERALS[i]}" ]]; then
      TOKEN_VALUES[i]="${TOKEN_FILES[i]:-${TOKEN_FALLBACKS[i]}}"
      if [[ "${TOKEN_VALUES[i]}" != /* || "${TOKEN_VALUES[i]}" == *$'\n'* ]]; then
        echo "Error: ${TOKEN_KEYS[i]}: runtime token file path must be absolute and single-line" >&2
        exit 3
      fi
      TOKEN_SANDBOX_VARS[i]="${TOKEN_KEYS[i]}"
    else
      TOKEN_SANDBOX_VARS[i]="${TOKEN_NAMES[i]}"
    fi
  done
  unset TOKEN_LITERALS TOKEN_FILES
}

profile_dir() { printf '%s/%s/%s' "${PROFILES_ROOT}" "${PROFILE}" "$1"; }

# PI_CODING_AGENT_DIR relocates pi's entire per-user state for named profiles;
# leaving these variables unset preserves native defaults for the empty profile.
PROFILE_ENV_PAIRS=()
if [[ -n "$PROFILE" ]]; then
  CLAUDE_CONFIG_DIR="$(profile_dir claude)"
  CODEX_HOME="$(profile_dir codex)"
  PI_PROFILE_DIR="$(profile_dir pi)"
  mkdir -p "$CLAUDE_CONFIG_DIR" "$CODEX_HOME" "$PI_PROFILE_DIR"
  chmod 700 "$CLAUDE_CONFIG_DIR" "$CODEX_HOME" "$PI_PROFILE_DIR"
  PROFILE_ENV_PAIRS+=("CLAUDE_CONFIG_DIR=$CLAUDE_CONFIG_DIR" "CODEX_HOME=$CODEX_HOME" "PI_CODING_AGENT_DIR=$PI_PROFILE_DIR")
else
  PI_PROFILE_DIR="${HOME}/.pi"
fi

# Seatbelt profile rendering
_sb_escape() {
  local p="$1" LC_ALL=C
  if [[ "$p" == *[[:cntrl:]]* ]]; then
    echo "Error: control character in Seatbelt path" >&2
    return 1
  fi
  p="${p//\\/\\\\}"
  p="${p//\"/\\\"}"
  printf '%s' "$p"
}

_logical_absolute_path() {
  local path="$1" dir base
  [[ "$path" == /* ]] || path="$PWD/$path"
  while [[ "$path" != "/" && "$path" == */ ]]; do path="${path%/}"; done
  if [[ "$path" == "/" ]]; then
    printf /
    return
  fi
  dir="${path%/*}"
  base="${path##*/}"
  [[ -n "$dir" ]] || dir="/"
  (cd -P -- "$dir" && printf '%s/%s' "${PWD%/}" "$base")
}

_read_realpath() {
  local p
  p="$(realpath -- "$1" && printf '\001')" || return 1
  p="${p%$'\n\001'}"
  [[ "$p" == /* ]] && _sb_escape "$p" >/dev/null || return 1
  printf '%s' "$p"
}

_clip_socket_fits() {
  local path="$1/yolo-clip.XXXXXX/sock" LC_ALL=C
  [[ "$path" != *,* && ${#path} -le 103 ]]
}

_clip_temp_root() {
  local raw="${TMPDIR:-/tmp}" root os_tmp canonical_os_tmp mode
  [[ "$raw" == /* ]] && root="$(_read_realpath "$raw")" || return 1
  if ! _clip_socket_fits "$root"; then
    [[ "$OSTYPE" == darwin* ]] || return 1
    os_tmp="$(getconf DARWIN_USER_TEMP_DIR)" && canonical_os_tmp="$(_read_realpath "$os_tmp")" || return 1
    [[ "$root" == "$canonical_os_tmp" ]] || return 1
    root="$(_read_realpath /private/tmp)" && _clip_socket_fits "$root" || return 1
  fi
  [[ -d "$root" && -w "$root" ]] || return 1
  if [[ "$root" == /private/tmp || "$root" == /tmp ]]; then
    [[ -k "$root" ]] || return 1
  else
    [[ -O "$root" ]] || return 1
    mode="$(stat -c '%a' "$root" 2>/dev/null || stat -f '%Lp' "$root")" || return 1
    [[ "$mode" =~ ^[0-7]{3,4}$ ]] && (( (8#$mode & 0022) == 0 )) || return 1
  fi
  printf '%s' "$root"
}

start_clipboard_broker() {
  local root listen shim tmux_tail="${TMUX:-}" server_pid
  local -a pane_args=()
  [[ -n "$CLIP_ORIGIN_SOCKET" ]] || return 0
  [[ "${YOLO_CLIPBOARD_PROXY:-}" == /* && -x "$YOLO_CLIPBOARD_PROXY" &&
     "${YOLO_TMUX:-}" == /* && -x "$YOLO_TMUX" &&
     "${YOLO_CLIPBOARD_SHIM_DIR:-}" == /* ]] || return 0
  shim="$YOLO_CLIPBOARD_SHIM_DIR"
  [[ -x "$shim/tmux" ]] || return 0
  if ! root="$(_clip_temp_root)" || ! CLIP_PROXY_DIR="$(umask 077; mktemp -d "${root%/}/yolo-clip.XXXXXX")"; then
    echo "warning: no suitable temporary directory for yolo clipboard broker; clipboard disabled" >&2
    return 0
  fi
  listen="$CLIP_PROXY_DIR/sock"
  tmux_tail="${tmux_tail#*,}"
  server_pid="${tmux_tail%%,*}"
  if [[ "${YOLO_ALLOW_TMUX_WINDOW_QUERY:-0}" == 1 && "${TMUX_PANE:-}" =~ ^%[0-9]+$ &&
    "$tmux_tail" == *,* && "$server_pid" =~ ^[123456789][0123456789]{0,9}$ ]] &&
    (( 10#$server_pid <= 2147483647 )); then
    pane_args=(--tmux-pane "$TMUX_PANE" --tmux-server-pid "$server_pid")
  fi
  "$YOLO_CLIPBOARD_PROXY" broker --listen "$listen" --tmux-socket "$CLIP_ORIGIN_SOCKET" \
    --tmux "$YOLO_TMUX" "${pane_args[@]}" </dev/null >/dev/null 2>&1 &
  CLIP_BROKER_PID=$!
  local attempts
  for ((attempts = 0; attempts < 100; attempts++)); do
    kill -0 "$CLIP_BROKER_PID" 2>/dev/null || break
    if [[ -S "$listen" ]] &&
      YOLO_CLIPBOARD_SOCK="$listen" "$YOLO_CLIPBOARD_PROXY" client probe </dev/null >/dev/null 2>&1 &&
      kill -0 "$CLIP_BROKER_PID" 2>/dev/null; then
      CLIP_BROKER_SOCKET="$listen"
      CLIP_SHIM_DIR="$shim"
      CLIP_BOUND_PANE="${pane_args[1]:-}"
      return 0
    fi
    sleep 0.05
  done
  echo "warning: yolo clipboard broker did not become ready; clipboard disabled" >&2
  cleanup_yolo_broker
}

prepare_socket_policy() {
  local host_tmux="${TMUX:-}" canonical
  host_tmux="${host_tmux%%,*}"
  if [[ "$host_tmux" == /* && -S "$host_tmux" ]] &&
    canonical="$(_read_realpath "$host_tmux")" && [[ -S "$canonical" ]]; then
    CLIP_ORIGIN_SOCKET="$canonical"
  fi
  if [[ -n "${YOLO_PODMAN_SOCKET_PATH:-}" && -n "${YOLO_PODMAN_SOCKET_URI:-}" ]]; then
    if canonical="$(_read_realpath "$YOLO_PODMAN_SOCKET_PATH")" && [[ -S "$canonical" ]] &&
      [[ "$canonical" != "$CLIP_ORIGIN_SOCKET" && ! "$canonical" -ef "$host_tmux" ]]; then
      PODMAN_SOCKET="$canonical"
      SOCKET_ENV_PAIRS+=("DOCKER_HOST=unix://$PODMAN_SOCKET" "CONTAINER_HOST=unix://$PODMAN_SOCKET")
    else
      echo "warning: podsvc-llm Podman socket not available, skipping bind: $YOLO_PODMAN_SOCKET_PATH" >&2
    fi
  fi
  start_clipboard_broker
}

_render_parent_metadata_grant() {
  local path="$1" parent esc_parent
  parent="${path%/*}"
  printf '(allow file-read-metadata\n'
  while [[ -n "$parent" && "$parent" != "/" ]]; do
    esc_parent="$(_sb_escape "$parent")" || return 1
    printf '    (literal "%s")\n' "$esc_parent" || return 1
    parent="${parent%/*}"
  done
  printf '    (literal "/"))\n'
}

_render_path_grant() {
  local access="$1" path="$2" esc_path
  esc_path="$(_sb_escape "$path")" || return 1
  _render_parent_metadata_grant "$path" || return 1
  if [[ "$access" == ro ]]; then
    printf '(allow file-read* file-read-metadata\n'
  else
    printf '(allow file-read* file-write* file-write-create file-read-metadata file-ioctl\n'
  fi
  printf '    (literal "%s")\n' "$esc_path"
  printf '    (subpath "%s"))\n' "$esc_path"
}

_queue_path_grant() {
  local access="$1" raw="$2" note="$3" logical canonical
  _sb_escape "$raw" >/dev/null || return 1
  [[ -e "$raw" ]] || return 0
  logical="$(_logical_absolute_path "$raw")" || return 1
  canonical="$(_read_realpath "$logical")" || return 1
  GRANT_ACCESS+=("$access") GRANT_LOGICAL+=("$logical") GRANT_CANONICAL+=("$canonical") GRANT_NOTES+=("$note")
}

prepare_path_grants() {
  GRANT_ACCESS=() GRANT_LOGICAL=() GRANT_CANONICAL=() GRANT_NOTES=()
  local path i grant
  for path in "${BUILTIN_RO_PATHS[@]}"; do
    _queue_path_grant ro "$path" '' || return 1
  done
  if [[ -n "${YOLO_MOUNTS_JSON:-}" && "$YOLO_MOUNTS_JSON" != '[]' ]]; then
    # shellcheck source=/dev/null
    source "${YOLO_MOUNT_HELPERS:?must be set for configured mounts}" || return 1
    load_mounts || return 1
    for i in "${!MOUNT_PATHS[@]}"; do
      [[ "${MOUNT_ACCESS[i]}" != device ]] || continue
      _queue_path_grant "${MOUNT_ACCESS[i]}" "${MOUNT_PATHS[i]}" "${MOUNT_INSTRUCTIONS[i]}" || return 1
    done
  fi
  for grant in "${CLI_PATH_GRANTS[@]}"; do
    _queue_path_grant "${grant%%$'\t'*}" "${grant#*$'\t'}" '' || return 1
  done
}

_render_configured_path_grants() {
  local i access logical canonical
  for i in "${!GRANT_ACCESS[@]}"; do
    access="${GRANT_ACCESS[i]}" logical="${GRANT_LOGICAL[i]}" canonical="${GRANT_CANONICAL[i]}"
    printf '\n;; Explicit %s grant\n' "$access" || return 1
    _render_path_grant "$access" "$logical" || return 1
    if [[ "$canonical" != "$logical" ]]; then
      _render_path_grant "$access" "$canonical" || return 1
    fi
  done
}

build_mount_notes() {
  local i later pin canonical fragment notes=""
  for i in "${!GRANT_NOTES[@]}"; do
    [[ -n "${GRANT_NOTES[i]}" ]] || continue
    canonical="${GRANT_CANONICAL[i]}"
    for ((later = i + 1; later < ${#GRANT_NOTES[@]}; later++)); do
      # An additive read grant does not replace an earlier write grant.
      [[ "${GRANT_ACCESS[i]}" != rw || "${GRANT_ACCESS[later]}" == rw ]] || continue
      mount_covers "${GRANT_CANONICAL[later]}" "$canonical" && continue 2
    done
    for pin in "$CLIP_ORIGIN_SOCKET" "$CLIP_PROXY_DIR" "$PODMAN_SOCKET"; do
      [[ -n "$pin" ]] && mount_covers "$pin" "$canonical" && continue 2
    done
    fragment="$(mount_instruction "${GRANT_ACCESS[i]}" "${GRANT_LOGICAL[i]}" "${GRANT_NOTES[i]}")" || return 1
    notes+="${notes:+$'\n\n'}$fragment"
  done
  printf '%s' "$notes"
}

_render_pinned_path() {
  local path="$1" kind="$2" esc_path parent esc_parent
  esc_path="$(_sb_escape "$path")" || return 1
  printf '(deny file-write*\n    (literal "%s")' "$esc_path" || return 1
  if [[ "$kind" == dir ]]; then
    printf '\n    (subpath "%s")' "$esc_path" || return 1
  fi
  printf ')\n' || return 1
  parent="${path%/*}"
  if [[ -n "$parent" && "$parent" != / ]]; then
    printf '(deny file-write-unlink file-write-create\n' || return 1
    while [[ -n "$parent" && "$parent" != / ]]; do
      esc_parent="$(_sb_escape "$parent")" || return 1
      printf '    (literal "%s")' "$esc_parent" || return 1
      parent="${parent%/*}"
      [[ -z "$parent" || "$parent" == / ]] || printf '\n' || return 1
    done
    printf ')\n' || return 1
  fi
}

_render_socket_policy() {
  local socket esc_socket
  [[ -z "$CLIP_ORIGIN_SOCKET" ]] || _render_pinned_path "$CLIP_ORIGIN_SOCKET" socket || return 1
  [[ -z "$CLIP_PROXY_DIR" ]] || _render_pinned_path "$CLIP_PROXY_DIR" dir || return 1
  [[ -z "$PODMAN_SOCKET" ]] || _render_pinned_path "$PODMAN_SOCKET" socket || return 1
  printf '\n(deny network-outbound (regex #".+"))\n' || return 1
  printf '(allow network-outbound (literal "/private/var/run/mDNSResponder"))\n' || return 1
  for socket in "$CLIP_BROKER_SOCKET" "$PODMAN_SOCKET"; do
    [[ -n "$socket" ]] || continue
    esc_socket="$(_sb_escape "$socket")" || return 1
    _render_parent_metadata_grant "$socket" || return 1
    printf '(allow file-read* (literal "%s"))\n' "$esc_socket" || return 1
    printf '(allow network-outbound (literal "%s"))\n' "$esc_socket" || return 1
  done
}

# `--use-profile` replaces the tool's built-in policy, so prepend the pinned
# tool's current noread profile instead of maintaining a copy here.
_render_base() {
  local base
  if ! base="$("$YOLO_SANDBOX_EXEC" --write-base-profile /dev/stdout)" || [[ -z "$base" ]]; then
    echo "Error: '$YOLO_SANDBOX_EXEC --write-base-profile' failed to produce the sandbox base profile." >&2
    return 1
  fi
  printf '%s\n' "$base"
}

# Emits yolo's policy fragment after the base. Seatbelt uses last-match-wins,
# so broad denies precede the active-profile grant. HOME remains a runtime
# parameter while literal PWD keeps this fragment deterministic for testing.
_render_yolo_rules() {
  local name="$1" pwd_dir="$2"
  local esc_pwd label
  esc_pwd="$(_sb_escape "$pwd_dir")" || return 1
  if [[ -n "$name" ]]; then label="$name"; else label="(default)"; fi

  printf ';; yolo-darwin rules appended after claude-code-sandbox noread.sb.\n'
  printf ';; Profile: %s\n' "$label"
  printf ';; Outbound pathname sockets require an exact allow below.\n\n'
  printf ';; Grant PWD, shared cache, and native homes for the default profile.\n'
  printf '(allow file-read* file-write* file-write-create file-read-metadata file-ioctl\n'
  printf '    (subpath "%s")\n' "$esc_pwd"
  printf '    (subpath (string-append (param "HOME_DIR") "/.cache"))\n'
  if [[ -z "$name" ]]; then
    printf '    ;; default profile: the agents'"'"' real home config dirs\n'
    printf '    (subpath (string-append (param "HOME_DIR") "/.claude"))\n'
    printf '    (literal (string-append (param "HOME_DIR") "/.claude.json"))\n'
    printf '    (literal (string-append (param "HOME_DIR") "/.claude.json.backup"))\n'
    printf '    (subpath (string-append (param "HOME_DIR") "/.codex"))\n'
    printf '    (subpath (string-append (param "HOME_DIR") "/.pi"))\n'
  fi
  printf ')\n\n'

  printf ';; Deny every named profile before re-granting the active one.\n'
  printf '(deny file-read* file-write* file-write-create\n'
  printf '    (subpath (string-append (param "HOME_DIR") "/.config/yolo")))\n'

  if [[ -n "$name" ]]; then
    printf '\n'
    printf ';; Override base grants to native agent homes for named profiles.\n'
    printf ';; Shared HM assets are copied into the active profile before launch.\n'
    printf '(deny file-read* file-write* file-write-create\n'
    printf '    (subpath (string-append (param "HOME_DIR") "/.claude"))\n'
    printf '    (literal (string-append (param "HOME_DIR") "/.claude.json"))\n'
    printf '    (literal (string-append (param "HOME_DIR") "/.claude.json.backup"))\n'
    printf '    (subpath (string-append (param "HOME_DIR") "/.codex"))\n'
    printf '    (subpath (string-append (param "HOME_DIR") "/.gemini"))\n'
    printf '    (subpath (string-append (param "HOME_DIR") "/.pi"))\n'
    printf '    (subpath (string-append (param "HOME_DIR") "/Library/Caches/claude-cli-nodejs")))\n'
    printf '\n'
    printf ';; Re-grant active profile "%s" last; siblings remain denied.\n' "$name"
    printf ';; Ancestor grants let realpath/canonicalize traverse to the profile.\n'
    printf '(allow file-read-metadata\n'
    printf '    (literal "/Users")\n'
    printf '    (literal (param "HOME_DIR")))\n'
    printf '(allow file-read*\n'
    printf '    (literal (string-append (param "HOME_DIR") "/.config"))\n'
    printf '    (literal (string-append (param "HOME_DIR") "/.config/yolo"))\n'
    printf '    (literal (string-append (param "HOME_DIR") "/.config/yolo/%s")))\n' "$name"
    printf '(allow file-read* file-write* file-write-create file-read-metadata file-ioctl\n'
    printf '    ;; literal roots are required by realpath/canonicalize; subpath covers descendants\n'
    printf '    (literal (string-append (param "HOME_DIR") "/.config/yolo/%s/claude"))\n' "$name"
    printf '    (subpath (string-append (param "HOME_DIR") "/.config/yolo/%s/claude"))\n' "$name"
    printf '    (literal (string-append (param "HOME_DIR") "/.config/yolo/%s/codex"))\n' "$name"
    printf '    (subpath (string-append (param "HOME_DIR") "/.config/yolo/%s/codex"))\n' "$name"
    printf '    (literal (string-append (param "HOME_DIR") "/.config/yolo/%s/pi"))\n' "$name"
    printf '    (subpath (string-append (param "HOME_DIR") "/.config/yolo/%s/pi")))\n' "$name"
  fi
  printf '\n'
  printf ';; Override the base grant to the shared MCP registry: no sandboxed agent\n'
  printf ';; reads it (pi uses its own agent/mcp.json). Configured grants may re-grant.\n'
  printf '(deny file-read*\n'
  printf '    (subpath (string-append (param "HOME_DIR") "/.config/mcp")))\n'
  _render_configured_path_grants || return 1
  _render_socket_policy
}

render_sandbox_profile() {
  local name="$1" pwd_dir="$2"
  _render_base || return 1
  printf '\n' || return 1
  _render_yolo_rules "$name" "$pwd_dir"
}

# Materialize the immutable HM config as a writable file. File-backed
# credentials keep named profiles out of the shared macOS Keychain, while
# persisted PWD trust avoids Codex prompting on every launch.
# Named profiles cannot read the native ~/.codex, so their CODEX_HOME carries a
# plain copy of the main config, regenerated each launch to track HM changes.
mirror_codex_config() {
  local out_file="$1" base_file="$2" tmp
  [[ -e "$base_file" ]] || return 0
  mkdir -p "$(dirname "$out_file")"
  tmp="$(mktemp)"
  cat -- "$base_file" > "$tmp"
  rm -f "$out_file"
  mv -- "$tmp" "$out_file"
  chmod u+w "$out_file"
}

# codex shows its directory-trust screen whenever the merged config has no
# projects."<cwd>".trust_level, and file credential stores keep named profiles
# out of the shared macOS Keychain. -c supplies both per launch without
# touching config.toml; -c splits dotted keys without honouring quotes, so the
# path goes inside an inline-table value (parsed as TOML) instead of the key.
toml_basic_string() {
  local _s="$1"
  _s="${_s//\\/\\\\}"
  _s="${_s//\"/\\\"}"
  printf '"%s"' "$_s"
}
CODEX_LAUNCH_ARGS=(
  -c "projects={$(toml_basic_string "$PWD")={trust_level=\"trusted\"}}"
  -c 'cli_auth_credentials_store="file"'
  -c 'mcp_oauth_credentials_store="file"'
)

# --enable=codex-config: materialize a writable config.toml with the same
# settings persisted, so codex can also save its own config edits.
ensure_codex_config() {
  local out_file="$1" base_file="$2" trusted_dir="$3"
  local trust_header tmp
  trust_header="[projects.\"${trusted_dir}\"]"

  # Regenerated on every launch, deliberately: an earlier revision skipped the
  # rewrite once out_file already carried the trust table and both credential
  # keys, which froze a named profile's config at whatever the base held the
  # first time that profile entered the directory. Copying forward each launch
  # keeps the profile tracking ~/.codex/config.toml, which a home-manager
  # activation restores to the declarative content by re-creating the store
  # symlink.
  mkdir -p "$(dirname "$out_file")"
  tmp="$(mktemp)"
  # Read through the HM symlink before replacing an in-place base file.
  [[ -e "$base_file" ]] && cat -- "$base_file" > "$tmp" 2>/dev/null

  # These keys must precede all TOML tables or they inherit the last table.
  # Existing keys remain untouched to avoid duplicate-key parse failures.
  if ! grep -q '^cli_auth_credentials_store[[:space:]]*=' "$tmp" 2>/dev/null; then
    { printf 'cli_auth_credentials_store = "file"\n'; cat -- "$tmp"; } > "${tmp}.new" && mv -- "${tmp}.new" "$tmp"
  fi
  if ! grep -q '^mcp_oauth_credentials_store[[:space:]]*=' "$tmp" 2>/dev/null; then
    { printf 'mcp_oauth_credentials_store = "file"\n'; cat -- "$tmp"; } > "${tmp}.new" && mv -- "${tmp}.new" "$tmp"
  fi

  # TOML table headers are absolute, so a missing project table can append safely.
  grep -qF "$trust_header" "$tmp" 2>/dev/null \
    || printf '\n%s\ntrust_level = "trusted"\n' "$trust_header" >> "$tmp"

  rm -f "$out_file"
  mv -- "$tmp" "$out_file"
  chmod u+w "$out_file"
}

# pi resolves all per-user state below PI_CODING_AGENT_DIR, including the
# built-in MCP registry mcp.json, which is copied in as a shared asset.
PI_SHARED_ASSETS=(settings.json models.json keybindings.json subagents-policy.json historian-defaults.json historian-chronicle-defaults.json compaction-defaults.json blabber.json AGENTS.md APPEND_SYSTEM.md prompts skills extensions mcp.json)
if [[ -n "${YOLO_PI_SHARED_ASSETS:-}" ]]; then
  PI_SHARED_ASSETS=()
  while IFS= read -r asset; do
    [[ -z "$asset" ]] || PI_SHARED_ASSETS+=("$asset")
  done <<< "$YOLO_PI_SHARED_ASSETS"
fi
# Seatbelt cannot bind-mount HM assets, so copy and dereference store symlinks.
profile_asset_matches() {
  local src="$1" dst="$2"
  [[ ! -L "$dst" ]] || return 1
  if [[ -d "$src" ]]; then
    [[ -d "$dst" ]] && diff -qr "$src" "$dst" >/dev/null
  elif [[ -f "$src" ]]; then
    [[ -f "$dst" ]] && cmp -s "$src" "$dst"
  else
    return 1
  fi
}

sync_profile_asset() {
  local src="$1" dst="$2"
  [[ -e "$src" ]] || return 0
  if [[ -e "$dst" || -L "$dst" ]]; then
    profile_asset_matches "$src" "$dst" && return 0
    local backup_index=1 backup
    backup="${dst}.yolobak-${backup_index}"
    while [[ -e "$backup" || -L "$backup" ]]; do
      backup_index=$((backup_index + 1))
      backup="${dst}.yolobak-${backup_index}"
    done
    mv "$dst" "$backup"
  fi
  cp -RL "$src" "$dst"
}

reshare_profile_assets() {
  local agent="$1"
  [[ -z "$PROFILE" ]] && return 0
  local config_home="${YOLO_MANAGED_CONFIG_HOME:-$HOME}"
  local src_dir dst_dir
  local -a assets
  case "$agent" in
    claude) src_dir="${config_home}/.claude";   dst_dir="$CLAUDE_CONFIG_DIR"; assets=(settings.json CLAUDE.md skills plugins commands agents) ;;
    codex)  src_dir="${config_home}/.codex";    dst_dir="$CODEX_HOME";        assets=(AGENTS.md prompts skills) ;;
    pi)     src_dir="${config_home}/.pi/agent"; dst_dir="$PI_PROFILE_DIR";    assets=("${PI_SHARED_ASSETS[@]}") ;;
    *) return 0 ;;
  esac
  mkdir -p "$dst_dir"
  local a src dst
  for a in "${assets[@]}"; do
    src="$src_dir/$a"
    dst="$dst_dir/$a"
    sync_profile_asset "$src" "$dst"
  done
}

prepare_profile_assets() {
  [[ -z "$PROFILE" ]] && return 0
  local config_home="${YOLO_MANAGED_CONFIG_HOME:-$HOME}"
  reshare_profile_assets claude
  reshare_profile_assets codex
  reshare_profile_assets pi
  if tag_active codex-config off; then
    ensure_codex_config "$CODEX_HOME/config.toml" "${config_home}/.codex/config.toml" "$PWD"
  else
    mirror_codex_config "$CODEX_HOME/config.toml" "${config_home}/.codex/config.toml"
  fi
}

# Host pre-start hooks run for agent subcommands only. Hooks are best-effort and
# a hook is omitted when disabled by tags or excluded by its targets.
run_prestart_hooks() {
  [[ -z "${YOLO_PREHOOKS_JSON:-}" ]] && return 0
  local disabled hook
  # shellcheck disable=SC2016
  local hook_filter='.[] | select((.tags - $dis) == .tags) | select((.targets // ["*"]) | index("*") != null or index($target) != null) | .command + "\u0000"'
  disabled="$(disabled_tags_json)" || return 1
  while IFS= read -r -d '' hook; do
    [[ -z "$hook" ]] && continue
    bash -c "$hook" || echo "warning: yolo pre-start hook failed (continuing)" >&2
  done < <(
    printf '%s' "$YOLO_PREHOOKS_JSON" \
      | "$YOLO_JQ" -j --arg target "$SUBCMD" --argjson dis "$disabled" "$hook_filter"
  )
}

# Environment precedence increases from profile, container socket defaults,
# extra-package PATH, and declarative session variables to user --env. Secrets
# load inside Seatbelt after those values, while SMIND_SANDBOXED and
# CLAUDE_CODE_SANDBOXED (Claude Code skips its workspace-trust dialog when set)
# remain non-overridable.
token_stage_failure() {
  echo "Error: $1: cannot stage the credential ($2)" >&2
  exit 3
}

# Credentials are composed after the host pre-start hooks: secretSessionVariables
# and the literal-mode registered tokens as lines of one private environment
# file, file-mode keys as NAME_FILE lines plus a read-only grant of the path.
# Every creation, restriction and write is checked before the handoff is
# recorded; a failure names the variable and stops the launch before any tool
# starts, and the EXIT trap removes what exists. A secret value with a newline
# is refused.
SECRET_TMPFILE=""
secret_line() {
  if [[ -z "$SECRET_TMPFILE" ]]; then
    SECRET_TMPFILE="$(mktemp "${TMPDIR:-/tmp}/yolo-darwin-secrets.XXXXXX")" ||
      token_stage_failure "$1" 'the composed credential file cannot be created'
    CLEANUP_FILES+=("$SECRET_TMPFILE")
    chmod 600 "$SECRET_TMPFILE" ||
      token_stage_failure "$1" 'the composed credential file cannot be restricted'
  fi
  printf '%s=%s\n' "$1" "$2" >> "$SECRET_TMPFILE" ||
    token_stage_failure "$1" 'the composed credential file cannot be written'
}
compose_credentials() {
  credential_section
  local +x line name path value i
  resolve_registered_tokens
  if [[ -n "${YOLO_SECRET_VARS:-}" ]]; then
    while IFS= read -r line; do
      [[ -z "$line" ]] && continue
      name="${line%%=*}"
      path="${line#*=}"
      if [[ -r "$path" ]]; then
        value="$(cat -- "$path")" || token_stage_failure "$name" 'the secret file cannot be read'
        if [[ "$value" == *$'\n'* ]]; then
          echo "Error: $name: a secret value cannot contain a newline" >&2
          exit 3
        fi
        secret_line "$name" "$value"
      else
        echo "warning: secret for $name not readable at $path; skipping" >&2
      fi
    done <<< "$YOLO_SECRET_VARS"
  fi
  for i in "${!TOKEN_SANDBOX_VARS[@]}"; do
    [[ "${TOKEN_SANDBOX_VARS[i]}" == *_FILE ]] && BUILTIN_RO_PATHS+=("${TOKEN_VALUES[i]}")
    secret_line "${TOKEN_SANDBOX_VARS[i]}" "${TOKEN_VALUES[i]%$'\n'}"
  done
  unset TOKEN_VALUES
  end_credential_section
}

prepare_agy_home() {
  AGY_HOME="$HOME"
  if [[ -n "$PROFILE" ]]; then
    local managed="${YOLO_AGY_MANAGED_ASSETS:-}" agent_dir asset path
    agent_dir="$(profile_dir agy)"
    AGY_HOME="$agent_dir/home"
    for path in "${agent_dir%/*}" "$agent_dir" "$AGY_HOME" "$AGY_HOME/.gemini" "$AGY_HOME/.gemini/config" "$AGY_HOME/.config" "$AGY_HOME/.config/antigravity"; do
      if [[ -L "$path" ]]; then
        echo "Error: agy profile directory is a symlink: $path" >&2
        return 1
      fi
    done
    (umask 077; mkdir -p "$AGY_HOME/.gemini/config" "$AGY_HOME/.config/antigravity") || return 1
    for asset in AGENTS.md mcp_config.json skills; do
      [[ -n "$managed" ]] || break
      sync_profile_asset "$managed/$asset" "$AGY_HOME/.gemini/config/$asset" || return 1
    done
    CLI_PATH_GRANTS+=($'rw\t'"$AGY_HOME")
  else
    local gemini="$HOME/.gemini" xdg="$HOME/.config/antigravity"
    (umask 077; mkdir -p "$gemini/antigravity-cli" "$gemini/config" "$xdg") || return 1
    CLI_PATH_GRANTS+=($'rw\t'"$gemini/antigravity-cli" $'rw\t'"$gemini/config" $'rw\t'"$xdg")
    BUILTIN_RO_PATHS+=("$gemini/AGENTS.md" "$gemini/GEMINI.md")
  fi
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

yolo_exec_agent() {
  local subcmd="$1"; shift
  compose_credentials
  prepare_socket_policy
  if ! prepare_path_grants; then
    echo 'Error: could not resolve yolo filesystem grants; not launching' >&2
    return 1
  fi

  # cmd supplies its executable through "$@"; other modes prepend fixed argv.
  local agent_prompt="" mount_notes
  local agent_argv=()
  case "$subcmd" in
    claude) agent_argv=(claude --permission-mode bypassPermissions --dangerously-skip-permissions --disallowed-tools AskUserQuestion) ;;
    codex)  agent_argv=(codex --dangerously-bypass-approvals-and-sandbox --search "${CODEX_LAUNCH_ARGS[@]}") ;;
    pi)     agent_argv=(pi) ;;
    agy)
      build_agy_launch_args "$@" || return 1
      set -- "${AGY_USER_ARGS[@]}"
      # Leave HOME real while Seatbelt is constructed, then redirect the
      # CLI (not the sandbox launcher) and force profile-local Google OAuth.
      local -a agy_env=("HOME=$AGY_HOME" "XDG_CONFIG_HOME=$AGY_HOME/.config")
      [[ -z "$PROFILE" ]] || agy_env+=(AGY_CLI_FORCE_FILE_TOKEN_STORAGE=1)
      agent_argv=(env "${agy_env[@]}" agy "${AGY_LAUNCH_ARGS[@]}")
      ;;
    shell)  agent_argv=("${SHELL:-/bin/sh}") ;;
    cmd)    agent_argv=() ;;
  esac
  if [[ "$subcmd" == claude || "$subcmd" == pi ]]; then
    agent_prompt="$(compose_prompt "$subcmd")" || return 1
    mount_notes="$(build_mount_notes)" || return 1
    [[ -z "$mount_notes" ]] || agent_prompt+="${agent_prompt:+$'\n\n'}$mount_notes"
    [[ -z "$agent_prompt" ]] || agent_argv+=(--append-system-prompt "$agent_prompt")
  fi

  local secret_tmpfile="" sandbox_hooks_tmpfile=""
  local disabled_hooks composed_hooks
  # shellcheck disable=SC2016
  local sandbox_hook_filter='.[] | select((.tags - $dis) == .tags) | select((.targets // ["*"]) | index("*") != null or index($target) != null) | .command + "\n"'
  local -a entrypoint_env=()
  secret_tmpfile="$SECRET_TMPFILE"
  [[ -z "$secret_tmpfile" ]] || entrypoint_env+=("YOLO_SECRETS_FILE=$secret_tmpfile")

  local selected_sandbox_hooks_json=""
  case "$subcmd" in
    claude|codex|pi|agy) selected_sandbox_hooks_json="${YOLO_SANDBOX_HOOKS_JSON:-}" ;;
    shell) selected_sandbox_hooks_json="${YOLO_SHELL_HOOKS_JSON:-}" ;;
    cmd) selected_sandbox_hooks_json="${YOLO_CMD_HOOKS_JSON:-}" ;;
  esac
  if [[ -n "$selected_sandbox_hooks_json" ]]; then
    disabled_hooks="$(disabled_tags_json)" || return 1
    composed_hooks="$(
      printf '%s' "$selected_sandbox_hooks_json" \
        | "$YOLO_JQ" -j --arg target "$SUBCMD" --argjson dis "$disabled_hooks" "$sandbox_hook_filter"
    )"
    if [[ -n "$composed_hooks" ]]; then
      sandbox_hooks_tmpfile="$(mktemp "${TMPDIR:-/tmp}/yolo-darwin-hooks.XXXXXX")"
      chmod 600 "$sandbox_hooks_tmpfile"
      printf '%s\n' "$composed_hooks" > "$sandbox_hooks_tmpfile"
      CLEANUP_FILES+=("$sandbox_hooks_tmpfile")
      entrypoint_env+=("YOLO_SANDBOX_HOOKS_FILE=$sandbox_hooks_tmpfile")
    fi
  fi

  # Keep the generated policy private and remove it after the confined process.
  local yolo_sb_profile status sandbox_entrypoint bash_executable rendered_profile
  yolo_sb_profile="$(mktemp "${TMPDIR:-/tmp}/yolo-darwin-sb.XXXXXXXX")" || return 1
  CLEANUP_FILES+=("$yolo_sb_profile")
  if ! chmod 600 "$yolo_sb_profile" || ! rendered_profile="$(render_sandbox_profile "$PROFILE" "$_pwd_real")" ||
    ! printf '%s\n' "$rendered_profile" > "$yolo_sb_profile"; then
    echo "Error: could not write complete yolo Seatbelt policy; not launching" >&2
    return 1
  fi
  local sandbox_argv=("$YOLO_SANDBOX_EXEC" --use-profile "$yolo_sb_profile" --target-dir "$PWD" --)
  local child_argv=("${agent_argv[@]}" "$@")
  sandbox_entrypoint="$YOLO_SANDBOX_ENTRYPOINT"
  bash_executable="$BASH"
  if [[ ${#entrypoint_env[@]} -gt 0 ]]; then
    child_argv=("$bash_executable" "$sandbox_entrypoint" "${child_argv[@]}")
  fi
  local -a base_env_pairs=()
  local name
  for name in HOME USER LOGNAME SHELL PATH TERM COLORTERM TERMINFO_DIRS \
    TERM_PROGRAM TERM_PROGRAM_VERSION LANG LANGUAGE LOCALE_ARCHIVE XDG_SESSION_TYPE \
    LC_ALL LC_CTYPE LC_MESSAGES LC_COLLATE LC_NUMERIC LC_TIME LC_MONETARY \
    LC_PAPER LC_NAME LC_ADDRESS LC_TELEPHONE LC_MEASUREMENT LC_IDENTIFICATION \
    XDG_CONFIG_HOME XDG_DATA_HOME XDG_CACHE_HOME XDG_STATE_HOME XDG_RUNTIME_DIR \
    XDG_CONFIG_DIRS XDG_DATA_DIRS TMPDIR TZ TZDIR EDITOR VISUAL PAGER GIT_PAGER GH_PAGER NO_COLOR \
    NIX_LD NIX_LD_LIBRARY_PATH NIX_PATH NIX_PROFILES NIX_USER_PROFILE_DIR \
    NIX_DEBUG_INFO_DIRS NIXPKGS_CONFIG NIX_SSL_CERT_FILE SSL_CERT_FILE; do
    if [[ -v "$name" ]]; then
      base_env_pairs+=("$name=${!name}")
    fi
  done
  local -a codegraph_env=()
  if [[ "$SUBCMD" == pi ]]; then
    local codegraph_disabled=0
    is_disabled codegraph && codegraph_disabled=1
    codegraph_env=("SMIND_CODEGRAPH_DISABLED=$codegraph_disabled")
  fi
  local named_profile=0
  [[ -z "$PROFILE" ]] || named_profile=1
  local tmux_coordinate="" tmux_command=""
  local -a broker_env=()
  if [[ -n "$CLIP_BROKER_SOCKET" ]]; then
    tmux_coordinate="$CLIP_BROKER_SOCKET,0,0"
    local child_path="$PATH" pair
    for pair in "${SANDBOX_PACKAGE_ENV_PAIRS[@]}" "${SESSION_ENV_PAIRS[@]}" "${ENV_PAIRS[@]}"; do
      [[ "$pair" == PATH=* ]] && child_path="${pair#PATH=}"
    done
    broker_env+=("PATH=$CLIP_SHIM_DIR${child_path:+:$child_path}")
    [[ -z "$CLIP_BOUND_PANE" ]] || tmux_command="$CLIP_SHIM_DIR/tmux"
  fi
  broker_env+=("TMUX=$tmux_coordinate" "YOLO_CLIPBOARD_SOCK=$CLIP_BROKER_SOCKET"
    "TMUX_PANE=$CLIP_BOUND_PANE" "SMIND_TMUX_COMMAND=$tmux_command")
  env -i \
    "${base_env_pairs[@]}" \
    "${PROFILE_ENV_PAIRS[@]}" \
    "${SOCKET_ENV_PAIRS[@]}" \
    "${SANDBOX_PACKAGE_ENV_PAIRS[@]}" \
    "${SESSION_ENV_PAIRS[@]}" \
    "${ENV_PAIRS[@]}" \
    "${broker_env[@]}" \
    SMIND_SANDBOXED=1 \
    CLAUDE_CODE_SANDBOXED=1 \
    "${codegraph_env[@]}" \
    "YOLO_NAMED_PROFILE=$named_profile" \
    "${entrypoint_env[@]}" \
    "${sandbox_argv[@]}" \
    "${child_argv[@]}"
  status=$?
  cleanup_yolo_tempfiles
  CLEANUP_FILES=()
  return "$status"
}

if [[ "$SUBCMD" == agy ]]; then prepare_agy_home || exit 1; fi
prepare_profile_assets
case "$SUBCMD" in
  claude|codex|pi|agy) run_prestart_hooks ;;
esac

case "$SUBCMD" in
  claude)
    yolo_exec_agent claude "${CMD_ARGS[@]}"
    ;;

  codex)
    if [[ -z "$PROFILE" ]] && tag_active codex-config off; then
      ensure_codex_config "${HOME}/.codex/config.toml" "${HOME}/.codex/config.toml" "$PWD"
    fi
    yolo_exec_agent codex "${CMD_ARGS[@]}"
    ;;

  pi)
    yolo_exec_agent pi "${CMD_ARGS[@]}"
    ;;

  agy)
    yolo_exec_agent agy "${CMD_ARGS[@]}"
    ;;

  shell)
    yolo_exec_agent shell "${CMD_ARGS[@]}"
    ;;

  cmd)
    yolo_exec_agent cmd "${CMD_ARGS[@]}"
    ;;
esac
