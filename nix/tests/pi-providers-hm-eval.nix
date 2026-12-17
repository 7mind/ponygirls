{ pkgs }:
let
  lib = pkgs.lib;
  evaluate = providers: addon: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [
      ../hm/pi.nix
      ({ lib, ... }: {
        options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
        options.home.file = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.home.sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
        options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
        options.home.homeDirectory = lib.mkOption { type = lib.types.str; default = "/home/alice"; };
        options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = true; };
        options.smind.hm.dev.llm.merged.skills = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.merged.commands = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.merged.memoryText = lib.mkOption { type = lib.types.str; default = ""; };
        options.smind.hm.dev.llm.models.pi.provider = lib.mkOption { type = lib.types.str; default = "fixture"; };
        options.smind.hm.dev.llm.models.pi.model = lib.mkOption { type = lib.types.str; default = "fixture"; };
        options.smind.hm.dev.llm.models.pi.thinkingLevel = lib.mkOption { type = lib.types.str; default = "off"; };
        options.smind.hm.dev.llm.fullscreenTui.enable = lib.mkOption { type = lib.types.bool; default = false; };
        config.smind.hm.dev.llm.pi = { inherit providers; } // lib.optionalAttrs (addon != null) { claudeCodeSubagents.enable = addon; };
      })
    ];
  }).config;
  disabled = evaluate { } null;
  enabled = evaluate { claude-code.enable = true; } false;
  mixed = evaluate { claude-code.enable = true; xai.enable = true; ollama.enable = true; } false;
  addon = evaluate { claude-code.enable = true; } true;
  workaround = evaluate { claude-code = { enable = true; loginModelWorkaround = true; }; } true;
  workaroundWithoutProvider = evaluate { claude-code.loginModelWorkaround = true; } false;
  missingProvider = evaluate { } true;
  package = pkgs.callPackage ../pkg/pi-claude-code/package.nix {
    pi-coding-agent = pkgs.callPackage ../pkg/pi-coding-agent/package.nix { };
  };
  piBase = pkgs.callPackage ../pkg/pi-coding-agent/package.nix { };
  piSettings = pkgs.callPackage ../pkg/pi-extensions/ponygirls-pi-settings/package.nix { pi-coding-agent = piBase; };
  piUi = pkgs.callPackage ../pkg/pi-extensions/ponygirls-pi-ui/package.nix { pi-coding-agent = piBase; ponygirls-pi-settings = piSettings; };
  piSearch = pkgs.callPackage ../pkg/pi-extensions/ponygirls-pi-search/package.nix {
    pi-coding-agent = piBase;
    usearch-node = pkgs.callPackage ../pkg/usearch-node/package.nix { };
  };
  extensions = pkgs.callPackage ../pkg/pi-extensions/package.nix { pi-coding-agent = piBase; ponygirls-pi-settings = piSettings; ponygirls-pi-ui = piUi; ponygirls-pi-search = piSearch; };
  addonPackage = pkgs.callPackage ../pkg/pi-claude-code-subagents/package.nix {
    pi-coding-agent = piBase;
    pi-claude-code = package;
    ponygirls-pi-extensions = extensions;
  };
  disabledPackages = disabled.programs.pi.settings.packages;
  enabledPackages = enabled.programs.pi.settings.packages;
  isRemoteClaude = spec: lib.hasInfix "pi-claude-code" spec && !(lib.hasPrefix builtins.storeDir spec);
  piCatalogLib = import ../lib/pi-catalog.nix;
  fixtureSol = text: piCatalogLib.latestSolModel "fixture" text;
  piWithWorkaround = pkgs.callPackage ../pkg/pi-coding-agent/package.nix { loginModelWorkaround = true; };
  piBinaryInputs = evaluated: map toString evaluated.programs.pi.package.paths;
in
assert piBinaryInputs disabled == [ (toString piBase) ];
assert piBinaryInputs enabled == piBinaryInputs disabled;
assert piBinaryInputs workaroundWithoutProvider == piBinaryInputs disabled;
assert workaroundWithoutProvider.programs.pi.settings.packages == disabledPackages;
assert piWithWorkaround.drvPath != piBase.drvPath;
assert piBinaryInputs workaround == [ (toString piWithWorkaround) ];
assert builtins.all (entry: entry.assertion) workaround.assertions;
assert addon.programs.pi.settings.packages == enabledPackages ++ [ (toString addonPackage) ];
assert addon.programs.pi.settings.extensions == enabled.programs.pi.settings.extensions;
assert builtins.elem "${extensions}/ponygirls-subagents" addon.programs.pi.settings.extensions;
assert builtins.elem "${extensions}/ponygirls-prompt-cache" disabled.programs.pi.settings.extensions;
assert !(builtins.all (entry: entry.assertion) missingProvider.assertions);
assert builtins.all (entry: entry.assertion) addon.assertions;
assert !(builtins.elem (toString package) disabledPackages);
assert enabledPackages == disabledPackages ++ [ (toString package) ];
assert !(builtins.any isRemoteClaude enabledPackages);
assert builtins.length (lib.subtractLists enabledPackages mixed.programs.pi.settings.packages) == 2;
assert lib.assertMsg (fixtureSol "{ id: \"gpt-6.10-sol\" } { id: \"gpt-6.9-sol\" }" == "gpt-6.10-sol") "latestSolModel must order dotted versions numerically";
assert lib.assertMsg (fixtureSol "{ id: \"gpt-6-sol\" } { id: \"gpt-5.6-sol\" }" == "gpt-6-sol") "latestSolModel must prefer the higher major version";
assert lib.assertMsg (!(builtins.tryEval (fixtureSol "no sol models here")).success) "latestSolModel must fail fast on a catalog without sol models";
pkgs.runCommand "pi-providers-hm-eval" { } ''
  # The wrapper starts Pi with one-hour prompt-cache entries unless its environment says otherwise.
  grep -qxF "export PI_CACHE_RETENTION=\''${PI_CACHE_RETENTION-'long'}" ${disabled.programs.pi.package}/bin/pi
  touch $out
''
