# Chronicle's ACTUAL exported NixOS module and Home Manager module with `storage = "clickhouse"`, with the packaged server
# under real systemd, in four owned VMs: `system` and `systemfiles` (NixOS units), `home` and `homefiles` (the user manager
# of a lingering user). `system` and `home` keep the uploads in the store (`files.placement = "store"`), `systemfiles` and
# `homefiles` in a directory (`files.placement = "filesystem"`: `uploads` below the state directory, made by the modules'
# checked provisioning). Each VM has a plain ClickHouse server of the package set (services.clickhouse) that the test
# administers as an operator would: one Atomic database and one user that holds EXACTLY the privileges
# chronicle/docs/clickhouse-operator.md names (`grants` below), granted before the readiness unit is active. Observed on
# each: the server starts after its readiness unit and runs as the service's own user with the ClickHouse password loaded
# at runtime. In the store: a login, a restart, the first session read back and a new login through the second process.
# In the directory: the directory is the service's own with mode 0700; an upload ingested by a static token is read back
# byte for byte through a login, and the directory gained a regular file holding exactly the upload's bytes, every entry
# below it the service's own with no access for group or others; after a restart the second process renews the first
# process's session, reads the first upload back, and a second upload is read back and lands as a new file beside the
# first. Not observed here: the erase of a purged upload's file, a transfer, an inherited directory (the modules render no
# `inherited` member). No PostgreSQL is provisioned, migrated or backed up, no standby instance and no deletion grant
# exist. Passwords and the token are generated in the VMs; no password, token or cookie is on a command line the driver
# prints (request bodies, the bearer header and the cookie jars are files).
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
  # curl keeps the bearer and the HttpOnly cookie in private files. Only local fixture projections cross the
  # text-only VM driver boundary; every HTTP body is encoded/decoded in the guest.
  codec = import ./ueba-vm-client.nix {
    inherit pkgs;
    name = "chronicle-vm-codec";
    service = "chronicle";
    client = pkgs.writeText "chronicle-vm-codec.py" ''
      from contextlib import closing
      import json, sys
      from ueba_fixture import UebaFixture
      from ueba_vm_client import MAX_REPLY

      name = sys.argv[1]
      with closing(UebaFixture()) as wire:
          if name == "LoginRequest":
              body = {"login": "alice", "password": sys.stdin.read().strip()}
              sys.stdout.buffer.write(wire.encode("chronicle", name, body))
          elif name == "IngestRequest":
              sys.stdout.buffer.write(wire.encode("chronicle", name, json.load(sys.stdin)))
          else:
              payload = sys.stdin.buffer.read(MAX_REPLY + 1)
              assert len(payload) <= MAX_REPLY, "oversized guest response"
              print(json.dumps(wire.decode("chronicle", name, payload)))
    '';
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
        # The credential-bearing CREATE USER statement must not be a client argument.
        q() { printf '%s\n' "$1" | ${pkgs.clickhouse}/bin/clickhouse client; }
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
       ${codec}/bin/chronicle-vm-codec LoginRequest < ${directory}/login-password > ${directory}/login.ueba)
      chown ${owner} ${directory}/login-password ${directory}/alice.pbkdf2 ${directory}/login.ueba
    fi
  '';
  # The static token of the directory placement's uploads and the request header that carries it (curl reads it from
  # the file), made once.
  tokenId = "0b6c7f3e-9d2a-4f61-8e57-3a1d9c4b2e80";
  tokens = owner: directory: ''
    if [ ! -e ${directory}/token ]; then
      (umask 077; ${pkgs.openssl}/bin/openssl rand -base64 36 > ${directory}/token
       printf 'Authorization: Bearer %s\n' "$(cat ${directory}/token)" > ${directory}/auth.header)
      chown ${owner} ${directory}/token ${directory}/auth.header
    fi
  '';
  vm = { lib, ... }: {
    environment.systemPackages = [ codec ];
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
  # The two nodes of each service manager: `files` false keeps the uploads in the store, true in a directory
  # (files.placement = "filesystem"), written by a static token.
  systemNode = files: { config, ... }: {
    imports = [ chronicleModule (administered "${secrets}/clickhouse-password") ];
    system.stateVersion = "26.11";
    environment.systemPackages = [ pkgs.curl ];
    system.activationScripts.chronicleE2e = { deps = [ "users" "groups" ]; text = fixtures "root" secrets + lib.optionalString files (tokens "root" secrets); };
    smind.services.chronicle = {
      enable = true;
      package = chroniclePackage;
      publicUrl = "http://127.0.0.1:47330";
      allowInsecureHttp = true;
      users.alice = { login = "alice"; passwordHashFile = "${secrets}/alice.pbkdf2"; };
      storage = "clickhouse";
      clickhouse = endpoint "${secrets}/clickhouse-password" "chronicle-clickhouse-admin.service";
      search.indexDeadlineMs = 5000;
    } // models secrets // lib.optionalAttrs files {
      files.placement = "filesystem";
      staticTokens = [ { id = tokenId; userId = "alice"; name = "vm"; scopes = [ "Ingest" ]; tokenFile = "${secrets}/token"; } ];
    };
  };
  homeNode = files: { ... }: {
    imports = [ "${hmTree.outPath}/nixos" (administered "${home}/clickhouse-password") ];
    system.stateVersion = "26.11";
    environment.systemPackages = [ pkgs.curl ];
    users.users.alice = { isNormalUser = true; uid = 1000; linger = true; };
    system.activationScripts.chronicleE2e = { deps = [ "users" "groups" ]; text = fixtures "alice" home + lib.optionalString files (tokens "alice" home); };
    home-manager = { useGlobalPkgs = true; users.alice = { config, ... }: {
      imports = [ chronicleHmModule ];
      home.stateVersion = "26.11";
      systemd.user.startServices = "sd-switch";
      # The user manager's readiness unit: active once the store's user signs in to the system's server.
      systemd.user.services.clickhouse-chronicle-ready = {
        Unit.Description = "The ClickHouse database of Chronicle answers its user";
        Service = { Type = "oneshot"; RemainAfterExit = true; ExecStart = toString (pkgs.writeShellScript "clickhouse-chronicle-ready" ''
          # The last grant the administrator makes, held: the user exists and is granted.
          until printf 'X-ClickHouse-Key: %s\n' "$(cat ${home}/clickhouse-password)" | ${pkgs.curl}/bin/curl -sf -H "X-ClickHouse-User: chronicle" -H @- \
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
        } // models home // lib.optionalAttrs files {
          staticTokens = [ { id = tokenId; userId = "alice"; name = "vm"; scopes = [ "Ingest" ]; tokenFile = "${home}/token"; } ];
        };
      } // lib.optionalAttrs files { files.placement = "filesystem"; };
    }; };
    systemd.services.home-manager-alice = { after = [ "user@1000.service" ]; requires = [ "user@1000.service" ]; };
  };
