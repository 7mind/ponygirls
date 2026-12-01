# Haystack's NixOS module with `storage = "clickhouse"`, beside the PostgreSQL rendering of haystack-nixos-eval (the
# flake's check, which evaluates this file): what the units and the configuration become, and what the options refuse.
# Pure evaluation; the configurations' JSON is read by haystack-store-renderings-test.py in the check's build. No
# systemd and no server: those are haystack-module-config (the native check-config) and haystack-clickhouse-vm.
{ pkgs, nixpkgs, haystackModule }:
let
  inherit (pkgs) lib;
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
    retrieval.embedding = {
      operationUrl = "http://127.0.0.1:8081/v1/embeddings"; model = "fixture-embedding"; revision = "fixture-v1"; dimensions = 384; sendDimensions = false;
      documentPrefix = "passage: "; queryPrefix = "query: "; normalization = "cosine"; credentialFile = "/run/secrets/embedding-key";
      deadlineMs = 30000; maxResponseBytes = 1048576; maxBatch = 16; maxInputBytes = 16384; maxRequestBytes = 1048576;
    };
    indexing.allowOptIn = true;
  };
  units = config: config.systemd.services;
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
  connection = { url = "http://127.0.0.1:18123"; database = "haystack"; user = "haystack"; passwordFile = "/run/secrets/haystack-clickhouse"; readinessUnit = keyUnit; };
  selecting = change: stubbed { storage = "clickhouse"; clickhouse = connection // change; };
  refused = needle: config: lib.any (lib.hasInfix needle) (failures config);
  typeRefused = value: !(builtins.tryEval (builtins.deepSeq value value)).success;
  section = config: config.smind.services.haystack.clickhouse;
  # The server's rule for the URL (haystack.Config with Endpoint.validate); haystack-module-config gives the same
  # table to the native check-config.
  values = import ./haystack-clickhouse-values.nix;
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
    # No backup of a ClickHouse store: neither the unit nor its timer, and a warning that says what a cold copy needs.
    no-backup = !(units onClickhouse ? haystack-backup) && !(onClickhouse.systemd.timers ? haystack-backup) && onClickhouse.smind.services.haystack.backup.enable;
    backup-warning = lib.any (warning: lib.hasPrefix "smind.services.haystack: storage = \"clickhouse\"" warning && lib.hasInfix "cold copy" warning
      && lib.hasInfix "ponygirls-clickhouse.service" warning && lib.hasInfix "state root" warning
      # What to start after the copy: the service's unit, since the server's alone brings it not back.
      && lib.hasInfix "then start haystack.service, which starts the key's unit and the server through Requires" warning) onClickhouse.warnings;
    # A whole system carries assertions of its own that a host without a boot loader fails: the module's and the
    # provider's are the ones read here.
    valid = lib.all (config: lib.filter (message: lib.hasPrefix "smind.services.haystack" message || lib.hasInfix "ClickHouse" message) (failures config) == [ ])
      [ onClickhouse withDatabase onPostgresql alone external everything ];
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
    accepts-types = lib.all (member: lib.all (value: !(memberRefused member value) && failures (selecting { ${member} = value; }) == [ ]) values.${member}.admitted) [ "database" "user" "startWaitMs" ]
      && lib.all (change: !(typeRefused (section (selecting change))) && failures (selecting change) == [ ]) [ { passwordFile = null; } { readinessUnit = null; } ];
  };
in
{
  checked = lib.mapAttrsToList (name: passed: if passed then name else throw "haystack-nixos-eval: the ClickHouse case ${name} failed") cases;
  # For haystack-store-renderings-test.py.
  renderings = lib.mapAttrs (_: rendered) selections;
  # For haystack-module-config: each configuration with the credentials its unit loads.
  native = lib.mapAttrs (_: config: { configuration = rendered config; credentials = credentials config; }) (selections // { inherit everything; });
  expected = {
    passwordFile = "$CREDENTIALS_DIRECTORY/clickhouse-password";
    databasePasswordFile = "$CREDENTIALS_DIRECTORY/database-password";
    clickhouse = { url = "http://127.0.0.1:18123"; database = "haystack"; user = "haystack"; };
    external = { url = "https://clickhouse.example.net:8443"; database = "Haystack_1"; user = "haystack reader"; startWaitMs = 30000; };
  };
}
