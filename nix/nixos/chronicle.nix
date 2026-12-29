{ mkChroniclePackage }:
{ config, lib, pkgs, options, ... }:
let
  cfg = config.smind.services.chronicle;
  credentialDir = "/run/credentials/chronicle.service";
  stateRoot = "/var/lib/chronicle";
  # A native store (MongoDB or ClickHouse): its options, checks and rendering are those of nix/lib/chronicle-native-store.nix.
  # PostgreSQL, the default, is rendered by the module itself as it always was.
  native = import ../lib/chronicle-native-store.nix { inherit lib; };
  isNative = native.isNative cfg;
  filesRoot = "${stateRoot}/${cfg.files.directory}";
  nativeArgs = {
    context = "Chronicle";
    inherit cfg;
    # The units of this module; a readiness unit is another unit's.
    owned = [ "chronicle.service" "chronicle-migrate.service" "chronicle-model-annotation.service" "chronicle-model-embedding.service" ];
    # Not a source of a credential: the service's own credential directory, and the directory of the bytes.
    forbidden = [ "/run/credentials/" ] ++ lib.optional (cfg.files.placement == "filesystem") "${filesRoot}/";
    databaseSet = lib.optional options.smind.services.chronicle.database.passwordFile.isDefined "passwordFile"
      ++ lib.optional (cfg.database.jdbcUrl != "") "jdbcUrl"
      ++ lib.optional (cfg.database.readinessUnit != null) "readinessUnit";
  };
  nativeSettings = native.render (nativeArgs // {
    passwordPath = source: if source == null then null else "${credentialDir}/${source.name}";
    root = filesRoot;
  });
  databaseSettings = {
    jdbcUrl = cfg.database.jdbcUrl;
    databaseUser = cfg.database.user;
    databasePasswordFile = "${credentialDir}/database-password";
    databaseLimits = cfg.database.limits;
  };
  storeCredential = native.credentialSource cfg;
  # Before the server: the PostgreSQL migration, or the readiness of the native store.
  storeUnits = if isNative then native.readinessUnits cfg else [ "chronicle-migrate.service" ];
  # The directory of the bytes is made by the unit itself, as its own user, before the server starts: only there it
  # can be checked and created as the user the server's ancestry check is made for.
  fileRoot = native.guarded (native.renderChecks nativeArgs) (pkgs.writeShellScript "chronicle-file-root" ''
    set -euo pipefail
    umask 077
    ${native.provision { inherit pkgs; root = filesRoot; }}
  '');
  staticTokenName = id: "static-token-${builtins.hashString "sha256" id}";
  maximumBodyBytes = 512 * 1024 * 1024;
  passwordName = id: "user-password-${builtins.hashString "sha256" id}";
  accounts = import ../lib/service-account-options.nix { inherit lib; };
  indexingPolicy = import ../lib/service-indexing-options.nix { inherit lib; };
  accountsKeyName = "accounts-key";
  endpointOptions = {
    endpoint = lib.mkOption { type = lib.types.str; description = "Full OpenAI-compatible operation URL: /v1/chat/completions for annotation, /v1/embeddings for embedding."; };
    model = lib.mkOption { type = lib.types.str; description = "Served model name."; };
    revision = lib.mkOption { type = lib.types.str; description = "Operator-pinned deployment/model revision; changes require explicit maintenance reindex."; };
    credentialFile = lib.mkOption { type = lib.types.str; description = "Runtime API credential file; an explicitly empty file means no Authorization header."; };
    timeoutSeconds = lib.mkOption { type = lib.types.ints.positive; default = 60; };
    maxResponseBytes = lib.mkOption { type = lib.types.ints.positive; default = 4194304; };
  };
  endpointJson = name: endpoint: {
    inherit (endpoint) endpoint model revision timeoutSeconds maxResponseBytes;
    credentialFile = "${credentialDir}/${name}-key";
  };
  # The embedding block states its identity in one of two ways, as the server reads it (chronicle.EmbeddingBlock):
  # declared, by all of these options (sendDimensions with them, false unless set), or reported, by manifestUrl alone.
  # The server takes a key with the value null for a stated key: a block is rendered with the keys of its kind only.
  embeddingDeclared = [ "model" "revision" "dimensions" "queryPrefix" "documentPrefix" ];
  embeddingStates = key: cfg.embedding.${key} != null;
  embeddingReported = embeddingStates "manifestUrl";
  serverSettings = {
    listenHost = cfg.listenAddress;
    listenPort = cfg.port;
    allowedOrigin = if cfg.publicUrl == null then "configuration-required" else cfg.publicUrl;
    secureCookies = !(cfg.loopbackDevelopment || (cfg.allowInsecureHttp && cfg.publicUrl != null && lib.hasPrefix "http://" cfg.publicUrl));
    inherit (cfg) allowInsecureHttp;
    users = lib.mapAttrsToList (id: user: {
      inherit id;
      inherit (user) login enabled;
      passwordHashFile = "${credentialDir}/${passwordName id}";
    } // accounts.renderAdmin cfg.accounts user // accounts.renderIdentities cfg.accounts user) cfg.users;
    staticTokens = map (token: {
      inherit (token) id userId name scopes;
      tokenFile = "${credentialDir}/${staticTokenName token.id}";
    }) cfg.staticTokens;
    # Retain the capacity settings and write the switches only when nondefault (the claim order and its bulk lanes only
    # with the waiting order; the large lanes only when not 1), so a default configuration renders as before.
    indexing = builtins.removeAttrs cfg.indexing (builtins.attrNames indexingPolicy.options
      ++ lib.optional (cfg.indexing.embeddingSessions == 0) "embeddingSessions"
      ++ lib.optional (!cfg.indexing.annotationContinuations) "annotationContinuations"
      ++ lib.optional (!cfg.indexing.providerBackoff) "providerBackoff"
      ++ lib.optionals (cfg.indexing.claimOrder == "source-id") [ "claimOrder" "bulkLanes" ]
      ++ lib.optional (cfg.indexing.largeLanes == 1) "largeLanes")
      // indexingPolicy.renderFlags cfg.indexing;
    inherit (cfg.limits) maxBodyBytes maxFiles maxFileBytes maxMessages sessionTtlSeconds;
    annotation = endpointJson "annotation" cfg.annotation // { inherit (cfg.annotation) requestPolicy; }
      // lib.optionalAttrs (cfg.annotation.protocol != "openai") { inherit (cfg.annotation) protocol transitionMargin; }
      // lib.optionalAttrs (cfg.annotation.servingModel != null) { inherit (cfg.annotation) servingModel; }
      // lib.optionalAttrs (cfg.annotation.servingRevision != null) { inherit (cfg.annotation) servingRevision; }
      // lib.optionalAttrs (cfg.annotation.servingPolicy != null) { inherit (cfg.annotation) servingPolicy; };
    embedding = if embeddingReported
      then builtins.removeAttrs (endpointJson "embedding" cfg.embedding) [ "model" "revision" ] // { inherit (cfg.embedding) manifestUrl; }
      else endpointJson "embedding" cfg.embedding // {
        inherit (cfg.embedding) dimensions sendDimensions queryPrefix documentPrefix;
      };
  } // (if isNative then nativeSettings else databaseSettings)
    // accounts.renderAccounts accounts.accountsJsonKeys.camel cfg.accounts {
      keyFile = "${credentialDir}/${accountsKeyName}";
      secretFile = file: "${credentialDir}/${file.credential}";
      origin = cfg.publicUrl;
    };
  serverConfig = pkgs.writeText "chronicle-server.json" (builtins.toJSON serverSettings);
  migrationConfig = pkgs.writeText "chronicle-migrate.json" (builtins.replaceStrings [ credentialDir ] [ "/run/credentials/chronicle-migrate.service" ] (builtins.toJSON serverSettings));
  runtimeFiles = (if isNative then [ ] else [ cfg.database.passwordFile ]) ++ [ cfg.annotation.credentialFile cfg.embedding.credentialFile ]
    ++ map (u: u.passwordHashFile) (builtins.attrValues cfg.users)
    ++ map (t: t.tokenFile) cfg.staticTokens;
  loginList = map (u: u.login) (builtins.attrValues cfg.users);
  host = if cfg.publicUrl == null then "configuration-required" else
    builtins.head (lib.splitString "/" (lib.removePrefix "https://" (lib.removePrefix "http://" cfg.publicUrl)));

