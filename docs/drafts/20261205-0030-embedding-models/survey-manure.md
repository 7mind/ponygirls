<!-- Survey report of a read-only agent, 2026-12-04, on main at 2cea0bd98. Statements are the agent's reading of the code; lines the design relies on were read again by the coordinator where the design says "checked". -->

# Manure: embedding, retrieval index and dashboard survey

## Summary

- Manure embeds artifact metadata only: name, every manifest path, tags, hostname and project path, one chunk (one vector) each. File contents are never embedded.
- Configuration is one optional top-level `embedding` JSON object, with every key required. Absent or null means lexical-only.
- The profile is `RetrievalProfile(endpoint.space,"manure-metadata-paths-v1")`. Hits report a different string, `policyId = "manure-metadata-paths-v2"`.
- The store is PostgreSQL only (`PostgresRetrieval`, namespace `"manure"`). `manureServer` does not depend on `retrievalClickhouse`.
- A changed embedding identity needs no operator step beyond a restart. Start-up registers the new profile row and re-`put`s every artifact; `put` sees `target_profile` differ and queues a job per ready artifact.
- Old publications are not served meanwhile. Semantic and hybrid answer 200 with only re-embedded artifacts and `pending = N`. Lexical is unaffected.
- Old profile rows, old generation rows, accepted vectors of completed old jobs and the old per-dimension HNSW index are not deleted by any code Manure calls.
- `EmbeddingClient` is built once in `Main` with `EmbeddingTelemetry.noop` and shared by queries and the single `IndexingWorker`.
- There is no status, health or metrics route. The only signals are `GetCapabilities.searchModes`, `SearchPage.pending`, per-hit profile/space ids and stderr lines of `IndexingEvent`.
- The dashboard is build-less vanilla ES modules with fragment routes and three nav entries (Artifacts, Upload, CLI). It shows the effective mode and a pending note; no model name, profile id or performance reading.
- No chart code or charting library exists in `manure/web/dashboard` or `shared/ui-web`. The dashboard CSP is `style-src 'self'`, and the server allowlists dashboard asset names.
- No Manure code computes byte bounds from `dimensions`. `maxResponseBytes` is an operator number checked only at response time.

---

## 1. Embedding configuration

**Keys.** `embedding` is one of the known top-level keys (`manure/backend/src/main/scala/manure/Config.scala:144`). It is parsed at `Config.scala:170-176`:

```scala
val endpoint = ponygirls.retrieval.EmbeddingEndpoint(field(e,"operationUrl"),field(e,"model"),field(e,"revision"),field(e,"dimensions"),
  field(e,"sendDimensions"),field(e,"documentPrefix"),field(e,"queryPrefix"),field(e,"normalization"),field(e,"credentialFile"),
  field[Long](e,"deadlineMs").millis,field(e,"maxResponseBytes"),field(e,"maxBatch"),field(e,"maxInputBytes"),field(e,"maxRequestBytes"))
EmbeddingSettings(endpoint,field(e,"maxConcurrent"),field(e,"maxQueued"),field(e,"batchSize"),field(e,"leaseSeconds"),field[Long](e,"pollIntervalMs").millis)
```

- Every key goes through `field`, which throws `bad-envelope` when missing (`Config.scala:120`). There are no defaults. `manure/backend/README.md:191` says "Every field required when configured".
- The Manure-specific extras are `maxConcurrent`, `maxQueued`, `batchSize`, `leaseSeconds`, `pollIntervalMs`.
- No closed-key check on the `embedding` object was found: `Config.scala:170-176` has no `Require(...keys...)`, unlike the `section` helper at `Config.scala:126-131`. Inference: unknown keys inside `embedding` are ignored.

**Types.**
- `EmbeddingSettings(endpoint: EmbeddingEndpoint, maxConcurrent, maxQueued, batchSize, leaseSeconds, pollInterval)` at `Config.scala:42`.
- `Config.embedding: Option[EmbeddingSettings]` at `Config.scala:79`.
- The graph binds `Option[EmbeddingSettings]` at `manure/backend/src/main/scala/manure/plugins/ManurePlugin.scala:64`.

**Validation.**
- `EmbeddingSettings.validate` (`Config.scala:43-45`): `maxConcurrent > 0 && maxQueued >= 0 && batchSize > 0 && batchSize <= endpoint.maxBatch && leaseSeconds >= 3 && leaseSeconds <= 3600 && pollInterval > Duration.Zero`. It is called from `Config.validate` at `Config.scala:105`.
- `EmbeddingEndpoint.validate` (`shared/model-http/src/main/scala/ponygirls/retrieval/ModelHttp.scala:22-25`): URL shape, `space.validate()`, non-empty credential file, deadline at most one day, positive byte bounds, `maxBatch` in 1..1024.
- Dimensions are bounded 1..4000 (`shared/retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala:65-66`).

**Configuration to endpoint, space and profile.**
- `EmbeddingEndpoint.space` builds `EmbeddingSpace(model,revision,dimensions,sendDimensions,queryPrefix,documentPrefix,normalization)` (`ModelHttp.scala:21`).
- `SearchProjection.profile` (`manure/backend/src/main/scala/manure/Search.scala:91-92`):
  ```scala
  config.embedding.map(e => RetrievalProfile(e.endpoint.space,"manure-metadata-paths-v1"))
  ```
