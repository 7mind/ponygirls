# The cut-over of a module-managed Haystack from PostgreSQL to ClickHouse, as an operator makes it: Haystack's ACTUAL
# exported NixOS module on the managed PostgreSQL provider, then the generation with both sections and the migration's
# unit (migrateStore.enable), then the generation with `storage = "clickhouse"`, with the real native server and both
# real stores under real systemd in one owned VM. Items, a browser session and a token it issued are written through
# the service on PostgreSQL; the migration's unit is refused while the server runs; with the server stopped it is
# started; the last generation is activated too early, beside the run, which it leaves as it is while its set-up unit
# fails on the target's marker and the server stays down; the run is stopped in the middle (as an operator's stop or a
# shutdown would), started again (it goes on where the run stopped) and ends; a further start ends `target-complete`;
# the server is started on ClickHouse and answers the same items, history and credentials. Then what the run's
# retirement of PostgreSQL makes of the old habits, and the way back: the generation on PostgreSQL, activated again,
# is refused by the store (the set-up unit fails with the line that names the ClickHouse store, once for each
# attempt, and the server is not started); the generation on ClickHouse serves what it served; the units of the way
# back are refused while the server runs; with the server stopped `haystack-revert-store.service` runs `revert-store`
# (its three lines); a start by hand on the store it left is refused by the executable; the generation on PostgreSQL
# serves what it held before the migration, without the write made on ClickHouse; the unit that is named for an
# unreachable target starts also where the ClickHouse password's file is gone, where the plain unit does not, and
# runs the executable with its word; the generation on ClickHouse is refused as a store that was left. Then the
# target is emptied as the provider's administrator and a second migration retires PostgreSQL again; with the
# ClickHouse server's unit stopped the unit named for an unreachable target waits for the server, its mark standing
# and a start of the server refused, and is stopped; with the password's file gone too it takes PostgreSQL back
# past a target it does not reach. Each of the three units has a mark of its own, which the server's unit tests. The executable runs under
# a heap bound (maxHeapMb) in the last two generations. The API token, the stores' passwords and the browser's password
# are generated inside the VM and never printed. No host activation, store/dir/socket sharing or network.
{ pkgs, haystackModule, haystackPackage }:
let
  client = import ./ueba-vm-client.nix {
    inherit pkgs;
    name = "haystack-e2e-client";
    service = "haystack";
    account = true;
    client = ./haystack-migrate-store-vm-client.py;
  };
  secrets = "/var/lib/haystack-e2e";
  # Where the provider's unit, as the provider's user, creates the key's password.
  created = "/var/lib/haystack-e2e-clickhouse";
  # While this is on the loopback interface, every statement to either store takes two of it: the run that is stopped
  # in the middle lasts long enough for the stop to arrive, on a fast host as on an emulated one.
  delay = "250ms";
  # And while an activation is made beside that run, so that the run outlasts it. Not more: the export's connection
  # is idle in its transaction while ClickHouse takes a piece, and PostgreSQL ends a session that is idle so for
  # `database.limits.idleTransactionTimeoutMs`, 30 s by the modules' default. At 1000 ms the piece of the recorded
  # writes took 24.3 to 29.7 s in the seven runs on record (the slower ones on a host under load), and the run that
  # reached 29.7 s lost its snapshot and ended `jdbc-25P03` beside the activation. At 600 ms that piece stays under
  # two thirds of the bound, and the run, with six pieces and the verification still to come, outlasts the
  # activation, whose set-up unit is slowed by the same delay.
  slower = "600ms";
  # While `delay` is on, the first connection the migration takes from its pool is nine round trips of 0.5 s (set-up,
  # five of the login, the pool's two looks, the runtime's reset): 4.5 s under `database.limits.connectTimeoutMs`, 5 s
  # by the modules' default. One run of the twenty on record, all emulated, ended `stage=source code=jdbc-08006`. The
  # check gives that limit 20 s, four such connections' time: with 20 s and this delay the executable passed with a
  # pause of 0.6 s added in the login or at the reset, which with 5 s ended it with that code. The pool's two looks
  # keep a bound of their own, 1 s each: that pause in the first ended it with either value (`code=jdbc-unknown`).
  connectTimeoutMs = 20000;
  # The generation of (a) of the procedure: both sections and the migration's unit.
  bothSections = { config, ... }: {
    ponygirls.serviceClickhouse = { enable = true; databases.haystack = { passwordFile = "${created}/password"; createPassword = true; }; };
    smind.services.haystack = {
      clickhouse = config.ponygirls.serviceClickhouse.connections.haystack;
      migrateStore.enable = true;
      maxHeapMb = 256;
    };
    systemd.tmpfiles.rules = [ "d ${created} 0700 ponygirls-clickhouse ponygirls-clickhouse -" ];
  };
