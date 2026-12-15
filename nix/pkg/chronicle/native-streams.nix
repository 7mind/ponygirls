# The JDK's secure directory streams in Chronicle's static musl image: the ONE definition both the image
# (nix/pkg/chronicle/native.nix) and the probe of its streams (nix/tests/chronicle-native-streams.nix) are built with.
#
# In a static musl executable the JDK's libnio finds none of the descriptor-relative functions it looks up through
# dlsym, so Files.newDirectoryStream never returns a SecureDirectoryStream, which Chronicle's file root and its transfer
# command require. The image is therefore linked with -Wl,--wrap=dlsym and the object of static-dlsym.nix, which
# answers those lookups. That makes UnixSecureDirectoryStream reachable, whose newDirectoryStream(Path, LinkOption...)
# in the audited release closes the wrong descriptor when the child is not a directory: the image takes that class,
# corrected by chronicle/server/native-image/UnixSecureDirectoryStream.patch, through --patch-module of the image
# builder (the builder compiles the JDK classes it runs with into the image).
#
# Guards, each failing the build: the Graal release is the audited one; the audited libnio looks up, with the default
# handle, exactly the names the object answers and the two it leaves to musl on purpose (`unanswered`); the class the
# correction applies to is the audited one (its digest); and after the link (checkLink) the image takes dlsym from the
# object, the JDK's capability lookups call the object, and the executable is static. The link map that the last guard
# reads stays in the build directory.
{ lib, callPackage }:
let
  tools = callPackage ./toolchain.nix { };
  sources = callPackage ./source.nix { };
  staticDlsym = callPackage ./static-dlsym.nix { };
  audited = tools.auditedPkgs;
  # The release the object, the lookups and the corrected class were audited against.
  auditedGraalRelease = "25.5.5.0.3";
  # sha256 of java.base/sun/nio/fs/UnixSecureDirectoryStream.java in that release's lib/src.zip.
  auditedClassSource = "6c9557610d6fad8912d52f3e97ee3b6667101adb56b483276f2708018733b3c1";
  # Looked up by the audited libnio with the default handle and NOT answered (static_dlsym.c says why).
  unanswered = [ "statx" "copy_file_range" ];
  # The audited release's JDK libraries for static musl images.
  jdkStatic = "${tools.graal}/lib/static/linux-amd64/musl";
  objectPath = "${staticDlsym}/lib/${staticDlsym.object}";
  releaseGuard = ''
    grep -qx 'GRAALVM_VERSION="${auditedGraalRelease}"' ${tools.graal}/release || {
      echo "native streams: the audited Graal CE ${auditedGraalRelease} is required, not $(grep GRAALVM_VERSION ${tools.graal}/release)" >&2
      exit 1; }
  '';
  # The labels of the string literals that the calls of $1 in the object file $2 pass as their second argument (%rsi),
  # one a line, read from the relocations of its code. A call whose second argument the reading cannot establish, or
  # with $3 = 1 whose first argument (%rdi) it cannot establish as zero (the default handle), is printed as
  # "unresolved".
  calls = ''
    calls() {
      objdump -dr --no-show-raw-insn "$2" | awk -v callee="$1" -v handle="$3" '
        /^[0-9a-f]+ <[^>]*>:$/ { zero = 0; label = ""; lea = 0; called = 0; next }
        /^\t+[0-9a-f]+: R_X86_64_/ {
          if (lea && $2 == "R_X86_64_PC32") label = $3
          else if (called && $2 == "R_X86_64_PLT32" && $3 == callee "-0x4")
            print ((handle && !czero) || clabel == "" ? "unresolved" : clabel)
          lea = 0; called = 0; next }
        /^ +[0-9a-f]+:\t/ {
          ins = $0; sub(/ +#.*/, "", ins); lea = 0; called = 0
          if (ins ~ /\tcall /) { called = 1; czero = zero; clabel = label; zero = 0; label = ""; next }
          if (ins ~ /\txor +%edi,%edi$/) zero = 1
          else if (ins ~ /,%(rdi|edi|di|dil)$/ || ins ~ /\tpop +%rdi$/) zero = 0
          if (ins ~ /\tlea +0x0\(%rip\),%rsi$/) { lea = 1; label = "" }
          else if (ins ~ /,%(rsi|esi|si|sil)$/ || ins ~ /\tpop +%rsi$/) label = "" }'
    }
    # The string a label of `calls` in the object file $1 refers to.
    string_at() {
      local symbol=''${2%[-+]0x*} value section
      read -r value section < <(objdump -t "$1" | awk -v s="$symbol" '$NF == s { print $1, $(NF - 2); exit }')
      objcopy -O binary --only-section="$section" "$1" section.bin
      tail -c +$(( 16#$value ''${2#"$symbol"} + 4 + 1 )) section.bin | tr '\0' '\n' | sed -n 1p
    }
    names_called() {
      calls "$@" > labels
      if grep -qx unresolved labels; then echo "native streams: a call of $1 in $2 the guard cannot read" >&2; exit 1; fi
      while read -r label; do string_at "$2" "$label"; done < labels
    }
  '';
  audit = audited.stdenv.mkDerivation {
    name = "chronicle-native-streams-audit";
    dontUnpack = true;
    buildPhase = ''
      runHook preBuild
      ${releaseGuard}
      ${calls}
      mkdir libnio
      (cd libnio && ar x ${jdkStatic}/libnio.a)
      for member in libnio/*.o; do
        names_called dlsym "$member" 1 | sed "s|^|$(basename "$member") |"
      done > libnio-lookups
      names_called strcmp ${objectPath} 0 > answered
      cut -d' ' -f2 libnio-lookups | sort -u > looked-up
      { cat answered; printf '%s\n' ${lib.escapeShellArgs unanswered}; } | sort > declared
      if [[ -n $(uniq -d declared) || ! -s answered ]] || ! cmp -s looked-up declared; then
        echo "native streams: the audited libnio looks up, with the default handle:" >&2; cat libnio-lookups >&2
        echo "the object answers: $(tr '\n' ' ' < answered); left to musl: ${toString unanswered}" >&2
        exit 1
      fi
      runHook postBuild
    '';
    installPhase = ''
      install -Dm644 libnio-lookups "$out/libnio-lookups"
      install -Dm644 answered "$out/answered"
    '';
  };
  corrected = audited.stdenv.mkDerivation {
    name = "chronicle-jdk-unix-secure-directory-stream";
    src = sources.chronicleJdkCorrection;
    nativeBuildInputs = [ tools.graal audited.unzip ];
    dontConfigure = true;
    buildPhase = ''
      runHook preBuild
      ${releaseGuard}
      unzip -q ${tools.graal}/lib/src.zip java.base/sun/nio/fs/UnixSecureDirectoryStream.java
      echo '${auditedClassSource}  java.base/sun/nio/fs/UnixSecureDirectoryStream.java' | sha256sum -c -
      patch -p1 -F0 --no-backup-if-mismatch < chronicle/server/native-image/UnixSecureDirectoryStream.patch
      javac -XDstringConcat=inline -Xlint:all -Werror --patch-module java.base=java.base -d classes \
        java.base/sun/nio/fs/UnixSecureDirectoryStream.java
      runHook postBuild
    '';
    installPhase = ''
      cp -r classes "$out"
    '';
  };
  options = [ "--no-fallback" "-march=compatibility" "--enable-url-protocols=http,https"
    "-H:IncludeResources=.*\\.sql|org/postgresql/.*|META-INF/services/.*" ] ++ tools.nativeImageFlags
    ++ [ "-J--patch-module=java.base=${corrected}" "-H:NativeLinkerOption=-Wl,--wrap=dlsym" "-H:NativeLinkerOption=${objectPath}" ];
in {
  inherit options staticDlsym corrected audit;
  # The options as arguments of native-image in a build script, with the link map checkLink reads.
  arguments = ''${lib.escapeShellArgs options} "-H:NativeLinkerOption=-Wl,-Map=$NIX_BUILD_TOP/native-link.map,--cref"'';
  # Fails the build unless the image just linked to the executable $1 takes dlsym as the guards above say.
  checkLink = executable: ''
    ${staticDlsym.linkedThrough objectPath [ ]}
    linked_through "$NIX_BUILD_TOP/native-link.map" ${executable} > "$NIX_BUILD_TOP/native-link.callers"
    grep -qxF ${lib.escapeShellArg "${jdkStatic}/libnio.a(UnixNativeDispatcher.o)"} "$NIX_BUILD_TOP/native-link.callers" || {
      echo "link guard: the JDK's capability lookups do not call the object; callers of __wrap_dlsym:" >&2
      cat "$NIX_BUILD_TOP/native-link.callers" >&2; exit 1; }
    echo "native streams: dlsym answered by ${objectPath} for: $(tr '\n' ' ' < ${audit}/answered)"
    echo "native streams: the image's calls of dlsym go to the object from: $(tr '\n' ' ' < "$NIX_BUILD_TOP/native-link.callers")"
  '';
}
