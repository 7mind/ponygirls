# Unit V4: Haystack mounts the Models view: plan (part A, from reading)

Of 2026-12-05, from the worktree at `1920f8e46`. **[C]** read there by the author; **[VP]** read in the uncommitted
files of `agent/em-vp`'s worktree, 17:10 to 17:33 UTC, which may change (no README of the probe was there: V1's note 1.4
as it amends it and its Scaladoc were read); **[I]** inferred; the rest is proposed. Nothing was built or run. `S/` is
`haystack/server/src/main/scala/haystack/`, `W/` is `haystack/web/`. **R1** to **R7**: section 7.

## 1. The places, and the owner of each change
Server, 12. V1's four (its §6) are confirmed at their lines **[C]**; its "both storages" is corrected in P4.
- **P1** `S/EmbeddingStart.scala:46-47`: `bound` takes the telemetry in place of `noop`. Owner: the start, which makes
  the one client that the worker and every query share (`HaystackRetrieval.scala:105,112`, `Http.scala:29`).
- **P2** `S/EmbeddingStart.scala:27`: `record` keeps `ledger.current`, read after `Adoption.record` in the same unit,
  for a new `adopted`: the shared `record` answers `Unit`, and the loop's key is the adoption as the ledger gave it.
- **P3** `S/storage/HaystackStorage.scala:97`, beside `IndexManifests`: a port `ModelMeasurements`: the readings for the
  plane and for the loop, the `AdoptionHistory`, `probe(clock)`. Owner: the storage, which no backend's handle leaves.
- **P4** `S/storage/postgres/PostgresStorage.scala:34-42,79` gives it: `PostgresModelReadings(AdapterTables, …)` over
  `database` and `database.background`, `manifests…history`, `retrieval.probe(…, ProbeDeadline)` **[VP]**; the tables
  come with the adapter's fifth migration where a start opens its index (`:63`) **[I]**. ClickHouse's: untouched.
- **P5** `S/Main.scala:120-134` (`Opened`, "the one place that names a backend"): a member for the store's measurements:
  PostgreSQL's; for ClickHouse none, the reason written there. Owner: `Main`; all below reads this value.
- **P6** `S/Main.scala:189-211`: with measurements, a `ModelRecorder` and a drawn writer id before the binding (`:211`);
  without, `bound(EmbeddingTelemetry.noop)` and a line `haystack: models view: not on this store`. **P7** `:219,225`:
  `Http` is given the models; the loop is the fourth member of the `parTupled`. **P8** new `S/ServingModels.scala`: the
  loop and the plane's inputs, with `clock`, `sleep` and `say` as parameters: `Main` and the suite run one composition.
- **P9** `S/http/Http.scala:27`: a parameter `models: Option[ServingModels]`, no default (six constructions in the tests
  say `None`). **P10** `:140-147,221,227`: the plane beside `accountPlane`; its case before the catch-all of `/api/`;
  the access log's label. **P11** `:247`: the three names among the fixed entries.
- **P12** `haystack/server/README.md:288,716`, `haystack/docs/operations.md`: the port, the retention, ClickHouse.

Web, 10. V2's (its §8) are confirmed at their lines **[C]** but one: `source.nix:122`, not `:121`. No Nix module and no
option changes: the modules' nginx serves the web root and passes `/api/` on (`nix/nixos/haystack.nix:423-432`) **[C]**.
- **P13** `W/index.html:16,22`: `/models.js` after `/account.js`, `/models.css` after `/account.css`. **P14**
  `W/vite.config.ts:16-22`, **P15** `nix/pkg/haystack/web.nix:3-6,22`: the three files and their root. **P16**
  `nix/pkg/chronicle/source.nix:122`: `shared/models-web` for the browser tests.
- **P17** `W/src/router.ts:18,40,56`: the second prefix. **P18** `W/src/App.tsx:50,232` skip it; `:220-229`
  `models:route` beside `account:route`; `:273,284,289` nothing current or active while the view is open. **P19**
  `:298`: the routed outlet beside the account's, under `div.app-shell`.
