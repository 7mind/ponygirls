{ pkgs, nixpkgs, clientModule, devLlmModule, serverModule, nixosModule }:
let
  inherit (pkgs) lib;
  src = pkgs.home-manager.src;
  tree = builtins.fetchTree { type = "tarball"; url = src.url; narHash = src.outputHash; };
  hm = import "${tree.outPath}/lib" { inherit (nixpkgs) lib; };
  home = modules: settings: (hm.homeManagerConfiguration {
    inherit pkgs;
    modules = modules ++ [{
      home = { username = "fixture"; homeDirectory = "/home/fixture"; stateVersion = "26.11"; };
      smind.hm = settings;
    }];
  }).config;
  system = settings: (nixpkgs.lib.nixosSystem {
    system = pkgs.stdenv.hostPlatform.system;
    modules = [ nixosModule {
      system.stateVersion = "26.11";
      boot.loader.grub.enable = false;
      fileSystems."/" = { device = "none"; fsType = "tmpfs"; };
      smind.services.reins = settings;
    } ];
  }).config;
  pairing = {
    enable = true;
    url = "https://bridge.example.test:10443";
    tokenFile = "/run/user/1030/test.bearer";
  };
  inbox = {
    enable = true;
    host = "inbox.example.test";
    port = 14532;
    database = "fixture_inbox";
    user = "fixture_owner";
    passwordFile = "/run/user/1030/inbox-password";
    caFile = "/etc/inbox/ca.pem";
  };
  host = settings: home [ clientModule ] { dev.llm = settings; };
  aggregate = settings: home [ devLlmModule clientModule ] { dev.llm = { enable = true; } // settings; };
  both = { reins = pairing; inbox.postgres = inbox; };
  standalone = host both;
  combined = aggregate both;
  baseline = aggregate { };
  yolo = c: c.smind.hm.dev.llm.yolo;
  vars = c: c.home.sessionVariables;
  paired = vars (host { reins = pairing; });
  localInbox = inbox // { host = "::1"; caFile = null; };
  connected = vars (host { inbox.postgres = localInbox; });
  server = {
    enable = true;
    allowedOrigin = pairing.url;
    port = 38124;
    gateway.enable = true;
    database = {
      jdbcUrl = "jdbc:postgresql://127.0.0.1:15467/accounts";
      user = "relay_owner";
      passwordFile = "/run/fixtures/database";
    };
    users = {
      operator = {
        type = "human";
        displayName = "Test operator";
        admin = true;
        login = "browser";
        passwordHashFile = "/run/fixtures/browser";
        tokens.laptop.tokenHashFile = "/run/fixtures/laptop";
      };
      robot = { type = "agent"; displayName = "An agent"; tokens.cli.tokenHashFile = "/run/fixtures/cli"; };
    };
    accounts = {
      enable = true;
      keyFile = "/run/fixtures/mfa";
      issuer = "Fixture";
      signup = { enable = true; requireApproval = false; maxUsers = 12; };
      enrollment = { enable = true; ttlSeconds = 1200; };
      reservedUsernames = [ "reserved" ];
    };
  };
  # Provider sign-in: an issuer with a secret and trust anchors, and one, switched off, whose client is authenticated
  # by an assertion that the platform rotates.
  signIn = {
    accounts.sso = {
      enable = true;
      providers = {
        corp.oidc = { issuer = "https://id.example.org"; clientId = "relay"; clientSecretFile = "/run/fixtures/corp-secret"; caFile = "/run/fixtures/corp-ca"; };
        workload = { enable = false; oidc = { issuer = "https://workload.example.org"; clientId = "relay"; clientAuthentication = "assertion"; clientAssertionFile = "/run/platform/assertion"; clientAssertionAudience = "api://exchange"; }; };
      };
      rules = [ { name = "everyone"; provider = "corp"; everyone = true; outcome = "review"; } ];
    };
    users.operator.identities = [ { provider = "corp"; subject = "operator"; } ];
  };
  withSignIn = lib.recursiveUpdate server signIn;
  signInOff = lib.recursiveUpdate withSignIn { accounts.sso.enable = false; };
  noSignIn = edit: refused (unit (hosting (lib.recursiveUpdate withSignIn edit)) "reins");
  systemUnit = c: "${c.systemd.units."reins.service".unit}/reins.service";
  hosting = settings: home [ serverModule ] { services.reins = settings; };
  hmOn = hosting server;
  osOn = system server;
  hmOff = home [ serverModule clientModule ] { };
  osOff = system { };
  direct = hosting (server // { gateway.enable = false; accounts = { }; });
  unit = c: name: c.xdg.configFile."systemd/user/${name}.service".source;
  refused = value: !(builtins.tryEval (builtins.deepSeq value true)).success;
  noClient = edit: refused (vars (host (lib.recursiveUpdate both edit)));
  noServer = edit: refused (unit (hosting (lib.recursiveUpdate server edit)) "reins");
  inputs = pkgs.writeText "reins-fixtures.json" (builtins.toJSON { inherit pairing inbox localInbox server signIn; });
in
assert !(hmOff.systemd.user.services ? reins) && !(hmOff.systemd.user.services ? reins-tsnet);
assert !(osOff.systemd.services ? reins) && !(osOff.systemd.services ? reins-tsnet) && !(osOff.users.users ? reins);
assert !(vars hmOff ? PI_REINS_TOKEN_FILE) && !(vars hmOff ? PI_INBOX_POSTGRES_CONFIG);
assert paired.PI_REINS_URL == pairing.url && paired.PI_REINS_TOKEN_FILE == pairing.tokenFile && !(paired ? PI_INBOX_POSTGRES_CONFIG);
assert connected ? PI_INBOX_POSTGRES_CONFIG && !(connected ? PI_REINS_URL) && !(connected ? PI_REINS_TOKEN_FILE);
assert lib.all (name: (yolo combined).sessionVariables.${name} == (vars standalone).${name})
  [ "PI_REINS_TOKEN_FILE" "PI_REINS_URL" "PI_INBOX_POSTGRES_CONFIG" ];
assert (yolo combined).mounts == (yolo baseline).mounts;
assert (yolo combined).validatedSessionVariables == (yolo baseline).validatedSessionVariables;
assert builtins.attrNames combined.home.file == builtins.attrNames baseline.home.file;
assert noClient { reins.url = "http://remote.example.test"; };
assert noClient { reins.tokenFile = "/run/../nix/store/bearer"; };
assert noClient { inbox.postgres.host = "postgresql://untrusted@db.example.test"; };
assert noClient { inbox.postgres.caFile = null; };
assert noClient { inbox.postgres.passwordFile = "${pkgs.coreutils}/inbox"; };
assert !(direct.systemd.user.services ? reins-tsnet);
assert noServer { allowedOrigin = "http://127.0.0.1:8123"; };
assert noServer { database.jdbcUrl = "jdbc:postgresql://db.example.test/reins?password=not-allowed"; };
assert noServer { database.passwordFile = "/nix/store/password"; };
assert noServer { users.operator.tokens.laptop.tokenHashFile = "digest"; };
assert noServer { users.operator.admin = false; };
assert noServer { users.operator.login = null; };
assert noServer { accounts.enable = false; };
assert noServer { accounts.keyFile = null; };
# Provider sign-in switched off generates what the same server generates without its options.
assert unit (hosting signInOff) "reins" == unit hmOn "reins" && systemUnit (system signInOff) == systemUnit osOn;
assert unit (hosting withSignIn) "reins" != unit hmOn "reins";
assert noSignIn { accounts.enable = false; };
assert noSignIn { accounts.sso.providers.corp.oidc.clientSecretFile = "/nix/store/secret"; };
assert noSignIn { accounts.sso.providers.corp.oidc.caFile = "anchors.pem"; };
assert noSignIn { accounts.sso.providers.workload.oidc.clientAssertionFile = "/nix/store/assertion"; };
assert noSignIn { accounts.sso.providers.workload.oidc.clientSecretFile = "/run/fixtures/workload-secret"; };
assert noSignIn { accounts.sso.providers.corp.github.clientId = "0123456789abcdef0123"; };
assert noSignIn { accounts.sso.rules = [ { name = "absent"; provider = "absent"; everyone = true; outcome = "deny"; } ]; };
assert noSignIn { accounts.sso.rules = [ { name = "bare"; provider = "corp"; outcome = "admit"; } ]; };
assert noSignIn { users.operator.identities = [ { provider = "absent"; subject = "operator"; } ]; };
assert noSignIn { users.robot.identities = [ { provider = "corp"; subject = "robot"; } ]; };
assert lib.all (a: a.assertion) (system withSignIn).assertions;
assert lib.all (a: a.assertion) osOn.assertions;
assert osOn.users.users.reins.isSystemUser && !osOn.services.postgresql.enable;
pkgs.runCommand "reins-modules" { nativeBuildInputs = [ pkgs.python3 ]; } ''
  mkdir user system
  cp ${unit hmOn "reins"} user/reins.service
  cp ${unit hmOn "reins-tsnet"} user/reins-tsnet.service
  cp ${osOn.systemd.units."reins.service".unit}/reins.service system/
  cp ${osOn.systemd.units."reins-tsnet.service".unit}/reins-tsnet.service system/
  # Only the user verifier runs inside a Nix sandbox: system mode writes to /run/systemd.
  export XDG_RUNTIME_DIR="$TMPDIR"
  SYSTEMD_UNIT_PATH="$PWD/user:${pkgs.systemd}/lib/systemd/user" \
    ${pkgs.systemd}/bin/systemd-analyze --user verify --man=no --generators=no --recursive-errors=no user/*.service
  source ${standalone.home.sessionVariablesPackage}/etc/profile.d/hm-session-vars.sh
  python3 ${./reins-modules.py} ${inputs} ${connected.PI_INBOX_POSTGRES_CONFIG} ${unit direct "reins"}
  # Provider sign-in: a secret and the trust anchors reach the service as its other credentials do (by their paths
  # for a user, as loaded credentials for the system); the client's assertion stays where the platform rotates it.
  python3 - ${inputs} user=${unit (hosting withSignIn) "reins"} system=${systemUnit (system withSignIn)} <<'PY'
  import json, shlex, sys
  from pathlib import Path
  declared = json.loads(Path(sys.argv[1]).read_text())["signIn"]
  for scope, unit in (argument.split("=", 1) for argument in sys.argv[2:]):
      lines = Path(unit).read_text().splitlines()
      loaded = dict(line.split("=", 1)[1].split(":", 1) for line in lines if line.startswith("LoadCredential="))
      command, = (line.split("=", 1)[1] for line in lines if line.startswith("ExecStart="))
      auth = json.loads(Path(shlex.split(command)[2]).read_text())["auth"]
      source = (lambda path: path) if scope == "user" else (lambda path: loaded[str(Path(path).relative_to("/run/credentials/reins.service"))])
      block = auth["accounts"]["sso"]
      assert block["origin"] == auth["allowedOrigin"]
      assert [(p["name"], p["enabled"]) for p in block["providers"]] == [("corp", True), ("workload", False)]
      corp, workload = (p["settings"] for p in block["providers"])
      for member in ("clientSecretFile", "caFile"):
          assert source(corp[member]) == declared["accounts"]["sso"]["providers"]["corp"]["oidc"][member]
      assert workload["clientAssertionFile"] == declared["accounts"]["sso"]["providers"]["workload"]["oidc"]["clientAssertionFile"]
      assert workload["clientAssertionFile"] not in loaded.values() and "clientSecretFile" not in workload
      assert block["rules"] == declared["accounts"]["sso"]["rules"]
      assert {u["id"]: u["identities"] for u in auth["users"] if "identities" in u} == {key: value["identities"] for key, value in declared["users"].items()}
  PY
  touch "$out"
''
