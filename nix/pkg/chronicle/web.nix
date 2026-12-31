{ lib, callPackage, buildNpmPackage, fetchNpmDeps, nodejs_24 }:
let
  src = (callPackage ./source.nix { }).web;
  hashes = import ./hashes.nix;
  accountWeb = lib.fileset.toSource {
    root = ../../../shared/account-web;
    fileset = lib.fileset.unions [ ../../../shared/account-web/account.js ../../../shared/account-web/account-client.js ../../../shared/account-web/account-ueba.js ../../../shared/account-web/account.css ];
  };
  # The dashboards' shared Models view, which the section Models of Activity mounts: its three files, served beside
  # the account module's. The dashboard's own bundle takes one constant of models-client.js (web/vite.config.ts).
  modelsWeb = lib.fileset.toSource {
    root = ../../../shared/models-web;
    fileset = lib.fileset.unions [ ../../../shared/models-web/models.js ../../../shared/models-web/models-client.js ../../../shared/models-web/models-ueba.js ../../../shared/models-web/models.css ];
  };
  uiWeb = callPackage ../ui-web.nix { };
in
buildNpmPackage {
  pname = "chronicle-web";
  version = "0.1.0";
  inherit src;
  nodejs = nodejs_24;
  npmRoot = "web";
  npmDeps = fetchNpmDeps {
    name = "chronicle-web-npm-dependencies";
    src = lib.fileset.toSource {
      root = ../../../chronicle/web;
      fileset = lib.fileset.unions [ ../../../chronicle/web/package.json ../../../chronicle/web/package-lock.json ];
    };
    hash = hashes.web;
  };
  buildPhase = ''
    runHook preBuild
    cd web
    rm -rf node_modules/ui-web && cp -r ${uiWeb} node_modules/ui-web
    npm run typecheck
    ACCOUNT_WEB_ROOT=${accountWeb} MODELS_WEB_ROOT=${modelsWeb} UI_WEB_ROOT=${uiWeb} npm run build
    cd ..
    runHook postBuild
  '';
  doCheck = true;
  checkPhase = ''
    runHook preCheck
    cd web
    ACCOUNT_WEB_ROOT=${accountWeb} MODELS_WEB_ROOT=${modelsWeb} UI_WEB_ROOT=${uiWeb} npm test
    cd ..
    runHook postCheck
  '';
  installPhase = ''
    mkdir -p "$out/share/chronicle/web"
    cp -r web/dist/. "$out/share/chronicle/web/"
  '';
  meta = {
    description = "Chronicle session archive WebSocket dashboard";
    license = lib.licenses.mit;
  };
}
