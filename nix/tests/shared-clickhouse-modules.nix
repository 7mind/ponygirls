# The managed ClickHouse provider's two adapters as they evaluate, alone and beside the services' modules and the
# PostgreSQL provider: pure evaluation, no systemd and no server (those are shared-clickhouse and the two
# clickhouse-unit-graph checks). The composition is that of shared-services-modules.nix, to which the provider is added.
{ pkgs, nixpkgs, inputs }:
let
  lib = pkgs.lib;
  factory = { pkgs }: pkgs.hello;
  secret = name: "/run/secrets/${name}-clickhouse";
  databases = lib.genAttrs [ "haystack" "manure" "chronicle" "blabber" ] (name: { passwordFile = secret name; });
  provider = extra: { ponygirls.serviceClickhouse = { enable = true; inherit databases; } // extra; };
  policyOf = cfg: import ../clickhouse/policy.nix { inherit lib pkgs cfg; };

  # Home Manager, the provider alone.
  hm = modules: (lib.evalModules { specialArgs = { inherit pkgs; }; modules = [ ./user-services-stub.nix ../hm/service-clickhouse.nix ] ++ modules; }).config;
  base = hm [ (provider { }) ];
  units = base.systemd.user.services;
  policy = policyOf base.ponygirls.serviceClickhouse;
  databaseUnits = map (name: "ponygirls-clickhouse-database-${name}") (builtins.attrNames databases);
  # Another key, and one key named otherwise: the server's unit and the other keys' units are the same units.
  another = (hm [ (provider { }) { ponygirls.serviceClickhouse.databases.rites.passwordFile = secret "rites"; } ]).systemd.user.services;
  renamed = (hm [ (provider { }) { ponygirls.serviceClickhouse.databases.manure = { name = "manure_store"; user = "manure_service"; }; } ]).systemd.user.services;
  beside = (hm [ (provider { }) { systemd.user.services.haystack.Service.ExecStart = "/example/other-package/haystack-server"; } ]).systemd.user.services;
  refused = change: !(lib.all (a: a.assertion) (hm [ (provider { }) { ponygirls.serviceClickhouse = change; } ]).assertions);
  # Imported and not enabled: nothing of the provider is rendered.
  imported = hm [ { ponygirls.serviceClickhouse.databases = databases; } ];

  # The services' Home Manager composition with the PostgreSQL provider, without and with this one.
  connections = service: { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/${service}"; user = service; passwordFile = "/run/secrets/${service}-database"; readinessUnit = "ponygirls-database-${service}.service"; };
  postgres = lib.genAttrs [ "haystack" "manure" "chronicle" "blabber" ] (name: {
    passwordFile = "/run/secrets/${name}-database";
    schemas = if name == "manure" then [ "public" "manure" ] else [ "public" ];
  });
  services = modules: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ ./user-services-stub.nix ./agentic-services-legacy-config.nix
      (import ../hm/agentic-services-server.nix { inherit inputs; })
      (import ../hm/chronicle-server.nix { mkChroniclePackage = factory; })
      {
        ponygirls.servicePostgres = { enable = true; databases = postgres; };
        smind.hm.services.agentic.haystack.database = connections "haystack";
        smind.hm.services.agentic.manure.database = connections "manure";
        smind.hm.services.agentic.blabber = { enable = true; package = pkgs.hello; database = connections "blabber"; };
        smind.hm.services.chronicle = { enable = true; package = pkgs.hello;
          database = { passwordFile = "/run/secrets/chronicle-database"; port = 15434; readinessUnit = "ponygirls-database-chronicle.service"; };
          serverDependencies = [ "embedding.service" ];
          settings = { listenHost = "127.0.0.1"; listenPort = 47330; maxBodyBytes = 8388608; allowedOrigin = "https://chronicle.example.net"; };
        };
        systemd.user.services.embedding.Service.ExecStart = "/example/model-server";
      } ] ++ modules;
  }).config;
  without = services [ ];
  withImported = services [ ../hm/service-clickhouse.nix ];
  withProvider = services [ ../hm/service-clickhouse.nix (provider { }) ];
  changedPackage = services [ ../hm/service-clickhouse.nix (provider { }) { smind.hm.services.agentic.haystack.package = lib.mkForce pkgs.coreutils; } ];
  ownUnits = [ "ponygirls-clickhouse" ] ++ databaseUnits;

  # NixOS: the provider alone, then beside the three services' modules and the PostgreSQL provider.
  nixos = modules: nixpkgs.lib.nixosSystem {
    system = pkgs.stdenv.hostPlatform.system;
    modules = [ { system.stateVersion = "26.11"; boot.loader.grub.enable = false; fileSystems."/" = { device = "none"; fsType = "tmpfs"; }; } ] ++ modules;
  };
  system = (nixos [ ../nixos/service-clickhouse.nix (provider { }) { ponygirls.serviceClickhouse.databases.manure.createPassword = true; } ]).config;
  server = system.systemd.services.ponygirls-clickhouse.serviceConfig;
  loaded = system.systemd.services.ponygirls-clickhouse-database-haystack.serviceConfig;
  created = system.systemd.services.ponygirls-clickhouse-database-manure.serviceConfig;
  bare = nixos [ ];
  disabled = nixos [ ../nixos/service-clickhouse.nix { ponygirls.serviceClickhouse.databases = databases; } ];
  composition = modules: nixos ([
    (import ../nixos/haystack.nix { mkHaystackPackage = factory; })
    (import ../nixos/manure.nix { mkManurePackage = factory; })
    (import ../nixos/chronicle.nix { mkChroniclePackage = factory; })
    {
      ponygirls.servicePostgres = { enable = true; databases = removeAttrs postgres [ "blabber" ]; };
      smind.services.haystack = { enable = true; database = connections "haystack"; users.operator = { type = "human"; tokens.main.tokenHashFile = "/run/secrets/haystack-sha256"; }; proxy.enable = false; };
      smind.services.manure = { enable = true; database = connections "manure"; users.operator = { type = "human"; tokens.main.tokenHashFile = "/run/secrets/manure-sha256"; }; apiOrigin = "https://manure.example.net"; contentSuffix = "files.example.net"; proxy.enable = false; };
      smind.services.chronicle = { enable = true; database = connections "chronicle"; publicUrl = "https://chronicle.example.net"; users.operator = { login = "operator"; passwordHashFile = "/run/secrets/chronicle-user"; }; proxy.enable = false;
        annotation = { endpoint = "http://127.0.0.1:8080/chat"; model = "annotation"; revision = "fixture-v1"; credentialFile = "/run/secrets/annotation"; requestPolicy = { identity = "strict-json-schema:responseTokens2048"; responseTokens = 2048; body = { }; }; };
        embedding = { endpoint = "http://127.0.0.1:8081/embed"; model = "embedding"; revision = "fixture-v1"; credentialFile = "/run/secrets/embedding"; dimensions = 384; queryPrefix = ""; documentPrefix = ""; };
      };
    }
  ] ++ modules);
  composed = composition [ ];
  composedImported = composition [ ../nixos/service-clickhouse.nix ];
  composedProvider = (composition [ ../nixos/service-clickhouse.nix (provider { }) ]).config;
  rendered = config: lib.mapAttrs (_: unit: unit.text) config.systemd.units;
  # The units of the composition whose text the provider's presence changes: the two whose restart triggers are the
  # system's accounts and its tmpfiles rules (the provider adds a system user with its group, and its state root's rule).
  changedUnits = lib.filter (name: (rendered composedProvider).${name} != (rendered composed.config).${name}) (builtins.attrNames (rendered composed.config));
  longKey = lib.concatStrings (lib.genList (_: "a") 65);
  longKeySystem = (nixos [ ../nixos/service-clickhouse.nix { ponygirls.serviceClickhouse = { enable = true;
    databases.${longKey} = { name = "short_db"; user = "short_user"; passwordFile = "/run/secrets/long-key-clickhouse"; }; }; } ]).config;
