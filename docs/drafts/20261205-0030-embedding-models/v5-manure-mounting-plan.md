# Unit V5: Manure mounts the Models view: plan (part A, from reading)

Of 2026-12-06, from the worktree at `9b1a33524`. **[C]** read there by the author; **[I]** inferred; the rest is
proposed. Nothing was built or run. `B/` is `manure/backend/src/main/scala/manure/`, `W/` is `manure/web/dashboard/`,
`T/` is `manure/tests/`. "§4.n" is point n of section 4 of the pilot's plan (`v4-haystack-mounting-plan.md`).

## 1. The places, each against the pilot's point
Server. Of V1's four (its §6), `Search.scala:304` stands; the store is `PostgresSearch.scala:112`, the loop
`Main.scala:226`, the route `Http.scala:947` **[C]**.
- **§4.1** `B/Search.scala:300-306`, `SearchEmbedding.bind`, where the one client of the worker and of every query is
  made (`:257-264`): it draws the recorder and the writer id and gives the client the recorder in place of `noop`.
- **§4.2** `B/Search.scala:112-116`: `IndexOpening.record` keeps `ledger.current`, read after `Adoption.record` in
  the start's unit (`B/PostgresSearch.scala:61`), for a new `adopted`; `B/Main.scala:196` answers the opening and
  `:126` binds from it. The key is made once, in `bind`, where the opening and the binding meet.
- **§4.3** `B/PostgresSearch.scala:112-119`: `PostgresSearchStore` gives a new port `ModelMeasurements`: the readings
  (`PostgresModelReadings(AdapterTables, "manure")`) on the request admission and on `database.background`, the
  ledger's history (`:16`), the opened index's probe with `ProbeDeadline` (beside `units`, `:76`). The tables come
  with the adapter's fifth migration in the start's unit (`:59-60`) **[I]**.
- **§4.4** new `B/ServingModels.scala`: the port, the recording, the loop and the plane's inputs, with `clock`,
  `sleep` and the log as parameters; the graph makes it with the process's own (`plugins/ManurePlugin.scala:77-103`).
- **§4.5** `B/Main.scala:226`: the loop is the third member of the `parTupled`, beside the sweeper and the worker.
- **§4.6** `B/Http.scala:947`: the case before `api`, whose last line (`:431`) is the catch-all; `:31` a parameter
  `models: ServingModels`. **§4.7** `:387`, `:435`: the three names. Texts: `manure/backend/README.md:273-284,374-388`.

Web. V2's (its §8) are confirmed but for their lines **[C]**.
- Three symbolic links in `W/` beside the account's; `W/index.html:13,16` (sheet and script after the account's, and
  after `app.js`, whose observed `fetch` the module then takes); `:55-56` the entry (icon `activity`), a group of its
  own before "Sign out", hidden until the server said it has the view.
- `W/app.js:252,288,492`: a fragment that begins `#models` is not read, left by no answer and not routed;
  `:648-673` the question, once after sign-in, and the outlet after the account's, a child of `body` as `main` is;
  `:590-617` both gone at sign-out; `:1277` `models:route` beside `account:route`, both kept as states.
