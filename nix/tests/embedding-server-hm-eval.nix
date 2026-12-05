# The Home Manager module of the embedding server, evaluated: what user units it adds, what they tell the launcher
# (read by embedding-server-hm-eval.py as the launcher reads it), what it refuses, and that it adds nothing while
# disabled. No server is started and nothing is fetched.
{ pkgs, embeddingServerModule }:
let
  inherit (pkgs) lib;
  home = "/home/alice";
  evaluate = extra: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [
      ./user-services-stub.nix
      { options.xdg.cacheHome = lib.mkOption { type = lib.types.str; default = "${home}/.cache"; }; }
      # Home Manager's option, with its type and its default there.
      { options.systemd.user.servicesStartTimeoutMs = lib.mkOption { type = lib.types.ints.unsigned; default = 0; }; }
      embeddingServerModule
      extra
    ];
  }).config;
  # A supplied package as the NixOS module takes one: bin/vllm, another name and no declared main program.
  runtime = pkgs.runCommandLocal "custom-vllm" { } ''
    mkdir -p "$out/bin"
    printf '#!/bin/sh\nexit 1\n' > "$out/bin/vllm"
    chmod +x "$out/bin/vllm"
  '';
  # A package that declares its main program, as the packaged runtime declares its wrapper.
  declaring = pkgs.writeShellScriptBin "runtime-wrapper" "exit 1";
  sha = character: lib.concatStrings (lib.replicate 64 character);
  # Every value differs from the option's default, where it has one.
  sample = {
    enable = true;
    package = runtime;
    nvidiaDriverLibraryDirectory = "/run/opengl-driver/lib";
    repository = "google/embeddinggemma-2";
    revision = "914f7f89142e33e77833254d9c9b90c3cef7303b";
    files = { "config.json" = sha "a"; "tokenizer_config.json" = sha "b"; "tokenizer.json" = sha "c"; "model.safetensors" = sha "d"; };
    hfTokenFile = "/run/secrets/hf-token";
    servedModelName = "google/embeddinggemma-2";
    port = 48123;
    apiKeyFile = "/run/secrets/embedding-api-key";
    cudaVisibleDevices = [ "2" "GPU-0f1e2d3c" ];
    dtype = "float16";
    enforceEager = true;
    gpuMemoryUtilization = 0.25;
    maxModelLength = 2048;
    identity = { dimensions = 256; sendDimensions = true; queryPrefix = "task: search result | query: "; documentPrefix = "title: none | text: "; };
    manifest = { name = "EmbeddingGemma 2"; nativeDimensions = 768; matryoshka = [ 768 512 256 128 ]; pooling = "mean"; runtime = "vLLM 0.34.0"; };
    readinessTimeoutSeconds = 45;
  };
  startMarginSeconds = 30;
  # What the units must start, stated here and not read from them: the interpreter with the library the download
  # imports, and the launcher.
  interpreter = pkgs.python3.withPackages (p: [ p.huggingface-hub ]);
  launcherScript = ../pkg/chronicle/model-runtime.py;
  launcher = "${interpreter}/bin/python ${launcherScript}";
  # The revision the module must generate for the sample, formed here from the sample's values: the pinned commit,
  # the embedding profile's label, and the digest of what decides the server's vectors by design. The package is no
  # member: another package of the runtime leaves the revision, which the Python part holds for the two packages here.
  profileLabel = "chronicle-embedding-profile-v2";
  generatedRevision = "${sample.revision}:${profileLabel}:${builtins.hashString "sha256" (builtins.toJSON {
    version = profileLabel;
    weights = { inherit (sample) repository revision files; };
    inherit (sample) dtype enforceEager maxModelLength;
    trustRemoteCode = false;
    tensorParallelSize = 1;
    runner = "pooling";
    defaultChatTemplateKwargs = { };
    embeddingProfile = sample.identity;
  })}";
  configured = override: evaluate { smind.hm.services.embeddingServer = lib.recursiveUpdate sample override; };
  enabled = configured { };
  disabled = evaluate { };
  services = enabled.systemd.user.services;
  serving = services.embedding-server;
  weights = services.embedding-server-weights;
  launcherConfigOf = unit: lib.last (lib.splitString " " unit.Service.ExecStart);
  launcherConfig = launcherConfigOf serving;
  # Directories whose names hold what a unit file's line would split at or expand.
  awkward = evaluate {
    xdg.cacheHome = "${home}/Local Cache 100% $x";
    xdg.stateHome = "${home}/Local State";
    smind.hm.services.embeddingServer = sample // { nvidiaDriverLibraryDirectory = "/opt/NVIDIA Driver/lib"; };
  };
  awkwardServing = awkward.systemd.user.services.embedding-server;
  awkwardWeights = awkward.systemd.user.services.embedding-server-weights;
  failed = override: map (a: a.message) (lib.filter (a: !a.assertion) (configured override).assertions);
  # Each assertion of the module with a value that it alone refuses.
  refusals = {
    "Embedding server: repository must be an owner/repository identity, not a URL." = { repository = "https://huggingface.co/google/embeddinggemma-2"; };
    "Embedding server: revision must be a full pinned model commit SHA." = { revision = "main"; };
    "Embedding server: files must be a complete relative-path SHA256 manifest including model/tokenizer config, tokenizer data and weights." = { files."../outside" = sha "e"; };
    "Embedding server: gpuMemoryUtilization must be strictly between zero and one." = { gpuMemoryUtilization = 1.0; };
    "Embedding server: cudaVisibleDevices must name CUDA devices, each a GPU index or a GPU UUID, at least one and none twice." = { cudaVisibleDevices = [ "2" "2" ]; };
    "Embedding server: servedModelName must be nonempty and single-line." = { servedModelName = ""; };
    "Embedding server: identity.dimensions must be the model's native dimensions or one of its Matryoshka widths; the launcher refuses a manifest of any other." = { identity.dimensions = 300; };
  };
  credentialRefusal = "Embedding server: apiKeyFile and hfTokenFile must be runtime paths outside the Nix store, absolute and without empty, . or .. components.";
  inStore = "${pkgs.writeText "not-a-secret" ""}";
  # Other spellings of that file's path, which do not begin as the store does.
  storeParent = builtins.dirOf builtins.storeDir;
  storeName = builtins.baseNameOf builtins.storeDir;
  aliases = map (between: "${storeParent}${between}${storeName}/${builtins.baseNameOf inStore}") [ "/./" "//" "/${storeName}/../" ];
  withoutToken = (configured { hfTokenFile = null; }).systemd.user.services.embedding-server-weights;
  withoutDriver = (configured { nvidiaDriverLibraryDirectory = null; }).systemd.user.services.embedding-server;
  percent = configured { apiKeyFile = "/run/secrets/100%H/api-key"; hfTokenFile = "/run/secrets/100%H/hf-token"; };
  client = enabled.smind.hm.services.embeddingServer.client;
  assigned = evaluate { smind.hm.services.embeddingServer = sample // { client.operationUrl = "http://127.0.0.1:1/v1/embeddings"; }; };
  # What the Python part compares the launcher's files with: the sample's values, and where the module's files and
  # addresses must be.
  expected = pkgs.writeText "embedding-server-sample.json" (builtins.toJSON (builtins.removeAttrs sample [ "enable" "package" ] // {
    executable = "${runtime}/bin/vllm";
    declaredExecutable = "${declaring}/bin/runtime-wrapper";
    inherit generatedRevision;
    stateDirectory = "${home}/.local/state/embedding-server";
    inherit client;
  }));