in
# Home Manager: one server and one unit per key, each requiring the server and nothing else.
assert lib.all (a: a.assertion) base.assertions;
assert builtins.attrNames units == [ "ponygirls-clickhouse" "ponygirls-clickhouse-database-blabber" "ponygirls-clickhouse-database-chronicle" "ponygirls-clickhouse-database-haystack" "ponygirls-clickhouse-database-manure" ];
assert lib.all (name: units.${name}.Unit.Requires == [ "ponygirls-clickhouse.service" ] && units.${name}.Unit.After == [ "ponygirls-clickhouse.service" ]) databaseUnits;
assert lib.all (name: units.${name}.Service.Type == "oneshot" && units.${name}.Service.RemainAfterExit && units.${name}.Service.TimeoutStartSec == 180) databaseUnits;
assert units.ponygirls-clickhouse.Service.Type == "notify" && units.ponygirls-clickhouse.Service.Restart == "on-failure";
# A failed start attempt that is tried again keeps the keys' start jobs waiting; a refusal of the script ends them.
assert units.ponygirls-clickhouse.Service.RestartMode == "direct" && units.ponygirls-clickhouse.Service.RestartPreventExitStatus == 1;
# The start limit is set, not inherited: the 21st start request within 60 s is refused, which ends a server that keeps
# dying right after it became ready. It lies above the retry of a failing start attempt, one request in RestartSec,
# which is never to be ended: at most 60 / 5 + 1 = 13 requests in the interval.
assert units.ponygirls-clickhouse.Unit.StartLimitIntervalSec == 60 && units.ponygirls-clickhouse.Unit.StartLimitBurst == 20;
# A key's unit has none: it is restarted with the server's every round, and the server's limit bounds those.
assert lib.all (name: units.${name}.Unit.StartLimitIntervalSec == 0) databaseUnits;
assert units.ponygirls-clickhouse.Service.RestartSec == 5
  && units.ponygirls-clickhouse.Unit.StartLimitBurst > units.ponygirls-clickhouse.Unit.StartLimitIntervalSec / units.ponygirls-clickhouse.Service.RestartSec + 1;
