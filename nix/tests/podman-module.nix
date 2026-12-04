{ pkgs, nixpkgs, podmanModule }:
let
  system = pkgs.stdenv.hostPlatform.system;
  podmanModuleConfig = (nixpkgs.lib.nixosSystem {
    inherit system;
    modules = [
      podmanModule
      ({ lib, ... }: {
        options.home-manager.users = lib.mkOption {
          type = lib.types.attrsOf lib.types.anything;
          default = { };
        };
        config = {
          system.stateVersion = "26.11";
          smind.containers.docker.enable = true;
          users.users.agent.isNormalUser = true;
          home-manager.users = {
            agent.smind.hm.dev.llm.enable = true;
            root.smind.hm.dev.llm.enable = true;
          };
        };
      })
    ];
  }).config;
in
assert !podmanModuleConfig.virtualisation.podman.dockerSocket.enable;
assert !podmanModuleConfig.systemd.services.podman.enable;
assert !podmanModuleConfig.systemd.sockets.podman.enable;
assert builtins.elem "podsvc-llm" podmanModuleConfig.users.users.agent.extraGroups;
assert !(builtins.elem "podsvc-llm" podmanModuleConfig.users.users.root.extraGroups);
pkgs.runCommandLocal "podman-module-test" { } "touch $out"
