# Unit V6: Blabber mounts the Models view: plan (part A, from reading)
Of 2026-12-06, at `9b1a33524`. **[C]** read there by the author; **[I]** inferred; the rest is proposed; nothing was
built or run. `S/` is `blabber/server/src/main/scala/blabber/`, `W/` is `blabber/web/`; "point n" and "pilot Pn" are
section 4 and the places of `v4-haystack-mounting-plan.md`. **Q1**, **Q2**: section 5.
## 1. The places, each against the pilot's
Server. V1's four (its §6) are confirmed at their lines **[C]** but one: the ClickHouse storage gets no store.
- **P1** (point 1; pilot P1, P6) `S/retrieval/SearchIndex.scala:32-33`: both clients, of queries and of documents, take
  the one recorder; `S/IndexStart.scala:106-109` draws it with the writer id where the storage built keeps readings.
- **P2** (point 2; pilot P2) `S/IndexStart.scala:133-136`: the unit that runs `Adoption.record` then reads
  `ledger.current`; `IndexEmbedding` (`:25`) carries that adoption with the recording, as one `MeasuredEmbedding`.
- **P3** (point 3; pilot P3 to P5) `S/storage/BlabberStorage.scala:49-55`: a port `ModelMeasurements` and a member
  `models: Option[ModelMeasurements]` (the profiled storage is built inside `StoreOpening.profiled`, so the storage
  says it, not `Main.opened`). `PostgresBlabberStorage.scala:26-52,76` gives the adapter's readings on both admissions,
  the ledger's history and `retrieval.probe`; `ClickHouseBlabberStorage.scala:45`, `MemoryBlabberStorage.scala:33` none.
- **P4** (points 4, 5; pilot P6 to P8) new `S/ServingModels.scala`: loop and plane with `clock`, `sleep` and the log as
  parameters, one key, `rebuilding` false, readings that hold nothing without a block. `S/Main.scala:173-211`: the line
  `blabber: models view: not on this store`; the loop the fifth member of the `parTupled` (`:211`), after `ready`.
- **P5** (point 6; pilot P9, P10) `S/http/Http.scala:26-27`: a parameter `models` (constructed at `Main.scala:198`,
  `HttpFixture.scala:273`); `:129-181` its case before the account plane's, labelled `models`; `:42-54` a refusal's
  answer taken out of `failure` for the plane's `refused`. `Callers.scala:16-29`: `Admission.Models`, no actor (Q2).
- No pilot P11: `WebRoot.scala:61,79,195` serves every file, unhashed names `no-store` **[C]**. **P6** the two READMEs.
Web. V2's (its §8) are confirmed **[C]** but `source.nix`: the account files are its line 14.
- **P7** (point 7; pilot P13 to P16) `W/index.html:16,22`; `W/vite.config.ts:17-26`; `nix/pkg/blabber/web.nix:6-9,26`
  (`MODELS_WEB_ROOT`); `nix/pkg/blabber/source.nix:14`: the three files, and for the browser cases
  `shared/models-web/tests/e2e/view.mjs` and `shared/model-http/src/test/resources/models-answer-examples.json`.
- **P8** (pilot P17 to P20) `W/src/router.ts:16`, `W/src/App.tsx:67-86`: `useRoute` returns for `#models…` as for
  `#account…` unless the server is known to have no view, and reads the fragment once when the 404 has come.
  `App.tsx:104-163`: the question once for each workspace (`state.serial`), a plain `fetch` outside `Api`; the outlet
  after the account's in `Session`, while signed in, not during a hold (the view's 401 dispatches `account:invalidate`).
- **P9** `App.tsx:224`: while the view is open (`models:route`) the body is `on-canvas`: on a room page the split shell
  does not scroll (an account page there is cut **[I]**; not changed). **P10** (pilot P21) `Masthead.tsx:62-66`: entry.
## 2. What of the pilot does not carry over as it is
- **Callers** **[C]**: a browser session (cookie `__Host-blabber` or `blabber-dev`); a bearer token, configured or
  issued, which agent sessions use; no share password. `ServiceCallers.admit` tells them by the credential: a token
  is `forbidden` (403, "this operation needs a browser session", `S/auth/Accounts.scala:52-61`), not Haystack's 401.
- **Admission** **[C]** (`Http.scala:57-60,75`; `Accounts.scala:124-135`): the version header, one allowed `Host`, at
  most one allowed `Origin`, one credential; no rate limit of a read exists. The plane's `invalid` and `not-found` are
  Blabber's, `unavailable` and `internal` its `unavailable` with `Retry-After`. **The second check**: `callers.recheck`
  when the plane has answered, whatever it answered; a success is delivered renewed and labelled, a refusal neither.
