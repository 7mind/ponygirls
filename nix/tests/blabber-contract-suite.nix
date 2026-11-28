# The client contract suite of blabber.api 0.2.0 (blabber/contract-suite): type check, then the suite against the
# in-memory service directly and through the HTTP clients behind the loopback bridge, on a manual clock. Each run
# writes its own JUnit report; the gate fails on any failure, error or skip and on an empty report, and writes the
# counts to counts.json. The generated codecs come from the extension tree, as for the check ponygirls-blabber, and
# the Node type declarations from the Pi SDK.
{ pkgs, piExtensions, piSdk }:
let
  sdkModules = "${piSdk}/lib/node_modules/pi-monorepo/node_modules";
in pkgs.runCommand "blabber-contract-suite" {
  nativeBuildInputs = [ pkgs.nodejs pkgs.typescript pkgs.python3 ];
  # The build's standard output may count as a terminal: without this a failing run writes ANSI sequences into the
  # JUnit XML, which the gate cannot parse.
  NO_COLOR = "1";
} ''
  export HOME=$TMPDIR
  # In their places in the repository: the suite imports the shared response shapes by their path.
  mkdir blabber
  cp -r ${../../blabber/contract-suite} blabber/contract-suite
  cp -r ${../../blabber/api-shapes} blabber/api-shapes
  chmod -R u+w blabber
  cd blabber/contract-suite
  mkdir -p node_modules/@ponygirls
  ln -s ${piExtensions}/node_modules/@ponygirls/blabber-api node_modules/@ponygirls/blabber-api
  ln -s ${sdkModules}/@types node_modules/@types
  tsc -p tsconfig.json
  status=0
  for run in memory http-bridge; do
    mkdir -p "$out/$run"
    node --test --test-reporter=spec --test-reporter-destination=stdout \
      --test-reporter=junit --test-reporter-destination="$out/$run/contract.xml" "tests/$run.test.ts" || status=1
  done
  python3 ${../../scripts/junit-gate.py} --counts "$out/counts.json" "$out/memory" "$out/http-bridge"
  exit "$status"
''