- It is passed to `new PostgresRetrieval("manure",SearchProjection.profile(config),IndexingService.Manure,config.indexingPolicy,SemanticScan.Adaptive(CandidatePolicy.exactScanChunks))` (`manure/backend/src/main/scala/manure/PostgresSearch.scala:12-13`).

**Policy strings.** There are two.
- The profile uses `"manure-metadata-paths-v1"` (`Search.scala:92`). The comment above it reads "Eligibility does not change the deployed embedding profile or index format." (`Search.scala:90`).
- `SearchProjection.policy = "manure-metadata-paths-v2"` (`Search.scala:100`) is what `SearchHit.policyId` carries (`Search.scala:190`).
- The generation row stores the profile's policy (`shared/retrieval-postgres/src/main/scala/ponygirls/retrieval/postgres/PostgresRetrieval.scala:328-329`), not the v2 string.
- `manure/docs/current-api.md:175` names `manure-metadata-paths-v2`.

**What is chunked and embedded** (`SearchProjection.put`, `Search.scala:110-123`), for a `Ready` artifact only:
- chunk `"name"` = `a.name`;
- `"path-i"` = `e.path` for every manifest entry;
- `"tag-i"` = each tag;
- `"hostname"` and `"project-path"` when present.

A non-ready artifact is removed from the index (`Search.scala:111`). File contents are never included (`manure/docs/current-api.md:288-289`, `manure/backend/README.md:192-193`).

The worker sends chunk texts in batches and accepts one vector per chunk (`shared/model-http/src/main/scala/ponygirls/retrieval/IndexingWorker.scala:69-83`). Inference: vectors per artifact = 1 + manifest entries + tags + up to 2. The default `max_files_per_artifact` is 10000 (`Config.scala:160`); the index refuses more than `MaxSourceChunks = 100000` (`shared/retrieval-core/src/main/scala/ponygirls/retrieval/RetrievalUnit.scala:248`).

The source version is a hash of the wire artifact, its manifest paths and its expiry (`Search.scala:104-107`). It does not include the embedding identity.

**No embedding configured.**
- `Main.embedding` returns `None` (`manure/backend/src/main/scala/manure/Main.scala:77-78`).
- `SearchProjection.profile` is `None`, so `put` queues no job (`PostgresRetrieval.scala:174`) and `claim` returns `None` (`PostgresRetrieval.scala:263`).
- `Search.modes` is `List(Lexical)` (`Search.scala:155`), which `GetCapabilities` reports (`manure/backend/src/main/scala/manure/Http.scala:334-337`).
- A semantic or hybrid request throws `RetrievalError.unavailable(UnavailableReason.NotConfigured)` (`Search.scala:168`). It becomes `DomainError("search-unavailable",reason)` (`Search.scala:197`), HTTP 503 (`manure/backend/src/main/scala/manure/CurrentWire.scala:41`), with the fixed message "semantic retrieval is not configured; lexical-only capability" (`CurrentWire.scala:32`, `Retrieval.scala:10`).
- `SearchWorker.run` is `IO.never` (`Search.scala:212`).
- `manure/backend/src/test/scala/manure/WideAudienceAuditSuite.scala:36,42` asserts lexical-only modes and counts the job, accepted, generation and chunk tables.

## 2. Store and vectors

- **PostgreSQL only.** `make[PostgresRetrieval].from(PostgresSearch.retrieval)` (`ManurePlugin.scala:72`). The wiring comment says "PostgreSQL is the only one" (`ManurePlugin.scala:27-28`). `manureServer` depends on `modelHttp, retrievalCore, retrievalPostgres` (`build.sbt:201`).
- **ClickHouse.** Not found in code: a grep for `clickhouse` in `manure/backend` matched only comments (`Domain.scala:120`, `Auth.scala:208-221`, two test Scaladocs). A draft exists at `docs/drafts/20261202-0009-manure-clickhouse-design.md`. The store is not selectable in configuration (no such key in `Config.scala:144`).
- **Namespace.** `"manure"` (`PostgresSearch.scala:13`). One source per artifact id (`Search.scala:72-73`).
- **Schema.** `manure/scripts/check-legacy-free.sql:15-17` resolves `manure.pony_retrieval_profiles`, so the shared tables sit in the `manure` schema.
- **Manure-specific storage.** `manure.search_versions(artifact_id, version, metadata)` holds the pinned artifact snapshot per projected version (`PostgresSearch.scala:22`). It holds no vectors.
- **Vector storage** is entirely the shared tables: `pony_retrieval_accepted.embedding vector` and `pony_retrieval_chunks.embedding vector` with a `profile` column (`PostgresRetrieval.scala:526,528`).
- **Audience.** One fixed principal for all managers (`ManagementSearchPrincipal.all`, `Search.scala:13-16`).
- **Owners.** `owners=Set(a.createdByUser)` (`Search.scala:121`), used by the account-controlled indexing preference (`IndexingService.Manure`, `config.indexingPolicy`).
- **Semantic scan.** `SemanticScan.Adaptive(CandidatePolicy.exactScanChunks)` with `exactScanChunks = 20000` (`Retrieval.scala:86`).
- **Writes.** Every artifact write projects in the same transaction: `PostgresTxn.put` ends with `search.put(c,a)` (`manure/backend/src/main/scala/manure/PostgresMetadata.scala:203`); `delete` calls `search.remove(c,id)` (`PostgresMetadata.scala:207`).

