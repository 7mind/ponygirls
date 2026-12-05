{ config, lib, pkgs, ... }:
let
  cfg = config.smind.services.chronicle;
  roles = [ "annotation" "embedding" ];
  defaultImage = "docker.io/vllm/vllm-openai@sha256:082ca6f035279109041ffd3fe0695cb568b29bc580b35c4f297a66a08b216c1b";
  enabled = lib.filter (role: cfg.models.${role}.enable) roles;
  # What this module and the user service of nix/hm/embedding-server.nix agree on.
  shared = import ../lib/model-server.nix { inherit lib pkgs; };
  inherit (shared) outsideStore helperScript helper;
  modelOptions = role: {
    enable = lib.mkEnableOption "managed loopback vLLM ${role} endpoint and verified runtime weight download";
    backend = lib.mkOption { type = lib.types.enum [ "container" "native" ]; default = "container"; };
    package = lib.mkOption { type = lib.types.nullOr lib.types.package; default = null; description = "Required for native backend: explicitly supplied CUDA-compatible vLLM 0.29.0. The pinned nixpkgs CUDA vLLM is marked broken, so is not silently selected or unmarked."; };
    image = lib.mkOption { type = lib.types.str; default = defaultImage; description = "Digest-pinned official vllm/vllm-openai 0.29.0 linux/amd64 image. Runtime pull occurs outside the Nix store; never use a moving tag."; };
    servedModelName = lib.mkOption { type = lib.types.str; default = "chronicle-${role}"; };
    port = lib.mkOption { type = lib.types.port; default = if role == "annotation" then 47331 else 47332; };
    apiKeyFile = lib.mkOption { type = lib.types.path; description = "Runtime API key outside the store. Explicitly empty file permits unauthenticated loopback HTTP; loaded by both vLLM and Chronicle."; };
    cudaVisibleDevices = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ (if role == "annotation" then "0" else "1") ]; description = "Explicit GPU indices or GPU UUIDs. NVIDIA driver provisioning is the host's responsibility. Separate defaults prevent accidental memory contention."; };
    tensorParallelSize = lib.mkOption { type = lib.types.ints.positive; default = 1; };
    trustRemoteCode = lib.mkOption { type = lib.types.bool; default = false; description = "Explicit opt-in to execute reviewed Python code from this pinned model's checksummed manifest. Never downloads code from a moving revision."; };
  } // shared.options // lib.optionalAttrs (role == "embedding") {
    manifest = shared.manifestOptions "the Chronicle embedding profile";
  };
  definitions = role:
    let
      model = cfg.models.${role};
      unit = "chronicle-model-${role}";
      root = "/var/lib/${unit}";
      weights = shared.weights model;
      # The annotation role's revision holds its runtime; the embedding role's holds none (shared.profileLabels).
      profileIdentity = shared.profileIdentity.${role} ({
        inherit weights;
        inherit (model) dtype enforceEager maxModelLength trustRemoteCode tensorParallelSize;
        runner = shared.runners.${role};
        defaultChatTemplateKwargs = lib.optionalAttrs (role == "annotation") { enable_thinking = false; };
        embeddingProfile = if role == "embedding" then shared.space cfg.embedding else null;
      } // lib.optionalAttrs (role == "annotation") { runtime = if model.backend == "container" then model.image else toString model.package; });
      managedEndpoint = "http://127.0.0.1:${toString model.port}/v1/${if role == "annotation" then "chat/completions" else "embeddings"}";
      managedRevision = shared.generatedRevision profileIdentity;
      manifestDocument = pkgs.writeText "${unit}-manifest.json" (builtins.toJSON (shared.manifestDocument {
        model = model.servedModelName;
        revision = managedRevision;
        space = cfg.embedding;
        details = model.manifest;
        inherit weights;
        inherit (model) dtype;
        maxInputTokens = model.maxModelLength;
      }));
      manifest = if role == "embedding" then shared.launcherManifest "${manifestDocument}" else null;
      container = model.backend == "container";
      cache = "/var/cache/${unit}";
      runtime = "/run/${unit}";
      environment = shared.servingEnvironment cache // lib.optionalAttrs (!container) (shared.deviceEnvironment model.cudaVisibleDevices);
      vllmConfig = pkgs.writeText "${unit}-vllm.yaml" (builtins.toJSON (shared.vllmSettings {
        inherit (model) servedModelName port dtype enforceEager tensorParallelSize gpuMemoryUtilization maxModelLength trustRemoteCode;
        runner = shared.runners.${role};
      } // lib.optionalAttrs (role == "annotation") { default-chat-template-kwargs = { enable_thinking = false; }; }));
      runtimeConfig = pkgs.writeText "${unit}-runtime.json" (builtins.toJSON (shared.launcherConfiguration {
        inherit root weights vllmConfig manifest;
        inherit (model) port servedModelName readinessTimeoutSeconds;
        executable = if container then "vllm" else "${model.package}/bin/vllm";
        hfToken = model.hfTokenFile != null;
      } // {
        inherit unit cache runtime environment;
        helper = "${helperScript}";
        image = if container then model.image else null;
        devices = model.cudaVisibleDevices;
        podman = "${pkgs.podman}/bin/podman";
      }));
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
        { assertion = shared.valid.repository model.repository; message = "Chronicle: managed ${role} requires an owner/repository identity, not a URL."; }
        { assertion = shared.valid.revision model.revision; message = "Chronicle: managed ${role} requires a full pinned model commit SHA."; }
        { assertion = shared.valid.files model.files; message = "Chronicle: managed ${role} requires a complete relative-path SHA256 manifest including model/tokenizer config, tokenizer data and weights."; }
        { assertion = outsideStore model.apiKeyFile && (model.hfTokenFile == null || outsideStore model.hfTokenFile); message = "Chronicle: managed model credentials must be runtime paths outside the Nix store."; }
        { assertion = shared.valid.gpuMemoryUtilization model.gpuMemoryUtilization; message = "Chronicle: gpuMemoryUtilization must be strictly between zero and one."; }
        { assertion = shared.valid.devices { devices = model.cudaVisibleDevices; inherit (model) tensorParallelSize; }; message = "Chronicle: specify distinct CUDA devices with at least tensorParallelSize entries."; }
        { assertion = shared.valid.servedModelName model.servedModelName; message = "Chronicle: managed model name must be nonempty and single-line."; }
        { assertion = role != "embedding" || shared.valid.dimensions cfg.embedding.dimensions model.manifest; message = "Chronicle: the managed embedding model serves its native dimensions or one of its Matryoshka widths; the launcher refuses a manifest of any other."; }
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
        environment = shared.fetchEnvironment root;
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
          TimeoutStartSec = shared.startTimeoutSeconds model.readinessTimeoutSeconds;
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
