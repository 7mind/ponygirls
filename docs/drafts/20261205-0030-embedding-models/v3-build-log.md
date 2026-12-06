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

## Slice 4: the mount (P9 to P13), with S1, S3, S5, S7 (in progress)

Built and passing what was run of it (`E/s4-failfirst.log`, `E/s4-pass.log`): `S/ServingModels.scala` (new),
the graph's bindings, `Main.serve`'s resource, the route and the three static names in `Http`, `ModelsMountTest`
(6 cases), nine more cases of `StaticHttpTest`, one of `TimingDefaultsTest`, the three suites that gained a start.
Open at this commit: the neighbouring suites, this section's text, the two whole lanes on the coordinator's word.
