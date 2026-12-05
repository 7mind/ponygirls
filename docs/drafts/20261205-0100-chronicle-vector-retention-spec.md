# Chronicle: what is kept of vectors. Specification of units E1 and E2 (2026-12-05)

Status: specification of two units of the campaign "embedding models" (design
`docs/drafts/20261205-0030-embedding-models.md`, sections 2.3, 2.4, 4.4, 4.5 and 7). No production code and no test
code was written for it; no test suite and no service was run and no database of a service was touched. Corrected
after two independent reviews, and again after their check of the corrections (section 11). Base: the line
`task/embedding-models` at `0dc407f04`, which holds local `main` as of 2026-12-05 with migration 036 and the word
lists; every file-and-line reference is of that tree. Statements about what PostgreSQL does under concurrency are
shown by experiments on a scratch PostgreSQL 18.7 with pgvector, in
`docs/drafts/20261205-0100-chronicle-vector-retention-spec/experiments/` (cited as **[X** file**]**), or are marked
as not shown (section 9).

The implementing units follow this document. Each requirement `E1.R<n>` or `E2.R<n>` names the suite and the case that
fails without it. Section 1 lists the decisions and who made each. Section 7 lists what only the owner can decide.

Labels:
- **[C]** read in the code at the base commit, with file and line. `X.scala:n` is
  `chronicle/server/src/main/scala/chronicle/X.scala`; a test file is under
  `chronicle/server/src/test/scala/chronicle/`; `migrations/`, `scripts/`, `eval/`, `docs/`, `README.md` and
  `CONTRACT.md` are under `chronicle/`.
- **[M n]** measured on the team's Chronicle database on 2026-12-05 00:33 to 00:35 UTC, read-only: the file
  `out/n-*.tsv` with its statement `sql/n-*.sql` under
  `docs/drafts/20261205-0030-embedding-models/production-readings/`. Row counts of `M 02` are the planner's
  estimates; those of `M 04` and `M 07` are counted.
- **[W]** read in the word-search campaign's specification `docs/drafts/20261204-2000-chronicle-word-search-spec.md`
  (`spec :n`), or, for its units that have not landed, on its branch `agent/chronicle-search-words` at `9a366c5ef`.
  Its landed units (migration 036, the word lists, the build script) are in the base tree and cited as [C].
- **[X** file**]** shown by the experiment of that name under
  `docs/drafts/20261205-0100-chronicle-vector-retention-spec/experiments/`: synthetic rows on a scratch PostgreSQL
  18.7 with pgvector; each file holds its sessions' statements and their output, and `README.md` there says how to
  read them. The experiments of 2.4 run on a database that the repository's migration files made.
- **[I]** inferred; the facts it rests on are named. Every size, duration and amount of write-ahead log (WAL) below
  that is not marked [M] is computed, not measured.

## 0. Summary

- **E1.** An indexing run stores each batch of vectors it embeds as an *embedding part*, a row of
  `ch_index_checkpoints` that holds the vectors as JSON text. 639,068 such rows hold 103.4 GiB **[M 04]**. After E1 a
  part is kept while its run can still present a claim, and removed after that: when the run's generation is published,
  when its job ended superseded by a newer revision, and when its job was given another run. Decisions of the
  annotation model (stage `Annotation`) are never touched.
- So that a removal needs no lock on a job, E1 also ends the taking of embedding parts across runs: a run embeds what it
  publishes. Section 3.3 lists what that gives up.
- The parts are removed by `retire`, which exists: the worker removes its own run's right after its switch, the
  maintenance pass removes every other ended run's, a bounded amount a pass. The rows that exist today are removed by
  the same pass, in five to nine hours **[I]**; no script deletes anything.
- **E2.** `ch_chunks` keeps the text, the word list and the vector of every piece ever published. About 11.5 million of
  its 17.45 million rows have no search row **[M 02]**. After E2 the transaction that deletes a piece's search row also
  sets the piece's `ch_chunks.embedding` to NULL. The text stays, so every earlier view of a session reads as before.
- The existing rows are cleared once by an operator's script beside the serving release. It rewrites 11.5 million rows:
  section 4.6 counts what that does.
- No statement of either unit waits for a row lock while its unit holds one. What a unit cannot lock at once it
  passes over and takes later, so neither unit is in a cycle of row locks, with the purge of a session or with
  anything else (E1.R21, E2.R17). The first version of this specification could be; experiments on PostgreSQL 18.7
  show both the fault and its absence now.
- Table locks are another matter. Beside the start of a second process on the database a unit can be ended as a
  deadlock's victim, or the start can. That kind of failure exists today, for requests and for the retirement units
  of the release before E2; E1 adds one instance of it and E2 none (2.4).
- Neither unit returns disk space to the operating system. Both make it reusable inside PostgreSQL. Section 3.5 and
  section 4.6 say what an operator can run to return it, and what that locks.

## 1. Decisions

**Decided by the owner** (inbox, 2026-12-05; design section 8):

- **D9 (Q426)**, asked whether Chronicle may "remove a run's embedding checkpoints once its generation is published,
  and … remove the existing ones once": "Yes: remove embedding checkpoints at publication, and the existing ones once".
  Design 4.5 adds "and when the run ends for good without one", as the context of the question did (the
  coordinator's decision below).
- **D8 (Q427)**, asked what should happen to the pieces that search no longer serves: "Keep the text, drop the vectors
  of pieces that search no longer serves".

**Decided by the coordinator** after the reviews (the owner reads them in the campaign's report):

- **Runs that ended without a publication lose their parts too** (2.2, clauses 1 and 3; what it gives up is row c of
  3.3). The question the owner answered stated it in its context: "The change: a run's embedding parts are deleted
  when its generation is published, and when the run ends for good without one."
- **The existing embedding parts go by the maintenance pass** (E1.R13). One rewrite of the table under a lock is not
  specified.
- **Earlier views survive a model change**, on the ground of D8: the text is kept so that earlier views stay
  readable, and a model change is no exception; design 4.4 is corrected on the line accordingly. Cost: after a change
  the text of what search served is kept twice, once in the replaced generation and once in its successor, about
  26 GiB a model change (design 4.4, inferred there). So E2's script is useful before a model change: it frees the
  space that the new rows take (5.1, 5.3).
- **E2 leaves `ch_chunks.document`** of pieces that search no longer serves. That column's fate is the word-search
  campaign's.

**Chosen in this specification.** Each can be changed without changing the other choices unless it says so.

| | Choice | Rejected | Why |
|---|---|---|---|
| C1 | E1: the key of an embedding part carries no content hash, so no run takes an embedding part of another run (E1.R1). | (a) Keep the lookup and delete under locks. (b) Keep the lookup for parts of runs that have not ended. | (a) A lookup can record a reference to a part between a removal's snapshot and its commit; the foreign key then fails the worker's transaction or the removal. (b) finds nothing: while a run works, every other run of its source and profile that holds work has ended (section 2.2). |
| C2 | E1: a part is removable when its run has *ended* (section 2.2) and no reference of a run that has not ended names it. The condition never becomes false again. | Also remove the parts of a job that is Failed at its source's head. | Such a job's retry keeps its run and reads them (`Database.scala:217`). Section 7, O1. |
| C3 | E1: removal after the switch, by `retire`, in bounded statements. | Removal inside the switch's transaction. | The switch is "one short transaction" (`Database.scala:853`); a run of a large session holds gigabytes of parts (173.7 KB a part **[M 04, I]**). |
| C4 | E1: the existing rows are removed by the maintenance pass, a bounded amount a pass; a read-only script counts them. | (a) An operator's script that deletes. (b) One rewrite of the table. | (a) would be a second implementation of the condition; the pass has to be bounded anyway. (b) is not specified (the coordinator's decision above). |
| C5 | E1: a partial index over the embedding parts. | Reading every job, or every checkpoint, each pass. | A pass must cost what there is to remove, not what the archive holds (E1.R9). |
| C6 | E2: "no vector" is NULL in `ch_chunks.embedding`. | A marker vector; a table of its own for vectors. | A marker is a magic value; a new table means moving 17.45 million vectors first. |
| C7 | E2: the vector is cleared in the transaction that deletes the search row, 2,500 rows a transaction. | (a) A later sweep. (b) 10,000 rows a transaction, today's bound. | (a) needs a way to find the rows: `ch_chunks` has no index for it. (b) would write about four times today's WAL a transaction **[I]** (E2.R8). |
| C8 | E2: the existing rows are cleared by an operator's script, beside the serving release. | (a) The maintenance pass. (b) A rewrite of `ch_chunks`. | (a) would scan 17.45 million rows; in steady state there is nothing to find. (b) locks the table that every search hit reads (`Search.scala:417`). |
| C9 | E2: an incremental publication that finds a parent's piece without a vector fails `stale-claim` when its parent is no longer published, and `internal` otherwise (E2.R4). | `internal` in both cases. | `internal` ends the worker's run "and with it the server" (`Models.scala:621`, `:901-902`; `Main.scala:114`); a replaced parent is a state the switch already handles (`PublicationRules.scala:52-54`). |
| C10 | E1 and E2: no statement of either unit waits for a row lock while its unit holds one. Every row a unit deletes or updates it has locked first with `SKIP LOCKED`; what it could not lock it passes over, and a later unit takes it (E1.R8, E2.R6, E2.R7). | A lock order shared with purge. | Purge deletes a source's chunks and then its jobs, and each deletion cascades (`Auth.scala:526`); its order inside a cascade is PostgreSQL's, not the code's. Both first forms deadlocked with it **[X** `k1-earlier-form.txt`, `k2-earlier-form.txt`**]**. |

## 2. What both units rest on

### 2.1 Measured

| Relation | Rows | Heap | Out of line (TOAST) | Indexes | Total | |
|---|---:|---:|---:|---:|---:|---|
| `ch_index_checkpoints` | 824,640 counted | 0.37 GiB | 107.5 GiB | 0.13 GiB | 108.0 GiB | **[M 02, M 04]** |
| `ch_chunks` | 17,454,840 est. | 19.2 GiB | 107.9 GiB | 2.86 GiB | 130.0 GiB | **[M 02]** |
| `ch_search_chunks` | 5,937,951 est. | 3.9 GiB | 30.8 GiB | 13.2 GiB | 47.9 GiB | **[M 02]** |
| `ch_index_checkpoint_refs` | 72,244 est. | 20 MiB | – | 22 MiB | 42 MiB | **[M 02]** |

- The database is 400.0 GiB **[M 01]**. It holds an estimated 59,371 jobs, 37,159 generations and 12,324 sources
  **[M 02]**; 12,350 generations are published, 2,325 of them as a later version of a lineage **[M 05]**.
- Embedding parts: 639,068 rows, 145.9 GiB of JSON text, 103.4 GiB as stored; 305,748 of them have no content hash.
  Annotation decisions: 185,572 rows, 0.17 GiB as stored **[M 04]**. So a stored part is 173.7 KB on average **[I]**.
- `ch_chunks` has three indexes, all B-trees, none over `embedding`: `ch_chunks_order` 1.14 GiB,
  `ch_chunks_generation_identity` 1.12 GiB, `ch_chunks_pkey` 0.61 GiB **[M 03]** (`migrations/001.sql:13`, `:17`;
  `migrations/008_problem_passages.sql:24`).
- A row of `ch_chunks` takes 1,181 bytes of heap and 6,638 bytes out of line on average **[I from M 02]**. A vector of
  768 components is 3,080 bytes, out of line and not compressed (design 2.4, inferred there).
- 17,454,840 − 5,937,951 = 11,516,889 pieces have no search row; their vectors are 35.5 GB, which is 33.0 GiB
  (the design's "about 35 GiB") **[I from M 02]**.
- The repository's PostgreSQL policy sets `full_page_writes = on` and `wal_level = replica` and no `max_wal_size`, no
  WAL compression and no autovacuum scale (`nix/postgres/policy.nix:15-40`) **[C]**. The upload harness sets what it
  names the production settings: `statement_timeout` 30 s, `lock_timeout` 35 s,
  `idle_in_transaction_session_timeout` 1 min and `max_wal_size` 1 GB (`scripts/upload-bounds.py:56-57`) **[C]**.
- The chart of the team's deployment, as the coordinator read it on 2026-12-05 (the file, not the running server),
  sets `full_page_writes = on`, `wal_level = replica`, `max_wal_size = '16GB'`, `checkpoint_timeout = '15min'`
  ("checkpoints by time instead of by WAL volume"), `wal_compression = lz4`, `default_toast_compression = lz4`,
  `autovacuum_max_workers = 3`, `maintenance_work_mem = '1GB'`, `shared_buffers = '16GB'`, and no archiving. 3.5
  says what these change. What the running server reports was not read (section 9).

### 2.2 Jobs, runs, and when a run has ended

**[C]** unless marked.

- A job is a row of `ch_jobs`, one for a source, a revision and a profile (`migrations/001.sql:11`). Its states, by
  the statements that write them, are `Queued`, `Running`, `Complete` and `Failed` (`Database.scala:217`, `:484`,
  `:884`, `:912`); a superseded job is `Failed` with the error `superseded-revision` (`Database.scala:195`). Its
  *run* is `ch_jobs.run_id` (`migrations/010_index_checkpoints.sql:2`). A checkpoint and a reference carry the job
  and the run that wrote them (`migrations/010_index_checkpoints.sql:6-16`, `migrations/027_window_reuse.sql:12-27`).
- Every read and every write of a checkpoint by the server happens under `checkpointAuthority`, in one transaction
  with it: the job's row is locked `FOR UPDATE` and is `Running` with the claim's run, fence and an unexpired lease
  (`Database.scala:533-537`, `:546-549`, `:628-657`). No statement of main code outside `IndexCheckpoints.scala` reads
  or writes `ch_index_checkpoints` or `ch_index_checkpoint_refs` (grep; `storage/clickhouse/ChronicleKinds.scala:197`
  and `:204` only name them as the counterparts of two ClickHouse kinds), and the functions of that file are called
  only from `Database.scala:621-652`.
- A claim takes a job only at its source's head revision and under its owner's target profile, `Queued` or `Running`
  with an ended lease, and only while no job of an older revision of that source and profile is `Running`
  (`Database.scala:478-487`; `ClaimOrder.scala:49`, `:52-57`, `:172-175`).
- **Run kept.** A claim after a failure, a hold, a deferral or an ended lease keeps the run
  (`Database.scala:484-487`, `:670`, `:912`, `:921`, `:952`, `:986`). A retry of a job that is not Complete keeps it
  (`Database.scala:217`: `run_id=CASE WHEN state='Complete' THEN gen_random_uuid() ELSE run_id END`), and so does the
  bulk retry of Failed jobs (`RetryFailedJobs.scala:88-90`). Both retries require the job's revision to be its source's
  head (`Database.scala:215`; `RetryFailedJobs.scala:14`).
- **Run replaced.** A retry of a Complete job and a confirmed owner rebuild give the job a new run and leave the old
  run's rows (`Database.scala:217`; `ReindexCohort.scala:69`). No statement writes an earlier value back into
  `ch_jobs.run_id` (grep `run_id=` over main code: these two statements are the only ones that assign it).
- **Complete** is written by one statement, the last of the switch's transaction, which also deletes the staged row
  and moves `ch_sources.published` (`Database.scala:867-888`). A Complete job leaves that state only through the two
  statements that replace its run.
- **A source's head only grows**: both writers set `revision` to the head plus one
  (`Database.scala:303-306`; `PostgresUploads.scala:189`, `:203`). Both then end the unfinished jobs of older revisions
  as superseded, except a `Running` one with a valid lease (`Database.scala:227-234`); such a job ends superseded when
  its attempt ends or its lease does (`Database.scala:435-450`, `:669`, `:863`, `:911`, `:920`, `:950`, `:981`).
- A `Failed` job of a revision below its source's head is changed by nothing: the two retries refuse it, no claim
  takes it, and a rebuild writes only the jobs of the heads (`ReindexCohort.scala:67-69`).
- Purge deletes the source's jobs in one statement; checkpoints and references go with them by their foreign keys
  (`Auth.scala:526`; `migrations/027_window_reuse.sql:7-8`).

**Definition.** The run `R` of job `J` has **ended** when `J` has its source row `S` (`ch_sources.id =
J.session_id`) and one of these holds of the stored rows:

1. `J.run_id <> R` (the job was given another run);
2. `J.state = 'Complete'` (its generation was published);
3. `J.state = 'Failed' AND J.revision < S.revision` (it failed or was superseded, and its source has moved on).

In SQL, with `j` the job, `s` its source joined to it and `run` the run of the row in question:
`(j.run_id<>run OR j.state='Complete' OR (j.state='Failed' AND j.revision<s.revision))`.

`ch_jobs.session_id` is not declared `NOT NULL` (`migrations/001.sql:11`), though every statement that inserts a job
gives it its source (`Database.scala:237`, `:240`; `ReindexCohort.scala:69`). A job without a source row is never
claimed and never retried (both join the source), but its runs count as not ended in every clause: what cannot be
decided is kept.

**Property P1 (an ended run stays ended) [I from the facts above].** 1 is permanent because no run value returns.
2 leads only to 1. 3 is permanent because the head only grows and nothing changes such a job. So a statement that
finds a run ended on its snapshot may act on that without a lock on the job: the run cannot become current again.

**Property P2 (an ended run reads nothing) [I].** A reader of a checkpoint holds its job `Running` under the claim's
run for its whole transaction (above). An ended run's job is not `Running` under that run, and by P1 never is again.

**Property P3 (while a run works, the other runs of its source and profile that hold work have ended) [I].** Another
run of the same job has ended by 1. A job of another revision of the same source and profile is Complete, or `Failed`
below the head, or it is the head job, which is not claimed while an older one is `Running` and so holds no work yet;
an older job is never claimed once it is not the head.

**Not ended, and therefore kept by E1:** a job that is `Queued` or `Running` under the run; a job that is `Failed` at
its source's head, whatever its error (attempts exhausted, a terminal code, `lease-exhausted`, a profile switch's or
a rebuild's supersession at the head).

### 2.3 A publication, its phases and its retirement

**[C].** An attempt of a job runs phase W and then phase P (`Models.scala:540-550`).

- **Phase W** walks the windows from window 0, or from the parent's cut for an incremental publication, at every
  attempt (`Models.scala:558-581`). For each window it takes the decision and then the embedding parts through
  `windowWork` (`Models.scala:227-237`, `:375-397`): the run's own work, else its reference, else another run's work
  for the key's content hash, else the model. A part that is missing is embedded again and stored; that is no error.
- **Phase P** (`Database.scala:707-719`): P0 finds or stages the run's generation (`:746-760`); P1 writes passages
  (`:761-780`); P2 writes the chunks with their vectors, read back from the run's embedding parts for every window from
  the step it resumes at (`:792-817`; `Models.scala:502-520`); P3 copies the staged chunks into search rows
  (`Database.scala:822-852`); then the switch (`Database.scala:857-890`). A part that P2 does not find is the fault
  `internal` "accepted window result missing for the publication" (`Models.scala:411`), and `internal` is raised out
  of the worker: such faults "end the worker run (and with it the server)" (`Models.scala:621`, `:901-902`;
  `Main.scala:114`).
- A staged generation of a job that is not `Queued` or `Running` with the staging run is swept
  (`PassageStorage.scala:188-193`; `StorageMaintenance.scala:93-98`). So the retry of a Failed job stages anew and
  replays every window in P2, unless the retry commits before the sweep reaches the staged generation: then it is
  live again and is resumed from its step (`PassageStorage.scala:191-193`). The run's parts are read either way.
- After the switch the worker calls `retire(claim)`; a failure of it is logged and left to the maintenance pass
  (`Models.scala:584-595`; `Database.scala:895-899`). The pass runs every 60 s, its steps one after another, each a
  sequence of transactions of at most 10,000 rows on `Database.maintenance`; a step that fails ends the pass
  (`EpochMaintenance.scala:11-15`, `:23`, `:28`; `PostgresMaintenance.scala:27-30`, `:63-66`, `:99-100`;
  `Database.scala:41-43`). A step loops until it has nothing left (`PostgresMaintenance.scala:30`): nothing bounds what
  one pass does.

### 2.4 Table locks: a start beside a serving process

The rules of E1.R21 and E2.R17 are about row locks. This subsection says what is true of table locks. It requires
nothing of a statement; E1.R18 and E2.R15 carry it into the operations text.

**A start and its tables [C].** A start runs its migrations in one transaction (`PostgresLifecycle.scala:122-177`),
and many of their statements ask for a table's lock whether or not they change anything (E2.R1). The operations
text describes what follows for requests, in the paragraph "A start beside a serving stand-by, after the first
application" (`docs/operations.md:526-549`). The start's transaction "takes tables in the order of its migrations
and holds each to its end". "PostgreSQL ends a request, or the start, only where each holds what the other waits
for (`deadlock detected`, after its deadlock timeout): the request is answered `503` or `500` `unavailable` and can
be sent again, or the start fails, leaves nothing and is started again." The paragraph then lists the requests that
"can still meet a start that way". The maintenance is not in that list.

**The order of a later start [X** `start-table-locks.txt`**]** on the tables that the units use, with the lines
that ask **[C]**:

| Asked by | Table | Lock |
|---|---|---|
| `migrations/001.sql:14` | `ch_jobs` | `SHARE` (`CREATE INDEX IF NOT EXISTS`) |
| `migrations/001.sql:16` | `ch_chunks` | `ACCESS EXCLUSIVE` (`ADD COLUMN IF NOT EXISTS`) |
| `migrations/002.sql:12-13` | `ch_search_chunks` | `SHARE` |
| `migrations/003_index_progress.sql:1` | `ch_jobs` | `ACCESS EXCLUSIVE` |
| `migrations/008_problem_passages.sql:1` | `ch_generations` | `ACCESS EXCLUSIVE` |
| `migrations/009_transient_security_epoch.sql:29` | `ch_sources` | `ACCESS EXCLUSIVE` (`DROP TRIGGER IF EXISTS`) |
| `migrations/010_index_checkpoints.sql:18` | `ch_index_checkpoints` | `ACCESS EXCLUSIVE` (`ALTER COLUMN … TYPE`) |
| `migrations/027_window_reuse.sql:29` | `ch_index_checkpoint_refs` | `SHARE` |
| `migrations/028_generation_lineage.sql:63` | `ch_search_chunks` | `ACCESS EXCLUSIVE` |

These files ask for no lock on `ch_generation_retirements`, `ch_search_retirements` or `ch_staged_generations`. The
migrations of E1.R9 and E2.R1 add nothing to this order: E1's asks for `SHARE` on `ch_index_checkpoints`, which the
start holds exclusively from 010 on, and E2's guarded statement asks for no lock at a later start **[X**
`k5-start-lock.txt`**]**.

**Who can meet a start [C].** A process alone meets its own start only if that start still runs 60 s after the
process's graph was made: its workers begin after its start (`Main.scala:43`, `:114`), and its maintenance makes
its first pass then (`EpochMaintenance.scala:23`, `:28`; `Main.scala:35-43`). A later start that waits for nothing
has ended long before ("29 to 80 ms" on the test host, `docs/operations.md:532-533`). Otherwise it takes a second
process on the database whose start runs beside a serving one: a stand-by (`serve-standby` makes the same graph,
with the maintenance and without workers: `Main.scala:31-47`, `:95-96`; `plugins/ChroniclePlugin.scala:71-74`), a
server started beside a serving stand-by, or the `migrate` command beside a server (`Main.scala:23-26`). The team's
deployment runs one process (section 9).

**The units' orders and their cycles [X].**

- **A unit of E1.R8** asks for `ch_index_checkpoints`, then for `ch_jobs`, `ch_sources` and
  `ch_index_checkpoint_refs`. The start takes `ch_jobs` exclusively in 003 and asks for `ch_index_checkpoints` in
  010. A unit that begins while the start is between the two holds `ch_index_checkpoints` and waits for `ch_jobs`;
  the start then waits for `ch_index_checkpoints`, and PostgreSQL ends one of the two: the start in run 1, at line
  18 of 010, and the unit in run 2 **[X** `k1-start-beside-unit.txt`**]**. Which of the two is a matter of timing;
  the runs arrange each by the moment at which the start goes on.
- **A unit of a generation's retirement** reads `ch_sources` in its first statement and asks for `ch_chunks` in
  its second (`PassageStorage.scala:385`, `:388-391`). The start takes `ch_chunks` exclusively in 001 and asks for
  `ch_sources` in 009. A unit that begins while the start is between the two holds `ch_sources` and waits for
  `ch_chunks`; the start then waits for `ch_sources`. **This cycle exists in the release before E2:** PostgreSQL
  ended today's unit **[X** `k2-start-beside-todays-unit.txt`**]**. A unit of E2.R6 asks for the same tables in the
  same order, in stronger modes on `ch_chunks` and `ch_search_chunks`, and meets the start in the same place: the
  unit was ended in run 1, the start in run 2, at line 29 of 009 **[X** `k2-start-beside-unit.txt`**]**.
- **A unit of a range's retirement** of the release before E2 asks for `ch_search_chunks`, which it deletes from,
  and then for `ch_chunks` (`PassageStorage.scala:368`). The start takes `ch_chunks` in 001 and asks for `SHARE` on
  `ch_search_chunks` in 002: a cycle of its own, in which PostgreSQL ended today's unit **[X**
  `k2-start-beside-todays-unit.txt`, the last part**]**. The statement of E2.R7 asks for `ch_chunks` first, as the
  start does; in the same arrangement it waited holding nothing that the start asks for, the start committed, and
  the unit went on **[X** `k2-start-beside-unit.txt`**]**. That is a consequence of locking the chunks first
  (E2.R7), not a goal of it.

