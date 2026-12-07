# Landing 13: the merge of `main` into the line (unit L13)

The log of one unit: `main` at `e4c62f563` (the storage ports' landing, with the identity stage's read on the
connection of the start's wait) merged into a copy of the campaign's line at `3f487515c`, which has three units
that `main` has not: the gate of the stored form (SVG), the count before a change of the embedding model (U7c) and
Chronicle's Models view (V3). The unit builds nothing. Its brief is
`.local/embedding-models-20261205/campaign/unit-L13-merge.md`; its branch is `agent/em-l13`; `E/` below is
`/home/pavel/work/flakes/ponygirls/.local/embedding-models-20261205/evidence/L13/`. Line numbers are of the tree at
`35118d2a5` unless a commit is named.

| Commit | What |
|---|---|
| `39919293e` | the merge: `git merge --no-ff e4c62f563`, parents `3f487515c` and `e4c62f563` |
| `35118d2a5` | the one changed assertion: a pinned ledger gains the line's migration 41 (section 5) |
| `13027d473` | this log as it stood before the two whole lanes; both lanes ran on that tree |

The commit after `13027d473` changes this log alone.

## 1. How the merge was made

The two sides have two merge bases, `b96d03b19` and `e91abc429`: `main` holds the line as it was at `e91abc429`,
and the line holds `main` as it was at `b96d03b19`. Git merges the two bases first and merges the sides over that.

Every path of this repository is merged by the merge driver that the user's Git configuration names (Mergiraf
0.20.0, which merges by syntax where a merge of texts conflicts). To see what the driver did beyond a merge of
texts, the same merge was made once more without it (`git -c core.attributesFile=/dev/null merge-tree
--write-tree 3f487515c e4c62f563`, which writes objects and no reference and no checkout; its tree is
`4b0b26371`). The merge of texts conflicts in eight files. The driver left three of them in conflict (section 2)
and merged five (section 3). In every other file the two results are the same bytes.

The whole tree of the merge was then compared with both sides, file by file, by their bytes. Of its 7,378 files,
21 are neither side's bytes: the eight above and the thirteen of section 4, which are the 21 that Git reports as
merged. Every other file is one side's as it is: 6,881 files are the line's bytes and 7,259 are `main`'s (most
are both). Where the merge has the line's bytes and `main` has others (65 files), `main`'s are the bytes of a
merge base, so `main` had not changed the file since; and the same the other way round (251 files). No path of
either side is missing, and the merge has no path that neither side has.

## 2. The three conflicts as texts

Each is one place, and each is resolved as the union of the two changes. A script made each resolution and first
checked that either side's line is the base's line with that side's one change, and that the result is `main`'s
line with the line's change.

| File and place | `main`'s change | The line's change | Resolved as |
|---|---|---|---|
| `chronicle/server/src/main/resources/META-INF/native-image/chronicle/native-image.properties`, its one line | `035_shared_tokens.sql` among the included resources | `041_model_readings.sql` among them | both, each at the place of its number: 39 entries, the union of the two lists; the 37 that end in `.sql` are in ascending order and are the 37 files of `chronicle/migrations` |
| `chronicle/server/src/test/scala/chronicle/BrowserWebSocketTest.scala:99`, the fixture's `new Http(…)` | `new RawStream(fixture.archive,…)`: `RawStream` takes no `Database` | `ModelFixtures.noModels` as the last argument: `Http` takes the Models mount | both |
| `chronicle/server/src/test/scala/chronicle/PostgresAdapter.scala:99`, the `TRUNCATE` of the fixtures' `empty` | `ponygirls_account_tokens` in the place of `ch_tokens`, which is a view since migration 035 | `ch_model_minutes`, `ch_model_hours` and `ch_model_adoptions` added | both |

None of the three is an assertion: one list of resources and two statements of fixtures.

## 3. The five files that the merge driver merged

A merge of texts conflicts in each of them in one place; the driver's result was read against both sides and is
in each the union of the two changes.

