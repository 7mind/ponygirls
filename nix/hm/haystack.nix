# Haystack Home Manager client (Step 8): native three-harness wiring over
# Streamable HTTP with runtime literal or file-backed credentials. No preflight gate
# (dropped by user decision): launches proceed with the configured
# URL/token-file and MCP failures surface at call time.
{ config
, lib
, options
, osConfig ? null
, pkgs
, ...
}:
let
  cfg = config.smind.hm.dev.llm.haystack;
  # A composition that declares Pi's `mcpServerOverrides` (which this module has always defined) need not declare
  # the subagents' grant. A definition of an undeclared option fails the evaluation, also under a false mkIf, so
  # the grant is left out of `config` where its option is not declared.
  subagentsGrantDeclared = lib.hasAttrByPath [ "smind" "hm" "dev" "llm" "pi" "subagentsAllowedTools" ] options;
  hostConfig = if osConfig == null then { } else osConfig;
  hostService = hostConfig.smind.services.haystack or { };
  hostEnabled = hostService.enable or false;
  # This account's explicit mapping from the NixOS service (if any).
  username = config.home.username or "";
  mapping = (hostService.clients or { }).${username} or null;
  llmEnabled = config.smind.hm.dev.llm.enable or false;

  # Resolved connection: explicit options win; NixOS mapping fills the rest.
  url =
    if cfg.url != null then cfg.url
    else if hostEnabled then "http://127.0.0.1:${toString (hostService.port or 47328)}"
    else null;
  tokenFile =
    if cfg.tokenFile != null then cfg.tokenFile
    else if mapping != null then mapping.tokenFile
    else null;
  userId =
    if cfg.userId != null then cfg.userId
    else if mapping != null then mapping.userId
    else null;
  tokenId =
    if cfg.tokenId != null then cfg.tokenId
    else if mapping != null then mapping.tokenId
    else null;
  activityProjectId =
    if cfg.activityProjectId != null then cfg.activityProjectId
    else if hostEnabled then (hostService.activityProjectId or null)
    else null;

  # Literal runtime placeholder: the generated files contain no secret, only
  # `${HAYSTACK_TOKEN}`, expanded by each harness from its process env
  # (Claude/Pi header expansion) or read natively (Codex bearer_token_env_var).
  authHeader = "Bearer \${HAYSTACK_TOKEN}";

  # The agents' texts: the AGENTS.md section (with the activity project filled in), the line Pi lists the server
  # by, and the skills (whole SKILL.md texts, named by their files).
  activityProjectPlaceholder = "\${activityProjectId}";
  section = builtins.replaceStrings [ activityProjectPlaceholder ] [ activityProjectId ] (builtins.readFile ./haystack/context.md);
  listing = lib.removeSuffix "\n" (builtins.readFile ./haystack/listing.txt);
  skillFileSuffix = ".md";
  skillFiles = lib.filterAttrs (file: kind: kind == "regular" && lib.hasSuffix skillFileSuffix file) (builtins.readDir ./haystack/skills);
  skills = lib.mapAttrs'
    (file: _: lib.nameValuePair (lib.removeSuffix skillFileSuffix file) (builtins.readFile (./haystack/skills + "/${file}")))
    skillFiles;
  # The tools that only read. Pi declares them to the model without `tool_search` and may grant them to subagents;
  # `put` stays behind `tool_search`, and the governing session stays the writer.
  readTools = [ "get" "search" "retrieve" ];

  runtimeToken = import ../lib/runtime-token.nix { inherit pkgs; };
  haystackRun = pkgs.writeShellScriptBin "haystack-run" ''
    if [[ $# == 0 ]]; then
      echo "usage: haystack-run COMMAND [ARG...]" >&2
      exit 2
    fi
    exec ${runtimeToken} HAYSTACK_TOKEN ${lib.escapeShellArg (if tokenFile == null then "" else toString tokenFile)} "$@"
  '';

  # The CLI refuses an http: URL without --allow-http, and the URL of a host that runs the service is a loopback
  # http: one. The wrapper passes the flag for such a configured URL while that URL is the one in effect: not beside
  # a HAYSTACK_URL that is another string or beside any --url (cleartext elsewhere stays the caller's explicit
  # choice), and not a second time (the CLI refuses a repeated option). The flag goes first, so that a literal
  # `--` does not swallow it.
  loopbackHttpUrl = "http://(127\\.0\\.0\\.1|localhost|\\[::1])(:[0-9]+)?/?";
  allowLoopbackHttp = lib.optionalString (url != null && builtins.match loopbackHttpUrl url != null) ''
    allow_http=false
    if [[ "$HAYSTACK_URL" == ${lib.escapeShellArg url} ]]; then
      allow_http=true
    fi
    for argument in "$@"; do
      case "$argument" in
        --) break ;;
        --url|--url=*|--allow-http) allow_http=false; break ;;
      esac
    done
    if [[ "$allow_http" == true ]]; then
      set -- --allow-http "$@"
    fi
  '';

  cliPackage = pkgs.callPackage ../pkg/haystack/client.nix { };
  cli = pkgs.runCommand "haystack-cli-configured" { meta.mainProgram = "haystack"; } ''
    mkdir -p "$out/bin"
    cat > "$out/bin/haystack" <<'SCRIPT'
    #!${pkgs.runtimeShell}
    if [[ -z "''${HAYSTACK_URL:-}" ]]; then
      export HAYSTACK_URL=${lib.escapeShellArg (if url == null then "" else url)}
    fi
    if [[ -z "''${HAYSTACK_TOKEN:-}" && -z "''${HAYSTACK_TOKEN_FILE:-}" ]]; then
      export HAYSTACK_TOKEN_FILE=${lib.escapeShellArg (if tokenFile == null then "" else toString tokenFile)}
    fi
    ${allowLoopbackHttp}exec ${cliPackage}/bin/haystack "$@"
    SCRIPT
    chmod +x "$out/bin/haystack"
  '';
