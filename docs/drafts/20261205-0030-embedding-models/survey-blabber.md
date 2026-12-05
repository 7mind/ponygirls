<!-- Survey report of a read-only agent, 2026-12-04, on main at 2cea0bd98. Statements are the agent's reading of the code; lines the design relies on were read again by the coordinator where the design says "checked". -->

# Blabber survey: embedding configuration, index, telemetry and dashboard

## Summary

- Blabber declares one optional embedding endpoint under `retrieval.embedding`. `null` means lexical search only: no profile, no worker, no client.
- The profile is `RetrievalProfile(endpoint.space, ProjectionPolicy.id)`. The policy string is a SHA-256 of `["blabber-projection-v1", maxChunkBytes]`; only a Chat message's body is chunked and embedded.
- The store is selectable (`storage`: PostgreSQL by default, or ClickHouse), with one namespace `blabber`. The in-memory storage is for tests and is lexical only.
- At every start, before the listener binds, every retained Chat message is projected again. A changed profile id makes each source "changed": a new job is queued and the worker embeds again after the bind. The operator only changes the configuration and restarts.
- While re-embedding runs, Semantic and Hybrid read only publications under the current profile. Old vectors are not served; unembedded sources are counted in `SearchResult.pending`; Lexical keeps working.
- Both `EmbeddingClient`s are built with `EmbeddingTelemetry.noop`. Worker events go to stdout as lines.
- The server has no status, metrics or model route. The wire contract carries no model, profile or embedding space; a hit's profile and space are dropped before the wire.
- The dashboard is React 19 + Vite + TypeScript over REST and one WebSocket, with generated Baboon codecs. Its search page shows the mode, counts and a `pending` notice. It shows no model or performance, and there is no chart code in `blabber/web`, `shared/ui-web` or `shared/account-web`.
- The wire contract `blabber.api` 0.2.0 is declared frozen ("a change needs a ruling of the contract's owner").
- The number of dimensions enters two byte-size computations (Scala and its Nix twin), the PostgreSQL HNSW index name and the ClickHouse vector table name.
- No Blabber test changes the embedding space between two starts (not found). Tests cover no endpoint → endpoint, and another chunk size.

## 1. Embedding configuration

**Keys and types.**
- `RetrievalConfig(policy, embedding: Option[EmbeddingEndpoint], maxConcurrent, maxQueued, batchSize, leaseSeconds, pollInterval)`: `blabber/server/src/main/scala/blabber/Config.scala:24-25`.
- The section `retrieval` requires exactly `maxChunkBytes, embedding, maxConcurrent, maxQueued, batchSize, leaseSeconds, pollIntervalMs` (`Config.scala:259`).
- `retrieval.embedding` is `null` or an object with exactly `operationUrl, model, revision, dimensions, sendDimensions, documentPrefix, queryPrefix, normalization, credentialFile, deadlineMs, maxResponseBytes, maxBatch, maxInputBytes, maxRequestBytes` (`Config.scala:264-270`).
- `dimensions` is parsed as `e.int("dimensions", 1, Int.MaxValue)` (`Config.scala:267`). `endpoint.validate()` follows (`Config.scala:271`), which calls `space.validate()` (`shared/model-http/src/main/scala/ponygirls/retrieval/ModelHttp.scala:21-25`) and so `Vectors.dimensions` (`shared/retrieval-core/src/main/scala/ponygirls/retrieval/Retrieval.scala:43`; `maxDimensions = 4000`, `:65`).
- Worker and admission bounds: `maxConcurrent` 1..32, `maxQueued` 0..1024, `batchSize` 1..1024, `leaseSeconds` 3..86400, `pollIntervalMs` 1..3600000 (`Config.scala:80-84, 263, 283-284`).
- `maxChunkBytes` 4..262144 becomes `ProjectionPolicy(maxChunkBytes)` (`Config.scala:260`; bounds at `blabber/server/src/main/scala/blabber/retrieval/MessageProjection.scala:20-21`).
- The example configuration has `"retrieval": {"maxChunkBytes": 8192, "embedding": null, "maxConcurrent": 2, "maxQueued": 8, "batchSize": 4, "leaseSeconds": 120, "pollIntervalMs": 500}` (`blabber/docs/config.example.json:39`).

**Checks in `Config.load`** (run by `serve`, `migrate` and `check-config` alike, `Main.scala:33`):
- A body must not need more than 100000 chunks: `MessageProjection.maxChunks(limits.bodyBytes, policy.maxChunkBytes) > MaxSourceChunks` fails `retrieval.maxChunkBytes` (`Config.scala:262`).
- `batchSize > endpoint.maxBatch` fails `retrieval.batchSize` (`:273`).
- `maxChunkBytes + bytes(documentPrefix) > maxInputBytes` fails `retrieval.maxChunkBytes` (`:274`).
- `EmbeddingSizes.worstDocumentRequest > maxRequestBytes` (`:275`); `worstQueryInput > maxInputBytes` (`:278`); `worstQueryRequest > maxRequestBytes` (`:279`); `smallestAnswer(endpoint, batchSize) > maxResponseBytes` (`:280`).

**`Config.EmbeddingSizes`** (`Config.scala:140-166`). Two places depend on `dimensions`:
- `request` serialises the envelope `EmbeddingCodec.payload(endpoint.model, Nil, endpoint.dimensions, endpoint.sendDimensions)` (`:149-150`). The field `"dimensions":N` is in the envelope only when `sendDimensions` is true (`ModelHttp.scala`, `EmbeddingCodec.payload`, lines 83-86).
- `smallestAnswer` uses `val vector = 2L * endpoint.dimensions - 1` per input (`:161-165`).

