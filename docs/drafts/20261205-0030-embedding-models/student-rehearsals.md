# The rehearsals of the student's final test (unit B3, 2026-12-06)

The final test of the student unit runs once, on queries that no figure of a rehearsal rests on (what was parsed
of them is said below), by the coordinator's word and not before 2026-12-08T01:00:00Z (amended: 12.10)
([student-training-plan.md](student-training-plan.md), sections 6 and 12). A
review of stage 2 by another model family found that sentences of the plan about it were held by the operator and
not by code, and named four dry runs that need no held-out query. This is the record of those rehearsals, made
after the corrections on 2026-12-06 between 00:32 and 03:58 UTC, with the scripts at `3339e8770` and, for what
ran last, at `4e0857cfd` (section 8 says what lies between the two).

**Sections 2 to 5 are of the code before the reviewer's two checks of it; section 11 is the four rehearsals
run again on the head that stays [D].** The first check found eight things to correct and the second four more
(the plan's 12.9 lists the eight and what changed on each rehearsal's path). The four rehearsals ran again, once
each and by the coordinator's word, on `98bfc6386`, and all four passed at their first run: section 11 says what
ran and what each showed. The serving check was not stale and did not run again. Two commands below are no longer
the launchers': the list of jobs is written by `stage3_jobs.py rehearsal <directory> <instances>` to
`<directory>/jobs.json`, and a judge's store is written through `final_writers.py`. A scan writes inside its own
directory only (the reviewer's second
check): a rehearsal's into the `scan` of the rehearsal's directory, and the final test's own into `scans/final`
below the unit's directory, which is the one directory its command takes (no tree, no limit and no output
directory are arguments); each must be its owner's own, with no symbolic link on the way and none in it, or the
scan refuses, naming the path, before it lists, reads or writes anything.

Marks: **[R]** read or run here; **[D]** a definition; **[I]** inferred. Counts and aggregates only: no text of a
query, a passage or an answer is in this file.

**What the rehearsals read of the held-out queries [D]** (corrected after the reviewer's check of the final
test's code, its finding 8). The held-out queries of the benchmark's dataset, and every call from
2026-12-05T01:00:00Z on, were not embedded, ranked, graded or printed. A rehearsal's calls are made up (sixty
made-up queries of the unit's own words, written into made-up transcripts), its dataset of queries is made up, and
what it scores is those, or the tuning split's stored results. **One step did parse the file that holds them**:
`dress`, in each of rehearsal d's three runs, called the lookup of the tuning queries' clusters as it was then, and
that lookup parsed every row of the benchmark's dataset of queries in memory, the held-out rows and their text
among them, to use the tuning rows (the session each was asked in). Of a held-out row nothing was embedded,
ranked, graded, printed or written. The lookup reads a table of the tuning rows alone now (the plan's 12.9, point
8), and no step of a rehearsal opens the benchmark's dataset of queries.

| Rehearsal | What ran | Needs | Holds |
|---|---|---|---|
| (a) | The real scan over made-up transcripts, then the lay-out of the queries against the real export and the real exclusion tables | CPU, 30 s; three runs | every count is what was fabricated |
| (b) | The draw on the real corpus; the reserved run; the two written slices with a stub in the writer's place, a stop between a slice's table and its record, and the same slices after it | CPU, 40 s; two runs | all seven steps |
| (c) | The launcher's whole list of jobs on the made-up queries: the writer, four models' query vectors, the rankings of seventeen lists, three judges into new stores, the admission of the stores by their logs, the scoring, the tables | GPUs 1 to 6 for 34 minutes (2.25 GPU-hours of jobs); 47 minutes in all | 77 of 77 jobs ended 0 at the first run; each of the three stores admitted by its log |
| (d) | The scoring on the tuning split's two frozen runs through copies of the three judges' stores: the manifest, the refusals, the three judges' figures against unit J2's reading of the same runs, a pair's grade taken away, a slice without a value, a second scoring | CPU; three scorings, half an hour each with four measures side by side | five refusals of five, three times; 24 of 24 rows equal to unit J2's reading, twice; with a grade taken away, exactly the stored figures under the pair's real grade; without a value in H, "not shown either way" and "not proposed"; a second scoring refused, three times |
| Serving | The chosen directory served by the campaign's model server at 768, 256 and 128 against the harness's vectors, on 303 public texts, six long ones and six with a placeholder | GPU 7, 8 minutes | whole at each width |

## 1. How a rehearsal and the final test are kept apart [D]

Every function of the final test takes a setting (`final_prepare.Setting`). The final test's is a constant
(`final_prepare.FINAL`: the window 2026-12-05T01:00:00Z to 2026-12-08T01:00:00Z (amended: 12.10), the runs `final` and
`final-reserved`, the result `final.json`, stores admitted by their logs); the commands of `final_prepare.py` and
`student_rule.py final` use it and take no argument that could name another (tests assert its members). A
rehearsal's driver, `student_rehearsal.py`, makes its own: another window (2026-12-05T06:00:00Z to 18:00:00Z,
past and later than every session of the corpus), the runs `rehearsal` and `rehearsal-reserved`, the result
`rehearsal.json`. It works on scratch copies under `student/rehearsals/<name>/`: `student/` (of the unit's
directory: the choice by a copy; the training tables, the chosen run, the reserve's lists and the tuning runs by
links) and `data/` (of the benchmark's data directory: the export by links, the tuning query tables by copies, a
made-up dataset), each marked by a file `REHEARSAL`.

