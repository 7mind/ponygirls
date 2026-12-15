{ mkChroniclePackage }:
{ config, lib, pkgs, options, ... }:
let
  cfg = config.smind.hm.services.chronicle;
  json = pkgs.formats.json { };
  state = cfg.stateDirectory;
  credentials = "${state}/credentials";
  unit = suffix: "${cfg.unitPrefix}${suffix}.service";
  restartOn = units: map (name: config.xdg.configFile."systemd/user/${name}".source) (builtins.filter (name: builtins.hasAttr "systemd/user/${name}" config.xdg.configFile) units);
  accounts = import ../lib/service-account-options.nix { inherit lib; };
  accountsKeyFile = "${credentials}/accounts.key";
  # Typed view of the free-form accounts settings for the shared assertions.
  accountSettings = if builtins.isAttrs (cfg.settings.accounts or null) then cfg.settings.accounts else { };
  flag = value: value == true;
  accountsView = {
    enable = flag (accountSettings.enabled or false);
    signup.enable = flag (accountSettings.signup.enabled or false);
    enrollment.enable = flag (accountSettings.enrollment.enabled or false);
  };
  settingsUsers = if builtins.isList (cfg.settings.users or null) then cfg.settings.users else [ ];
  stringValue = value: if builtins.isString value then value else null;
  # Master switch on without an explicit key file: setup provisions one.
  provisionAccountsKey = accountsView.enable && !(accountSettings ? keyFile);
  # The server takes a key that is present for a stated one, and a manifestUrl whose value is null states nothing:
  # it is not written. (The value of the NixOS module's embedding option, which a deployment may give here, holds it
  # for a declared block.) Every other key of the block is written as given.
  embeddingSettings = if builtins.isAttrs (cfg.settings.embedding or null) then cfg.settings.embedding else { };
  withoutNullManifestUrl = lib.optionalAttrs (embeddingSettings ? manifestUrl && embeddingSettings.manifestUrl == null) {
    embedding = builtins.removeAttrs embeddingSettings [ "manifestUrl" ];
  };
  # A native store (MongoDB or ClickHouse): its options, checks and rendering are those of nix/lib/chronicle-native-store.nix.
  # PostgreSQL, the default, is rendered by the module itself as it always was.
  native = import ../lib/chronicle-native-store.nix { inherit lib; };
  isNative = native.isNative cfg;
  filesRoot = "${state}/${cfg.files.directory}";
  nativeArgs = {
    context = "smind.hm.services.chronicle";
    inherit cfg;
    # The units of this module; a readiness unit is another unit's.
    owned = map unit [ "" "-setup" "-migrate" "-backup" ];
    # Not a source of a credential: the credentials directory of the module, and the directory of the bytes.
    forbidden = [ "${credentials}/" ] ++ lib.optional (cfg.files.placement == "filesystem") "${filesRoot}/";
    databaseSet = lib.optional options.smind.hm.services.chronicle.database.passwordFile.isDefined "passwordFile"
      ++ lib.optional (cfg.database.readinessUnit != null) "readinessUnit";
  };
  # What `settings` may hold on each store. On a native store the module writes the selector, the endpoint and the
  # placement and search members itself, and a second authority for them (or the PostgreSQL connection) is a refusal,
  # never an override; on PostgreSQL the members are the old ones and only a native selector is refused.
  nativeSelectors = [ "mongodb" "clickhouse" ];
  settingsChecks = [
    {
      assertion = !isNative || !(lib.any (key: cfg.settings ? ${key}) [ "jdbcUrl" "databaseUser" "databasePasswordFile" "databaseLimits" ]);
      message = "${nativeArgs.context}: settings carries a PostgreSQL connection member (jdbcUrl, databaseUser, databasePasswordFile or databaseLimits): a native storage has none.";
    }
    {
      assertion = !isNative || !(lib.any (key: cfg.settings ? ${key}) [ "storage" "mongodb" "clickhouse" ]);
      message = "${nativeArgs.context}: settings carries the storage selector or an endpoint (storage, mongodb or clickhouse) beside a native storage: the storage, mongodb and clickhouse options write them.";
    }
    {
      assertion = !isNative || !(lib.any (key: cfg.settings ? ${key}) [ "files" "data_dir" "search" ]);
      message = "${nativeArgs.context}: settings carries the file placement or the search members (files, data_dir or search) beside a native storage: the files and search options write them.";
    }
    {
      assertion = isNative || !(builtins.isString (cfg.settings.storage or null) && builtins.elem cfg.settings.storage nativeSelectors);
      message = "${nativeArgs.context}: settings.storage selects a native store: select it by the storage option.";
    }
    {
      assertion = !isNative || cfg.files.placement != "filesystem" || native.normalizedPath state;
      message = "${nativeArgs.context}: stateDirectory must be a normalized absolute path (letters, digits and . _ + @ = , : ~ - in plain components) with files.placement = \"filesystem\": the file directory is below it.";
    }
  ];
  # The embedding block that is written is the supplied one without a manifestUrl whose value is null. A native store
  # hosts a declared identity only (Q660, provisional): every key of one, and no manifestUrl.
  effectiveEmbedding = if withoutNullManifestUrl == { } then embeddingSettings else withoutNullManifestUrl.embedding;
  declaredWhole = block:
    !(block ? manifestUrl)
    && lib.all (key: builtins.isString (block.${key} or null)) [ "endpoint" "credentialFile" "model" "revision" "queryPrefix" "documentPrefix" ]
    && lib.all (key: builtins.isInt (block.${key} or null)) [ "dimensions" "timeoutSeconds" "maxResponseBytes" ]
    && (!(block ? sendDimensions) || builtins.isBool block.sendDimensions);
  nativeIdentity = {
    assertion = !isNative || declaredWhole effectiveEmbedding;
    message = "${nativeArgs.context}: a native storage requires a complete declared embedding identity in settings.embedding (endpoint, credentialFile, timeoutSeconds, maxResponseBytes, model, revision, dimensions, queryPrefix and documentPrefix; sendDimensions may be omitted; manifestUrl absent or null): an identity the embedding server reports is not hosted on a native store.";
  };
  nativeSettings = native.render (nativeArgs // {
    passwordPath = source: if source == null then null else source.source;
    root = filesRoot;
  });
  databaseSettings = {
    jdbcUrl = "jdbc:postgresql://127.0.0.1:${toString cfg.database.port}/${cfg.database.name}";
    databaseUser = cfg.database.user;
    databasePasswordFile = cfg.database.passwordFile;
    databaseLimits = cfg.database.limits;
  };
  settings = native.guarded (settingsChecks) (cfg.settings // withoutNullManifestUrl // (if isNative then nativeSettings else databaseSettings) // lib.optionalAttrs provisionAccountsKey {
    accounts = cfg.settings.accounts // { keyFile = accountsKeyFile; };
  });
  serverConfig = json.generate "chronicle-server.json" settings;
  proxyHeaders = ''
    proxy_set_header Host $http_host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header X-Forwarded-For $remote_addr;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection $connection_upgrade;
    proxy_buffering off;
    proxy_cache off;
  '';
  proxyTarget = "http://${if cfg.settings.listenHost == "::1" then "[::1]" else cfg.settings.listenHost}:${toString cfg.settings.listenPort}";
  proxyLocations = ''
    client_max_body_size 8m;
    location = /api/ingest {
      client_max_body_size ${toString cfg.settings.maxBodyBytes};
      proxy_pass ${proxyTarget};
      ${proxyHeaders}
      proxy_request_buffering off;
      proxy_read_timeout 300s;
      proxy_send_timeout 300s;
    }
    location = /mcp {
      client_max_body_size 64k;
      proxy_pass ${proxyTarget};
      ${proxyHeaders}
      proxy_read_timeout 300s;
    }
    location = /api/collector/progress {
      client_max_body_size 64k;
      proxy_pass ${proxyTarget};
      ${proxyHeaders}
    }
    location = /api/login {
      client_max_body_size 16k;
      limit_req zone=chronicle_login burst=5 nodelay;
      proxy_pass ${proxyTarget};
      ${proxyHeaders}
    }
    location / { proxy_pass ${proxyTarget}; ${proxyHeaders} proxy_read_timeout 300s; }
  '';
  # The directories setup makes. PostgreSQL's: credentials and the dumps. A native store has no dumps; its directory of
  # the bytes (files.placement = "filesystem") is made by the checked provisioning, which looks at the ancestry first.
  directories = if isNative then native.guarded (native.renderChecks nativeArgs ++ settingsChecks) (
    lib.optionalString (cfg.files.placement == "filesystem") (native.provision { inherit pkgs; root = filesRoot; })
    + "mkdir -p ${lib.escapeShellArg credentials}\n"
  ) else "mkdir -p ${lib.escapeShellArg state}/{credentials,backups}";
  setup = pkgs.writeShellScript "chronicle-setup" ''
    set -euo pipefail
    umask 077
    ${directories}
    ${lib.concatStrings (lib.mapAttrsToList (name: password: ''
      fingerprint="$(${pkgs.coreutils}/bin/sha256sum < ${lib.escapeShellArg password.revisionFile})"
      if [ ! -f ${lib.escapeShellArg "${credentials}/${name}.pbkdf2"} ] || [ ! -f ${lib.escapeShellArg "${credentials}/${name}.sha256"} ] || [ "$(<${lib.escapeShellArg "${credentials}/${name}.sha256"})" != "$fingerprint" ]; then
        ${cfg.package}/bin/chronicle-server password-hash < ${lib.escapeShellArg password.passwordFile} > ${lib.escapeShellArg "${credentials}/${name}.pbkdf2.tmp"}
        mv ${lib.escapeShellArg "${credentials}/${name}.pbkdf2.tmp"} ${lib.escapeShellArg "${credentials}/${name}.pbkdf2"}
        printf '%s\n' "$fingerprint" > ${lib.escapeShellArg "${credentials}/${name}.sha256"}
      fi
    '') cfg.passwords)}
    ${lib.optionalString provisionAccountsKey ''
      # Created once (32 random bytes, unpadded base64url), then only verified.
      key=${lib.escapeShellArg accountsKeyFile}
      if [ ! -e "$key" ] && [ ! -L "$key" ]; then
        # Private per-invocation file, published by a no-replace hard link; a
        # concurrently published key wins and is validated below.
        tmp="$(${pkgs.coreutils}/bin/mktemp "$key.XXXXXXXX")"
        trap '${pkgs.coreutils}/bin/rm -f "$tmp"' EXIT
        ${pkgs.coreutils}/bin/head -c 32 /dev/urandom | ${pkgs.coreutils}/bin/basenc --base64url -w 0 | ${pkgs.coreutils}/bin/tr -d = > "$tmp"
        printf '\n' >> "$tmp"
        ${pkgs.coreutils}/bin/sync "$tmp"
        ${pkgs.coreutils}/bin/ln -T "$tmp" "$key" 2>/dev/null || [ -e "$key" ] || [ -L "$key" ]
        ${pkgs.coreutils}/bin/rm -f "$tmp"
        trap - EXIT
      fi
      if [ -L "$key" ] || [ ! -f "$key" ] || [ ! -O "$key" ] || [[ ! "$(<"$key")" =~ ^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$ ]]; then
        echo "chronicle setup: invalid accounts key file: $key" >&2
        exit 1
      fi
      ${pkgs.coreutils}/bin/chmod 600 "$key"
    ''}
  '';
  service = description: dependencies: command: {
    Unit = { Description = description; After = dependencies; Requires = dependencies; X-Restart-Triggers = restartOn dependencies; };
    Service = { ExecStart = command; Restart = "on-failure"; RestartSec = 10; UMask = "0077"; NoNewPrivileges = true; };
    Install.WantedBy = [ "default.target" ];
  };
  databaseUnits = lib.optional (cfg.database.readinessUnit != null) cfg.database.readinessUnit;
  # The server's dependencies: PostgreSQL's migration, or on a native store (which has none) the setup and the
  # readiness of the store.
  serverDependencies = if isNative then lib.unique ([ (unit "-setup") ] ++ native.readinessUnits cfg ++ cfg.serverDependencies)
    else [ (unit "-migrate") ] ++ cfg.serverDependencies;
  # The units that exist for PostgreSQL only: its migration and its dump.
  postgresqlUnits = {
      "${cfg.unitPrefix}-migrate" = {
        Unit = { Description = "Chronicle database-scoped migrations"; After = [ (unit "-setup") ] ++ databaseUnits; Wants = [ (unit "-setup") ]; Requires = databaseUnits; };
        Service = { Type = "oneshot"; ExecStart = "${cfg.package}/bin/chronicle-server migrate ${serverConfig}"; RemainAfterExit = true; UMask = "0077"; TimeoutStartSec = 180; };
        Install.WantedBy = [ "default.target" ];
      };
      "${cfg.unitPrefix}-backup" = {
        Unit = { Description = "Back up Chronicle database"; After = databaseUnits; Requires = databaseUnits; };
        Service = { Type = "oneshot"; UMask = "0077"; ExecStart = pkgs.writeShellScript "chronicle-backup" ''
          set -euo pipefail
          file=${lib.escapeShellArg "${state}/backups"}/chronicle-$(${pkgs.coreutils}/bin/date -u +%Y%m%dT%H%M%SZ).dump
          export PGPASSWORD="$(<${lib.escapeShellArg cfg.database.passwordFile})" PGCONNECT_TIMEOUT=5
          ${cfg.database.package}/bin/pg_dump --no-password -h 127.0.0.1 -p ${toString cfg.database.port} -U ${lib.escapeShellArg cfg.database.user} -Fc ${lib.escapeShellArg cfg.database.name} > "$file.partial"
          mv "$file.partial" "$file"
          ${pkgs.findutils}/bin/find ${lib.escapeShellArg "${state}/backups"} -name 'chronicle-*.dump' -mtime +14 -delete
        ''; };
      };
  };
  runtimePath = path: lib.hasPrefix "/" path && path != builtins.storeDir && !(lib.hasPrefix "${builtins.storeDir}/" path);
