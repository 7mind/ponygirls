# Experiments of the embedding-space change specification

Run on 2026-12-05 on a scratch PostgreSQL 18.7 with pgvector (the `POSTGRES_HOME` of `nix develop .#chronicle`), in a
cluster of its own under a temporary directory, reached through its socket only, stopped and deleted afterwards. No
database of a service was touched. The host was shared and loaded (load average 40 to 86 on 128 cores) and the
cluster ran with `fsync` off: a time below compares two statements on the same rows; it is no statement about the
team's database.

`schema.sql` makes the schema from the repository's migration files, in the order of `PostgresLifecycle.start`, with
the three migrations of the units in review (037 of `agent/em-chronicle-identity`, 038 of `agent/em-e1`, 039 of
`agent/em-e2`), which `reset.sh` takes from a directory of copies made with `git show <branch>:<path>`, and then
`u7-tables.sql`, the two tables of this unit's own migration in reference form (specification U7.R31). The copies
of the first round were of 08:32 UTC; at 09:45 UTC the files of 037 and 039 were the same on their branches and
that of 038 differed in its comment only. The vector index and migrations 017 and 034 are not made.

The experiments of the correction round (the last four rows of the table, and `retarget.out` again) were run on
2026-12-05 between 11:10 and 12:00 UTC on a second scratch cluster of the same kind (load average 12 to 40), with
037 and 038 taken from `main` at `ef46c4003` and 039 from `agent/em-e2` at `e4625a60f`. `decisions.out`,
`production-size.out`, `index-of-a-new-dimension.out` and `stored-forms.out` are of the first round and were not
run again: `production-size.out` measured the retargeting's statement as the first version had it, without the
rows of U7.R30 and U7.R8. `decisions-walk.sql` and `decisions-take.sql` are of the first round as well. They show
which version of a published lineage governs a window and which row is compared. Their test of a reference is the
first version's, which compares the reference's own input hash and the named row's output hash and does not verify
the named decision; `decision-read.sql` has the corrected rule (specification U7.R10).

In the second correction round (2026-12-05, 12:25 to 12:40 UTC, a third scratch cluster of the same kind; 037 and
038 from `main` at `ef46c4003`, 039 from `agent/em-e2` at `5a8fb733a`) `retarget.out` and `unpublished.out` were
made again with the changed statements: `retarget.sql` makes no job in the place of a `Complete` one whose head is
not published under the deployment's annotation identity; `decision-read.sql` asks the published decision before
every other run's, asks a run that the job continues only for a window that is not of published content, and
follows each run of `ch_run_continuations` once, with no other bound. The outputs of the index comparison are of
the first correction round and were not made again.

In the last pass (2026-12-05, 13:30 to 13:40 UTC, a fourth scratch cluster of the same kind; 037 and 038 from the
line at `207797fd9`, where they are the files of `main`, 039 from `agent/em-e2` at `b2c20f091`) one experiment was
added, `same-profile.sql` with `same-profile.out`: on a database made by `reset.sh <database>
fixture-unpublished.sql` it adds a source published under one profile whose run holds its four windows as a row
with a content key, a row without one, a reference to a row with a content key and a reference to a row of the
same profile without one, removes the profiles of the other spaces, and shows for a job of that profile at an
appended head what the statement of the release before U7 selects for each window (the text of
`IndexCheckpoints.reusableQuery` on `main`), which is what U7 takes there (specification U7.R11, U7.R31), and what
the lookup by position of the specification's third version took. No other statement of the experiments changed
in that pass, and no other output was made again; the header of `decision-read.sql` says what it does not walk.

In the closing pass (2026-12-05, 14:00 to 14:10 UTC, a fifth scratch cluster of the same kind; 037 and 038 from
the line at `03ede7bcb`, 039 from `agent/em-e2` at `aa1592121`) `same-profile.sql` was extended and
`same-profile.out` made again: after the four states with one profile it registers a second profile of the same
policy and descriptor on the same space, under which a job of the session holds a verified decision with a
content key for one window's input, and shows that the statement of the release before U7 selects the same rows;
a last column shows what a lookup over every registered profile of the annotation identity would take, which is
not asked in either state (specification U7.R11: no second distinct space of the annotation identity).

Every row is synthetic and holds no text of any session. A hash that the server computes over a window's input is
replaced by a stand-in of the same structure: `h_in(run, window)` stands for the input hash that the run stored for
the window (`IndexCheckpoints.key`), and a statement that compares with "the input hash recomputed for the earlier
run" compares with `h_in` of that run. `fixture-unpublished.sql` has stand-ins of the server's structure instead:
`h_key(run, profile, binding, digest, input)` for the input hash and `h_content(profile, input)` for the content key,
over a label that stands for a window's input, so that a statement can recompute the hash of any stored decision for
the run that holds it. So the experiments show what the statements select among stored rows, their
plans and their times. They do not show that the server recomputes the hash of a real window correctly: that is the
building unit's test (the specification, section 10).

