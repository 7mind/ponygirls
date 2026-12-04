{ pkgs, nixpkgs, crawl4aiModule, crawl4aiIsolationModule, crawl4aiPackage }:
let
  system = pkgs.stdenv.hostPlatform.system;
  crawl4aiConfig = (nixpkgs.lib.nixosSystem {
    inherit system;
    modules = [
      crawl4aiModule
      crawl4aiIsolationModule
      {
        system.stateVersion = "26.11";
        smind.services.crawl4ai = {
          enable = true;
          package = crawl4aiPackage;
        };
        smind.services.crawl4ai.isolation.enable = true;
      }
    ];
  }).config;
in
assert crawl4aiConfig.systemd.services ? crawl4ai-redis;
assert !(crawl4aiConfig.systemd.services ? container-crawl4ai);
assert !(crawl4aiConfig.systemd.services ? "container@crawl4ai");
assert builtins.elem "container@crawl4ai.service" crawl4aiConfig.systemd.services.crawl4ai-isolation.requiredBy;
assert builtins.elem "container@crawl4ai.service" crawl4aiConfig.systemd.services.crawl4ai-isolation.before;
assert !(crawl4aiConfig.environment.etc ? "systemd/system/container@crawl4ai.service.d/isolation.conf");
assert !(builtins.elem "f /var/lib/crawl4ai/redis-password 0400 crawl4ai crawl4ai -" crawl4aiConfig.systemd.tmpfiles.rules);
# Building the two start scripts checks their shell syntax.
pkgs.runCommandLocal "crawl4ai-module-test" { } ''
  : ${crawl4aiConfig.systemd.services.crawl4ai.serviceConfig.ExecStart} ${crawl4aiConfig.systemd.services.crawl4ai-redis.serviceConfig.ExecStart}
  touch "$out"
''
