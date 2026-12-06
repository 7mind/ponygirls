# Unit V3: Chronicle mounts the Models view: plan (part A, from reading)
Of 2026-12-06, on `agent/em-v3` at `cebb29a7b`. **[C]** read there by the author, with file and line; **[I]** inferred;
**[N]** not established; the rest is proposed. Nothing was built or run when it was written; **section 12 says what
was built otherwise than planned**. `S/` is
`chronicle/server/src/main/scala/chronicle/`, `T/` `chronicle/server/src/test/scala/chronicle/`, `W/` `chronicle/web/`,
`M/` `chronicle/migrations/`, `O/` `chronicle/docs/operations.md`, `R/` `production-readings/out/` beside this file; a
file without a directory is the only one of its name under `shared/` and `chronicle/`.
## 1. The places, and the owner of each change
Server, 14. V1's places (its 2.4, 3.2, 3.3, 6) stand [C] at other lines, with three corrections.
- **P1** `S/Models.scala:100-109` (`ModelHttp.admitted`): `queued`, `started`, `left` around the slot (`:101`), where
  all four kinds pass (`:84,86,96`) [C]. **P2** `:178-187` (the embedder; vectors decoded at `:183-186`), **P3**
  `S/ProblemPassageHttp.scala:54`, `S/McpTestModel.scala:162-163` (its reply at `:163`): the caller tells the end.
  Correction: both are decoded after the exchange [C]; told in `ModelHttp`, a refused answer would count as completed.
  **P4** new `S/ModelMarks.scala`: `ended` once, as the caller is told, under one of eleven names; no mark has an owner.
- **P5** new `M/041_model_readings.sql`, the server's `native-image.properties:1`, a line after
  `S/PostgresLifecycle.scala:271` [C]. **P6** `:281,337-339`: the start, the ledger's only writer
  (`S/EmbeddingIdentity.scala:79-92`) [C], reads the adoption after `EmbeddingLedger.record` and hands it out once it
  succeeded; later it can be another process's. Three suites (`T/ClaimOrderStartLineTest.scala:35`) gain a start.
- **P7** `S/IndexProfiles.scala:85-103`: the probe and `rebuilding` beside U7.R19's statement, one case holding them
  equal. **P8** new `S/ModelMeasurements.scala` over `PostgresModelReadings.on(c)`: the plane's reads on the requests'
  admission (`S/Database.scala:36`), the loop's units on `background` (`:40`); its `failureCode` knows Chronicle's
  `StorageFailure` (`S/PostgresFailures.scala:58-61`), as the shared store's does not
  (`PostgresModelReadings.scala:87-92`) [C]. Correction: V1's `Database.scala:41-43` is now the gated lane (`:23,43`).
- **P9** new `S/ServingModels.scala`: loop and plane, with `clock`, `sleep` and the log as parameters. **P10**
  `S/plugins/ChroniclePlugin.scala:28-40,72-76`. **P11** `S/Main.scala:16,173-185`; correction: the loop is no lifecycle
  of the graph (section 6). **P12** `S/Http.scala:18,177-310,398-404`. **P13** `:418` (the three files). **P14** texts:
  `O/:1313,1411-1414,1454,1673-1680,1875`, `chronicle/README.md:194,887`, `chronicle/CONTRACT.md:169`: what each number
  counts, the retention, log lines quoted from a run. `chronicle/models` gains no operation.
