# Chronicle's ACTUAL exported NixOS module and Home Manager module with `storage = "clickhouse"`, with the packaged server
# under real systemd, in two owned VMs: `system` (NixOS units) and `home` (the user manager of a lingering user), both with
# the uploads in the store (the shipped executable serves no directory placement: the operator page). Each VM has a plain
# ClickHouse server of the package set (services.clickhouse) that the test administers as an operator would: one Atomic
# database and one user that holds EXACTLY the privileges chronicle/docs/clickhouse-operator.md names (`grants` below),
# granted before the readiness unit is active. Observed on each: the server starts after its readiness unit and runs as
# the service's own user with the ClickHouse password loaded at runtime; a login, a restart, the first session read back
# and a new login through the second process. No PostgreSQL is provisioned, migrated or backed up, no standby instance
# and no deletion grant exist. Passwords are generated in the VMs; no password or cookie is on a command line the driver
# prints.
# On demand only: `nix build .#onDemand.chronicle-clickhouse-vm` (never part of verify).
{ pkgs, nixpkgs, chronicleModule, chronicleHmModule, chroniclePackage }:
let
  lib = pkgs.lib;
  hmSrc = pkgs.home-manager.src;
  hmTree = builtins.fetchTree { type = "tarball"; url = hmSrc.url; narHash = hmSrc.outputHash; };
  secrets = "/var/lib/chronicle-e2e";
  home = "/home/alice/e2e";
  # Unreachable models: a declared identity is never asked of them, and nothing here waits for an answer.
  models = credentials: {
    annotation = { endpoint = "http://127.0.0.1:9/v1/chat/completions"; model = "annotation-model"; revision = "vm-v1"; credentialFile = "${credentials}/annotation-key"; timeoutSeconds = 60; maxResponseBytes = 4194304;
      requestPolicy = { identity = "strict-json-schema:responseTokens2048"; responseTokens = 2048; body = { }; }; };
    embedding = { endpoint = "http://127.0.0.1:9/v1/embeddings"; model = "embedding-model"; revision = "vm-v1"; credentialFile = "${credentials}/embedding-key"; timeoutSeconds = 60; maxResponseBytes = 4194304; sendDimensions = false;
      dimensions = 3; queryPrefix = "query: "; documentPrefix = "document: "; };
  };
  # The privileges of the store's user: its database's, and the catalogue and row-policy reads of its checked start.
  grants = [ "SELECT, INSERT, CREATE TABLE ON chronicle.*" "SHOW TABLES ON chronicle.*" "SELECT ON system.mutations"
    "SELECT ON system.detached_tables" "SELECT ON system.parts" "SELECT ON system.row_policies" "SHOW ROW POLICIES ON *.*" ];
  # The administrator's unit: the database and the user with those grants, once the server answers. The readiness unit.
  administered = passwordFile: { ... }: {
    services.clickhouse.enable = true;
    services.clickhouse.usersConfig.users.default.access_management = 1;
    systemd.services.chronicle-clickhouse-admin = {
      after = [ "clickhouse.service" ]; requires = [ "clickhouse.service" ]; wantedBy = [ "multi-user.target" ];
      serviceConfig = { Type = "oneshot"; RemainAfterExit = true; };
      script = ''
        q() { ${pkgs.clickhouse}/bin/clickhouse client --query "$1"; }
        until q 'SELECT 1' >/dev/null 2>&1; do sleep 1; done
        q 'CREATE DATABASE IF NOT EXISTS chronicle ENGINE = Atomic'
        q "CREATE USER IF NOT EXISTS chronicle IDENTIFIED WITH sha256_password BY '$(cat ${passwordFile})'"
        ${lib.concatMapStringsSep "\n" (grant: "q 'GRANT ${grant} TO chronicle'") grants}
      '';
    };
  };
  endpoint = passwordFile: readinessUnit: { url = "http://127.0.0.1:8123"; database = "chronicle"; user = "chronicle"; inherit passwordFile readinessUnit; };
  # The credential files of the models (empty: no Authorization header), the login's password hash and the store user's
  # password, made once.
  fixtures = owner: directory: ''
    install -d -m 0700 -o ${owner} ${directory}
    [ -e ${directory}/clickhouse-password ] || { (umask 077; ${pkgs.openssl}/bin/openssl rand -hex 24 > ${directory}/clickhouse-password); chown ${owner} ${directory}/clickhouse-password; }
    for key in annotation-key embedding-key; do [ -e ${directory}/$key ] || install -m 0600 -o ${owner} /dev/null ${directory}/$key; done
    # The login's password, its hash for the server and the sign-in request's body (read by curl from the file).
    if [ ! -e ${directory}/alice.pbkdf2 ]; then
      (umask 077; ${pkgs.openssl}/bin/openssl rand -hex 16 > ${directory}/login-password
       ${chroniclePackage}/bin/chronicle-server password-hash < ${directory}/login-password > ${directory}/alice.pbkdf2
       printf '{"login":"alice","password":"%s"}' "$(cat ${directory}/login-password)" > ${directory}/login.json)
      chown ${owner} ${directory}/login-password ${directory}/alice.pbkdf2 ${directory}/login.json
    fi
  '';
  vm = { lib, ... }: {
    virtualisation.useNixStoreImage = true;
    # Writable overlay is guest-owned tmpfs over the isolated EROFS disk image. No host store/dirs/devices are shared.
    virtualisation.writableStore = true;
    virtualisation.writableStoreUseTmpfs = true;
    virtualisation.mountHostNixStore = false;
    virtualisation.useHostCerts = false;
    virtualisation.sharedDirectories = lib.mkForce { };
    virtualisation.vlans = lib.mkForce [ ];
    virtualisation.interfaces = lib.mkForce { };
    virtualisation.memorySize = 4096;
    virtualisation.cores = 2;
    # The ClickHouse server needs SSE 4.2 and POPCNT and the packaged server x86-64 level 3 with SHA, which the emulated
    # default CPU lacks; `max` is every feature the accelerator or the emulation has.
    virtualisation.qemu.options = [ "-cpu max" ];
  };
  systemNode = { config, ... }: {
    imports = [ chronicleModule (administered "${secrets}/clickhouse-password") ];
    system.stateVersion = "26.11";
    environment.systemPackages = [ pkgs.curl ];
    system.activationScripts.chronicleE2e = { deps = [ "users" "groups" ]; text = fixtures "root" secrets; };
    smind.services.chronicle = {
      enable = true;
      package = chroniclePackage;
      publicUrl = "http://127.0.0.1:47330";
      allowInsecureHttp = true;
      users.alice = { login = "alice"; passwordHashFile = "${secrets}/alice.pbkdf2"; };
      storage = "clickhouse";
      clickhouse = endpoint "${secrets}/clickhouse-password" "chronicle-clickhouse-admin.service";
      search.indexDeadlineMs = 5000;
    } // models secrets;
  };
