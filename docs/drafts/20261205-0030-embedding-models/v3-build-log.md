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
none there either. The hold that refuses a request before its slot is a call (the plan's section 6). What the
indexing job does with an answer after its client returned it is not told to the mark: the handoff's "Which answers
add no tokens", below.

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
- `S/ProblemPassageHttp.scala:59-60`, `S/McpTestModel.scala:175-177` (P3): each opens its call around its request; the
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
  Through the server S1 has the three other pairs. (No longer so: S1 has the fourth since the correction C3, below.)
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
- **A token and a query** (added after the review of group 1): a request with an `Authorization` header and a
  query string is refused 400 `invalid`, before 403: the account boundary asks for the query first
  (`S/Http.scala:41`, then the header at `:45`). The table's row of the query is of any caller, and its row of the
  token of a request without a query. Neither refusal reads anything of the view.
- **What the view's reads wait for** (added after the review of group 1, whose finding 1 changed no code; made
  exact after its last check). Three things, and the first is what they do not wait for.
  - No publication gate: an answer's reads are on the requests' admission, the loop's writes and its probe on the
    background admission, and neither takes the gate, which only `maintenance` and `publication` take
    (`S/Database.scala:23,36,40,43,46`; slice 3, "Rule 1, by the lines").
  - A connection, as every request waits for one, at most the pool's queue timeout
    (`BlockingJdbcDatabase.scala:108`) and before the statement's deadline begins. On a pool without a background
    lane of its own (the two keys omitted and fewer than eight connections, `JdbcConfig.scala:37,46`) requests and
    background are one admission (`BlockingJdbcDatabase.scala:39-42`); at two connections it has one permit
    beside the renewal's (`S/Database.scala:129`), and a publication's staging transaction, which runs on the
    background admission under the publication timeout (`S/Database.scala:46`), can hold it. A read that gets no
    connection in time fails by the store and is answered 503 with `Retry-After`.
  - A start of another process, as every read of the archive's tables waits for it: a start alters tables of the
    archive in its one transaction and holds them against readers until it ends; a search waits for that, and of
    the view `rebuilding` and the probe do, which read such tables. Such a read waits at most its statement's
    deadline of 5 s and is then answered 503 with `Retry-After`; a probe that runs out leaves its minute without
    a reading of the index. And a start waits for a running probe at most the probe's deadline of 5 s (for a
    summary's read of the archive at most that read's 5 s).
- **The answer's members that Chronicle fills** (`ModelsPlane`'s Scaladoc states every member): `embedding.manifest`,
  `source` and `identity` from the process's embedding identity (`declared`, or `verified`, `unverified`,
  `changed` of a reported one); `embedding.rebuilding`, the point after the next; `adopted` and `earlier` from
  `ch_embedding_manifests`; `earlier[].embedded` and `.at` from `ch_model_adoptions` (the last reading written
  under that adoption; absent for an adoption that no process of this release wrote under); `annotation` (`model`,
  `revision`, `policy`: the configuration's `annotation.model`, `annotation.revision` and the request policy's
  `identity`), always present; `index`, the next point. `history`: the four pairs `embedding/documents`,
  `embedding/queries`, `annotation/annotation`, `annotation/mcp-test`; `inFlightMax` of a pair is at most its slots
  (`indexing.embeddingRequests`, and `indexing.annotationSessions` for the two annotation purposes together, which
  share one gate); Chronicle's queue has no bound, so `model-busy` never occurs.
