# Reins web

The signed-in view of Reins (inbox, sessions, hosts) in strict TypeScript, without a framework or a bundler.

- `src/app.ts` renders and holds what the person typed (memory only, one account); `src/view-model.ts` is the pure
  part; `src/dom.ts` builds DOM without markup strings and patches it in place (`morph`); `src/main.ts` asks the
  account service who is signed in and mounts one `App` per account beside the shared account module.
- `src/live.ts`, `link.ts`, `browser-link.ts`, `model.ts` are the transport and store (another owner). The view uses
  only the `Live` interface.
- `src/reins.css`: every class is prefixed `r-`; tokens come from `shared/ui-web/tokens.css`.
- `public/theme.js` repeats the contract of `shared/ui-web/theme-init.js`, which accepts only the four older
  applications; replace it by the shared script once that knows `data-app="reins"`.

```sh
nix develop .#reins --command bash -c 'cd reins/web && npm ci && npm run build && npm test && npm run test:browser'
```

`npm run build` writes `dist/reins-web/index.html` and `dist/reins-web/assets/`: `tsc` emits with `rootDir: ..`, so the
modules land under `assets/web/src/` and the generated contract under `assets/generated/typescript/`, and the relative
`.js` specifiers of the sources resolve in the browser as written. The shared design system and account module are
copied unchanged to `assets/ui/` and `assets/account/` (`UI_WEB_ROOT`, `ACCOUNT_WEB_ROOT` override their sources).

`npm test` compiles `src` and `tests/*.ts` to `.cache/test/` (same layout: `.cache/test/web/src/*.js`) and runs
`tests/*.test.mjs` on the compiled modules. `npm run test:browser` runs `tests/browser.mjs`: the production `App` over
`tests/dummy-live.ts` in the pinned Chromium, served by the test's own loopback server.
