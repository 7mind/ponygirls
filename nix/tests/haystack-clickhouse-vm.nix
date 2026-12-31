# Haystack's ACTUAL exported NixOS module with `storage = "clickhouse"` on the managed ClickHouse provider
# (ponygirls.serviceClickhouse, whose adapter the module imports), with the real native server and the real ClickHouse
# server, under real systemd in one owned VM: the units' order at boot, the API with a configured token, a restart and
# a death of the ClickHouse server's unit, a ClickHouse server that does not answer for a while, and a boot whose first
# start attempt of the ClickHouse server fails. Its configuration also holds a PostgreSQL section, for a database and a
# password file that do not exist: a store that is not selected is not needed. A second VM serves on the managed
# PostgreSQL and is switched, in one activation, to a configuration that adds the ClickHouse provider (which creates
# the key's password) and Haystack's `clickhouse` section while PostgreSQL stays selected: the activation restarts
# Haystack's two units once (their configuration file changes) and the service must serve again without a start by
# hand, reading what was written before. The API token and the stores' passwords are generated inside the VMs and never printed. No host activation,
# store/dir/socket sharing or network.
{ pkgs, haystackModule, haystackPackage }:
let
  client = import ./ueba-vm-client.nix {
    inherit pkgs;
    name = "haystack-e2e-client";
    service = "haystack";
    client = ./haystack-clickhouse-vm-client.py;
  };
  secrets = "/var/lib/haystack-e2e";
  # Where the provider's unit, as the provider's user, creates the key's password.
  created = "/var/lib/haystack-e2e-clickhouse";
  armed = "${secrets}/fail-first-start";
  failed = "/run/haystack-e2e-first-start-failed";
  # While armed: the first start attempt of the ClickHouse server's unit in a boot fails (not with status 1, which the
  # provider keeps for what it refuses for good and does not try again).
  failFirstStart = pkgs.writeShellScript "haystack-e2e-fail-first-start" ''
    if [ -e ${armed} ] && [ ! -e ${failed} ]; then
      ${pkgs.coreutils}/bin/touch ${failed}
      echo "haystack-clickhouse-vm: the first start attempt of this boot is made to fail" >&2
      exit 2
    fi
  '';
  # Both VMs: the module, the client, and the secrets generated once in the guest, for root only: the API token with its
  # digest for the server, and a password for the PostgreSQL provider's database.
  common = {
    imports = [ haystackModule ];
    system.stateVersion = "26.11";
    system.activationScripts.haystackE2eToken = ''
      ${pkgs.coreutils}/bin/install -d -m 0700 ${secrets}
      if [ ! -e ${secrets}/token.sha256 ]; then
        (umask 077; ${pkgs.python3}/bin/python3 -c 'import hashlib, pathlib, secrets, sys
      directory = pathlib.Path(sys.argv[1])
      token = secrets.token_urlsafe(32)
      (directory / "token").write_text(token + "\n")
      (directory / "token.sha256").write_text(hashlib.sha256(token.encode()).hexdigest() + "\n")
      (directory / "postgres-password").write_text(secrets.token_urlsafe(32) + "\n")' ${secrets})
      fi
    '';
    environment.systemPackages = [ pkgs.curl ];
    environment.etc = {
      "haystack-e2e/client" = { source = "${client}/bin/haystack-e2e-client"; mode = "0555"; };
      "haystack-e2e/snapshot" = { source = pkgs.writeShellScript "haystack-e2e-snapshot" ''exec ${pkgs.python3}/bin/python3 ${./service-unit-graph-snapshot.py} "$@"''; mode = "0555"; };
    };
  };
in pkgs.testers.runNixOSTest {
  name = "haystack-on-managed-clickhouse-native-server";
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
    # The ClickHouse server needs SSE 4.2 and POPCNT and the native Haystack server x86-64 level 3 with SHA, which the
    # emulated default CPU lacks; `max` is every feature the accelerator or the emulation has.
    virtualisation.qemu.options = [ "-cpu max" ];
  };
  sshBackdoor.enable = false;
  # Prefer acceleration if available; TCG is still a real VM, never a skip.
  qemu.forceAccel = false;
  requiredFeatures.kvm = false;
  globalTimeout = 2100;
  nodes.switching = { config, lib, ... }: {
    imports = [ common ];
    ponygirls.servicePostgres = { enable = true; databases.haystack.passwordFile = "${secrets}/postgres-password"; };
    smind.services.haystack = let connection = config.ponygirls.servicePostgres.connections.haystack; in {
      enable = true;
      package = haystackPackage;
      database = { inherit (connection) jdbcUrl readinessUnit; user = connection.databaseUser; passwordFile = connection.databasePasswordFile; limits.maxConnections = connection.maxConnections; };
      users.e2e = { type = "agent"; tokens.vm.tokenHashFile = "${secrets}/token.sha256"; };
    };
    # The preparation of a cut-over, in one activation: the provider with a password it creates, and the section.
    specialisation.clickhouse-section.configuration = { config, ... }: {
      ponygirls.serviceClickhouse = { enable = true; databases.haystack = { passwordFile = "${created}/password"; createPassword = true; }; };
      smind.services.haystack.clickhouse = config.ponygirls.serviceClickhouse.connections.haystack;
      systemd.tmpfiles.rules = [ "d ${created} 0700 ponygirls-clickhouse ponygirls-clickhouse -" ];
    };
  };
  nodes.server = { config, lib, ... }: {
    imports = [ common ];
    assertions = [ { assertion = config.virtualisation.writableStore && config.virtualisation.writableStoreUseTmpfs && !config.virtualisation.mountHostNixStore && config.virtualisation.sharedDirectories == { } && builtins.elem "ro" config.fileSystems."/nix/.ro-store".options && config.fileSystems."/nix/store".overlay.upperdir == "/nix/.rw-store/upper"; message = "The VM requires a guest-only tmpfs overlay over an isolated read-only store image, never host store/shares"; } ];
    ponygirls.serviceClickhouse = {
      enable = true;
      databases.haystack = { passwordFile = "${created}/password"; createPassword = true; };
    };
    smind.services.haystack = {
      enable = true;
      package = haystackPackage;
      storage = "clickhouse";
      clickhouse = config.ponygirls.serviceClickhouse.connections.haystack;
      users.e2e = { type = "agent"; tokens.vm.tokenHashFile = "${secrets}/token.sha256"; };
      # A PostgreSQL section beside the selected ClickHouse, for a database and a password file that do not exist.
      database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:1/absent"; passwordFile = "${secrets}/absent-postgres-password"; };
    };
    systemd.tmpfiles.rules = [ "d ${created} 0700 ponygirls-clickhouse ponygirls-clickhouse -" ];
    systemd.services.ponygirls-clickhouse.serviceConfig.ExecStartPre = [ "+${failFirstStart}" ];
  };
  testScript = ''
    SECRETS = "${secrets}"
    PASSWORD = "${created}/password"
    ARMED = "${armed}"
    FAILED = "${failed}"
    exec(compile(open("${./haystack-clickhouse-vm.py}").read(), "haystack-clickhouse-vm.py", "exec"))
  '';
}