So E1 and E2 add no new kind of failure. The kind exists today: for requests by the operations text, for the
maintenance by these experiments. E2's units have the instance of a generation's unit as it is today and not the
one of a range's unit. E1's unit is one more instance.

**What the one that is ended leaves [X, C].** A start that is ended fails with `deadlock detected` and its
transaction leaves nothing; the process ends with the one line of a failed start and is started again
(`Main.scala:74-81`). A unit that is ended changes nothing. A unit of E1 fails its caller, and the next pass repeats
it (E1.R6, E1.R8): in run 2 every part was there afterwards, and a later unit removed them. A retirement unit leaves
its retirement queued, and the next call takes it (E2.R17): in its runs no search row and no vector had changed.

**The scripts.** The batch statement of E2's script is a transaction of its own and asks for `ch_chunks` first;
beside a start it waited holding no table and went on when the start had committed **[X**
`k2-start-beside-unit.txt`, the last part**]**. The counting script of E1.R12 reads several tables in one read-only
transaction and can meet a start as a request can **[I]**; it is then run again.

**Not pursued.** With the relations of `parts` in the start's order (`ch_jobs`, `ch_sources`, then
`ch_index_checkpoints`) a unit of E1 waits for `ch_jobs` holding no table, and the cycle does not form **[X**
`k1-start-beside-unit.txt`, run 3**]**. The statement of E1.R8 is not changed for that: the class remains for the
retirement units and for requests, and an order of locks that follows the migrations' order would have to be kept
by every later editor of the statement and of the migrations.

*Test:* none in a suite: the cycle needs the start of a second process. Section 9 lists it with what only an
experiment shows.

## 3. E1: embedding checkpoints are not kept beyond their use

### 3.1 Who reads an embedding part or an embedding reference today

**[C].** "Part" is a row of `ch_index_checkpoints` with `stage='Embedding'`; "reference" a row of
`ch_index_checkpoint_refs` with that stage. The writer of a part is `checkpoint(claim,key,value)`
(`Models.scala:237`; `Database.scala:635-643`; `IndexCheckpoints.scala:116-122`); the writer of a reference is reader C.

| | Reader | Where | Whose rows | State of the reading job |
|---|---|---|---|---|
| A | Phase W, the run's own part (`windowWork`, `read`, `stored`) | `Models.scala:229`, `:386`; `Database.scala:644-649`; `IndexCheckpoints.scala:98-99`, `:110-115` | the claim's job and run, at the key's window and part | `Running` under the claim's run (2.2). A resumed attempt reads again every part its run holds of the windows it passes. |
| B | Phase W, the run's reference (`referenced`) | `IndexCheckpoints.scala:102-109`, `:114` | the claim's run's reference, and through it the part of another run that it names; a part that is gone or holds another output is `internal` | as A |
| C | Phase W on a miss, the lookup across runs (`reuse`, `reusable`) | `Database.scala:646`; `IndexCheckpoints.scala:134-150`, `:158-163` | own parts of any other run of the claim's source and profile with the key's content hash, whatever the state of their job; the part taken is recorded as the reading run's reference | as A; the run whose part is taken has ended (P3) |
| D | Phase P2, the replay | `Models.scala:411`, `:507-510`; `Database.scala:628-633`, `:815` | as A and B, for every window from the resume step on | as A; a part not found is `internal` |
| E | The write's own checks | `IndexCheckpoints.scala:117`, `:121` | the claim's run's part and reference at the key's coordinates | as A |
| F | `discardCheckpoints`, when a window's parts were grouped under another batch size | `Models.scala:391-396`; `Database.scala:650-657`; `IndexCheckpoints.scala:165-170` | the claim's run's parts and references of one window: the value of each own part is verified (not the values behind its references), then all are deleted | as A |
| G | The order of C's candidates | `IndexCheckpoints.scala:146-148` | references of the root run of the published lineage, of the stage looked up | – |
| H | The foreign key from a reference to the part it names, without an action | `migrations/027_window_reuse.sql:27`, `:29` | checked at the end of a statement that deletes a part, and when a reference is inserted | – |
| I | Purge | `Auth.scala:526` | every row of the source's jobs, by the cascade | – |
| J | The rollback script of migration 027, server stopped | `scripts/down-027-window-reuse.sql:59`, `:90-94` | copies each reference of a job that is not Complete, with the part it names, into an own checkpoint | – |
| K | The relevance workflow | `eval/relevance/workflow_v3.py:513-517`, `:599-610` | the parts of a published job's run: it requires their vectors to number the generation's pieces | `Complete` |
| L | The on-demand upload harness | `scripts/upload-bounds.py:2049` | the worker's log field `reusedEmbeddingParts` | – |

Nothing else reads a part's value: no read API and no Activity statement (grep of both table names over
`chronicle/`, tests excluded: the files above, `docs/operations.md`, `scripts/annotation-counts.sql` (stage
`Annotation` only, `:71-72`, `:95`, `:118`) and `tests/indexing-recovery.test.ts:206` (stage `Annotation`)). Not
readers, but statements that touch the tables: migration 010 converts `value` to text at every start, without
effect once it is text (`migrations/010_index_checkpoints.sql:18`); migration 028 makes the index of the references
by referrer (`migrations/028_generation_lineage.sql:44`); the rollback script of 024 deletes the jobs of purged
sources, server stopped (`scripts/down-024-epoch-layout.sql:268`).

Parts are deleted today only by F and I. A retried Complete job and a rebuilt job leave their earlier run's rows
(2.2), and nothing removes the rows of a Complete or a superseded job.

### 3.2 The condition

**A part is removable** when both hold of the stored rows:

1. its run has ended (2.2);
2. no reference names it whose own run has not ended.

**A reference is removed** only in the transaction that removes the part it names. By 2 its own run has ended then.

**What cannot be decided counts as not ended** (2.2). A part whose job has no source row is kept, whatever the job's
state or run. A reference whose job or source row is missing keeps the part it names, whatever that job's state or
run. The statement of E1.R8 is this rule and no other **[X** `k3-missing-source.txt`: of eight parts it removes the
two that the rule allows and keeps the three named by referrers without a source (Complete, another run, Failed) and
the three of jobs without a source (the same three states)**]**.

A reader of kind A, D, E or F reads rows of its own run, which has not ended (P2). A reader of kind B reads a part
that a reference of its own run names, and clause 2 keeps that part. After E1.R1 reader C selects no part at all, so
no new reference to a part appears, and with P1 the condition never becomes false again **[I]**. The foreign key (H)
stays as the last guard: a statement that would remove a part still named by a reference fails as a whole.

The situations of the unit brief, each by the stored rows that decide it:

| Situation | Stored rows | Its parts | Basis **[C]** |
|---|---|---|---|
| A job that failed and may be retried with the same run | `state='Failed'`, `revision` = its source's head, `run_id` = the rows' run | **kept** | Both retries keep the run (`Database.scala:217`; `RetryFailedJobs.scala:88-90`). The retry reads every part in phase W, and in P2 every part again if its staged generation was swept (`PassageStorage.scala:190`), else those from its step on. |
| A job superseded by a newer revision | `state='Failed'`, `revision` < its source's head | removable | No retry and no claim takes it (2.2). Its decisions stay and the next job takes them (reader C at stage `Annotation`, unchanged). |
| A job that failed for another reason, after which its source got a newer revision | the same rows | removable | the same |
| A retried Complete job, a rebuilt job: the earlier run | `ch_jobs.run_id` <> the rows' run | removable | `Database.scala:217`; `ReindexCohort.scala:69` |
| The same job's new run, unfinished | `state` `Queued` or `Running`, `run_id` = the rows' run | **kept** | readers A, D |
| A run of another job that holds a reference to the part and has not ended | a reference whose `source_*` columns name the part, and whose own job and run are not ended | **kept**, with the reference | reader B faults `internal` when the part is gone (`IndexCheckpoints.scala:104-107`), and `internal` ends the worker's run and with it the server (2.3) |
| The same, after that run ended | the reference's run has ended | removable, with the reference | P2 |
| A publication in P0 to P3 | job `Running`, a row of `ch_staged_generations` for the job and run | **kept** | reader D; the job is `Running` until the switch's last statement (`Database.scala:884`) |
| A publication stopped by a crash or a failure, to be resumed | job `Running` with an ended lease, or `Queued` (a hold, a failure record), `run_id` = the rows' run; a staged row | **kept** | the resumed attempt reads all in phase W (`Models.scala:579-580`) and from its step in P2 (`Database.scala:815`) |
| After the switch committed | job `Complete`, no staged row, `ch_sources.published` names the run's generation | removable | one transaction sets all three (`Database.scala:867-888`); the worker reads no checkpoint after it (`Models.scala:587-594`) |
| The incremental publication of a later revision | another job (`Database.scala:237-240`), with its own run | the parent's run: removable; the new run's: **kept** until its switch | The new run embeds the windows from the parent's cut on (`Models.scala:579`, `:415-417`). The parent's pieces it writes again are read from `ch_chunks` (`PassageStorage.scala:277-285`), not from a checkpoint. |
| A job held, deferred to the large lane, or parked | `state='Queued'` | **kept** | 2.2 |
| A purged source | its jobs are deleted | gone with the job | reader I |

A staged generation needs no clause of its own: it exists for a run only while that run has not ended, or it is swept
(`PassageStorage.scala:190`) **[I]**.

### 3.3 What is given up

Today reader C spares an embedding request whenever another run of the same source and profile holds a part for
exactly the same texts in the same grouping (`IndexCheckpoints.scala:91-92`). After E1 it never does. The cost each
time is one request of at most `indexing.embeddingBatchSize` texts (1 to 16, default 16: `Core.scala:84`, `:103`) to
the local embedding server, for each part **[C]**.

| | When it would have happened | Today | After E1 | Asked of the owner? |
|---|---|---|---|---|
| a | `RetryJob` of a Complete job | no model call (`WindowReuseTest.scala:95-96`: `(0,0)`) | no annotation call; every piece of the revision is embedded again | yes: Q426, design 4.5 ("published again from its start") |
| b | A new revision that is published whole, not incrementally: `indexing.incrementalPublication` off, or the published generation is no eligible parent (`Database.scala:726-737`: no lineage version or cut, another metadata horizon, another epoch, retired, a rebuild pending) | the windows whose texts are unchanged take the earlier run's parts (`WindowReuseTest.scala:86-88`: `(2,5)`) | every piece is embedded again (the same case: `(2,17)`) | yes, as a |
| c | A run that ended without a publication (superseded while held or queued; replaced by a rebuild's run) had embedded windows that the next run meets again | the next run takes those parts | the next run embeds them again | in the question's context: "and when the run ends for good without one"; decided by the coordinator (section 1) |
| d | An incremental publication whose re-done windows hold a part with the same texts as an earlier run's | taken | embedded again | as b; rare **[I]** |

Not given up **[C]**: a run's own parts across its attempts (a reclaim, a hold, a retry of a Failed job), readers A
and D; and every reuse of annotation decisions, which E1 does not touch.

Already impossible today: 305,748 of the 639,068 parts (48 %) carry no content hash **[M 04]** and are taken by no
other run (`migrations/027_window_reuse.sql:3-4`; `IndexCheckpoints.scala:10-11`).

Size of the cost **[I]**: incremental publication is on by default (`Core.scala:80`), and 2,325 of 12,350 published
generations are later versions of a lineage **[M 05]**, so case b is the exception on production. A full
republication of everything search serves is 5.94 million pieces **[M 02]**, about 371,000 requests of 16 texts.

### 3.4 Requirements

**E1.R1. A run embeds what it publishes.** `IndexCheckpoints.embedding` (`IndexCheckpoints.scala:91-92`) builds a key
without a content hash; its input hash is unchanged. The constant `embeddingReuse` (`:82`) goes. By the port's rule
"A key without a content hash is never reused" (`IndexCheckpoints.scala:68`; `:10-11`) no store then takes
another run's embedding part and none records an embedding reference: PostgreSQL (`IndexCheckpoints.scala:158-159`),
the memory model (`MemoryPublications.scala:59`) and ClickHouse
(`storage/clickhouse/ChronicleLedger.scala:324`, `:332`) all start the lookup from the key's content hash **[C]**.
A part written from then on has `content_hash` NULL (`IndexCheckpoints.scala:118-120`).
*Tests:* `IndexCheckpointsTest`, new case "an embedding part's key carries no content hash, a decision's does".
`WindowReuseContract` (`WindowReuseTest.scala:79-143`), three cases rewritten, on every store that has their parts:
the append with incremental publication off asks for `(2,17)` and not `(2,5)`, and the retry of the Complete job for
`(0,17)` and not `(0,0)` (`:87`, `:96`); the retry after a rebuild for `(0,13)` (`:115`); the replacement asks the
embedding model (`:132`); in all three `store.references(job)` holds coordinates of stage `Annotation` only (`:88`,
`:98`, `:116`, `:135`). The numbers follow from the fixture (202 and 272 messages in windows of 64, parts of 16:
`:82-85`) **[I]**; the unit confirms them by running the cases.

**E1.R2. PostgreSQL refuses the lookup for an embedding key.** `IndexCheckpoints.reuse` raises `internal` when it is
given a key of stage `Embedding` that carries a content hash. The port's general rule is not changed, so the other
stores' code is not (rejected: a rule in `CheckpointKey`; it would change the synthetic keys and the cost table of the
ClickHouse suites, `storage/clickhouse/ClickHouseJobCostsTest.scala:31-34`, `:94`, for nothing).
*Test:* `IndexCheckpointsTest` (PostgreSQL), new case "`windowWork` for an embedding key with a content hash is an
internal fault and records no reference".

**E1.R3. Rows of the previous release keep working.** A run that holds parts stored with a content hash, and a run
that holds embedding references, resume and publish from them without an embedding request: `stored` reads by
coordinates and input hash, and `referenced` checks the content hash only when the key carries one
(`IndexCheckpoints.scala:99`, `:106-107`) **[C]**.
*Test:* new suite `EmbeddingPartRetirementTest` (PostgreSQL), case "a run stopped under the previous release's rows
resumes: it reads its own parts and its references and asks the embedding model for nothing". The rows are planted
by SQL as `IncrementalPublicationDifferentialTest.scala:531-535` plants references.

**E1.R4. What E1 removes, and nothing else.** A removal of E1 deletes removable parts (3.2) and, with each, the
references that name it. It deletes no row of stage `Annotation` of either table, no part of a run that has not
ended, no part named by a reference of a run that has not ended, and no reference whose named part stays.
*Tests:* `EmbeddingPartRetirementTest`, one case for each row of the table of 3.2, each named by its situation; each
**kept** row is a case that runs `retire(claim)` where a claim exists and a full maintenance `retire`, and then finds
every part and makes the job finish without an embedding request for them. Case "no decision and no reference of a
decision is removed": the set of `Annotation` rows of both tables is equal before and after every removal of the
suite. The cases that need no planted row are also contract cases (E1.R15).

**E1.R5. The worker removes its own run's parts after its switch.** `PostgresArchive.retire(claim)`
(`Database.scala:895-899`) removes, after its three existing parts, the removable parts of the claim's job and run,
statement after statement (E1.R8) until one removes fewer than its bound. A claim whose run has not ended removes
nothing. A failure is the caller's to log and leaves the rest to the maintenance (`Models.scala:591-594`); the
warning there says "retirement left to maintenance" (it is no longer search rows alone). Rejected: every ended run
of the claim's source, as the three existing parts are scoped. The first publication of each source after the
deployment would then remove that source's existing parts at once, unpaced, in a worker's lane (E1.R13).
A run that is in flight at the deployment and finishes under E1's release removes its own parts in the same way,
those it stored before the deployment among them.
*Tests:* `StorageMaintenanceContract` (`StorageMaintenanceTest.scala:233`), the case "the worker's retirement
completes its own source's alone" extended: after `worker.once` the job's `acceptedParts(job, Embedding)` is 0 and its
`acceptedParts(job, Annotation)` is unchanged; an ended run of another job, of the same source or of another, keeps
its parts until the maintenance's `retire`. `StoreFailureContract`: the kept state of a Complete job is `(1,0)`,
not `(1,2)` (`StoreFailureTest.scala:275`, `:406`).

**E1.R6. The maintenance removes every ended run's parts, a bounded amount a pass.** `PostgresMaintenance.retire`
(`PostgresMaintenance.scala:63-66`) runs, after its three existing parts, at most `statementsPerPass` statements of
E1.R8 over all jobs, and stops earlier when one removes fewer than its bound. It is the last work of the pass's last
step (`EpochMaintenance.scala:15`), so a failure of it keeps no other step from running.
*Tests:* `StorageMaintenanceContract`, new case beside `StorageMaintenanceTest.scala:213` "the embedding parts of a
published run that nothing removed after the switch are removed by retire; the decisions stay; a second pass changes
nothing".
`EmbeddingPartRetirementTest`, case "a pass removes at most `statementsPerPass` statements of at most
`partsPerStatement` parts and later passes remove the rest", with small bounds given to the constructor, and a case
that asserts the production values of E1.R10.

**E1.R7. Not in the switch.** No statement of E1 runs in the switch's transaction (`Database.scala:857-890`) or in
any transaction of a publication, a claim, an ingest or a retry.
*Test:* by reading; the switch's statements are held by `StagedGenerationTest`.

**E1.R8. One removal unit.** A unit is one transaction on `Database.maintenance` (`Database.scala:41-43`) of one
statement, which

1. selects at most `partsPerStatement` removable parts in the order of the index of E1.R9 and locks them, passing
   over the rows that another transaction holds (`FOR UPDATE … SKIP LOCKED`);
2. locks every reference that names one of them, again passing over the rows that another transaction holds;
3. deletes the parts of step 1 of which it locked every reference in step 2, and those references. A part one of
   whose references it could not lock is **passed over**: the statement deletes neither it nor any reference to it,
   and a later unit takes it.

