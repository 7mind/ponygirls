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
  # `settings.accounts` is the server's own block, provider sign-in in it: the module has no option of it and writes it
  # as given, and the shared account assertions hold for a block with it as for one without.
  accountsBlock = { enabled = true; keyFile = "/fixture/accounts-key"; };
  signInBlock = { origin = "https://archive.example.net"; providers = [ { name = "corp"; kind = "oidc"; enabled = true; label = "Acme"; settings = { issuer = "https://id.example.org"; clientId = "archive"; clientSecretFile = "/fixture/corp-secret"; }; } ]; rules = [ ]; };
  withAccounts = accounts: evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.settings = {
    inherit accounts;
    users = [ { id = "alice"; login = "alice"; enabled = true; admin = true; passwordHashFile = "/fixture/chronicle/credentials/alice.pbkdf2"; identities = [ { provider = "corp"; subject = "alice"; } ]; } ];
  }; });
  accountsOnly = withAccounts accountsBlock;
  signedIn = withAccounts (accountsBlock // { sso = signInBlock; });
  badName = evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.passwords."../escape" = { passwordFile = "/fixture/password"; revisionFile = "/fixture/revision"; }; });
  scripts = {
    setup = services.custom-archive-setup.Service.ExecStart;
  };
  # Hosting on a native store (MongoDB, ClickHouse): rendered and ordered in spite of the release veto, which is the one
  # refusal of a valid deployment; PostgreSQL's files are the ones of before.
  native = import ../lib/chronicle-native-store.nix { inherit lib; };
  context = "smind.hm.services.chronicle";
  # Each store's expectation, written beside its leaf and not read from it: the release veto a valid deployment meets.
  expect = { mongodb = import ./chronicle-mongodb-expect.nix; clickhouse = import ./chronicle-clickhouse-expect.nix; };
  vetoesOf = store: lib.optional expect.${store}.vetoed (native.vetoMessage context store);
  optionsOf = c: c.smind.hm.services.chronicle;
  withoutDatabase = fixture // { smind.hm.services.chronicle = builtins.removeAttrs fixture.smind.hm.services.chronicle [ "database" ]; };
  stores = {
    mongodb = { storage = "mongodb"; mongodb = { hosts = [ "127.0.0.1:27017" ]; replicaSet = "rs0"; database = "chronicle"; readinessUnit = "mongodb.service"; }; };
    clickhouse = { storage = "clickhouse"; clickhouse = { url = "http://127.0.0.1:18123"; database = "chronicle"; user = "chronicle"; readinessUnit = "clickhouse.service"; }; };
  };
  mongodbLogin = { user = "chronicle"; passwordFile = "/fixture/synthetic-mongodb-password"; authSource = "admin"; };
  nativeEval = store: embedding: extra: evaluate (lib.recursiveUpdate (lib.recursiveUpdate withoutDatabase {
    smind.hm.services.chronicle = stores.${store} // { search.indexDeadlineMs = 5000; settings.embedding = embedding; };
  }) extra);
  nativeFixture = store: nativeEval store embeddingBlocks.declared;
  nativeWith = store: edit: nativeFixture store { smind.hm.services.chronicle = edit; };
  mongoHm = nativeWith "mongodb" { };
  clickhouseHm = nativeWith "clickhouse" { };
  failing = c: map (a: a.message) (lib.filter (a: !a.assertion) c.assertions);
  # What a bad edit is refused by beyond what its valid base is refused by (the release veto).
  additional = bad: base: lib.subtractLists (failing base) (failing bad);
  valueOf = c: c.lib.ponygirls.chronicleServer.serverConfig.value;
  fileOf = c: toString c.lib.ponygirls.chronicleServer.serverConfig;
  rendersNothing = c: !(builtins.tryEval (builtins.deepSeq (fileOf c) true)).success;
  unitsOf = c: lib.mapAttrs (_: f: toString f.source) c.xdg.configFile;
  explicitPostgres = evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.storage = "postgresql"; });
  rawPostgres = evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.settings.storage = "postgresql"; });
  smuggled = word: evaluate (lib.recursiveUpdate fixture { smind.hm.services.chronicle.settings.storage = word; });
  otherReadiness = nativeWith "mongodb" { mongodb.readinessUnit = "other-mongodb.service"; };
  waitedMongo = nativeWith "mongodb" { mongodb.startWaitMs = 30000; };
  mongoLogin = nativeWith "mongodb" { mongodb.login = mongodbLogin; };
  filesystemMongo = nativeWith "mongodb" { files.placement = "filesystem"; };
  renamedFilesystem = nativeWith "mongodb" { files = { placement = "filesystem"; directory = "bytes"; }; };
  filesystemClickhouse = nativeWith "clickhouse" { files.placement = "filesystem"; };
  rawJdbc = nativeFixture "mongodb" { smind.hm.services.chronicle.settings.jdbcUrl = "jdbc:postgresql://127.0.0.1:5432/other"; };
  rawSelector = nativeFixture "mongodb" { smind.hm.services.chronicle.settings.storage = "mongodb"; };
  rawEndpoint = nativeFixture "mongodb" { smind.hm.services.chronicle.settings.clickhouse = { url = "http://127.0.0.1:18123"; database = "x"; user = "y"; }; };
  rawPlacement = nativeFixture "mongodb" { smind.hm.services.chronicle.settings.data_dir = "/elsewhere"; };
  rawSearch = nativeFixture "mongodb" { smind.hm.services.chronicle.settings.search = { index = "legacy"; }; };
  withNativeEmbedding = store: embedding: nativeEval store embedding { };
  declaredWithout = key: builtins.removeAttrs embeddingBlocks.declared [ key ];
