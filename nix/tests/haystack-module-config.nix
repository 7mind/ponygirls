# The configurations Haystack's two module families render, for PostgreSQL and for ClickHouse, given to the NATIVE
# server's check-config: every rendering must be accepted, with the credentials its unit loads (NixOS) or with fixture
# files in place of its runtime paths (Home Manager). Then what the server refuses: the faults the modules' assertions
# and option types keep out of a rendering, and the values of haystack-clickhouse-values.nix, on which the modules'
# rules and the server must agree (the evaluation checks evaluate the modules' side of the same table). This is what
# keeps the modules and the server's validation from drifting. No store is reached: check-config reaches none.
# The migration's unit (migrateStore.enable) is given to it too: the file with exactly what that unit loads, both
# stores' passwords among it, and the unit's own command line up to its command, with the heap bound where one is set;
# and the values of the heap bound (haystack-heap-values.nix) as the executable's `-Xmx<n>m`.
{ pkgs, nixpkgs, haystackPackage, haystackModule }:
let
  inherit (pkgs) lib;
  nixos = import ./haystack-nixos-clickhouse-eval.nix { inherit pkgs nixpkgs haystackModule; };
  # Home Manager: the stack's legacy binding, without flake inputs (every package of the fixtures is given).
  stores = import ./haystack-hm-store-variants.nix { inherit lib; };
  home = settings: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ (import ../hm/agentic-services-server.nix { inputs = { }; }) ./user-services-stub.nix ./agentic-services-legacy-config.nix { smind.hm.services.agentic.haystack = settings; } ];
  }).config;
  everything = stores.settings.clickhouseWithDatabase // {
    users.alice = { type = "human"; displayName = "Alice"; login = "alice"; passwordHashFile = "/run/secrets/alice-pbkdf2"; admin = true; tokens.laptop.tokenHashFile = "/run/secrets/alice-sha256"; };
    accounts = { enable = true; signup.enable = true; enrollment.enable = true; };
    retrieval.embedding = {
      operationUrl = "http://127.0.0.1:8081/v1/embeddings"; model = "fixture-embedding"; revision = "fixture-v1"; dimensions = 384; sendDimensions = false;
      documentPrefix = "passage: "; queryPrefix = "query: "; normalization = "cosine"; credentialFile = "/run/secrets/embedding-key";
      deadlineMs = 30000; maxResponseBytes = 1048576; maxBatch = 16; maxInputBytes = 16384; maxRequestBytes = 1048576;
    };
    indexing.allowOptIn = true;
  };
  # The same endpoint with the identity the embedding service reports: `manifestUrl` in the place of the space's members.
  reported = everything // {
    retrieval.embedding = builtins.removeAttrs everything.retrieval.embedding [ "model" "revision" "dimensions" "sendDimensions" "documentPrefix" "queryPrefix" "normalization" ]
      // { manifestUrl = "http://127.0.0.1:8081/v1/embeddings/manifest"; };
  };
  homes = lib.mapAttrs (_: home) (stores.settings // { inherit everything reported; });
  # The migration's unit under Home Manager, each store selected in turn and with a heap bound.
  migratingHomes = lib.mapAttrs (_: home) {
    migratingOnPostgresql = stores.settings.postgresqlWithClickhouse // { migrateStore.enable = true; };
    migratingOnClickhouse = stores.settings.clickhouseWithDatabase // { migrateStore.enable = true; };
    migratingBounded = stores.settings.postgresqlWithClickhouse // { migrateStore.enable = true; maxHeapMb = 256; };
  };
  spec = pkgs.writeText "haystack-module-config.json" (builtins.toJSON {
    nixos = nixos.native;
    hm = lib.mapAttrs (_: config: { configuration = config.lib.ponygirls.agenticServices.haystackConfig; }) homes;
    values = import ./haystack-clickhouse-values.nix;
    migrations = {
      nixos = nixos.migrations;
      hm = lib.mapAttrs (_: config: {
        configuration = config.lib.ponygirls.agenticServices.haystackConfig;
        command = config.systemd.user.services.ivm-haystack-migrate-store.Service.ExecStart;
      }) migratingHomes;
    };
    heap = import ./haystack-heap-values.nix;
  });
in
assert lib.all (config: lib.all (a: a.assertion) config.assertions) (builtins.attrValues homes ++ builtins.attrValues migratingHomes);
assert builtins.deepSeq nixos.checked true;
pkgs.runCommand "haystack-module-config" { nativeBuildInputs = [ pkgs.python3 ]; } ''
  python3 ${./haystack-module-config-test.py} ${haystackPackage}/bin/haystack-server ${spec}
  touch "$out"
''
