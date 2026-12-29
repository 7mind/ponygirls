# The declarative subagents-policy.json must stay complete: every
# field the extension's loadPolicy reads, with the hm-level empty
# readRoots rewritten to [checkoutPath] exactly like the extension.
{ pkgs, nixpkgs, inputs }:
let
  system = pkgs.stdenv.hostPlatform.system;
  mkPolicy = import ../lib/subagents-policy.nix;
  taskLimits = { perAgent = 1; total = 3; maxLifetimeMs = 30000; logMaxBytes = 8192; };
  listed = mkPolicy {
    allowAllModels = false;
    allowedModels = [ { provider = "meta"; id = "muse-spark-1.3"; } ];
    latestModelsOnly = false;
    allowedTools = [ "mcp__codegraph__codegraph_explore" ];
    toolSets.codegraph = [ "mcp__codegraph__*" ];
    defaultToolSets = [ "codegraph" ];
    backgroundTasks = taskLimits;
    worktreeRoot = "/srv/nvme/subagents-worktrees";
    maxDepth = 2;
    nesting = true;
    repos = [
      { repoId = "myrepo"; checkoutPath = "/home/user/src/myrepo"; readRoots = [ ]; allowWriters = true; }
      { repoId = "other"; checkoutPath = "/o"; readRoots = [ "/o" "/o/lib" ]; allowWriters = false; }
    ];
    gateBypassAllowed = true;
    gateOnPassedAllowed = true;
    gateMaxRoundsCeiling = null;
    gateCheckTimeoutCeilingMs = 987654;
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
    toolSets = { };
    defaultToolSets = [ ];
    backgroundTasks = taskLimits;
    worktreeRoot = null;
    maxDepth = 1;
    nesting = false;
    repos = [ ];
    gateBypassAllowed = false;
    gateOnPassedAllowed = false;
    gateMaxRoundsCeiling = 3;
    gateCheckTimeoutCeilingMs = 180000;
    workspaceOwnerCheckoutAllowed = false;
    maxRunnable = 4;
    maxResidentWorkers = 8;
    maxOpenAgents = 32;
  };
  stubOptions = { lib, ... }: {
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
  };
  # HM-level wiring for subagentsAllowedTools: the read-only
  # ast_grep_search tool, web tools with pi-search-hub, the least-privilege
  # codegraph default only when a `codegraph` MCP server is
  # configured (never from yolo/codegraph-bootstrap state), and
  # Haystack's three read tools only when the Haystack client is
  # enabled and its server is in the registry. Minimal
  # evalModules with narrow leaf stubs only — never a full machine
  # config — so the conditional default cannot enable unrelated
  # options or recurse into the HM config.
  evalAllowedTools = evalAllowedToolsWith [ ];
  evalAllowedToolsWith = clientModules: mcpServers: piExtra: (evalTools clientModules mcpServers piExtra).subagentsAllowedTools;
  evalTools = clientModules: mcpServers: piExtra: (nixpkgs.lib.evalModules {
    specialArgs = { pkgs = import nixpkgs { inherit system; }; };
    modules = clientModules ++ [
      ../hm/pi.nix
      stubOptions
      ({ ... }: {
        config.smind.hm.dev.llm.enable = true;
        config.programs.mcp.servers = mcpServers;
        config.smind.hm.dev.llm.pi = piExtra;
      })
    ];
  }).config.smind.hm.dev.llm.pi;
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
  withServers = evalTools [ (haystackClient true) ] ({ codegraph.command = "/bin/false"; } // haystackServer);
  shipped = (withServers { }).subagentsToolSets;
  # HM-level wiring for subagentsWorktreeRoot: relative or empty values
  # trip the absolute-path assertion. Same narrow leaf stubs as above;
  # the standalone pi module never references yolo options (only
  # documents the explicit read-write grant).
  evalPiWithModules = extraModules: piExtra: historian: (nixpkgs.lib.evalModules {
    specialArgs = { pkgs = import nixpkgs { inherit system; }; };
    modules = [
      ../hm/pi.nix
      stubOptions
      ({ ... }: {
        config.smind.hm.dev.llm.enable = true;
        config.smind.hm.dev.llm.pi = piExtra;
        config.programs.pi.historian = historian;
      })
    ] ++ extraModules;
  }).config;
  evalPi = evalPiWithModules [ ];
  evalWorktree = piExtra: evalPi piExtra { };
  historianDefaultModel = { provider = "openai-codex"; id = (import ../lib/pi-catalog.nix).latestCodexLunaModel; thinking = "medium"; };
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
  worktreeInvalidAssertions = (evalWorktree { subagentsWorktreeRoot = "relative/path"; }).assertions;
  worktreeEmptyAssertions = (evalWorktree { subagentsWorktreeRoot = ""; }).assertions;
  # Scheduler limits: the defaults manage the policy file (the default
  # model and tool settings differ from the extension's); misordered
  # limits trip the ordering assertion.
  limitsDefault = evalWorktree { };
  withoutSearchHub = (evalPiWithModules [ {
    programs.pi.settings.packages = nixpkgs.lib.mkForce [ "npm:fixture" ];
  } ] { } { }).smind.hm.dev.llm.pi;
  withoutBundle = (evalPiWithModules [ {
    smind.hm.dev.llm.enable = nixpkgs.lib.mkForce false;
    programs.pi.settings.packages = limitsDefault.programs.pi.settings.packages;
  } ] { } { }).smind.hm.dev.llm.pi;
  customPolicy = evalPiWithModules [ {
    smind.hm.dev.llm.pi.subagentsToolSets.corp = [ "service_read" ];
  } ] {
    subagentsToolSets = { corp = [ "service_list" ]; other = [ "service_*" ]; };
    subagentsDefaultToolSets = [ "corp" ];
    subagentsBackgroundTasks = taskLimits;
    subagentsGateCheckTimeoutCeilingMs = 7654321;
    subagentsGateOnPassedAllowed = true;
  } { };
  unmanaged = { subagentsAllowAllModels = false; subagentsAllowedTools = [ ]; };
  manages = extra: (evalWorktree (unmanaged // extra)).home.file ? "/home/alice/.pi/agent/subagents-policy.json";
  latestModelsOptOut = evalWorktree { subagentsAllowAllModels = false; subagentsLatestModelsOnly = false; };
  contextJunkieDefaults = { enabled = false; mainNested = false; nested = false; worktree = false; parent = false; global = false; };
  contextJunkieFile = cfg: builtins.fromJSON cfg.home.file."/home/alice/.pi/agent/context-junkie-defaults.json".text;
  contextJunkieLoads = cfg: nixpkgs.lib.count (path: builtins.baseNameOf path == "ponygirls-context-junkie") cfg.programs.pi.settings.extensions;
  observerExtensions = builtins.filter (name: builtins.elem name [ "ponygirls-subagents" "ponygirls-historian" ])
    (map builtins.baseNameOf limitsDefault.programs.pi.settings.extensions);
  # Compaction: the summary limit of settings.json, and the thresholds the
  # compaction extension reads by model id (750000 for every model of the
  # pinned catalogue with a window of at least 1M tokens, and no other).
  compactionSettings = limitsDefault.programs.pi.settings.compaction;
  compactionDefaultsPath = "/home/alice/.pi/agent/compaction-defaults.json";
  compactionDefaults = builtins.fromJSON limitsDefault.home.file.${compactionDefaultsPath}.text;
  compactionCatalogModels = nixpkgs.lib.concatMap builtins.attrValues
    (builtins.attrValues (builtins.fromJSON (builtins.readFile ../pkg/pi-coding-agent/model-data/anthropic.json)));
  compactionWideModelIds = nixpkgs.lib.unique (map (model: model.id) (builtins.filter (model: model.contextWindow >= 1000000) compactionCatalogModels));
  compactionNarrowModelIds = map (model: model.id) (builtins.filter (model: model.contextWindow < 1000000) compactionCatalogModels);
  compactionUnmanaged = evalPiWithModules [ { programs.pi.compaction.compactAtTokens = { }; } ] { } { };
  compactionCustom = evalPiWithModules [ { programs.pi.compaction.compactAtTokens = { fixture-model = 500000; }; } ] { } { };
  limitsCustom = evalWorktree { subagentsMaxRunnable = 8; subagentsMaxResidentWorkers = 12; };
  limitsMisordered = evalWorktree { subagentsMaxRunnable = 25; };
  failedLimitAssertion = assertions: builtins.any (a: !a.assertion && builtins.match ".*subagentsMaxRunnable.*" a.message != null) assertions;
  piSharedAssets = ((import ../hm/yolo.nix { inherit inputs; }) {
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
  toolSets.codegraph = [ "mcp__codegraph__*" ];
  defaultToolSets = [ "codegraph" ];
  backgroundTasks = taskLimits;
  worktreeRoot = "/srv/nvme/subagents-worktrees";
  gateBypassAllowed = true;
  gateOnPassedAllowed = true;
  gateMaxRoundsCeiling = null;
  gateCheckTimeoutCeilingMs = 987654;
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
  toolSets = { };
  defaultToolSets = [ ];
  backgroundTasks = taskLimits;
  worktreeRoot = null;
  gateBypassAllowed = false;
  gateOnPassedAllowed = false;
  gateMaxRoundsCeiling = 3;
  gateCheckTimeoutCeilingMs = 180000;
  workspaceOwnerCheckoutAllowed = false;
  maxRunnable = 4;
  maxResidentWorkers = 8;
  maxOpenAgents = 32;
};
# Removing the package or disabling the module withdraws just its set and ceiling contribution.
assert shipped.web != [ ];
assert builtins.all (pi: !(pi.subagentsToolSets ? web) && pi.subagentsAllowedTools ++ shipped.web == absentDefault)
  [ withoutSearchHub withoutBundle ];
assert withoutSearchHub.subagentsAllowedTools == [ "ast_grep_search" ];
assert presentDefault == [ "mcp__codegraph__codegraph_explore" ] ++ absentDefault;
assert disabledOverride == [ ];
assert wildcardOverride == [ "mcp__codegraph__*" ];
assert haystackDefault == absentDefault ++ haystackReadGrant;
assert bothDefault == presentDefault ++ haystackReadGrant;
# A `haystack` entry registered by hand grants nothing, with the client absent or disabled; nor does an
# enabled client whose server is not in the registry.
assert handRegisteredWithoutClient == absentDefault;
assert handRegisteredClientDisabled == absentDefault;
assert enabledWithoutServer == absentDefault;
assert haystackDisabledOverride == [ ];
assert haystackOwnOverride == [ "mcp__haystack__get" ];
assert builtins.all (asset: builtins.elem asset managedPiAssets) [ "AGENTS.md" "skills" "prompts" "models.json" "keybindings.json" ];
assert nixpkgs.lib.assertMsg (missingPiAssets == [ ]) "Pi Home Manager files missing from yolo shared assets: ${nixpkgs.lib.concatStringsSep ", " missingPiAssets}";
assert builtins.all (asset: !(builtins.elem asset piSharedAssets)) [ "auth.json" "sessions" "context-junkie.json" "historian.json" "historian-chronicle.json" ];
assert limitsDefault.smind.hm.dev.llm.pi.contextJunkie == contextJunkieDefaults;
assert contextJunkieFile limitsDefault == contextJunkieDefaults // { version = 1; };
assert contextJunkieLoads limitsDefault == 1;
assert builtins.all (key: let cfg = evalWorktree { contextJunkie.${key} = true; }; in
  contextJunkieLoads cfg == 1 && contextJunkieFile cfg == contextJunkieDefaults // { version = 1; ${key} = true; }
) (builtins.attrNames contextJunkieDefaults);
assert latestModelsOptOut.home.file ? "/home/alice/.pi/agent/subagents-policy.json";
# The default tool grant differs from the extension's empty default: with
# `subagentsAllowAllModels = false`, a hand-maintained file is left alone
# only when the tool list is explicitly empty as well.
assert (evalWorktree { subagentsAllowAllModels = false; }).home.file ? "/home/alice/.pi/agent/subagents-policy.json";
assert !((evalWorktree { subagentsAllowAllModels = false; subagentsAllowedTools = [ ]; }).home.file ? "/home/alice/.pi/agent/subagents-policy.json");
assert shipped.codegraph ++ shipped.ast-grep ++ shipped.web ++ shipped.haystack-read == bothDefault;
assert (withServers { subagentsAllowedTools = [ "service_*" ]; }).subagentsToolSets == shipped;
assert (withServers { subagentsAllowedTools = [ ]; }).subagentsToolSets == { };
assert !((evalTools [ ] haystackServer { }).subagentsToolSets ? haystack-read);
assert manages { subagentsToolSets.own = [ "service_*" ]; };
assert manages { subagentsDefaultToolSets = [ "all" ]; };
assert manages { subagentsBackgroundTasks.logMaxBytes = 8192; };
assert manages { subagentsGateCheckTimeoutCeilingMs = 7654321; };
assert manages { subagentsGateOnPassedAllowed = true; };
assert !(manages { subagentsGateOnPassedAllowed = false; });
assert builtins.all (a: a.assertion) customPolicy.assertions;
assert builtins.any (a: !a.assertion) (evalWorktree { subagentsBackgroundTasks = { perAgent = 3; total = 2; }; }).assertions;
assert builtins.any (a: !a.assertion && builtins.match ".*subagentsWorktreeRoot.*" a.message != null) worktreeInvalidAssertions;
assert builtins.any (a: !a.assertion && builtins.match ".*subagentsWorktreeRoot.*" a.message != null) worktreeEmptyAssertions;
assert limitsDefault.programs.pi.settings.httpIdleTimeoutMs == 900000;
assert !(limitsDefault.programs.pi.settings.retry.provider ? timeoutMs);
assert limitsDefault.home.file ? "/home/alice/.pi/agent/subagents-policy.json";
assert observerExtensions == [ "ponygirls-subagents" "ponygirls-historian" ];
assert builtins.elem "ponygirls-cuckoo" (map builtins.baseNameOf limitsDefault.programs.pi.settings.extensions);
assert builtins.elem "ponygirls-session-index" (map builtins.baseNameOf limitsDefault.programs.pi.settings.extensions);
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
  ${pkgs.jq}/bin/jq -e --argjson web '${builtins.toJSON shipped.web}' '
    .allowedModels == null and .latestModelsOnly == true and
    .toolSets.web == $web and .allowedTools == (.toolSets["ast-grep"] + $web) and
    (.defaultToolSets | index("web") == null and index("all") == null) and
    .maxRunnable == 16 and .maxResidentWorkers == 24 and .maxOpenAgents == 48 and .gateOnPassedAllowed == false
  ' ${limitsDefault.home.file."/home/alice/.pi/agent/subagents-policy.json".source}
  ${pkgs.jq}/bin/jq -e '.allowedModels == [] and .latestModelsOnly == false' ${latestModelsOptOut.home.file."/home/alice/.pi/agent/subagents-policy.json".source}
  ${pkgs.jq}/bin/jq -e --argjson limits '${builtins.toJSON taskLimits}' '
    (.toolSets.corp | sort) == ["service_list", "service_read"] and .toolSets.other == ["service_*"] and
    (.toolSets["ast-grep"] + .toolSets.web) == .allowedTools and .defaultToolSets == ["corp"] and .backgroundTasks == $limits and .gateCheckTimeoutCeilingMs == 7654321 and .gateOnPassedAllowed == true
  ' ${customPolicy.home.file."/home/alice/.pi/agent/subagents-policy.json".source}
  touch $out
''
