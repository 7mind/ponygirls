# Haystack's NixOS module with `storage = "clickhouse"`, beside the PostgreSQL rendering of haystack-nixos-eval (the
# flake's check, which evaluates this file): what the units and the configuration become, and what the options refuse.
# Pure evaluation; the configurations' JSON is read by haystack-store-renderings-test.py in the check's build. No
# systemd and no server: those are haystack-module-config (the native check-config) and haystack-clickhouse-vm.
{ pkgs, nixpkgs, haystackModule }:
let
  inherit (pkgs) lib;
  store = import ../lib/service-clickhouse-options.nix { inherit lib; };
  system = pkgs.stdenv.hostPlatform.system;
  users = {
    operator = { type = "human"; tokens.browser.tokenHashFile = "/run/secrets/human-sha"; };
    w-agent = { type = "agent"; tokens.default.tokenHashFile = "/run/secrets/agent-sha"; };
  };
  postgresql = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/haystack"; passwordFile = "/run/secrets/haystack-database"; readinessUnit = "ponygirls-database-haystack.service"; };
  keyUnit = "ponygirls-clickhouse-database-haystack.service";
  # A host: the module, the managed provider with Haystack's key, and Haystack wired to the key's connection.
  host = settings: (nixpkgs.lib.nixosSystem {
    inherit system;
    modules = [ haystackModule ({ config, ... }: {
      system.stateVersion = "26.11";
      ponygirls.serviceClickhouse = { enable = true; databases.haystack.passwordFile = "/run/secrets/haystack-clickhouse"; };
      smind.services.haystack = {
        enable = true;
        package = pkgs.hello;
        inherit users;
        storage = lib.mkDefault "clickhouse";
        clickhouse = lib.mkDefault config.ponygirls.serviceClickhouse.connections.haystack;
      };
    }) { smind.services.haystack = settings; } ];
  }).config;
  onClickhouse = host { };
  # Both sections in one file, for the migration: each store selected in turn.
  withDatabase = host { database = postgresql; };
  onPostgresql = host { storage = "postgresql"; database = postgresql; };
  # PostgreSQL alone, as before the options existed.
  alone = host { storage = "postgresql"; database = postgresql; clickhouse = null; };
  # A server this host does not provision: no readiness unit, a user without a password, a start wait.
  external = host { clickhouse = { url = "https://clickhouse.example.net:8443"; database = "Haystack_1"; user = "haystack reader"; startWaitMs = 30000; }; };
  # Everything a deployment can declare, on both sections: a person with a password, imperative accounts with their
  # key, an embedding endpoint, an indexing flag. For the native check-config (haystack-module-config).
  everything = host {
    database = postgresql;
    publicUrl = "https://memory.example.net";
    users.alice = { type = "human"; displayName = "Alice"; login = "alice"; passwordHashFile = "/run/secrets/alice-pbkdf2"; admin = true; tokens.laptop.tokenHashFile = "/run/secrets/alice-sha256"; };
    accounts = { enable = true; keyFile = "/run/secrets/accounts-key"; signup.enable = true; enrollment.enable = true; };
    retrieval.embedding = declaredEmbedding;
    indexing.allowOptIn = true;
  };
  # The embedding endpoint by who states the identity of what it serves: the configuration (declared, the seven
  # members of the embedding space) or the embedding service (reported, `manifestUrl` in their place).
  embeddingTransport = { operationUrl = "http://127.0.0.1:8081/v1/embeddings"; credentialFile = "/run/secrets/embedding-key"; deadlineMs = 30000; maxResponseBytes = 1048576; maxBatch = 16; maxInputBytes = 16384; maxRequestBytes = 1048576; };
  embeddingSpace = { model = "fixture-embedding"; revision = "fixture-v1"; dimensions = 384; sendDimensions = false; documentPrefix = "passage: "; queryPrefix = "query: "; normalization = "cosine"; };
  declaredEmbedding = embeddingTransport // embeddingSpace;
  reportedEmbedding = embeddingTransport // { manifestUrl = "http://127.0.0.1:8081/v1/embeddings/manifest"; };
  reported = host { database = postgresql; retrieval.embedding = reportedEmbedding; };
  embeddingRule = "smind.services.haystack: retrieval.embedding states either manifestUrl (the embedding service reports its identity) or all of model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix and normalization (the configuration declares it), never both and never neither.";
  withEmbedding = embedding: stubbed { database = postgresql; retrieval.embedding = embedding; };
  # The migration between the stores as a unit (migrateStore.enable), each store selected in turn, with and without a
  # heap bound, and on servers this host does not provision.
  migratingOnPostgresql = host { storage = "postgresql"; database = postgresql; migrateStore.enable = true; };
  migratingOnClickhouse = host { database = postgresql; migrateStore.enable = true; };
  migratingBounded = host { storage = "postgresql"; database = postgresql; migrateStore.enable = true; maxHeapMb = 256; };
  migratingExternal = host {
    storage = "postgresql";
    database = { jdbcUrl = "jdbc:postgresql://db.example.net:5432/haystack"; passwordFile = "/run/secrets/haystack-database"; };
    clickhouse = { url = "https://clickhouse.example.net:8443"; database = "Haystack_1"; user = "haystack reader"; };
    migrateStore.enable = true;
  };
  bounded = host { storage = "postgresql"; database = postgresql; maxHeapMb = 256; };
  migration = config: (units config).haystack-migrate-store;
  # The units of the migration and of the way back (migrate-store; revert-store, plain and with --target-unreachable),
  # by what follows the service's name in theirs, with what stands after the file on their command lines.
  transfers = { migrate-store = "migrate-store"; revert-store = "revert-store"; revert-store-target-unreachable = "revert-store"; };
  transferOptions = name: lib.optionalString (name == "revert-store-target-unreachable") " --target-unreachable";
  transferNames = builtins.attrNames transfers;
  # Each unit's mark, a runtime directory of its own; the server's unit tests the three.
  marks = { migrate-store = "haystack-migrating"; revert-store = "haystack-reverting"; revert-store-target-unreachable = "haystack-reverting-target-unreachable"; };
  absent = map (mark: "!/run/${mark}") (builtins.attrValues marks);
  noMark = "${pkgs.coreutils}/bin/test ! -e /run/haystack-migrating -a ! -e /run/haystack-reverting -a ! -e /run/haystack-reverting-target-unreachable";
  transferOf = name: config: (units config)."haystack-${name}";
  everyTransfer = holds: lib.all holds transferNames;
  migrating = [ migratingOnPostgresql migratingOnClickhouse migratingBounded migratingExternal ];
  package = "${pkgs.hello}/bin/haystack-server";
  # Every unit and target of a host that names one of those units in a dependency that would start it.
  starters = config: lib.concatMap (transfer: let named = "haystack-${transfer}.service"; in lib.filter (name: let unit = config.systemd.units.${name}.text; in name != named && lib.any (line:
    lib.any (key: lib.hasPrefix "${key}=" line) [ "Wants" "Requires" "Requisite" "BindsTo" "Upholds" "OnFailure" "OnSuccess" ] && lib.hasInfix named line) (lib.splitString "\n" unit))
    (builtins.attrNames config.systemd.units)) transferNames;
  units = config: config.systemd.services;
  # A unit's file, and its lines without the ones named.
  text = config: name: config.systemd.units.${name}.text;
  without = lines: config: name: lib.filter (line: !(builtins.elem line lines)) (lib.splitString "\n" (text config name));
  credentials = config: (units config).haystack.serviceConfig.LoadCredential;
  rendered = config: lib.last (lib.splitString " " (units config).haystack.serviceConfig.ExecStart);
  named = prefix: config: lib.filter (lib.hasPrefix prefix) (credentials config);

  # Refusals: the module under evalModules with the few NixOS options it sets (a whole system carries assertions of
  # its own), read through the messages of its failed assertions.
  stubbed = settings: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ haystackModule ({ lib, ... }: {
      options = {
        assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        warnings = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; };
        services = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        systemd = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        networking = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        users = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
      };
      config.smind.services.haystack = { enable = true; package = pkgs.hello; inherit users; } // settings;
    }) ];
  }).config;
  failures = config: map (a: a.message) (lib.filter (a: !a.assertion) config.assertions);
  # The module beside the store sections of the other services' modules, as a host that has them declares them.
  beside = others: settings: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ haystackModule ({ lib, ... }: {
      options = {
        assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        warnings = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; };
        services = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        systemd = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        networking = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        users = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        smind.services.manure = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        smind.services.chronicle = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
      };
      config.smind.services = others // { haystack = { enable = true; package = pkgs.hello; inherit users; database = postgresql; } // settings; };
    }) ];
  }).config;
  keyed = key: connection // { readinessUnit = "ponygirls-clickhouse-database-${key}.service"; };
  manureOn = unit: { manure = { enable = true; database.readinessUnit = unit; }; };
  bothSectionsMessage = "smind.services.haystack: migrateStore.enable requires both stores' options, database (the PostgreSQL store that is carried) and clickhouse (the ClickHouse database that takes it): migrate-store reads both sections of the configuration.";
  otherKeyMessage = key: owners: "smind.services.haystack: clickhouse.readinessUnit names the managed ClickHouse key \"${key}\", the key of ${owners} (whose store section names the same key): a key is one service's under both providers, and this service, and its migrate-store, would be given a database provisioned for another. Give it a key of its own (ponygirls.serviceClickhouse.databases.<key>).";
  connection = { url = "http://127.0.0.1:18123"; database = "haystack"; user = "haystack"; passwordFile = "/run/secrets/haystack-clickhouse"; readinessUnit = keyUnit; };
  selecting = change: stubbed { storage = "clickhouse"; clickhouse = connection // change; };
  refused = needle: config: lib.any (lib.hasInfix needle) (failures config);
  typeRefused = value: !(builtins.tryEval (builtins.deepSeq value value)).success;
  section = config: config.smind.services.haystack.clickhouse;
  # The server's rule for the URL (haystack.Config with Endpoint.validate); haystack-module-config gives the same
  # table to the native check-config.
  values = import ./haystack-clickhouse-values.nix;
  heapValues = import ./haystack-heap-values.nix;
  urls = values.url;
  memberRefused = member: value: typeRefused (section (selecting { ${member} = value; }));
  selections = { postgresql = alone; clickhouse = onClickhouse; clickhouseWithDatabase = withDatabase; postgresqlWithClickhouse = onPostgresql; inherit external; };
  cases = {
    # The units wait for the key's readiness unit and for nothing of PostgreSQL; set-up and serve load the same credentials.
    readiness = (units onClickhouse).haystack-setup.after == [ keyUnit ] && (units onClickhouse).haystack-setup.requires == [ keyUnit ]
      && (units onClickhouse).haystack.requires == [ "haystack-setup.service" ] && (units onClickhouse).haystack.after == [ "network.target" "haystack-setup.service" ];
    check-config-before-migrate = lib.hasSuffix " check-config ${rendered onClickhouse}" (units onClickhouse).haystack-setup.serviceConfig.ExecStartPre
      && lib.hasSuffix " migrate ${rendered onClickhouse}" (units onClickhouse).haystack-setup.serviceConfig.ExecStart;
    shared-credentials = (units onClickhouse).haystack-setup.serviceConfig.LoadCredential == credentials onClickhouse;
    password-credential = named "clickhouse-password:" onClickhouse == [ "clickhouse-password:/run/secrets/haystack-clickhouse" ] && named "database-password:" onClickhouse == [ ];
    nothing-of-postgresql = !onClickhouse.services.postgresql.enable
      && lib.all (name: !(lib.hasInfix "postgres" name) && !(lib.hasPrefix "ponygirls-database-" name)) (builtins.attrNames (units onClickhouse))
      && !(lib.any (lib.hasInfix "ponygirls-database-") ((units onClickhouse).haystack-setup.after ++ (units onClickhouse).haystack.after));
    # No backup of a ClickHouse store: neither the unit nor its timer, and the shared warning, which names the
    # service's unit as the one to start after a cold copy (the server's alone brings it not back).
    no-backup = !(units onClickhouse ? haystack-backup) && !(onClickhouse.systemd.timers ? haystack-backup) && onClickhouse.smind.services.haystack.backup.enable;
    backup-warning = lib.elem (store.backupWarning { context = "smind.services.haystack"; unit = "haystack.service"; }) onClickhouse.warnings;
    # A whole system carries assertions of its own that a host without a boot loader fails: the module's and the
    # provider's are the ones read here.
    valid = lib.all (config: lib.filter (message: lib.hasPrefix "smind.services.haystack" message || lib.hasInfix "ClickHouse" message) (failures config) == [ ])
      [ onClickhouse withDatabase onPostgresql alone external everything reported ];
    # An embedding endpoint states its identity in exactly one way: every member of the space, or `manifestUrl`
    # alone. Both at once, neither, and a space with a member missing are refused with the rule, which names the
    # options; no endpoint and either kind are accepted. (What each kind renders: haystack-nixos-eval's build.)
    embedding-one-kind = failures (withEmbedding null) == [ ] && failures (withEmbedding declaredEmbedding) == [ ] && failures (withEmbedding reportedEmbedding) == [ ]
      && failures (withEmbedding (declaredEmbedding // { inherit (reportedEmbedding) manifestUrl; })) == [ embeddingRule ]
      && failures (withEmbedding embeddingTransport) == [ embeddingRule ]
      && lib.all (member: failures (withEmbedding (reportedEmbedding // { ${member} = embeddingSpace.${member}; })) == [ embeddingRule ]
        && failures (withEmbedding (builtins.removeAttrs declaredEmbedding [ member ])) == [ embeddingRule ]) (builtins.attrNames embeddingSpace);
    # The unit loads the endpoint's key for either kind.
    embedding-credential = named "embedding-key:" reported == [ "embedding-key:/run/secrets/embedding-key" ] && named "embedding-key:" reported == named "embedding-key:" everything;
    # The provider beside it is the provider alone: Haystack's module adds nothing to its units.
    provider-units = (units onClickhouse) ? ponygirls-clickhouse && (units onClickhouse).${lib.removeSuffix ".service" keyUnit}.requires == [ "ponygirls-clickhouse.service" ];
    # Both sections, ClickHouse selected: PostgreSQL's section is rendered, and the units that set up and serve
    # neither load its password nor wait for it (a file that a provider has yet to create cannot keep them from
    # starting); no dump is made of a store that is not selected.
    both-on-clickhouse = named "database-password:" withDatabase == [ ]
      && named "clickhouse-password:" withDatabase == [ "clickhouse-password:/run/secrets/haystack-clickhouse" ]
      && credentials withDatabase == credentials onClickhouse && (units withDatabase).haystack-setup.serviceConfig.LoadCredential == credentials withDatabase
      && (units withDatabase).haystack-setup.after == [ keyUnit ] && (units withDatabase).haystack-setup.requires == [ keyUnit ]
      && !(units withDatabase ? haystack-backup);
    # Both sections, PostgreSQL selected: the units wait for PostgreSQL's unit alone and load its password alone,
    # the dump exists, no warning.
    both-on-postgresql = named "clickhouse-password:" onPostgresql == [ ]
      && named "database-password:" onPostgresql == [ "database-password:/run/secrets/haystack-database" ]
      && credentials onPostgresql == credentials alone && (units onPostgresql).haystack-setup.serviceConfig.LoadCredential == credentials onPostgresql
      && (units onPostgresql).haystack-setup.after == [ postgresql.readinessUnit ] && (units onPostgresql).haystack-setup.requires == [ postgresql.readinessUnit ]
      && (units onPostgresql) ? haystack-backup && onPostgresql.systemd.timers ? haystack-backup
      && !(lib.any (lib.hasPrefix "smind.services.haystack") onPostgresql.warnings);
    # PostgreSQL alone beside an enabled provider: the units and the configuration of a host without the options.
    postgresql-alone = named "clickhouse-password:" alone == [ ] && (units alone).haystack-setup.after == [ postgresql.readinessUnit ] && (units alone) ? haystack-backup
      && !(lib.any (lib.hasPrefix "smind.services.haystack") alone.warnings);
    # An external server: nothing to wait for, no credential for a user without a password.
    external-server = (units external).haystack-setup.after == [ ] && (units external).haystack-setup.requires == [ ] && named "clickhouse-password:" external == [ ];

    # What the options refuse. ClickHouse selected without its options, and PostgreSQL without `database`.
    refuses-clickhouse-without-options = failures (stubbed { storage = "clickhouse"; })
      == [ "smind.services.haystack: storage = \"clickhouse\" requires the clickhouse options (url, database, user; for a managed server: clickhouse = config.ponygirls.serviceClickhouse.connections.<key>)." ];
    refuses-postgresql-without-database = failures (stubbed { })
      == [ "smind.services.haystack: storage = \"postgresql\" (the default) requires the database options (jdbcUrl, passwordFile)." ]
      && failures (stubbed { clickhouse = connection; }) == failures (stubbed { });
    accepts = failures (selecting { }) == [ ] && failures (stubbed { database = postgresql; }) == [ ] && failures (stubbed { database = postgresql; clickhouse = connection; }) == [ ];
    # A URL the server would refuse, whichever store is selected (a section that is given is validated).
    refuses-urls = lib.all (url: failures (selecting { inherit url; }) == [ (lib.head (failures (selecting { url = "ftp://host"; }))) ]) urls.refused
      && refused "clickhouse.url must be http://HOST[:PORT] or https://HOST[:PORT]" (selecting { url = "ftp://host"; })
      && refused "never from the URL" (stubbed { database = postgresql; clickhouse = connection // { url = "http://haystack:synthetic-secret@127.0.0.1:18123"; }; });
    accepts-urls = lib.all (url: failures (selecting { inherit url; }) == [ ]) urls.admitted;
    # A message names the option, never the value: a URL with a password does not reach the evaluation's output, and
    # nothing renders it into the store.
    url-not-quoted = !(lib.any (lib.hasInfix "synthetic-secret") (failures (selecting { url = "http://haystack:synthetic-secret@127.0.0.1:18123"; })))
      && typeRefused (rendered (host { clickhouse = connection // { url = "http://haystack:synthetic-secret@127.0.0.1:18123"; }; }));
    refuses-password-paths = lib.all (path: failures (selecting { passwordFile = path; })
      == [ "smind.services.haystack: clickhouse.passwordFile must be an absolute runtime path outside the Nix store, never a password." ]) [ "relative/password" "/nix/store/0000-password" "/nix/store" "synthetic-password" ];
    # What the option types refuse: a database the server cannot name in a statement, a user that cannot be a header's
    # value, a start wait outside the server's range, a member the server's section does not have, an unknown store.
    refuses-types = lib.all (member: lib.all (memberRefused member) values.${member}.refused) [ "database" "user" "startWaitMs" ]
      # Stricter than the server: a user with a character of U+00A0 to U+00FF.
      && lib.all (memberRefused "user") values.user.serverOnly
      && lib.all (change: typeRefused (section (selecting change))) [ { startWaitMs = "30000"; } { jdbcUrl = "jdbc:postgresql://127.0.0.1/haystack"; } { password = "synthetic-secret"; } ]
      && typeRefused (stubbed { storage = "sqlite"; }).smind.services.haystack.storage
      && typeRefused (section (stubbed { clickhouse = { url = "http://127.0.0.1:18123"; database = "haystack"; }; }));
    # The units of the migration and of the way back exist only where they are asked for, and without the option the
    # server's unit has neither a runtime directory nor an assertion: both sections alone render the units they rendered.
    migration-unit-only-when-asked-for = lib.all (config: everyTransfer (name: !(units config ? "haystack-${name}")) && !((units config).haystack.serviceConfig ? RuntimeDirectory)
        && !((units config).haystack.serviceConfig ? RuntimeDirectoryPreserve) && !((units config).haystack.serviceConfig ? ExecCondition)
        && !((units config).haystack.unitConfig ? AssertPathExists) && starters config == [ ]) [ onClickhouse withDatabase onPostgresql alone external everything ]
      && lib.all (config: everyTransfer (name: units config ? "haystack-${name}")) migrating;
    # What it runs: migrate-store on the file the server serves from, as the service's user, a oneshot without a bound
    # of time that does not stay active.
    migration-unit-command = (migration migratingOnPostgresql).serviceConfig.ExecStart == "${package} migrate-store ${rendered migratingOnPostgresql}"
      && (units migratingOnPostgresql).haystack.serviceConfig.ExecStart == "${package} serve ${rendered migratingOnPostgresql}"
      && rendered migratingOnPostgresql == rendered onPostgresql
      && (let service = (migration migratingOnPostgresql).serviceConfig; in service.Type == "oneshot" && service.User == "haystack" && service.DynamicUser
        && service.TimeoutStartSec == "infinity" && !(service ? RemainAfterExit) && !(service ? Restart)
        # Before the command, the question to the manager about the server's unit and the other two, and the mark's place.
        && lib.hasSuffix "-migrate-store-while-the-server-is-stopped /run/haystack-migrating" service.ExecStartPre
        && service.User == (units migratingOnPostgresql).haystack.serviceConfig.User);
    # The way back: revert-store on the same file, with --target-unreachable after the file in the one unit that is
    # named for it and in no other; otherwise each is the migration's unit, command for command and line for line.
    revert-units-command = (transferOf "revert-store" migratingOnPostgresql).serviceConfig.ExecStart == "${package} revert-store ${rendered migratingOnPostgresql}"
      && (transferOf "revert-store-target-unreachable" migratingOnPostgresql).serviceConfig.ExecStart == "${package} revert-store ${rendered migratingOnPostgresql} --target-unreachable"
      && lib.all ({ config, heap ? "" }: everyTransfer (name: let unit = transferOf name config; in
          unit.serviceConfig.ExecStart == "${package}${heap} ${transfers.${name}} ${rendered config}${transferOptions name}"
          && lib.hasSuffix "-${name}-while-the-server-is-stopped /run/${marks.${name}}" unit.serviceConfig.ExecStartPre
          # (Each unit's mark: migration-unit-never-beside-the-server. The default in the place of a ClickHouse
          # password whose file is gone: below.)
          && builtins.removeAttrs unit.serviceConfig [ "ExecStart" "ExecStartPre" "RuntimeDirectory" "SetCredential" ] == builtins.removeAttrs (migration config).serviceConfig [ "ExecStart" "ExecStartPre" "RuntimeDirectory" ]
          # (What each is ordered after: migration-unit-after-both-stores.)
          && builtins.removeAttrs unit.unitConfig [ "Description" "After" "Wants" ] == builtins.removeAttrs (migration config).unitConfig [ "Description" "After" "Wants" ]))
        [ { config = migratingOnPostgresql; } { config = migratingOnClickhouse; } { config = migratingBounded; heap = " -Xmx256m"; } { config = migratingExternal; } ]
      && lib.unique (map (name: (transferOf name migratingOnPostgresql).description) transferNames) == map (name: (transferOf name migratingOnPostgresql).description) transferNames
      # The unit named for an unreachable target, and it alone, has a default for the ClickHouse password's credential,
      # which systemd takes where the file cannot be loaded: two lines (the escape is systemd's), so no password. Not
      # where the ClickHouse section names no password file.
      && lib.all (config: (transferOf "revert-store-target-unreachable" config).serviceConfig.SetCredential
            == "clickhouse-password:${store.absentPassword}"
          && lib.all (name: !((transferOf name config).serviceConfig ? SetCredential)) [ "migrate-store" "revert-store" ]
          && !((units config).haystack.serviceConfig ? SetCredential) && !((units config).haystack-setup.serviceConfig ? SetCredential))
        [ migratingOnPostgresql migratingOnClickhouse migratingBounded ]
      && everyTransfer (name: !((transferOf name migratingExternal).serviceConfig ? SetCredential));
    # What it loads: everything the server loads and the password of the store that is not selected, whichever store
    # is; the units that set up and serve still load the selected store's alone.
    migration-unit-credentials = lib.all (case: (migration case.config).serviceConfig.LoadCredential
          == [ "haystack-hash-operator-browser:/run/secrets/human-sha" "haystack-hash-w-agent-default:/run/secrets/agent-sha" ] ++ case.passwords)
        (let postgresqlFirst = [ "database-password:/run/secrets/haystack-database" "clickhouse-password:/run/secrets/haystack-clickhouse" ];
          in [ { config = migratingOnPostgresql; passwords = postgresqlFirst; } { config = migratingBounded; passwords = postgresqlFirst; }
            { config = migratingOnClickhouse; passwords = lib.reverseList postgresqlFirst; } ])
      && credentials migratingOnPostgresql == credentials onPostgresql && named "clickhouse-password:" migratingOnPostgresql == [ ]
      && credentials migratingOnClickhouse == credentials withDatabase && named "database-password:" migratingOnClickhouse == [ ]
      && text migratingOnPostgresql "haystack-setup.service" == text onPostgresql "haystack-setup.service"
      && text migratingOnClickhouse "haystack-setup.service" == text withDatabase "haystack-setup.service";
    # What starts it: nothing. No target or unit wants or requires it, and an activation leaves it as it is.
    migration-unit-wanted-by-nothing = lib.all (config: starters config == [ ] && everyTransfer (name: let unit = transferOf name config; in unit.wantedBy == [ ] && unit.requiredBy == [ ]
        && !unit.restartIfChanged && !(lib.hasInfix "[Install]" config.systemd.units."haystack-${name}.service".text))) migrating;
    # What it is ordered after: both stores' readiness units, which a start brings up (Wants) and whose restart does
    # not start a run again (no Requires, BindsTo or PartOf); nothing where the host provisions neither store.
    migration-unit-after-both-stores = lib.all (config: (migration config).after == [ postgresql.readinessUnit keyUnit ] && (migration config).wants == [ postgresql.readinessUnit keyUnit ]
          && (transferOf "revert-store" config).after == (migration config).after && (transferOf "revert-store" config).wants == (migration config).wants
          # The unit named for an unreachable target: PostgreSQL's alone. Nothing of it names a unit of the ClickHouse
          # side, which a start of it therefore neither brings up nor waits for.
          && (transferOf "revert-store-target-unreachable" config).after == [ postgresql.readinessUnit ] && (transferOf "revert-store-target-unreachable" config).wants == [ postgresql.readinessUnit ]
          && !(lib.hasInfix "ponygirls-clickhouse" config.systemd.units."haystack-revert-store-target-unreachable.service".text))
        [ migratingOnPostgresql migratingOnClickhouse migratingBounded ]
      && everyTransfer (name: (transferOf name migratingExternal).after == [ ] && (transferOf name migratingExternal).wants == [ ])
      && lib.all (config: everyTransfer (name: let unit = transferOf name config; in unit.requires == [ ] && unit.requisite == [ ] && unit.bindsTo == [ ] && unit.partOf == [ ] && unit.before == [ ])) migrating;
    # Never beside the server, nor beside each other: each of the four units has a runtime directory of its own, the
    # three's each of another name and kept over nothing. Each of the three asserts that the server's and the three's
    # are absent (its own among them: only a run by hand makes that while the unit is down); the server's unit asserts
    # that the three's are absent. No Conflicts: a start of one stops nothing.
    migration-unit-never-beside-the-server = lib.all (config:
        everyTransfer (name: (transferOf name config).unitConfig.AssertPathExists == [ "!/run/haystack-serving" ] ++ absent
          && (transferOf name config).serviceConfig.RuntimeDirectory == marks.${name} && (transferOf name config).conflicts == [ ]
          && !((transferOf name config).serviceConfig ? RuntimeDirectoryPreserve))
        && lib.unique (builtins.attrValues marks ++ [ "haystack-serving" ]) == builtins.attrValues marks ++ [ "haystack-serving" ]
        && (units config).haystack.unitConfig.AssertPathExists == absent && (units config).haystack.serviceConfig.RuntimeDirectory == "haystack-serving"
        # The server's mark outlives its automatic restarts, and its own condition, which tests the three marks, is
        # tested at each of them.
        && (units config).haystack.serviceConfig.RuntimeDirectoryPreserve == "restart"
        && (units config).haystack.serviceConfig.ExecCondition == noMark
        && (units config).haystack.conflicts == [ ])
      migrating
      # The server's unit is otherwise the unit it is without the option.
      && without (map (line: "AssertPathExists=${line}") absent ++ [ "RuntimeDirectory=haystack-serving" "RuntimeDirectoryPreserve=restart"
          "ExecCondition=${noMark}" ]) migratingOnPostgresql "haystack.service" == without [ ] onPostgresql "haystack.service"
      && text migratingOnPostgresql "haystack.service" != text onPostgresql "haystack.service";
    # The heap bound: no argument without the option; with it `-Xmx<n>m` before serve and before migrate-store (and
    # before revert-store: revert-units-command), and not before check-config and migrate; the configuration file
    # does not hold it.
    heap-unbounded-by-default = lib.all (config: (units config).haystack.serviceConfig.ExecStart == "${package} serve ${rendered config}")
      [ onClickhouse withDatabase onPostgresql alone external everything migratingOnPostgresql migratingOnClickhouse ];
    heap-bound = (units bounded).haystack.serviceConfig.ExecStart == "${package} -Xmx256m serve ${rendered bounded}"
      && (units migratingBounded).haystack.serviceConfig.ExecStart == "${package} -Xmx256m serve ${rendered migratingBounded}"
      && (migration migratingBounded).serviceConfig.ExecStart == "${package} -Xmx256m migrate-store ${rendered migratingBounded}"
      && text bounded "haystack-setup.service" == text onPostgresql "haystack-setup.service" && !(lib.hasInfix "-Xmx" (text bounded "haystack-setup.service"))
      && rendered bounded == rendered onPostgresql && rendered migratingBounded == rendered onPostgresql
      && without [ "ExecStart=${package} -Xmx256m serve ${rendered bounded}" ] bounded "haystack.service" == without [ "ExecStart=${package} serve ${rendered onPostgresql}" ] onPostgresql "haystack.service";
    heap-values = lib.all (megabytes: typeRefused (stubbed { database = postgresql; maxHeapMb = megabytes; }).smind.services.haystack.maxHeapMb) (heapValues.refused ++ [ "256m" 256.5 ])
      && lib.all (megabytes: (stubbed { database = postgresql; maxHeapMb = megabytes; }).smind.services.haystack.maxHeapMb == megabytes) (heapValues.admitted ++ [ null ]);
    # What the options refuse of the migration: the unit asked for without both sections.
    refuses-migration-without-both-sections = failures (stubbed { database = postgresql; migrateStore.enable = true; }) == [ bothSectionsMessage ]
      && failures (stubbed { storage = "clickhouse"; clickhouse = connection; migrateStore.enable = true; }) == [ bothSectionsMessage ]
      && failures (stubbed { database = postgresql; clickhouse = connection; migrateStore.enable = true; }) == [ ]
      && failures (stubbed { storage = "clickhouse"; database = postgresql; clickhouse = connection; migrateStore.enable = true; }) == [ ];
    # A `clickhouse` section that names the managed key of another service: the key that service's own store section
    # names, under either provider. Not a key of a service that is not enabled, and not a server the host does not
    # provision.
    refuses-the-key-of-another-service = failures (beside (manureOn "ponygirls-database-manure.service") { clickhouse = keyed "manure"; }) == [ (otherKeyMessage "manure" "manure") ]
      && failures (beside (manureOn "ponygirls-database-manure.service") { clickhouse = keyed "manure"; migrateStore.enable = true; }) == [ (otherKeyMessage "manure" "manure") ]
      && failures (beside (manureOn "ponygirls-clickhouse-database-files.service") { storage = "clickhouse"; clickhouse = keyed "files"; }) == [ (otherKeyMessage "files" "manure") ]
      && failures (beside (manureOn "ponygirls-database-shared.service" // { chronicle = { enable = true; database.readinessUnit = "ponygirls-database-shared.service"; }; }) { clickhouse = keyed "shared"; })
        == [ (otherKeyMessage "shared" "chronicle and manure") ]
      && failures (beside (manureOn "ponygirls-database-manure.service") { clickhouse = keyed "haystack"; migrateStore.enable = true; }) == [ ]
      && failures (beside { manure = { enable = false; database.readinessUnit = "ponygirls-database-manure.service"; }; } { clickhouse = keyed "manure"; }) == [ ]
      && failures (beside (manureOn null) { clickhouse = keyed "manure"; }) == [ ]
      && failures (beside (manureOn "ponygirls-database-manure.service") { clickhouse = connection // { readinessUnit = null; }; }) == [ ]
      && failures (beside (manureOn "manure-database.service") { clickhouse = connection // { readinessUnit = "manure-database.service"; }; }) == [ ]
      && failures (beside { } { clickhouse = keyed "manure"; }) == [ ];
    accepts-types = lib.all (member: lib.all (value: !(memberRefused member value) && failures (selecting { ${member} = value; }) == [ ]) values.${member}.admitted) [ "database" "user" "startWaitMs" ]
      && lib.all (change: !(typeRefused (section (selecting change))) && failures (selecting change) == [ ]) [ { passwordFile = null; } { readinessUnit = null; } ];
  };
in
{
  checked = lib.mapAttrsToList (name: passed: if passed then name else throw "haystack-nixos-eval: the ClickHouse case ${name} failed") cases;
  # For haystack-store-renderings-test.py.
  renderings = lib.mapAttrs (_: rendered) selections;
  # For haystack-module-config: each configuration with the credentials its unit loads.
  native = lib.mapAttrs (_: config: { configuration = rendered config; credentials = credentials config; }) (selections // { inherit everything reported; });
  # For haystack-nixos-eval's build: the file of each kind of embedding endpoint, and the block it must hold, key for
  # key (the declared one as it was rendered before a reported one existed).
  embeddings = {
    declared = { configuration = rendered everything; block = declaredEmbedding // { credentialFile = "$CREDENTIALS_DIRECTORY/embedding-key"; }; };
    reported = { configuration = rendered reported; block = reportedEmbedding // { credentialFile = "$CREDENTIALS_DIRECTORY/embedding-key"; }; };
  };
  # And the migration's unit: the same file with what that unit loads, and its command line.
  migrations = lib.mapAttrs (_: config: { configuration = rendered config; credentials = (migration config).serviceConfig.LoadCredential; command = (migration config).serviceConfig.ExecStart; })
    { inherit migratingOnPostgresql migratingOnClickhouse migratingBounded; };
  expected = {
    passwordFile = "$CREDENTIALS_DIRECTORY/clickhouse-password";
    databasePasswordFile = "$CREDENTIALS_DIRECTORY/database-password";
    clickhouse = { url = "http://127.0.0.1:18123"; database = "haystack"; user = "haystack"; };
    external = { url = "https://clickhouse.example.net:8443"; database = "Haystack_1"; user = "haystack reader"; startWaitMs = 30000; };
  };
}
