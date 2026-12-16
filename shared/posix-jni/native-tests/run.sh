#!/usr/bin/env bash
set -euo pipefail
# The five extension primitives (PosixExtensionsProbe) against a bridge this runner compiles itself with strict
# warnings, and with SANITIZE=address,undefined the sanitizers. That library is a REBUILT TEST LIBRARY, never the
# production one: the posix-jni-extensions check runs the same driver on the produced shared library and on a static
# musl image linked with the produced archive. Arguments select groups (default: all). JAVA_HOME must name the
# pinned development JDK (the .#chronicle shell sets it); python3, mkfifo and chmod must be on PATH.
: "${JAVA_HOME:?set JAVA_HOME to the pinned development JDK}"
root=$(cd "$(dirname "$0")/../../.." && pwd)
out=$(mktemp -d "${TMPDIR:-/tmp}/posix-jni-extensions-test.XXXXXXXX")
trap 'rm -rf "$out"' EXIT
cc=${CC:-cc}
flags=(-std=c11 -Wall -Wextra -Werror -Wconversion -Wsign-conversion -Wshadow
       -Wformat=2 -Wstrict-prototypes -Wmissing-prototypes -g -fno-omit-frame-pointer)
if [[ -n ${SANITIZE:-} ]]; then
  flags+=("-fsanitize=$SANITIZE")
  # The pinned JVM's loader need not search the host compiler's runtime directory.
  runtime=$(readlink -f "$("$cc" -print-file-name=libubsan.so)")
  flags+=("-Wl,-rpath,$(dirname "$runtime")")
fi
mkdir -p "$out/classes" "$out/headers"
"$JAVA_HOME/bin/javac" -Xlint:all -Werror -h "$out/headers" -d "$out/classes" \
  "$root/shared/posix-jni/src/main/java/manure/storage/NativeFailure.java" \
  "$root/shared/posix-jni/src/main/java/manure/storage/PosixNative.java" \
  "$root/shared/posix-jni/native-tests/PosixExtensionsProbe.java"
cmp "$out/headers/manure_storage_PosixNative.h" \
    "$root/shared/posix-jni/src/main/c/manure_storage_PosixNative.h"
"$cc" "${flags[@]}" -fPIC -shared -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
  "$root/shared/posix-jni/src/main/c/posix_native.c" -o "$out/libmanure_posix.so"
java_env=()
if [[ ${SANITIZE:-} == *address* ]]; then
  # Scope preload to the JVM; the driver removes it from the tools it starts.
  java_env+=("LD_PRELOAD=$("$cc" -print-file-name=libasan.so)${LD_PRELOAD:+:$LD_PRELOAD}")
  # JVM owns process-lifetime allocations; this run detects invalid access, not JVM leaks.
  java_env+=("ASAN_OPTIONS=detect_leaks=0:handle_segv=0${ASAN_OPTIONS:+:$ASAN_OPTIONS}")
fi
export UBSAN_OPTIONS="halt_on_error=1:print_stacktrace=1${UBSAN_OPTIONS:+:$UBSAN_OPTIONS}"
# The driver compares raw names with what the JDK decodes: pin the locale the member check uses, so that a caller's
# single-byte locale cannot turn the undecodable-name case red on a correct bridge.
timeout 300 env LANG=C.UTF-8 LC_ALL=C.UTF-8 "${java_env[@]}" "$JAVA_HOME/bin/java" --enable-native-access=ALL-UNNAMED -Xcheck:jni \
  -cp "$out/classes" manure.storage.PosixExtensionsProbe --shared "$out/libmanure_posix.so" "$@"