| File and place | `main`'s change | The line's change |
|---|---|---|
| `EmbeddingSpaceSearchPostgresTest.scala:129`, `MessageContextHttpTest.scala:26`, `StoreFailureHttpTest.scala:91`, `VersionedSearchTest.scala:46` (all under `chronicle/server/src/test/scala/chronicle/`): a fixture's `new Http(…)` | `RawStream` without its `Database` | `ModelFixtures.noModels` as the last argument |
| `nix/pkg/chronicle/source.nix:65-68`, the list of the packaged scripts | `chronicle/scripts/down-035-shared-tokens.sql`, with the lines broken anew | `chronicle/scripts/embedding-profile-ids.py` |

## 4. The files that merged as texts

Thirteen files that both sides changed merged without a conflict. Of each, the merged file was compared with
either side: what it has more than the line is `main`'s part, and what it has more than `main` is the line's.

- For eleven of them the two parts are, hunk for hunk, the changes that each side made from the base `b96d03b19`:
  `chronicle/README.md`, `chronicle/scripts/fast-suites.txt`, `flake.nix`, and under
  `chronicle/server/src/`: `main/scala/chronicle/Database.scala`, `EmbeddingIdentity.scala`,
  `IndexCheckpoints.scala`, `Main.scala`, `PostgresLifecycle.scala`, `plugins/ChroniclePlugin.scala`,
  `test/scala/chronicle/IndexCheckpointsTest.scala` and `ProviderHoldTest.scala`.
- `chronicle/docs/operations.md` and `chronicle/CONTRACT.md` differ between the two bases, so their two parts
  were read whole. In both files the two sides wrote in different places: in the operations text `main` between
  the lines 338 and 817 (the tokens' move and what it changes of the sessions' section), the line at 88 to 93
  and from 1556 on; in the contract `main` at 23, 24 and 105 (tokens), the line a section of its own from 167.

What each side changed of the five files that the brief names as the larger risk:

| File | `main`'s part | The line's part | Do they meet |
|---|---|---|---|
| `PostgresLifecycle.scala` | the tokens' move: `moveTokens` (`:263-272`), called after migration 034 (`:356`), the configured tokens given to the library's installation (`:374-380`), the start's call of `StaticTokens.reconcile` gone, the texts of two refusals (`:420-437`) | the gate (`:103-139`, called at `:305`), migration 041 (`:332`), the adoption that a start is bound under (`:75-79`, `:296`, `:343`, `:412`), the count on a command's pool (`:443-449`) | no: `main` changed nothing between the opening of the first transaction (`:299`) and the ledger's record (`:342`), where the line's three lines of a start are |
| `Main.scala` | `awaitDatabase` is a resource that gives the connection of the wait (`:100-111`); `identified` reads the saved adoption on it (`:133-148`) | the command `count-embedding-change` (`:43-51`), the member `models` of `RuntimeServices` (`:20`), the loop of the readings around the listener (`:205-207`) | the count's command calls `identified`, whose signature `main` did not change: it now reads as `main`'s commands do (point 3) |
| `EmbeddingIdentity.scala` | `EmbeddingLedger.saved(Connection,JdbcLimits)` in the place of `saved(JdbcConfig,JdbcLimits)` (`:51-75`); `resolve` takes the wait's connection (`:180-188`) | `EmbeddingLedger.bound` and `history`, each on the caller's connection (`:112-120`) | no |
| `Database.scala` | `PostgresArchive` is a `RawStore` and takes the raw stream's policy (`:289-298`); `raw` moved to `PostgresRawStore` | two calls of a claim's reads (`:533`, `:673`) | no |
| `chronicle/docs/operations.md` | section 7 | section 7 | section 7 |

## 5. The changed assertion

One, in `35118d2a5`, made on the coordinator's word after the failure was reported and before the file was
touched.

