{ pkgs, chronicleModule }:
let
  inherit (pkgs) lib;
  server = pkgs.writeShellScriptBin "chronicle-server" ''
    set -euo pipefail
    test "$1" = password-hash
    printf 'fixture-hash:'
    ${pkgs.coreutils}/bin/sha256sum
  '';
  evaluate = extra: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ ./user-services-stub.nix chronicleModule extra ];
  }).config;
  disabled = evaluate { };
  fixture = {
    smind.hm.services.chronicle = {
      enable = true;
      package = server;
      stateDirectory = "/fixture/chronicle";
      unitPrefix = "custom-archive";
      setupDependencies = [ "external-secrets.service" ];
      serverDependencies = [ "embedding.service" ];
      restartTriggers = [ "/fixture/revision" ];
      passwords.alice = { passwordFile = "/fixture/password"; revisionFile = "/fixture/revision"; };
      database = { passwordFile = "/fixture/database-password"; port = 25433; readinessUnit = "ponygirls-database-chronicle.service"; restartTriggers = [ "/fixture/db-revision" ]; };
      settings = {
        listenHost = "127.0.0.1";
        listenPort = 47330;
        maxBodyBytes = 8388608;
        allowedOrigin = "https://archive.example.net";
        users = [{ id = "alice"; login = "alice"; enabled = true; passwordHashFile = "/fixture/chronicle/credentials/alice.pbkdf2"; }];
      };
    };
    systemd.user.services.embedding.Service.ExecStart = "${pkgs.coreutils}/bin/true";
  };
  cfg = evaluate fixture;
  services = cfg.systemd.user.services;
  rendered = cfg.lib.ponygirls.chronicleServer.serverConfig;
  invalid = evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.database.passwordFile = "/nix/store/secret"; });
  storeRoot = evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.stateDirectory = "/nix/store"; });
  invalidSettings = evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.settings.jdbcUrl = "ignored"; });
  badListener = evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.settings.listenHost = "0.0.0.0"; });
  # `settings.embedding` is the server's own block, of either kind (declared: the identity's keys; reported:
  # manifestUrl in their place). The module has no option of it: it writes the block as given, and the server reads it.
  embeddingAccess = { endpoint = "http://127.0.0.1:8001/v1/embeddings"; credentialFile = "/fixture/embedding-key"; timeoutSeconds = 60; maxResponseBytes = 4194304; };
  embeddingBlocks = {
    declared = embeddingAccess // { model = "embedding-model"; revision = "test-v1"; dimensions = 768; sendDimensions = false; queryPrefix = "query: "; documentPrefix = "document: "; };
    reported = embeddingAccess // { manifestUrl = "http://127.0.0.1:8001/v1/embeddings/manifest"; };
  };
  withEmbedding = embedding: evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.settings = { inherit embedding; }; });
  # A deployment may give the value of the NixOS module's embedding option here. For a declared block that value holds
  # `manifestUrl = null`, which the server would take for a stated key: the file is the one of before that option
  # existed. (The NixOS module alone, for its option's value: what it defines of other modules' options is not read.)
  systemEmbedding = (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ (import ../nixos/chronicle.nix { mkChroniclePackage = { pkgs }: server; }) {
      _module.check = false;
      smind.services.chronicle.embedding = { endpoint = "http://127.0.0.1:8001/v1/embeddings"; model = "embedding-model"; revision = "test-v1"; credentialFile = "/fixture/embedding-key"; dimensions = 768; queryPrefix = "query: "; documentPrefix = "document: "; };
    } ];
  }).config.smind.services.chronicle.embedding;
  forwarded = withEmbedding systemEmbedding;
  forwardedBlock = ''{"credentialFile":"/fixture/embedding-key","dimensions":768,"documentPrefix":"document: ","endpoint":"http://127.0.0.1:8001/v1/embeddings","maxResponseBytes":4194304,"model":"embedding-model","queryPrefix":"query: ","revision":"test-v1","sendDimensions":false,"timeoutSeconds":60}'';
  badName = evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.passwords."../escape" = { passwordFile = "/fixture/password"; revisionFile = "/fixture/revision"; }; });
  scripts = {
    setup = services.custom-archive-setup.Service.ExecStart;
  };
