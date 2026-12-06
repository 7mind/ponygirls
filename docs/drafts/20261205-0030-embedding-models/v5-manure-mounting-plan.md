# Unit V5: Manure mounts the Models view: plan (part A, from reading)

Of 2026-12-06, at `9b1a33524`. **[C]** read there by the author; **[I]** inferred; the rest is proposed. Nothing was
built or run. `B/` is `manure/backend/src/main/scala/manure/`, `W/` is `manure/web/dashboard/`, `T/` is
`manure/tests/`. "§4.n" is point n of section 4 of the pilot's plan (`v4-haystack-mounting-plan.md`).

## 1. The places, each against the pilot's point
- **§4.1** `B/Search.scala:300-306`, `SearchEmbedding.bind`, where the one client of the worker and of every query is
  made (`:257-264`): it draws the recorder and the writer id and gives the client the recorder in place of `noop`.
- **§4.2** `B/Search.scala:112-116`: `IndexOpening.record` keeps `ledger.current`, read after `Adoption.record` in
  the start's unit (`B/PostgresSearch.scala:61`); `B/Main.scala:196,126` bind from the opening: one key, made there.
- **§4.3** `B/PostgresSearch.scala:112-119`: `PostgresSearchStore` gives a new port `ModelMeasurements`: the readings
  (the adapter's tables, which its fifth migration brings in the start's unit, `:59-60` **[I]**) on the request
  admission and on `database.background`, the ledger's history (`:16`), the index's probe with `ProbeDeadline`.
- **§4.4** new `B/ServingModels.scala`: the port, the recording, the loop and the plane's inputs, with `clock`, `sleep`
  and the log as parameters; the graph makes it (`plugins/ManurePlugin.scala:77-103`). **§4.5** `B/Main.scala:226`:
  the loop is the third member of the `parTupled`, beside the sweeper and the worker; `rebuilding` is false.
- **§4.6** `B/Http.scala:947`: the case before `api`, whose last line (`:431`) is the catch-all; `:31` a parameter
  `models: ServingModels`. **§4.7** `:387`, `:435`: the three names. Texts: `manure/backend/README.md:273-284,374-388`.
