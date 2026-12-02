# Chronicle: PostgreSQL integration points, guarantees and a port map

Slice C of `docs/drafts/20261130-1135-storage-ports-plan.md` (step 1 of the ClickHouse programme). Document only: no
code was changed. Written for the engineer who does slice F (the extraction).

## 0. Scope, method, status of the facts

- **Tree.** Commit `cd6fbb31`, branch `agent/chronicle-storage-inventory`, clean tree. Paths without a prefix are under
  `chronicle/server/src/main/scala/chronicle/`; `test/` is `chronicle/server/src/test/scala/chronicle/`; `migrations/`
  is `chronicle/migrations/`; `service-auth/` and `service-runtime/` are
  `shared/service-auth/src/main/scala/ponygirls/auth/` and `shared/service-runtime/src/main/scala/ponygirls/runtime/`.
- **Read in full by the author** (main code): `Database.scala` (the `Database` class and object, `Sql`, `Jobs`,
  `PostgresArchive`), `Auth.scala`, `Uploads.scala`, `PassageStorage.scala`, `ClaimOrder.scala`, `ClaimOrderSeed.scala`,
  `ClaimOrderContract.scala`, `IndexCheckpoints.scala`, `AnnotationAttempts.scala`, `EpochWriter.scala`,
  `RevisionContent.scala`, `EpochMaintenance.scala`, `ArchiveProjection.scala`, `RawStream.scala`, `ReadSources.scala`,
  `ReadMaterialization.scala`, `Search.scala`, `ArchiveIndex.scala`, `SemanticLeg.scala`, `SessionMessageSearch.scala`,
  `MessageContext.scala`, `GenerationRows.scala`, `ExpressionHints.scala`, `IndexProfiles.scala`,
  `ChronicleIndexing.scala`, `OwnerProfileSwitch.scala`, `OwnerReindex.scala`, `ReindexCohort.scala`,
  `RetryFailedJobs.scala`, `StaticTokens.scala`, `CollectorProgress.scala`, `RunAuthorization.scala`,
  `DatabaseResource.scala`, `Application.scala`, `Main.scala`, `plugins/ChroniclePlugin.scala`, and all 29 migration
  files. Read in part: `Core.scala` (the `SessionArchive` trait, `Claim`, the pool's configuration), `Models.scala`
  (the `Worker`'s attempt, lease, hold and failure paths), `Activity.scala` (the trait and the transaction wrappers),
  `ArchiveSearch.scala`, `Http.scala` (call sites into storage and the failure mapping), the shared
  `service-runtime` transaction facade and the `service-auth` ports.
- **Read by five read-only subagents** (test code, all 157 files, 2.4 MB): one row per suite with its store access, raw
  SQL, PostgreSQL-specific assertions, isolation and timing. Their reports are the source of sections 3, 5.3 and 8.2.
  The author checked a sample of their citations by hand; every test citation printed in this document was checked
  by script (next point). The split of the 17 mixed files in 5.3 rests on their per-case reading.
- **Mechanically verified.** Every `file:line` in this document was produced by a script from a text fragment of the
  cited line (main code, migrations, shared code), or checked by the script against a fragment (test code). A
  citation that did not resolve failed the generation of the document. The counts of section 5 come from the
  commands in appendix B.
- **Not done.** Nothing was executed: no test, no build, no query plan. `CONTRACT.md`, `docs/operations.md`, the
  dashboard, collector, CLI, Nix modules and the `scripts/down-*.sql` files were not read. The SQL inside the shared
  building blocks (`ImperativeAccountSql`, `AccountSql`, `IndexingPreferenceSql` beyond what Chronicle composes,
  `CandidateSql`, `JdbcTransactionEngine`) was not inventoried: rule R5 leaves them PostgreSQL.
- **Marking.** "(inferred)" marks a conclusion that no single cited line states; "(not checked)" marks what was not
  looked at. Everything else is a statement about the cited lines.

## 1. How Chronicle reaches PostgreSQL today

Four layers, all in the flat package `chronicle`:

1. **`Database`** (`Database.scala:14`): views over the process's one pool. Each hands a
   `java.sql.Connection` to a callback.

   | View | Definition | Admission | Used by |
   |---|---|---|---|
   | `transaction` | `Database.scala:33` | the view's lane (requests by default) | HTTP, `Application`, `Auth`, `Uploads`, `RawStream`, every read adapter |
   | `transactionWithin(deadline)` | `Database.scala:35` | the lane, one try by a deadline | the failure records `Database.scala:997, 1036` |
   | `extendedTransaction(timeout)` | `Database.scala:34` | the lane, statements up to `timeout` | only through `publication` |
   | `background` | `Database.scala:37` | background permits | the `Worker`'s archive `plugins/ChroniclePlugin.scala:38` |
   | `maintenance` | `Database.scala:40` | publication gate, then background | `EpochMaintenance` `EpochMaintenance.scala:127`; retirement and abandoned staging `Database.scala:766, 962` |
   | `publication` | `Database.scala:43` | publication gate, then background; statements under the publication timeout (default 5 min, at most 1 h: `Core.scala:96, 77`) | staging transactions `Database.scala:747` |
   | `control` | `Database.scala:47` | the reserved renewal permit | lease renewal `Database.scala:734` |

   The publication gate is an in-process semaphore (`Database.scala:191`), as
   are the search-row writers' permits (`Database.scala:221`). The
   engine sets no isolation level, so a transaction is READ COMMITTED unless a callback raises it (the code relies on
   it at `Database.scala:750`).

2. **`Sql`** (`Database.scala:202`): `exec`, `rows`, `one` over a prepared statement; `lock(c,key)` is
   `pg_advisory_xact_lock(hashtextextended(key,0))` (`Database.scala:210`).

3. **SQL modules**: Scala `object`s whose functions take a `Connection` and are composed inside somebody else's
   transaction: `Jobs`, `ClaimOrder`, `ClaimOrderSeed`, `IndexCheckpoints` (companion), `AnnotationAttempts`,
   `AnnotationPartials`, `PassageStorage`, `GenerationRows`, `EpochWriter`, `RevisionContent`, `ArchiveProjection`,
   `OwnerTargets`, `IndexProfiles`, `ChronicleIndexing`, `OwnerProfileSwitch`, `OwnerReindex`, `ReindexCohort`,
   `RetryFailedJobs`, `StaticTokens`, `SecurityEpoch`, `IndexedRead`, `ReadSources`, `ReadMaterialization`,
   `SemanticLeg`, `ArchiveSearchWitnesses`, and the shared `ImperativeAccountSql` and `IndexingPreferenceSql`.

4. **Transaction owners**: the classes that open transactions and mix them with logic: `PostgresArchive`, `Auth`,
   `Uploads`, `RawStream`, `EpochMaintenance`, `PostgresSearch`, `PostgresArchiveIndex`, `PostgresActivity`,
   `PostgresExpressionHintStore`, `PostgresMessageSearch`, `PostgresContextReader`, `PostgresCollectorProgressStore`,
   `PostgresRunAuthorization`, `PostgresOwnerReindex`, `StoredMessages`, and, without any SQL of their own,
   `Application` (5 transactions) and `Main` (3).

Wiring is one distage module, `plugins/ChroniclePlugin.scala`: it binds `Database` from `DatabaseResource`
(`plugins/ChroniclePlugin.scala:12`), binds `SessionArchive`, `SearchIndex`, `ArchiveIndex`,
`ActivityIndex`, `ExpressionHintIndex`, `CollectorProgressStore` and `RunAuthorization` to their PostgreSQL classes, and
makes `Auth`, `Uploads`, `RawStream`, `Application` and `EpochMaintenance` as concrete classes that take `Database`.

**Processes.** `Main` has four modes that open the database (`Main.scala:21, 26, 31`):
`serve`; `serve-standby` ("writable API, no background workers", `Main.scala:47`; the
worker loop is replaced by `IO.never`, `Main.scala:71`); `migrate` (start-up
initialisation alone, on a pool opened on use, `Database.scala:174`);
`reseed-claim-order` ("server stopped"). Every `serve*` start and every `migrate` runs `Database.initialize`: two
transactions that each take the start lock (`Database.scala:88, 138`;
it is transaction-scoped, so it is released at each commit), with the projection backfill between them under a lock
of its own (4.1). The maintenance loop is a dependency of
`RuntimeServices` (`plugins/ChroniclePlugin.scala:68`), so it also
runs in `serve-standby` (inferred from the wiring; not run).

**State that is not in PostgreSQL** (process-local, lost at restart, one copy per process): the MCP run registry
(`McpTestRuns.scala:78`), model telemetry (`ModelTelemetry.scala:154`), the job-operation
budget of tokens (`JobOperations.scala:59`), the message-search cursor key
(`SessionMessageSearch.scala:36`), the sign-in limiter and credential gate
(shared `AccountPlane`), raw-download permits (`RawStream.scala:22`), the publication
gate and the writer permits above. They are not integration points; they matter for 4.9 because each process has its own.

## 2. Integration points by concern

"SQL" is the number of statement call sites in the row's own code (`Sql.exec`, `Sql.rows`, `Sql.one`, `Sql.lock`, and
`prepareStatement`/`createStatement` outside the `Sql` helper; method in 5.1). Statements that a row builds and hands
to a helper of another row are counted where they execute. Table names are without the `ch_` prefix. All 33 files
with SQL and both files with transactions but no SQL are in these tables.

### 2.1 Ingest and revisions

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `PostgresArchive.ingest` | `Database.scala:356-387` | 6 | ingest_receipts, sources, and the rows of the next four lines | `Http`, `POST /api/ingest` (`Http.scala:232`), through `SessionArchive` |
| `EpochWriter` (layout decision, `write`, `head`, `append`, `switched`) | `EpochWriter.scala` | 10 | revisions, epochs, epoch_messages, epoch_raw, epoch_records, epoch_fragments; reads `pg_class` | `PostgresArchive.ingest` (`Database.scala:382, 385`); `Uploads` (`Uploads.scala:146, 204, 281`) |
| `ArchiveProjection` (`persist`, `persistEpoch`, `backfill`) | `ArchiveProjection.scala` | 12 | messages, archive_fragments, revision_info, schema_migrations | `EpochWriter` (`EpochWriter.scala:54, 124`), `Uploads.commit` (`Uploads.scala:277`), start-up (`Database.scala:136`) |
| `Jobs.switched`, `Jobs.supersede`, `Jobs.successorOrder` | `Database.scala:276-335` | 5 of `Jobs`' 9 | jobs, annotation_partials, annotation_active_chains | ingest (`Database.scala:386`), `Uploads.commit` (`Uploads.scala:282`); `supersede` executes an `UPDATE` handed to it from 9 sites of 2.4 and 2.5 |
| `RevisionContent`, `StoredMessages` | `RevisionContent.scala` | 10 | revisions, epochs, epoch_messages, epoch_raw, messages, revision_info | every read adapter, `claimedSnapshot` (`Database.scala:571`), `RawStream`; the `Worker` reads messages through `Claim.messages` (`ClaimedMessages`, `RevisionContent.scala:88`), each read a transaction of its own (`RevisionContent.scala:126`) |

### 2.2 Uploads

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `Uploads` class: `open`, `status`, `part`, `commit`, `abort` | `Uploads.scala:42-286` | 30 | uploads, upload_parts, upload_parents, epochs, epoch_* (through `EpochWriter.append`), sources, revisions, revision_info, archive_fragments, jobs, ingest_receipts | `Http`, the `/api/ingest/uploads` routes (`Http.scala:239, 248, 260, 263, 243`) |
| `Uploads` object: `admitIngest`, `releaseTail`, `sweep`, `live`, `expired` | `Uploads.scala:290-364` | 15 | uploads, epochs, epoch_*, revisions, sources | `PostgresArchive.ingest` (`Database.scala:367`), `EpochMaintenance` (`EpochMaintenance.scala:78`); purge aborts the live attempt itself (`Auth.scala:432`) |

### 2.3 Raw stream

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `RawStream`: `manifest`, `download` (pin, then one transaction per window) | `RawStream.scala` | 5 | sources, revisions, epochs, epoch_raw (and `Auth.currentBrowser`, `PostgresArchive.authorized` on the same connection, `RawStream.scala:55, 56`) | `Http` (`Http.scala:273, 363`). The class also builds the HTTP response and holds the download permits |

### 2.4 Jobs, claims, leases, checkpoints

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `PostgresArchive.claim`, `claimInLane`, `supersedeEndedLeases`, `claimHead`, `claimedSnapshot` | `Database.scala:492-571` | 6 | sources, jobs, owner_targets, users, index_profiles, embedding_spaces, indexing preferences, revisions | the `Worker` (`Models.scala:686`, and `claimInLane` for the waiting order) |
| `ClaimOrder` (the waiting order: eligible pairs, lease-exhausted cleanup, probes) | `ClaimOrder.scala` | 8 | the same | `PostgresArchive.claimInLane` (`Database.scala:504`). It takes a `PostgresArchive`, not a port (`ClaimOrder.scala:111`) |
| Claim authority (`head`, `sourceHead`, `lockJob`, `revisionMatches`, `checkpointAuthority`, `prefixAuthority`) | `Database.scala:579-612` | 4 | sources, jobs, revisions, owner_targets, users, indexing preferences | every fenced operation below |
| `progress`, `defer`, `renew` | `Database.scala:713-731` | 3 | jobs | the `Worker` (renewal fiber: `Models.scala:590`) |
| `fail`, `park`, `holdProvider`, `holdTransient` | `Database.scala:968-1061` | 11 | jobs, annotation_partials | the `Worker`'s failure paths (`Models.scala:626, 658`) |
| Checkpoint and annotation operations of `PostgresArchive` (12 transactions in the cited range; `authorizeModelDispatch` just above it is a 13th) over `IndexCheckpoints`, `AnnotationAttempts`, `AnnotationPartials` | `Database.scala:613-705`; `IndexCheckpoints.scala`; `AnnotationAttempts.scala` | 0 + 10 + 22 | index_checkpoints, index_checkpoint_refs, annotation_attempts, annotation_partials, annotation_active_chains, jobs, generations, reindex_members, staged_generations | the `Worker`'s windows (`Models.scala:204, 212`) through `IndexCheckpoints` |
| `Jobs.retry`, `PostgresArchive.retry` | `Database.scala:288, 1103` | 4 | jobs, sources, annotation_partials | `Auth.mutation`, `RetryJob` (`Auth.scala:428`). `PostgresArchive.retry` has no caller in main code |
| `RetryFailedJobs` (preview, apply) | `RetryFailedJobs.scala` | 8 | jobs, sources, users, a temporary table | `Auth.previewRetryFailed`, `Auth.mutation` (`Auth.scala:301, 422`) |
| `ReindexCohort`, `OwnerReindex`, `PostgresOwnerReindex` | `ReindexCohort.scala`, `OwnerReindex.scala` | 18 + 1 | owner_targets, sources, jobs, reindex_requests, reindex_members, generations, generation_retirements, a temporary table | `Auth.previewOwnerReindex`, `Auth.mutation`, `Auth.reindexStatus` (`Auth.scala:309, 424, 340`); the switch (`Database.scala:949`). `PostgresOwnerReindex` has no caller in main code |
| `OwnerProfileSwitch` | `OwnerProfileSwitch.scala` | 2 | owner_targets, jobs | `Auth` (`Auth.scala:319, 330`) |
| `OwnerTargets`, `IndexProfiles`, `IndexProfileCatalog.register` | `IndexProfiles.scala` | 12 | users, owner_targets, index_profiles, embedding_spaces, sources, generations | ingest, claims, authority, semantic reads, start-up |
| `ChronicleIndexing` (owner eligibility and its epoch) | `ChronicleIndexing.scala` | 1, plus SQL fragments of the shared `IndexingPreferenceSql` | ponygirls_indexing_preferences | claims and authority (`locked`), ingest, every read (`allowsOwnerSql`, `epochOwnerSql` inlined into their statements) |
| `ClaimOrderSeed` (start fill, reseed) | `ClaimOrderSeed.scala` | 5 | jobs, reindex_members, owner_targets, schema_migrations | start-up (`Database.scala:107`), the `reseed-claim-order` command (`Main.scala:29`) |

### 2.5 Publication, generations, retirement

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `PostgresArchive.publishProblems` (P0 `stage`, P1 `writePassages`, P2 `writePieces`, P3 `writeSearchRows`, `switch`), `publicationParent`, `retire` | `Database.scala:739-961` (16 transaction sites: 6 direct, 10 through `staging`) | 16 | staged_generations, generations, chunks, search_chunks, sources, jobs, generation_retirements, generation_lineage, reindex_members, reindex_requests, revisions | the `Worker` (`Models.scala:562, 566`) |
| `PassageStorage` (staging, lineage switch, batches, members, search rows, abandonment, retirement, passage reads) | `PassageStorage.scala` | 69 | generations, staged_generations, lineage_segments, generation_lineage, lineage_tags, lineage_tag_deltas, lineage_retirements, generation_tags, problem_passages, problem_spans, problem_pieces, context_spans, chunks, search_chunks, search_retirements, generation_retirements, index_profiles, epoch_messages | `PostgresArchive` (publication, `discardCheckpoints`, reads), `EpochMaintenance` (sweep and retirement) |
| `GenerationRows` (which rows a generation holds) | `GenerationRows.scala` | 2, plus SQL fragments used by 5 files | generations, lineage_segments, generation_lineage, lineage_tags, generation_tags, revision_info, chunks | search, archive index, hints, passage reads |

### 2.6 Search and reads

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `PostgresArchive` reads: `authorized`, `selectView`, `selectContent`, `info`, `session`, `readSession`, `messages`, `locateMessage`, `raw`, `pageChunks`, `passages`, `passageSpans`, `statuses` | `Database.scala:392-487, 1065-1093` | 14 | sources, users, members, generations, staged_generations, revisions, revision_info, jobs, chunks, epoch_messages, messages | `Application` (`Application.scala:72, 75, 73, 37, 87, 35`). Only `session` is on a trait (`SessionArchive`); `Application` takes the concrete `PostgresArchive` (`Application.scala:6`) |
| `PostgresSearch` (`SearchIndex`): `search`, `searchLegacy`, `facets`, `tags` | `Search.scala` | 4 | search_chunks, chunks, sources, generations, revision_info, lineage tables, index_profiles | `Application` (`Application.scala:102, 86, 58`), MCP tools through `Application.read` |
| `PostgresArchiveIndex` (`ArchiveIndex`): `browse`, `sourceSearch`; `ArchiveSearchWitnesses`, `ArchiveSearchPolicy` | `ArchiveIndex.scala`, `ArchiveSearch.scala` | 9 + 1 | sources, revision_info, owner_targets, generations, jobs, archive_fragments, epoch_fragments, revisions, epochs, search_chunks, a temporary table | `Application` (`Application.scala:22, 70`) |
| `SemanticLeg` (budgets of the vector scan, second pass) | `SemanticLeg.scala` | 6 | session settings only | `PostgresSearch`, `PostgresArchiveIndex` |
| `PostgresMessageSearch` (`MessageSearchReader`) | `SessionMessageSearch.scala` | 2 | epoch_messages or messages, epoch_fragments, epochs | `Application` through `PostgresArchive.searchSessionMessages` |
| `PostgresContextReader` (`ContextReader`) | `MessageContext.scala` | 2 | epoch_messages or messages, revision_info | `Application` through `PostgresArchive.readMessageContext` |
| `PostgresExpressionHintStore` (`ExpressionHintStore`) | `ExpressionHints.scala` | 4 | sources, revision_info, generations, lineage_tags, generation_tags, jobs, collector_progress, users | `Application` through `CorpusExpressionHintIndex` (`Application.scala:25`) |
| `ReadMaterialization`, `ReadSources`, `IndexedRead` (the read envelope: snapshot, byte admission, cursor) | `ReadMaterialization.scala`, `ReadSources.scala` | 6 + 2 | security_epoch; any selected source | every read above; `LiveMcpRunTools` builds the admitted variant (`LiveMcpRunTools.scala:10`) |

### 2.7 Activity and collector progress

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `PostgresActivity` (`ActivityIndex`): `summary`, `jobs`, `claimOrderSummary`, `claimOrderJobs` | `Activity.scala` | 5 | collector_progress, sources, revision_info, generations, jobs, owner_targets, users, indexing preferences | `Application` (`Application.scala:29, 32`) |
| `PostgresCollectorProgressStore` (`CollectorProgressStore`) | `CollectorProgress.scala` | 6 | collector_progress, users | `CollectorProgress` (validation, clock, staleness), called by `Http` and `Application` (`Http.scala:284`) |

### 2.8 Authentication, sessions, tokens, accounts, groups, owner mutations

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `Auth`: password login, browser and bearer resolution, refresh, logout | `Auth.scala:137-224` | 7 | users, sessions, tokens, ponygirls_imperative_users | `Http` on every request (`Http.scala:25, 147, 132, 226`), and `currentBrowser(c,…)` on other classes' connections: `Application` (`Application.scala:24`), `RawStream`, `PostgresRunAuthorization` (`RunAuthorization.scala:27`) |
| `Auth`: token list, account view, mint and revoke, groups, receipts | `Auth.scala:231-295` | 16 | tokens, users, groups, members, invites, mutations | `Http` account routes (`Http.scala:195, 203`), `Application` (`Application.scala:40, 41, 42`) |
| `Auth`: previews and the profile switch | `Auth.scala:296-338` | 1 | through 2.4 | `Application`, `Http` (`Http.scala:214`) |
| `Auth.receipted`, `withMutationReceipt`, `mutationResult`, `mutation` (13 operations: tokens, groups, invitations, `RetryJob`, `ApplyRetryFailed`, `ApplyOwnerReindex`, `Purge`, `Logout`) | `Auth.scala:345-436` | 28 | mutations, tokens, users, groups, members, invites, uploads, sources, chunks, generations, jobs, revisions, sessions | `Application` (every operation that is not a read: `Application.scala:46`), `Http` job operations (`Http.scala:326`) |
| `AccountStore` (Chronicle's side of the shared imperative-account core: `AccountSessions`, `IdentityHistory`) and the bridges `Auth.imperative`, `Auth.indexing` | `Auth.scala:59-106`, `Auth.scala:190, 193` | 15 | users, sessions, owner_targets; the shared tables through `ImperativeAccountSql`, `IndexingPreferenceSql` | the shared account plane (`ImperativeAccountApi`, the indexing account routes), handed over by `Http` (`Http.scala:172, 169`) |
| `StaticTokens.reconcile` | `StaticTokens.scala` | 8 | tokens | start-up (`Database.scala:132`) |

### 2.9 MCP runs

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `PostgresRunAuthorization` (`RunAuthorization`), `SecurityEpoch` | `RunAuthorization.scala` | 1 | security_epoch, sessions, users | `McpTestRuns` (`McpTestRuns.scala:108` and four `verify` sites); `Application.contextReadAccess` reads the epoch itself (`Application.scala:50`). The runs themselves are in memory (section 1) |

### 2.10 Maintenance, migrations, start-up, wiring

| Integration point | Where | SQL | Tables | Business logic that calls it |
|---|---|---|---|---|
| `EpochMaintenance` (prune candidates, delete purged epochs, sweep uploads, retire old attempts, merge the trigram pending list, sweep staged generations, retire generations) | `EpochMaintenance.scala` (16 transaction sites) | 12 | epochs, epoch_fragments, epoch_*, sources, uploads, upload_parts, upload_parents, and 2.5's retirement tables | its own fiber, every 60 s (`EpochMaintenance.scala:93`); the loop, the scheduling and the SQL are one class |
| `Database.initialize`: the migrations, start-up guards, user and session reconciliation, owner-target seeding, HNSW index creation, in two transactions with the projection backfill between them (4.1) | `Database.scala:85-143` and 29 files in `chronicle/migrations` | 16 + 1 | every table; `pg_constraint`, `pg_index` | `Main` at every start and `migrate` (`Main.scala:63`) |
| `Database` object: account diagnostics | `Database.scala:157, 158` | 2 | ponygirls_imperative_users | `Main.reportAccounts` (`Main.scala:73`) |
| `Application`: 5 transactions, no SQL of its own | `Application.scala:24, 34, 50, 53, 80` | 0 | security_epoch, sessions, users | it is the business logic: it opens transactions on `Database` to run other classes' SQL |
| `Main`: 3 transactions, no SQL of its own | `Main.scala:29, 73, 76` | 0 | — | — |

Since slice F4 the first two rows are behind ports: the statements of `EpochMaintenance` are `PostgresMaintenance`'s
(`StorageMaintenance`), and `EpochMaintenance` keeps the loop, the interval and the logging; the start of
`Database.initialize`, the reseed and the two diagnostics are `PostgresLifecycle`'s (`ArchiveLifecycle`), and
`Database.initialize` remains as the fixtures' entry to that start. `Application` opens two transactions, the
credential ones; its three epoch transactions are `PostgresEpochs`' (`AccessEpochs`). `Main` opens none.

Two predicates exist twice, once in Scala and once as SQL text in a domain file: the agent kind
(`ArchiveExpression.scala:17, 19`) and the
recorded yolo profile (`RecordedYoloProfile.scala:5, 10`). The
visibility rule (owner and reader enabled, same owner or a shared group, not purged) exists once, as SQL text that
eight other classes splice into their statements (`Database.scala:350`).

## 3. Coverage today

Counts are test definitions in source (`test("…")`, method in 5.3). "Both" means an abstract suite with an in-memory
leg and a PostgreSQL leg; its definitions run once on each. There are 14 such suites with 124 definitions.

### 3.1 Per integration point

| Integration point | Port (trait) | In-memory double | Contract suite on both | PostgreSQL-only suites that cover it |
|---|---|---|---|---|
| Ingest (`PostgresArchive.ingest`, `EpochWriter`, `ArchiveProjection`, `Jobs.switched`) | `SessionArchive.ingest` (`Core.scala:347`) | `DummyArchive` (`test/ArchiveContract.scala:8`): whole requests per revision, no epochs | `ArchiveContract` (9) | `EpochIngestTest` (9), `EpochSchemaTest` (4), `EpochReadDifferentialTest` (3), `EpochDownScriptTest` (2), `ArchiveProjectionTest` (15 of 17), `ArchiveHeadCandidateTest` (8), `ArchiveLexicalIndexTest` (3), `NulIngestionTest` (1), `OversizeGuardTest` (7 of 8), `StreamedSourceTest` (4), `CheckpointSnapshotBudgetTest` (5), parts of `PostgresBehaviorTest` (24) |
| Uploads | `UploadStore` (`UploadStore.scala`, slice F6a); the rules without stored state in `Uploads` | `DummyArchive` through `MemoryUploads` (`test/MemoryUploads.scala`) | `UploadStoreContract` (26; 27 since F8c, which added the rule of a declared start; 30 since F6c, which added three of a declaration's display strings), the upload cases of `StorageMaintenanceContract` (4); the rules without a store: `UploadRulesTest` (5; 6 since F6c) | `UploadProtocolTest` (6 of 8 before F6a; 7 since F6c, an attempt's row as the earlier code wrote it), `UploadBoundaryTest` (17: the 13 it had before F6a, the two of the follow-up of F6a's review, the one of that follow-up's own review and the route's case of F6c), each case with its reason; used by `OwnerIndexingJobsTest`, `OwnerLeaseBoundaryTest`, `ClaimOrderColumnsTest` |
| Raw stream | none | none | none | `RawStreamTest` (4) |
| Claims in today's order, leases, progress, defer, fail | `JobClaims.claim` for the claim (F7; `SessionArchive` extends `JobClaims`), `SessionArchive` | `DummyArchive`, claiming by `ClaimRule` (F7) | `ClaimRuleContract` (6, both orders; F7), `ArchiveContract` (9), `ContextWorkerRecoveryContract` (16), `PassageWorkerContract` (8), `OwnerProfileContract` (5) | `PostgresBehaviorTest` (24), `OwnerLeaseBoundaryTest` (9), `OwnerDisabledTest` (4), `OwnerIndexingJobsTest` (7), `IndexProgressTest` (5), `PoolWiringTest` (4), `WorkerFailureServeTest` (1) |
| Claims in the waiting order (`ClaimOrder`) | `JobClaims.claimInLane` (F7: no default; the guarantees of both orders on the trait, `JobClaims.scala`) | `DummyArchive` through `MemoryClaims`, by `ClaimRule` (F7) | `ClaimRuleContract` (6), `ClaimOrderQueueContract` (7; the legs `ClaimOrderDummyTest` and `ClaimOrderTest`), `ClaimOrderLaneContract` (4), `ClaimOrderLargeContract` (5), `ClaimOrderReplayContract` (4), `ClaimOrderRerunContract` (5), `ClaimOrderColumnsContract` (8, under both orders), `ClaimOrderLargeContinuationContract` (1); the rule without a store: `ClaimRuleTest` (14) | `ClaimOrderConcurrencyTest` (10), `ClaimOrderAuthorityTest` (5), `ClaimOrderDifferentialTest` (1), `ClaimOrderPlanTest` (1), `ClaimOrderMigrationTest` (5), `ClaimOrderStartLineTest` (2), `ClaimHeadConcurrencyTest` (4); own cases of the PostgreSQL legs: `ClaimOrderLaneTest` (3: a held job lock, a trigger inside the probe's savepoint, a point inside the claim's transaction), `ClaimOrderRerunTest` (1: a start of the database), `ClaimOrderColumnsTest` (7, and again as `ClaimOrderColumnsWaitingTest`: uploads, a transaction's own `now()`, a held lock, `Auth`, a second profile catalog, the admin's override), `ClaimOrderLargeContinuationTest` (1: stored values read by SQL); the rerun of `AnnotationContinuationContract` under the waiting order (`ClaimOrderAnnotationContinuationTest`, 34; in memory it waits for Q263) |
| Holds: `holdTransient`, `holdProvider` | `SessionArchive`; `holdProvider` has a throwing default (`Core.scala:384`) | none: `DummyArchive.holdTransient` throws (`test/ArchiveContract.scala:177`) | none | `TransientPublicationTest` (19), `ProviderHoldTest` (29), `ProviderBackoffTest` (2), `ProviderCoolDownTest` (6 of 11), `ProviderBackoffConfigTest` (2 of 4) |
| Checkpoints, annotation ledger and partials | `IndexCheckpoints` (`IndexCheckpoints.scala:21`) | `DummyArchive`, since slice F9 with reuse across runs by reference (`test/MemoryPublications.scala`) | `IndexCheckpointsContract` (6), `AnnotationAttemptsContract` (6), `ContextWorkerRecoveryContract` (16); since F9 `WindowReuseContract` (6) and three more cases of `AnnotationContinuationContract` (14) | `AnnotationContinuationTest` (20 of its own, and again as `ClaimOrderAnnotationContinuationTest`; its former extra case, U4c large, is `ClaimOrderLargeContinuationTest` since F7), `AnnotationContinuationPoolTest` (8), `WindowReuseTest` (6 of its own), `CheckpointSnapshotBudgetTest` (5) |
| Retry of one job, retry of failed jobs | none (`Jobs.retry`, `RetryFailedJobs` on a `Connection`) | `DummyArchive.retryJob` as a test seam only | none | `RetryFailedJobsTest` (18), `RetryFailedActionsTest` (11), `JobOperationsHttpTest` (10) |
| Owner rebuild | `OwnerReindex` (`OwnerReindex.scala:8`), which production does not call (2.4) | `DummyArchive` | `OwnerProfileContract` (5), `RebuildRetirementContract` (1) | `ReindexCohortTest` (8), `OwnerReindexActionsTest` (13), `OwnerTargetConcurrencyTest` (4), `OwnerProfilePostgresTest` (8) |
| Owner profile switch, index profiles | none | `DummyArchive.retainTarget` as a seam | none | `OwnerProfileSwitchHttpTest` (4), `IndexProfilesTest` (3 of 6) |
| Publication (`publishProblems`, `publicationParent`, `retire`) | `SessionArchive` | `DummyArchive`, since slice F9 through `MemoryPublications` (`test/MemoryPublications.scala`): staged in parts, resumable by the job's run, a root or the next version of the parent's lineage; `retire` has nothing to remove (no search entries in memory) | `PassagePersistenceContract` (11), `PassageWorkerContract` (8), `RebuildRetirementContract` (1); since F9 `PublicationContract` (15) | `StagedGenerationTest` (10), `GenerationLineageTest` (5), `IncrementalPublicationDifferentialTest` (6 of 7), `StreamedPublicationDifferentialTest` (1), `TransientPublicationTest` (16), `PassagePostgresBoundaryTest` (5), `ArchivePublishedFormatTest` (3); each says in its header what keeps it PostgreSQL-only |
| Session reads (`session`, `readSession`, `messages`, `pageChunks`, `locateMessage`, `statuses`) | `SessionReads` (`SessionReads.scala`, slice F2), with the three read traits of the rows below gathered under it; `Application` takes it. The whole-file read `raw` of `GetRaw` is still on `PostgresArchive` alone (slice F6) | `DummyArchive` through `MemorySessionReads` (`test/MemorySessionReads.scala`); `raw` as before | `SessionReadsContract` (32), `SessionReadsBoundaryContract` (2), parts of `ArchiveContract`, `PassagePersistenceContract` | what stays of `PostgresBehaviorTest` (18) and `ArchiveContentBoundaryTest` (2), each case with its reason; `EpochReadDifferentialTest` (3), `OversizeGuardTest`, 1 own case of `SessionReadsPostgresTest` (an owner's indexing switched off or on while a read ran), `IndexingReadPolicyTest` (4: an owner's indexing off) |
| Passage reads | `PassageReader` (`PassageStorage.scala:8`), under `SessionReads` | `DummyArchive` | `PassagePersistenceContract` (11) | `PassagePostgresBoundaryTest` (5) |
| Find in a session | `MessageSearchReader` (`SessionMessageSearch.scala:15`), under `SessionReads` | `DummyArchive` | `SessionMessageSearchContract` (14) | 5 own cases of `SessionMessageSearchPostgresTest` |
| Message context | `ContextReader` (`MessageContext.scala:8`), under `SessionReads` | `DummyMessageContext` (`test/MessageContextTest.scala:8`) | `MessageContextContract` (12) | `MessageContextBoundaryTest` (8), `MessageContextHttpTest` (7), `McpMessageContextTest` (3) |
| Search, facets, tags | `SearchIndex` (`Search.scala:7`) | **none** | **none**; no test file names the trait | `IndexedSearchTest` (3), `IndexedSearchSnapshotTest` (1), `SemanticLegBudgetTest` (5 of 6), `VersionedSearchTest` (1), `TagSearchTest` (14 of 15), `McpSearchGuidanceTest` (6), `McpTagSearchTest` (6), `IndexingReadPolicyTest` (4) |
| Archive browse and archive search | `ArchiveIndex` (`ArchiveIndex.scala:14`) | **none** | **none** | `ArchiveIndexTest` (14), `ArchiveSearchTest` (14), `ArchiveRelevanceTest` (10), `ArchiveLiteralWitnessTest` (3), `ArchiveApplicationTest` (3), `ArchivePublishedFormatTest` (3), `CursorWebSocketTest` (4), `ArchiveHeadCandidateTest` (8) |
| Expression hints | `ExpressionHintStore` under `CorpusExpressionHintIndex` (`ExpressionHints.scala:14`) | an in-test store (`test/ExpressionHintsTest.scala:248`) | `ExpressionHintsContract` (10) | 1 own case of `ExpressionHintsPostgresTest` |
| Read admission (MCP source reads) | none (`ReadMaterialization` is a sealed trait over `Connection`) | — | — | `McpSourceAdmissionTest` (12), `McpSourceBoundaryTest` (13), `McpTextPresentationTest` (3 of 13) |
| Activity | `ActivityIndex` (`Activity.scala:12`) | `DummyActivity` over a planted seed (it refuses the claim-order reads); `MemoryActivity` over the in-memory archive's state, with the claim-order reads (F7) | `ActivityContract` (20), `ActivityClaimOrderContract` (18; F7) | `ActivityClaimOrderTest` (1 own case: the statements a read prepares), `ActivitySnapshotDifferentialTest` (1), `ActivitySnapshotPlanTest` (1), 1 own case of `ActivityPostgresTest` |
| Collector progress | `CollectorProgressStore` (`CollectorProgress.scala:5`) | `DummyCollectorProgressStore` (`test/CollectorProgressTest.scala:63`) | `CollectorProgressContract` (2) | `CollectorProgressHttpTest` (1), 1 own case of `CollectorProgressPostgresTest` |
| Authentication, sessions, tokens, groups, owner mutations, purge | **none** (`Auth` is a class over `Database`) | **none** | **none** | `AccountHttpTest` (11), `AccountHttpCharacterisationTest` (15), `AccountAuthorityTest` (3), `LoginAttemptsHttpTest` (10 of 11), `PersistentBrowserSessionTest` (10), `StaticTokenTest` (2 of 4), `TokenVisibilityTest` (2 of 3), `BrowserWebSocketTest` (18), `DashboardOperationsTest` (4), `OwnerReindexActionsTest` (13), `RetryFailedActionsTest` (11), `JobOperationsHttpTest` (10), `HttpTest` (3) |
| Imperative accounts and indexing preferences | the shared `ImperativeTransactions`, `IndexingAccountTransactions`, `AccountSessions`, `IdentityHistory` | none in Chronicle (the shared module has in-memory doubles in its test sources, e.g. `MemoryImperativeUsers`; Chronicle's build does not depend on them) | none in Chronicle | `AccountHttpTest`, `AccountHttpCharacterisationTest`, `LoginAttemptsHttpTest` |
| MCP run authority | `RunAuthorization` (`RunAuthorization.scala:10`) | an inline stand-in over a `Ref`, not a store (`test/RunAuthorizationTest.scala:88`) | `RunAuthorizationContract` (5) | 4 own cases of `PostgresRunAuthorizationTest`, `LiveMcpGraphTest` (2) |
| Maintenance | none | none | none | parts of `EpochIngestTest`, `UploadBoundaryTest`, `StagedGenerationTest` |
| Start-up and migrations | none | none | none | `EpochSchemaTest` (4), `ClaimOrderMigrationTest` (5), `LegacyFreeCheckTest` (4), `IndexProfilesTest` (3 of 6), `ChronicleJdbcRuntimeTest` (3 of 6), `StartFailureLineTest` (1 of 2), restart cases of `AccountAuthorityTest`, `PersistentBrowserSessionTest`, `StaticTokenTest`, `PostgresBehaviorTest` |

### 3.2 What the existing doubles do not model

| Gap | Evidence |
|---|---|
| PostgreSQL's case folding: the double lower-cases with `Locale.ROOT` | `test/ArchiveContract.scala:23`; `DummyActivity` says so itself (`test/ActivityTest.scala:529`) |
| The byte accounting of reads is copied from PostgreSQL's `jsonb::text` by hand | `test/ArchiveContract.scala:28` |
| The owner's indexing choice changing while a session read runs: no session read of the in-memory archive fails `unavailable` for an owner's indexing switched off or on while it ran, because it runs one operation at a time (F2). The reads of its indexes do: each begins by reading the indexing epoch and requires it unchanged at its end, and a case switches a choice from the read's own budget (F8, on F4's epoch). What a read answers of a choice that stands is in memory since F4 (the default view falls back to the head, a view with a generation is `indexed-view-disabled`, a Running attempt the choice no longer admits is shown parked), and on both stores in `SessionReadsContract` and `IndexingReadPolicyContract` | the own case of `SessionReadsPostgresTest`; `MemorySearch.read`, `SearchMaintenanceContract` (the fence of the indexes) |
| Sharing is one way in memory and a group of the two on PostgreSQL (the owner reads the reader's sessions too); a contract shares towards a reader without sources of its own (F2) | `ContractStore.share` |
| A stored partial answer's own hashes and profile: `loadPartial` answers with the key's and the claim's (F3b) | `DummyArchive.loadPartial` |
| Retirement as PostgreSQL queues and paces it. The in-memory archive keeps the search entries of pieces (a publication's last phase writes them part by part) and a lineage's tag counts (F8), and queues the generation a root's switch replaced and the generations a rebuild's publication retired (F4). `retire` (the worker's, one source) and `StorageMaintenance.retire` (all) complete a source's retirement: its queue entries go, with the search entries of its generations that its published generation does not hold and the tag counts of the lineages it replaced; a deleted staged generation and a purge take the entries, tag counts and own tags of their generations with them. Not as on PostgreSQL: the superseded pieces of an incremental version are not queued (their entries are found by what the published generation holds, where PostgreSQL keeps `ch_search_retirements`); the rows, entries and own tags of a generation that a rebuild's publication retires go at its switch, not at its retirement; a staged root has no tag counts before its switch; a step is one unit, not a sequence of bounded statements; and an entry that no published generation holds costs a search nothing, where PostgreSQL's semantic scan spends its budget on it (F9, F4, F8) | `MemoryPublications.writeSearchEntries`, `retire`, `dropped`; `DummyArchive.retireSource`, `retirementQueue`; `SearchMaintenanceContract` holds on both stores what does agree |
| PostgreSQL's ranking and lexical language, an approximate candidate window that can come back short (`unavailable`), statement deadlines, and the rows its adapters charge for their own selections: the in-memory indexes rank by rules of their own (owner decision Q254), give every semantic leg its exact window, and charge the page of a source search as the rows they return (F8) | `MemorySearch`; `MemorySearchRulesTest`; PostgreSQL's in `IndexedSearchTest`, `SemanticLegBudgetTest`, `ArchiveRelevanceTest`, `ArchiveSearchTest` |
| An expression hint store over the in-memory archive. (The owner's indexing choice is in the session reads and `statuses` since F4, and the indexes read it since F8 as those reads do) | `ArchivePublishedFormatTest`, `IndexingReadPolicyTest` |
| What a start does beside the jobs, the users, the targets and the profiles: the sessions it deletes, the configured tokens it reconciles, the imperative accounts it enables and the two diagnostics that count them (the in-memory archive keeps none of them and answers the counts with 0), until the accounts are in memory (F4; for F5). The phases after the first, the migrations and the guards that refuse a start; a second process (the phases' exclusion is PostgreSQL's start lock; the in-memory archive is one object) | `DummyArchive.start`; `PersistentBrowserSessionTest`, `StaticTokenTest`, `AccountHttpTest`, `ClaimOrderMigrationTest` |
| What the maintenance has to do for the literal-search aids of replaced heads and for the trigram index: the in-memory archive has neither, and those steps do nothing there; how a step is bounded and how it passes a writer by (F4). Uploads are in memory since F6a: `sweepUploads` records ended leases, removes what ended attempts received and forgets old ended attempts, as one unit | `DummyArchive.pruneCandidates`, `tune`, `sweepUploads`; `EpochIngestTest`, `UploadBoundaryTest`, `StagedGenerationTest` |
| Of part uploads (F6a). Two units at once: every operation of the in-memory archive runs under its one lock, so an `open` cannot run beside a held part (the third race of `UploadBoundaryTest`), an operation cannot wait while the retention forgets its attempt, and an `open` cannot start an attempt beside a purge that does not find it (on PostgreSQL an `open` takes no lock a purge takes: the attempt is left Open on a purged source; a part of it is refused `gone`; its commit is refused `content-mismatch` and recorded Failed, unless the attempt holds the whole declared content, when it is refused `gone` and the attempt stays Open, to end with its lease; while it is live an `open` of its intent answers it and another intent's `open` and an `ingest` of the source are refused `upload-busy`, and `gone` once it is not; the port says so, `UploadStore`, ''Purge'', and `UploadBoundaryTest` holds it on PostgreSQL). Where an attempt keeps what it received: with the attempt in memory, in the epoch's rows past the committed counts on PostgreSQL (`ch_epochs.tail_upload`), so the delete guard, the floors and the rows per statement of the sweep have no counterpart, and after a purge `deletePurged` removes those rows on PostgreSQL where in memory the sweep does (a contract compares after a whole pass). That PostgreSQL keeps those rows through an abort, a failed commit and every other step of a pass, until `sweepUploads` or the next writer after the head, is `UploadBoundaryTest`'s: no contract says what is still there before the sweep, and the in-memory archive, which also keeps it until its sweep, is not held to that. The columns a committed revision carries for the indexing budget and its head-candidate marks. Counts that no content reaches (2^31 records or parts, a head at the largest revision, an attempt an earlier server left): the rule is one function for both stores (`Uploads.admitted`, `failing`, `startable`), and only PostgreSQL can be given such a row. The second half of the admission of an owner's target (`UploadStore`, ''Owners''): a registered profile that the deployment does not execute is refused only while the owner's indexing is on, and a parked owner's `open` and `commit` are admitted, the job queued under the retained target. The in-memory archive admits by its one catalog whatever the owner's indexing, and cannot hold a registered profile that is not executed: `OwnerIndexingJobsTest` ("a parked owner archives new snapshots and uploads despite an unexecutable retained target") holds the parked case on PostgreSQL alone; the contract holds the refusal of a target that is no registered profile | `MemoryUploads`; `UploadBoundaryTest`, `UploadProtocolTest`, `UploadRulesTest`, `OwnerIndexingJobsTest` |
| A U+0000 in a display string of an upload's declaration (title, producer, project, the git fields, model, tags; the declaration's own checks admit it, `Uploads.declared`): no longer a difference between the stores or between the entry paths (F6c, owner decision Q288, 2026-12-02). Until then PostgreSQL kept the declaration as it was sent, in `jsonb`, which refuses the `\u0000` escape: the `open` failed the store (`StorageFailure` of class `Fault`, SQLSTATE 22P05; the route answered 500 `unavailable`) and started no attempt, where the in-memory archive opened it and a direct `ingest` of the same string was stored after its projection. Now every store keeps a declaration in the form a direct ingest stores (`Uploads.stored`, by `SnapshotProjection`) and binds the intent to that form; `UploadStoreContract` holds it on both stores. What is left to PostgreSQL alone: an attempt's row as the earlier code wrote it (`UploadProtocolTest`) and the route's answer (`UploadBoundaryTest`) | `Uploads.stored`; the probe that found it: `.local/storage-ports/evidence/chronicle-uploads-port/followup/UploadNulProbe.scala.txt`; the correction's evidence: `.local/storage-ports/evidence/chronicle-upload-declaration/` |
| By how much a change advances an epoch: one for each row on PostgreSQL (a share is two member rows), one for each change in memory but where it counts rows too (a purge's revisions and generations, a start's users); the port promises growth, and no case compares amounts (F4) | `DummyArchive.secured`; migrations 009 and 032 |
| An earlier attempt of a job still writing staged parts (`LeftoverStaging`): the in-memory archive runs one operation at a time; only a wrapper raises that failure (F9) | `TransientRecordContract` |
| A candidate that is not free: nothing holds a source or a job beside a claim of the in-memory archive, so its claims pass no candidate, never reach `ClaimRule.maxProbes`, never end `Contended`, and no candidate changes under a claim (F7) | `MemoryClaims`; the rule's part is pinned without a store (`ClaimRuleTest`), the archive's by `ClaimHeadConcurrencyTest`, `ClaimOrderConcurrencyTest`, `ClaimOrderAuthorityTest` and the lock cases of `ClaimOrderLaneTest` |
| The admin's override of an owner's indexing choice: the in-memory archive keeps one effective choice and one epoch per owner (F7) | `DummyArchive.chooseIndexing`; `ProviderHoldPostgresTest`, `ClaimOrderColumnsTest` |
| The order of the owners' ids in today's claim order: the order of Scala strings in memory, the database's collation on PostgreSQL; the suites' owners are a, b, c and d (F7) | `QueueSnapshot.pairs` |
| Values an older release left without since when a job waits or its class (NULL): a job of the in-memory archive always has both, unless a case plants none (F7). Their fill at a start and the reseed are in memory since F4 (`ArchiveLifecycleContract`); what an older release's own writes leave stays PostgreSQL's | `DummyArchive.ingest`, `start`, `reseedClaimOrder`; `ClaimOrderMigrationTest` |
| The worker's lines that measure a store's time by this process's clock (`waitingSeconds` and `leaseEndedSeconds` of `job claimed`): in memory the store's clock is the cases' own, so the values mean nothing there, and a case that compares them between two runs cannot run in memory (F7; Q263) | `ClaimFacts.logLine`; `AnnotationContinuationContract` S7 under the waiting order |
| What an earlier release left: a generation without a lineage, a root whose tag counts are incomplete, a staged generation without a metadata horizon; a second configuration on one store (another horizon, incremental publication off beside on) (F9) | `StagedGenerationTest`, `IncrementalPublicationDifferentialTest` |

All doubles live in test sources. `DummyArchive` is 400 lines that restate the archive's rules (eligibility, supersession,
attempt limits, annotation ledger) next to the SQL that states them for PostgreSQL.

Slice F3b (2026-11-30) closed two gaps of this table. Transient and provider holds: `DummyArchive.holdTransient` and
`holdProvider` record them with the decision that PostgreSQL applies too (`FailureRecord`), and a claim respects a hold.
Store time: the in-memory archive judges leases and holds by a clock it is given at construction, and a contract moves
store time through its store (`ContractStore.advance`, `now`). The line numbers of the other rows are still those of
the inventory's commit.

Slice F2 (2026-11-30) put the session reads behind `SessionReads` and into the in-memory archive. `SessionReadsContract`
(32 definitions) and `SessionReadsBoundaryContract` (2) run on both stores: 14 cases came whole from the PostgreSQL-only
suites (`PostgresBehaviorTest` 6, `IndexProgressTest` 4, `OwnerLeaseBoundaryTest` 2, `ArchiveContentBoundaryTest` 1,
`OwnerDisabledTest` 1), the reads of 8 more are stated beside their originals (`PostgresBehaviorTest` 4, one each of
`ArchiveContentBoundaryTest`, `IndexProgressTest`, `OwnerLeaseBoundaryTest`, `OwnerProfilePostgresTest`), and 12 state
the port's guarantees. The definitions left in those suites: `PostgresBehaviorTest` 18 (24 before), `IndexProgressTest`
1 (5), `OwnerLeaseBoundaryTest` 7 (9), `ArchiveContentBoundaryTest` 2 (3), `OwnerDisabledTest` 3 (4),
`OwnerProfilePostgresTest` 8 (8); each remaining case says in a line why it is PostgreSQL-only. The counts of these
suites in the other rows of 3.1 are still the inventory's. Not on both stores, and why: a read across a switch of an
owner's indexing, off or on (the in-memory archive has no indexing choice; the PostgreSQL leg of the contract has a
case of its own for it, the first test of that guard for these reads; a choice that switches nothing fails no read);
a read while a write is in flight (a transaction parked by a lock, `OwnerLeaseBoundaryTest`); the reads through
`Application` and a browser's session (F5); the plan of a far page.
Five definitions of `OwnerDisabledTest` and `OwnerProfilePostgresTest` state no read and no PostgreSQL mechanism but
a claim's or a rebuild's writes: three compare stored rows byte for byte, two (of `OwnerProfilePostgresTest`) are port
calls alone and could join `OwnerProfileContract` as they are.

Slice F11 (2026-11-30) closed the case-folding row: the fold is defined in backend-neutral code (`TextFold.fold`),
`TextFoldPostgresTest` holds PostgreSQL's `lower(… COLLATE pg_unicode_fast)` equal to it, and `DummyArchive` (Find),
`DummyActivity` and the in-test hint store fold with it. Section 4.12 has what was measured.

Slice F9 (2026-11-30) closed three more. Reuse across runs: `windowWork` takes another run's accepted work by a reference
to the exact checkpoint, in PostgreSQL's order (the published lineage's first, then the newest revision's), and a
rebuild's run takes none. Incremental publication: `publicationParent` answers by PostgreSQL's conditions (stated again
in memory: an ingest's epoch, the profile, the cut and its horizon, retirement, rebuilds), and a version holds its own
rows inside the ranges of `PublicationRules.ownRanges` and its parent's outside them. Resumption: a publication is staged
in the parts of `PublicationRules.Batches` with the step a repeat starts at, a store fails a part
(`StoreOperation.StagePassages`, `StagePieces`, `SearchEntries`), and a claim's attempt carries the resume hint
(`MemoryAttempt.resumeRange`). What PostgreSQL decides between its statements is one function for both stores
(`PublicationRules`); what its SQL decides is stated again in `MemoryPublications`, and `PublicationContract` (15
cases) and `WindowReuseContract` (6) hold the two together: among them the order of reusable work (the published
generation's before a newer revision's; without one the newest revision's), the first write of a checkpoint deciding
its content hash, and the staged pieces written again after discarded embedding parts. After the merge with F2 the
session reads of the in-memory archive (`MemorySessionReads`) read the generations `MemoryPublications` switches to:
a staged generation is no view for them either, and a version reads through them as a root does (the cases of
`PublicationContract` read `readSession`, `pageChunks`, `messages` and `statuses` too). The rows it added to the table say what the in-memory archive still does not
model of a publication.

Slice F7 (2026-12-01) closed four more. The waiting claim order, and today's order as PostgreSQL has it: the in-memory
archive claims by `ClaimRule` (main sources: eligibility, both orders, the lanes' steps, the bound of the probes, what
a claim ends on its way, a plan per claim), which `ClaimRuleContract` holds against the statements of the PostgreSQL
archive's claims row by row over generated queues, and against the in-memory archive that applies it. Before, the
in-memory archive claimed in the order its jobs were queued, ended every lease-exhausted job at every claim and judged a
deferred job by its window count alone; now it asks the owners in the order of their ids and each owner's sources in the
order of theirs, ends an owner's lease-exhausted jobs only when the claim reaches that owner, passes by every deferred
job without the permit (the row of this table that F3b found), and supersedes ended older revisions as a unit of its
own. The job attributes of the waiting order: since when a job waits and its class follow the events as on PostgreSQL
(a first job, a revision switch through `Jobs.successorOrder`, a retry, a bulk retry, a rebuild). The owner's indexing
choice: an owner has a choice and an indexing epoch, a claim is taken in that epoch, a Running attempt of another epoch
is replaced without a charge, every write needs the choice to admit its claim, and `fail` and `holdProvider` park a
claim it no longer admits (F3b's row); a retry and a rebuild are refused while it is off. Activity's claim-order reads:
`MemoryActivity` answers `claimOrderSummary` and `claimOrderJobs` over the in-memory archive's state with `ClaimRule`'s
predicates and orders, and restates only what exists nowhere but in `ActivityQueueSql` (the reasons and their
precedence, ranks, counts). The contracts take their stores' queues through hooks (`QueueHooks`: a job's row read and
planted, the queue's snapshot, an owner's target epoch and indexing choice, the bulk retry); an in-memory store's clock
starts after every time the suites plant as a past one, and an in-memory operation judges the ends of leases and holds
one nanosecond after its clock's reading, as a statement of PostgreSQL reads a clock that has run on (a lease of no
seconds has ended for the next claim). The rows it added to the table say what the in-memory claim cannot produce.

Slice F4 (2026-12-01) cut three ports and closed five rows. `AccessEpochs` (`security`, `indexing`), `StorageMaintenance`
(`pruneCandidates`, `deletePurged`, `sweepUploads`, `tune`, `sweepStaged`, `retire`) and `ArchiveLifecycle` (`start` over
an `ArchiveDeclaration`, `reseedClaimOrder`, two diagnostics) each have a PostgreSQL adapter (`PostgresEpochs`,
`PostgresMaintenance`, `PostgresLifecycle`: the statements of `Application`'s epoch transactions, of `EpochMaintenance`
and of `Database.initialize`, moved as they were; a statement trace of 1,224 statements in 126 transactions is
identical before and after), an in-memory side in `DummyArchive` and one contract on both stores:
`AccessEpochsContract` (8 cases), `StorageMaintenanceContract` (9), `ArchiveLifecycleContract` (9). The in-memory
archive now keeps: the two epochs, advanced by hand at every write that the triggers of migrations 009, 014, 020 and
032 advance them at (a membership, a user, a purge's tombstone, revisions and generations, a deleted staged
generation, an owner's indexing choice); its users, targets and registered profiles as state that a start
reconciles in one atomic phase, with the supersession of older unfinished jobs, the claim-order fill and the
reseed; a purge that removes a source's jobs, accepted work, references, generations and staged generations and
leaves the revisions' stored content for `deletePurged`; the sweep of staged generations no run continues; the
retirement queue. The owner's indexing choice is honoured in the reads and at every part of a publication, with two
more cases of `SessionReadsContract` and one of `PublicationContract` on both stores. Three facts the slice found,
each now a sentence of a port. Every start advances the security epoch on PostgreSQL (it writes each enabled
user's row twice), so "a repeated start changes nothing a port can observe" holds but for that epoch. The removal
of a staged generation that no reader could select advances it as well (the trigger on deleted generations), by a
publication's start and by the maintenance's `sweepStaged`: a maintenance pass is invisible to the reads of
content, not to a caller that holds a reading of the security epoch across it (a context read that straddles such
a pass is refused `authorization-changed`, an MCP run captured before it ends), which `StorageMaintenance`,
`AccessEpochs` and `SessionArchive` now say alike and `StorageMaintenanceContract` asserts. And a start is not
"phases, each atomic": the first and the last are one transaction each under the start lock, the backfill between
them commits batch by batch under a lock of its own, so `ArchiveLifecycle` states the first phase as one atomic
unit and a later phase as one unit or a sequence of them. Read from PostgreSQL's lock rules and not run: a reading
of the epochs waits for the first phase of another process's start (migration 032's `ALTER TABLE` on the epochs'
table). The follow-up of the slice's second review (2026-12-01) added two cases to `ArchiveLifecycleContract`,
for a start refused after its users step: by a token that cannot be read (`config`), and by the store itself for a
login that another user holds, declared with it or no longer declared. Both stores leave the owners' enabled flags,
both epochs, the queue and a kept partial answer as they were; the next start ends the older jobs, removes the
partial answers kept for them, fills, and writes the users. In the in-memory archive the registry of profiles and
the targets are now written when the phase can no longer be refused, so nothing of them is put back; that a
registered profile described otherwise is refused has no case on either store, because a profile's name is the
hash of its description and no declaration a suite can build describes one otherwise. Waiting: the session, token and imperative-account cases of the three
contracts (F5), the upload cases of `StorageMaintenanceContract` (F6), search in its invisibility case (F8).

Slice F8 (2026-12-01) put search behind ports with an in-memory side. `SearchIndex` and `ArchiveIndex` state their
guarantees; `MemorySearch` (mixed into `DummyArchive`) answers `search`, `facets`, `tags`, `browse` and `sourceSearch`
over one reading of the archive, from the backend-neutral definitions of 4.12, and evaluates the archive's expression
language over the rows (`ArchiveRows.holds`) where PostgreSQL generates SQL. `SearchIndexContract` (28 definitions) and
`ArchiveIndexContract` (29) run on both stores: 34 cases came whole from the PostgreSQL-only suites (`TagSearchTest` 10,
`ArchiveIndexTest` 15, `ArchiveSearchTest` 7, `ArchivePublishedFormatTest` 2), 23 state the ports' guarantees (the
counts after the slice's first review, which moved the Historian capsules' case and added the cases of the time rule
and of the candidate bound). Left in those suites, each case with its reason: `TagSearchTest` 5, `ArchiveIndexTest` 5,
`ArchiveSearchTest` 7,
`ArchivePublishedFormatTest` 1; `ArchiveRelevanceTest` (10), `ArchiveApplicationTest` (3), `CursorWebSocketTest` (3),
`McpSearchGuidanceTest` (6) and `McpTagSearchTest` (6) stay whole on PostgreSQL: they run through `Application`, `Mcp`
or the WebSocket (F5), or assert PostgreSQL's ranking and query language; what the ports fix of them is in the two
contracts. Of `IndexingReadPolicyTest` (4) two cases stay, each for what it arranges and the in-memory archive does
not model (an administrator's override, profiles written by SQL, the adapter's exact search and a second
configuration; the legacy revision layout and a hint index over an archive), and two moved to both stores with the
merge of F4 (the next paragraph).
`MemorySearchRulesTest` (4, in memory only) holds the in-memory rules. The rule F1 left open is applied: a contract
pins a charge only for what the port returns (`MessageContextContract` pins the view and the excerpts; the case of
PostgreSQL's locator, size and boundary rows is registered by the PostgreSQL leg alone).

The merge of F4 into the slice's branch (2026-12-01, the slice's first review) joined the two in the in-memory
archive, each rule stated once. One fence: a read of the in-memory indexes begins with the archive's indexing epoch
and ends with `AccessEpochs.requireIndexing`, where the slice had counted the choices that flipped. One retirement:
`retire` (the worker's, one source) and `StorageMaintenance.retire` (every source) complete a source's retirement
by one function, which takes its generations out of F4's queue and removes the search entries that its published
generation does not hold and the tag counts of the lineages it replaced; `ContractStore.retirements` counts those
entries with the queue. A generation that goes takes its search entries and its own tags with it (a staged one
deleted by the sweep or by a publication's start, a purged source's, those a rebuild's publication retires), and a
purge the tag counts of the source's lineages. And `DummyArchive.reading`, from which the indexes answer, reads a
head by the functions the session reads use: the owner's choice (`indexedView`), what a read through the published
view is refused (`selectView`), the view's charge, and a job as a status read shows it. PostgreSQL's statements are
unchanged (the statement trace of the slice, run again on the integration branch without the slice and on the
merged tree, is byte-identical). Two contracts on both stores came with it. `SearchMaintenanceContract` (5 cases)
holds what F4's `StorageMaintenanceContract` left waiting for this slice, search in the invisibility case, and
what else the two slices share: a maintenance pass and the worker's retirement (after a root, an incremental
version and an explicit rebuild's publication) change no answer of search, facets, the tag catalog, the archive or
a source search; a purge takes a source's hits, tags and archive row from every reader; afterwards the store keeps
for search what is published and nothing else (`ContractStore.searchRows`: on PostgreSQL the rows of
`ch_search_chunks`, of `ch_lineage_tags` and of the tags of generations without a lineage); and a read of the
indexes fails `unavailable` exactly when the indexing epoch moved while it ran, by a switch or by an epoch written
beside the same choice, and not for a change of the security epoch alone. `IndexingReadPolicyContract` (2 cases)
is the two cases of `IndexingReadPolicyTest` that assert only what ports fix, moved whole with their SQL
arrangement through the stores' hooks: a Running attempt that the owner's choice no longer admits reads as pending
in the archive index, in Activity and in the status read alike; and no view with a generation opens while the
choice is off, while the head, a view without a generation and the raw files read on. The semantic searches of
`SearchMaintenanceContract` stay within what PostgreSQL ranks exactly (`SemanticLegBudget.exactScanChunks`), so
they expect an answer on both sides of a pass (6.5, "F4 as built", point 5). Still not on both stores: a session
read under a choice that changes while it runs (the third row of the table), and `browse` under the fence (it
charges nothing, so no case can change a choice inside one).

Slice F6a (2026-12-01) put part uploads behind a port with an in-memory side (the `UploadStore` half of F6; `RawStore`
waits for the credential port). `UploadStore` (`open`, `status`, `appendPart`, `commit`, `abort`, `limits`) states its
guarantees; `Uploads` keeps the rules that need no stored state as functions both stores call (`declared`, `received`,
`admitted`, `mismatches`, `failing`, `writable`, `state` and the small checks of an open), over `UploadAttempt`, what
a store's own record of an attempt shows them; `PostgresUploads` holds the SQL, moved (the statement trace of the
upload suites' operations, of ingests, of the maintenance passes over them and of four races is byte-identical before
and after); `MemoryUploads` keeps the attempts of the in-memory archive under its lock and commits through the
archive's own head switch, which `ingest` and the commit now share (`DummyArchive.switchHead`). `UploadStoreContract`
(26 definitions) runs on both stores: two cases came whole from `UploadProtocolTest` (a raw record id that is not
scalar Unicode; the lines `linesIterator` splits), four state what a port can tell of four more of its cases beside
their originals (which read tables or arrange by SQL), three state the races of `UploadBoundaryTest` in forced orders,
and seventeen state the port's other guarantees, two of them with forced orders of their own (two opens of one
source; an ingest that arrives during a commit). The forced orders go through three hooks of the stores (`ContractStore.held`, `arriving`, `passLease`): PostgreSQL holds a unit
at its first insert into a table by a lock on that table and finds the arriving unit in `pg_stat_activity`, the
in-memory archive holds it inside its monitor and finds the arriving thread blocked at that monitor. Store time:
`ContractStore.advance` moves the leases of Open attempts and the ends of ended ones too (PostgreSQL: the stored
times move back). `StorageMaintenanceContract` gained its four upload cases (13 definitions a store). Left in
`UploadProtocolTest`: 6 cases, each with its reason; `UploadBoundaryTest` keeps all 13 (locks seen in
`pg_stat_activity`, rows per statement, the pending list, the down-script, the HTTP routes of the production graph).
`UploadRulesTest` (5, no store) pins the rules, among them the limits at the maxima that PostgreSQL reaches only by
a row written by SQL. Not on both stores: the row above. The in-memory `ingest` is refused `upload-busy` while an
attempt of its source is live and removes what an ended attempt received after the head, as PostgreSQL's does.

The follow-up of F8's review (slice F8b, 2026-12-01) changed no statement of the adapters: the slice's statement
trace, run on the integration branch at `e30d2404` and on the follow-up's last commit, is byte-identical (27,175
lines, 10,363 statements), and the PostgreSQL leg of `SearchIndexContract` executes in each of its 28 earlier cases
the same statements the same number of times as before (the server's statement log of both trees). What it changed:

- `SearchIndex` says whose stored start may fail a time-filtered read, and `PostgresSearch` states its deviation
  from it (4.12; owner decision Q282). `MemorySearchRulesTest` has a fifth case, for the stored starts
  outside the reader's corpus that its third does not hold.
- The empty text lists the sessions of the filtered corpus that have a piece, not the whole filtered corpus as
  `SearchIndex.search` said. A session whose published generation has no piece (`publish(claim, Nil)`, which the
  contracts use) is in the corpus, counted by facets and by the tag catalog, and is a hit of no text on either
  store. `SearchIndexContract` holds it in a case of its own (29 definitions now), which fails on each leg under a
  store that lists such a session and under one that counts it.
- `SearchMaintenanceContract` and `IndexingReadPolicyContract` had been mutated in memory only. Fifteen mutations
  of the PostgreSQL adapters, one a guarantee, are each caught by a case of the contract they are for: a
  retirement that leaves a replaced generation's rows of `ch_search_chunks` (the maintenance's alone, and the step
  the worker shares), a superseded range's, a replaced lineage's tags, a rebuild's retired chunks or own tags; a
  worker's retirement without the ranges; a purge that leaves the source's generations, or their tags;
  `IndexedRead.verify` removed under `sourceSearch`, `search`, `facets` and `tags`, one at a time;
  `IndexedJobRead.effective` without the parked reading; `selectView` without `indexed-view-disabled`.
- Two mutations stay caught by no case, and no contract on both stores can catch them. A rebuild's switch that
  does not queue the generations it retires: on PostgreSQL the rebuild's case catches it (the own tags of a retired
  generation stored without a lineage stay); in memory only the count of `ContractStore.retirements` differs, and
  no port can tell, because a retirement is invisible to every read by the port's own words. PostgreSQL's pass
  through the vector index authorizing after its `LIMIT`: a read cannot tell where that pass authorizes, since the
  exact second pass completes whatever it returned while the reader may read at most 20,000 pieces, and above that
  the difference is `unavailable`, which the port allows. Measured beside it: in the corpus of the contract's case
  "authorization precedes a semantic leg's candidate bound" (one piece of the reader beside 1,001 nearly identical
  ones she may not read) the unchanged index pass does not deliver the reader's piece either, so that case holds
  on PostgreSQL through the exact pass alone; and over a spread corpus, with a `SemanticLegBudget` that ranks no
  visible set exactly, the edit is caught (`unavailable` where the unchanged pass answers). A PostgreSQL-only case
  of that shape would hold the first pass; none was added.

The mutation table, the scratch suites and the traces are outside the repository:
`.local/storage-ports/evidence/chronicle-search-followup/` of the main checkout.

Slice F8c (2026-12-02; owner decision Q282, option 1) corrected the start-time defect that the follow-up reproduced
(4.12 has the rule). What it changed:

- The domain of the time rule is one predicate, `SearchPolicy.places`. The entry asks it
  (`UploadValidation.metadata`, the one rule of `/api/ingest` and of an upload's declaration: a start outside it is
  `invalid`), the bounds ask it (`SearchPolicy.validate`: `invalid`), and both stores read a stored start outside it
  as no start.
- PostgreSQL's statements with a time bound changed in one fragment: the stored start is cast inside a guard
  (`PostgresSearch.start`: `CASE WHEN pg_input_is_valid(...) THEN ... END`), so no stored value fails a statement.
  F8's statement trace, run on the base and on the slice, differs in 30 statement lines of 27,175 (16 distinct
  statements, 74 occurrences of the fragment) and is byte-identical once the one substitution is applied to the
  base's; parameters and rows are the same. The PostgreSQL legs of the search, archive and tag suites execute, case
  by case, the same statements as before up to that substitution; no statement of the archive index holds a cast
  of a stored time.
- `ContractStore.ingestLegacy` stores a revision as a release before the rule stored it (the port's ingest refuses
  it now); on the base its rows are the rows of the port's own ingest.
- `SearchIndexContract` has 38 definitions: seven cases, one a kind of text, of another reader's corpus beside a
  stored session with such a start and of the session's own corpus; one of such starts in every place outside a
  corpus; one of the bounds. `ArchiveIndexContract` has 30 (heads with such starts, as the JVM's instants: it
  holds before the slice too), `ArchiveContract` 10 (the ingest's refusal), `UploadStoreContract` 27 (an open's
  refusal). `MemorySearchRulesTest` has 3: its two
  cases of a stored start, which held the in-memory index alone, are the contract's now, with the assertion the
  decision changes (every read answers). `SearchRulesPostgresTest` holds PostgreSQL to the predicate over 324,134
  texts and the filters over generated stored starts.
- `chronicle/scripts/check-start-time-domain.sql` counts the stored starts outside the domain, read-only
  (`StartTimeDomainCheckTest`).

Its evidence is outside the repository: `.local/storage-ports/evidence/chronicle-start-time-domain/` of the main
checkout.

### 3.3 Runner facts that bear on rule R4

- A PostgreSQL case without `CHRONICLE_TEST_JDBC` is skipped by `assume(false)` unless `CHRONICLE_REQUIRE_POSTGRES` is
  set, in which case it fails (`test/ArchiveContract.scala:539`).
  Both runner scripts set the variable (`chronicle/scripts/test-postgres.sh:49`,
  `chronicle/scripts/test-fast.sh:15`); a plain `sbt testOnly` skips. R4 asks for a leg that
  fails. A few fixtures already fail (`test/ClaimOrderLaneTest.scala:140`).
- `chronicle/scripts/fast-suites.txt` (`chronicle/scripts/fast-suites.txt:7`; 32 suites, run without PostgreSQL in the package gate) lists 7 of the 14 in-memory legs:
  `CollectorProgressDummyTest`, `DummyContextWorkerRecoveryTest`, `DummyPassageWorkerTest`,
  `DummyRebuildRetirementTest`, `DummyRunAuthorizationTest`, `ExpressionHintsDummyTest`, `OwnerProfilesDummyTest`. The
  other 7 (`ActivityDummyTest`, `ArchiveDummyTest`, `DummyAnnotationAttemptsTest`, `DummyIndexCheckpointsTest`,
  `MessageContextDummyTest`, `PassagePersistenceDummyTest`, `SessionMessageSearchDummyTest`) run only in the full suite.
- The naming is `…DummyTest`/`Dummy…Test` and `…PostgresTest`/`Postgres…Test` with a fixture trait per suite, not
  R4's `Memory…`/`Postgres…` over one adapter object.

## 4. Guarantees relied on

One subsection per guarantee. Each row names the integration point, what the code depends on, and the lines that show
it. 4.11 and 4.12 are two dependencies the task's list did not name and the code has.

### 4.1 An atomic change of several tables

| Integration point | What changes together | Evidence |
|---|---|---|
| Ingest | the source's head, the revision with its message, raw, record and fragment rows, its projection, the previous epoch's prune mark, the supersession of older jobs and the new job, the deletion of superseded jobs' annotation partials, the receipt | one transaction, `Database.scala:356-387`; the README states it as the durability contract (`chronicle/README.md:168`) |
| Head switch → jobs | older Queued or Running jobs end superseded (a leased Running one keeps its claim), their partials go, the new job is inserted with the order values it inherits | `Database.scala:305-316` |
| Upload part | epoch rows, pending parents, the part's receipt, the attempt's counters, digest state and lease | `Uploads.scala:202-234` |
| Upload commit | revision row, projection, tail ownership, head, prune mark, jobs, receipt, the attempt's phase | `Uploads.scala:237-285` |
| Upload refusal that must persist | an expired lease or a failed commit is written, the transaction commits, then the call fails | `Uploads.scala:105-106` |
| Claim | the job's state, attempt count, fence, indexing epoch and lease in one statement, in the transaction that read the claimed revision's envelope and binding | `Database.scala:556-561` |
| Accept an annotation | the checkpoint, the accepting reservation's provenance, the deletion of the window's partials and chain markers | `Database.scala:673-678` |
| Keep an annotation answer | the reservation row and the window's partial with its active chain | `Database.scala:662-666` |
| Discard checkpoints | own checkpoints, references, and the staged generation's resume point | `Database.scala:705-709` |
| Publication, P0 | the generation row, its lineage segments, the staged row; other runs' staged generations marked abandoned | `Database.scala:801-813`; `PassageStorage.scala:78-84` |
| Publication, each batch | the batch's rows and the step a resumed run starts at | `Database.scala:831-833`, `Database.scala:877-878` |
| Publication, the switch | the staged row, passage count, lineage version and segments, tag counts, retirement queues, `ch_sources.published`, the rebuild cohort and its retirements, the job's completion: "All of the switch or none" | `Database.scala:925-953`; `PassageStorage.scala:136-194`; `ReindexCohort.scala:89-101` |
| Failure records | the job's state, error, counters and hold; superseded jobs' partials | `Database.scala:968-981`, `Database.scala:997-1028` |
| Owner mutation with its receipt | the mutation and the row that makes its request id unrepeatable | `Auth.scala:345-355`, `Auth.scala:366-376` |
| Purge | the live upload aborted, the source tombstoned and unpublished, its chunks, generations, jobs and revisions deleted (and everything that cascades from them, 4.4) | `Auth.scala:429-435` |
| Group creation, invitation acceptance | group and first member; member and consumed invitation | `Auth.scala:403`, `Auth.scala:414` |
| Owner rebuild | the owner target and its epoch, every unfinished job superseded, one job per head upserted, the request and its fixed cohort | `ReindexCohort.scala:47-73` |
| Owner profile switch | the target and epoch, the other profiles' jobs superseded, the receipt | `OwnerProfileSwitch.scala:50-62`; `Auth.scala:322-335` |
| Retry of failed jobs | exactly the captured set requeued, or nothing | `RetryFailedJobs.scala:65-91` |
| Imperative accounts | the shared account row, Chronicle's `ch_users` projection and the owner target in the core's transaction; a rejection commits too (failure counters) | `Auth.scala:90-93`; `Auth.scala:189` |
| Start-up, phase 1 | one transaction under the start lock: every migration but 017 (001.sql's supersession of older unfinished jobs among them), the claim-order fill, the cleanup of superseded jobs' partials, the HNSW index, profile registration, the installation of declared users against imperative accounts, the user upsert, session deletion, token reconciliation, owner-target seeding. A failure inside it leaves none of it | `Database.scala:87-134` |
| Start-up, phase 2 | the projection backfill, outside the start lock: one check transaction that can refuse the start (`migration-required`), then one committed transaction per batch of 4 legacy revisions, each under the lock `archive-projection-backfill` | `Database.scala:136`; `ArchiveProjection.scala:109, 112, 13` |
| Start-up, phase 3 | a second transaction that takes the start lock again, repeats the candidate-index guard (which can refuse the start) and runs migration 017 with its index builds | `Database.scala:138-141` |

Not atomic by design, and safe only because each step is idempotent and fenced: publication as a whole (P0, batches,
search rows, switch are separate transactions; `Database.scala:757`), retirement
after the switch (`Database.scala:960`), every maintenance step
(`EpochMaintenance.scala:16`), the indexed-read epoch check in a
second transaction (`ReadSources.scala:5`).

**Start-up is three phases, not one transaction.** The start lock is `pg_advisory_xact_lock`: it is held per
transaction and released between the phases, so a start-up transaction of another process can run between them. A
start that fails in phase 2 or 3 (the backfill's check, the repeated index guard, migration 017) leaves phase 1
committed: the schema changes, the supersession of older unfinished jobs, the claim-order fill, the reconciled users,
sessions, tokens and targets, and every backfill batch that committed before the failure. What the code relies on
instead of one atomic start: each phase is atomic by itself, and every statement of a start is written to be run
again (the migrations say so, `migrations/026_staged_generations.sql:10`; the README,
`chronicle/README.md:198`), so the next start
converges. Only the progress lines are held back until the whole start succeeded
(`Database.scala:84`).

### 4.2 Mutual exclusion

**Advisory locks** (transaction-scoped; `Sql.lock` hashes a text key):

| Key | Serialises | Evidence |
|---|---|---|
| the constant `71393721` | each of the two start-up transactions against the same transaction of another process, not the start as a whole (4.1); the reseed command | `Database.scala:88, 138`; `ClaimOrderSeed.scala:27` |
| `ingest:<owner>:<source key>` | all writers of one source: `/api/ingest`, every upload operation, the upload sweep and the deletion of a purged epoch (the last two by try-lock, skipping a busy source) | `Database.scala:361`; `Uploads.scala:52, 111`; `EpochMaintenance.scala:116` |
| `uploads:<owner>` | the count of an owner's live attempts against opens and lease renewals; taken last | `Uploads.scala:153, 225` |
| `mutation:<owner>` | every owner mutation over WebSocket and HTTP, token mint and revoke, profile switch; the shared account core takes the same key through `lockOwners` | `Auth.scala:275, 284, 326, 348`; `Auth.scala:62` |
| `collector-progress:<owner>` | the 100-collector limit against concurrent first reports | `CollectorProgress.scala:11` |
| `archive-projection-backfill` | each batch of the start-up backfill across processes | `ArchiveProjection.scala:113` |
| `staging:<job id>`, shared by every staging transaction, exclusive by P0 | a new attempt's P0 waits for the staging statements of the job's earlier attempts that are still running in PostgreSQL | `Database.scala:230, 748, 802` |
| the indexing-preference key of an owner (shared `IndexingPreferenceSql`), shared by Chronicle, exclusive by a preference change | a claim, an authority check, a retry or a rebuild against a change of the owner's indexing choice | `ChronicleIndexing.scala:24`; `service-auth/IndexingPreferences.scala:80` |

**Row and table locks:**

| Lock | Protects | Evidence |
|---|---|---|
| source row `FOR NO KEY UPDATE` at the head switch | the switch against claims, authority checks and purge; chosen so that it does not wait for a publication writing its generation | `Database.scala:383`, comment `Database.scala:378`; `Uploads.scala:279` |
| source row `FOR NO KEY UPDATE`, job row `FOR UPDATE`, revision row `FOR SHARE` in every fenced operation | the claim's authority for the length of the write: no head switch, purge, reclaim or revision change in between | `Database.scala:586, 592, 595`; composed in `Database.scala:601` and called before and after each write (`Database.scala:615` sits between two calls) |
| user row `FOR SHARE`, owner-target row `FOR SHARE` | "the owner is enabled and its target is this profile and epoch" against a disable (an `UPDATE` of the user row) and against a rebuild or profile switch (the target row `FOR UPDATE`) | `IndexProfiles.scala:40, 42`; `OwnerProfileSwitch.scala:51`; `ReindexCohort.scala:20` |
| all of an owner's source rows, then all its job rows, in id order | a rebuild or a bulk retry against every ingest, claim and publication of that owner | `ReindexCohort.scala:58, 59`; `RetryFailedJobs.scala:74, 78` |
| staged-generation row `FOR NO KEY UPDATE` or `FOR SHARE` | a publication batch against the sweep and against a reclaim that invalidates staged chunks | `Database.scala:752`; `PassageStorage.scala:69` |
| job row `FOR SHARE` in the sweep; retirement rows `FOR UPDATE` | "a retry that makes the run live again waits and then finds it abandoned"; one deleter per retirement | `PassageStorage.scala:203, 355, 378, 397` |
| upload attempt row `FOR UPDATE` | one operation per attempt; purge aborts a live attempt in the writers' lock order | `Uploads.scala:113, 329`; `Auth.scala:430` |
| session row `FOR UPDATE`, user row `FOR SHARE` or `FOR NO KEY UPDATE` | a credential that stays valid until the mutation commits; "a concurrent logout must never recreate a session" | `Auth.scala:251, 253, 254`; `Auth.scala:208`; `Auth.scala:78` |
| token and user rows `FOR SHARE OF t,u` | a token with `OperateJobs` that stays unrevoked, and its owner enabled, until commit | `Auth.scala:361` |
| `LOCK TABLE ch_tokens` (`ROW EXCLUSIVE` in mint and revoke, `SHARE ROW EXCLUSIVE` at start) | start-up reconciliation of configured tokens against mint and revoke, "including identities not yet present" | `Auth.scala:261, 269`; `StaticTokens.scala:28` |
| group row and invitation row `FOR UPDATE` | member and invitation limits; one acceptance per invitation | `Auth.scala:396, 412` |
| checkpoint rows `FOR UPDATE` before a discard | a discard against a concurrent write of the same window | `IndexCheckpoints.scala:144` |
| revision rows `FOR UPDATE OF r` in the backfill | two backfills (the advisory lock above is taken first) | `ArchiveProjection.scala:114` |

**`SKIP LOCKED`** (take what is free, never wait):

| Where | What it buys | Evidence |
|---|---|---|
| the claim, today's order | a claimer passes sources another claimer or writer holds, then takes the job row the same way | `Database.scala:554, 558` |
| the claim, waiting order | per probe, inside a savepoint: the first candidate's source, then its job; a held job is passed, a changed one restarts the step, eight failed probes end `Contended` | `ClaimOrder.scala:77, 97, 49` |
| lease-exhausted cleanup, supersession of ended leases | bookkeeping that never holds up an ingest | `Database.scala:521, 542`; `ClaimOrder.scala:140` |
| pruning head candidates (maintenance, and the trigger of 4.11) | "skipping locked rows must never delay or narrow the new HEAD" | `EpochMaintenance.scala:32`; `migrations/017_head_literal_candidates.sql:11` |

**In-process exclusion** (one process only): the publication gate and the search-row writer permits (section 1), the
raw download permits, and `DummyArchive`'s `synchronized`.

### 4.3 Uniqueness, compare-and-set, idempotency

| Integration point | What is relied on | Evidence |
|---|---|---|
| Ingest receipt | a request id of a source is bound to one payload digest; a repeat returns the stored receipt, another payload is `conflict` | `Database.scala:362`; key `migrations/001.sql:11` |
| Head compare-and-set | `expectedRevision` equals the stored head, re-read under the row lock before the switch | `Database.scala:373`; `Uploads.scala:262` |
| Source identity | one source per (owner, source key): insert-if-absent, then read | `Database.scala:369`; `migrations/001.sql:9` |
| Job identity | one job per (source, revision, profile); the rebuild upserts on it | `migrations/001.sql:12`; `ReindexCohort.scala:69` |
| Fencing token | every job write is conditional on id, source, revision, profile, fence, run and indexing epoch, a Running state and a lease that the database clock finds valid; every claim, retry, hold and supersession increments the fence | `Database.scala:588, 590`; `Database.scala:557` |
| A failure record whose acknowledgement was lost | read again by the claim's fence and run instead of written twice | `Database.scala:1028, 1061` |
| Owner target epoch | a claim carries the target's epoch; a rebuild or switch increments it under the row lock | `Database.scala:582`; `ReindexCohort.scala:64` |
| Mutation receipt | a request id of an owner is bound to one operation digest; a repeat returns the stored result (a minted secret is not stored) | `Auth.scala:367`; `migrations/001.sql:8` |
| Rebuild and bulk-retry selection | the preview's hash over the selected rows must equal the hash recomputed under the locks, else `conflict`; a rebuild request id replays its recorded result | `ReindexCohort.scala:61, 50`; `RetryFailedJobs.scala:85, 90` |
| Accepted work | a checkpoint is immutable: insert-if-absent, then compare what is stored | `IndexCheckpoints.scala:96, 98` |
| Annotation ledger | attempt numbers are dense per window and epoch; a rejection, a kept answer and an acceptance are each recorded once and may be repeated with the same values | `AnnotationAttempts.scala:69, 124`; key `migrations/015_annotation_attempts.sql:11` |
| Annotation partial | a kept answer extends its chain by exactly one, or the write is refused | `AnnotationAttempts.scala:187` |
| Publication rows | "Rows are deterministic (`ON CONFLICT DO NOTHING`), so a resumed run rewrites the step it stopped in" | `Database.scala:760`; `PassageStorage.scala:263, 340` |
| Lineage | a version of a lineage is taken once; one staged generation per job and run | `migrations/028_generation_lineage.sql:20`; `PassageStorage.scala:141`; `migrations/026_staged_generations.sql:17` |
| Uploads | one live or committed attempt per intent, one live attempt per source (partial unique indexes); a part's ordinal is replayed by its digest | `migrations/025_uploads.sql:46, 47`; `Uploads.scala:80` |
| A unique violation used as the check | duplicate message ids in an epoch; a user name that is taken | `Uploads.scala:205` with `migrations/024_epoch_layout.sql:19`; `Auth.scala:92` |
| Collector progress | the newest sequence wins; a repeat acknowledges without writing | `CollectorProgress.scala:15` |
| Registries | an index profile and an embedding space are registered once and are immutable: insert-if-absent, then compare | `IndexProfiles.scala:67, 69` |
| Session creation | a session row is inserted only for an existing, enabled user: a conditional insert that must affect exactly one row | `Auth.scala:73` |
| Singletons | one security-epoch row | `migrations/009_transient_security_epoch.sql:2` |

### 4.4 Foreign keys and cascades

The migrations hold 58 `REFERENCES` clauses, 38 of them `ON DELETE CASCADE` (appendix B). The code depends on them
in four ways.

| Integration point | What is relied on | Evidence |
|---|---|---|
| Purge | four `DELETE`s (chunks, generations, jobs, revisions) remove the whole derived tree: search rows, pieces, passages and spans, context spans, tags, lineage rows, staged and retirement rows, checkpoints and their references, annotation attempts and partials, revision info, messages and fragments | `Auth.scala:434`; cascades at `migrations/002.sql:4`, `migrations/006_archive_projection.sql:14`, `migrations/010_index_checkpoints.sql:7`; the migrations say purge depends on it (`migrations/027_window_reuse.sql:8`, `migrations/028_generation_lineage.sql:35`) |
| Group deletion | members and invitations go with the group | `Auth.scala:419`; `migrations/001.sql:6` |
| Abandoned and retired generations | "chunks take their search rows and pieces with them, passages their spans" | `PassageStorage.scala:213`; `PassageStorage.scala:400` |
| Referential integrity that only the schema states | a checkpoint reference must name a stored checkpoint (checked at the end of the statement, so that one delete can remove both); an epoch revision must name an existing epoch; every owner column names an existing user. No main file handles a foreign-key violation (SQLSTATE 23503 occurs in none), so these keys are declared invariants, not refusals the code branches on | `migrations/027_window_reuse.sql:7`; `migrations/024_epoch_layout.sql:43` |
| Lock strength chosen around foreign-key locks | the head switch and the authority checks take `NO KEY UPDATE` on the source row so that they are "compatible with the key-share locks of an ingest's projection" | `Database.scala:507`, `Database.scala:584` |

Two tables deliberately have no foreign key (`migrations/024_epoch_layout.sql:7`,
`migrations/025_uploads.sql:15`): their integrity is the sweep's
job (2.10).

### 4.5 Isolation level, consistent snapshot

| Integration point | What is relied on | Evidence |
|---|---|---|
| Every fenced write | READ COMMITTED: a statement after a lock wait sees what committed during the wait, so "check, lock, check again" is sound | `Database.scala:750`; `Auth.scala:208`; `OwnerProfileSwitch.scala:52` |
| Every indexed read (search, archive, activity, hints, session reads, Find, context) | REPEATABLE READ: authorization, counts, ranking and payload come from one snapshot; then the indexing epoch is read again in a new transaction and a change fails the read | `ReadSources.scala:12-21` |
| Raw download | each window is a REPEATABLE READ transaction that re-checks the browser session, the visibility and the revision | `RawStream.scala:53-57` |
| MCP run authority | the live session and the security epoch are read in one snapshot | `RunAuthorization.scala:26` |
| Previews (retry-failed, rebuild, profile switch), rebuild status | the selection hash is computed over rows streamed in one snapshot; the preview functions refuse any weaker isolation | `Auth.scala:299, 307, 316`; `ReindexCohort.scala:41`; `RetryFailedJobs.scala:57` |
| Semantic search | "the snapshot freezes rows, not the index traversal": a second execution can come back short, and is then refused | `SemanticLeg.scala:40` |
| Archive search with witnesses | the page is kept in a transaction-local table "so witnesses and the count come from the same ANN execution" | `ArchiveIndex.scala:319` |
| Claimed messages | each window reads in a transaction of its own; a purge in between is detected by the row count | `RevisionContent.scala:110` |
| Context reads over WebSocket | the security epoch is read before and after, in separate transactions | `Application.scala:50, 53` |

### 4.6 The database clock

| Integration point | What is relied on | Evidence |
|---|---|---|
| Job leases and holds | one clock decides for all workers whether a lease is valid, when a hold ends and what a new lease is: `clock_timestamp()` in the predicates and in the writes | `Database.scala:272, 284, 590, 735`; hold ends: `Database.scala:1022, 1055` |
| The worker's own view of its lease | a monotonic deadline from before the claim or renewal, less a skew margin of 5 s, "never later than the stored end" | `Models.scala:573`, `Models.scala:857` |
| Claim order | `waiting_since` is the writing transaction's `now()`: every job of one rebuild or bulk retry gets the same instant | `Database.scala:315`; `ReindexCohort.scala:69`; `ClaimOrderSeed.scala:15` |
| Upload leases | expiry, renewal and the count of live attempts | `Uploads.scala:154, 228, 312`; `EpochMaintenance.scala:77` |
| Browser sessions | legacy expiry; a trigger condition evaluates liveness "including time spent waiting for a row lock" | `Auth.scala:108`; `migrations/014_renewable_sessions.sql:2` |
| Invitations | 24 hours from `now()`; expired ones are invisible | `Auth.scala:409` |
| Rebuild requests | `created_at` defaults to the database clock and orders "the latest request" | `migrations/012_reindex_cohorts.sql:7`; `OwnerReindex.scala:28` |

Time that already comes from the JVM and is passed in: a collector report's `receivedAt`
(`CollectorProgress.scala:10`),
the observation instant of Activity, truncated to PostgreSQL's microseconds (`Activity.scala:238`),
a token's `createdAt` (`Auth.scala:263`).

### 4.7 Long or extended transactions, savepoints, session state

| Integration point | What is relied on | Evidence |
|---|---|---|
| Publication staging | statements that run up to the publication timeout (5 min by default, 1 h at most) on a connection of the background admission, behind the publication gate | `Database.scala:43`; `Core.scala:81` |
| Ingest | one transaction projects a whole snapshot; the code avoids holding the source row lock during it | `Database.scala:377` |
| Start-up | two long transactions with a batched phase between them (4.1). The first runs every migration but 017 and the reconciliation, the last runs migration 017 and builds its indexes, both under the service's 30 s statement and 35 s socket timeouts: so a missing candidate index is built inside a start only on a table of at most 1 GiB; above that, or when the index is invalid, the start is refused with the operator's commands. The backfill commits every 4 revisions, so no transaction grows with the archive | `Database.scala:151, 77, 154` |
| Failure records | one try by a deadline, whose outcome is unknown when the deadline cuts the commit | `Database.scala:35`; `service-runtime/JdbcTransient.scala:26` |
| The switch | a savepoint: "its last statement can still find the lease ended", and then nothing of the switch stays | `Database.scala:935, 952` |
| Claim probes (waiting order) | a savepoint per probe: a passed or changed candidate releases its source lock without ending the claim transaction | `ClaimOrder.scala:163, 164` |
| Owner mutations | a `conflict` of a bulk retry or a rebuild is rolled back to a savepoint and stored as the receipt's result: "a rejected request ID must never become executable again" | `Auth.scala:383, 381` |
| Reads with a second attempt | a statement timeout inside a savepoint leaves the transaction usable | `SemanticLeg.scala:56`; `SessionMessageSearch.scala:94` |
| Server-side cursor | the admitted read declares a cursor, fetches a header row with the byte total, admits it, then fetches the rows | `ReadMaterialization.scala:27, 28` |
| Temporary tables | the cohort of a rebuild, the selection of a bulk retry, the page of an archive search; the bulk retry checks the `TEMP` privilege first | `ReindexCohort.scala:67`; `RetryFailedJobs.scala:76, 71`; `ArchiveIndex.scala:323` |
| Streaming result sets | rows fetched in batches while the transaction is open (fetch size 32 to 256) | `RevisionContent.scala:60`; `ReindexCohort.scala:15` |
| Transaction-local settings | planner switches and memory settings scoped to the transaction (4.10) | `RevisionContent.scala:30` |

### 4.8 Full-text search, trigram matching, vector search, JSONB

| Feature | Where it is used | Evidence |
|---|---|---|
| Full-text search | chunks are indexed as `to_tsvector('english', text summary tags)`; queries are `websearch_to_tsquery('english', …)` with `@@` and ranked by `ts_rank_cd`; a GIN index serves them | write `PassageStorage.scala:263`; read `Search.scala:76, 80`; index `migrations/002.sql:12` |
| Trigram matching | literal search over lower-cased fragments with `LIKE … ESCAPE`, narrowed by partial GIN `gin_trgm_ops` indexes over head candidates; the pending list of the index is tuned per transaction and merged by maintenance | read `ArchiveIndex.scala:198`, `SessionMessageSearch.scala:101`; indexes `migrations/024_epoch_layout.sql:40`, `migrations/017_head_literal_candidates.sql:40`; tuning `EpochWriter.scala:200`, `EpochMaintenance.scala:48` |
| Vector search | embeddings stored as `vector`; an HNSW index over `l2_normalize(embedding)::halfvec(d)` created at start for the configured dimension; candidates by the index, authorization evaluated per index tuple, exact cosine `<=>` for the exact pass; scan budgets through `hnsw.*` settings | index `Database.scala:111`; read `Search.scala:86, 89`, `Search.scala:72`; budgets `SemanticLeg.scala:31, 65` |
| JSONB documents | revisions (legacy snapshot, envelope), messages, chunk values, metadata, receipts, results, reports, resume points, cuts, partials, declarations, token info | `migrations/001.sql:10`, `migrations/024_epoch_layout.sql:17`, `migrations/026_staged_generations.sql:16` |
| JSONB operators in queries | `->>` filters and sort keys, `@>` tag containment, `jsonb_array_elements(_text)` to unnest tags, messages and files, `jsonb_set` on the resume point, `jsonb_agg`/`to_jsonb` to build results | `Search.scala:62`; `RevisionContent.scala:55`; `PassageStorage.scala:101`; `ArchiveIndex.scala:258` |
| Text stored instead of JSONB on purpose | accepted checkpoints keep "numeric lexemes (scientific notation and negative zero)" | `migrations/010_index_checkpoints.sql:17` |
| Byte-level text functions | context excerpts cut at UTF-8 boundaries, raw windows cut from segments, sizes measured before fetching | `MessageContext.scala:54`; `RawStream.scala:151`; `RevisionContent.scala:143` |
| Other PostgreSQL-only constructs inside the adapters | `MERGE` for lineage tag counts; `ctid` to bound deletes and to address segment rows; multi-argument `unnest`; `DISTINCT ON`; writable CTEs | `PassageStorage.scala:191, 177, 220`; `ClaimOrder.scala:75`; `RetryFailedJobs.scala:80` |

### 4.9 More than one process or worker writing at once

| What | How the code depends on it | Evidence |
|---|---|---|
| `serve` beside `serve-standby` | both serve the writable API on the same database; only `serve` runs the worker | `Main.scala:31, 71` |
| `migrate` beside a serving process | a one-shot process on its own small pool "so a migration beside a serving process stays within the role's headroom"; the start lock serialises each of its start-up transactions with those of any other start, not the start as a whole (4.1) | `Database.scala:173` |
| A start beside a running worker | every start ends "superseded" the jobs of older revisions that are Queued or Running, "as their leases belong to the previous process" (README). The statement is in a migration file that runs at every start and has no lease predicate. So a `serve-standby` or a `migrate` started beside a `serve` ends such jobs of the running worker while their leases are valid (inferred from the statement; not run) | `migrations/001.sql:20`; `chronicle/README.md:180` |
| Several worker lanes in one process, and several workers | claims never wait for each other (`SKIP LOCKED`, 4.2); every write of a claim is fenced (4.3); "Drain all old workers before deploying the reservation-aware worker" (README) | `ClaimOrder.scala:43`; `chronicle/README.md:192` |
| Lease renewal while the pool is busy | a connection that nothing else may take, "so they never wait behind publication statements, failure records or any other transaction" | `Database.scala:44`, `Database.scala:181` |
| Parallel writers inside one publication | up to 4 search-row writers of the process, each its own transaction, share the claim and the staged generation | `PassageStorage.scala:26`; `Database.scala:912` |
| An earlier attempt's statements still running in PostgreSQL after its worker gave up | the new attempt waits for them on the staging lock, or records a transient failure | `Database.scala:228` |
| Maintenance beside writers, and in every serving process | bounded statements, `SKIP LOCKED`, a try-lock per source, row locks on retirement rows | `EpochMaintenance.scala:66` |
| One pool per process | a second service pool in the same process is refused (`pool-already-open`) | `Database.scala:168` |
| Rows written by older releases | several paths read rows a previous release wrote and tolerate missing values (claim-order columns, lineage tags, the metadata horizon); the reseed command exists because "an older release retried or rebuilt jobs on a migrated database" | `ClaimOrderSeed.scala:24`; `PassageStorage.scala:15` |

Process-local state of section 1 multiplies with processes: two serving processes have two publication gates, two
job-operation budgets, two sign-in windows and two cursor keys (a Find cursor issued by one is refused by the other,
inferred from `SessionMessageSearch.scala:36`).

### 4.10 Statement and lock timeouts used as behaviour

| Integration point | Behaviour that a timeout produces | Evidence |
|---|---|---|
| Indexing jobs | a cancelled statement (SQLSTATE 57014), a connection-class state, a full or timed-out admission is a "transient database failure": the job is held with back-off and its attempt refunded | `service-runtime/JdbcTransient.scala:18`; `Models.scala:596` |
| Publication P0 | a lock timeout (55P03) on the staging lock becomes `leftover-staging`, also transient | `Database.scala:232, 803`; `Models.scala:862` |
| Failure records | a try whose lock wait ran out is tried again while the lease lasts | `Models.scala:646` |
| Admitted (MCP) reads | every statement is bounded to 5 s by `SET LOCAL statement_timeout` | `ReadMaterialization.scala:20` |
| Archive search, Find, context, hints | a tightened statement timeout; SQLSTATE 57014 is answered as `deadline` | `ArchiveIndex.scala:288`; `SessionMessageSearch.scala:110`; `MessageContext.scala:111`; `ExpressionHints.scala:164` |
| Find in a current epoch | a 1 s scan deadline that, when it fires, switches the query to the trigram candidates | `SessionMessageSearch.scala:96` |
| Semantic second pass | its own deadline; a timeout is `unavailable`, "never a silently partial window" | `SemanticLeg.scala:71` |
| HTTP | connection-class SQLSTATEs and admission failures are answered 503 with `Retry-After` | `Http.scala:546` |
| Planner and memory settings chosen per statement | `enable_sort=off` to force the ordered index path of a claim candidate and of epoch pages; `work_mem` for lexical search; the GIN pending-list limit for writers | `ClaimOrder.scala:167`; `ArchiveSearch.scala:17` |

Business logic names PostgreSQL in these paths: the `Worker` imports `JdbcFailure` and `JdbcTransient` and reads
SQLSTATEs (`Models.scala:15`), and `Http` matches on them.

### 4.11 Logic that lives in the database

The task's list did not name this dependency. 23 `CREATE TRIGGER` statements (26 triggers in effect: one statement
runs for six tables, one trigger is redefined twice), 7 functions and 77 `CHECK` clauses (appendix B) carry rules
that no Scala code restates.

| Rule | Where it lives | Who depends on it |
|---|---|---|
| The **security epoch**: one counter that advances in the same transaction as any insert, update or delete of a membership, any change of a user row, any deleted session, any session update that shortens or imposes an expiry, any change of a source's owner or tombstone, any deleted source, revision or generation, and any `TRUNCATE` of those tables | `migrations/009_transient_security_epoch.sql:7-57`; the session condition in `migrations/020_persistent_sessions.sql:8` | MCP run authority (`RunAuthorization.scala:17`), context reads over WebSocket (4.5). No Scala code increments it |
| The **indexing epoch**: a second counter advanced when an owner's Chronicle indexing preference changes its epoch, by a trigger on the shared preference table | `migrations/032_indexing_eligibility.sql:8-22` | every indexed read (`ReadSources.scala:10`) |
| **Head candidates**: when a source's revision changes, the fragments of the new head become literal-search candidates and the older ones stop being, skipping locked rows | `migrations/017_head_literal_candidates.sql:1-30` | archive search over legacy revisions (`ArchiveIndex.scala:198`); the head switch only updates `ch_sources.revision` |
| **Immutable revisions and epochs**: an update that changes a revision's identity, content or counts, an epoch's identity, or any epoch row (but a fragment's candidate flag) is refused with SQLSTATE 23514 | `migrations/024_epoch_layout.sql:77-117` | the binding check of every fenced write assumes it (`Database.scala:596`) |
| **Committed epoch rows cannot be deleted**: a row below a count of any revision of its epoch | `migrations/024_epoch_layout.sql:121-141` | the sweeps delete "staged" rows by a floor and rely on the guard as the backstop (`EpochMaintenance.scala:65`) |
| **A start supersedes older unfinished jobs** | `migrations/001.sql:20` | 4.9; it commits with the first start-up transaction even when the start fails later (4.1); `AnnotationPartials.supersededAtStart` cleans up after it (`AnnotationAttempts.scala:206`) |
| **Layout invariants as `CHECK`**: a revision is either legacy or epoch, never mixed; an upload is Open exactly while it has no terminal time and Committed exactly while it has a receipt; a generation that is not retired is in a current format; progress bounds of a job; attempt numbers 1 to 10; the shape of a partial | `migrations/024_epoch_layout.sql:62`; `migrations/025_uploads.sql:42, 43`; `migrations/028_generation_lineage.sql:77`; `migrations/003_index_progress.sql:5`; `migrations/015_annotation_attempts.sql:7` | start-up refuses a database that would violate two of them (`Database.scala:69`); tests assert the refusals by SQLSTATE 23514 |
| **Generated identities and defaults**: a job's `run_id`, a revision's `binding_id` | `migrations/010_index_checkpoints.sql:2`; `migrations/013_revision_bindings.sql:4` | claims return `run_id`; every fenced write compares the binding |
| **Autovacuum tuning as a correctness input**: dead search rows "cost the ANN scan budget until vacuumed" | `migrations/026_staged_generations.sql:21` | the semantic leg's completeness (`SemanticLeg.scala:9`). Since F4's follow-up `StorageMaintenance` states what follows for a maintenance pass: it changes no hit, and a semantic search may be refused `unavailable` until the pass has removed the entries of staged and of replaced generations and the store has reclaimed them |

### 4.12 PostgreSQL-defined results that are part of what callers observe

Also outside the task's list. These are not mechanisms behind a port; they are values a caller can see, computed by
PostgreSQL functions, which a second implementation must reproduce exactly or the contract must be rewritten to allow
a difference.

| Observable | Computed by | Evidence |
|---|---|---|
| Case folding of archive text: the stored fragments are the database's `lower(… COLLATE pg_unicode_fast)` of the message text, read back and cut by the JVM | PostgreSQL | `EpochWriter.scala:180`; `ArchiveProjection.scala:72` |
| Find's matching rule, named in the API as `normalized-message-text/pg-lower-strpos/v1` and bound into cursors | PostgreSQL `lower` and `strpos` | `SessionMessageSearch.scala:28, 73` |
| The byte budget of admitted reads: bytes of `to_jsonb(row)::text`, charged before any row is fetched; a message page is cut by the same measure | PostgreSQL's JSON text rendering | `ReadSources.scala:44`; `Database.scala:457`; the double copies the framing by hand (`test/ArchiveContract.scala:28`) and the dual contract expects it (`test/SessionMessageSearchTest.scala:24`) |
| The lexical query language and its ranking | `websearch_to_tsquery('english')`, `ts_rank_cd` | `Search.scala:76` |
| Orders that pages and cursors depend on: tags bytewise (`COLLATE "C"`), sort keys lower-cased by the database, relevance scores as PostgreSQL `numeric` text inside cursors | PostgreSQL collations and `numeric::text` | `Search.scala:207`; `ArchiveIndex.scala:261`; `ArchiveIndex.scala:24` |
| Timestamps at microsecond precision | `timestamptz` | `Activity.scala:232` |
| Hint values: prefix match and order by the database's lower-casing | PostgreSQL | `ExpressionHints.scala:177` |

**After slice F11 (2026-11-30): the fold and Find's match are the port's.** The first two rows are defined in
backend-neutral code now (owner decision Q254): `TextFold.fold` is the case fold, `TextFold.position` the place of a
literal under it, `SessionMessageSearchPolicy.matches` Find's rule, for which the wire name
`normalized-message-text/pg-lower-strpos/v1` stands. PostgreSQL goes on folding and matching in SQL; `TextFoldPostgresTest`
holds its expressions equal to the definition, `TextFoldTest` holds the definition to fixed values without a store.

Measured on PostgreSQL 18.7 (`unicode_version()` 16.0) against the pinned GraalVM CE 25.0.5, whose `java.lang.Character`
follows Unicode 16.0 (raw results outside the repository: `.local/storage-ports/evidence/chronicle-text-fold/` of the
main checkout):

- One code point alone, all 1,112,063 scalar values but U+0000: PostgreSQL's fold is the JVM's
  `String.toLowerCase(Locale.ROOT)` for every one, and `Character.toLowerCase(int)` for every one but U+0130 (two code
  points, U+0069 U+0307). 1,460 do not fold to themselves.
- In a text the two differ, and only at a capital sigma: of 926,929 texts (all of up to 4 of 23 chosen characters, all
  of 5 to 7 of 6 of them, 300,000 generated ones) 75,138 fold differently, each of them with a U+03A3. PostgreSQL reads
  the standard's Final_Sigma from the code points beside the sigma: it passes case-ignorable ones, and one that is
  also cased counts as case-ignorable only. The JDK reads the sigma's word (`ConditionalSpecialCasing.isFinalCased`
  asks a word `BreakIterator`). So `Α1Σ` is `α1σ` in PostgreSQL and `α1ς` in the JVM, and `ΟΣ_ΑΒ` is `ος_αβ` and `οσ_αβ`.
- For that rule PostgreSQL has three classes of code points, and they are the JVM's general categories and case
  properties exactly: 2,749 case-ignorable (Mn, Me, Cf, Lm, Sk and seventeen punctuation characters), 4,311 cased and
  not case-ignorable, the others neither.
- `strpos` counts characters (code points) from 1, gives 0 for no occurrence and 1 for the empty needle, in the empty
  text too. On 926,933 pairs of a text and a query the definition agrees with it on all; a position in UTF-16 units
  would differ on 139,801, and the JVM's lower case with `indexOf` differs on 13,513 (on 13,025 of them in whether the
  query occurs at all).
- The definition is therefore the JVM's mapping with two exceptions that are written out (U+0130; the sigma rule with
  its seventeen punctuation characters): no mapping table is committed. It follows the JDK's Unicode version;
  `TextFoldTest` pins that with a digest over every code point, so a JDK of another version fails a test.

**For the search slice (F8): the other results that a collation or the database's lower-casing decides.** Nothing of
this was changed by F11. "Covered" says whether `TextFold` already states what the port would have to fix.

| Place | What decides today | What the port would fix under Q254 | Covered by `TextFold` |
|---|---|---|---|
| Archive, lexical membership of a text operand (`PostgresArchiveIndex.compile`) | `fragment.value LIKE lower(pattern)` over the head's stored fragments | the operand matches a head when its fold occurs in one stored fragment of the head: every occurrence of at most 512 code points, a longer one only where one fragment holds it whole | yes: `position` over `ArchiveProjection.fragments` of `fold`; the fold of the LIKE pattern is the pattern of the fold (926,929 texts) |
| Archive, literal evidence: which messages (`ArchiveSearchWitnesses.literalSelection`) | `strpos(lower(text),lower(operand))>0`, the first by operand and position | Find's rule | yes |
| Archive, literal evidence: the span (same function) | `strpos-1` and `char_length` of the folded operand, mapped to code points of the text by the lengths of folded prefixes, then to UTF-8 byte offsets | the span rule: the smallest run of whole code points of the stored text whose folds hold the occurrence, in UTF-8 bytes (by `CONTRACT.md`, an occurrence that begins or ends inside the fold of U+0130 takes the whole letter; not measured here) | its inputs: `position`, and a fold has one code point for each code point of its text and two for U+0130 (pinned). The span function is not written |
| Archive and Activity, a field's text (tag, project, branch, producer, model, format; Activity's reason) | `lower(column)=lower(?)` | equal folds | yes |
| Activity, a bare text of an expression (`PostgresActivity.text`) | `lower(value) LIKE lower(pattern)` over the row's values and tags | the fold of the text occurs in the fold of a value | yes; the in-memory index does so since F11 |
| Archive and Activity, sort keys of text (title, owner, project, branch, producer, format, model, first tag; state, reason, classification, phase) | `lower(value COLLATE pg_unicode_fast)`, ordered under that collation; a cursor carries the key, or an anchor from which the key is read again | the key is the fold; the order is by code point (measured: `pg_unicode_fast` orders all scalar values by code point, as `"C"` does), which is not the order of UTF-16 units; nulls last, ties by id; a cursor's key is the fold | the key. The order and the cursor formats are F8's |
| Archive, the order of a row's tags (the `corpus` of `PostgresArchiveIndex`) | `ORDER BY lower(tag COLLATE pg_unicode_fast),tag`: both keys under `pg_unicode_fast`. The tags are a `UNION` of the metadata's tags (default collation) and the generated ones, whose columns are declared `COLLATE "pg_unicode_fast"` (`ch_generation_tags.tag`, migration 006; `ch_lineage_tags.tag`, migration 028), and that collation prevails for the union's column | an order for tags of one fold (`Tag`, `tag`): by code point | the first key; the second needs none: it is by code point in every database already (below) |
| Tag search (`PostgresSearch.tags`) | match: `strpos(lower(tag),lower(?))>0`, so the empty query matches every tag; distinct values, order and cursor under `COLLATE "C"` | match: Find's rule; values distinct as stored; ordered by code point of the tag itself; the cursor is the last tag | the match. The order needs no fold |
| Facets (`PostgresSearch.facets`) | `GROUP BY value ORDER BY n DESC,value LIMIT 100`: the values of equal count, and which of them the limit keeps, by the database's default collation | an order for values of equal count: by code point | not a fold |
| Hint values (`PostgresExpressionHintStore.read`) | `starts_with(lower(value),lower(?))`; `DISTINCT` and both order keys under `COLLATE "C"` | prefix under the fold; distinct as stored; ordered by fold, then by value, both by code point | yes; stated on `ExpressionHintStore.read`, and the in-test store does so since F11 |
| Hint field names, operators and fixed values (`CorpusExpressionHintIndex.matching`) | the JVM's `toLowerCase(Locale.ROOT)`, in backend-neutral code already | nothing: the candidates are ASCII, and the JVM and the fold differ only on a prefix with a capital sigma, which begins no ASCII text under either | same answers; it could call `TextFold.fold` |
| Activity, the collector a head belongs to (`ActivityMetadataCorpus.base`) | the longest reported id that is a prefix, `length` in characters, ties under `COLLATE "C"` | no fold | n/a |
| Recorded yolo profile, owner, collector and profile predicates; the filters of indexed search | exact equality | exact | n/a |
| The lexical query language, ranking, relevance scores in cursors | `websearch_to_tsquery('english')`, `ts_rank_cd`, `numeric::text` | backend-defined (Q254) | n/a |

The database's default collation is `C` in the test clusters (`initdb --no-locale`) and `C.UTF-8` in a cluster that the
repository's provider creates (`nix/postgres/provider.py`). Both order single code points by code point (measured for
`C.utf8` over all scalar values), so fixing code point order for facet values of equal count and for Archive's sort
by status (four ASCII names) changes neither kind. A database created with another locale orders those two
otherwise; no production database was inspected. The tags of one fold are not among them: their second key is
under `pg_unicode_fast`, which orders by code point whatever the database (the row above).

