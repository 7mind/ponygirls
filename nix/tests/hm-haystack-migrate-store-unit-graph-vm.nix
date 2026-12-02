# The unit of Haystack's migration between the stores (haystack.migrateStore.enable) as the ACTUAL exported Home
# Manager module renders it, in the user manager of a lingering user, in one owned VM: that nothing starts it, that
# it and the server refuse to start beside each other, that a start brings up both stores' readiness units first and
# their restart does not start it, that it ends with its command's exit status and is started again without a reset,
# that a switch which changes its file neither starts a failed one nor touches a running one, and that the heap bound
# stands before the command; and the refusals where no start is asked for by hand: while the server waits for its
# automatic restart after a failed exit, at that restart itself, for a server without its mark, and for both units
# started in one request. The unit graph only: the server's executable and the two readiness units are explicitly
# synthetic (no store is reached; the cut-over itself, with the native server and both stores, is
# haystack-migrate-store-vm, of the NixOS module). The crawler, the search engine and the proxy are not this check's
# subject: their units are the module's, and nothing activates them here.
{ pkgs, agenticHmModule }:
let
  lib = pkgs.lib;
  hmSrc = pkgs.home-manager.src;
  hmTree = builtins.fetchTree { type = "tarball"; url = hmSrc.url; narHash = hmSrc.outputHash; };
  fixture = "/home/alice/graph-fixtures";
  # While `hold` exists a migrate-store waits; it ends with the status in `exit-status` (0 without the file). A serve
  # ends with status 1 once `crash` exists, as a server that fails does, and at once at every start while it exists. A
  # migrate fails while `fail-migrate` exists.
  standIn = pkgs.writeShellScriptBin "haystack-server" ''
    # An explicitly synthetic haystack-server for the unit graph: it reads no configuration and reaches no store.
    heap=""
    case "''${1:-}" in -Xmx*) heap="$1 "; shift ;; esac
    echo "stand-in haystack-server: ''${heap}$1" >&2
    case "$1" in
      check-config) exit 0 ;;
      migrate) if [ -e ${fixture}/fail-migrate ]; then exit 1; fi; exit 0 ;;
      serve)
        while [ ! -e ${fixture}/crash ]; do ${pkgs.coreutils}/bin/sleep 0.2; done
        echo "stand-in haystack-server: serve ends with status 1" >&2
        exit 1 ;;
      migrate-store)
        while [ -e ${fixture}/hold ]; do ${pkgs.coreutils}/bin/sleep 0.2; done
        status=0
        if [ -e ${fixture}/exit-status ]; then status="$(${pkgs.coreutils}/bin/cat ${fixture}/exit-status)"; fi
        echo "stand-in haystack-server: migrate-store ends with status $status" >&2
        exit "$status" ;;
    esac
    exit 64
  '';
  readiness = name: {
    Unit.Description = "Explicitly synthetic readiness unit of the ${name} store";
    Service = { Type = "oneshot"; RemainAfterExit = true; ExecStart = "${pkgs.coreutils}/bin/true"; };
    Install.WantedBy = [ "default.target" ];
  };
in pkgs.testers.runNixOSTest {
  name = "hm-haystack-migration-unit-actual-user-manager-graph";
  requiredFeatures.kvm = false;
  qemu.forceAccel = false;
  globalTimeout = 2100;
  sshBackdoor.enable = false;
  defaults = { lib, ... }: {
    virtualisation.useNixStoreImage = true;
    # Writable overlay is guest-owned tmpfs over the isolated EROFS disk image.
    # No host store/dirs/devices are shared or made writable.
    virtualisation.writableStore = true;
    virtualisation.writableStoreUseTmpfs = true;
    virtualisation.mountHostNixStore = false;
    virtualisation.useHostCerts = false;
    virtualisation.sharedDirectories = lib.mkForce { };
    virtualisation.vlans = lib.mkForce [ ];
    virtualisation.interfaces = lib.mkForce { };
    virtualisation.memorySize = 2048;
    virtualisation.cores = 2;
  };
  nodes.home = { config, lib, ... }: {
    imports = [ "${hmTree.outPath}/nixos" ];
    system.stateVersion = "26.11";
    assertions = [ { assertion = config.virtualisation.writableStore && config.virtualisation.writableStoreUseTmpfs && !config.virtualisation.mountHostNixStore && config.virtualisation.sharedDirectories == { } && builtins.elem "ro" config.fileSystems."/nix/.ro-store".options && config.fileSystems."/nix/store".overlay.upperdir == "/nix/.rw-store/upper"; message = "Unit graph VM requires guest-only tmpfs overlay over isolated read-only store image, never host store/shares"; } ];
    services.journald.settings.Journal.Storage = "persistent";
    users.users.alice = { isNormalUser = true; uid = 1000; linger = true; };
    # Known synthetic values ONLY. No real host HOME/secret is copied.
    system.activationScripts.hmHaystackMigrationFixtures = { deps = [ "users" "groups" ]; text = ''
      install -d -m 0700 -o alice -g users ${fixture}
      for name in haystack-token crawl-token; do
        printf '%s\n' '${lib.concatStrings (lib.genList (_: "A") 43)}' > ${fixture}/$name
        chown alice:users ${fixture}/$name
        chmod 0600 ${fixture}/$name
      done
    ''; };
    home-manager = { useGlobalPkgs = true; useUserPackages = true; users.alice = { lib, ... }: {
      imports = [ agenticHmModule ];
      home.stateVersion = "26.11";
      systemd.user.startServices = "sd-switch";
      smind.hm.services.agentic = {
        enable = true;
        unitPrefix = "ivm";
        stateDirectory = "/home/alice/.local/state/graph-agentic";
        setupDependencies = [ ];
        host = { hostname = "localhost"; address = "127.0.0.1"; scheme = "http"; };
        searxng.package = pkgs.hello;
        crawl4ai = { package = pkgs.hello; tokenFile = "${fixture}/crawl-token"; };
        static.enable = false;
        manure.enable = false;
        haystack = {
          package = standIn;
          agentTokenFile = "${fixture}/haystack-token";
          # Both sections: places that nothing listens at and files that do not exist (the stand-in reads neither).
          database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:1/haystack"; passwordFile = "${fixture}/absent-postgresql-password"; readinessUnit = "graph-store-postgresql.service"; };
          clickhouse = { url = "http://127.0.0.1:1"; database = "haystack"; user = "haystack"; passwordFile = "${fixture}/absent-clickhouse-password"; readinessUnit = "graph-store-clickhouse.service"; };
          migrateStore.enable = true;
        };
      };
      systemd.user.services = lib.genAttrs [ "ivm-searxng" "ivm-crawl4ai-redis" "ivm-crawl4ai" "ivm-services-proxy" ] (_: { Install.WantedBy = lib.mkForce [ ]; })
        // { graph-store-postgresql = readiness "PostgreSQL"; graph-store-clickhouse = readiness "ClickHouse"; };
    }; };
    systemd.services.home-manager-alice = { after = [ "user@1000.service" ]; requires = [ "user@1000.service" ]; };
    # A generation whose files of the server's unit and of the migration's unit differ: the heap bound.
    specialisation.heap-bound.configuration.home-manager.users.alice.smind.hm.services.agentic.haystack.maxHeapMb = 64;
  };
  testScript = ''
    FIXTURES = "${fixture}"
    exec(compile(open("${./hm-haystack-migrate-store-unit-graph-vm.py}").read(), "hm-haystack-migrate-store-unit-graph-vm.py", "exec"))
  '';
}
