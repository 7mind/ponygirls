# A student for 256 (and 128) dimensions: the final test

Unit B3 of the campaign "embedding models", part B, stage 3: the final test, run once (2026-12-06, 22:51 UTC, to
2026-12-07, 01:31 UTC). The plan is `student-training-plan.md` beside this file: its section 6 is the test, its
section 12 the rulings and the amendments A1 to A12, 12.7 an answer of a judge without a grade, 12.8 whose grades
decide, 12.9 what the code holds after the reviewer's check, 12.10 the window's end. The training and the choice
are in `student-results-tuning.md`, the rehearsals in `student-rehearsals.md`. This file reports what the run
wrote; it scores nothing again and changes nothing.

Aggregates only: no query, no piece, no record, no answer of a judge, no id of a session or of a query. Marks as
in the plan: **[R]** read or run, **[D]** a definition, **[I]** inferred. "The harness" is
`scripts/embedding-benchmark/`; "the corpus" is the benchmark's sample (3,953 sessions, 1,858,117 pieces); "the
reserved corpus" is its 1,532 sessions of families none of whose sessions was trained on; "the start" is the
October stage-1 student; "the chosen checkpoint" is recipe LK, seed 1, as recorded on 2026-12-05T22:11:08Z.
Values of measures are points of the 0 to 100 scale; a difference is to the stock model at 768 dimensions
(`eg2-768`) over the same queries. R′, T′, H′, S2 and S2r are the plan's names; the scoring's tables call them R,
T, H and S.

## 1. Outcome

**The rule's conditions hold for the chosen checkpoint at 256 and at 128 dimensions, by the first judge's grades
and by the grades of the judge of another family: the verdict the scoring wrote is "proposed" at both widths**
**[R]** (`student/final/final.json`, written once at 2026-12-07T01:31:11Z).

The owner's decision that the verdict is read by (inbox answer Q477, quoted in the plan's 12.8): "Both: the rule
must hold by the first judge's grades, as fixed, and its three conditions must also hold by the grades of the
judge of another family (the large Mistral). Qwen3.8's figures are printed beside. If the two disagree, the
student is not proposed and the report shows both." The two do not disagree: each of the two deciding judges'
outcomes is "the conditions hold" at each width. The judge beside: "the conditions hold" at each width too.

No judge's reading was withheld. The first judge and the judge beside left no pair without a grade. The judge of
another family left **2** pairs without a grade after their two further requests; its figures were measured under
each of the 16 assignments of grades those two pairs could have, and every condition holds under all 16 (section
4). The three stores were admitted by their logs and by the run's records of what each writer appended.

The three conditions **[D]**: primary, nDCG@10 over R′+T′, a difference of at least −1.0 with the interval's
lower end at least −2.0; confirming, recall@10 of the source passage over S2, the same bounds; guard, nDCG@10
over H′, an interval not entirely below zero. The rule is read on the whole corpus, on the interval that
resamples clusters (A11). In the table: difference (clustered interval); a figure that differs with the grades of
the two pairs is given as its least and most, an interval's end that differs in square brackets.

| Judge, width | Outcome | Primary, R′+T′: whole corpus | Primary: reserved run | Guard, H′ |
|---|---|---|---|---|
| The first judge, 256 | the conditions hold | +12.66 (+9.33 to +16.12) | +11.68 (+8.28 to +15.28) | +22.59 (+16.75 to +28.70) |
| The first judge, 128 | the conditions hold | +9.46 (+6.23 to +12.65) | +7.78 (+4.55 to +11.00) | +26.64 (+21.02 to +32.38) |
| The judge of another family, 256 | the conditions hold | +8.02 to +8.03 ([+4.82 to +4.84] to [+10.86 to +10.87]) | +4.99 (+2.04 to +7.98) | +27.51 (+22.06 to +32.73) |
| The judge of another family, 128 | the conditions hold | +5.48 to +5.50 ([+3.05 to +3.08] to [+7.80 to +7.81]) | +2.89 (−0.42 to +6.18) | +29.13 (+22.94 to +35.37) |
| The judge beside, 256 | the conditions hold | +13.87 (+10.30 to +17.52) | +11.44 (+7.92 to +15.11) | +22.15 (+15.46 to +28.40) |
| The judge beside, 128 | the conditions hold | +7.50 (+4.22 to +10.81) | +6.92 (+3.39 to +10.25) | +21.48 (+14.44 to +28.28) |

The confirming condition needs no judge and is the same for all three: S2 on the whole corpus **+12.81 (+11.10 to
+14.61)** at 256 and **+7.10 (+5.40 to +8.91)** at 128; S2r on the reserved corpus +9.87 (+8.29 to +11.53) and
+5.55 (+3.97 to +7.13). H′ is over Haystack's records, which the reserved run does not restrict: its figure is the
same in both runs.

What the figures are over **[R]**: 240 distinct queries (93 held out by the benchmark, 147 first asked in the
window); R′+T′ 226 scored queries in 47 clusters (R′ 65, T′ 161); H′ 125 scored queries; S2 2,451 queries in 1,342
clusters, S2r 2,431 in 878. Queries with a value: the primary 226 of 226 by the first judge, 226 (whole corpus) and
225 (reserved run) by the judge of another family, 220 and 218 by the judge beside; the guard 116, 118 and 100 of
125 (section 4).

- **In the reserved run** the three conditions hold as well, by each judge at each width. By the judge of another
  family at 128 the primary interval there reaches below zero (−0.42): within the rule's bounds, and no gain shown.
- **The stock model at 256** does not hold the conditions by any judge: primary −4.12 (−5.79 to −2.44), −2.46
  (−4.39 to −0.56) and −5.44 (−7.37 to −3.55); confirming −6.32 (−7.60 to −5.08) (section 6).
- **The benchmark's controls**: the random arm is far below by each judge; the baseline against itself is 0.00 for
  the two judges for whom it was read (the first judge and the judge beside) and was not read for the judge of
  another family (section 6).
- **The run**: 78 jobs of one list, none failed, none started again, nothing removed; scripts' commit
  `59f5eef8276e9916d9e4147ff67ca0ad8a0ed389`, which is the manifest's and the result's (section 2).
- **This is the rule's outcome and no more.** What it means in the plan's words, what it does not show and what
  is not established are in section 9. The proposal itself is the coordinator's to put to the owner.

## 2. The run and its provenance

- **By whose word, and when.** The owner's decision (inbox answer Q500, recorded 2026-12-06T21:58:09Z; the plan's
  12.10) fixed the end of the window of the later queries at 2026-12-06T21:58:09Z, where ruling 5 and A4 had
  2026-12-08T01:00:00Z. The coordinator's word, given at 22:48 UTC by the coordinator's own account, let the run
  start. The change of the one constant (`final_prepare.WINDOW_END`) and of the texts that name it was made by
  another author and approved by a reviewer of the second model family (commits `8be862e32` and `59f5eef82`). The
  rule's conditions, the slices, the arms, the judges and the form of the manifest did not change; of the manifest
  the value of its window did. **The window** is 2026-12-05T01:00:00Z to 2026-12-06T21:58:09Z.
- **Before the start [R]** (22:49 to 22:51 UTC): the worktree clean at `59f5eef82`, no bytecode directory under
  `scripts/`; the launchers under `student/env/` equal to the repository's `student-env/` (one, `stage3_jobs.py`,
  differed by the text that names the window's end and was copied from the repository); no directory or file of a
  final run present (no `final/`, `runs/final`, `runs/final-reserved`, `scans/final`, list of jobs, or claim);
  each judge's view passed the writer's own check with the list's arguments; GPUs 1 to 7 without memory in use.