**Initialisation at start.**
1. `Main.startup` runs `store.migrate()` (`Main.scala:152`), then `store.initialize { ... }` (`Main.scala:153-166`).
2. `PostgresRootBinding.initialize` calls `search.initialize(c)` in that one transaction (`manure/backend/src/main/scala/manure/PostgresRootBinding.scala:26-31`).
3. `PostgresSearch.initialize` runs `engine.initialize(c)` and creates `manure.search_versions` (`PostgresSearch.scala:20-22`).
4. `PostgresRetrieval.initialize` (`PostgresRetrieval.scala:98-117`) applies the shared migrations, inserts the profile row and creates the per-dimension index:
   ```scala
   exec(c,"INSERT INTO pony_retrieval_profiles(namespace,id,space,descriptor,policy) VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING",...)
   ...
   exec(c,s"CREATE INDEX IF NOT EXISTS pony_retrieval_hnsw_d$d ON pony_retrieval_chunks USING hnsw ((l2_normalize(embedding)::halfvec($d)) halfvec_cosine_ops) WHERE vector_dims(embedding)=$d")
   ```

This also runs for the `migrate` command: `buildResources(config,false,…)` (`Main.scala:25`) reaches the same `initialize`, but with no model client (`Main.scala:93`) and no reprojection (`Main.scala:169`).

## 3. What happens today when the embedding identity changes between two starts

Any change of model, revision, dimensions, `sendDimensions`, either prefix or normalization changes `EmbeddingSpace.id` (`Retrieval.scala:39-40`) and therefore `RetrievalProfile.id` (`Retrieval.scala:61`).

**Step 1: initialise.** `PostgresRetrieval.initialize` inserts a second profile row for the new id. The old row stays (no `DELETE FROM pony_retrieval_profiles` was found in `shared/retrieval-postgres/src/main`). If dimensions changed, a second partial HNSW index `pony_retrieval_hnsw_d<new>` is created. No `DROP INDEX` was found in `shared/**/*.scala`.

**Step 2: reproject, before the listener binds.** The `projection` stage runs `search.reproject()` (`Main.scala:169`).
- `PostgresSearchStore.reproject` walks all artifacts in transactions of `ReprojectBatch = 1000` and calls `search.backfill(c,a)` for each (`PostgresSearch.scala:65-81`).
- `backfill` calls `put(tx,a)` (`Search.scala:137-142`), which calls `tx.index.put(source)` (`Search.scala:122`).
- Manure calls neither `outstanding` nor `putAll`: a grep for `outstanding|putAll` in `manure/backend/src` found only the unrelated `env.putAll` in `LegacyFreeCheckSuite.scala:116`. Every start `put`s every artifact.
- `PostgresRetrieval.put` decides `changed=old._1!=version || old._3!=target || old._4==0L || old._5.isEmpty` (`PostgresRetrieval.scala:157`). With a new target profile it does the following (`PostgresRetrieval.scala:163-174`):
  - increments `epoch` and assigns a new `head_generation` and `target_profile`;
  - sets non-complete jobs to `Superseded`;
  - rewrites the head chunks;
  - queues a job under the new profile via `profile.foreach(p => enqueue(c,id,epoch,p.id))`.
- `put` does not clear `published` and does not delete `pony_retrieval_chunks`.
- `manure/backend/src/test/scala/manure/SearchContract.scala:232-262` pins the related case of a newly configured model: after `bootstrap(configured) *> reproject()`, a semantic page is `(Nil, pending 2)`; after publishing and a second reproject it is 2 hits, pending 0.

**Step 3: worker, after bind.** `indexer = services.worker.run` runs beside the sweeper (`Main.scala:181,199`). It claims only jobs whose `j.profile=s.target_profile` under the active profile (`PostgresRetrieval.scala:267-269`). `publish` deletes the source's old chunks and inserts the new generation and chunks (`PostgresRetrieval.scala:326-335`).

**Old publications are not served.**
- The semantic candidate scan filters `ch.profile=?` with the active profile id and `vector_dims(ch.embedding)=${p.space.dimensions}` (`PostgresRetrieval.scala:408`; exact scan at `:417`).
- The hybrid lexical leg uses the same `base` over published chunks (`PostgresRetrieval.scala:420-421`).
- Delivery-time `visible` requires `g.profile=?` (`PostgresRetrieval.scala:456-459`).
- The pending count is sources whose published generation is not under the active profile for the current version (`PostgresRetrieval.scala:402`).
- `manure/tests/test_target_search.py:213-225` pins this end to end. After a restart with `revision='immutable-v2'`:
  ```python
  self.assertEqual((incompatible['hits'],incompatible['pending']),([],1),'publication of another profile was served')
  ```
  The replacement hit then has a different `embedding_profile`, `embedding_space` and `generation_id` and the same `source_version`.
