# Chronicle's ACTUAL exported NixOS module and Home Manager module with `storage = "clickhouse"`, each on the managed
# ClickHouse provider (ponygirls.serviceClickhouse) of its own service manager, with the packaged server and the real
# ClickHouse server under real systemd, in three owned VMs: `system` (NixOS units, uploads in the store), `home` (the user
# manager of a lingering user, uploads in the store) and `disk` (NixOS units, uploads on the filesystem), so that a refusal
# of the directory placement cannot hide whether the store placement works. Observed on each: the server starts after its
# readiness unit and runs as the service's own user with the ClickHouse password loaded at runtime; a login, a restart,
# the first session read back and a new login through the second process; on `disk` also the private upload directory
# the setup made, and a directory of another owner refused at start with nothing repaired, then served again once its
# owner is restored. No PostgreSQL is provisioned, migrated or backed up, no standby instance and no deletion grant exist.
# The passwords are generated inside the VMs and never printed.
# On demand only: `nix build .#onDemand.chronicle-clickhouse-vm` (never part of verify).
# Last run (15 Dec): red, both service managers' starts refused `store-grants` on the provider's user.
{ pkgs, nixpkgs, chronicleModule, chronicleHmModule, chroniclePackage }:
let
  lib = pkgs.lib;
  hmSrc = pkgs.home-manager.src;
  hmTree = builtins.fetchTree { type = "tarball"; url = hmSrc.url; narHash = hmSrc.outputHash; };
  secrets = "/var/lib/chronicle-e2e";
  home = "/home/alice/e2e";
  password = "vm-only-synthetic-login-password";
  # Unreachable models: a declared identity is never asked of them, and nothing here waits for an answer.
  models = credentials: {
    annotation = { endpoint = "http://127.0.0.1:9/v1/chat/completions"; model = "annotation-model"; revision = "vm-v1"; credentialFile = "${credentials}/annotation-key"; timeoutSeconds = 60; maxResponseBytes = 4194304;
      requestPolicy = { identity = "strict-json-schema:responseTokens2048"; responseTokens = 2048; body = { }; }; };
    embedding = { endpoint = "http://127.0.0.1:9/v1/embeddings"; model = "embedding-model"; revision = "vm-v1"; credentialFile = "${credentials}/embedding-key"; timeoutSeconds = 60; maxResponseBytes = 4194304; sendDimensions = false;
      dimensions = 3; queryPrefix = "query: "; documentPrefix = "document: "; };
  };
  # The credential files of the models (empty: no Authorization header) and the login's password hash, made once.
  fixtures = owner: directory: ''
    install -d -m 0700 -o ${owner} ${directory}
    for key in annotation-key embedding-key; do [ -e ${directory}/$key ] || install -m 0600 -o ${owner} /dev/null ${directory}/$key; done
    [ -e ${directory}/alice.pbkdf2 ] || { printf '%s\n' '${password}' | ${chroniclePackage}/bin/chronicle-server password-hash > ${directory}/alice.pbkdf2; chown ${owner} ${directory}/alice.pbkdf2; chmod 0600 ${directory}/alice.pbkdf2; }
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
    imports = [ chronicleModule ../nixos/service-clickhouse.nix ];
    system.stateVersion = "26.11";
    environment.systemPackages = [ pkgs.curl ];
    systemd.tmpfiles.rules = [ "d ${secrets}-clickhouse 0700 ponygirls-clickhouse ponygirls-clickhouse -" ];
    system.activationScripts.chronicleE2e = { deps = [ "users" "groups" ]; text = fixtures "root" secrets; };
    ponygirls.serviceClickhouse = { enable = true; databases.chronicle = { passwordFile = "${secrets}-clickhouse/password"; createPassword = true; }; };
    smind.services.chronicle = {
      enable = true;
      package = chroniclePackage;
      publicUrl = "http://127.0.0.1:47330";
      allowInsecureHttp = true;
      users.alice = { login = "alice"; passwordHashFile = "${secrets}/alice.pbkdf2"; };
      storage = "clickhouse";
      clickhouse = config.ponygirls.serviceClickhouse.connections.chronicle;
      search.indexDeadlineMs = 5000;
    } // models secrets;
  };
