# Chronicle: what a change of the embedding space does. Specification of unit U7 (2026-12-05)

Status: specification of one unit of the campaign "embedding models" (design
`docs/drafts/20261205-0030-embedding-models.md`, sections 2.3, 4.3, 4.4 and 4.5), written as unit C0. No production
code and no test code was written for it; no test suite and no service was run and no database of a service was
touched. Not reviewed.

Base: the line `task/embedding-models` at `3476da6a8` (local `main` of 2026-12-05 07:50 UTC with migration 036 and
the word lists). On 2026-12-05 09:45 UTC the line was at `5b186d074` and `main` at `34c9b2e8c`; nothing under
`chronicle/` differs between either and the base (`git diff --stat`). Three units are built and in review and are
not in that tree. The specification holds after they have landed, and cites them as they stood at that time.
(At 10:09 UTC the line was at `5886ff734` with U6 merged as cited, and `agent/em-e1` at `07709a97d` had merged the
line; the citations are of the commits of the table.)

| Cited as | Branch | Head | Unit |
|---|---|---|---|
| `U6:` | `agent/em-chronicle-identity` | `136ad8894` | the embedding identity comes from a manifest; migration 037 |
| `E1:` | `agent/em-e1` | `daf13061b` | a run embeds what it publishes; embedding parts go when a run has ended; migration 038 |
| `E2:` | `agent/em-e2` | `b18d610a3` | a piece that search no longer serves keeps its text and loses its vector; migration 039 |

The building unit follows this document. Each requirement `U7.R<n>` names the suite and the case that fails without
it (section 10). Section 1 lists the decisions and who made each. Section 11 lists what only the owner can decide.
Section 13 says where the design and the earlier feasibility reading are wrong.

Labels:
- **[C]** read in the code, with file and line. `X.scala:n` is `chronicle/server/src/main/scala/chronicle/X.scala`
  at the base; `U6:X.scala:n`, `E1:X.scala:n` and `E2:X.scala:n` are the same path on that unit's branch; a test file
  is under `chronicle/server/src/test/scala/chronicle/`; `migrations/`, `docs/`, `cli/`, `web/`, `models/` and
  `CONTRACT.md` are under `chronicle/`.
- **[M n]** measured on the team's Chronicle database on 2026-12-05 00:33 to 00:35 UTC, read-only: the file
  `out/n-*.tsv` with its statement under `docs/drafts/20261205-0030-embedding-models/production-readings/`.
- **[V]** read in the specification of E1 and E2, `docs/drafts/20261205-0100-chronicle-vector-retention-spec.md`.
- **[W]** read in the word-search specification, `docs/drafts/20261204-2000-chronicle-word-search-spec.md`.
- **[X** file**]** shown by the experiment of that name under
  `docs/drafts/20261205-0900-chronicle-embedding-space-change-spec/experiments/`: synthetic rows on a scratch
  PostgreSQL 18.7 with pgvector; `README.md` there says what the experiments do and do not show. A time from an
  experiment compares statements on one loaded host; it says nothing about the team's database.
- **[K]** stated by the coordinator of the campaign on 2026-12-05 about a unit in review, and not in a tree that this
  document read.
- **[I]** inferred; the facts it rests on are named. Every size and duration that is not marked [M] or [X] is
  computed, not measured.

## 0. Summary

- Today a start under another embedding space leaves every owner on the earlier profile. Their jobs are never
  claimed, their ingest is refused, and every reader who sees one of their sessions is refused semantic and hybrid
  search until each owner confirms "Rebuild archive index", which annotates the whole archive again (2.3).
- After U7 a start moves every owner whose profile differs from the deployment's only in the embedding space, ends
  their unfinished jobs and makes one job under the new profile for each session that had one (section 3).
- That job is the normal indexing job. For every window whose content the session's published generation covers, it
  takes the decision that the published generation was built from, and it calls the annotation model for none of
  them. It embeds every piece itself and publishes a whole new generation (sections 4 and 5).
- A stored decision is taken for a window only when a hash that binds it to the window's exact input, recomputed
  from stored rows, equals the stored one. The rule is the same for decisions with and without a content key. A
  window of published content whose decision does not match fails the job with the code
  `annotation-decision-unmatched`; nothing retries such a job into the annotation model (4.3, 4.6).
- **The rule cannot match decisions that a run accepted under a profile id of model identity v1**, which the team's
  database held until November 2026. Their input hash holds a profile id that no stored row names any more. The
  sessions that rest on them are part of the 3,627 (29 %) that rest on decisions without a content key; how large
  a part is not known and cannot be counted in SQL (4.9, section 11 O1).
- While a session that a reader can see is published under another space and has its job under way, that reader's
  semantic and hybrid searches are refused, with the count of sessions embedded and still to embed. A session whose
  job has failed, or that has none, refuses nobody: it is absent from semantic answers as a session that was never
  indexed is, and it is counted apart (section 6).
- The index of a new dimension is no longer created inside a start over a large table. A start refuses and names
  the operator's concurrent build (3.5).
- Returning to the earlier manifest costs nothing for sessions the change had not replaced, and a change again for
  those it had (section 7).
- U7 needs no migration and changes nothing in `chronicle/models`.

## 1. Decisions

**Decided by the owner** (inbox, 2026-12-05; campaign brief, section 1):

- The request: "When the saved manifest differs from the reported one, stored embeddings are not used and content
  is embedded again."
- **Q420**: "Build as proposed: hold until restart".
- **Q421**: "Refused until the reader's visible sessions are embedded again; the refusal and the dashboard show the
  progress".
- **Q427** (D8): "Keep the text, drop the vectors of pieces that search no longer serves".
- **Q426** (D9): embedding checkpoints are removed at publication.

**Decided in the design** (section 4.4, approved with Q420 and Q421). This document states them as requirements and
does not reopen them:

| | Decision | Where |
|---|---|---|
| 1 | A change of the embedding space never calls the annotation model. | U7.R5, U7.R13 |
| 2 | Owners are retargeted at the start that adopts, without a confirmation. | U7.R1, U7.R2 |
| 3 | The mechanism is the normal indexing job under the new profile, taking the decisions of the published generation. | U7.R9 to U7.R11 |
| 4 | Reuse or fail. | U7.R13 |
| 5 | Lexical search is complete throughout; semantic and hybrid search are refused for a reader until everything that reader can see is embedded again; never a partial semantic answer. | U7.R19 to U7.R22 |
| 6 | A replaced generation keeps its text and loses its vectors with its search rows. | U7.R17 |
| 7 | Decisions without a content key are matched by what the new job can derive. | U7.R10; its limit in 4.9 |

**Decided by the coordinator in the brief of this unit**: no reader may stay refused for ever because of a session
that will never be embedded again (U7.R20).

**Chosen in this specification.** Each can be changed without changing the others unless it says so.

| | Choice | Rejected | Why |
|---|---|---|---|
| C1 | An owner is retargeted when its target is a profile of the deployment's policy and descriptor on another embedding space (U7.R1). | Every owner whose target is of another space. | A profile of another descriptor is another annotation model, request policy or passage algorithm (`IndexProfiles.scala:20-27`). Taking its decisions under the new profile would publish them under a label that claims another annotation identity. Such an owner stays as it is today. |
| C2 | The retargeting is decided on stored rows, at every start (U7.R2). | Only at a start whose decision is `Adopted`. | A release with U6 and without U7 can adopt and leave the owners behind (`U6:EmbeddingIdentity.scala:72-75`). The first start with U7 then keeps its manifest and must still move them. |
| C3 | A session's job under the new profile takes the state of its job under the earlier one: unfinished stays unfinished, Complete is queued, Failed stays Failed with its code (U7.R5). | Queue a job for every session. | A job that had failed would run again without anyone asking, and for a session that was never published it would call the annotation model. Decision 1. |
| C4 | One matching rule for decisions with and without a content key: the window's position in the published lineage and the input hash recomputed for the run that holds the decision (U7.R10). | (a) The content key for decisions that have one, the input hash for the others. (b) A content key without the embedding space, written from now on. | (a) is two rules; a content key finds any decision of the content, and the published one must be chosen by position anyway. (b) serves no decision that exists today without a second lookup beside it. |
| C5 | The lookup of the published decision comes first for every job, whatever its profile, and before today's lookup by content key (U7.R11). | Only for jobs of another space than their publication's. | After a change the published generation holds its decisions as references to rows of the earlier profile. A later job of the same profile finds them only this way; today's lookup would call the annotation model for them (4.5). |
| C6 | A session whose job has failed, or that has none, refuses no reader (U7.R20). | Refuse while any visible session is not embedded. | The coordinator's decision above. What it gives up is stated in 6.3. |
| C7 | The refusal's two numbers travel in the failure's message; `chronicle/models` does not change (U7.R22). | Fields of their own in `Failure`. | Every wire shows the message today (6.5). A field is a change of the model that the dashboard's views unit makes with its own. |
| C8 | The start refuses to create the index of the configured dimensions over a search table above a bound (U7.R7). | Create it in the start as today. | 3.5: the statement reads every stored vector under a lock on the table, inside the start's transaction and its statement timeout. |
| C9 | The job's loop stays as it is: a window's decision, then its embedding (U7.R13). | A pass that takes every decision before anything is embedded. | A fifth pass over every session, to save embedding calls only for jobs that fail after their first window (4.6). |

## 2. What it rests on

### 2.1 Measured