- The final test's functions refuse a marked directory; a rehearsal's refuse an unmarked one (`unit_dir`,
  `benchmark_dir`), so a rehearsal cannot write into `student/final` or the final runs, and the final test
  cannot run on a scratch copy **[R]** (`test_final_run.Rehearsal`).
- The scan's gate refuses a scan made for another window's end; a rehearsal's window may not end at the final
  test's instant.
- A manifest says what it is of ("the final test", "the rehearsal c-1"), and the scoring refuses the other's.
- A rehearsal's result is `rehearsal.json` in its own directory; the final test reads no result but its own,
  and that only to refuse a second scoring.

## 2. (a) The queries, from a scan of made-up transcripts **[R]**

`student_rehearsal.py scratch`, `fabricate`, `scan`, `queries` (30 seconds, no GPU; in `ab-2`, as the first jobs
of rehearsal c, and again in `ab-3` with the last scripts: the same record each time).

- **What it read.** The real corpus export (3,953 sessions, 602 records) and the real exclusion tables (the tuning
  queries of R, T and H, slice S's 1,219 queries, the 418,025 written training queries), each by the reader that
  requires the file and the number of lines its record says. A tree of made-up transcripts: one file for each of the
  3,763 transcript sessions that the corpus's 3,947 sessions with a time are of, holding the session's id and its last
  timestamp and nothing else, so that the scan gives the corpus the frame its export has; and 15 made-up sessions (a
  campaign of a root and a sub-agent, twelve askers, a sub-agent of one) with 70 made-up search calls. A made-up
  dataset of 14 queries (13 held out, 1 of the tuning split). Three of the calls are, in folded text, a tuning query,
  a query of slice S and a written training query, taken from those tables and written in upper case with doubled
  spaces.
- **The scan** is `scan_transcripts.py` itself, with the rehearsal's end as its limit: 3,778 files, 3,778
  sessions, 70 calls; it began and ended after the window's end and wrote the list of the files its outputs were
  made from, which the lay-out takes the campaign's family from.
- **What it printed.** 60 queries: 12 of the cohort held-out (4 of Chronicle, 8 of Haystack) and 48 of the cohort
  later (24 and 24). 3 calls of the campaign removed (its two sessions found from the sub-agent's id); of the
  queries the campaign alone asked, 1 was held out by the dataset and 1 was first asked in the window: 13 held-out
  queries of the dataset, 1 not in the test. Left out: 1 asked before the window that the dataset does not hold;
  1 equal to a tuning query; 1 equal to a query of slice S; 1 equal to a written training query. The query the
  campaign asked before an asker did is of the later cohort by the asker's call; a query asked twice is one
  query; the query of the made-up tuning split, asked before the window and again in it, is no test query. Every
  query of R and T has 3,947 candidates (each session of the corpus with a time: all end before the made-up
  calls) and every query of H 280 records; no session of the corpus changed its last timestamp. Each count is
  what was fabricated: the step compares them and ends 1 otherwise.
- **What it would have caught.** A member of the real tables that the code does not expect (the unit's tests
  fabricate their tables); a scan whose outputs the lay-out cannot join (the list of files, `began_at` and the
  count of files are new members of the scan); a campaign taken from files that exist instead of from the scan;
  a reader that takes a table that is not there as an empty one; the candidates' rule on the real corpus's frame.

## 3. (b) The written slices with a stub, and a stop **[R]**

`student_rehearsal.py draw`, `reserved`, `slices` (40 seconds, no GPU; in `ab-2` and again in `ab-3` with the
last scripts: the same record).

- **What it read.** The real corpus: 1,858,117 pieces, of which 1,559,801 have 400 bytes or more; the reserve's
  lists; the exclusion tables. A stub stands in the writer's place: for each passage a made-up query that is a
  function of the passage's digest and holds none of its words; a sixteenth of the passages get no answer at the
  first attempt; one passage in 64 gets a query that other passages get too.
- **What it printed.** The draw: slice S's 1,500 pieces are found again from its seed; 546,650 eligible pieces are of
  the reserved corpus; S2 3,000 pieces and S2r 3,000, no piece in both, 1,089 of S2's in the reserved corpus. The
  reserved run: 1,532 sessions of the corpus (1,324 of reserved families and 208 of other families without a training
  session; 645,883 pieces). Then, in this order: S2r before S2 is refused (S2 has no record); S2 is written and
  stopped between its table and its record; S2r is refused again, for the same reason, and has no table; S2 written
  again is the same table to the byte (SHA-256); S2r is written; each written once more is refused. S2: 3,000 pieces,
  166 asked a second time (the stub's empty answers), 3,000 queries. S2r: 3,000 pieces, 193 asked a second time, **52
  queries dropped as equal to a query of S2** (the stub's shared queries: what the stop would have let through), 2,948
  queries. No query of equal folded text is in both slices, and no target of S2r is outside its candidates.
- **What it would have caught.** A slice of the reserved run that repeats a query of the other slice because the
  file it should have read them from was not there yet (the review's interruption: before the correction a
  missing file of texts was read as "no texts"); a stopped slice taken for a finished one; a second writing that
  gives another slice; a draw that takes a piece twice.

## 4. (c) The launcher's whole list on the made-up queries, with three judges **[R]**

`student-env/stage3_jobs.py <list> rehearsal <directory> 2`, then `gpu_queue.py <list> 1,2,3,4,5,6 <status> 2`:
77 jobs, 40 of them on GPUs, from 01:17:17 to 02:04:48 UTC (47 minutes); **every job ended 0 at the first run of
the list**. The list is made by the code that makes the final test's (`final 3`: 79 jobs, 42 on GPUs). The two
differ in three things: the made-up transcripts and their scan stand where the scan of the real ones is; nine
steps (the scan, the queries, the draw, the two slices, the reserved run, the audit, the manifest, the scoring)
are started through `student_rehearsal.py`, which calls the functions, or runs the scripts, that
`final_prepare.py`, `student_runs.py`, `student_audit.py` and `student_rule.py final` are in the final test, with
the rehearsal's setting and directories; and the judge of another family has two instances here and three
there. Every other job is the same command on other directories.

- **What it read.** Everything of rehearsals a and b, in a new scratch copy (`c-1`), with the real writer in
  the stub's place; the delivered directory of the chosen run; the stock model, the October student and the
  teacher; the three judges' models. No judge's view existed in the copy: each was made new.
- **The order the list fixes** (a job starts when the jobs it names have ended 0): the scan → the queries → the draw,
  the reserved run and the audit of A2 → slice S2 → slice S2r (after S2 and the reserved run) → **the manifest**
  (after S2r and the audit) → the query tables embedded by each of the four models (R, T, H and S of the whole run; S
  of the reserved run, a table and vectors of its own) → the rankings (seventeen lists in each slice of each run) →
  the pools → for each judge and run: the view, **its loading options**, the grading into part files, the parts
  appended whole with one record; then, for each judge, the pass that asks again for the whole run and, waiting for
  it, the one for the reserved run (the passes of one store never run side by side) → the scoring → the tables.
- **What it printed.**
  - Slices: S2 3,000 drawn, 2,460 written (for 540 passages both attempts held too long a run of the passage's
    own words, slice S's filter), 9 dropped as equal to a query of slice S, 2,451 queries; S2r 3,000, 2,449
    written, 8 and 10 dropped as equal to a query of slice S and of S2, 2,431 queries; the writer loaded in 130 s
    and wrote a slice in 32 s. The audit of A2: none of the 60 made-up query texts is held by a training passage
    (1,430,811 passages read in 19 s).
  - The manifest: twelve delivered files, eleven members of the whole run and seven of the reserved run,
    seventeen lists, the three judges with their options files, the commit `3339e8770`.
  - Vectors: for each of the four models 28, 32, 32 and 2,451 rows of the whole run and 2,431 of the reserved
    run's own S; the corpora's vectors are the tuning run's by links. The chosen model's tables say they were
    embedded from the delivered directory, which the scoring requires.
  - Pools: 5,444 pairs of the whole run (R 1,882, T 2,231, H 1,331) and 5,228 of the reserved run, 2,351 of them
    not in the whole run's: 7,795 pairs a judge.
  - Judges: the first judge's new view was seeded, as `student_judge.py view` does, with the 20,408 grades of the
    unit's copy of the benchmark's store, none of them of a pooled pair; the other two began empty. Each graded
    5,444 and then 2,351 pairs, and no answer was without a grade, so each pass that asks again asked nothing
    and loaded no model. Grading time for the two runs, without the loading (125 to 236 s a start): the first
    judge 85 s, the judge beside 495 s, the judge of another family 946 s in each of two instances of two GPUs
    (one sequence at a time: a quarter of a second a pair an instance).
  - **The admission by the logs (point 9 of the coordinator's brief on the judges)**: for each judge the store's own
    log accounts for all 7,795 pooled pairs: two gradings that sent 7,795 pairs, two records of asking again, no
    further answer; every record names the judge's model and its checked-in options. The scoring wrote
    `the_stores_are_admitted_by_their_logs: true`.
  - The scoring: six measures (three judges, two runs), 829 s; one result, `rehearsal.json`, with each judge's
    figures, each judge's outcome at 256 and at 128, and the verdict naming both judges that decide.
    `student_final_tables.py` printed its tables from it.
- **The figures it printed are no evidence of the student.** The 60 queries are the operator's own words, made
  up for the rehearsal, in 12 made-up clusters; they are not in this file, and neither are their figures.
- **GPUs.** 1 to 6, from 01:17 to 01:51 UTC: 2.25 GPU-hours of jobs (the writer 0.10, the vectors 0.12, the
  rankings 0.10, the first judge 0.10, the judge beside 0.26, the judge of another family 1.57). No process of
  the unit held a GPU afterwards.
- **What it would have caught.** A job that starts before what it reads is there (the first try of rehearsal b
  showed one: a slice was written before the reserved run was laid out, and was refused); a new view graded
  without its loading options (refused by the grader; the list has the step); a table of vectors that is not of
  the delivered directory; a grading that leaves answers in a store without its record (each judge grades into
  part files, and the merge appends them whole with the record); a real log that the admission does not accept
  (the unit's tests fabricate their logs); the reserved run's own slice ranked with the whole run's vectors.
- **What it did not run** (section 7): the scan over the real transcripts; the existing views of the three
  judges, which hold the tuning runs' grades.

## 5. (d) From the manifest to the tables, on the tuning split's frozen runs **[R]**

`student_rehearsal.py scratch --stores seeded`, `fabricate`, `scan`, `dress`, `audit`, `manifest --lists tuning`
(twice), `refusals`, [`ungrade` or `no-value`], `score`, `again`, `compare`, `student_final_tables.py`; three
times, in three scratch copies (`d-plain`, `d-ungrade`, `d-no-value`); no GPU. A scoring is 12 to 18 measures of
six to eight minutes each: half an hour with four side by side (`d-plain`), longer for the other two, which ran
under the coordinator's limits on CPU-heavy processes of that night.

- **What it read.** The two frozen tuning runs of 37 lists a slice that unit J2 graded by all three judges
  (`student/judges/frozen-runs/tuning-37arms`, `tuning-reserved-37arms`: their rankings by copies, their pools by
  links), dressed as the rehearsal's two runs: the tuning tables (224 queries; slice S's 1,219 queries as S2, the
  reserved run's 418 as S2r), a table of cohorts made for it (77 queries in the cohort held-out and 147 in the
  cohort later, by a digest of their ids), clusters as the tuning reading takes them (49), the audit of A2 made
  again on these tables (16 of 223 query texts are held by a training passage, as in stage 1). A copy of each
  judge's store and log (39,265, 37,848 and 37,844 lines). Nothing was written into the judges' views or into
  `student/runs/`. The records that say where the queries came from name the made-up scan and dataset of
  rehearsal a, which stand in the places the final test's have: the tuning queries are not of them, and the
  dressing says so in each record it writes.
- **The manifest** was written (the nine arms over the 37 lists; twelve delivered files; nine files the queries'
  lay-out read; five exclusion tables; eleven members of the whole run and seven of the reserved run; the three
  judges; the prompt; the commit), and written again it was "resumed": identical in every member.
- **The scoring refused, each time naming what it found, and wrote nothing**: one byte more in a query table
  (`queries/T.jsonl`); one byte more in the weights of the chosen directory (a copy put in the link's place, never
  the unit's own file); one byte more in an exclusion table (`tuning/S`); an arm without a ranking (`student-256`
  taken out of one slice of the reserved run); a ranking that is not the manifest's (a made-up arm put into one
  slice). After each was undone the manifest verified again.
- **The three judges' figures, against unit J2's reading of the same runs** (`judges_student.py`, another code:
  for each query a pair without a grade touches, its envelope takes the grades that are worst and that are best
  for the arm; this one measures both runs under every assignment of the grades and folds the figures). The stores
  as they are: every pair of the first judge and of the judge beside has a grade; **one pair of the judge of
  another family has none after its two further requests** (unit J2's record), so that judge's figures were read
  under each of the four grades it could have (four assignments, eight measures). All 24 rows compared (three
  judges; the chosen checkpoint at 256 and 128, the October student and the stock model at 256; both runs) are
  **equal in every stored digit**: the primary, confirming and guard differences and both ends of both
  intervals, the ranges under the four grades among them (the largest deviation is 0.0), and the conditions
  agree on both intervals. The table below has the chosen checkpoint's rows; the primary difference at 256 on the
  whole corpus is what unit J2's document prints (+10.95, +6.86, +10.80).
- **The outcome of that rehearsal**: the conditions hold by the first judge and by the judge of another family at 256
  and at 128 on both runs, on both intervals, and the rehearsal's verdict is "proposed" at both widths. **These are
  tuning figures, read again: the selection's figures and no claim** (the tuning report's section 8). The stores this
  rehearsal reads cannot be accounted for by their logs, by design: the first judge's view began as a copy of the
  benchmark's store, and every pooled pair was graded before, under another run's name. So it exercises the reading of
  the figures, the outcomes and the verdict, **not the admission of a store by its log**: its result says
  `the_stores_are_admitted_by_their_logs: false`, and rehearsal c is the one that exercises the admission.
- **The first judge's figures apart** are the tuning report's (its section 5): the chosen checkpoint at 256 has
  +27.50 on Chronicle's 46 queries and +6.47 on Haystack's 170, and +9.33 without the 14 queries whose text a
  training passage holds; at 128, +25.70 and +6.27; at 768, +28.02 and +8.82.
- **A grade taken away** (`d-ungrade`). In the first judge's copy, one pair that stands in the chosen checkpoint's top
  lists at 256 on both runs (one of 673 such pairs; its grade was 1) had its answer replaced by three answers without
  a grade: the state of a pair that has had its further requests. The scoring read that judge under each of the four
  grades, as it read the judge of another family for its own pair (18 measures in all). Under the pair's real grade
  the first judge's figures are **exactly the unit's stored tuning reading** (`student.json`, written
  2026-12-05T22:06:56Z) for the four arms compared, on both runs, the figure without the queries a training passage
  holds among them (for the chosen checkpoint at 256: +10.95; +27.50 and +6.47 apart; +9.33), and the 24 rows equal
  unit J2's reading again. The folded figures contain them: the chosen checkpoint's primary difference at 256 is
  printed as +10.94 to +10.99 on the whole corpus and as +10.66 to +10.72 on the reserved run; six of the sixteen
  figures of an arm on a run hold a range, those of the chosen model's three widths. Every condition holds under every
  grade, so the outcome by the first judge is "the conditions hold" still.
- **A slice without a value** (`d-no-value`, with the scripts at `4e0857cfd`: section 8). In the three copies every
  grade above 0 of a pooled pair of H was set to 0 (965, 717 and 307 grades of the 7,546 pooled pairs), so that no
  query of H has anything relevant in its pool. The manifest was written and resumed and the five refusals held as
  before. The scoring went through: for each judge the guard has no comparison (170 scored queries, none with a
  value), its condition does not hold while the primary and the confirming conditions do, and the words of the three
  measures are "holds; holds; no query has a value". The outcome by each judge at both widths is **"not shown either
  way"** and the verdict of both widths **"not proposed"**; the tables print "no query has a value" in H's cells and
  nothing ends on them. (The judge of another family's own pair without a grade is of a Chronicle query: its four
  assignments were measured here too.)
- **A second scoring** was refused each time ("a run is scored once") and left the result as it was.
- **What it would have caught.** A manifest that an unrelated file satisfies; a scoring with other arms, without
  the chosen arm, over a changed table, with a judge's view of other runs, or twice; a reading under each grade
  that is not the reading itself; a figure of the final reading that differs from the same figure of another
  code over the same grades.

| Judge | R+T nDCG@10 of the chosen checkpoint at 256: whole corpus; reserved run | At 128 | The same in unit J2's reading | Outcome at 256; at 128 |
|---|---|---|---|---|
| The first judge | +10.95; +10.66 | +10.41; +8.79 | equal | the conditions hold; the conditions hold |
| The judge of another family | +6.86; +6.13 | +6.10 to +6.13; +5.14 to +5.15 | equal, the ranges too | the conditions hold; the conditions hold |
| The judge beside | +10.80; +10.55 | +7.84; +7.53 | equal | the conditions hold; the conditions hold |

## 6. The serving check (the plan's A10) **[R]**

`student-env/serving_check.sh 7 18431 try-1` (GPU 7, 01:17 to 01:25 UTC; `student_serving.py`: `texts`,
`provision`, `harness`, `served` for each width, `compare`).

- **What it read.** The chosen run's delivered directory (twelve files, the identity of the choice). The public
  texts: unit U2's 303 texts by its rule, from the tracked Markdown of this repository at `ec328fbf3` outside
  `docs/drafts/` (the list has the record's digest, `07a597e1…`), then six long texts (the six longest files, cut
  to 24,000 characters: 5,592 to 6,412 tokens) and six texts with one of the stock tokenizer's multimodal
  placeholder strings in them (image, audio, video). Seven of the 315 texts have more than 2,048 tokens, the
  trainer's limit; none has more than the server's 8,192.
- **How it was served.** By the campaign's launcher (`nix/pkg/chronicle/model-runtime.py` at `9b1a33524`, the line
  that holds unit U2's correction) and the packaged runtime of unit U2's record (vLLM 0.34.0), with **an identity
  made for the check and named as that**: the repository `local/b3-serving-check` and a revision that is a digest
  of the delivered record's identity; neither names a repository of a hub or a commit. `provision` made the
  weights directory the launcher verifies before it serves (twelve files, 1.1 GB, each hashed against the
  delivered record while it was copied). One start for each width: the manifest of 768 is the deployed shape (the
  native dimensions, not sent); those of 256 and 128 state the width as their dimensions, sent, under the native
  768, for which the launcher has the server cut and normalise every answer. Each start was whole: ready in 100
  to 138 seconds, 80 requests, every answer stamped with the manifest's id, no text refused, the server ended on
  the first signal, and the GPU's memory and the port were free afterwards.
- **What it printed.** The served vector of a text against the harness's (its first N components, normalised) is
  in the table below. A query's ten nearest share at least nine documents at every width (9.91 to 9.94 of ten on
  average). The six long texts: every one answered at every width, smallest cosine 0.99998. The six texts with a
  placeholder: every one answered, smallest cosine 0.99991. The served vectors' norms are within 1e-7 of 1.

| Width | Largest difference of a component | Smallest cosine of one text | First percentile | Median | Queries of 303 whose ten nearest documents are the same set; in the same order; whose nearest is the same | The same with served queries against the harness's documents |
|---|---:|---:|---:|---:|---|---|
| 768 | 0.0042 | 0.99950 | 0.99972 | 0.99994 | 279; 202; 303 | 286; 223; 303 |
| 256 | 0.0061 | 0.99957 | 0.99977 | 0.99995 | 279; 206; 303 | 284; 236; 303 |
| 128 | 0.0079 | 0.99960 | 0.99982 | 0.99996 | 276; 189; 303 | 285; 210; 303 |

- **What it is, and is not.** A reported figure without a threshold (A10). It says that this checkpoint, served
  as the deployment serves, gives vectors that differ from the harness's by the arithmetic of two engines (the
  harness's own controls put two computations of one model at 0.9996 or more, plan 12.6), that the server takes
  texts beyond the trainer's 2,048 tokens and texts with a placeholder token, and that the cut to 256 and 128 by
  the server is the cut the harness scores. It does not say that a rollout is ready: that still needs an identity
  for weights without a repository, the index's approximation and the served vectors of the corpus (A10).
- **What it would have caught.** A delivered directory the launcher refuses or vLLM cannot load as text only; a
  server whose cut or normalisation at 256 or 128 is not the harness's; a text the server refuses that the
  harness scored; a prefix that differs between the two paths.

## 7. What no rehearsal ran, and why

- **The scan of the real transcripts.** It reads the calls of the window, of which nothing is embedded, ranked,
  graded, printed or written before the word. (Their records of the window's first hours were parsed in memory
  on 2026-12-05, by the plan's counting and by stage 0's two scans, which kept no call: the plan's A3.)
  What changed in `scan_transcripts.py` after the review (the list of the files its outputs were made from, the
  instant it began) ran on the made-up trees; how a file is found and read did not change, and the same
  functions read the real roots twice in stage 0 (12,784 and 12,794 files, about 7 seconds each). The bounds of the
  final test's scan are the benchmark's own (50,000 files, lines of 256 MiB, an hour).
- **A call with a filter.** The made-up calls carry a limit and nothing else. The candidates' rule for a call
  that names a project or asks for archived records is the benchmark's own function
  (`prepare_run.slice_queries`), which the lay-out calls unchanged and which ran on the real calls of the tuning
  split; that part of it did not run in a rehearsal.
- **The three judges' existing views.** In the final test each judge grades into the view it has, which holds
  the tuning runs' grades and log; in rehearsal c each view was made new, and in rehearsal d the stores were
  copies that nothing was appended to. Read here without a GPU **[R]**: with the model directory and the options
  file the launcher names, a writer passes the store's check of writers (`judge.checked_judge`) on each of the
  three real views, and each view's `options.json` equals that file. A second run was added to a view that
  holds grades, and the same options given to it again, in rehearsal c.
- **The commands of the final test by their own names.** `final_prepare.py queries`, `draw`, `write` and
  `manifest` and `student_rule.py final` take the constant setting and refuse a rehearsal's copies, so a
  rehearsal calls the functions under them with its own setting. The commands themselves run in the unit's tests
  on made-up tables (`test_final_run.py`, `test_final_prepare.py`).
- **A pair without a grade in a grading made here.** No answer of rehearsal c lacked one, so its passes that ask
  again asked nothing. The pass asked a real pair of the first judge in stage 2 (one request, graded), and unit
  J2 ran it on the store of the judge of another family (four requests for three pairs; one pair still has no
  grade); the count from the store over several calls and runs is in the tests (`test_student_regrade.py`,
  `test_student_reading.py`), and the reading under each grade ran on real stores in rehearsal d.
- **The size.** The final pool is several times rehearsal c's 7,795 pairs a judge. At c's rates, for 40,000
  pairs a judge (about 250 queries), with the loading: the first judge 0.2 GPU-hours, the judge beside 0.8, the
  judge of another family 6 (one sequence at a time, two GPUs an instance; 8 at the rate unit J2 measured on the
  tuning queries), the writer, the vectors and the rankings under one: 7 to 10 GPU-hours **[I]**, as the plan's
  12.8 estimated before the rehearsal.
- **The serving check at the size of an index.** 315 texts, by exact search (section 6).

## 8. What changed in the scripts after rehearsals c and d ran, and how it was checked

Rehearsals c, d (the stores as they are) and d (a grade taken away) ran with the scripts at `3339e8770`; of the last,
the steps after its scoring (the refusal of a second scoring, the comparison, the tables) ran after the two commits
below, so its tables are the mended printer's. Then:

- `1b543e3f6` merged unit J2's last commit, texts only: the code of `judge.py` without its docstrings is the same
  **[R]** (compared as syntax trees).
- `4e0857cfd` holds four kinds of small corrections, each found by reading a rehearsal's output or by the whole suite
  of tests, which had not been run as a whole since the three judges came:
  1. **The one-sequence loading options of the judge of another family moved** from `judge-options/` to `student-env/`
     (the same content: unit J2's checked-in options of the model with one sequence at a time, which is what that
     judge's view holds). `judge-options/` is unit J2's, and its test holds that directory to its three files: that
     test had failed since the file was added there, and the whole suite showed it. The judges' options are now named
     by their paths below the scripts' directory.
  2. **The outcome that is neither "the conditions hold" nor "a loss is shown" is named "not shown either way"** (the
     plan's 12.8), not by the words A11 has for the primary measure alone ("not decided at this number of queries"): a
     guard or a confirming measure that is not held, or a measure without a value, is of this kind too, and that is no
     matter of the number of queries.
  3. The tables print an end of an interval that differs with a grade in brackets (rehearsal d had printed "-0.47 to
     -0.42 to +5.08 to +5.11"), a baseline without a sign, and a figure that has a value under some grades only as
     that (the printer ended on a made-up result of that kind; the scoring itself does not).
  4. No default parameter in two functions (the repository's rule); the launcher reads the campaign's root session
     from `env/`, beside the launchers, not from a scratch directory.
- Checked **[R]**: each new case failed first against the code before (`logs/corrections/last-edits-before.log`); the
  whole suite passes in both environments (351 tests; the system's Python skips the one that needs numpy); the
  launcher's lists of the final test and of rehearsal c, made again, differ from those made before only in the path of
  the moved options file (8 of the 79 jobs and 6 of the 77: the options and the gradings of that judge); with the
  final list's own arguments a writer passes the check of writers on each of the three real views (section 7);
  rehearsals a and b were run again (`ab-3`: every step's record is the earlier run's); **the third scoring of
  rehearsal d (a slice without a value) ran with these scripts**, from its manifest to its tables.
- Not run again with them: rehearsal c (GPUs). Nothing of what changed is on its path but the label of an outcome it
  did not reach, the path of the options file (the same content, read by the same reader when the list is made and
  when the manifest is written) and one function's signature, which rehearsal d's manifest, its second writing and its
  scoring call.

## 9. What stage 3 is, after these

One list of jobs, made and started by the operator after 2026-12-08T01:00:00Z (amended: 12.10) and the coordinator's
word (`student-env/README.md`, "Stage 3"):

    python3 stage3_jobs.py $S/tmp/stage3-jobs.json final 3
    python3 gpu_queue.py $S/tmp/stage3-jobs.json 1,2,3,4,5,6 $S/logs/stage3-queue.status 4

and the serving check beside it (`serving_check.sh`), on the GPUs and with as many jobs side by side as the
coordinator names then. The list holds the scan, the queries, the slices, the manifest, the vectors, the
rankings, the pools, the three judges and the scoring in the order of section 4; each step refuses what the
plan's 12.8 says it refuses; no commit is made in the repository between the manifest and the scoring. The result
is `student/final/final.json`, written once.

## 10. Evidence

Everything is under the private data directory (`student/`), none of it in the repository:

- `rehearsals/ab-2`, `ab-3`, `c-1`, `d-plain`, `d-ungrade`, `d-no-value`: each a scratch copy with its
  `record.jsonl` (one line a step: what it read and printed), its manifest, its `rehearsal.json` and, for d,
  `tables.md`; `rehearsals/ab-1` is the first try of b, stopped at the refusal that fixed the order.
- `logs/rehearsal-*.log` and `.status` (a job of rehearsal c each; its tables are `rehearsal-c-1-tables.log`);
  `logs/rehearsal-c-1-queue.status`.
- `serving/try-1/`: `steps.log`, each step's output, `compare.json`.
- `logs/corrections/`: for each correction of the review the log of its new cases against the code before it
  (they fail there for the reason the review gave) and after; `last-edits-before.log`; `final-plain.log` and
  `final-quality.log`, the whole suite at the last commit of the scripts.
- The scripts: `student_rehearsal.py`, `student_final_tables.py`, `student_serving.py`,
  `student-env/stage3_jobs.py`, `serving_check.sh` (commit `3339e8770`, as amended by `4e0857cfd`).

## 11. The four rehearsals again, on the head that stays (`98bfc6386`, 2026-12-06) **[R]**

After the reviewer's two checks of the final test's code (the plan's 12.9, and the four points of the close that
followed it) the four rehearsals ran again, once each and by the coordinator's word, on `98bfc6386`, between 07:55
and 10:35 UTC. Nothing was repeated and nothing was changed between them. As before: made-up transcripts, a made-up
dataset of queries, and new or copied stores; nothing ran on the real transcripts or on the benchmark's file of
queries, and the clusters of the tuning queries came from the table of the tuning rows alone. Sections 2 to 5 are
those rehearsals on the earlier code and stand as they were written; this section is what the code that stays
showed. All four passed at their first run.

| Rehearsal | What ran | Counts | Duration | Passed |
|---|---|---|---|---|
| (a) and (b), `ab-4` | the scratch copies, the made-up tree and dataset, the scan (four workers), the lay-out of the queries; the draw, the reserved run, the two slices with a stub and a stop | 3,778 files and sessions, 70 calls; 60 queries (12 held-out, 48 later); R 28, T 32, H 32 scored; no call with a refused filter; 1,559,801 eligible pieces, 3,000 drawn a slice; S2 3,000 and S2r 2,948 queries; all seven steps of the slices | 109 s | yes: every count is what was fabricated, and every step's record equals that of 03:01 UTC but for the two new counts of calls removed for their filter (none) |
| (c), `c-2` | the launcher's list of a rehearsal, written once by `stage3_jobs.py` and run by `gpu_queue.py` under its claim, CPU jobs one at a time: the writer, four models' query vectors, the rankings of seventeen lists, three judges into new stores through `final_writers.py`, the scoring, the tables | 77 jobs, 40 on GPUs; S2 2,451 and S2r 2,431 queries; 5,444 and 2,351 pooled pairs, 7,795 a judge; 8 parts graded and 6 merges; no answer without a grade; each store: 2 gradings, 7,795 pairs sent, 4 records of the run's jobs, 7,795 answers bound to them | 45 min 51 s; GPUs 1 to 6 for 31 min, 2.08 GPU-hours of jobs; the scoring 767 s | yes: 77 of 77 jobs ended 0 at the first run; each of the three stores admitted by its log and by the run's own records |
| (d), `d2-plain` | the scan, `dress`, the audit, the manifest twice, the refusals, the scoring, a second scoring, the comparison with unit J2's reading, the tables | 224 queries in 49 clusters; 37 lists; five refusals of five; 12 measures; 24 of 24 rows equal to unit J2's reading in every stored digit | 32 min 13 s; the scoring 1,571 s | yes |
| (d), `d2-ungrade` | the same, with one pair's grade taken away in the first judge's copy | one of 673 pairs, its grade was 1; five refusals of five; 18 measures; 24 of 24 rows; under the pair's real grade exactly the stored tuning figures of four arms | 45 min 31 s; the scoring 2,429 s | yes |
| (d), `d2-no-value` | the same, with every grade above 0 of a pooled pair of H set to 0, and no comparison | 965, 717 and 307 grades of the 7,546 pooled pairs of H set to 0; five refusals of five; 12 measures; 170 scored queries of H, none with a value | 30 min 51 s; the scoring 1,560 s | yes: by each judge the outcome at both widths is "not shown either way", and the verdict "not proposed" |

- **What had changed and had not run, and ran here.** The list of a rehearsal's jobs (its place
  `<directory>/jobs.json`, written once; its scan step; its twenty jobs of `final_writers.py`) and the queue's claim
  of it: (c). The writers on real gradings, with the three files of a part held together (the plan's 12.9, point 4,
  and the close's Y1): each of the 8 parts has the writers' record with the digest of unit J2's record beside it,
  and each of the 6 merges took its parts by it. The binding of a store's answers to the run's records: each of
  the three stores, the first judge's among them, whose new view begins with 20,408 earlier answers that are of
  no pooled pair. The manifest's new members: 19 files of the corpus's payload (the texts, Haystack's records,
  and the vectors of four models with their records) and the chosen run's training table by its 9 parts; written
  in 31 s in (c) and computed again by every refusal and scoring. `student_rehearsal.py dress`: in each of (d)'s
  three runs it dressed the frozen runs, took the 224 tuning queries' 49 clusters from the table of the tuning
  rows alone, and gave the reserved run the four models' records and links that the scoring now requires; the
  figures it led to are the earlier ones to the last digit. The scans' rule: each rehearsal's scan passed
  `final_prepare.own_directory` for its own `scan` (the final test's `scans/final` is held by the same rule and by
  the unit's cases; no rehearsal can run the final test's scan). The scoring's claim: made and ended in each of
  the four scorings, and none was left.
- **(c), what is new beside the counts.** The list's scan runs with eight workers (the launcher's bound for the
  final scan): on the made-up tree they ran for 2 s. GPU-hours of jobs: the writer 0.10, the vectors 0.13, the
  rankings 0.10, the first judge 0.09, the judge beside 0.25, the judge of another family 1.42 (two instances of
  two GPUs; 2,722 pairs an instance in 544 s of grading after 218 s of loading). The GPUs were free again at
  08:30:43 UTC, when the last judge's job ended; the scoring and the tables need none. As in section 4, the figures
  of (c) are of the operator's made-up queries and are evidence of nothing but that the list runs.
- **(d), the figures.** By `d2-plain` and `d2-ungrade` the chosen checkpoint's primary difference at 256 on the
  whole corpus is +10.95, +6.86 and +10.80 by the three judges, as in section 5's table and in unit J2's document,
  and the other rows of that table are the same too; the judge of another family's own pair without a grade was
  read under its four grades again. These are the tuning figures read again: selection figures and no claim. The
  lookup of clusters had read the benchmark's whole file of queries when those figures were first made (the plan's
  12.9, point 8); read from the table of the tuning rows alone, every one of the 24 rows, both ends of both
  intervals among them, is what it was.
- **(d), a grade taken away and a slice without a value.** As in section 5. With one pair's grade taken away in
  the first judge's copy (one of the 673 pairs of the chosen checkpoint's top lists at 256 on both runs; its grade
  was 1), that judge was read under each of the four grades: under the real one its figures are exactly the unit's
  stored tuning reading for the four arms compared, on both runs, the figure without the queries a training
  passage holds among them (the chosen checkpoint at 256: +10.95; +27.50 and +6.47 apart; +9.33); the folded
  figures contain them; every condition holds under every grade. With every grade above 0 of a pooled pair of H
  set to 0, the guard has no comparison (170 scored queries, none with a value) while the primary and the
  confirming conditions hold: the outcome by each judge at both widths is "not shown either way", the verdict
  "not proposed", and the tables print "no query has a value". In all three runs the manifest was written and,
  written again, resumed; the five refusals each named what was changed and wrote nothing; a second scoring was
  refused ("a run is scored once") and left the result as it was. None of the three admits a store by its log
  (their stores are copies, by design): that is (c)'s.
- **What is still not rehearsed** is what section 7 lists: the scan of the real transcripts, gradings into the
  three existing views, a call with a filter (no made-up call has one that the parser refuses; the unit's case
  covers the lay-out), a pair without a grade in a grading made in a rehearsal, the final test's commands by
  their own names, and the size.
