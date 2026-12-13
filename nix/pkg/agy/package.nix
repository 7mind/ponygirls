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
  version = "1.5.30";
  # Upstream install.sh obtains these pinned archives and SHA-512 digests
  # from /manifests/{linux,darwin}_{amd64,arm64}.json on the update server.
  release = "${version}-6546581994995712";
  sources = {
    x86_64-linux = {
      path = "linux-x64/cli_linux_x64.tar.gz";
      hash = "sha512-3lKllDd3gQBc+W4oc24V+eGYq+xsRzo2ato8lgcnmNN6YyfIr05il+m62l86FBnGhliNhdCaxZo4M1Ul2Z3IaA==";
    };
    aarch64-linux = {
      path = "linux-arm/cli_linux_arm64.tar.gz";
      hash = "sha512-nYzSQCF1WLa/140RKPYZciZuLahGHxwKCZ4hEEKEeGPFC8mHMjLzknsSOQFYX6qFEzdbYUzUMYgXRStBVi8Ogw==";
    };
    x86_64-darwin = {
      path = "darwin-x64/cli_mac_x64.tar.gz";
      hash = "sha512-ismU8PJOCBflZB6/1RUX05L2KVcPhGLL28CKJt95YJvck5gGZwzh4Q+g3UTR4m9Si4X0//07WBIIjMqZy/rf7A==";
    };
    aarch64-darwin = {
      path = "darwin-arm/cli_mac_arm64.tar.gz";
      hash = "sha512-5vyyxFxz+zhl3X4VxBpC2TwtIBM92ZiZ9042n54lgKQM1CsjHAR5SOLUGu90AICKamS2UAKjIaWuMw9sZMA5xg==";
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
