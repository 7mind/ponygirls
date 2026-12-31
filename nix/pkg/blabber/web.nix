# The Blabber dashboard (blabber/web): type check, the production build with the shared account module, Models view and
# design system under the web root, and the Node cases of its logic (against the contract suite's in-memory service behind its loopback
# bridge, on manual clocks), gated through JUnit on failures, skips and empty runs.
{ lib, callPackage, buildNpmPackage, nodejs_24, python3 }:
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
  pname = "blabber-web";
  version = "0.1.0";
  src = callPackage ./source.nix { };
  nodejs = nodejs_24;
  npmRoot = "blabber/web";
  npmDeps = callPackage ./web-dependencies.nix { };
  nativeBuildInputs = [ python3 ];
  # The build's standard output may count as a terminal: without this a failing run writes ANSI sequences into the
  # JUnit XML, which the gate cannot parse.
  NO_COLOR = "1";
  buildPhase = ''
    runHook preBuild
    cd blabber/web
    rm -rf node_modules/ui-web && cp -r ${uiWeb} node_modules/ui-web
    npm run typecheck
    ACCOUNT_WEB_ROOT=${accountWeb} MODELS_WEB_ROOT=${modelsWeb} UI_WEB_ROOT=${uiWeb} npm run build
    cd ../..
    runHook postBuild
  '';
  doCheck = true;
  checkPhase = ''
    runHook preCheck
    mkdir -p "$TMPDIR/node-tests"
    (cd blabber/web && node --experimental-transform-types --import ./tests/resolve-generated.mjs --test --test-timeout=120000 \
      --test-reporter=spec --test-reporter-destination=stdout \
      --test-reporter=junit --test-reporter-destination="$TMPDIR/node-tests/blabber-web.xml" tests/*.test.ts)
    python3 scripts/junit-gate.py --counts "$TMPDIR/node-tests/counts.json" "$TMPDIR/node-tests"
    runHook postCheck
  '';
  installPhase = ''
    mkdir -p "$out/share/blabber/web" "$out/share/blabber/tests"
    cp -r blabber/web/dist/. "$out/share/blabber/web/"
    cp "$TMPDIR/node-tests/counts.json" "$out/share/blabber/tests/node-counts.json"
  '';
  meta = { description = "Blabber dashboard (web root)"; license = lib.licenses.mit; };
}