Web and packaging, 14. V2's eight (its 8) stand [C] (but `App.tsx:312` is `:334`): **W1** `W/index.html:2`; **W2**
`W/vite.config.ts:10-17`; **W3** `nix/pkg/chronicle/web.nix:5-8,29`; **W4** `nix/tests/chronicle-browser.nix:16-19`;
**W5** `W/src/activity/Activity.tsx:26-28,79,84,105`; **W6** `W/src/ModelUsage.tsx:53-72`; **W7**
`W/src/router.ts:8,105`; **W8** `W/src/activity/Overview.tsx:63`. Not V2's [C]: **W9** `W/src/App.tsx:67-82,233,328`
(the page's question); **W10** `W/src/activity/state.ts:9-14`, `W/src/activity.css:85`; **W11**
`W/tests-browser/harness.html` and two like it; **W12** `fixture.mjs:255-300`, `activity.mjs:40,63,537-565`,
`run-all.mjs:31-34` there, `W/ui-capture/scenes-activity.mjs:78-79`; **W13** `W/README.md:25,45,115,119`; **W14** E:
`chronicle/scripts/models-e2e.mjs`, `nix/tests/chronicle-models-e2e.nix`, `flake.nix:861-865,1010-1016`. No Nix module
and no option changes. `MODELS_REQUEST_TIMEOUT_MS` cannot be imported by path (the web's Nix source is rooted at
`chronicle/`, `nix/pkg/chronicle/source.nix:47,196-204`) [C]: a Vite alias or the served module [N].
## 2. The readings' tables
Precedent: 037 is the shared ledger's definition with `IF NOT EXISTS` (`T/EmbeddingBlockTest.scala:190-198`) [C].
- **(a) Chronicle's migration 041**, the definition with `IF NOT EXISTS`. A start: three `CREATE TABLE` without a
  foreign key (`PostgresModelReadings.scala:318-325`) [C] in its first transaction; no relation of the archive is locked
  or read, so it waits for nothing beyond its start lock, and a later start asks for no lock [I]. An earlier release
  ignores row 41 and the tables: each read of `ch_schema_migrations` asks for one number of its own (five in `M/`;
  `S/PostgresLifecycle.scala:194`; `S/ClaimOrderSeed.scala:37`), and "no start refuses a migration number that it does
  not know" (`M/040_embedding_space_change.sql:12-13`) [C]. The DDLs: a case as 037's.
- **(b) The adapter's own migrations in Chronicle's schema** (`PostgresRetrieval.scala:631-643`) [C]: its lock, `CREATE
  EXTENSION`, a second ledger, of digests, and all its tables for three. A later start compares five digests, and one
  that differs refuses it (`:639`), as no start of Chronicle does today; a later adapter would migrate Chronicle's
  database unasked. An earlier release ignores it; no DDL to keep equal.
- **(c) The definition run by the start's code under row 41**, as row 36 is (`S/PostgresLifecycle.scala:212`) [C]: as
  (a) without a file to keep equal, and so with the DDL in no file of `M/`. **To build: (a)**: `ch_model_minutes`,
  `ch_model_hours`, `ch_model_adoptions`, namespace `chronicle`, no rollback script (037 and 040 have none).
## 3. The annotation model
- **V1 holds** [C]: the pairs `annotation/annotation` and `annotation/mcp-test`, each with the series of a pair, two
  token sums and `usage_calls` among them (`ModelReadings.scala:15-16,56-93`); an end `Completed(usage)`, `Cancelled` or
  `Failed(code)` (`ModelRecorder.scala:21-42`); the card's `model`, `revision`, `policy` (`ModelsPlane.scala:28`).
- **Chronicle gives** [C]: the wait for the slot both purposes share (`S/ModelAdmission.scala:20-31`; no bound on its
  queue: "Busy" stays 0); the request's time; both token counts or none (`S/ModelTelemetry.scala:33-49`); the card's
  texts (`S/Core.scala:66`); a refused answer as `model-output` (`S/ModelRejection.scala:37`). A provider's back-off
  (`S/ProviderBackoff.scala:3-5,58-63`) holds jobs and lanes between claims: no wait and no series has it.
- **Against `chronicle-models-annotation.html`**: all it draws comes from these; **nothing of `shared/` has to change**.
  Missing: (1) "In use since" on the card: nothing records it (V1's; confirmed, Q464); (2) the tokens of an answer
  Chronicle refused: `Failed` carries none, so "Tokens" is of completed calls, while "Right now" counts every answered
  attempt (`T/ModelAccountingHttpTest.scala:26-58`) [C]; the shared recorder's (**Q5**).
## 4. The index's probe
- **A source** is a session the index shows some reader (`S/Database.scala:298-301`), published under a registered
  profile. **Counted: the pieces of its published generation**, which Chronicle embeds (V1 11, O10), by the recorded
  count (`ch_generation_lineage.pieces`), else its own chunks (`S/GenerationRows.scala:66-69`) [C]. The classes are
  U7.R19's (`S/IndexProfiles.scala:90-103`) over the archive: `embedded`, under this process's space; `pending`, under
  another, the owner on the deployment's profile and the head's job Queued or Running; `failed`, under another and not
  pending (U7's *waiting*); `sources`, their sum. **The statement** (the space twice, the deployment's profile),
  read-only on `background`, its statement timeout tightened to `ProbeDeadline` (as `S/ArchiveIndex.scala:502`):
  ```sql
  WITH o AS MATERIALIZED (SELECT u.id,t.profile AS target FROM ch_users u LEFT JOIN ch_owner_targets t ON t.owner=u.id
    WHERE u.enabled AND <ChronicleIndexing.allowsOwnerSql("u.id")>) SELECT x.class,count(*),sum(x.pieces)
  FROM (SELECT CASE WHEN gp.embedding_space=? THEN 'embedded' WHEN j.id IS NOT NULL THEN 'pending' ELSE 'failed' END
      AS class,coalesce(l.pieces,(SELECT count(*) FROM ch_chunks c WHERE c.generation=g.id)) AS pieces
    FROM ch_sources s JOIN o ON o.id=s.owner JOIN ch_generations g ON g.id=s.published JOIN ch_index_profiles gp
      ON gp.profile=g.profile AND gp.policy IN(<executable>) LEFT JOIN ch_generation_lineage l ON l.generation=g.id
    LEFT JOIN LATERAL (SELECT q.id FROM ch_jobs q WHERE gp.embedding_space<>? AND o.target=? AND q.session_id=s.id
      AND q.revision=s.revision AND q.profile=o.target AND q.state IN('Queued','Running')) j ON true
    WHERE NOT s.tombstone) x GROUP BY x.class
  ```
- **Expected** [I]: scans of `ch_sources`, `ch_generations` and `ch_generation_lineage` (12,918, 42,430 and 36,995 rows,
  16 MB of heap, `R/46-u7c-relation-sizes.tsv` [C]), hash joins, `ch_jobs` by its unique key for sessions under another
  space alone. U7's statement took 53 ms, 78 ms with every session pending, on scratch rows so sized (the spec, 6.2).
- **[N], asked of the coordinator** (plans and counts, no content): (1) `EXPLAIN (ANALYZE, BUFFERS)` of it on the team's
  database, `o` reduced to the enabled users, under the space in use and under one that no profile has (every session
  then asks `ch_jobs`); (2) the published generations without a recorded count, each a count through an index of 1.3 GB
  (`R/34-chunk-relations.tsv`) a minute: `SELECT count(*),count(l.generation) FROM ch_sources s JOIN ch_generations g ON
  g.id=s.published LEFT JOIN ch_generation_lineage l ON l.generation=g.id WHERE NOT s.tombstone`.
- **The page calls them "passages"** (`models-client.js:57`), this dashboard's word for a session's problem passages
  (`W/src/Conversation.tsx:328`); these it calls "retrieval pieces" (`:621`) [C] (**Q1**). A session never published
  waits unseen: outside a change the backlog chart is at 0, where the steady mockup draws up to 600.
## 5. A change of the embedding model in the view
- **`rebuilding`** is true exactly while a session of the archive is *pending* (U7.R19) under the answering process's
  profile: the state in which a reader of every session is refused. `O/` defines no "the change has ended" (`:1651` is
  of one reader's refusal; `:1811` uses the words) [C]; this is that sentence for the archive, and the unit writes it
  there (**Q3**). One statement at each summary, on the requests' admission, from the unfinished jobs
  (`M/033_claim_order.sql:9-10`), ending at the first pending session. Not from the record of a retargeting
  (`S/EmbeddingSpaceChange.scala:33-53`): it says when a change began, never that it ended, and an owner's retry of a
  failed job makes a session pending again: the notice then returns, as the refusal does.
- **The figures**: the probe's last reading under this process's adoption (`ModelsPlane.scala:184-187`): "E of S …
  embedded again" and its bar; "P waiting", U7's *pending*; **"F failed", the count apart** (Q445), U7's *waiting*.
  **Earlier models**: `earlier[].embedded` (`:175-177`), "–" where nothing was written.
- **The hold** shows the module's alert and its index line, and no notice of a change: `rebuilding` is false, since
  before another process's start nothing is of another space and after it no owner targets the held profile [I].
- **Against `chronicle-models-change.html`**, every difference: (1) no "In use since" on the Annotation card; (2) "HTTP
  error", "per completed call on average", no number in flight with "All" (1, 2: Q464); (3) pieces of published sessions
  (section 4); (4) "waiting" is U7's *pending*, and "failed" U7's *waiting*, untrue of a session that waits without a
  failed job (**Q2**); (5) "about N h left" divides all that is not embedded, the count apart included
  (`models-client.js:499`); (6) in the first minute after the start that adopted, no progress and "The index has not
  been read yet."; (7) untrue of Chronicle since Q445 (**Q4**): "…return when everything you can see is embedded again",
  "every passage is being embedded again", the hold's "embeds all N passages again".
## 6. The lifecycle
- **The recorder**: one a process, a value of the graph, given to the `ModelHttp` that embedder, annotator and MCP model
  share (`S/plugins/ChroniclePlugin.scala:38-40,58`) [C]. A hold refuses a call before its slot (`S/Models.scala:97,99`:
  told `ended` alone, `model-identity`) or at its turn (`:125`). **Writers**: each `serve` and `serve-standby`, under
  its own writer id, with its own probe; `migrate`, `reseed-claim-order` and `password-hash` build no graph
  (`S/Main.scala:19-38`) and write nothing. Rule 6 has no case: `embedding` is required (`S/Core.scala:432`) [C].
- **The loop**: a resource of `Main.serve` (`S/Main.scala:173-185`), acquired after the start and before the listener,
  in `serve` and `serve-standby` (`:39-43`). Not a lifecycle of the graph, as V1 has it: the graph's resources are
  acquired before the archive's start (`:136-142`) [C], when no adoption is recorded and, at a first start, no table
  exists. A failed start never acquired it. A stop: worker and listener end, then the loop writes what waits and the
  minute in progress within `StopDeadline` (5 s), then the pool closes [I].
- **ClickHouse**: `Http` and `Main.serve` take the mount as a value of a closed type, mounted or absent with its reason,
  no default, bound where the graph chooses the storage (`S/plugins/ChroniclePlugin.scala:12-23`); a wiring of that
  storage (none exists, `S/storage/clickhouse/ClickHouseStorage.scala:19-21` [C]) must say "absent": then no route (404
  as any unknown path, `S/Main.scala:176`), no loop, no outlet. A sentence at `O/:1875`.
## 7. The route and the page
- **Where**: a case of `declaredRoutes` (`S/Http.scala:177`) for every request under `/api/models/`. Before the plane:
  `accountBoundary(r,false)` (`:39-51`: no query, one `Host` of the configured origin, at most one `Origin` and cookie,
  **no `Authorization`: a token is `forbidden`**), then `auth.browser(cookie)` (`S/Auth.scala:283`: none and a forged
  one are `unauthorized`) [C]; nothing was read. After the plane's answer `auth.browser` again, whose refusal replaces
  it. No scope asked, no cookie set. `refused`: 404, 400, 503 with `Retry-After` (`Http.scala:371-372`), 500 (`:403`).
- **Under no exclusion** (rule 1): the plane's reads, the history and `rebuilding` on the requests' admission, the
  loop's write and probe on `background`; only `maintenance` and `publication` take the publication gate
  (`S/Database.scala:23,43,46`) [C]. **The policy** of the static answers (`S/Http.scala:421`: `default-src 'self'; …`)
  [C]: the module loads from the origin and asks it alone (its README), so meets it [I]; B3 and E hold it.
- **The section**, the mockups': `section.page.page-narrow[data-view="activity-models"]`, a `div.stack-lg` with `<div
  data-models-outlet="embedded" class="stack-lg">` and after it `ModelUsageView` as "Right now" (an `h2` in
  `div.page-head.models-now-head`; the rest as today); the tab reads "Models". The page asks `GET /api/models/v1` once
  for a signed-in user, with the module's deadline through an `AbortSignal`. Only 404 means no view: the section is then
  today's. Any other outcome, the deadline's running out among them, keeps the outlet.
- **The address**: `#/activity/models`; `#/activity/usage` is rewritten to it in place (today an unknown segment gives
  the default route, `W/src/router.ts:105,236`) [C]. **A user without `Read`** does not exist: every browser session has
  all three scopes (`S/Auth.scala:167,185`) [C], so `W/src/activity/Activity.tsx:82` never hides the section.
## 8. Tests, each with what it fails without
- Server, on PostgreSQL, through `IdentityCases.serving` (`T/EmbeddingIdentityFixtures.scala:138-172`) with P9's clock
  and sleep overridden. **S1** an ingest the worker annotates and embeds, a semantic search, an MCP test, a moved
  minute: `history/1h` through the route has a completed call of each pair with sizes and tokens, the summary both cards
  and the index (P1 to P3, P7, P9, P11). **S2** a refused answer is `model-output` without tokens; vectors of another
  size and a refused MCP reply fail; a hold is `model-identity`; marks that throw fail no request (P2 to P4).
- **S3** no cookie and a forged one 401, the tables unread; **an issued token, without a cookie or beside one, 403**; a
  query 400; another path 404; a failing store 503; a session ended during the read 401; no `Set-Cookie` (P12).
- **S4** on the stores of U7's search suite: the archive's counts of sessions are `embeddingProgress`'s for a reader of
  all; `rebuilding` is true with one pending session, false once it is published or failed; `index` in pieces; a
  generation without a recorded count (P7, P8). **S5** a start under another manifest answers no `index` until its first
  minute and keeps the earlier model's count; a stop stores the minute in progress; a failed start leaves no row;
  `serve-standby` writes its own (P6, P9, P11). **S6** 041 is the definition but for `IF NOT EXISTS`; a second start
  changes nothing (P5). **S7** the three names; an absent mount answers 404 (P12, P13).
- Browser, in `chronicle-browser`, which has no server (`nix/tests/chronicle-browser.nix:1`) [C], so that the brief's
  "real server of its fixture" is E's. **B1** new `W/tests-browser/activity-models.mjs`: the section from the tab and
  from `#/activity/usage`, the mockup pages' data (`shared/models-web/dev/mock/chronicle-models*.json`) as the fixture's
  answers, "Right now" under them. **B2** 404 gives today's section and no outlet; held, the outlet stays and the
  request is aborted at 15 s of the page's clock, not before. **B3** the built bundle under the server's header (as
  `W/tests-browser/theme-retry.mjs:102-131`): no `securitypolicyviolation`.
- **E, the native executable.** Its one check, `chronicle-account-e2e` (`nix/tests/chronicle-account-e2e.nix:1-3`) [C],
  does not ask the route. The unit adds `chronicle-models-e2e`, in `verify chronicle` (**Q6**): the packaged server and
  dashboard, an owned PostgreSQL, an embedding stub. It has the route's answers (200, 401, 403), V2's `modelsViewFlow`
  against a real server, as its README asks (`shared/models-web/README.md:328-330`), and rule 3's real-minute scenario.
## 9. On-demand checks
Of `AGENTS.md:28-33` one guards what changes: **Chronicle's indexing recovery** on the native executable
(`chronicle/tests/README.md`), since P1 to P3 wrap the worker's requests: one case, bounded at 360 s
(`chronicle/tests/indexing-recovery.test.ts:98`) [C]; its build's time is [N]. The others guard nothing that changes.
## 10. Slices
Each a commit that compiles and passes its suites (lines of code, of tests). **1** migration 041; S6 (20, 60). **2** the
marks, P1 to P4; S2 (130, 250). **3** the store's side, P6 to P8; S4 (170, 300). **4** the mount, P9 to P13; S1, S3, S5,
S7 (220, 450). **5** the page, W1 to W13; B1 to B3 (170, 400). **6** E, W14 (60, 220). **7** the texts, P14, W13, this
plan as built (150). About 2,600 lines: one author's context does not hold them with their runs. **The cut is after
slice 4**: the server is then whole and verified; slices 5 to 7 need of it the route's statuses and V1's answer.
## 11. Not established, and what asks a ruling
Not established, beside section 4's readings: that a version's recorded count is of all it holds; that the shared
classes need no entry in Chronicle's native metadata; what `view.mjs`'s jump of two hours does to the page's connection
(`W/tests-browser/fixture.mjs:22-24`); that React leaves the children the module puts into an element it rendered empty.
- **Q1** What the probe counts, and its word. (a) Pieces, called "passages" as confirmed: this dashboard's word for
  another thing. (b) Pieces, and the coordinator changes `APP_TEXT.chronicle` to "pieces", with the three pages'
  comparison lists. (c) Problem passages, `sum(passage_count)`: the word is exact, the session pages count the same, and
  the statement reads `ch_generations` alone; but it is not O10's unit, and what the column holds for every generation
  is [N]. (d) Sessions: new ones wait visibly; a change as (b)'s. Recommended: (b); (c) if the word stays.
- **Q2** "failed" for U7's *waiting*: (a) so, and the texts say that it also counts a session that waits without a
  failed job; (b) failed jobs only, and the three no longer add up to `sources`; (c) a word of Chronicle's in the shared
  table. Recommended: (a). **Q3** Section 5's definition of "the change has ended" (the notice returns after an owner's
  retry): confirm it, or name the sentence of `O/` that the brief means.
- **Q4** The three sentences that Q445 made inexact: (a) as confirmed, the exception stated in `O/`; (b) the coordinator
  changes `APP_TEXT.chronicle.change`. Recommended: (b) for that one, (a) for the other two.
- **Q5** The tokens of refused answers are in no sum of the view: (a) the texts say so beside "Right now"; (b) a change
  of the shared end. Recommended: (a). **Q6** E as a new check of `verify chronicle` (about three minutes with its real
  minute [I]) or as a second scenario of `chronicle/scripts/account-e2e.mjs`. Recommended: the new check.
## 12. As built (2026-12-06)
Built in two groups: slices 1 to 4 and the corrections after their review on `agent/em-v3` (closed at `f308fe531`),
slices 5 to 7 on `agent/em-v3-g2`. `v3-build-log.md` has every place, case, run and difference; this section is what
a reader of the plan must know that the sections above do not say.
- **The rulings** (`campaign/unit-V3-group1.md`, its last section; `campaign/unit-V3-group2.md`). **Q1** (b): pieces,
  and the page's word is "pieces" (the owner's Q487): `APP_TEXT.chronicle`, the shared module's tests and the
  comparison lists of its three mock pages changed with it. **Q2** (a). **Q3**, narrowed: `rebuilding` is decided
  at each summary and is absent while the identity is held; a summary made while a hold begins or ends can carry
  both, and the page shows both. **Q4** (b) for the sentence under the notice, which is written from the code; (a)
  for the other two, whose exception `O/` states. **Q5**, narrowed: a failed call has no tokens, and an answer that a
  client's decoder refuses, or an MCP reply that the run refuses, is one; an annotation answer that the job rejects
  after it was returned is a completed call with its tokens. **Q6**: the new check.
