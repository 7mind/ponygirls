# Build-only link of the POSIX JNI bridge (shared/posix-jni) into a static native image. Sourced by an image
# builder, never run: it defines one function and changes nothing until it is called.
#
#   posix_jni_image <graal-java-home> <source-root> <hosted-output> <archive-directory>
#
# compiles the hosted feature <source-root>/shared/posix-jni/native-image/PosixLinkFeature.java with that Java
# home's tools into <hosted-output>, which the builder puts on the image builder's classpath only (it is never on
# an application classpath), and sets the array posix_jni_image_flags to native-image's options that register the
# bridge's native methods and link <archive-directory>/libmanure_posix.a. The feature uses internal SVM APIs:
# it fails closed on any Graal but the pinned one. No dependency download or runtime fallback.
posix_jni_image() {
  if [[ $# != 4 ]]; then
    echo 'usage: posix_jni_image <graal-java-home> <source-root> <hosted-output> <archive-directory>' >&2; return 2
  fi
  local java_home=$1 root=$2 hosted=$3 archive=$4
  grep -Fxq 'GRAALVM_VERSION="25.6.5.1"' "$java_home/release" || {
    echo 'POSIX hosted feature requires verified Graal CE 25.6.5.1' >&2; return 1
  }
  mkdir -p "$hosted"
  "$java_home/bin/javac" --add-modules org.graalvm.nativeimage -cp "$java_home/lib/svm/builder/*" \
    -d "$hosted" "$root/shared/posix-jni/native-image/PosixLinkFeature.java"
  posix_jni_image_flags=(--enable-native-access=ALL-UNNAMED
    -J--add-exports=org.graalvm.nativeimage.builder/com.oracle.svm.core.jdk=ALL-UNNAMED
    -J--add-exports=org.graalvm.nativeimage.builder/com.oracle.svm.core.jni.access=ALL-UNNAMED
    -J--add-exports=org.graalvm.nativeimage.builder/com.oracle.svm.hosted.c=ALL-UNNAMED
    --features=manure.build.PosixLinkFeature "-H:CLibraryPath=$archive")
}
