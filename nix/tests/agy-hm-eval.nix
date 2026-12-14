# Exercise the generated config with agy, without a login or network requests.
{ pkgs }:
let
  lib = pkgs.lib;
  home = "/home/fixture";
  context = "Fixture rule about unsigned archives";
  skill = "Fixture procedure for an archive checksum";
  url = "https://fixture.invalid/mcp";
  evaluate = enable: native: extra: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [
      ../hm/agy.nix
      ../hm/yolo-managed-config.nix
      ({ ... }: {
        options = {
          assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
          warnings = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; };
          programs.mcp = lib.mkOption { type = lib.types.attrsOf lib.types.anything; };
          home = {
            homeDirectory = lib.mkOption { type = lib.types.str; default = home; };
            packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
            sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
            file = lib.mkOption {
              default = { };
              type = lib.types.attrsOf (lib.types.submodule ({ name, ... }: {
                options = {
                  target = lib.mkOption { type = lib.types.str; };
                  source = lib.mkOption { type = lib.types.path; };
                  text = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; };
                };
                config.target = lib.removePrefix "${home}/" name;
              }));
            };
          };
        };
        options.smind.hm.dev.llm = {
          enable = lib.mkEnableOption "fixture";
          fullscreenTui.enable = lib.mkOption { type = lib.types.bool; default = true; };
          merged.memoryText = lib.mkOption { type = lib.types.str; };
          merged.skills = lib.mkOption { type = lib.types.attrsOf lib.types.str; };
          yolo.configureDefaultProfile = lib.mkOption { type = lib.types.bool; };
          yolo.validatedSessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; };
        };
        config = {
          smind.hm.dev.llm = {
            enable = true;
            agy.enable = enable;
            merged = { memoryText = context; skills.archive-test = skill; };
            yolo = {
              configureDefaultProfile = native;
              validatedSessionVariables.FIXTURE_TOKEN = "/run/user/42/fixture-token";
            };
          };
          programs.mcp = {
            enable = true;
            servers = {
              local-fixture = { command = "/bin/false"; args = [ "two words" ]; };
              remote-fixture.url = url;
              authenticated-fixture = { inherit url; headers.Authorization = "Bearer \${FIXTURE_TOKEN}"; };
              disabled-fixture = { command = "/bin/false"; enabled = false; };
              unknown-substitution = { inherit url; headers.Authorization = "\${FIXTURE_TOKEN}"; };
            };
          };
        };
      })
      extra
    ];
  }).config;
  off = evaluate false true { };
  native = evaluate true true { };
  profiles = evaluate true false { };
  inlineTui = evaluate true true {
    smind.hm.dev.llm.fullscreenTui.enable = false;
    smind.hm.dev.llm.agy.cliSettings.colorScheme = "tokyo night";
  };
  dir = ".gemini/config";
  mcpPath = "${home}/${dir}/mcp_config.json";
  configFile = native.home.file.${mcpPath}.source;
  assets = profiles.smind.hm.dev.llm.agy.profileAssets;
  bridge = native.programs.agy.settings.mcpServers.authenticated-fixture.command;
  cliSettingsJson = builtins.toJSON native.smind.hm.dev.llm.agy.cliSettings;
in
assert !(builtins.hasAttr mcpPath off.home.file);
assert off.smind.hm.dev.llm.agy.profileAssets == null;
assert off.smind.hm.dev.llm.agy.cliSettings == { };
assert native.smind.hm.dev.llm.agy.cliSettings.altScreenMode == "always";
assert inlineTui.smind.hm.dev.llm.agy.cliSettings.altScreenMode == "default";
assert inlineTui.smind.hm.dev.llm.agy.cliSettings.colorScheme == "tokyo night";
assert native.smind.hm.dev.llm.agy.cliSettings.toolPermission == "always-proceed";
assert native.smind.hm.dev.llm.agy.cliSettings.allowNonWorkspaceAccess;
assert native.smind.hm.dev.llm.agy.cliSettings.artifactReviewPolicy == "always-proceed";
assert !native.smind.hm.dev.llm.agy.cliSettings.enableTerminalSandbox;
assert native.home.file."${home}/${dir}/AGENTS.md".text == context;
assert native.home.file."${home}/${dir}/skills/archive-test/SKILL.md".text == skill;
assert profiles.home.file.${mcpPath}.target == ".config/yolo-managed-config/${dir}/mcp_config.json";
assert profiles.home.file.${mcpPath}.source == configFile;
pkgs.runCommand "agy-hm-eval" {
  nativeBuildInputs = [ pkgs.jq native.programs.agy.finalPackage ];
} ''
  export HOME=$(mktemp -d)
  cd "$HOME"
  mkdir -p .gemini/config
  cp ${assets}/mcp_config.json .gemini/config/mcp_config.json
  cmp ${configFile} .gemini/config/mcp_config.json
  test "$(<${assets}/AGENTS.md)" = ${lib.escapeShellArg context}
  test "$(<${assets}/skills/archive-test/SKILL.md)" = ${lib.escapeShellArg skill}
  agy --dangerously-skip-permissions --settings ${lib.escapeShellArg cliSettingsJson} mcp list > servers
  grep -F 'local-fixture' servers
  grep -F '${url}' servers
  jq -e --arg url ${lib.escapeShellArg url} --arg command ${lib.escapeShellArg bridge} '
    .mcpServers as $servers
    | $servers["local-fixture"].args == ["two words"]
      and $servers["remote-fixture"].serverUrl == $url
      and $servers["authenticated-fixture"].command == $command
      and ($servers["authenticated-fixture"] | has("headers") | not)
      and ($servers | has("disabled-fixture") or has("unknown-substitution") | not)
  ' .gemini/config/mcp_config.json
  if ${bridge} >/dev/null 2>&1; then
    echo 'MCP bridge must refuse a missing runtime token' >&2
    exit 1
  fi
  touch "$out"
''
