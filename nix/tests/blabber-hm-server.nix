# Blabber's server child of the Home Manager stack (smind.hm.services.agentic.blabber): the exact configuration it
# renders, its units, setup arguments and proxy listener, its refusals; then the native server's check-config accepts
# every rendered configuration with synthetic credential files in place of the runtime ones. Placeholder hosts and
# paths, invented values, no live service.
{ pkgs, blabberPackage }:
let
  inherit (pkgs) lib;
  # Without flake inputs: every package of the fixtures is given, and a package default that is resolved fails.
  agenticServicesModule = import ../hm/agentic-services-server.nix { inputs = { }; };
  example = builtins.fromJSON (builtins.readFile ../../blabber/docs/config.example.json);
  credentials = "/home/alice/.local/state/ivm-services/credentials";
  database = {
    jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/blabber";
    passwordFile = "/run/secrets/blabber-database";
    readinessUnit = "ponygirls-database-blabber.service";
  };
  evaluate = settings: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ agenticServicesModule ./user-services-stub.nix ./agentic-services-legacy-config.nix { smind.hm.services.agentic = settings; } ];
  }).config;
  withBlabber = settings: evaluate {
    blabber = lib.recursiveUpdate { enable = true; package = pkgs.hello; inherit database; } settings;
  };
  main = withBlabber { };
  rendered = config: config.lib.ponygirls.agenticServices.blabberConfig.value;
  units = config: config.systemd.user.services;
  setup = config: (units config).ivm-services-setup.Service.ExecStart.text;
  proxy = config: config.lib.ponygirls.agenticServices.proxyConfig.text;
  failures = config: map (a: a.message) (lib.filter (a: !a.assertion) config.assertions);
  refused = needle: config: lib.any (lib.hasInfix needle) (failures config);
  typeRefused = value: !(builtins.tryEval (builtins.deepSeq value value)).success;

  embedding = {
    operationUrl = "http://127.0.0.1:8081/v1/embeddings";
    model = "fixture-embedding";
    revision = "fixture-v1";
    dimensions = 384;
    sendDimensions = false;
    documentPrefix = "passage: ";
    queryPrefix = "query: ";
    normalization = "cosine";
    credentialFile = "/run/secrets/blabber-embedding";
    deadlineMs = 30000;
    maxResponseBytes = 1048576;
    maxBatch = 16;
    maxInputBytes = 16384;
    maxRequestBytes = 1048576;
  };
  full = withBlabber {
    agentTokenFile = "/run/secrets/blabber-agent-token";
    operator.passwordHashFile = "/run/secrets/blabber-operator.pbkdf2";
    users = {
      alice = {
        type = "human";
        displayName = "Alice";
        login = "alice";
        passwordHashFile = "/run/secrets/blabber-alice.pbkdf2";
        admin = true;
        tokens.workstation.tokenHashFile = "/run/secrets/blabber-alice-workstation.sha256";
      };
      ci = { type = "agent"; displayName = "CI service"; tokens.default.tokenHashFile = "/run/secrets/blabber-ci.sha256"; };
    };
    reinstatedIds = [ "bob" ];
    accounts = { enable = true; signup.enable = true; enrollment.enable = true; reservedUsernames = [ "root" ]; };
    othersDirect = false;
    indexing.allowOptOut = true;
    retrieval = { inherit embedding; };
    legacyHosts = [ "chat.example" ];
    legacyOrigins = [ "https://chat.example" "http://chat.example:8080" ];
    insecureHttpOrigins = [ "http://chat.example:8080" ];
  };
  explicitKey = withBlabber { accounts = { enable = true; keyFile = "/run/secrets/blabber-accounts.key"; }; };
  http = (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ agenticServicesModule ./user-services-stub.nix ./agentic-services-legacy-config.nix {
      smind.hm.services.agentic = { host.scheme = lib.mkForce "http"; blabber = { enable = true; package = pkgs.hello; inherit database; }; };
    } ];
  }).config;
  # Blabber off: nothing of Blabber is rendered and its package default is never resolved.
  off = evaluate { };
  user = id: config: lib.findFirst (u: u.id == id) (throw "missing account ${id}") (rendered config).auth.users;

  placeholder = pkgs.writeText "blabber-placeholder" "";
  credentialPaths = {
    relative = "relative/blabber-database";
    store = "/nix/store/0000-blabber-database";
    storeRoot = "/nix/store";
    underNix = "/nix/credentials/blabber-database";
    control = "/run/secrets/a\nb";
    doubleSlash = "/run//secrets/blabber-database";
    dot = "/run/secrets/./blabber-database";
    dotDot = "/run/secrets/../secrets/blabber-database";
    trailingSlash = "/run/secrets/";
    context = "${placeholder}";
  };
  expectedReason = {
    relative = "must be an absolute runtime file path";
    store = "must not be under /nix";
    storeRoot = "must not be under /nix";
    underNix = "must not be under /nix";
    control = "must be an absolute runtime file path";
    doubleSlash = "must be in normal form";
    dot = "must be in normal form";
    dotDot = "must be in normal form";
    trailingSlash = "must be in normal form";
    context = "carries Nix store context";
  };
  # Each credential option of the child refuses each bad path with its reason.
  credentialCases = lib.concatLists (lib.mapAttrsToList (kind: path: map (option: {
    inherit kind;
    inherit (option) name;
    config = withBlabber (option.set path);
  }) [
    { name = "database.passwordFile"; set = path: { database.passwordFile = path; }; }
    { name = "operator.passwordHashFile"; set = path: { operator.passwordHashFile = path; }; }
    { name = "agentTokenFile"; set = path: { agentTokenFile = path; }; }
    { name = "accounts.keyFile"; set = path: { accounts.keyFile = path; }; }
    { name = "retrieval.embedding.credentialFile"; set = path: { retrieval.embedding = embedding // { credentialFile = path; }; }; }
    { name = "users.bob.tokens.laptop.tokenHashFile"; set = path: { users.bob = { type = "agent"; tokens.laptop.tokenHashFile = path; }; }; }
    { name = "users.bob.passwordHashFile"; set = path: { users.bob = { type = "human"; login = "bob"; passwordHashFile = path; }; }; }
  ]) credentialPaths);
  credentialRefused = case: refused "blabber.${case.name} ${expectedReason.${case.kind}}" case.config;

  # Rendered configurations handed to the native check-config, with every credential path replaced by a fixture file.
  checked = pkgs.writeText "blabber-rendered.json" (builtins.toJSON {
    main = rendered main;
    full = rendered full;
    explicitKey = rendered explicitKey;
    http = rendered http;
  });
in
# The default rendering: the example's production values, the stack's listener and origin, the operator alone.
assert failures main == [ ];
assert rendered main == {
  listenHost = "127.0.0.1";
  listenPort = 47333;
  maxConnections = 1024;
  database = {
    inherit (database) jdbcUrl passwordFile;
    user = "blabber";
    limits = { maxConnections = 8; maxQueued = 256; queueTimeoutMs = 5000; connectTimeoutMs = 5000; statementTimeoutMs = 30000; lockTimeoutMs = 5000; idleTransactionTimeoutMs = 30000; socketTimeoutMs = 40000; };
  };
  auth = {
    users = [ {
      id = "operator"; type = "human"; displayName = "operator"; login = "operator";
      passwordHashFile = "${credentials}/blabber-operator.pbkdf2"; admin = true; enabled = true; tokens = [ ];
    } ];
    reinstatedIds = [ ];
    cookieSecure = true;
    allowedHosts = [ "services.example.test" "localhost" "127.0.0.1" ];
    allowedOrigins = [ "https://services.example.test:8448" ];
    insecureHttpOrigins = [ ];
    accounts = {
      enabled = false; keyFile = null;
      signup = { enabled = false; requireApproval = true; maxUsers = 100; };
      enrollment = { enabled = false; ttlSeconds = 86400; };
      issuer = "Blabber (services.example.test)"; reservedUsernames = [ ];
    };
  };
  authReloadMs = 1000;
  limits = example.limits;
  live = example.live;
  presenceWindowMs = 60000;
  retention = example.retention;
  administrators.othersDirect = true;
  indexing = example.indexing;
  retrieval = example.retrieval;
};
# Every operator-set member outside auth, database and administrators defaults to the example's value.
assert builtins.removeAttrs (rendered main) [ "auth" "database" "administrators" ] == builtins.removeAttrs example [ "auth" "database" "administrators" ];
assert (rendered main).database.limits == example.database.limits // { maxConnections = 8; };
# Units: check-config, then migrate after the database's readiness unit; serve requires migrate.
assert (units main).ivm-blabber-migrate.Unit.Requires == [ "ponygirls-database-blabber.service" ];
assert (units main).ivm-blabber-migrate.Unit.After == [ "ivm-services-setup.service" "ponygirls-database-blabber.service" ];
assert (units main).ivm-blabber-migrate.Unit.Wants == [ "ivm-services-setup.service" ];
assert (units main).ivm-blabber-migrate.Service.Type == "oneshot";
assert (units main).ivm-blabber-migrate.Service.ExecStartPre == "${pkgs.hello}/bin/blabber-server check-config ${main.lib.ponygirls.agenticServices.blabberConfig}";
assert (units main).ivm-blabber-migrate.Service.ExecStart == "${pkgs.hello}/bin/blabber-server migrate ${main.lib.ponygirls.agenticServices.blabberConfig}";
assert (units main).ivm-blabber.Unit.Requires == [ "ivm-blabber-migrate.service" ];
assert (units main).ivm-blabber.Unit.After == [ "ivm-services-setup.service" "ivm-blabber-migrate.service" ];
assert (units main).ivm-blabber.Service.ExecStart == "${pkgs.hello}/bin/blabber-server serve ${main.lib.ponygirls.agenticServices.blabberConfig}";
assert (units main).ivm-blabber.Service.NoNewPrivileges && (units main).ivm-blabber.Service.UMask == "0077" && (units main).ivm-blabber.Service.Restart == "on-failure";
assert !((units main).ivm-blabber.Service ? SuccessExitStatus);
assert !((units main) ? ivm-blabber-backup) && !(main.systemd.user.timers ? ivm-blabber-backup);
# Setup: the operator's password is generated (no hash file named), no agent token, no accounts key.
assert lib.hasInfix " --blabber\n" (setup main);
assert lib.all (option: !(lib.hasInfix option (setup main))) [ "--blabber-agent-file" "--blabber-operator-password-hash-file" "--blabber-accounts-key" ];
assert lib.hasInfix " --blabber --blabber-agent-file /run/secrets/blabber-agent-token --blabber-operator-password-hash-file /run/secrets/blabber-operator.pbkdf2 --blabber-accounts-key\n" (setup full);
assert !(lib.hasInfix "--blabber-accounts-key" (setup explicitKey));
# The proxy listener: its own port and host rule, /api/ to the loopback backend, no error log, a fixed 503.
assert lib.hasInfix "listen 100.64.0.2:8448 ssl;" (proxy main);
assert lib.hasInfix ''if ($http_host !~* "^services\.example\.test(:8448)?$") { return 421; }'' (proxy main);
assert lib.hasInfix "location /api/ { proxy_pass http://127.0.0.1:47333;" (proxy main);
assert lib.hasInfix "proxy_read_timeout 90s;" (proxy main);
assert lib.hasInfix "error_log /dev/null;\nclient_max_body_size 8m;" (proxy main);
assert lib.hasInfix ''add_header Retry-After 5 always; return 503 '{"code":"unavailable","message":"service unavailable","reason":null}';'' (proxy main);
# Blabber off: no unit, no listener, no setup argument, no configuration; the package default stays unresolved.
assert failures off == [ ];
assert !(lib.any (lib.hasInfix "blabber") (builtins.attrNames (units off)));
assert !(lib.hasInfix ":8448" (proxy off)) && !(lib.hasInfix "--blabber" (setup off));
assert !(off.lib.ponygirls.agenticServices ? blabberConfig);
assert builtins.deepSeq (map (unit: builtins.toJSON unit) (builtins.attrValues (units off))) true;
# Everything configured.
assert failures full == [ ];
assert user "operator" full == { id = "operator"; type = "human"; displayName = "operator"; login = "operator"; passwordHashFile = "/run/secrets/blabber-operator.pbkdf2"; admin = true; enabled = true; tokens = [ ]; };
assert user "agent" full == { id = "agent"; type = "agent"; displayName = "agent"; login = null; passwordHashFile = null; admin = false; enabled = true; tokens = [ { id = "default"; hashFile = "${credentials}/blabber-agent.sha256"; } ]; };
assert user "alice" full == { id = "alice"; type = "human"; displayName = "Alice"; login = "alice"; passwordHashFile = "/run/secrets/blabber-alice.pbkdf2"; admin = true; enabled = true; tokens = [ { id = "workstation"; hashFile = "/run/secrets/blabber-alice-workstation.sha256"; } ]; };
assert user "ci" full == { id = "ci"; type = "agent"; displayName = "CI service"; login = null; passwordHashFile = null; admin = false; enabled = true; tokens = [ { id = "default"; hashFile = "/run/secrets/blabber-ci.sha256"; } ]; };
assert (rendered full).auth.reinstatedIds == [ "bob" ];
assert (rendered full).auth.allowedHosts == [ "services.example.test" "chat.example" "localhost" "127.0.0.1" ];
assert (rendered full).auth.allowedOrigins == [ "https://services.example.test:8448" "https://chat.example" "http://chat.example:8080" ];
assert (rendered full).auth.insecureHttpOrigins == [ "http://chat.example:8080" ];
assert (rendered full).auth.accounts == {
  enabled = true; keyFile = "${credentials}/blabber-accounts.key";
  signup = { enabled = true; requireApproval = true; maxUsers = 100; };
  enrollment = { enabled = true; ttlSeconds = 86400; };
  issuer = "Blabber (services.example.test)"; reservedUsernames = [ "root" ];
};
assert (rendered explicitKey).auth.accounts.keyFile == "/run/secrets/blabber-accounts.key";
assert (rendered full).administrators.othersDirect == false;
assert (rendered full).indexing == { defaultEnabled = true; allowOptIn = false; allowOptOut = true; };
assert (rendered full).retrieval.embedding == embedding;
# Plain HTTP on a trusted private network: the listener's origin is an insecure one and the cookie not Secure.
assert failures http == [ ];
assert (rendered http).auth.cookieSecure == false;
assert (rendered http).auth.allowedOrigins == [ "http://services.example.test:8448" ];
assert (rendered http).auth.insecureHttpOrigins == [ "http://services.example.test:8448" ];
assert !(lib.hasInfix ":8448 ssl;" (proxy http));
# Refusals.
assert lib.all credentialRefused credentialCases;
assert refused "blabber.users must not replace the reserved agent/operator" (withBlabber { users.agent = { type = "agent"; tokens.default.tokenHashFile = "/run/secrets/x.sha256"; }; });
assert refused "blabber.users must not replace the reserved agent/operator" (withBlabber { users.operator = { type = "human"; login = "op"; passwordHashFile = "/run/secrets/op.pbkdf2"; }; });
assert lib.all (id: refused "blabber.users ids must match" (withBlabber { users.${id} = { type = "agent"; tokens.default.tokenHashFile = "/run/secrets/x.sha256"; }; }))
  [ "Alice" "-alice" "alice:work" "a${lib.concatStrings (lib.replicate 32 "b")}" ];
assert failures (withBlabber { users."a${lib.concatStrings (lib.replicate 31 "b")}" = { type = "agent"; tokens.default.tokenHashFile = "/run/secrets/x.sha256"; }; }) == [ ];
assert refused "blabber.reinstatedIds must not repeat" (withBlabber { reinstatedIds = [ "bob" "bob" ]; });
assert typeRefused (withBlabber { reinstatedIds = [ "Bob" ]; }).smind.hm.services.agentic.blabber.reinstatedIds;
assert refused "blabber.insecureHttpOrigins must be allowed origins" (withBlabber { insecureHttpOrigins = [ "http://chat.example:8080" ]; });
assert refused "blabber.live.socketsPerAccount must be at least socketsPerSession" (withBlabber { live.socketsPerAccount = 4; });
assert refused "blabber.database.limits.maxQueued must hold a full room's waiting pulls" (withBlabber { database.limits.maxQueued = 63; });
assert failures (withBlabber { database.limits.maxQueued = 64; }) == [ ];
assert refused "blabber.retrieval.maxChunkBytes is too small for limits.bodyBytes" (withBlabber { limits.bodyBytes = 1048576; retrieval.maxChunkBytes = 4; });
assert refused "blabber.retrieval.batchSize must not exceed retrieval.embedding.maxBatch" (withBlabber { retrieval = { inherit embedding; batchSize = 17; }; });
assert refused "blabber.retrieval.maxChunkBytes with the document prefix must fit" (withBlabber { retrieval = { inherit embedding; maxChunkBytes = 16384; }; });
assert refused "blabber.listenAddress must remain 127.0.0.1" (withBlabber { listenAddress = "0.0.0.0"; });
assert refused "admin = true requires a human account" (withBlabber { users.bot = { type = "agent"; admin = true; tokens.default.tokenHashFile = "/run/secrets/bot.sha256"; }; });
assert refused "login and passwordHashFile must be configured together" (withBlabber { users.bob = { type = "human"; login = "bob"; }; });
assert refused "browser logins must be unique" (withBlabber { users.bob = { type = "human"; login = "operator"; passwordHashFile = "/run/secrets/bob.pbkdf2"; }; });
assert refused "every account needs a configured token" (withBlabber { users.bob = { type = "agent"; }; });
assert refused "enabled declarative admin" (withBlabber { operator.admin = false; accounts.enable = true; });
assert refused "never derived" (withBlabber { accounts.signup.enable = true; });
assert lib.all typeRefused [
  (withBlabber { limits.pullMaxWaitMs = 50001; }).smind.hm.services.agentic.blabber.limits.pullMaxWaitMs
  (withBlabber { retrieval.leaseSeconds = 2; }).smind.hm.services.agentic.blabber.retrieval.leaseSeconds
  (withBlabber { live.frameBytes = 255; }).smind.hm.services.agentic.blabber.live.frameBytes
  (withBlabber { authReloadMs = 99; }).smind.hm.services.agentic.blabber.authReloadMs
  (withBlabber { retention.defaultDays = 0; }).smind.hm.services.agentic.blabber.retention.defaultDays
];
# A required value is required: without a database the child does not evaluate.
assert typeRefused (rendered (evaluate { blabber = { enable = true; package = pkgs.hello; }; }));
pkgs.runCommandLocal "blabber-hm-server" { nativeBuildInputs = [ pkgs.python3 ]; } ''
  python3 - ${blabberPackage}/bin/blabber-server ${checked} <<'PY'
  import base64, hashlib, json, os, pathlib, subprocess, sys

  server, rendered = sys.argv[1], json.loads(pathlib.Path(sys.argv[2]).read_text())
  fixture = pathlib.Path(os.environ["TMPDIR"]) / "fixture"
  fixture.mkdir()

  def password_hash(password):
      salt = hashlib.sha256(password.encode()).digest()[:16]
      key = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 600000, dklen=32)
      return "$".join(("pbkdf2-sha256", "600000", base64.b64encode(salt).decode(), base64.b64encode(key).decode()))

  # Synthetic contents by member: a hash file per account, a distinct digest per token, a valid accounts key.
  def content(key, index):
      if key == "passwordHashFile":
          return password_hash(f"synthetic password {index}") + "\n"
      if key == "hashFile":
          return hashlib.sha256(f"synthetic token {index}".encode()).hexdigest() + "\n"
      if key == "keyFile":
          return base64.urlsafe_b64encode(hashlib.sha256(b"synthetic key").digest()).decode().rstrip("=") + "\n"
      if key == "passwordFile":
          return "synthetic-database-password\n"
      if key == "credentialFile":
          return ""
      raise AssertionError(key)

  replaced = []
  def relocate(value, name):
      if isinstance(value, dict):
          result = {}
          for key, item in value.items():
              if key in ("passwordFile", "passwordHashFile", "hashFile", "keyFile", "credentialFile") and item is not None:
                  assert isinstance(item, str) and item.startswith("/"), (name, key)
                  path = fixture / f"{name}-{len(replaced)}"
                  path.write_text(content(key, len(replaced)))
                  path.chmod(0o600)
                  replaced.append(key)
                  result[key] = str(path)
              else:
                  result[key] = relocate(item, name)
          return result
      if isinstance(value, list):
          return [relocate(item, name) for item in value]
      return value

  def check(name, config):
      path = fixture / f"{name}.json"
      path.write_text(json.dumps(config))
      return subprocess.run([server, "check-config", str(path)], capture_output=True, text=True, timeout=60)

  for name, config in rendered.items():
      result = check(name, relocate(config, name))
      if result.returncode != 0:
          sys.exit(f"check-config refused the rendered configuration {name}: {result.stdout}{result.stderr}")
      print(f"check-config accepted the rendered configuration {name}")
  # Every kind of credential member was exercised, and a member the server does not know is refused, so the
  # acceptances above are the parser's verdict on these files and not an unchecked exit status.
  for key in ("passwordFile", "passwordHashFile", "hashFile", "keyFile", "credentialFile"):
      if key not in replaced:
          sys.exit(f"no rendered configuration names a {key}")
  extra = relocate(rendered["main"], "extra")
  extra["webRoot"] = "/nonexistent"
  result = check("extra", extra)
  if result.returncode != 1 or "invalid configuration: (unknown member)" not in result.stderr:
      sys.exit(f"check-config accepted an unknown member: {result.returncode} {result.stdout}{result.stderr}")
  PY
  touch "$out"
''