It evaluates the condition of 3.2 on the statement's own snapshot and takes no lock on a job or a source (P1 makes
that sound). The foreign key is neither dropped nor deferred. A unit that fails, the foreign key's refusal included,
changes nothing, fails its caller and is not repeated in the same pass. The statement, scoped to all jobs
(`experiments/removal.sql` is this text):

```sql
WITH parts AS MATERIALIZED (
  SELECT k.job_id,k.run_id,k.window_ordinal,k.part
  FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id JOIN ch_sources s ON s.id=j.session_id
  WHERE k.stage='Embedding'
    AND (j.run_id<>k.run_id OR j.state='Complete' OR (j.state='Failed' AND j.revision<s.revision))
    AND NOT EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r LEFT JOIN ch_jobs rj ON rj.id=r.job_id
        LEFT JOIN ch_sources rs ON rs.id=rj.session_id
      WHERE r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
        AND r.source_window=k.window_ordinal AND r.source_part=k.part
        AND (rs.id IS NOT NULL AND (rj.run_id<>r.run_id OR rj.state='Complete'
          OR (rj.state='Failed' AND rj.revision<rs.revision))) IS NOT TRUE)
  ORDER BY k.job_id,k.run_id,k.window_ordinal,k.part LIMIT ? FOR UPDATE OF k SKIP LOCKED),
refs AS MATERIALIZED (
  SELECT r.job_id,r.run_id,r.window_ordinal,r.part,r.source_job,r.source_run,r.source_window,r.source_part
  FROM ch_index_checkpoint_refs r JOIN parts d ON r.source_job=d.job_id AND r.source_run=d.run_id
    AND r.source_window=d.window_ordinal AND r.source_part=d.part
  WHERE r.source_stage='Embedding' FOR UPDATE OF r SKIP LOCKED),
doomed AS MATERIALIZED (
  SELECT d.* FROM parts d WHERE NOT EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r
    WHERE r.source_job=d.job_id AND r.source_run=d.run_id AND r.source_stage='Embedding'
      AND r.source_window=d.window_ordinal AND r.source_part=d.part
      AND NOT EXISTS(SELECT 1 FROM refs x WHERE x.job_id=r.job_id AND x.run_id=r.run_id
        AND x.window_ordinal=r.window_ordinal AND x.part=r.part))),
unnamed AS (DELETE FROM ch_index_checkpoint_refs r USING refs x, doomed d
  WHERE r.job_id=x.job_id AND r.run_id=x.run_id AND r.stage='Embedding'
    AND r.window_ordinal=x.window_ordinal AND r.part=x.part
    AND x.source_job=d.job_id AND x.source_run=d.run_id
    AND x.source_window=d.window_ordinal AND x.source_part=d.part RETURNING 1),
removed AS (DELETE FROM ch_index_checkpoints k USING doomed d
  WHERE k.job_id=d.job_id AND k.run_id=d.run_id AND k.stage='Embedding'
    AND k.window_ordinal=d.window_ordinal AND k.part=d.part RETURNING 1)
SELECT (SELECT count(*) FROM removed),(SELECT count(*) FROM unnamed),
  (SELECT count(*) FROM parts)-(SELECT count(*) FROM doomed)
```

`parts` is the condition of 3.2. The part's job has its source row (the two inner joins) and its run has ended. No
reference names the part whose run has not ended, and a referrer whose job or source row is missing counts as not
ended: `rs.id IS NOT NULL AND (…)` for the source, `IS NOT TRUE` for the job. `refs` are the references the
statement could lock; `doomed` are the parts no reference to which is outside `refs`. The three numbers are the
parts removed, the references removed and the parts passed over.

`retire(claim)` adds `AND k.job_id=? AND k.run_id=?` to `parts`. The statement is one value of the code, used by both
callers and executed by the suite in a transaction of its own (E1.R21). The condition is written once in the code and
used by both callers and by the script of E1.R12. The statement passes the foreign key's check at its end, which
PostgreSQL makes after all of the statement's deletions **[X** `k1-removal-first.txt`, `k3-missing-source.txt`: parts
and the references that name them, deleted by the one statement**]**; the two statements that the first version of
this specification allowed are withdrawn.
*Tests:* the cases of E1.R4; in `EmbeddingPartRetirementTest` also:
- "a part named only by references of ended runs goes with them in one transaction";
- "a part whose row another transaction holds locked is passed over and removed by a later statement";
- "a part one of whose references another transaction holds locked is passed over with all its references, and a
  later statement removes it with them";
- "a part of a job without a source row is kept, and so is a part named by a reference of such a job: for a job
  that is Complete, one that holds another run, and one that is Failed". Six planted jobs whose `session_id` is
  NULL, which the table permits (`migrations/001.sql:11`), as in **[X** `k3-missing-source.txt`**]**;
- "the foreign key from a reference to its part is in force and not deferrable after a start and after removals"
  (read from `pg_constraint`).

**E1.R21. No statement of E1 waits for a row lock.** Every row that a unit deletes, a reference included, the same
statement has locked before with `SKIP LOCKED`; what it cannot lock it passes over (E1.R8). So no unit is in a
cycle of row locks: not with a purge, not with a worker (its run has not ended, and no unit selects its rows, 3.2),
not with another unit. That is all this requirement claims. Table locks are another matter: beside the start of
another process a unit can be ended as a deadlock's victim, or the start can (2.4).

The rule is specified against the purge of a session. A purge deletes the source's chunks, generations, jobs and
revisions in one transaction (`Auth.scala:526`); the deletion of a job cascades to its parts
(`migrations/010_index_checkpoints.sql:7`) and to its references (`migrations/027_window_reuse.sql:13`), in an
order that is PostgreSQL's and not the code's. Shown on PostgreSQL 18.7 against the purge's statements
(`experiments/purge.sql`):

| Arrival | What happens | Experiment |
|---|---|---|
| The purge first. It has deleted a reference and is stopped before it reaches the part that the reference names | the unit, under a lock timeout of 500 ms, returns at once: nothing removed, one part passed over. The purge completes | `k1-purge-first.txt` |
| The same arrival, with the statement of this specification's first version (lock the parts, then delete the references) | a deadlock; PostgreSQL ended the purge with `40P01` | `k1-earlier-form.txt` |
| The purge of another source first. It has deleted that source's jobs, a reference among them, and is stopped at its last statement | the unit returns at once and passes the part over. After the purge a later unit removes the part | `k1-purge-holds-reference.txt` |
| The unit first, its transaction kept open for 2 s | the purge waits for the unit's transaction and completes. No part, reference or job of the source is left | `k1-removal-first.txt` |

The foreign key's check at the statement's end is the one place where a unit could still wait for a row. For each
deleted part PostgreSQL looks for references that still name it and locks those it finds; where another transaction
holds one, it waits **[X** `k1-foreign-key-check.txt`**]**. A unit deletes, in the same statement, every reference
that its snapshot shows for a part it deletes. So the check finds a row only when a reference was committed after
the snapshot. E1's release records no reference to an embedding part (E1.R1); only a process of an earlier release
does (E1.R22), and then the unit fails on the foreign key and changes nothing **[X**
`k4-reference-after-snapshot.txt`**]**. **Not shown:** the check waiting because a third transaction holds such a
late reference at that moment. It needs a process of an earlier release and a purge within one statement's time,
and is outside the precondition of E1.R22. Review A reproduced it when it checked the corrections: under a lock
timeout the check ended `55P03`, and the part and the reference stayed.

A unit can still wait for a lock on a whole table, as every statement on that table does today: behind a start
(2.4), a `VACUUM FULL` (3.5), the rollback script of 027. A unit that removes fewer parts than its bound, because
it passed some over or because none are left, ends its caller's loop (E1.R5, E1.R6); the next pass takes what was
passed over.
*Tests:* `EmbeddingPartRetirementTest`, PostgreSQL only, with a second and a third connection and no trigger:
- "a unit beside a purge that holds a reference waits for nothing". Planted: source S1 with a Complete job that
  holds an embedding part; source S2 with a Complete job that holds a reference to that part. The server never
  writes such a reference: its lookup is confined to the claim's source and profile (`IndexCheckpoints.scala:145`).
  The case plants it only to arrange the locks. A second connection locks a row that the purge deletes after the
  jobs (S2's row of `ch_revisions`, `FOR UPDATE`) and keeps its transaction open. A thread runs the operation
  `Purge` of S2 on a third connection: it deletes S2's jobs, the reference with them, and waits at its last
  statement. The case waits until `pg_stat_activity` shows that backend waiting for a lock. It then runs the
  maintenance's `retire` and asserts that it returns, within a bound of seconds, while the purge still waits, and
  that the part and the reference are in place. The second connection commits; the purge ends without an error; a
  second `retire` removes the part.
- "a purge beside a unit waits for it and completes". The case executes the unit's statement in a transaction of
  its own and keeps it open. A thread runs `Purge` of the part's source; the case waits until `pg_stat_activity`
  shows it waiting, and commits. The purge ends without an error, and no job, part or reference of the source is
  left.

**E1.R9. An index over the embedding parts, and a pass that costs what there is to remove.** A migration, named for
what it does (for example `<n>_embedding_part_index.sql`), creates
`ch_index_checkpoints_embedding ON ch_index_checkpoints(job_id,run_id,window_ordinal,part) WHERE stage='Embedding'`
if it does not exist. The build reads the table's main heap, 0.37 GiB **[M 02]**, not the values: the migration of
027 built an index over the same heap at a start (`docs/operations.md:158-160`) **[C]**. By the rule of the code for
an index built inside a start (`Database.scala:64-67`: 1 GiB from a disk at 100 MB/s takes about 11 s, under the
30 s statement timeout) that is about 4 s **[I]**. It holds the table's `SHARE` lock, which blocks checkpoint writes
of another process for that time and nothing of search. The start follows the rule of migration 017
(`PostgresLifecycle.scala:60-100`): above a named bound of 1 GiB of heap a missing index refuses the start with
`migration-required` and the operator's `CREATE INDEX CONCURRENTLY IF NOT EXISTS …` command, and an invalid index
refuses it at any size. The index and the heap are looked for in the schema where the start makes its relations,
not along the search path, and the start asks twice, as it does for migration 017's index: when it begins, before
its first migration, so that a refused start has taken no table; and again immediately before the migration. The
bound is a threshold of cost, and the second ask applies the rule to what is there then: an index dropped or left
invalid, and a heap grown across the bound, between the two refuse the start at the second, and its transaction
leaves nothing (review of the search index's gate, 2026-12-05; before it the start asked once and built such an
index inline). The migration is listed in `PostgresLifecycle.start` (`PostgresLifecycle.scala:125-140`) and in
`chronicle/server/src/main/resources/META-INF/native-image/chronicle/native-image.properties:1`. It needs no rollback
script: the previous release runs with the index.
A statement of E1.R8 that removes nothing reads no checkpoint value, whatever its plan: no step of it names the
column, and a row's out-of-line value is touched only where the row is deleted. Which rows of the table's main heap it reads is the planner's choice for each of its scans (the selection of
the parts, the joins of the references, the deletion's own scan of the table), and the heap's size, 0.37 GiB
**[M 02]**, bounds each of them. The index is there for the selection of the parts: where the planner uses it for
that scan, the scan visits entries of embedding parts only. Nothing is promised of the other scans, nor of a table on
which the planner prefers the heap: in the review's experiments the selection read the heap in sequence on a table
of two rows, and on a table of 9,000 rows it used the index while the deletion's scan read the heap in sequence and
met a row of stage `Annotation`, though nothing was removed. The selection passes over kept parts again in every
statement (E1.R8 has no cursor), so while a long run of kept parts precedes the removable ones, the time of a
statement on production's distribution is measured before the removal is enabled there (operations; the counting
script gives the classes). The selection locks the rows it selects: in the review's experiment it was an index scan
that fetched each visited entry's row, where the same selection without its locks was an index-only scan, so a
read-only probe of the selection reads less than the statement does and is a lower estimate of its time.
*Tests:* `NativeResourcesTest` (the resource is listed). `EmbeddingPartRetirementTest`: "a start creates the index and
a second start changes nothing"; "a start refuses a missing index above the bound and an invalid one, naming the
command"; "a statement that removes nothing examines no more rows of `ch_index_checkpoints` than there are embedding
parts and none of its out-of-line values", in the manner of
`IncrementalPublicationDifferentialTest.scala:536-538` (`rowsExamined`).

**E1.R10. The bounds.** Two named constants: `partsPerStatement` = 256 and `statementsPerPass` = 8.
256 parts are 44.5 MB as stored, in about 5,400 pages of the TOAST relation, so a statement writes at most about
45 MB of full-page images, which is what the existing bound of a maintenance statement was measured at
("10,000 fragment candidates take ≈ 114 ms and 45 MB of WAL", `PostgresMaintenance.scala:99`) **[I from M 04]**.
Eight statements a pass are at most about 0.36 GB of WAL a minute. Before the unit lands it measures one statement on
parts of production's shape (16 vectors of 768 components as JSON text) on a cluster with `full_page_writes` on, the
one the on-demand harness makes (`scripts/upload-bounds.py:186-199`), and reports seconds and WAL bytes. It lowers
`partsPerStatement` if the statement takes more than 5 s or writes more than 64 MB.
*Test:* the case of E1.R6 that asserts the production values; the measurement is in the unit's report.

**E1.R11. What an operator sees.** A maintenance pass that removed at least one part logs one line at INFO:
`embedding parts removed parts=<n> references=<n>`. `PostgresMaintenance` gets the logger for it
(`plugins/ChroniclePlugin.scala:70`).
*Test:* `EmbeddingPartRetirementTest`, case "a pass that removed parts logs their number once, a pass that removed
none logs nothing".

**E1.R12. A read-only script that counts.** `chronicle/scripts/embedding-part-counts.sql`, in the manner of
`scripts/check-start-time-domain.sql` (one read-only transaction of one snapshot, a statement timeout and a lock
timeout, counts only, `EMBPARTS.<key>|<value>` lines, last line `EMBPARTS.result|complete`, exit 3 where its tables do
not resolve). It prints, each with its number of rows and its stored bytes (`sum(pg_column_size(value))`, which reads
no value): all embedding parts; the removable ones, split by the clause of 2.2 that ends their run (`published`,
`superseded`, `earlier_run`); the ones kept because a reference of a run that has not ended names them (`pinned`);
the ones of jobs `Queued` or `Running` (`open`); the ones of jobs `Failed` at their source's head
(`failed_at_head`); the ones of jobs without a source row (`no_source`, expected to be 0; they are kept, 2.2); and
the numbers of embedding references of ended and of other runs. It runs on the release
before E1 too, so that the numbers are known before the deployment. It is listed in
`nix/pkg/chronicle/source.nix:49-62`.
*Test:* `EmbeddingPartRetirementTest`, case "the script's classes are the server's": on the suite's fixture the
script's `removable` equals what a full `retire` then removes, and is 0 after it; every other class is unchanged.

**E1.R13. The rows that exist today.** They are removed by the maintenance pass (E1.R6), and those of a run that
is in flight at the deployment by that run's worker after its switch (E1.R5). Nothing else removes them: no script
deletes, and no start does. With the bounds of E1.R10, 639,068 parts **[M 04]** are 2,497 statements and about 312
passes. The
passes are 60 s apart, which alone is 5.2 hours; with half a second to five seconds a statement the whole takes five
to nine hours from the first pass of the first start of the release **[I]**; fewer if the script of E1.R12 shows that
some are kept. An interruption (a restart, a failed pass) loses nothing: the next pass goes on.
*Test:* the case of E1.R6 on bounds.

**E1.R14. The previous release still starts and works** on a database that E1's release has served: a missing part of
an ended run is a miss of its lookup, after which it embeds; the parts and references of runs that have not ended
are all there (E1.R4); a part stored without a content hash is never taken by it
(`migrations/027_window_reuse.sql:3-4`); `down-027` finds the part of every reference left (reader J, H) **[I]**.
This requirement is about one release after the other: E1's release is stopped, then the previous one is started.
Both at once is E1.R22.
*Test:* `WindowReuseTest.scala:370` ("down-027 copies the references of unfinished jobs …"), rewritten for E1.R1 (the
stopped run now holds references to decisions and its own embedding parts) and extended: with the embedding parts of
the ended runs removed before the script runs, and with one embedding reference planted as the previous release
wrote them, the script copies every reference it finds and the run resumes from them.

**E1.R22. No process of an earlier release works on the database beside E1's release.** This is a precondition of
the deployment, stated in the operations text (E1.R18). No gate in the code enforces it. A worker of an earlier
release still takes embedding parts across runs: it reads a candidate part without a lock and then records its
reference (`IndexCheckpoints.scala:134-150`, `:158-163`). Where the precondition is violated, two failures are
possible. Neither loses a row that a run needs:

- A removal takes the part between that worker's read and its reference. The reference fails on the foreign key
  (`23503`) and that worker's transaction changes nothing **[X** `k4-earlier-release.txt`**]**. The earlier release
  takes that for a fault of the store and records the attempt as failed (`PostgresFailures.scala:49`;
  `Models.scala:624-636`) **[C]**. Such a failure counts against the job's attempts like any other, so a job can
  end `Failed` by them (`Database.scala:912`). While the job has attempts left, its next attempt finds no part to
  take and embeds.
- That worker commits its reference after a removal's snapshot and before the removal locks the part. The removal
  fails on the foreign key and changes nothing **[X** `k4-reference-after-snapshot.txt`**]**; it fails its caller
  (E1.R8). The next pass finds the part named by a reference of a run that has not ended, and keeps it.

A reference that an earlier release committed before a removal's snapshot keeps its part by the condition (3.2).
In the team's deployment the precondition holds by how the server is run (section 9).
*Test:* by the experiments. No case of a suite can place a commit between a statement's snapshot and its first row
lock without changing the statement (the experiment adds a pause to it). The last case of E1.R8 holds the foreign
key that both failures rest on.

### 3.5 What the removal does to the table's files, and what an operator may run

All of this subsection is **[I]** from PostgreSQL's behaviour and the facts of 2.1; none of it was measured.

- **Space is made reusable, not returned.** A deleted part leaves its heap row and its TOAST rows dead until the
  table is vacuumed; after that later parts reuse the space. The files do not shrink: after E1.R13 the relation is
  still 108 GiB on disk and nearly empty.
- **WAL.** The removal changes every TOAST page that the removed parts fill, once. The first change of a page after
  a checkpoint writes the page's image (`full_page_writes = on`), so the removal of the existing rows writes about
  one image for each of those pages: about 103 GiB **before compression**, over the hours of E1.R13, at most about
  6 MB a second at the bounds of E1.R10. The vacuum that follows changes the same pages again, and writes their
  images again where a checkpoint lies between.
- **What the deployment's settings change** (2.1; the chart, not the running server). Page images are compressed
  before they are written (`wal_compression = lz4`), so what reaches the disk is less than the figures of this
  section and of 4.6 by a factor that was not measured. These pages hold values that are compressed already
  (145.9 GiB of text in 103.4 GiB **[M 04]**), so the factor is probably small here. A page that is changed again and
  again has its image written at most once in 15 minutes (`checkpoint_timeout`); that matters for the indexes of
  4.6, not for pages that a removal changes once. At 6 MB a second an interval of 15 minutes collects at most
  about 5.4 GB, below `max_wal_size`, so the removal starts no checkpoint of its own. WAL is recycled after a
  checkpoint and not kept (no archiving), so the removal's WAL does not collect on the disk.
- **Autovacuum.** No migration sets a vacuum parameter for this table (`migrations/026_staged_generations.sql:21-29`
  sets them for `ch_search_chunks` only) **[C]**. With PostgreSQL's default scale of 0.2 the TOAST relation, about 58
  million rows, is vacuumed whenever about 11.6 million of them are dead: about every 133,000 removed parts, four or
  five times during the removal.
- **To make the space reusable at once**, after the removal: `VACUUM (VERBOSE) ch_index_checkpoints;`. It takes the
  table's `SHARE UPDATE EXCLUSIVE` lock, which blocks no read and no write.
- **To return the space**, optional, an operator's, at a time the owner chooses (design 4.5):

  ```sql
  SET lock_timeout = '5s';
  VACUUM FULL ch_index_checkpoints;
  ```

  It writes a new copy of what is left (the decisions, 0.17 GiB **[M 04]**, and the parts that are kept, whose bytes
  the script of E1.R12 prints) and needs that much free disk. It holds the table's `ACCESS EXCLUSIVE` lock for the
  whole copy: seconds to a few minutes at the disk's rate. While it holds the lock every checkpoint statement waits:
  phase W and P2 of the running jobs, purge, and E1's own removals. A statement of the server that waits longer than
  its statement timeout (30 s, below the lock timeout of 35 s: `chronicle/config.example.json:6`) is cancelled; the
  worker records that as a transient failure, holds the job with back-off and does not charge the attempt
  (`PostgresFailures.scala:45`; `Models.scala:920-921`) **[C]**. Search never names the table (3.1). The
  `lock_timeout` keeps the command from waiting behind a long transaction while every checkpoint statement queues
  behind it; if it times out, it is run again.

These commands and their effects are part of the operations text of E1.R18.

### 3.6 The memory model and the ClickHouse store

