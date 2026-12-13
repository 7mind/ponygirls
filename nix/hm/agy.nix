{ config, lib, pkgs, ... }:
let
  cfg = config.smind.hm.dev.llm;
  agy = config.programs.agy;
  configDir = ".gemini/config";
  jsonFormat = pkgs.formats.json { };
  runtimeToken = import ../lib/runtime-token.nix { inherit pkgs; };
  registry = config.programs.mcp.servers or { };
  enabled = lib.filterAttrs (_: server:
    (server.enabled or null) != false && (server.disabled or null) != true) registry;
  clean = lib.filterAttrs (_: value: value != null && value != [ ] && value != { });
  hasPlaceholder = text: lib.hasInfix "\${" text;
  containsPlaceholder = attrs: lib.any hasPlaceholder (builtins.attrValues attrs);
  # agy has no documented runtime expansion for MCP credentials. A stdio
  # bridge can pass a runtime bearer in its environment, not in argv or JSON.
  bearerName = headers:
    let
      match = builtins.match ''Bearer [$][{]([A-Za-z_][A-Za-z0-9_]*)[}]'' (headers.Authorization or "");
    in
    if builtins.attrNames headers == [ "Authorization" ] && match != null then builtins.head match else null;
  bridge = url: token:
    let
      registrations = cfg.yolo.validatedSessionVariables or { };
      script = pkgs.writeShellScript "agy-mcp-bearer" ''
        set -eu
        ${if registrations ? ${token} then ''
          API_ACCESS_TOKEN="$(${runtimeToken} ${lib.escapeShellArg token} ${lib.escapeShellArg (toString registrations.${token})})"
        '' else ''
          API_ACCESS_TOKEN="$(${pkgs.coreutils}/bin/printenv ${lib.escapeShellArg token})"
        ''}
        if [ -z "$API_ACCESS_TOKEN" ]; then
          echo 'agy MCP: missing bearer credential' >&2
          exit 1
        fi
        export API_ACCESS_TOKEN
        exec ${lib.getExe pkgs.mcp-proxy} --transport streamablehttp ${lib.escapeShellArg url}
      '';
    in
    { command = "${script}"; };
  adapt = server:
    let
      command = server.command or null;
      url = if (server.url or null) != null then server.url else server.serverUrl or null;
      headers = server.headers or { };
      env = server.env or { };
      args = server.args or [ ];
      transport = server.type or null;
      bearer = bearerName headers;
    in
    if command != null && url == null && lib.elem transport [ null "stdio" ]
      && !hasPlaceholder (toString command) && !containsPlaceholder env && !(lib.any hasPlaceholder args) then
      clean { command = toString command; inherit args env; }
    else if command == null && url != null && lib.elem transport [ null "http" ] && !hasPlaceholder url
      && (lib.hasPrefix "https://" url || lib.hasPrefix "http://" url) then
      if bearer != null then bridge url bearer
      else if !containsPlaceholder headers then clean { serverUrl = url; inherit headers; }
      else null
    else null;
  adapted = lib.mapAttrs (_: adapt) enabled;
  profileSources = lib.mapAttrsToList (path: file: {
    name = lib.removePrefix "${agy.configDir}/" path;
    path = if (file.text or null) != null then pkgs.writeText "agy-yolo-asset" file.text else file.source;
  }) (lib.filterAttrs (path: file:
    let name = lib.removePrefix "${agy.configDir}/" path;
    in (file.enable or true) && lib.hasPrefix "${agy.configDir}/" path
      && (lib.elem name [ "AGENTS.md" "mcp_config.json" "skills" ] || lib.hasPrefix "skills/" name)
  ) config.home.file);
  skipped = builtins.attrNames (lib.filterAttrs (name: value:
    value == null && !(builtins.hasAttr name (agy.settings.mcpServers or { }))) adapted);
in
{
  imports = [
    (import ../lib/mk-agent-harness.nix {
      name = "agy";
      prettyName = "Antigravity CLI";
      defaultConfigDir = configDir;
      settingsFile = "mcp_config.json";
      contextFile = "AGENTS.md";
      skillsSubdir = "skills";
    })
  ];

  options.smind.hm.dev.llm.agy = {
    enable = lib.mkEnableOption ''
      Antigravity CLI and managed assets under the personal ~/.gemini/config directory
    '';
    cliSettings = lib.mkOption {
      type = jsonFormat.type;
      default = { };
      description = ''
        Session settings passed to `agy --settings` by `yolo agy` (merged with
        the current working directory in `trustedWorkspaces` and any explicit
        `--settings` flag). Passed at launch instead of linking
        `~/.gemini/antigravity-cli/settings.json`, which `agy` normalizes by
        atomic rename on startup. Enable Telemetry is account-scoped in `agy`
        and cannot be set via `settings.json`.
      '';
    };
    profileAssets = lib.mkOption {
      internal = true;
      readOnly = true;
      type = lib.types.nullOr lib.types.package;
      default = if agy.enable then pkgs.linkFarm "agy-yolo-config" profileSources else null;
      description = "The managed Antigravity assets shared with named Yolo profiles.";
    };
  };

  config = lib.mkMerge [
    (lib.mkIf (cfg.enable && cfg.agy.enable) {
      smind.hm.dev.llm.agy.cliSettings = {
        agentMode = lib.mkDefault "auto";
        runningLightSpeed = lib.mkDefault "off";
        artifactReviewPolicy = lib.mkDefault "always-proceed";
        colorScheme = lib.mkDefault "dark";
        altScreenMode = lib.mkDefault (if (cfg.fullscreenTui.enable or true) then "always" else "default");
        enableTerminalSandbox = lib.mkDefault false;
        hideActiveItems = lib.mkDefault false;
        showFeedbackSurvey = lib.mkDefault false;
        showTips = lib.mkDefault false;
        toolPermission = lib.mkDefault "always-proceed";
        allowNonWorkspaceAccess = lib.mkDefault true;
        usageIndicators = lib.mkDefault [ "context" "quota" "reset" ];
        verbosity = lib.mkDefault "medium";
      };
      programs.agy = {
        enable = true;
        package = lib.mkDefault (pkgs.callPackage ../pkg/agy/package.nix { });
        context = cfg.merged.memoryText;
        skills = cfg.merged.skills;
        enableMcpIntegration = true;
      };
    })
    (lib.mkIf agy.enable {
      assertions = [{
        assertion = agy.configDir == "${config.home.homeDirectory}/${configDir}";
        message = "Antigravity CLI requires its personal customization directory at ~/.gemini/config.";
      }];
    })
    (lib.mkIf (agy.enable && agy.enableMcpIntegration && (config.programs.mcp.enable or false)) {
      programs.agy.settings.mcpServers = lib.mapAttrs (_: lib.mkDefault)
        (lib.filterAttrs (_: value: value != null) adapted);
      warnings = lib.optional (skipped != [ ]) (
        "Antigravity CLI: skipped MCP registry entries with unsupported transports or runtime substitutions: "
        + lib.concatStringsSep ", " skipped
        + ". Supply an agy-native entry in programs.agy.settings.mcpServers."
      );
    })
  ];
}