- **`index`** (corrected after the review of group 1; this log said "null until the answering process has written
  its first minute"): the last reading under the adoption the process is bound under (the ledger's adoption: the
  manifest's id and the time it was adopted), where that reading's minute is among the last 60 of the answer's
  time. So it is null only for an adoption with no fresh reading: after a start that adopted, until the process has
  written its first minute, and where the last reading under the adoption is older than that hour. A restart under
  the same adoption, and a second process under it, answer the last reading written under it before a minute of
  their own: the reading is the adoption's, not the process's.
- **`embedding.rebuilding` and a hold** (Q3 as narrowed after the last check). `rebuilding` is decided at each
  summary: present and true while a session of the archive is pending under the answering process's profile
  (`IndexProfiles.rebuilding`) and the process's identity is not held when `rebuilding` is asked
  (`S/ServingModels.scala:64`). The plane reads the identity's state for the answer first and asks `rebuilding`
  after it (`ModelsPlane.scala:166-167`), and `ServingModels.rebuilding` reads the state a second time: a summary
  made while a hold begins or ends can carry `identity.state` `changed` and `rebuilding` true together, for that
  one answer (a hold that ends between the two reads, with sessions pending). No summary before or after has
  both. **The page needs a case with both**: it shows the hold and the notice then.
- **The probe's function, and where its unit is decided**: `IndexProfiles.archive` and `IndexProfiles.Archive.index`
  (`S/IndexProfiles.scala:104-147`); its cases are `ModelMeasurementsTest`'s first two. The unit is pieces of
  published sessions (the owner's Q487): `sources` the pieces of the three classes, `embedded` those published under
  the process's embedding space, `pending` those to be embedded again whose job is queued or running, `failed` the
  class *waiting* (Q2 (a): a session that waits without a failed job among them). A session that was never published
  is in no number.
- **`rebuilding` and the operations text** (Q3): the notice goes when no session is pending, which can be before
  the operator's read of "How far the change is" shows the end, and it returns when an owner retries a failed job
  (`ModelMeasurementsTest`, "the failed job retried").
- **Which answers add no tokens** (Q5 as narrowed after the last check; the texts say it in these terms, and do
  not say that the tokens of a refused answer are in no sum). What a call is counted as follows what the model's
  client made of the answer.
  - **Failed under `model-output`, without tokens**: an answer that the client's decoder refuses, inside its call
    (the embedder's vectors, `S/Models.scala:199-204`; the annotator's decision, `S/ProblemPassageHttp.scala:59-60`
    with `response`, `:25-45`; the MCP test's reply, `S/McpTestModel.scala:175-177`); a response beyond its byte
    bound and an answer that is no JSON, which the request itself refuses (`S/Models.scala:140-141`); and a reply
    of the MCP test's model that the run refuses for a tool call's id of an earlier round
    (`S/McpTestModel.scala:162,177`, `S/McpTestRuns.scala:198`; the correction C5).
  - **Completed, with its tokens**: an annotation answer that the client read and returned, and that the indexing
    job then rejects in its own bookkeeping. With `indexing.annotationContinuations` on, an answer that stops at
    a fragment boundary is one the client accepts (`ProblemPassages.ingressCovered`), and the job does not keep
    it where the request for the rest of the window would exceed the request's bounds (`S/Models.scala:439`) or
    where it is the window's fifth answer that is not final (`:437`; `keep`, `:436-448`). The job records the
    rejection (`rejected`, `:449-454`) and asks the same request again, which is another call; at the window's
    fifth recorded reason, which the fifth answer that is not final always is, it gives the window up instead and
    the attempt fails (`:452`). Such a rejection is in the job's log line `annotation attempt failed` (`:451`),
    with the code `model-output` and its reason, and not among the view's failures. With the setting off the
    client's decoder refuses a boundary stop itself, and the call is a failed one.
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

## Corrections after the review of group 1

Of 2026-12-06, by another author, on `agent/em-v3` from `da99d6cab`: what the review of group 1 found
(`…/evidence/V3/group1/review-1.md`, classified in `classification-review-1.md` beside it), corrected as the brief
`campaign/unit-V3-group1-corrections.md` says: each correction's case first, seen to fail for its own reason, then
the change, then the suites that reach it; one commit a correction. `C/` is
`/home/pavel/work/flakes/ponygirls/.local/embedding-models-20261205/evidence/V3/group1-corrections/`: the logs of the
runs, each of one sbt on a PostgreSQL cluster of its own, made with the runner's marker and removed when the run
ended (`C/one-suite.sh`). No existing assertion was changed or removed by a correction, but where a correction's
paragraph lists one.

### C2 (finding 2, ruling Q3): no notice of a rebuild in a hold (but in a summary made while the hold begins or ends)

**The case**, `T/ModelsMountTest.scala`, "S5 with a reported identity that is held": a session of two pieces is
published under one embedding space; a process without workers starts under another, which its embedding service
reports (it adopts that manifest, and the session is pending under its profile); the service then reports a third
manifest, without a restart. Through the route: before the hold `identity.state` is `verified`, `rebuilding` is
true and the minute's reading has 2 pieces pending; in the hold the state is `changed` with the reported manifest
and `rebuilding` is absent, while the minute that follows still reads 2 pieces pending and none embedded; once the
service reports the bound manifest again, `verified` and `rebuilding` true.

**Failed first** (`C/c2-failfirst.log`, the case alone added to `da99d6cab`): `ModelsMountTest`, 1 failed of 7, at
"the hold, and no notice of a rebuild": obtained `(Some(changed), Some(<the reported id>), Some(true))` where the
third is expected `None`: the hold with the notice.

**The change**, `S/ServingModels.scala:58-64,71`: the binding's `rebuilding` is `ServingModels.rebuilding`, which asks
the identity whether it is held (`EmbeddingIdentity.held`) each time it is asked, answers false in a hold without
asking the store, and otherwise what `ModelMeasurements.rebuilding` answers. `IndexProfiles.rebuilding` and
`ModelMeasurements.rebuilding` are as they were: they say what is pending, and the three statements stay equal
(`ModelMeasurementsTest`).

**A limit, which the last check found blocking and the coordinator settled by narrowing Q3.** The shared plane
reads the identity's state and then `rebuilding`, one after the other (`ModelsPlane.scala:166-167`), and
`rebuilding` reads the state again (`S/ServingModels.scala:64`): a summary made in the moment the state changes
can have the state of the one moment and the notice of the next. Where a hold ends between the two reads and
sessions are pending, that one answer has `identity.state` `changed` and `rebuilding` true together, which no
summary before or after has; where a hold begins between them, it has `verified` and no notice. The case asks
before and after completed changes of state, not during one. Not changed: the shared plane, which would have to
read the state once for both. The page shows the hold and the notice together then, and group 2 holds that by a
case of the page.

**Runs** (`C/c2-pass.log`): `ModelsMountTest` 7 cases, `ModelMeasurementsTest` 6, `EmbeddingHoldTest` 4: 17 cases,
0 failed.

### C5 (finding 5, ruling Q5): a reply of the MCP test's model that the run refuses adds no tokens

**The cases.**
- `T/ModelsMountTest.scala`, "S2 through the server": an MCP test asked through a browser's socket of a server
  without workers (the server's own dispatch: `BrowserRpc`, `McpTestRuns`, the graph's model client and tools).
  The stub's model answers every round with one search under the same tool call id, and a usage of 11 and 7
  tokens: the first reply is taken and its search made, the second uses that id again. The run ends `Failed` with
  the code `model-output`, as it did; a minute later `history/1h` has for `annotation/mcp-test` one completed call,
  `failed` `{"model-output":1}`, 11 and 7 tokens and one call with usage.
- `T/ModelMarksTest.scala`, "what a run of the MCP test refuses of a reply that the model's client accepted" (no
  database: `McpTestRuns` over `OpenAIMcpTestModel` and a recorder): the same run, with the recorder's numbers; and
  a run whose rounds each ask for four searches under ids of their own, which ends `mcp-call-limit` at its
  thirty-second reply: every one of its 32 calls is completed, with its tokens.
- `T/ModelMarksTest.scala`, "a run's check of its caller comes before its refusal of a reply, as it did": the
  caller's authority changes while the model gives its second answer, under the id of the first. The run ends
  `AuthorizationLost` with `authorization-changed` and an erased trace, as it did before the correction, and the
  recorder has one completed call and one failed under `model-output`, with the tokens of the first reply.

**Failed first.** `C/c5-failfirst.log` (the first case alone added to the tree of C2's commit): `ModelsMountTest`,
1 failed of 8, at the history: obtained `(2, {}, 22, 14, 2)` for `(1, {"model-output":1}, 11, 7, 1)`; the run's own
end, `Failed` and `model-output`, had passed. `C/c5-unit-failfirst.log` (the change in place but for the telling of
the refusal, `McpTestModel.scala:177` without its `flatTap`): `ModelMarksTest`, 1 failed of 7:
`"annotation/mcp-test/completed" -> 2`, `input_tokens -> 22`, `output_tokens -> 14` and no `failed/model-output`.
`C/c5-order-failfirst.log` (the third case, with the refusal raised inside the call in the place of being told,
`McpTestModel.scala:177` by hand): `ModelMarksTest`, 1 failed of 8, `the run checks its caller once the model has
answered`: the refusal had reached the run before its check of its caller, and the run had ended `Failed`.

**The change.**
- `S/McpTestModel.scala:160-162`, `McpToolModelCodec.fresh(reply, used)`: the round's check of the ids, as it was
  written in `McpTestRuns` (the same code and detail), now in one place. `:78-82`, the port:
  `McpTestModel.complete` takes a fourth parameter, `used`, the ids of the tool calls of the run's earlier rounds.
  `:165-179`, `OpenAIMcpTestModel.complete`: inside its call, after the decoder, it makes that check and tells its
  failure to the call (`ModelCall.refused`); the reply is returned.
- `S/ModelMarks.scala:15-24` (`ModelCall.refused`), `:86-96`: a call whose request succeeded and which was told a
  refusal ends failed under the refusal's name, at the moment it ended before; a failed call has no tokens.
- `S/McpTestRuns.scala:195,198`: the round hands the model its `callIds` and calls `McpToolModelCodec.fresh` where
  its check stood, after `guard`; the two limits follow it as they did.

**Why the refusal is told to the call and raised by the run, not raised in the call.** Between the reply and the
check of its ids the run checks its caller (`McpTestRuns.scala:196`, `guard`: the authority, the run's state, its
deadline), and a failure there ends a run otherwise than a refused reply does (`AuthorizationLost` or `Expired`,
the trace erased). A refusal raised inside the call would reach the run before that check. So the order of the
run's failures is as it was, the call ends when it ended before (its times are the request's, not the run's
check's), and one function decides both what the call is counted as and what the run raises.

**Which refusals of a reply there are.** For a reply of `OpenAIMcpTestModel`: the decoder's
(`McpToolModelCodec.reply`, inside the call since slice 2) and the round's check of the ids, and no other. The
round's further `model-output` checks (`McpTestRuns.scala:207`, an empty tool reply; `:212`, an unknown tool;
`:214-215`, the arguments) repeat the decoder's with the same definitions (`McpTestModel.scala:154, 144, 149-150`)
and cannot refuse a reply that it returned: they guard the port against another model, which has no marks.
`mcp-call-limit` and `mcp-round-limit` (`McpTestRuns.scala:199-200`) are the run's limits: untouched, and their
call is completed (the second case). A failure of a tool that the run then calls, a search by meaning whose
embedding answer is refused among them, is that call's own.

**What the correction does not reach** (the last check's finding, settled by narrowing Q5): the annotator's path.
An annotation answer that its client read and returned is a completed call with its tokens, whatever the indexing
job does with it afterwards; with `indexing.annotationContinuations` on, the job rejects a boundary stop that it
cannot keep (`S/Models.scala:437,439`) and nothing of that is told to the mark. The handoff's "Which answers add
no tokens" has the two classes with their lines. No case of this log holds the annotator's class: the review
names the one that reaches the rejection (`T/AnnotationContinuationTest.scala:853-876`), which reads no recorder.

**Existing suites.** No assertion was changed or removed. Seven calls of `complete` gained `Set.empty`
(`T/McpTestModelTest.scala` five, `T/ModelMarksTest.scala:48`, `T/ModelsMountTest.scala`'s case of the graph); one of
those lines holds an assertion (`McpTestModelTest.scala:158`), whose expected value is as it was. Fixtures:
`McpTestFixtures.BehavioralModel.complete` takes the parameter and does nothing with it (the run refuses, as
before); `ModelFixtures.unmarked` has the mark `refused`; `ProviderStub.chatReply` (the body of a 200 answer of
`/chat` where a case gives one; unset, the annotation as before); `ModelsMountCases.BrowserSocket` and `mcpTest`.

**Runs** (`C/c5-pass.log`): `ModelsMountTest` 8, `ModelMarksTest` 7, `McpTestModelTest` 9, `McpTestRunsTest` 23,
`McpTestLimitsTest` 11, `BrowserWebSocketTest` 22, `LiveMcpGraphTest` 2, `McpSearchGuidanceTest` 10, `ModelHttpTest`
6, `InProcessModelAccountingTest` 8, `LoopbackModelAccountingTest` 6: 112 cases, 0 failed. With the third case,
added last (`C/c5-order.log`): `ModelMarksTest` 8, `McpTestRunsTest` 23, `McpTestLimitsTest` 11: 42 cases, 0 failed.

### C3 (finding 3): S1 holds all four pairs

**The case**, `T/ModelsMountTest.scala`, S1: after the ingest that the worker annotates and embeds and the search by
meaning, an MCP test is asked through a browser's socket of the same server (`ModelsMountCases.mcpTest`: `Hello`,
the tools, `StartMcpTest`, and `ReadMcpTest` until the run is over; the stub answers a request with tools as the
MCP test's model, in words, with the usage of every answer) and ends `Complete`. After the moved minute `history/1h`
has, beside the three pairs, `annotation/mcp-test`: one completed call, no failure, 11 and 7 tokens, one call with
usage, one observed total. The case's title says four pairs; its assertions of the three pairs, of the index and of
the summary are as they were.

**Failed first**, twice, each a line of the production tree changed by hand and restored.
`C/c3-failfirst.log`, the model's client opening its call under the annotator's purpose
(`McpTestModel.scala:175`, `AnnotationPurpose.Annotation`): S1 failed
`no calls of annotation/mcp-test in {"version":1,"range":"1h",…}` after its assertions of the three pairs had
passed (the call counted among the annotator's satisfies them); the case of the graph failed too, and C5's.
`C/c3-failfirst-dispatch.log`, the review's own example, a run that takes a made-up reply and never asks its
model (`McpTestRuns.scala:195`): S1 failed with the same line, and the case of the graph, which asks the model's
client itself, passed. Before the correction S1 passed under both.

**The change**: the case alone. The case of the graph stays as it was.

**Runs** (`C/c3-pass.log`): `ModelsMountTest` 8; and, for the stub's new member, the suites whose model is the
stub: `ProviderHoldDummyTest` 52, `ProviderHoldPostgresTest` 57, `ProviderCoolDownDummyTest` 9,
`ProviderCoolDownPostgresTest` 9, `EmbeddingIdentityStartTest` 15, `EmbeddingHoldTest` 4,
`EmbeddingGuardRequestTest` 5: 159 cases, 0 failed.

### C6 (finding 6): S3 holds "nothing is read before the first check"

**The case**, `T/ModelsMountTest.scala`, S3, its block of refused requests with the readings' three tables and the
ledger's held against every reader (`:245-267`). Each of the thirteen requests (no cookie, a forged cookie, a token,
a token beside a cookie, on three paths; another origin) is now asked through `unread`, which makes two
observations of the store's side while the request is answered, neither a bound of time:
- no statement waits for a lock of one of the four held tables (`ModelsMountCases.waiters`, of `pg_locks`, read
  again and again until the answer is there): a read of a held table waits for it until its statement's time has
  run out, the view's 5 s, so a request that reads has a waiting statement for as long;
- the view's clock was not read (`ModelsMountCases.Minutes.readings`, a count): the plane reads its clock once for
  each answer that it begins, before it reads anything of the store (`ModelsPlane.scala:148`), and the loop reads
  it only while it makes a pass, so the case first waits until the loop waits for its boundary (`minutes.idle()`).

**Failed first**, with `auth.browser(cookie(request));` taken out of the plane's first check by hand
(`S/Http.scala:188`) and restored afterwards. `C/c6-failfirst.log`: S3 failed at its first refused request (no
cookie, the summary): `a statement waits for a held table while a refused request is answered`, obtained 1 for
0. `C/c6-failfirst-clock.log`, the same line out and the first observation taken out of the case by hand, so that
the second is seen alone: `the view began an answer to a refused request`, obtained 8 readings for 7. And the
review's finding itself, run: `C/c6-before.log`, the same line out and S3 as it was before this correction (the
case's file of C3's commit): `ModelsMountTest` 8 of 8 passed, in 42 s where it takes 23 s (the refused requests
waited for their reads' deadlines, and the second check answered them).

**The change**: the case alone, and its fixture (`Minutes` counts its clock's readings). The five lines of the
refused requests ask through `unread`; what each asserts of its answer (status, code, no `Set-Cookie`, one
`Cache-Control: no-store`) is as it was.

**Runs** (`C/c6-pass.log`): `ModelsMountTest` 8 cases, 0 failed. The first observation was written at first on
every lock wait of the database (`pg_stat_activity`), and was narrowed to the held tables before the whole lane,
so that no other wait of a database can fail the case; `c6-failfirst-first.log` and `c6-pass-first.log` are the
runs of the first form (the same failure, 1 for 0, and 8 of 8), `c6-failfirst-clock.log` was run with it.

### C4 (finding 4): the cancellation case waits for the mark it needs

**The case**, `T/ModelMarksTest.scala`, "a call whose caller cancels it is a cancelled call…" (`:170-204`): the marks
the embedder is given are the recorder's, of which a query's `queued` also completes a signal of the case; the
case cancels the query when that signal has come, and sleeps for nothing (the file has no wait left, and no
import of durations). Its assertions are as they were.

**Failed first** (`C/c4-failfirst.log`): the case as it was, with its 200 ms, and the query's fiber delayed by
500 ms before its marks are opened (one line by hand, a delay such as a scheduler can impose): 1 failed of 7, the
recorder held no `embedding/queries/cancelled` and no `ended_max` of the query: the cancellation had come before
the call had a mark. With the same delay the corrected case passes (`C/c4-delayed-pass.log`, 7 of 7). The other
schedule the review names, a cancellation at once, was tried too (the case as it was without its sleep,
`C/c4-nosleep.log`): it passed that once, so it shows nothing either way.

**Runs** (`C/c4-pass.log`, the case as committed): `ModelMarksTest` 7 cases, 0 failed.

### C1 (finding 1): no code; the texts

The classification narrows rule 1's words and changes no code. The section "What group 2 needs of group 1" above
has, for group 2's texts: "What the view's reads wait for" (no publication gate; a connection as every request
waits for one, which on a pool of two connections a publication can hold; a start of another process as every
read of the archive's tables waits for it; a start waits for a running probe at most the probe's 5 s); "`index`",
which is the last reading under the adoption and so null only for an adoption with no fresh reading (the sentence
of this log that said otherwise is replaced there); and "A token and a query", refused 400 before 403. The same
section's points "`embedding.rebuilding` and a hold" and "Which answers add no tokens" say what C2 and C5 changed,
and what they did not.

### What group 2 must take

**Signatures that changed** (all in `S/`; nothing of `shared/`, no migration, no configuration):
- `McpTestModel.complete(owner, request, tools, used)`: a fourth parameter, the ids of the tool calls of the run's
  earlier rounds. `McpTestRuns` gives its own; any other caller of a model's client gives the ids it has, or
  `Set.empty`. `McpToolModelCodec.fresh(reply, used)` is new.
- `ModelCall` has a fifth mark, `refused(refusal)`: an implementation of the trait outside `ModelMarks` needs it
  (the test tree's `ModelFixtures.unmarked` has it).
- In the test tree: `ProviderStub.chatReply`; `ModelsMountCases.BrowserSocket`, `ModelsMountCases.mcpTest` and
  `Minutes.readings`.

**Behaviour that changed**, both in the answers of `/api/models/v1`:
- `embedding.rebuilding` is absent while the process's identity is held when `rebuilding` is asked. A summary
  made while a hold begins or ends can carry the hold (`identity.state` `changed`) and the notice together, for
  that one answer (C2's limit; Q3 as narrowed). **The page needs a case with both.**
- In `history`, a reply of the MCP test's model that the run refuses for a tool call's id of an earlier round is
  a call under `failed`/`model-output`, without tokens; it was a completed call with its tokens. That does not
  make "the tokens of a refused answer are in no sum" true: an annotation answer that the client read and the
  indexing job then rejects is a completed call with its tokens (Q5 as narrowed). The texts name the two classes,
  as "Which answers add no tokens" has them.

**For the texts**: the three points of C1, in "What group 2 needs of group 1".

**Unchanged**: the route's statuses and their table, every other member of the answers, the loop and what it
writes, the store's statements (`IndexProfiles.archive`, `rebuilding`), `ModelMeasurements`, `ModelsTiming`, the
mount, the migration, the log's lines.

### The whole run, and the commits

On the coordinator's word (16:49 UTC, for a start not before 17:00), once, on the head `c954b30a5` (the tree
clean), inside `nix develop .#chronicle`, with no other checkout's whole Chronicle lane running and a 1-minute load
of 33 at its start:

| Lane | Result | Suites | Cases | Failed, ignored | Time | From, to (UTC) | Log |
|---|---|---:|---:|---|---:|---|---|
| `chronicle/scripts/test.sh backend` (16 groups, one PostgreSQL cluster each) | PASS | 262 | 2,929 | 0, 0 | 482 s | 17:00:20, 17:08:22 | `C/lane-backend.log`, `C/lane-backend.out` |

The four cases more than group 1's lane are the corrections' (`ModelsMountTest` 8 for 6, `ModelMarksTest` 8 for 6).
No case failed, by a time bound or otherwise, so nothing was run alone. The ClickHouse lane, a native build, a
browser run, `scripts/verify` and a Nix check were not run. Every cluster of the single-suite runs was stopped and
removed by its runner.

`8678c39e6` C2; `de62b9c00` C5, `c954b30a5` its case of the order; `c5af15489` C3; `b2dc588b0` C6, `f75452774` the
finding's own run, `cd86d5d4b` the observation narrowed to the held tables; `591abacc2` C4; `cdf68c2c6` C1;
`421cead9c`, `8de6736aa` and this section, the log. Nothing was pushed; `main` was not merged.

### The close after the last check (documents and comments only)

The reviewer's last check (`…/evidence/V3/group1/review-check-1.md`, classified in
`classification-review-check-1.md` beside it) closed C3, C4 and C6 and accepted the narrowed rule 1 with one
precision. It left two findings, of C2 and of C5, and the coordinator settled both by narrowing its rulings Q3 and
Q5 (`campaign/unit-V3-group1.md`, its last section), not by code. This commit makes the log and the comments say
what is built and no more; no statement of code and no case changed.

- **`rebuilding` and a hold** (Q3 as narrowed): the handoff's new point "`embedding.rebuilding` and a hold", C2's
  "A limit" and its heading, and "What group 2 must take", which said that the page needs no case of both: it
  needs one. In the source, `IndexProfiles.rebuilding`'s comment (`S/IndexProfiles.scala:145-149`) said that the
  view says so in that state; it says so of a process whose identity is not held. The comment of
  `ServingModels.rebuilding` already had the two reads, and is as it was.
- **Which answers add no tokens** (Q5 as narrowed): the handoff's point of that name in the place of "Tokens",
  C5's heading and its new paragraph "What the correction does not reach", "What group 2 must take", and a
  sentence of slice 2's "What a call is". In the source, the comment of `ModelMarks`
  (`S/ModelMarks.scala:40-47`), which said that the tokens of an answer refused "in the client or after it" are
  in no sum, and a clause at `OpenAIProblemPassageAnnotator` (`S/ProblemPassageHttp.scala:48-51`).
- **What the view's reads wait for** (rule 1, made exact): the handoff's point, with the pool, and C1's summary of
  it. In the source, the comment of `ModelMeasurements` (`S/ModelMeasurements.scala:24-34`), which said that no
  unit of the class waits behind a maintenance pass or a publication: none waits for the publication gate, and
  each waits for a connection.

One thing is written otherwise than the close's brief has it, as the code has it: after a rejection in `keep`
the job asks again unless the rejection is the window's fifth recorded reason, and the fifth answer that is not
final always is that one (`S/Models.scala:437,452`): the window is then given up and the attempt fails.

**Run** (`C/close-compile.out`): `scripts/sbt.sh compile` of the server, the four sources whose comments changed
compiled, no error. Nothing else was run.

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
  again." (**Two clauses of this form were false; the correction R5 replaced it**: "Corrections after the review of
  group 2", below.) Read from: `S/IndexProfiles.scala:156-171` (`semantic`: the reader's own target, the registered space,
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

**Changed assertions of existing scripts**, five, each for the section's name (W5) or its address (W7); no other
existing assertion of the dashboard changed, and none was removed:
- `W/tests-browser/activity.mjs:42` (was `:40`): the tabs with their addresses have `['Models',
  '#/activity/models']` where they had `['Model usage', '#/activity/usage']` (W5, W7).
- `W/tests-browser/activity.mjs:65` (was `:63`): the sections that are opened at each width and held free of
  sideways scrolling are named by their tabs, `'Models'` where it was `'Model usage'` (W5).
- `W/tests-browser/activity.mjs:539` and `:564` (were `:537`, `:562`): the two scenes of the live table open
  `/activity/models` where they opened `/activity/usage` (W7). What they assert of the table is unchanged.
- `W/tests-browser/activity-scenes.mjs:78` (was `:75`), `open(page, name)`: the region waited for is the tab's
  name but for the tab Models on a server without the view, whose region is "Model usage" (`REGION_OF_TAB`; W5).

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

**Two more captures, at the coordinator's word** (18:08 UTC, after the look at the six,
`E2/coordinator-shots.md`): `chronicle-models-hold-change-1440.png` (a hold and a change in one answer: the state of
the eighth case) and `chronicle-models-none-390.png` (a server without the view at 390 px). All eight were captured
again in one run at 18:08 UTC (`E2/s7-capture-2.log`); the six of 16:22 are byte for byte the files of that run
(`cmp`), so the page did not change between the two and they were left as they were; `shots/index.md` names the
eight. Two scenes were added to `W/ui-capture/scenes-activity.mjs` for them, in the scenario
`activity-models-states`.

**Seen at 390 px and not changed: the live table.** Under "Right now" the sub-line beside the button "About usage
measurements" stands in nine lines, and the table's eight number columns are narrower than their content. The
capture measures it in both forms of the section (`liveTableMeasures` of the scenes; the dumps are
`shots/inventory/activity-models-live-table-390.json` and `…-none-live-table-390.json`), and **every number is the
same under the view and without it**: the heading row 366 px wide and not wrapping (`flex-wrap: nowrap`), its text
125 px beside a button of 225 px, the sub-line in 9 lines; the table of fixed layout, 364 px in a card of 364 px,
its first column 95 px and each of the eight number columns 34 px against contents of 53 to 106 px, 29 of its 45
cells with content wider than their box. The section without the view is `main`'s markup (`section.page.page-narrow`
with the stack, `page-head` and `usage-table`; `git diff da99d6cab` of `Activity.tsx` and `ModelUsage.tsx`), so
this is how the table read at that width before the unit: the heading row "Right now" did not make it worse. The
layout was not changed; it is an observation for the owner.

**The capture's count of page errors.** A capture run reports console errors of the page. Two requests answer 404
in these scenes (found by printing the address of each such error once, `E2/s7-capture-diagnostic.log`; the
change of `ui-capture/lib.mjs` for it was taken back): `GET /api/account/v1/profile` in every scene, which the
capture's scripted server does not answer (before this unit too), and the page's one question
`GET /api/models/v1` in every scene whose server has no view, which is the fixture's default: one more console
error a scene than before the unit, in every existing capture scene.

**An existing capture scenario that fails, not of this unit.** `activity-states` ends at its eighth step, after
seven captures: it waits 20 s for the button "Updated jobs · show latest" after changing a job's `lastTimestamp`.
It fails the same way on a copy of the tree at `da99d6cab` (`E2/s7-capture-base-da99d6cab.log`). So the scenario's
last steps do not run, and the step of them that W12 changed (the tab is "Models", the region "Model usage") was
not exercised by a capture; the same two lines run in the scene of a server without the view. The capture is no
member of a check.

**Differs from the brief.** Rule 3's first clause, "the dashboard's router leaves a fragment that begins `#models`
alone", does not apply to an embedded outlet (the coordinator's ruling (b) of 2026-12-06 on this group's question): the
module's README has
it for a routed outlet ("A host's router must ignore fragments that start with `#models`, as it ignores
`#account`", under "Routed outlet"), and of the embedded one it says "It owns no fragment, hides nothing and
dispatches no event". `#models` stays an unknown fragment of this dashboard, which the router rewrites to the
default route; the second case of `activity-models.mjs` and a unit test hold it.

## Slice 6: the native check E (W14)

**Built** (the script was first run against the server on the JVM; the native check was built once, on the
coordinator's word: "The native check" below).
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

**The native check** (`nix build --no-link -L .#checks.x86_64-linux.chronicle-models-e2e`, on the coordinator's
word of 17:57 UTC, once, in a session of its own; `E2/build-chronicle-models-e2e.log`, `E2/builds.log`): on the head
`31a3cf20b` (the merge of group 1's corrections and slice 7's texts as far as they were; the tree clean), started
17:57:45 UTC at a load of 25.8 with no checkout's whole lane running, **exit 0** at 18:01:04. It built the native
server anew (`/nix/store/brcjq7bfv2qlhfz19ld4m84wnh3cg6kl-chronicle-native-development-artifact-0.1.0`) and ran the
script against it in 35 s: 3 checks passed, 0 failed (the gate counts the script as one case). Measured by the
check: the baseline read 0.4 s, its own search 0.2 s, 11 readings after the search (the longest 0.4 s); the search
ended 21.7 s before a minute boundary, and the reading that listed the new point ended 2.6 s after that boundary;
the host's 1-minute load was 75.5 while it ran. Nothing failed by a time bound, so nothing was built a second
time. The native server's start lines are in the log as the script printed them. After that head the tree changed
in the texts, in `W/README.md` and in `W/ui-capture/scenes-activity.mjs`, which are inputs of the dashboard's
package and so of this check's derivation; no source of the server, of the page or of the script changed.

**Not established.** The JVM runs after the merge of `f308fe531` were not repeated: the native check ran on the
merged server. The index line is of an archive without a session: that the probe counts pieces of published
sessions is the JVM suites' (`ModelMeasurementsTest`), not this check's. The check asks one process; two serving
processes at once are the shared store's contract and no run of this unit.

## The merge of group 1's corrections, and the three sandboxed builds

**The merge.** On the coordinator's word of 17:27 UTC, `agent/em-v3` at `f308fe531` (group 1 closed there) was
merged into this branch: `fb6bad1e7`, no conflict left by hand (this log merged by itself, group 1's sections
first). It brings the corrections C1 to C6 and the close after the last check, in main code
`S/McpTestModel.scala`, `S/McpTestRuns.scala`, `S/ModelMarks.scala`, `S/ServingModels.scala` and four comments.
Nothing of `W/`, of `MW/`, of the scripts or of `nix/` is touched by it. What it asks of this group: the page's case
of a hold and a change in one answer (made before the merge, `aa2b773a0`); the texts of slice 7 in the handoff's
terms; and the native check, whose script asks the server from outside and was not changed.

**The three builds**, on the coordinator's word of 17:44 UTC, on the head `fb6bad1e7` (the tree clean), one after
the other, each once; before each no checkout's whole Chronicle lane ran and the 1-minute load was below 60
(`E2/three-builds.sh`, `E2/builds.log`):

| Check | Result | What ran | From, to (UTC) | Load at start | Log |
|---|---|---|---|---:|---|
| `chronicle-browser` | exit 0 | 17 of 17 scripts, 0 failed (the gate counts a script as a case); `activity-models.mjs` 8 cases in 10.8 s | 17:51:38, 17:53:40 | 42.9 | `E2/build-chronicle-browser.log` |
| `models-web-browser` | exit 0 | 99 browser cases, 0 failed; the gate's count 60 cases | 17:53:41, 17:54:57 | 51.4 | `E2/build-models-web-browser.log` |
| `chronicle-web` | exit 0 | typecheck, the dashboard's build, 194 tests, 0 failed | 17:54:57, 17:55:04 | 40.5 | `E2/build-chronicle-web.log` |

Nothing failed, by a time bound or otherwise, and nothing was run alone. **A start that was cut**: the script was
first started at 17:44:57 inside a tool call, and the end of that call killed its process group about 20 s later,
when 7 cases of the first script had passed (`E2/build-chronicle-browser-cut-1745.log`; no result). The three then
ran from 17:51:38 in a session of their own. The other browser scripts of the dashboard, which slice 5 had not run
alone, ran in this build.

## Slice 7: the texts (P14, the shared module's texts for Chronicle, the plan as built)

**Written.**
- `chronicle/docs/operations.md`: a new section "The Models view (migration 041)" under "Models", after the
  section of a change of the embedding model: who is answered; what is recorded and by which process; what a call
  is; which calls carry tokens (Q5 as narrowed, in the handoff's terms); "Right now" as another count; what the
  index's four numbers count (pieces; "failed" is U7's *waiting*, a session that waits without a failed job among
  them; a session never published in none); how the index is read, with the two figures of the reading on
  production; the index line and the first minute; a change of the model in the view (the share and the time left
  over all N; the two sentences of the shared view that say more than the server does, Q4 (a); the notice's going
  and return, Q3; a hold and a change in one answer; a process of the earlier manifest); the earlier models; the
  three tables and the retention; gaps, the ten minutes in memory and the stop; what the view's reads and writes
  wait for (rule 1 as made exact); the lines of the log; storage on ClickHouse. And five sentences of the change's
  section that said that no view exists (precondition 3, step 3 and step 11 of the order, "waiting sessions are
  missing", "How far the change is"), the sentence of ClickHouse at the section's end, and "Verification".
- `chronicle/CONTRACT.md`: a new section "The Models view (no wire change, 1.9.0)": the two resources, the table
  of their answers, the order of the checks, the answer of a server without the mount, and what Chronicle fills in
  of the shared answers.
- `chronicle/README.md`: the check among the members of the full verification; a paragraph that names the
  resource and the two texts; a sentence in "Storage on ClickHouse"; a sentence in "Shutdown policy".
- `v3-chronicle-mounting-plan.md`: a line in its head and section 12, "As built".
- `W/README.md` (W13) was written with slice 5; here `activity-models.mjs` joins its list of the browser scripts of
  `test:activity`. `MW/` (the word and the sentence, the README's host bullet) was changed before slice 5; nothing
  of `MW/` changes here.

**The log's lines, copied from runs.** Three runs of the server on the JVM (the assembly jar as built before the
merge: the server of `da99d6cab`) against an owned PostgreSQL, each by a script of the evidence directory that is no
part of the repository:
- `E2/s7-probe-late.log` (`E2/probe-late.mjs`, 17:12 UTC): another session held `ch_sources` for 20 s across a
  minute boundary. `model readings: index probe late` at 17:14:05.005, `model readings: write failed
  code=admission-timeout waiting=1` at 17:14:10.010; the hour's history afterwards: 17:13 recorded without a reading
  of the index, 17:12 and 17:14 with one; the worker's `job claim failed` at 17:13:57, 17:14:04 and 17:14:11.
- `E2/s7-probe-held.log` (`E2/probe-held.mjs`, 17:28 UTC; a first attempt, `…-attempt1.log`, ended when the owned
  database's statement timeout of 30 s cancelled the holding session): another session held the three tables of
  the readings from 17:29:30 for 645 s. `model readings: write failed code=database-unavailable waiting=1` at
  17:30:30 and each minute to `waiting=10` at 17:39:30; `model readings: minute dropped waiting=10 dropped=1` at
  17:40:00; the hour's history at 17:42:08: 17:29 a gap, 17:30 to 17:41 recorded with their readings of the index.
  While held: both resources 503 after 5,026 ms, `Retry-After: 5`, `Cache-Control: no-store`,
  `{"code":"unavailable","message":"database unavailable"}`.
- `E2/s7-probe-row.log` (`E2/probe-row.mjs`, 17:43 UTC): the stored `embedded` of the adoption's last reading set
  below zero: the summary 500 `{"code":"unavailable","message":"request failed"}`, the history 200, the log
  `models plane: a stored row failed its read`; put back, 200. The same of a minute's `index/embedded`: the history
  500, the summary 200, the same line. (The rows' `namespace` is stored encoded, `Y2hyb25pY2xl`; the texts give no
  statement over these tables.)
- `annotation attempt failed` is the beginning of a line of the backend lane's output
  (`…/evidence/V3/group1/lane-backend.log`), there of an answer that the decoder refused.
- Not seen in any run, and so described in the texts and not quoted: `index probe failed code=…`, `settle failed`,
  `expiry failed`, `model recorder: faults=…`, `models plane: an answer failed`, `chronicle models view absent: …`
  and the failure line of the stage `models`.

**Changed after the first writing.** The operations text said that a minute without a reading of the index is a gap
of the charts: the shared view marks as "not recorded" a minute that no process recorded, and gives a minute that
was recorded without a reading no point in the chart "Waiting to be embedded" (`MW/models-client.js`, the chart
`backlog`); the two sentences say that now. The line in flight is said of one process and of two.

**Differs from the plan and the brief.**
- P14's lines of `chronicle/README.md` are "Storage on ClickHouse" and "Shutdown policy" (`cebb29a7b:194,887`); the
  text also names the check in "Verification" and has one paragraph that leads to the two other texts.
- Not every fixed line of the loop is quoted: rule 6 has a line quoted only from a run, and no run of this unit
  produced the lines listed above. They are described by what they say.
- The shared module's README says that a host runs `tests/e2e/view.mjs` in its browser suite; Chronicle runs it in
  the native check, against a real server (the plan's Q6), and its browser suite has cases of its own.

**Not established.**
- The three runs behind the quoted lines were of the server on the JVM, as built before the merge of `f308fe531`
  (the server of `da99d6cab`); the merge changed no line of the loop or of the plane. On the native executable the
  loop's and the plane's lines were not provoked: the native check logs none, since nothing fails in it.
- What the page shows of a 503 and of a 500 in Chronicle's section was read in the shared module and is held by its
  own browser test; no case of Chronicle's makes the route fail.
- The sentence "after a restart of PostgreSQL the view can be without a reading of the index for some minutes" is
  what the two figures of the reading and the deadline of 5 s give; no restart was made.
- The stop's last write (the minutes that wait and the minute in progress, within 5 s) is the suites'
  (`ModelsMountTest`, S5), not a run of this group; a release before this one beside the three tables was not run.
- A deployment's first real change of the embedding model with the view open: the view's figures during a change
  are those of the mock page and of the suites' archives.

## The commits of group 2

`b55e66ca4` the shared module's word and sentence; `e9dfed2f1` slice 5, `4cfdafde7` its cases against changed code
and the captures, `ea5613d2e` asked once also across a reconnection, `aa2b773a0` a hold and a change in one answer;
`14bd0ada0` slice 6 as written, `76e2d016c` its runs on the JVM; `fb6bad1e7` the merge of `f308fe531`; `31a3cf20b`
slice 7's texts as first written (the head of the native check's build), and this commit, which completes them.
Nothing was pushed; `main` was not merged.

## Corrections after the review of group 2

The review (`E2/review-1.md`, revise, 8 blocking) and the coordinator's classification
(`E2/classification-review-1.md`) are answered by the corrections R1 to R6 of
`campaign/unit-V3-group2-corrections.md`, on `agent/em-v3-g2` from `9ecfcb7ce`; a commit a correction. Logs are under
`E2/corrections/` (`C2/` below). Nothing of the page's contract, of the router or of the server's main code changes
but one comment (R6).

### R1 (finding 1): the native script opens only the wrapper's own database

**The case**, `chronicle/scripts/models-e2e-interlock.sh` (new), which one line of the check's build phase runs
before the wrapper's run (`nix/tests/chronicle-models-e2e.nix:31-32`; no new check). It gives the script a fixture
root with the wrapper's marker, a descriptor whose password file is outside that root and whose URL is of port 9
of 127.0.0.1, where nothing listens, and in the place of the server a stand-in that records that it was run. It
asserts that the stand-in was not run, that the script exited non-zero, and that its output has the interlock's
message of the password file.

**Failed first** (`C2/r1-interlock-failfirst.log`, the script of `9ecfcb7ce`): the script went on to its start,
"Error: Chronicle did not become ready:", and the case ended "interlock: the script ran its server on a database
that is not the wrapper's own", exit 1.

**The change**, `chronicle/scripts/models-e2e.mjs`: `ownedDatabase` (`:134-143`), called before anything else
(`:236`), with the three conditions of `chronicle/cli/scripts/test-server.py:23-26` and no others: the fixture root
of `PONYGIRLS_OWNED_FIXTURE_ROOT` resolved and carrying `.owned-test-only` with `ponygirls-owned-test-v1`; the
descriptor's password file resolved and inside that root; a URL that begins `jdbc:postgresql://127.0.0.1:`. It
refuses before the script writes a file, starts its stub or spawns the server, with the condition's name and no
value of the descriptor: "the database is not the fixture wrapper's own: the descriptor's password file is not
inside the owned fixture root; nothing was started". `chronicle/scripts/account-e2e.mjs` has the same gap and was
not touched.

**Runs.** The case on the changed script (`C2/r1-interlock-pass.log`): the refusal above, "ok - the interlock: a
database that is not the wrapper's own is refused, and the server was not run", exit 0. Seven descriptors by hand
(`C2/r1-conditions.sh`, no part of the repository; `C2/r1-conditions.log`): a root without the marker and a root
that does not exist are refused for the marker; a password file outside the root, one that does not exist and one
inside the root that is a link to a file outside it for the password file; a URL of another address and of
`localhost` for the URL; each exit 1, the stand-in not run, and no path in the output. The whole script under the
wrapper, on the JVM (the assembly jar built again from the merged server, `C2/r1-jvm-assembly.out`):
`C2/r1-jvm-run.log`, 3 checks passed, the new point listed 1.3 s after the boundary, load 29.8. The flake
evaluates with the line (`nix eval` of the check's build phase).

**Not verified here:** the line as the check's build phase runs it; that is the check's own build, on the
coordinator's word.

### R2 (finding 2): nothing changes in the script

The real-minute check's one bound of 90 s is also around its baseline reading and its own search
(`chronicle/scripts/models-e2e.mjs`, `BUDGET` and the one `bounded`), so a harness slow enough before a boundary can
fail the check with a server that did nothing wrong. The coordinator does not take that as a defect of this unit (the
mountings' rule as it landed three times; "Never lengthen a test timeout, lease or deadline to obtain a pass"):
`RECORDED_POINT_MS`, `BUDGET` and what the bound is around are as they were. The limit is said in the operations
text (R3).

### R3 (finding 3): what the check shows, in the operations text

No case: a text. **The change**, `chronicle/docs/operations.md`, "Verification": the sentence said that the page
lists the search's call after the next minute boundary. It says now what the script asserts and no more (after a
baseline reading of the view and one search of the check's own, a later reading lists a recorded point with a call
that the baseline reading did not list), that the check shows neither which call the point counts nor at which
boundary it was written (the script's own comment disclaims both, `models-e2e.mjs:90-93`), and the limit of R2 in
one sentence, with the form of the message from the script (`:415`: "Over its allowance: … A part of the check's
own that is over its allowance says nothing of the view."). That part of the message was printed by no run of this
unit: the one run that ended at the bound (`E2/s6-jvm-mutant-recorded-before.log`) had no part over its allowance
and printed "No step of the check's own is over an allowance." in its place. The shorter descriptions of the check
in `chronicle/README.md` and in the check's Nix file ("one check that waits for a minute boundary of the real
clock") say only that it waits, and are as they were.

### R4 (finding 4): a question that is cut short

**The rule, made exact** (the coordinator's ruling; the brief's rule 1, "the page asks once for a signed-in user",
was too wide): the page has one answered question for the user that it shows. A question in flight when the page
stops showing that user (the socket's connection is lost, or the user signs out) is given up, its request ended;
when the same user is shown again after a reconnection it is asked again, once. The behaviour is as it was built
(`W/src/App.tsx`, `useModelsView`: the effect's cleanup cancels the question, and an answer is kept with its user);
no line of code changed.

**The cases**, two in `W/tests-browser/activity-models.mjs` (ten now), each on a server that holds the page's first
question while the section is not open, so that the page's questions are the plane's only requests:
- "a question that the socket's reconnection cuts short": the socket is restarted; the request ends
  (`net::ERR_ABORTED`); when the same user is shown again a second question is asked and answered (no view); the
  section, opened, is today's and asks nothing; after another restart and reconnection the requests are still the
  two summaries and the one ended request.
- "a question that a sign-out cuts short": the user signs out by the menu; the request ends; the sign-in page
  shows, one logout was sent, and after a minute of page time the requests are still the one summary.

**Seen to fail with the behaviour broken by hand** (`C2/r4-mutations.log`; the hook changed, one case run, the change
taken back):
- M1, a question that is given up is not ended (the cleanup without `question.cancel()`): both cases, "Timeout
  30000ms exceeded while waiting for event "requestfailed"".
- M2, a question that is cut short counts as answered (the cleanup sets an answer): the first case, "the page did
  not ask again when it showed the same user again within 392000 ms of page time".
- M3, an answer does not stand when the page stops showing the user (it is dropped with the user): the first case,
  "nothing is asked a third time, and no other request was ended" (four summaries for two).
- M4, a question follows the one that was given up, whoever is shown (the cleanup asks anew): the second case, "no
  question follows a sign-out" (two summaries for one).
The first case as first written began its wait for the second answer before the restart without a handler, and
under M1 that wait ended the process before the case's own failure (`C2/r4-mutation-m1-first-form.log`); the wait
has a handler now, and the run of M1 above is of the case as committed.

**The texts.** The hook's comment says the rule in the ruling's words. Three more places of this unit said "once
for a signed-in user" and say the rule now: the comment at the head of `W/src/models-view.ts`, `W/README.md` (the
Models section's contract), and the name of the existing case of an answered question across a reconnection ("an
answer of the page's question stands for as long as the page shows that user: …"; its body and its assertions are
unchanged).

**Runs.** The two cases alone on the unchanged hook: 2 passed (`C2/r4-cases-present.log`). `activity-models.mjs`
alone: 10 cases, 0 failed (`C2/r4-models-run.log`). `npm run typecheck && npm test` in `W/`: 194 tests, 0 failed
(`C2/r4-unit.log`).

### R5 (finding 5): the sentence about a change

**The sentence as it reads** (`MW/models-client.js`, `APP_TEXT.chronicle.change`): "Semantic and hybrid search are
refused while a session that you can read is waiting to be embedded again; word search is not affected. A session
counted as failed is not waited for: no search finds it by its meaning, and word search finds it, until it is
embedded again."

**Two forms were refused, each for one false clause.**
- The first form (slice 5's, `b55e66ca4`): "A session counted as failed **holds no search back**". False: the case
  N18 has a session of that count (published under another space, its owner's target not a registered profile)
  whose readers are refused `unavailable` (`T/EmbeddingSpaceSearchContract.scala:268-279`; `visible`'s `unknown`,
  `S/IndexProfiles.scala:92,169`, checked before the change's own refusal). The review's finding 5.
- The correction file's form: "is not waited for: **it is in no semantic or hybrid answer**". False for the
  archive's search in the Hybrid mode: a session of that class is a member of a text operand there by its words
  (`S/ArchiveIndex.scala:389-396`: the operand's word parts `w<i>` and `v<i>` are read with "No window and no
  profile", and `:416-417` makes them members in Hybrid). The contract holds it: N16's route "the archive,
  mode:hybrid, an operand whose word the sessions hold" is `Reach.Worded` and expects the embedded and the waiting
  sessions (`T/EmbeddingSpaceSearchContract.scala:81,90`, the case at `:180`), and the operations text's own table
  says so. Found on the reading that the correction asked for, told to the coordinator before anything was
  committed, and the coordinator took the clause as proposed.

**The clauses as read, at this head.** "refused while a session that you can read is waiting to be embedded again":
`IndexProfiles.semantic` (`S/IndexProfiles.scala:156-171`) refuses `embedding-change` while `visible`'s second
count is not zero (`:170`; `:90-103`), the sessions that the index shows the reader, published under another space,
whose owner targets the deployment's profile and whose head's job under it is Queued or Running: the class that
`archive` counts as `pending` (`:128-147`) and the view shows as "waiting"; both searches ask it for every mode but
Lexical (`S/Search.scala:607-608`, `S/ArchiveIndex.scala:514-518`). "word search is not affected": the lexical modes
do not ask. "is not waited for": `visible`'s third count is in no check. "no search finds it by its meaning": every
leg by meaning reads pieces of the deployment's space alone (`S/Search.scala:522`, `:566`, `:582`;
`S/ArchiveIndex.scala:363,406,409`; N17). "word search finds it": the lexical search finds every published session
and the lexical archive every head (N16, N18). The sentence says nothing of what a hybrid search finds by words
(the search's: no such session, `S/Search.scala:488`; the archive's: by a word of the operand), nor of the refusal
`unavailable`.

**Failed first**, the assertions changed and the module as it was: the module's unit tests, 1 of 59
(`C2/r5-unit-failfirst.log`: the actual text "… holds no search back: it is in no semantic or hybrid answer …"
against the expected "… is not waited for: no search finds it by its meaning …"); the page's case of a change
(`C2/r5-page-failfirst.log`: the same two texts, `AssertionError`, "Expected values to be strictly equal").

**The change.** `MW/models-client.js:56-66` (the sentence and the comment above it); `MW/dev/mock/export.mjs` (the
difference `change-sentence`: its text and its description); `MW/dev/mock/chronicle-models-change.expected.json`,
written again by the generator, two strings (`items[44].text`, the sentence; `purposeful[6].what`, the
description; `C2/r5-export.log`: the same counts of every page as before); `MW/README.md` (the host's bullet and the
list of the differences on purpose, which also said "no reader is refused for a session that …");
`chronicle/docs/operations.md`, "The Models view", the class "failed": no reader is refused `embedding-change`
for it; a reader whose view holds a session of an owner whose target is not a registered profile is refused
`unavailable` as before a change, and such a session, where it is published under another space, is counted in the
class; what a search finds of the class is in the table of "While the archive is embedded again". The same
section's "(the owner's decision that nobody is refused for them)" says "that the change's refusal waits for none
of them".

**Changed assertions**, each for the sentence (R5), and no other:
- `MW/tests/models-client.test.mjs:227`: the notice's sentence.
- `MW/tests/browser.mjs:272`: the notice's text ends with the sentence.
- `MW/dev/mock/chronicle-models-change.expected.json`, item 44: the paragraph that the module's page must show.
- `W/tests-browser/activity-models.mjs:28`, `CHANGE_SENTENCE`, which the case of a change and the case of a hold
  with a change assert.

**Runs.** `node --test MW/tests/models-client.test.mjs MW/tests/census.test.mjs`: 59 tests, 0 failed
(`C2/r5-unit-pass.log`). `W/tests-browser/activity-models.mjs` alone: 10 cases, 0 failed (`C2/r5-models-run.log`).
**Not run here:** the module's browser test, whose one assertion changed; it runs in `models-web-browser`, on the
coordinator's word.

### R6 (findings 6, 7, 8): three sentences of the operations text, and one comment

No case: texts, and a comment of the server. Each sentence was read again in the code that the finding names.

- **"Earlier models"** (finding 6). The text said that "–" stands for every adoption made before this release.
  `EmbeddingLedger.record` (`S/EmbeddingIdentity.scala:89-92`) writes an adoption only for a manifest that is
  adopted: "a kept and an unverified manifest write nothing", and `bound` (`:99-100`) answers the saved adoption
  that the start kept. `ServingModels.recording` (`S/ServingModels.scala:52-57`) writes under that adoption's key.
  So the adoption that is current when this release first starts under an unchanged manifest gets readings from
  then on and shows its count once it is replaced; "–" is for an adoption under which no reading of the index
  was written, as for every adoption that had ended before this release first started. The text says that.
- **A process that still runs under the earlier manifest** (finding 7). The text said that such a process "has no
  notice of a change", shows "(with a reported identity, the hold's alert)" and counts as "failed" what the change
  embedded again. None of the three holds for every such process: its notice of a change follows the sessions that
  are pending under its own profile (`IndexProfiles.rebuilding`, `S/IndexProfiles.scala:150-155`), which a start of
  another annotation identity leaves as they are; its hold follows what its own embedding service reports
  (`S/ServingModels.scala:64`). The text now has what holds for all of them: it answers for itself, its index line
  counts by its own embedding space, and its page says "Another process of this service took another model into
  use" where the ledger's current adoption is not of its manifest (`MW/models-client.js:568`); the hold's alert and
  the notice of a change follow as for any process. The sentence of the preconditions is kept.
- **What a read waits for before its statement begins** (finding 8), in the text and in the comment of
  `S/ModelMeasurements.scala:24-39` (the only change of the server's main code; `scripts/sbt.sh compile`: one source
  compiled, no error, `C2/r6-compile.out`). The text gave the pool's queue timeout as the bound of the wait for a
  connection. The code has two waits: `BlockingAdmission.admitted` (`BlockingJdbcDatabase.scala:117-131`) refuses at
  once where the admission holds its active and its queued units (`reserve`, `:99-103`: `admission-full`) and else
  waits for a permit at most the queue timeout (`admission-timeout`); then `JdbcTransactionEngine.acquire`
  (`JdbcTransactionEngine.scala:138-164`) borrows a connection and resets it, under one budget for the borrows,
  the resets and their repetitions, which is the connect timeout in whole seconds (`:34`, `acquisitionBudget`,
  `:314`), and fails `connection-unavailable` when it runs out. Only then do the unit's statements begin. What a
  read is answered when either runs out, read and not taken from the text as it was: both failures leave
  `Database.transaction` as a `StorageFailure` (`S/PostgresFailures.scala:58-61`, the class `Unavailable`,
  `:39,42`), for which `ModelMeasurements.failureCode` has a code, so the plane refuses `unavailable`
  (`ModelsPlane.scala:152-153`) and this server answers 503 with `Retry-After: 5` and
  `{"code":"unavailable","message":"database unavailable"}` (`S/Http.scala:400-401`), the answer that the run of
  slice 7 saw for a statement at its deadline. For the loop the same failure is a write that waits
  (`write failed code=admission-timeout waiting=1` in the first run of slice 7) and a minute without a reading of
  the index.

**Not verified:** no run made a read wait for a permit or for a connection beyond its bound against the route; the
answer is read from the code (the route's 503 was seen only for a statement that ran out of its 5 s). The stale
connections of a restarted PostgreSQL were not made.

### After R1 to R6: the captures, and one sentence that is not this unit's

**The captures.** The sentence under the notice of a change is on two of the eight captures. All eight were taken
again in one run (`C2/r5-capture.log`); `chronicle-models-change-1440.png` and `chronicle-models-hold-change-1440.png`
differ from the files of 18:08 and were replaced, the other six are byte for byte the same (`cmp`) and were left;
`shots/index.md` says so.

**Seen and not changed.** `chronicle/docs/operations.md`, "The embedding identity (migration 037)", the paragraph
"After a start that adopted another manifest" (`:1351`), says of an owner that keeps its earlier profile that its
sessions published under another embedding space "are in no semantic or hybrid answer": the clause that R5 found
false for the archive's Hybrid mode, in a text of the model-change unit. It is not this unit's sentence and was
left; told to the coordinator.

## The close after the last check

The reviewer's last check of `1416936b1` (`E2/review-check-1.md`: revise, 3 blocking, all of texts; the coordinator's
classification beside it) closed everything but three sentences. By the exit rule there is no third round:
`campaign/unit-V3-group2-close.md` has S1 to S3, the coordinator reads each against the code. `3b516a058` is S1,
`3ed675ff3` S2 and S3, `92282da0c` this section, and the commit after it three clauses of S2 and S3 made exact
(below; it is the closing head, on which the four checks ran). Logs are under `C2/close/`.

### S1: the sentence's first clause

**The sentence as it reads** (`MW/models-client.js:67-68`, `APP_TEXT.chronicle.change`), its fourth form: "A semantic
or hybrid search for a text is refused while a session that you can read is waiting to be embedded again; word
search is not affected. A session counted as failed is not waited for: no search finds it by its meaning, and word
search finds it, until it is embedded again."

**The four forms, and what falsified each of the first three.**
1. Slice 5's (`b55e66ca4`): "Semantic and hybrid search are refused while …; word search is not affected. A session
   counted as failed **holds no search back**: it is in no semantic or hybrid answer, and word search finds it, until
   it is embedded again." Falsified by N18: a reader whose view holds a session of that count whose owner's target is
   not a registered profile is refused `unavailable` (the review's finding 5).
2. The corrections' file's, never committed: "… A session counted as failed is not waited for: **it is in no semantic
   or hybrid answer**, …". Falsified by N16's worded route: the archive's Hybrid mode finds such a session by a word
   of the operand (found on the reading that the correction asked for).
3. R5's (`45cd6f55a`): "**Semantic and hybrid search are refused** while … A session counted as failed is not waited
   for: no search finds it by its meaning, …". Its first clause, which was the mockups' own and stood through three
   forms, is wider than the code: an archive search in the Semantic or the Hybrid mode without a text operand
   (`mode:hybrid user:a`) embeds nothing and is not refused (`S/ArchiveIndex.scala:514-518`: `semantic` is asked
   only where the expression has a text operand; the reviewer's last check).
4. The fourth, as above.

**The clauses of the fourth form, read against the routes.** A text is embedded for a search in two places only
(`embedder.query`: `S/Application.scala:120-121`, the archive's text operands where the mode is not Lexical; `:130`,
the search's query where the mode is not Lexical), and both are refused through `IndexProfiles.semantic` while a
session that the reader can read is pending (`S/ArchiveIndex.scala:514-518`; `S/Search.scala:607-608`), under a scope
as without one: the contract's five routes are refused with the moment's two numbers at every moment with a pending
session (`T/EmbeddingSpaceSearchContract.scala:75-82,87-90`). `Related` asks in the Lexical mode
(`S/Application.scala:109`) and the find in a session is literal. So no route searches for a text by its meaning and
is answered while a readable session is pending. The other clauses are as R5 read them.
**One route is refused and is arguably no search for a text**, named here as the coordinator took it: the wire's
`Search` and `ScopedSearch` (the MCP tool `search_sessions`, the command-line client) in the Semantic or the Hybrid
mode with an empty query. `SearchPolicy.validateQuery` bounds the query's length alone (`S/Search.scala:241-244`),
`Application.query` embeds the query whatever it holds (`:130`), and `run` asks `semantic` for every mode but
Lexical. It does not falsify the clause, which says that a search for a text is refused and not that nothing else
is; the dashboard, where the sentence stands, sends the archive search alone (`W/src/Search.tsx:167`), whose
expression without a text operand embeds nothing. Read, not run.

**Failed first**, the assertions changed and the module as it was at `1416936b1`: the module's unit tests, 1 of 59
(`C2/close/s1-unit-failfirst.log`: the actual "Semantic and hybrid search are refused while …" against the expected
"A semantic or hybrid search for a text is refused while …"); the page's case of a change
(`C2/close/s1-page-failfirst.log`: the same two texts).

**The change**, the places of R5 again: `MW/models-client.js` (the sentence, and the comment above it, which names
the two searches and the archive search without a text operand); `MW/dev/mock/export.mjs` (the difference
`change-sentence`, its text and its description); `MW/dev/mock/chronicle-models-change.expected.json`, written again
by the generator, the same two strings (`items[44].text`, `purposeful[6].what`; `C2/close/s1-export.log`, the counts
of every page as before); `MW/README.md` (the host's bullet and the list of the differences on purpose);
`W/tests-browser/activity-models.mjs`. `chronicle/docs/operations.md` is not changed for S1: no sentence of "The
Models view" quotes the first clause, restates it, or says that nothing else is refused (read: the class "failed"
and the bullet of the notice's title).

**Changed assertions**, each for the sentence's first clause (S1), and no other:
`MW/tests/models-client.test.mjs:227`; `MW/tests/browser.mjs:272`; `MW/dev/mock/chronicle-models-change.expected.json`,
item 44; `W/tests-browser/activity-models.mjs:28` (`CHANGE_SENTENCE`, asserted by the case of a change and by the
case of a hold with a change).

**Runs.** The module's unit tests, 59 tests, 0 failed (`C2/close/s1-unit-pass.log`). `activity-models.mjs` alone, 10
cases, 0 failed (`C2/close/s1-models-run.log`). The page's unit tests, 194 tests, 0 failed (`C2/close/s-unit.log`).
The two captures that show the sentence were taken again and replaced (`C2/close/s1-capture.log`; the other six byte
for byte as they were).

### S2 and S3: two sentences of the operations text

- **S2, "Earlier models".** R6 had written that the adoption that is current when this release first starts "shows
  its count once it is replaced". It does so only where a reading of the index was written under it: the writer
  records the index's state under the adoption only with a probe's result
  (`ModelReadingsWriter.scala:135-137`), a stop takes the minute in progress with no reading of the index
  (`:204-205`), and the plane gives an earlier adoption `embedded` only where a reading exists
  (`ModelsPlane.scala:175-177`). The text reads now: "Once it is replaced it shows the count of the last such
  reading, and keeps "–" where none was written, as under a process that was stopped before its first minute
  boundary (a stop reads no index) or one whose readings of the index all failed or ran out." The two are examples
  and no list: a reading that was taken and never written (a store that took no write until the process ended)
  leaves "–" as well. Chronicle's writer always has an adoption to write under (`S/ServingModels.scala:55`).
- **S3, what a unit waits for.** R6 had written "Only then do its statements begin, each ended at the view's 5 s" of
  reads and writes alike. The 5 s are of the view's reads and of the reading of the index, each of which tightens
  the statement timeout of its transaction (`S/ModelMeasurements.scala:55-58` the readings, `:69` the ledger's
  adoptions, `:73` the read behind the notice, `:80-81` the reading of the index); a write of the loop runs in an
  ordinary transaction of the pool (`:54`), under the timeouts that the pool sets on every connection
  (`JdbcTransactionEngine.scala:241-256`) from two required keys of the configuration,
  `databaseLimits.statementTimeoutMs` and `databaseLimits.lockTimeoutMs` (`S/Core.scala:398-399`, inside the
  required `databaseLimits`, `:421`). The text has a sub-point of its own for it, which reads: "A write of the loop
  (a minute's rows, the settling of an hour, the expiry) does not: it runs in an ordinary transaction of the pool,
  under the timeouts that every unit of work has, at most `databaseLimits.statementTimeoutMs` for a statement and
  `databaseLimits.lockTimeoutMs` for the wait for a lock, both required keys of the configuration (the pool shortens
  a session's timeouts to them and lengthens none, so a shorter one that the role has in the database stays). The
  second run below shows it: with `databaseLimits` of 30 s for a statement and 35 s for a lock, which the fixture's
  database also gives the role, each write that waited for the held tables failed thirty seconds after its minute
  boundary, where a read of the same tables was answered after five."
- **Three clauses made exact after `92282da0c`**, before any check of the second round was started (the round's
  script was waiting for a lane of this user and was stopped by hand; `C2/close/checks.log` has the line).
  S2's two conditions are examples ("as under … or one …"). S3: "at most" the two options, since the pool's reset
  makes each timeout the smaller of its bound and the session's own (`ServerTimeout.scala:10-12,23-27`), and the
  same of the 5 s ("one that is shorter already stays"); and "thirty seconds after its minute boundary" for "after
  it began", which is what the run's log has (`E2/s7-probe-held.log:18-27`: each line of a failed write at 30.0 s
  past a minute, and no line of a write's start). The fixture's values were read from a run and not from the
  brief: `C2/close/s3-pg-settings.log` (`statement_timeout=30000ms`, `lock_timeout=35000ms` for a session of the
  owned database; the descriptor's limits `statementTimeoutMs` 30000, `lockTimeoutMs` 35000).

### The four checks, twice

**On `1416936b1`**, the corrections' head, on the coordinator's word of 19:10 UTC (`C2/four-checks.sh`,
`C2/checks.log`): no whole lane of this user ran before the first or before the last, and the load was below 60 at
each start (the last waited 50 s for it).

| Check | Result | What ran | From, to (UTC) | Log |
|---|---|---|---|---|
| `chronicle-web` | exit 0 | typecheck, the build, 194 tests, 0 failed | 19:09:36, 19:09:42 | `C2/build-chronicle-web.log` |
| `models-web-browser` | exit 0 | 59 unit tests and 99 browser cases, 0 failed; the gate's count 60 | 19:09:42, 19:10:58 | `C2/build-models-web-browser.log` |
| `chronicle-browser` | exit 0 | 17 of 17 scripts, 0 failed; `activity-models.mjs` 10 cases | 19:10:58, 19:13:11 | `C2/build-chronicle-browser.log` |
| `chronicle-models-e2e` | exit 0 | the interlock's case, then 3 checks against the native server built anew (`/nix/store/a6dkh0dgkpas4677nxikr6b19m7m16m3-chronicle-native-development-artifact-0.1.0`); the gate's count 1 | 19:14:01, 19:17:03 | `C2/build-chronicle-models-e2e.log` |

The interlock's case as the build phase ran it: "Error: the database is not the fixture wrapper's own: the
descriptor's password file is not inside the owned fixture root; nothing was started", then "ok - the interlock: a
database that is not the wrapper's own is refused, and the server was not run". The real minute: the search ended
0.8 s before a boundary and the reading that listed the new point ended 2.0 s after it, at a load of 58.8. Nothing
failed by a time bound.

**On the closing head** (the commit after `92282da0c`): the same four once more, by the same gate, without a
further word. Their results are in `C2/close/checks.log` and in the report; no commit follows them.

### Not verified at the close

The route named under S1 (the wire's search with an empty query) was read and not run. S2's two conditions (a
process stopped before its first minute boundary; readings of the index that all ran out before an adoption was
replaced) were read in the writer and the plane; no run replaced an adoption. S3's thirty seconds are the one
fixture's statement timeout: a lock timeout shorter than the statement timeout was not tried.