- `manure/docs/current-api.md:295-302` states the same: "only under another profile/space" counts as pending; "Rebuild/profile changes cannot mix vector spaces".

**What the API answers during re-embedding.**
- Semantic and hybrid answer HTTP 200 `SearchResults` with hits only for artifacts already re-published and `pending` = the rest in scope. It is not an error.
- Lexical reads head chunks and reports `pending` 0 (`PostgresRetrieval.scala:385-397`).
- `search-not-ready` (error code at `manure/models/manure.baboon:57`) is raised only when a hit's version has no snapshot (`Search.scala:149-150`), not for indexing progress.
- Clients default to hybrid when the server offers it and fall back to lexical only on `search-unavailable` (`manure/docs/query.md:21-24`; `manure/web/dashboard/current-protocol.js:154-160`). Inference: during re-embedding a default search shows a partial or empty hybrid page plus the pending note, not a lexical fallback.

**Operator action.** No rebuild command exists: the commands are `serve`, `migrate`, `check-config`, `check-casefold`, `plan-root-identity`, `migrate-root-identity` (`Main.scala:21-40`). Inference: changing the `embedding` object and restarting is the whole procedure. The option text in `nix/lib/embedding-options.nix:9` says "changes require explicit rebuild/cutover"; no such mechanism exists in Manure's code.

**Left behind** (inference from the absence of deletes):
- old `pony_retrieval_profiles` rows;
- old `pony_retrieval_generations` rows;
- `pony_retrieval_accepted` rows of completed old jobs;
- `pony_retrieval_jobs` rows;
- the old-dimension HNSW index.

The only deletes of accepted, job and generation rows are in `purge` (`PostgresRetrieval.scala:246-256`). A grep for `purge` in `manure/backend/src/main` found nothing; Manure deletes artifacts with `remove` (`PostgresMetadata.scala:207`). `manure/scripts/check-legacy-free.sql:35-46` counts profile rows (`LP.retrieval.profiles`) and fails only on descriptors that are not `embedding-space-v2`.

**Cost.** Start-up rewrites every artifact's index rows before serving, and one job per ready artifact is then processed by one worker, one job at a time (section 4).

## 4. Embedding call sites

**Client.** `Main.embedding` (`Main.scala:77-79`):
```scala
case Some(settings) => EmbeddingClient.resource(settings.endpoint,settings.maxConcurrent,settings.maxQueued,EmbeddingTelemetry.noop).map(Some(_))
```
- It is built only when `recover` is true, that is for `serve` (`Main.scala:93`), and bound as `Option[EmbeddingClient]` (`Main.scala:102`).
- One client serves both queries and documents. Admission is `Semaphore(maxConcurrent)` running slots and `maxConcurrent+maxQueued` admitted; overflow raises `model-busy` (`ModelHttp.scala:124-125,139`).
- The telemetry is `noop`, in production and in the test start (`manure/backend/src/test/scala/manure/BackendFixture.scala:318`). No other `EmbeddingTelemetry` implementation was found in `manure/`.

**Worker.** `SearchWorker` (`Search.scala:205-212`):
```scala
new IndexingWorker(index,model,config.batchSize,config.leaseSeconds,config.pollInterval,IO.realTimeInstant,
  event => IO(System.err.println("manure " + event.line)))
```
- It is wired over `store.indexing` (`ManurePlugin.scala:92-94`), the background JDBC admission under the root lease (`PostgresSearch.scala:62-64`).
- One worker fiber is started (`Main.scala:181`). It runs one job at a time; batches of `batchSize` chunks run sequentially (`IndexingWorker.scala:69-83`).
- The heartbeat renews every `leaseSeconds/3` (`IndexingWorker.scala:85`).
- It sleeps `pollInterval` only when idle or after a failure (`IndexingWorker.scala:105-108`).
- Refused units repeat with `Repeats(50.millis,20)` (`IndexingWorker.scala:117`).
- Because the index controls indexing, `documents(text, admit)` rechecks the claim before the HTTP call (`IndexingWorker.scala:76-77`).

**Queries.** `QueryVector(embedding,mode,q.query)` (`Search.scala:174`) runs outside any unit of work, after an authentication unit (`Search.scala:159-161`). Lexical returns `None` without a model call; any provider failure becomes `UnavailableReason.EmbeddingFailed` (`shared/model-http/src/main/scala/ponygirls/retrieval/QueryVector.scala:7-12`).

## 5. Existing telemetry and status