- The database is 400.0 GiB **[M 01]**. Every published generation is of one profile and one embedding space:
  12,350 published generations, 2,325 of them a later version of a lineage **[M 05]**. Two owners, both targeting
  that profile **[M 06]**. `indexing.claimOrder` is `waiting` (the readings' `README.md`).
- `ch_search_chunks`: 5,937,951 rows (estimate), heap 4,199,129,088 bytes, out of line 33,074,462,720 bytes, indexes
  14,133,231,616 bytes, of which `ch_search_hnsw_d768` is 10,487,758,848 bytes **[M 02, M 03]**. `ch_chunks`:
  17,454,840 rows (estimate), 130.0 GiB **[M 02]**.
- 185,572 annotation decisions, 80,790 of them without a content key **[M 04]**.
- Of 12,352 published sessions, every one has a run; 12,349 have a decision of their own in a run of their published
  lineage; 3,627 rest on at least one decision without a content key, 3,358 on such decisions only; the runs of the
  published lineages hold 122,845 decisions **[M 07]**.
- Not measured: the states of the jobs, the number of jobs Failed at their source's head, the number of generations
  without a lineage, the number of windows of the published revisions, the settings of `indexing` other than the
  claim order, and the time of any statement.

### 2.2 Terms, each as stored rows

**[C]** unless marked.

- An *embedding space* is a row of `ch_embedding_spaces(id, descriptor)`; its id is a hash of the model, its
  revision, the dimensions, whether they are sent, the two prefixes and the distance (`IndexProfiles.scala:8-12`).
- A *profile* is a row of `ch_index_profiles(profile, embedding_space, policy, descriptor)`
  (`IndexProfiles.scala:65-70`). The descriptor is `["index-profile-descriptor-v2", [annotation model, its revision,
  the request policy's identity, the response bound], ProblemPassages.identity]` (`IndexProfiles.scala:20-26`).
  `ProblemPassages.identity` hashes the annotation prompt, the answer's schema and every constant that cuts a source
  into windows and builds the carried passage (`ProblemPassages.scala:465-471`). The profile id is a hash of the
  embedding space's id and the descriptor (`IndexProfiles.scala:30-31`).
- So two profiles of equal `policy` and equal `descriptor` differ in the embedding space and in nothing else. This
  document calls the pair (policy, descriptor) a profile's *annotation identity*.
- The *deployment's profile* is the one profile of the process's catalog (`IndexProfiles.scala:24-28`), built from
  the configuration under the decided manifest (`U6:Core.scala:142`; `U6:PostgresLifecycle.scala:136`). The
  *deployment's space* is its embedding space.
- An owner's *target* is its row of `ch_owner_targets(owner, profile, epoch)` (`migrations/007_owner_profiles.sql:11`).
  Every claim and every write of a claim reads that row `FOR SHARE` and is current only while the row's profile and
  epoch are the claim's (`IndexProfiles.scala:39-47`; `Database.scala:523-526`).
- A *job* is a row of `ch_jobs`, one for a source, a revision and a profile. A claim takes only the job of an owner's
  target profile at the head revision of a live source (`Database.scala:478-482`; `ClaimOrder.scala:52-57`).
- A source's *published generation* is `ch_sources.published`. A generation has the profile, the revision and the run
  that published it (`ch_generations.profile`, `.revision`, `.run_id`; `PassageStorage.scala:80`).
- A *lineage* is a root generation (version 0) and its incremental versions (`migrations/028_generation_lineage.sql`).
  A version continues its parent from the parent's *cut*: the state before the parent's last window, whose index is
  `ch_generation_lineage.last_window` (`Models.scala:455`; `PassageStorage.scala:106-110`). So a version holds the
  decisions of its parent's last window and of every window after it, and the parent's last window is decided again.
- A *decision* is a row of `ch_index_checkpoints` of stage `Annotation` (part 0) at the coordinates (job, run,
  window). A run holds at a coordinate either such a row of its own or a *reference*, a row of
  `ch_index_checkpoint_refs` that names another run's row and the output it held
  (`migrations/027_window_reuse.sql:4-8`; `IndexCheckpoints.scala:116-117`).
- A decision's *input* is the JSON array of the window's source and the passage carried into it
  (`Models.scala:571`). Its *input hash* is `IndexCheckpoints.key`'s hash of the constant `accepted-index-work-v2`,
  the run, the claim's profile, the revision's binding id, the snapshot's digest, `ProblemPassages.identity` and the
  input (`IndexCheckpoints.scala:84-86`). Its *content key* is the hash of `window-reuse-v1`, the claim's profile and
  the input (`IndexCheckpoints.scala:88-89`); rows written before migration 027 have none.
- A revision's binding id is `ch_revisions.binding_id`; its digest is `envelope->>'digest'` for a revision of an
  epoch and `snapshot->>'digest'` for one without (`RevisionContent.scala:33-44`; `Core.scala:363`).

Three terms of this document:

- A job's *earlier publication*: the published generation of the job's source, when its profile is not the job's and
  is a registered profile of the job's annotation identity. A job that has one is a job *of another space*.
- A job's revision *continues* the published revision when they are the same revision, or revisions of one epoch of
  which the published one holds no more messages. That is the condition under which a generation may be an
  incremental parent (`Database.scala:730`): within an epoch the messages of a revision are the first
  `message_count` rows of the epoch (`RevisionContent.scala:22-24`).
- For a reader, a source that the index shows it (`Database.scala:272-275`) and that is published is *embedded* when
  its published generation is of a profile of the deployment's space; *pending* when it is of another space and the
  job of its head under the deployment's profile is `Queued` or `Running`; *waiting* otherwise (U7.R19).

### 2.3 What today's code does after a start under another space

The brief of U6, point 5, clause by clause **[C]**:

| Clause | In the code |
|---|---|
| "targets stay" | A start gives a target only to users that have none (`PostgresLifecycle.scala:176`, `ON CONFLICT DO NOTHING`). Two statements change a target: the owner's profile switch and the owner's rebuild (`OwnerProfileSwitch.scala:59`; `ReindexCohort.scala:64`). |
| their jobs wait | A worker asks only for the catalog's profiles (`Models.scala:739`, `:756`), and a claim asks only owners whose target is one of them (`Database.scala:459`). |
| "ingest … refused" | `Database.scala:27-31`: an owner whose indexing is on and whose target the catalog does not hold is refused `unavailable`, "retained target profile is not executable by this deployment" (`IndexProfiles.scala:16`); called by the ingest (`Database.scala:290`) and the uploads (`PostgresUploads.scala:51`, `:180`). |
| "Activity reads and retries are refused" | `Activity.scala:232-236`; `Database.scala:1032-1034`; `Auth.scala:392`, `:513`, `:519`. |
| "semantic search is refused for readers who see such sources" | `IndexProfiles.scala:92-95`: refused while a source that the index shows the reader has an owner whose target, or a published generation whose profile, is not a registered profile of the configured space. Called by the search (`Search.scala:412-413`) and by the archive search with a text operand (`ArchiveIndex.scala:501-502`). |
| "'Switch without backfill' refuses another embedding space" | `OwnerProfileSwitch.scala:40-42`. |
| "'Rebuild archive index' is the way forward" | `ReindexCohort.scala:47-75`: the target moves to the catalog's profile and every head gets a job. A member of the cohort takes no earlier work (`IndexCheckpoints.scala:153-154`, `:159`), so the annotation model is called for every window. |

U6 changes none of this. After an adoption it counts the owners left on another space and logs "owners whose target
profile is of another embedding space keep their earlier profile until they rebuild their archive index"
(`U6:PostgresLifecycle.scala:198-204`; `U6:EmbeddingIdentity.scala:72-75`, `:93-94`).

### 2.4 What the units before it give and leave

- **U6.** A start reads the saved adoption, asks the service and decides (kept, adopted, unverified). Its first
  transaction sets itself to READ COMMITTED and takes the start lock (`U6:PostgresLifecycle.scala:141-142`), so
  each of its statements reads what was committed before that statement began. It creates the index of the
  configured dimensions, records an adoption, registers the profile and gives users without a target the
  deployment's (`:165-170`, `:198`). The ledger must still hold the adoption the decision was made on; otherwise
  the start fails `conflict` and leaves nothing (`U6:EmbeddingIdentity.scala:76-89`). A running process whose
  service reports another manifest holds: its lanes begin no claim (`U6:Models.scala:816`), and a query embedding
  fails `unavailable` with the text `Application.embeddingHeld` (`U6:Application.scala:130`, `:140`).
- **E1.** A decision's key keeps its content key; an embedding part's key has none, and the lookup refuses an
  embedding key that carries one (`E1:IndexCheckpoints.scala:101-106`, `:174`). So a run embeds every piece it
  publishes. A part is removed once its run has ended: the job has another run, or is `Complete`, or is `Failed`
  below its source's head (`E1:IndexCheckpoints.scala:196-197`). Decisions and references to decisions are never
  removed. It leaves to U7 the job that a change of target ends `Failed` at its source's head, whose parts are kept
  **[V 5.3]**.
- **E2.** `ch_chunks.embedding` may be NULL (migration 039). The unit that deletes a piece's search row also clears
  the piece's vector, 1,250 chunks a transaction (`E2:PassageStorage.scala:39`, `:410-419`, `:435-452`). The text
  stays. A requirement added after E2's review and not yet on its branch, E2.R18 **[K]**: such a unit erases a
  chunk's vector only where, on the statement's snapshot, the chunk's generation is not staged and no source's
  published generation holds the chunk, as its own or through a piece segment of its lineage; a chunk that fails
  this keeps its vector and its search row, the retirement stays queued and the pass logs a warning. 5.2 says why
  no retirement that this unit's switches queue depends on that guard.
- **Word lists** (migration 036, on `main`). A trigger on `ch_search_chunks` writes each new search row's word list
  into `ch_search_words`, and the list goes with its search row through a foreign key
  (`migrations/036_search_words.sql:49`, `:66-67`; `PostgresLifecycle.scala:69-78`). The lexical mode reads lists of
  every profile; the hybrid mode's text leg reads only lists of a profile of the configured space
  (`Search.scala:360`).

## 3. The start

### 3.1 Who is retargeted

**U7.R1.** A start retargets every owner whose target is a registered profile of the deployment's profile's `policy`
and `descriptor` and of another `embedding_space`. As a predicate over stored rows, with `n` the row of the
deployment's profile:

```sql
t.profile<>n.profile AND p.profile=t.profile AND p.policy=n.policy AND p.descriptor=n.descriptor
  AND p.embedding_space<>n.embedding_space          -- t: ch_owner_targets; p, n: ch_index_profiles
```

An owner whose target is a profile of another annotation identity, or a profile that is not registered, keeps its
target and stays as 2.3 describes.

*Why the descriptor decides.* 2.2: with equal policy and descriptor the two profiles ask the same annotation model
the same request for the same window, so a decision made under one is the decision the other would ask for (4.2).
With another descriptor it is not.

On the team's database both owners are retargeted **[M 06]**.

### 3.2 When, and what a failure leaves

**U7.R2.** The retargeting (U7.R3 to U7.R5) runs at every start, whatever the start's decision, in the start's first
transaction (`U6:PostgresLifecycle.scala:137-205`): after the adoption is recorded (`:168`), after the deployment's
profile is registered (`:170`) and after every user has a target (`:198`), and before the owners left on another
space are counted (`:200`). It writes nothing when U7.R1 selects no owner.

So the adoption, the profile, the moved targets, the ended jobs and the new jobs exist together or not at all. A
start that fails in that transaction, by a refusal (`migration-required`, U7.R7), by `conflict`
(`U6:EmbeddingIdentity.scala:86-89`) or by a failure of the database, leaves the ledger, the targets and the jobs as
they were, and the start made again decides anew. A start that fails after that transaction (the projection's
backfill, the last phase: `U6:PostgresLifecycle.scala:206-212`) leaves the retargeting done; the next start finds
no owner to move.

*Why every start and not only an adopting one:* choice C2. The command `migrate` is a start
(`Main.scala:23-26`, `:81`): it retargets too, beside a process that serves; that process's claims are then no
longer current (U7.R3), and it holds or refuses as 2.3 and 2.4 say until it is started again.

The statements in reference form are `retarget.sql`. On rows of the team's counts (12,352 sources, 59,249 jobs) the
two locking statements took 3 and 13 ms and the third 540 ms, and they wrote 22 MB of write-ahead log **[X**
`production-size.out`**]**. A second run finds nothing **[X** `retarget.out`**]**.

### 3.3 The targets and the locks

**U7.R3.** In this order:

1. The target rows of the owners of U7.R1 are locked `FOR UPDATE`, in the order of the owner ids.
2. The live sources of those owners (`NOT tombstone`) are locked `FOR UPDATE`, in the order of their ids.
3. Each of those targets gets the deployment's profile and its `epoch` plus one.

*Why.* A claim, every write of a claim (a lease's renewal among them), an ingest, a retry, a rebuild and a profile
switch read the owner's target row `FOR SHARE` or `FOR UPDATE` before they act (`IndexProfiles.scala:39-47`;
`Database.scala:27-28`, `:211`, `:523-526`, `:676-680`; `ReindexCohort.scala:20`;
`OwnerProfileSwitch.scala:53`). The start's transaction is READ COMMITTED (`U6:PostgresLifecycle.scala:141`): the
statement that follows the two locking statements reads what every unit that held one of those rows has
committed. Each of those units therefore takes effect before the retargeting or
finds the new target and epoch, and a claim taken under the earlier epoch can write nothing
afterwards (`Database.scala:526`, `:546-549`): this is the compare-and-swap that the profile switch states
(`OwnerProfileSwitch.scala:51-52`). A purge takes no target row; it marks the source's row first
(`Auth.scala:525`), so step 2 orders it. The order of steps 1 and 2 is the rebuild's (`ReindexCohort.scala:49`,
`:58`).

**[I]** No experiment shows the absence of a deadlock between a start's retargeting and the units of another
process on the same database. The argument is the order above: every writer of these owners' jobs takes the
target's row or the source's row first, so after steps 1 and 2 the statement of step 3 can wait only for a job's
row that the maintenance pass holds while it marks a staged generation abandoned (`PassageStorage.scala:192-193`),
and that unit takes no lock the start holds. The team's deployment runs one process.

### 3.4 What is in flight under the earlier profile

**U7.R4.** For the live sources of the retargeted owners, in the same statement as step 3:

- Every job of a profile other than the deployment's that is `Queued` or `Running` (held, deferred and leased ones
  included) becomes `Failed` with the error `embedding-space-superseded`, no failure stage, its fence one higher, no
  lease, **and another run** (`run_id=gen_random_uuid()`). Its annotation partials and chain markers are deleted, as
  `Jobs.supersede` deletes them (`Database.scala:198-199`).
- Every job of a profile other than the deployment's that is `Failed` at its source's head gets another run and is
  otherwise unchanged.
- A `Complete` job and a job `Failed` below its source's head are not written.

*Why another run.* By E1 the parts of a job `Failed` at its head are kept, because a retry keeps the run and reads
them (`Database.scala:217`). A job of a profile that is no longer its owner's target cannot be retried
(`Database.scala:216`) or claimed. With another run its earlier run has ended by E1's first clause, and E1's pass
removes the parts **[X** `retarget.out`, "the embedding parts after"**]**. This is what E1 left to U7 (2.4).

**U7.R5.** In the same statement, each live source of a retargeted owner whose head revision has a job under the
owner's earlier target gets a job of that revision under the deployment's profile, unless the source is published
under the deployment's profile at its head. The new job follows the state the earlier one had before the statement:

| The job under the earlier target was | The job under the deployment's profile | Its place in the claim order |
|---|---|---|
| `Queued` or `Running` | `Queued`, no attempt charged | the earlier job's `waiting_since` and `bulk` (now and fresh where they are NULL, as `Database.scala:240`) |
| `Complete` | `Queued`, no attempt charged | waiting from the transaction's time, `bulk` |
| `Failed` | `Failed`, with the earlier job's `error`, `failure_stage` and `attempts` | – |

A source whose head has no job under the earlier target gets none. Where a job of that source, revision and profile
exists already (from an earlier period under this profile), it is written instead of inserted: the state, attempts,
error and failure stage of the table, the fence one higher, another run, no lease, no transient count, its progress
cleared, as the rebuild writes such a row (`ReindexCohort.scala:69`).

*Why the three rows.* An unfinished job was going to run and would have called the models for whatever it had to;
it goes on under the new profile in the place it had, so a session that was new before the change is still fresh
work. A `Complete` job's revision is published and has to be embedded again: bulk work. A `Failed` job stays failed
so that the change retries nothing: a retry is the owner's ("Retry indexing job", "Retry failed"), both of which
act on a `Failed` job of the owner's target at its source's head (`Database.scala:213-217`;
`RetryFailedJobs.scala:14`). Without the carried row such a session would have no job that its owner could retry.

*Why "unless published under the deployment's profile at its head".* That session is embedded already: after a
return to an earlier manifest it is every session that the change had not replaced (7.2).

Each situation, before and after: **[X** `retarget.out`**]** (`fixture-retarget.sql` names them).

**U7.R6.** The start writes nothing else for the change. What follows is done by code that exists:

- *Staged generations.* A staged generation of an ended job belongs to a run that is no longer its job's, or to a job
  that is not `Queued` or `Running`: the maintenance pass marks it abandoned and deletes its rows
  (`PassageStorage.scala:190-193`; `PostgresMaintenance.scala:56-60`).
- *A rebuild's cohort.* A member whose job was ended reports `superseded`, because the owner's target and epoch are
  no longer the member's (`ReindexCohort.scala:82`). The session's new job is no member, so it takes the published
  decisions as every job of another space does, and its publication does not fulfil the rebuild's intent to retire
  the session's earlier generations: that intent names the earlier target epoch (`ReindexCohort.scala:93`). A
  rebuild that a change interrupts is asked for again.
- *A pending "Switch without backfill" or rebuild preview.* Its selection hash names the earlier target and epoch;
  applied after the start it is refused `conflict` (`OwnerProfileSwitch.scala:43-45`, `:56-57`;
  `ReindexCohort.scala:27`, `:61`).
