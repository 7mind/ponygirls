# The embedding server of nix/nixos/chronicle-models.nix as systemd user units, for a host that is configured by
# Home Manager without root: the weights are fetched once and checked, then served by vLLM on a loopback port with the
# manifest middleware. What the two modules agree on is nix/lib/model-server.nix. The module only runs the server: a
# client in the same configuration takes its address from the read-only options under `client`.
{ config, lib, pkgs, ... }:
let
  cfg = config.smind.hm.services.embeddingServer;
  shared = import ../lib/model-server.nix { inherit lib pkgs; };
  unit = "embedding-server";
  weightsUnit = "${unit}-weights";
  root = "${config.xdg.stateHome}/${unit}";
  cache = "${config.xdg.cacheHome}/${unit}";
  # The paths the manifest middleware of nix/pkg/chronicle/embedding_manifest.py answers on (EMBEDDINGS_PATH and
  # MANIFEST_PATH there).
  embeddingsPath = "/v1/embeddings";
  manifestPath = "/v1/embeddings/manifest";
  # The variable by which the wrapper of nix/pkg/chronicle/embedding-runtime.nix is told where the driver is.
  driverVariable = "CHRONICLE_NVIDIA_DRIVER_LIB";
  # The names under which the launcher reads its credentials.
  apiKeyCredential = "api-key";
  hfTokenCredential = "hf-token";
  # Options of the NixOS module that this one does not offer, at their defaults there.
  trustRemoteCode = false;
  tensorParallelSize = 1;
  runner = shared.runners.embedding;
  runtime = toString cfg.package;
  # The packaged runtime declares its wrapper as its main program. A package that declares none is started as the
  # NixOS module starts one.
  executable = "${cfg.package}/bin/${cfg.package.meta.mainProgram or "vllm"}";
  # A path in its one spelling (absolute, without an empty, `.` or `..` component, any of which lets a path into the
  # store begin otherwise than the store does) and outside the store.
  runtimePath = path: builtins.match "(/[^/]+)+" (toString path) != null && lib.all (part: part != "." && part != "..") (lib.splitString "/" (toString path)) && shared.outsideStore path;
  weights = shared.weights cfg;
  space = shared.space cfg.identity;
  revision = shared.generatedRevision (shared.profileIdentity {
    inherit weights runtime runner trustRemoteCode tensorParallelSize;
    inherit (cfg) dtype enforceEager maxModelLength;
    defaultChatTemplateKwargs = { };
    embeddingProfile = space;
  });
  manifestDocument = pkgs.writeText "${unit}-manifest.json" (builtins.toJSON (shared.manifestDocument {
    model = cfg.servedModelName;
    inherit revision space weights runtime;
    details = cfg.manifest;
    inherit (cfg) dtype;
    maxInputTokens = cfg.maxModelLength;
  }));
  vllmConfig = pkgs.writeText "${unit}-vllm.yaml" (builtins.toJSON (shared.vllmSettings {
    inherit (cfg) servedModelName port dtype enforceEager gpuMemoryUtilization maxModelLength;
    inherit runner trustRemoteCode tensorParallelSize;
  }));
  launcherConfig = pkgs.writeText "${unit}-runtime.json" (builtins.toJSON (shared.launcherConfiguration {
    inherit root weights vllmConfig;
    inherit (cfg) port servedModelName readinessTimeoutSeconds;
    manifest = shared.launcherManifest "${manifestDocument}";
    inherit executable;
    hfToken = cfg.hfTokenFile != null;
  }));
  # A text as a unit file's line means it: the sign of systemd's specifiers doubled.
  literal = lib.replaceStrings [ "%" ] [ "%%" ];
  # One word of a unit file's line, whatever the text holds: quoted and literal.
  word = text: literal (builtins.toJSON text);
  # A credential the launcher reads under `name`, loaded from the file of exactly this path.
  credential = name: path: "${name}:${literal (toString path)}";
  # A word of a command line, where systemd also expands `$`.
  argument = text: lib.replaceStrings [ "$" ] [ "$$" ] (word text);
  environmentLines = lib.mapAttrsToList (name: value: word "${name}=${value}");
  restartDelaySeconds = 10;
  stopTimeoutSeconds = 60;
  startTimeoutSeconds = shared.startTimeoutSeconds cfg.readinessTimeoutSeconds;
  # How much longer than the serving unit's own stop and start an activation of Home Manager waits for its units.
  switchMarginSeconds = 30;
  millisecondsPerSecond = 1000;
  hardening = { UMask = "0077"; NoNewPrivileges = true; };