in
{
  options.smind.hm.dev.llm.haystack = {
    enable = lib.mkOption {
      type = lib.types.bool;
      default = false;
      description = ''
        Haystack CLI and memory client for agent harnesses. Defaults to enabled when
        resolvable (explicit url/activityProjectId, or a
        NixOS clients mapping for this account); override to false to opt
        out on a memory host, or to true to fail loudly on partial config.
      '';
    };
    url = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      example = "http://127.0.0.1:47328";
      description = ''
        Haystack server base URL (native Streamable HTTP at /mcp).
        Defaults to the NixOS service loopback URL when enabled there.
        For a value spelled `http://127.0.0.1`, `http://localhost` or
        `http://[::1]` (lower case), with or without a port and with or
        without a trailing slash, the generated
        `haystack` wrapper passes `--allow-http`, which the CLI requires for
        an `http:` URL. An explicit `--url` or a runtime `HAYSTACK_URL` that
        is not this string gets no flag from the wrapper: the caller passes
        `--allow-http` as before.
      '';
    };
    tokenFile = lib.mkOption {
      type = lib.types.nullOr lib.types.path;
      default = null;
      description = ''
        Runtime file holding the raw bearer token (a path, never secret
        material — generated configs carry no bearer secret). Used only when
        neither runtime HAYSTACK_TOKEN nor HAYSTACK_TOKEN_FILE is nonempty.
        Both runtime sources nonempty is an error; neither source and no
        configured file fails at launch, not at evaluation. haystack-run, the
        Pi MCP Authorization header and yolo refuse a token file that resolves
        into the Nix store.
      '';
    };
    userId = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      description = "Expected agent user ID (informational; authorship comes from the token).";
    };
    tokenId = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      description = "Expected token ID (informational).";
    };
    activityProjectId = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      description = ''
        Authoritative shared namespace for GitHub accounting, skill
        drafts and knowledge that spans repositories. Must match the
        server's whoami; propagated into agent policy by the Step 10
        integration.
      '';
    };
  };

  config = lib.mkMerge ([
    {
      # Auto-enable only when fully resolvable; never half-wire. Explicit
      # enable=true with partial config fails loudly via the assertions below.
      smind.hm.dev.llm.haystack.enable = lib.mkDefault (
        llmEnabled && url != null && activityProjectId != null
      );
      # Enrolled-but-unmapped on a memory host is an actionable error even
      # when the client stays disabled: silent no-memory is worse than noise.
      assertions = [
        {
          assertion = !(llmEnabled && hostEnabled && mapping == null && cfg.url == null);
          message = "smind.hm.dev.llm.haystack: this account is enrolled (dev.llm) on a Haystack host but has no clients.<name> mapping and no explicit url — add one; anonymous memory connections are not attempted.";
        }
      ];
    }
    (lib.mkIf cfg.enable {
    assertions = [
      {
        assertion = url != null;
        message = "smind.hm.dev.llm.haystack: set url (or enroll via the NixOS clients mapping).";
      }
      {
        assertion = activityProjectId != null;
        message = "smind.hm.dev.llm.haystack: activityProjectId is required (standalone or NixOS service).";
      }
    ];

    # One logical registry entry; each harness renders it natively.
    programs.mcp.servers.haystack = {
      url = "${url}/mcp";
      headers.Authorization = authHeader;
    };

    # Codex cannot consume an env placeholder in headers: narrow native
    # override replacing only this registry-derived entry.
    programs.codex.settings.mcp_servers.haystack = {
      url = "${url}/mcp";
      bearer_token_env_var = "HAYSTACK_TOKEN";
    };

    smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkMerge [
      # The line Pi lists the server by and the tools it declares to the
      # model, whatever the credential source; the server stays deferred.
      {
        haystack = {
          description = listing;
          toolExposure = lib.genAttrs readTools (_: "direct");
        };
      }
      # Pi expands `Bearer ${HAYSTACK_TOKEN}` from its process env, which
      # bare launches (outside yolo validatedSessionVariables / haystack-run)
      # do not carry. Pi-native `!command` headers resolve at connect time
      # through the same exact-byte-validated runtime-token transport: a
      # runtime literal HAYSTACK_TOKEN still wins, the configured file is the
      # fallback, and no secret material enters the store (paths only).
      (lib.mkIf (tokenFile != null) {
        haystack.headers.Authorization =
          "!printf 'Bearer %s' \"$(${runtimeToken} HAYSTACK_TOKEN ${lib.escapeShellArg (toString tokenFile)})\"";
      })
    ];

    # Exact-byte-validated credential transport (fail-closed launches).
    smind.hm.dev.llm.yolo.validatedSessionVariables = {
      HAYSTACK_TOKEN = if tokenFile == null then "" else toString tokenFile;
    };

    home.packages = [ haystackRun cli ];

    # Shared agent policy (Step 10): one bundle fanned out to Claude, Codex,
    # and Pi by the existing asset-bundle machinery: the section and the
    # skills of ./haystack. Active only with the client enabled; the skill
    # drafts that agents store by it stay inert until a separate
    # explicit installation. Existing issue-filing policy stands unchanged:
    # this accounts filed artifacts, it never files them.
    smind.hm.dev.llm.assetBundles = [
      {
        inherit skills;
        context = [ section ];
      }
    ];
  })
  ] ++ lib.optional subagentsGrantDeclared (lib.mkIf cfg.enable {
    # Joins the default of pi.nix (same priority); an explicit list replaces both.
    smind.hm.dev.llm.pi.subagentsAllowedTools = lib.mkDefault (map (tool: "mcp__haystack__${tool}") readTools);
  }));
}
