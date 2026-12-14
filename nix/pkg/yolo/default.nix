{
  lib,
  pkgs,
  nix-ld,
  jq,
  podmanSocketPath ? null,
  podmanSocketUri ? null,
  vmStateDirectory ? null,
  mountsJson ? "[]",
  managedConfigHome ? null,
  agyManagedAssets ? null,
  agySettingsJson ? "",
  piSharedAssets ? [ ],
  allowTmuxWindowQuery ? false,
  promptJson ? "[]",
  prehooksJson ? "[]",
  sandboxHooksJson ? "[]",
  shellHooksJson ? "[]",
  cmdHooksJson ? "[]",
  secretSessionVariables ? { },
  validatedSessionVariables ? { },
  sandboxPackages ? [ ],
  sessionVariables ? { },
  profileConfigJson ? "",
  tokenCaptureKeys ? "",
}:

let
  yoloScript = ./yolo.sh;
  customPromptScript = pkgs.writeText "yolo-custom-prompt.sh" (builtins.readFile ./custom-prompt.sh);
  mountPromptEntrypoint = pkgs.writeShellScript "yolo-mount-prompt" (builtins.readFile ./mounts-linux-prompt.sh);

  clipboardProxy = pkgs.callPackage ./clipboard-proxy/default.nix { };

  # The bubblewrap path-whitelisting layer yolo execs internally (see
  # llm-sandbox.sh / `exec "$YOLO_LLM_SANDBOX"`). It has no use on its own, so
  # it is built here as a private helper rather than a standalone package — the
  # script is installed verbatim (its own `#!/usr/bin/env bash` shebang).
  llmSandbox = pkgs.runCommandLocal "llm-sandbox" { } ''
    install -Dm755 ${./llm-sandbox.sh} $out/bin/llm-sandbox
  '';
  # In-sandbox entrypoint: loads the composed secrets file into the env and
  # sources the composed sandbox pre-start hook script before exec'ing the real
  # command (used when secretSessionVariables and/or sandbox pre-start hooks are
  # set). Installed like llm-sandbox; reachable in the sandbox via /nix/store.
  sandboxEntrypoint = pkgs.runCommandLocal "yolo-sandbox-entrypoint" { } ''
    install -Dm755 ${./sandbox-entrypoint.sh} $out/bin/yolo-sandbox-entrypoint
  '';
  podmanExports = lib.optionalString (podmanSocketPath != null) ''
    export YOLO_PODMAN_SOCKET_PATH=${lib.escapeShellArg podmanSocketPath}
    export YOLO_PODMAN_SOCKET_URI=${lib.escapeShellArg podmanSocketUri}
  '';
  vmExports = lib.optionalString (vmStateDirectory != null) ''
    export YOLO_VM_STATE_DIR=${lib.escapeShellArg vmStateDirectory}
  '';
  joinPaths = paths: lib.concatStringsSep "\n" paths;
  # Secret session variables: ENV_VAR -> host secret-file path. Serialized as
  # one newline-joined NAME=path line per entry (paths cannot contain newlines).
  # yolo.sh reads each file's content on the host into a single 0600 NAME=VALUE
  # file, binds only THAT file into the sandbox, and re-exports it inside — so
  # secrets reach every harness's env without ever passing through bwrap argv
  # (unlike --env) and without mounting each secret individually.
  secretVarLines = lib.mapAttrsToList (name: path: "${name}=${path}") secretSessionVariables;
  secretVarsExports = lib.optionalString (secretSessionVariables != { }) ''
    export YOLO_SECRET_VARS=${lib.escapeShellArg (lib.concatStringsSep "\n" secretVarLines)}
  '';
  # Runtime token variables: NAME=fallback-file. Runtime NAME/NAME_FILE take
  # precedence; _TOKEN_FILE keys preserve read-only file transport.
  validatedVarLines = lib.mapAttrsToList (name: path:
    # One registration per line: a newline in the path would read as another.
    lib.throwIf (lib.hasInfix "\n" path)
      "validatedSessionVariables.${name}: the fallback path contains a newline"
      "${name}=${path}") validatedSessionVariables;
  validatedVarsExports = lib.optionalString (validatedSessionVariables != { }) ''
    export YOLO_VALIDATED_VARS=${lib.escapeShellArg (lib.concatStringsSep "\n" validatedVarLines)}
  '';
  # A profile may register runtime tokens the profile-wide set does not, so the
  # helper is exported whenever any registration exists.
  runtimeTokenHelperExport = lib.optionalString (validatedSessionVariables != { } || tokenCaptureKeys != "") ''
    export YOLO_RUNTIME_TOKEN_HELPER=${import ../../lib/runtime-token.nix { inherit pkgs; }}
  '';
  # Extra packages exposed only inside the sandbox: collect them into one
  # buildEnv and hand yolo.sh its bin dir (already reachable via the ro-bound
  # /nix/store) to prepend onto the sandboxed command's PATH. Built lazily —
  # only forced when the list is non-empty (the export below is otherwise "").
  sandboxEnv = pkgs.buildEnv {
    name = "yolo-sandbox-packages";
    paths = sandboxPackages;
  };
  sandboxBinExports = lib.optionalString (sandboxPackages != [ ]) ''
    export YOLO_SANDBOX_BIN=${sandboxEnv}/bin
  '';
  # Declarative session env vars set INSIDE the sandbox. Serialized as one
  # newline-joined NAME=VALUE line per entry; yolo.sh splits on newline and
  # the llm-sandbox layer splits each line on the first `=`, so values may
  # contain `=` (but not newlines).
  sessionVarLines = lib.mapAttrsToList (name: value: "${name}=${value}") sessionVariables;
  sessionVarsExports = lib.optionalString (sessionVariables != { }) ''
    export YOLO_SESSION_VARS=${lib.escapeShellArg (lib.concatStringsSep "\n" sessionVarLines)}
  '';
  piSharedAssetsExports = lib.optionalString (piSharedAssets != [ ]) ''
    export YOLO_PI_SHARED_ASSETS=${lib.escapeShellArg (joinPaths piSharedAssets)}
  '';
  # System-prompt extensions as a JSON array of { target, tags, prompt } objects
  # (the home-manager module does the Nix-`when` filtering and builds the JSON).
  # yolo.sh composes each agent's prompt at launch with jq — keeping objects
  # whose target matches and none of whose tags is in the `--disable` set — so
  # runtime suppression (e.g. `--disable=gpu`) drops the matching note too. JSON
  # carries multi-line prompt bodies with no extra escaping.
  promptJsonExports = lib.optionalString (promptJson != "[]") ''
    export YOLO_PROMPT_JSON=${lib.escapeShellArg promptJson}
  '';
  # Host pre-start hooks as a JSON array of { command, tags } objects (the
  # home-manager module builds the JSON). yolo.sh runs them on the host before an
  # agent session, dropping hooks whose tags are in the `--disable` set.
  prehooksJsonExports = lib.optionalString (prehooksJson != "[]") ''
    export YOLO_PREHOOKS_JSON=${lib.escapeShellArg prehooksJson}
  '';
  # Sandbox pre-start hooks as a JSON array of { command, tags }. yolo.sh
  # composes the surviving (non-disabled) commands into one script, binds it,
  # and the in-sandbox entrypoint sources it before exec.
  sandboxHooksJsonExports = lib.optionalString (sandboxHooksJson != "[]") ''
    export YOLO_SANDBOX_HOOKS_JSON=${lib.escapeShellArg sandboxHooksJson}
  '';
  shellHooksJsonExports = lib.optionalString (shellHooksJson != "[]") ''
    export YOLO_SHELL_HOOKS_JSON=${lib.escapeShellArg shellHooksJson}
  '';
  cmdHooksJsonExports = lib.optionalString (cmdHooksJson != "[]") ''
    export YOLO_CMD_HOOKS_JSON=${lib.escapeShellArg cmdHooksJson}
  '';
