# Chronicle dashboard browser scenarios: the tests-browser/run-all.mjs pool with pinned Chromium, no backend.
{ lib, callPackage, buildNpmPackage, nodejs_24, python3, playwright-driver, makeFontsConf, dejavu_fonts }:
let
  sources = callPackage ../pkg/chronicle/source.nix { };
in buildNpmPackage {
  pname = "chronicle-browser";
  version = "0.1.0";
  src = sources.webBrowserTests;
  nodejs = nodejs_24;
  npmRoot = "web";
  npmDeps = callPackage ../pkg/chronicle/web-dependencies.nix { };
  nativeBuildInputs = [ python3 ];
  PLAYWRIGHT_BROWSERS_PATH = playwright-driver.browsers;
  PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = "1";
  FONTCONFIG_FILE = makeFontsConf { fontDirectories = [ dejavu_fonts ]; };
  ACCOUNT_WEB_ROOT = lib.fileset.toSource {
    root = ../../shared/account-web;
    fileset = lib.fileset.unions [ ../../shared/account-web/account.js ../../shared/account-web/account-client.js ../../shared/account-web/account-ueba.js ../../shared/account-web/account.css ];
  };
  # The shared Models view: the three files the dashboard serves and takes its one constant from, and the data of the
  # view's mockup pages for Chronicle, which activity-models.mjs gives its fixture as the plane's answers.
  MODELS_WEB_ROOT = lib.fileset.toSource {
    root = ../../shared/models-web;
    fileset = lib.fileset.unions [ ../../shared/models-web/models.js ../../shared/models-web/models-client.js ../../shared/models-web/models-ueba.js ../../shared/models-web/models.css
      ../../shared/models-web/dev/mock/chronicle-models.json ../../shared/models-web/dev/mock/chronicle-models-change.json ];
  };
  UI_WEB_ROOT = callPackage ../pkg/ui-web.nix { };
  buildPhase = ''
    runHook preBuild
    export HOME="$TMPDIR"
    rm -rf web/node_modules/ui-web && cp -r "$UI_WEB_ROOT" web/node_modules/ui-web
    status=0
    (cd web && CHRONICLE_BROWSER_JUNIT_DIR="$out" node tests-browser/run-all.mjs) || status=$?
    python3 ${../../scripts/junit-gate.py} --counts "$out/counts.json" "$out"
    if (( status != 0 )); then exit "$status"; fi
    runHook postBuild
  '';
  installPhase = "runHook preInstall; runHook postInstall";
  dontFixup = true;
}
