# What the Home Manager server module renders for one run of the integration driver: the stack's module
# (nix/hm/agentic-services-server.nix) evaluated with the run's settings (its state directory, the ports it found free,
# the owned database, its accounts), as nix/tests/blabber-hm-server.nix and blabber-proxy.nix evaluate it, but with the
# packaged Blabber of the flake. The result is one JSON file: the commands of the units the driver runs itself (the
# shared setup, Blabber's setup, migrate and serve, the proxy) and the rendered files. Nothing is activated.
#
# Part B: the Blabber client module (nix/hm/blabber.nix) evaluated once per client slot of the run (a Pi session's agent
# directory and token file): the `blabber.json` it writes there, with the proxy's origin as the endpoint. Its own
# assertions must pass. The options it reads from the rest of the Home Manager configuration (Pi's agent directory,
# dev.llm.enable, the yolo launcher's shared Pi files and validated variables) are declared by a stub with the values
# of a configuration that enables it; the file it writes is the module's own.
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
  # The stack with Blabber's options `blabber`; rendered twice: as the run's settings say, and (part C, search by meaning)
  # with the run's scripted embedding endpoint as `retrieval.embedding`.
  stack = blabber: (lib.evalModules {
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
        blabber = blabber // { enable = true; package = flake.packages.${system}.blabber; };
      };
    } ];
  }).config;
  config = stack run.blabber;
  semanticConfig = stack (lib.recursiveUpdate run.blabber { retrieval = run.semanticRetrieval; });
  failed = map (assertion: assertion.message) (lib.filter (assertion: !assertion.assertion)
    (config.assertions ++ semanticConfig.assertions ++ lib.concatMap (client: client.assertions) clients));
  clientStub = { lib, ... }: {
    options.assertions = lib.mkOption { type = lib.types.listOf lib.types.attrs; default = [ ]; };
    options.home.file = lib.mkOption { type = lib.types.attrsOf lib.types.anything; default = { }; };
    options.programs.pi.configDir = lib.mkOption { type = lib.types.str; };
    options.smind.hm.dev.llm.enable = lib.mkOption { type = lib.types.bool; default = true; };
    options.smind.hm.dev.llm.yolo.piSharedAssets = lib.mkOption { type = lib.types.listOf lib.types.str; default = [ "blabber.json" ]; };
    options.smind.hm.dev.llm.yolo.validatedSessionVariables = lib.mkOption { type = lib.types.attrsOf lib.types.str; default = { }; };
  };
  clients = map (slot: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ ../../nix/hm/blabber.nix clientStub {
      programs.pi.configDir = slot.agentDir;
      smind.hm.dev.llm.blabber = { enable = true; url = run.clientEndpoint; tokenFile = slot.tokenFile; };
    } ];
  }).config) run.clientSlots;
  unitOf = rendering: name: rendering.systemd.user.services."${run.unitPrefix}-${name}".Service;
  unit = unitOf config;
  rendered = config.lib.ponygirls.agenticServices;
  blabberUnits = rendering: let of = unitOf rendering; in {
    blabberSetup = { start = "${(of "blabber-setup").ExecStart}"; };
    blabberMigrate = { pre = (of "blabber-migrate").ExecStartPre; start = (of "blabber-migrate").ExecStart; };
    blabber = { pre = (of "blabber").ExecStartPre; start = (of "blabber").ExecStart; };
  };
in
  if failed != [ ] then throw "the module refuses the run's settings: ${lib.concatStringsSep "; " failed}" else
  pkgs.writeText "blabber-integration-rendering.json" (builtins.toJSON {
    proxyConfig = "${rendered.proxyConfig}";
    blabberConfig = "${rendered.blabberConfig}";
    package = "${flake.packages.${system}.blabber}";
    webRoot = rendered.blabberConfig.value.webRoot;
    clients = lib.zipListsWith (slot: client: { inherit (slot) agentDir tokenFile; settingsPath = "${slot.agentDir}/blabber.json"; settingsText = client.home.file."${slot.agentDir}/blabber.json".text; }) run.clientSlots clients;
    units = blabberUnits config // {
      servicesSetup = { start = "${(unit "services-setup").ExecStart}"; };
      servicesProxy = { start = (unit "services-proxy").ExecStart; };
    };
    semantic = { blabberConfig = "${semanticConfig.lib.ponygirls.agenticServices.blabberConfig}"; units = blabberUnits semanticConfig; };
  })