in
assert disabled.systemd.user.services == { } && disabled.systemd.user.timers == { } && disabled.xdg.configFile == { } && disabled.home.packages == [ ];
assert lib.all (a: a.assertion) enabled.assertions;
assert builtins.attrNames services == [ "embedding-server" "embedding-server-weights" ];
assert enabled.systemd.user.timers == { } && enabled.home.packages == [ ];
# The serving unit: after the weights unit and not without it, the key as a credential, the configured devices.
assert serving.Unit.Requires == [ "embedding-server-weights.service" ] && serving.Unit.After == [ "embedding-server-weights.service" ];
assert serving.Install.WantedBy == [ "default.target" ];
assert serving.Service.ExecStart == "${launcher} serve ${launcherConfig}";
assert serving.Service.ExecStartPost == "${launcher} ready ${launcherConfig}";
assert serving.Service.LoadCredential == [ "api-key:/run/secrets/embedding-api-key" ];
assert builtins.elem ''"CUDA_VISIBLE_DEVICES=2,GPU-0f1e2d3c"'' serving.Service.Environment;
assert builtins.elem ''"CHRONICLE_NVIDIA_DRIVER_LIB=/run/opengl-driver/lib"'' serving.Service.Environment;
assert !(lib.any (lib.hasInfix "CHRONICLE_NVIDIA_DRIVER_LIB=") withoutDriver.Service.Environment);
assert builtins.elem ''"HF_HUB_OFFLINE=1"'' serving.Service.Environment;
assert lib.all (name: builtins.elem ''"${name}=${home}/.cache/embedding-server"'' serving.Service.Environment) [ "HOME" "HF_HOME" "XDG_CACHE_HOME" ];
assert serving.Service.ExecStartPre == ''${pkgs.coreutils}/bin/mkdir -p "${home}/.cache/embedding-server"'';
# A directory with a space, a percent sign and a dollar sign in its name is one word of each line, taken literally.
assert awkwardServing.Service.ExecStartPre == ''${pkgs.coreutils}/bin/mkdir -p "${home}/Local Cache 100%% $$x/embedding-server"'';
assert lib.all (name: builtins.elem ''"${name}=${home}/Local Cache 100%% $x/embedding-server"'' awkwardServing.Service.Environment) [ "HOME" "HF_HOME" "XDG_CACHE_HOME" ];
assert builtins.elem ''"CHRONICLE_NVIDIA_DRIVER_LIB=/opt/NVIDIA Driver/lib"'' awkwardServing.Service.Environment;
assert builtins.elem ''"HF_HOME=${home}/Local State/embedding-server/download-cache"'' awkwardWeights.Service.Environment;
assert serving.Service.TimeoutStartSec == sample.readinessTimeoutSeconds + startMarginSeconds;
assert serving.Service.Restart == "on-failure";
# An activation of Home Manager waits at least as long as the serving unit may take to stop and to start; a host's own
# value is kept, and without the server nothing is said.
assert enabled.systemd.user.servicesStartTimeoutMs >= (serving.Service.TimeoutStopSec + serving.Service.TimeoutStartSec) * 1000;
assert (evaluate { systemd.user.servicesStartTimeoutMs = 5000; smind.hm.services.embeddingServer = sample; }).systemd.user.servicesStartTimeoutMs == 5000;
assert disabled.systemd.user.servicesStartTimeoutMs == 0;
# The weights unit: once, with the token as a credential only when one is configured, into the user's state directory.
assert weights.Service.Type == "oneshot" && weights.Service.RemainAfterExit;
assert weights.Service.ExecStart == "${launcher} fetch ${launcherConfig}";
assert weights.Service.LoadCredential == [ "hf-token:/run/secrets/hf-token" ];
assert withoutToken.Service.LoadCredential == [ ];
# A credential path with a percent sign reaches the unit with the sign doubled, so that systemd reads the path as it is
# written; a client is given the path as configured.
assert percent.systemd.user.services.embedding-server.Service.LoadCredential == [ "api-key:/run/secrets/100%%H/api-key" ];
assert percent.systemd.user.services.embedding-server-weights.Service.LoadCredential == [ "hf-token:/run/secrets/100%%H/hf-token" ];
assert percent.smind.hm.services.embeddingServer.client.credentialFile == "/run/secrets/100%H/api-key";
assert builtins.elem ''"HF_HOME=${home}/.local/state/embedding-server/download-cache"'' weights.Service.Environment;
assert lib.all (unit: unit.Service.UMask == "0077" && unit.Service.NoNewPrivileges && !(unit.Service ? User)) [ serving weights ];
assert !(lib.any (lib.hasInfix "/var/") (serving.Service.Environment ++ weights.Service.Environment));
# What a client in the same configuration reads, and may not set.
assert client.credentialFile == "/run/secrets/embedding-api-key";
assert !(builtins.tryEval assigned.smind.hm.services.embeddingServer.client.operationUrl).success;
# Each assertion fires for its value and for no other of these.
assert lib.all (message: failed refusals.${message} == [ message ]) (builtins.attrNames refusals);
assert lib.all (path: failed { apiKeyFile = path; } == [ credentialRefusal ] && failed { hfTokenFile = path; } == [ credentialRefusal ]) ([ inStore ] ++ aliases);
pkgs.runCommandLocal "embedding-server-hm-eval" { } ''
  ${interpreter}/bin/python ${./embedding-server-hm-eval.py} ${launcherScript} ${launcherConfig} ${expected} ${../../shared/retrieval-core/src/test/resources/embedding-manifest-cases.json} ${launcherConfigOf (configured { package = declaring; }).systemd.user.services.embedding-server} -v
  touch "$out"
''