- **The place.** `chronicle/server/src/test/scala/chronicle/SharedTokensMigrationTest.scala:526`, `main`'s case
  "the ledger after a start: every migration's row as before the moves, with 34 and 35; the same on a new database
  and on one whose sessions and tokens the two moves carried".
- **What failed.** On the merge commit `39919293e` the case failed and the suite's other 29 cases passed
  (`E/02-start-gate-count-pins.log`): expected
  `List(2,3,6,8,9,14,17,20,21,22,24,25,26,27,28,29,31,32,33,34,35,36,37,38,39,40)`, obtained that list and then
  `41`.
- **What it shows.** The case pins the whole ledger of migrations of a new database as `main` has it. The line's
  migration 041 ends with `INSERT INTO ch_schema_migrations VALUES(41) ON CONFLICT DO NOTHING`
  (`chronicle/migrations/041_model_readings.sql:18`). A start of the merged tree applies both sides' migrations:
  the ledger is `main`'s 26 rows and the line's one. It is the union of the two sides, which the pin could not
  know, and no defect of either.
- **The change.** The list gains `41`. Nothing else of the case changes: its second assertion is derived from
  the list. With it the suite passes, 30 cases (`E/05-ledger-pin-with-41.log`).
- **The reason, and the rule.** The change is forced by no changed signature, which is the one exception that the
  brief names. The coordinator ruled it into that exception: a pin of the union of both sides' migrations or
  resources, changed by exactly what the other side added. `main`'s own merges made the same one-line change
  twice for the campaign's earlier migrations: `9f1ad24fc` (the rows of 036 to 039) and `42cef846f` (40).
- **No other such pin.** `EmbeddingSpaceStartPostgresTest` and `StoredVectorFormStartTest` read or delete the row
  of 40 alone, and `ModelReadingsMigrationTest` reads the row of 41; all three pass (section 8).

No other assertion of an existing case was changed, added or removed by the merge or after it. The eight
resolutions of sections 2 and 3 are constructions of fixtures and two lists.

## 6. The seven points of the brief

### 1. The gate is the first statement of a PostgreSQL start after the start lock: holds

`PostgresLifecycle.scala:303-310`, the beginning of the first transaction (`:299`):

```
303    c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)
304    Sql.exec(c,"SELECT pg_advisory_xact_lock(71393721)")
305    requireKnownVectorForms(c)
306    requireCandidateIndex(c,startupCandidateIndexBytes)
307    requireEmbeddingPartIndex(c,startupEmbeddingPartIndexBytes)
308    val dimensions=SearchPolicy.dimensions(config)
309    requireSearchIndex(c,dimensions,startupSearchIndexBytes)
310    List("001.sql",…).foreach(migrate(c,_))
```

`main` put nothing at a start's beginning: its part of the file has no hunk between `:273` and `:354`. The gate's
own text (`:103-139`) is the line's, byte for byte. What `main` changed before a start is the identity stage,
which reads the ledger of adopted manifests on the connection of the wait, in a transaction of its own that is
over before anything is built (point 2); the line read the same table there, on a pool of its own.
`StoredVectorFormStartTest` passes unchanged, 9 cases, among them "a start on a database with a space of the form
text is refused, migration-required, before it asks for a table, and writes nothing" and the case of `migrate`,
`serve` and `serve-standby`.

### 2. A start opens no database session beyond what `main`'s start opens: holds

