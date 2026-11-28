# The integration driver's tools (blabber/integration/README.md): the packaged Blabber as the flake builds it, the
# dashboard's locked npm dependencies (Playwright's client), pinned Chromium, Node, PostgreSQL with the provider's
# fixture (nix/tests/with-owned-postgres.py and its environment), tcpdump for the heartbeat's control frames. Nothing
# here is deployed or activated. Built by run.sh with `nix build --impure --file`, one JSON file of store paths.
{ root }:
let
  flake = builtins.getFlake (toString root);
  system = "x86_64-linux";
  pkgs = import flake.inputs.nixpkgs { inherit system; };
  inherit (pkgs) lib;
  web = ../web;
  nodeModules = pkgs.buildNpmPackage {
    pname = "blabber-integration-node-modules";
    version = "0.1.0";
    src = lib.fileset.toSource { root = web; fileset = lib.fileset.unions [ (web + "/package.json") (web + "/package-lock.json") ]; };
    nodejs = pkgs.nodejs_24;
    npmDeps = pkgs.callPackage ../../nix/pkg/blabber/web-dependencies.nix { };
    dontNpmBuild = true;
    # A directory named node_modules, so that a package resolves its siblings (TypeScript its native compiler).
    installPhase = "mkdir $out && cp -r node_modules $out/";
    dontFixup = true;
  };
  postgres = import ../../nix/tests/owned-postgres-environment.nix { inherit pkgs; };
in pkgs.writeText "blabber-integration-tools.json" (builtins.toJSON {
  blabber = "${flake.packages.${system}.blabber}";
  # Part B: the flake's Pi and its packaged extensions (ponygirls-blabber among them); tmux for the interface in a terminal.
  pi = "${flake.packages.${system}.pi-coding-agent}/bin/pi";
  piExtensions = "${flake.packages.${system}.ponygirls-pi-extensions}";
  tmux = "${pkgs.tmux}/bin/tmux";
  nodeModules = "${nodeModules}/node_modules";
  node = "${pkgs.nodejs_24}/bin/node";
  python = "${pkgs.python3}/bin/python3";
  tcpdump = "${pkgs.tcpdump}/bin/tcpdump";
  ip = "${pkgs.iproute2}/bin/ip";
  unshare = "${pkgs.util-linux}/bin/unshare";
  browsers = "${pkgs.playwright-driver.browsers}";
  fonts = "${pkgs.makeFontsConf { fontDirectories = [ pkgs.dejavu_fonts ]; }}";
  withOwnedPostgres = "${../../nix/tests/with-owned-postgres.py}";
  inherit postgres;
})