in
{
  imports = [ ./chronicle-models.nix ./service-postgres.nix ];
  options.smind.services.chronicle = {
    enable = lib.mkEnableOption "Chronicle semi-structured agent session archive";
    package = lib.mkOption { type = lib.types.package; default = mkChroniclePackage { inherit pkgs; }; };
    listenAddress = lib.mkOption { type = lib.types.str; default = "127.0.0.1"; description = "Backend binds loopback; use the TLS reverse proxy for remote access."; };
    port = lib.mkOption { type = lib.types.port; default = 47330; };
    publicUrl = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; example = "https://chronicle.example.net"; description = "Exact browser Origin (no trailing slash or path)."; };
    allowInsecureHttp = lib.mkOption { type = lib.types.bool; default = false; description = "Allow plaintext HTTP and non-Secure cookies on a trusted private network. Credentials and archived data are exposed to network observers; prefer HTTPS. Does not open firewall ports or relax loopbackDevelopment rules."; };
    loopbackDevelopment = lib.mkOption { type = lib.types.bool; default = false; description = "Explicitly allow loopback HTTP and insecure cookies for local development only."; };
    users = lib.mkOption {
      type = lib.types.attrsOf (lib.types.submodule {
        options = {
          login = lib.mkOption { type = lib.types.str; description = "Unique login; attribute name is the stable user ID."; };
          passwordHashFile = lib.mkOption { type = lib.types.str; description = "Runtime PBKDF2 password hash file produced by chronicle-server password-hash."; };
          enabled = lib.mkOption { type = lib.types.bool; default = true; };
          inherit (accounts.browserOptions) admin identities;
        };
      });
      default = { };
    };
    accounts = accounts.accountsOptions { serviceName = "Chronicle"; host = if cfg.publicUrl == null then null else builtins.head (lib.splitString ":" host); };
    staticTokens = lib.mkOption {
      default = [ ];
      description = "Immutable config-managed bearer mappings. Token values are loaded only from private runtime files; metadata is visible to the owner.";
      type = lib.types.listOf (lib.types.submodule {
        options = {
          id = lib.mkOption { type = lib.types.strMatching "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"; description = "Stable token UUID."; };
          userId = lib.mkOption { type = lib.types.str; description = "Existing configured owner ID."; };
          name = lib.mkOption { type = lib.types.str; };
          scopes = lib.mkOption { type = lib.types.listOf (lib.types.enum [ "Ingest" "Read" "Raw" "OperateJobs" ]); description = "OperateJobs (requires Read) lets the token list the owner's indexing jobs, retry one and run Retry failed through /api/jobs/v1; nothing else."; };
          tokenFile = lib.mkOption { type = lib.types.str; description = "Private runtime file containing a random strong bearer token, never a Nix store file."; };
        };
      });
    };
    indexing = {
      annotationSessions = lib.mkOption { type = lib.types.ints.between 1 8; default = 4; description = "Concurrent annotation sessions and maximum concurrent annotation requests (including MCP testing). Also runs embedding and publication when embeddingSessions is zero."; };
      embeddingSessions = lib.mkOption { type = lib.types.ints.between 0 8; default = 0; description = "Dedicated workers to embed accepted text and publish it independently of annotation. Zero keeps combined scheduling. Does not change profile identity or the shared embeddingRequests limit."; };
      embeddingRequests = lib.mkOption { type = lib.types.ints.between 1 32; default = 8; description = "Shared concurrent embedding requests across indexing and search, independent of annotation-session admission."; };
      embeddingBatchSize = lib.mkOption { type = lib.types.ints.between 1 16; default = 16; description = "Maximum source pieces in each indexing embedding request."; };
      annotationContinuations = lib.mkOption { type = lib.types.bool; default = false; description = "Keep an annotation answer that stops at a fragment boundary and ask only the rest of its window (migration 031); off, such an answer is rejected and the whole window asked again. Read at start; not part of the profile identity."; };
      claimOrder = lib.mkOption { type = lib.types.enum [ "source-id" "waiting" ]; default = "source-id"; description = "Order in which indexing lanes claim jobs (read at start). source-id: owner, then source id, a large-job permit (largeLanes of them) taken by whichever lane loops first. waiting: oldest waiting job first within its class (bulk: retry-failed, mass retries, rebuilds and the jobs that a change of the embedding model queues for published sessions in the place of finished jobs, versus everything else; a job that such a change puts in the place of an unfinished job keeps that job's class until a reseed); the first largeLanes lanes each own a large-job permit and take deferred large jobs first; needs annotationSessions >= 3."; };
      bulkLanes = lib.mkOption { type = lib.types.ints.positive; default = 1; description = "With claimOrder waiting: lanes that prefer bulk work (1..annotationSessions-largeLanes-1); the lanes after the large and the bulk lanes prefer fresh work. A lane takes the other class when its own has no candidate."; };
      largeLanes = lib.mkOption { type = lib.types.ints.positive; default = 1; description = "Lanes that run jobs of more than 100 windows, and so the jobs of that size that run at once in the server (read at start; not part of the profile identity). With claimOrder waiting: the first largeLanes lanes, which take deferred large jobs first and any job when none waits (1..annotationSessions-bulkLanes-1, so that one lane at least prefers fresh work); each lane beyond the first is one lane fewer that prefers fresh work. With claimOrder source-id: the large-job permits that lanes hold at once (1..annotationSessions)."; };
      providerBackoff = lib.mkOption { type = lib.types.bool; default = false; description = "Back off after model-provider failures (read at start): a job answered HTTP 429/503/529 is held with its attempt refunded, one answered 500/502/504/408 or failing by deadline or transport is held with its attempt charged (1, 2, 4, 8, then 15 minutes; the tenth failure in a row without progress fails it), and the lane that ran it pauses 1, 2, 4, 8, then 15 minutes before its next claim. Off, every provider failure is recorded as before."; };
    } // indexingPolicy.options;
    annotation = lib.mkOption { type = lib.types.submodule { options = endpointOptions // {
      requestPolicy = lib.mkOption { type = lib.types.submodule { options = {
        identity = lib.mkOption { type = lib.types.str; description = "Annotation profile identity, folded into the index profile. Change it only with an explicit owner rebuild."; };
        responseTokens = lib.mkOption { type = lib.types.int; description = "Completion-token cap of every annotation request."; };
        body = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; description = "Extra top-level request fields merged into every annotation request. Chronicle-owned fields (model, messages, max_tokens, temperature, response_format, stream) are refused at configuration decode."; };
      }; }; description = "Structured-output request policy: index identity, completion cap and extra request body."; };
      protocol = lib.mkOption { type = lib.types.enum [ "openai" "block-tagger" ]; default = "openai"; description = "Annotation wire protocol: openai (/v1/chat/completions) or block-tagger (/v1/tag-scores single-pass 3-way logits with native Scala extract-v1 grounding)."; };
      transitionMargin = lib.mkOption { type = lib.types.number; default = 1.0; description = "Interior NEW-task logit penalty for block-tagger protocol."; };
      servingModel = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Actual serving annotator model name shown in UI and recorded per generation in ch_generations, decoupled from the index profile compatibility key."; };
      servingRevision = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Actual serving annotator checkpoint/revision shown in UI and recorded per generation."; };
      servingPolicy = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Actual serving annotator policy/protocol shown in UI and recorded per generation."; };
    }; }; description = "Annotation model endpoint and explicit profile identity."; };
    embedding = lib.mkOption {
      type = lib.types.submodule {
        options = endpointOptions // {
          manifestUrl = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Address of the embedding server's manifest (embedding-manifest-v1), for an identity the embedding server reports: set it alone, with model, revision, dimensions, queryPrefix and documentPrefix left null and sendDimensions left false. It has the scheme, host and port of endpoint (the endpoint's credential is sent to it); the server refuses another origin. Chronicle asks it at every start and while it runs, and holds embedding while the embedding server reports another identity. A start (the server's, or chronicle-migrate's before it) under another embedding space than an owner's profile has, the annotation identity being the same, retargets that owner to the new embedding space, without a confirmation: a step that cannot be undone and has preconditions (chronicle/docs/operations.md: A change of the embedding model, which says what is then embedded again). It decides that by the owners' stored targets, not by whether it adopted a manifest. chronicle-migrate asks it too: with no adoption saved yet it fails model-identity-unknown when the embedding server cannot be reached, and with one saved, as with a declared block, it needs no embedding server. No option of this module orders chronicle-migrate after an embedding server, so for a first deployment with manifestUrl the operator orders it (systemd.services.chronicle-migrate after and wants), or starts the archive once with a declared block, whose adoption is saved. Not beside the managed embedding role of this host (models.embedding, nix/nixos/chronicle-models.nix): the role derives the manifest it serves from this block's dimensions, sendDimensions, queryPrefix and documentPrefix and gives the block its model and revision, so the block stays declared, and other services name the role's manifest, <endpoint>/manifest, as theirs. Null: the identity is declared by those options."; };
          model = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Served model name, of a declared identity."; };
          revision = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Operator-pinned deployment/model revision of a declared identity. One of the six settings that are the identity (model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix; the endpoint, the credential file, the timeout and the response bound are not): after an edit of one of the six the next start is under another embedding space, and without a confirmation it retargets the owners whose profile differs from the new one in the embedding space alone, a step that cannot be undone and has preconditions, among them that every process is stopped before the endpoint answers with another model (chronicle/docs/operations.md: A change of the embedding model, which says what is then embedded again)."; };
          dimensions = lib.mkOption { type = lib.types.nullOr lib.types.ints.positive; default = null; description = "Exact model output dimensions of a declared identity, validated at startup and indexing."; };
          sendDimensions = lib.mkOption { type = lib.types.bool; default = false; description = "Send the optional OpenAI dimensions request parameter only for models supporting output truncation. dimensions always validates the actual/stored vector length, even when this flag is false. Part of a declared identity: beside manifestUrl it stays false and is not rendered, and true is refused."; };
          queryPrefix = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Model-specific query instruction prefix of a declared identity (explicitly empty if none)."; };
          documentPrefix = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Model-specific document prefix of a declared identity, distinct from query prefix when required."; };
        };
      };
    };
    database = {
      limits = import ../lib/jdbc-limits-options.nix { inherit lib; lockTimeoutMs = 35000; idleTransactionTimeoutMs = 60000; socketTimeoutMs = 35000; };
      manageLocal = lib.mkOption { type = lib.types.bool; default = false; description = "Retired: must remain false. Configure the explicitly migrated shared servicePostgres provider separately."; };
      readinessUnit = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; };
      ssdTuning = lib.mkOption { type = lib.types.bool; default = false; description = "Retired: must remain false. Select measured cluster policy explicitly on ponygirls.servicePostgres; this consumer never owns cluster tuning."; };
      name = lib.mkOption { type = lib.types.str; default = "chronicle"; };
      user = lib.mkOption { type = lib.types.str; default = "chronicle"; };
      passwordFile = lib.mkOption { type = lib.types.str; description = "Runtime database password file; never embed a password in jdbcUrl."; };
      jdbcUrl = lib.mkOption { type = lib.types.str; default = ""; description = "External JDBC URL when manageLocal=false; provision the vector extension there."; };
    };
    limits = {
      maxBodyBytes = lib.mkOption { type = lib.types.ints.between 1 maximumBodyBytes; default = 8388608; description = "Bounded ingest body size (maximum 512MiB); collector progress always has its own 64KiB cap."; };
      maxFiles = lib.mkOption { type = lib.types.ints.positive; default = 16; };
      maxFileBytes = lib.mkOption { type = lib.types.ints.positive; default = 4194304; };
      maxMessages = lib.mkOption { type = lib.types.ints.positive; default = 10000; };
      sessionTtlSeconds = lib.mkOption { type = lib.types.ints.positive; default = 30 * 24 * 60 * 60; description = "Compatibility-only setting retained in generated configuration. Browser sessions have no idle or absolute timeout; logout, revocation and account disabling still invalidate sessions."; };
    };
    proxy = {
      enable = lib.mkOption { type = lib.types.bool; default = true; };
      acmeHost = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; description = "Existing ACME certificate name; null means TLS termination is managed separately."; };
    };
  } // native.options;

  config = lib.mkIf cfg.enable (lib.mkMerge [
    {
      assertions = [
        { assertion = cfg.listenAddress == "127.0.0.1" || cfg.listenAddress == "::1"; message = "Chronicle: bind the backend to loopback and expose it through a TLS proxy."; }
        { assertion = cfg.publicUrl != null && (lib.hasPrefix "https://" cfg.publicUrl || (cfg.allowInsecureHttp && lib.hasPrefix "http://" cfg.publicUrl) || (cfg.loopbackDevelopment && (lib.hasPrefix "http://127.0.0.1:" cfg.publicUrl || lib.hasPrefix "http://localhost:" cfg.publicUrl))); message = "Chronicle: HTTPS publicUrl is required unless allowInsecureHttp or loopbackDevelopment is explicit."; }
        { assertion = cfg.publicUrl == null || !(lib.hasSuffix "/" cfg.publicUrl); message = "Chronicle: publicUrl must be the exact Origin without trailing slash."; }
        { assertion = cfg.indexing.claimOrder != "waiting" || (cfg.indexing.annotationSessions >= 3 && cfg.indexing.bulkLanes <= cfg.indexing.annotationSessions - 2); message = "Chronicle: indexing.claimOrder \"waiting\" needs annotationSessions >= 3 and bulkLanes 1..annotationSessions-2."; }
        { assertion = if cfg.indexing.claimOrder == "waiting" then cfg.indexing.largeLanes <= cfg.indexing.annotationSessions - cfg.indexing.bulkLanes - 1 else cfg.indexing.largeLanes <= cfg.indexing.annotationSessions; message = "Chronicle: indexing.largeLanes must be 1..annotationSessions-bulkLanes-1 with claimOrder \"waiting\" and 1..annotationSessions with \"source-id\"."; }
        { assertion = !cfg.loopbackDevelopment || (cfg.publicUrl != null && (lib.hasPrefix "http://127.0.0.1:" cfg.publicUrl || lib.hasPrefix "http://localhost:" cfg.publicUrl)); message = "Chronicle: loopbackDevelopment is only valid with a loopback HTTP Origin."; }
        { assertion = lib.any (u: u.enabled) (builtins.attrValues cfg.users); message = "Chronicle: configure at least one enabled static user."; }
        { assertion = builtins.length (map (t: lib.toLower t.id) cfg.staticTokens) == builtins.length (lib.unique (map (t: lib.toLower t.id) cfg.staticTokens)); message = "Chronicle: static token IDs must be distinct."; }
        { assertion = lib.all (t: builtins.hasAttr t.userId cfg.users && t.name != "" && builtins.stringLength t.name <= 128 && t.scopes != [ ] && builtins.length t.scopes == builtins.length (lib.unique t.scopes) && (!(builtins.elem "Raw" t.scopes) || builtins.elem "Read" t.scopes) && (!(builtins.elem "OperateJobs" t.scopes) || builtins.elem "Read" t.scopes)) cfg.staticTokens; message = "Chronicle: static tokens require configured owners, bounded names and nonempty distinct valid scopes (Raw and OperateJobs require Read)."; }
        { assertion = builtins.length loginList == builtins.length (lib.unique loginList); message = "Chronicle: logins must be unique."; }
        { assertion = lib.all (p: lib.hasPrefix "/" p && !(lib.hasPrefix builtins.storeDir p)) runtimeFiles; message = "Chronicle: all credential files must be runtime paths outside the Nix store."; }
        { assertion = !cfg.database.ssdTuning; message = "Chronicle: database.ssdTuning has been retired; configure measured ponygirls.servicePostgres.randomPageCost, effectiveIoConcurrency and maintenanceIoConcurrency explicitly. Chronicle no longer owns cluster tuning."; }
        { assertion = !cfg.database.manageLocal; message = "Chronicle: implicit manageLocal has been retired. Migrate logically into the explicit shared servicePostgres provider and supply its connection fields/readinessUnit."; }
        { assertion = isNative || cfg.database.manageLocal || cfg.database.jdbcUrl != ""; message = "Chronicle: external database requires jdbcUrl and a preinstalled vector extension."; }
        { assertion = if embeddingReported then !(lib.any embeddingStates embeddingDeclared) && !cfg.embedding.sendDimensions else lib.all embeddingStates embeddingDeclared; message = "Chronicle: embedding states either manifestUrl (the embedding server reports its identity; sendDimensions stays false) or all of model, revision, dimensions, queryPrefix and documentPrefix (the configuration declares it), never both and never neither."; }
        { assertion = !(embeddingReported && cfg.models.embedding.enable); message = "Chronicle: embedding.manifestUrl is not set beside the managed embedding role (models.embedding.enable): the role derives the manifest it serves from this block's dimensions, sendDimensions, queryPrefix and documentPrefix and gives the block its model and revision, so the block stays declared."; }
        { assertion = !isNative || (!embeddingReported && lib.all embeddingStates embeddingDeclared); message = "Chronicle: a native storage requires a declared embedding identity (model, revision, dimensions, queryPrefix and documentPrefix; manifestUrl stays null): an identity the embedding server reports is not hosted on a native store."; }
      ] ++ native.assertions nativeArgs ++ accounts.accountsAssertions {
        context = "Chronicle";
        settings = cfg.accounts;
        users = cfg.users;
        keyFile = cfg.accounts.keyFile;
        origin = cfg.publicUrl;
      } ++ accounts.signInAssertions {
        context = "Chronicle";
        settings = cfg.accounts;
        # Every user of this module is a person with a login and a password hash.
        users = lib.mapAttrs (_: user: user // { type = "human"; }) cfg.users;
        origin = cfg.publicUrl;
      };
      users.groups.chronicle = { };
      users.users.chronicle = { isSystemUser = true; group = "chronicle"; };
      systemd.services.chronicle-migrate = lib.mkIf (!isNative) {
        # A reported embedding block makes migrate ask the embedding server for its manifest (it fails
        # model-identity-unknown while no adoption is saved and the server cannot be asked); a declared one asks
        # nothing, and its unit is the unit it was.
        description = if embeddingReported then "Chronicle database-scoped migrations without HTTP (asks the embedding server for its manifest)" else "Chronicle database-scoped migrations without HTTP/models";
        wantedBy = [ "multi-user.target" ];
        after = lib.optional (cfg.database.readinessUnit != null) cfg.database.readinessUnit;
        requires = lib.optional (cfg.database.readinessUnit != null) cfg.database.readinessUnit;
        serviceConfig = {
          Type = "oneshot"; User = "chronicle"; Group = "chronicle"; RemainAfterExit = true;
          ExecStart = "${cfg.package}/bin/chronicle-server migrate ${migrationConfig}";
          LoadCredential = config.systemd.services.chronicle.serviceConfig.LoadCredential;
          UMask = "0077"; TimeoutStartSec = 180;
        };
      };
      systemd.services.chronicle = {
        description = "Chronicle agent session archive and search";
        wantedBy = [ "multi-user.target" ];
        after = [ "network-online.target" ] ++ storeUnits;
        wants = [ "network-online.target" ];
        requires = storeUnits;
        serviceConfig = {
          User = "chronicle";
          Group = "chronicle";
          ExecStart = "${cfg.package}/bin/chronicle-server serve ${serverConfig}";
          LoadCredential = (if isNative then lib.optional (storeCredential != null) "${storeCredential.name}:${storeCredential.source}" else [ "database-password:${cfg.database.passwordFile}" ]) ++ [
            "annotation-key:${cfg.annotation.credentialFile}"
            "embedding-key:${cfg.embedding.credentialFile}"
          ] ++ lib.mapAttrsToList (id: u: "${passwordName id}:${u.passwordHashFile}") cfg.users
            ++ map (t: "${staticTokenName t.id}:${t.tokenFile}") cfg.staticTokens
            ++ lib.optional cfg.accounts.enable "${accountsKeyName}:${cfg.accounts.keyFile}"
            ++ map (file: "${file.credential}:${file.path}") (accounts.signInFiles cfg.accounts);
          # IOApp TERM runs shutdown hooks, then the native runtime exits 128 + SIGTERM.
          SuccessExitStatus = [ 143 ];
          Restart = "on-failure";
          RestartSec = 5;
          TimeoutStopSec = 60;
          StateDirectory = "chronicle";
          WorkingDirectory = stateRoot;
          UMask = "0077";
          NoNewPrivileges = true;
          PrivateTmp = true;
          ProtectSystem = "strict";
          ProtectHome = true;
          RestrictSUIDSGID = true;
          CapabilityBoundingSet = "";
        } // lib.optionalAttrs (isNative && cfg.files.placement == "filesystem") { ExecStartPre = [ "${fileRoot}" ]; };
      };
    }
    (lib.mkIf cfg.proxy.enable {
      services.nginx.enable = true;
      services.nginx.virtualHosts.${host} = {
        forceSSL = cfg.proxy.acmeHost != null;
        useACMEHost = cfg.proxy.acmeHost;
        locations."/" = {
          proxyPass = "http://${if cfg.listenAddress == "::1" then "[::1]" else cfg.listenAddress}:${toString cfg.port}";
          proxyWebsockets = true;
          extraConfig = ''
            proxy_set_header X-Forwarded-For $remote_addr;
            proxy_buffering off;
            proxy_read_timeout 90s;
            client_max_body_size ${toString cfg.limits.maxBodyBytes};
          '';
        };
      };
    })
  ]);
}
