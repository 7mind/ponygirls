# The managed ClickHouse provider's ACTUAL exported NixOS module under real systemd in one owned VM: its own unit and
# system user, the per-key units with a real loaded credential and with a created password, and the real server. The
# consumers are explicitly synthetic (clickhouse-unit-graph-consumer.py): no service is wired to this provider yet, so
# no application module, HTTP API or protocol is in the VM. No host activation, store/dir/socket sharing or network.
{ pkgs, clickhouseModule }:
let
  lib = pkgs.lib;
  fixtures = "/etc/clickhouse-graph";
  created = "/var/lib/clickhouse-graph";
  # Known distinct synthetic values ONLY, readable by root alone: the provisioning unit gets its one through LoadCredential.
  password = name: "synthetic-owned-graph-only-${name}-clickhouse-password";
  # What the loaded-credential reader takes from a manifest: the provider's system user. Not the module's own manifest,
  # which names every key: this unit must stay the same unit when a key is added.
  contractManifest = pkgs.writeText "clickhouse-graph-contract-manifest.json" (builtins.toJSON { owner = "ponygirls-clickhouse"; });
  consumer = config: key: let connection = config.ponygirls.serviceClickhouse.connections.${key}; in {
    description = "Explicitly synthetic consumer of the ${key} ClickHouse database";
    wantedBy = [ "multi-user.target" ];
    after = [ connection.readinessUnit ];
    requires = [ connection.readinessUnit ];
    serviceConfig = {
      # A user of its own, as a service has: it reads nothing of the provider's but its loaded credential.
      DynamicUser = true;
      LoadCredential = [ "password:${connection.passwordFile}" ];
      ExecStart = "${pkgs.python3}/bin/python3 ${./clickhouse-unit-graph-consumer.py} ${connection.url} ${connection.database} ${connection.user} %d/password ${key}";
    };
  };
in pkgs.testers.runNixOSTest {
  name = "clickhouse-provider-actual-module-unit-lifecycle";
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
    # The server needs SSE 4.2 and POPCNT, which the emulated default CPU lacks; `max` is every feature the
    # accelerator or the emulation has.
    virtualisation.qemu.options = [ "-cpu max" ];
  };
  sshBackdoor.enable = false;
  # Prefer acceleration if available; TCG is still a real VM, never a skip.
  qemu.forceAccel = false;
  requiredFeatures.kvm = false;
  globalTimeout = 2100;
  nodes.server = { config, lib, ... }: {
    imports = [ clickhouseModule ];
    system.stateVersion = "26.11";
    assertions = [ { assertion = config.virtualisation.writableStore && config.virtualisation.writableStoreUseTmpfs && !config.virtualisation.mountHostNixStore && config.virtualisation.sharedDirectories == { } && builtins.elem "ro" config.fileSystems."/nix/.ro-store".options && config.fileSystems."/nix/store".overlay.upperdir == "/nix/.rw-store/upper"; message = "Unit graph VM requires guest-only tmpfs overlay over isolated read-only store image, never host store/shares"; } ];
    ponygirls.serviceClickhouse = {
      enable = true;
      databases = {
        haystack.passwordFile = "${fixtures}/haystack-password";
        manure = { name = "manure_store"; user = "manure_service"; passwordFile = "${created}/manure-password"; createPassword = true; };
      };
    };
    environment.etc = {
      "clickhouse-graph/haystack-password" = { text = password "haystack" + "\n"; mode = "0400"; };
      "clickhouse-graph/blabber-password" = { text = password "blabber" + "\n"; mode = "0400"; };
      "clickhouse-graph/snapshot" = { source = pkgs.writeShellScript "clickhouse-graph-snapshot" ''exec ${pkgs.python3}/bin/python3 ${./service-unit-graph-snapshot.py} "$@"''; mode = "0555"; };
      # Another process on the server's port: with it there, a start attempt of the server fails (and is tried again).
      "clickhouse-graph/hold-port" = { source = pkgs.writeShellScript "clickhouse-graph-hold-port" ''
        exec ${pkgs.python3}/bin/python3 -c 'import socket, time; s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(("127.0.0.1", 18123)); s.listen(); time.sleep(3600)'
      ''; mode = "0555"; };
      "clickhouse-graph/restart-evidence" = { source = pkgs.writeShellScript "clickhouse-graph-restart-evidence" ''exec ${pkgs.python3}/bin/python3 ${./service-unit-graph-restart-evidence.py} "$@"''; mode = "0555"; };
    };
    environment.systemPackages = [ pkgs.curl ];
    # Where the provisioning unit, as the provider's user, creates the password of the key that asks for one.
    systemd.tmpfiles.rules = [ "d ${created} 0700 ponygirls-clickhouse ponygirls-clickhouse -" ];
    systemd.services = {
      graph-consumer-haystack = consumer config "haystack";
      graph-consumer-manure = consumer config "manure";
      # The production reader of a loaded credential in its ACTUAL unit: the provider's user, systemd's own
      # credential directory and access lists. ExecStart, the credential and the dependency graph stay as they are.
      ponygirls-clickhouse-database-haystack.serviceConfig.ExecStartPre = [
        "${pkgs.python3}/bin/python3 ${./provider-loaded-systemd-contract.py} ${../clickhouse/provider.py} ${contractManifest} haystack"
      ];
    };
    specialisation.added-key.configuration = { config, ... }: {
      ponygirls.serviceClickhouse.databases.blabber.passwordFile = "${fixtures}/blabber-password";
      systemd.services.graph-consumer-blabber = consumer config "blabber";
    };
  };
  testScript = ''
    exec(compile(open("${./clickhouse-unit-graph-vm.py}").read(), "clickhouse-unit-graph-vm.py", "exec"))
  '';
}