in pkgs.testers.runNixOSTest {
  name = "chronicle-on-managed-clickhouse";
  defaults = vm;
  sshBackdoor.enable = false;
  # Prefer acceleration if available; TCG is still a real VM, never a skip.
  qemu.forceAccel = false;
  requiredFeatures.kvm = false;
  globalTimeout = 3000;
  nodes.system = { config, ... }: { imports = [ systemNode ]; };
  nodes.disk = { config, ... }: { imports = [ systemNode ]; smind.services.chronicle.files.placement = "filesystem"; };
  nodes.home = { ... }: {
    imports = [ "${hmTree.outPath}/nixos" ];
    system.stateVersion = "26.11";
    environment.systemPackages = [ pkgs.curl ];
    users.users.alice = { isNormalUser = true; uid = 1000; linger = true; };
    system.activationScripts.chronicleE2e = { deps = [ "users" "groups" ]; text = fixtures "alice" home; };
    home-manager = { useGlobalPkgs = true; users.alice = { config, ... }: {
      imports = [ chronicleHmModule ../hm/service-clickhouse.nix ];
      home.stateVersion = "26.11";
      systemd.user.startServices = "sd-switch";
      ponygirls.serviceClickhouse = { enable = true; stateDirectory = "/home/alice/.local/state/e2e-clickhouse";
        databases.chronicle = { passwordFile = "/home/alice/.local/state/e2e-clickhouse-password/chronicle"; createPassword = true; }; };
      smind.hm.services.chronicle = {
        enable = true;
        package = chroniclePackage;
        storage = "clickhouse";
        clickhouse = config.ponygirls.serviceClickhouse.connections.chronicle;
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
    import json, shlex

    PASSWORD = "${password}"

    def as_user(machine, user, command):
        return command if user is None else "su - " + user + " -c " + shlex.quote("XDG_RUNTIME_DIR=/run/user/1000 " + command)

    def ctl(machine, user, args):
        return machine.succeed(as_user(machine, user, "systemctl " + ("--user " if user else "") + args)).strip()

    def http(machine, method, path, body=None, cookie=None):
        """Status, body and the session cookie of one request to the server, from inside the guest."""
        parts = ["curl -sS -o /tmp/answer -D /tmp/headers -w '%{http_code}' -X", method, "-H 'Origin: http://127.0.0.1:47330' -H 'Content-Type: application/json'"]
        if cookie: parts.append("-H " + shlex.quote("Cookie: " + cookie))
        if body is not None: parts.append("--data-binary " + shlex.quote(json.dumps(body)))
        status = int(machine.succeed(" ".join(parts) + " http://127.0.0.1:47330" + path))
        headers = machine.succeed("cat /tmp/headers")
        session = [l.split(":", 1)[1].strip().split(";")[0] for l in headers.splitlines() if l.lower().startswith("set-cookie:")]
        return status, machine.succeed("cat /tmp/answer"), (session[0] if session else None)

    def login(machine):
        status, body, cookie = http(machine, "POST", "/api/login", {"login": "alice", "password": PASSWORD})
        assert status == 200 and cookie, (status, body)
        return cookie

    def refreshed(machine, cookie):
        status, body, _ = http(machine, "POST", "/api/session/refresh", cookie=cookie)
        assert status == 200, (status, body)

    def stamp(machine, user, unit, name):
        return int(ctl(machine, user, "show -P " + name + " " + unit))

    def serving(machine, user, unit):
        machine.wait_until_succeeds(as_user(machine, user, "systemctl " + ("--user " if user else "") + "is-active " + unit), timeout=1200)
        machine.wait_until_succeeds("curl -sf http://127.0.0.1:47330/api/versions", timeout=1200)

    def accept(machine, user, unit, readiness, uploads, owner):
        serving(machine, user, unit)
        # The server started after its readiness unit was active.
        assert stamp(machine, user, readiness, "ActiveEnterTimestampMonotonic") <= stamp(machine, user, unit, "ExecMainStartTimestampMonotonic")
        pid = ctl(machine, user, "show -P MainPID " + unit)
        assert machine.succeed("stat -c %U /proc/" + pid).strip() == owner
        # The upload directory (a directory placement): provisioned, private, the service's own.
        if uploads: assert machine.succeed("stat -c '%U %a' " + uploads).strip() == owner + " 700"
        # Nothing of PostgreSQL, no standby or backup unit.
        units = machine.succeed(as_user(machine, user, "systemctl " + ("--user " if user else "") + "list-unit-files --no-legend"))
        assert not any(word in units for word in ["postgres", "chronicle-migrate", "chronicle-backup", "standby"]), units
        first = login(machine)
        refreshed(machine, first)
        ctl(machine, user, "restart " + unit)
        serving(machine, user, unit)
        # The second process reads the session the first one wrote, and writes again.
        refreshed(machine, first)
        login(machine)
        if not uploads: return
        # Another owner of the directory: refused at start, and nothing repaired.
        ctl(machine, user, "stop " + unit)
        machine.succeed("chown nobody " + uploads)
        machine.execute(as_user(machine, user, "systemctl " + ("--user " if user else "") + "start " + unit))
        machine.wait_until_succeeds(as_user(machine, user, "systemctl " + ("--user " if user else "") + "is-failed " + unit) + " || ! " +
            as_user(machine, user, "systemctl " + ("--user " if user else "") + "is-active " + unit), timeout=600)
        machine.fail("curl -sf http://127.0.0.1:47330/api/versions")
        assert machine.succeed("stat -c %U " + uploads).strip() == "nobody"
        machine.succeed("chown " + owner + " " + uploads)
        ctl(machine, user, "reset-failed " + unit)
        ctl(machine, user, "start " + unit)
        serving(machine, user, unit)
        refreshed(machine, first)

    start_all()
    readiness = "ponygirls-clickhouse-database-chronicle.service"
    accept(system, None, "chronicle.service", readiness, None, "chronicle")
    home.wait_for_unit("home-manager-alice.service")
    accept(home, "alice", "chronicle.service", readiness, None, "alice")
    accept(disk, None, "chronicle.service", readiness, "/var/lib/chronicle/uploads", "chronicle")
  '';
}