- **Section 5, the hold**: "no notice of a change" is a rule of the mount (`S/ServingModels.scala`, `rebuilding`),
  not a consequence of the stores, and it does not hold of the one answer made while a hold begins or ends.
- **Section 5, "null until the first minute"** (difference 6) and `index` generally: the reading is the adoption's,
  not the process's. It is null only for an adoption without a reading of the last hour; a restart and a second
  process under the same adoption answer the last one written under it.
- **Section 7, "Only 404 means no view"**: only a 404 without a `Failure` body, which is what a server without the
  mount answers. A 404 with `not-found` is a path that the plane does not have, and keeps the outlet. A request with
  a token and a query is 400, before 403.
- **Section 7, under no exclusion**: no publication gate; but a connection as every request waits for one, and a
  start of another process as every read of the archive's tables does (the handoff of the build log has the three).
  The ledger's history and `rebuilding` end their statement at 5 s too (`ModelMeasurements`' `readDeadline`).
- **Section 7, the address**: `#/activity/usage` is a fragment kind of its own, rewritten in place before the route
  is applied, so the entry arrives as a link to the section's own address does. The module's `#models` is not
  Chronicle's: its outlet is embedded and owns no fragment, and the router is unchanged for it (the coordinator's
  ruling).
- **W9**: the page keeps the answer of its one question for as long as it shows that user, also across a
  reconnection of its socket. E's scenario found it: section 11's open point, what `view.mjs`'s jump of two hours
  does to the page's connection, is that it reconnects.
- **W14, E**: it also holds the 400 of a query and the plane's own 404, and runs `serve`, not `serve-standby`.
- **P14**, as written: `O/`, "The Models view (migration 041)" and the five sentences of the change's section that
  said that no view exists; `chronicle/CONTRACT.md`, "The Models view"; `chronicle/README.md`, four places. The log
  lines that they quote are copied from three runs against an owned database (`s7-probe-*.log` of the evidence);
  the loop's lines that no run produced are described and not quoted.
- **Section 11's other open points.** That React leaves the children that the module puts into the outlet: the two
  forms of the section are keyed apart and the cases hold the outlet's content through the page's re-renders; no
  case guards the keys themselves. That the shared classes need no entry in Chronicle's native metadata: E's run on
  the native executable (the build log's slice 6 has its result).
