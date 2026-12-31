# The exact deployed executables, not a JVM launch or a second web build. The
# only substitutes at the edges are a scripted Pi model and in-memory tsnet nodes.
{ pkgs, reinsPackage, pi, extensions }:
let
  fs = pkgs.lib.fileset;
  uiWeb = pkgs.callPackage ../pkg/ui-web.nix { };
  source = fs.toSource {
    root = ../../reins;
    fileset = fs.unions [
      ../../reins/integration
      ../../reins/generated/typescript
      ../../reins/web/src
      ../../reins/web/tests
      ../../reins/web/tsconfig.json
      ../../reins/web/tsconfig.test.json
      ../../reins/web/package.json
    ];
  };
in pkgs.runCommand "reins-native" {
  nativeBuildInputs = [ pkgs.binutils pkgs.nodejs_24 pkgs.typescript pkgs.git pkgs.python3 ];
  REINS_NATIVE_BIN = "${reinsPackage}/bin";
  PG_BIN = "${pkgs.postgresql_18}/bin";
  PI_MONOREPO_ROOT = "${pi}/lib/node_modules/pi-monorepo";
  PI_REINS_EXTENSIONS = extensions;
  PI_TELEMETRY = "0";
  PI_OFFLINE = "1";
  PLAYWRIGHT_BROWSERS_PATH = pkgs.playwright-driver.browsers;
  FONTCONFIG_FILE = pkgs.makeFontsConf { fontDirectories = [ pkgs.dejavu_fonts ]; };
  NO_COLOR = "1";
} ''
  export HOME=$TMPDIR
  cp -r ${source} source
  chmod -R u+w source
  cd source
  readelf -lW "$REINS_NATIVE_BIN/reins-server" > program-headers
  readelf -dW "$REINS_NATIVE_BIN/reins-server" > dynamic-section
  if grep -q INTERP program-headers || grep -q NEEDED dynamic-section; then
    echo 'reins-server is not a static ELF' >&2
    exit 1
  fi
  mkdir -p ui web/node_modules "$out/reports"
  cp ${uiWeb}/overlay-menu.d.ts ui/overlay-menu.d.ts
  ln -s ${pkgs.playwright-driver} web/node_modules/playwright-core
  tsc -p web/tsconfig.test.json
  mkdir -p web/.cache/test/account
  cp ${../../shared/account-web/account-ueba.js} web/.cache/test/account/account-ueba.js
  status=0
  node --test --test-reporter=spec --test-reporter-destination=stdout \
    --test-reporter=junit --test-reporter-destination="$out/reports/native.xml" \
    integration/client.mjs integration/live.mjs integration/postgres.mjs || status=$?
  python3 ${../../scripts/junit-gate.py} --counts "$out/counts.json" "$out/reports"
  if (( status != 0 )); then exit "$status"; fi
  timeout --kill-after=10s 120s node integration/pi.mjs
''
