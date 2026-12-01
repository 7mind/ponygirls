# The managed ClickHouse provider's ACTUAL exported Home Manager module in the user manager of a lingering user, in one
# owned VM: the real server, the provider's script, a given and a created password. No system ClickHouse or PostgreSQL.
# The consumers are explicitly synthetic (clickhouse-unit-graph-consumer.py): no service is wired to this provider yet.
# Every unit shares alice's account: a user's privileges in ClickHouse do not keep its password file from another unit.
{ pkgs, clickhouseHmModule }:
let
  lib = pkgs.lib;
  hmSrc = pkgs.home-manager.src;
  hmTree = builtins.fetchTree { type = "tarball"; url = hmSrc.url; narHash = hmSrc.outputHash; };
  fixture = "/home/alice/graph-fixtures";
  state = "/home/alice/.local/state/graph-clickhouse";
  created = "/home/alice/.local/state/graph-clickhouse-created/manure-password";
  given = [ "haystack" "blabber" ];
  password = name: "synthetic-owned-hm-graph-only-${name}-clickhouse-password";
  consumer = config: key: let connection = config.ponygirls.serviceClickhouse.connections.${key}; in {
    Unit = { Description = "Explicitly synthetic consumer of the ${key} ClickHouse database"; After = [ connection.readinessUnit ]; Requires = [ connection.readinessUnit ]; };
    Service.ExecStart = "${pkgs.python3}/bin/python3 ${./clickhouse-unit-graph-consumer.py} ${connection.url} ${connection.database} ${connection.user} ${connection.passwordFile} ${key}";
    Install.WantedBy = [ "default.target" ];
  };
in pkgs.testers.runNixOSTest {
  name = "hm-clickhouse-provider-actual-user-manager-lifecycle";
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
    virtualisation.memorySize = 4096;
    virtualisation.cores = 2;
    # The server needs SSE 4.2 and POPCNT, which the emulated default CPU lacks.
    virtualisation.qemu.options = [ "-cpu max" ];
  };
  nodes.home = { config, lib, ... }: {
    imports = [ "${hmTree.outPath}/nixos" ];
    system.stateVersion = "26.11";
    assertions = [ { assertion = config.virtualisation.writableStore && config.virtualisation.writableStoreUseTmpfs && !config.virtualisation.mountHostNixStore && config.virtualisation.sharedDirectories == { } && builtins.elem "ro" config.fileSystems."/nix/.ro-store".options && config.fileSystems."/nix/store".overlay.upperdir == "/nix/.rw-store/upper"; message = "Unit graph VM requires guest-only tmpfs overlay over isolated read-only store image, never host store/shares"; } ];
    services.journald.settings.Journal.Storage = "persistent";
    users.users.alice = { isNormalUser = true; uid = 1000; linger = true; };
    environment.systemPackages = [ pkgs.curl ];
    # Known distinct synthetic values ONLY. No real host HOME/secret is copied.
    system.activationScripts.hmClickhouseGraphFixtures = { deps = [ "users" "groups" ]; text = ''
      install -d -m 0700 -o alice -g users ${fixture}
      ${lib.concatMapStrings (name: ''
        printf '%s\n' '${password name}' > ${fixture}/${name}-password
        chown alice:users ${fixture}/${name}-password
        chmod 0600 ${fixture}/${name}-password
      '') given}
    ''; };
    home-manager = { useGlobalPkgs = true; useUserPackages = true; users.alice = { config, lib, ... }: {
      imports = [ clickhouseHmModule ];
      home.stateVersion = "26.11";
      systemd.user.startServices = "sd-switch";
      ponygirls.serviceClickhouse = {
        enable = true;
        stateDirectory = state;
        databases = {
          haystack.passwordFile = "${fixture}/haystack-password";
          manure = { name = "manure_store"; user = "manure_service"; passwordFile = created; createPassword = true; };
        };
      };
      systemd.user.services = { graph-consumer-haystack = consumer config "haystack"; graph-consumer-manure = consumer config "manure"; };
    }; };
    systemd.services.home-manager-alice = { after = [ "user@1000.service" ]; requires = [ "user@1000.service" ]; };
    environment.etc."clickhouse-graph-user/snapshot" = { source = pkgs.writeShellScript "hm-clickhouse-graph-snapshot" ''
      export UNIT_GRAPH_MANAGER=user
      exec ${pkgs.python3}/bin/python3 ${./service-unit-graph-snapshot.py} "$@"
    ''; mode = "0555"; };
    # Another process on the server's port: with it there, a start attempt of the server fails (and is tried again).
    environment.etc."clickhouse-graph-user/hold-port" = { source = pkgs.writeShellScript "hm-clickhouse-graph-hold-port" ''
      exec ${pkgs.python3}/bin/python3 -c 'import socket, time; s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(("127.0.0.1", 18123)); s.listen(); time.sleep(3600)'
    ''; mode = "0555"; };
    environment.etc."clickhouse-graph-user/restart-evidence" = { source = pkgs.writeShellScript "hm-clickhouse-graph-restart-evidence" ''exec ${pkgs.python3}/bin/python3 ${./service-unit-graph-restart-evidence.py} "$@"''; mode = "0555"; };
    specialisation.added-key.configuration.home-manager.users.alice = { config, ... }: {
      ponygirls.serviceClickhouse.databases.blabber.passwordFile = "${fixture}/blabber-password";
      systemd.user.services.graph-consumer-blabber = consumer config "blabber";
    };
  };
  testScript = ''
    STATE = "${state}"
    FIXTURES = "${fixture}"
    CREATED = "${created}"
    exec(compile(open("${./hm-clickhouse-unit-graph-vm.py}").read(), "hm-clickhouse-unit-graph-vm.py", "exec"))
  '';
}
