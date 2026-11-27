{ lib, callPackage, runCommand, squishLib }:
let
  nativeArtifact = callPackage ../services/native.nix { inherit squishLib; service = "blabber"; };
in runCommand "blabber-0.1.0" {
  pname = "blabber";
  version = "0.1.0";
  passthru = { inherit nativeArtifact; runtimeSource = nativeArtifact.runtimeSource; };
  meta = { description = "Native Scala Blabber server (headless: the executable alone)"; mainProgram = "blabber-server"; platforms = [ "x86_64-linux" ]; license = lib.licenses.mit; };
} ''
  mkdir -p "$out/bin"
  ln -s ${nativeArtifact}/libexec/blabber-server "$out/bin/blabber-server"
''