- **Nothing of the three units opens a pool or a connection.** In the main sources of the server the places that
  open one are the same in the merged tree as on `main`: `Main.scala:108` (`DatabaseWait.connection`, the wait),
  `DatabaseResource.scala:9` (`Database.service`, the process's pool), `PostgresLifecycle.scala:448`
  (`Database.command`, a one-shot command's pool) and the constructors of `Database.scala:19-124` behind them.
  The search was for `BlockingJdbcDatabase`, `DriverManager`, `DatabaseWait.connection`, `DatabaseWait.await`,
  `Database.command(`, `Database.service(` and `new Database(`, on both trees.
- **The saved adoption.** `Main.identified` reads it on the wait's connection (`Main.scala:138`, a declared block;
  `:143` with `EmbeddingIdentity.scala:187-188`, a reported one), as on `main`. No code of the three units called
  `EmbeddingLedger.saved(JdbcConfig,JdbcLimits)`, which `main` removed: on the line its two callers were
  `Main.scala:120` and `EmbeddingIdentity.scala:169`, both lines that `main` rewrote and the line had not touched.
  So nothing had to be moved to `main`'s way of reading the adoption. The units call
  `EmbeddingLedger.saved(Connection)` only in their suites, in a transaction of a suite's pool.
- **`PostgresLifecycle.adopted`** takes the adoption from what the start already has:
  `EmbeddingLedger.bound(c,identity)` at `PostgresLifecycle.scala:343`, on the connection of the start's first
  transaction, directly after `EmbeddingLedger.record` (`:342`); it is handed on when the whole start has
  succeeded (`:412`) and answered from memory (`:79`). `ChroniclePlugin.scala:14-21` gives the view that one
  lifecycle's `adopted`.
- **The view's loop begins after the start**, on the process's pool: `Main.scala:171` (the start) and then
  `:207` (`s.models.recording`, around the listener); `ChroniclePlugin.scala:19` gives `ModelMeasurements` the
  graph's `Database`.
- **Counted by `main`'s own cases, unchanged, on the merged tree.** `PoolWiringTest.scala:334`, "a serving start
  opens the start probe's session and its pool's, and no other … 1 + P connections, of which P are open while it
  serves": `serve` and `serve-standby`, a declared and a reported identity, through `Main.served` with the
  production graph (`EmbeddingIdentityFixtures.scala:159-169`), which has the Models view and its loop. And
  `PoolWiringTest.scala:359`, "a one-shot command opens the start probe's session and one connection of its pool,
  and no other … 2 connections each". Both pass (6 cases of the suite, none failed).

### 3. The count's command: holds

- **It opens what a command of `main` opens.** `Main.scala:43-51`: `identified(…)` and then `command(…)`, the two
  calls of `migrate` (`:32-33`) and of `reseed-claim-order` (`:39-40`). The count runs on that command's pool
  (`PostgresLifecycle.scala:449`), one unit at a time (`EmbeddingChangeCount.scala:57`, its only use of the
  database). Its session of the stage `identity` is `main`'s now: the wait's connection, where the line opened a
  pool of its own for that read.
- **Observed once, and not committed.** `main`'s case of a one-shot command's sessions
  (`PoolWiringTest.scala:359`) names `migrate` and `reseed-claim-order`. With `count-embedding-change` added to
  that list (`E/06-probe-count-sessions.diff`, one line) the case passed: the count, with a declared and with a
  reported identity, ended with status 0 and had opened 2 connections, the start probe's session and one of its
  pool, and none was open when it had returned (`E/06-probe-count-sessions.log`, 6 cases of the suite, none
  failed). The line was taken back: the unit adds no case.
- **It reads what it read.** `EmbeddingChangeCount.scala` and the modules of the unit's shared parts
  (`EmbeddingSpaceChange`, `PublishedDecisions`, `RevisionContent`, `StoredMessages`, `ProblemPassages`,
  `Models.scala`, `StoredVector`) are the line's files, unchanged by the merge. `main`'s part of
  `IndexCheckpoints.scala` is three comments of the port (`:147-153`, `:232-237`, `:245-247`).
- **The three pins pass unchanged.** No file under `chronicle/server/src/test/pinned/` is changed by the merge.
  `EmbeddingSpaceStartPostgresTest` 28 cases (the start's statement and selection), `EmbeddingSpaceJobTest` 19 (a
  job's attempt, 230 executions), `PublishedDecisionPostgresTest` 18 (a window's decision): none failed, the
  counts of the unit's own last run (`u7c-build-log.md`). `EmbeddingChangeCountTest` 23 and
  `EmbeddingProfileIdsTest` 5: none failed.

### 4. Migrations: holds as the coordinator ruled it; the brief's wording does not

- **The order.** The brief says "applied in the order of its number, 040 and 041 after `main`'s". A start applies
  its migrations in the order of their numbers on neither side. On `main` and on the line alike the first
  transaction applies the migrations up to 033, all but 017 (`PostgresLifecycle.scala:310-325`), then 037 to 040
  (`:326-331`), and only then, after the ledger's record and the registration of the profiles, 034 (`:354`) and
  036 (`:382`, `wordLists`), and the last phase applies 017 (`:407`). The merge keeps each side's order: 041
  directly after 040 (`:332`), as on the line; 035 directly after 034 (`:356`, `moveTokens`), as on `main`. So
  035 runs after 041. **The coordinator ruled** that the brief's sentence was written wrongly and that this
  reading is the ruling.
- **The two are independent.** `041_model_readings.sql` names its three tables and the ledger of migrations;
  `035_shared_tokens.sql` names `ch_tokens`, `ponygirls_account_tokens` and that ledger;
  `040_embedding_space_change.sql` names its two tables, `ch_jobs` and that ledger. The ledger is the only
  relation that two of them name, and each inserts its own row there. No statement of one names a relation of
  another.
- **Every migration of both sides is applied.** The 37 files of `chronicle/migrations` are the 37 that
  `PostgresLifecycle.scala` names, and the ledger of a new database has both sides' rows (section 5).
- **`native-image.properties`** lists every resource that either side lists (section 2); `NativeResourcesTest`
  passes.
- **V3's case that 041 equals the shared definition** passes: `ModelReadingsMigrationTest`, 2 cases.

### 5. The storage ports: holds

- **The three units add no member to a storage port and implement none.** The line's part of the server's main
  sources changes three abstract members, none of a storage port: `McpTestModel.complete`, the inner
  `PublishedDecisions.Reader` and the new `ModelCall`. The gate and the adoption are members of `PostgresLifecycle`;
  the count is reached through `PostgresLifecycle.Command` alone; the readings are `ModelMeasurements` over
  `Database`, bound in `ChroniclePlugin` alone. So `main`'s storage on ClickHouse (`chronicle.storage.clickhouse`)
  and its memory model needed no change, and none was made.
- **Where the units use what `main` changed, they use it as `main`'s code does.** The Models route asks for its
  reader with `accountBoundary` and `auth.browser` (`Http.scala:188`, `:203`), the entry that `main`'s account routes
  call (`Http.scala:212-245`) and that `main` moved behind `Credentials` (`Auth.scala:225`). The five fixtures of
  the test tree that build an `Http` have `main`'s `RawStream` and `Application` and the line's Models mount
  (sections 2 and 3). The units' suites build a `PostgresArchive` through the two constructors that `main` kept
  (`Database.scala:292-293`). The graph binds `main`'s `RawStore` and `Auth` and the line's Models view side by
  side (`ChroniclePlugin.scala:14-32`).
- **Chronicle on ClickHouse has no Models view and no count.** No file under
  `chronicle/server/src/main/scala/chronicle/storage/` names `ModelsMount`, `ModelMeasurements`, `ServingModels`,
  `EmbeddingChangeCount`, a ledger of manifests or an adoption; `ChroniclePlugin` is the only graph and is
  PostgreSQL's, and `Main` names no other.

### 6. No assertion of an existing case changes: holds, with the one listed change

Section 5.

### 7. The operations text: no sentence was changed; four places are not true of the merged tree

Read once through in the merged file: "The shared account tables" to "Tokens on the shared account tables
(migration 035)" (`chronicle/docs/operations.md:481-816`, `main`'s part), "The embedding identity (migration 037)"
(`:1533-1568`), "A change of the embedding model (migration 040)" with "The count before a change" (`:1570-2529`)
and "The Models view (migration 041)" (`:2531-2744`); and the line's paragraph of "Deployment" (`:88-93`). Both
sides' sections are whole: the two sides wrote in different places (section 4).

`main` changed no sentence of the operations text for its correction of what a start reads: the text never said
on which connection the saved adoption is read. The sentences that say what a start reads, and when, are true of
the merged tree:

- `:1544`, "Before anything is built, a start with a reported block reads the manifest it adopted last from the
  database, then asks the server what it serves (one request, at most 10 seconds, no transaction open)": so
  `Main.scala:143` and `EmbeddingIdentity.scala:187-190`, with the connection closed before the service is asked.
- `:1555`, "A declared block is decided and recorded the same way (its start reads the ledger before it is built,
  too)": `Main.scala:136-140`.
