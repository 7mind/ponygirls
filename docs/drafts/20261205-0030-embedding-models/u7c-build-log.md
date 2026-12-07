# Unit U7c: build log

The build of `docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md` ("the specification") by the plan
`u7c-build-plan.md` beside this file, on `agent/em-u7c`, cut from local `main` at `cebb29a7b`. The coordinator's
rulings on the plan's nine differences (D1 to D9) are in
`.local/embedding-models-20261205/campaign/unit-U7c-build-rulings.md` of the main checkout; where a slice follows
one, it says so. Written for an author who takes the unit over at any slice's end: what was built and where, what
differs from the plan and from the specification's letter, what the next slice must know.

**How suites are run here.** One sbt at a time inside `nix develop .#chronicle`, by `scripts/sbt.sh 'testOnly …'`
from `chronicle/`, with `CHRONICLE_TEST_JDBC`, `PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT` and
`CHRONICLE_REQUIRE_POSTGRES=1` naming one PostgreSQL 18.7 cluster that this unit made under `/tmp` with the runner's
marker (`chronicle/README.md`, "For one suite on a cluster of one's own"). Each run's log is a file of
`.local/embedding-models-20261205/evidence/U7c-build/` in the main checkout, named by its time and its label; a
run is started only below a 1-minute load of 60, and its log's first and last lines have the load.

## Slice S0: the recorder and the pins (CC.N12, CC.N13; CC.R16, CC.R17)

Test tree only. No line under `chronicle/server/src/main` differs from `cebb29a7b` at this slice's end.

### What was built, and where

- `chronicle/server/src/test/scala/chronicle/SentStatements.scala`: the recorder (ruling D3), a connection factory
  for `Database.withFactory`. For each execution of a statement it keeps the text and the parameters bound at that
  moment, in the order of the executions over all the pool's connections. `byRole` writes a list with each value
  that a fixture makes anew as its role; `pinned` reads a pinned list; `same` compares statement for statement.
- **CC.N12**, `EmbeddingSpaceStartPostgresTest`: a start under another embedding space on a pool over the recorder;
  the statement with `FOR UPDATE OF t` and the statement that inserts the record of the retargeting are compared
  with `server/src/test/pinned/embedding-change/retargeting-selection.sql` and `retargeting-statement.sql`
  (295 and 4,082 bytes, no final line end).
- **CC.N13**, `EmbeddingSpaceJobTest`: one attempt of a worker (`Worker.once`) for a job of another space, on a pool
  over the recorder, compared with `pinned/embedding-change/job-attempt.json`: 230 executions of 35 distinct texts.
  The fixture: a session of four windows whose decisions are all Context (so no window has a piece, and the attempt
  embeds nothing); the published run holds windows 0 and 2 as its own decisions, window 1 by a reference to the
  earlier revision's job, and at window 3 a decision of its own for another input; an earlier attempt of the job of
  another space stopped after it had recorded its reference at window 0. So the pinned attempt reads window 0 as its
  run's own reference (`IndexCheckpoints.referenced`, with `secondSpace` and `verified`), takes window 1 through the
  published run's reference (`held`, way b) and window 2 from its own decision (way a), and fails at window 3
  (`stored=own verified=none`). The case asserts those four outcomes beside the list.
- **CC.N13, beyond its letter**, `PublishedDecisionPostgresTest`: the read of one window that is not of published
  content (`PostgresArchive.windowDecision`), over the fixture of that suite's case of U7.R11's step 4, compared
  with `pinned/embedding-change/window-decision-unpublished.json`: 37 executions of 24 texts. It holds what the
  attempt above does not reach: the published chain compared at a window where it holds nothing, the run that the
  job continues (`continued`, `held` on it), and the lookup by content hash with `verified` asked for two
  candidates, `valued` and `record`. Added because rows 3, 4 and 8 change `held`'s call under `continued` and
  `verified`'s call in `byContent`, which a failing expected window never reaches.

### How the capture was made

As the plan says. Each of the three cases was run once on `cebb29a7b` with lines added that wrote what the case
observed to files outside the repository (the lines: `evidence/U7c-build/capture/the-added-lines.diff` and
`the-added-lines-2.diff`; they ended in `// CAPTURE`). Those files were copied into the test tree, the lines were
removed, and the cases then passed on the same tree with ids of a new run. No code in the tree writes a pinned
file. **Checked apart from the capture:** the two texts of the retargeting equal what the source of
`EmbeddingSpaceChange.scala` at `cebb29a7b` holds between its quotes (`selection` with ` FOR UPDATE OF t` after it;
`statement` with the one interpolated constant written out), compared by a script over `git show`.

### The two conditions of ruling D3

1. **Every statement, on every pool of the worker.** The recorder's connection hands out its own statements for
   `prepareStatement` and `prepareCall` (kept at `execute`, `executeQuery`, `executeUpdate`, `executeLargeUpdate`,
   and once for each set of a batch) and for `createStatement` (kept with each text that it executes). The pool's
   own statement at each borrow is kept too, so the list shows where each transaction begins; what the driver
   sends by itself (`BEGIN`, `COMMIT`, a savepoint) is not. **Where the ports of the case's worker get their pool:**
   the case builds `Database.withFactory(changed.config,changed.catalog,recorder)`
   (`EmbeddingSpaceJobTest.scala:789`) and gives the worker `new PostgresArchive(pool,changed.config)` (`:791`).
   `Worker` has one port of the store, `archive` (`Models.scala:203`); its annotator and embedder are the case's
   two, which fail when asked, and its two admissions are in memory (`ModelFixtures.scala:36-42`).
   `PostgresArchive` keeps that one `Database` (`Database.scala:289`) and gives it to its context reader and its
   message search (`:292`, `:295`) and to the reader of a claim's messages (`:544`). The views of a `Database`
   (`background` `:40`, `maintenance` `:43`, `publication` `:46`, `control` `:50`) are admissions of one runtime,
   which has one engine (`BlockingJdbcDatabase.scala:37`), and `withFactory` (`Database.scala:112-115`) makes that
   engine open every connection through the factory (`JdbcTransactionEngine.scala:423`).
2. **One for one.** `byRole` fails unless every role is of one value, and fails for a bound value that has the
   form of an id or of a hash and no role. Two jobs, two runs and two profiles are two tokens each
   (`<job that published>`, `<job of the earlier revision>`, …), so a statement that binds one in the other's place
   differs from its pinned line.

### What the pins do not hold

