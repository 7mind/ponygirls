# What the two Chronicle hosting modules (nix/nixos/chronicle.nix, nix/hm/chronicle-server.nix) agree on for a native
# store, MongoDB or ClickHouse: the typed options, what the server's own reader refuses of them that a module can know
# (chronicle/server/.../NativeStoreSettings.scala, SearchDoor.scala, storage/files/ByteFileRoot.scala), the rendering of
# exactly the selected section, the script that provisions a file directory, and the release status of each store.
# PostgreSQL stays what the modules render themselves: nothing of this file is evaluated for it except its checks of
# "nothing native is set" and the options' defaults, and it renders no member for it.
#
# DARK: the server these modules ship refuses both native stores at its start (StorageSelection.scala), so a host that
# selects one is refused by an assertion of its own (`veto`). Each store's release decisions are its own leaf's
# (chronicle-mongodb-release.nix, chronicle-clickhouse-release.nix): `released` (the entry of `release` below), the
# options, named checks and rendered members only that store has, and its on-demand checks. There is no option that
# releases a store; a check passes `release` to vary it.
{ lib, release ? {
    mongodb = (import ./chronicle-mongodb-release.nix { inherit lib; }).released;
    clickhouse = (import ./chronicle-clickhouse-release.nix { inherit lib; }).released;
  } }:
let
  leaves = {
    mongodb = import ./chronicle-mongodb-release.nix { inherit lib; };
    clickhouse = import ./chronicle-clickhouse-release.nix { inherit lib; };
  };
  # A leaf's options join the shared ones; an option is never merged into, only added.
  withLeaves = lib.foldl' (lib.recursiveUpdateUntil (_: shared: added: lib.isOption shared || lib.isOption added));
  inherit (lib) mkOption types;
  clickhouseLib = import ./service-clickhouse-options.nix { inherit lib; };
  postgresql = "postgresql";
  native = [ "mongodb" "clickhouse" ];
  # The shared start wait's range, as NativeStoreSettings reads it (DatabaseWait, ClickHouseWait).
  minStartWaitMs = 1000;
  maxStartWaitMs = 3600000;
  # search.indexDeadlineMs: 1 to Long.MaxValue / 1000000 (SearchDoor.maxDeadlineMs).
  maxIndexDeadlineMs = 9223372036854;
  # The directories under the state directory that other purposes own.
  reservedDirectories = [ "credentials" "backups" ];
  runtimePath = path: lib.hasPrefix "/" path && path != builtins.storeDir && !(lib.hasPrefix "${builtins.storeDir}/" path);
  # A path the server takes as a root: normalized, absolute, no component that is empty, "." or "..".
  normalizedPath = path: lib.hasPrefix "/" path && path != "/" && builtins.match "[A-Za-z0-9._+@=,:~/-]+" path != null
    && lib.all (part: part != "" && part != "." && part != "..") (lib.splitString "/" (lib.removePrefix "/" path));
  # host or host:port, as MongoDB seeds are written: a name, an IPv4 address or an IPv6 address in brackets, and a port
  # from 1 to 65535. ClickHouse's own validation of the same grammar decides what a host is.
  hostPort = text:
    builtins.match "[^/?#@%]+" text != null
    && builtins.match ".*:" text == null
    && clickhouseLib.url.admits "http://${text}";
  replicaSetName = "[A-Za-z0-9_.-]{1,64}";
  # A database or authentication database every MongoDB deployment takes (MongoEndpoint.name).
  mongoName = "[A-Za-z0-9_-]{1,63}";
  # Stricter than the server (which takes any user without NUL): visible ASCII, at most 128 characters.
  mongoUser = "[!-~]{1,128}";
  serviceUnit = "[A-Za-z0-9:_.@-]+\\.service";
  mongoUrl = section: "mongodb://${lib.concatStringsSep "," section.hosts}/?replicaSet=${section.replicaSet}"
    + lib.optionalString (section.tls != null) "&tls=${lib.boolToString section.tls}";
  filesystem = cfg: cfg.files.placement == "filesystem";
