{ pkgs, nixpkgs, haystackModule }:
let
  evalHaystackHm = sys: tokenFile: osConfig: (nixpkgs.lib.evalModules {
    specialArgs = { pkgs = import nixpkgs { system = sys; }; inherit osConfig; };
    modules = [
      haystackModule
      (import ./haystack-hm-options-stub.nix { llmEnableDefault = false; })
      ({ ... }: {
        config.smind.hm.dev.llm.haystack = {
          enable = true;
          url = "http://127.0.0.1:47328";
          inherit tokenFile;
          userId = "workstation-agent";
          tokenId = "default";
          activityProjectId = "agent-activity";
        };
        # A pre-existing unrelated server must survive composition.
        config.programs.mcp.servers.codegraph = { command = "/bin/false"; };
      })
    ];
  });
  linuxMod = evalHaystackHm "x86_64-linux" "/run/secrets/haystack-token" null;
  runtimeMod = evalHaystackHm "x86_64-linux" null null;
  darwinMod = evalHaystackHm "aarch64-darwin" "/run/secrets/haystack-token" null;
  disabledMod = linuxMod.extendModules {
    modules = [ { smind.hm.dev.llm.haystack.enable = nixpkgs.lib.mkForce false; } ];
  };
  # NixOS-mapped account: no explicit url/tokenFile; resolved
  # from osConfig service + clients mapping.
  mappedMod = (nixpkgs.lib.evalModules {
    specialArgs = {
      pkgs = import nixpkgs { system = "x86_64-linux"; };
      osConfig = {
        smind.services.haystack = {
          enable = true;
          port = 47328;
          activityProjectId = "agent-activity";
          clients.alice = {
            userId = "w-agent";
            tokenId = "default";
            tokenFile = "/run/secrets/agent-token";
          };
        };
      };
    };
    modules = [
      haystackModule
      (import ./haystack-hm-options-stub.nix { llmEnableDefault = true; })
      # No explicit enable: auto-enable must resolve it.
      ({ ... }: { })
    ];
  });
  mappedCfg = mappedMod.config.smind.hm.dev.llm.haystack;
  activityPlaceholder = "\${activityProjectId}";
  piListing = {
    description = nixpkgs.lib.removeSuffix "\n" (builtins.readFile ../hm/haystack/listing.txt);
    toolExposure = { get = "direct"; search = "direct"; retrieve = "direct"; };
  };
in
assert nixpkgs.lib.all (a: a.assertion) runtimeMod.config.assertions;
assert runtimeMod.config.smind.hm.dev.llm.yolo.validatedSessionVariables.HAYSTACK_TOKEN == "";
# One logical entry; literal placeholder (no secret) for Claude/Pi.
assert linuxMod.config.programs.mcp.servers.haystack.url == "http://127.0.0.1:47328/mcp";
assert linuxMod.config.programs.mcp.servers.haystack.headers.Authorization == "Bearer \${HAYSTACK_TOKEN}";
# Narrow native Codex override.
assert linuxMod.config.programs.codex.settings.mcp_servers.haystack.bearer_token_env_var == "HAYSTACK_TOKEN";
# Exact-byte-validated transport wiring.
assert linuxMod.config.smind.hm.dev.llm.yolo.validatedSessionVariables.HAYSTACK_TOKEN == "/run/secrets/haystack-token";
# The module's own assertions hold for these configurations.
assert nixpkgs.lib.all (a: a.assertion) linuxMod.config.assertions;
assert nixpkgs.lib.all (a: a.assertion) darwinMod.config.assertions;
assert nixpkgs.lib.all (a: a.assertion) mappedMod.config.assertions;
# Unrelated servers survive composition.
assert linuxMod.config.programs.mcp.servers.codegraph.command == "/bin/false";
# The bundle is the files of nix/hm/haystack: the section with the resolved namespace in the place of
# its placeholder and nothing else changed, and the three skills under their files' names.
assert nixpkgs.lib.hasInfix activityPlaceholder (builtins.readFile ../hm/haystack/context.md);
assert nixpkgs.lib.all (module: module.config.smind.hm.dev.llm.assetBundles == [ {
  context = [ (builtins.replaceStrings [ activityPlaceholder ] [ "agent-activity" ] (builtins.readFile ../hm/haystack/context.md)) ];
  skills = nixpkgs.lib.genAttrs [ "haystack" "haystack-github-accounting" "haystack-skill-drafts" ]
    (name: builtins.readFile (../hm/haystack/skills + "/${name}.md"));
} ]) [ linuxMod runtimeMod darwinMod mappedMod ];
# Pi lists the server by the listing line and declares the read tools, with or without a token file;
# the Authorization command is there only with one.
assert builtins.removeAttrs linuxMod.config.smind.hm.dev.llm.pi.mcpServerOverrides.haystack [ "headers" ] == piListing;
assert nixpkgs.lib.hasInfix "HAYSTACK_TOKEN /run/secrets/haystack-token" linuxMod.config.smind.hm.dev.llm.pi.mcpServerOverrides.haystack.headers.Authorization;
assert runtimeMod.config.smind.hm.dev.llm.pi.mcpServerOverrides.haystack == piListing;
assert disabledMod.config.smind.hm.dev.llm.assetBundles == [ ];
assert disabledMod.config.smind.hm.dev.llm.pi.mcpServerOverrides == { };
# These compositions declare of Pi's module the overrides alone: the default grant of subagents is
# pi.nix's (subagents-policy-shape), and the disabled client evaluates with its assertions true too.
assert nixpkgs.lib.all (a: a.assertion) disabledMod.config.assertions;
assert !(disabledMod.config.programs.mcp.servers ? haystack);
# Mapped account resolves everything from osConfig.
assert mappedCfg.enable == true;
assert mappedMod.config.programs.mcp.servers.haystack.url == "http://127.0.0.1:47328/mcp";
assert mappedMod.config.smind.hm.dev.llm.yolo.validatedSessionVariables.HAYSTACK_TOKEN == "/run/secrets/agent-token";
pkgs.runCommandLocal "haystack-hm-eval-test" { } "touch $out"