**Backend.**
- **Routes.** No status, health, metrics or indexing route was found: a grep of `path == "|path.startsWith("|healthz|/health|metrics` in `Http.scala` returned only the routes below. The API routes are `POST /api/current`, `/api/current/login`, `/api/current/logout`, `PUT /api/current/artifacts/<id>/chunks`, `GET /api/current/artifacts/<id>/files/<path>/content`, `/api/account/v1...`, the dashboard assets and the `/__manure/...` content routes (`Http.scala:156,397-430,796-849`).
- **Model-related fields on the wire:**
  - `Capabilities.searchModes` (`manure/models/manure.baboon:17`; `Http.scala:334-337`).
  - `SearchPage { hits total countScope rankingLimit nextCursor pending: i64 }` (`manure.baboon:44`).
  - `SearchHit { ... policyId embeddingProfile: opt[str] embeddingSpace: opt[str] ... }` (`manure.baboon:43`). Both are 64-hex ids (`manure/tests/test_target_search.py:158-159`), null for lexical hits (`manure/docs/current-api.md:407-411`).
  - No command returns model name, revision, dimensions, queue depth, failed jobs or timings (command list at `manure.baboon:63-80`).
- **Counters.** None in the backend. Job state, `attempts` and `not_before` exist only as rows of `pony_retrieval_jobs` (`PostgresRetrieval.scala:525,532`); Manure exposes no read of them.
- **Logs.** `IndexingEvent` lines go to stderr prefixed `manure ` (`Search.scala:210`). The three events are `AttemptFailed`, `ClaimFailed` and `UnitRepeated`; there is none for success, duration or batch size (`IndexingWorker.scala:10-22`).
- **Start-up.** Stage failures print one sanitized line (`Main.scala:58-67`). Readiness is the stdout line `MANURE_READY {...}` (`Main.scala:197`).
- **Persisted.** Nothing about embedding performance. Identity is persisted only as the shared profile and generation rows.

**Dashboard.**
- No page shows the embedding model, profile id, space id, dimensions or any performance reading.
- **Status line.** `count + " hits · " + searchPage.effective_mode` (`manure/web/dashboard/app.js:761`).
- **Sort summary.** Exact matches, or "candidate-window artifacts (ranked candidate window N; not a corpus-wide total)" (`app.js:318-323`).
- **Notices.** `retrievalNotice` (`app.js:767-772`) shows either the fallback notice or `pendingNote(searchPage.pending)`: "N items are not yet indexed for semantic search; results may be incomplete" (`manure/web/dashboard/current-protocol.js:148-151`).
- **Unavailable modes.** "Retrieval mode X unavailable on this server. No fallback was sent." (`app.js:461-464`).
- **Evidence tooltip.** A hit's `title` carries "pinned source … · generation … · policy …" (`app.js:713-716`). `embedding_profile` and `embedding_space` are decoded but not rendered: a grep for `embedding_` in `manure/web/dashboard/*.js` matched only the generated codec files.
- **Connection popover.** It shows "Pending N requests" (`app.js:206-211`). These are in-flight HTTP requests of the page, not indexing.
- **CLI.** It prints `Embedding profile:` and `Embedding space:` per hit (`manure/manure/cli_output.py:251-252`).

**Charts.** Not found.
- A grep for `chart|sparkline|canvas|polyline|createElementNS` in `manure/web/dashboard` and `shared/ui-web` (case-insensitive) matched only the CSS token `--bg-canvas`, icon SVG construction (`account.js:361-363`, `shared/ui-web/icons.js:72-78`) and unrelated words.
- `manure/web/dashboard` has no `package.json`; the only one under `manure/` is `manure/web/viewer/package.json` (the artifact viewer, a separate bundle).
- `shared/ui-web/README.md:4` says "No framework, no build step."

## 6. Dashboard architecture

- **Framework and build.** None. Plain ES modules served as files: `index.html` loads `./app.js` and `/account.js` as `type="module"` (`manure/web/dashboard/index.html:14-16`). `app.js` is a single IIFE with module-level state (`app.js:86` onward, 1053 lines) plus the factories `createDetail`, `createUpload`, `createOverlays`, `createConnection`, `createAccountClient` (`app.js:5-11`). DOM is built with `element(...)`/`setText`, with no HTML injection (`app.js:1-4`).
- **Packaging.** `nix/pkg/manure/package.nix:14-36` copies `manure/web/<shell>`, overwrites `account.js`, `account-client.js` and `account.css` with the `shared/account-web` files, and replaces the `ui` symlink with a copy of `shared/ui-web` (`nix/pkg/ui-web.nix:4-10`).
- **Asset allowlist.** The server serves a fixed set of dashboard file names (`Http.scala:385-387`): `/app.js`, `/styles.css`, `/current-protocol.js`, `/current-schema.js`, `/quick-upload.js`, `/sha256.js`, `/common.js`, `/detail.js`, `/upload.js`, `/upload.css`, `/overlays.js`, `/account.js`, `/account-client.js`, `/account.css`, five `ui/...` files and everything under `/current/`. A file not in the set answers `not-found` (`Http.scala:431`).
- **CSP.** Dashboard responses carry `default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; object-src 'none'; ...` (`Http.scala:448`). `shared/ui-web/README.md:21` states the consequence: no inline `style=""` or `<style>`; dynamic geometry goes through the CSSOM.
- **Pages and navigation.** Fragment routes. The nav has `#/artifacts`, `#/upload`, `#/cli` (`index.html:22-26`). The views are `VIEWS = { catalogue, upload, cli, detail }` (`app.js:93`), each a `<section data-view=...>` in `index.html`. `#account...` routes are handed to `account.js` (`app.js:91,412`). Routing is `readRoute`/`handleRoute` on `hashchange` (`app.js:233,410,1048`). There are no tabs and no admin or status page.
- **Backend communication.** A single envelope endpoint, `POST /api/current`, with `ClientEnvelope(requestId, apiVersion, command)`; the response is validated against `current-schema.js` and decoded with generated Baboon codecs (`current-protocol.js:111-133`). Chunk upload uses `PUT /api/current/artifacts/<id>/chunks` (`current-protocol.js:241-245`). Account calls go through `account-client.js` to `/api/account/v1`.
- **Auth.** Same-origin session cookie (`credentials:'same-origin'`, `current-protocol.js:134`). A 401 shows the logged-out view (`app.js:143-147`). The liveness probe is the unauthenticated `Version` command (`current-protocol.js:196-198`).
- **API contract.**
  - Source model: `manure/models/manure.baboon`, with `manure/models/lock.json`.
  - Generated code: `manure/generated/{scala,typescript}` and `manure/web/dashboard/current/` (JS codecs) plus `current-schema.js`.
  - Prose: `manure/docs/current-api.md` and `manure/CONTRACT.md`.
  - Golden vectors: `manure/models/fixtures/results.json`, produced by `manure/scripts/generate-fixtures.py` (policy string at `:58`).
  - The contract is closed: the server re-encodes and compares (`CurrentWire.scala:15-21`). `manure/docs/current-api.md:302-303` records that adding `pending` in place broke older strict clients.
  - Python mirror: `manure/manure/current_protocol.py:264-265`.
