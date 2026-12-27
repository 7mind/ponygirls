{ inputs }:
{
  config,
  lib,
  pkgs,
  ...
}:
let
  proxyFailure = (import ../lib/haystack-proxy.nix { }).unavailableJson;
  cfg = config.smind.hm.services.agentic;
  host = cfg.host;
  endpoints = {
    inherit (host) hostname address;
    inherit (cfg) ports urls;
  };
  privateHttp = host.scheme == "http";
  stores = cfg;
  # State is an explicit deployment binding: source/module renames must not
  # create a replacement tree or rotate existing operator credentials.
  state = cfg.stateDirectory;
  shellState = lib.escapeShellArg state;
  credentials = "${state}/credentials";
  shellCredentials = lib.escapeShellArg credentials;
  hasPublishToken = cfg.static.enable && cfg.static.publishTokenFile != null;
  crawl4ai = cfg.crawl4ai.package;
  pg = pkgs.postgresql_18;
  json = pkgs.formats.json { };
  accounts = import ../lib/service-account-options.nix { inherit lib; };
  indexingPolicy = import ../lib/service-indexing-options.nix { inherit lib; };
  embeddingIdentity = import ../lib/embedding-identity.nix { inherit lib; };
  # An embedding block as its service reads it: the keys of its kind of identity alone.
  renderEmbedding = embedding: if embedding == null then null else embeddingIdentity.render embedding;
  # Haystack's store: PostgreSQL (`database`) or ClickHouse (`clickhouse`), by `storage`. Each section is rendered when
  # its options are given; the units wait for the selected store's readiness unit, and PostgreSQL's backup exists only
  # while PostgreSQL is selected.
  store = import ../lib/service-clickhouse-options.nix { inherit lib; };
  haystackOnPostgresql = stores.haystack.enable && !(store.selected cfg.haystack);
  haystackReadiness = store.readiness cfg.haystack;
  heap = import ../lib/native-heap-options.nix { inherit lib; };
  # The executable with its heap bound, if one is set, before the command, and what the command takes after the file.
  haystackServer = command: options: lib.concatStringsSep " " ([ "${cfg.haystack.package}/bin/haystack-server" ] ++ heap.arguments cfg.haystack.maxHeapMb ++ [ command "${haystackConfig}" ] ++ options);
  # The migration between the stores and the way back (haystack.migrateStore.enable; store.transfers). Their units
  # and the server never run beside each other, nor two of them: each of the four has a runtime directory of its own,
  # which systemd makes when the unit starts and removes when it has stopped, and each asserts that the others it
  # must not run beside are absent (nix/lib/service-clickhouse-options.nix, "THE INTERLOCK", has the argument;
  # nix/nixos/haystack.nix says why not `Conflicts=`).
  haystackMigration = stores.haystack.enable && cfg.haystack.migrateStore.enable;
  haystackServing = "${cfg.unitPrefix}-haystack-serving";
  haystackMark = suffix: "${cfg.unitPrefix}-haystack-${suffix}";
  haystackMarks = map haystackMark store.transferMarks;
  # The store sections of the other services, where they are enabled: no key of theirs is Haystack's.
  otherStores = {
    manure = if stores.manure.enable then cfg.manure.database.readinessUnit else null;
    blabber = if stores.blabber.enable then cfg.blabber.database.readinessUnit else null;
    chronicle = let service = config.smind.hm.services.chronicle or null;
      in if service == null || !(service.enable or false) then null else service.database.readinessUnit or null;
  };
  # Null keyFile: setup provisions the key once under the credentials directory.
  accountsKeyFile = service: if cfg.${service}.accounts.keyFile == null
    then "${credentials}/${service}-accounts.key"
    else cfg.${service}.accounts.keyFile;
  # All units share one Unix account: a file of provider sign-in is named by its path, as the key file is.
  signInFiles = service: { secretFile = file: file.path; origin = cfg.urls.${service}; };
  accountsFiles = service: { keyFile = accountsKeyFile service; } // signInFiles service;
  provisionAccountsKey = service: stores.${service}.enable && cfg.${service}.accounts.enable && cfg.${service}.accounts.keyFile == null;
  blabber = cfg.blabber;
  # Blabber's operator is a person without a token (design 4.10); agent exists only with an agent token file.
  blabberUsers = {
    operator = {
      type = "human";
      displayName = "";
      inherit (blabber.operator) login enabled admin;
      passwordHashFile = if blabber.operator.passwordHashFile == null
        then "${credentials}/blabber-operator.pbkdf2"
        else blabber.operator.passwordHashFile;
      identities = [ ];
      tokens = { };
    };
  } // lib.optionalAttrs (blabber.agentTokenFile != null) {
    agent = {
      type = "agent";
      displayName = "";
      enabled = true;
      login = null;
      passwordHashFile = null;
      admin = false;
      identities = [ ];
      tokens.default.tokenHashFile = "${credentials}/blabber-agent.sha256";
    };
  } // blabber.users;
  serviceUsers = { blabber = blabberUsers; } // lib.genAttrs [ "haystack" "manure" ] (service: {
    agent = {
      type = "agent";
      displayName = "";
      enabled = true;
      login = null;
      passwordHashFile = null;
      admin = false;
      identities = [ ];
      tokens.default.tokenHashFile = "${credentials}/${service}-agent.sha256";
    };
    operator = {
      type = "human";
      displayName = "";
      inherit (cfg.${service}.operator) login enabled admin;
      passwordHashFile = if cfg.${service}.operator.passwordHashFile == null
        then "${credentials}/${service}-operator.pbkdf2"
        else cfg.${service}.operator.passwordHashFile;
      identities = [ ];
      tokens.default.tokenHashFile = "${credentials}/${service}-operator.sha256";
    };
  } // cfg.${service}.users);
  renderUsers = service: lib.mapAttrsToList (userId: user: {
    id = userId;
    inherit (user) type enabled;
    tokens = lib.mapAttrsToList (tokenId: token: {
      id = tokenId;
      hashFile = token.tokenHashFile;
    }) user.tokens;
  } // lib.optionalAttrs (service == "haystack" || user.displayName != "") {
    displayName = if user.displayName == "" then userId else user.displayName;
  } // lib.optionalAttrs (user.login != null) {
    inherit (user) login passwordHashFile;
  } // accounts.renderAdmin cfg.${service}.accounts user // accounts.renderIdentities cfg.${service}.accounts user) serviceUsers.${service};
  haystackAuth = json.generate "agentic-services-haystack-auth.json" ({
    inherit (cfg.haystack) activityProjectId;
    users = renderUsers "haystack";
    cookieSecure = !privateHttp;
    allowedHosts = [
      endpoints.hostname
    ]
    ++ cfg.haystack.legacyHosts
    ++ [
      "localhost"
      "127.0.0.1"
    ];
    allowedOrigins = [ endpoints.urls.haystack ] ++ cfg.haystack.legacyOrigins;
    insecureHttpOrigins =
      lib.optional privateHttp endpoints.urls.haystack ++ cfg.haystack.insecureHttpOrigins;
    rateLimit = {
      windowMs = 60000;
      max = 600;
    };
  } // accounts.renderAccounts accounts.accountsJsonKeys.camel cfg.haystack.accounts (accountsFiles "haystack"));
  haystackConfig = json.generate "agentic-services-haystack.json" ({
    listenHost = cfg.haystack.listenAddress;
    listenPort = cfg.haystack.port;
    authReloadMs = 1000;
    webRoot = "${cfg.haystack.package}/share/haystack/web";
    auth = haystackAuth.value;
    retrieval = cfg.haystack.retrieval // { embedding = renderEmbedding cfg.haystack.retrieval.embedding; };
  } // lib.optionalAttrs (cfg.haystack.database != null) {
    database = builtins.removeAttrs cfg.haystack.database [ "readinessUnit" ];
  } // store.render {
    inherit (cfg.haystack) storage clickhouse;
    # All units share one Unix account: the file is named by its path (NixOS loads it as a credential instead).
    passwordFile = cfg.haystack.clickhouse.passwordFile;
  } // indexingPolicy.render cfg.haystack.indexing);
  manureConfig = json.generate "agentic-services-manure.json" ( {
    database = builtins.removeAttrs cfg.manure.database [ "readinessUnit" ];
    native_mode = "linked";
    posix_library = null;
    dashboard_dir = "${cfg.manure.package}/share/manure/web/dashboard";
    unlock_shell_dir = "${cfg.manure.package}/share/manure/web/unlock";
    viewer_dir = "${cfg.manure.package}/share/manure/web/viewer";
    listen_address = cfg.manure.listenAddress;
    port = cfg.manure.port;
    data_dir = cfg.manure.dataDirectory;
    migration_receipt_dir = cfg.manure.migrationReceiptDirectory;
    embedding = renderEmbedding cfg.manure.embedding;
    api_origin = endpoints.urls.manure;
    allow_insecure_http = cfg.manure.allowInsecureHttp;
    allowed_api_origins = cfg.manure.legacyOrigins;
    # Path hosting shares the API origin; never use this for untrusted HTML.
    content_mode = "path";
    loopback_dev = false;
    trusted_proxies = [ "127.0.0.1/32" ];
    users = renderUsers "manure";
  # Omit the default for unchanged configs and older package compatibility.
  } // lib.optionalAttrs (cfg.manure.rootBindingMode != "strict") {
    root_binding.mode = cfg.manure.rootBindingMode;
  } // indexingPolicy.render cfg.manure.indexing
    // accounts.renderAccounts accounts.accountsJsonKeys.snake cfg.manure.accounts (accountsFiles "manure"));
  blabberPublic =
    let match = builtins.match blabberRules.originPattern endpoints.urls.blabber;
    in if !(blabberRules.origin.admits endpoints.urls.blabber) then throw blabberRules.origin.message else {
      scheme = builtins.elemAt match 0;
      host = builtins.elemAt match 1;
      port = if builtins.elemAt match 3 == null then blabberRules.defaultPorts.${builtins.elemAt match 0} else lib.toInt (builtins.elemAt match 3);
    };
  blabberRules = import ./agentic-services-blabber-rules.nix { inherit lib; };
  # A URL that could carry a credential never reaches the store: rendering it fails evaluation (the assertions say why).
  credentialFree = rule: value: if blabberRules.${rule}.admits value then value else throw blabberRules.${rule}.message;
  # Every member is required (null where absent) and no other is accepted, except the database runtime's optional
  # members, which are rendered only when set.
  blabberConfig = json.generate "agentic-services-blabber.json" {
    listenHost = blabber.listenAddress;
    listenPort = blabber.port;
    inherit (blabber) webRoot;
    inherit (blabber) maxConnections authReloadMs limits live presenceWindowMs retention;
    retrieval = blabber.retrieval // {
      embedding = if blabber.retrieval.embedding == null then null
        else embeddingIdentity.render blabber.retrieval.embedding // { operationUrl = credentialFree "operationUrl" blabber.retrieval.embedding.operationUrl; }
          // lib.optionalAttrs (blabber.retrieval.embedding.manifestUrl != null) { manifestUrl = credentialFree "manifestUrl" blabber.retrieval.embedding.manifestUrl; };
    };
    database = builtins.removeAttrs blabber.database [ "readinessUnit" ] // {
      jdbcUrl = credentialFree "jdbcUrl" blabber.database.jdbcUrl;
      limits = lib.filterAttrs (_: value: value != null) blabber.database.limits;
    };
    auth = {
      users = lib.mapAttrsToList (userId: user: {
        id = userId;
        inherit (user) type login passwordHashFile admin enabled;
        displayName = if user.displayName == "" then userId else user.displayName;
        tokens = lib.mapAttrsToList (tokenId: token: {
          id = tokenId;
          hashFile = token.tokenHashFile;
        }) user.tokens;
      } // accounts.renderIdentities blabber.accounts user) blabberUsers;
      inherit (blabber) reinstatedIds;
      # The browser's policy follows the public origin, which an edge terminating TLS may serve over HTTPS while this
      # listener speaks plain HTTP (as Manure renders its api_origin from urls.manure).
      cookieSecure = blabberPublic.scheme == "https";
      allowedHosts = lib.unique ([ endpoints.hostname blabberPublic.host ] ++ blabber.legacyHosts ++ [ "localhost" "127.0.0.1" ]);
      allowedOrigins = blabberOrigins;
      insecureHttpOrigins = lib.optional (blabberPublic.scheme == "http") endpoints.urls.blabber ++ blabber.insecureHttpOrigins;
      accounts = {
        enabled = blabber.accounts.enable;
        keyFile = if blabber.accounts.enable then accountsKeyFile "blabber" else null;
        signup = {
          enabled = blabber.accounts.signup.enable;
          inherit (blabber.accounts.signup) requireApproval maxUsers;
        };
        enrollment = {
          enabled = blabber.accounts.enrollment.enable;
          inherit (blabber.accounts.enrollment) ttlSeconds;
        };
        inherit (blabber.accounts) issuer reservedUsernames;
      } // lib.optionalAttrs blabber.accounts.sso.enable {
        sso = accounts.renderSignIn accounts.accountsJsonKeys.camel blabber.accounts (signInFiles "blabber");
      };
    };
    administrators.othersDirect = blabber.othersDirect;
    indexing = lib.getAttrs (builtins.attrNames indexingPolicy.options) blabber.indexing;
  };
  blabberOrigins = [ endpoints.urls.blabber ] ++ blabber.legacyOrigins;
  # Blabber's own setup: its credentials are provisioned and every credential file it names is checked before each
  # migrate start (design 4.10). The shared setup is not involved, so nothing of it changes and nothing of Blabber
  # can hold it up.
  blabberCredentialChecks = [ { name = "database.passwordFile"; path = blabber.database.passwordFile; } ]
    ++ lib.optional (blabber.accounts.enable && blabber.accounts.keyFile != null) { name = "accounts.keyFile"; path = blabber.accounts.keyFile; }
    ++ map (file: { name = file.option; inherit (file) path; }) (accounts.signInFiles blabber.accounts)
    ++ lib.optional (blabber.retrieval.embedding != null) { name = "retrieval.embedding.credentialFile"; path = blabber.retrieval.embedding.credentialFile; }
    ++ lib.concatLists (lib.mapAttrsToList (id: user:
      lib.optional (user.passwordHashFile != null) { name = "users.${id}.passwordHashFile"; path = user.passwordHashFile; }
      ++ lib.mapAttrsToList (tokenId: token: { name = "users.${id}.tokens.${tokenId}.tokenHashFile"; path = token.tokenHashFile; }) user.tokens
    ) blabber.users);
  blabberSetup = pkgs.writeShellScript "agentic-services-blabber-setup" ''
    set -euo pipefail
    umask 077
    exec ${pkgs.python3}/bin/python3 -I ${./agentic-services-blabber-credentials.py} ${./agentic-services-credentials.py} ${shellCredentials}${
      lib.concatMapStrings (argument: " " + argument) (
        lib.optional (blabber.agentTokenFile != null) "--agent-file ${lib.escapeShellArg blabber.agentTokenFile}"
        ++ lib.optional (blabber.operator.passwordHashFile != null) "--operator-password-hash-file ${lib.escapeShellArg blabber.operator.passwordHashFile}"
        ++ lib.optional (provisionAccountsKey "blabber") "--accounts-key"
        ++ map (check: "--check ${lib.escapeShellArg check.name} ${lib.escapeShellArg check.path}") blabberCredentialChecks)}
  '';
  # Before every serve start: the listener's port must be free. The pilot ran on the default port; say so rather than
  # leave the product to fail at bind.
  blabberPortFree = pkgs.writeText "agentic-services-blabber-port-free.py" ''
    import errno, socket, sys
    host, port = sys.argv[1], int(sys.argv[2])
    probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    probe.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        probe.bind((host, port))
    except OSError as failure:
        if failure.errno != errno.EADDRINUSE:
            raise
        print(f"blabber: {host}:{port} is already in use. The Blabber pilot (user unit blabber-pilot) listens on 47333 by default: stop it before enabling the product, or set smind.hm.services.agentic.blabber.port (blabber/README.md, Deployment).", file=sys.stderr)
        sys.exit(1)
    finally:
        probe.close()
  '';
  setup = pkgs.writeShellScript "agentic-services-setup" ''
    set -euo pipefail
    umask 077
    ${pkgs.coreutils}/bin/mkdir -p ${shellState}/{credentials,nginx,crawl4ai/{home,cache,outputs}}
    ${lib.optionalString cfg.static.enable "${pkgs.coreutils}/bin/mkdir -p ${lib.escapeShellArg cfg.static.root}"}
    ${lib.optionalString stores.manure.enable "${pkgs.coreutils}/bin/mkdir -p ${lib.escapeShellArg cfg.manure.dataDirectory}"}
    ${lib.optionalString haystackOnPostgresql ''
      ${pkgs.coreutils}/bin/mkdir -p ${shellState}/{backups}
    ''}
    # nginx recreates its request-body/proxy temp dirs on start; drop any left
    # non-user-owned (e.g. by a root `nginx -t`, which chowns absolute *_temp_path
    # dirs to nginx's compiled-in user) so the user worker can write them.
    for d in ${shellState}/nginx/body ${shellState}/nginx/proxy; do
      if [ -e "$d" ] && [ ! -O "$d" ]; then ${pkgs.coreutils}/bin/rm -rf "$d"; fi
    done
    ${pkgs.python3}/bin/python3 ${./agentic-services-credentials.py} ${shellCredentials} \
      ${lib.optionalString stores.haystack.enable "--haystack-agent-file ${lib.escapeShellArg cfg.haystack.agentTokenFile}"} \
      ${lib.optionalString (stores.haystack.enable && cfg.haystack.operator.passwordHashFile != null) "--haystack-operator-password-hash-file ${lib.escapeShellArg cfg.haystack.operator.passwordHashFile}"} \
      ${lib.optionalString stores.manure.enable "--manure-agent-file ${lib.escapeShellArg cfg.manure.agentTokenFile}"} \
      ${lib.optionalString (stores.manure.enable && cfg.manure.operator.passwordHashFile != null) "--manure-operator-password-hash-file ${lib.escapeShellArg cfg.manure.operator.passwordHashFile}"} \
      ${lib.optionalString (provisionAccountsKey "haystack") "--haystack-accounts-key"} \
      ${lib.optionalString (provisionAccountsKey "manure") "--manure-accounts-key"}
    ${lib.optionalString hasPublishToken ''
      # Generate the nginx basic-auth file for static publishing from the runtime token.
      if [ -r ${lib.escapeShellArg cfg.static.publishTokenFile} ]; then
        hash="$(${pkgs.openssl}/bin/openssl passwd -apr1 -stdin <<<"$(<${lib.escapeShellArg cfg.static.publishTokenFile})")"
        ${pkgs.coreutils}/bin/printf 'publish:%s\n' "$hash" > ${shellCredentials}/static.htpasswd.tmp
        ${pkgs.coreutils}/bin/mv -f ${shellCredentials}/static.htpasswd.tmp ${shellCredentials}/static.htpasswd
      fi
    ''}
  '';
  redisStart = pkgs.writeShellScript "agentic-services-crawl4ai-redis" ''
    set -euo pipefail
    umask 077
    config_file=${shellState}/crawl4ai/redis.conf
    printf 'bind 127.0.0.1\nport ${toString cfg.crawl4ai.redisPort}\nprotected-mode yes\nsave ""\nappendonly no\nrequirepass %s\n' \
      "$(<${shellCredentials}/redis-password)" > "$config_file"
    exec ${pkgs.redis}/bin/redis-server "$config_file"
  '';
  crawlStart = pkgs.writeShellScript "agentic-services-crawl4ai" ''
    set -euo pipefail
    export REDIS_PASSWORD="$(<${shellCredentials}/redis-password)"
    export REDISCLI_AUTH="$REDIS_PASSWORD"
    ready=0
    for _ in {1..60}; do
      if ${pkgs.redis}/bin/redis-cli -h 127.0.0.1 -p ${toString cfg.crawl4ai.redisPort} ping | ${pkgs.gnugrep}/bin/grep -qx PONG; then ready=1; break; fi
      ${pkgs.coreutils}/bin/sleep 1
    done
    test "$ready" = 1
    export CRAWL4AI_API_TOKEN="$(<${lib.escapeShellArg cfg.crawl4ai.tokenFile})"
    test -n "$CRAWL4AI_API_TOKEN"
    export REDIS_HOST=127.0.0.1 REDIS_PORT=${toString cfg.crawl4ai.redisPort}
    export CRAWL4AI_ARTIFACT_DIR=${shellState}/crawl4ai/outputs
    export HOME=${shellState}/crawl4ai/home CRAWL4_AI_BASE_DIRECTORY=${shellState}/crawl4ai/home
    export XDG_CACHE_HOME=${shellState}/crawl4ai/cache
    export GUNICORN_BIND=${cfg.crawl4ai.listenAddress}:${toString cfg.crawl4ai.port}
    export CRAWL4AI_HOOKS_ENABLED=false CRAWL4AI_EXECUTE_JS_ENABLED=false
    exec ${crawl4ai}/bin/crawl4ai-server
  '';
  searxSettings = (pkgs.formats.yaml { }).generate "agentic-services-searx-settings.yml" (
    lib.recursiveUpdate ({ use_default_settings = true; } // cfg.searxng.settings) {
      server = {
        bind_address = cfg.searxng.listenAddress;
        port = cfg.searxng.port;
        secret_key = "__AGENTIC_SERVICES_SEARX_SECRET__";
        limiter = false;
        image_proxy = false;
      };
      general.instance_name = "Agentic services private search";
    }
  );
  searxPackage = cfg.searxng.package;
  searxPython = pkgs.python3.withPackages (ps: [
    searxPackage
    ps.gunicorn
  ]);
  searxStart = pkgs.writeShellScript "agentic-services-searxng" ''
    set -euo pipefail
    umask 077
    ${pkgs.coreutils}/bin/mkdir -p ${shellState}/searxng
    ${pkgs.gnused}/bin/sed "s/__AGENTIC_SERVICES_SEARX_SECRET__/$(<${shellCredentials}/searx-secret)/" ${searxSettings} > ${shellState}/searxng/settings.yml
    export SEARXNG_SETTINGS_PATH=${shellState}/searxng/settings.yml
    exec ${searxPython}/bin/gunicorn --bind ${cfg.searxng.listenAddress}:${toString cfg.searxng.port} --workers 2 --timeout 120 searx.webapp:app
  '';
  proxyHeaders = ''
    proxy_set_header Host $http_host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header X-Forwarded-For $remote_addr;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection $connection_upgrade;
    proxy_buffering off;
    proxy_cache off;
  '';
  # Certificate provisioning and renewal belong to the caller.
  tls = ''
    ssl_certificate ${cfg.tls.certificateFile};
    ssl_certificate_key ${cfg.tls.keyFile};
    ssl_protocols TLSv1.2 TLSv1.3;
  '';
  server = name: serverFor name [ { host = endpoints.hostname; port = endpoints.ports.${name}; } ];
  # One server block answering for the given authorities only; any other Host is 421.
  hostAlternative = authority: "${lib.replaceStrings [ "." ] [ "\\." ] authority.host}(:${toString authority.port})?";
  hostPattern = authorities: if builtins.length authorities == 1 then hostAlternative (builtins.head authorities)
    else "(${lib.concatMapStringsSep "|" hostAlternative authorities})";
  serverFor = name: authorities: body: ''
    server {
      listen ${endpoints.address}:${toString endpoints.ports.${name}}${
        lib.optionalString (!privateHttp) " ssl"
      };
      ${lib.optionalString host.loopbackAlias "listen 127.0.1.1:${toString endpoints.ports.${name}}${
        lib.optionalString (!privateHttp) " ssl"
      };"}
      server_name ${lib.concatMapStringsSep " " (authority: authority.host) authorities};
      ${lib.optionalString (!privateHttp) tls}
      if ($http_host !~* "^${hostPattern authorities}$") { return 421; }
      ${body}
    }
  '';
  crawl4aiLocations = ''
    client_max_body_size 16m;
    location / { proxy_pass http://${cfg.crawl4ai.listenAddress}:${toString cfg.crawl4ai.port}; ${proxyHeaders} proxy_read_timeout 1800s; }
  '';
  haystackLocations = ''
    # Raw nginx upstream errors include the query-bearing request line. App
    # telemetry is sanitized; proxy access logging is already disabled globally.
    error_log /dev/null;
    root ${cfg.haystack.package}/share/haystack/web;
    location / { try_files $uri $uri/ =404; add_header Cache-Control no-cache; add_header Referrer-Policy no-referrer always; add_header X-Content-Type-Options nosniff always; }
    location /api/ { proxy_pass http://${cfg.haystack.listenAddress}:${toString cfg.haystack.port}; ${proxyHeaders} client_max_body_size 2m; proxy_intercept_errors on; error_page 502 504 =503 @unavailable; }
    location /mcp { proxy_pass http://${cfg.haystack.listenAddress}:${toString cfg.haystack.port}; ${proxyHeaders} proxy_read_timeout 300s; proxy_intercept_errors on; error_page 502 504 =503 @unavailable; }
    location @unavailable { default_type application/json; add_header Cache-Control no-store always; return 503 '${proxyFailure}'; }
  '';
  # The server, not the proxy, answers too-large: its largest request (six escaped bytes per body byte, the
  # recipients, the envelope) stays below this bound for every limit the options admit.
  blabberMaxRequestBody = "8m";
  # Above the longest pull (limits.pullMaxWaitMs, at most 50 s) and the live socket's 30 s ping interval.
  blabberApiReadTimeoutSeconds = 90;
  # blabber.api Failure; every 503 carries Retry-After (ruling R51).
  blabberUnavailable = builtins.toJSON { code = "unavailable"; message = "service unavailable"; reason = null; };
  blabberUnavailableRetrySeconds = 5;
  # The listener's own authority and, behind an edge, the public one: an edge that keeps the browser's Host reaches the
  # backend with the authority the browser's Origin names, as the account routes require.
  blabberAuthorities = lib.unique [
    { host = endpoints.hostname; port = endpoints.ports.blabber; }
    { inherit (blabberPublic) host port; }
  ];
  blabberLocations = ''
    # nginx's own error lines carry the request line; the backend logs sanitized lines only.
    error_log /dev/null;
    client_max_body_size ${blabberMaxRequestBody};
    location /api/ { proxy_pass http://${blabber.listenAddress}:${toString blabber.port}; ${proxyHeaders} proxy_read_timeout ${toString blabberApiReadTimeoutSeconds}s; proxy_intercept_errors on; error_page 502 504 =503 @unavailable; }
    # The dashboard: the backend serves its files with the page's headers and the host rule (blabber/README.md, "The web
    # root"); without a web root nothing is served outside /api/.
    ${if blabber.webRoot == null then "location / { return 404; }"
      else "location / { proxy_pass http://${blabber.listenAddress}:${toString blabber.port}; ${proxyHeaders} proxy_intercept_errors on; error_page 502 504 =503 @unavailable; }"}
    # No types: the fixed Failure is JSON whatever the extension of the path that failed (/index.html would be text/html).
    location @unavailable { types { } default_type application/json; add_header Cache-Control no-store always; add_header Retry-After ${toString blabberUnavailableRetrySeconds} always; return 503 '${blabberUnavailable}'; }
  '';
  manureLocations = ''
    # Suppress native request-line errors, which can contain capability URLs.
    error_log /dev/null;
    client_max_body_size 4m;
    client_header_buffer_size 4k;
    large_client_header_buffers 4 8k;
    location / { proxy_pass http://${cfg.manure.listenAddress}:${toString cfg.manure.port}; ${proxyHeaders} proxy_request_buffering off; proxy_read_timeout 30s; proxy_send_timeout 30s; }
  '';
  nginxConfig = pkgs.writeText "agentic-services-nginx.conf" ''
    pid ${state}/nginx/nginx.pid;
    error_log stderr warn;
    events { worker_connections 1024; }
    http {
      include ${pkgs.nginx}/conf/mime.types;
      access_log off;
      map $http_upgrade $connection_upgrade { default upgrade; "" close; }
      ${cfg.proxy.extraHttpConfig}
      client_body_temp_path ${state}/nginx/body;
      proxy_temp_path ${state}/nginx/proxy;
      ${server "searxng" "location / { proxy_pass http://${cfg.searxng.listenAddress}:${toString cfg.searxng.port}; ${proxyHeaders} }"}
      ${server "crawl4ai" crawl4aiLocations}
      ${lib.optionalString stores.haystack.enable (server "haystack" haystackLocations)}
      ${lib.optionalString stores.manure.enable (server "manure" manureLocations)}${lib.optionalString stores.blabber.enable (serverFor "blabber" blabberAuthorities blabberLocations)}
      ${cfg.proxy.extraServerConfig}
      ${lib.optionalString cfg.static.enable (
        server "static" ''
          # Trusted-private-network static hosting. Reads (GET/HEAD) are open on the
          # private network; writes (PUT/DELETE/MKCOL) require the publish token via basic auth.
          # Before the token is provisioned the htpasswd file is absent and nginx fails
          # writes closed (403).
          root ${cfg.static.root};
          autoindex on;
          autoindex_format json;
          client_max_body_size ${cfg.static.maxBodySize};
          location / {
            dav_methods PUT DELETE MKCOL;
            create_full_put_path on;
            limit_except GET HEAD {
              auth_basic "${cfg.static.authRealm}";
              auth_basic_user_file ${credentials}/static.htpasswd;
            }
          }
          # Read-only JSON directory listing that ignores index.html, for publishing clients.
          location ${cfg.static.listingPath} {
            alias ${cfg.static.root}/;
            index ___none___;
            autoindex on;
            autoindex_format json;
          }
        ''
      )}
    }
  '';
  # Wants (not Requires): an external secret provisioner can re-run on each
  # home-manager switch. Requires would stop-propagate that restart to the whole
  # stack and leave it down, since nothing re-pulls the units afterwards.
  unit = description: dependencies: start: {
    Unit = {
      Description = description;
      After = dependencies;
      Wants = dependencies;
    };
    Service = {
      ExecStart = start;
      Restart = "on-failure";
      RestartSec = 5;
      UMask = "0077";
      NoNewPrivileges = true;
    };
    Install.WantedBy = [ "default.target" ];
  };
  setupDeps = [ "${cfg.unitPrefix}-services-setup.service" ];
  blabberSetupUnit = "${cfg.unitPrefix}-blabber-setup.service";
  blabberDatabaseUnit = lib.optional (blabber.database.readinessUnit != null) blabber.database.readinessUnit;
in
{
  imports = [
    ./service-postgres.nix ./service-clickhouse.nix (import ./agentic-services-server-options.nix { inherit inputs; }) ];
  config = lib.mkIf cfg.enable {
    assertions = import ./agentic-services-server-assertions.nix { inherit cfg lib pkgs serviceUsers accountsKeyFile blabberOrigins blabberRules otherStores; };
    warnings = lib.optional (stores.haystack.enable && store.selected cfg.haystack) (store.backupWarning { context = "smind.hm.services.agentic.haystack"; unit = "${cfg.unitPrefix}-haystack.service"; });
    # Retain the actual renderer records for no-build configuration checks.
    lib.ponygirls.agenticServices = {
      proxyConfig = nginxConfig;
      inherit manureConfig haystackAuth haystackConfig searxSettings;
    } // lib.optionalAttrs stores.blabber.enable { inherit blabberConfig; };
    fonts.fontconfig.enable = true;
    home.packages = [ pkgs.dejavu_fonts ];
    # Stable deployed unit IDs: external root helpers reload the proxy by name.
    # Changing logical module/options names must not rename these runtime units.
    systemd.user.services = {
      "${cfg.unitPrefix}-services-setup" = {
        Unit = {
          Description = "Provision private agentic services state and credentials";
          After = cfg.setupDependencies;
          Wants = cfg.setupDependencies;
        };
        Service = {
          Type = "oneshot";
          ExecStart = setup;
          RemainAfterExit = true;
          UMask = "0077";
        };
        Install.WantedBy = [ "default.target" ];
      };
      "${cfg.unitPrefix}-searxng" = unit "Agentic services private SearXNG" setupDeps searxStart;
      "${cfg.unitPrefix}-crawl4ai-redis" =
        unit "Agentic services private crawler Redis" setupDeps
          redisStart;
      "${cfg.unitPrefix}-crawl4ai" = unit "Agentic services private Crawl4AI" (
        setupDeps ++ cfg.setupDependencies ++ [ "${cfg.unitPrefix}-crawl4ai-redis.service" ]
      ) crawlStart;
      "${cfg.unitPrefix}-services-proxy" =
        let
          base =
            unit "Private agentic service proxy" setupDeps
              "${pkgs.nginx}/bin/nginx -e stderr -p ${state}/nginx/ -c ${nginxConfig} -g 'daemon off;'";
        in
        base
        // {
          Service = base.Service // {
            ExecReload = "${pkgs.nginx}/bin/nginx -e stderr -p ${state}/nginx/ -c ${nginxConfig} -s reload";
          };
        };
    }
    // lib.optionalAttrs stores.haystack.enable {
      "${cfg.unitPrefix}-haystack-migrate" = {
        Unit = { Description = "Haystack database-scoped migrations"; After = setupDeps ++ haystackReadiness; Requires = haystackReadiness; Wants = setupDeps; };
        Service = { Type = "oneshot"; ExecStartPre = "${cfg.haystack.package}/bin/haystack-server check-config ${haystackConfig}"; ExecStart = "${cfg.haystack.package}/bin/haystack-server migrate ${haystackConfig}"; RemainAfterExit = true; UMask = "0077"; TimeoutStartSec = 180; };
        Install.WantedBy = [ "default.target" ];
      };
      "${cfg.unitPrefix}-haystack" =
        let base = unit "Agentic services native Haystack" (setupDeps ++ [ "${cfg.unitPrefix}-haystack-migrate.service" ]) (haystackServer "serve" [ ]);
        in base // {
          Unit = { Description = "Agentic services native Haystack"; After = setupDeps ++ [ "${cfg.unitPrefix}-haystack-migrate.service" ]; Wants = setupDeps; Requires = [ "${cfg.unitPrefix}-haystack-migrate.service" ]; }
            # Not while the migration runs (what a server writes to PostgreSQL then is not carried), nor while the
            # store is taken back.
            // lib.optionalAttrs haystackMigration { AssertPathExists = map (path: "!%t/${path}") haystackMarks; };
          # The directory is kept while the server waits for an automatic restart, and the condition is tested at
          # every start, automatic ones included (nix/nixos/haystack.nix says why an assertion alone is not enough).
          Service = base.Service // lib.optionalAttrs haystackMigration {
            RuntimeDirectory = haystackServing;
            RuntimeDirectoryPreserve = "restart";
            ExecCondition = "${pkgs.coreutils}/bin/test " + lib.concatMapStringsSep " -a " (path: "! -e %t/${path}") haystackMarks;
          };
        };
    }
    # `migrate-store` and `revert-store` on the same file, each a unit for an operator to start: it has no Install
    # section, and a switch leaves it as it is, running or not. After both stores' readiness units, which a start of
    # it brings up if they are down (Wants, not Requires: a restart of a store's unit must not start a run again by
    # itself, and a readiness unit that fails does not keep the run from starting); the unit named for an unreachable
    # target after PostgreSQL's alone (store.transferReadiness). A oneshot: the run has no bound of time (a migration
    # grows with the store), the unit ends with the command's exit status, and the command's lines are in the
    # journal. The password files are named by the configuration, as for the server.
    // lib.optionalAttrs haystackMigration (lib.mapAttrs' (name: its: lib.nameValuePair "${cfg.unitPrefix}-haystack-${name}" {
      Unit = {
        Description = "Haystack ${its.summary} (an operator starts it; refused while ${cfg.unitPrefix}-haystack.service runs)";
        After = setupDeps ++ store.transferReadiness name cfg.haystack;
        Wants = setupDeps ++ store.transferReadiness name cfg.haystack;
        # Not beside the server, and not beside another of these units; nor beside a run by hand that holds its own mark.
        AssertPathExists = map (path: "!%t/${path}") ([ haystackServing ] ++ haystackMarks);
        X-SwitchMethod = "keep-old";
      };
      Service = {
        Type = "oneshot";
        ExecStartPre = "${store.transferCheck { inherit pkgs name; systemctl = "${pkgs.systemd}/bin/systemctl --user"; server = "${cfg.unitPrefix}-haystack.service"; unit = other: "${cfg.unitPrefix}-haystack-${other}.service"; }} %t/${haystackMark its.mark}";
        ExecStart = haystackServer its.command its.options;
        RuntimeDirectory = haystackMark its.mark;
        UMask = "0077";
        NoNewPrivileges = true;
        TimeoutStartSec = "infinity";
      };
    }) store.transfers)
    # PostgreSQL's dump: only while PostgreSQL is Haystack's store.
    // lib.optionalAttrs haystackOnPostgresql {
      "${cfg.unitPrefix}-haystack-backup" = {
        Unit = {
          Description = "Back up private Haystack";
          After = lib.optional (cfg.haystack.database.readinessUnit != null) cfg.haystack.database.readinessUnit;
          Requires = lib.optional (cfg.haystack.database.readinessUnit != null) cfg.haystack.database.readinessUnit;
        };
        Service = {
          Type = "oneshot";
          UMask = "0077";
          ExecStart = pkgs.writeShellScript "agentic-services-haystack-backup" ''
            set -euo pipefail
            file=${shellState}/backups/haystack-$(${pkgs.coreutils}/bin/date -u +%Y%m%dT%H%M%SZ).dump
            export PGPASSWORD="$(<${lib.escapeShellArg cfg.haystack.database.passwordFile})"
            export PGCONNECT_TIMEOUT=5
            ${pg}/bin/pg_dump --no-password -d ${lib.escapeShellArg (lib.removePrefix "jdbc:" cfg.haystack.database.jdbcUrl)} -U ${lib.escapeShellArg cfg.haystack.database.user} -Fc > "$file.partial"
            ${pkgs.coreutils}/bin/mv "$file.partial" "$file"
            ${pkgs.findutils}/bin/find ${shellState}/backups -name 'haystack-*.dump' -mtime +14 -delete
          '';
        };
      };
    }
    // lib.optionalAttrs stores.manure.enable {
      "${cfg.unitPrefix}-manure-migrate" = {
        Unit = { Description = "Manure database bootstrap under physical-root claims"; After = setupDeps ++ lib.optional (cfg.manure.database.readinessUnit != null) cfg.manure.database.readinessUnit; Requires = lib.optional (cfg.manure.database.readinessUnit != null) cfg.manure.database.readinessUnit; Wants = setupDeps; };
        Service = { Type = "oneshot"; ExecStartPre = "${cfg.manure.package}/bin/manure-server check-config ${manureConfig}"; ExecStart = "${cfg.manure.package}/bin/manure-server migrate ${manureConfig}"; RemainAfterExit = true; UMask = "0077"; TimeoutStartSec = 180; };
        Install.WantedBy = [ "default.target" ];
      };
      "${cfg.unitPrefix}-manure" =
        let base = unit "Agentic services native Manure (low-security path hosting)" (setupDeps ++ [ "${cfg.unitPrefix}-manure-migrate.service" ])
          "${cfg.manure.package}/bin/manure-server --config ${manureConfig}";
        in base // {
          Unit = { Description = "Agentic services native Manure (low-security path hosting)"; After = setupDeps ++ [ "${cfg.unitPrefix}-manure-migrate.service" ]; Requires = [ "${cfg.unitPrefix}-manure-migrate.service" ]; Wants = setupDeps; };
          # Preserve every base serve field; migration must still reject 143.
          Service = base.Service // { SuccessExitStatus = [ 143 ]; };
        };
    }
    // lib.optionalAttrs stores.blabber.enable {
      # Wants the shared setup, as the other services do (no stop propagation from it); requires its own setup, so that
      # a refused credential stops migrate and serve, and a changed source path (a new setup unit) restarts both.
      "${cfg.unitPrefix}-blabber-setup" = {
        Unit = { Description = "Provision and check Blabber's credentials"; After = setupDeps ++ cfg.setupDependencies ++ blabberDatabaseUnit; Wants = setupDeps ++ cfg.setupDependencies; };
        Service = { Type = "oneshot"; ExecStart = blabberSetup; RemainAfterExit = true; UMask = "0077"; };
        Install.WantedBy = [ "default.target" ];
      };
      "${cfg.unitPrefix}-blabber-migrate" = {
        Unit = { Description = "Blabber database-scoped migrations"; After = setupDeps ++ [ blabberSetupUnit ] ++ blabberDatabaseUnit; Requires = [ blabberSetupUnit ] ++ blabberDatabaseUnit; Wants = setupDeps; };
        Service = { Type = "oneshot"; ExecStartPre = "${blabber.package}/bin/blabber-server check-config ${blabberConfig}"; ExecStart = "${blabber.package}/bin/blabber-server migrate ${blabberConfig}"; RemainAfterExit = true; UMask = "0077"; TimeoutStartSec = 180; };
        Install.WantedBy = [ "default.target" ];
      };
      "${cfg.unitPrefix}-blabber" =
        let base = unit "Agentic services native Blabber" (setupDeps ++ [ blabberSetupUnit "${cfg.unitPrefix}-blabber-migrate.service" ])
          "${blabber.package}/bin/blabber-server serve ${blabberConfig}";
        in base // {
          Unit = base.Unit // { Requires = [ blabberSetupUnit "${cfg.unitPrefix}-blabber-migrate.service" ]; };
          Service = base.Service // { ExecStartPre = "${pkgs.python3}/bin/python3 -I ${blabberPortFree} ${blabber.listenAddress} ${toString blabber.port}"; };
        };
    };
    systemd.user.timers = lib.optionalAttrs haystackOnPostgresql {
      "${cfg.unitPrefix}-haystack-backup" = {
        Unit.Description = "Daily private Haystack backup";
        Timer = {
          OnCalendar = "daily";
          Persistent = true;
        };
        Install.WantedBy = [ "timers.target" ];
      };
    };
  };
}
