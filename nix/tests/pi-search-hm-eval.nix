# programs.pi.search.embedding of nix/hm/pi.nix: the file it gives for each way of stating an identity, no file and
# no assertion without it, what an evaluation refuses, and what the build of the file refuses (the engine's own
# reader and client check it there). The output holds, for each identity, the settings file as Home Manager links it
# and beside it the members as they are set here; the check of the engine package (ponygirls-pi-search) reads them
# with the engine's reader.
{ pkgs }:
let
  lib = pkgs.lib;
  evaluateWith = { bundle, pi }: embedding: (lib.evalModules {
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
        options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = bundle; };
        options.smind.hm.dev.llm.merged.skills = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.merged.commands = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
        options.smind.hm.dev.llm.merged.memoryText = lib.mkOption { type = lib.types.str; default = ""; };
        options.smind.hm.dev.llm.models.pi.provider = lib.mkOption { type = lib.types.str; default = "fixture"; };
        options.smind.hm.dev.llm.models.pi.model = lib.mkOption { type = lib.types.str; default = "fixture"; };
        options.smind.hm.dev.llm.models.pi.thinkingLevel = lib.mkOption { type = lib.types.str; default = "off"; };
        options.smind.hm.dev.llm.fullscreenTui.enable = lib.mkOption { type = lib.types.bool; default = false; };
        config.programs.pi = { search = { inherit embedding; }; } // lib.optionalAttrs pi { enable = true; };
      })
    ];
  }).config;
  # The whole bundle of nix/hm/pi.nix enabled; and Pi alone, enabled by its own option without the bundle.
  evaluate = evaluateWith { bundle = true; pi = false; };
  evaluateStandalone = evaluateWith { bundle = false; pi = true; };
  settingsFile = config: "${config.programs.pi.configDir}/search-defaults.json";
  # The derivation of the file: its `text` is what was written, and its output is that text once the engine took it.
  fileOf = config: config.home.file.${settingsFile config}.source;
  written = set: fileOf (evaluate set);
  expected = members: builtins.toJSON { version = 1; embedding = members; };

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

  unset = evaluate null;
  standalone = evaluateStandalone reported.set;
  failedOf = config: map (a: a.message) (lib.filter (a: !a.assertion) config.assertions);
  failed = embedding: failedOf (evaluate embedding);
  subject = "programs.pi.search.embedding";
  ours = message: lib.hasPrefix subject message;
  refusal = {
    identity = "${subject} states either manifestUrl (the embedding service reports its identity) or all of model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix and normalization (the configuration declares it), never both and never neither.";
    credentialFile = "${subject}.credentialFile must be an absolute runtime file path outside ${builtins.storeDir}, a plain string without empty, . or .. components and without a reference to a store path, never a key.";
  };
  # Both ways of stating an identity at once; the manifest is at the operation's origin, so that nothing else is wrong.
  bothWays = declared.set // { manifestUrl = "https://embedding.example.net/manifest"; };
  refuses = message: changed: lib.all (embedding: failed embedding == [ message ]) changed;

  inStore = "${pkgs.writeText "not-a-secret" ""}";
  # Other spellings of that file's path, which do not begin as the store does.
  storeParent = builtins.dirOf builtins.storeDir;
  storeName = builtins.baseNameOf builtins.storeDir;
  aliases = map (between: "${storeParent}${between}${storeName}/${builtins.baseNameOf inStore}") [ "/./" "//" "/${storeName}/../" ];
  # A path outside the store in every character, which carries a reference to a store path: written into the file,
  # it would make that path an input of the file.
  referring = builtins.appendContext "/run/secrets/pi-embedding" (builtins.getContext inStore);
  refusedCredentialFiles = [ inStore builtins.storeDir "relative/embedding-api-key" "" referring ] ++ aliases;
  # Configurations that pass the evaluation and that the engine refuses, each with the engine's reason as the log of
  # the file's build must name it.
  refusedByTheEngine = [
    { set = reported.set // { maxBatch = 1025; }; reason = "the embedding client refuses the configuration (configuration: bounds)"; }
    { set = reported.set // { manifestUrl = "http://127.0.0.1:47333/manifest"; }; reason = "the embedding client refuses the configuration (configuration: manifest-url-origin)"; }
    { set = declared.set // { model = ""; }; reason = "the embedding client refuses the configuration (configuration: space)"; }
  ];
  identities = { inherit reported declared; };
in
# What is accepted is written with exactly the members that are set (the file's output is compared below).
assert failed reported.set == [ ] && (written reported.set).text == expected reported.members;
assert failed declared.set == [ ] && (written declared.set).text == expected declared.members;
assert builtins.attrNames reported.members == builtins.attrNames declared.members && builtins.length (builtins.attrNames reported.members) == 15;
# Without the option there is no file, and the module adds no assertion of its own.
assert settingsFile unset == "/home/alice/.pi/agent/search-defaults.json";
assert lib.all (a: a.assertion) unset.assertions && !(unset.home.file ? ${settingsFile unset});
assert !(lib.any (lib.hasSuffix "/search-defaults.json") (builtins.attrNames unset.home.file));
assert !(lib.any (a: ours a.message) unset.assertions) && builtins.length (lib.filter (a: ours a.message) (evaluate reported.set).assertions) == 2;
# The file and the refusals follow the option alone: with Pi enabled by itself, without the bundle of the module.
assert !standalone.smind.hm.dev.llm.enable && standalone.programs.pi.enable;
assert failedOf standalone == [ ] && (fileOf standalone).text == expected reported.members;
assert failedOf (evaluateStandalone (reported.set // { credentialFile = inStore; })) == [ refusal.credentialFile ];
assert failedOf (evaluateStandalone bothWays) == [ refusal.identity ];
# The identity is stated in exactly one way.
assert refuses refusal.identity [ bothWays (builtins.removeAttrs reported.set [ "manifestUrl" ]) (builtins.removeAttrs declared.set [ "revision" ]) ];
# The credential file is a path outside the store, in one spelling and without a reference to the store.
assert builtins.hasContext referring && !(lib.hasPrefix builtins.storeDir referring);
assert refuses refusal.credentialFile (map (credentialFile: reported.set // { inherit credentialFile; }) refusedCredentialFiles);
# What the engine refuses passes the evaluation: it is the build of the file that fails (below).
assert lib.all (refused: failed refused.set == [ ]) refusedByTheEngine;
pkgs.runCommand "pi-search-hm-eval" { } ''
  ${lib.concatStrings (lib.mapAttrsToList (name: identity: ''
    mkdir -p "$out/${name}"
    cmp ${written identity.set} ${pkgs.writeText "expected-search-defaults.json" (expected identity.members)}
    ln -s ${written identity.set} "$out/${name}/search-defaults.json"
    ln -s ${pkgs.writeText "members.json" (builtins.toJSON identity.members)} "$out/${name}/members.json"
  '') identities)}
  ${lib.concatMapStrings (refused: let failure = pkgs.testers.testBuildFailure (written refused.set); in ''
    test "$(cat ${failure}/testBuildFailure.exit)" -ne 0
    grep -F ${lib.escapeShellArg refused.reason} ${failure}/testBuildFailure.log
  '') refusedByTheEngine}
''