**From configuration to endpoint, space and profile.**
- `EmbeddingEndpoint` is built directly in `Config.load` (`Config.scala:267-270`).
- `val space = config.retrieval.embedding.map(_.space)` (`blabber/server/src/main/scala/blabber/Main.scala:75`).
- PostgreSQL: `new PostgresRetrieval(SearchIndex.Namespace, space.map(RetrievalProfile(_, policy.id)), IndexingService.Blabber, indexing, SemanticScan.Exact)` (`blabber/server/src/main/scala/blabber/storage/PostgresBlabberStorage.scala:63-64`).
- ClickHouse: `new ClickHouseRetrieval(SearchIndex.Namespace, space.map(RetrievalProfile(_, policy.id)), ClickHouseRetrieval.CandidatesPerLeg, Some(PreferenceRows(...)))` (`blabber/server/src/main/scala/blabber/storage/clickhouse/ClickHouseBlabberStorage.scala:81-84`).

**Policy string.** There is one: `ProjectionPolicy.id = RetrievalChecks.hash(Json.arr("blabber-projection-v1", maxChunkBytes).noSpaces)` (`MessageProjection.scala:15, 18`).
- The same id is the `version` of every source: `SourceProjection(SearchSource.id(room.id, message.seq), policy.id, chunks(message.body, policy.maxChunkBytes), ...)` (`MessageProjection.scala:95`).
- What is embedded: the body only, "its body and nothing else as text (no handle, room, self-description or replied-to text)" (`MessageProjection.scala:82-84`). It is cut into chunks of at most `maxChunkBytes` UTF-8 bytes on code point boundaries (`:54-69`).
- Only `MessageKind.Chat` is projected; System messages never (`MessageIndexer.scala:26-27, 38`). There is no room-level text.
- Each source has the attributes `room`, `direct`, `senderOwner`, `senderKind` (`MessageProjection.scala:36-39, 91-92`), `owners = Set(message.actor)` and an expiry of creation plus the room's retention (`:93-96`).

**No embedding configured.**
- `embeddingClient` returns `None` (`Main.scala:129-132`).
- The index has no profile, so `storage.index` is `None` (`PostgresBlabberStorage.scala:37`; `ClickHouseBlabberStorage.scala:57`) and the worker is `IO.never` (`Main.scala:172-175`).
- `capabilities` lists only `Lexical` (`blabber/server/src/main/scala/blabber/application/SearchService.scala:44-47`).
- A Semantic or Hybrid request fails `unavailable` with "semantic retrieval is not configured; lexical-only capability" (`SearchService.scala:75`; text at `Retrieval.scala:10`).

## 2. Store and vectors

- The store is selected by the root key `storage`, `"postgresql"` (the default when the key is absent) or `"clickhouse"` (`Config.scala:68-69, 185-186, 228`). The types are `StoreConfig.Postgresql | ClickHouse` (`Config.scala:33-36`).
- `Main.opened` is "the one place that names a backend" (`Main.scala:65-103`).
- The in-memory `MemoryBlabberStorage` has `index = None` and searches by words only through `MemorySearchIndex`, which refuses non-lexical modes with `NotConfigured` (`blabber/server/src/main/scala/blabber/storage/MemoryBlabberStorage.scala:65`; `MemorySearchIndex.scala:20`). "Tests and local experiments only … production wiring never names it" (`MemoryBlabberStorage.scala:9-12`). Blabber's main sources do not use `MemoryRetrieval` (grep of `MemoryRetrieval` in `blabber/server/src/main`: not found).
- The namespace is `SearchIndex.Namespace = "blabber"` (`blabber/server/src/main/scala/blabber/retrieval/SearchIndex.scala:19`), one index for room and direct messages.

**Blabber-specific use of the index.**
- Both stores are account-controlled with `IndexingService.Blabber`; the owner of a source is the sender's account.
- PostgreSQL forces `SemanticScan.Exact`, so Blabber's queries do not walk the HNSW index (`PostgresBlabberStorage.scala:55-64`; `blabber/README.md:521-527`). `initialize` still creates one per dimension (`PostgresRetrieval.scala:115`).
- ClickHouse: "The semantic leg is exact on this store" (`ClickHouseBlabberStorage.scala:77-80`).
- Chat units write the index in their own unit of work:
  - PostgreSQL: `indexSource = index.put(c, source)` and `indexSources = sources.foreach(indexSource)` (`PostgresChatStore.scala:362-364`); it never calls `outstanding`.
  - ClickHouse: `indexSources` asks `writing.outstanding(sources).projection` and calls `putAll` only for those (`blabber/server/src/main/scala/blabber/storage/clickhouse/ClickHouseChatWrites.scala:184-191`).