**After slice F8 (2026-12-01): the rows of the table are the port's.** Each is defined in backend-neutral code that
the in-memory indexes apply and the contracts check on both stores; `SearchRulesPostgresTest` holds PostgreSQL's SQL
equal to the definitions over generated inputs.

| Row | Definition | Held on both stores by |
|---|---|---|
| Archive, lexical membership | `ArchiveProjection.holds` | `ArchiveIndexContract` "exact literals preserve ..." |
| Archive, literal evidence: which messages; the span | `TextFold.position`; `TextFold.occurrence` (the span function, written now) | `ArchiveIndexContract` "positive literal evidence is query-local exact original UTF8 ..." |
| Archive, a field's text | `TextFold.same`, in `ArchiveRows.holds` | `ArchiveIndexContract` "every column orders a page as the port says ... a field means what the port says of the row" |
| Archive, sort keys of text; the order; the cursor's key | `ArchiveRows.key`, `ordering`, `after` over `TextOrder.codePoints`; `ArchivePaging` | the same case, "every global header sort pages ...", "referenced archive keys ..." |
| Archive, the order of a row's tags | `ArchiveRows.tags` | the same case |
| Tag search | `TagSearchPolicy.matches`, `TagSearchPolicy.order` | `SearchIndexContract` "tag catalog: ..." (10 cases) |
| Facets | `SearchPolicy.facetOrder` | `SearchIndexContract` "facets list a field's 100 values ..." |
| Hint values; Activity's text, fields and sort keys | stated since F11 on `ExpressionHintStore.read` and `ActivityIndex`; since the slice's first review the in-memory sides order by `TextOrder.codePoints` (the in-test hint store, `ActivityEvaluation`), where PostgreSQL orders in SQL | `ExpressionHintsContract`, `ActivityContract`; on PostgreSQL also `SearchRulesPostgresTest` (the hint values; Activity's collectors and a job list by a text key) |
| Search, the times of a filter (`after`, `before` against the published revision's `startedAt`) | `SearchPolicy.microsecond`: what PostgreSQL's cast to `timestamptz` computes, which at half a microsecond is not the decimal rounding (of the 1,000,000 fractions `.dddddd5`, 11,550 are not at the even microsecond), with the cast's reading of a second 60. Its domain is `SearchPolicy.places` (not the year `0000` or a year with a sign, no offset of 16 hours or more, no second 60 with a fraction): a bound outside it is `invalid`, an ingest and an upload refuse a start outside it, and a stored start outside it is no start to a filter (owner decision Q282) | `SearchIndexContract` "a time filter places a start and a bound where SearchPolicy.microsecond does ...", "a stored start that the time rule does not place ..." (nine cases) and "a time bound that the time rule does not place is `invalid` ..."; on PostgreSQL `SearchRulesPostgresTest` (the cast over every half and 240,000 generated texts; the domain and `PostgresSearch.start` over 324,134 texts; the filters through `PostgresSearch`, over generated bounds and over generated stored starts) |
| The lexical query language, ranking, relevance scores in cursors | backend-defined: `ArchiveRanking` names the rule in a relevance cursor (PostgreSQL's keeps version 3 without a name; any other rule's is version 4 with its name), and each index refuses the other's | `ArchiveIndexContract` "a relevance-ordered page ... names its ranking in a cursor no other order or rule accepts" |

Two rows are fixed in the port and **not enforced in PostgreSQL's SQL**, because enforcing them would change an
answer in a database whose default collation is not `C` or `C.UTF-8` (the owner's decision): facet values of equal
count with the 100 the limit keeps, and Archive's sort by status. PostgreSQL orders them by the database's default
collation, which equals the port's code point order in the test clusters and in clusters the repository's provider
creates. To make PostgreSQL obey the port everywhere, two `ORDER BY` would take `COLLATE "C"` (`PostgresSearch.facets`,
the status key of `PostgresArchiveIndex.sort`); in a database created with another locale that moves which facet
values of a tied count are among the 100 and how they follow one another, and (for no locale known to order four
capitalised ASCII words otherwise) nothing for the status. Not changed.

The second key of a row's tags (`Tag` before `tag`) is not a third such row, as this section said until the slice's
first review: PostgreSQL enforces it in every database, and no edit of `PostgresArchiveIndex.corpus` is proposed. The
key is sorted under `pg_unicode_fast`, not under the default collation, because the generated tags' columns carry
that collation and a non-default implicit collation prevails in the `UNION` with the metadata's tags. Measured in a
database of the ICU locale `und`, with the two columns as the migrations declare them and `corpus`'s own expression:
`pg_collation_for` of the sorted column is `pg_unicode_fast`, for a generation of a lineage, for one without and for
a row without generated tags, and `TAG b B Tag tag` come out `B b TAG Tag tag`, where the default collation would
give `b B tag Tag TAG`.

**A start that the time rule does not place** (owner decision Q282, slice F8c, 2026-12-02). `java.time.Instant.parse`
reads texts that PostgreSQL's cast to `timestamptz` refuses: the year `0000`, a year with a sign, an offset of 16
hours or more, a second 60 with a fraction of a microsecond or more. The rule since the slice, one predicate
(`SearchPolicy.places`, the domain of `SearchPolicy.microsecond`) asked in three places:

- *Entry.* An ingest and the open of an upload refuse a start outside the domain: `invalid`, "start time out of range"
  (`UploadValidation.metadata`). A start inside it is stored as before. The end of a session and a message's time
  are bound by no filter and stay any instant.
- *Stored starts.* A session whose stored start is outside the domain (a release before the rule admitted every
  instant) is, to a filter, a session without a start: it passes neither `after` nor `before`, and every filter
  without a time bound. No read fails for a stored start, the reader's own or any other (`SearchIndex`, *Times*).
- *Bounds.* A bound outside the domain is `invalid`, "time filter out of range" (`SearchPolicy.validate`), in
  every read and whatever its corpus.

How PostgreSQL keeps it: every statement with a time bound compares `PostgresSearch.start` of the stored text,
`CASE WHEN pg_input_is_valid(text,'timestamptz') THEN (text)::timestamptz END`, with the cast bound. The guard asks
the cast's own input function (PostgreSQL 16 and later; the repository pins 18), CASE fixes the order, and a text the
cast does not read gives NULL, which passes no bound as the start of a session without one passes none. Of the texts
the JVM reads, the only ones a release ever stored as a start, the cast reads exactly the domain:
`SearchRulesPostgresTest` compares the predicate, the cast and `PostgresSearch.start` over 324,134 texts at every
end of the domain (194,128 that the JVM reads: the cast reads 108,539 of them and refuses 85,589, each of one of the
three kinds), and the filters through `PostgresSearch` over generated stored starts. The cast reads texts that the
JVM does not (25,324 of the 130,006 others generated, a date without a time among them); no release stored one as a
start, and the check script below counts such a text apart. The in-memory index applies the predicate itself.

What it replaced. Until the slice the port left a stored start of the reader's own corpus to the backend (the
in-memory index refused the read `projection`, PostgreSQL's statement failed) and forbade a failure for any other;
PostgreSQL's `facets` and `tags` failed all the same, its known deviation: their corpus relation casts the start of
every row of `ch_revision_info` that its plan scans, so one stored revision took the time-filtered facets and tag
catalog from every reader (`StorageFailure` of class `Fault`, states 22007, 22008 and 22009; over the WebSocket
`Error(unavailable, "operation failed")`, over `/mcp` a tool result marked `isError`), those who may not read the
session included. The follow-up of F8's review reproduced it
(`.local/storage-ports/evidence/chronicle-search-followup/reproduction/` of the main checkout); the slice's cases
fail on its base for that reason (`.local/storage-ports/evidence/chronicle-start-time-domain/reproduction/`).

What holds it on both stores: `SearchIndexContract`, for seven texts of the four kinds, another reader's corpus
beside a stored session with such a start (an unpublished head, then published), then the session's own corpus and a
reader it is shared with, every read (search in each mode, facets, the tag catalog) under filters with and without
bounds; such starts in every place outside a corpus (an unpublished head, a head newer than a publication, a
replaced revision, a purged session, another owner's head, a shared session whose owner's indexing is off); and each
kind of bound `invalid`. `ArchiveContract` (an ingest) and `UploadStoreContract` (an open) hold the entry on both
stores. The stores get such a revision from `ContractStore.ingestLegacy`.

The archive is another rule and did not change: its times are the instants the JVM reads, the last timestamp a
number the store derives at the ingest, a bound of an expression any instant or a date (`ArchiveIndex`, *Times*). A
start outside the domain is there the instant it reads as, and `ArchiveIndexContract` has heads with such starts
listed, ordered and bounded by it. So a second 60 that the rule places (no fraction) is read one second apart by a
filter of search (the start of the next minute) and by the archive (the second 59): found by F8, reported, not
decided.

For the operator: `chronicle/scripts/check-start-time-domain.sql` counts, read-only, the stored revisions, the heads
and the published revisions with a start outside the domain, by kind, their owners, and the open upload attempts
that declare one (an attempt that the earlier release opened still commits within its lease; `docs/operations.md`
says when to run it).

Outside the search slice the default collation also orders collector reports (`PostgresCollectorProgressStore.status`,
with a limit of 100), a group's members (`Auth.groups`) and the owners a claim asks in turn (`claimHead` of
`PostgresArchive`, `ClaimOrder.eligible`).

## 5. Numbers

### 5.1 SQL calls per file (main code)

**Method.** A SQL call site is one lexical occurrence, in `chronicle/server/src/main/scala/chronicle/*.scala`, of
`Sql.exec`, `Sql.rows`, `Sql.one` or `Sql.lock`, or of `.prepareStatement(` / `.createStatement(` outside the `Sql`
helper (the helper's own two `prepareStatement` calls are excluded). It counts places in the source, not statements
executed: a call in a loop is one, a statement string with a conditional suffix is one. Appendix B has the commands.

| File | `exec` | `rows` | `one` | `lock` | raw JDBC | SQL call sites | Lines naming `Connection` |
|---|---:|---:|---:|---:|---:|---:|---:|
| `Database.scala` | 28 | 9 | 48 | 2 | 1 | 88 | 52 |
| `PassageStorage.scala` | 36 | 18 | 14 | 0 | 1 | 69 | 34 |
| `Auth.scala` | 32 | 4 | 26 | 5 | 0 | 67 | 24 |
| `Uploads.scala` | 16 | 0 | 20 | 4 | 5 | 45 | 13 |
| `AnnotationAttempts.scala` | 15 | 2 | 5 | 0 | 0 | 22 | 16 |
| `ReindexCohort.scala` | 10 | 0 | 7 | 0 | 1 | 18 | 10 |
| `ArchiveProjection.scala` | 4 | 1 | 2 | 1 | 4 | 12 | 7 |
| `EpochMaintenance.scala` | 5 | 3 | 4 | 0 | 0 | 12 | 4 |
| `IndexProfiles.scala` | 2 | 0 | 10 | 0 | 0 | 12 | 8 |
| `EpochWriter.scala` | 4 | 0 | 2 | 0 | 4 | 10 | 8 |
| `IndexCheckpoints.scala` | 4 | 1 | 5 | 0 | 0 | 10 | 9 |
| `RevisionContent.scala` | 2 | 2 | 5 | 0 | 1 | 10 | 14 |
| `ArchiveIndex.scala` | 3 | 2 | 4 | 0 | 0 | 9 | 4 |
| `ClaimOrder.scala` | 3 | 2 | 2 | 0 | 1 | 8 | 7 |
| `RetryFailedJobs.scala` | 2 | 0 | 4 | 0 | 2 | 8 | 8 |
| `StaticTokens.scala` | 3 | 1 | 4 | 0 | 0 | 8 | 2 |
| `CollectorProgress.scala` | 1 | 1 | 3 | 1 | 0 | 6 | 0 |
| `ReadMaterialization.scala` | 3 | 2 | 1 | 0 | 0 | 6 | 7 |
| `SemanticLeg.scala` | 5 | 0 | 1 | 0 | 0 | 6 | 4 |
| `Activity.scala` | 0 | 3 | 2 | 0 | 0 | 5 | 5 |
| `ClaimOrderSeed.scala` | 2 | 0 | 3 | 0 | 0 | 5 | 3 |
| `RawStream.scala` | 0 | 2 | 2 | 0 | 1 | 5 | 7 |
| `ExpressionHints.scala` | 1 | 1 | 2 | 0 | 0 | 4 | 1 |
| `Search.scala` | 1 | 2 | 1 | 0 | 0 | 4 | 3 |
| `GenerationRows.scala` | 0 | 0 | 2 | 0 | 0 | 2 | 2 |
| `MessageContext.scala` | 0 | 2 | 0 | 0 | 0 | 2 | 1 |
| `OwnerProfileSwitch.scala` | 1 | 0 | 1 | 0 | 0 | 2 | 4 |
| `ReadSources.scala` | 0 | 0 | 2 | 0 | 0 | 2 | 5 |
| `SessionMessageSearch.scala` | 1 | 0 | 1 | 0 | 0 | 2 | 3 |
| `ArchiveSearch.scala` | 1 | 0 | 0 | 0 | 0 | 1 | 3 |
| `ChronicleIndexing.scala` | 0 | 0 | 1 | 0 | 0 | 1 | 4 |
| `OwnerReindex.scala` | 0 | 0 | 1 | 0 | 0 | 1 | 6 |
| `RunAuthorization.scala` | 0 | 0 | 1 | 0 | 0 | 1 | 3 |
| **33 files** | **185** | **58** | **186** | **13** | **21** | **463** | **281** |

- 463 call sites in 33 of 78 files: 442 through the helper, 21 through raw JDBC.
- The first measurement's 487 is every `Sql.` method name: these 442, 35 `Sql.json` (a result decoder) and 10
  `Sql.bind` (a parameter binder). `java.sql.Connection` on 281 lines in 32 files is confirmed; the 33rd file with
  SQL, `CollectorProgress.scala`, never names the type.
- Not in the table because the statement text is built in one place and executed by a helper of another: 9 `UPDATE`s
  handed to `Jobs.supersede`, 11 batches of `PassageStorage.batch`, 5 streamed queries of `each` (`ReindexCohort`,
  `RetryFailedJobs`), 3 `EpochWriter.Batch`es, 2 `ArchiveProjection.folded` queries, 6 selections executed by
  `ReadMaterialization.selected`, 10 sources measured by `ReadSources.bytes`. Each helper's own statement call is in
  the table once.
- SQL fragments (text without a call) live in further places: `Jobs.claimable`/`leased`/`invalidated`,
  `PostgresArchive.visible`, `GenerationRows.members`/`piece`/`publishedInfo`/`tags`, `IndexedJobRead.effective`,
  `ChronicleIndexing.allowsOwnerSql`/`epochOwnerSql`, `AgentKind.sql`, `RecordedYoloProfile.sql`, and the statement
  compilers of `PostgresSearch`, `PostgresArchiveIndex` and `PostgresActivity`.
- Reconciliation with section 2: `Database.scala` 88 = start-up 17 + diagnostics 2 + `Jobs` 9 + ingest 6 + reads 14 +
  claims 6 + authority 4 + progress, defer, renew 3 + publication 16 + failure records 11. `Auth.scala` 67 = sessions
  and login 7 + tokens, groups, receipts 16 + profile switch 1 + owner mutations 28 + `AccountStore` 15.

### 5.2 Transaction call sites per file (main code)

**Method.** A direct open is an occurrence of `.transaction`, `.transactionWithin`, `.extendedTransaction`,
`.publication` or `.control` on a `Database` value (`db`, `archive.db`, `s.database`), or of
`IndexedRead.transaction(`; comment lines are skipped. Five files wrap an open in a private function (`reading` and
`staging` in `Database.scala`, `reading` and `claimReading` in `Activity.scala`, `transaction` in
`EpochMaintenance.scala`, `authorized` in `RawStream.scala`, `settled` in `Uploads.scala`); each call of a wrapper is
one more transaction site, and the wrapper's own definition is not a site. `Database.initialize` calls its own
`transaction` twice; those two are in the wrapper column.

| File | Direct opens | of which wrapper definitions | Calls of file-local wrappers | Distinct call sites | Kinds of the direct opens |
|---|---:|---:|---:|---:|---|
| `Database.scala` | 31 | 2 | 21 | 50 | `transaction` 26, `transactionWithin` 2, `IndexedRead.transaction` 1, `control` 1, `publication` 1 |
| `Auth.scala` | 23 | 0 | 0 | 23 | `transaction` 23 |
| `EpochMaintenance.scala` | 1 | 1 | 16 | 16 | `transaction` 1 |
| `Application.scala` | 5 | 0 | 0 | 5 | `transaction` 5 |
| `Uploads.scala` | 2 | 1 | 4 | 5 | `transaction` 2 |
| `Activity.scala` | 2 | 2 | 4 | 4 | `IndexedRead.transaction` 2 |
| `OwnerReindex.scala` | 4 | 0 | 0 | 4 | `transaction` 4 |
| `PassageStorage.scala` | 4 | 0 | 0 | 4 | `transaction` 4 |
| `Main.scala` | 3 | 0 | 0 | 3 | `transaction` 3 |
| `RawStream.scala` | 1 | 1 | 3 | 3 | `transaction` 1 |
| `RevisionContent.scala` | 3 | 0 | 0 | 3 | `transaction` 3 |
| `Search.scala` | 3 | 0 | 0 | 3 | `IndexedRead.transaction` 3 |
| `ArchiveIndex.scala` | 2 | 0 | 0 | 2 | `IndexedRead.transaction` 2 |
| `ArchiveProjection.scala` | 2 | 0 | 0 | 2 | `transaction` 2 |
| `CollectorProgress.scala` | 2 | 0 | 0 | 2 | `transaction` 2 |
| `ReadSources.scala` | 2 | 0 | 0 | 2 | `transaction` 2 |
| `ClaimOrder.scala` | 1 | 0 | 0 | 1 | `transaction` 1 |
| `ExpressionHints.scala` | 1 | 0 | 0 | 1 | `IndexedRead.transaction` 1 |
| `MessageContext.scala` | 1 | 0 | 0 | 1 | `IndexedRead.transaction` 1 |
| `RunAuthorization.scala` | 1 | 0 | 0 | 1 | `transaction` 1 |
| `SessionMessageSearch.scala` | 1 | 0 | 0 | 1 | `IndexedRead.transaction` 1 |
| **21 files** | **95** | **7** | **48** | **136** | |

- 136 places in 21 files open a transaction: 50 in `Database.scala` (48 in `PostgresArchive`, 2 in
  `Database.initialize`), 23 in `Auth.scala`.
- By kind, of the 95 direct opens: 80 plain `transaction`, 11 `IndexedRead.transaction` (repeatable read plus the epoch
  check), 2 `transactionWithin`, 1 `publication` (behind `staging`, 10 call sites), 1 `control`.
- Loops that open one transaction per step are one site each: `PassageStorage.deleteAbandoned`, `retire`,
  `retireLineage`, `retireRange`; the maintenance steps; the search-row writers; the backfill.
- Sites outside any storage class: 5 in `Application`, 3 in `Main`.

### 5.3 Tests

**Method.** A test definition is an occurrence of `test("…")` (also `test(s"…")`) in
`chronicle/server/src/test/scala/**/*.scala`: 1,112 in 157 files. Two more `test(` occurrences are calls of a callback
named `test`. A definition inside a loop registers several cases, and an inherited one runs again in each subclass;
both are counted once here. Each top-level class was put in one category by how it reaches a store; 17 files hold
both PostgreSQL cases and cases that touch no store, and were split per case by the surveys (section 0).

| Category | Files | Test definitions |
|---|---:|---:|
| Abstract contract suite with an in-memory leg and a PostgreSQL leg ("on both stores") | 14 | 124 (each runs on both legs) |
| PostgreSQL-only | 78, plus parts of the 17 mixed files and of 9 contract files | 673 (524 + 126 + 23) |
| No store (pure logic, codecs, simulators, the in-memory model telemetry and MCP run registry) | 36, plus parts of the 17 mixed files | 314 (275 + 39) |
| In-memory leg only | in 1 contract file | 1 |
| No test definition (fixtures and helpers) | 12 | 0 |
| **Total** | **157** | **1,112** |

The 14 suites on both stores: `ActivityContract` 19, `ContextWorkerRecoveryContract` 16, `SessionMessageSearchContract`
14, `MessageContextContract` 12, `PassagePersistenceContract` 11, `ExpressionHintsContract` 10, `ArchiveContract` 9,
`PassageWorkerContract` 8, `IndexCheckpointsContract` 6, `AnnotationAttemptsContract` 6, `OwnerProfileContract` 5,
`RunAuthorizationContract` 5, `CollectorProgressContract` 2, `RebuildRetirementContract` 1. Their PostgreSQL legs add
23 definitions of their own (8 of them `OwnerProfilePostgresTest`, a separate class in the same file), the in-memory
legs 1.

Other counts over the test sources (appendix B):

| Measure | Count |
|---|---:|
| `Sql.exec`/`rows`/`one`/`lock` call sites in test code | 1,628 in 107 files |
| Files that name `Database` / `PostgresArchive` / `Connection` | 83 / 76 / 47 |
| Files with a `TRUNCATE` | 69 (93 statements) |
| Files that set `ch_users.enabled=false` by SQL | 23 |
| Files that build the production graph (`ChronicleInjector`), which claims the process's one service pool | 23 |
| Files that read `pg_stat_activity`, `pg_blocking_pids` or `pg_locks` | 21 |
| Files that create functions or triggers on the shared database | 18 |
| Files with `Thread.sleep` or `IO.sleep` | 25 |
| Files with `EXPLAIN` | 11 |
| Files that register a JDBC driver in `DriverManager` | 11 |
| Files that need `POSTGRES_HOME` (run `psql`) | 9 |
| Suites isolated in their own group in `build.sbt` | 10 |

## 6. Port map for step 1

### 6.1 Existing traits against R1-R3

R1: no `java.sql` type, SQL text, PostgreSQL name or backend handle in the port. R2: the Scaladoc states the
guarantees. R3: PostgreSQL adapter, strict in-memory implementation, one contract suite on both.

| Trait | R1 | R2 | R3 | What has to change |
|---|---|---|---|---|
| `AccessEpochs` (F4) | clean | stated: only grow, advance in the unit of the change, what advances each, what advances neither | yes: `PostgresEpochs`, `DummyArchive`, `AccessEpochsContract` (8) | the session cases (F5) |
| `StorageMaintenance` (F4) | clean; each step is an effect (`IO`), so that the loop can be cancelled between two units of a step as before | since S2-PC1 also: a step makes no writer of its own process fail, and between processes on a store that cannot make the later of two units wait a step's unit and a writer's are refused one for the other; two calls at once in two processes may fail one for the other and a later call does the rest; `deletePurged` removes what a purge may leave to it; a failure of any class ends the pass. Stated before: invisible to the readers of the archive's content, with the one thing a pass is told by (`sweepStaged` deletes staged generations, which advances the security epoch) and what it is to a search (no hit changes; on PostgreSQL a semantic search may be refused `unavailable` until the leftovers are removed and reclaimed); never removes committed content; bounded; idempotent and resumable; safe beside writers | yes: `PostgresMaintenance`, `DummyArchive`, `StorageMaintenanceContract` (13: the four upload cases since F6a) | none. Search in the invisibility case is `SearchMaintenanceContract`'s since F8's branch holds F4 |
| `UploadStore` (F6a) | clean | stated: each operation one atomic unit, and the order of the units of one source with its ingests and its purge; one live attempt of a source and a bounded number of an owner; an intent bound to its declaration, and one name space of request ids with `ingest`; parts idempotent by ordinal and digest, whole or not at all; the lease by the store's clock, a part that renews it or is refused whole; the commit as the only visibility point and the head switch of an ingest; the two recorded refusals; ended attempts; purge, with what PostgreSQL leaves of an `open` beside one; the epochs; what is kept and what the maintenance removes | yes: `PostgresUploads`, `DummyArchive` through `MemoryUploads`, `UploadStoreContract` (26, then 27); the rules in `UploadRulesTest` (5) | `RawStore` (after the credential port); the HTTP route cases of `UploadBoundaryTest` on both stores and the purge through `OwnerMutations` (F5); the two upload cases of `ClaimOrderColumnsTest`, which could join their contract but for their SQL (a transaction's own `now()`, `ch_revisions.epoch`) |
| `ArchiveLifecycle` (F4) | clean in its own signature. `ArchiveDeclaration.profiles` is an `IndexProfileCatalog`, a type that still has `register(c: Connection)` (F10); the adapter no longer calls it (it registers `profiles.profiles` by its own statements) | stated: the first phase one atomic unit, a later phase one unit or a sequence of them (the backfill's batches); which units exclude each other across processes; every unit idempotent; the first phase step by step; the reseed; since S2-PC1 what a start refused for another writer leaves (nothing: `Main` makes it again) and that a store which bounds a unit refuses a first phase or a reseed beyond its bound | yes: `PostgresLifecycle`, `DummyArchive`, `ArchiveLifecycleContract` (9) | the session, token and account cases with the diagnostics (F5) |
| `SessionArchive` (`Core.scala:347`) | signature clean. Leaks around it: `Application` took `PostgresArchive` (since F2 it takes `SessionReads`, and `PostgresArchive` for `GetRaw` alone); `ClaimOrder.claim` takes `PostgresArchive` and is the PostgreSQL adapter's own since F7: the worker's lanes claim through `JobClaims`, which the trait extends (the resume hint is opaque since F3b, the failure classes are the port's since F3a) | claims, failure records and holds since F3b; the claim of both orders with its rule since F7 (`JobClaims`: whom a claim asks, what it may take, what it ends on its way, what is free and what it passes, the bound, the take, the store's clock; `ClaimRule`); publications since F9 (invisible before the switch, the switch all or nothing, monotonic, resumable, a claim that is no longer current, incremental generations, retirement; `publicationParent`'s conditions; what the resume hint carries); since S2-PC1 units of work and the store's failures (ordering stated as its effect; a store that cannot make the later of two units wait refuses it; the bounds a store may set on a unit), `renew`, two attempts and staged parts on a store that fences a part's record, a store without a last phase; `ingest` and the remaining write operations not yet, but what an ingest is beside part uploads (F6a: refused `upload-busy` under a live attempt, ordered with the attempts' operations, one name space of request ids, its head switch the commit's) | adapter and `DummyArchive` exist; the double lacks what 3.2 lists | the rest of `ingest`'s guarantees on the trait; what 3.2 leaves of a publication for F8 |
| `IndexCheckpoints` | clean | documented; since S2-PC1 the trait states that each operation that writes is one atomic unit and what each class of a store's failure leaves of it (a refused reservation reserved nothing, a refused acceptance is made again with the answer in hand) | yes (2 contracts, 12 definitions); the worker's handling of a refused operation in `StoreFailureContract` | none beyond the shared in-memory archive |
| `SessionReads` (F2) | clean | stated: one state, visibility, views, indexing choices, budget, pages, and each read's charges | yes: `MemorySessionReads`, `SessionReadsContract` (32), `SessionReadsBoundaryContract` (2) | the whole-file read `raw` (F6); `Application` still takes `Auth` and `Database` (for its two credential transactions) and, for `GetRaw`, `PostgresArchive` (F5, F6) |
| `PassageReader` | clean | the general guarantees are `SessionReads`'s (F2); none of its own | yes | Scaladoc |
| `MessageSearchReader`, `ContextReader` | clean since F1 (they take `ReadBudget`); before: both took `ReadMaterialization`, whose methods take a `Connection` and a SQL selection | their charges (F1); the general guarantees are `SessionReads`'s (F2) | yes (26 definitions) | none |
| `SearchIndex`, `ArchiveIndex` | clean since F1 (they take `ReadBudget`); since F8 `searchLegacy`, the PostgreSQL adapter's exact oracle that no production code calls, is off the port, and `ArchiveIndex` has `ranking` (`ArchiveRanking`: the rule its relevance cursors name) | stated since F8: one state and the indexing fence, authorization before ranking, counting and limits, the count scope and the candidate window, every order and its ties, what a cursor is bound to, a semantic window complete or `unavailable`, the charges and where a backend charges selections of its own | yes since F8: `MemorySearch` in the shared in-memory archive; `SearchIndexContract` (25 at the slice's first delivery, 29 definitions since the follow-up of its review, 38 since F8c), `ArchiveIndexContract` (27, then 29, 30 since F8c); beside F4's ports `SearchMaintenanceContract` (5) and `IndexingReadPolicyContract` (2) | the suites through `Application`, `Mcp` and the WebSocket on both stores (F5); an expression hint store over the in-memory archive; the Historian case of `ArchiveSearchTest`; the two orders of 4.12 that PostgreSQL leaves to the default collation (owner); a second 60 read one second apart by search's filters and by the archive (4.12; reported, not decided) |
| `ActivityIndex` | clean | partly | `DummyActivity`, over a planted seed, refuses the claim-order reads; since F7 `MemoryActivity` answers every read over the in-memory archive's state, and `ActivityClaimOrderContract` runs on the real schema; the PostgreSQL leg of `ActivityContract` still builds its own schema instead of the migrations (`test/ActivityTest.scala:440`) | the PostgreSQL leg of `ActivityContract` on the real schema; one in-memory index for both contracts |
| `ExpressionHintStore` | clean | none | yes | Scaladoc |
| `CollectorProgressStore` | clean | none | yes | Scaladoc (the 100-collector limit is atomic) |
| `RunAuthorization` | clean | none | the in-memory leg is a stand-in, not a store that shares sessions and the epoch with the rest | back it by the shared in-memory store in F5: the PostgreSQL adapter reads the live session and the epoch in one snapshot (`RunAuthorization.scala:27`), so the in-memory one needs the account plane's sessions |
| `OwnerReindex` | clean | none | yes, but production never calls the trait: `Auth` runs `OwnerReindex(c,…)` inside its own transaction (2.4) | fold into the owner-mutation unit (6.3) so that the tested path is the production path |
| `ClaimedMessages` | clean | documented | two implementations (`StoredMessages`, `ClaimedMessages.decoded`) but **no contract suite of its own**: it is exercised only through `ArchiveContract` and the worker contracts (`test/ArchiveContract.scala:423`) and by PostgreSQL-only suites (`StreamedSourceTest`, `OversizeGuardTest`, `CheckpointSnapshotBudgetTest`) | still open after F2: `SessionReadsContract` holds one case of it (a claim reads the messages of its revision in order, as many as the revision's count, the same messages as the reader's pages). Not pinned on both stores: a read by position stable while the revision exists; a read after a purge ends the claim (`stale-claim`); a message above the budget refused before it is fetched. The in-memory claim reads a list it was given (`ClaimedMessages.decoded`), which refuses neither, and the claims of the in-memory archive were another slice's while F2 ran |

### 6.2 Changes that cut across ports

1. **Read budget instead of `ReadMaterialization`.** Split it into a backend-neutral value that ports accept (an
   admission that is charged bytes before a payload leaves the store, and the class of deadline: unrestricted or
   admitted) and the PostgreSQL helper that today's adapters use internally (`SET LOCAL statement_timeout`, the
   measuring query, the cursor). Call sites: `Search.scala`, `ArchiveIndex.scala`, `ArchiveSearch.scala`,
   `SessionMessageSearch.scala`, `MessageContext.scala`, `IndexProfiles.scala`, `Database.scala`, `Application.scala`,
   `ReadAccess.scala`, `LiveMcpRunTools.scala`. The unit of the charge is section 4.12's problem: either the port
   defines the bytes (and PostgreSQL keeps computing exactly that), or contracts stop asserting exact byte totals.
2. **One in-memory store, not one double per trait.** The PostgreSQL adapters share transactions across concerns:
   ingest touches uploads and jobs, purge touches uploads, sources, generations, jobs and revisions, a mutation holds
   the session row, every fenced write reads users, targets and preferences, the epochs move with all of them. An
   in-memory implementation of one port cannot honour that alone. The shape that works is one in-memory object (state
   and one lock) that implements every port, as the PostgreSQL adapters share one database. `DummyArchive` is the
   seed: it already implements five traits.
3. **Rules written once.** Where an adapter must decide (eligibility, supersession, the claim order's steps, attempt
   and hold limits, the annotation ledger's exhaustion), keep the decision a pure function that both adapters call.
   The code already does this in places (`Jobs.successorOrder`, `AnnotationAttempts.exhaustion`,
   `Jobs.transientBackoff.delay`, `ClaimOrder.steps`); Haystack's `Mutation.decide`, shared by its two repositories,
   is the precedent. Predicates that exist only as SQL text (`Jobs.claimable`, `PostgresArchive.visible`,
   `IndexedJobRead.effective`) need a Scala twin that the contract pins.
4. **Store time.** Leases, holds, upload expiry, session expiry and invitations are judged by the database clock
   (4.6). The in-memory store needs a clock it is given, and the contract needs a way to move it: today the
   PostgreSQL legs rewind `lease_until` by SQL (`test/IndexCheckpointsTest.scala:109`)
   and the double exposes `expireClaim`. Keep that as an adapter hook; do not move production to the JVM clock in step 1.
5. **A port-level failure vocabulary.** "Storage temporarily unavailable, do not charge the attempt", "the try's
   outcome is unknown", "lock wait ran out" are what `Worker` and `Http` need; today they read `JdbcFailure`,
   `JdbcTransient` and SQLSTATEs. The adapter should classify, the port should carry the class. (Done by F3a; since
   S2-PC1 the vocabulary is one with the stores' common one, `ponygirls.storage.StorageFailure`: `ConflictWithWriter`
   and `UnitTooLarge` are classes of it, `DeadlineExceeded` is the class of `unit-too-long`, and the worker, a start
   and the routes have a handling for each: `docs/drafts/20261130-2100-ports-for-second-store.md`, section 10.)
6. **Adapter hooks instead of SQL in suites.** The dual suites already keep per-backend arrangement behind small
   traits (`CheckpointFixture`, `ContextWorkerFixture`, `MessageSearchFixture`, `HintFixture`, the hooks of
   `MessageContextTest` and `PassagePersistenceTest`); `headSnapshot` dispatches on the concrete class instead
   (`test/Fixtures.scala:22`). One adapter object per backend (R4) should own:
   an empty store, share and revoke sharing, enable and disable a user, expire a lease or a hold, plant a job state,
   purge, retire, read the head snapshot, read the evidence the worker suites assert (attempts, checkpoints, stage).
7. **Where the in-memory implementations live.** Haystack and Blabber keep theirs in main sources next to the port
   (`MemoryItemRepository`, `MemoryChatStore`); Chronicle's are in test sources and the package is flat. Step 1 needs
   them only in tests. Decision for the owner; the default here is to follow the precedent once an implementation
   covers a whole port.

### 6.3 New ports

Shapes follow R2: coarse operations, each atomic, where one existing transaction is one business operation; a unit
of work where the service composes several stores and must stay the only place that states the rule.

| Port (working name) | Replaces | Operations, at the level of guarantees | Shape |
|---|---|---|---|
| `SessionReads` | the read methods of `PostgresArchive` that are on no trait, and `PassageReader`, `MessageSearchReader`, `ContextReader` | `session`, `readSession`, `messages`, `pageChunks`, `locateMessage`, `raw`, `statuses`, passages, Find, context. Each: visibility and data from one snapshot; a missing and an unauthorised id are the same answer; a pinned `ContentView` never redirects; an indexed read fails `unavailable` if the indexing policy changed while it ran; bytes are charged to the read budget before the payload is fetched | coarse reads |
| `SearchIndex`, `ArchiveIndex` (kept) | the same traits, R1-clean, with in-memory implementations | authorization before ranking, counting and limits; the count scope and candidate window stated; ties broken by a stated order; cursors stable against the same store; a semantic window is complete or the read is `unavailable` | coarse reads; after slice A |
| `UploadStore` | `Uploads`' SQL | `open`, `status`, `appendPart`, `commit`, `abort`: one live attempt per source and at most N per owner; an intent is bound to its declaration; a part is idempotent by ordinal and digest; a part renews the lease or is refused whole; the commit is the only visibility point and is the same atomic head switch as `ingest`; a refusal that must persist (expired, failed) is recorded although the call fails; serialised with `ingest` and purge of the same source | coarse operations, implemented by the same store object as `SessionArchive` |
| `RawStore` | `RawStream`'s SQL | `manifest`, `pin`, `window(from,until)`: each checks the reader's live session, the visibility and the revision in the same snapshot as the bytes; a window is exactly its bytes or fails | coarse reads; `RawStream` keeps HTTP, ranges and permits |
| `Credentials` | the read half of `Auth` | resolve a browser session or a bearer token to an identity; password login of a configured user; refresh; logout; the account view, token list, group list, a receipt | coarse operations |
| `OwnerMutations` | `Auth.receipted`, `withMutationReceipt`, `mutationResult`, `mutation`, token mint and revoke over HTTP, `applyOwnerProfileSwitch` | `mutate(owner)(view => A)`: units of one owner never overlap; the unit is atomic; the caller's credential, once checked in the unit, stays valid until it ends; a request id is bound to one operation digest and a repeat returns the stored result; `view.attempt(step)` undoes a refused step and lets the refusal be recorded in the same unit. The view exposes receipts, tokens, groups and invitations, sessions (logout), and the coarse archive operations that must be atomic with the receipt: `retryJob`, `retryFailed`, `ownerReindex`, `profileSwitch`, `purge` | unit of work; the rules (limits, scopes, "owner cannot leave") stay in `Auth` |
| the shared `ImperativeTransactions` and `IndexingAccountTransactions` | `Auth.imperative`, `Auth.indexing`, `AccountStore` | already ports of `service-auth`; Chronicle supplies the PostgreSQL adapter and needs an in-memory one (depends on slice G: the in-memory account core is in the shared module's test sources and `ImperativeAccounts` has a package-private constructor) | unit of work (existing) |
| `AccessEpochs` | `SecurityEpoch.current`, `IndexedRead.epoch` called through `db.transaction` by `Application` | `security()`, `indexing()`: counters that only grow and that advance in the same atomic unit as every change listed in 4.11 | coarse reads; the in-memory store must advance them explicitly at every write path |
| `StorageMaintenance` | the SQL of `EpochMaintenance` and the retirement loops of `PassageStorage` | named steps (`pruneCandidates`, `deletePurged`, `sweepUploads`, `sweepStaged`, `retire`), each bounded, idempotent, safe beside writers, invisible to readers; a backend-specific `tune` step for what has no meaning elsewhere (the trigram pending list) | coarse steps; `EpochMaintenance` keeps the loop, the interval and the logging; contract in 6.5 |
| `ArchiveLifecycle` | `Database.initialize`, `StaticTokens.reconcile`, `ClaimOrderSeed`, the account diagnostics of `Main` | `start(declared users, configured tokens, profile catalog)`: a sequence of phases (4.1), each atomic and each exclusive across processes while it runs, not the start as a whole; every phase idempotent, so a start that failed after a phase is completed by starting again, and a repeated start changes nothing. When it succeeds: declared users reconciled (a disabled, removed or re-credentialed user loses its sessions), configured tokens reconciled, owner targets seeded, unfinished jobs of older revisions superseded, claim-order values filled; progress is reported only then. `reseedClaimOrder()`: one atomic unit, exclusive with a start's phase, converging. The diagnostics. Migrations themselves stay PostgreSQL (R5) | coarse operations; contract in 6.5 |
| (existing) `SessionArchive` write side | — | add to the Scaladoc what section 4 found: `ingest` is idempotent per request id and atomic with supersession, queueing and receipt; a claim is exclusive per fence; every write of a claim is refused once the claim is not current (source head or tombstone, owner target epoch, owner enabled, indexing preference epoch, lease by the store's clock, revision binding); `publishProblems` is invisible until its switch, monotonic, resumable, and its switch is all or nothing | coarse operations (as today) |

### 6.4 Where logic and SQL are interleaved, and how to separate them

| Place | What is interleaved | Separation |
|---|---|---|
| `Auth.mutation` (`Auth.scala:393`) | 13 operations: text checks, limits of 100, ownership rules and SQL on one line each | the rules stay in `Auth` against the view of `OwnerMutations`; each `Sql.*` becomes a small store method (count, insert, delete, lock-and-read) |
| `Auth.login` (`Auth.scala:148`) | a PBKDF2 verification (and a dummy one for unknown logins) between the `SELECT` and the `INSERT` of one transaction | keep the order and the transaction in step 1 (moving the verification changes lock timing); the port operation is "verify and establish" with the hasher passed in, as the shared core does |
| `Auth.mintToken` | scope rules, the per-owner limit, a table lock, the insert | rule in `Auth`; "count and insert under the owner's unit" in the store |
| `Uploads.open`, `part`, `commit` | declaration checks, quota arithmetic, compare-and-set, lease by the database clock, digest state | the pure validation (`declared`, `received`) is already outside the transaction; the rest becomes the coarse `UploadStore` operations, with the checks that need stored state inside the adapter and shared decision functions for the arithmetic |
| `PostgresArchive.ingest` with `EpochWriter.write` | the layout decision (`epochSafe`, `prefixEnd`: is this an append to the head's epoch) is pure and runs inside the transaction; digest and chain are computed in the JVM; the lower-casing is done by PostgreSQL | lift the layout decision into a pure function over the head's summary; the adapter keeps the writes; 4.12 decides who folds the text |
| `claimHead` and `ClaimOrder` | the order and eligibility exist only as SQL predicates and the probe loop | `ClaimOrder.steps` and `Jobs.successorOrder` are already pure; add Scala twins of `claimable`, `leased`, `invalidated`, `olderRunning` for the in-memory store and pin both by one contract |
| `failAt`, `holdProvider`, `holdTransient` | decision trees (terminal, superseded, held, refunded) between statements of a fenced transaction | extract `decide(job facts, failure) → outcome` as a pure function; the adapter reads the facts under the fence, applies the outcome |
| `publishProblems` | the protocol (P0 to the switch) and its SQL | stays one coarse port operation; inside the PostgreSQL adapter nothing needs to move in step 1 |
| `ReindexCohort.apply`, `RetryFailedJobs.apply` | the selection hash is computed in the JVM over rows streamed inside the locked transaction; temp tables | keep as coarse operations of the mutation view; the hash format becomes a shared pure function over a listing the store returns |
| `EpochMaintenance` | loop, schedule, logging and SQL in one class | loop over `StorageMaintenance` |
| `RawStream` | HTTP response, ranges, permits and SQL | `RawStore` |
| `Application` | opens transactions to call `auth.currentBrowser(c,…)`, `SecurityEpoch.current`, `IndexedRead.epoch` | `PostgresArchive` goes in F2; the three epoch transactions go in F4 (`AccessEpochs`); the two credential transactions (`Application.scala:24, 34`), and with them `Database`, go in F5 (`Credentials`) |
| `PostgresSearch`, `PostgresArchiveIndex`, `PostgresActivity`, `PostgresExpressionHintStore` | the meaning of an expression, a filter or a sort exists only as generated SQL | an evaluator over the in-memory store (`DummyActivity` and the in-test hint store already have one for their part); the SQL compilers stay as they are |
| `Database.initialize` | migrations, guards and the reconciliation of users, sessions, tokens, targets, jobs | `ArchiveLifecycle.start`; the supersession of 001.sql becomes an explicit step of its first phase |

### 6.5 Extraction slices, in order

Each slice ends with `scripts/verify chronicle` and changes no production behaviour. Sizes: S up to about two
days, M about a week, L more. "Dual afterwards" names suites or cases that can run on both stores once the slice is
in; the case references are the surveys' (section 0), not re-checked one by one.

| # | Slice | Depends on | Size | Dual afterwards |
|---|---|---|---|---|
| F0 | **Contract groundwork**: one adapter object per backend with the hooks of 6.2 item 6; `headSnapshot` behind it; PostgreSQL legs fail when the environment is absent; the 7 in-memory legs missing from `fast-suites.txt` added; one empty-store reset shared by the PostgreSQL legs | — | S | the 14 existing contracts, unchanged in number (124), on one fixture convention |
| F1 | **Read budget**: `ReadMaterialization` out of the port signatures (6.2 item 1) | F0 | M | no new suite; `SearchIndex`, `ArchiveIndex`, `MessageSearchReader`, `ContextReader` become R1-clean; `ReadSourcesTest`, the two read contracts and the `Mcp*` PostgreSQL suites must stay green |
| F2 | **Session reads**: `SessionReads`; `Application` takes traits; the in-memory archive gains `messages`, `readSession`, `statuses`, `locateMessage`, `retry` | F1 | M | a `SessionReadsContract` from the API-level cases of `PostgresBehaviorTest`, `ArchiveContentBoundaryTest`, `IndexProgressTest`, `OwnerDisabledTest`, `OwnerLeaseBoundaryTest`, `OwnerProfilePostgresTest` |
| F3 | **Failures, holds, store time**: the port-level failure class; an opaque resume hint; `holdTransient` and `holdProvider` in memory; a store clock in the in-memory archive | F0 | M | `ProviderBackoffTest`, the lane cases of `ProviderCoolDownTest`, `ProviderHoldTest` (its SQL arrangement moved to hooks), `ClaimOrderRerunTest` |
| F4 | **Epochs, maintenance, lifecycle**: `AccessEpochs`, `StorageMaintenance`, `ArchiveLifecycle`, each with its in-memory side; `Main` and `EpochMaintenance` lose `Database`; `Application` reads the epochs through the port and keeps `Database` only for its two credential transactions, until F5; `RunAuthorization` is not touched | F2 | M | three new contracts, described under the table: `AccessEpochsContract` (membership, user and purge changes through the F0 hooks), `StorageMaintenanceContract`, `ArchiveLifecycleContract` (their first cases) |
| F5 | **Accounts and owner mutations**: `Credentials` (the read-only credential check included), `OwnerMutations`, the in-memory account plane with users, sessions and tokens; `Application` loses `Database`; `RunAuthorization` in memory on the shared store | F2, F4; slice G or a test dependency on `service-auth`'s test sources | L | reply-only cases of `AccountHttpTest` and `AccountHttpCharacterisationTest`, `DashboardOperationsTest`, the API cases of `OwnerReindexActionsTest`, `RetryFailedActionsTest`, `JobOperationsHttpTest`, the group and token cases of `PostgresBehaviorTest`; `RunAuthorizationContract` on a real in-memory store; the session cases of `AccessEpochsContract`, the epoch cases of `McpSourceBoundaryTest` and `BrowserWebSocketTest`; the user, session and token cases of `ArchiveLifecycleContract` |
| F6 | **Uploads and raw**: `UploadStore`, `RawStore`; the in-memory store models append and replacement of a head | F2, F5 (purge, and the credential check inside every raw window) | M | `UploadProtocolTest`, three cases of `UploadBoundaryTest`, `RawStreamTest`; the upload-sweep cases of `StorageMaintenanceContract` |
| F7 | **Claim order**: the waiting order and its job attributes in memory; Activity's claim-order reads in memory | F3 | L | `ClaimOrderTest`, `ClaimOrderLaneTest` (but its lock cases), `ClaimOrderLargeTest`, `ClaimOrderReplayTest`, the value cases of `ClaimOrderColumnsTest`, `ActivityClaimOrderTest`; the fill and reseed cases of `ArchiveLifecycleContract` |
| F8 | **Search**: in-memory `SearchIndex` and `ArchiveIndex`, contracts | F1, F2; slice A | L | `ArchiveRelevanceTest`, the API cases of `ArchiveIndexTest`, `ArchiveSearchTest`, `CursorWebSocketTest`, `TagSearchTest`, `McpSearchGuidanceTest`, `McpTagSearchTest`, `ArchiveApplicationTest`, `ArchivePublishedFormatTest`, `IndexingReadPolicyTest` |
| F9 | **Publication in memory, completed**: incremental parent, lineage membership, retirement, reuse across runs | F3 | M | the store-neutral cases of `WindowReuseTest`; the worker contracts under an incremental configuration; the staged-generation and retirement cases of `StorageMaintenanceContract` |
| F10 | **Boundary**: no `java.sql`, `Database`, `Sql` or `Postgres*` outside the adapters and the wiring, enforced by the build (a package or module for the adapters) | all | S to M | — |

**The three contracts of F4** (rule R3: each new port has an in-memory side and one suite on both stores).

- `AccessEpochsContract`. Pins: both counters only grow; the security epoch advances with each change listed in
  4.11; a change of an owner's indexing choice advances both; a read advances neither. Before the account plane
  exists (F5), the changes are made through adapter hooks that the stores already have: sharing and its revocation
  (membership), enabling and disabling a user, purge (tombstone, deleted revisions and generations). In memory:
  `test/ArchiveContract.scala:197, 198`; on PostgreSQL the SQL the legs use today
  (`test/RunAuthorizationTest.scala:155, 164`).
  The indexing choice needs one more hook (whether the in-memory archive models it was not checked). Session
  deletion and a session update that shortens or imposes an expiry join the contract in F5, with the sessions.
  Seeds: the hook-driven cases of `RunAuthorizationContract`; the epoch-delta case of `OwnerIndexingJobsTest` (named
  by the surveys).
- `StorageMaintenanceContract`. Pins: a pass is invisible to readers (session reads, raw, Find and search of
  published content answer the same before and after); a pass is idempotent (a second pass right after it changes
  nothing a port can observe); a sweep never removes committed content (after an aborted or expired attempt is
  swept, the head's messages and raw are intact and the next append succeeds); what a purge left behind is removed
  and the tombstone stays; an attempt past its lease ends Expired at the pass and not before (the store clock of
  F3); a superseded job's staged work is removed and a retry publishes afresh; a retirement interrupted after the
  switch is completed by the pass. In memory several steps have nothing to do (no staged rows, no candidate mask,
  no pending list): there the contract pins the observable half, and the bounded-statement behaviour (rows per
  statement, skipped locked rows, the try-lock) stays in the PostgreSQL-only suites. Seeds, whose table assertions
  stay where they are: `test/EpochIngestTest.scala:241`,
  `test/UploadBoundaryTest.scala:37, 97`,
  `test/StagedGenerationTest.scala:177`. Stages:
  purge, reader-invisibility and idempotence cases in F4; upload cases in F6; staged and retirement cases in F9.
- `ArchiveLifecycleContract`. Pins: a start is repeatable (a second start with the same declaration changes nothing
  a port can observe); a start supersedes unfinished jobs of older revisions and leaves Complete and Failed ones as
  they are; a start seeds the owner target of a newly declared user and disables a user that the declaration
  removed or disabled; a start refused in its first phase changes nothing. From F5: such a user, and one whose
  password hash changed, loses its sessions; configured tokens are added, rotated and removed while issued ones
  stay. From F7: the fill gives every unfinished job its order values, and `reseedClaimOrder` converges. Seeds:
  `test/PostgresBehaviorTest.scala:112`,
  `test/ClaimOrderRerunTest.scala:74`,
  `test/PersistentBrowserSessionTest.scala:262`,
  `test/StaticTokenTest.scala:26`,
  `test/ClaimOrderMigrationTest.scala:115`. Not in
  the contract, PostgreSQL-only by nature: the migrations, the guards that refuse a start, index builds, down
  scripts and the phase boundaries of 4.1.

F4 is verified by these three suites on both stores and by the PostgreSQL-only suites that cover maintenance and
start-up today, unchanged. The seed cases were chosen by their titles; their bodies were not re-read.

**F4 as built (2026-12-01), where it differs from the text above.** (0) 6.3 words the two ports more strongly
than PostgreSQL keeps them, and the ports as built say less: a maintenance step is invisible to the reads of
content and, for `sweepStaged`, told by the security epoch; of a start only the first phase is one atomic unit,
and the units that exclude each other across processes are the first phase, the last and the reseed (the start
lock), and the backfill's batches among themselves. (1) `start` takes one `ArchiveDeclaration` (the
profile catalog, the users, the master switch of the imperative accounts, the configured tokens) and a receiver of
its progress lines; the start reads each member inside its first phase, where `Database.initialize` read the
configuration, so the order of a start's refusals is unchanged. (2) A repeated start changes nothing a port can
observe but the security epoch: every start advances it on PostgreSQL, and the port says so. (3) The steps of
`StorageMaintenance` are effects, not blocking calls: a step is a sequence of bounded units, and the loop's
cancellation takes effect between two of them as it did. (4) "A superseded job's staged work is removed and a retry
publishes afresh" is two cases: the staged generation of a superseded job goes at the pass (the invisibility case),
and a job that ended Failed is swept and its retry publishes afresh (a superseded job takes no retry). (5) The
invisibility case reads the session reads, the passages, Find and raw; search joins it with F8. For that search
leg, from the port: it compares hits, not whether a search is answered. On PostgreSQL the same semantic search can
be refused `unavailable` before a pass and answered after it, and still refused after the pass until the store has
reclaimed what the pass removed (`SemanticLegBudget`: the scan's budget is spent on staged, replaced and not yet
vacuumed entries; 4.11, last row), so a case that expects an answer on both sides of a pass holds only while the
visible set is ranked exactly (at most `SemanticLegBudget.exactScanChunks`) or the leftovers are fewer than the
scan's budget. (6) Seeds used:
the hook-driven cases of `RunAuthorizationContract` (sharing revoked and restored, a disabled reader, a purge, new
source data) for `AccessEpochsContract`, with the epoch-delta case of `OwnerIndexingJobsTest` (a choice that
switches nothing, off and on); `StagedGenerationTest`'s case of a superseded job's staged generation and
`EpochIngestTest`'s of a purged source's epochs for `StorageMaintenanceContract`; `PostgresBehaviorTest`'s and
`ClaimOrderRerunTest`'s start-up supersession and `ClaimOrderMigrationTest`'s D-i fill and reseed for
`ArchiveLifecycleContract`. The originals stay whole where they are: each reads tables, rows per statement or a
log line. Not used: `UploadBoundaryTest`'s two (F6), `PersistentBrowserSessionTest`'s and `StaticTokenTest`'s (F5).

**F6a as built (2026-12-01), where it differs from the text above.** (0) The slice is the `UploadStore` half of the
row F6; `RawStore` and `RawStreamTest` wait for the credential port. (1) 6.3 says "implemented by the same store
object as `SessionArchive`". In memory it is: the attempts are state of `DummyArchive` under its one lock, handed out
as a view for a configuration and a policy (`DummyArchive.uploads`), because a server has one upload configuration
while the suites open several on one store (other limits, other leases). On PostgreSQL the adapter is a class of its
own over the same database, `PostgresUploads`, as `Uploads` was and as `PostgresMaintenance` and `PostgresLifecycle`
are; `PostgresArchive.ingest` and `PostgresMaintenance.sweepUploads` compose its statements (`admitIngest`, `sweep`)
inside their own transactions, and a purge keeps its own statement in `Auth`. (2) 6.3's "serialised with `ingest` and
purge of the same source" is weaker for a purge than it reads: an `open` and a purge share no lock on PostgreSQL, so
an `open` can start an attempt that the purge does not abort; the port states what holds (after a purge no part and
no commit of an attempt of the source takes effect: a part of such an attempt is refused `gone`, and its commit
`content-mismatch`, recorded Failed, unless the attempt holds the whole declared content, when it is refused `gone`
and the attempt stays Open until its lease ends; `UploadStore`, ''Purge'', and point (9) below). (3) "A refusal
that must persist" is two refusals: an ended lease found by an operation of the attempt itself, and a commit that
ends the attempt Failed. An ended lease found by an `open` or an `ingest` of the source is recorded only if that unit
takes effect, and a part that finds its lease ended at its own end records nothing (it leaves the attempt Open with
an ended lease); the port says each. (4) "Dual afterwards" as built: of `UploadProtocolTest` two cases moved whole,
the port-level content of four more is stated in the contract beside the originals, and two stay PostgreSQL-only
with their rule pinned without a store (the maxima no content reaches; a head at the largest revision); of
`UploadBoundaryTest` the three races are stated through the stores' hooks and the originals stay, because they
assert which statements wait and, in the third, run an `open` beside a held part, which one lock cannot; its two
maintenance seeds are the upload cases of `StorageMaintenanceContract`, the originals kept for their table reads. (5)
A fourth hook kind was needed beside 6.2 item 6: a unit held at a point inside its unit of work, and a unit that
arrives while it is held (`ContractStore.held`, `arriving`). (6) The in-memory archive gives a purge the operation
that ends a live attempt: `MemoryUploads.purged(owner, key)`, which `DummyArchive.purge` calls first, as `Auth`'s
purge runs its `UPDATE ch_uploads` first; `OwnerMutations`' in-memory purge calls the same.

**F6a, follow-up of its review (2026-12-02).** (7) Three amendments that the port as built asks of the ClickHouse
design's section 2.4 (`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`). Its purge must not delete the
`ch.upload*` rows of the source: it puts the attempt that is Open Aborted with the failure `purged`, leaves the
ended ones to the retention, and leaves a Committed attempt answering as before (its receipt to a `commit`, its
state to `status` and to an `open` of its intent). The parts of an ended attempt (`ch.part`) may go at its `abort` or
at the sweep only while the attempt's own row keeps what `status` answers of them: how many parts, raw bytes and
messages it received, and the last part's digest. And its `open` must also read the receipt of the request id (the
name space shared with `ingest`, and the replay of a committed intent) and the head revision (the base proof). (8)
When what an ended attempt received is removed is no guarantee of the port: it promises the removal by the
maintenance at the latest and lets a store remove it earlier. Nothing that a port answers depends on the moment: the
attempt's state keeps its counts and its last digest, the next writer of the source succeeds either way, and the
retention forgets an attempt in the pass that removed what it received. So `UploadStoreContract` asserts the removal
after a pass (three cases had asserted it right after the next writer), and PostgreSQL's removal by the next writer,
which follows from where it keeps an attempt's rows, is held on PostgreSQL alone (`UploadBoundaryTest`, "the next
writer after a head deletes what an ended attempt staged there and marks it cleaned, before any pass"). The
in-memory archive does not model that takeover: it removes at its sweep. (9) An attempt that an
`open` started beside a purge has its case, on PostgreSQL alone (`UploadBoundaryTest`: the open held at its owner's
upload lock while the purge commits): a part of it is `gone`; its commit is `content-mismatch`, recorded Failed,
unless it holds the whole declared content, when it is `gone`. (10) The admission of an owner's target is stated as
PostgreSQL keeps it (3.2, the row of part uploads).

**F6a, the advisories of that follow-up's review (2026-12-02).** (11) The attempt that an `open` left Open beside a
purge (point 9) holds its source while it is live, and an `open` and an `ingest` of the source find it before they
find the tombstone: `PostgresUploads.open` reads the source's live attempt before `start` reads the source, and
`PostgresUploads.admitIngest` runs before the ingest's own read of it. So an `open` of the attempt's intent answers
the attempt, and another intent's `open` and an `ingest` are refused `upload-busy`, as beside a live attempt before a
purge; they are refused `gone` once the attempt is not live, because its lease ended or because it ended, and the
refused units record nothing of an ended lease. Read, and observed by a probe while the attempt is live, once its
lease ended, once that is recorded, once its commit failed and once its client aborted it; the case of point (9)
asserts all of these but the abort. The port's paragraph Purge says it, and that the in-memory archive has no such
attempt. (12) The maintenance contract says nothing of what is still there before the sweep, as point (8) decided for
the uploads' contract. Its case "what ended upload attempts received is removed by sweepUploads alone" had asserted,
through the stores' hooks, that each ended attempt holds what it received and is not cleaned right after an abort and
a failed commit, and again after the five other steps: a store that removes at the attempt's end, as the port allows
and the ClickHouse design does at an abort, would have failed it. The case now asserts what the port guarantees.
Once `sweepUploads` has run, nothing is left of what an ended attempt received and the attempt is kept, cleaned; and
after the attempts ended, after the five other steps, after `sweepUploads` and after a second pass, `status` answers
each attempt the same (how it ended; the parts, messages and raw bytes it received; its last part's digest), the
heads read the same and no epoch has moved. That PostgreSQL keeps what an ended attempt staged where it staged it
until `sweepUploads`, through an abort and a failed commit, of an append and of a new source, and through every
other step of a pass, is held on PostgreSQL alone (`UploadBoundaryTest`, "what an ended attempt staged stays past
the committed counts of its epoch ..."). The in-memory archive is not meant to model that moment: it keeps what an
ended attempt received until its sweep because that is the least it has to do, no case asserts it, and it may remove
it at the attempt's end as any store may. `StorageMaintenance.sweepUploads` names its step as the latest moment.
By mutations on each store the restated case fails when `sweepUploads` removes nothing and when another step removes
the receipts of an ended attempt's parts, from which `status` answers the last digest, or the attempt itself; and
both contracts pass on a store that removes what an attempt received when the attempt ends, where the case as it was
failed (`.local/storage-ports/evidence/chronicle-uploads-review2/`).

**F6c (2026-12-02): the upload protocol accepts what direct ingest accepts (owner decision Q288).** (13) The check
of a declaration holds its display strings (title, producer, project, the git fields, model, tags) to scalar Unicode
and no more, as the check of a direct ingest does, and so passes a U+0000; these are the strings, and the only ones,
that a direct ingest stores after `SnapshotProjection` (a U+0000 as six characters). PostgreSQL kept the declaration
as it was sent (3.2, the row of that defect). A store now keeps a declaration in its stored form, `Uploads.stored`:
the metadata as that one projection leaves it, reused as it is through `Uploads.envelope`, and nothing else of the
declaration changed. The projection changes nothing when applied again, so the commit, which builds the revision's
envelope from the kept declaration by the same function, hands the session what it handed before. (14) The binding
compares the stored form, as the decision says: the digest an intent is bound to is the digest of the declaration as
it is kept. What follows: two declarations that differ only where one has a U+0000 and the other the six characters
stored for it are one declaration, so the second answers the first's attempt, where a direct ingest, which binds its
request id to the request as it was sent, answers `conflict` (CONTRACT, "NUL display projection"). The two entry
paths differ in that one comparison, by the decision. (15) Attempts that exist when the new code starts: a row of the
earlier code holds a declaration that `jsonb` took, so one without a U+0000, which is its own stored form: its JSON
and its digest are the values the new code computes, and it compares, takes parts, commits and answers as before
(`UploadProtocolTest` writes such a row by SQL; the statement trace of the upload suites is byte-identical before
and after). No migration. (16) Nothing else that the check of a declaration passes can fail the store at an `open`:
every other string of a declaration is held to no U+0000 by its check (the source's ids, the raw path, the workdir)
or to a syntax that has none (digests, instants); `jsonb` takes every other scalar character at any length the check
passes, and every number a declaration can carry; a start that the time filters cannot place is refused `invalid`
on both paths since F8c. `UploadStoreContract` holds a declaration at those edges on both stores, beside the U+0000
in each display string and in all at their bounds, each against a direct ingest of the same session through
`SessionReads`. (17) The in-memory archive follows: it keeps and binds the stored form too; left as it was it fails
the binding case.

F3, F7, F8 and F9 need nothing from F4 to F6 for their own ports and can run beside them; the cases they add to
F4's contracts wait for F4. What stays PostgreSQL-only by nature, in every
ordering: plans and index use, catalogs, migrations and down scripts, lock waits and `SKIP LOCKED` under contention,
SQLSTATE and timeout cases, JDBC-traffic assertions, pool admission. By the surveys that is roughly these suites:
`ClaimOrderConcurrencyTest`, `ClaimOrderAuthorityTest`, `ClaimOrderDifferentialTest`, `ClaimOrderPlanTest`,
`ClaimOrderMigrationTest`, `TransientPublicationTest`, `StagedGenerationTest`, `GenerationLineageTest`,
`IncrementalPublicationDifferentialTest`, `StreamedPublicationDifferentialTest`, `StreamedSourceTest`,
`RetryFailedJobsTest`, `OwnerTargetConcurrencyTest`, `PassagePostgresBoundaryTest`, `EpochIngestTest`,
`EpochSchemaTest`, `EpochReadDifferentialTest`, `EpochDownScriptTest`, `ArchiveHeadCandidateTest`,
`ArchiveLexicalIndexTest`, `ArchiveLiteralWitnessTest`, `ArchiveProjectionTest`, `IndexedSearchTest`,
`IndexedSearchSnapshotTest`, `SemanticLegBudgetTest`, `ActivitySnapshotDifferentialTest`, `ActivitySnapshotPlanTest`,
`AnnotationContinuationPoolTest`, `PoolWiringTest`, `ChronicleJdbcRuntimeTest`, `LegacyFreeCheckTest`,
`PersistentBrowserSessionTest`, `AccountAuthorityTest`, `LoginAttemptsHttpTest`, `MessageContextBoundaryTest`,
`McpSourceAdmissionTest`, `WorkerFailureServeTest`. R3 asks each to say why in its header.

## 7. Hardest parts for a store without transactions, locks or unique keys

Named from the code. Each entry says what the code does today and which guarantee a storage layer has to provide in
its place. Nothing here designs that layer.

1. **The claim.** Two statements with `FOR UPDATE … SKIP LOCKED` (the source, then the job) and one fenced `UPDATE`,
   in the waiting order inside a savepoint per probe with up to eight probes (`ClaimOrder.scala:162`,
   `Database.scala:526`). *Guarantee needed:* a job is held by at most one claimer per fence value;
   a claimer never waits for another claimer, for an ingest or for a publication; among the candidates it does not
   pass, it takes the first in the lane's order; the claim excludes a concurrent head switch of the same source while
   it reads the revision it claims. *As the port states it since S2-PC1* (`JobClaims`, "Free, and never held up by a
   claim"): no claim is held up for as long as another attempt's work lasts. On a store whose units hold sources and
   jobs a claim waits for none of them and passes what is held; on a store that holds nothing and orders its units
   that write, a claim waits in its process for the units in front of it, each short, and between processes never
   waits and may be refused (`conflict-with-writer`), having taken nothing. A claim that finds nothing to end and
   nothing to take may be a unit that only reads.

2. **Fenced writes.** Every checkpoint, reservation, progress, deferral, failure record and publication step first
   locks the source row, the job row and the revision row and re-reads owner, target epoch, indexing preference and
   lease, and most do it again after the write (`Database.scala:601`).
   *Guarantee needed:* a write of a claim takes effect only if, at one instant, the claim is still current in all of:
   job fence, run and indexing epoch; a lease the store's clock finds valid; the owner's target profile and epoch;
   the owner enabled; the owner's indexing preference epoch; the source not purged and its head not below the claim;
   the revision's binding. And none of those can change between the check and the write.

3. **Lease renewal on a reserved connection.** Renewals take a permit no other work can take, so that they "never wait
   behind publication statements, failure records or any other transaction"; the worker keeps its own deadline with a
   skew margin (`Database.scala:44`, `Models.scala:573`).
   *Guarantee needed:* a renewal's latency is bounded independently of every other load on the store; lease validity
   is judged by one clock for all workers; a renewal that lost its claim says so. *As the port states it since
   S2-PC1* (`SessionArchive.renew`): a renewal is one short unit, and where a store can it keeps what lasts long out
   of a renewal's way. PostgreSQL with a pool of more than one connection keeps capacity for renewals that no other
   work takes, and a renewal waits there only for a unit that holds a row its claim is checked against; with a pool
   of one connection it has one admission for everything, and a long statement delays renewals too
   (`Database.controlConnections`). So "independently of every other load" was more than PostgreSQL gives, twice. A
   store that orders its units lets a renewal wait for the units in front of it, each short, and may refuse it for
   another process's commit, after which the lease is as it was and the worker renews again.

4. **Publication under extended statement timeouts.** A generation is written in committed batches while it is
   staged (statements up to 5 minutes, 1 hour at most), with a durable resume point per batch, parallel search-row
   writers, an advisory lock that makes a new attempt wait for an older attempt's statements still running in the
   database, and a lock timeout on it that is a transient failure (`Database.scala:762`,
   `Database.scala:230`). *Guarantee needed:* no reader ever sees a staged
   generation; batches are idempotent and resumable after a crash at any point; work of a superseded attempt cannot
   land after its successor started; a long write never starves short work or renewals. *As the port states it
   since S2-PC1* (`SessionArchive`, "Resumable" and "A claim that is no longer current publishes nothing"): two
   attempts of one job never add parts to the job's staged generation at once, and nothing an attempt writes after
   its successor began its own staging becomes part of a generation. PostgreSQL keeps it by the successor's bounded
   wait (`LeftoverStaging`), a part in flight completing as a part of its run; a store that records a part only
   under a current claim keeps it by that record: what the lost attempt still writes is never recorded, cannot
   become visible and is removed. A store need not fence a part's own write and may.

5. **The switch.** One short transaction, with a savepoint, changes the staged row, the generation, its lineage
   version and segments, tag counts, three retirement queues, `ch_sources.published`, the rebuild cohort, the
   retirement of older generations and the job, and finds out at its last statement whether the lease still held
   (`Database.scala:925`).
   *Guarantee needed:* all of it or none, at one instant for every reader (search, pinned views, activity); never a
   published generation of a revision older than the published one; exclusive against a concurrent switch, purge and
   rebuild of the same source.

6. **The head switch of ingest and uploads (epoch switches).** Per source: a serialising lock shared by `/api/ingest`,
   every upload operation and two maintenance sweeps; a compare-and-set of the head; an append-only epoch in which a
   revision is "the rows below its counts"; staged rows beyond every count that only one upload attempt may own; the
   switch atomic with job supersession, queueing and the receipt; a trigger that moves the literal-search candidates;
   a purge that may commit while an ingest is in flight (`Database.scala:356`,
   `Uploads.scala:237`,
   `EpochWriter.scala:47`). *Guarantee needed:* writers of one source are
   totally ordered; a revision, its jobs and its receipt appear together; a retry of the same request returns the
   same receipt, a different payload under the same id is refused; committed rows never change or disappear before a
   purge; rows of an attempt that did not commit are never visible.

7. **Owner mutations.** A per-owner mutex, the caller's session or token pinned by row locks until commit, a receipt
   that makes the request id unrepeatable, a savepoint that turns a refused bulk operation into a stored refusal,
   and inside it an operation from any concern, purge included (`Auth.scala:345`).
   *Guarantee needed:* per owner, mutations are serial and atomic with their receipt; a credential revoked
   concurrently either precedes the mutation (which then fails) or follows it; a rebuild or bulk retry is exclusive
   against every ingest, claim and publication of that owner for its duration.

8. **The security and indexing epochs.** Maintained by triggers on seven tables, in the writer's transaction (4.11).
   *Guarantee needed:* a counter that advances atomically with every change of membership, user state, session
   validity, source ownership or tombstone, and with every deletion of a source, revision or generation, whichever
   code path makes the change; readers compare two reads of it around their work.

9. **Consistent reads with authorization inside.** Indexed reads take authorization, counts, ranking and payload from
   one repeatable-read snapshot; the vector scan evaluates the reader's visibility per index tuple before its limit;
   a short candidate window is completed by a second pass or refused; the archive search keeps its page in a
   transaction-local table so that the count and the evidence come from one execution (4.5, 4.8). *Guarantee needed:*
   one consistent version of sources, memberships, publications and index rows per read; visibility applied before
   limits and counts; a window that is complete or an explicit refusal.

10. **Uniqueness that is the check.** Receipts, sources per owner and key, one job per source, revision and profile,
    lineage versions, one live upload per source and per intent, message ids per epoch, user names, dense attempt
    numbers (4.3). Several are enforced only by the constraint and surface as a caught violation. *Guarantee needed:*
    insert-if-absent and compare-and-set that hold under concurrent writers, with the loser told so.

11. **Cascading deletion.** Purge and group deletion issue a handful of statements and rely on foreign-key cascades for
    the rest (4.4). *Guarantee needed:* the derived tree of a source disappears atomically with its tombstone for every
    reader, and no orphan row can be read through another path afterwards.

12. **More than one process.** `serve`, `serve-standby` and `migrate` on one database; a start-up of three phases,
    each atomic and exclusive across processes only while it runs, which can fail between phases and is completed by
    the next start because every phase can be run again (4.1); a start that supersedes older jobs; maintenance in
    every serving process (4.9). *Guarantee needed:* either an enforced single writer process, or every guarantee
    above across processes; for start-up itself, phases that are each all-or-nothing and repeatable, exclusion per
    phase, and a re-run that converges. The plan's working assumption is a single writer; this inventory found three
    places that today assume more than one process: the start lock, the standby mode, and `migrate` beside a serving
    process.

## 8. Risks and unknowns

### 8.1 In the design

1. **PostgreSQL-defined values are part of the observable contract** (4.12): case folding, the byte count of
   `jsonb::text`, the web-search query language and its ranking, `numeric` text in cursors, bytewise and folded
   orders. The existing doubles approximate them and say so (3.2). Each needs an owner decision before its slice:
   define the value in the port and make PostgreSQL conform, or loosen the contract. F1 (bytes), F2 and F8 (folding,
   ranking, order) meet this first.
2. **Rule duplication.** Coarse operations put domain rules inside each adapter. `DummyArchive` already restates 400
   lines of them. Without shared decision functions (6.2 item 3) a third implementation triples the surface on which
   the backends can drift, and contracts only pin what they exercise.
3. **Logic in the database** (4.11) is invisible to a port extraction that works from Scala call sites: the epochs,
   head candidates, immutability, the delete guard, the start-up supersession. The in-memory store must implement
   each one explicitly, and each needs a contract case, or the dual suites pass while the second store is wrong.
4. **The tested path is not always the production path.** `OwnerReindex` is exercised by two dual suites through
   `PostgresOwnerReindex`, which production never constructs; production runs the same SQL inside the mutation
   transaction with the receipt (2.4). The same risk applies to any port whose adapter is introduced beside, not
   under, the existing caller.
5. **"No production behaviour change" limits the refactoring.** Moving the password verification out of the login
   transaction, replacing the database clock, or merging the two epoch reads would each change lock timing or
   semantics. They are listed in 6.4 as things to keep.
6. **Shared account core.** An in-memory Chronicle account plane needs the shared in-memory core, which is in
   `service-auth`'s test sources behind a package-private constructor; Manure and Blabber depend on it with
   `test->test`, Chronicle does not (`build.sbt:279`). F5
   waits for slice G or takes the same dependency.
7. **Size.** 463 SQL call sites and 136 transaction sites, 673 PostgreSQL-only test definitions against 124 dual ones.
   The slices of 6.5 move perhaps a third of the PostgreSQL-only definitions to both stores (an estimate from the
   surveys' candidate lists, not a count); the rest stay PostgreSQL-only by nature.
8. **What a maintenance pass is to a semantic search** (4.11, last row; `StorageMaintenance` since F4's follow-up).
   PostgreSQL's semantic leg scans an approximate index under a budget of examined entries, and entries that
   cannot be hits spend it: those of staged generations and of replaced ones until `sweepStaged` and `retire`
   removed them, and after that until autovacuum reclaimed them (migration 026 tunes it for this). The port
   therefore promises that a pass changes no hit, and allows a store to refuse a semantic search `unavailable`
   while such entries fill its scan's budget. A second store has to choose: a semantic leg that examines every
   entry it may answer (the exact scan under a filter that the ClickHouse design accepted with Q261) has no
   budget, so neither a pass nor a reclaim decides whether a search is answered, and the search leg of
   `StorageMaintenanceContract`'s invisibility case can expect an answer on both sides of a pass; a leg with a
   bound on examined entries inherits PostgreSQL's dependency and needs its own rule for when removed entries stop
   costing the scan (merged parts, a filter ahead of the scan).

### 8.2 In the tests

Findings of the surveys; the citations were checked by script.

1. **Order dependence recorded in the build.** `ArchivePostgresTest` is isolated because "its fixture keeps
   ch_groups/ch_members, so two cases fail after ArchivePublishedFormatTest" (`build.sbt:253`);
   its reset truncates six tables and not those two (`test/ArchiveContract.scala:542`).
2. **One shared database per group, cleaned at the start only.** Most fixtures truncate a list of tables when a case
   begins and nothing afterwards, each with its own list (`test/OwnerProfilesTest.scala:99`,
   `test/ReindexCohortTest.scala:12`).
   Cases then assume an empty store: claims over all owners that take `.get`, totals of exactly one, whole-table
   counts and `to_jsonb` fingerprints of whole tables.
3. **Global rows that suites change and leave.** Users are disabled by SQL and come back only with the next
   `Database.initialize` (`test/IndexCheckpointsTest.scala:111`), also inside
   the PostgreSQL legs of dual suites; every fixture rewrites every owner target
   (`test/OwnerProfilesTest.scala:100`); index profiles and embedding
   spaces registered by a suite's configuration are never removed, and one suite reads them all; extra users are
   created through `initialize` and stay; the security epoch moves with every truncate.
4. **Fixed identities.** Nearly every suite uses the three configured users a, b, c
   (`test/Fixtures.scala:97`); sources are random.
5. **Arrange and assert through SQL.** 1,628 statement call sites in 107 test files. Job states, leases, fences and
   order values are planted by `UPDATE ch_jobs` (`test/ClaimOrderFixtures.scala:55`);
   sharing by inserts into `ch_groups` and `ch_members`; publications by inserts that bypass the archive
   (`test/TestPublications.scala:14`);
   outcomes are read from tables. A dual suite needs each of these as an adapter hook or a port read.
6. **Helpers typed to the PostgreSQL classes.** `headSnapshot` (6.2), fixtures that hand out `Database` and
   `PostgresArchive`, tests that call SQL modules with a `Connection` (`Jobs.retry`, `RetryFailedJobs`,
   `ReindexCohort.status`, `IndexCheckpoints.reusable`, `PassageStorage.*`, `SemanticLeg.configure`), and tests that
   pin production SQL text through JDBC proxies registered in `DriverManager` (`test/ReadSourceFixture.scala:128`).
7. **Schema, role and database surgery.** Triggers and functions created on production tables to stall or fail a
   statement, constraints dropped and restored (one inside a dual suite's PostgreSQL leg, `test/Fixtures.scala:59`),
   roles and the database's `TEMP` privilege changed, a cluster-wide role setting changed
   (`test/SessionMessageSearchTest.scala:244`), down scripts run through
   `psql`.
8. **Process-wide state.** The production graph claims the process's one service pool (23 files); JDBC drivers are
   registered for the JVM (11 files); `System.out` and `System.err` are swapped in two suites; some `Database`s are
   never closed.
9. **Real time.** Lease expiry by sleeping, lock waits detected by polling `pg_stat_activity`, statement and lock
   timeouts of 100 ms to 5 s with wall-clock assertions, a zero-second lease inside a dual contract. Ten suites are
   isolated in `build.sbt` for timing or load.
10. **Two PostgreSQL legs do not run on the migrations' schema.** `ActivityPostgresTest` and `RetryFailedJobsTest`
    create their tables from DDL written in the test (`test/ActivityTest.scala:440`);
    `ExpressionHintsPostgresTest` uses a private schema with the real migrations.
11. **Skips.** Outside the runner scripts a PostgreSQL case is skipped, not failed (3.3).

### 8.3 Not verified

- Nothing was run. Every statement about behaviour is a reading of code.
- `Http.scala`, `Mcp.scala`, `McpTestRuns.scala`, `Models.scala`, `Core.scala`, `Activity.scala` and `ArchiveSearch.scala`
  were read in part; the other 41 main files without SQL were not read beyond greps.
- The per-case split of the 17 mixed test files, the "dual afterwards" lists of 6.5 and the PostgreSQL-only list at
  its end are the surveys' judgement.
- The inference of 4.9 (a start or `migrate` beside a running worker supersedes its leased older-revision jobs) and
  whether `serve-standby` is deployed beside `serve` at all (the Nix modules were not read).
- The sizes of 6.5 are estimates without a spike.
- The seed cases named for F4's three contracts were chosen by their titles; whether the in-memory archive models
  an owner's indexing choice (a hook of `AccessEpochsContract`) was not checked.
- `CONTRACT.md` and `docs/operations.md` may state guarantees that the code relies on and this document missed.
- The shared building blocks' own SQL and locks (`ImperativeAccountSql`, `AccountSql`, `CandidateSql`,
  `JdbcTransactionEngine`).

## Appendix A. Tables by concern

51 tables in 29 migration files. Ingest: `ch_sources`, `ch_revisions`, `ch_ingest_receipts`, `ch_revision_info`,
`ch_messages`, `ch_archive_fragments`, `ch_epochs`, `ch_epoch_messages`, `ch_epoch_raw`, `ch_epoch_records`,
`ch_epoch_fragments`. Uploads: `ch_uploads`, `ch_upload_parts`, `ch_upload_parents`. Jobs: `ch_jobs`,
`ch_index_checkpoints`, `ch_index_checkpoint_refs`, `ch_annotation_attempts`, `ch_annotation_partials`,
`ch_annotation_active_chains`, `ch_reindex_requests`, `ch_reindex_members`, `ch_owner_targets`, `ch_index_profiles`,
`ch_embedding_spaces`. Publication: `ch_generations`, `ch_staged_generations`, `ch_chunks`, `ch_search_chunks`,
`ch_problem_passages`, `ch_problem_spans`, `ch_problem_pieces`, `ch_context_spans`, `ch_generation_tags`,
`ch_generation_lineage`, `ch_lineage_segments`, `ch_lineage_tags`, `ch_lineage_tag_deltas`, `ch_lineage_retirements`,
`ch_generation_retirements`, `ch_search_retirements`. Accounts: `ch_users`, `ch_sessions`, `ch_tokens`, `ch_groups`,
`ch_members`, `ch_invites`, `ch_mutations`, `ch_security_epoch`. Other: `ch_collector_progress`,
`ch_schema_migrations`. Shared tables created by `service-auth` in the same database: `ponygirls_imperative_users`,
`ponygirls_indexing_preferences` and their schema ledger.

## Appendix B. How the numbers were produced

From `chronicle/server/src/main/scala/chronicle` (33 files with SQL, 463 sites):

```sh
grep -o -h -E '\bSql\.(exec|rows|one|lock)\b' *.scala | sort | uniq -c    # 185 exec, 58 rows, 186 one, 13 lock
grep -c -E '\.(prepareStatement|createStatement)\(' *.scala               # 23, of which 2 inside the Sql helper
grep -o -h -E '\bSql\.[a-z]+' *.scala | wc -l                             # 487, the first measurement
grep -h -E '\bConnection\b' *.scala | wc -l                               # 281 lines, in 32 files
```

Transaction sites: lines that are not comments and match
`\b(db|archive\.db|s\.database)\.(transaction|transactionWithin|extendedTransaction|publication|control)\b` or
`IndexedRead\.transaction\(`, plus the calls of the five files' private wrappers named in 5.2, minus the seven
wrapper definitions.

From `chronicle/migrations` (comment lines excluded where it matters):

```sh
grep -o -h -E 'CREATE TABLE IF NOT EXISTS [a-z_]+' *.sql | awk '{print $NF}' | sort -u | wc -l   # 51
grep -o -h 'REFERENCES' *.sql | wc -l            # 58
grep -o -h 'ON DELETE CASCADE' *.sql | wc -l     # 38
grep -o -h -E 'CREATE (OR REPLACE )?TRIGGER [a-z_]+' *.sql | wc -l    # 23
grep -o -h -E 'CREATE (OR REPLACE )?FUNCTION [a-z_]+' *.sql | awk '{print $NF}' | sort -u | wc -l  # 7
grep -v -h -E '^\s*--' *.sql | grep -o -E 'CHECK ?\(' | wc -l         # 77
```

From `chronicle/server/src/test/scala` (157 files):

```sh
grep -o -h -E '(^|[^A-Za-z0-9_.])test\s*\(\s*(s|f|raw)?"' chronicle/*.scala ponygirls/auth/*.scala | wc -l   # 1112
grep -o -h -E '\bSql\.(exec|rows|one|lock)\b' chronicle/*.scala | wc -l                                      # 1628
```

Test definitions were attributed to the top-level class whose lines contain them. The 14 abstract contract classes
are "both"; the classes that touch no store were named by hand from the surveys; the per-case split of the mixed
classes is the surveys'.
