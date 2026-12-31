{ lib, runCommand, callPackage, makeWrapper, python3, nodejs_24, squishLib }:
let
  sources = callPackage ./chronicle/source.nix { };
  environment = callPackage ./chronicle/sbt-environment.nix { inherit squishLib; };
in runCommand "ponygirls-dev" {
  nativeBuildInputs = [ environment.tools.graal makeWrapper python3 nodejs_24 ];
  LANG = "C.UTF-8";
  LC_ALL = "C.UTF-8";
  meta = {
    mainProgram = "ponygirls-dev";
    description = "Run the four loopback APIs on in-memory stores and synthetic models in one JVM";
    platforms = lib.platforms.linux;
  };
} ''
  cp -r ${sources.developer} source
  chmod -R u+w source
  cd source
  ${environment.setup}
  bash scripts/backend-sbt.sh developer/testFull developer/assembly
  mkdir -p "$out/bin" "$out/share/ponygirls"
  python3 ${../../scripts/junit-gate.py} --counts "$out/counts.json" developer/target/test-reports
  install -m644 developer/target/ponygirls-dev.jar "$out/share/ponygirls/"
  makeWrapper ${environment.tools.graal}/bin/java "$out/bin/ponygirls-dev" \
    --add-flags "-jar $out/share/ponygirls/ponygirls-dev.jar"
  python3 developer/tests/launcher.py "$out/bin/ponygirls-dev"
''