- Search reads through `transaction.searchIndex` and `deliverable` (`PostgresChatStore.scala:286-287`; `ClickHouseChatReads.scala:248-249`).
- Retention purges with `purgeSource` (`PostgresChatStore.scala:365`; `ClickHouseChatWrites.scala:192`).
- The worker's units: on PostgreSQL `retrieval.units` over `database.background.transaction` (`PostgresBlabberStorage.scala:37-39`); on ClickHouse `retrieval.units(engine)`, in the same single writers' queue as chat (`ClickHouseBlabberStorage.scala:53-57`).
- Blabber holds no vectors of its own: there is no vector column in `blabber/migrations` or in the `blabber.*` ClickHouse kinds (grep `embedding|vector` in `blabber/server/src/main/scala/blabber/storage`: only the retrieval library's types).

**Initialisation at start.**
- `stage("migrate", store.migrate)` runs for both `serve` and `migrate` (`Main.scala:42`).
- PostgreSQL: `schema(database) *> database.transaction(retrieval.initialize)` (`PostgresBlabberStorage.scala:43`). `initialize` inserts the profile row `ON CONFLICT DO NOTHING` and runs `CREATE INDEX IF NOT EXISTS pony_retrieval_hnsw_d$d` (`shared/retrieval-postgres/src/main/scala/ponygirls/retrieval/postgres/PostgresRetrieval.scala:111-115`).
- ClickHouse: `engine.createTables(retrieval.tables)`, then one unit with `retrieval.migrate(view, None)` (`ClickHouseBlabberStorage.scala:66-70`). `tables` includes `retrieval_vectors_<dimensions>` for the profile (`ClickHouseRetrieval.scala:117, 122`; `RetrievalRows.scala:38`).
- On ClickHouse a retrieval layout of another version is reported as `ConfigFault("the index is of another layout")` (`Main.scala:64, 96-99`).

## 3. A changed embedding identity between two starts

Any change of model, revision, dimensions, `sendDimensions`, a prefix or normalization gives another `EmbeddingSpace.id`, hence another `RetrievalProfile.id` (`Retrieval.scala:38-40, 60-61`). The steps below are observed in code unless marked.

1. **Config.** Nothing compares the new values with stored ones; `Config.load` validates sizes only (`Config.scala:264-282`).
2. **`migrate` stage** (`Main.scala:42`).
   - PostgreSQL: a new row in `pony_retrieval_profiles` for the new id and an HNSW index for the new dimension (`PostgresRetrieval.scala:111-115`). The check "immutable retrieval profile mismatch" compares the row under the same id only (`:113`), so a new id never trips it. No deletion of an old profile row or old HNSW index exists (grep `DELETE FROM pony_retrieval_profiles|DROP INDEX` in `shared/retrieval-postgres/src/main`: not found).
   - ClickHouse: the staged table `retrieval_vectors_<new dimensions>` is created when the dimension is new (`ClickHouseBlabberStorage.scala:66`; `ClickHouseRetrieval.scala:117-122`).
3. **`projection` stage, before `bind`**: `stage("projection", services.search.reproject) *> stage("bind", …)` (`Main.scala:193`). The server does not listen until every retained message has been projected again.
   - `reproject` first refuses a retained message that would need more than 100000 chunks (`SearchService.scala:154-159`).
   - Then, for each room under `lockRoom`, in batches of `ProjectionBatch = 256`, it calls `indexer.reproject` (`:160-168, 181`), which calls `transaction.indexSources(part.map(MessageProjection.of(policy, room, _)))` (`MessageIndexer.scala:37-46`).
   - PostgreSQL `put`: `changed = old._1!=version || old._3!=target || …` where `target = profile.fold("")(_.id)` (`PostgresRetrieval.scala:148, 156`). With a new profile id every source is changed: the epoch is incremented, unfinished jobs become `Superseded`, the head chunks are deleted and inserted again, and `enqueue(c,id,epoch,p.id)` queues a job (`:161-174`). The published rows in `pony_retrieval_chunks` (old vectors) are not touched by `put`; `publish` replaces them per source (`DELETE FROM pony_retrieval_chunks WHERE namespace=? AND source_id=?`, `:322`).
   - ClickHouse `projecting`: `changed = old.forall(row => row.version != source.version || row.target != target || row.generation.isEmpty)` (`RetrievalViews.scala:268, 277`). `outstanding` therefore names every source and `putAll` writes them. `write` stages the chunks again, deletes the accepted vectors of the earlier job and queues a new job for the configured profile (`RetrievalViews.scala:512-527`).
   - Measured cost of a start that projects every message on ClickHouse: "3 872 s, 38.7 ms a message" for 100 000 messages (`blabber/README.md:1125`). PostgreSQL "rewrites every retained message (about ten statements each)" at every start (`blabber/README.md:1313-1314`).
4. **After `bind`** the worker runs in the `serve` stage (`Main.scala:199`). It claims jobs whose `target_profile`/`profile` is the current one (`PostgresRetrieval.scala:264-266`) and embeds and publishes one source at a time (`shared/model-http/src/main/scala/ponygirls/retrieval/IndexingWorker.scala:82-98, 117-120`).
5. **Search meanwhile.**
   - Lexical is unaffected: PostgreSQL reads `pony_retrieval_head_chunks` (`PostgresRetrieval.scala:381-397`) with `pending` 0.
   - PostgreSQL Semantic and Hybrid read only chunks with `ch.profile=?` bound to the current id, for the ANN leg and for Hybrid's lexical leg (`base`, `PostgresRetrieval.scala:408, 416-421`). Publications under the old profile are not served.
   - `pending` counts sources in scope "whose current head has no publication under the active profile" (`PostgresRetrieval.scala:401-402`).
   - ClickHouse: publications are joined `WHERE s2 = {profile:String}` and `pending = countIf(counted AND NOT (served AND current))` (`RetrievalStatements.scala:233-237, 252`).
   - The query vector comes from the current endpoint: `QueryVector(queries, command.mode, command.query)` (`SearchService.scala:131`).
   - So the API answers 200 with the hits already re-embedded and `pending` > 0. It does not answer `unavailable`, and it does not use old vectors. Fixed by tests for the no-endpoint → endpoint case: `(pending.total, pending.pending) == (0L, 2L)` before the worker and `(2L, 0L)` after (`blabber/server/src/test/scala/blabber/storage/PostgresSearchSuite.scala:347-378`).
6. **Clients.**
   - `capabilities` still lists all three modes, because it depends only on `queries.nonEmpty` (`SearchService.scala:44-47`).
   - The dashboard's automatic mode asks Hybrid when listed (`blabber/web/src/search.ts:9-10, 182-186`) and shows the pending notice (`blabber/web/src/SearchPage.tsx:177`).
   - Inference: during re-embedding an automatic search returns fewer hits and does not fall back to Lexical, because the fallback is triggered only by capabilities or an `unavailable` answer (`search.ts:11-14`).
7. **Operator.** Documentation: "a changed `maxChunkBytes` or embedding profile rebuilds the index (the worker embeds again)" (`blabber/README.md:555-557`). The Nix option says of `revision`: "Operator-pinned immutable revision; changes require explicit rebuild/cutover." (`nix/lib/embedding-options.nix:9`). No Blabber command or step for a rebuild beyond the start exists (commands are `serve | migrate | check-config`, `Main.scala:29`).

Not found: a Blabber test that changes the embedding space between two starts. `EmbeddingSpace(` and `space.copy` under `blabber/**/*.scala` occur only at the fixture `ScriptedEmbedding.space`, `blabber/server/src/test/scala/blabber/support/SearchScenario.scala:159`. The nearest tests are `PostgresSearchSuite.scala:347` (no endpoint → endpoint) and `ClickHouseSearchSuite.scala:209` (also "under another chunk size … embedded again").

## 4. Embedding call sites

- **Clients.** `Main.embeddingClient` calls `SearchIndex.clients(endpoint, config.retrieval.maxConcurrent, config.retrieval.maxQueued)` (`Main.scala:129-132`). This builds two `EmbeddingClient.resource(endpoint, maxConcurrent, maxQueued, EmbeddingTelemetry.noop)`, one for queries and one for documents, each with its own admission and HTTP client (`SearchIndex.scala:9-11, 29-31`). The telemetry is `noop` for both. "The endpoint therefore sees up to twice `maxConcurrent` requests at once" (`blabber/README.md:533-535`).
- **Worker.** `SearchIndex.worker(index, clients.documents, config.retrieval.batchSize, config.retrieval.leaseSeconds, config.retrieval.pollInterval, time.now, event => notice(event.line)).run` (`Main.scala:172-175`) is `new IndexingWorker(index, documents, batchSize, leaseSeconds, pollInterval, clock, events)` (`SearchIndex.scala:24-26`).
  - There is one worker fibre, started in `parTupled` beside the sweeper, the reloads and the store fault (`Main.scala:199`).
  - It handles one claim at a time and sends that source's batches sequentially (`traverse_`, `IndexingWorker.scala:82-97`).
  - It sleeps `pollInterval` only when idle or after a failure (`:117-120`) and renews the lease every `leaseSeconds/3` (`:98`).
  - Because the index controls indexing, it uses `embedder.documents(text, admit)` with `requireCurrent` as the admission check (`:90-91`).
- **Queries.** `QueryVector(queries, command.mode, command.query)` (`SearchService.scala:131`), with `queries = embedding.map(_.queries)` (`Main.scala:167`). It is called after a first read decided the scope; an empty scope does not call the endpoint (`SearchService.scala:126-130`). Any provider failure becomes `unavailable` "query embedding failed" (`shared/model-http/src/main/scala/ponygirls/retrieval/QueryVector.scala:7-11`; `SearchService.scala:131`).

## 5. Existing telemetry and status

**Server.**
- Routes without a credential: `GET /api/versions` → `VersionInfo`; `GET /api/v1/health` → `Ack(true)`, a constant (`blabber/server/src/main/scala/blabber/http/Http.scala:130-131, 117`).
- `GET /api/v1/capabilities` → `SearchCapabilities { modes, directModes }` (`Http.scala:171-172`; `blabber/models/current.baboon:298`). This is the only route that reflects whether an endpoint is configured.
- `POST /api/v1/search` → `SearchResult { hits, mode, countScope, total, rankingLimit, pending }` (`Http.scala:168-170`; `current.baboon:292`). `pending` is the only indexing-state number exposed, and it is per query scope.
- No status, metrics, model or indexing route exists. The dispatch table is `Http.scala:129-180`, and the remaining routes are chat operations and `/api/account/`. Grep `metric|prometheus|counter|gauge|telemetry|histogram|statistic` in `blabber/server/src/main` hits only `EmbeddingTelemetry.noop` and the ClickHouse participant-id counter.
- Logs on stdout:
  - One JSON line per request with `requestId, route, status, durationMs` and optionally `userId, tokenId` (`Http.scala:193-201`). A search is `route=search`; the embedding time is not separated.
  - `blabber failure route=… error=…` for unexpected failures (`Http.scala:53`).
  - Worker events as `blabber: retrieval indexing attempt failed namespace=… source=… attempt=… next-retry=… code=…`, `… claim failed …`, `… unit repeated …` (`Main.scala:158, 174`; `IndexingWorker.scala:10-22`). Only failures and repeats are events; a successful embedding logs nothing.
  - `blabber: ready` (`Main.scala:197`), and start failures as one `StartFailure.line` with the stage (`Main.scala:107-113`).
  - Not found: any start-up line naming the model, the profile id or the number of messages projected.
- Persisted: nothing by Blabber. The shared library's own job rows (state, attempts, back-off) exist in the index, but Blabber reads none of them for a route.

**Dashboard.**
- No page shows the embedding model, a profile, an indexing queue or performance readings. Grep `embedding|indexing|dimension|sparkline|chart|canvas|<svg|profile` in `blabber/web/src` hits only a comment (`search.ts:55`), the CSS token `--bg-canvas`, the body class `on-canvas`, and the icon `<svg><use href="/ui/icons.svg#…">` (`Masthead.tsx:11`).
- What the search page (`blabber/web/src/SearchPage.tsx`, component `SearchPage`) shows:
  - The mode buttons, disabled when the capabilities do not list the mode ("Not offered by this server", `:163-169`).
  - The summary "Mode **X** (automatic|chosen) · count · scope" (`:201`).
  - The pending notice "N messages are not yet indexed for semantic search; results may be incomplete" (`:52-55, 177`).
  - The fallback notice (`:50, 176`).
  - "Semantic search is not configured on this server…" (`:39, 178-179`).
- The shared account module has an indexing-preference area with Blabber's own text (`shared/account-web/README.md:91`). It is the per-account opt-in or opt-out, not index state.
- The Pi extension offers modes from `capabilities` and prints the pending line (`nix/pkg/pi-extensions/ponygirls-blabber/src/search.ts:61-63, 315`). It has no model state.

**Charts.**
- `blabber/web/package.json` has the dependencies `react`, `react-dom` only; dev dependencies are types, `@vitejs/plugin-react`, `playwright-core`, `typescript`, `vite` (`:13-25`).
- `shared/ui-web` is "No framework, no build step" with `tokens.css`, `components.css`, `theme-init.js`, `icons.js`, fonts (`shared/ui-web/README.md:4-13`).
- Grep `chart|sparkline|polyline|histogram|<canvas|getContext|recharts|uplot`: no match in `blabber/web` (src, tests, tests-browser, index.html, package.json) nor in `shared/account-web`. In `shared/ui-web` the only matches are false ones (hex colours, `chartreuse` in `tests/census.mjs:33`).
- The only SVG is the icon sprite (`shared/ui-web/icons.js`).
- A rule of the design system that bears on charts: "No inline `style=""` attributes or `<style>` elements … dynamic geometry goes through the CSSOM" (`shared/ui-web/README.md:21`). The page's CSP is `style-src 'self'` (`blabber/web/tests-browser/harness.ts:40`).

## 6. Dashboard architecture

- **Framework and build.** React 19.3.1, TypeScript 7.0.2, Vite 8.3.5 with `@vitejs/plugin-react` (`blabber/web/package.json`). Scripts: `dev`, `build`, `typecheck`, `test` (node `--test` on `tests/*.test.ts`), `test:browser` (node `--test` on `tests-browser/*.browser.ts` with `playwright-core`) (`:6-12`). The components are function components in `.tsx`; the state lives in plain TypeScript classes (`workspace.ts`, `shell.ts`, `search.ts`, `participation.ts`, `live.ts`), listed in `blabber/web/README.md:19-36`.
- **Pages and navigation.** Fragment routes `home | rooms | room | connect | search` (`#/rooms`, `#/room/<id>[/m/<seq>]`, `#/connect`, `#/search`) are in `blabber/web/src/router.ts:5-40`. `#account…` belongs to the shared account module (`router.ts:2, 16`). `App.tsx` selects the view (`App.tsx:339-341` for search); the masthead holds the search field and the menus (`App.tsx:357`). There is no administration or status route.
- **Server access.**
  - REST through `Api.call` (`blabber/web/src/api.ts:91-124`) over the route table `ROUTES` (`blabber/web/src/wire.ts:70-84`). The codecs are generated: `@ponygirls/blabber-api/…` is aliased to `blabber/generated/typescript` (`vite.config.ts:50`).
  - Headers: `X-Blabber-Version: 0.2.0` (`wire.ts:31`) and `X-Account-Actor`.
  - Every answer is first checked against an exact shape from `blabber/api-shapes/shapes.ts` (`api.ts:9, 62-66, 114`), then decoded.
  - One WebSocket `GET /api/v1/live` (`wire.ts:86`) carries hints only (`blabber/README.md:587-589`).
  - The server serves the built files from `webRoot` (`Config.scala:44`; `Http.scala:178-179`).
- **Contract.**
  - `blabber/models/current.baboon` (model `blabber.api`, version "0.2.0", lines 1-2), with `lock.json`. Generated code goes to `blabber/generated/{scala,typescript}` through `blabber/scripts/generate.sh` (pinned Baboon 0.0.200).
  - The header says: "Frozen since the rulings R24 to R30: a change needs a ruling of the contract's owner" (`current.baboon:4-6`).
  - Server mapping: `blabber/server/src/main/scala/blabber/http/Wire.scala:109-163`.
  - Check: `blabber/contract-suite`, "One executable description of `blabber.api` 0.2.0 for clients" (`blabber/contract-suite/README.md:3`). The cases in `src/suite/*.ts` run over a `ContractWorld` with capability profiles. Three legs: the in-memory service (`tests/memory.test.ts`), the HTTP bridge (`tests/http-bridge.test.ts`), and a real server (`tests/real-server.acceptance.ts` with `tests/run-real.sh`) (`README.md:25-34`).
  - The Scala side has contract suites over the stores (`blabber/server/src/test/scala/blabber/application/*Contract.scala`, among them `SearchContract.scala`).
- **Dashboard tests.**
  - Node tests (`blabber/web/tests/*.test.ts`) run the page's logic against the contract suite's in-memory service behind its HTTP bridge, with manual clocks (`blabber/web/tests/support.ts:1-6`). For search: `tests/search.test.ts` and `tests/search-world.ts` (a service "serving" given modes).
  - Browser tests (`tests-browser/*.browser.ts`) drive the built page in pinned Chromium through Playwright against the same in-memory service (`tests-browser/harness.ts:1-13`). For search: `tests-browser/search.browser.ts`.
  - `tests/census.test.ts` exists; reading its name with the design-system census of `shared/ui-web/README.md:71-83`, it is a CSS token census (inference).
  - `nix/tests/blabber-browser.nix` exists (not read).
- **From `shared/ui-web`** (served under `/ui/` by the `sharedAssets` Vite plugin, `vite.config.ts:16-45`): `tokens.css`, `components.css`, `theme-init.js`, the font, and `icons.svg` generated from `iconSprite()` (`blabber/web/index.html:13-15`; `Masthead.tsx:11, 22-32`). The view CSS `src/blabber.css` uses tokens only (`blabber/web/README.md:36`).
- **From `shared/account-web`**: `account.js`, `account-client.js`, `account.css`, loaded as `/account.js` (`index.html:16`). The page talks to the module through the DOM events `account:invalidate` and `account:changed` and the `#account…` fragment (`App.tsx:102-118`; `shell.ts:80, 158`).

## 7. Search path

- **Wire request**: `SearchRequest { query: str, mode: SearchMode, room: opt[str], direct: opt[bit], sender: opt[str], includeArchived: bit, othersDirect: bit, offset: i32, limit: i32 }` with `enum SearchMode { Lexical Semantic Hybrid }` (`current.baboon:255, 283`). The mode is always given by the client. The server never chooses or falls back: "an explicit mode is never replaced" is a client rule (`search.ts:10`), and `RetrievalUnit.scala:170-171` says "never a fallback to another mode".
- **Route**: `POST /api/v1/search`, either credential, body bound `SearchRequestBytes` (`Http.scala:168-170, 237`). It maps through `Wire.search` to `Search(...)` (`Wire.scala:133`; `SearchService.scala:10-11`).
- **`SearchService.search`** (`SearchService.scala:123-139`):
  1. The room id syntax is checked.
  2. A first read establishes the scope: `validate`, the `othersDirect` right, the mode against `capabilities` (`:75`), at most 512 rooms.
  3. An empty scope gives the empty page without the endpoint.
  4. `QueryVector(...)` returns `None` for Lexical.
  5. Up to `Attempts = 3` reads of `attempt` follow.
- **`attempt`** (`:90-121`) builds `RetrievalQuery(principals, query, mode, filters, includeArchived = true, offset, limit, now, Some(IdPrefixes))` (`:102-103`) and calls `transaction.searchIndex(query, vector)` (`:104`). It then reads each hit's message under the reader's predicates, checks `deliverable` and reads the scope again. When anything changed it returns `None`, and the third failure is `Changing`, a 503 with Retry-After 1 (`:188`).
- **Modes in the index**: see section 3, item 5. Ranking windows are 1000 for Semantic and 2000 for Hybrid (`SearchService.scala:49-53`; `CandidatePolicy.candidatesPerLeg = 1000`, `Retrieval.scala:83`).
- **Response**: `SearchPage(hits: Vector[Found], mode, countScope, total, rankingLimit, pending)` with `Found(message, chunkStart, chunkEnd, score)` (`SearchService.scala:13-14, 113-117`). On the wire: `SearchResult { hits: lst[SearchHit{message, chunkStart, chunkEnd, score}], mode, countScope: str, total: i64, rankingLimit: opt[i32], pending: i64 }` (`Wire.scala:160-162`; `current.baboon:287, 292`).
  - It tells the client the mode (the requested one), `countScope`, `rankingLimit` and `pending`.
  - It does not carry the profile or the embedding space. `RetrievalHit` has `profile: Option[String], embeddingSpace: Option[String]` (`Retrieval.scala:193`), and `Found` drops them (`SearchService.scala:115`).
- `GET /api/v1/capabilities` → `SearchCapabilities(modes, directModes)`, both the same list (`SearchService.scala:44-47`; `Wire.scala:163`).
- The dashboard checks each answer against its request, including `result.mode === request.mode` and `pending >= 0` (`search.ts:207-222`); a mismatch is an `invalid-response`.

## 8. Tests and fixtures touching embedding

**Server (Scala).**
- `blabber/server/src/test/scala/blabber/support/SearchScenario.scala`:
  - `ScriptedEmbedding` (`:137-154`) is a direct `EmbeddingClient` fake of 8 buckets that records texts and can fail.
  - `ScriptedEmbedding.space = EmbeddingSpace("scripted-bag-of-words", "v1", 8, sendDimensions = false, "query: ", "passage: ", "cosine")` (`:156-160`).
  - `ScriptedTransport` (`:169-209`) is an http4s `Client` answering `{"data":[{index,embedding}]}` for any request with `input`; `embeddingClient(maxConcurrent, maxQueued, telemetry)` builds the real client over it (`:194-195`); its `endpoint(...)` fixture is at `:203-207`.
- `ConfigSuite.scala`:
  - The endpoint fixture has `"model":"embedder","revision":"r1","dimensions":8` (`:178-180`).
  - `:183-209` covers parsing and refusals.
  - `:220-249` fixes the exact request bytes `{"model":"embedder","input":[…],"encoding_format":"float"}` against `worstDocumentRequest`, using `EmbeddingTelemetry.noop`.
  - `:251-270` (F8) fixes `smallestAnswer(endpoint, 4)` to the literal answer of 8 dimensions and the worst query request.
  - `:272-281` covers F9.
  - `:29-40` fixes the example's `RetrievalConfig(ProjectionPolicy(8192), None, 2, 8, 4, 120, 500.millis)`.
- `retrieval/ProjectionSuite.scala:46-59`: the source's `version == policy.id` and `ProjectionPolicy(4096).id != policy.id`. Not found: a test fixing the literal hash or the name `blabber-projection-v1` (grep under `blabber/server/src/test`).
- `storage/PostgresSearchSuite.scala`:
  - `embeddedIndex = PostgresBlabberStorage.index(Projection, Some(ScriptedEmbedding.space), …)` (`:34`).
  - Pending before and after the worker per mode (`:103-125`).
  - "without an endpoint nothing is queued or embedded" (`:245`).
  - Projection at start (`:347-378`).
  - F10 (`:471`).
  - Exact scan with `WindowedIndex(… RetrievalProfile(ScriptedEmbedding.space, Projection.id))` (`:490-492`).
  - Two admissions, U13-02 (`:530-560`).
  - "walk no approximate index" (`:597`).
- `storage/PostgresIndexingPreferenceSuite.scala:34-49, 173-199`: preferences with an embedded index.
- `storage/BlabberStorageContract.scala:72, 80-103, 152`: `index` exists exactly with a profile, on PostgreSQL and ClickHouse.
- `storage/clickhouse/ClickHouseSearchSuite.scala:209, 362-385, 421, 442, 477`: starts, the worker's units, parking, expiry; it collects `IndexingEvent`s in a queue (`:365`).
- `storage/clickhouse/ClickHouseSearchMeasurements.scala:209, 309`.
- `http/PostgresAccountRacesSuite.scala:19`.

**Contract suite (TypeScript).**
- `blabber/contract-suite/src/embedding/scripted.ts`: `DIMENSIONS = 4`, `SCRIPTED_MODEL = "contract-suite-scripted"`, `SCRIPTED_REVISION = "concepts-v1"`, prefixes `"document: "` and `"query: "` (`:11-17`), and `scriptedVector`.
- `src/embedding/endpoint.ts`: a loopback HTTP server that answers any `POST` with `{input:[…]}` and 400 otherwise; it has no other route (`:72-90`); `seen` and `hold` (`:108-131`); `scriptedEmbeddingConfig(port, credentialFile)` renders the `retrieval.embedding` block with `dimensions: DIMENSIONS, sendDimensions: false` (`:134-148`).
- `tests/embedding-config.ts` and `tests/run-real.sh:286-337` put that block into the throwaway server's configuration.
- `src/suite/meaning.ts` (profile `scriptedEmbedding`): R42 and R43 windows (`:125, 164`) and "pending counts a message in scope that is not embedded yet…" (`:201-229`).
- `src/memory/service.ts:14-18, 476-494, 1145`: the in-memory service computes with the same vectors.
- `nix/tests/blabber-contract-native.nix:18-19` says that run has `retrieval.embedding` null.

**Dashboard.** `blabber/web/tests/search.test.ts` (modes from capabilities `:152`, the retry rule `:195`, the view's words including pending `:536`) and `blabber/web/tests-browser/search.browser.ts` (`EVERY_MODE` world `:22-27`, no endpoint `:152`, paging the Semantic window `:177`).

**Integration.**
- `blabber/integration/lib/embedding.ts`: a recorder in front of the suite's scripted endpoint.
- `blabber/integration/scenarios/meaning.ts`: Semantic and Hybrid through the dashboard, with `pending` 0 after a barrier message (`:133-138`).
- The second rendering has `retrieval = run.semanticRetrieval` (`blabber/integration/render.nix:45`; `lib/environment.ts:233`).
- The scenario `embedding-endpoint` against a real endpoint is listed as "not run … no embedding endpoint is configured" (`blabber/integration/README.md:455-456`).

## 9. Constraints for a change (observed touch points)

**Configuration parsing and validation.**
- `Config.scala:264-282` has a closed member set, so an added or removed key is a parse failure (`(unknown member)` or a missing member). The JSON is rendered by Nix with every member required (`nix/hm/agentic-services-server.nix:184-194`).
- `EmbeddingSizes.smallestAnswer` (`Config.scala:161-165`) and the request envelope (`:149-150`) depend on `dimensions` and `sendDimensions`. Their exact byte values are fixed by `ConfigSuite.scala:220-270`.
- The Nix twin is `nix/hm/agentic-services-server-assertions.nix:81-97`: `envelopeBytes` includes `dimensions` only with `sendDimensions`; `smallestAnswer` uses `2 * embedding.dimensions - 1`. Assertions are at `:124-133`. The comment at `:81` names `blabber.Config.EmbeddingSizes` as the thing it mirrors.
- `EmbeddingClient` decodes with `EmbeddingCodec.decode(_, inputs.size, config.dimensions)` (`ModelHttp.scala`, in `call`). A truncated vector must come from the endpoint (`sendDimensions`) or be cut before this check; today nothing in Blabber or `model-http` truncates (grep `truncate|take\(` on vectors in `blabber/server/src/main`: not found).

**Store.**
- PostgreSQL: one HNSW index per dimension, `pony_retrieval_hnsw_d$d` (`PostgresRetrieval.scala:115`); search binds `vector_dims(ch.embedding)=${p.space.dimensions}` (`:408`).
- ClickHouse: one table `retrieval_vectors_<dimensions>` (`RetrievalRows.scala:38`).
- Old-dimension rows remain until each source is published again or purged (section 3).

**Start-up.**
- Reprojection is synchronous before `bind` (`Main.scala:193`), with the cost documented at `blabber/README.md:909, 1125, 1313-1314`.
- A profile change is detected only through the profile id computed from configuration (`PostgresBlabberStorage.scala:64`; `ClickHouseBlabberStorage.scala:82`). `Main.opened` builds the storage, hence the profile, before any endpoint client exists (`Main.scala:75-91` against `:126-132`), and `migrate` and `check-config` never build a client (`Main.scala:36-42`).
- An identity learned from the endpoint would therefore have to be available before `opened`, or the index's profile would have to be set later. This is an observation of the present order, not a proposal.

**Wire contract and suite.**
- Any model, profile or statistics field or route is a change of the frozen `blabber.api` 0.2.0 (`current.baboon:4-6`). It touches:
  - `blabber/generated/{scala,typescript}`;
  - `Wire.scala`;
  - `blabber/api-shapes/shapes.ts` (exact shapes, e.g. `SearchResult` at `:117`, `SearchCapabilities` at `:108`), which makes an unknown member an `invalid-response` in the dashboard (`api.ts:114`);
  - `blabber/web/src/wire.ts` (`ROUTES`, `PROTOCOL_VERSION`);
  - the contract suite's `src/operations.ts`, `src/memory/service.ts`, `src/memory/bridge.ts` ("the exact request validation of the server", `contract-suite/README.md:28-30`) and `src/suite/*`;
  - the Pi extension's client (`nix/pkg/pi-extensions/ponygirls-blabber/src/search.ts`).
- The scripted endpoints serve only the embeddings operation and report no identity (`contract-suite/src/embedding/endpoint.ts:72-90`; `SearchScenario.scala:174-186`). Their fixed identities are `contract-suite-scripted`/`concepts-v1`/4 and `scripted-bag-of-words`/`v1`/8.

**Documentation stating the current behaviour.**
- `blabber/README.md:252-266` (the configuration members and the size refusals).
- `blabber/README.md:472-474` (it names only `shared/retrieval-postgres`).
- `blabber/README.md:521-535` (exact scan, the result, two admissions).
- `blabber/README.md:536-540` (the worker).
- `blabber/README.md:555-575` (at start).
- `blabber/README.md:576-583` (the schema, what leaves the machine).
- `blabber/README.md:827` (the stage `projection`).
- `blabber/README.md:883-888, 1125, 1176-1216` (costs with a profile on ClickHouse).
- `blabber/web/README.md:13-16, 35-36` (search).
- `blabber/contract-suite/README.md:21-24, 48, 141, 226-228`.
- `blabber/integration/README.md:55, 66-72, 429-456`.
- The comments of `current.baboon:288-298`.
- `nix/lib/embedding-options.nix:9` (the description of `revision`).

**Nix module.**
- `nix/lib/embedding-options.nix` is the shared option type: `dimensions = ints.between 1 4000`, `sendDimensions`, prefixes, bounds.
- It is used by Blabber at `nix/hm/agentic-services-server-options.nix:315` (also by other services at `:229, :251`).
- Blabber's worker options with bounds and defaults are at `:313-320`.
- Rendering: `nix/hm/agentic-services-server.nix:191-194` (the `operationUrl` rule) and `:239` (the credential check).
- `nix/hm/agentic-services-blabber-rules.nix:26-28` (the `operationUrl` rule).
- Assertions: `nix/hm/agentic-services-server-assertions.nix:68, 79-97, 124-133`.

**Nix tests that fix configuration.**
- `nix/tests/blabber-hm-server.nix`:
  - the fixture `embedding` with `model = "fixture-embedding"`, `revision = "fixture-v1"`, `dimensions = 384`, `sendDimensions = false` (`:37-51`);
  - `(rendered full).retrieval.embedding == embedding` (`:274`);
  - the rendered defaults equal `blabber/docs/config.example.json` (`:196-199`);
  - refusals of the size assertions, e.g. `maxResponseBytes = 3000` "must hold the smallest answer", which depends on 384 dimensions × batch 4 (`:310-315, 334-336`);
  - the credential check (`:139, 235`).
- `nix/tests/blabber-contract-native.nix:18-19` (embedding null).
- `nix/tests/blabber-hm-eval.nix`: no embedding content (grep `blabber.*(embedding|dimensions|profile)`: no match).
- `nix/tests/blabber-contract-suite.nix`: no `retrieval|embedding` match.

**Dashboard.**
- There is no existing page, route or data source for model or statistics. The routes are a closed union (`router.ts:5-10`) and the route table is typed (`wire.ts:42-56`).
- Charts would be new code under the constraints of `shared/ui-web/README.md:15-24` (tokens only, no inline styles, CSP `style-src 'self'`).
- New views would need node and browser tests in the existing pattern over the in-memory contract service, which then has to serve the new data (`blabber/web/tests/support.ts`; `tests-browser/harness.ts`).

**Telemetry seam.**
- `EmbeddingTelemetry` is passed as `noop` at one place (`SearchIndex.scala:30-31`).
- `IndexingEvent` reaches only `notice` (`Main.scala:174`) and carries failures and repeats only (`IndexingWorker.scala:10-16`).
- The request log has `durationMs` per route (`Http.scala:193-201`).
- Nothing aggregates or persists any of them.