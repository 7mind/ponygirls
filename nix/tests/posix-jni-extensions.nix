# The five extension primitives of the POSIX JNI bridge (stat, statAt, openRootSearch, linkNew, readEntries) on both
# Linux runtimes, with identical scenarios (shared/posix-jni/native-tests/PosixExtensionsProbe.java):
#   1. a JVM on the PRODUCED shared library (manure-posix-shared), --enable-native-access and -Xcheck:jni;
#   2. a static musl image linked with the PRODUCED archive (manure-posix-static) through the build-only feature of
#      scripts/posix-jni-image.sh; its ELF must have no INTERP and no NEEDED entry before it is executed.
# Both runs must pass every group and execute the same groups with the same number of assertions each. The strict and
# sanitizer runs of the same driver are the on-demand runner shared/posix-jni/native-tests/run.sh (rebuilt libraries).
{ runCommand, callPackage, python3, binutils, coreutils }:
let
  source = (callPackage ../pkg/chronicle/source.nix { }).posixJniExtensions;
  tools = callPackage ../pkg/chronicle/toolchain.nix { };
  bridge = callPackage ../pkg/manure/posix.nix { };
in runCommand "posix-jni-extensions" {
  nativeBuildInputs = [ tools.graal python3 binutils coreutils ];
  LANG = "C.UTF-8";
  LC_ALL = "C.UTF-8";
  passthru = { extensionsSource = source; inherit bridge; };
} ''
  cp -r ${source} source
  chmod -R u+w source
  cd source
  export HOME=$PWD/home
  mkdir -p "$HOME" classes generated hosted "$out"
  javac -Xlint:all -Werror -h generated -d classes \
    shared/posix-jni/src/main/java/manure/storage/NativeFailure.java \
    shared/posix-jni/src/main/java/manure/storage/PosixNative.java \
    shared/posix-jni/native-tests/PosixExtensionsProbe.java
  cmp generated/manure_storage_PosixNative.h shared/posix-jni/src/main/c/manure_storage_PosixNative.h

  # 1. The produced JVM library, not a test recompilation.
  timeout 300 java --enable-native-access=ALL-UNNAMED -Xcheck:jni -cp classes manure.storage.PosixExtensionsProbe \
    --shared ${bridge.shared}/lib/libmanure_posix.so > "$out/shared.log" 2> "$out/shared.stderr" || {
    cat "$out/shared.log" "$out/shared.stderr"; exit 1;
  }
  cat "$out/shared.log" "$out/shared.stderr"

  # 2. The static musl image with the produced archive.
  source scripts/posix-jni-image.sh
  posix_jni_image ${tools.graal} "$PWD" hosted ${bridge.static}/lib
  threads=$NIX_BUILD_CORES
  if (( threads > 4 )); then threads=4; fi
  native-image -J-Xmx4g --parallelism="$threads" --no-fallback --static --libc=musl -march=compatibility \
    "''${posix_jni_image_flags[@]}" -cp classes:hosted manure.storage.PosixExtensionsProbe "$PWD/posix-extensions-probe" \
    > "$out/image-build.log" 2>&1 || { cat "$out/image-build.log"; exit 1; }
  install -Dm755 posix-extensions-probe "$out/bin/posix-extensions-probe"
  readelf -lW "$out/bin/posix-extensions-probe" > "$out/elf-program-headers.txt"
  readelf -dW "$out/bin/posix-extensions-probe" > "$out/elf-dynamic.txt"
  if grep -q INTERP "$out/elf-program-headers.txt"; then echo 'unexpected: INTERP program header (dynamically linked probe)' >&2; exit 1; fi
  if grep -q NEEDED "$out/elf-dynamic.txt"; then echo 'unexpected: NEEDED entry (dynamically linked probe)' >&2; exit 1; fi
  timeout 300 "$out/bin/posix-extensions-probe" --linked > "$out/linked.log" 2> "$out/linked.stderr" || {
    cat "$out/linked.log" "$out/linked.stderr"; exit 1;
  }
  cat "$out/linked.log" "$out/linked.stderr"

  python3 - "$out" <<'PY'
import re
import sys
from pathlib import Path
out = Path(sys.argv[1])
group = re.compile(r'PASS PosixExtensionsProbe group=([a-z]+) assertions=([1-9][0-9]*) ms=([0-9]+)')
summary = re.compile(r'PASS PosixExtensionsProbe groups=([1-9][0-9]*) assertions=([1-9][0-9]*)')
info = re.compile(r'INFO [a-z.]+=\S+( [a-z._]+=\S+)*')
runs = {}
for runtime in ('shared', 'linked'):
    lines = out.joinpath(runtime + '.log').read_text().splitlines()
    if out.joinpath(runtime + '.stderr').read_text():
        raise SystemExit(runtime + ': unexpected stderr')
    groups = [group.fullmatch(line) for line in lines if group.fullmatch(line)]
    if any(not (group.fullmatch(line) or summary.fullmatch(line) or info.fullmatch(line)) for line in lines):
        raise SystemExit(runtime + ': unexpected output line')
    if not lines or not summary.fullmatch(lines[-1]):
        raise SystemExit(runtime + ': no closing summary')
    total = summary.fullmatch(lines[-1])
    if int(total[1]) != len(groups) or len({g[1] for g in groups}) != len(groups) \
            or int(total[2]) != sum(int(g[2]) for g in groups):
        raise SystemExit(runtime + ': summary disagrees with its groups')
    runs[runtime] = [(g[1], int(g[2])) for g in groups]
if runs['shared'] != runs['linked']:
    raise SystemExit('the two runtimes did not execute the same scenarios: %r' % runs)
PY
''
