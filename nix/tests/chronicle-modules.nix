{ pkgs, nixpkgs, chronicleModule }:
let
  lib = nixpkgs.lib;
  source = (pkgs.callPackage ../pkg/chronicle/source.nix { }).development;
  hm = system: extra: (lib.evalModules {
    specialArgs.pkgs = import nixpkgs { inherit system; };
    modules = [
      ../hm/chronicle.nix
      ({ lib, ... }: {
        options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
        options.xdg.stateHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.local/state"; };
        options.xdg.configFile = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.programs.codex.settings = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.yolo.validatedSessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
        options.systemd.user.services = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
      })
      # The module's wiring is under test, not the collector build: a collector edit must not re-run this check.
      ({ pkgs, ... }: { smind.hm.dev.llm.chronicle.collector.package = pkgs.writeShellScriptBin "chronicle-collector" "exit 0"; })
      extra
    ];
  }).config;
  configured = {
    smind.hm.dev.llm.chronicle = {
      enable = true;
      url = "https://chronicle.example.net/";
      tokenFile = "/run/secrets/chronicle-agent";
      collector.enable = true;
    };
    programs.mcp.servers.keep-me.command = "/bin/false";
  };
  linux = hm "x86_64-linux" configured;
  # The module contributes to two options of the harness that `hm` does not declare (Pi's overrides: pi.nix; the
  # asset bundles: tools.nix). The compositions below declare one of them, or both.
  declarePiOverrides = { lib, ... }: {
    options.smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkOption { type = lib.types.attrsOf lib.types.attrs; default = { }; };
  };
  declareAssetBundles = { lib, ... }: {
    options.smind.hm.dev.llm.assetBundles = lib.mkOption { type = lib.types.listOf lib.types.anything; default = [ ]; };
  };
  withoutTools = hm "x86_64-linux" (configured // { imports = [ declarePiOverrides ]; });
  withoutPi = hm "x86_64-linux" (configured // { imports = [ declareAssetBundles ]; });
  disabledWithBoth = hm "x86_64-linux" { imports = [ declarePiOverrides declareAssetBundles ]; };
  registryEntry = { url = "https://chronicle.example.net/mcp"; headers.Authorization = "Bearer \${CHRONICLE_TOKEN}"; };
  darwin = hm "aarch64-darwin" (lib.recursiveUpdate configured { smind.hm.dev.llm.chronicle.collector.enable = false; });
  admission = hm "x86_64-linux" (lib.recursiveUpdate configured { smind.hm.dev.llm.chronicle.collector = { excludeDefaultProfile = true; excludedYoloProfiles = [ "foo" "Foo" "foo" "default" ]; }; });
  invalidAdmission = value: hm "x86_64-linux" (lib.recursiveUpdate configured { smind.hm.dev.llm.chronicle.collector.excludedYoloProfiles = value; });
  invalidDefaultAdmission = hm "x86_64-linux" (lib.recursiveUpdate configured { smind.hm.dev.llm.chronicle.collector.excludeDefaultProfile = null; });
  separate = hm "x86_64-linux" (lib.recursiveUpdate configured { smind.hm.dev.llm.chronicle.collector.tokenFile = "/run/secrets/chronicle-ingest"; });
  collectorOnly = hm "x86_64-linux" { smind.hm.dev.llm.chronicle = { url = "https://chronicle.example.net"; collector = { enable = true; tokenFile = "/run/secrets/chronicle-ingest"; redactions.secretFiles = [ "/run/secrets/synthetic-other-credential" ]; }; }; };
  storeRedactionSecret = hm "x86_64-linux" (lib.recursiveUpdate configured { smind.hm.dev.llm.chronicle.collector.redactions.secretFiles = [ "/nix/store/synthetic-secret" ]; });
  missingCollectorToken = hm "x86_64-linux" { smind.hm.dev.llm.chronicle = { url = "https://chronicle.example.net"; collector.enable = true; }; };
  storeCollectorToken = hm "x86_64-linux" (lib.recursiveUpdate configured { smind.hm.dev.llm.chronicle.collector.tokenFile = "/nix/store/synthetic-token"; });
  storeAgentToken = hm "x86_64-linux" (lib.recursiveUpdate configured { smind.hm.dev.llm.chronicle.tokenFile = "/nix/store/synthetic-token"; });
  disabled = hm "x86_64-linux" { };
  missing = hm "x86_64-linux" { smind.hm.dev.llm.chronicle.enable = true; };
  darwinDaemon = hm "aarch64-darwin" configured;
  checked = cfg: lib.all (a: a.assertion) cfg.assertions;
  server = extra: (lib.nixosSystem {
    system = "x86_64-linux";
    modules = [ chronicleModule { system.stateVersion = "26.11"; } extra ];
  }).config;
  serverConfig = {
    smind.services.chronicle = {
      enable = true;
      package = pkgs.writeShellScriptBin "chronicle-server" "exit 0";
      publicUrl = "https://chronicle.example.net";
      users.alice = { login = "alice"; passwordHashFile = "/run/secrets/alice-password-hash"; };
      database = { passwordFile = "/run/secrets/chronicle-database-password"; jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/chronicle"; readinessUnit = "ponygirls-database-chronicle.service"; };
      annotation = { requestPolicy = { identity = "strict-json-schema:responseTokens2048"; responseTokens = 2048; body = { }; }; endpoint = "http://127.0.0.1:8000/v1/chat/completions"; model = "annotation-model"; revision = "test-v1"; credentialFile = "/run/secrets/annotation-key"; };
      embedding = { endpoint = "http://127.0.0.1:8001/v1/embeddings"; model = "embedding-model"; revision = "test-v1"; credentialFile = "/run/secrets/embedding-key"; dimensions = 768; queryPrefix = "query: "; documentPrefix = "document: "; };
    };
  };
  staticToken = { id = "71d275ae-570d-4155-b4df-d84521f2043a"; userId = "alice"; name = "collector"; scopes = [ "Ingest" ]; tokenFile = "/run/secrets/synthetic-static-token"; };
  staticServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.staticTokens = [ staticToken ]; });
  invalidStaticOwner = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.staticTokens = [ (staticToken // { userId = "missing"; }) ]; });
  duplicateStaticId = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.staticTokens = [ staticToken staticToken ]; });
  invalidStaticScopes = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.staticTokens = [ (staticToken // { scopes = [ ]; }) ]; });
  maxBodyServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.limits.maxBodyBytes = 536870912; });
  oversizedBodyServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.limits.maxBodyBytes = 536870913; });
  enabledServer = server serverConfig;
  shortSessionServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.limits.sessionTtlSeconds = 3600; });
  defaultPackageServer = server { smind.services.chronicle = builtins.removeAttrs serverConfig.smind.services.chronicle [ "package" ]; };
  glmServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.annotation.requestPolicy = { identity = "glm-max-reasoning:responseTokens65536"; responseTokens = 65536; body = { chat_template_kwargs = { reasoning_effort = "max"; }; }; }; });
  strict32kServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.annotation.requestPolicy = { identity = "strict-json-schema:responseTokens32768"; responseTokens = 32768; body = { }; }; });
  capacityServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.indexing = { annotationSessions = 8; embeddingRequests = 12; embeddingBatchSize = 3; annotationContinuations = true; }; });
  defaultIndexingPolicy = { defaultEnabled = true; allowOptIn = false; allowOptOut = false; };
  # The claim order: the default is rendered as before (the explicit default renders the same file), waiting with its lanes.
  explicitSourceIdServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.indexing = { claimOrder = "source-id"; bulkLanes = 1; }; });
  waitingServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.indexing = { claimOrder = "waiting"; bulkLanes = 2; }; });
  backoffServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.indexing.providerBackoff = true; });
  explicitBackoffOffServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.indexing.providerBackoff = false; });
  waitingWith = indexing: server (lib.recursiveUpdate serverConfig { smind.services.chronicle.indexing = { claimOrder = "waiting"; } // indexing; });
  # The large lanes: the same deployment with and without the key, under either order.
  sourceIdWith = indexing: server (lib.recursiveUpdate serverConfig { smind.services.chronicle.indexing = indexing; });
  configFile = cfg: lib.last (lib.splitString " " cfg.systemd.services.chronicle.serviceConfig.ExecStart);
  invalidCapacity = field: value: server (lib.recursiveUpdate serverConfig { smind.services.chronicle.indexing.${field} = value; });
  rejectedCapacity = field: value: !(builtins.tryEval (builtins.getAttr field (invalidCapacity field value).smind.services.chronicle.indexing)).success;
  disabledServer = server { };
  sendDimensions = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.embedding.sendDimensions = true; });
  # The embedding block by who states the identity of what the endpoint serves: the configuration (declared: model,
  # revision, dimensions, queryPrefix and documentPrefix, sendDimensions with them) or the embedding server
  # (reported: manifestUrl in their place).
  embeddingAccess = { endpoint = "http://127.0.0.1:8001/v1/embeddings"; credentialFile = "/run/secrets/embedding-key"; };
  embeddingIdentity = { model = "embedding-model"; revision = "test-v1"; dimensions = 768; queryPrefix = "query: "; documentPrefix = "document: "; };
  embeddingManifest = { manifestUrl = "http://127.0.0.1:8001/v1/embeddings/manifest"; };
  withEmbedding = embedding: server { smind.services.chronicle = serverConfig.smind.services.chronicle // { inherit embedding; }; };
  reportedServer = withEmbedding (embeddingAccess // embeddingManifest);
  embeddingRule = "Chronicle: embedding states either manifestUrl (the embedding server reports its identity; sendDimensions stays false) or all of model, revision, dimensions, queryPrefix and documentPrefix (the configuration declares it), never both and never neither.";
  managedRoleRule = "Chronicle: embedding.manifestUrl is not set beside the managed embedding role (models.embedding.enable): the role derives the manifest it serves from this block's dimensions, sendDimensions, queryPrefix and documentPrefix and gives the block its model and revision, so the block stays declared.";
  embeddingFailures = embedding: map (a: a.message) (ownAssertions (withEmbedding embedding));
  # What the files hold, key for key: the declared block as it was rendered before a reported one existed.
  renderedAccess = { endpoint = "http://127.0.0.1:8001/v1/embeddings"; credentialFile = "/run/credentials/chronicle.service/embedding-key"; timeoutSeconds = 60; maxResponseBytes = 4194304; };
  # The managed embedding role beside a block that names a manifest.
  managedRole = {
    enable = true; repository = "example/embedding"; revision = "0123456789abcdef0123456789abcdef01234567"; apiKeyFile = "/run/secrets/embedding-key"; maxModelLength = 8192;
    files = { "config.json" = lib.fixedWidthString 64 "0" ""; "tokenizer_config.json" = lib.fixedWidthString 64 "0" ""; "tokenizer.json" = lib.fixedWidthString 64 "0" ""; "model.safetensors" = lib.fixedWidthString 64 "0" ""; };
    manifest = { name = "Fixture embedding"; nativeDimensions = 768; matryoshka = [ ]; pooling = "mean"; runtime = "Fixture runtime"; };
  };
  reportedBesideManagedRole = server { smind.services.chronicle = serverConfig.smind.services.chronicle // { embedding = embeddingAccess // embeddingManifest; models.embedding = managedRole; }; };
  retiredSsd = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.database.ssdTuning = true; });
  insecureServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.publicUrl = "http://example.net"; });
  privateHttpServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle = { publicUrl = "http://192.168.50.10:47330"; allowInsecureHttp = true; }; });
  optedInHttpsServer = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.allowInsecureHttp = true; });
  ownAssertions = cfg: lib.filter (a: !a.assertion && lib.hasPrefix "Chronicle:" a.message) cfg.assertions;
