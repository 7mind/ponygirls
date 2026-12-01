  { config, inputs, ... }:
  {
    imports = [ inputs.ponygirls.nixosModules.haystack ];
    ponygirls.serviceClickhouse = {
      enable = true;
      databases.haystack.passwordFile = "/run/secrets/haystack-clickhouse";
    };
    smind.services.haystack = {
      enable = true;
      publicUrl = "https://memory.example.net";
      storage = "clickhouse";
      clickhouse = config.ponygirls.serviceClickhouse.connections.haystack;
      users.alice = { type = "human"; tokens.laptop.tokenHashFile = "/run/secrets/haystack-alice-sha256"; };
    };
  }
