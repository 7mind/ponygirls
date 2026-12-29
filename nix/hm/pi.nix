# Pi configuration for the LLM coding-agent harness, split out of dev-llm.nix.
# Unlike Claude/Codex (whose `programs.*` modules come from the downstream's
# home-manager), Pi's `programs.pi` module is defined in THIS flake — the
# definition is inlined in the `imports` below (shared factory + Pi-specific
# options) — and then configured here. The shared asset bundles / MCP registry /
# merged views come from the sibling tools.nix via
# `smind.hm.dev.llm.{enable,merged.*,…}`.
{ config
, lib
, pkgs
, ...
}:
let
  cfg = config.smind.hm.dev.llm;
  piCfg = config.programs.pi;
  jsonFormat = pkgs.formats.json { };
  chronicleEndpointPattern = "([hH][tT][tT][pP][sS]://[^/@?#[:space:]\\\\]+|"
    + "[hH][tT][tT][pP]://([lL][oO][cC][aA][lL][hH][oO][sS][tT]|127([.][0-9]{1,3}){3}|[[]::1[]])(:[0-9]+)?)(/api/ingest|/)?";

  # programs.pi.search.embedding: the block with which every service of this repository states its embedding service
  # (nix/lib/embedding-options.nix), and the rule of its identity. The block gives its five bounds no default; here
  # each has one, of the block's own type.
  embeddingIdentity = import ../lib/embedding-identity.nix { inherit lib; };
  embeddingBlockOptions = (import ../lib/embedding-options.nix { inherit lib; }).type.getSubOptions [ ];
  # Where the defaults of the bounds come from: the values with which the configurations of this repository's services
  # state an embedding service on the same host.
  localServiceBounds = "the value with which this repository's services are configured for an embedding service on the same host (the embedding blocks of nix/tests/agentic-services-hm-eval.nix, nix/tests/haystack-module-config.nix, nix/tests/manure-nixos-eval.nix and of Blabber's ConfigSuite)";
  searchEmbeddingBound = name: default: description: lib.mkOption {
    inherit (embeddingBlockOptions.${name}) type;
    inherit default;
    description = "${description} The default is ${localServiceBounds}.";
  };
  searchEmbeddingBounds = {
    deadlineMs = searchEmbeddingBound "deadlineMs" 30000 "The deadline of one request to the embedding operation, in milliseconds.";
    maxBatch = searchEmbeddingBound "maxBatch" 16 "The most texts of one request. It is also the batch of Chronicle's embedder and the most chunks the search engine puts into one request.";
    maxInputBytes = searchEmbeddingBound "maxInputBytes" 16384 "The most UTF-8 bytes of one text with its prefix. It is also the bound of Chronicle's embedder.";
    maxRequestBytes = searchEmbeddingBound "maxRequestBytes" 1048576 "The most UTF-8 bytes of one request's body.";
    maxResponseBytes = searchEmbeddingBound "maxResponseBytes" 1048576 "The most bytes read of one answer's body.";
  };
  # A file path in its one spelling (absolute, without an empty, `.` or `..` component, any of which lets a path into
  # the store begin otherwise than the store does), outside the store, and a plain string: one that refers to a store
  # path would make that path an input of the file this module writes.
  runtimeFilePath = path: !(builtins.hasContext path) && builtins.match "(/[^/]+)+" path != null
    && lib.all (part: part != "." && part != "..") (lib.splitString "/" path)
    && path != builtins.storeDir && !(lib.hasPrefix "${builtins.storeDir}/" path);

  searchEmbedding = piCfg.search.embedding;
  # search-defaults.json as Home Manager links it: the written text, which this derivation gives out unchanged, and
  # only when the engine that the extensions' bundle is built from reads it and the engine's client takes what was
  # read. So what a configuration must be is stated once, in the engine, and a profile whose search settings the
  # engine would refuse does not build; the build's log has the engine's reason. Neither the reader nor the client's
  # check of a configuration opens the credential file or makes a request.
  searchSettingsFile = pkgs.runCommand "search-defaults.json" {
    nativeBuildInputs = [ pkgs.nodejs ];
    text = builtins.toJSON { version = 1; embedding = searchEmbedding; };
    passAsFile = [ "text" ];
  } ''
    mkdir agent
    cp "$textPath" agent/search-defaults.json
    node --input-type=module -e '
      import { embeddingService, nodeEmbeddingDependencies, nodeSearchSettingsDependencies, readSearchSettings } from "${piSearch}/dist/index.js";
      const { embedding } = await readSearchSettings(process.argv[1], nodeSearchSettingsDependencies());
      if (embedding === null) throw new Error("the search settings were not written");
      embeddingService(embedding, nodeEmbeddingDependencies());
    ' "$PWD/agent"
    cp "$textPath" "$out"
  '';

  # Retry/timeout policy for transient provider failures (e.g. 503
  # service_overloaded): agent-level turn re-drive with exponential backoff
  # (baseDelayMs * 2^(n-1), capped by maxAgentDelayMs), plus provider-level
  # in-request retries that honor server Retry-After hints (capped by
  # maxRetryDelayMs; a larger server-requested delay throws and hands off to
  # the agent-level policy).
  #
  # settings.json is a read-only store symlink: settings are fully
  # declarative. Runtime saves (/settings, Ctrl+T, ...) apply to the current
  # session only and pi reports the EROFS failure in the chat (see
  # patches/surface-settings-write-errors.patch); persist a change by editing
  # programs.pi.settings here and switching.
  retryPolicy = {
    httpIdleTimeoutMs = 900000;
    retry = {
      enabled = true;
      maxRetries = 4;
      baseDelayMs = 2000;
      maxAgentDelayMs = 60000;
      provider = {
        # Retry-After-aware in-request retries (408/409/429/5xx at the HTTP
        # layer). Known tradeoff (settings.md): provider retries can delay
        # pi's own quota/usage-limit handling, hence the small budget.
        maxRetries = 2;
        maxRetryDelayMs = 10000;
      };
    };
  };

  # The `programs.pi` module is defined IN THIS FLAKE (Pi isn't in home-manager
  # upstream): the common agent-harness surface comes from the shared factory,
  # plus the Pi-specific options (extensionsDir / appendSystemPrompt) declared in the inline module below. Both are imported
  # at the bottom; this file then configures the resulting `programs.pi`.
  mkAgentHarness = import ../lib/mk-agent-harness.nix;

  llmContexts = pkgs.callPackage ../pkg/llm-contexts/default.nix { };
  # Pi: vendored formula (version pinned in ../pkg/pi-coding-agent/package.nix;
  # nixpkgs lags at 0.75.x, and its older releases have broken Codex/ChatGPT
  # subscription token exchange). Bump: edit version + rerun the two fake-hash builds in pkg/pi-coding-agent/package.nix.
  piBase = pkgs.callPackage ../pkg/pi-coding-agent/package.nix {
    loginModelWorkaround = cfg.pi.providers.claude-code.enable && cfg.pi.providers.claude-code.loginModelWorkaround;
  };
  piCatalogLib = import ../lib/pi-catalog.nix;
  latestCodexLunaModel = piCatalogLib.latestCodexLunaModel;

  # Models whose automatic compaction starts below settings.json's reserve
  # (programs.pi.compaction.compactAtTokens): every model of the pinned
  # catalogue with a context window of at least 1M tokens. Read from the same
  # snapshot the built pi loads; ids are not copied by hand, so the list
  # follows a catalogue refresh.
  wideWindowTokens = 1000000;
  wideWindowCompactAtTokens = 750000;
  wideWindowModelIds = lib.unique (map (model: model.id) (lib.filter (model: (model.contextWindow or 0) >= wideWindowTokens)
    (lib.concatMap builtins.attrValues (builtins.attrValues (builtins.fromJSON (builtins.readFile ../pkg/pi-coding-agent/model-data/anthropic.json))))));
  piClaudeCode = pkgs.callPackage ../pkg/pi-claude-code/package.nix { pi-coding-agent = piBase; };
  piClaudeCodeSubagents = pkgs.callPackage ../pkg/pi-claude-code-subagents/package.nix {
    pi-coding-agent = piBase;
    pi-claude-code = piClaudeCode;
    ponygirls-pi-extensions = piExtensions;
  };

  piSettings = pkgs.callPackage ../pkg/pi-extensions/ponygirls-pi-settings/package.nix { pi-coding-agent = piBase; };
  piUi = pkgs.callPackage ../pkg/pi-extensions/ponygirls-pi-ui/package.nix { pi-coding-agent = piBase; ponygirls-pi-settings = piSettings; };
  piSearch = pkgs.callPackage ../pkg/pi-extensions/ponygirls-pi-search/package.nix {
    pi-coding-agent = piBase;
    usearch-node = pkgs.callPackage ../pkg/usearch-node/package.nix { };
  };

  # Maintained source, not an upstream patchset; see pkg/pi-search-hub/VENDOR.md.
  piSearchHub = pkgs.callPackage ../pkg/pi-search-hub/package.nix {
    pi-coding-agent = piBase;
    ponygirls-pi-ui = piUi;
    ponygirls-pi-settings = piSettings;
  };
  # The ponygirls extensions as one tree, linking the shared UI/settings
  # libraries into its node_modules; see pkg/pi-extensions/package.nix.
  piExtensions = pkgs.callPackage ../pkg/pi-extensions/package.nix {
    pi-coding-agent = piBase;
    ponygirls-pi-ui = piUi;
    ponygirls-pi-settings = piSettings;
    ponygirls-pi-search = piSearch;
  };

  # Provider/API-key secrets are no longer injected by the pi wrapper. They are
  # supplied to ALL harnesses by the yolo sandbox via
  # `smind.hm.dev.llm.yolo.secretSessionVariables` (composed into one file,
  # bound, and sourced inside the sandbox — see nix/hm/yolo.nix and pkg/yolo).

  # pi-search-hub's duckduckgo backend spawns `python3 -c "from ddgs import
  # DDGS …"` (no interpreter override; its `which ddgs` fallback only adds
  # ddgs's own site-packages, which under Nix omits ddgs's transitive deps, so
  # it fails here). We need a python3 whose env carries ddgs+deps. We can NOT
  # add it to home.packages — a bare python3 is already in that buildEnv and a
  # second one collides (bin/python3, bin/pydoc3.13). Instead we prefix it onto
  # PATH for the pi process only (below), so the python3 pi spawns resolves to
  # this env without touching the home-manager profile.
  ddgsPython = pkgs.python3.withPackages (ps: [ ps.ddgs ]);
  piWrapped = pkgs.symlinkJoin {
    name = "pi-coding-agent-wrapped";
    paths = [ piBase ];
    nativeBuildInputs = [ pkgs.makeWrapper ];
    # ponygirls-subagents forks SDK workers outside the extension loader; they
    # import pi's built package tree from this exact derivation.
    # ponygirls-bg-tasks gets its supervisor interpreter and task shell here.
    # PI_CACHE_RETENTION=long asks the provider for prompt-cache entries that live an hour, not five minutes: a
    # request more than five minutes after the one before wrote its whole prompt to the cache again, and such
    # requests wrote 58% of the cache-write tokens of the governing sessions and 70% of those of subagents
    # (measured on 7 December 2026; Haystack ponygirls:fact-pi-prompt-cache-rewrites-by-cause). This remains
    # the adapter baseline when no scoped /prompt-cache override applies, including outside session requests.
    postBuild = ''
      wrapProgram $out/bin/pi \
        --prefix PATH : ${ddgsPython}/bin \
        --set-default PI_SUBAGENTS_SDK_ROOT ${piBase}/lib/node_modules/pi-monorepo \
        --set-default PI_CACHE_RETENTION long \
        --set PONYGIRLS_AST_GREP_BIN ${lib.getExe pkgs.ast-grep} \
        --set PONYGIRLS_AST_GREP_GIT_BIN ${lib.getExe pkgs.git} \
        ${lib.optionalString codegraphLocal "--set PONYGIRLS_CODEGRAPH_BIN ${lib.escapeShellArg codegraphServer.command} --set PONYGIRLS_CODEGRAPH_FLOCK_BIN ${pkgs.flock}/bin/flock"} \
        ${(pkgs.callPackage ../pkg/pi-extensions/ponygirls-bg-tasks/wrapper-args.nix { }).args}
    '';
  };

  # Declarative pi-search-hub config (replaces rpiv-web-tools). pi-search-hub
  # reads ~/.pi/agent/extensions/search.json; we manage it as a read-only HM
  # store symlink (truly declarative — runtime `/search` mutations do not
  # persist; change a backend here). API keys are NOT stored here: each
  # backend's `apiKey` names the env var supplied to the sandbox via
  # `smind.hm.dev.llm.yolo.secretSessionVariables`, resolved by pi-search-hub's
  # "ALL_CAPS string => env var" rule. Tool names are unchanged (`web_search`,
  # `web_read`); for grok-*, pi-xai 0.9.1's `mergeXaiTools` drops the client
  # `web_search` in favour of xAI's native server-side one under agentic mode.
  #
  # Search ORDER is the targeted-combine quality walk. `combine: true` forces
  # it even when the model passes combine=false; a named backend still bypasses
  # it. The hub hoists `defaultBackend` first, then walks this list, skipping
  # names in `alwaysInclude`. Targeted combine launches the first 3 remaining
  # backends in parallel and only continues to fill a failure or an empty set
  # (the cap is hardcoded, not configurable). `pkgs.formats.json`/`toJSON`
  # would sort keys alphabetically and lose that order, so we emit the JSON
  # with EXPLICIT key order from searchHubBackends — edit that list to
  # re-order. First wave is three different indexes: Exa (code/docs), Tavily
  # (AI ranking), Serper (Google). Brave fills a hole. Sofya is next, not in
  # the steady-state wave, because search spends the same credit pool as
  # web_read. DuckDuckGo is the free net. Firecrawl is last in the quality
  # walk: a search spends the same credits as a scrape, and scrape is already
  # the second reader. SearXNG and LangSearch are alwaysInclude: queried beside
  # the quality wave, each with its own deadline from query start, and never a
  # quality slot. This fallback tier and configured native-provider search
  # engines also run when main-tier combine is off. Free results join the
  # combine fusion on equal footing with
  # quality results (full-weight RRF), each engine contributing at most its
  # `maxResults` hits. duckduckgo needs `ddgs` at runtime (ddgsPython, prefixed onto
  # pi's PATH in piWrapped above).
  searchHubBackends = [
    {
      name = "exa";
      cfg = {
        enabled = true;
        apiKey = "EXA_API_KEY";
      };
    }
    {
      name = "tavily";
      cfg = {
        enabled = true;
        apiKey = "TAVILY_API_KEY";
      };
    }
    {
      name = "serper";
      cfg = {
        enabled = true;
        apiKey = "SERPER_API_KEY";
      };
    }
    {
      name = "brave";
      cfg = {
        enabled = true;
        apiKey = "BRAVE_SEARCH_API_KEY";
      };
    }
    {
      name = "sofya";
      cfg = {
        enabled = true;
        apiKey = "SOFYA_API_KEY";
      };
    }
    {
      name = "duckduckgo";
      cfg.enabled = true;
    }
    {
      name = "firecrawl";
      cfg = {
        enabled = true;
        apiKey = "FIRECRAWL_API_KEY";
      };
    }
    {
      name = "searxng";
      cfg = {
        enabled = true;
        instanceUrl = "https://searx.net.7mind.io";
      };
    }
    {
      name = "langsearch";
      cfg = {
        enabled = true;
        apiKey = "LANGSEARCH_API_KEY";
      };
    }
  ];
  # web_read reader chain (vendored in pkg/pi-search-hub/src): the tool
  # builds its chain as [ params.reader ?? reader, ...readerFallback minus the
  # head ], so `reader` must ALSO be "sofya" or the implicit "jina"
  # default would jump the queue. Sofya fetches first (clean markdown; a
  # per-URL failure throws), then Firecrawl (live scrape), then Jina
  # (unlimited, rate-limited), then Exa contents — a cache hit succeeds, so Exa
  # must not precede the live readers. 422/5xx/network errors fall
  # through, 401/403 abort the chain as fatal auth defects. An explicit
  # `reader` argument from the model is hoisted to the front and falls
  # through the same chain.
  searchHubConfig = pkgs.writeText "pi-search-hub-config.json" ''
    {
      "defaultBackend": "exa",
      "selectionStrategy": "sequential",
      "combine": true,
      "combineMode": "targeted",
      "targetUsableSources": 3,
      "concurrency": { "maxConcurrent": 6, "perProvider": 2 },
      "timeouts": {
        "overallMs": 60000,
        "sourceMs": 30000,
        "alwaysIncludeMs": 8000,
        "nativeMs": 45000,
        "nativeGraceMs": 1000,
        "discoveryMs": 10000,
        "readerMs": 30000,
        "credentialMs": 5000
      },
      "candidates": { "multiplier": 2, "minimum": 10, "maximum": 40 },
      "ranking": { "rankConstant": 60, "rerank": "rrf", "titleWeight": 0.2, "bodyWeight": 0.1, "exactTitle": true },
      "papers": { "alwaysInclude": { "searxng": {} } },
      "alwaysInclude": {
        "searxng": { "timeoutMs": 3000, "maxResults": 3 },
        "langsearch": { "timeoutMs": 5000, "maxResults": 3 }
      },
      "reader": "sofya",
      "readerFallback": ["sofya", "firecrawl", "jina", "exa"],
      "backends": {
    ${lib.concatStringsSep ",\n" (
      map (b: "    ${builtins.toJSON b.name}: ${builtins.toJSON b.cfg}") searchHubBackends
    )}
      }
    }
  '';

  # MCP goes through Pi's built-in MCP extension (pi >= 0.99), which reads
  # only ~/.pi/agent/mcp.json — not the shared ~/.config/mcp/mcp.json — so the
  # programs.mcp registry is re-emitted there. It connects every enabled
  # server at session start and reconnects a dropped one on the next call.
  #
  # Exposure: codemode is disabled (see `-builtin:codemode` below), so servers
  # default to `deferred` — tools stay undeclared until the built-in
  # `tool_search` tool loads them. `directTools` servers (gated by
  # smind.hm.dev.llm.pi.mcpDirectTools) get `direct` exposure instead. Both
  # are Pi-only and stay out of the shared registry used by claude/codex.
  # A server's entry in smind.hm.dev.llm.pi.mcpServerOverrides may declare
  # single tools of a deferred server through `toolExposure`, and set the
  # `description` Pi lists the server by (the Haystack client does both).
  #
  # Shape: match programs.mcp → ~/.config/mcp/mcp.json (null/empty optional
  # fields stripped, type added), then layer the Pi-only exposure. Raw
  # `programs.mcp.servers` submodule attrs carry `url = null`,
  # `enabled = null`, `env = {}`, `headers = {}` defaults; Pi's validator
  # rejects e.g. `enabled: null` ("enabled must be a boolean"), so they are
  # stripped. The empty-value filter mirrors lib.hm.mcp.transformMcpServer
  # (home-manager modules/lib/mcp.nix); reimplemented locally so this module
  # stays evaluable under pure nixpkgs lib (pi-prompt-root-test) without a
  # home-manager input.
  piMcpDirectTools = cfg.pi.mcpDirectTools;
  piMcpServerOverrides = cfg.pi.mcpServerOverrides;
  codegraphServer = config.programs.mcp.servers.codegraph or { };
  codegraphLocal = piCfg.enableMcpIntegration
    && (codegraphServer.command or null) != null
    && (codegraphServer.enabled or null) != false
    && (codegraphServer.disabled or null) != true;
  # Same empty-value filter as lib.hm.mcp.transformMcpServer + addType
  # (also drops disabled/serverUrl, which the shared transform excludes).
  normalizeMcpServer =
    server:
    let
      withType =
        server
        // {
          type =
            if server ? type then
              server.type
            else if (server.url or null) != null then
              "http"
            else
              "stdio";
        };
    in
    lib.filterAttrs (_: value: value != null && value != [ ] && value != { }) (
      removeAttrs withType [
        "disabled"
        "serverUrl"
      ]
    );
  piMcpJson = jsonFormat.generate "pi-mcp.json" {
    mcpServers = lib.mapAttrs
      (
        name: server:
          let
            directToolsEnabled =
              if lib.isList piMcpDirectTools then
                lib.elem name piMcpDirectTools
              else
                piMcpDirectTools;
          in
          (normalizeMcpServer server // (piMcpServerOverrides.${name} or { }))
          // { exposure = if directToolsEnabled then "direct" else "deferred"; }
      )
      config.programs.mcp.servers;
  };

  modelPickerExtension = "${piExtensions}/ponygirls-model-picker.ts";
  piKeybindingsJson = jsonFormat.generate "pi-keybindings.json" (
    {
      "$schema" = "https://pi.dev/schemas/keybindings.schema.json";
    } // lib.optionalAttrs (builtins.elem modelPickerExtension (piCfg.settings.extensions or [ ])) {
      "app.model.cycleForward" = [ ];
    } // piCfg.keybindings
  );

  # Declarative subagents model policy (see the `subagents*` options): the
  # managed file is always complete — every field the extension reads — so
  # enabling any subagents option can never half-clobber a hand-maintained
  # partial file. `null` models disables the allowlist check for spawn
  # overrides and gate reviewers.
  piSubagentsPolicyJson = jsonFormat.generate "pi-subagents-policy.json" (import ../lib/subagents-policy.nix {
    allowAllModels = cfg.pi.subagentsAllowAllModels;
    allowedModels = cfg.pi.subagentsAllowedModels;
    latestModelsOnly = cfg.pi.subagentsLatestModelsOnly;
    allowedTools = cfg.pi.subagentsAllowedTools;
    toolSets = cfg.pi.subagentsToolSets;
    defaultToolSets = cfg.pi.subagentsDefaultToolSets;
    backgroundTasks = cfg.pi.subagentsBackgroundTasks;
    worktreeRoot = cfg.pi.subagentsWorktreeRoot;
    maxDepth = cfg.pi.subagentsMaxDepth;
    nesting = cfg.pi.subagentsNesting;
    repos = cfg.pi.subagentsRepos;
    gateBypassAllowed = cfg.pi.subagentsGateBypassAllowed;
    gateOnPassedAllowed = cfg.pi.subagentsGateOnPassedAllowed;
    gateMaxRoundsCeiling = cfg.pi.subagentsGateMaxRoundsCeiling;
    gateCheckTimeoutCeilingMs = cfg.pi.subagentsGateCheckTimeoutCeilingMs;
    workspaceOwnerCheckoutAllowed = cfg.pi.subagentsWorkspaceOwnerCheckoutAllowed;
    maxRunnable = cfg.pi.subagentsMaxRunnable;
    maxResidentWorkers = cfg.pi.subagentsMaxResidentWorkers;
    maxOpenAgents = cfg.pi.subagentsMaxOpenAgents;
  });

  # Must match DEFAULT_LIMITS in ponygirls-subagents/src/scheduler.ts.
  subagentsLimitDefaults = { maxRunnable = 16; maxResidentWorkers = 24; maxOpenAgents = 48; };

  backgroundTaskDefaults = builtins.fromJSON (builtins.readFile ../pkg/pi-extensions/ponygirls-subagents/src/background-defaults.json);

  # The longer HM check ceiling applies to managed files only. Its default
  # must not on its own take over a hand-maintained file.
  gateCheckTimeoutDefault = 7200000;
  subagentsPolicyManaged =
    cfg.pi.subagentsAllowAllModels
    || cfg.pi.subagentsAllowedModels != [ ]
    || !cfg.pi.subagentsLatestModelsOnly
    || cfg.pi.subagentsAllowedTools != [ ]
    || cfg.pi.subagentsToolSets != { }
    || cfg.pi.subagentsDefaultToolSets != [ ]
    || cfg.pi.subagentsBackgroundTasks != backgroundTaskDefaults
    || cfg.pi.subagentsWorktreeRoot != null
    || cfg.pi.subagentsMaxDepth != 1
    || cfg.pi.subagentsNesting
    || cfg.pi.subagentsRepos != [ ]
    || cfg.pi.subagentsGateBypassAllowed
    || cfg.pi.subagentsGateOnPassedAllowed
    || cfg.pi.subagentsGateMaxRoundsCeiling != 3
    || cfg.pi.subagentsGateCheckTimeoutCeilingMs != gateCheckTimeoutDefault
    || cfg.pi.subagentsWorkspaceOwnerCheckoutAllowed
    || cfg.pi.subagentsMaxRunnable != subagentsLimitDefaults.maxRunnable
    || cfg.pi.subagentsMaxResidentWorkers != subagentsLimitDefaults.maxResidentWorkers
    || cfg.pi.subagentsMaxOpenAgents != subagentsLimitDefaults.maxOpenAgents;

  # Repo-agnostic operating manual appended INSIDE Pi's system prompt (via
  # ~/.pi/agent/APPEND_SYSTEM.md, auto-discovered by the resource loader). Pi's
  # built-in prompt is intentionally minimal (four core tools, no plan mode /
  # sub-agents / permission prompts / TODO tool / persistent memory); this fills
  # the harness-operating gap Claude Code provides natively. Deliberately NOT
  # project-specific — per-repo facts belong in AGENTS.md / CLAUDE.md (Pi
  # discovers both). Content lives in pkg/llm-contexts/pi-context.md.
  piAppendSystemPrompt = llmContexts.pi;

  # Inference-provider extension packages, each gated by a
  # `smind.hm.dev.llm.pi.providers.<name>.enable` flag (declared in `options`
  # below). None are enabled by default; all are opt-in. This covers
  # ONLY inference providers — pi-search-hub (web search) is not a provider and
  # stays unconditionally installed (in the static packages list). Every npm spec in
  # `settings.packages` is pinned to an exact version so the managed install
  # stays reproducible.
  inferenceProviderPackages = {
    claude-code = "${piClaudeCode}";
    xai = "npm:pi-xai@0.18.0";
    ollama = "npm:pi-ollama-cloud@0.13.1";
  };
  defaultEnabledProviders = [ ];
  enabledProviderPackages = lib.attrValues (
    lib.filterAttrs (name: _: cfg.pi.providers.${name}.enable) inferenceProviderPackages
  );

  # Wiring common to every skill-aware harness (see claude.nix); spread with
  # `//` into the programs.pi block (no key overlap).
  sharedAgentWiring = {
    enable = true;
    enableMcpIntegration = true;
    skills = cfg.merged.skills;
    context = cfg.merged.memoryText;
  };
