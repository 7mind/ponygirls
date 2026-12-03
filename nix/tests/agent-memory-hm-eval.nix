# The agents' texts of Haystack, Chronicle and Manure as an evaluated Home Manager configuration renders them:
# the AGENTS.md sections, the skills, the lines and the declared tools in Pi's mcp.json, the default grant of
# subagents, and the loopback flag of the generated `haystack` wrapper.
#
# The real harness modules are composed (the merge machinery of tools.nix, Pi's re-emitted mcp.json and subagents
# policy, Codex, yolo) with the three client modules; only downstream Home Manager leaves are stubbed.
{ pkgs, nixpkgs, inputs }:
let
  lib = nixpkgs.lib;

  # The wrapper is under test, not the CLI: this stand-in prints the arguments it was given, one a line.
  argumentsCli = pkgs.writeShellScriptBin "haystack" ''printf '%s\n' "$@"'';
  composePkgs = pkgs // {
    callPackage = path: arguments:
      if lib.hasSuffix "/haystack/client.nix" (toString path) then argumentsCli else pkgs.callPackage path arguments;
  };

  activityProject = "agent-activity";
  chronicleTokenFile = "/run/secrets/chronicle-token";
  compose = haystackUrl: extra: (lib.evalModules {
    specialArgs = { pkgs = composePkgs; inherit inputs; osConfig = null; };
    modules = [
      (import ../hm/tools.nix { inherit inputs; })
      ../hm/codex.nix
      ../hm/pi.nix
      (import ../hm/yolo.nix { inherit inputs; })
      ../hm/haystack.nix
      ../hm/chronicle.nix
      ../hm/manure.nix
      ({ lib, ... }: {
        options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        options.programs.mcp = lib.mkOption {
          type = lib.types.submodule {
            freeformType = lib.types.attrsOf lib.types.anything;
            options.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
          };
          default = { };
        };
        options.programs.codex = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
        options.home.file = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.home.sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
        options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
        options.home.homeDirectory = lib.mkOption { type = lib.types.str; default = "/home/alice"; };
        options.xdg.stateHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.local/state"; };
        options.xdg.configHome = lib.mkOption { type = lib.types.str; default = "/home/alice/.config"; };
        options.xdg.configFile = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.systemd.user.services = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
      })
      {
        smind.hm.dev.llm = {
          enable = true;
          haystack = { url = haystackUrl; tokenFile = "/run/secrets/haystack-token"; activityProjectId = activityProject; };
          chronicle = { enable = true; url = "https://chronicle.example.test"; tokenFile = chronicleTokenFile; };
          manure = { url = "https://manure.example.test"; tokenFile = "/run/secrets/manure-token"; };
        };
      }
      extra
    ];
  }).config;

  loopbackUrl = "http://127.0.0.1:47328";
  httpsUrl = "https://haystack.example.test";
  remoteHttpUrl = "http://192.0.2.1:47328";
  configured = compose loopbackUrl { };
  withoutHaystack = compose loopbackUrl { smind.hm.dev.llm.haystack.enable = false; };
  ownGrant = [ "mcp__codegraph__*" ];
  withOwnGrant = compose loopbackUrl { smind.hm.dev.llm.pi.subagentsAllowedTools = ownGrant; };
  withEmptyGrant = compose loopbackUrl { smind.hm.dev.llm.pi.subagentsAllowedTools = [ ]; };
  # Chronicle's own assertion refuses MCP access without a token file; the composition shows what is rendered then.
  withoutChronicleTokenFile = compose loopbackUrl { smind.hm.dev.llm.chronicle.tokenFile = lib.mkForce null; };

  # Chronicle's Authorization as the shared registry has it (Claude Code, and Pi without a token file), and as Pi
  # gets it with one: a command of the runtime-token helper, the variable's name and the file's path, and no more.
  chroniclePlaceholderHeader = "Bearer \${CHRONICLE_TOKEN}";
  chronicleCommandHeader =
    "!printf 'Bearer %s' \"$(${import ../lib/runtime-token.nix { inherit pkgs; }} CHRONICLE_TOKEN ${chronicleTokenFile})\"";
  # A token of the form the helper accepts (32 zero bytes in unpadded base64url); it opens nothing.
  syntheticToken = lib.concatStrings (lib.genList (_: "A") 43);

  piFile = config: path: config.home.file."${config.programs.pi.configDir}/${path}";
  listing = file: lib.removeSuffix "\n" (builtins.readFile file);

  activityPlaceholder = "\${activityProjectId}";
  haystackSource = builtins.readFile ../hm/haystack/context.md;
  sections = {
    haystack = builtins.replaceStrings [ activityPlaceholder ] [ activityProject ] haystackSource;
    chronicle = builtins.readFile ../hm/chronicle/context.md;
    manure = builtins.readFile ../hm/manure/context.md;
  };
  skillFiles = {
    haystack = ../hm/haystack/skills/haystack.md;
    haystack-github-accounting = ../hm/haystack/skills/haystack-github-accounting.md;
    haystack-skill-drafts = ../hm/haystack/skills/haystack-skill-drafts.md;
    recall-sessions = ../hm/chronicle/skills/recall-sessions.md;
    manure = ../../manure/skill/SKILL.md;
  };

  deferred = "deferred";
  haystackReadTools = [ "get" "search" "retrieve" ];
  # What Pi's mcp.json has to say of each server besides its transport.
  expectedServers = {
    haystack = { description = listing ../hm/haystack/listing.txt; exposure = deferred; toolExposure = lib.genAttrs haystackReadTools (_: "direct"); };
    chronicle = { description = listing ../hm/chronicle/listing.txt; exposure = deferred; toolExposure = null; };
    manure = { description = listing ../hm/manure/listing.txt; exposure = deferred; toolExposure = null; };
  };

  # pi.nix grants these two by default in this composition (tools.nix registers the codegraph server).
  harnessGrant = [ "ast_grep_search" "mcp__codegraph__codegraph_explore" ];
  haystackGrant = map (tool: "mcp__haystack__${tool}") haystackReadTools;
  sorted = lib.sort builtins.lessThan;
  grant = config: config.smind.hm.dev.llm.pi.subagentsAllowedTools;
  policyFile = config: (piFile config "subagents-policy.json").source;

  wrapper = config: "${lib.findFirst (package: lib.getName package == "haystack-cli-configured") null config.home.packages}/bin/haystack";
  wrapperFor = url: wrapper (compose url { });