in {
  imports = [ ./service-postgres.nix ];
  options.smind.hm.services.chronicle = {
    enable = lib.mkEnableOption "a user-owned Chronicle server consuming an explicit independently provisioned database";
    package = lib.mkOption { type = lib.types.package; default = mkChroniclePackage { inherit pkgs; }; };
    stateDirectory = lib.mkOption { type = lib.types.str; default = "${config.xdg.stateHome}/chronicle"; };
    unitPrefix = lib.mkOption { type = lib.types.strMatching "[a-zA-Z0-9_-]+"; default = "chronicle"; };
    setupDependencies = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; description = "External units that provision runtime credentials; wanted, not required."; };
    serverDependencies = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; description = "Additional managed user units, for example an independently configured embedding server."; };
    restartTriggers = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; description = "Nonsecret revision files whose changes require a server restart."; };
    settings = lib.mkOption { type = lib.types.attrsOf json.type; description = "Chronicle server settings, excluding the database connection supplied below (and, on a native storage, excluding the storage selector, its endpoint, the file placement and the search members, which the options of the same names write). All credentials must be runtime file references. They are written to the server's file as given, except that a manifestUrl of embedding whose value is null is not written: the server takes a key that is present for a stated one. embedding is the server's own block, which states its identity either by model, revision, dimensions, sendDimensions, queryPrefix and documentPrefix (declared) or by manifestUrl alone, where the embedding server publishes its manifest (reported); the server refuses a block of both kinds or of neither at its start. A reported block is written out here key by key. The value of the NixOS module's embedding option can be given here for a declared block only: of a reported one it holds the unset identity options as nulls and sendDimensions with its default, which would be written."; };
    passwords = lib.mkOption {
      default = { };
      type = lib.types.attrsOf (lib.types.submodule {
        options = {
          passwordFile = lib.mkOption { type = lib.types.str; description = "Runtime plaintext password file; only its path enters the store."; };
          revisionFile = lib.mkOption { type = lib.types.str; description = "Nonsecret revision source, such as encrypted ciphertext; change triggers password hash regeneration."; };
        };
      });
      description = "Passwords hashed to credentials/NAME.pbkdf2 during setup; settings.users selects these files explicitly.";
    };
    database = {
      limits = import ../lib/jdbc-limits-options.nix { inherit lib; lockTimeoutMs = 35000; idleTransactionTimeoutMs = 60000; socketTimeoutMs = 35000; };
      package = lib.mkOption { type = lib.types.package; default = pkgs.postgresql_18.withPackages (p: [ p.pgvector ]); };
      port = lib.mkOption { type = lib.types.port; default = 15433; };
      name = lib.mkOption { type = lib.types.strMatching "[a-z_][a-z0-9_]*"; default = "chronicle"; };
      user = lib.mkOption { type = lib.types.strMatching "[a-z_][a-z0-9_]*"; default = "chronicle"; };
      passwordFile = lib.mkOption { type = lib.types.str; };
      readinessUnit = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; };
      restartTriggers = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; };
    };
  } // native.options;
  config = lib.mkIf cfg.enable {
    assertions = [
      { assertion = pkgs.stdenv.hostPlatform.isLinux; message = "Chronicle user hosting requires Linux systemd."; }
      { assertion = builtins.elem cfg.settings.listenHost [ "127.0.0.1" "::1" ]; message = "Chronicle user hosting requires a loopback backend; expose it through the reverse proxy."; }
      { assertion = runtimePath state && (isNative || runtimePath cfg.database.passwordFile); message = "Chronicle state and database credentials require absolute runtime paths outside the store."; }
      { assertion = lib.all (name: builtins.match "[a-zA-Z0-9_-]+" name != null && runtimePath cfg.passwords.${name}.passwordFile && lib.hasPrefix "/" cfg.passwords.${name}.revisionFile) (builtins.attrNames cfg.passwords); message = "Chronicle password names must be safe path components, password files must be runtime paths and revision files must be absolute."; }
      { assertion = !(cfg.settings ? jdbcUrl || cfg.settings ? databaseUser || cfg.settings ? databasePasswordFile || cfg.settings ? databaseLimits); message = "Chronicle database settings are supplied by the database options, not settings."; }
      { assertion = lib.all (u: !(flag (u.admin or false)) || (builtins.isString (u.login or null) && builtins.isString (u.passwordHashFile or null))) settingsUsers; message = "smind.hm.services.chronicle.settings.users: admin = true requires a browser login and passwordHashFile."; }
    ] ++ native.assertions nativeArgs ++ settingsChecks ++ [ nativeIdentity ] ++ accounts.accountsAssertions {
      context = "smind.hm.services.chronicle.settings";
      settings = accountsView;
      users = lib.listToAttrs (lib.imap0 (index: u: lib.nameValuePair (toString index) { enabled = flag (u.enabled or false); admin = flag (u.admin or false); }) settingsUsers);
      keyFile = if provisionAccountsKey then accountsKeyFile else stringValue (accountSettings.keyFile or null);
      origin = stringValue (cfg.settings.allowedOrigin or null);
    };
    lib.ponygirls.chronicleServer = {
      inherit serverConfig proxyLocations;
      proxyHttpConfig = "limit_req_zone $binary_remote_addr zone=chronicle_login:1m rate=5r/m;";
    };
    systemd.user.services = {
      "${cfg.unitPrefix}-setup" = {
        Unit = { Description = "Prepare Chronicle credentials"; After = cfg.setupDependencies; Wants = cfg.setupDependencies; };
        Service = { Type = "oneshot"; ExecStart = setup; RemainAfterExit = true; UMask = "0077"; };
        Install.WantedBy = [ "default.target" ];
      };
      "${cfg.unitPrefix}" = (service "Chronicle session archive" serverDependencies "${cfg.package}/bin/chronicle-server serve ${serverConfig}") // {
        Unit = { Description = "Chronicle session archive"; After = serverDependencies; Requires = serverDependencies; X-Restart-Triggers = cfg.restartTriggers ++ restartOn serverDependencies; };
        Service = { ExecStart = "${cfg.package}/bin/chronicle-server serve ${serverConfig}"; Restart = "on-failure"; RestartSec = 10; TimeoutStopSec = 60; SuccessExitStatus = [ 143 ]; UMask = "0077"; NoNewPrivileges = true; };
      };
    } // lib.optionalAttrs (!isNative) postgresqlUnits;
    systemd.user.timers = lib.optionalAttrs (!isNative) {
      "${cfg.unitPrefix}-backup" = { Unit.Description = "Daily Chronicle backup"; Timer = { OnCalendar = "daily"; Persistent = true; }; Install.WantedBy = [ "timers.target" ]; };
    };
  };
}
