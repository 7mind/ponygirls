{
  lib,
  stdenv,
  stdenvNoCC,
  fetchurl,
  makeWrapper,
  patchelf,
  versionCheckHook,
  writableTmpDirAsHomeHook,
}:
let
  version = "1.5.32";
  # Upstream install.sh obtains these pinned archives and SHA-512 digests
  # from /manifests/{linux,darwin}_{amd64,arm64}.json on the update server.
  release = "${version}-6473668667244544";
  sources = {
    x86_64-linux = {
      path = "linux-x64/cli_linux_x64.tar.gz";
      hash = "sha256-4n6+UEng3THV1zQKwCN14VysyJLoeQUDQ60kRv+zWls=";
    };
    aarch64-linux = {
      path = "linux-arm/cli_linux_arm64.tar.gz";
      hash = "sha256-gWRdN3O1jkehcrcUEQzIasmP81M9YL1habc2I0gX+jI=";
    };
    x86_64-darwin = {
      path = "darwin-x64/cli_mac_x64.tar.gz";
      hash = "sha256-eI/+HQBE0rkno3ZNUau8YNKgPLRYgkidTxSd/Uc9uZI=";
    };
    aarch64-darwin = {
      path = "darwin-arm/cli_mac_arm64.tar.gz";
      hash = "sha256-Y11joO9AiQqfXtIHkniSXj3laK5UPndzCerSOzNpnII=";
    };
  };
  platform = stdenvNoCC.hostPlatform;
  source = sources.${platform.system} or (throw "agy: unsupported system ${platform.system}");
in
stdenvNoCC.mkDerivation {
  pname = "agy";
  inherit version;

  src = fetchurl {
    url = "https://storage.googleapis.com/antigravity-public/antigravity-cli/${release}/${source.path}";
    inherit (source) hash;
  };
  sourceRoot = ".";
  nativeBuildInputs = [ makeWrapper ] ++ lib.optional platform.isLinux patchelf;
  dontConfigure = true;
  dontBuild = true;
  dontPatchELF = true;
  dontStrip = true;

  installPhase = ''
    runHook preInstall
    install -Dm755 antigravity "$out/libexec/agy"
    ${lib.optionalString platform.isLinux ''
      patchelf --set-interpreter ${stdenv.cc.bintools.dynamicLinker} "$out/libexec/agy"
    ''}
    makeWrapper "$out/libexec/agy" "$out/bin/agy" --set AGY_CLI_DISABLE_AUTO_UPDATE true
    runHook postInstall
  '';

  doInstallCheck = true;
  nativeInstallCheckInputs = [ writableTmpDirAsHomeHook versionCheckHook ];
  versionCheckKeepEnvironment = [ "HOME" ];

  meta = {
    description = "Google Antigravity terminal coding agent";
    homepage = "https://antigravity.google/docs/cli/";
    license = lib.licenses.unfree;
    mainProgram = "agy";
    platforms = lib.attrNames sources;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode ];
  };
}