| File | What it shows | Cited in |
|---|---|---|
| `predicates.sql` | the predicates of the code that the statements share, as psql variables | – |
| `fixture-retarget.sql`, `retarget.sql`, `retarget-report.sql`, `retarget-parts.sql`, `retarget-run.sh`, `retarget.out` | the retargeting of a start, one source for each situation: before, after, the embedding parts' runs by E1's condition, the record of the retargeting, a second start, and the return to the earlier profile. `retarget.sql` is the corrected statement: it follows the six rows of U7.R5's table (it queues the job of a head published under the annotation identity whatever the state of the job it replaces, and makes none in the place of a `Complete` job whose head is not), writes the run that each new job continues and the record, and deletes and counts the unfinished annotation chains | 3.2, 3.4, 3.6, 4.7, 4.8, 7.2 |
| `fixture-decisions.sql`, `published-chain.sql`, `decisions-walk.sql`, `decisions-take.sql`, `decisions.out` | the versions of a published lineage, the decision taken for each window, the windows where nothing matches, and the same walk through the references of a generation that a change published; the read's time at the team's counts | 4.3, 7.1 |
| `fixture-production.sql`, `mid-change.sql`, `refusal-today.sql`, `refusal.sql`, `production-size.out` | at the team's row counts (12,352 published sources, about 37,900 generations, 59,000 jobs, 143,000 decisions): the times of today's refusal and of the read that replaces it, before, at the beginning of and half way through a change; the time and the write-ahead log of the retargeting | 3.2, 6.1, 6.2 |
| `index-of-a-new-dimension.sql`, `index-of-a-new-dimension.out` | what the index of a dimension that no row has costs to create over 100,000 vectors of 768 components: the scan, the lock inside a transaction, the concurrent build | 3.5 |
| `stored-forms.sql`, `stored-forms.out` | the bytes of a stored vector in pgvector's 4-byte and 2-byte forms, and that the functions of the search statements exist for the 2-byte form | 8.4, 11 (O5) |
| `u7-tables.sql` | the two tables of U7's migration, in reference form | 9 (U7.R31) |
| `fixture-unpublished.sql`, `decision-read.sql`, `reference-names-another-input.sql`, `continuations-report.sql`, `unpublished-run.sh`, `unpublished.out` | corrections K1 and K2. K1: a published reference that carries the genuine input hash of its window and names a genuine decision of another input, of another annotation identity, of another session: what the first version's rule takes and what the corrected rule takes. K2 and K11: after a retargeting, which run each new job continues; window by window, what the job takes and from where (the published chain, a run it continues, the content key under the earlier profile, nothing); a session published at its head whose owner's retry had decided its windows again, and one whose failed job had decided the unchanged last window again: the published decisions are taken; a job that the start replaced before it had run; a session whose published decisions cannot be verified: the job fails, also where its failed job had decided them again; the references of a job that U7 ran, as a release before U7 reads them; a change during a change and a return, with the chain of runs | 3.2, 4.3, 4.5, 4.6, 4.9, 7.1, 7.2 |
| `same-profile.sql`, `same-profile.out` | K17 and K22: where no second distinct space of the annotation identity is registered, what a job of its publication's own profile takes for a window that the published generation holds as a row with a content key, as a row without one, by reference to a row with a content key, and by reference to a row of the same profile without one (the state of review A-3): the row that the statement of the release before U7 selects, or nothing. First with one profile, then with two profiles of one policy and descriptor on one space (the state of review A-4). Beside it what the specification's third version took by position, and what a lookup over every profile of the annotation identity would take | 4.5, U7.R31 |
| `index-for-each-space.sql`, `index-for-each-space.out` | one vector index for each dimension against one for each profile, on 100,000 rows of an earlier profile and 10,000 of a new one, 768 components, vectors without structure: what the creation of the new index reads, the time of the insertions into a graph that holds the earlier entries and into an empty one, and the plans of a leg through the index (which predicates the planner needs) | 6.4, 6.7, 11 (O7) |
| `index-for-each-space-end.sql`, `index-for-each-space-end.out` | on the same tables, the end of the change: the vacuum of the shared graph after the earlier rows are deleted, against dropping the earlier profile's index | 6.7, 11 (O7) |

To run them again: enter `nix develop .#chronicle`, make a cluster (`initdb`, `pg_ctl` with `listen_addresses=''` and
a socket directory), export `SCR` (the socket directory), `PGH` (`$POSTGRES_HOME`), `W` (the worktree) and `B` (the
directory with the three branch migrations), then `./reset.sh <database> <fixture>` and the statements with the psql
variables each file names. `./retarget-run.sh <database>` and `./unpublished-run.sh <database>` make their outputs
whole. The two files of the index comparison are run one after the other in one database made by `reset.sh`; the
second takes minutes in its first vacuum. Their outputs here are of a run from copies of the two files; the path
of the copy in psql's own messages is rewritten to the file's name, and nothing else is changed. A first attempt at
the end of the change deleted all 100,000 earlier rows at once: the vacuum of the shared graph ran 26 min 26 s in
one run and 9 min 30 s in a second without finishing, and both were cancelled; their output is not kept.