in
assert disabled.systemd.user.services == { } && disabled.systemd.user.timers == { };
assert lib.all (a: a.assertion) cfg.assertions;
assert lib.any (a: !a.assertion) invalid.assertions;
assert lib.any (a: !a.assertion) storeRoot.assertions;
assert lib.any (a: !a.assertion) invalidSettings.assertions;
assert lib.any (a: !a.assertion) badName.assertions;
assert lib.any (a: !a.assertion) badListener.assertions;
assert lib.hasInfix "client_max_body_size 8388608;" cfg.lib.ponygirls.chronicleServer.proxyLocations;
assert lib.hasInfix "proxy_pass http://127.0.0.1:47330;" cfg.lib.ponygirls.chronicleServer.proxyLocations;
assert lib.hasInfix "limit_req_zone" cfg.lib.ponygirls.chronicleServer.proxyHttpConfig;
assert rendered.value.jdbcUrl == "jdbc:postgresql://127.0.0.1:25433/chronicle";
assert rendered.value.databaseUser == "chronicle";
assert rendered.value.databasePasswordFile == "/fixture/database-password";
assert rendered.value.users == fixture.smind.hm.services.chronicle.settings.users;
assert !(rendered.value ? embedding);
assert lib.all (block: let config = withEmbedding block; in lib.all (a: a.assertion) config.assertions
  && config.lib.ponygirls.chronicleServer.serverConfig.value == rendered.value // { embedding = block; }) (builtins.attrValues embeddingBlocks);
assert systemEmbedding.manifestUrl == null && lib.all (a: a.assertion) forwarded.assertions;
assert builtins.toJSON forwarded.lib.ponygirls.chronicleServer.serverConfig.value.embedding == forwardedBlock;
assert builtins.removeAttrs forwarded.lib.ponygirls.chronicleServer.serverConfig.value [ "embedding" ] == rendered.value;
# Only that key and only when it is null: a null of another key is written as given.
assert (withEmbedding (embeddingBlocks.declared // { manifestUrl = null; sendDimensions = null; })).lib.ponygirls.chronicleServer.serverConfig.value.embedding == embeddingBlocks.declared // { sendDimensions = null; };
assert services.custom-archive-setup.Unit.Wants == [ "external-secrets.service" ];
assert !(services.custom-archive-setup.Unit ? Requires);
assert services.custom-archive.Unit.Requires == [ "custom-archive-migrate.service" "embedding.service" ];
assert services.custom-archive-migrate.Unit.Requires == [ "ponygirls-database-chronicle.service" ];
assert rendered.value.databaseLimits == { maxConnections = 8; maxQueued = 32; queueTimeoutMs = 5000; connectTimeoutMs = 5000; statementTimeoutMs = 30000; lockTimeoutMs = 35000; idleTransactionTimeoutMs = 60000; socketTimeoutMs = 35000; };
assert !(services.custom-archive.Unit ? PartOf);
assert !cfg.ponygirls.servicePostgres.enable;
assert services.custom-archive-backup.Unit.Requires == [ "ponygirls-database-chronicle.service" ];
assert cfg.systemd.user.timers.custom-archive-backup.Timer.Persistent;
assert builtins.elem "/fixture/revision" services.custom-archive.Unit.X-Restart-Triggers;
assert builtins.elem cfg.xdg.configFile."systemd/user/embedding.service".source services.custom-archive.Unit.X-Restart-Triggers;
pkgs.runCommand "chronicle-hm-server" {
  nativeBuildInputs = [ pkgs.bash pkgs.coreutils ];
} ''
  set -euo pipefail
  mkdir -p "$TMPDIR/fixture"
  printf 'fixture-password\n' > "$TMPDIR/fixture/password"
  printf 'revision-1\n' > "$TMPDIR/fixture/revision"
  printf 'database-password\n' > "$TMPDIR/fixture/database-password"
  ${lib.concatStrings (lib.mapAttrsToList (name: script: ''
    substitute ${script} ${name} --replace-fail /fixture "$TMPDIR/fixture"
  '') scripts)}
  bash setup
  mode=$(stat -c %a "$TMPDIR/fixture/chronicle/credentials")
  test "$mode" = 700
  first=$(cat "$TMPDIR/fixture/chronicle/credentials/alice.pbkdf2")
  test -n "$first"
  bash setup
  unchanged=$(cat "$TMPDIR/fixture/chronicle/credentials/alice.pbkdf2")
  test "$unchanged" = "$first"
  printf 'next-password\n' > "$TMPDIR/fixture/password"
  printf 'revision-2\n' > "$TMPDIR/fixture/revision"
  bash setup
  rotated=$(cat "$TMPDIR/fixture/chronicle/credentials/alice.pbkdf2")
  test -n "$rotated"
  test "$rotated" != "$first"
  echo 'PASS: consumer inertness, explicit database readiness graph, no hidden cluster, runtime credential preservation'
  touch "$out"
''
