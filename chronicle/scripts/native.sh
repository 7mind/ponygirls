#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${GRAALVM_HOME:?set GRAALVM_HOME to the pinned GraalVM25.5.5.0.3}"
# The POSIX bridge's archive, the one Manure ships (nix/pkg/chronicle/posix-link.nix); the Linux shell sets it, and
# CHRONICLE_NATIVE_IMAGE_FLAGS to the packaged image's general options (nix/pkg/chronicle/image-options.nix).
: "${CHRONICLE_POSIX_STATIC:?set CHRONICLE_POSIX_STATIC to the directory of libmanure_posix.a (nix develop .#chronicle on Linux)}"
./scripts/sbt.sh assembly
mkdir -p target/native
# The build-only feature that links the bridge, in a directory on the image builder's classpath only.
source ../scripts/posix-jni-image.sh
posix_jni_image "$GRAALVM_HOME" "$PWD/.." target/native/hosted-feature "$CHRONICLE_POSIX_STATIC"
read -r -a extra_flags <<< "${CHRONICLE_NATIVE_IMAGE_FLAGS:-}"
"$GRAALVM_HOME/bin/native-image" --no-fallback --enable-url-protocols=http,https "${extra_flags[@]}" "${posix_jni_image_flags[@]}" \
  "-H:NativeLinkerOption=-Wl,-Map=$PWD/target/native/native-link.map,--cref" \
  -H:+ReportExceptionStackTraces -cp target/chronicle-server.jar:target/native/hosted-feature chronicle.Main target/native/chronicle-server
# No JVM shim or fallback artifact is accepted.
test -x target/native/chronicle-server
