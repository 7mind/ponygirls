{ config, lib, options, pkgs, ... }:
let
  inherit (lib) mkOption types;
  rules = import ../lib/reins-options.nix { inherit lib; };
  cfg = config.smind.hm.dev.llm;
  pairing = cfg.reins;
  inbox = cfg.inbox.postgres;
  active = pairing.enable || inbox.enable;
  yolo = lib.hasAttrByPath [ "smind" "hm" "dev" "llm" "yolo" "sessionVariables" ] options;
  identifier = types.strMatching "[A-Za-z_][A-Za-z0-9_-]{0,62}";
  inboxSettings = pkgs.writeText "pi-inbox-postgres.json" (builtins.toJSON {
    version = 1;
    inherit (inbox) host port database user passwordFile caFile;
  });
  environment = lib.optionalAttrs pairing.enable {
    PI_REINS_URL = pairing.url;
    PI_REINS_TOKEN_FILE = pairing.tokenFile;
  } // lib.optionalAttrs inbox.enable {
    PI_INBOX_POSTGRES_CONFIG = toString inboxSettings;
  };
in {
  # The standalone flake export and dev-llm's path import are the same module.
  key = toString ./reins.nix;
  options.smind.hm.dev.llm = {
    reins = {
      enable = lib.mkEnableOption "Reins pairing details for Pi (does not grant session access)";
      url = mkOption {
        type = types.str;
        apply = rules.checked "url must be a canonical HTTPS origin or literal loopback HTTP origin" (rules.origin true);
        example = "https://reins.example.org";
        description = "Trusted server origin, without a path, credentials or query. Plain HTTP is only for the loopback demo.";
      };
      tokenFile = mkOption {
        type = types.str;
        apply = rules.runtimeFile;
        description = "Absolute path to the operator's private regular bearer-token file, not the token or its digest.";
      };
    };
    inbox.postgres = {
      enable = lib.mkEnableOption "a dedicated PostgreSQL database instead of SQLite for Pi's inbox";
      host = mkOption {
        type = types.str;
        apply = rules.checked "inbox.postgres.host must be a bare host, not a URL" (name: rules.host name || name == "::1");
        description = "Lower-case DNS name, IPv4 address or ::1. Only 127.0.0.1 and ::1 permit plaintext.";
      };
      port = mkOption { type = rules.port; default = 5432; };
      database = mkOption { type = identifier; description = "Dedicated inbox database, not the Reins account database."; };
      user = mkOption { type = identifier; description = "Dedicated PostgreSQL role for this operator's Pi inbox."; };
      passwordFile = mkOption {
        type = types.str;
        apply = rules.runtimeFile;
        description = "Absolute path to the operator's private regular PostgreSQL password file outside the Nix store.";
      };
      caFile = mkOption {
        type = types.nullOr types.str;
        default = null;
        apply = rules.checked "inbox.postgres.caFile must be an absolute PEM file path" (path: path == null || rules.absolute path);
        description = "Absolute path to the PEM CA for verified TLS. Null allows plaintext on literal loopback only.";
      };
    };
  };

  config = lib.mkMerge ([
    (lib.mkIf active { home.sessionVariables = environment; })
    (lib.mkIf inbox.enable {
      assertions = [{
        assertion = inbox.caFile != null || builtins.elem inbox.host [ "127.0.0.1" "::1" ];
        message = "smind.hm.dev.llm.inbox.postgres.caFile is required off literal loopback.";
      }];
    })
  ] ++ lib.optional yolo (lib.mkIf active {
    # Share non-secret settings only. File access is an explicit operator grant.
    smind.hm.dev.llm.yolo.sessionVariables = environment;
  }));
}