- **Tests.**
  - Node unit suites under `manure/tests/browser/*.test.mjs` (`connection`, `current-protocol`, `query-expression`, `quick-upload`) import the dashboard modules directly (for example `query-expression.test.mjs:5`).
  - Real-Chromium drivers `manure/tests/browser/*.mjs` use `playwright-core`, launched from Python `manure/tests/test_browser_*.py` and `test_target_search.py:270` against a real server.
  - The runner `manure/scripts/target-suite.py` discovers `test_*.py` and `*.test.mjs` (`manure/README.md:725-729`). The Nix check is `nix/tests/manure-native.nix:14-17`.
  - `manure/web/ui-capture/` (`capture.py`, `capture.mjs`, `run.sh`) produces screenshots, with an `--embedding-stub` mode (`manure/web/ui-capture/README.md:46-50`, `capture.py:62-104`).
- **Shared code used.**
  - From `shared/ui-web`: `tokens.css`, `components.css`, `theme-init.js`, `icons.js` and the Inter font (`index.html:8-10`; `shared/ui-web/README.md:42-45`). CSS conformance is `shared/ui-web/tests/census.mjs`.
  - From `shared/account-web`: `account.js`, `account-client.js`, `account.css` (login, settings, tokens, users). The host supplies `data-account-*` hooks (`index.html:51-55,67`; `shared/account-web/README.md:1-16`).

## 7. Search path

- **Route.** `POST /api/current` with `Command.Search { query: SearchQuery }` (`manure.baboon:79`). It is dispatched at `Http.scala:368`: `search.query(required(c),q,ctx.origin).map(wire.Result.SearchResults.apply)`.
- **Request.** `SearchQuery { query: str, mode: SearchMode, filter: SearchFilter, limit: i32, cursor: opt[str] }` and `SearchFilter { visibility kind createdByUser tags hostname projectPath }` (`manure.baboon:40-41`). The mode is mandatory and chosen by the client: an explicit `mode:`, else hybrid if offered, else lexical (`current-protocol.js:154-160`; `manure/manure/client.py:1844`). The server never substitutes.
- **Server path** (`Search.query`, `Search.scala:159-199`):
  1. A read unit checks the identity is live (`:159-160`).
  2. Validation: non-empty query of at most 4096 characters, `0 < limit <= maxListLimit`, `cursor` empty (`:162`).
  3. Mode mapping, with `NotConfigured` when there is no client (`:164-168`).
  4. Filters become attribute-equality filters; tags use a hashed key (`:169-171`).
  5. `QueryVector(embedding,mode,q.query)` (`:174`).
  6. A second read unit under the root lease builds `RetrievalQuery(Principals.one(ManagementSearchPrincipal.all.value),q.query,mode,filters,false,0,q.limit,now)` and calls `tx.index.search(query,values)` (`:176-177`).
  7. Per hit: re-check `auth.live` and `tx.index.visible`, load the pinned snapshot, map the provenance field to `EvidenceField` (`:178-191`).
  8. Build `wire.SearchPage(hits,page.total,countScope,page.rankingLimit,None,page.pending)` (`:193`).
- **Response.** The page does not echo the mode; clients record the mode they sent (`app.js:842`). It carries:
  - `pending`;
  - `countScope` (`ExactMatches` for lexical, `CandidateWindow` for semantic and hybrid) and `rankingLimit`;
  - per hit `sourceVersion`, `generationId`, `policyId`, `embeddingProfile`, `embeddingSpace`, one `SearchEvidence` and `score`.
  
  There is no page-level profile, space or model, and none of these is in `Capabilities`.
