# A service's store selection and its ClickHouse connection, for the services' modules of both families, beside
# service-database-options.nix (PostgreSQL's): the two options, what the server's own validation refuses of them that
# a module can know (the server is haystack.Config with ponygirls.clickhouse.Endpoint.validate), and their rendering.
# Connection consumer, never the server's ownership: a managed server is ponygirls.serviceClickhouse (nix/clickhouse),
# whose read-only `connections.KEY` is a value of the `clickhouse` option.
{ lib }:
let
  inherit (lib) mkOption types;
  postgresql = "postgresql";
  clickhouse = "clickhouse";
  # The server's rule for names it writes into statements unquoted (Endpoint.Identifier).
  identifier = "[A-Za-z_][A-Za-z0-9_]{0,63}";
  # The server admits what can be the value of an HTTP header: no control character and nothing beyond U+00FF, at most
  # 128 characters. Stricter here: visible ASCII and the space only, since a pattern of Nix sees bytes, not characters.
  userPattern = "[ -~]{1,128}";
  # The shared start wait's range (DatabaseWait, ClickHouseWait).
  minStartWaitMs = 1000;
  maxStartWaitMs = 3600000;
  maxPort = 65535;

  # The URL as java.net.URI reads it and Endpoint.validate admits it: scheme://host[:port][/] and nothing else.
  label = "[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?";
  alphaLabel = "[A-Za-z]([A-Za-z0-9-]*[A-Za-z0-9])?";
  octet = "0*(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])";
  ipv4 = "${octet}\\.${octet}\\.${octet}\\.${octet}";
  # One label, or several of which the last begins with a letter; a final dot is admitted.
  hostname = "(${label}|(${label}\\.)+${alphaLabel})\\.?";
  # Groups of one to four hexadecimal digits, "::" at most once, an IPv4 address in place of the last two groups:
  # sixteen bytes without "::" and fewer with it.
  ipv6 = text:
    let
      parts = lib.splitString "::" text;
      compressed = builtins.length parts == 2;
      groups = part: if part == "" then [ ] else lib.splitString ":" part;
      all = lib.concatMap groups parts;
      final = groups (lib.last parts);
      embedded = final != [ ] && builtins.match ipv4 (lib.last final) != null;
      hexadecimal = if embedded then lib.init all else all;
      bytes = 2 * builtins.length hexadecimal + (if embedded then 4 else 0);
    in builtins.length parts <= 2
      && lib.all (group: builtins.match "[0-9A-Fa-f]{1,4}" group != null) hexadecimal
      && (if compressed then bytes < 16 else bytes == 16);
  port = digits:
    let significant = builtins.head (builtins.match "0*([0-9]*)" digits);
    # No digits after the colon is no port; a port is 1 to 65535.
    in digits == "" || (significant != "" && builtins.stringLength significant <= 5 && lib.toInt significant <= maxPort);
  urlAdmitted = url:
    let
      whole = builtins.match "(http|https)://([^/?#@]*)/?" url;
      authority = builtins.elemAt whole 1;
      reference = builtins.match "\\[([0-9A-Fa-f:.]*)(%[A-Za-z0-9_.]+)?](:([0-9]*))?" authority;
      named = builtins.match "([A-Za-z0-9.-]+)(:([0-9]*))?" authority;
      portOf = match: index: let digits = builtins.elemAt match index; in digits == null || port digits;
    in whole != null && (
      if reference != null then ipv6 (builtins.head reference) && portOf reference 3
      else named != null && builtins.match "(${ipv4}|${hostname})" (builtins.head named) != null && portOf named 2);
  runtimePath = path: lib.hasPrefix "/" path && path != builtins.storeDir && !(lib.hasPrefix "${builtins.storeDir}/" path);
  managedKey = prefix: unit:
    if unit == null || !(lib.hasPrefix prefix unit && lib.hasSuffix ".service" unit) then null
    else lib.removeSuffix ".service" (lib.removePrefix prefix unit);
