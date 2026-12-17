# Chronicle's POSIX provider (chronicle/server/src/main/scala/chronicle/posix/PosixProvider.scala) on both runtimes,
# through the probe chronicle/server/native-image/ChroniclePosixProbe.java compiled against Chronicle's assembly (the
# package's offline assembly of the server's source):
#   1. a static musl image of the probe and the assembly, built with the real image's options and bridge wiring
#      (image-options.nix, posix-link.nix) and the same guard of its link; only the entry and the probe's classes differ.
#      Run in this build's own directories without CHRONICLE_POSIX_LIBRARY and with it naming an unusable file, it must
#      take the linked bridge and use it; the image must not hold the variable's name.
#   2. fresh JVMs on the same assembly: the production library (posix-link.nix) is given out on the first use and mapped
#      only then; an unset variable, a relative path, a missing file, a file that is no library and a library that is not
#      the bridge are each refused with their own case, only when the provider is asked.
# This proves callable linkage of the provider in an image, not the server's use of the bridge, which the server's own
# link guard (nix/pkg/chronicle/native.nix) and chronicle-posix-native cover.
{ pkgs, squishLib }:
let
  imageOptions = pkgs.callPackage ../pkg/chronicle/image-options.nix { };
  posix = pkgs.callPackage ../pkg/chronicle/posix-link.nix { };
  tools = pkgs.callPackage ../pkg/chronicle/toolchain.nix { };
  assembly = (pkgs.callPackage ../pkg/chronicle/server.nix { inherit squishLib; }).offlineAssemblyCheck;
  source = (pkgs.callPackage ../pkg/chronicle/source.nix { }).chroniclePosixProbe;
in pkgs.stdenv.mkDerivation {
  name = "chronicle-posix-link";
  src = source;
  nativeBuildInputs = [ tools.graal ];
  buildInputs = [ pkgs.zlib ];
  LANG = "C.UTF-8";
  LC_ALL = "C.UTF-8";
  dontConfigure = true;
  buildPhase = ''
    runHook preBuild
    jar=${assembly}/chronicle-server.jar
    javac -Xlint:all -Werror -cp "$jar" -d probe chronicle/server/native-image/ChroniclePosixProbe.java
    unset CHRONICLE_POSIX_LIBRARY
    mkdir runs
    # Runs the probe as `recorded NAME COMMAND...` in an empty directory of its own: stdout to runs/NAME.out, which must
    # hold one PASS line, and stderr to runs/NAME.err. `run` also requires that stderr is empty.
    recorded() {
      local name=$1; shift
      mkdir "runs/$name.dir"
      (cd "runs/$name.dir" && "$@") > "runs/$name.out" 2> "runs/$name.err" || {
        echo "chronicle-posix-link: $name failed" >&2; cat "runs/$name.out" "runs/$name.err" >&2; exit 1; }
      [[ $(grep -c '^PASS ChroniclePosixProbe ' "runs/$name.out") == 1 ]] || {
        echo "chronicle-posix-link: $name did not pass" >&2; cat "runs/$name.out" "runs/$name.err" >&2; exit 1; }
      cat "runs/$name.out" "runs/$name.err"
    }
    run() {
      recorded "$@"
      [[ ! -s "runs/$1.err" ]] || { echo "chronicle-posix-link: $1 wrote to stderr" >&2; exit 1; }
    }
    printf 'not a library\n' > unusable

    # 1. The image.
    ${posix.prepare "hosted-feature"}
    threads=$NIX_BUILD_CORES
    if (( threads > 8 )); then threads=8; fi
    native-image -J-Xmx8g --parallelism="$threads" ${imageOptions.arguments} ${posix.arguments} \
      -cp "$jar:hosted-feature:probe" ChroniclePosixProbe chronicle-posix-probe
    # The provider calls check and the five linkage witnesses, the probe openRootSearch, stat, statAt, readEntries, close.
    ${posix.checkLink "$NIX_BUILD_TOP/native-link.map" "chronicle-posix-probe" [ "check" "stat" "statAt" "linkNew" "readEntries" "openRootSearch" "close" ]}
    if grep -qa CHRONICLE_POSIX_LIBRARY chronicle-posix-probe; then
      echo 'chronicle-posix-link: the image holds the name of the JVM variable' >&2; exit 1; fi
    image=$PWD/chronicle-posix-probe
    run image-unset "$image" acquire-linked "$PWD/runs/image-unset.dir"
    run image-unusable env CHRONICLE_POSIX_LIBRARY="$PWD/unusable" "$image" acquire-linked "$PWD/runs/image-unusable.dir"

    # 2. The JVM.
    jvm=(java --enable-native-access=ALL-UNNAMED -cp "$jar:$PWD/probe" ChroniclePosixProbe)
    run jvm-library env CHRONICLE_POSIX_LIBRARY=${posix.library} "''${jvm[@]}" acquire-shared "$PWD/runs/jvm-library.dir" ${posix.library}
    run jvm-unset "''${jvm[@]}" refuse Unset
    run jvm-relative env CHRONICLE_POSIX_LIBRARY=lib/libmanure_posix.so "''${jvm[@]}" refuse Relative
    run jvm-missing env CHRONICLE_POSIX_LIBRARY="$PWD/absent/libmanure_posix.so" "''${jvm[@]}" refuse Missing
    # The JVM warns on stderr of its own about a file that declares no non-executable stack before it fails to load it.
    recorded jvm-no-library env CHRONICLE_POSIX_LIBRARY="$PWD/unusable" "''${jvm[@]}" refuse Unloadable
    run jvm-other-library env CHRONICLE_POSIX_LIBRARY=${pkgs.zlib}/lib/libz.so "''${jvm[@]}" refuse Unloadable
    # A child started with fixed arguments inherits the path but not the option: the JDK warns about the first load, which
    # works.
    recorded jvm-library-without-option env CHRONICLE_POSIX_LIBRARY=${posix.library} \
      java -cp "$jar:$PWD/probe" ChroniclePosixProbe acquire-shared "$PWD/runs/jvm-library-without-option.dir" ${posix.library}
    runHook postBuild
  '';
  installPhase = ''
    mkdir -p "$out"
    cp runs/*.out runs/*.err "$out/"
    cp "$NIX_BUILD_TOP/native-link.map.posix-segments" "$out/elf-program-headers.txt"
    cp "$NIX_BUILD_TOP/native-link.map.posix-dynamic" "$out/elf-dynamic.txt"
  '';
  meta.platforms = [ "x86_64-linux" ];
}
