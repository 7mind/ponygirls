# cpuTarget: { march; features; }, the CPU target of the executable (./native-cpu-target.nix): checked at evaluation.
{ lib, stdenv, callPackage, zlib, squishLib, service, cpuTarget }:
assert builtins.elem service [ "haystack" "manure" "blabber" ];
let
  cpuFlags = (import ./native-cpu-target.nix { inherit lib; }).flagsFor stdenv.hostPlatform cpuTarget;
  environment = callPackage ../chronicle/sbt-environment.nix { inherit squishLib; };
  sources = callPackage ../chronicle/source.nix { };
  project = "${service}Server";
  jar = {
    haystack = "haystack/server/target/haystack-server.jar";
    manure = "manure/backend/target/manure-server.jar";
    blabber = "blabber/server/target/blabber-server.jar";
  }.${service};
  bridge = callPackage ../manure/posix.nix { };
in stdenv.mkDerivation {
  pname = "${service}-native-artifact";
  version = "0.1.0";
  src = sources."${service}Server";
  nativeBuildInputs = [ environment.tools.graal ];
  buildInputs = [ zlib ];
  LANG = "C.UTF-8";
  LC_ALL = "C.UTF-8";
  dontConfigure = true;
  buildPhase = ''
    runHook preBuild
    ${lib.optionalString (service == "manure") ''
      # Both inputs belong to the service owner; never package a silently stale
      # migration copy. This guard precedes assembly and native compilation.
      cmp manure/migration/schema.sql manure/backend/src/main/resources/manure-schema.sql
    ''}
    # Exact filtered input bytes BEFORE compilation creates target/hosted files.
    find . -type f -print0 | sort -z | xargs -0 sha256sum > ../compiled-inputs.sha256
    ${environment.setup}
    read -r -a sbtJavaOpts <<< "$SBT_JAVA_OPTS"
    java "''${sbtJavaOpts[@]}" -jar ${environment.tools.launcher} ${project}/assembly
    threads=$NIX_BUILD_CORES
    if (( threads > 8 )); then threads=8; fi
    ${lib.optionalString (service == "manure") ''
      # The hosted feature is build-only. Production classes use only the JDK;
      # this is the proven POSIX seam, not a JVM/legacy Python fallback.
      source scripts/posix-jni-image.sh
      posix_jni_image "$JAVA_HOME" "$PWD" hosted-feature ${bridge.static}/lib
    ''}
    native-image -J-Xmx24g --parallelism="$threads" --no-fallback ${lib.escapeShellArgs cpuFlags} \
      --enable-url-protocols=http,https --enable-all-security-services \
      '-H:IncludeResources=.*\.sql|org/postgresql/.*|META-INF/services/.*' \
      --initialize-at-run-time=org.postgresql.Driver,org.postgresql.util.SharedTimer,org.postgresql.core.v3.AuthenticationPluginManager,org.postgresql.ssl.LibPQFactory \
      ${lib.escapeShellArgs environment.tools.nativeImageFlags} \
      ${lib.optionalString (service == "manure") ''
        "''${posix_jni_image_flags[@]}" \
        -H:NativeLinkerOption=-Xlinker "-H:NativeLinkerOption=-Map=$PWD/../manure-link.map" \
      ''} \
      -cp ${jar}${lib.optionalString (service == "manure") ":hosted-feature"} ${service}.Main ${service}-server
    ${lib.optionalString (service == "manure") ''
      # The real link, before native-image strips the executable (the map is not installed): the produced archive's
      # object is linked, and every JNI entry it defines, the same set as the bridge's native methods, is defined here.
      grep -q 'libmanure_posix\.a(posix_native\.o)' ../manure-link.map
      defined=$(nm -g --defined-only ${bridge.static}/lib/libmanure_posix.a | awk '$3 ~ /^Java_manure_storage_PosixNative_/ {print $3}' | sort -u)
      declared=$(sed -nE 's/.* native [^(]* ([A-Za-z0-9]+)\(.*/Java_manure_storage_PosixNative_\1/p' shared/posix-jni/src/main/java/manure/storage/PosixNative.java | sort -u)
      [[ -n $defined && $defined == "$declared" ]] || { echo 'bridge archive and native methods disagree' >&2; exit 1; }
      for symbol in $defined; do
        grep -Eq "[[:space:]]$symbol\$" ../manure-link.map || { echo "not in the Manure link: $symbol" >&2; exit 1; }
        echo "manure link defines $symbol"
      done
    ''}
    runHook postBuild
  '';
  installPhase = ''
    install -Dm755 ${service}-server "$out/libexec/${service}-server"
    install -Dm644 ../compiled-inputs.sha256 "$out/share/${service}/compiled-inputs-full.sha256"
    install -Dm644 ../compiled-inputs.sha256 "$out/share/${service}/compiled-inputs.sha256"
    printf '%s\n' '${sources."${service}Server"}' > "$out/share/${service}/runtime-source"
    printf '%s\n' '${environment.tools.graal}' > "$out/share/${service}/toolchain"
  '';
  passthru = { runtimeSource = sources."${service}Server"; inherit project jar cpuTarget; };
  meta = { description = "${service} static-musl Scala server (native-runtime acceptance is a separate required check)"; platforms = [ "x86_64-linux" ]; license = lib.licenses.mit; };
}
