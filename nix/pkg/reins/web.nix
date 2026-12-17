{ lib, buildNpmPackage, fetchNpmDeps, nodejs_24 }:
let
  fs = lib.fileset;
  manifests = fs.unions [ ../../../reins/web/package.json ../../../reins/web/package-lock.json ];
in buildNpmPackage {
  pname = "reins-web";
  version = "0.1.0";
  nodejs = nodejs_24;
  npmRoot = "reins/web";
  src = fs.toSource {
    root = ../../..;
    fileset = fs.unions [
      manifests
      ../../../reins/generated/typescript
      ../../../reins/web/index.html
      ../../../reins/web/public
      ../../../reins/web/scripts
      ../../../reins/web/src
      ../../../reins/web/tests
      ../../../reins/web/tsconfig.json
      ../../../reins/web/tsconfig.test.json
      ../../../shared/account-web/account.js
      ../../../shared/account-web/account-client.js
      ../../../shared/account-web/account.css
      ../../../shared/ui-web/theme-init.js
      ../../../shared/ui-web/tokens.css
      ../../../shared/ui-web/components.css
      ../../../shared/ui-web/fonts
    ];
  };
  npmDeps = fetchNpmDeps {
    name = "reins-web-npm-dependencies";
    src = fs.toSource { root = ../../../reins/web; fileset = manifests; };
    hash = "sha256-QRLIluWhkFjAq9jSVZiqwnD6cCkJ5vhcfF4ATMjQFaY=";
  };
  buildPhase = ''
    runHook preBuild
    npm --prefix reins/web run typecheck
    npm --prefix reins/web run build
    runHook postBuild
  '';
  doCheck = true;
  checkPhase = ''
    runHook preCheck
    npm --prefix reins/web test
    runHook postCheck
  '';
  installPhase = ''
    mkdir -p "$out/share/reins"
    cp -r reins/web/dist/reins-web "$out/share/reins/web"
  '';
}
