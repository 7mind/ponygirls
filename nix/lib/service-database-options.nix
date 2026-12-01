# Connection consumer, never cluster ownership. Keep limits complete and finite.
# `optional`: for a service whose store is selected (service-clickhouse-options.nix). The option is then null until a
# definition gives it, so that a module can tell a PostgreSQL section that is given from one that is not; every
# definition that was valid stays valid and evaluates to what it did.
{ lib, name, limits ? { }, optional ? false }:
let inherit (lib) mkOption types;
  section = types.submodule { options = {
    jdbcUrl = mkOption { type = types.str; description = "Explicit credential-free JDBC TCP URL; provision separately with ponygirls.servicePostgres."; };
    user = mkOption { type = types.strMatching "[a-z_][a-z0-9_]*"; default = name; };
    passwordFile = mkOption { type = types.str; description = "Absolute private runtime database credential, never Nix store contents."; };
    readinessUnit = mkOption { type = types.nullOr types.str; default = null; description = "Independent database/extension readiness unit (not a daemon or another app). null only for independently provisioned external databases."; };
    limits = import ./jdbc-limits-options.nix ({ inherit lib; } // limits);
  }; };
in if optional then mkOption {
  type = types.nullOr section;
  default = null;
  description = "The PostgreSQL store. Required when storage is \"postgresql\" (the default). With storage \"clickhouse\" it may be given as well: it is then rendered beside the ClickHouse section and the service does not use it. Null: nothing of PostgreSQL is rendered.";
} else mkOption {
  type = section;
  default = { };
}