- **Errors.** `search-unavailable` (503) with a fixed message from `UnavailableReason` (`Retrieval.scala:9-11`). Any other `RetrievalError` also maps to `search-unavailable`, without a reason (`Search.scala:195-197`).

## 8. Tests and fixtures touching embedding

**Backend (Scala).**
- `manure/backend/src/test/scala/manure/SearchContract.scala` is abstract and runs on the memory leg and on PostgreSQL.
  - `modelled` config: `EmbeddingEndpoint(...,"controlled-metadata","immutable-v1",3,false,"","","cosine",...)`, endpoint never called (`:23-24`).
  - Fake `EmbeddingClient` returning `List(1.0,0.0,0.0)` (`:25-27`).
  - Manual `publish` through `claim`/`accept`/`publish` (`:30-37`).
  - Pins `policyId == "manure-metadata-paths-v2"` (`:64`).
  - Cases: pending and unavailable reasons (`:106-137`), stale publication after rename (`:197-229`), reprojection under a newly configured model (`:232-262`), worker under store faults (`:370` onward).
- `manure/backend/src/test/scala/manure/IndexingPreferenceSearchContract.scala:27-49`: loopback Ember HTTP embedding provider returning 3-dimensional vectors and recording `doc:`-prefixed inputs; real `EmbeddingClient` through `BackendFixture.scala:316-318`.
- `manure/backend/src/test/scala/manure/MemoryMetadata.scala:139-143`: in-memory index `new MemoryRetrieval(MemoryMetadata.Namespace,SearchProjection.profile(config),...)`.
- `manure/backend/src/test/scala/manure/PoolWiringSuite.scala:32-57`: failing fake client and a 3-dimensional endpoint in the production graph.
- `manure/backend/src/test/scala/manure/CheckConfigSuite.scala:69-75`: full `embedding` object with `dimensions` 3; `check-config` must not touch the endpoint or the credential.
- `manure/backend/src/test/scala/manure/LegacyFreeCheckSuite.scala`: pins `RetrievalProfile(EmbeddingSpace("synthetic-fixture","v1",3,true,"","","cosine"),"manure-metadata-paths-v1")` (`:43`), expected counters `LP.retrieval.profiles -> 1` (`:32`), and seeded `embedding-space-v1` or non-JSON descriptors failing (`:85-91`).
- `manure/backend/src/test/scala/manure/WideAudienceAuditSuite.scala:36-78`: lexical-only; hits have `embeddingProfile`/`embeddingSpace` `None`; reads `pony_retrieval_sources.target_profile`.
- `manure/backend/src/test/scala/manure/StoreProbes.scala:60-68`: probes around `indexing` and `reproject`.

**Target tests (Python).**
- `manure/tests/test_target_search.py`: `ControlledEmbedding` HTTP server on `/v1/embeddings` returning fixed 3-dimensional vectors in reversed order, recording model, inputs and authorization (`:32-73`). Config uses `dimensions` 3, `sendDimensions` True, prefixes `doc: `/`query: ` (`:83-86`). It covers pending while indexing (`:116-119`), profile and space ids (`:158-161`), outage (`:207-209`) and the changed revision (`:213-225`).
- `manure/tests/test_current_protocol.py:92-105`: golden hits with distinct profile and space, lexical nulls, strictness about `embeddingSpace`.
- `manure/tests/test_query.py:15-18,69` and `manure/tests/test_cli_output.py:20,235-293`: notices and the CLI rendering of profile and space.
- `manure/tests/test_client_transport.py:633`.

**Browser.**
- `manure/tests/browser/dashboard-retrieval.mjs`, driven by `test_target_search.py:249-323`, has stages `lexical`, `semantic`, `outage`, `pending`, `no-provider`. It asserts the modes sent, the status line `N hits · <mode>`, the fallback notice, the pending notice text (`:74`) and no model call for lexical.
- `manure/tests/browser/query-expression.test.mjs:90-118`: default-mode rule, `fallbackNotice`, `pendingNote`.
- `manure/web/ui-capture/capture.mjs:995-1024`: scenes hybrid, pending, fallback, lexical-only, refusal.

## 9. Constraints for a change

**Configuration parsing and validation.**
- `Config.scala:170-176` uses positional construction of `EmbeddingEndpoint` and requires all keys. A new key needs a decoder there; a new top-level key must join `known` (`Config.scala:144`).
- `EmbeddingSettings.validate` at `Config.scala:42-45`.
- `check-config` must stay free of network and file access (`manure/backend/README.md:211-215`; `CheckConfigSuite.scala:69-93`). Inference: asking the embedding service for its identity cannot happen in `check-config` or `migrate`; `migrate` builds no client (`Main.scala:93`).
- The profile is computed from `Config` alone, synchronously, before the graph exists (`PostgresSearch.scala:12-13`, `ManurePlugin.scala:72`; `Search.scala:91-92`). `PostgresRetrieval` takes the profile as a constructor argument and registers it in `initialize`, inside the start-up transaction (`PostgresRootBinding.scala:26-31`).