- *The claim order.* The start fill writes only jobs whose `waiting_since` or `bulk` is NULL
  (`ClaimOrderSeed.scala:17-18`); U7.R5 sets both.

### 3.5 The index of the configured dimensions

Today, and after U6, a start runs in its first transaction
`CREATE INDEX IF NOT EXISTS ch_search_hnsw_d<d> ON ch_search_chunks USING hnsw (…) WHERE vector_dims(embedding)=<d>`
(`PostgresLifecycle.scala:145-146`; `U6:PostgresLifecycle.scala:165-166`). For a dimension that no row has, the
index is empty, and creating it still costs this:

- The statement reads every row to evaluate the predicate, and `vector_dims` reads the row's vector, which is stored
  out of line (`embedding` has storage `external`). Over 100,000 vectors of 768 components (391 MB out of line) the
  predicate alone took 277 ms, and the statement 156 ms, with every page in memory **[X**
  `index-of-a-new-dimension.out`**]**. The team's table holds 59 times as many rows and about 18.3 GB of vectors
  (5,937,951 × 3,080 bytes) **[I from M 02]**: of the order of ten seconds with every page in memory, and as long
  as reading 18 GB takes otherwise. Not measured on the team's database.
- It holds `ShareLock` on `ch_search_chunks` until the start's transaction ends **[X]**: no publication writes a
  search row and no retirement deletes one meanwhile, in any process.
- It is one statement of a transaction under the pool's statement timeout
  (`shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcTransactionEngine.scala:247-248`), which the upload
  harness gives as 30 s for production (`scripts/upload-bounds.py:56-57`, read by **[V 2.1]**; the deployment's own
  value was not read). A statement that exceeds it fails the start, every time.

The repository has a rule for an index too large for a start: migration 017's (`PostgresLifecycle.scala:60-68`,
`Database.scala:63-67`), migration 036's (`PostgresLifecycle.scala:69-100`) and E1's for its index over the
embedding parts (`E1:PostgresLifecycle.scala:84-94`; **[V** E1.R9**]**).

**U7.R7.** In place of the unconditional statement, and before the adoption is recorded, the start reads the
index's state (`valid`, `invalid` or `missing`, from `pg_index`, as `PostgresLifecycle.scala:64` reads the candidate
index's) and `bytes`, which is `pg_table_size('ch_search_chunks')`: the heap and the out-of-line values without the
indexes, 0 when the table does not exist. Then:

- `invalid`, at any size: the start is refused `migration-required`, "index ch_search_hnsw_d`<d>` is invalid (an
  interrupted concurrent build); before starting this release, in psql as the table's owner (the serving release
  may keep running): SET statement_timeout=0; SET lock_timeout=0; DROP INDEX CONCURRENTLY ch_search_hnsw_d`<d>`;
  `<build>`;".
- `missing`, and `bytes` above `Database.startupSearchIndexBytes`: the start is refused `migration-required`,
  "ch_search_chunks has `<bytes>` bytes, more than the `<bound>` a start builds index ch_search_hnsw_d`<d>` on;
  before starting this release, in psql as the table's owner (the serving release may keep running): SET
  statement_timeout=0; SET lock_timeout=0; `<build>`;".
- otherwise the start runs today's statement.

`<build>` is `CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_hnsw_d<d> ON ch_search_chunks USING hnsw
((l2_normalize(embedding)::halfvec(<d>)) halfvec_cosine_ops) WHERE vector_dims(embedding)=<d>`. Its definition and
the start's own statement's come from one constant (U7.R29), as `Database.candidateIndexBuild` does for migration
017 (`Database.scala:63`).

`Database.startupSearchIndexBytes` is a named constant of 1 GiB, the value of `Database.startupCandidateIndexBytes`
(`Database.scala:67`), passed to `PostgresLifecycle` as that one is so that a test can lower it. The refusal leaves
nothing (U7.R2): the adoption is not recorded.

The concurrent build took 479 ms over the same 100,000 rows and left a valid index of 16 kB; a later start
finds it in under a millisecond **[X]**. It holds `SHARE UPDATE EXCLUSIVE`, which admits every statement of the
serving release (PostgreSQL's documentation of `CREATE INDEX`; not shown by an experiment).

So a deployment that reads its identity from a manifest learns the dimension from the service, and the operator
builds the index while the process of the earlier identity still serves, held (2.4). A process that is restarted
first refuses and serves nothing until the build has finished. `docs/operations.md` says so (U7.R28).

U7 drops no index. The index of the earlier dimensions stays, 9.8 GiB on the team's database **[M 03]**, and serves
nothing once no row of that dimension is published under the deployment's space; `docs/operations.md` names the
command that drops it (U7.R28).

### 3.6 The start's line

**U7.R8.** A start that retargets logs one line, through `told` as U6's lines are
(`U6:PostgresLifecycle.scala:214`), after the whole start succeeded:

```
embedding space changed: profile=<the deployment's> space=<its space> earlierProfiles=<n> owners=<retargeted> jobsEnded=<n> jobsQueued=<n> failuresCarried=<n>
```

`jobsQueued` is the number of sessions that will be embedded again or indexed under the new space;
`earlierProfiles` is the number of distinct earlier targets. The identities themselves are in U6's line of the
adoption, which names the replaced and the adopted manifest (`U6:EmbeddingIdentity.scala:63-70`). U6's second line
keeps its text; after the retargeting it counts the owners that U7.R1 does not move and whose target is of
another space or not registered (`U6:EmbeddingIdentity.scala:93-94`).

## 4. The job that embeds again

### 4.1 Which job, when, in which order, with which attempts

**[C]** unless marked.

- The job is the row of U7.R5, or the job of a later head: a revision switch during the change ends a queued job of
  the older revision and queues the new head's under the owner's target, which is the deployment's profile now, with
  the `waiting_since` and `bulk` of the job it replaces (`Database.scala:227-243`, `:257-260`). A claim takes only
  the job of a source's head (`Database.scala:478-479`). No job is made for a revision below the head, so a session
  whose head is ahead of its publication is embedded again by the job of its head.
- It has no parent (U7.R16), so it indexes every window of its revision. A job that indexes more than
  `LargeJobs.windows` (100) windows is deferred to lane 0 and runs there one at a time (`Models.scala:540-548`;
  `Core.scala:376-377`; `JobClaims.scala:3-11`). So every session of more than 100 windows is embedded again in one
  lane, whatever its last append was.
- Under the claim order `waiting`, which the team's deployment uses, lane 0 takes sized jobs first, the next
  `indexing.bulkLanes` lanes take bulk work before fresh work, and the other lanes fresh work before bulk; within a
  class the order is `waiting_since`, then the session's id (`ClaimOrder.scala:36-57`). The jobs that U7.R5 makes
  for published sessions are bulk and wait from one instant, so they are taken in the order of their sessions' ids.
  A session that is new has no predecessor: its job is fresh (`Database.scala:237`) and a fresh lane takes it before
  any bulk job.
- Under the claim order `source-id`, the default (`Core.scala:379`), there is no class: a claim takes the owner's
  claimable head jobs in the order of the sources' ids (`Database.scala:478-482`). A new session then waits its
  turn among the sessions that are embedded again. U7 changes nothing in either order.
- A job starts with no attempt charged and has `Jobs.attemptLimit` (5) of them (`Database.scala:182`, `:207`);
  transient failures of the database and, with `indexing.providerBackoff`, classified failures of a model's
  provider hold it without a charge as they hold any job (`FailureRecord.scala:45-75`).

The operator's reseed of the claim order files every unfinished job anew; 4.10 says how it files a job that embeds
again.

### 4.2 What a decision is made for

**[C]**

- A source is cut into windows by `ProblemPassages.Source.next` (`ProblemPassages.scala:122-161`): from a cursor,
  fragments of at most 2,048 bytes of the messages' texts in order, until the window holds 64 fragments, or the next
  fragment would exceed a byte bound of the request, or the messages end. The bounds are constants
  (`ProblemPassages.scala:19-23`). Nothing of the configuration is read.
- The window's source is the JSON of its fragments: each with its index in the window, the message's id and
  position, its role, its text, its scalar count and its line starts (`ProblemPassages.scala:64-69`).
- The passage carried into a window is the open problem's first summary, current summary and tags, its size and a
  bounded tail of its source (`ProblemPassages.scala:170-177`, `:457-463`, `:513-514`). It follows from the
  decisions of the windows before and from their sources. It holds no id of a run. The state stored in a lineage's
  cut restores the same carry (`ProblemPassages.scala:236-273`).
- The request to the annotation model is built from the annotation model's name and request policy, the prompt, the
  answer's schema for the window, the window's source and the carried passage, and from nothing else
  (`ProblemPassageHttp.scala:8-19`).

So under one annotation identity the request for a window is a function of the window's input (2.2), and the input
does not depend on the embedding configuration. **[I]** A decision is made for its input, and "content that a
decision was not made for" is an input that differs from the one its request held, in one byte or more.

The ids of the passages and pieces that a publication derives come from the run (`ProblemPassages.scala:182`,
`:511`): a new job's rows never have the ids of the earlier generation's.

### 4.3 The matching rule

**U7.R9. The chain of a published generation.** For a source `s` with the published generation `G`:

- The chain is `G` when `G.lineage_version` is NULL, and otherwise the generations of `G.lineage` with
  `lineage_version <= G.lineage_version`.
- For a generation `g` of the chain: `version(g)` is `coalesce(g.lineage_version, 0)`; `run(g)` is `g.run_id`;
  `job(g)` is the row of `ch_jobs` for `g.session_id`, `g.revision` and `g.profile`; `binding(g)` and `digest(g)`
  are those of the revision `g.revision` (2.2); `first(g)` is 0 when `g` has no row of `ch_generation_lineage` or
  that row's `parent` is NULL, and otherwise the `last_window` of the parent's row.
- The chain is *whole* when its versions are 0 to `version(G)` without a gap; every `g` is of `G`'s source and
  profile and has a run, a job, a binding and a digest; for every version above 0 the `parent` is the generation
  one version below and `first(g)` is not NULL; and `first` does not decrease with the version.
- The version that *governs* a window `w` is the generation of the greatest version among those with
  `first(g) <= w`.

`published-chain.sql` is the read in reference form: 4 ms for a lineage of 22 versions on rows of the team's counts
**[X** `decisions.out`**]**.

*Why the governing version.* A version's publication replays, for each of its windows, the decision at that
window's coordinates in its own run (`Models.scala:417-427`, `:411`): its windows are those from its parent's last
window on (`Models.scala:415-417`, `:455`). The windows before are its parent's lineage's. So the decision that the
published generation was built from, for window `w`, is at the coordinates of the governing version's run. A run
can hold decisions at windows it never published: an attempt that began without a parent leaves them, and they are
not the published ones **[X** `decisions.out`: the run of version 1 holds a decision of window 1; the root's is
taken**]**.

**U7.R10. The rule.** Let a job have the input `x` for its window `w`, and let its source's published generation
have a whole chain with `g` the version that governs `w`. Let

```
E(g, x) = IndexCheckpoints.hash(["accepted-index-work-v2", run(g), g.profile, binding(g), digest(g),
                                 ProblemPassages.identity, x])
```

that is, `IndexCheckpoints.key` (`IndexCheckpoints.scala:84-86`) evaluated with the run, the profile, the binding
and the digest of `g` in the place of the claim's. The published decision *matches* when one of two holds:

- **(a)** `ch_index_checkpoints` has the row `k` at `(job(g).id, run(g), 'Annotation', w, 0)`, and
  `k.input_hash = E(g, x)`. The decision is `k.value`.
- **(b)** there is no such row, `ch_index_checkpoint_refs` has the row `r` at those coordinates,
  `r.input_hash = E(g, x)`, the row `k` that `r` names exists, and `k.output_hash = r.output_hash`. The decision is
  `k.value`.

In both cases `k.value` must hash to `k.output_hash`; a row that does not is an `internal` fault, as it is today
(`IndexCheckpoints.scala:93-97`). In every other case, and whenever the chain is not whole, nothing matches. The
rule reads no content key: it is the same for a decision with one and for one without.

*Why it cannot take a decision for content it was not made for.*

1. The hash is SHA-256 over the canonical text of a JSON array of seven members in fixed places
   (`IndexCheckpoints.scala:83-86`; `Core.scala:28`;
   `shared/service-auth/src/main/scala/ponygirls/auth/Account.scala:61`). Two arrays with the same hash are the
   same array, short of a collision. So `E(g, x)` equal to a stored input hash means that the stored hash was
   computed for the run `run(g)`, the profile `g.profile`, that binding, that digest, that algorithm identity
   **and the input `x`**.
2. A row `k` at a run's own coordinates was written by that run with the input hash of the input it had asked the
   annotation model about, or had completed from kept answers of the same window
   (`Models.scala:242-249`, `:571-573`; `IndexCheckpoints.scala:116-121`). By 1 that input is `x`. Case (a).
3. A reference `r` was written by its run with the input hash of the input it had at those coordinates
   (`IndexCheckpoints.scala:158-161`), so by 1 that input is `x`. It names a row that was, when it was written,
   accepted for the same input: today's lookup records a reference only to a row whose content key equals the
   key of the run's input (`IndexCheckpoints.scala:141-145`), and a content key is a hash over the input
   (`:88-89`); this unit's lookup records one only to a row that this rule matched (U7.R11). A row is never updated
   (`IndexCheckpoints.scala:119-121`), and `r.output_hash` pins the output that was taken. Case (b).
4. `g.profile` has the job's annotation identity: U7.R11 applies the rule only then. So the decision is what the
   job's own annotation model would be asked for the same request (4.2).

Each clause, and what would pass without it:

| Clause | Without it |
|---|---|
| the hash holds the input | a decision of the same position for other text (a session replaced from its start) |
| the hash holds the carried passage | a decision made while another problem was open: its `continuePrevious` and its summary continue the wrong passage |
| the hash holds the run, and the row is read at that run's coordinates | a decision that another run of the session accepted for the same input and that the publication did not use |
| the governing version | a decision that a later version's run holds at a window it did not publish |
| the chain is of the job's source | a decision of another session with the same text |
| the chain is whole | a guess at which run governs a window |
| `k.output_hash = r.output_hash` | another output than the reference's run took |
| the annotation identity | a decision of another model, request or passage algorithm under this profile's label |

*What the position is for.* The proof rests on the hash. The window's position and the governing version select
which stored row is compared: one primary-key probe a window, and the published decision where several runs hold a
decision for one input.

*Why the published decision is there to match.* **[I]** For a job at the published revision, by induction over the
windows: the first window is cut from the source's start with nothing carried; a window is cut from where the
window before ended (`ProblemPassages.scala:157`, `:194`), from the same messages, with the passage that the same
decisions over the same windows carry. A version governs only windows that were not its revision's last, and those
ended because they were full, not because the messages ended, so a later revision of the epoch cuts them equally.
The published version governs its last window at the published revision itself. What breaks the induction is a
stored row that is missing or was written under another identity (4.9).

`decisions-walk.sql` is the rule in reference form over stand-in hashes: the windows of a lineage of three versions,
a window whose input differs, a generation without a lineage and without content keys, and a missing row
**[X** `decisions.out`**]**. It shows which rows the rule selects. That the server recomputes `E` correctly for a
real window is the building unit's test (U7.R10's cases in section 10).

