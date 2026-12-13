{ pkgs, nixpkgs, crawl4aiModule, crawl4aiIsolationModule, crawl4aiPackage }:
let
  inherit (nixpkgs) lib;
  system = pkgs.stdenv.hostPlatform.system;
  mkConfig = isolation:
    (nixpkgs.lib.nixosSystem {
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
          smind.services.crawl4ai.isolation = { enable = true; } // isolation;
        }
      ];
    }).config;
  crawl4aiConfig = mkConfig { };
  rulesOf = config: builtins.readFile (lib.last (lib.splitString " " config.systemd.services.crawl4ai-isolation.serviceConfig.ExecStart));
  lineIndex = predicate: lines: lib.lists.findFirstIndex predicate (-1) lines;
  customRules = lib.splitString "\n" (rulesOf (mkConfig {
    allowedDestinations = [ "10.0.0.5" ];
    deniedDestinations = [ "10.0.0.0/8" ];
  }));
  emptyRules = rulesOf (mkConfig {
    allowedDestinations = [ ];
    deniedDestinations = [ ];
  });
  # The option value is a lazy list, so its elements have to be forced for
  # the element type check to run.
  invalidDestination = builtins.tryEval (
    builtins.deepSeq (mkConfig { allowedDestinations = [ "10.0.0.256" ]; }).smind.services.crawl4ai.isolation.allowedDestinations true
  );
in
# An allowed destination is accepted before the deny rule that covers it, or
# the exception has no effect.
assert lineIndex (line: lib.hasInfix "10.0.0.5 } accept" line) customRules
  < lineIndex (line: lib.hasInfix "10.0.0.0/8 } drop" line) customRules;
# nft rejects an empty anonymous set, so an empty list emits no rule at all.
assert !(lib.hasInfix "ip daddr" emptyRules);
# A malformed destination is refused when the configuration is evaluated,
# not when the filter is loaded on the host.
assert !invalidDestination.success;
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
