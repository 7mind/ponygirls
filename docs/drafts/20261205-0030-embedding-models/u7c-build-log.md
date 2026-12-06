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
| `Destination` (`registered`, `values`) | `:59-73` | Row 1's part with two forms. A form is two texts of one row `n` of four columns: `relation`, for a statement that names it in its `WITH`, and `joined`, the same row as a joined relation. `registered` takes one parameter, the profile's id; `values` takes four, in the relation's order, the descriptor as JSON text |
| `selection(n: Destination)` | `:79-81` | was the `val selection`; its text with `Destination.registered` is the pinned one |
| `publishedAtHead` | `:90` | the last condition of `heads`: published under the destination's profile at its head, by the profile's id alone |
| `heads(scope: String)` | `:98-104` | `heads` of the statement with a scope after its last condition: `""` for the start |
| `carried`, `rowState`, `rowHeads` | `:113-115` | ruling D1's three parts: the condition of a carried failure, the `CASE` of the row's state, and the `FROM … WHERE` of `made` |
| `statement` | `:140-186` | composed of them; private as before |
| `retarget` | `:209`, `:213` | `selection(Destination.registered)`; nothing else changed |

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
