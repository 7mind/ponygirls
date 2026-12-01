{ config, lib, pkgs, ... }:
let
  inherit (lib) mkOption types;
  cfg = config.ponygirls.serviceClickhouse;
  runtimePath = p: lib.hasPrefix "/" p && !(lib.hasPrefix "/nix/store/" p);
  identifier = types.strMatching "[a-z_][a-z0-9_]{0,62}";
  values = builtins.attrValues cfg.databases;
  distinct = list: builtins.length (lib.unique list) == builtins.length list;
in {
  options.ponygirls.serviceClickhouse = {
    enable = lib.mkEnableOption "the managed single-node ClickHouse provider (independent of application enable flags)";
    package = mkOption { type = types.package; default = pkgs.clickhouse; description = "The server. Its version line is the one the storage engine's checks ran on; another line is refused."; };
    port = mkOption { type = types.port; default = 18123; description = "The HTTP interface on 127.0.0.1: the server's only listener."; };
    stateDirectory = mkOption { type = types.str; description = "A state root of this provider's own: it is marked when new, and an unmarked or foreign one is refused."; };
    logLevel = mkOption { type = types.enum [ "information" "warning" "error" "fatal" ]; default = "information"; description = "What the server writes to its unit's log. The finer levels are not offered: they print statements and request addresses, which hold values."; };
    databases = mkOption {
      default = { };
      type = types.attrsOf (types.submodule ({ name, ... }: { options = {
        name = mkOption { type = identifier; default = name; };
        user = mkOption { type = identifier; default = name; };
        passwordFile = mkOption { type = types.str; description = "Private runtime file, never plaintext/store material: one line of visible ASCII. Existing contents are preserved."; };
        createPassword = mkOption { type = types.bool; default = false; description = "Explicit permission to create a missing random credential (never replace an existing one)."; };
      }; }));
      description = "Independent provisioned databases, each with one restricted user; do not derive this set from app enable flags. No automatic deletion/credential rotation.";
    };
    manifestFile = mkOption { type = types.path; readOnly = true; description = "Generated nonsecret provider manifest (runtime credential references only)."; };
    connections = mkOption { type = types.attrsOf types.anything; readOnly = true; description = "The endpoint fields of each database and its readiness unit, for service consumers."; };
  };
  config = lib.mkIf cfg.enable {
    assertions = [
      { assertion = lib.all (key: builtins.match "[a-z_][a-z0-9_]*" key != null) (builtins.attrNames cfg.databases); message = "Shared ClickHouse database keys must be safe unit-name identifiers."; }
      { assertion = lib.versions.majorMinor cfg.package.version == "26.10"; message = "Shared ClickHouse is pinned to the 26.10 line, the one the storage engine's settings were examined on (shared/clickhouse-runtime/README.md); another line needs that examination and this provider's checks again."; }
      { assertion = runtimePath cfg.stateDirectory && lib.all (d: runtimePath d.passwordFile) values; message = "ClickHouse state/passwords must be absolute runtime paths outside the store."; }
      { assertion = distinct (map (d: d.user) values) && distinct (map (d: d.name) values); message = "Shared ClickHouse needs distinct databases AND distinct users."; }
      { assertion = lib.all (d: !(builtins.elem d.user [ "default" "ponygirls_provider" ]) && !(builtins.elem d.name [ "default" "system" "information_schema" ])) values; message = "Application users/databases cannot be administrative or reserved."; }
    ];
    ponygirls.serviceClickhouse.connections = lib.mapAttrs (key: d: {
      url = "http://127.0.0.1:${toString cfg.port}";
      database = d.name;
      user = d.user;
      passwordFile = d.passwordFile;
      readinessUnit = "ponygirls-clickhouse-database-${key}.service";
    }) cfg.databases;
  };
}
