# The dashboard's sources (blabber/web) with what its build and its tests read: the contract's generated TypeScript, the
# exact response shapes it reads every answer through (blabber/api-shapes), the contract suite (its in-memory service is what the Node and browser cases run against), the shared design system,
# account module and Models view (the view's three files; for the browser cases its scenario for a dashboard and the example answers of its plane, which the cases' page origin answers
# with), the Pi client's settings contract (view 0k) and the JUnit gate. Nothing else of the repository is an input.
{ lib }:
lib.fileset.toSource {
  root = ../../..;
  fileset = lib.fileset.unions [
    ../../../blabber/web/package.json ../../../blabber/web/package-lock.json ../../../blabber/web/index.html
    ../../../blabber/web/tsconfig.json ../../../blabber/web/vite.config.ts ../../../blabber/web/public
    ../../../blabber/web/src ../../../blabber/web/tests ../../../blabber/web/tests-browser
    ../../../blabber/generated/typescript ../../../blabber/api-shapes ../../../blabber/contract-suite/src
    ../../../shared/ui-web/tokens.css ../../../shared/ui-web/components.css ../../../shared/ui-web/theme-init.js ../../../shared/ui-web/icons.js
    ../../../shared/ui-web/query-combobox.js ../../../shared/ui-web/query-combobox.d.ts
    ../../../shared/ui-web/overlay-menu.js ../../../shared/ui-web/overlay-menu.d.ts
    ../../../shared/ui-web/react
    ../../../shared/ui-web/fonts ../../../shared/ui-web/tests/census.mjs
    ../../../shared/account-web/account.js ../../../shared/account-web/account-client.js ../../../shared/account-web/account-ueba.js ../../../shared/account-web/account.css
    ../../../shared/models-web/models.js ../../../shared/models-web/models-client.js ../../../shared/models-web/models-ueba.js ../../../shared/models-web/models.css
    ../../../shared/models-web/tests/e2e/view.mjs ../../../shared/model-http/src/test/resources/models-answer-examples.json
    ../../../scripts/junit-gate.py
    # The Pi client's settings contract, which view 0k's example is checked against.
    ../../../nix/pkg/pi-extensions/ponygirls-blabber/src/settings.ts
  ];
}
