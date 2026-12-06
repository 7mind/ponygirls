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
