# programs.pi.search.embedding of nix/hm/pi.nix, evaluated: the file it writes for each way of stating an identity,
# no file without it, and what it refuses. The output holds one directory for each configuration that is accepted
# here: the settings file as Home Manager writes it and beside it the members as they are set here. The check of the
# engine package (ponygirls-pi-search) reads every one of them with the engine's reader, so that what this module
# accepts, up to its bounds, is what the engine accepts.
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
  writtenBy = config: config.home.file.${settingsFile config}.text;
  written = set: writtenBy (evaluate set);
  expected = members: builtins.toJSON { version = 1; embedding = members; };
  bytes = builtins.stringLength;
  repeated = count: text: lib.concatStrings (lib.replicate count text);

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

  # The bounds up to which the module accepts a configuration, as the module's messages state them. The cases below
  # stand on each bound and one step beyond it.
  maxBatch = 1024;
  maxWholeNumber = 9007199254740991;
  maxDeadlineMs = 3600000;
  maxDimensions = 4000;
  maxNameBytes = 512;
  maxPrefixBytes = 1024;
  maxManifestBytes = 16384;
  maxSettingsBytes = 65536;

  # A reported configuration whose file has exactly `size` bytes: the operation's URL is filled up.
  reportedOfBytes = size:
    let
      membersWith = padding: reported.members // {
        operationUrl = "HTTPS://[2001:db8::1]:65535/v1/embeddings?padding=${padding}";
        manifestUrl = "https://[2001:DB8::1]:65535/manifest";
        deadlineMs = maxDeadlineMs;
        inherit maxBatch;
        maxInputBytes = maxWholeNumber;
        maxRequestBytes = maxWholeNumber;
        maxResponseBytes = maxWholeNumber;
      };
    in membersWith (repeated (size - bytes (expected (membersWith ""))) "a");
  # A character that a JSON text writes in six bytes.
  control = builtins.fromJSON ''"\u0001"'';
  manifestBytes = members: bytes (builtins.toJSON {
    format = "embedding-manifest-v1";
    inherit (members) model revision dimensions sendDimensions queryPrefix documentPrefix normalization;
  });
  # A declared configuration whose manifest document has exactly `size` bytes, with a model, a revision and a query
  # prefix of the most bytes: the document prefix is filled up.
  declaredOfManifestBytes = size:
    let
      membersWith = documentPrefix: declared.members // {
        model = repeated maxNameBytes control;
        revision = repeated maxNameBytes control;
        dimensions = maxDimensions;
        sendDimensions = true;
        queryPrefix = repeated maxPrefixBytes control;
        inherit documentPrefix;
      };
      missing = size - manifestBytes (membersWith "");
    in membersWith (repeated (missing / 6) control + repeated (lib.mod missing 6) "a");
  # URLs of every shape the module takes. Each is an operation's URL of a reported configuration whose manifest is at
  # the same scheme, host and port.
  urlShapes = map ({ origin, rest }: reported.members // { operationUrl = "${origin}${rest}"; manifestUrl = "${origin}/manifest"; }) [
    { origin = "HTTP://LOCALHOST:8080"; rest = "/v1/embeddings"; }
    { origin = "https://my_host.internal-1"; rest = "/v1/embeddings?key=a%20b&quoted=\"x\"&at=@"; }
    { origin = "http://10.0.0.255:1"; rest = "/"; }
    { origin = "http://0.0.0.0"; rest = ""; }
    { origin = "http://[::]"; rest = "/embeddings"; }
    { origin = "http://[1:2:3:4:5:6:7:8]:080"; rest = "/embeddings"; }
    { origin = "http://[1:2:3:4:5:6:7::]"; rest = "/embeddings"; }
    { origin = "http://[::ffff:1]:65535"; rest = "/embeddings"; }
    { origin = "http://-a-.b_"; rest = "/é/embeddings"; }
    { origin = "http://a.b.c.d.e"; rest = "/?"; }
    { origin = "http://1.2.3.4.example"; rest = "?x=1"; }
    { origin = "https://embedding.example.net:443"; rest = "/user:key@embeddings"; }
  ];
  mixedCaseOrigin = reported.members // { operationUrl = "HTTP://Embedding.Example.NET:8080/v1/embeddings"; manifestUrl = "http://embedding.example.net:8080/manifest"; };

  # Every configuration that is accepted, by the name of its directory in the output.
  accepted = {
    reported = reported.members;
    declared = declared.members;
    reported-largest = reportedOfBytes maxSettingsBytes;
    declared-largest = declaredOfManifestBytes maxManifestBytes;
    mixed-case-origin = mixedCaseOrigin;
  } // lib.listToAttrs (lib.imap1 (index: members: lib.nameValuePair "url-shape-${toString index}" members) urlShapes);

  unset = evaluate null;
  standalone = evaluateStandalone reported.set;
  failedOf = config: map (a: a.message) (lib.filter (a: !a.assertion) config.assertions);
  failed = embedding: failedOf (evaluate embedding);
  subject = "programs.pi.search.embedding";
  refusal = {
    identity = "${subject} states either manifestUrl (the embedding service reports its identity) or all of model, revision, dimensions, sendDimensions, queryPrefix, documentPrefix and normalization (the configuration declares it), never both and never neither.";
    credentialFile = "${subject}.credentialFile must be an absolute runtime file path outside ${builtins.storeDir}, a plain string without empty, . or .. components and without a reference to a store path, never a key.";
    operationUrl = "${subject}.operationUrl must be a full HTTP URL of a shape the search engine takes: http or https, no user information, a host that is a name (no Punycode label), four decimal numbers of an IPv4 address or a bracketed IPv6 address of hexadecimal groups, a port up to 65535 if any, and a path and query without #, backslash, spaces and control characters.";
    manifestUrl = "${subject}.manifestUrl must be a URL of the shape of operationUrl, with the scheme, host and port of operationUrl written as they are there: the operation's credential is sent to it.";
    bounds = "${subject}: maxBatch must be at most 1024, and maxInputBytes, maxRequestBytes and maxResponseBytes at most 9007199254740991, the largest whole number the search engine reads exactly.";
    declared = "${subject}: a declared identity needs a nonempty model and revision of at most 512 bytes each, a queryPrefix and a documentPrefix of at most 1024 bytes each, no character of U+007F to U+009F in any of them, and a manifest document of at most 16384 bytes.";
    size = "${subject}: search-defaults.json would have more than 65536 bytes, which the search engine does not read.";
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
  refusedOperationUrls = [
    "http://user:key@127.0.0.1:47332/v1/embeddings" "http://127.0.0.1:47332/v1/embeddings#fragment" "http:127.0.0.1/v1/embeddings"
    "127.0.0.1:47332/v1/embeddings" "ftp://127.0.0.1/v1/embeddings" "http:///v1/embeddings" "http://256.0.0.1/v1/embeddings"
    "http://1.2.3/v1/embeddings" "http://example.0x10/v1/embeddings" "http://127.0.0.1:65536/v1/embeddings" "http://127.0.0.1:/v1/embeddings"
    "http://[:::]/v1/embeddings" "http://[1:2:3:4:5:6:7:8:9]/v1/embeddings" "http://[1::2::3]/v1/embeddings" "http://[::1/v1/embeddings"
    "http://xn--bcher-kva.example/v1/embeddings" "http://a..b/v1/embeddings" "http://bücher.example/v1/embeddings"
    "http://127.0.0.1/v1/embed dings" "http://127.0.0.1/v1\\embeddings" "http://127.0.0.1/v1/embeddings\n" " http://127.0.0.1/v1/embeddings"
  ];
  # A manifest that is not at the scheme, host and port of the operation as they are written there, or is no URL.
  refusedManifestUrls = [
    "http://127.0.0.1:47333/manifest" "http://localhost:47332/v1/embeddings/manifest" "https://127.0.0.1:47332/v1/embeddings/manifest"
    "http://127.0.0.1/v1/embeddings/manifest" "/v1/embeddings/manifest" "http://127.0.0.1:47332/v1/embeddings/manifest#it" ""
  ];
  largestDeclared = declaredOfManifestBytes maxManifestBytes;
  file = name: text: { inherit name; path = pkgs.writeText (builtins.baseNameOf name) text; };
in
# What is accepted is written with exactly the members that are set.
assert lib.all (a: a.assertion) (evaluate reported.set).assertions && written reported.set == expected reported.members;
assert lib.all (a: a.assertion) (evaluate declared.set).assertions && written declared.set == expected declared.members;
assert builtins.attrNames reported.members == builtins.attrNames declared.members && builtins.length (builtins.attrNames reported.members) == 15;
assert lib.all (members: failed members == [ ] && written members == expected members) (builtins.attrValues accepted);
assert bytes (expected accepted.reported-largest) == maxSettingsBytes && manifestBytes largestDeclared == maxManifestBytes;
assert bytes largestDeclared.documentPrefix <= maxPrefixBytes;
# Without the option there is no file.
assert settingsFile unset == "/home/alice/.pi/agent/search-defaults.json";
assert lib.all (a: a.assertion) unset.assertions && !(unset.home.file ? ${settingsFile unset});
assert !(lib.any (lib.hasSuffix "/search-defaults.json") (builtins.attrNames unset.home.file));
# The file and the refusals follow the option alone: with Pi enabled by itself, without the bundle of the module.
assert !standalone.smind.hm.dev.llm.enable && standalone.programs.pi.enable;
assert failedOf standalone == [ ] && writtenBy standalone == expected reported.members;
assert failedOf (evaluateStandalone (reported.set // { credentialFile = inStore; })) == [ refusal.credentialFile ];
assert failedOf (evaluateStandalone bothWays) == [ refusal.identity ];
# The identity is stated in exactly one way.
assert refuses refusal.identity [ bothWays (builtins.removeAttrs reported.set [ "manifestUrl" ]) (builtins.removeAttrs declared.set [ "revision" ]) ];
# The credential file is a path outside the store, in one spelling and without a reference to the store.
assert builtins.hasContext referring && !(lib.hasPrefix builtins.storeDir referring);
assert refuses refusal.credentialFile (map (credentialFile: reported.set // { inherit credentialFile; }) refusedCredentialFiles);
# What the engine's client refuses of a configuration is refused here, one step beyond each bound.
assert refuses refusal.operationUrl (map (operationUrl: declared.set // { inherit operationUrl; }) refusedOperationUrls);
assert refuses refusal.manifestUrl (map (manifestUrl: reported.set // { inherit manifestUrl; }) refusedManifestUrls);
assert refuses refusal.bounds [
  (reported.set // { maxBatch = maxBatch + 1; }) (reported.set // { maxInputBytes = maxWholeNumber + 1; })
  (reported.set // { maxRequestBytes = maxWholeNumber + 1; }) (reported.set // { maxResponseBytes = maxWholeNumber + 1; })
];
assert refuses refusal.declared [
  (declared.set // { model = ""; }) (declared.set // { revision = ""; })
  (declared.set // { model = repeated (maxNameBytes + 1) "m"; }) (declared.set // { revision = repeated (maxNameBytes + 1) "r"; })
  (declared.set // { queryPrefix = repeated (maxPrefixBytes + 1) "q"; }) (declared.set // { documentPrefix = repeated (maxPrefixBytes + 1) "d"; })
  (declared.set // { model = "model${builtins.fromJSON ''"\u007f"''}"; }) (declared.set // { documentPrefix = "text${builtins.fromJSON ''"\u0085"''}: "; })
  (largestDeclared // { documentPrefix = largestDeclared.documentPrefix + "a"; })
];
# A file that the engine would not read for its size is not written.
assert refuses refusal.size [ (reportedOfBytes (maxSettingsBytes + 1)) ];
pkgs.linkFarm "pi-search-hm-eval" (lib.concatLists (lib.mapAttrsToList (name: members: [
  (file "${name}/search-defaults.json" (written members))
  (file "${name}/members.json" (builtins.toJSON members))
]) accepted))