### 4.4 What the publication's validation covers

**[C]** The publication decodes each window's decision and validates it (`Models.scala:423-424`;
`ProblemPassages.scala:385-387`, `:282-314`, `:189-195`; `ProblemsPublication.scala:136-187`). It checks:

- the decision's shape against the window: at least one part and no more parts than scalars; every boundary a point
  of this window; the parts in order, none empty, from the window's first scalar to its end; a Context part without
  metadata; a continuation only of a problem that is open; a summary of 1 to 1,000 scalars and at most 16 distinct
  tags of 1 to 64;
- what follows from applying it: every piece's text is the bytes of the source at its span; the pieces and Context
  spans cover each window's fragments once, from where the window before ended; the ordinals, counts, extents and
  spans of the passages agree.

It would let through every decision whose boundaries are points of the window: the decision of any other window
with as many fragments whose boundaries fall on fragment starts, or at offsets that exist in this window's
fragments. It does not show where the model cut this content, which ranges it called Context (they are not
embedded and not searched), which parts it joined into one passage, or that a summary and its tags describe this
text. The validation proves that published text is the source's text. It proves nothing about whether a decision
belongs to the content, and the matching rule does not rest on it.

### 4.5 What blocks the taking today, and what changes

**[C]** Three places, as the feasibility reading says:

1. The content key holds the claim's profile (`IndexCheckpoints.scala:88-89`; `E1:IndexCheckpoints.scala:101-102`).
2. The lookup takes only rows of jobs of the claim's profile, `j.profile=?` (`IndexCheckpoints.scala:141-150`, the
   filter at `:145`; `E1:` `:159`).
3. The read of a reference requires the named row's content key to be the claim's
   (`IndexCheckpoints.scala:102-109`, the check at `:107`; `E1:` `:121`). It fails `internal`, which ends the
   worker and with it the server (`Models.scala:621`, `:902`).

The content key and today's lookup keep their form. A second lookup is added (U7.R11) and the third check is
narrowed (U7.R12).

**U7.R11. Phase W's read of a decision.** `IndexCheckpoints` gains one operation, the read of a window's decision,
which is given the window's index and input beside the claim's key. `windowWork` stays the read of an embedding
part. For a decision, in one unit of work under the claim's authority, as `windowWork` is
(`Database.scala:644-649`), in this order:

1. The run's accepted work at the window's coordinates, its own row or its reference
   (`IndexCheckpoints.scala:110-115`): `Accepted`, as today.
2. Unless the run is a member of a rebuild's cohort (`IndexCheckpoints.scala:153-154`): when the source's published
   generation is of a registered profile of the claim's profile's policy and descriptor, whether it is the claim's
   profile or another, the published decision by U7.R10. A match is recorded as the run's reference at the window's
   coordinates and answered `Reused`.
3. Today's lookup by the claim's content key among the jobs of the claim's profile (`IndexCheckpoints.scala:158-163`):
   `Reused`, as today.
4. Nothing: the caller decides (U7.R13).

The reference of step 2 is the row that today's lookup writes (`IndexCheckpoints.scala:160-161`): the claim's
coordinates, the claim's own input hash, and the coordinates and the output hash of the row `k` of U7.R10. In case
(b) it names `k`, never the reference `r`. The chain is read in the unit of work of the lookup.

*Why step 2 comes first, and for a job of the published generation's own profile too.* Choice C5. After a change a
published generation holds its decisions as references to rows of jobs of the earlier profile, which step 3 cannot
find: its candidates are rows of jobs of the claim's profile. Without step 2 a later job of the same profile would
call the annotation model for them: for the last window of a revision that changed nothing in it, and for every
window of a publication that has no parent (`indexing.incrementalPublication` off, another metadata horizon, a
generation without a cut: `Database.scala:726-737`). And where two runs hold a decision for one input, step 2
takes the one the publication used. For a job whose published decision has a content key of the claim's profile,
step 2 and step 3 name the same row unless a later version's run holds another decision for the same input at a
window it did not publish; then step 2 names the published one.

**U7.R12. The read of a reference.** `IndexCheckpoints.referenced` keeps its checks that the reference's input hash
is the key's and that the named row holds the output the reference recorded. Its third check, that the named row's
content key is the key's, applies when the named row has a content key and its job has the claim's profile. For a
named row without a content key, or of a job of another profile, it is not made.

*Why that is enough.* The reference's input hash is the claim's own (`IndexCheckpoints.scala:84-86`, `:160-161`):
it holds the claim's run and the input. A reference whose input hash is the key's was therefore recorded by this
run for this input, and what it names was matched for this input when it was recorded (4.3, point 3). The named
row cannot change afterwards.

### 4.6 Reuse or fail

**U7.R13.** At the beginning of phase W of each attempt, a job that is no member of a rebuild's cohort reads
whether it has an earlier publication (2.2), and with it the published revision and that revision's message count.
A job without one, and a member of a cohort, go on as today, with the read of U7.R11. The rest of this requirement
is of a job that has one: a job of another space.

For a job of another space a window is *expected* when the job's revision continues the published revision (2.2)
and every fragment of the window is of a message of the published revision: for a job at the published revision,
every window; for a later revision of the epoch, every window whose fragments all have a `messagePosition` below
the published revision's `message_count`.

- For an expected window the job takes its own accepted work or the published decision (steps 1 and 2 of U7.R11)
  and nothing else. When neither exists the window fails: the code `annotation-decision-unmatched`, the stage
  `Annotation`, no annotation attempt reserved, no request sent. One line says which row was compared:
  `window decision unmatched jobId=… fence=… windowOrdinal=… totalWindows=… publishedGeneration=…
  governingVersion=… stored=own|reference|none contentKey=true|false`.
- The code is terminal: `FailureRecord.terminal` holds for it (`FailureRecord.scala:16-18`), so the job is `Failed`
  at once, whatever its attempts (`Database.scala:904-912`). It is not one of the codes that end the worker
  (`Models.scala:902`), no storage failure and no provider failure (`ProviderBackoff.scala:45-52`).
- For a window that is not expected the job goes on as any job does: steps 1 to 3, then the annotation model.

*Why "expected" is defined by the messages.* An expected window holds only content that the published generation
covers, and by 4.3 its published decision matches unless a stored row is missing or foreign. A window with a
fragment of a later message holds content that no decision was made for. Calling the annotation model for it is
the pending work of an appended revision, which the job under the earlier profile was going to do; decision 1 is
about what the change causes. A job of a revision that does not continue the published one (another epoch: the
session was replaced) has no expected window, as without the change it would have no parent
(`Database.scala:730`).

*What the owner sees.* The session's job is `Failed` with the error `annotation-decision-unmatched` and the failure
stage `Annotation`, in Activity and in the status read (`models/chronicle.baboon:94`). The session stays published
as it was: the lexical mode serves its published revision, and the semantic and hybrid modes do not (6.3).

*What the owner can do, with what exists.*

- "Retry indexing job" and "Retry failed" queue the job again with its run (`Database.scala:217`;
  `RetryFailedJobs.scala:14`). It takes the windows it had taken, fails at the same window with the same code, and
  calls no annotation model: the rule is of the window, not of the attempt.
- A new revision of the session does not help: the job of the new head has the same earlier publication and the
  same expected windows. **Until its owner decides, a session that failed this way is not indexed further: its
  appended content reaches no search.**
- "Rebuild archive index" lets the annotation model decide again: for the owner's whole archive
  (`ReindexCohort.scala:67-72`), since a member of a cohort takes no earlier work. A narrower operation is O2 of
  section 11.

*What it costs to fail late.* The loop takes a window's decision and embeds the window's pieces before the next
window (`Models.scala:570-577`). A job that fails at window `n` has embedded the windows before it, and its parts
stay while it is `Failed` at its head, as E1 keeps them for any such job. A job whose first unmatched window is
window 0 has embedded nothing; that is every job of the sessions of 4.9. Choice C9.

### 4.7 What the job reads of the earlier publication, and E1's condition

**U7.R14.** The rule of U7.R10 and the reference of U7.R11 are of stage `Annotation` only. A job of another space
embeds every piece it publishes: no embedding part is taken from another run, as E1 has it
(`E1:IndexCheckpoints.scala:103-106`, `:174`), and no vector of the earlier generation is read (U7.R16).

