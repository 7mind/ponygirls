{ lib
, buildEnv
, pkgs
, runtimeShell
, writeShellScriptBin
, writeText
, writeTextFile
, jq
, sqlite
, claude-code-sandbox
, podmanSocketPath ? null
, podmanSocketUri ? null
, mountsJson ? "[]"
, managedConfigHome ? null
, agyManagedAssets ? null
, agySettingsJson ? ""
, piSharedAssets ? [ ]
, allowTmuxWindowQuery ? false
, promptJson ? "[]"
, prehooksJson ? "[]"
, sandboxHooksJson ? "[]"
, shellHooksJson ? "[]"
, cmdHooksJson ? "[]"
, secretSessionVariables ? { }
, validatedSessionVariables ? { }
, sandboxPackages ? [ ]
, sessionVariables ? { }
, profileConfigJson ? ""
, tokenCaptureKeys ? ""
,
}:

let
  yoloDarwinScript = ./yolo-darwin.sh;
  clipboardProxy = pkgs.callPackage ../yolo/clipboard-proxy/default.nix { };
  # Read through the source-tree symlink and materialize a regular store file;
  # copying the yolo-darwin directory alone would preserve a dangling link.
  customPromptScript = writeText "yolo-custom-prompt.sh" (builtins.readFile ./custom-prompt.sh);
  sandboxEntrypoint = writeTextFile {
    name = "yolo-sandbox-entrypoint";
    destination = "/bin/yolo-sandbox-entrypoint";
    executable = true;
    text = builtins.readFile ../yolo/sandbox-entrypoint.sh;
  };
  joinLines = lib.concatStringsSep "\n";
  podmanExports = lib.optionalString (podmanSocketPath != null && podmanSocketUri != null) ''
    export YOLO_PODMAN_SOCKET_PATH=${lib.escapeShellArg podmanSocketPath}
    export YOLO_PODMAN_SOCKET_URI=${lib.escapeShellArg podmanSocketUri}
  '';
  secretVarLines = lib.mapAttrsToList (name: path: "${name}=${path}") secretSessionVariables;
  secretVarsExports = lib.optionalString (secretSessionVariables != { }) ''
    export YOLO_SECRET_VARS=${lib.escapeShellArg (joinLines secretVarLines)}
  '';
  validatedVarLines = lib.mapAttrsToList (name: path:
    # One registration per line: a newline in the path would read as another.
    lib.throwIf (lib.hasInfix "\n" path)
      "validatedSessionVariables.${name}: the fallback path contains a newline"
      "${name}=${path}") validatedSessionVariables;
  validatedVarsExports = lib.optionalString (validatedSessionVariables != { }) ''
    export YOLO_VALIDATED_VARS=${lib.escapeShellArg (joinLines validatedVarLines)}
  '';
  # A profile may register runtime tokens the profile-wide set does not, so the
  # helper is exported whenever any registration exists.
  runtimeTokenHelperExport = lib.optionalString (validatedSessionVariables != { } || tokenCaptureKeys != "") ''
    export YOLO_RUNTIME_TOKEN_HELPER=${import ../../lib/runtime-token.nix { inherit pkgs; }}
  '';
  sandboxEnv = buildEnv {
    name = "yolo-darwin-sandbox-packages";
    paths = sandboxPackages;
  };
  sandboxBinExports = lib.optionalString (sandboxPackages != [ ]) ''
    export YOLO_SANDBOX_BIN=${sandboxEnv}/bin
  '';
  sessionVarLines = lib.mapAttrsToList (name: value: "${name}=${value}") sessionVariables;
  sessionVarsExports = lib.optionalString (sessionVariables != { }) ''
    export YOLO_SESSION_VARS=${lib.escapeShellArg (joinLines sessionVarLines)}
  '';
  piSharedAssetsExports = lib.optionalString (piSharedAssets != [ ]) ''
    export YOLO_PI_SHARED_ASSETS=${lib.escapeShellArg (joinLines piSharedAssets)}
  '';
  promptJsonExports = lib.optionalString (promptJson != "[]") ''
    export YOLO_PROMPT_JSON=${lib.escapeShellArg promptJson}
  '';
  prehooksJsonExports = lib.optionalString (prehooksJson != "[]") ''
    export YOLO_PREHOOKS_JSON=${lib.escapeShellArg prehooksJson}
  '';
  sandboxHooksJsonExports = lib.optionalString (sandboxHooksJson != "[]") ''
    export YOLO_SANDBOX_HOOKS_JSON=${lib.escapeShellArg sandboxHooksJson}
  '';
  shellHooksJsonExports = lib.optionalString (shellHooksJson != "[]") ''
    export YOLO_SHELL_HOOKS_JSON=${lib.escapeShellArg shellHooksJson}
  '';
  cmdHooksJsonExports = lib.optionalString (cmdHooksJson != "[]") ''
    export YOLO_CMD_HOOKS_JSON=${lib.escapeShellArg cmdHooksJson}
  '';
  bin = writeShellScriptBin "yolo" ''
    export YOLO_SANDBOX_EXEC="${claude-code-sandbox}/bin/claude-sandbox"
    export YOLO_JQ="${jq}/bin/jq"
    export YOLO_SQLITE="${sqlite}/bin/sqlite3"
    export YOLO_CUSTOM_PROMPT="${customPromptScript}"
    export YOLO_MOUNT_HELPERS=${../yolo/mounts.sh}
    export YOLO_MOUNTS_JSON=${lib.escapeShellArg mountsJson}
    export YOLO_MANAGED_CONFIG_HOME=${lib.escapeShellArg (if managedConfigHome == null then "" else managedConfigHome)}
    export YOLO_AGY_MANAGED_ASSETS=${lib.escapeShellArg (if agyManagedAssets == null then "" else toString agyManagedAssets)}
    export YOLO_AGY_SETTINGS_JSON=${lib.escapeShellArg agySettingsJson}
    export YOLO_CLIPBOARD_PROXY="${clipboardProxy}/bin/yolo-clipboard-proxy"
    export YOLO_CLIPBOARD_SHIM_DIR="${clipboardProxy}/tmux-shim"
    export YOLO_TMUX="${pkgs.tmux}/bin/tmux"
    export YOLO_ALLOW_TMUX_WINDOW_QUERY=${if allowTmuxWindowQuery then "1" else "0"}
    export YOLO_SANDBOX_ENTRYPOINT="${sandboxEntrypoint}/bin/yolo-sandbox-entrypoint"
    ${podmanExports}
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
    # Not PATH `bash`: non-interactive SSH sessions resolve it to macOS
    # /bin/bash 3.2, which rejects the script's bash >= 4.2 syntax ([[ -v ]]).
    exec ${runtimeShell} ${yoloDarwinScript} "$@"
  '';
in
bin // {
  meta = bin.meta // { platforms = lib.platforms.darwin; };
  passthru = { inherit clipboardProxy; };
}
