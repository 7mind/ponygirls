# The restart policy of the managed ClickHouse provider's server unit, as the ACTUAL exported NixOS module declares it
# (Restart, RestartSec, RestartMode, ExecStopPost, the start limit, the keys' Requires), under real systemd in one owned
# VM. The server's process and the key's provisioning are explicit stand-ins (a process that reports readiness and then
# stays, ends as it is told, or dies once its key is being provisioned; a key's unit that provisions nothing): a server
# that dies round after round within seconds cannot be had from the real server under emulation, where it needs
# longer than that to load. The real server's lifecycle is clickhouse-unit-graph-vm; a real consumer's is
# haystack-clickhouse-vm.
{ pkgs, clickhouseModule }:
let
  flags = "/run/restart-policy";
  # The key's stand-in adds a line here each time it begins: how the server's stand-in sees its key being provisioned.
  provisioning = "${flags}/rounds/provisioning";
  # Reports readiness as the unit's main process (Type=notify), then does what the flags say.
  standIn = pkgs.writeText "restart-policy-stand-in-server.py" ''
    import os, socket, sys, time
    def begun():
        try:
            return os.path.getsize("${provisioning}")
        except OSError:
            return 0
    if os.path.exists("${flags}/fail-to-start"):
        sys.exit(3)
    before = begun()
    notify = socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM)
    notify.connect(os.environ["NOTIFY_SOCKET"])
    notify.send(b"READY=1")
    if os.path.exists("${flags}/die-when-ready"):
        # Dies once its key is being provisioned (its unit is then starting), as a server that the first statement kills.
        while begun() == before:
            time.sleep(0.05)
        sys.exit(3)
    while True:
        time.sleep(3600)
  '';
  keyStandIn = pkgs.writeShellScript "restart-policy-stand-in-provision" ''
    echo provisioning >> ${provisioning}
    exec ${pkgs.coreutils}/bin/sleep 1
  '';
in pkgs.testers.runNixOSTest {
  name = "clickhouse-provider-server-unit-restart-policy";
  defaults = { lib, ... }: {
    virtualisation.useNixStoreImage = true;
    virtualisation.writableStore = true;
    virtualisation.writableStoreUseTmpfs = true;
    virtualisation.mountHostNixStore = false;
    virtualisation.useHostCerts = false;
    virtualisation.sharedDirectories = lib.mkForce { };
    virtualisation.vlans = lib.mkForce [ ];
    virtualisation.interfaces = lib.mkForce { };
    virtualisation.memorySize = 1024;
    virtualisation.cores = 2;
  };
  sshBackdoor.enable = false;
  # Prefer acceleration if available; TCG is still a real VM, never a skip.
  qemu.forceAccel = false;
  requiredFeatures.kvm = false;
  globalTimeout = 1500;
  nodes.server = { config, lib, ... }: {
    imports = [ clickhouseModule ];
    system.stateVersion = "26.11";
    ponygirls.serviceClickhouse = {
      enable = true;
      databases.probe = { passwordFile = "/var/lib/restart-policy/password"; createPassword = true; };
    };
    systemd.tmpfiles.rules = [ "d ${flags} 0755 root root -" "d ${flags}/rounds 0755 ponygirls-clickhouse ponygirls-clickhouse -" ];
    systemd.services = {
      # Every setting of the adapter's units but the processes they run.
      ponygirls-clickhouse.serviceConfig.ExecStart = lib.mkForce "${pkgs.python3}/bin/python3 ${standIn}";
      ponygirls-clickhouse-database-probe.serviceConfig.ExecStart = lib.mkForce keyStandIn;
      restart-policy-consumer = {
        description = "Explicitly synthetic consumer of the probe key";
        wantedBy = [ "multi-user.target" ];
        after = [ "ponygirls-clickhouse-database-probe.service" ];
        requires = [ "ponygirls-clickhouse-database-probe.service" ];
        serviceConfig.ExecStart = "${pkgs.coreutils}/bin/sleep infinity";
      };
    };
    environment.etc."restart-policy/snapshot" = { source = pkgs.writeShellScript "restart-policy-snapshot" ''exec ${pkgs.python3}/bin/python3 ${./service-unit-graph-snapshot.py} "$@"''; mode = "0555"; };
  };
  testScript = ''
    FLAGS = "${flags}"
    exec(compile(open("${./clickhouse-unit-restart-policy-vm.py}").read(), "clickhouse-unit-restart-policy-vm.py", "exec"))
  '';
}
