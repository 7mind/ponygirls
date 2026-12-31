# Chronicle on MongoDB under real service managers, in two owned VMs (on demand: `nix build .#onDemand.chronicle-mongodb-vm`,
# never part of verify), one a placement of the upload bytes, each the same host: a real single-member replica set that ENFORCES
# authentication (key file, --auth), with one principal of its own for each server; the shipped package as the NixOS system
# service and as the Home Manager user service of a lingering user, each on its own database and port.
#   host: the bytes in the store (files.placement = "store"). Observed for both services: the server is not active before the
#   test releases its readiness unit; the service's actual user; no principal's password in the journal; authenticated writes
#   and reads through the API, a restart, and reads and writes after it. Observed for the system service only: the order and
#   the requirement of the units, the absent migration unit and backup timer, and that the rendered file holds no password (the
#   user unit's text is the subject of the module check `chronicle-hm-server`).
#   dirhost: the bytes in a directory (files.placement = "filesystem": `uploads` below the state directory, made by the
#   modules' provisioning). Observed for both services: not active before the readiness unit is released, then started as the
#   service's own user; an upload written and read back through the API; the directory the service's with mode 0700, and
#   every object file in it the service's with no group or other access, the upload's bytes in one of them; a restart (a new
#   main process), the first upload read back and a second one written through the second process, both in the directory; no
#   principal's password in the journal. A refused start ends the wait for the port at once with the server's failure line.
# Every secret is generated inside the guest; the password of the test's login is a fixed fake one. No host store, directory,
# socket or network is shared.
{ pkgs, nixpkgs, chronicleModule, chronicleHmModule, chroniclePackage }:
let
  lib = nixpkgs.lib;
  hmSrc = pkgs.home-manager.src;
  hmTree = builtins.fetchTree { type = "tarball"; url = hmSrc.url; narHash = hmSrc.outputHash; };
  secrets = "/var/lib/vm-secrets";
  userSecrets = "/home/alice/vm-secrets";
  fakePassword = "vm-alice-password-not-a-secret";
  # The hash of the fake password, made by the shipped package's own `password-hash` when the check is built.
  aliceHash = pkgs.runCommand "chronicle-mongodb-vm-alice-hash" { } ''
    printf '%s\n' ${fakePassword} | ${chroniclePackage}/bin/chronicle-server password-hash > $out
  '';
  python = pkgs.python3.withPackages (p: [ p.pymongo ]);
  # Initiates the replica set over the localhost exception, then makes the administrator and one principal a database.
  setup = pkgs.writeText "vm-mongodb-setup.py" ''
    import pymongo, sys, time
    secrets = sys.argv[1]
    def read(name): return open(f"{secrets}/{name}").read().strip()
    local = pymongo.MongoClient("mongodb://127.0.0.1:27017/?directConnection=true", serverSelectionTimeoutMS=900000)
    local.admin.command("replSetInitiate", {"_id": "rs0", "members": [{"_id": 0, "host": "127.0.0.1:27017"}]})
    while not local.admin.command("hello").get("isWritablePrimary"): time.sleep(0.5)
    local.admin.command("createUser", "vm-admin", pwd=read("mongodb-admin"), roles=["root"])
    admin = pymongo.MongoClient("mongodb://127.0.0.1:27017/?replicaSet=rs0", username="vm-admin", password=read("mongodb-admin"), authSource="admin")
    for user, database in (("chronicle-system", "chronicle_system"), ("chronicle-user", "chronicle_user")):
        admin.admin.command("createUser", user, pwd=read(user), roles=[{"role": r, "db": database} for r in ("readWrite", "dbAdmin")])
  '';
  # The API client of the test: an ingest by the static token, the stored bytes read back through a login, and a replay.
  client = import ./ueba-vm-client.nix {
    inherit pkgs;
    name = "chronicle-vm-client";
    service = "chronicle";
    client = pkgs.writeText "vm-chronicle-client.py" ''
      import hashlib, json, os, sys, uuid
      from ueba_vm_client import GuestApi

      def run(api, port, token_file, state, name):
          origin = {"Origin": f"http://127.0.0.1:{port}"}
          bearer = {**origin, "Authorization": "Bearer " + open(token_file).read().strip()}
          login = {"login": "alice", "password": "${fakePassword}"}
          status, _, headers = api.call("/api/login", "LoginResponse", "LoginRequest", login, origin)
          assert status == 200, status
          cookie = {**origin, "Cookie": headers["Set-Cookie"].split(";")[0]}
          def ingest(body):
              status, receipt, _ = api.call("/api/ingest", "IngestReceipt", "IngestRequest", body, bearer)
              assert status == 200, status
              return receipt
          def raw(receipt):
              path = f"/api/raw/{receipt['sessionId']}/{receipt['revision']}"
              status, manifest, _ = api.call(path, "RawManifest", headers=cookie)
              assert status == 200, status
              return api.download(f"{path}/{manifest['files'][0]['index']}", cookie).decode()
          # Local replay state is a projection; both attempts go through the binary contract.
          seen = json.load(open(state)) if os.path.exists(state) else {}
          for old, (body, receipt) in seen.items():
              assert ingest(body) == receipt, old
              assert raw(receipt) == body["files"][0]["content"], old
          content = '{"type":"session","id":"session","version":3}\n{"type":"message","id":"u","parentId":null,"message":{"role":"user","content":[{"type":"text","text":"vm %s"}]}}\n' % name
          sha = hashlib.sha256(content.encode()).hexdigest()
          body = dict(requestId=str(uuid.uuid4()), source=dict(collectorNamespace=str(uuid.uuid4()), discoveryRootId="native", format="Pi", producerSessionId="session", subagentId=None),
                      expectedRevision=0, digest=sha, completion="Quiescent", redacted=False,
                      metadata=dict(title=name, project=None, workdir=None, gitRemote=None, gitBranch=None, gitCommit=None, producer="pi", model=None, startedAt=None, endedAt=None, tags=[]),
                      messages=[dict(id="u", parentId=None, role="user", text="vm " + name, timestamp=None, recordIndex=1)],
                      files=[dict(path="session.jsonl", sha256=sha, content=content)])
          receipt = ingest(body)
          assert raw(receipt) == content
          seen[name] = (body, receipt)
          json.dump(seen, open(state, "w"))
          print(f"vm client: {len(seen) - 1} earlier sessions read back, one written")

      with GuestApi("chronicle", int(sys.argv[1])) as api:
          run(api, *sys.argv[1:])
    '';
  };
  endpoints = credentials: {
    annotation = { endpoint = "http://127.0.0.1:1/v1/chat/completions"; model = "annotation-model"; revision = "vm-v1"; credentialFile = "${credentials}/annotation-key"; timeoutSeconds = 60; maxResponseBytes = 4194304; requestPolicy = { identity = "strict-json-schema:responseTokens2048"; responseTokens = 2048; body = { }; }; };
    embedding = { endpoint = "http://127.0.0.1:1/v1/embeddings"; model = "embedding-model"; revision = "vm-v1"; credentialFile = "${credentials}/embedding-key"; timeoutSeconds = 60; maxResponseBytes = 4194304; dimensions = 8; sendDimensions = false; queryPrefix = "query: "; documentPrefix = "document: "; };
  };
  mongodb = database: user: passwordFile: readinessUnit: { hosts = [ "127.0.0.1:27017" ]; replicaSet = "rs0"; inherit database readinessUnit; login = { inherit user passwordFile; authSource = "admin"; }; };
  tokenId = "6f1f8f0e-3c55-4f8e-9a51-2b0c6f3f7a11";
