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
