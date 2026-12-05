# What the two modules that run a vLLM model server through nix/pkg/chronicle/model-runtime.py agree on:
# nix/nixos/chronicle-models.nix (system units, with Chronicle) and nix/hm/embedding-server.nix (user units). Here are
# the options that mean the same in both, the rules their values keep, the generated revision and manifest of a
# server, and what the launcher and vLLM are told. Each module writes the files and the units itself.
{ lib, pkgs }:
let
  inherit (lib) mkOption types;
  profileVersion = "chronicle-vllm-profile-v1";
  loopback = "127.0.0.1";
  # How much longer than the readiness check's own wait a unit may take to start.
  startMarginSeconds = 30;
in
rec {
  helperScript = ../pkg/chronicle/model-runtime.py;
  helper = "${pkgs.python3.withPackages (p: [ p.huggingface-hub ])}/bin/python ${helperScript}";
  # vLLM imports its middleware by module name from a directory: the one module, alone in a directory of its own.
  manifestMiddleware = builtins.path { name = "chronicle-embedding-manifest"; path = ../pkg/chronicle; filter = path: _: baseNameOf path == "embedding_manifest.py"; };

  options = {
    repository = mkOption { type = types.str; description = "Hugging Face owner/repository, without URL or credentials."; };
    revision = mkOption { type = types.str; description = "Immutable, reviewed full 40-character model repository commit SHA; never a branch/tag."; };
    files = mkOption { type = types.attrsOf types.str; description = "Complete serving file manifest: repository-relative path to lowercase SHA256. Include config, tokenizer, all weight shards/indexes and (only after review) required Python files. No unlisted files are downloaded; offline vLLM fails if the manifest is incomplete."; };
    hfTokenFile = mkOption { type = types.nullOr types.path; default = null; description = "Optional runtime Hugging Face read token, loaded only by the download unit."; };
    dtype = mkOption { type = types.enum [ "auto" "bfloat16" "float16" "float32" ]; default = "bfloat16"; };
    enforceEager = mkOption { type = types.bool; default = false; description = "Disable CUDA graph capture when required by the model or memory budget."; };
    gpuMemoryUtilization = mkOption { type = types.float; default = 0.8; };
    maxModelLength = mkOption { type = types.ints.positive; description = "Explicit runtime context limit; size for the model and available device memory."; };
    readinessTimeoutSeconds = mkOption { type = types.ints.positive; default = 600; description = "How long the unit's readiness check waits for the server's health and served name. The requests it makes after them of a server that reports a manifest (the manifest, a probe embedding, the probe's text without dimensions where they are sent, and for another width) are outside this value: each blocking socket operation of such a request waits at most 60 seconds, a request as a whole has no bound of its own, and what bounds the start is the unit's start timeout, this value and 30 seconds."; };
  };
  # `spaceSource`: where the module that declares these options takes the manifest's embedding space from.
  manifestOptions = spaceSource: {
    name = mkOption { type = types.str; description = "The model's name for people, in the manifest the server reports. Everything else of the manifest is derived: the space from ${spaceSource} and the generated revision, the details from the weights, the runtime, dtype and maxModelLength."; };
    nativeDimensions = mkOption { type = types.ints.positive; description = "The width the model computes. Fewer embedding dimensions than these make the server cut every vector to them and normalise it."; };
    matryoshka = mkOption { type = types.listOf types.ints.positive; description = "The widths the model was trained to be cut to, each by keeping the leading components and normalising; empty for a model trained for none. Embedding dimensions other than the native ones must be one of them. The server is told the embedding dimensions as its one width, whatever this list holds; the unit's readiness check asks the started server for the first of these widths that is not the embedding dimensions (without one, for half the embedding dimensions and at least 1, so that a model of one dimension is asked for its own width), and once without dimensions where they are sent with a request. A vector of another width than the embedding dimensions in an answer, no answer and a redirect fail the start; a refusal, a vector of the embedding dimensions and an answer without a vector pass. This is a check by sample: what makes the server refuse other widths is that it is told its one width."; };
    pooling = mkOption { type = types.str; description = "The pooling of the model's vectors as the manifest states it, for example mean. It describes the model; it configures nothing."; };
  };

  outsideStore = path: !(lib.hasPrefix builtins.storeDir (toString path));
  valid = {
    repository = repository: builtins.match "[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+" repository != null;
    revision = revision: builtins.match "[0-9a-f]{40}" revision != null;
    files = files: files ? "config.json" && files ? "tokenizer_config.json" && lib.any (file: builtins.hasAttr file files) [ "tokenizer.json" "tokenizer.model" "spiece.model" "vocab.json" ] && lib.any (name: lib.hasSuffix ".safetensors" name || lib.hasSuffix ".bin" name) (builtins.attrNames files) && lib.all (name: builtins.match "[a-zA-Z0-9_.-]+(/[a-zA-Z0-9_.-]+)*" name != null && lib.all (p: p != "." && p != "..") (lib.splitString "/" name) && name != ".complete.json") (builtins.attrNames files) && lib.all (sha: builtins.match "[0-9a-f]{64}" sha != null) (builtins.attrValues files);
    gpuMemoryUtilization = share: share > 0 && share < 1;
    devices = { devices, tensorParallelSize }: devices != [ ] && lib.all (device: builtins.match "([0-9]+|GPU-[a-zA-Z0-9-]+)" device != null) devices && builtins.length devices == builtins.length (lib.unique devices) && tensorParallelSize <= builtins.length devices;
    servedModelName = name: name != "" && !(lib.hasInfix "\n" name);
    # `details`: the values of manifestOptions.
    dimensions = dimensions: details: dimensions == details.nativeDimensions || builtins.elem dimensions details.matryoshka;
  };

  runners = { annotation = "generate"; embedding = "pooling"; };
  weights = model: { inherit (model) repository revision files; };
  # The members of an embedding space that a configuration states; `source` holds them among others.
  space = source: { inherit (source) dimensions sendDimensions queryPrefix documentPrefix; };
  # Everything that decides what a server answers; the generated revision holds its digest, so that a change of any
  # member is another revision.
  profileIdentity = { weights, runtime, dtype, enforceEager, maxModelLength, trustRemoteCode, tensorParallelSize, runner, defaultChatTemplateKwargs, embeddingProfile }@members: { version = profileVersion; } // members;
  generatedRevision = identity: "${identity.weights.revision}:${profileVersion}:${builtins.hashString "sha256" (builtins.toJSON identity)}";

  # embedding-manifest-v1, what the server reports of itself. `space`: as `space` takes it. `details`: the values of
  # manifestOptions. The `weights` of its details are the launcher's identity of the list.
  manifestDocument = { model, revision, space, details, weights, runtime, dtype, maxInputTokens }: {
    format = "embedding-manifest-v1";
    inherit model revision;
    inherit (space) dimensions sendDimensions queryPrefix documentPrefix;
    normalization = "cosine";
    details = {
      inherit (details) name pooling nativeDimensions matryoshka;
      weights = builtins.hashString "sha256" (builtins.toJSON weights);
      inherit runtime dtype maxInputTokens;
    };
  };
  # How the launcher's configuration names the manifest of the file `document`.
  launcherManifest = document: { inherit document; middleware = "${manifestMiddleware}/embedding_manifest.py"; hfOverrides = { }; };

  url = port: "http://${loopback}:${toString port}";
  vllmSettings = { servedModelName, port, dtype, enforceEager, runner, tensorParallelSize, gpuMemoryUtilization, maxModelLength, trustRemoteCode }: {
    served-model-name = servedModelName;
    host = loopback;
    inherit port dtype runner;
    enforce-eager = enforceEager;
    tensor-parallel-size = tensorParallelSize;
    gpu-memory-utilization = gpuMemoryUtilization;
    max-model-len = maxModelLength;
    trust-remote-code = trustRemoteCode;
  };
  # What the launcher's `fetch`, `serve` and `ready` read of its configuration.
  launcherConfiguration = { root, weights, vllmConfig, manifest, executable, hfToken, port, servedModelName, readinessTimeoutSeconds }: {
    inherit root weights vllmConfig manifest executable hfToken;
    url = url port;
    model = servedModelName;
    readyTimeout = readinessTimeoutSeconds;
  };
  startTimeoutSeconds = readinessTimeoutSeconds: readinessTimeoutSeconds + startMarginSeconds;

  fetchEnvironment = root: { HF_HUB_DISABLE_IMPLICIT_TOKEN = "1"; HF_HUB_DISABLE_TELEMETRY = "1"; HF_HOME = "${root}/download-cache"; };
  servingEnvironment = cache: {
    HF_HUB_OFFLINE = "1";
    TRANSFORMERS_OFFLINE = "1";
    HF_HUB_DISABLE_IMPLICIT_TOKEN = "1";
    HF_HUB_DISABLE_TELEMETRY = "1";
    VLLM_NO_USAGE_STATS = "1";
    DO_NOT_TRACK = "1";
    HOME = cache;
    HF_HOME = cache;
    XDG_CACHE_HOME = cache;
  };
  deviceEnvironment = devices: { CUDA_VISIBLE_DEVICES = lib.concatStringsSep "," devices; };
}
