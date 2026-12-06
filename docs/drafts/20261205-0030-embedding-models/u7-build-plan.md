# Unit U7: build plan (part A, 2026-12-05)

The plan of the unit that builds `docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md` (requirements
U7.R1 to U7.R31; its section 15 is not built). Written on `agent/em-u7` at `3cc4aac6f`: the campaign's line with E2
merged at `aa1592121`. No production code and no test was written for it.

- **Read in full:** the unit's brief, the campaign's rules, the specification (15 to know what is left out), and
  of its experiments `README.md`, `retarget.sql`, `decision-read.sql`, `published-chain.sql`, `refusal.sql` and
  `u7-tables.sql`. Their fixtures and outputs were not read.
- **Read in the tree:** the production files that section 1 names, whole or in the parts cited; the ports of the
  three stores; the two test adapters and the memory model in part; of the suites of section 6 the places that
  this plan cites. The rest of those suites was searched, not read.
- **Not run:** no suite, no sbt, no database. Whether this branch's baseline passes is not known; slice 1 begins
  with it. One throwaway script compared the specification's citations with the tree (D1); it is deleted.

Labels: **[O]** observed in this tree, with file and line at `3cc4aac6f`; **[I]** inferred from what was read;
**[N]** not established. Names of new things are proposals.

## 1. Slices

Run inside `nix develop .#chronicle`, one sbt at a time. **suites(…)** is `chronicle/scripts/sbt.sh 'testOnly …'`
with `CHRONICLE_TEST_JDBC` on a cluster that the run makes and removes (as `chronicle/scripts/test-postgres.sh:17-44`
makes one) and `CHRONICLE_REQUIRE_POSTGRES=1`. **backend** is `chronicle/scripts/test.sh backend`. Sizes are
lines, main / test tree, estimated.

