# The general options of Chronicle's static musl images: the ONE definition the server image
# (nix/pkg/chronicle/native.nix), the image of its provider's probe (nix/tests/chronicle-posix-link.nix) and the Linux
# shell (CHRONICLE_NATIVE_IMAGE_FLAGS, read by chronicle/scripts/native.sh) take. The resource expression is one argument.
{ lib, callPackage }:
let
  tools = callPackage ./toolchain.nix { };
  options = [ "--no-fallback" "-march=compatibility" "--enable-url-protocols=http,https"
    "-H:IncludeResources=.*\\.sql|org/postgresql/.*|META-INF/services/.*" ] ++ tools.nativeImageFlags;
  # The link map with its cross-reference table, which posix-link.nix's checkLink reads; it stays in the build directory.
  linkMap = ''"-H:NativeLinkerOption=-Wl,-Map=$NIX_BUILD_TOP/native-link.map,--cref"'';
in {
  inherit options linkMap;
  # The options as arguments of native-image in a build script, with the link map.
  arguments = "${lib.escapeShellArgs options} ${linkMap}";
}