- **§4.7, web** (V2's §8 **[C]**): three symbolic links in `W/`; `W/index.html:13,16` (sheet and script after the
  account's and after `app.js`, whose observed `fetch` the module takes), `:55-56` the entry; `W/app.js:252,288,492`
  (a fragment that begins `#models` is not read and not routed), `:648-673` (the question, once after sign-in; the
  outlet, a child of `body` as `main` is), `:590-617`, `:1277` (`models:route`); `W/current-protocol.js:188-193`.
- Packaging: `nix/pkg/manure/package.nix:9-12,30` (the three files copied over the links) and
  `nix/pkg/chronicle/source.nix:127` (`shared/models-web` in the target tests' source, where the links resolve).

## 2. What of the pilot does not carry over
- **Storage.** PostgreSQL only: `build.sbt:201` gives the server `retrievalPostgres` and no ClickHouse module, no
  key of `Config.scala:176` selects a store, `ManurePlugin.scala:28` says so, and `clickhouse` occurs in `B/` in
  comments only **[C]** (searched). No server is without the view. The tests' store in memory has none: the mount
  suite runs on PostgreSQL, and the four adapters built by hand get a lexical-only server's view from the fixture.
- **The graph is wired before the start** (`Main.scala:112-126`). As `SearchEmbedding.client` and `binding` are read
  late, `ServingModels` reads what was bound when the loop and the plane are asked for; a server with a block asked
  before its start bound it is a fault, never a lexical-only answer.
- **Callers.** A browser session (`Accounts.browser`); a bearer token, configured or issued (`Accounts.bearer`);
  both at once; nobody; on a content host or mount the grant cookie, a redeemed grant and the share password, which
  never reach a management route (`Http.scala:944-947`). Told apart by the kind of the one credential (`:86-93`).
- **Admission.** `context` (`:55-85`: host, port, TLS or trusted proxy), the request's deadline (`:948`), the bound of
  requests in flight (`Main.scala:212`). Then, as `GET /api/account/v1` (`:237-262`): an offered `Origin` is the
  management origin (`forbidden`); the credential's lookup; only the cookie kind (`unauthorized`). Then the plane,
  then `Accounts.browser` again, as `dispatch` checks after its wait (`:322-330`). A success renews the cookie, a
  refusal does not. Manure limits the rate of mutations only.
- **Refusals** are the failure of every management path (`:144-150`): `not-found`; `invalid` as `bad-envelope`;
  `unavailable` and `internal` as `unavailable` with `Retry-After`. No access log exists: R7 has no row here.
  **The wire contract** (Baboon `manure.api` 1.0.0): nothing enters it; `Capabilities` gains no member.
- **Processes and stop.** One `serve` a payload root (its claim, `Main.scala:104`): one writer at a time. TERM
  cancels the `parTupled`; the loop's last write runs while the pool (`:109`) is open **[I]**, under the root lease.
- **Dashboard.** No build, no router module; the policy is the header of `Http.scala:447` (`style-src 'self'`). An
  unknown fragment is the list with its parameters read (`common.js:77-83`). The navigation mark needs both
  modules' states: an event alone marks an entry current when one page closes under the other.

## 3. Tests, each with what it fails without
Server: `ModelsMountPostgresSuite` (new): `Main.resourcesWatching`, `ControlledEmbedding`, the suite's
`ServingModels` and `Http` over the started services under a clock the case moves.
- **S1** an upload finished, a poll of the worker, a semantic query, a boundary: a completed call of each purpose,
  one artifact embedded (§4.1: no entry; §4.5: no minute; the probe: no `index`). **S1b** a restart under another
  manifest: no `index` until the first write, the earlier count kept (§4.2).
- **S2** nobody 401 with no statement; a token 401; both 400; a foreign `Origin` 403; a session 200, one `no-store`,
  renewed. **S2b** another path or method 404, a query 400, a failing store or answer 503, none renewed. **S2c** a
  session ended while the read ran or failed: 401. **S3** the hold: `changed`; `model-identity` in the next minute.
  **S4** no block: `embedding: null`, no loop, no row; nothing answered or read of an earlier server's rows (C1).
- **S5** the process (`T/test_target_models.py`, new): after an upload, a query and TERM the store holds the minute
  in progress with a call of each purpose. **S6** the three names in `HttpContract`'s case of the assets. Web units
  (`T/browser/routes.test.mjs`, `current-protocol.test.mjs`): the fragment; Manure's 503 under `/api/models/`.
- Browser (`T/test_browser_models.py`, `T/browser/models.mjs`, new; a server with a declared block, one without):
  **B5** the question answered 404 in the browser: no entry, no outlet, asked once. **N1** 503 and no answer: the
  entry, the view's notice. **B4** a first load at `#models`, no entry current, a scrolled list and Back, sign-out.
  **C2** `#models?project=notes` loaded, and set while the answer is held. **B2** V2's `modelsViewFlow`. **B3** no
  policy violation, no `style` in the outlet. **B1**, last: a real minute boundary under one deadline of 90 s.
- Mutations, each alone: the plane outside the admission; no second check; a token admitted; no origin rule; a
  refusal renewed; `noop` for the recorder; the loop not started, or detached from the pool's scope; a key off the
  writer's; the probe `none`; the store's readings without a block; a refusal mapped elsewhere; a name left out;
  the entry on a 404; the fragment routed; `models:route` not heard.

## 4. Runs, on-demand checks, rulings
`manure/scripts/test-backend.sh` (JVM, both legs); `manure/scripts/test-target.sh` (the target suite: Python cases,
Node units, every browser class): `jvm` for single cases, `native` through `manure/scripts/test.sh target` for the
three timed runs, against 1800 s (`test-target.sh:73`) and the check's 420 s at eight shards
(`nix/tests/manure-native.nix:47`). No on-demand check guards what changes: no module, no edge rule (nginx passes
`/` whole, `nix/nixos/manure.nix:606,615`), no root authority, no Baboon setting. **No ruling is needed.** Two
readings of the author go into the report: the account read's `Origin` rule, and a question every server answers.