**E1.R15. The memory model removes what PostgreSQL removes.** `DummyArchive` (`ArchiveContract.scala:24`) keeps a
run's accepted work in `acceptedWork` (`:141`) and the references in `MemoryPublications`
(`MemoryPublications.scala:31-34`). Its lookup starts from the key's content hash (`:59`), so E1.R1 changes nothing
there. Its `retire(c)`
(`ArchiveContract.scala:639`) also removes the claim's run's embedding slots when that run has ended, and its
maintenance `retire` (`:820`) those of every ended run, with the references that name them and never a slot named by
a reference of a run that has not ended. "Ended" is the definition of 2.2 over the model's jobs, each of which has
its source: the job is gone,
holds another run, is Complete, or is Failed below its source's head. The model has no bound a pass: each step is one
unit (`:808-810`). `acceptedParts` (`:195`) then answers what PostgreSQL's does (`PostgresAdapter.scala:281`).
*Tests:* the contract cases of E1.R4, E1.R5 and E1.R6 run on `MemoryAdapter` and `PostgresAdapter`; a case whose
rows must be planted by SQL (a reference of the previous release) is PostgreSQL's alone.

**E1.R16. ClickHouse: nothing changes, and the removal is left unbuilt on purpose.** The store compiles and its
suites pass unchanged **[I from C]**:
- its lookup starts from the key's content hash, and its write puts a row of `ch.ckhash` only for a key that carries
  one (`storage/clickhouse/ChronicleLedger.scala:195`, `:324`), so with E1.R1 a worker's embedding part is written
  without one and never taken by another run;
- E1 adds no member to a port: `retire(claim)` is unbuilt there (`storage/clickhouse/UnbuiltPorts.scala:15`) and the
  suites' adapter has no maintenance (test source `storage/clickhouse/ClickHouseAdapter.scala:440`), both waiting for
  the slice that builds publications (A3);
- its suites build their embedding keys themselves, with a content hash
  (`storage/clickhouse/ClickHouseJobCostsTest.scala:31-34`), which the port still allows; of `WindowReuseContract` only
  the case at `WindowReuseTest.scala:171` runs there, and it uses keys of stage `Annotation`.

Left unbuilt: the removal of an ended run's parts (`ch.ckpt` rows and their staged values) on ClickHouse. No job
becomes Complete there, since nothing publishes. The slice that builds `retire` there takes the rule of 3.2 from the
port's text (E1.R17).
*Test:* `test.sh clickhouse` unchanged and green.

### 3.7 Texts and tooling that change with E1

**E1.R17. The ports say what is kept.** In the documentation comments, with no change of a signature:
- `IndexCheckpoints` (`IndexCheckpoints.scala:21-33`, `:60-73`): a decision is kept as long as its job; an embedding
  part is kept while its run can present a claim and may be removed once the run has ended (the three clauses of 2.2,
  in the port's words); `windowWork` takes another run's *decision*, never an embedding part; a reference is kept as
  long as the run that holds it has not ended.
- `SessionArchive`, "Retirement" and `retire` (`Core.scala:507-511`, `:569-572`): what a switch leaves without a
  reader includes the embedding parts of the claim's run.
- `StorageMaintenance.retire` (`StorageMaintenance.scala:100-105`): it also removes the embedding parts of ended runs,
  and of those a store may remove a bounded amount a call; later calls remove the rest.
- `PostgresMaintenance` (`PostgresMaintenance.scala:7-26`) and the worker's comments at `Models.scala:554-557` and
  `:582-583`.
*Test:* by review; the cases of E1.R4 to E1.R6 hold what the texts say.

**E1.R18. The documents.** `CONTRACT.md:153`: a new run takes an earlier run's decision by reference, and embeds its
pieces itself; "a Complete job's retry" calls no annotation model and embeds again; the accepted embedding batches of
a run are removed once it has ended. `README.md:836` likewise, and the table of contract cases (`README.md:722-745`)
for the suites whose number of cases changes. `docs/operations.md`: the section "Window reuse (migration 027)"
(`:144-152`) corrected for embedding parts, and a new section for E1's release with: what the first hours after the
deployment do (E1.R13), the script of E1.R12 and when to run it (before the deployment, and after), the log line of
E1.R11, the whole of 3.5, that a rollback needs no script (E1.R14), and the precondition of E1.R22 in these words: no
process of an earlier release works on the database beside this one; with what happens where it does. The section
also says what 2.4 says of a removal's unit beside the start of another process, in the manner of the paragraph "A
start beside a serving stand-by, after the first application" (`:526-549`) and with a reference to it: the unit
joins that paragraph's list of what can still meet a start, with what each of the two leaves when it is ended.
*Test:* by review.

**E1.R19. The relevance workflow no longer asks for embedding checkpoints.** `eval/relevance/workflow_v3.py`:
`checkpoints_query` (`:513-517`) reads stage `Annotation` only, and the two requirements on embedding rows
(`:603-610`) go; the vectors of the published pieces are still checked where they are served
(`:520-528`). `eval/relevance/TRUSTED_WORKFLOW_V3.md:113` and the fakes and cases of
`eval/relevance/tests/workflow_cases_v3.py:160` and `tests/test_workflow_v3.py:226-230` follow. Rejected: requiring
that no embedding row is left; the worker's removal can be left to the next pass (E1.R5), so the check would fail
by timing.
*Test:* `test.sh eval`.

**E1.R20. The log field of a reuse that no longer happens goes.** `reusedEmbeddingParts` is removed from the two
`windows accepted` lines and its counter with it (`Models.scala:221`, `:231`, `:564-568`). The places that read the
line follow: `AnnotationContinuationTest.scala:1036`, `StoreFailureTest.scala:294`, `:406`, and the on-demand
`scripts/upload-bounds.py:2049`.
*Test:* the two suites named.

### 3.8 Existing cases that E1 changes, and how they keep their property

These cases read or count the embedding parts of a job after it completed **[C]**. Each keeps the property it holds
by observing it before the switch or from another source; none is made weaker.

| Case | What it holds | After E1 |
|---|---|---|
| `StagedGenerationTest.scala:238-262` | the stored vectors are the ones accepted under the current grouping | the oracle is what the case's embedder returned under the current grouping (`:246`), not the parts read after the job completed (`:254`) |
| `ContextWorkerRecoveryTest.scala:129-158` | no part of the other grouping remains (`:157`) | observed where the publication starts (the case's `publishProblems` hook, `:133-135`); after completion the job has no embedding part |
| `StoreFailureTest.scala:275`, `:406` | what a Complete job keeps | `(1,0)`: its decision, no embedding part |
| `OwnerIndexingJobsTest.scala:38-41` (`paid`) | counts of a job's attempts, decisions and embedding parts | the third number of a completed job is 0 |
| `WindowReuseTest.scala:79-143`, and its PostgreSQL cases at `:231`, `:264`, `:284`, `:311`, `:342`, `:370` | which work a run takes from another, with the numbers of model calls and the references recorded | E1.R1: decisions as before; no embedding part is taken, so the numbers of embedding requests and of references change |
| `IncrementalPublicationDifferentialTest.scala:526-538` | the lookup examines a bounded number of rows however many runs reference a checkpoint | the same, for a checkpoint of stage `Annotation` (`:529`) |
| `IncrementalPublicationDifferentialTest.scala:250`, `:258`, `:356`, `:448`, `:476`, `:525`, `:563` | after a retry of a Complete job the rows read as before; the compared rows include `ch.embedding` and the search rows' `embedding` (`:114`, `:120`) | the retry embeds again (3.3 a). The comparisons hold because the suite's embedder returns the same vector for the same text (`:90-93`), which the unit keeps; the comment "no model call" (`:244`) becomes "no annotation call", and `annotator.calls` stays 0 (`:248`) |

Unchanged, because its job has not ended: a corrupt part is "kept for inspection" with its window
(`ContextWorkerRecoveryTest.scala:512-519`).

The list was made by grep (`stage='Embedding'`, `acceptedParts`, `IndexingStage.Embedding` over the test sources),
not by running the suites: the unit's first run of `test.sh backend` decides what else is on it.

## 4. E2: a piece that search no longer serves keeps its text and loses its vector

### 4.1 Who writes and who reads `ch_chunks.embedding` today

**[C].** The column is `embedding vector NOT NULL` (`migrations/001.sql:13`).

| | What | Where | Which rows | When |
|---|---|---|---|---|
| W1 | P2 writes a chunk with its vector | `PassageStorage.scala:248-254` (the insert, `:251`); `Database.scala:806-811` (the dimension is checked, `:808`) | rows of the staged generation of the claim's run: its own windows' pieces, with vectors from its embedding parts (`Models.scala:502-518`); and for an incremental publication the parent's pieces it writes again under its own ids, with the parent's vectors (`Models.scala:487-500`) | P2, under the claim, the staged row locked |
| R1 | P3 copies the staged chunks into search rows | `PassageStorage.scala:327-330` (`:328`); `Database.scala:822-852` | chunks of the staged generation, by ordinal range | P3 |
| R2 | `members`: the parent's pieces of the passage open at the cut, in the windows before the cut whose metadata changed | `PassageStorage.scala:277-285`, `:306-312` (`ch.embedding::text`, `:307`, parsed at `:281`); `Database.scala:803-804` | pieces of the latest version of the parent's lineage; the parent is the source's published generation when the attempt began (`Database.scala:726-737`) | P2 of an incremental publication |
| R3 | The exact search that the suites keep as their oracle | `Search.scala:356-369` (`:368`); "No port and no caller in the server has it" (`:377-378`) | pieces of the published generations of visible sources | suites; `eval/relevance/SearchDiagnostics.scala:74-84` |
| R4 | The copy of migration 002 | `migrations/002.sql:14-18` | pieces of published generations; it selects nothing once the ledger holds row 2 (`:17`) | the first start of a database from before 002 |
| R5 | The relevance workflow | `eval/relevance/workflow_v3.py:520-528`: the chunk's vector beside its search row's, for search rows of published generations. Its fingerprints read every column of every row (`workflow_v3.py:351-360`; `run_real.py:192-208`) | as said | on demand |
| R6 | Harness scripts | `scripts/ann-budget.py:269-302` writes its own chunks and copies them into search rows; `scripts/upload-bounds.py:2040-2042` counts chunks beside search rows and `:2059` bounds an incremental publication's chunk updates and deletes | their own databases | on demand |
| D1 | Deletes of chunk rows | `Database.scala:785-786` (staged chunks that are written again); `PassageStorage.scala:203-216` (an abandoned staged generation); `PassageStorage.scala:388` (a rebuild's retirement); `Auth.scala:526` (purge) | – | – |

Other statements read a chunk's other columns and never its vector: a view's chunks (`GenerationRows.scala:60-65`), a
search hit's chunk (`Search.scala:417`), the carried metadata and the replaced tags of an incremental publication
(`PassageStorage.scala:287-304`), and the trigger that writes word lists (`ch.ordinal`, `ch.value`) **[W
`migrations/036_search_words.sql`]**. No read API answers a vector: `IndexedChunk` (`Core.scala:364`) is used by no
main source (grep). The two rollback scripts that touch chunks relabel or delete them and read no vector
(`scripts/down-026-staged-generations.sql:97-103`; `scripts/down-028-generation-lineage.sql:160-177`).

Search reads vectors from `ch_search_chunks` only (`Search.scala:324-353`; `ArchiveIndex.scala:306`, `:336`, `:339`;
the vector index, `PostgresLifecycle.scala:146`).

### 4.2 The moment a piece stops being served, and what can read its vector after it

**[C].** Search answers search rows that are pieces of their source's published generation (`Search.scala:349-350`;
`GenerationRows.scala:42-50`). A piece stops being answered at the commit of the switch that replaces its
generation or its range (`Database.scala:867-888`; `PassageStorage.scala:117-127`, `:136-184`). Its search row is
deleted afterwards, by `retire(claim)` or by the maintenance pass (2.3):

1. **A replaced generation.** A root's switch queues the generation it replaces with `payload=false`
   (`Database.scala:877-879`); `retireStep` deletes the search rows of every chunk labelled with it, 10,000 chunks a
   transaction, in the order of their ids (`PassageStorage.scala:384-395`, `:388`, `:390`).
2. **A replaced lineage.** The root's switch queues the lineage of the generation it replaces
   (`PassageStorage.scala:126`); once no generation of that lineage is published, `retireLineageStep` queues each of
   its generations that is not staged, as in 1 (`:342-352`).
3. **A superseded range.** An incremental switch queues, for each piece range of the parent's version that it
   replaces, the origin generation and the range (`PassageStorage.scala:171-174`); `retireRangeStep` deletes those
   search rows, 10,000 ordinals a transaction (`:365-371`, `:368`).
4. **An owner's rebuild.** Its publication queues every other generation of the source with `payload=true` and marks
   it retired (`ReindexCohort.scala:93-101`); `retireStep` then deletes the chunk rows themselves
   (`PassageStorage.scala:388`). Nothing of them is left for E2.

**E2's moment is the transaction of 1 or 3 that deletes the search row.**

After it nothing can select the vector **[I from C]**:
- R1 reads chunks of a staged generation. 1 and 2 pass over a staged generation (`PassageStorage.scala:385`, `:347`).
  3 names origins of segments that are valid at the parent's version, which are switched generations
  (`:34`, `:314-315`: `since IS NOT NULL`; a staged root's segments have no `since` until its switch, `:81-82`, `:120`).
- R2 reads open segments of the latest version of the parent's lineage. A range of 3 is closed by the transaction
  that queues it (`:165`, `:171-174`); what stays open of the same segment is inserted without it (`:166-170`); no
  later version opens a closed range again (`:156-177`). The generations of 1 and 2 belong to a lineage without a
  published version, and a publication continues only the published generation (`Database.scala:726-729`). While a
  claim is valid its parent stays published: one job of a source and profile works at a time (2.2), and whatever else
  publishes for the source first ends that claim (a rebuild, `ReindexCohort.scala:64-66`; a profile switch,
  `OwnerProfileSwitch.scala:59-62`; a retry, `Database.scala:217`).
- R3 and R5 read pieces of published generations.
- Nothing publishes an earlier generation again. `ch_sources.published` is written by the switch, with a staged
  generation, and by purge, with NULL (`Database.scala:882`; `Auth.scala:525`); a search row is inserted only for a
  staged generation's own chunks (R1). The retirement's comments say of that case "never by this release"
  (`PassageStorage.scala:340-341`, `:382-383`).

Consequence: after E2 an earlier generation cannot be made searchable again without embedding its texts again.

**A staged generation that is not yet published** has chunks with vectors and, until P3, without search rows; P3
needs those vectors (R1). Steady state protects it because no retirement names it (above). The one-time script
protects it by a clause of its own (E2.R10).

### 4.3 Requirements: representation and readers

**E2.R1. The column becomes nullable.** A migration, named for what it does (for example
`<n>_chunk_vector_nullable.sql`), executes `ALTER TABLE ch_chunks ALTER COLUMN embedding DROP NOT NULL` only when the
catalog shows the column `NOT NULL`, as migration 026 guards its table options
(`migrations/026_staged_generations.sql:21-29`) **[C]**. The statement changes the catalog only: no scan, no rewrite.
It needs the table's `ACCESS EXCLUSIVE` lock, and a start runs its migrations in one transaction
(`PostgresLifecycle.scala:122-177`), which holds a lock to its end.

That lock is no new wait. Every start takes it already: migration 001 executes `ALTER TABLE ch_chunks ADD COLUMN IF
NOT EXISTS ordinal …` at every start (`migrations/001.sql:16`), and PostgreSQL takes the table's lock for that
statement although the column exists. Beside a session that had read `ch_chunks` and stayed in its transaction,
the statement of migration 001 ended `55P03` at a lock timeout of 250 ms, and the guarded statement of this
requirement, the column nullable already, ended without a wait; the same `ALTER` without its guard ended `55P03`
too **[X** `k5-start-lock.txt`**]**. So a start holds
the table's lock from its first migration to the end of its transaction whatever E2 does, and the place of E2's
migration among the others shortens nothing: it stands after the migrations that exist when the unit lands, as any
new migration does. While another session holds the table (a read of another process, an operator's script), a
start waits as it does today, new readers of `ch_chunks` queue behind it, and after the statement timeout the start
fails and is made again **[I]**. The first version of this specification required that a second start does not
wait for such a session. That cannot hold while migration 001 is as it is, and migration 001 is not changed.

What the guard gives is this: one start changes the catalog, and a later start reads the catalog and executes no
`ALTER` of this column. The migration is listed as E1.R9's is. There is no rollback script: the previous release
runs with the nullable column, and `NOT NULL` cannot be restored once a vector is cleared.
*Tests:* new suite `VectorRetentionTest` (PostgreSQL): "a start makes the column nullable, and a second start
leaves it so"; "the migration's text, executed alone on a database whose column is nullable already, beside a
connection that keeps `ch_chunks` in an open read, ends without a wait under a lock timeout of 250 ms" (the catalog
check, as the experiment has it); `NativeResourcesTest`.

**E2.R2. NULL means: this piece has no search row and no vector.** No other value stands for it. P2 never writes
NULL (`PassageStorage.scala:251`; `Database.scala:808`). `ch_search_chunks.embedding` stays `NOT NULL`
(`migrations/002.sql:10`), and no statement of E2 updates a row of `ch_search_chunks` (the word-search campaign's
constraint: an update there makes new entries in its vector index and its text index **[W** spec `:400-401`**]**).

**E2.R3. The invariant I1.** A chunk has a vector when it has a search row, or its generation has a row in
`ch_staged_generations`, or a source's published generation holds it (as E2.R18 defines "holds": as that
generation's own chunk, or through a piece segment of its lineage that is valid at its version, whichever source
the chunk's generation, the segment's lineage or the `published` pointer is of). In every state the server
produces, the third implies the first: P3 writes the search row of every staged chunk before the switch
(`Database.scala:716-717`), and a retirement names only what a switch replaced (4.2) **[I]**. That sentence is of
the server's writers. The units and the script no longer rest on it: each evaluates the rule of E2.R18 in the
statement that erases, so a retirement that names something else (a row queued by a fault, by hand or by a later
writer) erases nothing that I1 needs.
*Test:* a helper that counts the rows that break I1, computed from every source's `published` pointer and from what
a view of the generation it names reads (`GenerationRows.members`), with that generation's own chunks. It is
asserted to be 0 at the end of every case of
`VectorRetentionTest` and of the script's suite, and after every publication of
`IncrementalPublicationDifferentialTest`, with one exception: the case of E2.R4 that plants a published piece
without a vector asserts that the helper counts exactly that one row. That case is also the one that shows that the
helper sees a break.

**E2.R4. `members` and a piece without a vector.** `PassageStorage.members` (`PassageStorage.scala:277-285`) parses
the vector's text and would end in a null dereference on NULL (`:281`). After E2, when a selected piece has no
vector, it reads the source's published generation in the same transaction. If that is no longer the parent, the
attempt fails with a `DomainError` of code `stale-claim`, as it does today when the parent is no longer its
lineage's latest version (`:47-49`): the failure is recorded against the attempt and the next attempt chooses its
parent again (`PublicationRules.scala:52-54`). If the parent is still published, it is the fault `internal` "a
published piece has no vector": I1 is broken, and the worker's run ends (2.3).
*Tests:* `VectorRetentionTest`: "an incremental publication whose parent was replaced and cleared fails
`stale-claim` at its publication stage and its next attempt publishes"; "a published parent's piece without a vector
is an internal fault". Both plant the NULL by SQL. The first leaves I1 whole (the parent is neither published nor
served); the second breaks it on purpose, and is the exception of E2.R3.

**E2.R5. Every other reader is unchanged.**

| Statement | Rows it reads | With E2 |
|---|---|---|
| R1, `PassageStorage.scala:328` | a staged generation's chunks | never NULL (I1). If one were, the insert fails on `ch_search_chunks.embedding NOT NULL` and the attempt with it: nothing wrong is published |
| R3, `Search.scala:368`; `SearchDiagnostics.scala:75`, `:80-83` | published pieces | never NULL (I1) |
| R4, `migrations/002.sql:14-18` | published pieces, once | never NULL (I1) |
| R5, `workflow_v3.py:523-528` | chunks of search rows of published generations | never NULL (I1) |
| R5, the fingerprints | every row, every column | a cleared vector is a JSON null. A fingerprint changes when a retirement runs between two readings, as it does today for the search rows the retirement deletes; no step of the workflow changes |
| Tests that read `embedding` of a chunk | varies | a case that reads the vector of a piece that is no longer served expects NULL; candidates by grep: `GenerationLineageTest.scala:83` |

Nothing in `Search.scala`, `ArchiveIndex.scala` or the shared `CandidateSql` changes.
*Test:* the existing suites of search and of publication stay green; `test.sh eval`.

### 4.4 Requirements: new retirements

**E2.R18. One rule for every erasure.** A unit of E2.R6 or E2.R7, or a statement of the script (E2.R11), erases the
vector of a chunk only where, on the snapshot of the statement that erases it,

1. its generation has no row in `ch_staged_generations`, and
2. no source's published generation **holds** it: neither as that generation's own chunk, nor through a piece
   segment of that generation's lineage that is valid at its version (`since <= version`, `until` NULL or
   `> version`, the chunk's ordinal inside `[lo, hi)`).

2 is evaluated as the readers reach a piece: from the `published` pointers of `ch_sources` to their generations,
then to each one's own chunks and to the segments of its lineage (R3 of 4.1; `GenerationRows.scala:33-43`). It
assumes nothing of the source that the chunk's generation belongs to, of the source that a segment's origin belongs
to, or of the source whose `published` names a generation. The schema promises none of the three: a segment's
`lineage` and `origin` are two references to `ch_generations` with no condition between them
(`migrations/028_generation_lineage.sql:21-33`), and `ch_sources.published` is a `uuid` without a foreign key
(`migrations/001.sql:8`) **[C]**. The rule stands here, before the statements that carry it; the script's clauses 3
and 4 (E2.R10) are its 1 and 2.

**A unit changes nothing of a chunk that fails 1 or 2.** It does not lock the chunk, and the chunk keeps its search
row as well as its vector. Such a chunk counts as passed over (E2.R17), so its retirement stays queued. The unit
returns the number of such chunks beside the number passed over, and the pass that ran the unit writes one warning
line for the retirement, with its key and that number, ids and counts only:

```
search row retirement left queued: it names chunks that a staged or a published generation holds generation=<id> chunks=<n>
search row retirement left queued: it names chunks that a staged or a published generation holds origin=<id> pieceLo=<lo> pieceHi=<hi> chunks=<n>
```

The maintenance's `retire` writes the line as it is, at every pass that meets the retirement; the worker's
`retire(claim)` adds ` jobId=<id>`. The pass goes on to its other retirements, and it does not fail. `<n>` is the
number of such chunks in the unit that met them: the call ends at that unit (E2.R17), so it is not the number of
such chunks in the whole generation or range. A queued retirement that names what a staged or a published
generation holds is an internal fault of whatever queued it: no writer of this release queues one (4.2). The unit's
part is to erase nothing for it and to make it visible; the operations text says what an operator does (E2.R15).

*The snapshot.* The rule is evaluated on the snapshot of the statement that erases, and nothing fences what comes
after it: neither the script's lock on `ch_chunks` nor `SKIP LOCKED` keeps another transaction from staging or
publishing while the statement runs. It rests on the writers alone: none of the server stages or publishes a chunk
that a snapshot found neither staged nor held **[I from C]**. A generation is staged only by the transaction that
creates it, under a new id (`PassageStorage.scala:78-95`; `Database.scala:746-758`). `ch_sources.published` is set to
a generation only by the switch, and only to the one whose staged row the same transaction deletes
(`Database.scala:870-871`, `:882`; a purge sets it to NULL, `Auth.scala:525`). A root's switch makes valid the segment
rows that its staging wrote, whose origin is the root itself (`PassageStorage.scala:81-82`, `:120`). The switch of a
version is not made unless its parent is its source's published generation (`PublicationRules.scala:60-62`;
`Database.scala:861-865`) and its lineage's latest version (`PassageStorage.scala:47-49`, `:140`); of segment rows it
closes those open at that version, and it writes their parts outside its own ranges, with their origin, and its own
ranges, with itself as the origin, and no other row (`PassageStorage.scala:156-177`). So whatever a generation holds
of an earlier one when it is published, its parent held, and the parent was published then; with 4.2 (one job of a
source and profile works at a time, and nothing publishes an earlier generation again) a chunk that is staged or held
after a snapshot was staged or held on it. This is P4 (4.5) without its clause of the search row, and it holds for the
units by the same statements. A change of these tables by hand, or by a writer that does not keep these statements,
between a statement's snapshot and its commit is not fenced: that is the limit of the rule.

