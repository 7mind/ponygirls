# The Blabber dashboard in pinned Chromium (blabber/web/tests-browser): the built web root of the package, served from a
# loopback origin with the server's page headers, against the contract suite's in-memory service behind its HTTP bridge
# (the live socket included) and a small account plane over its sessions; the service on its manual clock, the page on
# Playwright's. One JUnit report, gated on failures, skips and empty runs.
# The in-memory service keeps its production heartbeat; the harness moves both clocks in one-second steps and waits for
# the heartbeat's frames to be answered after each (blabber/web/README.md, "Tests").
# What the test double does not exercise (blabber/web/README.md, "Tests"): the real server and its account transport (the
# account plane here answers sign-in, sign-out, the account read and, where a case asks for it, the policy, the profile,
# the administrator's users and one reset link: no password, two-factor, token issue or revocation, indexing, and no
# transport rule of the shared module), the proxy of the Home Manager server module (its headers, the 421 for a foreign
# host; the check blabber-proxy), and the real server's heartbeat. An end-to-end browser run against the real server
# belongs to the integration unit.
{ lib, callPackage, buildNpmPackage, nodejs_24, python3, playwright-driver, makeFontsConf, dejavu_fonts, blabberWeb }:
buildNpmPackage {
  pname = "blabber-browser";
  version = "0.1.0";
  src = callPackage ../pkg/blabber/source.nix { };
  nodejs = nodejs_24;
  npmRoot = "blabber/web";
  npmDeps = callPackage ../pkg/blabber/web-dependencies.nix { };
  nativeBuildInputs = [ python3 ];
  PLAYWRIGHT_BROWSERS_PATH = playwright-driver.browsers;
  PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD = "1";
  FONTCONFIG_FILE = makeFontsConf { fontDirectories = [ dejavu_fonts ]; };
  NO_COLOR = "1";
  BLABBER_WEB_DIST = "${blabberWeb}/share/blabber/web";
  buildPhase = ''
    runHook preBuild
    export HOME="$TMPDIR"
    mkdir -p "$out/browser"
    status=0
    (cd blabber/web && node --experimental-transform-types --import ./tests/resolve-generated.mjs --test --test-timeout=120000 --test-concurrency=2 \
      --test-reporter=spec --test-reporter-destination=stdout \
      --test-reporter=junit --test-reporter-destination="$out/browser/blabber-browser.xml" tests-browser/*.browser.ts) || status=$?
    python3 scripts/junit-gate.py --counts "$out/counts.json" "$out/browser"
    if (( status != 0 )); then exit "$status"; fi
    runHook postBuild
  '';
  installPhase = "runHook preInstall; runHook postInstall";
  dontFixup = true;
}
