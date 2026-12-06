# Unit V3, group 1: Chronicle's Models view, the server: build log

Of 2026-12-06, on `agent/em-v3` from `a53b322bc`. The plan is `v3-chronicle-mounting-plan.md` (slices 1 to 4 of its
section 10); the rulings are the coordinator's brief `campaign/unit-V3-group1.md`. `S/` is
`chronicle/server/src/main/scala/chronicle/`, `T/` `chronicle/server/src/test/scala/chronicle/`, `M/`
`chronicle/migrations/`. Logs of runs are under
`/home/pavel/work/flakes/ponygirls/.local/embedding-models-20261205/evidence/V3/group1/` (`E/` below). A single suite
runs through `E/one-suite.sh`: one PostgreSQL cluster of the run's own, made as `chronicle/scripts/test-postgres.sh`
makes one, with the runner's marker, stopped and removed when the run ends.

## The plan's line numbers against this tree

The plan was written at `cebb29a7b`. Between it and `a53b322bc` three files of `S/` changed (`Application.scala`,
`IndexProfiles.scala`, one line, and `Search.scala`) and nothing of `shared/`. Every place the plan names for slices
1 to 4 was read again here and stands at its line: `Models.scala:84,86,96,97,99,100-109,125,178-187`;
`ProblemPassageHttp.scala:54`; `McpTestModel.scala:162-163`; `PostgresLifecycle.scala:194,212,271,281,337-339`;
`EmbeddingIdentity.scala:79-92`; `IndexProfiles.scala:85-103` (its line 118 is the one that changed: the refusal's
code is `embedding-change`); `Database.scala:23,36,40,43,46,298-301`; `PostgresFailures.scala:58-61`;
`plugins/ChroniclePlugin.scala:12-23,28-40,58,72-76`; `Main.scala:16,19-38,39-43,136-142,173-185`;
`Http.scala:18,39-51,177,371-372,398-404,418,421`; `Auth.scala:167,185,283`; `ArchiveIndex.scala:502`;
`GenerationRows.scala:66-69`; `T/ClaimOrderStartLineTest.scala:35`; `T/EmbeddingIdentityFixtures.scala:138-172`;
`T/EmbeddingBlockTest.scala:190-198`; the server's `native-image.properties:1`; in `shared/`,
`PostgresModelReadings.scala:87-92,318-325` and `ModelsPlane.scala:28,175-177,184-187`.

## Slice 1: migration 041 (P5), with S6

**Built.**
- `M/041_model_readings.sql` (new): the three `CREATE TABLE IF NOT EXISTS` of `ch_model_minutes`, `ch_model_hours`
  and `ch_model_adoptions`, each the shared store's statement
  (`PostgresModelReadings.definition`), and the row 41 of `ch_schema_migrations`. No rollback script.
- The server's `native-image.properties:1`: the file's name after 040's.
- `S/PostgresLifecycle.scala`: `migrate(c,"041_model_readings.sql")` after 040's line (now line 275), and three lines
  of the class's comment after the ledger's paragraph.
- `S/ModelMeasurements.scala` (new, its beginning): the object with the three tables' names
  (`ModelMeasurements.tables`) and the namespace, which is the ledger's (`EmbeddingLedger.namespace`, `chronicle`).
  Slice 3 adds the store's side to this file.