- **The list**: `stage3_jobs.py final 3`, written once at 22:50:59Z: **78 jobs**, 42 on GPUs, 8 of them on two
  GPUs (the judge of another family: three instances of two GPUs for each run's grading, one for each re-asking).
- **The queue**: `gpu_queue.py <list> 1,2,3,4,5,6 <status> 4` (GPUs 1 to 6; at most four CPU jobs side by side: the
  README's numbers), started at 22:51:33Z in a systemd user scope of the coordinator's making, in place of the
  README's `nohup setsid` (section 8). Its last line: "queue ended: 78 done, 0 failed (), 0 not started", at
  2026-12-07T01:31:16Z. **No job failed, none was started again, nothing was removed, no claim was left** **[R]**
  (after the end: no claim of the list, of a store or of the scoring exists).
- **The order, as the plan's 12.8 fixes it [R]** (the end of each job in the queue's status file, UTC). Before
  the manifest: the scan 22:51:48; the queries 22:51:54; the reserved run laid out 22:51:59; the draw 22:52:14; the
  audit of A2 22:52:51; slice S2 written 22:55:55 and S2r 22:59:01; **the manifest 22:59:49**, before anything was
  embedded, ranked or graded. The whole run: the four models' query vectors by 23:01:14, its rankings by 23:02:30,
  its pool 23:02:38. The reserved run: its query vectors by 23:02:50, its rankings by 23:03:40, its pool 23:03:48.
  Each judge: the gradings in parts and then the merge, of the whole run and after it of the reserved run, then
  its two re-askings. The first judge's merges 23:09:30 and 23:15:00, its re-askings 23:15:16 and 23:17:56; the
  judge beside's merges 23:29:10 and 23:53:26, its re-askings 23:53:38 and 23:53:45; the judge of another family's
  merges 00:01:11 and 00:20:26 (its last grading part ended 00:20:21), its re-askings 00:24:47 and 00:29:14. The
  three judges' gradings ran side by side. The scoring ended 01:31:11 after 3,716 s (four measures side by side);
  the tables 01:31:11.
- **The manifest** (`student/final/manifest.json`, SHA-256 `5598394b2918ab9e…a66c`, which the result names): the
  window; the recorded choice and the delivered directory; the inputs and the exclusion tables; the training table
  of the chosen run (9 parts, 418,025 queries); the draw; both runs' members; the corpus's payload (19 members:
  the texts of both services, Haystack's records, the four ranking models' vectors with their records); **9 arms**
  and **17 rankings**; the three judges with their models and loading options; the prompt; the scripts' commit
  `59f5eef8276e9916d9e4147ff67ca0ad8a0ed389`. The scoring computes the manifest again and refuses on any
  difference; it wrote its result, and the result names this manifest and this commit.
- **No commit was made on the branch between the manifest and the result**: the head stayed `59f5eef82`.
- **The chosen checkpoint**: run `train/LK-s1`, delivered identity
  `2e08b0ba9f302fb15ba3e9ccdaf62a9fe25493b9eb431114e599bca943aa87e5` (the tuning report's section 6), which the
  manifest and the result name. Its vectors of the corpus are those of stage 2; the final test embedded queries
  only, and the scoring refuses unless each model's query tables came from the directory its corpus tables did.
- **The result**: `student/final/final.json`, 1,056,082 bytes, SHA-256
  `3ad1c6a9fb38660ae65740f59d414dbef0f61f5b9bb87fd84be6f8d2a2134f21`; 10,000 resamples, seed 20261205;
  `student/final/final.started.json` (2026-12-07T00:30:05Z) records what the scoring read beside the manifest.
- **GPUs [R]**: 1 to 6 by the queue, from 22:52 to 00:29 UTC; 7 by the serving check, 22:51:40 to 23:00:34 UTC;
  never GPU 0. The jobs' own time on GPUs is **6.81 GPU-hours** (the sum over the jobs of seconds times GPUs):

| Step | Jobs | GPU-hours |
|---|---:|---:|
| The writer of S2 and S2r | 2 | 0.11 |
| Query vectors, four models, two runs | 8 | 0.14 |
| Rankings (16 on a GPU; the random lists need none) | 20 | 0.12 |
| The first judge: gradings and re-askings | 4 | 0.24 |
| The judge of another family: gradings and re-askings | 8 | 5.48 |
| The judge beside: gradings and re-askings | 4 | 0.71 |

  With the serving check (0.15) about 7.0 GPU-hours; the unit's total is then about 39.9 **[I]** (32.9 before).
  At the end no process of the unit held a GPU **[R]** (GPUs 1 to 7 without memory in use at 01:35 UTC).

## 3. The scan and the queries

- **The scan [R]** (`final_prepare.py scan`: no limit, no tree and no output directory as arguments; 8 workers):
  began 2026-12-06T22:51:33Z, written 22:51:48Z (14.4 s), 53 minutes after the window's end. **13,383 files** found
  and read (510 of main sessions, 12,873 of sub-agents; 25.3 GB), none left unread, none without a session id,
  none with a line that could not be parsed or was too long, none without a time; 12,208 sessions. **505 calls**
  with a time before the window's end (8 calls at or after it were left out). **In the window 179 calls: 83 of
  Chronicle, 96 of Haystack**, the number that the count of 12.10 had given before the decision.
- **One file changed while it was read**: the transcript of a main session whose last record is after the window's
  end. A transcript grows by appending, so what was appended during the scan is timed after the end and is no call
  of the window **[I]**.
- **The queries [R]** (`student/runs/final/queries/record.json`). The campaign's family had 124 sessions in this
  scan; its 12 calls were removed before equal texts were made one (A4).

| | Chronicle | Haystack | Together |
|---|---:|---:|---:|
| Held out by the benchmark | 24 | 74 | 98 |
| Of them asked in the campaign's sessions alone, removed | 1 | 4 | 5 |
| **Held-out queries of the test** | **23** | **70** | **93** |
| First asked in the window | 58 | 96 | 154 |
| Of them asked in the campaign's sessions alone, removed | 2 | 5 | 7 |
| **Later queries of the test** | **56** | **91** | **147** |

  (The services of the removed queries are by subtraction from the counts of stage 0 and of 12.10 **[I]**; the
  record gives 5 and 7.) Dropped because the folded text equals a tuning query, a query of slice S or a written
  training query (A3): **0, 0 and 0**. Calls whose filter the parser refuses (12.9, point 7): **0**; the rule that
  the owner can strike removed nothing. No query was left out for another reason: **240 queries**.
- **Scored and left out [R]**. A query is scored in a slice when it has at least 20 candidates there (the
  benchmark's rule of time and family, with this scan's times, over the same export of the corpus).

| Slice | Queries: held-out; later | Scored: held-out; later | Left out for fewer than 20 candidates |
|---|---|---|---|
| R′, Chronicle's queries on the corpus | 79: 23; 56 | **65**: 21; 44 | 14: 2; 12 |
| T′, Haystack's queries on the corpus | 161: 70; 91 | **161**: 70; 91 | 0 |
| H′, Haystack's queries on its records | 161: 70; 91 | **125**: 65; 60 | 36: 5; 31 |

  The reserved run scores the same queries (65, 161, 125). No query was left out for a pair without a grade: by
  12.7 such a pair is asked again and, if it still has none, read under each grade (section 4). 19 sessions of the
  corpus have another last timestamp in this scan than in the benchmark's: they went on after the export **[I]**.
- **Clusters [R]** (A11: a real query's cluster is the family of its asking session): R′+T′ 226 scored queries in
  **47 clusters**; Chronicle's 65 in 23 and Haystack's 161 in 46; the held-out cohort's 91 in 26 and the later
  cohort's 135 in 25; H′'s 116 queries with a value by the first judge in 42.
- **The new synthetic slices [R]** (A6; slice S's prompt, sampling and filters; the writer is the first judge's
  model). S2: 3,000 pieces drawn by seed 20261207, 2,460 queries written, 9 dropped as equal to a query of slice
  S, none as equal to a tuning query or to a written training query: **2,451 queries** in 1,342 clusters. S2r:
  3,000 pieces of the reserved corpus by seed 20261208, 2,449 written, 8 dropped as equal to a query of S and 10
  as equal to a query of S2: **2,431 queries** in 878 clusters.
- **The audit of A2 [R]** (`student_audit.py queries` over the 1,430,811 training passages; 53 s): of the 240
  query texts **12** are held, folded, by a training passage. They are short: 7 of the 10 queries of one word, 3
  of the 9 of two words, 1 of the 18 of three, 1 of the 27 of four or five, none of the 176 of six words or more;
  969,678 passages hold one or more of them, 968,563 of those a query of one word. Scored queries so held: R′ 5,
  T′ 6 (**11 of the 226**), H′ 5. Nothing is removed for it; section 5 gives the primary figure without them.

## 4. The pools and the three judges

- **The pools [R]**: every one of the 17 lists' ten first places, for each scored query.

| Run | R′ | T′ | H′ | Pairs |
|---|---:|---:|---:|---:|
| Whole corpus | 4,339 | 11,046 | 5,813 | 21,198 |
| Reserved run | 4,404 | 10,858 | 5,813 | 21,075 |

  10,322 pairs of the reserved run are in no list of the whole run; the others are the whole run's pairs, H′'s
  5,813 among them. **31,520 pairs were sent to each judge**; at the end 31,520, 31,518 and 31,520 of them have a
  grade (the first judge, the judge of another family, the judge beside).
- **The judges [R]** (12.8; each graded into part files that were merged whole through `final_writers.py`; prompt
  `1e4258799821a5e1`, temperature 0, at most 96 tokens; vLLM 0.32.0; local models only).

| | The first judge | The judge of another family | The judge beside |
|---|---|---|---|
| Model | `Qwen3-30B-A3B-Instruct-2507` | `Mistral-Small-4-119B-2603` | `Qwen3.8-27B` |
| Its grades decide | yes | yes | no |
| Loading | plain | one sequence at a time; three instances | its checked-in options |
| Pairs sent: whole run; reserved run | 21,198; 10,322 | 21,198; 10,322 | 21,198; 10,322 |
| First answers without a grade | 0; 1 | 2; 6 | 0; 0 |
| Further requests (at most two a pair) | 0; 1 | 4; 8 | 0; 0 |
| Pairs graded by a further request | 0; 1 | 1; 5 | – |
| **Pairs left without a grade** | **0** | **2** (1; 1) | **0** |
| Assignments of grades measured | 1 | 16 | 1 |
| The store's lines before; after | 39,265; 70,786 | 37,848; 69,380 | 37,844; 69,364 |
| Answers of pooled pairs bound to the run's records | 31,521 | 31,532 | 31,520 |
| Seconds of grading (after loading): whole; reserved | 241; 138 | 1,696; 861 (as its records say) | 1,335; 761 |

- **The admission [R]** (12.8, point 5, and 12.9, point 4; `the_stores_are_admitted_by_their_logs` is true). For
  each judge the log accounts for 31,520 pooled pairs in 2 gradings that sent 31,520 pairs and 2 records of asking
  again; the further answers (1, 12, 0) equal the requests of those records; 4 records of the run's jobs hold
  the bytes that every answer of a pooled pair lies in. Each store grew by exactly the pairs sent and the further
  answers (31,521, 31,532 and 31,520 lines).
- **The two pairs without a grade [R]**, both of the judge of another family, each asked twice more with the same
  prompt, options and sampling. One is a pair of the whole run's pool that only the random arm's list holds; the
  other is a pair of the reserved run's pool, in the lists of `eg2-256` and `eg2-128>256`. Neither is in a list of
  the chosen checkpoint or of the baseline. The bound declared beforehand (12.7) is three such pairs of a judge;
  two is within it, and the reading was made under each of the 4 × 4 assignments, 16 measures of each run. A
  figure that differs is given with its least and most: the first pair moves the whole run's differences and
  interval ends of R′+T′ for the chosen checkpoint at 256 and at 128, the widths the rule is read at, by no more
  than about 0.03 points, and those of its 768 arm by up to 0.05 (the lower end of its clustered interval); the
  baseline's level is 37.67 to 37.72. It does so through the ideal ranking of its query **[I]**. The second pair
  moves the reserved run's figures of `eg2-256` (−2.68 to −2.62) and nothing of the chosen checkpoint at two
  decimals. **For the chosen checkpoint every condition, each outcome and the verdict are the same under all
  16.** Of the other arms one word differs with the grade: for `eg2-256` in the reserved run the primary measure
  reads "a loss is shown" under some grades and "not decided at this number of queries" under the others (the
  interval's upper end is −1.01 to −0.99); its condition fails under all.
- **Scored queries without a value [R]**: nDCG is not defined for a query none of whose pooled pairs has a grade
  above 0 by that judge (A6, A7: "over the queries for which the measure is defined").

| Queries without a value, of the scored | The first judge | The judge of another family | The judge beside |
|---|---:|---:|---:|
| R′+T′, whole corpus (of 226) | 0 | 0 | 6 |
| R′+T′, reserved run (of 226) | 0 | 1 | 8 |
| H′ (of 125) | 9 | 7 | 25 |

  With such a query counted as zero for every arm the chosen checkpoint's differences at 256 are: the guard
  +20.96, +25.97 and +17.72 (where the table of section 1 has +22.59, +27.51 and +22.15); the primary by the judge
  beside +13.50 (whole) and +11.03 (reserved); by the judge of another family in the reserved run +4.97. Section
  10 has that table for every arm.

## 5. The chosen checkpoint: the services, the cohorts and the audit apart

All on the whole corpus, as difference (clustered interval); the tables of section 10 give the interval over
single queries beside. None of these is a condition of the rule: the rule is read on R′+T′ together.

**At 256 dimensions [R]**

| R′+T′ nDCG@10 | Queries; clusters | The first judge | The judge of another family | The judge beside |
|---|---|---|---|---|
| All scored queries (the rule) | 226; 47 | +12.66 (+9.33 to +16.12) | +8.02 to +8.03 ([+4.82 to +4.84] to [+10.86 to +10.87]) | +13.87 (+10.30 to +17.52) |
| R′, Chronicle's queries | 65; 23 | +20.61 (+13.59 to +26.89) | +16.38 (+11.42 to +21.32) | +22.79 (+14.11 to +31.23) |
| T′, Haystack's queries | 161; 46 | +9.45 (+6.21 to +12.80) | +4.64 to +4.66 ([+1.15 to +1.19] to +7.82) | +10.52 (+7.16 to +14.08) |
| The held-out cohort | 91; 26 | +8.61 (+4.31 to +13.36) | +3.63 (−1.18 to +8.52) | +10.54 (+4.86 to +16.53) |
| The later cohort | 135; 25 | +15.39 (+11.40 to +19.90) | +10.98 to +11.00 ([+8.27 to +8.32] to [+13.52 to +13.53]) | +16.17 (+12.40 to +20.66) |
| Without the 11 queries whose text a training passage holds (A2) | 215; 46 | +11.00 (+7.90 to +14.27) | +6.83 to +6.84 ([+3.64 to +3.66] to [+9.76 to +9.77]) | +12.09 (+8.73 to +15.54) |

**At 128 dimensions [R]**

| R′+T′ nDCG@10 | Queries; clusters | The first judge | The judge of another family | The judge beside |
|---|---|---|---|---|
| All scored queries (the rule) | 226; 47 | +9.46 (+6.23 to +12.65) | +5.48 to +5.50 ([+3.05 to +3.08] to [+7.80 to +7.81]) | +7.50 (+4.22 to +10.81) |
| R′, Chronicle's queries | 65; 23 | +15.55 (+9.79 to +21.40) | +10.88 (+6.75 to +15.00) | +14.65 (+7.16 to +21.87) |
| T′, Haystack's queries | 161; 46 | +7.01 (+3.45 to +10.58) | +3.30 to +3.33 ([+0.39 to +0.43] to [+6.26 to +6.28]) | +4.81 (+1.25 to +8.77) |
| The held-out cohort | 91; 26 | +8.34 (+3.43 to +13.44) | +3.51 (−0.33 to +7.53) | +4.52 (−1.00 to +10.30) |
| The later cohort | 135; 25 | +10.22 (+6.41 to +14.29) | +6.81 to +6.84 ([+3.86 to +3.91] to [+9.70 to +9.71]) | +9.56 (+6.08 to +13.63) |
| Without the 11 queries whose text a training passage holds (A2) | 215; 46 | +8.07 (+5.18 to +11.07) | +4.45 to +4.46 ([+2.02 to +2.05] to [+6.78 to +6.80]) | +5.69 (+2.60 to +8.83) |

(The judge beside has a value for 220 of the 226: 60 of R′, 160 of T′; 90 and 130 by cohort; 209 without the 11.)

**The guard H′ by cohort [R]** (queries with a value: 62 and 54 by the first judge, 63 and 55, 56 and 44)

| H′ nDCG@10 | The first judge | The judge of another family | The judge beside |
|---|---|---|---|
| 256, the held-out cohort | +28.63 (+23.65 to +33.53) | +30.22 (+22.21 to +36.90) | +25.79 (+15.08 to +33.82) |
| 256, the later cohort | +15.64 (+6.08 to +26.47) | +24.41 (+17.88 to +31.24) | +17.52 (+9.56 to +25.38) |
| 128, the held-out cohort | +32.29 (+26.12 to +37.76) | +29.19 (+19.41 to +37.71) | +25.41 (+14.69 to +33.59) |
| 128, the later cohort | +20.17 (+12.77 to +29.15) | +29.06 (+21.31 to +37.86) | +16.48 (+7.17 to +26.49) |

What the tables show, and no more:

- **The baseline's levels differ by judge**: R′+T′ 49.04 by the first judge, 37.67 to 37.72 by the judge of another
  family, 45.04 by the judge beside; R′ alone 33.56, 28.91, 28.63; T′ alone 55.29, 41.20 to 41.27, 51.19. The
  judges agree on the sign of every difference of the chosen checkpoint above and on the rule; they do not agree
  on its size (+12.66 against +8.02 to +8.03 at 256).
- **Chronicle's queries carry about half of the pooled difference**: by the first judge at 256, R′'s 65 queries
  give 5.9 of the 12.7 points and T′'s 161 give 6.7 (the tuning split had 5.9 of 10.9 from 46 queries).
- **The cohorts**: by the point estimates of the primary measure the difference is larger on the later queries
  than on the held-out ones, by each judge at both widths; for the guard it is the other way in all six
  comparisons of the table above. No test of a contrast between the cohorts was made. By the judge of another
  family the held-out cohort's primary interval reaches below zero at both widths (−1.18, −0.33), and by the judge
  beside at 128 (−1.00): above the rule's −2.0, and for that cohort alone no gain is shown by them.
- **A2**: without the 11 queries that a training passage holds, the primary difference at 256 is lower by 1.7, 1.2
  and 1.8 points, and its interval stays above zero by each judge at both widths. The same reading for the start
  (`student-256`): +0.86 where all queries give +1.11, by the first judge; for the stock model at 256: −4.35 where
  all give −4.12.

## 6. The other arms, and the benchmark's controls

The nine arms of the manifest **[R]**; whole corpus unless said; difference (clustered interval); P, C, G are
the three conditions on the clustered interval. Section 10 has every arm by each judge in both runs.

| Arm | The first judge: R′+T′ | The judge of another family: R′+T′ | The judge beside: R′+T′ | S2 recall@10 | P, C, G by the three judges |
|---|---|---|---|---|---|
| `eg2-768`, the baseline | 49.04 (level) | 37.67 to 37.72 (level) | 45.04 (level) | 70.13 (level) | – |
| `eg2-256`, stock at 256 | −4.12 (−5.79 to −2.44) | −2.46 (−4.39 to −0.56) | −5.44 (−7.37 to −3.55) | −6.32 (−7.60 to −5.08) | no, no, yes by each |
| `eg2-256>768`, the 256 prefix as index, 768 to rank | −0.04 (−0.11 to −0.00) | −0.03 (−0.08 to +0.00) | +0.04 (+0.00 to +0.13) | −0.08 (−0.21 to +0.00) | yes, yes, yes by each |
| `student-256`, the start (comparison only, Q424) | +1.11 (−1.59 to +3.89) | +1.76 to +1.77 ([−0.74 to −0.73] to +4.19) | −0.08 (−2.93 to +2.77) | +0.16 (−1.46 to +1.80) | all yes; all yes; P no by the judge beside |
| `LK-s1-768`, the chosen checkpoint at 768 | +13.36 (+10.21 to +16.62) | +9.06 to +9.08 ([+5.77 to +5.82] to [+11.94 to +11.95]) | +15.92 (+12.83 to +19.00) | +14.04 (+12.25 to +15.92) | yes, yes, yes by each |
| **`LK-s1-256`** | +12.66 (+9.33 to +16.12) | +8.02 to +8.03 ([+4.82 to +4.84] to [+10.86 to +10.87]) | +13.87 (+10.30 to +17.52) | +12.81 (+11.10 to +14.61) | yes, yes, yes by each |
| **`LK-s1-128`** | +9.46 (+6.23 to +12.65) | +5.48 to +5.50 ([+3.05 to +3.08] to [+7.80 to +7.81]) | +7.50 (+4.22 to +10.81) | +7.10 (+5.40 to +8.91) | yes, yes, yes by each |
| `reference-full`, the teacher at full width | +9.65 (+6.59 to +12.85) | +5.75 to +5.76 ([+2.70 to +2.72] to [+8.79 to +8.80]) | +10.20 (+6.35 to +14.22) | +2.98 (+1.12 to +4.77) | yes, yes, yes by each |
| `random`, the control | −43.56 (−48.34 to −38.46) | −31.30 to −31.10 ([−34.68 to −34.46] to [−27.47 to −27.26]) | −44.18 (−48.81 to −39.45) | −69.85 (−72.17 to −67.44) | no, no, no by each |

- **The words of the scoring for the arms that fail a condition** (whole corpus, primary; confirming; guard):
  stock at 256 "a loss is shown; not held; holds" by the first judge and by the judge beside, "not decided at this
  number of queries; not held; holds" by the judge of another family; the start by the judge beside "not decided
  at this number of queries; holds; holds"; the random arm "a loss is shown; not held; not held" by each.
- **The guard H′ at 256** by the first judge, the judge of another family and the judge beside: stock at 256
  −0.38, +0.29, +1.73; the start +15.70, +17.85, +15.03; the chosen checkpoint +22.59, +27.51, +22.15; the teacher
  +26.08, +22.66, +24.41; the random arm −21.11, −18.37, −25.66.
- **The reserved run's primary** by the three judges: stock at 256 −2.95, −2.68 to −2.62, −5.76; the start +1.06,
  +0.54, +1.29; the chosen checkpoint at 768 +13.37, +7.00, +15.54; at 256 +11.68, +4.99, +11.44; at 128 +7.78,
  +2.89, +6.92; the teacher +8.95, +4.14, +9.40. S2r: stock at 256 −4.36; the start +1.40; the chosen checkpoint
  +11.07, +9.87, +5.55 at 768, 256, 128; the teacher +3.21.
- **The controls of the benchmark [R]**. The random arm: its level is 5.48 (R′+T′ nDCG@10), 0.29 (S2 recall@10)
  and 1.73 (H′) by the first judge, 0.86, 0.29 and 0.89 by the judge beside; every condition fails for it by each
  judge. The baseline against itself: difference 0.00 with the interval 0.00 to 0.00 on R′+T′, S2 and H′, in both
  runs, in the measures of the first judge and of the judge beside. The measures of the judge of another family
  were made in the scratch copies of its 16 assignments; I did not read that member there.
- **Read beside, and no claim**: no interval between two arms other than to the baseline was computed. The
  chosen checkpoint at 256 lies above its teacher at full width on S2 (+12.81 against +2.98) and, by the point
  figures, on R′+T′ by each judge. The writer of S2 is the model that wrote the training queries (section 9).

## 7. The serving check (A10)

Run a second time beside the final test (`student-env/serving_check.sh 7 18431 final`; GPU 7, 2026-12-06,
22:51:40 to 23:00:34 UTC; exit 0), as the first was on 2026-12-06 at 01:17 UTC (the rehearsals' record). The
campaign's launcher was at commit `434fa45366d6` of the campaign's line then (the first check had `9b1a33524`);
the runtime is the same (vLLM 0.34.0); the identity is made for the check, since the delivered weights have no
repository. It compares the vectors that the campaign's model server gives for the chosen checkpoint with the
harness's vectors of the same texts: 315 public texts (303 of unit U2's rule; 6 long; 6 with a placeholder).

| Width | Largest difference of a component | Smallest cosine of one text | First percentile | Median | Of 303 queries: ten nearest the same set; same order; nearest the same | Served queries against the harness's documents |
|---|---:|---:|---:|---:|---|---|
| 768 | 0.0042 | 0.99950 | 0.99972 | 0.99994 | 279; 202; 303 | 286; 223; 303 |
| 256 | 0.0061 | 0.99957 | 0.99977 | 0.99995 | 279; 206; 303 | 284; 236; 303 |
| 128 | 0.0079 | 0.99960 | 0.99982 | 0.99996 | 276; 189; 303 | 285; 210; 303 |

**[R]** The server was whole at each width (ready in 144, 102 and 110 s; 80 requests, none refused; stopped
cleanly, no memory left on the GPU); the ten nearest share at least nine at each width; the long texts' smallest
cosine is 0.99998 and the placeholder texts' 0.99991; the served norms are within 1.1e-7 of 1. Every figure of
the table equals the first check's. **A reported figure without a threshold** (A10): it says that the served vectors
of these texts are the harness's to that closeness, and it does not say that a rollout is ready (section 9).

## 8. What the run did that no rehearsal had done, and what differed

**Done here, and in no rehearsal [R]** (the rehearsals' record, sections 7 and 11, listed what they had not done)

1. **The scan of the real transcripts by the final test's own command.** It ran once, 53 minutes after the
   window's end, complete in 14.4 s: 13,383 files, none unread; one file changed while read (section 3).
2. **The lay-out of the real queries.** 12 calls of the campaign were removed. The other two removals found
   nothing: no query equal to a tuning, synthetic or training query, and no call with a filter that the parser
   refuses. On real data those two paths therefore ran with a count of zero; what they do when they find
   something is shown by the unit's cases on fabricated data only.
3. **The three gradings into the judges' existing stores**, which held the tuning runs' answers (39,265, 37,848
   and 37,844 lines). Each grading was made in parts, merged whole and recorded by `final_writers.py`; each store
   was admitted by its log and by the run's records (section 4). The rehearsals had made new stores.
4. **A reading under 16 assignments of grades.** Pairs without a grade and their further requests were not new:
   at the tuning stage the first judge left one of 39,264 pairs and none after one further request, and the judge
   of another family left three of 37,844 and one after their further requests (the plan's 12.7). Here 9 first
   answers held no grade (1 of the first judge, 8 of the judge of another family); the 13 further requests that
   the rule plans (1, 12 and 0 by judge), made under the stores' claims, gave 7 grades; 2 pairs of the judge of
   another family were left. **What this run did for the first time is the reading under each grade with two
   pairs**: 16 assignments, each measured on both runs, 62 minutes of scoring, where rehearsal (d) on the tuning
   runs took 26 with every pair graded and 40 with one grade taken away by hand (4 assignments).
5. **The size**: 31,520 pairs a judge (the estimate was 40,000) and 240 queries (about 250); 6.81 GPU-hours of
   jobs (7 to 10), 5.48 of them the judge of another family's.
6. **The final test's commands by their own names**, on the real directories: 78 of 78 jobs ended 0 at their first
   run; the manifest was written once and computed again by the scoring; the result was written once.

**Not met by the run, so still shown by rehearsal or by the unit's cases alone**: a call with a refused filter;
a judge with more than three pairs without a grade (the outcome "withheld"); a failed job, a queue started again,
a claim left by a killed job, a scoring that stopped before its result, a refusal of the scoring.

**What differed from the plan or from the README's steps**

1. **The window's end** (12.10): by the owner's decision, made and reviewed before the list was written. The
   queries are 44 hours 58 minutes of calls, where the plan had 72 hours.
2. **How the queue was started**: in a systemd user scope by the coordinator's launcher (`em-b3-final.scope`),
   with the README's command and arguments unchanged, so that it ran outside the session's process tree. The
   queue's own output holds names of jobs only; every job wrote to the unit's private logs.
3. **The serving check ran a second time** (section 7), by the coordinator's word, with the campaign's launcher at
   its commit of that hour. Ruling 6 asks for one check after the choice and before the final test: that was the
   first, and it stands; the second repeats its figures.
4. **One launcher under `student/env/` was replaced before the list was written**: `stage3_jobs.py`, which
   differed from the repository's by the text that names the window's end (the README's first step asks that the
   launchers be equal).
5. **The estimate of the end that I gave the coordinator at 23:02 UTC (00:30 to 01:00 UTC) was exceeded by half an
   hour**: the two pairs without a grade made the judge of another family's measures sixteen-fold. The scoring ran
   four measures side by side for 62 minutes on a host that other units were using.
6. Nothing else differed: no step was left out or reordered, and none was repeated but as the rule plans: the 13
   further requests of pairs without a grade (1, 12 and 0 by judge; 12.7) are the only answers that were asked
   for again. No guard was changed; no file of a store, a run or the manifest was touched by hand; nothing was
   scored a second time.

**One departure of this report's own making**: before I had taken in the coordinator's sentence that nothing
under the private directory is written after the run, I wrote one helper there (`student/plan/b/final_read.py`, a
reader of the result that prints aggregates). It touches no file of the run; it is left where it is. Everything
after it was read without writing there.

## 9. What the outcome means, and what it does not

**In the plan's words** (section 6, "What 'passes' means", with its amendments): "At 256: on queries asked after
everything the student was trained on, its 256-dimension vectors are within the rule's bounds of the stock model's
768 on the real queries, on fresh paraphrases and on Haystack's records; the benchmark then holds nothing against
storing 256 with this student, and the reserved run says whether that also holds for families none of whose
sessions was trained on (corrected: 12, A5). At 128: the same for its first 128 coordinates. (Amended: 12, A6, A7
and A10: by this judge; over the queries for which the measure is defined; offline, on the sample, by exact
search. Amended: 12.8: by the grades of two judges, each by itself.)"

That is what the outcome says, at both widths, by each of the two judges that decide; the reserved run says the
same for the families none of whose sessions was trained on. The rule is a bound against a loss. Beyond the
bound, the primary interval lies above zero on the whole corpus by each of the three judges at both widths, and
in the reserved run by each but the judge of another family at 128 (section 1).

**Whether the student is proposed is the rule's outcome under Q477: "proposed" at 256 and at 128. This report
recommends nothing beyond it; the proposal is the coordinator's to put to the owner.**

**What the outcome does not say, and what is not established**

1. **Not the deployed search (A10).** The test is offline, on the benchmark's sample of the archive, by exact
   cosine search, with Haystack's queries carried to Chronicle's corpus for T′. For a query's candidates the
   benchmark reproduces what `benchmark_eval.chronicle_candidate` and `haystack_candidate` read of its call: for
   R′ a Chronicle call's `after` and `before` bounds (12.9, point 7) and its project; for H′ a Haystack call's
   project and whether it asks for archived records; for T′ the rule of time and family alone. A call with a
   filter that the parser refuses leaves the test, and this run had none. Nothing else of the services' filtering
   was tested, nor the index's approximation, nor the hybrid ranking.
2. **The corpus is not unseen text for the trained student**, in the whole run and in the reserved run alike:
   rule (e) removes a training passage that equals a corpus piece, and near-equal text stays (41.0 % of the long
   lines of sampled training passages are lines of corpus pieces: the tuning report's section 8). The reserved
   run removes the families that were trained on, not text that families share. What is new is the asking: every
   query was asked after the last record of the training material. Its text need not be new: 12 of the 240 query
   texts (11 of the 226 scored of R′+T′) are held by a training passage (A2), and section 5 gives the primary
   figure without those 11 beside the figure over all.
3. **Whose queries.** The archive's services have two users (12.10) and their agents: 226 scored queries of
   R′+T′ in 47 clusters, the later cohort's 135 in 25. The interval resamples those clusters; it says nothing of
   other users, other projects or another archive.
4. **The size of the gain depends on the judge**: +12.66 by the first judge and +8.02 to +8.03 by the judge of
   another family at 256, +9.46 and +5.48 to +5.50 at 128. The first judge's model also wrote the training
   queries and the synthetic slices. The sign and the rule's outcome do not depend on the judge.
5. **The cohorts and services apart are not the rule** and are narrower: by the judge of another family the
   held-out cohort alone shows no gain at either width, and about half of the first judge's pooled difference is
   Chronicle's 65 queries (section 5).
6. **S2 and S2r were written by the model that wrote the training queries** (with slice S's prompt, not the four
   training prompts), from pieces of the same archive. The confirming figure may hold some of that writer's
   manner **[I]**; that the chosen checkpoint lies far above its own teacher there (+12.81 against +2.98) fits
   that reading and was not examined further.
7. **One checkpoint.** The test scored the chosen checkpoint (recipe LK, seed 1) and no other trained run: the
   plan adds no arm. How much of the result is the seed's is known from the tuning split only (there the two
   seeds of a recipe lay within 0.4 points of each other at 256 on the whole corpus and within 1.0 in the
   reserved run).
8. **Texts that the services embed and that neither the training nor the test holds**: Manure's metadata,
   Blabber's messages, Historian's episodes, short chunks of Haystack as a corpus, texts with a placeholder (the
   plan's 3.6). H′ covers Haystack's records as they were exported.
9. **The cost on public text** is the tuning report's section 10 and was not measured again: against the start,
   −0.41 points over 27 tasks at 256 (−1.39 on retrieval) and −0.55 at 128 (−2.19).
10. **A rollout** needs what the serving check does not show: an identity for weights that have no repository,
    the index's approximation at the size of an index, the served vectors of the corpus, and the re-embedding of
    what the four services hold. None of these is this unit's.
11. **Paths the run did not meet** (section 8): a refused filter, a withheld reading, and every recovery after a
    failure are shown by rehearsal or by the unit's cases only.
12. **The baseline against itself for the judge of another family** was not read by me (section 6).

**What had been parsed of these queries before the test, and the order within it** (A3, as completed after the
reviewer's second check). There are two boundaries. **Before the test** no text of a held-out or later query was
embedded, ranked, graded, printed or written, and no figure of a model rests on one (A3). Their rows or records
were parsed in memory by: the lookup of the tuning queries' clusters, until it was made to read the tuning rows
alone (12.9, point 8); the two counts of the later calls (2026-12-05, 13:30 UTC, and 2026-12-06T21:42:44Z, the
second for the owner's decision: 12.10), which printed counts alone; stage 0's two scans, which kept no call; and
rule (b) of the session list. The window's end was set by the owner with a count of queries before any scan,
table, grading or score of the test existed (12.10). **Within the run** the tables of the test's queries were
written first (the job of the queries ended 22:51:54; the audit of A2 and the two synthetic slices followed, by
22:59:01); the manifest binds those tables (22:59:49); every embedding, ranking and grading follows the manifest
(section 2).

## 10. The tables, as the scoring wrote them

The whole of `student/logs/final-tables.log` (`student_final_tables.py --result student/final/final.json`,
2026-12-07T01:31:11Z), unchanged but for the breaking of lines that are no table rows. R, T, H and S are R′, T′,
H′ and S2 (S2r in the reserved run). In a table of the judge of another family a figure that differs with the
grades of its two pairs is given as its least and most.

Of: the final test. Runs: final (whole corpus) and final-reserved (reserved run); the scripts' commit 59f5eef8276e;
the manifest 5598394b2918ab9e; the delivered directory 2e08b0ba9f302fb1.
The rule is read on the interval that resamples clusters (conditions_on_the_clustered_interval,
outcome_on_the_clustered_interval), on the whole corpus, for the chosen model at each width.
The judges' stores are admitted by their logs: yes.

**The verdict: LK-s1 at each width**

| Width | Verdict | By the first judge | By the judge of another family | Beside: the judge beside |
|---|---|---|---|---|
| 256 | proposed | the conditions hold | the conditions hold | the conditions hold |
| 128 | proposed | the conditions hold | the conditions hold | the conditions hold |

**The judges**

| Judge | Its grades decide | Pooled pairs its log accounts for; gradings; further answers | Pairs without a grade after their further requests | Assignments of their grades measured |
|---|---|---|---:|---:|
| the first judge: Qwen__Qwen3-30B-A3B-Instruct-2507-291488752f5d | yes | 31520; 2; 1 | 0 | 1 |
| the judge of another family: mistralai__Mistral-Small-4-119B-2603-0025f252900a | yes | 31520; 2; 12 | 2 | 16 |
| the judge beside: Qwen__Qwen3.8-27B-d71ef06ceff2 | no | 31520; 2; 0 | 0 | 1 |

**the first judge, whole corpus: difference to eg2-768 (95 % interval; clustered interval)**

| Arm | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions on the clustered interval (P, C, G) | Primary; confirming; guard |
|---|---|---|---|---|---|
| eg2-256 | -4.12 (-5.95 to -2.31; clustered -5.79 to -2.44) | -6.32 (-7.63 to -5.02; clustered -7.60 to -5.08) | -0.38 (-2.30 to +1.52; clustered -2.11 to +1.48) | P no C no G yes | a loss is shown; not held; holds |
| LK-s1-768 | +13.36 (+10.34 to +16.37; clustered +10.21 to +16.62) | +14.04 (+12.36 to +15.71; clustered +12.25 to +15.92) | +20.13 (+15.23 to +24.98; clustered +15.64 to +24.41) | P yes C yes G yes | holds; holds; holds |
| LK-s1-256 | +12.66 (+9.54 to +15.88; clustered +9.33 to +16.12) | +12.81 (+11.14 to +14.44; clustered +11.10 to +14.61) | +22.59 (+17.54 to +27.75; clustered +16.75 to +28.70) | P yes C yes G yes | holds; holds; holds |
| LK-s1-128 | +9.46 (+6.33 to +12.69; clustered +6.23 to +12.65) | +7.10 (+5.39 to +8.85; clustered +5.40 to +8.91) | +26.64 (+21.16 to +32.17; clustered +21.02 to +32.38) | P yes C yes G yes | holds; holds; holds |
| student-256 | +1.11 (-1.62 to +3.89; clustered -1.59 to +3.89) | +0.16 (-1.43 to +1.80; clustered -1.46 to +1.80) | +15.70 (+12.01 to +19.51; clustered +12.58 to +19.23) | P yes C yes G yes | holds; holds; holds |
| eg2-256>768 | -0.04 (-0.11 to -0.00; clustered -0.11 to -0.00) | -0.08 (-0.20 to +0.00; clustered -0.21 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | P yes C yes G yes | holds; holds; holds |
| reference-full | +9.65 (+6.61 to +12.79; clustered +6.59 to +12.85) | +2.98 (+1.18 to +4.77; clustered +1.12 to +4.77) | +26.08 (+21.05 to +30.99; clustered +19.07 to +32.98) | P yes C yes G yes | holds; holds; holds |
| random | -43.56 (-47.20 to -40.02; clustered -48.34 to -38.46) | -69.85 (-71.69 to -68.01; clustered -72.17 to -67.44) | -21.11 (-25.75 to -16.69; clustered -27.65 to -14.49) | P no C no G no | a loss is shown; not held; not held |

R+T nDCG@10: 226 queries with a value in 47 clusters, 0 scored queries without one, baseline 49.04; S recall@10: 2451
queries with a value in 1342 clusters, 0 scored queries without one, baseline 70.13; H nDCG@10: 116 queries with a
value in 42 clusters, 9 scored queries without one, baseline 22.84.

**the first judge, reserved run: difference to eg2-768 (95 % interval; clustered interval)**

| Arm | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions on the clustered interval (P, C, G) | Primary; confirming; guard |
|---|---|---|---|---|---|
| eg2-256 | -2.95 (-4.61 to -1.32; clustered -4.64 to -1.33) | -4.36 (-5.51 to -3.25; clustered -5.58 to -3.20) | -0.38 (-2.30 to +1.52; clustered -2.11 to +1.48) | P no C no G yes | a loss is shown; not held; holds |
| LK-s1-768 | +13.37 (+10.29 to +16.56; clustered +9.91 to +16.88) | +11.07 (+9.50 to +12.67; clustered +9.49 to +12.71) | +20.13 (+15.23 to +24.98; clustered +15.64 to +24.41) | P yes C yes G yes | holds; holds; holds |
| LK-s1-256 | +11.68 (+8.48 to +14.99; clustered +8.28 to +15.28) | +9.87 (+8.31 to +11.44; clustered +8.29 to +11.53) | +22.59 (+17.54 to +27.75; clustered +16.75 to +28.70) | P yes C yes G yes | holds; holds; holds |
| LK-s1-128 | +7.78 (+4.55 to +11.00; clustered +4.55 to +11.00) | +5.55 (+4.03 to +7.12; clustered +3.97 to +7.13) | +26.64 (+21.16 to +32.17; clustered +21.02 to +32.38) | P yes C yes G yes | holds; holds; holds |
| student-256 | +1.06 (-1.51 to +3.69; clustered -1.50 to +3.58) | +1.40 (-0.04 to +2.88; clustered -0.08 to +2.82) | +15.70 (+12.01 to +19.51; clustered +12.58 to +19.23) | P yes C yes G yes | holds; holds; holds |
| eg2-256>768 | -0.04 (-0.11 to +0.01; clustered -0.11 to +0.01) | -0.08 (-0.21 to +0.00; clustered -0.21 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | P yes C yes G yes | holds; holds; holds |
| reference-full | +8.95 (+5.99 to +11.96; clustered +6.63 to +11.22) | +3.21 (+1.52 to +4.90; clustered +1.50 to +4.90) | +26.08 (+21.05 to +30.99; clustered +19.07 to +32.98) | P yes C yes G yes | holds; holds; holds |
| random | -37.32 (-41.07 to -33.70; clustered -41.32 to -33.18) | -77.42 (-79.10 to -75.73; clustered -79.34 to -75.39) | -21.11 (-25.75 to -16.69; clustered -27.65 to -14.49) | P no C no G no | a loss is shown; not held; not held |

R+T nDCG@10: 226 queries with a value in 47 clusters, 0 scored queries without one, baseline 43.86; S recall@10: 2431
queries with a value in 878 clusters, 0 scored queries without one, baseline 77.91; H nDCG@10: 116 queries with a
value in 42 clusters, 9 scored queries without one, baseline 22.84.

**the first judge, whole corpus: R+T nDCG@10 apart: difference to eg2-768 (95 % interval; clustered interval)**

| Arm | Chronicle's queries | Haystack's queries | the cohort held-out | the cohort later | without the queries whose text a training passage holds |
|---|---|---|---|---|---|
| eg2-256 | -1.78 (-4.93 to +1.40; clustered -5.68 to +1.82) | -5.06 (-7.28 to -2.92; clustered -6.69 to -3.53) | -6.05 (-9.34 to -2.89; clustered -8.42 to -3.66) | -2.82 (-4.88 to -0.76; clustered -4.79 to -0.56) | -4.35 (-6.26 to -2.42; clustered -6.04 to -2.62) |
| LK-s1-768 | +19.73 (+13.87 to +25.80; clustered +14.07 to +25.44) | +10.79 (+7.42 to +14.22; clustered +7.52 to +14.34) | +10.52 (+5.86 to +15.41; clustered +6.12 to +15.19) | +15.28 (+11.32 to +19.17; clustered +11.54 to +19.37) | +12.14 (+9.21 to +15.11; clustered +9.27 to +15.24) |
| LK-s1-256 | +20.61 (+14.14 to +26.82; clustered +13.59 to +26.89) | +9.45 (+5.92 to +13.06; clustered +6.21 to +12.80) | +8.61 (+3.54 to +13.61; clustered +4.31 to +13.36) | +15.39 (+11.29 to +19.41; clustered +11.40 to +19.90) | +11.00 (+7.92 to +14.09; clustered +7.90 to +14.27) |
| LK-s1-128 | +15.55 (+9.32 to +21.92; clustered +9.79 to +21.40) | +7.01 (+3.38 to +10.68; clustered +3.45 to +10.58) | +8.34 (+3.59 to +13.30; clustered +3.43 to +13.44) | +10.22 (+5.88 to +14.55; clustered +6.41 to +14.29) | +8.07 (+4.95 to +11.18; clustered +5.18 to +11.07) |
| student-256 | +3.69 (-1.39 to +8.82; clustered -0.95 to +8.28) | +0.06 (-3.13 to +3.34; clustered -3.05 to +3.49) | +0.02 (-3.97 to +3.95; clustered -3.49 to +4.22) | +1.84 (-1.87 to +5.52; clustered -1.90 to +5.43) | +0.86 (-2.01 to +3.73; clustered -1.89 to +3.64) |
| eg2-256>768 | -0.05 (-0.16 to +0.00; clustered -0.18 to +0.00) | -0.04 (-0.11 to -0.00; clustered -0.13 to +0.00) | -0.10 (-0.27 to +0.00; clustered -0.28 to +0.00) | -0.00 (-0.00 to +0.00; clustered -0.01 to +0.00) | -0.05 (-0.11 to -0.00; clustered -0.12 to -0.00) |
| reference-full | +16.81 (+11.24 to +22.55; clustered +11.93 to +21.58) | +6.76 (+3.21 to +10.50; clustered +3.26 to +10.34) | +11.69 (+7.19 to +16.25; clustered +6.92 to +16.47) | +8.28 (+4.17 to +12.49; clustered +4.38 to +12.38) | +9.29 (+6.19 to +12.40; clustered +6.34 to +12.34) |
| random | -28.46 (-35.09 to -21.76; clustered -38.35 to -18.97) | -49.66 (-53.56 to -45.68; clustered -53.87 to -45.31) | -47.80 (-52.91 to -42.64; clustered -53.34 to -42.53) | -40.71 (-45.67 to -35.79; clustered -47.68 to -32.72) | -44.77 (-48.33 to -41.15; clustered -49.39 to -39.77) |

Chronicle's queries: 65 queries in 23 clusters; Haystack's queries: 161 queries in 46 clusters; the cohort held-out:
91 queries in 26 clusters; the cohort later: 135 queries in 25 clusters; without the queries whose text a training
passage holds: 215 queries in 46 clusters.

**the first judge, whole corpus: H nDCG@10 by cohort**

| Arm | the cohort held-out | the cohort later |
|---|---|---|
| eg2-256 | -0.23 (-2.32 to +1.89; clustered -2.16 to +1.55) | -0.56 (-3.85 to +2.67; clustered -3.29 to +3.05) |
| LK-s1-768 | +26.98 (+21.56 to +32.51; clustered +22.47 to +31.10) | +12.27 (+4.23 to +20.41; clustered +4.47 to +18.67) |
| LK-s1-256 | +28.63 (+23.21 to +34.25; clustered +23.65 to +33.53) | +15.64 (+6.93 to +24.11; clustered +6.08 to +26.47) |
| LK-s1-128 | +32.29 (+26.57 to +38.10; clustered +26.12 to +37.76) | +20.17 (+10.58 to +29.65; clustered +12.77 to +29.15) |
| student-256 | +17.04 (+12.89 to +21.33; clustered +13.90 to +20.51) | +14.17 (+7.64 to +20.70; clustered +8.67 to +20.44) |
| eg2-256>768 | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) |
| reference-full | +31.44 (+25.55 to +37.43; clustered +25.24 to +38.41) | +19.93 (+12.17 to +27.85; clustered +10.06 to +31.75) |
| random | -17.23 (-21.60 to -13.10; clustered -22.70 to -11.26) | -25.57 (-34.25 to -17.75; clustered -37.16 to -14.45) |

**the first judge: the same differences with a query without a value counted as zero for every arm**

| Arm | R+T nDCG@10, whole corpus | H nDCG@10, whole corpus | R+T nDCG@10, reserved run | H nDCG@10, reserved run |
|---|---:|---:|---:|---:|
| eg2-256 | -4.12 | -0.36 | -2.95 | -0.36 |
| LK-s1-768 | +13.36 | +18.68 | +13.37 | +18.68 |
| LK-s1-256 | +12.66 | +20.96 | +11.68 | +20.96 |
| LK-s1-128 | +9.46 | +24.73 | +7.78 | +24.73 |
| student-256 | +1.11 | +14.57 | +1.06 | +14.57 |
| eg2-256>768 | -0.04 | +0.00 | -0.04 | +0.00 |
| reference-full | +9.65 | +24.20 | +8.95 | +24.20 |
| random | -43.56 | -19.59 | -37.32 | -19.59 |

Scored queries of R and T whose text a training passage holds (A2): 11.

**the judge of another family, whole corpus: difference to eg2-768 (95 % interval; clustered interval)**

| Arm | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions on the clustered interval (P, C, G) | Primary; confirming; guard |
|---|---|---|---|---|---|
| eg2-256 | -2.46 to -2.46 ([-4.01 to -4.01] to -0.89; clustered [-4.39 to -4.39] to [-0.56 to -0.56]) | -6.32 (-7.63 to -5.02; clustered -7.60 to -5.08) | +0.29 (-2.00 to +2.50; clustered -1.70 to +2.61) | P no C no G yes | not decided at this number of queries; not held; holds |
| LK-s1-768 | +9.06 to +9.08 ([+6.22 to +6.26] to [+11.99 to +12.00]; clustered [+5.77 to +5.82] to [+11.94 to +11.95]) | +14.04 (+12.36 to +15.71; clustered +12.25 to +15.92) | +26.13 (+21.15 to +31.10; clustered +21.30 to +30.30) | P yes C yes G yes | holds; holds; holds |
| LK-s1-256 | +8.02 to +8.03 ([+5.30 to +5.32] to [+10.74 to +10.75]; clustered [+4.82 to +4.84] to [+10.86 to +10.87]) | +12.81 (+11.14 to +14.44; clustered +11.10 to +14.61) | +27.51 (+22.19 to +32.85; clustered +22.06 to +32.73) | P yes C yes G yes | holds; holds; holds |
| LK-s1-128 | +5.48 to +5.50 ([+2.76 to +2.78] to [+8.24 to +8.25]; clustered [+3.05 to +3.08] to [+7.80 to +7.81]) | +7.10 (+5.39 to +8.85; clustered +5.40 to +8.91) | +29.13 (+23.04 to +35.07; clustered +22.94 to +35.37) | P yes C yes G yes | holds; holds; holds |
| student-256 | +1.76 to +1.77 ([-0.46 to -0.45] to [+4.04 to +4.05]; clustered [-0.74 to -0.73] to [+4.19 to +4.19]) | +0.16 (-1.43 to +1.80; clustered -1.46 to +1.80) | +17.85 (+13.29 to +22.52; clustered +13.18 to +23.31) | P yes C yes G yes | holds; holds; holds |
| eg2-256>768 | -0.03 (-0.08 to +0.00; clustered -0.08 to +0.00) | -0.08 (-0.20 to +0.00; clustered -0.21 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | P yes C yes G yes | holds; holds; holds |
| reference-full | +5.75 to +5.76 ([+2.92 to +2.94] to [+8.50 to +8.52]; clustered [+2.70 to +2.72] to [+8.79 to +8.80]) | +2.98 (+1.18 to +4.77; clustered +1.12 to +4.77) | +22.66 (+17.60 to +27.78; clustered +16.53 to +29.51) | P yes C yes G yes | holds; holds; holds |
| random | -31.30 to -31.10 ([-34.21 to -33.97] to [-28.35 to -28.20]; clustered [-34.68 to -34.46] to [-27.47 to -27.26]) | -69.85 (-71.69 to -68.01; clustered -72.17 to -67.44) | -18.37 (-22.90 to -13.92; clustered -24.75 to -12.57) | P no C no G no | a loss is shown; not held; not held |

R+T nDCG@10: 226 queries with a value in 47 clusters, 0 scored queries without one, baseline 37.67 to 37.72; S
recall@10: 2451 queries with a value in 1342 clusters, 0 scored queries without one, baseline 70.13; H nDCG@10: 118
queries with a value in 42 clusters, 7 scored queries without one, baseline 20.67.

**the judge of another family, reserved run: difference to eg2-768 (95 % interval; clustered interval)**

| Arm | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions on the clustered interval (P, C, G) | Primary; confirming; guard |
|---|---|---|---|---|---|
| eg2-256 | -2.68 to -2.62 ([-4.25 to -4.18] to [-1.11 to -1.05]; clustered [-4.41 to -4.27] to [-1.01 to -0.99]) | -4.36 (-5.51 to -3.25; clustered -5.58 to -3.20) | +0.29 (-2.00 to +2.50; clustered -1.70 to +2.61) | P no C no G yes | differs with the grade: a loss is shown / not decided at this number of queries; not held; holds |
| LK-s1-768 | +7.00 (+4.18 to +9.86; clustered +4.06 to +10.03) | +11.07 (+9.50 to +12.67; clustered +9.49 to +12.71) | +26.13 (+21.15 to +31.10; clustered +21.30 to +30.30) | P yes C yes G yes | holds; holds; holds |
| LK-s1-256 | +4.99 (+2.29 to +7.67; clustered +2.04 to +7.98) | +9.87 (+8.31 to +11.44; clustered +8.29 to +11.53) | +27.51 (+22.19 to +32.85; clustered +22.06 to +32.73) | P yes C yes G yes | holds; holds; holds |
| LK-s1-128 | +2.89 (+0.09 to +5.73; clustered -0.42 to +6.18) | +5.55 (+4.03 to +7.12; clustered +3.97 to +7.13) | +29.13 (+23.04 to +35.07; clustered +22.94 to +35.37) | P yes C yes G yes | holds; holds; holds |
| student-256 | +0.54 (-1.73 to +2.85; clustered -1.87 to +2.86) | +1.40 (-0.04 to +2.88; clustered -0.08 to +2.82) | +17.85 (+13.29 to +22.52; clustered +13.18 to +23.31) | P yes C yes G yes | holds; holds; holds |
| eg2-256>768 | -0.02 (-0.09 to +0.04; clustered -0.10 to +0.04) | -0.08 (-0.21 to +0.00; clustered -0.21 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | P yes C yes G yes | holds; holds; holds |
| reference-full | +4.14 (+1.27 to +7.01; clustered +0.75 to +7.55) | +3.21 (+1.52 to +4.90; clustered +1.50 to +4.90) | +22.66 (+17.60 to +27.78; clustered +16.53 to +29.51) | P yes C yes G yes | holds; holds; holds |
| random | -32.35 (-35.17 to -29.56; clustered -35.13 to -29.22) | -77.42 (-79.10 to -75.73; clustered -79.34 to -75.39) | -18.37 (-22.90 to -13.92; clustered -24.75 to -12.57) | P no C no G no | a loss is shown; not held; not held |

R+T nDCG@10: 225 queries with a value in 47 clusters, 1 scored queries without one, baseline 38.87; S recall@10: 2431
queries with a value in 878 clusters, 0 scored queries without one, baseline 77.91; H nDCG@10: 118 queries with a
value in 42 clusters, 7 scored queries without one, baseline 20.67.

**the judge of another family, whole corpus: R+T nDCG@10 apart: difference to eg2-768 (95 % interval; clustered
interval)**

| Arm | Chronicle's queries | Haystack's queries | the cohort held-out | the cohort later | without the queries whose text a training passage holds |
|---|---|---|---|---|---|
| eg2-256 | -0.60 (-3.38 to +2.13; clustered -3.99 to +2.73) | -3.22 to -3.22 ([-5.04 to -5.04] to [-1.35 to -1.35]; clustered [-5.24 to -5.24] to [-1.16 to -1.16]) | -5.57 (-7.87 to -3.34; clustered -8.09 to -2.84) | -0.37 to -0.37 ([-2.41 to -2.41] to [+1.69 to +1.69]; clustered [-2.58 to -2.58] to [+2.04 to +2.04]) | -2.42 to -2.42 ([-4.06 to -4.06] to [-0.81 to -0.81]; clustered -4.39 to -0.43) |
| LK-s1-768 | +17.13 (+11.63 to +22.85; clustered +11.45 to +22.65) | +5.80 to +5.84 ([+2.73 to +2.80] to [+8.91 to +8.95]; clustered [+2.03 to +2.09] to [+9.29 to +9.30]) | +4.38 (-0.06 to +8.81; clustered -0.12 to +9.22) | +12.21 to +12.25 ([+8.67 to +8.75] to [+15.73 to +15.75]; clustered [+9.16 to +9.26] to [+14.89 to +14.92]) | +7.99 to +8.02 ([+5.11 to +5.14] to [+10.79 to +10.82]; clustered [+4.47 to +4.51] to [+11.11 to +11.12]) |
| LK-s1-256 | +16.38 (+11.59 to +21.47; clustered +11.42 to +21.32) | +4.64 to +4.66 ([+1.59 to +1.62] to [+7.73 to +7.75]; clustered [+1.15 to +1.19] to [+7.82 to +7.82]) | +3.63 (-0.80 to +8.08; clustered -1.18 to +8.52) | +10.98 to +11.00 ([+7.64 to +7.67] to [+14.30 to +14.32]; clustered [+8.27 to +8.32] to [+13.52 to +13.53]) | +6.83 to +6.84 ([+4.08 to +4.09] to [+9.56 to +9.57]; clustered [+3.64 to +3.66] to [+9.76 to +9.77]) |
| LK-s1-128 | +10.88 (+6.32 to +15.51; clustered +6.75 to +15.00) | +3.30 to +3.33 ([+0.01 to +0.05] to [+6.64 to +6.65]; clustered [+0.39 to +0.43] to [+6.26 to +6.28]) | +3.51 (-0.96 to +8.01; clustered -0.33 to +7.53) | +6.81 to +6.84 ([+3.38 to +3.41] to [+10.23 to +10.25]; clustered [+3.86 to +3.91] to [+9.70 to +9.71]) | +4.45 to +4.46 ([+1.68 to +1.69] to [+7.18 to +7.20]; clustered [+2.02 to +2.05] to [+6.78 to +6.80]) |
| student-256 | +4.49 (+0.46 to +8.60; clustered -0.28 to +9.05) | +0.66 to +0.68 ([-2.02 to -2.02] to [+3.32 to +3.34]; clustered [-2.08 to -2.06] to [+3.32 to +3.33]) | -1.46 (-4.88 to +1.95; clustered -4.33 to +1.58) | +3.94 to +3.95 ([+0.98 to +1.00] to [+6.89 to +6.90]; clustered [+0.70 to +0.72] to [+6.81 to +6.82]) | +1.34 to +1.35 ([-0.97 to -0.95] to [+3.64 to +3.65]; clustered [-1.31 to -1.30] to [+3.85 to +3.86]) |
| eg2-256>768 | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | -0.04 (-0.11 to +0.00; clustered -0.11 to +0.01) | -0.03 (-0.11 to +0.02; clustered -0.13 to +0.01) | -0.03 (-0.09 to +0.00; clustered -0.09 to +0.00) | -0.03 (-0.08 to +0.00; clustered -0.08 to +0.00) |
| reference-full | +12.29 (+6.96 to +17.87; clustered +6.45 to +17.34) | +3.11 to +3.13 ([-0.05 to -0.01] to [+6.41 to +6.42]; clustered [-0.41 to -0.38] to [+6.73 to +6.74]) | +7.52 (+3.15 to +11.90; clustered +2.88 to +12.24) | +4.55 to +4.58 ([+0.96 to +0.99] to [+8.19 to +8.22]; clustered [+0.27 to +0.33] to [+8.58 to +8.61]) | +4.94 to +4.96 ([+2.09 to +2.12] to [+7.75 to +7.76]; clustered [+1.79 to +1.80] to [+8.19 to +8.21]) |
| random | -21.44 (-27.36 to -15.51; clustered -30.60 to -12.61) | -35.28 to -35.00 ([-38.31 to -38.01] to [-32.16 to -31.94]; clustered [-37.93 to -37.66] to [-32.51 to -32.24]) | -33.18 (-37.06 to -29.43; clustered -35.85 to -30.35) | -30.03 to -29.69 ([-34.00 to -33.61] to [-26.00 to -25.73]; clustered [-35.53 to -35.14] to [-23.67 to -23.34]) | -32.77 to -32.56 ([-35.64 to -35.36] to [-29.86 to -29.66]; clustered [-36.30 to -36.07] to [-28.73 to -28.51]) |

Chronicle's queries: 65 queries in 23 clusters; Haystack's queries: 161 queries in 46 clusters; the cohort held-out:
91 queries in 26 clusters; the cohort later: 135 queries in 25 clusters; without the queries whose text a training
passage holds: 215 queries in 46 clusters.

**the judge of another family, whole corpus: H nDCG@10 by cohort**

| Arm | the cohort held-out | the cohort later |
|---|---|---|
| eg2-256 | -0.08 (-3.85 to +3.26; clustered -3.11 to +2.89) | +0.72 (-1.90 to +3.50; clustered -1.95 to +4.66) |
| LK-s1-768 | +29.93 (+22.63 to +37.09; clustered +23.12 to +35.52) | +21.79 (+14.80 to +28.60; clustered +16.11 to +25.80) |
| LK-s1-256 | +30.22 (+22.56 to +37.54; clustered +22.21 to +36.90) | +24.41 (+17.17 to +31.82; clustered +17.88 to +31.24) |
| LK-s1-128 | +29.19 (+20.80 to +37.19; clustered +19.41 to +37.71) | +29.06 (+20.50 to +37.69; clustered +21.31 to +37.86) |
| student-256 | +22.02 (+15.11 to +28.93; clustered +15.62 to +28.16) | +13.08 (+7.76 to +19.05; clustered +8.45 to +20.73) |
| eg2-256>768 | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) |
| reference-full | +24.84 (+17.62 to +32.15; clustered +17.64 to +32.80) | +20.16 (+13.24 to +27.35; clustered +11.69 to +31.08) |
| random | -21.40 (-27.65 to -15.63; clustered -29.24 to -13.99) | -14.91 (-21.55 to -8.43; clustered -21.85 to -7.72) |

**the judge of another family: the same differences with a query without a value counted as zero for every arm**

| Arm | R+T nDCG@10, whole corpus | H nDCG@10, whole corpus | R+T nDCG@10, reserved run | H nDCG@10, reserved run |
|---|---:|---:|---:|---:|
| eg2-256 | -2.46 to -2.46 | +0.27 | -2.67 to -2.60 | +0.27 |
| LK-s1-768 | +9.06 to +9.08 | +24.67 | +6.96 | +24.67 |
| LK-s1-256 | +8.02 to +8.03 | +25.97 | +4.97 | +25.97 |
| LK-s1-128 | +5.48 to +5.50 | +27.50 | +2.88 | +27.50 |
| student-256 | +1.76 to +1.77 | +16.85 | +0.54 | +16.85 |
| eg2-256>768 | -0.03 | +0.00 | -0.02 | +0.00 |
| reference-full | +5.75 to +5.76 | +21.39 | +4.12 | +21.39 |
| random | -31.30 to -31.10 | -17.34 | -32.21 | -17.34 |

Scored queries of R and T whose text a training passage holds (A2): 11.

**the judge beside, whole corpus: difference to eg2-768 (95 % interval; clustered interval)**

| Arm | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions on the clustered interval (P, C, G) | Primary; confirming; guard |
|---|---|---|---|---|---|
| eg2-256 | -5.44 (-7.50 to -3.50; clustered -7.37 to -3.55) | -6.32 (-7.63 to -5.02; clustered -7.60 to -5.08) | +1.73 (-0.94 to +4.53; clustered -0.95 to +4.71) | P no C no G yes | a loss is shown; not held; holds |
| LK-s1-768 | +15.92 (+12.63 to +19.31; clustered +12.83 to +19.00) | +14.04 (+12.36 to +15.71; clustered +12.25 to +15.92) | +21.68 (+15.09 to +28.30; clustered +15.70 to +27.22) | P yes C yes G yes | holds; holds; holds |
| LK-s1-256 | +13.87 (+10.33 to +17.47; clustered +10.30 to +17.52) | +12.81 (+11.14 to +14.44; clustered +11.10 to +14.61) | +22.15 (+15.27 to +29.04; clustered +15.46 to +28.40) | P yes C yes G yes | holds; holds; holds |
| LK-s1-128 | +7.50 (+4.12 to +10.95; clustered +4.22 to +10.81) | +7.10 (+5.39 to +8.85; clustered +5.40 to +8.91) | +21.48 (+14.20 to +28.69; clustered +14.44 to +28.28) | P yes C yes G yes | holds; holds; holds |
| student-256 | -0.08 (-3.01 to +2.90; clustered -2.93 to +2.77) | +0.16 (-1.43 to +1.80; clustered -1.46 to +1.80) | +15.03 (+9.34 to +20.91; clustered +9.78 to +21.09) | P no C yes G yes | not decided at this number of queries; holds; holds |
| eg2-256>768 | +0.04 (-0.00 to +0.13; clustered +0.00 to +0.13) | -0.08 (-0.20 to +0.00; clustered -0.21 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | P yes C yes G yes | holds; holds; holds |
| reference-full | +10.20 (+6.67 to +13.83; clustered +6.35 to +14.22) | +2.98 (+1.18 to +4.77; clustered +1.12 to +4.77) | +24.41 (+17.45 to +31.19; clustered +17.01 to +33.19) | P yes C yes G yes | holds; holds; holds |
| random | -44.18 (-48.12 to -40.10; clustered -48.81 to -39.45) | -69.85 (-71.69 to -68.01; clustered -72.17 to -67.44) | -25.66 (-31.86 to -19.85; clustered -34.48 to -18.57) | P no C no G no | a loss is shown; not held; not held |

R+T nDCG@10: 220 queries with a value in 47 clusters, 6 scored queries without one, baseline 45.04; S recall@10: 2451
queries with a value in 1342 clusters, 0 scored queries without one, baseline 70.13; H nDCG@10: 100 queries with a
value in 40 clusters, 25 scored queries without one, baseline 26.55.

**the judge beside, reserved run: difference to eg2-768 (95 % interval; clustered interval)**

| Arm | R+T nDCG@10 | S recall@10 | H nDCG@10 | Conditions on the clustered interval (P, C, G) | Primary; confirming; guard |
|---|---|---|---|---|---|
| eg2-256 | -5.76 (-7.73 to -3.85; clustered -7.94 to -3.71) | -4.36 (-5.51 to -3.25; clustered -5.58 to -3.20) | +1.73 (-0.94 to +4.53; clustered -0.95 to +4.71) | P no C no G yes | a loss is shown; not held; holds |
| LK-s1-768 | +15.54 (+12.10 to +19.03; clustered +12.26 to +18.96) | +11.07 (+9.50 to +12.67; clustered +9.49 to +12.71) | +21.68 (+15.09 to +28.30; clustered +15.70 to +27.22) | P yes C yes G yes | holds; holds; holds |
| LK-s1-256 | +11.44 (+8.12 to +14.89; clustered +7.92 to +15.11) | +9.87 (+8.31 to +11.44; clustered +8.29 to +11.53) | +22.15 (+15.27 to +29.04; clustered +15.46 to +28.40) | P yes C yes G yes | holds; holds; holds |
| LK-s1-128 | +6.92 (+3.40 to +10.47; clustered +3.39 to +10.25) | +5.55 (+4.03 to +7.12; clustered +3.97 to +7.13) | +21.48 (+14.20 to +28.69; clustered +14.44 to +28.28) | P yes C yes G yes | holds; holds; holds |
| student-256 | +1.29 (-1.57 to +4.19; clustered -1.19 to +3.53) | +1.40 (-0.04 to +2.88; clustered -0.08 to +2.82) | +15.03 (+9.34 to +20.91; clustered +9.78 to +21.09) | P yes C yes G yes | holds; holds; holds |
| eg2-256>768 | -0.04 (-0.13 to +0.02; clustered -0.14 to +0.02) | -0.08 (-0.21 to +0.00; clustered -0.21 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | P yes C yes G yes | holds; holds; holds |
| reference-full | +9.40 (+5.76 to +13.15; clustered +5.85 to +13.06) | +3.21 (+1.52 to +4.90; clustered +1.50 to +4.90) | +24.41 (+17.45 to +31.19; clustered +17.01 to +33.19) | P yes C yes G yes | holds; holds; holds |
| random | -40.36 (-44.25 to -36.48; clustered -44.78 to -35.92) | -77.42 (-79.10 to -75.73; clustered -79.34 to -75.39) | -25.66 (-31.86 to -19.85; clustered -34.48 to -18.57) | P no C no G no | a loss is shown; not held; not held |

R+T nDCG@10: 218 queries with a value in 47 clusters, 8 scored queries without one, baseline 41.50; S recall@10: 2431
queries with a value in 878 clusters, 0 scored queries without one, baseline 77.91; H nDCG@10: 100 queries with a
value in 40 clusters, 25 scored queries without one, baseline 26.55.

**the judge beside, whole corpus: R+T nDCG@10 apart: difference to eg2-768 (95 % interval; clustered interval)**

| Arm | Chronicle's queries | Haystack's queries | the cohort held-out | the cohort later | without the queries whose text a training passage holds |
|---|---|---|---|---|---|
| eg2-256 | -2.19 (-5.44 to +1.18; clustered -5.23 to +0.81) | -6.66 (-9.14 to -4.31; clustered -8.66 to -4.58) | -7.85 (-11.55 to -4.45; clustered -10.97 to -4.53) | -3.77 (-6.05 to -1.47; clustered -5.73 to -1.59) | -5.60 (-7.73 to -3.55; clustered -7.52 to -3.63) |
| LK-s1-768 | +22.99 (+15.72 to +30.49; clustered +15.67 to +30.02) | +13.27 (+9.69 to +16.91; clustered +9.81 to +16.93) | +13.18 (+7.45 to +18.96; clustered +7.75 to +18.83) | +17.82 (+13.92 to +21.83; clustered +14.51 to +21.45) | +14.51 (+11.21 to +17.80; clustered +11.49 to +17.63) |
| LK-s1-256 | +22.79 (+14.82 to +30.92; clustered +14.11 to +31.23) | +10.52 (+6.84 to +14.25; clustered +7.16 to +14.08) | +10.54 (+4.91 to +16.32; clustered +4.86 to +16.53) | +16.17 (+11.66 to +20.64; clustered +12.40 to +20.66) | +12.09 (+8.62 to +15.56; clustered +8.73 to +15.54) |
| LK-s1-128 | +14.65 (+8.04 to +21.48; clustered +7.16 to +21.87) | +4.81 (+0.94 to +8.70; clustered +1.25 to +8.77) | +4.52 (-1.12 to +9.88; clustered -1.00 to +10.30) | +9.56 (+5.29 to +13.87; clustered +6.08 to +13.63) | +5.69 (+2.30 to +8.94; clustered +2.60 to +8.83) |
| student-256 | +6.28 (+1.29 to +11.46; clustered +1.84 to +10.62) | -2.47 (-5.89 to +0.99; clustered -5.64 to +1.26) | +0.41 (-4.24 to +4.90; clustered -3.90 to +5.07) | -0.43 (-4.30 to +3.39; clustered -4.59 to +3.45) | -0.63 (-3.63 to +2.47; clustered -3.49 to +2.24) |
| eg2-256>768 | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | +0.06 (-0.00 to +0.17; clustered +0.00 to +0.17) | +0.10 (+0.00 to +0.30; clustered +0.00 to +0.28) | +0.00 (-0.01 to +0.01; clustered +0.00 to +0.00) | +0.04 (-0.00 to +0.13; clustered +0.00 to +0.14) |
| reference-full | +13.93 (+6.67 to +21.26; clustered +7.15 to +21.33) | +8.80 (+4.70 to +12.86; clustered +4.55 to +12.88) | +15.09 (+9.12 to +21.05; clustered +8.34 to +21.60) | +6.81 (+2.54 to +11.04; clustered +2.62 to +10.94) | +9.99 (+6.28 to +13.76; clustered +5.82 to +14.23) |
| random | -27.84 (-35.62 to -20.38; clustered -38.41 to -17.86) | -50.31 (-54.61 to -46.14; clustered -54.65 to -46.22) | -45.68 (-51.42 to -40.06; clustered -51.05 to -40.54) | -43.15 (-48.58 to -37.72; clustered -50.63 to -35.84) | -45.44 (-49.46 to -41.53; clustered -50.37 to -40.53) |

Chronicle's queries: 60 queries in 23 clusters; Haystack's queries: 160 queries in 46 clusters; the cohort held-out:
90 queries in 26 clusters; the cohort later: 130 queries in 25 clusters; without the queries whose text a training
passage holds: 209 queries in 46 clusters.

**the judge beside, whole corpus: H nDCG@10 by cohort**

| Arm | the cohort held-out | the cohort later |
|---|---|---|
| eg2-256 | +1.99 (-1.34 to +5.42; clustered -1.16 to +5.95) | +1.41 (-2.78 to +5.90; clustered -2.98 to +5.48) |
| LK-s1-768 | +26.39 (+17.16 to +35.46; clustered +16.72 to +33.79) | +15.69 (+6.64 to +24.76; clustered +8.45 to +21.51) |
| LK-s1-256 | +25.79 (+16.61 to +34.62; clustered +15.08 to +33.82) | +17.52 (+6.87 to +27.96; clustered +9.56 to +25.38) |
| LK-s1-128 | +25.41 (+16.42 to +34.26; clustered +14.69 to +33.59) | +16.48 (+4.47 to +28.23; clustered +7.17 to +26.49) |
| student-256 | +15.35 (+8.44 to +22.52; clustered +8.65 to +23.13) | +14.63 (+5.44 to +24.18; clustered +6.70 to +24.31) |
| eg2-256>768 | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) | +0.00 (+0.00 to +0.00; clustered +0.00 to +0.00) |
| reference-full | +26.21 (+17.16 to +35.23; clustered +17.24 to +35.86) | +22.12 (+11.11 to +32.81; clustered +12.89 to +36.74) |
| random | -24.16 (-31.65 to -17.25; clustered -32.89 to -16.50) | -27.58 (-37.92 to -18.08; clustered -40.97 to -17.53) |

**the judge beside: the same differences with a query without a value counted as zero for every arm**

| Arm | R+T nDCG@10, whole corpus | H nDCG@10, whole corpus | R+T nDCG@10, reserved run | H nDCG@10, reserved run |
|---|---:|---:|---:|---:|
| eg2-256 | -5.30 | +1.39 | -5.56 | +1.39 |
| LK-s1-768 | +15.50 | +17.34 | +14.99 | +17.34 |
| LK-s1-256 | +13.50 | +17.72 | +11.03 | +17.72 |
| LK-s1-128 | +7.30 | +17.18 | +6.68 | +17.18 |
| student-256 | -0.08 | +12.03 | +1.24 | +12.03 |
| eg2-256>768 | +0.04 | +0.00 | -0.04 | +0.00 |
| reference-full | +9.93 | +19.53 | +9.06 | +19.53 |
| random | -43.01 | -20.53 | -38.93 | -20.53 |

Scored queries of R and T whose text a training passage holds (A2): 11.

## 11. Evidence

All under the unit's private directory `student/` of the benchmark's data directory unless said; none of it is in
the repository, and what holds private text stays there.

- **The result**: `final/final.json` (written once; SHA-256 in section 2), `final/final.started.json`,
  `final/manifest.json`, `final/synthetic-draw.json`, `final/appended/<judge's key>.jsonl` (the records of what
  each writer appended to a store), `logs/final-tables.log` (section 10).
- **The run**: `final.jobs.json` (the list, written once); `logs/stage3-queue.status` (one line a job, and the
  queue's last line); `logs/final-<job>.log` and `.status` for each of the 78 jobs. The coordinator's launcher
  kept the queue's output and exit beside the campaign's files (`evidence/B3-final/queue/` and `…/serving/` of
  the campaign's local directory: `detached.log`, `detached.exit`, `detached.cmd`).
- **The scan and the queries**: `scans/final/transcripts/record.json` (counts) with the scan's tables beside it;
  `runs/final/queries/record.json`; `runs/final/queries/S.record.json` and `runs/final-reserved/queries/…` (the
  two new slices); `runs/final-reserved/reserve.json`; `runs/final/results/audit-queries.json` (A2).
- **The pools and the judges**: `runs/final/pool/record.json`, `runs/final-reserved/pool/record.json`; for each
  judge `judges/<key>/judge/runs.jsonl` (its log: the last four records are this run's), `judge/grades.jsonl`
  (its store) and, for the first judge and the judge beside, `judges/<key>/runs/final/results/metrics.json` and
  the reserved run's (the benchmark's measures, with the controls of section 6). The keys:
  `Qwen__Qwen3-30B-A3B-Instruct-2507-291488752f5d`, `mistralai__Mistral-Small-4-119B-2603-0025f252900a`,
  `Qwen__Qwen3.8-27B-d71ef06ceff2`.
- **The serving check**: `serving/final/` (`steps.log`, `compare.json`, `served-768.json`, `-256`, `-128`).
- **The code**: `scripts/embedding-benchmark/` at `59f5eef8276e9916d9e4147ff67ca0ad8a0ed389`; the launchers and
  the steps of the run in `student-env/` and its `README.md` ("Stage 3: the final test, once"). The suite at that
  commit: 389 tests, none failed, as the commit `8be862e32` reports for the harness's environment; I did not run it
  again for this report.
- **How this report was read [R]**: every figure of sections 1 to 9 was printed from `final/final.json`, from the
  records named above or from the jobs' status files, by commands that print counts and figures only; no text of
  a query, a passage, a record or an answer was printed. Section 10 is the tables' log itself. The figures of
  sections 1, 5 and 6 can be compared with it row by row.

