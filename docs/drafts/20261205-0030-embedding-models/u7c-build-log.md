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
| `statement` | `:141-187` | composed of them; private as before |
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
