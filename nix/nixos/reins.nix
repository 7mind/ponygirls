{ mkReinsPackage }:
{ config, lib, pkgs, ... }:
let
  cfg = config.smind.services.reins;
  service = import ../lib/reins-server.nix {
    inherit cfg lib pkgs mkReinsPackage;
    context = "smind.services.reins";
    socket = "/run/reins/control.sock";
    state = "/var/lib/reins/nodes";
    credentialDir = "/run/credentials/reins.service";
  };
  identity = {
    User = "reins";
    Group = "reins";
    PrivateTmp = true;
    ProtectSystem = "strict";
    ProtectHome = true;
  };
in {
  options.smind.services.reins = service.options;
  config = lib.mkMerge [
    { inherit (service) assertions; }
    (lib.mkIf cfg.enable {
      users.groups.reins = { };
      users.users.reins = { isSystemUser = true; group = "reins"; };
      systemd.services.reins = {
        description = "Reins remote Pi relay";
        wantedBy = [ "multi-user.target" ];
        wants = lib.optional cfg.gateway.enable "reins-tsnet.service";
        serviceConfig = identity // service.server // {
          LoadCredential = service.loadCredentials;
        };
      };
      systemd.services.reins-tsnet = lib.mkIf cfg.gateway.enable {
        description = "Reins personal tailnet gateway";
        after = [ "reins.service" ];
        bindsTo = [ "reins.service" ];
        partOf = [ "reins.service" ];
        serviceConfig = identity // service.gateway // {
          RuntimeDirectory = "reins";
          RuntimeDirectoryMode = "0700";
          StateDirectory = "reins";
          StateDirectoryMode = "0700";
        };
      };
    })
  ];
}
