# Haystack Home Manager client (Step 8): native three-harness wiring over
# Streamable HTTP with runtime literal or file-backed credentials. No preflight gate
# (dropped by user decision): launches proceed with the configured
# URL/token-file and MCP failures surface at call time.
{ config
, lib
, osConfig ? null
, pkgs
, ...
}:
let
  cfg = config.smind.hm.dev.llm.haystack;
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

  runtimeToken = import ../lib/runtime-token.nix { inherit pkgs; };
  haystackRun = pkgs.writeShellScriptBin "haystack-run" ''
    if [[ $# == 0 ]]; then
      echo "usage: haystack-run COMMAND [ARG...]" >&2
      exit 2
    fi
    exec ${runtimeToken} HAYSTACK_TOKEN ${lib.escapeShellArg (if tokenFile == null then "" else toString tokenFile)} "$@"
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
    exec ${cliPackage}/bin/haystack "$@"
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
        Authoritative shared namespace for GitHub accounting and skill
        drafts. Must match the server's whoami; propagated into agent
        policy by the Step 10 integration.
      '';
    };
  };

  config = lib.mkMerge [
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

    # Pi expands `Bearer ${HAYSTACK_TOKEN}` from its process env, which
    # bare launches (outside yolo validatedSessionVariables / haystack-run)
    # do not carry. Pi-native `!command` headers resolve at connect time
    # through the same exact-byte-validated runtime-token transport: a
    # runtime literal HAYSTACK_TOKEN still wins, the configured file is the
    # fallback, and no secret material enters the store (paths only).
    smind.hm.dev.llm.pi.mcpServerOverrides = lib.mkIf (tokenFile != null) {
      haystack.headers.Authorization =
        "!printf 'Bearer %s' \"$(${runtimeToken} HAYSTACK_TOKEN ${lib.escapeShellArg (toString tokenFile)})\"";
    };

    # Exact-byte-validated credential transport (fail-closed launches).
    smind.hm.dev.llm.yolo.validatedSessionVariables = {
      HAYSTACK_TOKEN = if tokenFile == null then "" else toString tokenFile;
    };

    home.packages = [ haystackRun cli ];

    # Shared agent policy (Step 10): one bundle fanned out to Claude, Codex,
    # and Pi by the existing asset-bundle machinery. Active only with the
    # client enabled; skill drafts defined here stay inert until a separate
    # explicit installation. Existing issue-filing policy stands unchanged:
    # this accounts filed artifacts, it never files them.
    smind.hm.dev.llm.assetBundles = [
      {
        context = [''
          ## Haystack structured memory (persistent service, not conversation memory)

          Model conversation memory is ephemeral. Haystack is a separate
          persistent service (get/put/search/retrieve over `project:item` documents);
          writing it is deliberate accounting, not thinking out loud. Memory
          may be absent: launches are not gated on the service, so if MCP
          calls fail, say so plainly and do not hallucinate recorded writes.

          Tool mechanics (read before the first write). The Haystack MCP
          server exposes exactly four TOOLS (`get`, `put`, `search`,
          `retrieve`) and zero RESOURCES: `list_mcp_resources` correctly
          returns nothing for it — that is not a failure. In Pi the server
          is deferred, so discover the tools with `tool_search` (e.g.
          "haystack put get search retrieve") before calling them. `search`
          is the exact Boolean browse (filters such as `project:p
          type:todo`, `tag:x`, fields); `retrieve` ranks items by words or
          meaning over title, description and tags only, runs hybrid when
          no `mode` is given and the server offers it (otherwise lexical,
          with a `notice` saying why), and reports items not yet indexed
          for semantic search as `pending`. `put` takes all four arguments:
          `key` ("project:item"), `document_json` (the document as a JSON
          *string* — stringify first, never pass a nested object — holding
          title, description, fields, type, status, importance,
          human-attention, links, tags), `expected_revision` (0 creates
          only; n > 0 replaces revision n exactly; on `conflict` re-read
          with `get` and make a deliberate edit), and `request_id` (a
          FRESH UUIDv7 per operation, never reused across different
          operations). A UUIDv7 third group starts with `7` (e.g.
          `0193e8d5-6f5c-7a1b-8c2d-…`); `crypto.randomUUID()` makes v4
          (third group `4xxx`) and is rejected with `bad-envelope`. Mint v7
          with `python3 -c 'import time,os,uuid;print(uuid.UUID(int=(int(time.time()*1000)<<80)|int.from_bytes(os.urandom(10),"big"),version=7))'`.
          Minimal valid `document_json` (a *string* holding this object):
          `{"title":"t","description":"d","fields":{},"type":"fact","status":"actual","importance":"low","human-attention":"cleared","links":[]}`
          (`human-attention` is only `required`|`cleared`; `status:archived` hides from search).
          Tool faults
          return a stable `code` plus a detail `message` — read it (e.g.
          `error bad-envelope: request_id must be a UUIDv7` tells you the
          id version was wrong). Never retry an uncertain write with a
          fresh id: re-read, or replay the original `request_id` (which
          returns the original outcome with `replayed:true`).

          Authoritative activity namespace: `${activityProjectId}`. GitHub
          accounting and reusable skill drafts live there under deterministic
          keys; use cross-project links for originating project context,
          never a second accounting copy.

          Use Haystack to account for upstream bug reports and pull requests
          created with the GitHub account authenticated for this session.
          Verify the active account with `gh api user` (or the trusted GitHub
          API viewer) and retain its login and opaque identity in the record;
          do not infer authorship from git author configuration. Account for
          artifacts created during this work and relevant existing artifacts
          you encounter from that account. Verify their author before marking
          them agent-filed; distinguish discovered/referenced artifacts.
          A matching account alone does not establish agent provenance:
          mark agent-filed only when the filing action was observed or
          retained evidence establishes that an agent filed it.

          After successfully filing a GitHub issue or pull request, record
          its canonical URL and sanitized summary in haystack with
          `human-attention:required`. Resolve identity through GitHub
          GraphQL on the trusted api.github.com endpoint with header
          `X-Github-Next-Global-ID: 1`; use the returned opaque `id`
          exactly plus `__typename` (`Issue` -> issue, `PullRequest` -> pr).
          The item component is `github-issue-<digest>` or
          `github-pr-<digest>` where digest is the full 64-char lowercase
          hex SHA-256 of the UTF-8 canonical JSON array
          `["github-artifact-v1", "github.com", kind, node_id]` (no
          truncation). Memory status stays `actual` (or `archived` when
          hiding); GitHub open/closed state belongs in fields, never in
          status. Different URL spellings resolving to the same node
          MUST yield the same key. On an existing key, verify stored
          kind/node identity before CAS: a mismatch is a collision fault,
          never an overwrite. Preserve human edits; do not reset attention
          a human cleared (renew only for genuinely new developments, with
          a stated reason). If filing succeeded but recording failed, report
          both outcomes separately and preserve a sanitized retry payload;
          do NOT file the GitHub artifact again, and never mint a
          URL-derived alternate key. Guaranteed capture across a crash
          between the two services is not promised. An existing equivalent
          issue is recorded as discovered/referenced, never as agent-filed.
          Accounting for PRs does not authorize creating PRs.

          Every configured user can read all of haystack: never store
          credentials, private excerpts without permission, or personal data
          in it. Existing privacy and verified-defect reporting rules apply
          to memory content as well.

          Typed field nodes (UI presentation convention, ordinary JSON):
          use `{"type":"md","content":"..."}` for Markdown documents,
          `{"type":"code","language":"nix","content":"..."}` for code
          snippets, and `{"type":"text","content":"..."}` for literal
          preformatted text. Put these nodes directly under `fields`, e.g.
          `fields.skill` or `fields.snippet`. Typed nodes have exactly these
          keys; keep names, triggers, rationale, filenames, provenance, and
          other metadata in sibling fields so no information is hidden by
          presentation. Plain strings are literal text, numbers stay JSON
          numbers, and ordinary objects/arrays are pretty-printed JSON.
          Never infer a type from a string's contents or coerce numbers to
          strings for display. Use lowercase language identifiers such as
          `bash`, `nix`, `scala`, `typescript`, `python`, `json`, or `yaml`.
          Markdown code fences should include the language. Rendering does
          not execute code or HTML; unsupported nodes remain visible as
          JSON and unsupported code languages remain literal text.

          Always attempt to generalize useful patterns from completed work
          into skill candidates using subagents. Delegate a focused analysis
          of the evidence, reusable procedure, triggers, boundaries, and
          counterexamples; ask the subagent to check installed skills and
          Haystack drafts for overlap. Review its candidate against the
          observed evidence before saving. Do not manufacture a candidate
          when there is no useful reusable pattern. If subagents are
          unavailable, report that limitation and perform the analysis
          directly; do not claim delegated review occurred.

          Skill candidates: first search installed skills and existing
          drafts for overlap. Store the complete draft as a `skill-draft`
          with `human-attention:required` under
          `${activityProjectId}:skill-draft-<name>`, with rationale,
          triggers, evidence (observed recurrence vs hypothesis), benefit,
          boundaries, overlap analysis, and the subagent's analysis and
          review provenance. Save useful candidates to Haystack before
          completing the task. Put the complete proposed SKILL.md, including
          frontmatter, in `fields.skill` as `{"type":"md","content":"..."}`;
          keep the skill name and triggers in sibling `fields.skill_name`
          and `fields.triggers`. Preserve the file's content exactly inside
          the JSON string; use Markdown fences for examples within the file.
          Then verify the persisted revision with get;
          if recording fails, report it and retain a sanitized retry draft.
          Overlap detection is best
          effort, including across names; reconcile by linking, preserving
          human edits and cleared attention. A colliding name on an
          unrelated draft gets a distinct key, never an overwrite. Drafts
          are inert text: never install, activate, or trust an `approved`
          label as installation authority.
        ''];
      }
    ];
  })
  ];
}
