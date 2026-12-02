# Deployment boundaries only. Secrets are runtime paths, never evaluated values.
{ inputs }:
{
  config,
  lib,
  pkgs,
  ...
}:
let
  inherit (lib) mkOption mkEnableOption types;
  cfg = config.smind.hm.services.agentic;
  accounts = import ../lib/service-account-options.nix { inherit lib; };
  indexingPolicy = import ../lib/service-indexing-options.nix { inherit lib; };
  store = import ../lib/service-clickhouse-options.nix { inherit lib; };
  heap = import ../lib/native-heap-options.nix { inherit lib; };
  str =
    default: description:
    mkOption {
      type = types.str;
      inherit default description;
    };
  port =
    default:
    mkOption {
      type = types.port;
      inherit default;
      description = "TCP listener port.";
    };
  runtimePath =
    description:
    mkOption {
      type = types.nullOr types.str;
      default = null;
      inherit description;
    };
  strings =
    description:
    mkOption {
      type = types.listOf types.str;
      default = [ ];
      inherit description;
    };
  package =
    default:
    mkOption {
      type = types.package;
      inherit default;
      description = "Service package.";
    };
  cpuTargets = import ../pkg/services/native-cpu-target.nix { inherit lib; };
  platform = pkgs.stdenv.hostPlatform;
  # The packages of the native services, built for nativeCpuTarget.
  nativePackage =
    service:
    mkOption {
      type = types.package;
      default = pkgs.callPackage ../pkg/${service}/package.nix { squishLib = inputs.squish.lib; cpuTarget = cfg.nativeCpuTarget; };
      defaultText = lib.literalExpression "the packaging's ${service} (nix/pkg/${service}/package.nix) with cpuTarget = config.smind.hm.services.agentic.nativeCpuTarget";
      description = "Service package. The default is built for nativeCpuTarget. A package set here must be built for nativeCpuTarget too (an assertion): one of the packaging, which records its target, must record exactly the option's value (for example package.override { cpuTarget = { march = \"compatibility\"; features = [ ]; }; } with that nativeCpuTarget); one that records no target is admitted only while nativeCpuTarget has its default value.";
    };
  bounded =
    min: max: default: description:
    mkOption {
      type = types.ints.between min max;
      inherit default description;
    };
  accountsOption = service: accounts.accountsOptions { serviceName = serviceNames.${service}; host = cfg.host.hostname; } // {
    keyFile = runtimePath "Absolute runtime accounts key file. Null provisions credentials/${service}-accounts.key once (32 random bytes, base64url, mode 0600) and retains it.";
  };
  accountOptions = service: {
    operator = {
      login = str "operator" "Browser login for the preserved operator account. Password defaults to this service's existing operator token; no cross-service password unification is implied.";
      enabled = mkOption { type = types.bool; default = true; description = "Whether the preserved operator account may authenticate."; };
      passwordHashFile = runtimePath "Explicit canonical human operator PBKDF2 hash file. Null derives credentials/${service}-operator.pbkdf2 idempotently from the existing ${service}-operator.token without rotating any token. Use the same explicit runtime hash file in each service when intentionally unifying passwords.";
      admin = mkOption { type = types.bool; default = true; description = "Whether the preserved operator account is an indexing administrator. Imperative account administration also requires accounts.enable."; };
    };
    accounts = accountsOption service;
    users = usersOption "";
  };
  usersOption = idRule: mkOption {
    type = types.attrsOf (types.submodule {
      options = {
        type = mkOption { type = types.enum [ "human" "agent" ]; description = "Identity attribution; only humans may configure browser passwords."; };
        displayName = str "" "Display name (empty uses the account ID).";
        tokens = mkOption {
          type = types.attrsOf (types.submodule {
            options.tokenHashFile = mkOption {
              type = types.str;
              description = "Absolute runtime SHA-256 digest file for this immutable configured API token ID. Never a Nix path value, digest value or Nix-store file.";
            };
          });
          default = { };
          description = "Immutable configured API tokens; password-only humans may leave this empty.";
        };
      } // accounts.browserOptions;
    });
    default = { };
    description = "Additional explicit declarative accounts. agent and operator are reserved for the preserved service credentials. No real-user identity mapping is inferred.${idRule}";
  };
  serviceNames = { haystack = "Haystack"; manure = "Manure"; blabber = "Blabber"; };
  # Blabber's declared ids are the owner part of every chat handle (blabber/README.md, "Configuration").
  blabberIdPattern = "[a-z0-9][a-z0-9._-]{0,31}";
  backend = defaultPort: {
    listenAddress = str "127.0.0.1" "Loopback backend bind address; the proxy owns network exposure.";
    port = port defaultPort;
  };