- The embedding parts of a window: the fixture has none. Their statements do not reach the code that rows 3 to 8
  change (`IndexCheckpoints.referenced` asks `verified` only for a decision's key).
- A claim of the waiting order (`claimInLane`): the fixtures' configuration has today's order.
- A value that the fixture does not make anew is compared as it is (the owner `a`, the lease's seconds, a fence, the
  pool's three timeouts, the lock key of the owner's indexing choice).

### What differs from the plan

The plan named two suites for the pins; a third holds the second list (above). The pinned lists are JSON files of
two members, `statements` (the distinct texts in the order of their first execution) and `sent` (for each execution
the place of its text and its parameters), so that a text which the attempt sends sixty times is written once.

### What the next slice must know

- The three pins must pass **unchanged** after every slice that touches `EmbeddingSpaceChange`, `PublishedDecisions`,
  `IndexCheckpoints`, `RevisionContent` or the worker: a changed pinned file is a changed job (CC.R16, CC.R17).
- A statement's text is compared as sent: a refactoring that composes one from parts must give back every space
  and line end of the source's literal.

### Runs

| Log (under `evidence/U7c-build/`) | Tree | Result | Load before, after |
|---|---|---|---|
| `20261206T085514Z-s0-baseline.log` | `46dd57986` (the plan's commit; `chronicle/` as `cebb29a7b`), clean | `EmbeddingSpaceStartPostgresTest` 27 cases, `EmbeddingSpaceJobTest` 18, none failed | 41.81, 48.77 |
| `20261206T085815Z-s0-capture.log` | with the recorder and the capture's lines | did not compile (a name of the recorder was a keyword); nothing ran | 16.90, – |
| `20261206T090000Z-s0-capture.log`, `20261206T090402Z-s0-capture2.log` | with the capture's lines | the three new cases failed, each for its missing pinned file, and the capture's files were written; every other case passed | 30.70; 26.86 |
| `20261206T090153Z-s0-pins.log` | the two first pins, the lines removed | `EmbeddingSpaceStartPostgresTest` 28 cases, `EmbeddingSpaceJobTest` 19, none failed | 17.90, 35.52 |
| `20261206T090525Z-s0-pins-all.log` | this slice's tree | `EmbeddingSpaceStartPostgresTest` 28, `EmbeddingSpaceJobTest` 19, `PublishedDecisionPostgresTest` 18, none failed | 19.91, 16.72 |

## Slice S1: rows 1 and 2, the retargeting's statements in named parts (CC.R14; CC.R16)

One file, `chronicle/server/src/main/scala/chronicle/EmbeddingSpaceChange.scala`. Nothing calls the new parts yet
but the start's own two statements.

### What was built, and where

| Part | Line | What it is |
|---|---|---|
| `Destination` (`registered`, `values`) | `:60-74` | Row 1's part with two forms. A form is two texts of one row `n` of four columns: `relation`, for a statement that names it in its `WITH`, and `joined`, the same row as a joined relation. `registered` takes one parameter, the profile's id; `values` takes four, in the relation's order, the descriptor as JSON text |
| `selection(n: Destination)` | `:80-82` | was the `val selection`; its text with `Destination.registered` is the pinned one |
| `publishedAtHead` | `:91` | the last condition of `heads`: published under the destination's profile at its head, by the profile's id alone |
| `heads(scope: String)` | `:99-105` | `heads` of the statement with a scope after its last condition: `""` for the start |
| `carried`, `rowState`, `rowHeads` | `:114-116` | ruling D1's three parts: the condition of a carried failure, the `CASE` of the row's state, and the `FROM … WHERE` of `made` |
| `statement` | `:141-181` | composed of them; private as before (the lines corrected at S10: the text ends at `:181`) |
| `retarget` | `:204`, `:208` | `selection(Destination.registered)`; nothing else changed |

All but `statement` are `private[chronicle]` or public as `selection` was, for the count's module in the same
package.

### What differs from the plan, and from the specification's letter

- Ruling D1, as taken: the row's state is three texts, not one expression. `rowHeads` holds `made`'s `FROM` with
  its `WHERE` (`FROM heads h CROSS JOIN n WHERE NOT (…)`), because the count selects `rowState` from the same
  relation under the same condition; the condition alone has no second user.
- The values form binds four parameters wherever it stands. A statement of the count that names `n` in its `WITH`
  and also uses `selection(Destination.values)` binds the four values twice. Accepted: the alternative was a third
  form of `n`.

### What failed first

X17 by hand: one more space inside `carried`. `EmbeddingSpaceStartPostgresTest`: 28 cases, 1 failed, CC.N12
(`20261206T091150Z-s1-x17.log`). Reverted.

### What the next slice must know

- `heads(scope)` reads `x_moved(owner,earlier)` and `n`: a statement that uses it defines both before it.
- `rowState` and `rowHeads` read `heads h` and `n`.

### Runs

| Log | Result | Load before, after |
|---|---|---|
| `20261206T091314Z-s1-u7.log` | the plan's U7 set with `EmbeddingIdentityStartTest` and `ClaimOrderMigrationTest`: 14 suites, 184 cases, none failed. The three pins unchanged | 13.31, – |
| `20261206T091723Z-s1-fast.log` | `test-fast.sh`: 85 suites, 1,007 cases, none failed or ignored | 19.31, 20.14 |

## Slice S2: rows 3, 4, 6, 7 and 8, the read of a published decision by values (CC.R14; CC.R17)

The code that a job runs for a decision of another run no longer takes a `Claim` where it reads two of its values,
and what it reads once a source is apart from what it decides at each window. Nothing calls the new forms yet but
the job's own read and three call sites of the test tree.

### What was built, and where

`chronicle/server/src/main/scala/chronicle/PublishedDecisions.scala` (lines as committed):

| Part | Line | What it is |
|---|---|---|
| `JobValues`, `Reader`, `asking` | `:45`, `:53`, `:61` | Row 8. `Reader` gives the chain of a generation and the values of a decision's job; `asking(c)` asks the database at each call, which is what a job uses |
| `jobValues` | `:68` | the statement that was inside `verified`, its text unchanged, as a function that only reads |
| `noCandidates` | `:76` | what a job passes for candidates (CC.R17) |
| `place` | `:81` | private: under which profile id a decision is verified, 0 for its job's own, n for the n-th candidate. The one place where a stored input hash is compared |
| `verified` | `:98` | rows 3 and 8: `(reader, session, profile, candidates, decision, input)`, a Boolean as before: `place(...).nonEmpty` |
| `publication`, `publicationJoins` | `:115`, `:121` | `publication` keeps its text, now composed of its `SELECT` and the named joins, which the count's statement will share |
| `published` | `:134` | row 6: `(c, profile, session, revision, messages, job, run)` |
| `Version`, `chained` | `:150`, `:153` | row 8: the chain's statement as a function that only reads (was the private `chain`); `Version` is no longer private, since a `Reader` answers it |
| `Taken` | `:176` | ruling D2: a decision with the place of the profile id that verified it |
| `held` | `:187` | rows 4 and 8: by values, through the reader; answers `Either[Missed,Taken]` |
| `publishedDecision` | `:213` | rows 4 and 8: `(c, reader, session, profile, candidates, generation, window, input)`, no longer private |
| `byContent`, `read` | `:242`, `:280` | take the reader and the candidates; `read` makes `asking(c)` and drops the place |

Elsewhere: `IndexCheckpoints.scala:289` (`referenced` passes `asking(c)` and `noCandidates` to `verified`) and
`:357` (`decision`, the job's one call of `read`, passes `noCandidates`); `Database.scala:684` (`publishedContent`
gives `published` its six values); `ProblemPassages.scala:192` (`input(window, carry)`, row 7) with its two callers
`Models.scala:487` and `:644`.

### The changed lines of the test tree (CC.R15)

Three, each the arguments of a call of `verified` and nothing that the case asserts:

- `IndexCheckpointsTest.scala:339`: `PublishedDecisions.verified(_,of,named,input)` became
  `c => PublishedDecisions.verified(PublishedDecisions.asking(c),of.sessionId,of.profile,PublishedDecisions.noCandidates,named,input)`.
- `WindowReuseTest.scala:485`: `verified(c,later,Stored(…),x(1))` became
  `verified(PublishedDecisions.asking(c),later.sessionId,later.profile,PublishedDecisions.noCandidates,Stored(…),x(1))`.
- `WindowReuseTest.scala:553`: the same with `taken` in the place of `later`.

### What differs from the plan, and from the specification's letter

- Ruling D2 as taken: `read` has a fifth parameter; `held` and `publishedDecision` answer `Taken`.
- **Order of evaluation, kept.** `held` still sends the row of a decision first and asks for the job's values while
  that row is open, and for a reference only when its own input hash is the recomputed one; `publishedDecision`
  still asks for the chain before anything else. With `asking(c)` each of these is the statement that it was: the
  three pins pass unchanged.
- `publicationJoins` begins at `FROM`: `publication`'s statement is its `SELECT` list, one space and that text.
- A candidate does not change what is sent: it changes which hashes are computed from one answer. So no pin shows
  a job that passes a candidate; CC.N9 does (X12), by what the job then takes.
- The memory model (`MemoryPublications`) is not touched: it calls `names` and `inputHash`, which did not change.

### What failed first

One mutation by hand, then reverted: `asking`'s `values` gives `jobValues` the session in the job's place (two
UUIDs, so it compiles). `EmbeddingSpaceJobTest` 12 of 19 failed and `PublishedDecisionPostgresTest` 10 of 18, both
parts of CC.N13 among them (`20261206T092530Z-s2-swap.log`).

### What the next slice must know

- A `Reader` that keeps what it read is correct only where every statement of the read sees one snapshot: the
  count's units are REPEATABLE READ; a job's units are not, and a job uses `asking`.
- `place` returns the first profile id that matches, the job's own first: a candidate is never credited with a
  decision that the job's own profile verifies.

### Runs

| Log | Result | Load before, after |
|---|---|---|
| `20261206T092248Z-s2-pins.log` | the three pins on the refactored read: 28, 19 and 18 cases, none failed | 13.40, – |
| `20261206T092719Z-s2-u7.log` | the plan's U7 set and the five suites that the plan names for this slice: 17 suites, 242 cases, none failed | 22.18, – |
| `20261206T093203Z-s2-fast.log` | `test-fast.sh`: 85 suites, 1,007 cases, none failed or ignored | 12.67, – |

## Slice S3: the ninth change, `StoredMessages` is given how a read runs (CC.R9, the job's side)

### What was built, and where

- `RevisionContent.scala`: `StoredMessages.Reads` (`:179-181`), how one read of a revision's messages runs, and
  `StoredMessages.transactions(db)` (`:184-186`), each read a transaction of its own on `db`, which is what a claim
  had. The class takes a `Reads` in the place of the `Database` (`:112`), and its three ways of a read (`:130-132`:
  the values of a large message alone, a run of values whose sizes are held, the sizes and then a run) call it
  where they called `db.transaction`.
- `Database.scala:544`: a claim's reader is `new StoredMessages(StoredMessages.transactions(db),stored,count)`.

### The changed line of the test tree (CC.R15)

`OversizeGuardTest.scala:198`: `new StoredMessages(db,…)` became `new StoredMessages(StoredMessages.transactions(db),…)`.
With S2's three it is the fourth and last call site that CC.R15 names.

### What differs from the plan, and from the specification's letter

Nothing. A job's reads are transactions of their own as before: the pinned attempt has the pool's statement at
each borrow before every read, and it is unchanged.

### What the next slice must know

- A `Reads` must end a read so that the two planner settings of `keyed` are no longer in force: `transactions`
  does it by ending the transaction. The count's form is the unit's connection inside a savepoint that is rolled
  back and released (CC.R9); a release without the rollback keeps the settings (X7).
- The reader's state between reads (the sizes of the next 64 positions) is in the JVM, not in the transaction: it is
  the same under either form.

### Runs

| Log | Result | Load before, after |
|---|---|---|
| `20261206T093501Z-s3.log` | the three pins, `OversizeGuardTest`, `SessionReadsPostgresTest`, the two legs of `PassageWorkerContract`: 7 suites, 128 cases, none failed | 11.31, – |
| `20261206T093826Z-s3-fast.log` | `test-fast.sh`: 85 suites, 1,007 cases, none failed or ignored | 12.29, – |

## Slice S4: the count (CC.R2 to CC.R6, CC.R8 to CC.R10, CC.R12, CC.R21; CC.N1, N3, N5 to N8, N17)

The module and its suite, without what ends a unit (S5), candidates (S6) and the command (S7). A line of the count
has every field of CC.R12 from this slice on; the fields of the later slices are 0 until then.

### What was built, and where

- `chronicle/server/src/main/scala/chronicle/EmbeddingChangeCount.scala`, new. The class takes the pool, the
  configuration, the embedding resolution and how a unit's reader is made from the one that asks at each call;
  `run(observe,print)` is the count, one blocking section a unit (D9). Its parts, in the file's order:

  | Part | What it is |
  |---|---|
  | `unit` | a transaction of the pool, set REPEATABLE READ and read-only before its first statement, which is the check of both (`internal` otherwise) (CC.R8) |
  | `asked(owner)` | whether a claim would ask an owner: `ch_users.enabled` and `ChronicleIndexing.allowsOwnerSql` with the deployment's default, the claim's own two conditions (`Database.scala:484-485`) (CC.R3) |
  | `selected` | the list: `EmbeddingSpaceChange.selection(Destination.values)` with the live sources, by owner and source id |
  | `unselected` | the three kinds of CC.R12 in one statement over the same selection |
  | `listed` | the list's unit: the selection for the resolved profile's four values; where it selects nobody, an unknown destination (the ids `count-embedding-change:profile:<uuid>` and `count-embedding-change:space:<uuid>`, made for the run) and the selection for it (CC.R2) |
  | `row`, `rowStatement` | a source's row: `heads(" AND s.id=?")`, `rowState` and `rowHeads` of the retargeting over `Destination.values`, with the selection evaluated again for the source's owner (CC.R4) |
  | `within` | the reads of a session's messages: the unit's connection inside a savepoint that is rolled back and released; a read that fails keeps its own failure (CC.R9) |
  | `walk` | CC.R5: `RevisionContent.resolve` and `claimed`, `PublishedDecisions.published` for a job and a run that no row names, the publication's space by `publicationSpace` over `PublishedDecisions.publicationJoins`, then `ProblemPassages.Source.next`, `PublishedContent.covers`, `ProblemPassages.input`, `PublishedDecisions.publishedDecision` with `noCandidates`, `ProblemPassages.decode` and `accept` |
  | `classed`, `session` | the class in CC.R4's order, and the session's unit |
  | `once` | CC.R21's reader: the chain once a unit, a job's values once a unit for each job |
  | `ofAnotherSpace` | CC.R12's "of another space", one text for `noJobPublished`, `carriedFailedPublished` and `otherIdentityPublished` |
  | `Outcome`, `Reason`, `Field`, `counted`, `Lines` | the classes, and the lines from them |
  | `Moment` | what the walk tells its observer: the hooks of CC.N4 to CC.N6 |

- `IndexProfiles.scala:64`: `executablePolicies` is `private[chronicle]` (D4). No other line of that file.
- `chronicle/server/src/test/scala/chronicle/EmbeddingChangeCountTest.scala`, new: `EmbeddingChangeCountCases` (a
  run of the count read from `run`, the lines field by field, the archive of CC.N1, what a start and the worker
  make of each source) and the suite, ten cases: CC.N1 three times, CC.N3, CC.N5, CC.N6, CC.N7 twice, CC.N8, CC.N17.

### What differs from the plan, and from the specification's letter

- **The job's count pass is not in the walk.** A job reads every window of its head once before phase W
  (`Models.scala:592-602`, `count`), through the same reader, so a failure of the reader or of the cut anywhere in
  the head ends the job there. CC.R5 defines the walk as phase W over the expected windows, and CC.R13 says that the
  count says nothing of content beyond a publication; the walk follows that. So a head whose message beyond its
  publication is over the indexing budget is classed by its expected windows, and its job fails
  `index-budget-exceeded` in the count pass. CC.R11's "that the session's job meets at the same place" holds for the
  code, not for the place: the job meets a reader's failure of an expected window in its count pass, before phase W.
- **CC.N7, the queued job under another profile.** The specification's "which runs without an expected window" is
  asserted by what the worker said of the window (not of published content). The annotation model is not asked for
  it: the read takes the session's own earlier decision under its content hash, as it would without the change.
- **CC.N1's owner at the destination.** Its queued job is a rebuild's (the specification's own sequence: a rebuild
  under the destination). A rebuild's run takes no decision, so after the start the annotation model is asked for
  that window; the case counts it among the windows that are not expected.
- **The fixtures' processes without a start.** CC.N1's second run needs sources published under the destination's
  profile and an owner's rebuild under it while no start under it has retargeted. `EmbeddingChangeCountCases.unstarted`
  is a `PostgresStore` of the destination's configuration on a pool of its own, with no start made: what a release
  that does not retarget runs. `PostgresStore`'s public constructor is used; no line of `PostgresAdapter.scala`
  changes.
- **CC.N6 has two sessions.** A purge deletes the message rows of a head without an epoch (`ch_messages`, by the
  cascade of `ch_revisions`) and leaves an epoch's rows to the maintenance. So the snapshot is held by a head
  without an epoch (a read in a transaction of its own would fail `stale-claim` after the purge), and the
  planner's settings by a head on an epoch (only its reads set them, `RevisionContent.scala:140`). The locks are
  asserted for both.

### What failed first

Each mutation of 10.3 that this slice's cases must catch, made by hand in `EmbeddingChangeCount.scala`, run, and
put back byte for byte (`mutate.py` and `mutations-s4.py` in the evidence directory hold each edit; the file was
compared with its text before the mutation after each run). All 19 failed the case that the specification names:

| | The mutation as made | Cases failed | Log |
|---|---|---|---|
| X2 | at a window without a published decision the walk takes a verified decision of the run of the head's job under the earlier target | CC.N3 | `20261206T102834Z-mut-X2.log` |
| X3 | the source's row is evaluated for the resolved profile's own values | CC.N1 and six more | `20261206T102938Z-mut-X3.log` |
| X5 | every session is classed in the list's unit, and its own unit answers that class | CC.N5, CC.N17 | `20261206T103009Z-mut-X5.log` |
| X6 | a read runs in `db.transaction` | CC.N6 | `20261206T103042Z-mut-X6.log` |
| X7 | the savepoint is released without the rollback | CC.N6 | `20261206T103116Z-mut-X7.log` |
| X8 | the line that classes `unregistered` removed | CC.N7, both | `20261206T103150Z-mut-X8.log` |
| X9 | the first total holds every owner | CC.N8 | `20261206T103225Z-mut-X9.log` |
| X10 | `asked` is `ch_users.enabled` alone | CC.N8, CC.N1 | `20261206T103259Z-mut-X10.log` |
| X15 | the list selects for a known destination by `Destination.registered` | CC.N1 third, CC.N7 both | `20261206T103331Z-mut-X15.log` |
| X16 | the row's state without `rowHeads`' condition | CC.N1, all three | `20261206T103403Z-mut-X16.log` |
| X18 | every `noJob` source is counted in `noJobPublished` | CC.N1, CC.N5, CC.N7 | `20261206T103433Z-mut-X18.log` |
| X21 | at a window without a published decision the walk takes a verified decision that the session's jobs hold under the input's content hash | CC.N3, CC.N1 | `20261206T102908Z-mut-X21.log` |
| X23 | `noJobPublished` also counts `noJobEmbedded` | CC.N1 second, CC.N7 | `20261206T103503Z-mut-X23.log` |
| X24 | "of another space" without the comparison of the spaces | CC.N1 second | `20261206T103536Z-mut-X24.log` |
| X26 | `unselected` joins the target's profile whatever its policy | CC.N1, all three | `20261206T103610Z-mut-X26.log` |
| X28 | "of another space" also for a generation whose profile no row registers | CC.N7, both | `20261206T103644Z-mut-X28.log` |
| X29 | `once` asks the chain at each call | CC.N17 | `20261206T103719Z-mut-X29.log` |
| X30 | `once` asks a job's values at each call | CC.N17 | `20261206T103755Z-mut-X30.log` |
| X31 | `otherIdentityPublished` without the owner's `indexing` | CC.N1, all three | `20261206T103832Z-mut-X31.log` |

Before that, of the suite's own first runs: `publishedBy` claimed another job than the one it had ingested, where the
fixture had left a queued job of the same owner before it (the fixture's order was changed: what stays queued is
made last); and CC.N7's second case expected an annotation request that the read's content hash makes unnecessary
(above).

### What the next slice must know

- `session` is the place for what ends a unit: a `DomainError` of `classed` is the walk's own; a `StorageFailure`
  leaves `unit` classified by `PostgresFailures.boundary`. The unit's own check is outside `classed`.
- `Field` has the fields of S5 and S6 already; `counted` gives them no session yet.
- A hook is given the unit's connection (`Moment.Listing`, `Begun`, `Read`): a case that ends a unit by a timeout
  sets the limit on that connection with `SET LOCAL`, inside the unit.
- The fixtures of U7 that this suite calls claim "the owner's one claimable job": a fixture that leaves a queued or
  a leased job of an owner makes it last, or fails it at once with a terminal code (`EmbeddingChangeCountCases.failure`).

### Runs

| Log | Result | Load before |
|---|---|---|
| `20261206T101035Z-s4-n1.log` | CC.N1, three runs, the first time all three passed | 12.40 |
| `20261206T103925Z-s4-count-u7.log` | `EmbeddingChangeCountTest` 10, U7's twelve suites 163, `EmbeddingIdentityStartTest` 15: 14 suites, 188 cases, none failed | 28.72 |
| `20261206T104306Z-s4-fast.log` | `test-fast.sh`: 85 suites, none failed | 29.68 |

## Slice S5: what ends a unit, and what ends the count (CC.R11, CC.R13; CC.N4, CC.N10)

### What was built, and where

- `EmbeddingChangeCount.session`: a `DomainError` of `classed` is the session's (`Outcome.Faulty(code)`); a
  `StorageFailure` of the class `DeadlineExceeded` or `LockTimeout` that leaves the unit is `Outcome.NotWalked`
  (`Missed.Timeout`, `Missed.Lock`), and nothing is tried again; every other failure is raised and ends the count
  where it happens. A failure of the list's unit is raised by `listed`, which catches nothing.
- `counted` gives `faulty`, `notWalked` and its two reasons their sessions. `Lines.tail` adds a line for each code
  under which a session was faulty, in the order of the codes, and its last line says `incomplete` where a session
  was not walked. `run` answers whether the count is complete; the command's status is S7's.
- The suite: CC.N4 in four cases (a session's unit, a lost connection, the list's unit, a stop) and CC.N10.
  `EmbeddingChangeCountCases.Run` is a count whose lines and classes can be read where it fails or is stopped; its
  `io` is the count in the stage `count-embedding-change`, so that a case reads the one line of a failed command
  from `Main.failureLine`, as `Main` will print it. `Held` is an exclusive lock that another connection holds.

### What differs from the plan, and from the specification's letter

- **CC.N10 has two of the three `internal` states.** A decision "that cannot be applied" has no stored state:
  `ProblemPassages.decode` validates a decision for the window with the flag that `accept` validates it with again
  (`ProblemPassages.scala:390-392`, `:194-196`; a state's `carry` is its open passage's, `:179`), and what `accept`
  does beyond that cannot fail for a window that `Source.next` cut (the tail's bound: a fragment has at most 2,048
  bytes, a byte at most six in JSON text, a message id and a role at most 320 units, under the 16 KiB of
  `maximumTailJsonBytes`). The count maps a failure of `accept` to `internal` as the worker does
  (`Models.scala:647`); that line is held by review, and by no case. The case has a decision that does not hash to
  its output hash, one that does not decode, and a message beyond the budget.
- **The unit's own check is no session's fault.** A unit that PostgreSQL does not report read-only at REPEATABLE
  READ fails `internal` (CC.R8); that failure is raised and ends the count, in a session's unit as in the list's.
  CC.R11's `faulty` is of the walk's code, which `classed` is.
- **How a case ends a unit by a timeout.** The hook sets the limit on the unit's own connection (`SET LOCAL
  statement_timeout` or `lock_timeout`, 300 ms) while another connection holds an exclusive lock on a table that
  the unit's next statement reads: the statement that PostgreSQL ends is the unit's own.
- **How a case stops a count.** The count runs as a future that can be cancelled (`unsafeToFutureCancelable`); the
  hook holds the first session's unit, the case asks for the stop, sees that it has not taken effect after 500 ms,
  and lets the unit go on. The stop then takes effect at that unit's end: its class was told, no line follows.

### What failed first

| | The mutation as made | Cases failed | Log |
|---|---|---|---|
| X4 | the last line's word is `complete` whatever was walked | CC.N4, a session's unit | `20261206T111656Z-mut-X4.log` |
| X13 | a failure of the class `Unavailable` is `notWalkedTimeout` | CC.N4, a lost connection | `20261206T111738Z-mut-X13.log` |
| X14 | `classed` without the catch of a `DomainError` | CC.N10 | `20261206T111815Z-mut-X14.log` |

**A stall seen once, not explained.** In the first run of the suite with this slice's cases
(`20261206T105002Z-s5-count.log`) the case of the stop passed after 60.2 s, where it takes 1 to 2 s. PostgreSQL
ended one connection by the idle-in-transaction timeout of 60 s at that case's end (the cluster's `server.log`,
10:51:31.947 UTC): the unit that the hook held was held for the hook's whole bound, so the case's thread came to
the stop about 59.5 s late. In that form the case started the count by `io.start.unsafeRunSync()`, which waits for
an answer of the runtime before the case goes on. Tried: the same case alone, the four cases of CC.N4 together and
the whole suite five times with the times of each step printed (`…-s5-debug-*.log`), and 400 rounds of the same
pattern of blocking sections, start and cancel without a database (`20261206T111325Z-s5-probe.log`): no stall
again. Changed: the case starts the count without waiting for the runtime (above), the hook's bound is 50 s, below
PostgreSQL's 60 s, and the case fails where the bound and not the case let the unit go on, so that a stall cannot
pass unseen. **Not established:** the cause. The count's own path was not late in that run: its list and its first
unit followed each other at once.

### What the next slice must know

- A failure inside a continuation under candidates must not leave the unit's transaction failed: a statement that
  PostgreSQL ended leaves it so until a rollback, and the unit then cannot end as a unit that classed its session.
  The continuation is therefore a savepoint of its own (S6).
- The four cases of CC.N4 do not run a worker; CC.N10 runs one, after its count.

### Runs

| Log | Result | Load before |
|---|---|---|
| `20261206T105002Z-s5-count.log` | the suite, 15 cases, none failed; the stall above | 18.82 |
| `20261206T111953Z-s5-count-u7.log` | `EmbeddingChangeCountTest` 15, U7's twelve suites 163: 13 suites, 178 cases, none failed | 10.38 |
| `20261206T112306Z-s5-fast.log` | `test-fast.sh`: 85 suites, none failed | 5.62 |

## Slice S6: candidates (CC.R7; CC.N9, CC.N16)

### What was built, and where

- `EmbeddingChangeCount` takes the candidates, profile ids in the caller's order. Where a walk stops at a window
  with the reason `own` and a candidate was named, `continuation` walks on from that window with the same reader,
  the same source and the state that the walk had there: `PublishedDecisions.publishedDecision` with the
  candidates, each decision decoded and applied as before. `Taken.place` says which profile id verified (0: the
  job's own; n: the n-th candidate), and the continuation counts the windows by candidate.
- `Outcome.Unmatched` holds what the continuation gave (`Continued`): `Without`, `Whole(windows by candidate)`,
  `Short` (a window took no decision under the candidates either), `Unfinished`. It is no part of the class:
  `unmatched`, its reason and `unmatchedOwnKeyed` are fixed before the continuation begins.
- `counted` gives `unmatchedOwnCandidate` the sessions whose continuation was whole and
  `unmatchedOwnCandidateUnfinished` those whose continuation did not end. `Lines.tail` has a line for each
  candidate after the totals, in the arguments' order, by its place from 1: the sessions of `unmatchedOwnCandidate`
  in which it verified a decision, and the windows. The first line has the number of candidates.
- `Moment.Continuing(session,c)`: the beginning of a continuation, inside its savepoint (CC.N16's hook).
- The suite: CC.N9 (five counts with other candidates over one archive, then the start and the jobs) and CC.N16.

### What differs from the plan, and from the specification's letter

- **The continuation is a savepoint of its own.** CC.R7 says that a statement that runs or waits too long in it
  "only ends it". A statement that PostgreSQL ended leaves the unit's transaction failed until a rollback, and a
  failed transaction cannot end as the unit of a session that was classed. So the continuation begins with a
  savepoint and ends with the rollback to it and its release, whatever it gave; the reads of messages inside it
  keep their own savepoints. A limit that a statement of the continuation ran into is told from any other failure
  by `PostgresFailures.statementCancelled` and `lockTimeout`, on the driver's own exception, inside the unit: any
  other `SQLException` is raised and ends the unit as in the walk before (CC.R11).
- **A candidate applies to a decision's stored hash, not to a reference's own.** `PublishedDecisions.held` computes
  a reference's input hash for the holding run with its job's profile alone (S2 left it so); the candidates enter
  where a decision is verified (`place`), an own decision or the one that a reference names. That is CC.R7's
  letter ("the stored input hash of a decision").
- **CC.N9's "decision of another session's job"** is reached through a reference: the session's published run holds
  window 0 as its own decision under the candidate and window 1 by a reference, recorded for the input, to a
  decision of a job of another owner's session with the same text, whose stored hash is the one computed for that
  job's run with the candidate. Under the candidate the continuation stops there (`Short`): the named job is not
  the session's.

### What failed first

| | The mutation as made | Cases failed | Log |
|---|---|---|---|
| X11 | `PublishedDecisions.jobValues` without the condition that the job is the session's | CC.N9, CC.N17 | `20261206T135355Z-mut-X11.log` |
| X12 | `IndexCheckpoints.decision` passes the fixture's first candidate in the place of `noCandidates` | CC.N9 | `20261206T135436Z-mut-X12.log` |
| X25 | the continuation without its catch | CC.N16 | `20261206T135517Z-mut-X25.log` |

The suite's own first run with the two cases passed.

### What the next slice must know

- The command validates its candidates before it builds anything (CC.R1): the count takes them as they are.
- A line never holds a candidate's id; CC.N9 asserts it of every line.

### Runs

| Log | Result | Load before |
|---|---|---|
| `20261206T135154Z-s6-count.log` | the suite, 17 cases, none failed | 44.79 |
| `20261206T135722Z-s6-count-u7.log` | `EmbeddingChangeCountTest` 17, U7's twelve suites 163: 13 suites, 180 cases, none failed | 36.51 |
| `20261206T140239Z-s6-fast.log` | `test-fast.sh`: 85 suites, none failed (a first try was not started: the load was 84.97) | 49.19 |

## Slice S7: the command (CC.R1; CC.N2, CC.N11, CC.N15)

### What was built, and where

- `Main.scala:39-47`: the case `"count-embedding-change"::path::candidates`. In this order: the candidates are
  judged in the stage `count-embedding-change` (`EmbeddingChangeCount.candidates`), the file is read in the stage
  `config`, the identity is resolved by `identified` as `migrate` and `reseed-claim-order` resolve it, the archive
  of a command is opened by `command` in the stage `database`, and the count runs in the stage
  `count-embedding-change`, each line to standard output by `System.out.println`. The status is success where the
  count answers that it is complete, and a failure otherwise. `:53`: the usage line names the command.
- `PostgresLifecycle.scala:352`, `:358`: `Command` has `count`, the count on the command's pool for the candidates
  that it is given, with the reader that holds what it read for its unit (`EmbeddingChangeCount.once`).
- `EmbeddingChangeCount.candidates` (`:269`): each a profile id of 64 lower-case hexadecimal digits, none twice;
  `invalid` otherwise. `listed` (`:98-103`): before anything of the archive is read, the list's unit refuses
  `migration-required` where the ledger of migrations has no row 33, with the reseed's two statements and its
  message (`ClaimOrderSeed.scala:28-30`), and without its start lock.
- The suite: CC.N2, CC.N11, CC.N15, by `Main.run` in process (`IdentityCases.command`, as the suites of `migrate`
  and of the reseed run a command).

### The changed lines of `Main.scala` and `PostgresLifecycle.scala` (the coordinator's notices of 2026-12-06)

`Main.scala`: nine lines added (the case) and the usage line changed; `identified`, `command`, `start`, `reseed`
and the failure's line are as they were. `PostgresLifecycle.scala`: the constructor of `Command` and its one call
changed, two lines of its comment added. **The command opens no runtime of its own:** it goes through
`identified` and `command` as `reseed-claim-order` does, so the sessions of the database that it opens are that
command's (the wait's probe; for a declared block the identity stage's read of the saved adoption, which today is
on a pool of its own, `EmbeddingIdentity.scala:54-57`; the command's pool), and the count's units run on the
command's pool alone. When the correction of the start's read is on `main`, the case's two calls follow what it
left (ruling of 2026-12-06).

### What differs from the plan, and from the specification's letter

- **The candidates are judged before the configuration is read**, which is before the database is read (CC.R1): a
  refusal needs no file. CC.N15 gives a file whose database does not answer.
- **An incomplete count's status is a failure without the line of a failed command.** CC.R13 says of it only the
  last line and the status; the line of a failed command (`Main.scala:67-71`) is of a command that ended by a
  failure, and an incomplete count ended by its last line.
- **The floor of migration 033 is the list's unit's second and third statement**, after the unit's own check, and
  before the observer's first moment: a refused count has begun one unit and no other (CC.N11: "no unit after the
  check").
- **CC.N11 drops and restores.** The two tables of migration 040 and its row of the ledger are dropped by SQL; the
  case puts them back, whatever it found, by the migration's own file, which is idempotent, and row 33 by an insert.
- **CC.N2's "each unit reported read-only at repeatable read"** is read by the walk's observer in a second count
  of the same archive by the function, since a command has no observer; the ten tables are compared again after it.

### What failed first

| | The mutation as made | Cases failed | Log |
|---|---|---|---|
| X1 | the walk inserts a reference for each decision that it takes | CC.N2 and every case with a verified window (PostgreSQL refuses the write, `25006`, and the count ends by it) | `20261206T141157Z-mut-X1.log` |
| X19 | the count records the resolution's adoption before its list | CC.N2, CC.N11 | `20261206T141245Z-mut-X19.log` |
| X22 | the count registers the catalog's profile before its list | CC.N2 | `20261206T141506Z-mut-X22.log` |

The suite's own first run with the three cases passed.

### What the next slice must know

- The command is not yet in a native executable that was run: that is S9's and S10's, on the coordinator's word.
- `chronicle/docs/operations.md` does not name the command yet (S10, after the merge of `main`).

### Runs

| Log | Result | Load before |
|---|---|---|
| `20261206T140909Z-s7-count.log` | the suite, 20 cases, none failed | 50.53 |
| `20261206T141647Z-s7-around.log` | `EmbeddingChangeCountTest` 20, `EmbeddingIdentityStartTest` 15, `StartFailureLineTest` 2, `ClaimOrderMigrationTest` 6, `ArchiveLifecyclePostgresTest` 11, the three pins' suites 65: 8 suites, 119 cases, none failed | 40.91 |
| `20261206T142032Z-s7-fast.log` | `test-fast.sh`: 85 suites, none failed | 25.87 |

## Slice S8: the script of the profile ids (CC.R18; CC.N14)

### What was built, and where

- `chronicle/scripts/embedding-profile-ids.py`: from the members of a profile's and its embedding space's registry
  rows and, for each of the two endpoints, the address or its hash, it prints `v1-space`, `v1-profile`, `v2-space`
  and `v2-profile`, a line each. It reads no database and no file. A member is one option (`--embedding-model=…`,
  …, `--passage-identity=…`); an endpoint is `--embedding-endpoint=ADDRESS` or `--embedding-endpoint-hash=HASH`,
  one of the two, and so for the annotation's. A refusal is status 2, a line on standard error, nothing on
  standard output. The JSON text of a member is the member between two quotes, which holds for the characters
  that the script admits; no JSON library decides a character's text.
- `chronicle/server/src/test/pinned/embedding-change/v1-ids.json`: the pinned vector for invented values (the hash
  of the embedding endpoint's address, the v1 space's id, the v1 profile's id). `v1-ids.sql` beside it is the
  statement that made it, once: the two functions of the retirement's SQL at the tag `legacy-retirement-tooling`
  (`scripts/one-off/legacy-retirement/sql/chronicle/30-identity.sql:24-40`, character for character; compared by a
  script) and the expressions of its checks of a v1 space (`:81`) and of a v1 profile (`:114`). It was run by psql
  on this unit's cluster (PostgreSQL 18.7), database `postgres`; its output is `v1-ids.psql.out` in the evidence
  directory, and its first line is the file.
- `chronicle/server/src/test/scala/chronicle/EmbeddingProfileIdsTest.scala`: three cases, no database. The
  script's v2 ids for two configurations (the fixtures' own, and one with other values, prefixes with spaces and
  punctuation among them) equal `EmbeddingSpaceDescriptor.from(…).id` and `IndexProfileCatalog.current(…)`'s
  profile; its v1 ids for the invented values equal the vector's, with both addresses and again with the vector's
  hash in the embedding address's place; and the refusals of CC.R18.
- `nix/pkg/chronicle/source.nix`: the script joins the scripts of the test source (D5).
  `chronicle/scripts/fast-suites.txt`: the suite is in the fast list, between its neighbours in the list's order.

### What differs from the plan, and from the specification's letter

- **The suite is in the fast list.** It has no database, and both checks that run suites have python3
  (`nix/pkg/chronicle/backend-validation.nix:6`, `nix/tests/sbt-suite.nix:8`); the full lane runs it too, as it
  runs every suite.
- **Refused beyond CC.R18's list:** an endpoint given both as an address and as a hash, or not at all; a member
  that is missing (the option parser's own refusal, status 2); an option that is abbreviated. Dimensions are an
  integer in its shortest form (`03` is refused): another form would be another JSON text.
- **The script was first run by hand** against the vector, before its suite existed: it gave the vector's two ids
  at its first run.

### What failed first

| | The mutation as made | Cases failed | Log |
|---|---|---|---|
| X20 | the v1 space is hashed with the label `embedding-space-v2` | CC.N14, the vector | `20261206T142544Z-mut-X20.log` |
| X27 | an address is digested between two quotes | CC.N14, the vector (the v2 ids still equal the catalog's) | `20261206T142604Z-mut-X27.log` |

The suite's first form did not compile (`given` is a word of the language; two names were changed).

### Runs

| Log | Result | Load before |
|---|---|---|
| `20261206T142412Z-s8-ids.log` | `EmbeddingProfileIdsTest`, 3 cases, none failed | 36.43 |
| `20261206T142731Z-s8-fast.log` | `test-fast.sh`: 86 suites, none failed | 36.91 |

## Slice S9: the measurement (CC.R20; ruling D7)

### What was built, and where

- `chronicle/server/src/test/scala/chronicle/EmbeddingChangeCountMeasurement.scala`: a runnable object of the test
  tree. No suite runs it, no case is about it, and the fast list and the lane do not know it. Its four modes, each
  `Test/runMain chronicle.EmbeddingChangeCountMeasurement <mode> …` from `chronicle/`:
  - `generate JDBC_URL SESSIONS.tsv DIRECTORY`: a start of the fixtures' configuration on the database
    (`Database.initialize`), a refusal if the database has a source, then the sessions of the file, each in one
    transaction (four at a time), then `VACUUM (ANALYZE)` and `CHECKPOINT`. A session's rows are written by SQL
    with the server's own functions for everything the count compares: the windows are those that
    `ProblemPassages.Source` cuts of the stored messages, a window's input is `ProblemPassages.input` with the
    carry that `ProblemPassages.accept` leaves, a decision is stored under `PublishedDecisions.inputHash` for its
    run, its job's profile and its revision's binding id and digest, with `IndexCheckpoints.hash` of its value and
    `IndexCheckpoints.content`. It fails if the cut does not give the windows the file names.
  - `walk JDBC_URL SESSIONS.tsv DIRECTORY`: the count's class (`new EmbeddingChangeCount(…).run`) with a hook that
    takes each unit's time between `Moment.Before` and `Moment.Classed` and counts its reads of messages; the
    count's lines, a summary, and `DIRECTORY/units.tsv` (a line a session).
  - `jobs …`: the generator's own check, for a trial of at most 100 sessions, whose rows it changes: a start under
    another embedding space and a worker (scripted models) over every job. It fails unless every published session
    is `Complete` under the other space and the annotation model was asked for exactly the windows that are not
    of published content.
  - `space JDBC_URL DIRECTORY REVISION`: writes `config-REVISION.json`, the same configuration under another
    embedding space, for the command on rows that the first configuration's start made (a pending change).
- `DIRECTORY/config.json` is the fixtures' configuration on the given database with its identity declared, with
  copies of the four files it names: what the native command is given too.
- No production line changed in this slice.

### The rows (D7: the counts of the specification's 9.3, with the server's own hashes)

`docs/drafts/20261205-0030-embedding-models/u7c-measurements/generate.py` wrote the list of sessions, as for the
measurements of 9.3 (`sessions.tsv`, `sessions.summary` in the evidence directory): 13,067 sessions of one owner;
9,908 published at their head on a revision of an epoch (`E`: 77,708 windows, the most 1,419; chains of 37,303
members, the longest 1,041, which is the head of 1,419 windows'), 3,115 published at a head without an epoch (`L`:
29,001 windows, the most 911), 5 published below a head that does not continue them (`B`), 39 never published (`N`:
33 with a `Failed` job, 6 `Queued`). As read from the cluster after both runs (`s9/rows.sql`, `s9/rows.out`):

| | The rows | The team's reading (the specification's 9.2) |
|---|---|---|
| Windows, decisions | 106,709 decisions of stage `Annotation`, each 2,174 bytes | 109,392 windows recorded **[M 45]**; a decision's size no reading has |
| Messages of epochs | 2,487,436 (32 a window, 2,894 bytes of text each): 7,099 MB as text, 4,482 MB stored; the largest session 45,408 messages, 130 MB as text, 82 MB stored | 2,056,891 messages, 7.27 GB of stored message bytes, the largest session 128 MB **[M 45]** |
| Snapshots of published heads without an epoch | 3,120 (the 3,115 and the 5), 3,067 MB stored together, the median 434 kB, the 99th percentile 9,957 kB, the largest 96 MB (100,928,287 bytes stored, 172,780,486 as text: 29,152 messages, the head of 911 windows) | 3,115 heads, 2.35 GiB together, the median 294 kB, the 99th percentile 8.7 MB, the largest 88.1 MB **[M 54]** |
| Generations | 40,423, each with its lineage row; the longest chain 1,041 | chains of 40,425 members, the longest 1,041 **[M 47]** |
| The database | 11 GB: `ch_epoch_messages` 4,860 MB, `ch_revisions` 3,217 MB, `ch_messages` 1,813 MB in 928,025 rows, `ch_index_checkpoints` 833 MB in 533,566 rows (four embedding parts of about 1 kB beside each decision) | |

**Assumed, as in 9.3, because no reading has it:** the chain of 1,041 is the head of 1,419 windows', and every chain
of more than one member is of an epoch; a snapshot holds its messages and as much again as its file. **Different
from 9.3's rows:** a window is 32 messages of 2,894 bytes, where 9.3 had 26.46 messages of 3.5 kB a window: the
same bytes a window, and whole windows, because here the server's cut makes the windows (a message of that size is
two fragments, and 64 fragments fill a window). So the rows have 21 % more messages on an epoch than the team's
archive. The snapshots are 27 % more in all than **[M 54]** and the largest 9 % more: what the count reads of
heads without an epoch leans high by about that. A message's text repeats by half, and how the team's values
compress no reading says.

**What the generator's check established, on a trial** (22 sessions of every kind on a database of their own on
this unit's `/tmp` cluster; `…-trial-generate.log`, `…-trial-walk.log`, `…-trial-jobs.log`): the count classed 17
`verified` through all of their 153 windows, 4 `nothingExpected` and 1 `carriedFailed`; then a start under another
space and a worker over every job: `published sessions 17, of them Complete under the other space 17; annotation
requests 4, of pending windows 4`. So on generated rows what the count calls verified a job of another space takes
without an annotation request. The trial is no measurement.

### The cluster, the build and the two runs (each once, on the coordinator's word of 14:44 UTC)

- **The cluster**: a directory of this unit's own under `/mnt/dev-data/pavel-legacy-rehearsal/`
  (`u7c-build.l62cmk`, made by `scratch.sh` of the evidence directory): PostgreSQL 18.7 of the repository's shell,
  8 GB of shared buffers, listening on 127.0.0.1 alone and on no Unix socket, the fixtures' password, `fsync`,
  `synchronous_commit` and `full_page_writes` off, no autovacuum. Its server log has no error
  (`s9/scratch-server.log`). **Stopped and removed at 15:53 UTC**, after the reads of the table above; it held 23
  GB with its write-ahead log, not the "about 15 GB" that the line to the coordinator had named.
- **The volume**: leg H of the upload harness (the campaign's own long check, niced) wrote to the same volume
  throughout; the coordinator read about 5 MB/s of writes at 3 % utilisation at 14:34 UTC. The second report of
  `iostat -dx 2 2` for `dm-0` is given below at each start and end.
- **The load**: 13,067 sessions generated in 399 s (`20261206T145208Z-s9-generate.log`), begun 14:52:08 UTC at a
  load of 44.40 53.34 48.80 (`dm-0`: 490 w/s, 31,832 wkB/s, 4.10 % utilised), ended 14:59:11 at 34.37 41.03 44.69.
- **The native build**: `nix build --no-link --print-out-paths .#chronicle.nativeArtifact` at `4c3334cbc`, the tree
  clean when it was evaluated; begun 14:56:08 UTC at a load of 33.71 44.02 46.12, ended 14:58:49 with status 0
  (`native-build-s9.log`, `native-build-s9.out`):
  `/nix/store/1b3aq4i8kp74ggf4f5vabyvwc77wiv44-chronicle-native-development-artifact-0.1.0`, whose executable is
  `libexec/chronicle-server` (73,598,096 bytes, statically linked). Run without arguments it prints the usage line
  with `count-embedding-change CONFIG.json [CANDIDATE ...] (writes nothing; not beside a start)`.

| | Run (a): the walk on the JVM, with the hook | Run (b): the command as the native executable runs it |
|---|---|---|
| What ran | `walk` under sbt (`Test/runMain`, a forked JVM of GraalVM CE 25 with the host's default heap, at most 30,688 MiB), one connection | `…/libexec/chronicle-server count-embedding-change s9/config.json` under `/usr/bin/env time -v`, on the same rows |
| Start | 15:01:36 UTC; load 30.43 35.94 42.19; `dm-0` 76.5 w/s, 15,402 wkB/s, 2.95 % utilised; no `chronicle/scripts/test-postgres.sh` running | 15:26:13 UTC; load 25.41 39.89 37.48; `dm-0` 317.5 w/s, 13,272 wkB/s, 3.05 % utilised; none running |
| End | 15:15:08 UTC; load 33.32 27.21 32.31; `dm-0` 98 w/s, 6,090 wkB/s, 2.00 % utilised; **one `test-postgres.sh` of another checkout was running** (it began during the run) | 15:51:59 UTC; load 40.68 39.65 36.91; `dm-0` 3,052 r/s (12,208 rkB/s), 280.5 w/s, 19,472 wkB/s, **85.75 % utilised** (whose reads, this unit did not find out; the command's process read no block: `File system inputs: 0`); none running |
| The load between, at the readings taken | 25.17, 21.23 | 24.46, 37.64, 27.78, 39.66, 53.56 (15:47:41, while landing 12's second run built), 39.71 |
| The count's last line | `embedding change count complete: 13067 of 13067 sessions walked in 796 s` | `embedding change count complete: 13067 of 13067 sessions walked in 1543 s` |
| Sessions a minute | **984** (796.9 s) | **508** (1,543 s; the process 25:43.70 by the wall clock) |
| The classes | verified 13,023, nothingExpected 11, carriedFailed 33; every other number 0 | the same lines, character for character but for the seconds (`diff` of `s9/run-a.lines` and `s9/run-b.stdout`) |
| The units | on an epoch (9,908): 567.7 s in all, the median 38.2 ms, the 99th percentile 303.7 ms; at a head without an epoch (3,115): 227.7 s in all, the median 34.3 ms, the 99th percentile 622.3 ms; `B` and `N`: 2 to 13 ms. 55 units above 1 s, 3 above 5 s, none above 10 s. 56,640 reads of messages; 7.45 ms a window over all | **not measured**: the command has no hook |
| The longest unit | **8.89 s**: the head of 1,419 windows on an epoch, with the chain of 1,041 members (45,408 messages in 710 reads; 130 MB as text). Then **7.88 s**: the head of 911 windows without an epoch (29,152 messages in 456 reads; its snapshot 96 MB stored, 173 MB as text). Then 6.51 s (1,050 windows, a chain of 150) | by the two runs' ratio (1.94) about 17 s: **inferred**, not measured |
| Memory | the JVM's memory pools' peaks together 686 MiB (no bound was set: it says what a JVM with room used, not what the count needs) | **peak resident set 95,000 kB (93 MiB)**; 1,275 s of user and 75 s of system time, 87 % of one core; 23,555,419 minor page faults, no major one |
| Evidence | `20261206T150139Z-s9-run-a.log`, `s9/units.tsv`, `s9/run-a.record`, `s9/run-a.lines` | `s9/run-b.stdout`, `s9/run-b.stderr` (the output of `time`), `s9/run-b.record` |

Both runs had the limits of the fixtures' configuration (a statement 30 s, a lock 35 s, an idle transaction 60 s)
and ended with `notWalked=0`. Both read rows that had just been written or read, on a host with memory for all
of them: no cold cache is in either figure.

**What the two figures say.** The statements alone took 194 s in CC.R21's order on 9.3's rows (a psql script);
the command's own work (the cut, the hashes, the decoding and the application of each decision) is the larger
part, and it is what bounds the native run: one core at 87 %, PostgreSQL waiting for it. The native executable is
slower than the JVM by a factor of 1.94 on this work. **For CC.R19's text: a count of an archive of this size
(13,067 sessions, 106,709 windows) took 26 minutes by the native executable, on one core and one connection, with
93 MiB; its longest unit, and so the longest time one snapshot of the database was held, was of the order of ten
to twenty seconds.** A deployment's processor and a cold cache change the figure; nothing here measures either.

### What differs from the plan, and from the specification's letter

- **CC.R20 asks for the longest unit "with the command".** A unit's time is taken by the hook of the count's class
  on the JVM (run (a)); the command as an operator runs it has no hook, and run (b) gives its whole length and its
  memory. The native longest unit is inferred from the ratio.
- **Run (a) ran on a tree with one uncommitted change of the test tree** (`dirty=1` in its log's head): the mode
  `space` had been added to the measurement's object and compiled before the run; it is `59ef3e35e`, and no line
  of the walk's path differs from the commit before. The native executable is of `4c3334cbc`.
- **A lane of another checkout began during run (a)**, and landing 12's second run built during the second half of
  run (b); the word forbade a start beside a lane, and neither run started beside one. Nothing was repeated.
- **The rows have 32 messages a window**, not 26.46 (above).
- **A smoke of the native executable before run (b)**, on the trial's database (22 sessions, after the check `jobs`
  had changed it to another space, so a return: `counted=pending … identity=adopted`, 21 verified, 1 carriedFailed,
  `complete`, status 0; `trial/native-smoke.stdout`): it is not the native run of the brief's "Runs", which is made
  at the build's end on the merged tree, with the JVM's lines beside it.

### What failed first

- The generator's first run failed `scala.MatchError: null` (a `null` parameter of `Sql.exec`; the source's row is
  written through a batch now), then `migration-required` twice: `Database.initialize` on a database where an
  earlier attempt had left sessions (the trial's database is made anew by `trial-db.sh` before each generation),
  and `50 epoch revisions lack the archive projection of lexical version 1`, the start's own gate
  (`ArchiveProjection.scala:129`): a revision of an epoch has its row of `ch_revision_info` with the lexical
  version now, as an ingest writes it.

### What the next slice must know

- The native executable of `4c3334cbc` is at the store path above (`native-artifact.path` in the evidence
  directory). After the merge of `main` and the texts the artifact's store path is evaluated again, and the end's
  native run is of the tree as it then is (the coordinator, 14:35 UTC: landings 12 and 13 change the server, so the
  merge changes the executable in either order).
- The trial's database (`u7c_trial` on this unit's `/tmp` cluster) is after a change: its owners target the profile
  of the revision `measurement-space-2`. `trial-db.sh` makes it anew.
- `measure.sh LABEL MODE …` in the evidence directory runs one mode of the object under sbt without the fixtures'
  variables; `timed-run.sh a|b` is what started the two runs (it waits for a load below 50 and for no lane, at most
  twenty minutes, and records the start and the end).

### Runs

| Log (evidence directory) | What | Result |
|---|---|---|
| `20261206T144554Z-trial-generate.log`, `20261206T144716Z-trial-walk.log`, `20261206T145008Z-trial-jobs.log` | the trial: 22 sessions generated, walked, and taken by jobs of another space | status 0 each |
| `20261206T145208Z-s9-generate.log` | the load | 13,067 sessions in 399 s; status 0 |
| `native-build-s9.log` | the native build | status 0, 2 min 41 s |
| `20261206T150139Z-s9-run-a.log` | run (a) | status 0 |
| `s9/run-b.stdout`, `s9/run-b.stderr` | run (b) | status 0 |

## Slice S10: the merge of `main`, the texts, the end's runs (CC.R19, CC.R20; rulings D8, D9)

### What was built, and where

- **The merge** (D8): `54d2e743c`, `main` at `b96d03b19`, without a conflict. Of Chronicle it brought unit U7t's
  operations text (four commits; `chronicle/docs/operations.md`, two lines of `chronicle/CONTRACT.md`) and
  **nothing of the server**: landings 12 and 13 were not on `main`, and neither was another session's correction
  of the start's read of the saved adoption. So the command's calls are as S7 left them, there was nothing to tell
  the coordinator of them, and the lines that this log cites in `Main.scala`, `PostgresLifecycle.scala` and
  `EmbeddingChangeCount.scala` stand.
- **The texts**, in `chronicle/docs/operations.md`, section "A change of the embedding model (migration 040)":
  - precondition 1 no longer says "not built": it names the command, says with which executable and beside what
    it runs, that only a `complete` output is a count and that `faulty` above 0 is resolved before a change, and
    points to the new part;
  - a new part **"The count before a change (precondition 1)"**, between the list of the preconditions and "The
    order of a change": what the command reads and leaves; the executable and the database (migration 033, and no
    start of this release); beside a serving process and not beside a start; the two orders and when the count is
    taken again; the arguments; the lines, with a run's output and a table for the first line, for `unselected`
    and for the numbers of an owner's line; what is counted apart (four numbers, and what the sum does not hold);
    what `complete` means, `incomplete`, and the line of a failed command; a stop (D9); the profile ids of model
    identity v1, the script, its statement for the members and what the operator compares; how long a count
    takes (CC.R20, from S9);
  - step 2 of "The order of a change" (the count, and before the first start where that start would retarget);
  - one sentence of "The two job errors of a change" ("Which sessions": the numbers that count the class).
- **Every printed line in the texts is copied from a run of the native executable** (the one of S9), on the
  trial's database of 22 sessions on this unit's `/tmp` cluster; the script `texts/texts.py` of the evidence
  directory read the lines from the runs' files and wrote them into the text. The runs are in that directory's
  `texts/`:

  | Files (`texts/`) | The run | What it gave |
  |---|---|---|
  | `unknown.*`, `pending.*` | the generated rows, with their own configuration and with one of another embedding space (`config-second.json`) | `counted=new-space … identity=kept` and `counted=pending … identity=adopted`; 17 verified, 4 nothingExpected, 1 carriedFailed; `complete`, status 0 |
  | `plant.sql`, `planted.*`, `candidates.*` | four states planted by SQL (an own decision with another input hash; one more without its content key; a decision deleted; an output hash that is not the value's), then with two candidates | `unmatched=3 unmatchedAbsent=1 unmatchedOwn=2 unmatchedOwnKeyed=1`, `faulty=1`, `faulty code=internal sessions=1`; `candidates=2` and both candidates' lines with 0. **The text's example is `candidates.stdout`** |
  | `invalid.*`, `twice.*` | a candidate that is no id; one given twice | the line of a failed command with `code=invalid`, status 1 |
  | `empty.*` | a database without a schema | `code=migration-required` with the message, status 1 |
  | `incomplete.*` | a lock held on `ch_index_checkpoints` for the run, the lock timeout 500 ms | `notWalked=17 notWalkedLock=17`, `incomplete: 5 of 22 sessions walked in 9 s`, status 1 |
  | `unit-statement.*` | the same lock, the statement timeout 300 ms | `notWalkedTimeout=21`, `incomplete: 1 of 22`, status 1 |
  | `list-lock.*`, `list-statement.*` | a lock held on `ch_owner_targets`, so that the list's unit waits | the line of a failed command with `code=jdbc-55P03` and with `code=jdbc-57014`, `message="database-unavailable"`, status 1 |
  | `atdestination.*` | after a change by the generator's check `jobs`, one owner's target put back by SQL | `counted=pending … owners=1`, `atDestinationOwners=1 atDestinationPublished=21`, and the line `not classified` |
  | `stop-term-list.out`, `stop-int-list.out`, `stop-term-unit.out` (`stop.py`) | SIGTERM and SIGINT while the list's unit waited for a lock; SIGTERM while a session's unit waited | the process ended when the wait ended (6.7 s, 7.0 s, 6.7 s after the signal) with status 143, 130, 143; nothing printed after the signal (in the third, the two first lines had been printed before it) |
  | `script.*`, `registry.sql`, `registry.out` | the script for the members of the trial's registry rows and two invented addresses | its `v2-profile` and `v2-space` are the ids that the statement returned |
  | `gone.*` | a database that does not answer | `chronicle failure stage=database-wait code=jdbc-08001 …`: the command's wait, as every command's (not in the text) |
- **D9 as built and as the text has it:** "A stop (SIGINT, SIGTERM) takes effect when the transaction in hand has
  ended: the session in hand is classed, or the list read, and the process ends with status 130 or 143 and prints
  nothing more, no line of an owner, no total and no last line."
- **CC.R20's sentence in the text:** the native command took 26 minutes for 13,067 sessions and 106,709 windows
  (508 sessions a minute), with at most 93 MiB; the JVM 13 minutes; the longest unit 8.9 s on the JVM and about 17
  s natively by the ratio, inferred.
- **The test tree** (not the texts): `SentStatements.unordered` and its use in the one case of
  `PublishedDecisionPostgresTest` that this unit added at S0 ("CC.N13, beyond its letter"); below.

### A pin that failed once on an unchanged tree, and its correction

- **What failed.** In the first run of the count's and U7's suites on the merged tree
  (`20261206T161357Z-s10-count-u7.log`: 14 suites, 1 case failed), the case "CC.N13, beyond its letter" of
  `PublishedDecisionPostgresTest`: "statement 23 of 37 differs from the pinned list". The texts were equal; one
  bound parameter differed: `text:{<content hash of the input under the destination's profile>,<content hash of
  the input under the earlier profile>}`, where the pinned list has the two in the other order. Run again alone,
  the suite passed (`20261206T161917Z-s10-pin-again.log`), as it had in every run since S0.
- **Why.** `PublishedDecisions.byContent` (U7's code, unchanged by this unit) reads the registered profiles of the
  claim's annotation identity by a statement without an ORDER BY (`PublishedDecisions.scala:243-244`) and binds a
  content hash for each in the order of the rows (`:252`). That order is the heap's. The fixtures reset the
  registry by DELETE (`PostgresAdapter.scala:126`), so where a row lands depends on what earlier cases left in the
  page and on when an autovacuum cleaned it. The order is no property of the code, and the statement's answer
  does not depend on it (`= ANY(…)`); the pin held it by accident.
- **The correction** (`4b5fc1923`): `SentStatements.unordered` puts the elements of an array literal of roles
  into the order of their texts, and that one case compares both the sent and the pinned list so. The pinned file
  `window-decision-unpublished.json` is unchanged, byte for byte. Seen to hold both ways, each by a change of the
  pinned file made by hand and reverted byte for byte (its SHA-256 before and after): with the two elements in
  the other order the case passes (`20261206T162105Z-s10-pin-other-order.log`), and with a wrong element in the
  first one's place it fails at statement 23 (`20261206T162138Z-s10-pin-wrong-element.log`).
- **What it does not touch.** CC.N13's own pin (`job-attempt.json`, 230 executions) binds no array, and CC.N12's
  two texts have no parameter in them. No assertion of a case that existed before this unit changed (CC.R15): the
  case is this unit's own.

### What differs from the plan, and from the specification's letter

- **CC.R19, "under the first precondition".** The command's whole account is a part of its own right after the
  list of the preconditions, and precondition 1 states the rule and points to it, as the section's other
  preconditions point to theirs.
- **"`faulty` above 0 is resolved before a change", and the count names no session** (CC.R13). The text says both.
  How an operator finds the session of a `faulty` or of a `notWalked` number, the specification does not say, and
  the text does not invent it: **open for the coordinator.**
- **"A session not walked on every run is reported to the owner"** (CC.R4's table): in the operations text "owner"
  is an archive's owner, so the text says "is reported before a change is decided".
- **`noJobPublished`**: the text has CC.R12's exception ("unless a job of its head was under way before the
  start, which the count does not read").
- **The annotation address's hash**: the text says where a database may still hold it (a registered profile of a
  retired policy with a descriptor of the v1 form, **[M 48]**), as a general sentence; this unit read no such row.
- **A candidate that verifies a decision was run on the JVM only** (the suite's cases CC.N9 and CC.N16): the
  native runs had candidates that match nothing.
- **The native executable was not built a second time.** After the merge and the texts the artifact's store path
  evaluates to the one of S9 (`nix eval --raw .#chronicle.nativeArtifact.outPath` at `4b5fc1923`:
  `/nix/store/1b3aq4i8kp74ggf4f5vabyvwc77wiv44-chronicle-native-development-artifact-0.1.0`): the merge and what
  followed changed no file that the artifact is built from. By ruling D7 the executable of S9 serves the end's
  run. **It is not an executable of a tree with landings 12 and 13**, which were not on `main`.
- **The end's native run** (the brief's "Runs"): a fresh trial database of 22 sessions (`…-end-generate.log`), the
  command by the native executable and by the JVM (`sbt 'run count-embedding-change …'` at `4b5fc1923`, a clean
  tree), once with the rows' own configuration and once with one of another embedding space:

  | Destination | Native (`end/native-*.stdout`, status 0) | JVM (`end/jvm-*.stdout`; `…-end-jvm-*.log`, status 0) |
  |---|---|---|
  | unknown | `counted=new-space … identity=kept … owners=3 sessions=22`; 17 verified, 4 nothingExpected, 1 carriedFailed; `embedding change count complete: 22 of 22 sessions walked in 2 s` | the same 8 lines (`end/diff-unknown.txt` is empty, the seconds apart) |
  | pending | `counted=pending profile=3d4a08eb… identity=adopted … owners=3 sessions=22`; the same classes; `complete: 22 of 22 sessions walked in 2 s` | the same 8 lines (`end/diff-pending.txt` is empty) |

### What failed first

- The pin, above. `jvm-count.sh` refused its first start at a load of 67.38 and was started again below 55.

### Runs

| Log (evidence directory) | What | Result |
|---|---|---|
| `20261206T161357Z-s10-count-u7.log` | count, ids and U7's twelve suites on the merged tree | 14 suites, 186 cases, **1 failed** (the pin, above) |
| `20261206T161917Z-s10-pin-again.log` | `PublishedDecisionPostgresTest`, the tree unchanged | 18 cases, none failed |
| `20261206T162105Z-s10-pin-other-order.log`, `20261206T162138Z-s10-pin-wrong-element.log` | the corrected case with the pinned array in the other order, and with a wrong element | 18 cases, none failed; 1 failed, as it must |
| `20261206T162224Z-s10-count-u7.log` | count, ids and U7's twelve suites at `4b5fc1923` | 14 suites, 186 cases, none failed |
| `20261206T162445Z-s10-fast.log` | `chronicle/scripts/test-fast.sh` at `4b5fc1923` | 86 suites, 1,010 cases, none failed; status 0 |
| `20261206T162839Z-end-jvm-unknown.log`, `20261206T162851Z-end-jvm-pending.log` | the JVM's command for the end's comparison | status 0 each |
| `20261206T163221Z-mut-N15-unjudged.log` | a mutation of this unit's own for CC.N15, which 10.3 names none for: `Main` does not judge the candidates before it reads its configuration (`mutations-s10.py`; made and put back byte for byte) | `EmbeddingChangeCountTest`: 20 cases, 1 failed, CC.N15, as it must |
| `20261206T165027Z-lane-backend.log` (the runner's line), `20261206T165027Z-lane-backend.part.log` (the part's whole log) | **the whole lane, once, on the coordinator's word of 16:49 UTC: `chronicle/scripts/test.sh backend` at `42d8ac906`, the tree clean**, `main` merged at `b96d03b19` (no merge of landing 12, as the word says). Started 16:50:27 UTC at a 1-minute load of 50.98, after 90 s of waiting for the load to fall below 60; no other checkout's `test-postgres.sh` was running. Ended 16:58:38 UTC at 59.46 | **`backend PASS 486s`: 260 suites, 2,920 cases, none failed, none ignored; status 0** |

## Corrections after the review (2026-12-06, from `1df946952`)

The build was read once by a second model family (`review-1.md` in the evidence directory: revise, eight blocking
findings); the coordinator took all eight (`classification-review-1.md`, `campaign/unit-U7c-corrections.md`) and
amended the specification on the campaign's line (its section 16, E1 to E15), which this branch does not hold: it
arrives with the merge of `main` before the unit lands. A correction is K1 to K7 below, each with its case first,
seen to fail for its own reason on the code before it; the logs are in the evidence directory's `corrections/`.
Each run of suites below is on this unit's own cluster with the runner's marker.

### K1 (finding 1; E12): the measurement's tool opens only a database of its run's own (`901ff0fe3`)

- **The case**, in `PostgresAdapterInterlockTest` (the fixtures' interlock's suite, which needs no PostgreSQL): every
  mode of `EmbeddingChangeCountMeasurement` (`generate`, `walk`, `jobs`, `space`), given a database that the
  runner's marker does not name (a marker that names another database, and no runner at all), is refused by the
  interlock, an `IllegalStateException` of `PostgresAdapter.unowned`, and has written nothing into the directory it
  was given; the URL is of a port where nothing listens. A database that the marker names is admitted (the mode
  `space`, which asks for no connection, writes its file).
- **What it failed with first** (`20261206T173523Z-k1-red.log`, on the object with its modes behind a function
  `run(arguments, environment)` and no check): `intercept failed, exception 'chronicle.StorageFailure' is not a
  subtype of 'java.lang.IllegalStateException'`, with `connection-unavailable` raised from `Database.initialize` in
  `generate`: the mode had asked for a connection and would have started the server.
- **The change**: `EmbeddingChangeCountMeasurement.run` (`:310-321`) asks `PostgresAdapter.owned(environment)`, the
  fixtures' own rule, for the URL of every mode before anything else, and raises the fixtures' refusal; `main`
  gives it the process's environment and prints that refusal as its one line. The object's comment says how its
  cluster gets the marker (the file `.owned-test-only` in a root directory of the run's own, named in
  `PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT`). No line of `PostgresAdapter.scala` changed.
- **Run**: `20261206T173658Z-k1-green.log`, `PostgresAdapterInterlockTest`, 6 cases, none failed. By hand, on this
  unit's cluster: `walk` without the root named is refused with the fixtures' line and status 1
  (`20261206T173734Z-k1-unmarked.log`), and `generate` with it generates (`20261206T173742Z-k1-generate.log`).

### K3 (finding 3; E8): an owner's id in a line (`30c5c16f6`)

- **The case**, in `EmbeddingChangeCountTest`: owners whose ids hold a line feed, a space, a double quote, a
  backslash, U+007F, a character outside ASCII and one outside the Basic Multilingual Plane, and one of printable
  ASCII with punctuation; what standard output would hold is the lines and nothing else (no line is split, every
  character is printable ASCII), each id is read back from its line exactly (`ownerOf`), each odd id's line is the
  expected text, and the lines of `a`, `b` and `c` are as before.
- **What it failed with first** (`20261206T174003Z-k3-red.log`): "every line is one line": the owner `team`, line
  feed, `ops` wrote `embedding change count owner=team` and, as a second line, `ops indexing=on sessions=1 …`.
- **The change**: `Lines.ownerId` (`EmbeddingChangeCount.scala:461-468`), one function, used by the owner's line
  and by K6's two kinds: the id as it is where each character is printable ASCII other than the space, `"` and
  `\`; otherwise a JSON string, `\"` and `\\` for those two and `\u` with four lower-case hexadecimal digits for
  every character outside printable ASCII, a character outside the Basic Multilingual Plane as its two surrogates.
- **Runs**: `20261206T174057Z-k3-green.log` (the case), `20261206T174117Z-k3-count-pins.log`:
  `EmbeddingChangeCountTest` 21 cases, `EmbeddingSpaceStartPostgresTest` 28, `EmbeddingSpaceJobTest` 19,
  `PublishedDecisionPostgresTest` 18, none failed.

### K4 (finding 4; E6): no last line after a stop (`ed02b38cd`)

- **The case**, as the review gives it, in `EmbeddingChangeCountTest` ("CC.N4, a stop while the totals are
  written"): the print of the first total blocks, the count is cancelled, the block is released: the lines of that
  step are written (both totals), no line `complete` or `incomplete` is, and the count ends cancelled.
- **What it failed with first** (`20261206T174843Z-k4-red.log`): `a last line after the stop: embedding change
  count complete: 1 of 1 sessions walked in 0 s`. (In the case's first form the cancellation was asserted before
  the lines, and that failed too: `expected exception of type 'java.util.concurrent.CancellationException' but body
  evaluated successfully`: the stopped count had ended as a completed one.)
- **How the boundary is made.** `EmbeddingChangeCount.step` (`:231`) is `IO.blocking(work) <* IO.cede`, and `run`
  (`:241-261`) is made of steps: the list's unit, the lines that follow the list, each session's unit, each
  owner's line, the totals with the lines that follow them (`Lines.tail`), and the last line (`Lines.last`), which
  was the end of `tail` before.
- **Why a stop is observed at it** (cats-effect 3.7.1; read in `cats-effect_2.13-3.7.1-sources.jar` from Maven
  Central, SHA-256 `204134e018e6e9745246e4f25fd4f23cd4ffde430ddda4a868a162b72f14f5d1`):
  - `IO.blocking` cannot be interrupted: "Note that the created effect will be uncancelable; if you need
    cancelation, then you should use [[IO.interruptible]] or [[IO.interruptibleMany]]" (`IO.scala:2110-2111`). So a
    stop waits for the section in hand.
  - The fiber's loop ends a canceled, unmasked fiber before its next node: `if (shouldFinalize()) { val fin =
    prepareFiberForCancelation(null); runLoop(fin, …) }` at the head of each iteration (`IOFiber.scala:242-244`;
    `shouldFinalize` is `canceled && isUnmasked()`, `:1172-1173`).
  - `canceled` is a plain field (`:102`) that another thread sets (`:143`). The loop is promised to see it only
    after a read barrier, which the runtime makes when a fiber resumes ("insert a read barrier after every async
    boundary", `IOFiber.run`, `:113-115`) and otherwise every `cancelationCheckThreshold` iterations ("Ensure that
    we see cancelation", `:226-229`). A blocking section can run on the worker thread itself and go on in the
    same loop without a barrier (`:1013-1033`).
  - `IO.cede` is an async boundary: it sets `resumeTag = CedeR` and schedules the fiber again (`:885-888`), which
    resumes through `run` and its barrier. So after a step a stop that arrived during it is seen, and the loop's
    test ends the fiber before the next step.
  - **Tried without the boundary** (`20261206T174929Z-k4-experiment-plain-split.log`: two blocking sections in a
    row): no last line was written in that run either. That is the visibility one gets in practice after a
    blocking call, not the runtime's promise; the boundary is kept. On the code before, the answer was mapped
    after the one section inside `succeeded`, with no node between, so the loop's test never came.
- **A stop while the last line itself is written** writes that line and ends the count cancelled: the step in
  hand ends.
- **Runs**: `20261206T175113Z-k4-green.log` (the case), `20261206T175129Z-k4-count-pins.log`: 22, 28, 19 and 18
  cases, none failed; the two cases of a stop five times over (`…-k4-repeat-1.log` to `-5.log`), none failed.

### K5 (finding 5; E14): the script's diagnostics (`7fbc36905`)

- **The case**, in `EmbeddingProfileIdsTest`: the review's input (the annotation endpoint's option misspelt, with an
  address that holds a credential and a `=` of its own), in both forms of an option; a colon where the `=`
  belongs; a bare address; an option without a value; an option given twice; two members missing. For each the
  status is 2, standard output is empty, standard error is the one expected line, and no part of the address is in
  either output. The same members with the option spelt right print the four ids, in both forms.
- **What it failed with first** (`20261206T175558Z-k5-red.log`): `the address is in an output`, argparse's
  `embedding-profile-ids.py: error: unrecognized arguments:
  --annotation-endpoin=https://user:secret@annotation.invalid/v1/chat/completions?key=value` after its usage.
- **The change**: the script reads its arguments itself (`options`, `chronicle/scripts/embedding-profile-ids.py:95-121`;
  argparse is gone). A refusal names an option or an argument's place: `--NAME: no option of this script`,
  `--NAME: no value`, `--NAME: given twice`, `missing: --A, --B`, `argument N: no option (--NAME=VALUE)`.
- **Differs from the correction's letter, on the safe side.** "For an unknown option, the text before its first
  `=`" would write an address where the `=` was mistyped (`--annotation-endpoint:https://…?key=value`): of an
  option that the script does not have, it writes the lower-case letters and hyphens that the name begins with,
  and says `is written so` where that is not the whole name.
- **Changed behaviour for input that argparse took**: an option given twice is refused (the last one won); `--help`
  and `-h` alone print one usage line. The four ids for the operations text's example are the same.
- **Run**: `20261206T175704Z-k5-green.log`, `EmbeddingProfileIdsTest`, 4 cases, none failed.

### K6 (the build's open point; the review's point D; E7): the faulty and the notWalked sessions are named (`2c7708678`)

- **The cases**, in `EmbeddingChangeCountTest`: a new one (two owners, one of them `two words`, each with a session
  whose decision does not hash to its output hash, one beyond the budget, one whose unit waits out a lock and one
  that is walked): after the lines of the codes, the four `faulty` sessions' lines in the order of the owners and
  then of the sessions' ids, then the two `notWalked` ones, then the last line; the owner's id in K3's form.
  CC.N10's case gains its three `faulty` lines and that no line holds a part of a failure's detail; CC.N4's case
  of a session's unit gains its two `notWalked` lines.
- **What they failed with first** (`20261206T175937Z-k6-red.log`, 3 of 23 failed): the expected lines were
  missing, for example `embedding change count faulty session=15a568b0-… owner=a code=internal` and `embedding
  change count notWalked session=287e98ae-… owner=a reason=lock`.
- **The change**: `Lines.tail` (`EmbeddingChangeCount.scala:480-493`) adds, after the lines `faulty code=`, a line
  for each `faulty` session and then one for each `notWalked` session, in the list's order, which is the owners'
  ids' and then the sessions' ids' as PostgreSQL orders them. A line holds the outcome's code, which is all that a
  `Faulty` keeps of its failure.
- **Run**: `20261206T180149Z-k6-count-pins.log`: 23, 28, 19 and 18 cases, none failed.

### K7 (finding 8; E15): CC.N10's third state has no case

No stored row that decodes reaches a refusal of `ProblemPassages.accept` in the count's walk; the coordinator
narrowed CC.N10 (E15) and nothing was added. The mapping in `EmbeddingChangeCount.applied` stays as the worker has
it (`Models.scala:647`). The checks read (`ProblemPassages.scala`, lines at `1df946952`), each with why it is not
reached:

1. `accept` `:195`, "out-of-order passage window" (`!state.finished && state.nextSource==window.start`): of the
   walk's own state and window, not of a decision. The window is cut at `state.nextSource` (`Source.next`, `:122`,
   `:156`), and `finished` is set by `finish` alone (`:284`).
2. `:196`, `validate(window, state.open.nonEmpty, decision)`: the same function with the same three values that
   `decode` ran just before (`:390-392`; the count passes `state.carry.nonEmpty`, and `carry` is
   `open.map(_.carry)`, `:179`). What decoded passes it: the coverage, the coordinates, the metadata's bounds and
   its Unicode (`:293-318`, `:476-490`).
3. `applied` `:201-235`:
   - `window.slices(part)` `:78-86` and `ranges.head` `:213`, `:219`: for a part that `coverage` passed (canonical
     points, `end` after `start`, `:300-307`) every fragment index is inside the window and every slice holds at
     least one scalar, so no index fails and `source` is not empty.
   - `:217`, "passage ordinal exhausted" (`nextPassage<Int.MaxValue`): the walk starts at `State.start`
     (`EmbeddingChangeCount.walk`; it reads no stored cut) and the ordinal grows by one for each new passage, so it
     needs 2,147,483,647 Problem parts in the windows before: more than 2 GiB of source text in one head and as
     many stored parts. **Reachable in principle, by no fixture.**
   - `boundedTail` `:533`, "source context cannot fit policy bound" (`tail.size>1` while the tail's JSON is above
     16,384 bytes): it needs one excerpt above that. An excerpt is a slice of one fragment of at most 2,048 bytes
     (`:136`), with a message id of at most 256 units and a role of at most 64 (`:103`): at most 12,288 + 1,536 +
     384 and about 70 bytes of JSON.
   - `Passage`, `SpanUpdate`, `RetrievalPiece`, `Chunk`, `Span` (`chronicle/generated/scala/chronicle/api/`):
     constructors without a check.
4. At the next window `input` calls `carryJson` `:462-465`: `metadata` of a summary and tags that `validate` passed
   at their own windows, and the bounds that `boundedTail` just made.

### K2 (findings 2, 6, 7; the review's recorded points; E5, E9, E10, E11, E13): the texts

**The executable of the texts' runs** is of `116ce8a46`:
`/nix/store/7k9mz8m23gxc2sdywyprwiprf2ql613n-chronicle-native-development-artifact-0.1.0`, built once on the
coordinator's word (`corrections/native-build.log`: 18:20:35 to 18:23:18 UTC, 163 s, status 0; started after the
ten minutes' wait with two lanes of other checkouts still running). **The commits after `116ce8a46` change no
main code and no script**: `git diff --stat 116ce8a46 HEAD -- chronicle/server/src/main chronicle/scripts` is
empty. So every line that the texts quote is of the executable that printed it and of the code at the head.

What changed in `chronicle/docs/operations.md`, "The count before a change (precondition 1)", and where it was
read or run:

- **What a complete count says** (E9): a class is what a start makes of the session's rows and what the first
  attempt of its job takes for the windows that the count read; it is not what the job does about the indexing
  budget outside them, with the four places in an operator's words, and a sentence before the table of the classes
  and in its rows `verified`, `nothingExpected` and `unmatched`. Read at `Models.scala:590-602` (the job's first
  pass over every window that it will index), `:605-606` (its place before the windows), `Database.scala:764-775`
  (which job continues a publication), `RevisionContent.scala:159-160` (the budget of a message).
- **`noJob`** (E13): no job is made or rewritten for it under the destination's profile; an unfinished job of
  another profile is ended and a failed one at its head gets another run all the same. Read at
  `EmbeddingSpaceChange.scala:148-151` (`ended`), `:156-159` (`closed`); `heads` leaves out a session that is
  published under the destination's profile at its head (`:91`, `:105`).
- **Standard error** (E11): the failure's line is the last line of standard error, not always the only one; the
  four lines of a list that waited out a lock are quoted as printed. Seen in the runs: three lines of the logging
  library once the executable has reached the database, in a complete count too; none before that (a refused
  candidate, a configuration that cannot be read); a line of the wait where the database does not answer.
- **Beside a start** (E10): the two can end each other, and what each then does. The start's side is read from its
  migrations (`chronicle/migrations/008_problem_passages.sql:1`, `009_transient_security_epoch.sql:22`); the
  count's end was run (below). **No start was run beside a count.**
- **The new lines** (K6) and **an owner's id** (K3): both quoted from a run; the complete example is the corrected
  executable's too, and has its `faulty session=` line.
- **A stop** (E6): the step in hand; the last line a step of its own; three runs of the native executable.
- **The script** (E14): its refusals, that a line never holds a value, and one refusal as printed.
- **How long a count takes** (E5): what was measured; "the longest session of the native command was not
  measured" in the place of the figure by the two runs' ratio.

`chronicle/README.md:881`: the count is no longer "not built"; one sentence says what the command is.

**The runs** (`corrections/texts/`; each a single command of the native executable on a database of this unit's
cluster that `EmbeddingChangeCountMeasurement generate` filled, under the marker):

| Files | The run | What it printed |
|---|---|---|
| `unknown.*`, `pending.*`, `jvm-unknown.stdout`, `jvm-pending.stdout`, `diff-*.txt` | 22 generated sessions, the rows' own configuration and one of another space; the same by the JVM's command at `116ce8a46` | `counted=new-space … identity=kept` and `counted=pending … identity=adopted`, 8 lines each, `complete`; the native lines are the JVM's but for the seconds (both `diff` files empty) |
| `plant.sql`, `candidates.*` | four states planted, two candidates: **the text's complete example** | 12 lines; `faulty code=internal sessions=1`, then `embedding change count faulty session=8452f025-f7de-39ba-8712-a80cbb16f20f owner=a code=internal`, then `complete: 22 of 22` |
| `small/plant.sql`, `small/budget.*` | five sessions; a second owner whose id is `team`, a line feed, `ops`; one of its sessions with a message of 20,095 bytes under a budget of 100,000 | its line begins `embedding change count owner="team\u000aops" indexing=on sessions=2`; `faulty session=… owner="team\u000aops" code=index-budget-exceeded`; `complete` |
| `small/named.*` | the same, with a lock held on `ch_index_checkpoints` and a lock timeout of 500 ms: **the text's second example** | the faulty line, then `notWalked session=24b56d3a-… owner=a reason=lock`, `notWalked session=67e90f8b-… owner=a reason=lock`, `notWalked session=89214814-… owner="team\u000aops" reason=lock`, `incomplete: 2 of 5 sessions walked in 1 s`; status 1 |
| `small/unit-statement.*` | the same lock, a statement timeout of 300 ms | the same three sessions with `reason=timeout` |
| `small/list-lock.*`, `small/list-statement.*` | a lock held on `ch_owner_targets`, so that the list's unit waits | standard error: the three `SLF4J:` lines, then `chronicle failure stage=count-embedding-change code=jdbc-55P03 error=JdbcFailure message="database-unavailable"`; the same with `code=jdbc-57014`; status 1, nothing on standard output |
| `deadlock/run.sh`, `deadlock/count.*`, `deadlock/b.out`, `deadlock/server-log.txt` | a deadlock that PostgreSQL ends on the count's side: one psql session holds `ch_users` and then asks for `ch_owner_targets`, which the list's unit has read; a second holds `ch_sources` for seven seconds, so that the unit comes to `ch_users` after the first session began to wait for it | the server's log: `ERROR: deadlock detected`, the count's process the one that waits for `AccessShareLock`; standard error: the three `SLF4J:` lines, then `chronicle failure stage=count-embedding-change code=jdbc-40P01 error=JdbcFailure message="database-unavailable"`; status 1 after 6.6 s, nothing on standard output; the psql session got its lock |
| `invalid.*`, `missing-config.*`, `small/empty.*`, `small/gone.*` | a candidate that is no id; a configuration file that is not there; a database without a schema; a database that does not answer | the failure's line alone (`code=invalid`; `stage=config code=internal error=NoSuchFileException`); the three `SLF4J:` lines and `code=migration-required` with its message; `chronicle database-wait code=jdbc-08001` and then `chronicle failure stage=database-wait code=jdbc-08001 …` |
| `stop-term-list.out`, `stop-int-list.out`, `stop-term-unit.out` (`stop.py`) | SIGTERM and SIGINT while the list's unit waited for a lock; SIGTERM while a session's unit waited | ended when the wait ended (6.9 s, 6.6 s, 6.5 s after the signal), status 143, 130, 143; nothing printed after the signal |
| `stop-term-totals.out`, `stop-int-totals.out` (`stop-pipe.py`) | standard output a pipe of 4,096 bytes that nobody read, eight owners: the command blocked in the write of its second total (3,919 bytes in the pipe); the signal; 1.5 s later the pipe was read | still blocked 1.5 s after the signal; then 14 lines in all: the second total, `faulty code=…`, `faulty session=…`, and **no last line** (an unstopped run has a fifteenth, `complete`); status 143 and 130 |
| `dest/atdestination.*` | after a change by the generator's check `jobs`, one owner's target put back by SQL | `atDestinationOwners=1 atDestinationPublished=21` and the line `not classified`, as the text has it |
| `script.*`, `script-refusal.*` | the script for the text's example, and with `--annotation-endpoin` for its last option | the four ids of the text; `embedding-profile-ids: refused: --annotation-endpoin: no option of this script`, status 2 |

The examples were put into the text by scripts that read them from these files and fail where a file is not
what the text says of it (`corrections/texts/texts-k2.py`, `-k2b.py`, `-k2c.py`).

### Every existing assertion changed by K1 to K6

None outside this unit's own suites, and none of a case that existed before the unit. In this unit's suites:

| Case | The assertion | The amendment |
|---|---|---|
| CC.N10 (`EmbeddingChangeCountTest`) | the lines after the list's two, but the last, are the owners' lines, the totals and the two lines `faulty code=` | they are those and then the three lines `faulty session=… owner=a code=…` (E7) |
| `EmbeddingProfileIdsTest`, the helper `run` | (no assertion) the arguments were built in `run` | `run` builds them and calls `ran`, which takes them as they are |

Added to existing cases, nothing taken away: CC.N4's case of a session's unit (the two `notWalked` lines), CC.N10
(no part of a failure's detail in a line).

### The fast list after K1 to K6

`20261206T180437Z-k1-k6-fast.log` at `2c7708678`: 86 suites, 1,012 cases, none failed.

## The close after the last check (2026-12-06, from `c6b85fa42`)

The reviewer's last check of `c6b85fa42` (`evidence/U7c-build/review-check-1.md`: revise, 4 blocking) closed K1,
K3, K4's code, K6, K7 with E15 and E11, and left four points. The coordinator's close
(`campaign/unit-U7c-close.md`, with `evidence/U7c-build/classification-review-check-1.md`) names them Z1 and Z2
(a) to (c); the specification's E6, E9, E13 and E14 changed with it on the campaign's line. No reviewer follows:
the coordinator reads the close against the code.

### Z1 (K5; E14): an argument that is no option of the script is named by its place alone (`05030e0af`)

**The fault.** Of an option that the script does not have, K5 wrote the lower-case letters and hyphens that its
name begins with. Where an address stands in an option's place that is the first label of the address:
`--corp-host.example:8000/v1` was refused with `--corp-host: no option of this script is written so
(--NAME=VALUE)`.

**The case first** (`EmbeddingProfileIdsTest`, "an argument that is no option of the script is refused by its
place alone, with none of its own characters …"). Three arguments hold the token `corp-host`, which is no word of
the script (asserted): `--corp-host.example:8000/v1` as the first argument, `--corp-host` as the sixth, and
`--embedding-endpiont=http://corp-host.example:8000/v1` as the last (the control: the script refused it without
the token before the change too). For each: the token is on neither stream; then the status is 2, nothing is on
standard output, and standard error is `embedding-profile-ids: refused: argument <place>: no option of this
script` and nothing else. **Red on the script as it was** (`corrections/20261206T190052Z-z1-red.log`), at the
first assertion: the arguments whose token was written, with what was written, were the first two
(`embedding-profile-ids: refused: --corp-host: no option of this script is written so (--NAME=VALUE)` and
`embedding-profile-ids: refused: --corp-host: no option of this script`), and the control was not among them. By
hand: `corrections/z1/before.txt`.

**The change** (`chronicle/scripts/embedding-profile-ids.py`, `options`). An argument that does not begin with
`--`, and one whose name before its first `=` is no option of the script, are refused alike: `argument <n>: no
option of this script`, `<n>` the argument's place among the arguments, from 1. Nothing of the argument is read
into the line. A refusal of an option that the script has keeps its name, which is the script's own
(`--<name>: no value`, `--<name>: given twice`, `missing: --<name>, …`, the validators' labels). **The usage's
line does not follow a refusal.** A refusal stays one line on standard error, as the script's header and the
operations text say of it; the place finds the argument in the operator's own command; and `--help` alone prints
the options, which the header and the operations text now say. Green:
`corrections/20261206T190349Z-z1-green.log` (5 cases, none failed). By hand: `corrections/z1/after.txt`, and
`corrections/z1/after-others.txt` (the other refusals, `--help`, and the four ids of the text's example, which
are unchanged).

**Existing assertions changed**, all in K5's case of this unit ("the script never writes an option's value …",
whose title now reads "an argument that is no option of the script is refused with its place alone"):

| The arguments' last | Was refused with | Is refused with |
|---|---|---|
| `--annotation-endpoin=<address>` | `--annotation-endpoin: no option of this script` | `argument 13: no option of this script` |
| `--annotation-endpoin`, then the address | `--annotation-endpoin: no option of this script` | `argument 13: no option of this script` |
| `--annotation-endpoint:<address>` | `--annotation-endpoint: no option of this script is written so (--NAME=VALUE)` | `argument 13: no option of this script` |
| the address alone | `argument 13: no option (--NAME=VALUE)` | `argument 13: no option of this script` |

**The texts.** The operations text quoted the refusal of `--annotation-endpoin`. The line is now copied from a
run of the changed script (`corrections/texts/script-refusal-z1.*`, written into the text by
`corrections/texts/texts-z1.py`), and the sentence before it says by what an argument that is no option is named.

**The native executable** of the texts' runs is untouched by this. It is of `116ce8a46`, and
`git diff --stat 116ce8a46 HEAD -- chronicle/server/src/main` is empty. Of `chronicle/scripts` the commits after
`116ce8a46` change this script alone, which is no part of the executable; K2's sentence above ("no main code and
no script") was of K2's commit.

### Z2: three sentences of the operations text, each read from the code

**(a) The indexing budget** ("Only an output whose last line reads `complete` is a count", its first sub-point).
K2 had there "Such a job fails with or without a change", which is false. The sub-point reads now:

> **It is not what the job does about the indexing budget outside those windows.** A job reads once, before it
> takes or asks for a decision, every window that it will index, and fails `index-budget-exceeded` there for a
> message over the budget (`maxIndexingBudgetBytes`). A job that continues its session's publication reads the
> windows from that publication's cut on ("Incremental publication" above); the job of a change continues no
> publication of another embedding space, and so reads every window of its head. The count reads the windows
> of published content alone, and stops where the session's class is decided. So a session with a message over
> the budget outside what the count read is counted `nothingExpected`, `verified` or `unmatched`, and its job
> fails `index-budget-exceeded` before any window. Where the session was never published under its owner's
> annotation identity, and where the message is in content beyond its publication, a job of the session reads
> that message without a change too: the job fails whether or not a change is performed. Where the message is
> in content that is published already, behind the window at which the count stopped (an `unmatched`
> session), it is over the budget only because the budget was lowered since it was indexed, and **the change
> is what makes the job fail**: without a change that message is not read again, unless the session has an
> unfinished job that reads its window too (one that continues the publication reads from the cut on, and one
> that cannot continue it reads every window). **A budget that was lowered since sessions were indexed is
> therefore looked at before a change**: the count finds a published message over it where its walk reaches
> the message, and the session is then `faulty` under `index-budget-exceeded`; it does not find one behind an
> unmatched window.

Read from:

- `Models.scala:605-606` (`passages`): the job asks which publication it may continue, then makes its pass over
  the windows that it will index, before any window's decision. `:592-602` (`count`): the pass begins at the
  parent's cut where the job has a parent (`:594`), and at the source's start otherwise.
- `Database.scala:764-775` (`publicationParent`): a parent is the source's published generation of the claim's own
  profile (`p.profile=?`, `:767`) whose revision the claim's continues (`:768`), for a run that is no confirmed
  rebuild's (`:769`), with incremental publication on (`:764`) and under the configured horizon (`:774`). A job
  of a change has the destination's profile, and the publication of a session of another space has another: no
  parent, every window.
- `RevisionContent.scala:152-162` (`sized`): each message's stored size against the fetch's budget, as the
  reader comes to it (`:159`).
- `EmbeddingChangeCount.scala:142-165` (`walk`): the windows of the head from its start while they are of
  published content (`:152`; `IndexCheckpoints.scala:85`, `covers`), to the first that is not (`:153`) or to the
  first that takes no decision (`:156`).

**Each case of the paragraph against those places** (the close asks for this):

- *Never published under its owner's annotation identity*: fits. `PublishedDecisions.published` (`:134-141`) finds
  no generation of that identity which the head's revision continues, so the head is not published under it
  (`head_published`, `EmbeddingSpaceChange.scala:99-105`), and a head whose row is `Queued` then has an unfinished
  job under the earlier target (`rowState`, `rowHeads`, `:114-116`: a `Complete` one gets no job, a `Failed` one
  is carried). That job has no parent either and reads every window, as the job of the change does.
- *Content beyond the publication*: fits. The head is then not the published revision, so its job under the
  earlier target is unfinished as above; it reads from its parent's cut on or every window, and the content
  beyond the publication is in both.
- *Published content behind the window where the walk stops*: fits with two things that the close's words do not
  have, both now in the text.
  1. "Without it the message is never read again" holds where the session has no unfinished job, and where its
     unfinished job continues the publication from a cut after the message. A job that continues the publication
     reads the published windows from the cut on again, and one that cannot continue it reads every window
     without a change too (`incrementalPublication` off, another horizon, a generation without a lineage or a
     cut or retired, a pending explicit rebuild: `Database.scala:764-774`). The text: "unless the session has an
     unfinished job that reads its window too".
  2. "The count does not find those sessions" is exact for `unmatched` sessions alone. The walk leaves published
     content unread only behind a window that takes no decision. Where every published window takes its
     decision the walk has read every published message, and the first window beyond them, and a message over
     the budget there makes the session `faulty` under `index-budget-exceeded` (CC.N10's budget case). The text:
     "the count finds a published message over it where its walk reaches the message".

**(b) `noJob`** (the table's row, its third column). K2 had "What the start does to its jobs under other profiles
it does all the same". The cell reads now:

> no job is made or rewritten for it under the destination's profile. Where it is still a live session of an owner that the start retargets (the last three cases), the start does to its jobs under other profiles what it does to those of every such session ("The jobs of their sessions" below): an unfinished one ends `embedding-space-superseded`, and a failed one at its head gets another run. Of a session that was purged, or whose owner is no longer selected, the start changes no job

Read from `EmbeddingSpaceChange.scala:148-151` (`ended`) and `:156-159` (`closed`): both write the jobs of
`ch_sources s JOIN x_moved m ON m.owner=s.owner` with `NOT s.tombstone`, a live source of an owner in the
selection. And from the count's row (`EmbeddingChangeCount.scala:380-388`, `:201`): its `x_moved` is the selection
joined to the source's owner, and `heads` takes live sources (`EmbeddingSpaceChange.scala:103`), so the row has
no state, and the session is `noJob`, for a purged source and for one whose owner the selection no longer holds
(the first two cases of the row's second column), and for a live source of a selected owner in the three others.

**(c) A stop.** K2 had "A command that is stopped, or that fails, prints no last line". It reads now, in the
sub-point and in the part "A stop":

> A command that fails prints no last line, and neither does one that is stopped before the writing of its last line has begun ("A stop" below).

> A stop that arrives while the last line itself is being written does not take that line back: the line is written, what it says holds, and the status is still the signal's.

> In runs of the native executable: … stopped while its last line was blocked on such a pipe, it wrote that line once the pipe was read, and ended with status 143 (SIGTERM) and 130 (SIGINT).

Read from `EmbeddingChangeCount.scala:231` (`step`: a blocking section, which a stop does not interrupt, and the
boundary after it) and `:258` (`run`: the totals with the lines that follow them are one step and the last line
another). **Run natively**, with the executable of `116ce8a46`: `corrections/texts/stop-term-last.out` and
`stop-int-last.out`, by `corrections/texts/stop-pipe-last.py`. Standard output was a pipe of two pages that held
3,200 bytes of the script's own, and the command had five candidates, so that the 19 lines before the last
filled the second page to 4,074 bytes and the last line of 63 bytes did not fit. The command was blocked in the
write of its last line when the signal was sent, and still 1.5 s later; once the pipe was read it had written 20
lines, the last `embedding change count complete: 5 of 5 sessions walked in 0 s`, and ended with status 143
(SIGTERM) and 130 (SIGINT). `corrections/texts/small/five.*` is the same command unstopped.

Z2's texts were written by `corrections/texts/texts-z2.py` and `texts-z2b.py` (the second wraps lines and
changes no word).

### The two stop cases' pause of 500 ms: a known sensitivity

The reviewer's remark under its point 4, in the words of the coordinator's classification
(`evidence/U7c-build/classification-review-check-1.md`); the cases are not changed:

> Recorded, not blocking (the reviewer's remark under its point 4): the two stop cases give the runtime 500 ms
> between asking for the stop and letting the unit go on (`EmbeddingChangeCountTest.scala:748`, `:773`). What the
> pause is for: a stop that wrongly took effect during the unit would have completed by then (the assertion after
> it), and the request has registered before the unit ends. No acknowledgment of a registered request is offered by
> the runtime's public interface, so the pause is not replaced. Its failure mode is a false failure, never a false
> pass: on a host where a compute thread needs more than 500 ms to take one task, the unit is released before the
> request is seen and the case fails with a line printed after the stop. Kept as a known sensitivity of two cases
> of the backend lane (the landings build that lane first and alone).

### The runs at the close

All on `136aa9a14`, the clean tree, with the logs in `evidence/U7c-build/corrections/`:

| Log | What | Result |
|---|---|---|
| `20261206T190052Z-z1-red.log`, `20261206T190349Z-z1-green.log` | `EmbeddingProfileIdsTest`, Z1's case on the script as it was, and the changed script (the tree before `05030e0af`) | 1 of 5 failed (Z1's case, above); 5 cases, none failed |
| `z1/before.txt`, `z1/after.txt`, `z1/after-others.txt` | the script by hand | above |
| `20261206T191237Z-close-count-pins.log` | the count's suite and the three pins' suites | 23, 28, 19 and 18 cases, none failed: the pins pass unchanged |
| `20261206T191746Z-close-fast.log` | `chronicle/scripts/test-fast.sh` | 86 suites, 1,013 cases, none failed or ignored (one case more than after K1 to K6: Z1's) |
| `20261206T192336Z-lane-backend.log`, `.part.log`, `.part.status`, `lane-gate.log` | **`chronicle/scripts/test.sh backend`, once** | **`backend PASS 505s`: 260 suites, 2,926 cases, none failed or ignored** (six cases more than the lane on `42d8ac906`: K1's, K3's, K4's, K5's, K6's and Z1's) |
| `native-artifact-at-close.txt` | `nix eval --raw .#chronicle.nativeArtifact.outPath` | the store path of the artifact built at `116ce8a46`: the executable of the texts' runs is the head's |

**The lane's gate** (the close, and the coordinator's word of 19:10 UTC): no lane of this user
(`chronicle/scripts/test-postgres.sh`, `chronicle/scripts/test-clickhouse.sh`, `shared/scripts/test.sh`), none of
another unit's four Nix checks, the 1-minute load below 60, read every 30 s. Ready at 19:23:05 UTC: one lane of
this user was read (which, the reading did not keep), no Nix check, load 45.10. At 19:23:36 UTC: none, none, load
39.82, and the lane started. It ended at 19:32:02 UTC at load 45.88. No case failed, so none was run alone, and
no code changed for it.

This unit's cluster (`/tmp/u7c-pg.ur3meA`) was stopped and removed at 19:33 UTC, after the lane: no
`postgres -D` of this unit runs.

## Where the build stands (kept current at every commit)

- **The unit's work is done, at `136aa9a14` and this commit, which changes this log alone.** The build ended at
  `1df946952` (S0 to S10); the corrections after the review, K1 to K7 and K2's texts, at `c6b85fa42`; the close
  after the last check, Z1 (`05030e0af`) and Z2 (`136aa9a14`), with the whole lane passed once on `136aa9a14`.
- The native executable of the texts' runs is of `116ce8a46`; no commit after it changes main code, and the
  native artifact's store path evaluates to the same one at `136aa9a14`.
- **Not this unit's to run, and not run**: `scripts/verify chronicle` on the final tree, and the merge of `main`
  before the unit lands (the coordinator's). The specification's section 16 is on the campaign's line and not in
  this branch.
- **Not verified** (each said where it stands in the texts): a start beside a count (the count's end by a
  deadlock was run with psql sessions in a start's place); the job of a change failing `index-budget-exceeded`
  on a published message over a lowered budget behind an unmatched window (read from the code, Z2 (a); no case
  and no run plants it); a cold cache, a deployment's processor and the team's rows; the cause of the stall seen
  once in S5.
- **A known sensitivity**: the two stop cases' pause of 500 ms (above).
- This unit has no cluster and no process left. Its evidence is under
  `/home/pavel/work/flakes/ponygirls/.local/embedding-models-20261205/evidence/U7c-build/`.
