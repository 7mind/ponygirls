# The dashboard's Models view end to end against a real Chronicle server: chronicle/scripts/models-e2e.mjs with the
# packaged native server in serve mode, the packaged dashboard, an owned disposable PostgreSQL (with-service-postgres),
# a loopback embedding stub of the script and the pinned Chromium. The route's answers, the shared view's scenario
# (shared/models-web/tests/e2e/view.mjs) and one check that waits for a minute boundary of the real clock. One JUnit case.
# Before it, once, the case of the script's interlock (chronicle/scripts/models-e2e-interlock.sh).
{ lib, callPackage, buildNpmPackage, nodejs_24, python3, coreutils, playwright-driver, makeFontsConf, dejavu_fonts, chroniclePackage, fixtureTools }:
let
  entry = "chronicle/scripts/models-e2e.mjs";
in buildNpmPackage {
  pname = "chronicle-models-e2e";
  version = "0.1.0";
  # Exact inputs: the harness, the shared scenario and the dashboard lock that provides playwright-core.
  src = lib.fileset.toSource {
    root = ../..;
    fileset = lib.fileset.unions [ ../../chronicle/web/package.json ../../chronicle/web/package-lock.json
      ../../chronicle/scripts/models-e2e.mjs ../../shared/models-web/tests/e2e/view.mjs
      ../../shared/account-web/account-ueba.js ../../shared/models-web/models-ueba.js ];
  };
  nodejs = nodejs_24;
  npmRoot = "chronicle/web";
  npmDeps = callPackage ../pkg/chronicle/web-dependencies.nix { };
  nativeBuildInputs = [ python3 coreutils ];
  PLAYWRIGHT_BROWSERS_PATH = playwright-driver.browsers;
  PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = "1";
  FONTCONFIG_FILE = makeFontsConf { fontDirectories = [ dejavu_fonts ]; };
  CHRONICLE_SERVER = "${chroniclePackage.nativeArtifact}/libexec/chronicle-server";
  CHRONICLE_WEB_ROOT = "${chroniclePackage.web}/share/chronicle/web";
  buildPhase = ''
    runHook preBuild
    export HOME="$TMPDIR"
    mkdir -p "$out/e2e"
    # The script's interlock first: it refuses a database that is not the wrapper's own before it starts anything.
    bash ${../../chronicle/scripts/models-e2e-interlock.sh} ${entry} "$out/interlock.log"
    started=$SECONDS
    status=0
    # The script's own bounds: the server's start (120 s), each page step (30 s) and the one check that waits for a
    # minute boundary (90 s). This bound is the runner's, for a script that stalls outside them.
    timeout --signal=TERM --kill-after=10s 300s ${fixtureTools}/bin/with-service-postgres node ${entry} > "$out/e2e.log" 2>&1 || status=$?
    cat "$out/e2e.log"
    outcome=""
    if (( status != 0 )); then outcome="<failure message=\"exit $status\"/>"; fi
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="chronicle-models-e2e" tests="1">\n  <testcase classname="chronicle.models" name="%s" time="%s">%s</testcase>\n</testsuite>\n' \
      ${entry} "$((SECONDS - started))" "$outcome" > "$out/e2e/chronicle-models-e2e.xml"
    python3 ${../../scripts/junit-gate.py} --counts "$out/counts.json" "$out/e2e"
    if (( status != 0 )); then exit "$status"; fi
    runHook postBuild
  '';
  installPhase = "runHook preInstall; runHook postInstall";
  dontFixup = true;
}
