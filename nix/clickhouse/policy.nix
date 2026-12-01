# Generic provider policy shared by both lifecycle adapters: the server's whole written configuration and the scripts.
# No app package is an input: changing a UI/ELF cannot restart ClickHouse or another application. `owner` is the system
# user of the NixOS units (the identity a loaded systemd credential is bound to); Home Manager has none.
{ lib, pkgs, cfg, owner ? null }:
let
  adminUser = "ponygirls_provider";
  adminHashVariable = "PONYGIRLS_CLICKHOUSE_ADMIN_SHA256";
  # Loggers that write a failed statement's text, and the values its error quotes, into the server's log
  # (README, "What reaches the log"). Each was seen to do so on 26.10.4.207; `shared-clickhouse` sends the statements.
  silentLoggers = [
    "executeQuery"
    "DynamicQueryHandler"
    "AsynchronousInsertQueue"
    "void DB::ParallelParsingInputFormat::onBackgroundException()"
  ];
  # The configuration is this and nothing else: no file of the package's is merged in, so a listener, an account, a
  # profile or a log table exists only if it is written here. README.md has one row per entry.
  settings = {
    listen_host = "127.0.0.1";
    http_port = cfg.port;
    path = "${cfg.stateDirectory}/data/";
    access_control_path = "${cfg.stateDirectory}/data/access/";
    timezone = "UTC";
    umask = "077";
    core_dump.size_limit = 0;
    send_crash_reports.enabled = false;
    logger = {
      level = cfg.logLevel;
      console = 1;
      levels.logger = map (name: { inherit name; level = "none"; }) silentLoggers;
    };
    allow_no_password = 0;
    allow_implicit_no_password = 0;
    allow_plaintext_password = 0;
    access_control_improvements = {
      users_without_row_policies_can_read_rows = true;
      select_from_system_db_requires_grant = true;
      select_from_information_schema_requires_grant = true;
      table_engines_require_grant = true;
    };
    profiles.default = { };
    users.${adminUser} = {
      password_sha256_hex."@from_env" = adminHashVariable;
      networks.ip = "127.0.0.1";
      profile = "default";
      access_management = 1;
    };
  };
  # JSON is YAML: the server reads this file as it is.
  configuration = pkgs.writeText "ponygirls-clickhouse.yaml" (builtins.toJSON settings + "\n");
  manifestOf = name: databases: pkgs.writeText name (builtins.toJSON {
    inherit (cfg) stateDirectory port;
    inherit owner adminUser adminHashVariable databases;
    versionLine = lib.versions.majorMinor cfg.package.version;
    server = "${cfg.package}/bin/clickhouse";
    configuration = toString configuration;
  });
  # The server's own manifest names no database, and a key's names that key alone: adding, changing or removing a key
  # changes neither the server's unit nor another key's.
  serverManifest = manifestOf "ponygirls-clickhouse-server.json" { };
  keyManifest = key: manifestOf "ponygirls-clickhouse-database-${key}.json" { ${key} = cfg.databases.${key}; };
  manifest = manifestOf "ponygirls-clickhouse.json" cfg.databases;
  run = command: file: "${pkgs.python3}/bin/python3 ${./provider.py} ${command} ${file}";
  script = name: command: pkgs.writeShellScript name ''
    set -euo pipefail
    umask 077
    exec ${command}
  '';
in {
  inherit settings configuration manifest serverManifest keyManifest adminUser silentLoggers;
  # The server unit's start limit in both adapters: the 21st start request within 60 s is refused (README, "Lifecycle").
  startLimit = { startLimitIntervalSec = 60; startLimitBurst = 20; };
  provision = key: script "ponygirls-clickhouse-database-${key}" "${run "provision" (keyManifest key)} ${lib.escapeShellArg key}";
  provisionSystemd = key: script "ponygirls-clickhouse-database-${key}-loaded-credential"
    "${run "provision" (keyManifest key)} ${lib.escapeShellArg key} --loaded-systemd-credential";
  init = script "ponygirls-clickhouse-init" (run "init" serverManifest);
  # init, then the server itself on the written configuration, as this script's process.
  start = script "ponygirls-clickhouse" (run "serve" serverManifest);
}