in
pkgs.writeShellScriptBin "yolo" ''
  export YOLO_LLM_SANDBOX="${llmSandbox}/bin/llm-sandbox"
  export YOLO_SANDBOX_ENTRYPOINT="${sandboxEntrypoint}/bin/yolo-sandbox-entrypoint"
  export YOLO_NIX_LD="${nix-ld}/bin/nix-ld"
  export YOLO_JQ="${jq}/bin/jq"
  export YOLO_TASKSET="${pkgs.util-linux}/bin/taskset"
  export YOLO_SQLITE="${pkgs.sqlite}/bin/sqlite3"
  export YOLO_CUSTOM_PROMPT="${customPromptScript}"
  export YOLO_MOUNT_HELPERS=${./mounts.sh}
  export YOLO_MOUNT_PROMPT_ENTRYPOINT=${mountPromptEntrypoint}
  export YOLO_MOUNT_STAT=${pkgs.coreutils}/bin/stat
  export YOLO_MOUNT_FINDMNT=${pkgs.util-linux}/bin/findmnt
  export YOLO_MOUNTS_JSON=${lib.escapeShellArg mountsJson}
  export YOLO_MANAGED_CONFIG_HOME=${lib.escapeShellArg (if managedConfigHome == null then "" else managedConfigHome)}
  export YOLO_AGY_MANAGED_ASSETS=${lib.escapeShellArg (if agyManagedAssets == null then "" else toString agyManagedAssets)}
  export YOLO_AGY_SETTINGS_JSON=${lib.escapeShellArg agySettingsJson}
  export YOLO_CLIPBOARD_PROXY="${clipboardProxy}/bin/yolo-clipboard-proxy"
  export YOLO_CLIPBOARD_SHIM_DIR="${clipboardProxy}/tmux-shim"
  export YOLO_TMUX="${pkgs.tmux}/bin/tmux"
  export YOLO_ALLOW_TMUX_WINDOW_QUERY=${if allowTmuxWindowQuery then "1" else "0"}
  ${podmanExports}
  ${vmExports}
  ${piSharedAssetsExports}
  ${secretVarsExports}
  ${validatedVarsExports}
  ${runtimeTokenHelperExport}
  ${sandboxBinExports}
  ${sessionVarsExports}
  export YOLO_PROFILE_CONFIG_JSON=${lib.escapeShellArg profileConfigJson}
  export YOLO_TOKEN_CAPTURE_KEYS=${lib.escapeShellArg tokenCaptureKeys}
  ${promptJsonExports}
  ${prehooksJsonExports}
  ${sandboxHooksJsonExports}
  ${shellHooksJsonExports}
  ${cmdHooksJsonExports}
  exec bash ${yoloScript} "$@"
''
  # The broker check drives the exact binary the wrapper ships.
  // {
    passthru = { inherit clipboardProxy; };
  }