in
rec {
  inherit release native postgresql reservedDirectories leaves;
  isNative = cfg: cfg.storage != postgresql;

  options = withLeaves {
    storage = mkOption {
      type = types.enum ([ postgresql ] ++ native);
      default = postgresql;
      description = ''
        The store the archive lives in: "postgresql" (the `database` options; the default) or one of the native stores
        "mongodb" and "clickhouse" (the option of that name). Changing the value moves no data. A native store that
        its release leaf (nix/lib/chronicle-<store>-release.nix) does not release is refused by the server this module
        ships at its start, and the module refuses a host that selects it.

        On a native store the module renders no JDBC URL and loads no PostgreSQL credential, creates no migration
        unit, and schedules no backup: there is no backup tool for a native store here, a dump of PostgreSQL is not
        one, and a copy of the file directory alone is none either. An existing backup directory is left as it is.
        The native store's options are those of its own section; those of the other stores must stay unset.
      '';
    };
    mongodb = mkOption {
      default = null;
      description = ''
        The MongoDB store (storage = "mongodb"): the members of one replica set, the database of this store on it
        and, if the deployment has access control, the login. The login's password is read from its file at runtime;
        the connection URI the server is given holds no user, no password and no database, and it is built here from
        these options alone (no free-form URI): `mongodb://HOSTS/?replicaSet=NAME`, with `tls` appended when set. SRV
        and further driver options are not admitted. Null: no MongoDB section is rendered.
      '';
      type = types.nullOr (types.submodule { options = {
        hosts = mkOption { type = types.listOf types.str; example = [ "127.0.0.1:27017" ]; description = "The members of the replica set, each a host name or an IPv4 address or an IPv6 address in brackets, with an optional port from 1 to 65535: no user information, path or option."; };
        replicaSet = mkOption { type = types.str; example = "rs0"; description = "The replica set's name (letters, digits, `_`, `.`, `-`, at most 64): units of work are transactions, which need one."; };
        tls = mkOption { type = types.nullOr types.bool; default = null; description = "The driver's tls option; null leaves it to the driver's default."; };
        database = mkOption { type = types.str; example = "chronicle"; description = "The store's database: 1 to 63 of letters, digits, `_` and `-`. One store a database."; };
        login = mkOption {
          default = null;
          description = "Who asks. Null: a deployment without access control (a server on loopback). Given, all of its three options are: the user, the file of its password and the database the user is defined in.";
          type = types.nullOr (types.submodule { options = {
            user = mkOption { type = types.str; description = "The user: visible ASCII, 1 to 128 characters."; };
            passwordFile = mkOption { type = types.str; description = "Absolute private runtime file with the password, never Nix store contents."; };
            authSource = mkOption { type = types.str; example = "admin"; description = "The database the user is defined in (`admin` for a user of the deployment): 1 to 63 of letters, digits, `_` and `-`."; };
          }; });
        };
        startWaitMs = mkOption { type = types.nullOr (types.ints.between minStartWaitMs maxStartWaitMs); default = null; description = "How long a start waits for the deployment to accept statements (null: the server's 120 s)."; };
        readinessUnit = mkOption { type = types.nullOr types.str; default = null; example = "mongodb.service"; description = "A unit of this host's own service manager that is active once the replica set accepts the login: required on a native store. Not a unit of this module."; };
      }; });
    };
    clickhouse = (clickhouseLib.options.clickhouse) // {
      description = ''
        The ClickHouse store (storage = "clickhouse"): the HTTP interface of one self-hosted, non-replicated server, a
        database on it that exists, and a user that may create tables and read and write in it. The password is read
        from passwordFile at runtime (null: a user without one). readinessUnit is required on a native store: a unit
        of this host's own service manager that is active once the database exists and the user signs in; not a unit
        of this module. Null: no ClickHouse section is rendered.
      '';
    };
    files = {
      placement = mkOption {
        type = types.enum [ "store" "filesystem" ];
        default = "store";
        description = "Where the bytes of uploaded files are kept on a native store: \"store\" (in the selected store; nothing is provisioned) or \"filesystem\" (in `files.directory` below the state directory, a directory the setup creates private if it is absent, and refuses where it exists unsuitable). Only for a native store.";
      };
      directory = mkOption {
        type = types.str;
        default = "uploads";
        description = "The name of the directory of the bytes, one component below the state directory: letters, digits, `_` and `-`, starting with a letter or digit, and not a directory of another purpose of the module (${lib.concatStringsSep ", " reservedDirectories}). Used with files.placement = \"filesystem\".";
      };
    };
    search = {
      indexDeadlineMs = mkOption {
        type = types.nullOr (types.ints.between 1 maxIndexDeadlineMs);
        default = null;
        description = "The deadline, in milliseconds, of a read of the shared search index (search.indexDeadlineMs), explicit and without a default: required on a native store, which serves the shared index (exact scan) only. Null on PostgreSQL, where the module renders no search section.";
      };
    };
  } (map (leaf: leaf.options) (lib.attrValues leaves));

  # The one assertion per unreleased native store. Not an option: flipping `release` is the release unit's change.
  vetoMessage = context: store: "${context}: storage = \"${store}\" is not released: the server this module ships refuses it at its start (its configuration reader names the store as not built for serving), so no host may select it yet. The release of that store flips `released` in its own leaf, nix/lib/chronicle-${store}-release.nix.";
  veto = context: cfg: map (store: { assertion = cfg.storage != store || release.${store}; message = vetoMessage context store; }) native;

  # The rendered address of a MongoDB section, and its validity, for what reads the option alone.
  inherit mongoUrl hostPort runtimePath normalizedPath;

  # What a module can know of the selected store's options and of the options of the others. Each check is
  # `{ assertion; message }` with a message that names an option and holds no value, and has a name that tells it
  # apart (a test names the check that must refuse). `render` throws the first failing one of `renderChecksNamed`
  # before anything of the section is built; the module's assertions are all of them.
  #   context: how the module names itself; cfg: its options; owned: the units of the module itself (a readiness unit
  #   is another unit's); forbidden: path prefixes a credential file must not be below; databaseSet: the names of the
  #   PostgreSQL options that were given.
  renderChecksNamed = { context, cfg, forbidden ? [ ], databaseSet ? [ ], ... }:
    let
      selected = cfg.storage;
      isNativeSelected = selected != postgresql;
      section = if isNativeSelected then cfg.${selected} else null;
      credentialFile = path: runtimePath path && !(lib.any (prefix: lib.hasPrefix prefix path) forbidden);
      mongo = cfg.mongodb;
      login = mongo.login;
      clickhouse = cfg.clickhouse;
      forMongo = selected != "mongodb" || mongo == null;
      forClickhouse = selected != "clickhouse" || clickhouse == null;
      credentialMessage = option: "${context}: ${option} must be an absolute runtime path outside the Nix store and outside the directories of this module (its credential directory and its file directory), never a password.";
    in {
      selectedSection = {
        assertion = !isNativeSelected || section != null;
        message = "${context}: storage = \"${selected}\" requires the ${selected} options.";
      };
      postgresqlWithNative = {
        assertion = isNativeSelected || (cfg.mongodb == null && cfg.clickhouse == null);
        message = "${context}: the mongodb and clickhouse options belong to a native storage: with storage = \"${postgresql}\" they must stay null (nothing of an unselected store is rendered or loaded).";
      };
      unselectedSection = {
        assertion = !isNativeSelected || ((selected == "mongodb" || cfg.mongodb == null) && (selected == "clickhouse" || cfg.clickhouse == null));
        message = "${context}: the options of the store that is not selected must stay null (nothing of an unselected store is rendered or loaded).";
      };
      databaseOptions = {
        assertion = !isNativeSelected || databaseSet == [ ];
        message = "${context}: a native storage uses no PostgreSQL option: remove ${lib.concatStringsSep ", " (map (name: "database.${name}") databaseSet)}.";
      };
      postgresqlWithPlacement = {
        assertion = isNativeSelected || (cfg.files.placement == "store" && cfg.search.indexDeadlineMs == null);
        message = "${context}: files.placement and search.indexDeadlineMs belong to a native storage: with storage = \"${postgresql}\" they stay at their defaults.";
      };
      searchDeadline = {
        assertion = !isNativeSelected || cfg.search.indexDeadlineMs != null;
        message = "${context}: search.indexDeadlineMs is required on a native storage (the server serves the shared index and has no default deadline).";
      };
      filesDirectory = {
        assertion = !isNativeSelected || !filesystem cfg || (builtins.match "[A-Za-z0-9][A-Za-z0-9_-]*" cfg.files.directory != null && !(lib.elem cfg.files.directory reservedDirectories));
        message = "${context}: files.directory must be one name of letters, digits, `_` and `-` (starting with a letter or digit) that is not a directory of another purpose of the module (${lib.concatStringsSep ", " reservedDirectories}).";
      };
      mongodbHosts = {
        assertion = forMongo || (builtins.length mongo.hosts > 0 && lib.all hostPort mongo.hosts);
        message = "${context}: mongodb.hosts must list host or host:port entries (a name, an IPv4 address or an IPv6 address in brackets; a port from 1 to 65535) and nothing else: no user information, path or option; the login is mongodb.login.";
      };
      mongodbReplicaSet = {
        assertion = forMongo || builtins.match replicaSetName mongo.replicaSet != null;
        message = "${context}: mongodb.replicaSet must be the replica set's name: 1 to 64 of letters, digits, `_`, `.` and `-`.";
      };
      mongodbDatabase = {
        assertion = forMongo || builtins.match mongoName mongo.database != null;
        message = "${context}: mongodb.database must be 1 to 63 of letters, digits, `_` and `-`.";
      };
      mongodbLogin = {
        assertion = forMongo || login == null || (builtins.match mongoUser login.user != null && builtins.match mongoName login.authSource != null);
        message = "${context}: mongodb.login.user must be 1 to 128 visible ASCII characters and mongodb.login.authSource 1 to 63 of letters, digits, `_` and `-`.";
      };
      mongodbPasswordFile = {
        assertion = forMongo || login == null || credentialFile login.passwordFile;
        message = credentialMessage "mongodb.login.passwordFile";
      };
      clickhouseUrl = {
        assertion = forClickhouse || clickhouseLib.url.admits clickhouse.url;
        message = clickhouseLib.url.message context;
      };
      clickhousePasswordFile = {
        assertion = forClickhouse || clickhouse.passwordFile == null || credentialFile clickhouse.passwordFile;
        message = credentialMessage "clickhouse.passwordFile";
      };
    };
  renderChecks = args: lib.attrValues (renderChecksNamed args);

  # The checks of what hosting needs beyond a renderable section.
  hostingChecksNamed = { context, cfg, owned ? [ ], ... }@args:
    let
      section = if cfg.storage == postgresql then null else cfg.${cfg.storage};
      unit = if section == null then null else section.readinessUnit;
    in lib.optionalAttrs (cfg.storage != postgresql) {
      readinessRequired = {
        assertion = section == null || unit != null;
        message = "${context}: ${cfg.storage}.readinessUnit is required: the unit of this host's service manager that is active once the store accepts the login (a native store is not provisioned by this module).";
      };
      readinessName = {
        assertion = unit == null || builtins.match serviceUnit unit != null;
        message = "${context}: ${cfg.storage}.readinessUnit must be the name of a service unit (NAME.service).";
      };
      readinessOwned = {
        assertion = unit == null || !(lib.elem unit owned);
        message = "${context}: ${cfg.storage}.readinessUnit must be a unit that this module does not own: its own units cannot be the readiness they wait for.";
      };
    } // leafOf cfg (leaf: leaf.checks args);
  # What the selected store's leaf gives (`{ }` on PostgreSQL).
  leafOf = cfg: use: lib.optionalAttrs (leaves ? ${cfg.storage}) (use leaves.${cfg.storage});
  hostingChecks = args: lib.attrValues (hostingChecksNamed args);

  # The assertions of a module, in the order: the veto of each unreleased store, the render checks, the hosting checks.
  assertions = args: veto args.context args.cfg ++ renderChecks args ++ hostingChecks args;

  # A value that is built only when every check holds; else the first failing check's message (no value in it).
  guarded = checks: value:
    let failing = lib.filter (check: !check.assertion) checks;
    in if failing == [ ] then value else throw (builtins.head failing).message;

  # The section of the selected store and the members beside it, exactly as NativeStoreSettings and SearchDoor read
  # them. `passwordPath`: from `credentialSource`'s value to the path the server reads (a systemd credential for a
  # module that loads one, the file itself for one that does not); `root`: the file directory's absolute path (used with files.placement = "filesystem").
  render = { passwordPath, root, ... }@args:
    let
      cfg = args.cfg;
      section = cfg.${cfg.storage};
      waited = lib.optionalAttrs (section.startWaitMs != null) { inherit (section) startWaitMs; };
      sections = {
        mongodb = {
          url = mongoUrl section;
          inherit (section) database;
        } // lib.optionalAttrs (section.login != null) {
          inherit (section.login) user authSource;
          passwordFile = passwordPath (credentialSource cfg);
        } // waited;
        clickhouse = {
          url = section.url;
          inherit (section) database user;
        } // lib.optionalAttrs (section.passwordFile != null) { passwordFile = passwordPath (credentialSource cfg); } // waited;
      };
    in guarded (renderChecks args) ({
      storage = cfg.storage;
      ${cfg.storage} = sections.${cfg.storage};
      files = cfg.files.placement;
      search = { index = "shared"; indexDeadlineMs = cfg.search.indexDeadlineMs; indexScan = "exact"; };
    } // lib.optionalAttrs (filesystem cfg) { data_dir = root; } // leafOf cfg (leaf: leaf.render args));

  # The credential file the selected store reads, if it has one: `{ name; source }` for a module that loads it.
  credentialSource = cfg:
    if cfg.storage == "mongodb" && cfg.mongodb != null && cfg.mongodb.login != null then { name = "mongodb-password"; source = cfg.mongodb.login.passwordFile; }
    else if cfg.storage == "clickhouse" && cfg.clickhouse != null && cfg.clickhouse.passwordFile != null then { name = "clickhouse-password"; source = cfg.clickhouse.passwordFile; }
    else null;
  readinessUnits = cfg: lib.optional (cfg.storage != postgresql && cfg.${cfg.storage} != null && cfg.${cfg.storage}.readinessUnit != null) cfg.${cfg.storage}.readinessUnit;

  # Shell text that provisions the directory of the bytes, `root` (a normalized absolute path), for the user that runs it
  # (it needs coreutils). The server refuses a directory whose ancestry a user other than root and the service's
  # own could replace (ByteFileRoot.checkAncestry), a leaf that is not the service's own with mode 0700, and a
  # network or FUSE mount: this refuses the same before the server does and creates exactly one thing: the leaf, with
  # mode 0700 by `mkdir -m`, when nothing is there. Nothing is repaired: no chmod, chown, unlink or replacement, and a
  # symbolic link anywhere on the way is a refusal. The missing directories above the leaf (a user's state directory
  # that was never made) are made as the running user's own, by `mkdir -p` under the caller's umask 077, after
  # the directories that exist were checked.
  provision = { pkgs, root }:
    let
      bin = "${pkgs.coreutils}/bin";
      parent = dirOf root;
    in ''
      chronicle_uid="$(${bin}/id -u)"
      chronicle_refuse() { echo "chronicle file directory refused: $1" >&2; exit 1; }
      # A directory on the way to the root: a plain one, owned by root or by this user, that no other user can replace
      # entries of (not writable by group or others, unless sticky).
      chronicle_trusted() {
        [ -d "$1" ] && [ ! -L "$1" ] || chronicle_refuse "$1 is not a plain directory"
        local owner mode
        read -r owner mode <<< "$(${bin}/stat -c '%u %a' -- "$1")"
        if [ "$owner" != 0 ] && [ "$owner" != "$chronicle_uid" ]; then chronicle_refuse "$1 belongs to another user"; fi
        if (( (8#$mode & 8#022) != 0 && (8#$mode & 8#1000) == 0 )); then chronicle_refuse "$1 can be changed by another user"; fi
      }
      # Every directory that exists from the base (the root of the file system) down to $1; the first one that does not
      # exist ends the walk.
      chronicle_base=/
      chronicle_walk() {
        local at="$chronicle_base" part
        local -a parts
        chronicle_trusted "$at"
        IFS=/ read -r -a parts <<< "''${1#"''${chronicle_base%/}/"}"
        for part in "''${parts[@]}"; do
          at="''${at%/}/$part"
          if [ ! -e "$at" ] && [ ! -L "$at" ]; then return 0; fi
          chronicle_trusted "$at"
        done
      }
      chronicle_parent=${lib.escapeShellArg parent}
      chronicle_root=${lib.escapeShellArg root}
      chronicle_walk "$chronicle_parent"
      ${bin}/mkdir -p -- "$chronicle_parent"
      chronicle_walk "$chronicle_parent"
      chronicle_trusted "$chronicle_parent"
      if [ ! -e "$chronicle_root" ] && [ ! -L "$chronicle_root" ]; then
        ${bin}/mkdir -m 0700 -- "$chronicle_root"
      fi
      [ -d "$chronicle_root" ] && [ ! -L "$chronicle_root" ] || chronicle_refuse "$chronicle_root is not a plain directory"
      read -r chronicle_owner chronicle_mode <<< "$(${bin}/stat -c '%u %a' -- "$chronicle_root")"
      if [ "$chronicle_owner" != "$chronicle_uid" ] || [ "$chronicle_mode" != 700 ]; then
        chronicle_refuse "$chronicle_root must belong to the service's user with mode 0700; it is not repaired"
      fi
      case "$(${bin}/stat -f -c %T -- "$chronicle_root")" in
        nfs* | cifs | smb* | 9p | ceph* | gluster* | lustre | virtiofs | fuse*) chronicle_refuse "$chronicle_root is on a network or FUSE filesystem" ;;
      esac
    '';
}