in
{
  options.smind.hm.services.embeddingServer = {
    enable = lib.mkEnableOption "a user-owned loopback vLLM embedding server that reports its manifest, with a verified download of its weights at run time";
    package = lib.mkOption {
      type = lib.types.package;
      default = pkgs.callPackage ../pkg/chronicle/embedding-runtime.nix { };
      defaultText = lib.literalExpression "pkgs.callPackage ../pkg/chronicle/embedding-runtime.nix { }";
      description = "The CUDA-compatible vLLM runtime. This option differs from its NixOS counterpart on purpose: the NixOS module starts bin/vllm of a supplied package, and this module starts the package's main program (meta.mainProgram), and bin/vllm when the package declares none. The reason is that this repository's own runtime must be started through its wrapper on a host that is not NixOS: the wrapper sets the NVIDIA driver's library path. The default is this repository's packaged runtime, which is unfree, is built for x86_64-linux only and must be told where the NVIDIA driver is (nvidiaDriverLibraryDirectory). The package's store path is part of the generated revision and stated in the manifest.";
    };
    nvidiaDriverLibraryDirectory = lib.mkOption { type = lib.types.nullOr lib.types.str; default = null; example = "/run/opengl-driver/lib"; description = "A directory that holds the host's NVIDIA driver libraries and no system libraries, given to the runtime as ${driverVariable}; the packaged runtime does not start without it. Null for a runtime package that finds the driver by itself. NVIDIA driver provisioning is the host's responsibility."; };
    servedModelName = lib.mkOption { type = lib.types.str; description = "The model name the server answers to; the model of the manifest it reports."; };
    port = lib.mkOption { type = lib.types.port; default = 47332; description = "The port on 127.0.0.1 the server listens on; it listens on no other address."; };
    apiKeyFile = lib.mkOption { type = lib.types.path; description = "Runtime API key outside the store, as an absolute path without empty, . or .. components, loaded by the serving unit as a credential. Explicitly empty file permits unauthenticated loopback HTTP."; };
    cudaVisibleDevices = lib.mkOption { type = lib.types.listOf lib.types.str; description = "Explicit GPU indices or GPU UUIDs the server may use."; };
    identity = {
      dimensions = lib.mkOption { type = lib.types.ints.positive; description = "The dimensions of the vectors the server gives: the model's native dimensions or one of its Matryoshka widths."; };
      sendDimensions = lib.mkOption { type = lib.types.bool; description = "Whether a client sends the OpenAI dimensions request parameter. It is a member of the embedding space the manifest reports."; };
      queryPrefix = lib.mkOption { type = lib.types.str; description = "The model-specific instruction a client puts before a query (explicitly empty if none)."; };
      documentPrefix = lib.mkOption { type = lib.types.str; description = "The model-specific instruction a client puts before a document (explicitly empty if none)."; };
    };
    manifest = shared.manifestOptions "the identity options";
    client = {
      operationUrl = lib.mkOption { type = lib.types.str; readOnly = true; default = "${shared.url cfg.port}${embeddingsPath}"; description = "The address of the server's embedding operation, for a client in the same configuration."; };
      manifestUrl = lib.mkOption { type = lib.types.str; readOnly = true; default = "${shared.url cfg.port}${manifestPath}"; description = "The address where the server publishes its manifest (embedding-manifest-v1), for a client in the same configuration."; };
      credentialFile = lib.mkOption { type = lib.types.str; readOnly = true; default = toString cfg.apiKeyFile; description = "The file whose content a client sends as its key: apiKeyFile."; };
    };
  } // shared.options;
  config = lib.mkIf cfg.enable {
    assertions = [
      { assertion = shared.valid.repository cfg.repository; message = "Embedding server: repository must be an owner/repository identity, not a URL."; }
      { assertion = shared.valid.revision cfg.revision; message = "Embedding server: revision must be a full pinned model commit SHA."; }
      { assertion = shared.valid.files cfg.files; message = "Embedding server: files must be a complete relative-path SHA256 manifest including model/tokenizer config, tokenizer data and weights."; }
      { assertion = runtimePath cfg.apiKeyFile && (cfg.hfTokenFile == null || runtimePath cfg.hfTokenFile); message = "Embedding server: apiKeyFile and hfTokenFile must be runtime paths outside the Nix store, absolute and without empty, . or .. components."; }
      { assertion = shared.valid.gpuMemoryUtilization cfg.gpuMemoryUtilization; message = "Embedding server: gpuMemoryUtilization must be strictly between zero and one."; }
      { assertion = shared.valid.devices { devices = cfg.cudaVisibleDevices; inherit tensorParallelSize; }; message = "Embedding server: cudaVisibleDevices must name CUDA devices, each a GPU index or a GPU UUID, at least one and none twice."; }
      { assertion = shared.valid.servedModelName cfg.servedModelName; message = "Embedding server: servedModelName must be nonempty and single-line."; }
      { assertion = shared.valid.dimensions cfg.identity.dimensions cfg.manifest; message = "Embedding server: identity.dimensions must be the model's native dimensions or one of its Matryoshka widths; the launcher refuses a manifest of any other."; }
    ];
    # Home Manager's sd-switch waits two minutes for the units it starts unless this option says more, and the server
    # takes longer than that to answer: an activation that starts or restarts it would fail while the unit is still
    # coming up. A restart is the unit's stop and its start. A host that sets the option itself wins. The first
    # download of the weights has no bound and is not counted.
    systemd.user.servicesStartTimeoutMs = lib.mkDefault ((stopTimeoutSeconds + startTimeoutSeconds + switchMarginSeconds) * millisecondsPerSecond);
    systemd.user.services = {
      ${weightsUnit} = {
        Unit = { Description = "Verified pinned embedding model weights (resumable download)"; Before = [ "${unit}.service" ]; };
        Service = hardening // {
          Type = "oneshot";
          Environment = environmentLines (shared.fetchEnvironment root);
          ExecStart = "${shared.helper} fetch ${launcherConfig}";
          LoadCredential = lib.optional (cfg.hfTokenFile != null) (credential hfTokenCredential cfg.hfTokenFile);
          TimeoutStartSec = "infinity";
          RemainAfterExit = true;
        };
      };
      ${unit} = {
        Unit = { Description = "Loopback vLLM embedding server"; Requires = [ "${weightsUnit}.service" ]; After = [ "${weightsUnit}.service" ]; };
        Service = hardening // {
          Environment = environmentLines (shared.servingEnvironment cache // shared.deviceEnvironment cfg.cudaVisibleDevices
            // lib.optionalAttrs (cfg.nvidiaDriverLibraryDirectory != null) { ${driverVariable} = cfg.nvidiaDriverLibraryDirectory; });
          ExecStartPre = "${pkgs.coreutils}/bin/mkdir -p ${argument cache}";
          ExecStart = "${shared.helper} serve ${launcherConfig}";
          ExecStartPost = "${shared.helper} ready ${launcherConfig}";
          LoadCredential = [ (credential apiKeyCredential cfg.apiKeyFile) ];
          Restart = "on-failure";
          RestartSec = restartDelaySeconds;
          TimeoutStartSec = startTimeoutSeconds;
          TimeoutStopSec = stopTimeoutSeconds;
        };
        Install.WantedBy = [ "default.target" ];
      };
    };
  };
}
