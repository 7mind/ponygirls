# The JDK's secure directory streams in Chronicle's static musl image, observed in an executable built here: the probe
# chronicle/server/native-image/NativeStreamsProbe.java, built as a static musl image with the options, the dlsym
# object and the corrected JDK class of the real image (nix/pkg/chronicle/native-streams.nix, the one definition both
# take) and with the same guards of its link, then run in this build's own directory. The check fails unless the probe
# exits 0.
{ pkgs }:
let
  streams = pkgs.callPackage ../pkg/chronicle/native-streams.nix { };
  tools = pkgs.callPackage ../pkg/chronicle/toolchain.nix { };
  source = (pkgs.callPackage ../pkg/chronicle/source.nix { }).chronicleNativeStreamsProbe;
in pkgs.stdenv.mkDerivation {
  name = "chronicle-native-streams";
  src = source;
  nativeBuildInputs = [ tools.graal ];
  buildInputs = [ pkgs.zlib ];
  LANG = "C.UTF-8";
  LC_ALL = "C.UTF-8";
  dontConfigure = true;
  buildPhase = ''
    runHook preBuild
    javac -Xlint:all -Werror -d classes chronicle/server/native-image/NativeStreamsProbe.java
    threads=$NIX_BUILD_CORES
    if (( threads > 8 )); then threads=8; fi
    native-image -J-Xmx8g --parallelism="$threads" ${streams.arguments} -cp classes NativeStreamsProbe native-streams-probe
    ${streams.checkLink "native-streams-probe"}
    ./native-streams-probe "$PWD/streams" | tee probe.log
    runHook postBuild
  '';
  installPhase = ''
    install -Dm644 probe.log "$out/probe.log"
  '';
  meta.platforms = [ "x86_64-linux" ];
}