- `T/PostgresAdapter.scala:98` (the test tree's reset of a store, no assertion): the three tables are emptied with the
  rest, so that a case finds no readings of the case before it; its comment says so.
- `T/ModelReadingsMigrationTest.scala` (new, S6, two cases): the file's statements are the store's definition but
  for `IF NOT EXISTS`, with the names and the namespace; on PostgreSQL a start records row 41, and a second start of
  the process and a start of a process beside it leave the three tables (the same relation files) and a row of each
  as they were.

**Failed first** (`E/s1-failfirst.log`, the line of 041 in `PostgresLifecycle.start` commented out, everything else
of the slice in place): `ModelReadingsMigrationTest`, 1 failed of 2. The PostgreSQL case failed
`chronicle.StorageFailure: database-unavailable` (`Caused by: ponygirls.runtime.JdbcFailure: database-unavailable`)
at the fixture's reset, whose `TRUNCATE` names the three tables that the start had not made; the runtime prints no
text of PostgreSQL's. The case of the file's statements passed: it needs the file, not the line.

**Runs** (each on a cluster of its own; `E/s1-pass.log`, `E/s1-neighbours.log`):
- `testOnly chronicle.ModelReadingsMigrationTest`: 2 cases, 0 failed.
- `testOnly chronicle.NativeResourcesTest chronicle.ArchiveLifecyclePostgresTest chronicle.EmbeddingIdentityStartTest`
  (the selectors of the native image's resources, the port's start on PostgreSQL, the start with the ledger): 1, 11
  and 15 cases, 0 failed.

**Differences from the plan.** None of substance. The plan's S6 says "a second start changes nothing"; the case also
starts a second process beside the first (`ContractStore.under`), which is the start that another process makes.
The reset of the test tree's stores is not in the plan; without it the readings of one case would be the next one's.

**Not established in this slice.** That an earlier release starts beside the three tables and row 41 was read, not
run (the plan's section 2: each read of `ch_schema_migrations` asks for one number of its own).

## Slice 2: the marks (P1 to P4), with S2

**What a call is, in Chronicle.** One request that a model client (the embedder, the annotator, the MCP test model)
hands to `ModelHttp`, with the client's own acceptance of the answer. So an answer that the client refuses after the
exchange is a failed call (the plan's correction of P2 and P3), and what a client refuses of its input before it
has a request to hand over (the embedder's two bounds, `Models.scala:196-197`; the bounds of the annotator's request;
an MCP test's `mcp-context-limit`) is no call: nothing was asked of a model, and the live table ("Right now") counts
none there either. The hold that refuses a request before its slot is a call (the plan's section 6).

**Built.**
- `S/ModelMarks.scala` (new, P4). `ModelCall`: the four marks a request tells (`queued`, `started`, `left`,
  `answered` with what the answer reported of its tokens). `ModelMarks(embeddings, annotations)`: `embedding(purpose,
  texts, bytes)(request)` and `annotation(purpose)(request)` run a client's call between its marks and tell `ended`
  once, as the caller is told (`guaranteeCase`): completed, cancelled, or failed under `ModelMarks.name(error)`, one of
  the eleven. `ModelMarks.of(recorder)` is the process's. Every mark is guarded here as well as in the shared recorder;
  a recorder that gives no marks leaves the call unmarked. No mark takes an owner.
- `S/Models.scala`: `ModelHttp` carries `marks` (a fifth constructor parameter; the constructor for untyped statuses
  takes it too); `post`, `postDecoded` and `postGuarded` take the call's marks as their first parameter (`:90-103`);
  `admitted` (`:106-117`, P1) tells `queued` before the slot of the purpose, and inside the slot `started` and, as a
  finalizer, `left`; `exchanged` (`:134-135`) tells `answered` before the answer is decoded. `OpenAIEmbedder.embed`
  (`:188-205`, P2) opens the call with the inputs and their bytes, measured once for the bound and the size, and
  decodes the vectors inside it.
- `S/ProblemPassageHttp.scala:56-57`, `S/McpTestModel.scala:164-166` (P3): each opens its call around its request; the
  MCP reply is decoded inside the call.
- `S/plugins/ChroniclePlugin.scala:38-40`: the process's one `ModelRecorder` on the system's monotonic clock, and
  `ModelMarks.of` it; `ModelHttp` is wired with them by its constructor.
- The table of names (`ModelMarks.name`): a failure with a code (a `DomainError`, which is how every failure of a
  request leaves `ModelHttp`, or a `RetrievalError`) is counted under the name of that code, cut at its first `/`:
  `model-output/truncated`, `model-output/refusal` and `model-output/unknown-tool` are `model-output`. Every other
  code (`stale-claim`, `mcp-approval-required`) and every failure without a code is `other`. So a response beyond its
  byte bound and an answer that is no JSON are `model-output` in Chronicle: `ModelHttp` raises both as a
  `ModelRejection` of that code (`Models.scala:140-141`), which is what the caller is told; the names
  `model-response-bound` and `model-json` stay empty here.
- Tokens: what Chronicle's own reading of `usage` gives (`ProviderUsage.parse`, the reading of "Right now"): an
  embedding call the prompt's, an annotation call both or none. It takes a whole number in any spelling (`13.0`),
  where the shared client's reading takes digits only: a provider that writes its counts so is counted here and not
  by the three other services.

**Failed first** (`E/s2-failfirst.log`: the vectors and the MCP reply decoded outside the call, as when the end is
told where the request ends, and the marks unguarded): `ModelMarksTest`, 3 failed of 6. The embedder's case:
`"embedding/documents/completed" -> 2` for 1, `"input_tokens" -> 26` for 13, no `failed/model-output`: the refused
answer was a completed call with its tokens. The MCP model's case likewise. The case of the marks:
`java.lang.IllegalStateException: a mark that throws` in the place of the vectors.

**Runs** (`E/s2-pass.log`, one cluster): `ModelMarksTest` 6 cases; with it `InProcessModelAccountingTest` 8,
`LoopbackModelAccountingTest` 6, `EmbeddingGuardRequestTest` 5, `ModelGraphTest` 1, `ModelHttpTest` 6,
`McpTestModelTest` 9, `ProblemPassageHttpTest` 20, `DummyPassageWorkerTest` 10, `PostgresPassageWorkerTest` 11,
`ProviderHoldDummyTest` 52, `ProviderHoldPostgresTest` 57, `ProviderBackoffClassificationTest` 3,
`OwnerIndexingJobsTest` 8, `EmbeddingHoldTest` 4, `TimingDefaultsTest` 7, `McpSearchGuidanceTest` 10,
`AnnotationContinuationDummyTest` 14: 237 cases, 0 failed.
`E/s2-transport.log`: `ModelTransportTest` 3 and `ModelTransportBodyGapTest` 1 (their four calls of `post` changed),
0 failed.

**Existing suites.** No assertion was changed or removed. Fourteen constructions of `ModelHttp` (in seven files)
gained `ModelFixtures.marks`, the marks of a recorder that nothing drains, and fourteen direct calls of `post` and
`postGuarded` (in six files) gained `ModelFixtures.unmarked`, a request's marks that count nothing; four of those
lines hold an assertion, whose expected value is as it was. `ModelFixtures` has the two values.

**Differences from the plan.**
- The plan's P1 to P3 name the places; the shape is this slice's: the request's three entries take the call's marks
  as a parameter (the caller that tells the end and `admitted` that tells the slot's marks need one object, and
  `ModelCallContext` is a key of the live table, so it cannot carry it), and a fourth mark, `answered`, brings the
  answer's usage to the end, since the annotator's caller sees the decoded answer and not its JSON.
- S2's "a hold is `model-identity`" is held for both places of the guard: the request refused when it begins (told
  its end alone: no wait is observed) and the answer refused for its stamp (a call that held a slot).
- Added to S2: a cancelled call, and that a call which waits for the slot of its purpose is not in flight (the most
  in flight is the purpose's slots: `left` is told before the slot is free).

## Slice 3: the store's side (P6 to P8), with S4

**Built.**
- P6, `S/EmbeddingIdentity.scala:99-102` (`EmbeddingLedger.bound`, `history`) and `S/PostgresLifecycle.scala:74-78,248,
  294,353`: the start reads the ledger's current adoption in its first transaction, straight after
  `EmbeddingLedger.record` (`internal` unless it is of the manifest the start recorded), and the lifecycle object
  answers it from `adopted` once the whole start has succeeded: none before, none of a failed start. Nothing of the
  constructor, of its five forms or of the port `ArchiveLifecycle` changed.
- P7, `S/IndexProfiles.scala:104-155`, after U7.R19's `visible`: `Archive(sessions, pieces)`, each the three classes
  `embedded`, `pending`, `waiting`; `archive(c, indexingDefaultEnabled, deployment)`, the plan's statement (the
  column is named `standing`); `Archive.index`, the four numbers of a minute in pieces, with `failed` the class
  `waiting`; and `rebuilding(c, …)`, one `EXISTS` from the unfinished jobs of the deployment's profile.
  **The probe is this one function and its unit is decided here**: which sessions (`archive`'s `WHERE` and its `o`),
  which class, and what is counted (`coalesce(l.pieces, the generation's own chunks)`).
- P8, `S/ModelMeasurements.scala` (the class beside slice 1's object): `readings` (the plane's reads) and `adoptions`
  and `rebuilding` on the requests' admission (`db.transaction`), `recording` (the loop's units) and `probe` on
  `db.background`; a read and the probe tighten the transaction's statement timeout to their deadline before their
  first statement (`ServerTimeout.tightenTransaction`), and a deadline below a millisecond is `config`.
  `ModelMeasurements.failureCode`: of a Chronicle `StorageFailure` the code of the JDBC runtime's failure it carries,
  of the stores' common failure its class's code, of anything else none.

**Rule 1, by the lines.** `Database.transaction` (`Database.scala:36`) runs `admitted(…)`, and `admitted` (`:23`)
takes the publication gate only for the lane `Gated`. The requests' view is the lane `Requests` (`:15`) and
`background` the lane `Background` (`:40`); the gated lane is `maintenance` (`:43`), and `publication` (`:46`) takes
the gate itself. `ModelMeasurements` calls `db.transaction` and `db.background.transaction` and nothing else. Held by
a case without a new seam: while a unit of `db.maintenance` holds the gate's one permit (a second such unit is seen
to wait), the loop's write, its settling and its probe and every read of an answer are made.

**The probe's deadline (the brief's ruling on the readings, part a).** The probe's statement timeout is the deadline
`ModelMeasurements` is made with and nothing longer; a probe that runs out fails by the store
(`StorageFailureClass.DeadlineExceeded`), and its transaction has ended by then: the effect is `IO.blocking`, which
the writer's cancellation does not interrupt, so a probe that the loop gave up (`ModelReadingsWriter.within`: the
loop goes on at once and cancels the probe beside it) holds its connection of the background admission until
PostgreSQL has ended the statement, at most the deadline after the statement began. The case holds a short deadline
(400 ms, a constructor parameter) against a table held exclusively: the failure comes after the deadline and not
before, and long before the pool's own 30 s. That production gives the loop's own wait is slice 4's wiring and its
case; the loop's side (a minute without a reading of the index, and the next one with it) is slice 4's S5.

**Failed first** (`E/s3-failfirst.log`: `rebuilding` a constant false, `index` in sessions, the start's hand-out
and the probe's deadline left out): `ModelMeasurementsTest`, 4 failed of 6. The first case at "before the change:
the probe" (sessions where pieces are expected); the second at `IndexState(43,43,0,0)`; the third
"ended after 30017440183 nanoseconds" (the pool's statement timeout, not the probe's 400 ms); the sixth at
`kept.adopted`. The cases of the gate and of the store's rows passed: they hold what the shared store and the
admissions give.

**Runs** (`E/s3-pass.log`): `ModelMeasurementsTest` 6 cases; `EmbeddingSpaceSearchPostgresTest` 11,
`EmbeddingIdentityStartTest` 15, `EmbeddingSpaceStartPostgresTest` 27, `ArchiveLifecyclePostgresTest` 11,
`IndexProfilesTest` 6: 76 cases, 0 failed.

**Existing suites.** None changed.

**Differences from the plan.**
- P6: the plan says that the start "hands out" the adoption; here the lifecycle object keeps it and answers it
  (`PostgresLifecycle.adopted`), so that neither the constructor's forms nor the port change. Slice 4's graph binds
  the object for the mount.
- P7: `rebuilding` asks the owner's indexing as well (`ChronicleIndexing.allowsOwnerSql`), as `visible` and the probe
  do: a session of an owner whose indexing is off is pending for nobody.
- S4 is on a store of U7's fixtures (`PostgresAdapter.database`, `ContractStore.under`), in a suite of its own
  (`ModelMeasurementsTest`); it holds the three statements equal at nine moments of one change, among them a failed
  job, its retry (the notice returns), a session that was never published, an owner whose indexing is off and a
  disabled owner.

## Slice 4: the mount (P9 to P13), with S1, S3, S5, S7

**Built.**
- P9, `S/ServingModels.scala` (new). `ModelsTiming(clock, sleep, probeDeadline)` and its `production` (the system's
  clock, real waits, `ModelReadingsWriter.ProbeDeadline`). `ServingModels(measurements, recorder, identity,
  annotation, adopted, timing, say)`: `recording`, a resource that runs the shared writer loop under a writer id drawn
  at its acquisition and the key of the adoption the process is bound under, and whose release cancels the loop and
  returns when the loop has written its last minute; `plane(settings)`, the shared plane with Chronicle's binding
  (the identity's manifest, source and live state, that key, `ModelMeasurements.rebuilding`), the ledger's history and
  the annotation model. `ModelsMount`: `Mounted(models)` or `Absent(reason)`, with `recording(told)`: of an absent
  view nothing but one line.
- P10, `S/plugins/ChroniclePlugin.scala:14-24`, where the graph chooses the storage: the lifecycle is bound as
  `PostgresLifecycle` and the port to it, so that the mount can ask the object for the start's adoption;
  `ModelsTiming.production`; `ModelMeasurements` of the preferred profile and the timing's deadline; `ServingModels`
  with the annotation model's three texts (`annotation.model`, `annotation.revision`, the request policy's
  `identity`) and the service's log (the loop's lines, as warnings); `ModelsMount.Mounted`.
- P11, `S/Main.scala:17` (`RuntimeServices.models`) and `:177-186`: `serve` holds `models.recording` in a stage
  `models` around the stage `bind`, in `serve` and `serve-standby` alike: acquired after the archive's start and
  before the listener, released after the worker and the listener and before the graph closes the pool.
- P12, `S/Http.scala:19` (the constructor's last parameter, `models: ModelsMount`), `:177-204` (the plane with this
  server's settings, and the answer with its second check), `:206` (the first case of `declaredRoutes`: every request
  under `/api/models/` of a server whose mount is `Mounted`), `:593-603` (the path and the plane's codes).
- P13, `S/Http.scala:447`: `/models.js`, `/models-client.js` and `/models.css` are entry points: served with
  `no-store` and without validators, as the account's three.

**The route's answers** (rule 2; every answer has exactly one `Cache-Control: no-store` and no `Set-Cookie`):

| Request | Status | Body |
|---|---|---|
| a live browser session, `GET /api/models/v1` or `/api/models/v1/history/{1h,24h,7d,30d}` | 200 | the plane's answer |
| no cookie, or a cookie that names no live session | 401 | `Failure` `unauthorized` (with `WWW-Authenticate`, as every 401 of this server) |
| an `Authorization` header, with or without a cookie; an `Origin` other than the configured one; a `Host` other than the configured origin's; more than one `Origin`, `Host` or cookie | 403 | `Failure` `forbidden` |
| a query string | 400 | `Failure` `invalid` |
| a live session, any other path or method under `/api/models/` | 404 | `Failure` `not-found` |
| a live session, the store fails or a statement of an answer's reads runs out of its 5 s (the readings, the ledger's history, `rebuilding`) | 503 with `Retry-After: 5` | `Failure` `unavailable` |
| a live session, anything else fails the answer (a stored row that fails its read) | 500 | `Failure` `unavailable`, "request failed"; one fixed line in the log |
| a session that ended while the readings were read | 401 | `Failure` `unauthorized`, in the place of whatever the plane answered |
| a server whose mount is `Absent` | 404 | none: the answer to any path the server does not have |

The first check (`ModelsPlaneSettings.authorized`) is the account boundary of a browser's read
(`Http.accountBoundary(r, false)`) and `auth.browser`; nothing of the readings, of the ledger or of the index is
read before it (S3 holds it with those tables locked against every reader). No scope is asked (rule 3).

**Failed first** (`E/s4-failfirst.log`: `serve` without the mount's resource, the plane's `authorized` and the
second check left out, the three names not among the entry points, an absent mount taken for a mounted one):
`ModelsMountTest` 5 failed of 6, `StaticHttpTest` 9 failed of 29. S1 and S5: "the loop waits for its minute
boundary" and "the loop comes to wait for its next minute" (no loop). S3: its first refusal, a 401, was the plane's
answer after a read of the locked tables. The case of a server without a start: `TimeoutException: 30 seconds` (it
served). S7: the answer of an absent mount was no 404. `StaticHttpTest`, for each of the three names and each
validator: line 117, a stale answer. The sixth case of `ModelsMountTest` passed: it holds the graph's recorder,
which slice 2 wired.

**Runs.** Of the head as committed, `E/s4-final.log`: `ModelMeasurementsTest` 6, `ModelsMountTest` 6,
`TimingDefaultsTest` 8, `StoreFailureHttpPostgresTest` 5, `StoreFailureHttpMemoryTest` 5, `BrowserWebSocketTest` 22,
`EmbeddingSpaceStartPostgresTest` 27, `EmbeddingBlockTest` 15: 94 cases, 0 failed. Before the read deadline was
added, `E/s4-pass.log`: `ModelsMountTest` 6 cases (17 s), `StaticHttpTest` 29, `TimingDefaultsTest` 8,
`ClaimOrderStartLineTest` 2, `ProviderBackoffConfigTest` 4, `WorkerFailureServeTest` 1: 50 cases, 0 failed.
`E/s4-neighbours.log`: `EmbeddingSpaceSearchPostgresTest` 11, `MessageContextHttpTest` 8, `VersionedSearchTest` 1,
`EmbeddingHoldTest` 4, `EmbeddingIdentityStartTest` 15, `ModelGraphTest` 1, `LiveMcpGraphTest` 2, `PoolWiringTest` 4,
`AccountHttpTest` 15, `ModelMarksTest` 6, `ModelMeasurementsTest` 6, `ModelReadingsMigrationTest` 2,
`EmbeddingSpaceJobTest` 18, `StartFailureLineTest` 2: 95 cases, 0 failed. The two whole lanes: the last section.

**Existing suites.** No assertion was changed or removed.
- P6 and P11, the three suites that serve through `Main.serve` gained the archive's start of their graph's own
  lifecycle before it (`Main.start`), and an identity decided on the adoption their database's ledger holds
  (`ModelFixtures.declared(config, db)`): `ClaimOrderStartLineTest:30,35`, `ProviderBackoffConfigTest:57,63`,
  `WorkerFailureServeTest:35,57`. Without the start their `serve` is refused in the stage `models`.
- P12, the five constructions of `Http` outside a graph gained `ModelFixtures.noModels`, an absent mount:
  `BrowserWebSocketTest`, `EmbeddingSpaceSearchPostgresTest`, `MessageContextHttpTest`, `StoreFailureHttpTest`,
  `VersionedSearchTest`.
- P13, `StaticHttpTest:89`: the three names joined the list of entry points, nine more cases of its existing
  assertions.
- Fixtures: `IdentityCases.timed` (a server whose Models view has a case's clock; the other entries give
  `ModelsTiming.production`); `ProviderStub.usage` (the stub's 200 answers of `/chat` and `/embedding` report a usage
  when a case sets one; unset, they are as before).

**Differences from the plan.**
- The plane is made when a request first asks for it (`Http`'s `lazy val`), not when `Http` is: the graph builds
  `Http` before the archive's start, and the plane's binding needs the start's adoption. The loop is acquired first,
  so a process without that adoption never listens (`stage=models code=internal`).
- `ModelsTiming` also holds the probe's deadline, so that one value says what a process is wired with, and
  `TimingDefaultsTest` holds it (the system's clock, real waits, 5 s, the loop's minute).
- An absent mount logs one line when the server serves (`chronicle models view absent: <reason>`); the plan has no
  line. No wiring of this tree is absent (the ClickHouse storage has no server wiring).
- S1's MCP test is asked of the production graph's own model client (the sixth case of `ModelsMountTest`), not
  through a browser's socket: it holds that the three clients tell the one recorder that the mount's loop drains.
  Through the server S1 has the three other pairs.
- S5's "a failed start leaves no row" is a start that PostgreSQL's registry refuses in its first phase (the
  registered embedding space is not the one the profile states); and S5 holds the brief's case of a probe that does
  not answer in time (the probe's table held exclusively: the minute has `recorder/minute` and no `index/` reading,
  the log has the loop's line, the summary keeps the last reading, and the next minute has all four again).
- S7's static part is `StaticHttpTest`'s; its absent mount is a case of `ModelsMountTest` on the production graph
  with the mount overridden.
- **Added after slice 3's commit, with rule 1 in view**: the two reads of an answer that are no reads of the
  readings, the ledger's history and `rebuilding`, end their statement at a deadline too
  (`ModelMeasurements`' fourth parameter `readDeadline`; a process gives `ModelsPlane.ReadDeadline`, 5 s, through
  `ModelsTiming`). `rebuilding` reads tables of the archive, which a start of another process holds against readers
  while it migrates: without the bound a summary waited for the pool's own statement timeout (seen first,
  `E/s4-deadline-failfirst.log`: "ended after 30005400177 nanoseconds" with the tables held; with the bound it fails
  by the store after its deadline and the route answers 503 with `Retry-After`). The case of the deadlines in
  `ModelMeasurementsTest` holds all four units (the probe, a read of the readings, `rebuilding`, the history) with
  the tables held as a start holds them. No unit of the view takes the start lock; what remains is PostgreSQL's
  own: a reader waits for a table that a migration holds, at most its deadline.

**Not established in group 1.**
- Nothing ran on a native executable (group 2's check E); that the shared classes need no entry in Chronicle's
  native metadata is as the plan left it.
- The readings' reads and the probe were run on the fixtures' archives only; the two figures below are the
  coordinator's reading of the team's database, not this unit's.
- A real minute: every case moves a clock of its own. That the production loop writes at a real minute boundary is
  the shared loop's own suite and group 2's real-minute scenario.
- Two serving processes at once (`serve` beside `serve-standby`): S5 runs them one after another, each under its
  own writer; the shared store's contract holds two writers of one minute.
- An earlier release beside the three tables: read, not run.
- `rebuilding`'s statement was not read on the team's database: the coordinator's reading was of the probe's
  statement. It starts from the unfinished jobs of the deployment's profile and ends at the first pending session;
  its cost with many unfinished jobs of which none is pending was reasoned, not measured.
- A summary asked while another process's start migrates: the case holds the tables by `LOCK TABLE`, not by a
  start beside.

## What group 2 needs of group 1

- **The route**: the table above. The page asks `GET /api/models/v1` with the session's cookie and no
  `Authorization`; only 404 without a body's `Failure` means "no view" (an absent mount); a 404 with `not-found` is
  a path the plane does not have.
- **The answer's members that Chronicle fills** (`ModelsPlane`'s Scaladoc states every member): `embedding.manifest`,
  `source` and `identity` from the process's embedding identity (`declared`, or `verified`, `unverified`,
  `changed` of a reported one); `embedding.rebuilding`, present and true exactly while a session of the archive is
  pending under the answering process's profile (`IndexProfiles.rebuilding`), read at each summary; `adopted` and
  `earlier` from `ch_embedding_manifests`; `earlier[].embedded` and `.at` from `ch_model_adoptions` (the last
  reading written under that adoption; absent for an adoption that no process of this release wrote under);
  `annotation` (`model`, `revision`, `policy`: the configuration's `annotation.model`, `annotation.revision` and the
  request policy's `identity`), always present; `index`, null until the answering process has written its first
  minute under its adoption, and after a start that adopted. `history`: the four pairs `embedding/documents`,
  `embedding/queries`, `annotation/annotation`, `annotation/mcp-test`; `inFlightMax` of a pair is at most its slots
  (`indexing.embeddingRequests`, and `indexing.annotationSessions` for the two annotation purposes together, which
  share one gate); Chronicle's queue has no bound, so `model-busy` never occurs.
- **The probe's function, and where its unit is decided**: `IndexProfiles.archive` and `IndexProfiles.Archive.index`
  (`S/IndexProfiles.scala:104-147`); its cases are `ModelMeasurementsTest`'s first two. The unit is pieces of
  published sessions (the owner's Q487): `sources` the pieces of the three classes, `embedded` those published under
  the process's embedding space, `pending` those to be embedded again whose job is queued or running, `failed` the
  class *waiting* (Q2 (a): a session that waits without a failed job among them). A session that was never published
  is in no number.
- **`rebuilding` and the operations text** (Q3): the notice goes when no session is pending, which can be before
  the operator's read of "How far the change is" shows the end, and it returns when an owner retries a failed job
  (`ModelMeasurementsTest`, "the failed job retried").
- **Tokens** (Q5 (a)): the tokens of an answer that Chronicle refused are in no sum; the call is under
  `failed`/`model-output`. A response beyond its byte bound and an answer that is no JSON are `model-output` here.
- **The two figures of the reading** (the coordinator's, on the team's database, 2026-12-06 10:35 UTC;
  `/home/pavel/work/flakes/ponygirls/.local/embedding-models-20261205/evidence/production-readings/`, `sql/57…`,
  `58…`, `58a…`, `58b…` and `out/` of the same names; 13,299 published sessions, 5,220,730 recorded pieces, 3,349
  published generations without a recorded count): the probe's statement took **19.3 s the first time, eleven
  minutes after PostgreSQL had started** (12,628 pages read from disk in 18.6 s, all in the count of the generations
  without a recorded one), and **0.32 s the second time** (under a space that no profile has, every session asking
  `ch_jobs`). With the probe's deadline of 5 s: after a restart of PostgreSQL the probe runs out for some minutes
  (the log has `model readings: index probe late` or `model readings: index probe failed code=…` each minute, the
  view no index reading for those minutes: a gap, never a zero), and afterwards costs about a third of a second a
  minute. The texts state the figures as read on that database on that day and promise nothing of another.
- **The log's lines** (fixed texts, for the operations text): the loop's, from the shared writer, each
  `model readings: …` (`index probe late`; `index probe failed code=<code>`; `write failed code=<code> waiting=<n>`;
  `minute dropped waiting=10 dropped=<n>`; `settle failed code=<code>`; `expiry failed code=<code>`) and
  `model recorder: faults=<n>`, as warnings; the plane's `models plane: a stored row failed its read` and
  `models plane: an answer failed`, as errors; `chronicle models view absent: <reason>`; and of a process that would
  serve without its start, the failure line `chronicle failure stage=models code=internal …`.
- **The tables**: `ch_model_minutes` (kept 2 days), `ch_model_hours` (30 days), `ch_model_adoptions` (kept), all
  under the namespace `chronicle`; `chronicle/models` (the model manifests' directory) gains nothing.

## The two whole lanes

On the coordinator's word (15:06 UTC), once each, one after the other, on the head `161e7710c` (the tree clean),
inside `nix develop .#chronicle`; the 1-minute load was 23 and 32 at their starts, and no other checkout's whole
Chronicle lane ran beside them (another session's ClickHouse lane was waited for, nine and a half minutes, and had
ended by itself).

| Lane | Result | Suites | Cases | Failed, ignored | Time | From, to (UTC) | Log |
|---|---|---:|---:|---|---:|---|---|
| `chronicle/scripts/test.sh backend` (16 groups, one PostgreSQL cluster each) | PASS | 262 | 2,925 | 0, 0 | 455 s | 15:13:39, 15:21:14 | `E/lane-backend.log`, `E/lane-backend.out` |
| `chronicle/scripts/test.sh clickhouse` | PASS | 34 | 248 | 0, 0 | 861 s | 15:21:35, 15:35:56 | `E/lane-clickhouse.log`, `E/lane-clickhouse.out` |

No case failed, by a time bound or otherwise, so nothing was run alone. Every cluster of the unit's single-suite
runs was stopped and removed by its runner; the first run of the day, which a tool's end had killed, left one
cluster, which was stopped by its pid file and removed (11:35 UTC).

## The commits of group 1

`0180e0218` slice 1; `4565d8bf4` slice 2; `6ab2408a7` slice 3; `0203a8e86` slice 4 (work in progress),
`b57d6e799` its build log, `161e7710c` the read deadline of the ledger's history and of `rebuilding`; then this log's
last sections. Nothing was pushed; `main` was not merged again.

# Unit V3, group 2: the page, the native check and the texts: build log

Of 2026-12-06, on `agent/em-v3-g2` from `da99d6cab` (group 1's head). The brief is `campaign/unit-V3-group2.md`
(the owner's decisions, the rulings and the seven rules of a mounting); the plan is `v3-chronicle-mounting-plan.md`
(slices 5 to 7 of its section 10). `W/` is `chronicle/web/`, `MW/` `shared/models-web/`, `S/` and `T/` as above. Logs
of runs are under `/home/pavel/work/flakes/ponygirls/.local/embedding-models-20261205/evidence/V3/group2/` (`E2/`
below).

## Before slice 5: the shared module's word and sentence for Chronicle (Q487, ruling Q4 (b))

Made first, and not with slice 7's texts as the brief's table has it, because the cases of slice 5 assert the
index's line and the notice of a change as the page shows them.

**Built.**
- `MW/models-client.js`, `APP_TEXT.chronicle`: `unit: 'pieces', one: 'piece'` (the owner's Q487), and `change`, the
  sentence under the notice of a model change, written from the code: "Semantic and hybrid search are refused while
  a session that you can read is waiting to be embedded again; word search is not affected. A session counted as
  failed holds no search back: it is in no semantic or hybrid answer, and word search finds it, until it is embedded
  again." Read from: `S/IndexProfiles.scala:156-171` (`semantic`: the reader's own target, the registered space,
  then `Check(shown.progress.pending==0,"embedding-change",…)` of `visible` for that reader, lines 86-103: *pending*
  is published under another space, the owner on the deployment's profile, the head's job Queued or Running; the
  view's "waiting"); `S/Search.scala:607-608` and `S/ArchiveIndex.scala:514-518` (the two callers: a `Search` of
  another mode than Lexical, an archive search with a text operand in such a mode); `S/Search.scala:84-86` (no reader
  is refused for a *waiting* session, the view's "failed": it has no piece in the configured space, so it is in no
  window, and the lexical mode finds it) with `:488` and `:522` (the test of the profile's space, on hybrid's leg of
  words and on the vector's leg alike); `S/Application.scala:154-155` (the refusal's own text ends "word search is not
  affected"). The comment above `APP_TEXT` says the same in three lines.
- `MW/dev/mock/export.mjs`: two differences on purpose, `pieces` (the texts and labels of Chronicle's pages) and
  `change-sentence`, after the nine there were, so that the scale's rule still finds a chart by the mockups' own
  text; the page's dashboard is among what a difference is worked out from. The three expected files of Chronicle's
  pages were written again by the generator (`export.mjs` with the mockups' `build.py`, in the pinned Chromium).
  Before the change a run of the generator wrote the committed bytes of all fourteen files (`git status` clean);
  after it, the three files differ in 22 items and their lists of differences, and in nothing else (their distances
  and every other item are byte for byte as they were; checked item by item).
- `MW/README.md`: what Chronicle's word counts and that two sentences are Chronicle's alone; the list of the
  differences on purpose has the two (51 items in all, where it had 29).

**Failed first** (`E2/word-failfirst.log`: the assertions changed, the module as it was): 5 of 59 failed, each on
the word (`' passages embedded with this model'` for `' pieces embedded with this model'`, the notice's title, the
rate of one, the column's name `'Passages'`, the chart's unit and legend). `E2/sentence-failfirst.log` (the word
changed, the sentence as it was): 1 of 59 failed, on the sentence alone.

**Runs.** `node --test MW/tests/models-client.test.mjs MW/tests/census.test.mjs`: 59 tests, 0 failed
(`E2/word-pass.log`). The module's browser test (`MW/tests/browser.mjs`) was not run here: it is the coordinator's
to allow, and runs with the suites at the end of slice 5.

**Changed assertions**, every one for Q487 (the word) but the two marked Q4 (b) (the sentence):
- `MW/tests/models-client.test.mjs`, twelve: lines 189 and 190 (the index's line and the bar's label), 221 (the
  notice's title), 224, 225 and 226 (the progress, the rate, the bar's label), 227 (the sentence, Q4 (b)), 243 and
  245 (a rate of one, a rate over twenty minutes), 247 (a finished change), 276 (the column's name), 605 (the chart's
  unit and legend). The comment at 241 follows the word.
- `MW/tests/browser.mjs`, five: lines 267 (the notice's title), 269 and 270 (the progress and the rate), 272 (the
  sentence, Q4 (b)), 852 (the bar's label).
- `MW/dev/mock/chronicle-models.expected.json` 6 items, `chronicle-models-annotation.expected.json` 6,
  `chronicle-models-change.expected.json` 9 and, for the sentence, 1 (Q4 (b)).

**Not changed, on purpose.** `MW/dev/mock/answers.mjs:169` quotes the mockups' page in a comment, and
`export.mjs:106` names the mockups' charts by their own text: both are the mockups' words.

## Slice 5: the page (W1 to W13), with B1 to B3

**Built** (work in progress at this commit: the cases of the slice and the web's unit tests pass; the existing
scenario scripts, the whole browser suite and the Nix checks are still to run).
- W1 `W/index.html`: the view's module after the account module's, its style sheet after the account's.
- W2 `W/vite.config.ts`: the three files of `MW/` among the shared assets (served by the development server, emitted
  by the build), and the plugin loads `MW/models-client.js` under the name `models-web/models-client.js`, from
  `MODELS_WEB_ROOT` or the checkout; `W/src/models-web.d.ts` declares the one constant the dashboard takes of it.
- W3 `nix/pkg/chronicle/web.nix`, W4 `nix/tests/chronicle-browser.nix`: `MODELS_WEB_ROOT`, the three files; the
  browser check's also holds the data of two mockup pages, which the cases answer the plane with.
- W9 `W/src/models-view.ts` (new, no DOM): `askModelsView(page, deadlineMs)`, the page's one question. False, "no
  view", for a 404 without a `Failure` body alone; true for every other outcome, a 404 with a `Failure`, a failed
  request, a body that cannot be read and a question that nothing ended within the deadline among them, which the
  question then ends itself. `W/src/App.tsx`: `useModelsView(userId)` asks once for a signed-in user with
  `MODELS_REQUEST_TIMEOUT_MS` of the module (imported, rule 2) and answers true until the server has said "no
  view"; `Activity` gets it.
- W5 `W/src/activity/Activity.tsx`: the tab reads "Models"; the section is, with the view,
  `section.page.page-narrow[aria-label="Models"][data-view="activity-models"]` with one `div.stack-lg` that holds
  `div[data-models-outlet="embedded"].stack-lg` and the live table's blocks; without it, today's section
  (`aria-label="Model usage"`, `data-view="activity-usage"`). Each form has a key, so that React never makes
  another element of the outlet's node, into which the module puts children that React does not know.
- W6 `W/src/ModelUsage.tsx`: `ModelUsageView` takes its place, `page` (its title "Model usage", as today) or
  `under-models` (the heading row `div.page-head.models-now-head` with `h2.section-title` "Right now", the same
  sub-line and button), and gives the blocks of a stack, which the caller makes.
- W7 `W/src/router.ts`: the section `models` in the place of `usage`; `parseFragment` reads
  `#/activity/usage[?…]` as `moved`, and the router rewrites such an address where it stands and goes on with the
  arrival as it came (`rewrite`, taken out of `navigate`), so that a link to the earlier address arrives at the top
  as a link to the section does.
- W8 `W/src/activity/Overview.tsx:63`: the card's "Details" leads to the section's address (the card keeps its
  heading "Model usage": it is the live table's summary).
- W10 `W/src/activity.css`: `.models-now-head{margin-bottom:0}`, the mockups' rule.
- W11 the three fixture pages that render the application (`harness.html`, `goal50.html`, `live-archive.html`) load
  the view's module and style sheet as `index.html` does.
- W12 `W/tests-browser/fixture.mjs`: the plane `/api/models/v1` of the scripted server, by default a server without
  the view (404 "Not found", as the server answers a path it does not have), with `models` the two answers of a
  server with it, and `modelsQuestion` to hold the page's question or to leave it unanswered;
  `activity-models.mjs` (new, six cases) in `run-all.mjs` and in `test:activity`; `W/ui-capture/scenes-activity.mjs`:
  the tab's name, and the captures of the section with the view.
- W13 `W/README.md`: the section and its contract in the four places.

**Failed first.** The unit tests, with the question as Haystack asks its own (any 404 is "no view", no deadline) and
the router as it was (`E2/s5-unit-failfirst.log`): 5 of 8 failed: `'usage'` where `'models'` is expected in the
sections; `#/activity/usage` read as `invalid`; "404 with a Failure" taken for "no view"; "at the deadline the page
ends the request"; a 404 whose body does not end answered `false` at once where the question is still to be under
way. The browser cases, with the fixture, the pages and the script in place and nothing of the dashboard changed
(`E2/s5-browser-failfirst.log`, each case alone): the tabs `['Overview','Collectors','Jobs','Model usage',
'Maintenance']`; no outlet at `#/activity/usage`; no Activity at `#/activity/models` (the router took it for an
unknown fragment); "the page did not ask whether the server has the Models view" (twice: the server without the
view, the server that never answers); "models.js is in the built dashboard".

**Runs.** `npm run typecheck && npm test` in `W/`: 194 tests, 0 failed (`E2/s5-unit-pass.log`; 186 before the
slice). `tests-browser/activity-models.mjs` alone: 6 cases, 0 failed, 14 s (`E2/s5-models-run2.log`, load 48 at its
start; `s5-models-run1.log` is the run before the second case was sharpened, below). `tests-browser/activity.mjs`
alone, the existing script whose assertions changed: 25 cases, 0 failed, 73 s (`E2/s5-activity-run1.log`, load 41).
One run was started against the rule of the load: `tsc --noEmit` at a 1-minute load of 69.4 (16:11 UTC); every run
since goes through `E2/gated.sh` or `E2/one-scenario.sh`, which start nothing at 60 or more.

**The cases against changed code** (`E2/s5-mutations.log`; each change made, one case run, the change taken back):
- the page gives its question the module's deadline less a second: the case of the server that never answers
  fails, "a millisecond before the deadline the page has not ended its question" (`['net::ERR_ABORTED']`);
- the earlier address replaced as an unknown fragment is (`navigate(route,'replace')`), not rewritten where it
  stands: the second case **passed** as first written (it scrolled the list it came from and expected the top, which
  the shorter page gives either way). It was sharpened: the reader leaves the section 400 px down, and a link to the
  earlier address arrives there, as a link to the section's own address does (the router gives a new entry the
  place its route had). Against the same change the sharpened case fails (the place is not reached);
- the built page holds an inline script: the last case fails, "the policy refused nothing of the page"
  (`['script-src-elem: inline']`);
- the two forms of the section without their keys: the case of a server without the view **passes**. React
  replaces the outlet's node today because a component, not an element, stands where the outlet stood; the keys
  guard a later form of the section and are held by no case of their own. The case holds the result either way:
  were the node made another element, the module's leaving would empty it, and the case's headings of today's
  section would be missing.

**Asked once, also across a reconnection** (found while the native check was designed: the shared scenario ends by
moving the page's clock two hours, which this dashboard's connection takes for a stalled timer and answers with a new
socket). After a reconnection the page reads again who is signed in, and for that moment knows no user; the hook as
first written asked again when the user was known again, so a page asked once a connection, not once a user. The
seventh case of `activity-models.mjs` (`E2/s5-once-failfirst.log`: four requests for the summary where three are
expected, "the view read again; the page did not ask again") holds that the answer stands for as long as the page
shows that user; `useModelsView` keeps it and asks again only a question that was cut short. Then
`activity-models.mjs` alone: 7 cases, 0 failed (`E2/s5-models-run3.log`).

**A hold and a change in one answer** (the coordinator's narrowed ruling Q3 of 17:15 UTC: the plane reads the
identity's state and asks `rebuilding` after it, so a summary made while a hold begins or ends can carry both). The
eighth case of `activity-models.mjs` answers the mockup page of a change with `identity` `changed` (the service
reporting an earlier model of that page). What the page shows then, read from `MW/models-client.js`
(`describeSummary`, `:565`: the hold's alert for `changed`; `indexPart`, `:516-519`: the change's notice for
`rebuilding`, and the index's phrase for `changed`) and seen in the case: above the parts the alert "The embedding
service reports another model than this index was built with" with its two rows and two paragraphs ("… A restart
takes the reported model into use and embeds all 5,812,443 pieces again. …"); the card of the model the index was
built with, under the chip "Service reports another model"; in the part Index the notice "The embedding model
changed: every piece is being embedded again" with its progress and Chronicle's sentence; and the index's line
"1,801,857 pieces embedded with the model the index was built with", "4,010,583 waiting", "3 failed", "of 5,812,443
pieces". No error of the page. The case passed when it was written: it holds what the shared module does in this
page, and no line of the dashboard was written for it. `activity-models.mjs` alone: 8 cases, 0 failed
(`E2/s5-models-run4.log`).

**Screenshots** for the coordinator, by `W/ui-capture/capture.mjs <dir> '^activity-models'` (four scenarios, the
scripted server answering the plane from the mockup pages' data), in
`/home/pavel/work/flakes/ponygirls/.local/embedding-models-20261205/evidence/V3/group2/shots/` with the run's
`index.md`: `chronicle-models-1440.png` and `chronicle-models-390.png` (the section with recorded data, whole
page), `chronicle-models-dark-1440.png`, `chronicle-models-change-1440.png` (the notice with its progress),
`chronicle-models-none-1440.png` (a server without the view: today's section), `chronicle-models-tabs-1440.png`
(the tab bar). The run's audit of the page found no text below 11 px, no contrast failure and no small target at
the three sizes, and the document as wide as the window (1440 and 390).

**Differs from the brief.** Rule 3's first clause, "the dashboard's router leaves a fragment that begins `#models`
alone", does not apply to an embedded outlet (the coordinator's ruling (b) of 2026-12-06 on this group's question): the
module's README has
it for a routed outlet ("A host's router must ignore fragments that start with `#models`, as it ignores
`#account`", under "Routed outlet"), and of the embedded one it says "It owns no fragment, hides nothing and
dispatches no event". `#models` stays an unknown fragment of this dashboard, which the router rewrites to the
default route; the second case of `activity-models.mjs` and a unit test hold it.

## Slice 6: the native check E (W14)

**Built** (the script runs against the server on the JVM; **the native check itself has not been built**: its build
is the coordinator's to allow).
- `chronicle/scripts/models-e2e.mjs` (new): the selected executable in `serve` mode on the owned database of
  `with-service-postgres`, the built dashboard, one configured user, a declared embedding identity whose endpoint is
  a loopback stub of the script (one fixed vector for every text, the prompt tokens of its words), no annotation
  request (nothing is ingested). Three checks: the route's answers; the shared `modelsViewFlow` in the section; the
  real minute.
- `nix/tests/chronicle-models-e2e.nix` (new, after `chronicle-account-e2e.nix`): the packaged native server and
  dashboard, the script, the shared scenario and the dashboard's lock; one JUnit case; the runner's bound of 300 s
  around the script's own bounds.
- `flake.nix`: the check, and its place among the members of `verify chronicle` (19 where there were 18;
  `nix-store --query --references` of the aggregate's derivation lists it).

**The three checks.**
1. The route (rule 4, on the executable): a signed-in browser session (the cookie the page signed in with) is
   answered the summary (version 1, `source` and `identity` `declared`, the stub's manifest, `adopted` of that id,
   no `earlier`, no `rebuilding`, the annotation model's three texts) and the four histories (60, 288, 168 and 180
   points), each with one `Cache-Control: no-store` and no `Set-Cookie`. Refused, each with the server's `Failure`:
   no cookie and a forged cookie 401 `unauthorized`; a token issued to the same user (through the account API),
   without a cookie, beside the session cookie and on a history, 403 `forbidden`; the token with a query, and the
   session with a query, 400 `invalid` (the account boundary asks for the query first, the coordinator's note);
   the session on a path the plane does not have, 404 `not-found` with a `Failure` (which the page does not take
   for a server without the view). The token is then shown to be a working credential: `ping` of `/mcp` is 200.
2. `modelsViewFlow` (`MW/tests/e2e/view.mjs`), mode `embedded`, on a page whose clock was installed before the
   dashboard loaded: opened by the tab, the declared model's title, the range of seven days, left by the tab
   Overview, the clock moved two hours, no request of the plane after it was left. This is the step that found the
   page asking again after a reconnection (slice 5).
3. The real minute (rule 5), under its one bound of 90 s (`RECORDED_POINT_MS`), after Haystack's scenario: a baseline
   reading of the section at the hour (the recorded points with their calls, the tile, the index line); one search by
   meaning through the page, which the stub is seen to answer (`["query: harbour"]`); then a reading every two
   seconds until one lists a recorded point with a call that the baseline did not list beside the index line of an
   empty archive (`0 pieces embedded with this model`, `0 waiting`, `0 failed`, `of 0 pieces`). The bound's terms
   come to 82.5 s (a reading 2.5 s, the search 5 s, the minute, the probe's 5 s, the write 3 s, the readings that show
   it 7 s). The check prints what it measured, and after the checks the script prints what the server said.

**Runs, against the server on the JVM** (the assembly jar of `chronicle/README.md`, built in the worktree by one
`sbt assembly`, 9 s, every compile step from sbt's cache; the dashboard built in the worktree; the owned PostgreSQL
of `with-service-postgres`; `E2/e2e-jvm.sh`). They are the script's inner loop, not the check's evidence:
- `E2/s6-jvm-run1.log` (17:02 UTC, load 55): 3 checks passed at the first run, 26 s.
- `E2/s6-jvm-run2.log` (17:03, load 51): 3 passed, 73 s; measured: the baseline read 0.5 s, the search 0.9 s, 25
  readings (the longest 0.5 s), the search 56.8 s before a boundary, the new point listed 1.7 s after it.
- `E2/s6-jvm-run3.log` (17:08, load 41; the script as committed): 3 passed, 67 s; the search 0.4 s, 23 readings, the
  point listed 2.2 s after the boundary.

**The real minute against a changed script** (`E2/s6-jvm-mutant-recorded-before.log`; a copy of the script, removed
after the run): a search made and written by the loop **before** the baseline reading, and no search of the check's
own. The check does not pass on it. It ends at its bound: "the last reading that ended lists no recorded point with
a call that the baseline read did not list: the loop's write had not shown at that reading … At the baseline read:
Calls 1, the recorded points [["Dec 6 17:05",1]] … At the last reading that ended: Calls 1, the recorded points
[["Dec 6 17:07",0],["Dec 6 17:06",0],["Dec 6 17:05",1]]". (The changed copy waited 66 s before its baseline, so its
bound was set 70 s later; its message still says 90 s.)

**Differs from the plan.** The plan's W14 has "the route's answers (200, 401, 403)": the check also has the 400 of
a query and the plane's own 404, which the page's rule of "no view" rests on. `serve`, not `serve-standby` as the
account check has: the mode a deployment's first process runs; no job exists, so the worker asks no model.

**Not established by these runs.** Everything of the native executable (the check's own build). The index line is
of an archive without a session: that the probe counts pieces of published sessions is the JVM suites'
(`ModelMeasurementsTest`), not this check's.
