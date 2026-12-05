# USearch's Node addon as published on npm, without `npm install`: the archive's
# JavaScript, the prebuilt addon of the platform being built, and the run-time
# dependencies. The C++ sources, which are most of the archive, are left out.
{ lib, stdenvNoCC, stdenv, fetchurl, autoPatchelfHook }:
let
  version = "2.26.5";

  # node-gyp-build picks the addon from `prebuilds/<platform>-<architectures>`.
  prebuildDirectories = {
    x86_64-linux = "linux-x64";
    aarch64-linux = "linux-arm64";
    x86_64-darwin = "darwin-arm64+x64";
    aarch64-darwin = "darwin-arm64+x64";
  };
  system = stdenvNoCC.hostPlatform.system;
  prebuildDirectory = prebuildDirectories.${system}
    or (throw "usearch-node: the npm archive has no prebuilt addon for ${system}");

  npmArchive = { name, version, hash }: fetchurl {
    url = "https://registry.npmjs.org/${name}/-/${name}-${version}.tgz";
    inherit hash;
  };

  # Each hash is the integrity the npm registry publishes for that exact version.
  usearchArchive = npmArchive {
    name = "usearch";
    inherit version;
    hash = "sha512-Xa6rMvd+Dw+B2EpH+kJ9zlqiOuddwiGkt5udgWFP7Y3AWFXpvUXhcxcGnJG1zKEQi4yQlUb4Hont1mSf1/PDuA==";
  };
  runtimeDependencyArchives = {
    node-gyp-build = npmArchive {
      name = "node-gyp-build";
      version = "4.8.4";
      hash = "sha512-LA4ZjwlnUblHVgq0oBF3Jl/6h/Nvs5fzBLwdEF4nuxnFdsfajde4WfxtJr3CaiH+F6ewcIB/q4jQ4UzPyid+CQ==";
    };
    bindings = npmArchive {
      name = "bindings";
      version = "1.5.0";
      hash = "sha512-p2q/t/mhvuOj/UeLlV6566GD/guowlr0hHxClI0W9m7MWYkL1F0hLo+0Aexs9HSPCtR1SXQ0TD3MMKrXZajbiQ==";
    };
    file-uri-to-path = npmArchive {
      name = "file-uri-to-path";
      version = "1.0.0";
      hash = "sha512-0Zt+s3L7Vf1biwWZ29aARiVYLx7iMGnEUl9x33fbB/j3jR81u/O2LbqK+Bm1CDSNDKVtJ/YjwY7TUd5SkeLQLw==";
    };
  };
in
stdenvNoCC.mkDerivation {
  pname = "usearch-node";
  inherit version;

  dontUnpack = true;
  # The addon stays as published apart from its library path.
  dontStrip = true;

  nativeBuildInputs = lib.optionals stdenvNoCC.hostPlatform.isLinux [ autoPatchelfHook ];
  # libstdc++ and libgcc_s, which the Linux addon then finds by its own library path.
  buildInputs = lib.optionals stdenvNoCC.hostPlatform.isLinux [ stdenv.cc.cc.lib ];

  installPhase = ''
    runHook preInstall
    mkdir -p $out
    tar -xzf ${usearchArchive} -C $out --strip-components=1 \
      package/package.json \
      package/LICENSE \
      package/javascript/dist \
      'package/prebuilds/${prebuildDirectory}'
    ${lib.concatStrings (lib.mapAttrsToList (name: archive: ''
      mkdir -p $out/node_modules/${name}
      tar -xzf ${archive} -C $out/node_modules/${name} --strip-components=1
    '') runtimeDependencyArchives)}
    runHook postInstall
  '';

  meta = {
    description = "USearch vector search, the published Node addon with its prebuilt binary";
    homepage = "https://github.com/unum-cloud/USearch";
    license = lib.licenses.asl20;
    sourceProvenance = [ lib.sourceTypes.binaryNativeCode ];
    platforms = builtins.attrNames prebuildDirectories;
  };
}