in
assert lib.all (config: lib.all (assertion: assertion.assertion) config.assertions) [ configured withoutHaystack withOwnGrant withEmptyGrant ];
# Pi's token-file fallback for Chronicle changes nothing for Claude Code and Codex: the shared registry keeps the
# placeholder, and Codex its variable.
assert configured.programs.mcp.servers.chronicle.headers.Authorization == chroniclePlaceholderHeader;
assert configured.programs.codex.settings.mcp_servers.chronicle.bearer_token_env_var == "CHRONICLE_TOKEN";
assert !(lib.hasPrefix builtins.storeDir chronicleTokenFile);
# AGENTS.md has each section exactly as its file has it; in Haystack's the activity project stands in the place
# of the placeholder, which the source does contain.
assert lib.hasInfix activityPlaceholder haystackSource;
assert !(lib.hasInfix activityPlaceholder sections.haystack);
assert lib.all (section: lib.hasInfix section (piFile configured "AGENTS.md").text) (lib.attrValues sections);
assert configured.programs.codex.context == (piFile configured "AGENTS.md").text;
assert !(lib.hasInfix sections.haystack (piFile withoutHaystack "AGENTS.md").text);
assert lib.hasInfix sections.chronicle (piFile withoutHaystack "AGENTS.md").text;
# The skills are rendered as their files have them.
assert lib.all (name: (piFile configured "skills/${name}/SKILL.md").text == builtins.readFile skillFiles.${name}) (builtins.attrNames skillFiles);
assert !(withoutHaystack.smind.hm.dev.llm.merged.skills ? haystack);
assert withoutHaystack.smind.hm.dev.llm.merged.skills ? recall-sessions;
# The read tools of Haystack join the default grant of subagents; a list of the user's own replaces the default.
assert sorted (grant configured) == sorted (harnessGrant ++ haystackGrant);
assert sorted (grant withoutHaystack) == sorted harnessGrant;
assert grant withOwnGrant == ownGrant;
assert grant withEmptyGrant == [ ];
pkgs.runCommandLocal "agent-memory-hm-eval-test"
{
  nativeBuildInputs = [ pkgs.jq ];
  mcpJson = (piFile configured "mcp.json").source;
  mcpJsonWithoutHaystack = (piFile withoutHaystack "mcp.json").source;
  mcpJsonWithoutChronicleTokenFile = (piFile withoutChronicleTokenFile "mcp.json").source;
  inherit chroniclePlaceholderHeader chronicleCommandHeader syntheticToken;
  expectedServers = builtins.toJSON expectedServers;
  haystackMcpUrl = "${loopbackUrl}/mcp";
  policy = policyFile configured;
  expectedGrant = builtins.toJSON (sorted (harnessGrant ++ haystackGrant));
  ownGrantPolicy = policyFile withOwnGrant;
  ownGrant = builtins.toJSON ownGrant;
  inherit loopbackUrl remoteHttpUrl;
  loopback = wrapper configured;
  localhost = wrapperFor "http://localhost:47328";
  ipv6Loopback = wrapperFor "http://[::1]:47328";
  https = wrapperFor httpsUrl;
  remoteHttp = wrapperFor remoteHttpUrl;
  loopbackLookalike = wrapperFor "http://127.0.0.1.example.test";
} ''
  # Pi's mcp.json: the listing line of each server, the declared read tools of Haystack, everything else deferred;
  # Haystack's transport is still there beside them.
  jq -e --argjson expected "$expectedServers" \
    '.mcpServers | with_entries(select(.key | IN($expected | keys[])) | .value |= {description, exposure, toolExposure}) == $expected' "$mcpJson"
  jq -e --arg url "$haystackMcpUrl" \
    '.mcpServers.haystack | .url == $url and (.headers.Authorization | startswith("!printf "))' "$mcpJson"
  jq -e '(.mcpServers | has("haystack") | not) and (.mcpServers | has("chronicle"))' "$mcpJsonWithoutHaystack"
  # Chronicle's Authorization in Pi: with a token file exactly the helper's command, without one the placeholder.
  jq -e --arg expected "$chronicleCommandHeader" '.mcpServers.chronicle.headers.Authorization == $expected' "$mcpJson"
  jq -e --arg expected "$chroniclePlaceholderHeader" '.mcpServers.chronicle.headers.Authorization == $expected' "$mcpJsonWithoutChronicleTokenFile"
  # The command as a shell runs it (Pi resolves the value after the "!" at connect time): a CHRONICLE_TOKEN of the
  # environment wins without the file being there, and without one the configured file is what the helper asks for.
  command=$(jq -r '.mcpServers.chronicle.headers.Authorization | ltrimstr("!")' "$mcpJson")
  unset CHRONICLE_TOKEN CHRONICLE_TOKEN_FILE
  test "$(CHRONICLE_TOKEN="$syntheticToken" bash -c "$command")" = "Bearer $syntheticToken"
  test "$(bash -c "$command" 2> helper.err)" = 'Bearer '
  grep -q -x 'runtime-token: CHRONICLE_TOKEN: token file not readable' helper.err
  # The rendered subagents policy carries the grant.
  jq -e --argjson expected "$expectedGrant" '(.allowedTools | sort) == $expected' "$policy"
  jq -e --argjson expected "$ownGrant" '.allowedTools == $expected' "$ownGrantPolicy"

  # The wrapper: what the CLI is given, on one line.
  given() { "$@" | tr '\n' ' '; }
  expect() {
    local expected=$1 actual
    shift
    actual=$(given "$@")
    if [[ "$actual" != "$expected" ]]; then echo "expected '$expected', the CLI was given '$actual': $*" >&2; exit 1; fi
  }
  unset HAYSTACK_URL
  # A configured loopback http: URL: the flag, once, before the caller's arguments.
  expect '--allow-http whoami ' "$loopback" whoami
  expect '--allow-http whoami ' "$localhost" whoami
  expect '--allow-http whoami ' "$ipv6Loopback" whoami
  expect '--allow-http ' "$loopback"
  expect '--allow-http search -- --url ' "$loopback" search -- --url
  expect '--allow-http whoami ' env HAYSTACK_URL="$loopbackUrl" "$loopback" whoami
  expect 'whoami --allow-http ' "$loopback" whoami --allow-http
  # Not where another URL is in effect: cleartext to it stays the caller's explicit choice.
  expect 'whoami ' env HAYSTACK_URL="$remoteHttpUrl" "$loopback" whoami
  expect "whoami --url $remoteHttpUrl " "$loopback" whoami --url "$remoteHttpUrl"
  expect "--url=$remoteHttpUrl whoami " "$loopback" --url="$remoteHttpUrl" whoami
  # Not for a configured URL that is not a loopback http: one.
  expect 'whoami ' "$https" whoami
  expect 'whoami ' env HAYSTACK_URL="$loopbackUrl" "$https" whoami
  expect 'whoami ' "$remoteHttp" whoami
  expect 'whoami ' "$loopbackLookalike" whoami
  touch $out
''