in
{
  options.smind.hm.services.agentic = {
    enable = mkEnableOption "private Home Manager user services and reverse proxy";
    stateDirectory = str "${config.home.homeDirectory}/.local/state/agentic-services" ''
      Absolute persistent state directory. Existing deployments must explicitly
      retain their deployed path; moving it creates new operator credentials.
      The path must be suitable for nginx configuration (no whitespace).
    '';
    unitPrefix = mkOption {
      type = types.strMatching "[A-Za-z0-9_-]+";
      default = "agentic";
      description = "Stable unit-name prefix. For example ivm retains ivm-services-setup, ivm-crawl4ai and ivm-services-proxy.";
    };
    nativeCpuTarget = mkOption {
      type = types.submodule {
        options = {
          march = mkOption {
            type = types.enum (cpuTargets.machinesFor platform);
            description = "The machine type, a value of `native-image -march` (never native, which follows the building machine's CPU).";
          };
          features = mkOption {
            type = types.listOf (types.enum (cpuTargets.featuresFor platform));
            default = [ ];
            description = "CPU features added to the machine type's (`-H:CPUFeatures`), by the toolchain's names. Empty when the target is set without them.";
          };
        };
      };
      default = cpuTargets.defaultFor platform;
      defaultText = lib.literalExpression ''{ march = "x86-64-v3"; features = [ "SHA" ]; } # on x86-64; { march = "compatibility"; features = [ ]; } on AArch64'';
      example = lib.literalExpression ''{ march = "compatibility"; features = [ ]; }'';
      description = ''
        The CPU target of the native executables of Haystack, Manure and Blabber that this module builds (the default
        of their package options; Chronicle's executable is built for the oldest baseline and is not affected), as in
        nix/pkg/services/native-cpu-target.nix. The default on x86-64 (decision Q242) requires a CPU with x86-64
        level 3 and the SHA extensions (/proc/cpuinfo flags avx2, bmi1, bmi2, fma, f16c, abm and sha_ni among others).
        For example, as general knowledge rather than a check, AMD Zen and later and Intel Ice Lake and later
        generally have them, but low-power and older server lines of the same years can lack AVX2 or SHA. On a CPU
        without one of those features every command of the executable (check-config first, in the migrate unit) exits
        at once with status 1, printing to standard error "The current machine does not support all of the following
        CPU features that are required by the image: [...]" (every feature the image requires) and "Please rebuild the
        executable with an appropriate setting of the -march option.". Such a host sets
        { march = "compatibility"; features = [ ]; } (the oldest baseline) or the newest level it has. A package set
        explicitly must be built for this value (see the package options).
      '';
    };
    setupDependencies = strings "External setup/secret-provisioner unit names. Ordered with Wants, never Requires, to avoid stop propagation on secret refresh.";
    host = {
      hostname = mkOption {
        type = types.strMatching "[A-Za-z0-9.-]+";
        default = "localhost";
        description = "Proxy Host allowlist and default public URL hostname.";
      };
      address = mkOption {
        type = types.strMatching "[0-9.]+";
        default = "127.0.0.1";
        description = "Private IPv4 proxy listen address; configure network isolation externally.";
      };
      scheme = mkOption {
        type = types.enum [
          "https"
          "http"
        ];
        default = "https";
        description = "HTTPS requires externally provisioned certificates. Explicit http is an insecure-transport opt-in for a trusted private network only.";
      };
      loopbackAlias = mkOption {
        type = types.bool;
        default = false;
        description = "Also listen on the 127.0.1.1 hostname alias.";
      };
    };
    ports = lib.mapAttrs (_: port) {
      searxng = 8443;
      crawl4ai = 8444;
      haystack = 8445;
      manure = 8446;
      static = 8447;
      blabber = 8448;
    };
    urls = lib.genAttrs [ "searxng" "crawl4ai" "haystack" "manure" "static" "blabber" ] (
      name:
      str "${cfg.host.scheme}://${cfg.host.hostname}:${toString cfg.ports.${name}}" "Externally visible ${name} origin. May differ from the proxy listener when an external edge forwards requests."
    );
    tls = {
      certificateFile = runtimePath "Absolute runtime TLS certificate path owned by an external provisioner.";
      keyFile = runtimePath "Absolute runtime TLS key path owned by an external provisioner.";
    };
    crawl4ai = backend 11235 // {
      package = package (pkgs.callPackage ../pkg/crawl4ai/package.nix { src = inputs.crawl4ai; });
      tokenFile = runtimePath "Absolute runtime crawler API-token file, outside the Nix store.";
      redisPort = port 16379;
    };
    searxng = backend 8888 // {
      package = package pkgs.searxng;
      settings = mkOption {
        type = (pkgs.formats.yaml { }).type;
        default = { };
        description = "Caller-provided SearXNG base settings (use_default_settings defaults to true). Bind, port, secret placeholder, limiter and image_proxy are owned by this module.";
      };
    };
    haystack = backend 47328 // accountOptions "haystack" // {
      enable = mkOption {
        type = types.bool;
        default = true;
        description = "Run native Haystack, backups and its proxy listener; PostgreSQL is an independent provider. Disabling leaves all persistent files untouched. With storage \"clickhouse\" (an independent provider too) no backup is made: the backup unit, its timer and its directory exist only while storage is \"postgresql\".";
      };
      package = nativePackage "haystack";
      agentTokenFile = runtimePath "Absolute runtime 43-character agent token file. Existing token mismatches fail closed without rotation.";
      database = import ../lib/service-database-options.nix { inherit lib; name = "haystack"; optional = true; };
      inherit (store.options) storage clickhouse;
      migrateStore = store.migrateStoreOptions { unit = name: "<unitPrefix>-haystack-${name}.service"; server = "<unitPrefix>-haystack.service"; };
      maxHeapMb = heap.option {
        units = "<unitPrefix>-haystack.service (`serve`), <unitPrefix>-haystack-migrate-store.service (`migrate-store`) and the two units of going back (`revert-store`); <unitPrefix>-haystack-migrate.service runs `check-config` and `migrate` without it, which do not grow with the store";
        sizing = "On ClickHouse the heap follows the corpus (haystack/server/README.md, \"Heap\"): size it for eight searches at once, each four times the bytes of the current items; the migration needs less than a server of the same store. On PostgreSQL the process stayed below 100 MB at 3 000 items.";
      };
      indexing = indexingPolicy.options;
      retrieval = {
        policy = str "operator-approved-metadata-v1" "Explicit metadata projection policy identity.";
        includeMetadata = mkOption { type = types.bool; default = true; };
        approvedFieldPrefixes = strings "Explicit operator-approved JSON field pointer prefixes; empty means no arbitrary fields embedded.";
        maxChunkBytes = mkOption { type = types.ints.positive; default = 8192; };
        embedding = import ../lib/embedding-options.nix { inherit lib; };
        maxConcurrent = mkOption { type = types.ints.positive; default = 2; };
        maxQueued = mkOption { type = types.ints.unsigned; default = 8; };
        batchSize = mkOption { type = types.ints.positive; default = 4; };
      };
      activityProjectId = str "activity" "Default activity project ID.";
      legacyHosts = strings "Additional allowed backend Host names (not additional proxy listeners).";
      legacyOrigins = strings "Additional allowed backend origins.";
      insecureHttpOrigins = strings "Explicit trusted-private-network HTTP origin opt-ins.";
    };
    manure = backend 47329 // accountOptions "manure" // {
      enable = mkOption {
        type = types.bool;
        default = true;
        description = "Run Manure and its proxy listener. Disabling leaves all persistent files untouched.";
      };
      package = nativePackage "manure";
      agentTokenFile = runtimePath "Absolute runtime 43-character agent token file. Existing token mismatches fail closed without rotation.";
      database = import ../lib/service-database-options.nix { inherit lib; name = "manure"; };
      indexing = indexingPolicy.options;
      legacyOrigins = strings "Additional allowed backend API origins.";
      dataDirectory = str "${cfg.stateDirectory}/manure" "Explicit payload root, independently migratable from the existing credentials/state directory. Offline destination payloads typically live at DEST/data.";
      embedding = import ../lib/embedding-options.nix { inherit lib; extraOptions = {
        maxConcurrent = lib.mkOption { type = lib.types.ints.positive; };
        maxQueued = lib.mkOption { type = lib.types.ints.unsigned; };
        batchSize = lib.mkOption { type = lib.types.ints.positive; };
        leaseSeconds = lib.mkOption { type = lib.types.ints.between 3 3600; };
        pollIntervalMs = lib.mkOption { type = lib.types.ints.positive; };
      }; };
      rootBindingMode = mkOption {
        type = types.enum [ "strict" "inode-anchored" "unsafe-off" ];
        default = "strict";
        description = "Persistent physical payload ownership policy. strict requires device and inode; inode-anchored tolerates device drift with matching inode (not volume identity); unsafe-off disables persistent ownership for disposable deployments only. Locks and exact within-process checks remain enabled. Non-strict modes refuse imported/portable roots and migration receipts.";
      };
      migrationReceiptDirectory = mkOption { type = types.nullOr types.str; default = null; description = "Explicit offline migration control/OWNER/COMPLETE/import.sql directory, independently of dataDirectory and existing credentials."; };
      allowInsecureHttp = mkOption {
        type = types.bool;
        default = cfg.host.scheme == "http";
        description = "Explicit private-network HTTP opt-in for Manure, including any legacy origins.";
      };
    };
    # Every member of Blabber's configuration that an operator sets (blabber/README.md, "Configuration"); the module
    # derives the listener, the origin policy and the paths of the files setup provisions. Bounds are the server's.
    blabber = backend 47333 // {
      enable = mkOption {
        type = types.bool;
        default = false;
        description = "Run native Blabber (chat between coding-agent sessions and people), its migrations and its proxy listener. Off by default, unlike Haystack and Manure: it needs a database of its own. Disabling leaves all persistent files untouched.";
      };
      package = nativePackage "blabber";
      webRoot = mkOption {
        type = types.nullOr (types.strMatching "/.*");
        default = "${cfg.blabber.package}/share/blabber/web";
        defaultText = lib.literalExpression ''"''${config.smind.hm.services.agentic.blabber.package}/share/blabber/web"'';
        description = "The dashboard's files, which the server serves at every path outside /api/ (blabber/README.md, \"The web root\"): the packaged dashboard by default, an absolute path of a directory. Null: the server serves no page and the proxy answers 404 outside /api/.";
      };
      operator = {
        login = str "operator" "Browser login of the operator account, a person (type human) without any token.";
        enabled = mkOption { type = types.bool; default = true; description = "Whether the operator account may authenticate."; };
        admin = mkOption { type = types.bool; default = true; description = "Whether the operator is an administrator: on a browser session it may archive rooms, list every room, read others' direct messages where othersDirect allows it, override indexing preferences and, with accounts.enable, administer imperative accounts."; };
        passwordHashFile = runtimePath "Absolute runtime file of the operator's PBKDF2 password hash. Null: setup generates a random password of 64 hexadecimal characters once into credentials/blabber-operator.password, its hash into credentials/blabber-operator.pbkdf2, and keeps both. Never derived from a token.";
      };
      accounts = accountsOption "blabber";
      users = usersOption " Ids match ${blabberIdPattern}: the id, never the login, is the owner part of every chat handle.";
      agentTokenFile = runtimePath "Absolute runtime file of the 43-character token of the service account agent (type agent, no login, belongs to no person). Null: no such account. A changed token file is refused at setup, never rotated.";
      reinstatedIds = mkOption {
        type = types.listOf (types.strMatching blabberIdPattern);
        default = [ ];
        description = "Declared ids that return to the principal they named before, instead of being refused as ids of a removed account (blabber/README.md, \"Accounts\").";
      };
      database = import ../lib/service-database-options.nix {
        inherit lib;
        name = "blabber";
        # A post wakes every waiting pull of its room and each reads once: the queue holds a full room's waiters.
        limits = { maxQueued = 256; runtimeSizing = true; };
      };
      maxConnections = bounded 1 65536 1024 "The listener's connection limit. Every attached agent session holds one connection for its long poll and every open dashboard tab one for its live socket.";
      authReloadMs = bounded 100 60000 1000 "How often the server reads its configuration file again for the auth block.";
      othersDirect = mkOption {
        type = types.bool;
        default = true;
        description = "Rendered as administrators.othersDirect: whether an administrator on a browser session may ask history and search for direct messages between other accounts (owner decision Q209: yes, only on request).";
      };
      indexing = indexingPolicy.options;
      retrieval = {
        maxChunkBytes = bounded 4 262144 8192 "Largest chunk of a message body in the search index; at least limits.bodyBytes makes every message one chunk. A change projects every message again at the next start.";
        embedding = import ../lib/embedding-options.nix { inherit lib; };
        maxConcurrent = bounded 1 32 2 "Requests running at once for each of the endpoint's two clients (queries, documents).";
        maxQueued = bounded 0 1024 8 "Requests waiting for each of the endpoint's two clients.";
        batchSize = bounded 1 1024 4 "Chunks per request of the embedding worker; at most embedding.maxBatch.";
        leaseSeconds = bounded 3 86400 120 "The embedding worker's claim lease.";
        pollIntervalMs = bounded 1 3600000 500 "The embedding worker's wait when idle or after a failure.";
      };
      limits = {
        bodyBytes = bounded 1 1048576 8192 "Largest message body (UTF-8 bytes).";
        recipients = bounded 1 256 16 "Most recipients of a direct message.";
        participantsPerRoom = bounded 2 1024 64 "Most active participants, people and agent sessions alike, of one room.";
        postsPerMinute = bounded 1 6000 20 "Posts per minute of one participant.";
        duplicateWindowMs = bounded 1 3600000 60000 "Window in which one participant may not post the same body again.";
        pullMaxWaitMs = bounded 0 50000 25000 "Longest wait of a pull; below the listener's 60 s idle timeout.";
        pullMaxLimit = bounded 1 1000 50 "Most messages of one pull.";
        historyMaxLimit = bounded 1 1000 100 "Most messages of one history page.";
      };
      live = {
        socketsPerAccount = bounded 1 1024 32 "Live sockets open at once for one account; at least socketsPerSession.";
        socketsPerSession = bounded 1 1024 8 "Live sockets open at once for one browser session.";
        frameBytes = bounded 256 65536 1024 "Largest text frame from the browser.";
        queuedFrames = bounded 1 1024 64 "Control frames waiting to be written to one socket.";
        queuedBytes = bounded 1024 16777216 65536 "Bytes of the control frames waiting to be written to one socket.";
      };
      presenceWindowMs = bounded 1000 3600000 60000 "An agent session is online within this time of its attach or last pull.";
      retention = {
        defaultDays = bounded 1 3650 30 "Retention of rooms created from now on.";
        sweepIntervalMs = bounded 1000 86400000 3600000 "Interval of the retention sweep.";
      };
      legacyHosts = strings "Additional allowed backend Host names (not additional proxy listeners).";
      legacyOrigins = strings "Additional allowed backend origins (canonical scheme://host[:port]).";
      insecureHttpOrigins = strings "Explicit trusted-private-network HTTP origin opt-ins; each must be an allowed origin.";
    };
    static = {
      enable = mkOption {
        type = types.bool;
        default = true;
        description = "Trusted-private-network static reads and authenticated WebDAV publishing.";
      };
      root = str "${cfg.stateDirectory}/www" "Absolute static publishing directory; disabling never removes its contents.";
      publishTokenFile = runtimePath "Optional absolute runtime token file for the publish basic-auth identity. Absent credentials fail writes closed.";
      authRealm = mkOption {
        type = types.strMatching "[A-Za-z0-9 _-]+";
        default = "publish";
        description = "Static publishing basic-auth realm.";
      };
      listingPath = mkOption {
        type = types.strMatching "/[A-Za-z0-9_./-]+/";
        default = "/.list/";
        description = "Read-only JSON directory listing location.";
      };
      maxBodySize = mkOption {
        type = types.strMatching "[0-9]+[kKmMgG]?";
        default = "1g";
        description = "nginx static publishing request size limit.";
      };
    };
    proxy = {
      extraHttpConfig = mkOption {
        type = types.lines;
        default = "";
        description = "Trusted caller-supplied nginx http-context configuration (for example rate-limit zones).";
      };
      extraServerConfig = mkOption {
        type = types.lines;
        default = "";
        description = "Trusted caller-supplied complete nginx server blocks, for example an independently configured Chronicle backend.";
      };
    };
  };
}
