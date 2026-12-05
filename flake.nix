{
  description = "Pi, Codex, Claude Code, and yolo coding-agent environment";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-utils.url = "github:numtide/flake-utils";
    squish = {
      url = "github:7mind/squish-find-the-brains/main";
      inputs.nixpkgs.follows = "nixpkgs";
      inputs.flake-utils.follows = "flake-utils";
    };
    codegraph = {
      url = "github:colbymchenry/codegraph";
      flake = false;
    };
    crawl4ai = {
      url = "github:unclecode/crawl4ai/v0.9.6";
      flake = false;
    };
    openai-codex-plugin = {
      url = "github:openai/codex-plugin-cc";
      flake = false;
    };
    claude-code-sandbox = {
      url = "github:neko-kai/claude-code-sandbox";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs = inputs@{ self, nixpkgs, flake-utils, ... }:
    (flake-utils.lib.eachSystem [ "x86_64-linux" "aarch64-darwin" ] (system:
      let
        pkgs = import nixpkgs { inherit system; config.allowUnfree = true; };
        skills = pkgs.callPackage ./nix/pkg/llm-skills/default.nix { };
        contexts = pkgs.callPackage ./nix/pkg/llm-contexts/default.nix { };
        chronicleTools = pkgs.callPackage ./nix/pkg/chronicle/toolchain.nix { };
        podmanModuleConfig = (nixpkgs.lib.nixosSystem {
          inherit system;
          modules = [
            self.nixosModules.podman
            ({ lib, ... }: {
              options.home-manager.users = lib.mkOption {
                type = lib.types.attrsOf lib.types.anything;
                default = { };
              };
              config = {
                system.stateVersion = "26.11";
                smind.containers.docker.enable = true;
                users.users.agent.isNormalUser = true;
                home-manager.users = {
                  agent.smind.hm.dev.llm.enable = true;
                  root.smind.hm.dev.llm.enable = true;
                };
              };
            })
          ];
        }).config;
        podmanModuleCheck =
          assert podmanModuleConfig.virtualisation.podman.enable;
          assert !podmanModuleConfig.virtualisation.podman.dockerSocket.enable;
          assert !podmanModuleConfig.systemd.services.podman.enable;
          assert !podmanModuleConfig.systemd.sockets.podman.enable;
          assert podmanModuleConfig.systemd.user.sockets.podman-llm.socketConfig.ListenStream == "/run/podman-llm/podman.sock";
          assert podmanModuleConfig.systemd.user.sockets.podman-llm.socketConfig.SocketMode == "0660";
          assert podmanModuleConfig.users.users.podsvc-llm.uid == 77778;
          assert builtins.elem "podsvc-llm" podmanModuleConfig.users.users.agent.extraGroups;
          assert !(builtins.elem "podsvc-llm" podmanModuleConfig.users.users.root.extraGroups);
          pkgs.runCommandLocal "podman-module-test" { } "touch $out";
        defaultModels = (nixpkgs.lib.evalModules {
          specialArgs = { inherit pkgs; };
          modules = [
            (import ./nix/hm/tools.nix { inherit inputs; })
            ({ lib, ... }: {
              options = {
                assertions = lib.mkOption {
                  type = lib.types.listOf lib.types.attrs;
                  default = [ ];
                };
                home.packages = lib.mkOption {
                  type = lib.types.listOf lib.types.package;
                  default = [ ];
                };
                programs.mcp = lib.mkOption {
                  type = lib.types.attrs;
                  default = { };
                };
              };
            })
          ];
        }).config.smind.hm.dev.llm.models;
        defaultModelsCheck =
          assert defaultModels.codex.model == "gpt-6.1-sol";
          assert defaultModels.codex.reasoningEffort == "medium";
          assert defaultModels.claude.model == "opus";
          assert defaultModels.claude.effort == "high";
          assert defaultModels.pi.provider == "xiaomi-token-plan-ams";
          assert defaultModels.pi.model == "mimo-v2.6-pro";
          pkgs.runCommandLocal "default-models-test" { } "touch $out";
        # The declarative subagents-policy.json must stay complete: every
        # field the extension's loadPolicy reads, with the hm-level empty
        # readRoots rewritten to [checkoutPath] exactly like the extension.
        subagentsPolicyShapeCheck =
          let
            mkPolicy = import ./nix/lib/subagents-policy.nix;
            listed = mkPolicy {
              allowAllModels = false;
              allowedModels = [ { provider = "meta"; id = "muse-spark-1.3"; } ];
              latestModelsOnly = false;
              allowedTools = [ "mcp__codegraph__codegraph_explore" ];
              worktreeRoot = "/srv/nvme/subagents-worktrees";
              maxDepth = 2;
              nesting = true;
              repos = [
                { repoId = "myrepo"; checkoutPath = "/home/user/src/myrepo"; readRoots = [ ]; allowWriters = true; }
                { repoId = "other"; checkoutPath = "/o"; readRoots = [ "/o" "/o/lib" ]; allowWriters = false; }
              ];
              gateBypassAllowed = true;
              gateMaxRoundsCeiling = null;
              workspaceOwnerCheckoutAllowed = true;
              maxRunnable = 8;
              maxResidentWorkers = 12;
              maxOpenAgents = 40;
            };
            open = mkPolicy {
              allowAllModels = true;
              allowedModels = [ { provider = "zai"; id = "glm-5.3"; } ];
              latestModelsOnly = true;
              allowedTools = [ ];
              worktreeRoot = null;
              maxDepth = 1;
              nesting = false;
              repos = [ ];
              gateBypassAllowed = false;
              gateMaxRoundsCeiling = 3;
              workspaceOwnerCheckoutAllowed = false;
              maxRunnable = 4;
              maxResidentWorkers = 8;
              maxOpenAgents = 32;
            };
            # HM-level wiring for subagentsAllowedTools: the read-only
            # ast_grep_search tool by default, the least-privilege
            # codegraph default only when a `codegraph` MCP server is
            # configured (never from yolo/codegraph-bootstrap state), and
            # Haystack's three read tools only when the Haystack client is
            # enabled and its server is in the registry. Minimal
            # evalModules with narrow leaf stubs only — never a full machine
            # config — so the conditional default cannot enable unrelated
            # options or recurse into the HM config.
            evalAllowedTools = evalAllowedToolsWith [ ];
            evalAllowedToolsWith = clientModules: mcpServers: piExtra: (nixpkgs.lib.evalModules {
              specialArgs = { pkgs = import nixpkgs { inherit system; }; };
              modules = clientModules ++ [
                ./nix/hm/pi.nix
                ({ lib, ... }: {
                  options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
                  options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
                  options.home.file = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  options.home.sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
                  options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
                  options.home.homeDirectory = lib.mkOption { type = lib.types.str; default = "/home/alice"; };
                  options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = false; };
                  options.smind.hm.dev.llm.merged.skills = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  options.smind.hm.dev.llm.merged.commands = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  options.smind.hm.dev.llm.merged.memoryText = lib.mkOption { type = lib.types.str; default = ""; };
                  options.smind.hm.dev.llm.models.pi.provider = lib.mkOption { type = lib.types.str; default = "x"; };
                  options.smind.hm.dev.llm.models.pi.model = lib.mkOption { type = lib.types.str; default = "x"; };
                  options.smind.hm.dev.llm.models.pi.thinkingLevel = lib.mkOption { type = lib.types.str; default = "x"; };
                  options.smind.hm.dev.llm.fullscreenTui.enable = lib.mkOption { type = lib.types.bool; default = false; };
                })
                ({ ... }: {
                  config.smind.hm.dev.llm.enable = true;
                  config.programs.mcp.servers = mcpServers;
                  config.smind.hm.dev.llm.pi = piExtra;
                })
              ];
            }).config.smind.hm.dev.llm.pi.subagentsAllowedTools;
            absentDefault = evalAllowedTools { } { };
            presentDefault = evalAllowedTools { codegraph = { command = "/bin/false"; }; } { };
            disabledOverride = evalAllowedTools { codegraph = { command = "/bin/false"; }; } { subagentsAllowedTools = [ ]; };
            wildcardOverride = evalAllowedTools { codegraph = { command = "/bin/false"; }; } { subagentsAllowedTools = [ "mcp__codegraph__*" ]; };
            haystackServer = { haystack = { url = "http://127.0.0.1:47328/mcp"; }; };
            haystackReadGrant = [ "mcp__haystack__get" "mcp__haystack__search" "mcp__haystack__retrieve" ];
            # The Haystack client as this default sees it: its enable option. Without this module the composition
            # has no Haystack client at all, and a `haystack` entry in the registry is one registered by hand.
            haystackClient = enabled: { lib, ... }: {
              options.smind.hm.dev.llm.haystack.enable = lib.mkOption { type = lib.types.bool; default = enabled; };
            };
            haystackDefault = evalAllowedToolsWith [ (haystackClient true) ] haystackServer { };
            bothDefault = evalAllowedToolsWith [ (haystackClient true) ] ({ codegraph = { command = "/bin/false"; }; } // haystackServer) { };
            handRegisteredWithoutClient = evalAllowedTools haystackServer { };
            handRegisteredClientDisabled = evalAllowedToolsWith [ (haystackClient false) ] haystackServer { };
            enabledWithoutServer = evalAllowedToolsWith [ (haystackClient true) ] { } { };
            haystackDisabledOverride = evalAllowedToolsWith [ (haystackClient true) ] haystackServer { subagentsAllowedTools = [ ]; };
            haystackOwnOverride = evalAllowedToolsWith [ (haystackClient true) ] haystackServer { subagentsAllowedTools = [ "mcp__haystack__get" ]; };
            # HM-level wiring for subagentsWorktreeRoot: null by default,
            # absolute paths pass through as literal strings, and relative or
            # empty values trip the absolute-path assertion. Same narrow leaf
            # stubs as above; the standalone pi module never references yolo
            # options (only documents the explicit extraReadWritePaths binding).
            evalPiWithModules = extraModules: piExtra: historian: (nixpkgs.lib.evalModules {
              specialArgs = { pkgs = import nixpkgs { inherit system; }; };
              modules = [
                ./nix/hm/pi.nix
                ({ lib, ... }: {
                  options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
                  options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
                  options.home.file = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  options.home.sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
                  options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
                  options.home.homeDirectory = lib.mkOption { type = lib.types.str; default = "/home/alice"; };
                  options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = false; };
                  options.smind.hm.dev.llm.merged.skills = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  options.smind.hm.dev.llm.merged.commands = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  options.smind.hm.dev.llm.merged.memoryText = lib.mkOption { type = lib.types.str; default = ""; };
                  options.smind.hm.dev.llm.models.pi.provider = lib.mkOption { type = lib.types.str; default = "x"; };
                  options.smind.hm.dev.llm.models.pi.model = lib.mkOption { type = lib.types.str; default = "x"; };
                  options.smind.hm.dev.llm.models.pi.thinkingLevel = lib.mkOption { type = lib.types.str; default = "x"; };
                  options.smind.hm.dev.llm.fullscreenTui.enable = lib.mkOption { type = lib.types.bool; default = false; };
                })
                ({ ... }: {
                  config.smind.hm.dev.llm.enable = true;
                  config.smind.hm.dev.llm.pi = piExtra;
                  config.programs.pi.historian = historian;
                })
              ] ++ extraModules;
            }).config;
            evalPi = evalPiWithModules [ ];
            evalWorktree = piExtra: evalPi piExtra { };
            historianDefaultModel = { provider = "openai-codex"; id = (import ./nix/lib/pi-catalog.nix).latestCodexSolModel; thinking = "medium"; };
            historianOptions = { journalRoot = "/srv/pi-journals"; model = { provider = "fixture"; id = "custom"; thinking = "high"; }; };
            historianConfigured = evalPi { } historianOptions;
            historianUnconfigured = evalPi { } { model = null; };
            historianChronicleOptions = { endpoint = "https://chronicle.example"; tokenFile = "/run/user/1000/chronicle-token"; collectorNamespace = "historian-fixture"; };
            historianChronicleConfigured = evalPi { } { model = null; chronicle = historianChronicleOptions; };
            historianChronicleUnicode = evalPi { } { chronicle = historianChronicleOptions // { collectorNamespace = nixpkgs.lib.concatStrings (nixpkgs.lib.replicate 129 "é"); }; };
            historianChronicleInvalid = map (patch: evalPi { } { chronicle = historianChronicleOptions // patch; }) [
              { endpoint = "http://remote.example"; } { endpoint = "https://chronicle.example/other"; }
              { tokenFile = "relative/token"; } { tokenFile = "/nix/store/token"; }
              { collectorNamespace = " "; }
            ];
            historianInvalid = evalPi { } { journalRoot = "relative"; };
            historianInvalidModels = map (model: evalPi { } { inherit model; }) [
              (historianOptions.model // { provider = ""; })
              (historianOptions.model // { id = ""; })
            ];
            worktreeDefault = (evalWorktree { }).smind.hm.dev.llm.pi.subagentsWorktreeRoot;
            worktreeCustom = (evalWorktree { subagentsWorktreeRoot = "/srv/nvme/subagents-worktrees"; }).smind.hm.dev.llm.pi.subagentsWorktreeRoot;
            worktreeManagedDefault = (evalWorktree { }).home.file ? "/home/alice/.pi/agent/subagents-policy.json";
            worktreeManagedCustom = (evalWorktree { subagentsWorktreeRoot = "/srv/nvme/subagents-worktrees"; }).home.file ? "/home/alice/.pi/agent/subagents-policy.json";
            worktreeInvalidAssertions = (evalWorktree { subagentsWorktreeRoot = "relative/path"; }).assertions;
            worktreeEmptyAssertions = (evalWorktree { subagentsWorktreeRoot = ""; }).assertions;
            # Scheduler limits: defaults mirror the extension (and leave the
            # file unmanaged); a changed limit manages it; misordered limits
            # trip the ordering assertion.
            limitsDefault = evalWorktree { };
            latestModelsOptOut = evalWorktree { subagentsAllowAllModels = false; subagentsLatestModelsOnly = false; };
            observerExtensions = builtins.filter (name: builtins.elem name [ "ponygirls-subagents" "ponygirls-historian" ])
              (map builtins.baseNameOf limitsDefault.programs.pi.settings.extensions);
            # Compaction: the summary limit of settings.json, and the thresholds the
            # compaction extension reads by model id (750000 for every model of the
            # pinned catalogue with a window of at least 1M tokens, and no other).
            compactionSettings = limitsDefault.programs.pi.settings.compaction;
            compactionDefaultsPath = "/home/alice/.pi/agent/compaction-defaults.json";
            compactionDefaults = builtins.fromJSON limitsDefault.home.file.${compactionDefaultsPath}.text;
            compactionCatalogModels = nixpkgs.lib.concatMap builtins.attrValues
              (builtins.attrValues (builtins.fromJSON (builtins.readFile ./nix/pkg/pi-coding-agent/model-data/anthropic.json)));
            compactionWideModelIds = nixpkgs.lib.unique (map (model: model.id) (builtins.filter (model: model.contextWindow >= 1000000) compactionCatalogModels));
            compactionNarrowModelIds = map (model: model.id) (builtins.filter (model: model.contextWindow < 1000000) compactionCatalogModels);
            compactionUnmanaged = evalPiWithModules [ { programs.pi.compaction.compactAtTokens = { }; } ] { } { };
            compactionCustom = evalPiWithModules [ { programs.pi.compaction.compactAtTokens = { fixture-model = 500000; }; } ] { } { };
            limitsCustom = evalWorktree { subagentsMaxRunnable = 8; subagentsMaxResidentWorkers = 12; };
            limitsMisordered = evalWorktree { subagentsMaxRunnable = 25; };
            failedLimitAssertion = assertions: builtins.any (a: !a.assertion && builtins.match ".*subagentsMaxRunnable.*" a.message != null) assertions;
            piSharedAssets = ((import ./nix/hm/yolo.nix { inherit inputs; }) {
              inherit pkgs;
              lib = nixpkgs.lib;
              config = { };
            }).options.smind.hm.dev.llm.yolo.piSharedAssets.default;
            managedPiConfigured = evalPiWithModules [ {
              smind.hm.dev.llm.merged = {
                skills.fixture = "fixture skill";
                commands.fixture = "fixture prompt";
                memoryText = "fixture instructions";
              };
              programs.pi.keybindings."tui.select.confirm" = [ "enter" ];
              home.file."/home/alice/.pi/agent/models.json".text = "{}";
            } ] { subagentsAllowAllModels = true; } historianOptions;
            managedPiAssets = nixpkgs.lib.unique (nixpkgs.lib.concatMap (profile:
              let
                prefix = "${profile.programs.pi.configDir}/";
                names = builtins.filter (name:
                  nixpkgs.lib.hasPrefix prefix name || nixpkgs.lib.hasPrefix ".pi/agent/" name
                ) (builtins.attrNames profile.home.file);
              in map (name: builtins.head (nixpkgs.lib.splitString "/"
                (nixpkgs.lib.removePrefix ".pi/agent/" (nixpkgs.lib.removePrefix prefix name))
              )) names
            ) [ managedPiConfigured historianChronicleConfigured ]);
            missingPiAssets = builtins.filter (asset: !(builtins.elem asset piSharedAssets)) managedPiAssets;
          in
          assert builtins.attrNames listed == [ "allowedModels" "allowedTools" "gateBypassAllowed" "gateMaxRoundsCeiling" "latestModelsOnly" "maxDepth" "maxOpenAgents" "maxResidentWorkers" "maxRunnable" "nesting" "repos" "workspaceOwnerCheckoutAllowed" "worktreeRoot" ];
          assert listed == {
            maxDepth = 2;
            nesting = true;
            repos = [
              { repoId = "myrepo"; checkoutPath = "/home/user/src/myrepo"; readRoots = [ "/home/user/src/myrepo" ]; allowWriters = true; }
              { repoId = "other"; checkoutPath = "/o"; readRoots = [ "/o" "/o/lib" ]; allowWriters = false; }
            ];
            allowedModels = [ { provider = "meta"; id = "muse-spark-1.3"; } ];
            latestModelsOnly = false;
            allowedTools = [ "mcp__codegraph__codegraph_explore" ];
            worktreeRoot = "/srv/nvme/subagents-worktrees";
            gateBypassAllowed = true;
            gateMaxRoundsCeiling = null;
            workspaceOwnerCheckoutAllowed = true;
            maxRunnable = 8;
            maxResidentWorkers = 12;
            maxOpenAgents = 40;
          };
          assert open == {
            maxDepth = 1;
            nesting = false;
            repos = [ ];
            allowedModels = null;
            latestModelsOnly = true;
            allowedTools = [ ];
            worktreeRoot = null;
            gateBypassAllowed = false;
            gateMaxRoundsCeiling = 3;
            workspaceOwnerCheckoutAllowed = false;
            maxRunnable = 4;
            maxResidentWorkers = 8;
            maxOpenAgents = 32;
          };
          assert absentDefault == [ "ast_grep_search" ];
          assert presentDefault == [ "mcp__codegraph__codegraph_explore" "ast_grep_search" ];
          assert disabledOverride == [ ];
          assert wildcardOverride == [ "mcp__codegraph__*" ];
          assert haystackDefault == [ "ast_grep_search" ] ++ haystackReadGrant;
          assert bothDefault == [ "mcp__codegraph__codegraph_explore" "ast_grep_search" ] ++ haystackReadGrant;
          # A `haystack` entry registered by hand grants nothing, with the client absent or disabled; nor does an
          # enabled client whose server is not in the registry.
          assert handRegisteredWithoutClient == [ "ast_grep_search" ];
          assert handRegisteredClientDisabled == [ "ast_grep_search" ];
          assert enabledWithoutServer == [ "ast_grep_search" ];
          assert haystackDisabledOverride == [ ];
          assert haystackOwnOverride == [ "mcp__haystack__get" ];
          assert builtins.all (asset: builtins.elem asset managedPiAssets) [ "AGENTS.md" "skills" "prompts" "models.json" "keybindings.json" ];
          assert nixpkgs.lib.assertMsg (missingPiAssets == [ ]) "Pi Home Manager files missing from yolo shared assets: ${nixpkgs.lib.concatStringsSep ", " missingPiAssets}";
          assert builtins.all (asset: !(builtins.elem asset piSharedAssets)) [ "auth.json" "sessions" "historian.json" "historian-chronicle.json" ];
          assert worktreeDefault == null;
          assert worktreeCustom == "/srv/nvme/subagents-worktrees";
          assert worktreeManagedDefault == true;
          assert limitsDefault.smind.hm.dev.llm.pi.subagentsAllowAllModels;
          assert limitsDefault.smind.hm.dev.llm.pi.subagentsLatestModelsOnly;
          assert latestModelsOptOut.home.file ? "/home/alice/.pi/agent/subagents-policy.json";
          # The default tool grant differs from the extension's empty default: with
          # `subagentsAllowAllModels = false`, a hand-maintained file is left alone
          # only when the tool list is explicitly empty as well.
          assert (evalWorktree { subagentsAllowAllModels = false; }).home.file ? "/home/alice/.pi/agent/subagents-policy.json";
          assert !((evalWorktree { subagentsAllowAllModels = false; subagentsAllowedTools = [ ]; }).home.file ? "/home/alice/.pi/agent/subagents-policy.json");
          assert worktreeManagedCustom == true;
          assert builtins.any (a: !a.assertion && builtins.match ".*subagentsWorktreeRoot.*" a.message != null) worktreeInvalidAssertions;
          assert builtins.any (a: !a.assertion && builtins.match ".*subagentsWorktreeRoot.*" a.message != null) worktreeEmptyAssertions;
          assert limitsDefault.programs.pi.settings.httpIdleTimeoutMs == 900000;
          assert !(limitsDefault.programs.pi.settings.retry.provider ? timeoutMs);
          assert [ limitsDefault.smind.hm.dev.llm.pi.subagentsMaxRunnable limitsDefault.smind.hm.dev.llm.pi.subagentsMaxResidentWorkers limitsDefault.smind.hm.dev.llm.pi.subagentsMaxOpenAgents ] == [ 16 24 48 ];
          assert limitsDefault.home.file ? "/home/alice/.pi/agent/subagents-policy.json";
          assert limitsCustom.home.file ? "/home/alice/.pi/agent/subagents-policy.json";
          assert observerExtensions == [ "ponygirls-subagents" "ponygirls-historian" ];
          assert builtins.elem "ponygirls-cuckoo" (map builtins.baseNameOf limitsDefault.programs.pi.settings.extensions);
          assert builtins.elem "ponygirls-compaction" (map builtins.baseNameOf limitsDefault.programs.pi.settings.extensions);
          assert compactionSettings == { enabled = true; reserveTokens = 100000; keepRecentTokens = 20000; summaryTokens = 30000; };
          assert builtins.attrNames compactionDefaults == [ "compactAtTokens" "version" ] && compactionDefaults.version == 1;
          assert compactionDefaults.compactAtTokens.claude-fable-5-2 == 750000;
          assert compactionDefaults.compactAtTokens == nixpkgs.lib.genAttrs compactionWideModelIds (_: 750000);
          assert compactionNarrowModelIds != [ ] && builtins.all (id: !(compactionDefaults.compactAtTokens ? ${id})) compactionNarrowModelIds;
          assert !(compactionUnmanaged.home.file ? ${compactionDefaultsPath});
          assert builtins.fromJSON compactionCustom.home.file.${compactionDefaultsPath}.text == { version = 1; compactAtTokens = { fixture-model = 500000; }; };
          assert !(limitsDefault.home.file ? "/home/alice/.pi/agent/compaction.json");
          assert !(limitsDefault.home.file ? "/home/alice/.pi/agent/cuckoo.json");
          assert !(limitsDefault.home.file ? "/home/alice/.pi/agent/historian.json");
          assert builtins.fromJSON limitsDefault.home.file."/home/alice/.pi/agent/historian-defaults.json".text == { version = 1; journalRoot = null; model = historianDefaultModel; };
          assert !(historianUnconfigured.home.file ? "/home/alice/.pi/agent/historian-defaults.json");
          assert !(historianUnconfigured.home.file ? "/home/alice/.pi/agent/historian.json");
          assert !(historianConfigured.home.file ? "/home/alice/.pi/agent/historian.json");
          assert limitsDefault.programs.pi.historian.chronicle == null;
          assert !(limitsDefault.home.file ? "/home/alice/.pi/agent/historian-chronicle-defaults.json");
          assert !(historianChronicleConfigured.home.file ? "/home/alice/.pi/agent/historian-chronicle.json");
          assert !(historianChronicleConfigured.home.file ? "/home/alice/.pi/agent/historian-defaults.json");
          assert builtins.fromJSON historianChronicleConfigured.home.file."/home/alice/.pi/agent/historian-chronicle-defaults.json".text == historianChronicleOptions // { version = 1; };
          assert builtins.all (a: a.assertion) historianChronicleConfigured.assertions;
          assert builtins.all (a: a.assertion) historianChronicleUnicode.assertions;
          assert builtins.all (c: builtins.any (a: !a.assertion && builtins.match ".*historian.chronicle.*" a.message != null) c.assertions) historianChronicleInvalid;
          assert builtins.fromJSON historianConfigured.home.file."/home/alice/.pi/agent/historian-defaults.json".text == historianOptions // { version = 1; };
          assert builtins.all (a: a.assertion) historianConfigured.assertions;
          assert builtins.any (a: !a.assertion && builtins.match ".*historian.journalRoot.*" a.message != null) historianInvalid.assertions;
          assert builtins.all (c: builtins.any (a: !a.assertion && builtins.match ".*historian.model.*" a.message != null) c.assertions) historianInvalidModels;
          assert !(failedLimitAssertion limitsDefault.assertions);
          assert !(failedLimitAssertion limitsCustom.assertions);
          assert failedLimitAssertion limitsMisordered.assertions;
          pkgs.runCommandLocal "subagents-policy-shape-test" { } ''
            ${pkgs.jq}/bin/jq -e '.allowedModels == null and .latestModelsOnly == true and .allowedTools == ["ast_grep_search"] and .maxRunnable == 16 and .maxResidentWorkers == 24 and .maxOpenAgents == 48' ${limitsDefault.home.file."/home/alice/.pi/agent/subagents-policy.json".source}
            ${pkgs.jq}/bin/jq -e '.allowedModels == [] and .latestModelsOnly == false' ${latestModelsOptOut.home.file."/home/alice/.pi/agent/subagents-policy.json".source}
            touch $out
          '';
      in
      {
        # One pinned JVM/toolchain environment for all common-build modules.
        devShells.backend = self.devShells.${system}.chronicle.overrideAttrs (old:
          pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
            nativeBuildInputs = old.nativeBuildInputs ++ [ pkgs.bubblewrap pkgs.ripgrep pkgs.fd pkgs.findutils pkgs.gnugrep ];
            PI_MONOREPO_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            RITES_NODE = "${pkgs.nodejs_24}/bin/node";
            RITES_BWRAP = "${pkgs.bubblewrap}/bin/bwrap";
            RITES_CA_BUNDLE = "${pkgs.cacert}/etc/ssl/certs/ca-bundle.crt";
            RITES_TOOLCHAIN_PATH = pkgs.lib.makeBinPath [ pkgs.nodejs_24 pkgs.bash pkgs.git pkgs.ripgrep pkgs.fd pkgs.coreutils pkgs.findutils pkgs.gnugrep ];
            MANURE_POSIX_LIBRARY = "${(pkgs.callPackage ./nix/pkg/manure/posix.nix { }).shared}/lib/libmanure_posix.so";
            MANURE_POSIX_STATIC = "${(pkgs.callPackage ./nix/pkg/manure/posix.nix { }).static}/lib";
          });
        devShells.chronicle = pkgs.mkShell ({
          packages = [ chronicleTools.graal chronicleTools.baboon chronicleTools.sbt chronicleTools.postgres pkgs.nodejs_24 pkgs.python3 pkgs.git pkgs.pkg-config pkgs.zlib pkgs.openssl pkgs.stdenv.cc ]
            # `unshare` and `ip` for the network namespaces of chronicle/web/tests-browser/run-all.mjs (CHRONICLE_BROWSER_NETNS).
            ++ pkgs.lib.optionals pkgs.stdenv.hostPlatform.isLinux [ pkgs.util-linux pkgs.iproute2 ];
          JAVA_HOME = chronicleTools.graal.home;
          GRAALVM_HOME = chronicleTools.graal.home;
          CHRONICLE_NATIVE_IMAGE_FLAGS = pkgs.lib.concatStringsSep " " chronicleTools.nativeImageFlags;
          SBT_LAUNCH_JAR = chronicleTools.launcher;
          SBT_JAVA_OPTS = "-Dsbt.override.build.repos=true -Dsbt.repository.config=${chronicleTools.repositories}";
          PG_BIN = "${chronicleTools.postgres}/bin";
          POSTGRES_HOME = chronicleTools.postgres;
          BABOON = "${chronicleTools.baboon}/bin/baboon";
          PLAYWRIGHT_BROWSERS_PATH = "${pkgs.playwright-driver.browsers}";
          PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = "1";
          FONTCONFIG_FILE = pkgs.makeFontsConf { fontDirectories = [ pkgs.dejavu_fonts ]; };
        } // pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
          # The server nix/tests/with-owned-clickhouse.py owns for the suites of shared/clickhouse-runtime.
          CLICKHOUSE_BIN = "${pkgs.clickhouse}/bin/clickhouse";
          # What nix/tests/with-power-loss-clickhouse.py needs besides the server (the engine's power-loss acceptance, on demand).
          PONYGIRLS_POWER_LOSS_TOOLS = "${import ./nix/tests/power-loss/tools.nix { inherit pkgs; }}";
          # The managed provider's manifest for the server nix/tests/with-provisioned-clickhouse.py starts (the provisioned lane).
          PONYGIRLS_CLICKHOUSE_MANIFEST = "${(import ./nix/tests/provisioned-clickhouse-fixture.nix { inherit pkgs; }).manifest}";
        });
        packages = {
          llm-skills = skills.package;
          llm-contexts = contexts.package;
          llm-context-with-env = pkgs.runCommandLocal "context-with-env.md" { } ''
            : "${skills.package}"
            cp ${pkgs.writeText "context-with-env-body" (contexts.general + "\n\n" + skills.environmentContent)} "$out"
          '';
          claude-code = pkgs.callPackage ./nix/pkg/claude-code/package.nix { };
          codex = pkgs.callPackage ./nix/pkg/codex/package.nix { };
          pi-coding-agent = pkgs.callPackage ./nix/pkg/pi-coding-agent/package.nix { };
          pi-claude-code = pkgs.callPackage ./nix/pkg/pi-claude-code/package.nix {
            pi-coding-agent = self.packages.${system}.pi-coding-agent;
          };
          pi-claude-code-subagents = pkgs.callPackage ./nix/pkg/pi-claude-code-subagents/package.nix {
            inherit (self.packages.${system}) pi-coding-agent pi-claude-code ponygirls-pi-extensions;
          };
          ponygirls-pi-ui = pkgs.callPackage ./nix/pkg/pi-extensions/ponygirls-pi-ui/package.nix { inherit (self.packages.${system}) pi-coding-agent ponygirls-pi-settings; };
          ponygirls-pi-settings = pkgs.callPackage ./nix/pkg/pi-extensions/ponygirls-pi-settings/package.nix { pi-coding-agent = self.packages.${system}.pi-coding-agent; };
          ponygirls-pi-extensions = pkgs.callPackage ./nix/pkg/pi-extensions/package.nix {
            inherit (self.packages.${system}) ponygirls-pi-ui ponygirls-pi-settings;
          };
          pi-search-hub = pkgs.callPackage ./nix/pkg/pi-search-hub/package.nix {
            inherit (self.packages.${system}) pi-coding-agent ponygirls-pi-ui;
          };
          codegraph = pkgs.callPackage ./nix/pkg/codegraph/package.nix { src = inputs.codegraph; };
          crawl4ai-mcp = pkgs.callPackage ./nix/pkg/crawl4ai/mcp.nix { };
          tokemon = pkgs.callPackage ./nix/pkg/tokemon/package.nix { };
          tui-tmux = pkgs.callPackage ./nix/pkg/tui-tmux/default.nix { };
          haystack = self.lib.mkHaystackPackage { inherit pkgs; };
          haystack-cli = self.lib.mkHaystackClientPackage { inherit pkgs; };
          chronicle-cli = self.lib.mkChronicleClientPackage { inherit pkgs; };
          service-test-fixture-tools = pkgs.callPackage ./nix/pkg/services/test-fixture-tools.nix { };
          haystack-proxy-fixture = import ./nix/tests/haystack-proxy-fixture.nix { inherit pkgs nixpkgs; haystackModule = self.nixosModules.haystack; haystackPackage = self.packages.${system}.haystack; };
          service-postgres-tools = pkgs.callPackage ./nix/pkg/services/postgres-tools.nix { };
          manure-clients = self.lib.mkManureClientPackage { inherit pkgs; };
          manure = self.lib.mkManurePackage { inherit pkgs; };
          chronicle-collector = pkgs.callPackage ./nix/pkg/chronicle/collector.nix { };
          chronicle-web = pkgs.callPackage ./nix/pkg/chronicle/web.nix { };
          rites-web = pkgs.callPackage ./nix/pkg/rites/web.nix { };
          ontology-web = pkgs.callPackage ./nix/pkg/ontology/web.nix { };
        } // pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
          chronicle = self.lib.mkChroniclePackage { inherit pkgs; };
          blabber = self.lib.mkBlabberPackage { inherit pkgs; };
          rites = self.lib.mkRitesPackage { inherit pkgs; };
          ontology = self.lib.mkOntologyPackage { inherit pkgs; };
          ontology-worker = self.packages.${system}.ontology.worker;
          rites-worker = self.packages.${system}.rites.worker;
          manure-posix-shared = (pkgs.callPackage ./nix/pkg/manure/posix.nix { }).shared;
          manure-posix-static = (pkgs.callPackage ./nix/pkg/manure/posix.nix { }).static;
          chronicle-native-dev = self.packages.${system}.chronicle.nativeArtifact;
          chronicle-update-sbt-lock = pkgs.callPackage ./nix/pkg/chronicle/update-lock.nix { lockfileGenerator = inputs.squish.packages.${system}.generate-lockfile; };
          crawl4ai = pkgs.callPackage ./nix/pkg/crawl4ai/package.nix { src = inputs.crawl4ai; };
          # Daemonless OCI images. The chronicle image wraps the default
          # package and therefore inherits its native build; a first
          # deployment wraps exact built store paths through lib.oci instead
          # (see nix/pkg/oci/default.nix).
          oci-haystack = (self.lib.oci { inherit pkgs; }).haystack { package = self.packages.${system}.haystack; };
          oci-manure = (self.lib.oci { inherit pkgs; }).manure { package = self.packages.${system}.manure; };
          oci-chronicle = (self.lib.oci { inherit pkgs; }).chronicle { package = self.packages.${system}.chronicle; };
          oci-crawl4ai = (self.lib.oci { inherit pkgs; }).crawl4ai {
            package = self.packages.${system}.crawl4ai;
            browsers = self.packages.${system}.crawl4ai.passthru.browsers;
          };
          oci-postgres = (self.lib.oci { inherit pkgs; }).postgres { };
          oci-redis = (self.lib.oci { inherit pkgs; }).redis { };
          reattach-llm = pkgs.callPackage ./nix/pkg/reattach-llm/default.nix { };
          yolo = pkgs.callPackage ./nix/pkg/yolo/default.nix { };
        } // pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isDarwin {
          yolo-darwin = pkgs.callPackage ./nix/pkg/yolo-darwin/default.nix {
            claude-code-sandbox = inputs.claude-code-sandbox.packages.${system}.default;
          };
          yolo = self.packages.${system}.yolo-darwin;
        };
        checks = {
          llm-skills = self.packages.${system}.llm-skills;
          llm-skills-validation = import ./nix/tests/llm-skills-validation.nix { inherit pkgs; };
          agentic-services-credentials = import ./nix/tests/agentic-services-credentials.nix { inherit pkgs; };
          crawl4ai-hm-eval = import ./nix/tests/crawl4ai-hm-eval.nix { inherit pkgs nixpkgs; };
          codex-mcp-guard-hm-eval = import ./nix/tests/codex-mcp-guard-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          chronicle-web = self.packages.${system}.chronicle-web;
          chronicle-collector = self.packages.${system}.chronicle-collector;
          default-models = defaultModelsCheck;
          pi-providers-hm-eval = pkgs.callPackage ./nix/tests/pi-providers-hm-eval.nix { };
          pi-login-model-workaround = self.packages.${system}.pi-coding-agent.override { loginModelWorkaround = true; };
          general-context-hm-eval = import ./nix/tests/general-context-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          agent-memory-hm-eval = import ./nix/tests/agent-memory-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          haystack-memory-text-pins = import ./nix/tests/haystack-memory-text-pins.nix { inherit pkgs; };
          notify-module = pkgs.callPackage ./nix/tests/notify-module.nix { };
          atlassian-hm-eval = import ./nix/tests/atlassian-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          tui-terminal = self.packages.${system}.tui-tmux.tests.terminal;
          tui-hm-eval = import ./nix/hm/tui-tools-test.nix { inherit pkgs inputs; };
          haystack = self.packages.${system}.haystack;
          manure = self.packages.${system}.manure;
          manure-nixos-eval = import ./nix/tests/manure-nixos-eval.nix {
            inherit pkgs nixpkgs;
            manureModule = self.nixosModules.manure;
          };
          manure-hm-eval = import ./nix/tests/manure-hm-eval.nix {
            inherit pkgs nixpkgs inputs;
            manureModule = self.homeManagerModules.manure;
            yoloHmModule = import ./nix/hm/yolo.nix { inherit inputs; };
            podmanHmModule = import ./nix/hm/podman.nix;
          };
          service-cli-hm = import ./nix/tests/service-cli-hm.nix {
            inherit pkgs;
            chronicleModule = self.homeManagerModules.chronicle;
            haystackModule = self.homeManagerModules.haystack;
          };
          manure-client = import ./nix/tests/manure-client.nix {
            inherit pkgs;
            manurePackage = self.packages.${system}.manure;
          };
          manure-config = import ./nix/tests/manure-config.nix { inherit pkgs; manurePackage = self.packages.${system}.manure; };
          manure-backend = import ./nix/tests/manure-backend.nix { inherit pkgs; squishLib = inputs.squish.lib; };
          haystack-nixos-eval =
            let
              mkSystem = extra: (nixpkgs.lib.nixosSystem {
                inherit system;
                modules = [
                  self.nixosModules.haystack
                  ({ lib, ... }: lib.recursiveUpdate
                    {
                      system.stateVersion = "26.11";
                      smind.services.haystack.enable = true;
                      smind.services.haystack.database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/haystack"; passwordFile = "/run/secrets/haystack-database"; readinessUnit = "ponygirls-database-haystack.service"; };
                    }
                    extra)
                ];
              }).config;
              fullUsers = {
                operator = {
                  type = "human";
                  tokens.browser.tokenHashFile = "/run/secrets/human-sha";
                };
                w-agent = {
                  type = "agent";
                  tokens.default.tokenHashFile = "/run/secrets/agent-sha";
                };
              };
              fullClients = {
                alice.userId = "w-agent";
                alice.tokenId = "default";
                alice.tokenFile = "/run/secrets/agent-token";
              };
              full = mkSystem {
                smind.services.haystack.users = fullUsers;
                smind.services.haystack.clients = fullClients;
                smind.services.haystack.publicUrl = "https://memory.example.net";
              };
              serverOnly = mkSystem { smind.services.haystack.users = fullUsers; };
              externalEdge = mkSystem {
                smind.services.haystack.users = fullUsers;
                smind.services.haystack.clients = fullClients;
                smind.services.haystack.publicUrl = "https://memory.example.net";
                smind.services.haystack.proxy.enable = false;
              };
              # Negative cases run our module under evalModules with stubbed
              # NixOS options: full nixosSystem carries unrelated assertions
              # that fail in minimal configs. A case is refused by the
              # message of a failed assertion of ours; `accepted` holds the
              # same harness to a configuration that fails none.
              checked = extra: (nixpkgs.lib.evalModules {
                specialArgs = { pkgs = import nixpkgs { inherit system; }; };
                modules = [
                  self.nixosModules.haystack
                  ({ lib, ... }: {
                    options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
                    options.warnings = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; };
                    options.services = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.systemd = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.networking = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.users = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                  })
                  ({ lib, ... }: lib.recursiveUpdate
                    { smind.services.haystack.enable = true;
                  smind.services.haystack.database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/haystack"; passwordFile = "/run/secrets/haystack-database"; readinessUnit = "ponygirls-database-haystack.service"; }; }
                    extra)
                ];
              }).config;
              failed = extra: map (a: a.message) (builtins.filter (a: !a.assertion) (checked extra).assertions);
              refused = needle: extra: failed extra != [ ] && nixpkgs.lib.all (nixpkgs.lib.hasInfix needle) (failed extra);
              accepted = failed {
                smind.services.haystack.users = fullUsers;
                smind.services.haystack.clients = fullClients;
                smind.services.haystack.publicUrl = "https://memory.example.net";
              } == [ ];
              humanMapping = refused "every clients.<account> mapping must reference an existing agent userId" {
                smind.services.haystack.users = fullUsers;
                smind.services.haystack.clients.alice = {
                  userId = "operator";
                  tokenId = "browser";
                  tokenFile = "/run/secrets/x";
                };
              };
              unknownToken = refused "every clients.<account> mapping must reference an existing agent userId" {
                smind.services.haystack.users = fullUsers;
                smind.services.haystack.clients.alice = {
                  userId = "w-agent";
                  tokenId = "nope";
                  tokenFile = "/run/secrets/x";
                };
              };
              firewallWithoutProxy = refused "proxy.openFirewall without proxy.enable" {
                smind.services.haystack.users = fullUsers;
                smind.services.haystack.clients = fullClients;
                smind.services.haystack.publicUrl = "https://memory.example.net";
                smind.services.haystack.proxy.enable = false;
                smind.services.haystack.proxy.openFirewall = true;
              };
              # The same module on ClickHouse (`storage`, `clickhouse`): its units, what it refuses, its configurations.
              onClickhouse = import ./nix/tests/haystack-nixos-clickhouse-eval.nix { inherit pkgs nixpkgs; haystackModule = self.nixosModules.haystack; };
            in
            assert full.systemd.services.haystack.description != "";
            assert builtins.elem "multi-user.target" full.systemd.services.haystack.wantedBy;
            # Digest credentials load via LoadCredential, never store material.
            assert builtins.elem "haystack-hash-w-agent-default:/run/secrets/agent-sha"
              full.systemd.services.haystack.serviceConfig.LoadCredential;
            assert !full.services.postgresql.enable;
            assert builtins.elem "database-password:/run/secrets/haystack-database" full.systemd.services.haystack.serviceConfig.LoadCredential;
            # Setup waits for the database to exist (fresh clusters race without this).
            assert builtins.elem "ponygirls-database-haystack.service" full.systemd.services.haystack-setup.after;
            assert builtins.elem "ponygirls-database-haystack.service" full.systemd.services.haystack-setup.requires;
            # Server-only host: we enable no proxy and open no firewall ports.
            assert !serverOnly.services.nginx.enable;
            assert serverOnly.networking.firewall.allowedTCPPorts == [ ];
            # External edge (proxy.enable = false): no host virtual host and
            # no firewall ports, but the service itself is unaffected.
            assert !(externalEdge.services.nginx.virtualHosts ? "memory.example.net");
            assert externalEdge.networking.firewall.allowedTCPPorts == [ ];
            assert externalEdge.systemd.services.haystack.description != "";
            # Full host: proxy on, firewall still closed unless asked.
            assert full.services.nginx.virtualHosts ? "memory.example.net";
            assert full.services.nginx.virtualHosts."memory.example.net".root == "${full.smind.services.haystack.package}/share/haystack/web";
            assert full.services.nginx.virtualHosts."memory.example.net".locations."/".proxyPass == null;
            assert full.services.nginx.virtualHosts."memory.example.net".locations."/api/".proxyWebsockets;
            assert full.services.nginx.virtualHosts."memory.example.net".locations."/mcp".proxyWebsockets;
            assert full.networking.firewall.allowedTCPPorts == [ ];
            # PostgreSQL is the store unless `storage` says otherwise: the dump and its timer exist, no warning is given.
            assert full.smind.services.haystack.storage == "postgresql" && full.smind.services.haystack.clickhouse == null;
            assert full.systemd.services ? haystack-backup && full.systemd.timers ? haystack-backup;
            assert !(nixpkgs.lib.any (nixpkgs.lib.hasPrefix "smind.services.haystack") full.warnings);
            # Human credentials and unknown tokens are rejected as mappings.
            assert accepted;
            assert humanMapping;
            assert unknownToken;
            # Firewall ports without a managed proxy are rejected.
            assert firewallWithoutProxy;
            assert builtins.deepSeq onClickhouse.checked true;
            pkgs.runCommandLocal "haystack-nixos-eval-test" {
              nativeBuildInputs = [ pkgs.python3 ];
              renderings = builtins.toJSON onClickhouse.renderings;
              expected = builtins.toJSON onClickhouse.expected;
            } ''
              python3 ${./nix/tests/haystack-store-renderings-test.py} "$renderings" "$expected"
              touch $out
            '';
          haystack-hm-eval =
            let
              evalHaystackHm = sys: tokenFile: osConfig: (nixpkgs.lib.evalModules {
                specialArgs = { pkgs = import nixpkgs { system = sys; }; inherit osConfig; };
                modules = [
                  self.homeManagerModules.haystack
                  ({ lib, ... }: {
                    options.assertions = lib.mkOption {
                      type = lib.types.listOf lib.types.attrs;
                      default = [ ];
                    };
                    # Minimal stand-ins for the real HM options this client
                    # module contributes to (programs.mcp/codex, yolo vars,
                    # home.packages, home.username).
                    options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.programs.codex.settings = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = false; };
                    options.smind.hm.dev.llm.yolo.validatedSessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
                    options.smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkOption { type = lib.types.attrsOf lib.types.attrs; default = { }; };
                    options.smind.hm.dev.llm.assetBundles = lib.mkOption { type = lib.types.listOf lib.types.anything; default = [ ]; };
                    options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
                    options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
                  })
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
              linuxCfg = linuxMod.config.smind.hm.dev.llm.haystack;
              darwinCfg = darwinMod.config.smind.hm.dev.llm.haystack;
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
                  self.homeManagerModules.haystack
                  ({ lib, ... }: {
                    options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
                    options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.programs.codex.settings = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = true; };
                    options.smind.hm.dev.llm.yolo.validatedSessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
                    options.smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkOption { type = lib.types.attrsOf lib.types.attrs; default = { }; };
                    options.smind.hm.dev.llm.assetBundles = lib.mkOption { type = lib.types.listOf lib.types.anything; default = [ ]; };
                    options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
                    options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
                  })
                  # No explicit enable: auto-enable must resolve it.
                  ({ ... }: { })
                ];
              });
              mappedCfg = mappedMod.config.smind.hm.dev.llm.haystack;
              activityPlaceholder = "\${activityProjectId}";
              piListing = {
                description = nixpkgs.lib.removeSuffix "\n" (builtins.readFile ./nix/hm/haystack/listing.txt);
                toolExposure = { get = "direct"; search = "direct"; retrieve = "direct"; };
              };
            in
            assert nixpkgs.lib.all (a: a.assertion) runtimeMod.config.assertions;
            assert runtimeMod.config.smind.hm.dev.llm.yolo.validatedSessionVariables.HAYSTACK_TOKEN == "";
            assert linuxCfg.url == "http://127.0.0.1:47328";
            assert darwinCfg.url == "http://127.0.0.1:47328";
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
            assert nixpkgs.lib.hasInfix activityPlaceholder (builtins.readFile ./nix/hm/haystack/context.md);
            assert nixpkgs.lib.all (module: module.config.smind.hm.dev.llm.assetBundles == [ {
              context = [ (builtins.replaceStrings [ activityPlaceholder ] [ "agent-activity" ] (builtins.readFile ./nix/hm/haystack/context.md)) ];
              skills = nixpkgs.lib.genAttrs [ "haystack" "haystack-github-accounting" "haystack-skill-drafts" ]
                (name: builtins.readFile (./nix/hm/haystack/skills + "/${name}.md"));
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
            pkgs.runCommandLocal "haystack-hm-eval-test" { } "touch $out";
          runtime-token = pkgs.runCommandLocal "runtime-token-test"
            { nativeBuildInputs = [ pkgs.bash pkgs.coreutils pkgs.gnugrep ]; }
            ''
              bash ${./nix/lib/runtime-token-test.sh} ${./nix/lib/runtime-token.sh}
              touch $out
            '';
          # haystack-run wrapper: exact-byte accept/reject behavior.
          haystack-run-check =
            let
              evalWithToken = tokenFile: (nixpkgs.lib.evalModules {
                specialArgs = { pkgs = import nixpkgs { system = "x86_64-linux"; }; osConfig = null; };
                modules = [
                  self.homeManagerModules.haystack
                  ({ lib, ... }: {
                    options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
                    options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.programs.codex.settings = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
                    options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = false; };
                    options.smind.hm.dev.llm.yolo.validatedSessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
                    options.smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkOption { type = lib.types.attrsOf lib.types.attrs; default = { }; };
                    options.smind.hm.dev.llm.assetBundles = lib.mkOption { type = lib.types.listOf lib.types.anything; default = [ ]; };
                    options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
                    options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
                  })
                  ({ ... }: {
                    config.smind.hm.dev.llm.haystack = {
                      enable = true;
                      url = "http://127.0.0.1:47328";
                      inherit tokenFile;
                      userId = "workstation-agent";
                      tokenId = "default";
                      activityProjectId = "agent-activity";
                    };
                  })
                ];
              });
              good43 = nixpkgs.lib.concatStringsSep "" (builtins.genList (_: "A") 43);
              # A valid token file in the Nix store: the helper refuses it.
              storeTok = pkgs.writeText "haystack-store-token" good43;
              runFor = file: builtins.head (builtins.filter
                (p: (p.pname or p.name) == "haystack-run")
                (evalWithToken file).config.home.packages);
              storeRun = runFor storeTok;
              missingRun = runFor "/run/does-not-exist";
            in
            pkgs.runCommandLocal "haystack-run-test"
              { nativeBuildInputs = [ pkgs.coreutils pkgs.ripgrep ]; }
              ''
                # Runtime token files outside the store, in the build directory.
                printf '%s' '${good43}' > tok43
                printf '%s\n' '${good43}' > tok44
                printf 'short' > tokBad
                run=${missingRun}/bin/haystack-run
                if HAYSTACK_TOKEN_FILE=$PWD/tok43 $run > no-command.out 2> no-command.err; then echo 'unexpected: haystack-run without a command succeeded' >&2; exit 1; fi
                test ! -s no-command.out
                if grep -q "${good43}" no-command.err; then echo 'unexpected: the token in the stderr of haystack-run without a command' >&2; exit 1; fi
                HAYSTACK_TOKEN_FILE=$PWD/tok43 $run true
                HAYSTACK_TOKEN_FILE=$PWD/tok43 $run sh -c 'test "$HAYSTACK_TOKEN" = "${good43}"'
                HAYSTACK_TOKEN_FILE=$PWD/tok44 $run sh -c 'test "$HAYSTACK_TOKEN" = "${good43}"'
                if HAYSTACK_TOKEN_FILE=$PWD/tokBad $run true; then echo 'unexpected: haystack-run accepted a malformed token file' >&2; exit 1; fi
                if $run true; then echo 'unexpected: haystack-run accepted a missing token file' >&2; exit 1; fi
                HAYSTACK_TOKEN="${good43}" $run true
                if env HAYSTACK_TOKEN="${good43}" HAYSTACK_TOKEN_FILE=$PWD/tok43 $run true; then echo 'unexpected: haystack-run accepted both HAYSTACK_TOKEN and HAYSTACK_TOKEN_FILE' >&2; exit 1; fi
                # A configured token file in the Nix store is refused.
                if ${storeRun}/bin/haystack-run true 2> store.err; then echo 'unexpected: haystack-run accepted a token file in the Nix store' >&2; exit 1; fi
                grep -q -x 'runtime-token: HAYSTACK_TOKEN: token file resolves into the Nix store' store.err
                # The wrapper embeds the token FILE path, never its content.
                if rg -q "${good43}" ${storeRun}; then echo 'unexpected: the token content in the haystack-run package' >&2; exit 1; fi
                touch $out
              '';
          pi-codegraph-wiring = import ./nix/lib/pi-codegraph-test.nix { inherit pkgs; };
          ponygirls-ast-grep = pkgs.runCommand "ponygirls-ast-grep-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git ];
            PI_AST_GREP_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_AST_GREP_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-ast-grep/index.ts";
            PONYGIRLS_AST_GREP_BIN = pkgs.lib.getExe pkgs.ast-grep;
            PONYGIRLS_AST_GREP_GIT_BIN = pkgs.lib.getExe pkgs.git;
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME="$TMPDIR"
            cp -r ${./nix/pkg/pi-extensions/ponygirls-ast-grep} ponygirls-ast-grep
            chmod u+w ponygirls-ast-grep
            # The tests send a subagent's calls through the subagents
            # extension's own dispatcher, so both trees share node_modules.
            mkdir ponygirls-subagents
            cp -r ${./nix/pkg/pi-extensions/ponygirls-subagents/src} ponygirls-subagents/src
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_AST_GREP_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_AST_GREP_SDK_ROOT/node_modules/@earendil-works/pi-agent-core" node_modules/@earendil-works/pi-agent-core
            ln -s "$PI_AST_GREP_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_AST_GREP_SDK_ROOT/node_modules/@types" node_modules/@types
            cd ponygirls-ast-grep
            tsc -p tsconfig.json
            node --test *.test.ts *.test.mjs
            touch $out
          '';
          codegraph-bootstrap = pkgs.runCommand "codegraph-bootstrap-test" {
            nativeBuildInputs = [ pkgs.bash ];
            CODEGRAPH_TELEMETRY = "0";
          } ''
            export HOME="$TMPDIR"
            cp ${./nix/pkg/yolo/codegraph-bootstrap.sh} codegraph-bootstrap.sh
            cp ${./nix/pkg/yolo/codegraph-bootstrap-test.sh} codegraph-bootstrap-test.sh
            bash ./codegraph-bootstrap-test.sh ${self.packages.${system}.codegraph}/bin/codegraph ${pkgs.jq}/bin/jq ${pkgs.git}/bin/git
            touch $out
          '';
          ponygirls-codegraph = pkgs.runCommand "ponygirls-codegraph-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git pkgs.flock ];
            PI_CODEGRAPH_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PONYGIRLS_CODEGRAPH_BIN = "${self.packages.${system}.codegraph}/bin/codegraph";
            PONYGIRLS_CODEGRAPH_FLOCK_BIN = "${pkgs.flock}/bin/flock";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME="$TMPDIR"
            cp -r ${./nix/pkg/pi-extensions/ponygirls-codegraph} ponygirls-codegraph
            chmod -R u+w ponygirls-codegraph
            cd ponygirls-codegraph
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_CODEGRAPH_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_CODEGRAPH_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_CODEGRAPH_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test *.test.ts
            touch $out
          '';
          subagents-policy-shape = subagentsPolicyShapeCheck;
          tokemon = self.packages.${system}.tokemon;
          ponygirls-yolo-badge = pkgs.runCommand "ponygirls-yolo-badge-test" {
            nativeBuildInputs = [ pkgs.nodejs ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            node --test ${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-yolo-badge.test.mjs
            touch $out
          '';
          ponygirls-quirk-kimi-401-retry = pkgs.runCommand "ponygirls-quirk-kimi-401-retry-test" {
            nativeBuildInputs = [ pkgs.bun ];
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            cd pi-extensions
            bun test ponygirls-quirk-kimi-401-retry.test.ts
            touch $out
          '';
          ponygirls-openai-fast = pkgs.runCommand "ponygirls-openai-fast-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_PACKAGE_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_PACKAGE_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_PACKAGE_ROOT/node_modules/@types" node_modules/@types
            tsc --noEmit --strict --skipLibCheck --allowImportingTsExtensions --target ES2022 --module ESNext --moduleResolution bundler ponygirls-openai-fast.ts
            node --test ponygirls-openai-fast.test.mjs
            touch $out
          '';
          ponygirls-codex-limits = pkgs.runCommand "ponygirls-codex-limits-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_PACKAGE_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp -r ${./nix/pkg/pi-extensions/ponygirls-codex-limits} codex-limits
            mkdir -p ponygirls-subagents/src
            cp ${./nix/pkg/pi-extensions/ponygirls-subagents/src/parent-models.ts} ponygirls-subagents/src/parent-models.ts
            cp ${./nix/pkg/pi-extensions/ponygirls-subagents/src/errors.ts} ponygirls-subagents/src/errors.ts
            chmod -R u+w codex-limits
            cd codex-limits
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_PACKAGE_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_PACKAGE_ROOT/node_modules/@earendil-works/pi-ai" node_modules/@earendil-works/pi-ai
            ln -s "$PI_PACKAGE_ROOT/node_modules/@types" node_modules/@types
            tsc --strict --noEmit --skipLibCheck --target esnext --module esnext --moduleResolution bundler --allowImportingTsExtensions index.ts
            node --test tests.mjs subagents.test.mjs metadata.test.mjs
            test -f ${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-codex-limits/index.ts
            touch $out
          '';
          ponygirls-codex-risk-retry = pkgs.runCommand "ponygirls-codex-risk-retry-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_RETRY_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_RETRY_GOALS_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-codex-goals";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp ${./nix/pkg/pi-extensions/ponygirls-codex-risk-retry.ts} ponygirls-codex-risk-retry.ts
            cp ${./nix/pkg/pi-extensions/ponygirls-codex-risk-retry.test.mjs} ponygirls-codex-risk-retry.test.mjs
            mkdir -p node_modules/@earendil-works
            ln -s "$PI_RETRY_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_RETRY_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc --strict --noEmit --skipLibCheck --target esnext --module esnext --moduleResolution bundler --allowImportingTsExtensions ponygirls-codex-risk-retry.ts
            node --test ponygirls-codex-risk-retry.test.mjs
            touch $out
          '';
          ponygirls-model-stats = pkgs.runCommand "ponygirls-model-stats-test" {
            nativeBuildInputs = [ pkgs.nodejs ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            node --test ponygirls-model-stats-state.test.ts ponygirls-model-stats-collector.test.ts table-viewport.test.ts
            touch $out
          '';
          rites-web = self.packages.${system}.rites-web;
          pi-search-hub = self.packages.${system}.pi-search-hub;
          pi-claude-code = pkgs.callPackage ./nix/pkg/pi-claude-code/check.nix {
            inherit (self.packages.${system}) pi-coding-agent pi-claude-code;
          };
          pi-claude-code-subagents = pkgs.callPackage ./nix/pkg/pi-claude-code-subagents/check.nix {
            inherit (self.packages.${system}) pi-coding-agent pi-claude-code pi-claude-code-subagents ponygirls-pi-extensions;
          };
          pi-search-hub-eval = pkgs.callPackage ./nix/pkg/pi-search-hub/eval/check.nix {
            inherit (self.packages.${system}) pi-coding-agent pi-search-hub;
          };
          ponygirls-pi-ui = pkgs.runCommand "ponygirls-pi-ui-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            cp -r ${./nix/pkg/pi-extensions/ponygirls-pi-ui} ponygirls-pi-ui
            chmod -R u+w ponygirls-pi-ui
            cd ponygirls-pi-ui
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            : ${self.packages.${system}.ponygirls-pi-extensions}
            touch $out
          '';
          ponygirls-pi-settings = pkgs.runCommand "ponygirls-pi-settings-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions/ponygirls-pi-settings} ponygirls-pi-settings
            chmod -R u+w ponygirls-pi-settings
            cd ponygirls-pi-settings
            mkdir -p node_modules/@earendil-works ../node_modules/@ponygirls
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            ln -s ${self.packages.${system}.ponygirls-pi-settings} ../node_modules/@ponygirls/pi-settings
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            cd ..
            node --input-type=module -e 'import { parseToggleCommand } from "@ponygirls/pi-settings"; if (parseToggleCommand("on").enabled !== true) throw new Error("Compiled settings import failed")'
            test ! -e ${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-pi-settings
            test "$(readlink ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/pi-settings)" = ${self.packages.${system}.ponygirls-pi-settings}
            touch $out
          '';
          ponygirls-model-picker = pkgs.runCommand "ponygirls-model-picker-test" {
            nativeBuildInputs = [ pkgs.nodejs ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            node --test ponygirls-model-picker-state.test.ts model-generations.test.ts
            touch $out
          '';
          ponygirls-usage = pkgs.runCommand "ponygirls-usage-test" {
            nativeBuildInputs = [ pkgs.nodejs ];
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            node --test ponygirls-usage-state.test.ts
            touch $out
          '';
          ponygirls-codex-goals = pkgs.runCommand "ponygirls-codex-goals-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_GOALS_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp -r ${./nix/pkg/pi-extensions/ponygirls-codex-goals} ponygirls-codex-goals
            chmod -R u+w ponygirls-codex-goals
            cd ponygirls-codex-goals
            mkdir -p node_modules/@earendil-works
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_GOALS_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_GOALS_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_GOALS_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_GOALS_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            node --test tests/host.test.mjs
            touch $out
          '';
          ponygirls-context-archive = pkgs.runCommand "ponygirls-context-archive-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp -r ${./nix/pkg/pi-extensions/ponygirls-context-archive} context-archive
            chmod -R u+w context-archive
            cd context-archive
            mkdir -p node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            mkdir -p node_modules/@earendil-works
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.mjs
            touch $out
          '';
          ponygirls-compaction = pkgs.runCommand "ponygirls-compaction-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp -r ${./nix/pkg/pi-extensions/ponygirls-compaction} compaction
            # The defaults file's format and threshold rule, shared with ponygirls-subagents.
            cp ${./nix/pkg/pi-extensions/compaction-defaults.ts} compaction-defaults.ts
            chmod -R u+w compaction
            cd compaction
            mkdir -p node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            mkdir -p node_modules/@earendil-works
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.mjs
            touch $out
          '';
          ponygirls-cuckoo = pkgs.runCommand "ponygirls-cuckoo-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_CUCKOO_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-cuckoo/index.ts";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp -r ${./nix/pkg/pi-extensions/ponygirls-cuckoo} cuckoo
            chmod -R u+w cuckoo
            cd cuckoo
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.mjs
            touch $out
          '';
          ponygirls-historian = pkgs.runCommand "ponygirls-historian-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git ];
            PI_HISTORIAN_SUBAGENTS_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-subagents/index.ts";
            PI_SUBAGENTS_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            sdk=${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo
            cp -r ${./nix/pkg/pi-extensions/ponygirls-historian} ponygirls-historian
            mkdir -p ponygirls-decisions/src
            cp ${./nix/pkg/pi-extensions/ponygirls-decisions/src/project.ts} ponygirls-decisions/src/project.ts
            chmod -R u+w ponygirls-historian
            cd ponygirls-historian
            mkdir -p node_modules/@ponygirls node_modules/@earendil-works
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/chronicle-api node_modules/@ponygirls/chronicle-api
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$sdk" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$sdk/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$sdk/node_modules/typebox" node_modules/typebox
            ln -s "$sdk/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.mjs
            PI_HISTORIAN_EXTENSION=${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-historian/index.ts node --test tests/host.test.mjs
            touch $out
          '';
          ponygirls-decisions = pkgs.runCommand "ponygirls-decisions-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git ];
            PI_DECISIONS_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions/ponygirls-decisions} ponygirls-decisions
            chmod -R u+w ponygirls-decisions
            cd ponygirls-decisions
            mkdir -p node_modules/@earendil-works
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_DECISIONS_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_DECISIONS_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_DECISIONS_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_DECISIONS_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts tests/*.test.mjs
            touch $out
          '';
          # The Blabber extension: type check, then its Node suites (the in-memory service of the shared client
          # contract suite on a manual clock; the suite itself with the extension's HTTP client against that service
          # behind its loopback bridge). The suite is imported by its path in the repository, so both trees keep
          # their places: the extension under nix/pkg/pi-extensions, the suite under blabber/contract-suite, which
          # resolves the generated codecs and the Node type declarations as the check blabber-contract-suite does.
          ponygirls-blabber = pkgs.runCommand "ponygirls-blabber-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 ];
            PI_BLABBER_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            mkdir -p nix/pkg/pi-extensions blabber
            cp -r ${./blabber/contract-suite} blabber/contract-suite
            cp -r ${./blabber/api-shapes} blabber/api-shapes
            chmod -R u+w blabber/contract-suite blabber/api-shapes
            mkdir -p blabber/contract-suite/node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/blabber-api blabber/contract-suite/node_modules/@ponygirls/blabber-api
            ln -s "$PI_BLABBER_SDK_ROOT/node_modules/@types" blabber/contract-suite/node_modules/@types
            cp -r ${./nix/pkg/pi-extensions/ponygirls-blabber} nix/pkg/pi-extensions/ponygirls-blabber
            chmod -R u+w nix/pkg/pi-extensions/ponygirls-blabber
            cd nix/pkg/pi-extensions/ponygirls-blabber
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-extensions}/node_modules/@ponygirls/blabber-api node_modules/@ponygirls/blabber-api
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s ${self.packages.${system}.ponygirls-pi-settings} node_modules/@ponygirls/pi-settings
            ln -s "$PI_BLABBER_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_BLABBER_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_BLABBER_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_BLABBER_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            mkdir -p "$out/node"
            status=0
            # The sandbox's output is a terminal: without NO_COLOR a failure message carries ANSI sequences into the JUnit
            # XML, and the gate crashes instead of reporting.
            NO_COLOR=1 node --test --test-reporter=spec --test-reporter-destination=stdout \
              --test-reporter=junit --test-reporter-destination="$out/node/ponygirls-blabber.xml" \
              tests/*.test.ts tests/*.test.mjs || status=$?
            python3 ${./scripts/junit-gate.py} --counts "$out/counts.json" "$out/node"
            exit "$status"
          '';
          blabber-hm-eval = import ./nix/tests/blabber-hm-eval.nix { inherit pkgs nixpkgs inputs; };
          blabber-contract-suite = import ./nix/tests/blabber-contract-suite.nix { inherit pkgs; piExtensions = self.packages.${system}.ponygirls-pi-extensions; piSdk = self.packages.${system}.pi-coding-agent; };
          ponygirls-tokemon = pkgs.runCommand "ponygirls-tokemon-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp -r ${./nix/pkg/pi-extensions/ponygirls-tokemon} ponygirls-tokemon
            cp ${./nix/pkg/pi-extensions/model-generations.ts} model-generations.ts
            chmod -R u+w ponygirls-tokemon
            cd ponygirls-tokemon
            export TOKEMON_PYTHON_SOURCE=${./nix/pkg/tokemon/src}
            mkdir -p node_modules/@earendil-works
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-ai" node_modules/@earendil-works/pi-ai
            ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/pi-agent-core" node_modules/@earendil-works/pi-agent-core
            ln -s "$PI_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-tools-explorer = pkgs.runCommand "ponygirls-tools-explorer-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript ];
            PI_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_TOOLS_EXPLORER_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-tools-explorer";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            export HOME=$TMPDIR
            cp -r ${./nix/pkg/pi-extensions/ponygirls-tools-explorer} ponygirls-tools-explorer
            chmod -R u+w ponygirls-tools-explorer
            cd ponygirls-tools-explorer
            mkdir -p node_modules/@earendil-works node_modules/@ponygirls
            ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            for package in pi-ai pi-agent-core pi-tui; do
              ln -s "$PI_SDK_ROOT/node_modules/@earendil-works/$package" node_modules/@earendil-works/$package
            done
            ln -s "$PI_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_SDK_ROOT/node_modules/@types" node_modules/@types
            tsc -p tsconfig.json
            node --test tests/*.test.ts
            touch $out
          '';
          ponygirls-bg-tasks =
            let
              pi = self.packages.${system}.pi-coding-agent;
              # The same executables the Home Manager wrapper supplies (wrapper-args.nix).
              runtime = pkgs.callPackage ./nix/pkg/pi-extensions/ponygirls-bg-tasks/wrapper-args.nix { };
              isDarwin = pkgs.stdenv.hostPlatform.isDarwin;
              piWrapped = pkgs.runCommand "pi-bg-tasks-wrapped" { nativeBuildInputs = [ pkgs.makeWrapper ]; } ''
                makeWrapper ${pi}/bin/pi $out/bin/pi ${runtime.args}
              '';
            in
            pkgs.runCommand "ponygirls-bg-tasks-test" (runtime.env // {
              nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 pkgs.bash pkgs.coreutils pkgs.unixtools.ps ];
              __darwinAllowLocalNetworking = isDarwin;
              PI_BG_TASKS_SDK_ROOT = "${pi}/lib/node_modules/pi-monorepo";
              PI_BG_TASKS_PI = "${piWrapped}/bin/pi";
              PI_BG_TASKS_EXTENSION = "${self.packages.${system}.ponygirls-pi-extensions}/ponygirls-bg-tasks";
              PI_OFFLINE = "1";
              PI_TELEMETRY = "0";
            }) ''
              export HOME=$TMPDIR
              cp -r ${./nix/pkg/pi-extensions/ponygirls-bg-tasks} ponygirls-bg-tasks
              chmod -R u+w ponygirls-bg-tasks
              cd ponygirls-bg-tasks
              mkdir -p node_modules/@earendil-works
              mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
              ln -s "$PI_BG_TASKS_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/@earendil-works/pi-ai" node_modules/@earendil-works/pi-ai
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/@earendil-works/pi-agent-core" node_modules/@earendil-works/pi-agent-core
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/typebox" node_modules/typebox
              ln -s "$PI_BG_TASKS_SDK_ROOT/node_modules/@types" node_modules/@types
              tsc -p tsconfig.json
              python3 -m unittest discover -s tests -p '*_test.py'
              node --test tests/*.test.ts tests/*.test.mjs
              touch $out
            '';
          yolo-profile = pkgs.runCommand "yolo-profile-test" {
            nativeBuildInputs = [ pkgs.bash pkgs.jq pkgs.coreutils pkgs.gnugrep pkgs.gawk pkgs.python3 pkgs.sqlite pkgs.util-linux ];
          } ''
            cp -r ${./nix/pkg/yolo} yolo
            chmod -R u+w yolo
            cd yolo
            export YOLO_RUNTIME_TOKEN_HELPER=${import ./nix/lib/runtime-token.nix { inherit pkgs; }}
            bash llm-sandbox-test.sh
            python3 cowboy-ride-test.py -v
            bash profile-test.sh
            bash resource-limits-test.sh
            bash sandbox-entrypoint-test.sh
            touch $out
          '';
          yolo-tmux-broker = pkgs.runCommand "yolo-tmux-broker-test" {
            nativeBuildInputs = [ pkgs.python3 ];
            __darwinAllowLocalNetworking = pkgs.stdenv.hostPlatform.isDarwin;
          } ''
            install -Dm644 ${./nix/pkg/yolo/clipboard-proxy-tmux-test.py} yolo/clipboard-proxy-tmux-test.py
            install -Dm644 ${./nix/pkg/agent-notify/tmux-window-format.txt} agent-notify/tmux-window-format.txt
            python3 yolo/clipboard-proxy-tmux-test.py \
              ${self.packages.${system}.yolo.passthru.clipboardProxy}/bin/yolo-clipboard-proxy \
              ${pkgs.tmux}/bin/tmux
            touch $out
          '';
          yolo-managed-config-eval = import ./nix/tests/yolo-managed-config-eval.nix {
            inherit pkgs nixpkgs;
          };
          yolo-claude-dispatch = import ./nix/tests/yolo-claude-dispatch.nix {
            inherit pkgs nixpkgs;
          };
          yolo-darwin-profile = pkgs.runCommand "yolo-darwin-profile-test" {
            nativeBuildInputs = [ pkgs.bash pkgs.jq pkgs.coreutils pkgs.gnugrep pkgs.gawk pkgs.python3 pkgs.sqlite ];
          } ''
            cp -r ${./nix/pkg/yolo} yolo
            cp -r ${./nix/pkg/yolo-darwin} yolo-darwin
            chmod -R u+w yolo yolo-darwin
            export YOLO_RUNTIME_TOKEN_HELPER=${import ./nix/lib/runtime-token.nix { inherit pkgs; }}
            bash yolo-darwin/profile-test.sh
            touch $out
          '';
          yolo-token-registrations-eval = import ./nix/tests/yolo-token-registrations-eval.nix {
            inherit pkgs nixpkgs;
          };
          yolo-forge-tokens-eval = import ./nix/tests/yolo-forge-tokens-eval.nix {
            inherit pkgs nixpkgs;
            yoloHmModule = import ./nix/hm/yolo.nix { inherit inputs; };
          };
        } // pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
          chronicle = self.packages.${system}.chronicle;
          rites = self.packages.${system}.rites;
          rites-backend = pkgs.callPackage ./nix/pkg/rites/backend-tests.nix { squishLib = inputs.squish.lib; };
          rites-browser = pkgs.callPackage ./nix/pkg/rites/browser-tests.nix { };
          chronicle-backend = self.packages.${system}.chronicle.backendValidation;
          chronicle-protocol = self.packages.${system}.chronicle.protocolValidation;
          inherit (import ./nix/tests/jvm-suites.nix { inherit pkgs; squishLib = inputs.squish.lib; })
            chronicle-backend-full chronicle-clickhouse-jvm haystack-jvm haystack-clickhouse-jvm haystack-clickhouse-provisioned-jvm haystack-both-stores-jvm blabber-jvm
            blabber-clickhouse-jvm manure-clickhouse-jvm shared-jvm
            clickhouse-runtime-jvm
            service-auth-clickhouse-jvm retrieval-clickhouse-jvm;
          chronicle-browser = pkgs.callPackage ./nix/tests/chronicle-browser.nix { };
          chronicle-account-e2e = pkgs.callPackage ./nix/tests/chronicle-account-e2e.nix {
            chroniclePackage = self.packages.${system}.chronicle;
            fixtureTools = self.packages.${system}.service-test-fixture-tools;
          };
          chronicle-eval = pkgs.callPackage ./nix/tests/chronicle-eval.nix { };
          account-web-browser = pkgs.callPackage ./nix/tests/account-web-browser.nix { };
          manure-native = import ./nix/tests/manure-native.nix { inherit pkgs; manurePackage = self.packages.${system}.manure; };
          haystack-proxy = import ./nix/tests/haystack-proxy.nix { inherit pkgs inputs; haystackPackage = self.packages.${system}.haystack; };
          hm-service-unit-graph-vm = import ./nix/tests/hm-service-unit-graph-vm.nix {
            inherit pkgs;
            chronicleHmModule=self.homeManagerModules.chronicleServer;
            agenticHmModule=self.homeManagerModules.agenticServicesServer;
          };
          service-unit-graph-vm = import ./nix/tests/service-unit-graph-vm.nix {
            inherit pkgs nixpkgs;
            chronicleModule=self.nixosModules.chronicle;
            haystackModule=self.nixosModules.haystack;
            manureModule=self.nixosModules.manure;
          };
          # The managed ClickHouse provider's own units under real systemd: the NixOS module's, and Home Manager's user units.
          clickhouse-unit-graph-vm = import ./nix/tests/clickhouse-unit-graph-vm.nix { inherit pkgs; clickhouseModule = self.nixosModules.service-clickhouse; };
          hm-clickhouse-unit-graph-vm = import ./nix/tests/hm-clickhouse-unit-graph-vm.nix { inherit pkgs; clickhouseHmModule = self.homeManagerModules.service-clickhouse; };
          # What follows an end of the provider's server process by its unit's policy (a start at once, the pause, the start limit).
          clickhouse-unit-restart-policy-vm = import ./nix/tests/clickhouse-unit-restart-policy-vm.nix { inherit pkgs; clickhouseModule = self.nixosModules.service-clickhouse; };
          # Haystack's NixOS module on that provider, with the native server: the units at boot, the API, the server's restarts.
          haystack-clickhouse-vm = import ./nix/tests/haystack-clickhouse-vm.nix {
            inherit pkgs;
            haystackModule = self.nixosModules.haystack;
            haystackPackage = self.packages.${system}.haystack;
          };
          # The cut-over of that module from PostgreSQL to ClickHouse as an operator makes it: the generation with both
          # sections, the migration's unit (refused beside the server, stopped, started again, ended), the generation
          # that selects ClickHouse; the server under a heap bound. And the way back: the generation on the retired
          # PostgreSQL store refused, the unit of revert-store, the generation on PostgreSQL serving again.
          haystack-migrate-store-vm = import ./nix/tests/haystack-migrate-store-vm.nix {
            inherit pkgs;
            haystackModule = self.nixosModules.haystack;
            haystackPackage = self.packages.${system}.haystack;
          };
          # The migration's unit of the Home Manager module and the two of the way back in a user manager: their
          # graph, with a stand-in for the server.
          hm-haystack-migrate-store-unit-graph-vm = import ./nix/tests/hm-haystack-migrate-store-unit-graph-vm.nix {
            inherit pkgs;
            agenticHmModule = self.homeManagerModules.agenticServicesServer;
          };
          haystack-browser = import ./nix/tests/haystack-browser.nix {
            inherit pkgs;
            haystackPackage = self.packages.${system}.haystack;
            proxyFixture = self.packages.${system}.haystack-proxy-fixture;
            fixtureTools = self.packages.${system}.service-test-fixture-tools;
          };
          haystack-native = import ./nix/tests/haystack-native.nix { inherit pkgs; haystackPackage = self.packages.${system}.haystack; };
          # The same transport suites against the same executable, its configuration selecting ClickHouse, on a ClickHouse
          # server the check owns.
          haystack-clickhouse-native = import ./nix/tests/haystack-native.nix {
            inherit pkgs;
            haystackPackage = self.packages.${system}.haystack;
            storage = "clickhouse";
          };
          # What both module families render for PostgreSQL and for ClickHouse, given to the native check-config.
          haystack-module-config = import ./nix/tests/haystack-module-config.nix {
            inherit pkgs nixpkgs;
            haystackPackage = self.packages.${system}.haystack;
            haystackModule = self.nixosModules.haystack;
          };
          # `haystack-server migrate-store` as the same executable runs it, on an owned PostgreSQL database and an owned
          # ClickHouse server in one sandbox.
          haystack-migrate-store-native = import ./nix/tests/haystack-migrate-store-native.nix { inherit pkgs; haystackPackage = self.packages.${system}.haystack; };
          blabber = self.packages.${system}.blabber;
          blabber-native = import ./nix/tests/blabber-native.nix { inherit pkgs; blabberPackage = self.packages.${system}.blabber; };
          # The contract suite's real-server world against the packaged native executable on the owned fixture (U12).
          blabber-contract-native = import ./nix/tests/blabber-contract-native.nix {
            inherit pkgs;
            blabberPackage = self.packages.${system}.blabber;
            piExtensions = self.packages.${system}.ponygirls-pi-extensions;
          };
          # The dashboard in Chromium against the contract suite's in-memory service (U15); the package's build holds the
          # dashboard's type check and Node cases.
          blabber-browser = pkgs.callPackage ./nix/tests/blabber-browser.nix { blabberWeb = self.packages.${system}.blabber.web; };
          blabber-hm-server = import ./nix/tests/blabber-hm-server.nix { inherit pkgs; blabberPackage = self.packages.${system}.blabber; };
          # The listener the stack renders for Blabber, run by nginx in front of a recording stub backend.
          blabber-proxy = import ./nix/tests/blabber-proxy.nix { inherit pkgs; };
          chronicle-operations-example = import ./nix/tests/chronicle-operations-example.nix { inherit pkgs nixpkgs inputs; ponygirls = self; };
          readme-hm-server = import ./nix/tests/readme-hm-server.nix { inherit pkgs inputs; ponygirls = self; };
          shared-services-modules = import ./nix/tests/shared-services-modules.nix { inherit pkgs nixpkgs inputs; };
          service-accounts = import ./nix/tests/service-accounts.nix { inherit pkgs nixpkgs inputs; };
          shared-postgres-modules = import ./nix/tests/shared-postgres-modules.nix { inherit pkgs nixpkgs; };
          provider-credential-transports = import ./nix/tests/provider-credential-transports.nix { inherit pkgs; };
          shared-postgres = import ./nix/tests/shared-postgres.nix { inherit pkgs; };
          shared-clickhouse = import ./nix/tests/shared-clickhouse.nix { inherit pkgs; };
          shared-clickhouse-modules = import ./nix/tests/shared-clickhouse-modules.nix { inherit pkgs nixpkgs inputs; };
          chronicle-modules = import ./nix/tests/chronicle-modules.nix { inherit pkgs nixpkgs; chronicleModule = self.nixosModules.chronicle; };
          chronicle-hm-server = import ./nix/tests/chronicle-hm-server.nix { inherit pkgs; chronicleModule = self.homeManagerModules.chronicleServer; };
          agentic-services-hm-eval = import ./nix/tests/agentic-services-hm-eval.nix { inherit pkgs inputs; agenticServicesModule = self.homeManagerModules.agenticServicesServer; };
          chronicle-models = import ./nix/tests/chronicle-models.nix { inherit pkgs nixpkgs; chronicleModule = self.nixosModules.chronicle; };
          manure-direct-jni = pkgs.callPackage ./nix/pkg/manure/direct-jni.nix { };
          manure-posix-acceptance = pkgs.callPackage ./nix/pkg/manure/posix-acceptance.nix { squishLib = inputs.squish.lib; };
          backend-source = import ./nix/tests/backend-source.nix { inherit pkgs; };
          rites-worker-source = pkgs.callPackage ./nix/tests/rites-worker-source.nix { };
          chronicle-sbt-lock = import ./nix/tests/chronicle-sbt-lock.nix { inherit pkgs; };
          chronicle-sbt-lock-helper = let
            updater = pkgs.callPackage ./nix/pkg/chronicle/update-lock.nix {
              lockfileGenerator = pkgs.writeShellScriptBin "squish-lockfile" "exit 99";
            };
          in pkgs.runCommand "chronicle-sbt-lock-helper-test" { nativeBuildInputs = [ pkgs.python3 ]; } ''
            python3 ${./nix/pkg/chronicle/check-lock-guards.py} ${updater}/bin/chronicle-update-sbt-lock
            touch "$out"
          '';
          # The full suite requires Linux /proc process identity and bubblewrap.
          ponygirls-subagents = pkgs.runCommand "ponygirls-subagents-test" {
            nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.git pkgs.bubblewrap ];
            PI_SUBAGENTS_SDK_ROOT = "${self.packages.${system}.pi-coding-agent}/lib/node_modules/pi-monorepo";
            PI_OFFLINE = "1";
            PI_TELEMETRY = "0";
          } ''
            cp -r ${./nix/pkg/pi-extensions} pi-extensions
            chmod -R u+w pi-extensions
            cd pi-extensions
            mkdir -p node_modules/@earendil-works
            mkdir -p node_modules/@ponygirls && ln -s ${self.packages.${system}.ponygirls-pi-ui} node_modules/@ponygirls/pi-ui
            ln -s "$PI_SUBAGENTS_SDK_ROOT" node_modules/@earendil-works/pi-coding-agent
            ln -s "$PI_SUBAGENTS_SDK_ROOT/node_modules/@earendil-works/pi-tui" node_modules/@earendil-works/pi-tui
            ln -s "$PI_SUBAGENTS_SDK_ROOT/node_modules/@earendil-works/pi-ai" node_modules/@earendil-works/pi-ai
            ln -s "$PI_SUBAGENTS_SDK_ROOT/node_modules/@earendil-works/pi-agent-core" node_modules/@earendil-works/pi-agent-core
            ln -s "$PI_SUBAGENTS_SDK_ROOT/node_modules/typebox" node_modules/typebox
            ln -s "$PI_SUBAGENTS_SDK_ROOT/node_modules/@types" node_modules/@types
            cd ponygirls-subagents
            tsc -p tsconfig.json
            PI_SUBAGENTS_SDK_ROOT="$PI_SUBAGENTS_SDK_ROOT" node --test tests/*.test.ts
            touch $out
          '';
          podman-module = podmanModuleCheck;
          crawl4ai-startup = import ./nix/tests/crawl4ai-startup.nix { inherit pkgs; package = self.packages.${system}.crawl4ai; };
          oci-images = import ./nix/tests/oci-images.nix { inherit pkgs; oci = self.lib.oci { inherit pkgs; }; };
          crawl4ai-module =
            let
              crawl4aiConfig = (nixpkgs.lib.nixosSystem {
                inherit system;
                modules = [
                  self.nixosModules.crawl4ai
                  self.nixosModules.crawl4ai-isolation
                  ({
                    config,
                    lib,
                    ...
                  }: {
                    system.stateVersion = "26.11";
                    smind.services.crawl4ai = {
                      enable = true;
                      package = self.packages.${system}.crawl4ai;
                    };
                    smind.services.crawl4ai.isolation.enable = true;
                    assertions = [
                      {
                        assertion = config.systemd.services.crawl4ai.serviceConfig.User == "crawl4ai";
                        message = "crawl4ai service user";
                      }
                      {
                        assertion = config.systemd.services.crawl4ai-isolation.serviceConfig.Type == "oneshot";
                        message = "crawl4ai isolation unit";
                      }
                      {
                        assertion = builtins.elem 11235 config.networking.firewall.allowedTCPPorts;
                        message = "crawl4ai port";
                      }
                    ];
                  })
                ];
              }).config;
            in
            assert crawl4aiConfig.systemd.services ? crawl4ai-redis;
            assert !(crawl4aiConfig.systemd.services ? container-crawl4ai);
            assert !(crawl4aiConfig.systemd.services ? "container@crawl4ai");
            assert builtins.elem "container@crawl4ai.service" crawl4aiConfig.systemd.services.crawl4ai-isolation.requiredBy;
            assert builtins.elem "container@crawl4ai.service" crawl4aiConfig.systemd.services.crawl4ai-isolation.before;
            assert !(crawl4aiConfig.environment.etc ? "systemd/system/container@crawl4ai.service.d/isolation.conf");
            assert !(builtins.elem "f /var/lib/crawl4ai/redis-password 0400 crawl4ai crawl4ai -" crawl4aiConfig.systemd.tmpfiles.rules);
            pkgs.runCommandLocal "crawl4ai-module-test" { } ''
              test -n ${crawl4aiConfig.systemd.services.crawl4ai.serviceConfig.ExecStart}
              grep -q 'rm -f /var/lib/crawl4ai/redis-password' ${crawl4aiConfig.systemd.services.crawl4ai-redis.serviceConfig.ExecStart}
              touch "$out"
            '';
          crawl4ai-isolation-syntax = pkgs.runCommand "crawl4ai-isolation-syntax" { } ''
            substitute ${./nix/lib/crawl4ai-isolation.nft} "$out" \
              --replace-fail '@ifname@' ve-crawl4ai
            grep -q 'iifname "ve-crawl4ai"' "$out"
            grep -q '192.168.0.0/16' "$out"
          '';
        };
        # Tier F aggregates (`nix build .#verify-<service>`, scripts/verify) link their member checks; Tier X checks are
        # built only on demand (`nix build .#onDemand.<name>`), never by `nix flake check`.
        legacyPackages = pkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux (
          let
            checks = self.checks.${system};
            packages = self.packages.${system};
            chronicle = {
              inherit (checks) chronicle chronicle-backend-full chronicle-browser chronicle-account-e2e chronicle-web chronicle-collector chronicle-protocol
                chronicle-eval chronicle-modules chronicle-models chronicle-hm-server shared-jvm
                # Chronicle's ClickHouse storage, which no configuration selects yet, and the engine it is built on
                # (shared/clickhouse-runtime).
                chronicle-clickhouse-jvm clickhouse-runtime-jvm;
              inherit (packages) chronicle-cli;
            };
            haystack = {
              inherit (checks) haystack haystack-jvm haystack-native haystack-browser haystack-proxy haystack-nixos-eval
                haystack-hm-eval haystack-run-check shared-jvm account-web-browser
                # The agents' texts for Haystack as the memory pilot ran with them.
                haystack-memory-text-pins
                # The modules' renderings for both stores against the native check-config.
                haystack-module-config
                # Haystack's ClickHouse storage, and the engine and the two shared adapters it is built on
                # (shared/clickhouse-runtime, shared/service-auth-clickhouse, shared/retrieval-clickhouse).
                haystack-clickhouse-jvm clickhouse-runtime-jvm service-auth-clickhouse-jvm retrieval-clickhouse-jvm
                # The same storage as the restricted user of a database the managed ClickHouse provider made (nix/clickhouse).
                haystack-clickhouse-provisioned-jvm
                # The native executable serving its HTTP API on ClickHouse: haystack-native's suites on that store.
                haystack-clickhouse-native
                # The migration from PostgreSQL to ClickHouse (haystack-server migrate-store) on both owned stores: the
                # suites of the JVM, and the command as the native executable runs it.
                haystack-both-stores-jvm haystack-migrate-store-native
                # That migration as the unit of the NixOS module, in the cut-over of a deployment under real systemd.
                haystack-migrate-store-vm;
              inherit (packages) haystack-cli;
            };
            manure = {
              inherit (checks) manure manure-backend manure-native manure-client manure-config manure-direct-jni
                manure-posix-acceptance manure-nixos-eval manure-hm-eval shared-jvm account-web-browser
                # Manure's ClickHouse storage, which no configuration selects yet, and the engine it is built on
                # (shared/clickhouse-runtime).
                manure-clickhouse-jvm clickhouse-runtime-jvm;
            };
            blabber = {
              inherit (checks) blabber blabber-jvm blabber-native blabber-contract-native blabber-browser blabber-contract-suite blabber-hm-eval blabber-hm-server blabber-proxy
                ponygirls-blabber shared-jvm account-web-browser
                # Blabber's ClickHouse storage, which no configuration selects yet, and the engine and the two shared
                # adapters it is built on (shared/clickhouse-runtime, shared/service-auth-clickhouse, shared/retrieval-clickhouse).
                blabber-clickhouse-jvm clickhouse-runtime-jvm service-auth-clickhouse-jvm retrieval-clickhouse-jvm;
            };
            crossService = {
              inherit (checks) shared-services-modules service-accounts service-cli-hm shared-postgres shared-postgres-modules
                # The agents' texts of Haystack, Chronicle and Manure as the Home Manager modules render them together.
                agent-memory-hm-eval
                provider-credential-transports agentic-services-credentials agentic-services-hm-eval runtime-token oci-images
                service-unit-graph-vm hm-service-unit-graph-vm
                # The managed ClickHouse provider (nix/clickhouse), check for check beside the PostgreSQL provider's.
                shared-clickhouse shared-clickhouse-modules clickhouse-unit-graph-vm hm-clickhouse-unit-graph-vm clickhouse-unit-restart-policy-vm
                # Haystack on that provider under real systemd, beside the unit-graph checks of both providers.
                haystack-clickhouse-vm
                # The unit of Haystack's migration between the stores as the Home Manager stack renders it, in a user manager.
                hm-haystack-migrate-store-unit-graph-vm;
            };
          in {
            verify-chronicle = pkgs.linkFarm "verify-chronicle" chronicle;
            verify-haystack = pkgs.linkFarm "verify-haystack" haystack;
            verify-manure = pkgs.linkFarm "verify-manure" manure;
            verify-blabber = pkgs.linkFarm "verify-blabber" blabber;
            verify-all = pkgs.linkFarm "verify-all" (chronicle // haystack // manure // blabber // crossService);
            onDemand = {
              manure-vm = import ./nix/tests/manure-vm.nix {
                inherit pkgs nixpkgs;
                manureModule = self.nixosModules.manure;
                manureHmModule = self.homeManagerModules.manure;
                yoloHmModule = import ./nix/hm/yolo.nix { inherit inputs; };
                toolsHmModule = import ./nix/hm/tools.nix { inherit inputs; };
              };
              manure-portable-root = import ./nix/tests/manure-portable-root.nix { inherit pkgs; manurePackage = packages.manure; };
              backend-coassembly = pkgs.callPackage ./nix/tests/backend-coassembly.nix { squishLib = inputs.squish.lib; };
            };
          });
      })) // {
        homeManagerModules.dev-llm = import ./nix/hm/dev-llm.nix { inherit inputs; };
        homeManagerModules.chronicle = import ./nix/hm/chronicle.nix;
        homeManagerModules.chronicleServer = import ./nix/hm/chronicle-server.nix { mkChroniclePackage = self.lib.mkChroniclePackage; };
        homeManagerModules.agenticServicesServer = import ./nix/hm/agentic-services-server.nix { inherit inputs; };
        homeManagerModules.haystack = import ./nix/hm/haystack.nix;
        homeManagerModules.manure = import ./nix/hm/manure.nix;
        homeManagerModules.service-postgres = import ./nix/hm/service-postgres.nix;
        nixosModules.service-postgres = import ./nix/nixos/service-postgres.nix;
        # By path: Haystack's modules import the same files (as they import the PostgreSQL provider's), and a
        # configuration that imports both a service's module and this one then has the provider once, not twice.
        homeManagerModules.service-clickhouse = { imports = [ ./nix/hm/service-clickhouse.nix ]; };
        nixosModules.service-clickhouse = { imports = [ ./nix/nixos/service-clickhouse.nix ]; };
        # OCI image packaging: `lib.oci` exposes one spec per service plus the
        # generic mkServiceImage builder (see nix/pkg/oci/default.nix).
        lib.oci = { pkgs }: pkgs.callPackage ./nix/pkg/oci/default.nix { };
        lib.mkHaystackPackage = { pkgs }: pkgs.callPackage ./nix/pkg/haystack/package.nix { squishLib = inputs.squish.lib; };
        lib.mkHaystackClientPackage = { pkgs }: pkgs.callPackage ./nix/pkg/haystack/client.nix { };
        lib.mkChronicleClientPackage = { pkgs }: pkgs.callPackage ./nix/pkg/chronicle/client.nix { };
        lib.mkManureClientPackage = { pkgs }: pkgs.callPackage ./nix/pkg/manure/client.nix { };
        lib.mkManurePackage = { pkgs }: pkgs.callPackage ./nix/pkg/manure/package.nix { squishLib = inputs.squish.lib; };
        lib.mkBlabberPackage = { pkgs }: pkgs.callPackage ./nix/pkg/blabber/package.nix { squishLib = inputs.squish.lib; };
        lib.mkChroniclePackage = { pkgs }: pkgs.callPackage ./nix/pkg/chronicle/server.nix { squishLib = inputs.squish.lib; };
        lib.mkOntologyPackage = { pkgs }: pkgs.callPackage ./nix/pkg/ontology/package.nix {
          squishLib = inputs.squish.lib;
          pi-coding-agent = pkgs.callPackage ./nix/pkg/pi-coding-agent/package.nix { };
        };
        lib.mkRitesPackage = { pkgs }: pkgs.callPackage ./nix/pkg/rites/package.nix {
          squishLib = inputs.squish.lib;
          pi-coding-agent = pkgs.callPackage ./nix/pkg/pi-coding-agent/package.nix { };
        };
        nixosModules.chronicle = import ./nix/nixos/chronicle.nix { mkChroniclePackage = self.lib.mkChroniclePackage; };
        nixosModules.haystack = import ./nix/nixos/haystack.nix { mkHaystackPackage = self.lib.mkHaystackPackage; };
        nixosModules.manure = import ./nix/nixos/manure.nix { mkManurePackage = self.lib.mkManurePackage; };
        nixosModules.podman = import ./nix/nixos/podman.nix;
        nixosModules.crawl4ai = import ./nix/nixos/crawl4ai.nix;
        nixosModules.crawl4ai-isolation = import ./nix/nixos/crawl4ai-isolation.nix;
      };
}
