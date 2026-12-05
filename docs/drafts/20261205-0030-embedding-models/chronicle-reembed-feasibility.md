<!-- Survey report of a read-only agent, 2026-12-05, on main at 2cea0bd98. Statements are the agent's reading of the code; lines the design relies on were read again by the coordinator where the design says "checked". -->

## Summary

- All three mechanisms are feasible on PostgreSQL; none forces ClickHouse work to compile.
- The annotation input and window segmentation do not depend on the embedding configuration, so a P2 job can replay P1's decisions byte for byte.
- Cross-profile reuse (A/A2) is blocked today in three places: the content hash contains the profile, the lookup has `j.profile=?`, and the reference read re-checks the content hash.
- Checkpoints are deleted only by purge and by a run's own `discardCheckpoints`; checkpoints written before migration 027 have no content hash and can never be reused.
- A job under a new profile cannot pick the old generation as incremental parent (`p.profile=?`), so it publishes a root and vector spaces never mix inside a generation.
- B cannot copy rows as they are: `ch_chunks.id` is a global primary key and the id is also inside `value`; B also needs the parent's cut and new port reads.
- The exact embedder input is recoverable: it is `value->>'text'` plus the configured document prefix.
- An ordinary root switch retires only the old generation's search rows; the old `ch_chunks` rows stay unless an explicit rebuild retires them, so either mechanism doubles the 128 GB table unless it adds a payload retirement.
- Relaxing the guard gives partial semantic and hybrid results (both legs of hybrid); lexical mode is unaffected. No "not yet indexed" count exists in `SearchResult`.
- With an unchanged dimension, old vectors share the HNSW index and spend the scan budget; semantic search would often answer `unavailable` (incomplete) early in the transition (inference).
- Choice: A2 (job pipeline, reuse of the published lineage's decisions whatever their profile). B is large and still needs the pipeline for sessions whose head is ahead of their publication.

Paths below are relative to `chronicle/server/src/main/scala/chronicle/` unless they start with `chronicle/`. Nothing was run; every cost figure is read from code or the README.

## 1. Phase W reuse path

**Trace.**
- `indexWindows` reads each window from the database, builds `input=[window.sourceJson, carry|null]` and the key (`Models.scala:561-572`).
- `Windows.work` calls `archive.windowWork` and falls to `run` (the model call) only on `None` (`Models.scala:227-234`). `decision` and `embed` both go through it (`:242-250`, `:375-397`).
- `PostgresArchive.windowWork` is `IndexCheckpoints.read(...)` else `IndexCheckpoints.reuse(...)`, between two `checkpointAuthority` checks (`Database.scala:634-639`).
- `reuse` skips a rebuild's run, calls `reusable` and inserts a row in `ch_index_checkpoint_refs` (`IndexCheckpoints.scala:158-163`).

**What blocks P2 from taking P1's decision.**
1. The content hash holds the profile: `hash(["window-reuse-v1", claim.profile, input])` (`IndexCheckpoints.scala:88-89`). A P2 key never equals a hash stored by a P1 job.
2. The lookup: `WHERE k.content_hash=? AND k.stage=? AND j.session_id=? AND j.profile=? AND (k.job_id,k.run_id)<>(?,?)` (`IndexCheckpoints.scala:145`).
3. The reference read: `key.contentHash.forall(expected => Option(row.getString("content_hash")).contains(expected))`, else `internal` "checkpoint reference does not name its accepted output" (`IndexCheckpoints.scala:108`). Every later read by the P2 run (a resume, phase P) goes through this.
4. A confirmed rebuild's run takes nothing (`rebuilding`, `IndexCheckpoints.scala:153-154`). An automatic path must not write `ch_reindex_members` rows for its jobs, or must exempt them.

**Change needed (inference).**
- Compute the v1 hash once per candidate earlier profile and probe `k.content_hash = ANY(?)`.
- Replace `j.profile=?` by the candidate profiles.
- Let `referenced` accept any of those hashes.
- The same rule is restated in `MemoryPublications.reuse` (`chronicle/server/src/test/scala/chronicle/MemoryPublications.scala:59-68`, `job.profile==claim.profile` at `:66`) and in the port's documentation ("another run of the claim's source and profile", `IndexCheckpoints.scala:60-73`).
- Embedding parts need no change: their hash holds the space, so P2 misses and embeds afresh (`IndexCheckpoints.scala:91-92`).

**Is the input identical across profiles?** Yes.
- Segmentation uses only constants of `ProblemPassages` (`ProblemPassages.scala:19-29`, `Source.next` `:122-166`); no `Config` is read there. Those constants are part of `ProblemPassages.identity` (`:465-471`), which is in the descriptor.
- The carry is `initialSummary, updatedSummary, tags, sourceBytes, omittedPrefixBytes, sourceTail` (`ProblemPassages.scala:457-463`). It holds no ids and no vectors, and derives from earlier decisions only.
- The run id enters passage and piece ids only (`ProblemPassages.scala:209`, `:219`).
- One embedding-dependent outcome that is not the input: the window budget is `pieces*(8*dimensions+13312)+spans*256` (`Models.scala:44-45`, checked at `:380-381`). A window admitted under a small dimension can fail `index-budget-exceeded` under a larger one.

**Index.**
- `ch_index_checkpoints_content ON ch_index_checkpoints(content_hash) WHERE content_hash IS NOT NULL` (`chronicle/migrations/027_window_reuse.sql:11`).
- The ordering probes `ch_generations_run` and `ch_index_checkpoint_refs_referrer` (`chronicle/migrations/028_generation_lineage.sql:43-44`).
- A lookup with `= ANY` over a few hashes would still use the content index (inference). The profile filter is a join filter on `ch_jobs` today and stays one.

**Deletion and dangling references.**
- Checkpoints are deleted only by `IndexCheckpoints.discard`, a run's own window (`IndexCheckpoints.scala:165-170`), and by `ON DELETE CASCADE` from `ch_jobs` (`chronicle/migrations/010_index_checkpoints.sql:7`).
- The only `DELETE FROM ch_jobs` in main code is purge (`Auth.scala:526`). No retention or retirement of checkpoints was found (grep `ch_index_checkpoints` over main code: only `IndexCheckpoints.scala`).
- A rebuild's upsert and a retry of a Complete job give the job a new `run_id` and leave the old run's rows (`ReindexCohort.scala:69`, `Database.scala:207`).
- The reference has a foreign key without an action to the exact checkpoint (`027_window_reuse.sql:27`), checked at statement end "so purge's one delete of the source's jobs removes jobs, checkpoints and references together" (`027_window_reuse.sql:7-8`). Cross-profile reuse stays inside one session, so purge still works.
- Consequence (inference): a `discard` of a checkpoint that another run references fails on the foreign key. This exists today; P1 jobs are never claimed again once the target moved, so A adds no new case.
- Checkpoints written before 027 have `content_hash` NULL and are "never reused" (`027_window_reuse.sql:3-4`). Whether production has published generations built from such checkpoints cannot be told from code.

## 2. Phase P inputs

**What it reads.**
- `Replay.Steps` re-reads the source window by window and decodes each decision from `archive.checkpoint` (`Models.scala:413-427`).
- A missing checkpoint is `internal` "accepted window result missing for the publication" (`Models.scala:411`).
- P1 (`passages`, `:436-473`) needs every window's decision and validates each window against the source (`ProblemRows.Validation.window`, `ProblemsPublication.scala:137-174`).
- P2 (`pieces`, `:474-523`) replays again and needs every embedding part of every window from `from` on (`:508-510`), own or by reference.
- So a root needs all decisions twice and all embedding parts once.

**Incremental publications.**
- The parent is the published generation with its lineage, version and cut (`ProblemsPublication.scala:27`, `:58-64`).
- The child replays from `cut.window` (`Models.scala:415-417`) and writes only what the parent does not hold.
- At the switch each overlapping segment row is closed and its parts outside the child's ranges are inserted again "with their origin", "so a window whose metadata stayed keeps its rows and ids" (`PassageStorage.scala:128-135`, code `:155-175`).
- Kept pieces are the parent's `ch_chunks` and `ch_search_chunks` rows, with the parent's vectors. Only superseded ranges are queued in `ch_search_retirements` (`PassageStorage.scala:171-174`).
- Pieces of the open passage that are rewritten keep the parent's vector: `member.copy(chunk=member.chunk.copy(id=..., summary=..., tags=...))` (`Models.scala:497`); the vector comes from `ch.embedding::text` (`PassageStorage.scala:281`, `:307`).

**Parent restricted to the profile?** Yes (`Database.scala:719`):
`WHERE s.id=? AND p.lineage IS NOT NULL AND p.lineage_version IS NOT NULL AND l.cut IS NOT NULL AND p.profile=? AND NOT p.retired AND p.passage_format IN (...)`, bound to `claim.profile` (`:724`).
- A P2 job therefore gets `None` and publishes a root from window 0. No mixing is possible today.
- The memory restatement is at `MemoryPublications.scala:169`.
- The lineage version index is unique (`028_generation_lineage.sql:20`).

## 3. What a generation consists of

| Table | Columns written | Where | Depends on |
|---|---|---|---|
| `ch_generations` | id, session_id, revision, profile, passage_format, passage_count, run_id, lineage; later lineage_version, passage_count | `PassageStorage.scala:80`, `:91`, `:119`; `Database.scala:864` | profile id |
| `ch_staged_generations` | generation, job_id, run_id, phase, resume | `PassageStorage.scala:85`, `:93` | — |
| `ch_lineage_segments` | 4 rows per root (one per kind), `since` NULL until the switch | `PassageStorage.scala:81-82`, `:120`, `:150-176` | — |
| `ch_generation_lineage` | generation, parent, last_window, cut, pieces | `PassageStorage.scala:106-111` | cut holds passage state and ids, no vectors |
| `ch_problem_passages` | generation, id, ordinal, initial_summary, value, span_count | `PassageStorage.scala:235-236` | — |
| `ch_problem_spans`, `ch_context_spans` | per span | `PassageStorage.scala:238-240` | — |
| `ch_generation_tags` | generation, tag | `PassageStorage.scala:237`, `:261` | — |
| `ch_lineage_tags` / `ch_lineage_tag_deltas` | pieces per tag | `PassageStorage.scala:262-263`, `:270-271` | — |
| `ch_chunks` | id, generation, value jsonb, document tsvector, embedding vector, ordinal | `PassageStorage.scala:253-256` | vector |
| `ch_problem_pieces` | generation, chunk_id, passage_ordinal, piece_ordinal | `PassageStorage.scala:257` | — |
| `ch_search_chunks` | id, generation, session_id, revision, profile, document, embedding, ordinal | `PassageStorage.scala:328` | vector and profile, per row |
| `ch_sources.published` | pointer | `Database.scala:876` | — |
| `ch_reindex_members` | completed_generation, retirement_generation | `ReindexCohort.scala:91-94` | — |

No counter on `ch_sources` was seen in the switch (only `UPDATE ch_sources SET published=?`).

**Embedder input.**
- The embedder receives `batch.map(_.text)` (`Models.scala:387`), prefixed with `config.embedding.documentPrefix` (`Models.scala:143`).
- `chunk.text` is the exact source slice (`ProblemPassages.scala:219`).
- Phase P changes only summary and tags (`Models.scala:519`) and stores the whole `Chunk` as `value` (`PassageStorage.scala:255`).
- So B can embed from `ch_chunks.value->>'text'` without the source.

**Constraints a copy must satisfy.**
- `ch_chunks(id uuid PRIMARY KEY, ...)` (`chronicle/migrations/001.sql:13`) and `ch_search_chunks.id PRIMARY KEY REFERENCES ch_chunks(id)` (`chronicle/migrations/002.sql:4`): chunk ids must be new, and the id inside `value` must be rewritten. Ids are `id(namespace=run,"piece",ordinal)` (`ProblemPassages.scala:275`).
- `ch_problem_passages PRIMARY KEY(generation,id)` and `UNIQUE(generation,ordinal)` (`chronicle/migrations/008_problem_passages.sql:10-11`): passage ids may be kept.
- `ch_problem_pieces` has foreign keys to `(generation,chunk_id)` and `(generation,passage_ordinal)` (`008_problem_passages.sql:32-33`).
- A published lineage version above 0 holds rows of several origins. The copy must read through `GenerationRows.members` (`GenerationRows.scala:32-37`) and write a flat root: `lineage=id`, version 0 at the switch (`PassageStorage.scala:119-120`).
- `ch_generation_lineage.cut` must be carried over, or the session's next append is a root (`l.cut IS NOT NULL`, `Database.scala:719`). The cut holds the open passage's id and the validation snapshot's passage ids (`ProblemPassages.scala:233-248`, `ProblemsPublication.scala:186-193`), so passage ids must be kept or the cut rewritten. It must have been written under the configured horizon (`Database.scala:726`).
- `ch_generations.run_id` is nullable (`chronicle/migrations/011_context_coverage.sql:6`), but the reuse order identifies the published lineage through it (`IndexCheckpoints.scala:146`), and `staged` and `switch` match on `job_id, run_id` (`PassageStorage.scala:68`, `Database.scala:862`). B needs a job and its run.
- `ch_jobs UNIQUE(session_id,revision,profile)` (`001.sql:11`): the job is the head job of P2. The Archive rows and Activity read the job of the owner's target profile (`ArchiveIndex.scala:296-297`).
- The generation is staged with `claim.revision` (`PassageStorage.scala:80`). A copy is therefore exact only when the published revision is the head revision (inference); otherwise the windows after the publication need the pipeline.
- Dimensions are checked at write: `batch.forall(_.vector.size==config.embedding.dimensions)` (`Database.scala:795`).

**Retirement.**
- A root switch queues the previous generation with `payload=false` (`Database.scala:870-872`) and its lineage (`PassageStorage.scala:127`).
- `retireStep` with `payload=false` deletes only `ch_search_chunks` rows; `ch_chunks` rows are deleted only for `payload` (`PassageStorage.scala:388-394`).
- `payload=true` and `retired=true` are set only by a rebuild cohort's publication (`ReindexCohort.scala:94-101`), which also demands a root (`:97`).
- A published or staged generation is never retired (`PassageStorage.scala:385`).
- So without cohort rows, both A and B leave the old generation's `ch_chunks`, passages and spans in place.

## 4. Owner targets and automatic retargeting

**Trace.**
- Seed at start, for owners without a row only: `INSERT INTO ch_owner_targets(owner,profile) SELECT id,? FROM ch_users ON CONFLICT DO NOTHING` (`PostgresLifecycle.scala:136`). New accounts are seeded at `Auth.scala:138`.
- Ingest: `ingestTarget` resolves an unknown target while the owner's indexing is on (`Database.scala:27-31`). `resolve` throws `unavailable` "retained target profile is not executable by this deployment" (`IndexProfiles.scala:16`). The catalog holds exactly one profile (`IndexProfiles.scala:28`).
- Activity reads resolve too (`Activity.scala:232-236`).
- Claims: `Check(profiles.subsetOf(knownProfiles), ...)` (`Database.scala:409`, `:417`); owners are selected by `t.profile IN(...)` (`Database.scala:449`, `ClaimOrder.scala:108`).
- Claim authority: `target.profile==claim.profile && target.epoch==claim.targetEpoch && knownProfiles.contains(claim.profile)` (`Database.scala:516`).

**What the two existing transitions do.**
- Rebuild cohort (`ReindexCohort.scala:52-74`):
  - target row `FOR UPDATE` (`:20`), all sources and jobs of the owner `FOR UPDATE` (`:58-59`);
  - epoch+1 (`:62-64`);
  - every Queued or Running job superseded as `explicit-rebuild-superseded` with fence+1 (`:66`);
  - one job per head, upserted with a new `run_id`, `waiting_since=now()`, `bulk=true` (`:69`);
  - request and member rows (`:71-72`).
- Profile switch (`OwnerProfileSwitch.scala:50-63`): target `FOR UPDATE`, epoch+1, unfinished jobs of other profiles superseded as `profile-switch-superseded`; no jobs queued.

**What an automatic retarget at start has to do (inference).**
- Run in the first start transaction after `IndexProfiles.register` (`PostgresLifecycle.scala:109`), under the start lock (`:92`).
- For each owner whose target's space differs from the configured one:
  - lock the target row `FOR UPDATE` — claims and writers take it `FOR SHARE` (`IndexProfiles.scala:42`);
  - set the profile and bump the epoch, so claims of another process lose authority (`Database.scala:516`);
  - supersede unfinished jobs of other profiles through `Jobs.supersede`, which also ends annotation partials (`Database.scala:188-189`);
  - upsert one job per live head with a new run, `waiting_since=now()`, `bulk=true`, as `ReindexCohort.scala:69` does.
- The upsert matters when the configuration returns to an earlier profile: the job row already exists.
- No `ch_reindex_members` rows, or reuse is off (`IndexCheckpoints.scala:153-154`). Three things then stop coming for free:
  - payload retirement (`ReindexCohort.scala:94-101`);
  - `ReindexStatusResult`;
  - the bulk class on a reseed — `bulkSql` derives bulk from cohort membership or a retry epoch (`ClaimOrderSeed.scala:11-13`), and `reseed` rewrites every unfinished job (`:26-32`). The start fill touches only NULLs (`:17-18`).
- The owner's rebuild preview hash covers target, epoch and jobs (`ReindexCohort.scala:23-33`), so an open preview becomes a conflict after the retarget; that is the existing behaviour.

**Claim order.**
- Default `claimOrder` is `SourceId` (`Core.scala:80`).
  - Owners are asked in id order and the first owner with a candidate wins (`Database.scala:449-450`, `:500`).
  - Within an owner the order is `ORDER BY s.id` (`Database.scala:469-472`).
  - There is no bulk or fresh distinction. A live ingest waits until its source id is the smallest claimable one, and later owners wait for earlier ones.
- `Waiting` mode:
  - Order within a step is `ORDER BY j.waiting_since,j.session_id` (`ClaimOrder.scala:57`; `ClaimRule.waitingOrder`, `ClaimRule.scala:74-75`).
  - All jobs of one start share one `now()`, so they run in session-id order, neither newest nor oldest first.
  - Lane 0 takes sized jobs, then any. Bulk lanes take bulk, then fresh. The other lanes take fresh, then bulk (`ClaimRule.scala:102-106`; `ClaimLane.of`, `JobClaims.scala:10-11`).
  - At least one fresh lane exists (`Core.scala:86-89`), so live ingest overtakes.
  - Exception: a revision switch on a session with an unfinished bulk job inherits its `waiting_since` and `bulk` (`Database.scala:217-231`).
- Large sessions:
  - A job above `LargeJobs.windows` indexed windows is deferred to the large lane (`Models.scala:543-548`).
  - For a root, `indexed` is the total (`:542`).
  - Under A, every large session therefore runs serially in one lane although it calls no annotation model.
- Lanes are `annotationSessions`, at most 8 (`Models.scala:806`, `Core.scala:82`). A job's embedding parts are sequential (`Models.scala:383`).

## 5. Search during the transition

**The guard** (`IndexProfiles.scala:81-96`): the reader's own target has a verified descriptor (`:84-89`), the configured space is registered (`:90-91`), and no visible owner target or published generation is in another space (`:92-95`). Callers: `Search.scala:392`, `ArchiveIndex.scala:432`; the memory version is `chronicle/server/src/test/scala/chronicle/MemorySearch.scala:74-77`.

**Statements that become partial if the third check is relaxed.**
- `Search.scala:332`: ANN leg, `vector_dims(ch.embedding)=$dimensions AND compatibleSql("ch.profile")`.
- `Search.scala:335` with `visibleChunks` (`:349-350`): exact leg.
- `Search.scala:339`: the lexical leg of hybrid carries the same two predicates. Hybrid loses not-yet-embedded sessions from both legs.
- `Search.scala:353`: `visibleCount` counts only compatible rows, so "complete" means complete among embedded rows.
- `Search.scala:366`: the legacy oracle.
- `ArchiveIndex.scala:306` (count), `:336` (index leg), `:339` (exact leg).
- Archive semantic membership is `EXISTS(SELECT 1 FROM a$index WHERE session_id=c.id)` (`ArchiveIndex.scala:345`). A negated semantic operand would then include not-yet-embedded sessions (inference): the partial result is wrong by inclusion as well as by omission.
- Not affected: lexical mode has no profile predicate (`Search.scala:325-326`); Archive lexical operands read fragments (`ArchiveIndex.scala:324-329`); facets and tags (`Search.scala:428-470`).

**Existing notion of "not yet indexed".**
- None in the search result: `SearchResult { hits total countScope rankingLimit }` (`chronicle/models/chronicle.baboon:73-78`).
- Per row only: `SessionInfo.indexedRevision` (`chronicle.baboon:65`) and `ArchiveRow.headJob` / `publishedView` (`chronicle.baboon:253-257`).
- MCP prints `total`, `countScope`, `rankingLimit` (`McpText.scala:110-111`) and promises "Search modes do not silently degrade" (`Mcp.scala:232`).
- A count is a new wire field. Its statement is the guard's own predicate turned into a count (`IndexProfiles.scala:92-94`) (inference).

**`SemanticLeg.complete` when most index rows are incompatible.**
- Every rejected index entry spends the scan budget (`SemanticLeg.scala:7-9`).
- A short leg is rerun exactly when its visible set is at most `exactScanChunks`. Otherwise it reruns through the index with 1,000,000 tuples, 64 times the scan memory and 5 s (`SemanticLeg.scala:14-17`, `:49-58`). A leg still short fails the request `unavailable` (`:57`, `:76-78`).
- Same dimension: old and new vectors share `ch_search_hnsw_d<dims>`, whose predicate is only `vector_dims(embedding)=$dimensions` (`PostgresLifecycle.scala:107`). While millions of old entries remain, legs will often be short and large corpora will answer `unavailable` rather than partial (inference). It improves as old search rows are retired and vacuumed (`chronicle/migrations/026_staged_generations.sql:25-26`).
- Changed dimension: the start creates a new partial index holding only new rows (`PostgresLifecycle.scala:107`), so old rows cost no budget. `CandidateSql.annDistance` is in the shared retrieval library and was not read.
- That `CREATE INDEX` runs inside the start transaction over a 47 GB table (inference: a full heap scan for the partial predicate).

## 6. Embedding-only cost (A/A2, per session)

**Source reads.** Four full passes, each fetching the messages:
- the count pass (`Models.scala:527-538`, called at `:541`);
- phase W, which reads every window even when the decision is reused, because the input and the pieces are derived from the source (`:561-575`);
- P1 (`:436`);
- P2 (`:502`).
The `lead` pass does not advance under the default horizon (`:478-479`).

**Per window.**
- One `windowWork` transaction: two authority checks, the reuse query, one reference insert (`Database.scala:634-639`).
- One progress update (`Models.scala:575`).
- In phase P, two `checkpoint` reads of the decision.

**Per embedding part** (at most 16 pieces, `Core.scala:84`).
- A `windowWork` miss, `authorizeModelDispatch`, the call, the checkpoint write (`Models.scala:384-388`); one read in P2.
- The README measures a part of 16 pieces at 1,024 dimensions as "190 KiB of text" and 88 ms per write (`chronicle/README.md:510`).
- Inference: 5.8 M pieces / 16 ≈ 362,500 parts ≈ 64 GiB of checkpoint text at 1,024 dimensions. It is never deleted (section 1).

**Publication.**
- P1 and P2 run in batches of at most 500 rows or 8 MiB (`PassageStorage.scala:23-24`).
- P3 runs in statements of 500 search rows (`Database.scala:132`) by at most 4 writers for the whole process (`PassageStorage.scala:26`).
- The statement timeout is 5 minutes by default and at most 1 hour (`Core.scala:114-115`).
- HNSW insertion in P3 is the per-row bottleneck the code is tuned around (`PassageStorage.scala:25-26`). 5.8 M rows pass through it under either mechanism.

**Retirement.**
- Bounded deletes of 10,000 rows per transaction (`PassageStorage.scala:29`), per generation (`:384-396`).
- A lineage first queues each of its generations (`:342-353`).
- The worker retires after its switch and maintenance finishes the rest (`Models.scala:591-594`, `PostgresMaintenance.scala:63-66`).
- Nothing was found that is unbounded per generation.

**Storage.** A new root rewrites `value`, `document` and vector for every piece, and the old rows stay (section 3).

## 7. Tests that pin the behaviours

Paths under `chronicle/server/src/test/scala/chronicle/`.

**Reuse across profiles.**
- `WindowReuseTest.scala`: the contract cases at `:79`, `:103`, `:119`, `:171`, and the PostgreSQL cases at `:231`, `:264`, `:311`, `:342`. None crosses a profile; new cases are needed.
- `MemoryPublications.scala:59-68` restates the rule.
- `IndexCheckpointsTest.scala:9` is the port contract and also runs on ClickHouse (`:95`).
- `IncrementalPublicationDifferentialTest.scala:528-537` bounds the lookup's rows examined.
- `AnnotationContinuationTest.scala:649` pins references.

**Automatic retarget.**
- `OwnerProfilesTest.scala:145` "restart retains owner targets and seeds only genuinely new owners to preferred" asserts the opposite today.
- `ArchiveLifecycleTest.scala:177` is the start contract; the suite also runs on ClickHouse (`:336`).
- `OwnerIndexingJobsTest.scala:76` "a parked owner archives new snapshots ... despite an unexecutable retained target" rotates the annotation revision only. It stays valid if only space changes are retargeted, and changes if the annotation case is covered.
- `PassageWorkerTest.scala:222`, `OwnerTargetConcurrencyTest.scala:40`, `PostgresBehaviorTest.scala:322`, `RetryFailedJobsTest.scala:294`.
- Claim-order classification of the new jobs: `ClaimOrderRerunTest.scala`, the `ClaimOrderSeed` users, and `storage/clickhouse/ClickHouseJobsTest.scala:518` (reseed).

**Relaxed guard.**
- `SearchIndexTest.scala:455` is a contract on memory and PostgreSQL (`:910-911`).
- `OwnerProfilesTest.scala:184` covers incompatible published profiles; `:156` and `:220` must keep passing.
- `MemorySearch.scala:74-77`.
- `SemanticLegBudgetTest.scala` needs a new case for a same-dimension mix.
- `McpSearchGuidanceTest.scala`, `McpTextPresentationTest.scala`, `ApiVersionCompatibilityTest.scala`, `CodecFixtureTest.scala` if the wire gains a field (not read in detail).

**Ingest no longer refused.**
- `OwnerProfilesTest.scala:184` (its tail, `:213-217`).
- `ReindexCohortTest.scala:29` and `:36`.
- `UploadStoreTest.scala:786`.
- `storage/clickhouse/ClickHouseIngestTest.scala:231` ("a target this deployment does not execute").
- `storage/clickhouse/ClickHouseActivityTest.scala:229`.
- `OwnerProfileSwitchHttpTest.scala:216` (incompatible spaces fail closed) stays as it is unless the switch itself changes.

**Retirement of the old payload.** `RebuildRetirementTest.scala:6`, `ReindexCohortTest.scala:48` and `:146`, `SearchMaintenanceTest.scala` (not read in detail).

## 8. The ClickHouse store

**Built.**
- `IndexCheckpoints`, including `windowWork` with reuse (`storage/clickhouse/ChronicleLedger.scala:254-383`).
  - Reuse candidates are keyed by profile: kind `CkHash` is `(source, profile, content hash, job, run, window, part)` (`ChronicleKinds.scala:201-202`), read by `Checkpoints.candidates` (`ChronicleLedger.scala:214`).
  - The published-first rule and the rebuild exemption are deferred to slices A3 and A5 (`ChronicleLedger.scala:203-206`).
- `JobClaims` (`ChronicleClaims.scala:193-203`).
- Owner targets and the profile registry (`ChronicleKinds.scala:143-145`), checked at ingest (`ChronicleIngest.scala:90`).
- The start: `ArchiveLifecycleClickHouseTest`.

**Not built.**
- `publishProblems`, `publicationParent`, `retire`, the passage reads (`UnbuiltPorts.scala:13-17`).
- Rebuild, search, maintenance (`chronicle/server/src/test/scala/chronicle/storage/clickhouse/ClickHouseAdapter.scala:440-464`).
- The adapter's parts are `Content, Jobs, Find, Context` (`ClickHouseAdapter.scala:197`).

**Must either mechanism be implemented there now?**
- Compile: no for A and A2, which change behaviour behind existing members. B needs new abstract reads of a parent generation (passages, spans, context; only `Stored.members` exists, `ProblemsPublication.scala:50-54`); a `NotBuilt` stub in `UnbuiltPorts` is enough (inference).
- Contract suites: only cases whose parts ClickHouse has run there.
  - A cross-profile reuse case declared with `Content, Jobs` would run on ClickHouse and require the `CkHash` lookup over several profiles. `ContractStore.retarget` exists there (`ClickHouseAdapter.scala:437`).
  - A2's rule is defined by the published generation, so its cases need `StorePart.Publications` and are not ClickHouse cases.
  - A start-retarget case in `ArchiveLifecycleContract` runs on ClickHouse unless it needs `Publications`, as `:177` does.

## 9. Comparison

**A — reuse from earlier profiles with the same descriptor.**
- Touched: `IndexCheckpoints.reusableQuery`, `referenced`, the port documentation; `MemoryPublications.reuse`; ClickHouse `CkHash`, if the case runs there; a start retarget in `PostgresLifecycle` plus job queueing; a payload retirement for the replaced generation; the guard and a wire field.
- Reused: claims, fences, leases, holds, `Replay` with its validation against the source, staging, P3, switch, retirement, Activity.
- At risk:
  - a reuse miss silently calls the annotation model (pre-027 checkpoints, a discarded window) and changes passages — it needs a "reuse or fail" rule;
  - the bulk class on reseed (section 4);
  - pins of the old generation once the payload is retired;
  - `index-budget-exceeded` under a larger dimension.
- Untested today: any cross-profile reference; a start that writes targets and jobs; search over mixed spaces.
- Does not cover a changed annotation identity.
- Size: small to medium. The lookup change is a few statements; the start and the retirement are new but copy existing statements.

**A2 — the published lineage's decisions, whatever profile.**
- Touched: as A. The candidate rule is the existing first ordering term (`IndexCheckpoints.scala:146-148`) made a condition, with hashes computed for the session's earlier profiles.
- Covers a changed annotation identity.
- Additional risk: the generation is labelled P2 although its decisions come from another annotation identity. A miss mixes old and new decisions in one session.
- Size: medium — A plus the label question and more cases.

**B — vector-only copy.**
- Touched:
  - a second `ProblemRows` implementation next to `Replay`;
  - a claim-time decision in `Worker`;
  - embedding checkpoints keyed by piece batches instead of windows;
  - new reads of the parent's passages, spans and context spans through the port, on PostgreSQL, memory and ClickHouse stubs;
  - chunk id and `value` rewriting; cut carry-over;
  - plus everything A needs outside phase W: retarget, retirement, guard.
- Reused: `publishProblems` (staging, P3, switch), claims.
- At risk: lineage flattening, cut validity, `run_id` and lineage identification, equality with the original without the source validation.
- Not covered: a session whose head is ahead of its publication. It still needs the pipeline and then annotation calls or A's reuse. The next append re-annotates the cut window, because its P1 checkpoint is invisible under P2 (inference).
- Untested: everything; it needs a differential suite like `IncrementalPublicationDifferentialTest`.
- Size: large.
- Gain: no source passes, no annotation checkpoint dependency.

**Choice: A2.** The deciding facts:
- The input does not depend on the embedding configuration (section 1).
- `p.profile=?` already forces a clean root (section 2).
- Checkpoints persist (section 1).
- `Replay` re-validates every window against the source, which a copy would not (section 2).
- B needs new ids, rewritten JSON, a carried cut and new port reads, and still falls back to the pipeline (section 3).
- The costs that dominate at 5.8 M passages — HNSW inserts, new `ch_chunks` rows, retirement — are the same for all three (section 6).

A2's own cost is four source passes per session, about 64 GiB of permanent embedding checkpoints (inference), and large sessions serialised in one lane.

**Unknown that could reverse the choice:** how many published generations rest on checkpoints without a content hash (written before 027). For those, A and A2 call the annotation model and only B keeps the passages. This needs one count on production before committing.