# Blabber's server child of the Home Manager stack (smind.hm.services.agentic.blabber): the exact configuration it
# renders, its units and their relations, its setup and port check, its proxy listener, its refusals; then the native
# server's check-config accepts every rendered configuration with synthetic credential files in place of the runtime
# ones, and the port check refuses an occupied port. Placeholder hosts and paths, invented values, no live service.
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
  blabberSetup = config: (units config).ivm-blabber-setup.Service.ExecStart.text;
  withStack = stack: settings: evaluate (lib.recursiveUpdate stack {
    blabber = lib.recursiveUpdate { enable = true; package = pkgs.hello; inherit database; } settings;
  });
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
  # The same endpoint with the identity the embedding service reports: `manifestUrl` in the place of the seven members
  # of the embedding space.
  embeddingSpace = [ "model" "revision" "dimensions" "sendDimensions" "documentPrefix" "queryPrefix" "normalization" ];
  reportedEmbedding = builtins.removeAttrs embedding embeddingSpace // { manifestUrl = "http://127.0.0.1:8081/v1/embeddings/manifest"; };
  reported = withBlabber { retrieval.embedding = reportedEmbedding; };
  # A manifest address with an `@` in its path: no user information.
  manifestAtInPath = "http://127.0.0.1:8081/v1/models/embed@v2/manifest";
  reportedAtInPath = withBlabber { retrieval.embedding = reportedEmbedding // { manifestUrl = manifestAtInPath; }; };
  embeddingRule = "smind.hm.services.agentic: blabber.retrieval.embedding states either manifestUrl (the embedding service reports its identity) or all of model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix and normalization (the configuration declares it), never both and never neither.";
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
  # Provider sign-in: an issuer with a secret and trust anchors, an OAuth app, and an issuer, switched off, whose
  # client is authenticated by an assertion that the platform rotates (a file the server reads at an exchange, not at
  # its start: check-config below is given the rendering with no such file).
  signInUsers.alice = { type = "human"; login = "alice"; passwordHashFile = "/run/secrets/blabber-alice.pbkdf2"; identities = [ { provider = "github"; subject = "1234567"; } ]; };
  signInAccounts = {
    enable = true;
    sso = {
      enable = true;
      providers = {
        corp.oidc = { issuer = "https://id.example.org"; clientId = "chat"; clientSecretFile = "/run/secrets/corp-secret"; caFile = "/run/secrets/corp-ca"; };
        github = { kind = "github"; github = { clientId = "0123456789abcdef0123"; clientSecretFile = "/run/secrets/github-secret"; }; };
        workload = { enable = false; oidc = { issuer = "https://workload.example.org"; clientId = "chat"; clientAuthentication = "assertion"; clientAssertionFile = "/run/platform/assertion"; clientAssertionAudience = "api://exchange"; }; };
      };
      rules = [ { name = "everyone"; provider = "corp"; everyone = true; outcome = "review"; } ];
    };
  };
  signIn = change: withBlabber (lib.recursiveUpdate { accounts = signInAccounts; users = signInUsers; } change);
  signInOn = signIn { };
  signInOff = signIn { accounts.sso.enable = false; };
  withoutSignIn = withBlabber { accounts.enable = true; users = lib.mapAttrs (_: user: builtins.removeAttrs user [ "identities" ]) signInUsers; };
  signInSettings = config: lib.listToAttrs (map (provider: lib.nameValuePair provider.name provider.settings) (rendered config).auth.accounts.sso.providers);
  explicitKey = withBlabber { accounts = { enable = true; keyFile = "/run/secrets/blabber-accounts.key"; }; };
  http = withStack { host.scheme = lib.mkForce "http"; } { };
  # A plain listener behind an edge that terminates TLS for the public origin.
  edge = withStack { host.scheme = lib.mkForce "http"; urls.blabber = "https://chat.example"; } { };
  # Plain HTTP on the host itself.
  local = withStack { host = { hostname = lib.mkForce "localhost"; address = lib.mkForce "127.0.0.1"; scheme = lib.mkForce "http"; loopbackAlias = lib.mkForce false; }; } { };
  # The pool split and start wait of the shared database runtime.
  pooled = withBlabber { database.limits = { maxConnections = 12; requestConnections = 6; backgroundConnections = 4; startWaitMs = 30000; }; };
  # URLs that would carry a credential (synthetic values).
  credentialUrls = {
    jdbcPassword = { database.jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/blabber?password=synthetic-secret"; };
    jdbcUserInfo = { database.jdbcUrl = "jdbc:postgresql://blabber:synthetic-secret@127.0.0.1:15434/blabber"; };
    jdbcFragment = { database.jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/blabber#synthetic-secret"; };
    jdbcNoDatabase = { database.jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/"; };
    embeddingUserInfo = { retrieval.embedding = embedding // { operationUrl = "https://key:synthetic-secret@embeddings.example/v1/embeddings"; }; };
    embeddingQuery = { retrieval.embedding = embedding // { operationUrl = "https://embeddings.example/v1/embeddings?api_key=synthetic-secret"; }; };
    embeddingFragment = { retrieval.embedding = embedding // { operationUrl = "https://embeddings.example/v1/embeddings#synthetic-secret"; }; };
    manifestUserInfo = { retrieval.embedding = reportedEmbedding // { manifestUrl = "http://key:synthetic-secret@127.0.0.1:8081/v1/embeddings/manifest"; }; };
    manifestQuery = { retrieval.embedding = reportedEmbedding // { manifestUrl = "http://127.0.0.1:8081/v1/embeddings/manifest?api_key=synthetic-secret"; }; };
    manifestFragment = { retrieval.embedding = reportedEmbedding // { manifestUrl = "http://127.0.0.1:8081/v1/embeddings/manifest#synthetic-secret"; }; };
  };
  credentialUrlRefused = name: settings:
    let config = withBlabber settings;
    in lib.any (lib.hasInfix "never from the URL") (failures config)
      # Nothing renders it: the configuration cannot be evaluated, so it cannot enter the store.
      && typeRefused (rendered config)
      && !(lib.any (lib.hasInfix "synthetic-secret") (failures config));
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
    { name = "accounts.sso.providers.corp.oidc.clientSecretFile"; set = path: { accounts = lib.recursiveUpdate signInAccounts { sso.providers.corp.oidc.clientSecretFile = path; }; }; }
    { name = "accounts.sso.providers.corp.oidc.caFile"; set = path: { accounts = lib.recursiveUpdate signInAccounts { sso.providers.corp.oidc.caFile = path; }; }; }
    { name = "accounts.sso.providers.github.github.clientSecretFile"; set = path: { accounts = lib.recursiveUpdate signInAccounts { sso.providers.github.github.clientSecretFile = path; }; }; }
    { name = "retrieval.embedding.credentialFile"; set = path: { retrieval.embedding = embedding // { credentialFile = path; }; }; }
    { name = "users.bob.tokens.laptop.tokenHashFile"; set = path: { users.bob = { type = "agent"; tokens.laptop.tokenHashFile = path; }; }; }
    { name = "users.bob.passwordHashFile"; set = path: { users.bob = { type = "human"; login = "bob"; passwordHashFile = path; }; }; }
  ]) credentialPaths);
  credentialRefused = case: refused "blabber.${case.name} ${expectedReason.${case.kind}}" case.config;

  # Rendered configurations handed to the native check-config, with every credential path replaced by a fixture file.
  # Served at no path outside /api/: the server headless.
  headless = withBlabber { webRoot = null; };
  checked = pkgs.writeText "blabber-rendered.json" (builtins.toJSON {
    main = rendered main;
    headless = rendered headless;
    full = rendered full;
    reported = rendered reported;
    reportedAtInPath = rendered reportedAtInPath;
    explicitKey = rendered explicitKey;
    http = rendered http;
    edge = rendered edge;
    local = rendered local;
    pooled = rendered pooled;
    signInOn = rendered signInOn;
  });
in
# The default rendering: the example's production values, the stack's listener and origin, the operator alone.
assert failures main == [ ];
assert rendered main == {
  listenHost = "127.0.0.1";
  listenPort = 47333;
  # The packaged dashboard by default.
  webRoot = "${pkgs.hello}/share/blabber/web";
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
assert builtins.removeAttrs (rendered main) [ "auth" "database" "administrators" "webRoot" ] == builtins.removeAttrs example [ "auth" "database" "administrators" "webRoot" ];
# The web root: the package's by default, null serves no page (as the example); a relative path is no option value.
assert (rendered headless).webRoot == null && example.webRoot == null;
assert (rendered (withBlabber { webRoot = "/srv/blabber-web"; })).webRoot == "/srv/blabber-web";
assert typeRefused (rendered (withBlabber { webRoot = "share/blabber/web"; }));
assert (rendered main).database.limits == example.database.limits // { maxConnections = 8; };
# Units: check-config, then migrate after the database's readiness unit; serve requires migrate.
# Blabber's own setup: wanted shared setup and external secret units (as the other services), ordered after them and
# after the database's readiness unit (which may create the password file).
assert (units main).ivm-blabber-setup.Unit.After == [ "ivm-services-setup.service" "agenix.service" "ponygirls-database-blabber.service" ];
assert (units main).ivm-blabber-setup.Unit.Wants == [ "ivm-services-setup.service" "agenix.service" ];
assert !((units main).ivm-blabber-setup.Unit ? Requires);
assert (units main).ivm-blabber-setup.Service.Type == "oneshot" && (units main).ivm-blabber-setup.Service.RemainAfterExit;
# A failed setup or readiness unit stops migrate; a failed migrate or setup stops serve (Requires with After).
assert (units main).ivm-blabber-migrate.Unit.Requires == [ "ivm-blabber-setup.service" "ponygirls-database-blabber.service" ];
assert (units main).ivm-blabber-migrate.Unit.After == [ "ivm-services-setup.service" "ivm-blabber-setup.service" "ponygirls-database-blabber.service" ];
assert (units main).ivm-blabber-migrate.Unit.Wants == [ "ivm-services-setup.service" ];
assert (units main).ivm-blabber-migrate.Service.Type == "oneshot";
assert (units main).ivm-blabber-migrate.Service.ExecStartPre == "${pkgs.hello}/bin/blabber-server check-config ${main.lib.ponygirls.agenticServices.blabberConfig}";
assert (units main).ivm-blabber-migrate.Service.ExecStart == "${pkgs.hello}/bin/blabber-server migrate ${main.lib.ponygirls.agenticServices.blabberConfig}";
assert (units main).ivm-blabber.Unit.Requires == [ "ivm-blabber-setup.service" "ivm-blabber-migrate.service" ];
assert (units main).ivm-blabber.Unit.After == [ "ivm-services-setup.service" "ivm-blabber-setup.service" "ivm-blabber-migrate.service" ];
assert lib.hasSuffix "-agentic-services-blabber-port-free.py 127.0.0.1 47333" (units main).ivm-blabber.Service.ExecStartPre;
# No other unit requires Blabber's setup: nothing of it reaches the other services.
assert lib.all (name: name == "ivm-blabber" || name == "ivm-blabber-migrate" || !(builtins.elem "ivm-blabber-setup.service" ((units main).${name}.Unit.Requires or [ ])))
  (builtins.attrNames (units main));
assert (units main).ivm-blabber.Service.ExecStart == "${pkgs.hello}/bin/blabber-server serve ${main.lib.ponygirls.agenticServices.blabberConfig}";
assert (units main).ivm-blabber.Service.NoNewPrivileges && (units main).ivm-blabber.Service.UMask == "0077" && (units main).ivm-blabber.Service.Restart == "on-failure";
assert !((units main).ivm-blabber.Service ? SuccessExitStatus);
assert !((units main) ? ivm-blabber-backup) && !(main.systemd.user.timers ? ivm-blabber-backup);
# Setup: the operator's password is generated (no hash file named), no agent token, no accounts key.
# The shared setup is the same with and without Blabber; Blabber's setup generates the operator's password (no hash
# file named), checks the database password file, and names the agent token, hash and accounts key only when given.
assert setup main == setup off && setup full == setup off;
assert lib.hasInfix "/credentials --check database.passwordFile /run/secrets/blabber-database\n" (blabberSetup main);
assert lib.all (option: !(lib.hasInfix option (blabberSetup main))) [ "--agent-file" "--operator-password-hash-file" "--accounts-key" ];
assert lib.hasInfix "/credentials --agent-file /run/secrets/blabber-agent-token --operator-password-hash-file /run/secrets/blabber-operator.pbkdf2 --accounts-key --check database.passwordFile /run/secrets/blabber-database --check retrieval.embedding.credentialFile /run/secrets/blabber-embedding --check users.alice.passwordHashFile /run/secrets/blabber-alice.pbkdf2 --check users.alice.tokens.workstation.tokenHashFile /run/secrets/blabber-alice-workstation.sha256 --check users.ci.tokens.default.tokenHashFile /run/secrets/blabber-ci.sha256\n" (blabberSetup full);
assert !(lib.hasInfix "--accounts-key" (blabberSetup explicitKey)) && lib.hasInfix "--check accounts.keyFile /run/secrets/blabber-accounts.key" (blabberSetup explicitKey);
# A changed source path is a new setup unit, which Home Manager restarts with migrate and serve (they require it).
assert (units (withBlabber { agentTokenFile = "/run/secrets/other-agent-token"; })).ivm-blabber-setup != (units (withBlabber { agentTokenFile = "/run/secrets/blabber-agent-token"; })).ivm-blabber-setup;
# The proxy listener: its own port and host rule, /api/ to the loopback backend, no error log, a fixed 503.
assert lib.hasInfix "listen 100.64.0.2:8448 ssl;" (proxy main);
assert lib.hasInfix ''if ($http_host !~* "^services\.example\.test(:8448)?$") { return 421; }'' (proxy main);
assert lib.hasInfix "location /api/ { proxy_pass http://127.0.0.1:47333;" (proxy main);
assert lib.hasInfix "proxy_read_timeout 90s;" (proxy main);
assert lib.hasInfix "error_log /dev/null;\nclient_max_body_size 8m;" (proxy main);
assert lib.hasInfix ''add_header Retry-After 5 always; return 503 '{"code":"unavailable","message":"service unavailable","reason":null}';'' (proxy main);
# The dashboard's files come from the backend (with its page headers and host rule); headless, nothing outside /api/.
assert lib.hasInfix "location / { proxy_pass http://127.0.0.1:47333;" (proxy main) && !(lib.hasInfix "location / { return 404; }" (proxy main));
assert lib.hasInfix "location / { return 404; }" (proxy headless) && !(lib.hasInfix "location / { proxy_pass http://127.0.0.1:47333;" (proxy headless));
# Blabber off: no unit, no listener, no setup argument, no configuration; the package default stays unresolved.
assert failures off == [ ];
assert !(lib.any (lib.hasInfix "blabber") (builtins.attrNames (units off)));
assert !(lib.hasInfix ":8448" (proxy off)) && !(lib.hasInfix "blabber" (setup off));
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
# Provider sign-in. Switched off, with everything of it stated, the configuration and the setup are those of the same
# child without its options; switched on, the block is written with the stack's origin and the files by their paths.
assert failures signInOn == [ ] && failures signInOff == [ ];
assert rendered signInOff == rendered withoutSignIn && blabberSetup signInOff == blabberSetup withoutSignIn;
assert !((rendered withoutSignIn).auth.accounts ? sso) && lib.all (account: !(account ? identities)) (rendered withoutSignIn).auth.users;
assert (rendered signInOn).auth.accounts.sso.origin == builtins.head (rendered signInOn).auth.allowedOrigins;
assert (signInSettings signInOn).corp.clientSecretFile == "/run/secrets/corp-secret" && (signInSettings signInOn).corp.caFile == "/run/secrets/corp-ca"
  && (signInSettings signInOn).github.clientSecretFile == "/run/secrets/github-secret" && (signInSettings signInOn).workload.clientAssertionFile == "/run/platform/assertion";
assert (user "alice" signInOn).identities == signInUsers.alice.identities && !((user "operator" signInOn) ? identities);
assert builtins.removeAttrs (rendered signInOn).auth.accounts [ "sso" ] == (rendered withoutSignIn).auth.accounts;
# Setup checks, before each start, the files that the server reads at its start: not the client's assertion.
assert lib.all (check: lib.hasInfix check (blabberSetup signInOn)) [
  "--check accounts.sso.providers.corp.oidc.clientSecretFile /run/secrets/corp-secret"
  "--check accounts.sso.providers.corp.oidc.caFile /run/secrets/corp-ca"
  "--check accounts.sso.providers.github.github.clientSecretFile /run/secrets/github-secret"
] && !(lib.hasInfix "/run/platform/assertion" (blabberSetup signInOn));
assert refused "accounts.sso.enable" (signIn { accounts.enable = false; });
assert refused "providers.workload.oidc.clientAssertionFile" (signIn { accounts.sso.providers.workload.oidc.clientAssertionFile = "/nix/store/assertion"; });
assert refused "providers.workload.oidc.clientAuthentication" (signIn { accounts.sso.providers.workload.oidc.clientSecretFile = "/run/secrets/workload-secret"; });
assert refused "providers.github.oidc" (signIn { accounts.sso.providers.github.oidc.clientId = "chat"; });
assert refused "providers.corp.settings" (signIn { accounts.sso.providers.corp.settings.people = [ ]; });
assert refused "accounts.sso.rules" (signIn { accounts.sso.rules = [ { name = "absent"; provider = "absent"; everyone = true; outcome = "deny"; } ]; });
assert refused "accounts.sso.rules" (signIn { accounts.sso.rules = [ { name = "both"; provider = "corp"; everyone = true; identity.subject = "7654321"; outcome = "admit"; } ]; });
assert refused "users.alice.identities" (signIn { users.alice.identities = [ { provider = "absent"; subject = "1234567"; } ]; });
assert refused "users.ci.identities" (signIn { users.ci = { type = "agent"; tokens.default.tokenHashFile = "/run/secrets/blabber-ci.sha256"; identities = [ { provider = "github"; subject = "42"; } ]; }; });
assert (rendered full).administrators.othersDirect == false;
assert (rendered full).indexing == { defaultEnabled = true; allowOptIn = false; allowOptOut = true; };
assert (rendered full).retrieval.embedding == embedding;
# The identity the embedding service reports: `manifestUrl` and no member of the space, key for key. The sizes that
# follow from the prefixes and the dimensions are the server's to hold at start, against the manifest: a block whose
# bounds a declared identity of the fixture's would not fit is accepted. What the endpoint's own members bound is held.
assert failures reported == [ ] && (rendered reported).retrieval.embedding == reportedEmbedding;
assert failures (withBlabber { retrieval.embedding = reportedEmbedding // { maxRequestBytes = 1; maxResponseBytes = 1; maxInputBytes = 1; }; }) == [ ];
assert refused "blabber.retrieval.batchSize must not exceed retrieval.embedding.maxBatch" (withBlabber { retrieval = { embedding = reportedEmbedding; batchSize = 17; }; });
assert refused "maxBatch must be at most 1024" (withBlabber { retrieval.embedding = reportedEmbedding // { maxBatch = 1025; }; });
# The manifest's address: an `@` in its path is admitted and rendered; a query is refused as for the operation's
# address, whatever it holds, and user information is refused. (With a synthetic key in them: B1 below.)
assert failures reportedAtInPath == [ ] && (rendered reportedAtInPath).retrieval.embedding.manifestUrl == manifestAtInPath;
assert lib.all (url: let config = withBlabber { retrieval.embedding = reportedEmbedding // { manifestUrl = url; }; };
  in builtins.length (failures config) == 1 && typeRefused (rendered config)
    && refused "blabber.retrieval.embedding.manifestUrl must be an http(s) URL without user information, query or fragment: a key comes from retrieval.embedding.credentialFile, never from the URL." config)
  [ "http://127.0.0.1:8081/v1/manifest?variant=embed" "http://embed@127.0.0.1:8081/v1/embeddings/manifest" "http://embed:v2@127.0.0.1:8081/v1/embeddings/manifest" ];
# The operation's address keeps its rule: an `@` in its path is refused as before.
assert refused "blabber.retrieval.embedding.operationUrl must be an http(s) URL" (withBlabber { retrieval.embedding = embedding // { operationUrl = "http://127.0.0.1:8081/v1/models/embed@v2/embeddings"; }; });
# Exactly one kind: both at once, neither, and a space with a member missing are refused with the rule, which names
# the options, and with nothing else (no size is computed from a member that is not stated).
assert failures (withBlabber { retrieval.embedding = embedding // { inherit (reportedEmbedding) manifestUrl; }; }) == [ embeddingRule ];
assert failures (withBlabber { retrieval.embedding = builtins.removeAttrs embedding embeddingSpace; }) == [ embeddingRule ];
assert lib.all (member: failures (withBlabber { retrieval.embedding = reportedEmbedding // { ${member} = embedding.${member}; }; }) == [ embeddingRule ]
  && failures (withBlabber { retrieval.embedding = builtins.removeAttrs embedding [ member ]; }) == [ embeddingRule ]) embeddingSpace;
# Plain HTTP on a trusted private network: the listener's origin is an insecure one and the cookie not Secure.
assert failures http == [ ];
assert (rendered http).auth.cookieSecure == false;
assert (rendered http).auth.allowedOrigins == [ "http://services.example.test:8448" ];
assert (rendered http).auth.insecureHttpOrigins == [ "http://services.example.test:8448" ];
assert !(lib.hasInfix ":8448 ssl;" (proxy http));
# Behind an edge that terminates TLS: the public HTTPS origin, its host, a Secure cookie, no insecure origin; the
# listener also admits the public authority, so that an edge keeping the browser's Host reaches the backend.
assert failures edge == [ ];
assert (rendered edge).auth.cookieSecure == true;
assert (rendered edge).auth.allowedOrigins == [ "https://chat.example" ];
assert (rendered edge).auth.insecureHttpOrigins == [ ];
assert (rendered edge).auth.allowedHosts == [ "services.example.test" "chat.example" "localhost" "127.0.0.1" ];
assert lib.hasInfix "listen 100.64.0.2:8448;" (proxy edge);
assert lib.hasInfix "server_name services.example.test chat.example;" (proxy edge);
assert lib.hasInfix ''if ($http_host !~* "^(services\.example\.test(:8448)?|chat\.example(:443)?)$") { return 421; }'' (proxy edge);
# Plain HTTP on the host: the local origin is the insecure one.
assert failures local == [ ];
assert (rendered local).auth.cookieSecure == false;
assert (rendered local).auth.allowedOrigins == [ "http://localhost:8448" ];
assert (rendered local).auth.insecureHttpOrigins == [ "http://localhost:8448" ];
assert (rendered local).auth.allowedHosts == [ "localhost" "127.0.0.1" ];
assert lib.hasInfix ''if ($http_host !~* "^localhost(:8448)?$") { return 421; }'' (proxy local);
assert lib.all (url: refused "urls.blabber must be a canonical origin" (withStack { urls.blabber = url; } { }))
  [ "https://chat.example/" "https://Chat.example" "https://chat.example:443" "http://chat.example:80" "https://chat.example/chat" "https://user@chat.example" ];
# B1: a URL that could carry a credential is refused and never rendered.
assert lib.all (name: credentialUrlRefused name credentialUrls.${name}) (builtins.attrNames credentialUrls);
# B4: the pool split and start wait are rendered when set, omitted otherwise; refused combinations.
assert failures pooled == [ ];
assert (rendered pooled).database.limits == example.database.limits // { maxConnections = 12; requestConnections = 6; backgroundConnections = 4; startWaitMs = 30000; };
assert refused "requestConnections and backgroundConnections must be set together" (withBlabber { database.limits.requestConnections = 3; });
assert refused "requestConnections + backgroundConnections must be at most maxConnections - 2" (withBlabber { database.limits = { requestConnections = 4; backgroundConnections = 3; }; });
assert failures (withBlabber { database.limits = { requestConnections = 6; backgroundConnections = 0; }; }) == [ ];
assert refused "queueTimeoutMs must be at most 600000" (withBlabber { database.limits.queueTimeoutMs = 600001; });
assert typeRefused (withBlabber { database.limits.startWaitMs = 999; }).smind.hm.services.agentic.blabber.database.limits.startWaitMs;
assert refused "maxRequestBytes must hold the largest document request" (withBlabber { retrieval.embedding = embedding // { maxRequestBytes = 1; }; });
assert refused "maxRequestBytes must hold the largest query request" (withBlabber { retrieval = { batchSize = 1; maxChunkBytes = 1024; embedding = embedding // { maxRequestBytes = 12000; }; }; });
assert refused "maxInputBytes must hold the largest query" (withBlabber { retrieval = { maxChunkBytes = 4096; embedding = embedding // { maxInputBytes = 6000; }; }; });
assert refused "maxResponseBytes must hold the smallest answer" (withBlabber { retrieval.embedding = embedding // { maxResponseBytes = 3000; }; });
assert refused "maxBatch must be at most 1024" (withBlabber { retrieval.embedding = embedding // { maxBatch = 1025; }; });
assert refused "model and revision must not be empty" (withBlabber { retrieval.embedding = embedding // { revision = ""; }; });
# The pilot's port and the other listeners: a duplicate is refused at evaluation.
assert refused "ports.blabber must differ from the proxy port of every other enabled listener" (withStack { ports.blabber = 8445; } { });
assert refused "blabber.port must differ from the backend port of every other enabled service" (withBlabber { port = 47328; });
# Generated credential paths are judged as well: a stateDirectory with a trailing slash is refused.
assert refused "blabber.stateDirectory (its credentials/blabber-operator.pbkdf2) must be in normal form" (withStack { stateDirectory = lib.mkForce "/srv/agentic/"; } { });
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
pkgs.runCommandLocal "blabber-hm-server" { nativeBuildInputs = [ pkgs.python3 pkgs.openssl ]; } ''
  # The port check before serve: an occupied port is refused with a message that names the pilot; a free one passes.
  python3 - ${lib.escapeShellArg (units main).ivm-blabber.Service.ExecStartPre} <<'PY'
  import shlex, socket, subprocess, sys
  command = shlex.split(sys.argv[1])[:-2]
  holder = socket.socket()
  holder.bind(("127.0.0.1", 0))
  holder.listen()
  port = holder.getsockname()[1]
  occupied = subprocess.run(command + ["127.0.0.1", str(port)], capture_output=True, text=True, timeout=30)
  if occupied.returncode != 1 or "blabber-pilot" not in occupied.stderr or f"127.0.0.1:{port} is already in use" not in occupied.stderr:
      sys.exit(f"the port check passed an occupied port: {occupied.returncode} {occupied.stderr}")
  holder.close()
  free = subprocess.run(command + ["127.0.0.1", str(port)], capture_output=True, text=True, timeout=30)
  if free.returncode != 0:
      sys.exit(f"the port check refused a free port: {free.returncode} {free.stderr}")
  PY
  # Trust anchors for the issuer of the rendering with provider sign-in: a certificate of this run.
  openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -keyout "$TMPDIR/anchor.key" -out "$TMPDIR/anchor.pem" \
    -subj /CN=id.example.org -days 2 2>/dev/null
  python3 - ${blabberPackage}/bin/blabber-server ${checked} "$TMPDIR/anchor.pem" <<'PY'
  import base64, copy, hashlib, json, os, pathlib, subprocess, sys

  server, rendered = sys.argv[1], json.loads(pathlib.Path(sys.argv[2]).read_text())
  anchors = pathlib.Path(sys.argv[3]).read_text()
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
      if key == "clientSecretFile":
          return f"synthetic-client-secret-{index}\n"
      if key == "caFile":
          return anchors
      raise AssertionError(key)

  replaced = []
  def relocate(value, name):
      if isinstance(value, dict):
          result = {}
          for key, item in value.items():
              if key == "webRoot" and item is not None:
                  # The package's web root is a directory the server only checks for being one: a fixture directory.
                  assert isinstance(item, str) and item.startswith("/"), (name, key)
                  root = fixture / f"{name}-web"
                  root.mkdir(exist_ok=True)
                  result[key] = str(root)
              elif key in ("passwordFile", "passwordHashFile", "hashFile", "keyFile", "credentialFile", "clientSecretFile", "caFile") and item is not None:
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
  for key in ("passwordFile", "passwordHashFile", "hashFile", "keyFile", "credentialFile", "clientSecretFile", "caFile"):
      if key not in replaced:
          sys.exit(f"no rendered configuration names a {key}")
  extra = relocate(rendered["main"], "extra")
  extra["notAMember"] = "/nonexistent"
  result = check("extra", extra)
  if result.returncode != 1 or "invalid configuration: (unknown member)" not in result.stderr:
      sys.exit(f"check-config accepted an unknown member: {result.returncode} {result.stdout}{result.stderr}")
  # The block of provider sign-in is judged, not passed over: the accepted rendering with one member wrong in each of
  # two ways, a rule of a provider that is not configured and a provider's secret file that holds no secret.
  sound = relocate(rendered["signInOn"], "signInWrong")
  absent = copy.deepcopy(sound)
  absent["auth"]["accounts"]["sso"]["rules"][0]["provider"] = "absent"
  empty = copy.deepcopy(sound)
  secret = fixture / "empty-secret"
  secret.write_text("")
  empty["auth"]["accounts"]["sso"]["providers"][0]["settings"]["clientSecretFile"] = str(secret)
  for name, config, member in (("absent", absent, "auth.accounts.sso.rules[0].provider"), ("empty", empty, "auth.accounts.sso.providers[0].settings.clientSecretFile")):
      result = check(name, config)
      if result.returncode != 1 or f"invalid configuration: {member} " not in result.stderr:
          sys.exit(f"check-config accepted provider sign-in with a wrong {member}: {result.returncode} {result.stdout}{result.stderr}")
  PY
  touch "$out"
''