in
rec {
  inherit postgresql clickhouse;
  # Merged into a service's option set, beside `database`.
  options = {
    storage = mkOption {
      type = types.enum [ postgresql clickhouse ];
      default = postgresql;
      description = ''
        The store the service keeps its state in: "postgresql" (the `database` options) or "clickhouse" (the
        `clickhouse` options). The selected store's options are required, and the service's units are ordered after
        and require that store's readinessUnit. The other store's options may be set too: they are then rendered into
        the same configuration file (the migration between the stores reads both) and the service does not use them.
        Changing the value moves no data.
      '';
    };
    clickhouse = mkOption {
      default = null;
      description = ''
        The ClickHouse store: the HTTP interface of one self-hosted, non-replicated server, a database on it that
        exists, and a user that may create tables and read and write in it. For a managed server set it to
        `config.ponygirls.serviceClickhouse.connections.<key>` (nix/clickhouse). Required when storage is
        "clickhouse". Null: no ClickHouse section is rendered.
      '';
      type = types.nullOr (types.submodule { options = {
        url = mkOption {
          type = types.str;
          example = "http://127.0.0.1:18123";
          description = "The server's HTTP interface: http or https, a host and optionally a port, nothing else. No user information, path, query or fragment: the password comes from passwordFile, never from the URL.";
        };
        database = mkOption {
          type = types.strMatching identifier;
          description = "The database every statement runs in. It must exist: the service creates its tables, never a database. A name of letters, digits and underscores, at most 64 characters.";
        };
        user = mkOption {
          type = types.strMatching userPattern;
          description = "Who asks; the name travels in an HTTP header. At most 128 characters of visible ASCII (the server also admits U+00A0 to U+00FF, which this option does not).";
        };
        passwordFile = mkOption {
          type = types.nullOr types.str;
          default = null;
          description = "Absolute private runtime file with the user's password, never Nix store contents: one line of visible ASCII (it travels in an HTTP header), read for every statement. Null: a user without a password.";
        };
        startWaitMs = mkOption {
          type = types.nullOr (types.ints.between minStartWaitMs maxStartWaitMs);
          default = null;
          description = "How long a start waits for the server to accept statements (null: the server's 120 s).";
        };
        readinessUnit = mkOption {
          type = types.nullOr types.str;
          default = null;
          description = "The unit after which the database exists and the user signs in with passwordFile (not the server's daemon and not another application). null only for an independently provisioned external server.";
        };
      }; });
    };
  };
  selected = cfg: cfg.storage == clickhouse;
  # The selected store's readiness unit, if it names one.
  readiness = cfg:
    let section = if selected cfg then cfg.clickhouse else cfg.database;
    in lib.optional (section != null && section.readinessUnit != null) section.readinessUnit;
  # Both stores' readiness units, PostgreSQL's first, for what reads both sections (the migration between the stores).
  bothReadiness = cfg: lib.concatMap (section: lib.optional (section != null && section.readinessUnit != null) section.readinessUnit) [ cfg.database cfg.clickhouse ];
  # The key of the managed provider that a readiness unit names (ponygirls.servicePostgres, ponygirls.serviceClickhouse),
  # or null for a unit of another name.
  postgresqlKey = unit: managedKey "ponygirls-database-" unit;
  clickhouseKey = unit: managedKey "ponygirls-clickhouse-database-" unit;
  url = {
    admits = urlAdmitted;
    message = context: "${context}: clickhouse.url must be http://HOST[:PORT] or https://HOST[:PORT] (a host name or an address, a port from 1 to ${toString maxPort}) without user information, path, query or fragment: the password comes from clickhouse.passwordFile, never from the URL.";
  };
  # `cfg` holds the service's `storage`, `clickhouse` and `database` (null when not given). A section that is given is
  # held to the server's rules whichever store is selected, as the server reads it.
  assertions = context: cfg: [
    {
      assertion = !(selected cfg) || cfg.clickhouse != null;
      message = "${context}: storage = \"${clickhouse}\" requires the clickhouse options (url, database, user; for a managed server: clickhouse = config.ponygirls.serviceClickhouse.connections.<key>).";
    }
    {
      assertion = selected cfg || cfg.database != null;
      message = "${context}: storage = \"${postgresql}\" (the default) requires the database options (jdbcUrl, passwordFile).";
    }
    {
      assertion = cfg.clickhouse == null || url.admits cfg.clickhouse.url;
      message = url.message context;
    }
    {
      assertion = cfg.clickhouse == null || cfg.clickhouse.passwordFile == null || runtimePath cfg.clickhouse.passwordFile;
      message = "${context}: clickhouse.passwordFile must be an absolute runtime path outside the Nix store, never a password.";
    }
  ];
  # The migration between the stores as a unit of the service's module (Haystack: `haystack-server migrate-store`,
  # haystack/server/README.md, "Migrating a PostgreSQL store to ClickHouse"). `unit` is that unit and `server` the
  # service's own, as the module family names them.
  migrateStoreOptions = { unit, server }: {
    enable = mkOption {
      type = types.bool;
      default = false;
      description = ''
        Create ${unit}, which runs `migrate-store` on the service's configuration file as the service's user, with both
        stores' passwords: everything primary of the PostgreSQL store (`database`) is carried into the ClickHouse
        database (`clickhouse`), which must hold nothing. Both options must be given; `storage` may select either.
        Only an operator starts the unit: no target wants it, an activation neither starts nor restarts it, and the
        option changes neither `storage` nor the store ${server} serves on. The two never run at once. A start of
        ${unit} is refused while ${server} runs or waits for an automatic restart, and ${server} is not started
        while ${unit} runs: a start by hand or by an activation is refused, an automatic restart is skipped. Of two
        starts asked for together one is refused or skipped (in the check's run the migration ran and the server
        was skipped); a
        server whose start was skipped stays down until it is started. (Each unit has a runtime directory that the
        other tests, the server's kept over its restarts; ${unit} also asks the service manager for the server's
        state before its command.) The unit ends with the command's exit status and its lines are in the journal; started again after
        a failure it goes on where the run stopped, and on a completed target it ends `target-complete`.

        The procedure is the operator's: (a) deploy this option with both sections, `storage` still "postgresql";
        (b) stop ${server}, start ${unit} and read its result; (c) deploy `storage = "clickhouse"`. From the end of the
        run to (c) ${server} must stay stopped: what a server started in between writes to PostgreSQL is not in
        the ClickHouse database, and nothing tells. haystack/server/README.md ("Through the Nix modules") says what
        each step's failure leaves and how to go back.
      '';
    };
  };
  # What the migration's unit runs before its command (ExecStartPre): it asks the service manager for the state of the
  # server's unit and refuses unless that unit is stopped. The manager's answer covers what a mark in a directory
  # cannot: a server that waits for its automatic restart or is being started (`activating`), one that runs without
  # its mark, and a start of both units at once (the migration's own mark exists before this runs, and the server's
  # unit is `activating` from the moment its start is taken up: one of the two sees the other). A manager that cannot
  # be asked refuses too. `systemctl` is the command for the units' manager, `server` the server's unit.
  serverStoppedCheck = { pkgs, systemctl, server }: pkgs.writeShellScript "migrate-store-while-the-server-is-stopped" ''
    state="$(${systemctl} show -P ActiveState ${server})" || state=unknown
    case "$state" in inactive | failed) exit 0 ;; esac
    echo "migrate-store refused: ${server} is $state, and the migration runs only while the server's unit is stopped (inactive or failed)" >&2
    exit 1
  '';
  # `cfg` holds `migrateStore`, `database` and `clickhouse`.
  migrateStoreAssertions = context: cfg: [
    {
      assertion = !cfg.migrateStore.enable || (cfg.database != null && cfg.clickhouse != null);
      message = "${context}: migrateStore.enable requires both stores' options, database (the PostgreSQL store that is carried) and clickhouse (the ClickHouse database that takes it): migrate-store reads both sections of the configuration.";
    }
  ];
  # A managed key is one service's, under both providers: a `clickhouse` section that names the key another service's
  # own store section names would give this service, and its migration, a database provisioned for the other.
  # `others`: a service's name to the readiness unit its store section names (null when it names none).
  ownKeyAssertions = context: cfg: others:
    let
      key = if cfg.clickhouse == null then null else clickhouseKey cfg.clickhouse.readinessUnit;
      keyOf = unit: let named = [ (postgresqlKey unit) (clickhouseKey unit) ]; in lib.findFirst (found: found != null) null named;
      owners = builtins.attrNames (lib.filterAttrs (_: unit: key != null && keyOf unit == key) others);
    in [
      {
        assertion = owners == [ ];
        message = "${context}: clickhouse.readinessUnit names the managed ClickHouse key \"${toString key}\", the key of ${lib.concatStringsSep " and " owners} (whose store section names the same key): a key is one service's under both providers, and this service, and its migrate-store, would be given a database provisioned for another. Give it a key of its own (ponygirls.serviceClickhouse.databases.<key>).";
      }
    ];
  # The members a service's configuration gains, as haystack.Config reads them: `storage` and the section `clickhouse`
  # (the endpoint's members, the optional ones only when set, and no other: the server refuses a member it does not
  # know). Nothing while PostgreSQL is selected and no `clickhouse` is given, so that such a configuration is rendered
  # as it was before the options existed. `passwordFile` is what the file names: the option's path, or the place a
  # loaded credential has for the server. A URL the assertions refuse is not rendered: it could carry a credential
  # into the store.
  render = { storage, clickhouse, passwordFile }:
    lib.optionalAttrs (storage != postgresql || clickhouse != null) { inherit storage; }
    // lib.optionalAttrs (clickhouse != null) {
      clickhouse = {
        url = if url.admits clickhouse.url then clickhouse.url else throw (url.message "service configuration");
        inherit (clickhouse) database user;
      } // lib.optionalAttrs (clickhouse.passwordFile != null) { inherit passwordFile; }
        // lib.optionalAttrs (clickhouse.startWaitMs != null) { inherit (clickhouse) startWaitMs; };
    };
  # For a module's `warnings` when ClickHouse is selected: what nix/clickhouse/README.md ("Backup") says. `unit` is the
  # service's own unit, which an operator starts after the copy: the server's unit started alone brings back neither
  # the key's unit nor the service.
  backupWarning = { context, unit }: "${context}: storage = \"${clickhouse}\": this module makes no backup of a ClickHouse store, and the PostgreSQL backup units are not created. No backup tool exists for ClickHouse yet. What an operator can rely on is a cold copy: stop the ClickHouse server (with ponygirls.serviceClickhouse: ponygirls-clickhouse.service, and the units that require it stop with it), copy its whole state root with ownership and modes, then start ${unit}, which starts the key's unit and the server through Requires (starting ponygirls-clickhouse.service alone is not enough: it brings back neither the key's unit nor this service); the password files are kept separately. A copy taken while the server runs is not a backup (nix/clickhouse/README.md, \"Backup\").";
}
