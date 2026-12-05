# Behavioral-Active Blackbox-Group; Specified deployment contract.
# Standalone HM boundary: no downstream hosts, secrets, cfg-meta or agenix.
{
  pkgs,
  inputs,
  agenticServicesModule ? import ../hm/agentic-services-server.nix { inherit inputs; },
}:
let
  inherit (pkgs) lib;
  eval =
    modules:
    lib.evalModules {
      specialArgs = { inherit pkgs; };
      modules = [
        agenticServicesModule
        ./user-services-stub.nix
      ]
      ++ modules;
    };
  legacy = eval [ ./agentic-services-legacy-config.nix ];
  cfg = legacy.config;
  artifacts = cfg.lib.ponygirls.agenticServices;
  units = cfg.systemd.user.services;
  extend =
    settings:
    (legacy.extendModules { modules = [ { smind.hm.services.agentic = settings; } ]; }).config;
  allAssertions = config: lib.all (a: a.assertion) config.assertions;
  fails = settings: !allAssertions (extend settings);
  bindingModes = [ "inode-anchored" "unsafe-off" ];
  bindingConfig = mode: extend { manure.rootBindingMode = mode; };
  bindingArtifact = mode: (bindingConfig mode).lib.ponygirls.agenticServices.manureConfig;
  # Inputs deliberately absent: disabled module must not resolve package defaults.
  inert =
    (lib.evalModules {
      specialArgs = { inherit pkgs; };
      modules = [
        (import ../hm/agentic-services-server.nix { inputs = { }; })
        ./user-services-stub.nix
      ];
    }).config;
  disabled = extend { enable = lib.mkForce false; };
  retired = extend {
    haystack = {
      enable = lib.mkForce false;
      agentTokenFile = lib.mkForce null;
    };
    manure = {
      enable = lib.mkForce false;
      agentTokenFile = lib.mkForce null;
    };
  };
  combos = lib.cartesianProduct {
    haystack = [
      true
      false
    ];
    manure = [
      true
      false
    ];
    blabber = [
      true
      false
    ];
    # Haystack's store: PostgreSQL (the legacy binding's `database`) or ClickHouse alone.
    clickhouse = [
      false
      true
    ];
  };
  testCombo =
    flags:
    let
      c = extend {
        haystack = {
          enable = lib.mkForce flags.haystack;
          agentTokenFile = lib.mkForce (if flags.haystack then "/run/secrets/haystack" else null);
        } // lib.optionalAttrs flags.clickhouse clickhouseAlone;
        manure = {
          enable = lib.mkForce flags.manure;
          agentTokenFile = lib.mkForce (if flags.manure then "/run/secrets/manure" else null);
        };
        blabber = {
          enable = flags.blabber;
          package = pkgs.hello;
          database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/blabber"; passwordFile = "/run/secrets/blabber-database"; readinessUnit = "ponygirls-database-blabber.service"; };
        };
      };
      names = builtins.attrNames c.systemd.user.services;
      proxy = c.lib.ponygirls.agenticServices.proxyConfig.text;
      setup = c.systemd.user.services.ivm-services-setup.Service.ExecStart.text;
    in
    assert allAssertions c;
    assert builtins.elem "ivm-haystack" names == flags.haystack;
    assert builtins.elem "ivm-haystack-migrate" names == flags.haystack;
    # PostgreSQL's dump, its timer and its directory exist only while PostgreSQL is Haystack's store.
    assert builtins.elem "ivm-haystack-backup" names == (flags.haystack && !flags.clickhouse);
    assert (c.systemd.user.timers ? ivm-haystack-backup) == (flags.haystack && !flags.clickhouse);
    assert (c.warnings != [ ]) == (flags.haystack && flags.clickhouse);
    assert builtins.elem "ivm-manure" names == flags.manure;
    assert lib.hasInfix ":8445" proxy == flags.haystack;
    assert lib.hasInfix ":8446" proxy == flags.manure;
    assert lib.hasInfix "--haystack-agent-file" setup == flags.haystack;
    assert lib.hasInfix "--manure-agent-file" setup == flags.manure;
    assert builtins.elem "ivm-blabber" names == flags.blabber;
    assert builtins.elem "ivm-blabber-migrate" names == flags.blabber;
    assert lib.hasInfix ":8448" proxy == flags.blabber;
    assert builtins.elem "ivm-blabber-setup" names == flags.blabber;
    assert !(lib.hasInfix "blabber" setup);
    assert (c.lib.ponygirls.agenticServices ? blabberConfig) == flags.blabber;
    assert lib.hasInfix "backups" setup == (flags.haystack && !flags.clickhouse);
    true;
  http = extend { host.scheme = lib.mkForce "http"; };
  # Haystack on ClickHouse (`storage`, `clickhouse`), beside the legacy binding's PostgreSQL rendering.
  stores = import ./haystack-hm-store-variants.nix { inherit lib; };
  inherit (stores) keyUnit;
  clickhouseConnection = stores.connection;
  clickhouseAlone = stores.alone;
  externalSection = stores.external;
  onStore = lib.mapAttrs (_: settings: extend { haystack = settings; }) stores.settings;
  onClickhouse = onStore.clickhouse;
  bothOnClickhouse = onStore.clickhouseWithDatabase;
  bothOnPostgresql = onStore.postgresqlWithClickhouse;
  externalClickhouse = onStore.external;
  # Wired to the managed provider, whose adapter the module imports: the key's connection is the option's value.
  managedClickhouse = (legacy.extendModules { modules = [ ({ config, ... }: {
    ponygirls.serviceClickhouse = { enable = true; databases.haystack.passwordFile = "/run/secrets/haystack-clickhouse"; };
    smind.hm.services.agentic.haystack = clickhouseAlone // { clickhouse = config.ponygirls.serviceClickhouse.connections.haystack; };
  }) ]; }).config;
  haystackValue = config: config.lib.ponygirls.agenticServices.haystackConfig.value;
  haystackUnits = config: lib.filterAttrs (name: _: lib.hasPrefix "ivm-haystack" name) config.systemd.user.services;
  clickhouseSection = stores.section;
  storeRefusal = settings: failedMessages (extend { haystack = settings; });
  storeTypeRefused = settings: !(builtins.tryEval (builtins.deepSeq (extend { haystack = settings; }).smind.hm.services.agentic.haystack.clickhouse null)).success;
  # What the server admits and refuses of each member; haystack-module-config gives the same values to check-config.
  values = import ./haystack-clickhouse-values.nix;
  urls = values.url;
  memberRefused = member: value: storeTypeRefused { clickhouse = clickhouseConnection // { ${member} = value; }; };
  # The migration between the stores as a unit (haystack.migrateStore.enable), each store selected in turn, and the
  # heap bound of the native server (haystack.maxHeapMb).
  migratingOnPostgresql = extend { haystack = stores.settings.postgresqlWithClickhouse // { migrateStore.enable = true; }; };
  migratingOnClickhouse = extend { haystack = stores.settings.clickhouseWithDatabase // { migrateStore.enable = true; }; };
  migratingBounded = extend { haystack = stores.settings.postgresqlWithClickhouse // { migrateStore.enable = true; maxHeapMb = 256; }; };
  migratingExternal = extend { haystack = { clickhouse = externalSection; database.readinessUnit = lib.mkForce null; migrateStore.enable = true; }; };
  boundedHaystack = extend { haystack.maxHeapMb = 256; };
  migrationOf = config: (haystackUnits config).ivm-haystack-migrate-store;
  # The units of the migration and of the way back (migrate-store; revert-store, plain and with --target-unreachable),
  # by what follows the service's name in theirs, with what stands after the file on their command lines.
  transfers = { migrate-store = "migrate-store"; revert-store = "revert-store"; revert-store-target-unreachable = "revert-store"; };
  transferOptions = name: lib.optionalString (name == "revert-store-target-unreachable") " --target-unreachable";
  transferNames = builtins.attrNames transfers;
  transferOf = name: config: (haystackUnits config)."ivm-haystack-${name}";
  # Each unit's mark, a runtime directory of its own under the prefix; the server's unit tests the three.
  marks = { migrate-store = "haystack-migrating"; revert-store = "haystack-reverting"; revert-store-target-unreachable = "haystack-reverting-target-unreachable"; };
  absentUnder = prefix: map (mark: "!%t/${prefix}-${mark}") (builtins.attrValues marks);
  noMarkUnder = prefix: "${pkgs.coreutils}/bin/test " + lib.concatMapStringsSep " -a " (mark: "! -e %t/${prefix}-${mark}") (builtins.attrValues marks);
  everyTransfer = holds: lib.all holds transferNames;
  haystackFile = config: "${config.lib.ponygirls.agenticServices.haystackConfig}";
  haystackCommand = config: "${config.smind.hm.services.agentic.haystack.package}/bin/haystack-server";
  heapValues = import ./haystack-heap-values.nix;
  heapRefused = megabytes: !(builtins.tryEval (extend { haystack.maxHeapMb = megabytes; }).smind.hm.services.agentic.haystack.maxHeapMb).success;
  bothSectionsMessage = "smind.hm.services.agentic.haystack: migrateStore.enable requires both stores' options, database (the PostgreSQL store that is carried) and clickhouse (the ClickHouse database that takes it): migrate-store reads both sections of the configuration.";
  otherKeyMessage = key: owners: "smind.hm.services.agentic.haystack: clickhouse.readinessUnit names the managed ClickHouse key \"${key}\", the key of ${owners} (whose store section names the same key): a key is one service's under both providers, and this service, and its migrate-store, would be given a database provisioned for another. Give it a key of its own (ponygirls.serviceClickhouse.databases.<key>).";
  keyed = key: clickhouseConnection // { readinessUnit = "ponygirls-clickhouse-database-${key}.service"; };
  # Beside a Chronicle server of the same account (its module declares smind.hm.services.chronicle).
  besideChronicle = unit: settings: failedMessages (legacy.extendModules { modules = [ {
    options.smind.hm.services.chronicle = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
    config.smind.hm.services.chronicle = { enable = true; database.readinessUnit = unit; };
    config.smind.hm.services.agentic.haystack = settings;
  } ]; }).config;
  urlMessage = "smind.hm.services.agentic.haystack: clickhouse.url must be http://HOST[:PORT] or https://HOST[:PORT] (a host name or an address, a port from 1 to 65535) without user information, path, query or fragment: the password comes from clickhouse.passwordFile, never from the URL.";
  moved = extend {
    unitPrefix = lib.mkForce "custom";
    stateDirectory = lib.mkForce "/srv/private-agent-state";
    ports.crawl4ai = 9444;
    crawl4ai = {
      port = 21235;
      redisPort = 26379;
    };
    haystack.port = 57328;
    manure.port = 57329;
    searxng.port = 9888;
    setupDependencies = lib.mkForce [ "custom-secret-setup.service" ];
    static.root = "/srv/private-static";
    proxy = {
      extraHttpConfig = "limit_req_zone $binary_remote_addr zone=extra_login:1m rate=5r/m;";
      extraServerConfig = "server { listen 127.0.0.1:9448; server_name extra.example.test; location / { return 204; } }";
    };
  };
  customSearx = extend {
    searxng.settings = {
      server = {
        method = "GET";
        secret_key = "must-not-be-rendered";
        limiter = true;
        image_proxy = true;
      };
      search.formats = [
        "html"
        "json"
      ];
    };
  };
  # The CPU target of the native services (nativeCpuTarget): the legacy binding without its own packages, so that the
  # module builds Haystack's and Manure's.
  legacyConfig = import ./agentic-services-legacy-config.nix;
  modulePackages = args:
    let settings = (legacyConfig args).smind.hm.services.agentic;
    in { smind.hm.services.agentic = settings // lib.mapAttrs (name: _: builtins.removeAttrs settings.${name} [ "package" ]) { haystack = null; manure = null; }; };
  builtPackages = modules: (eval ([ modulePackages ] ++ modules)).config;
  defaultTarget = builtPackages [ ];
  oldestTarget = builtPackages [ { smind.hm.services.agentic.nativeCpuTarget = { march = "compatibility"; features = [ ]; }; } ];
  targetOf = target: (builtPackages [ { smind.hm.services.agentic.nativeCpuTarget = target; } ]).smind.hm.services.agentic.nativeCpuTarget;
  nativeOf = config: name: config.smind.hm.services.agentic.${name}.package.nativeArtifact;
  packagingDefault = name: pkgs.callPackage ../pkg/${name}/package.nix { squishLib = inputs.squish.lib; };
  cpuFlagsOf = artifact: lib.filter (flag: lib.hasPrefix "'-march=" flag || lib.hasPrefix "'-H:CPUFeatures=" flag) (lib.splitString " " artifact.buildPhase);
  # The two refusals of the CPU-target assertion: a package built for another target, and a package that records none.
  showTarget = target: "{ march = \"${target.march}\"; features = [ ${lib.concatMapStrings (feature: "\"${feature}\" ") target.features}]; }";
  otherTarget = name: built: option: "smind.hm.services.agentic: ${name}.package is built for the CPU target ${showTarget built}, but nativeCpuTarget is ${showTarget option}: set nativeCpuTarget to ${showTarget built}, or remove ${name}.package (its override) and set only nativeCpuTarget.";
  noTarget = name: option: "smind.hm.services.agentic: ${name}.package records no CPU target (it is not built by nix/pkg/${name}/package.nix), so nativeCpuTarget ${showTarget option} cannot be applied to it: keep nativeCpuTarget at its default ${showTarget packagedTarget}, or remove ${name}.package, or set it to the packaging's package built with package.override { cpuTarget = ...; }.";
  packagedTarget = { march = "x86-64-v3"; features = [ "SHA" ]; };
  oldest = { march = "compatibility"; features = [ ]; };
  withAes = { march = "x86-64-v3"; features = [ "AES" "SHA" ]; };
  # A feature merged into the default at the default's own priority (the review's example): the value decides, not how
  # the option was defined.
  aesAtDefaultPriority = { nativeCpuTarget = lib.mkOptionDefault { features = [ "AES" ]; }; };
  overridden = name: target: (packagingDefault name).override { cpuTarget = target; };
  failedMessages = config: map (a: a.message) (lib.filter (a: !a.assertion) config.assertions);
  # An embedding endpoint by who states the identity of what it serves: the configuration (declared, the seven
  # members of the embedding space) or the embedding service (reported, `manifestUrl` in their place). Manure's block
  # also holds its worker's settings.
  embeddingTransport = { operationUrl = "http://127.0.0.1:8081/v1/embeddings"; credentialFile = "/run/secrets/embedding-key"; deadlineMs = 30000; maxResponseBytes = 1048576; maxBatch = 16; maxInputBytes = 16384; maxRequestBytes = 1048576; };
  embeddingSpace = { model = "fixture-embedding"; revision = "fixture-v1"; dimensions = 384; sendDimensions = false; documentPrefix = "passage: "; queryPrefix = "query: "; normalization = "cosine"; };
  embeddingManifest = { manifestUrl = "http://127.0.0.1:8081/v1/embeddings/manifest"; };
  embeddingWorker = { maxConcurrent = 2; maxQueued = 8; batchSize = 4; leaseSeconds = 120; pollIntervalMs = 500; };
  embeddingRule = option: "smind.hm.services.agentic: ${option} states either manifestUrl (the embedding service reports its identity) or all of model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix and normalization (the configuration declares it), never both and never neither.";
  # Each service's block: where it is set, the rest of it, and where it is rendered.
  embeddingBlocks = {
    haystack = { option = "haystack.retrieval.embedding"; rest = embeddingTransport; set = embedding: { haystack.retrieval.embedding = embedding; }; rendered = config: (haystackValue config).retrieval.embedding; };
    manure = { option = "manure.embedding"; rest = embeddingTransport // embeddingWorker; set = embedding: { manure.embedding = embedding; }; rendered = config: config.lib.ponygirls.agenticServices.manureConfig.value.embedding; };
  };
  # A block of exactly one kind is rendered key for key: a declared one as before a reported one existed (without
  # manifestUrl), a reported one without a member of the space. Both kinds at once, neither, and a space with a member
  # missing are refused with the rule, which names the options; a service that is off is not held to it.
  embeddingKinds = name: block:
    let having = embedding: extend (block.set embedding); refused = embedding: failedMessages (having embedding) == [ (embeddingRule block.option) ];
    in failedMessages (having (block.rest // embeddingSpace)) == [ ] && block.rendered (having (block.rest // embeddingSpace)) == block.rest // embeddingSpace
      && failedMessages (having (block.rest // embeddingManifest)) == [ ] && block.rendered (having (block.rest // embeddingManifest)) == block.rest // embeddingManifest
      && refused (block.rest // embeddingSpace // embeddingManifest) && refused block.rest
      && lib.all (member: refused (block.rest // embeddingManifest // { ${member} = embeddingSpace.${member}; }) && refused (block.rest // builtins.removeAttrs embeddingSpace [ member ])) (builtins.attrNames embeddingSpace)
      && failedMessages (extend (lib.recursiveUpdate (block.set block.rest) { ${name}.enable = lib.mkForce false; })) == [ ];
  noStatic = extend {
    static = {
      enable = lib.mkForce false;
      publishTokenFile = lib.mkForce null;
    };
  };
in
assert allAssertions (extend { manure.migrationReceiptDirectory = "/srv/manure-receipts"; });
assert builtins.all (mode:
  allAssertions (bindingConfig mode)
  && (bindingArtifact mode).value.root_binding == { inherit mode; }
  && fails { manure = { rootBindingMode = mode; migrationReceiptDirectory = "/srv/manure-receipts"; }; }
) bindingModes;
assert !(builtins.tryEval (bindingConfig "invalid").smind.hm.services.agentic.manure.rootBindingMode).success;
assert !(artifacts.manureConfig.value ? root_binding);
assert cfg.smind.hm.services.agentic.manure.rootBindingMode == "strict";
assert allAssertions cfg;
assert inert.systemd.user.services == { };
assert inert.systemd.user.timers == { };
assert inert.home.packages == [ ];
assert inert.fonts.fontconfig.enable == false;
assert inert.lib == { };
assert inert.xdg.configFile == { };
assert inert.assertions == [ ];
assert disabled.systemd.user.services == { };
assert disabled.systemd.user.timers == { };
assert disabled.lib == { };
assert disabled.home.packages == [ ];
assert builtins.all testCombo combos;
assert allAssertions retired;
assert
  builtins.attrNames retired.systemd.user.services == [
    "ivm-crawl4ai"
    "ivm-crawl4ai-redis"
    "ivm-searxng"
    "ivm-services-proxy"
    "ivm-services-setup"
  ];
assert units.ivm-services-setup.Unit.After == [ "agenix.service" ];
assert units.ivm-services-setup.Unit.Wants == [ "agenix.service" ];
assert !(units.ivm-services-setup.Unit ? Requires);
assert !(units.ivm-crawl4ai.Unit ? Requires);
assert
  units.ivm-crawl4ai.Unit.After == [
    "ivm-services-setup.service"
    "agenix.service"
    "ivm-crawl4ai-redis.service"
  ];
assert units.ivm-haystack.Unit.Requires == [ "ivm-haystack-migrate.service" ];
assert builtins.elem "ponygirls-database-haystack.service" units.ivm-haystack-migrate.Unit.Requires;
assert units.ivm-manure.Unit.Requires == [ "ivm-manure-migrate.service" ];
assert builtins.elem "ponygirls-database-manure.service" units.ivm-manure-migrate.Unit.Requires;
assert units.ivm-services-setup.Service.UMask == "0077";
assert units.ivm-crawl4ai.Service.NoNewPrivileges;
assert cfg.systemd.user.timers.ivm-haystack-backup.Timer.OnCalendar == "daily";
assert cfg.systemd.user.timers.ivm-haystack-backup.Timer.Persistent;
assert artifacts.manureConfig.value.viewer_dir == "${cfg.smind.hm.services.agentic.manure.package}/share/manure/web/viewer";
assert artifacts.manureConfig.value.native_mode == "linked";
assert artifacts.manureConfig.value.database.jdbcUrl == "jdbc:postgresql://127.0.0.1:15434/manure";
assert artifacts.manureConfig.value.database.passwordFile == "/run/secrets/manure-database";
assert artifacts.haystackConfig.value.webRoot == "${cfg.smind.hm.services.agentic.haystack.package}/share/haystack/web";
assert artifacts.haystackConfig.value.database.jdbcUrl == "jdbc:postgresql://127.0.0.1:15434/haystack";
assert artifacts.haystackConfig.value.database.passwordFile == "/run/secrets/haystack-database";
assert artifacts.haystackConfig.value.retrieval.embedding == null;
assert artifacts.manureConfig.value.embedding == null;
assert lib.all (name: embeddingKinds name embeddingBlocks.${name}) (builtins.attrNames embeddingBlocks);
assert http.lib.ponygirls.agenticServices.haystackAuth.value.cookieSecure == false;
assert builtins.elem "http://services.example.test:8445"
  http.lib.ponygirls.agenticServices.haystackAuth.value.insecureHttpOrigins;
assert !(lib.hasInfix " ssl;" http.lib.ponygirls.agenticServices.proxyConfig.text);
# The legacy binding names no store: PostgreSQL, its configuration without `storage` and `clickhouse`, no warning.
assert cfg.smind.hm.services.agentic.haystack.storage == "postgresql" && cfg.smind.hm.services.agentic.haystack.clickhouse == null;
assert !(artifacts.haystackConfig.value ? storage) && !(artifacts.haystackConfig.value ? clickhouse) && cfg.warnings == [ ];
# On ClickHouse: the selection and the section with the password file's path, nothing of PostgreSQL, every other member as it was.
assert allAssertions onClickhouse && allAssertions bothOnClickhouse && allAssertions bothOnPostgresql && allAssertions externalClickhouse && allAssertions managedClickhouse;
assert haystackValue onClickhouse == builtins.removeAttrs artifacts.haystackConfig.value [ "database" ] // { storage = "clickhouse"; clickhouse = clickhouseSection; };
assert haystackValue bothOnClickhouse == artifacts.haystackConfig.value // { storage = "clickhouse"; clickhouse = clickhouseSection; };
assert haystackValue bothOnPostgresql == artifacts.haystackConfig.value // { storage = "postgresql"; clickhouse = clickhouseSection; };
assert haystackValue externalClickhouse == builtins.removeAttrs artifacts.haystackConfig.value [ "database" ] // { storage = "clickhouse"; clickhouse = externalSection; };
assert haystackValue managedClickhouse == haystackValue onClickhouse && managedClickhouse.systemd.user.services ? ponygirls-clickhouse-database-haystack;
assert haystackUnits managedClickhouse == haystackUnits onClickhouse;
# The migrate unit (check-config, then migrate) waits for the key's readiness unit and for nothing of PostgreSQL; serve requires migrate.
assert (haystackUnits onClickhouse).ivm-haystack-migrate.Unit.After == [ "ivm-services-setup.service" keyUnit ];
assert (haystackUnits onClickhouse).ivm-haystack-migrate.Unit.Requires == [ keyUnit ] && (haystackUnits onClickhouse).ivm-haystack-migrate.Unit.Wants == [ "ivm-services-setup.service" ];
assert lib.hasSuffix " check-config ${onClickhouse.lib.ponygirls.agenticServices.haystackConfig}" (haystackUnits onClickhouse).ivm-haystack-migrate.Service.ExecStartPre;
assert lib.hasSuffix " migrate ${onClickhouse.lib.ponygirls.agenticServices.haystackConfig}" (haystackUnits onClickhouse).ivm-haystack-migrate.Service.ExecStart;
assert (haystackUnits onClickhouse).ivm-haystack.Unit.Requires == [ "ivm-haystack-migrate.service" ];
assert lib.hasSuffix " serve ${onClickhouse.lib.ponygirls.agenticServices.haystackConfig}" (haystackUnits onClickhouse).ivm-haystack.Service.ExecStart;
assert builtins.attrNames (haystackUnits onClickhouse) == [ "ivm-haystack" "ivm-haystack-migrate" ] && onClickhouse.systemd.user.timers == { };
assert !(lib.hasInfix "ponygirls-database-" (builtins.toJSON (haystackUnits onClickhouse))) && !(lib.hasInfix "postgres" (builtins.unsafeDiscardStringContext (builtins.toJSON (haystackValue onClickhouse))));
assert !(lib.hasInfix "backups" onClickhouse.systemd.user.services.ivm-services-setup.Service.ExecStart.text);
# Every other unit of the stack is the unit it was.
assert builtins.removeAttrs onClickhouse.systemd.user.services [ "ivm-haystack" "ivm-haystack-migrate" "ivm-services-setup" ]
  == builtins.removeAttrs units [ "ivm-haystack" "ivm-haystack-migrate" "ivm-haystack-backup" "ivm-services-setup" ];
# No backup of a ClickHouse store, and the store's warning, which names the service's unit under this stack's prefix.
assert onClickhouse.warnings == [ ((import ../lib/service-clickhouse-options.nix { inherit lib; }).backupWarning { context = "smind.hm.services.agentic.haystack"; unit = "ivm-haystack.service"; }) ];
# Both sections: the units wait for the selected store alone; PostgreSQL's dump exists only while PostgreSQL is selected.
assert (haystackUnits bothOnClickhouse).ivm-haystack-migrate.Unit.Requires == [ keyUnit ] && !(haystackUnits bothOnClickhouse ? ivm-haystack-backup) && bothOnClickhouse.systemd.user.timers == { };
assert builtins.attrNames (haystackUnits bothOnPostgresql) == builtins.attrNames (haystackUnits cfg) && (haystackUnits bothOnPostgresql).ivm-haystack-backup == units.ivm-haystack-backup;
assert (haystackUnits bothOnPostgresql).ivm-haystack-migrate.Unit == units.ivm-haystack-migrate.Unit && (haystackUnits bothOnPostgresql).ivm-haystack.Unit == units.ivm-haystack.Unit;
assert (haystackUnits bothOnPostgresql).ivm-haystack-migrate.Unit.Requires == [ "ponygirls-database-haystack.service" ] && bothOnPostgresql.systemd.user.timers == cfg.systemd.user.timers && bothOnPostgresql.warnings == [ ];
# Nothing but the configuration names the password file of the store that is not selected: no unit of Haystack's and
# not the shared setup (and no command of the server that the units run reads it, as haystack-module-config and
# haystack-clickhouse-vm show). A file that does not exist yet keeps nothing from starting.
assert lib.all (config: let named = text: lib.hasInfix (if config == bothOnPostgresql then "/run/secrets/haystack-clickhouse" else "/run/secrets/haystack-database") (builtins.unsafeDiscardStringContext text);
  in !(named (builtins.toJSON (haystackUnits config))) && !(named config.systemd.user.services.ivm-services-setup.Service.ExecStart.text)) [ bothOnPostgresql bothOnClickhouse ];
assert (haystackUnits externalClickhouse).ivm-haystack-migrate.Unit.After == [ "ivm-services-setup.service" ] && (haystackUnits externalClickhouse).ivm-haystack-migrate.Unit.Requires == [ ];
# What the options refuse: ClickHouse selected without its options, PostgreSQL without `database`, a URL the server
# would refuse (whichever store is selected), a password file that is no runtime path.
assert storeRefusal { storage = "clickhouse"; } == [ "smind.hm.services.agentic.haystack: storage = \"clickhouse\" requires the clickhouse options (url, database, user; for a managed server: clickhouse = config.ponygirls.serviceClickhouse.connections.<key>)." ];
assert storeRefusal { database = lib.mkForce null; } == [ "smind.hm.services.agentic.haystack: storage = \"postgresql\" (the default) requires the database options (jdbcUrl, passwordFile)." ];
assert storeRefusal { database = lib.mkForce null; clickhouse = clickhouseConnection; } == storeRefusal { database = lib.mkForce null; };
assert lib.all (url: storeRefusal (clickhouseAlone // { clickhouse = clickhouseConnection // { inherit url; }; }) == [ urlMessage ]) urls.refused;
assert lib.all (url: storeRefusal (clickhouseAlone // { clickhouse = clickhouseConnection // { inherit url; }; }) == [ ]) urls.admitted;
assert storeRefusal { clickhouse = clickhouseConnection // { url = "http://haystack:synthetic-secret@127.0.0.1:18123"; }; } == [ urlMessage ];
assert !(builtins.tryEval (builtins.deepSeq (haystackValue (extend { haystack.clickhouse = clickhouseConnection // { url = "http://haystack:synthetic-secret@127.0.0.1:18123"; }; })) null)).success;
assert lib.all (path: storeRefusal (clickhouseAlone // { clickhouse = clickhouseConnection // { passwordFile = path; }; })
  == [ "smind.hm.services.agentic.haystack: clickhouse.passwordFile must be an absolute runtime path outside the Nix store, never a password." ]) [ "relative/password" "/nix/store/0000-password" "/nix/store" ];
# What the option types refuse: a database the server cannot name in a statement, a user that cannot be a header's
# value, a start wait outside the server's range, a member the server's section does not have.
assert lib.all (member: lib.all (memberRefused member) values.${member}.refused && !(lib.any (memberRefused member) values.${member}.admitted)) [ "database" "user" "startWaitMs" ];
assert lib.all (memberRefused "user") values.user.serverOnly;
assert storeTypeRefused { clickhouse = clickhouseConnection // { jdbcUrl = "jdbc:postgresql://127.0.0.1/haystack"; }; } && storeTypeRefused { clickhouse = clickhouseConnection // { startWaitMs = "30000"; }; };
assert !(storeTypeRefused { clickhouse = clickhouseConnection // { passwordFile = null; readinessUnit = null; }; });
assert !(builtins.tryEval (extend { haystack.storage = "sqlite"; }).smind.hm.services.agentic.haystack.storage).success;
# A disabled Haystack is asked nothing about its store.
assert allAssertions (extend { haystack = { enable = lib.mkForce false; agentTokenFile = lib.mkForce null; storage = "clickhouse"; database = lib.mkForce null; }; });
# The migration between the stores and the way back as units. Without the option no such unit exists, and the server's
# unit has neither a runtime directory nor an assertion: both sections alone render the units they rendered.
assert lib.all (config: everyTransfer (name: !(haystackUnits config ? "ivm-haystack-${name}")) && !((haystackUnits config).ivm-haystack.Unit ? AssertPathExists)
  && !((haystackUnits config).ivm-haystack.Service ? RuntimeDirectory) && !((haystackUnits config).ivm-haystack.Service ? RuntimeDirectoryPreserve)
  && !((haystackUnits config).ivm-haystack.Service ? ExecCondition)) [ cfg onClickhouse bothOnClickhouse bothOnPostgresql externalClickhouse managedClickhouse ];
assert allAssertions migratingOnPostgresql && allAssertions migratingOnClickhouse && allAssertions migratingBounded && allAssertions migratingExternal;
assert builtins.attrNames (haystackUnits migratingOnPostgresql)
  == [ "ivm-haystack" "ivm-haystack-backup" "ivm-haystack-migrate" "ivm-haystack-migrate-store" "ivm-haystack-revert-store" "ivm-haystack-revert-store-target-unreachable" ];
assert builtins.attrNames (haystackUnits migratingOnClickhouse)
  == [ "ivm-haystack" "ivm-haystack-migrate" "ivm-haystack-migrate-store" "ivm-haystack-revert-store" "ivm-haystack-revert-store-target-unreachable" ];
# What each runs: its command on the file the server serves from (which names both password files), with
# --target-unreachable after the file in the one unit that is named for it and in no other; a oneshot without a bound
# of time that does not stay active, its mark a directory of its own.
assert lib.all (config: everyTransfer (name: builtins.removeAttrs (transferOf name config).Service [ "ExecStartPre" ] == { Type = "oneshot";
    ExecStart = "${haystackCommand config} ${transfers.${name}} ${haystackFile config}${transferOptions name}";
    RuntimeDirectory = "ivm-${marks.${name}}"; UMask = "0077"; NoNewPrivileges = true; TimeoutStartSec = "infinity"; }
  # Before the command, the question to the manager about the server's unit and the other two, and the mark's place.
  && lib.hasSuffix "-${name}-while-the-server-is-stopped %t/ivm-${marks.${name}}" (transferOf name config).Service.ExecStartPre)) [ migratingOnPostgresql migratingOnClickhouse migratingExternal ];
assert (migrationOf migratingOnPostgresql).Service.ExecStart == "${haystackCommand cfg} migrate-store ${haystackFile migratingOnPostgresql}"
  && (transferOf "revert-store" migratingOnPostgresql).Service.ExecStart == "${haystackCommand cfg} revert-store ${haystackFile migratingOnPostgresql}"
  && (transferOf "revert-store-target-unreachable" migratingOnPostgresql).Service.ExecStart == "${haystackCommand cfg} revert-store ${haystackFile migratingOnPostgresql} --target-unreachable";
assert haystackFile migratingOnPostgresql == haystackFile bothOnPostgresql && haystackFile migratingOnClickhouse == haystackFile bothOnClickhouse;
assert (haystackValue migratingOnPostgresql).database.passwordFile == "/run/secrets/haystack-database" && (haystackValue migratingOnPostgresql).clickhouse.passwordFile == "/run/secrets/haystack-clickhouse";
# What starts them: nothing. None has an Install section, no unit of the stack names one, and a switch keeps a running one.
assert lib.all (config: everyTransfer (transfer: !(transferOf transfer config ? Install) && (transferOf transfer config).Unit.X-SwitchMethod == "keep-old"
    && lib.all (name: !(lib.hasInfix "ivm-haystack-${transfer}" (builtins.unsafeDiscardStringContext (builtins.toJSON config.systemd.user.services.${name}))))
      (lib.remove "ivm-haystack-${transfer}" (builtins.attrNames config.systemd.user.services)))
  && config.systemd.user.timers == cfg.systemd.user.timers) [ migratingOnPostgresql migratingBounded ];
assert everyTransfer (name: !(transferOf name migratingOnClickhouse ? Install)) && migratingOnClickhouse.systemd.user.timers == { };
# What it is ordered after: the shared setup and both stores' readiness units, which a start brings up (Wants) and
# whose restart does not start a run again (no Requires); the setup alone where the account provisions neither store.
# The unit named for an unreachable target: the setup and PostgreSQL's alone, and nothing of it names the key's unit.
assert lib.all (config: everyTransfer (name: (transferOf name config).Unit.After
      == [ "ivm-services-setup.service" "ponygirls-database-haystack.service" ] ++ lib.optional (name != "revert-store-target-unreachable") keyUnit
    && (transferOf name config).Unit.Wants == (transferOf name config).Unit.After)
  && !(lib.hasInfix keyUnit (builtins.unsafeDiscardStringContext (builtins.toJSON (transferOf "revert-store-target-unreachable" config))))) [ migratingOnPostgresql migratingOnClickhouse migratingBounded ];
assert everyTransfer (name: (transferOf name migratingExternal).Unit.After == [ "ivm-services-setup.service" ] && (transferOf name migratingExternal).Unit.Wants == [ "ivm-services-setup.service" ]);
assert lib.all (config: everyTransfer (name: builtins.attrNames (transferOf name config).Unit == [ "After" "AssertPathExists" "Description" "Wants" "X-SwitchMethod" ]))
  [ migratingOnPostgresql migratingOnClickhouse migratingBounded migratingExternal ];
# Never beside the server, nor beside each other: each of the four units has a runtime directory of its own. Each of
# the three asserts that the server's and the three's are absent (its own among them: only a run by hand makes that
# while the unit is down); the server's unit asserts that the three's are absent; no Conflicts.
assert lib.all (config: everyTransfer (name: (transferOf name config).Unit.AssertPathExists == [ "!%t/ivm-haystack-serving" ] ++ absentUnder "ivm")
  && (haystackUnits config).ivm-haystack.Unit == (haystackUnits bothOnPostgresql).ivm-haystack.Unit // { AssertPathExists = absentUnder "ivm"; }
  # The server's mark outlives its automatic restarts, and its own condition, which tests the three marks, is tested
  # at each of them.
  && (haystackUnits config).ivm-haystack.Service == (haystackUnits bothOnPostgresql).ivm-haystack.Service // { RuntimeDirectory = "ivm-haystack-serving";
    RuntimeDirectoryPreserve = "restart"; ExecCondition = noMarkUnder "ivm"; }
  && (haystackUnits config).ivm-haystack.Install == units.ivm-haystack.Install) [ migratingOnPostgresql ];
assert (haystackUnits migratingOnClickhouse).ivm-haystack.Unit.AssertPathExists == absentUnder "ivm" && (haystackUnits migratingOnClickhouse).ivm-haystack.Service.RuntimeDirectory == "ivm-haystack-serving";
assert noMarkUnder "ivm" == "${pkgs.coreutils}/bin/test ! -e %t/ivm-haystack-migrating -a ! -e %t/ivm-haystack-reverting -a ! -e %t/ivm-haystack-reverting-target-unreachable";
# Every other unit of the stack is the unit it is without the option.
assert builtins.removeAttrs migratingOnPostgresql.systemd.user.services ([ "ivm-haystack" ] ++ map (name: "ivm-haystack-${name}") transferNames) == builtins.removeAttrs bothOnPostgresql.systemd.user.services [ "ivm-haystack" ];
assert builtins.removeAttrs migratingOnClickhouse.systemd.user.services ([ "ivm-haystack" ] ++ map (name: "ivm-haystack-${name}") transferNames) == builtins.removeAttrs bothOnClickhouse.systemd.user.services [ "ivm-haystack" ];
# Under another prefix the units and the runtime directories follow it.
assert (let custom = extend { unitPrefix = lib.mkForce "custom"; haystack = stores.settings.postgresqlWithClickhouse // { migrateStore.enable = true; }; };
  in lib.all (name: custom.systemd.user.services."custom-haystack-${name}".Unit.AssertPathExists == [ "!%t/custom-haystack-serving" ] ++ absentUnder "custom"
      && custom.systemd.user.services."custom-haystack-${name}".Service.RuntimeDirectory == "custom-${marks.${name}}"
      && lib.hasSuffix " %t/custom-${marks.${name}}" custom.systemd.user.services."custom-haystack-${name}".Service.ExecStartPre) transferNames
    && custom.systemd.user.services.custom-haystack.Unit.AssertPathExists == absentUnder "custom"
    && custom.systemd.user.services.custom-haystack.Service.ExecCondition == noMarkUnder "custom"
    && custom.systemd.user.services.custom-haystack.Service.RuntimeDirectory == "custom-haystack-serving"
    && lib.hasInfix "custom-haystack.service" custom.systemd.user.services.custom-haystack-migrate-store.Unit.Description);
# The heap bound: no argument without the option; with it `-Xmx<n>m` before serve, before migrate-store and before
# revert-store, and not before check-config and migrate; the configuration file does not hold it.
assert lib.all (config: (haystackUnits config).ivm-haystack.Service.ExecStart == "${haystackCommand config} serve ${haystackFile config}")
  [ cfg onClickhouse bothOnClickhouse bothOnPostgresql externalClickhouse migratingOnPostgresql migratingOnClickhouse ];
assert (haystackUnits boundedHaystack).ivm-haystack.Service == units.ivm-haystack.Service // { ExecStart = "${haystackCommand cfg} -Xmx256m serve ${haystackFile cfg}"; };
assert haystackFile boundedHaystack == haystackFile cfg && builtins.removeAttrs boundedHaystack.systemd.user.services [ "ivm-haystack" ] == builtins.removeAttrs units [ "ivm-haystack" ];
assert (haystackUnits migratingBounded).ivm-haystack.Service.ExecStart == "${haystackCommand cfg} -Xmx256m serve ${haystackFile migratingBounded}"
  && everyTransfer (name: (transferOf name migratingBounded).Service.ExecStart == "${haystackCommand cfg} -Xmx256m ${transfers.${name}} ${haystackFile migratingBounded}${transferOptions name}")
  && (haystackUnits migratingBounded).ivm-haystack-migrate == (haystackUnits bothOnPostgresql).ivm-haystack-migrate && haystackFile migratingBounded == haystackFile bothOnPostgresql;
assert lib.all heapRefused (heapValues.refused ++ [ "256m" 256.5 ]) && !(lib.any heapRefused (heapValues.admitted ++ [ null ]));
# What the options refuse of the migration: the unit asked for without both sections.
assert storeRefusal { migrateStore.enable = true; } == [ bothSectionsMessage ] && storeRefusal (clickhouseAlone // { migrateStore.enable = true; }) == [ bothSectionsMessage ];
assert storeRefusal { database = lib.mkForce null; migrateStore.enable = true; } == storeRefusal { database = lib.mkForce null; } ++ [ bothSectionsMessage ];
# A `clickhouse` section that names the managed key of another service: the key that service's own store section
# names (the legacy binding's Manure names ponygirls-database-manure.service). Not the key of a service that is not
# enabled, and not a server the account does not provision.
assert storeRefusal { clickhouse = keyed "manure"; } == [ (otherKeyMessage "manure" "manure") ];
assert storeRefusal (clickhouseAlone // { clickhouse = keyed "manure"; }) == [ (otherKeyMessage "manure" "manure") ];
assert storeRefusal { clickhouse = keyed "manure"; migrateStore.enable = true; } == [ (otherKeyMessage "manure" "manure") ];
assert failedMessages (extend { haystack.clickhouse = keyed "blabber"; blabber = { enable = true; package = pkgs.hello;
  database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/blabber"; passwordFile = "/run/secrets/blabber-database"; readinessUnit = "ponygirls-database-blabber.service"; }; }; }) == [ (otherKeyMessage "blabber" "blabber") ];
assert besideChronicle "ponygirls-database-chronicle.service" { clickhouse = keyed "chronicle"; } == [ (otherKeyMessage "chronicle" "chronicle") ];
assert besideChronicle "ponygirls-database-chronicle.service" { clickhouse = keyed "haystack"; } == [ ] && besideChronicle null { clickhouse = keyed "chronicle"; } == [ ];
assert storeRefusal { clickhouse = keyed "blabber"; } == [ ] && storeRefusal { clickhouse = keyed "haystack"; migrateStore.enable = true; } == [ ];
assert failedMessages (extend { haystack.clickhouse = keyed "manure"; manure = { enable = lib.mkForce false; agentTokenFile = lib.mkForce null; }; }) == [ ];
assert storeRefusal { clickhouse = clickhouseConnection // { readinessUnit = null; }; } == [ ];
assert allAssertions moved;
assert moved.systemd.user.services ? custom-crawl4ai;
assert !(moved.systemd.user.services ? ivm-crawl4ai);
assert
  moved.systemd.user.services.custom-services-setup.Unit.Wants == [ "custom-secret-setup.service" ];
assert lib.hasInfix "listen 100.64.0.2:9444 ssl;"
  moved.lib.ponygirls.agenticServices.proxyConfig.text;
assert lib.hasInfix "proxy_pass http://127.0.0.1:21235;"
  moved.lib.ponygirls.agenticServices.proxyConfig.text;
assert lib.hasInfix "proxy_pass http://127.0.0.1:57328;"
  moved.lib.ponygirls.agenticServices.proxyConfig.text;
assert lib.hasInfix "proxy_pass http://127.0.0.1:57329;"
  moved.lib.ponygirls.agenticServices.proxyConfig.text;
assert lib.hasInfix "proxy_pass http://127.0.0.1:9888;"
  moved.lib.ponygirls.agenticServices.proxyConfig.text;
assert lib.hasInfix "zone=extra_login:1m" moved.lib.ponygirls.agenticServices.proxyConfig.text;
assert lib.hasInfix "listen 127.0.0.1:9448;" moved.lib.ponygirls.agenticServices.proxyConfig.text;
assert lib.hasInfix "root /srv/private-static;"
  moved.lib.ponygirls.agenticServices.proxyConfig.text;
assert lib.hasInfix "REDIS_PORT=26379"
  moved.systemd.user.services.custom-crawl4ai.Service.ExecStart.text;
assert lib.hasInfix "/srv/private-agent-state/credentials"
  moved.systemd.user.services.custom-services-setup.Service.ExecStart.text;
assert customSearx.lib.ponygirls.agenticServices.searxSettings.value.use_default_settings;
assert
  customSearx.lib.ponygirls.agenticServices.searxSettings.value.search.formats == [
    "html"
    "json"
  ];
assert
  customSearx.lib.ponygirls.agenticServices.searxSettings.value.server == {
    bind_address = "127.0.0.1";
    port = 8888;
    secret_key = "__AGENTIC_SERVICES_SEARX_SECRET__";
    limiter = false;
    image_proxy = false;
    method = "GET";
  };
assert !(lib.hasInfix ":8447" noStatic.lib.ponygirls.agenticServices.proxyConfig.text);
assert
  !(lib.hasInfix "static.htpasswd" noStatic.systemd.user.services.ivm-services-setup.Service.ExecStart.text);
assert allAssertions defaultTarget && allAssertions oldestTarget;
assert defaultTarget.smind.hm.services.agentic.nativeCpuTarget == { march = "x86-64-v3"; features = [ "SHA" ]; };
assert lib.all (name: (nativeOf defaultTarget name).cpuTarget == { march = "x86-64-v3"; features = [ "SHA" ]; }
  && cpuFlagsOf (nativeOf defaultTarget name) == [ "'-march=x86-64-v3'" "'-H:CPUFeatures=SHA'" ]
  && defaultTarget.smind.hm.services.agentic.${name}.package.outPath == (packagingDefault name).outPath) [ "haystack" "manure" ];
assert lib.all (name: (nativeOf oldestTarget name).cpuTarget == { march = "compatibility"; features = [ ]; }
  && cpuFlagsOf (nativeOf oldestTarget name) == [ "'-march=compatibility'" ]) [ "haystack" "manure" ];
# Packages that record no target (the legacy binding's): admitted at the default value, also when it is set explicitly.
assert allAssertions (extend { nativeCpuTarget = packagedTarget; });
assert failedMessages (extend { nativeCpuTarget = oldest; }) == [ (noTarget "haystack" oldest) (noTarget "manure" oldest) ];
assert (extend aesAtDefaultPriority).smind.hm.services.agentic.nativeCpuTarget == withAes;
assert failedMessages (extend aesAtDefaultPriority) == [ (noTarget "haystack" withAes) (noTarget "manure" withAes) ];
# Packages of the packaging: admitted when they record exactly the option's value.
assert allAssertions (builtPackages [ { smind.hm.services.agentic = { nativeCpuTarget = oldest; manure.package = overridden "manure" oldest; }; } ]);
assert allAssertions (builtPackages [ { smind.hm.services.agentic.manure.package = packagingDefault "manure"; } ]);
assert allAssertions (builtPackages [ { smind.hm.services.agentic = aesAtDefaultPriority; } ]);
assert failedMessages (builtPackages [ { smind.hm.services.agentic.manure.package = overridden "manure" oldest; } ]) == [ (otherTarget "manure" oldest packagedTarget) ];
assert failedMessages (builtPackages [ { smind.hm.services.agentic = { nativeCpuTarget = oldest; haystack.package = packagingDefault "haystack"; }; } ]) == [ (otherTarget "haystack" packagedTarget oldest) ];
assert failedMessages (builtPackages [ { smind.hm.services.agentic = aesAtDefaultPriority // { manure.package = packagingDefault "manure"; }; } ]) == [ (otherTarget "manure" packagedTarget withAes) ];
# A disabled service's package is not run.
assert allAssertions (builtPackages [ { smind.hm.services.agentic = { nativeCpuTarget = { march = "x86-64-v2"; features = [ ]; }; blabber.package = pkgs.hello; }; } ]);
assert lib.all (target: !(builtins.tryEval (lib.deepSeq (targetOf target) null)).success) [
  { march = "native"; features = [ ]; }
  { march = "x86-64-v3"; features = [ "SHA-NI" ]; }
  { features = [ "SHA" ]; }
];
assert targetOf { march = "x86-64-v4"; } == { march = "x86-64-v4"; features = [ ]; };
assert fails { stateDirectory = lib.mkForce "relative"; };
assert fails { stateDirectory = lib.mkForce "/nix/store/state"; };
assert fails { crawl4ai.tokenFile = lib.mkForce "/nix/store/token"; };
assert fails { haystack.agentTokenFile = lib.mkForce "relative"; };
assert fails { manure.agentTokenFile = lib.mkForce null; };
assert fails { tls.keyFile = lib.mkForce null; };
assert fails { static.publishTokenFile = lib.mkForce "/nix/store/token"; };
assert fails { crawl4ai.listenAddress = "0.0.0.0"; };
assert fails { haystack.listenAddress = "0.0.0.0"; };
assert fails { manure.listenAddress = "0.0.0.0"; };
assert fails { searxng.listenAddress = "0.0.0.0"; };
pkgs.runCommandLocal "agentic-services-hm-eval"
  {
    nativeBuildInputs = [ pkgs.python3 ];
    # Haystack's configuration for each store selection, as the files the units name.
    haystackRenderings = builtins.toJSON (lib.mapAttrs (_: config: config.lib.ponygirls.agenticServices.haystackConfig) onStore);
    haystackExpected = builtins.toJSON {
      passwordFile = clickhouseConnection.passwordFile;
      databasePasswordFile = "/run/secrets/haystack-database";
      clickhouse = builtins.removeAttrs clickhouseSection [ "passwordFile" ];
      external = externalSection;
    };
    haystackAuth = artifacts.haystackAuth;
    manureConfig = artifacts.manureConfig;
    anchoredConfig = bindingArtifact "inode-anchored";
    unsafeConfig = bindingArtifact "unsafe-off";
    strictConfig = bindingArtifact "strict";
  }
  ''
    python3 - "$haystackAuth" "$manureConfig" <<'PYTEST'
    import json, pathlib, sys
    haystack, manure = (json.loads(pathlib.Path(path).read_text())["users"] for path in sys.argv[1:])
    for user in haystack:
        assert user["displayName"] == user["id"]
    for service, users in (("haystack", haystack), ("manure", manure)):
        for user in users:
            assert user["enabled"] is True
            if user["id"] == "operator":
                assert user["admin"] is True
                assert user["login"] == "operator"
                assert user["passwordHashFile"] == f"/home/alice/.local/state/ivm-services/credentials/{service}-operator.pbkdf2"
            else:
                assert "login" not in user and "passwordHashFile" not in user and "admin" not in user
    PYTEST
    python3 ${./haystack-store-renderings-test.py} "$haystackRenderings" "$haystackExpected"
    python3 - "$strictConfig" "$anchoredConfig" "$unsafeConfig" <<'PYTEST'
    import json, pathlib, sys
    for path, mode in zip(sys.argv[1:], ["strict", "inode-anchored", "unsafe-off"]):
        config = json.loads(pathlib.Path(path).read_text())
        if mode == "strict":
            assert "root_binding" not in config
        else:
            assert config["root_binding"] == {"mode": mode}
    PYTEST
    touch "$out"
  ''
