#!/usr/bin/env bash
# Build-only linkage; the production Java sources depend only on the JDK.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?pinned Graal JAVA_HOME required}"
: "${MANURE_POSIX_STATIC:?directory containing musl libmanure_posix.a required}"
if [[ $# != 2 ]]; then echo "usage: $0 <test-classpath> <absolute-output>" >&2; exit 2; fi
classpath=$1
output=$2
[[ $output = /* && -f $MANURE_POSIX_STATIC/libmanure_posix.a ]]
feature=$(mktemp -d)
trap 'rm -rf "$feature"' EXIT
source scripts/posix-jni-image.sh
posix_jni_image "$JAVA_HOME" "$PWD" "$feature" "$MANURE_POSIX_STATIC"
"$JAVA_HOME/bin/native-image" -J-Xmx"${MANURE_NATIVE_IMAGE_HEAP:-6g}" --parallelism="${MANURE_NATIVE_IMAGE_THREADS:-4}" \
  --static --libc=musl -march=compatibility "${posix_jni_image_flags[@]}" \
  -cp "$classpath:$feature" manure.storage.FilesystemCapabilityProbe "$output"
