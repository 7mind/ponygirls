{ buildNpmPackage }:
buildNpmPackage {
  pname = "manure-official-mcp-sdk-test-dependencies";
  version = "1.32.3";
  src = ../../tests/manure-sdk;
  npmDepsHash = "sha256-b25ZWJYLyZ9/GjkDboZkRhX7BNFy4jRiQyWz9oaDKeA=";
  dontNpmBuild = true;
  installPhase = ''mkdir -p "$out/lib"; cp -r node_modules "$out/lib/"'';
}
