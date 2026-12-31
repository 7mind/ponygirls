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
      ../../../shared/account-web/account-ueba.js
      ../../../shared/account-web/account.css
      ../../../shared/ui-web/theme-init.js
      ../../../shared/ui-web/tokens.css
      ../../../shared/ui-web/components.css
      ../../../shared/ui-web/icons.js
      ../../../shared/ui-web/query-combobox.js
      ../../../shared/ui-web/overlay-menu.js
      ../../../shared/ui-web/overlay-menu.d.ts
      ../../../shared/ui-web/fonts
    ];
  };
  npmDeps = fetchNpmDeps {
    name = "reins-web-npm-dependencies";
    src = fs.toSource { root = ../../../reins/web; fileset = manifests; };
    hash = "sha256-hOC5vnh0TpLq8I7KutJOib3LcW27S9D9nfGXZu28Ex4=";
  };
  buildPhase = ''
    runHook preBuild
    mkdir -p reins/ui && cp shared/ui-web/overlay-menu.d.ts reins/ui/overlay-menu.d.ts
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