in pkgs.testers.runNixOSTest {
  name = "chronicle-on-clickhouse";
  defaults = vm;
  sshBackdoor.enable = false;
  # Prefer acceleration if available; TCG is still a real VM, never a skip.
  qemu.forceAccel = false;
  requiredFeatures.kvm = false;
  globalTimeout = 3000;
  nodes.system = { config, ... }: { imports = [ (systemNode false) ]; };
  nodes.systemfiles = { config, ... }: { imports = [ (systemNode true) ]; };
  nodes.home = homeNode false;
  nodes.homefiles = homeNode true;
  testScript = ''
    import hashlib, json, shlex, uuid

    def as_user(machine, user, command):
        return command if user is None else "su - " + user + " -c " + shlex.quote("XDG_RUNTIME_DIR=/run/user/1000 " + command)

    def ctl(machine, user, args):
        return machine.succeed(as_user(machine, user, "systemctl " + ("--user " if user else "") + args)).strip()

    origin = "-H 'Origin: http://127.0.0.1:47330'"
    media = "application/x-baboon-ueba"

    def http(machine, path, reply_type, data=None, read=None, write=None, bearer=None, method="POST"):
        """The driver echoes commands, so login bodies, bearer headers and cookie jars stay in guest files."""
        parts = ["umask 077; curl -sS --max-filesize 8M -o /root/reply.ueba -w '%{http_code} %{content_type}' -X", method,
                 origin, "-H 'Accept: " + media + "'"]
        if data: parts.append("-H 'Content-Type: " + media + "' --data-binary @" + data)
        if read: parts.append("-b " + read)
        if write: parts.append("-c " + write)
        if bearer: parts.append("-H @" + bearer)
        answer = machine.succeed(" ".join(parts) + " http://127.0.0.1:47330" + path)
        assert answer.strip() == "200 " + media, "unexpected " + path + " status or media type"
        return json.loads(machine.succeed("chronicle-vm-codec " + reply_type + " < /root/reply.ueba"))

    def login(machine, base, jar):
        http(machine, "/api/login", "LoginResponse", data=base + "/login.ueba", write=jar)
        # The session cookie, HttpOnly: curl's jar writes its line with the prefix `#HttpOnly_`.
        machine.succeed("grep -q '^#HttpOnly_127.0.0.1' " + jar)
        return jar

    def refreshed(machine, jar):
        http(machine, "/api/session/refresh", "UserInfo", read=jar)

    def stamp(machine, user, unit, name):
        return int(ctl(machine, user, "show -P " + name + " " + unit))

    def serving(machine, user, unit):
        machine.wait_until_succeeds(as_user(machine, user, "systemctl " + ("--user " if user else "") + "is-active " + unit), timeout=1200)
        machine.wait_until_succeeds("curl -sf -o /dev/null -H 'Accept: " + media + "' http://127.0.0.1:47330/api/versions", timeout=1200)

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

    def upload(machine, base, name):
        """An ingest of one session by the static token: the body from a file, the bearer header from the private file
        curl reads it from. Its receipt and the upload's bytes."""
        content = '{"type":"session","id":"session","version":3}\n{"type":"message","id":"u","parentId":null,"message":{"role":"user","content":[{"type":"text","text":"vm %s"}]}}\n' % name
        sha = hashlib.sha256(content.encode()).hexdigest()
        body = dict(requestId=str(uuid.uuid4()), source=dict(collectorNamespace=str(uuid.uuid4()), discoveryRootId="native", format="Pi", producerSessionId="session", subagentId=None),
                    expectedRevision=0, digest=sha, completion="Quiescent", redacted=False,
                    metadata=dict(title=name, project=None, workdir=None, gitRemote=None, gitBranch=None, gitCommit=None, producer="pi", model=None, startedAt=None, endedAt=None, tags=[]),
                    messages=[dict(id="u", parentId=None, role="user", text="vm " + name, timestamp=None, recordIndex=1)],
                    files=[dict(path="session.jsonl", sha256=sha, content=content)])
        data = "/root/" + name + ".ueba"
        machine.succeed("printf '%s' " + shlex.quote(json.dumps(body)) + " | chronicle-vm-codec IngestRequest > " + data)
        return http(machine, "/api/ingest", "IngestReceipt", data=data, bearer=base + "/auth.header"), content

    def read_back(machine, jar, receipt, content):
        """The upload's bytes through a login's session, byte for byte."""
        at = "/api/raw/" + receipt["sessionId"] + "/" + str(receipt["revision"])
        manifest = http(machine, at, "RawManifest", read=jar, method="GET")
        assert machine.succeed("curl -sSf " + origin + " -b " + jar + " http://127.0.0.1:47330" + at + "/" + str(manifest["files"][0]["index"])) == content

    def objects(machine, root):
        """The regular files below the directory, each with the SHA-256 of its bytes, by the guest's own listing (no link is followed)."""
        listed = machine.succeed("find " + root + " -mindepth 1 -type f ! -name '*.lock' -exec sha256sum {} +")
        return {line.split()[1]: line.split()[0] for line in listed.splitlines()}

    def private(machine, root, owner):
        """The directory is the service's own with mode 0700, and every entry below it the service's own with no access
        for group or others."""
        assert machine.succeed("stat -c '%U %a' " + root).strip() == owner + " 700"
        assert machine.succeed("find " + root + " -mindepth 1 \\( ! -user " + owner + " -o -perm /077 \\) -print").strip() == ""

    def landed(machine, root, before, content):
        """What the directory gained since `before`: a regular file holding exactly the upload's bytes, and nothing of before went."""
        now = objects(machine, root)
        assert all(now.get(path) == sha for path, sha in before.items()), (before, now)
        sha = hashlib.sha256(content.encode()).hexdigest()
        assert [path for path in now if path not in before and now[path] == sha], (before, now)
        return now

    def accept_files(machine, user, unit, readiness, owner, base, root):
        serving(machine, user, unit)
        assert stamp(machine, user, readiness, "ActiveEnterTimestampMonotonic") <= stamp(machine, user, unit, "ExecMainStartTimestampMonotonic")
        pid = ctl(machine, user, "show -P MainPID " + unit)
        assert machine.succeed("stat -c %U /proc/" + pid).strip() == owner
        private(machine, root, owner)
        empty = objects(machine, root)
        jar = login(machine, base, "/tmp/files.jar")
        first = upload(machine, base, "first")
        read_back(machine, jar, *first)
        held = landed(machine, root, empty, first[1])
        private(machine, root, owner)
        ctl(machine, user, "restart " + unit)
        serving(machine, user, unit)
        # The second process renews the session the first wrote, reads the first upload back from the directory, and
        # writes a second one beside it.
        refreshed(machine, jar)
        read_back(machine, jar, *first)
        second = upload(machine, base, "second")
        read_back(machine, jar, *second)
        landed(machine, root, held, second[1])
        private(machine, root, owner)

    start_all()
    accept(system, None, "chronicle.service", "chronicle-clickhouse-admin.service", "chronicle", "${secrets}")
    home.wait_for_unit("home-manager-alice.service")
    accept(home, "alice", "chronicle.service", "clickhouse-chronicle-ready.service", "alice", "${home}")
    accept_files(systemfiles, None, "chronicle.service", "chronicle-clickhouse-admin.service", "chronicle", "${secrets}", "/var/lib/chronicle/uploads")
    homefiles.wait_for_unit("home-manager-alice.service")
    accept_files(homefiles, "alice", "chronicle.service", "clickhouse-chronicle-ready.service", "alice", "${home}", "/home/alice/.local/state/chronicle/uploads")
  '';
}