in
assert disabled.systemd.user.services == { } && disabled.systemd.user.timers == { };
assert lib.all (a: a.assertion) cfg.assertions;
assert lib.all (a: a.assertion) accountsOnly.assertions && lib.all (a: a.assertion) signedIn.assertions;
assert signedIn.lib.ponygirls.chronicleServer.serverConfig.value.accounts == accountsBlock // { sso = signInBlock; };
assert builtins.removeAttrs signedIn.lib.ponygirls.chronicleServer.serverConfig.value [ "accounts" ] == builtins.removeAttrs accountsOnly.lib.ponygirls.chronicleServer.serverConfig.value [ "accounts" ];
assert lib.any (a: !a.assertion) (withAccounts { enabled = false; signup.enabled = true; sso = signInBlock; }).assertions;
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
# PostgreSQL: the explicit selection is the implicit one, unit file for unit file (the timer among them) and script for
# script; a raw settings.storage of postgresql still passes, and a raw native selector is refused and builds nothing.
assert unitsOf explicitPostgres == unitsOf cfg && fileOf explicitPostgres == fileOf cfg && lib.all (a: a.assertion) explicitPostgres.assertions;
assert lib.all (name: toString explicitPostgres.systemd.user.services.${name}.Service.ExecStart == toString services.${name}.Service.ExecStart) [ "custom-archive-setup" "custom-archive-migrate" "custom-archive" "custom-archive-backup" ];
assert lib.all (a: a.assertion) rawPostgres.assertions && valueOf rawPostgres == rendered.value // { storage = "postgresql"; };
assert lib.all (word: builtins.length (additional (smuggled word) cfg) == 1 && rendersNothing (smuggled word)) [ "mongodb" "clickhouse" ];
assert additional (smuggled "mongodb") cfg == additional (smuggled "clickhouse") cfg;
assert lib.all (a: a.assertion) (smuggled "memory").assertions && !(rendersNothing (smuggled "memory"));
# A valid deployment on either native store is refused by the release veto of that store, as its expectation says, and
# by nothing else.
assert failing mongoHm == vetoesOf "mongodb" && failing clickhouseHm == vetoesOf "clickhouse";
assert failing mongoLogin == failing mongoHm && failing waitedMongo == failing mongoHm && failing otherReadiness == failing mongoHm && failing renamedFilesystem == failing mongoHm;
# What the veto leaves of the graph: no migration and no dump (no timer), the server directly requires its setup and the
# readiness of the store, beside its own dependencies; the setup's dependencies and the restart sources stay.
assert lib.all (c: !(c.systemd.user.services ? custom-archive-migrate) && !(c.systemd.user.services ? custom-archive-backup) && c.systemd.user.timers == { }) [ mongoHm clickhouseHm filesystemMongo ];
assert lib.all (c: !(lib.any (name: lib.hasInfix "migrate" name || lib.hasInfix "backup" name) (builtins.attrNames c.xdg.configFile))) [ mongoHm clickhouseHm ];
assert mongoHm.systemd.user.services.custom-archive.Unit.Requires == [ "custom-archive-setup.service" (optionsOf mongoHm).mongodb.readinessUnit "embedding.service" ];
assert clickhouseHm.systemd.user.services.custom-archive.Unit.Requires == [ "custom-archive-setup.service" (optionsOf clickhouseHm).clickhouse.readinessUnit "embedding.service" ];
assert mongoHm.systemd.user.services.custom-archive.Unit.After == mongoHm.systemd.user.services.custom-archive.Unit.Requires;
assert mongoHm.systemd.user.services.custom-archive-setup.Unit == services.custom-archive-setup.Unit;
assert builtins.elem "/fixture/revision" mongoHm.systemd.user.services.custom-archive.Unit.X-Restart-Triggers && builtins.elem mongoHm.xdg.configFile."systemd/user/embedding.service".source mongoHm.systemd.user.services.custom-archive.Unit.X-Restart-Triggers;
assert builtins.elem mongoHm.xdg.configFile."systemd/user/custom-archive-setup.service".source mongoHm.systemd.user.services.custom-archive.Unit.X-Restart-Triggers;
assert !(lib.any (source: lib.hasInfix "migrate" (toString source)) mongoHm.systemd.user.services.custom-archive.Unit.X-Restart-Triggers);
# The readiness unit moves the ordering and nothing else; the wait moves its member and nothing else.
assert otherReadiness.systemd.user.services.custom-archive.Unit.Requires == [ "custom-archive-setup.service" "other-mongodb.service" "embedding.service" ];
assert fileOf otherReadiness == fileOf mongoHm && otherReadiness.systemd.user.services.custom-archive-setup == mongoHm.systemd.user.services.custom-archive-setup;
assert otherReadiness.systemd.user.services.custom-archive.Service == mongoHm.systemd.user.services.custom-archive.Service;
assert (valueOf waitedMongo).mongodb.startWaitMs == 30000 && builtins.removeAttrs (valueOf waitedMongo).mongodb [ "startWaitMs" ] == (valueOf mongoHm).mongodb && builtins.removeAttrs (valueOf waitedMongo) [ "mongodb" ] == builtins.removeAttrs (valueOf mongoHm) [ "mongodb" ];
assert fileOf waitedMongo != fileOf mongoHm && waitedMongo.systemd.user.services.custom-archive.Unit == mongoHm.systemd.user.services.custom-archive.Unit && waitedMongo.systemd.user.services.custom-archive-setup == mongoHm.systemd.user.services.custom-archive-setup;
# The section: only the selected store's, the login whole or absent, no PostgreSQL member, the file placement and the
# search members as the options say.
assert !(lib.any (key: (valueOf mongoHm) ? ${key}) [ "jdbcUrl" "databaseUser" "databasePasswordFile" "databaseLimits" "clickhouse" "data_dir" ]) && (valueOf mongoHm).storage == "mongodb" && !((valueOf clickhouseHm) ? mongodb);
assert (valueOf mongoLogin).mongodb == (valueOf mongoHm).mongodb // { inherit (mongodbLogin) user authSource passwordFile; } && builtins.removeAttrs (valueOf mongoLogin) [ "mongodb" ] == builtins.removeAttrs (valueOf mongoHm) [ "mongodb" ];
assert (valueOf filesystemMongo).files == "filesystem" && (valueOf filesystemMongo).data_dir == "${(optionsOf filesystemMongo).stateDirectory}/${(optionsOf filesystemMongo).files.directory}" && (valueOf mongoHm).files == "store";
assert builtins.removeAttrs (valueOf filesystemMongo) [ "files" "data_dir" ] == builtins.removeAttrs (valueOf mongoHm) [ "files" ] && (valueOf renamedFilesystem).data_dir != (valueOf filesystemMongo).data_dir;
assert (valueOf mongoHm).search == { index = "shared"; indexDeadlineMs = (optionsOf mongoHm).search.indexDeadlineMs; indexScan = "exact"; };
# Settings that carry a second authority for what the options write are refused, each by a refusal of its own beside the
# veto, and they are not written over.
assert lib.all (c: additional c mongoHm != [ ] && rendersNothing c) [ rawJdbc rawSelector rawEndpoint rawPlacement rawSearch ];
assert additional rawJdbc mongoHm != additional rawSelector mongoHm && additional rawSelector mongoHm == additional rawEndpoint mongoHm && additional rawPlacement mongoHm == additional rawSearch mongoHm && additional rawPlacement mongoHm != additional rawSelector mongoHm;
# The identity on a native store is declared whole: a reported, a mixed, a missing and an incomplete block each add one
# refusal; the block the NixOS option forwards, and one without sendDimensions, add none; the files are not blocked by it.
assert lib.all (embedding: builtins.length (additional (withNativeEmbedding "mongodb" embedding) mongoHm) == 1 && builtins.length (additional (withNativeEmbedding "clickhouse" embedding) clickhouseHm) == 1) [
  embeddingBlocks.reported
  (embeddingBlocks.declared // { manifestUrl = "http://127.0.0.1:8001/v1/embeddings/manifest"; })
  embeddingAccess
  (declaredWithout "revision")
  (declaredWithout "dimensions")
  (embeddingBlocks.declared // { sendDimensions = null; })
];
assert additional (withNativeEmbedding "mongodb" systemEmbedding) mongoHm == [ ] && additional (withNativeEmbedding "mongodb" (declaredWithout "sendDimensions")) mongoHm == [ ];
assert additional (withNativeEmbedding "mongodb" (embeddingBlocks.declared // { manifestUrl = null; })) mongoHm == [ ];
assert valueOf (withNativeEmbedding "mongodb" (embeddingBlocks.declared // { manifestUrl = null; })) == valueOf mongoHm;
# Under PostgreSQL both existing forms of identity keep passing.
assert lib.all (block: lib.all (a: a.assertion) (withEmbedding block).assertions) (builtins.attrValues embeddingBlocks);
# The native file placement: nothing for the store; a directory below the state directory otherwise, refused by name.
assert lib.all (name: let c = nativeWith "mongodb" { files = { placement = "filesystem"; directory = name; }; }; in builtins.length (additional c mongoHm) == 1 && rendersNothing c && failing (nativeWith "mongodb" { files.directory = name; }) == failing mongoHm)
  [ "../escape" "a/b" "." ".." ".hidden" "" "credentials" "backups" "with space" "/abs" ];
assert rendersNothing (nativeWith "mongodb" { files.placement = "filesystem"; stateDirectory = "/fixture/../elsewhere"; }) && rendersNothing (nativeWith "mongodb" { files.placement = "filesystem"; stateDirectory = "/fixture//chronicle"; });
assert builtins.length (additional (nativeWith "mongodb" { files.placement = "filesystem"; mongodb.login = mongodbLogin // { passwordFile = "/fixture/chronicle/uploads/synthetic-secret"; }; }) filesystemMongo) == 1;
# The credentials of the connection: complete or absent, runtime paths of their own, a URL without any; and nothing is
# built for a refused one.
assert lib.all (edit: let c = nativeWith "mongodb" edit; in builtins.length (additional c mongoHm) == 1 && rendersNothing c && !(lib.any (lib.hasInfix "synthetic-secret") (failing c))) [
  { mongodb.login = mongodbLogin // { passwordFile = "relative/synthetic-secret"; }; }
  { mongodb.login = mongodbLogin // { passwordFile = "/nix/store/synthetic-secret"; }; }
  { mongodb.login = mongodbLogin // { passwordFile = "/fixture/chronicle/credentials/synthetic-secret"; }; }
  { mongodb.hosts = [ "operator:synthetic-secret@127.0.0.1:27017" ]; }
  { mongodb.hosts = [ "127.0.0.1:27017/?authMechanismProperties=synthetic-secret" ]; }
];
assert lib.all (edit: let c = nativeWith "clickhouse" edit; in builtins.length (additional c clickhouseHm) == 1 && rendersNothing c && !(lib.any (lib.hasInfix "synthetic-secret") (failing c))) [
  { clickhouse.url = "http://operator:synthetic-secret@127.0.0.1:18123"; }
  { clickhouse.url = "http://127.0.0.1:18123/?password=synthetic-secret"; }
  { clickhouse.passwordFile = "relative/synthetic-secret"; }
  { clickhouse.passwordFile = "/nix/store/synthetic-secret"; }
];
assert rendersNothing (nativeWith "mongodb" { mongodb.login = builtins.removeAttrs mongodbLogin [ "authSource" ]; }) && rendersNothing (nativeWith "mongodb" { search.indexDeadlineMs = null; });
assert additional (nativeWith "mongodb" { mongodb.readinessUnit = null; }) mongoHm != [ ] && additional (nativeWith "mongodb" { mongodb.readinessUnit = "custom-archive.service"; }) mongoHm != [ ] && additional (nativeWith "mongodb" { mongodb.readinessUnit = "custom-archive-setup.service"; }) mongoHm != [ ];
assert builtins.length (additional (nativeWith "mongodb" { clickhouse = stores.clickhouse.clickhouse; }) mongoHm) == 1;
assert builtins.length (additional (nativeFixture "mongodb" { smind.hm.services.chronicle.database = { passwordFile = "/fixture/database-password"; readinessUnit = "ponygirls-database-chronicle.service"; }; }) mongoHm) == 1;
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
  # Native store hosting: the generated setup, run on disposable directories. Its walk of the ancestry starts at the
  # root of the file system; in the build sandbox that root is not the builder's to vouch for (it is root's, seen from the
  # builder's user namespace as another user's), so the walk of the copy that is run starts at the build directory. The store has no directory to make and no
  # dump directory (an existing one is left alone). A directory of the bytes is made private where the rendered file says
  # it is, made again unchanged, and refused, without a change, where it is of the wrong mode, a link, or below an
  # ancestor that others can write.
  ${lib.concatMapStrings (c: ''
    work="$TMPDIR/native-$RANDOM"
    mkdir -p "$work/fixture"
    printf 'fixture-password\n' > "$work/fixture/password"
    printf 'revision-1\n' > "$work/fixture/revision"
    substitute ${c.systemd.user.services.custom-archive-setup.Service.ExecStart} "$work/setup" --replace-fail /fixture "$work/fixture"${lib.optionalString ((valueOf c).files == "filesystem") " --replace-fail chronicle_base=/ \"chronicle_base=$TMPDIR\""}
    bash "$work/setup"
    test "$(stat -c %a "$work/fixture/chronicle/credentials")" = 700
    test ! -e "$work/fixture/chronicle/backups"
    ${lib.optionalString ((valueOf c).files == "store") ''
      test "$(find "$work/fixture/chronicle" -mindepth 1 -maxdepth 1 | wc -l)" = 1
      mkdir "$work/fixture/chronicle/backups"
      printf 'kept\n' > "$work/fixture/chronicle/backups/chronicle-old.dump"
      bash "$work/setup"
      test "$(cat "$work/fixture/chronicle/backups/chronicle-old.dump")" = kept
    ''}
    ${lib.optionalString ((valueOf c).files == "filesystem") ''
      root="$work/fixture${lib.removePrefix "/fixture" (valueOf c).data_dir}"
      test "$(stat -c %a "$root")" = 700
      test "$(find "$work/fixture/chronicle" -mindepth 1 -maxdepth 1 | wc -l)" = 2
      bash "$work/setup"
      test "$(stat -c %a "$root")" = 700
      chmod 755 "$root"
      if bash "$work/setup" 2>/dev/null; then echo "a directory of the wrong mode was accepted"; exit 1; fi
      test "$(stat -c %a "$root")" = 755
      chmod 700 "$root"
      rmdir "$root"
      ln -s "$work" "$root"
      if bash "$work/setup" 2>/dev/null; then echo "a symbolic link was accepted"; exit 1; fi
      test -L "$root"
      rm "$root"
      chmod 775 "$work/fixture/chronicle"
      if bash "$work/setup" 2>/dev/null; then echo "an ancestor that others can write was accepted"; exit 1; fi
      test ! -e "$root"
      chmod 700 "$work/fixture/chronicle"
    ''}
  '') [ mongoHm filesystemMongo renamedFilesystem filesystemClickhouse ]}
  echo 'PASS: consumer inertness, explicit database readiness graph, no hidden cluster, runtime credential preservation'
  touch "$out"
''