# The server's end restarts the keys' units that are up: named by a pattern, so that the server's unit names no key.
assert units.ponygirls-clickhouse.Service.ExecStopPost == "-${pkgs.systemd}/bin/systemctl --user --no-block try-restart ponygirls-clickhouse-database-*.service";
assert units.ponygirls-clickhouse.Service.ExecStart == policy.start && units.ponygirls-clickhouse-database-haystack.Service.ExecStart == policy.provision "haystack";
assert !(units.ponygirls-clickhouse.Unit ? PartOf);
assert base.ponygirls.serviceClickhouse.stateDirectory == "${base.xdg.stateHome}/ponygirls-clickhouse";
assert base.ponygirls.serviceClickhouse.manifestFile == policy.manifest;
assert base.ponygirls.serviceClickhouse.connections.haystack == {
  url = "http://127.0.0.1:18123"; database = "haystack"; user = "haystack"; passwordFile = "/run/secrets/haystack-clickhouse";
  readinessUnit = "ponygirls-clickhouse-database-haystack.service";
};
assert builtins.attrNames base.ponygirls.serviceClickhouse.connections == builtins.attrNames databases;
# A key added or named otherwise changes neither the server's unit nor another key's; an application's unit neither.
assert units.ponygirls-clickhouse == another.ponygirls-clickhouse && lib.all (name: units.${name} == another.${name}) databaseUnits && another ? ponygirls-clickhouse-database-rites;
assert units.ponygirls-clickhouse == renamed.ponygirls-clickhouse && units.ponygirls-clickhouse-database-haystack == renamed.ponygirls-clickhouse-database-haystack;
assert units.ponygirls-clickhouse-database-manure != renamed.ponygirls-clickhouse-database-manure;
assert lib.all (name: units.${name} == beside.${name}) ownUnits;
# What the options refuse.
assert refused { package = pkgs.clickhouse.overrideAttrs (_: { version = "27.1.1.1"; }); };
assert !(refused { package = pkgs.clickhouse.overrideAttrs (_: { version = "26.10.18.3"; }); });
assert refused { stateDirectory = "relative/state"; };
assert refused { stateDirectory = "/nix/store/state"; };
assert refused { databases.haystack.passwordFile = lib.mkForce "/nix/store/secret"; };
assert refused { databases.haystack.user = "default"; };
assert refused { databases.haystack.user = "ponygirls_provider"; };
assert refused { databases.haystack.name = "system"; };
assert refused { databases.haystack.name = "default"; };
assert refused { databases.haystack.user = "manure"; };
assert refused { databases.haystack.name = "manure"; };
assert refused { databases."not-a-unit-name" = { name = "plain"; user = "plain"; passwordFile = secret "plain"; }; };
assert !(builtins.tryEval (hm [ (provider { logLevel = "trace"; }) ]).ponygirls.serviceClickhouse.logLevel).success;
assert !(builtins.tryEval (hm [ (provider { }) { ponygirls.serviceClickhouse.databases.haystack.name = "Haystack"; } ]).ponygirls.serviceClickhouse.databases.haystack.name).success;
# The written configuration: these entries and no other (README.md has a row for each), one listener, one account.
assert builtins.attrNames policy.settings == [ "access_control_improvements" "access_control_path" "allow_implicit_no_password" "allow_no_password" "allow_plaintext_password"
  "core_dump" "http_port" "listen_host" "logger" "path" "profiles" "send_crash_reports" "timezone" "umask" "users" ];
