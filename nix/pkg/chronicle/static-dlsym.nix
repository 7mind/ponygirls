# The object that answers the JDK's dlsym lookups of the descriptor-relative calls in Chronicle's static musl image
# (chronicle/server/native-image/static_dlsym.c), and its self-test, which runs here and fails this build.
#
# Both are compiled and linked with the C toolchain the image itself is linked with: the audited snapshot's gcc with
# the musl-gcc of the audited musl, the pair Graal's native-image puts on its PATH (nix/pkg/chronicle/toolchain.nix,
# the snapshot's graalvm-ce-musl), so the headers the object is compiled against are those of the libc.a it is linked
# with. The warnings are those of Manure's audited adapter (nix/pkg/manure/posix.nix).
{ lib, callPackage }:
let
  tools = callPackage ./toolchain.nix { };
  source = (callPackage ./source.nix { }).chronicleStaticDlsym;
  audited = tools.auditedPkgs;
  musl = audited.musl;
  compile = "${lib.getDev musl}/bin/musl-gcc -fno-link-libatomic -std=c11 -O2 -Wall -Wextra -Werror -Wconversion"
    + " -Wsign-conversion -Wshadow -Wformat=2 -Wstrict-prototypes -Wmissing-prototypes";
  object = "chronicle_static_dlsym.o";
  # Fails unless the link whose map (ld -Map with --cref) is $1 took dlsym from the object: __wrap_dlsym is defined by
  # the object, musl's libc.a(dlsym.lo) defines dlsym, and its callers are the object and `alsoCalling` (the self-test,
  # which compares the object's answers with musl's own) and nothing else; and the linked file ($2) is static (no
  # interpreter, no dynamic segment). Prints the callers of the wrapper, one a line.
  linkedThrough = objectPath: alsoCalling: ''
    linked_through() {
      awk '/^Cross Reference Table$/ { table = 1; next }
        table && /^Symbol / { next }
        table && /^[^ ]/ && NF >= 1 { symbol = $1; if (NF >= 2) print symbol "\t" $2; next }
        table && /^ +[^ ]/ { print symbol "\t" $1 }' "$1" > "$1.cref"
      definer() { awk -F '\t' -v s="$1" '$1 == s { print $2; exit }' "$2.cref"; }
      callers() { awk -F '\t' -v s="$1" '$1 == s { if (seen++) print $2 }' "$2.cref"; }
      [[ $(definer __wrap_dlsym "$1") == ${lib.escapeShellArg objectPath} ]] || {
        echo "link guard: __wrap_dlsym is not defined by ${objectPath}: $(definer __wrap_dlsym "$1")" >&2; return 1; }
      [[ $(definer dlsym "$1") == ${lib.escapeShellArg "${musl}/lib/libc.a(dlsym.lo)"} ]] || {
        echo "link guard: dlsym is not musl's ${musl}/lib/libc.a(dlsym.lo): $(definer dlsym "$1")" >&2; return 1; }
      [[ $(callers dlsym "$1" | sort) == "$(printf '%s\n' ${lib.escapeShellArgs ([ objectPath ] ++ alsoCalling)} | sort)" ]] || {
        echo "link guard: musl's dlsym is called by: $(callers dlsym "$1" | tr '\n' ' ')" >&2; return 1; }
      readelf -lW "$2" > "$1.segments"
      if ! grep -qE '^ +LOAD ' "$1.segments" || grep -E '^ +(INTERP|DYNAMIC) ' "$1.segments"; then
        echo "link guard: $2 is not a static executable" >&2; return 1; fi
      callers __wrap_dlsym "$1"
    }
  '';
in audited.stdenv.mkDerivation {
  pname = "chronicle-static-dlsym";
  version = "1";
  src = source;
  nativeBuildInputs = [ tools.graal ];
  dontConfigure = true;
  buildPhase = ''
    runHook preBuild
    ${compile} -fPIC -c chronicle/server/native-image/static_dlsym.c -o ${object}
    # The values the audited JDK's Java side passes to these functions and compares their errors with: each one that
    # musl defines must have musl's value (a _Static_assert of the self-test).
    javap -constants --module java.base sun.nio.fs.UnixConstants > unix-constants.txt
    sed -n 's/^ *static final int \([A-Z][A-Z0-9_]*\) = \(-\{0,1\}[0-9][0-9]*\);$/#ifdef \1\n_Static_assert(\1 == \2, "\1");\n#endif/p' \
      unix-constants.txt > jdk_unix_constants.h
    [[ $(grep -c _Static_assert jdk_unix_constants.h) -gt 0 && $(grep -c _Static_assert jdk_unix_constants.h) -eq $(grep -c 'static final int' unix-constants.txt) ]] || {
      echo "self-test: the audited JDK's sun.nio.fs.UnixConstants could not be read" >&2; exit 1; }
    ${compile} -I. -c chronicle/server/native-image/static_dlsym_test.c -o static_dlsym_test.o
    ${compile} -static -Wl,--wrap=dlsym -Wl,-Map=self-test.map,--cref static_dlsym_test.o ${object} -o static_dlsym_test
    ${linkedThrough object [ "static_dlsym_test.o" ]}
    linked_through self-test.map static_dlsym_test > self-test.callers
    echo "the self-test's calls of dlsym go to the object from: $(tr '\n' ' ' < self-test.callers)"
    mkdir self-test
    (cd self-test && ../static_dlsym_test)
    runHook postBuild
  '';
  installPhase = ''
    install -Dm644 ${object} "$out/lib/${object}"
  '';
  passthru = { inherit linkedThrough object; };
  meta.platforms = [ "x86_64-linux" ];
}
