{ lib, maxQueued ? 32, statementTimeoutMs ? 30000, lockTimeoutMs ? 5000, idleTransactionTimeoutMs ? 30000, socketTimeoutMs ? 40000, runtimeSizing ? false }:
let inherit (lib) mkOption types;
  # The shared database runtime's optional members (ponygirls.runtime.JdbcPoolSizing, DatabaseWait), null when unset.
  optional = min: max: description: mkOption { type = types.nullOr (types.ints.between min max); default = null; inherit description; };
in mkOption {
  default = { };
  type = types.submodule { options = {
    maxConnections = mkOption { type = types.ints.between 1 256; default = 8; };
    maxQueued = mkOption { type = types.ints.between 0 1024; default = maxQueued; };
  } // builtins.mapAttrs (_: default: mkOption { type = types.ints.between 1 3600000; inherit default; }) {
    queueTimeoutMs = 5000; connectTimeoutMs = 5000;
    inherit statementTimeoutMs lockTimeoutMs idleTransactionTimeoutMs socketTimeoutMs;
  } // lib.optionalAttrs runtimeSizing {
    startWaitMs = optional 1000 3600000 "How long a start waits for the database to accept queries (null: the runtime's 120 s).";
    requestConnections = optional 1 1024 "Connections of the request admission; set together with backgroundConnections (null with it: maxConnections - 2 halved).";
    backgroundConnections = optional 0 1024 "Connections of the background admission (retention, live hints, the embedding worker); 0 shares the request admission.";
  }; };
}
