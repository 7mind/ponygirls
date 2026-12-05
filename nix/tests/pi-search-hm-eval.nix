# programs.pi.search.embedding of nix/hm/pi.nix, evaluated: the file it writes for each way of stating an identity,
# no file without it, and what it refuses. The output holds, for each identity, the settings file as Home Manager
# writes it and beside it the members as they are set here; the check of the engine package (ponygirls-pi-search)
# reads them with the engine's reader.
{ pkgs }:
let
  lib = pkgs.lib;
  evaluate = embedding: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [
      ../hm/pi.nix
      ({ lib, ... }: {
        options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
        options.home.packages = lib.mkOption { type = lib.types.listOf lib.types.package; default = [ ]; };
        options.home.file = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.home.sessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
        options.home.username = lib.mkOption { type = lib.types.str; default = "alice"; };
        options.home.homeDirectory = lib.mkOption { type = lib.types.str; default = "/home/alice"; };
        options.programs.mcp.servers = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = true; };
        options.smind.hm.dev.llm.merged.skills = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.merged.commands = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.merged.memoryText = lib.mkOption { type = lib.types.str; default = ""; };
        options.smind.hm.dev.llm.models.pi.provider = lib.mkOption { type = lib.types.str; default = "fixture"; };
        options.smind.hm.dev.llm.models.pi.model = lib.mkOption { type = lib.types.str; default = "fixture"; };
        options.smind.hm.dev.llm.models.pi.thinkingLevel = lib.mkOption { type = lib.types.str; default = "off"; };
        options.smind.hm.dev.llm.fullscreenTui.enable = lib.mkOption { type = lib.types.bool; default = false; };
        config.programs.pi.search = { inherit embedding; };
      })
    ];
  }).config;
  settingsFile = config: "${config.programs.pi.configDir}/search-defaults.json";
  # What each evaluation sets, and every member of the file it must give: what is set, null for a member of the
  # identity that is not stated, and the default of a bound that is not set.
  reported = {
    set = {
      operationUrl = "http://127.0.0.1:47332/v1/embeddings";
      manifestUrl = "http://127.0.0.1:47332/v1/embeddings/manifest";
      credentialFile = "/run/user/1000/secrets/embedding-api-key";
    };
    members = {
      operationUrl = "http://127.0.0.1:47332/v1/embeddings";
      manifestUrl = "http://127.0.0.1:47332/v1/embeddings/manifest";
      credentialFile = "/run/user/1000/secrets/embedding-api-key";
      model = null;
      revision = null;
      dimensions = null;
      sendDimensions = null;
      queryPrefix = null;
      documentPrefix = null;
      normalization = null;
      deadlineMs = 30000;
      maxBatch = 16;
      maxInputBytes = 16384;
      maxRequestBytes = 1048576;
      maxResponseBytes = 1048576;
    };
  };
  declared = rec {
    set = {
      operationUrl = "https://embedding.example.net/v1/embeddings";
      credentialFile = "/run/secrets/embedding key";
      model = "google/embeddinggemma-2";
      revision = "914f7f89142e33e77833254d9c9b90c3cef7303b:vllm-0.34.0";
      dimensions = 768;
      sendDimensions = false;
      queryPrefix = "task: search result | query: ";
      documentPrefix = "title: \"none\" | text: ";
      normalization = "cosine";
      deadlineMs = 45000;
      maxBatch = 8;
      maxInputBytes = 8192;
      maxRequestBytes = 524288;
      maxResponseBytes = 2097152;
    };
    members = set // { manifestUrl = null; };
  };
  written = case: let config = evaluate case.set; in config.home.file.${settingsFile config}.text;
  expected = case: builtins.toJSON { version = 1; embedding = case.members; };
  unset = evaluate null;
  failed = embedding: map (a: a.message) (lib.filter (a: !a.assertion) (evaluate embedding).assertions);
  identityRefusal = "programs.pi.search.embedding states either manifestUrl (the embedding service reports its identity) or all of model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix and normalization (the configuration declares it), never both and never neither.";
  credentialRefusal = "programs.pi.search.embedding.credentialFile must be an absolute runtime file path outside ${builtins.storeDir}, without empty, . or .. components, never a key.";
  inStore = "${pkgs.writeText "not-a-secret" ""}";
  # Other spellings of that file's path, which do not begin as the store does.
  storeParent = builtins.dirOf builtins.storeDir;
  storeName = builtins.baseNameOf builtins.storeDir;
  aliases = map (between: "${storeParent}${between}${storeName}/${builtins.baseNameOf inStore}") [ "/./" "//" "/${storeName}/../" ];
  refusedCredentialFiles = [ inStore builtins.storeDir "relative/embedding-api-key" "" ] ++ aliases;
  file = name: text: { inherit name; path = pkgs.writeText (builtins.baseNameOf name) text; };
in
assert lib.all (a: a.assertion) (evaluate reported.set).assertions && lib.all (a: a.assertion) (evaluate declared.set).assertions;
assert written reported == expected reported;
assert written declared == expected declared;
assert builtins.attrNames reported.members == builtins.attrNames declared.members && builtins.length (builtins.attrNames reported.members) == 15;
assert settingsFile unset == "/home/alice/.pi/agent/search-defaults.json";
assert lib.all (a: a.assertion) unset.assertions && !(unset.home.file ? ${settingsFile unset});
assert !(lib.any (lib.hasSuffix "/search-defaults.json") (builtins.attrNames unset.home.file));
assert failed (declared.set // { inherit (reported.set) manifestUrl; }) == [ identityRefusal ];
assert failed (builtins.removeAttrs reported.set [ "manifestUrl" ]) == [ identityRefusal ];
assert failed (builtins.removeAttrs declared.set [ "revision" ]) == [ identityRefusal ];
assert lib.all (path: failed (reported.set // { credentialFile = path; }) == [ credentialRefusal ]) refusedCredentialFiles;
pkgs.linkFarm "pi-search-hm-eval" (lib.concatMap (name: let case = { inherit reported declared; }.${name}; in [
  (file "${name}/search-defaults.json" (written case))
  (file "${name}/members.json" (builtins.toJSON case.members))
]) [ "reported" "declared" ])
