# The primitive POSIX JNI bridge (shared/posix-jni) in Chronicle: the ONE wiring both the static image
# (nix/pkg/chronicle/native.nix) and the probe of its provider (nix/tests/chronicle-posix-link.nix) are linked with,
# and the shared library every Chronicle JVM is given (CHRONICLE_POSIX_LIBRARY, read by
# chronicle/server/src/main/scala/chronicle/posix/PosixProvider.scala on the JVM only).
#
# The image links the archive Manure ships (nix/pkg/manure/posix.nix) through the build-only feature of
# scripts/posix-jni-image.sh, compiled into a directory that is on the image builder's classpath and installed nowhere.
# The image takes these arguments beside those of native-streams.nix, whose link map (ld -Map with --cref) checkLink
# reads. It fails the build unless the archive is an input of the link and its JNI entries are the bridge's native
# methods; unless every bridge entry the link defines is defined by the archive's object and by nothing else; unless
# the image calls each entry named in `called` (then the object must be linked); and unless the executable has no
# interpreter and no NEEDED entry. ld takes the object only when the image calls an entry: an image whose code never
# reaches the bridge (the server, until a directory uses it) links none of it, so `called` names the entries a probe
# or a consumer actually calls.
{ lib, callPackage }:
let
  tools = callPackage ./toolchain.nix { };
  bridge = callPackage ../manure/posix.nix { };
  archive = "${bridge.static}/lib/libmanure_posix.a";
  object = "${archive}(posix_native.o)";
in {
  inherit bridge;
  # The JVM's library: an absolute path, the production build of the same C source.
  library = "${bridge.shared}/lib/libmanure_posix.so";
  # The directory of the archive, for a build outside Nix (chronicle/scripts/native.sh).
  staticLibraries = "${bridge.static}/lib";
  # Run in the source root: compiles the feature into the directory $1 and sets posix_jni_image_flags.
  prepare = hosted: ''
    source scripts/posix-jni-image.sh
    posix_jni_image ${tools.graal} "$PWD" ${hosted} ${bridge.static}/lib
  '';
  arguments = ''"''${posix_jni_image_flags[@]}"'';
  # Run in the source root after the link whose map is $1 produced the executable $2; $3 lists native methods the image
  # must call.
  checkLink = map: executable: called: ''
    awk '/^Cross Reference Table$/ { table = 1; next }
      table && /^Symbol / { next }
      table && /^[^ ]/ && NF >= 1 { symbol = $1; if (NF >= 2) print symbol "\t" $2; next }
      table && /^ +[^ ]/ { print symbol "\t" $1 }' ${map} > ${map}.posix-cref
    grep -qxF ${lib.escapeShellArg "LOAD ${archive}"} ${map} || { echo "posix link: ${archive} is not an input of the link" >&2; exit 1; }
    defined=$(nm -g --defined-only ${archive} | awk '$3 ~ /^Java_manure_storage_PosixNative_/ { print $3 }' | sort -u)
    declared=$(sed -nE 's/.* native [^(]* ([A-Za-z0-9]+)\(.*/Java_manure_storage_PosixNative_\1/p' \
      shared/posix-jni/src/main/java/manure/storage/PosixNative.java | sort -u)
    [[ -n $defined && $defined == "$declared" ]] || { echo "posix link: the archive's JNI entries are not the bridge's native methods" >&2; exit 1; }
    linked=()
    for symbol in $defined; do
      files=$(awk -F '\t' -v s="$symbol" '$1 == s { print $2 }' ${map}.posix-cref)
      if [[ -n $files ]]; then
        [[ $(head -n 1 <<< "$files") == ${lib.escapeShellArg object} ]] || {
          echo "posix link: $symbol is not defined by ${object}: $files" >&2; exit 1; }
        linked+=("$symbol")
      fi
    done
    for method in ${lib.escapeShellArgs called}; do
      files=$(awk -F '\t' -v s="Java_manure_storage_PosixNative_$method" '$1 == s { print $2 }' ${map}.posix-cref)
      [[ $(head -n 1 <<< "$files") == ${lib.escapeShellArg object} && $(wc -l <<< "$files") -ge 2 ]] || {
        echo "posix link: the image does not call $method in ${object}: $files" >&2; exit 1; }
    done
    readelf -lW ${executable} > ${map}.posix-segments
    readelf -dW ${executable} > ${map}.posix-dynamic
    if grep -E '^ +INTERP ' ${map}.posix-segments || grep -E '\(NEEDED\)' ${map}.posix-dynamic; then
      echo "posix link: ${executable} has an interpreter or a NEEDED entry" >&2; exit 1; fi
    echo "posix link: ${archive} is an input; ''${#linked[@]} of $(wc -w <<< "$defined") bridge entries are linked from ${object}: ''${linked[*]}"
    echo "posix link: the image calls ${if called == [ ] then "none required" else toString called}"
    echo "posix link: ${executable} has no INTERP program header and no NEEDED entry"
  '';
}
