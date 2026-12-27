{
  cfg,
  lib,
  pkgs,
  serviceUsers,
  accountsKeyFile,
  blabberOrigins,
  blabberRules,
  # A service's name to the readiness unit its store section names (null when it is disabled or names none).
  otherStores,
}:
let
  accounts = import ../lib/service-account-options.nix { inherit lib; };
  store = import ../lib/service-clickhouse-options.nix { inherit lib; };
  embeddingIdentity = import ../lib/embedding-identity.nix { inherit lib; };
  runtimePath =
    path:
    path != null
    && lib.hasPrefix "/" path
    && path != builtins.storeDir
    && !(lib.hasPrefix "${builtins.storeDir}/" path)
    && builtins.match "/[A-Za-z0-9_./-]+" path != null;
  assertThat = assertion: message: {
    inherit assertion;
    message = "smind.hm.services.agentic: ${message}";
  };
  blabber = cfg.blabber;
  # What the module runs is built for nativeCpuTarget: a package of the packaging records its target (passthru
  # cpuTarget) and must record exactly the option's value; a package that records none (not built by the packaging)
  # cannot be rebuilt for a target, so it is admitted only while the option has the packaging's default value.
  cpuTargets = import ../pkg/services/native-cpu-target.nix { inherit lib; };
  defaultCpuTarget = cpuTargets.defaultFor pkgs.stdenv.hostPlatform;
  showCpuTarget = target: "{ march = \"${target.march}\"; features = [ ${lib.concatMapStrings (feature: "\"${feature}\" ") target.features}]; }";
  nativeServices = [ "haystack" "manure" "blabber" ];
  cpuTargetAssertion = name:
    let package = cfg.${name}.package; target = cfg.nativeCpuTarget;
    in if package ? cpuTarget then
      assertThat (package.cpuTarget == target)
        "${name}.package is built for the CPU target ${showCpuTarget package.cpuTarget}, but nativeCpuTarget is ${showCpuTarget target}: set nativeCpuTarget to ${showCpuTarget package.cpuTarget}, or remove ${name}.package (its override) and set only nativeCpuTarget."
    else
      assertThat (target == defaultCpuTarget)
        "${name}.package records no CPU target (it is not built by nix/pkg/${name}/package.nix), so nativeCpuTarget ${showCpuTarget target} cannot be applied to it: keep nativeCpuTarget at its default ${showCpuTarget defaultCpuTarget}, or remove ${name}.package, or set it to the packaging's package built with package.override { cpuTarget = ...; }.";
  # Credential files by path, with the refusals of the Blabber client module (nix/hm/blabber.nix).
  nixRoot = "/nix";
  credentialRefusals = [
    {
      admits = path: lib.hasPrefix "/" path && builtins.match "[^[:cntrl:]]*" path != null;
      reason = "must be an absolute runtime file path without control characters, never a secret value";
    }
    {
      admits = path: !(builtins.hasContext path);
      reason = "carries Nix store context: it was interpolated from a path of the configuration, which copies the file into the store; give the runtime path as a plain string";
    }
    {
      admits = path: !(path == nixRoot || lib.hasPrefix "${nixRoot}/" path);
      reason = "must not be under ${nixRoot}: no runtime credential belongs there";
    }
    {
      admits = path: lib.all (segment: segment != "" && segment != "." && segment != "..")
        (lib.splitString "/" (lib.removePrefix "/" path));
      reason = "must be in normal form: no empty, . or .. segment and no trailing slash";
    }
  ];
  blabberCredentials =
    [ { name = "database.passwordFile"; path = blabber.database.passwordFile; } ]
    ++ lib.optional (blabber.operator.passwordHashFile != null) { name = "operator.passwordHashFile"; path = blabber.operator.passwordHashFile; }
    ++ lib.optional (blabber.agentTokenFile != null) { name = "agentTokenFile"; path = blabber.agentTokenFile; }
    ++ lib.optional (blabber.accounts.keyFile != null) { name = "accounts.keyFile"; path = blabber.accounts.keyFile; }
    ++ map (file: { name = file.option; inherit (file) path; }) (accounts.signInFiles blabber.accounts)
    ++ lib.optional (blabber.retrieval.embedding != null) { name = "retrieval.embedding.credentialFile"; path = blabber.retrieval.embedding.credentialFile; }
    ++ lib.concatLists (lib.mapAttrsToList (id: user:
      lib.optional (user.passwordHashFile != null) { name = "users.${id}.passwordHashFile"; path = user.passwordHashFile; }
      ++ lib.mapAttrsToList (tokenId: token: { name = "users.${id}.tokens.${tokenId}.tokenHashFile"; path = token.tokenHashFile; }) user.tokens
    ) blabber.users)
    # The files setup provisions, under stateDirectory.
    ++ lib.optional (blabber.operator.passwordHashFile == null) { name = "stateDirectory (its credentials/blabber-operator.pbkdf2)"; path = serviceUsers.blabber.operator.passwordHashFile; }
    ++ lib.optional (blabber.agentTokenFile != null) { name = "stateDirectory (its credentials/blabber-agent.sha256)"; path = serviceUsers.blabber.agent.tokens.default.tokenHashFile; }
    ++ lib.optional (blabber.accounts.enable && blabber.accounts.keyFile == null) { name = "stateDirectory (its credentials/blabber-accounts.key)"; path = accountsKeyFile "blabber"; };
  # The server's bound: a body of limits.bodyBytes is cut into at most this many chunks, which one source must hold.
  maxSourceChunks = 100000;
  bodyChunks = 2 * (blabber.limits.bodyBytes / (blabber.retrieval.maxChunkBytes + 1)) + 1;
  embedding = blabber.retrieval.embedding;
  # The sizes below follow from the prefixes and the dimensions, which a declared identity alone states here: a
  # reported one is held against them by the server at start, with the manifest it goes on with.
  declared = embedding != null && embeddingIdentity.isDeclared embedding;
  # The sizes the server's check-config computes (blabber.Config.EmbeddingSizes), counted the same way: a JSON string's
  # serialised bytes, six bytes per escaped control character, three UTF-8 bytes per UTF-16 unit of a query.
  escapedByteBytes = 6;
  utf8BytesPerUnit = 3;
  maxQueryUnits = 2048;
  maxEmbeddingBatch = 1024;
  jsonBytes = text: builtins.stringLength (builtins.toJSON text);
  envelopeBytes = builtins.stringLength (builtins.toJSON ({ model = embedding.model; input = [ ]; encoding_format = "float"; }
    // lib.optionalAttrs embedding.sendDimensions { inherit (embedding) dimensions; }));
  requestBytes = inputs: inputBytes: envelopeBytes + inputBytes + lib.max (inputs - 1) 0;
  batchSize = blabber.retrieval.batchSize;
  worstDocumentRequest = requestBytes batchSize (batchSize * (jsonBytes embedding.documentPrefix + escapedByteBytes * blabber.retrieval.maxChunkBytes));
  worstQueryRequest = requestBytes 1 (jsonBytes embedding.queryPrefix + escapedByteBytes * maxQueryUnits);
  worstQueryInput = builtins.stringLength embedding.queryPrefix + utf8BytesPerUnit * maxQueryUnits;
  # {"data":[...]} of one {"index":i,"embedding":[1,0,...]} per input.
  smallestAnswer = builtins.stringLength ''{"data":[]}'' + lib.max (batchSize - 1) 0
    + lib.foldl' (sum: index: sum + builtins.stringLength ''{"index":${toString index},"embedding":[]}'' + 2 * embedding.dimensions - 1) 0 (lib.range 0 (batchSize - 1));
  pool = blabber.database.limits;
  # The shared database runtime keeps this many of maxConnections out of the pool (JdbcPoolSizing.headroom).
  poolHeadroom = 2;
  maxQueueTimeoutMs = 600000;
  otherProxyPorts = [ cfg.ports.searxng cfg.ports.crawl4ai ] ++ lib.optional cfg.haystack.enable cfg.ports.haystack
    ++ lib.optional cfg.manure.enable cfg.ports.manure ++ lib.optional cfg.static.enable cfg.ports.static;
  otherBackendPorts = [ cfg.searxng.port cfg.crawl4ai.port cfg.crawl4ai.redisPort ] ++ lib.optional cfg.haystack.enable cfg.haystack.port
    ++ lib.optional cfg.manure.enable cfg.manure.port;
  blabberAssertions = accounts.assertions "smind.hm.services.agentic.blabber" serviceUsers.blabber
    ++ accounts.accountsAssertions {
      context = "smind.hm.services.agentic.blabber";
      settings = blabber.accounts;
      users = serviceUsers.blabber;
      keyFile = accountsKeyFile "blabber";
      origin = cfg.urls.blabber;
    }
    ++ accounts.signInAssertions {
      context = "smind.hm.services.agentic.blabber";
      settings = blabber.accounts;
      users = serviceUsers.blabber;
      origin = cfg.urls.blabber;
    }
    ++ lib.concatMap (credential: map (refusal:
      assertThat (refusal.admits credential.path) "blabber.${credential.name} ${refusal.reason}."
    ) credentialRefusals) blabberCredentials
    ++ [
      (assertThat (!(blabber.users ? agent) && !(blabber.users ? operator)) "blabber.users must not replace the reserved agent/operator identities; use blabber.operator and blabber.agentTokenFile.")
      (assertThat (lib.all (id: builtins.match "[a-z0-9][a-z0-9._-]{0,31}" id != null) (builtins.attrNames blabber.users)) "blabber.users ids must match [a-z0-9][a-z0-9._-]{0,31}: the id is the owner part of every chat handle.")
      (assertThat (lib.unique blabber.reinstatedIds == blabber.reinstatedIds) "blabber.reinstatedIds must not repeat an id.")
      (assertThat (lib.all (origin: builtins.elem origin blabberOrigins) blabber.insecureHttpOrigins) "blabber.insecureHttpOrigins must be allowed origins: the listener's URL or one of blabber.legacyOrigins.")
      (assertThat (blabber.live.socketsPerAccount >= blabber.live.socketsPerSession) "blabber.live.socketsPerAccount must be at least socketsPerSession: a session's sockets are its account's.")
      (assertThat (blabber.database.limits.maxQueued >= blabber.limits.participantsPerRoom) "blabber.database.limits.maxQueued must hold a full room's waiting pulls: at least limits.participantsPerRoom.")
      (assertThat (bodyChunks <= maxSourceChunks) "blabber.retrieval.maxChunkBytes is too small for limits.bodyBytes: a body would need more than ${toString maxSourceChunks} chunks.")
      (assertThat (embeddingIdentity.holds embedding) "blabber.retrieval.embedding ${embeddingIdentity.rule}")
      (assertThat (embedding == null || blabber.retrieval.batchSize <= embedding.maxBatch) "blabber.retrieval.batchSize must not exceed retrieval.embedding.maxBatch.")
      (assertThat (!declared || blabber.retrieval.maxChunkBytes + builtins.stringLength embedding.documentPrefix <= embedding.maxInputBytes) "blabber.retrieval.maxChunkBytes with the document prefix must fit retrieval.embedding.maxInputBytes.")
      (assertThat (embedding == null || embedding.maxBatch <= maxEmbeddingBatch) "blabber.retrieval.embedding.maxBatch must be at most ${toString maxEmbeddingBatch}.")
      (assertThat (embedding == null || (embedding.model != "" && embedding.revision != "")) "blabber.retrieval.embedding.model and revision must not be empty.")
      (assertThat (!declared || worstDocumentRequest <= embedding.maxRequestBytes) "blabber.retrieval.embedding.maxRequestBytes must hold the largest document request (batchSize chunks of maxChunkBytes escaped characters after the document prefix).")
      (assertThat (!declared || worstQueryInput <= embedding.maxInputBytes) "blabber.retrieval.embedding.maxInputBytes must hold the largest query (${toString maxQueryUnits} UTF-16 units of three bytes after the query prefix).")
      (assertThat (!declared || worstQueryRequest <= embedding.maxRequestBytes) "blabber.retrieval.embedding.maxRequestBytes must hold the largest query request (every unit escaped).")
      (assertThat (!declared || smallestAnswer <= embedding.maxResponseBytes) "blabber.retrieval.embedding.maxResponseBytes must hold the smallest answer to a full batch.")
      (assertThat (embedding == null || blabberRules.operationUrl.admits embedding.operationUrl) blabberRules.operationUrl.message)
      (assertThat (embedding == null || embedding.manifestUrl == null || blabberRules.manifestUrl.admits embedding.manifestUrl) blabberRules.manifestUrl.message)
      (assertThat (blabberRules.jdbcUrl.admits blabber.database.jdbcUrl) blabberRules.jdbcUrl.message)
      (assertThat (blabberRules.origin.admits cfg.urls.blabber) blabberRules.origin.message)
      (assertThat ((pool.requestConnections == null) == (pool.backgroundConnections == null)) "blabber.database.limits.requestConnections and backgroundConnections must be set together.")
      (assertThat (pool.requestConnections == null || pool.backgroundConnections == null
        || pool.requestConnections + pool.backgroundConnections <= pool.maxConnections - poolHeadroom) "blabber.database.limits.requestConnections + backgroundConnections must be at most maxConnections - ${toString poolHeadroom}.")
      (assertThat (pool.queueTimeoutMs <= maxQueueTimeoutMs) "blabber.database.limits.queueTimeoutMs must be at most ${toString maxQueueTimeoutMs}.")
      (assertThat (!(builtins.elem cfg.ports.blabber otherProxyPorts)) "ports.blabber must differ from the proxy port of every other enabled listener.")
      (assertThat (!(builtins.elem blabber.port otherBackendPorts)) "blabber.port must differ from the backend port of every other enabled service.")
    ];
in
[
  (assertThat (!cfg.manure.enable || cfg.manure.rootBindingMode == "strict" || cfg.manure.migrationReceiptDirectory == null) "Manure migrationReceiptDirectory requires strict rootBindingMode.")
  (assertThat (!cfg.manure.enable || (runtimePath cfg.manure.dataDirectory && (cfg.manure.migrationReceiptDirectory == null || runtimePath cfg.manure.migrationReceiptDirectory))) "Manure payload/control roots must be explicit absolute runtime paths, independent of existing credentials.")
  (assertThat (!cfg.manure.enable || runtimePath cfg.manure.database.passwordFile) "Manure database credentials must be runtime file references.")
  (assertThat (!cfg.haystack.enable || cfg.haystack.database == null || runtimePath cfg.haystack.database.passwordFile) "Haystack database credentials must be runtime file references.")
  (assertThat (!cfg.haystack.enable || embeddingIdentity.holds cfg.haystack.retrieval.embedding) "haystack.retrieval.embedding ${embeddingIdentity.rule}")
  (assertThat (!cfg.manure.enable || embeddingIdentity.holds cfg.manure.embedding) "manure.embedding ${embeddingIdentity.rule}")
  (assertThat pkgs.stdenv.hostPlatform.isLinux "user servers require Linux.")
  (assertThat (runtimePath cfg.stateDirectory) "stateDirectory must be an absolute runtime path outside the Nix store, without whitespace or config metacharacters.")
  (assertThat (runtimePath cfg.crawl4ai.tokenFile) "crawl4ai.tokenFile must be an absolute runtime path outside the Nix store.")
  (assertThat (
    cfg.host.scheme != "https" || (runtimePath cfg.tls.certificateFile && runtimePath cfg.tls.keyFile)
  ) "HTTPS requires absolute runtime tls.certificateFile and tls.keyFile paths.")
  (assertThat (
    !cfg.static.enable || runtimePath cfg.static.root
  ) "static.root must be an absolute runtime path outside the Nix store.")
  (assertThat (
    !cfg.static.enable || cfg.static.publishTokenFile == null || runtimePath cfg.static.publishTokenFile
  ) "static.publishTokenFile must be an absolute runtime path outside the Nix store.")
  (assertThat (
    !cfg.haystack.enable || runtimePath cfg.haystack.agentTokenFile
  ) "haystack.agentTokenFile must be an absolute runtime path outside the Nix store.")
  (assertThat (
    !cfg.manure.enable || runtimePath cfg.manure.agentTokenFile
  ) "manure.agentTokenFile must be an absolute runtime path outside the Nix store.")
]
++
  map
    (
      name:
      assertThat (
        cfg.${name}.listenAddress == "127.0.0.1"
      ) "${name}.listenAddress must remain 127.0.0.1; expose only the reverse proxy."
    )
    [
      "crawl4ai"
      "searxng"
      "haystack"
      "manure"
      "blabber"
    ]
++ lib.optionals cfg.haystack.enable (store.assertions "smind.hm.services.agentic.haystack" cfg.haystack
  ++ store.migrateStoreAssertions "smind.hm.services.agentic.haystack" cfg.haystack
  ++ store.ownKeyAssertions "smind.hm.services.agentic.haystack" cfg.haystack otherStores)
++ map cpuTargetAssertion (lib.filter (name: cfg.${name}.enable) nativeServices)
++ lib.optionals cfg.blabber.enable blabberAssertions
++ lib.concatMap (name:
  if !cfg.${name}.enable then [ ] else
  accounts.assertions "smind.hm.services.agentic.${name}" serviceUsers.${name} ++ [
    (assertThat (!(cfg.${name}.users ? agent) && !(cfg.${name}.users ? operator)) "${name}.users must not replace the reserved agent/operator identities; use ${name}.operator for explicit operator browser credentials.")
    (assertThat (lib.all (user: lib.all (token: runtimePath token.tokenHashFile) (builtins.attrValues user.tokens)) (builtins.attrValues serviceUsers.${name})) "${name} configured token digests must be absolute runtime file references outside the Nix store.")
  ] ++ accounts.accountsAssertions {
    context = "smind.hm.services.agentic.${name}";
    settings = cfg.${name}.accounts;
    users = serviceUsers.${name};
    keyFile = accountsKeyFile name;
    origin = cfg.urls.${name};
  } ++ accounts.signInAssertions {
    context = "smind.hm.services.agentic.${name}";
    settings = cfg.${name}.accounts;
    users = serviceUsers.${name};
    origin = cfg.urls.${name};
  }) [ "haystack" "manure" ]
