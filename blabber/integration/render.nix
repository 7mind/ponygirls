# What the Home Manager server module renders for one run of the integration driver: the stack's module
# (nix/hm/agentic-services-server.nix) evaluated with the run's settings (its state directory, the ports it found free,
# the owned database, its accounts), as nix/tests/blabber-hm-server.nix and blabber-proxy.nix evaluate it, but with the
# packaged Blabber of the flake. The result is one JSON file: the commands of the units the driver runs itself (the
# shared setup, Blabber's setup, migrate and serve, the proxy) and the rendered files. Nothing is activated.
{ root, settingsFile }:
let
  flake = builtins.getFlake (toString root);
  system = "x86_64-linux";
  pkgs = import flake.inputs.nixpkgs { inherit system; };
  inherit (pkgs) lib;
  run = builtins.fromJSON (builtins.readFile settingsFile);
  # Without flake inputs, as the module's checks evaluate it: every package used is given, a default that would be
  # resolved fails.
  agenticServicesModule = import ../../nix/hm/agentic-services-server.nix { inputs = { }; };
  config = (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ agenticServicesModule ../../nix/tests/user-services-stub.nix {
      home.homeDirectory = run.home;
      smind.hm.services.agentic = {
        enable = true;
        unitPrefix = run.unitPrefix;
        stateDirectory = run.stateDirectory;
        host = { hostname = run.hostname; address = "127.0.0.1"; scheme = "http"; loopbackAlias = false; };
        ports = run.ports;
        haystack.enable = false;
        manure.enable = false;
        static.enable = false;
        searxng.port = run.unusedBackendPorts.searxng;
        # The stack's crawler is not started by the driver; the module requires its token path all the same.
        crawl4ai = { port = run.unusedBackendPorts.crawl4ai; redisPort = run.unusedBackendPorts.redis; tokenFile = "${run.stateDirectory}/crawl4ai-not-started.token"; };
        blabber = run.blabber // { enable = true; package = flake.packages.${system}.blabber; };
      };
    } ];
  }).config;
  failed = map (assertion: assertion.message) (lib.filter (assertion: !assertion.assertion) config.assertions);
  units = config.systemd.user.services;
  unit = name: units."${run.unitPrefix}-${name}".Service;
  rendered = config.lib.ponygirls.agenticServices;
in
  if failed != [ ] then throw "the module refuses the run's settings: ${lib.concatStringsSep "; " failed}" else
  pkgs.writeText "blabber-integration-rendering.json" (builtins.toJSON {
    proxyConfig = "${rendered.proxyConfig}";
    blabberConfig = "${rendered.blabberConfig}";
    package = "${flake.packages.${system}.blabber}";
    webRoot = rendered.blabberConfig.value.webRoot;
    units = {
      servicesSetup = { start = "${(unit "services-setup").ExecStart}"; };
      blabberSetup = { start = "${(unit "blabber-setup").ExecStart}"; };
      blabberMigrate = { pre = (unit "blabber-migrate").ExecStartPre; start = (unit "blabber-migrate").ExecStart; };
      blabber = { pre = (unit "blabber").ExecStartPre; start = (unit "blabber").ExecStart; };
      servicesProxy = { start = (unit "services-proxy").ExecStart; };
    };
  })
