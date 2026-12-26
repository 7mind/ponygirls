{ cfg, context, lib, pkgs, mkReinsPackage, socket, state, credentialDir }:
let
  inherit (lib) mkOption types;
  rules = import ./reins-options.nix { inherit lib; };
  accounts = import ./service-account-options.nix { inherit lib; };
  users = builtins.attrValues cfg.users;
  files = [ cfg.database.passwordFile ]
    ++ lib.optional (cfg.accounts.enable && cfg.accounts.keyFile != null) cfg.accounts.keyFile
    ++ map (file: file.path) (accounts.signInFiles cfg.accounts)
    ++ lib.concatMap (user: lib.optional (user.passwordHashFile != null) user.passwordHashFile
      ++ map (token: token.tokenHashFile) (builtins.attrValues user.tokens)) users;
  # NixOS: use one systemd credential per source, never user-controlled IDs as filenames.
  names = lib.listToAttrs (lib.imap1 (i: file: lib.nameValuePair (rules.runtimeFile file) "file-${toString i}") (lib.unique files));
  credential = path: if credentialDir == null then rules.runtimeFile path else "${credentialDir}/${names.${path}}";
  settings = {
    listen.port = cfg.port;
    # UnixGateway requires an absolute path. With no gateway, never contact a stale socket.
    gateway.socket = if cfg.gateway.enable then socket else "";
    auth = {
      inherit (cfg) allowedOrigin;
      inherit (cfg.database) jdbcUrl;
      databaseUser = cfg.database.user;
      databasePasswordFile = credential cfg.database.passwordFile;
      users = lib.mapAttrsToList (id: user: {
        inherit id;
        inherit (user) displayName enabled admin;
        userType = user.type;
        tokens = lib.mapAttrsToList (tokenId: token: {
          id = tokenId;
          hashFile = credential token.tokenHashFile;
        }) user.tokens;
      } // lib.optionalAttrs (user.login != null) {
        inherit (user) login;
        passwordHashFile = credential user.passwordHashFile;
      } // accounts.renderIdentities cfg.accounts user) cfg.users;
    } // accounts.renderAccounts accounts.accountsJsonKeys.camel cfg.accounts {
      keyFile = credential cfg.accounts.keyFile;
      secretFile = file: credential file.path;
      origin = cfg.allowedOrigin;
    };
  };
  serverConfig = pkgs.writeText "reins-server.conf" (builtins.toJSON settings);
  common = {
    UMask = "0077";
    NoNewPrivileges = true;
    Restart = "on-failure";
    RestartSec = 10;
    UnsetEnvironment = "PI_INBOX_POSTGRES_CONFIG PI_REINS_TOKEN_FILE PI_REINS_URL";
  };
in {
  options = {
    enable = lib.mkEnableOption "the production Reins server on IPv4 loopback";
    package = mkOption {
      type = types.package;
      default = mkReinsPackage { inherit pkgs; };
      defaultText = lib.literalExpression "ponygirls.packages.\${pkgs.system}.reins";
      description = "Package providing reins-server and reins-tsnet.";
    };
    allowedOrigin = mkOption {
      type = types.str;
      apply = rules.checked "allowedOrigin must be a canonical HTTPS origin without a path or default port" (rules.origin false);
      example = "https://reins.example.org";
      description = "Canonical HTTPS origin served by the trusted local TLS proxy.";
    };
    port = mkOption { type = rules.port; default = 8723; description = "HTTP port on 127.0.0.1 only."; };
    database = {
      jdbcUrl = mkOption {
        type = types.str;
        apply = rules.checked "database.jdbcUrl must be jdbc:postgresql://HOST[:PORT]/DATABASE without credentials or driver properties" rules.jdbc;
        example = "jdbc:postgresql://127.0.0.1:5432/reins";
        description = "Connection to a dedicated, externally provisioned PostgreSQL database.";
      };
      user = mkOption { type = types.strMatching "[A-Za-z_][A-Za-z0-9_-]{0,62}"; description = "Dedicated PostgreSQL role for Reins accounts."; };
      passwordFile = mkOption { type = types.str; description = "Private runtime PostgreSQL password file, never a password or store path."; };
    };
    users = mkOption {
      default = { };
      type = types.attrsOf (types.submodule {
        options = accounts.browserOptions // {
          type = mkOption { type = types.enum [ "human" "agent" ]; description = "Only humans may sign in to the browser."; };
          displayName = mkOption { type = types.strMatching "[^[:cntrl:]]{1,64}"; };
          tokens = mkOption {
            default = { };
            type = types.attrsOf (types.submodule {
              options.tokenHashFile = mkOption { type = types.str; description = "Private runtime file containing the API token's SHA-256 digest, not its bearer secret."; };
            });
          };
        };
      });
      description = "Complete declared account directory keyed by stable Reins ID.";
    };
    accounts = accounts.accountsOptions { serviceName = "Reins"; host = null; };
    gateway.enable = lib.mkEnableOption "the same-UID gateway for users' personal tailnet nodes";
  };

  assertions = [{
    assertion = !cfg.gateway.enable || cfg.enable;
    message = "${context}.gateway.enable requires the Reins server.";
  }] ++ lib.optionals cfg.enable (accounts.assertions context cfg.users ++ accounts.accountsAssertions {
    inherit context;
    settings = cfg.accounts;
    users = cfg.users;
    keyFile = cfg.accounts.keyFile;
    origin = cfg.allowedOrigin;
  } ++ accounts.signInAssertions {
    inherit context;
    settings = cfg.accounts;
    users = cfg.users;
    origin = cfg.allowedOrigin;
  } ++ [
    { assertion = pkgs.stdenv.hostPlatform.isLinux; message = "${context}: hosting requires Linux systemd."; }
    { assertion = cfg.users != { }; message = "${context}: declare at least one user."; }
    {
      assertion = lib.all (id: builtins.match "[a-z0-9][a-z0-9._-]{0,31}" id != null) (builtins.attrNames cfg.users);
      message = "${context}: use stable lower-case Reins IDs of up to 32 characters.";
    }
    {
      assertion = lib.all (user: lib.all (id: builtins.match "[^:[:space:][:cntrl:]]{1,64}" id != null) (builtins.attrNames user.tokens)) users;
      message = "${context}: token IDs must be 1–64 characters without whitespace, controls or colons.";
    }
    { assertion = lib.all rules.runtime files; message = "${context}: credentials must be normalized absolute runtime paths outside the Nix store."; }
    { assertion = !cfg.gateway.enable || builtins.stringLength socket < 108; message = "${context}: the gateway Unix socket path must fit in 107 bytes."; }
  ]);

  loadCredentials = lib.mapAttrsToList (source: name: "${name}:${source}") names;
  server = common // { ExecStart = "${cfg.package}/bin/reins-server -c ${serverConfig} :reins-server"; };
  gateway = common // {
    ExecStart = "${cfg.package}/bin/reins-tsnet --socket ${socket} --state-dir ${state} --target http://127.0.0.1:${toString cfg.port} --origin ${cfg.allowedOrigin}";
  };
}
