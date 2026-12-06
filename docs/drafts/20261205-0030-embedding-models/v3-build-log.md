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
