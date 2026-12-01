# Haystack's store selections on the Home Manager stack's legacy binding (agentic-services-legacy-config.nix, which gives
# `database`): settings of smind.hm.services.agentic.haystack by name. agentic-services-hm-eval evaluates each, and
# haystack-module-config gives each one's configuration to the native check-config.
{ lib }:
rec {
  keyUnit = "ponygirls-clickhouse-database-haystack.service";
  connection = { url = "http://127.0.0.1:18123"; database = "haystack"; user = "haystack"; passwordFile = "/run/secrets/haystack-clickhouse"; readinessUnit = keyUnit; };
  # What the configuration's section holds of it.
  section = builtins.removeAttrs connection [ "readinessUnit" ];
  # A server the host does not provision: no readiness unit, a user without a password, a start wait.
  external = { url = "https://clickhouse.example.net:8443"; database = "Haystack_1"; user = "haystack reader"; startWaitMs = 30000; };
  alone = { storage = "clickhouse"; clickhouse = connection; database = lib.mkForce null; };
  settings = {
    postgresql = { };
    clickhouse = alone;
    # Both sections in one file, for the migration: each store selected in turn.
    clickhouseWithDatabase = { storage = "clickhouse"; clickhouse = connection; };
    postgresqlWithClickhouse = { clickhouse = connection; };
    external = alone // { clickhouse = external; };
  };
}