*Basis* **[X** the first review of unit E2, `review-1.md` of its evidence**]**. The review reproduced two states that
the schema admits and no writer of the tree produces, on PostgreSQL 18.7 with `experiments/fixture-real-k2.sql`:

| | The state | What the unit's first form did |
|---|---|---|
| 1 | a second source whose published lineage has an open piece segment over `[1, 4)` of a replaced origin, whose search rows are gone | the script's fourth clause began at the source of the chunk's own generation. The preflight printed `to_clear\|3` and `published_without_search_row\|0`; the apply cleared the three vectors that the exact search reads through that segment (published members and their vectors: `3\|3`, then `3\|0`) |
| 2 | a row of `ch_search_retirements` for `[1, 4)` of a published generation, inserted by hand | the range unit deleted the search row of a published piece and cleared its vector (pieces, vectors, search rows: `1\|1\|1`, then `1\|0\|0`): I1 broken. The generation unit's guard asks whether the generation itself is published, not whether a published descendant holds its pieces |

Before E2 the same units deleted the search rows that such a row names. E2 added the loss of the vector, which
nothing restores, on an archive that holds the rows of many earlier releases.

*Alternatives rejected.* To trust the queue as before E2, and correct the script alone: the queue is written by two
switches today, the unit that embeds again will queue every generation of the archive through new code, and the
statement that erases is the one place that every such writer passes. A refusal by the script alone, when its
preflight finds a segment or a pointer that crosses sources: it would stop the whole removal for a state in which
nearly every chunk is still clearable, and it would leave the units as they were.

*Cost* (E2.R8): the rule reads `ch_sources` once for each of its two parts and the segments of the statement's
generation through `ch_lineage_segments_origin`; 2.5 ms of a unit and of a statement of the script, and no
write-ahead log. No index on `ch_sources.published` is needed while a source is a row: 12,350 rows are read in
0.5 ms.

*Table locks.* The rule adds `ACCESS SHARE` locks to a unit's second statement: on `ch_generations` and
`ch_lineage_segments`, and in a range's unit on `ch_sources` and `ch_staged_generations` as well, which a
generation's unit holds from its first statement. The statement asks for all of them after `ch_chunks`, and a start
takes `ch_chunks` before any of them (`experiments/start-table-locks.txt`). So a unit that has `ch_chunks` meets a
start that waits for that table and holds none of the others, and a unit that waits for `ch_chunks` has not asked
for them: the cycles of 2.4 are those of the statements before the rule, no more and no fewer. Run on the statements
as shipped **[X** unit E2, `r18/experiments/units-start-beside.txt` of its evidence**]**: a range's unit beside a
start held after migration 001 waited for `ch_chunks`, holding its range's table alone, and went on when the start
had committed; a generation's unit there was in the cycle that 2.4 describes, and PostgreSQL ended one of the two. A
transaction of the script's apply asks for `ch_chunks` before its statement for the same reason (E2.R11, E2.R12).
*Tests:* `VectorRetentionTest`: "the first state of the review: of a replaced generation's chunks that another
source's published generation holds through an open piece segment, the unit of the generation's retirement changes
nothing; it retires the other chunks of its batch, the retirement stays queued, and each pass that runs the unit
says so in one line, the worker's retirement with its job; once no generation holds them, the next pass retires
them"; "a unit locks neither a chunk that it keeps nor that chunk's search row"; "the second state of the review: a
range queued for pieces of a published generation changes no row of them, stays queued, and the pass names it"; "a
retirement queued for a generation whose pieces a published descendant holds changes nothing of those pieces and
retires the generation's other chunks"; "a range queued for chunks of a staged generation changes nothing of them,
and the stopped publication, resumed, switches"; "of each part of the rule a class of chunks whose answer that part
decides, each named by a queued retirement" (segments closed before, at and after the published version, of a
later version, of another kind, of another lineage; a published generation without a lineage; an origin of another
source; a generation that another source publishes). `ClearUnservedVectorsTest`: the same classes without their
search rows and with a staged generation, "the preflight's counts and the chunks that an apply clears are those
that the invariant's helper computes from what the published generations hold"; "the first state of the review:
such chunks are not counted as to clear, and an apply clears none of them". The helper of E2.R3 is the oracle of
both suites and starts from the `published` pointers alone.

**E2.R6. A replaced generation.** In `retireStep`, for a retirement without `payload`
(`PassageStorage.scala:384-395`), a unit works on the next `vectorRowsPerStatement` chunks of the generation after
its cursor. In one statement, in the unit's one transaction, it

1. finds the chunks of that batch that still have a vector or a search row (`todo`), and of them those that the rule
   of E2.R18 holds back (`kept`: the generation is staged, or a source's published generation holds the chunk);
2. locks the chunks of `todo` that are not kept, passing over the rows that another transaction holds
   (`FOR NO KEY UPDATE … SKIP LOCKED`);
3. locks the search rows of the chunks it locked, passing over the rows that another transaction holds
   (`FOR UPDATE … SKIP LOCKED`);
4. deletes the search rows it locked, and sets `embedding` to NULL for each chunk it locked that then has no search
   row: its search row is one of those the statement deletes, or it had none.

A chunk of step 1 that the statement kept, or could not lock, or whose search row it could not lock, is **passed
over**: it keeps its search row and its vector, and E2.R17 says how the retirement comes back to it. The batch is
the unit's chunks, not the search rows it found: a chunk whose search row a unit of an earlier release deleted is
cleared too, because a call starts from the generation's first chunk (`:223-229`). A chunk that has neither a vector
nor a search row is not locked and not written. The `payload` branch is unchanged. The unit's first statement keeps
its guard: a generation that is itself published or staged is not retired, its retirement's row goes, and no row of
it changes (`:385`). The rule in the statement adds what that guard does not ask: whether a published generation of
the same or of another lineage or source holds pieces of this one through a segment, as a published descendant
holds its parent's pieces. The statement:

```sql
WITH batch AS MATERIALIZED (SELECT id FROM ch_chunks WHERE generation=? AND id>? ORDER BY id LIMIT <bound>),
  todo AS MATERIALIZED (SELECT ch.id,ch.ordinal FROM ch_chunks ch JOIN batch b ON b.id=ch.id
    WHERE ch.embedding IS NOT NULL OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id)),
  holding AS MATERIALIZED (SELECT m.lo,m.hi FROM ch_sources s JOIN ch_generations p ON p.id=s.published
      JOIN ch_lineage_segments m ON m.lineage=p.lineage AND m.kind='piece' AND m.since<=p.lineage_version
        AND (m.until IS NULL OR m.until>p.lineage_version)
    WHERE m.origin=?),
  kept AS MATERIALIZED (SELECT t.id FROM todo t
    WHERE EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=?)
      OR EXISTS(SELECT 1 FROM ch_sources s WHERE s.published=?)
      OR EXISTS(SELECT 1 FROM holding h WHERE t.ordinal>=h.lo AND t.ordinal<h.hi)),
  held AS MATERIALIZED (SELECT ch.id FROM ch_chunks ch JOIN todo t ON t.id=ch.id
    WHERE NOT EXISTS(SELECT 1 FROM kept k WHERE k.id=ch.id) FOR NO KEY UPDATE OF ch SKIP LOCKED),
  taken AS MATERIALIZED (SELECT s.id FROM ch_search_chunks s JOIN held h ON h.id=s.id
    FOR UPDATE OF s SKIP LOCKED),
  free AS MATERIALIZED (SELECT h.id FROM held h WHERE EXISTS(SELECT 1 FROM taken t WHERE t.id=h.id)
    OR NOT EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=h.id)),
  deleted AS (DELETE FROM ch_search_chunks s USING taken t WHERE s.id=t.id),
  cleared AS (UPDATE ch_chunks ch SET embedding=NULL FROM free f WHERE ch.id=f.id AND ch.embedding IS NOT NULL)
SELECT (SELECT id FROM batch ORDER BY id DESC LIMIT 1),
  (SELECT count(*) FROM todo)-(SELECT count(*) FROM free),(SELECT count(*) FROM kept)
```

The three values are the batch's last chunk, as today, the number of chunks passed over, and the number of those
that the rule kept (E2.R18). The three parameters after the batch's two are the unit's generation again: every
chunk of `todo` is of it. So `holding` are the ordinals `[lo, hi)` of that one generation that published generations
hold through segments, and the three conditions of `kept` are the rule's: the generation is staged; a source's
`published` names it, and its chunks are that published generation's own; a published generation holds the chunk
through a segment. `holding` to `cleared` are written once in the code and used by this unit and by the unit of
E2.R7. `experiments/unit.sql` holds the statement as it was before E2.R18, without `holding` and `kept` and with
the unit's other statements: the experiments of E2.R17 ran that form. The two CTEs read three tables that a unit
does not write and take rows out of `held`; the cases of E2.R17 run the statement as it is.
*Tests:* `VectorRetentionTest`: "a root replaces a generation: after `retire` no chunk of the replaced generation
has a search row or a vector, and its id, generation, value, document and ordinal are what they were; every chunk of
the published generation has the vector of its search row"; "a root replaces a lineage of three versions: the chunks
of every origin lose their vectors"; "a retirement interrupted between two units: the chunks of the finished units
have neither search row nor vector, the others have both; continued, none has either"; "a retirement that the
previous release began (search rows gone, vectors there, the retirement still queued) is finished: every chunk of
the generation is cleared"; "a call on a generation whose chunks are done locks no row": the retirement of a
finished generation is queued again by SQL, and after `retire` the `xmax` of each of its chunks is what it was.

**E2.R7. A superseded range.** In `retireRangeStep` (`PassageStorage.scala:365-371`) a unit works on the origin's
chunks of the ordinals `[lo, until)`, as today. Its statement is that of E2.R6 from `holding` on, with `todo` chosen
by ordinal and the origin in the place of the unit's generation (`experiments/range-unit.sql` holds the form before
E2.R18, as `unit.sql` does):

```sql
WITH todo AS MATERIALIZED (SELECT ch.id,ch.ordinal FROM ch_chunks ch
    WHERE ch.generation=? AND ch.ordinal>=? AND ch.ordinal<?
      AND (ch.embedding IS NOT NULL OR EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=ch.id))),
  holding AS …, kept AS …, held AS …, taken AS …, free AS …, deleted AS …, cleared AS …
SELECT (SELECT count(*) FROM todo)-(SELECT count(*) FROM free),(SELECT count(*) FROM kept)
```

A unit that passed over nothing shrinks or deletes the range's row as today (`PassageStorage.scala:369-370`). A
range has no guard of its own (its first statement locks the range's row and reads its end). The rule of E2.R18 in
the statement is all that keeps a range which names pieces of a staged generation, or pieces that a published
generation holds, from erasing them.
*Tests:* `VectorRetentionTest`: "an incremental version: the parent's pieces it supersedes lose their vectors with
their search rows; the pieces it keeps of the parent keep both; the pieces it wrote again carry the parent's
vectors"; `IncrementalPublicationDifferentialTest` stays green (an incremental publication still reads as a root of
the same revision), with the helper of E2.R3.

**E2.R17. A unit of E2 waits for no row lock while it holds one, and a retirement comes back to what a unit passed
over.**

*The locks.* A unit's first statement locks the retirement's own row and waits for it, as today
(`PassageStorage.scala:366`, `:385`); the unit holds no row then. After that, every other row the unit deletes or
updates the same statement has locked before with `SKIP LOCKED` (E2.R6, E2.R7). The word list of a deleted search
row goes with it by the foreign key of `ch_search_words` (`migrations/036_search_words.sql:49`). No statement locks
a stored word list except by deleting its search row: the lists are only inserted
(`scripts/build-036-search-words.sql:26`; `PostgresLifecycle.scala:93`; the trigger at
`migrations/036_search_words.sql:67`). Nothing but the word lists refers to a search row. An update of `embedding`
changes no key, so it touches neither of the two tables that refer to a chunk (`migrations/002.sql:4`;
`migrations/008_problem_passages.sql:32`). No trigger fires on a statement of a unit (grep of `CREATE TRIGGER` over
`migrations/`) **[C]**. So a unit that holds a row lock waits for no row lock, and no unit is in a cycle of row
locks: not with a purge, not with the script, not with another unit. That is all this requirement claims of locks.
Table locks are another matter: a unit holds its retirement's row and the tables of its first statement while it
asks for those of its second, as today's unit does, and beside the start of another process it can be ended as a
deadlock's victim, or the start can (2.4).

The rule is specified, as E1.R21 is, against the purge of a session (`Auth.scala:526`). A purge deletes the
source's chunks, and their deletion cascades to their search rows (`migrations/002.sql:4`); then the source's
generations, whose deletion cascades to the rows of their retirements
(`migrations/026_staged_generations.sql:19`; `migrations/028_generation_lineage.sql:66`). The unit of this
specification's first version deleted search rows and then updated their chunks: the opposite order. Today's units
only delete search rows, so that deadlock would have been new with E2. Shown on PostgreSQL 18.7:

| Arrival | What happens | Experiment |
|---|---|---|
| The first version's unit first, the purge between its two statements | a deadlock; PostgreSQL ended the unit with `40P01` | `k2-earlier-form.txt` |
| The purge first, stopped inside the cascade of its first deletion: it holds every chunk | the unit, under a lock timeout of 500 ms, returns at once: every chunk passed over, nothing changed, the retirement's row kept. The purge completes | `k2-purge-first.txt` |
| The unit first, its transaction kept open for 2 s | the purge waits for the unit and completes; nothing of the source is left. The call's next unit finds no retirement row and ends | `k2-unit-first.txt` |
| The purge first, stopped at its last statement: it has deleted the retirement's row | the unit's first statement waits for that row, holding nothing (`55P03` under a lock timeout); without a timeout it waits for the purge's end, finds no row and ends | `k2-queue-row-wait.txt` |

*What is passed over.* A chunk is passed over when another transaction holds it or its search row: a purge; the
script of E2.R11; a unit of another retirement that covers the same chunk (a range of a generation whose lineage is
replaced meanwhile); the build of the word lists, whose inserts hold search rows
(`scripts/build-036-search-words.sql`). A unit that passed over at least one chunk commits what it did for the
other chunks, leaves the retirement's row as it found it (a generation's row is not deleted; a range's row is
neither shrunk nor deleted) and ends the call: `retire` and `retireRange` (`PassageStorage.scala:223-226`,
`:359-362`) stop their loops. Whether a step tells its loop so with the value that today means "done" or with one
of its own is the unit's choice: this fixes what happens, and `PassageStorage` is no port. The next call for that
retirement, by the worker's next retirement of the source or by the next maintenance pass 60 s later, starts from
the retirement's row again: a generation from its first chunk,
a range from its `piece_lo`. What it finds:

- the holder was a purge that committed: the chunks are gone, and the retirement's row with them;
- the holder committed something else, or rolled back: the chunk is there, with its search row and its vector or
  cleared by the script, and the call takes it or has nothing to do for it.