in pkgs.testers.runNixOSTest {
  name = "chronicle-on-clickhouse";
  defaults = vm;
  sshBackdoor.enable = false;
  # Prefer acceleration if available; TCG is still a real VM, never a skip.
  qemu.forceAccel = false;
  requiredFeatures.kvm = false;
  globalTimeout = 3000;
  nodes.system = { config, ... }: { imports = [ systemNode ]; };
  nodes.home = { ... }: {
    imports = [ "${hmTree.outPath}/nixos" (administered "${home}/clickhouse-password") ];
    system.stateVersion = "26.11";
    environment.systemPackages = [ pkgs.curl ];
    users.users.alice = { isNormalUser = true; uid = 1000; linger = true; };
    system.activationScripts.chronicleE2e = { deps = [ "users" "groups" ]; text = fixtures "alice" home; };
    home-manager = { useGlobalPkgs = true; users.alice = { config, ... }: {
      imports = [ chronicleHmModule ];
      home.stateVersion = "26.11";
      systemd.user.startServices = "sd-switch";
      # The user manager's readiness unit: active once the store's user signs in to the system's server.
      systemd.user.services.clickhouse-chronicle-ready = {
        Unit.Description = "The ClickHouse database of Chronicle answers its user";
        Service = { Type = "oneshot"; RemainAfterExit = true; ExecStart = toString (pkgs.writeShellScript "clickhouse-chronicle-ready" ''
          # The last grant the administrator makes, held: the user exists and is granted.
          until ${pkgs.curl}/bin/curl -sf -H "X-ClickHouse-User: chronicle" -H "X-ClickHouse-Key: $(cat ${home}/clickhouse-password)" \
            --data-binary 'CHECK GRANT ${lib.last grants}' 'http://127.0.0.1:8123/?database=chronicle' | grep -qx 1; do sleep 1; done
        ''); };
        Install.WantedBy = [ "default.target" ];
      };
      smind.hm.services.chronicle = {
        enable = true;
        package = chroniclePackage;
        storage = "clickhouse";
        clickhouse = endpoint "${home}/clickhouse-password" "clickhouse-chronicle-ready.service";
        search.indexDeadlineMs = 5000;
        settings = {
          listenHost = "127.0.0.1"; listenPort = 47330; allowedOrigin = "http://127.0.0.1:47330"; secureCookies = false; allowInsecureHttp = true;
          users = [ { id = "alice"; login = "alice"; enabled = true; passwordHashFile = "${home}/alice.pbkdf2"; } ];
          maxBodyBytes = 8388608; maxFiles = 16; maxFileBytes = 4194304; maxMessages = 10000; sessionTtlSeconds = 2592000;
        } // models home;
      };
    }; };
    systemd.services.home-manager-alice = { after = [ "user@1000.service" ]; requires = [ "user@1000.service" ]; };
  };
  testScript = ''
    import shlex

    def as_user(machine, user, command):
        return command if user is None else "su - " + user + " -c " + shlex.quote("XDG_RUNTIME_DIR=/run/user/1000 " + command)

    def ctl(machine, user, args):
        return machine.succeed(as_user(machine, user, "systemctl " + ("--user " if user else "") + args)).strip()

    def http(machine, path, data=None, read=None, write=None):
        """The status of one POST to the server, from inside the guest. No secret is on the command line (the driver
        echoes it): the body comes from a file, and the session cookie stays in curl's cookie jars."""
        parts = ["curl -sS -o /dev/null -w '%{http_code}' -X POST -H 'Origin: http://127.0.0.1:47330' -H 'Content-Type: application/json'"]
        if data: parts.append("--data-binary @" + data)
        if read: parts.append("-b " + read)
        if write: parts.append("-c " + write)
        return int(machine.succeed(" ".join(parts) + " http://127.0.0.1:47330" + path))

    def login(machine, base, jar):
        assert http(machine, "/api/login", data=base + "/login.json", write=jar) == 200
        # The session cookie, HttpOnly: curl's jar writes its line with the prefix `#HttpOnly_`.
        machine.succeed("grep -q '^#HttpOnly_127.0.0.1' " + jar)
        return jar

    def refreshed(machine, jar):
        assert http(machine, "/api/session/refresh", read=jar) == 200

    def stamp(machine, user, unit, name):
        return int(ctl(machine, user, "show -P " + name + " " + unit))

    def serving(machine, user, unit):
        machine.wait_until_succeeds(as_user(machine, user, "systemctl " + ("--user " if user else "") + "is-active " + unit), timeout=1200)
        machine.wait_until_succeeds("curl -sf http://127.0.0.1:47330/api/versions", timeout=1200)

    def accept(machine, user, unit, readiness, owner, base):
        serving(machine, user, unit)
        # The server started after its readiness unit was active.
        assert stamp(machine, user, readiness, "ActiveEnterTimestampMonotonic") <= stamp(machine, user, unit, "ExecMainStartTimestampMonotonic")
        pid = ctl(machine, user, "show -P MainPID " + unit)
        assert machine.succeed("stat -c %U /proc/" + pid).strip() == owner
        # Nothing of PostgreSQL, no standby or backup unit.
        units = machine.succeed(as_user(machine, user, "systemctl " + ("--user " if user else "") + "list-unit-files --no-legend"))
        assert not any(word in units for word in ["postgres", "chronicle-migrate", "chronicle-backup", "standby"]), units
        first = login(machine, base, "/tmp/first.jar")
        refreshed(machine, first)
        ctl(machine, user, "restart " + unit)
        serving(machine, user, unit)
        # The second process reads the session the first one wrote, and writes again.
        refreshed(machine, first)
        login(machine, base, "/tmp/second.jar")

    start_all()
    accept(system, None, "chronicle.service", "chronicle-clickhouse-admin.service", "chronicle", "${secrets}")
    home.wait_for_unit("home-manager-alice.service")
    accept(home, "alice", "chronicle.service", "clickhouse-chronicle-ready.service", "alice", "${home}")
  '';
}
