{ lib, callPackage, runCommandCC, symlinkJoin, zlib, squishLib }:
let
  tools = callPackage ../chronicle/toolchain.nix { };
  tsnet = callPackage ./tsnet.nix { };
  web = callPackage ./web.nix { };
  jars = callPackage ./jars.nix { inherit squishLib tools web; };
  nativeArtifact = runCommandCC "reins-native-artifact" {
    nativeBuildInputs = [ tools.graal ];
    buildInputs = [ zlib ];
    LANG = "C.UTF-8";
    LC_ALL = "C.UTF-8";
  } ''
    export HOME="$TMPDIR"
    mkdir -p "$out/bin"
    bash ${../../../reins/scripts/native.sh} ${jars}/lib "$out/bin/reins-server"
  '';
in symlinkJoin {
  pname = "reins";
  version = "0.1.0";
  paths = [ nativeArtifact tsnet ];
  disallowedRequisites = [ tools.graal jars ];
  passthru = { inherit nativeArtifact jars web; };
  meta = {
    description = "Reins native Pi relay with embedded web client and tsnet gateway";
    mainProgram = "reins-server";
    platforms = [ "x86_64-linux" ];
    license = lib.licenses.mit;
  };
}