in
assert ownAssertions staticServer == [ ];
assert ownAssertions invalidStaticOwner != [ ];
assert ownAssertions duplicateStaticId != [ ];
assert ownAssertions invalidStaticScopes != [ ];
assert maxBodyServer.smind.services.chronicle.limits.maxBodyBytes == 536870912;
assert !(builtins.tryEval oversizedBodyServer.smind.services.chronicle.limits.maxBodyBytes).success;
assert builtins.elem "static-token-${builtins.hashString "sha256" staticToken.id}:/run/secrets/synthetic-static-token" staticServer.systemd.services.chronicle.serviceConfig.LoadCredential;
assert !(source.filter "${toString source.origSrc}/.local" "directory");
assert checked linux;
assert checked separate;
assert checked admission;
assert !linux.smind.hm.dev.llm.chronicle.collector.excludeDefaultProfile;
assert linux.smind.hm.dev.llm.chronicle.collector.excludedYoloProfiles == [ ];
assert admission.smind.hm.dev.llm.chronicle.collector.excludedYoloProfiles == [ "Foo" "default" "foo" ];
assert admission.smind.hm.dev.llm.chronicle.collector.discoverNative == linux.smind.hm.dev.llm.chronicle.collector.discoverNative;
assert admission.smind.hm.dev.llm.chronicle.collector.discoverYolo == linux.smind.hm.dev.llm.chronicle.collector.discoverYolo;
assert admission.smind.hm.dev.llm.chronicle.collector.exclusions == linux.smind.hm.dev.llm.chronicle.collector.exclusions;
assert !(builtins.tryEval invalidDefaultAdmission.smind.hm.dev.llm.chronicle.collector.excludeDefaultProfile).success;
assert lib.all (value: !(builtins.tryEval (builtins.deepSeq (invalidAdmission value).smind.hm.dev.llm.chronicle.collector.excludedYoloProfiles true)).success) [ null "Foo" [ 1 ] [ "." ] [ ".." ] [ "bad/name" ] [ "bad name" ] [ "Foo\n" ] ];
assert checked collectorOnly;
assert !(checked missingCollectorToken);
assert !(checked storeCollectorToken);
assert !(checked storeAgentToken);
assert !(checked storeRedactionSecret);
assert linux.smind.hm.dev.llm.chronicle.collector.tokenFile == linux.smind.hm.dev.llm.chronicle.tokenFile;
assert separate.smind.hm.dev.llm.yolo.validatedSessionVariables.CHRONICLE_TOKEN == "/run/secrets/chronicle-agent";
assert collectorOnly.programs.mcp.servers == { };
assert checked darwin;
assert !(checked missing);
assert !(checked darwinDaemon);
assert linux.programs.mcp.servers.chronicle.url == "https://chronicle.example.net/mcp";
assert linux.programs.mcp.servers.keep-me.command == "/bin/false";
assert linux.programs.mcp.servers.chronicle.headers.Authorization == "Bearer \${CHRONICLE_TOKEN}";
# Without pi.nix and tools.nix (`hm` declares neither of their options), with MCP access and without it: the
# module evaluates, its assertions hold and the registry entry is whole.
assert lib.all (cfg: !(cfg.smind.hm.dev.llm ? pi) && !(cfg.smind.hm.dev.llm ? assetBundles)) [ linux collectorOnly disabled ];
assert checked disabled;
assert linux.programs.mcp.servers.chronicle == registryEntry;
# Without tools.nix: the same registry entry, and for Pi the listing line and the token file through the
# runtime-token helper.
assert checked withoutTools && !(withoutTools.smind.hm.dev.llm ? assetBundles);
assert withoutTools.programs.mcp.servers.chronicle == registryEntry;
assert builtins.attrNames withoutTools.smind.hm.dev.llm.pi.mcpServerOverrides == [ "chronicle" ];
assert withoutTools.smind.hm.dev.llm.pi.mcpServerOverrides.chronicle.description == lib.removeSuffix "\n" (builtins.readFile ../hm/chronicle/listing.txt);
assert lib.hasPrefix "!printf 'Bearer %s' " withoutTools.smind.hm.dev.llm.pi.mcpServerOverrides.chronicle.headers.Authorization;
assert lib.hasSuffix "-runtime-token CHRONICLE_TOKEN /run/secrets/chronicle-agent)\"" withoutTools.smind.hm.dev.llm.pi.mcpServerOverrides.chronicle.headers.Authorization;
# Without pi.nix: the same registry entry, and the agents' text as the files of nix/hm/chronicle have it.
assert checked withoutPi && !(withoutPi.smind.hm.dev.llm ? pi);
assert withoutPi.programs.mcp.servers.chronicle == registryEntry;
assert withoutPi.smind.hm.dev.llm.assetBundles == [ {
  context = [ (builtins.readFile ../hm/chronicle/context.md) ];
  skills.recall-sessions = builtins.readFile ../hm/chronicle/skills/recall-sessions.md;
} ];
# Without MCP access the module contributes to neither.
assert checked disabledWithBoth;
assert disabledWithBoth.smind.hm.dev.llm.assetBundles == [ ] && disabledWithBoth.smind.hm.dev.llm.pi.mcpServerOverrides == { };
assert linux.programs.codex.settings.mcp_servers.chronicle.bearer_token_env_var == "CHRONICLE_TOKEN";
assert linux.smind.hm.dev.llm.yolo.validatedSessionVariables.CHRONICLE_TOKEN == "/run/secrets/chronicle-agent";
assert linux.systemd.user.services.chronicle-collector.Service.UMask == "0077";
assert toString linux.xdg.configFile."chronicle/collector.json".source == lib.last (lib.splitString " " linux.systemd.user.services.chronicle-collector.Service.ExecStart);
assert toString separate.xdg.configFile."chronicle/collector.json".source == lib.last (lib.splitString " " separate.systemd.user.services.chronicle-collector.Service.ExecStart);
assert toString collectorOnly.xdg.configFile."chronicle/collector.json".source == lib.last (lib.splitString " " collectorOnly.systemd.user.services.chronicle-collector.Service.ExecStart);
assert darwin.xdg.configFile == { };
assert disabled.xdg.configFile == { };
assert darwin.systemd.user.services == { };
assert disabled.programs.mcp.servers == { };
assert disabled.home.packages == [ ];
assert lib.all (a: a.assertion) (ownAssertions enabledServer);
assert !(lib.all (a: a.assertion) (ownAssertions insecureServer));
assert !enabledServer.smind.services.chronicle.allowInsecureHttp;
assert ownAssertions privateHttpServer == [ ];
assert ownAssertions optedInHttpsServer == [ ];
assert privateHttpServer.smind.services.chronicle.listenAddress == "127.0.0.1";
assert !(builtins.elem 47330 privateHttpServer.networking.firewall.allowedTCPPorts);
assert !(disabledServer.systemd.services ? chronicle);
assert defaultPackageServer.smind.services.chronicle.package.pname == "chronicle";
assert defaultPackageServer.smind.services.chronicle.package.toolchain.nativeImageFlags == [ "--static" "--libc=musl" ];
assert builtins.isString defaultPackageServer.smind.services.chronicle.package.offlineAssemblyCheck.drvPath;
assert enabledServer.systemd.services.chronicle.serviceConfig.User == "chronicle";
assert enabledServer.systemd.services.chronicle.serviceConfig.TimeoutStopSec == 60;
assert enabledServer.smind.services.chronicle.limits.sessionTtlSeconds == 30 * 24 * 60 * 60;
assert shortSessionServer.smind.services.chronicle.limits.sessionTtlSeconds == 3600;
assert enabledServer.smind.services.chronicle.indexing == defaultIndexingPolicy // { annotationSessions = 4; embeddingRequests = 8; embeddingBatchSize = 16; annotationContinuations = false; claimOrder = "source-id"; bulkLanes = 1; largeLanes = 1; providerBackoff = false; };
assert capacityServer.smind.services.chronicle.indexing == defaultIndexingPolicy // { annotationSessions = 8; embeddingRequests = 12; embeddingBatchSize = 3; annotationContinuations = true; claimOrder = "source-id"; bulkLanes = 1; largeLanes = 1; providerBackoff = false; };
assert rejectedCapacity "annotationSessions" 0;
assert rejectedCapacity "annotationSessions" 9;
assert rejectedCapacity "embeddingRequests" 0;
assert rejectedCapacity "embeddingRequests" 33;
assert rejectedCapacity "embeddingBatchSize" 0;
assert rejectedCapacity "embeddingBatchSize" 17;
assert rejectedCapacity "annotationContinuations" 1;
assert rejectedCapacity "claimOrder" "fifo";
assert rejectedCapacity "bulkLanes" 0;
assert rejectedCapacity "largeLanes" 0;
assert rejectedCapacity "providerBackoff" 1;
assert rejectedCapacity "providerBackoff" "on";
assert configFile explicitBackoffOffServer == configFile enabledServer;
assert backoffServer.smind.services.chronicle.indexing.providerBackoff;
assert enabledServer.smind.services.chronicle.indexing.claimOrder == "source-id" && enabledServer.smind.services.chronicle.indexing.bulkLanes == 1;
assert configFile explicitSourceIdServer == configFile enabledServer;
assert ownAssertions waitingServer == [ ];
assert ownAssertions (waitingWith { annotationSessions = 3; bulkLanes = 1; }) == [ ];
assert ownAssertions (waitingWith { annotationSessions = 2; bulkLanes = 1; }) != [ ];
assert ownAssertions (waitingWith { annotationSessions = 4; bulkLanes = 3; }) != [ ];
assert ownAssertions (waitingWith { annotationSessions = 2; bulkLanes = 1; claimOrder = "source-id"; }) == [ ];
# The large lanes: one lane at least stays for fresh work under the waiting order; no more permits than lanes under source-id.
assert ownAssertions (waitingWith { annotationSessions = 5; largeLanes = 3; }) == [ ];
assert ownAssertions (waitingWith { annotationSessions = 5; largeLanes = 4; }) != [ ];
assert ownAssertions (waitingWith { annotationSessions = 5; bulkLanes = 2; largeLanes = 2; }) == [ ];
assert ownAssertions (waitingWith { annotationSessions = 5; bulkLanes = 2; largeLanes = 3; }) != [ ];
assert ownAssertions (sourceIdWith { annotationSessions = 2; largeLanes = 2; }) == [ ];
assert ownAssertions (sourceIdWith { annotationSessions = 2; largeLanes = 3; }) != [ ];
# The largest integer there is: refused by the module's own assertion, which compares the large lanes with what the bulk
# lanes leave of the sessions and does not add two given numbers (their sum would be no integer).
assert ownAssertions (waitingWith { annotationSessions = 5; largeLanes = 9223372036854775807; }) != [ ];
assert ownAssertions (sourceIdWith { annotationSessions = 2; largeLanes = 9223372036854775807; }) != [ ];
assert builtins.elem "network-online.target" enabledServer.systemd.services.chronicle.after;
assert enabledServer.systemd.services.chronicle.wants == [ "network-online.target" ];
assert enabledServer.systemd.services.chronicle.requires == [ "chronicle-migrate.service" ];
assert enabledServer.systemd.services.chronicle-migrate.requires == [ "ponygirls-database-chronicle.service" ];
assert !enabledServer.smind.services.chronicle.embedding.sendDimensions;
assert sendDimensions.smind.services.chronicle.embedding.sendDimensions;
# The embedding block states its identity in exactly one way. A reported block leaves sendDimensions at its default,
# false, which states nothing; true beside manifestUrl is refused, as every other identity option is. Both kinds at
# once, neither, and a declared block with an option missing are refused with the rule, which names the options.
assert embeddingFailures (embeddingAccess // embeddingIdentity) == [ ] && embeddingFailures (embeddingAccess // embeddingIdentity // { sendDimensions = true; }) == [ ];
assert ownAssertions reportedServer == [ ] && !reportedServer.smind.services.chronicle.embedding.sendDimensions;
assert embeddingFailures (embeddingAccess // embeddingManifest // { sendDimensions = true; }) == [ embeddingRule ];
assert embeddingFailures (embeddingAccess // embeddingIdentity // embeddingManifest) == [ embeddingRule ] && embeddingFailures embeddingAccess == [ embeddingRule ];
assert lib.all (option: embeddingFailures (embeddingAccess // embeddingManifest // { ${option} = embeddingIdentity.${option}; }) == [ embeddingRule ]
  && embeddingFailures (embeddingAccess // builtins.removeAttrs embeddingIdentity [ option ]) == [ embeddingRule ]) (builtins.attrNames embeddingIdentity);
assert builtins.elem "embedding-key:/run/secrets/embedding-key" reportedServer.systemd.services.chronicle.serviceConfig.LoadCredential;
# The migrate unit of a declared block is described as before; of a reported one, as asking the embedding server.
assert enabledServer.systemd.services.chronicle-migrate.description == "Chronicle database-scoped migrations without HTTP/models";
assert lib.hasInfix "asks the embedding server for its manifest" reportedServer.systemd.services.chronicle-migrate.description;
assert lib.all (key: reportedServer.systemd.services.chronicle-migrate.${key} == enabledServer.systemd.services.chronicle-migrate.${key}) [ "after" "requires" "wants" "wantedBy" ];
# Beside the managed embedding role, which derives its manifest from the block's declared options, manifestUrl is refused.
assert builtins.elem managedRoleRule (map (a: a.message) (ownAssertions reportedBesideManagedRole));
assert lib.any (a: !a.assertion && lib.hasPrefix "Chronicle: database.ssdTuning" a.message) retiredSsd.assertions;
assert !enabledServer.services.postgresql.enable;
assert !(builtins.elem 47330 enabledServer.networking.firewall.allowedTCPPorts);
assert enabledServer.services.nginx.virtualHosts."chronicle.example.net".locations."/".proxyWebsockets;
pkgs.runCommandLocal "chronicle-modules-test" {
  nativeBuildInputs = [ pkgs.jq ];
  declaredEmbedding = builtins.toJSON (renderedAccess // embeddingIdentity // { sendDimensions = false; });
  reportedEmbedding = builtins.toJSON (renderedAccess // embeddingManifest);
} ''
  # The embedding block of each kind, key for key, in the server's file and in the migration's: a declared one has no
  # manifestUrl, a reported one none of the six identity keys (sendDimensions among them).
  jq -e --argjson block "$declaredEmbedding" '.embedding == $block' ${configFile enabledServer}
  jq -e --argjson block "$reportedEmbedding" '.embedding == $block' ${configFile reportedServer}
  jq -e --argjson block "$reportedEmbedding" '.embedding | del(.credentialFile) == ($block | del(.credentialFile))' ${lib.last (lib.splitString " " reportedServer.systemd.services.chronicle-migrate.serviceConfig.ExecStart)}
  jq -e '.annotation.requestPolicy.identity == "strict-json-schema:responseTokens2048" and (.embedding | has("requestPolicy") | not)' ${lib.last (lib.splitString " " enabledServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.annotation.requestPolicy.identity == "glm-max-reasoning:responseTokens65536"' ${lib.last (lib.splitString " " glmServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.annotation.requestPolicy.identity == "strict-json-schema:responseTokens32768"' ${lib.last (lib.splitString " " strict32kServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.sessionTtlSeconds == 2592000' ${lib.last (lib.splitString " " enabledServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.sessionTtlSeconds == 3600' ${lib.last (lib.splitString " " shortSessionServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.indexing == {annotationSessions:4,embeddingRequests:8,embeddingBatchSize:16}' ${lib.last (lib.splitString " " enabledServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.indexing == {annotationSessions:8,embeddingRequests:12,embeddingBatchSize:3,annotationContinuations:true}' ${lib.last (lib.splitString " " capacityServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.indexing == {annotationSessions:4,embeddingRequests:8,embeddingBatchSize:16,claimOrder:"waiting",bulkLanes:2}' ${configFile waitingServer}
  jq -e '.indexing == {annotationSessions:4,embeddingRequests:8,embeddingBatchSize:16,providerBackoff:true}' ${configFile backoffServer}
  # The large lanes: a value above 1 is rendered, under either order, and is the only difference from the file of the
  # same deployment without it.
  jq -e --slurpfile without ${configFile (waitingWith { annotationSessions = 5; })} '.indexing.largeLanes == 2 and (.indexing | del(.largeLanes)) == $without[0].indexing and del(.indexing) == ($without[0] | del(.indexing))' ${configFile (waitingWith { annotationSessions = 5; largeLanes = 2; })}
  jq -e --slurpfile without ${configFile enabledServer} '.indexing.largeLanes == 2 and (.indexing | del(.largeLanes)) == $without[0].indexing and del(.indexing) == ($without[0] | del(.indexing))' ${configFile (sourceIdWith { largeLanes = 2; })}
  jq -e '.embedding.sendDimensions == false' ${lib.last (lib.splitString " " enabledServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.embedding.sendDimensions == true' ${lib.last (lib.splitString " " sendDimensions.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.allowInsecureHttp == false and .secureCookies == true' ${lib.last (lib.splitString " " enabledServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.allowInsecureHttp == true and .secureCookies == false and .allowedOrigin == "http://192.168.50.10:47330"' ${lib.last (lib.splitString " " privateHttpServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.allowInsecureHttp == true and .secureCookies == true' ${lib.last (lib.splitString " " optedInHttpsServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.excludeDefaultProfile == false and .excludedYoloProfiles == [] and .uploadProtocol == "parts"' ${lib.last (lib.splitString " " linux.systemd.user.services.chronicle-collector.Service.ExecStart)}
  jq -e '.excludeDefaultProfile == true and .excludedYoloProfiles == ["Foo","default","foo"] and .discoverNative == true and .discoverYolo == true' ${lib.last (lib.splitString " " admission.systemd.user.services.chronicle-collector.Service.ExecStart)}
  jq -e '.tokenFile == "/run/secrets/chronicle-agent"' ${lib.last (lib.splitString " " linux.systemd.user.services.chronicle-collector.Service.ExecStart)}
  jq -e '.tokenFile == "/run/secrets/chronicle-ingest"' ${lib.last (lib.splitString " " separate.systemd.user.services.chronicle-collector.Service.ExecStart)}
  jq -e '.tokenFile == "/run/secrets/chronicle-ingest" and .redactions.secretFiles == ["/run/secrets/synthetic-other-credential"]' ${lib.last (lib.splitString " " collectorOnly.systemd.user.services.chronicle-collector.Service.ExecStart)}
  jq -e '.staticTokens == [] and .maxBodyBytes == 8388608' ${lib.last (lib.splitString " " enabledServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.staticTokens[0] == {id:"71d275ae-570d-4155-b4df-d84521f2043a",userId:"alice",name:"collector",scopes:["Ingest"],tokenFile:"/run/credentials/chronicle.service/static-token-${builtins.hashString "sha256" staticToken.id}"}' ${lib.last (lib.splitString " " staticServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  touch "$out"
''
