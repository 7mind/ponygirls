# Unit U7: build log

What each author of the unit leaves for the next one: what was built and where, what differs from the plan
(`u7-build-plan.md`) and from the letter of the specification
(`../20261205-0900-chronicle-embedding-space-change-spec.md`), what the next slice must know that the plan does not
say, and what is open. One section a group or a slice, added at the end. Paths are relative to
`chronicle/server/src/` unless they begin with another directory.

## Group 1: the fixtures' reset (D2), slices S1 and S2

Written by the author of S3 from the report of group 1's author
(`.local/embedding-models-20261205/evidence/U7/report-group1.md`, 2026-12-05 17:54 UTC), not from reading that
group's diff in full.

**Commits** on `agent/em-u7`: `ae38340f4`, `c8057d6f4` (merges of the campaign's line and of unit E2's last round);
`2987173b4` (D2); `0c963363a` (S1); `4a96b4bff`, `81db94dae` (S2; the second is comments only).

**Built.**

- D2: `PostgresAdapter.unregistered(c,config)` (test tree) deletes the records of a retargeting and every registered
  profile and embedding space but the configuration's own. The adapter's reset calls it when a case begins and when
  it ends; so does each suite that has a reset of its own. A case that needs a second space registers it itself.
- S1 (U7.R31's tables, U7.R7, U7.R29): `chronicle/migrations/040_embedding_space_change.sql`
  (`ch_run_continuations`, `ch_embedding_space_changes`, ledger row 40); `main/.../StoredVector.scala`;
  `PostgresLifecycle.requireSearchIndex` (the gate for the vector index of the configured dimensions) and the
  constant `Database.startupSearchIndexBytes`; `EmbeddingSpaceStartPostgresTest` with seven cases.
- S2 (U7.R10's verification, U7.R12, the key of U7.R27): `CheckpointKey` is a class that keeps the input it was
  made from outside its equality, hash and text form; `IndexCheckpoints.key` takes the run, the profile, the
  binding and the digest as values; `main/.../PublishedDecisions.scala` (`secondSpace`, `Stored`, `inputHash`,
  `verified`); the third check of `IndexCheckpoints.referenced`.

**What of the plan did not fit** (the report's six points).

1. `CheckpointKey` is a class, not a case class: Scala 3 keeps a case class's own `copy` beside a written one.
   Equality, hash, text form and `copy` are written out.
2. N22 cannot fail on the tree before S2, whose check refuses every reference to another profile's decision. It
   was seen to fail against the second way without the recomputation.
3. S2's decisions are accepted through the port under claims of processes of the other profiles, with no start;
   only the references are SQL. One contract case (a key without a content hash, D7) registered its second space
   by two starts. *Changed in S3: that case registers the space by `ContractStore.register`, without a start.*
4. D11: the memory model does not write conditions 1 and 2 of U7.R10 (a named decision without its job, of another
   session, of another annotation identity).
5. The README's leg table has a stale row for `IndexCheckpointsContract` until group 3 (memory 7 to 10, PostgreSQL
   8 to 14, waiting 3 to 5).
6. `StoredVector.parameterType` has no reader. Ruling for group 2: a statement that S5 writes or changes and that
   casts a parameter to the vector's type takes the type from there; if nothing reads it at the end of S5, S5's
   author removes it and says so.

**Runs.** `test.sh backend` on `4a96b4bff`: 248 suites, 2,711 cases, none failed or ignored, 449 s. `test.sh
clickhouse` on the same tree: 34 suites, 248 cases, none failed. D6's measurement on the native server built from
`81db94dae` (`measure-index-heap.sh 25:768 145:768`): exit 0, 18 of 18 assertions, peak live heap 21.75 and
27.7 MiB, no growth per window or per piece. No existing assertion changed (D3).

## Group 2, slice S3: the start retargets (U7.R1 to U7.R6, U7.R8, the rows of U7.R30)

Author's task run `cb26024e`, 2026-12-05. Before the slice: `git merge task/embedding-models` (`3c3a46d00`, no
conflict) and `test.sh backend` on it: 248 suites, 2,712 cases, none failed, 510 s. The slice is commit
`dd74ce612`; `test.sh backend` on its tree: 249 suites, 2,742 cases, none failed or ignored, 634 s. `test.sh
clickhouse` was not run: the slice changes no file of the ClickHouse store, and of that store's legs only
`ClickHouseIndexCheckpointsTest` reads a file that the slice edits, in a case that is not defined there.

### What was built, and where

- **`main/.../EmbeddingSpaceChange.scala`** (new), the owner of the retargeting.
  - `retarget(c,profile)`: refuses a connection that is not READ COMMITTED (`internal`, `readCommitted`); step 1
    locks the selected owners' target rows (`selection` with `FOR UPDATE OF t`); step 2 locks their live sources
    (`sourcesLocked`); step 3 is one statement (`statement`). With no owner selected it locks and writes nothing.
  - `selection`: U7.R1's predicate as a statement of one parameter, apart from what the retargeting writes (the
    place the count's unit of 15.1 will read).
  - `Record` (a row of `ch_embedding_space_changes`), `Record.line` (U7.R8's text; the time is
    `java.time.Instant`'s ISO form), `Record.columns` and `Record.read`, `latest(c)`.
  - `superseded`: the code `embedding-space-superseded`.
- **`PostgresLifecycle.start`** calls `EmbeddingSpaceChange.retarget(c,declaration.profiles.preferred.profile)`
  after every user has a target and before the owners left on another space are counted, reads `latest(c)` in the
  same transaction, and tells that record's line after the lines of the decision once the whole start succeeded.
  "The deployment's profile" at the port is `declaration.profiles.preferred`.
- Comments: the first-phase list of `ArchiveLifecycle` (one point for the retargeting; a store without
  publications retargets nobody), the header of `PostgresLifecycle`, and `EmbeddingLedger.Settled` and `stranded`
  in `EmbeddingIdentity.scala` (what the second line counts now). The line's text is unchanged.
- `chronicle/scripts/fast-suites.txt`: `EmbeddingSpaceStartDummyTest`.

Test tree:

- **`ContractStore`** (`test/.../StoreAdapter.scala`) has five more members: `under(declared)` (D4), `register
  (declared)`, `run(job)`, `continuations`, `spaceChanges`. PostgreSQL: `PostgresStore.under` makes a second store on
  the same database with a pool of its own and makes its start; the stores of one case share
  `PostgresStore.Case` (the users to take back, the pools to close). Memory: `MemoryStore` has a private
  constructor over one `DummyArchive`; `under` starts that archive under the declaration and returns a store object
  of the declared configuration. ClickHouse: the five members are `NotBuilt`.
- **The memory model** (`test/.../ArchiveContract.scala`, `DummyArchive`): `catalog` is a variable, the profiles
  that the archive's process executes, set by `start` from the declaration (so `knownProfiles` is a method);
  `retarget(deployment)` is `EmbeddingSpaceChange.retarget` part for part; `continuations` and `spaceChanges`
  hold the two tables; a purge removes the continuation rows of the jobs it deletes; `register` writes the registry
  alone.
- **Suites.** `test/.../EmbeddingSpaceStartContract.scala`: the fixtures `EmbeddingSpaceCases` and the contract
  (8 cases, memory and PostgreSQL), with `EmbeddingSpaceStartDummyTest`. `EmbeddingSpaceStartPostgresTest` now
  extends the contract and has 8 cases of its own beside S1's 7. One case each was added to
  `ClaimOrderAuthorityTest`, `EmbeddingPartRetirementContract` (both stores), `ReindexCohortTest`,
  `OwnerProfileSwitchHttpTest`, `StagedGenerationTest`; `OwnerProfilePostgresTest`'s case of a restart was
  extended; three cases of `EmbeddingIdentityStartTest` were rewritten (D3, in the report).

### What differs from the plan, and from the specification's letter

1. **The statement** is `experiments/retarget.sql` with two changes. The owners that step 1 selected are its
   parameters (two aligned arrays, the CTE `x_moved`) and the deployment's profile is a CTE `n` of its registered
   row: no temporary table (D9). And the record's `INSERT` is the statement itself, not a CTE under a `SELECT` of
   counts: nothing in the server reads those counts, and the guard `EXISTS(SELECT 1 FROM moved)` is gone because
   the statement runs only when step 1 selected an owner.
2. **`retarget` checks the isolation level** (an addition): U7.R3's argument needs READ COMMITTED, and a caller
   that is no start could bring another level. `EmbeddingLedger.record` does the same.
3. **`RetryFailedJobsTest` is not extended.** It runs on a schema it writes by hand, without the tables a start
   needs. "A carried failure is one that 'Retry failed' selects, and no claim takes it before" is asserted in the
   contract's central case on both stores, through `ContractStore.retryFailed` (PostgreSQL:
   `RetryFailedJobs.preview` and `apply`).
4. **U7.R6's sentence on a pending switch is not what the code does.** A switch's selection from before a start
   that retargets the owner is refused `unavailable` ("incompatible embedding space for profile switch") while the
   owner's target is of the other space, because `OwnerProfileSwitch.plan`'s space check runs before the selection
   is compared; it is `conflict` after a return. The case in `OwnerProfileSwitchHttpTest` asserts both. A
   rebuild's preview is `conflict` as written. Told to the coordinator.
5. **U7.R3's case of a purge** (`ClaimOrderAuthorityTest`): the start waits for the purge at the table locks of
   its migrations, long before step 2. The case runs the purge's statements by hand and holds it before its
   commit. A purge held after its first statement would wait for `ch_jobs`, which the start holds from migration
   003 on, and PostgreSQL would end one of the two (the specification's 3.2). Mutation T10 (a tombstone's jobs are
   written) cannot be seen after a real purge, which deletes the jobs: it is held by a case of
   `EmbeddingSpaceStartPostgresTest` that marks two sources as tombstones by SQL and leaves their jobs.
6. **U7.R8's case of a start that fails in its last phase** deletes ledger row 17 and plants a trigger that fails
   its insertion: migration 017 runs in the last phase and records itself only there. The failure inside the first
   transaction (U7.R2) is a deferred constraint trigger on `ch_embedding_space_changes`. The runtime keeps no text
   of the database's error, so both cases assert the SQLSTATE `P0001`.
7. **Three sites that the plan's D3 named hold unchanged in S3**: `ClaimOrderMigrationTest` (its command's
   configuration is of another annotation model, so its start retargets nobody and U6's second line still counts
   3), `EmbeddingHoldTest` (the publication is still of the earlier space, so today's refusal stands until S6) and
   `OwnerProfilesTest`'s "restart retains owner targets" (same configuration; a part for U7.R1 was added to it).
8. **The memory model does not write** the branch of U7.R5 for a job without its claim-order values ("now and fresh
   where they are NULL"): the start's fill gives every unfinished job both values before the retargeting, in memory
   and on PostgreSQL. An unfinished job without them fails the memory start `internal`.
9. **N30 before the code** failed at its first assertion of the retargeting, not at the absence of a job, which
   holds trivially without a retargeting. Its own reason was seen by hand: with the fourth row's exception removed
   from the statement and from the memory model (mutation T15), N30 alone failed on both stores, at "no job under
   the deployment's profile".
10. **A leased job below its source's head is not the retargeting's** (added after the review of the group, from a
    reading of `chronicle/migrations/001.sql`, of the order of `PostgresLifecycle.start` and of
    `EmbeddingSpaceChange.statement`; no case was written for it). The last statement of `001.sql`, the first file
    that every start runs, ends every Queued or Running job of a revision below its source's head: Failed,
    `superseded-revision`, the fence one higher, no lease, the run it had. The retargeting comes later in the same
    transaction: its `ended` selects jobs that are Queued or Running, and its `closed` failed jobs at their source's
    head. So such a job keeps that error and its run, and is not counted in `jobsEnded`.
11. **What stays until the queued job has run, in `EmbeddingIdentityStartTest`** (D3; added after the review of the
    group). In the case of a start after the service's manifest changed, S3 no longer compared the stored vectors,
    and asked word search, and semantic and hybrid search, only once the queued job had published. No requirement
    changes those three assertions. They are back at a point before that job has run: the start that retargets is
    the fixture's `standby` (the server's own stages without workers: its `claims` stays 0, and the job's row is
    Queued with no attempt charged), and `serving` follows for the rest of the case. All three hold on `5ed4f60bb`.

    | Assertion before the group | As S3 and S5 left it | Now | Requirement |
    |---|---|---|---|
    | targets and vectors after the start as before it | the targets move; vectors not compared | the session's published generation and every stored vector, compared across the start | U7.R1 and U7.R3 for the targets; none changes what is published (U7.R6) |
    | Lexical answers 1 after the start | asked once the queued job had published | asked before that job has run, and after its publication as S5 has it | none (N19) |
    | Semantic and Hybrid refused `unavailable`, "visible publications or owner targets have an unknown or incompatible embedding profile" | `Right(1)` once the queued job had published | refused with that text before that job has run; `Right(1)` after its publication | none of S3 to S5 for the refusal (its new form is group 3's, U7.R19 to U7.R22); U7.R5 and U7.R16 for the answer after the publication |
    | the start's lines, the ledger, the registry and the owners' targets, read under `serving` | the same | the same assertions, read under `standby`, the start that retargets | U7.R1, U7.R3 and U7.R8, as in S3 |

### What the next slice must know

- **A process of another configuration.** `store.under(config)` starts the store under `config` and returns the
  store as that process has it. On PostgreSQL the store it was asked of stays a process of its own configuration
  (two pools, two catalogs). In memory the archive is one process at a time: after `under` every store object of
  the case reads the same archive, which executes the new profiles only. So ask the returned store for everything
  the new process does (claims, ingest, retries), and an earlier store object only for what a process of the
  earlier configuration still tries with a claim it holds. Each call on PostgreSQL opens a pool that is closed
  when the case ends.
- **A job of another space at a published head**, which every later suite needs: `val s2=store.under(
  EmbeddingSpaceCases.space(store.config,"space-2"))` after a session was published; the job is
  `EmbeddingSpaceCases.headJob(s2,session,s2.config.profile)`, and `ArchiveStateFixtures.claim(s2,owner)` claims
  under the new profile. `space` changes the embedding block's revision only, so every space of the fixtures has 3
  dimensions and the vectors of the publication fixtures fit. `annotated` gives another annotation identity.
- **The fixture's three users all target the first profile**, so such a start retargets all three (`owners=3`),
  also where a case uses one.
- **A second space without a retargeting**: `store.register(config)`.
- **The runs that a run continues in memory** are `DummyArchive.continuations` (private, keyed by job and run).
  S4's read needs them through `MemoryPublications.Archive`.
- **`MemorySearch` still takes the configured embedding space from the archive's first configuration**
  (`searchConfig`), not from the process's catalog. After `under` its `compatible` therefore answers for the first
  space. S6 changes that file and must derive the space from `searchCatalog.preferred.embedding`.
- **Until S5 a job that a start queued runs as an ordinary job** and asks the annotation model. The rewritten case
  of `EmbeddingIdentityStartTest` ("a start after the service's manifest changed…") lets the worker embed the
  session again and asserts that it publishes and that search answers; S5 should add there that no annotation
  request was sent. N30's "the session is waiting and refuses nobody" is S6's to add to the contract's N30 case,
  which leaves the session published under the other annotation identity with no job under the deployment's
  profile.
- **Every fixture start is a start that can retarget.** `Database.initialize()` and `PostgresAdapter.database`
  start the database under the case's configuration. A case that leaves owners on another registered profile of
  the fixture's annotation identity has them moved back by the next such start; D2's reset then removes the
  record. A suite that asserts a start's exact lines must expect the line of the latest record once one exists:
  `EmbeddingSpaceCases.changeLine(db,config,…)` builds it from the stored row's time.
- **The line's place**: after the lines of the decision (the adoption's, then U6's second line), last.
- **An order of suites that fails, and did before this slice.** `ClaimOrderMigrationTest`'s case T9 expects U6's
  second line to count 3 owners. Run in one database after `OwnerProfilePostgresTest` it finds 4: that suite's
  case of a restart declares a user through a `Database` of its own and not through the store, so the adapter does
  not take it back. Seen on the tree before the slice (`3c3a46d00`, the two suites by `testOnly` in that order)
  and on the slice's tree. In `test.sh backend` the suites of a group keep one order
  (`project/TestGroups.scala`), in which `ClaimOrderMigrationTest` came before `OwnerProfilePostgresTest` where
  the two shared a group (group 15 of the slice's final run), so the case passed there. A run of chosen suites on
  one cluster names `ClaimOrderMigrationTest` first. Not corrected here: it is no part of the slice.

### Open

- U7.R26, the measurement (D16): not part of these groups.
- The operator's texts (S8). The comments of `EmbeddingSpaceChange` cite the specification's 3.2 and 3.3 for the
  preconditions and for a start beside a serving process, not `docs/operations.md`, whose section does not exist
  yet.
- The specification's sentence in U7.R6 (point 4 above): the coordinator's to amend.
- `SearchIndexPostgresTest`'s case of a scope of 1,000 sessions timed out at its 30 s bound once, in the first
  `test.sh backend` of this slice (the run that showed which existing assertions the slice changes), while the
  host's load average was above 200: the suite took 111 s there, and 42 to 49 s in four earlier runs. Its suite
  passed alone afterwards (52 s) and in the final `test.sh backend`. The slice adds two statements to a start and
  nothing to what that case does between its starts. Whether the bound is too near the case's time on a loaded
  host was not examined.

## Group 2, slice S4: the read of a window's decision, at the port (U7.R9, U7.R10, U7.R11, U7.R12's first case, the rollback of U7.R31 at the port)

Author's task run `e086bc34`, 2026-12-05. Three commits: `d0042fd78` (finding 1 of group 1's review, before the
slice), `2c5839bfd` (the slice) and one more of cases (N4 against another generation of the source, N27 for a
superseded job, N29 at the published last window). The worker does not call the new reads yet: that is S5. Runs: at
the end of this section.

### Before the slice: finding 1 of group 1's review (`d0042fd78`)

`PublishedDecisions.decision(job,run,stage,window,part,inputHash)` makes the stored decision that a reference names,
and only from coordinates of the stage Annotation at part 0. `IndexCheckpoints.referenced` verifies through it, so a
reference at a decision's coordinates that names annotation work at another part is the `internal` fault of a
reference that does not name its accepted output. The memory model's `verified` has the same condition. Cases: the
reviewer's state by SQL in `PostgresIndexCheckpointsTest`; and in `IndexCheckpointsContract`, on both stores, the
same state reached through the port (work stored at part 1 under a content hash, which the lookup by content hash
takes, read back with a key that carries no content hash). All three answered before the correction
(`intercept[DomainError]`: "expected exception … but body evaluated successfully") and are refused after it.

Point 2 of the review's list (the form of `requireSearchIndex` after unit G1) was not done: G1 was not on the
campaign's line when S4 began. It passes to the author of S5.

### What was built, and where

- **The port** (`main/.../IndexCheckpoints.scala`). Two members of `IndexCheckpoints`, beside `windowWork`:
  - `windowDecision(claim,key,published): WindowDecision`, phase W's read of a decision. `key` is the decision's key
    (it carries the window's index and, since S2, the input); `published` is the caller's word that the window is of
    published content. The comment is the contract: the guard, the four steps, what a run holds, the chain.
  - `publishedContent(claim): Option[PublishedContent]`, what a job reads of its source's publication at the
    beginning of phase W (U7.R13).
  - Types: `WindowDecision` (`Accepted`, `Reused`, `Undecided`, `Unmatched(compared)`), `UnmatchedDecision`
    (`generation`, `governingVersion`, `stored: Held`, `verified: Matched`, `contentKey`) with the enums `Held`
    (`Own`, `Reference`, `Nothing`) and `Matched` (`Input`, `Named`, `Nothing`), and `PublishedContent`
    (`generation`, `revision`, `messages`).
  - In the companion: `decision(c,claim,key,published)`, the entry. It refuses a key that is no decision's
    (`internal`), asks `PublishedDecisions.secondSpace`, and where none is registered is `read` and `reuse`, which
    are not touched. `content(profile,input)` is the content hash of a decision, taken out of `annotation`.
    `verified(row)` and `rebuilding` are now `private[chronicle]`.
- **The rule** (`main/.../PublishedDecisions.scala`), all of it reached only where a second space is registered:
  `read` (the order of U7.R11), `publication` (the published generation and whether the job is of another space),
  `chain` and `whole` (U7.R9), `held` (U7.R10, ways (a) and (b), with what stood there instead when nothing is
  held), `publishedDecision` (the governing version), `continued` (the runs of U7.R30, a lazy walk, a primary-key
  read a link), `byContent` (step 4), `record` (the reference), and `published` (U7.R13's read, which is asked
  whatever is registered).
- `PostgresArchive.windowDecision` and `publishedContent` (`Database.scala`): each one transaction under
  `checkpointAuthority`, as `windowWork`.
- ClickHouse: both members raise `NotBuilt` in `storage/clickhouse/UnbuiltPorts.scala` (D5).
- The port's paragraph "What is kept" gained one sentence: a reference to a decision is kept as long as its job, since the
  new read follows the references of runs that have ended. Both stores already kept them.

Test tree:

- **The memory model** (`test/.../MemoryPublications.scala`): `decision`, `content`, `chain`, `held`; `candidates` is
  the ordered lookup by content hash, taken out of `reuse` and shared with step 4. A `Version` now keeps its job and
  the window at which its run's decisions begin; a generation that `storePublication` plants keeps its job and run
  (`unversioned`). `MemoryPublications.Archive` gained `identity(profile)` (the registered profiles of an annotation
  identity, each with its space) and `continued(job,run)`. `DummyArchive.windowDecision` and `publishedContent`.
- **The forwarding doubles** have the two members: `FailingArchive` (with `PortOperation.WindowDecision` and
  `PublishedContent`), `ForwardingArchive`, and the two of `PassageWorkerTest`.
- **`test/.../PublishedDecisionContract.scala`**: the fixtures `PublishedDecisionCases` and the contract (8 cases,
  memory and PostgreSQL), with `PublishedDecisionDummyTest` (in `scripts/fast-suites.txt`).
  **`PublishedDecisionPostgresTest.scala`**: the contract on PostgreSQL and 6 cases by SQL.
- `WindowReuseTest`: U7.R31's case at the port, twice (one profile; two profiles on one space). It keeps the
  lookup and the reference check of the release before as text (`releaseLookup`, `releaseCheck`).

### What differs from the plan, and from the specification's letter

1. **Step 4 is asked only for a key that carries a content hash.** A candidate of the claim's own profile is found
   by the key's content hash, as `windowWork` finds it; a candidate of another profile by `content(profile,input)`.
   For a key that `IndexCheckpoints.annotation` builds, which is the worker's only one, that is U7.R11's sentence.
   A key without a content hash, which only a test builds, is never reused, as the key's own comment says. Ruled
   as built; the specification says so since its section 14, B6 (`5a1e98cd9` on the campaign's line, not merged
   here).
2. **`verified=named`** (U7.R13's line) is: the reference's own input hash matches and the decision that it names
   is verified for the input by all three conditions of U7.R10, so what is left is the output. The specification's
   parenthesis could be read as "the named decision's hash matched", whatever job the decision is of. The two
   readings differ for one state that only a fixture writes: a reference to a decision of another session or
   annotation identity whose hash matches (N21), which reads `verified=input`. Ruled as built (section 14, B4).
3. **N25's state is not one that the ports make**, a difference from the plan, whose D11 lists it among those. A
   rebuild gives the job another run, and no row of `ch_run_continuations` has that run. On both stores the case
   shows that a rebuild's run takes nothing by the new read; the PostgreSQL case writes the row for the member's
   run by SQL (mutation M30 needs it). Accepted by the coordinator.
4. **N20's state is one that the ports make**, with a content hash that a case gives to two inputs (as S2's
   contract case does): the published run's lookup records a reference for the input to a decision of another
   input. So the memory model's way (b) verifies the named decision, and the both-stores case has that window; N20
   itself, with real windows and the publication's validation, is the PostgreSQL case by SQL.
5. **U7.R12's first case** (a job of another space reads its references) is asserted in the contract's lineage
   case and in two more, not in `IndexCheckpointsTest`.
6. **`publishedContent` answers None when the claim's revision does not continue the published one**, and for a
   rebuild's run. U7.R13 has the job read the generation and then decide; nothing that a caller does differs. The
   message count of the claim's own revision is the claim's (`claim.messages.count`); a legacy revision has none
   in `ch_revisions`.
7. **`windowWork`'s comment** keeps its paragraph on reuse: after ruling B1 the member does what it did. U7.R27's
   "in the place of the paragraph" became a paragraph beside it and one sentence that names the new read.
8. **The memory model does not write** (D11): the refusal of a chain that is not whole (every chain there is
   whole); conditions 1 and 2 of `verified` (S2's point 4 stands); the comparison of a named decision's output
   with the reference's (a checkpoint there never changes); a decision and a reference at one coordinate. A state
   of these kinds raises `IllegalStateException` there.
9. **Fail first.** No N case could be asked of the tree before the slice: the member did not exist. The N cases
   were run against the read without the rule's conditions (one patch over the built code, both stores:
   everything "verified", a reference followed unchecked, the latest version that holds anything, no wholeness, no
   comparison of the published profile, the content hash and a continued run before the published decision and
   for every window, no stop for a rebuild, candidates of any session and profile, an expected window without a
   decision `Undecided`). 15 of 20 cases failed, every N case among them; then the conditions, and all pass. Three
   states were added after the slice's first commit, when its cases were set against the mutations of 10.3: N4
   with a run of a generation that the published one replaced (M11 reads another generation's chain, and the first
   form of the case had no other generation), N27 with a superseded job, and N29 at the published last window of a
   head ahead of a lineage (the experiments' source `cut`). Each was seen to fail against its mutation by hand.
10. **A candidate of step 4 is a decision** (added after the review of the group; `PublishedDecisions.byContent`).
    The slice's statement selected accepted work of the stage Annotation at any part and took one of the claim's
    own profile without the test of `PublishedDecisions.decision`, so it could record a reference to work at
    another part: the rule of the release's lookup, carried into the new read. The statement now asks for part 0,
    and the memory model's step 4 does. `windowWork`, `reusable` and `reusableQuery` are not changed (ruling B1):
    where one embedding space is registered, and through `windowWork` in every state, such work, which no writer
    stores, is taken as the release takes it. The case is the contract's, on both stores: its state is written
    through the port with a key at part 1, as the contract's case of group 1's correction writes it, and not by SQL.
11. **Step 4 reads its candidates without their values** (added after the review; `byContent` and `valued`). The
    slice's statement returned the value of every candidate, and `Sql.rows` sets no fetch size and reads a result
    to its end: one decision's value for each run of the session that had accepted work under the content hash,
    where the release's lookup ends in `LIMIT 1`. The candidates are still walked, since one of another profile is
    passed over unless it is verified, but as rows of coordinates and hashes (job, run, window, input hash, content
    hash, the job's profile). The value of the candidate that is taken is read by its key in a second statement of
    the same transaction and checked against its output hash as before. The order of the candidates, the one that
    is taken, the reference and the answer are the slice's. A decision that the first statement selected and the
    second does not find is an `internal` fault: the unit holds the source's row from its authority check on, and
    a purge (`Auth.scala`: it marks the source's row before it deletes the source's jobs) and another run's
    `discardCheckpoints` (under its own authority check) wait for that row.

### What the next slice must know

- **The worker's two calls.** `publishedContent(claim)` once at the beginning of phase W of each attempt, then for
  each window `windowDecision(claim,key,published)` in the place of `windowWork` for a decision
  (`Windows.decision`; `windowWork` stays the read of an embedding part). A window is of published content when the
  read answered a `PublishedContent` and every fragment of the window has a `messagePosition` below its `messages`:
  that one function is S5's to write (the plan: a function of the value that the read answers), and it needs
  nothing else, since the read already answers None for a revision that does not continue the published one, for a
  publication of another annotation identity and for a rebuild's run. Whether the job is of another space the
  worker never asks: `Unmatched` comes back only for an expected window.
- **`Unmatched(compared)`** carries the line's last five fields. The words: `Held.Own`, `Reference`, `Nothing` are
  `own`, `reference`, `none`; `Matched.Input`, `Named`, `Nothing` are `input`, `named`, `none`. For a chain that
  is not whole the read answers `UnmatchedDecision(generation,None,Held.Nothing,Matched.Nothing,false)`, and the
  line prints `governingVersion=none stored=none verified=none` (ruled: the specification's section 14, B5). The
  answer gives no reason to print it otherwise.
- **`windowDecision` wants a decision's key**: stage Annotation, part 0, else `internal`. Where one space is
  registered it is `windowWork` for that key, and `published` is not read.
- **The doubles of D10.** Once the worker calls `publishedContent` first, a double that fails `windowWork` to fail
  "the worker's first read of a window" no longer fails the first unit of phase W. `FailingArchive` has the two
  operations already; `StoreFailureTest`'s lists of the worker's units do not name them yet.
- **Fixtures** (`PublishedDecisionCases`): `Session` (a session of owner `a` whose revisions each continue the one
  before; `next(store)` ingests the next under the process of `store` and claims its job), `lineage(store)` (a
  session that a worker published as three versions, with the inputs of its four windows and what governs each),
  `inputs(messages,label)` (the inputs of a revision's windows as phase W builds them; with a function in the
  label's place, a label for each window), `decisionOf(window,label)`, `value`, `input`, `plain`, `unmatched`. A job of another space at a published head is `lineage(s)`, then `s.under(space(s.config,…))`, then
  `ArchiveStateFixtures.claim`.
- **The N cases at the job** (N1, N2, N6 in `EmbeddingSpaceJobTest`): at the port they ask the read with another
  input than the stored row's. A worker computes the input from the session's text, so there the stored row must
  differ: by SQL in the PostgreSQL leg, or by the key by values.
- **U7.R31 at the worker** is S5's (the annotator is asked and nothing is recorded); the port's case is the
  pattern.
- **A difference between the stores that S4 found and did not touch**: for a generation without a lineage the
  PostgreSQL lookup by content hash ranks first what the published run accepted or took by reference; the memory
  model ranks nothing first there (`publishedLineage` is of lineage versions only). Only `storePublication` makes
  such a generation in memory, and no case of the two suites orders two candidates by it.

### Open

- The corrected form of `requireSearchIndex` (unit G1): S5's, when the coordinator says that G1 is on the line.
- The campaign's line holds the amendments B4 to B6 of the specification (`5a1e98cd9`); this branch has not merged
  them, so the copy of the specification here still has the earlier sentences.
- What a job of another space costs a window in statements (the guard, the run's own row and reference, the
  rebuild's membership, the publication, the chain, one or two reads of what the governing run holds, the insert):
  not measured; U7.R26 is open.
- `test.sh clickhouse` was not run: the slice adds two members that raise `NotBuilt` to that store, no case there
  calls them, and the one case added to `IndexCheckpointsContract` is not defined for a store without publications.
  The full `test.sh backend`, D6's measurement and the native acceptance are S5's.

### Runs

Each by `sbt testOnly` on one PostgreSQL cluster that the run made and removed, inside `nix develop .#chronicle`.

- The correction: `DummyIndexCheckpointsTest`, `PostgresIndexCheckpointsTest`. Before it 27 cases, 3 failed (the three
  new ones); after it 27 cases, none failed.
- The N cases against the read without the rule's conditions: `PublishedDecisionDummyTest` 7 cases, 5 failed;
  `PublishedDecisionPostgresTest` 13 cases, 10 failed.
- Two mutations by hand in one run, then reverted: a version governs from the window after its first (M6), and the
  guard as "another registered profile of the policy and descriptor" (M34, its second form). 14 of 50 cases failed
  in the four suites that were run: every case that takes a published decision, on both stores, U7.R31's case in
  its state of two profiles on one space, and S2's case of that state.
- On `2c5839bfd`: the six suites that the plan names (67 cases) and fourteen more that run the code which the
  slice shares with them (the memory and PostgreSQL legs of `EmbeddingPartRetirementContract`,
  `PublicationContract`, `StoreFailureContract`, `ContextWorkerRecoveryContract`, `EmbeddingSpaceStartContract`,
  `StorageMaintenanceContract` and of the passage worker's suite). 20 suites, 362 cases, none failed or ignored,
  232 s.
- Two more mutations by hand in one run, then reverted: the chain of the source's earliest generation in the
  published one's place (M11, PostgreSQL only: the memory model is given the published generation by its archive),
  and a continued run asked before the published decision (M24, its first form). 9 of 22 cases failed: on both
  stores the two cases of N29; on PostgreSQL also N4's case, the lineage and N10's three.
- The slice's end, on its last commit, which changes one test file after `2c5839bfd`: the six suites that the plan
  names (`PublishedDecisionDummyTest` 8, `PublishedDecisionPostgresTest` 14, `WindowReuseDummyTest` 6,
  `WindowReuseTest` 14, `DummyIndexCheckpointsTest` 11, `PostgresIndexCheckpointsTest` 16). 6 suites, 69 cases, none
  failed or ignored.

## Group 2, slice S5: the job, reuse or fail (U7.R13, U7.R14, U7.R16 to U7.R18, the job of U7.R30, the rollback of U7.R31 at the worker)

Author's task run `650f7851`, 2026-12-05. Before the slice, in commits of their own: the merge of the campaign's
line (`2273261ef`, no conflict; it brings unit G1's start gates and the specification's amendments B3 to B6) and the
form of `requireSearchIndex` after G1 (`cf34cd081`). The slice is `6b15b40b1`, `5ed4f60bb` (this section, a case's
assertion and a comment), the correction `f61e61acc` after the backend run, and the commit that completes this
section. With it a job that a start queued takes the published decisions and no longer asks the annotation model
for them. Runs: at the end of this section.

### Before the slice: the gate of the vector index after unit G1 (`cf34cd081`)

- `PostgresLifecycle.indexAndSize(c,index,table,size)` is G1's lookup in the start's own schema with the function
  that measures the table as a parameter; `indexAndHeap` is that with `pg_relation_size`, and `requireSearchIndex`
  asks with `pg_table_size`. The gate is asked a second time immediately before the statement that builds the index.
- **No lock is added** (G1's form for migration 038, not the one for 017). Observed with the statements of the
  migration files in psql on a cluster of the author's (PostgreSQL 18.7; `probe-locks.sh`, `probe-locks.out`): the
  gate's read of the size leaves no lock; `002.sql:12` (`CREATE INDEX IF NOT EXISTS ch_search_fts`, which every start
  runs) takes `ShareLock` on `ch_search_chunks`; `028_generation_lineage.sql:63` (`ALTER TABLE … ADD COLUMN IF NOT
  EXISTS ordinal`) takes `AccessExclusiveLock`; both are held to the end of the start's first transaction, where the
  build is. A `DROP INDEX CONCURRENTLY` beside a holder of that `ShareLock` waits (`ShareUpdateExclusiveLock`, not
  granted) and completes after the holder's commit.
- `pg_table_size` of a table without a row is one page (8,192 bytes: the index of its TOAST relation), where
  `pg_relation_size` is 0. So a start with a bound of 0 refuses an empty table that has no index: a case that wants
  a fresh schema to build gives a bound of at least a page.
- Cases, in `EmbeddingSpaceStartPostgresTest`, each seen to fail before the correction: G1's two of a search path of
  two archives (`Fixtures.ownSchema`), and one by the order of locks (the case holds `ch_jobs`, the start waits in
  migration 001, the case drops the index and lets go).
- A stated behaviour changes: a table that grows across the bound between the two asks is refused at the second.
  U7.R7's sentence "the start reads" is the coordinator's to amend.

### What was built, and where

- **The worker** (`main/.../Models.scala`). `indexWindows` reads `archive.publishedContent(claim)` once an attempt,
  after the first progress report and before the first window (the unit `publishedContent`), and gives each window's
  flag to `Windows.decision(key,window,state,index,published)`. `Windows.work(key,found)` decodes what a read
  found, as before, and is given the read: `ownPart(key)` for an embedding part (the unit `windowWork`) and
  `decided(key,index,published)` for a decision (the unit `windowDecision`). `decided` answers `Accepted` and
  `Reused` as `work` takes them and `Undecided` as nothing; for `Unmatched(compared)` it logs U7.R13's line (`window
  decision unmatched jobId=… fence=… windowOrdinal=… totalWindows=… publishedGeneration=… governingVersion=… stored=…
  verified=… contentKey=…`, level warn) and fails the window through the existing `failed(…,"annotation",0)`: stage
  Annotation, no reservation, no request. (The slice's first form had lifted the local `decoded` out of `work`; the
  correction `f61e61acc` put it back: see the runs.)
- **The value's function** (`main/.../IndexCheckpoints.scala`): `PublishedContent.covers(window)`, whether a window
  is of published content. `UnmatchedDecision.code` is `annotation-decision-unmatched`; the enums `Held` and
  `Matched` carry the words of the line (`word`).
- **`FailureRecord.terminal`** holds for the code, so both stores fail the job at once.
- The port's paragraph on failures says that accepted work is found again "by `windowWork` and `windowDecision`".
- **`StoredVector.parameterType` is removed**, as ruled for the end of S5: no statement reads it. The object's
  comment says that the type of a parameter's cast is no value of it. U7.R29's sentence is the coordinator's to
  amend.

Test tree:

- **`test/.../EmbeddingSpaceJobTest.scala`** (new): `EmbeddingSpaceJobCases` (`Lane`, a worker of a store's process
  that keeps the first message of every window that the annotation model was asked for, the embedding requests, the
  worker's lines, and for each window the claim and the flag that the worker gave the read; `failedUnmatched`, the
  job's record and its three lines in their order); `EmbeddingSpaceJobContract` (8 cases, memory and PostgreSQL,
  with `EmbeddingSpaceJobDummyTest` in `scripts/fast-suites.txt`); `EmbeddingSpaceJobTest`, the contract on
  PostgreSQL and 5 cases by SQL (N8 and N21, N20, N10 three times).
- One case or more in each of `WindowReuseTest` (U7.R31 at the worker, twice), `ReindexCohortTest` (N11),
  `EmbeddingPartRetirementContract` (N12; the case of S3 goes on to the jobs that take the kept decisions),
  `EmbeddingPartRetirementTest` (the two refusals of an embedding key with a second space registered),
  `VectorRetentionTest` (U7.R16, U7.R17), `IncrementalPublicationDifferentialTest` (U7.R16, with another number of
  dimensions), `FailureRecordTest`, `EmbeddingIdentityStartTest` (no annotation request).
- **The doubles of D10**: the 18 that override `windowWork` in `TransientRecordTest`, `TransientPublicationTest`,
  `ProviderHoldTest` and `PoolWiringTest` have `publishedContent` and `windowDecision` with the same body.
  `StoreFailureTest`: the list of an attempt's units is `…,Progress,PublishedContent,WindowDecision,
  ReserveAnnotation,CheckpointWrite,WindowWork,…`, and the four places that refused `WindowWork` as the worker's
  first read of a window refuse `WindowDecision` (and, in the list of the bounded repeats, `PublishedContent`).

### What differs from the plan, and from the specification's letter

1. **`publishedContent` is read after the attempt's first progress report**, not as the first unit of phase W:
   a store's failure there leaves what a failure of the first window's read left before the slice (the progress
   committed, no stage). The doubles of D10 rest on it.
2. **A refused `windowWork` is now the read of an embedding part**, and its failure is of the stage Embedding. So
   `StoreFailureTest` could not keep `WindowWork -> None` in its list of bounded repeats: the entry became
   `WindowDecision -> None` and `PublishedContent -> None`. No expected value changed. D10's "no assertion changes"
   holds for the values and not for which operation is refused.
3. **`Windows.work` is the code it was, with what its read found as a parameter.** Its local `decoded` must stay
   a local def of `work`: the `window failed` line names where a fault was raised (`origin=`), a case of
   `AnnotationContinuationContract`'s PostgreSQL legs pins `chronicle.Worker.decoded$1$$anonfun$2` for an accepted
   embedding part that does not decode, and no requirement of the unit changes that line. Whoever moves code of
   `Windows` runs those two suites.
4. **The line's level is warn**, and it is one line more than the two that D14 names: all three appear, in the
   order unmatched, `window failed`, `job failed`. The `window failed` line says `reason=unknown`, as it does for
   every failure that `failureDetails` does not name; that function was not touched.
5. **The cases of N1, N2 and N6 at the job** write the stored row through the port under a key made for another
   input, or with another profile id in its hash, and publish with `storePublication`: no SQL was needed for
   them. N8, N10, N20 and N21 are by SQL, PostgreSQL only (D11).
6. **N29's rebuild half** (a rebuild's member had decided a published window again) has no case of its own at the
   job: the owner's retry is the case. The two states differ in the row of `ch_reindex_members` for the run that the
   start ended, which neither the retargeting's statement nor the read of a run that a job continues reads (the
   reads ask that table for the claim's own run alone).
7. **U7.R14's "the chain of a session that changed twice"** and U7.R30's cases of two links and of a return are
   S7's, as the plan has them.
8. **U7.R16's case with other dimensions** (`IncrementalPublicationDifferentialTest`) starts a process of 4
   dimensions on the suite's database and takes back what it registered and built (the owners' targets, the
   registry, the index `ch_search_hnsw_d4`).
9. **Every attempt of every job has one unit more**, `publishedContent`, also where one embedding space is
   registered: U7.R13 has every job read its source's publication. It writes nothing (U7.R31's claim is of rows).
   What it costs an attempt was not measured (U7.R26 is open).
10. **Two existing assertions changed** (D3). `FailureRecordTest`, "the terminal codes are…": the list of the codes
    for which `FailureRecord.terminal` holds was the three of the annotation ledger and the budget's, and has
    `annotation-decision-unmatched` as a fifth (U7.R13: the code is terminal). `StoreFailureTest`: point 2 above
    (U7.R11 as amended by B1: the worker reads a decision by the decision's read).
11. **What a job holds in memory for step 4** (added after the review of the group, for the paragraph that ruling
    D6 asks for; this log has no such paragraph at `5ed4f60bb`). For one window that reaches the lookup by content
    hash, the read holds the content hash of the window's input under each registered profile of the annotation
    identity; for each candidate one row of two ids, a window's index, two hashes and a profile id; and one
    decision's value, the one that it answers. As the slice built it, the read held the value of every candidate.
    Nothing of the lookup is kept from one window to the next.

### What the next slice must know

- **A worker of a process**: `new EmbeddingSpaceJobCases.Lane(store,label)`; `once()` and `drained()` answer what
  the models were asked; `published(job)` the flags; `claim(job)` the claim; `lines(job)` the log.
- **A job that failed `annotation-decision-unmatched`** for S6's cases of a waiting session (N16): the second case
  of `EmbeddingSpaceJobContract` makes nine, each by a few lines (its local `scene` and `later` show how: a session
  whose published run holds, at its one window, a decision for another input, a reference, or nothing). The owner
  reads the failure in the status read (`SessionReads.statuses`: the code and the stage), which that case asserts.
- **A double that fails or observes the worker's first read of a window** overrides three members with one body:
  `publishedContent` (the first that the worker calls), `windowDecision`, and `windowWork` (now the read of an
  embedding part, inside the stage Embedding).
- **A session embedded again** (S6's `embedded`): the first case of the contract.
- **`MemorySearch` still takes its space from the first configuration** (S3's note): S6's.
- The memory model needed no change in S5: its `fail` asks `FailureRecord`, and its two reads are S4's.

### Open

- U7.R26, the measurement (D16).
- The specification's sentences that this section names for the coordinator: U7.R7 ("the start reads": twice),
  U7.R29 (the type of a parameter's cast is no member of `StoredVector`).
- The runs of the group's end on its final head (`test.sh backend`, the native build, the acceptance, one heap
  run): another author's, after the corrections of the review of group 2 are merged (the runs below say why).
- `test.sh clickhouse` was not run: the slice changes no file of that store; its legs of `StoreFailureContract`
  and `WindowReuseContract` compile the changed contract files and define no case that the slice touches (their
  cases need publications). Group 3 runs it.
- The difference between the stores that S4 found (for a generation without a lineage PostgreSQL ranks first what
  the published run accepted, the memory model does not) is not met by a case of this slice: none has two
  candidates of one content hash under a generation without a lineage.

### Runs

Each by `sbt testOnly` on one PostgreSQL cluster that the run made and removed, inside `nix develop .#chronicle`;
outputs in the author's scratch directory (`/tmp/em-u7-s5.awb5Ah`).

- After the merge (`2273261ef`): the gates' and the start's suites and S4's six (`EmbeddingSpaceStartPostgresTest`,
  `EmbeddingSpaceStartDummyTest`, `EpochSchemaTest`, `EmbeddingPartRetirementTest`, `NativeResourcesTest`,
  `EmbeddingIdentityStartTest`, the legs of `PublishedDecisionContract`, `WindowReuseContract` and
  `IndexCheckpointsContract`). 12 suites, 169 cases, none failed.
- The gate. Before the correction `EmbeddingSpaceStartPostgresTest`: 26 cases, 3 failed, the three new ones (built
  inline; refused at the first ask; built inline). After it, with `EpochSchemaTest`, `EmbeddingPartRetirementTest`,
  `EmbeddingIdentityStartTest`, `EmbeddingSpaceStartDummyTest` and `NativeResourcesTest`: 6 suites, 103 cases, none
  failed.
- The slice's new suite on the tree before the worker's change (the port's members, the code and the terminal rule in
  place, `Models.scala` as S4 left it): `EmbeddingSpaceJobDummyTest` 8 of 8 and `EmbeddingSpaceJobTest` 13 of 13
  failed. In every case that forbids a request the annotation model had been asked for every window and the jobs had
  completed; the two cases that forbid none (another epoch, N7) failed where the worker had said nothing of a window.
  N11 and N12 describe what the tree before the slice does as well and were not seen to fail; nor was U7.R31's case
  at the worker, which must hold before and after.
- With the worker's change, in three runs: the new suite's two legs, the six suites that the slice extends
  (`ReindexCohortTest`, both legs of `EmbeddingPartRetirementContract`, `IncrementalPublicationDifferentialTest`,
  `VectorRetentionTest`, `WindowReuseTest` and its memory leg, `FailureRecordTest`), `EmbeddingIdentityStartTest`,
  the suites of D10's doubles and lists (both legs of `StoreFailureContract`, `TransientRecordContract` and
  `ProviderHoldContract`, `TransientPublicationTest`, `PoolWiringTest`) and the legs of `PublishedDecisionContract`
  and `IndexCheckpointsContract`: 23 suites. Two cases failed in the second run and passed after a correction of the
  case: the expected format label of a root in the new case of `IncrementalPublicationDifferentialTest` (the case
  was wrong), and `FailureRecordTest`'s list of the terminal codes (point 10 above).
- Three mutations by hand in one run, then reverted: `covers` with `<=` (M16), `terminal` without the code (M18),
  and on PostgreSQL `publicationParent` without its condition on the profile (M20). 16 of 65 cases failed in the
  five suites that were run: in the memory leg the two cases that the first two must fail; in the PostgreSQL leg ten;
  `FailureRecordTest`'s two; the case of U7.R16 in `VectorRetentionTest` and in
  `IncrementalPublicationDifferentialTest`.

- The three runs of the slice's end, on the coordinator's word, one after another (the 1-minute load at the start
  and at the end of each is given).
  - **D6's measurement** (`measure-index-heap.sh 25:768 145:768`) on the native server built from `6b15b40b1`
    (`nix build .#chronicle.nativeArtifact`, 166 s): exit 0, 18 of 18 assertions ok, 577 s, load 11.4 and 22.5. Its
    figures and its second run: the next heading.
  - **The native indexing-recovery acceptance** (`chronicle/tests/indexing-recovery.test.ts`) against the same
    artifact: exit 0, 1 of 1 passed, 18.9 s, load 26.6 and 28.2.
  - **`test.sh backend` on `5ed4f60bb`: failed.** 253 suites, 2,808 cases, 2 failed, none ignored, 508 s, load 22.9
    and 28.8. The two are one existing case that the slice did not touch, in `AnnotationContinuationTest` and in
    `ClaimOrderAnnotationContinuationTest` ("SWITCH off: the warnings of the whole-window path's other failures are
    the pool tip's, origin included"), and not by a time bound. The `window failed` line of an accepted embedding
    part that does not decode read `origin=chronicle.Worker.chronicle$Worker$Windows$$_$decoded$$anonfun$2`, where
    the case pins `origin=chronicle.Worker.decoded$1$$anonfun$2`. Cause: the slice had lifted the local `decoded`
    out of `Windows.work`. Correction `f61e61acc`: the case as it is, the code back (point 3 above).
- After the correction (`f61e61acc`), in two runs: the two suites that had failed (34 cases each, none failed), their
  memory legs, and the suites of the slice as listed above but for the two legs of `IndexCheckpointsContract`: 25
  suites, 546 cases, none failed. **No `test.sh backend` has passed on the slice's head**: the one run failed as
  said, and the 251 other suites of that run were not run again after the correction.
- **Not made by this author, by the coordinator's word:** a second `test.sh backend`, a native build of the
  corrected head, and the acceptance on it. The group's head is not final: the corrections after the review of
  group 2 are made by another author on `agent/em-u7-g2c`, from `5ed4f60bb`, and those runs with one heap run are
  made once on the merged head. **The artifact that was measured and accepted is that of `6b15b40b1`**: the head
  differs from it in main sources by one sentence of a comment (`IndexCheckpoints.scala`, in `5ed4f60bb`) and by the
  restored local `decoded` (`Models.scala`, `f61e61acc`).

### D6: the heap measurement, and what a job of another space holds in memory

**The rule, as the coordinator amended it** on 2026-12-05, after the first run's figures had been seen and before
the second run was made. D6's sentence ("more retained memory than the record: stop") has no tolerance, and one run
of a head cannot tell a difference from the spread between two runs. What D6 guards is retention by window (a key
that keeps its input, held beyond its window). It is judged by two things: the fitted growth a window on the
session with the most windows; and whether the head's peak exceeds group 1's by more than two runs of one binary
differ from each other. For the second the measurement is made once more on the same artifact, unchanged, when the
1-minute load is below 50. The condition holds if the larger session's growth a window is none in both runs and the
25 MB session's peak in the two runs differs by about as much as it differs from group 1's. A second run that reads
higher again by a megabyte or more on both sessions is a finding. No third run either way.

Both runs of this slice are on the artifact of `6b15b40b1`; each: exit 0, 18 of 18 assertions ok, no probe answer
slower than 1 s. The first: 22:23 to 22:33 UTC, 577 s, load 11.4 at its start and 22.5 at its end. The second: 23:04
to 23:17 UTC, 798 s, load 48.7 at its start and 169.8 at its end (another session's work began during its larger
session, whose job took 556 s where the first run's took 388 s).

| Run | Session | Windows | Pieces | Peak live in job | Fitted growth a window | A piece | Job heap / E | Probe, max |
|---|---|---|---|---|---|---|---|---|
| group 1, `81db94dae` | 25 MB, 768 d | 131 | 8,191 | 21.75 MiB | −0.001 MiB | −16 B | 0.083 | not in its report |
| S5, first | 25 MB, 768 d | 131 | 8,191 | 22.75 MiB | +0.0063 MiB (16 points) | +106 B | 0.089 | 153 ms |
| S5, second | 25 MB, 768 d | 131 | 8,191 | 21.25 MiB | −0.0038 MiB (16 points) | −64 B | 0.075 | 155 ms |
| group 1, `81db94dae` | 145 MB, 768 d | 738 | 46,544 | 27.7 MiB | −0.0004 MiB | −7 B | 0.02 | not in its report |
| S5, first | 145 MB, 768 d | 738 | 46,544 | 26.63 MiB | −0.0 MiB (90 points) | −1 B | 0.02 | 483 ms |
| S5, second | 145 MB, 768 d | 738 | 46,544 | 28.41 MiB | −0.0002 MiB (91 points) | −3 B | 0.021 | 400 ms |

By the rule: the larger session's fitted growth a window is none in both runs. The 25 MB session's peak differs
between the two runs of the one binary by 1.50 MiB (22.75 and 21.25), and the first run's differs from group 1's by
1.00 MiB (the second run's by −0.50 MiB): the spread of the measurement is larger than the difference that was
seen. On the larger session the two runs differ by 1.78 MiB and stand 1.07 MiB below and 0.71 MiB above group 1's.
The second run does not read higher by a megabyte or more on both sessions (−0.50 MiB and +0.71 MiB against group
1's), so by the rule there is no finding. The measurement that counts for the group is the one on its final head.

**What a job of another space holds beyond an ordinary job**, from the code (the script indexes new sessions and
runs no such job). Compared with a job that publishes a root of the same windows:

- for the attempt, one `PublishedContent`: a generation's id and two numbers;
- inside the unit of each window's read (`PostgresArchive.windowDecision`, one transaction) and gone when it
  returns: the rows of the published generation's chain, one small record a version of the lineage up to the
  published one, read again for each window (`PublishedDecisions.chain`); one stored decision at a time for each
  source that is asked (the governing version's row, or the row that its reference names; for a window beyond the
  publication each run that the job continues in turn); then the candidates of the content hash, whose rows the
  JDBC driver holds together while they are tried in their order, where the lookup of the release before fetched
  one row (`byContent` has no `LIMIT`; the reviewer of group 2 found this, and its correction is not this slice's);
- one more serialisation of the window's input for each input hash that is computed again: one for a row of the
  holding run's own, two for a reference, one for each other registered profile of the annotation identity where
  the content hash is asked, and at the publication one for each reference that is read by the second way of
  U7.R12;
- the key's input (D6) is the value that the loop builds for the window anyway, not a copy.

Nothing of this grows with the windows or the pieces of the job. The chain's rows grow with the versions of the
published lineage, which is the number of appends that were published incrementally.
## Group 2: corrections after the review of the group (its findings B1 to B3, and what was taken of the rest)

Author's task run `9ac87b82`, 2026-12-05, on the branch `agent/em-u7-g2c` from `5ed4f60bb`. The review is
`evidence/U7/review-group2-1.md`, with the coordinator's classification beside it. Commits: `116a89c15` (B1 and B2),
`aaeabd11b` (B3), `c80b1ed16` (the reservations and the restart), and the one that holds this section. What they
change of the slices is said where a reader of a slice looks for it: S3's points 10 and 11, S4's points 10 and 11,
S5's point 11.

### What was built, and where

- **Main**: `PublishedDecisions.byContent` and `valued`; the sentence on step 4 in the comment of
  `IndexCheckpoints.windowDecision`. **The memory model**: step 4 of `MemoryPublications.decision`.
- **`PublishedDecisionContract`**, on both stores: accepted work at part 1 under the input hash and the content hash
  of a window's input is no candidate of step 4; the window is undecided, or takes the next candidate.
- **`PublishedDecisionPostgresTest`**: of five candidates of one content hash the published run's second is taken,
  after its first, which is not verified, and before a newer revision's. What the unit read is observed by the
  suite's own means: `Answers`, the logins of a pool (`Database.withFactory`) that keep, for each query, the labels
  of its result's columns and the rows read of it. So the statement of the candidates is not exposed as
  `reusableQuery` is.
- **`EmbeddingIdentityStartTest`**: S3's point 11.
- **`EmbeddingSpaceJobContract`**, on both stores: the case of the matched windows and the case of the unmatched
  ones, with its retry, assert that the store holds no reservation of an annotation attempt for the job
  (`ContractStore.evidence`); and a case of a worker that stopped in the middle of phase W: a run that recorded its
  reference to the published decision of window 0 is claimed again, and the next worker reads that reference as
  the run's accepted work (`reusedDecisions=1` of two windows), takes window 1 from the publication and sends no
  annotation request.

### What failed first

- Part 1 as a candidate, on `5ed4f60bb`, both stores: the read answered `Reused` with the work at part 1 for both
  windows of the case.
- The values of the candidates, on `5ed4f60bb`: the answer and the reference were the expected ones, and the unit
  had read five rows with a value; one after the correction.
- The three assertions of `EmbeddingIdentityStartTest` were not expected to fail and did not: they hold on
  `5ed4f60bb`.
- The reservations: against a scratch edit of `Windows.decided` that reserves an attempt for a decision taken from
  another run and for an unmatched window, and uses neither, the two cases failed at the new assertion on both
  stores (4 reservations; 1), after every earlier assertion of theirs had passed; so did the case of the restart.
  The edit was not committed.
- The case of the restart is a case of what the slice built: it passed on `5ed4f60bb`.

### Runs

Each by `sbt testOnly` inside `nix develop .#chronicle`. The first two runs: on one cluster that the run made and
removed. The last: each PostgreSQL suite in a run of its own on a cluster of its own, the memory legs in one run.

- The new cases on `5ed4f60bb`: `PublishedDecisionDummyTest` 9 cases, 1 failed; `PublishedDecisionPostgresTest` 16,
  2 failed; `EmbeddingSpaceJobDummyTest` 9, `EmbeddingSpaceJobTest` 14 and `EmbeddingIdentityStartTest` 15, none
  failed.
- The scratch edit: `EmbeddingSpaceJobDummyTest` 9 cases, 3 failed; `EmbeddingSpaceJobTest` 14, 3 failed.
- On `c80b1ed16`: `PublishedDecisionDummyTest` 9, `EmbeddingSpaceJobDummyTest` 9, `WindowReuseDummyTest` 6,
  `DummyIndexCheckpointsTest` 11, `EmbeddingPartRetirementDummyTest` 24, `PublishedDecisionPostgresTest` 16,
  `EmbeddingSpaceJobTest` 14, `EmbeddingIdentityStartTest` 15, `WindowReuseTest` 16, `PostgresIndexCheckpointsTest`
  16, `ReindexCohortTest` 10, `VectorRetentionTest` 30, `EmbeddingPartRetirementTest` 47. 13 suites, 223 cases,
  none failed or ignored. No whole-backend run, no `test.sh clickhouse`, no heap measurement and no native
  acceptance were made for the corrections.

## Group 2: the final runs on the merged head

Author's task run of 2026-12-05 and 2026-12-06 (UTC), in the worktree of `agent/em-u7-g2c` at **`709308e32`**: the
unit's branch with the corrections after the review of the group, slice S5's correction `f61e61acc`, and the
campaign's line (local `main` with this campaign's landing 8). Four runs, one after another and nothing of the
author's beside them; the 1-minute load is given at the start and at the end of each. Outputs:
`/tmp/em-u7-g2f.KM0soP`.

| Run | From, to (UTC) | Load | Result |
|---|---|---|---|
| `nix build .#chronicle.nativeArtifact`, at nice 10 | 23:54:38 to 23:57:14, 156 s | 57.21, 43.70 | exit 0; `/nix/store/s89qn4j3xg0s4115n9xi56dlriklzinl-chronicle-native-development-artifact-0.1.0` |
| D6's measurement, `measure-index-heap.sh 25:768 145:768`, on that artifact, once | 23:57:38 to 00:07:15, 577 s | 37.07, 17.89 | exit 0; 18 of 18 assertions ok; no probe answer of 1 s or more |
| the native indexing-recovery acceptance (`chronicle/tests/indexing-recovery.test.ts`) on that artifact | 00:07:35 to 00:07:55, 19 s | 17.28, 20.08 | exit 0; 1 of 1 passed |
| `chronicle/scripts/test.sh backend` | 00:08:09 to 00:16:24, 495 s | 21.33, 38.17 | PASS: 16 groups, 255 suites, 2,833 cases, none failed or ignored |

**The heap measurement**, as two more rows of D6's table (above, under slice S5):

| Run | Session | Windows | Pieces | Peak live in job | Fitted growth a window | A piece | Job heap / E | Probe, max |
|---|---|---|---|---|---|---|---|---|
| final, `709308e32` | 25 MB, 768 d | 131 | 8,191 | 24.25 MiB | −0.0011 MiB (16 points) | −18 B | 0.092 | 170 ms |
| final, `709308e32` | 145 MB, 768 d | 738 | 46,544 | 25.63 MiB | −0.0002 MiB (90 points) | −4 B | 0.018 | 459 ms |

The rule, written by the coordinator before the run (ruling D6 as amended): the measurement holds if the script
exits 0 with all its assertions, the 145 MB session's fitted growth a window is at most 0.001 MiB in magnitude, and
neither session's peak is more than 1.78 MiB (the largest difference between two runs of one binary) above the
highest of the three earlier runs for that session: at most 24.53 MiB for the 25 MB session and 30.19 MiB for the
145 MB session. Otherwise it is a finding; one repeat only if the load was above 100 at the run's end.

**Outcome: it holds.** Exit 0 with 18 of 18 assertions. The 145 MB session's fitted growth a window is −0.0002 MiB.
Its peak, 25.63 MiB, is below all three earlier runs (27.7, 26.63, 28.41). The 25 MB session's peak, 24.25 MiB, is
the highest of the four runs: 1.50 MiB above the highest earlier one (22.75) and 0.28 MiB under the bound. The idle
live heap before that session's ingest was 7.51 MiB in this run and 6.51 MiB in slice S5's first run (read from that
run's output); before the 145 MB session's, 6.76 and 6.51 MiB. No repeat was made: the load at the run's end was
17.89.

What the corrections changed in the lookup by content hash (S5's point 11) is not in these figures either way: the
script indexes new sessions with one embedding space registered, so none of its windows reaches that lookup.

Nothing failed in the four runs. No PostgreSQL of these runs was left running, and the measurement's directory
under `/tmp` was removed at its end.

## Group 3, slice S6: search while the archive is embedded again (U7.R19 to U7.R23)

Author's task run `874f0e9a`, 2026-12-06. Before the slice: the merge of `agent/em-u7-g2c` (`58186af45`: the section
above, and no code). The slice is `d0bc66d39` and the commit that holds this section, which also has one line of the
memory model and one assertion (point 12). With it a reader is refused semantic and hybrid search only while a
session of its own view is still to be embedded again, the refusal says how far the change is for that reader, and
`SearchIndex` answers the three counts. Runs: at the end of this section.

### What was built, and where

- **`main/.../IndexProfiles.scala`.** `visible(c,reader,archive,deployment)` is the statement of U7.R19, the reference
  form `experiments/refusal.sql` with JDBC parameters where that has psql variables (eight, in the text's order: the
  deployment's space four times, its profile, the reader three times). It answers `Visible(unknown,progress)`.
  `semantic` takes the deployment's profile, an `IndexProfile`, where it took the embedding space: the statement
  needs the profile, and the space is that profile's. Its first two checks and the check of the configured space
  are as they were; the third check is two: `unknown` refuses with today's text, then `pending` above 0 with
  `Application.embeddingChange(embedded,pending)`.
- **`main/.../Search.scala`.** `SearchIndex.embeddingProgress(reader): EmbeddingProgress` (U7.R23) with its contract
  in the port's comment, and `EmbeddingProgress(embedded,pending,waiting)`; the sentence of `search` on the refusals
  is the rule of U7.R19 and U7.R20. `PostgresSearch.embeddingProgress` is one `IndexedRead.transaction`:
  `OwnerTargets.enabled` (`unauthorized`, "owner disabled", as a search), then `IndexProfiles.visible`.
- **`main/.../Application.scala`.** `embeddingChange(embedded,pending)`, the detail of U7.R22, beside `embeddingHeld`.
- **`main/.../ArchiveIndex.scala`.** The call, and the one sentence of the port's comment that said an expression
  fails "for a profile of another embedding space".
- **`chronicle/eval/relevance/SearchDiagnostics.scala`** (no part of the build): the call. Compiled once on demand
  (`set Compile / unmanagedSources += …`, `Compile / compile`): exit 0.
- No statement of U7.R21 changes, and no file of the ClickHouse store: `SearchIndex` has no implementation there.

Test tree:

- **The memory model** (`test/.../MemorySearch.scala`): `registeredSpace(profile)`, which `DummyArchive` answers from
  its registry; `deployment`, the preferred profile of the process's catalog (S3's note: the space is no longer the
  first configuration's); `compatible` is "registered on the deployment's space"; `visible`, `semantic` and
  `embeddingProgress` as on PostgreSQL; the check of the reader's own target asks the registry (point 12).
- **`test/.../EmbeddingSpaceSearchContract.scala`** (new): `EmbeddingSpaceSearchCases` (the word and the vector of a
  case, `Route`, `Reach`, `Seen`, the refusal's two texts) and the contract, 7 cases on the memory search and on
  PostgreSQL, with `EmbeddingSpaceSearchDummyTest` (in `scripts/fast-suites.txt`). A case's `asked(store,reader,seen,
  clue)` asks at one moment by every route of `routes(store)`, by the lexical mode of the search and of the archive
  (N19), and the three counts.
- **`test/.../EmbeddingSpaceSearchPostgresTest.scala`** (new): the contract, each case also by the MCP tool
  `search_sessions` (semantic and hybrid, without a scope and under one, through an `Application` over the store) and
  by the hybrid search's statement for many matches; and 3 cases of its own: a published generation of a profile
  that is not registered (N18, by SQL); N17 where the first pass of the index comes back short; the refusal on the
  server's wires (the WebSocket's `Search`, `ScopedSearch` and `ArchiveSearch`, and the MCP tool over HTTP).
- `ArchiveSearchTest`: one case, the table of 6.3 for the archive search with a negated operand and the evidence of
  a waiting row. `EmbeddingSpaceStartContract`'s N30 case: the session waits and refuses nobody (S3's note).
  `OwnerProfilePostgresTest`, `EmbeddingHoldTest`, `EmbeddingIdentityStartTest`: D3, below.

### What differs from the plan, and from the specification's letter

1. **Two files beyond the plan's list**: `ArchiveIndex.scala` and the evaluation tool's entry point, both for
   `semantic`'s parameter (the first also for its comment's sentence).
2. **The read of U7.R23 is refused `unauthorized` and for nothing else** (ruling D13): it makes neither the check of
   the reader's own target nor that of the configured space, and it answers whatever `unknown` is. It charges
   nothing and takes no budget: no operation delivers it yet.
3. **Where both hold, `unknown` is told before `pending`**: the specification names the two refusals and no order.
   N18 holds it (today's text while another session is pending).
4. **A session whose owner's target is no registered profile is not pending**, by the statement (`t.profile` must
   be the deployment's): N18's case reads the counts 1, 1, 1 after one of two pending sessions' owners is given
   such a target. The read answers them although a search is refused for `unknown`.
5. **The MCP tool, the WebSocket and the archive search's operation are PostgreSQL's cases**: `Application` takes
   the PostgreSQL archive and database. The contract's `routes` is a member that the PostgreSQL suite extends, so
   every case of the contract asks by the tool there. The memory leg asks the two ports.
6. **N16's states are made by the ports**: a job failed `annotation-decision-unmatched` is the claim failed with
   that code (`FailureRecord.terminal` fails it at once), not a worker's run; the sessions are published by the
   port with a vector of the case's choice, which a worker's publication does not give. N28's second half runs a
   worker (`EmbeddingSpaceJobCases.Lane`): no annotation request, four embedding parts.
7. **N16's negated operands and the evidence are `ArchiveSearchTest`'s alone** (PostgreSQL), as the specification
   names the suite; the contract has the three positive archive routes on both stores.
8. **The archive's exact leg is reached only after a short first pass**, so N17 in a small store never runs it
   (mutation S10 on that leg changed nothing there). The PostgreSQL suite has a case with two hidden sessions of
   `CandidatePolicy.efSearch` pieces each, as `SemanticLegBudgetTest` sizes them, a first pass of one batch
   (`SemanticLegBudget(1,…)`), and both budgets: without a second pass the leg is refused as incomplete (so the
   first pass is short), with the exact ranking it holds the embedded session alone.
9. **Fail first.** On the tree before the code (`58186af45` with the two suites, six cases each): 12 of 12 failed,
   each at its first assertion after the start, with the refusal of the release before ("visible publications or
   owner targets have an unknown or incompatible embedding profile") where the case expects the change's two
   numbers (N13, N14, N28, N18) or an answer (N16, N17). N15, N19 and what each route answers of a waiting session
   stand behind those assertions and could not be seen to fail there; they were seen against the mutations of
   10.3, by hand, each on the committed code and then put back (the runs).
10. **D3, the changed assertions** (four; each expected the refusal of the release before):

    | Case | Before | After | Requirement |
    |---|---|---|---|
    | `EmbeddingHoldTest`, "a process that serves without workers holds too…", the process started again | Semantic and Hybrid: `unavailable`, "visible publications or owner targets have an unknown or incompatible embedding profile" | `unavailable`, "semantic and hybrid search are refused while the archive is embedded again after a change of the embedding model: 0 of 1 sessions that you can read are embedded; word search is not affected" | U7.R19, U7.R22 |
    | `EmbeddingIdentityStartTest`, "a start after the service's manifest changed…", before the queued job has run | the same | the same | U7.R19, U7.R22 |
    | `OwnerProfilePostgresTest`, "…incompatible published profiles are explicit availability failures", a generation of a registered profile of another space of the same annotation identity | `search` and `searchLegacy` refused `unavailable` | both answer, total 0; `embeddingProgress` is 0, 0, 1 | U7.R19, U7.R20 |
    | the same case, a generation of a registered profile on a v1 space | the same | the same | U7.R19, U7.R20 |

    The titles of the cases of `EmbeddingIdentityStartTest` and `OwnerProfilePostgresTest` say what they assert
    now. In `OwnerProfilePostgresTest` the fixture also gives
    the session's search rows the profile of its generation in those two states (it changed `ch_generations`
    alone): with the reader no longer refused, the total would otherwise be of rows that no publication writes.
    Its states of a profile that is not registered and of a retired policy are refused as before, unchanged.
11. **A title that says more than its case asserts.** `SearchIndexContract`, "a semantic leg needs every profile of
    the reader's corpus in the configured embedding space…": every profile of the case is one that is not
    registered, so its assertions hold unchanged, and under U7.R20 a registered profile of another space refuses
    nobody. Not renamed (`survey-chronicle.md` cites it).
12. **The memory search's check of the reader's own target asks the registry**, as `OwnerTargets.read` does on
    PostgreSQL; it asked the process's catalog ("a profile that this process executes"), which was the same set
    until a store could start under another configuration (S3). So the owner of another annotation identity, whose
    own target is a registered profile of another space, is answered on both stores (U7.R20): N16's case asks as
    that owner. Seen to fail first: with the check as it was, that assertion alone failed in the memory leg
    (`unavailable`, "index profile has no verified descriptor"). U7.R27 names the third check alone; this is the
    second. Still the first configuration's in the memory search: the dimensions of a query and of a piece
    (`searchConfig`); every space of the memory legs' fixtures has 3.
13. **The README's leg tables** have no row for the new contract (memory 7, PostgreSQL 10): made again in S8 (D5).

### What the next slice must know

- **A moment of a case**: `asked(store,reader,Seen(embedded,pending,waiting,unpublished),clue)`; every session of a
  case holds the word `topic`. `published(store,owner,name,vector)` publishes a session by the port under the
  store's process; `publish(store,claim,vector)` embeds a claimed one again; `claimed(store,owner)` is every job
  the owner's process can claim. A suite of a store with more routes overrides `routes`.
- **The counts after a start**: `store.search.embeddingProgress(reader)`, on both stores; S7's sequences (a third
  space, a return) can assert them. After `under` the memory search answers for the process's space.
- **S8's texts**: the refusal is `Application.embeddingChange`; what a reader is refused for and what the read
  counts are in the comments of `SearchIndex.search` and `SearchIndex.embeddingProgress`.
- **The runner's groups.** Two more suites move 157 of the 245 suites that share a group. By the rule of
  `project/TestGroups.scala` over `Test / definedTestNames`, which reproduces the 16 groups of the last backend run
  with their order, `OwnerProfilePostgresTest` (the leaked user) now shares a group with 40 other suites, 22 after
  it, `EmbeddingSpaceJobTest` and `ArchiveLifecyclePostgresTest` among them; `ClaimOrderMigrationTest`,
  `EmbeddingIdentityStartTest` and the new PostgreSQL suite are in another group, `EmbeddingSpaceStartPostgresTest`
  in a third. Those two groups were run as `testOnly` in their order, each on one cluster: none failed (the runs).
  Run by hand after `OwnerProfilePostgresTest` in one database, `EmbeddingSpaceStartPostgresTest` fails 13 of 26
  (four owners where the cases count three): the same leak as T9's, not this slice's.

### Open

- U7.R26, the measurement (D16). What the statement costs on the team's rows is the specification's figure (6.2);
  nothing was measured here.
- The whole backend run and `test.sh clickhouse`: the group's end.
- Point 12's last sentence, if a case of a later slice starts the memory store under other dimensions.

### Runs

Each by `sbt testOnly` on one PostgreSQL cluster that the run made and removed, inside `nix develop .#chronicle`, one
sbt at a time; outputs in the author's scratch directory (`/tmp/em-u7-s6.m1Vowo`). No `test.sh backend`, no
`test.sh clickhouse`, no native build and no heap measurement were made for the slice.

- **Before the code** (`58186af45` with the contract's first six cases): `EmbeddingSpaceSearchDummyTest` 6 of 6 and
  `EmbeddingSpaceSearchPostgresTest` 6 of 6 failed (point 9).
- **The mutations of 10.3 that the slice makes runnable**, by hand on `d0bc66d39`, one run each, the tree put back
  after each; the suite is `EmbeddingSpaceSearchPostgresTest` (with `ArchiveSearchTest` for S11). Every one fails
  the case that the specification names. Where two were applied in one run they fail different cases, or different
  moments of one.

  | Mutation | Fails |
  |---|---|
  | S1, a session is pending whatever its job's state | N16 at its first moment ("1 of 3": the two failed jobs count); N17; N28 |
  | S2, pending for a job of any profile | N16 at its first moment: refused for the queued job of the owner of another annotation identity |
  | S3, an embedded session is pending while its newer revision waits | N15, the last moment of its case ("3 of 4") |
  | S4, a waiting session refuses (alone, and with S6) | N16 at its first moment ("1 of 1"); N17; N28 |
  | S5, a session of an owner whose indexing is off counts | N16 at its first moment ("1 of 2") |
  | S6, a session the reader cannot see counts | the case of N13 and N15 at the counts of its first moment; U7.R23's case |
  | S7, a profile that is not registered does not refuse | both cases of N18: the change's two numbers in the place of today's text |
  | S8, a search under a scope is not refused | N13, N14, N28, N18 and the wires, each at the route under a scope |
  | S9, the numbers exchanged; the second the count of all visible | N13 at the beginning ("4 of 4" for "0 of 4"); N28 ("0 of 2" for "0 of 1") |
  | S10, the search's index pass | N17 at "the search, Semantic" |
  | S10, the search's exact ranking and count (one text, `visibleChunks`) | N17 at "the search, Semantic"; N17 with a short first pass |
  | S10, the hybrid text leg; the same leg of the statement for many matches | N17 at "the search, Hybrid"; N17 at that statement's route |
  | S10, the archive's index pass; its count | N17 at "the archive, mode:semantic" (the count: refused as incomplete) |
  | S10, the archive's exact leg | N17 with a short first pass, and no other case (point 8) |
  | S11, the archive's word legs take the condition on the profile | N16 at the archive's Hybrid route with the word; `ArchiveSearchTest`'s new case |

  T13 (the successor of a failed job of a published head is failed) was not run: N28's first assertion after the
  start reads that job's row (Queued, no attempt charged).
- **On `d0bc66d39`**, 00:59 to 01:17 UTC, the 1-minute load between 22 and 46:
  - the suites that the plan names and the ones that the slice changed (`EmbeddingSpaceSearchDummyTest` 7,
    `EmbeddingSpaceSearchPostgresTest` 10, `SearchIndexDummyTest` 44, `SearchIndexPostgresTest` 44, `ArchiveSearchTest`
    13, `OwnerProfilesDummyTest` 5, `OwnerProfilesPostgresTest` 5, `EmbeddingHoldTest` 4, `EmbeddingIdentityStartTest`
    15, `EmbeddingSpaceStartDummyTest` 8, `EmbeddingSpaceStartPostgresTest` 26, `OwnerProfilePostgresTest` 8, named
    last): 12 suites, 189 cases, none failed or ignored;
  - 34 more suites that search or read the archive index by meaning (the legs of `ArchiveIndexContract`,
    `SearchMaintenanceContract` and `IndexingReadPolicyContract`, `SearchRulesPostgresTest`, `SearchManyMatchesTest`,
    `SemanticLegBudgetTest`, `SemanticLegCorpusTest`, the MCP suites of search, `VersionedSearchTest`,
    `PostgresBehaviorTest`, `IndexProgressTest`, `VectorRetentionTest`, `IncrementalPublicationDifferentialTest`
    and others): 352 cases, none failed;
  - the two groups of the next backend run that hold `OwnerProfilePostgresTest` and the new PostgreSQL suite (above),
    each as `testOnly` in the group's order: 41 suites, 465 cases, and 41 suites, 490 cases; none failed.
- **On the final tree** (`d0bc66d39` with point 12's line and assertion), 01:17 to 01:22 UTC, load 43 to 69:
  `chronicle/scripts/test-fast.sh`, which holds every memory leg that searches: 85 suites, 997 cases, none failed;
  and `EmbeddingSpaceSearchDummyTest`, `EmbeddingSpaceSearchPostgresTest`, `EmbeddingPartRetirementDummyTest`,
  `IndexedSearchTest`, `IndexedSearchSnapshotTest`, `HttpTest`, `BrowserWebSocketTest` and the three Activity
  suites: 10 suites, 124 cases, none failed. The new suites take about 2 s (memory) and 13 s (PostgreSQL).
- **An order that fails, and is not the slice's**: `EmbeddingSpaceStartPostgresTest` named after
  `OwnerProfilePostgresTest` in one run, on the slice's tree before its commit: 13 of 26 failed, each where a case
  counts three retargeted owners and the database holds a fourth. Named before it (the first run above): 26 of 26.

## Group 3, slice S7: a change after a change, a return, and the claim order's reseed (U7.R15, U7.R24, the cases of U7.R30 and U7.R14 over two changes); and the users that suites left behind

Author's task run `0dbe4ce0`, 2026-12-06, on `9ca534181` (S6's head with the campaign's line merged: the
specification's entries B9 to B11). The slice has two parts. **Part A** is `3f9f01ac4`: the renewal of the claim
order and a start's fill file a job that embeds a published session again as bulk work, and the suites hold a third
space and a return with jobs. **Part B** is `619f59bb0` and the commit of the fixtures' reset: a case of a
PostgreSQL suite begins with the users of its own configuration alone (`0282b2f07`, which holds this section; the
runs that followed it are added by the commit after). Runs: at the end of this section.

### What was built, and where

- **`main/.../ClaimOrderSeed.scala`.** `bulkSql` has the third case of U7.R15: the job's source has an earlier
  publication, that is, its published generation is of a registered profile of the policy and the descriptor of the
  job's profile on another embedding space (`ch_sources.published`, `ch_generations.profile`, two rows of
  `ch_index_profiles`: four reads by primary key for a job). It is the one expression of the start's fill and of
  the reseed (ruling D12): the fill evaluates it for the unfinished jobs that lack a value, the reseed for every
  unfinished job. Nothing else of the file changes.
- **`main/.../ArchiveLifecycle.scala`.** The port's two sentences: what a start's first phase files a job without a
  class as, and that `reseedClaimOrder` files as bulk work a job that a start had queued as fresh work in the place
  of an unfinished job of a published session.
- **`main/.../storage/clickhouse/ChronicleQueue.scala`.** One sentence of the comment of `QueueStart.bulkWork`, which
  names `ClaimOrderSeed.bulkSql` as its rule: that store has no publications, so no job there has an earlier
  publication. No code of that store changes.
- No migration, no wire, no operator's text (S8).

Test tree:

- **The memory model** (`test/.../ArchiveContract.scala`): `bulkWork` has the third case, from the registry and the
  profile of the published generation, as the statement reads them.
- **`EmbeddingSpaceStartContract`** (memory, PostgreSQL), one case, U7.R15 through the port. Six unfinished jobs
  after a start under another space: of a session published at its head (the start queued it bulk); of a head
  ahead of its publication, whose job was waiting as fresh work (the start queued it fresh, in that job's place);
  of a session never published; of a session published under another annotation identity on the earlier space,
  with a later revision under the first profile (the state of N30 and N7); of a later revision of a session that
  was embedded again; of a new session. `reseedClaimOrder` answers 6 and 2: the first two are bulk, the second of
  them only since the reseed, and the other four fresh. Then the six lose their values (`plant`) and a second
  start files them alike.
- **`ClaimOrderMigrationTest`** (PostgreSQL), one case: the operator's command after a start under another space
  prints `claim order reseed rows=2 bulk=1 fresh=1` for the job of a published session, whose stored class the
  case had set to fresh, and the job of a new session; then `ClaimOrderSeed.startFill` in a transaction of the
  test files the two alike once their values are NULL.
- **`EmbeddingSpaceJobContract`** (memory, PostgreSQL), two cases and two helpers. `moment(store,reader,embedded,
  pending,clue)` asserts a reader's three counts and its semantic search at one moment (the refusal with the two
  numbers while a session is pending); `taken(store,claim,window,input)` is a worker's read of a decision that
  was to come from another run.
  - *A third space* (7.1): owner `a`'s session is embedded again under the second space and then under the
    third, from the references that the run of the second space's root holds (each followed to the first
    profile's decision; the root of the third space reads as the first publication did); owner `b`'s is still
    published under the first space, its job of the second profile running when the third comes, and takes the
    published decisions; owner `c`'s was never published: its first job had decided windows 0 (under a content
    hash), 1 and 2 (without one), its job of the second profile had read windows 0 and 1 and stopped, and its
    job of the third profile takes windows 0 and 1 through that run's references and window 2 from the first
    run, two links back, and asks the annotation model for windows 3 and 4 alone. The rows of
    `ch_run_continuations` after each start (U7.R30 after two changes).
  - *A return* (7.2): of owner `a`'s two sessions neither was replaced; one is not written at all and both are
    counted embedded and found by a semantic search from the return's start on; the head of the other moved
    during the change, and the job of that head under the earlier profile publishes version 1 of the lineage
    that was never replaced, with one request, for the window the move added. Owner `b`'s session was embedded
    again under the later space; its job of the earlier profile, the row it was, under another run, takes every
    window through the references of the later root's run, which name the decisions of this job's own run of
    before the change, sends no request and publishes a root that reads as before. Owner `c`'s session was never
    published: its job is written again in the place of the later profile's, continues that job's run, which
    continues the run that the same job had before the change; window 0 comes through the later run's reference
    and window 1 from the job's own earlier run, two links back; the walk ends there and window 2 is asked.
- **`EmbeddingPartRetirementContract`** (memory, PostgreSQL), one case, U7.R14 for a session that changed twice
  before a job of it finished: the removal takes the five embedding parts of the first run after the first start
  and those of the second profile's run after the second, and both decisions stay; the job of the third profile
  sends requests for the two windows that no run decided and embeds all 13 parts itself.
- **`OwnerProfilePostgresTest`** and **`PostgresAdapter`**: part B, below.

### What differs from the plan, and from the specification's letter

1. **U7.R15's case stands in two suites.** The specification names `ClaimOrderMigrationTest`, which only
   PostgreSQL has. The memory model's rule changes too, so the classes are held on both stores through the port
   (`EmbeddingSpaceStartContract`), and `ClaimOrderMigrationTest` holds what only PostgreSQL has: the command's
   line and the fill's statement.
2. **The fill has a case** although U7.R15 names the reseed: ruling D12 makes it one rule. A job that lacks its
   class and has an earlier publication is a state that only a release before migration 033 writes, on a database
   that holds a second space; the cases make it with the fixtures' `plant` and with `unset`, as the cases of the
   fill do.
3. **What failed first.** The three cases of U7.R15, before the code (`3f9f01ac4`'s tests on `619f59bb0`'s main
   tree): the memory and the PostgreSQL leg at `ClaimOrderReseed(6,0)` where 6 and 2 are expected, and
   `ClaimOrderMigrationTest` at `claim order reseed rows=2 bulk=0 fresh=2`. The fill's assertions stand behind
   those; they were seen to fail against the fill alone under the earlier rule (by hand, below). The cases of
   U7.R24, U7.R30 and U7.R14 pass on the code of slices S4 and S5 and need nothing more of it: they were seen to
   fail against the mutations M29 and T8, and U7.R14's against the first half of T4, by hand.
4. **A read through two links can be told only for a decision without a content hash.** With one, step 4 of
   U7.R11 finds the first run's decision by its content hash under the first profile, verifies it and records the
   same reference. So the window that is two links back is stored without a content hash in both cases (window 2
   of the third space's case, window 1 of the return's), and M29 fails each there and nowhere else: the case of
   U7.R14 in `EmbeddingPartRetirementContract`, whose decisions a worker stored under content hashes, passes
   under M29.
5. **T8 fails S3's case too.** The plan lists T8 under S7. `EmbeddingSpaceStartContract`'s case of a return
   (S3) fails under it on both stores, where the job of the session that was not replaced is compared with what
   it was; S7's case fails at the same comparison. "Searched at once" is not what T8 changes: a session that is
   published under the deployment's profile is embedded whatever job it gets.
6. **7.2's third sentence has a case** (a head that moved during the change), although 10.2 does not name it.
7. **U7.R14's case shows what the hooks can show.** A removal's check that no decision and no reference changes
   reads the references of each job's current run (`ContractStore.references`). The references of the second
   profile's run are of an ended run after the second start, and no hook reads those; that they are still there
   is not asserted. That the first run's decisions are still read is: the third job takes them without a request.
8. **The difference between the stores that S4 found is not met.** No sequence of the slice makes two candidates
   of one content hash, and none publishes a generation without a lineage that a job then reads: every publication
   of the job cases is a worker's, the start cases publish by the port's `publishProblems` and run no job, and
   `ClaimOrderMigrationTest`'s case publishes by `publish` and runs no job. The memory model is not changed for it.
9. **The memory model** (ruling D11): no branch for a state it cannot reach. A job whose profile is not
   registered has no earlier publication by the lookup's own answer, as the statement's join answers it.
10. **D3: no existing assertion changes in the slice**, in part A or in part B.
11. **Sizes.** The plan estimated 25 lines of the main tree and 500 of the test tree; part A adds 18 and 244.

### Part B: the users that suites left in the runner's database

**What was known**: `ClaimOrderMigrationTest` T9 fails behind `OwnerProfilePostgresTest` in one database, and since
S3 so do 13 cases of `EmbeddingSpaceStartPostgresTest` (four owners where a case counts three). Which suites share
a database follows from the list of all suites (`project/TestGroups.scala`), so every new suite moves the groups.

**The cause, read before anything was changed.** A start writes the users it is given and never removes one: a
user that the next start does not declare is disabled and kept, with its owner target. One case of
`OwnerProfilePostgresTest` ("a restart under the same configuration…") started a configuration with one more user
on a pool of its own (`new Database(next,catalog).initialize()`), outside what the adapter knows of a case's
declarations (`ContractStore.declaration`, which `PostgresAdapter.forget` takes back). psql after the suite alone:
a fourth row of `ch_users`, `new-owner-<uuid>`, disabled, and its row of `ch_owner_targets`.

**The first correction, at the suite** (`619f59bb0`): that case makes the start through `ContractStore.under`, whose
declaration the adapter takes back when the case ends. No assertion changes.

**The finding.** It was not the only suite. Two more leave a user, and behind either the two suites fail alike:
`ClaimOrderTest` (the PostgreSQL leg of `ClaimOrderQueueContract`: its case T2 runs on a store whose own
configuration declares a fourth user, `d`, and the adapter kept the users of a store's own configuration) and
`CursorWebSocketTest` (a user whose id is `x` times `DeclaredDirectoryRule.maximumLength`, 128, login `long-owner`,
declared by a start on a pool of the case's own; its fixture is `ApplicationFixture`'s, not the adapter).
`AccountHttpTest` leaves none. The coordinator ruled: the reset belongs to the fixture, as ruling D2 put the
profile registry there.

**The reset** (the commit after part A; `test/.../PostgresAdapter.scala` alone). `unregistered`, the function of
ruling D2 that every reset after a start calls (the adapter's own, at the beginning of a case, and 40 calls in 39
other files of the test tree: suites with a fixture of their own, and fixtures that several suites share), now also
removes every user that the case's configuration does not declare, with what refers to it (`undeclared`). So a case begins with the users of its own configuration
alone. When a case ends the adapter takes back the registry's part alone (`registry`): the case's sources are still
there then. `forget`, for the users that a case declared through its store, empties the store again, which now
removes them; its two statements of its own are gone.

What refers to a user row, how it was reset between cases before, and how it goes now. "The adapter" is
`PostgresAdapter.empty`, at the beginning of each of its cases; "a fixture of its own" is one of those 39 files,
whose statements differ (each empties `ch_sources` with what references it, read at all 40 calls, and some of the
other tables).

| Refers to a user by | Table and column | Before | Now, for a user that the configuration does not declare |
|---|---|---|---|
| a foreign key to `ch_users(id)` | `ch_owner_targets.owner` | kept; every row set to the configuration's profile at epoch 0 | deleted |
| | `ch_sources.owner` (and, through it, revisions, jobs, generations and all of theirs) | emptied by the adapter and by every fixture of its own before `unregistered` | nothing to do; a source that is left refuses the removal of its owner (the foreign key), which fails the reset aloud |
| | `ch_ingest_receipts.owner`, `ch_uploads.owner` (parts and parents by cascade), `ch_tokens.owner`, `ch_mutations.owner`, `ch_collector_progress.owner` | emptied by the adapter; by a fixture of its own only where it names the table | its rows deleted |
| | `ch_reindex_requests.owner`, with `ch_reindex_members` (a foreign key to the request, none to a source) | emptied by the adapter (the members by cascade); by few fixtures of their own | the members deleted, then the requests |
| | `ch_groups.owner`, `ch_members.user_id`, `ch_invites.target` | the groups emptied by the adapter, members and invitations by cascade | its memberships, the invitations to it and its groups deleted (their members and invitations by cascade) |
| the owner's id, no foreign key | `ponygirls_account_sessions.owner` | emptied by the adapter | its rows deleted |
| | `ponygirls_account_users.id` (the shared directory's fingerprint of each user that a start declared) | never reset: `forget` left the fingerprint of a user it removed | deleted |
| | `ponygirls_imperative_users.id` (an imperative account; its projection is a row of `ch_users`) and `ponygirls_imperative_enrollments.username` | not reset by the adapter; the three suites that make accounts clear them before and after each fixture (`clearImperative`) | deleted: an account is no declared user, and an active one without its projection refuses a start |
| | `ponygirls_account_tokens.owner` | not reset | not touched: Chronicle writes no row of it (its tokens are `ch_tokens`'; read in `Auth.scala`, and counted 0 after the runs below) |
| a hash of the owner's id | `ponygirls_indexing_preferences(service,owner_key)` | all rows of the service deleted by the adapter, before and after a case; by some fixtures of their own | the rows of every key but the declared users' deleted |
| the row itself | `ch_users` | kept | deleted, last |

Deleting a membership or a browser session advances the security epoch (its triggers), which the fixtures let
grow; nothing is deleted, and nothing advances, in a database that holds the declared users alone. No production
statement, migration, port or foreign key changes.

**Seen to fail first, and what passes now.** Each line is one PostgreSQL cluster that the run made and removed,
each suite an sbt run of its own in the order given, the users read by psql after each (`ch_users`,
`ch_owner_targets`, `ponygirls_account_users`).

| Tree | Behind | `EmbeddingSpaceStartPostgresTest` | `ClaimOrderMigrationTest` | The users after the leaking suite, and after the suite that follows it |
|---|---|---|---|---|
| `9ca534181` | `OwnerProfilePostgresTest` | 13 of 26 failed | 1 of 5 failed (T9, `owners=4`) | a, b, c and `new-owner-<uuid>`, disabled; the same four |
| `619f59bb0` (the suite's correction) | `OwnerProfilePostgresTest` | 26 of 26 | 5 of 5 | a, b, c; a, b, c |
| `3f9f01ac4` (before the reset) | `ClaimOrderTest` | 13 of 27 failed | 1 of 6 failed (`owners=4`) | a, b, c and `d`; the same four, `d` disabled |
| `3f9f01ac4` | `CursorWebSocketTest` | 13 of 27 failed | 1 of 6 failed (`owners=4`) | a, b, c and the user whose id is 128 `x`; the same four, that user disabled |
| `3f9f01ac4` | `ClaimOrderTest`, `CursorWebSocketTest`, `AccountHttpTest`, in one database | 13 of 27 failed (five owners) | 1 of 6 failed (`owners=5`) | five after the first two suites; `AccountHttpTest` adds none |
| the reset, in one database | `OwnerProfilePostgresTest` | 27 of 27 | 6 of 6 | a, b, c; a, b, c |
| | then `ClaimOrderTest` | 27 of 27 | 6 of 6 | a, b, c and `d` (its last case's own configuration declares `d`, and no case followed); a, b, c |
| | then `CursorWebSocketTest` | 27 of 27 | 6 of 6 | a, b, c (the suite's own next case had removed the user); a, b, c |

Every failure of the table is one cause: a start's count of owners, or the record of a retargeting, over the rows
of `ch_owner_targets`, which were more than the fixture's configuration declares. Why each passes now:
`OwnerProfilePostgresTest`'s extra owner is declared through the store and taken back when its case ends, and
would be removed at the next case's beginning anyway; `ClaimOrderTest`'s `d` stays after T2, which is that suite's
last case, and the first case of the suite that follows begins by removing it, with its target and fingerprint;
`CursorWebSocketTest`'s user is removed at the beginning of that suite's own next case, by `ApplicationFixture`'s
reset, which calls `unregistered`.

**What the runs showed of the reset's statements.** Rows of a user that the configuration does not declare were
seen deleted from `ch_owner_targets`, `ponygirls_account_users`, `ch_users` (`d`, and the user of 128 `x`) and
`ch_ingest_receipts`: behind `ClaimOrderTest`, whose last case ingests two sessions for each of a, b, c and `d`,
`HttpTest`'s fixture empties `ch_sources` alone; psql counted 8 receipts before `HttpTest` and 6 after it, and `d`
gone, whose removal the foreign key of a receipt would have refused. The other
statements ran at every reset over no row of such a user: no sequence that was run leaves a token, a group, a
membership, an invitation, a mutation receipt, a collector report, an upload, a rebuild request, a browser
session, an indexing choice or an imperative account of a user that the next configuration does not declare.
Their tables and columns are checked by every reset (a statement that names none fails it); their effect on rows
was not seen.

**The dependence on the runner's groups is gone for user rows** wherever a fixture resets: a case of the adapter,
and a case of any fixture that calls `unregistered`, begins with the users of its own configuration alone, whatever
suite ran before it in the database.

**What a case still inherits from an earlier one** (seen while this was read; named, not corrected):

- *The fixtures that call no reset of the registry.* These suites start the runner's database and empty a few
  tables of their own (tokens, browser sessions, mutation receipts, or none): `AccountHttpTest`,
  `AccountHttpCharacterisationTest`, `LoginAttemptsHttpTest`, `AccountAuthorityTest`, `PersistentBrowserSessionTest`,
  `StaticTokenTest`, `TokenVisibilityTest`, `CollectorProgressHttpTest`, `SnapshotAdmissionTest`, `UploadBoundaryTest`,
  `RawStreamTest`, `StaticHttpTest`, `ModelGraphTest`, `ChronicleJdbcRuntimeTest`, `TimingDefaultsTest`,
  `EpochDownScriptTest`, `LegacyFreeCheckTest` (found by a search of each file for the calls; not each read in
  full). A case of them finds the users, the profiles, the embedding spaces and the retargeting's records that
  the suite before left, and what it leaves stays until the next fixture that resets. None of them counts owners in
  an assertion that was seen to fail.
- *In a fixture of its own, the tables that its statements do not name* keep the rows of the declared users from
  the case before: `HttpTest` empties `ch_sources` alone, so tokens, browser sessions, groups, receipts, collector
  reports, uploads and rebuild requests of a, b and c stay; the owners' indexing choices stay where a fixture does
  not delete them; `ch_epochs` stays where a fixture empties `ch_sources` alone (no foreign key leads from an epoch
  to a source).
- *When a case of the adapter ends* a user that the case declared on a pool of its own (not through its store)
  stays until the next reset: the adapter removes no user while the case's sources are there.
- *Kept by design*: the schema ledger, the security epoch, and the ledger of adopted manifests
  (`ch_embedding_manifests`), which a start under another `embedding` block adds a row to (not examined here).

### What the next slice must know

- **S8's texts.** `chronicle/docs/operations.md`, "Start fill" (`:426-428`) states the rule with two cases ("a
  member of its owner's current rebuild cohort … or was ever retried …; every other job fresh") and "Reseed"
  (`:429`) refers to it: U7.R15 adds the third, and the sentence that a job which a change queued as fresh work
  for a published session becomes bulk at a reseed. `chronicle/CONTRACT.md:311` describes `bulk` as "`true` retry-all
  and rebuild, `false` uploads and single retries": since S3 a job that a start queues for a published session is
  bulk too. `chronicle/README.md:283` (the ClickHouse store's `reseedClaimOrder`) needs no third case: that store
  has no publications.
- **The README's leg tables** (D5): `EmbeddingSpaceStartContract` is 9 cases in memory and 27 on PostgreSQL (18 of
  them the PostgreSQL suite's own), `EmbeddingSpaceJobContract` 11 and 16, `EmbeddingPartRetirementContract` 25 and
  48, `ClaimOrderMigrationTest` 6.
- **The runner's groups**: the slice adds no suite, so the groups are as S6 left them.
- **`moment`** (`EmbeddingSpaceJobContract`) is the short form of S6's `asked` for a sequence of spaces: the three
  counts and one semantic search of a reader.
- **A fixture that declares a user** needs nothing more: the next case that resets removes it. A case that needs a
  user beyond its configuration declares it itself; none was found that relied on a user of an earlier case (the
  whole backend, the last of the runs).

### Open

- U7.R26, the measurement (D16).
- `test.sh clickhouse` and the README's leg tables: S8 (D5).
- The effect of the reset's statements on rows that no run made (above: tokens, groups, uploads, rebuild requests,
  accounts and the rest of a user that the next configuration does not declare).

### Runs

Each inside `nix develop .#chronicle`, one sbt at a time; a PostgreSQL run on one cluster that the run made and
removed; outputs in the author's scratch directory (`/tmp/em-u7-s7.qUj2TS`). The 1-minute load was between 21 and
136. No `test.sh clickhouse`, no native build, no heap measurement and no `scripts/verify` were made for the slice.

- **Part B, the suite's correction** (01:33 to 01:40 UTC): the first four lines of the table above.
- **Part A, before the code** (01:47): `EmbeddingSpaceStartDummyTest` 1 of 9 failed, `EmbeddingSpaceStartPostgresTest`
  1 of 27, `ClaimOrderMigrationTest` 1 of 6: the three cases of U7.R15 (point 3).
- **Part A, on the code** (01:55, the tree of `3f9f01ac4`): `EmbeddingSpaceStartDummyTest` 9, `EmbeddingSpaceJobDummyTest`
  11, `EmbeddingPartRetirementDummyTest` 25, `EmbeddingSpaceStartPostgresTest` 27, `EmbeddingSpaceJobTest` 16,
  `EmbeddingPartRetirementTest` 48, `ClaimOrderMigrationTest` 6: 7 suites, 142 cases, none failed. Every count of
  requests and of embedding parts in the new cases was written from the specification before this run.
- **By hand on `3f9f01ac4`**, one run each, the tree put back after each (01:58 to 02:02):

  | Change | Fails | Passes |
  |---|---|---|
  | M29 on both stores (the walk of the runs that a run continues ends after the first link) | the two new cases of `EmbeddingSpaceJobContract`, in memory and on PostgreSQL: the third space's (the annotation model is asked for `s128`, window 2) and the return's (asked for `s64`, window 1) | every other case of `EmbeddingSpaceJob…`, `EmbeddingPartRetirement…`, `PublishedDecision…` and `EmbeddingSpaceStart…`, both legs each |
  | T8 on both stores (a head published under the deployment's profile gets a job) | the return's case of `EmbeddingSpaceStartContract` (S3) and the new return's case of `EmbeddingSpaceJobContract`, in memory and on PostgreSQL, each where the job of the session that was not replaced is compared | the other cases of those four suites, and both `EmbeddingSpaceSearch…` suites |
  | the fill alone under the rule of before the slice (the reseed unchanged) | the three cases of U7.R15, each at its assertion of the fill | `ArchiveLifecycleDummyTest`, `ArchiveLifecyclePostgresTest` |
  | T4's first half on both stores (a job that the start ends keeps its run), on `803e2fa64`, 03:14 | the new case of U7.R14 in `EmbeddingPartRetirementContract`, in memory and on PostgreSQL, where the first run's five parts are to be gone after the first start; and the two cases of E1's pass that S3 and S5 built | the other cases of both legs (22 and 45) |

- **Part B, the reset**: before it (02:03 to 02:05 and 02:21 to 02:23) and after it (02:24 to 02:27), the table
  above. Then, with the reset (02:28 to 02:35): `ClaimOrderTest` 7 and `HttpTest` 3, each an sbt run of its own in
  that order, none failed; and in one run 46 suites, 604 cases, none failed or ignored: the suites that declare
  more or other users than the fixtures' configuration, or accounts (`AccountHttpTest`,
  `AccountHttpCharacterisationTest`, `LoginAttemptsHttpTest`, `AccountAuthorityTest`, `PersistentBrowserSessionTest`,
  `StaticTokenTest`, `TokenVisibilityTest`, `ArchiveLifecyclePostgresTest`, `ArchiveLifecycleDummyTest`,
  `OwnerProfilePostgresTest`, `OwnerProfilesPostgresTest`, `OwnerProfilesDummyTest`, `ArchiveProjectionTest`,
  `ClaimOrderTest`, `CursorWebSocketTest`); part A's suites and the plan's for the slice (`ClaimOrderMigrationTest` 6,
  `EmbeddingSpaceStartDummyTest` 9, `EmbeddingSpaceStartPostgresTest` 27, `EmbeddingSpaceJobDummyTest` 11,
  `EmbeddingSpaceJobTest` 16, `EmbeddingPartRetirementDummyTest` 25, `EmbeddingPartRetirementTest` 48,
  `PublishedDecisionDummyTest`, `PublishedDecisionPostgresTest`, `EmbeddingSpaceSearchDummyTest`,
  `EmbeddingSpaceSearchPostgresTest`, `EmbeddingIdentityStartTest`, `StoreFailureDummyTest`, `StoreFailurePostgresTest`,
  `ClaimOrderAuthorityTest`, `RetryFailedJobsTest`); and suites of fixtures of their own that call the reset
  (`RetryFailedActionsTest`, `OwnerProfileSwitchHttpTest`, `JobOperationsHttpTest`, `OperationRecordHttpTest`,
  `DashboardOperationsTest`, `OwnerReindexActionsTest`, `PostgresBehaviorTest`, `IndexProgressTest`,
  `UploadProtocolTest`, `EpochIngestTest`, `ClaimOrderLaneTest`, `ReindexCohortTest`, `OwnerIndexingJobsTest`,
  `StagedGenerationTest`, `WindowReuseTest`). psql after it: a, b, c; no row of `ponygirls_account_tokens`.
- **The memory legs, with the reset's tree** (02:37 to 02:39): `chronicle/scripts/test-fast.sh`, 85 suites, 1,000
  cases, none failed (997 at S6's end, and the three new cases of the memory legs).
- **The other suites of fixtures of their own that call the reset**, on `0282b2f07` (02:40 to 02:44), in one run
  behind `ClaimOrderTest`: `ArchiveApplicationTest`, `ArchiveContentBoundaryTest`, `ArchiveHeadCandidateTest`,
  `ArchiveIndexTest`, `ArchiveLiteralWitnessTest`, `ArchiveRelevanceTest`, `ArchiveSearchTest`, `BrowserWebSocketTest`,
  `EpochReadDifferentialTest`, `EpochSchemaTest`, `GenerationLineageTest`, `IncrementalPublicationDifferentialTest`,
  `IndexedSearchSnapshotTest`, `IndexedSearchTest`, `LiveMcpGraphTest`, `NulIngestionTest`, `OversizeGuardTest`,
  `SearchWordsStorageTest`, `SemanticLegBudgetTest`, `StreamedPublicationDifferentialTest`, `StreamedSourceTest`,
  `VersionedSearchTest`, and the nine suites of `ReadSourceFixture`: 32 suites, 224 cases, none failed or ignored.
  With the run before it, every file that calls `unregistered` has had a suite run on the reset.
- **The whole backend** (`chronicle/scripts/test.sh backend`): the one exception that the coordinator ruled for
  this slice, since the reset is the fixture of every PostgreSQL suite; made once, on the coordinator's word, on
  `0282b2f07`, 03:05:38 to 03:13:08 UTC, the 1-minute load 21 at its start and 56 at its end (68 on the way): PASS
  in 450 s, 16 groups, 257 suites, 2,860 cases, none failed or ignored. No case was found that depended on a user
  of an earlier case. Its log is `chronicle/target/test-runs/20261206T030538Z.tuT4kD/backend.log` in the worktree
  (an ignored directory).

## Group 3, slice S8: the texts (U7.R25, U7.R28, the comments of U7.R27)

Author's task run `3b0e9fac`, 2026-12-06. Before the slice: `git merge task/embedding-models` (`7e18132bc`), which went
by itself: `30a80c526`. The slice is `c0fc92431` (a case's title and one new case), `e9f3ecfff` (the texts) and the
commit that holds this section. **No behaviour changes**: of the main tree the slice edits two comments of
`EmbeddingSpaceChange.scala`. The specification's amendments B12 and B13 were made while the slice was written
(`b6e874144` on the campaign's line) and are cited from there (`git show task/embedding-models:…`); the line was
not merged again.

### What was written, and where

Lines are of the tree at `e9f3ecfff`. `operations.md` is `chronicle/docs/operations.md`.

- **`operations.md`, the section "A change of the embedding model (migration 040)"** (`:1355-1845`), under "Models",
  after "The embedding identity (migration 037)". Its headings: the preconditions of performing a change (`:1370`,
  the list of U7.R28's seven points); the order of a change (`:1434`, the order of the specification's 8.5); what
  the start does (`:1463`: migration 040, who is retargeted, the jobs with U7.R5's table, all of it or nothing, the
  lines with the meaning of each number, the gate of the vector index with its two refusals, the build and the
  drop); while the archive is embedded again (`:1577`: the job, a new revision, the claim order, what a reader is
  answered with 6.3's table, how far the change is, a process of the earlier identity, an owner's selection from
  before the start, how long, space); the two job errors (`:1694`); a declared identity (`:1734`); a change during
  a change, and a return (`:1759`); two spaces of the same dimensions (`:1779`); the one-way step (`:1804`).
- **`operations.md`, sentences that the unit made untrue.** "Claim order columns": what bulk work is and who writes
  both values (`:411-417`), the third case of "Start fill" (`:429-433`), U7.R15's sentence in "Reseed" (`:436-438`).
  The paragraph "A start beside a serving stand-by, after the first application" (`:591-597`). Under "Models": the
  managed role's one new revision (`:1312`), the Nix modules' paragraph (`:1327`), "After a start that adopted
  another manifest" (`:1344`, narrowed to owners of another annotation identity and of a target that is not
  registered), the hold's last sentences (`:1348`). "Failure recovery": "Startup does not retarget existing owners"
  (`:1927`).
- **`chronicle/CONTRACT.md`**: which existing targets a start moves (`:128`); the refusal's text in the error
  vocabulary (`:135`); the section "A change of the embedding space (no wire change, 1.9.0)" (`:157-165`: the
  retargeting, the two job errors, what a job takes, the three states of a session for a reader); a switch's
  selection from before a retargeting start (`:171`); `waitingSince` and `bulk` (`:321`).
- **`chronicle/README.md`**: the hold's restart (`:860`); a change of the embedding identity is acted on by the
  start, where the paragraph said that it requires an owner's rebuild (`:866`); the start's gate of the vector
  index, where it said that a start creates the index (`:870`).
- **`nix/nixos/chronicle.nix`**: the descriptions of `embedding.manifestUrl`, `embedding.revision` (ruling D15) and
  `indexing.claimOrder` (point 3 below). No name, type or default changes.
- **Comments** (U7.R27): `main/.../EmbeddingSpaceChange.scala`, the object's and `retarget`'s, which named the
  specification alone for the operator's preconditions and for a start beside a serving process, name the
  operations text beside it (S3 had left this open). Every other comment that U7.R27 names was read and stands as
  the slices before left it: `IndexCheckpoints` (`windowDecision`, `publishedContent`, "What is kept"),
  `ArchiveLifecycle.start`'s first-phase list, `FailureRecord.terminal`, `SearchIndex.search` and
  `embeddingProgress`.
- **Tests.** `test/.../SearchIndexTest.scala:455`: the title of the contract's case is "a semantic leg is refused
  while the reader's own target, or the target of an owner of a session of the reader's corpus, is a profile that
  is not registered; lexical search and the tag catalog are not refused" (S6's point 11); no assertion changes.
  `test/.../OwnerProfileSwitchHttpTest.scala`: one case, below.

### What each text was read from

| The text says | Requirement | Read in (main tree, `chronicle/server/src/main/scala/chronicle/`) |
|---|---|---|
| who is retargeted, at every start, where in the start; nothing written without an owner | U7.R1, U7.R2 | `EmbeddingSpaceChange.scala:60-62` (`selection`), `:158-169` (`retarget`); `PostgresLifecycle.scala:244-322` (the first transaction: `:281` the ledger, `:283` the profiles, `:311` the targets, `:315` the retargeting) |
| the jobs of the retargeted owners' sessions; U7.R5's table; the run that a job continues | U7.R4, U7.R5, U7.R30 | `EmbeddingSpaceChange.scala:92-136` (`statement`: `ended` `:104`, `chains` `:108`, `closed` `:112`, `made` `:116`, `continued` `:130`) |
| all of it or nothing; a start that fails later | U7.R2, U7.R8 | `PostgresLifecycle.scala:49-61` (the header), `:316`, `:337-339` |
| the three lines, when each is logged, the meaning of each number; the first claim comes after | U7.R8, U7.R25 | `EmbeddingSpaceChange.scala:33-45` (`Record`, `line`), `:53` (`latest`); `EmbeddingIdentity.scala:66-78`, `:96-97` (`stranded`); `PostgresLifecycle.scala:318-322`; `Main.scala:25-31` (`migrate`), `:176-182` (the start's lines, then the worker) |
| the gate of the vector index: the bound, the two refusals, asked twice, a refused start leaves nothing; the build | U7.R7, B7 | `PostgresLifecycle.scala:148-182` (`requireSearchIndex` and its comment), `:249`, `:278-279`; `Database.scala:92`; `StoredVector.scala:22-29` |
| no start drops an index | U7.R7 | `PostgresLifecycle.scala` (no statement drops one) |
| migration 040 | U7.R31 | `chronicle/migrations/040_embedding_space_change.sql`; `PostgresLifecycle.scala:271` |
| the job that embeds again: no parent, every piece embedded, the published decision or the failure, no reservation and no request | U7.R11, U7.R13, U7.R14, U7.R16 | `Models.scala:292-302` (`decided`), `:625-653`; `IndexCheckpoints.scala:174-235` (`windowDecision`, `publishedContent`), `:85` (`covers`); `Database.scala:764-775` (`publicationParent`: `p.profile=?`) |
| a new revision meanwhile | spec 4.1 | `Database.scala:252-267` (`switched`), `:282-285` (`successorOrder`) |
| the claim order; the reseed's class; `source-id` gives no precedence | U7.R15, spec 4.1 | `ClaimOrderSeed.scala:9-36`; `ClaimOrder.scala:36-57`; `Core.scala:519` (`LargeJobs.windows`) |
| embedded, pending, waiting; who is refused, with which text; `unknown` first | U7.R19, U7.R20, U7.R22, B9 | `IndexProfiles.scala:90-103` (`visible`), `:104-119` (`semantic`: `:117` before `:118`); `Application.scala:149-154`; `Search.scala:79-86`, `:128-143`; `Database.scala:298-301` (`indexVisible`) |
| a waiting session in each mode | U7.R20, U7.R21, spec 6.3 | `Search.scala:429-463` (the lexical statements have no test of the profile, `:436`, `:439`; the hybrid's text leg has, `:458`, `:463`; the semantic leg `:447`); `ArchiveIndex.scala:322` (word lists in the Hybrid mode alone), `:377-412`, `:414-419` (`membership`), `:514-519` |
| no client falls back | U7.R22 | `chronicle/cli/src/errors.ts:15-25` |
| no operation and no view delivers the counts | U7.R23 | `Search.scala:143`, `:573` are the only definitions; no caller in the main tree, none in `chronicle/web/src` (searched) |
| a process of the earlier identity: what it refuses the retargeted owners | spec 3.2 | `Database.scala:27-31` (`ingestTarget`); `IndexProfiles.scala:16` (`resolve`); `Activity.scala:232-236`; `Auth.scala:392`, `:513`, `:519`; `Database.scala:1079-1082`; `Application.scala:129-134` (the hold's code) |
| …and that it still applies a switch for an owner that the start did not retarget | S3's inference | `OwnerProfileSwitch.scala:38-46` (`plan`), `:50-63` (`apply`); **observed**: the new case |
| an owner's selection from before the start | U7.R6, B3 | `OwnerProfileSwitch.scala:40-42`, `:55-57`; `ReindexCohort.scala:34-39` (`plan`), `:59-61`, `:80-87` (`status`) |
| the two job errors; what an owner can do | U7.R4, U7.R13 | `EmbeddingSpaceChange.scala:32`; `IndexCheckpoints.scala:60`; `FailureRecord.scala:16-18`; `Database.scala:235-246` (`Jobs.retry`); `RetryFailedJobs.scala:13-14`; `ReindexCohort.scala:89-103` (`published`: the retirement); `Models.scala:300-301`, `:708-715`, `:987` |
| a declared identity: every value, no check, what goes wrong | U7.R25, spec 7.3 | `IndexProfiles.scala:9-12` (`EmbeddingSpaceDescriptor.from`); `EmbeddingIdentity.scala:127-130` (`declared`: no guard), `:115-118` (`held`); `Models.scala:169-187` (`OpenAIEmbedder`) |
| a third manifest; a return | U7.R24, spec 7.1, 7.2 | the statement above; the cases of S3 and S7 (`EmbeddingSpaceStartContract`, `EmbeddingSpaceJobContract`), by their titles |
| two spaces of the same dimensions | U7.R21, B13, spec 6.4 | `IndexProfiles.scala:122`; `Search.scala:447`, `:450`, `:490-494`; `ArchiveIndex.scala:363`, `:406`, `:409`; `SemanticLeg.scala:27-28`, `:50-64` |
| the one-way step: the first of the three points | spec 3.2 | the release before the unit, `git show 3cc4aac6f:…/IndexCheckpoints.scala`, `referenced` (`:116-123` there); `Models.scala:983` (`fatal`) |
| whether a database has passed the step | spec 3.2 | `PublishedDecisions.scala:23-25` (`secondSpace`) |
| ClickHouse retargets nobody | U7.R27 | `ArchiveLifecycle.scala` (the first-phase list's last sentence) |

### What is observed, what is read, what is inferred

- **Observed by a run of this slice**: a process that was not started again applies a switch's selection for an
  owner whom another process's start under another embedding space did not retarget (an owner of another annotation
  identity); the owner then targets that process's profile, and the next start under the other space retargets it.
  The new case of `OwnerProfileSwitchHttpTest` (the browser's process is of the fixture's second annotation model;
  the other process is `EmbeddingSpaceCases.space` of it). S3's author had inferred it. The case passes on the code
  as it is: it is a case of what the unit built, and nothing was changed to make it pass.
- **Read in the code, as the table says**: everything else that the texts say of this release. Cases of the slices
  before hold much of it; which sentence is held by which case was not gone through, and no suite was run for it.
  The first reading then found thirteen sentences that said more than the lines they were read from (below).
- **Read in the specification and not in code of this tree**: what a process of a release before the unit does
  with the jobs that a retargeting queued (3.2's second and third point; the first was read in that release's
  code); which sessions fail `annotation-decision-unmatched` (4.9: model identity v1; the text says that it was
  counted on no database); the cost of a published head without an epoch (B12; the text says "not measured on a
  server"); the estimates of space (8.4, cited and not copied).
- **Inferred, and said so where the text has it**: a start made while the operator's concurrent build of the vector
  index runs is refused with the message of an interrupted build (the gate's check reads `pg_index.indisvalid`,
  which PostgreSQL leaves false until a concurrent build has ended; no case starts beside a build). That a switch's
  selection of a retargeted owner, confirmed through a process whose own profile the owner now targets, is refused
  `conflict` is read from `OwnerProfileSwitch.apply` (`:55-57`); S3's case observes `unavailable` while the spaces
  differ and `conflict` after a return. Which units of a serving process can hold an owner's target row and then
  wait for a table that a start holds: not established (the text says so).

### What differs from the plan, and from the specification's letter

1. **One section under "Models"**, with headings of the fourth level. U7.R25 asks for paragraphs "under Models" and
   U7.R28 for a section that holds them; one place is both. The document had no heading below the third level.
2. **U7.R28's last clause is not written** ("two later spaces of equal dimensions, both stored so, share one
   again"): the specification of the later unit gives every space registered from it on an index of its own. Told
   to the coordinator; withdrawn by amendment B13. Of that unit the text says that it is not built and that a new
   space's vectors will then have an index of their own.
3. **A third option description** beyond ruling D15's two: `indexing.claimOrder` said "bulk retry-failed and
   rebuilds versus everything else", and since S3 a published session that is embedded again is bulk work too.
4. **A third precondition is not met on this tree, beside the two that the brief names**: the dashboard's progress
   (U7.R28, point 3). `SearchIndex.embeddingProgress` has no caller and Chronicle's dashboard has no view; the text
   says that the view is not built for Chronicle and that the refusal alone shows the progress.
5. **More sentences were untrue than the plan's D15 lists**: `operations.md`'s "Startup does not retarget existing
   owners" (Failure recovery), "A restart adopts the reported manifest instead, with the consequences above" (the
   hold), the first bullet of "Claim order columns"; `CONTRACT.md:128` ("Existing targets require a fresh confirmed
   owner rebuild, not automatic startup retargeting"), `:321` (`bulk`); `README.md:870` ("Startup creates the
   configured dimension's … index"). Each is corrected in its place. Not touched: `README.md:864` ("no startup
   retry or retarget occurs"), which is of the deployment of the reservation-aware worker, and `CONTRACT.md`'s
   `ProfileNotRun`, which stays true of an owner whom a start does not move.
6. **B3 in the process's terms.** The switch's refusal is `unavailable` "while the owner's target is of another
   embedding space than the profile of the process that is asked": `plan` compares the registered space of the
   owner's target with that of the asked process's preferred profile. The specification's "than the selection's"
   is the same space in the case that S3 observed.
7. **The backup's place in the order.** 8.5 lists it second. The text keeps that place and says what it must
   precede: the start that adopts, and where the model was changed under an earlier release the first start of
   this release.
8. **Figures of the team's database are not copied** into the operations text (space, counts, the index's size):
   the text names the specification's sections 4.9 and 8.4 and amendment B12 for them.
9. **Size.** The plan estimated 300 lines of text; the section is 490, the other edits about 40.
10. **The README's leg tables are not made in these commits.** Their script reads the reports of the two lanes
    (`test.sh backend`, then `test.sh clickhouse`), which by the coordinator's word run after the corrections of the
    group's review are merged into this worktree; the tables are made once, then. (Made: "Group 3, slice S8, its
    end", at the end of this log.)

### What the next author must know

- The texts state as **not built**: the count before a change, the stored form of a new space's vectors, the
  dashboard's view of the progress; as **not made**: the measurement of U7.R26. The unit that builds one of them
  changes these places of `operations.md`: precondition 1, 3, 5 or 6 and the order's step of the same matter;
  "How far the change is" and the sentence under 6.3's table (the view); "Two spaces of the same dimensions", the
  last paragraph, and the gate's bullet (the stored form: the specification of that unit lists what it changes of
  U7's sentences); `chronicle/README.md:866` names the two that the brief names.
- The command-line client's fallback during a change (unit U7b, part 2) changes "No client falls back to word
  search on this refusal" (`operations.md`, "What a reader is answered") and `CONTRACT.md:135`.
- A title of a contract's case changed: a list of cases by name, if a later tool keeps one, has the new title.

### Open

- U7.R26, the measurement (D16).
- The runs of the slice's end and the README's leg tables were open when this section was written; they are in
  "Group 3, slice S8, its end", at the end of this log.

### After the first reading

The texts at `e8af3d5ed` were read once by a second model family against the code and the specification
(`.local/embedding-models-20261205/evidence/U7/review-S8-texts-1.md`: revise, 13 blocking; the coordinator's rulings
in `classification-S8-texts-1.md` beside it). Each finding is a sentence that said more than the code does, or an
order that let the one-way step come before its backup. Each is corrected by narrowing the sentence to the cited
lines, which were read again on this branch; nothing is added but what those lines do. Lines of `operations.md`,
`chronicle/CONTRACT.md` and `nix/nixos/chronicle.nix` are of the tree of the commit that holds this part.

| | The finding | Read again | The text now |
|---|---|---|---|
| A1 | the order put the installation before the backup, also where a second embedding space of an annotation identity is registered already, so that the installation itself passes the one-way step | `operations.md`, "The one-way step" (its statement); `PublishedDecisions.scala:23-25` | the preconditions' head (`:1375-1380`): the exception, checked before anything else, with the backup and the stop of earlier releases before the installation; precondition 2 (`:1401-1405`); the order's step 1 begins with the statement, and its backup comes before the installation where the statement returns a row (`:1443-1449`); `CONTRACT.md:159` and `README.md:866` name the installation as the step |
| A2 | the gate was said to refuse where the start goes on | `PostgresLifecycle.scala:176-181`, `:249`, `:278-279` | the three outcomes (`:1556-1565`: missing above the bound refused; invalid refused at any size; a valid index passes whatever the table measures, a missing one within the bound is built by the start); the second ask "by the same rule" (`:1566-1568`); "**The gate is no safeguard against an adoption**" (`:1569-1570`); "a process that is restarted first is refused there", of an archive above the bound (`:1580-1582`); the order's step 9 (`:1463`) |
| B1 | "the job of a new revision … fails at the same window, so content that is appended is not published" | `PublishedDecisions.scala:219-229`; `IndexCheckpoints.scala:83-85` | `:1740-1744`: it fails there for as long as that window holds published content alone; where an append adds a message to that very window, the window is no longer of published content and the annotation model is asked for it unless a run holds a decision for its new content. `CONTRACT.md:163` alike, and without "only" before the rebuild |
| B2 | "the sessions' new jobs take the published decisions, and not what the rebuild had decided" | `PublishedDecisions.scala:219-229` (`rebuilding`, `continued`); `EmbeddingSpaceChange.scala:116-136` | `:1698-1700`: so for published content; for content that is not published the job in the place of a member's unfinished job takes what that member's run had accepted |
| B3 | "is searched from that start on" (a return) | `IndexProfiles.scala:90-103`, `:116-118` | `:1804-1808`: it counts as embedded from that start on; a reader is answered again only once no session that it can read is pending, under a scope as without one; a replaced session is pending while its job is queued or running |
| B4 | one refusal of `RetryJob` and a job in the ended job's place were promised; "each is asked whole again" | `Database.scala:235-242`; `EmbeddingSpaceChange.scala:96-106`, `:116-128` | `:1722-1729`: a job stands in its place only where it was the head's job under the owner's earlier target and the session was not published under the new profile at that head; the conflict is of the newer revision where there is one (checked first), of the target profile otherwise. `chainsDropped` (`:1551`): the clause is deleted |
| B5 | "a start that finds no owner to move writes nothing"; the module's descriptions took an adoption for a retargeting | `PostgresLifecycle.scala:278-283`, `:315`; `EmbeddingSpaceChange.scala:60-62`, `:158-169` | `:1484-1489`: the start decides on the stored targets and not on what it decided of its manifest; no row of the retargeting is written, the adoption and the registration are; an adopted manifest alone says nothing of targets or jobs. `:1344` (a switch from a declared to a reported block): "the switch refuses no owner's target and queues no job", with the rule beside it. The module's `manifestUrl` and `revision` (`chronicle.nix:128`, `:130`): which owners a start retargets, decided by their stored targets |
| B6 | the visible-profile text was promised also for the reader's own target | `IndexProfiles.scala:44-55`, `:104-117` | `:1651-1653` and `CONTRACT.md:165`: a reader whose indexing is on and whose own target is not a registered profile is refused before either check, `unavailable`, "index profile has no verified descriptor" |
| C1 | failed jobs in Activity were named as what shows the waiting sessions | `IndexProfiles.scala:94-101`; `EmbeddingSpaceChange.scala:119-125` | `:1668-1671`: no view counts or lists them; an owner's failed jobs explain those of its own sessions that wait for a failure, and no others |
| D1 | `CONTRACT.md:175`, "no … implicit boot retarget" | `EmbeddingSpaceChange.scala:60-62` | "no implicit boot retarget to another annotation identity: a start retargets only an owner whose target differs from the deployed profile in the embedding space alone" |
| D2 | `CONTRACT.md:163` promised readable views for any job of a source published under another space | `PublishedDecisions.scala:219-221`; `ReindexCohort.scala:89-103` | "and that is no member of a confirmed owner rebuild"; a rebuild's member reuses nothing and retires the earlier generations |
| D3 | every job for a published session was called bulk | `EmbeddingSpaceChange.scala:123-124`; `Database.scala:242`; `ClaimOrderSeed.scala:16-21` | `CONTRACT.md:321`, `operations.md:411-413`, `:417-419`, `:1615-1622` and the module's `claimOrder` (`chronicle.nix:114`): bulk is the job in the place of a Complete or a Failed one; a job in the place of an unfinished job keeps that job's class, also where its session is published, until a reseed |
| D4 | "every value of a declared block" is part of the identity | `IndexProfiles.scala:9-11` | the module's `revision` (`chronicle.nix:130`) and "A declared identity" (`operations.md:1767-1774`): six values are the identity; the endpoint, the credential file, the timeout and the response bound are not, and a change of the endpoint alone changes no embedding space |

Found by the author while the checks ran, and corrected by the same rule:

- `operations.md:1683-1685`: a process of the earlier identity refuses the retargeted owners' `Activity` and
  `ActivityJobs` reads and their retries; the two claim-order reads answer, with the reason `ProfileNotRun`
  (`Activity.scala:232-246`, `:109`). The text said "their Activity reads".
- `CONTRACT.md:153`: a start that retargets rotates the run of the jobs that it ends or writes again and of the
  jobs of another profile that had failed at their source's head (`EmbeddingSpaceChange.scala:104-136`); the
  sentence named a Complete job's retry and a rebuild alone.
- `operations.md:1314`, `:1329`: "retargets the owners" is "the owners of the deployment's annotation identity" and
  "the owners whose profile differs from the new one in the embedding space alone"; `:1607-1608`, `:1759`: "asks
  the annotation model only for a window that no run decided" is "for a window for which it finds no such
  decision" (a decision that no lookup finds is asked for again).

### After the last check

The reviewer checked the corrected texts at `9e325d88a` once (`evidence/U7/review-S8-texts-check-1.md`: revise, 7
blocking: A1, B2, B4 and B5 not closed, three new in sentences that the corrections had written; the rulings in
`classification-S8-texts-check-1.md`). There is no third round: each is settled by narrowing the sentence or by
deleting it where it described what a job, a retry or a read does internally and nobody acts on it. Lines are of
the tree of the commit that holds this part. The rows of "After the first reading" for A1, B2, B4, B5 and the two
bullets on the Activity reads and on "asks the annotation model" are superseded by these.

| | The finding | Read again | The text now |
|---|---|---|---|
| A1 | the installation could precede the backup where the registry statement returns no row and "the identity is unchanged", said of the `embedding` block alone | `EmbeddingSpaceChange.scala:60-62`; `PostgresLifecycle.scala:315-316`, `:339` | the backup precedes the installation in every case: the preconditions' head (`operations.md:1375-1378`), precondition 2 (`:1401-1405`), the order's step 1 is the backup and step 2 the installation (`:1443-1448`), a backup again before the start that adopts (`:1463`). Said once, with its condition (`:1389-1393`): the first start retargets nobody if, and only if, no owner's target is a registered profile of the deployment's annotation identity on another embedding space; an unchanged `embedding` block does not establish that; the result is read in the record and the start's line. `CONTRACT.md:159` and `README.md:866` name the backup before the installation |
| B2 | the job in the place of an interrupted rebuild's member "takes" that run's decisions | `PublishedDecisions.scala:131-144`, `:223-229` | deleted: the bullet says that the rebuild reports its uncompleted members as superseded and is asked for again (`:1696-1697`) |
| B4 | an ended job "cannot be retried" | `Database.scala:235-242`; `RetryFailedJobs.scala:13-14`; `EmbeddingSpaceChange.scala:96-106` | `:1719-1723`: for as long as it is no job of its owner's target `RetryJob` answers `conflict` and **Retry failed** does not select it; after a return to its profile the retries treat it as any failed job. The two texts of the conflict and where a job stands in its place are deleted (the table of "The jobs of their sessions" has the latter). `CONTRACT.md:161` alike |
| B5 | a switch from a declared to a reported identity of the same id "queues no job"; the summaries "queue the owner's published sessions" | `EmbeddingSpaceChange.scala:60-62`, `:96-125` | `:1344`: the switch of the block's form alone retargets nobody and queues nothing; a start decides that from the stored targets, and the first start of this release can retarget owners that an earlier release left behind. The summaries say "queues jobs that embed published sessions again" (`operations.md:1314`, `:1329`, `:1346`, `:1365`, `:1765`, `README.md:866`); in the module's `manifestUrl` and `revision` the clause is deleted |
| new 1 | "the two claim-order reads … answer, with the reason `ProfileNotRun`" | `Activity.scala:105-110`, `:232-245`, `:427-442` | deleted (`:1683-1684`): the sentence names the `Activity` and `ActivityJobs` reads and the retries, which are refused, and says nothing of the claim-order reads |
| new 2 | `CONTRACT.md:163`: a rebuild's member "reuses nothing" | `PublishedDecisions.scala:219-221` | "takes no work of another run" |
| new 3 | the retried job of a carried failure "asks the annotation model for a window for which it finds neither"; an append into the unmatched window | `PublishedDecisions.scala:223-229`; `Models.scala:292-302` | `:1752-1754`: it asks the annotation model only for a window that is not wholly of published content; a window of published content whose decision does not verify fails `annotation-decision-unmatched`. `:1737-1738`: "unless the lookup finds a verified decision" |
| recorded | the small-archive warning said that the start "adopts and retargets" | `PostgresLifecycle.scala:176-181`; `EmbeddingSpaceChange.scala:60-62` | `:1569-1570`: it builds the index itself and goes on, and it can adopt and retarget |

### Runs

Inside `nix develop .#chronicle`, one sbt at a time, on one PostgreSQL cluster that the run made and removed; the
output is in the author's scratch directory (`/tmp/em-u7-s8.UCWV15`).

- `testOnly chronicle.OwnerProfileSwitchHttpTest chronicle.SearchIndexDummyTest`, on the tree of `c0fc92431` before
  its commit, 03:50:06 to 03:50:42 UTC, the 1-minute load 37 and 41: `OwnerProfileSwitchHttpTest` 6 cases (5 before
  the slice), `SearchIndexDummyTest` 44; none failed or ignored. The new case and the case with the new title are in
  the reports by their names.
- The three Nix checks that evaluate `nix/nixos/chronicle.nix`, each with stub packages (`nix build --no-link
  .#checks.x86_64-linux.<name>`), one after another, on the coordinator's word: `chronicle-modules`,
  `chronicle-models`, `chronicle-hm-server`. On `e8af3d5ed`, 03:59:47 to 04:00:52 UTC, and again on the tree of the
  texts after their first reading, before its commit, 04:10:09 to 04:11:13, and a third time on the tree of the
  texts after the last check, before its commit, 04:21:33 to 04:22:47: each exit 0 every time, and each answered the
  store path that it had, without a build step. The derivations do not depend on a description's text,
  so what the checks show of the slice is that the module evaluates with the changed file; `nix-instantiate --parse`
  of the file is ok. No check takes `docs/operations.md` or `CONTRACT.md` as input; `chronicle/README.md` is an
  input of the package `chronicle`, which needs the native artifact and is the coordinator's.
- Not run for these commits: `test.sh backend`, `test.sh clickhouse`, the native build, `scripts/verify`.

## Group 3: corrections after the review

Author's task run `cfaba860`, 2026-12-06, on the branch `agent/em-u7-g3c` from `5b2fb4865`. The review is
`evidence/U7/review-group3-1.md` (revise, two blocking findings, none against a production statement), with the
coordinator's classification beside it; C4 was added from the unit's independent mutation run. Commits: `2f8ca03c3`
(C1), `4d8c9bfa5` (C2), `1558f7e38` (C3), `435fcdb92` (C4), and the one that holds this section. They change the
test tree and one runner script: `git diff 5b2fb4865..435fcdb92` is empty for `chronicle/server/src/main`, for
`chronicle/docs/`, for `chronicle/CONTRACT.md` and for `chronicle/README.md`. What the texts need is under "For the
texts". Line numbers are of `435fcdb92`.

### C1: where the memory model takes a vector's width (finding A; U7.R27)

**The production rule**, read before the model was changed. A process judges the width of a vector by
`embedding.dimensions` of its own configuration, the one its adapters were made with:

- *the pieces of a publication*: `main/scala/chronicle/Database.scala:846`, in `PostgresArchive.writePieces`
  (`invalid`, "publication embedding");
- *the vector of a query*: `SearchPolicy.vector` (`main/scala/chronicle/Search.scala:246-249`: `invalid`, "invalid
  search vector dimension/value"), which `PostgresSearch` calls at `Search.scala:442` and `PostgresArchiveIndex` at
  `main/scala/chronicle/ArchiveIndex.scala:403`;
- *the pieces that a semantic leg ranks or counts*: `vector_dims(ch.embedding)=` `SearchPolicy.dimensions(config)`,
  beside the condition on the profile (`Search.scala:441`, `:447`, `:450`, `:494`; `ArchiveIndex.scala:363`, `:401`,
  `:406`).

**What the model did.** One `DummyArchive` serves every store object of a case (`ContractStore.under` starts it
again under another declaration), and it judged widths by the configuration of the first: `MemoryPublications` was
made with it and refused a piece of another width, and `searchConfig`, of which `MemorySearch` reads the dimensions
of a query and of a piece, was it. S6's point 12 recorded the search half ("Still the first configuration's in the
memory search") as hidden by fixtures that all have three dimensions, and S6's "Open" kept it for "a case of a
later slice". That understated it. After a start under another width the model refused every publication of that
process as well (the job stayed `Queued`, `invalid` at the stage `Publication`), so no contract case could carry a
change of width to a publication, and a change of width is the change that the campaign makes first.

**Where the model reads the width now**: from the embedding space that the archive's process declared at its start.

- `test/scala/chronicle/ArchiveContract.scala:37`, `space`: `catalog.preferred.embedding`. `catalog` is the
  declaration's of the last start (`:1007`), and `IndexProfileCatalog.current` makes a profile's space of the
  `embedding` block of a process's configuration (`main/scala/chronicle/IndexProfiles.scala:24-25`), so the space's
  dimensions are that block's.
- A publication: `test/scala/chronicle/MemoryPublications.scala:414` checks `archive.dimensions`
  (`ArchiveContract.scala:702`), and `publishGeneration` validates a publication of problems against the same
  (`ArchiveContract.scala:735`).
- A query and a piece: `test/scala/chronicle/MemorySearch.scala:108`, `:179`, `:282` and `:286` read `searchConfig`
  as before, and `searchConfig` (`ArchiveContract.scala:452`) is the first configuration with its `embedding` block
  identified by `space` (`EmbeddingAccess.identified`, as `ConfigFile.resolved` identifies a process's block,
  `main/scala/chronicle/Core.scala:142-143`). The refusal of a query is production's own: the model calls
  `SearchPolicy.vector` (`MemorySearch.scala:108`, `:282`).

**What stays.** In memory the archive is one process at a time (`test/scala/chronicle/StoreAdapter.scala:226-230`):
after `under`, every store object of the case is judged by the space of the last start, also the object that the
case had before. On PostgreSQL that earlier object stays a process of its own configuration and judges a width by
it. No case asks an earlier store object for a publication or a search by meaning after a start under another
width; the new case asks the returned one each time.

**No existing case rested on the fixed width.** No assertion of an existing case was changed, and every suite
passes with the model as it is now (the runs: `test-fast.sh`, and the whole backend).

**The case**, on both stores: `EmbeddingSpaceJobContract` (`test/scala/chronicle/EmbeddingSpaceJobTest.scala:549`), so
`EmbeddingSpaceJobDummyTest` and `EmbeddingSpaceJobTest`. That contract is the one whose cases carry a change
through the store's own worker to a publication and to what each reader is then answered, and S7's two sequences of
spaces are its neighbours; `EmbeddingSpaceStartContract` asserts a start and no job's work, and
`EmbeddingSpaceSearchContract` publishes by the port, without a worker. What the case needed of the fixtures:

- `EmbeddingSpaceCases.space(config,name,dimensions)` (`test/scala/chronicle/EmbeddingSpaceStartContract.scala:17`)
  and `EmbeddingSpaceSearchCases.rows(index,reader,expression,vector)`
  (`test/scala/chronicle/EmbeddingSpaceSearchContract.scala:44`);
- the embedder of `EmbeddingSpaceJobCases.Lane` answers vectors of its process's dimensions: the three components
  of `WindowReuseFixtures.Vectors`, and 0.5 for each further one (`EmbeddingSpaceJobTest.scala:21`, `:41-44`).
  Nothing changes for a process of three dimensions;
- the hook `ContractStore.vectorWidths(session)` (`StoreAdapter.scala:196`): on PostgreSQL the distinct
  `vector_dims` of the session's rows of `ch_search_chunks` (`test/scala/chronicle/PostgresAdapter.scala:256`), in
  memory the widths of the session's pieces that have a search entry (`ArchiveContract.scala:695`). The ClickHouse
  adapter answers `later`, as its other members without a search index do;
- a frame that each store's suite gives the case, `resized(dimensions)` (`EmbeddingSpaceJobTest.scala:104`, `:636`,
  `:653`). PostgreSQL's drops the index of the other dimensions before the case and after it (the database is the
  later suites' of its group as well; `IncrementalPublicationDifferentialTest` builds and drops the same
  `ch_search_hnsw_d4`), and asserts U7.R7 at the start.

| Step | What the case does | What it asserts |
|---|---|---|
| 1 | Under the fixtures' space of 3 dimensions: owner a's session of 64 messages, published by the store's worker; owner b's session of one message, published by the port, which stores no decision; c reads both | every piece 3 wide; a, b and c answered by a query of 3 components (search in its semantic and hybrid modes, the archive's `mode:semantic`, word search) with the three counts; a query of 4 components refused `invalid` |
| 2 | A start under the same annotation identity on a space of 4 dimensions | every owner at the other profile, epoch 1; a job for each head, `Queued`, no attempt charged; the record of the change (1 earlier profile, 3 owners, 0 jobs ended, 2 queued, 0 failures carried, 0 runs continued). On PostgreSQL also U7.R7 with 3.5: `ch_search_hnsw_d4` exists, valid, with the definition that `StoredVector.indexDefinition` builds, and `ch_search_hnsw_d3` is the relation that it was, valid |
| 3 | Before a publication, queries of 4 components | a and c refused `unavailable` with the change's detail and its two numbers (0 embedded and 1 pending; 0 and 2) on the three routes by meaning (U7.R19, U7.R22); word search answers; the counts |
| 4 | b's job is held by a claim; the worker runs a's | no annotation request, 4 embedding parts, the job `Complete`, a root publication; a's session 4 wide and b's 3 wide; a finds its session by a query of 4 components; c is still refused (1 embedded, 1 pending) |
| 5 | The claim's lease ends; the worker runs b's job | `Failed`, `annotation-decision-unmatched` at the stage `Annotation`, one line "window decision unmatched"; b's generation and its width as they were; b's searches by meaning are answered with no session, and its counts are 0, 0, 1; c is answered with a's session, without a refusal (U7.R20) |
| 6 | A query of 3 components under the space of 4 | refused `invalid`, "invalid search vector dimension/value", on the three routes |
| 7 | A start under the first configuration again (U7.R24) | every owner at the first profile, epoch 2; b's session, never replaced, gets no job and is found by a query of 3 components from the start on; a's is pending until its job of the first profile, queued again, embeds it with 3 components (no annotation request, 4 parts); a query of 4 components refused `invalid` |

**What failed first.** In memory, on the model as it was (04:13 UTC): the new case alone of the suite's 12, at step
4, where the job was `Queued` with one attempt, `invalid` at the stage `Publication`. With the publication's check
corrected alone (04:17): the same case, at the first question of step 4, where the search of a in its semantic mode
was refused `invalid`, "invalid search vector dimension/value". Those are the two halves that the review names. On
PostgreSQL the case passed as it was first written (04:14, `EmbeddingSpaceJobTest` 17 cases), before the model was
changed. No expectation of the case was changed after it was first written: its text of the first run is the
committed one.

### C2: the fixtures open only a database that their runner made (finding D)

**What was missing.** `PostgresAdapter.database` compared the configuration's URL with `CHRONICLE_TEST_JDBC`, the
variable of which `Fixtures.config()` makes that URL, and `unregistered`, the reset that 39 other files of the test
tree call on a connection of their own, checked nothing. So a test JVM whose variable named a database that no
runner made migrated it, emptied the archive's tables and, since S7, removed every user that the fixtures'
configuration does not declare. S7's notes describe what the reset removes and do not say that nothing tied it to
a database of the run.

**The form, and why.** The ClickHouse fixture's
(`shared/clickhouse-runtime/src/test/scala/ponygirls/clickhouse/OwnedServer.scala:25-37`; its runner writes the
file at `nix/tests/with-owned-clickhouse.py:503`): a variable names the runner's root directory, and the file
`.owned-test-only` of that directory holds a marker word and the URL that the runner serves. It is the repository's
interlock for a JVM fixture, its marker names URLs, and Chronicle's runner serves one URL for each group. The other
precedent (`nix/tests/with-owned-postgres.py:167`, `:194`, read by `chronicle/scripts/test-raw-compat.sh:24-36`)
marks a root without a URL, under `PONYGIRLS_OWNED_FIXTURE_ROOT` and the word `ponygirls-owned-test-v1`, and names
its database in a descriptor; its names are not reused, so that neither fixture's marker is taken for the
other's. Chronicle's: the variable `PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT`, the same file name, the word
`ponygirls-owned-chronicle-postgres-test-v1`, one line for each database.

**The runner.** `chronicle/scripts/test-postgres.sh:47-50` writes the file into the root that it already makes, one
line for each group's URL, and exports the root. The other places that start Chronicle's JVM suites, found by a
search for `CHRONICLE_TEST_JDBC`, `CHRONICLE_TEST_GROUP_JDBC`, `test-postgres.sh` and `scripts/sbt.sh` outside the
Scala sources:

| Place | What it does |
|---|---|
| `chronicle/scripts/test.sh:16` (`backend`); `nix/tests/jvm-suites.nix:46` (`chronicle-backend-full`) | call the script |
| `build.sbt:299-312` | reads `CHRONICLE_TEST_GROUP_JDBC`, which only the script sets, and gives each group's JVM its `CHRONICLE_TEST_JDBC`; the root's variable reaches those JVMs with the rest of the script's environment (the whole backend run: 16 groups, no suite refused). Not changed |
| `chronicle/scripts/test-fast.sh:14` | unsets the variable: no database |
| `chronicle/scripts/test-codecs.sh:7`, `chronicle/scripts/test-clickhouse.sh:22` | set no such variable |
| `shared/retrieval-postgres/scripts/test-postgres.sh:17`, `nix/tests/shared-jvm.sh:33` | the same variable's name for the suites of other modules, which have no fixture of Chronicle's: not changed |

**The checks.** One function decides, `PostgresAdapter.owned(environment)` (`PostgresAdapter.scala:32-36`): a URL is
the runner's own where a line of the marker file names it; with no root, no file or no such line it is not. It is
pure but for reading the file, and a JVM reads it once (`own`, `:38`). A URL is compared without what a driver
reports beside a database's name (the parameters from `?` on, and the prefix of a fixture's wrapping driver).
`admit` (`:40`) raises an `IllegalStateException` with one sentence that names the runner (`unowned`, `:25`); it is
no `DomainError`, so that no case takes it for a refusal of the product that it expects.

- (a) *Where a suite first asks for its database*: `PostgresAdapter.named()` (`:45`), the one place where the
  variable becomes a URL. `Fixtures.config()` takes its URL from it (`test/scala/chronicle/Fixtures.scala:105-106`)
  and `required()` asks it (`:49`). A URL that is given and not named by the marker fails the case; it never skips
  it.
- (b) `PostgresAdapter.database`, before the database is opened (`:136-138`), beside the refusal of a configuration
  that names another database than the variable's.
- (c) `PostgresAdapter.unregistered`, before its first statement, by the URL that the connection's driver reports
  (`:87`). Its two parts with the deletions (`registry`, `undeclared`) are private.

**Which suites open the database without `required()`.** The convention that every PostgreSQL suite calls it does
not hold in the tree. It is called by `PostgresAdapter.database` (so by the PostgreSQL leg of every contract, by
`CurrentIndexDatabase.withDatabase` and by `OwnerProfilePostgres.withDatabase`), by `OwnedDatabase.scala`, and in the
files of six suites (`EmbeddingPartRetirementTest`, `SearchWordsMigrationTest`, `SearchWordsStorageTest`,
`SharedCredentialsCheckTest`, `StartTimeDomainCheckTest`, `WordRulePostgresTest`). 52 other files test the
variable's presence themselves, in 59 places, before they open the database by a fixture of their own or by one
that several suites share:
`AccountAuthorityTest`, `AccountHttpCharacterisationTest`, `AccountHttpTest`, `ArchiveApplicationTest`,
`ArchiveContentBoundaryTest`, `ArchiveHeadCandidateTest`, `ArchiveIndexTest`, `ArchiveLexicalIndexTest`,
`ArchiveLiteralWitnessTest`, `ArchiveProjectionTest`, `ArchiveRelevanceTest`, `ArchiveSearchTest`,
`BrowserWebSocketTest`, `ChronicleJdbcRuntimeTest`, `ClaimOrderLaneTest` (`ClaimOrderPostgres`, the fixture of the
claim order's suites), `CollectorProgressHttpTest`, `CursorWebSocketTest`, `DashboardOperationsTest`,
`EpochDownScriptTest`, `EpochIngestTest`, `EpochReadDifferentialTest`, `EpochSchemaTest`, `GenerationLineageTest`,
`HttpTest`, `IncrementalPublicationDifferentialTest`, `IndexProgressTest`, `IndexedSearchSnapshotTest`,
`IndexedSearchTest`, `JobOperationsHttpTest`, `LegacyFreeCheckTest`, `LiveMcpGraphTest`, `LoginAttemptsHttpTest`,
`NulIngestionTest`, `OperationRecordHttpTest`, `OversizeGuardTest`, `OwnerProfileSwitchHttpTest`,
`OwnerReindexActionsTest`, `PersistentBrowserSessionTest`, `PostgresBehaviorTest`, `ReadSourceFixture` (the fixture
of the read-source suites), `RetryFailedActionsTest`, `RetryFailedJobsTest`, `SemanticLegBudgetTest`,
`SnapshotAdmissionTest`, `StagedGenerationTest`, `StaticTokenTest`, `StreamedPublicationDifferentialTest`,
`StreamedSourceTest`, `TokenVisibilityTest`, `UploadProtocolTest`, `VersionedSearchTest`, `WindowReuseTest`. So check
(a) is not in `required()` alone. It is where all of them get the URL: the variable's value is read in one place
of the test tree (`PostgresAdapter`, `runnerDatabase`), a `Config` is constructed in one (`Fixtures.scala:111`), and
every other URL that a suite opens is made of that configuration's (parameters added, a wrapping driver's prefix,
another database of the same cluster). A consequence: in a JVM whose variable names a database that is not its
runner's, every case that builds the fixtures' configuration fails with the refusal, a memory case too.

**The reviewer's sequence, once before and once after** (`repro.sh` in the scratch directory; a cluster of the
author's, made and started as the runner makes one, with `log_connections=on`). Run A, with the marker:
`ClaimOrderTest`, which leaves the user `d` with its rows (S7's part B). Run B, the marker file removed and the root's
variable unset, `CHRONICLE_TEST_JDBC` still naming the database: the first case of `HttpTest`. psql before and
after B:

| | Before B | After B, before the interlock | After B, with the interlock |
|---|---|---|---|
| B's exit status | | 0 (the case passed) | 1: `IllegalStateException`, the refusal, raised in `PostgresAdapter.admit` from `named` |
| `ch_users` | a, b, c, d | a, b, c | a, b, c, d |
| `ch_owner_targets`, `ponygirls_account_users` | a, b, c, d | a, b, c | a, b, c, d |
| `ch_ingest_receipts` by owner | 2 each of a, b, c, d | 2 each of a, b, c | 2 each of a, b, c, d |
| `ch_sources` by owner | 2 each of a, b, c, d | none | 2 each of a, b, c, d |
| `ch_schema_migrations` | 25 rows | the same 25 | the same 25 |
| `ch_security_epoch.revision` | 78 | 88 | 78 |
| connections that the server authorized during B | | 6 | 0 |

**The interlock's cases** (`test/scala/chronicle/PostgresAdapterInterlockTest.scala`, 5 cases, no database; the suite
is in `chronicle/scripts/fast-suites.txt:54`): the case that was there (another database than the variable's is
refused, `foreignDatabase`); no root, a root without the file, a file that names other URLs or holds the URL without
the marker word, a file that names the URL among those of other groups, and a URL that only begins or ends as a
named one; the URL with and without the parameters and the prefix that a driver reports, and a URL that is no
PostgreSQL URL; the adapter refuses a configuration of the variable's own URL where the marker does not name it,
before it opens that database; the reset refuses a connection whose reported URL the marker does not name, before
its first statement (a connection that fails the case at any other call).

**How one PostgreSQL suite is run now.** The repository has no script that makes a cluster for one suite:
`chronicle/scripts/test-postgres.sh` takes no suite and runs all of them (`:55`), and the README's inner loop names
`scripts/sbt.sh 'testOnly chronicle.SuiteName'` from `chronicle/`, which skips the PostgreSQL cases without
`CHRONICLE_TEST_JDBC`. None was added. A developer who gives that variable a cluster of their own now also marks
the cluster as theirs: with `$base` the cluster's directory and `$url` its database's JDBC URL,
`printf 'ponygirls-owned-chronicle-postgres-test-v1 %s\n' "$url" > "$base/.owned-test-only"` once, and then
`CHRONICLE_TEST_JDBC="$url" PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT="$base" scripts/sbt.sh 'testOnly chronicle.SuiteName'`.
The campaign's helper for one suite on an owned cluster (`evidence/AO5/landing-defect/suites.sh`, outside the
repository) needs the same two lines after its export of the URL.

**What the interlock does not do.** The marker is a file that whoever starts a JVM can write: it stops a variable
that points at the wrong database, and no intent. With the variable unset `Fixtures.config()` still names a fixed
local URL, as before (`Fixtures.scala:106`); a suite is kept from it by its own test of the variable's presence, by
`required()` in the adapter, and by (c).

### C3: two assertions (the review's section E)

- **N16's last assertion** (`EmbeddingSpaceSearchContract.scala:222-223`). It subtracted the expected hit before
  it compared, because owner b read a's sessions on PostgreSQL alone (the hook `share` is a group of the two there
  and one way in memory, `StoreAdapter.scala:200-201`). Now a's sessions are shared with b on both stores, and the
  assertion is that b's semantic and hybrid searches answer with exactly the session of the deployment's space:
  `Right(Set(kept))` in place of `….map(_-kept)` compared with `Right(Set.empty)`. It strengthens an assertion that
  S6 wrote. Seen to fail: with the hits of a search by meaning narrowed to the reader's own sessions, by hand, in
  `Search.scala` and in `MemorySearch.scala`, N16 failed at that line on both stores (obtained `Right(Set())`),
  beside N13, N14 and N28; under the assertion as it was, the same change failed those three and not N16. The
  change was not committed.
- **U7.R14 after two changes** (`test/scala/chronicle/EmbeddingPartRetirementTest.scala:149`, `:156-171`). The
  specification promises it: a job reads, of the runs that it continues, "the decisions and references at their
  coordinates" (the specification's line 1281), the table of E1's condition has the row "references to decisions
  stay" (line 1295), and U7.R30 says that the second run "holds what it had taken as references" (lines 634 to
  636). The case now asserts
  both halves after the second start has given the second profile's job another run and the removal has taken that
  run's embedding parts: the references of the run that is no job's any more are there
  (`ContractStore.references(job,run)`, a new hook: `StoreAdapter.scala:299`, `PostgresAdapter.scala:403`,
  `MemoryPublications.scala:188`; the ClickHouse adapter answers `later`), and the read of each of the two windows
  under a claim of the third profile's job takes the first run's decision through them (`WindowDecision.Reused`,
  recorded as that job's references). Seen to fail: with the references of an ended run deleted at the removal, by
  hand, on both stores, the case failed in memory at the new assertion alone (the suite's assertions as they were
  passed all 25 under the same change), and on PostgreSQL at an assertion that was there, `:86` (that leg's
  `decisions` reads every row of `ch_index_checkpoint_refs`), with two other cases of that leg. Not committed.

### C4: a revision of another epoch that holds as many messages as the published one, or more (U7.R13)

The mutation run's one survivor: with `pr.epoch=cr.epoch` made always true in `PublishedDecisions.published`
(`main/scala/chronicle/PublishedDecisions.scala:89`) every suite passed, because both cases of a replaced content
replace it with fewer messages, so that `pr.message_count<=cr.message_count` already answers. Production is right;
the cases did not hold it. Two cases were added, each on both stores, and no existing assertion changed:

- `PublishedDecisionContract` (`test/scala/chronicle/PublishedDecisionContract.scala:349`): a published revision of
  one message with its decision of window 0; the content replaced by one other message for owner a and by two for
  owner b. For a claim of each head, under the publication's own profile and under another embedding space:
  `publishedContent` is none, the read of window 0 is `Undecided`, and the job has no reference.
- `EmbeddingSpaceJobContract` (`EmbeddingSpaceJobTest.scala:306`): 64 published messages replaced by 64 others, and
  by 70; under another space the worker asks the annotation model for every window (`y0`; `z0`, `z64`), embeds
  every piece, records no reference, logs `reusedDecisions=0` and no "window decision unmatched", and both jobs are
  `Complete` and published.

Read by psql after each case on PostgreSQL: every revision has an epoch, and the replacing revision's is another
than that of the revision which it replaced (1 and 1 message, 1 and 2; 64 and 64, 64 and 70).

Seen to fail by the mutation itself, applied to the production statement and not committed. With it alone, on
`435fcdb92`: `PublishedDecisionPostgresTest` failed 1 of 17, the new case at `PublishedDecisionContract.scala:372`
(both claims read the publication, `PublishedContent(…,1,1)`), and `EmbeddingSpaceJobTest` 1 of 18, the new case at
`EmbeddingSpaceJobTest.scala:322` (both jobs `Failed`, `annotation-decision-unmatched` at the stage `Annotation`).
The two memory legs passed: they do not execute the statement. **The memory model has the condition**
(`MemoryPublications.scala:103`): the new cases pass in memory as it is, and in the first run, which made the same
change to that line as well, the memory legs failed their new cases at the same two lines. No defect of the model
was found. Each file was restored after its run; the diff of `chronicle/server/src/main` was empty before the
commit and is empty at the end.

### For the texts (S8), and for the leg tables

- **`chronicle/README.md:62-65`**, the inner loop's sentence on one suite: a PostgreSQL suite run by `testOnly`
  needs, beside `CHRONICLE_TEST_JDBC`, the runner's marker for that database (the two commands above); without it
  every case that builds the fixtures' configuration fails with "refused: no database of this run's own:
  chronicle/scripts/test-postgres.sh names the databases that it made in the file .owned-test-only of its root
  directory (PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT), and Chronicle's PostgreSQL fixtures, which migrate and empty
  a database, open no other", and nothing is opened or written.
- **The leg tables** (D5): `EmbeddingSpaceJobContract` is 13 cases in memory and 18 on PostgreSQL,
  `PublishedDecisionContract` 10 and 17 (7 of them the PostgreSQL suite's own); the others are as S7 left them.
  `PostgresAdapterInterlockTest` has 5 cases.
- The corrections add no suite, so the runner's groups are as S6 left them.

### Open

- The memory archive is one process at a time, for a vector's width as for the profiles ("What stays", above).
- `test.sh clickhouse`, `scripts/verify` and a native build were not run for the corrections. The ClickHouse
  adapter compiles with its two new members; the contracts that got cases have no leg on ClickHouse.

### Runs

Each inside `nix develop .#chronicle`, one sbt at a time; a PostgreSQL run on one cluster that the run made, marked
and removed; times in UTC on 2026-12-06; outputs in the author's scratch directory (`/tmp/em-u7-g3c.9GvD72`).

- **C1**: the two failures and the first PostgreSQL run above (04:13, 04:14, 04:17); then
  `EmbeddingSpaceJobDummyTest` 12 cases, none failed (04:19), and `chronicle/scripts/test-fast.sh`, 85 suites, 1,001
  cases, none failed or ignored (04:24).
- **C2**: the sequence before (04:28) and after (04:41); `PostgresAdapterInterlockTest` 5, `HttpTest` 3,
  `ClaimOrderTest` 7, `ClaimOrderMigrationTest` 6, `OwnerProfilePostgresTest` 8, `CursorWebSocketTest` 8, in one run
  on one cluster: 6 suites, 37 cases, none failed (04:43).
- **C3**: `EmbeddingSpaceSearchDummyTest` 7, `EmbeddingPartRetirementDummyTest` 25,
  `EmbeddingSpaceSearchPostgresTest` 10, `EmbeddingPartRetirementTest` 48, none failed (04:48). The first change by
  hand: 4 of 7 and 4 of 10 failed with the new assertion (04:49), 3 and 3 with the earlier one (04:51). The
  second: 1 of 25 and 3 of 48 failed (04:54); with the suite's file as it was, in memory, none of 25 (04:56).
- **C4**: with the statement and the model's line changed together, each of `PublishedDecisionDummyTest` (10
  cases), `PublishedDecisionPostgresTest` (17), `EmbeddingSpaceJobDummyTest` (13) and `EmbeddingSpaceJobTest` (18)
  failed its new case and no other (05:02); restored, none failed (05:04). Each new case alone on PostgreSQL, with
  psql after it (05:22). On `435fcdb92`, the statement's mutation alone (05:41): the two PostgreSQL suites failed
  1 case each and the two memory suites none; restored (05:43): 10, 17, 13 and 18, none failed.
- **On `435fcdb92`** (05:05 to 05:10): in one run on one cluster, the start, job, search and part-retirement suites
  of both stores, both `PublishedDecision…` suites, `PostgresAdapterInterlockTest`, `HttpTest`, `ClaimOrderTest`,
  `ClaimOrderMigrationTest`, `OwnerProfilePostgresTest`, `CursorWebSocketTest`, `ReindexCohortTest` and
  `IncrementalPublicationDifferentialTest`: 18 suites, 239 cases, none failed or ignored; then `test-fast.sh`, 85
  suites, 1,007 cases, none failed or ignored (1,000 at S7's end, and the 7 new cases of the memory legs and of
  the interlock).
- **The whole backend** (`chronicle/scripts/test.sh backend`), once, on the coordinator's word, on `435fcdb92`,
  05:28:39 to 05:35:15, the 1-minute load 19.8 at its start and 20.9 after its end (between 21 and 34 at four
  readings on the way): PASS in 395 s, 16 groups, 257 suites, 2,870 cases, none failed or ignored (2,860 at S7's
  end, and the 10 new cases: C1's on two legs, four of the interlock, C4's two on two legs each). No suite was
  refused: the refusal's sentence is nowhere in the log,
  `chronicle/target/test-runs/20261206T052840Z.fU5SR4/backend.log` in the worktree (an ignored directory).
- **Afterwards**: `pgrep -af 'postgres -D'` shows no cluster of these runs, and the roots that they made
  (`em-u7-g3c-pg.*`, `repro-pg.*`, the backend run's `chronicle-pg.*`) are removed; the clusters that are left
  are other parties'.

## Group 3: the close after the reviewer's check (Z1)

The same author, 2026-12-06, on `agent/em-u7-g3c` from `fb4cabb0f`. The check is
`evidence/U7/review-group3-check-1.md`: A / C1 closed, E's two points addressed, C4 covered, nothing weakened, and
**D / C2 not closed by one blocking point**, which the coordinator ruled on in `campaign/unit-U7-group3-close.md`
(Z1). Commits: `ccb421156` (the correction) and the one that holds this section. The test tree alone: no production
line, no port, no migration, and the runner's script is as `4d8c9bfa5` left it. Line numbers are of `ccb421156`.

### What was wrong

`PostgresAdapter.owned` took a URL from `jdbc:postgresql://`, wherever that stood in it, up to the first `?`, and
compared that text with the marker's lines. The section above said of it: "A URL is compared without what a driver
reports beside a database's name (the parameters from `?` on, and the prefix of a fixture's wrapping driver)". For
the parameters that is false: PostgreSQL's driver takes its destination from them too. So a JVM whose variable
held a marked URL with such a parameter was admitted at `named()`, `Fixtures.database` opened the URL as it was
given (`test/scala/chronicle/Fixtures.scala:71-83`), and `unregistered` admitted the connection by the URL that the
driver reported, which is the given one: the fixtures would have migrated, emptied and reset the database that the
parameter names.

**The driver's own answer**, by the reviewer's probe: `org.postgresql.Driver.parseURL(url, new Properties())` of
the repository's PGJDBC 42.7.14 (`build.sbt:95`), one run, no network and no cluster (`Probe.java` and its output
in the scratch directory). It is the reason for the ruling; no case depends on the driver.

| After `jdbc:postgresql://127.0.0.1:39101/chronicle` | The driver's destination, and what else it set |
|---|---|
| nothing | `127.0.0.1:39101/chronicle` |
| `?PGPORT=39102` | `127.0.0.1:39102/chronicle` |
| `?PGDBNAME=other` | `127.0.0.1:39101/other` |
| `?PGHOST=10.0.0.9` | `10.0.0.9:39101/chronicle` |
| `?pgport=39102` | `127.0.0.1:39101/chronicle`, and a property `pgport` |
| `?port=39102`, `?Port=39102` | `127.0.0.1:39102/chronicle` |
| `?host=10.0.0.9`; `?dbname=other` | `10.0.0.9:39101/chronicle`; `127.0.0.1:39101/other` |
| `?currentSchema=a&PGPORT=39102` | `127.0.0.1:39102/chronicle`, `currentSchema=a` |
| `?PGPORT=39102&PGPORT=39103` | `127.0.0.1:39103/chronicle` |
| `?currentSchema` | the same destination, `currentSchema` empty |
| `?PGPORT` | no URL (an invalid port) |
| `?`; `?&&currentSchema=a&` | the same destination; `currentSchema=a` |
| `?currentschema=a`; `?OPTIONS=…`; `?%50GPORT=39102` | the same destination, and a property of that very name |
| `?options=a?PGPORT=39102` | the same destination, `options=a?PGPORT=39102` |

So the driver compares a parameter's name exactly, letter case included, and does not decode it; it takes three
more names, the keys of a service file (`host`, `port`, `dbname`), in any letter case; a parameter without a value
is its name with an empty value; of a repeated name the last value holds; a parameter with nothing in it is passed
over; and only the first `?` of a URL begins the parameters. The coordinator's probe adds that `service=` reads a
service file (`evidence/U7/group3-corrections/coordinator-driver-probe.txt`); that one was not run again here.

### The ruling, as built: two closed lists in place of the cut

`PostgresAdapter.owned` (`test/scala/chronicle/PostgresAdapter.scala:58-69`) is still the one function that decides,
pure but for reading the marker file; `named()` (`:78`), the adapter's check (`:169-171`) and the reset's (`:120`)
are where they were. A URL names a database of the runner's only where all three hold:

1. **Before `jdbc:postgresql://`** stands nothing, or exactly one prefix of the list below. A URL of another scheme
   that holds a marked URL later in its text was taken from that place on; it is refused now.
2. **The text from there up to the first `?`** is a line of the marker, as before.
3. **Every parameter after that `?`** has a name of the list below. Any other name makes the URL name no database
   of the runner's, whatever its value; no list of the driver's own names is kept.

**The prefixes** (`wrappers`, `:31`; `ownWrappers` with `ownName`, `:34-36`): one for each prefix that a JDBC driver
of the test tree accepts. The tree has eight implementations of `java.sql.Driver` (a search for `extends Driver`,
`new Driver` and `java.sql.Driver` over `chronicle/server/src/test`), each of which takes its prefix off and gives
the rest to PostgreSQL's driver.

| Prefix | Stated at | Registered at |
|---|---|---|
| `jdbc:chronicle-source:` | `ReadSourceFixture.scala:27` (`SourceProbe`) | `ReadSourceFixture.scala:129`, `EpochReadDifferentialTest.scala:118`, `StreamedSourceTest.scala:61` and `:86`, `ActivityClaimOrderTest.scala:480` |
| `jdbc:measure-source:` | `CheckpointSnapshotBudgetTest.scala:15` | `:44` |
| `jdbc:chronicle-snapshot:` | `IndexedSearchSnapshotTest.scala:18` | `:95` |
| `jdbc:chronicle-account-characterisation:` | `AccountHttpCharacterisationTest.scala:64` | `:186` |
| `jdbc:chronicle-login-attempts:` | `LoginAttemptsHttpTest.scala:50` | `:185` |
| `jdbc:chronicle-counted:`, a UUID, `:` | `RetryFailedActionsTest.scala:93` | `:99` |
| `jdbc:chronicle-delayed:`, a UUID, `:` | `RetryFailedActionsTest.scala:157` | `:162` |
| `jdbc:chronicle-postwrite:`, a UUID, `:` | `RetryFailedActionsTest.scala:208` | `:214` |
| `jdbc:chronicle-rollback-failure:`, a UUID, `:` | `RetryFailedActionsTest.scala:232` | `:234` |
| `jdbc:owner-actions-`, a UUID, `:` | `OwnerReindexActionsTest.scala:190` | `:191` |
| `jdbc:heartbeat-`, a UUID, `:` | `BrowserWebSocketTest.scala:273` | `:296` |

The last six are of drivers that a case registers under a name of its own: the UUID is taken as `java.util.UUID`
prints one (lower case, 8-4-4-4-12), and nothing else stands in its place.

**The parameters** (`parameters`, `:44`): the names that the fixtures append to a URL that they open, found by a
search of the test tree for every place that puts `?` or `&` after a JDBC URL.

| Name | Appended at |
|---|---|
| `currentSchema` | `Fixtures.scala:96` (`ownSchema`); `PostgresAdapter.scala:554`, `:618` (the schemas of the activity's and the hints' fixtures); `RetryFailedJobsTest.scala:33`; `EmbeddingIdentityStartTest.scala:366`, `:394`; `IndexProfilesTest.scala:47`, `:79` |
| `options` | `ArchiveIndexTest.scala:124`; `ArchiveSearchTest.scala:288`; `ArchiveHeadCandidateTest.scala:20`; `EmbeddingIdentityStartTest.scala:500`; `EpochSchemaTest.scala:231` |
| `ApplicationName`, `assumeMinServerVersion` | `ArchiveHeadCandidateTest.scala:224` |

None of the four is a name by which the driver takes a host, a port, a database, a service file or a socket
factory. Not listed: `socketTimeout`, which `ChronicleJdbcRuntimeTest.scala:31` appends to a URL that production's
validation is to refuse; nothing opens that URL. Production appends nothing: it refuses a URL that holds a `?`
(`shared/service-runtime/src/main/scala/ponygirls/runtime/JdbcConfig.scala:62`) and opens the configured URL with
properties (`JdbcTransactionEngine.scala:423`).

**How a parameter is read**: as the driver reads it. The parameters are divided at `&`; a name ends at the first
`=` of its parameter, or is the whole of it; a name is compared exactly, letter case included, and is not decoded.
So a name of the list in another letter case is another name, and so are the service file's keys in every
spelling. The three things that the ruling left to decide:

- *a parameter without a value* is judged by its name, since the driver takes it as that name with an empty value:
  `?currentSchema` names the runner's database, `?PGPORT` does not;
- *a repeated name* is judged at each place it stands, since the driver keeps the last value: two `currentSchema`
  name the runner's database, and a name outside the list between two of it does not;
- *a parameter with nothing in it* (a `?` with nothing after it, an `&` at the beginning or at the end, two in a
  row) is refused, though the driver passes over it: it has no name of the list, and the fixtures write none.

A value is never read: `?options=PGPORT=2`, and a second `?` with what follows it, are the value of `options`, for
the driver as for the interlock.

### What failed first

The new assertions are in the interlock's five cases; none was added. Before the correction, on `fb4cabb0f` with
the test's file alone changed, on a marked cluster (06:10 UTC): `PostgresAdapterInterlockTest` failed 3 of 5.

| Case | Assertion | Before the correction |
|---|---|---|
| the third, whose title now states the two lists (`PostgresAdapterInterlockTest.scala:54`) | 33 URLs that are each to name no database of the runner's (`:85`): the reviewer's two (`?PGPORT=2`, `?PGDBNAME=another`); `PGHOST`, `service`, `socketFactory`; `port`, `Host`, `dbname`; a name outside the list before, between and after names of it, without a value, and one that names no destination (`socketTimeout`); a name of the list in another letter case and encoded; a parameter with nothing in it, in four places; before the URL another scheme, another driver's URL that holds this one, a prefix of the tree twice, two of them, one with more and one with less text, a blank, and a case's own name without its UUID, with another text for it, with the UUID in upper case and with more after it | all 33 admitted (`true`) |
| the same | 20 URLs as the fixtures write them, which are to name it (`:72`): each of the four names, together, without a value, repeated; a value that holds `PGPORT=2`; each of the eleven prefixes | admitted, as now |
| the fourth, the adapter's check (`:99-105`) | a configuration and a variable that hold the marked URL with `?PGPORT=2` are refused before the database is opened | not refused: the adapter went on to open the database, and failed in production's validation of a URL with a `?` (`JdbcConfig.scala:62`) |
| the fifth, the reset's check, in a JVM of the runner (`:114-119`) | a connection that reports that JVM's own URL with `?PGPORT=1` is refused before the first statement | not refused: the reset reached the database (`Connection.prepareStatement`, from `PostgresAdapter.registry`) |

The five URLs that the third case admitted before and the four that it refused are asserted as they were, and so
is every other assertion of the suite.

### What the runs can and cannot show

No check of the tree is given a URL with a wrapping driver's prefix today: each of those drivers gives PostgreSQL's
driver the URL without its prefix (`ReadSourceFixture.scala:41`, `CheckpointSnapshotBudgetTest.scala:20`,
`IndexedSearchSnapshotTest.scala:27`, `AccountHttpCharacterisationTest.scala:73`, `LoginAttemptsHttpTest.scala:61`,
`RetryFailedActionsTest.scala:125`, `OwnerReindexActionsTest.scala:160`, `BrowserWebSocketTest.scala:279`), so the URL
that a connection reports has none, the variable of a runner has none, and the adapter's check takes the variable's
URL alone. Seen once: with no prefix admitted at all, by hand, the twelve suites of those drivers passed (151 cases;
not committed). So a whole run shows that no parameter which the tree appends to a URL that reaches the reset is
missing from its list, and it cannot show that of the prefixes: their list rests on the search above.

### For the texts, and what stays open

- Nothing changes in the sentence for `chronicle/README.md` of the section above, and the interlock's suite still
  has 5 cases. A developer's own URL in `CHRONICLE_TEST_JDBC` is refused with the same sentence when it carries a
  parameter outside the four names.
- `Fixtures.database` opens a decorated URL as it is given and asks nothing itself: the ruling keeps the checks at
  their three places. A wrongly set variable is refused at `named()` before any configuration exists; a suite that
  itself appended a destination to a URL would be stopped at the reset's check, after its start had migrated.

### Runs

Each inside `nix develop .#chronicle`, one sbt at a time; a PostgreSQL run on one cluster that the run made, marked
and removed; times in UTC on 2026-12-06; outputs in `/tmp/em-u7-g3c.9GvD72/close`.

- **Before the correction** (06:10): `PostgresAdapterInterlockTest` on a marked cluster, 5 cases, 3 failed (above).
- **After it** (06:12): the same, 5 cases, none failed.
- **The suites that open PostgreSQL through a decorated URL** (06:14 to 06:19), in one run on one marked cluster:
  the interlock's suite; by parameters `ArchiveIndexTest` 6, `ArchiveHeadCandidateTest` 8,
  `EmbeddingIdentityStartTest` 15, `EpochSchemaTest` 8, `RetryFailedJobsTest` 18, `IndexProfilesTest` 6,
  `EmbeddingSpaceStartPostgresTest` 27, `EmbeddingPartRetirementTest` 48, `ActivityPostgresTest` 21,
  `ExpressionHintsPostgresTest` 12, `SearchRulesPostgresTest` 29, `ArchiveSearchTest` 13; by a wrapping driver
  `TagSearchTest` 5, `McpSourceAdmissionTest` 15, `EpochReadDifferentialTest` 3, `StreamedSourceTest` 4,
  `ActivityClaimOrderTest` 19, `CheckpointSnapshotBudgetTest` 5, `IndexedSearchSnapshotTest` 1,
  `AccountHttpCharacterisationTest` 20, `LoginAttemptsHttpTest` 30, `RetryFailedActionsTest` 11,
  `OwnerReindexActionsTest` 16, `BrowserWebSocketTest` 22. 25 suites, 367 cases, none failed or ignored.
- **No prefix admitted, by hand** (06:20 to 06:23): the twelve suites of the wrapping drivers, 151 cases, none
  failed; the file put back.
- **`chronicle/scripts/test-fast.sh`** (06:24 to 06:25), on the tree of `ccb421156`: 85 suites, 1,007 cases, none
  failed or ignored.
- **The whole backend** (`chronicle/scripts/test.sh backend`), once, on the closing head `ccb421156`, started on the
  coordinator's word while no run of Chronicle's two lanes was in flight on the host: 06:43:03 to 06:49:37, the
  1-minute load 8.3 at its start and 13.1 after its end (between 13 and 20 at five readings on the way): PASS in
  391 s, 16 groups, 257 suites, 2,870 cases, none failed or ignored, the numbers of the run before the correction.
  No suite was refused: the refusal's sentence is nowhere in the log,
  `chronicle/target/test-runs/20261206T064306Z.yeerUk/backend.log` in the worktree (an ignored directory). The
  interlock's suite ran there in a JVM of the runner, 5 cases.
- **Afterwards**: `pgrep -af 'postgres -D'` shows no cluster of these runs, and the roots that they made are
  removed.

## Group 3, slice S8, its end: the runs on the merged tree, a sentence of the README, the leg tables

Author's task run `a1e16d8b`, 2026-12-06, after the texts' last check (`4e388b0ab`). The coordinator merged into
this worktree, by his own hand: `b847857fc` (the corrections of group 3 after the review), `3f59eedf1` (the
campaign's line, `433ab9465`, which holds main up to `b39465da8`: unit U9's statement for many matches and its
cases), and later `949b8d3ef` (the close of the corrections) and `35cb6bd52` (one line in a fixture of unit U9's
suite). The author's commits of this part: `60f429f40`, `3827b25e5` and the commit that holds this section.
**No behaviour changes**, and no assertion.

### The README's sentence on one PostgreSQL suite

`chronicle/README.md:64-82` (the inner loop's sentence on one suite, and the paragraph after it): with
`CHRONICLE_TEST_JDBC` set the fixtures open the database only when the marker file of the runner's root names it,
what the failure is without that, and the two commands for a cluster of one's own. The wording is the corrections'
author's, passed by the coordinator; read from the test tree: `PostgresAdapter.scala:15-25` (the two variables, the
file, the marker word, the refusal's message), `:58-69` (`owned`), `:73` (`admit`), `:78` (`named`), `:82-85`
(`required`: without the variable a case is skipped); `Fixtures.scala:105-106` (the configuration takes its URL
from `named`); `chronicle/scripts/test-postgres.sh:49-52` (the runner writes the marker and unsets the variable).

`60f429f40` wrote of the marker's line "(the URL without parameters from `?` on)", read from `owned` as it was
then, a cut at the `?`. The close of the corrections (`949b8d3ef`) changed the rule: the text up to the first `?`
must be a line of the marker, and a parameter of another name than the four of `PostgresAdapter.parameters` (`:44`)
refuses the URL whatever the marker holds. The parenthesis is corrected in this commit, on the coordinator's word
and from `:58-69` read again: "(the plain URL, `jdbc:postgresql://host:port/database`, which the variable is given:
a parameter of another name than the four that the fixtures append, `currentSchema`, `options`, `ApplicationName`
and `assumeMinServerVersion`, refuses the variable's URL whatever the file holds)". Not said in the README: what
may stand before `jdbc:postgresql://` (the wrapping drivers of the test tree, `:31-36`), which no developer's
variable holds.

### One reconcile of the merge in this unit's test tree

`3827b25e5`, by the coordinator's ruling: `EmbeddingSpaceSearchPostgresTest.scala:58` gives `LexicalRanking` its
fourth argument, the product's window (`SearchPolicy.rankedWindow`). Unit U9 gave `LexicalRanking` the parameter
`window` without a default (`Search.scala:303-312`); this unit's suite of slice S6 built one with three, and the
merged tree did not compile. The route of that suite is the product's ranking with every text sent to the
statement for many matches, and the window is no part of the rule. Nothing of unit U9's changes.

### The runs

Inside `nix develop .#chronicle`, one after another, each started below a 1-minute load of 60 on the coordinator's
word. The loads are the 1-minute load at the start and at the end. Times are UTC.

| Run | Head | When | Result | Suites, cases | Load |
|---|---|---|---|---|---|
| `chronicle/scripts/test.sh backend` | `60f429f40` | 05:53:18 to 05:54:01 | FAIL at compilation, 40 s: no suite ran | none | 33.0, 27.8 |
| `chronicle/scripts/test.sh backend` | `3827b25e5` | 05:59:30 to 06:07:18 | FAIL, 463 s: one case failed | 258 suites, 2,894 cases, 1 failed, 0 ignored | 31.3, 26.9 |
| `testOnly chronicle.SearchManyMatchesTest`, alone, on a cluster of the author's with the marker | `3827b25e5` | 06:24:04 to 06:25:25 | passed | 30 cases, 0 failed, 0 ignored | 53.2 (60.9 when sbt began), 29.8 |
| `chronicle/scripts/test.sh clickhouse` | `3827b25e5` | 06:26:31 to 06:39:57 | PASS, 806 s | 34 suites, 248 cases, 0 failures, 0 errors, 0 skipped | 35.9, 14.2 |
| `chronicle/scripts/test.sh backend` | `35cb6bd52` | 07:01:51 to 07:08:47 | PASS, 412 s | 258 suites, 2,894 cases, 0 failed, 0 ignored | 24.0, 14.4 |

- The first run's error: `EmbeddingSpaceSearchPostgresTest.scala:58:112`, "missing argument for parameter window of
  method apply in object LexicalRanking" (the reconcile above).
- The ClickHouse lane ran on `3827b25e5`. The commits between it and `35cb6bd52` change `PostgresAdapter.scala`,
  `PostgresAdapterInterlockTest.scala`, `SearchManyMatchesTest.scala` (all of the test tree) and this log (`git
  diff --stat 3827b25e5 35cb6bd52`): no suite of that lane and not `ClickHouseAdapter`. The lane was not run again,
  by the coordinator's word. By the corrections' section above ("Open") and the coordinator's word it is the first
  run of the lane with the two members that the corrections gave the test tree's ClickHouse adapter.
- In the last run's reports: `EmbeddingSpaceJobDummyTest` 13 cases and `EmbeddingSpaceJobTest` 18,
  `PublishedDecisionDummyTest` 10 and `PublishedDecisionPostgresTest` 17, `PostgresAdapterInterlockTest` 5, as
  the corrections' author gave them; `OwnerProfileSwitchHttpTest` 6, with this slice's case.
- Not run at the slice's end: the Nix checks (no description changed since their third run), a native build,
  `scripts/verify`.

### The one case that failed, a case of unit U9

`SearchManyMatchesTest`, "specified: the statement for many matches asks the word index once, whatever it then
takes of the answer", at its first combination ("0 ranked whole, window 3, Lexical, generic plan false",
`SearchManyMatchesTest.scala:917` as it was): the word index's node was one `Bitmap Index Scan` with `Actual Loops`
4.0 that returned 80, where 1.0 and 20 are expected. The case came with the merge of main; no run of this unit had
run it before.

- **Read by the author**: the case's file was main's, byte for byte; nothing that this unit changes of
  `Search.scala` is in `statement`, `corpus` or `picked`. **Inferred from the numbers** (the plan was not printed):
  4 is the number of sessions of the case's fixture, so the planner had put the corpus outside and the lists' index
  inside in the one join that `matched` holds. The author named this unit's fixtures (their reset removes the users
  that the configuration does not declare) as one of three possible causes, beside the history of the group's
  database and the timing of autovacuum; the suite alone then passed.
- **Established by the coordinator, not by the author** (the message of `35cb6bd52`): an earlier case of the suite
  analyzes the database with its own rows, TRUNCATE keeps those column statistics, and autovacuum analyzes again
  once a minute, so the case passed or failed by timing, on main as on the merged tree; this unit's reset is not
  the cause. His commit makes the fixture `probed` analyze the database after it is built. What that message
  leaves to unit U9's owner (the join inside `matched` is the planner's choice on a small corpus) is not this
  unit's.
- The lone run replaced that suite's report in `chronicle/target/test-reports`; the last backend run wrote every
  report of its lane again.

### The leg tables

`python3 chronicle/scripts/clickhouse-legs.py chronicle/target/test-reports`, exit 0, after the last backend run.
The tool was given that one directory, because it held both lanes: the 258 reports of the backend run on
`35cb6bd52` and the 34 of the ClickHouse run (written 06:30 to 06:39), and no other file. The backend lane does
not move what it finds there (seen after both whole backend runs; `test-postgres.sh` has no such step), where the
head of the tool says that each lane does; the ClickHouse lane does. The README's two tables and the three lines
under them (`chronicle/README.md:749-790`) are the tool's output, byte for byte. What changed, four lines:

| Line | Before | Now |
|---|---|---|
| `IndexCheckpointsContract` | 7 in memory, 8 on PostgreSQL, 4 on ClickHouse; 3 registrations wait (Accounts 1, Publications 3) | 11, 16, 4; 5 wait (Accounts 1, Publications 5) |
| `WindowReuseContract` | 12 on PostgreSQL | 16 |
| registrations that wait, by part | Accounts 57, Publications 82 | Accounts 57, Publications 84 |
| contract suites without a leg on ClickHouse | 20 names | 24: with `EmbeddingSpaceJobContract`, `EmbeddingSpaceSearchContract`, `EmbeddingSpaceStartContract`, `PublishedDecisionContract` |

The line of the ClickHouse lane is as it was: 34 suites, 248 cases, 23 legs of 22 contracts with 148 cases, 11
suites of the storage alone with 100. The contracts that the unit added have no leg on ClickHouse, so the tables
hold their names and not their counts; the counts are in "The runs" above, from the reports.

### Open

- U7.R26, the measurement (D16).
- The head of `chronicle/scripts/clickhouse-legs.py` says that each lane moves the earlier reports into its run's
  directory; the backend lane does not. Not changed here: it is no text of this slice.

## Unit U7t: the operations text after the native rehearsal (texts only)

2026-12-06, branch `agent/em-u7t` from the campaign's line at `c761df359`. A change of the embedding model was
performed natively from the section "A change of the embedding model (migration 040)" as `4e388b0ab` had it
(`evidence/U7/native-change/`: `REPORT.md`, `README.md`, `EXPECTATIONS.md`; the recorded run `run-recorded/`: 196
assertions, none failed, no finding against the code). Its report lists nine places where the text did not say what
an operator sees, or said it inexactly. This unit corrects those nine, in `chronicle/docs/operations.md`, and the one
sentence of `chronicle/CONTRACT.md` that the first of them makes untrue. **No code changes, no option's description,
nothing of `chronicle/README.md`.** The rule of slice S8 holds (a sentence about what the server does is read from
the code), and what the server prints is quoted from the recorded run where the run has it. Paths without a
directory are of `chronicle/server/src/main/scala/chronicle/`; `output.txt` and the `*.log` files are of
`run-recorded/`; lines of `operations.md` are of the commit that holds this section.

### The nine places

| | The text before | The text now | Read from |
|---|---|---|---|
| 1 | "After a return to its profile it is a job of its owner's target again, and the retries treat it as any failed job." | `:1764-1769`: "A start that returns to its profile writes the row again wherever it gives the session's head a job under that profile …: `Queued`, or `Failed` with a carried failure, and no longer with this error …"; where the start gives the head none, the earlier sentence; "A superseded job of a revision below its session's head is written by no start and taken by no retry: it stays as it is." | `EmbeddingSpaceChange.scala:97-103` (`heads`), `:116-128` (`made`: the `CASE` lines `:119-124`, `WHERE NOT …` `:125`, `ON CONFLICT … DO UPDATE` `:126-128`); `Database.scala:240-242` (`Jobs.retry`: the head, then the target); `RetryFailedJobs.scala:14`. Seen: `output.txt:470` (`ahead` revision 2 under A's profile right after the returning start: Running, one attempt, no error) |
| 2 | nothing said when a change has ended; "After the change" in three places | `:1483-1485` (the order's step 11): "Nothing tells an operator that a change has ended: … It is read in the database, with the statement of "How far the change is" below."; `:1700-1717`: the statement, "**The change has ended when it returns no row `Queued` and no row `Running`.**", and who then waits for a person; `:1871-1872`: a pointer | `IndexProfiles.scala:90-103` (`visible`, the server's read of embedded, pending and waiting for one reader: the statement is its form without a reader, by the state of the head's job); the columns in `chronicle/migrations/001.sql:8`, `:11`, `:12`, `007_owner_profiles.sql:5-10`; `Database.scala:485` and `ClaimOrder.scala:108` (a claim takes only the jobs of enabled owners whose indexing is allowed); `Database.scala:298-301` (no reader is shown such an owner's sessions). The rehearsal read that no job was Queued or Running (`native-change.py:1114-1122`; `output.txt:403`) |
| 3 | not said whether the restart waits for the hold's line | `:1475-1480` (step 10): "With a reported identity neither the start that adopts nor a restart waits for a serving process's line of the hold (…). A process that has not held yet has stored nothing of the other model: it takes no vector from an answer that does not carry the stamp of its own manifest." | `shared/model-http/…/HttpEmbeddingService.scala:148-150` (`answer`: exactly one stamp, the bound manifest's id; a refusal wakes the watch), `:157` (`watch`), `:17`, `:19`; `Models.scala:91-93`, `:125` (the answer's headers are checked before its body is read), `:164-168`; `Main.scala:157-161` (a warning). Seen: `main-start-2-u7.log:16`; the hold 1 to 28 s after the change (`REPORT.md`) |
| 4 | no word of where an operator sees that the start applied 040 or built the index | `:1492-1494`: "No line of a start says that the migration was applied. The database does: `SELECT version FROM ch_schema_migrations WHERE version=40;` …"; `:1583-1586`: "No line of a start says that it built the index. The catalogue does, by the index's name and its validity: `SELECT c.relname,i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid WHERE c.relname='ch_search_hnsw_d<d>';` …" | `chronicle/migrations/040_embedding_space_change.sql` (its last statement), `002.sql:1`; `PostgresLifecycle.scala:100-102` (`indexAndSize`: `pg_index.indisvalid` by the index's name), `:279` (the build; no line). Seen: `output.txt:311` (the two lines of step 1's start), `:440` (no line of step 4's start names the index) |
| 5 | not said that a refused search has sent its query | `:1664-1667`: "A search that is refused so has asked the embedding server first (the search's text, or each text operand of an archive search, is embedded before the index is asked): during a change the embedding server gets those requests from every refused search, beside the requests of the jobs." | `Application.scala:130` (the query is embedded) before `:135` (the index is asked); `:121` (each text operand) before `:25`, `:95`; the index's check: `Search.scala:608`, `ArchiveIndex.scala:518`, `IndexProfiles.scala:118`. Seen for the search: `output.txt:351`. The archive search was not rehearsed: read |
| 6 | "The retried job asks the annotation model only for a window that is not wholly of published content; …" | `:1799-1801`: "…, and of those only where it finds no decision that a run had accepted ("The job of a session" above); how many windows that is, nothing of this release tells before the retry." | `PublishedDecisions.scala:219-230` (`read`: the run's own work, the continued run's decision, the lookup by content, else the annotation model); `Database.scala:242` (a retried Failed job keeps its run). Seen: `output.txt:391` (the two retries asked 3 windows, those that the failed runs had left undecided), `:394` |
| 7 | `chronicle start …`; `windows accepted … reusedDecisions=N`; `window decision unmatched jobId=… …` | `:1545-1547`: "`serve`: info lines `chronicle start line=…` … What follows `line=`, or `chronicle `, is:"; `:1697-1700`; `:1773-1777` | the list below |
| 8 | "The way back is the backup (precondition 2). No undo exists, and none is specified."; `pg_dump`/`pg_restore` named and no more | `:1918-1925`: "The repository has no command of a restore: it is made with the deployment's own tool …"; what is restored (the backup of the order's step 1; a later one only if the statement returned no row on it); the three checks; `:2015`: one sentence and a pointer | `nix/postgres/backup.py:3` ("No restore/activation tool"); `nix/hm/chronicle-server.nix:188-200` (a unit that dumps, none that restores); `pg_restore` in `nix`, `chronicle/scripts` and `scripts`: a test alone; `EmbeddingIdentity.scala:24-25` and `shared/model-http/…/EmbeddingService.scala:199` (`kept` when the manifest is the saved one). Seen: `restored-start-1-before.log:13`, `output.txt:557-562` |
| 9 | "The clearing of the unserved vectors and the vacuum (precondition 4)." | `:1462-1465`: "The clearing has ended when the script's preflight prints `UNSERVED.chunks.to_clear\|0` (`chronicle/scripts/clear-unserved-vectors.sql:224`), and the vacuum then ends the step. Where the preflight prints that line before anything was cleared, neither the clearing nor the vacuum is run: the step has ended." | the script, `:224`; `operations.md`, migration 039 ("What certifies the whole table is the preflight"). Seen: `output.txt:332` (the preflight's lines; no apply and no vacuum followed), `:333` |

`chronicle/CONTRACT.md:161`, the one clause that place 1 makes untrue: "and after a return to its profile the retries
treat it as any Failed job" is now "and a start that returns to its profile writes it again as the job of its
source's head, by the rule of the next sentence (where that rule gives no job, the retries treat it as any Failed
job; below its source's head it stays `Failed`, and no retry takes it)". No sentence of `chronicle/README.md` is
made untrue by the nine.

### The lines of the log that the section quotes (place 7)

The server's log names each interpolated value by the expression that it is of. In the recorded lines that name is
the first name of the expression, in lower case with underscores, and has `.1` where a line uses it a second time
(`jobId=${claim.jobId} fence=${claim.fence}` is printed `jobId=claim=… fence=claim.1=…`; `$exceptionClass` as
`exception_class=…`; `${AnnotationAttempts.rejectionLimit}` as `annotation_attempts=…`). A line that the start
builds as a string and logs whole (`chronicle start $line`) has one such name, `line`. Every line that the section
quotes, with what it was checked against:

| The line, as the text has it now | In the text | Checked against |
|---|---|---|
| `chronicle start line=…` (`serve`), `chronicle …` (`migrate`) | `:1545-1547`, corrected | seen: `main-start-3-u7.log:12-14`; `copy2-migrate-u7.json`, standard error, lines 7 to 9. `Main.scala:178`, `:27` |
| `embedding manifest adopted id=… model=… revision=… dimensions=… replaced=…` | `:1548-1549`, as it was | seen: `main-start-3-u7.log:13` (the model and the revision in double quotes); `replaced=none`: `main-start-1-before.log:13`. `shared/model-http/…/EmbeddingService.scala:159` |
| `embedding manifest adopted: owners whose target profile is of another embedding space keep their earlier profile until they rebuild their archive index owners=N` | `:1387-1389`, `:1551-1553`, as it was | **not seen**: no start of the run left an owner on another space. Read: `EmbeddingIdentity.scala:76-77`, a string of the start, printed in the frame of the first row, so nothing in it is named twice |
| `embedding space last changed` and `embedding space last changed: at=… profile=… space=… earlierProfiles=… owners=… jobsEnded=… jobsQueued=… failuresCarried=… runsContinued=… chainsDropped=…` | `:1397`, `:1506`, `:1702`; `:1554-1555`, as it was | seen: `main-start-3-u7.log:14`; `copy2-migrate-u7.json`, line 9. `EmbeddingSpaceChange.scala:43-44` |
| the two messages of the gate (`ch_search_chunks has <bytes> bytes, more than the 1073741824 a start builds index …`; `index ch_search_hnsw_d<d> is invalid (an interrupted concurrent build); …`) | `:1577-1582`, as it was | **not seen**: the gate was not rehearsed. Read: `PostgresLifecycle.scala:179-181`. The section quotes the message; a refused start prints it inside its one line, `chronicle failure stage=… code=migration-required error=… message="…"` (`shared/service-runtime/…/StartFailure.scala:69-73`), a plain string in which no value is named |
| `windows accepted jobId=claim=… fence=claim.1=… totalWindows=total=… reusedDecisions=decisions=N` | `:1697-1698`, corrected | seen: `main-start-3-u7.log:48` (23 such lines in the run). `Models.scala:641`. With `indexing.annotationContinuations` the line has two more values (`:640`), not seen: the quoted line is its beginning |
| `window decision unmatched jobId=claim=… fence=claim.1=… windowOrdinal=index=… totalWindows=total=… publishedGeneration=generation=… governingVersion=governing_version=… stored=stored=own\|reference\|none verified=verified=input\|named\|none contentKey=content_key=true\|false` | `:1773-1775`, corrected | **not seen**: no job of the run failed so. Read: `Models.scala:298-300`. **The form is inferred**, by the rule above, from the code's interpolation and the recorded lines of `Models.scala:328` and `:708` |
| `window failed jobId=claim=… …`, `job failed jobId=claim=… …` | `:1777`, their beginnings | seen for another code (`model-identity`): `main-start-6-u7.log:20`, `:21`. `Models.scala:328`, `:708` |
| `embedding service reports another manifest bound=… reported=… …: embedding is held; restart to adopt` | `:1476-1477`, new in the section (the section above quotes it so) | seen: `main-start-2-u7.log:16`, a warning, logged without a name (`Main.scala:161`). `shared/model-http/…/EmbeddingService.scala:161` |
| `embedding manifest kept id=…` | `:1924-1925`, new in the section | seen: `restored-start-1-before.log:13` (the release before, on the restored backup), `main-start-2-u7.log:13`. `shared/model-http/…/EmbeddingService.scala:158` |

Not lines of the server: `EMBPARTS.removable|0` (`:1460`; seen, `output.txt:331`) and `UNSERVED.chunks.to_clear|0`
(`:1463`; seen, `output.txt:332`) are printed by the operator's scripts. The texts of refusals that the section has
in double quotes are answers on the wire, not lines of the log; the run has two of them, letter for letter: the
refusal during a change (`output.txt:352`, `main-cli/019.json`) and "visible publications or owner targets have an
unknown or incompatible embedding profile" (`output.txt`, step 7b). The others stand as slice S8 read them.

### The three statements, executed once

The statements that this unit adds for an operator were executed once, on a scratch PostgreSQL 18.7 (the binaries of
the store path that the fixtures' clusters run, a cluster in a temporary directory, listening on a socket there
alone, removed afterwards), with the tables as `chronicle/migrations/001.sql`, `002.sql` and `007_owner_profiles.sql`
create them (the foreign key to `ch_users` left out) and eight invented sessions: published under the earlier space
with the head's job under the new profile Queued, Running, Failed and absent; published under the new space; never
published; purged; and of an owner of another profile. The statement of "How far the change is" answered Queued 1,
Running 1, Failed 1 and 2 without a state. `SELECT version FROM ch_schema_migrations WHERE version=40;` answered no
row and then one. The read of the index answered no row, then `t`, then `f` for an index marked invalid. That is a
check of the statements' syntax and of what they count on invented rows. **No server ran: no sbt, no test, no Nix
build**, and the statements were run on no database that a server of this release had started.

### What does not fit

1. **The brief's premise for place 8** ("The repository does not own a deployment's backup tool") is not what the
   tree has for backups: the Home Manager server module has a unit that dumps the database daily
   (`nix/hm/chronicle-server.nix:188-200`), and the shared PostgreSQL provider has a backup script
   (`nix/postgres/backup.py`). Neither restores, and nothing else of the repository does. The text therefore says
   only that the repository has no command of a restore.
2. **The statement of place 2 is not the rehearsal's read.** The rehearsal waited until no job of the database was
   Queued or Running, on an archive that received nothing meanwhile. On a serving archive the jobs of new sessions
   are of the same profile, so the statement counts the published sessions of another embedding space by the job of
   their head: what the server's own read counts for one reader, without the reader. It names more as unfinished
   than a reader is refused for (a disabled owner's job, or one of an owner whose indexing is off, stays `Queued`),
   and the text says so.
3. **Place 9.** The brief asks for "`UNSERVED.chunks.to_clear|0` ends the step". After a run that cleared, the step
   ends with the vacuum (precondition 4), so the text says that the line ends the clearing, and the step where
   nothing was cleared, which is what the rehearsal met.
4. **Place 1.** The earlier sentence stays true where the returning start gives the head no job (the session is
   published under the profile returned to at its head already; the table's third row), so the text keeps it for
   those, behind the rule.
5. **The same wrong frame stands outside the section**, in "Start fill" under "Claim order columns"
   (`operations.md:428-429`, of 2026-11-25): "`serve`: an info line `chronicle start claim order start fill rows=N`",
   where the log has `chronicle start line=claim order start fill rows=N` (`main-start-2-u7.log:12`). Not changed:
   it is none of the nine and not of the section.
6. Not taken up, being none of the nine: what the release before answers on a database that this release has
   retargeted (`EXPECTATIONS.md`, O7.3: it starts, logs `kept`, refuses semantic search as "unknown or incompatible",
   answers word search), and what `REINDEX … CONCURRENTLY` prints (E3.3).

### After the reading by the second model family

The second model family read the unit at `66d904660` (`evidence/U7/review-U7t-1.md`: revise, 7 blocking, in six of
the nine places; places 3, 5 and 7 true as written, the list of quotations complete). Every blocking point is in a
sentence that this unit had added; the coordinator's rulings are in `campaign/unit-U7t-corrections.md`, and each is
taken by narrowing. The rows of "The nine places" for the places 1, 2, 4, 6, 8 and 9, and the points 3 and 4 of
"What does not fit", are superseded by the rows here. Lines of `operations.md` are of the commit that holds this
part. No code changes, no option's description, nothing of `chronicle/README.md`, and nothing more of
`chronicle/CONTRACT.md`: its clause of place 1 promised nothing of the error and stands.

| Ruling | Before (`66d904660`) | Now | Read from |
|---|---|---|---|
| 1, place 1 | "…: `Queued`, or `Failed` with a carried failure, and no longer with this error, so its owner has no superseded job to retry." | `:1780-1785`: "… as `Queued`, or as `Failed` with the error, the failure stage and the attempts of the head's job under the profile that the start leaves, which can be this error again. Where the start gives the head none, the row stays as it is. A job with this error that is the job of its session's head under its owner's target is retried as any failed job. …" | `EmbeddingSpaceChange.scala:119-122` (the `CASE` lines copy `h.attempts`, `h.error`, `h.failure_stage`), `:126-128`; `:112-115` (`closed` writes only jobs of another profile); `Database.scala:240-242`; `RetryFailedJobs.scala:14`. The reviewer's path to this error carried back: its point 1 |
| 2, the end of a change | one statement over the published sessions of another space, as the test of the end | `:1704-1711`: `SELECT state,count(*) FROM ch_jobs WHERE profile='<profile>' GROUP BY state;` and "**The change has ended when it returns no row `Queued` and no row `Running`**: no job of the deployment's profile is queued or running. It counts every job of that profile, also the jobs of sessions and revisions that arrived meanwhile."; `:1713-1719`: what then waits for a person, the failed jobs of heads by their error, published or not; `:1722-1732`: the earlier statement, kept as what it is: "It is no test of the end: a session that was never published is in none of its rows." | `native-change.py:1114-1122` (the rehearsal waited until no job was Queued or Running); `EmbeddingSpaceChange.scala:97-103`, `:116-128` (a head gets a job whether it is published or not); `RetryFailedJobs.scala:13-14` (the failed jobs of heads that an owner's **Retry failed** selects); `Database.scala:485`, `ClaimOrder.scala:108`. Seen: `output.txt:349` (`never`, never published, carried) |
| 2, the rebuild of the index | "After the change (the statement … tells when it has ended) the index is built again from the rows that are left" | `:1891-1896`: "… once the change has ended … and the generations that it replaced are retired: each publication of the change queues the generation that it replaces in `ch_generation_retirements`, and the row goes when that generation's search rows and vectors are deleted, by the worker after its publication or by the maintenance pass. `SELECT count(*) FROM ch_generation_retirements;` returns 0 when no retirement is due." | `Database.scala:914-917` (the switch of a publication without a parent queues the generation that it replaces) and `:922` (the job is Complete in the same transaction); `Models.scala:655-668` (the retirement follows, or is left to the maintenance pass); `PassageStorage.scala:499-531` (the row is deleted when the retirement is done); `chronicle/migrations/026_staged_generations.sql:7-9`, `:18-20`. Seen: `output.txt:395` (within 100 s of the last publication no search row was of a replaced generation) |
| 3, place 4 | the index read by its name alone | `:1584-1588`: "The catalogue does, asked in psql as the owner of the table and with the search path that the service has: `current_schema()` is then the schema where a start makes its relations, the only one in which it looks for the index. `SELECT i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE c.relname='ch_search_hnsw_d<d>' AND n.nspname=current_schema();` returns one row, `t`, …" | `PostgresLifecycle.scala:92-102` (`indexAndSize` and its comment: the schema where a start makes its relations, by `current_schema()`, not along the path) |
| 4, place 6 | "The retried job asks the annotation model only for a window that is not wholly of published content, …" | `:1814-1824`: "What the retried job asks of the annotation model depends on the publication of its session under the job's annotation identity. Published so under another embedding space, as after a change: only a window that is not wholly of published content, … Published so under the job's own embedding space, as after a return to the earlier model, or not published so at all: the published decisions do not bind the job, and it asks the annotation model for every window that it indexes and for which it finds no accepted decision, a window of published content included." | `PublishedDecisions.scala:73-77` (`publication`: of the claim's policy and descriptor, and whether on another space), `:219-229` (`read`: the published decision is taken, and expected, only against a publication of another space; else the continued run's decision, the lookup by content, the annotation model); `:183-189` (`byContent`: by content hash alone); `Database.scala:764-775` and `Models.scala:652` (which windows a job indexes: from the cut of a publication that it continues, else all) |
| 5, place 8 | from the restore straight to the start and its checks | `:1941-1954`: "…, with every process of the deployment stopped. … Before the release before is started, the deployment's configuration names the restored database, and the service's role is admitted to that database and holds its privileges there, those on the database itself among them: the rehearsal restored into a database that it had made, and had to give the role `CONNECT` and `TEMPORARY` on it. A start that the database does not admit ends with one line, which a preparation run of the rehearsal had so: `chronicle failure stage=database-wait code=jdbc-28000 error=JdbcFailure message="database-unavailable"` (the code is `jdbc-` and the database's SQLSTATE)."; `:2044`: "what is checked before the start and after it" | `native-change.py:679-704` (the database made, the role's `CONNECT` and `TEMPORARY`, the host rule); seen: `output.txt:554`, and in the preparation run `run-prep-2-all/copy-start-1-before.log:11` (`run-prep-2-all/output.txt:549`); `Main.scala:88`, `shared/service-runtime/…/DatabaseWait.scala:56-57` (a refusal of the login ends the wait at once), `StartFailure.scala:31`, `:69-73` |
| 6, place 9 | "… and the vacuum then ends the step. Where the preflight prints that line before anything was cleared, neither the clearing nor the vacuum is run: the step has ended." | `:1462-1465`: "The clearing has ended when the script's preflight prints `UNSERVED.chunks.to_clear\|0` (…). The vacuum is the step's end, also where the first preflight prints that line: the line counts what is left to clear, and says nothing of whether the space of what was cleared can be used again." | `chronicle/scripts/clear-unserved-vectors.sql:217`, `:224` (the count of the clearable chunks); precondition 4 (`operations.md:1415-1419`; U7.R28, 4) |
| 7, outside the section | `:428-429`: "`serve`: an info line `chronicle start claim order start fill rows=N`"; `:1345`: "(`chronicle start …`)" | `chronicle start line=claim order start fill rows=N`; `chronicle start line=…` | seen: `main-start-2-u7.log:12`, `:13` |

Three quotations are new or changed in the list of place 7: the two of ruling 7, and the line of a refused start in
"The way back", which the recorded run does not have (`output.txt:413`, `:425`: no `chronicle failure` line): it is
quoted from the preparation run `run-prep-2-all`, letter for letter.

**The statements, tried once more.** The four statements that these corrections add or change were executed once on
a scratch PostgreSQL 18.7, as before (the store's binaries, a cluster in a temporary directory, removed), on tables
as `001.sql`, `007_owner_profiles.sql` and `026_staged_generations.sql` create them and nine invented sessions (the
eight of the first check, and one never published whose head's job is Failed). The jobs of the profile by state
answered Complete 1, Failed 5, Queued 2, Running 1, the Queued job of the session never published among them; the
failed jobs of heads by error answered one `annotation-decision-unmatched` and one `model-identity`, the latter of
the session never published, and neither the failed job of the purged session nor those below a head; the count of
`ch_generation_retirements` answered 0, 1 and 0 around one row; the read of the index answered no row while only
another schema held an index of the name, and `t` once the session's schema had it, where the read by the name
alone answered two rows. No server ran: no sbt, no test, no Nix build.

**Not established, and written narrower.**
- What a start prints when the service's role is admitted to the restored database and lacks a privilege on a table
  there: not seen, and not read to its end in the code. The text quotes the one refusal that a run had (the role
  not admitted) and says of the privileges only that the role holds them before the start.
- Whether every retirement's row leaves `ch_generation_retirements`: `PassageStorage.scala:296-301` calls a
  retirement that stays queued a fault that its pass logs. The text says what queues a row, when it goes and what
  the count is when none is due, and no more.
- For which windows a retried job of the session's own space finds no accepted decision: the text says only that
  the published decisions do not bind it, and that a window of published content can be asked for.

**What does not fit.**
- Ruling 2 offers the rehearsal's read of the retirements (`output.txt:395`: the search rows of the replaced
  generations) or a sentence on how an operator sees their end. The text takes the second, by the table in which
  the server itself keeps what is due: the rehearsal's read counts search rows by generation, and a waiting session
  keeps the search rows of its generation of the earlier space, so it has no zero on an archive with a waiting
  session.
- The read of the end counts every job of the deployment's profile, as ruled, and so the jobs of sessions that
  arrive meanwhile: on an archive that is written to all the time it has no row `Queued` or `Running` only for
  moments. The text says that it counts them.

### The close, after the reviewer's one check

The reviewer checked `16703ff23` once (`evidence/U7/review-U7t-check-1.md`): places 1, 4 and 9 and the two places
outside the section closed, the rows that the first read of the end had missed closed; four points block, three of
them in sentences that the corrections had written. The coordinator's rulings are in `campaign/unit-U7t-close.md`;
there is no further review round, and the coordinator reads this closing diff against the code himself. The rows
of "After the reading by the second model family" for ruling 2 (both), ruling 4's last sentence and ruling 5's
checks are superseded by the rows here. Lines of `operations.md` are of the commit that holds this part. Nothing but
`chronicle/docs/operations.md` and this log changes.

| Point | Before (`16703ff23`) | Now | Read from |
|---|---|---|---|
| 1, the end of a change | "**The change has ended when it returns no row `Queued` and no row `Running`** … A job of an owner who is disabled, or whose indexing is off, is claimed by no worker and stays `Queued`; no reader is refused for its session." | `:1710-1715`: "**The change has ended when it returns no row `Running`, and every job of its row `Queued` is of an owner whose jobs no worker claims.** A worker claims an owner's jobs only while the owner is an enabled user and has indexing on, and the start queues the heads of the other owners that it retargets all the same: their jobs stay `Queued`, are no part of the change's work, and no reader is refused for their sessions."; `:1718-1722`: the `Queued` jobs by owner with `enabled`, `admin_override` and `user_choice`; `:1725-1728`: "An owner's indexing is on where the first of these that is set is true: the administrator's override (`admin_override`), the owner's choice (`user_choice`), and the configured default (`indexing.defaultEnabled` …). So the change has ended when nothing is `Running` and this read returns no owner who is enabled and whose indexing is on."; `:1485` (the order's step 11) points there | `EmbeddingSpaceChange.scala:60-62`, `:95-103`, `:116-128` (the selection and the jobs ask nothing of the owner's user or indexing); `ClaimOrder.scala:106-112` and `Database.scala:484-489` (a claim's owners: enabled users whose indexing is allowed); `ChronicleIndexing.scala:10-11` and `shared/service-auth/…/IndexingPreferences.scala:53-56`, `:67`, `:72-76` (the table, the owner's key, `COALESCE(admin_override,user_choice,<default>)`); `shared/service-auth/…/IndexingPolicy.scala:13-14`, `:21`, `:31` (`indexing.defaultEnabled`, true unless stated); `Database.scala:298-301` (what a reader is shown) |
| 2, the retirements before the rebuild | one count, of `ch_generation_retirements` | `:1905-1930`: the three tables, each with what puts a row in and what takes it out; "The worker retires after its publication, and the maintenance pass what is left. Each reads the three tables one after another, so the generations' table alone can be empty while a lineage still has its generations to queue. One statement reads the three in one snapshot: …"; "The rebuild follows when all three are 0" | `ch_lineage_retirements`: `PassageStorage.scala:177-186` (`switchRoot`), `:448-456` (`retireLineageStep`); `ch_generation_retirements`: `Database.scala:914-917`, `PassageStorage.scala:452-454`, `ReindexCohort.scala:99-100`, `PassageStorage.scala:512-531` (`retireStep`); `ch_search_retirements`: `PassageStorage.scala:233`, `:482-491` (`retireRangeStep`); the readers: `Database.scala:939-943`, `PostgresMaintenance.scala:88-91`; the tables: `chronicle/migrations/026_staged_generations.sql:18-20`, `028_generation_lineage.sql:61-70` |
| 3, "before the change" | "… is a waiting session: before the change the semantic and hybrid modes served its published revision, and after it they do not." | `:1837-1838`: "… is a waiting session." (the clause deleted) | `EmbeddingSpaceChange.scala:99-103`, `:119-122` (a failure is carried again by the next change, and its session was waiting already) |
| 4, the restore's order | the embedding identity of the backup's time under "To check afterwards" | `:1979-1985`: "Three things hold before the release before is started on the restored database. … And the embedding identity is the one of the backup's manifest: the embedding server serves that model again, or the `embedding` block declares it again. A start of that release under another identity adopts that one into the restored database, and a change of the endpoint afterwards does not take the adoption back."; `:1987-1990`: the checks after the start, `kept` "with the id of the backup's manifest" as the confirmation | `shared/model-http/…/EmbeddingService.scala:198-202` (`decide`; the same lines in the release before the unit, `git show 3cc4aac6f:…`); `EmbeddingIdentity.scala:24-25` (a declared block); `operations.md:1345` (the ledger's rows are never changed). Seen: `output.txt:552-557` (the proxy served A before the restored release started), `restored-start-1-before.log:13` |

**The statements, tried once.** The two statements that the close adds were executed once on a scratch PostgreSQL
18.7, as before (the store's binaries, a cluster in a temporary directory, removed), on tables as `001.sql`,
`026_staged_generations.sql` and `028_generation_lineage.sql` create them, and the preferences' table as
`IndexingPreferenceSql.initialize` creates it. With five owners (no row; the owner's choice off; the
administrator's override on over a choice off; a disabled user; the override off, beside a row of another service)
the `Queued` jobs by owner answered one row an owner, with the three columns as stored, their counts adding up to
the `Queued` row of the read by state. The read of the three tables answered 0, 0, 0; then 1, 1, 2 with rows in
each; then 0, 0, 0. No server ran: no sbt, no test, no Nix build.

**Not established, and written narrower.**
- Whether a `Queued` job of an enabled owner whose indexing is on can stay unclaimed for another lasting reason
  (an owner who targets another profile; a job below its session's head): the text gives when the change has ended,
  and does not say that a job outside that condition is still being worked on.
- Whether the three tables are empty at some time on every archive: a retirement that names chunks which a staged
  or a published generation holds stays queued, which its pass logs as a fault (`PassageStorage.scala:296-301`).
  The text says what puts a row in each and what takes it out, and that the rebuild follows when all three are 0.

**The coordinator's reading of the close against the code (2026-12-06), and one addition.** The four closing places
were read against `ClaimOrder.scala:107-113`, `ChronicleIndexing.scala:8-11` with `IndexingPreferences.scala:67-76`
and `IndexingPolicy.scala:21-34`, `IndexProfiles.scala:90-103`, `EmbeddingSpaceChange.scala:60-62`, `:93-103`,
`Database.scala:764-775`, `:909-922`, `:939-943`, `PassageStorage.scala:79-89`, `:177-186`, `:448-458`, `:482-531`,
`ReindexCohort.scala:89-101`, `PostgresMaintenance.scala:79-93` and `shared/model-http`'s
`EmbeddingService.scala:178-181`, `:198-202`: each says what the code does. The second point above (whether the three tables
are ever empty) left an operator without a next step where a row stays, so the text now says, from
`PassageStorage.scala:82-84`, `:296-321` and `PostgresMaintenance.scala:79-87`, what such a row is, that the pass
logs a warning for it at every pass, that no writer of this release queues one, and that the rebuild is not held
back by it (its chunks are kept, not deleted). `OwnerProfileSwitch.scala:60-62` ends the unfinished jobs of an
owner's other profiles at a switch, so the first point's other reason (an owner who targets another profile) was
not found to leave a job `Queued`; a job below its session's head was not read.