| | Slice | Closes | Size | Run at its end |
|---|---|---|---|---|
| S1 | The migration and the index of the configured dimensions | U7.R31 (tables), U7.R7, U7.R29 | 110 / 250 | first **backend** on the untouched tree (baseline); then suites(`EmbeddingSpaceStartPostgresTest`, `EpochSchemaTest`, `EmbeddingPartRetirementTest`, `NativeResourcesTest`, `EmbeddingIdentityStartTest`) |
| S2 | The key by values, a verified decision, the read of a reference | U7.R10 (verified), U7.R12, the key of U7.R27 | 130 / 300 | suites(the legs of `IndexCheckpointsContract`, `WindowReuseContract`, `EmbeddingPartRetirementContract`) |
| S3 | The start retargets | U7.R1 to U7.R6, U7.R8, U7.R30 (rows) | 260 / 1,300 | suites(the two new start suites, the eight it extends and `ClaimOrderMigrationTest`); **backend** |
| S4 | The read of a window's decision | U7.R9, U7.R10, U7.R11, U7.R31 (rollback, at the port) | 300 / 1,500 | suites(the legs of `PublishedDecisionContract`, `WindowReuseContract`, `IndexCheckpointsContract`) |
| S5 | The job: reuse or fail | U7.R13, U7.R14, U7.R16 to U7.R18, U7.R30 (job), U7.R31 (rollback, at the worker) | 150 / 1,100 | suites(`EmbeddingSpaceJobTest`, the six it extends, the five of D10); **backend** |
| S6 | Search during the change | U7.R19 to U7.R23 | 120 / 900 | suites(the legs of `EmbeddingSpaceSearchContract` and `SearchIndexContract`, `ArchiveSearchTest`, `OwnerProfilesTest`, `EmbeddingHoldTest`, `EmbeddingIdentityStartTest`); **backend** |
| S7 | A change after a change, a return, the reseed | U7.R24, U7.R15 | 25 / 500 | suites(`ClaimOrderMigrationTest`, the start and the job suites) |
| S8 | Texts | U7.R25, U7.R28, the comments of U7.R27 | 300 of text | **backend** and `test.sh clickhouse` (the README's leg tables, D5); the final tree for the coordinator's `scripts/verify chronicle` |
| S9 | The measurement | U7.R26 | a script, a report | on the coordinator's word (D16) |

**S1.** New: `chronicle/migrations/040_embedding_space_change.sql` (section 2), `StoredVector.scala`. Changed:
`PostgresLifecycle.scala` (the file after 039, `:178`; a gate beside the two at `:158-159`; the statement of
`:183-184` under it; one more constructor parameter in the file's style, `:47-51`), `Database.scala`
(`startupSearchIndexBytes` beside `:71` and `:86`), `native-image.properties`.
*Owner:* `StoredVector` is a module of its own and no value of `PostgresLifecycle`, its one caller in U7: its
later readers are the statements of U7.R29's table in four other files. In U7 the index statement and the
refusal's command take the name and the definition from it, and no statement's text changes.
*Cases:* U7.R7's five; U7.R31's two tables, a second start, a purge (its row written by SQL until S3). The
refusal's "no moved target and no record" can be asserted only from S3 on, where the case is completed.

**S2.** Changed: `IndexCheckpoints.scala` (`key` takes run, profile, binding and digest, `:97-99`; the key keeps
its input, D6; `referenced`'s third check, `:121`, D7; the comments `:10-17`, `:191-195`). New:
`PublishedDecisions.scala`, at first the guard (a second distinct space of the claim's annotation identity is
registered) and `verified` (U7.R10's three conditions). Memory: `MemoryPublications.scala:44-49`.
*Owner:* the rule is a module of its own and not more of `object IndexCheckpoints`. Under the guard the read is to
be "the code of the release before U7" (U7.R11, U7.R27): `read`, `reusable` and `reuse` (`:124-180`) stay as they
are and are called unchanged, and everything that reads another run by U7.R10 stands apart from them.
*Cases:* **N22**; `K` computed both ways on one fixture (U7.R10); U7.R12's two cases that fail `internal`. Their
states are written by SQL in the PostgreSQL leg, with a second profile that the fixture registers: no start makes
them before S3, and the order is still right because S3 and S4 both call what S2 builds.

**S3.** New: `EmbeddingSpaceChange.scala` (the selection of U7.R1, the two locks, the one statement, the record
and its line, the code `embedding-space-superseded`). Changed: `PostgresLifecycle.scala` (the call between `:216`
and `:218`; the latest record read in the first phase and told at `:232`; the header's paragraph `:40-46`),
`EmbeddingIdentity.scala` (comments `:58-75`, `:90-92`: what the second line counts now), `ArchiveLifecycle.scala`
(`:95-96`). Test tree: the memory lifecycle (`ArchiveContract.scala:845-897`), `ContractStore` (D4, and the
continuation rows and records as a case reads them), `PostgresAdapter.scala` (the reset of D2),
`ClickHouseAdapter.scala` (`NotBuilt`).
*Owner:* not `PostgresLifecycle.start`, which sequences some thirty steps: the statement is forty lines that a
reviewer reads against U7.R6's list, and its selection is what the unit of 15.1 will read. Not `EmbeddingLedger`,
whose comment makes it a record of what the index was opened under and "never" of what an owner targets. Not
`OwnerProfileSwitch` or `ReindexCohort`, which are an owner's confirmed operations.
*Cases:* **N30**; then U7.R1 to U7.R6, U7.R8, U7.R30 (rows), U7.R31 (a purge, real rows), and of 7.1 and 7.2
what a start alone shows. New `EmbeddingSpaceStartContract` (memory, PostgreSQL) and more of
`EmbeddingSpaceStartPostgresTest`; extended `EmbeddingIdentityStartTest`, `ClaimOrderAuthorityTest`,
`EmbeddingPartRetirementTest`, `RetryFailedJobsTest`, `ReindexCohortTest`, `OwnerProfileSwitchHttpTest`,
`StagedGenerationTest`, `OwnerProfilesTest`; rewritten: D3.
*Not complete alone:* a job that this start queues still runs as an ordinary job and would ask the annotation
model until S5, and N28 needs S6. **S3 to S5 are one behaviour: the branch is not offered for landing between
them.** The order is right because every later suite needs a job of another space at a published head, and only
U7.R5 makes one; the cases of S3 itself need no job to run.

**S4.** Changed: `IndexCheckpoints.scala` (the port: the read of a decision with its answer, the read of what is
published for U7.R13, the comment `:71-88`), `PublishedDecisions.scala` (the chain of U7.R9, ways (a) and (b),
the runs that a run continues, the lookup over the identity's profiles, the order of U7.R11, the reference),
`Database.scala` (beside `:664-669`), `storage/clickhouse/UnbuiltPorts.scala` (D5). Test tree:
`MemoryPublications.scala`, and the three forwarding doubles (`FailingStores.scala:78`,
`ContextWorkerRecoveryTest.scala:23`, `PassageWorkerTest.scala:21`). The worker does not call the read yet.
*Cases:* **N1 to N10, N20, N21, N23 to N27, N29**, at the port; then U7.R9 and U7.R10 (a lineage of three
versions; a generation without a lineage), U7.R11 (the order; a job of its publication's own profile), U7.R12's
first case, U7.R31's rollback case with the earlier release's statement kept as text in the suite. New
`PublishedDecisionContract` (memory, PostgreSQL; D11); extended `WindowReuseTest`, `IndexCheckpointsTest`.

**S5.** Changed: `Models.scala` (`Windows.decision`, `:278-285`; `indexWindows`, `:595-618`: what is published read
once an attempt, the flag for each window, the line, the failure; the comments `:261-262`, `:590-594`),
`FailureRecord.scala:18`. Test tree: the doubles and lists of D10.
*Owner:* whether a window is of published content is a function of the value that the port's read answers, not
of the worker's loop: the worker, the memory model and later the unit of 15.1 ask the one function.
*Cases:* **N1 to N6, N8 to N10, N20, N21, N27 and N29 at the job; N7, N11, N12**; then U7.R13, U7.R14, U7.R16,
U7.R17, U7.R18, U7.R30 (job), U7.R31 (the annotator is asked and nothing is recorded). New `EmbeddingSpaceJobTest`;
extended `ReindexCohortTest`, `EmbeddingPartRetirementTest`, `IncrementalPublicationDifferentialTest`,
`VectorRetentionTest`, `WindowReuseTest`, `FailureRecordTest`. Every case of `WindowReuseContract` unchanged.

**S6.** Changed: `IndexProfiles.scala:92-95` (the statement of U7.R19), `Search.scala` (`:78-80`; the read of
U7.R23 on `SearchIndex`, implemented by `PostgresSearch`), `Application.scala:135-141` (the text of U7.R22),
`MemorySearch.scala:77-84`. No statement of U7.R21 changes.
*Owner:* the statement stays in `IndexProfiles.semantic`, where today's third check is; U7.R23's read calls it.
*Cases:* **N13 to N19, N28**; then the two numbers at three moments, the three wires, U7.R23. New
`EmbeddingSpaceSearchContract` (memory, PostgreSQL); extended `ArchiveSearchTest`; rewritten: D3.

**S7.** Changed: `ClaimOrderSeed.scala:11-13` and the memory's `bulkWork` (D12). *Cases:* U7.R15; U7.R24 with
jobs (through two links; a return through one job twice); U7.R14's chain of a session that changed twice.

**S8.** `chronicle/docs/operations.md`: the section "A change of the embedding model" with the heading of the
preconditions; under "Models" the paragraphs of U7.R25; `:1241`, `:1258`, `:1352`; the paragraph on a start beside
a serving process, `:531`. `CONTRACT.md:135` (the refusal's text, the two job errors), `README.md:852-858`, the
leg tables (D5), and D15 if ruled.

## 2. The migration (U7.R31)

- **040**: `chronicle/migrations/040_embedding_space_change.sql` holds the two tables of `experiments/u7-tables.sql`
  as they stand there (`ch_run_continuations`, `ch_embedding_space_changes`) and the ledger's row 40. DDL only,
  idempotent, no script of removal. [O] No local branch holds a migration 040 or later; 21 other local branches
  hold a `035_shared_tokens.sql`. The native server reads migrations by name: the file joins the selector of
  `native-image.properties`, which `NativeResourcesTest` holds.
- **The start's first transaction** [O] `PostgresLifecycle.scala`: READ COMMITTED `:156`; the start lock `:157`;
  the two index gates `:158-159`, and with them U7.R7's read (D8); the migration files `:160-178`, then **040**;
  the fill and the superseded partials `:180-182`; the index of the dimensions `:183-184`; the ledger's record
  `:186`; the profiles `:188`; users, accounts, 034, the word lists, tokens `:189-215`; a target for every user
  `:216`; **the retargeting**; the count of the owners left on another space `:218-221`; commit. Then the backfill
  `:224`, the last phase `:225-230`, and the lines `:231-232`, U7.R8's among them.
- The foreign key asks for `ch_jobs`, which the start holds from migration 003 on [I, the specification's; not run].
- **The claim, checked against this plan** [I]. With no second space of an annotation identity registered: a start
  selects no owner (U7.R1 needs two spaces), so both tables stay empty; the read of a decision and of a reference
  is `IndexCheckpoints.read` and `reuse`, called unchanged (the reason for S2's separate module); the two new job
  codes, the third class of U7.R15 and the record each need a second space. An earlier release then meets two
  tables that it never names, a cascade from `ch_jobs` that the database runs for it, and a row 40 that no start
  reads ([O] the server and its migration files read that ledger by single numbers, 2, 3, 6, 17, 33, 34 and 36,
  and never its highest). The case of U7.R31 holds it (S4, S5). The claim needs a database with one registered
  space, which the suites do not have by themselves (D2).

## 3. The one-way step

- **The statement:** the third statement of the retargeting in `EmbeddingSpaceChange` (S3), at the commit of the
  start's first transaction. It moves targets whose earlier value no row keeps, gives the jobs that it ends and
  those failed at their source's head another run, and queues jobs that an earlier release would annotate. The
  registration of the second space (`PostgresLifecycle.scala:188`, existing code) commits with it. Not one-way: S1, S2.
- **The other entry.** On a database that holds a second space of an annotation identity before U7, and where
  the first start of U7 selects no owner, nothing retargets: the first write that an earlier release cannot read
  is then the first reference that a job records at steps 2 to 4 of U7.R11 (`PublishedDecisions`, S4, called by
  the worker from S5). The statement of the specification's 3.2 tells an operator which database this is.
- **The test:** U7.R2's second case in `EmbeddingSpaceStartPostgresTest` (S3). A start fails after the
  retargeting's statements and inside the first transaction (a deferred constraint trigger of the fixture fails
  the commit); the targets, the jobs, the continuation rows, the record, the registry and the ledger are compared
  row by row with what they were; the start made again retargets. Beside it U7.R7's first case (S1, completed in
  S3). Mutations T11 and T14.
- **The operator's text** (S8): `chronicle/docs/operations.md`, section "A change of the embedding model",
  heading "The preconditions of performing a change", point 2: a backup of the database, with the three
  consequences of 3.2 and the statement that tells whether a database has passed the step; and U7.R25's paragraph.

## 4. Where the code and the specification differ today

Sixteen. The three that matter most are **D2**, **D10** and **D3**; D4 and D5 decide the shape of the test tree.

| | Place | Found | Proposed |
|---|---|---|---|
| D1 | the citations of sections 0 to 14 | [O] 341 distinct citations (437 uses), each read at its cited commit and looked for in the tree. 174 stand at the cited lines. 144 have the cited text at other lines (`Database.scala` +4 to +29, `Models.scala` +36 to +45, `IndexCheckpoints.scala` +13 to +16, `PassageStorage.scala` +48 to +94, `PostgresLifecycle.scala` +2 to +46, `Core.scala` +1, +102 and +142, `Main.scala` −3; `U6:PostgresLifecycle.scala` +15 to +18, `main:` +1, `E1:` +12; `E2:PassageStorage.scala` +54). 15 have changed text, each by U6, E1 or E2 after the cited commit: `Main.scala:23-26`; `IndexCheckpoints.scala:60-74`, `:158-161`; `Models.scala:558-581`, `:567-568`, `:591-594`; `Database.scala:895-899`; five of `E2:PassageStorage.scala` (the units as E2.R18 left them, now `:67-77`, `:469-517`); three whole ranges with a line added. 8 were resolved by hand (`:882` and `:884` of 5.2 are `Database.scala`, now `:902`, `:904`). No cited mechanism is gone. | A citation is read by its text. The worker's lines of U7.R26 are `Models.scala:604-605` and `:624-627` and no longer name `reusedEmbeddingParts`. |
| **D2** | `PostgresAdapter.scala:21-34`; `project/TestGroups.scala:13-36` | [O] The PostgreSQL fixtures keep `ch_index_profiles` and `ch_embedding_spaces` from case to case and from suite to suite of a group's database, by design; which suites share a database varies with the number of groups and a seed. Existing suites register a second space of the fixtures' annotation identity and leave it (`IndexProgressTest.scala:30-32`, `PostgresBehaviorTest.scala:113-114`, `OwnerProfilesTest.scala:194`, `EmbeddingIdentityFixtures.scala:37`), two of them with an owner's target on it. [I] So the guard of U7.R11, U7.R12 and U7.R31 is false for whatever runs later there; the next case's start (every case starts its database) retargets that owner and leaves a record; and every later start tells U7.R8's line, also to cases that assert a start's exact lines (`ClaimOrderMigrationTest.scala:174`, `EmbeddingIdentityStartTest.scala:229-237`). | One fixture function, called by the adapter's reset and by the suites that have a reset of their own: it deletes the records and every profile and space but the configuration's own. It changes a shared fixture's stated contract: the coordinator's word is asked. The root build is not touched (an isolated suite there would put the unit under `verify all`). |
| **D3** | `EmbeddingIdentityStartTest.scala:141-181`, `:237`, `:282`; `EmbeddingHoldTest.scala:150-158`; `ClaimOrderMigrationTest.scala:168-175` | [O] Beyond the two cases of `OwnerProfilesTest` that the specification names (`:145`, `:184`), these assert what U7 replaces: targets that stay, the refusals of ingest, Activity and retry, today's refusal text, and U6's second line for three owners. [I] `IndexProgressTest.scala:30-34` and `PostgresBehaviorTest.scala:109-123` start under another space and are expected to pass for other reasons. | Rewritten in S3 (the start) and S6 (the refusal); the report of each slice gives every assertion before and after. None is adapted without that line. |
| D4 | `ArchiveContract.scala:24`, `:454-469`, `:577`; `StoreAdapter.scala:328-342`; `PostgresAdapter.scala:79-137` | [O] A contract store has one configuration: its archive, its search and the identity of its lifecycle are built from it, and the memory archive resolves profiles by a catalog given at construction. A start "with what `declared` declares" registers the declared profiles, and no member gives the archive or the search of the process that starts under `declared`. The specification's suites on "the memory model and PostgreSQL" claim jobs and search as that process. | One member of `ContractStore`: the store as the process that starts under `declared` has it, its start made. PostgreSQL: a second store on the same database. Memory: the one archive takes the declaration's catalog as its process's at a start. About 150 lines of the test tree. At the port "the deployment's profile" is `declaration.profiles.preferred`, as the registration and the seeding of targets read it (`PostgresLifecycle.scala:188`, `:216`). |
| D5 | `storage/clickhouse/ChronicleLedger.scala:230`, `:323`; `ArchiveLifecycleTest.scala:336`; `README.md:708-769` | [O] U7.R27 leaves ClickHouse unbuilt, and that store implements `IndexCheckpoints` and has legs of `ArchiveLifecycleContract`, `IndexCheckpointsContract` and `WindowReuseContract` (one case, at the port). | The two new members stand in `UnbuiltPorts` (`NotBuilt`, slice A3, as `publicationParent` is there, with which a worker's job begins); `windowWork` there is not touched; the lifecycle port's comment says that a store without publications retargets nobody; the new contracts have no leg there; the README's leg tables are made again by `clickhouse-legs.py`, which needs one run of `test.sh clickhouse`. |
| D6 | `IndexCheckpoints.scala:12`, `:97-102`; `Models.scala:447`, `:459`, `:609` | [O] U7.R12 gives the read of a run's accepted work the window's input. The port's `checkpoint(claim,key)` has none; 31 call sites build their keys through `IndexCheckpoints.key`, which is given the input. | The key keeps the input it was made from, and no caller changes. Alternative: a parameter on the port's read, at each of its call sites in the worker and in the suites of three stores. |
| D7 | `IndexCheckpoints.scala:121` | [O] Today's third check passes a key without a content key (`forall` over none); U7.R12 words its first way for a key that has one. Only tests build such a key for a decision. | One space: today's expression, unchanged. A second space, stage `Annotation`: a content key equal to the named row's, or U7.R10; else `internal`. Stage `Embedding`: today's. |
| D8 | `PostgresLifecycle.scala:84-89`, `:158-159`, `:183-184` | [O] The two existing gates read before the first migration ("a refused start has taken no table"). The specification leaves the place of U7.R7's read open and has it answer 0 bytes for a table that does not exist. | The read stands with the two gates; the statement stays where it is. "The command in the text is the statement the start runs" is asserted as one name and one definition (`pg_get_indexdef`): the two statements differ by `CONCURRENTLY`. |
| D9 | `experiments/retarget.sql:7-11` | [O] The reference form makes a temporary table at every start, and every case on PostgreSQL starts its database first (`PostgresAdapter.scala:50`). | The owners that step 1 selects and locks are held by the start and given to the two statements after it as a parameter; a start that selects none runs that one statement. The order of the locks and the one statement of step 3 are as specified. |
| **D10** | `IndexCheckpoints.scala:88`; `WindowReuseTest.scala:188-190`; `IndexCheckpointsTest.scala:123`; `EmbeddingPartRetirementTest.scala:318`; `StoreFailureTest.scala:82`; `TransientRecordTest.scala:100` | [O] "`windowWork` stays the read of an embedding part" (U7.R11), and cases of three contracts, their ClickHouse legs and `ClickHouseJobCostsTest` among them, call it with a decision's key and expect today's reuse; `WindowReuseContract` is to hold unchanged. 18 doubles in four suites fail or observe the worker's first read of a window by overriding `windowWork`; `StoreFailureTest` lists the worker's units. | `windowWork` is not changed, for any key. The worker calls the new read for a decision, and one read of what is published at the beginning of phase W. The doubles and the lists gain the two members with the bodies they have; no assertion changes. The caller says "of published content"; the store derives "expected", since it knows the publication's space. The answer carries what U7.R13's line prints. Told to the coordinator by message. |
| D11 | 10.1: "each in `PublishedDecisionContract` unless marked" | [I] The ports and `storePublication` make the states of N1 to N5, N7, N9, N23, N25 to N27 and N29 on both stores, and N6 with the key by values. N8, N10, N20, N21, N24 and the pair of M9 need rows that no port writes: a reference, a lineage row, a continuation row. | Those six are cases of the PostgreSQL leg, written by SQL as N20 says; the memory model implements the rule and runs what the ports make. `EmbeddingSpaceJobTest` gets a memory and a PostgreSQL leg in the same way. Alternative: three planting members on both stores, about 200 lines more. |
| D12 | `ClaimOrderSeed.scala:11-18`; `ArchiveLifecycle.scala:73-75`, `:120-122` | [O] One rule files a job for the reseed and for the start's fill; U7.R15 names the reseed. | The one rule gains the third case, and the port's two sentences follow. The fill runs before the retargeting (`PostgresLifecycle.scala:180`), which sets both values itself. |
| D13 | U7.R22, U7.R23, 6.6 | [I] Terms. The function "beside `Application.embeddingHeld`" is called by both stores' checks. The read of U7.R23 is not said to be refused for `unknown`; only `unauthorized` is named. 6.6 lets a view use the record of U7.R8, and no port reads it. | `Application.embeddingChange(embedded,pending)`. The read answers the three counts whatever `unknown` is. The record stays a row and a line unless a read is ruled (section 5). |
| D14 | `Models.scala:289-300`, `:672`, `:951` | [O] Every failed window logs `window failed …`, every failed job `job failed …`, and its lane then waits `FailureBackoff.production`, 2 s. | U7.R13's line is logged before those two, and all three appear. [I] The sessions of 4.9 cost their lanes at most 2,650 × 2 s, which 8.2 does not list. |
| D15 | `docs/operations.md:1241`, `:1258`, `:1352`; `nix/nixos/chronicle.nix:128`, `:130` | [O] Beyond the sentence that U7.R28 names, two more of the operations text and two option descriptions of the NixOS module say that owners keep their earlier profile until they rebuild. | The operations text in S8. The module's descriptions are outside the texts that U7.R28 lists: edited in S8 if the coordinator says so. |
| D16 | U7.R26 | [N] The embedding service that the rollout will use, the team's `indexing` settings, a place for a cluster of 5.9 million search rows and a GPU are not known to this unit. | S9 waits for them, and the build's report says that U7.R26 is open. |

## 5. What touches other units

- **E2.** U7 adds no statement to the switch or to the retirement. A job of another space publishes a root
  (`Database.scala:749` keeps `p.profile=?`); its switch queues the replaced generation and its lineage
  (`Database.scala:896-900`, `PassageStorage.scala:165-175`); every erasure is `PassageStorage.unserve` (`:67-77`,
  the rule of E2.R18) through `retire` (`Database.scala:921-928`) or the maintenance pass. U7.R17's case asserts
  that the pass logged no warning of E2.R18 and that both queues are empty. [O, 15:37 UTC] `agent/em-e2` is at
  `e21650f57`, ahead of what this branch merged: comment lines of `PassageStorage.scala` and
  `PostgresMaintenance.scala`, `docs/operations.md`, the operator's script, two test files. It is merged here
  before S5 and S8, which touch those files.
- **E1.** U7.R4's "another run" makes the parts of the ended and the failed runs removable by
  `IndexCheckpoints.ended` (`:196-197`) as it is. U7 records no reference to an embedding part and reads none; the
  comment at `:191-195` says "embedding parts" from S2 on. Cases in `EmbeddingPartRetirementTest` (S3, S5, S7).
- **The Models view.** The port is `SearchIndex` (`Search.scala:62`), one read for a reader, proposed
  `embeddingProgress(reader)`: the figures `embedded`, `pending` and `waiting` of U7.R19, `unauthorized` for a
  reader that is no enabled user. No operation of `chronicle/models` and no page. The record of U7.R8 (the time,
  the profile, the space and seven counts) is a row of `ch_embedding_space_changes` and a line of the start; no
  port reads it (D13). [O, 15:37 UTC] `agent/em-v1` at `8aaf5a044` changes `shared/model-http` and
  `shared/retrieval-core` and nothing under `chronicle/`.
- **The ports of section 9.** `IndexCheckpoints` (two members, the key), `ArchiveLifecycle` and `SearchIndex` (a
  comment each, and one member of the second), `FailureRecord.terminal`; the memory model in `ArchiveContract.scala`,
  `MemoryPublications.scala`, `MemorySearch.scala`; ClickHouse as D5. `chronicle/models`, clients, `shared/`: no change.
- **The units after U7.** Each finds one place, and nothing is built for them: the stored form (`StoredVector`,
  the unit of 2-byte vectors), the refusal's text (one function, the fallback's unit), and for the count's unit
  the retargeting's selection and the read's finding, each apart from what it writes.

## 6. Tests and time

- **New:** `EmbeddingSpaceStartContract`, `PublishedDecisionContract`, `EmbeddingSpaceSearchContract` and
  `EmbeddingSpaceJobTest`, each with a memory and a PostgreSQL leg, and `EmbeddingSpaceStartPostgresTest`. The
  memory legs join `scripts/fast-suites.txt`, where `WindowReuseDummyTest` and `SearchIndexDummyTest` are.
- **Extended** (16): `EmbeddingIdentityStartTest`, `EmbeddingHoldTest`, `ClaimOrderMigrationTest`,
  `ClaimOrderAuthorityTest`, `EmbeddingPartRetirementTest`, `RetryFailedJobsTest`, `ReindexCohortTest`,
  `OwnerProfileSwitchHttpTest`, `StagedGenerationTest`, `OwnerProfilesTest`, `IndexCheckpointsTest`,
  `WindowReuseTest`, `IncrementalPublicationDifferentialTest`, `VectorRetentionTest`, `FailureRecordTest`,
  `ArchiveSearchTest`. **Doubles and lists only** (D10): `StoreFailureTest`, `TransientRecordTest`,
  `TransientPublicationTest`, `ProviderHoldTest`, `PoolWiringTest`, `FailingStores`.
- **Time** [O, read from the reports of E2's runs on this host today; nothing was run for this plan].
  `test.sh backend` took 385 to 545 s in seven runs; the run of 14:05 UTC had 247 suites, 2,694 cases and 2,039 s
  of suite time. The 16 extended suites are about 220 s of it: `EmbeddingPartRetirementTest` 35 s,
  `IncrementalPublicationDifferentialTest` 30 s, `EmbeddingIdentityStartTest` 29 s, `WindowReuseTest` 26 s,
  `VectorRetentionTest` 23 s. [I] The new suites drive the worker as `WindowReuseTest` does: 2 to 3 minutes of
  suite time in all. A case in which a job fails takes the fixtures' failure back-off of 10 ms
  (`ModelFixtures.scala:13`) through the constructor; the production value is asserted at `TimingDefaultsTest.scala:22`.
- **On demand** (no part of verify). On every Chronicle landing tree: the native indexing-recovery acceptance
  (`chronicle/tests/indexing-recovery.test.ts`: the worker's loop, and a native start that reads migration 040)
  and leg D of the upload harness. What else guards what U7 changes: `scripts/measure-index-heap.sh` if D6 is
  accepted (the key holds a window's input while the window is indexed; [I] no more than the loop holds today),
  and a run of the native server with a reported identity against the real model server through one change,
  which is owed with a rollout (Q442). Not needed: `scripts/test-ann-budget.sh` (no statement of a leg changes),
  the command-line client's real-server leg and `scripts/test-main-collector.sh` (no wire and no ingest change).

## 7. The mutations of 10.3, by the slice that makes them runnable

| Slice | Entries |
|---|---|
| S1 | T12; control S |
| S2 | M19 (N22), M35 |
| S3 | T1 to T7, T9 to T11, T13 (the row of U7.R5), T14, T15; M23 (no row written) |
| S4 | M1, M2, M5 to M12, M14, M19 (U7.R12's first case), M21, M22, M24 to M28, M30, M32, M34, M36 |
| S5 | control K; M3, M4, M13, M15 to M18, M20; M23 (the run after the statement) |
| S6 | S1 to S11; T13 (N28) |
| S7 | M29; T8 |

## 8. Needed from the coordinator before slice 1

1. The rulings on D2, D4, D5, D10 and D11 (the shared fixtures, the contract store, the ports) and on D6 and D15.
   The other points are carried out as proposed unless told otherwise.
2. E2's last round in `agent/em-u7`, or the word that the unit merges `agent/em-e2` itself, before S5; and the
   number 040 confirmed. Not before slice 1, for S9: the four things of D16.
