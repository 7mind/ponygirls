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
  # Hosting on a native store (MongoDB, ClickHouse): rendered and ordered in spite of the release veto, which is the one
  # refusal of a valid deployment; PostgreSQL's files are the ones of before. The checks name the assertion that fires
  # (nix/lib/chronicle-native-store.nix names its checks) and take its message from there.
  native = import ../lib/chronicle-native-store.nix { inherit lib; };
  # Each store's expectation, written beside its leaf and not read from it.
  expect = { mongodb = import ./chronicle-mongodb-expect.nix; clickhouse = import ./chronicle-clickhouse-expect.nix; };
  chronicleOf = cfg: cfg.smind.services.chronicle;
  nativeBase = (builtins.removeAttrs serverConfig.smind.services.chronicle [ "database" ]) // { search.indexDeadlineMs = 5000; };
  stores = {
    mongodb = { storage = "mongodb"; mongodb = { hosts = [ "127.0.0.1:27017" ]; replicaSet = "rs0"; database = "chronicle"; readinessUnit = "mongodb.service"; }; };
    clickhouse = { storage = "clickhouse"; clickhouse = { url = "http://127.0.0.1:18123"; database = "chronicle"; user = "chronicle"; readinessUnit = "clickhouse.service"; }; };
  };
  mongodbLogin = { user = "chronicle"; passwordFile = "/run/secrets/synthetic-mongodb-password"; authSource = "admin"; };
  clickhousePassword = "/run/secrets/synthetic-clickhouse-password";
  nativeServer = store: extra: server { smind.services.chronicle = lib.recursiveUpdate (lib.recursiveUpdate nativeBase stores.${store}) extra; };
  nativeEmbedding = store: embedding: server { smind.services.chronicle = (lib.recursiveUpdate nativeBase stores.${store}) // { inherit embedding; }; };
  byText = lib.sort (a: b: a < b);
  refusal = cfg: byText (map (a: a.message) (ownAssertions cfg));
  checkNamed = cfg: name:
    let args = { context = "Chronicle"; cfg = chronicleOf cfg; };
    in ((native.renderChecksNamed args) // (native.hostingChecksNamed args)).${name}.message;
  # The release veto a deployment of the selected native store is expected to meet: none once that store is released.
  vetoesOf = cfg: let store = (chronicleOf cfg).storage; in lib.optional expect.${store}.vetoed (native.vetoMessage "Chronicle" store);
  vetoCount = store: if expect.${store}.vetoed then 1 else 0;
  # Refused by the expected release veto and by exactly the named checks (no value is told in any message).
  refusedBy = cfg: names: refusal cfg == byText (vetoesOf cfg ++ map (checkNamed cfg) names);
  refusedAlone = cfg: names: refusal cfg == byText (map (checkNamed cfg) names);
  # What no one gets to build: the file the server would read, forced.
  rendersNothing = cfg: !(builtins.tryEval (builtins.deepSeq (configFile cfg) true)).success;
  mongoServer = nativeServer "mongodb" { };
  clickhouseNative = nativeServer "clickhouse" { };
  mongoLoginServer = nativeServer "mongodb" { mongodb.login = mongodbLogin; };
  clickhousePasswordServer = nativeServer "clickhouse" { clickhouse.passwordFile = clickhousePassword; };
  waitedMongo = nativeServer "mongodb" { mongodb.startWaitMs = 30000; };
  waitedClickhouse = nativeServer "clickhouse" { clickhouse.startWaitMs = 30000; };
  otherReadiness = nativeServer "mongodb" { mongodb.readinessUnit = "other-mongodb.service"; };
  otherDeadline = nativeServer "mongodb" { search.indexDeadlineMs = 9000; };
  filesystemMongo = nativeServer "mongodb" { files.placement = "filesystem"; };
  renamedFilesystem = nativeServer "mongodb" { files = { placement = "filesystem"; directory = "bytes"; }; };
  filesystemClickhouse = nativeServer "clickhouse" { files.placement = "filesystem"; };
  mongoWithModels = nativeServer "mongodb" { models.embedding = managedRole; };
  explicitPostgres = server (lib.recursiveUpdate serverConfig { smind.services.chronicle.storage = "postgresql"; });
  explicitReported = server { smind.services.chronicle = serverConfig.smind.services.chronicle // { storage = "postgresql"; embedding = embeddingAccess // embeddingManifest; }; };
  migrationFile = cfg: lib.last (lib.splitString " " cfg.systemd.services.chronicle-migrate.serviceConfig.ExecStart);
  unitOf = cfg: name: toString cfg.systemd.units.${name}.unit;
  mongoWith = edit: nativeServer "mongodb" edit;
  clickhouseWith = edit: nativeServer "clickhouse" edit;
  # The other release flags, to see that the veto is the release flag of the selected store and of no other.
  releasedMongodb = import ../lib/chronicle-native-store.nix { inherit lib; release = { mongodb = true; clickhouse = false; }; };
  releasedClickhouse = import ../lib/chronicle-native-store.nix { inherit lib; release = { mongodb = false; clickhouse = true; }; };
  vetoPasses = module: store: lib.all (a: a.assertion) (module.veto "Chronicle" { storage = store; });
  # Provider sign-in (accounts.sso): an issuer with a secret and trust anchors, and a declared user's identity.
  signIn = {
    enable = true;
    providers.corp.oidc = { issuer = "https://id.example.org"; clientId = "archive"; clientSecretFile = "/run/secrets/corp-secret"; caFile = "/run/secrets/corp-ca"; };
    rules = [ { name = "everyone"; provider = "corp"; everyone = true; outcome = "review"; } ];
  };
  aliceIdentities = [ { provider = "corp"; subject = "alice"; } ];
  accountsServer = sso: edit: server (lib.recursiveUpdate (lib.recursiveUpdate serverConfig { smind.services.chronicle = {
    users.alice = { admin = true; identities = aliceIdentities; };
    accounts = { enable = true; keyFile = "/run/secrets/accounts-key"; inherit sso; };
  }; }) { smind.services.chronicle = edit; });
  accountsOnly = accountsServer { } { users.alice.identities = [ ]; };
  signInServer = accountsServer signIn { };
  signInOffServer = accountsServer (signIn // { enable = false; }) { };
  directoryNames = [ "../escape" "a/b" "." ".." ".hidden" "" "credentials" "backups" "with space" "/abs" ];
in
# Provider sign-in. Switched off, with everything of it stated, the files and the units are those of the same server
# without its options; switched on, the server and its migration each load the secret and the trust anchors.
assert ownAssertions signInServer == [ ] && ownAssertions signInOffServer == [ ] && ownAssertions accountsOnly == [ ];
assert configFile signInOffServer == configFile accountsOnly && migrationFile signInOffServer == migrationFile accountsOnly;
assert lib.all (name: unitOf signInOffServer name == unitOf accountsOnly name && unitOf signInServer name != unitOf accountsOnly name) [ "chronicle.service" "chronicle-migrate.service" ];
assert lib.all (name: lib.all (credential: lib.hasInfix "LoadCredential=${credential}\n" signInServer.systemd.units.${name}.text)
  [ "sso-corp-client-secret:/run/secrets/corp-secret" "sso-corp-ca:/run/secrets/corp-ca" ]) [ "chronicle.service" "chronicle-migrate.service" ];
assert ownAssertions (accountsServer signIn { accounts.enable = lib.mkForce false; }) != [ ];
assert ownAssertions (accountsServer signIn { accounts.sso.providers.corp.oidc.clientSecretFile = "/nix/store/secret"; }) != [ ];
assert ownAssertions (accountsServer signIn { accounts.sso.providers.corp.oidc.caFile = "anchors.pem"; }) != [ ];
assert ownAssertions (accountsServer signIn { accounts.sso.providers.corp.github.clientId = "0123456789abcdef0123"; }) != [ ];
assert ownAssertions (accountsServer signIn { accounts.sso.rules = [ { name = "absent"; provider = "absent"; everyone = true; outcome = "deny"; } ]; }) != [ ];
assert ownAssertions (accountsServer signIn { accounts.sso.rules = [ { name = "bare"; provider = "corp"; outcome = "admit"; } ]; }) != [ ];
assert ownAssertions (accountsServer signIn { users.alice.identities = [ { provider = "absent"; subject = "alice"; } ]; }) != [ ];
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
assert linux.programs.mcp.servers.keep-me.command == "/bin/false";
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
assert ownAssertions privateHttpServer == [ ];
assert ownAssertions optedInHttpsServer == [ ];
assert privateHttpServer.smind.services.chronicle.listenAddress == "127.0.0.1";
assert !(builtins.elem 47330 privateHttpServer.networking.firewall.allowedTCPPorts);
assert !(disabledServer.systemd.services ? chronicle);
assert defaultPackageServer.smind.services.chronicle.package.toolchain.nativeImageFlags == [ "--static" "--libc=musl" ];
assert builtins.isString defaultPackageServer.smind.services.chronicle.package.offlineAssemblyCheck.drvPath;
assert enabledServer.systemd.services.chronicle.serviceConfig.User == "chronicle";
assert enabledServer.systemd.services.chronicle.serviceConfig.TimeoutStopSec == 60;
assert rejectedCapacity "annotationSessions" 0;
assert rejectedCapacity "annotationSessions" 9;
assert rejectedCapacity "embeddingSessions" (-1);
assert rejectedCapacity "embeddingSessions" 9;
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
# PostgreSQL: the explicit selection is the implicit one, file for file and unit for unit, for either kind of identity; the
# options of a native store that are set under it are refused, and nothing native is rendered.
assert configFile explicitPostgres == configFile enabledServer && configFile explicitReported == configFile reportedServer;
assert migrationFile explicitPostgres == migrationFile enabledServer && migrationFile explicitReported == migrationFile reportedServer;
assert lib.all (name: unitOf explicitPostgres name == unitOf enabledServer name) [ "chronicle.service" "chronicle-migrate.service" ];
assert ownAssertions explicitPostgres == [ ] && ownAssertions explicitReported == [ ];
assert refusedAlone (server (lib.recursiveUpdate serverConfig { smind.services.chronicle.mongodb = stores.mongodb.mongodb; })) [ "postgresqlWithNative" ];
assert refusedAlone (server (lib.recursiveUpdate serverConfig { smind.services.chronicle.clickhouse = stores.clickhouse.clickhouse; })) [ "postgresqlWithNative" ];
assert refusedAlone (server (lib.recursiveUpdate serverConfig { smind.services.chronicle.files.placement = "filesystem"; })) [ "postgresqlWithPlacement" ];
assert refusedAlone (server (lib.recursiveUpdate serverConfig { smind.services.chronicle.search.indexDeadlineMs = 5000; })) [ "postgresqlWithPlacement" ];
# A valid deployment on either native store is refused by the release veto of that store, as its expectation says, and
# by nothing else, and its file and units are there to look at; the veto is that store's release flag and no other's.
assert refusal mongoServer == vetoesOf mongoServer && refusal clickhouseNative == vetoesOf clickhouseNative;
assert refusal mongoLoginServer == refusal mongoServer && refusal clickhousePasswordServer == refusal clickhouseNative;
assert refusal waitedMongo == refusal mongoServer && refusal otherReadiness == refusal mongoServer && refusal renamedFilesystem == refusal mongoServer;
assert vetoPasses releasedMongodb "mongodb" && !(vetoPasses releasedMongodb "clickhouse") && vetoPasses releasedClickhouse "clickhouse" && !(vetoPasses releasedClickhouse "mongodb");
assert vetoPasses native "mongodb" == !expect.mongodb.vetoed && vetoPasses native "clickhouse" == !expect.clickhouse.vetoed && vetoPasses native "postgresql";
# On a native store: no migration unit, no PostgreSQL credential, the readiness of the selected store in place of the
# migration in the server's ordering, and what the models and the network add stays.
assert !(mongoServer.systemd.services ? chronicle-migrate) && !(clickhouseNative.systemd.services ? chronicle-migrate);
assert mongoServer.systemd.services.chronicle.requires == [ (chronicleOf mongoServer).mongodb.readinessUnit ];
assert clickhouseNative.systemd.services.chronicle.requires == [ (chronicleOf clickhouseNative).clickhouse.readinessUnit ];
assert lib.all (unit: builtins.elem unit mongoServer.systemd.services.chronicle.after) ([ "network-online.target" ] ++ mongoServer.systemd.services.chronicle.requires) && !(builtins.elem "chronicle-migrate.service" mongoServer.systemd.services.chronicle.after);
assert mongoServer.systemd.services.chronicle.wants == enabledServer.systemd.services.chronicle.wants;
assert otherReadiness.systemd.services.chronicle.requires == [ "other-mongodb.service" ] && builtins.elem "other-mongodb.service" otherReadiness.systemd.services.chronicle.after && !(builtins.elem "mongodb.service" otherReadiness.systemd.services.chronicle.after);
assert configFile otherReadiness == configFile mongoServer && configFile waitedMongo != configFile mongoServer;
assert otherReadiness.systemd.services.chronicle.serviceConfig == mongoServer.systemd.services.chronicle.serviceConfig;
assert byText mongoWithModels.systemd.services.chronicle.requires == byText [ "mongodb.service" "chronicle-model-embedding.service" ];
assert byText mongoWithModels.systemd.services.chronicle.after == byText [ "network-online.target" "mongodb.service" "chronicle-model-embedding.service" ];
assert lib.all (cfg: lib.all (entry: !(lib.hasPrefix "database-password:" entry)) cfg.systemd.services.chronicle.serviceConfig.LoadCredential) [ mongoServer clickhouseNative mongoLoginServer filesystemMongo ];
assert lib.tail enabledServer.systemd.services.chronicle.serviceConfig.LoadCredential == mongoServer.systemd.services.chronicle.serviceConfig.LoadCredential;
assert mongoLoginServer.systemd.services.chronicle.serviceConfig.LoadCredential == [ "mongodb-password:${mongodbLogin.passwordFile}" ] ++ mongoServer.systemd.services.chronicle.serviceConfig.LoadCredential;
assert clickhousePasswordServer.systemd.services.chronicle.serviceConfig.LoadCredential == [ "clickhouse-password:${clickhousePassword}" ] ++ clickhouseNative.systemd.services.chronicle.serviceConfig.LoadCredential;
# The directory of the bytes: nothing is provisioned in the store; a directory is provisioned by the unit itself, under the
# state directory that the sandbox leaves writable, and the rendered path is below it; its name moves both.
assert !(mongoServer.systemd.services.chronicle.serviceConfig ? ExecStartPre) && !(enabledServer.systemd.services.chronicle.serviceConfig ? ExecStartPre);
assert builtins.length filesystemMongo.systemd.services.chronicle.serviceConfig.ExecStartPre == 1 && builtins.length filesystemClickhouse.systemd.services.chronicle.serviceConfig.ExecStartPre == 1;
assert filesystemMongo.systemd.services.chronicle.serviceConfig.ProtectSystem == "strict" && filesystemMongo.systemd.services.chronicle.serviceConfig.StateDirectory == "chronicle";
assert filesystemMongo.systemd.services.chronicle.serviceConfig.ExecStartPre != renamedFilesystem.systemd.services.chronicle.serviceConfig.ExecStartPre;
assert configFile filesystemMongo != configFile mongoServer && configFile filesystemMongo != configFile renamedFilesystem;
assert refusal filesystemMongo == refusal mongoServer;
# Each bad edit is refused by the expected veto and by the one check named, its file is never built, and no message of the refusal
# holds what was typed (the secrets here are marked).
assert lib.all (edit: let cfg = mongoWith edit; in refusedBy cfg [ "mongodbPasswordFile" ] && rendersNothing cfg) [
  { mongodb.login = mongodbLogin // { passwordFile = "relative/synthetic-secret"; }; }
  { mongodb.login = mongodbLogin // { passwordFile = "/nix/store/synthetic-secret"; }; }
  { mongodb.login = mongodbLogin // { passwordFile = "/run/credentials/chronicle.service/mongodb-password"; }; }
  { files.placement = "filesystem"; mongodb.login = mongodbLogin // { passwordFile = "/var/lib/chronicle/uploads/synthetic-secret"; }; }
];
assert lib.all (edit: let cfg = mongoWith edit; in refusedBy cfg [ "mongodbHosts" ] && rendersNothing cfg && !(lib.any (lib.hasInfix "synthetic-secret") (refusal cfg))) (map (hosts: { mongodb = { inherit hosts; }; }) [
  [ "operator:synthetic-secret@127.0.0.1:27017" ]
  [ "127.0.0.1:27017/?authMechanismProperties=synthetic-secret" ]
  [ "127.0.0.1:27017,127.0.0.1:27018" ]
  [ "127.0.0.1:0" ]
  [ "127.0.0.1:" ]
  [ "mongodb://127.0.0.1" ]
  [ ]
]);
assert lib.all (edit: let cfg = clickhouseWith edit; in refusedBy cfg [ "clickhouseUrl" ] && rendersNothing cfg && !(lib.any (lib.hasInfix "synthetic-secret") (refusal cfg))) (map (url: { clickhouse = { inherit url; }; }) [
  "http://operator:synthetic-secret@127.0.0.1:18123"
  "http://127.0.0.1:18123/?password=synthetic-secret"
  "http://127.0.0.1:18123/#synthetic-secret"
  "http://127.0.0.1:18123/path"
  "ftp://127.0.0.1:18123"
]);
assert lib.all (value: let cfg = clickhouseWith { clickhouse.passwordFile = value; }; in refusedBy cfg [ "clickhousePasswordFile" ] && rendersNothing cfg) [ "relative/synthetic-secret" "/nix/store/synthetic-secret" "/run/credentials/chronicle.service/clickhouse-password" ];
assert refusedBy (mongoWith { mongodb.replicaSet = "rs0&authMechanismProperties=synthetic-secret"; }) [ "mongodbReplicaSet" ] && refusedBy (mongoWith { mongodb.database = "chronicle/../other"; }) [ "mongodbDatabase" ];
assert refusedBy (mongoWith { mongodb.login = mongodbLogin // { authSource = "ad min"; }; }) [ "mongodbLogin" ] && refusedBy (mongoWith { mongodb.login = mongodbLogin // { user = ""; }; }) [ "mongodbLogin" ];
# A login of two of its three options is no login, and numbers beyond the server's bounds are no options.
assert rendersNothing (mongoWith { mongodb.login = builtins.removeAttrs mongodbLogin [ "authSource" ]; }) && rendersNothing (mongoWith { mongodb.login = builtins.removeAttrs mongodbLogin [ "user" ]; });
assert lib.all (edit: rendersNothing (mongoWith edit)) [ { mongodb.startWaitMs = 999; } { mongodb.startWaitMs = 3600001; } { search.indexDeadlineMs = 0; } { search.indexDeadlineMs = 9223372036855; } { mongodb.tls = "yes"; } ];
assert lib.all (edit: !(rendersNothing (mongoWith edit))) [ { mongodb.startWaitMs = 1000; } { mongodb.startWaitMs = 3600000; } { search.indexDeadlineMs = 9223372036854; } { mongodb.tls = true; } ];
assert rendersNothing (server { smind.services.chronicle = lib.recursiveUpdate nativeBase { storage = "memory"; }; });
# The readiness: required, a service unit's name, and none of the module's own.
assert refusedBy (mongoWith { mongodb.readinessUnit = null; }) [ "readinessRequired" ] && refusedBy (clickhouseWith { clickhouse.readinessUnit = null; }) [ "readinessRequired" ];
assert lib.all (unit: refusedBy (mongoWith { mongodb.readinessUnit = unit; }) [ "readinessOwned" ]) [ "chronicle.service" "chronicle-migrate.service" "chronicle-model-annotation.service" "chronicle-model-embedding.service" ];
assert lib.all (unit: refusedBy (clickhouseWith { clickhouse.readinessUnit = unit; }) [ "readinessName" ]) [ "clickhouse.timer" "clickhouse.target" "clickhouse.socket" ];
assert refusedBy (mongoWith { search.indexDeadlineMs = null; }) [ "searchDeadline" ];
# What is not the selected store's is not set beside it: not the other native store, not a PostgreSQL option.
assert refusedBy (mongoWith { clickhouse = stores.clickhouse.clickhouse; }) [ "unselectedSection" ] && refusedBy (clickhouseWith { mongodb = stores.mongodb.mongodb; }) [ "unselectedSection" ];
assert lib.all (edit: let cfg = mongoWith edit; in builtins.length (refusal cfg) == 1 + vetoCount "mongodb" && lib.all (veto: builtins.elem veto (refusal cfg)) (vetoesOf cfg)) [
  { database.readinessUnit = "ponygirls-database-chronicle.service"; }
  { database.jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/chronicle"; }
  { database.passwordFile = "/run/secrets/chronicle-database-password"; }
];
assert refusedBy (nativeServer "mongodb" { storage = "mongodb"; mongodb = null; }) [ "selectedSection" ];
# The directory's name is one plain component; nothing else is a directory this module makes, and nothing is built for it.
assert lib.all (name: let cfg = mongoWith { files = { placement = "filesystem"; directory = name; }; }; in refusedBy cfg [ "filesDirectory" ] && rendersNothing cfg) directoryNames;
assert lib.all (name: let cfg = mongoWith { files.directory = name; }; in refusal cfg == refusal mongoServer) directoryNames;
# The declared identity of a native store (provisional policy): a reported block, a mixed one and a missing one are
# refused beside the expected veto, each by more than the veto, and a declared one by nothing more.
assert builtins.length (refusal (nativeEmbedding "mongodb" (embeddingAccess // embeddingManifest))) == 1 + vetoCount "mongodb" && builtins.length (refusal (nativeEmbedding "clickhouse" (embeddingAccess // embeddingManifest))) == 1 + vetoCount "clickhouse";
assert builtins.elem embeddingRule (refusal (nativeEmbedding "mongodb" (embeddingAccess // embeddingIdentity // embeddingManifest))) && builtins.elem embeddingRule (refusal (nativeEmbedding "clickhouse" embeddingAccess));
assert builtins.length (refusal (nativeEmbedding "mongodb" (embeddingAccess // embeddingIdentity))) == vetoCount "mongodb";
pkgs.runCommandLocal "chronicle-modules-test" {
  nativeBuildInputs = [ pkgs.jq ];
  declaredEmbedding = builtins.toJSON (renderedAccess // embeddingIdentity // { sendDimensions = false; });
  reportedEmbedding = builtins.toJSON (renderedAccess // embeddingManifest);
} ''
  # Provider sign-in: each unit's file names the secret and the trust anchors among that unit's own credentials.
  jq -e '.accounts.sso.origin == .allowedOrigin and (.accounts.sso.providers[0].settings | .clientSecretFile == "/run/credentials/chronicle.service/sso-corp-client-secret" and .caFile == "/run/credentials/chronicle.service/sso-corp-ca")' ${configFile signInServer}
  jq -e '.accounts.sso.providers[0].settings | .clientSecretFile == "/run/credentials/chronicle-migrate.service/sso-corp-client-secret" and .caFile == "/run/credentials/chronicle-migrate.service/sso-corp-ca"' ${migrationFile signInServer}
  jq -e --argjson identities ${lib.escapeShellArg (builtins.toJSON aliceIdentities)} '.users[0].identities == $identities' ${configFile signInServer}
  jq -e '(.accounts | has("sso") | not) and (.users[0] | has("identities") | not)' ${configFile signInOffServer}
  # The embedding block of each kind, key for key, in the server's file and in the migration's: a declared one has no
  # manifestUrl, a reported one none of the six identity keys (sendDimensions among them).
  jq -e --argjson block "$declaredEmbedding" '.embedding == $block' ${configFile enabledServer}
  jq -e --argjson block "$reportedEmbedding" '.embedding == $block' ${configFile reportedServer}
  jq -e --argjson block "$reportedEmbedding" '.embedding | del(.credentialFile) == ($block | del(.credentialFile))' ${lib.last (lib.splitString " " reportedServer.systemd.services.chronicle-migrate.serviceConfig.ExecStart)}
  jq -e '.annotation.requestPolicy.identity == "strict-json-schema:responseTokens2048" and (.embedding | has("requestPolicy") | not)' ${lib.last (lib.splitString " " enabledServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.annotation.requestPolicy.identity == "glm-max-reasoning:responseTokens65536"' ${lib.last (lib.splitString " " glmServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.annotation.requestPolicy.identity == "strict-json-schema:responseTokens32768"' ${lib.last (lib.splitString " " strict32kServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.sessionTtlSeconds == 3600' ${lib.last (lib.splitString " " shortSessionServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.indexing == {annotationSessions:4,embeddingRequests:8,embeddingBatchSize:16}' ${lib.last (lib.splitString " " enabledServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e --slurpfile without ${configFile enabledServer} '.indexing.embeddingSessions == 2 and (.indexing | del(.embeddingSessions)) == $without[0].indexing' ${configFile (sourceIdWith { embeddingSessions = 2; })}
  jq -e '.indexing == {annotationSessions:8,embeddingRequests:12,embeddingBatchSize:3,annotationContinuations:true}' ${lib.last (lib.splitString " " capacityServer.systemd.services.chronicle.serviceConfig.ExecStart)}
  jq -e '.indexing == {annotationSessions:4,embeddingRequests:8,embeddingBatchSize:16,claimOrder:"waiting",bulkLanes:2}' ${configFile waitingServer}
  jq -e '.indexing == {annotationSessions:4,embeddingRequests:8,embeddingBatchSize:16,providerBackoff:true}' ${configFile backoffServer}
  # The large lanes: a value above 1 is rendered, under either order, and is the only difference from the file of the
  # same deployment without it.
  jq -e --slurpfile without ${configFile (waitingWith { annotationSessions = 5; })} '.indexing.largeLanes == 2 and (.indexing | del(.largeLanes)) == $without[0].indexing and del(.indexing) == ($without[0] | del(.indexing))' ${configFile (waitingWith { annotationSessions = 5; largeLanes = 2; })}
  jq -e --slurpfile without ${configFile enabledServer} '.indexing.largeLanes == 2 and (.indexing | del(.largeLanes)) == $without[0].indexing and del(.indexing) == ($without[0] | del(.indexing))' ${configFile (sourceIdWith { largeLanes = 2; })}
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
  # Native store hosting: the file is the selected section and the members beside it, exactly, each optional member only
  # when set, and nothing of PostgreSQL; a variation of one option moves what it names and nothing else.
  jq -e '[has("storage"),has("files"),has("search"),has("mongodb"),has("clickhouse"),has("data_dir")] | any | not' ${configFile enabledServer}
  jq -e '[has("storage"),has("files"),has("search"),has("mongodb"),has("clickhouse"),has("data_dir")] | any | not' ${configFile explicitPostgres}
  jq -e '.storage == "mongodb" and .files == "store" and (has("data_dir") | not) and (has("clickhouse") | not) and (.search | keys) == ["index","indexDeadlineMs","indexScan"] and .search.index == "shared" and .search.indexScan == "exact"' ${configFile mongoServer}
  jq -e '.storage == "clickhouse" and .files == "store" and (has("data_dir") | not) and (has("mongodb") | not)' ${configFile clickhouseNative}
  jq -e 'has("jdbcUrl") or has("databaseUser") or has("databasePasswordFile") or has("databaseLimits") | not' ${configFile mongoServer}
  jq -e 'has("jdbcUrl") or has("databaseUser") or has("databasePasswordFile") or has("databaseLimits") | not' ${configFile clickhouseNative}
  jq -e '.mongodb | keys == ["database","url"] and (.url | test("@|password|user|authMech") | not)' ${configFile mongoServer}
  jq -e --slurpfile without ${configFile mongoServer} '.mongodb.user == "chronicle" and .mongodb.authSource == "admin" and .mongodb.passwordFile == "/run/credentials/chronicle.service/mongodb-password" and (.mongodb | del(.user, .authSource, .passwordFile)) == $without[0].mongodb and del(.mongodb) == ($without[0] | del(.mongodb))' ${configFile mongoLoginServer}
  jq -e --slurpfile without ${configFile clickhouseNative} '.clickhouse.passwordFile == "/run/credentials/chronicle.service/clickhouse-password" and (.clickhouse | del(.passwordFile)) == $without[0].clickhouse and del(.clickhouse) == ($without[0] | del(.clickhouse))' ${configFile clickhousePasswordServer}
  jq -e '.clickhouse | keys == ["database","url","user"]' ${configFile clickhouseNative}
  jq -e --slurpfile without ${configFile mongoServer} '.mongodb.startWaitMs == 30000 and (.mongodb | del(.startWaitMs)) == $without[0].mongodb and del(.mongodb) == ($without[0] | del(.mongodb))' ${configFile waitedMongo}
  jq -e --slurpfile without ${configFile clickhouseNative} '.clickhouse.startWaitMs == 30000 and (.clickhouse | del(.startWaitMs)) == $without[0].clickhouse and del(.clickhouse) == ($without[0] | del(.clickhouse))' ${configFile waitedClickhouse}
  jq -e --slurpfile without ${configFile mongoServer} '.search.indexDeadlineMs == 9000 and del(.search.indexDeadlineMs) == ($without[0] | del(.search.indexDeadlineMs))' ${configFile otherDeadline}
  jq -e --slurpfile without ${configFile mongoServer} '.files == "filesystem" and .data_dir == "/var/lib/chronicle/uploads" and del(.files, .data_dir) == ($without[0] | del(.files))' ${configFile filesystemMongo}
  jq -e --slurpfile without ${configFile filesystemMongo} '.data_dir == "/var/lib/chronicle/bytes" and del(.data_dir) == ($without[0] | del(.data_dir))' ${configFile renamedFilesystem}
  # Both stores' embedding block is the declared one, as before.
  jq -e --argjson block "$declaredEmbedding" '.embedding == $block' ${configFile mongoServer}
  # The directory of the bytes, by what the unit runs before the server (substituting the state directory for a disposable
  # one; the walk of the ancestry starts at the root of the file system, which in the build sandbox is not the builder's
  # to vouch for, so the copy that is run starts it at the build directory): it makes the rendered directory private, makes it again unchanged, and repairs and replaces nothing.
  ${lib.concatMapStrings (cfg: ''
    state="$(mktemp -d)"
    substitute ${lib.head cfg.systemd.services.chronicle.serviceConfig.ExecStartPre} provision --replace-fail /var/lib/chronicle "$state" --replace-fail chronicle_base=/ "chronicle_base=$TMPDIR"
    root="$(jq -r --arg state "$state" '.data_dir | sub("^/var/lib/chronicle"; $state)' ${configFile cfg})"
    test "$root" != "$state"
    jq -e --arg dir "${cfg.systemd.services.chronicle.serviceConfig.StateDirectory}" '.data_dir | startswith("/var/lib/" + $dir + "/")' ${configFile cfg}
    bash provision
    test "$(stat -c %a "$root")" = 700
    test "$(find "$state" -mindepth 1 | wc -l)" = 1
    bash provision
    chmod 755 "$root"
    if bash provision 2>/dev/null; then echo "a directory of the wrong mode was accepted"; exit 1; fi
    test "$(stat -c %a "$root")" = 755
    chmod 700 "$root"
    rmdir "$root"
    ln -s "$state" "$root"
    if bash provision 2>/dev/null; then echo "a symbolic link was accepted"; exit 1; fi
    test -L "$root"
    rm "$root"
    chmod 775 "$state"
    if bash provision 2>/dev/null; then echo "an ancestor that others can write was accepted"; exit 1; fi
    test -z "$(find "$state" -mindepth 1)"
    chmod 700 "$state"
    rm -rf "$state"
  '') [ filesystemMongo renamedFilesystem filesystemClickhouse ]}
  touch "$out"
''
