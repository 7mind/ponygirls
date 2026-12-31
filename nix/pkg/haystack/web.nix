{ lib, callPackage, buildNpmPackage }:
let
  accountWeb = lib.fileset.toSource {
    root = ../../../shared/account-web;
    fileset = lib.fileset.unions [ ../../../shared/account-web/account.js ../../../shared/account-web/account-client.js ../../../shared/account-web/account-ueba.js ../../../shared/account-web/account.css ];
  };
  modelsWeb = lib.fileset.toSource {
    root = ../../../shared/models-web;
    fileset = lib.fileset.unions [ ../../../shared/models-web/models.js ../../../shared/models-web/models-client.js ../../../shared/models-web/models-ueba.js ../../../shared/models-web/models.css ];
  };
  uiWeb = callPackage ../ui-web.nix { };
in buildNpmPackage {
  pname = "haystack-web";
  version = "0.1.0";
  src = lib.cleanSourceWith {
    src = ../../../haystack;
    filter = path: type:
      let root = toString ../../../haystack; relative = lib.removePrefix "${root}/" (toString path);
      in !(builtins.elem (baseNameOf path) [ "node_modules" "dist" "target" "test-results" "playwright-report" ]) &&
        (toString path == root || builtins.elem relative [ "package.json" "package-lock.json" "quick-ui.sh" "server" "server/package.json" "generated" "scripts" "scripts/register-generated.mjs" ] || lib.hasPrefix "web/" relative || relative == "web" || lib.hasPrefix "generated/typescript" relative);
  };
  npmDepsHash = "sha256-WlhsXvvdzXnucSg0stQCCbL3u4ZqBauo3h4LMMBjPKE=";
  buildPhase = ''
    runHook preBuild
    rm -rf node_modules/ui-web && cp -r ${uiWeb} node_modules/ui-web
    npm run typecheck -w web
    ACCOUNT_WEB_ROOT=${accountWeb} MODELS_WEB_ROOT=${modelsWeb} UI_WEB_ROOT=${uiWeb} npm run build:web
    runHook postBuild
  '';
  doCheck = true;
  checkPhase = ''
    runHook preCheck
    ACCOUNT_WEB_ROOT=${accountWeb} MODELS_WEB_ROOT=${modelsWeb} UI_WEB_ROOT=${uiWeb} npm test -w web
    runHook postCheck
  '';
  installPhase = ''
    mkdir -p "$out/share/haystack/web"
    cp -r web/dist/. "$out/share/haystack/web/"
  '';
}