- **Storages, stop** **[C]**: on ClickHouse the 404 is `Http.scala:180`'s. TERM or INT ends the `race` of
  `Main.scala:146-147`; the pool (`:41`) outlives the loops. One `serve` a deployment (the module's unit, `:660`).
- **Dashboard** **[C]**: an unknown fragment becomes `#/rooms`; the policy is the server's header (`WebRoot.scala:53`)
  and the `<meta>`. **The frozen contract** (`blabber.api` 0.2.0): no type, route table, shape or suite file changes.
- **The browser run** **[C]** (`nix/tests/blabber-browser.nix`; `W/README.md`, "Tests"): the built page against the
  contract suite's in-memory service on manual clocks: no server, no real time, no bound of the run (120 s a case).
  The one browser run on the native executable is the integration driver (`blabber/integration`), by hand (Q1).
## 3. Tests, each with what it fails without; the states; the mutations
- **S1, S3, S4** new `PostgresModelsMountSuite` (the start as `IndexStartContract` composes it, `ManifestServer`, P4
  under a clock the case moves, the real routes): a post and a semantic search, then a boundary: a completed call of
  each purpose, one message embedded (P1, P4); the hold; no block (nothing read); a restart under another manifest (P2).
- **S2** there (P5): nobody 401 with the store's statements unchanged; a token 403; a token beside the cookie 401; no
  actor needed; another path and a `POST` 404; a query 400; a failing store 503 with `Retry-After`; a caller gone
  while the readings were read 401, also where the read failed; one `no-store`; a refusal sets no cookie.
- **S5** `PostgresMainSuite`, `ClickHouseMainSuite` (`Main` in a child JVM): after a post, a search and TERM the minute
  in progress is stored; on ClickHouse the start's line and 404 (P3, P4). **S6** `WebRootSuite`: the three names.
  **N** `tests-native`: a session 200, a token 403, nobody 401. **U** `W/tests/router.test.ts`: the fragments (P8).
- **B1 to B5** new `W/tests-browser/models.browser.ts`, the harness answering `/api/models/v1` with the plane's example
  answers: 404 (no entry, no outlet, `#models` replaced); 503 and no answer (the entry, the view's notice); the
  navigation (a first load at `#models` and `#models?x`, a scrolled list, a room page, Back, the same outlet and
  parent, sign-out); V2's `modelsViewFlow`; no `securitypolicyviolation`, no `style`. **States covered**: without a
  block the mockup's page ("Not configured: word search only"; no Index, no Performance, no history asked); with one a
  declared model (card, "of N messages", earlier models, Range and Calls, six tiles, four charts, no "Model"). The
  module's other states are its own suite's. **B-real** (Q1): the recorded point on the native executable.
- **Mutations**, each alone: the route without `admitted`; without the second check; a token admitted; the actor
  required; the recorder given to one client; to none; the loop not started; the plane given the store without a
  block; the 404 on ClickHouse turned into an empty answer; `internal` not mapped; the entry offered on a 404; the
  fragment not let through; the `models:route` listener removed; the hashed-name pattern taking `models-client.js`.
- **Runners**: `blabber/scripts/test-{postgres,clickhouse,native}.sh`; `npm test`, `npm run test:browser`; `run.sh`.
## 4. On-demand checks
None of `AGENTS.md`'s list guards what changes (`backend-coassembly`: the Baboon runtime and the contract's build
settings, unchanged). Blabber's own, by hand: the integration driver, about a minute for part C once its tools exist.
## 5. What asks a ruling
- **Q1** R6 names a browser scenario that waits a real minute on the native executable; Blabber's browser check has no
  server and no real time. (a) One more scenario of the integration driver's part C (its rendering has an embedding
  block), with its own 90 s deadline inside its stated limit, run by hand three times and timed. (b) None: S5 and N
  alone show the loop and the route outside the JVM suites, and nothing shows the page on the real server's answers.
  (c) A new flake check with a server and Chromium. Recommended: (a). Nothing else of this plan depends on it.
- **Q2** The module sends the cookie and `Accept` only, so the route cannot ask for `X-Account-Actor`, which every
  browser-session route but `whoami` and the socket requires. (a) Admitted without it, as those two: the figures are
  the whole service's and name no account. (b) A change of `shared/models-web`. Recommended: (a); built so.
