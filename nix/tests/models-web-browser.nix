# Shared Models view: its two node:test files (the DOM-free part and the style sheet's census,
# shared/models-web/tests/models-client.test.mjs and census.test.mjs) and the browser entry
# shared/models-web/tests/browser.mjs in pinned Chromium (shared/models-web/README.md, "Verification"); the browser
# entry loads playwright-core from the Chronicle dashboard's locked dependencies and serves the account module beside
# the view, as a dashboard does.
{ callPackage, buildNpmPackage, nodejs_24, python3, playwright-driver, makeFontsConf, dejavu_fonts }:
let
  sources = callPackage ../pkg/chronicle/source.nix { };
  entry = "shared/models-web/tests/browser.mjs";
  nodeTests = "shared/models-web/tests/models-client.test.mjs shared/models-web/tests/census.test.mjs";
in buildNpmPackage {
  pname = "models-web-browser";
  version = "0.1.0";
  src = sources.modelsWebBrowserTests;
  nodejs = nodejs_24;
  npmRoot = "chronicle/web";
  npmDeps = callPackage ../pkg/chronicle/web-dependencies.nix { };
  nativeBuildInputs = [ python3 ];
  PLAYWRIGHT_BROWSERS_PATH = playwright-driver.browsers;
  PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = "1";
  FONTCONFIG_FILE = makeFontsConf { fontDirectories = [ dejavu_fonts ]; };
  # The browser entry is one script, not a node:test file: it is recorded as one JUnit case. Each part is gated on
  # its own directory, so one part's empty run cannot hide behind the other.
  buildPhase = ''
    runHook preBuild
    export HOME="$TMPDIR"
    mkdir -p "$out/node" "$out/browser"
    status=0
    node --test --test-reporter=spec --test-reporter-destination=stdout \
      --test-reporter=junit --test-reporter-destination="$out/node/models-web.xml" ${nodeTests} || status=$?
    started=$SECONDS
    browser=0
    node ${entry} || browser=$?
    outcome=""
    if (( browser != 0 )); then outcome="<failure message=\"exit $browser\"/>"; status=$browser; fi
    printf '<?xml version="1.0" encoding="UTF-8"?>\n<testsuite name="models-web-browser" tests="1">\n  <testcase classname="shared.models-web" name="%s" time="%s">%s</testcase>\n</testsuite>\n' \
      ${entry} "$((SECONDS - started))" "$outcome" > "$out/browser/models-web-browser.xml"
    python3 ${../../scripts/junit-gate.py} --counts "$out/counts.json" "$out/node" "$out/browser"
    if (( status != 0 )); then exit "$status"; fi
    runHook postBuild
  '';
  installPhase = "runHook preInstall; runHook postInstall";
  dontFixup = true;
}