in pkgs.testers.runNixOSTest {
  name = "chronicle-on-mongodb-service-managers";
  requiredFeatures.kvm = false;
  qemu.forceAccel = false;
  sshBackdoor.enable = false;
  defaults = { lib, ... }: {
    virtualisation.useNixStoreImage = true;
    virtualisation.writableStore = true;
    virtualisation.writableStoreUseTmpfs = true;
    virtualisation.mountHostNixStore = false;
    virtualisation.useHostCerts = false;
    virtualisation.sharedDirectories = lib.mkForce { };
    virtualisation.vlans = lib.mkForce [ ];
    virtualisation.interfaces = lib.mkForce { };
    virtualisation.memorySize = 6144;
    virtualisation.cores = 2;
    # mongod needs AVX, which the emulated default CPU lacks: `max` is every feature the accelerator or the emulation has.
    virtualisation.qemu.options = [ "-cpu max" ];
  };
  # The same host twice, apart from where the upload bytes lie (the store placement's node is `host`).
  nodes = lib.mapAttrs (_: placement: { config, lib, ... }: {
    imports = [ chronicleModule "${hmTree.outPath}/nixos" ];
    system.stateVersion = "26.11";
    users.users.alice = { isNormalUser = true; uid = 1000; linger = true; };
    users.users.mongodb = { isSystemUser = true; group = "mongodb"; };
    users.groups.mongodb = { };
    environment.systemPackages = [ python pkgs.curl client ];
    # The secrets, generated once in the guest: root's, mongod's key, and the lingering user's own.
    system.activationScripts.vmSecrets = { deps = [ "users" "groups" ]; text = ''
      gen() { (umask 077; ${pkgs.openssl}/bin/openssl rand -base64 36 > "$1"); }
      install -d -m 0700 ${secrets} /var/lib/vm-mongodb-key
      install -d -m 0700 -o alice -g users ${userSecrets}
      if [ ! -e ${secrets}/mongodb-admin ]; then
        for f in mongodb-admin chronicle-system token; do gen ${secrets}/$f; done
        gen /var/lib/vm-mongodb-key/key; chown mongodb:mongodb /var/lib/vm-mongodb-key /var/lib/vm-mongodb-key/key; chmod 0400 /var/lib/vm-mongodb-key/key
        install -m 0600 /dev/null ${secrets}/annotation-key; install -m 0600 /dev/null ${secrets}/embedding-key
        install -m 0600 ${aliceHash} ${secrets}/alice.hash
        for f in chronicle-user token; do gen ${userSecrets}/$f; done
        cp ${userSecrets}/chronicle-user ${secrets}/chronicle-user
        install -m 0600 /dev/null ${userSecrets}/annotation-key; install -m 0600 /dev/null ${userSecrets}/embedding-key
        install -m 0600 ${aliceHash} ${userSecrets}/alice.hash
        chown -R alice:users ${userSecrets}
      fi
    ''; };
    systemd.services.vm-mongodb = {
      wantedBy = [ "multi-user.target" ];
      serviceConfig = { User = "mongodb"; Group = "mongodb"; StateDirectory = "vm-mongodb"; ExecStart = "${pkgs.mongodb-ce}/bin/mongod --replSet rs0 --bind_ip 127.0.0.1 --port 27017 --dbpath /var/lib/vm-mongodb --keyFile /var/lib/vm-mongodb-key/key --auth"; };
    };
    systemd.services.vm-mongodb-setup = {
      wantedBy = [ "multi-user.target" ]; after = [ "vm-mongodb.service" ]; requires = [ "vm-mongodb.service" ];
      serviceConfig = { Type = "oneshot"; RemainAfterExit = true; ExecStart = "${python}/bin/python3 ${setup} ${secrets}"; };
    };
    # The readiness the system service waits for: active only once the test released it (and the principals exist).
    systemd.services.vm-chronicle-ready = {
      after = [ "vm-mongodb-setup.service" ]; requires = [ "vm-mongodb-setup.service" ];
      serviceConfig = { Type = "oneshot"; RemainAfterExit = true; ExecStart = "${pkgs.coreutils}/bin/test -e /run/vm-release"; };
    };
    smind.services.chronicle = {
      enable = true;
      package = chroniclePackage;
      publicUrl = "http://127.0.0.1:47330";
      loopbackDevelopment = true;
      proxy.enable = false;
      users.alice = { login = "alice"; passwordHashFile = "${secrets}/alice.hash"; };
      staticTokens = [ { id = tokenId; userId = "alice"; name = "vm"; scopes = [ "Ingest" ]; tokenFile = "${secrets}/token"; } ];
      annotation = builtins.removeAttrs (endpoints secrets).annotation [ "maxResponseBytes" "timeoutSeconds" ];
      embedding = builtins.removeAttrs (endpoints secrets).embedding [ "maxResponseBytes" "timeoutSeconds" "sendDimensions" ];
      storage = "mongodb";
      mongodb = mongodb "chronicle_system" "chronicle-system" "${secrets}/chronicle-system" "vm-chronicle-ready.service";
      search.indexDeadlineMs = 5000;
      files.placement = placement;
    };
    home-manager = { useGlobalPkgs = true; useUserPackages = true; users.alice = { ... }: {
      imports = [ chronicleHmModule ];
      home.stateVersion = "26.11";
      systemd.user.startServices = "sd-switch";
      # The user manager's own readiness unit, released by the test.
      systemd.user.services.vm-user-ready = { Unit.Description = "VM readiness of the user's MongoDB"; Service = { Type = "oneshot"; RemainAfterExit = true; ExecStart = "${pkgs.coreutils}/bin/test -e /home/alice/vm-release"; }; };
      smind.hm.services.chronicle = {
        enable = true;
        package = chroniclePackage;
        stateDirectory = "/home/alice/.local/state/vm-chronicle";
        storage = "mongodb";
        mongodb = mongodb "chronicle_user" "chronicle-user" "${userSecrets}/chronicle-user" "vm-user-ready.service";
        search.indexDeadlineMs = 5000;
        files.placement = placement;
        settings = {
          listenHost = "127.0.0.1"; listenPort = 47331; allowedOrigin = "http://127.0.0.1:47331"; secureCookies = false;
          users = [ { id = "alice"; login = "alice"; passwordHashFile = "${userSecrets}/alice.hash"; enabled = true; admin = false; } ];
          staticTokens = [ { id = tokenId; userId = "alice"; name = "vm"; scopes = [ "Ingest" ]; tokenFile = "${userSecrets}/token"; } ];
          maxBodyBytes = 8388608; maxFiles = 16; maxFileBytes = 4194304; maxMessages = 10000; sessionTtlSeconds = 43200;
        } // endpoints userSecrets;
      };
    }; };
    systemd.services.home-manager-alice = { after = [ "user@1000.service" ]; requires = [ "user@1000.service" ]; };
  }) { host = "store"; dirhost = "filesystem"; };
  testScript = ''
    USER = "runuser -u alice -- env XDG_RUNTIME_DIR=/run/user/1000 DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/1000/bus "
    def user(command): return host.succeed(USER + command)
    def client(port, token, state, name): return host.succeed(f"chronicle-vm-client {port} {token} {state} {name}")
    def leaked(name, journal): return host.execute(f"{journal} --no-pager | grep -F -q -f {name}")[0] == 0
    host.start()
    dirhost.start()
    host.wait_for_unit("vm-mongodb-setup.service", timeout=1800)
    host.wait_for_unit("multi-user.target", timeout=1800)
    # Held by its readiness: the server has not started; no migration unit, no backup timer.
    host.fail("systemctl is-active chronicle.service")
    host.fail("systemctl cat chronicle-migrate.service")
    assert "backup" not in host.succeed("systemctl list-unit-files --no-legend 'chronicle*'")
    assert "vm-chronicle-ready.service" in host.succeed("systemctl show -p After --value chronicle.service")
    assert "vm-chronicle-ready.service" in host.succeed("systemctl show -p Requires --value chronicle.service")
    # Access control is enforced: a client without a login is refused by the server.
    host.fail("${python}/bin/python3 -c 'import pymongo; pymongo.MongoClient(\"mongodb://127.0.0.1:27017/?replicaSet=rs0\").chronicle_system.x.find_one()'")
    host.succeed("touch /run/vm-release && systemctl start chronicle.service")
    host.wait_for_open_port(47330, timeout=1800)
    pid = host.succeed("systemctl show -p MainPID --value chronicle.service").strip()
    assert host.succeed(f"stat -c %U /proc/{pid}").strip() == "chronicle"
    # The ancestry of the state directory as the unit sees it, for the record.
    print(host.succeed("stat -c '%U %G %a %n' / /var /var/lib /var/lib/chronicle; findmnt -no FSTYPE,OPTIONS -T /var/lib/chronicle"))
    rendered = host.succeed("systemctl show -p ExecStart --value chronicle.service").split("argv[]=")[1].split()[2]
    host.fail(f"grep -F -q -f ${secrets}/chronicle-system {rendered}")
    client(47330, "${secrets}/token", "/root/system.json", "first")
    host.succeed("systemctl restart chronicle.service")
    host.wait_for_open_port(47330, timeout=1800)
    client(47330, "${secrets}/token", "/root/system.json", "after-restart")
    # The user manager's service: held, released, served, restarted, served again.
    host.wait_until_succeeds(USER + "systemctl --user cat chronicle.service", timeout=1800)
    host.fail(USER + "systemctl --user is-active chronicle.service")
    host.succeed("runuser -u alice -- touch /home/alice/vm-release")
    user("systemctl --user start chronicle.service")
    host.wait_for_open_port(47331, timeout=1800)
    upid = user("systemctl --user show -p MainPID --value chronicle.service").strip()
    assert host.succeed(f"stat -c %U /proc/{upid}").strip() == "alice"
    client(47331, "${userSecrets}/token", "/root/user.json", "first")
    user("systemctl --user restart chronicle.service")
    host.wait_for_open_port(47331, timeout=1800)
    client(47331, "${userSecrets}/token", "/root/user.json", "after-restart")
    # No password of a principal in the journal of either manager.
    for name in ("${secrets}/chronicle-system", "${secrets}/chronicle-user"):
        assert not leaked(name, "journalctl -b"), name

    # ---- dirhost: the bytes in a directory ----
    import time
    def dclient(port, token, state, name): return dirhost.succeed(f"chronicle-vm-client {port} {token} {state} {name}")
    def listening(port, journal):
        # Tied to its two conditions: the port accepts a request, or the server told its failure line (which ends the wait at once).
        deadline = time.monotonic() + 1800
        while time.monotonic() < deadline:
            told = dirhost.execute(f"{journal} --no-pager -o cat | grep -a -F 'chronicle failure'")
            if told[0] == 0: raise Exception(f"the server refused its start: {told[1].strip()}")
            if dirhost.execute(f"curl -sf -H 'Accept: application/x-baboon-ueba' -o /dev/null http://127.0.0.1:{port}/api/versions")[0] == 0: return
            time.sleep(1)
        raise Exception(f"port {port} did not open")
    def uploads(directory, owner, names):
        # Found without following links: the directory the service's with mode 0700; every object file the service's, with no group
        # or other access; each named upload's bytes in an object file of the directory itself.
        assert dirhost.succeed(f"stat -c '%U %a' {directory}").strip() == f"{owner} 700"
        listed = dirhost.succeed(f"find -P {directory}/objects -type f -printf '%u %m %p\\n'").strip().splitlines()
        assert listed, f"no object file in {directory}"
        for line in listed:
            user, mode, _ = line.split(" ", 2)
            assert user == owner and int(mode, 8) & 0o077 == 0, line
        for name in names:
            dirhost.succeed(f"grep -r -l -F 'vm {name}' {directory}/objects")
        print(f"{directory}: " + "; ".join(listed))
    dirhost.wait_for_unit("vm-mongodb-setup.service", timeout=1800)
    dirhost.wait_for_unit("multi-user.target", timeout=1800)
    # The system service: held by its readiness, then started as its own user.
    dirhost.fail("systemctl is-active chronicle.service")
    assert "vm-chronicle-ready.service" in dirhost.succeed("systemctl show -p Requires --value chronicle.service")
    dirhost.succeed("touch /run/vm-release && systemctl start chronicle.service")
    listening(47330, "journalctl -u chronicle.service")
    first = dirhost.succeed("systemctl show -p MainPID --value chronicle.service").strip()
    assert dirhost.succeed(f"stat -c %U /proc/{first}").strip() == "chronicle"
    dclient(47330, "${secrets}/token", "/root/system.json", "first")
    uploads("/var/lib/chronicle/uploads", "chronicle", ["first"])
    dirhost.succeed("systemctl restart chronicle.service")
    listening(47330, "journalctl -u chronicle.service")
    second = dirhost.succeed("systemctl show -p MainPID --value chronicle.service").strip()
    assert second != first and dirhost.succeed(f"stat -c %U /proc/{second}").strip() == "chronicle"
    dclient(47330, "${secrets}/token", "/root/system.json", "after-restart")
    uploads("/var/lib/chronicle/uploads", "chronicle", ["first", "after-restart"])
    # The user manager's service: held, released, started as alice, restarted, served again.
    dirhost.wait_until_succeeds(USER + "systemctl --user cat chronicle.service", timeout=1800)
    dirhost.fail(USER + "systemctl --user is-active chronicle.service")
    dirhost.succeed("runuser -u alice -- touch /home/alice/vm-release")
    dirhost.succeed(USER + "systemctl --user start chronicle.service")
    listening(47331, "journalctl --user-unit=chronicle.service")
    ufirst = dirhost.succeed(USER + "systemctl --user show -p MainPID --value chronicle.service").strip()
    assert dirhost.succeed(f"stat -c %U /proc/{ufirst}").strip() == "alice"
    dclient(47331, "${userSecrets}/token", "/root/user.json", "first")
    uploads("/home/alice/.local/state/vm-chronicle/uploads", "alice", ["first"])
    dirhost.succeed(USER + "systemctl --user restart chronicle.service")
    listening(47331, "journalctl --user-unit=chronicle.service")
    usecond = dirhost.succeed(USER + "systemctl --user show -p MainPID --value chronicle.service").strip()
    assert usecond != ufirst and dirhost.succeed(f"stat -c %U /proc/{usecond}").strip() == "alice"
    dclient(47331, "${userSecrets}/token", "/root/user.json", "after-restart")
    uploads("/home/alice/.local/state/vm-chronicle/uploads", "alice", ["first", "after-restart"])
    for name in ("${secrets}/chronicle-system", "${secrets}/chronicle-user"):
        assert dirhost.execute(f"journalctl -b --no-pager | grep -F -q -f {name}")[0] != 0, name
  '';
}
