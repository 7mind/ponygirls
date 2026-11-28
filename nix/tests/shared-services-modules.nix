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
          annotation={ endpoint="http://127.0.0.1:8080/chat";model="annotation";revision="fixture-v1";credentialFile="/run/secrets/annotation";requestPolicy="strict-json-schema"; };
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
in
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
assert !(serviceUnits?ivm-postgres) && !(serviceUnits?chronicle-postgres);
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
pkgs.runCommand "shared-three-service-provider-module-composition" { nativeBuildInputs = [ pkgs.jq ]; } ''
  manureTemplate() { sed -nE 's/^[[:blank:]]*TEMPLATE=([^ ]+).*$/\1/p' "$1"; }
  jq -e 'has("indexing") | not' ${systemCommand system "haystack"}
  jq -e 'has("indexing") | not' "$(manureTemplate ${systemCommand system "manure"})"
  jq -e '.indexing == {defaultEnabled:false,allowOptIn:true,allowOptOut:true}' ${systemCommand systemIndexing "haystack"}
  jq -e '.indexing == {defaultEnabled:false,allowOptIn:true,allowOptOut:true}' "$(manureTemplate ${systemCommand systemIndexing "manure"})"
  jq -e '.indexing == {defaultEnabled:false,allowOptIn:true,allowOptOut:true,annotationSessions:2,embeddingRequests:8,embeddingBatchSize:16,annotationContinuations:true}' ${systemCommand systemIndexing "chronicle"}
  mkdir "$out"
  printf '%s\n' 'Actual HM+NixOS three-service modules (and Blabber on Home Manager): one provider, independent database/migration units, model-independent migrations, app-disable/provider retention and unrelated-package restart identity.' > "$out/scope"
''