**Dimensions and byte bounds.**
- No Manure code computes sizes from `dimensions`. A grep for `dimensions` in `manure/backend/src/main` matched only `Config.scala:172`.
- `maxResponseBytes` is enforced at response time (`ModelHttp.scala:66-67`, "model-response-bound"); `maxRequestBytes` and `maxInputBytes` are enforced per call (`ModelHttp.scala:135-138`).
- `sendDimensions` puts `"dimensions": n` into the request (`ModelHttp.scala:82-85`), and the decoder requires exactly `dimensions` values per vector (`ModelHttp.scala:93`).
- Inference: with `sendDimensions=false`, a server returning 768 values under a configured 256 fails every call with `model-output`; no truncation code exists in `shared/model-http`.
- Dimensions are part of the space id (`Retrieval.scala:39`), so a change triggers the section 3 behaviour.
- The HNSW index is per dimension and created at start (`PostgresRetrieval.scala:114-115`); the semantic filter uses `vector_dims(...)=d` (`:408`).

**Identity and policy pins.**
- The two policy strings (`Search.scala:92,100`) and their pins: `SearchContract.scala:64`, `LegacyFreeCheckSuite.scala:43`, `manure/tests/test_target_search.py:160`, `test_current_protocol.py:102`, `test_client_transport.py:633`, `manure/scripts/generate-fixtures.py:58`, `manure/models/fixtures/results.json`, `manure/docs/current-api.md:175`.
- `manure/scripts/check-legacy-free.sql:29-46` requires every profile descriptor to be the 8-element `embedding-space-v2` array with `cosine`. It is duplicated in `haystack/scripts/check-legacy-free.sql` ("change both together", `:5-6`) and tested by `LegacyFreeCheckSuite`.
- `test_target_search.py:213-225` pins the behaviour for a changed revision.

**Wire contract and clients** (if identity or statistics are exposed).
- `manure/models/manure.baboon` (closed `1.0.0` contract, `CurrentWire.scala:15-21`).
- Generated `manure/generated/*`, `manure/web/dashboard/current/*`, `current-schema.js`.
- `manure/manure/current_protocol.py`, `client.py`, `cli_output.py`, `mcp.py:39,262`.
- Goldens (`manure/docs/current-api.md:412-413`) and `manure/tests/browser/current-protocol.test.mjs:12` ("all 85 Baboon codec vectors").

**Dashboard.**
- The asset allowlist (`Http.scala:385-387`) and the CSP (`Http.scala:448`).
- Nav and views in `index.html:22-26` and `app.js:93`.
- Tests and captures listed in section 8.
- The `shared/ui-web` census rules (`shared/ui-web/README.md:16-25`).

**Documentation stating current behaviour.**
- `manure/backend/README.md:173-198`: the `embedding` object with example `"dimensions":384`, "Every field required", "Profile identity pins endpoint/model/revision/dimensions/prefixes/normalization; rebuild never mixes spaces"; `:205-207` (`migrate`: no model call).
- `manure/docs/current-api.md:278-303,405-415`.
- `manure/docs/query.md:15-41,82-85`.
- `manure/README.md:63,313-327,482-518`.
- `manure/CONTRACT.md:12,33,1122-1132`.
- `manure/skill/SKILL.md:437-470`.
- `manure/web/ui-capture/README.md:46-50,102-103`.

**Nix.**
- `nix/lib/embedding-options.nix:4-21`: shared option set; `dimensions` is `ints.between 1 4000`; `revision` is described as "Operator-pinned immutable revision; changes require explicit rebuild/cutover"; `normalization` is the enum `[ "cosine" ]`; no defaults.
- `nix/nixos/manure.nix:347-353`: the Manure extras `maxConcurrent`, `maxQueued`, `batchSize`, `leaseSeconds` (3..3600), `pollIntervalMs`. `:97` renders the JSON with `credentialFile = "/run/credentials/manure.service/embedding-key"`. The launcher rewrites the path at `:196-197`; the credential is loaded at `:586`.
- `nix/hm/agentic-services-server-options.nix:251-257`: the same options for the Home Manager server. `nix/hm/agentic-services-server.nix:160` passes `embedding = cfg.manure.embedding;` unchanged.
- `nix/hm/agentic-services-server-assertions.nix`: no assertion on Manure's embedding was found. A grep for `manure.*embedding` in `nix/` matched only the two lines above; the dimension-dependent assertions at `:80-133` are Blabber's.

**VM and Nix tests pinning the Manure configuration.**
- `nix/tests/manure-config.nix:17`: full `embedding` object, `'dimensions':2,'sendDimensions':False`, for `check-config`.
- `nix/tests/manure-client.nix:62`: `"embedding":None`.
- No other Manure Nix test sets `embedding`: a grep for `embedding|dimensions` over `nix/tests/manure*` matched only these two files, so `nix/tests/manure-nixos-eval.nix` does not set it.
- No reference to `embeddinggemma` or a 768-dimension Manure configuration was found: a grep for `embeddinggemma` over `nix/` found nothing, and the only `dimensions = 768` are in `nix/tests/service-accounts.nix:38` and `nix/tests/chronicle-modules.nix:72`, neither of them Manure's.