{ lib, callPackage, runCommand, squishLib, stdenv,
  # The CPU target of the native executable (../services/native-cpu-target.nix); the default is the decision's (Q242).
  cpuTarget ? (import ../services/native-cpu-target.nix { inherit lib; }).defaultFor stdenv.hostPlatform }:
let
  nativeArtifact = callPackage ../services/native.nix { inherit squishLib; service = "blabber"; inherit cpuTarget; };
  web = callPackage ./web.nix { };
in runCommand "blabber-0.1.0" {
  pname = "blabber";
  version = "0.1.0";
  passthru = { inherit nativeArtifact web; runtimeSource = nativeArtifact.runtimeSource; inherit (nativeArtifact) cpuTarget; };
  meta = { description = "Native Scala Blabber server and its dashboard"; mainProgram = "blabber-server"; platforms = [ "x86_64-linux" ]; license = lib.licenses.mit; };
} ''
  mkdir -p "$out/bin" "$out/share/blabber"
  ln -s ${nativeArtifact}/libexec/blabber-server "$out/bin/blabber-server"
  ln -s ${web}/share/blabber/web "$out/share/blabber/web"
''
