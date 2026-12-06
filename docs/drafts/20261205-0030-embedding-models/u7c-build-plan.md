# Unit U7c: build plan (part A, 2026-12-06)

The plan of the unit that builds `docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md` ("the
specification": CC.R1 to CC.R21, CC.N1 to CC.N17). Written on `agent/em-u7c` at `cebb29a7b`, local `main` after
landing 10. **Read in full:** the campaign's rules, the unit's brief, the specification, the outline; of U7's
specification U7.R1, R3, R5, R6, R9 to R11, R13, R19, R20, R23, R26 to R28, R31 and its 4.8, 4.9, 7.2; the main files
of section 1, `Main.scala`, `PostgresLifecycle.scala`, `RevisionContent.scala`, `ProblemPassages.scala`, the worker's
phase W; of the test tree `PostgresAdapter.scala` to `:200`, the interlock's suite, `EmbeddingSpaceJobTest.scala`,
the fixtures of the job's and the read's suites, `OwnerReindexActionsTest.scala:140-232`, `ActivityStatements.scala`.
**Not run:** no suite, no sbt, no database; whether the baseline passes on this host is slice S0's first finding.
**[O]** observed in this tree; **[I]** inferred. Names of new things are proposals.

## 1. CC.R14's rows on the landed tree

**[O]** `git diff 444b7e5de cebb29a7b` over `chronicle/server/src/main` changes eight files; of those that the
table names only `EmbeddingSpaceChange.scala`, by two lines of comment (U7's texts). So every cited line of
`PublishedDecisions.scala`, `IndexCheckpoints.scala`, `Models.scala`, `Database.scala`, `RevisionContent.scala`,
`Main.scala` and `PostgresLifecycle.scala` stands as cited, and no cited function changed.

| | Function, now | Callers now | As the table has it |
|---|---|---|---|
| 1 | `EmbeddingSpaceChange.selection`, `:60-62` (a `val`) | `retarget` `:160` | yes, one line down, its caller two |
| 2 | `statement`, `:92-137`: `heads` `:97-103`, the four `CASE`s `:119-122`, the `WHERE` of `made` `:125` | `retarget` `:164` | yes, one line down, its caller two |
| 3 | `PublishedDecisions.verified`, `:50-57` | `IndexCheckpoints.referenced` `:288`; `held` `:134`, `:144`; `byContent` `:195`; test tree: `IndexCheckpointsTest.scala:339`, `WindowReuseTest.scala:485`, `:553` | yes |
| 4 | `held` `:131-150`, `publishedDecision` `:154-161` | `publishedDecision` `:158`; `read` `:223`, `:226` | yes |
| 6 | `published`, `:84-93` | `PostgresArchive.publishedContent`, `Database.scala:684` | yes |
| 7 | a window's input, an expression written twice | `Models.scala:487` (the publication's replay), `:644` (phase W) | yes. The test tree writes it twice more (`PublishedDecisionContract.scala:56`, `StreamedPublicationDifferentialTest.scala:74`): they stay, as the suites' own oracle (CC.R15) |
| 8 | `chain` `:103-114`, and the statement inside `verified` `:51-55` | as rows 3 and 4 | yes |
| 9th | `StoredMessages`, `RevisionContent.scala:112-171`; its three ways `:130-136` | `Database.scala:544`; test tree `OversizeGuardTest.scala:198` | yes |

## 2. What differs from the specification's letter, with what is proposed

| | Found | Proposed |
|---|---|---|
| D1 | **Row 2, "the state of the row of U7.R5 as one expression".** [O] Today the state is one condition in four `CASE`s and a second in the `WHERE` of `made`; CC.R16 keeps the text character for character, and no single expression composes to it. | Three named parts: the condition of a carried failure, the first `CASE` (the row's state) and the `WHERE` (which heads get a row). The count's statement selects that `CASE` under that `WHERE`. `heads` also names its last condition, "published under the destination's profile at its head", which `noJobEmbedded` reads. |
| D2 | **Rows 3, 4, 8 and CC.R17's "at its one call of the read".** [O] `read` (`:219-231`) calls `publishedDecision`, `held` and `byContent`; nothing gives it candidates. CC.R7's lines need to know which candidate verified a decision, and `verified` answers a Boolean that three test call sites assert. | `read` gains the candidates as a parameter, which its one caller, `IndexCheckpoints.decision` (`:356`), passes empty; `referenced` (`:288`) passes none to `verified`. `verified` stays a Boolean; `held` and `publishedDecision` answer, with the decision, the place of the profile id that verified it (0: its job's own), and `read` drops it. |
| D3 | **The capture's seam (CC.R17).** [O] Beside `ObservedDriver` the test tree has a second seam: a pool over a connection factory (`Database.withFactory`; `RecordedStatements` in `SearchManyMatchesTest.scala:11`, `PublishedDecisionPostgresTest.Answers`), and `ActivityStatements.Capture` already keeps a statement's text and its bound parameters when it executes, for the statements of one prefix. A factory registers no driver and writes no prefix, so the fixtures' interlock is not involved. | A recorder of that kind for every statement of a pool, a new file of the shared fixtures. `OwnerReindexActionsTest` keeps its driver; no list of the interlock changes. The count's module takes its `Database`, so CC.N17 gives it a pool over the recorder. **A ruling is asked only if the driver is to move instead.** |
| D4 | **`IndexProfiles.executablePolicies` is private** (`:64`). [O] CC.R12's `unknown` and "of another space" are U7.R19's tests as `IndexProfiles.visible` has them (`:89-103`, landed with group 3; the specification cites it on `agent/em-u7`). | The modifier becomes `private[chronicle]`; no text changes. The count calls no statement of `visible`. |
| D5 | **CC.N14's suite runs a script.** [O] The Nix source of the backend checks names each script that a suite runs (`nix/pkg/chronicle/source.nix:48-65`); the inner loop does not show a missing one. | The script's path joins that list, with its line: a file of Chronicle's package, for the coordinator's `scripts/verify chronicle`. python3 is an input of the check (`backend-validation.nix:6`). |
| D6 | **CC.R12, `unselected`.** "their published sources" has two readings for `atDestination` and `unknown`. | By section 1's term: live sources whose `published` is not NULL. `otherIdentityPublished` alone is of another space with `indexing` on, as its paragraph says. |
| D7 | **CC.R20's rows.** [O] `u7c-measurements/generate.sql` writes stand-ins for a psql script; under the command every such session ends `unmatched` at its first window, and nothing of a walk is measured. | A generator in the test tree that writes the same counts with the server's own hashes (`PublishedDecisions.inputHash` over windows that `ProblemPassages.Source` cuts), and a run that times each unit through the walk's hook. **Heavy (the specification's cluster: 8 GB of shared buffers, about 10 GB of rows): on the coordinator's word, slice S9.** |
| D8 | The operations text is `chronicle/docs/operations.md`; its section is "A change of the embedding model (migration 040)", `:1362`. `main` has moved to landing 11 (U7t) since this branch was cut. | Merged before the texts' slice, as the brief says. |
| D9 | A stopped command (CC.R13). [O] `migrate` and the reseed are one blocking section each, which a stop does not interrupt. | The count is one blocking section a unit: a stop takes effect between two units, and nothing is printed after. |

No case of U7's suites was found that asserts what a row changes. [I] The four call sites of CC.R15 are the only
lines of the test tree that the rows touch.

## 3. The two pins (slice S0), and how the capture is made

On the untouched tree, test tree only. `SentStatements` (D3) keeps, for each execution of a prepared statement of
its pool, the text and the parameters bound at that moment, in the order of the executions. **CC.N12**, in
`EmbeddingSpaceStartPostgresTest`: a start under another embedding space on a pool over the recorder; the two
statements of the retargeting among what it sent equal two pinned files. **CC.N13**, in `EmbeddingSpaceJobTest`: a
job of another space whose published run holds window 0 as its own decision and window 1 by a reference, and whose
window 2 has no decision; one attempt of a worker whose archive is on a pool over the recorder; every statement
with its parameters equals a pinned list, a fixture's id and each hash made from one written by its role. The pins
are files under `chronicle/server/src/test/pinned/embedding-change/`. **Made once:** each case is run once on
`cebb29a7b` with one added line that writes what it observed to a file outside the repository; that file is copied
into the test tree and the line removed; the cases then pass on the same untouched tree, and that run is the
evidence. No tool makes a pin again: a case only compares.

## 4. Slices

Inside `nix develop .#chronicle`, one sbt at a time, on one PostgreSQL cluster of this unit's with the runner's
marker (`chronicle/README.md:76-81`). **pins** = `EmbeddingSpaceStartPostgresTest`, `EmbeddingSpaceJobTest`. **U7** =
pins and `EmbeddingSpaceStartDummyTest`, `EmbeddingSpaceJobDummyTest`, the two legs of `PublishedDecisionContract` and
of `EmbeddingSpaceSearchContract`, `WindowReuseTest`, `WindowReuseDummyTest`, `PostgresIndexCheckpointsTest`,
`DummyIndexCheckpointsTest`. **count** = `EmbeddingChangeCountTest`. Every slice ends with its suites and
`test-fast.sh`; a negative case is seen to fail by its mutation of 10.3, made by hand and reverted, before the slice
is committed.

| | Slice | Closes | Run at its end |
|---|---|---|---|
| S0 | The recorder and the two pins | CC.N12, CC.N13 (CC.R16, CC.R17) | pins, twice: for the capture, then without the added line |
| S1 | Rows 1 and 2: the destination's two forms, `heads` with a scope, the row's state (D1) | CC.R14 rows 1, 2 | U7, `EmbeddingIdentityStartTest`, `ClaimOrderMigrationTest`; X17 by hand |
| S2 | Rows 3, 4, 6, 7, 8: the values in the claim's place, the reader that asks at each call, the candidates that a job leaves empty (D2), one function for a window's input | CC.R14 rows 3 to 8; CC.R17 | U7, the two legs of `PassageWorkerContract`, `IncrementalPublicationDifferentialTest`, `StreamedPublicationDifferentialTest`, `EmbeddingPartRetirementTest` |
| S3 | The ninth change: `StoredMessages` is given how a read runs | CC.R9 (the job's side) | pins, `OversizeGuardTest`, `SessionReadsPostgresTest`, the two legs of `PassageWorkerContract` |
| S4 | The count: its units, the destination, the list, the row, the walk, the reader that holds, the lines | CC.R2 to CC.R6, CC.R8 to CC.R10, CC.R12, CC.R21; CC.N1, N3, N5 to N8, N17 | count, U7; X2, X3, X5 to X10, X15, X16, X18, X21, X23, X24, X26, X28 to X31 by hand |
| S5 | What ends a unit, and what ends the command | CC.R11, CC.R13; CC.N4, CC.N10 | count; X4, X13, X14 |
| S6 | Candidates | CC.R7; CC.N9, CC.N16 | count, pins; X11, X12, X25 |
| S7 | The command: `Main`, `PostgresLifecycle.Command`, the arguments, the floor of migration 033, the usage line | CC.R1; CC.N2, CC.N11, CC.N15 | count, `EmbeddingIdentityStartTest`, `StartFailureLineTest`; X1, X19, X22 |
| S8 | The script of the profile ids, its suite, the Nix source's line (D5) | CC.R18; CC.N14 | its suite; X20, X27 |
| S9 | The measurement (D7), on the word | CC.R20 | the generator and one run; the figures into the log |
| S10 | `git merge main`; the texts | CC.R19, CC.R20's sentence | count, U7; then, on the word, `test.sh backend` once and the native run |
