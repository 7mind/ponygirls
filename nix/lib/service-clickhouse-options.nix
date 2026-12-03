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
  # The migration between the stores and the way back as units of the service's module (Haystack: `haystack-server
  # migrate-store` and `revert-store`, haystack/server/README.md, "Migrating a PostgreSQL store to ClickHouse").
  # `transfers`: those units by what follows the service's name in theirs: the command, what stands after the
  # configuration file on its command line, how a refusal names the run, the unit's description, whether the run
  # needs the ClickHouse side, and what follows the service's name in the unit's mark (below). The word
  # `--target-unreachable` is given by starting the unit that has it, and by nothing else.
  transfers = {
    migrate-store = { command = "migrate-store"; options = [ ]; run = "the migration"; needsTarget = true; mark = "migrating"; summary = "store migration from PostgreSQL to ClickHouse"; };
    revert-store = { command = "revert-store"; options = [ ]; run = "going back"; needsTarget = true; mark = "reverting"; summary = "return from ClickHouse to the PostgreSQL store it was migrated from"; };
    revert-store-target-unreachable = {
      command = "revert-store"; options = [ "--target-unreachable" ]; run = "going back"; needsTarget = false; mark = "reverting-target-unreachable";
      summary = "return to the PostgreSQL store it was migrated from, also without the ClickHouse server (--target-unreachable)";
    };
  };
  # THE INTERLOCK. The server's unit and the three of `transfers` never run two at a time. Each of the four has a mark
  # of its own: a runtime directory that systemd makes when the unit starts, before its first command, and removes
  # when the unit has ended, and that the end of no other unit touches. Each asserts that the marks it must not run
  # beside are absent (the manager tests that when the start is taken up, before anything of the unit exists), and
  # each of the three asks the manager, after its mark was made and before its command, that the server's unit and
  # the other two are stopped (`transferCheck`).
  #
  # The argument, for two of the three, A and B. Say both ran their commands at one time. A passed its question: when
  # A asked, B's start had not been taken up (a B that had ended by then is no overlap). A's mark was made before A
  # asked and stands until A has ended, so B's start, taken up later, found it: B's assertion refused it, and nothing
  # of B ran. So one of the two is always refused: by its assertion if its start was taken up after the other's mark
  # was made, by its question if before (a unit is `activating` from the moment its start is taken up). Between the
  # server and one of the three the same holds with the server's `ExecCondition` in the place of its assertion at an
  # automatic restart, where the manager tests none, and with the server's mark kept over its restarts.
  #
  # Three starts in any order are three such pairs, and the argument asks nothing of the third unit: the two marks of
  # a pair are removed by their own units' ends alone. That is what one mark shared by the three did not give (the
  # review's interleaving, `shared-mark-late-start`: two started together, one refused by its question, and a third
  # start taken up before the survivor's last test, which made the shared mark anew; the late unit's end then removed
  # the mark under the survivor's command). With a mark each, a late start finds the survivor's mark and is refused
  # by its assertion; one taken up before that mark was made is refused by its question, and its end removes its own
  # mark and no other.
  #
  # Each of the three asserts its own mark absent too. A unit's own mark that stands while the unit is down is none
  # of the manager's making (made by hand, or left by a manager that was lost with its units): the unit does not
  # start over it. Nothing but the four units makes or holds a mark: `migrate-store` and `revert-store` have no way
  # of running under the modules beside these units (the unit named for an unreachable target also starts without
  # the file of the ClickHouse password, `absentPassword` below, so that no run by hand stands in for it).
  #
  # A mark that is left behind. None by the end of one of the three, whatever ended it (a failure, a kill): the
  # directory is removed when the unit has stopped, and the three keep nothing over a restart. None over a boot: the
  # directories are under /run, or under the user's runtime directory. What stays is the server's mark in the one
  # case the README names (a restart whose start does not come), and a mark made by hand, until it is removed by hand.
  transferMarks = map (transfer: transfer.mark) (builtins.attrValues transfers);
  # What the unit named for an unreachable target is given in the place of the ClickHouse password where a module
  # loads that as a systemd credential and its file is gone (`SetCredential=` beside `LoadCredential=`: the manager
  # takes it only when the file cannot be read; without it a credential that cannot be loaded keeps the unit from
  # starting, and the file can well have gone with the server). It is no password: of two lines, which no credential
  # file may hold, so the command builds no request with it and takes the target at once as not reached
  # (`target not reached code=credential-file`), as it does with a password file that is absent. The other two
  # units need the target and get no such default.
  absentPassword = "absent\\nThe file of the ClickHouse password was not there when this unit started. This is no password, and revert-store takes it as a target that was not reached.";
  # The readiness units such a unit is ordered after and brings up if they are down: both stores', PostgreSQL's
  # first. The unit that is named for an unreachable target has PostgreSQL's alone: it neither starts nor waits for
  # anything of the ClickHouse side, whose readiness unit can take long to give up or never does (the managed
  # provider's key unit has 180 s, and it is ordered after a server unit whose start has no bound of time and is
  # tried again every 5 s). The command's own wait for the server (`clickhouse.startWaitMs`) is then the only one.
  transferReadiness = name: cfg: if transfers.${name}.needsTarget then bothReadiness cfg
    else lib.optional (cfg.database != null && cfg.database.readinessUnit != null) cfg.database.readinessUnit;
  # `unit`: one of those units by its name in `transfers`, as the module family names it (a function); `server`: the
  # service's own unit.
  migrateStoreOptions = { unit, server }: {
    enable = mkOption {
      type = types.bool;
      default = false;
      description = ''
        Create the units of the migration between the stores and of the way back, which run `migrate-store` and
        `revert-store` on the service's configuration file as the service's user, with both stores' passwords. Both
        options must be given (`database`, `clickhouse`); `storage` may select either. Only an operator starts them:
        no target wants them, an activation neither starts nor restarts them, and the option changes neither
        `storage` nor the store ${server} serves on. Each ends with its command's exit status, and the command's
        lines are in its journal.

        ${unit "migrate-store"} carries everything primary of the PostgreSQL store (`database`) into the ClickHouse
        database (`clickhouse`), which must hold nothing. Started again after a failure it goes on where the run
        stopped, and on a completed target it ends `target-complete`. A run that verified its copy writes one row
        into PostgreSQL's ledger of schema migrations, which retires that store, before it completes the target:
        from then on `migrate` and `serve` on PostgreSQL end with a line that names the ClickHouse store and
        `revert-store`, so at an activation or a boot of a generation with `storage = "postgresql"` the unit that
        runs `migrate` before ${server} fails, and ${server} is not started. Nothing else of PostgreSQL is changed.

        ${unit "revert-store"} goes back: it marks the ClickHouse store as left for PostgreSQL, so that no server
        starts on it again, and then removes exactly that row; PostgreSQL starts again as it was when it was
        migrated. It carries nothing: what was written on ClickHouse since the migration is not on PostgreSQL.
        ${unit "revert-store-target-unreachable"} is the same command with `--target-unreachable`, for a ClickHouse
        server that is lost or cannot be reached: it goes on without the target, which then has to be emptied before
        it is ever started. The word is given by starting that unit and by nothing else. That unit is ordered after
        PostgreSQL's readiness unit alone: it neither starts nor waits for anything of the ClickHouse side, which
        the other two bring up and wait for; and it starts also where the file of the ClickHouse password is gone,
        which it then takes as a target that was not reached.

        None of the three runs beside ${server}. A start of one is refused while ${server} runs or waits for an
        automatic restart, and ${server} is not started while one of them runs: a start by hand or by an activation
        is refused, an automatic restart is skipped. Of two starts asked for together one is refused or skipped (in
        the check's run the migration ran and the server was skipped); a
        server whose start was skipped stays down until it is started. No two of the three run beside each other
        either: a start of one while another runs is refused, and of two asked for together at most one runs.
        (Each of the four units has a runtime directory of its own, which the end of no other unit removes. The
        server's unit tests the three others', and keeps its own over its restarts; each of the three asserts that
        the server's and the three's are absent and, before its command, asks the service manager that the server's
        unit and the other two are stopped.)

        The procedure is the operator's: (a) deploy this option with both sections, `storage` still "postgresql";
        (b) stop ${server}, start ${unit "migrate-store"} and read its result; (c) deploy `storage = "clickhouse"`.
        After a completed run ${server} does not start on PostgreSQL any more, by hand, at a boot or by a generation
        that selects it: go on to (c), or go back. To go back: stop ${server}, start ${unit "revert-store"} and read
        its three lines, then deploy `storage = "postgresql"`. haystack/server/README.md ("Through the Nix modules")
        says what each step's failure leaves.
      '';
    };
  };
  # What each of those units runs before its command (ExecStartPre), with the place of the unit's own mark as its
  # argument: the question of the interlock (above). It asks the service manager for the state of the server's unit
  # and refuses unless that unit is stopped. The manager's answer covers what a mark in a directory cannot: a server
  # that waits for its automatic restart or is being started (`activating`), one that runs without its mark, and a
  # start of both units at once (the unit's own mark exists before this runs, and the server's unit is `activating`
  # from the moment its start is taken up: one of the two sees the other). A manager that cannot be asked refuses
  # too. Then the same question about the other two units of `transfers`. Last it looks that the unit's own mark
  # stands: no unit's end removes it, so it does unless something outside the units took it away, and a command
  # does not begin without the mark that holds the server's unit off.
  # `systemctl` is the command for the units' manager, `name` the unit's name in `transfers`, `unit` a function from
  # such a name to the unit, `server` the server's unit.
  transferCheck = { pkgs, systemctl, name, server, unit }:
    let transfer = transfers.${name};
    in pkgs.writeShellScript "${name}-while-the-server-is-stopped" ''
      state="$(${systemctl} show -P ActiveState ${server})" || state=unknown
      case "$state" in inactive | failed) ;; *)
        echo "${transfer.command} refused: ${server} is $state, and ${transfer.run} runs only while the server's unit is stopped (inactive or failed)" >&2
        exit 1 ;;
      esac
      for other in ${lib.concatMapStringsSep " " unit (lib.remove name (builtins.attrNames transfers))}; do
        state="$(${systemctl} show -P ActiveState "$other")" || state=unknown
        case "$state" in inactive | failed) ;; *)
          echo "${transfer.command} refused: $other is $state, and the units of migrate-store and revert-store never run beside each other" >&2
          exit 1 ;;
        esac
      done
      if [ ! -d "$1" ]; then
        echo "${transfer.command} refused: this unit's mark $1 is gone, and no unit's end removes it: something else did; start this unit again" >&2
        exit 1
      fi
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