- `W/current-protocol.js:188-193`: a 503 of Manure under `/api/models/` is Manure's answer, not a gateway's.
- Packaging: `nix/pkg/manure/package.nix:9-12,30` (the three files copied over the links) and
  `nix/pkg/chronicle/source.nix:127` (`shared/models-web` in the target tests' source, where the links resolve).

## 2. What of the pilot does not carry over
- **Storage.** PostgreSQL only: `build.sbt:201` gives the server `retrievalPostgres` and no ClickHouse module, no
  key of `Config.scala:176` selects a store, `ManurePlugin.scala:28` says so, and `clickhouse` occurs in `B/` in
  comments only **[C]** (searched). No choice of store, no server without the view, no 404 of its own.
- **The graph is wired before the start** (`Main.scala:112-126`). As `SearchEmbedding.client` and `binding` are read
  late, `ServingModels` reads what was bound when the loop and the plane are asked for; a server with a block asked
  before its start bound it is a fault, never a lexical-only answer.
- **Callers.** A browser session (`Accounts.browser`); a bearer token, configured or issued (`Accounts.bearer`);
  both at once; nobody; on a content host or mount the grant cookie, a redeemed grant and the share password, which
  never reach a management route (`Http.scala:944-947`). Told apart by the kind of the one credential (`:86-93`).
- **Admission.** `context` (`:55-85`: host, port, TLS or trusted proxy), the request's deadline (`:948`), the bound of
  requests in flight (`Main.scala:212`). Then, as `GET /api/account/v1` (`:237-262`): an offered `Origin` is the
  management origin (`forbidden`); the credential's lookup; only the cookie kind (`unauthorized`). Then the plane,
  then `Accounts.browser` again, as `dispatch` checks after its wait (`:322-330`): a session ended meanwhile is
  `unauthorized`. A success renews the cookie, a refusal does not. Manure limits the rate of mutations only.
- **Refusals** are the failure of every management path (`:144-150`): `not-found`; `invalid` as `bad-envelope`;
  `unavailable` and `internal` as `unavailable` with `Retry-After`. No access log exists: R7 has no row here.
- **The wire contract** (Baboon `manure.api` 1.0.0): nothing enters it; `Capabilities` gains no member.
- **Processes and stop.** One `serve` a payload root (its claim, `Main.scala:104`): one writer at a time, a restart
  is a new writer; `migrate` runs no loop. TERM cancels the `parTupled`; the loop's last write runs while the pool,
  acquired before the graph (`:109`), is open **[I]**. Every unit runs under the root lease, these too.
- **Dashboard.** No build, no router module. The policy is the header of `Http.scala:447` (`style-src 'self'`). An
  unknown fragment is the list with its parameters read (`common.js:77-83`). With two modules the navigation mark
  needs both states: an event alone marks an entry current when one page closes under the other.
- **In memory** (the tests' store) there is no view: the mount suite runs on PostgreSQL; the four adapters built by
  hand (`HttpContract.scala:39,1495`, `AccountHttpContract.scala:59`, `ValuesHttpContract.scala:26`) get the view of
  a lexical-only server from the fixture.

## 3. Tests, each with what it fails without
Server: `ModelsMountPostgresSuite` (new): `Main.resourcesWatching`, `ControlledEmbedding`, the suite's
`ServingModels` and `Http` over the started services under a clock the case moves.
- **S1** an upload finished, a poll of the worker, a semantic query, a boundary: a completed call of each purpose,
  one artifact embedded (§4.1: no entry; §4.5: no minute; the probe: no `index`). **S1b** a restart under another
  manifest: no `index` until the first write, the earlier count kept (§4.2).
- **S2** nobody 401 with no statement; a token 401; both 400; a foreign `Origin` 403; a session 200, one `no-store`,
  renewed. **S2b** another path or method 404, a query 400, a failing store or answer 503, none renewed. **S2c** a
  session ended while the read ran or failed: 401. **S3** the hold: `changed`; `model-identity` in the next minute.
- **S4** no block: `embedding: null`, no loop, no row; nothing answered or read of an earlier server's rows (C1).
- **S5** the process (`T/test_target_models.py`, new): after an upload, a query and TERM the store holds the minute
  in progress with a call of each purpose. **S6** the three names in `HttpContract`'s case of the assets.
- Web units (`T/browser/routes.test.mjs`, `current-protocol.test.mjs`): a models fragment read as nothing unless
  the server has no view; Manure's 503 under `/api/models/`.
- Browser (`T/test_browser_models.py`, `T/browser/models.mjs`, new; a server with a declared block, one without):
  **B5** the question answered 404 in the browser: no entry, no outlet, asked once. **N1** 503 and no answer: the
  entry, the view's notice. **B4** a first load at `#models`, no entry current, a scrolled list and Back, sign-out.
  **C2** `#models?project=notes` loaded, and set while the answer is held. **B2** V2's `modelsViewFlow` through
  "Account settings". **B3** no policy violation and no `style` in the outlet, inside the others. **B1**, last: a
  real minute boundary under one deadline of 90 s, the index line and a recorded point.
- Mutations, each alone: the plane outside the admission; no second check; a token admitted; no origin rule; a
  refusal renewed; `noop` for the recorder; the loop not started; the loop detached from the pool's scope; a key off
  the writer's; the probe `none`; the store's readings without a block; a refusal mapped elsewhere; a name left
  out; the entry on a 404; the fragment routed; `models:route` not heard.

## 4. Runs and on-demand checks
`manure/scripts/test-backend.sh` (JVM, both legs); `manure/scripts/test-target.sh` (the target suite: Python cases,
Node units, every browser class): `jvm` for single cases, `native` through `manure/scripts/test.sh target` for the
three timed runs. Its bounds: 1800 s (`test-target.sh:73`) and, in the check, 420 s at eight shards
(`nix/tests/manure-native.nix:47`). No on-demand check guards what changes: no module, no edge rule (nginx passes
`/` whole, `nix/nixos/manure.nix:606,615`), no root authority, no Baboon setting. `.#onDemand.manure-vm`: not timed.

## 5. What needs a ruling
Nothing. Two readings are the author's and go into the report: the account read's `Origin` rule on the route
(Manure's one precedent of a `GET` for a session only), and the question asked once although every server answers.