- `:1663-1665` (the line's), the count "reads the configuration file and resolves the embedding identity as
  `migrate` and `reseed-claim-order` do": `Main.scala:48`, the same call.
- `:1917` (the line's), the count ran "on one connection at a time": the wait's connection is closed before the
  command's pool opens one.
- `:1679-1681` (the line's), a start takes "the table of the generations before the table of the users"
  (`chronicle/migrations/008_problem_passages.sql:1`, `009_transient_security_epoch.sql:22`): `main` changed
  neither file, and its three changed migrations (001, 005, 030) name `ch_tokens` alone.
- `:2514`, a start that the database does not admit ends in the stage `database-wait`: `Main.scala:107`.
- `:2519-2526` (the line's), the refused start of the gate ends "before the start has changed anything": point 1.
- `:2551-2552` (the line's), "The loop begins when the archive's start of the process has succeeded, before the
  server listens": `Main.scala:171`, `:207`.
- `:300`, "The server holds one connection pool": true again of a start, which on the line also opened a pool of
  its own for the read of the saved adoption.

Four places of the operations text are not true of the merged tree, and **this unit changed none of them**. Its
own reading found the first and the last of the table, and at first took the first for `main`'s own text, which
it is not. Review 1 (`E/review-1.md`) found `:1590-1591` and `:683-688`, and the coordinator, reading the review,
`:2370`. None of them says in which stage or on which connection a start reads.

| Place | It says | Whose text | What makes it untrue |
|---|---|---|---|
| `:2528` | "Chronicle's storage on ClickHouse retargets nobody: it has no publications, and a start there leaves an owner of another embedding space as it is" | the campaign's (`e9f3ecfff`, unit U7), on `main` since an earlier landing | `main`'s landing: that storage has publications now (`chronicle/README.md`, "Storage on ClickHouse", slice A3). It still retargets nobody (`ClickHouseStorage.scala:260`), and the line's sentence after it, "It has no Models view either", is true. This is point 7's own case: a sentence of one side that the other's change makes false |
| `:1590-1591` and `:2370` | "nothing warns before the start: the `embedding` block is read, and the embedding server is asked, by a start alone"; "Nothing warns before the start: the edit is in a file that only a start reads" | the campaign's (`e9f3ecfff`) | the line's own count (U7c), which reads the block and asks a reported block's server before a start (`:1663-1665`), as `reseed-claim-order` did before it: so on the line before the merge |
| `:683-688` | "A start states no isolation level for its transactions", and what a default of repeatable read then does to the two moves | the storage-ports session's (`0eda37b70`, of 2026-12-04) | a start's first transaction sets READ COMMITTED itself (`PostgresLifecycle.scala:303`, since `136ad8894` of 2026-12-05; `:1555` of the same text says so): so on `main`'s head |
| `:810` | "A start that changes nothing sends no more statements than before (80 where it sent 94 with three configured tokens, and 80 without any, as before)" | the storage-ports session's (`3dbdb8022`, of 2026-12-03) | the two numbers are that unit's measurement, on a tree whose start ended at migration 035. `main`'s start has applied 036 to 040 since, and the merged one applies 041 with the gate's one read and the read of the adoption |

The coordinator's classification of review 1 (`E/classification-review-1.md`) says which of them are corrected on
the line before the landing and which are left to the session whose text they are. Nothing of that is on this
branch.

## 7. What was not changed, and why

- The order of a start's migrations (point 4): each side's own.
- The four places of the operations text above (point 7).
- `main`'s case of a one-shot command's sessions names `migrate` and `reseed-claim-order` and not the count's
  command. No case was added: the unit builds nothing. The count's two connections were observed once with a
  line that was taken back (point 3).

## 8. Runs

Inside `nix develop .#chronicle`, one sbt at a time, on one PostgreSQL cluster of the unit's own, made as
`chronicle/scripts/test-postgres.sh` makes one, with the runner's marker, its data and `TMPDIR` under
`/mnt/dev-data/pavel-legacy-rehearsal/l13.395Q/`. Nothing was started at a 1-minute load of 60 or more. Times in
UTC, 2026-12-06. The scripts that made the cluster and ran the suites and the lanes are in `E/scripts/`; the
cluster was stopped, and that directory and the lanes' `TMPDIR` were removed, when the unit ended.

| Log (under `E/`) | Tree | What | Result | Load at its start |
|---|---|---|---|---|
| `01-compile.log` | the merge, before its commit | `Test/compile` of the server: 143 main and 261 test sources | compiled, 76 s; nothing had to be changed for it | 32.07 |
| `02-start-gate-count-pins.log`, 19:59 to 20:02 | `39919293e` | the start's and its sessions' (`PoolWiringTest` 6, `EmbeddingIdentityReadTest` 5, `EmbeddingIdentityStartTest` 15, `ArchiveLifecyclePostgresTest` 17, `SharedTokensMigrationTest` 30, `SharedSessionsMigrationTest` 15, `StartFailureLineTest` 2, `ClaimOrderMigrationTest` 6, `EmbeddingSpaceStartPostgresTest` 28), `StoredVectorFormStartTest` 9, the count's (`EmbeddingChangeCountTest` 23, `EmbeddingProfileIdsTest` 5) and the two other suites of the pins (`EmbeddingSpaceJobTest` 19, `PublishedDecisionPostgresTest` 18; the third is `EmbeddingSpaceStartPostgresTest`) | 14 suites, 198 cases, **1 failed**: the pinned ledger (section 5) | 25.67 |
| `03-models-interlock-fixtures.log`, 20:03 to 20:05 | `39919293e` | V3's (`ModelReadingsMigrationTest` 2, `ModelMarksTest` 8, `ModelMeasurementsTest` 6, `ModelsMountTest` 8, `NativeResourcesTest` 1, `EmbeddingSpaceSearchPostgresTest` 11, `IndexProfilesTest` 6, `StaticHttpTest` 29, `TimingDefaultsTest` 8, `ClaimOrderStartLineTest` 2, `ProviderBackoffConfigTest` 4, `WorkerFailureServeTest` 1, `EmbeddingHoldTest` 4, `InProcessModelAccountingTest` 8, `LoopbackModelAccountingTest` 6, `EmbeddingBlockTest` 15, `McpTestRunsTest` 23, `McpTestLimitsTest` 11, `EmbeddingGuardRequestTest` 5), the interlock's (`PostgresAdapterInterlockTest` 6) and the suites of the merged fixtures (`BrowserWebSocketTest` 22, `MessageContextHttpTest` 8, `StoreFailureHttpPostgresTest` 5, `StoreFailureHttpMemoryTest` 5, `VersionedSearchTest` 1) | 25 suites, 205 cases, none failed | 45.35 |
| `04-test-fast.log`, 20:06 to 20:09 | `39919293e` | `bash chronicle/scripts/test-fast.sh` | 89 suites, 1,083 cases, none failed, none ignored | 28.62 |
| `05-ledger-pin-with-41.log`, 20:10 to 20:11 | `35118d2a5` | `SharedTokensMigrationTest` with the changed pin | 30 cases, none failed | 49.19 |
| `06-probe-count-sessions.log`, 20:14 to 20:15 | `35118d2a5` with one line of `E/06-probe-count-sessions.diff`, taken back afterwards | `PoolWiringTest` with the count's command in the list of the one-shot commands | 6 cases, none failed | 51.51 |

| `07-lane-backend.out` with `07-lane-backend.backend.log`, 20:21:21 to 20:31:20 | `13027d473`, clean | `chronicle/scripts/test.sh backend`, once, on the coordinator's word | PASS, 590 s: 16 groups, 273 suites, 3,150 cases, none failed, none ignored | 33.89 |
| `08-lane-clickhouse.out` with `08-lane-clickhouse.clickhouse.log`, 20:32:05 to 20:56:47 | `13027d473`, clean | `chronicle/scripts/test.sh clickhouse`, once, on the coordinator's word | PASS, 1,475 s: 6 groups, 50 suites, 502 cases, no failure, error or skip | 52.83 |

Before each lane three readings held: no whole lane of this user ran, no native build of this user ran, and the
1-minute load was below 60 (`E/07-lane-backend.out.gate`, `E/08-lane-clickhouse.out.gate`; the first lane waited
120 s for another unit's lane to end). `TMPDIR` was `/mnt/dev-data/pavel-legacy-rehearsal/l13t`. No case failed
by a time bound, and nothing was run alone or again.

Against the line's own backend lane before the merge (`3f487515c`: 265 suites, 2,970 cases, none failed;
`.local/embedding-models-20261205/evidence/verify/landing13/line-lane-3f487515c.backend.log`) the merged lane has
180 cases more, all of them `main`'s. Eight suites are new (`CredentialsDummyTest` 16, `CredentialsPostgresTest`
13, `EmbeddingIdentityReadTest` 5, `OwnerMutationsDummyTest` 25, `OwnerMutationsPostgresTest` 21,
`RawStoreDummyTest` 14, `RawStorePostgresTest` 14, `SharedTokensMigrationTest` 30: 138 cases), and twelve have
more cases, 42 together (`AccessEpochsDummyTest` and `AccessEpochsPostgresTest` 13 for 8,
`AccountHttpCharacterisationTest` 22 for 20, `AccountHttpTest` 19 for 15, `ArchiveLifecycleDummyTest` and
`ArchiveLifecyclePostgresTest` 17 for 11, `DummyRunAuthorizationTest` 12 for 9, `JobOperationsHttpTest` 13 for 10,
`PoolWiringTest` 6 for 4, `SharedSessionsMigrationTest` 15 for 12, `StaticTokenTest` 8 for 6,
`TokenVisibilityTest` 5 for 4). No suite of the line's lane is missing, and none has fewer cases.

Two starts of the unit's own that ran nothing: the first compile was ended with the shell that had started it
(`00-compile-killed-with-its-shell.log`), and `test-fast.sh` was first called as a program, which it is not
(`04a-test-fast-not-started-exit126.log`).

The web side was not run: the merge changed no file under `chronicle/web` or `shared/models-web` (`main`'s part
there is empty).

## 9. What was not verified

- A native build, a Nix check and `scripts/verify`: the landing's verification. With them the native check of the
  Models view, `chronicle-models-e2e`.
- `main` as it moved after `e4c62f563` (`d4a5b26e5` at 20:16 UTC, five files under `nix/`): by the coordinator's
  word it is not merged here.
- No case of the tree counts the sessions of the count's command: they are shown by its code and by the one
  observation of point 3.
- "The interlock's" of the brief's list of suites was taken to be `PostgresAdapterInterlockTest`, the suite of the
  fixtures' interlock, whose file the merge resolved a conflict in. The interlock of the native check's script
  (`chronicle/scripts/models-e2e-interlock.sh`) is a step of the Nix check `chronicle-models-e2e` and was not run;
  the merge changed neither that script nor the one it guards.
