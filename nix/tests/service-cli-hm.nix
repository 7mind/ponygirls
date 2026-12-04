# Controlled configured-wrapper contracts; real CLI/server acceptance is separate.
{ pkgs, chronicleModule, haystackModule }:
let
  lib = pkgs.lib;
  fakeCLI = service: pkgs.writeShellScriptBin service ''
    if [[ "''${1:-}" == --help ]]; then
      printf '%s\n' '${service} help'
      exit 0
    fi
    exec ${pkgs.python3}/bin/python3 - <<'PY'
    import json, os
    print(json.dumps({key: os.environ.get('${lib.toUpper service}_' + key) for key in ('URL', 'TOKEN', 'TOKEN_FILE')}))
    PY
  '';
  evaluate = service: module: enabled: lib.evalModules {
    specialArgs = {
      osConfig = null;
      pkgs = pkgs // {
        callPackage = path: args:
          if lib.hasSuffix "/${service}/client.nix" (toString path)
          then if enabled then fakeCLI service else throw "disabled ${service} instantiated its client"
          else pkgs.callPackage path args;
      };
    };
    modules = [
      module
      ({ lib, ... }: {
        options = {
          assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
          programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
          programs.codex.settings = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
          smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = false; };
          smind.hm.dev.llm.yolo.validatedSessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
          smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkOption { type = lib.types.attrsOf lib.types.attrs; default = { }; };
          smind.hm.dev.llm.assetBundles = lib.mkOption { type = lib.types.listOf lib.types.anything; default = [ ]; };
          home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
          home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
          xdg.stateHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.local/state"; };
          xdg.configFile = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
          systemd.user.services = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        };
        config = {
          smind.hm.dev.llm.${service} = {
            enable = enabled;
            url = "https://${service}.example.test";
            tokenFile = "/not-readable/${service}.token";
          } // lib.optionalAttrs (service == "haystack") { activityProjectId = "test-activity"; };
          programs.mcp.servers.unrelated.command = "/bin/false";
        };
      })
    ];
  };
  chronicle = evaluate "chronicle" chronicleModule true;
  haystack = evaluate "haystack" haystackModule true;
  chronicleDisabled = evaluate "chronicle" chronicleModule false;
  haystackDisabled = evaluate "haystack" haystackModule false;
  cli = service: module: lib.findFirst (package: lib.getName package == "${service}-cli-configured") null module.config.home.packages;
  chronicleCLI = cli "chronicle" chronicle;
  haystackCLI = cli "haystack" haystack;
in
assert lib.assertMsg (chronicleCLI != null) "Chronicle configured CLI is not installed";
assert lib.assertMsg (haystackCLI != null) "Haystack configured CLI is not installed";
assert lib.all (module: lib.all (assertion: assertion.assertion) module.config.assertions) [ chronicle haystack chronicleDisabled haystackDisabled ];
assert chronicleDisabled.config.home.packages == [ ];
assert haystackDisabled.config.home.packages == [ ];
assert !(chronicleDisabled.config.programs.mcp.servers ? chronicle);
assert !(haystackDisabled.config.programs.mcp.servers ? haystack);
assert lib.all (module: module.config.programs.mcp.servers.unrelated.command == "/bin/false") [ chronicle haystack chronicleDisabled haystackDisabled ];
# This composition declares of Pi's module the overrides alone (not the subagents' grant): the registry entries are
# what they were before the clients contributed anything to Pi.
assert haystack.config.programs.mcp.servers.haystack == { url = "https://haystack.example.test/mcp"; headers.Authorization = "Bearer \${HAYSTACK_TOKEN}"; };
assert chronicle.config.programs.mcp.servers.chronicle == { url = "https://chronicle.example.test/mcp"; headers.Authorization = "Bearer \${CHRONICLE_TOKEN}"; };
pkgs.runCommand "service-cli-hm-test" { nativeBuildInputs = [ pkgs.python3 ]; } ''
  export CHRONICLE_CLI=${chronicleCLI}/bin/chronicle
  export HAYSTACK_CLI=${haystackCLI}/bin/haystack
  python3 - <<'PY'
  import json, os, subprocess
  for service in ('chronicle', 'haystack'):
      prefix = service.upper()
      executable = os.environ[prefix + '_CLI']
      def run(arguments, values):
          environment = {'PATH': os.environ['PATH'], 'HOME': os.environ['TMPDIR']}
          environment.update({prefix + '_' + key: value for key, value in values.items()})
          result = subprocess.run([executable, *arguments], env=environment, text=True,
                                  capture_output=True, timeout=10)
          assert result.returncode == 0, result.stderr
          assert result.stderr == "", result.stderr
          return result.stdout
      assert run(['--help'], {}) == service + ' help\n'
      default = {'URL': 'https://' + service + '.example.test', 'TOKEN': None,
                 'TOKEN_FILE': '/not-readable/' + service + '.token'}
      assert json.loads(run([], {})) == default
      assert json.loads(run([], {'TOKEN': 'synthetic-literal'})) == {
          **default, 'TOKEN': 'synthetic-literal', 'TOKEN_FILE': None}
      assert json.loads(run([], {'TOKEN_FILE': '/runtime/explicit.token'})) == {
          **default, 'TOKEN_FILE': '/runtime/explicit.token'}
      assert json.loads(run([], {'TOKEN': 'synthetic-literal', 'TOKEN_FILE': '/runtime/explicit.token'})) == {
          **default, 'TOKEN': 'synthetic-literal', 'TOKEN_FILE': '/runtime/explicit.token'}
      explicit_file = {**default, 'TOKEN_FILE': None} if service == 'chronicle' else default
      assert json.loads(run(['whoami', '--token-file', '/runtime/cli.token'], {})) == explicit_file
      assert json.loads(run(['whoami', '--token-file=/runtime/cli.token'], {})) == explicit_file
      assert json.loads(run(['whoami', '--token-file', '/runtime/cli.token'], {'TOKEN_FILE': '/runtime/env.token'})) == {
          **default, 'TOKEN_FILE': '/runtime/env.token'}
      assert json.loads(run(['search', '--', '--token-file'], {})) == default
      assert json.loads(run([], {'URL': 'https://runtime.example.test'})) == {
          **default, 'URL': 'https://runtime.example.test'}
  PY
  touch "$out"
''
