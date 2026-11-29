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
  # The measurement of the native password sign-in (design section 14, item 25): the packaged executable's native artifact,
  # built for the packaging's default CPU target (nix/pkg/services/native-cpu-target.nix: x86-64 level 3 with the SHA
  # extensions), and the same artifact built through the packaging's cpuTarget parameter for the oldest baseline
  # (`-march=compatibility`, the target before decision Q242): the two derivations differ in that parameter only. The
  # list of the toolchain's baselines and their features is kept for the measurement's journal.
  cpuTargets = import ../../nix/pkg/services/native-cpu-target.nix { inherit lib; };
  packagedArtifact = flake.packages.${system}.blabber.nativeArtifact;
  oldestArtifact = assert packagedArtifact.cpuTarget != cpuTargets.compatibility;
    packagedArtifact.override { cpuTarget = cpuTargets.compatibility; };
  graal = lib.head packagedArtifact.nativeBuildInputs;
  marchList = assert lib.hasPrefix "graalvm" (lib.getName graal);
    pkgs.runCommand "native-image-march-list" { nativeBuildInputs = [ graal ]; } "native-image -march=list > $out";
in pkgs.writeText "blabber-integration-tools.json" (builtins.toJSON {
  blabber = "${flake.packages.${system}.blabber}";
  # Part C's measurement: the packaged executable's artifact and the one built for the oldest baseline.
  baseline = {
    packaged = packagedArtifact.cpuTarget // { artifact = "${packagedArtifact}"; };
    measured = oldestArtifact.cpuTarget // { artifact = "${oldestArtifact}"; };
    marchList = "${marchList}";
  };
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
