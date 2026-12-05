{ config, lib, pkgs, ... }:
let
  cfg = config.smind.services.chronicle;
  roles = [ "annotation" "embedding" ];
  defaultImage = "docker.io/vllm/vllm-openai@sha256:082ca6f035279109041ffd3fe0695cb568b29bc580b35c4f297a66a08b216c1b";
  enabled = lib.filter (role: cfg.models.${role}.enable) roles;
  outsideStore = path: !(lib.hasPrefix builtins.storeDir (toString path));
  python = pkgs.python3.withPackages (p: [ p.huggingface-hub ]);
  helperScript = ../pkg/chronicle/model-runtime.py;
  helper = "${python}/bin/python ${helperScript}";
  # vLLM imports its middleware by module name from a directory: the one module, alone in a directory of its own.
  manifestMiddleware = builtins.path { name = "chronicle-embedding-manifest"; path = ../pkg/chronicle; filter = path: _: baseNameOf path == "embedding_manifest.py"; };
  modelOptions = role: {
    enable = lib.mkEnableOption "managed loopback vLLM ${role} endpoint and verified runtime weight download";
    backend = lib.mkOption { type = lib.types.enum [ "container" "native" ]; default = "container"; };
    package = lib.mkOption { type = lib.types.nullOr lib.types.package; default = null; description = "Required for native backend: explicitly supplied CUDA-compatible vLLM 0.29.0. The pinned nixpkgs CUDA vLLM is marked broken, so is not silently selected or unmarked."; };
    image = lib.mkOption { type = lib.types.str; default = defaultImage; description = "Digest-pinned official vllm/vllm-openai 0.29.0 linux/amd64 image. Runtime pull occurs outside the Nix store; never use a moving tag."; };
    repository = lib.mkOption { type = lib.types.str; description = "Hugging Face owner/repository, without URL or credentials."; };
    revision = lib.mkOption { type = lib.types.str; description = "Immutable, reviewed full 40-character model repository commit SHA; never a branch/tag."; };
    files = lib.mkOption { type = lib.types.attrsOf lib.types.str; description = "Complete serving file manifest: repository-relative path to lowercase SHA256. Include config, tokenizer, all weight shards/indexes and (only after review) required Python files. No unlisted files are downloaded; offline vLLM fails if the manifest is incomplete."; };
    servedModelName = lib.mkOption { type = lib.types.str; default = "chronicle-${role}"; };
    port = lib.mkOption { type = lib.types.port; default = if role == "annotation" then 47331 else 47332; };
    apiKeyFile = lib.mkOption { type = lib.types.path; description = "Runtime API key outside the store. Explicitly empty file permits unauthenticated loopback HTTP; loaded by both vLLM and Chronicle."; };
    hfTokenFile = lib.mkOption { type = lib.types.nullOr lib.types.path; default = null; description = "Optional runtime Hugging Face read token, loaded only by the download unit."; };
    cudaVisibleDevices = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ (if role == "annotation" then "0" else "1") ]; description = "Explicit GPU indices or GPU UUIDs. NVIDIA driver provisioning is the host's responsibility. Separate defaults prevent accidental memory contention."; };
    tensorParallelSize = lib.mkOption { type = lib.types.ints.positive; default = 1; };
    dtype = lib.mkOption { type = lib.types.enum [ "auto" "bfloat16" "float16" "float32" ]; default = "bfloat16"; };
    enforceEager = lib.mkOption { type = lib.types.bool; default = false; description = "Disable CUDA graph capture when required by the model or memory budget."; };
    gpuMemoryUtilization = lib.mkOption { type = lib.types.float; default = 0.8; };
    maxModelLength = lib.mkOption { type = lib.types.ints.positive; description = "Explicit runtime context limit; size for the model and available device memory."; };
    trustRemoteCode = lib.mkOption { type = lib.types.bool; default = false; description = "Explicit opt-in to execute reviewed Python code from this pinned model's checksummed manifest. Never downloads code from a moving revision."; };
    readinessTimeoutSeconds = lib.mkOption { type = lib.types.ints.positive; default = 600; description = "How long the unit's readiness check waits for the server's health and served name. The requests it makes after them of a server that reports a manifest (the manifest, a probe embedding, the probe's text without dimensions where they are sent, and for another width) are outside this value: each blocking socket operation of such a request waits at most 60 seconds, a request as a whole has no bound of its own, and what bounds the start is the unit's start timeout, this value and 30 seconds."; };
  } // lib.optionalAttrs (role == "embedding") {
    manifest = {
      name = lib.mkOption { type = lib.types.str; description = "The model's name for people, in the manifest the server reports. Everything of the manifest but this block's options is derived: the space from the Chronicle embedding profile and the generated revision, the details from the weights, dtype and maxModelLength."; };
      nativeDimensions = lib.mkOption { type = lib.types.ints.positive; description = "The width the model computes. Fewer embedding dimensions than these make the server cut every vector to them and normalise it."; };
      matryoshka = lib.mkOption { type = lib.types.listOf lib.types.ints.positive; description = "The widths the model was trained to be cut to, each by keeping the leading components and normalising; empty for a model trained for none. Embedding dimensions other than the native ones must be one of them. The server is told the embedding dimensions as its one width, whatever this list holds; the unit's readiness check asks the started server for the first of these widths that is not the embedding dimensions (without one, for half the embedding dimensions and at least 1, so that a model of one dimension is asked for its own width), and once without dimensions where they are sent with a request. A vector of another width than the embedding dimensions in an answer, no answer and a redirect fail the start; a refusal, a vector of the embedding dimensions and an answer without a vector pass. This is a check by sample: what makes the server refuse other widths is that it is told its one width."; };
      pooling = lib.mkOption { type = lib.types.str; description = "The pooling of the model's vectors as the manifest states it, for example mean. It describes the model; it configures nothing."; };
      runtime = lib.mkOption { type = lib.types.str; description = "The runtime as the manifest states it for people, for example vLLM 0.34.0. It describes the server; it configures nothing."; };
    };
  };
  definitions = role:
    let
      model = cfg.models.${role};
      unit = "chronicle-model-${role}";
      root = "/var/lib/${unit}";
      weights = { inherit (model) repository revision files; };
      # What the generated revision is a hash of, under a label that names its content. The annotation role's holds
      # its runtime: the image's reference, or the native package's store path. The embedding role's holds none and
      # has a label of its own: its revision names an embedding space, by the weights and what changes the vectors
      # by design, and a changed image or package of the embedding runtime leaves that name as it is. The unchanged
      # name does not show that the changed runtime's vectors fit an index the earlier one built: the comparison of
      # the two runtimes (chronicle/scripts/compare-embedding-runtimes.py) is run for that.
      profileLabel = if role == "embedding" then "chronicle-embedding-profile-v2" else "chronicle-vllm-profile-v1";
      profileIdentity = {
        version = profileLabel;
        inherit weights;
        inherit (model) dtype enforceEager maxModelLength trustRemoteCode tensorParallelSize;
        runner = if role == "annotation" then "generate" else "pooling";
        defaultChatTemplateKwargs = lib.optionalAttrs (role == "annotation") { enable_thinking = false; };
        embeddingProfile = if role == "embedding" then { inherit (cfg.embedding) dimensions sendDimensions queryPrefix documentPrefix; } else null;
      } // lib.optionalAttrs (role == "annotation") { runtime = if model.backend == "container" then model.image else toString model.package; };
      managedEndpoint = "http://127.0.0.1:${toString model.port}/v1/${if role == "annotation" then "chat/completions" else "embeddings"}";
      managedRevision = "${model.revision}:${profileLabel}:${builtins.hashString "sha256" (builtins.toJSON profileIdentity)}";
      # embedding-manifest-v1, what the server reports of itself. `weights` is the launcher's identity of the list.
      manifestDocument = pkgs.writeText "${unit}-manifest.json" (builtins.toJSON {
        format = "embedding-manifest-v1";
        model = model.servedModelName;
        revision = managedRevision;
        inherit (cfg.embedding) dimensions sendDimensions queryPrefix documentPrefix;
        normalization = "cosine";
        details = {
          inherit (model.manifest) name pooling runtime nativeDimensions matryoshka;
          weights = builtins.hashString "sha256" (builtins.toJSON weights);
          inherit (model) dtype;
          maxInputTokens = model.maxModelLength;
        };
      });
      manifest = if role == "embedding" then { document = "${manifestDocument}"; middleware = "${manifestMiddleware}/embedding_manifest.py"; hfOverrides = { }; } else null;
      container = model.backend == "container";
      cache = "/var/cache/${unit}";
      runtime = "/run/${unit}";
      environment = {
        HF_HUB_OFFLINE = "1";
        TRANSFORMERS_OFFLINE = "1";
        HF_HUB_DISABLE_IMPLICIT_TOKEN = "1";
        HF_HUB_DISABLE_TELEMETRY = "1";
        VLLM_NO_USAGE_STATS = "1";
        DO_NOT_TRACK = "1";
        HOME = cache;
        HF_HOME = cache;
        XDG_CACHE_HOME = cache;
      } // lib.optionalAttrs (!container) { CUDA_VISIBLE_DEVICES = lib.concatStringsSep "," model.cudaVisibleDevices; };
      vllmConfig = pkgs.writeText "${unit}-vllm.yaml" (builtins.toJSON ({
        served-model-name = model.servedModelName;
        host = "127.0.0.1";
        inherit (model) port dtype;
        enforce-eager = model.enforceEager;
        runner = if role == "annotation" then "generate" else "pooling";
        tensor-parallel-size = model.tensorParallelSize;
        gpu-memory-utilization = model.gpuMemoryUtilization;
        max-model-len = model.maxModelLength;
        trust-remote-code = model.trustRemoteCode;
      } // lib.optionalAttrs (role == "annotation") { default-chat-template-kwargs = { enable_thinking = false; }; }));
      runtimeConfig = pkgs.writeText "${unit}-runtime.json" (builtins.toJSON {
        inherit root weights vllmConfig unit cache runtime environment manifest;
        helper = "${helperScript}";
        executable = if container then "vllm" else "${model.package}/bin/vllm";
        image = if container then model.image else null;
        devices = model.cudaVisibleDevices;
        podman = "${pkgs.podman}/bin/podman";
        hfToken = model.hfTokenFile != null;
        url = "http://127.0.0.1:${toString model.port}";
        model = model.servedModelName;
        readyTimeout = model.readinessTimeoutSeconds;
      });
      common = {
        User = unit;
        Group = unit;
        StateDirectory = unit;
        StateDirectoryMode = "0700";
        UMask = "0077";
        NoNewPrivileges = true;
        PrivateTmp = true;
        ProtectSystem = "strict";
        ProtectHome = true;
        RestrictSUIDSGID = true;
        CapabilityBoundingSet = "";
      };
    in {
      assertions = [
        { assertion = cfg.${role}.endpoint != managedEndpoint || (cfg.${role}.revision == managedRevision && cfg.${role}.model == model.servedModelName); message = "Chronicle: a managed model endpoint must use its generated semantic revision and served model name; an external endpoint may retain its explicit identity."; }
        { assertion = !container || pkgs.stdenv.hostPlatform.system == "x86_64-linux"; message = "Chronicle: managed official OCI runtime is supported only on x86_64-linux; supply a native CUDA package elsewhere."; }
        { assertion = container || model.package != null; message = "Chronicle: native model backend requires an explicitly supplied CUDA-compatible vLLM package."; }
        { assertion = !container || builtins.match "(docker[.]io/)?vllm/vllm-openai@sha256:[0-9a-f]{64}" model.image != null; message = "Chronicle: managed containers require the official vLLM image pinned by registry digest."; }
        { assertion = !container || (config.hardware.nvidia-container-toolkit.device-name-strategy == "index" && lib.all (device: builtins.match "[0-9]+" device != null) model.cudaVisibleDevices) || (config.hardware.nvidia-container-toolkit.device-name-strategy == "uuid" && lib.all (device: lib.hasPrefix "GPU-" device) model.cudaVisibleDevices); message = "Chronicle: GPU IDs must match the host NVIDIA CDI device-name-strategy (index or uuid)."; }
        { assertion = builtins.match "[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+" model.repository != null; message = "Chronicle: managed ${role} requires an owner/repository identity, not a URL."; }
        { assertion = builtins.match "[0-9a-f]{40}" model.revision != null; message = "Chronicle: managed ${role} requires a full pinned model commit SHA."; }
        { assertion = model.files ? "config.json" && model.files ? "tokenizer_config.json" && lib.any (file: builtins.hasAttr file model.files) [ "tokenizer.json" "tokenizer.model" "spiece.model" "vocab.json" ] && lib.any (name: lib.hasSuffix ".safetensors" name || lib.hasSuffix ".bin" name) (builtins.attrNames model.files) && lib.all (name: builtins.match "[a-zA-Z0-9_.-]+(/[a-zA-Z0-9_.-]+)*" name != null && lib.all (p: p != "." && p != "..") (lib.splitString "/" name) && name != ".complete.json") (builtins.attrNames model.files) && lib.all (sha: builtins.match "[0-9a-f]{64}" sha != null) (builtins.attrValues model.files); message = "Chronicle: managed ${role} requires a complete relative-path SHA256 manifest including model/tokenizer config, tokenizer data and weights."; }
        { assertion = outsideStore model.apiKeyFile && (model.hfTokenFile == null || outsideStore model.hfTokenFile); message = "Chronicle: managed model credentials must be runtime paths outside the Nix store."; }
        { assertion = model.gpuMemoryUtilization > 0 && model.gpuMemoryUtilization < 1; message = "Chronicle: gpuMemoryUtilization must be strictly between zero and one."; }
        { assertion = model.cudaVisibleDevices != [ ] && lib.all (device: builtins.match "([0-9]+|GPU-[a-zA-Z0-9-]+)" device != null) model.cudaVisibleDevices && builtins.length model.cudaVisibleDevices == builtins.length (lib.unique model.cudaVisibleDevices) && model.tensorParallelSize <= builtins.length model.cudaVisibleDevices; message = "Chronicle: specify distinct CUDA devices with at least tensorParallelSize entries."; }
        { assertion = model.servedModelName != "" && !(lib.hasInfix "\n" model.servedModelName); message = "Chronicle: managed model name must be nonempty and single-line."; }
        { assertion = role != "embedding" || cfg.embedding.dimensions == model.manifest.nativeDimensions || builtins.elem cfg.embedding.dimensions model.manifest.matryoshka; message = "Chronicle: the managed embedding model serves its native dimensions or one of its Matryoshka widths; the launcher refuses a manifest of any other."; }
      ];
      hardware.nvidia-container-toolkit.enable = lib.mkIf container true;
      virtualisation.podman.enable = lib.mkIf container true;
      users.groups.${unit} = { };
      users.users.${unit} = { isSystemUser = true; group = unit; extraGroups = [ "video" "render" ]; };
      smind.services.chronicle.${role} = {
        endpoint = lib.mkDefault managedEndpoint;
        model = lib.mkDefault model.servedModelName;
        revision = lib.mkDefault managedRevision;
        credentialFile = lib.mkDefault model.apiKeyFile;
      };
      systemd.services.${unit + "-weights"} = {
        description = "Verified pinned Chronicle ${role} model weights (resumable download)";
        wants = [ "network-online.target" ];
        after = [ "network-online.target" ];
        before = [ "${unit}.service" ];
        environment = { HF_HUB_DISABLE_IMPLICIT_TOKEN = "1"; HF_HUB_DISABLE_TELEMETRY = "1"; HF_HOME = "${root}/download-cache"; };
        restartTriggers = [ runtimeConfig ];
        serviceConfig = common // {
          Type = "oneshot";
          ExecStart = "${helper} fetch ${runtimeConfig}";
          CacheDirectory = lib.mkIf container unit;
          CacheDirectoryMode = lib.mkIf container "0700";
          LoadCredential = lib.optional (model.hfTokenFile != null) "hf-token:${model.hfTokenFile}";
          TimeoutStartSec = "infinity";
          RemainAfterExit = true;
        };
      };
      systemd.services.${unit} = {
        description = "Chronicle ${role} loopback vLLM";
        requires = [ "${unit}-weights.service" ] ++ lib.optional container "nvidia-container-toolkit-cdi-generator.service";
        after = [ "${unit}-weights.service" ] ++ lib.optional container "nvidia-container-toolkit-cdi-generator.service";
        before = [ "chronicle.service" ];
        inherit environment;
        restartTriggers = [ runtimeConfig vllmConfig ];
        serviceConfig = (if container then {
          User = "root";
          Group = "root";
          RuntimeDirectory = unit;
          RuntimeDirectoryMode = "0700";
          UMask = "0077";
        } else common // { ReadOnlyPaths = [ root ]; }) // {
          ExecStart = "${helper} ${if container then "container" else "serve"} ${runtimeConfig}";
          ExecStartPost = "${helper} ready ${runtimeConfig}";
          ExecStop = lib.mkIf container "${pkgs.podman}/bin/podman stop --ignore ${unit}";
          ExecStopPost = lib.mkIf container "${pkgs.podman}/bin/podman rm --force --ignore ${unit}";
          LoadCredential = [ "api-key:${model.apiKeyFile}" ];
          CacheDirectory = lib.mkIf (!container) unit;
          CacheDirectoryMode = lib.mkIf (!container) "0700";
          Restart = "on-failure";
          RestartSec = 10;
          TimeoutStartSec = model.readinessTimeoutSeconds + 30;
          TimeoutStopSec = 60;
        };
      };
    };
in {
  options.smind.services.chronicle.models = lib.genAttrs roles (role: lib.mkOption {
    type = lib.types.submodule { options = modelOptions role; };
    default = { };
    description = "Optional managed ${role} model; disabled has no weights, runtime or GPU side effects. Embedding dimensions/prefixes remain explicit on the Chronicle embedding profile; the managed embedding server reports them in its manifest and is started so that it gives vectors of exactly those dimensions.";
  });
  config = lib.mkIf cfg.enable (lib.mkMerge ([ {
    assertions = [
      { assertion = !(cfg.models.annotation.enable && cfg.models.embedding.enable) || cfg.models.annotation.port != cfg.models.embedding.port; message = "Chronicle: managed annotation and embedding require separate loopback ports."; }
      { assertion = lib.all (role: cfg.models.${role}.port != cfg.port) enabled; message = "Chronicle: model ports must differ from the Chronicle backend port."; }
    ];
    systemd.services.chronicle = lib.mkIf (enabled != [ ]) {
      requires = map (role: "chronicle-model-${role}.service") enabled;
      after = map (role: "chronicle-model-${role}.service") enabled;
    };
  } ] ++ map (role: lib.mkIf cfg.models.${role}.enable (definitions role)) roles));
}
