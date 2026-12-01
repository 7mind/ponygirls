  { config, inputs, ... }:
  let
    manure = config.ponygirls.servicePostgres.connections.manure;
  in {
    imports = [ inputs.ponygirls.homeManagerModules.agenticServicesServer ];
    # Haystack's store: the key `haystack` of the managed ClickHouse.
    ponygirls.serviceClickhouse = {
      enable = true;
      stateDirectory = "/home/alice/.local/state/ponygirls-clickhouse";
      databases.haystack = { passwordFile = "/home/alice/.secrets/haystack-clickhouse"; createPassword = true; };
    };
    # Manure stays on PostgreSQL.
    ponygirls.servicePostgres = {
      enable = true;
      stateDirectory = "/home/alice/.local/state/ponygirls-postgres-18";
      databases.manure = { passwordFile = "/run/user/1000/secrets/manure-db"; schemas = [ "public" "manure" ]; };
    };
    smind.hm.services.agentic = {
      enable = true;
      stateDirectory = "/home/alice/.local/state/agentic-services";
      host = { hostname = "services.example.net"; address = "127.0.0.1"; };
      tls = { certificateFile = "/run/user/1000/services/cert.pem"; keyFile = "/run/user/1000/services/key.pem"; };
      crawl4ai.tokenFile = "/run/user/1000/secrets/crawl4ai";
      haystack = {
        agentTokenFile = "/run/user/1000/secrets/haystack";
        storage = "clickhouse";
        clickhouse = config.ponygirls.serviceClickhouse.connections.haystack;
      };
      manure = {
        agentTokenFile = "/run/user/1000/secrets/manure";
        database = {
          inherit (manure) jdbcUrl readinessUnit;
          user = manure.databaseUser;
          passwordFile = manure.databasePasswordFile;
          limits.maxConnections = manure.maxConnections;
        };
      };
    };
  }
