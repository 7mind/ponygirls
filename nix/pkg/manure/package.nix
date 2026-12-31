# Scala production backend; retain the owned Python CLI/MCP ONLY as clients.
{ lib, callPackage, runCommand, makeWrapper, python3, squishLib, stdenv,
  # The CPU target of the native executable (../services/native-cpu-target.nix); the default is the decision's (Q242).
  cpuTarget ? (import ../services/native-cpu-target.nix { inherit lib; }).defaultFor stdenv.hostPlatform }:
let
  nativeArtifact = callPackage ../services/native.nix { inherit squishLib; service = "manure"; inherit cpuTarget; };
  clients = callPackage ./client.nix { };
  viewer = callPackage ./viewer.nix { };
  accountWeb = lib.fileset.toSource {
    root = ../../../shared/account-web;
    fileset = lib.fileset.unions [ ../../../shared/account-web/account.js ../../../shared/account-web/account-client.js ../../../shared/account-web/account-ueba.js ../../../shared/account-web/account.css ];
  };
  modelsWeb = lib.fileset.toSource {
    root = ../../../shared/models-web;
    fileset = lib.fileset.unions [ ../../../shared/models-web/models.js ../../../shared/models-web/models-client.js ../../../shared/models-web/models-ueba.js ../../../shared/models-web/models.css ];
  };
  uiWeb = callPackage ../ui-web.nix { };
  web = lib.cleanSourceWith { src = ../../../manure/web; filter = path: type: lib.cleanSourceFilter path type && !(builtins.elem (baseNameOf path) [ "node_modules" "dist" "test-results" ]); };
in runCommand "manure-0.2.0" {
  pname = "manure";
  version = "0.2.0";
  nativeBuildInputs = [ makeWrapper ];
  passthru = { inherit nativeArtifact clients viewer; runtimeSource = nativeArtifact.runtimeSource; inherit (nativeArtifact) cpuTarget; };
  meta = { description = "Native Scala Manure with POSIX storage and Python current-protocol clients"; mainProgram = "manure-server"; platforms = [ "x86_64-linux" ]; license = lib.licenses.mit; };
} ''
  mkdir -p "$out/bin" "$out/lib/python" "$out/share/manure/web"
  ln -s ${nativeArtifact}/libexec/manure-server "$out/bin/manure-server"
  ln -s ${clients}/lib/python/manure "$out/lib/python/manure"
  for shell in dashboard unlock; do
    test -d ${web}/"$shell"
    cp -r ${web}/"$shell" "$out/share/manure/web/"
  done
  chmod u+w "$out/share/manure/web/dashboard"
  cp --remove-destination ${accountWeb}/account.js ${accountWeb}/account-client.js ${accountWeb}/account-ueba.js ${accountWeb}/account.css "$out/share/manure/web/dashboard/"
  cp --remove-destination ${modelsWeb}/models.js ${modelsWeb}/models-client.js ${modelsWeb}/models-ueba.js ${modelsWeb}/models.css "$out/share/manure/web/dashboard/"
  rm "$out/share/manure/web/dashboard/ui"
  cp -r ${uiWeb} "$out/share/manure/web/dashboard/ui"
  chmod u+w "$out/share/manure/web/unlock"
  rm "$out/share/manure/web/unlock/ui"
  cp -r ${uiWeb} "$out/share/manure/web/unlock/ui"
  cp -r ${viewer}/share/manure/web/viewer "$out/share/manure/web/viewer"
  ln -s ${clients}/bin/manure "$out/bin/manure"
  ln -s ${clients}/bin/manure-mcp "$out/bin/manure-mcp"
  if [ -f ${clients}/share/manure/SKILL.md ]; then ln -s ${clients}/share/manure/SKILL.md "$out/share/manure/SKILL.md"; fi
  # Legacy Python server/storage/auth modules deliberately cannot be imported.
  test ! -e "$out/lib/python/manure/server.py"
''
