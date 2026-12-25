# Reins web

The signed-in view of Reins (inbox, sessions, hosts) in strict TypeScript, without a framework or a bundler.

- `src/app.ts` renders and holds what the person typed (memory only, one account); `src/view-model.ts` is the pure
  part; `src/notify.ts` is the pure part of the browser notifications (which items begin to wait, what is said);
  `src/markdown.ts` reads the Markdown of replies, prompts and item texts into a tree, without DOM;
  `src/dom.ts` builds DOM without markup strings and patches it in place (`morph`); `src/main.ts` asks the
  account service who is signed in and mounts one `App` per account beside the shared account module.
- `src/live.ts`, `link.ts`, `browser-link.ts`, `model.ts` implement the transport and the live state: inboxes,
  sessions and the recent messages of the session on screen. The view uses only `model.ts`.
- `src/reins.css`: every class is prefixed `r-`; tokens come from `shared/ui-web/tokens.css`.
- `assets/theme.js` is the shared theme loader from `shared/ui-web/theme-init.js`.

The fragment of the address says what is on screen: `#/inbox`, `#/inbox/<project>/<item>` (the first 12 characters
of the project's key, and the item's id), `#/sessions`, `#/sessions/<session id>`, `#/hosts`. The account pages keep
`#account/…`, which the view neither reads nor writes; they stand between its header and, on a narrow screen, its
tab bar, which lead back from them. A view, an item or a session that the person chose is an entry
of the browser's history; whatever else changes what is on screen replaces the current entry. A link names a session
by its id, not by its connection: it opens the first connected session of that id, also after its Pi reconnected.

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
