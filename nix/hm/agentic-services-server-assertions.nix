{
  cfg,
  lib,
  pkgs,
  serviceUsers,
  accountsKeyFile,
  blabberOrigins,
}:
let
  accounts = import ../lib/service-account-options.nix { inherit lib; };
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
    ++ lib.optional (blabber.retrieval.embedding != null) { name = "retrieval.embedding.credentialFile"; path = blabber.retrieval.embedding.credentialFile; }
    ++ lib.concatLists (lib.mapAttrsToList (id: user:
      lib.optional (user.passwordHashFile != null) { name = "users.${id}.passwordHashFile"; path = user.passwordHashFile; }
      ++ lib.mapAttrsToList (tokenId: token: { name = "users.${id}.tokens.${tokenId}.tokenHashFile"; path = token.tokenHashFile; }) user.tokens
    ) blabber.users);
  # The server's bound: a body of limits.bodyBytes is cut into at most this many chunks, which one source must hold.
  maxSourceChunks = 100000;
  bodyChunks = 2 * (blabber.limits.bodyBytes / (blabber.retrieval.maxChunkBytes + 1)) + 1;
  embedding = blabber.retrieval.embedding;
  blabberAssertions = accounts.assertions "smind.hm.services.agentic.blabber" serviceUsers.blabber
    ++ accounts.accountsAssertions {
      context = "smind.hm.services.agentic.blabber";
      settings = blabber.accounts;
      users = serviceUsers.blabber;
      keyFile = accountsKeyFile "blabber";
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
      (assertThat (embedding == null || blabber.retrieval.batchSize <= embedding.maxBatch) "blabber.retrieval.batchSize must not exceed retrieval.embedding.maxBatch.")
      (assertThat (embedding == null || blabber.retrieval.maxChunkBytes + builtins.stringLength embedding.documentPrefix <= embedding.maxInputBytes) "blabber.retrieval.maxChunkBytes with the document prefix must fit retrieval.embedding.maxInputBytes.")
    ];
in
[
  (assertThat (!cfg.manure.enable || cfg.manure.rootBindingMode == "strict" || cfg.manure.migrationReceiptDirectory == null) "Manure migrationReceiptDirectory requires strict rootBindingMode.")
  (assertThat (!cfg.manure.enable || (runtimePath cfg.manure.dataDirectory && (cfg.manure.migrationReceiptDirectory == null || runtimePath cfg.manure.migrationReceiptDirectory))) "Manure payload/control roots must be explicit absolute runtime paths, independent of existing credentials.")
  (assertThat (!cfg.manure.enable || runtimePath cfg.manure.database.passwordFile) "Manure database credentials must be runtime file references.")
  (assertThat (!cfg.haystack.enable || runtimePath cfg.haystack.database.passwordFile) "Haystack database credentials must be runtime file references.")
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
  }) [ "haystack" "manure" ]