in pkgs.testers.runNixOSTest {
  name = "haystack-cut-over-from-postgresql-to-clickhouse-through-the-modules";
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
  nodes.host = { config, lib, ... }: {
    imports = [ haystackModule ];
    system.stateVersion = "26.11";
    assertions = [ { assertion = config.virtualisation.writableStore && config.virtualisation.writableStoreUseTmpfs && !config.virtualisation.mountHostNixStore && config.virtualisation.sharedDirectories == { } && builtins.elem "ro" config.fileSystems."/nix/.ro-store".options && config.fileSystems."/nix/store".overlay.upperdir == "/nix/.rw-store/upper"; message = "The VM requires a guest-only tmpfs overlay over an isolated read-only store image, never host store/shares"; } ];
    # The secrets, generated once in the guest, for root only: the API token with its digest for the server, a password
    # for the PostgreSQL provider's database, and a person's password with its hash.
    system.activationScripts.haystackE2eSecrets = ''
      ${pkgs.coreutils}/bin/install -d -m 0700 ${secrets}
      if [ ! -e ${secrets}/token.sha256 ]; then
        (umask 077; ${pkgs.python3}/bin/python3 -c 'import base64, hashlib, pathlib, secrets, sys
      directory = pathlib.Path(sys.argv[1])
      token = secrets.token_urlsafe(32)
      (directory / "token").write_text(token + "\n")
      (directory / "token.sha256").write_text(hashlib.sha256(token.encode()).hexdigest() + "\n")
      (directory / "postgres-password").write_text(secrets.token_urlsafe(32) + "\n")
      password, salt = secrets.token_urlsafe(24), secrets.token_bytes(16)
      key = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 600000, dklen=32)
      (directory / "alice-password").write_text(password + "\n")
      (directory / "alice.pbkdf2").write_text("$".join(("pbkdf2-sha256", "600000", base64.b64encode(salt).decode(), base64.b64encode(key).decode())) + "\n")' ${secrets})
      fi
    '';
    environment.systemPackages = [ pkgs.curl pkgs.iproute2 ];
    boot.kernelModules = [ "sch_netem" ];
    environment.etc = {
      "haystack-e2e/client" = { source = "${client}/bin/haystack-e2e-client"; mode = "0555"; };
      "haystack-e2e/snapshot" = { source = pkgs.writeShellScript "haystack-e2e-snapshot" ''exec ${pkgs.python3}/bin/python3 ${./service-unit-graph-snapshot.py} "$@"''; mode = "0555"; };
    };
    # (a) of the procedure starts from this: a deployment on the managed PostgreSQL that names no other store.
    ponygirls.servicePostgres = { enable = true; databases.haystack.passwordFile = "${secrets}/postgres-password"; };
    smind.services.haystack = let connection = config.ponygirls.servicePostgres.connections.haystack; in {
      enable = true;
      package = haystackPackage;
      database = { inherit (connection) jdbcUrl readinessUnit; user = connection.databaseUser; passwordFile = connection.databasePasswordFile; limits = { maxConnections = connection.maxConnections; inherit connectTimeoutMs; }; };
      # The browser's origin; TLS would end at an edge, which this check does not have.
      publicUrl = "https://memory.cutover.test";
      proxy.enable = false;
      users.e2e = { type = "agent"; tokens.vm.tokenHashFile = "${secrets}/token.sha256"; };
      users.alice = { type = "human"; displayName = "Alice"; login = "alice"; passwordHashFile = "${secrets}/alice.pbkdf2"; };
    };
    specialisation.both-sections.configuration = bothSections;
    # (c): the same, and `storage`.
    specialisation.on-clickhouse.configuration = { imports = [ bothSections ]; smind.services.haystack.storage = "clickhouse"; };
  };
  testScript = { nodes, ... }: ''
    SECRETS = "${secrets}"
    PASSWORD = "${created}/password"
    # The secret of the provider's administrator, in the provider's state root (nix/clickhouse/README.md, "Accounts").
    ADMIN = "${nodes.host.ponygirls.serviceClickhouse.stateDirectory}/admin-password"
    DELAY = "${delay}"
    SLOWER = "${slower}"
    exec(compile(open("${./haystack-migrate-store-vm.py}").read(), "haystack-migrate-store-vm.py", "exec"))
  '';
}