- **P20** `App.tsx:89-98,146`: whether the server has the view, asked once at sign-in as `readAdmin` asks the profile
  (**R3**). **P21** `W/src/Masthead.tsx:74-76`: the entry (icon `activity`), a group of its own before "Sign out", where
  there is a view. **P22** `haystack/quick-ui.sh:58` (the preview's stale check), `W/package.json:12` (the leg).

## 2. The lifecycle
- **Recorder and loop**: the recorder is made before `Main.scala:211`, where the one client is made; the hold is inside
  that client, and a held call is told `ended(Failed(model-identity))` and counted. The loop starts at `:225`, after
  `haystack: ready`. A start that fails earlier never ran it; a failing member cancels it as a stop does.
- **Stop**: TERM or INT ends the `race` (`:181`); the members are cancelled together and awaited; the loop writes what
  waits and the minute in progress within `StopDeadline` (5 s) while the pool, the outermost resource (`:34`), is open
  **[I]**. A JDBC transaction is not cancellable (`JdbcDatabase.scala:17-18`): a unit in hand ends first.
- **No embedding block** (PostgreSQL): no recorder, no loop; the plane has no binding and answers `embedding: null`,
  reading nothing (`ModelsPlane.scala:152`). V1's 3.3 says "every serving process", its §6 "no loop" (**R4**).
- **Who writes**: `serve` only, never `migrate` or another command; both Nix modules run one `serve` a deployment
  (`nix/nixos/haystack.nix:343-365`) **[C]**, and a restart is a new writer id. No code was found that refuses a second.
- **`rebuilding`** is `IO.pure(false)`. **No annotation model**: `S/` calls none **[C]** (searched).

## 3. The route
- **Where**: `handled(authed(r)(a => … plane.routes(r)))` in `Http.scala`: Haystack's admission (`:66-69`), the plane,
  then the second check and the session's renewal (`:71-78`), as every handler of Haystack that waits; `authorized` is
  then the constant yes (**R2**). `refused`: `not-found` as `:221`; `invalid` as `bad-envelope`, which `:63` raises
  first; `unavailable` and `internal` as `unavailable`, as Haystack answers every failure that is no refusal (`:110`).
- **Who gets what**: signed out, 401 `unauthorized`, nothing read; signed in, 200; on ClickHouse, 404 from `:221`. An
  API token (the `/api/v1` operations serve one, `:51-52`) is refused, 401 "browser session required" (Haystack's words,
  `AccountService.scala:59`), by `a.cookie`, the live socket's test (`:276`): the owner named signed-in users (**R1**).
- **Content security policy**: the `<meta>` of `W/index.html:6-9` (scripts, styles, connections, images: `'self'`);
  neither the server (`:248`) nor the modules' nginx adds a header **[C]**. The module asks its own origin, loads a
  script and a sheet from it, draws SVG in the document and writes no inline style: it meets it **[I]** (B3).
- **"of N records"**: the probe counts the records whose creator and last author allow indexing
  (`HaystackRetrieval.scala:64-65`) **[VP]**; the page says "of N records" and no more, so N is below the service's
  records, unsaid, where an account refuses (**R5**). The hold's sentences hold (`server/README.md:203-215`).

## 4. Common to the three mountings, and Haystack's own
Haystack's own: the store's choice in `Main.opened`, no view on ClickHouse and the web's question; `authed`'s second
check and renewal; a token told by `a.cookie`; the `<meta>` policy. Common (Manure's and Blabber's code was not read):
1. One recorder and one drawn writer id a serving process; the recorder is given to every embedding client it makes.
2. The loop's adoption is what the ledger answers as current inside the unit that ran `Adoption.record`.
3. The storage gives, beside its ledger: the readings (the adapter's tables) for the plane and, on the background
   capacity, for the loop; the history, read-only; the adapter's probe with `ProbeDeadline` (none without a profile).
4. One composition with `clock`, `sleep` and the log as parameters, which the process and its suite both run.
5. The loop beside the service's other loops, cancelled with them while the store is open; `rebuilding` false. Without
   an embedding block: no recorder, no loop, the plane without a binding (**R4**).
6. The plane's case before the service's catch-all of `/api/`, behind its admission of a browser session, and inside its
   wrapper where the service checks its caller again before delivery; `refused` in the service's own codes.
7. The three files as fixed-name entries, script and sheet after the account's; the routed outlet beside the account's;
   the router lets `#models` through as `#account`; `models:route` as `account:route`; the entry.
8. The tests of section 5; `view.mjs` runs with the page's clock installed before the dashboard loads.

## 5. Tests, each with what it fails without
In brackets: what a case fails without. Server: a new `ModelsMountContract` after `EmbeddingStartContract` (PostgreSQL,
the controlled embedding service, P8 under a clock the case moves). Browser: a new leg, `W/tests-browser/models.mjs`.
- **S1** a commit, one poll of the worker, a semantic query, then a minute boundary: `history/1h` has a completed call
  of each purpose, the summary one record embedded (P1: no call; P7, P8: no minute; the probe: no `index`).
- **S2** signed out 401 with the store's counts unchanged (`StorageAdapter.counted`); a token 401; another path and a
  POST 404; a query 400; a failing store 503; one `Cache-Control: no-store` each (`authed` first; `refused`).
- **S3** the hold: `identity.state` is `changed` with the reported id, and the next minute counts `model-identity` (the
  live binding). **S4** no block: `embedding: null` and no row after a minute (no loop). **S5** `EmbeddingMain` (the
  real `Main`): after a commit and TERM, PostgreSQL holds the minute in progress; on ClickHouse the route is 404 (P5 to
  P7). **S6** the three names in `StaticAssetsHttpTest.scala:31` and `static.test.mjs:16` (P11).
- **B1** "Models" from the user menu: the cards; after the first minute boundary of real time (at most 60 s; **R6**) the
  index line and a chart with a recorded point (P13 to P21; the loop in the native `Main`). **B2** V2's
  `modelsViewFlow`, routed, through "Account settings" and back (P17 to P19). **B3** the built page as the server serves
  it: no `securitypolicyviolation`, no `style` attribute in the outlet. **B4** a first load at `#models`; no preset
  current; Back restores the list (P18). **B5** the route answered 404: no entry (P20).

## 6. On-demand checks
Only the Haystack CLI's real-server leg, of AGENTS.md's list, guards what changes (routes, start): `npm run test:real`,
180 s by its script (`haystack/cli/tests/run-real.sh:11`); its ELF's build (`.#haystack.nativeArtifact`) was not timed.

## 7. What asks a ruling, and what was not established
- **R1** A token: refused (section 3), or served as on Haystack's other routes? **R4** No loop without a block (rows of
  an earlier time with one then stay unexpired)? **R5** "of N records": left, or a sentence in V2's module?
- **R2** The admission around the plane with `authorized` constant, or the admission as `authorized`, without the second
  check and the renewal? With the first, the view's refresh every 30 s renews the session's cookie.
- **R3** The web learns "no view" from one `GET /api/models/v1` at sign-in (404: nothing is offered); the other way is a
  member of Haystack's wire contract, which the CLI checks strictly (`haystack/cli/src/protocol.ts:25,58`).
- **R6** B1 waits a real minute boundary in a run bounded at 660 s that took 337 to 363 s
  (`haystack/scripts/test-browser.sh:7-11`); the other way is rows planted by SQL, which shows no real path.
- **R7** The access log's row of a Models request carries `userId` and `tokenId`, as every route's (`Http.scala:231`);
  "no account in any log line" is read as the unit's own lines. Is that meant?
- Not established: whether every controlled browser fixture answers 404 to a path it does not know (read in
  `shell.mjs:110` only); what the page's clock, moved two hours by `view.mjs`, does to Haystack's live connection;
  whether React re-creates `div.app-shell`; the native executable with the new classes.