A chunk that the rule of E2.R18 keeps is passed over as well, and for as long as the rule keeps it. Every call ends
at the unit that meets it, so what lies behind that unit (the generation's chunks after its batch, in the order of
their ids; the range's ordinals after its own) is not reached until the retirement is repaired. That is the end
which such a retirement is meant to have: it names what it must not, nothing of that is erased, and every pass
names it (E2.R18).

So a generation's retirement row is deleted only by a call that walked every chunk of the generation and passed
over none. A range's row shrinks only over ordinals whose unit passed over none, and is deleted when no ordinal is
left. Nothing gives a chunk of a replaced generation or of a superseded range a search
row or a vector again (P4), so when the row is gone, no chunk of it has either **[I]**. I1 holds at every point: a
unit clears a vector only in the statement that deletes the chunk's search row or finds none. After the first call
and after the second no chunk has a search row without a vector, and the second call ends the retirement **[X**
`k2-passed-over-rollback.txt`, `k2-search-row-held.txt`, `k2-range-unit.txt`**]**.

The cost of coming back is a walk over the chunks that are done. It reads their rows and locks and writes none
(E2.R6). Measured on the cluster of E2.R8: a walk over 1,250 done chunks took 15 to 50 ms. The first walk after
their unit also wrote 7 to 13 MB of write-ahead log, although it wrote no row: page images of the pages on which it
set hint bits (the cluster has data checksums, as the repository's PostgreSQL policy has). Every later walk wrote
100 to 350 bytes. A retirement that E2.R18 leaves queued costs each pass that walk and the one unit that meets the
kept chunks, which read and wrote nothing more (20 ms and 152 bytes for a unit that keeps 490 of its 1,250 chunks).
*Tests:* `VectorRetentionTest`, with a second and a third connection and no trigger:
- "a unit beside a purge that holds its chunks waits for nothing". A replaced generation whose retirement is queued
  and not begun. A second connection locks the search row of one of its chunks (`FOR KEY SHARE`) and keeps its
  transaction open. A thread runs the operation `Purge` of the source on a third connection: its first deletion
  deletes every chunk of the source and waits, inside its cascade, for that search row. The case waits until
  `pg_stat_activity` shows that backend waiting for a lock. It then runs the maintenance's `retire` and asserts
  that it returns, within a bound of seconds, while the purge still waits; that no search row and no vector
  changed; and that the retirement's row is there. The second connection commits; the purge ends without an error;
  nothing of the source is left.
- "a purge beside a unit waits for it and completes". The case executes a unit's statements in a transaction of
  its own (the lock of the retirement's row, then the statement of E2.R6) and keeps it open. A thread runs `Purge`;
  the case waits until `pg_stat_activity` shows it waiting, and commits. The purge ends without an error and
  nothing of the source is left.
- "a chunk that another transaction holds is passed over and taken by the next call". A second connection locks
  one chunk of a replaced generation (`FOR UPDATE`). After `retire` every other chunk has neither search row nor
  vector, the held one has both, the retirement's row is there, and the helper of E2.R3 counts 0. The second
  connection rolls back. After `retire` again no chunk has either and the retirement's row is gone. The same with
  the chunk's search row held (`FOR KEY SHARE`, then a commit), and the same for a superseded range, whose row is
  unchanged after the first call.

**E2.R8. The bound of a unit that clears vectors.** A named constant `vectorRowsPerStatement` = 1,250 bounds the
chunks of a unit of E2.R6 and the ordinals of a unit of E2.R7. The derivation below computed 2,500; the measurement
that this requirement asks for lowered it (after the table). Every other use of `PassageStorage.rowsPerStatement`
(10,000, `PassageStorage.scala:29`) is unchanged. Derivation **[I from M 02, M 03]**, counting one page image for
each page that a unit changes for the first time after a checkpoint; the row locks of E2.R6 add two small records
a row, about 0.3 MB a unit, on pages that the unit changes anyway:

| A unit of | Search rows | `ch_chunks` | About |
|---|---|---|---|
| today, 10,000 rows | 860 heap pages, 6,800 TOAST pages | – | 63 MB |
| E2, 2,500 rows | a quarter of that, 16 MB | 360 heap pages left and 360 written; 940 to 2,030 TOAST pages; up to 2,500 leaf pages of `ch_chunks_pkey`; about 100 pages of the two other indexes; 4 MB of records | 55 to 64 MB |
| E2, 10,000 rows | as today | four times the line above | 220 to 250 MB |

A unit's keys are spread over the whole primary key because a piece's id is a name-based UUID
(`ProblemPassages.scala:275`, `:511`) **[C]**. Before the unit lands it measures one unit of 2,500 rows on rows of
production's shape (a vector of 768 components, a value and a word list of the measured sizes), on the cluster of
E1.R10, and reports seconds and WAL bytes; it lowers the bound if a unit takes more than 5 s or writes more than
96 MB.

*The measurement* **[X** unit E2: `measurement/README.md` of its evidence, with the scripts and every output**]**,
on PostgreSQL 18.7 with full-page writes, data checksums and no WAL compression, 17.5 million chunks and 6 million
search rows with their word lists, the measured chunks of production's average stored sizes; each unit through
`retireStep` or `retireRangeStep` in a transaction of `Database.maintenance`, right after a checkpoint. A unit of
2,500 chunks that are a whole generation wrote 63 MB in 0.4 s, as derived. A unit of 2,500 chunks of a generation of
50,000 wrote 97 to 106 MB: above the limit. The derivation had counted chunks that lie together. A unit takes a
generation's chunks in the order of their ids, and in a generation much larger than a unit each chunk of the unit
then lies on pages of its own in every relation the unit changes (the heaps and the TOAST relations of both tables,
the word lists, the indexes). So the bound is 1,250:

| A unit of 1,250 chunks | WAL of a unit, MB | A unit, ms |
|---|---|---|
| that are a whole generation | 31 to 32 | 140 to 170 |
| of a generation of 10,000 | 40 to 50 | 130 to 280 |
| of a generation of 50,000 | 55 to 60 | 170 to 250 |
| of a range of 5,000 ordinals | 31 to 32 | 125 to 150 |

The upper ends are of the first units of a generation. The second measurement had the rule of E2.R18 in the
statement and gave the same amounts (of a generation of 50,000: 58.4, 57.8, 56.3 and 55.2 MB, 170 to 250 ms). The
rule's two CTEs took 2.5 ms of a unit: `ch_sources` (12,350 rows) read twice, and the segments of the unit's
generation through `ch_lineage_segments_origin`. They wrote no log: no record of a unit was of `ch_sources`,
`ch_generations` or `ch_lineage_segments`. On production's own rows a unit of a large generation is estimated at 73
to 77 MB: the search rows' heap is denser on the measurement cluster, and its word lists are half of production's
size. The script's default `batch_rows` stays 2,500 (E2.R11): its statements take a generation's chunks in the order
in which they lie, and a statement of 2,500 chunks of production's sizes wrote 34 to 50 MB, in 0.2 to 0.5 s in a
generation of up to 50,000 chunks and in up to 1.7 s in one of 100,000 (E2.R11). Of narrow rows spread over the
table a statement wrote 35 to 62 MB: the page of each row and the page that takes its new version.

*What the bound is.* A generation's unit takes at most 1,250 chunks: its batch is a `LIMIT` on rows. A range's unit
takes at most 1,250 consecutive ordinals of its origin, which is as many chunks while the origin's ordinals are
unique. The writers keep them unique within a generation **[C]**: a piece's ordinal is a counter that goes up by one
for each piece (`ProblemPassages.scala:224`), and the line before it gives the chunk its id, the name-based UUID of
its run and that ordinal (`:223`, `:511`; of a piece that a version writes again, `Models.scala:497`). The row is
written with both (`Models.scala:517`; `PassageStorage.scala:251`, the one `INSERT INTO ch_chunks`), a generation is
staged for one run (`PassageStorage.scala:78-95`; `migrations/026_staged_generations.sql:11-17`), and `ch_chunks.id`
is the primary key (`migrations/001.sql:13`). So two chunks of one generation at one ordinal would have one id. The
releases before the streamed publication gave a publication's chunks their positions in its list
(`chunks.zipWithIndex`: `Database.scala:148` at commit `afe87354e`, `:322` before commit `4a4602c83`). The schema does
not enforce it: `ch_chunks_order` is not unique (`migrations/001.sql:17`), and `migrations/001.sql:16` gives the
ordinal 0 to every chunk of a table that lacks the column. No form of that file in the repository creates such a table
(its first commit has the column). On the team's database on 2026-12-05 no generation had two chunks at ordinal 0:
30,502 generations have a chunk there, each of them one (the coordinator's reading at 14:51 UTC, read-only, counts;
reading 38 of the campaign's production readings). The other ordinals were not read there: that they are unique is by
the writers' code above. The range's unit follows the code's own convention: the removal of an abandoned staged
generation bounds itself by an interval of ordinals (`PassageStorage.scala:210`), and so did the range's unit before
E2 (`:368`). Where an origin's ordinals are not unique, a range's unit takes more chunks than the units measured
above. It runs under the statement timeout of the server's connections (30 s, `config.example.json:6`). A unit that
exceeds it is rolled back and leaves its range as it was, queued, and the maintenance pass that ran it ends there, as
at any step that fails, so the steps after it wait for as long as it fails (`EpochMaintenance.scala:11-13`). The rule
of E2.R18 decides every chunk of a unit, whatever their number **[X** the second review of unit E2, `review-2.md` of
its evidence**]**: with 1,250 more chunks at one ordinal of a published generation, a unit passed over and kept all
1,251 and changed none. So the consequence is a larger transaction, or a retirement that fails until it is looked at,
and never the erasure of something held; no guard and no `LIMIT` is added for a state that no writer produces.
*Tests:* `VectorRetentionTest`: "a unit clears at most `vectorRowsPerStatement` chunks" (a generation of one more
than the bound needs two units) and a case that asserts the production value.

**E2.R9. Nothing else of a cleared piece changes, and no read of content changes.** A unit of E2 writes only
`ch_chunks.embedding`. A view of an earlier generation or version reads the chunks, passages and spans it read
before (`GenerationRows.scala:33-37`, `:60-65`): the maintenance's guarantees "Invisible to the readers of the
archive's content" and "It never removes committed content" hold as written (`StorageMaintenance.scala:12-16`,
`:35-38`) **[C]**.
*Tests:* the first case of E2.R6; `StorageMaintenanceContract`, the cases at `StorageMaintenanceTest.scala:110` and
`:213` stay green on both stores.

### 4.5 Requirements: the rows that exist today

**E2.R10. A chunk is clearable** when all four hold, on the snapshot of the statement that clears it:

1. it has a generation and a vector (`generation IS NOT NULL`, `embedding IS NOT NULL`);
2. no row of `ch_search_chunks` has its `id`;
3. no row of `ch_staged_generations` has its `generation` (the row of an abandoned staged generation counts: it is
   there until that generation's chunks are deleted, `PassageStorage.scala:203-216`);
4. no source's published generation holds it (E2.R18): for no source `s` and its published generation `p`
   (`p.id = s.published`) is `p.id` the chunk's generation, and for none has a row of `ch_lineage_segments`
   `lineage=p.lineage`, `origin` = the chunk's generation, `kind='piece'`, `since<=p.lineage_version`,
   `until IS NULL OR until>p.lineage_version` and `lo<=ordinal<hi`. The two parts are those of
   `GenerationRows.piece` (`GenerationRows.scala:42-43`), asked of every `published` pointer and not of the pointer
   of the chunk's own source.

2 is the owner's "no longer serves". 3 and 4 are the rule of every erasure (E2.R18): 3 is the staged generation of
4.2, and 4 is what R2 and R3 read, from wherever a `published` pointer reaches the chunk. By I1, 4 follows from 2 in
every state the server produces. It is stated so that a database in which I1 is already broken, or in which a
segment or a pointer names what no writer makes it name, loses nothing more. A chunk without a generation is legal
(`migrations/001.sql:13`) and written by no statement of the server. The apply goes by generations and never reaches
such a chunk, so it is never clearable; the preflight counts it apart (E2.R11).

**Property P4 (a clearable chunk stays clearable) [I].** A search row is inserted for a chunk of a staged
generation (R1), and by the copy of migration 002 (R4), which runs once, on a database from before 002, where the
column is not nullable yet and nothing is cleared. A generation is staged from its creation to its switch or its
deletion and never again
(`PassageStorage.scala:78-95`: a new id each time). A range that a version closed is never opened again, and no
earlier generation is published again (4.2). So a statement that finds a chunk clearable on its snapshot may clear
it without a lock on a generation, a source or a job.

**E2.R11. The script.** `chronicle/scripts/clear-unserved-vectors.sql`, run with psql in autocommit, in the manner of
the repository's operator scripts (`scripts/down-027-window-reuse.sql:9-12` for the modes and the confirmation;
`scripts/build-036-search-words.sql` for a loop that commits each batch beside a serving release) **[C]**.

- Invocation, as the service's database role; it creates no object:

  ```
  psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/clear-unserved-vectors.sql        (preflight: reads only)
  psql -X -q -v ON_ERROR_STOP=1 -v mode=apply -v apply_irreversible=yes -v confirm_database=<name>
       [-v max_batches=<n>] [-v pause_seconds=<s>] [-v batch_rows=<n>] [-v from_generation=<uuid>] -f …
  ```

- Variables: `mode` (`preflight`, the default, or `apply`); `apply_irreversible=yes` and `confirm_database=<name>`,
  both required by `apply`; `batch_rows` (default 2,500, at most 10,000); `pause_seconds` (default 5);
  `max_batches` (default: no limit); `from_generation` (default: the first).
- It prints `UNSERVED.<key>|<value>` lines that carry names, counts and ids and never stored text; the last line of a
  run that reaches its end or a refusal is `UNSERVED.result|<outcome>`; a refusal happens before any change and exits 3.
- **Preflight**, read-only: the database and the role; refusals `refused-unknown-mode`, `refused-missing-tables`,
  `refused-not-nullable` (the column is still `NOT NULL`: start the release of E2.R1 first),
  `refused-invalid-variable` (a variable outside its domain: `batch_rows` an integer from 1 to 10,000,
  `pause_seconds` a number of seconds from 0 on, `max_batches` an integer from 1 on, `from_generation` a UUID) and,
  for `apply`, `refused-unconfirmed`. Then the counts, in one statement of one snapshot: `chunks`;
  `chunks.with_search_row`; `chunks.staged`; `chunks.cleared` (no vector); `chunks.to_clear` (clearable);
  `chunks.published_without_search_row`, the chunks that a source's published generation holds (clause 4) and that
  have no search row; and `chunks.without_generation`, the chunks without a generation that have a vector and no
  search row. The last two numbers are expected to be 0. Such chunks are never cleared (clauses 4 and 1), and a
  number other than 0 is a broken state to be looked at before `apply`; chunks without a generation are reported to
  the owner of the archive, and the script leaves them as they are. The statement reads `ch_chunks` three times:
  once for the counts that need no join, and once each for `to_clear` and `published_without_search_row`, in which
  the rule stands in the `WHERE` clause, so that PostgreSQL joins the chunks by hash to the search rows and to what
  the published generations hold (as a filter of one count it would be evaluated for each row). On the cluster of
  E2.R8, 17.5 million chunks, the statement took 86 s, and 100 s in the form measured before it, which named
  `holding` before the counts; the session sets `statement_timeout` to 0 for it. Outcome `preflight-complete`.
- **Apply**: the generations in the order of their ids from `from_generation`; of each, its clearable chunks in the
  order of their ordinals, `batch_rows` a statement, each statement in a transaction of its own. That transaction
  begins with `LOCK TABLE ch_chunks IN ROW EXCLUSIVE MODE`, the mode of its update, so that it asks for `ch_chunks`
  before any other table (E2.R12); the transaction that counts what a generation has left begins with the same in
  `ACCESS SHARE`. A statement selects its chunks `FOR NO KEY UPDATE … SKIP LOCKED` and sets their `embedding` to
  NULL; it writes nothing else. It continues after the last chunk of the statement before it (`(ordinal, id)`); a
  generation is finished by a statement that finds fewer chunks than `batch_rows`.
- **What a statement reads** is PostgreSQL's choice, and it decided the form of the statement. As PostgreSQL 18 plans
  the statement below on the cluster of E2.R8, it reads its generation's chunks from the cursor on in one of two
  ways, by its estimate of how many are left: through `ch_chunks_order` in the order of their ordinals, where the
  limit ends the read once `batch_rows` clearable chunks are found; or all that the generation has left after the
  cursor, which it then sorts. In both it looks up the search row of each chunk that has a vector by its key. A
  generation's first statement has no cursor and begins at the generation's first chunk, with the chunks that an
  earlier run cleared. A statement that finds nothing has read all that its generation had left, and the count of
  what a generation has left reads the generation once more. So the time of a statement is bounded by the size of
  its generation, not by `batch_rows` alone: up to 1.7 s at 100,000 chunks (the table below).
  With `holding` inside the fourth clause, the statement's own `FROM` came first, and PostgreSQL read the generation
  through `ch_chunks_order` from the cursor's ordinal on and stopped at the limit (0.12 to 0.17 s a statement of a
  generation of 17,432 chunks). But it estimated the cost of that clause for every chunk of the generation, although
  it evaluates the CTE once. For a generation of 50,000 chunks that estimate was so large that one sequential read
  of `ch_search_chunks` was less than the 1% within which PostgreSQL takes two plans to cost the same, and of such
  plans it takes the one that starts cheaper: it read the search rows from the first row for each chunk (estimated
  cost 31,784,530, against 31,569,650 with the index). A statement of 2,500 chunks had not ended after 6.5 minutes on
  one processor, nor one of 5 chunks after 30 s **[X** unit E2, `r18/measurement/README.md` of its evidence**]**.
  Production has 621 lineage versions above 35,000 pieces, the largest of 80,096, and none above 100,000 **[X** the
  coordinator's reading of production, counts only, 2026-12-05 12:53 UTC**]**. So `holding` stands at the head of the
  statement, where its cost is estimated once.
  The cursor is what lets a statement begin where the one before it ended. It also decides a chunk: one that a
  statement passed over while it was locked is not taken by a later statement of the same run, though its lock has
  gone by then; the run counts it in `passed_over` and ends `incomplete`.
- **The bound of a transaction.** A transaction of the loop that locks `ch_chunks`, a statement's or a count's, runs
  under a `transaction_timeout` of 60 s, which the loop sets for that transaction alone, before its `LOCK`
  (`set_config('transaction_timeout', '60s', true)`, as `SET LOCAL` does). The loop is one statement of the session
  and has no statement timeout, and a transaction of it that does not end keeps its lock on `ch_chunks`, behind
  which the first transaction of every starting process waits (2.4): what the plan above would have done to a
  deployment. On PostgreSQL 18.7 **[X** unit E2, `r18/experiments/transaction-timeout.txt` of its evidence**]** the
  bound counts from the statement that sets it and is gone at the transaction's commit. So a transaction's wait for
  `ch_chunks` is inside its 60 s (`lock_timeout` cuts it earlier), and a wait between statements is not: it lies in
  the transaction after, before that one sets its own bound. Three transactions of 1.2 s under a bound of 2 s, each
  followed by a wait of 3 s, all committed. A transaction that takes longer is ended, whether it waits or computes,
  and PostgreSQL ends it by ending the session (`FATAL: terminating connection due to transaction timeout`; psql
  exits 2): its rows are unchanged, the transactions before it stay committed, and the run prints no totals. Set for
  the session instead, the bound ended the wait after a statement. A request for a table that waits longer than
  `lock_timeout` ends before the bound, as an error (psql exits 3). The session sets its own `transaction_timeout`
  to 0, so that no bound of its role reaches the preflight's statement or the waits. A run that was ended so is made
  again, with `from_generation` the generation of its last `UNSERVED.batch` line (E2.R15). On the script as shipped,
  with a statement held open by a trigger of the experiment, the session was ended at 60.0 s and the chunks had
  their vectors **[X** `r18/experiments/script-transaction-bound.txt`**]**. PostgreSQL has the setting from version
  17 on; production runs 18.7 (`20261205-0030-embedding-models/production-readings/out/01-server.tsv`).
- **The waits and the notices.** The script waits `pause_seconds` each time it has cleared `batch_rows` rows since
  its last wait, counted across generations, after a commit and holding no lock. A wait after every statement would
  be a wait after nearly every generation: most generations hold fewer clearable chunks than one statement takes
  (4.6). The loop is one statement of the session, so the session sets `statement_timeout` to 0, as the word-search
  build does **[C]**. For each statement it raises a notice
  `UNSERVED.batch|<n>|generation=<id>|rows=<r>|wal_bytes=<w>|ms=<t>` (`wal_bytes` from `pg_current_wal_lsn()` before
  and after; the time from before the transaction's request for `ch_chunks` to after its commit), which psql shows
  as it comes.
- It ends with the totals `UNSERVED.cleared`, `UNSERVED.batches`, `UNSERVED.passed_over` (the clearable chunks left
  in the generations it went through, counted after each), `UNSERVED.wal_bytes`, `UNSERVED.seconds`, and one of:
  `cleared` (it reached the last generation and passed over nothing), `incomplete` (it passed over rows: run it
  again), or `slice-complete` with `UNSERVED.next_generation|<id>` (it stopped after `max_batches`: run it again with
  `from_generation`).
  An outcome speaks of the generations that its run went through: of a run that began at `from_generation`, of
  those from there on. `cleared` at the end of such a run says nothing of the generations before it, in which an
  earlier run may have passed rows over. What certifies the whole table is the preflight: its `chunks.to_clear`
  is 0.
- It can be interrupted at any point and run again: what is cleared is passed over.
- The order is by generation and ordinal because that is the order in which P2 wrote the rows
  (`Database.scala:806-816`), so the chunks of a statement share heap pages and TOAST pages **[I]**; in the order of
  their ids they are spread over the table (the word-search specification says the same of its build, **[W]** spec
  `:634`).
- It is listed in `nix/pkg/chronicle/source.nix:49-62`.

The statement, as the script composes and executes it: `$1` the generation, `($2, $3)` the last chunk of the
statement before it (NULL for a generation's first statement), `$4` `batch_rows`:

```sql
WITH holding AS MATERIALIZED (
  SELECT m.origin, m.lo, m.hi FROM ch_sources s JOIN ch_generations p ON p.id = s.published
    JOIN ch_lineage_segments m ON m.lineage = p.lineage AND m.kind = 'piece' AND m.since <= p.lineage_version
      AND (m.until IS NULL OR m.until > p.lineage_version)
  WHERE m.origin = $1
  UNION ALL SELECT s.published, -2147483648, 2147483648 FROM ch_sources s WHERE s.published = $1),
batch AS MATERIALIZED (
  SELECT ch.ctid, ch.ordinal, ch.id FROM ch_chunks ch
  WHERE ch.generation = $1 AND ($2::integer IS NULL OR (ch.ordinal, ch.id) > ($2, $3))
    AND ch.generation IS NOT NULL AND ch.embedding IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM ch_search_chunks sc WHERE sc.id = ch.id)
    AND NOT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation = ch.generation)
    AND NOT EXISTS(SELECT 1 FROM holding h WHERE h.origin = ch.generation AND ch.ordinal >= h.lo AND ch.ordinal < h.hi)
  ORDER BY ch.ordinal, ch.id LIMIT $4 FOR NO KEY UPDATE OF ch SKIP LOCKED),
cleared AS (UPDATE ch_chunks ch SET embedding = NULL FROM batch b WHERE ch.ctid = b.ctid RETURNING 1)
SELECT (SELECT count(*) FROM batch), (SELECT count(*) FROM cleared), b.ordinal, b.id FROM batch b
ORDER BY b.ordinal DESC, b.id DESC LIMIT 1
```

Its transaction, as the loop runs it (`bound` is `'60s'`):

```
PERFORM set_config('transaction_timeout', bound, true);
LOCK TABLE ch_chunks IN ROW EXCLUSIVE MODE;
EXECUTE <the statement> INTO … USING <the generation>, <the last chunk's ordinal and id>, batch_rows;
COMMIT;
```

The four conditions after the cursor are "clearable" (E2.R10). The script writes their parts once, for this
statement, for the count of what a generation has left, and for the preflight. `holding` is what the published
generations hold of the statement's generation: a CTE at the head of the statement and of the count, which
PostgreSQL evaluates once a statement (in the plan it has one loop) and whose cost it estimates once. A statement
that begins with `holding` asks for `ch_sources`, `ch_generations` and `ch_lineage_segments` before `ch_chunks`, and
beside a start that holds `ch_chunks` and has yet to ask for one of them that is a cycle of table locks (2.4). So
the transaction asks for `ch_chunks` itself, before the statement (E2.R12). The two other forms that were tried keep
the statement's own `FROM` first and fail otherwise: as a derived table in the clause the rows of `holding` were
computed again for every chunk, and as a CTE inside the clause they were computed once and their cost estimated for
every chunk (above). The preflight has `holding` of every generation as a CTE of its statement, after the CTE that
counts over `ch_chunks`, and joins it to the chunks by their generation.

*The statement's time by the size of its generation* **[X** unit E2, `r18/measurement/README.md` of its evidence, "By
the size of a generation"**]**, on the cluster of E2.R8, generations of chunks of production's stored sizes, the
script as an operator runs it, `batch_rows` 2,500:

| A generation of | every chunk clearable: each statement | of each 20 chunks 3 clearable, 13 served and 4 cleared: each statement | nothing left to clear: the one statement |
|---|---|---|---|
| 7,500 chunks | 0.29 to 0.43 s | 0.11 s (its 1,125 chunks) | 0.03 to 0.04 s |
| 17,432 | 0.17 to 0.32 s | 0.24 s | 0.04 to 0.07 s |
| 50,000 | 0.20 to 0.53 s | 0.28 to 0.46 s | 0.26 to 0.27 s |
| 100,000 | 0.22 to 1.68 s; 28.6 s for the 40 of them | 0.30 to 0.68 s | 0.26 to 0.60 s |

At 100,000 chunks the generation's first statement, explained with its execution, read 2,529 chunks through
`ch_chunks_order` and stopped (0.14 to 0.23 s; 13,488 chunks and 0.24 to 0.50 s where 3 of 20 are clearable; all
100,000 and 0.22 to 0.25 s where none is). A statement after the 5,000th chunk read the 95,000 chunks after its cursor and
sorted them (0.9 s), one after the 50,000th the 50,000 left (0.5 s), one after the 97,500th the last 2,500 in their
order (0.16 s). The count of what such a generation has left took 0.5 to 1.1 s. A statement of 2,500 chunks wrote 34
to 50 MB of write-ahead log (a checkpoint before each run, none between its statements). These times are of the
sizes and the statistics measured: a margin, not a guarantee. PostgreSQL may read and sort all that a generation has
left, and on other statistics it may choose another plan. What bounds a transaction of the loop is its
`transaction_timeout`.

The first value of the result is the number of chunks the statement found, by which the loop ends a generation; the
second the number it cleared. The first version of this specification gave the statement without `holding` (its
fourth clause began at the source of the chunk's own generation: E2.R18), with a cursor that a generation's first
statement could not leave open, without the count of the chunks found, and without the transaction's first two
statements.

*Tests:* new suite `ClearUnservedVectorsTest` (PostgreSQL, running the script as the other script suites do):
"the preflight changes nothing and its counts are the oracle's"; "it refuses a column that is not nullable, an
unknown mode, an invalid variable and an unconfirmed apply, before any change"; "apply clears exactly the clearable
chunks": a fixture
with a replaced generation and a superseded range whose search rows are gone and whose vectors are there (as the
release before E2 leaves them), a staged generation stopped before P3, published pieces, and one published piece
whose search row was deleted by SQL; after it the first two have no vector, the others have theirs, the last is
counted in `chunks.published_without_search_row`, and the value, document and ordinal of every chunk are what they
were; "a chunk whose row another transaction holds locked is passed over, the outcome is `incomplete`, and the next
run clears it"; "runs of `max_batches` 1 with `from_generation` clear together what one run clears"; "a second run
after `cleared` changes nothing"; "a statement clears at most `batch_rows` chunks"; "a chunk that a statement passed
over while it was locked is not taken again by the later statements of the run, though its lock is released
meanwhile"; "a chunk without a generation is never cleared and never counted as to clear"; and the cases of E2.R18.
For the bound of a transaction: "the script as shipped gives every statement of an apply a transaction with a bound
of its own, a transaction_timeout of 60 s" (a statement trigger of the case writes down the setting of the
transaction in which a statement's update runs). The script takes the 60 s from its own text alone, so the cases in
which a transaction reaches its bound run the script with that one value read as 2 s, in a copy of the file for the
time of the case, and none waits 60 s: "the bound ends a statement's transaction that is held longer than it, by
ending the session, and nothing of that transaction stays" (a statement that has cleared its chunks and is held
before its commit, by a trigger of the case that asks for a lock of another session: its chunks keep their vectors
and the statement before it stays committed); "the bound of a transaction counts from the statement that sets it,
before the transaction's request for ch_chunks" (the table held by another session: the bound ends the wait before
`lock_timeout` would); "the transaction that counts what a generation has left has the same bound, set before its
request for ch_chunks"; "the bound ends with its transaction, so the waits between statements are not counted" (one
chunk a statement and a wait of 3 s after each). And on the script as shipped: "a bound that the session began with
ends no wait of an apply, because the script gives its session none before its loop" (a session that began with a
`transaction_timeout` of 1 s, a wait of 2 s after each statement); "the bound is of its transaction alone: after an
apply of the script as shipped the session's own transaction_timeout is the 0 that the script gave it before its
loop".

**E2.R12. The script beside the serving release.** It never waits for a row lock while it holds one (`SKIP
LOCKED`), so it is in no cycle of row locks with a statement of the server. Each transaction of its apply that reads
or clears chunks asks for `ch_chunks` first, by the `LOCK TABLE` with which it begins (E2.R11), and the preflight's
statement names `ch_chunks` first: beside a start it waits holding no table, and goes on when the start has
committed (2.4). The suite holds that order for a statement's transaction and for a count's, read from `pg_locks`
while each waits behind another session; the experiment of 2.4 was run again on the script as shipped
(`r18/experiments/` of unit E2's evidence). A statement that has `ch_chunks` then asks for the table once more, for
the lock of the rows it selects, and PostgreSQL grants that request beside a session that waits for the table
exclusively, as a start does, because the transaction already holds the table **[X** the third case below**]**. It
sets `lock_timeout` to 5 s, so that it does not wait long behind a statement that locks the whole table; it holds no
lock while it pauses. What it can meet **[I from C]**:

| The server's statement | Why the script neither harms it nor waits for it |
|---|---|
| P2 inserts chunks, P3 inserts their search rows (W1, R1) | their generation is staged (clause 3); the lock of an update that changes no key does not conflict with the `FOR KEY SHARE` that an insert of a search row or of a piece takes on its chunk (`migrations/002.sql:4`; `migrations/008_problem_passages.sql:32`) **[X** `k2-key-share-beside-update.txt`**]** |
| the switch | on any one snapshot a generation's chunks are staged or have their search rows (E2.R3) |
| a unit of E2.R6 or E2.R7 | before its commit its chunks have search rows on the script's snapshot; after it they have no vector. A chunk of the unit whose search row was gone before is locked by the unit and passed over by the script; if the script holds it first, the unit passes it over, ends its call, and the next call finds it cleared (E2.R17) |
| `members` (R2) | it reads pieces of the published generation (clause 4) and takes no lock |
| a rebuild's retirement, the removal of an abandoned staged generation, purge (D1) | a row they hold is passed over, and then it is gone |

A chunk that the script passed over because another transaction held it, and that this transaction released by a
rollback, stays clearable (P4) and keeps its vector. The script counts it in `passed_over`, ends `incomplete`, and
the next run clears it. That answer holds with the statement's final form **[X** `k2-script-passed-over.txt`**]**.
*Tests:* `ClearUnservedVectorsTest`: "a publication stopped between P2 and P3 is left whole by a run of the script,
and resumed it publishes; a later run clears nothing of it"; the locked-row case of E2.R11; "a statement's
transaction asks for ch_chunks before any other table: while another session holds that table exclusively it waits
and holds no table of the service, and when the other session commits it goes on and clears"; "while another
session holds ch_chunks exclusively for longer than the script's lock_timeout, an apply ends with that error at its
first transaction's request for the table and has changed nothing"; "a statement that has ch_chunks goes on beside
a session that waits for the table exclusively, as a start does, and the count of what a generation has left asks
for ch_chunks first as well: behind that session it waits and holds no table of the service".

**E2.R13. When it is run.** After the release of E2 has started on the database (E2.R1), and after that release
serves, so that no unit of an earlier release leaves a row behind the script. It may be run again at any time; after
a rollback to the release before E2 and a new upgrade it is run once more.
*Test:* the cases of E2.R11.

### 4.6 What the one-time removal does to the table and its indexes

All of this subsection is **[I]** from PostgreSQL's behaviour and from **M 02**, **M 03**; nothing was measured.

| | Count |
|---|---|
| Rows cleared | about 11.5 million of 17.45 million |
| New row versions | one for each: PostgreSQL does not change a row in place. A version is the row without its 18-byte pointer to the vector; out-of-line `value` and `document` are not copied. About 13.4 GB of new versions (1,181 bytes each), the old ones dead until a vacuum |
| Heap, 19.2 GiB | grows until autovacuum frees old versions. With the default scale of 0.2 that is after 3.5 million dead rows, so the growth is of the order of 4 to 6 GiB, and it is kept afterwards as free space |
| Indexes | `embedding` is in none. The pages are full (no fill factor is set: grep over `migrations/`), so a new version does not fit beside the old one and each cleared row gets a new entry in all three indexes: 34.6 million entries, about 1.9 GiB, reusable after the vacuum |
| TOAST, 107.9 GiB | two rows of each vector are dead: 23 million rows, about 33 GiB, reusable once the TOAST relation is vacuumed (at the default scale twice during the run) |
| WAL, before compression | records, about 1.6 KB a row: 18 GB. Page images: the heap pages left, 13.6 GB; the TOAST pages that hold the vectors, 35 to 76 GB; the leaf pages of `ch_chunks_pkey`, nearly all 79,800 of which a run changes in every checkpoint interval: 0.65 GB an interval, about 21 GB over eight hours at the chart's interval of 15 minutes (three times that at PostgreSQL's default of five); the two other indexes, 2 to 4 GB. Together of the order of 90 to 130 GB, 3 to 5 MB a second. The images are compressed before they are written, by a factor that was not measured (3.5). The vacuums change the heap and TOAST pages once more |
| Time | at least 4,607 statements (11.5 million rows, 2,500 a statement), and at most that many plus one for each generation that has clearable chunks, because a statement ends at its generation's end; the generations that are not published are about 24,800 (37,159 − 12,350, 2.1). The script waits once for every 2,500 rows it cleared (E2.R11): 4,607 waits of 5 s are 6.4 hours, and with the statements' own time about seven to eight hours |
| Returned to the operating system | nothing |

- **To make the space reusable at once**, after the run: `VACUUM (VERBOSE) ch_chunks;` (`SHARE UPDATE EXCLUSIVE`;
  blocks no read and no write; it reads the three indexes whole and the changed heap and TOAST pages).
- **To return it**, `VACUUM FULL ch_chunks` would rewrite the about 97 GiB that stay, under the table's `ACCESS
  EXCLUSIVE` lock, for tens of minutes at the least; every search hit, every read of a session's chunks and every
  publication waits for it (`Search.scala:417`; `GenerationRows.scala:60-65`; `PassageStorage.scala:251`). It is not
  a step beside a serving database, and this specification does not ask for it. Without it the freed space is what
  later publications fill: an embedding of the whole archive again writes 5.94 million new rows (design 4.4).
- The first slice (`max_batches`) of a production run is the measurement that this subsection lacks: the script
  prints its seconds and WAL bytes, and the operator sets `pause_seconds` from them.

### 4.7 Ports, the memory model, ClickHouse, texts and harnesses

**E2.R14. No port changes.** The vector of a piece that no search row serves is observable through no port (4.1), so
the contract of `SessionArchive.retire` and `StorageMaintenance.retire` already covers E2: they remove "what made a
replaced generation, or the pieces an incremental version wrote again, searchable" (`Core.scala:507-511`). The memory
model (`MemoryPublications.scala:94`, `:118`) and the ClickHouse store, which has no publications
(`storage/clickhouse/UnbuiltPorts.scala:13-17`), are not changed **[C]**.
*Test:* the contract suites stay green on the three stores.

**E2.R15. Texts and harnesses.** The comments of `PassageStorage.scala:27-29`, `:222`, `:358-364`, `:377-383` and of
`PostgresMaintenance.scala:7-17`, `:61-62` say that a retirement of search rows takes the vectors of their chunks.
`docs/operations.md`: the sentence "Earlier generations' chunk and passage rows stay, as before" (`:133-135`) gains
"without their vectors", and a new section for E2's release holds the migration and its lock (E2.R1), the script
with its modes and outcomes (E2.R11 to E2.R13), the whole of 4.6, and that a rollback needs no script (E2.R16). It
says that an outcome of the script speaks of the generations its run went through, and that the preflight's
`chunks.to_clear` of 0 is what certifies the table (E2.R11). It also says what 2.4 says of a retirement's units
beside the start of another process, in the manner of the paragraph "A start beside a serving stand-by, after the
first application" (`:526-549`) and with a reference to it: the units join that paragraph's list of what can still
meet a start, as before this release, with what each of the two leaves when it is ended.
It says what the warning line of E2.R18 means and what an operator does when it appears, that the script leaves
chunks without a generation and that their count is reported to the owner (E2.R11), and that the script's apply
comes after the removal of E1 has ended (5.1: the counting script's `removable` is 0). It says which lock a
transaction of the apply takes first and for how long it may hold it (60 s, counted from the statement that sets
them), what an operator sees when PostgreSQL ends one at that bound, and how the run is made again (E2.R11). It says
what the bound of a unit is, chunks for a generation's and ordinals for a range's, and what a range's unit does in a
generation whose ordinals are not unique (E2.R8).
The on-demand upload harness bounds the "chunk updates and deletes" of an incremental publication by the pieces it
wrote (`scripts/upload-bounds.py:2059`); with E2 the updates are the parent's pieces that the version superseded,
and the unit restates that bound. The harness is on demand (`README.md:88-91`); the unit's report says whether it
was run.
*Test:* by review.

**E2.R16. The previous release still starts and works** on a database that E2's release and the script have
changed: it reads the vector of a staged chunk (R1) and of a published piece (R2, R3) only, and those are there (I1);
it never writes NULL; its start does not restore `NOT NULL` (grep `embedding` over `migrations/`:
`migrations/001.sql:13` creates the table only if it does not exist, and nothing else names the column but the copy
of `migrations/002.sql:14-18`) **[C, I]**.
*Test:* `VectorRetentionTest`: "the statements of the release before E2 (R1, R2, R3 as that release has them) answer
as before on a database whose unserved vectors are cleared".

## 5. Order of landing, the word-search campaign, and what is left for the unit that embeds again

### 5.1 E1 and E2

- **They are independent.** E1 changes `IndexCheckpoints.scala`, `retire` in `Database.scala:895-899` and in
  `PostgresMaintenance.scala:63-66`, the worker's log lines, a migration and a script. E2 changes `members`, the two
  retirement steps with their loops and a constant of `PassageStorage.scala`, a migration and a script. They share no
  statement and no table.
- **Files in which both add lines:** the migration list of `PostgresLifecycle.scala:125-140`, `native-image.properties`,
  `nix/pkg/chronicle/source.nix:49-62`, the header comment of `PostgresMaintenance.scala:7-26`, `docs/operations.md`,
  `README.md`. The second to land merges them.
- **E1 lands first.** It is the larger saving (103 GiB against 33 GiB), it is a prerequisite of the unit that embeds
  again (design 7: U7 depends on E1), and it needs no step of an operator.
- **Both land before the unit that embeds again.** E1 because that unit depends on it. E2 because without it every
  generation that the change replaces keeps its vectors, 17 GiB **[I]**. Neither E2 nor that unit needs the other to
  be correct.
- **E2's script and a vacuum come before the model change.** A model change keeps the earlier views (section 1), so
  it writes 5.94 million new rows beside the old ones; the 33 GiB that the script and a vacuum free inside
  `ch_chunks` (4.6) are where those rows go.
- **On production, one removal after the other** **[I]**: each writes WAL for hours (before compression at most
  about 6 MB a second for E1, 3 to 5 for E2's script).
  1. Before E1's release: `embedding-part-counts.sql` on the serving release; its numbers against 2.1. The operator
     checks the free disk space and the running server's settings (section 9).
  2. E1's release is deployed, with no process of an earlier release left beside it (E1.R22). Its passes log what
     they remove; after five to nine hours the script's `removable` is 0.
  3. Optional: `VACUUM ch_index_checkpoints`, and at a time the owner chooses `VACUUM FULL` of it (3.5).
  4. E2's release is deployed. The script's preflight; a first slice with `max_batches`; then the rest; then
     `VACUUM ch_chunks` (4.6). All of step 4 comes before a model change.
- Each release is rolled back without a script (E1.R14, E2.R16).

### 5.2 The word-search campaign

Its first units are on `main` and in the base tree: migration 036 with `ch_search_words`, the trigger that writes a
word list for each inserted search row, and the build script (`migrations/036_search_words.sql`;
`scripts/build-036-search-words.sql`) **[C]**. Its later units are in its specification **[W]**. What has landed
changes this for E1 and E2:

- **The start gate of 036** (`PostgresLifecycle.scala:79-97`). A start builds the word lists itself on an archive of
  at most `startupWordRows` search rows and `startupWordHeads` sources. On a larger archive whose lists are not
  built it refuses with `migration-required` and names the build script; where the lists are recorded as built and
  their index is missing it refuses likewise; an index left invalid by an interrupted build refuses at any size. So
  on production the build script has run before any release of this line starts, E1's and E2's among them. Neither
  unit changes the gate.
- **`down-028` requires `down-036` first** (`scripts/down-028-generation-lineage.sql:59`, `refused-word-lists`).
  Neither unit adds a rollback script, so the order of the existing ones is as that campaign left it.
- **Migration numbers.** `main` ends at 036; 035 stays reserved by that campaign's specification. A migration of E1
  or of E2 takes the next free number when its unit lands, 037 or later.

Every statement of E1 and E2 names only tables and columns that exist in the base tree, and none that the
campaign's later units remove.

| What | The word search | E1 and E2 | Why both hold |
|---|---|---|---|
| A retirement deletes search rows (`PassageStorage.scala:368`, `:388`) | each deleted search row takes its word list with it by the foreign key of `ch_search_words` (`migrations/036_search_words.sql:49`); the campaign's tests repeat the two statements as the release before it has them (spec `:716`) | E2.R6 and E2.R7 lock the chunks and their search rows first and clear the vectors in the statement that deletes the search rows; the word lists go by the same foreign key (E2.R17) | E2 names neither `ch_search_words` nor a column the campaign added. A unit of 2,500 rows also deletes up to 2,500 word lists: the measurement of E2.R8 includes them |
| `ch_search_chunks` is never updated (spec `:400-401`) | a constraint of the campaign | E2.R2 keeps it | – |
| The trigger that writes word lists reads `ch_chunks.ordinal` and `ch_chunks.value` of inserted search rows | `migrations/036_search_words.sql:67` | E2 inserts no search row and changes neither column | – |
| Triggers on `ch_chunks` | none | E2 updates `ch_chunks` | nothing fires |
| The campaign's build script beside the serving release | locks search rows `FOR KEY SHARE … SKIP LOCKED` and reads their chunks' `value`; a retirement of today's release that meets a row of its batch waits for that batch | a unit of E2 passes over a chunk whose search row the build holds and takes it on its next call (E2.R17); E2's script updates only chunks without a search row | the build script takes no lock on a chunk; the two scripts never choose the same row |
| `PassageStorage.scala` | untouched until the campaign's unit U5, which edits `writePieces` and `writeSearchRows` (spec `:1156`) | E2 edits `members`, `retireStep`, `retireRangeStep` and the loops `retire` and `retireRange` | other statements of one file; a textual merge |
| `ch_chunks.document` | U5 makes it nullable and stops writing it (spec `:470-471`) | E2.R1 makes `embedding` nullable | two independent catalog changes of one table; E2 leaves `document` (section 1) |
| `Search.scala`, `ArchiveIndex.scala`, `CandidateSql` | changed by its units U3 and U4 | not changed (E2.R5) | – |
| Migration numbers | `main` ends at 036; 035 stays reserved by the campaign's specification (spec `:508`); U5 takes the next free one | each unit's migration takes the next free number when it lands, 037 or later | this specification names migrations by what they do; only the file name and the ledger row carry the number |
| Files in which both add lines | `PostgresLifecycle.scala`, `native-image.properties`, `source.nix`, `docs/operations.md`, `README.md`, `CONTRACT.md`, `scripts/upload-bounds.py` (the list of rollback scripts at `:1748`), `GenerationLineageTest` | the same files (`CONTRACT.md`: E1 only; `scripts/upload-bounds.py:2049` E1, `:2059` E2) | textual merges |

E1 otherwise meets nothing of that campaign: checkpoints are no part of it.

### 5.3 What each leaves for the unit that embeds everything again (U7, design 4.4)

**E1 leaves:**
- A job under a new profile embeds every piece itself and loses its parts at its switch. So during the change the
  checkpoint table holds the parts of the jobs in flight, not the "checkpoint copy" of the archive's vectors that
  design 2.4 expected.
- Every decision of the annotation model and every reference to one, untouched (E1.R4): 185,572 decisions, 80,790
  of them without a content hash **[M 04]**. They are what U7 matches earlier decisions against. U7's
  specification changes the annotation key and its lookup (`IndexCheckpoints.scala:88-89`, `:107`, `:145`); E1 changes
  lines beside them (`:82`, `:91-92`, `:158-159`).
- One case that E1 does not end: a job that a profile switch ends at its source's head is `Failed` there
  (`OwnerProfileSwitch.scala:60-62`) and keeps its parts until the source's next revision or a retry. If U7 retargets
  every owner at a start, the jobs then in flight keep theirs so. U7's specification decides whether to end those
  runs for good; a clause that can become false again needs the lock that 2.2's clauses do not.

**E2 leaves:**
- At a model change every published generation is replaced by a root of another profile (no incremental parent
  across profiles, `Database.scala:729`). With E2 the retirement of the replaced lineages clears their vectors as it
  deletes their search rows: about 5.94 million vectors, 17 GiB, in units of 2,500, by the workers after their
  switches. The text stays, and every earlier view with it, which is what D8 keeps the text for (design 4.5).
- Design 4.4, as first written, removed the replaced generation's rows "as an owner's rebuild removes them"; a
  rebuild's retirement deletes the chunks of every other generation of the source and retires their views
  (`ReindexCohort.scala:93-101`). The coordinator decided on the ground of D8 that the earlier views survive a model
  change, and design 4.4 is corrected on the line (section 1). After a change the text of what search served is
  kept twice, about 26 GiB (design 4.4). The list of design 4.5 still carries the earlier sentence
  (`docs/drafts/20261205-0030-embedding-models.md:351`).
- `ch_chunks.embedding` carries no dimension in its type (`migrations/001.sql:13`): cleared vectors and vectors of
  any dimension share the column.
- The space that E2's script frees inside `ch_chunks`, 33 GiB once vacuumed, is where the new rows of a model change
  go; so the script and a vacuum come before the change (5.1).

## 6. Unit plan

| Unit | Purpose | Supported inputs | Owns | Must not edit | Offers the next unit | Tests | The unit runs |
|---|---|---|---|---|---|---|---|
| E1 | section 3 | every state of a job and a run of 2.2; rows written since migrations 010 and 027, with and without a content hash, own parts and references; PostgreSQL 18; the memory model | `IndexCheckpoints.scala` (the embedding key, the refusal of E1.R2, the condition and the removal, comments); `Database.scala` (`retire`, the index bound); `PostgresMaintenance.scala` (`retire`, the two bounds, the logger, the header); `plugins/ChroniclePlugin.scala:70`; `Models.scala` (the lines of E1.R20, the warning at `:593`, comments); comments of `Core.scala` and `StorageMaintenance.scala`; `PostgresLifecycle.scala` (the list, the index rule); a migration; `native-image.properties`; `scripts/embedding-part-counts.sql`; `nix/pkg/chronicle/source.nix`; `CONTRACT.md:153`; `README.md`; `docs/operations.md`; `eval/relevance/workflow_v3.py`, `TRUSTED_WORKFLOW_V3.md` and their tests; `scripts/upload-bounds.py:2049`; of the test sources `ArchiveContract.scala` (`DummyArchive`), `MemoryPublications.scala`, `PostgresAdapter.scala:128` and the suites of section 3 | `PassageStorage.scala`; `Search.scala`, `ArchiveIndex.scala`; everything under `storage/clickhouse/`; the annotation key and the lookup's statement (`IndexCheckpoints.scala:88-89`, `:141-150`); existing migrations and rollback scripts; `shared/`; a port's signature | an embedding part lives as long as its run; a removal that waits for no row lock; decisions untouched; the counting script | section 3: `EmbeddingPartRetirementTest` (new), `IndexCheckpointsTest`, `WindowReuseContract`, `StorageMaintenanceContract`, `StoreFailureContract`, `NativeResourcesTest`, the cases of 3.8, the eval tests | `test.sh backend`, `test.sh clickhouse`, `test.sh eval`; the measurement of E1.R10 |
| E2 | section 4 | generations with and without a lineage, staged, published, replaced, with superseded ranges, retired by a rebuild; rows of releases before E2; PostgreSQL 18 with pgvector | `PassageStorage.scala` (`members`, `retireStep`, `retireRangeStep`, the loops `retire` and `retireRange`, the constant of E2.R8, their comments); comments of `PostgresMaintenance.scala`; a migration; `PostgresLifecycle.scala` (the list); `native-image.properties`; `scripts/clear-unserved-vectors.sql`; `nix/pkg/chronicle/source.nix`; `docs/operations.md`; `scripts/upload-bounds.py:2059`; `VectorRetentionTest`, `ClearUnservedVectorsTest` (new), the helper of E2.R3, and cases that read the vector of a piece that is no longer served | `writePieces` and `writeSearchRows` of `PassageStorage.scala`; `Search.scala`, `ArchiveIndex.scala`, `CandidateSql`; `IndexCheckpoints.scala`; the ports and their texts; the memory model; everything under `storage/clickhouse/`; the definition of `ch_search_chunks`; existing migrations and rollback scripts; `shared/` | invariant I1; a retirement of search rows takes the vectors and waits for no row lock while it holds one; the script | section 4: the two new suites, `IncrementalPublicationDifferentialTest`, `StorageMaintenanceContract`, `RebuildRetirementTest`, `NativeResourcesTest`, the eval tests | `test.sh backend`, `test.sh eval`; the measurement of E2.R8 |

What an error costs. E1: a condition that is too wide removes a part that a claim still reads, and the publication
of that job ends the worker's run, and the server with it, with `internal`; one that is too narrow leaves the
103 GiB. E2: a predicate that is too wide destroys vectors that only the embedding model can make again, and an
incremental publication that needs one fails; one that is too narrow leaves the 33 GiB.

A unit is complete when `scripts/verify chronicle` builds on its final tree; the coordinator runs it on the line,
and the unit runs the inner loop of its row and reports the commands with their counts (campaign brief, section 3).
New files are staged first (`git add -N`).

## 7. Open, for the owner

**O1. Embedding parts of a job that failed at its source's current revision.** This specification keeps them: a
retry of such a job keeps its run and reads them (2.2). Nothing bounds how long: a session whose indexing failed for
good and that never changes keeps them until it is retried or purged. The coordinator's ruling is (a), as
specified; the question stays open for the owner because the number is not known. The list of the account's jobs
holds about 21,000 failed jobs of about 59,700, most of them presumably superseded revisions, and the coordinator
has asked the owner for one more read-only reading with the classes of E1.R12, whose `failed_at_head` is this
number with its bytes.
- (a) Keep them, as specified. Cost: that space.
- (b) Remove them too. Cost: a retried job embeds again what it had embedded; and the condition can then become
  false again (a retry makes the run current), so the removal must lock the job's row against a retry, where the
  specified removal locks nothing.
- (c) Remove them after a time. Cost: `ch_jobs` stores no time of failure; a column and its writers.

The first version of this specification put four more questions here. The coordinator has ruled on each, and the
owner reads the rulings in the campaign's report; they are in section 1: runs that ended without a publication lose
their parts (O2); the existing parts go by the maintenance pass (O3); earlier views survive a model change (O4); E2
leaves `ch_chunks.document` (O5).

## 8. Where the earlier feasibility reading differs from the code

`docs/drafts/20261205-0030-embedding-models/chronicle-reembed-feasibility.md` was a starting point; nothing here
rests on it. Where it, or the design's summary of it, differs from what section 3 and 4 found:

- **Who reads an embedding part.** The reading counts phase P only ("a root needs all decisions twice and all
  embedding parts once"; "one read in P2"). Every resumed attempt also reads each part its run holds in phase W
  before P2 (reader A), and each write reads its part back (reader E).
- **Who can take a part from another run.** Design 2.4 says "later only a run that publishes the session again from
  its start". The lookup is by the texts of the part, wherever its window lies and whatever the state of the job
  that holds it (reader C; `WindowReuseTest.scala:119-135`, a replacement that takes parts at other window ordinals).
  And 48 % of the parts carry no content hash and can be taken by no other run **[M 04]**.
- **A discard that fails on the foreign key** ("a `discard` of a checkpoint that another run references … exists
  today"). By P3 a run that can still discard is referenced by no other run. Both statements are inferences; neither
  was run.
- **Line references.** A root's switch queues the replaced generation at `Database.scala:877-879` (the reading:
  `:880-882`) and its lineage at `PassageStorage.scala:126` (`:127`); the switch matches the staged row at
  `Database.scala:870` (`:872`); the reference read checks the content hash at `IndexCheckpoints.scala:107` (design
  4.4: `:108`).
- Nothing was found wrong in what it says deletes checkpoints (purge and a run's own discard) or in what a root's
  switch retires.

## 9. Not established by reading

- **The production server's state.** Its settings are known from the chart of the team's deployment as the
  coordinator read it on 2026-12-05 (2.1), not from the running server, and no autovacuum scale was among them. Its
  free disk space, and whether it has replicas or replication slots, were not read.
- **How the server is run.** In the team's deployment the server is one container of a single-replica StatefulSet
  pod that also holds the database: the coordinator observed the pod `core-0` with its containers on 2026-12-05 and
  read the chart's `core-statefulset.yaml` in the deployment's repository. An update of such a pod stops it before
  the new one starts, so one server process uses the database and no two releases work on it at once (E1.R22). No
  compatibility gate in the code enforces this; another way of running the server has to keep it.
- **How the existing embedding parts divide** into removable, kept for a reference of a run that has not ended, kept
  for jobs in flight and kept for jobs failed at their source's head; and how many embedding references exist. Only
  the total of both stages' references is estimated **[M 02]**. The coordinator has asked the owner for a reading
  with the classes of E1.R12 (section 7, O1).
- **Every duration and every amount of WAL**: of an E1 statement, of an E2 unit, of both one-time removals, of the
  index build, of the vacuums; and the factor by which the page images are compressed. All are computed from sizes;
  E1.R10, E2.R8 and the first slice of E2's script are the measurements.
- **Whether a published piece without a search row exists on production** (I1 on today's data). E2's script counts it
  and never clears such a piece.
- **The physical order of `ch_chunks`.** That a generation's chunks lie together is inferred from how P2 writes them.
- **How the out-of-line bytes of `ch_chunks` divide** into vectors, values and word lists: the vectors are computed
  from the row count; the rest was not read.
- **The full list of existing test cases** that read an embedding part of an ended run or the vector of a piece that
  is no longer served: found by grep, not by running a suite.
- **pgvector's storage of a `vector`** (out of line, not compressed) is taken from design 2.4, which infers it.
- **Writers outside the server's main sources.** P1 to P4 were derived by reading every statement of
  `chronicle/server/src/main` that writes `ch_jobs.state`, `ch_jobs.run_id`, `ch_sources.revision`,
  `ch_sources.published`, a search row or a segment row. The rollback scripts write some of these with the server
  stopped. Two statements of the migrations run at every start and keep the properties: 001 ends the jobs below
  their source's head that are still `Queued` or `Running` (`migrations/001.sql:19-20`), which only makes runs
  ended; the copy of 002 selects nothing once the ledger holds row 2 (`migrations/002.sql:14-18`; P4). A branch
  that adds such a writer (other campaigns hold some: **[W]** spec `:1205-1211`) has to keep the four properties;
  the cases of E1.R4 and of section 4 are what would show a break.

**Shown by an experiment only.** Two things have no case in a suite, because a suite cannot arrange them:

- the two failures of a process of an earlier release beside E1's (E1.R22): a suite runs one release, and the
  second failure needs a commit between a statement's snapshot and its first row lock;
- the cycle of table locks between a unit and the start of another process (2.4): it needs a second process's
  start.

**Not shown by an experiment.** The experiments use a handful of synthetic rows: those of sections 3 and 4 on
tables with the real keys and none of the real triggers, those of 2.4 on a database that the repository's migration
files made. They show which locks a statement takes, what it waits for and how it ends beside another transaction.
They do not show:

- the foreign key's check of a removal waiting for a reference that was committed after the removal's snapshot and
  that a third transaction holds at that moment (E1.R21). It is outside the precondition of E1.R22; review A
  reproduced the wait;
- the locks on whole tables that this specification names from PostgreSQL's documentation: `SHARE` of the index
  build of E1.R9 when it is first applied, `SHARE UPDATE EXCLUSIVE` of `VACUUM` and `ACCESS EXCLUSIVE` of `VACUUM
  FULL` (3.5, 4.6), and what waits behind each. The table locks of a later start (2.4) and the `ACCESS EXCLUSIVE`
  of the two `ALTER TABLE` statements of E2.R1 are shown;
- a start as the server makes it. The experiments of 2.4 run the migration files and the index statement of
  `PostgresLifecycle.scala:146` in psql, in the start's order. They do not run the lifecycle's own statements
  between the files, migration 034 with the account tables, or the start's later transactions (migration 017 is in
  the second);
- cycles of more than two sessions, and cycles through a row lock and a table lock together. A unit of E1 is one
  statement and asks for its tables before it reads a row (in the runs of 2.4 it waits for `ch_jobs` so). A unit of
  E2 holds its retirement's row while it asks for the tables of its second statement, as today's unit does; review
  B read no cycle out of that, and nothing here shows it;
- the cascade of a purge in every order that PostgreSQL may choose. The experiments stop a purge at four points,
  and review B ran the other order of the cascade; for any other the argument is that a unit waits for no row lock
  (E1.R21, E2.R17);
- the operation `Purge` and the units as the server runs them: its JDBC transactions, the statement on
  `ch_uploads`, the security triggers of `migrations/009_transient_security_epoch.sql`. The experiments run the
  statements in psql. The cases of E1.R21 and E2.R17 are what shows them in the server;
- any cost: the plans of the units' statements, their duration and their WAL on rows of production's size
  (E1.R10, E2.R8).

## 10. What is not covered

- The removal of an ended run's embedding parts on ClickHouse (E1.R16).
- Returning disk space: the two `VACUUM FULL` commands are described (3.5, 4.6) and not asked for.
- A limit in time for earlier views (design 4.5: not set), and their removal at a model change, which is decided against
  (section 1).
- `ch_search_chunks.embedding` and its vector index, which search reads; the `document` columns (section 1).
- Annotation decisions of ended runs. They stay: they are what spares the annotation model (D9).
- The shared index of Haystack, Manure and Blabber (design 4.5, a unit of its own).
- A deployment. These units deploy nothing; 5.1 describes the operator's order.
- The statements of a retirement that E2 does not change: `retireLineageStep`, the `payload` branch of `retireStep`,
  the removal of an abandoned staged generation. They wait for row locks as they do today; whether one of them can
  form a deadlock with a purge was not examined.

## 11. Changes after review

Two independent reviews read the first version (`d0b4f6d68`). Both found the definition of an ended run, P1 to P3,
the inventory of readers and I1 sound, and those stand. The corrections follow the coordinator's list K1 to K8.

| | What was wrong | What changed |
|---|---|---|
| K1 | A removal of E1 locked parts and then deleted references: beside a purge, a deadlock (both reviews, by experiment) | E1.R8 locks parts and references with `SKIP LOCKED` and passes over a part one of whose references it could not lock. E1.R21 is new. Five experiments, two cases |
| K2 | A unit of E2 deleted search rows and then updated chunks: beside a purge, a deadlock, and one that today's release does not have | E2.R6 and E2.R7 lock chunks and search rows with `SKIP LOCKED` first. E2.R17 is new: the locks, and how a retirement comes back to a chunk it passed over. Nine experiments, three cases. E2.R12 answers the same for the script |
| K3 | The statement of E1.R8 counted a referrer without a source row as ended when it was Complete or held another run | the statement tests for the source row first; 2.2 and 3.2 state the one rule; one experiment with every sub-case |
| K4 | Two releases at once were not covered | E1.R22 is new: the precondition, and what happens where it is violated. E1.R14 is about releases one after the other. E1.R18 and section 9 follow. Two experiments |
| K5 | E2.R1 required that a second start does not wait for a session that holds `ch_chunks`; migration 001 makes every start wait for it | the property and its case are removed; E2.R1 says what is true and keeps the catalog check, with a case that can pass. One experiment |
| K6 | The helper of E2.R3 and the second case of E2.R4 contradicted each other | that case is the helper's one exception and asserts that it counts the planted row |
| K7 | The specification stood on the tree before migration 036 | the base is `0dc407f04`; every file-and-line reference is re-anchored; 5.2 is corrected for what has landed |
| K8 | Notes | 3.1, row F; the footnote of 3.1 (migrations 010 and 028, `down-024`); E1.R5 and E1.R13 (a run in flight removes its own existing parts); 4.6 and E2.R11 (the number of statements is a lower bound; the script continues from a cursor and waits by rows cleared); 2.3 and 3.2 (a retry before the sweep); P4 (the copy of migration 002); 3.8 (one more case) |

The rulings on the open questions of the first version are in section 1 (O2 to O5) and in section 7 (O1). The WAL
figures of 3.5 and 4.6 are restated as amounts before compression, with the chart's settings (2.1, 3.5).

The requirement numbers of the first version are kept. The three new requirements have the next free numbers and
stand where they belong: E1.R21 after E1.R8, E1.R22 after E1.R14, E2.R17 after E2.R7.

**After the check of the corrections.** Review B found them sound. Review A found K1 to K8 closed and one new
fault, in a sentence that the correction of K1 had added. The coordinator's list is L1 to L4.

| | What was wrong | What changed |
|---|---|---|
| L1 | E1.R21 concluded that no transaction is ended as a deadlock's victim because of E1. A cycle can run through table locks: the start of another process beside a unit (review A, by experiment) | E1.R21, E2.R17 and E2.R12 claim what is shown: no cycle of row locks. 2.4 is new: the order of a start's table locks, who can meet a start, the cycles of E1's unit and of the retirement units of today's release and of E2, and what the one that is ended leaves. E1.R18 and E2.R15 carry it into the operations text. Four experiments. No statement is changed |
| L2 | E1.R22 did not say that the failed attempts of an earlier release's worker count against the job; E2.R11 did not say which generations an outcome speaks of | both say it, and E2.R15 carries the second into the operations text |
| L3 | two references of 2.3 were of the tree before the merge | corrected; every reference without a file name was checked against the file it continues |
| L4 | the first case of E1.R21 plants a reference that the server never writes | the case says so |

From the same round: section 9 names the two statements of the migrations that write a job's state or a search row
at every start, and lists what only an experiment shows.

**After the first review of unit E2 as built.** The review confirmed that the units' statements were the reference
forms, and that among the server's own writers no state and no interleaving erases a vector that is still read. It
reproduced two states that the schema admits and no writer of the tree produces, in which the unit as built erased
such vectors. The coordinator took both and ruled one rule for every erasure. The same round writes into section 4
what the unit had built otherwise than this specification said, as its report named it and the coordinator accepted
it. The list is M1 to M7. M8 and M9 are of the same round, later: the unit measured the script once more before its
report, on a generation of 50,000 chunks, and a statement did not end. The coordinator ruled the form of M8, a case
for the order of its tables, a measurement at the sizes of production's generations, and the bound of M9. M10 and
M11 are of the reviewer's check of the corrections, which closed both findings of the first review: texts and cases
only.

| | What was wrong or open | What changed |
|---|---|---|
| M1 | The fourth clause of "clearable" asked the published generation of the chunk's own source only: the script cleared vectors that another source's published generation holds through a segment (finding 1, reproduced) | E2.R18 is new. Clause 4 of E2.R10 and the statement and the preflight of E2.R11 ask every `published` pointer; E2.R3 states I1 so. Two cases of the script |
| M2 | A unit erased what a queued row named: a range queued for a published generation; a generation whose pieces a published descendant holds (finding 2, reproduced) | E2.R18: the rule stands in the units' statement (E2.R6, E2.R7). A chunk it keeps is passed over whole (E2.R17), its retirement stays queued, and the pass that ran the unit warns. The sentence of E2.R3 about what a retirement names is of the writers, and the units no longer rest on it. Six cases of the units |
| M3 | A chunk without a generation was counted in `chunks.to_clear` and never reached by an apply | it is never clearable (E2.R10) and is counted apart, `chunks.without_generation` (E2.R11). One case |
| M4 | The bound of E2.R8, 2,500, was derived for chunks that lie together | 1,250, with the measurement, made once without the rule and once with it |
| M5 | E2.R11 had the preflight's counts as one statement each, did not name the refusal of a variable outside its domain, gave the statement with a cursor that a generation's first statement cannot leave open and without the count by which the loop ends a generation, and said that a generation's rows are read once | the preflight is one statement of one snapshot, and E2.R11 says what it reads; `refused-invalid-variable`; the statement as the script executes it; what PostgreSQL reads at each statement and what the cursor gives, with a case for the second |
| M6 | E2.R17 said of a call that comes back to a retirement only that it writes no row | the page images of the first walk after a unit are measured and stated |
| M7 | The operations text did not put E1's gate before the script's apply | E2.R15: the apply comes after E1's removal has ended; with the warning line of E2.R18 and the chunks without a generation |
| M8 | The correction of M1 had put `holding` inside the fourth clause of the script's statement, so that the statement named `ch_chunks` first. PostgreSQL estimated that clause for every chunk, and for a generation of 50,000 chunks it chose to read the search rows from the first row for each chunk: a statement had not ended after 6.5 minutes. No suite shows it: a case's generations are small | `holding` stands at the head of the statement and of the count, and each transaction of the apply begins with `LOCK TABLE ch_chunks`, which keeps the order of E2.R12 (E2.R11, E2.R12). Three cases read that order from `pg_locks`. The statements are measured at 7,500 to 100,000 chunks, in three states of a generation |
| M9 | A transaction of the apply had no bound: its loop has no statement timeout, and a transaction that does not end keeps a lock on `ch_chunks`, behind which every starting process waits | E2.R11: a `transaction_timeout` of 60 s for each transaction of the loop that locks `ch_chunks`, set for that transaction alone. By experiment on PostgreSQL 18.7 it counts from there and not across the waits, and it ends the run with that transaction rolled back. One case reads the setting; E2.R15 carries it into the operations text |
| M10 | E2.R8 and the warning of E2.R18 spoke of at most 1,250 chunks a unit. A range's unit bounds an interval of ordinals, and the schema does not make a generation's ordinals unique (the second review, by a fixture with 1,250 more chunks at one ordinal) | E2.R8 says what the bound is for each unit, where the writers keep ordinals unique, what the schema leaves open and what happens otherwise; the warning's number is a count of chunks. The coordinator ruled no guard: the consequence is a larger transaction, never the erasure of something held |
| M11 | E2.R11 did not say from where the 60 s of a transaction count, and read the measured times as if they bounded a statement; E2.R18 did not say that nothing fences what comes after a statement's snapshot; the bound had one case, of its value | E2.R11: the bound counts from the statement that sets it, the wait for the table inside it; the times are a margin. E2.R18, "The snapshot": on which statements of the writers the rule rests. Six more cases of the bound, four of them with the script's one value read as 2 s; no case waits 60 s |

E2.R18 has the next free number and stands at the head of 4.4, before the statements that carry it. The warning line
needs the process's log where the units run: `PostgresMaintenance` has it from E1, and `PostgresArchive` is given it
(`plugins/ChroniclePlugin.scala`). No port changes (E2.R14). The files of `experiments/` are as they were: `unit.sql`
and `range-unit.sql` hold the units' statements before E2.R18, with which the experiments of E2.R17 were run.
