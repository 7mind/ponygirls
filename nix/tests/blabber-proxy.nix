# Blabber's proxy listener as the Home Manager stack renders it (smind.hm.services.agentic.blabber), run by an owned
# nginx in front of a recording stub on the backend's port (blabber-proxy-test.py): with the packaged web root, headless,
# and behind an edge that terminates TLS for a public origin. Placeholder hosts, invented values; no activation.
{ pkgs }:
let
  inherit (pkgs) lib;
  # Without flake inputs: every package is given, and a package default that is resolved fails.
  agenticServicesModule = import ../hm/agentic-services-server.nix { inputs = { }; };
  evaluate = stack: blabber: (lib.evalModules {
    specialArgs = { inherit pkgs; };
    modules = [ agenticServicesModule ./user-services-stub.nix ./agentic-services-legacy-config.nix
      # nginx in the sandbox has no certificate: the listener as it is rendered for plain HTTP.
      { smind.hm.services.agentic.host.scheme = lib.mkForce "http"; }
      { smind.hm.services.agentic = stack // {
          blabber = {
            enable = true;
            package = pkgs.hello;
            database = { jdbcUrl = "jdbc:postgresql://127.0.0.1:15434/blabber"; passwordFile = "/run/secrets/blabber-database"; readinessUnit = null; };
          } // blabber;
        }; }
    ];
  }).config;
  # `expectPage`: the mode the case is about, declared here and checked against the rendering before any request.
  case = name: expectPage: config: publicHosts: let
    agentic = config.smind.hm.services.agentic;
    rendered = config.lib.ponygirls.agenticServices.blabberConfig.value;
  in {
    inherit name expectPage publicHosts;
    proxyConfig = "${config.lib.ponygirls.agenticServices.proxyConfig}";
    inherit (agentic) stateDirectory;
    inherit (agentic.host) hostname address;
    listenerPort = agentic.ports.blabber;
    backendPort = agentic.blabber.port;
    renderedWebRoot = rendered.webRoot;
    # The module's own setting for the live socket and the long poll, and what it must exceed.
    readTimeoutSeconds = 90;
    pullMaxWaitMs = rendered.limits.pullMaxWaitMs;
    pullMaxWaitMsBound = 50000;
  };
  fixture = pkgs.lib.fileset.toSource {
    root = ../..;
    fileset = pkgs.lib.fileset.unions [ ../../scripts/ueba_fixture.py ../../scripts/ueba_fixture.mjs ../../blabber/generated/typescript ];
  };
  cases = pkgs.writeText "blabber-proxy-cases.json" (builtins.toJSON [
    (case "page" true (evaluate { } { }) [ ])
    (case "headless" false (evaluate { } { webRoot = null; }) [ ])
    (case "edge" true (evaluate { urls.blabber = "https://chat.example"; } { }) [ "chat.example" "chat.example:443" ])
  ]);
in pkgs.runCommand "blabber-proxy" {
  nativeBuildInputs = [ pkgs.python3 pkgs.nodejs_24 ];
  PYTHONPATH = "${fixture}/scripts";
  # Not NGINX: nginx reads that variable as inherited sockets.
  NGINX_EXECUTABLE = "${pkgs.nginx}/bin/nginx";
} ''
  mkdir "$out"
  python3 ${./blabber-proxy-test.py} ${cases} "$out/counts.json"
''