in
{
  imports = [
    # Common agent-harness surface (enable/package/configDir/settings/context/
    # skills/enableMcpIntegration), built from the shared factory. Pi config
    # layout (https://pi.dev/docs/latest):
    #   ~/.pi/agent/settings.json   global settings (JSON)
    #   ~/.pi/agent/keybindings.json   custom keybindings (JSON)
    #   ~/.pi/agent/AGENTS.md       concatenated agent instructions / memory
    #   ~/.pi/agent/skills/<n>/SKILL.md   skills (progressive disclosure)
    #   ~/.pi/agent/extensions/*.ts       auto-discovered TS extensions
    #   settings.packages / settings.extensions   npm:/git: packages + local exts
    #   PI_CODING_AGENT_DIR         overrides the ~/.pi/agent location
    # MCP: Pi's built-in MCP reads ~/.pi/agent/mcp.json, so
    # enableMcpIntegration re-emits the `programs.mcp` registry there.
    (mkAgentHarness {
      name = "pi";
      prettyName = "Pi";
      defaultConfigDir = ".pi/agent";
      configDirEnv = "PI_CODING_AGENT_DIR";
      formatType = "json";
      settingsFile = "settings.json";
      contextFile = "AGENTS.md";
      skillsSubdir = "skills";
      # Ledger (and other) command bundles provide keys like "plan/advance".
      # Materialise as prompts/plan:advance.md so Pi's prompt-template
      # discovery turns them into invocable /plan:advance slash commands
      # (matching the frontmatter description/argument-hint format).
      promptTemplatesSubdir = "prompts";
    })
  ];

  options = {
    # Pi-specific extras on top of the shared agent-harness surface declared by
    # the mkAgentHarness factory above (enable/package/configDir/settings/…).
    programs.pi.extensionsDir = lib.mkOption {
      type = lib.types.nullOr lib.types.path;
      default = null;
      description = ''
        Directory of TypeScript extensions symlinked into
        {file}`extensions/` under {option}`programs.pi.configDir`.
        Each entry is either {file}`<name>.ts` or {file}`<name>/index.ts`.
      '';
      example = lib.literalExpression "./pi-extensions";
    };

    programs.pi.appendSystemPrompt = lib.mkOption {
      type = lib.types.either lib.types.lines lib.types.path;
      default = "";
      description = ''
        Content appended verbatim to Pi's built-in system prompt, written to
        {file}`APPEND_SYSTEM.md` in {option}`programs.pi.configDir` (Pi
        auto-discovers it there). Unlike {option}`programs.pi.context`
        (AGENTS.md, loaded as {var}`<project_context>`), this lands *inside*
        the system prompt and therefore carries higher authority. Use it for
        global, repo-agnostic behavioural rules; keep project-specific facts
        in {option}`programs.pi.context`. Either inline content or a path.
        Empty string disables the file.
      '';
    };

    programs.pi.historian.journalRoot = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      example = "/home/alice/.local/state/pi/historian";
      description = ''
        Absolute parent directory for Historian's projects/<identity>/ journals
        and per-session locks. Ownership also uses a stable agent-directory lease.
        Null keeps <agentDir>/historian. Read at session startup; changing it does not move existing journals or pending evidence.
        Keep it outside source repositories. In a sandbox, explicitly bind a
        custom location read-write. This option does not enable Historian.
      '';
    };

    programs.pi.historian.model = lib.mkOption {
      type = lib.types.nullOr (lib.types.submodule {
        options = {
          provider = lib.mkOption { type = lib.types.str; description = "Explicit Pi provider ID; no credentials belong here."; };
          id = lib.mkOption { type = lib.types.str; description = "Explicit model ID in that provider's registry."; };
          thinking = lib.mkOption {
            type = lib.types.enum [ "off" "minimal" "low" "medium" "high" "xhigh" ];
            description = "Historian's reasoning effort, independent of the main session.";
          };
        };
      });
      default = { provider = "openai-codex"; id = latestCodexLunaModel; thinking = "medium"; };
      example = { provider = "openai-codex"; id = latestCodexLunaModel; thinking = "medium"; };
      description = ''
        Managed fallback model for Historian, defaulting to the newest Luna
        model from Pi's pinned openai-codex catalog with medium effort via
        openai-codex. Null disables the managed model default.
        Written with journalRoot to historian-defaults.json, never to mutable
        historian.json. Global runtime and session selections take precedence.
        Does not enable Historian: /historian on, /historian default on or a
        trusted project's setting does.
      '';
    };

    programs.pi.historian.chronicle = lib.mkOption {
      type = lib.types.nullOr (lib.types.submodule {
        options = {
          endpoint = lib.mkOption {
            type = lib.types.str;
            description = "Chronicle HTTPS origin or /api/ingest URL; HTTP is allowed only for loopback.";
          };
          tokenFile = lib.mkOption {
            type = lib.types.str;
            description = "Absolute runtime bearer-token file path outside /nix/store. Never put the token or a Nix path literal here.";
          };
          collectorNamespace = lib.mkOption {
            type = lib.types.str;
            description = "Stable, nonblank installation namespace; supply the same value across rebuilds. Runtime requires Unicode scalar text of at most 256 UTF-16 code units.";
          };
        };
      });
      default = null;
      example = {
        endpoint = "https://chronicle.example";
        tokenFile = "/run/user/1000/chronicle-token";
        collectorNamespace = "historian-alice-workstation";
      };
      description = ''
        Complete managed fallback destination for global Historian summary uploads.
        Null leaves historian-chronicle-defaults.json unmanaged. A non-null value
        writes only version, endpoint, tokenFile and collectorNamespace, never
        enablement, a token fingerprint or a bearer secret. Runtime validates the
        full destination; a writable global historian-chronicle.json completely
        overrides this fallback. A destination is never read from a project: a
        trusted project's .pi/historian.json can only switch uploads on or off.
        This does not enable capture or upload: /historian chronicle on, or the
        upload switch of /historian settings in any scope, switches uploads on
        and binds them to the token the file holds at that moment.
      '';
    };

    programs.pi.search.embedding = import ../lib/embedding-options.nix { inherit lib; extraOptions = searchEmbeddingBounds; } // {
      example = {
        operationUrl = "http://127.0.0.1:47332/v1/embeddings";
        manifestUrl = "http://127.0.0.1:47332/v1/embeddings/manifest";
        credentialFile = "/run/user/1000/secrets/embedding-api-key";
      };
      description = ''
        The embedding service of the local search engine (@ponygirls/pi-search),
        for the extensions that search by meaning. Null: no service, and no file
        is written. A non-null value is written, every member under its name
        and a member that is not stated as null, to search-defaults.json in
        {option}`programs.pi.configDir`, which the engine's readSearchSettings
        reads. The identity is stated in one of two ways: manifestUrl alone
        (the service reports it), or all of model, revision, dimensions,
        sendDimensions, queryPrefix, documentPrefix and normalization (the
        configuration declares it). credentialFile is an absolute path of a
        runtime file outside the Nix store, never a key; an empty file means
        that no Authorization is sent. The file holds the path only. The texts
        that are embedded are sent to operationUrl. With it set, the Historian's
        tool historian_recall has the mode hybrid of find, which sends there the
        model's queries and titles and claims of a project's journal, each handed
        over while its revision was the episode's latest, and nothing else of a
        journal. The file is checked when
        the profile is built: the engine reads it and its client checks the
        configuration, without opening the credential file and without a
        request. A configuration the engine refuses (the shape of an address,
        a manifest address of another origin than the operation's, a bound, a
        declared identity, the size of the file) fails the build of the
        profile, and the build's log has the engine's reason. The file is
        written and checked whenever the option is set, whether or not Pi or
        the rest of this module is enabled.
      '';
    };

    programs.pi.compaction.compactAtTokens = lib.mkOption {
      type = lib.types.attrsOf lib.types.ints.positive;
      default = lib.genAttrs wideWindowModelIds (_: wideWindowCompactAtTokens);
      defaultText = lib.literalMD "750000 for every model of the pinned catalogue `nix/pkg/pi-coding-agent/model-data/anthropic.json` with a context window of at least 1000000 tokens";
      example = { "some-model-id" = 750000; };
      description = ''
        Context size in tokens at which automatic compaction starts, by model
        id (the id alone: the provider a model is used under does not matter).
        Written, when not empty, to compaction-defaults.json in the agent
        directory and read by the ponygirls-compaction extension as part of
        its managed layer: it goes before the reserve of settings.json and
        below the extension's global, project and session values. A value
        applies to a model only when its window holds it with Pi's built-in
        reserve left (value <= window - 16384); otherwise settings.json
        decides for that model. The file has two readers: a Pi process that
        loads the extension, and the ponygirls-subagents supervisor. Subagent
        workers load no extensions and run on agent directories of their own;
        at each launch of a worker the supervisor reads the file and this
        module's settings.json and gives the worker the value for its model
        id together with the compaction block of settings.json as Pi resolves
        it for that model. The worker applies the value under the same rule
        with its own model's window. The extension's own values (/compaction)
        are not given to workers. A model that is not in the pinned
        catalogue keeps the reserve of settings.json, until the catalogue is
        refreshed with a Pi upgrade or the model is named here. The empty set
        leaves the file unmanaged.
      '';
    };

    programs.pi.keybindings = lib.mkOption {
      type = lib.types.attrsOf (lib.types.either lib.types.str (lib.types.listOf lib.types.str));
      default = {
        "app.tree.foldOrUp" = "ctrl+b";
        "app.tree.unfoldOrDown" = "ctrl+f";
      };
      example = {
        "app.tree.foldOrUp" = "ctrl+b";
        "app.tree.unfoldOrDown" = "ctrl+f";
      };
      description = ''
        Custom terminal UI and application keybindings, written to
        {file}`keybindings.json` in {option}`programs.pi.configDir` (see
        https://pi.dev/docs/keybindings). A configured value replaces the
        default for that action. Empty attrset disables the file.
      '';
    };

    smind.hm.dev.llm.pi.mcpDirectTools = lib.mkOption {
      type = lib.types.either lib.types.bool (lib.types.listOf lib.types.str);
      default = false;
      example = [ "codegraph" "ledger" ];
      description = ''
        Declare additional Pi MCP servers' tools to the model directly
        (`exposure = "direct"`) instead of deferring them behind Pi's built-in
        `tool_search` tool (`exposure = "deferred"`). Deferral exists for
        context-window economy (progressive disclosure). `true` sets
        `exposure = "direct"` on every server in
        {option}`programs.mcp.servers`; a list of server names enables it for
        those additional servers. Pi-only: applied in `piMcpJson`, not leaked
        into the shared MCP registry used by claude/codex.
      '';
    };

    smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkOption {
      type = lib.types.attrsOf lib.types.attrs;
      default = { };
      example = lib.literalExpression ''
        {
          haystack.headers.Authorization =
            "!printf 'Bearer %s' \"$(runtime-token HAYSTACK_TOKEN /run/agenix/haystack-token)\"";
        }
      '';
      description = ''
        Pi-only per-server field overrides, shallow-merged over the
        normalized {option}`programs.mcp.servers` entry in `piMcpJson`
        (each top-level key is replaced wholesale). Use for Pi-native
        renderings the shared registry cannot express, e.g. a `!command`
        header in place of a `''${VAR}` env placeholder (Pi resolves
        `!command` values at connect time, so file-backed credentials work
        in any launch context), the `description` Pi lists a deferred
        server by in its system prompt, or a `toolExposure` that declares
        single tools of a deferred server. `exposure` stays owned by
        {option}`smind.hm.dev.llm.pi.mcpDirectTools` and cannot be
        overridden here. Never put secret material in a command string:
        paths and variable names only. Pi-only: not leaked into the shared
        MCP registry used by claude/codex.
      '';
    };

    smind.hm.dev.llm.pi.claudeCodeSubagents.enable = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = "Load the additive pi-claude-code-subagents backend alongside the managed Claude Code provider and ponygirls-subagents.";
    };

    smind.hm.dev.llm.pi.contextJunkie = lib.mapAttrs (_: description: lib.mkOption {
      type = lib.types.bool;
      default = false;
      inherit description;
    }) {
      enabled = "Enable Context junkie automatic instruction discovery and its editor badge.";
      mainNested = "Discover nested instructions after successful main-session file access.";
      nested = "Discover nested instructions after successful subagent file access.";
      worktree = "Load instructions in the subagent checkout and allow named local instruction files.";
      parent = "Pass the direct parent's loaded project instructions to subagents.";
      global = "Pass instructions from the Pi agent directory to subagents.";
    };

    smind.hm.dev.llm.pi.subagentsAllowAllModels = lib.mkOption {
      type = lib.types.bool;
      default = true;
      description = ''
        Disable the explicit model allowlist: writes `"allowedModels": null` to
        `subagents-policy.json` (see {option}`smind.hm.dev.llm.pi.subagentsAllowedModels`),
        skipping the root model allowlist for `spawn_agent` overrides and
        gate reviewers. The generation filter still applies independently
        (see {option}`smind.hm.dev.llm.pi.subagentsLatestModelsOnly`). Explicit
        model overrides are denied when this is false and the list is empty.
        Takes precedence over
        {option}`smind.hm.dev.llm.pi.subagentsAllowedModels` when both are set.
        Setting this or a non-empty list manages `subagents-policy.json`
        declaratively (read-only store symlink). A hand-maintained file is
        left alone only when this is false,
        {option}`smind.hm.dev.llm.pi.subagentsAllowedTools` is `[ ]` and
        every other subagents option keeps its default.
      '';
    };

    smind.hm.dev.llm.pi.subagentsLatestModelsOnly = lib.mkOption {
      type = lib.types.bool;
      default = true;
      description = ''
        Reject older generations for Pi subagents when a newer release in the
        same model family is available on that provider. Applies to inherited
        models, overrides, and reviewers, independently of the explicit model
        allowlist. Set to false to permit older generations; this manages
        `subagents-policy.json` declaratively.
      '';
    };

    smind.hm.dev.llm.pi.subagentsAllowedModels = lib.mkOption {
      type = lib.types.listOf (lib.types.submodule {
        options = {
          provider = lib.mkOption {
            type = lib.types.str;
            description = ''Model provider id (e.g. "meta", "zai").'';
          };
          id = lib.mkOption {
            type = lib.types.str;
            description = ''Model id within the provider (e.g. "muse-spark-1.3").'';
          };
        };
      });
      default = [ ];
      example = [
        { provider = "meta"; id = "muse-spark-1.3"; }
        { provider = "zai"; id = "glm-5.3"; }
      ];
      description = ''
        Models Pi subagents may be assigned explicitly (`spawn_agent`
        `model` overrides and gate reviewers), written as `allowedModels`
        into `subagents-policy.json` (see
        {option}`smind.hm.dev.llm.pi.subagentsAllowAllModels`). When that option
        is false, an empty list denies every explicit model override; children then inherit
        the governing session's model.
      '';
    };

    smind.hm.dev.llm.pi.subagentsAllowedTools = lib.mkOption {
      type = lib.types.listOf lib.types.str;
      default = [ ];
      example = [ "mcp__codegraph__codegraph_explore" ];
      description = ''
        Ceiling on tools delegable to host subagents through named sets,
        written as `allowedTools` into `subagents-policy.json`. No delegated
        tool is offered by default (see {option}`smind.hm.dev.llm.pi.subagentsDefaultToolSets`).
        Each entry is an exact tool name or full-name pattern with `*`
        wildcard matching (e.g. `mcp__codegraph__*`); the runtime feature
        implements the glob. Empty grants no generic tools.
        The default approves `ast_grep_search`, the read-only structural
        search tool this module loads, `web_search` and `web_read` when
        pi-search-hub is installed, and `mcp__codegraph__codegraph_explore`
        when a `codegraph` server exists in {option}`programs.mcp.servers`.
        When the Haystack client ({option}`smind.hm.dev.llm.haystack.enable`)
        is enabled and its server is registered, the default also approves
        `mcp__haystack__get`, `mcp__haystack__search` and
        `mcp__haystack__retrieve`. Set `[ ]` explicitly to grant
        nothing, or a list of your own, such as `[ "mcp__codegraph__*" ]`,
        to replace the default. A non-empty list, the default included,
        manages `subagents-policy.json` declaratively (see
        {option}`smind.hm.dev.llm.pi.subagentsAllowAllModels` for when a
        hand-maintained file is left alone).
      '';
    };

    smind.hm.dev.llm.pi.subagentsToolSets = lib.mkOption {
      type = lib.types.attrsOf (lib.types.listOf lib.types.nonEmptyStr);
      default = { };
      description = ''
        Named lists of full-name patterns selected with `spawn_agent` `tools`.
        Modules can contribute patterns to the same set. Names match
        `[a-z0-9][a-z0-9-]*`; `all` is built in. With a nonempty allowlist
        the shipped sets are `ast-grep`, `web` (pi-search-hub installed),
        `codegraph` (server configured), and `haystack-read` (client enabled
        and server registered). A set never adds to the allowlist and may
        grant nothing.
      '';
    };

    smind.hm.dev.llm.pi.subagentsDefaultToolSets = lib.mkOption {
      type = lib.types.listOf lib.types.str;
      default = [ ];
      description = ''
        Tool sets for ordinary host children when `spawn_agent` omits `tools`.
        Use `[ "all" ]` for the previous behavior. An explicit empty `tools`
        list still selects none. A child cannot exceed its owner's grant.
      '';
    };

    smind.hm.dev.llm.pi.subagentsBackgroundTasks = lib.mapAttrs (name: description: lib.mkOption {
      type = lib.types.ints.between 1 2147483647;
      default = backgroundTaskDefaults.${name};
      inherit description;
    }) {
      perAgent = "Maximum running background tasks per writer; must not exceed total.";
      total = "Maximum running background tasks across this supervisor.";
      maxLifetimeMs = "Maximum lifetime of a writer's background task, in milliseconds.";
      logMaxBytes = "Maximum bytes kept in each writer background task log.";
    };

    smind.hm.dev.llm.pi.subagentsWorktreeRoot = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      example = "/srv/nvme/subagents-worktrees";
      description = ''
        Pooled writer-worktree root, written as `worktreeRoot` into
        `subagents-policy.json`. Null (the default) keeps the exact existing
        layout `<agentBaseDir>/subagents/<sessionId>/worktrees`. A set
        absolute path allocates writer worktrees (host `worktree` and
        `sandbox` writers alike, via the shared allocator) under
        `<root>/<sessionId>/worktrees/...` for cross-session separation;
        session, log, IPC, and tmp dirs stay under the session root, saved
        allocations keep their recorded absolute paths (no migration, prune,
        or deletion), and an invalid or unwritable destination fails visibly
        (never a silent home fallback).

        A literal absolute string (never a store path: do not use
        `types.path` here). The directory must already exist and be writable.
        When pi runs inside the yolo sandbox, it must additionally have a
        read-write grant in {option}`smind.hm.dev.llm.yolo.mounts`. Missing
        paths are skipped, so an unlisted or missing root is not
        persistently visible there. This module never auto-binds the root
        (that would broaden sandbox authority); wire the binding explicitly.
        Setting this manages `subagents-policy.json` declaratively.
      '';
    };

    smind.hm.dev.llm.pi.subagentsMaxDepth = lib.mkOption {
      type = lib.types.enum [ 1 2 ];
      default = 1;
      description = ''
        Maximum subagent tree depth (the root's children are depth 1),
        written as `maxDepth` into `subagents-policy.json`. The extension
        supports nothing deeper. {option}`smind.hm.dev.llm.pi.subagentsNesting`
        needs 2 (asserted below; the extension would otherwise silently drop
        nesting).
      '';
    };

    smind.hm.dev.llm.pi.subagentsNesting = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = ''
        Let subagents delegate to their own children, written as `nesting`
        into `subagents-policy.json`. Requires
        {option}`smind.hm.dev.llm.pi.subagentsMaxDepth` 2.
      '';
    };

    smind.hm.dev.llm.pi.subagentsRepos = lib.mkOption {
      type = lib.types.listOf (lib.types.submodule {
        options = {
          repoId = lib.mkOption {
            type = lib.types.str;
            description = ''Repository id, referenced by `sandbox`-isolated children as `repo_id`.'';
          };
          checkoutPath = lib.mkOption {
            type = lib.types.str;
            description = ''Absolute host checkout path, as a plain string (never a store path).'';
          };
          readRoots = lib.mkOption {
            type = lib.types.listOf lib.types.str;
            default = [ ];
            description = ''Readable roots. Empty (the default) means just `checkoutPath`, mirroring the extension.'';
          };
          allowWriters = lib.mkOption {
            type = lib.types.bool;
            default = false;
            description = ''Whether `sandbox`-isolated writers are permitted for this repository.'';
          };
        };
      });
      default = [ ];
      example = [
        { repoId = "myrepo"; checkoutPath = "/home/user/src/myrepo"; allowWriters = true; }
      ];
      description = ''
        Repositories registered for `sandbox`-isolated children, written as
        `repos` into `subagents-policy.json`. Host-isolated
        (`worktree`/`none`) children need no registration. Empty (the
        default) registers nothing.
      '';
    };

    smind.hm.dev.llm.pi.subagentsGateBypassAllowed = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = ''
        Let the governor accept a gated result without validation
        (`manage_gate` bypass, recorded as `gate_bypassed`, never approval).
        Written as `gateBypassAllowed` into `subagents-policy.json`.
      '';
    };

    smind.hm.dev.llm.pi.subagentsGateOnPassedAllowed = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = ''
        Allow a managed gate to run the governor's onPassed command after
        approval, without another model turn, with the authority of a check.
        Written as `gateOnPassedAllowed` into `subagents-policy.json`.
      '';
    };

    smind.hm.dev.llm.pi.subagentsGateMaxRoundsCeiling = lib.mkOption {
      type = lib.types.nullOr lib.types.int;
      default = 3;
      description = ''
        Ceiling for gate agreement rounds (`null` permits unlimited rounds),
        written as `gateMaxRoundsCeiling` into `subagents-policy.json`.
      '';
    };

    smind.hm.dev.llm.pi.subagentsGateCheckTimeoutCeilingMs = lib.mkOption {
      type = lib.types.ints.between 1 2147483647;
      default = gateCheckTimeoutDefault;
      description = ''
        Maximum gate check timeout in milliseconds (`gateCheckTimeoutCeilingMs`).
        Managed policies allow two hours by default; without this key the
        extension allows ten minutes. Below 120000, checks must specify a timeout.
      '';
    };

    smind.hm.dev.llm.pi.subagentsWorkspaceOwnerCheckoutAllowed = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = ''
        Let `workspace_path` name the governing session's own checkout.
        Written as `workspaceOwnerCheckoutAllowed` into `subagents-policy.json`.
      '';
    };

    smind.hm.dev.llm.pi.subagentsMaxRunnable = lib.mkOption {
      type = lib.types.ints.between 1 64;
      default = subagentsLimitDefaults.maxRunnable;
      example = 8;
      description = ''
        Runnable slots shared by the whole subagent tree (top-level and
        nested children and gate reviewers alike), written as `maxRunnable`
        into `subagents-policy.json`. Accepted work beyond it stays queued
        until a slot frees; a child waiting in `wait_agent` releases its slot.
        Each runnable agent is a full pi worker process, so host CPU and
        memory and the model providers' rate limits set the real ceiling.
        Must not exceed
        {option}`smind.hm.dev.llm.pi.subagentsMaxResidentWorkers` (asserted).
      '';
    };

    smind.hm.dev.llm.pi.subagentsMaxResidentWorkers = lib.mkOption {
      type = lib.types.ints.between 1 128;
      default = subagentsLimitDefaults.maxResidentWorkers;
      example = 20;
      description = ''
        Loaded worker processes (running or idle) kept at once, written as
        `maxResidentWorkers` into `subagents-policy.json`. Idle workers are
        evicted automatically when another agent needs one. Must not exceed
        {option}`smind.hm.dev.llm.pi.subagentsMaxOpenAgents` (asserted).
      '';
    };

    smind.hm.dev.llm.pi.subagentsMaxOpenAgents = lib.mkOption {
      type = lib.types.ints.between 1 1024;
      default = subagentsLimitDefaults.maxOpenAgents;
      description = ''
        Open agent identities (including idle, nested and managed reviewer
        agents), written as `maxOpenAgents` into `subagents-policy.json`.
        `close_agent` releases identities.
      '';
    };

    # One enable flag per inference-provider extension package (see
    # `inferenceProviderPackages` in the let block). Generated from that mapping
    # so the option set and the install list cannot drift. No provider is
    # enabled by default; all are opt-in. Search-hub is NOT here — it is not
    # an inference provider.
    smind.hm.dev.llm.pi.providers = lib.mapAttrs (name: pkgSpec: {
      enable = lib.mkOption {
        type = lib.types.bool;
        default = lib.elem name defaultEnabledProviders;
        description = ''
          Install the Pi inference-provider extension package
          {command}`${pkgSpec}` (registers the `${name}` provider). No
          provider is enabled by default; all are opt-in.
        '';
      };
    } // lib.optionalAttrs (name == "claude-code") {
      loginModelWorkaround = lib.mkEnableOption ''
        the Pi startup patch for restoring a saved Claude Code model when resuming a session.
        Applies only when the Claude Code provider is enabled
      '';
    }) inferenceProviderPackages;
  };

  config = lib.mkMerge [
    # Keep named sets and the replaceable allowlist in sync without deriving
    # the allowlist from user-defined sets. Only the extension matches globs.
    (let
      groups = lib.optional (config.programs.mcp.servers ? codegraph)
        (lib.nameValuePair "codegraph" [ "mcp__codegraph__codegraph_explore" ])
        ++ [ (lib.nameValuePair "ast-grep" [ "ast_grep_search" ]) ]
        ++ lib.optional (cfg.enable && builtins.elem "${piSearchHub}" (piCfg.settings.packages or [ ]))
          (lib.nameValuePair "web" [ "web_search" "web_read" ])
        ++ lib.optional ((cfg.haystack.enable or false) && (config.programs.mcp.servers ? haystack))
          (lib.nameValuePair "haystack-read" [ "mcp__haystack__get" "mcp__haystack__search" "mcp__haystack__retrieve" ]);
    in {
      smind.hm.dev.llm.pi.subagentsAllowedTools = lib.mkDefault (lib.concatMap (group: group.value) groups);
      smind.hm.dev.llm.pi.subagentsToolSets = lib.mkIf (cfg.pi.subagentsAllowedTools != [ ]) (builtins.listToAttrs groups);
    })
    # The embedding service of the local search engine. The file and the two refusals follow the option alone,
    # whatever else of this module is enabled. RO store symlink: change it in programs.pi.search.embedding.
    (lib.mkIf (searchEmbedding != null) {
      home.file."${piCfg.configDir}/search-defaults.json".source = searchSettingsFile;
      assertions = [
        {
          assertion = embeddingIdentity.holds searchEmbedding;
          message = "programs.pi.search.embedding ${embeddingIdentity.rule}";
        }
        {
          assertion = runtimeFilePath searchEmbedding.credentialFile;
          message = "programs.pi.search.embedding.credentialFile must be an absolute runtime file path outside ${builtins.storeDir}, a plain string without empty, . or .. components and without a reference to a store path, never a key.";
        }
      ];
    })
    (lib.mkIf cfg.enable (lib.mkMerge [
    {
      programs.pi = sharedAgentWiring // {
        # Vendored Pi (see pkg/pi-coding-agent/package.nix), wrapped to put the
        # ddgs python on PATH. Provider/search API keys are supplied
        # by the yolo sandbox (smind.hm.dev.llm.yolo.secretSessionVariables), not here.
        package = lib.mkDefault piWrapped;
        # Repo-agnostic operating manual appended inside Pi's (minimal) system
        # prompt; per-repo facts stay in AGENTS.md/CLAUDE.md (see definition).
        appendSystemPrompt = piAppendSystemPrompt;
        # Deliver contributed bundle commands as Pi prompt templates. The
        # harness materializes keys like
        # "plan/advance" as prompts/plan:advance.md so that /plan:advance
        # works exactly as it does for Claude (/plan:advance) and Codex.
        promptTemplates = cfg.merged.commands;
        settings = {
          inherit (retryPolicy) httpIdleTimeoutMs retry;
          theme = "dark";
          defaultProjectTrust = "always";
          showCacheMissNotices = true;
          outputPad = 0;
          # The configured default does not restrict runtime model switching.
          defaultProvider = cfg.models.pi.provider;
          defaultModel = cfg.models.pi.model;
          defaultThinkingLevel = cfg.models.pi.thinkingLevel;
          tuiMode = if cfg.fullscreenTui.enable then "fullscreen" else "regular";
          compaction = {
            enabled = true;
            reserveTokens = 100000;
            keepRecentTokens = 20000;
            # Size limit of a compaction summary in estimated tokens of 4
            # characters (120k characters), stated in the summary prompt. Holds
            # in every Pi process that reads this settings.json, with or without
            # the compaction extension. Subagent workers run on agent
            # directories of their own and do not read this file; the
            # ponygirls-subagents supervisor reads it at each launch of a
            # worker and gives the worker this block as Pi resolves it for the
            # worker's model (reserve, keep-recent and this limit; not
            # `enabled`).
            # No thinkingLevel: summaries think at the session's level.
            summaryTokens = 30000;
          };
          # User-requested: terminal progress (OSC 9;4; off by default in 0.78+),
          # steering/follow-up modes, hide reasoning, disable install telemetry.
          terminal = {
            showTerminalProgress = true;
          };
          steeringMode = "all";
          followUpMode = "all";
          hideThinkingBlock = true;
          enableInstallTelemetry = false;
          # Pi packages (the npm: ones are installed from npm on first run):
          # - pi-search-hub: unified web_search/web_read over 19 backends with
          #   auto-fallback (https://pi.dev/packages/pi-search-hub). Keys via
          #   the sandbox secretSessionVariables; declaratively configured at
          #   ~/.pi/agent/extensions/search.json (see searchHubConfig).
          #   Vendored directly at pkg/pi-search-hub/src, including native
          #   configured-provider metasearch. /websearch opens diagnostics and
          #   interactive testing; search/read do not write status-bar entries.
          # - pi-anthropic-auth: Claude Pro/Max OAuth compat; activates only on
          #   Anthropic OAuth, passes everything else through (`/login anthropic`).
          # - pi-xai: xAI OAuth provider (`grok-build`) with Grok models/tools
          #   (`/login grok-build`). PINNED to 0.18.0 (requires ≥ 0.9.1). 0.9.1
          #   upstreamed two fixes we previously carried as vendored extensions —
          #     * #2 grok-build-0.1 now reports contextWindow 256k (was the stale
          #       128k that made Pi auto-compact at half budget); and
          #     * #3 `mergeXaiTools` dedupes xAI built-ins by name/type and drops
          #       shadowing client function tools (e.g. pi-search-hub's client
          #       `web_search`) for grok-* under agentic mode — exactly what our
          #       drop-client-web-search-for-grok.ts did.
          #   Both fixes are present in every release since 0.9.1.
          # - pi-ollama-cloud: Ollama Cloud provider (first-party, badlogic).
          #   PINNED to 0.13.1 (its model refresh uses pi's native `refreshModels`,
          #   needs pi ≥ 0.84.0 — vendored pi is 1.5.2).
          #   Registers the `ollama-cloud` provider against https://ollama.com/v1
          #   (apiKey `$OLLAMA_API_KEY`; or ~/.pi/agent/ollama-cloud.json) — no
          #   local server. Self-contained: its only imports (@sinclair/typebox +
          #   the host pi API) come from Pi's jiti alias map, so Pi's managed
          #   `--legacy-peer-deps` install resolves everything.
          #   NOT "npm:@0xkobold/pi-ollama": that one declares the `ollama` npm
          #   package as a *peer* dependency, which Pi's --legacy-peer-deps
          #   managed install skips (and Pi does not alias `ollama`), so it fails
          #   to load with "Cannot find module 'ollama'".
          #   0.7.0 upstreamed the web-tool auth fix we previously carried as
          #   the vendored fix-ollama-cloud-web-tools-auth.ts extension (its
          #   getCloudApiKey now awaits the registry lookup and falls back to
          #   OLLAMA_API_KEY), so the extension was removed — the old copy also
          #   crashed pi 0.80.8+, which dropped the SDK's AuthStorage export.
          # pi-search-hub is unconditional (web search, not an inference
          # provider). The inference-provider packages (pi-xai, pi-ollama-cloud)
          # are each gated by `smind.hm.dev.llm.pi.providers.<name>.enable` —
          # all opt-in (none enabled by default); see `inferenceProviderPackages`.
          # MiniMax uses Pi's built-in `minimax` provider (`MINIMAX_API_KEY`).
          packages = [
            "${piSearchHub}"
          ] ++ enabledProviderPackages ++ lib.optional cfg.pi.claudeCodeSubagents.enable "${piClaudeCodeSubagents}";
          extensions = [
            # Codemode (model-written JS calling tools in a QuickJS sandbox)
            # is deliberately off; MCP tools use `deferred` / `direct`
            # exposure instead (see piMcpJson).
            "-builtin:codemode"
            "${piExtensions}/ponygirls-yolo-badge.ts"
            "${piExtensions}/ponygirls-quirk-kimi-401-retry.ts"
            # /fast on|off|status: persistent OpenAI priority processing, without changing reasoning.
            "${piExtensions}/ponygirls-openai-fast.ts"
            "${piExtensions}/ponygirls-prompt-cache"
            # Select Codex's advertised maximum context override through live discovery.
            "${piExtensions}/ponygirls-codex-limits"
            # Visible scope clarification after Codex's cyber-risk flag, capped at two continuations.
            "${piExtensions}/ponygirls-codex-risk-retry.ts"
            # Footer model/thinking clicks (fullscreen) plus ctrl+shift+m / ctrl+shift+e.
            modelPickerExtension
            # Per-model TTFT/total/tok-per-sec distributions (JSONL log) and /perf tables.
            "${piExtensions}/ponygirls-model-stats.ts"
            # /usage: scrollable provider/model tables by period, [b] for the token/cost
            # breakdown, and [v]/[c] for the input-size distribution (chart/table).
            "${piExtensions}/ponygirls-usage.ts"
            # Codex-style session goals with fully visible transcript
            # instructions (same-session continuation, three model tools,
            # atomic session sidecar). See nix/pkg/pi-extensions/ponygirls-codex-goals.
            "${piExtensions}/ponygirls-codex-goals"
            # The user's inbox per project: questions an agent needs decided and actions only the user
            # can take, answered asynchronously; a clickable badge.
            "${piExtensions}/ponygirls-inbox"
            # Reins stays offline until configured and opted in through its scoped settings.
            "${piExtensions}/ponygirls-reins"
            # Chat between agent sessions (pilot): /blabber enable <room> opts one session into one room;
            # inert without ~/.pi/agent/blabber.json (or BLABBER_URL and a token) and until enabled.
            "${piExtensions}/ponygirls-blabber"
            # Automatic reversible context archival; /context-archive off opts out for the session.
            "${piExtensions}/ponygirls-context-archive"
            # Compaction statistics and compaction settings by session, project and
            # global scope on top of the compaction block above: /compaction. Reads
            # compaction-defaults.json (programs.pi.compaction.compactAtTokens).
            "${piExtensions}/ponygirls-compaction"
            "${piExtensions}/ponygirls-cuckoo"
            # Supervisor/worker subagents: durable delegation, sandbox-brokered
            # tools, worktrees, gates, /agents inspector.
            # See nix/pkg/pi-extensions/ponygirls-subagents (optional policy
            # file ~/.pi/agent/subagents-policy.json: repos for `sandbox`
            # children, nesting, model, and gate limits).
            "${piExtensions}/ponygirls-subagents"
            "${piExtensions}/ponygirls-verify-review"
            "${piExtensions}/ponygirls-context-junkie"
            # Shared project journals outside repositories; explicitly selected model, default off.
            "${piExtensions}/ponygirls-historian"
            # One `recall` tool over the recall sources of a session (the Historian's journal, the context
            # archive): it calls their own tools and answers with each source's hits under its own heading.
            "${piExtensions}/ponygirls-recall"
            # A local index of this host's Pi sessions and the tool `session_recall` over it; default off:
            # a session without its switch on gets no tool, no worker and no file.
            "${piExtensions}/ponygirls-session-index"
            # The local Chronicle collector daemon in /pony and /chronicle: its
            # state, pause/resume of uploads, exclusion of the current project.
            # It runs `chronicle-collector` from PATH, which reads
            # ~/.config/chronicle/collector.json (both installed by
            # smind.hm.dev.llm.chronicle.collector.enable), and shows a quiet
            # row where there is none.
            "${piExtensions}/ponygirls-chronicle"
            # Background shell tasks: the `bg_task` tool, the /bg terminal
            # output inspector, and completion notices that wake an idle
            # session. Runtime executables come from piWrapped above; state
            # lives beside each session file. See
            # nix/pkg/pi-extensions/ponygirls-bg-tasks.
            "${piExtensions}/ponygirls-bg-tasks"
            # Provider quotas: the `tokemon` tool for agents (optionally with
            # each provider's available models) and a /tokemon table — tokemon
            # without Claude, Codex, or yolo profiles.
            "${piExtensions}/ponygirls-tokemon"
            "${piExtensions}/ponygirls-ast-grep"
            # /tools: every registered tool (built-in, extension, MCP; declared
            # or deferred) with its state, source, token estimate and schema;
            # loads and unloads tools for the session. No tool for the model.
            "${piExtensions}/ponygirls-tools-explorer"
            # /pony and ctrl+alt+p: one pane for the extensions that offer it
            # an entry (most of this list, codegraph below and pi-search-hub):
            # each one's state, a widget of its facts, and its panes and
            # settings by its own commands. None of them depends on it.
            "${piExtensions}/ponygirls-pony"
          ] ++ lib.optional codegraphLocal "${piExtensions}/ponygirls-codegraph";
        };
      };

      # Declarative pi-search-hub config (see searchHubConfig). RO store symlink,
      # like settings.json.
      home.file.".pi/agent/extensions/search.json".source = searchHubConfig;

    }
    # Pi-specific extras (gated on the programs.pi sub-options declared above).
    # Pi's built-in MCP reads ~/.pi/agent/mcp.json (see piMcpJson). RO store
    # symlink: /mcp exposure and enable/disable changes fail with "Could not
    # update …"; make them in programs.mcp / mcpDirectTools instead.
    (lib.mkIf piCfg.enableMcpIntegration {
      home.file."${piCfg.configDir}/mcp.json".source = piMcpJson;
    })
    # Declarative subagents policy (see piSubagentsPolicyJson, always
    # complete). RO store symlink like mcp.json: manage the policy via the
    # subagents* options, not by hand-editing the file. Emitted only when an
    # option diverges from the extension defaults (see subagentsPolicyManaged);
    # otherwise a hand-maintained file (or none) is left alone.
    (lib.mkIf subagentsPolicyManaged {
      home.file."${piCfg.configDir}/subagents-policy.json".source = piSubagentsPolicyJson;
    })
    {
      home.file."${piCfg.configDir}/context-junkie-defaults.json".text = builtins.toJSON ({ version = 1; } // cfg.pi.contextJunkie);
    }
    (lib.mkIf (piCfg.historian.journalRoot != null || piCfg.historian.model != null) {
      home.file."${piCfg.configDir}/historian-defaults.json".text = builtins.toJSON {
        version = 1;
        inherit (piCfg.historian) journalRoot model;
      };
    })
    # Thresholds by model id for the compaction extension. RO store symlink:
    # change them in programs.pi.compaction.compactAtTokens; per-session,
    # project and global values are set with /compaction.
    (lib.mkIf (piCfg.compaction.compactAtTokens != { }) {
      home.file."${piCfg.configDir}/compaction-defaults.json".text = builtins.toJSON {
        version = 1;
        inherit (piCfg.compaction) compactAtTokens;
      };
    })
    (lib.mkIf (piCfg.historian.chronicle != null) {
      home.file."${piCfg.configDir}/historian-chronicle-defaults.json".text = builtins.toJSON {
        version = 1;
        inherit (piCfg.historian.chronicle) endpoint tokenFile collectorNamespace;
      };
    })
    # Declarative keybindings (see piKeybindingsJson). RO store symlink like
    # settings.json: manage via programs.pi.keybindings, not by hand-editing
    # the file. The /tree footer resolves labels through the live keybinding
    # manager, so the branch row follows these bindings automatically.
    (lib.mkIf (piCfg.keybindings != { }) {
      home.file."${piCfg.configDir}/keybindings.json".source = piKeybindingsJson;
    })
    {
      # The extension silently drops nesting below depth 2; fail fast instead.
      # A pooled worktree root must be an absolute path (never a store path).
      # Scheduler limits must be ordered as the extension validates them.
      assertions = [
        {
          assertion = !cfg.pi.claudeCodeSubagents.enable || cfg.pi.providers.claude-code.enable;
          message = "smind.hm.dev.llm.pi.claudeCodeSubagents.enable requires the managed smind.hm.dev.llm.pi.providers.claude-code.enable provider.";
        }
        {
          assertion = piCfg.historian.journalRoot == null || lib.hasPrefix "/" piCfg.historian.journalRoot;
          message = "programs.pi.historian.journalRoot must be null or an absolute path.";
        }
        {
          assertion = piCfg.historian.model == null || (piCfg.historian.model.provider != "" && piCfg.historian.model.id != "");
          message = "programs.pi.historian.model requires nonempty provider and id.";
        }
        {
          assertion = piCfg.historian.chronicle == null || builtins.match chronicleEndpointPattern piCfg.historian.chronicle.endpoint != null;
          message = "programs.pi.historian.chronicle.endpoint must be an HTTPS or loopback-HTTP origin or /api/ingest URL without credentials, query or fragment; runtime performs full URL validation.";
        }
        {
          assertion = piCfg.historian.chronicle == null || (lib.hasPrefix "/" piCfg.historian.chronicle.tokenFile
            && piCfg.historian.chronicle.tokenFile != "/nix/store"
            && !(lib.hasPrefix "/nix/store/" piCfg.historian.chronicle.tokenFile));
          message = "programs.pi.historian.chronicle.tokenFile must be an absolute runtime file path outside /nix/store, never a token value.";
        }
        {
          assertion = piCfg.historian.chronicle == null || builtins.match "[[:space:]]*" piCfg.historian.chronicle.collectorNamespace == null;
          message = "programs.pi.historian.chronicle.collectorNamespace must be nonblank; runtime validates Unicode scalar text and the 256-UTF-16-code-unit limit.";
        }
        {
          assertion = !(cfg.pi.subagentsNesting && cfg.pi.subagentsMaxDepth < 2);
          message = "smind.hm.dev.llm.pi.subagentsNesting needs smind.hm.dev.llm.pi.subagentsMaxDepth = 2.";
        }
        {
          assertion = cfg.pi.subagentsWorktreeRoot == null || (cfg.pi.subagentsWorktreeRoot != "" && lib.hasPrefix "/" cfg.pi.subagentsWorktreeRoot);
          message = "smind.hm.dev.llm.pi.subagentsWorktreeRoot must be null or an absolute path.";
        }
        {
          assertion = lib.all (name: name != "all" && builtins.match "[a-z0-9][a-z0-9-]*" name != null
            && cfg.pi.subagentsToolSets.${name} != [ ]) (builtins.attrNames cfg.pi.subagentsToolSets);
          message = "smind.hm.dev.llm.pi.subagentsToolSets needs nonempty lists and names matching [a-z0-9][a-z0-9-]* other than all.";
        }
        {
          assertion = lib.all (name: name == "all" || cfg.pi.subagentsToolSets ? ${name}) cfg.pi.subagentsDefaultToolSets;
          message = "smind.hm.dev.llm.pi.subagentsDefaultToolSets may only name configured sets or all.";
        }
        {
          assertion = cfg.pi.subagentsBackgroundTasks.perAgent <= cfg.pi.subagentsBackgroundTasks.total;
          message = "smind.hm.dev.llm.pi.subagentsBackgroundTasks.perAgent must not exceed total.";
        }
        {
          assertion = cfg.pi.subagentsMaxRunnable <= cfg.pi.subagentsMaxResidentWorkers
            && cfg.pi.subagentsMaxResidentWorkers <= cfg.pi.subagentsMaxOpenAgents;
          message = "smind.hm.dev.llm.pi needs subagentsMaxRunnable <= subagentsMaxResidentWorkers <= subagentsMaxOpenAgents (the extension rejects limits that could never bind).";
        }
      ];
    }
    (lib.mkIf (piCfg.extensionsDir != null) {
      home.file."${piCfg.configDir}/extensions" = {
        source = piCfg.extensionsDir;
        recursive = true;
      };
    })
    (lib.mkIf (piCfg.appendSystemPrompt != "") {
      home.file."${piCfg.configDir}/APPEND_SYSTEM.md" =
        if lib.isPath piCfg.appendSystemPrompt then
          { source = piCfg.appendSystemPrompt; }
        else
          { text = piCfg.appendSystemPrompt; };
    })
    ]))
  ];
}
