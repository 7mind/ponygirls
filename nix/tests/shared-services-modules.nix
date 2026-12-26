# Actual three-service module composition/restart graph; pure evaluation, no live
# systemd or host activation claim. No fake provider or duplicated provider path.
{ pkgs, nixpkgs, inputs }:
let
  lib=pkgs.lib;
  factory = { pkgs }: pkgs.hello;
  names = [ "haystack" "manure" "chronicle" ];
  databases = lib.genAttrs names (name: {
    passwordFile = "/run/secrets/${name}-database";
    schemas = if name=="manure" then [ "public" "manure" ] else [ "public" ];
  });
  # Home Manager only: Blabber is a child of the agentic stack and has no NixOS module, so `names` (which also drives
  # the NixOS half) stays three.
  hmDatabases = databases // { blabber = { passwordFile = "/run/secrets/blabber-database"; schemas = [ "public" ]; }; };
  connections = service: { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/${service}"; user=service; passwordFile="/run/secrets/${service}-database"; readinessUnit="ponygirls-database-${service}.service"; };
  hm = extra: (lib.evalModules {
    specialArgs={ inherit pkgs; };
    modules=[ ./user-services-stub.nix ./agentic-services-legacy-config.nix
      (import ../hm/agentic-services-server.nix { inherit inputs; })
      (import ../hm/chronicle-server.nix { mkChroniclePackage=factory; })
      {
        ponygirls.servicePostgres={ enable=true; databases=hmDatabases; };
        smind.hm.services.agentic.haystack.database=connections "haystack";
        smind.hm.services.agentic.manure.database=connections "manure";
        smind.hm.services.agentic.blabber={ enable=true; package=pkgs.hello; database=connections "blabber"; };
        smind.hm.services.chronicle={ enable=true; package=pkgs.hello;
          database={ passwordFile="/run/secrets/chronicle-database"; port=15434; readinessUnit="ponygirls-database-chronicle.service"; };
          serverDependencies=[ "embedding.service" ];
          settings={ listenHost="127.0.0.1"; listenPort=47330; maxBodyBytes=8388608; allowedOrigin="https://chronicle.example.net"; };
        };
        systemd.user.services.embedding.Service.ExecStart="/example/model-server";
      } extra ];
  }).config;
  base=hm {};
  disabled=hm { smind.hm.services.agentic.haystack.enable=lib.mkForce false; smind.hm.services.agentic.manure.enable=lib.mkForce false; smind.hm.services.agentic.blabber.enable=lib.mkForce false; smind.hm.services.chronicle.enable=lib.mkForce false; };
  changed=hm { smind.hm.services.agentic.haystack.package=lib.mkForce pkgs.coreutils; };
  serviceUnits=base.systemd.user.services;
  sameUnit = unit: serviceUnits.${unit}==changed.systemd.user.services.${unit};
  systemEvaluation=nixpkgs.lib.nixosSystem {
    system=pkgs.stdenv.hostPlatform.system;
    modules=[
      (import ../nixos/haystack.nix { mkHaystackPackage=factory; })
      (import ../nixos/manure.nix { mkManurePackage=factory; })
      (import ../nixos/chronicle.nix { mkChroniclePackage=factory; })
      {
        system.stateVersion="26.11";
        ponygirls.servicePostgres={ enable=true; inherit databases; };
        smind.services.haystack={ enable=true; database=connections "haystack"; users.operator={type="human";tokens.main.tokenHashFile="/run/secrets/haystack-sha256";}; proxy.enable=false; };
        smind.services.manure={ enable=true; database=connections "manure"; users.operator={type="human";tokens.main.tokenHashFile="/run/secrets/manure-sha256";}; apiOrigin="https://manure.example.net"; contentSuffix="files.example.net"; proxy.enable=false; };
        smind.services.chronicle={ enable=true; database=connections "chronicle"; publicUrl="https://chronicle.example.net"; users.operator={login="operator";passwordHashFile="/run/secrets/chronicle-user";}; proxy.enable=false;
          annotation={ endpoint="http://127.0.0.1:8080/chat";model="annotation";revision="fixture-v1";credentialFile="/run/secrets/annotation";requestPolicy={ identity = "strict-json-schema:responseTokens2048"; responseTokens = 2048; body = { }; }; };
          embedding={ endpoint="http://127.0.0.1:8081/embed";model="embedding";revision="fixture-v1";credentialFile="/run/secrets/embedding";dimensions=384;queryPrefix="";documentPrefix=""; };
        };
      }
    ];
  };
  system = systemEvaluation.config;
  # Behavioral-Active Blackbox-Group: check the generated config used by each
  # real module, including Manure's template that the launcher materializes.
  systemWith = services: (systemEvaluation.extendModules { modules = [{ smind.services = services; }]; }).config;
  indexingDefaults = { defaultEnabled = true; allowOptIn = false; allowOptOut = false; };
  enabledFlags = { defaultEnabled = false; allowOptIn = true; allowOptOut = true; };
  systemIndexing = systemWith (lib.genAttrs names (name: {
    indexing = enabledFlags // lib.optionalAttrs (name == "chronicle") {
      annotationSessions = 2;
      annotationContinuations = true;
    };
  }));
  systemCommand = c: name: lib.last (lib.splitString " " c.systemd.services.${name}.serviceConfig.ExecStart);
  hmIndexing = hm {
    smind.hm.services.agentic.haystack.indexing.allowOptIn = true;
    smind.hm.services.agentic.manure.indexing.allowOptOut = true;
    smind.hm.services.chronicle.settings.indexing = enabledFlags // { annotationContinuations = true; };
  };
  hmJson = c: name: if name == "chronicle" then c.lib.ponygirls.chronicleServer.serverConfig.value
    else c.lib.ponygirls.agenticServices."${name}Config".value;
  # Every member of Blabber's configuration is required: its indexing block is rendered whole, defaults included.
  hmBlabberIndexing = hm { smind.hm.services.agentic.blabber.indexing.allowOptOut = true; };
  # The same compositions with Haystack on the managed ClickHouse (`storage`), the other services where they were:
  # both providers side by side, Haystack's key in each (a provider's database set does not follow a service's choice).
  onClickhouse = options: { config, ... }: lib.setAttrByPath options {
    storage = "clickhouse";
    clickhouse = config.ponygirls.serviceClickhouse.connections.haystack;
    database = lib.mkForce null;
  } // { ponygirls.serviceClickhouse = { enable = true; databases.haystack.passwordFile = "/run/secrets/haystack-clickhouse"; }; };
  clickhouseKey = "ponygirls-clickhouse-database-haystack.service";
  hmClickhouse = hm (onClickhouse [ "smind" "hm" "services" "agentic" "haystack" ]);
  hmClickhouseChanged = hm { imports = [ (onClickhouse [ "smind" "hm" "services" "agentic" "haystack" ]) ]; smind.hm.services.agentic.haystack.package = lib.mkForce pkgs.coreutils; };
  hmClickhouseUnits = hmClickhouse.systemd.user.services;
  haystackOwn = [ "ivm-haystack" "ivm-haystack-migrate" "ivm-haystack-backup" "ivm-services-setup" ];
  clickhouseOwn = [ "ponygirls-clickhouse" "ponygirls-clickhouse-database-haystack" ];
  systemClickhouse = (systemEvaluation.extendModules { modules = [ (onClickhouse [ "smind" "services" "haystack" ]) ]; }).config;
  unitText = config: name: config.systemd.units.${name}.text;
  # The system units whose text Haystack's store may change: its own, and the two that follow the system's accounts and
  # tmpfiles rules (the provider adds a system user and its state root's rule).
  systemChanged = lib.filter (name: !(systemClickhouse.systemd.units ? ${name}) || unitText systemClickhouse name != unitText system name) (builtins.attrNames system.systemd.units);
  # Provider sign-in (accounts.sso) on one service of each composition: Manure's of the system, Blabber's of the stack.
  signIn = {
    enable = true;
    providers.corp.oidc = { issuer = "https://id.example.org"; clientId = "files"; clientSecretFile = "/run/secrets/corp-secret"; };
    rules = [ { name = "everyone"; provider = "corp"; everyone = true; outcome = "review"; } ];
  };
  manureAccounts = sso: systemWith { manure = {
    users.owner = { type = "human"; login = "owner"; passwordHashFile = "/run/secrets/manure-owner"; admin = true; };
    accounts = { enable = true; keyFile = "/run/secrets/manure-accounts"; inherit sso; };
  }; };
  systemAccounts = manureAccounts { };
  systemSignIn = manureAccounts signIn;
  systemSignInOff = manureAccounts (signIn // { enable = false; });
  differing = config: lib.filter (name: !(config.systemd.units ? ${name}) || unitText config name != unitText systemAccounts name) (builtins.attrNames systemAccounts.systemd.units);
  blabberAccounts = sso: hm { smind.hm.services.agentic.blabber.accounts = { enable = true; inherit sso; }; };
  hmAccounts = blabberAccounts { };
  hmSignIn = blabberAccounts signIn;
  blabberOwn = [ "ivm-blabber" "ivm-blabber-migrate" "ivm-blabber-setup" ];
in
# Provider sign-in. Switched off, no unit of the system differs; switched on, Manure's two units do, each loading the
# secret (its migration runs the launcher with the service's credentials), and no other.
assert lib.all (a: !(lib.hasPrefix "smind.services" a.message)) (lib.filter (a: !a.assertion) systemSignIn.assertions);
assert differing systemSignInOff == [ ] && differing systemSignIn == [ "manure-migrate.service" "manure.service" ];
assert lib.all (name: lib.hasInfix "LoadCredential=sso-corp-client-secret:/run/secrets/corp-secret\n" (unitText systemSignIn name)) (differing systemSignIn);
# In the stack, Blabber's units and configuration differ and nothing of another service does.
assert lib.all (a: a.assertion) hmSignIn.assertions;
assert removeAttrs hmSignIn.systemd.user.services blabberOwn == removeAttrs hmAccounts.systemd.user.services blabberOwn;
assert lib.all (name: hmSignIn.systemd.user.services.${name} != hmAccounts.systemd.user.services.${name}) blabberOwn;
assert lib.all (name: hmJson hmSignIn name == hmJson hmAccounts name) names && hmJson hmSignIn "blabber" != hmJson hmAccounts "blabber";
assert (hmJson base "blabber").indexing == indexingDefaults;
assert (hmJson hmBlabberIndexing "blabber").indexing == indexingDefaults // { allowOptOut = true; };
assert lib.all (name: !(hmJson base name ? indexing)) names;
assert lib.all (name: base.smind.hm.services.agentic.${name}.indexing == indexingDefaults) [ "haystack" "manure" ];
assert (hmJson hmIndexing "haystack").indexing == { allowOptIn = true; };
assert (hmJson hmIndexing "manure").indexing == { allowOptOut = true; };
assert (hmJson hmIndexing "chronicle").indexing == enabledFlags // { annotationContinuations = true; };
assert lib.all (name: lib.getAttrs (builtins.attrNames indexingDefaults) system.smind.services.${name}.indexing == indexingDefaults) names;
assert !(builtins.tryEval (systemWith { haystack.indexing.allowOptIn = "true"; }).smind.services.haystack.indexing.allowOptIn).success;
assert !(builtins.tryEval (hm { smind.hm.services.agentic.manure.indexing.defaultEnabled = null; }).smind.hm.services.agentic.manure.indexing.defaultEnabled).success;
assert lib.all (a: a.assertion) base.assertions;
assert lib.filter (name: lib.hasSuffix "-postgres" name) (builtins.attrNames serviceUnits)==["ponygirls-postgres"];
assert sameUnit "ponygirls-postgres" && sameUnit "ponygirls-database-manure" && sameUnit "ivm-manure" && sameUnit "chronicle";
assert sameUnit "ponygirls-database-blabber" && sameUnit "ivm-blabber-setup" && sameUnit "ivm-blabber" && sameUnit "ivm-blabber-migrate";
assert serviceUnits.ponygirls-postgres==disabled.systemd.user.services.ponygirls-postgres;
assert lib.all (name: serviceUnits."ponygirls-database-${name}"==disabled.systemd.user.services."ponygirls-database-${name}") ["haystack" "manure" "chronicle" "blabber"];
assert !(disabled.systemd.user.services?ivm-blabber) && !(disabled.systemd.user.services?ivm-blabber-migrate) && !(disabled.systemd.user.services?ivm-blabber-setup);
assert serviceUnits.ivm-haystack.Unit.Requires==["ivm-haystack-migrate.service"];
assert serviceUnits.ivm-manure.Unit.Requires==["ivm-manure-migrate.service"];
assert serviceUnits.ivm-blabber-migrate.Unit.Requires==["ivm-blabber-setup.service" "ponygirls-database-blabber.service"];
assert serviceUnits.ivm-blabber.Unit.Requires==["ivm-blabber-setup.service" "ivm-blabber-migrate.service"];
assert !(serviceUnits.ivm-blabber.Service?SuccessExitStatus) && !(serviceUnits.ivm-blabber-migrate.Service?SuccessExitStatus);
assert serviceUnits.chronicle-migrate.Unit.Requires==["ponygirls-database-chronicle.service"];
assert !(builtins.elem "embedding.service" serviceUnits.chronicle-migrate.Unit.After);
assert !(serviceUnits.ponygirls-postgres.Unit?PartOf);
assert system.services.postgresql.enable;
# Actual stock custom-dataDir hardening mounts before ExecStartPre. Only the
# existing managed root can be mandatory; init itself must create absent data
# and its marker/socket without adopting an unmarked preexisting directory.
assert system.systemd.services.postgresql.serviceConfig.ReadWritePaths==[system.ponygirls.servicePostgres.stateDirectory];
assert system.systemd.services.postgresql.serviceConfig.ProtectSystem=="strict";
assert !(builtins.any (rule: lib.hasPrefix "d ${system.ponygirls.servicePostgres.stateDirectory}/data " rule) system.systemd.tmpfiles.rules);
assert !(system.systemd.services?ponygirls-postgres);
assert system.systemd.services.haystack-setup.requires==["ponygirls-database-haystack.service"];
assert system.systemd.services.manure-migrate.requires==["ponygirls-database-manure.service"];
assert system.systemd.services.chronicle-migrate.requires==["ponygirls-database-chronicle.service"];
assert system.systemd.services.manure.requires==["manure-migrate.service"];
assert system.systemd.services.chronicle.requires==["chronicle-migrate.service"];
# Manure IOApp TERM may return 143 after its shutdown hooks; these serve-only
# declarations must not relax migrations or SIGKILL/fatal exits.
assert serviceUnits.ivm-manure.Service.SuccessExitStatus==[143];
assert system.systemd.services.manure.serviceConfig.SuccessExitStatus==[143];
assert !(serviceUnits.ivm-manure-migrate.Service?SuccessExitStatus);
assert !(system.systemd.services.manure-migrate.serviceConfig?SuccessExitStatus);
assert lib.all (status: !(builtins.elem status serviceUnits.ivm-manure.Service.SuccessExitStatus)) [1 137 "SIGKILL"];
assert lib.all (status: !(builtins.elem status system.systemd.services.manure.serviceConfig.SuccessExitStatus)) [1 137 "SIGKILL"];
assert !(serviceUnits.ivm-haystack.Service?SuccessExitStatus);
assert !(system.systemd.services.haystack.serviceConfig?SuccessExitStatus);
# Separately reproduced on the actual Chronicle native PID + pinned classifier.
assert system.systemd.services.chronicle.serviceConfig.SuccessExitStatus==[143];
assert !(system.systemd.services.chronicle-migrate.serviceConfig?SuccessExitStatus);
assert lib.all (status: !(builtins.elem status system.systemd.services.chronicle.serviceConfig.SuccessExitStatus)) [1 137 "SIGKILL"];
assert !(serviceUnits.chronicle-migrate.Service?SuccessExitStatus);
assert serviceUnits.chronicle.Service.SuccessExitStatus==[143]; # Preexisting Chronicle HM policy remains unchanged.
# Haystack on ClickHouse, Home Manager: its migrate unit requires the ClickHouse key's readiness unit and nothing of
# PostgreSQL, its dump and timer are gone, and every other unit of the composition is the unit it was.
assert lib.all (a: a.assertion) hmClickhouse.assertions;
assert hmClickhouseUnits.ivm-haystack-migrate.Unit.Requires==[ clickhouseKey ] && hmClickhouseUnits.ivm-haystack.Unit.Requires==["ivm-haystack-migrate.service"];
assert !(hmClickhouseUnits?ivm-haystack-backup) && !(hmClickhouse.systemd.user.timers?ivm-haystack-backup) && serviceUnits?ivm-haystack-backup;
assert removeAttrs hmClickhouseUnits (haystackOwn ++ clickhouseOwn)==removeAttrs serviceUnits haystackOwn;
assert lib.all (name: hmClickhouseUnits?${name}) clickhouseOwn && hmClickhouseUnits.ponygirls-database-haystack==serviceUnits.ponygirls-database-haystack;
assert (hmJson hmClickhouse "haystack").storage=="clickhouse" && !((hmJson hmClickhouse "haystack")?database)
  && (hmJson hmClickhouse "haystack").clickhouse=={ url="http://127.0.0.1:18123"; database="haystack"; user="haystack"; passwordFile="/run/secrets/haystack-clickhouse"; };
assert hmJson hmClickhouse "manure"==hmJson base "manure" && hmJson hmClickhouse "blabber"==hmJson base "blabber" && hmJson hmClickhouse "chronicle"==hmJson base "chronicle";
# Haystack's package changes neither provider's units, nor another service's.
assert lib.all (name: hmClickhouseChanged.systemd.user.services.${name}==hmClickhouseUnits.${name}) (clickhouseOwn ++ [ "ponygirls-postgres" "ponygirls-database-manure" "ivm-manure" "chronicle" "ivm-blabber" ]);
assert hmClickhouseChanged.systemd.user.services.ivm-haystack!=hmClickhouseUnits.ivm-haystack;
# NixOS: set-up requires the key's unit; the other services' units have the text they had.
# (A whole system without a boot loader fails assertions of its own: the services' and the providers' are read here.)
assert lib.all (a: !(lib.hasPrefix "smind.services" a.message || lib.hasInfix "ClickHouse" a.message || lib.hasInfix "PostgreSQL" a.message)) (lib.filter (a: !a.assertion) systemClickhouse.assertions);
assert systemClickhouse.systemd.services.haystack-setup.requires==[ clickhouseKey ] && systemClickhouse.systemd.services.haystack-setup.after==[ clickhouseKey ];
assert systemClickhouse.systemd.services.haystack.requires==["haystack-setup.service"];
assert systemClickhouse.systemd.services.haystack-setup.serviceConfig.LoadCredential==systemClickhouse.systemd.services.haystack.serviceConfig.LoadCredential;
assert systemClickhouse.systemd.services.manure-migrate.requires==["ponygirls-database-manure.service"] && systemClickhouse.systemd.services.chronicle-migrate.requires==["ponygirls-database-chronicle.service"];
assert systemClickhouse.services.postgresql.enable && systemClickhouse.systemd.units?"ponygirls-database-haystack.service";
assert system.systemd.units?"haystack-backup.service" && system.systemd.units?"haystack-backup.timer";
assert systemChanged==[ "dbus-broker.service" "haystack-backup.service" "haystack-backup.timer" "haystack-setup.service" "haystack.service" "systemd-tmpfiles-resetup.service" ];
assert lib.all (name: systemClickhouse.systemd.units?"${name}.service") clickhouseOwn;
pkgs.runCommand "shared-three-service-provider-module-composition" { nativeBuildInputs = [ pkgs.jq ]; } ''
  manureTemplate() { sed -nE 's/^[[:blank:]]*TEMPLATE=([^ ]+).*$/\1/p' "$1"; }
  jq -e 'has("indexing") | not' ${systemCommand system "haystack"}
  jq -e 'has("indexing") | not' "$(manureTemplate ${systemCommand system "manure"})"
  jq -e '.indexing == {defaultEnabled:false,allowOptIn:true,allowOptOut:true}' ${systemCommand systemIndexing "haystack"}
  # Haystack's store: PostgreSQL's file names no store; ClickHouse's names it, its section and no `database`.
  jq -e '(has("storage") or has("clickhouse") | not) and .database.passwordFile == "$CREDENTIALS_DIRECTORY/database-password"' ${systemCommand system "haystack"}
  jq -e '.storage == "clickhouse" and (has("database") | not) and .clickhouse == {url:"http://127.0.0.1:18123",database:"haystack",user:"haystack",passwordFile:"$CREDENTIALS_DIRECTORY/clickhouse-password"}' ${systemCommand systemClickhouse "haystack"}
  jq -e --slurpfile before ${systemCommand system "haystack"} 'del(.storage, .clickhouse) == ($before[0] | del(.database))' ${systemCommand systemClickhouse "haystack"}
  jq -e '.indexing == {defaultEnabled:false,allowOptIn:true,allowOptOut:true}' "$(manureTemplate ${systemCommand systemIndexing "manure"})"
  jq -e '.indexing == {defaultEnabled:false,allowOptIn:true,allowOptOut:true,annotationSessions:2,embeddingRequests:8,embeddingBatchSize:16,annotationContinuations:true}' ${systemCommand systemIndexing "chronicle"}
  touch "$out"
''