So of the earlier publication a job reads: the rows of the chain (U7.R9: generations, their lineage rows, their
jobs and their revisions' bindings and digests), the published revision's message count (U7.R13), and the decisions
and references at the chain's coordinates (U7.R10). It reads nothing else of it: no embedding part, no chunk, no
vector, no cut, and no decision of a run outside the chain.

E1's removal condition (`E1:IndexCheckpoints.scala:196-197`, `:210-220`), clause by clause:

| E1 rests on | With U7 |
|---|---|
| a part is removable when its job has another run | U7.R4 gives a job another run in two cases and U7.R5 in one (a row written again). Each is a fresh random id, so "no statement writes an earlier run into a job" holds. |
| or its job is `Complete` ("a Complete job leaves that state only with a new run") | U7.R5 writes a `Complete` job of the deployment's profile again only with another run. |
| or its job is `Failed` below its source's head ("nothing changes a Failed job below it") | U7.R4 writes `Failed` jobs at the head only. |
| and no reference of a run that has not ended names it | U7 records no reference to an embedding part. |
| once true, never false again | Follows from the three rows above. |
| references to decisions stay | The chain reads them: a decision of a published lineage's run is never removed. |

The parts of the jobs that U7.R4 ends, and of those `Failed` at their head, become removable by the first clause
**[X** `retarget.out`**]**. A job of another space that completes loses its parts by E1's removal after its switch,
as every job does.

### 4.8 Each situation

| The session | The start (U7.R4, U7.R5) | Its job under the deployment's profile |
|---|---|---|
| published at its head | a job queued, bulk | every window expected; every decision taken; publishes a root (5.1) |
| head ahead of its publication, its head's job unfinished | the job ended; a job queued in its place in the order | of a revision that continues the published one: the windows of published content expected, the others decided by the annotation model as pending work; of another epoch: no window expected |
| head ahead, its head's job `Failed` | the failure carried | none runs until its owner retries; then as the row above |
| never published, its job unfinished | the job ended; a job queued in its place | an ordinary job: it has no earlier publication |
| never published, its job `Failed` | the failure carried | none runs until its owner retries |
| published under a still earlier space of the same annotation identity | as "published at its head" | its earlier publication is that generation; the chain is that lineage's |
| published under another annotation identity, by an owner who switched "without backfill" and is retargeted | no job: its head has none under the earlier target | none; a later revision's job is ordinary and decides every window with the annotation model, as it would have without the change |
| of an owner of another annotation identity | nothing (U7.R1) | none |
| of an owner whose indexing is off, or who is disabled | as for any owner | no claim asks such an owner (`Database.scala:458-463`); the job waits |
| being purged | the purge takes effect before the start's statement or after it (U7.R3); a tombstone is not written | a claim under way ends stale (`Database.scala:529-530`) and the purge deletes the jobs (`Auth.scala:526`) |
| a member of a rebuild that had not reached it | the member's job ended; a job queued in its place, no member | takes the published decisions; the rebuild reports the member superseded (U7.R6) |

**[X** `retarget.out`**]** shows the first two columns for each row but the two of owners that no claim asks.

### 4.9 What the rule cannot match

**[C]** Until November 2026 a profile's id also held the transport of its models ("model identity v1"). Jobs of
such a profile were moved to the profile id of today in two steps:

- From 2026-11-05 (`3a13e3468`) a command of the server relocated an approved v1 profile: it rewrote the profile id
  in seven columns, `ch_jobs.profile` and `ch_generations.profile` among them, and wrote for each job's run a row
  of `ch_checkpoint_namespaces` with the v1 profile id, because **the input hashes of the run's decisions were not
  rewritten: they hold the v1 profile id** (`ModelIdentityMigration.scala:29-33`, `:65-67` and
  `IndexCheckpoints.scala:12-15` at that commit).
- The retirement of model identity v1 (`docs/drafts/20261118-1100-legacy-data-retirement.md`, 2.2) re-keyed every
  remaining v1 profile of the current policy the same way (its step 4) and deleted every namespace row and the v1
  registry rows (its step 6; `c4f319c4d`). A start refuses while those tables hold a row
  (`PostgresLifecycle.scala:43-49`, `:126`), so a database that runs today's release has been through it.

That document reports a read-only check of the team's database of 2026-11-18: one relocation row, 3,014 namespace
rows, and 53 sources still published on profiles of the v1 space, 41 of them in the current format (its section 1,
row C-I, and its "Review decisions").

So for a decision that a run accepted while its job had a v1 profile id, `E(g, x)` computed with the job's profile
of today does not equal the stored hash, and no stored row names the profile id that would. Such a decision has no
content key: no v1 profile was executable once migration 027 (2026-11-21) wrote content keys **[I]**. U7.R10 does
not match it, and a session whose published generation was built from one fails `annotation-decision-unmatched` at
the first window that such a version governs: for a root of that time, at window 0.

- The affected sessions are among the 3,627 that rest on a decision without a content key, 29 % of the published
  sessions **[M 07]**. A decision without a content key that a run accepted under a profile id of today, before
  migration 027, matches.
- **How many are affected is not known.** No stored row dates a job, a run or a decision or says which profile id a
  hash holds, and a hash cannot be tested without the window's input, which is the session's text. The count needs
  the server's code over the archive (O1).
- This is where decision 7 does not fit the code. Its proposal, "the input hash recomputed for the earlier run,
  which holds no key that the new job cannot derive", holds for every run whose job still has the profile id its
  hashes were made with. It does not hold for runs of jobs that were relocated from model identity v1.

The rule stays exact with more than one candidate for the profile id in `E`: a hash that equals the stored one
proves the input whatever the candidate was (4.3, point 1). So if the v1 profile ids are known from outside the
database, the rule can try them. Whether they are known, and what to do otherwise, is the owner's (O1).

### 4.10 The class of a job at a reseed

**U7.R15.** The class that the reseed of the claim order gives a job (`ClaimOrderSeed.bulkSql`,
`ClaimOrderSeed.scala:11-13`: bulk when the job is a member of its owner's current rebuild, or was retried) gains a
third case: the job's source has an earlier publication (2.2). Without it a reseed during a change files every job
that embeds again as fresh work, and new sessions lose their precedence. A job that U7.R5 queued as fresh work for
a published session becomes bulk at a reseed; `docs/operations.md` says so.

## 5. The publication and what it replaces

### 5.1 The new generation is whole

**U7.R16.** A generation is an incremental parent only of a job of its own profile: `p.profile=?` in
`publicationParent` stays (`Database.scala:726-737`, the clause at `:729`). So a job of another space has no
parent, and **[C]**:

- it counts and indexes its windows from the source's start (`Models.scala:527-537`, `:579-580`);
- it stages a root: a generation that is its own lineage, whose segments hold only its own rows
  (`PassageStorage.scala:78-85`);
- it writes every piece under its own run's ids with a vector that this run embedded, validated to the configured
  dimensions (`Models.scala:383-388`, `:502-519`; `IndexCheckpoints.scala:183-184`);
- it reads no piece of the earlier generation: the only read of a parent's pieces and their vectors is for a
  publication with a cut (`Models.scala:487-501`; `E2:PassageStorage.scala:346-352`).

So no generation holds vectors of two spaces, and no search row of a generation has another profile than its
generation's (`E2:PassageStorage.scala:367-368`).

### 5.2 The switch, the retirement, and a reader of an earlier view

**U7.R17.** U7 adds no statement to the switch or to the retirement. For a job of another space they are the
root's **[C]**:

1. Staged: the passages, the chunks with their vectors, then the search rows (`Database.scala:702-717`). Each new
   search row gets its word list by migration 036's trigger. A search reaches a piece only through its source's
   published generation (`GenerationRows.scala:38-50`; `Search.scala:331`), so no read serves a staged row.
2. The switch, one transaction (`Database.scala:857-890`): the replaced generation is queued for the retirement of
   its search rows (`:877-879`), and with it its lineage (`PassageStorage.scala:126`); `ch_sources.published` moves
   to the new generation (`:882`); the job is `Complete` (`:884`). From its commit every search of the session reads
   the new generation, and the reader's refusal no longer counts the session as pending (U7.R19).
3. The retirement, after the switch, in units of 1,250 chunks (`Database.scala:895-899`; `Models.scala:591-594`;
   `E2:PassageStorage.scala:382-392`, `:435-452`): for every generation of the replaced lineage the search rows are
   deleted and the chunks' vectors set to NULL; the word lists go with their search rows (2.4); the lineage's tag
   rows are deleted. What an attempt leaves, the maintenance pass completes.

What a replaced generation keeps: its row, its passages and spans, and its chunks with their text
(`ch_chunks.value`, `.document`). What it loses: its search rows, their word lists, its vectors.

*A reader of an earlier view* (a revision and generation that a hit or a link named) reads the generation's
passages, spans and chunks by the generation's id. Before the switch, between the switch and the retirement, and
after it, those reads answer the same: E2 changes no row they read **[V 4]**. A search never answers from a
replaced generation, before or after its retirement (point 1).

*The retirements that a change queues are right without E2.R18's guard.* **[I from C]** The switch queues the
generation that the source published until this transaction, and that generation's lineage. After the switch:

- the source publishes a root, which holds only its own rows (U7.R16), so it holds no chunk of the replaced lineage
  through a segment;
- no other source publishes a generation of the replaced lineage, or holds one of its chunks: every generation of
  a lineage is staged for the session of the job that continues it, whose parent is that session's published
  generation (`PassageStorage.scala:80`, `:91`; `Database.scala:727-734`), and a generation is published by the
  switch of a job of its own session only (`Database.scala:882`).

So when a unit of the retirement runs, no published generation holds a chunk it selects, and E2.R18 finds nothing
to pass over. The cases that would show a retirement queued wrongly are those of U7.R16 and U7.R17 in section 10:
after a change's switch and its retirement have run to their end, every chunk that the published generation holds
has its vector and its search row, both retirement queues are empty, and the pass has logged no warning of
E2.R18. A build in which a job of another space continued the earlier generation would fail the first of them:
the switch would be an incremental one, the earlier lineage would stay served, and its pieces would keep vectors
of the earlier space.

### 5.3 A later revision

**U7.R18.** Nothing is added for it; the existing rules give this **[C]**. After the switch the session is
published under the deployment's profile as a root with a cut. The job of an appended revision has that generation
as its parent (`Database.scala:726-737`) and indexes from the parent's last window (`Models.scala:579-580`):

- that window is decided again. Its published decision matches when the append left its input as it was (U7.R11,
  step 2, through the reference that the change recorded or the row of its own that the job of the change wrote);
  otherwise the annotation model decides, as for any append;
- the windows after it are new;
- the publication is version 1 of the new lineage and replaces only ranges of the root's rows
  (`PassageStorage.scala:136-173`).

## 6. Search during the change, for each reader

### 6.1 Today's refusal and its cost

**[C]** A semantic or hybrid search, scoped or not, and an archive search with a text operand in such a mode, call
`IndexProfiles.semantic` before they rank (`Search.scala:412-413`; `ArchiveIndex.scala:501-502`). It refuses
`unauthorized` a reader that is not an enabled user; it verifies the reader's own target when the reader's indexing
is on (`IndexProfiles.scala:83-89`); it requires the configured space to be registered (`:90-91`); and it refuses
`unavailable`, "visible publications or owner targets have an unknown or incompatible embedding profile", when
one source that the index shows the reader has an owner whose target, or a published generation whose profile, is
not a registered profile of the configured space (`:92-95`). The refusal is of the reader's whole view, also for a
search under a scope (`Search.scala:81-83`).

The third check is one statement with `LIMIT 1`. While nothing is incompatible it reads every source the reader
sees; once something is, it stops at the first. On rows of the team's counts (12,352 sources, one reader who sees
all) it took a median of 71 ms over seven runs (67 to 195 ms) in the first state and 3 to 4 ms in the second **[X**
`production-size.out`**]**. Its cost on the team's database was not measured.

### 6.2 The predicate

**U7.R19.** The third check is replaced by one statement over the sources that the index shows the reader
(`Database.scala:272-275`: the reader's own and those of owners it shares a group with, of enabled owners whose
indexing is on, no tombstone). It answers four values:

- `unknown`: a source's owner has no target, or a target that is no registered profile of an executable policy; or a
  source is published by a generation whose profile is no such profile.
- `embedded`: the sources published by a generation of a profile of the deployment's space.
- `pending`: the sources published by a generation of a registered profile of another space, whose owner's target
  is the deployment's profile, and whose head revision has a job of that profile that is `Queued` or `Running`.
- `waiting`: the sources published by a generation of a registered profile of another space that are not pending.

The read is refused `unavailable` when `unknown` holds, with today's text, and when `pending` is above 0, with the
text of U7.R22. The first two checks of 6.1 and the check of the configured space stay as they are. The statement
in reference form is `refusal.sql`.

The predicate is of the reader's whole view, for a search under a scope of sessions and for one without, as
today's is: Q421 names "the reader's visible sessions".

A job that is held, deferred to the large lane, or `Running` is `Queued` or `Running`: its session is pending. A
session never published is in none of the three counts, as it is in none of today's check.

On the same rows, over seven runs each, the statement took a median of 53 ms before a change (52 to 87 ms), 78 ms
at its beginning with every session pending (62 to 308 ms) and 63 ms half way (61 to 72 ms), for the reader who
sees all; 34 ms for a reader who sees none **[X** `production-size.out`**]**. It reads every source the reader
sees in every state, as today's check does while nothing is incompatible; during a change it costs what today's
check costs before one.

### 6.3 Who is not refused, and why an answer is not partial

**U7.R20.** A reader is not refused for a source that is `waiting`, or for an owner whose target is a registered
profile of another space. The waiting sources are:

- a session whose job under the deployment's profile is `Failed`: by `annotation-decision-unmatched`, by a failure
  that U7.R5 carried, or by any other code;
- a session whose head has no job under the deployment's profile: of an owner of another annotation identity; or
  published under another annotation identity by an owner who switched "without backfill" (4.8).

Not in the reader's view at all, today and after U7: a session of an owner whose indexing is off or who is
disabled, and a tombstone (`Database.scala:272-275`).

*Why.* The coordinator's decision of section 1. Each of these sessions is embedded again only after a person acts:
its owner retries or rebuilds, or an operator does. Today each of them refuses every reader who sees it until then
(2.3).

*Why an answer is not partial.* A semantic leg's promise is over the pieces of the reader's corpus that are in the
configured space: "every session of the corpus with a piece in the configured space is found and counted"
(`Search.scala:75-78`), and U7.R21 keeps every leg to those pieces. A waiting session has no piece in the
configured space. To the semantic and hybrid modes it is what a session is today whose indexing failed or has not
run: outside the semantic corpus, with its state shown where jobs are shown. The refusal is for the other case: a
session that the change is working on, whose absence would end by itself.

*What it gives up, stated plainly.*

- After a change a reader's semantic and hybrid answers do not hold the waiting sessions it can see, and nothing in
  a search result says so. The count is in the progress read (U7.R23); a field in the search result is O4.
- The hybrid mode's text leg reads only word lists of a profile of the configured space (`Search.scala:360`): a
  waiting session is in no hybrid answer, also not for its words. The lexical mode holds it.
- In an archive expression a negated semantic operand holds for a waiting session, as it holds today for a session
  that is not indexed: the operand is evaluated over the pieces of the configured space
  (`ArchiveIndex.scala:387-393`).
- A failure that fails many jobs (the embedding service refusing during the change, with five attempts spent)
  leaves many sessions waiting and their readers unrefused. The start's line, the jobs' states and the progress
  read show it; an operator's "Retry failed" queues them again.

### 6.4 No vector of another space is compared

**U7.R21.** Every statement that orders by a distance to the query's vector keeps both of its restrictions: the
row's vector has the configured dimensions, and the row's profile is a registered profile of the configured space
(`IndexProfiles.compatibleSql`, `IndexProfiles.scala:97-99`). They are **[C]**: the search through the vector
index (`Search.scala:348`) and the exact ranking of a scope or of a small visible set (`Search.scala:351`,
`:370-371`), the count of a leg's visible set (`:372-375`), the hybrid text leg (`:360`), and the archive search's
legs and their count (`ArchiveIndex.scala:347`, `:390`, `:393`). U7 changes none of them. They are what makes
U7.R20 safe: with them a waiting session's vectors are never ranked, also where both spaces have the same
dimensions and share one index.

*Same dimensions.* **[C, I]** Where the earlier and the new space have equal dimensions, their search rows are in
one vector index (`PostgresLifecycle.scala:146`). A search without a scope goes through that index, and the leg
spends its scan budget on every entry it rejects (`SemanticLeg.scala:7-9`). While rows of the earlier space
remain (replaced generations not yet retired, entries not yet vacuumed, and waiting sessions for as long as they
wait), a leg can come back short; it is then run again under a larger budget or exactly, and fails `unavailable`
if it is still short (`SemanticLeg.scala:50-62`). It is never partial. A search under a scope ranks the scope's
pieces exactly and is not affected (`Search.scala:430-433`). With other dimensions the rows of the earlier space
are in another index and cost nothing. How often a leg is short after a change of equal dimensions was not
measured.

### 6.5 The refusal on each wire

**U7.R22.** The refusal of pending sessions is the code `unavailable` with the detail

```
semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: <embedded> of <embedded+pending> sessions that you can read are embedded; word search is not affected
```

built by one function of the two numbers of U7.R19, beside `Application.embeddingHeld`
(`U6:Application.scala:136-140`). The two numbers are the progress: how many of the sessions that the change will
embed for this reader, or has embedded, are done.

Every wire carries a failure as its code and its detail, and shows both **[C]**:

| Wire | Carries | Shown |
|---|---|---|
| the dashboard's WebSocket and HTTP API | `Result.Error { failure: Failure { code, message } }` (`models/chronicle.baboon:112`, `:189`) | the message (`web/src/Search.tsx:64`) |
| the MCP tool `search_sessions` and the others that search | a tool error with `failure.code` and `failure.message` (`Mcp.scala:220-223`; `McpText.scala:86-90`) | both |
| the archive search | the same failure through the same wires (`ArchiveIndex.scala:501-502`) | both |
| the command-line client | the server's code and message after its own text (`cli/src/errors.ts:54-64`) | one line |

So `chronicle/models` does not change, and no client changes. No client falls back to the lexical mode on this
refusal: the command-line client falls back only on `model-transport`, `model-timeout` and `model-http`, and only
when no mode was chosen (`cli/src/errors.ts:14-19`; `cli/src/main.ts:82`).

A search embeds its query before the store is asked, as today. So during a hold (2.4) the query's embedding is
refused first, with U6's text, and U7.R22's text is answered when the embedding succeeded.

### 6.6 What the dashboard needs from the server

**U7.R23.** `SearchIndex` gains one read for a reader: the three counts `embedded`, `pending` and `waiting` of
U7.R19, by the statement of U7.R19, with the authority of a search (`unauthorized` for a reader that is not an
enabled user). Its cost is that statement's (6.2). No operation of `chronicle/models` exposes it in U7.

The views are another unit's. When that unit adds its operation, the model gains one data type of three integer
fields and the operation's result that holds it, in place in version 1.9.0, as the model gained `SearchScope`
(`9d4cf5edd`; `CONTRACT.md:273`). What U6 gives the same views is the ledger of adoptions and the binding's state
(2.4). With those and this read a view can say which model the index was opened under, that a change is in
progress, how far it is for the signed-in reader, and how many sessions wait for a person.

## 7. A change during a change, and going back

Nothing in sections 3 to 6 is of a first change. The start decides on stored rows (U7.R1, U7.R2), a job's earlier
publication is whatever its source publishes (2.2), and the matching rule follows references (U7.R10, case (b)).

**U7.R24.** The requirements U7.R1 to U7.R23 hold for any sequence of adopted spaces. The cases of 7.1 and 7.2 are
part of the suites (section 10).

### 7.1 The service reports a third manifest while the archive is embedded again

**[C, I]** The running process holds (2.4): its lanes begin no claim; an embedding request of a job in flight fails
`model-identity` and the attempt is charged, at most one a lane; a job on its last attempt becomes `Failed`
(`U6:Models.scala:816`; U6's design note, section 3). The next start adopts the third manifest, and with spaces 1,
2 and 3 in the order of their adoption:

| At that start | What U7 does |
|---|---|
| a session still published under space 1, its job under profile 2 unfinished | the job is ended and loses its run; a job under profile 3 takes its place in the order (U7.R4, U7.R5). Its earlier publication is the generation of space 1. |
| a session published under space 2 | its job under profile 2 is `Complete`: a job under profile 3 is queued, bulk. Its earlier publication is the root of space 2, whose run holds references; the decisions are taken through them (case (b)) **[X** `decisions.out`, last part**]**. Its publication replaces the root of space 2: that generation keeps its text and loses its vectors, as the generation of space 1 did. |
| a session whose job under profile 2 had failed | the failure is carried to profile 3 (U7.R5), also one that the hold caused |
| a staged generation of a job under profile 2 | abandoned and deleted by the maintenance pass (U7.R6) |
| the embedding parts of the ended jobs' runs | removable (4.7) |
| the vector index of space 2's dimensions | stays; the index of space 3's is created or asked for (U7.R7) |

Each change leaves one more generation with its text for every session it embeds again (8.4).

### 7.2 The operator returns the service to the earlier manifest

**[I from C]** The manifest of before has the id it had, so its profile has the id it had
(`IndexProfiles.scala:30-31`). A process bound to the later manifest holds; its next start adopts the earlier one
(`Adoption.decide` on a saved manifest that differs:
`shared/model-http/src/main/scala/ponygirls/retrieval/EmbeddingService.scala`), and U7.R1 selects the owners again:

- **A session that the change had not yet replaced is not embedded again.** It is published under the earlier
  profile at its head: U7.R5 makes no job for it, its job under the later profile is ended, and its search rows
  and vectors were never touched. It is `embedded` from the start's commit.
- **A session that the change had replaced is embedded again, from its decisions**: its generation of the earlier
  space lost its search rows and its vectors when it was replaced (decision 6), and no code publishes a generation
  again. Its job under the earlier profile is written again with another run (U7.R5), takes the decisions through
  the later generation's references, and publishes a new root under the earlier profile.
- A session whose head moved on during the change gets the job of its head under the earlier profile.

So going back is free before any session was replaced, costs a change again for exactly the sessions that were, and
is a whole change again once the change had finished. **[X** `retarget.out`, "the return to P1"**]** shows the
jobs. While a process only holds and has not been started again, nothing was replaced and the return costs nothing
(U6, design 4.3).

### 7.3 A declared identity whose operator edits one value

**[C]** A declared `embedding` block is its own manifest (`U6:EmbeddingIdentity.scala:24-25`). Its id hashes the
model, the revision, the dimensions, whether they are sent, and the two prefixes (`IndexProfiles.scala:10-11`). An
edit of any of them, a new revision string for the same weights included, is another space: the next start adopts
it, retargets every owner and queues every published session to be embedded again. No confirmation is asked
(decision 2).

**U7.R25.** What the operator is told:

- `docs/operations.md`, under "Models", says that every value of a declared `embedding` block is part of the
  identity, that changing one embeds the archive again, and that restoring the value before sessions were replaced
  costs nothing (7.2).
- The start's lines: U6's line of the adoption with both manifests, and U7.R8's line with the number of sessions
  queued. They are logged when the start has succeeded; the first job is claimed after that.

Nothing warns before the start: the edit is in a file that only a start reads.

## 8. Cost and order on the team's database

### 8.1 For each session

For a job of another space at the published revision **[C]**:

| | What | Where |
|---|---|---|
| passes over the source | four with the default metadata horizon: the count of the windows, phase W, the publication's passages, the publication's pieces. Five with a finite horizon. Each reads the messages from the database. | `Models.scala:527-537`, `:558-581`, `:436-473`, `:474-523`; `ProblemsPublication.scala:29-35` |
| annotation requests | none | U7.R13 |
| embedding requests | one for each `indexing.embeddingBatchSize` pieces of a window, at most 16 | `Models.scala:375-388`; `Core.scala:84` |
| writes of phase W, each a transaction | for a window one reference (U7.R11), one embedding part a request (JSON text), one progress write | `Models.scala:236-237`, `:250-252`, `:575` |
| the publication | passages, spans, Context spans and chunks in batches; then the search rows, by parallel writers | `Database.scala:702-717` |
| for each piece | a row of `ch_chunks`; a row of `ch_search_chunks` with an insertion into the vector index, the text index and two B-trees; a row of `ch_search_words` with an insertion into its index | `PassageStorage.scala:251`, `:328`; migration 036 |
| the retirement, for each replaced piece | its search row and word list deleted, its chunk rewritten without its vector, 1,250 a transaction | `E2:PassageStorage.scala:39`, `:435-452` |
| after the switch | the job's embedding parts removed | **[V 3]** |

For the archive **[I from M 02]**: 5,937,951 pieces (estimate), so as many insertions into the vector index and at
least 371,122 embedding requests (pieces divided by 16; more, since a request does not cross a window). The
feasibility reading's "four source passes" is right for the default horizon.

### 8.2 The lanes, and what bounds the time of a whole change

**[C]** `indexing.annotationSessions` lanes claim (`ClaimOrder.scala:21-26`); lane 0 alone takes jobs of more than
100 windows, one at a time (4.1); `indexing.embeddingRequests` bounds the embedding requests under way
(`Core.scala:80`); a publication gate bounds the publications' transactions (`Database.scala:41-52`). The team's
values of these settings were not read.

**[I]** What bounds the elapsed time, in no measured order:

- the embedding service's rate. The design infers "a few GPU hours" for the texts alone;
- for each job the four passes and one committed transaction for each window, part and progress write;
- the search rows: each is an insertion into a vector index that grows from empty to 5.9 million entries;
- lane 0: every session of more than 100 windows, one after the other. How many there are was not read;
- new sessions, which the fresh lanes take first (4.1);
- a hold (7.1) and the back-offs of a failing service.

Until the last session that a reader can see is published, that reader's semantic and hybrid searches are refused
(U7.R19). On the team's database every reader sees most of the archive (two owners, **[M 06]**), so the refusal
lasts about as long as the change. **Nothing here estimates that time.**

### 8.3 The one measurement before a rollout

**U7.R26.** Before any rollout the building unit runs one change on a scratch archive and reports its rate.

- The archive: a scratch Chronicle with at least 300 published sessions, among them one of more than 1,000 windows,
  indexed under one embedding space. The annotation may be scripted: the measurement is of the change.
- Before the change, the vector index of the target dimensions is created and the search table is filled with as
  many rows of random vectors of those dimensions, under a profile that no reader sees, as the team's archive has
  pieces **[M 02]**. So the insertions are measured at the size the index has at the end of the real change.
- The change: the scratch server is started under the target space, with the team's `indexing` settings and against
  the embedding service that the rollout will use, and runs until `pending` is 0 for every reader.
- Reported: pieces published an hour over the whole run; the share of the time in phase W and in the publication,
  from the worker's lines (`Models.scala:567-568`, `:586-589`); the time of the session of more than 1,000 windows
  alone; the number of jobs that failed and their codes.

From it the rollout's plan states the expected length of the refusal: 5.94 million pieces divided by the rate, and
the largest session's own time.

### 8.4 Space

**[I]** from **[M 02]**, **[V 2.1]** and the sizes of a stored vector, 3,080 bytes at 768 components and 1,032 at
256 **[X** `stored-forms.out`**]**. A row of `ch_chunks` without its vector is about 4,739 bytes; a row of
`ch_search_chunks` without its vector about 3,197 bytes (707 of heap, 2,490 out of line).

| What a change of the whole archive writes | to 256 dimensions | to 768 dimensions |
|---|---:|---:|
| 5.94 million rows of `ch_chunks`: text, word vector, JSON | 26.2 GiB | 26.2 GiB |
| their vectors | 5.7 GiB | 17.0 GiB |
| 5.94 million rows of `ch_search_chunks` without vectors | 17.7 GiB | 17.7 GiB |
| their vectors | 5.7 GiB | 17.0 GiB |
| the vector index of the new rows (the present one is 9.8 GiB at 768) | about 4 GiB | about 10 GiB |
| the other indexes of the search table, at most what they are now | 3.4 GiB | 3.4 GiB |
| the word lists and their index (migration 036) | not measured | not measured |

- *At the peak.* A session's old and new rows exist together from its publication's first batch to the end of its
  retirement. Over the whole change the files grow by at most the sum above, about 63 GiB at 256 dimensions, less
  what the retirements free in time: each frees the replaced search rows (34.7 GiB in all, heap and out of line)
  and the replaced vectors in `ch_chunks` (17.0 GiB), and the space is used again only after a vacuum of the
  table. Embedding parts add only what the jobs under way hold (E1).
- *After it.* Live data: `ch_chunks` holds 26.2 GiB more than before, the text of the replaced generations
  (decision 6), and 5.7 instead of 17.0 GiB of served vectors; the search table's rows take 23.4 GiB instead of
  34.7. The files do not shrink, and the index of the earlier dimensions keeps its 9.8 GiB until an operator drops
  it (3.5).
- *Every later change* adds the text again: about 26 GiB a change, kept so that every earlier view stays readable
  (D8). The alternative that the design names, a change that removes earlier views as an owner's rebuild does,
  would add nothing and would answer `indexed-view-retired` for every link to a view of before the change. It is
  decided (section 1) and stated here for its cost.

### 8.5 The order with the other walks of the archive

| Step | Why there |
|---|---|
| The word lists of migration 036 are built. | A start of any release from 036 on refuses without them (`PostgresLifecycle.scala:79-100`). During a change the trigger writes each new row's list, and a list goes with its search row. |
| E1's release runs until its pass has removed the existing embedding parts. | Independent of the change. It frees space in `ch_index_checkpoints` only, and its statements would otherwise compete with the change for the disk. |
| E2's script clears the vectors of the pieces that search no longer serves; `ch_chunks` is vacuumed. | It frees about 33 GiB inside `ch_chunks` **[V 2.1]**, which the change's 31.9 GiB of new rows at 256 dimensions can then use. Run during a change it only competes with the retirements. |
| The measurement of U7.R26. | |
| The vector index of the new dimensions is built concurrently (U7.R7), while the process of the earlier identity serves. | A start refuses without it. |
| The start that adopts. | U7.R1 to U7.R8. |
| After the change, when no return is intended: the index of the earlier dimensions is dropped. | 3.5. |

What each leaves for this unit: E1 the runs of U7.R4; E2 nothing, this unit relies on its retirement as it is
(5.2); the word lists nothing.

## 9. Ports, the memory model, ClickHouse, the stored form, texts

**U7.R27. Ports and stores.**

- `IndexCheckpoints`: the read of a decision (U7.R11) with its contract in the port's comment, in the place of the
  paragraph that says a decision is taken "of the claim's source and profile" (`IndexCheckpoints.scala:60-74`;
  `E1:` `:71-88`); a read of the job's earlier publication for U7.R13. `IndexCheckpoints.key` takes the run, the
  profile, the binding and the digest as values, so that one function computes a claim's key and `E` of U7.R10.
- `FailureRecord.terminal` holds for `annotation-decision-unmatched`; the rule is stated once for every store
  (`FailureRecord.scala:5-7`, `:16-18`).
- `ArchiveLifecycle.start` (`ArchiveLifecycle.scala:115-119`): the comment says what a start does to owners of
  another space (U7.R1 to U7.R6).
- `SearchIndex.search`: the sentence "`unavailable` while a session of the corpus is published under, or its
  owner targets, a profile of another or an unknown embedding space" (`Search.scala:78-80`) becomes the rule of
  U7.R19 and U7.R20; the read of U7.R23 is added.
- The memory model implements the same rules, since the contract suites run on it: the lookup and the reference's
  check (`MemoryPublications.scala:40-66`), the parent's rule, which already compares the profile (`:163-169`), the
  search's refusal (`MemorySearch.scala:83`), and the lifecycle's retargeting.
- ClickHouse: left unbuilt, on purpose. That store has no publications
  (`storage/clickhouse/UnbuiltPorts.scala:13-17`), so no session there is published under another space and no
  job has an earlier publication; U6 gave it no ledger (U6's design note, section 4). A start of that store leaves
  owners of another space as they are today. `test.sh clickhouse` stays as it is.

**U7.R28. Texts.**

- `docs/operations.md`: a section "A change of the embedding model" with the order of 8.5, the command of U7.R7
  and the command that drops the index of the earlier dimensions, what a reader is answered during the change, the
  codes `embedding-space-superseded` and `annotation-decision-unmatched` with what an owner can do, the reseed's
  class (U7.R15), that a change under the claim order `source-id` gives new sessions no precedence (4.1), and the
  paragraphs of U7.R25. The sentence of U6's section that owners "keep their earlier profile until they rebuild"
  is narrowed to owners of another annotation identity.
- `CONTRACT.md`: the search refusal's text and the two job errors.
- `README.md`: where it says that a rebuild is the way forward after a model change.

**U7.R29. The stored form of a vector is decided in one place.** Today a stored vector is 4-byte floats: the
columns `ch_chunks.embedding` and `ch_search_chunks.embedding` have the type `vector`, and every statement names
that column and casts a parameter to `vector` **[C]**:

| Statement | Where |
|---|---|
| the write of a chunk's vector, `?::vector` | `PassageStorage.scala:251` |
| the copy into the search row | `PassageStorage.scala:328` |
| the read of a parent's pieces' vectors for an incremental publication | `PassageStorage.scala:307` |
| the vector index's expression and predicate | `PostgresLifecycle.scala:146`; U7.R7 |
| the dimension test of every leg, `vector_dims(ch.embedding)` | `Search.scala:348`, `:351`, `:374`; `ArchiveIndex.scala:347`, `:390`, `:393` |
| the first ranking through the index, on 2-byte values already | `shared/retrieval-core/src/main/scala/ponygirls/retrieval/CandidateSql.scala:12-14` |
| the exact ranking of a scope or a small set, `ch.embedding <=> ?::vector` | `Search.scala:351`; `ArchiveIndex.scala:390`, `:393` |
| the second ranking of the candidates, `embedding <=> ?::vector` | `CandidateSql.scala:23-28`; `Search.scala:362-364` |
| the clearing of a vector | `E2:PassageStorage.scala:51`, `:413-415`, `:444-446` |

The building unit gives the stored form one name, `StoredVector`: the column, the type a parameter is cast to, the
function that reads a value's dimensions, and the vector index's name and definition for a number of dimensions.
The index statement and the refusal's command of U7.R7 and every statement that this unit writes or changes take
them from it. In U7 it has one value, today's, and changes no statement's text. With it the owner's answer to Q439
(O5) changes that one definition and the statements of the table, not the requirements: U7.R7 (which index, and
what its creation reads), U7.R16 (how a new vector is written), U7.R17 (which column a retirement clears) and
U7.R21 (which column is tested and ranked) are stated over "the stored vector" and hold for either form.

## 10. Tests

No test was written or run for this document. Suites that are new: `EmbeddingSpaceStartContract`, on the stores
whose lifecycle the contract suites run (the memory model and PostgreSQL, as `ArchiveLifecycleContract` does), with
`EmbeddingSpaceStartPostgresTest` for what only PostgreSQL has; `PublishedDecisionContract`, on every store with
publications; `EmbeddingSpaceJobTest`, the worker with an annotator that fails the case when it is called for an
expected window and an embedder that counts its requests; `EmbeddingSpaceSearchContract`, on the memory search and
PostgreSQL. A case that needs PostgreSQL executes there and is never skipped.

### 10.1 The negative cases, first

*A decision that must not be taken.* Each in `PublishedDecisionContract` unless marked: the lookup answers nothing
and records nothing for the window. N1 to N6 and N8 to N10 also in `EmbeddingSpaceJobTest`, for a job at the
published revision: the job ends `Failed` `annotation-decision-unmatched` and no annotation request is sent.

| | Case |
|---|---|
| N1 | the row at the window's coordinates was accepted for a window source that differs in one byte of one fragment's text (the fixture accepts it under a claim of that other text); and the same for a reference there, recorded for that other input |
| N2 | the row, and in a second case the reference, at the window's coordinates is of the same window source and another carried passage |
| N3 | the same input, held by a later version's run at a window that version did not publish: the governing version's decision is taken, not that one |
| N4 | the same input, accepted by a run of the source that is not of the published lineage (a failed job's, a superseded rebuild's): not taken for an expected window, and the job fails although that decision exists |
| N5 | another source with the same text at the same position |
| N6 | a stored row whose input hash was made with another profile id than its job has (4.9) |
| N7 | a published generation of another annotation identity: nothing is taken, the job is no job of another space, and the annotation model is called |
| N8 | a reference whose named row holds another output than the reference recorded |
| N9 | no row and no reference at the window's coordinates |
| N10 | a chain that is not whole: a version without its lineage row, without its job, with a gap in the versions |
| N11 | a run of a rebuild's cohort: it takes nothing and the annotation model is called (`ReindexCohortTest`) |
| N12 | an embedding part of the earlier run: never read; E1's refusal of an embedding key with a content key stays (`EmbeddingPartRetirementTest`) |

*A reader that must stay refused, and one that must not.* `EmbeddingSpaceSearchContract`; each for the semantic
mode, the hybrid mode, a search under a scope of sessions that are all embedded, the MCP tool and an archive
expression with a semantic operand.

| | Case |
|---|---|
| N13 | refused: one pending session of another owner, seen through a group, among any number of embedded ones |
| N14 | refused while that session's job is queued, held with a back-off, deferred to the large lane, running, or waiting behind a running job of an older revision |
| N15 | not refused: every visible session embedded while sessions the reader cannot see are pending; and while an embedded session's newer revision waits to be indexed |
| N16 | not refused, and the answer holds no piece of them: a session whose job failed `annotation-decision-unmatched`; one with a carried failure; one never published; one of an owner of another annotation identity; one of an owner whose indexing is off; one of a disabled owner; a tombstone |
| N17 | with equal dimensions in both spaces, a waiting session's piece that is nearer to the query than every embedded piece is in no semantic answer, through the index or under a scope, and in no hybrid answer |
| N18 | refused as today: a visible published generation, or a visible owner's target, of a profile that is not registered |
| N19 | the lexical mode answers from every session, pending and waiting ones included, at every moment of N13 to N17 |

### 10.2 For each requirement

| Requirement | Suite | The case that fails without it |
|---|---|---|
| U7.R1 | `EmbeddingSpaceStartContract` | of two owners on profiles of another space, the one of the deployment's annotation identity is retargeted and the other keeps its target |
| U7.R2 | same; `EmbeddingSpaceStartPostgresTest` | a start that keeps its manifest retargets owners that an earlier adoption left; a start that fails after the retargeting's statements leaves the targets, the jobs and the ledger as they were; a second start changes nothing |
| U7.R3 | `EmbeddingSpaceStartContract`; `ClaimOrderAuthorityTest` | a claim taken under the earlier target can record no progress, no decision, no publication and no failure after the start; a purge that holds its source when the start asks is complete before the start's statement reads |
| U7.R4 | `EmbeddingSpaceStartContract`; `EmbeddingPartRetirementTest` | each state of 4.8 before and after; the parts of a job that the start ended, and of one that was `Failed` at its head, are removed by E1's pass; a `Complete` job and one `Failed` below its head keep their run |
| U7.R5 | `EmbeddingSpaceStartContract`; `RetryFailedJobsTest` | the three rows of the table; no job for a head without one under the earlier target; no job for a head published under the deployment's profile; an existing row written again with another run; a carried failure is one that "Retry failed" selects, and no claim takes it before |
| U7.R6 | `ReindexCohortTest`; `OwnerProfileSwitchHttpTest`; `StagedGenerationTest` | a cohort that the start interrupts reports its unfinished members superseded, and the publication of the session's new job retires no earlier generation's payload; a preview of a switch or a rebuild from before the start is refused `conflict`; the staged generation of an ended job is deleted by the maintenance pass |
| U7.R7 | `EmbeddingSpaceStartPostgresTest` | above the bound and without the index the start refuses `migration-required` with the command, and the ledger holds no adoption; an invalid index refuses at any size; below the bound the start builds; an index built by the command is found; the command in the text is the statement the start runs |
| U7.R8 | `EmbeddingIdentityStartTest` | the line and its five numbers; U6's second line counts only owners that U7.R1 does not move |
| U7.R9, U7.R10 | `PublishedDecisionContract`; `IndexCheckpointsTest` | N1 to N10; a lineage of three versions is taken window by window from the governing versions, own rows and references; a generation without a lineage and without content keys is taken whole; `E` computed for a stored run equals the input hash that the run's own claim computed for the same window (the key function called both ways on one fixture) |
| U7.R11 | `PublishedDecisionContract`; `WindowReuseTest` | the reference names the row itself when the governing run held a reference; a job of the published generation's own profile takes a decision that the generation holds by reference to a row of another profile; where an unpublished run of the claim's profile holds another decision for the same input, the published one is taken; every case of `WindowReuseContract` holds unchanged, and one that does not is reported, not adapted |
| U7.R12 | `IndexCheckpointsTest` | the publication of a job of another space reads its references (today: `internal`); a reference of the claim's own profile to a row with another content key still fails `internal` |
| U7.R13 | `EmbeddingSpaceJobTest` | a job at the published revision sends no annotation request and publishes; N9 fails it at once with the code, whatever its attempts, and the worker goes on; a retry fails again without a request; a head ahead of its publication takes the windows of published content and sends requests only for the others; a revision of another epoch has no expected window; the window whose last fragment is of the last published message is expected, and the one with a fragment of the next message is not |
| U7.R14 | `EmbeddingSpaceJobTest`; `EmbeddingPartRetirementTest` | the job's embedder is asked for every piece; after its switch its parts are removed and its references to decisions stay; the chain of a session that changed twice still reads them |
| U7.R15 | `ClaimOrderMigrationTest` | after a reseed a job that embeds again is bulk and a new session's job is fresh |
| U7.R16 | `EmbeddingSpaceJobTest`; `IncrementalPublicationDifferentialTest` | the publication of a job of another space is a root; after its switch every search row of the session is of the new generation and the deployment's profile, and no row of the new generation has a vector of other dimensions |
| U7.R17 | `VectorRetentionTest` | after the switch and the retirement: the replaced lineage's generations have no search row, no word list and no vector, and their passages, spans and chunks read as before by their ids; every chunk the published generation holds has its vector and its search row; both retirement queues are empty; the pass logged no warning of E2.R18 |
| U7.R18 | `EmbeddingSpaceJobTest` | an append after the change publishes version 1 of the new lineage, takes its parent's last window's decision when the input is unchanged and sends a request when it is not |
| U7.R19 to U7.R22 | `EmbeddingSpaceSearchContract`; `ArchiveSearchTest`; `OwnerProfilesTest` | N13 to N19; the detail's two numbers at the beginning, half way and at the last pending session; the same code and detail through the WebSocket, the MCP tool and the archive search. The two cases of `OwnerProfilesTest` that assert today's behaviour ("restart retains owner targets…", "…incompatible published profiles are explicit availability failures") are rewritten to U7.R1 and U7.R19. |
| U7.R23 | `EmbeddingSpaceSearchContract` | the three counts for two readers with different views |
| U7.R24 | `EmbeddingSpaceStartContract`; `EmbeddingSpaceJobTest` | the rows of 7.1's table; 7.2: a session not replaced gets no job and is searched at once, a replaced one is embedded again from its references with no annotation request |
| U7.R25, U7.R28 | – | texts; read in review |
| U7.R26 | – | a measurement, reported by the building unit |
| U7.R27 | the contract suites on the memory model | the cases above run on it; `test.sh clickhouse` unchanged |
| U7.R29 | `EmbeddingSpaceStartPostgresTest` | the index statement and the refusal's command are the stored form's; no statement text of a search changes (the plans' tests hold) |

### 10.3 Single mutations, for an independent run after the build

Each is one change of the built code that removes one required behaviour. The run names, for each, the case that
fails; the last column says which must. A mutation that no case catches is a finding. Two controls of the
instrument: with K, the read of U7.R11 never takes a published decision, and the first case of U7.R13 must fail;
with S, the constant of U7.R7's bound is renamed, and no case may fail.

*The matching rule and the job.*

| | Mutation | Must fail |
|---|---|---|
| M1 | the row at the window's coordinates is taken without comparing its input hash with `E` | N1, N2 |
| M2 | `E` is computed with the claim's run in the place of the stored run | U7.R10's case of a lineage |
| M3 | `E` is computed with the claim's profile in the place of the earlier generation's | U7.R13's first case |
| M4 | `E` is computed with the claim's revision's binding and digest in the place of the earlier revision's | U7.R13's case of a head ahead of its publication |
| M5 | the governing version is the latest version that holds anything at the window | N3 |
| M6 | a version governs from the window after its first (`first(g) < w`) | U7.R10's case of a lineage, at a version's first window |
| M7 | case (b) follows a reference without comparing its input hash | N1 and N2 in their reference form |
| M8 | case (b) does not compare the named row's output hash with the reference's | N8 |
| M9 | an own row whose hash differs falls through to a reference at the same coordinates (a pair that only a fixture writes) | a case of that pair, PostgreSQL |
| M10 | the chain's wholeness is not checked | N10 |
| M11 | the chain is read for the lineage of any generation of the source, not the published one | N4 |
| M12 | the published profile's descriptor is not compared with the claim's | N7 |
| M13 | a rebuild's run takes the published decision | N11 |
| M14 | today's lookup by content key runs before the published decision | U7.R11's case of an unpublished run's decision |
| M15 | an expected window that has no match calls the annotation model | N9 |
| M16 | a window with a fragment of the first message after the published revision's is expected | U7.R13's case of the two windows at the published revision's end |
| M17 | a job of a revision of another epoch has expected windows | U7.R13's case of another epoch |
| M18 | `annotation-decision-unmatched` is not terminal | U7.R13: failed at once, whatever its attempts |
| M19 | the reference read's third check is dropped for every reference; and, separately, kept for every reference | U7.R12's second case; its first |
| M20 | `publicationParent` admits a parent of another profile | U7.R16 |

*The refusal.*

| | Mutation | Must fail |
|---|---|---|
| S1 | a session is pending whatever the state of its head's job (`Failed` included) | N16 |
| S2 | a session is pending for a job of any profile | N16, the owner of another annotation identity with a queued job |
| S3 | a session published under the deployment's space is pending while its newer revision waits | N15 |
| S4 | a waiting session refuses | N16 |
| S5 | a session of an owner whose indexing is off counts | N16 |
| S6 | a session the reader cannot see counts | N15 |
| S7 | an unregistered profile does not refuse | N18 |
| S8 | a search under a scope is not refused | N13 under a scope |
| S9 | the two numbers of the detail are exchanged, or the second is the count of all visible sessions | U7.R22's numbers half way |
| S10 | the restriction to a profile of the configured space is removed from one statement of U7.R21, each in turn | N17 |

*The start.*

| | Mutation | Must fail |
|---|---|---|
| T1 | every owner of another space is retargeted | U7.R1 |
| T2 | the retargeting runs only when the start's decision is an adoption | U7.R2's first case |
| T3 | the target's epoch is not raised | U7.R3's first case |
| T4 | an ended job keeps its run; and, separately, a job `Failed` at its head keeps its run | U7.R4's cases of E1's pass |
| T5 | a `Failed` job's successor is `Queued` | U7.R5, third row |
| T6 | an unfinished job's successor waits from the start's time as bulk work | U7.R5, first row |
| T7 | a `Complete` job's successor is fresh work | U7.R5, second row |
| T8 | a head published under the deployment's profile gets a job | U7.R24, the return |
| T9 | a head without a job under the earlier target gets a job | U7.R5 |
| T10 | a tombstone's jobs are written | U7.R4, the purged source |
| T11 | the retargeting commits in a transaction of its own | U7.R2's second case |
| T12 | the index of the dimensions is created whatever the table's size; and, separately, the refusal comes after the adoption is recorded | U7.R7's first case |

## 11. Open, for the owner

None of these blocks the specification: for each, the document builds the first option.

**O1. The sessions whose decisions were accepted under a profile id of model identity v1** (4.9). At most 3,627
sessions; how many is not known.

| Option | Cost |
|---|---|
| (a) They fail `annotation-decision-unmatched` and wait for their owner. | Each leaves semantic and hybrid search at the change and is indexed no further (4.6). The existing way out, "Rebuild archive index", annotates an owner's whole archive again. |
| (b) Count them first: a read-only command of the server that walks every published session by U7.R10 without recording, and reports for each owner how many sessions match. | One more command; one pass over every session's messages on the team's database. Without it the number is learnt after the start that adopts, from the jobs that fail, while every reader is refused. |
| (c) Find the v1 profile ids (the deployment's configuration of that time with the code of `3a13e3468`; or a copy of the database from before the retirement, whose tables `ch_index_profiles` and `ch_model_identity_migrations` held them; the check of 2026-11-18 counted six profiles on the v1 space) and let the rule try them beside the job's profile. | A list of ids in the configuration; exactness is not affected (4.9); someone has to find the ids, and a wrong one matches nothing. |
| (d) A second rule for them that needs no hash: accept a stored decision when applying it to the window gives exactly the rows that the published generation holds there. | Not specified here: reads of the published rows for each window on every store, and a proof of its own. |

**O2. What an owner can do for one failed session.** Today the only operation that lets the annotation model decide
again is the rebuild of an owner's whole archive. (a) Nothing new. (b) A rebuild of one session, confirmed as the
whole one is: an operation in the model, the dashboard and the command-line client; like a rebuild it retires the
session's earlier generations with their text.

**O3. An appended revision of a session that waits to be embedded again.** (a) As the claim-order rules have it
(`Database.scala:257-260`): the new head's job inherits the bulk class and the waiting time, so an active session's
new content waits behind the backlog, up to the length of the change. (b) It becomes fresh work: active sessions
are embedded first, in the lanes kept for fresh work; a change of the claim-order rules for one kind of
predecessor.

**O4. Whether a search result says what it lacks.** After a change a reader's semantic and hybrid answers do not
hold the waiting sessions (6.3). (a) The count is in the progress read and in the dashboard's view only. (b)
`SearchResult` carries it: a change of `chronicle/models`, of the dashboard, the MCP presentation and the
command-line client.

**O5. Q439: whether stored vectors become 2-byte floats** (inbox, unanswered). **[K]** The benchmark measured that
a stored vector as 2-byte floats (pgvector's `halfvec`) takes 0.39 of the 4-byte form and changes the ten nearest
pieces for 5 of 1,435 queries, by one piece each; the coordinator recommends "yes, introduced with the first change
of the embedding space", without converting the existing archive, because the change embeds every served piece
again anyway. **[X** `stored-forms.out`**]** A value of 768 components is 3,080 bytes in the 4-byte form and 1,544
in the 2-byte form, of 256 components 1,032 and 520; pgvector 0.8.7 has `vector_dims`, `l2_normalize` and the
cosine distance for the 2-byte type; a column has one type, and a value of the other form is converted when it is
stored. Chronicle's vector index and its first ranking are over 2-byte values already (U7.R29's table). What each
answer means for this unit:

| | (a) No | (b) 2-byte, with the first change | (c) 2-byte, by a conversion of the archive before the first change |
|---|---|---|---|
| The columns | as they are | A second, nullable column of the 2-byte type in `ch_chunks` and in `ch_search_chunks`, and `ch_search_chunks.embedding` loses `NOT NULL`: a row holds its vector in one of the two. A migration, the next free one after 039; it rewrites no row. | Both columns change their type: every stored vector is rewritten. That conversion is a unit of its own and is not designed here. |
| Rows of the earlier and of the new space, side by side until each session's switch | one column | The earlier space's rows hold the 4-byte column, the new space's the 2-byte one. A space has one form for all its rows, so the form is a function of the space and is recorded with the space's row: `StoredVector` (U7.R29) answers by the space, and a space adopted again after a return (7.2) keeps the form its rows have. | one column |
| The statements that write a vector (U7.R16) | as they are | write the column of the job's space | cast to the 2-byte type |
| The statements that read one (U7.R21; the incremental publication's read of its parent's pieces) | as they are | read the column of the deployment's space; rows of the other column are of another space and are excluded already | name the 2-byte type |
| E2's clearing (U7.R17) | as it is | E2's statements and its script must clear and test whichever column holds the vector: a change of E2's code | as it is |
| The index of the new dimensions (U7.R7) | as specified | another index, over the 2-byte column, also where the dimensions are those of the earlier space. Its creation reads no stored vector while the column is empty, so its cost is a pass over the heap, 3.9 GiB **[M 02]**; the bound of U7.R7 is then of the heap. The rows of the 4-byte column and those of the 2-byte column are in no common index, also at equal dimensions (6.4); two later spaces of equal dimensions share one again. | as specified, over the 2-byte type |
| The second ranking and the exact ranking of a scope | on 4-byte values | on 2-byte values: the parameter is cast to the 2-byte type, in `CandidateSql` of the shared retrieval library, which the other services use with 4-byte columns, so the cast becomes its parameter. The measured effect is the benchmark's. | as (b), for every row |
| Cost for this unit | none | the migration, `StoredVector` with two values, the statements of U7.R29's table, E2's statements, cases for two forms side by side and for a return | none in this unit once the conversion has landed; the unit must then be built after it |
| Space, for the rows a change to 256 dimensions writes (8.4) | 5.7 GiB of vectors in each of the two tables | 2.9 GiB in each | 2.9 GiB in each, and the conversion's own gain on the rows that are not embedded again |

With (b) or (c) the requirements of this document stand as written (U7.R29); what changes is the one definition
and the statements of its table, and for (b) the migration and E2's statements.

## 12. Not established, and not covered

Not established by reading or by experiment:

- On the team's database: how many sessions 4.9 affects, and when the relocations of 4.9 were applied; how many
  jobs are `Failed` at their source's head; how many generations have no lineage; how many sessions have more than
  100 windows; the settings of `indexing` other than the claim order; the pool's statement timeout. None was read.
- Every duration on the team's database: the creation of the vector index (3.5), the read of U7.R19, the
  retargeting, and the whole change (8.2). The experiments' times are of synthetic rows on a loaded host.
- That the server computes `E` equal to the stored hash for the windows of real sessions. Read: the key's formula
  has had the same text since 2026-10-28 (`cc073634e`), and the fragment's JSON, the carried passage's JSON, the
  cut loop and the application of a decision have the same text at `3a13e3468` and at the base, but for how a
  message is fetched. Not read: the history of the hash function and of the JSON printer. The first case of
  U7.R10 in section 10 and O1's count would show a difference.
- That the retargeting cannot deadlock with the units of another process on the same database (3.3), and that a
  concurrent index build runs beside publications as PostgreSQL's documentation says (3.5).
- How often a semantic leg is short after a change between spaces of equal dimensions (6.4).
- The size of the word lists and their index, and of the vector index at other dimensions (8.4).
- E2.R18 was not read in code: it was not on its branch (2.4).

Not covered:

- The views of the dashboard, and the operation that carries U7.R23.
- A fallback of any client to the lexical mode during a change.
- The removal of earlier views, or a limit in time for them (D8).
- The conversion of stored vectors to another form (O5).
- The change of the embedding space on the ClickHouse store (U7.R27).
- A change of the annotation identity: it stays "Switch without backfill" or "Rebuild archive index".

## 13. Where the design and the feasibility reading are wrong

Design, `docs/drafts/20261205-0030-embedding-models.md`:

1. 4.3, step 2: "the projection at start queues everything to be embedded again (the existing mechanism of 2.2)".
   That mechanism is the shared index's, of the other three services. Chronicle's start queues no job: it fills
   claim-order values, ends jobs of older revisions and backfills the archive projection
   (`PostgresLifecycle.scala:142-144`, `:178`; `migrations/001.sql:18-19`). U7.R5 makes the jobs.
2. 4.3, step 3: "clients that chose the mode by default fall back to lexical, as they do today". The command-line
   client falls back on three codes of a failed query embedding and not on `unavailable`
   (`cli/src/errors.ts:14-19`), which is what a hold and the refusal of U7.R22 answer.
3. 4.4: "the publication validates every window's decision against the source again", given as one of the facts
   that make the mechanism possible. The validation is of shape and of the text's bytes (4.4 of this document); it
   does not tie a decision to its content.
4. 4.4: the decisions without a content key are matched "by the window's position and the input hash recomputed for
   the earlier run, which holds no key that the new job cannot derive". True for a run whose job has the profile id
   it had; the hashes of a run of a job that was relocated from model identity v1 hold a profile id that no stored
   row names (4.9).
5. 4.4: the lines `Database.scala:719` and `IndexCheckpoints.scala:108` are `:729` and `:107` at the base.
6. 4.4: "Semantic and hybrid search stay refused for a reader until everything that reader can see is embedded
   again (the existing check, per reader)". The existing check would refuse for ever for a session that fails or
   has no job; it is replaced (U7.R19, U7.R20).

Feasibility reading, `…/chronicle-reembed-feasibility.md`. Its line numbers are of an older tree
(`PostgresLifecycle.scala:107` is `:146`; `Database.scala:719` is `:729`).

1. "reuse of the published lineage's decisions whatever their profile": only of a profile of the same policy and
   descriptor (U7.R1, U7.R11). A decision of another annotation identity is never taken.
2. "An ordinary root switch retires only the old generation's search rows": search rows only, as it says, and of
   more than that generation: the switch queues the generation and its whole lineage, every version's search rows
   (`Database.scala:877-879`; `PassageStorage.scala:126`; `E2:PassageStorage.scala:382-392`).
3. Its unknown, "how many published generations rest on checkpoints without a content hash", was counted **[M 07]**
   and is not the number that decides: a decision without a content key matches unless its run accepted it under
   a v1 profile id (4.9).
4. "about 64 GiB of permanent embedding checkpoints": E1 removes a job's parts after its switch.

Right as read, and relied on: the three places that block reuse (4.5); that the annotation input and the cutting of
windows do not depend on the embedding configuration (4.2); four source passes with the default horizon (8.1); that
equal dimensions share one vector index and other dimensions do not (6.4); that `SearchResult` has no count of
sessions that are not indexed (O4).

The brief of this unit names "shared sessions since migration 034" among what decides a reader's view. Migration
034 moved the browser's sign-in sessions to the shared account tables (`PostgresLifecycle.scala:22-24`); a reader's
view of archived sessions is its own and those of owners it shares a group with (`Database.scala:272`), as before
it.