assert policy.settings.listen_host == "127.0.0.1" && policy.settings.http_port == 18123;
assert policy.settings.path == "${base.ponygirls.serviceClickhouse.stateDirectory}/data/" && policy.settings.access_control_path == "${policy.settings.path}access/";
assert policy.settings.profiles == { default = { }; };
assert builtins.attrNames policy.settings.users == [ "ponygirls_provider" ];
assert policy.settings.users.ponygirls_provider == { password_sha256_hex."@from_env" = "PONYGIRLS_CLICKHOUSE_ADMIN_SHA256"; networks.ip = "127.0.0.1"; profile = "default"; access_management = 1; };
assert policy.settings.allow_no_password == 0 && policy.settings.allow_implicit_no_password == 0 && policy.settings.allow_plaintext_password == 0;
assert policy.settings.logger.level == "information" && map (logger: logger.level) policy.settings.logger.levels.logger == [ "none" "none" "none" "none" ];
assert (policyOf (hm [ (provider { logLevel = "error"; port = 28123; }) ]).ponygirls.serviceClickhouse).settings.logger.level == "error";
assert (policyOf (hm [ (provider { port = 28123; }) ]).ponygirls.serviceClickhouse).settings.http_port == 28123;
assert (hm [ (provider { port = 28123; }) ]).ponygirls.serviceClickhouse.connections.manure.url == "http://127.0.0.1:28123";
# Imported and not enabled, the adapter renders nothing.
assert imported.systemd.user.services == { } && lib.all (a: a.assertion) imported.assertions;
# Beside the services and the PostgreSQL provider: every unit they render is the same unit, with the adapter only
# imported and with the provider enabled; the provider adds its own units and no other; an application's package
# changes none of them. The same key is a database of each provider, under units of different names.
assert lib.all (a: a.assertion) withProvider.assertions;
assert withImported.systemd.user.services == without.systemd.user.services;
assert removeAttrs withProvider.systemd.user.services ownUnits == without.systemd.user.services;
assert lib.all (name: withProvider.systemd.user.services.${name} == units.${name}) ownUnits;
assert lib.all (name: changedPackage.systemd.user.services.${name} == units.${name}) ownUnits;
assert withProvider.systemd.user.services ? ponygirls-database-haystack && withProvider.systemd.user.services ? ponygirls-clickhouse-database-haystack;
assert withProvider.systemd.user.services.ponygirls-postgres == without.systemd.user.services.ponygirls-postgres;
# NixOS: a unit of the provider's own under its own user, not the stock module; the state root is its only writable place.
assert lib.all (a: a.assertion) system.assertions;
assert !system.services.clickhouse.enable && !(system.environment.etc ? "clickhouse-server/config.xml") && !(system.users.users ? clickhouse);
assert system.users.users.ponygirls-clickhouse.isSystemUser && system.users.users.ponygirls-clickhouse.group == "ponygirls-clickhouse";
assert builtins.elem "d /var/lib/ponygirls-clickhouse 0700 ponygirls-clickhouse ponygirls-clickhouse -" system.systemd.tmpfiles.rules;
assert server.Type == "notify" && server.User == "ponygirls-clickhouse" && server.ProtectSystem == "strict" && server.ReadWritePaths == [ "/var/lib/ponygirls-clickhouse" ];
assert server.NoNewPrivileges && server.ProtectHome && server.PrivateTmp && server.UMask == "0077";
assert server.Restart == "on-failure" && server.RestartMode == "direct" && server.RestartPreventExitStatus == 1;
# The same start limit as under Home Manager, in the unit as systemd reads it.
assert system.systemd.services.ponygirls-clickhouse.startLimitIntervalSec == 60 && system.systemd.services.ponygirls-clickhouse.startLimitBurst == 20 && server.RestartSec == 5;
assert system.systemd.services.ponygirls-clickhouse-database-haystack.startLimitIntervalSec == 0 && lib.hasInfix "\nStartLimitIntervalSec=0\n" system.systemd.units."ponygirls-clickhouse-database-haystack.service".text;
assert lib.hasInfix "\nStartLimitBurst=20\n" system.systemd.units."ponygirls-clickhouse.service".text && lib.hasInfix "\nStartLimitIntervalSec=60\n" system.systemd.units."ponygirls-clickhouse.service".text;
assert server.ExecStopPost == "-+${system.systemd.package}/bin/systemctl --no-block try-restart ponygirls-clickhouse-database-*.service";
assert system.systemd.services.ponygirls-clickhouse.wantedBy == [ "multi-user.target" ];
assert system.systemd.services.ponygirls-clickhouse-database-haystack.requires == [ "ponygirls-clickhouse.service" ];
assert system.systemd.services.ponygirls-clickhouse-database-haystack.after == [ "ponygirls-clickhouse.service" ];
# An existing password reaches the unit as a loaded credential; a created one is the unit's own file.
assert loaded.LoadCredential == [ "database-password:/run/secrets/haystack-clickhouse" ] && loaded.Environment == [ "PONYGIRLS_PASSWORD_FILE=%d/database-password" ];
assert loaded.User == "ponygirls-clickhouse" && lib.hasSuffix "-loaded-credential" (toString loaded.ExecStart);
assert created.LoadCredential == [ ] && created.Environment == [ ] && !(lib.hasSuffix "-loaded-credential" (toString created.ExecStart));
assert lib.all (a: a.assertion) longKeySystem.assertions && builtins.hasAttr "ponygirls-clickhouse-database-${longKey}" longKeySystem.systemd.services;
# Imported and not enabled, a system is the system it was: the same derivation.
assert disabled.config.system.build.toplevel.drvPath == bare.config.system.build.toplevel.drvPath;
assert composedImported.config.system.build.toplevel.drvPath == composed.config.system.build.toplevel.drvPath;
# Enabled beside the three services and the PostgreSQL provider: the same units and the provider's own, each with the same
# text but the two that follow the system's accounts and tmpfiles rules.
assert lib.all (a: a.assertion) composedProvider.assertions;
assert builtins.attrNames (removeAttrs (rendered composedProvider) (map (name: "${name}.service") ownUnits)) == builtins.attrNames (rendered composed.config);
assert changedUnits == [ "dbus-broker.service" "systemd-tmpfiles-resetup.service" ];
assert lib.all (name: composedProvider.systemd.units ? "${name}.service") ownUnits;
assert composedProvider.services.postgresql.enable && !composedProvider.services.clickhouse.enable;
pkgs.runCommand "shared-clickhouse-module-adapters" { } ''
  mkdir "$out"
  printf '%s\n' 'HM: one server unit and one unit per key, each independent of the other keys and of application packages. NixOS: the provider'"'"'s own unit and user, beside the stock PostgreSQL adapter. Imported and not enabled, both render what was rendered without them. No activation/runtime-systemd claim.' > "$out/scope"
''
