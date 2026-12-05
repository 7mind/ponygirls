{ pkgs, nixpkgs, haystackModule }:
let
  system = pkgs.stdenv.hostPlatform.system;
  mkSystem = extra: (nixpkgs.lib.nixosSystem {
    inherit system;
    modules = [
      haystackModule
      ({ lib, ... }: lib.recursiveUpdate
        {
          system.stateVersion = "26.11";
          smind.services.haystack.enable = true;
          smind.services.haystack.database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/haystack"; passwordFile = "/run/secrets/haystack-database"; readinessUnit = "ponygirls-database-haystack.service"; };
        }
        extra)
    ];
  }).config;
  fullUsers = {
    operator = {
      type = "human";
      tokens.browser.tokenHashFile = "/run/secrets/human-sha";
    };
    w-agent = {
      type = "agent";
      tokens.default.tokenHashFile = "/run/secrets/agent-sha";
    };
  };
  fullClients = {
    alice.userId = "w-agent";
    alice.tokenId = "default";
    alice.tokenFile = "/run/secrets/agent-token";
  };
  full = mkSystem {
    smind.services.haystack.users = fullUsers;
    smind.services.haystack.clients = fullClients;
    smind.services.haystack.publicUrl = "https://memory.example.net";
  };
  serverOnly = mkSystem { smind.services.haystack.users = fullUsers; };
  externalEdge = mkSystem {
    smind.services.haystack.users = fullUsers;
    smind.services.haystack.clients = fullClients;
    smind.services.haystack.publicUrl = "https://memory.example.net";
    smind.services.haystack.proxy.enable = false;
  };
  # Negative cases run our module under evalModules with stubbed
  # NixOS options: full nixosSystem carries unrelated assertions
  # that fail in minimal configs. A case is refused by the
  # message of a failed assertion of ours; `accepted` holds the
  # same harness to a configuration that fails none.
  checked = extra: (nixpkgs.lib.evalModules {
    specialArgs = { pkgs = import nixpkgs { inherit system; }; };
    modules = [
      haystackModule
      ({ lib, ... }: {
        options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        options.warnings = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ ]; };
        options.services = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.systemd = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.networking = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.users = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
      })
      ({ lib, ... }: lib.recursiveUpdate
        { smind.services.haystack.enable = true;
      smind.services.haystack.database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/haystack"; passwordFile = "/run/secrets/haystack-database"; readinessUnit = "ponygirls-database-haystack.service"; }; }
        extra)
    ];
  }).config;
  failed = extra: map (a: a.message) (builtins.filter (a: !a.assertion) (checked extra).assertions);
  refused = needle: extra: failed extra != [ ] && nixpkgs.lib.all (nixpkgs.lib.hasInfix needle) (failed extra);
  accepted = failed {
    smind.services.haystack.users = fullUsers;
    smind.services.haystack.clients = fullClients;
    smind.services.haystack.publicUrl = "https://memory.example.net";
  } == [ ];
  humanMapping = refused "every clients.<account> mapping must reference an existing agent userId" {
    smind.services.haystack.users = fullUsers;
    smind.services.haystack.clients.alice = {
      userId = "operator";
      tokenId = "browser";
      tokenFile = "/run/secrets/x";
    };
  };
  unknownToken = refused "every clients.<account> mapping must reference an existing agent userId" {
    smind.services.haystack.users = fullUsers;
    smind.services.haystack.clients.alice = {
      userId = "w-agent";
      tokenId = "nope";
      tokenFile = "/run/secrets/x";
    };
  };
  firewallWithoutProxy = refused "proxy.openFirewall without proxy.enable" {
    smind.services.haystack.users = fullUsers;
    smind.services.haystack.clients = fullClients;
    smind.services.haystack.publicUrl = "https://memory.example.net";
    smind.services.haystack.proxy.enable = false;
    smind.services.haystack.proxy.openFirewall = true;
  };
  # The same module on ClickHouse (`storage`, `clickhouse`): its units, what it refuses, its configurations.
  onClickhouse = import ./haystack-nixos-clickhouse-eval.nix { inherit pkgs nixpkgs haystackModule; };
in
assert full.systemd.services.haystack.description != "";
assert builtins.elem "multi-user.target" full.systemd.services.haystack.wantedBy;
# Digest credentials load via LoadCredential, never store material.
assert builtins.elem "haystack-hash-w-agent-default:/run/secrets/agent-sha"
  full.systemd.services.haystack.serviceConfig.LoadCredential;
assert !full.services.postgresql.enable;
assert builtins.elem "database-password:/run/secrets/haystack-database" full.systemd.services.haystack.serviceConfig.LoadCredential;
# Setup waits for the database to exist (fresh clusters race without this).
assert builtins.elem "ponygirls-database-haystack.service" full.systemd.services.haystack-setup.after;
assert builtins.elem "ponygirls-database-haystack.service" full.systemd.services.haystack-setup.requires;
# Server-only host: we enable no proxy and open no firewall ports.
assert !serverOnly.services.nginx.enable;
assert serverOnly.networking.firewall.allowedTCPPorts == [ ];
# External edge (proxy.enable = false): no host virtual host and
# no firewall ports, but the service itself is unaffected.
assert !(externalEdge.services.nginx.virtualHosts ? "memory.example.net");
assert externalEdge.networking.firewall.allowedTCPPorts == [ ];
assert externalEdge.systemd.services.haystack.description != "";
# Full host: proxy on, firewall still closed unless asked.
assert full.services.nginx.virtualHosts ? "memory.example.net";
assert full.services.nginx.virtualHosts."memory.example.net".root == "${full.smind.services.haystack.package}/share/haystack/web";
assert full.services.nginx.virtualHosts."memory.example.net".locations."/".proxyPass == null;
assert full.services.nginx.virtualHosts."memory.example.net".locations."/api/".proxyWebsockets;
assert full.services.nginx.virtualHosts."memory.example.net".locations."/mcp".proxyWebsockets;
assert full.networking.firewall.allowedTCPPorts == [ ];
# PostgreSQL is the store unless `storage` says otherwise: the dump and its timer exist, no warning is given.
assert full.systemd.services ? haystack-backup && full.systemd.timers ? haystack-backup;
assert !(nixpkgs.lib.any (nixpkgs.lib.hasPrefix "smind.services.haystack") full.warnings);
# Human credentials and unknown tokens are rejected as mappings.
assert accepted;
assert humanMapping;
assert unknownToken;
# Firewall ports without a managed proxy are rejected.
assert firewallWithoutProxy;
assert builtins.deepSeq onClickhouse.checked true;
pkgs.runCommandLocal "haystack-nixos-eval-test" {
  nativeBuildInputs = [ pkgs.python3 pkgs.jq ];
  renderings = builtins.toJSON onClickhouse.renderings;
  expected = builtins.toJSON onClickhouse.expected;
  declaredEmbedding = builtins.toJSON onClickhouse.embeddings.declared.block;
  reportedEmbedding = builtins.toJSON onClickhouse.embeddings.reported.block;
} ''
  python3 ${./haystack-store-renderings-test.py} "$renderings" "$expected"
  # The embedding block of each kind, key for key: a declared one has no manifestUrl, a reported one no member of the space.
  jq -e --argjson block "$declaredEmbedding" '.retrieval.embedding == $block' ${onClickhouse.embeddings.declared.configuration}
  jq -e --argjson block "$reportedEmbedding" '.retrieval.embedding == $block' ${onClickhouse.embeddings.reported.configuration}
  touch $out
''
