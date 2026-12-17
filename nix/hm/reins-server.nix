{ mkReinsPackage }:
{ config, lib, pkgs, ... }:
let
  cfg = config.smind.hm.services.reins;
  rules = import ../lib/reins-options.nix { inherit lib; };
  parent = rules.runtimeFile config.xdg.stateHome;
  service = import ../lib/reins-server.nix {
    inherit cfg lib pkgs mkReinsPackage;
    context = "smind.hm.services.reins";
    socket = "${parent}/reins/control.sock";
    state = "${parent}/reins/nodes";
    credentialDir = null;
  };
in {
  options.smind.hm.services.reins = service.options;
  config = {
    inherit (service) assertions;
    systemd.user.services = lib.mkIf cfg.enable {
      reins = {
        Unit = {
          Description = "Reins remote Pi relay";
          Wants = lib.optional cfg.gateway.enable "reins-tsnet.service";
        };
        Service = service.server;
        Install.WantedBy = [ "default.target" ];
      };
      reins-tsnet = lib.mkIf cfg.gateway.enable {
        Unit = {
          Description = "Reins personal tailnet gateway";
          After = [ "reins.service" ];
          BindsTo = [ "reins.service" ];
          PartOf = [ "reins.service" ];
        };
        Service = service.gateway // {
          # The gateway creates and validates its own private children.
          ExecStartPre = "${pkgs.coreutils}/bin/mkdir -p ${parent}";
        };
      };
    };
  };
}
